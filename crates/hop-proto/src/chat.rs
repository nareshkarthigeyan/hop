//! 0.4 chat content: replies, reactions, edits, unsends, shared posts and
//! encrypted media, for both private messages and group chats.
//!
//! A [`ChatBody`] never travels in the 0.3 bodies (`dm::Plain`, `GroupBody`):
//! it has its own envelope versions (`dm` version 3, `group` version 2), so a
//! 0.3 app fails its version check, skips the message quietly and keeps
//! verifying, storing and relaying the containing feed message exactly as
//! before. Plain text keeps using the 0.3 bodies so 0.3 apps still read it.
//!
//! ```text
//! ChatBody  = 0 Message { text, reply_to: Option<MsgId>, media: Vec<ChatMedia>,
//!                         shared_post: Option<raw signed message> }
//!           | 1 Reaction { target: MsgId, emoji }       // "" removes my reaction
//!           | 2 Edit { target: MsgId, text }
//!           | 3 Unsend { target: MsgId }
//!           | 4 Nudge                                    // 0.6, private chats only
//!           | 5 JamInvite(JamInvite)                     // jam: an invitation to a Jam room
//!           | 6 JamEnded { room: [u8; 16] }               // jam: that room is over
//!           | 7 Forwarded { target: MsgId }              // my message `target` is forwarded
//! ChatMedia = { kind: u8 (0 image, 1 voice), hash: blake3(ciphertext), size: ciphertext
//!               length, key: [u8;32], mime: u8, width, height, duration_ms, preview }
//! media ciphertext = ChaCha20-Poly1305(key, nonce = 0, plain, aad = "hop/chat-media/1")
//! ```
//!
//! The media key is random per blob and only ever travels inside the
//! end-to-end encrypted chat message, so the blob itself (served by hash over
//! `hop/blob/1` like post images) is opaque to anyone who relays it.

use chacha20poly1305::ChaCha20Poly1305;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

use crate::ProtoError;
use crate::jam::JamInvite;
use crate::keys::{MsgId, random_bytes};
use crate::message::{
    Content, MAX_DM_CHARS, MAX_IMAGE_BYTES, MAX_IMAGE_DIM, MAX_MESSAGE_SIZE, MAX_PREVIEW_BYTES,
    Message, bad_chars,
};

/// Attachments per chat message.
pub const MAX_CHAT_MEDIA: usize = 4;
/// A reaction is one emoji (a ZWJ sequence can be long, so bytes are capped too).
pub const MAX_REACTION_CHARS: usize = 16;
pub const MAX_REACTION_BYTES: usize = 64;
/// Longest voice note accepted on receipt. The app records at most
/// [`VOICE_SEND_MAX_MS`]; the receive limit is looser so a later version can
/// raise the send limit without its notes becoming unreadable here.
pub const MAX_VOICE_MS: u32 = 15 * 60 * 1000;
/// Longest voice note this version records.
pub const VOICE_SEND_MAX_MS: u32 = 60 * 1000;
/// Media blob (ciphertext) size limit: the blob protocol's limit.
pub const MAX_MEDIA_BYTES: u32 = MAX_IMAGE_BYTES;
/// Largest plaintext that fits in a media blob.
pub const MAX_MEDIA_PLAIN_BYTES: usize = MAX_MEDIA_BYTES as usize - TAG;

/// `ChatMedia.kind`.
pub const MEDIA_IMAGE: u8 = 0;
pub const MEDIA_VOICE: u8 = 1;
/// `ChatMedia.mime` for voice notes: AAC in an MPEG-4 container.
pub const AUDIO_AAC_MP4: u8 = 0;

const TAG: usize = 16;
const MEDIA_AAD: &[u8] = b"hop/chat-media/1";

/// An encrypted attachment. Unknown `kind`s (from later versions) are kept
/// and shown as an attachment this version cannot open.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChatMedia {
    pub kind: u8,
    /// blake3 of the ciphertext blob.
    pub hash: [u8; 32],
    /// Ciphertext length in bytes.
    pub size: u32,
    /// Random per-blob ChaCha20-Poly1305 key.
    pub key: [u8; 32],
    /// Images: `MIME_*` from `message`. Voice: [`AUDIO_AAC_MP4`].
    pub mime: u8,
    pub width: u16,
    pub height: u16,
    /// Voice notes: length in milliseconds.
    pub duration_ms: u32,
    /// Images: a tiny inline preview (≤ 1200 bytes). Voice: a waveform of
    /// up to 64 amplitude bytes. May be empty.
    pub preview: Vec<u8>,
}

/// A chat message with optional reply, attachments and shared post.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChatMessage {
    pub text: String,
    pub reply_to: Option<MsgId>,
    pub media: Vec<ChatMedia>,
    /// A whole signed post message (raw bytes), so the receiver can verify
    /// its author and render it even when the author's feed is not held.
    pub shared_post: Option<Vec<u8>>,
}

/// The 0.4 chat body. Variant order is part of the wire format.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum ChatBody {
    Message(ChatMessage),
    /// My reaction to `target`; the newest per person counts, "" removes it.
    Reaction {
        target: MsgId,
        emoji: String,
    },
    /// Replaces the text of my message `target`.
    Edit {
        target: MsgId,
        text: String,
    },
    /// Marks my message `target` removed. Clients obey it; nothing can make
    /// every copy disappear.
    Unsend {
        target: MsgId,
    },
    /// 0.6: "thinking of you", from a friend. Private chats only; shown as a
    /// system row and a notification. Apps before 0.6 fail to decode this
    /// body (unknown variant) and skip the message quietly, exactly like a
    /// 0.3 app skips any chat body (see `tests/compat_chat.rs`).
    Nudge,
    /// jam: an invitation to listen or watch together (see `crate::jam`).
    /// 0.4/0.5 apps fail to decode the variant and skip the message quietly.
    JamInvite(JamInvite),
    /// jam: the room of an earlier invite in this chat is over.
    JamEnded {
        room: crate::jam::RoomId,
    },
    /// 0.7: my message `target` (sent just before this, in the same chat)
    /// is a forwarded copy, so it shows a "Forwarded" label. Kept apart from
    /// the message so apps before 0.7 still read the message itself; they
    /// fail to decode this variant and skip only the label.
    Forwarded {
        target: MsgId,
    },
}

fn text_ok(t: &str) -> bool {
    t.chars().count() <= MAX_DM_CHARS && !bad_chars(t)
}

impl ChatMedia {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        if self.size as usize <= TAG || self.size > MAX_MEDIA_BYTES {
            return bad("bad attachment size");
        }
        if self.preview.len() > MAX_PREVIEW_BYTES {
            return bad("attachment preview too large");
        }
        let bad_image = self.width == 0
            || self.height == 0
            || self.width > MAX_IMAGE_DIM
            || self.height > MAX_IMAGE_DIM
            || self.mime > crate::message::MIME_PNG;
        let bad_voice =
            self.duration_ms == 0 || self.duration_ms > MAX_VOICE_MS || self.preview.len() > 64;
        match self.kind {
            MEDIA_IMAGE if bad_image => return bad("bad image attachment"),
            MEDIA_VOICE if bad_voice => return bad("bad voice note"),
            _ => {}
        }
        Ok(())
    }
}

impl ChatBody {
    /// Content limits. `shared_post` must be a correctly signed post message.
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        match self {
            ChatBody::Message(m) => {
                if !text_ok(&m.text) {
                    return bad("bad message text");
                }
                if m.text.trim().is_empty() && m.media.is_empty() && m.shared_post.is_none() {
                    return bad("empty message");
                }
                if m.media.len() > MAX_CHAT_MEDIA {
                    return bad("too many attachments");
                }
                for x in &m.media {
                    x.validate()?;
                }
                if let Some(raw) = &m.shared_post {
                    shared_post(raw)?;
                }
            }
            ChatBody::Reaction { emoji, .. } => {
                if emoji.len() > MAX_REACTION_BYTES
                    || emoji.chars().count() > MAX_REACTION_CHARS
                    || bad_chars(emoji)
                    || (!emoji.is_empty() && emoji.trim().is_empty())
                {
                    return bad("bad reaction");
                }
            }
            ChatBody::Edit { text, .. } => {
                if !text_ok(text) || text.trim().is_empty() {
                    return bad("bad edit");
                }
            }
            ChatBody::Unsend { .. }
            | ChatBody::Nudge
            | ChatBody::JamEnded { .. }
            | ChatBody::Forwarded { .. } => {}
            ChatBody::JamInvite(j) => j.validate()?,
        }
        Ok(())
    }

    pub fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))
    }

    /// Decodes and validates; `None` for anything malformed, non-canonical,
    /// over limits, or with trailing bytes. Never panics.
    pub fn decode(bytes: &[u8]) -> Option<ChatBody> {
        let (b, rest): (ChatBody, &[u8]) = postcard::take_from_bytes(bytes).ok()?;
        if !rest.is_empty() || b.validate().is_err() {
            return None;
        }
        match b.encode() {
            Ok(again) if again == bytes => Some(b),
            _ => None,
        }
    }
}

/// Decodes a shared post: a correctly signed message whose content is a post.
pub fn shared_post(raw: &[u8]) -> Result<Message, ProtoError> {
    if raw.len() > MAX_MESSAGE_SIZE {
        return Err(ProtoError::TooLarge);
    }
    let m = Message::decode(raw)?;
    match m.content {
        Content::Post { .. } => Ok(m),
        _ => Err(ProtoError::Invalid("shared message is not a post".into())),
    }
}

fn media_cipher(key: &[u8; 32]) -> Result<ChaCha20Poly1305, ProtoError> {
    ChaCha20Poly1305::new_from_slice(key).map_err(|_| ProtoError::Crypto("key".into()))
}

fn zero_nonce() -> chacha20poly1305::Nonce {
    chacha20poly1305::Nonce::from([0u8; 12])
}

/// An encrypted attachment blob ready to store and announce.
pub struct SealedMedia {
    pub ciphertext: Vec<u8>,
    pub key: [u8; 32],
    pub hash: [u8; 32],
}

/// Encrypts an attachment under a fresh random key.
pub fn seal_media(plain: &[u8]) -> Result<SealedMedia, ProtoError> {
    if plain.is_empty() || plain.len() > MAX_MEDIA_PLAIN_BYTES {
        return Err(ProtoError::Invalid("attachment too large".into()));
    }
    let mut key = Zeroizing::new([0u8; 32]);
    random_bytes(key.as_mut());
    let ciphertext = media_cipher(&key)?
        .encrypt(
            &zero_nonce(),
            Payload {
                msg: plain,
                aad: MEDIA_AAD,
            },
        )
        .map_err(|_| ProtoError::Crypto("seal".into()))?;
    let hash = *blake3::hash(&ciphertext).as_bytes();
    Ok(SealedMedia {
        ciphertext,
        key: *key,
        hash,
    })
}

/// Decrypts an attachment blob; `None` if it does not match. Never panics.
pub fn open_media(ciphertext: &[u8], key: &[u8; 32], hash: &[u8; 32]) -> Option<Vec<u8>> {
    if ciphertext.len() <= TAG || ciphertext.len() > MAX_MEDIA_BYTES as usize {
        return None;
    }
    if blake3::hash(ciphertext).as_bytes() != hash {
        return None;
    }
    media_cipher(key)
        .ok()?
        .decrypt(
            &zero_nonce(),
            Payload {
                msg: ciphertext,
                aad: MEDIA_AAD,
            },
        )
        .ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::keys::{Hash, Identity};
    use proptest::prelude::*;

    fn media(kind: u8) -> ChatMedia {
        ChatMedia {
            kind,
            hash: [1; 32],
            size: 1000,
            key: [2; 32],
            mime: 0,
            width: if kind == MEDIA_IMAGE { 800 } else { 0 },
            height: if kind == MEDIA_IMAGE { 600 } else { 0 },
            duration_ms: if kind == MEDIA_VOICE { 4_000 } else { 0 },
            preview: vec![3; 20],
        }
    }

    fn text(t: &str) -> ChatBody {
        ChatBody::Message(ChatMessage {
            text: t.into(),
            reply_to: None,
            media: vec![],
            shared_post: None,
        })
    }

    #[test]
    fn roundtrip_every_kind() {
        let id = Identity::generate();
        let post =
            Message::create(&id, 1, None, 5, Content::post("shared", None, None, None)).unwrap();
        let h = Hash::of(b"t");
        let bodies = vec![
            text("hi"),
            ChatBody::Message(ChatMessage {
                text: String::new(),
                reply_to: Some(h),
                media: vec![media(MEDIA_IMAGE), media(MEDIA_VOICE), media(9)],
                shared_post: Some(post.raw.clone()),
            }),
            ChatBody::Reaction {
                target: h,
                emoji: "\u{1F468}\u{200D}\u{1F469}\u{200D}\u{1F467}".into(),
            },
            ChatBody::Reaction {
                target: h,
                emoji: String::new(),
            },
            ChatBody::Edit {
                target: h,
                text: "fixed".into(),
            },
            ChatBody::Unsend { target: h },
            ChatBody::Nudge,
            ChatBody::JamInvite(JamInvite {
                room: [5; 16],
                host: [6; 32],
                title: "Friday night".into(),
                token: [7; 16],
            }),
            ChatBody::JamEnded { room: [5; 16] },
            ChatBody::Forwarded { target: h },
        ];
        for b in bodies {
            let enc = b.encode().unwrap();
            assert_eq!(ChatBody::decode(&enc), Some(b));
        }
    }

    #[test]
    fn limits() {
        let h = Hash::of(b"t");
        assert!(text(" ").validate().is_err());
        assert!(text(&"x".repeat(2001)).validate().is_err());
        assert!(text("a\u{0}b").validate().is_err());
        assert!(
            ChatBody::Reaction {
                target: h,
                emoji: " ".into()
            }
            .validate()
            .is_err()
        );
        assert!(
            ChatBody::Reaction {
                target: h,
                emoji: "x".repeat(17)
            }
            .validate()
            .is_err()
        );
        assert!(
            ChatBody::Edit {
                target: h,
                text: String::new()
            }
            .validate()
            .is_err()
        );
        let mut m = media(MEDIA_VOICE);
        m.duration_ms = 0;
        assert!(m.validate().is_err());
        let mut m = media(MEDIA_IMAGE);
        m.size = MAX_MEDIA_BYTES + 1;
        assert!(m.validate().is_err());
        let five = ChatBody::Message(ChatMessage {
            text: "x".into(),
            reply_to: None,
            media: vec![media(MEDIA_IMAGE); 5],
            shared_post: None,
        });
        assert!(five.validate().is_err());
        // A shared "post" that is not a post, or is not signed, is refused.
        let id = Identity::generate();
        let like = Message::create(&id, 1, None, 5, Content::Like { target: h }).unwrap();
        let bad = ChatBody::Message(ChatMessage {
            text: String::new(),
            reply_to: None,
            media: vec![],
            shared_post: Some(like.raw),
        });
        assert!(bad.validate().is_err());
        let post = Message::create(&id, 1, None, 5, Content::post("p", None, None, None)).unwrap();
        let mut forged = post.raw.clone();
        let n = forged.len();
        forged[n - 1] ^= 1;
        let bad = ChatBody::Message(ChatMessage {
            text: String::new(),
            reply_to: None,
            media: vec![],
            shared_post: Some(forged),
        });
        assert!(bad.validate().is_err());
        let untitled = ChatBody::JamInvite(JamInvite {
            room: [0; 16],
            host: [0; 32],
            title: " ".into(),
            token: [0; 16],
        });
        assert!(untitled.validate().is_err());
    }

    #[test]
    fn media_roundtrip_and_tamper() {
        let plain = vec![7u8; 5000];
        let s = seal_media(&plain).unwrap();
        assert_eq!(s.ciphertext.len(), plain.len() + TAG);
        assert_eq!(open_media(&s.ciphertext, &s.key, &s.hash).unwrap(), plain);
        assert!(!s.ciphertext.windows(32).any(|w| w == [7u8; 32]));
        let mut t = s.ciphertext.clone();
        t[10] ^= 1;
        assert!(open_media(&t, &s.key, &s.hash).is_none());
        let h2 = *blake3::hash(&t).as_bytes();
        assert!(open_media(&t, &s.key, &h2).is_none());
        assert!(open_media(&s.ciphertext, &[0; 32], &s.hash).is_none());
        assert!(seal_media(&[]).is_err());
        assert!(seal_media(&vec![0; MAX_MEDIA_PLAIN_BYTES + 1]).is_err());
        assert!(seal_media(&vec![0; MAX_MEDIA_PLAIN_BYTES]).is_ok());
    }

    #[test]
    fn nudge_is_one_byte_and_strict() {
        // Variant 4, no payload: the store matches stored nudges by these bytes.
        assert_eq!(ChatBody::Nudge.encode().unwrap(), vec![4]);
        assert_eq!(ChatBody::decode(&[4]), Some(ChatBody::Nudge));
        assert_eq!(ChatBody::decode(&[4, 0]), None);
        // Variants after Nudge are unknown here: refused, never a panic.
        assert_eq!(ChatBody::decode(&[5]), None);
        assert_eq!(ChatBody::decode(&[0x80, 0x01]), None);
    }

    proptest! {
        #[test]
        fn decode_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..600)) {
            if let Some(b) = ChatBody::decode(&bytes) {
                prop_assert_eq!(b.encode().unwrap(), bytes);
            }
        }

        #[test]
        fn mutated_bodies_never_panic(flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..6)) {
            let mut enc = ChatBody::Message(ChatMessage {
                text: "hello".into(),
                reply_to: Some(Hash::of(b"r")),
                media: vec![media(MEDIA_IMAGE)],
                shared_post: None,
            }).encode().unwrap();
            for (p, v) in flips {
                let i = p % enc.len();
                enc[i] = v;
            }
            if let Some(b) = ChatBody::decode(&enc) {
                prop_assert_eq!(b.encode().unwrap(), enc);
            }
        }

        #[test]
        fn open_media_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..300), key in any::<[u8; 32]>()) {
            let h = *blake3::hash(&bytes).as_bytes();
            let _ = open_media(&bytes, &key, &h);
        }
    }
}
