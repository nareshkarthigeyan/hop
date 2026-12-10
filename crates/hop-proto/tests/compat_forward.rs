//! chat: 0.6 ↔ forwarded messages.
//!
//! A forward is two chat bodies: the message itself (an ordinary `Message`,
//! or 0.3 plain text) and a `Forwarded { target }` label (variant 7). `v06`
//! is a frozen copy of `ChatBody` as 0.6.0 decodes it (with Jam, seven
//! variants): the label must fail that decode quietly, so a 0.6 app shows the
//! forwarded message without the label and never as some other body.

use hop_proto::chat::{ChatBody, ChatMessage};
use hop_proto::{Hash, Identity, PublicKey, dm, group};
use proptest::prelude::*;

mod v06 {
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
    }

    #[derive(Serialize, Deserialize)]
    pub struct ChatPlain {
        pub from: PublicKey,
        pub to: PublicKey,
        pub body: ChatBody,
    }

    #[derive(Serialize, Deserialize)]
    pub struct GroupChatPlain {
        pub from: PublicKey,
        pub group_id: [u8; 16],
        pub epoch: u32,
        pub body: ChatBody,
    }

    pub fn decode_dm(plain: &[u8]) -> Option<ChatPlain> {
        let (p, rest): (ChatPlain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
        rest.is_empty().then_some(p)
    }

    pub fn decode_group(plain: &[u8]) -> Option<GroupChatPlain> {
        let (p, rest): (GroupChatPlain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
        rest.is_empty().then_some(p)
    }
}

#[derive(serde::Serialize)]
struct ChatPlain<'a> {
    from: PublicKey,
    to: PublicKey,
    body: &'a ChatBody,
}

#[test]
fn the_label_is_variant_7_and_0_6_skips_it() {
    let a = Identity::generate();
    let b = Identity::generate();
    let label = ChatBody::Forwarded {
        target: Hash::of(b"m"),
    };
    assert_eq!(label.encode().unwrap()[0], 7);
    let plain = postcard::to_allocvec(&ChatPlain {
        from: a.public(),
        to: b.public(),
        body: &label,
    })
    .unwrap();
    assert!(v06::decode_dm(&plain).is_none());
    let gplain = postcard::to_allocvec(&group::GroupChatPlain {
        from: a.public(),
        group_id: [4; 16],
        epoch: 1,
        body: label.clone(),
    })
    .unwrap();
    assert!(v06::decode_group(&gplain).is_none());
    // This version seals and opens it like any chat body.
    let env = dm::seal_chat(&a, &b.public(), &label).unwrap();
    assert_eq!(dm::open_chat(&b, &a.public(), &env).unwrap().body, label);
}

#[test]
fn the_forwarded_message_itself_reads_the_same_on_0_6() {
    let a = Identity::generate();
    let body = ChatBody::Message(ChatMessage {
        text: "look at this".into(),
        reply_to: None,
        media: vec![],
        shared_post: None,
    });
    let plain = postcard::to_allocvec(&ChatPlain {
        from: a.public(),
        to: a.public(),
        body: &body,
    })
    .unwrap();
    let old = v06::decode_dm(&plain).expect("0.6 reads a forwarded message");
    assert_eq!(
        old.body,
        v06::ChatBody::Message(v06::ChatMessage {
            text: "look at this".into(),
            reply_to: None,
            media: vec![],
            shared_post: None,
        })
    );
}

proptest! {
    /// A mutated label never panics the 0.6 decoder and never becomes a 0.6
    /// body that this version reads as a label.
    #[test]
    fn mutated_labels(flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 0..4)) {
        let a = Identity::generate();
        let label = ChatBody::Forwarded { target: Hash::of(b"m") };
        let mut plain = postcard::to_allocvec(&ChatPlain { from: a.public(), to: a.public(), body: &label }).unwrap();
        for (p, v) in flips {
            let i = p % plain.len();
            plain[i] = v;
        }
        if let Some(old) = v06::decode_dm(&plain) {
            let again = postcard::to_allocvec(&old.body).unwrap();
            if let Some(now) = ChatBody::decode(&again) {
                let label = matches!(now, ChatBody::Forwarded { .. });
                prop_assert!(!label);
            }
        }
    }
}
