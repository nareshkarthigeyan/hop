//! Private message envelopes.
//!
//! ```text
//! envelope = version(1) ‖ eph_pub(32) ‖ slot_a(48) ‖ slot_b(48) ‖ nonce(12) ‖ body
//! slot     = ChaCha20-Poly1305(wrap_key, nonce = 0, content_key)          // 32 + 16 tag
//! wrap_key = HKDF-SHA256(salt = eph_pub ‖ x25519(party), ikm = DH(eph, party),
//!                        info = "hop/dm/1/wrap")
//! body     = ChaCha20-Poly1305(content_key, nonce, postcard({from, to, text}),
//!                              aad = version ‖ eph_pub ‖ slot_a ‖ slot_b)
//! ```
//! One slot is wrapped for the recipient and one for the sender (so the
//! sender can read their own sent messages on any device). Slot order is
//! random. Nothing in the envelope names the recipient: readers trial-decrypt.
//!
//! Version 1 carries `{from, to, text}` and is what every app reads. Version 3
//! (0.4) carries `{from, to, body: ChatBody}` with the same crypto; the version
//! byte is authenticated, and 0.3 apps reject it at their version check, so
//! they skip such messages without error (see `chat`).
//!
//! Version 4 (multi-device, #126) carries the version-3 plaintext in the group envelope
//! layout, so it can be sealed to the recipient's and the sender's devices as well:
//! `0x04 ‖ eph_pub ‖ n ‖ slot·n ‖ nonce ‖ body`, HKDF info `hop/dm/2/wrap`. It is only sent
//! to accounts that publish a `Devices` record (0.10+); older apps reject the version.

use chacha20poly1305::ChaCha20Poly1305;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use hkdf::Hkdf;
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use zeroize::Zeroizing;

use crate::ProtoError;
use crate::chat::ChatBody;
use crate::keys::{Identity, PublicKey, random_bytes, x25519_public};
use crate::message::{MAX_DM_CHARS, MAX_ENVELOPE_BYTES};

const VERSION: u8 = 1;
/// Envelope version of 0.4 chat bodies. (2 is taken: a `Dm` envelope that
/// starts with `EXT_TAG` is extension content, not a private message.)
pub const VERSION_CHAT: u8 = 3;
/// Envelope version of chat bodies sealed to devices too (multi-device, #126).
pub const VERSION_MULTI: u8 = 4;
/// HKDF info of version-4 slots.
const MULTI_WRAP_INFO: &[u8] = b"hop/dm/2/wrap";
const SLOT: usize = 48;
const HEADER: usize = 1 + 32 + SLOT * 2 + 12;

#[derive(Serialize, Deserialize)]
struct Plain {
    from: PublicKey,
    to: PublicKey,
    text: String,
}

/// The version-3 plaintext: a 0.4 chat body.
#[derive(Serialize, Deserialize)]
struct ChatPlain {
    from: PublicKey,
    to: PublicKey,
    body: ChatBody,
}

/// A decrypted 0.4 chat message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OpenedChat {
    pub from: PublicKey,
    pub to: PublicKey,
    pub body: ChatBody,
}

/// Either kind of private message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Opened {
    Text(OpenedDm),
    Chat(OpenedChat),
}

/// A decrypted DM.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OpenedDm {
    pub from: PublicKey,
    pub to: PublicKey,
    pub text: String,
}

fn wrap_key(dh: &[u8; 32], eph_pub: &[u8; 32], party_x: &[u8; 32]) -> Zeroizing<[u8; 32]> {
    let mut salt = [0u8; 64];
    salt[..32].copy_from_slice(eph_pub);
    salt[32..].copy_from_slice(party_x);
    let hk = Hkdf::<Sha256>::new(Some(&salt), dh);
    let mut okm = Zeroizing::new([0u8; 32]);
    // 32 bytes is always a valid HKDF-SHA256 output length.
    let _ = hk.expand(b"hop/dm/1/wrap", okm.as_mut());
    okm
}

fn cipher(key: &[u8; 32]) -> Result<ChaCha20Poly1305, ProtoError> {
    ChaCha20Poly1305::new_from_slice(key).map_err(|_| ProtoError::Crypto("key".into()))
}

fn nonce_from(bytes: &[u8]) -> Result<chacha20poly1305::Nonce, ProtoError> {
    chacha20poly1305::Nonce::try_from(bytes).map_err(|_| ProtoError::Crypto("nonce".into()))
}

/// Encrypts `text` from `sender` to `to` (version 1: what every version reads).
pub fn seal(sender: &Identity, to: &PublicKey, text: &str) -> Result<Vec<u8>, ProtoError> {
    if text.chars().count() > MAX_DM_CHARS {
        return Err(ProtoError::Invalid("message too long".into()));
    }
    if text.trim().is_empty() {
        return Err(ProtoError::Invalid("empty message".into()));
    }
    let plain = postcard::to_allocvec(&Plain {
        from: sender.public(),
        to: *to,
        text: text.to_string(),
    })
    .map_err(|e| ProtoError::Encoding(e.to_string()))?;
    seal_raw(sender, to, VERSION, &Zeroizing::new(plain))
}

/// Encrypts a 0.4 chat body (version 3). 0.3 apps cannot open it and skip it.
pub fn seal_chat(
    sender: &Identity,
    to: &PublicKey,
    body: &ChatBody,
) -> Result<Vec<u8>, ProtoError> {
    body.validate()?;
    let plain = postcard::to_allocvec(&ChatPlain {
        from: sender.public(),
        to: *to,
        body: body.clone(),
    })
    .map_err(|e| ProtoError::Encoding(e.to_string()))?;
    let out = seal_raw(sender, to, VERSION_CHAT, &Zeroizing::new(plain))?;
    if out.len() > MAX_ENVELOPE_BYTES {
        return Err(ProtoError::TooLarge);
    }
    Ok(out)
}

/// Encrypts a chat body (version 4) for `to`, the sender, and `devices` (the recipient's and
/// the sender's linked devices). Only for recipients whose account publishes `Devices`.
pub fn seal_chat_multi(
    sender: &Identity,
    to: &PublicKey,
    devices: &[PublicKey],
    body: &ChatBody,
) -> Result<Vec<u8>, ProtoError> {
    body.validate()?;
    let plain = Zeroizing::new(
        postcard::to_allocvec(&ChatPlain {
            from: sender.public(),
            to: *to,
            body: body.clone(),
        })
        .map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    let mut parties = vec![*to, sender.public()];
    parties.extend_from_slice(devices);
    let out = crate::group::seal_raw(&parties, VERSION_MULTI, &plain, MULTI_WRAP_INFO)?;
    if out.len() > MAX_ENVELOPE_BYTES {
        return Err(ProtoError::TooLarge);
    }
    Ok(out)
}

fn seal_raw(
    sender: &Identity,
    to: &PublicKey,
    version: u8,
    plain: &[u8],
) -> Result<Vec<u8>, ProtoError> {
    let recipient_x = x25519_public(to)?;
    let sender_x = x25519_public(&sender.public())?;

    let mut eph_bytes = Zeroizing::new([0u8; 32]);
    random_bytes(eph_bytes.as_mut());
    let eph = x25519_dalek::StaticSecret::from(*eph_bytes);
    let eph_pub = x25519_dalek::PublicKey::from(&eph).to_bytes();

    let mut content_key = Zeroizing::new([0u8; 32]);
    random_bytes(content_key.as_mut());

    let mut slots = Vec::with_capacity(2);
    for party in [recipient_x, sender_x] {
        let dh = eph.diffie_hellman(&party);
        if !dh.was_contributory() {
            return Err(ProtoError::Crypto("low-order key".into()));
        }
        let k = wrap_key(dh.as_bytes(), &eph_pub, party.as_bytes());
        let ct = cipher(&k)?
            .encrypt(&nonce_from(&[0u8; 12])?, content_key.as_ref())
            .map_err(|_| ProtoError::Crypto("wrap".into()))?;
        slots.push(ct);
    }
    let mut flip = [0u8; 1];
    random_bytes(&mut flip);
    if flip[0] & 1 == 1 {
        slots.swap(0, 1);
    }

    let mut nonce = [0u8; 12];
    random_bytes(&mut nonce);
    let mut aad = Vec::with_capacity(1 + 32 + 2 * SLOT);
    aad.push(version);
    aad.extend_from_slice(&eph_pub);
    aad.extend_from_slice(&slots[0]);
    aad.extend_from_slice(&slots[1]);
    let body = cipher(&content_key)?
        .encrypt(
            &nonce_from(&nonce)?,
            Payload {
                msg: plain,
                aad: &aad,
            },
        )
        .map_err(|_| ProtoError::Crypto("seal".into()))?;

    let mut out = Vec::with_capacity(HEADER + body.len());
    out.extend_from_slice(&aad);
    out.extend_from_slice(&nonce);
    out.extend_from_slice(&body);
    Ok(out)
}

/// Trial-decrypts the outer layer; returns the version byte and plaintext.
fn open_raw(me: &Identity, envelope: &[u8]) -> Option<(u8, Zeroizing<Vec<u8>>)> {
    if envelope.first() == Some(&VERSION_MULTI) {
        return crate::group::open_raw(me, envelope, &[VERSION_MULTI], MULTI_WRAP_INFO);
    }
    if envelope.len() < HEADER + 16 {
        return None;
    }
    let version = envelope[0];
    if version != VERSION && version != VERSION_CHAT {
        return None;
    }
    let eph_pub: [u8; 32] = envelope[1..33].try_into().ok()?;
    let my_x = me.x25519_secret();
    let my_x_pub = x25519_dalek::PublicKey::from(&my_x);
    let dh = my_x.diffie_hellman(&x25519_dalek::PublicKey::from(eph_pub));
    if !dh.was_contributory() {
        return None;
    }
    let k = wrap_key(dh.as_bytes(), &eph_pub, my_x_pub.as_bytes());
    let wrap = cipher(&k).ok()?;
    let zero = nonce_from(&[0u8; 12]).ok()?;
    let mut content_key = None;
    for i in 0..2 {
        let start = 33 + i * SLOT;
        if let Ok(ck) = wrap.decrypt(&zero, &envelope[start..start + SLOT]) {
            content_key = Some(Zeroizing::new(ck));
            break;
        }
    }
    let content_key = content_key?;
    let ck: [u8; 32] = content_key.as_slice().try_into().ok()?;
    let ck = Zeroizing::new(ck);
    let nonce = nonce_from(&envelope[33 + 2 * SLOT..HEADER]).ok()?;
    // Header (version, eph_pub, both slots) is authenticated as AAD.
    let aad = &envelope[..33 + 2 * SLOT];
    let plain = cipher(&ck)
        .ok()?
        .decrypt(
            &nonce,
            Payload {
                msg: &envelope[HEADER..],
                aad,
            },
        )
        .ok()?;
    Some((version, Zeroizing::new(plain)))
}

fn parties_ok(account: &PublicKey, author: &PublicKey, from: &PublicKey, to: &PublicKey) -> bool {
    from == author && (to == account || from == account)
}

/// Trial-decrypts a version-1 (plain text) envelope found in `author`'s feed.
/// Returns `None` if it is not readable by `me` or is malformed or
/// inconsistent. Never panics.
pub fn open(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<OpenedDm> {
    match open_any(me, author, envelope)? {
        Opened::Text(d) => Some(d),
        Opened::Chat(_) => None,
    }
}

/// Trial-decrypts a version-3 (chat body) envelope. Never panics.
pub fn open_chat(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<OpenedChat> {
    match open_any(me, author, envelope)? {
        Opened::Chat(c) => Some(c),
        Opened::Text(_) => None,
    }
}

/// Opens either version. Never panics.
pub fn open_any(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<Opened> {
    open_any_as(me, &me.public(), author, envelope)
}

/// The envelope version and inner plaintext, if `key` opens it (the main device forwards
/// these to linked devices that can't). Never panics.
pub fn open_plaintext(key: &Identity, envelope: &[u8]) -> Option<(u8, Zeroizing<Vec<u8>>)> {
    open_raw(key, envelope)
}

/// Opens with `key` on behalf of `account`: a linked device opens with its device key, and
/// the message must be to or from its account. Never panics.
pub fn open_any_as(
    key: &Identity,
    account: &PublicKey,
    author: &PublicKey,
    envelope: &[u8],
) -> Option<Opened> {
    let (version, plain) = open_raw(key, envelope)?;
    open_plain(account, author, version, &plain)
}

/// Reads a plaintext (as `open_raw` returns it) under the usual rules. Used for messages the
/// main device opened for its linked devices (`devices::OpenedItem`).
pub fn open_plain(
    account: &PublicKey,
    author: &PublicKey,
    version: u8,
    plain: &[u8],
) -> Option<Opened> {
    if version == VERSION {
        let (p, rest): (Plain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
        if !rest.is_empty() || p.text.chars().count() > MAX_DM_CHARS {
            return None;
        }
        if !parties_ok(account, author, &p.from, &p.to) {
            return None;
        }
        return Some(Opened::Text(OpenedDm {
            from: p.from,
            to: p.to,
            text: p.text,
        }));
    }
    if version != VERSION_CHAT && version != VERSION_MULTI {
        return None;
    }
    let (p, rest): (ChatPlain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
    if !rest.is_empty() || p.body.validate().is_err() {
        return None;
    }
    if !parties_ok(account, author, &p.from, &p.to) {
        return None;
    }
    Some(Opened::Chat(OpenedChat {
        from: p.from,
        to: p.to,
        body: p.body,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    #[test]
    fn recipient_and_sender_can_read_third_party_cannot() {
        let a = Identity::generate();
        let c = Identity::generate();
        let eve = Identity::generate();
        let env = seal(&a, &c.public(), "hi C").unwrap();
        let got = open(&c, &a.public(), &env).unwrap();
        assert_eq!(got.text, "hi C");
        assert_eq!(got.from, a.public());
        assert_eq!(got.to, c.public());
        let mine = open(&a, &a.public(), &env).unwrap();
        assert_eq!(mine.text, "hi C");
        assert!(open(&eve, &a.public(), &env).is_none());
    }

    #[test]
    fn multi_device_envelope() {
        use crate::chat::{ChatBody, ChatMessage};
        let a = Identity::generate();
        let c = Identity::generate();
        let a_dev = Identity::generate();
        let c_dev = Identity::generate();
        let eve = Identity::generate();
        let body = ChatBody::Message(ChatMessage {
            text: "hi from everywhere".into(),
            reply_to: None,
            media: vec![],
            shared_post: None,
        });
        let env =
            seal_chat_multi(&a, &c.public(), &[a_dev.public(), c_dev.public()], &body).unwrap();
        assert_eq!(env[0], VERSION_MULTI);
        for (key, account) in [
            (&c, c.public()),
            (&a, a.public()),
            (&c_dev, c.public()),
            (&a_dev, a.public()),
        ] {
            let got = open_any_as(key, &account, &a.public(), &env).unwrap();
            assert_eq!(
                got,
                Opened::Chat(OpenedChat {
                    from: a.public(),
                    to: c.public(),
                    body: body.clone()
                })
            );
        }
        assert!(open_any(&eve, &a.public(), &env).is_none());
        // A device of someone else, or the right device for the wrong account.
        assert!(open_any_as(&c_dev, &eve.public(), &a.public(), &env).is_none());
        // Replayed in another feed.
        assert!(open_any_as(&c_dev, &c.public(), &eve.public(), &env).is_none());
        // The forwarded plaintext reads the same.
        let (v, plain) = open_plaintext(&a_dev, &env).unwrap();
        assert_eq!(v, VERSION_MULTI);
        assert!(open_plain(&c.public(), &a.public(), v, &plain).is_some());
        // Never a group message, and a v3 envelope still opens as before.
        assert!(crate::group::open_any(&c, &a.public(), &env).is_none());
        let v3 = seal_chat(&a, &c.public(), &body).unwrap();
        assert!(open_any(&c, &a.public(), &v3).is_some());
        assert!(open_any_as(&c_dev, &c.public(), &a.public(), &v3).is_none());
    }

    #[test]
    fn recipient_not_in_clear() {
        let a = Identity::generate();
        let c = Identity::generate();
        let env = seal(&a, &c.public(), "secret").unwrap();
        let pk = c.public();
        assert!(!env.windows(32).any(|w| w == pk.as_bytes()));
        assert!(!env.windows(6).any(|w| w == b"secret"));
    }

    #[test]
    fn replay_by_other_author_rejected() {
        let a = Identity::generate();
        let c = Identity::generate();
        let mallory = Identity::generate();
        let env = seal(&a, &c.public(), "hi").unwrap();
        // Mallory copies the envelope into her own feed.
        assert!(open(&c, &mallory.public(), &env).is_none());
    }

    #[test]
    fn tamper_rejected() {
        let a = Identity::generate();
        let c = Identity::generate();
        let env = seal(&a, &c.public(), "hello").unwrap();
        for i in 0..env.len() {
            let mut t = env.clone();
            t[i] ^= 0x80;
            assert!(open(&c, &a.public(), &t).is_none(), "byte {i}");
        }
    }

    #[test]
    fn limits() {
        let a = Identity::generate();
        let c = Identity::generate();
        assert!(seal(&a, &c.public(), &"x".repeat(2001)).is_err());
        let env = seal(&a, &c.public(), &"€".repeat(2000)).unwrap();
        assert!(env.len() <= crate::message::MAX_ENVELOPE_BYTES);
        assert!(seal(&a, &c.public(), " ").is_err());
    }

    fn chat_text(t: &str) -> ChatBody {
        ChatBody::Message(crate::chat::ChatMessage {
            text: t.into(),
            reply_to: Some(crate::keys::Hash::of(b"parent")),
            media: vec![],
            shared_post: None,
        })
    }

    #[test]
    fn chat_bodies_round_trip_and_stay_apart_from_text() {
        let a = Identity::generate();
        let c = Identity::generate();
        let eve = Identity::generate();
        let body = chat_text("a reply");
        let env = seal_chat(&a, &c.public(), &body).unwrap();
        assert_eq!(env[0], VERSION_CHAT);
        let got = open_chat(&c, &a.public(), &env).unwrap();
        assert_eq!(
            (got.from, got.to, got.body.clone()),
            (a.public(), c.public(), body.clone())
        );
        assert_eq!(open_chat(&a, &a.public(), &env).unwrap().body, body);
        assert!(open_chat(&eve, &a.public(), &env).is_none());
        assert!(open_chat(&c, &eve.public(), &env).is_none());
        // The version-1 reader skips it; the version-3 reader skips plain text.
        assert!(open(&c, &a.public(), &env).is_none());
        let plain = seal(&a, &c.public(), "plain").unwrap();
        assert_eq!(plain[0], VERSION);
        assert!(open_chat(&c, &a.public(), &plain).is_none());
        assert!(matches!(
            open_any(&c, &a.public(), &plain),
            Some(Opened::Text(_))
        ));
        // Relabelling the version byte breaks the authenticated header.
        let mut relabelled = env.clone();
        relabelled[0] = VERSION;
        assert!(open_any(&c, &a.public(), &relabelled).is_none());
        // Invalid bodies are refused on both ends.
        let empty = ChatBody::Message(crate::chat::ChatMessage {
            text: " ".into(),
            reply_to: None,
            media: vec![],
            shared_post: None,
        });
        assert!(seal_chat(&a, &c.public(), &empty).is_err());
    }

    proptest! {
        #[test]
        fn open_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..400)) {
            let me = Identity::generate();
            let _ = open_any(&me, &me.public(), &bytes);
        }

        #[test]
        fn chat_mutations_never_panic(flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..6)) {
            let a = Identity::generate();
            let mut env = seal_chat(&a, &a.public(), &chat_text("x")).unwrap();
            for (p, v) in flips {
                let i = p % env.len();
                env[i] = v;
            }
            let _ = open_any(&a, &a.public(), &env);
        }
    }
}
