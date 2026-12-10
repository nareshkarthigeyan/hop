//! groups (0.8): invite links to a group, over real iroh endpoints on
//! localhost. A stranger (no friend in the group, nobody replicating their
//! feed) opens a link, asks to join, and gets in: after an admin approves, or
//! straight away when the link needs no approval. Joining never makes them
//! anyone's friend.

mod common;

use std::sync::{Arc, Mutex};

use common::*;
use hop_core::{GroupJoinState, HopEvent, HopListener, HopNode};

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

fn has_member(n: &HopNode, gid: &str, who: &HopNode) -> bool {
    n.groups()
        .map(|gs| {
            gs.iter()
                .any(|g| g.id == gid && g.members.iter().any(|m| m.feed == who.feed_id()))
        })
        .unwrap_or(false)
}

fn reads(n: &HopNode, gid: &str, text: &str) -> bool {
    n.group_messages(gid.to_string(), 100)
        .map(|m| m.iter().any(|m| m.text.as_deref() == Some(text)))
        .unwrap_or(false)
}

fn requests(n: &HopNode, gid: &str) -> Vec<String> {
    n.group_join_requests(gid.to_string())
        .unwrap_or_default()
        .into_iter()
        .map(|r| r.from.feed)
        .collect()
}

fn follows(n: &HopNode, other: &HopNode) -> bool {
    n.following(n.feed_id())
        .map(|v| v.iter().any(|p| p.feed == other.feed_id()))
        .unwrap_or(false)
}

/// A group of two friends (A admin, C member).
fn group(net: &mut Net) -> (Arc<HopNode>, Arc<HopNode>, String) {
    let a = node(net);
    let c = node(net);
    a.follow(c.feed_id()).unwrap();
    c.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c) && holds(&c, &a)).is_some());
    let gid = a
        .create_group("Allotment".into(), vec![c.feed_id()])
        .unwrap()
        .id;
    assert!(wait_until(T, || is_member(&c, &gid)).is_some());
    (a, c, gid)
}

#[test]
fn a_stranger_asks_and_an_admin_approves() {
    let mut net = Net::new();
    let (a, c, gid) = group(&mut net);
    let rec = Recorder::default();
    a.set_listener(Box::new(rec.clone()));
    // Only admins manage links.
    assert!(c.create_group_invite_link(gid.clone(), true, 0, 0).is_err());
    assert!(c.group_invite_link(gid.clone()).unwrap().is_none());
    let link = a.create_group_invite_link(gid.clone(), true, 0, 0).unwrap();
    assert!(link.code.starts_with("hopg1."));
    assert!(link.approval && link.open);
    assert_eq!(
        a.group_invite_link(gid.clone()).unwrap(),
        Some(link.clone())
    );

    let n = node(&mut net);
    let p = n.group_link_preview(link.code.clone()).unwrap();
    assert_eq!(p.group_id, gid);
    assert_eq!(p.name, "Allotment");
    assert_eq!(p.member_count, 2);
    assert!(p.approval);
    assert_eq!(p.admin.feed, a.feed_id());
    assert_eq!(p.state, GroupJoinState::None);

    assert_eq!(
        n.join_group_by_link(link.code.clone()).unwrap(),
        GroupJoinState::Requested
    );
    assert_eq!(
        n.group_link_preview(link.code.clone()).unwrap().state,
        GroupJoinState::Requested
    );
    assert_eq!(n.pending_group_joins().unwrap().len(), 1);
    // Asked, not in: the group is not a chat on N's phone yet.
    assert!(n.groups().unwrap().is_empty());

    // The request reaches A although nobody replicates N's feed.
    assert!(
        wait_until(T, || requests(&a, &gid) == vec![n.feed_id()]).is_some(),
        "the admin never got the request"
    );
    assert!(wait_until(T, || rec.any(|e| matches!(
        e,
        HopEvent::GroupJoinRequested { group_id, from, .. } if *group_id == gid && from.feed == n.feed_id()
    )))
    .is_some());
    // Not a member until approved; members do not see requests.
    assert!(!is_member(&n, &gid));
    assert!(requests(&c, &gid).is_empty());

    a.approve_group_join(gid.clone(), n.feed_id()).unwrap();
    assert!(
        wait_until(T, || is_member(&n, &gid)).is_some(),
        "approved, but never got the group"
    );
    assert!(requests(&a, &gid).is_empty());
    assert!(n.pending_group_joins().unwrap().is_empty());
    assert_eq!(a.group_invite_link(gid.clone()).unwrap().unwrap().uses, 1);
    // The other member sees the newcomer join, the newcomer reads the group.
    assert!(wait_until(T, || has_member(&c, &gid, &n)).is_some());
    c.send_group_message(gid.clone(), "welcome".into()).unwrap();
    assert!(wait_until(T, || reads(&n, &gid, "welcome")).is_some());
    // A member, not a friend.
    for (x, y) in [(&n, &a), (&n, &c), (&a, &n), (&c, &n)] {
        assert!(!follows(x, y));
    }
}

#[test]
fn an_open_link_lets_people_straight_in_and_revoking_stops_it() {
    let mut net = Net::new();
    let (a, c, gid) = group(&mut net);
    let link = a
        .create_group_invite_link(gid.clone(), false, 0, 0)
        .unwrap();
    assert!(!link.approval);
    let n = node(&mut net);
    assert!(!n.group_link_preview(link.code.clone()).unwrap().approval);
    n.join_group_by_link(link.code.clone()).unwrap();
    assert!(
        wait_until(T, || is_member(&n, &gid)).is_some(),
        "never let in through the open link"
    );
    assert!(wait_until(T, || has_member(&c, &gid, &n)).is_some());
    assert_eq!(
        n.join_group_by_link(link.code.clone()).unwrap(),
        GroupJoinState::Member
    );

    // Revoked: a later request is not taken.
    a.revoke_group_invite_link(gid.clone()).unwrap();
    assert!(a.group_invite_link(gid.clone()).unwrap().is_none());
    let late = node(&mut net);
    late.join_group_by_link(link.code.clone()).unwrap();
    assert!(wait_until(T, || holds(&a, &late)).is_some());
    std::thread::sleep(std::time::Duration::from_secs(2));
    assert!(!is_member(&late, &gid));
    assert!(!has_member(&a, &gid, &late));
    assert!(requests(&a, &gid).is_empty());
}

#[test]
fn declining_hides_the_request_and_a_new_link_replaces_the_old() {
    let mut net = Net::new();
    let (a, _c, gid) = group(&mut net);
    let old = a.create_group_invite_link(gid.clone(), true, 0, 0).unwrap();
    let n = node(&mut net);
    n.join_group_by_link(old.code.clone()).unwrap();
    assert!(wait_until(T, || requests(&a, &gid) == vec![n.feed_id()]).is_some());
    a.decline_group_join(gid.clone(), n.feed_id()).unwrap();
    assert!(requests(&a, &gid).is_empty());
    assert!(a.approve_group_join(gid.clone(), n.feed_id()).is_err());

    // A new link (here: no approval) replaces the old one.
    let new = a
        .create_group_invite_link(gid.clone(), false, 0, 1)
        .unwrap();
    assert_ne!(new.code, old.code);
    let m = node(&mut net);
    m.join_group_by_link(old.code.clone()).unwrap();
    assert!(wait_until(T, || holds(&a, &m)).is_some());
    std::thread::sleep(std::time::Duration::from_secs(2));
    assert!(!is_member(&m, &gid), "the old link still worked");
    m.join_group_by_link(new.code.clone()).unwrap();
    assert!(wait_until(T, || is_member(&m, &gid)).is_some());
    // One use only.
    let link = a.group_invite_link(gid.clone()).unwrap().unwrap();
    assert_eq!(link.uses, 1);
    assert!(!link.open);
}

#[test]
fn bad_links_are_refused() {
    let mut net = Net::new();
    let (a, _c, gid) = group(&mut net);
    assert!(
        a.group_link_preview("hopg1.abcdefghijklmnop".into())
            .is_err()
    );
    assert!(
        a.join_group_by_link("hop1.abcdefghijklmnop".into())
            .is_err()
    );
    let link = a.create_group_invite_link(gid.clone(), true, 0, 0).unwrap();
    // My own group's link.
    assert_eq!(
        a.join_group_by_link(link.code.clone()).unwrap(),
        GroupJoinState::Member
    );
    // Expiry must be in the future.
    assert!(a.create_group_invite_link(gid.clone(), true, 1, 0).is_err());
    // A damaged code.
    let mut damaged = link.code.clone();
    damaged.truncate(damaged.len() - 5);
    assert!(a.group_link_preview(damaged).is_err());
}

/// profile (#97): a public group shows up for the admin's friends' friends,
/// they join from there, and making it private takes it off the list. A
/// private group is never listed.
#[test]
fn a_public_group_is_listed_around_its_admin_and_private_ones_never_are() {
    let mut net = Net::new();
    let (a, c, gid) = group(&mut net);
    // F: a friend of C, so A is a friend of a friend.
    let f = node(&mut net);
    c.follow(f.feed_id()).unwrap();
    f.follow(c.feed_id()).unwrap();
    assert!(
        wait_until(T, || holds(&f, &c) && holds(&f, &a)).is_some(),
        "F holds A's feed through C"
    );

    // Private by default: nothing listed, and only admins can change it.
    assert!(!a.group_public(gid.clone()).unwrap());
    assert!(c.set_group_public(gid.clone(), true).is_err());
    assert!(f.public_groups(50).unwrap().is_empty());

    // A makes it public: a link that asks for approval is made and listed.
    a.set_group_public(gid.clone(), true).unwrap();
    assert!(a.group_public(gid.clone()).unwrap());
    assert!(
        a.group_invite_link(gid.clone())
            .unwrap()
            .is_some_and(|l| l.approval)
    );
    assert!(
        wait_until(T, || c.group_public(gid.clone()).unwrap()).is_some(),
        "members see it"
    );
    assert!(
        wait_until(T, || f
            .public_groups(50)
            .unwrap()
            .iter()
            .any(|g| g.group_id == gid))
        .is_some(),
        "F finds the group"
    );
    let listed = f.public_groups(50).unwrap().remove(0);
    assert_eq!(listed.name, "Allotment");
    assert_eq!(listed.member_count, 2);
    assert!(listed.approval);
    assert_eq!(listed.listed_by.feed, a.feed_id());
    assert_eq!(listed.state, GroupJoinState::None);

    // F asks from Discover; A approves; F is in.
    assert_eq!(
        f.join_group_by_link(listed.code.clone()).unwrap(),
        GroupJoinState::Requested
    );
    assert_eq!(
        f.public_groups(50).unwrap()[0].state,
        GroupJoinState::Requested
    );
    assert!(wait_until(T, || requests(&a, &gid) == vec![f.feed_id()]).is_some());
    a.approve_group_join(gid.clone(), f.feed_id()).unwrap();
    assert!(wait_until(T, || is_member(&f, &gid)).is_some());
    assert!(
        wait_until(T, || f.public_groups(50).unwrap().first().is_some_and(
            |g| g.state == GroupJoinState::Member && g.member_count == 3
        ))
        .is_some()
    );

    // A new link is listed in place of the old one.
    let old = listed.code;
    let new = a
        .create_group_invite_link(gid.clone(), false, 0, 0)
        .unwrap();
    assert!(
        wait_until(T, || c
            .public_groups(50)
            .unwrap()
            .iter()
            .any(|g| g.code == new.code && !g.approval))
        .is_some()
    );
    assert!(c.public_groups(50).unwrap().iter().all(|g| g.code != old));

    // Private again: off everyone's list; the link still works if shared.
    a.set_group_public(gid.clone(), false).unwrap();
    assert!(wait_until(T, || c.public_groups(50).unwrap().is_empty()).is_some());
    assert!(wait_until(T, || !c.group_public(gid.clone()).unwrap()).is_some());
    assert!(a.group_invite_link(gid.clone()).unwrap().is_some());

    // Public again, then the link turned off: off the list too.
    a.set_group_public(gid.clone(), true).unwrap();
    assert!(wait_until(T, || !c.public_groups(50).unwrap().is_empty()).is_some());
    a.revoke_group_invite_link(gid.clone()).unwrap();
    assert!(wait_until(T, || c.public_groups(50).unwrap().is_empty()).is_some());
}
