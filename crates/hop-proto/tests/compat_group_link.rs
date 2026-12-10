//! groups: 0.7 ↔ 0.8 group invite links.
//!
//! 0.8 adds three version-1 group bodies (`InviteLink`, `RevokeInviteLink`,
//! `JoinRequest`, variants 50-52) and the `hopg1.` link code. No sync frame
//! and no feed content variant is added. `v07` is a frozen copy of the 0.7
//! `GroupBody` / `GroupPlain` (13 variants) and of the 0.7 sync frame enum.
//! A 0.7 phone must:
//!
//! - fail to decode the new bodies quietly (so `group::open` gives `None`:
//!   the message is stored and relayed as opaque group content and nothing
//!   is shown), whoever it was sealed for;
//! - read the approval exactly as any other addition: the `Welcome` and
//!   `AddMembers` an admin sends for a join request are 0.6 bodies;
//! - never take a group link for a personal invite.

use hop_proto::group::{GroupBody, GroupPlain, GroupSettings, GroupSnapshot};
use hop_proto::group_link::GroupLink;
use hop_proto::wire::Frame;
use hop_proto::{Content, Identity, Invite, Message, PublicKey, group};
use proptest::prelude::*;

mod v07 {
    use hop_proto::PublicKey;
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

    #[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub struct GroupSettings {
        pub members_can_add: bool,
        pub members_can_edit: bool,
        pub admins_only_send: bool,
    }

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub struct GroupSnapshot {
        pub founder: PublicKey,
        pub salt: [u8; 16],
        pub name: String,
        pub members: Vec<PublicKey>,
        pub owner: PublicKey,
        pub admins: Vec<PublicKey>,
        pub description: String,
        pub photo: Option<ChatMedia>,
        pub settings: GroupSettings,
        pub epoch: u32,
    }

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
        Promote(Vec<PublicKey>),
        Demote(Vec<PublicKey>),
        TransferOwnership(PublicKey),
        SetDescription(String),
        SetPhoto(Option<ChatMedia>),
        SetSettings(GroupSettings),
        Welcome(Box<GroupSnapshot>),
    }

    #[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
    pub struct GroupPlain {
        pub from: PublicKey,
        pub group_id: [u8; 16],
        pub epoch: u32,
        pub body: GroupBody,
    }

    /// What 0.7's `group::open` does with a decrypted version-1 plaintext.
    pub fn decode(plain: &[u8]) -> Option<GroupPlain> {
        let (p, rest): (GroupPlain, &[u8]) = postcard::take_from_bytes(plain).ok()?;
        rest.is_empty().then_some(p)
    }

    /// The 0.7 sync frame enum, frozen.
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
        Typing {
            group: Option<[u8; 16]>,
        },
    }
}

struct Setup {
    admin: Identity,
    member: Identity,
    newcomer: Identity,
    gid: [u8; 16],
    salt: [u8; 16],
    token: Vec<u8>,
}

fn setup() -> Setup {
    let admin = Identity::generate();
    let salt = [5; 16];
    let gid = group::group_id(&admin.public(), &salt);
    let token = GroupLink {
        group: gid,
        id: [7; 16],
        admin: admin.public(),
        admins: vec![admin.public()],
        name: "Allotment".into(),
        members: 2,
        created_ms: 1,
        expires_ms: 0,
        max_uses: 0,
        approval: true,
        relay_url: Some("https://relay.example/".into()),
    }
    .sign(&admin)
    .unwrap();
    Setup {
        admin,
        member: Identity::generate(),
        newcomer: Identity::generate(),
        gid,
        salt,
        token,
    }
}

fn plain(from: &Identity, gid: [u8; 16], body: GroupBody) -> GroupPlain {
    GroupPlain {
        from: from.public(),
        group_id: gid,
        epoch: 1,
        body,
    }
}

/// Opens with this version (must work), then decodes the same plaintext the
/// way 0.7 does (must fail quietly).
fn check_skipped_by_07(sender: &Identity, reader: &Identity, to: &[PublicKey], p: &GroupPlain) {
    let env = group::seal(sender, to, p).unwrap();
    assert_eq!(group::open(reader, &sender.public(), &env), Some(p.clone()));
    let bytes = postcard::to_allocvec(p).unwrap();
    assert!(v07::decode(&bytes).is_none(), "{p:?}");
    // The containing feed message is ordinary group content for every version.
    let m = Message::create(sender, 1, None, 1, Content::GroupMsg { envelope: env }).unwrap();
    assert!(Message::decode(&m.raw).is_ok());
}

#[test]
fn link_events_are_skipped_quietly_by_07_members() {
    let s = setup();
    let everyone = [s.admin.public(), s.member.public()];
    for body in [
        GroupBody::InviteLink(s.token.clone()),
        GroupBody::RevokeInviteLink([7; 16]),
    ] {
        let p = plain(&s.admin, s.gid, body);
        check_skipped_by_07(&s.admin, &s.member, &everyone, &p);
    }
}

#[test]
fn join_requests_are_skipped_quietly_by_07_admins() {
    let s = setup();
    let p = plain(&s.newcomer, s.gid, GroupBody::JoinRequest(s.token.clone()));
    check_skipped_by_07(
        &s.newcomer,
        &s.admin,
        &[s.newcomer.public(), s.admin.public()],
        &p,
    );
}

#[test]
fn the_new_bodies_are_variants_50_to_52() {
    let s = setup();
    for (body, idx) in [
        (GroupBody::InviteLink(s.token.clone()), 50u8),
        (GroupBody::RevokeInviteLink([0; 16]), 51),
        (GroupBody::JoinRequest(s.token.clone()), 52),
        (GroupBody::SetPublic(true), 53),
    ] {
        assert_eq!(postcard::to_allocvec(&body).unwrap()[0], idx);
    }
    // The kept indexes in between never decode.
    for idx in 13u8..50 {
        assert!(
            postcard::from_bytes::<GroupBody>(&[idx, 0]).is_err(),
            "{idx}"
        );
    }
}

/// Approving a request is the 0.6 addition: a 0.7 member reads both bodies
/// and so sees the newcomer join like anyone else added.
#[test]
fn an_approval_reads_as_an_ordinary_addition_on_07() {
    let s = setup();
    let snapshot = GroupSnapshot {
        founder: s.admin.public(),
        salt: s.salt,
        name: "Allotment".into(),
        members: vec![s.admin.public(), s.member.public()],
        owner: s.admin.public(),
        admins: vec![],
        description: String::new(),
        photo: None,
        settings: GroupSettings::default(),
        epoch: 1,
    };
    let welcome = plain(&s.admin, s.gid, GroupBody::Welcome(Box::new(snapshot)));
    let add = plain(
        &s.admin,
        s.gid,
        GroupBody::AddMembers(vec![s.newcomer.public()]),
    );
    let old = v07::decode(&postcard::to_allocvec(&welcome).unwrap()).unwrap();
    assert!(matches!(old.body, v07::GroupBody::Welcome(_)));
    let old = v07::decode(&postcard::to_allocvec(&add).unwrap()).unwrap();
    assert_eq!(
        old.body,
        v07::GroupBody::AddMembers(vec![s.newcomer.public()])
    );
}

/// No new sync frame: everything this feature sends is a frame 0.7 knows.
#[test]
fn no_new_frames() {
    let raw = vec![1u8, 2, 3];
    for f in [Frame::DmNotify(raw.clone()), Frame::Push(raw)] {
        let enc = f.encode().unwrap();
        assert!(postcard::from_bytes::<v07::Frame>(&enc[4..]).is_ok());
    }
}

/// A 0.7 phone looks for personal invites only (`hop1.`); a group link is
/// not one, and its code never contains one.
#[test]
fn a_group_link_is_not_a_personal_invite() {
    let s = setup();
    let code = GroupLink::code(&s.token);
    assert!(code.starts_with("hopg1."));
    assert!(!code.to_lowercase().contains("hop1."));
    assert!(Invite::decode(&code).is_err());
    // And the other way round.
    let personal = Invite {
        inviter: s.admin.public(),
        addr: Default::default(),
        nonce: [1; 16],
        flags: 0,
    }
    .encode();
    assert!(GroupLink::decode(&personal).is_err());
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(400))]

    /// Mutated plaintexts of the new bodies never panic either decoder, and
    /// whatever 0.7 makes of them re-encodes to a body 0.7 already had.
    #[test]
    fn mutated_new_bodies(which in 0usize..3, flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 0..4)) {
        let s = setup();
        let body = match which {
            0 => GroupBody::InviteLink(s.token.clone()),
            1 => GroupBody::RevokeInviteLink([7; 16]),
            _ => GroupBody::JoinRequest(s.token.clone()),
        };
        let mut bytes = postcard::to_allocvec(&plain(&s.admin, s.gid, body)).unwrap();
        for (p, v) in flips {
            let i = p % bytes.len();
            bytes[i] = v;
        }
        let _ = postcard::from_bytes::<GroupPlain>(&bytes);
        if let Some(old) = v07::decode(&bytes) {
            let again = postcard::to_allocvec(&old).unwrap();
            let now: GroupPlain = postcard::from_bytes(&again).unwrap();
            prop_assert!(!matches!(
                now.body,
                GroupBody::InviteLink(_) | GroupBody::RevokeInviteLink(_) | GroupBody::JoinRequest(_)
            ));
        }
    }
}
