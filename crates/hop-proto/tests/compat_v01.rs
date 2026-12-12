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

/// The 0.2/0.3 extension enum, frozen verbatim from v0.3.1 (variants 0-3).
/// A 0.3 node maps a `Dm` envelope to rich content only if its body decodes
/// as this enum with no trailing bytes; anything else stays an opaque `Dm`
/// that it stores and relays (and cannot open as a DM either).
mod v03 {
    use hop_proto::keys::{MsgId, PublicKey};
    use hop_proto::message::{AvatarField, EXT_TAG, ImageMeta};
    use serde::{Deserialize, Serialize};

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub enum Ext {
        Post {
            text: String,
            reply_to: Option<MsgId>,
            root: Option<MsgId>,
            quote: Option<MsgId>,
            images: Vec<ImageMeta>,
        },
        Profile {
            display_name: Option<String>,
            bio: Option<String>,
            is_pub: bool,
            avatar: Option<AvatarField>,
        },
        Group {
            envelope: Vec<u8>,
        },
        PubDirectory {
            pubs: Vec<PublicKey>,
        },
    }

    /// What 0.3's `Content::from_ext` would see in `envelope`.
    pub fn read_ext(envelope: &[u8]) -> Option<Ext> {
        let (&tag, body) = envelope.split_first()?;
        if tag != EXT_TAG {
            return None;
        }
        let (ext, rest): (Ext, &[u8]) = postcard::take_from_bytes(body).ok()?;
        rest.is_empty().then_some(ext)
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

// feed: 0.4 polls.
/// The anchor post of a poll as 0.4 publishes it: plain 0.1 content whose
/// text lists the question and options, so every version shows it.
fn poll_anchor() -> Content {
    Content::post(
        "Where should we eat?\n\n1. Ramen\n2. Tacos\n3. Dosa\n\nPoll: vote in Hop 0.4 or later",
        None,
        None,
        None,
    )
}

/// The extension messages a 0.4 poll adds after its anchor post.
fn v04_poll_contents() -> Vec<Content> {
    let anchor = Hash::of(b"anchor post id");
    vec![
        Content::Poll {
            post: anchor,
            question: "Where should we eat?".into(),
            options: vec!["Ramen".into(), "Tacos".into(), "Dosa".into()],
            closes_at: 1_765_000_000_000,
        },
        Content::Poll {
            post: anchor,
            question: "q".repeat(hop_proto::message::MAX_POLL_QUESTION_CHARS),
            options: (0..4)
                .map(|i| format!("{i}").repeat(hop_proto::message::MAX_POLL_OPTION_CHARS))
                .collect(),
            closes_at: i64::MAX,
        },
        Content::PollVote {
            poll: anchor,
            choice: 0,
        },
        Content::PollVote {
            poll: anchor,
            choice: 3,
        },
    ]
}

// feed: photo archive.
/// The extension messages that hide and restore a post.
fn v04_archive_contents() -> Vec<Content> {
    let post = Hash::of(b"archived post id");
    vec![
        Content::Photo { post, quiet: false },
        Content::Photo { post, quiet: true },
        Content::PhotoAlbum {
            post,
            album: "Photography".into(),
        },
        Content::PhotoAlbum {
            post,
            album: String::new(),
        },
        Content::Archive {
            post,
            archived: true,
        },
        Content::Archive {
            post,
            archived: false,
        },
        Content::ProfileAlbum {
            album: "Photography".into(),
        },
        Content::ProfileAlbum {
            album: String::new(),
        },
        Content::ProfileGrid { style: 0 },
        Content::ProfileGrid { style: 3 },
        // account: joined by invite.
        Content::Joined {
            inviter: Identity::generate().public(),
            nonce: [7; 16],
        },
    ]
}

// profile: extension variants 50 to 59.
/// The profile records: a link list, and clearing it.
fn profile_contents() -> Vec<Content> {
    use hop_proto::profile_ext::ProfileLink;
    vec![
        Content::ProfileLinks {
            links: vec![
                ProfileLink {
                    url: "https://github.com/maya".into(),
                    title: String::new(),
                },
                ProfileLink {
                    url: "mailto:maya@example.com".into(),
                    title: "Write to me".into(),
                },
            ],
        },
        Content::ProfileLinks { links: vec![] },
        Content::FriendKeys {
            envelope: vec![1; 300],
        },
        Content::Birthday {
            epoch: 7,
            sealed: vec![2; 40],
        },
        Content::ProfilePrivacy { private: true },
        Content::PrivatePhoto {
            epoch: 3,
            sealed: vec![5; 700],
        },
        public_group(),
        Content::PublicGroup {
            group: [7; 16],
            link: None,
        },
    ]
}

/// profile (#97): a group listed with its signed invite link.
fn public_group() -> Content {
    let admin = hop_proto::Identity::generate();
    let link = hop_proto::group_link::GroupLink {
        group: [7; 16],
        id: [1; 16],
        admin: admin.public(),
        admins: vec![admin.public()],
        name: "Sunday runs".into(),
        members: 6,
        created_ms: 1_700_000_000_000,
        expires_ms: 0,
        max_uses: 0,
        approval: true,
        relay_url: None,
    };
    Content::PublicGroup {
        group: [7; 16],
        link: Some(link.sign(&admin).unwrap()),
    }
}

/// Every extension message 0.2 and later can publish.
fn ext_contents() -> Vec<Content> {
    let mut all = v02_contents();
    all.extend(v04_poll_contents());
    all.extend(v04_archive_contents());
    all.extend(profile_contents());
    all
}

#[test]
fn poll_anchor_is_a_plain_v01_post() {
    let id = Identity::generate();
    let m = Message::create(&id, 1, None, 9, poll_anchor()).unwrap();
    match v01::decode(&m.raw).unwrap().content {
        v01::Content::Post { text, .. } => assert!(text.contains("2. Tacos")),
        other => panic!("0.1 must read the anchor as a post, got {other:?}"),
    }
}

#[test]
fn polls_stay_opaque_on_v03_but_v02_content_does_not() {
    let id = Identity::generate();
    let envelope = |c: Content| {
        let m = Message::create(&id, 1, None, 1, c).unwrap();
        match v01::decode(&m.raw).unwrap().content {
            v01::Content::Dm { envelope } => envelope,
            other => panic!("{other:?}"),
        }
    };
    for c in v02_contents() {
        assert!(
            v03::read_ext(&envelope(c)).is_some(),
            "0.3 reads 0.2 content"
        );
    }
    for c in v04_poll_contents() {
        assert_eq!(
            v03::read_ext(&envelope(c.clone())),
            None,
            "0.3 must not read {c:?}"
        );
    }
}

/// A feed mixing polls with ordinary posts verifies end to end on 0.1 with
/// an unbroken chain: every message decodes, seqs are consecutive and each
/// `prev` is the id of the message before, so old peers replicate it all.
#[test]
fn feed_with_polls_keeps_an_unbroken_chain_on_v01() {
    let id = Identity::generate();
    let mut contents = vec![Content::post("before", None, None, None), poll_anchor()];
    contents.extend(v04_poll_contents());
    contents.push(Content::post("after the poll", None, None, None));
    let mut prev: Option<Hash> = None;
    for (i, c) in contents.into_iter().enumerate() {
        let seq = i as u64 + 1;
        let m = Message::create(&id, seq, prev, 100 + i as i64, c).unwrap();
        let old = v01::decode(&m.raw).expect("0.1 accepts every message of the feed");
        assert_eq!(old.seq, seq);
        assert_eq!(old.id, m.id);
        let unsigned_prev: Option<Hash> = {
            // Field 4 of the 0.1 wire struct: decode it back to check the link.
            #[derive(serde::Deserialize)]
            struct Head {
                _version: u8,
                _author: hop_proto::PublicKey,
                _seq: u64,
                prev: Option<Hash>,
            }
            let (h, _): (Head, &[u8]) = postcard::take_from_bytes(&m.raw).unwrap();
            h.prev
        };
        assert_eq!(unsigned_prev, prev, "chain link at seq {seq}");
        prev = Some(m.id);
    }
}

#[test]
fn every_v02_message_is_accepted_by_v01_as_opaque_content() {
    let id = Identity::generate();
    let mut prev = None;
    for (i, c) in ext_contents().into_iter().enumerate() {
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

/// jam (0.9): relay records, personal-Jam announcements and songs of the day
/// (extension indexes 80 to 82).
fn jam_contents() -> Vec<Content> {
    use hop_proto::jam_ext::SongOfDay;
    use hop_proto::jam_room::{self, LiveBody};
    let host = Identity::generate();
    let room = [3u8; 16];
    let token = [4u8; 16];
    let (key, tag) = jam_room::relay_keys(&room, &token);
    let friends: Vec<_> = (0..3).map(|_| Identity::generate().public()).collect();
    let live = LiveBody {
        room,
        host: host.public().0,
        title: "Friday".into(),
        started_ms: 1_000,
        relay_key: key,
        relay_tag: tag,
        token: Some(token),
    };
    vec![
        Content::JamRelay {
            tag,
            sealed: jam_room::seal_relay(&key, &tag, &[]).unwrap(),
        },
        Content::JamLive {
            sealed: jam_room::seal_live(&host, &friends, &live).unwrap(),
        },
        Content::SongOfDay {
            song: Some(SongOfDay {
                video: "dQw4w9WgXcQ".into(),
                title: "A song".into(),
                artist: "Someone".into(),
                duration_ms: 213_000,
                set_ms: 1_000,
                until_ms: None,
            }),
        },
        Content::SongOfDay { song: None },
    ]
}

#[test]
fn jam_records_are_opaque_to_old_versions() {
    let id = Identity::generate();
    let mut prev = None;
    for (i, c) in jam_contents().into_iter().enumerate() {
        let m = Message::create(&id, i as u64 + 1, prev, 1_000 + i as i64, c.clone()).unwrap();
        assert!(m.raw.len() <= v01::MAX_MESSAGE_SIZE);
        let old = v01::decode(&m.raw).unwrap_or_else(|e| panic!("0.1 rejects {c:?}: {e}"));
        assert_eq!(old.id, m.id);
        let envelope = match old.content {
            v01::Content::Dm { envelope } => envelope,
            other => panic!("expected opaque Dm on 0.1, got {other:?}"),
        };
        assert_eq!(envelope[0], EXT_TAG);
        assert!(envelope.len() <= MAX_ENVELOPE_BYTES);
        assert_eq!(v03::read_ext(&envelope), None, "0.3 must not read {c:?}");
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
        which in 0usize..10,
        flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 0..6),
    ) {
        let id = Identity::generate();
        let c = ext_contents().remove(which);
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
        ChatBody::Nudge, // 0.6
        // jam: invites and "ended" are chat bodies too.
        ChatBody::JamInvite(hop_proto::jam::JamInvite {
            room: [1; 16],
            host: [2; 32],
            title: "Jam".into(),
            token: [3; 16],
        }),
        ChatBody::JamEnded { room: [1; 16] },
        // chat lane: app records (a card record and a move).
        ChatBody::App(hop_proto::chat::AppRecord {
            kind: 32,
            target: h,
            data: br#"{"g":"ttt"}"#.to_vec(),
        }),
        ChatBody::App(hop_proto::chat::AppRecord {
            kind: 43,
            target: h,
            data: vec![1, 2, 3],
        }),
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

/// karma: posts longer than the 0.1 limit.
///
/// The 0.1 `Post` limit is frozen, so a long post goes out in an extension
/// envelope instead, the way a post with images already does. Every node out
/// there keeps it as an opaque `Dm`, relays it and links the chain through it;
/// only the rendering is lost, and only on nodes that do not know the limit.
#[test]
fn a_long_post_stays_opaque_on_old_nodes_and_keeps_the_chain() {
    use hop_proto::message::{MAX_POST_CHARS, MAX_POST_CHARS_EXT};
    let id = Identity::generate();

    // A post at the old limit is still plain 0.1 content: nothing changes.
    let short = "c".repeat(MAX_POST_CHARS);
    let m = Message::create(&id, 1, None, 1, Content::post(&short, None, None, None)).unwrap();
    assert!(matches!(
        v01::decode(&m.raw).unwrap().content,
        v01::Content::Post { .. }
    ));

    let mut prev = Some(m.id);
    for (i, text) in [
        "a".repeat(MAX_POST_CHARS + 1),
        "é".repeat(MAX_POST_CHARS_EXT),
    ]
    .into_iter()
    .enumerate()
    {
        let seq = i as u64 + 2;
        let c = Content::post(&text, None, None, None);
        let m = Message::create(&id, seq, prev, 10 + i as i64, c.clone()).unwrap();
        assert!(m.raw.len() <= v01::MAX_MESSAGE_SIZE);

        // 0.1 takes it as an opaque Dm: same id, same seq, chain link intact.
        let old = v01::decode(&m.raw).expect("0.1 accepts a long post");
        assert_eq!(old.id, m.id);
        assert_eq!(old.seq, seq);
        let envelope = match old.content {
            v01::Content::Dm { envelope } => envelope,
            other => panic!("expected an opaque Dm on 0.1, got {other:?}"),
        };
        assert!(envelope.len() <= MAX_ENVELOPE_BYTES);

        // A 0.2-to-0.9 node reads the envelope as an `Ext::Post`, then applies
        // its own limit. The text is over it, so its `Content::validate` says
        // no, `from_ext` returns nothing, and the message stays the opaque
        // `Dm` it already accepted. Nothing is rejected: `from_ext` returns an
        // Option, not an error, so decoding never fails over this.
        match v03::read_ext(&envelope) {
            Some(v03::Ext::Post {
                text: t, images, ..
            }) => {
                assert!(images.is_empty());
                assert!(
                    t.chars().count() > MAX_POST_CHARS,
                    "an old node judges it too long and keeps it opaque"
                );
            }
            other => panic!("expected an Ext::Post body, got {other:?}"),
        }

        // This version reads it back as the post the author wrote.
        assert_eq!(Message::decode(&m.raw).unwrap().content, c);
        prev = Some(m.id);
    }

    // Past the global limit nothing is published at all.
    let too_long = "d".repeat(MAX_POST_CHARS_EXT + 1);
    assert!(Message::create(&id, 1, None, 1, Content::post(&too_long, None, None, None)).is_err());
}
