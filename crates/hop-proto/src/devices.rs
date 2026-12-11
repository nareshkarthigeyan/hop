//! Multi-device accounts (#126; `docs/MULTI_DEVICE.md`): extension variants 60 to 69.
//!
//! Like the profile and jam lanes these ride the extension envelope with explicit indices:
//! `EXT_TAG ‖ varint(index) ‖ postcard(body)`. Versions that don't know them keep the message
//! as an opaque `Dm`: valid, stored, relayed, chain intact, shown nowhere
//! (`tests/compat_devices.rs` pins this against 0.9.1).
//!
//! | index | content | where |
//! |---|---|---|
//! | 60 | [`crate::Content::Devices`] | account feed: the signed list of linked devices |
//! | 61 | [`crate::Content::DeviceSync`] | device feeds: records sealed to the account's devices |
//! | 62 | [`crate::Content::Handover`] | account feed: the last record of a main device |
//! | 63 | [`crate::Content::HandoverCancelled`] | account feed: a handover that didn't happen |
//!
//! Also here: the own-device sync records ([`SyncPlain`], [`SyncItem`]), the placeholder ids
//! a linked device uses for content the main device hasn't signed yet, and the deterministic
//! slot order for group messages with device slots.

use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

use crate::ProtoError;
use crate::chat::ChatBody;
use crate::friend_keys::{EpochKey, PrivatePhotoPlain};
use crate::group::{GroupBody, GroupId, MAX_GROUP_MEMBERS};
use crate::keys::{Identity, MsgId, PublicKey, x25519_public};
use crate::message::{Content, MAX_ENVELOPE_BYTES, bad_chars};

/// `Content::Devices`.
pub const EXT_DEVICES: u32 = 60;
/// `Content::DeviceSync`.
pub const EXT_DEVICE_SYNC: u32 = 61;
/// `Content::Handover`.
pub const EXT_HANDOVER: u32 = 62;
/// `Content::HandoverCancelled`.
pub const EXT_HANDOVER_CANCELLED: u32 = 63;
/// The indices this module owns.
pub const EXT_RANGE: std::ops::RangeInclusive<u32> = 60..=69;

/// Version of the `Devices` and `Handover` records.
pub const DEVICES_VERSION: u8 = 1;
/// Most linked devices per account (the main device not counted).
pub const MAX_LINKED_DEVICES: usize = 4;
/// Most revocations a `Devices` record carries (newest first).
pub const MAX_REVOKED: usize = 64;
/// Longest device name, in characters.
pub const MAX_DEVICE_NAME_CHARS: usize = 40;
/// Most items in one sync record.
pub const MAX_SYNC_ITEMS: usize = 64;
/// Most ops in one request.
pub const MAX_REQUEST_OPS: usize = 16;
/// Longest synced setting key, in bytes.
pub const MAX_SETTING_KEY: usize = 64;
/// Longest failure reason, in characters.
pub const MAX_REASON_CHARS: usize = 200;

/// Account capability: reads DM envelope v4 and device slots.
pub const CAP_DEVICE_SLOTS: u32 = 1;
/// Account capability (phase 6, reserved): accepts device-signed chat.
pub const CAP_DEVICE_CHAT: u32 = 2;

/// HKDF info of own-device sync envelopes (group layout, version 1).
const SYNC_WRAP_INFO: &[u8] = b"hop/devsync/1/wrap";
const SYNC_VERSION: u8 = 1;

/// What kind of device it is (shown in Settings → Devices).
pub mod kind {
    pub const PHONE: u8 = 0;
    pub const TABLET: u8 = 1;
    pub const DESKTOP: u8 = 2;
    pub const WEB: u8 = 3;
}

/// One linked device in the public list. Names are private (`SyncItem::Names`).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeviceEntry {
    /// The device key: its node id and the key of its device feed.
    pub key: PublicKey,
    pub added_ms: i64,
    /// [`kind`]; unknown values read as a phone.
    pub kind: u8,
}

/// A device that is no longer part of the account.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Revoked {
    pub key: PublicKey,
    /// The highest seq of its device feed that counts; later records are ignored.
    pub last_seq: u64,
    pub at_ms: i64,
}

/// `Devices` (extension 60): the account's linked devices, signed by the account (the main
/// device) in the account feed. The highest-seq one wins.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeviceList {
    pub version: u8,
    /// The main device's sync feed (`S`): not a node key.
    pub sync_key: PublicKey,
    pub devices: Vec<DeviceEntry>,
    pub revoked: Vec<Revoked>,
    pub caps: u32,
}

impl DeviceList {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        if self.version != DEVICES_VERSION {
            return bad("unknown device list version");
        }
        if self.devices.len() > MAX_LINKED_DEVICES {
            return bad("too many devices");
        }
        if self.revoked.len() > MAX_REVOKED {
            return bad("too many revoked devices");
        }
        x25519_public(&self.sync_key).map_err(|_| ProtoError::BadKey)?;
        let mut seen = std::collections::HashSet::new();
        seen.insert(self.sync_key);
        for d in &self.devices {
            x25519_public(&d.key).map_err(|_| ProtoError::BadKey)?;
            if !seen.insert(d.key) {
                return bad("device listed twice");
            }
        }
        let mut gone = std::collections::HashSet::new();
        for r in &self.revoked {
            if self.devices.iter().any(|d| d.key == r.key) || r.key == self.sync_key {
                return bad("revoked device still listed");
            }
            if !gone.insert(r.key) {
                return bad("device revoked twice");
            }
        }
        Ok(())
    }

    /// Whether `key` is a current linked device.
    pub fn is_linked(&self, key: &PublicKey) -> bool {
        self.devices.iter().any(|d| d.key == *key)
    }

    /// The highest seq of `key`'s device feed that counts: `None` if it is not one of this
    /// account's device feeds at all, `u64::MAX` while it is current.
    pub fn counts_up_to(&self, key: &PublicKey) -> Option<u64> {
        if *key == self.sync_key || self.is_linked(key) {
            return Some(u64::MAX);
        }
        self.revoked
            .iter()
            .find(|r| r.key == *key)
            .map(|r| r.last_seq)
    }

    /// Keys every own-device record is sealed to: the account (the main device) and every
    /// current linked device.
    pub fn sync_recipients(&self, account: &PublicKey) -> Vec<PublicKey> {
        let mut out = vec![*account];
        out.extend(self.devices.iter().map(|d| d.key));
        out
    }
}

#[derive(Serialize, Deserialize)]
pub(crate) struct DevicesBody {
    pub list: DeviceList,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct SyncBody {
    pub envelope: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct HandoverBody {
    pub version: u8,
    pub to: PublicKey,
    pub at_ms: i64,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct CancelBody {
    pub to: PublicKey,
}

/// `EXT_TAG ‖ varint(index) ‖ postcard(body)`, within the envelope limit.
pub(crate) fn envelope<T: Serialize>(index: u32, body: &T) -> Result<Vec<u8>, ProtoError> {
    crate::profile_ext::envelope(index, body)
}

/// The index and body of an extension payload (after `EXT_TAG`), if the index is ours.
pub(crate) fn split(body: &[u8]) -> Option<(u32, &[u8])> {
    let (index, rest): (u32, &[u8]) = postcard::take_from_bytes(body).ok()?;
    EXT_RANGE.contains(&index).then_some((index, rest))
}

/// A whole body: no trailing bytes.
pub(crate) fn body<T: for<'de> Deserialize<'de>>(bytes: &[u8]) -> Option<T> {
    let (v, rest): (T, &[u8]) = postcard::take_from_bytes(bytes).ok()?;
    rest.is_empty().then_some(v)
}

/// A sealed own-device envelope: present and within the envelope limit.
pub(crate) fn validate_sync(envelope: &[u8]) -> Result<(), ProtoError> {
    if envelope.len() < 34 + 48 + 12 + 16 || envelope.len() > MAX_ENVELOPE_BYTES - 16 {
        return Err(ProtoError::Invalid("bad device sync envelope".into()));
    }
    Ok(())
}

// ---------------------------------------------------------------------------------------
// Own-device sync records.

/// A conversation, for read marks.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum Convo {
    Dm(PublicKey),
    Group(GroupId),
    Notifications,
}

/// How long a linked device stays signed in (`docs/MULTI_DEVICE.md` 9.4). Private: it only
/// travels sealed.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SessionPolicy {
    /// 0: until signed out.
    pub max_age_ms: u64,
    /// 0: no idle limit.
    pub idle_ms: u64,
    /// Sign out when Hop closes.
    pub on_close: bool,
}

/// The one-day floor of an idle limit.
pub const MIN_IDLE_MS: u64 = 24 * 3600 * 1000;

impl SessionPolicy {
    /// "Until I sign out".
    pub const FOREVER: SessionPolicy = SessionPolicy {
        max_age_ms: 0,
        idle_ms: 0,
        on_close: false,
    };

    /// A fixed length, with an idle limit of the same length.
    pub fn days(days: u64) -> SessionPolicy {
        let ms = days * 24 * 3600 * 1000;
        SessionPolicy {
            max_age_ms: ms,
            idle_ms: ms,
            on_close: false,
        }
    }

    pub fn validate(&self) -> Result<(), ProtoError> {
        if self.idle_ms != 0 && self.idle_ms < MIN_IDLE_MS {
            return Err(ProtoError::Invalid("idle limit under a day".into()));
        }
        Ok(())
    }

    /// Whether `self` is at least as strict as `other` on every limit, so a linked device may
    /// set it for itself.
    pub fn stricter_or_equal(&self, other: &SessionPolicy) -> bool {
        let le = |a: u64, b: u64| b == 0 || (a != 0 && a <= b);
        le(self.max_age_ms, other.max_age_ms)
            && le(self.idle_ms, other.idle_ms)
            && (self.on_close || !other.on_close)
    }

    /// When the session ends by age, if ever.
    pub fn expires_at(&self, linked_ms: i64) -> Option<i64> {
        (self.max_age_ms != 0).then(|| linked_ms.saturating_add(self.max_age_ms as i64))
    }

    /// When the session ends for lack of use, if ever.
    pub fn idle_at(&self, last_used_ms: i64) -> Option<i64> {
        (self.idle_ms != 0).then(|| last_used_ms.saturating_add(self.idle_ms as i64))
    }

    /// Whether a device linked at `linked_ms` and last used at `last_used_ms` is past its
    /// session at `now_ms`. `grace_ms` is added to the idle limit (the main device's day of
    /// grace).
    pub fn expired(&self, now_ms: i64, linked_ms: i64, last_used_ms: i64, grace_ms: i64) -> bool {
        self.expires_at(linked_ms).is_some_and(|t| now_ms >= t)
            || self
                .idle_at(last_used_ms)
                .is_some_and(|t| now_ms >= t.saturating_add(grace_ms))
    }
}

/// A pub the account uses, for linked devices to join.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct PubEntry {
    pub key: PublicKey,
    /// The pub's invite code, for invite-only pubs.
    pub invite: Option<String>,
}

/// A device's private name.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeviceName {
    pub key: PublicKey,
    pub name: String,
    pub kind: u8,
}

/// A group message a linked device asks the main device to send.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum GroupOp {
    /// A group event (version-1 envelope) at `epoch`, for `to` (the sender's account is
    /// added): a welcome goes to new members only, a join request to admins of a group the
    /// account is not in yet, so the requester names them.
    Event {
        body: GroupBody,
        epoch: u32,
        to: Vec<PublicKey>,
    },
    /// A chat body (version-2 envelope).
    Chat(ChatBody),
}

/// One thing a linked device asks the main device to publish.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Op {
    /// Public or account content, as `Content::to_bytes`; may hold placeholder ids.
    Publish(Vec<u8>),
    SendDm {
        to: PublicKey,
        body: ChatBody,
    },
    SendGroup {
        group: GroupId,
        body: GroupOp,
    },
    /// A private photo post, sealed by the main device with its friend epoch key.
    SealedPost(PrivatePhotoPlain),
    /// An invite code the main device accepts (so the inviter follows the account).
    AcceptInvite(String),
    /// A birthday as `(day, month)`; `None` stops sharing it.
    Birthday(Option<(u8, u8)>),
}

/// What became of a request.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Outcome {
    /// Every op published; the ids of the messages, in op order (`None` for ops that publish
    /// nothing, such as accepting an invite).
    Done(Vec<Option<MsgId>>),
    /// Op `op` failed; earlier ops stay published.
    Failed { op: u8, reason: String },
}

/// A private or group message the main device opened, for linked devices that couldn't.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct OpenedItem {
    pub msg: MsgId,
    pub author: PublicKey,
    pub seq: u64,
    /// The envelope version, then the inner postcard plaintext.
    pub plain: Vec<u8>,
}

/// One own-device sync item. Encoded on its own inside [`SyncPlain::items`], so a reader
/// skips items it doesn't know and keeps the rest.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum SyncItem {
    /// linked → main.
    Request {
        id: [u8; 16],
        created_ms: i64,
        ops: Vec<Op>,
    },
    /// main → all.
    Result { id: [u8; 16], outcome: Outcome },
    /// main → linked.
    Opened(OpenedItem),
    /// any → all; read marks only move forward.
    ReadUpTo { convo: Convo, sort_ts: i64 },
    /// any → all; the newest `(ts, writer)` wins.
    Setting {
        key: String,
        value: Vec<u8>,
        ts: i64,
    },
    /// main → all.
    Names(Vec<DeviceName>),
    /// main → linked: friends' epoch keys (`author` = the friend).
    FriendKeys {
        author: PublicKey,
        keys: Vec<EpochKey>,
    },
    /// main → one device: sign out and erase.
    Wipe { device: PublicKey },
    /// main → linked.
    Pubs(Vec<PubEntry>),
    /// main → all; a linked device may send a stricter one for itself.
    Session {
        device: PublicKey,
        policy: SessionPolicy,
        set_ms: i64,
    },
    /// linked → main: this device signed out (or its timer ran out).
    SignedOut { device: PublicKey, at_ms: i64 },
    /// main → all: the main role moves to `to` after `account_seq`.
    Handover { to: PublicKey, account_seq: u64 },
}

impl SyncItem {
    /// Which device may write it: `true` if only the main device (`S`) is believed.
    pub fn main_only(&self) -> bool {
        matches!(
            self,
            SyncItem::Result { .. }
                | SyncItem::Opened(_)
                | SyncItem::Names(_)
                | SyncItem::FriendKeys { .. }
                | SyncItem::Wipe { .. }
                | SyncItem::Pubs(_)
                | SyncItem::Handover { .. }
        )
    }

    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        match self {
            SyncItem::Request { ops, .. } => {
                if ops.is_empty() || ops.len() > MAX_REQUEST_OPS {
                    return bad("bad request size");
                }
                for op in ops {
                    if let Op::Publish(bytes) = op
                        && Content::from_bytes(bytes).is_none()
                    {
                        return bad("bad content in request");
                    }
                    if let Op::SendGroup {
                        body: GroupOp::Event { to, .. },
                        ..
                    } = op
                        && to.len() > MAX_GROUP_MEMBERS
                    {
                        return bad("too many group recipients");
                    }
                }
                Ok(())
            }
            SyncItem::Result {
                outcome: Outcome::Failed { reason, .. },
                ..
            } => {
                if reason.chars().count() > MAX_REASON_CHARS || bad_chars(reason) {
                    return bad("bad failure reason");
                }
                Ok(())
            }
            SyncItem::Setting { key, .. } => {
                if key.is_empty() || key.len() > MAX_SETTING_KEY || bad_chars(key) {
                    return bad("bad setting key");
                }
                Ok(())
            }
            SyncItem::Names(names) => {
                if names.len() > MAX_LINKED_DEVICES + 1 {
                    return bad("too many names");
                }
                for n in names {
                    if n.name.chars().count() > MAX_DEVICE_NAME_CHARS
                        || bad_chars(&n.name)
                        || n.name.contains('\n')
                    {
                        return bad("bad device name");
                    }
                }
                Ok(())
            }
            SyncItem::Session { policy, .. } => policy.validate(),
            _ => Ok(()),
        }
    }

    fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))
    }

    /// Decodes one item, only canonical and within limits.
    fn decode(bytes: &[u8]) -> Option<SyncItem> {
        let (v, rest): (SyncItem, &[u8]) = postcard::take_from_bytes(bytes).ok()?;
        if !rest.is_empty() || postcard::to_allocvec(&v).ok().as_deref() != Some(bytes) {
            return None;
        }
        v.validate().ok()?;
        Some(v)
    }
}

/// The sealed body of a `DeviceSync` record.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SyncPlain {
    pub account: PublicKey,
    /// The device feed it was written in (must equal the containing message's author).
    pub writer: PublicKey,
    /// Each a postcard [`SyncItem`].
    pub items: Vec<Vec<u8>>,
}

impl SyncPlain {
    pub fn new(
        account: PublicKey,
        writer: PublicKey,
        items: &[SyncItem],
    ) -> Result<SyncPlain, ProtoError> {
        if items.is_empty() || items.len() > MAX_SYNC_ITEMS {
            return Err(ProtoError::Invalid("bad sync record size".into()));
        }
        let mut out = Vec::with_capacity(items.len());
        for i in items {
            i.validate()?;
            out.push(i.encode()?);
        }
        Ok(SyncPlain {
            account,
            writer,
            items: out,
        })
    }

    /// The items this version understands, in order; unknown or invalid ones are skipped.
    pub fn items(&self) -> Vec<SyncItem> {
        self.items
            .iter()
            .filter_map(|b| SyncItem::decode(b))
            .collect()
    }
}

/// Seals `plain` for `recipients` (the account and its current devices; see
/// [`DeviceList::sync_recipients`]). `writer` is the device feed's key.
pub fn seal_sync(
    writer: &Identity,
    recipients: &[PublicKey],
    plain: &SyncPlain,
) -> Result<Vec<u8>, ProtoError> {
    if plain.writer != writer.public() {
        return Err(ProtoError::Invalid(
            "sync record from another writer".into(),
        ));
    }
    let bytes = Zeroizing::new(
        postcard::to_allocvec(plain).map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    let out = crate::group::seal_raw(recipients, SYNC_VERSION, &bytes, SYNC_WRAP_INFO)?;
    validate_sync(&out)?;
    Ok(out)
}

/// Opens a sync envelope found in `author`'s feed with `key` (the account key on the main
/// device, the device key on a linked one). `None` unless it opens, is canonical and was
/// written by `author`. Who may write what is the reader's check ([`DeviceList`],
/// [`SyncItem::main_only`]). Never panics.
pub fn open_sync(key: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<SyncPlain> {
    let (_, plain) = crate::group::open_raw(key, envelope, &[SYNC_VERSION], SYNC_WRAP_INFO)?;
    let (p, rest): (SyncPlain, &[u8]) = postcard::take_from_bytes(&plain).ok()?;
    if !rest.is_empty() || postcard::to_allocvec(&p).ok().as_deref() != Some(&plain[..]) {
        return None;
    }
    if p.writer != *author || p.items.is_empty() || p.items.len() > MAX_SYNC_ITEMS {
        return None;
    }
    Some(p)
}

// ---------------------------------------------------------------------------------------
// Placeholders.

/// The id a linked device uses for op `index` of request `request` until the main device has
/// published it.
pub fn placeholder(request: &[u8; 16], index: u8) -> MsgId {
    let mut h = blake3::Hasher::new();
    h.update(b"hop/pending/1");
    h.update(request);
    h.update(&[index]);
    crate::keys::Hash(*h.finalize().as_bytes())
}

/// Calls `f` on every message id in `c` (and nothing else). Exhaustive on purpose: a new
/// variant must decide whether it holds ids.
pub fn content_ids(c: &mut Content, f: &mut dyn FnMut(&mut MsgId)) {
    match c {
        Content::Post {
            reply_to,
            root,
            quote,
            ..
        } => {
            for id in [reply_to, root, quote].into_iter().flatten() {
                f(id);
            }
        }
        Content::Like { target }
        | Content::Unlike { target }
        | Content::Repost { target }
        | Content::Delete { target } => f(target),
        Content::Poll { post, .. }
        | Content::Archive { post, .. }
        | Content::Photo { post, .. }
        | Content::PhotoAlbum { post, .. } => f(post),
        Content::PollVote { poll, .. } => f(poll),
        Content::Follow { .. }
        | Content::Unfollow { .. }
        | Content::Block { .. }
        | Content::Unblock { .. }
        | Content::Profile { .. }
        | Content::Dm { .. }
        | Content::Invite { .. }
        | Content::GroupMsg { .. }
        | Content::PubDirectory { .. }
        | Content::ProfileAlbum { .. }
        | Content::ProfileGrid { .. }
        | Content::Joined { .. }
        | Content::ProfileLinks { .. }
        | Content::FriendKeys { .. }
        | Content::Birthday { .. }
        | Content::ProfilePrivacy { .. }
        | Content::PrivatePhoto { .. }
        | Content::PublicGroup { .. }
        | Content::JamRelay { .. }
        | Content::JamLive { .. }
        | Content::SongOfDay { .. }
        | Content::Devices { .. }
        | Content::DeviceSync { .. }
        | Content::Handover { .. }
        | Content::HandoverCancelled { .. } => {}
    }
}

/// Calls `f` on every message id in a chat body. Exhaustive on purpose.
pub fn chat_ids(b: &mut ChatBody, f: &mut dyn FnMut(&mut MsgId)) {
    match b {
        ChatBody::Message(m) => {
            if let Some(id) = &mut m.reply_to {
                f(id);
            }
        }
        ChatBody::Reaction { target, .. }
        | ChatBody::Edit { target, .. }
        | ChatBody::Unsend { target }
        | ChatBody::Forwarded { target } => f(target),
        ChatBody::App(r) => f(&mut r.target),
        ChatBody::Nudge | ChatBody::JamInvite(_) | ChatBody::JamEnded { .. } => {}
    }
}

/// Replaces placeholder ids in an op with real ones (`known` maps placeholder → id); ids it
/// doesn't know stay as they are (see [`op_ids`] to find what is still pending).
pub fn resolve_op(op: &mut Op, known: &dyn Fn(&MsgId) -> Option<MsgId>) -> Result<(), ProtoError> {
    let mut f = |id: &mut MsgId| {
        if let Some(real) = known(id) {
            *id = real;
        }
    };
    match op {
        Op::Publish(bytes) => {
            let mut c = Content::from_bytes(bytes)
                .ok_or_else(|| ProtoError::Invalid("bad content".into()))?;
            content_ids(&mut c, &mut f);
            *bytes = c.to_bytes()?;
        }
        Op::SendDm { body, .. }
        | Op::SendGroup {
            body: GroupOp::Chat(body),
            ..
        } => chat_ids(body, &mut f),
        Op::SendGroup {
            body: GroupOp::Event { .. },
            ..
        }
        | Op::SealedPost(_)
        | Op::AcceptInvite(_)
        | Op::Birthday(_) => {}
    }
    Ok(())
}

/// Every message id an op refers to.
pub fn op_ids(op: &Op) -> Vec<MsgId> {
    let out = std::cell::RefCell::new(Vec::new());
    let mut op = op.clone();
    let _ = resolve_op(&mut op, &|id| {
        out.borrow_mut().push(*id);
        None
    });
    out.into_inner()
}

// ---------------------------------------------------------------------------------------
// Device slots in group messages.

/// The parties a group message is sealed to, in the deterministic order of
/// `docs/MULTI_DEVICE.md` 4.4: every member account (required), the sender's own linked
/// devices, then other members' linked devices ordered by (account, device), while the total
/// stays within [`MAX_GROUP_MEMBERS`]. `devices_of` gives an account's current linked devices
/// (empty for accounts without a `Devices` record).
pub fn group_parties(
    sender: &PublicKey,
    members: &[PublicKey],
    devices_of: &dyn Fn(&PublicKey) -> Vec<PublicKey>,
) -> Vec<PublicKey> {
    let mut out: Vec<PublicKey> = Vec::new();
    let push = |out: &mut Vec<PublicKey>, k: PublicKey| {
        if !out.contains(&k) && out.len() < MAX_GROUP_MEMBERS {
            out.push(k);
        }
    };
    push(&mut out, *sender);
    for m in members {
        push(&mut out, *m);
    }
    let mut own = devices_of(sender);
    own.sort();
    for d in own {
        push(&mut out, d);
    }
    let mut others: Vec<PublicKey> = members.iter().filter(|m| *m != sender).copied().collect();
    others.sort();
    others.dedup();
    for m in others {
        let mut ds = devices_of(&m);
        ds.sort();
        for d in ds {
            push(&mut out, d);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::Message;
    use proptest::prelude::*;

    fn list(sync: &Identity, devs: &[&Identity]) -> DeviceList {
        DeviceList {
            version: DEVICES_VERSION,
            sync_key: sync.public(),
            devices: devs
                .iter()
                .enumerate()
                .map(|(i, d)| DeviceEntry {
                    key: d.public(),
                    added_ms: 1000 + i as i64,
                    kind: kind::DESKTOP,
                })
                .collect(),
            revoked: vec![],
            caps: CAP_DEVICE_SLOTS,
        }
    }

    fn roundtrip(c: Content) {
        let a = Identity::generate();
        let m = Message::create(&a, 1, None, 5, c.clone()).unwrap();
        let back = Message::decode(&m.raw).unwrap();
        assert_eq!(back.content, c);
        assert_eq!(back.id, m.id);
    }

    #[test]
    fn records_round_trip() {
        let s = Identity::generate();
        let d = Identity::generate();
        roundtrip(Content::Devices {
            list: list(&s, &[&d]),
        });
        let env = seal_sync(
            &d,
            &[s.public(), d.public()],
            &SyncPlain::new(
                s.public(),
                d.public(),
                &[SyncItem::ReadUpTo {
                    convo: Convo::Notifications,
                    sort_ts: 9,
                }],
            )
            .unwrap(),
        )
        .unwrap();
        roundtrip(Content::DeviceSync { envelope: env });
        roundtrip(Content::Handover {
            to: d.public(),
            at_ms: 77,
        });
        roundtrip(Content::HandoverCancelled { to: d.public() });
    }

    #[test]
    fn device_list_limits() {
        let s = Identity::generate();
        let ds: Vec<Identity> = (0..5).map(|_| Identity::generate()).collect();
        let refs: Vec<&Identity> = ds.iter().collect();
        assert!(list(&s, &refs[..4]).validate().is_ok());
        assert!(list(&s, &refs).validate().is_err());
        let mut l = list(&s, &refs[..2]);
        l.devices.push(l.devices[0].clone());
        assert!(l.validate().is_err(), "a device twice");
        let mut l = list(&s, &refs[..1]);
        l.devices[0].key = s.public();
        assert!(l.validate().is_err(), "sync key as a device");
        let mut l = list(&s, &refs[..1]);
        l.revoked.push(Revoked {
            key: ds[0].public(),
            last_seq: 3,
            at_ms: 1,
        });
        assert!(l.validate().is_err(), "listed and revoked");
        let mut l = list(&s, &refs[..1]);
        l.version = 2;
        assert!(l.validate().is_err());
        // An invalid list never decodes as `Devices`: it stays an opaque `Dm`.
        let bad = crate::profile_ext::envelope(
            EXT_DEVICES,
            &DevicesBody {
                list: list(&s, &refs),
            },
        )
        .unwrap();
        assert!(matches!(
            Content::from_wire(crate::message::WireContent::Dm {
                envelope: bad.clone()
            }),
            Content::Dm { .. }
        ));
    }

    #[test]
    fn counts_up_to_and_recipients() {
        let a = Identity::generate();
        let s = Identity::generate();
        let d = Identity::generate();
        let gone = Identity::generate();
        let mut l = list(&s, &[&d]);
        l.revoked.push(Revoked {
            key: gone.public(),
            last_seq: 7,
            at_ms: 1,
        });
        assert_eq!(l.counts_up_to(&s.public()), Some(u64::MAX));
        assert_eq!(l.counts_up_to(&d.public()), Some(u64::MAX));
        assert_eq!(l.counts_up_to(&gone.public()), Some(7));
        assert_eq!(l.counts_up_to(&a.public()), None);
        assert_eq!(l.sync_recipients(&a.public()), vec![a.public(), d.public()]);
    }

    #[test]
    fn sync_opens_for_recipients_only() {
        let a = Identity::generate();
        let d = Identity::generate();
        let e = Identity::generate();
        let s = Identity::generate();
        let items = [
            SyncItem::Wipe { device: d.public() },
            SyncItem::Setting {
                key: "typing".into(),
                value: vec![1],
                ts: 3,
            },
        ];
        let p = SyncPlain::new(a.public(), s.public(), &items).unwrap();
        let env = seal_sync(&s, &[a.public(), d.public()], &p).unwrap();
        assert_eq!(open_sync(&a, &s.public(), &env).unwrap().items(), items);
        assert_eq!(open_sync(&d, &s.public(), &env).unwrap(), p);
        assert!(
            open_sync(&e, &s.public(), &env).is_none(),
            "not a recipient"
        );
        assert!(open_sync(&d, &d.public(), &env).is_none(), "another writer");
        // Never opens as a group message, and a group message never opens as sync.
        assert!(crate::group::open_any(&d, &s.public(), &env).is_none());
        let gid = crate::group::group_id(&a.public(), &[1; 16]);
        let g = crate::group::seal(
            &a,
            &[a.public(), d.public()],
            &crate::group::GroupPlain {
                from: a.public(),
                group_id: gid,
                epoch: 0,
                body: GroupBody::Text("hi".into()),
            },
        )
        .unwrap();
        assert!(open_sync(&d, &a.public(), &g).is_none());
        // Sealing for another writer is refused.
        assert!(seal_sync(&d, &[a.public()], &p).is_err());
    }

    #[test]
    fn unknown_items_are_skipped() {
        let a = Identity::generate();
        let s = Identity::generate();
        let mut p = SyncPlain::new(
            a.public(),
            s.public(),
            &[SyncItem::Wipe { device: s.public() }],
        )
        .unwrap();
        p.items.insert(0, vec![31, 1, 2, 3]); // a future variant
        p.items.push(vec![]); // garbage
        let env = seal_sync(&s, &[a.public()], &p).unwrap();
        let got = open_sync(&a, &s.public(), &env).unwrap();
        assert_eq!(got.items(), vec![SyncItem::Wipe { device: s.public() }]);
    }

    #[test]
    fn main_only_items() {
        let k = Identity::generate().public();
        assert!(SyncItem::Wipe { device: k }.main_only());
        assert!(
            SyncItem::Opened(OpenedItem {
                msg: crate::keys::Hash([0; 32]),
                author: k,
                seq: 1,
                plain: vec![]
            })
            .main_only()
        );
        assert!(
            !SyncItem::ReadUpTo {
                convo: Convo::Dm(k),
                sort_ts: 1
            }
            .main_only()
        );
        assert!(
            !SyncItem::SignedOut {
                device: k,
                at_ms: 1
            }
            .main_only()
        );
    }

    #[test]
    fn placeholders_resolve_in_content_and_chat() {
        let req = [7u8; 16];
        let p0 = placeholder(&req, 0);
        let p1 = placeholder(&req, 1);
        assert_ne!(p0, p1);
        assert_ne!(p0, placeholder(&[8; 16], 0));
        let real = crate::keys::Hash([9; 32]);
        let known = |id: &MsgId| (*id == p0).then_some(real);

        let mut op = Op::Publish(
            Content::Poll {
                post: p0,
                question: "Tea?".into(),
                options: vec!["yes".into(), "no".into()],
                closes_at: 1_900_000_000_000,
            }
            .to_bytes()
            .unwrap(),
        );
        assert_eq!(op_ids(&op), vec![p0]);
        resolve_op(&mut op, &known).unwrap();
        assert_eq!(op_ids(&op), vec![real]);

        let mut op = Op::SendDm {
            to: Identity::generate().public(),
            body: ChatBody::Edit {
                target: p0,
                text: "fixed".into(),
            },
        };
        resolve_op(&mut op, &known).unwrap();
        assert_eq!(op_ids(&op), vec![real]);

        // Unknown placeholders stay as they are.
        let mut op = Op::Publish(Content::Like { target: p1 }.to_bytes().unwrap());
        resolve_op(&mut op, &known).unwrap();
        assert_eq!(op_ids(&op), vec![p1]);
    }

    #[test]
    fn requests_with_bad_content_are_invalid() {
        let item = SyncItem::Request {
            id: [1; 16],
            created_ms: 1,
            ops: vec![Op::Publish(vec![0xff, 0xff])],
        };
        assert!(item.validate().is_err());
        let item = SyncItem::Request {
            id: [1; 16],
            created_ms: 1,
            ops: vec![],
        };
        assert!(item.validate().is_err());
    }

    #[test]
    fn session_policy_rules() {
        let day = 24 * 3600 * 1000i64;
        let p = SessionPolicy::days(7);
        assert!(p.validate().is_ok());
        assert!(!p.expired(0, 0, 0, 0));
        assert!(p.expired(7 * day, 0, 6 * day, 0), "age");
        assert!(p.expired(7 * day + 10, 6 * day, 0, 0), "idle");
        assert!(
            !p.expired(7 * day + 10, 6 * day, 0, day),
            "idle within grace"
        );
        assert!(!SessionPolicy::FOREVER.expired(i64::MAX / 2, 0, 0, 0));
        assert!(
            SessionPolicy {
                idle_ms: 1000,
                ..SessionPolicy::FOREVER
            }
            .validate()
            .is_err()
        );
        assert!(SessionPolicy::days(1).stricter_or_equal(&SessionPolicy::days(7)));
        assert!(!SessionPolicy::days(7).stricter_or_equal(&SessionPolicy::days(1)));
        assert!(SessionPolicy::days(30).stricter_or_equal(&SessionPolicy::FOREVER));
        assert!(!SessionPolicy::FOREVER.stricter_or_equal(&SessionPolicy::days(30)));
        let close = SessionPolicy {
            on_close: true,
            ..SessionPolicy::FOREVER
        };
        assert!(close.stricter_or_equal(&SessionPolicy::FOREVER));
        assert!(!SessionPolicy::FOREVER.stricter_or_equal(&close));
    }

    #[test]
    fn group_parties_budget() {
        let ids: Vec<Identity> = (0..40).map(|_| Identity::generate()).collect();
        let sender = ids[0].public();
        let members: Vec<PublicKey> = ids[..4].iter().map(|i| i.public()).collect();
        let dev: Vec<PublicKey> = ids[30..40].iter().map(|i| i.public()).collect();
        let devices_of = |a: &PublicKey| -> Vec<PublicKey> {
            if *a == sender {
                dev[..2].to_vec()
            } else if *a == members[1] {
                dev[2..4].to_vec()
            } else {
                vec![]
            }
        };
        let p = group_parties(&sender, &members, &devices_of);
        assert_eq!(p.len(), 4 + 2 + 2);
        assert_eq!(&p[..4], &members[..]);
        assert!(p[4..6].iter().all(|d| dev[..2].contains(d)));

        // A full group: members first, devices only while they fit.
        let members: Vec<PublicKey> = ids[..31].iter().map(|i| i.public()).collect();
        let p = group_parties(&sender, &members, &devices_of);
        assert_eq!(p.len(), MAX_GROUP_MEMBERS);
        assert_eq!(&p[..31], &members[..]);
        // Deterministic.
        assert_eq!(p, group_parties(&sender, &members, &devices_of));
    }

    proptest! {
        #[test]
        fn open_sync_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..2000)) {
            let k = Identity::from_seed(&[3; 32]);
            let _ = open_sync(&k, &k.public(), &bytes);
        }

        #[test]
        fn ext_bodies_never_panic(index in 60u32..70, bytes in proptest::collection::vec(any::<u8>(), 0..400)) {
            let mut env = vec![crate::message::EXT_TAG];
            env.extend(postcard::to_allocvec(&index).unwrap());
            env.extend(bytes);
            let _ = Content::from_wire(crate::message::WireContent::Dm { envelope: env });
        }
    }
}
