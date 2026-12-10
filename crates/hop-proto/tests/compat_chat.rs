//! 0.3 ↔ 0.4 chat compatibility.
//!
//! `v03` below is a frozen, verbatim copy of what 0.3.x does with a private
//! or group message it finds in a feed (`dm::open`, `group::open` and their
//! plaintext types), plus the 0.3 sync frame enum. 0.4 must:
//!
//! - keep plain text in the 0.3 body, byte-for-byte readable by 0.3;
//! - put replies, reactions, edits, unsends, media and shared posts in new
//!   envelope versions that 0.3 refuses at its version check, quietly
//!   (`None`, never a panic) — the containing feed message itself is still
//!   valid 0.1 content, so 0.3 stores and relays it and the chain continues
//!   (`compat_v01.rs` checks the outer layer);
//! - read every 0.3 message exactly as before;
//! - never send a 0.3 node a sync frame it cannot decode.

use hop_proto::chat::{ChatBody, ChatMedia, ChatMessage, MEDIA_IMAGE, MEDIA_VOICE};
use hop_proto::wire::{
    Frame, HELLO_FLAG_GROUP_RECEIPTS, HELLO_FLAG_PUB, HELLO_FLAG_RECEIPTS, HELLO_FLAG_TYPING,
};
use hop_proto::{Content, Hash, Identity, Message, dm, group};
use proptest::prelude::*;

mod v03 {
    use chacha20poly1305::ChaCha20Poly1305;
    use chacha20poly1305::aead::{Aead, KeyInit, Payload};
    use hkdf::Hkdf;
    use hop_proto::{Identity, PublicKey};
    use serde::{Deserialize, Serialize};
    use sha2::Sha256;
    use zeroize::Zeroizing;

    const MAX_DM_CHARS: usize = 2000;

    /// `Identity::x25519_secret` (crate-private), rebuilt from the seed.
    fn x25519_secret(me: &Identity) -> x25519_dalek::StaticSecret {
        let sk = ed25519_dalek::SigningKey::from_bytes(&me.seed());
        x25519_dalek::StaticSecret::from(sk.to_scalar_bytes())
    }

    fn cipher(key: &[u8; 32]) -> Option<ChaCha20Poly1305> {
        ChaCha20Poly1305::new_from_slice(key).ok()
    }

    fn nonce_from(bytes: &[u8]) -> Option<chacha20poly1305::Nonce> {
        chacha20poly1305::Nonce::try_from(bytes).ok()
    }

    pub mod dm {
        use super::*;

        const VERSION: u8 = 1;
        const SLOT: usize = 48;
        const HEADER: usize = 1 + 32 + SLOT * 2 + 12;

        #[derive(Serialize, Deserialize)]
        struct Plain {
            from: PublicKey,
            to: PublicKey,
            text: String,
        }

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
            let _ = hk.expand(b"hop/dm/1/wrap", okm.as_mut());
            okm
        }

        pub fn open(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<OpenedDm> {
            if envelope.len() < HEADER + 16 || envelope[0] != VERSION {
                return None;
            }
            let eph_pub: [u8; 32] = envelope[1..33].try_into().ok()?;
            let my_x = x25519_secret(me);
            let my_x_pub = x25519_dalek::PublicKey::from(&my_x);
            let dh = my_x.diffie_hellman(&x25519_dalek::PublicKey::from(eph_pub));
            if !dh.was_contributory() {
                return None;
            }
            let k = wrap_key(dh.as_bytes(), &eph_pub, my_x_pub.as_bytes());
            let wrap = cipher(&k)?;
            let zero = nonce_from(&[0u8; 12])?;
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
            let nonce = nonce_from(&envelope[33 + 2 * SLOT..HEADER])?;
            let aad = &envelope[..33 + 2 * SLOT];
            let plain = cipher(&ck)?
                .decrypt(
                    &nonce,
                    Payload {
                        msg: &envelope[HEADER..],
                        aad,
                    },
                )
                .ok()?;
            let plain = Zeroizing::new(plain);
            let (p, rest): (Plain, &[u8]) = postcard::take_from_bytes(&plain).ok()?;
            if !rest.is_empty() || p.from != *author || p.text.chars().count() > MAX_DM_CHARS {
                return None;
            }
            let me_pk = me.public();
            if p.to != me_pk && p.from != me_pk {
                return None;
            }
            Some(OpenedDm {
                from: p.from,
                to: p.to,
                text: p.text,
            })
        }
    }

    pub mod group {
        use super::*;

        const VERSION: u8 = 1;
        const SLOT: usize = 48;
        pub const MAX_GROUP_MEMBERS: usize = 32;

        #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
        pub enum GroupBody {
            Text(String),
            Create {
                name: String,
                salt: [u8; 16],
                members: Vec<PublicKey>,
            },
            AddMembers(Vec<PublicKey>),
            RemoveMembers(Vec<PublicKey>),
            Rename(String),
            Leave,
        }

        #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
        pub struct GroupPlain {
            pub from: PublicKey,
            pub group_id: [u8; 16],
            pub epoch: u32,
            pub body: GroupBody,
        }

        fn wrap_key(dh: &[u8; 32], eph_pub: &[u8; 32], party_x: &[u8; 32]) -> Zeroizing<[u8; 32]> {
            let mut salt = [0u8; 64];
            salt[..32].copy_from_slice(eph_pub);
            salt[32..].copy_from_slice(party_x);
            let hk = Hkdf::<Sha256>::new(Some(&salt), dh);
            let mut okm = Zeroizing::new([0u8; 32]);
            let _ = hk.expand(b"hop/group/1/wrap", okm.as_mut());
            okm
        }

        /// 0.3 also ran `GroupPlain::validate` after decoding; the frozen copy
        /// only needs to show that decoding never gets that far for 0.4 bodies.
        pub fn open(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<GroupPlain> {
            if envelope.len() < 2 + 32 || envelope[0] != VERSION {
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
            let my_x = x25519_secret(me);
            let my_x_pub = x25519_dalek::PublicKey::from(&my_x);
            let dh = my_x.diffie_hellman(&x25519_dalek::PublicKey::from(eph_pub));
            if !dh.was_contributory() {
                return None;
            }
            let k = wrap_key(dh.as_bytes(), &eph_pub, my_x_pub.as_bytes());
            let wrap = cipher(&k)?;
            let zero = nonce_from(&[0u8; 12])?;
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
            let nonce = nonce_from(&envelope[header_len..header_len + 12])?;
            let plain = cipher(&ck)?
                .decrypt(
                    &nonce,
                    Payload {
                        msg: &envelope[header_len + 12..],
                        aad: &envelope[..header_len],
                    },
                )
                .ok()?;
            let plain = Zeroizing::new(plain);
            let (p, rest): (GroupPlain, &[u8]) = postcard::take_from_bytes(&plain).ok()?;
            if !rest.is_empty() || p.from != *author {
                return None;
            }
            Some(p)
        }
    }

    /// The 0.3 sync frame enum.
    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub enum Frame {
        Hello {
            version: u16,
            heads: Vec<(PublicKey, u64)>,
            flags: u32,
        },
        Messages(Vec<Vec<u8>>),
        Done {
            round: u32,
        },
        Push(Vec<u8>),
        AcceptInvite {
            nonce: [u8; 16],
        },
        InviteAccepted {
            nonce: [u8; 16],
        },
        DmNotify(Vec<u8>),
    }
}

fn media(kind: u8) -> ChatMedia {
    ChatMedia {
        kind,
        hash: [4; 32],
        size: 150_000,
        key: [5; 32],
        mime: 0,
        width: if kind == MEDIA_IMAGE { 1280 } else { 0 },
        height: if kind == MEDIA_IMAGE { 960 } else { 0 },
        duration_ms: if kind == MEDIA_VOICE { 59_000 } else { 0 },
        preview: vec![6; if kind == MEDIA_IMAGE { 1200 } else { 64 }],
    }
}

/// One of every 0.4 chat body, at the limits.
fn bodies() -> Vec<ChatBody> {
    let author = Identity::generate();
    let post = Message::create(
        &author,
        7,
        Some(Hash::of(b"p")),
        9,
        Content::post("x".repeat(500), None, None, None),
    )
    .unwrap();
    let h = Hash::of(b"target");
    vec![
        ChatBody::Message(ChatMessage {
            text: "€".repeat(1500),
            reply_to: Some(h),
            media: vec![],
            shared_post: None,
        }),
        ChatBody::Message(ChatMessage {
            text: "look".into(),
            reply_to: None,
            media: vec![media(MEDIA_IMAGE), media(MEDIA_IMAGE)],
            shared_post: None,
        }),
        ChatBody::Message(ChatMessage {
            text: String::new(),
            reply_to: Some(h),
            media: vec![media(MEDIA_VOICE)],
            shared_post: None,
        }),
        ChatBody::Message(ChatMessage {
            text: "read this".into(),
            reply_to: None,
            media: vec![],
            shared_post: Some(post.raw),
        }),
        ChatBody::Reaction {
            target: h,
            emoji: "\u{1F602}".into(),
        },
        ChatBody::Reaction {
            target: h,
            emoji: String::new(),
        },
        ChatBody::Edit {
            target: h,
            text: "edited".into(),
        },
        ChatBody::Unsend { target: h },
        ChatBody::Nudge,
    ]
}

/// The chat body as 0.4 and 0.5 decode it (frozen, verbatim): no `Nudge`.
mod v05 {
    use hop_proto::chat::ChatMessage;
    use hop_proto::{MsgId, PublicKey};
    use serde::{Deserialize, Serialize};

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub enum ChatBody {
        Message(ChatMessage),
        Reaction { target: MsgId, emoji: String },
        Edit { target: MsgId, text: String },
        Unsend { target: MsgId },
    }

    /// The version-3 DM plaintext of 0.4/0.5.
    #[derive(Serialize, Deserialize)]
    pub struct ChatPlain {
        pub from: PublicKey,
        pub to: PublicKey,
        pub body: ChatBody,
    }
}

#[derive(serde::Serialize)]
struct ChatPlainNow<'a> {
    from: hop_proto::PublicKey,
    to: hop_proto::PublicKey,
    body: &'a ChatBody,
}

#[test]
fn nudges_are_skipped_quietly_by_04_and_05() {
    let a = Identity::generate().public();
    let b = Identity::generate().public();
    for body in bodies() {
        let plain = postcard::to_allocvec(&ChatPlainNow {
            from: a,
            to: b,
            body: &body,
        })
        .unwrap();
        // What 0.4/0.5 `dm::open_any` does with the decrypted plaintext.
        let old = postcard::take_from_bytes::<v05::ChatPlain>(&plain);
        match body {
            // Unknown variant: an error (the message is skipped), never a panic.
            ChatBody::Nudge => assert!(old.is_err()),
            // Everything else decodes to the same bytes.
            _ => {
                let (p, rest) = old.expect("0.5 reads every older body");
                assert!(rest.is_empty());
                assert_eq!(
                    postcard::to_allocvec(&p.body).unwrap(),
                    body.encode().unwrap()
                );
            }
        }
    }
}

#[test]
fn plain_text_dms_are_byte_compatible_with_03() {
    let a = Identity::generate();
    let b = Identity::generate();
    for text in ["hi", "€ and emoji \u{1F600}", &"x".repeat(2000)] {
        let env = dm::seal(&a, &b.public(), text).unwrap();
        let old = v03::dm::open(&b, &a.public(), &env).expect("0.3 reads 0.4 plain text");
        assert_eq!(old.text, text);
        assert_eq!((old.from, old.to), (a.public(), b.public()));
        // The sender's own copy too.
        assert_eq!(v03::dm::open(&a, &a.public(), &env).unwrap().text, text);
        // And 0.4 reads it as text, not as a chat body.
        assert!(matches!(
            dm::open_any(&b, &a.public(), &env),
            Some(dm::Opened::Text(_))
        ));
    }
}

#[test]
fn plain_text_group_messages_are_compatible_with_03() {
    let a = Identity::generate();
    let b = Identity::generate();
    let gid = group::group_id(&a.public(), &[2; 16]);
    let p = group::GroupPlain {
        from: a.public(),
        group_id: gid,
        epoch: 1,
        body: group::GroupBody::Text("hello group".into()),
    };
    let env = group::seal(&a, &[a.public(), b.public()], &p).unwrap();
    let old = v03::group::open(&b, &a.public(), &env).expect("0.3 reads 0.4 group text");
    assert_eq!(old.body, v03::group::GroupBody::Text("hello group".into()));
    assert_eq!(old.group_id, gid);
}

#[test]
fn every_04_chat_body_is_skipped_quietly_by_03() {
    let a = Identity::generate();
    let b = Identity::generate();
    let gid = group::group_id(&a.public(), &[2; 16]);
    let members: Vec<_> = std::iter::once(a.public())
        .chain((0..30).map(|_| Identity::generate().public()))
        .chain(std::iter::once(b.public()))
        .take(32)
        .collect();
    let mut prev = None;
    for (i, body) in bodies().into_iter().enumerate() {
        // Private message.
        let env = dm::seal_chat(&a, &b.public(), &body).unwrap();
        assert!(v03::dm::open(&b, &a.public(), &env).is_none());
        assert!(v03::dm::open(&a, &a.public(), &env).is_none());
        assert_eq!(dm::open_chat(&b, &a.public(), &env).unwrap().body, body);
        // Group message, to a full group (largest envelope).
        let gp = group::GroupChatPlain {
            from: a.public(),
            group_id: gid,
            epoch: 0,
            body: body.clone(),
        };
        let genv = match group::seal_chat(&a, &members, &gp) {
            Ok(e) => e,
            // A long shared post may not fit 32 slots; it must then be refused, not truncated.
            Err(hop_proto::ProtoError::TooLarge) => continue,
            Err(e) => panic!("{e}"),
        };
        assert!(v03::group::open(&b, &a.public(), &genv).is_none());
        assert_eq!(group::open_chat(&b, &a.public(), &genv).unwrap(), gp);
        // Both ride in ordinary feed messages that chain normally.
        for c in [
            Content::Dm {
                envelope: env.clone(),
            },
            Content::GroupMsg { envelope: genv },
        ] {
            let seq = prev.map(|(s, _)| s + 1).unwrap_or(1);
            let m = Message::create(&a, seq, prev.map(|(_, id)| id), i as i64, c.clone()).unwrap();
            let back = Message::decode(&m.raw).unwrap();
            assert_eq!(back.content, c);
            prev = Some((seq, m.id));
        }
    }
}

#[test]
fn chat_envelopes_never_open_as_0_3_text_whatever_the_body() {
    // Even a chat body that happens to encode like a 0.3 `Plain` is refused
    // by 0.3: the version byte, not the body, keeps them apart.
    let a = Identity::generate();
    let b = Identity::generate();
    let env = dm::seal_chat(
        &a,
        &b.public(),
        &ChatBody::Message(ChatMessage {
            text: "x".into(),
            reply_to: None,
            media: vec![],
            shared_post: None,
        }),
    )
    .unwrap();
    assert_eq!(env[0], dm::VERSION_CHAT);
    assert_ne!(env[0], hop_proto::message::EXT_TAG);
    assert!(v03::dm::open(&b, &a.public(), &env).is_none());
}

#[test]
fn hello_flags_and_seen_frames() {
    // 0.3 decodes a 0.4 Hello (it ignores unknown flag bits) ...
    let pk = Identity::generate().public();
    let hello = Frame::Hello {
        version: 1,
        heads: vec![(pk, 3)],
        flags: HELLO_FLAG_PUB | HELLO_FLAG_RECEIPTS,
    };
    let enc = hello.encode().unwrap();
    let old: v03::Frame = postcard::from_bytes(&enc[4..]).unwrap();
    assert!(matches!(old, v03::Frame::Hello { flags, .. } if flags & 1 == 1));
    // ... but cannot decode `Seen`, which is why it is only sent to peers
    // whose Hello sets HELLO_FLAG_RECEIPTS.
    let seen = Frame::Seen { seq: 5 }.encode().unwrap();
    assert!(postcard::from_bytes::<v03::Frame>(&seen[4..]).is_err());
    // Every 0.3 frame decodes identically on 0.4.
    let olds = vec![
        v03::Frame::Hello {
            version: 1,
            heads: vec![(pk, 1)],
            flags: 1,
        },
        v03::Frame::Messages(vec![vec![1, 2]]),
        v03::Frame::Done { round: 3 },
        v03::Frame::Push(vec![9]),
        v03::Frame::AcceptInvite { nonce: [1; 16] },
        v03::Frame::InviteAccepted { nonce: [2; 16] },
        v03::Frame::DmNotify(vec![3]),
    ];
    for f in olds {
        let bytes = postcard::to_allocvec(&f).unwrap();
        let new = Frame::decode(&bytes).unwrap();
        assert_eq!(postcard::to_allocvec(&new).unwrap(), bytes);
    }
}

/// The 0.4/0.5 sync frame enum (0.3's plus `Seen`), frozen.
mod v05_net {
    use hop_proto::PublicKey;
    use serde::{Deserialize, Serialize};

    #[derive(Debug, Serialize, Deserialize)]
    pub enum Frame {
        Hello {
            version: u16,
            heads: Vec<(PublicKey, u64)>,
            flags: u32,
        },
        Messages(Vec<Vec<u8>>),
        Done {
            round: u32,
        },
        Push(Vec<u8>),
        AcceptInvite {
            nonce: [u8; 16],
        },
        InviteAccepted {
            nonce: [u8; 16],
        },
        DmNotify(Vec<u8>),
        Seen {
            seq: u64,
        },
    }
}

#[test]
fn group_receipts_are_gated_for_05() {
    // 0.5 decodes a 0.6 Hello and keeps the bits it knows ...
    let hello = Frame::Hello {
        version: 1,
        heads: vec![],
        flags: HELLO_FLAG_RECEIPTS | HELLO_FLAG_GROUP_RECEIPTS,
    };
    let enc = hello.encode().unwrap();
    let old: v05_net::Frame = postcard::from_bytes(&enc[4..]).unwrap();
    assert!(matches!(old, v05_net::Frame::Hello { flags, .. } if flags & HELLO_FLAG_RECEIPTS != 0));
    // ... and still reads `Seen` ...
    let seen = Frame::Seen { seq: 5 }.encode().unwrap();
    assert!(matches!(
        postcard::from_bytes::<v05_net::Frame>(&seen[4..]).unwrap(),
        v05_net::Frame::Seen { seq: 5 }
    ));
    // ... but not `SeenGroup`: it only goes to peers whose Hello sets
    // HELLO_FLAG_GROUP_RECEIPTS.
    let g = Frame::SeenGroup {
        group: [1; 16],
        seq: 5,
    }
    .encode()
    .unwrap();
    assert!(postcard::from_bytes::<v05_net::Frame>(&g[4..]).is_err());
}

#[test]
fn old_messages_read_the_same_on_04() {
    let a = Identity::generate();
    let b = Identity::generate();
    let env = dm::seal(&a, &b.public(), "from 0.3").unwrap();
    assert_eq!(dm::open(&b, &a.public(), &env).unwrap().text, "from 0.3");
    assert!(dm::open_chat(&b, &a.public(), &env).is_none());
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(400))]

    /// Mutated 0.4 envelopes never panic either decoder, and 0.3 never reads them.
    #[test]
    fn mutated_chat_envelopes(which in 0usize..9, flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 0..4)) {
        let a = Identity::generate();
        let b = Identity::generate();
        let body = bodies().remove(which);
        let mut env = dm::seal_chat(&a, &b.public(), &body).unwrap();
        for (p, v) in flips {
            let i = p % env.len();
            env[i] = v;
        }
        let _ = dm::open_any(&b, &a.public(), &env);
        if env[0] != 1 {
            prop_assert!(v03::dm::open(&b, &a.public(), &env).is_none());
        }
    }
}

/// 0.6 group management bodies (roles, info, settings, welcomes) are appended
/// variants of the version-1 body. 0.3-0.5 apps decode the plaintext with
/// the frozen enum above, fail on the unknown variant and get `None`: the
/// message is skipped quietly (the containing feed message is still valid,
/// stored and relayed), while 0.5 bodies sent by 0.6 read exactly as before.
#[test]
fn group_management_bodies_are_skipped_quietly_by_05() {
    use hop_proto::group::{GroupBody, GroupPlain, GroupSettings, GroupSnapshot};
    let a = Identity::generate();
    let b = Identity::generate();
    let salt = [3; 16];
    let gid = group::group_id(&a.public(), &salt);
    let photo = media(MEDIA_IMAGE);
    let new_bodies = vec![
        GroupBody::Promote(vec![b.public()]),
        GroupBody::Demote(vec![b.public()]),
        GroupBody::TransferOwnership(b.public()),
        GroupBody::SetDescription("Plot 4".into()),
        GroupBody::SetPhoto(Some(photo.clone())),
        GroupBody::SetPhoto(None),
        GroupBody::SetSettings(GroupSettings {
            members_can_add: true,
            members_can_edit: true,
            admins_only_send: true,
        }),
        GroupBody::Welcome(Box::new(GroupSnapshot {
            founder: a.public(),
            salt,
            name: "Allotment".into(),
            members: vec![a.public()],
            owner: a.public(),
            admins: vec![],
            description: String::new(),
            photo: Some(photo),
            settings: GroupSettings::default(),
            epoch: 1,
        })),
    ];
    for body in new_bodies {
        let p = GroupPlain {
            from: a.public(),
            group_id: gid,
            epoch: 1,
            body,
        };
        let env = group::seal(&a, &[a.public(), b.public()], &p).unwrap();
        assert_eq!(group::open(&b, &a.public(), &env), Some(p.clone()));
        assert!(v03::group::open(&b, &a.public(), &env).is_none(), "{p:?}");
        // The outer message is ordinary group content, valid for every version.
        let m = Message::create(&a, 1, None, 1, Content::GroupMsg { envelope: env }).unwrap();
        assert!(Message::decode(&m.raw).is_ok());
    }
    let old = GroupPlain {
        from: a.public(),
        group_id: gid,
        epoch: 1,
        body: GroupBody::AddMembers(vec![b.public()]),
    };
    let env = group::seal(&a, &[a.public(), b.public()], &old).unwrap();
    assert_eq!(
        v03::group::open(&b, &a.public(), &env).unwrap().body,
        v03::group::GroupBody::AddMembers(vec![b.public()])
    );
}

/// The 0.6 sync frame enum (0.5's plus `SeenGroup`), frozen.
mod v06_net {
    use hop_proto::PublicKey;
    use serde::{Deserialize, Serialize};

    #[derive(Debug, PartialEq, Serialize, Deserialize)]
    pub enum Frame {
        Hello {
            version: u16,
            heads: Vec<(PublicKey, u64)>,
            flags: u32,
        },
        Messages(Vec<Vec<u8>>),
        Done {
            round: u32,
        },
        Push(Vec<u8>),
        AcceptInvite {
            nonce: [u8; 16],
        },
        InviteAccepted {
            nonce: [u8; 16],
        },
        DmNotify(Vec<u8>),
        Seen {
            seq: u64,
        },
        SeenGroup {
            group: [u8; 16],
            seq: u64,
        },
    }
}

#[test]
fn typing_is_gated_for_06() {
    // 0.6 decodes a 0.7 Hello and keeps the bits it knows ...
    let hello = Frame::Hello {
        version: 1,
        heads: vec![],
        flags: HELLO_FLAG_RECEIPTS | HELLO_FLAG_GROUP_RECEIPTS | HELLO_FLAG_TYPING,
    };
    let enc = hello.encode().unwrap();
    let old: v06_net::Frame = postcard::from_bytes(&enc[4..]).unwrap();
    assert!(matches!(old, v06_net::Frame::Hello { flags, .. }
        if flags & HELLO_FLAG_GROUP_RECEIPTS != 0));
    // ... every 0.6 frame encodes the same on 0.7 ...
    let g = Frame::SeenGroup {
        group: [1; 16],
        seq: 5,
    }
    .encode()
    .unwrap();
    assert_eq!(
        postcard::from_bytes::<v06_net::Frame>(&g[4..]).unwrap(),
        v06_net::Frame::SeenGroup {
            group: [1; 16],
            seq: 5
        }
    );
    // ... but `Typing` does not decode there: it only goes to peers whose
    // Hello sets HELLO_FLAG_TYPING.
    for t in [
        Frame::Typing { group: None },
        Frame::Typing {
            group: Some([2; 16]),
        },
    ] {
        let enc = t.encode().unwrap();
        assert!(postcard::from_bytes::<v06_net::Frame>(&enc[4..]).is_err());
        assert!(postcard::from_bytes::<v05_net::Frame>(&enc[4..]).is_err());
    }
}
