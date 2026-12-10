//! jam: 0.4/0.5 ↔ Jam chat bodies.
//!
//! `v05` is a frozen, verbatim copy of the chat plaintexts and `ChatBody` as
//! 0.4 and 0.5 decode them (four variants). A Jam invite or "Jam ended" must
//! fail that decode quietly — `dm::open_chat` / `group::open_chat` then return
//! `None`, so an older app stores the feed message as valid but unreadable
//! content and the chain continues — and must never decode as some other body.
//! `v06` is the same with 0.6's `Nudge` (variant 4): Jam is appended after it.

use hop_proto::chat::ChatBody;
use hop_proto::jam::JamInvite;
use hop_proto::{Content, Identity, Message, PublicKey, dm, group};
use proptest::prelude::*;

mod v05 {
    use hop_proto::{MsgId, PublicKey};
    pub type MsgIdAlias = MsgId;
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
    pub enum ChatBody {
        Message(ChatMessage),
        Reaction { target: MsgId, emoji: String },
        Edit { target: MsgId, text: String },
        Unsend { target: MsgId },
    }

    /// `dm::ChatPlain` (crate-private in hop-proto).
    #[derive(Serialize, Deserialize)]
    pub struct ChatPlain {
        pub from: PublicKey,
        pub to: PublicKey,
        pub body: ChatBody,
    }

    /// `group::GroupChatPlain`.
    #[derive(Serialize, Deserialize)]
    pub struct GroupChatPlain {
        pub from: PublicKey,
        pub group_id: [u8; 16],
        pub epoch: u32,
        pub body: ChatBody,
    }

    /// What 0.5's `open_chat` does with a decrypted plaintext.
    pub fn decode_dm(plain: &[u8]) -> Option<ChatPlain> {
        let (p, rest): (ChatPlain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
        rest.is_empty().then_some(p)
    }

    pub fn decode_group(plain: &[u8]) -> Option<GroupChatPlain> {
        let (p, rest): (GroupChatPlain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
        rest.is_empty().then_some(p)
    }
}

/// 0.6 (friends): the 0.5 bodies plus `Nudge`, frozen.
mod v06 {
    use super::v05::{ChatMessage, MsgIdAlias};
    use hop_proto::PublicKey;
    use serde::{Deserialize, Serialize};

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub enum ChatBody {
        Message(ChatMessage),
        Reaction { target: MsgIdAlias, emoji: String },
        Edit { target: MsgIdAlias, text: String },
        Unsend { target: MsgIdAlias },
        Nudge,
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
}

/// The current plaintext layouts (same field order as hop-proto's private types).
#[derive(serde::Serialize)]
struct ChatPlain<'a> {
    from: PublicKey,
    to: PublicKey,
    body: &'a ChatBody,
}

fn jam_bodies() -> Vec<ChatBody> {
    vec![
        ChatBody::JamInvite(JamInvite {
            room: [1; 16],
            host: [2; 32],
            title: "\u{1F3B6}".repeat(hop_proto::jam::MAX_ROOM_TITLE_CHARS),
            token: [3; 16],
        }),
        ChatBody::JamInvite(JamInvite {
            room: [0; 16],
            host: [0; 32],
            title: "x".into(),
            token: [0; 16],
        }),
        ChatBody::JamEnded { room: [9; 16] },
    ]
}

#[test]
fn jam_bodies_are_skipped_quietly_by_0_5() {
    let a = Identity::generate();
    let b = Identity::generate();
    for body in jam_bodies() {
        let plain = postcard::to_allocvec(&ChatPlain {
            from: a.public(),
            to: b.public(),
            body: &body,
        })
        .unwrap();
        assert!(
            v05::decode_dm(&plain).is_none(),
            "0.5 must not read {body:?}"
        );
        assert!(
            v06::decode_dm(&plain).is_none(),
            "0.6 must not read {body:?}"
        );
        let gplain = postcard::to_allocvec(&group::GroupChatPlain {
            from: a.public(),
            group_id: [4; 16],
            epoch: 1,
            body: body.clone(),
        })
        .unwrap();
        assert!(v05::decode_group(&gplain).is_none());

        // This version seals and opens them like any chat body ...
        let env = dm::seal_chat(&a, &b.public(), &body).unwrap();
        assert_eq!(dm::open_chat(&b, &a.public(), &env).unwrap().body, body);
        let members = [a.public(), b.public()];
        let gp = group::GroupChatPlain {
            from: a.public(),
            group_id: [4; 16],
            epoch: 1,
            body: body.clone(),
        };
        let genv = group::seal_chat(&a, &members, &gp).unwrap();
        assert_eq!(group::open_chat(&b, &a.public(), &genv).unwrap(), gp);
        // ... inside ordinary feed messages that every version accepts.
        for c in [
            Content::Dm { envelope: env },
            Content::GroupMsg { envelope: genv },
        ] {
            let m = Message::create(&a, 1, None, 5, c.clone()).unwrap();
            assert_eq!(Message::decode(&m.raw).unwrap().content, c);
        }
    }
}

#[test]
fn jam_variants_have_their_wire_numbers() {
    // 4 is Nudge (friends); the Jam bodies are 5 and 6.
    let b = jam_bodies();
    assert_eq!(postcard::to_allocvec(&b[0]).unwrap()[0], 5);
    assert_eq!(postcard::to_allocvec(&b[2]).unwrap()[0], 6);
    assert_eq!(ChatBody::decode(&[4]), Some(ChatBody::Nudge));
    // ... and 0.6 reads its nudge the same way.
    let a = Identity::generate();
    let plain = postcard::to_allocvec(&ChatPlain {
        from: a.public(),
        to: a.public(),
        body: &ChatBody::Nudge,
    })
    .unwrap();
    assert_eq!(v06::decode_dm(&plain).unwrap().body, v06::ChatBody::Nudge);
}

#[test]
fn old_bodies_still_decode_the_same() {
    // Appending variants leaves the encoding of the old ones untouched.
    let h = hop_proto::Hash::of(b"t");
    let old = v05::ChatBody::Unsend { target: h };
    let new = ChatBody::Unsend { target: h };
    assert_eq!(
        postcard::to_allocvec(&old).unwrap(),
        postcard::to_allocvec(&new).unwrap()
    );
    let old = v05::ChatBody::Edit {
        target: h,
        text: "fixed".into(),
    };
    let bytes = postcard::to_allocvec(&old).unwrap();
    assert_eq!(
        ChatBody::decode(&bytes),
        Some(ChatBody::Edit {
            target: h,
            text: "fixed".into()
        })
    );
}

proptest! {
    /// Mutated Jam plaintexts never panic the 0.5 decoder, and never turn into a
    /// 0.5 body that the current decoder would read as something else.
    #[test]
    fn mutated_jam_plaintexts(which in 0usize..3, flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 0..4)) {
        let a = Identity::generate();
        let body = jam_bodies().remove(which);
        let mut plain = postcard::to_allocvec(&ChatPlain { from: a.public(), to: a.public(), body: &body }).unwrap();
        for (p, v) in flips {
            let i = p % plain.len();
            plain[i] = v;
        }
        if let Some(old) = v05::decode_dm(&plain) {
            let again = postcard::to_allocvec(&old.body).unwrap();
            if let Some(now) = ChatBody::decode(&again) {
                let jam = matches!(now, ChatBody::JamInvite(_) | ChatBody::JamEnded { .. });
                prop_assert!(!jam);
            }
        }
    }
}

/// `hop/jam/1` frames as a 0.6 phone decodes them (a frozen copy of 0.6's
/// `Frame`; the types inside it did not change). Everything a 0.7 phone sends
/// on a `hop/jam/1` link must encode byte for byte the same.
mod v06_frames {
    use hop_proto::jam::{ChatLine, Command, JamState, Refusal, RoomId, Token, Welcome};
    use serde::{Deserialize, Serialize};

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub enum Frame {
        Join { room: RoomId, token: Token },
        Welcome(Welcome),
        Redirect { host: [u8; 32] },
        Refused { reason: Refusal },
        State(JamState),
        Command(Command),
        Chat(ChatLine),
        Presence { members: Vec<[u8; 32]> },
        Leave,
        End,
        Ping { t_ms: i64 },
        Pong { t_ms: i64, host_ms: i64 },
    }
}

#[test]
fn jam_v1_frames_are_unchanged_and_control_is_v2_only() {
    use hop_proto::jam::{
        ChatLine, Command, Control, ControlMode, Frame, JamState, NewTrack, Welcome,
    };
    let (a, b) = ([1u8; 32], [2u8; 32]);
    let mut s = JamState::default();
    s.apply(
        &Command::Add {
            tracks: vec![NewTrack {
                video: "aaaaaaaaaaa".into(),
                title: "One".into(),
                artist: "x".into(),
                duration_ms: 1000,
            }],
            next: false,
        },
        a,
        5,
    );
    let line = ChatLine {
        id: 1,
        from: b,
        text: "hi".into(),
        ts: 3,
    };
    let pairs = vec![
        (
            Frame::Welcome(Welcome {
                room: [3; 16],
                title: "T".into(),
                host: a,
                members: vec![a, b],
                state: s.clone(),
                chat: vec![line.clone()],
            }),
            v06_frames::Frame::Welcome(Welcome {
                room: [3; 16],
                title: "T".into(),
                host: a,
                members: vec![a, b],
                state: s.clone(),
                chat: vec![line.clone()],
            }),
        ),
        (Frame::State(s.clone()), v06_frames::Frame::State(s)),
        (
            Frame::Command(Command::Pause),
            v06_frames::Frame::Command(Command::Pause),
        ),
        (Frame::Chat(line.clone()), v06_frames::Frame::Chat(line)),
        (
            Frame::Presence {
                members: vec![a, b],
            },
            v06_frames::Frame::Presence {
                members: vec![a, b],
            },
        ),
        (Frame::Leave, v06_frames::Frame::Leave),
        (Frame::End, v06_frames::Frame::End),
        (
            Frame::Pong {
                t_ms: 1,
                host_ms: 2,
            },
            v06_frames::Frame::Pong {
                t_ms: 1,
                host_ms: 2,
            },
        ),
    ];
    for (now, old) in pairs {
        let wire = now.encode().unwrap();
        assert_eq!(
            wire[4..],
            postcard::to_allocvec(&old).unwrap()[..],
            "{now:?}"
        );
    }
    // A 0.6 phone can't read a Control frame (it would drop the link), which is
    // why it only goes on hop/jam/2 links.
    let control = Frame::Control(Control {
        mode: ControlMode::HostOnly,
        allowed: vec![],
    })
    .encode()
    .unwrap();
    assert!(postcard::from_bytes::<v06_frames::Frame>(&control[4..]).is_err());
}

/// 0.6's `Command`, frozen (0.7 appended `Clear`).
mod v06_command {
    use hop_proto::jam::NewTrack;
    use serde::{Deserialize, Serialize};

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub enum Command {
        Add { tracks: Vec<NewTrack>, next: bool },
        Remove { item: u32 },
        Move { item: u32, to: u32 },
        Select { item: u32 },
        Play,
        Pause,
        Seek { position_ms: u64 },
        Next,
        Prev,
        Ended { item: u32 },
    }
}

/// A 0.7 host keeps up to 5,000 tracks; a 0.6 member only ever gets a window
/// it accepts (≤ 200 tracks, one frame), and none of the long-queue frames.
#[test]
fn long_queues_reach_0_6_phones_as_a_window() {
    use hop_proto::jam::{
        Command, Frame, JamState, MAX_ARTIST_CHARS, MAX_FRAME, MAX_QUEUE, MAX_QUEUE_V2,
        MAX_TRACK_TITLE_CHARS, NewTrack,
    };
    let big = NewTrack {
        video: "aaaaaaaaaaa".into(),
        title: "\u{1F3B6}".repeat(MAX_TRACK_TITLE_CHARS),
        artist: "\u{1F3B6}".repeat(MAX_ARTIST_CHARS),
        duration_ms: u32::MAX,
    };
    let mut s = JamState::default();
    while s.queue.len() < MAX_QUEUE_V2 {
        s.apply(
            &Command::Add {
                tracks: vec![big.clone(); MAX_QUEUE],
                next: false,
            },
            [1; 32],
            0,
        );
    }
    s.apply(&Command::Select { item: 2500 }, [1; 32], 1);
    let wire = Frame::State(s.window()).encode().unwrap();
    assert!(wire.len() - 4 <= MAX_FRAME);
    let Ok(v06_frames::Frame::State(w)) = postcard::from_bytes::<v06_frames::Frame>(&wire[4..])
    else {
        panic!("a 0.6 phone reads the window")
    };
    assert_eq!(w.queue.len(), MAX_QUEUE);
    assert!(w.validate().is_ok(), "within 0.6's limits");
    assert_eq!(w.current, Some(2500));
    // The whole queue never goes in one State.
    assert!(Frame::State(s.clone()).encode().is_err());
    // The long-queue frames and Clear are unreadable to 0.6 (and 0.7.0): hop/jam/3 only.
    for f in s.sync_frames().into_iter().take(2).chain([
        Frame::Resync,
        Frame::Applied {
            cmd: Command::Pause,
            by: [1; 32],
            at_ms: 0,
            rev: 1,
        },
    ]) {
        let wire = f.encode().unwrap();
        assert!(postcard::from_bytes::<v06_frames::Frame>(&wire[4..]).is_err());
    }
    let clear = postcard::to_allocvec(&Command::Clear).unwrap();
    assert!(postcard::from_bytes::<v06_command::Command>(&clear).is_err());
    let pause = postcard::to_allocvec(&Command::Pause).unwrap();
    assert_eq!(
        postcard::from_bytes::<v06_command::Command>(&pause).unwrap(),
        v06_command::Command::Pause
    );
}
