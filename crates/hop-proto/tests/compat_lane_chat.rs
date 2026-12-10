//! chat lane: 0.8 ↔ app records (nudge kinds, lists and countdowns, games, doodles).
//!
//! `v08` is a frozen copy of `ChatBody` as 0.8.0 decodes it (derived, eight positional
//! variants). This version encodes `ChatBody` by hand so app records can take the variant
//! numbers 30-49; these tests check that:
//!
//! - every 0.8 body encodes to exactly the bytes 0.8 wrote, and 0.8's bytes decode to the same
//!   body here (old records read the same forever);
//! - an app record fails 0.8's decode quietly (an unknown variant: `None`, never a panic and
//!   never some other body), so a 0.8 app skips it and shows only the plain-text card line
//!   that goes with it;
//! - the same holds inside the sealed private and group envelopes.

use hop_proto::chat::{AppRecord, ChatBody, ChatMedia, ChatMessage};
use hop_proto::jam::JamInvite;
use hop_proto::{Hash, Identity, PublicKey, dm, group};
use proptest::prelude::*;

mod v08 {
    use hop_proto::{MsgId, PublicKey};
    use serde::{Deserialize, Serialize};

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub struct ChatMedia {
        pub kind: u8,
        pub hash: [u8; 32],
        pub size: u32,
        pub key: [u8; 32],
        pub mime: u8,
        pub width: u16,
        pub height: u16,
        pub duration_ms: u32,
        pub preview: Vec<u8>,
    }

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub struct ChatMessage {
        pub text: String,
        pub reply_to: Option<MsgId>,
        pub media: Vec<ChatMedia>,
        pub shared_post: Option<Vec<u8>>,
    }

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub struct JamInvite {
        pub room: [u8; 16],
        pub host: [u8; 32],
        pub title: String,
        pub token: [u8; 16],
    }

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub enum ChatBody {
        Message(ChatMessage),
        Reaction { target: MsgId, emoji: String },
        Edit { target: MsgId, text: String },
        Unsend { target: MsgId },
        Nudge,
        JamInvite(JamInvite),
        JamEnded { room: [u8; 16] },
        Forwarded { target: MsgId },
    }

    pub fn decode(bytes: &[u8]) -> Option<ChatBody> {
        let (b, rest): (ChatBody, &[u8]) = postcard::take_from_bytes(bytes).ok()?;
        rest.is_empty().then_some(b)
    }

    #[derive(Serialize, Deserialize)]
    pub struct ChatPlain {
        pub from: PublicKey,
        pub to: PublicKey,
        pub body: ChatBody,
    }

    pub fn decode_dm(plain: &[u8]) -> Option<ChatPlain> {
        let (p, rest): (ChatPlain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
        rest.is_empty().then_some(p)
    }

    #[derive(Serialize, Deserialize)]
    pub struct GroupChatPlain {
        pub from: PublicKey,
        pub group_id: [u8; 16],
        pub epoch: u32,
        pub body: ChatBody,
    }

    pub fn decode_group(plain: &[u8]) -> Option<GroupChatPlain> {
        let (p, rest): (GroupChatPlain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
        rest.is_empty().then_some(p)
    }
}

fn pairs() -> Vec<(ChatBody, v08::ChatBody)> {
    let h = Hash::of(b"m");
    let media = ChatMedia {
        kind: 0,
        hash: [1; 32],
        size: 1000,
        key: [2; 32],
        mime: 0,
        width: 800,
        height: 600,
        duration_ms: 0,
        preview: vec![3; 20],
    };
    let old_media = v08::ChatMedia {
        kind: 0,
        hash: [1; 32],
        size: 1000,
        key: [2; 32],
        mime: 0,
        width: 800,
        height: 600,
        duration_ms: 0,
        preview: vec![3; 20],
    };
    vec![
        (
            ChatBody::Message(ChatMessage {
                text: "hi".into(),
                reply_to: Some(h),
                media: vec![media],
                shared_post: None,
            }),
            v08::ChatBody::Message(v08::ChatMessage {
                text: "hi".into(),
                reply_to: Some(h),
                media: vec![old_media],
                shared_post: None,
            }),
        ),
        (
            ChatBody::Reaction {
                target: h,
                emoji: "❤️".into(),
            },
            v08::ChatBody::Reaction {
                target: h,
                emoji: "❤️".into(),
            },
        ),
        (
            ChatBody::Edit {
                target: h,
                text: "fixed".into(),
            },
            v08::ChatBody::Edit {
                target: h,
                text: "fixed".into(),
            },
        ),
        (
            ChatBody::Unsend { target: h },
            v08::ChatBody::Unsend { target: h },
        ),
        (ChatBody::Nudge, v08::ChatBody::Nudge),
        (
            ChatBody::JamInvite(JamInvite {
                room: [5; 16],
                host: [6; 32],
                title: "Friday".into(),
                token: [7; 16],
            }),
            v08::ChatBody::JamInvite(v08::JamInvite {
                room: [5; 16],
                host: [6; 32],
                title: "Friday".into(),
                token: [7; 16],
            }),
        ),
        (
            ChatBody::JamEnded { room: [5; 16] },
            v08::ChatBody::JamEnded { room: [5; 16] },
        ),
        (
            ChatBody::Forwarded { target: h },
            v08::ChatBody::Forwarded { target: h },
        ),
    ]
}

#[test]
fn old_records_encode_and_decode_exactly_as_in_0_8() {
    for (now, old) in pairs() {
        let old_bytes = postcard::to_allocvec(&old).unwrap();
        assert_eq!(now.encode().unwrap(), old_bytes, "{now:?}");
        assert_eq!(ChatBody::decode(&old_bytes), Some(now.clone()));
        assert_eq!(v08::decode(&now.encode().unwrap()), Some(old));
    }
}

#[test]
fn app_records_are_skipped_quietly_by_0_8() {
    let a = Identity::generate();
    let b = Identity::generate();
    for kind in [30u8, 32, 39, 40, 44, 49] {
        let rec = ChatBody::App(AppRecord {
            kind,
            target: Hash::of(b"card"),
            data: br#"{"g":"ttt"}"#.to_vec(),
        });
        assert!(v08::decode(&rec.encode().unwrap()).is_none());
        #[derive(serde::Serialize)]
        struct ChatPlain<'a> {
            from: PublicKey,
            to: PublicKey,
            body: &'a ChatBody,
        }
        let plain = postcard::to_allocvec(&ChatPlain {
            from: a.public(),
            to: b.public(),
            body: &rec,
        })
        .unwrap();
        assert!(v08::decode_dm(&plain).is_none());
        let gplain = postcard::to_allocvec(&group::GroupChatPlain {
            from: a.public(),
            group_id: [4; 16],
            epoch: 1,
            body: rec.clone(),
        })
        .unwrap();
        assert!(v08::decode_group(&gplain).is_none());
        // This version seals and opens it like any chat body.
        let env = dm::seal_chat(&a, &b.public(), &rec).unwrap();
        assert_eq!(dm::open_chat(&b, &a.public(), &env).unwrap().body, rec);
    }
}

#[test]
fn the_card_line_reads_the_same_on_0_8() {
    // A card is an ordinary message (written for older apps) plus a card record pointing at it.
    let line = ChatBody::Message(ChatMessage {
        text: "Maya started a game of tic-tac-toe\nUpdate Hop to play".into(),
        reply_to: None,
        media: vec![],
        shared_post: None,
    });
    let old = v08::decode(&line.encode().unwrap()).expect("0.8 reads the card line");
    assert!(matches!(old, v08::ChatBody::Message(m) if m.text.starts_with("Maya started")));
}

proptest! {
    /// A mutated app record never panics 0.8's decoder or this one.
    #[test]
    fn mutated_records(flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 0..5), kind in 30u8..=49) {
        let mut enc = ChatBody::App(AppRecord { kind, target: Hash::of(b"t"), data: vec![9; 40] }).encode().unwrap();
        for (p, v) in flips {
            let i = p % enc.len();
            enc[i] = v;
        }
        // Neither decoder panics; whatever this one reads is canonical.
        let _ = v08::decode(&enc);
        if let Some(now) = ChatBody::decode(&enc) {
            prop_assert_eq!(now.encode().unwrap(), enc);
        }
    }
}
