//! Hop protocol: identities, signed feed messages, canonical encoding,
//! private-message envelopes, invites, sync frames and procedural names.

pub mod blob;
pub mod call;
pub mod chat;
pub mod device_link; // multi-device (#126)
pub mod devices; // multi-device (#126)
pub mod dm;
pub mod file;
pub mod friend_keys; // profile
pub mod group;
pub mod group_link;
pub mod invite;
pub mod jam;
pub mod jam_ext;
pub mod jam_link;
pub mod jam_room;
pub mod keys;
pub mod message;
pub mod mnemonic;
pub mod names;
pub mod profile_ext; // profile
pub mod wire;

pub use invite::{Invite, InviteAddr};
pub use keys::{Hash, Identity, MsgId, PublicKey, Signature};
pub use message::{AvatarField, Content, ContentKind, ImageMeta, Message};

#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub enum ProtoError {
    #[error("encoding error: {0}")]
    Encoding(String),
    #[error("invalid: {0}")]
    Invalid(String),
    #[error("message too large")]
    TooLarge,
    #[error("unsupported version {0}")]
    UnsupportedVersion(u8),
    #[error("bad public key")]
    BadKey,
    #[error("bad signature")]
    BadSignature,
    #[error("crypto error: {0}")]
    Crypto(String),
}

/// Current unix time in milliseconds.
pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}
