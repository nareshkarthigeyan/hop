//! Friend keys (profile lane): what only the author's friends can read.
//!
//! An author keeps a list of **epoch keys**. Each reaches the author's friends
//! (mutual follows) in `Content::FriendKeys` grants: the group-chat envelope
//! layout (one slot per recipient, at most 32, the author always one of them)
//! with its own HKDF `info`, so a grant never opens as a group message or the
//! reverse. Records sealed under an epoch key (a birthday, #101) open only for
//! people who hold that epoch.
//!
//! ```text
//! grant   = group envelope layout, version 1, info "hop/friend-keys/1/wrap",
//!           body = postcard(FriendKeyGrant { from, to, keys: [(epoch, key)] })
//! sealed  = nonce[12] ‖ ChaCha20-Poly1305(epoch_key, nonce, plain,
//!                                         aad = domain ‖ author ‖ epoch_be)
//! ```
//!
//! The author starts a new epoch before sealing anything new whenever someone
//! who holds the current one is no longer a friend, so an unfriended person
//! cannot open what comes after. A new friend is granted every epoch. Nothing
//! can take back a key someone already holds.

use chacha20poly1305::ChaCha20Poly1305;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

use crate::ProtoError;
use crate::chat::{ChatMedia, MEDIA_IMAGE};
use crate::group::{MAX_GROUP_MEMBERS, open_raw, seal_raw};
use crate::keys::{Identity, PublicKey, random_bytes};
use crate::message::{MAX_ENVELOPE_BYTES, MAX_IMAGES, MAX_POST_CHARS, bad_chars};

const GRANT_VERSION: u8 = 1;
const GRANT_WRAP_INFO: &[u8] = b"hop/friend-keys/1/wrap";
const NONCE: usize = 12;
const TAG: usize = 16;

/// Recipients of one grant besides its author (the author takes a slot too).
pub const MAX_GRANT_RECIPIENTS: usize = MAX_GROUP_MEMBERS - 1;
/// Epoch keys in one grant.
pub const MAX_GRANT_KEYS: usize = 128;
/// Shortest sealed record: the nonce and an empty body's tag.
pub const MIN_SEALED_BYTES: usize = NONCE + TAG;

/// What a sealed record is: bound into its AAD, so a record of one kind never
/// opens as another.
pub const DOMAIN_BIRTHDAY: &[u8] = b"hop/birthday/1";
/// A private profile's media post (#76).
pub const DOMAIN_PRIVATE_PHOTO: &[u8] = b"hop/private-photo/1";

/// One epoch key.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct EpochKey {
    pub epoch: u32,
    pub key: [u8; 32],
}

/// What a grant says: `from` (its author) gives `to` these epoch keys. `to` is
/// readable by the recipients only (inside the sealed body); the author reads
/// it back from its own feed to know who holds each epoch, which survives a
/// restore.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct FriendKeyGrant {
    pub from: PublicKey,
    pub to: Vec<PublicKey>,
    pub keys: Vec<EpochKey>,
}

impl FriendKeyGrant {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        if self.to.len() > MAX_GRANT_RECIPIENTS {
            return bad("too many grant recipients");
        }
        let mut seen = std::collections::HashSet::new();
        if self.to.iter().any(|p| *p == self.from || !seen.insert(*p)) {
            return bad("bad grant recipients");
        }
        if self.keys.is_empty() || self.keys.len() > MAX_GRANT_KEYS {
            return bad("a grant carries 1 to 128 keys");
        }
        let mut epochs = std::collections::HashSet::new();
        if !self.keys.iter().all(|k| epochs.insert(k.epoch)) {
            return bad("duplicate epoch in grant");
        }
        Ok(())
    }
}

/// A fresh random epoch key.
pub fn new_epoch_key() -> [u8; 32] {
    let mut k = [0u8; 32];
    random_bytes(&mut k);
    k
}

/// Seals `grant` for its recipients and its author.
pub fn seal_grant(sender: &Identity, grant: &FriendKeyGrant) -> Result<Vec<u8>, ProtoError> {
    if grant.from != sender.public() {
        return Err(ProtoError::Invalid(
            "a grant must be from its sender".into(),
        ));
    }
    grant.validate()?;
    let body = Zeroizing::new(
        postcard::to_allocvec(grant).map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    let mut parties = vec![grant.from];
    parties.extend(grant.to.iter().copied());
    let out = seal_raw(&parties, GRANT_VERSION, &body, GRANT_WRAP_INFO)?;
    if out.len() > MAX_ENVELOPE_BYTES - 16 {
        return Err(ProtoError::TooLarge);
    }
    Ok(out)
}

/// Opens a grant found in `author`'s feed, if it was sealed for `me`. `None`
/// if it is not for me, malformed, over limits or claims another author.
/// Never panics.
pub fn open_grant(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<FriendKeyGrant> {
    let (_, plain) = open_raw(me, envelope, &[GRANT_VERSION], GRANT_WRAP_INFO)?;
    let (g, rest): (FriendKeyGrant, &[u8]) = postcard::take_from_bytes(&plain).ok()?;
    if !rest.is_empty() || g.from != *author || g.validate().is_err() {
        return None;
    }
    Some(g)
}

fn cipher(key: &[u8; 32]) -> Result<ChaCha20Poly1305, ProtoError> {
    ChaCha20Poly1305::new_from_slice(key).map_err(|_| ProtoError::Crypto("key".into()))
}

fn aad(domain: &[u8], author: &PublicKey, epoch: u32) -> Vec<u8> {
    let mut a = Vec::with_capacity(domain.len() + 36);
    a.extend_from_slice(domain);
    a.extend_from_slice(&author.0);
    a.extend_from_slice(&epoch.to_be_bytes());
    a
}

/// Seals `plain` by `author` under epoch `epoch`'s key, for records of kind
/// `domain`.
pub fn seal(
    domain: &[u8],
    author: &PublicKey,
    epoch: u32,
    epoch_key: &[u8; 32],
    plain: &[u8],
) -> Result<Vec<u8>, ProtoError> {
    let mut nonce = [0u8; NONCE];
    random_bytes(&mut nonce);
    let body = cipher(epoch_key)?
        .encrypt(
            &nonce.into(),
            Payload {
                msg: plain,
                aad: &aad(domain, author, epoch),
            },
        )
        .map_err(|_| ProtoError::Crypto("seal".into()))?;
    let mut out = Vec::with_capacity(NONCE + body.len());
    out.extend_from_slice(&nonce);
    out.extend_from_slice(&body);
    if out.len() > MAX_ENVELOPE_BYTES - 16 {
        return Err(ProtoError::TooLarge);
    }
    Ok(out)
}

/// Opens a record sealed by [`seal`]. `None` if the key, author, epoch or
/// domain is wrong, or the bytes are malformed. Never panics.
pub fn open(
    domain: &[u8],
    author: &PublicKey,
    epoch: u32,
    epoch_key: &[u8; 32],
    sealed: &[u8],
) -> Option<Zeroizing<Vec<u8>>> {
    if sealed.len() < MIN_SEALED_BYTES || sealed.len() > MAX_ENVELOPE_BYTES {
        return None;
    }
    let (nonce, body) = sealed.split_at(NONCE);
    let nonce: [u8; NONCE] = nonce.try_into().ok()?;
    cipher(epoch_key)
        .ok()?
        .decrypt(
            &nonce.into(),
            Payload {
                msg: body,
                aad: &aad(domain, author, epoch),
            },
        )
        .ok()
        .map(Zeroizing::new)
}

/// A birthday (#101): day and month only. Never the year.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Birthday {
    pub day: u8,
    pub month: u8,
}

impl Birthday {
    /// A real day of the year (29 February included).
    pub fn validate(&self) -> Result<(), ProtoError> {
        let days = match self.month {
            1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
            4 | 6 | 9 | 11 => 30,
            2 => 29,
            _ => 0,
        };
        if self.day == 0 || self.day > days {
            return Err(ProtoError::Invalid("not a day of the year".into()));
        }
        Ok(())
    }
}

/// The sealed plaintext of a `Birthday` record: the date, or `None` when the
/// author stopped sharing it.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct BirthdayPlain {
    pub date: Option<Birthday>,
}

/// Seals a birthday record.
pub fn seal_birthday(
    author: &PublicKey,
    epoch: u32,
    epoch_key: &[u8; 32],
    plain: &BirthdayPlain,
) -> Result<Vec<u8>, ProtoError> {
    if let Some(d) = plain.date {
        d.validate()?;
    }
    let bytes = Zeroizing::new(
        postcard::to_allocvec(plain).map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    seal(DOMAIN_BIRTHDAY, author, epoch, epoch_key, &bytes)
}

/// Opens a birthday record. `None` if it does not open or is not a valid
/// date. Never panics.
pub fn open_birthday(
    author: &PublicKey,
    epoch: u32,
    epoch_key: &[u8; 32],
    sealed: &[u8],
) -> Option<BirthdayPlain> {
    let bytes = open(DOMAIN_BIRTHDAY, author, epoch, epoch_key, sealed)?;
    let (p, rest): (BirthdayPlain, &[u8]) = postcard::take_from_bytes(&bytes).ok()?;
    if !rest.is_empty() || p.date.is_some_and(|d| d.validate().is_err()) {
        return None;
    }
    Some(p)
}

/// The sealed plaintext of a `PrivatePhoto` (#76): what a public photo post
/// carries, with each image an encrypted blob (as chat attachments are) whose
/// key travels only in here. Pubs and friends of friends replicate the post
/// and serve the blobs, but open neither.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct PrivatePhotoPlain {
    pub text: String,
    pub images: Vec<ChatMedia>,
    /// On the author's profile, not in home timelines (as `Photo { quiet }`).
    pub quiet: bool,
}

impl PrivatePhotoPlain {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        if self.text.chars().count() > MAX_POST_CHARS || bad_chars(&self.text) {
            return bad("bad caption");
        }
        if self.images.is_empty() || self.images.len() > MAX_IMAGES {
            return bad("a private photo has 1 to 4 images");
        }
        for i in &self.images {
            if i.kind != MEDIA_IMAGE {
                return bad("a private photo holds images only");
            }
            i.validate()?;
        }
        Ok(())
    }
}

/// Seals a private photo.
pub fn seal_photo(
    author: &PublicKey,
    epoch: u32,
    epoch_key: &[u8; 32],
    plain: &PrivatePhotoPlain,
) -> Result<Vec<u8>, ProtoError> {
    plain.validate()?;
    let bytes = Zeroizing::new(
        postcard::to_allocvec(plain).map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    seal(DOMAIN_PRIVATE_PHOTO, author, epoch, epoch_key, &bytes)
}

/// Opens a private photo. `None` if it does not open or breaks a limit.
/// Never panics.
pub fn open_photo(
    author: &PublicKey,
    epoch: u32,
    epoch_key: &[u8; 32],
    sealed: &[u8],
) -> Option<PrivatePhotoPlain> {
    let bytes = open(DOMAIN_PRIVATE_PHOTO, author, epoch, epoch_key, sealed)?;
    let (p, rest): (PrivatePhotoPlain, &[u8]) = postcard::take_from_bytes(&bytes).ok()?;
    if !rest.is_empty() || p.validate().is_err() {
        return None;
    }
    Some(p)
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    #[test]
    fn grant_opens_for_recipients_and_author_only() {
        let maya = Identity::generate();
        let friend = Identity::generate();
        let other = Identity::generate();
        let g = FriendKeyGrant {
            from: maya.public(),
            to: vec![friend.public()],
            keys: vec![EpochKey {
                epoch: 1,
                key: new_epoch_key(),
            }],
        };
        let env = seal_grant(&maya, &g).unwrap();
        assert_eq!(open_grant(&friend, &maya.public(), &env), Some(g.clone()));
        assert_eq!(open_grant(&maya, &maya.public(), &env), Some(g.clone()));
        assert_eq!(open_grant(&other, &maya.public(), &env), None);
        // Replayed into someone else's feed: refused.
        assert_eq!(open_grant(&friend, &other.public(), &env), None);
        // A grant is not a group message, and a group message is not a grant.
        assert!(crate::group::open_any(&friend, &maya.public(), &env).is_none());
        let gm = crate::group::seal(
            &maya,
            &[maya.public(), friend.public()],
            &crate::group::GroupPlain {
                from: maya.public(),
                group_id: [1; 16],
                epoch: 0,
                body: crate::group::GroupBody::Text("hi".into()),
            },
        )
        .unwrap();
        assert_eq!(open_grant(&friend, &maya.public(), &gm), None);
        // Someone can't seal a grant in another's name.
        let forged = FriendKeyGrant {
            from: other.public(),
            ..g
        };
        assert!(seal_grant(&maya, &forged).is_err());
    }

    #[test]
    fn grants_are_bounded() {
        let maya = Identity::generate();
        let key = |e| EpochKey {
            epoch: e,
            key: [e as u8; 32],
        };
        let mut g = FriendKeyGrant {
            from: maya.public(),
            to: (0..MAX_GRANT_RECIPIENTS)
                .map(|_| Identity::generate().public())
                .collect(),
            keys: (0..MAX_GRANT_KEYS as u32).map(key).collect(),
        };
        // The largest grant still fits in a message.
        let env = seal_grant(&maya, &g).unwrap();
        crate::Message::create(
            &maya,
            1,
            None,
            1,
            crate::Content::FriendKeys { envelope: env },
        )
        .unwrap();
        g.to.push(Identity::generate().public());
        assert!(seal_grant(&maya, &g).is_err());
        g.to.pop();
        g.keys.push(key(9999));
        assert!(seal_grant(&maya, &g).is_err());
        g.keys = vec![key(1), key(1)];
        assert!(seal_grant(&maya, &g).is_err());
        g.keys = vec![];
        assert!(seal_grant(&maya, &g).is_err());
        g.keys = vec![key(1)];
        g.to = vec![maya.public()];
        assert!(seal_grant(&maya, &g).is_err());
    }

    #[test]
    fn a_birthday_opens_with_the_right_key_author_epoch_and_kind_only() {
        let maya = Identity::generate().public();
        let k = new_epoch_key();
        let p = BirthdayPlain {
            date: Some(Birthday { day: 14, month: 3 }),
        };
        let sealed = seal_birthday(&maya, 3, &k, &p).unwrap();
        assert_eq!(open_birthday(&maya, 3, &k, &sealed), Some(p));
        assert_eq!(open_birthday(&maya, 4, &k, &sealed), None, "epoch is bound");
        assert_eq!(open_birthday(&maya, 3, &new_epoch_key(), &sealed), None);
        let other = Identity::generate().public();
        assert_eq!(
            open_birthday(&other, 3, &k, &sealed),
            None,
            "author is bound"
        );
        assert!(
            open(b"hop/other/1", &maya, 3, &k, &sealed).is_none(),
            "kind is bound"
        );
        for cut in 0..sealed.len() {
            assert_eq!(open_birthday(&maya, 3, &k, &sealed[..cut]), None);
        }
        // Clearing it is a record too.
        let none = BirthdayPlain { date: None };
        let sealed = seal_birthday(&maya, 3, &k, &none).unwrap();
        assert_eq!(open_birthday(&maya, 3, &k, &sealed), Some(none));
    }

    #[test]
    fn only_real_days_are_birthdays() {
        let d = |day, month| Birthday { day, month };
        for ok in [d(1, 1), d(31, 1), d(29, 2), d(30, 4), d(31, 12)] {
            assert!(ok.validate().is_ok(), "{ok:?}");
        }
        for bad in [d(0, 1), d(32, 1), d(30, 2), d(31, 4), d(1, 0), d(1, 13)] {
            assert!(bad.validate().is_err(), "{bad:?}");
        }
        let k = new_epoch_key();
        let maya = Identity::generate().public();
        let bad = BirthdayPlain {
            date: Some(d(31, 2)),
        };
        assert!(seal_birthday(&maya, 1, &k, &bad).is_err());
        // Even sealed by someone who skips the check, it does not open.
        let bytes = postcard::to_allocvec(&bad).unwrap();
        let sealed = seal(DOMAIN_BIRTHDAY, &maya, 1, &k, &bytes).unwrap();
        assert_eq!(open_birthday(&maya, 1, &k, &sealed), None);
    }

    proptest! {
        #[test]
        fn open_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..400), epoch: u32) {
            let me = Identity::generate();
            let k = [5u8; 32];
            let _ = open_birthday(&me.public(), epoch, &k, &bytes);
            let _ = open_grant(&me, &me.public(), &bytes);
        }

        #[test]
        fn a_changed_byte_never_opens(i in 0usize..10_000, bit in 0u8..8) {
            let maya = Identity::generate().public();
            let k = [9u8; 32];
            let p = BirthdayPlain { date: Some(Birthday { day: 1, month: 1 }) };
            let mut sealed = seal_birthday(&maya, 1, &k, &p).unwrap();
            let i = i % sealed.len();
            sealed[i] ^= 1 << bit;
            prop_assert_eq!(open_birthday(&maya, 1, &k, &sealed), None);
        }
    }

    fn image(n: u8) -> ChatMedia {
        ChatMedia {
            kind: MEDIA_IMAGE,
            hash: [n; 32],
            size: 50_000,
            key: [n.wrapping_add(1); 32],
            mime: crate::message::MIME_WEBP,
            width: 1280,
            height: 960,
            duration_ms: 0,
            preview: vec![n; 300],
        }
    }

    #[test]
    fn private_photo_opens_with_its_epoch_key_only() {
        let maya = Identity::generate().public();
        let other = Identity::generate().public();
        let key = new_epoch_key();
        let plain = PrivatePhotoPlain {
            text: "Sunday at the lake".into(),
            images: vec![image(1), image(2), image(3), image(4)],
            quiet: true,
        };
        let sealed = seal_photo(&maya, 4, &key, &plain).unwrap();
        // Four full-size images with previews still fit in one message.
        crate::Message::create(
            &Identity::generate(),
            1,
            None,
            1,
            crate::Content::PrivatePhoto {
                epoch: 4,
                sealed: sealed.clone(),
            },
        )
        .unwrap();
        assert_eq!(open_photo(&maya, 4, &key, &sealed), Some(plain));
        assert_eq!(open_photo(&maya, 4, &new_epoch_key(), &sealed), None);
        assert_eq!(open_photo(&maya, 5, &key, &sealed), None);
        assert_eq!(open_photo(&other, 4, &key, &sealed), None);
        // A birthday sealed under the same key is not a photo, and the reverse.
        assert_eq!(open_birthday(&maya, 4, &key, &sealed), None);
        let b = seal_birthday(&maya, 4, &key, &BirthdayPlain { date: None }).unwrap();
        assert_eq!(open_photo(&maya, 4, &key, &b), None);
    }

    #[test]
    fn private_photo_limits() {
        let maya = Identity::generate().public();
        let key = new_epoch_key();
        let mut p = PrivatePhotoPlain {
            text: String::new(),
            images: vec![],
            quiet: false,
        };
        assert!(seal_photo(&maya, 1, &key, &p).is_err());
        p.images = (0..5).map(image).collect();
        assert!(seal_photo(&maya, 1, &key, &p).is_err());
        p.images = vec![image(1)];
        p.images[0].kind = crate::chat::MEDIA_VOICE;
        assert!(seal_photo(&maya, 1, &key, &p).is_err());
        p.images = vec![image(1)];
        p.text = "x".repeat(MAX_POST_CHARS + 1);
        assert!(seal_photo(&maya, 1, &key, &p).is_err());
        p.text = "ok".into();
        assert!(seal_photo(&maya, 1, &key, &p).is_ok());
    }

    proptest! {
        #[test]
        fn open_photo_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..2000), epoch in any::<u32>()) {
            let maya = Identity::generate().public();
            let _ = open_photo(&maya, epoch, &[7; 32], &bytes);
        }
    }
}
