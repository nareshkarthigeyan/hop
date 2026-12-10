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
//!           | 30..=49 App { target: MsgId, data }         // chat lane: an app record (see below)
//!           | 60..=79 App { target: MsgId, data }         // money lane: an app record (same rules)
//! ChatMedia = { kind: u8 (0 image, 1 voice), hash: blake3(ciphertext), size: ciphertext
//!               length, key: [u8;32], mime: u8, width, height, duration_ms, preview }
//! media ciphertext = ChaCha20-Poly1305(key, nonce = 0, plain, aad = "hop/chat-media/1")
//! ```
//!
//! **App records** (chat lane: nudge kinds, shared lists and countdowns, games, doodles) take
//! the variant numbers 30-49 (other features number theirs elsewhere, so lanes never collide),
//! and the variant number is the record's `kind`. Every record points at a `target` message in
//! the same chat. A record of a *card* kind (30-39) from the target's own author turns that
//! message into a card: the message is plain text written for apps that predate the card
//! ("Maya started a game of tic-tac-toe. Update Hop to play."), so they still show a readable
//! line, while newer apps draw the card. Records of the other kinds (40-49) are moves and edits
//! on a card (or on a nudge). `data` is the app's own encoding (at most [`MAX_APP_DATA`]
//! bytes); this crate only checks its size. Apps that predate a kind skip the record quietly
//! (unknown variant), exactly like any newer chat body.
//!
//! The media key is random per blob and only ever travels inside the
//! end-to-end encrypted chat message, so the blob itself (served by hash over
//! `hop/blob/1` like post images) is opaque to anyone who relays it.

use chacha20poly1305::ChaCha20Poly1305;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use serde::de::{EnumAccess, VariantAccess, Visitor};
use serde::{Deserialize, Deserializer, Serialize, Serializer};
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

/// chat lane: the variant numbers that are app records, and `AppRecord::kind`.
pub const APP_KIND_MIN: u8 = 30;
pub const APP_KIND_MAX: u8 = 49;
/// Kinds up to this one are *card* kinds: they turn their target message into a card.
pub const APP_CARD_MAX: u8 = 39;
/// money lane (splits, files, check-ins, step challenges): a second block of app record kinds
/// with the same rules, 60-69 cards and 70-79 records.
pub const MONEY_KIND_MIN: u8 = 60;
pub const MONEY_KIND_MAX: u8 = 79;
pub const MONEY_CARD_MAX: u8 = 69;

/// Is `kind` an app record kind (30-49 or 60-79)?
pub fn is_app_kind(kind: u8) -> bool {
    (APP_KIND_MIN..=APP_KIND_MAX).contains(&kind)
        || (MONEY_KIND_MIN..=MONEY_KIND_MAX).contains(&kind)
}

/// Is `kind` a card kind (30-39 or 60-69)?
pub fn is_card_kind(kind: u8) -> bool {
    (APP_KIND_MIN..=APP_CARD_MAX).contains(&kind)
        || (MONEY_KIND_MIN..=MONEY_CARD_MAX).contains(&kind)
}
/// Largest `AppRecord::data`.
pub const MAX_APP_DATA: usize = 4096;

/// chat lane (#121): a view-once photo or video (a card). `data` is
/// `key(32) ‖ hash(32) ‖ size(u32 LE) ‖ JSON details`: the attachment's key travels only inside
/// this end-to-end sealed record, and every phone's store keeps the record with the key zeroed
/// (see [`AppRecord::strip_secret`]), so the key never sits in a database.
pub const APP_VIEW_ONCE: u8 = 34;
/// chat lane (#121): "I opened it" (the sender can then drop its copy).
pub const APP_VIEW_OPENED: u8 = 45;
/// chat lane (#121): "I tried to capture the screen while it was open".
pub const APP_VIEW_CAPTURED: u8 = 46;
/// The fixed head of a view-once record's data.
pub const VIEW_ONCE_HEAD: usize = 68;

/// chat lane: an app record (see the module docs). `kind` is its variant number, 30-49.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AppRecord {
    pub kind: u8,
    /// The message this record belongs to (the card, or the nudge), in the same chat.
    pub target: MsgId,
    pub data: Vec<u8>,
}

impl AppRecord {
    /// chat lane (#121): the view-once key, hash and ciphertext size, if this is a view-once card.
    pub fn view_once(&self) -> Option<([u8; 32], [u8; 32], u32)> {
        if self.kind != APP_VIEW_ONCE || self.data.len() < VIEW_ONCE_HEAD {
            return None;
        }
        let mut key = [0u8; 32];
        key.copy_from_slice(&self.data[0..32]);
        let mut hash = [0u8; 32];
        hash.copy_from_slice(&self.data[32..64]);
        let size = u32::from_le_bytes(self.data[64..68].try_into().ok()?);
        Some((key, hash, size))
    }

    /// The record as it may be stored: a view-once card loses its key (zeroed).
    pub fn strip_secret(&self) -> AppRecord {
        let mut r = self.clone();
        if r.kind == APP_VIEW_ONCE {
            let n = r.data.len().min(32);
            r.data[..n].iter_mut().for_each(|b| *b = 0);
        }
        r
    }

    /// A card kind (30-39): turns its target message into a card.
    pub fn is_card(&self) -> bool {
        is_card_kind(self.kind)
    }

    pub fn validate(&self) -> Result<(), ProtoError> {
        if !is_app_kind(self.kind) {
            return Err(ProtoError::Invalid("bad app record kind".into()));
        }
        if self.data.len() > MAX_APP_DATA {
            return Err(ProtoError::Invalid("app record too large".into()));
        }
        Ok(())
    }
}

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

/// The 0.4 chat body. Variant order is part of the wire format: variants 0-7 are numbered by
/// position, app records by their kind (30-49). See the `Serialize` impl below.
#[derive(Clone, Debug, PartialEq, Eq)]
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
    /// chat lane: an app record, encoded as variant number `kind` (30-49).
    App(AppRecord),
}

/// Variants 0-7 exactly as the derived encoding of 0.4-0.8 wrote them (borrowed, so encoding
/// copies nothing). `tests/compat_lane_chat.rs` checks the bytes against a frozen 0.8 copy.
#[derive(Serialize)]
enum Positional<'a> {
    Message(&'a ChatMessage),
    Reaction {
        target: &'a MsgId,
        emoji: &'a String,
    },
    Edit {
        target: &'a MsgId,
        text: &'a String,
    },
    Unsend {
        target: &'a MsgId,
    },
    Nudge,
    JamInvite(&'a JamInvite),
    JamEnded {
        room: &'a crate::jam::RoomId,
    },
    Forwarded {
        target: &'a MsgId,
    },
}

impl Serialize for ChatBody {
    fn serialize<S: Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
        let p = match self {
            ChatBody::App(a) => {
                return s.serialize_newtype_variant(
                    "ChatBody",
                    u32::from(a.kind),
                    "App",
                    &(&a.target, &a.data),
                );
            }
            ChatBody::Message(m) => Positional::Message(m),
            ChatBody::Reaction { target, emoji } => Positional::Reaction { target, emoji },
            ChatBody::Edit { target, text } => Positional::Edit { target, text },
            ChatBody::Unsend { target } => Positional::Unsend { target },
            ChatBody::Nudge => Positional::Nudge,
            ChatBody::JamInvite(j) => Positional::JamInvite(j),
            ChatBody::JamEnded { room } => Positional::JamEnded { room },
            ChatBody::Forwarded { target } => Positional::Forwarded { target },
        };
        p.serialize(s)
    }
}

/// Reads a variant number, then its payload. Struct variants are read as tuples of their fields,
/// which is the same encoding in postcard (the only format chat bodies use).
impl<'de> Deserialize<'de> for ChatBody {
    fn deserialize<D: Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
        struct V;
        impl<'de> Visitor<'de> for V {
            type Value = ChatBody;
            fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
                f.write_str("a chat body")
            }
            fn visit_enum<A: EnumAccess<'de>>(self, a: A) -> Result<ChatBody, A::Error> {
                let (n, v): (u32, A::Variant) = a.variant()?;
                Ok(match n {
                    0 => ChatBody::Message(v.newtype_variant()?),
                    1 => {
                        let (target, emoji) = v.newtype_variant()?;
                        ChatBody::Reaction { target, emoji }
                    }
                    2 => {
                        let (target, text) = v.newtype_variant()?;
                        ChatBody::Edit { target, text }
                    }
                    3 => ChatBody::Unsend {
                        target: v.newtype_variant()?,
                    },
                    4 => {
                        v.unit_variant()?;
                        ChatBody::Nudge
                    }
                    5 => ChatBody::JamInvite(v.newtype_variant()?),
                    6 => ChatBody::JamEnded {
                        room: v.newtype_variant()?,
                    },
                    7 => ChatBody::Forwarded {
                        target: v.newtype_variant()?,
                    },
                    k if u8::try_from(k).is_ok_and(is_app_kind) => {
                        let (target, data): (MsgId, Vec<u8>) = v.newtype_variant()?;
                        // In range, so it fits a u8.
                        ChatBody::App(AppRecord {
                            kind: k as u8,
                            target,
                            data,
                        })
                    }
                    _ => return Err(serde::de::Error::custom("unknown chat body")),
                })
            }
        }
        const NAMES: &[&str] = &[
            "Message",
            "Reaction",
            "Edit",
            "Unsend",
            "Nudge",
            "JamInvite",
            "JamEnded",
            "Forwarded",
            "App",
        ];
        d.deserialize_enum("ChatBody", NAMES, V)
    }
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
            ChatBody::App(a) => a.validate()?,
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

    #[test]
    fn view_once_records_store_without_their_key() {
        let mut data = vec![9u8; 32];
        data.extend_from_slice(&[1u8; 32]);
        data.extend_from_slice(&77u32.to_le_bytes());
        data.extend_from_slice(b"{}");
        let r = AppRecord {
            kind: APP_VIEW_ONCE,
            target: crate::keys::Hash([3; 32]),
            data,
        };
        let (key, hash, size) = r.view_once().unwrap();
        assert_eq!((key, hash, size), ([9; 32], [1; 32], 77));
        let s = r.strip_secret();
        assert_eq!(s.view_once().unwrap().0, [0; 32]);
        assert_eq!(&s.data[32..], &r.data[32..]);
        // Other kinds are untouched; short data is not a view-once record.
        let other = AppRecord {
            kind: 32,
            target: crate::keys::Hash([3; 32]),
            data: vec![5; 40],
        };
        assert_eq!(other.strip_secret(), other);
        assert!(
            AppRecord {
                kind: APP_VIEW_ONCE,
                target: crate::keys::Hash([3; 32]),
                data: vec![1; 10]
            }
            .view_once()
            .is_none()
        );
    }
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
            ChatBody::App(AppRecord {
                kind: APP_KIND_MIN,
                target: h,
                data: b"{\"t\":\"ttt\"}".to_vec(),
            }),
            ChatBody::App(AppRecord {
                kind: APP_KIND_MAX,
                target: h,
                data: vec![],
            }),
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

    #[test]
    fn app_records_are_numbered_by_kind() {
        let h = Hash::of(b"t");
        for kind in (APP_KIND_MIN..=APP_KIND_MAX).chain(MONEY_KIND_MIN..=MONEY_KIND_MAX) {
            let b = ChatBody::App(AppRecord {
                kind,
                target: h,
                data: vec![1, 2, 3],
            });
            let enc = b.encode().unwrap();
            // The variant number is the kind (one varint byte below 128), then the target and data.
            assert_eq!(enc[0], kind);
            assert_eq!(&enc[1..33], &h.0[..]);
            assert_eq!(&enc[33..], &[3, 1, 2, 3]);
            assert_eq!(ChatBody::decode(&enc), Some(b));
        }
        // Numbers between the positional variants and the app range, and past it, are unknown.
        for n in [8u8, 9, 29, 50, 59, 80, 127] {
            let mut enc = vec![n];
            enc.extend_from_slice(&h.0);
            enc.push(0);
            assert_eq!(ChatBody::decode(&enc), None, "variant {n}");
        }
        assert!(
            AppRecord {
                kind: 29,
                target: h,
                data: vec![]
            }
            .validate()
            .is_err()
        );
        assert!(
            AppRecord {
                kind: 50,
                target: h,
                data: vec![]
            }
            .validate()
            .is_err()
        );
        assert!(
            AppRecord {
                kind: 32,
                target: h,
                data: vec![0; MAX_APP_DATA]
            }
            .validate()
            .is_ok()
        );
        let big = ChatBody::App(AppRecord {
            kind: 32,
            target: h,
            data: vec![0; MAX_APP_DATA + 1],
        });
        assert!(big.validate().is_err());
        assert_eq!(ChatBody::decode(&big.encode().unwrap()), None);
        assert!(
            AppRecord {
                kind: 39,
                target: h,
                data: vec![]
            }
            .is_card()
        );
        assert!(
            !AppRecord {
                kind: 40,
                target: h,
                data: vec![]
            }
            .is_card()
        );
        // money lane: 60-69 cards, 70-79 records, nothing in between.
        assert!(is_card_kind(60) && is_card_kind(69) && !is_card_kind(70) && !is_card_kind(79));
        assert!(is_app_kind(60) && is_app_kind(79) && !is_app_kind(59) && !is_app_kind(80));
        assert!(!is_card_kind(50) && !is_app_kind(55));
    }

    proptest! {
        #[test]
        fn app_records_roundtrip(kind in prop_oneof![APP_KIND_MIN..=APP_KIND_MAX, MONEY_KIND_MIN..=MONEY_KIND_MAX], t in any::<[u8; 32]>(), data in proptest::collection::vec(any::<u8>(), 0..300)) {
            let b = ChatBody::App(AppRecord { kind, target: Hash(t), data });
            let enc = b.encode().unwrap();
            prop_assert_eq!(ChatBody::decode(&enc), Some(b));
        }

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
