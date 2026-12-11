//! Group-chat envelopes.
//!
//! ```text
//! envelope = version(1) ‖ eph_pub(32) ‖ n(1) ‖ slot[48]·n ‖ nonce(12) ‖ body
//! slot     = ChaCha20-Poly1305(wrap_key(party), nonce = 0, content_key)     // 32 + 16 tag
//! wrap_key = HKDF-SHA256(salt = eph_pub ‖ x25519(party), ikm = DH(eph, party),
//!                        info = "hop/group/1/wrap")
//! body     = ChaCha20-Poly1305(content_key, nonce, postcard(GroupPlain),
//!                              aad = version ‖ eph_pub ‖ n ‖ slots)
//! ```
//!
//! One fresh content key per message, wrapped for every current member
//! (the sender included). Slots are shuffled and padded with random bytes to
//! the next of 2, 4, 8, 16, 32, so neither the members nor the exact group
//! size are visible; readers trial-decrypt. Removed members are simply not
//! wrapped for, so they cannot read anything sent after their removal.
//!
//! Version 1 carries a [`GroupPlain`] (text and membership). Version 2 (0.4)
//! carries a [`GroupChatPlain`] (replies, reactions, edits, unsends, media,
//! shared posts) with the same crypto. 0.3 apps fail the version check and
//! skip version-2 messages without error.
//!
//! 0.6 appends roles, group info and settings to [`GroupBody`] (variants 6
//! and up). 0.5 and older fail to decode such a plaintext (unknown enum
//! variant), so `open` returns `None` for it: the message stays valid feed
//! content, is stored and relayed, and is simply not shown; the group, its
//! membership and the connection are untouched.

use chacha20poly1305::ChaCha20Poly1305;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use hkdf::Hkdf;
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use zeroize::Zeroizing;

use crate::ProtoError;
use crate::chat::{ChatBody, ChatMedia, MEDIA_IMAGE};
use crate::group_link::{GroupLink, LinkId};
use crate::keys::{Identity, PublicKey, random_bytes, x25519_public};
use crate::message::bad_chars;

const VERSION: u8 = 1;
/// Envelope version of 0.4 chat bodies ([`GroupChatPlain`]).
pub const VERSION_CHAT: u8 = 2;
const SLOT: usize = 48;
/// Members per group, creator included.
pub const MAX_GROUP_MEMBERS: usize = 32;
pub const MAX_GROUP_NAME_CHARS: usize = 64;
pub const MAX_GROUP_TEXT_CHARS: usize = 2000;
/// 0.6: group description.
pub const MAX_GROUP_DESCRIPTION_CHARS: usize = 300;

pub type GroupId = [u8; 16];

/// What a group message says.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum GroupBody {
    Text(String),
    /// Founds the group. The group id is derived from the admin and `salt`
    /// (see [`group_id`]), so nobody else can found a group with that id.
    Create {
        name: String,
        salt: [u8; 16],
        members: Vec<PublicKey>,
    },
    AddMembers(Vec<PublicKey>),
    RemoveMembers(Vec<PublicKey>),
    Rename(String),
    Leave,
    // 0.6 (variants 6..): older apps cannot decode these and skip them.
    /// Owner only: makes members admins.
    Promote(Vec<PublicKey>),
    /// The owner demotes admins; an admin may demote only themselves.
    Demote(Vec<PublicKey>),
    /// Owner only: hands ownership to another member. The old owner stays
    /// an admin.
    TransferOwnership(PublicKey),
    /// Admins (or everyone, see [`GroupSettings`]): sets the description
    /// (empty clears it).
    SetDescription(String),
    /// Admins (or everyone): sets or clears the group photo, an encrypted
    /// chat-media blob whose key only travels inside this sealed message.
    SetPhoto(Option<ChatMedia>),
    /// Admins only: who may add members and edit the group, and whether only
    /// admins may send messages (announcement mode).
    SetSettings(GroupSettings),
    /// Sent just before `AddMembers`, sealed for the new members only: the
    /// group as the adder sees it. Someone added later cannot open the
    /// founding `Create` (it was sealed before they were in), so this is
    /// where their copy of the group starts.
    Welcome(Box<GroupSnapshot>),
    // Variants 13 to 49 are kept for other work so numbers don't clash
    // between branches; nothing sends them, and they never decode (see
    // [`Unused`]), so a message carrying one is skipped like any unknown.
    #[doc(hidden)]
    Reserved13(Unused),
    #[doc(hidden)]
    Reserved14(Unused),
    #[doc(hidden)]
    Reserved15(Unused),
    #[doc(hidden)]
    Reserved16(Unused),
    #[doc(hidden)]
    Reserved17(Unused),
    #[doc(hidden)]
    Reserved18(Unused),
    #[doc(hidden)]
    Reserved19(Unused),
    #[doc(hidden)]
    Reserved20(Unused),
    #[doc(hidden)]
    Reserved21(Unused),
    #[doc(hidden)]
    Reserved22(Unused),
    #[doc(hidden)]
    Reserved23(Unused),
    #[doc(hidden)]
    Reserved24(Unused),
    #[doc(hidden)]
    Reserved25(Unused),
    #[doc(hidden)]
    Reserved26(Unused),
    #[doc(hidden)]
    Reserved27(Unused),
    #[doc(hidden)]
    Reserved28(Unused),
    #[doc(hidden)]
    Reserved29(Unused),
    #[doc(hidden)]
    Reserved30(Unused),
    #[doc(hidden)]
    Reserved31(Unused),
    #[doc(hidden)]
    Reserved32(Unused),
    #[doc(hidden)]
    Reserved33(Unused),
    #[doc(hidden)]
    Reserved34(Unused),
    #[doc(hidden)]
    Reserved35(Unused),
    #[doc(hidden)]
    Reserved36(Unused),
    #[doc(hidden)]
    Reserved37(Unused),
    #[doc(hidden)]
    Reserved38(Unused),
    #[doc(hidden)]
    Reserved39(Unused),
    #[doc(hidden)]
    Reserved40(Unused),
    #[doc(hidden)]
    Reserved41(Unused),
    #[doc(hidden)]
    Reserved42(Unused),
    #[doc(hidden)]
    Reserved43(Unused),
    #[doc(hidden)]
    Reserved44(Unused),
    #[doc(hidden)]
    Reserved45(Unused),
    #[doc(hidden)]
    Reserved46(Unused),
    #[doc(hidden)]
    Reserved47(Unused),
    #[doc(hidden)]
    Reserved48(Unused),
    #[doc(hidden)]
    Reserved49(Unused),
    // profile (#68), variants 50..: 0.7 and older cannot decode these and
    // skip them. None of them changes membership, so every version agrees on
    // who is in.
    /// Admins: the group's invite link, a token signed by the sender (see
    /// [`crate::group_link`]). Replaces any earlier link of the group.
    InviteLink(Vec<u8>),
    /// Admins: turns the link with this id off.
    RevokeInviteLink(LinkId),
    /// From someone who is not (yet) a member, sealed for the admins the
    /// link names: "let me in". Carries the signed link it was made from.
    /// An admin answers with the ordinary `Welcome` + `AddMembers`.
    JoinRequest(Vec<u8>),
    /// profile (#97), admins: whether the group is public (listed for the
    /// admins' friends and friends of friends, see `Content::PublicGroup`) or
    /// private (the default; never listed anywhere).
    SetPublic(bool),
}

/// A placeholder that never decodes: postcard reads an enum as its index,
/// so [`GroupBody`] keeps unused indexes with this and none of them parse.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Unused {}

impl Serialize for Unused {
    fn serialize<S: serde::Serializer>(&self, _: S) -> Result<S::Ok, S::Error> {
        match *self {}
    }
}

impl<'de> Deserialize<'de> for Unused {
    fn deserialize<D: serde::Deserializer<'de>>(_: D) -> Result<Self, D::Error> {
        Err(serde::de::Error::custom("unused group body"))
    }
}

/// 0.6: the state of a group, handed to people joining it.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct GroupSnapshot {
    pub founder: PublicKey,
    /// The founding salt: with `founder` it must give the group id.
    pub salt: [u8; 16],
    pub name: String,
    /// Members before the new ones are added, in join order.
    pub members: Vec<PublicKey>,
    pub owner: PublicKey,
    pub admins: Vec<PublicKey>,
    pub description: String,
    pub photo: Option<ChatMedia>,
    pub settings: GroupSettings,
    pub epoch: u32,
}

/// 0.6 group settings. The default is a 0.5 group: only admins add and
/// edit, everyone sends.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct GroupSettings {
    /// Every member may add members (otherwise admins only).
    pub members_can_add: bool,
    /// Every member may change the name, photo and description.
    pub members_can_edit: bool,
    /// Announcement mode: only admins may send messages.
    pub admins_only_send: bool,
}

/// The encrypted plaintext. `from` must equal the containing message's author.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct GroupPlain {
    pub from: PublicKey,
    pub group_id: GroupId,
    /// The sender's count of membership changes when sending (informational).
    pub epoch: u32,
    pub body: GroupBody,
}

/// The version-2 plaintext: a 0.4 chat body in a group. Like `Text`, it is
/// only accepted from someone who is a member when it is replayed.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct GroupChatPlain {
    pub from: PublicKey,
    pub group_id: GroupId,
    pub epoch: u32,
    pub body: ChatBody,
}

/// Either version of a group message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum OpenedGroup {
    V1(GroupPlain),
    Chat(GroupChatPlain),
}

/// `blake3("hop/group/1/id" ‖ admin ‖ salt)[..16]`.
pub fn group_id(admin: &PublicKey, salt: &[u8; 16]) -> GroupId {
    let mut h = blake3::Hasher::new();
    h.update(b"hop/group/1/id");
    h.update(admin.as_bytes());
    h.update(salt);
    let mut out = [0u8; 16];
    out.copy_from_slice(&h.finalize().as_bytes()[..16]);
    out
}

fn name_ok(n: &str) -> bool {
    let c = n.chars().count();
    c > 0 && c <= MAX_GROUP_NAME_CHARS && !n.contains('\n') && !bad_chars(n) && !n.trim().is_empty()
}

impl GroupPlain {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        match &self.body {
            GroupBody::Text(t) => {
                if t.trim().is_empty() || t.chars().count() > MAX_GROUP_TEXT_CHARS || bad_chars(t) {
                    return bad("bad group message text");
                }
            }
            GroupBody::Create {
                name,
                salt,
                members,
            } => {
                if !name_ok(name) {
                    return bad("bad group name");
                }
                if members.len() >= MAX_GROUP_MEMBERS {
                    return bad("too many members");
                }
                if group_id(&self.from, salt) != self.group_id {
                    return bad("group id does not match its creator");
                }
            }
            GroupBody::AddMembers(m) | GroupBody::RemoveMembers(m) => {
                if m.is_empty() || m.len() > MAX_GROUP_MEMBERS {
                    return bad("bad member list");
                }
            }
            GroupBody::Rename(n) => {
                if !name_ok(n) {
                    return bad("bad group name");
                }
            }
            GroupBody::Leave => {}
            GroupBody::Promote(m) | GroupBody::Demote(m) => {
                if m.is_empty() || m.len() > MAX_GROUP_MEMBERS {
                    return bad("bad member list");
                }
            }
            GroupBody::TransferOwnership(_) | GroupBody::SetSettings(_) => {}
            GroupBody::SetDescription(d) => {
                if d.chars().count() > MAX_GROUP_DESCRIPTION_CHARS || bad_chars(d) {
                    return bad("bad group description");
                }
            }
            GroupBody::SetPhoto(Some(m)) => {
                if m.kind != MEDIA_IMAGE {
                    return bad("a group photo must be an image");
                }
                m.validate()?;
            }
            GroupBody::SetPhoto(None) => {}
            GroupBody::Welcome(w) => {
                if group_id(&w.founder, &w.salt) != self.group_id {
                    return bad("group id does not match its founder");
                }
                if !name_ok(&w.name) {
                    return bad("bad group name");
                }
                if w.members.is_empty()
                    || w.members.len() > MAX_GROUP_MEMBERS
                    || w.admins.len() > MAX_GROUP_MEMBERS
                    || !w.members.contains(&self.from)
                    || !w.members.contains(&w.owner)
                    || w.admins
                        .iter()
                        .any(|a| !w.members.contains(a) || *a == w.owner)
                {
                    return bad("bad group snapshot");
                }
                if w.description.chars().count() > MAX_GROUP_DESCRIPTION_CHARS
                    || bad_chars(&w.description)
                {
                    return bad("bad group description");
                }
                if let Some(m) = &w.photo {
                    if m.kind != MEDIA_IMAGE {
                        return bad("a group photo must be an image");
                    }
                    m.validate()?;
                }
            }
            GroupBody::InviteLink(token) => {
                let l = GroupLink::verify(token)?;
                if l.group != self.group_id || l.admin != self.from {
                    return bad("a group link is shared by the admin who made it");
                }
            }
            GroupBody::RevokeInviteLink(_) => {}
            GroupBody::JoinRequest(token) => {
                let l = GroupLink::verify(token)?;
                if l.group != self.group_id || l.admins.contains(&self.from) {
                    return bad("bad join request");
                }
            }
            GroupBody::SetPublic(_) => {}
            // The kept indexes never decode (an `Unused` can't exist).
            _ => return bad("unused group body"),
        }
        Ok(())
    }
}

/// The HKDF `info` of group slots. Other envelopes that reuse the layout
/// (profile: friend key grants) pass their own, so a slot of one kind never
/// opens as another.
const GROUP_WRAP_INFO: &[u8] = b"hop/group/1/wrap";

fn wrap_key(
    dh: &[u8; 32],
    eph_pub: &[u8; 32],
    party_x: &[u8; 32],
    info: &[u8],
) -> Zeroizing<[u8; 32]> {
    let mut salt = [0u8; 64];
    salt[..32].copy_from_slice(eph_pub);
    salt[32..].copy_from_slice(party_x);
    let hk = Hkdf::<Sha256>::new(Some(&salt), dh);
    let mut okm = Zeroizing::new([0u8; 32]);
    let _ = hk.expand(info, okm.as_mut());
    okm
}

fn cipher(key: &[u8; 32]) -> Result<ChaCha20Poly1305, ProtoError> {
    ChaCha20Poly1305::new_from_slice(key).map_err(|_| ProtoError::Crypto("key".into()))
}

fn nonce_from(bytes: &[u8]) -> Result<chacha20poly1305::Nonce, ProtoError> {
    chacha20poly1305::Nonce::try_from(bytes).map_err(|_| ProtoError::Crypto("nonce".into()))
}

fn padded_slots(n: usize) -> usize {
    [2usize, 4, 8, 16, 32]
        .into_iter()
        .find(|b| *b >= n)
        .unwrap_or(n)
}

/// Encrypts `plain` for `recipients` (the sender should be one of them).
/// Duplicates are ignored.
pub fn seal(
    sender: &Identity,
    recipients: &[PublicKey],
    plain: &GroupPlain,
) -> Result<Vec<u8>, ProtoError> {
    if plain.from != sender.public() {
        return Err(ProtoError::Invalid(
            "group message must be from the sender".into(),
        ));
    }
    plain.validate()?;
    let body_plain = Zeroizing::new(
        postcard::to_allocvec(plain).map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    seal_raw(recipients, VERSION, &body_plain, GROUP_WRAP_INFO)
}

/// Encrypts a 0.4 chat body for `recipients` (envelope version 2). 0.3 apps
/// reject the version and skip the message.
pub fn seal_chat(
    sender: &Identity,
    recipients: &[PublicKey],
    plain: &GroupChatPlain,
) -> Result<Vec<u8>, ProtoError> {
    if plain.from != sender.public() {
        return Err(ProtoError::Invalid(
            "group message must be from the sender".into(),
        ));
    }
    plain.body.validate()?;
    let body_plain = Zeroizing::new(
        postcard::to_allocvec(plain).map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    let out = seal_raw(recipients, VERSION_CHAT, &body_plain, GROUP_WRAP_INFO)?;
    if out.len() > crate::message::MAX_ENVELOPE_BYTES - 16 {
        return Err(ProtoError::TooLarge);
    }
    Ok(out)
}

/// Seals `body_plain` for `recipients` in the group envelope layout. `info`
/// separates the kinds of envelope that share the layout.
pub(crate) fn seal_raw(
    recipients: &[PublicKey],
    version: u8,
    body_plain: &[u8],
    info: &[u8],
) -> Result<Vec<u8>, ProtoError> {
    let mut parties: Vec<PublicKey> = Vec::new();
    for r in recipients {
        if !parties.contains(r) {
            parties.push(*r);
        }
    }
    if parties.is_empty() || parties.len() > MAX_GROUP_MEMBERS {
        return Err(ProtoError::Invalid("bad recipient count".into()));
    }
    let mut eph_bytes = Zeroizing::new([0u8; 32]);
    random_bytes(eph_bytes.as_mut());
    let eph = x25519_dalek::StaticSecret::from(*eph_bytes);
    let eph_pub = x25519_dalek::PublicKey::from(&eph).to_bytes();
    let mut content_key = Zeroizing::new([0u8; 32]);
    random_bytes(content_key.as_mut());

    let mut slots: Vec<Vec<u8>> = Vec::with_capacity(32);
    for p in &parties {
        let px = x25519_public(p)?;
        let dh = eph.diffie_hellman(&px);
        if !dh.was_contributory() {
            return Err(ProtoError::Crypto("low-order key".into()));
        }
        let k = wrap_key(dh.as_bytes(), &eph_pub, px.as_bytes(), info);
        let ct = cipher(&k)?
            .encrypt(&nonce_from(&[0u8; 12])?, content_key.as_ref())
            .map_err(|_| ProtoError::Crypto("wrap".into()))?;
        slots.push(ct);
    }
    while slots.len() < padded_slots(parties.len()) {
        let mut dummy = vec![0u8; SLOT];
        random_bytes(&mut dummy);
        slots.push(dummy);
    }
    // Fisher-Yates with OS randomness.
    for i in (1..slots.len()).rev() {
        let mut r = [0u8; 4];
        random_bytes(&mut r);
        let j = (u32::from_le_bytes(r) as usize) % (i + 1);
        slots.swap(i, j);
    }

    let mut header = Vec::with_capacity(2 + 32 + slots.len() * SLOT);
    header.push(version);
    header.extend_from_slice(&eph_pub);
    header.push(slots.len() as u8);
    for s in &slots {
        header.extend_from_slice(s);
    }
    let mut nonce = [0u8; 12];
    random_bytes(&mut nonce);
    let body = cipher(&content_key)?
        .encrypt(
            &nonce_from(&nonce)?,
            Payload {
                msg: body_plain,
                aad: &header,
            },
        )
        .map_err(|_| ProtoError::Crypto("seal".into()))?;
    let mut out = header;
    out.extend_from_slice(&nonce);
    out.extend_from_slice(&body);
    Ok(out)
}

/// Trial-decrypts the outer layer: the version byte and plaintext.
pub(crate) fn open_raw(
    me: &Identity,
    envelope: &[u8],
    versions: &[u8],
    info: &[u8],
) -> Option<(u8, Zeroizing<Vec<u8>>)> {
    if envelope.len() < 2 + 32 {
        return None;
    }
    let version = envelope[0];
    if !versions.contains(&version) {
        return None;
    }
    let n = envelope[33] as usize;
    if n == 0 || n > MAX_GROUP_MEMBERS {
        return None;
    }
    let header_len = 34 + n * SLOT;
    if envelope.len() < header_len + 12 + 16 {
        return None;
    }
    let eph_pub: [u8; 32] = envelope[1..33].try_into().ok()?;
    let my_x = me.x25519_secret();
    let my_x_pub = x25519_dalek::PublicKey::from(&my_x);
    let dh = my_x.diffie_hellman(&x25519_dalek::PublicKey::from(eph_pub));
    if !dh.was_contributory() {
        return None;
    }
    let k = wrap_key(dh.as_bytes(), &eph_pub, my_x_pub.as_bytes(), info);
    let wrap = cipher(&k).ok()?;
    let zero = nonce_from(&[0u8; 12]).ok()?;
    let mut content_key = None;
    for i in 0..n {
        let start = 34 + i * SLOT;
        if let Ok(ck) = wrap.decrypt(&zero, &envelope[start..start + SLOT]) {
            content_key = Some(Zeroizing::new(ck));
            break;
        }
    }
    let content_key = content_key?;
    let ck: [u8; 32] = content_key.as_slice().try_into().ok()?;
    let ck = Zeroizing::new(ck);
    let nonce = nonce_from(&envelope[header_len..header_len + 12]).ok()?;
    let plain = cipher(&ck)
        .ok()?
        .decrypt(
            &nonce,
            Payload {
                msg: &envelope[header_len + 12..],
                aad: &envelope[..header_len],
            },
        )
        .ok()?;
    Some((version, Zeroizing::new(plain)))
}

/// Trial-decrypts a version-1 group envelope found in `author`'s feed.
/// `None` if it is not readable by `me`, malformed, over limits, claims
/// another sender, or is a 0.4 chat envelope. Never panics.
pub fn open(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<GroupPlain> {
    match open_any(me, author, envelope)? {
        OpenedGroup::V1(p) => Some(p),
        OpenedGroup::Chat(_) => None,
    }
}

/// Trial-decrypts a version-2 (0.4 chat) group envelope. Never panics.
pub fn open_chat(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<GroupChatPlain> {
    match open_any(me, author, envelope)? {
        OpenedGroup::Chat(p) => Some(p),
        OpenedGroup::V1(_) => None,
    }
}

/// Decodes the whole of `bytes` as a `T`, only in its canonical encoding:
/// postcard also reads over-long varints (`[0x88, 0x00]` is 8), so one
/// value could otherwise arrive as several byte strings.
fn decode_canonical<T: Serialize + for<'de> Deserialize<'de>>(bytes: &[u8]) -> Option<T> {
    let (v, rest): (T, &[u8]) = postcard::take_from_bytes(bytes).ok()?;
    if !rest.is_empty() || postcard::to_allocvec(&v).ok().as_deref() != Some(bytes) {
        return None;
    }
    Some(v)
}

/// Opens either version. Never panics.
pub fn open_any(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<OpenedGroup> {
    let (version, plain) = open_raw(me, envelope, &[VERSION, VERSION_CHAT], GROUP_WRAP_INFO)?;
    open_plain(author, version, &plain)
}

/// The envelope version and inner plaintext, if `me` opens it (multi-device: the main device
/// forwards these to linked devices that have no slot). Never panics.
pub fn open_plaintext(me: &Identity, envelope: &[u8]) -> Option<(u8, Zeroizing<Vec<u8>>)> {
    open_raw(me, envelope, &[VERSION, VERSION_CHAT], GROUP_WRAP_INFO)
}

/// Reads a plaintext under the usual rules (canonical, within limits, `from == author`).
pub fn open_plain(author: &PublicKey, version: u8, plain: &[u8]) -> Option<OpenedGroup> {
    if version == VERSION {
        let p: GroupPlain = decode_canonical(plain)?;
        if p.from != *author || p.validate().is_err() {
            return None;
        }
        return Some(OpenedGroup::V1(p));
    }
    if version != VERSION_CHAT {
        return None;
    }
    let p: GroupChatPlain = decode_canonical(plain)?;
    if p.from != *author || p.body.validate().is_err() {
        return None;
    }
    Some(OpenedGroup::Chat(p))
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    fn text(from: &Identity, gid: GroupId, t: &str) -> GroupPlain {
        GroupPlain {
            from: from.public(),
            group_id: gid,
            epoch: 0,
            body: GroupBody::Text(t.into()),
        }
    }

    #[test]
    fn members_read_outsiders_cannot() {
        let a = Identity::generate();
        let b = Identity::generate();
        let c = Identity::generate();
        let eve = Identity::generate();
        let gid = group_id(&a.public(), &[1; 16]);
        let p = text(&a, gid, "hello group");
        let env = seal(&a, &[a.public(), b.public(), c.public()], &p).unwrap();
        for m in [&a, &b, &c] {
            assert_eq!(open(m, &a.public(), &env).unwrap(), p);
        }
        assert!(open(&eve, &a.public(), &env).is_none());
        // Replayed in another feed: refused.
        assert!(open(&b, &eve.public(), &env).is_none());
    }

    #[test]
    fn membership_not_in_clear_and_padded() {
        let a = Identity::generate();
        let b = Identity::generate();
        let gid = group_id(&a.public(), &[1; 16]);
        let env = seal(&a, &[a.public(), b.public()], &text(&a, gid, "secret")).unwrap();
        assert!(!env.windows(32).any(|w| w == b.public().as_bytes()));
        assert!(!env.windows(6).any(|w| w == b"secret"));
        assert_eq!(env[33], 2);
        let three: Vec<_> = (0..3).map(|_| Identity::generate().public()).collect();
        let mut r = vec![a.public()];
        r.extend(three);
        let env = seal(&a, &r, &text(&a, gid, "x")).unwrap();
        assert_eq!(env[33], 4);
    }

    #[test]
    fn create_must_match_admin() {
        let a = Identity::generate();
        let m = Identity::generate();
        let good = GroupPlain {
            from: a.public(),
            group_id: group_id(&a.public(), &[5; 16]),
            epoch: 0,
            body: GroupBody::Create {
                name: "g".into(),
                salt: [5; 16],
                members: vec![m.public()],
            },
        };
        assert!(good.validate().is_ok());
        // Mallory cannot found a group with A's id.
        let forged = GroupPlain {
            from: m.public(),
            ..good.clone()
        };
        assert!(forged.validate().is_err());
        assert!(seal(&m, &[m.public()], &forged).is_err());
    }

    #[test]
    fn limits() {
        let a = Identity::generate();
        let gid = group_id(&a.public(), &[1; 16]);
        assert!(seal(&a, &[a.public()], &text(&a, gid, " ")).is_err());
        assert!(seal(&a, &[a.public()], &text(&a, gid, &"x".repeat(2001))).is_err());
        let many: Vec<_> = (0..33).map(|_| Identity::generate().public()).collect();
        assert!(seal(&a, &many, &text(&a, gid, "x")).is_err());
        let full: Vec<_> = many[..32].to_vec();
        let env = seal(&a, &full, &text(&a, gid, &"€".repeat(2000))).unwrap();
        assert!(env.len() < crate::message::MAX_ENVELOPE_BYTES - 16);
        let mut rename = text(&a, gid, "x");
        rename.body = GroupBody::Rename("a\nb".into());
        assert!(rename.validate().is_err());
        rename.body = GroupBody::Rename("x".repeat(65));
        assert!(rename.validate().is_err());
    }

    #[test]
    fn tamper_rejected() {
        let a = Identity::generate();
        let b = Identity::generate();
        let gid = group_id(&a.public(), &[1; 16]);
        let env = seal(&a, &[a.public(), b.public()], &text(&a, gid, "hi")).unwrap();
        for i in 0..env.len() {
            let mut t = env.clone();
            t[i] ^= 0x40;
            if let Some(p) = open(&b, &a.public(), &t) {
                // Only flipping bytes of a slot that is not ours can keep it readable.
                assert_eq!(p, text(&a, gid, "hi"), "byte {i}");
                assert!((34..34 + 2 * SLOT).contains(&i), "byte {i}");
            }
        }
    }

    #[test]
    fn chat_envelopes_open_only_as_chat() {
        let a = Identity::generate();
        let b = Identity::generate();
        let eve = Identity::generate();
        let gid = group_id(&a.public(), &[1; 16]);
        let p = GroupChatPlain {
            from: a.public(),
            group_id: gid,
            epoch: 3,
            body: ChatBody::Reaction {
                target: crate::keys::Hash::of(b"m"),
                emoji: "\u{2764}\u{FE0F}".into(),
            },
        };
        let env = seal_chat(&a, &[a.public(), b.public()], &p).unwrap();
        assert_eq!(env[0], VERSION_CHAT);
        assert_eq!(open_chat(&b, &a.public(), &env).unwrap(), p);
        assert!(open(&b, &a.public(), &env).is_none());
        assert!(open_chat(&eve, &a.public(), &env).is_none());
        assert!(open_chat(&b, &eve.public(), &env).is_none());
        let v1 = seal(&a, &[a.public(), b.public()], &text(&a, gid, "hi")).unwrap();
        assert!(open_chat(&b, &a.public(), &v1).is_none());
        let mut relabelled = env.clone();
        relabelled[0] = 1;
        assert!(open_any(&b, &a.public(), &relabelled).is_none());
        let forged = GroupChatPlain {
            from: b.public(),
            ..p
        };
        assert!(seal_chat(&a, &[a.public()], &forged).is_err());
    }

    fn photo() -> ChatMedia {
        ChatMedia {
            kind: MEDIA_IMAGE,
            hash: [3; 32],
            size: 40_000,
            key: [4; 32],
            mime: crate::message::MIME_WEBP,
            width: 512,
            height: 512,
            duration_ms: 0,
            preview: vec![1; 900],
        }
    }

    /// Every 0.6 body, valid.
    fn bodies_06(m: PublicKey) -> Vec<GroupBody> {
        vec![
            GroupBody::Promote(vec![m]),
            GroupBody::Demote(vec![m]),
            GroupBody::TransferOwnership(m),
            GroupBody::SetDescription(
                "Plots 4 and 5. Gate code in the shed.\nBring gloves.".into(),
            ),
            GroupBody::SetDescription(String::new()),
            GroupBody::SetPhoto(Some(photo())),
            GroupBody::SetPhoto(None),
            GroupBody::SetSettings(GroupSettings {
                members_can_add: true,
                members_can_edit: false,
                admins_only_send: true,
            }),
        ]
    }

    fn welcome(from: &Identity, m: PublicKey) -> GroupPlain {
        GroupPlain {
            from: from.public(),
            group_id: group_id(&m, &[8; 16]),
            epoch: 4,
            body: GroupBody::Welcome(Box::new(GroupSnapshot {
                founder: m,
                salt: [8; 16],
                name: "Allotment".into(),
                members: vec![m, from.public()],
                owner: from.public(),
                admins: vec![m],
                description: "Plot 4".into(),
                photo: Some(photo()),
                settings: GroupSettings::default(),
                epoch: 4,
            })),
        }
    }

    #[test]
    fn welcome_round_trip_and_checks() {
        let a = Identity::generate();
        let b = Identity::generate();
        let m = PublicKey([9; 32]);
        let w = welcome(&a, m);
        let env = seal(&a, &[a.public(), b.public()], &w).unwrap();
        assert_eq!(open(&b, &a.public(), &env).unwrap(), w);
        assert_eq!(postcard::to_allocvec(&w.body).unwrap()[0], 12);
        let edit = |f: &dyn Fn(&mut GroupSnapshot)| {
            let mut x = w.clone();
            if let GroupBody::Welcome(s) = &mut x.body {
                f(s);
            }
            x.validate()
        };
        assert!(edit(&|_| {}).is_ok());
        assert!(edit(&|s| s.salt = [1; 16]).is_err()); // not this group
        assert!(edit(&|s| s.members.retain(|p| *p != a.public())).is_err()); // sender outside
        assert!(edit(&|s| s.owner = PublicKey([1; 32])).is_err());
        assert!(edit(&|s| s.admins.push(PublicKey([1; 32]))).is_err());
        assert!(edit(&|s| s.name = String::new()).is_err());
        assert!(edit(&|s| s.members = (0..33).map(|i| PublicKey([i; 32])).collect()).is_err());
    }

    #[test]
    fn management_bodies_round_trip() {
        let a = Identity::generate();
        let b = Identity::generate();
        let gid = group_id(&a.public(), &[1; 16]);
        for body in bodies_06(b.public()) {
            let p = GroupPlain {
                from: a.public(),
                group_id: gid,
                epoch: 2,
                body,
            };
            let env = seal(&a, &[a.public(), b.public()], &p).unwrap();
            assert_eq!(open(&b, &a.public(), &env).unwrap(), p);
        }
    }

    #[test]
    fn management_limits() {
        let a = Identity::generate();
        let gid = group_id(&a.public(), &[1; 16]);
        let mut p = text(&a, gid, "x");
        for bad in [
            GroupBody::Promote(vec![]),
            GroupBody::Demote((0..33).map(|i| PublicKey([i; 32])).collect()),
            GroupBody::SetDescription("x".repeat(MAX_GROUP_DESCRIPTION_CHARS + 1)),
            GroupBody::SetDescription("bell\u{7}".into()),
            GroupBody::SetPhoto(Some(ChatMedia {
                kind: crate::chat::MEDIA_VOICE,
                duration_ms: 1000,
                preview: vec![],
                ..photo()
            })),
            GroupBody::SetPhoto(Some(ChatMedia {
                preview: vec![0; 5000],
                ..photo()
            })),
            GroupBody::SetPhoto(Some(ChatMedia {
                width: 0,
                ..photo()
            })),
        ] {
            p.body = bad.clone();
            assert!(p.validate().is_err(), "{bad:?}");
            assert!(seal(&a, &[a.public()], &p).is_err());
        }
        p.body = GroupBody::SetDescription("x".repeat(MAX_GROUP_DESCRIPTION_CHARS));
        assert!(p.validate().is_ok());
    }

    /// Variant tags are the wire format: 0.5 bodies keep theirs, 0.6 bodies
    /// come after them.
    #[test]
    fn body_tags_are_stable() {
        let m = PublicKey([9; 32]);
        let tag = |b: &GroupBody| postcard::to_allocvec(b).unwrap()[0];
        assert_eq!(tag(&GroupBody::Text("x".into())), 0);
        assert_eq!(tag(&GroupBody::Leave), 5);
        let tags: Vec<u8> = bodies_06(m).iter().map(tag).collect();
        assert_eq!(tags, vec![6, 7, 8, 9, 9, 10, 10, 11]);
    }

    #[test]
    fn over_long_encodings_are_refused() {
        // `[0x88, 0x00]` is an over-long 8 (TransferOwnership); postcard
        // reads it.
        let mut long = vec![0x88, 0x00];
        long.extend([0; 32]);
        assert!(postcard::from_bytes::<GroupBody>(&long).is_ok());
        assert_eq!(decode_canonical::<GroupBody>(&long), None);
        assert!(
            decode_canonical::<GroupBody>(&long[1..]).is_none(),
            "a plain 0x00 is Text, which needs its string"
        );
        let mut short = vec![0x08];
        short.extend([0; 32]);
        assert_eq!(
            decode_canonical::<GroupBody>(&short),
            Some(GroupBody::TransferOwnership(PublicKey([0; 32])))
        );
        // A sealed message carrying one is not opened.
        let a = Identity::generate();
        let gid = group_id(&a.public(), &[1; 16]);
        let mut plain = postcard::to_allocvec(&text(&a, gid, "x")).unwrap();
        let body_at = plain.len()
            - postcard::to_allocvec(&GroupBody::Text("x".into()))
                .unwrap()
                .len();
        plain.splice(body_at..body_at + 1, [0x80, 0x00]); // Text, over-long
        assert!(postcard::from_bytes::<GroupPlain>(&plain).is_ok());
        assert_eq!(decode_canonical::<GroupPlain>(&plain), None);
    }

    proptest! {
        #[test]
        fn open_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..2000)) {
            let me = Identity::generate();
            let _ = open_any(&me, &me.public(), &bytes);
        }

        #[test]
        fn open_mutations_never_panic(flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..6)) {
            let a = Identity::generate();
            let gid = group_id(&a.public(), &[1; 16]);
            let mut env = seal(&a, &[a.public()], &text(&a, gid, "x")).unwrap();
            for (p, v) in flips {
                let i = p % env.len();
                env[i] = v;
            }
            let _ = open(&a, &a.public(), &env);
        }

        /// Arbitrary plaintext bytes never panic the body decoder, and what
        /// it accepts re-encodes to the same bytes.
        #[test]
        fn body_decoder_is_canonical(bytes in proptest::collection::vec(any::<u8>(), 0..300)) {
            if let Some(b) = decode_canonical::<GroupBody>(&bytes) {
                prop_assert_eq!(postcard::to_allocvec(&b).unwrap(), bytes);
            }
        }

        #[test]
        fn settings_round_trip(add in any::<bool>(), edit in any::<bool>(), announce in any::<bool>()) {
            let b = GroupBody::SetSettings(GroupSettings {
                members_can_add: add,
                members_can_edit: edit,
                admins_only_send: announce,
            });
            let bytes = postcard::to_allocvec(&b).unwrap();
            prop_assert_eq!(postcard::from_bytes::<GroupBody>(&bytes).unwrap(), b);
        }
    }
}
