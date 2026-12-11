//! Multi-device (#126): 0.9.1 ↔ the device lane (extension variants 60 to 69), DM envelope
//! version 4, device slots in group messages and the `HELLO_FLAG_DEVICES` bit.
//!
//! `v091` is a frozen copy of how 0.9.1 reads an extension envelope: explicit indices 50 to
//! 59 (profile) and 80 to 99 (jam) go to their own readers, which only accept the indices
//! they know; anything else must decode completely as the positional `Ext` (variants 0 to
//! 11). Every device record must fail all three quietly, so a 0.9.1 phone or pub keeps the
//! message as an opaque `Dm`: valid, stored, relayed, chain intact.

use hop_proto::chat::{ChatBody, ChatMessage};
use hop_proto::devices::{
    self, CAP_DEVICE_SLOTS, Convo, DEVICES_VERSION, DeviceEntry, DeviceList, Revoked, SyncItem,
    SyncPlain,
};
use hop_proto::message::EXT_TAG;
use hop_proto::wire::{Frame, HELLO_FLAG_DEVICES};
use hop_proto::{Content, Identity, Message};
use proptest::prelude::*;

mod v091 {
    use hop_proto::message::{AvatarField, ImageMeta};
    use hop_proto::{MsgId, PublicKey};
    use serde::{Deserialize, Serialize};

    /// `message::Ext` as of 0.8 and 0.9.1 (crate-private in hop-proto).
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

    /// What 0.9.1 makes of an extension envelope: `Some` only if it decodes
    /// completely (otherwise the message stays an opaque `Dm`).
    pub fn read(envelope: &[u8]) -> Option<Ext> {
        let (&tag, body) = envelope.split_first()?;
        if tag != 0x02 {
            return None;
        }
        let (ext, rest): (Ext, &[u8]) = postcard::take_from_bytes(body).ok()?;
        rest.is_empty().then_some(ext)
    }

    /// 0.9.1's explicit-index ranges: profile 50..=59 (known: 50 to 55) and jam 80..=99
    /// (known: 80 to 82). An index in a range but unknown reads as nothing.
    pub fn explicit_index_known(envelope: &[u8]) -> bool {
        let Some((&0x02, body)) = envelope.split_first() else {
            return false;
        };
        let Ok((index, _)) = postcard::take_from_bytes::<u32>(body) else {
            return false;
        };
        (50..=55).contains(&index) || (80..=82).contains(&index)
    }

    /// 0.9.1's private-message version check (`dm::open_raw`): versions 1 and 3 only.
    pub fn dm_version_readable(envelope: &[u8]) -> bool {
        matches!(envelope.first(), Some(1) | Some(3))
    }
}

fn device_records() -> Vec<Content> {
    let a = Identity::generate();
    let s = Identity::generate();
    let d = Identity::generate();
    let gone = Identity::generate();
    let list = DeviceList {
        version: DEVICES_VERSION,
        sync_key: s.public(),
        devices: vec![DeviceEntry {
            key: d.public(),
            added_ms: 1_765_000_000_000,
            kind: devices::kind::DESKTOP,
        }],
        revoked: vec![Revoked {
            key: gone.public(),
            last_seq: 12,
            at_ms: 1_765_000_000_001,
        }],
        caps: CAP_DEVICE_SLOTS,
    };
    let plain = SyncPlain::new(
        a.public(),
        d.public(),
        &[SyncItem::ReadUpTo {
            convo: Convo::Group([3; 16]),
            sort_ts: 44,
        }],
    )
    .unwrap();
    let env = devices::seal_sync(&d, &list.sync_recipients(&a.public()), &plain).unwrap();
    vec![
        Content::Devices { list: list.clone() },
        Content::Devices {
            list: DeviceList {
                devices: vec![],
                ..list
            },
        },
        Content::DeviceSync { envelope: env },
        Content::Handover {
            to: d.public(),
            at_ms: 5,
        },
        Content::HandoverCancelled { to: d.public() },
    ]
}

#[test]
fn device_records_are_opaque_to_0_9_1() {
    let a = Identity::generate();
    for (i, c) in device_records().into_iter().enumerate() {
        let m = Message::create(
            &a,
            i as u64 + 1,
            (i > 0).then_some(hop_proto::keys::Hash([1; 32])),
            1,
            c.clone(),
        )
        .unwrap();
        let env = hop_proto::profile_ext::wire_envelope(&c).expect("travels as an extension");
        assert!(
            v091::read(&env).is_none(),
            "positional Ext must not read {c:?}"
        );
        assert!(
            !v091::explicit_index_known(&env),
            "no 0.9.1 reader claims {c:?}"
        );
        assert!(!v091::dm_version_readable(&env), "never a private message");
        // And this version reads it back, with the same id.
        let back = Message::decode(&m.raw).unwrap();
        assert_eq!(back.content, c);
        assert_eq!(back.id, m.id);
    }
}

#[test]
fn indices_are_60_to_63() {
    for (c, want) in device_records().into_iter().zip([60u32, 60, 61, 62, 63]) {
        let env = hop_proto::profile_ext::wire_envelope(&c).unwrap();
        assert_eq!(env[0], EXT_TAG);
        let (index, _): (u32, _) = postcard::take_from_bytes(&env[1..]).unwrap();
        assert_eq!(index, want);
    }
}

#[test]
fn dm_v4_is_skipped_by_0_9_1() {
    let a = Identity::generate();
    let c = Identity::generate();
    let dev = Identity::generate();
    let body = ChatBody::Message(ChatMessage {
        text: "hi".into(),
        reply_to: None,
        media: vec![],
        shared_post: None,
    });
    let env = hop_proto::dm::seal_chat_multi(&a, &c.public(), &[dev.public()], &body).unwrap();
    assert!(!v091::dm_version_readable(&env));
    // It is ordinary `Dm` content on the wire, which every version stores and relays.
    let m = Message::create(
        &a,
        1,
        None,
        1,
        Content::Dm {
            envelope: env.clone(),
        },
    )
    .unwrap();
    assert_eq!(
        Message::decode(&m.raw).unwrap().content,
        Content::Dm { envelope: env }
    );
}

#[test]
fn device_slots_leave_group_messages_readable_for_members() {
    // Group opening is unchanged since 0.9.1: a member opens its own slot whatever else is
    // in the envelope, and padding to 32 slots is the most any version produces.
    let ids: Vec<Identity> = (0..6).map(|_| Identity::generate()).collect();
    let sender = ids[0].public();
    let members: Vec<_> = ids[..3].iter().map(|i| i.public()).collect();
    let dev: Vec<_> = ids[3..].iter().map(|i| i.public()).collect();
    let parties = devices::group_parties(&sender, &members, &|a| {
        if *a == members[1] {
            dev.clone()
        } else {
            vec![]
        }
    });
    assert_eq!(parties.len(), 6);
    let gid = hop_proto::group::group_id(&sender, &[2; 16]);
    let plain = hop_proto::group::GroupPlain {
        from: sender,
        group_id: gid,
        epoch: 0,
        body: hop_proto::group::GroupBody::Text("hello".into()),
    };
    let env = hop_proto::group::seal(&ids[0], &parties, &plain).unwrap();
    assert!(env[33] as usize <= 32);
    for i in &ids {
        assert_eq!(hop_proto::group::open(i, &sender, &env).unwrap(), plain);
    }
}

#[test]
fn hello_with_the_devices_flag_decodes() {
    let f = Frame::Hello {
        version: 1,
        heads: vec![],
        flags: 1 | 2 | 4 | 8 | HELLO_FLAG_DEVICES,
    };
    let bytes = f.encode().unwrap();
    assert_eq!(Frame::decode(&bytes[4..]).unwrap(), f);
}

proptest! {
    #[test]
    fn device_lane_never_reads_as_0_9_1_content(index in 60u32..70, body in proptest::collection::vec(any::<u8>(), 0..300)) {
        let mut env = vec![EXT_TAG];
        env.extend(postcard::to_allocvec(&index).unwrap());
        env.extend(body);
        prop_assert!(v091::read(&env).is_none());
        prop_assert!(!v091::explicit_index_known(&env));
    }
}
