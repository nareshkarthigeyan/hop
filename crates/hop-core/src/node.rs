//! The `HopNode` object.

use std::collections::HashSet;
use std::future::Future;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use hop_net::{Net, NetConfig, NetEvent, StatsSnapshot};
use hop_proto::invite::FLAG_PUB;
use hop_proto::{
    Content, ContentKind, Hash, Identity, Invite, Message, PublicKey, dm, keys::random_bytes,
    mnemonic,
};
use hop_store::{BlobStore, Store};
use tokio::runtime::{Handle, Runtime};
use tokio::sync::broadcast::error::RecvError;
use tokio::task::JoinHandle;

use crate::types::*;
use crate::views::Ctx;

/// Relays the app may use: Hop's own (fastest from here) and n0's public ones,
/// which also give address discovery and keep working when Hop's is down.
/// iroh makes the lowest-latency one this phone's home relay.
pub(crate) const APP_RELAYS: &[&str] = &[
    "https://hop-relay.nareshkarthigeyan.com/",
    "https://use1-1.relay.n0.iroh.link/",
    "https://usw1-1.relay.n0.iroh.link/",
    "https://euc1-1.relay.n0.iroh.link/",
    "https://aps1-1.relay.n0.iroh.link/",
];

pub(crate) const IDENTITY_FILE: &str = "identity.key";
pub(crate) const DB_FILE: &str = "hop.db";
pub(crate) const META_RESTORE: &str = "restore_pending";
/// [META_RESTORE]'s value while refetching my own feed.
pub(crate) const META_REFETCH: &[u8] = b"refetch";
pub(crate) const META_IMAGE_LIMIT: &str = "image_cache_limit";
pub(crate) const META_AUTO_NETWORK: &str = "auto_download_network";
pub(crate) const BLOBS_DIR: &str = "blobs";
/// After this long online with peers, a restore is considered complete even
/// if no peer held our feed (a brand-new account has nothing to fetch).
const RESTORE_GRACE: Duration = Duration::from_secs(120);
/// How long `create_invite` waits for a relay address after `start()`.
const INVITE_ADDR_WAIT: Duration = Duration::from_secs(6);

/// Rust-side options not exposed over FFI (tests, CLI, pub server).
#[derive(Clone, Debug, Default)]
pub struct NodeOptions {
    /// Overrides the network configuration derived from `NodeConfig`.
    pub net: Option<NetConfig>,
    /// Run as a pub: profile marked `is_pub`, invites flagged as pub invites.
    pub is_pub: bool,
    /// Display name published by a pub.
    pub pub_name: Option<String>,
    /// Image cache limit override (pubs cache members' images; default 200 MB).
    pub image_cache_limit: Option<u64>,
    /// How often pub maintenance runs (directory, automatic pubs); 10 min.
    pub pub_maintenance_every: Option<Duration>,
    /// jam (#92): how long a friend's quiet personal Jam still counts as on
    /// (20 min), and how often I tell my friends again that mine is (8 min).
    /// Tests shorten them.
    pub jam_live_times: Option<(Duration, Duration)>,
}

type Listener = Arc<Mutex<Option<Arc<dyn HopListener>>>>;

pub(crate) struct Inner {
    pub(crate) rt: Option<Runtime>,
    pub(crate) handle: Handle,
    pub(crate) identity: Identity,
    pub(crate) me: PublicKey,
    pub(crate) store: Arc<Mutex<Store>>,
    pub(crate) config: NodeConfig,
    pub(crate) opts: NodeOptions,
    pub(crate) net: Mutex<Option<Net>>,
    pub(crate) listener: Listener,
    pub(crate) pump: Mutex<Option<JoinHandle<()>>>,
    pub(crate) restoring: Arc<AtomicBool>,
    /// The restore is a refetch of a feed that went apart ([HopNode::refetch_own_feed]): it
    /// waits for a peer to hand the feed back, with no grace period, since posting from an
    /// empty feed would start it over for everyone.
    pub(crate) refetching: AtomicBool,
    pub(crate) blobs: Arc<Mutex<BlobStore>>,
    /// Client says the network is metered (default: assume metered).
    pub(crate) metered: Arc<AtomicBool>,
    pub(crate) auto_download_network: Arc<AtomicBool>,
    pub(crate) media: Mutex<Option<Arc<dyn hop_net::MediaSink>>>,
    pub(crate) pub_health: Mutex<crate::pubs::HealthMap>,
    pub(crate) pub_task: Mutex<Option<JoinHandle<()>>>,
    /// jam: the room I am in (memory only).
    pub(crate) jam: Mutex<crate::jam::JamCtx>,
    /// chat: people the app hides in chats besides my blocks (its local
    /// block list; memory only, see `set_chat_hidden`).
    pub(crate) chat_hidden: Mutex<std::collections::HashSet<PublicKey>>,
    /// account: the data directory (identity, database, blobs), for
    /// `delete_account`.
    pub(crate) dir: PathBuf,
    /// money lane (#94): file transfers (offers I made, files I'm receiving).
    pub(crate) files: Arc<crate::files::Files>,
    /// multi-device (#126): this installation is a linked device of `me`.
    pub(crate) linked: bool,
    pub(crate) devices: crate::devices::DeviceCtx,
}

impl Drop for Inner {
    fn drop(&mut self) {
        for t in lock(&self.devices.tasks).drain(..) {
            t.abort();
        }
        if let Some(p) = lock(&self.pump).take() {
            p.abort();
        }
        if let Some(p) = lock(&self.pub_task).take() {
            p.abort();
        }
        let net = lock(&self.net).take();
        if let Some(net) = net
            && Handle::try_current().is_err()
        {
            let _ = self.handle.block_on(async {
                tokio::time::timeout(Duration::from_secs(5), net.shutdown()).await
            });
        }
        let _ = lock(&self.store).checkpoint();
        if let Some(rt) = self.rt.take() {
            rt.shutdown_background();
        }
    }
}

pub(crate) fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn parse_feed(s: &str) -> Result<PublicKey, HopError> {
    PublicKey::parse(s).map_err(|_| HopError::invalid(format!("not a feed id: {s}")))
}

fn parse_msg(s: &str) -> Result<Hash, HopError> {
    Hash::parse(s).map_err(|_| HopError::invalid(format!("not a message id: {s}")))
}

fn clean(s: Option<String>) -> Option<String> {
    s.map(|v| v.trim().to_string()).filter(|v| !v.is_empty())
}

fn load_or_create_identity(dir: &Path) -> Result<Identity, HopError> {
    let path = dir.join(IDENTITY_FILE);
    match std::fs::read(&path) {
        Ok(bytes) => {
            let seed: [u8; 32] = bytes.as_slice().try_into().map_err(|_| HopError::Storage {
                msg: "identity file is corrupt".into(),
            })?;
            Ok(Identity::from_seed(&seed))
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            let id = Identity::generate();
            write_identity(dir, &id)?;
            Ok(id)
        }
        Err(e) => Err(e.into()),
    }
}

fn write_identity(dir: &Path, id: &Identity) -> Result<(), HopError> {
    let path = dir.join(IDENTITY_FILE);
    let tmp = dir.join(format!("{IDENTITY_FILE}.tmp"));
    {
        let mut opts = std::fs::OpenOptions::new();
        opts.write(true).create(true).truncate(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        let mut f = opts.open(&tmp)?;
        f.write_all(id.seed().as_ref())?;
        f.sync_all()?;
    }
    std::fs::rename(&tmp, &path)?;
    Ok(())
}

/// True if `data_dir` already holds an identity (so `HopNode.open` will not
/// create a new one). Kotlin: `uniffi.hop.hasIdentity(dataDir)`.
#[uniffi::export]
pub fn has_identity(data_dir: String) -> bool {
    HopNode::has_identity_at(Path::new(&data_dir))
}

/// What an invite code says about its inviter, checked without a node.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct InviteInfo {
    /// Feed id (`@…`) of the inviter.
    pub inviter: String,
    /// The inviter is a pub (always-on peer).
    pub is_pub: bool,
}

/// Validates an invite code (e.g. a default pub from a downloaded list).
/// Kotlin: `uniffi.hop.parseInvite(code)`.
#[uniffi::export]
pub fn parse_invite(code: String) -> Result<InviteInfo, HopError> {
    let inv = Invite::decode(&code)?;
    Ok(InviteInfo {
        inviter: inv.inviter.to_feed_id(),
        is_pub: inv.is_pub(),
    })
}

/// Handle to a Hop node. Cheap to share; all methods are thread-safe.
#[derive(uniffi::Object)]
pub struct HopNode {
    pub(crate) inner: Arc<Inner>,
}

impl HopNode {
    /// See [`has_identity`].
    pub fn has_identity_at(dir: &Path) -> bool {
        std::fs::metadata(dir.join(IDENTITY_FILE)).is_ok_and(|m| m.is_file() && m.len() == 32)
    }

    /// Rust constructor with extra options (tests, CLI, pub).
    pub fn open_with(
        data_dir: &str,
        config: NodeConfig,
        opts: NodeOptions,
    ) -> Result<Arc<HopNode>, HopError> {
        crate::logging::init();
        let dir = PathBuf::from(data_dir);
        std::fs::create_dir_all(&dir)?;
        // A pub started with an existing key but no database (moved to a new
        // machine with only identity.key) first fetches its own feed back
        // from its members, so it does not fork its chain.
        let restoring = opts.is_pub && Self::has_identity_at(&dir);
        let identity = load_or_create_identity(&dir)?;
        Self::open_identity(&dir, identity, config, opts, restoring)
    }

    pub fn restore_with(
        data_dir: &str,
        words: &str,
        config: NodeConfig,
        opts: NodeOptions,
    ) -> Result<Arc<HopNode>, HopError> {
        crate::logging::init();
        let identity = mnemonic::from_mnemonic(words)?;
        let dir = PathBuf::from(data_dir);
        std::fs::create_dir_all(&dir)?;
        match std::fs::read(dir.join(IDENTITY_FILE)) {
            Ok(existing) => {
                if existing.as_slice() != identity.seed().as_ref() {
                    return Err(HopError::invalid(
                        "this data directory already holds a different identity",
                    ));
                }
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => write_identity(&dir, &identity)?,
            Err(e) => return Err(e.into()),
        }
        Self::open_identity(&dir, identity, config, opts, true)
    }

    fn open_identity(
        dir: &Path,
        identity: Identity,
        config: NodeConfig,
        opts: NodeOptions,
        restoring: bool,
    ) -> Result<Arc<HopNode>, HopError> {
        // multi-device (#126): a linked device opens with its device key for the account.
        let account = crate::devices::linked_account(dir)?;
        let linked = account.is_some();
        let restoring = restoring && !linked;
        let me = account.unwrap_or_else(|| identity.public());
        let feed_key = if linked {
            Some(identity.clone())
        } else {
            crate::devices::load_sync_key(dir)?
        };
        let mut store = match account {
            Some(a) => Store::open_linked(&dir.join(DB_FILE), a, identity.clone())?,
            None => Store::open(&dir.join(DB_FILE), identity.clone())?,
        };
        store.set_device_feed(feed_key.as_ref().map(|k| k.public()));
        if restoring && store.head(&me)?.is_none() {
            store.meta_set(META_RESTORE, b"1")?;
        }
        let restore = store.meta_get(META_RESTORE)?;
        let restoring = restore.is_some();
        let refetching = restore.as_deref() == Some(META_REFETCH);
        for code in &config.pubs {
            match Invite::decode(code) {
                Ok(inv) if inv.inviter != me => {
                    let addr = inv.addr.clone();
                    store.add_pub(&inv.inviter, None)?;
                    store.add_pending_accept(&inv.inviter, &inv.nonce)?;
                    let bytes = Invite {
                        inviter: PublicKey([0; 32]),
                        addr,
                        nonce: [0; 16],
                        flags: 0,
                    }
                    .encode();
                    store.set_addr(&inv.inviter, bytes.as_bytes())?;
                }
                Ok(_) => {}
                Err(e) => tracing::warn!("ignoring bad pub address: {e}"),
            }
        }
        let limit = match opts.image_cache_limit {
            Some(l) => l,
            None => store
                .meta_get(META_IMAGE_LIMIT)?
                .and_then(|v| <[u8; 8]>::try_from(v.as_slice()).ok())
                .map(u64::from_be_bytes)
                .unwrap_or(hop_store::blobs::DEFAULT_CACHE_LIMIT),
        };
        let blobs = BlobStore::open(&dir.join(BLOBS_DIR), limit)?;
        let auto_network = store.meta_get(META_AUTO_NETWORK)?.as_deref() == Some(b"1");
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(if opts.is_pub { 4 } else { 2 })
            .thread_name("hop-rt")
            .enable_all()
            .build()?;
        let handle = rt.handle().clone();
        let node = Arc::new(HopNode {
            inner: Arc::new(Inner {
                rt: Some(rt),
                handle,
                identity,
                me,
                store: Arc::new(Mutex::new(store)),
                config,
                opts,
                net: Mutex::new(None),
                listener: Arc::new(Mutex::new(None)),
                pump: Mutex::new(None),
                restoring: Arc::new(AtomicBool::new(restoring)),
                refetching: AtomicBool::new(refetching),
                blobs: Arc::new(Mutex::new(blobs)),
                metered: Arc::new(AtomicBool::new(true)),
                auto_download_network: Arc::new(AtomicBool::new(auto_network)),
                media: Mutex::new(None),
                pub_health: crate::pubs::new_health(),
                pub_task: Mutex::new(None),
                jam: Mutex::default(),
                chat_hidden: Mutex::default(),
                dir: dir.to_path_buf(),
                files: crate::files::Files::open(dir.join("files")),
                linked,
                devices: crate::devices::DeviceCtx::default(),
            }),
        });
        *lock(&node.inner.devices.feed) = feed_key;
        node.finish_activation()?; // multi-device (#126): first record after a handover
        node.inner.files.attach(&node.inner);
        // chat: delivery-tick sampler.
        HopNode::spawn_ack_task(&node.inner);
        // karma: remember my total off the caller's thread, so the first
        // change after start is reported.
        let weak = Arc::downgrade(&node.inner);
        node.inner.handle.spawn_blocking(move || {
            if let Some(inner) = weak.upgrade() {
                let _ = lock(&inner.store).my_karma_change();
            }
        });
        if node.inner.opts.is_pub && !node.is_restoring() {
            node.ensure_pub_profile()?;
        }
        if node.is_restoring() {
            tracing::info!("restoring my feed from peers before publishing");
        }
        Ok(node)
    }

    fn ensure_pub_profile(&self) -> Result<(), HopError> {
        let row = self.store().profile(&self.inner.me)?;
        let name = self
            .inner
            .opts
            .pub_name
            .clone()
            .unwrap_or_else(|| "Hop pub".to_string());
        if !row.is_pub || row.display_name.as_deref() != Some(name.as_str()) {
            self.publish_raw(Content::Profile {
                display_name: Some(name),
                bio: Some("An always-on Hop peer that caches feeds for its members.".into()),
                is_pub: true,
                avatar: None,
            })?;
        }
        Ok(())
    }

    pub(crate) fn store(&self) -> MutexGuard<'_, Store> {
        lock(&self.inner.store)
    }

    pub(crate) fn blobs(&self) -> MutexGuard<'_, BlobStore> {
        lock(&self.inner.blobs)
    }

    pub(crate) fn with_net<R>(&self, f: impl FnOnce(&Net) -> R) -> Option<R> {
        lock(&self.inner.net).as_ref().map(f)
    }

    /// Runs a future on the node's runtime from any thread.
    pub(crate) fn block_on<F>(&self, f: F) -> F::Output
    where
        F: Future + Send,
        F::Output: Send,
    {
        if Handle::try_current().is_ok() {
            let h = self.inner.handle.clone();
            std::thread::scope(|s| {
                s.spawn(move || h.block_on(f))
                    .join()
                    .unwrap_or_else(|e| std::panic::resume_unwind(e))
            })
        } else {
            self.inner.handle.block_on(f)
        }
    }

    pub(crate) fn emit(&self, events: Vec<HopEvent>) {
        let l = lock(&self.inner.listener).clone();
        if let Some(l) = l {
            self.inner.handle.spawn_blocking(move || {
                for e in events {
                    l.on_event(e);
                }
            });
        }
    }

    /// Publishes without the restore guard (internal bookkeeping).
    pub(crate) fn publish_raw(&self, content: Content) -> Result<Message, HopError> {
        if self.inner.linked {
            return self.request_publish(content); // multi-device (#126)
        }
        if self.frozen() {
            return Err(HopError::invalid(
                "moving the main role to your other device; finish or cancel it first",
            ));
        }
        let kind = content.kind();
        let msg = self.store().publish(content)?;
        if matches!(kind, ContentKind::Dm | ContentKind::GroupMsg) {
            self.forward_to_devices(std::slice::from_ref(&msg)); // multi-device (#126)
        }
        if kind == ContentKind::FriendKeys {
            self.sync_friend_keys_of(&[self.inner.me]); // multi-device (#126)
        }
        if crate::karma::affects_karma(kind)
            && let Some(e) = self.karma_event()
        {
            self.emit(vec![e]); // karma
        }
        let graph = matches!(
            kind,
            ContentKind::Follow
                | ContentKind::Unfollow
                | ContentKind::Block
                | ContentKind::Unblock
                | ContentKind::Profile
                | ContentKind::GroupMsg
        );
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.announce(&msg, graph);
        }
        Ok(msg)
    }

    pub(crate) fn publish(&self, content: Content) -> Result<Message, HopError> {
        if self.inner.restoring.load(Ordering::Relaxed) {
            return Err(HopError::invalid(
                "still restoring your feed from the network; try again shortly",
            ));
        }
        let msg = self.publish_raw(content)?;
        self.emit(vec![HopEvent::TimelineChanged]);
        Ok(msg)
    }

    // ------------------------------------------------------------- Rust-only helpers

    pub fn public_key(&self) -> PublicKey {
        self.inner.me
    }

    pub fn feed_id(&self) -> String {
        self.inner.me.to_feed_id()
    }

    pub fn is_restoring(&self) -> bool {
        self.inner.restoring.load(Ordering::Relaxed)
    }

    pub fn net_stats(&self) -> Option<StatsSnapshot> {
        lock(&self.inner.net).as_ref().map(|n| n.stats())
    }

    /// The replication set the running network acts on (None when offline).
    /// It must always match `replication_set()`; the simulator checks it.
    pub fn active_replication_set(&self) -> Option<Vec<PublicKey>> {
        lock(&self.inner.net).as_ref().map(|n| n.active_set())
    }

    /// Connected peers that listed `feed` in their Hello, with the seq this
    /// node believes they hold (diagnostics).
    pub fn peers_listing(&self, feed: &PublicKey) -> Vec<(PublicKey, u64)> {
        lock(&self.inner.net)
            .as_ref()
            .map(|n| n.peers_listing(feed))
            .unwrap_or_default()
    }

    pub fn connected_peers(&self) -> Vec<PublicKey> {
        lock(&self.inner.net)
            .as_ref()
            .map(|n| n.connected_peers())
            .unwrap_or_default()
    }

    /// Feeds held locally (with at least one message).
    pub fn held_feeds(&self) -> Result<Vec<PublicKey>, HopError> {
        Ok(self.store().held_feeds()?)
    }

    pub fn head_seq(&self, feed: &PublicKey) -> u64 {
        self.store()
            .head(feed)
            .ok()
            .flatten()
            .map(|h| h.0)
            .unwrap_or(0)
    }

    /// The replication set (hops 0..2, pubs, correspondents).
    pub fn replication_set(&self) -> Result<Vec<PublicKey>, HopError> {
        Ok(self
            .store()
            .replication_set(hop_proto::wire::MAX_HELLO_FEEDS)?)
    }

    pub fn hops(&self) -> Result<hop_store::Hops, HopError> {
        Ok(self.store().hops()?)
    }

    /// A pub's long-lived, multi-use invite. The nonce is derived from the
    /// pub's key and, with discovery on, the code carries no addresses (the
    /// pub is found by its key through DNS discovery and the relays), so the
    /// code is the same across restarts and machines.
    pub fn pub_invite(&self) -> Result<String, HopError> {
        let nonce = hop_proto::invite::pub_nonce(&self.inner.identity);
        let addr = if self.net_config().n0_discovery {
            hop_proto::InviteAddr::default()
        } else {
            self.my_addr_settled()
        };
        Ok(Invite {
            inviter: self.inner.me,
            addr,
            nonce,
            flags: FLAG_PUB,
        }
        .encode())
    }

    /// Ends a restore (my feed arrived, or nobody had it): publishing is
    /// allowed again and held-back work runs.
    fn finish_restore(&self) {
        if !self.inner.restoring.swap(false, Ordering::Relaxed) {
            return;
        }
        let _ = self.store().meta_delete(META_RESTORE);
        self.inner.refetching.store(false, Ordering::Relaxed);
        tracing::info!("restore complete");
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.set_restoring(false);
        }
        if self.inner.opts.is_pub
            && let Err(e) = self.ensure_pub_profile()
        {
            tracing::warn!("pub profile: {e}");
        }
        self.requeue_images();
        self.sync_friend_keys_soon(); // profile
    }

    /// My current addresses. Right after `start()` the endpoint may not have
    /// connected to its home relay yet; wait briefly for it so invites carry
    /// a relay URL (the path that works across NATs).
    pub(crate) fn my_addr_settled(&self) -> hop_proto::InviteAddr {
        let deadline = Instant::now() + INVITE_ADDR_WAIT;
        loop {
            let addr = lock(&self.inner.net).as_ref().map(|n| n.my_addr());
            match addr {
                None => return Default::default(),
                Some(a) if a.relay_url.is_some() || Instant::now() >= deadline => return a,
                Some(a)
                    if self
                        .inner
                        .opts
                        .net
                        .as_ref()
                        .is_some_and(|c| c.relay == hop_net::RelayChoice::Disabled) =>
                {
                    return a;
                }
                // The Sleep must be created inside the runtime, hence the async block.
                Some(_) => {
                    self.block_on(async { tokio::time::sleep(Duration::from_millis(100)).await })
                }
            }
        }
    }

    fn invite_code(&self, nonce: [u8; 16]) -> String {
        let addr = self.my_addr_settled();
        Invite {
            inviter: self.inner.me,
            addr,
            nonce,
            flags: if self.inner.opts.is_pub { FLAG_PUB } else { 0 },
        }
        .encode()
    }

    fn net_config(&self) -> NetConfig {
        let mut cfg = match &self.inner.opts.net {
            Some(c) => c.clone(),
            None => {
                let mut c = NetConfig {
                    relay: hop_net::RelayChoice::Custom(
                        APP_RELAYS.iter().map(|u| (*u).to_string()).collect(),
                    ),
                    ..NetConfig::default()
                };
                if self.inner.config.relay_mode {
                    c.max_outbound = 8;
                    c.max_inbound = 32;
                } else {
                    c.max_outbound = 4;
                    c.max_inbound = 8;
                }
                c
            }
        };
        cfg.is_pub = self.inner.opts.is_pub;
        cfg
    }

    fn spawn_pump(&self, net: &Net) -> JoinHandle<()> {
        let mut rx = net.subscribe();
        let weak = Arc::downgrade(&self.inner);
        self.inner.handle.spawn(async move {
            let mut online_since: Option<Instant> = None;
            loop {
                let first = match rx.recv().await {
                    Ok(e) => vec![e],
                    Err(RecvError::Lagged(_)) => vec![],
                    Err(RecvError::Closed) => return,
                };
                let mut batch = first;
                let mut lagged = batch.is_empty();
                // Coalesce bursts (call-state changes go out at once).
                let urgent = batch
                    .iter()
                    .any(|e| matches!(e, NetEvent::Call(_) | NetEvent::Jam(_)));
                if !urgent {
                    let deadline = tokio::time::sleep(Duration::from_millis(150));
                    tokio::pin!(deadline);
                    loop {
                        tokio::select! {
                            _ = &mut deadline => break,
                            r = rx.recv() => match r {
                                Ok(e) => {
                                    let call = matches!(e, NetEvent::Call(_) | NetEvent::Jam(_));
                                    batch.push(e);
                                    if call {
                                        break;
                                    }
                                }
                                // Events were dropped: say so, as for a first recv.
                                Err(RecvError::Lagged(_)) => {
                                    lagged = true;
                                    continue;
                                }
                                Err(RecvError::Closed) => break,
                            }
                        }
                    }
                }
                let Some(inner) = weak.upgrade() else {
                    return;
                };
                let node = HopNode { inner };
                let out = node.process_events(batch, lagged, &mut online_since);
                let l = lock(&node.inner.listener).clone();
                drop(node);
                if let (Some(l), false) = (l, out.is_empty()) {
                    let _ = tokio::task::spawn_blocking(move || {
                        for e in out {
                            l.on_event(e);
                        }
                    })
                    .await;
                }
            }
        })
    }

    /// Turns network events into app events; applies the image fetch policy.
    fn process_events(
        &self,
        batch: Vec<NetEvent>,
        lagged: bool,
        online_since: &mut Option<Instant>,
    ) -> Vec<HopEvent> {
        let mut out: Vec<HopEvent> = Vec::new();
        let push = |out: &mut Vec<HopEvent>, e: HopEvent| {
            if !out.contains(&e) {
                out.push(e);
            }
        };
        if lagged {
            for e in lag_events() {
                push(&mut out, e);
            }
        }
        let restoring = &self.inner.restoring;
        let mut profiles: Vec<String> = Vec::new();
        let mut images: Vec<(PublicKey, [u8; 32], u32)> = Vec::new();
        let mut chat_media: Vec<(PublicKey, [u8; 32], u32)> = Vec::new(); // chat
        let mut join_requests: Vec<([u8; 16], hop_proto::MsgId)> = Vec::new(); // groups (0.8)
        let mut karma = false; // karma: something that may change my karma
        let mut friends_may_change = false; // profile: friend keys
        let mut private_ids: Vec<hop_proto::MsgId> = Vec::new(); // multi-device (#126)
        let mut device_inbox = false;
        let mut key_authors: Vec<PublicKey> = Vec::new();
        for e in batch {
            match e {
                NetEvent::Ingested(list) => {
                    for i in list {
                        karma |= i.new && crate::karma::affects_karma(i.kind);
                        friends_may_change |= i.new && crate::profile_lane::affects_friends(i.kind);
                        // multi-device (#126)
                        if i.new && matches!(i.kind, ContentKind::Dm | ContentKind::GroupMsg) {
                            private_ids.push(i.id);
                        }
                        device_inbox |= i.sync_items;
                        if i.new
                            && i.kind == ContentKind::FriendKeys
                            && !key_authors.contains(&i.author)
                        {
                            key_authors.push(i.author);
                        }
                        if i.kind == ContentKind::HandoverCancelled && i.author == self.inner.me {
                            self.handover_cancelled(&i.id);
                        }
                        if i.devices_changed == Some(self.inner.me) {
                            push(&mut out, HopEvent::DevicesChanged);
                        }
                        // jam: a member's events of the room I am in, carried by a feed.
                        if i.new
                            && i.kind == ContentKind::JamRelay
                            && !self.jam_relay_ingested(&i.id)
                        {
                            // Not my room: maybe a friend's personal Jam (#92),
                            // or a chat Jam whose card should look again (#130).
                            push(&mut out, HopEvent::FriendsJamsChanged);
                            for e in self.jam_relay_elsewhere(&i.id) {
                                push(&mut out, e);
                            }
                        }
                        if i.new && i.kind == ContentKind::JamLive {
                            push(&mut out, HopEvent::FriendsJamsChanged);
                        }
                        match i.kind {
                            ContentKind::Dm
                            | ContentKind::Invite
                            | ContentKind::GroupMsg
                            | ContentKind::JamRelay
                            | ContentKind::JamLive => {}
                            _ => push(&mut out, HopEvent::TimelineChanged),
                        }
                        if i.notified {
                            push(&mut out, HopEvent::NotificationsChanged);
                        }
                        if let Some(p) = i.dm_with {
                            push(
                                &mut out,
                                HopEvent::MessagesChanged {
                                    with_feed: p.to_feed_id(),
                                },
                            );
                        }
                        if let Some(ts) = i.nudged {
                            push(
                                &mut out,
                                HopEvent::Nudged {
                                    from_feed: i.author.to_feed_id(),
                                    ts,
                                },
                            );
                        }
                        if let Some(g) = i.group {
                            push(
                                &mut out,
                                HopEvent::GroupsChanged {
                                    group_id: crate::views::hex(&g),
                                },
                            );
                            // groups (0.8): someone asked to join through a link.
                            if i.join_request && i.new {
                                join_requests.push((g, i.id));
                            }
                        }
                        if i.profile_changed {
                            let f = i.author.to_feed_id();
                            if !profiles.contains(&f) {
                                profiles.push(f);
                            }
                        }
                        for (h, size) in i.images {
                            images.push((i.author, h, size));
                        }
                        // chat: attachments of new chat messages.
                        chat_media.extend(i.chat_media.iter().map(|(h, s)| (i.author, *h, *s)));
                        // chat lane: app records from others (moves, list edits, nudge kinds).
                        if !i.chat_apps.is_empty() {
                            let key = match (i.dm_with, i.group) {
                                (_, Some(g)) => Some(hop_store::ChatKey::Group(g)),
                                (Some(p), None) => Some(hop_store::ChatKey::Direct(p)),
                                _ => None,
                            };
                            if let Some(k) = key {
                                for rec in &i.chat_apps {
                                    // chat lane (#121): fetch a view-once attachment (ciphertext).
                                    if let Some((_, h, size)) = rec.view_once() {
                                        chat_media.push((i.author, h, size));
                                    }
                                    // money lane (#94): answers to file offers drive transfers.
                                    if rec.kind == crate::files::ANSWER_KIND
                                        && matches!(k, hop_store::ChatKey::Direct(_))
                                    {
                                        self.file_answer_on(
                                            &i.author,
                                            &rec.target.to_msg_id(),
                                            &rec.data,
                                        );
                                    }
                                    out.push(self.chat_app_event(&i.author, k, rec));
                                }
                            }
                        }
                        // jam: someone invited me to a Jam.
                        if i.jam_invite {
                            let key = match (i.dm_with, i.group) {
                                (_, Some(g)) => Some(hop_store::ChatKey::Group(g)),
                                (Some(p), None) => Some(hop_store::ChatKey::Direct(p)),
                                _ => None,
                            };
                            if let Some(e) = key.and_then(|k| self.jam_invited(i.author, i.id, k)) {
                                out.push(e);
                            }
                        }
                    }
                }
                NetEvent::PeersChanged => {
                    if online_since.is_none() {
                        *online_since = Some(Instant::now());
                    }
                    push(&mut out, HopEvent::StatusChanged);
                }
                NetEvent::SyncDone { peer, has_my_feed } => {
                    self.record_sync_done(peer); // growth: network health
                    // A refetch ends only once my feed is back, never on an empty copy.
                    if has_my_feed
                        && restoring.load(Ordering::Relaxed)
                        && (!self.inner.refetching.load(Ordering::Relaxed)
                            || self.head_seq(&self.inner.me) > 0)
                    {
                        self.finish_restore();
                        push(&mut out, HopEvent::TimelineChanged);
                    }
                }
                NetEvent::InviteAccepted { .. } => {
                    push(&mut out, HopEvent::NotificationsChanged);
                    push(&mut out, HopEvent::TimelineChanged);
                }
                NetEvent::InviteConfirmed { .. } => push(&mut out, HopEvent::TimelineChanged),
                // #130: someone opened one of my Jam links; or my knock was turned down.
                NetEvent::InviteKnock { peer, nonce } => self.jam_link_knock(peer, nonce),
                NetEvent::InviteDeclined { .. } => {}
                NetEvent::BlobReady { hash } => {
                    // My own image fetched back (after a restore): pin it.
                    let mine = self
                        .store()
                        .my_image_hashes()
                        .map(|v| v.contains(&hash))
                        .unwrap_or(false);
                    if mine {
                        self.blobs().pin(&hash);
                    }
                    self.chat_blob_ready(&hash); // chat
                    push(
                        &mut out,
                        HopEvent::ImageReady {
                            hash: crate::views::hex(&hash),
                        },
                    );
                }
                NetEvent::Call(info) => out.push(crate::calls::call_event(info)),
                NetEvent::Jam(e) => out.extend(self.jam_event(e)), // jam
                // chat: a read receipt.
                NetEvent::Seen { peer, seq } => {
                    if let Some(e) = self.chat_seen(peer, seq) {
                        push(&mut out, e);
                    }
                }
                NetEvent::SeenGroup { peer, group, seq } => {
                    if let Some(e) = self.chat_seen_group(peer, group, seq) {
                        push(&mut out, e);
                    }
                }
                NetEvent::Typing { peer, group } => {
                    if let Some(e) = self.chat_typing_event(peer, group) {
                        out.push(e);
                    }
                }
            }
        }
        if !profiles.is_empty() {
            push(&mut out, HopEvent::ProfilesChanged { feeds: profiles });
        }
        // groups (0.8): let people in through an open link, or tell the app.
        let mut groups: Vec<[u8; 16]> = join_requests.iter().map(|(g, _)| *g).collect();
        groups.dedup();
        for g in groups {
            let ids: Vec<hop_proto::MsgId> = join_requests
                .iter()
                .filter(|(x, _)| *x == g)
                .map(|(_, id)| *id)
                .collect();
            out.extend(self.on_join_requests(g, &ids));
        }
        if karma && let Some(e) = self.karma_event() {
            out.push(e);
        }
        if !images.is_empty() {
            self.auto_fetch(images);
        }
        if !chat_media.is_empty() {
            self.fetch_chat_media_list(chat_media); // chat
        }
        if friends_may_change {
            self.sync_friend_keys_soon(); // profile: new friends get my friend keys
        }
        // multi-device (#126): forward what my devices can't open; act on sync items.
        self.forward_ids(&private_ids);
        self.sync_friend_keys_of(&key_authors);
        if device_inbox {
            let weak = Arc::downgrade(&self.inner);
            self.inner.handle.spawn_blocking(move || {
                if let Some(inner) = weak.upgrade() {
                    HopNode { inner }.process_device_inbox();
                }
            });
        }
        if restoring.load(Ordering::Relaxed)
            && online_since.is_some_and(|t| t.elapsed() > RESTORE_GRACE)
            && !self.inner.refetching.load(Ordering::Relaxed)
        {
            self.finish_restore();
        }
        out
    }

    /// Image fetch policy: hops 0..1 always; hop 2 only with
    /// `auto_download_network` on an unmetered network; pubs fetch every
    /// image of the feeds they replicate.
    fn auto_fetch(&self, images: Vec<(PublicKey, [u8; 32], u32)>) {
        let hops = match self.store().hops() {
            Ok(h) => h,
            Err(_) => return,
        };
        let network_ok = self.inner.auto_download_network.load(Ordering::Relaxed)
            && !self.inner.metered.load(Ordering::Relaxed);
        let wanted: Vec<_> = images
            .into_iter()
            .filter(|(author, _, _)| {
                self.inner.opts.is_pub
                    || match hops.get(author) {
                        Some(h) if h <= 1 => true,
                        Some(2) => network_ok,
                        _ => false,
                    }
            })
            .filter(|(_, h, _)| !self.blobs().has(h))
            .collect();
        if wanted.is_empty() {
            return;
        }
        self.with_net(|net| {
            for (author, h, size) in wanted {
                net.fetch_blob(h, size, vec![author]);
            }
        });
    }

    /// Re-queues recent images that the policy wants but we do not hold
    /// (after start, restore, or a policy change).
    pub(crate) fn requeue_images(&self) {
        let found = {
            let mut store = self.store();
            let Ok(hops) = store.hops() else {
                return;
            };
            let mut authors = hops.at(0);
            authors.extend(hops.at(1));
            let network_ok = self.inner.auto_download_network.load(Ordering::Relaxed)
                && !self.inner.metered.load(Ordering::Relaxed);
            if self.inner.opts.is_pub {
                authors = store.held_feeds().unwrap_or_default();
            } else if network_ok {
                authors.extend(hops.at(2));
            }
            store.recent_images_by(&authors, 500).unwrap_or_default()
        };
        let missing: Vec<_> = {
            let blobs = self.blobs();
            found
                .into_iter()
                .filter(|(h, _, _)| !blobs.has(h))
                .collect()
        };
        if missing.is_empty() {
            return;
        }
        self.with_net(|net| {
            for (h, size, author) in missing {
                net.fetch_blob(h, size, vec![author]);
            }
        });
    }

    fn require_post(&self, id: &Hash) -> Result<hop_store::PostRow, HopError> {
        self.store().post(id)?.ok_or(HopError::NotFound)
    }
}

#[uniffi::export]
impl HopNode {
    /// Opens the node in `data_dir`, creating an identity if absent.
    #[uniffi::constructor]
    pub fn open(data_dir: String, config: NodeConfig) -> Result<Arc<HopNode>, HopError> {
        Self::open_with(&data_dir, config, NodeOptions::default())
    }

    /// Restores an identity from its 24-word mnemonic into `data_dir`.
    #[uniffi::constructor]
    pub fn restore(
        data_dir: String,
        mnemonic: String,
        config: NodeConfig,
    ) -> Result<Arc<HopNode>, HopError> {
        Self::restore_with(&data_dir, &mnemonic, config, NodeOptions::default())
    }

    /// Begins networking. Idempotent.
    pub fn start(&self) -> Result<(), HopError> {
        if lock(&self.inner.net).is_some() {
            return Ok(());
        }
        let cfg = self.net_config();
        let store = self.inner.store.clone();
        let blobs = self.inner.blobs.clone();
        let identity = self.inner.identity.clone();
        let net = self
            .block_on(async move { Net::start(store, blobs, &identity, cfg).await })
            .map_err(|e| HopError::Network { msg: e.to_string() })?;
        net.set_media_sink(lock(&self.inner.media).clone());
        net.set_restoring(self.is_restoring());
        net.jam_set_identity(&self.inner.identity); // jam: signs room events
        for code in &self.inner.config.pubs {
            if let Ok(inv) = Invite::decode(code) {
                net.add_peer_addr(inv.inviter, &inv.addr);
            }
        }
        let pump = self.spawn_pump(&net);
        *lock(&self.inner.pump) = Some(pump);
        self.spawn_link_server(&net); // multi-device (#126)
        self.files_started(&net); // money lane (#94)
        let task = self.spawn_pub_task(self.pub_task_every());
        if let Some(old) = lock(&self.inner.pub_task).replace(task) {
            old.abort();
        }
        let mut guard = lock(&self.inner.net);
        if guard.is_some() {
            // Raced with another start(); keep the first.
            drop(guard);
            self.block_on(net.shutdown());
            return Ok(());
        }
        *guard = Some(net);
        drop(guard);
        self.requeue_images();
        self.requeue_chat_media(); // chat
        self.sync_friend_keys_soon(); // profile
        self.spawn_device_tasks(); // multi-device (#126)
        self.emit(vec![HopEvent::StatusChanged]);
        Ok(())
    }

    /// Stops networking gracefully. Idempotent.
    pub fn stop(&self) {
        for t in lock(&self.inner.devices.tasks).drain(..) {
            t.abort();
        }
        // The room went with the network: the app hears so and closes its player.
        // stop_net() aborts the pump and the pub task itself.
        if let Some(cur) = self.stop_net() {
            self.jam_gone(cur);
        }
    }

    pub fn set_listener(&self, listener: Box<dyn HopListener>) {
        *lock(&self.inner.listener) = Some(Arc::from(listener));
    }

    pub fn me(&self) -> Result<ProfileView, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.profile(&self.inner.me)
    }

    /// My 24 backup words. A linked device holds only its own device key, whose words would
    /// restore a new, empty account, so it has none to give: they're on the main device.
    pub fn export_mnemonic(&self) -> Result<String, HopError> {
        if self.inner.linked {
            return Err(HopError::invalid(
                "this device is linked to your account; your backup words are on your main device",
            ));
        }
        Ok(mnemonic::to_mnemonic(&self.inner.identity))
    }

    pub fn post(
        &self,
        text: String,
        reply_to: Option<String>,
        quote: Option<String>,
    ) -> Result<PostView, HopError> {
        let reply_to = reply_to.as_deref().map(parse_msg).transpose()?;
        let quote = quote.as_deref().map(parse_msg).transpose()?;
        let root = match reply_to {
            Some(parent) => Some(
                self.store()
                    .post(&parent)?
                    .and_then(|p| p.root)
                    .unwrap_or(parent),
            ),
            None => None,
        };
        let text = text.trim();
        // Karma tiers decide how long my own posts may be (hop_store::karma).
        let limit = self.post_limit_of(&self.inner.me)?;
        if text.chars().count() > limit {
            return Err(HopError::invalid(format!(
                "post is longer than {limit} characters"
            )));
        }
        let msg = self.publish(Content::post(text, reply_to, root, quote))?;
        let store = self.store();
        let row = crate::devices::post_row(&store, &msg)?; // multi-device: may be pending
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.post(&row, None)
    }

    pub fn like(&self, id: String) -> Result<(), HopError> {
        let target = parse_msg(&id)?;
        self.require_post(&target)?;
        if self.store().post_stats(&target)?.liked_by_me {
            return Ok(());
        }
        self.publish(Content::Like { target })?;
        Ok(())
    }

    pub fn unlike(&self, id: String) -> Result<(), HopError> {
        let target = parse_msg(&id)?;
        if !self.store().post_stats(&target)?.liked_by_me {
            return Ok(());
        }
        self.publish(Content::Unlike { target })?;
        Ok(())
    }

    pub fn repost(&self, id: String) -> Result<(), HopError> {
        let target = parse_msg(&id)?;
        self.require_post(&target)?;
        if self.store().my_repost_of(&target)?.is_some() {
            return Ok(());
        }
        self.publish(Content::Repost { target })?;
        Ok(())
    }

    /// Deletes my post `id`, or undoes my repost of `id`.
    pub fn delete_post(&self, id: String) -> Result<(), HopError> {
        let target = parse_msg(&id)?;
        let row = self.store().post(&target)?;
        match row {
            Some(r) if r.author == self.inner.me => {
                if !r.deleted {
                    self.publish(Content::Delete { target })?;
                }
                Ok(())
            }
            _ => {
                let repost = self.store().my_repost_of(&target)?;
                match repost {
                    Some(rid) => {
                        self.publish(Content::Delete { target: rid })?;
                        Ok(())
                    }
                    None => Err(HopError::invalid("you can only delete your own posts")),
                }
            }
        }
    }

    pub fn follow(&self, feed: String) -> Result<(), HopError> {
        let pk = parse_feed(&feed)?;
        if pk == self.inner.me {
            return Err(HopError::invalid("you cannot follow yourself"));
        }
        if self.store().follows(&self.inner.me, &pk)? {
            return Ok(());
        }
        if self.store().is_blocked(&pk)? {
            self.publish(Content::Unblock { feed: pk })?;
        }
        self.publish(Content::Follow { feed: pk })?;
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.dial_now(pk);
        }
        self.sync_friend_keys_soon(); // profile: following back makes a friend
        Ok(())
    }

    pub fn unfollow(&self, feed: String) -> Result<(), HopError> {
        let pk = parse_feed(&feed)?;
        if !self.store().follows(&self.inner.me, &pk)? {
            return Ok(());
        }
        self.publish(Content::Unfollow { feed: pk })?;
        Ok(())
    }

    pub fn block(&self, feed: String) -> Result<(), HopError> {
        let pk = parse_feed(&feed)?;
        if pk == self.inner.me {
            return Err(HopError::invalid("you cannot block yourself"));
        }
        if self.store().is_blocked(&pk)? {
            return Ok(());
        }
        if self.store().follows(&self.inner.me, &pk)? {
            self.publish(Content::Unfollow { feed: pk })?;
        }
        self.publish(Content::Block { feed: pk })?;
        {
            let mut store = self.store();
            store.prune_feed(&pk)?;
            store.remove_correspondent(&pk)?;
        }
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.refresh();
        }
        Ok(())
    }

    pub fn unblock(&self, feed: String) -> Result<(), HopError> {
        let pk = parse_feed(&feed)?;
        if !self.store().is_blocked(&pk)? {
            return Ok(());
        }
        self.publish(Content::Unblock { feed: pk })?;
        Ok(())
    }

    pub fn set_profile(
        &self,
        display_name: Option<String>,
        bio: Option<String>,
    ) -> Result<(), HopError> {
        self.publish(Content::Profile {
            display_name: clean(display_name),
            bio: clean(bio),
            is_pub: self.inner.opts.is_pub,
            avatar: None,
        })?;
        Ok(())
    }

    /// Posts and reposts by hops 0..1, newest first.
    pub fn home_timeline(
        &self,
        limit: u32,
        before_ts: Option<i64>,
    ) -> Result<Vec<PostView>, HopError> {
        let mut store = self.store();
        let hops = store.hops()?;
        let mut authors = hops.at(0);
        authors.extend(hops.at(1));
        let items = store.timeline(&authors, true, limit, before_ts)?;
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut out = Vec::with_capacity(items.len());
        for it in items {
            if let Some(row) = store.post(&it.post)?
                && ctx.visible(&row)
            {
                let mut view = ctx.post(&row, it.reposted_by.as_ref().map(|r| (r, it.sort_ts)))?;
                view.sort_ts = it.sort_ts;
                out.push(view);
            }
        }
        Ok(out)
    }

    /// Posts by hop-2 feeds only.
    pub fn network_timeline(
        &self,
        limit: u32,
        before_ts: Option<i64>,
    ) -> Result<Vec<PostView>, HopError> {
        let mut store = self.store();
        let authors = store.hops()?.at(2);
        let items = store.timeline(&authors, false, limit, before_ts)?;
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut out = Vec::with_capacity(items.len());
        for it in items {
            if let Some(row) = store.post(&it.post)?
                && ctx.visible(&row)
            {
                let mut view = ctx.post(&row, None)?;
                view.sort_ts = it.sort_ts;
                out.push(view);
            }
        }
        Ok(out)
    }

    pub fn thread(&self, id: String) -> Result<ThreadView, HopError> {
        let target = parse_msg(&id)?;
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let row = store.post(&target)?.ok_or(HopError::NotFound)?;
        if !ctx.visible(&row) {
            return Err(HopError::NotFound);
        }
        let mut ancestors = Vec::new();
        let mut seen = HashSet::new();
        let mut cursor = row.reply_to;
        while let Some(pid) = cursor {
            if ancestors.len() >= 50 || !seen.insert(pid) {
                break;
            }
            match store.post(&pid)? {
                Some(p) => {
                    cursor = p.reply_to;
                    if ctx.visible(&p) {
                        ancestors.push(ctx.post(&p, None)?);
                    }
                }
                None => break,
            }
        }
        ancestors.reverse();
        let replies = ctx.posts(&store.replies_to(&target, 500)?)?;
        Ok(ThreadView {
            ancestors,
            post: ctx.post(&row, None)?,
            replies,
        })
    }

    pub fn profile(&self, feed: String) -> Result<ProfileView, HopError> {
        let pk = parse_feed(&feed)?;
        let store = self.store();
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.profile(&pk)
    }

    pub fn posts_by(
        &self,
        feed: String,
        limit: u32,
        before_ts: Option<i64>,
    ) -> Result<Vec<PostView>, HopError> {
        let pk = parse_feed(&feed)?;
        let store = self.store();
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.posts(&store.posts_by(&pk, false, limit, before_ts)?)
    }

    pub fn replies_by(
        &self,
        feed: String,
        limit: u32,
        before_ts: Option<i64>,
    ) -> Result<Vec<PostView>, HopError> {
        let pk = parse_feed(&feed)?;
        let store = self.store();
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.posts(&store.posts_by(&pk, true, limit, before_ts)?)
    }

    pub fn likes_by(
        &self,
        feed: String,
        limit: u32,
        before_ts: Option<i64>,
    ) -> Result<Vec<PostView>, HopError> {
        let pk = parse_feed(&feed)?;
        let store = self.store();
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.posts(&store.likes_by(&pk, limit, before_ts)?)
    }

    pub fn following(&self, feed: String) -> Result<Vec<ProfileView>, HopError> {
        let pk = parse_feed(&feed)?;
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        store
            .follows_of(&pk)?
            .iter()
            .filter(|p| !ctx.blocked.contains(p))
            .map(|p| ctx.profile(p))
            .collect()
    }

    pub fn followers(&self, feed: String) -> Result<Vec<ProfileView>, HopError> {
        let pk = parse_feed(&feed)?;
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        store
            .followers_of(&pk)?
            .iter()
            .filter(|p| !ctx.blocked.contains(p))
            .map(|p| ctx.profile(p))
            .collect()
    }

    /// Hop-2 feeds I don't follow, ranked by how many people I follow follow them.
    pub fn suggestions(&self, limit: u32) -> Result<Vec<ProfileView>, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let pubs = store.pub_marked_feeds()?;
        let hop1: HashSet<PublicKey> = ctx.hops.at(1).into_iter().collect();
        let mut ranked: Vec<(usize, PublicKey)> = Vec::new();
        for c in ctx.hops.at(2) {
            if ctx.my_follows.contains(&c) || pubs.contains(&c) {
                continue;
            }
            let mutuals = store
                .followers_of(&c)?
                .into_iter()
                .filter(|f| hop1.contains(f))
                .count();
            ranked.push((mutuals, c));
        }
        ranked.sort_by(|a, b| b.0.cmp(&a.0).then(a.1.cmp(&b.1)));
        ranked
            .into_iter()
            .take(limit as usize)
            .map(|(_, pk)| ctx.profile(&pk))
            .collect()
    }

    pub fn search(&self, query: String) -> Result<SearchResults, HopError> {
        let q = query.trim();
        if q.is_empty() {
            return Ok(SearchResults {
                people: vec![],
                posts: vec![],
            });
        }
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut people_keys = store.search_people(q, 50)?;
        // An exact feed id finds that profile even if we hold nothing of it.
        if let Ok(pk) = PublicKey::parse(q)
            && !people_keys.contains(&pk)
        {
            people_keys.insert(0, pk);
        }
        let people = people_keys
            .iter()
            .filter(|p| !ctx.blocked.contains(p))
            .map(|p| ctx.profile(p))
            .collect::<Result<Vec<_>, _>>()?;
        let posts = ctx.posts(&store.search_posts(q, 50)?)?;
        Ok(SearchResults { people, posts })
    }

    pub fn notifications(&self, limit: u32) -> Result<Vec<NotificationView>, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut out = Vec::new();
        for n in store.notifications(limit)? {
            if ctx.blocked.contains(&n.actor) {
                continue;
            }
            let post = match n.post {
                Some(p) => match store.post(&p)? {
                    Some(row) => Some(ctx.post(&row, None)?),
                    None => None,
                },
                None => None,
            };
            let mut kind: NotificationKind = n.kind.into();
            if kind == NotificationKind::Follow {
                kind = crate::friends::follow_kind(&store, &n.actor, n.ts);
            }
            out.push(NotificationView {
                id: n.id.to_string(),
                kind,
                priority: kind.priority(),
                actor: ctx.profile(&n.actor)?,
                post,
                ts: n.ts,
                read: n.read,
            });
        }
        Ok(out)
    }

    pub fn mark_notifications_read(&self) -> Result<(), HopError> {
        self.store().mark_notifications_read()?;
        self.sync_read(hop_proto::devices::Convo::Notifications); // multi-device (#126)
        self.emit(vec![HopEvent::NotificationsChanged]);
        Ok(())
    }

    pub fn conversations(&self) -> Result<Vec<ConversationView>, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        store
            .conversations()?
            .into_iter()
            .filter(|c| !ctx.blocked.contains(&c.peer))
            .map(|c| {
                Ok(ConversationView {
                    peer: ctx.profile(&c.peer)?,
                    last_text: c.last_text,
                    last_ts: c.last_ts,
                    unread: c.unread,
                })
            })
            .collect()
    }

    /// The last `limit` messages with `with_feed` (oldest first); marks them read.
    pub fn messages(
        &self,
        with_feed: String,
        limit: u32,
    ) -> Result<Vec<ChatMessageView>, HopError> {
        let pk = parse_feed(&with_feed)?;
        let mut store = self.store();
        let rows = store.dm_messages(&pk, limit)?;
        if rows.iter().any(|r| !r.read) {
            store.mark_dms_read(&pk)?;
        }
        // chat: also clear 0.4 chat items, so notification "mark read" covers them.
        store.mark_chat_read(&hop_store::ChatKey::Direct(pk))?;
        Ok(rows
            .into_iter()
            .map(|r| ChatMessageView {
                id: r.id.to_msg_id(),
                from_me: r.from_me,
                text: r.text,
                ts: r.ts,
            })
            .collect())
    }

    /// Sends an end-to-end encrypted message to someone within 2 hops
    /// (or who has messaged me).
    pub fn send_message(&self, to_feed: String, text: String) -> Result<ChatMessageView, HopError> {
        let to = parse_feed(&to_feed)?;
        if to == self.inner.me {
            return Err(HopError::invalid("you cannot message yourself"));
        }
        {
            let store = self.store();
            if store.is_blocked(&to)? {
                return Err(HopError::invalid("you blocked this person"));
            }
            let in_hops = store.hops()?.get(&to).is_some();
            let correspondent = store.correspondents()?.contains(&to);
            if !in_hops && !correspondent {
                return Err(HopError::invalid(
                    "you can message people within 2 hops of you",
                ));
            }
        }
        let msg = if self.is_linked() {
            // multi-device (#126): the main device sends it.
            self.request_chat(
                &hop_store::ChatKey::Direct(to),
                hop_proto::chat::ChatBody::Message(hop_proto::chat::ChatMessage {
                    text: text.trim().to_string(),
                    reply_to: None,
                    media: Vec::new(),
                    shared_post: None,
                }),
            )?
        } else {
            let envelope = dm::seal(&self.inner.identity, &to, text.trim())?;
            self.publish(Content::Dm { envelope })?
        };
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.dm_sent(to, msg.raw.clone());
        }
        self.emit(vec![HopEvent::MessagesChanged {
            with_feed: to.to_feed_id(),
        }]);
        Ok(ChatMessageView {
            id: msg.id.to_msg_id(),
            from_me: true,
            text: text.trim().to_string(),
            ts: msg.ts,
        })
    }

    /// Feed ids of the pubs I use.
    pub fn pubs(&self) -> Result<Vec<String>, HopError> {
        Ok(self
            .store()
            .pubs()?
            .into_iter()
            .map(|(p, _)| p.to_feed_id())
            .collect())
    }

    /// Creates a new invite code (recorded in my feed).
    pub fn create_invite(&self) -> Result<String, HopError> {
        if self.inner.opts.is_pub {
            return self.pub_invite();
        }
        let mut nonce = [0u8; 16];
        random_bytes(&mut nonce);
        self.publish(Content::Invite { nonce })?;
        Ok(self.invite_code(nonce))
    }

    /// Accepts an invite: follows the inviter (or adds it as a pub), dials
    /// it and waits briefly for confirmation. Returns the inviter.
    pub fn accept_invite(&self, code: String) -> Result<ProfileView, HopError> {
        let inv = Invite::decode(&code)?;
        let inviter = inv.inviter;
        if inviter == self.inner.me {
            return Err(HopError::invalid("this is your own invite"));
        }
        if self.store().is_blocked(&inviter)? {
            return Err(HopError::invalid("you blocked this person"));
        }
        if inv.is_pub() {
            self.store().add_pub(&inviter, None)?;
        } else {
            if !self.store().follows(&self.inner.me, &inviter)? {
                self.publish(Content::Follow { feed: inviter })?;
            }
            // account: the signed record that this invite brought me in
            // (karma's "invited a friend"). Only the first one counts.
            if !self.store().has_joined(&self.inner.me)? {
                self.publish(Content::Joined {
                    inviter,
                    nonce: inv.nonce,
                })?;
            }
        }
        self.store().add_pending_accept(&inviter, &inv.nonce)?;
        let rx = lock(&self.inner.net).as_ref().map(|net| {
            let rx = net.subscribe();
            net.add_peer_addr(inviter, &inv.addr);
            net.refresh();
            net.accept_invite(inviter, inv.nonce);
            rx
        });
        if let Some(mut rx) = rx {
            let _ = self.block_on(async move {
                tokio::time::timeout(Duration::from_secs(10), async {
                    loop {
                        match rx.recv().await {
                            Ok(NetEvent::InviteConfirmed { inviter: i }) if i == inviter => return,
                            Ok(_) | Err(RecvError::Lagged(_)) => continue,
                            Err(RecvError::Closed) => return,
                        }
                    }
                })
                .await
            });
        } else {
            let addr = inv.addr.clone();
            let bytes = Invite {
                inviter: PublicKey([0; 32]),
                addr,
                nonce: [0; 16],
                flags: 0,
            }
            .encode();
            self.store().set_addr(&inviter, bytes.as_bytes())?;
        }
        self.emit(vec![HopEvent::TimelineChanged]);
        let store = self.store();
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.profile(&inviter)
    }

    pub fn status(&self) -> Result<NodeStatus, HopError> {
        let net_status = lock(&self.inner.net).as_ref().map(|n| n.status());
        let store = self.store();
        let feeds = store.held_feeds()?.len() as u32;
        let messages = store.message_count()?;
        let ns = net_status.unwrap_or_default();
        Ok(NodeStatus {
            online: ns.online,
            peers: ns.peers,
            feeds,
            messages,
            node_id: self.feed_id(),
            relay_url: ns.relay_url,
        })
    }
}

/// What the app hears when the pump missed network events (a burst
/// overflowed its channel): everything may have changed, including any chat.
/// An empty `with_feed` / `group_id` means "any chat": open chats and the
/// inbox reload, so a message ingested in the burst cannot stay invisible.
pub(crate) fn lag_events() -> Vec<HopEvent> {
    vec![
        HopEvent::TimelineChanged,
        HopEvent::NotificationsChanged,
        HopEvent::StatusChanged,
        HopEvent::MessagesChanged {
            with_feed: String::new(),
        },
        HopEvent::GroupsChanged {
            group_id: String::new(),
        },
    ]
}

impl HopNode {
    /// Stops networking; the Jam room I was in, which went with it.
    pub(crate) fn stop_net(&self) -> Option<crate::jam::Current> {
        if let Some(p) = lock(&self.inner.pump).take() {
            p.abort();
        }
        if let Some(p) = lock(&self.inner.pub_task).take() {
            p.abort();
        }
        self.inner.files.halt();
        // My last Jam events go to my feed (the pump that posts them is gone):
        // whoever reads the room later sees what I did, and that I was in it.
        if let Some(carry) = self.with_net(|n| n.jam_detach()).flatten() {
            self.post_relay(carry.room, carry.pending());
        }
        let net = lock(&self.inner.net).take();
        if let Some(net) = net {
            self.block_on(net.shutdown());
        }
        // The room went with the network: no invite card should still say I'm in it.
        let cur = lock(&self.inner.jam).current.take();
        let _ = self.store().checkpoint();
        self.emit(vec![HopEvent::StatusChanged]);
        cur
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A burst that overflows the pump must not leave an open chat stale: the
    /// app gets "any chat changed" for private chats and groups.
    #[test]
    fn a_lag_reloads_every_chat() {
        let e = lag_events();
        assert!(e.contains(&HopEvent::MessagesChanged {
            with_feed: String::new()
        }));
        assert!(e.contains(&HopEvent::GroupsChanged {
            group_id: String::new()
        }));
        assert!(e.contains(&HopEvent::TimelineChanged));
    }
}
