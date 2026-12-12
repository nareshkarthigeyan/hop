//! Multi-device accounts (#126; `docs/MULTI_DEVICE.md`).
//!
//! One device holds the account key and is the only writer of the account feed (the *main*
//! device; any platform). Linked devices have their own keys, read what is sealed to them (DM
//! v4 and device slots in groups) or what the main device forwards, and ask the main device
//! to publish for them through sealed requests in their own device feeds.
//!
//! Files in the data directory:
//! - `identity.key`: this node's key (the account key on the main device, the device key on a
//!   linked one).
//! - `account.pub`: linked only, the account's 32-byte public key.
//! - `sync.key`: main only, the key of its own device feed (created when the first device is
//!   linked).
//! - `device-pending.key`: a new device's key between `link_prepare` and `HopNode::link`.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, LazyLock, Mutex};
use std::time::Duration;

use hop_net::iroh::endpoint::{Connection, RecvStream, SendStream};
use hop_proto::chat::ChatBody;
use hop_proto::device_link::{self, LinkCode, LinkFrame, LinkRequest, denied, history};
use hop_proto::devices::{
    CAP_DEVICE_SLOTS, Convo, DEVICES_VERSION, DeviceEntry, DeviceList, DeviceName, GroupOp,
    MAX_LINKED_DEVICES, MAX_REVOKED, MAX_SYNC_ITEMS, Op, OpenedItem, Outcome, PubEntry, Revoked,
    SessionPolicy, SyncItem, SyncPlain, placeholder, resolve_op, seal_sync,
};
use hop_proto::{
    Content, ContentKind, Identity, Invite, InviteAddr, Message, MsgId, PublicKey, now_ms,
};
use hop_store::{ChatKey, Store};

use crate::node::{HopNode, Inner, lock};
use crate::types::{HopError, HopEvent};

pub(crate) const ACCOUNT_FILE: &str = "account.pub";
pub(crate) const SYNC_KEY_FILE: &str = "sync.key";
pub(crate) const PENDING_DEVICE_FILE: &str = "device-pending.key";
/// A new device's outstanding link request: `secret ‖ expires_ms` (big-endian), zero-padded
/// to the 32 bytes `read_key_file`/`write_key_file` handle.
pub(crate) const REQUEST_FILE: &str = "link-request.key";

/// A message linked within this long before a message's time may have been missed by its
/// sender (who had not seen the new device yet): the main device forwards it.
const FORWARD_RECENT_MS: i64 = 24 * 3600 * 1000;
/// The main device revokes a device a day after its idle limit, in case it was offline.
const IDLE_GRACE_MS: i64 = 24 * 3600 * 1000;
/// How often sessions are checked.
const SESSION_CHECK: Duration = Duration::from_secs(60);
/// Items per sync record (well inside `MAX_SYNC_ITEMS`, so records stay small).
const ITEMS_PER_RECORD: usize = 16;
const LINK_IO_TIMEOUT: Duration = Duration::from_secs(60);
/// How long the main device tries to reach a device whose request code it scanned.
const LINK_DIAL_TIMEOUT: Duration = Duration::from_secs(30);

/// One look for a dialer while waiting to be scanned. A `link_cancel` lands within one.
const ACCEPT_POLL: Duration = Duration::from_secs(1);
/// Meta keys.
const META_LINKED_AT: &str = "device_linked_at";
const META_LAST_USED: &str = "device_last_used";

/// A device asking to be linked: what both directions learn about it before the approval
/// (`Hello` in the forward flow, `Me` in the reversed one) and what the sheet shows.
struct Pairing {
    device: PublicKey,
    name: String,
    kind: u8,
}

/// A decision on a device waiting to link.
#[derive(Debug)]
enum Approval {
    Approve { history: u8, policy: SessionPolicy },
    Deny,
}

/// Node state for multi-device.
#[derive(Default)]
pub(crate) struct DeviceCtx {
    /// The device-feed signer: `S` on the main device (once created), `D` on a linked one.
    pub(crate) feed: Mutex<Option<Identity>>,
    /// main: link codes on offer.
    codes: Mutex<HashMap<[u8; 8], LinkCode>>,
    /// main: devices waiting for approval.
    approvals: Mutex<HashMap<PublicKey, tokio::sync::oneshot::Sender<Approval>>>,
    pub(crate) tasks: Mutex<Vec<tokio::task::JoinHandle<()>>>,
    /// Serialises inbox processing.
    inbox: Mutex<()>,
    /// linked: last use reported by the app (ms).
    last_used: AtomicI64,
}

// ------------------------------------------------------------------------------- views

/// A device of my account.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DeviceView {
    /// The device's key (the account key for the main device).
    pub device: String,
    pub name: String,
    /// `hop_proto::devices::kind`: 0 phone, 1 tablet, 2 desktop, 3 web.
    pub kind: u8,
    pub is_main: bool,
    /// The device this app runs on.
    pub this_device: bool,
    pub added_ms: i64,
    pub last_active_ms: Option<i64>,
    /// Linked devices: how long they stay signed in.
    pub session: Option<SessionView>,
    /// When the session ends at the latest (age or idle limit), if ever.
    pub ends_ms: Option<i64>,
}

/// A session policy in days (0 = no limit).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct SessionView {
    pub max_age_days: u32,
    pub idle_days: u32,
    pub sign_out_on_close: bool,
}

impl SessionView {
    fn policy(&self) -> Result<SessionPolicy, HopError> {
        let day = 24 * 3600 * 1000u64;
        let p = SessionPolicy {
            max_age_ms: self.max_age_days as u64 * day,
            idle_ms: self.idle_days as u64 * day,
            on_close: self.sign_out_on_close,
        };
        p.validate()?;
        Ok(p)
    }

    fn of(p: &SessionPolicy) -> SessionView {
        let day = 24 * 3600 * 1000u64;
        SessionView {
            max_age_days: (p.max_age_ms / day) as u32,
            idle_days: (p.idle_ms / day) as u32,
            sign_out_on_close: p.on_close,
        }
    }
}

/// What a new device shows while linking.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LinkPreview {
    /// The account being linked to.
    pub account: String,
    /// Six digits, also shown on the main device's approval sheet.
    pub confirm_code: String,
}

/// What a new device shows to be scanned (the reversed link flow).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LinkRequestView {
    /// `hopr1.…`: show it as selectable text, to copy or type if the camera is no use.
    pub code: String,
    /// The same code uppercase, for the QR encoder (alphanumeric mode, not byte mode).
    pub qr: String,
    pub expires_ms: i64,
}

/// Watches a new device's wait to be dialed (the reversed link flow).
#[uniffi::export(callback_interface)]
pub trait LinkWatcher: Send + Sync {
    /// A main device scanned this device's code: the account, and the digits to compare with
    /// the ones on its approval sheet.
    fn on_dialed(&self, account: String, confirm_code: String);
}

/// A request this linked device made that the main device has not done yet (or that failed).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PendingRequestView {
    pub id: String,
    pub created_ms: i64,
    pub failed: bool,
    pub reason: Option<String>,
    /// A short description ("Post", "Message", ...).
    pub summary: String,
}

fn hex(b: &[u8]) -> String {
    crate::views::hex(b)
}

fn parse_feed(s: &str) -> Result<PublicKey, HopError> {
    PublicKey::parse(s.trim()).map_err(|_| HopError::invalid(format!("not a device id: {s}")))
}

fn parse_request_id(s: &str) -> Result<[u8; 16], HopError> {
    let b = (0..s.len())
        .step_by(2)
        .map(|i| s.get(i..i + 2).and_then(|h| u8::from_str_radix(h, 16).ok()))
        .collect::<Option<Vec<u8>>>()
        .ok_or_else(|| HopError::invalid("not a request id"))?;
    b.try_into()
        .map_err(|_| HopError::invalid("not a request id"))
}

fn confirm_text(n: u32) -> String {
    format!("{n:06}")
}

fn read_key_file(path: &Path) -> Result<Option<[u8; 32]>, HopError> {
    match std::fs::read(path) {
        Ok(b) => Ok(Some(b.try_into().map_err(|_| {
            HopError::invalid(format!("{} is damaged", path.display()))
        })?)),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e.into()),
    }
}

pub(crate) fn write_key_file(path: &Path, bytes: &[u8; 32]) -> Result<(), HopError> {
    let tmp = path.with_extension("tmp");
    {
        use std::io::Write;
        let mut opts = std::fs::OpenOptions::new();
        opts.write(true).create(true).truncate(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        let mut f = opts.open(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all()?;
    }
    std::fs::rename(&tmp, path)?;
    Ok(())
}

/// The account a data directory is a linked device of, if it is one.
pub(crate) fn linked_account(dir: &Path) -> Result<Option<PublicKey>, HopError> {
    Ok(read_key_file(&dir.join(ACCOUNT_FILE))?.map(PublicKey))
}

/// main: the sync key, if created.
pub(crate) fn load_sync_key(dir: &Path) -> Result<Option<Identity>, HopError> {
    Ok(read_key_file(&dir.join(SYNC_KEY_FILE))?.map(|s| Identity::from_seed(&s)))
}

// ------------------------------------------------------------------------- framing

async fn read_frame(recv: &mut RecvStream) -> Result<LinkFrame, HopError> {
    let net = |e: String| HopError::Network { msg: e };
    let mut len = [0u8; 4];
    tokio::time::timeout(LINK_IO_TIMEOUT, recv.read_exact(&mut len))
        .await
        .map_err(|_| net("your other device stopped answering".into()))?
        .map_err(|e| net(e.to_string()))?;
    let len = u32::from_be_bytes(len) as usize;
    if len > device_link::MAX_FRAME {
        return Err(HopError::invalid("link frame too large"));
    }
    let mut buf = vec![0u8; len];
    tokio::time::timeout(LINK_IO_TIMEOUT, recv.read_exact(&mut buf))
        .await
        .map_err(|_| net("your other device stopped answering".into()))?
        .map_err(|e| net(e.to_string()))?;
    Ok(LinkFrame::decode(&buf)?)
}

async fn write_frame(send: &mut SendStream, f: &LinkFrame) -> Result<(), HopError> {
    let bytes = f.encode()?;
    send.write_all(&bytes)
        .await
        .map_err(|e| HopError::Network { msg: e.to_string() })
}

// ------------------------------------------------------------------- linking: new device

/// Prepares this data directory to link to the account in `code`: creates the device key
/// (kept until linking succeeds) and returns the confirmation digits to compare with the
/// main device's.
#[uniffi::export]
pub fn link_prepare(data_dir: String, code: String) -> Result<LinkPreview, HopError> {
    let dir = PathBuf::from(data_dir);
    std::fs::create_dir_all(&dir)?;
    if HopNode::has_identity_at(&dir) {
        return Err(HopError::invalid("this app already has an account"));
    }
    let code = LinkCode::parse(&code)?;
    if code.expired(now_ms()) {
        return Err(HopError::invalid("this code has expired; make a new one"));
    }
    let device = pending_device(&dir)?;
    Ok(LinkPreview {
        account: code.account.to_feed_id(),
        confirm_code: confirm_text(code.confirm(&device.public())),
    })
}

/// Prepares this data directory to be linked by scanning: creates the device key and the
/// request code to show, as text and as a QR payload. Idempotent while the code lives, so a
/// screen that recomposes shows the same code; once it expires a fresh one is minted.
#[uniffi::export]
pub fn link_request_code(data_dir: String) -> Result<LinkRequestView, HopError> {
    crate::logging::init();
    let dir = PathBuf::from(data_dir);
    std::fs::create_dir_all(&dir)?;
    if HopNode::has_identity_at(&dir) {
        return Err(HopError::invalid("this app already has an account"));
    }
    let request = load_or_mint_request(&dir, now_ms())?;
    Ok(LinkRequestView {
        code: request.encode()?,
        qr: request.qr_payload()?,
        expires_ms: request.expires_ms,
    })
}

/// The waits to be scanned that are in flight, by data directory, so [`link_cancel`] can stop
/// one.
///
/// Keyed by directory rather than one flag for the process: Rust tests run in parallel in one
/// process, where a single flag would let one test stop another test's wait. A data directory
/// holds one app's keys and one outstanding request code, so it names the wait exactly.
/// Registered waits only, so a cancel with nothing to cancel is forgotten instead of waiting
/// to stop whatever waits next.
static LINK_WAITS: LazyLock<Mutex<HashMap<PathBuf, Arc<AtomicBool>>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

/// The key a wait on `dir` is registered under: canonical, so a directory names the same wait
/// however the caller that cancels spells it.
fn wait_key(dir: &Path) -> PathBuf {
    std::fs::canonicalize(dir).unwrap_or_else(|_| dir.to_path_buf())
}

/// A wait to be scanned, in the registry for as long as it runs. Taken out again however the
/// wait ends, including by an early `?`, because that is this guard's `Drop`.
struct Waiting {
    key: PathBuf,
    stop: Arc<AtomicBool>,
}

impl Waiting {
    /// Registers the one wait a data directory may have at a time, or `None` if it already has
    /// one: two endpoints listening on one device key would publish two addresses and a dialer
    /// would reach whichever discovery handed it.
    fn register(dir: &Path) -> Option<Waiting> {
        let key = wait_key(dir);
        let stop = Arc::new(AtomicBool::new(false));
        let mut waits = lock(&LINK_WAITS);
        if waits.contains_key(&key) {
            return None;
        }
        waits.insert(key.clone(), stop.clone());
        Some(Waiting { key, stop })
    }

    fn stopped(&self) -> bool {
        self.stop.load(Ordering::Relaxed)
    }
}

impl Drop for Waiting {
    fn drop(&mut self) {
        lock(&LINK_WAITS).remove(&self.key);
    }
}

/// Stops the [`HopNode::link_awaiting`] on this data directory, if one is waiting, and does
/// nothing if none is. The wait comes back within a second or so.
///
/// The screen showing a request code calls this when it goes away or switches to a pasted
/// code, because the wait holds the lock that opens a node until it returns. A free function,
/// and one that takes no lock the wait itself holds, for that reason: anything it could block
/// on, the waiting call is already holding.
#[uniffi::export]
pub fn link_cancel(data_dir: String) {
    let key = wait_key(Path::new(&data_dir));
    if let Some(stop) = lock(&LINK_WAITS).get(&key) {
        stop.store(true, Ordering::Relaxed);
    }
}

/// This device's outstanding link request: the one on file while it lives, else a fresh one.
/// Only the secret and the expiry are persisted, because only they have to agree between the
/// code on screen and the proof a dialer sends; the device key comes from the pending key file.
///
/// A request carries no `relay_url`, unlike a [`LinkCode`]. There is nothing to put in it: a
/// request code is minted to be shown, before [`HopNode::link_awaiting_with`] has bound the
/// endpoint that would have one, and that endpoint is listening by the time anyone can scan
/// the code, so discovery resolves it. The field stays on the wire and the dialing side
/// honours it, for a device that does know its address.
fn load_or_mint_request(dir: &Path, now: i64) -> Result<LinkRequest, HopError> {
    let device = pending_device(dir)?.public();
    let path = dir.join(REQUEST_FILE);
    if let Some(bytes) = read_key_file(&path)? {
        let mut secret = [0u8; 16];
        secret.copy_from_slice(&bytes[..16]);
        let expires = <[u8; 8]>::try_from(&bytes[16..24])
            .map_err(|_| HopError::invalid("link-request.key is damaged"))?;
        let kept = LinkRequest {
            device,
            secret,
            relay_url: None,
            expires_ms: i64::from_be_bytes(expires),
        };
        if !kept.expired(now) {
            return Ok(kept);
        }
    }
    let fresh = LinkRequest::generate(device, None, now);
    let mut packed = [0u8; 32];
    packed[..16].copy_from_slice(&fresh.secret);
    packed[16..24].copy_from_slice(&fresh.expires_ms.to_be_bytes());
    write_key_file(&path, &packed)?;
    Ok(fresh)
}

fn pending_device(dir: &Path) -> Result<Identity, HopError> {
    let path = dir.join(PENDING_DEVICE_FILE);
    if let Some(seed) = read_key_file(&path)? {
        return Ok(Identity::from_seed(&seed));
    }
    let id = Identity::generate();
    write_key_file(&path, &id.seed())?;
    Ok(id)
}

/// Why the other end said no, in words for whoever asked.
fn denied_error(reason: u8) -> HopError {
    HopError::invalid(match reason {
        denied::EXPIRED => "this code has expired; make a new one",
        denied::TOO_MANY_DEVICES => "this account already has 4 linked devices",
        denied::BUSY => "your other device is busy; try again",
        denied::BAD_PROOF => "that code doesn't match; scan it again",
        _ => "your other device declined",
    })
}

/// What a new device got from the main device.
struct Linked {
    devices: Vec<u8>,
    pubs: Vec<PubEntry>,
    policy: SessionPolicy,
    history: Vec<OpenedItem>,
}

impl HopNode {
    /// Links this (empty) data directory to the account in `code` as a new device: dials the
    /// main device, waits for its approval and history, then opens the node (not started).
    pub fn link_with(
        data_dir: &str,
        code: &str,
        name: &str,
        kind: u8,
        config: crate::types::NodeConfig,
        opts: crate::node::NodeOptions,
    ) -> Result<Arc<HopNode>, HopError> {
        crate::logging::init();
        let dir = PathBuf::from(data_dir);
        std::fs::create_dir_all(&dir)?;
        if HopNode::has_identity_at(&dir) {
            return Err(HopError::invalid("this app already has an account"));
        }
        let code = LinkCode::parse(code)?;
        if code.expired(now_ms()) {
            return Err(HopError::invalid("this code has expired; make a new one"));
        }
        let device = pending_device(&dir)?;
        let mut cfg = opts.net.clone().unwrap_or_default();
        if opts.net.is_none() && !config.relay_mode {
            cfg.max_outbound = 4;
        }
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()?;
        let name = name.trim().to_string();
        let got = rt.block_on(link_client(&device, &cfg, &code, &name, kind))?;
        drop(rt);
        become_device(
            data_dir,
            code.account,
            &device,
            &name,
            kind,
            got,
            config,
            opts,
        )
    }
}

/// Stores what the main device sent and becomes that account's linked device, then opens the
/// node (not started). Shared by both link directions: what arrives is the same either way.
// Every argument is a distinct thing the caller holds and none of them group into a type
// that would mean anything on its own.
#[allow(clippy::too_many_arguments)]
fn become_device(
    data_dir: &str,
    account: PublicKey,
    device: &Identity,
    name: &str,
    kind: u8,
    got: Linked,
    config: crate::types::NodeConfig,
    opts: crate::node::NodeOptions,
) -> Result<Arc<HopNode>, HopError> {
    let dir = PathBuf::from(data_dir);
    {
        let mut store =
            Store::open_linked(&dir.join(crate::node::DB_FILE), account, device.clone())?;
        store.adopt_device_list(&got.devices)?;
        let now = now_ms();
        store.put_session(&device.public(), &got.policy, now)?;
        store.meta_set(META_LINKED_AT, &now.to_be_bytes())?;
        store.meta_set(META_LAST_USED, &now.to_be_bytes())?;
        store.set_device_name(&DeviceName {
            key: device.public(),
            name: name.to_string(),
            kind,
        })?;
        for p in &got.pubs {
            add_pub(&mut store, p)?;
        }
        for item in &got.history {
            store.put_opened(item)?;
        }
    }
    write_key_file(&dir.join(ACCOUNT_FILE), &account.0)?;
    write_key_file(&dir.join(crate::node::IDENTITY_FILE), &device.seed())?;
    let _ = std::fs::remove_file(dir.join(PENDING_DEVICE_FILE));
    let _ = std::fs::remove_file(dir.join(REQUEST_FILE));
    HopNode::open_with(data_dir, config, opts)
}

fn add_pub(store: &mut Store, p: &PubEntry) -> Result<(), HopError> {
    store.add_pub(&p.key, None)?;
    if let Some(code) = &p.invite
        && let Ok(inv) = Invite::decode(code)
        && inv.inviter == p.key
    {
        let bytes = Invite {
            inviter: PublicKey([0; 32]),
            addr: inv.addr.clone(),
            nonce: [0; 16],
            flags: 0,
        }
        .encode();
        store.set_addr(&p.key, bytes.as_bytes())?;
    }
    Ok(())
}

async fn link_client(
    device: &Identity,
    cfg: &hop_net::NetConfig,
    code: &LinkCode,
    name: &str,
    kind: u8,
) -> Result<Linked, HopError> {
    let net = |e: hop_net::NetError| HopError::Network { msg: e.to_string() };
    let (endpoint, conn) = hop_net::link_dial(
        device,
        cfg,
        code.account,
        code.relay_url.as_deref(),
        Duration::from_secs(30),
    )
    .await
    .map_err(net)?;
    let r = link_client_on(&conn, device, code, name, kind).await;
    conn.close(0u32.into(), b"done");
    endpoint.close().await;
    r
}

async fn link_client_on(
    conn: &Connection,
    device: &Identity,
    code: &LinkCode,
    name: &str,
    kind: u8,
) -> Result<Linked, HopError> {
    let net = |e: String| HopError::Network { msg: e };
    let (mut send, mut recv) = conn.open_bi().await.map_err(|e| net(e.to_string()))?;
    write_frame(
        &mut send,
        &LinkFrame::Hello {
            version: device_link::LINK_VERSION,
            code_id: code.code_id,
            proof: code.proof(&device.public()),
            name: name.to_string(),
            kind,
        },
    )
    .await?;
    read_welcome_and_history(&mut send, &mut recv, &code.account, &device.public()).await
}

impl HopNode {
    /// Waits to be dialed by a main device that scanned this device's request code, then
    /// links to that account: the reversed flow of [`HopNode::link_with`], for a new device
    /// with no camera. Blocks; gives up after `wait_ms`, and comes back sooner than that if
    /// [`link_cancel`] is called on this data directory. One call waits for the whole life of
    /// the code: the endpoint it binds lives as long as the call, so waiting in several calls
    /// would rebind it under a dialer on its way.
    // One argument more than `link_with`, which it mirrors: the watcher. Grouping them would
    // only move the list somewhere else.
    #[allow(clippy::too_many_arguments)]
    pub fn link_awaiting_with(
        data_dir: &str,
        name: &str,
        kind: u8,
        wait_ms: i64,
        config: crate::types::NodeConfig,
        opts: crate::node::NodeOptions,
        watcher: Box<dyn LinkWatcher>,
    ) -> Result<Arc<HopNode>, HopError> {
        crate::logging::init();
        let dir = PathBuf::from(data_dir);
        std::fs::create_dir_all(&dir)?;
        if HopNode::has_identity_at(&dir) {
            return Err(HopError::invalid("this app already has an account"));
        }
        let device = pending_device(&dir)?;
        let mut cfg = opts.net.clone().unwrap_or_default();
        if opts.net.is_none() && !config.relay_mode {
            cfg.max_outbound = 4;
        }
        // Waiting past the code's own life would be waiting for something nobody can use.
        let wait = Duration::from_millis(wait_ms.clamp(0, device_link::CODE_TTL_MS) as u64);
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()?;
        let name = name.trim().to_string();
        let got = rt.block_on(link_waiting(
            &dir, &device, &cfg, &name, kind, wait, watcher,
        ));
        drop(rt);
        let (account, got) = got?;
        become_device(data_dir, account, &device, &name, kind, got, config, opts)
    }
}

/// The new device's side of the reversed flow: wait to be dialed, check the dialer scanned
/// our code, say who we are, then take the welcome and history the same way the forward flow
/// does. Returns the account that linked us.
// As `link_awaiting_with` above, whose arguments these are.
#[allow(clippy::too_many_arguments)]
async fn link_waiting(
    dir: &Path,
    device: &Identity,
    cfg: &hop_net::NetConfig,
    name: &str,
    kind: u8,
    wait: Duration,
    watcher: Box<dyn LinkWatcher>,
) -> Result<(PublicKey, Linked), HopError> {
    let net = |e: hop_net::NetError| HopError::Network { msg: e.to_string() };
    let waiting = Waiting::register(dir)
        .ok_or_else(|| HopError::invalid("this device is already waiting to be scanned"))?;
    let endpoint = hop_net::link_listen(device, cfg).await.map_err(net)?;
    let request = load_or_mint_request(dir, now_ms())?;
    let deadline = tokio::time::Instant::now() + wait;
    let mut turned_away = 0u8;
    let r = loop {
        if waiting.stopped() {
            break Err(HopError::invalid(
                "this device stopped waiting to be scanned",
            ));
        }
        if turned_away >= device_link::MAX_ATTEMPTS {
            break Err(HopError::invalid(
                "too many devices tried this code; make a new one",
            ));
        }
        let left = deadline.saturating_duration_since(tokio::time::Instant::now());
        if left.is_zero() {
            break Err(HopError::invalid("nobody scanned this code in time"));
        }
        // One endpoint stays bound for the whole wait and is looked at in turns, instead of
        // the wait itself being taken in turns: rebinding would cost a dialer on its way its
        // connection, and nothing shorter than a look is what the caller has to wait for its
        // `link_cancel` to land.
        let conn = match hop_net::link_accept(&endpoint, left.min(ACCEPT_POLL)).await {
            Ok(Some(c)) => c,
            Ok(None) => continue,
            // One dialer that never finished connecting is not the end of the wait: whoever
            // holds the code may still be on their way. Counted with the ones turned away, so
            // a stream of them cannot keep this going.
            Err(e) => {
                tracing::info!("device link: a dialer never connected: {e}");
                turned_away = turned_away.saturating_add(1);
                continue;
            }
        };
        let account = PublicKey(*conn.remote_id().as_bytes());
        let offered = link_offered_on(&conn, &request, name, kind, watcher.as_ref()).await;
        conn.close(0u32.into(), b"done");
        match offered {
            Ok(Some(got)) => break Ok((account, got)),
            Err(e) => break Err(e),
            // Someone who does not hold our code, perhaps racing the real device: keep
            // waiting for the one that does, but not forever.
            Ok(None) => turned_away = turned_away.saturating_add(1),
        }
    };
    endpoint.close().await;
    r
}

/// One connection to a waiting new device. `Ok(None)`: the dialer could not prove it scanned
/// our code, so it was turned away and the wait goes on. An `Err` is final: it comes from a
/// main device that did prove it.
async fn link_offered_on(
    conn: &Connection,
    request: &LinkRequest,
    name: &str,
    kind: u8,
    watcher: &dyn LinkWatcher,
) -> Result<Option<Linked>, HopError> {
    // The main device's node key is the account: `Offer` carries no account of its own, and
    // QUIC has already authenticated this one.
    let account = PublicKey(*conn.remote_id().as_bytes());
    let opened = async {
        let (mut send, mut recv) = tokio::time::timeout(LINK_IO_TIMEOUT, conn.accept_bi())
            .await
            .map_err(|_| HopError::invalid("no stream"))?
            .map_err(|e| HopError::Network { msg: e.to_string() })?;
        let proof = match read_frame(&mut recv).await? {
            LinkFrame::Offer { proof, .. } => proof,
            _ => return Err(HopError::invalid("unexpected first frame")),
        };
        if !request.check_offer(&account, &proof) {
            write_frame(
                &mut send,
                &LinkFrame::Denied {
                    reason: denied::BAD_PROOF,
                },
            )
            .await?;
            let _ = send.finish();
            return Err(HopError::invalid("that dialer does not hold this code"));
        }
        Ok((send, recv))
    }
    .await;
    let (mut send, mut recv) = match opened {
        Ok(streams) => streams,
        Err(e) => {
            tracing::info!("device link: turned a dialer away: {e}");
            return Ok(None);
        }
    };
    watcher.on_dialed(
        account.to_feed_id(),
        confirm_text(request.confirm(&account)),
    );
    write_frame(
        &mut send,
        &LinkFrame::Me {
            name: name.to_string(),
            kind,
        },
    )
    .await?;
    let got = read_welcome_and_history(&mut send, &mut recv, &account, &request.device).await?;
    Ok(Some(got))
}

/// The new device's half of everything after the approval: the main device's answer, then the
/// history it streams. Shared by both link directions, since `Welcome`, `History` and
/// `HistoryDone` are main → new whoever dialed.
async fn read_welcome_and_history(
    send: &mut SendStream,
    recv: &mut RecvStream,
    account: &PublicKey,
    device: &PublicKey,
) -> Result<Linked, HopError> {
    // The approval may take a while: wait as long as the code lives.
    let wait = Duration::from_millis(device_link::CODE_TTL_MS as u64 + 60_000);
    let welcome = tokio::time::timeout(wait, async {
        loop {
            match read_frame(recv).await {
                Ok(LinkFrame::Waiting) => continue,
                other => return other,
            }
        }
    })
    .await
    .map_err(|_| HopError::invalid("nobody approved this device in time"))??;
    let (devices, pubs, policy) = match welcome {
        LinkFrame::Welcome {
            devices,
            pubs,
            policy,
            ..
        } => (devices, pubs, policy),
        LinkFrame::Denied { reason } => return Err(denied_error(reason)),
        _ => {
            return Err(HopError::invalid(
                "unexpected answer from your other device",
            ));
        }
    };
    // The list must name this device.
    let msg = Message::decode(&devices)?;
    match &msg.content {
        Content::Devices { list } if msg.author == *account && list.is_linked(device) => {}
        _ => {
            return Err(HopError::invalid(
                "your other device sent a bad device list",
            ));
        }
    }
    let mut history = Vec::new();
    loop {
        match read_frame(recv).await? {
            LinkFrame::History(items) => {
                history.extend(items);
                write_frame(
                    send,
                    &LinkFrame::Ack {
                        upto: history.len() as u64,
                    },
                )
                .await?;
            }
            LinkFrame::HistoryDone { .. } => break,
            _ => {
                return Err(HopError::invalid(
                    "unexpected answer from your other device",
                ));
            }
        }
    }
    let _ = send.finish();
    Ok(Linked {
        devices,
        pubs,
        policy,
        history,
    })
}

// ---------------------------------------------------------------- linking: main device

impl HopNode {
    pub(crate) fn is_linked(&self) -> bool {
        self.inner.linked
    }

    fn require_main(&self) -> Result<(), HopError> {
        if self.inner.linked {
            return Err(HopError::invalid("do this on your main device"));
        }
        Ok(())
    }

    fn feed_signer(&self) -> Option<Identity> {
        lock(&self.inner.devices.feed).clone()
    }

    /// main: the sync key, created on first use.
    fn ensure_sync_key(&self) -> Result<Identity, HopError> {
        let mut g = lock(&self.inner.devices.feed);
        if let Some(s) = g.as_ref() {
            return Ok(s.clone());
        }
        let s = Identity::generate();
        write_key_file(&self.inner.dir.join(SYNC_KEY_FILE), &s.seed())?;
        self.store().set_device_feed(Some(s.public()));
        *g = Some(s.clone());
        Ok(s)
    }

    fn current_list(&self) -> Result<Option<DeviceList>, HopError> {
        Ok(self.store().my_device_list()?.map(|(_, l)| l))
    }

    /// main: publishes a new device list.
    fn publish_list(&self, list: DeviceList) -> Result<Message, HopError> {
        list.validate()?;
        let msg = self.publish_raw(Content::Devices { list })?;
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.refresh();
        }
        self.emit(vec![HopEvent::DevicesChanged]);
        Ok(msg)
    }

    /// Handles incoming pairing connections (main device).
    pub(crate) fn spawn_link_server(&self, net: &hop_net::Net) {
        if self.inner.opts.is_pub {
            return;
        }
        let mut rx = net.link_incoming();
        let weak = Arc::downgrade(&self.inner);
        let task = self.inner.handle.spawn(async move {
            while let Some(conn) = rx.recv().await {
                let weak = weak.clone();
                tokio::spawn(async move {
                    let r = link_server(weak, &conn).await;
                    if let Err(e) = r {
                        tracing::info!("device link: {e}");
                    }
                    conn.close(0u32.into(), b"done");
                });
            }
        });
        lock(&self.inner.devices.tasks).push(task);
    }

    fn deny_reason(&self, code_id: &[u8; 8], device: &PublicKey, proof: &[u8; 32]) -> Option<u8> {
        let codes = lock(&self.inner.devices.codes);
        let Some(code) = codes.get(code_id) else {
            return Some(denied::EXPIRED);
        };
        if code.expired(now_ms()) {
            return Some(denied::EXPIRED);
        }
        if !code.check_proof(device, proof) {
            return Some(denied::BAD_PROOF);
        }
        drop(codes);
        let n = self
            .current_list()
            .ok()
            .flatten()
            .map_or(0, |l| l.devices.len());
        if n >= MAX_LINKED_DEVICES {
            return Some(denied::TOO_MANY_DEVICES);
        }
        if lock(&self.inner.devices.approvals).len() >= 2 {
            return Some(denied::BUSY);
        }
        None
    }

    /// main: adds `device` to the account. Returns the signed list.
    fn add_device(
        &self,
        device: PublicKey,
        name: &str,
        kind: u8,
        policy: SessionPolicy,
    ) -> Result<Message, HopError> {
        let s = self.ensure_sync_key()?;
        let mut list = self.current_list()?.unwrap_or(DeviceList {
            version: DEVICES_VERSION,
            sync_key: s.public(),
            devices: Vec::new(),
            revoked: Vec::new(),
            caps: CAP_DEVICE_SLOTS,
        });
        if list.devices.len() >= MAX_LINKED_DEVICES {
            return Err(HopError::invalid("you can link up to 4 devices"));
        }
        let now = now_ms();
        if !list.is_linked(&device) {
            list.revoked.retain(|r| r.key != device);
            list.devices.push(DeviceEntry {
                key: device,
                added_ms: now,
                kind,
            });
        }
        let msg = self.publish_list(list)?;
        {
            let mut store = self.store();
            store.put_session(&device, &policy, now)?;
            store.set_device_name(&DeviceName {
                key: device,
                name: name.to_string(),
                kind,
            })?;
        }
        // Tell every device: its name, its session, and the friend keys it needs.
        let mut items = vec![
            SyncItem::Names(self.store().device_names()?),
            SyncItem::Session {
                device,
                policy,
                set_ms: now,
            },
        ];
        for (author, keys) in self.store().all_friend_keys()? {
            for ks in keys.chunks(hop_proto::friend_keys::MAX_GRANT_KEYS) {
                items.push(SyncItem::FriendKeys {
                    author,
                    keys: ks.to_vec(),
                });
            }
        }
        self.send_sync(items)?;
        Ok(msg)
    }

    fn pub_entries(&self) -> Vec<PubEntry> {
        let pubs = self.store().pubs().unwrap_or_default();
        let addrs = self.store().addrs().unwrap_or_default();
        pubs.into_iter()
            .take(16)
            .map(|(key, _)| {
                let invite = addrs
                    .iter()
                    .find(|(k, _)| *k == key)
                    .map(|(_, b)| b.clone())
                    .and_then(|b| String::from_utf8(b).ok())
                    .and_then(|s| Invite::decode(&s).ok())
                    .map(|i| {
                        Invite {
                            inviter: key,
                            addr: i.addr,
                            nonce: [0; 16],
                            flags: 0,
                        }
                        .encode()
                    });
                PubEntry { key, invite }
            })
            .collect()
    }
}

async fn link_server(weak: std::sync::Weak<Inner>, conn: &Connection) -> Result<(), HopError> {
    let node = || weak.upgrade().map(|inner| HopNode { inner });
    let gone = || HopError::invalid("node stopped");
    let device = PublicKey(*conn.remote_id().as_bytes());
    let (mut send, mut recv) = tokio::time::timeout(LINK_IO_TIMEOUT, conn.accept_bi())
        .await
        .map_err(|_| HopError::invalid("no stream"))?
        .map_err(|e| HopError::Network { msg: e.to_string() })?;
    let first = read_frame(&mut recv).await?;
    let linked = node().ok_or_else(gone)?.inner.linked;
    let (code_id, proof, name, kind) = match first {
        LinkFrame::Hello {
            code_id,
            proof,
            name,
            kind,
            ..
        } if !linked => (code_id, proof, name, kind),
        // The main device hands its role to this (linked) device.
        LinkFrame::HandoverOffer { handover, head } if linked => {
            return handover_target(weak, device, &mut send, &mut recv, handover, head).await;
        }
        _ => return Err(HopError::invalid("unexpected first frame")),
    };
    let new = Pairing { device, name, kind };
    let rx = {
        let n = node().ok_or_else(gone)?;
        if let Some(reason) = n.deny_reason(&code_id, &device, &proof) {
            write_frame(&mut send, &LinkFrame::Denied { reason }).await?;
            let _ = send.finish();
            return Ok(());
        }
        let confirm = lock(&n.inner.devices.codes)
            .get(&code_id)
            .map(|c| c.confirm(&device))
            .unwrap_or_default();
        n.ask_approval(&new, confirm)
    };
    write_frame(&mut send, &LinkFrame::Waiting).await?;
    let (hist, policy) = match wait_approval(&weak, device, rx).await {
        Ok(decided) => decided,
        Err(reason) => {
            write_frame(&mut send, &LinkFrame::Denied { reason }).await?;
            let _ = send.finish();
            return Ok(());
        }
    };
    // Approved: the code is used up.
    if let Some(n) = node() {
        lock(&n.inner.devices.codes).remove(&code_id);
    }
    serve_approval(&weak, &new, hist, policy, &mut send, &mut recv).await
}

impl HopNode {
    /// main: registers `device` as waiting for the user's decision and raises the approval
    /// sheet. Both link directions use it, so both show the same sheet.
    fn ask_approval(
        &self,
        new: &Pairing,
        confirm: u32,
    ) -> tokio::sync::oneshot::Receiver<Approval> {
        let (tx, rx) = tokio::sync::oneshot::channel();
        lock(&self.inner.devices.approvals).insert(new.device, tx);
        self.emit(vec![HopEvent::DeviceLinkRequest {
            device: new.device.to_feed_id(),
            name: new.name.clone(),
            kind: new.kind,
            confirm_code: confirm_text(confirm),
        }]);
        rx
    }
}

/// main: waits for the user's decision on `device` (10 minutes, as long as a code lives).
/// `Err` is the [`denied`] reason to answer with.
async fn wait_approval(
    weak: &std::sync::Weak<Inner>,
    device: PublicKey,
    rx: tokio::sync::oneshot::Receiver<Approval>,
) -> Result<(u8, SessionPolicy), u8> {
    let decision =
        tokio::time::timeout(Duration::from_millis(device_link::CODE_TTL_MS as u64), rx).await;
    if let Some(inner) = weak.upgrade() {
        lock(&inner.devices.approvals).remove(&device);
    }
    match decision {
        Ok(Ok(Approval::Approve { history, policy })) => Ok((history, policy)),
        Ok(Ok(Approval::Deny)) | Ok(Err(_)) => Err(denied::DECLINED),
        Err(_) => Err(denied::EXPIRED),
    }
}

/// main: adds the approved device to the account, welcomes it and streams the history the
/// user chose. Everything from the approval on is main → new whoever dialed, so both link
/// directions share this.
async fn serve_approval(
    weak: &std::sync::Weak<Inner>,
    new: &Pairing,
    hist: u8,
    policy: SessionPolicy,
    send: &mut SendStream,
    recv: &mut RecvStream,
) -> Result<(), HopError> {
    let node = || weak.upgrade().map(|inner| HopNode { inner });
    let gone = || HopError::invalid("node stopped");
    let (welcome, items) = {
        let n = node().ok_or_else(gone)?;
        let h = n.inner.handle.clone();
        let n2 = HopNode {
            inner: n.inner.clone(),
        };
        let (device, name2, kind) = (new.device, new.name.clone(), new.kind);
        let msg = h
            .spawn_blocking(move || n2.add_device(device, &name2, kind, policy))
            .await
            .map_err(|_| gone())??;
        let since = match hist {
            history::NONE => i64::MAX,
            history::ALL => 0,
            _ => now_ms() - 90 * 24 * 3600 * 1000,
        };
        let items = if since == i64::MAX {
            Vec::new()
        } else {
            n.store().openable_private(since, 50_000)?
        };
        let head = n.store().head(&n.inner.me)?.map_or(0, |h| h.0);
        (
            LinkFrame::Welcome {
                devices: msg.raw,
                account_head: head,
                pubs: n.pub_entries(),
                history: hist,
                policy,
            },
            items,
        )
    };
    write_frame(send, &welcome).await?;
    let mut sent = 0u64;
    for batch in items.chunks(device_link::MAX_HISTORY_BATCH) {
        // Keep each frame under the size limit.
        let mut part: Vec<OpenedItem> = Vec::new();
        let mut size = 0usize;
        for it in batch {
            if size + it.plain.len() + 128 > device_link::MAX_FRAME / 2 && !part.is_empty() {
                write_frame(send, &LinkFrame::History(std::mem::take(&mut part))).await?;
                size = 0;
                let _ = read_frame(recv).await?;
            }
            size += it.plain.len() + 128;
            part.push(it.clone());
        }
        if !part.is_empty() {
            write_frame(send, &LinkFrame::History(part)).await?;
            let _ = read_frame(recv).await?;
        }
        sent += batch.len() as u64;
    }
    write_frame(send, &LinkFrame::HistoryDone { items: sent }).await?;
    let _ = send.finish();
    let _ = tokio::time::timeout(Duration::from_secs(5), send.stopped()).await;
    Ok(())
}

// ------------------------------------------------------------------- sync records

impl HopNode {
    /// Publishes own-device sync items in this installation's device feed, sealed to the
    /// account and its current devices. No-op without linked devices.
    pub(crate) fn send_sync(&self, items: Vec<SyncItem>) -> Result<(), HopError> {
        if items.is_empty() {
            return Ok(());
        }
        let Some(list) = self.current_list()? else {
            return Ok(());
        };
        let signer = match self.feed_signer() {
            Some(s) => s,
            None if !self.inner.linked => self.ensure_sync_key()?,
            None => return Err(HopError::invalid("this device has no device key")),
        };
        let account = self.inner.me;
        let recipients = list.sync_recipients(&account);
        let mut chunks: Vec<Vec<SyncItem>> = items
            .chunks(ITEMS_PER_RECORD.min(MAX_SYNC_ITEMS))
            .map(|c| c.to_vec())
            .collect();
        while let Some(chunk) = chunks.pop() {
            let plain = SyncPlain::new(account, signer.public(), &chunk)?;
            let envelope = match seal_sync(&signer, &recipients, &plain) {
                Ok(e) => e,
                Err(hop_proto::ProtoError::TooLarge) if chunk.len() > 1 => {
                    let mid = chunk.len() / 2;
                    chunks.push(chunk[mid..].to_vec());
                    chunks.push(chunk[..mid].to_vec());
                    continue;
                }
                Err(hop_proto::ProtoError::TooLarge) => {
                    tracing::warn!("device sync: an item is too large to send");
                    continue;
                }
                Err(e) => return Err(e.into()),
            };
            let msg = match self
                .store()
                .publish_feed(&signer, Content::DeviceSync { envelope })
            {
                Ok(m) => m,
                Err(hop_store::StoreError::Invalid(hop_proto::ProtoError::TooLarge))
                    if chunk.len() > 1 =>
                {
                    let mid = chunk.len() / 2;
                    chunks.push(chunk[mid..].to_vec());
                    chunks.push(chunk[..mid].to_vec());
                    continue;
                }
                Err(e) => return Err(e.into()),
            };
            if let Some(net) = lock(&self.inner.net).as_ref() {
                net.announce(&msg, false);
            }
        }
        Ok(())
    }

    /// main: hands my devices the friend keys of `authors` (they can't open grants sealed
    /// to the account).
    pub(crate) fn sync_friend_keys_of(&self, authors: &[PublicKey]) {
        if self.inner.linked || authors.is_empty() || !self.has_linked_devices() {
            return;
        }
        let Ok(all) = self.store().all_friend_keys() else {
            return;
        };
        let mut items = Vec::new();
        for (author, keys) in all {
            if authors.contains(&author) {
                for ks in keys.chunks(hop_proto::friend_keys::MAX_GRANT_KEYS) {
                    items.push(SyncItem::FriendKeys {
                        author,
                        keys: ks.to_vec(),
                    });
                }
            }
        }
        if let Err(e) = self.send_sync(items) {
            tracing::debug!("device sync: friend keys: {e}");
        }
    }

    fn has_linked_devices(&self) -> bool {
        self.current_list()
            .ok()
            .flatten()
            .is_some_and(|l| !l.devices.is_empty())
    }

    /// main: forwards what my linked devices can't open themselves (messages from older apps,
    /// or sealed before a device was linked).
    pub(crate) fn forward_to_devices(&self, msgs: &[Message]) {
        if self.inner.linked || msgs.is_empty() {
            return;
        }
        let Ok(Some(list)) = self.current_list() else {
            return;
        };
        if list.devices.is_empty() {
            return;
        }
        let mut items = Vec::new();
        {
            let store = self.store();
            for m in msgs {
                if !needs_forward(&store, &list, m) {
                    continue;
                }
                if let Ok(Some(item)) = store.open_for_forward(m) {
                    items.push(SyncItem::Opened(item));
                }
            }
        }
        if let Err(e) = self.send_sync(items) {
            tracing::warn!("device sync: forwarding failed: {e}");
        }
    }

    /// Forwards new private and group messages among `ids` (held here).
    pub(crate) fn forward_ids(&self, ids: &[MsgId]) {
        if self.inner.linked || ids.is_empty() || !self.has_linked_devices() {
            return;
        }
        let msgs: Vec<Message> = {
            let store = self.store();
            ids.iter()
                .filter_map(|id| store.message(id).ok().flatten())
                .collect()
        };
        self.forward_to_devices(&msgs);
    }

    /// Tells my other devices that I read `key` up to now.
    pub(crate) fn sync_read(&self, convo: Convo) {
        if !self.has_linked_devices() {
            return;
        }
        let sort_ts = self.store().convo_latest(&convo).unwrap_or(0);
        if sort_ts == 0 {
            return;
        }
        let _ = self.store().set_read_mark(&convo, sort_ts);
        if let Err(e) = self.send_sync(vec![SyncItem::ReadUpTo { convo, sort_ts }]) {
            tracing::debug!("device sync: read mark: {e}");
        }
    }

    pub(crate) fn sync_read_chat(&self, key: &ChatKey) {
        self.sync_read(match key {
            ChatKey::Direct(p) => Convo::Dm(*p),
            ChatKey::Group(g) => Convo::Group(*g),
        });
    }
}

fn needs_forward(store: &Store, list: &DeviceList, m: &Message) -> bool {
    let recent = list
        .devices
        .iter()
        .any(|d| d.added_ms > m.ts.saturating_sub(FORWARD_RECENT_MS));
    match &m.content {
        Content::Dm { envelope } => {
            recent || envelope.first() != Some(&hop_proto::dm::VERSION_MULTI)
        }
        Content::GroupMsg { .. } => {
            if recent || !store.has_device_list(&m.author).unwrap_or(false) {
                return true;
            }
            // Within the 32 slots?
            let members = hop_proto::group::open_plaintext(
                store.identity(),
                match &m.content {
                    Content::GroupMsg { envelope } => envelope,
                    _ => unreachable!(),
                },
            )
            .and_then(|(v, p)| hop_proto::group::open_plain(&m.author, v, &p))
            .and_then(|o| {
                let gid = match o {
                    hop_proto::group::OpenedGroup::V1(p) => p.group_id,
                    hop_proto::group::OpenedGroup::Chat(p) => p.group_id,
                };
                store.group_state(&gid).ok().flatten().map(|s| s.members)
            });
            let Some(members) = members else {
                return true;
            };
            let parties = hop_proto::devices::group_parties(&m.author, &members, &|a| {
                store.linked_devices_of(a).unwrap_or_default()
            });
            list.devices.iter().any(|d| !parties.contains(&d.key))
        }
        _ => false,
    }
}

// ------------------------------------------------------------------ requests (linked)

/// The post row of `msg`, or for a linked device's pending post (seq 0), a stand-in built
/// from its content.
pub(crate) fn post_row(store: &Store, msg: &Message) -> Result<hop_store::PostRow, HopError> {
    if let Some(row) = store.post(&msg.id)? {
        return Ok(row);
    }
    match &msg.content {
        Content::Post {
            text,
            reply_to,
            root,
            quote,
            ..
        } if msg.seq == 0 => Ok(hop_store::PostRow {
            id: msg.id,
            author: msg.author,
            seq: 0,
            ts: msg.ts,
            sort_ts: msg.ts,
            text: Some(text.clone()),
            reply_to: *reply_to,
            root: *root,
            quote: *quote,
            deleted: false,
        }),
        _ => Err(HopError::NotFound),
    }
}

/// A short description of a request, for the pending list.
fn summary(item: &SyncItem) -> String {
    let SyncItem::Request { ops, .. } = item else {
        return "Request".into();
    };
    match ops.first() {
        Some(Op::Publish(b)) => match Content::from_bytes(b).map(|c| c.kind()) {
            Some(ContentKind::Post) => "Post".into(),
            Some(ContentKind::Like) => "Like".into(),
            Some(ContentKind::Follow) => "Follow".into(),
            Some(ContentKind::Profile) => "Profile".into(),
            _ => "Update".into(),
        },
        Some(Op::SendDm { .. }) => "Message".into(),
        Some(Op::SendGroup { .. }) => "Group message".into(),
        Some(Op::SealedPost(_)) => "Photo post".into(),
        Some(Op::AcceptInvite(_)) => "Invite".into(),
        Some(Op::Birthday(_)) => "Birthday".into(),
        None => "Request".into(),
    }
}

impl HopNode {
    /// linked: asks the main device to do `ops`. Returns the placeholder ids of their
    /// messages, in op order.
    pub(crate) fn device_request(&self, ops: Vec<Op>) -> Result<Vec<MsgId>, HopError> {
        let mut id = [0u8; 16];
        hop_proto::keys::random_bytes(&mut id);
        let n = ops.len();
        let item = SyncItem::Request {
            id,
            created_ms: now_ms(),
            ops,
        };
        item.validate()?;
        self.store().add_request(&id, now_ms(), &item)?;
        self.send_sync(vec![item])?;
        self.emit(vec![HopEvent::DeviceRequestsChanged]);
        Ok((0..n).map(|i| placeholder(&id, i as u8)).collect())
    }

    /// linked: a stand-in for a message the main device will publish.
    pub(crate) fn pending_message(&self, content: Content, id: MsgId) -> Message {
        Message {
            author: self.inner.me,
            seq: 0,
            prev: None,
            ts: now_ms(),
            content,
            sig: hop_proto::Signature([0; 64]),
            raw: Vec::new(),
            id,
        }
    }

    /// linked: `publish` becomes a request.
    pub(crate) fn request_publish(&self, content: Content) -> Result<Message, HopError> {
        if matches!(
            content.kind(),
            ContentKind::Devices
                | ContentKind::DeviceSync
                | ContentKind::Handover
                | ContentKind::HandoverCancelled
        ) {
            return Err(HopError::invalid("do this on your main device"));
        }
        let bytes = content.to_bytes()?;
        let ids = self.device_request(vec![Op::Publish(bytes)])?;
        Ok(self.pending_message(content, ids[0]))
    }

    /// linked: a chat body becomes a request.
    pub(crate) fn request_chat(&self, key: &ChatKey, body: ChatBody) -> Result<Message, HopError> {
        let op = match key {
            ChatKey::Direct(to) => Op::SendDm { to: *to, body },
            ChatKey::Group(g) => Op::SendGroup {
                group: *g,
                body: GroupOp::Chat(body),
            },
        };
        let ids = self.device_request(vec![op])?;
        let msg = self.pending_message(
            Content::Dm {
                envelope: Vec::new(),
            },
            ids[0],
        );
        self.emit(vec![match key {
            ChatKey::Direct(p) => HopEvent::MessagesChanged {
                with_feed: p.to_feed_id(),
            },
            ChatKey::Group(g) => HopEvent::GroupsChanged { group_id: hex(g) },
        }]);
        Ok(msg)
    }
}

// --------------------------------------------------------------------- the inbox

impl HopNode {
    /// Acts on own-device sync items waiting in the store.
    pub(crate) fn process_device_inbox(&self) {
        if self.frozen() {
            return; // requests wait until the handover ends
        }
        let _g = lock(&self.inner.devices.inbox);
        loop {
            let items = match self.store().sync_inbox(32) {
                Ok(i) => i,
                Err(e) => {
                    tracing::warn!("device sync: {e}");
                    return;
                }
            };
            if items.is_empty() {
                return;
            }
            let own = self.feed_signer().map(|s| s.public());
            for it in items {
                if Some(it.writer) != own {
                    self.apply_inbox_item(it.writer, it.item);
                }
                let _ = self.store().sync_inbox_done(it.id);
                if self.wiped() {
                    return;
                }
            }
        }
    }

    fn wiped(&self) -> bool {
        !self.inner.dir.join(crate::node::IDENTITY_FILE).exists()
    }

    fn apply_inbox_item(&self, writer: PublicKey, item: SyncItem) {
        let me_dev = self.feed_signer().map(|s| s.public());
        match item {
            SyncItem::Request { .. } if !self.inner.linked => self.execute_request(writer, item),
            SyncItem::Result { id, outcome } if self.inner.linked => {
                if let Outcome::Done(ids) = &outcome {
                    let mut store = self.store();
                    for (i, real) in ids.iter().enumerate() {
                        if let Some(real) = real {
                            let _ = store.map_placeholder(&placeholder(&id, i as u8), real);
                        }
                    }
                }
                let _ = self.store().set_request_result(&id, &outcome, None);
                self.emit(vec![
                    HopEvent::DeviceRequestsChanged,
                    HopEvent::TimelineChanged,
                ]);
            }
            SyncItem::Wipe { device } if self.inner.linked && Some(device) == me_dev => {
                self.wipe_here("this device was signed out from your main device");
            }
            SyncItem::Session {
                device,
                policy,
                set_ms,
            } => {
                let _ = self.store().put_session(&device, &policy, set_ms);
                self.emit(vec![HopEvent::DevicesChanged]);
                if self.inner.linked && Some(device) == me_dev {
                    self.check_session();
                }
            }
            SyncItem::SignedOut { device, .. } if !self.inner.linked && device == writer => {
                if let Err(e) = self.revoke(device, false) {
                    tracing::warn!("device sync: sign-out: {e}");
                }
            }
            SyncItem::Pubs(pubs) if self.inner.linked => {
                let mut store = self.store();
                for p in &pubs {
                    let _ = add_pub(&mut store, p);
                }
                drop(store);
                if let Some(net) = lock(&self.inner.net).as_ref() {
                    net.refresh();
                }
            }
            SyncItem::Handover { .. } => self.handover_item(writer, item),
            _ => {}
        }
    }

    /// main: does what a linked device asked, once, and answers.
    fn execute_request(&self, writer: PublicKey, item: SyncItem) {
        let SyncItem::Request { id, ops, .. } = &item else {
            return;
        };
        // A repeat (a retry, or a record seen twice): answer with the stored result.
        if let Ok(Some(row)) = self.store().request(id)
            && let Some(outcome) = row.result
        {
            let _ = self.send_sync(vec![SyncItem::Result { id: *id, outcome }]);
            return;
        }
        let mut done: Vec<Option<MsgId>> = Vec::new();
        let mut outcome = None;
        // Photos and attachments are on the device that asked: fetch them first.
        if let Err(e) = self.fetch_request_blobs(writer, ops) {
            outcome = Some(Outcome::Failed {
                op: 0,
                reason: e.to_string().chars().take(200).collect(),
            });
        }
        let ops: &[Op] = if outcome.is_some() { &[] } else { ops };
        for (i, op) in ops.iter().enumerate() {
            let mut op = op.clone();
            let store_ref = &self.inner.store;
            let known = |p: &MsgId| lock(store_ref).resolve_placeholder(p).ok().flatten();
            let r = resolve_op(&mut op, &known)
                .map_err(HopError::from)
                .and_then(|_| self.execute_op(op));
            match r {
                Ok(real) => {
                    if let Some(real) = real {
                        let _ = self
                            .store()
                            .map_placeholder(&placeholder(id, i as u8), &real);
                    }
                    done.push(real);
                }
                Err(e) => {
                    outcome = Some(Outcome::Failed {
                        op: i as u8,
                        reason: e.to_string().chars().take(200).collect(),
                    });
                    break;
                }
            }
        }
        let outcome = outcome.unwrap_or(Outcome::Done(done));
        tracing::debug!(?writer, "device request done: {outcome:?}");
        let _ = self.store().set_request_result(id, &outcome, Some(&item));
        if let Err(e) = self.send_sync(vec![SyncItem::Result { id: *id, outcome }]) {
            tracing::warn!("device sync: result: {e}");
        }
    }

    /// main: fetches the blobs `ops` refer to from `writer` (up to 60 s), and pins them.
    fn fetch_request_blobs(&self, writer: PublicKey, ops: &[Op]) -> Result<(), HopError> {
        let mut want: Vec<([u8; 32], u32)> = Vec::new();
        for op in ops {
            match op {
                Op::Publish(bytes) => {
                    if let Some(Content::Post { images, .. }) = Content::from_bytes(bytes) {
                        want.extend(images.iter().map(|i| (i.hash, i.size)));
                    }
                }
                Op::SendDm {
                    body: ChatBody::Message(m),
                    ..
                }
                | Op::SendGroup {
                    body: GroupOp::Chat(ChatBody::Message(m)),
                    ..
                } => want.extend(m.media.iter().map(|x| (x.hash, x.size))),
                _ => {}
            }
        }
        want.retain(|(h, _)| !self.blobs().has(h));
        if want.is_empty() {
            return Ok(());
        }
        for (h, size) in &want {
            self.with_net(|n| n.fetch_blob(*h, *size, vec![writer]));
        }
        let deadline = std::time::Instant::now() + Duration::from_secs(60);
        loop {
            let missing = want.iter().filter(|(h, _)| !self.blobs().has(h)).count();
            if missing == 0 {
                break;
            }
            if std::time::Instant::now() >= deadline {
                return Err(HopError::invalid(
                    "the photos didn't arrive from your other device; try again",
                ));
            }
            std::thread::sleep(Duration::from_millis(200));
        }
        let mut blobs = self.blobs();
        for (h, _) in &want {
            blobs.pin(h);
        }
        Ok(())
    }

    fn execute_op(&self, op: Op) -> Result<Option<MsgId>, HopError> {
        Ok(match op {
            Op::Publish(bytes) => {
                let content =
                    Content::from_bytes(&bytes).ok_or_else(|| HopError::invalid("bad content"))?;
                if (60..=69).contains(&(content.kind() as u32)) {
                    return Err(HopError::invalid("not allowed from a linked device"));
                }
                let msg = self.publish(content)?;
                Some(msg.id)
            }
            Op::SendDm { to, body } => Some(self.send_chat_body(&ChatKey::Direct(to), body)?.id),
            Op::SendGroup {
                group,
                body: GroupOp::Chat(body),
            } => Some(self.send_chat_body(&ChatKey::Group(group), body)?.id),
            Op::SendGroup {
                group,
                body: GroupOp::Event { body, epoch, to },
            } => Some(self.send_group(group, epoch, body, &to)?.id),
            Op::AcceptInvite(code) => {
                self.accept_invite(code)?;
                None
            }
            Op::Birthday(date) => {
                self.set_birthday(date.map(|(day, month)| crate::BirthdayView { day, month }))?;
                None
            }
            Op::SealedPost(_) => {
                return Err(HopError::invalid(
                    "post photos for friends from your main device",
                ));
            }
        })
    }
}

// -------------------------------------------------------------- revoke and sign-out

impl HopNode {
    /// main: removes `device` from the account. With `wipe`, tells it to erase itself first.
    fn revoke(&self, device: PublicKey, wipe: bool) -> Result<(), HopError> {
        self.require_main()?;
        let Some(mut list) = self.current_list()? else {
            return Err(HopError::NotFound);
        };
        if !list.is_linked(&device) {
            return Err(HopError::NotFound);
        }
        if wipe {
            self.send_sync(vec![SyncItem::Wipe { device }])?;
        }
        let last_seq = self.store().head(&device)?.map_or(0, |h| h.0);
        list.devices.retain(|d| d.key != device);
        list.revoked.push(Revoked {
            key: device,
            last_seq,
            at_ms: now_ms(),
        });
        if list.revoked.len() > MAX_REVOKED {
            let extra = list.revoked.len() - MAX_REVOKED;
            list.revoked.drain(..extra);
        }
        self.publish_list(list)?;
        Ok(())
    }

    /// linked: erases this installation (keys, database, files) and stops.
    pub(crate) fn wipe_here(&self, reason: &str) {
        if !self.inner.linked && !self.handed_over() {
            return;
        }
        tracing::info!("device: wiping ({reason})");
        let dir = self.inner.dir.clone();
        let _ = std::fs::remove_file(dir.join(crate::node::IDENTITY_FILE));
        let _ = std::fs::remove_file(dir.join(ACCOUNT_FILE));
        let _ = std::fs::remove_file(dir.join(SYNC_KEY_FILE));
        let _ = std::fs::remove_file(dir.join(PENDING_MAIN_FILE));
        self.emit(vec![HopEvent::Wiped {
            reason: reason.to_string(),
        }]);
        let weak = Arc::downgrade(&self.inner);
        // Stop off this thread: we may be on the event pump.
        std::thread::spawn(move || {
            if let Some(inner) = weak.upgrade() {
                let node = HopNode { inner };
                node.stop();
                drop(node);
            }
            for f in [crate::node::DB_FILE, "hop.db-wal", "hop.db-shm"] {
                let _ = std::fs::remove_file(dir.join(f));
            }
            let _ = std::fs::remove_dir_all(dir.join(crate::node::BLOBS_DIR));
            let _ = std::fs::remove_dir_all(dir.join("files"));
        });
    }

    /// linked: checks the session; signs out when it is over.
    pub(crate) fn check_session(&self) {
        if !self.inner.linked || self.wiped() {
            return;
        }
        if let Some(left) = self.session_left_inner()
            && left <= 0
        {
            self.sign_out_inner("this device's session ended");
        }
    }

    fn session_left_inner(&self) -> Option<i64> {
        let me = self.feed_signer()?.public();
        let (policy, _) = self.store().session(&me).ok().flatten()?;
        let linked_at = self.meta_ms(META_LINKED_AT)?;
        let used = self
            .inner
            .devices
            .last_used
            .load(Ordering::Relaxed)
            .max(self.meta_ms(META_LAST_USED).unwrap_or(linked_at));
        let ends = [policy.expires_at(linked_at), policy.idle_at(used)]
            .into_iter()
            .flatten()
            .min()?;
        Some(ends - now_ms())
    }

    fn meta_ms(&self, key: &str) -> Option<i64> {
        self.store()
            .meta_get(key)
            .ok()
            .flatten()
            .and_then(|b| <[u8; 8]>::try_from(b.as_slice()).ok())
            .map(i64::from_be_bytes)
    }

    fn sign_out_inner(&self, reason: &str) {
        let me = match self.feed_signer() {
            Some(s) => s.public(),
            None => return,
        };
        let _ = self.send_sync(vec![SyncItem::SignedOut {
            device: me,
            at_ms: now_ms(),
        }]);
        // Give the record a moment to reach a peer.
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.refresh();
        }
        let weak = Arc::downgrade(&self.inner);
        let reason = reason.to_string();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_secs(2));
            if let Some(inner) = weak.upgrade() {
                HopNode { inner }.wipe_here(&reason);
            }
        });
    }

    /// main: revokes devices whose sessions ended (with a day's grace on idle limits, as the
    /// device may simply be offline).
    fn enforce_sessions(&self) {
        if self.inner.linked {
            return;
        }
        let Ok(Some(list)) = self.current_list() else {
            return;
        };
        let now = now_ms();
        for d in &list.devices {
            let Ok(Some((policy, _))) = self.store().session(&d.key) else {
                continue;
            };
            let used = self
                .store()
                .device_last_active(&d.key)
                .ok()
                .flatten()
                .unwrap_or(d.added_ms)
                .max(d.added_ms);
            if policy.expired(now, d.added_ms, used, IDLE_GRACE_MS) {
                tracing::info!("device session ended: revoking {:?}", d.key);
                let _ = self.revoke(d.key, true);
            }
        }
    }

    /// Starts the periodic session check and processes anything already waiting.
    pub(crate) fn spawn_device_tasks(&self) {
        let weak = Arc::downgrade(&self.inner);
        let task = self.inner.handle.spawn(async move {
            let mut tick = tokio::time::interval(SESSION_CHECK);
            loop {
                tick.tick().await;
                let Some(inner) = weak.upgrade() else {
                    return;
                };
                let _ = tokio::task::spawn_blocking(move || {
                    let node = HopNode { inner };
                    node.process_device_inbox();
                    node.check_session();
                    node.enforce_sessions();
                })
                .await;
            }
        });
        lock(&self.inner.devices.tasks).push(task);
    }
}

// ------------------------------------------------------------------- handover (4b)

/// target: the account seed, held inactive until the old main device says `Go`.
pub(crate) const PENDING_MAIN_FILE: &str = "pending-main.key";
/// main: the device the main role is moving to (frozen while set).
const META_HANDOVER_TO: &str = "handover_to";
/// main: the seed is gone; this installation no longer writes.
const META_HANDED_OVER: &str = "handover_done";
/// new main: the device list to publish first, after the restart with the account key.
pub(crate) const META_HANDOVER_LIST: &str = "handover_list";
const HANDOVER_TIMEOUT: Duration = Duration::from_secs(90);

/// Handover progress, for the app.
pub mod handover_state {
    /// old main: frozen, offering the role.
    pub const OFFERING: &str = "offering";
    /// old main: done; this device erases itself.
    pub const HANDED_OVER: &str = "handed_over";
    /// target: has the inactive seed, waiting for `Go`.
    pub const WAITING_GO: &str = "waiting_go";
    /// target: is the main device now; reopen the node.
    pub const RESTART: &str = "restart";
    /// old main: cancelled; back to normal.
    pub const CANCELLED: &str = "cancelled";
}

impl HopNode {
    /// main: publishing is frozen during a handover.
    pub(crate) fn frozen(&self) -> bool {
        !self.inner.linked
            && self
                .store()
                .meta_get(META_HANDOVER_TO)
                .ok()
                .flatten()
                .is_some()
    }

    fn handed_over(&self) -> bool {
        self.store()
            .meta_get(META_HANDED_OVER)
            .ok()
            .flatten()
            .is_some()
    }

    fn handover_item(&self, _writer: PublicKey, _item: SyncItem) {
        // Other devices learn the new main from the account feed (its node key is the
        // account key, so they reach it as before); nothing to do.
        self.emit(vec![HopEvent::DevicesChanged]);
    }

    /// target: the old main device cancelled before handing the seed over for good.
    pub(crate) fn handover_cancelled(&self, msg_id: &MsgId) {
        if !self.inner.linked {
            return;
        }
        let me = self.feed_signer().map(|s| s.public());
        let Ok(Some(m)) = self.store().message(msg_id) else {
            return;
        };
        if let Content::HandoverCancelled { to } = m.content
            && Some(to) == me
            && m.author == self.inner.me
        {
            let _ = std::fs::remove_file(self.inner.dir.join(PENDING_MAIN_FILE));
            self.emit(vec![HopEvent::HandoverState {
                state: handover_state::CANCELLED.into(),
            }]);
        }
    }

    /// target: becomes the main device with `seed`: writes the account key as this node's
    /// key and prepares the first device list. The app reopens the node afterwards.
    fn activate_main(&self, seed: &[u8; 32]) -> Result<(), HopError> {
        let account = Identity::from_seed(seed);
        if account.public() != self.inner.me {
            return Err(HopError::invalid("that is not this account's key"));
        }
        let me_dev = self.feed_signer().ok_or(HopError::NotFound)?.public();
        let list = self.current_list()?.ok_or(HopError::NotFound)?;
        let new_sync = Identity::generate();
        let store = self.store();
        let head = |k: &PublicKey| store.head(k).ok().flatten().map_or(0, |h| h.0);
        let mut next = list.clone();
        next.sync_key = new_sync.public();
        next.devices.retain(|d| d.key != me_dev);
        let now = now_ms();
        for (key, last_seq) in [
            (me_dev, head(&me_dev)),
            (list.sync_key, head(&list.sync_key)),
        ] {
            next.revoked.retain(|r| r.key != key);
            next.revoked.push(Revoked {
                key,
                last_seq,
                at_ms: now,
            });
        }
        if next.revoked.len() > MAX_REVOKED {
            let extra = next.revoked.len() - MAX_REVOKED;
            next.revoked.drain(..extra);
        }
        next.validate()?;
        let bytes = postcard::to_allocvec(&next).map_err(|e| HopError::invalid(e.to_string()))?;
        drop(store);
        self.store().meta_set(META_HANDOVER_LIST, &bytes)?;
        let dir = &self.inner.dir;
        write_key_file(&dir.join(SYNC_KEY_FILE), &new_sync.seed())?;
        write_key_file(&dir.join(crate::node::IDENTITY_FILE), seed)?;
        let _ = std::fs::remove_file(dir.join(ACCOUNT_FILE));
        let _ = std::fs::remove_file(dir.join(PENDING_MAIN_FILE));
        self.emit(vec![HopEvent::HandoverState {
            state: handover_state::RESTART.into(),
        }]);
        Ok(())
    }

    /// new main, after the restart: publishes the device list prepared on activation.
    pub(crate) fn finish_activation(&self) -> Result<(), HopError> {
        if self.inner.linked {
            return Ok(());
        }
        let Some(bytes) = self.store().meta_get(META_HANDOVER_LIST)? else {
            return Ok(());
        };
        if let Ok(list) = postcard::from_bytes::<DeviceList>(&bytes) {
            self.store().publish(Content::Devices { list })?;
        }
        self.store().meta_delete(META_HANDOVER_LIST)?;
        Ok(())
    }
}

/// old main: runs the handover to `target` (docs/MULTI_DEVICE.md 9.3).
async fn handover_main(weak: std::sync::Weak<Inner>, target: PublicKey) -> Result<(), HopError> {
    let node = || weak.upgrade().map(|inner| HopNode { inner });
    let gone = || HopError::invalid("node stopped");
    let blocking = |f: Box<dyn FnOnce(HopNode) -> Result<(), HopError> + Send>| {
        let n = node();
        async move {
            let n = n.ok_or_else(gone)?;
            tokio::task::spawn_blocking(move || f(n))
                .await
                .map_err(|_| gone())?
        }
    };
    // 1-2. Freeze and publish the last record (once; a retry reuses it).
    let (handover, head) = {
        let n = node().ok_or_else(gone)?;
        let mut store = n.store();
        let existing = store.meta_get(META_HANDOVER_TO)?;
        if existing.as_deref().is_some_and(|b| b != target.0) {
            return Err(HopError::invalid(
                "another handover is under way; cancel it first",
            ));
        }
        store.meta_set(META_HANDOVER_TO, &target.0)?;
        let (seq, id, _) = store.head(&n.inner.me)?.ok_or(HopError::NotFound)?;
        let last = store.message(&id)?.ok_or(HopError::NotFound)?;
        let msg = match last.content {
            Content::Handover { to, .. } if to == target => last,
            _ => {
                let m = store.publish(Content::Handover {
                    to: target,
                    at_ms: now_ms(),
                })?;
                let _ = seq;
                m
            }
        };
        drop(store);
        if let Some(net) = lock(&n.inner.net).as_ref() {
            net.announce(&msg, false);
        }
        let _ = n.send_sync(vec![SyncItem::Handover {
            to: target,
            account_seq: msg.seq,
        }]);
        n.emit(vec![HopEvent::HandoverState {
            state: handover_state::OFFERING.into(),
        }]);
        (msg.raw.clone(), msg.seq)
    };
    // 3. Offer.
    let conn = {
        let n = node().ok_or_else(gone)?;
        let net = lock(&n.inner.net)
            .as_ref()
            .map(|n| n.handle())
            .ok_or_else(|| HopError::Network {
                msg: "go online first".into(),
            })?;
        drop(n);
        net.connect_alpn(target, device_link::ALPN, None, Duration::from_secs(20))
            .await
            .ok_or_else(|| HopError::Network {
                msg: "can't reach your other device".into(),
            })?
    };
    let r = async {
        let (mut send, mut recv) = conn
            .open_bi()
            .await
            .map_err(|e| HopError::Network { msg: e.to_string() })?;
        write_frame(&mut send, &LinkFrame::HandoverOffer { handover, head }).await?;
        match tokio::time::timeout(HANDOVER_TIMEOUT, read_frame(&mut recv)).await {
            Ok(Ok(LinkFrame::Ready)) => {}
            Ok(Ok(LinkFrame::Abort { .. })) => {
                return Err(HopError::invalid("your other device stopped the move"));
            }
            _ => return Err(HopError::invalid("your other device didn't get ready")),
        }
        // 4. Seed.
        let seed = {
            let n = node().ok_or_else(gone)?;
            *n.inner.identity.seed()
        };
        write_frame(&mut send, &LinkFrame::HandoverSeed { seed }).await?;
        match read_frame(&mut recv).await? {
            LinkFrame::Have => {}
            _ => return Err(HopError::invalid("your other device didn't take the key")),
        }
        // 5. Delete, then Go. From here on this installation never writes again.
        blocking(Box::new(|n: HopNode| {
            n.store().meta_set(META_HANDED_OVER, b"1")?;
            std::fs::remove_file(n.inner.dir.join(crate::node::IDENTITY_FILE))?;
            Ok(())
        }))
        .await?;
        write_frame(&mut send, &LinkFrame::Go).await?;
        let _ = send.finish();
        let _ = tokio::time::timeout(Duration::from_secs(5), send.stopped()).await;
        Ok(())
    }
    .await;
    conn.close(0u32.into(), b"done");
    r?;
    if let Some(n) = node() {
        n.emit(vec![HopEvent::HandoverState {
            state: handover_state::HANDED_OVER.into(),
        }]);
        n.wipe_here("your other device is now your main device");
    }
    Ok(())
}

/// target: takes the main role over (docs/MULTI_DEVICE.md 9.3, steps 3 to 6).
async fn handover_target(
    weak: std::sync::Weak<Inner>,
    from: PublicKey,
    send: &mut SendStream,
    recv: &mut RecvStream,
    handover: Vec<u8>,
    head: u64,
) -> Result<(), HopError> {
    let node = || weak.upgrade().map(|inner| HopNode { inner });
    let gone = || HopError::invalid("node stopped");
    let (account, me_dev) = {
        let n = node().ok_or_else(gone)?;
        (n.inner.me, n.feed_signer().map(|s| s.public()))
    };
    if from != account {
        return Err(HopError::invalid("only the main device can hand over"));
    }
    let msg = Message::decode(&handover)?;
    let ok = msg.author == account
        && msg.seq == head
        && matches!(msg.content, Content::Handover { to, .. } if Some(to) == me_dev);
    if !ok {
        write_frame(send, &LinkFrame::Abort { reason: 0 }).await?;
        return Err(HopError::invalid("a bad handover offer"));
    }
    // Hold the account feed up to the handover.
    let deadline = tokio::time::Instant::now() + HANDOVER_TIMEOUT;
    loop {
        let held = {
            let n = node().ok_or_else(gone)?;
            let _ = n.store().ingest(&handover);
            n.store().message(&msg.id)?.is_some()
        };
        if held {
            break;
        }
        if tokio::time::Instant::now() >= deadline {
            write_frame(send, &LinkFrame::Abort { reason: 1 }).await?;
            return Err(HopError::invalid("couldn't fetch the account feed in time"));
        }
        tokio::time::sleep(Duration::from_millis(250)).await;
    }
    write_frame(send, &LinkFrame::Ready).await?;
    let LinkFrame::HandoverSeed { seed } = read_frame(recv).await? else {
        return Err(HopError::invalid("expected the key"));
    };
    if Identity::from_seed(&seed).public() != account {
        write_frame(send, &LinkFrame::Abort { reason: 2 }).await?;
        return Err(HopError::invalid("that is not this account's key"));
    }
    {
        let n = node().ok_or_else(gone)?;
        write_key_file(&n.inner.dir.join(PENDING_MAIN_FILE), &seed)?;
        n.emit(vec![HopEvent::HandoverState {
            state: handover_state::WAITING_GO.into(),
        }]);
    }
    write_frame(send, &LinkFrame::Have).await?;
    match tokio::time::timeout(HANDOVER_TIMEOUT, read_frame(recv)).await {
        Ok(Ok(LinkFrame::Go)) => {}
        _ => {
            return Err(HopError::invalid(
                "the old main device didn't confirm; use \"My old device is gone\" if it is lost",
            ));
        }
    }
    let n = node().ok_or_else(gone)?;
    tokio::task::spawn_blocking(move || n.activate_main(&seed))
        .await
        .map_err(|_| gone())?
}

// ------------------------------------------------------------------------- the API

#[uniffi::export]
impl HopNode {
    /// Links this empty app to an account as a new device (see `link_prepare`). Blocks until
    /// the main device approves, then returns the node (not started).
    #[uniffi::constructor]
    pub fn link(
        data_dir: String,
        code: String,
        name: String,
        kind: u8,
        config: crate::types::NodeConfig,
    ) -> Result<Arc<HopNode>, HopError> {
        HopNode::link_with(&data_dir, &code, &name, kind, config, Default::default())
    }

    /// This app is a linked device (not the main device).
    pub fn is_linked_device(&self) -> bool {
        self.inner.linked
    }

    /// main: a one-time code (and QR payload) for linking a new device; valid 10 minutes.
    /// Needs the network running.
    pub fn link_code(&self) -> Result<String, HopError> {
        self.require_main()?;
        if self.inner.opts.is_pub {
            return Err(HopError::invalid("a pub can't link devices"));
        }
        if lock(&self.inner.net).is_none() {
            return Err(HopError::Network {
                msg: "go online first".into(),
            });
        }
        if self
            .current_list()?
            .is_some_and(|l| l.devices.len() >= MAX_LINKED_DEVICES)
        {
            return Err(HopError::invalid("you can link up to 4 devices"));
        }
        let addr = self.my_addr_settled();
        let now = now_ms();
        let code = LinkCode::generate(self.inner.me, addr.relay_url, now);
        let text = code.encode()?;
        let mut codes = lock(&self.inner.devices.codes);
        codes.retain(|_, c| !c.expired(now));
        codes.insert(code.code_id, code);
        Ok(text)
    }

    /// Links this empty app to an account by being scanned instead of scanning: shows a
    /// request code (see [`link_request_code`]), waits to be dialed by a main device that
    /// scans it, then returns the node (not started). Blocks until linked, until `wait_ms` is
    /// up, or until [`link_cancel`] stops it, which is how a screen with a ten-minute code on
    /// it gets its caller's thread back.
    #[uniffi::constructor]
    pub fn link_awaiting(
        data_dir: String,
        name: String,
        kind: u8,
        wait_ms: i64,
        config: crate::types::NodeConfig,
        watcher: Box<dyn LinkWatcher>,
    ) -> Result<Arc<HopNode>, HopError> {
        HopNode::link_awaiting_with(
            &data_dir,
            &name,
            kind,
            wait_ms,
            config,
            Default::default(),
            watcher,
        )
    }

    /// main: links the device whose request code was scanned (`hopr1.…`), the direction a
    /// computer needs. Dials it and raises the same approval sheet as the forward flow, so
    /// `link_approve`/`link_deny` finish it either way. Returns as soon as that device has
    /// answered and the sheet is up; the approval and the history run on from there.
    pub fn link_scan(&self, code: String) -> Result<(), HopError> {
        self.require_main()?;
        if self.inner.opts.is_pub {
            return Err(HopError::invalid("a pub can't link devices"));
        }
        if self
            .current_list()?
            .is_some_and(|l| l.devices.len() >= MAX_LINKED_DEVICES)
        {
            return Err(HopError::invalid("you can link up to 4 devices"));
        }
        // The same cap on approvals in flight that the forward flow answers `BUSY` for.
        if lock(&self.inner.devices.approvals).len() >= 2 {
            return Err(HopError::invalid("finish linking your other device first"));
        }
        let request = LinkRequest::parse(&code)?;
        if request.expired(now_ms()) {
            return Err(HopError::invalid("this code has expired; make a new one"));
        }
        if request.device == self.inner.me {
            return Err(HopError::invalid("that is this device's own code"));
        }
        let net = lock(&self.inner.net)
            .as_ref()
            .map(|n| n.handle())
            .ok_or_else(|| HopError::Network {
                msg: "go online first".into(),
            })?;
        let account = self.inner.me;
        let device = request.device;
        let proof = request.offer_proof(&account);
        let confirm = request.confirm(&account);
        // Only a code that carries an address gives a hint; without one the device is
        // resolved through discovery, which is live because it is listening.
        let hint = request.relay_url.map(|relay_url| InviteAddr {
            relay_url: Some(relay_url),
            direct: Vec::new(),
        });
        let (conn, mut send, mut recv, name, kind) = self.block_on(async move {
            let conn = net
                .connect_alpn(device, device_link::ALPN, hint.as_ref(), LINK_DIAL_TIMEOUT)
                .await
                .ok_or_else(|| HopError::Network {
                    msg: "can't reach that device; is it still showing the code?".into(),
                })?;
            let answer = async {
                let (mut send, mut recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| HopError::Network { msg: e.to_string() })?;
                write_frame(
                    &mut send,
                    &LinkFrame::Offer {
                        version: device_link::LINK_VERSION,
                        proof,
                    },
                )
                .await?;
                match read_frame(&mut recv).await? {
                    LinkFrame::Me { name, kind } => Ok((send, recv, name, kind)),
                    LinkFrame::Denied { reason } => Err(denied_error(reason)),
                    _ => Err(HopError::invalid("unexpected answer from that device")),
                }
            }
            .await;
            match answer {
                Ok((send, recv, name, kind)) => Ok((conn, send, recv, name, kind)),
                Err(e) => {
                    conn.close(0u32.into(), b"done");
                    Err(e)
                }
            }
        })?;
        // The sheet is up before this returns, so the UI has it to show.
        let new = Pairing { device, name, kind };
        let rx = self.ask_approval(&new, confirm);
        let weak = Arc::downgrade(&self.inner);
        let task = self.inner.handle.spawn(async move {
            let r = async {
                write_frame(&mut send, &LinkFrame::Waiting).await?;
                match wait_approval(&weak, device, rx).await {
                    Ok((hist, policy)) => {
                        serve_approval(&weak, &new, hist, policy, &mut send, &mut recv).await
                    }
                    Err(reason) => {
                        write_frame(&mut send, &LinkFrame::Denied { reason }).await?;
                        let _ = send.finish();
                        Ok(())
                    }
                }
            }
            .await;
            if let Err(e) = r {
                tracing::info!("device link: {e}");
            }
            conn.close(0u32.into(), b"done");
        });
        let mut tasks = lock(&self.inner.devices.tasks);
        tasks.retain(|t| !t.is_finished());
        tasks.push(task);
        Ok(())
    }

    /// main: lets a device that asked to link in (after the user compared the digits).
    /// `history`: 0 none, 1 the last 3 months, 2 everything.
    pub fn link_approve(
        &self,
        device: String,
        history: u8,
        session: SessionView,
    ) -> Result<(), HopError> {
        self.require_main()?;
        let device = parse_feed(&device)?;
        let policy = session.policy()?;
        let tx = lock(&self.inner.devices.approvals)
            .remove(&device)
            .ok_or(HopError::NotFound)?;
        tx.send(Approval::Approve {
            history: history.min(history::ALL),
            policy,
        })
        .map_err(|_| HopError::invalid("that device stopped waiting"))
    }

    pub fn link_deny(&self, device: String) -> Result<(), HopError> {
        let device = parse_feed(&device)?;
        if let Some(tx) = lock(&self.inner.devices.approvals).remove(&device) {
            let _ = tx.send(Approval::Deny);
        }
        Ok(())
    }

    /// The devices of my account, main device first.
    pub fn devices(&self) -> Result<Vec<DeviceView>, HopError> {
        let this = self
            .feed_signer()
            .map(|s| s.public())
            .filter(|_| self.inner.linked)
            .unwrap_or(self.inner.me);
        let store = self.store();
        let names: HashMap<PublicKey, DeviceName> = store
            .device_names()?
            .into_iter()
            .map(|n| (n.key, n))
            .collect();
        let main_name = names.get(&self.inner.me);
        let mut out = vec![DeviceView {
            device: self.inner.me.to_feed_id(),
            name: main_name.map_or_else(|| "Main device".into(), |n| n.name.clone()),
            kind: main_name.map_or(hop_proto::devices::kind::PHONE, |n| n.kind),
            is_main: true,
            this_device: this == self.inner.me,
            added_ms: 0,
            last_active_ms: store.device_last_active(&self.inner.me)?,
            session: None,
            ends_ms: None,
        }];
        let Some((_, list)) = store.my_device_list()? else {
            return Ok(out);
        };
        for d in &list.devices {
            let session = store.session(&d.key)?;
            let last = store.device_last_active(&d.key)?;
            let ends = session.as_ref().and_then(|(p, _)| {
                [
                    p.expires_at(d.added_ms),
                    p.idle_at(last.unwrap_or(d.added_ms).max(d.added_ms)),
                ]
                .into_iter()
                .flatten()
                .min()
            });
            out.push(DeviceView {
                device: d.key.to_feed_id(),
                name: names
                    .get(&d.key)
                    .map_or_else(|| "Linked device".into(), |n| n.name.clone()),
                kind: d.kind,
                is_main: false,
                this_device: this == d.key,
                added_ms: d.added_ms,
                last_active_ms: last,
                session: session.map(|(p, _)| SessionView::of(&p)),
                ends_ms: ends,
            });
        }
        Ok(out)
    }

    /// main: signs a linked device out (it erases itself when it hears; its key stops
    /// counting at once).
    pub fn device_revoke(&self, device: String) -> Result<(), HopError> {
        self.revoke(parse_feed(&device)?, true)
    }

    /// Names a device of my account (the main device too).
    pub fn device_rename(&self, device: String, name: String) -> Result<(), HopError> {
        let key = parse_feed(&device)?;
        let name = name.trim().to_string();
        if name.is_empty() || name.chars().count() > hop_proto::devices::MAX_DEVICE_NAME_CHARS {
            return Err(HopError::invalid("a device name has 1 to 40 characters"));
        }
        let kind = self
            .devices()?
            .into_iter()
            .find(|d| d.device == key.to_feed_id())
            .ok_or(HopError::NotFound)?
            .kind;
        self.store()
            .set_device_name(&DeviceName { key, name, kind })?;
        let names = self.store().device_names()?;
        if !self.inner.linked {
            self.send_sync(vec![SyncItem::Names(names)])?;
        }
        self.emit(vec![HopEvent::DevicesChanged]);
        Ok(())
    }

    /// Sets how long a linked device stays signed in. The main device may set any policy; a
    /// linked device only a stricter one for itself.
    pub fn device_session(&self, device: String, session: SessionView) -> Result<(), HopError> {
        let key = parse_feed(&device)?;
        let policy = session.policy()?;
        let now = now_ms();
        if self.inner.linked {
            let me = self.feed_signer().map(|s| s.public());
            if Some(key) != me {
                return Err(HopError::invalid("do this on your main device"));
            }
            let current = self.store().session(&key)?.map(|(p, _)| p);
            if let Some(c) = current
                && !policy.stricter_or_equal(&c)
            {
                return Err(HopError::invalid(
                    "only your main device can make this session longer",
                ));
            }
        } else if !self.current_list()?.is_some_and(|l| l.is_linked(&key)) {
            return Err(HopError::NotFound);
        }
        self.store().put_session(&key, &policy, now)?;
        // A linked device's own change travels as a Session item too: the main device only
        // applies it when stricter (records from linked devices can't loosen anything:
        // `Session` is main-only, so the main device learns it from `SignedOut` timing and
        // its own check instead).
        if !self.inner.linked {
            self.send_sync(vec![SyncItem::Session {
                device: key,
                policy,
                set_ms: now,
            }])?;
        }
        self.emit(vec![HopEvent::DevicesChanged]);
        Ok(())
    }

    /// linked: milliseconds until this device signs itself out (`None`: no limit).
    pub fn session_left_ms(&self) -> Option<i64> {
        if !self.inner.linked {
            return None;
        }
        self.session_left_inner().map(|l| l.max(0))
    }

    /// linked: the user is using the app (resets the idle limit).
    pub fn app_used(&self) {
        if !self.inner.linked {
            return;
        }
        let now = now_ms();
        let prev = self.inner.devices.last_used.swap(now, Ordering::Relaxed);
        // Persist at most once a minute.
        if now - prev > 60_000 {
            let _ = self.store().meta_set(META_LAST_USED, &now.to_be_bytes());
        }
    }

    /// linked: the app is closing; signs out if the session says so. True if it did.
    pub fn app_closing(&self) -> bool {
        if !self.inner.linked {
            return false;
        }
        let Some(me) = self.feed_signer().map(|s| s.public()) else {
            return false;
        };
        let on_close = self
            .store()
            .session(&me)
            .ok()
            .flatten()
            .is_some_and(|(p, _)| p.on_close);
        if on_close {
            self.sign_out_inner("signed out when Hop closed");
        }
        on_close
    }

    /// linked: signs this device out and erases it.
    pub fn sign_out_device(&self) -> Result<(), HopError> {
        if !self.inner.linked {
            return Err(HopError::invalid("this is your main device"));
        }
        self.sign_out_inner("signed out");
        Ok(())
    }

    /// linked: requests the main device has not done yet, or that failed.
    pub fn pending_requests(&self) -> Result<Vec<PendingRequestView>, HopError> {
        Ok(self
            .store()
            .open_requests()?
            .into_iter()
            .map(|r| PendingRequestView {
                id: hex(&r.id),
                created_ms: r.created,
                failed: r.state == hop_store::devices::request_state::FAILED,
                reason: match &r.result {
                    Some(Outcome::Failed { reason, .. }) => Some(reason.clone()),
                    _ => None,
                },
                summary: summary(&r.item),
            })
            .collect())
    }

    /// linked: sends a failed request again (as a new request).
    pub fn retry_request(&self, id: String) -> Result<(), HopError> {
        let id = parse_request_id(&id)?;
        let row = self.store().request(&id)?.ok_or(HopError::NotFound)?;
        let SyncItem::Request { ops, .. } = row.item else {
            return Err(HopError::NotFound);
        };
        self.store().discard_request(&id)?;
        self.device_request(ops)?;
        Ok(())
    }

    /// main: moves the main role to linked device `device` (both online). Blocks until done;
    /// this installation then erases itself (link it again to keep using it).
    pub fn handover_start(&self, device: String) -> Result<(), HopError> {
        self.require_main()?;
        let target = parse_feed(&device)?;
        if !self.current_list()?.is_some_and(|l| l.is_linked(&target)) {
            return Err(HopError::NotFound);
        }
        let weak = Arc::downgrade(&self.inner);
        self.block_on(handover_main(weak, target))
    }

    /// main: cancels a handover that has not handed the key over yet.
    pub fn handover_cancel(&self) -> Result<(), HopError> {
        self.require_main()?;
        let Some(to) = self.store().meta_get(META_HANDOVER_TO)? else {
            return Ok(());
        };
        if self.handed_over() {
            return Err(HopError::invalid("the key is already on your other device"));
        }
        let to = PublicKey(
            to.try_into()
                .map_err(|_| HopError::invalid("bad handover state"))?,
        );
        let msg = self.store().publish(Content::HandoverCancelled { to })?;
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.announce(&msg, false);
        }
        self.store().meta_delete(META_HANDOVER_TO)?;
        self.emit(vec![HopEvent::HandoverState {
            state: handover_state::CANCELLED.into(),
        }]);
        self.process_device_inbox();
        Ok(())
    }

    /// main: the device the main role is being moved to, while frozen.
    pub fn handover_target(&self) -> Option<String> {
        if self.inner.linked {
            return None;
        }
        self.store()
            .meta_get(META_HANDOVER_TO)
            .ok()
            .flatten()
            .and_then(|b| <[u8; 32]>::try_from(b.as_slice()).ok())
            .map(|b| PublicKey(b).to_feed_id())
    }

    /// linked: holds the account key from an interrupted handover (the old main device
    /// deleted its copy but `Go` never came).
    pub fn handover_pending(&self) -> bool {
        self.inner.linked && self.inner.dir.join(PENDING_MAIN_FILE).exists()
    }

    /// linked: "My old device is gone: use this device as main". Only after an interrupted
    /// handover; like restoring backup words, the old device must never write again.
    pub fn handover_force_activate(&self) -> Result<(), HopError> {
        let path = self.inner.dir.join(PENDING_MAIN_FILE);
        let seed = read_key_file(&path)?.ok_or(HopError::NotFound)?;
        self.activate_main(&seed)
    }

    pub fn discard_request(&self, id: String) -> Result<(), HopError> {
        self.store().discard_request(&parse_request_id(&id)?)?;
        self.emit(vec![HopEvent::DeviceRequestsChanged]);
        Ok(())
    }
}
