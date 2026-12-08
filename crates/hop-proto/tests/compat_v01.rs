//! 0.1 ↔ 0.2 compatibility.
//!
//! `v01` below is a frozen, verbatim copy of the 0.1 message decoder
//! (content enum, wire struct, limits, canonicity and signature checks) as
//! shipped in 0.1. Every message a 0.2 node can publish must be accepted by
//! it, and both versions must accept exactly the same byte strings —
//! otherwise a feed would stall on one side of a mixed network.

use hop_proto::message::{AvatarField, EXT_TAG, ImageMeta, MAX_ENVELOPE_BYTES, MIME_WEBP};
use hop_proto::{Content, Hash, Identity, Message, group};
use proptest::prelude::*;

mod v01 {
    use hop_proto::keys::{Hash, MsgId, PublicKey, Signature};
    use serde::{Deserialize, Serialize};

    pub const MESSAGE_VERSION: u8 = 1;
    pub const MAX_MESSAGE_SIZE: usize = 16 * 1024;
    pub const MAX_POST_CHARS: usize = 500;
    pub const MAX_DISPLAY_NAME_CHARS: usize = 50;
    pub const MAX_BIO_CHARS: usize = 300;
    pub const MAX_ENVELOPE_BYTES: usize = 12 * 1024;
    const SIG_DOMAIN: &[u8] = b"hop/msg/1";

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub enum Content {
        Post {
            text: String,
            reply_to: Option<MsgId>,
            root: Option<MsgId>,
            quote: Option<MsgId>,
        },
        Like {
            target: MsgId,
        },
        Unlike {
            target: MsgId,
        },
        Repost {
            target: MsgId,
        },
        Delete {
            target: MsgId,
        },
        Follow {
            feed: PublicKey,
        },
        Unfollow {
            feed: PublicKey,
        },
        Block {
            feed: PublicKey,
        },
        Unblock {
            feed: PublicKey,
        },
        Profile {
            display_name: Option<String>,
            bio: Option<String>,
            is_pub: bool,
        },
        Dm {
            envelope: Vec<u8>,
        },
        Invite {
            nonce: [u8; 16],
        },
    }

    impl Content {
        pub fn validate(&self) -> Result<(), String> {
            fn chars(s: &str) -> usize {
                s.chars().count()
            }
            fn bad_chars(s: &str) -> bool {
                s.chars()
                    .any(|c| (c.is_control() && c != '\n' && c != '\t') || c == '\u{FEFF}')
            }
            match self {
                Content::Post {
                    text,
                    reply_to,
                    root,
                    quote,
                } => {
                    if chars(text) > MAX_POST_CHARS {
                        return Err("post too long".into());
                    }
                    if text.trim().is_empty() && quote.is_none() {
                        return Err("empty post".into());
                    }
                    if bad_chars(text) {
                        return Err("control characters in post".into());
                    }
                    if root.is_some() && reply_to.is_none() {
                        return Err("root without reply_to".into());
                    }
                    Ok(())
                }
                Content::Profile {
                    display_name, bio, ..
                } => {
                    if let Some(n) = display_name
                        && (chars(n) > MAX_DISPLAY_NAME_CHARS || n.contains('\n') || bad_chars(n))
                    {
                        return Err("bad display name".into());
                    }
                    if let Some(b) = bio
                        && (chars(b) > MAX_BIO_CHARS || bad_chars(b))
                    {
                        return Err("bad bio".into());
                    }
                    Ok(())
                }
                Content::Dm { envelope } => {
                    if envelope.len() > MAX_ENVELOPE_BYTES || envelope.is_empty() {
                        return Err("bad envelope size".into());
                    }
                    Ok(())
                }
                _ => Ok(()),
            }
        }
    }

    #[derive(Serialize)]
    struct UnsignedRef<'a> {
        version: u8,
        author: &'a PublicKey,
        seq: u64,
        prev: &'a Option<Hash>,
        ts: i64,
        content: &'a Content,
    }

    #[derive(Deserialize)]
    struct WireOwned {
        version: u8,
        author: PublicKey,
        seq: u64,
        prev: Option<Hash>,
        ts: i64,
        content: Content,
        sig: Signature,
    }

    #[derive(Debug)]
    pub struct Message {
        pub author: PublicKey,
        pub seq: u64,
        pub content: Content,
        pub id: Hash,
    }

    pub fn encode_unsigned(
        author: &PublicKey,
        seq: u64,
        prev: &Option<Hash>,
        ts: i64,
        content: &Content,
    ) -> Vec<u8> {
        postcard::to_allocvec(&UnsignedRef {
            version: MESSAGE_VERSION,
            author,
            seq,
            prev,
            ts,
            content,
        })
        .unwrap()
    }

    pub fn signing_input(unsigned: &[u8]) -> Vec<u8> {
        let mut v = SIG_DOMAIN.to_vec();
        v.extend_from_slice(unsigned);
        v
    }

    pub fn decode(raw: &[u8]) -> Result<Message, String> {
        if raw.len() > MAX_MESSAGE_SIZE {
            return Err("too large".into());
        }
        if raw.len() < 64 + 1 + 32 {
            return Err("message too short".into());
        }
        let (w, rest): (WireOwned, &[u8]) =
            postcard::take_from_bytes(raw).map_err(|e| e.to_string())?;
        if !rest.is_empty() {
            return Err("trailing bytes".into());
        }
        if w.version != MESSAGE_VERSION {
            return Err("version".into());
        }
        if w.seq == 0 || (w.seq == 1) != w.prev.is_none() {
            return Err("seq/prev mismatch".into());
        }
        w.content.validate()?;
        let unsigned = encode_unsigned(&w.author, w.seq, &w.prev, w.ts, &w.content);
        if unsigned.len() + 64 != raw.len() || unsigned[..] != raw[..unsigned.len()] {
            return Err("non-canonical encoding".into());
        }
        w.author
            .verify(&signing_input(&unsigned), &w.sig)
            .map_err(|e| e.to_string())?;
        Ok(Message {
            author: w.author,
            seq: w.seq,
            content: w.content,
            id: Hash::of(raw),
        })
    }
}

fn webp(n: usize) -> Vec<u8> {
    let mut v = b"RIFF\0\0\0\0WEBPVP8 ".to_vec();
    v.resize(n, 7);
    v
}

fn image(i: u8) -> ImageMeta {
    ImageMeta {
        hash: [i; 32],
        size: 150_000,
        width: 1280,
        height: 960,
        mime: MIME_WEBP,
        preview: vec![i; 1200],
    }
}

/// One of every kind of content a 0.2 node can publish.
fn v02_contents() -> Vec<Content> {
    let me = Identity::generate();
    let others: Vec<_> = (0..31).map(|_| Identity::generate().public()).collect();
    let mut members = vec![me.public()];
    members.extend(others.iter().copied());
    let gid = group::group_id(&me.public(), &[3; 16]);
    let create = group::GroupPlain {
        from: me.public(),
        group_id: gid,
        epoch: 0,
        body: group::GroupBody::Create {
            name: "Weekend hikers".into(),
            salt: [3; 16],
            members: others.clone(),
        },
    };
    let text = group::GroupPlain {
        from: me.public(),
        group_id: gid,
        epoch: 0,
        body: group::GroupBody::Text("€".repeat(group::MAX_GROUP_TEXT_CHARS)),
    };
    let h = Hash::of(b"parent");
    vec![
        Content::Post {
            text: "four pictures".into(),
            reply_to: Some(h),
            root: Some(h),
            quote: Some(h),
            images: (0..4).map(image).collect(),
        },
        Content::Post {
            text: String::new(),
            reply_to: None,
            root: None,
            quote: None,
            images: vec![image(9)],
        },
        Content::Profile {
            display_name: Some("Maya".into()),
            bio: Some("hi".into()),
            is_pub: false,
            avatar: Some(AvatarField::Set(webp(4096))),
        },
        Content::Profile {
            display_name: None,
            bio: None,
            is_pub: false,
            avatar: Some(AvatarField::Clear),
        },
        Content::GroupMsg {
            envelope: group::seal(&me, &members, &create).unwrap(),
        },
        Content::GroupMsg {
            envelope: group::seal(&me, &members, &text).unwrap(),
        },
    ]
}

#[test]
fn every_v02_message_is_accepted_by_v01_as_opaque_content() {
    let id = Identity::generate();
    let mut prev = None;
    for (i, c) in v02_contents().into_iter().enumerate() {
        let m = Message::create(&id, i as u64 + 1, prev, 1_000 + i as i64, c.clone()).unwrap();
        assert!(m.raw.len() <= v01::MAX_MESSAGE_SIZE);
        let old = v01::decode(&m.raw).unwrap_or_else(|e| panic!("0.1 rejects {c:?}: {e}"));
        assert_eq!(old.id, m.id, "same id on both versions");
        assert_eq!(old.seq, m.seq);
        assert_eq!(old.author, id.public());
        match &old.content {
            v01::Content::Dm { envelope } => {
                assert_eq!(envelope[0], EXT_TAG);
                assert!(envelope.len() <= MAX_ENVELOPE_BYTES);
            }
            other => panic!("expected opaque Dm on 0.1, got {other:?}"),
        }
        // And 0.2 reads it back as the rich content.
        assert_eq!(Message::decode(&m.raw).unwrap().content, c);
        prev = Some(m.id);
    }
}

#[test]
fn v01_messages_decode_identically_on_v02() {
    let id = Identity::generate();
    let other = Identity::generate().public();
    let h = Hash::of(b"x");
    let old = vec![
        v01::Content::Post {
            text: "plain".into(),
            reply_to: Some(h),
            root: None,
            quote: None,
        },
        v01::Content::Like { target: h },
        v01::Content::Follow { feed: other },
        v01::Content::Profile {
            display_name: Some("Old".into()),
            bio: None,
            is_pub: true,
        },
        v01::Content::Dm {
            envelope: hop_proto::dm::seal(&id, &other, "hello").unwrap(),
        },
        v01::Content::Invite { nonce: [1; 16] },
    ];
    let mut prev = None;
    for (i, c) in old.into_iter().enumerate() {
        let seq = i as u64 + 1;
        let unsigned = v01::encode_unsigned(&id.public(), seq, &prev, 77, &c);
        let sig = id.sign(&v01::signing_input(&unsigned));
        let mut raw = unsigned;
        raw.extend_from_slice(&sig.0);
        let new = Message::decode(&raw).expect("0.2 accepts 0.1 messages");
        // Re-creating the same content on 0.2 yields byte-identical messages.
        let again = Message::create(&id, seq, prev, 77, new.content.clone()).unwrap();
        assert_eq!(again.raw, raw);
        prev = Some(new.id);
    }
}

#[test]
fn unknown_or_malformed_extensions_stay_opaque_on_v02() {
    let id = Identity::generate();
    // A future (0.3) extension variant, a truncated one, and a non-canonical
    // one (post without images): 0.1 accepts all three, so 0.2 must too.
    let samples = vec![
        vec![EXT_TAG, 0x7f, 1, 2, 3],
        vec![EXT_TAG, 0x00],
        {
            let mut v = vec![EXT_TAG, 0x00, 1, b'a', 0, 0, 0, 0];
            v.push(0);
            v
        },
        vec![EXT_TAG],
    ];
    for (i, env) in samples.into_iter().enumerate() {
        let c = v01::Content::Dm {
            envelope: env.clone(),
        };
        let seq = 1;
        let unsigned = v01::encode_unsigned(&id.public(), seq, &None, i as i64, &c);
        let sig = id.sign(&v01::signing_input(&unsigned));
        let mut raw = unsigned;
        raw.extend_from_slice(&sig.0);
        assert!(v01::decode(&raw).is_ok());
        let m = Message::decode(&raw).expect("0.2 accepts what 0.1 accepts");
        assert_eq!(m.content, Content::Dm { envelope: env });
    }
    // 0.2 refuses to *publish* a DM envelope that looks like an extension.
    let fake = Content::Dm {
        envelope: vec![EXT_TAG, 0x7f],
    };
    assert!(Message::create(&id, 1, None, 1, fake).is_ok());
    let rich = Message::create(&id, 1, None, 1, v02_contents().remove(1)).unwrap();
    let real_ext = match v01::decode(&rich.raw).unwrap().content {
        v01::Content::Dm { envelope } => envelope,
        other => panic!("{other:?}"),
    };
    let looks_real = Content::Dm { envelope: real_ext };
    assert!(Message::create(&id, 1, None, 1, looks_real).is_err());
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(1500))]

    /// Both versions accept exactly the same byte strings.
    #[test]
    fn same_acceptance_under_mutation(
        which in 0usize..6,
        flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 0..6),
    ) {
        let id = Identity::generate();
        let c = v02_contents().remove(which);
        let m = Message::create(&id, 1, None, 5, c).unwrap();
        let mut raw = m.raw.clone();
        for (pos, val) in flips {
            let p = pos % raw.len();
            raw[p] = val;
        }
        prop_assert_eq!(v01::decode(&raw).is_ok(), Message::decode(&raw).is_ok());
    }

    /// Arbitrary extension payloads signed into a valid message: accepted by
    /// both, never panic, and only canonical well-formed ones become rich.
    #[test]
    fn arbitrary_extension_payloads(body in proptest::collection::vec(any::<u8>(), 0..600)) {
        let id = Identity::generate();
        let mut env = vec![EXT_TAG];
        env.extend(body);
        let c = v01::Content::Dm { envelope: env };
        let unsigned = v01::encode_unsigned(&id.public(), 1, &None, 0, &c);
        let sig = id.sign(&v01::signing_input(&unsigned));
        let mut raw = unsigned;
        raw.extend_from_slice(&sig.0);
        let old_ok = v01::decode(&raw).is_ok();
        let new = Message::decode(&raw);
        prop_assert_eq!(old_ok, new.is_ok());
        if let Ok(m) = new {
            let again = Message::create(&id, 1, None, 0, m.content.clone());
            if let Ok(again) = again {
                prop_assert_eq!(again.raw, raw);
            }
        }
    }
}

/// 0.4 chat bodies (replies, reactions, edits, unsends, media, shared
/// posts) ride in DM envelope version 3 and group envelope version 2: 0.1
/// accepts the containing messages as opaque `Dm` content with the same id.
#[test]
fn every_v04_chat_message_is_accepted_by_v01_as_opaque_content() {
    use hop_proto::chat::{ChatBody, ChatMessage};
    let id = Identity::generate();
    let to = Identity::generate().public();
    let gid = group::group_id(&id.public(), &[4; 16]);
    let post = Message::create(&id, 1, None, 1, Content::post("p", None, None, None)).unwrap();
    let h = Hash::of(b"t");
    let bodies = vec![
        ChatBody::Message(ChatMessage {
            text: "reply".into(),
            reply_to: Some(h),
            media: vec![],
            shared_post: Some(post.raw),
        }),
        ChatBody::Reaction {
            target: h,
            emoji: "x".into(),
        },
        ChatBody::Edit {
            target: h,
            text: "e".into(),
        },
        ChatBody::Unsend { target: h },
    ];
    let mut prev = None;
    let mut seq = 0;
    for b in bodies {
        let gp = group::GroupChatPlain {
            from: id.public(),
            group_id: gid,
            epoch: 0,
            body: b.clone(),
        };
        let contents = vec![
            Content::Dm {
                envelope: hop_proto::dm::seal_chat(&id, &to, &b).unwrap(),
            },
            Content::GroupMsg {
                envelope: group::seal_chat(&id, &[id.public(), to], &gp).unwrap(),
            },
        ];
        for c in contents {
            seq += 1;
            let m = Message::create(&id, seq, prev, seq as i64, c.clone()).unwrap();
            let old = v01::decode(&m.raw).unwrap_or_else(|e| panic!("0.1 rejects {c:?}: {e}"));
            assert_eq!(old.id, m.id);
            assert!(matches!(old.content, v01::Content::Dm { .. }));
            assert_eq!(Message::decode(&m.raw).unwrap().content, c);
            prev = Some(m.id);
        }
    }
}
