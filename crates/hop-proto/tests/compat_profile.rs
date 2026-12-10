//! profile: 0.8 ↔ the profile records (extension variants 50 to 59).
//!
//! `v08` is a frozen, verbatim copy of the extension enum 0.7 and 0.8 decode
//! (variants 0 to 11). Every profile record must fail that decode quietly,
//! so an 0.8 phone keeps the message as an opaque `Dm` (valid, stored,
//! relayed, chain intact) and never reads it as some other content. And the
//! records 0.8 and older publish must still decode exactly as before here.

use hop_proto::message::{AvatarField, EXT_TAG, ImageMeta};
use hop_proto::profile_ext::ProfileLink;
use hop_proto::{Content, Identity, Message, MsgId};
use proptest::prelude::*;

mod v08 {
    use hop_proto::message::{AvatarField, ImageMeta};
    use hop_proto::{MsgId, PublicKey};
    use serde::{Deserialize, Serialize};

    /// `message::Ext` as of 0.8 (crate-private in hop-proto).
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
        Poll {
            post: MsgId,
            question: String,
            options: Vec<String>,
            closes_at: i64,
        },
        PollVote {
            poll: MsgId,
            choice: u8,
        },
        Archive {
            post: MsgId,
            archived: bool,
        },
        Photo {
            post: MsgId,
            quiet: bool,
        },
        Album {
            post: MsgId,
            album: String,
        },
        DefaultAlbum {
            album: String,
        },
        Grid {
            style: u8,
        },
        Joined {
            inviter: PublicKey,
            nonce: [u8; 16],
        },
    }

    /// What 0.8 makes of an extension envelope: `Some` only if it decodes
    /// completely (otherwise the message stays an opaque `Dm`).
    pub fn read(envelope: &[u8]) -> Option<Ext> {
        let (&tag, body) = envelope.split_first()?;
        if tag != 0x02 {
            return None;
        }
        let (ext, rest): (Ext, &[u8]) = postcard::take_from_bytes(body).ok()?;
        rest.is_empty().then_some(ext)
    }
}

fn links() -> Vec<ProfileLink> {
    vec![
        ProfileLink {
            url: "https://github.com/maya".into(),
            title: String::new(),
        },
        ProfileLink {
            url: "upi:pay?pa=maya@okbank".into(),
            title: "Chai fund".into(),
        },
    ]
}

/// Every profile record this version can publish.
fn profile_records() -> Vec<Content> {
    vec![
        Content::ProfileLinks { links: links() },
        Content::ProfileLinks { links: vec![] },
        Content::FriendKeys {
            envelope: vec![9; 500],
        },
        Content::Birthday {
            epoch: 1,
            sealed: vec![3; 60],
        },
        Content::ProfilePrivacy { private: true },
        Content::ProfilePrivacy { private: false },
        Content::PrivatePhoto {
            epoch: 2,
            sealed: vec![4; 900],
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

#[test]
fn profile_records_are_opaque_on_0_8() {
    let id = Identity::generate();
    let mut prev = None;
    for (i, c) in profile_records().into_iter().enumerate() {
        let m = Message::create(&id, i as u64 + 1, prev, 1_000 + i as i64, c.clone()).unwrap();
        let env = hop_proto::profile_ext::wire_envelope(&c).unwrap();
        assert!(
            m.raw.windows(env.len()).any(|w| w == env),
            "the message carries it"
        );
        assert_eq!(v08::read(&env), None, "0.8 must not read {c:?}");
        assert_eq!(Message::decode(&m.raw).unwrap().content, c);
        prev = Some(m.id);
    }
}

#[test]
fn records_from_0_8_still_decode_the_same() {
    // A 0.1-style profile (no photo), a 0.2 profile with a photo, and a
    // photo post: what every older version publishes.
    let id = Identity::generate();
    let webp = {
        let mut v = b"RIFF\0\0\0\0WEBPVP8 ".to_vec();
        v.resize(64, 7);
        v
    };
    let old = vec![
        Content::Profile {
            display_name: Some("Maya".into()),
            bio: Some("Films and hills".into()),
            is_pub: false,
            avatar: None,
        },
        Content::Profile {
            display_name: Some("Maya".into()),
            bio: None,
            is_pub: false,
            avatar: Some(AvatarField::Set(webp)),
        },
        Content::Post {
            text: "Hills".into(),
            reply_to: None,
            root: None,
            quote: None,
            images: vec![ImageMeta {
                hash: [3; 32],
                size: 1000,
                width: 10,
                height: 10,
                mime: 0,
                preview: vec![1; 10],
            }],
        },
        Content::ProfileGrid { style: 0x13 },
    ];
    let mut prev = None;
    for (i, c) in old.into_iter().enumerate() {
        let m = Message::create(&id, i as u64 + 1, prev, 1 + i as i64, c.clone()).unwrap();
        let d = Message::decode(&m.raw).unwrap();
        assert_eq!(d.content, c);
        assert_eq!(d.id, m.id);
        prev = Some(m.id);
    }
}

#[test]
fn a_0_8_extension_never_reads_as_a_profile_record() {
    // The other way round: every 0.8 extension keeps its meaning here.
    let pk = Identity::generate().public();
    let post: MsgId = hop_proto::Hash::of(b"p");
    for ext in [
        v08::Ext::Grid { style: 2 },
        v08::Ext::DefaultAlbum {
            album: "Art".into(),
        },
        v08::Ext::Joined {
            inviter: pk,
            nonce: [1; 16],
        },
        v08::Ext::Archive {
            post,
            archived: true,
        },
    ] {
        let mut env = vec![EXT_TAG];
        env.extend(postcard::to_allocvec(&ext).unwrap());
        let id = Identity::generate();
        let m = Message::create(&id, 1, None, 1, Content::Dm { envelope: env });
        // `create` refuses a Dm the new decoder reads as rich content…
        assert!(m.is_err());
    }
}

proptest! {
    #[test]
    fn arbitrary_lane_bodies_never_panic_and_stay_opaque_on_0_8(index in 50u8..60, bytes in proptest::collection::vec(any::<u8>(), 0..200)) {
        let mut env = vec![EXT_TAG, index];
        env.extend(bytes);
        prop_assert!(v08::read(&env).is_none());
        let id = Identity::generate();
        // Either this version reads it as a valid record, or it is an opaque Dm; never a panic.
        let _ = Message::create(&id, 1, None, 1, Content::Dm { envelope: env });
    }
}

#[test]
fn a_listed_group_must_carry_a_link_to_itself() {
    let Content::PublicGroup { link, .. } = public_group() else {
        unreachable!()
    };
    let wrong = Content::PublicGroup {
        group: [8; 16],
        link: link.clone(),
    };
    assert!(wrong.validate().is_err(), "a link to another group");
    let mut bad = link.unwrap();
    bad[3] ^= 1;
    assert!(
        Content::PublicGroup {
            group: [7; 16],
            link: Some(bad),
        }
        .validate()
        .is_err(),
        "a tampered link"
    );
}
