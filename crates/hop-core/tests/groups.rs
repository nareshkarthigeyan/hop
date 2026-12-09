//! Group delivery and management over real iroh endpoints on localhost:
//! people added to a group learn of it however they were added (at creation,
//! later, while offline), and the 0.6 roles, info and settings replay the
//! same on every member.

mod common;

use std::sync::{Arc, Mutex};

use common::*;
use hop_core::{
    ChatMediaInput, GroupRole, GroupSettingsView, HopEvent, HopListener, HopNode, NotificationKind,
};

fn node(net: &mut Net) -> Arc<HopNode> {
    let n = net.node();
    n.post("hello".into(), None, None).unwrap();
    n
}

#[derive(Clone, Default)]
struct Recorder(Arc<Mutex<Vec<HopEvent>>>);

impl HopListener for Recorder {
    fn on_event(&self, event: HopEvent) {
        self.0.lock().unwrap().push(event);
    }
}

impl Recorder {
    fn any(&self, f: impl Fn(&HopEvent) -> bool) -> bool {
        self.0.lock().unwrap().iter().any(f)
    }
}

fn is_member(n: &HopNode, gid: &str) -> bool {
    n.groups()
        .map(|gs| gs.iter().any(|g| g.id == gid && g.i_am_member))
        .unwrap_or(false)
}

fn reads(n: &HopNode, gid: &str, text: &str) -> bool {
    n.group_messages(gid.to_string(), 100)
        .map(|m| m.iter().any(|m| m.text.as_deref() == Some(text)))
        .unwrap_or(false)
}

fn added_notification(n: &HopNode, by: &HopNode) -> bool {
    n.notifications(50)
        .map(|v| {
            v.iter()
                .any(|x| x.kind == NotificationKind::GroupMessage && x.actor.feed == by.feed_id())
        })
        .unwrap_or(false)
}

/// The bug: B was offline when A created the group, and A is offline when B
/// comes back. Only C (another member) is around. Before 0.6 nobody could
/// tell B about the group: C only ever hinted its own messages, and B cannot
/// replicate A's feed (where the `Create` is) without knowing about A.
#[test]
fn member_learns_of_group_from_another_member_while_admin_is_offline() {
    let mut net = Net::new();
    let a = node(&mut net);
    let c = node(&mut net);
    let b_dir = net.dir();
    let b = net.node_at(&b_dir, Default::default());
    b.post("b here".into(), None, None).unwrap();
    let b_id = b.feed_id();
    b.stop();

    a.follow(b_id.clone()).unwrap();
    a.follow(c.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c)).is_some());
    let gid = a
        .create_group("Allotment".into(), vec![b_id.clone(), c.feed_id()])
        .unwrap()
        .id;
    a.send_group_message(gid.clone(), "seeds on saturday".into())
        .unwrap();
    assert!(wait_until(T, || reads(&c, &gid, "seeds on saturday")).is_some());
    a.stop();

    let rec = Recorder::default();
    b.set_listener(Box::new(rec.clone()));
    b.start().unwrap();
    assert!(
        wait_until(T, || is_member(&b, &gid)).is_some(),
        "B should learn of the group from C"
    );
    assert!(wait_until(T, || reads(&b, &gid, "seeds on saturday")).is_some());
    assert!(added_notification(&b, &a), "B is told who added it");
    assert!(
        wait_until(T, || rec.any(|e| *e
            == HopEvent::GroupsChanged {
                group_id: gid.clone()
            }))
        .is_some()
    );
}

/// Added later by the admin, while offline; the admin is gone by the time the
/// new member comes online, and another member introduces the group.
#[test]
fn member_added_later_while_offline_learns_from_another_member() {
    let mut net = Net::new();
    let a = node(&mut net);
    let c = node(&mut net);
    let d_dir = net.dir();
    let d = net.node_at(&d_dir, Default::default());
    d.post("d here".into(), None, None).unwrap();
    let d_id = d.feed_id();
    d.stop();

    a.follow(c.feed_id()).unwrap();
    a.follow(d_id.clone()).unwrap();
    assert!(wait_until(T, || holds(&a, &c)).is_some());
    let gid = a
        .create_group("Choir".into(), vec![c.feed_id()])
        .unwrap()
        .id;
    assert!(wait_until(T, || is_member(&c, &gid)).is_some());
    a.group_add(gid.clone(), vec![d_id.clone()]).unwrap();
    a.send_group_message(gid.clone(), "welcome D".into())
        .unwrap();
    assert!(
        wait_until(T, || c
            .groups()
            .unwrap()
            .iter()
            .any(|g| g.id == gid && g.members.len() == 3))
        .is_some()
    );
    assert!(wait_until(T, || reads(&c, &gid, "welcome D")).is_some());
    a.stop();

    d.start().unwrap();
    assert!(
        wait_until(T, || is_member(&d, &gid)).is_some(),
        "D should learn of the group from C"
    );
    assert!(wait_until(T, || reads(&d, &gid, "welcome D")).is_some());
    assert!(added_notification(&d, &a));
}

/// Added at creation while offline; the admin stays online and keeps trying
/// until the new member holds the group.
#[test]
fn admin_reaches_member_who_was_offline_at_creation() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b_dir = net.dir();
    let b = net.node_at(&b_dir, Default::default());
    b.post("b here".into(), None, None).unwrap();
    let b_id = b.feed_id();
    b.stop();

    a.follow(b_id.clone()).unwrap();
    let gid = a
        .create_group("Pair".into(), vec![b_id.clone()])
        .unwrap()
        .id;
    a.send_group_message(gid.clone(), "you there?".into())
        .unwrap();
    // A's dials to B fail meanwhile (back-off grows).
    std::thread::sleep(std::time::Duration::from_secs(3));
    b.start().unwrap();
    assert!(wait_until(T, || is_member(&b, &gid)).is_some());
    assert!(wait_until(T, || reads(&b, &gid, "you there?")).is_some());
    assert!(added_notification(&b, &a));
}

fn group(n: &HopNode, gid: &str) -> Option<hop_core::GroupView> {
    n.groups().ok()?.into_iter().find(|g| g.id == gid)
}

/// A fake but well-formed WebP of exactly `n` bytes.
fn webp(n: usize, seed: u32) -> Vec<u8> {
    let mut v = Vec::with_capacity(n);
    v.extend_from_slice(b"RIFF");
    v.extend_from_slice(&((n - 8) as u32).to_le_bytes());
    v.extend_from_slice(b"WEBPVP8 ");
    let mut x = seed.wrapping_mul(2654435761).wrapping_add(1);
    while v.len() < n {
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        v.push(x as u8);
    }
    v
}

/// Roles, info and settings, end to end: every member converges on the same
/// state and only permitted changes count.
#[test]
fn admins_info_settings_and_ownership() {
    let mut net = Net::new();
    let (a, b, c, d) = (
        node(&mut net),
        node(&mut net),
        node(&mut net),
        node(&mut net),
    );
    for x in [&b, &c, &d] {
        a.follow(x.feed_id()).unwrap();
    }
    b.follow(d.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&a, &c) && holds(&b, &d)).is_some());
    let gid = a
        .create_group("Allotment".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap()
        .id;
    assert!(wait_until(T, || is_member(&b, &gid) && is_member(&c, &gid)).is_some());

    // Only the owner makes admins.
    assert!(c.group_promote(gid.clone(), vec![b.feed_id()]).is_err());
    a.group_promote(gid.clone(), vec![b.feed_id()]).unwrap();
    assert!(
        wait_until(T, || group(&b, &gid)
            .is_some_and(|g| g.my_role == GroupRole::Admin && g.uses_06))
        .is_some()
    );
    // An admin adds (D was never in A's view of the group's history) and edits.
    b.group_add(gid.clone(), vec![d.feed_id()]).unwrap();
    b.group_set_description(gid.clone(), "Plots 4 and 5".into())
        .unwrap();
    assert!(c.group_rename(gid.clone(), "Mine".into()).is_err());
    assert!(
        wait_until(T, || [&a, &c, &d]
            .iter()
            .all(|n| group(n, &gid).is_some_and(
                |g| g.members.len() == 4 && g.description == "Plots 4 and 5"
            )))
        .is_some(),
        "everyone, D included, sees the admin's changes"
    );
    let gd = group(&d, &gid).unwrap();
    assert_eq!(
        gd.added_by.as_ref().map(|p| p.feed.clone()),
        Some(b.feed_id())
    );
    assert_eq!(gd.admin, a.feed_id());
    assert_eq!(gd.admins, vec![b.feed_id()]);
    // An admin cannot remove the owner or (not being the owner) other admins.
    assert!(b.group_remove(gid.clone(), vec![a.feed_id()]).is_err());

    // A group photo: an encrypted attachment only members can open.
    let photo = webp(20_000, 7);
    a.group_set_photo(
        gid.clone(),
        Some(ChatMediaInput {
            kind: 0,
            data: photo.clone(),
            mime: "image/webp".into(),
            width: 512,
            height: 512,
            duration_ms: 0,
            preview: webp(400, 8),
        }),
    )
    .unwrap();
    assert!(
        wait_until(T, || group(&d, &gid)
            .and_then(|g| g.photo)
            .and_then(|p| d.chat_media(p.hash))
            .is_some_and(|bytes| bytes == photo))
        .is_some(),
        "members fetch and open the photo"
    );

    // Announcement mode: only admins send.
    a.group_set_settings(
        gid.clone(),
        GroupSettingsView {
            members_can_add: false,
            members_can_edit: false,
            admins_only_send: true,
        },
    )
    .unwrap();
    assert!(
        wait_until(T, || group(&c, &gid)
            .is_some_and(|g| !g.can_send && g.settings.admins_only_send))
        .is_some()
    );
    assert!(c.send_group_message(gid.clone(), "can I?".into()).is_err());
    b.send_group_message(gid.clone(), "admins can".into())
        .unwrap();
    assert!(wait_until(T, || reads(&c, &gid, "admins can")).is_some());
    let notes: Vec<String> = c
        .group_messages(gid.clone(), 100)
        .unwrap()
        .into_iter()
        .filter_map(|m| m.event)
        .collect();
    for want in [
        "an admin",
        "changed the description",
        "changed the group photo",
        "only admins can send messages",
    ] {
        assert!(
            notes.iter().any(|n| n.contains(want)),
            "{want} in {notes:?}"
        );
    }

    // The owner hands over, then leaves; the new owner stays.
    a.group_transfer_ownership(gid.clone(), c.feed_id())
        .unwrap();
    assert!(
        wait_until(T, || group(&c, &gid)
            .is_some_and(|g| g.my_role == GroupRole::Owner))
        .is_some()
    );
    a.leave_group(gid.clone()).unwrap();
    assert!(
        wait_until(T, || group(&b, &gid)
            .is_some_and(|g| g.admin == c.feed_id()
                && g.members.len() == 3
                && !g.admins.contains(&a.feed_id())))
        .is_some()
    );
    // C (owner now) leaves too: B, the longest-serving admin, takes over.
    c.leave_group(gid.clone()).unwrap();
    assert!(
        wait_until(T, || group(&d, &gid)
            .is_some_and(|g| g.admin == b.feed_id()))
        .is_some()
    );
}
