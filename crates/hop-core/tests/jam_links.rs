//! jam (#130): links to a Jam, and private Jams. The link names the room and
//! who shared it; the sharer's phone decides, when it is opened, whether it
//! still lets anyone in. A private room is off every list and lets in only
//! people who have been in it or were invited while it is private. Over real
//! iroh endpoints on localhost.

mod common;

use std::sync::Arc;

use common::*;
use hop_core::{ChatItemView, HopNode, JamCommand, JamView};

fn node(net: &mut Net) -> Arc<HopNode> {
    let n = net.node();
    n.post("hello".into(), None, None).unwrap();
    n
}

fn friends(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(a, b) && holds(b, a)).is_some());
}

fn are_friends(a: &HopNode, b: &HopNode) -> bool {
    let fa = a.feed_id();
    let fb = b.feed_id();
    a.friends(fa.clone())
        .is_ok_and(|v| v.iter().any(|p| p.feed == fb))
        && b.friends(fb).is_ok_and(|v| v.iter().any(|p| p.feed == fa))
}

fn jam(n: &HopNode) -> Option<JamView> {
    n.jam_current().unwrap()
}

fn invite(n: &HopNode, chat: &str) -> Option<ChatItemView> {
    n.chat_messages(chat.to_string(), 200)
        .unwrap_or_default()
        .into_iter()
        .rev()
        .find(|i| i.jam.is_some())
}

fn err(r: Result<JamView, hop_core::HopError>) -> String {
    r.expect_err("expected a refusal").to_string()
}

#[test]
fn a_link_lets_a_stranger_in_and_makes_them_friends() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    let v = a
        .jam_start_personal("Late night".into(), false, true)
        .unwrap();
    assert!(v.can_share && !v.is_private);
    let code = a.jam_share_link(false).unwrap();
    assert!(code.starts_with("hopj1."));
    // The same link until a new one is asked for.
    assert_eq!(a.jam_share_link(false).unwrap(), code);

    let p = b.jam_link_preview(code.clone()).unwrap();
    assert_eq!(p.room, v.room);
    assert_eq!(p.title, "Late night");
    assert_eq!(p.from.feed, a.feed_id());
    assert!(!p.friends && !p.joined);

    let j = b.jam_join_link(code.clone()).unwrap();
    assert_eq!(j.room, v.room);
    assert!(
        wait_until(T, || are_friends(&a, &b)).is_some(),
        "opening the link made them friends"
    );
    assert!(wait_until(T, || jam(&a).is_some_and(|j| j.members.len() == 2)).is_some());
    assert!(b.jam_link_preview(code).unwrap().joined);
}

#[test]
fn a_new_link_turns_the_old_one_off() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    let c = node(&mut net);
    a.jam_start_personal("Jam".into(), false, true).unwrap();
    let old = a.jam_share_link(false).unwrap();
    let new = a.jam_share_link(true).unwrap();
    assert_ne!(old, new);
    let e = err(b.jam_join_link(old));
    assert!(e.contains("doesn't work anymore"), "{e}");
    assert!(jam(&b).is_none());
    // Turned down: no friendship either.
    assert!(!are_friends(&a, &b));
    c.jam_join_link(new).unwrap();
}

#[test]
fn only_people_with_control_share_links() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    friends(&a, &b);
    a.follow(b.feed_id()).unwrap();
    let chat = b.feed_id();
    a.jam_start(chat.clone(), "Chat Jam".into()).unwrap();
    let card =
        wait_until(T, || invite(&b, &a.feed_id()).is_some()).and_then(|_| invite(&b, &a.feed_id()));
    b.jam_join(a.feed_id(), card.unwrap().id).unwrap();
    a.jam_set_control(hop_core::JamControlMode::HostOnly)
        .unwrap();
    assert!(wait_until(T, || jam(&b).is_some_and(|j| !j.can_share)).is_some());
    let e = b.jam_share_link(false).unwrap_err().to_string();
    assert!(e.contains("only people who can control"), "{e}");
    assert!(jam(&a).unwrap().can_share);
}

#[test]
fn an_ended_jam_says_so() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    a.jam_start_personal("Jam".into(), false, true).unwrap();
    let code = a.jam_share_link(false).unwrap();
    a.jam_leave(true);
    assert!(wait_until(T, || jam(&a).is_none()).is_some());
    let e = err(b.jam_join_link(code));
    assert!(e.contains("ended"), "{e}");
}

#[test]
fn private_hides_the_jam_and_refuses_new_people_but_members_stay() {
    let mut net = Net::new();
    let a = node(&mut net);
    let member = node(&mut net);
    let friend = node(&mut net);
    let stranger = node(&mut net);
    let invited = node(&mut net);
    friends(&a, &friend);
    friends(&a, &invited);
    let v = a.jam_start_personal("Jam".into(), true, true).unwrap();
    let code = a.jam_share_link(false).unwrap();
    member.jam_join_link(code.clone()).unwrap();
    for f in [&friend, &invited] {
        assert!(
            wait_until(T, || f
                .friends_jams()
                .unwrap()
                .iter()
                .any(|j| j.room == v.room))
            .is_some(),
            "listed for friends while public"
        );
    }

    a.jam_command(JamCommand::SetPrivate { on: true }).unwrap();
    let mine = jam(&a).unwrap();
    assert!(mine.is_private && !mine.can_share);
    assert!(a.jam_share_link(false).is_err(), "no links while private");
    // Off the friend's list within seconds, and the member sees the lock.
    assert!(
        wait_until(T, || !friend
            .friends_jams()
            .unwrap()
            .iter()
            .any(|j| j.room == v.room))
        .is_some(),
        "hidden from friends once private"
    );
    assert!(wait_until(T, || jam(&member).is_some_and(|j| j.is_private)).is_some());
    // New people are turned away; the link says why.
    let e = err(stranger.jam_join_link(code.clone()));
    assert!(e.contains("private"), "{e}");
    let e = err(friend.jam_join_friend(a.feed_id()));
    assert!(e.contains("ended") || e.contains("private"), "{e}");
    // Someone invited while it is private gets in with their card: their
    // phone knows the room is private (it's off their list), but the card
    // came after, so it offers Join.
    assert!(
        wait_until(T, || !invited
            .friends_jams()
            .unwrap()
            .iter()
            .any(|j| j.room == v.room))
        .is_some()
    );
    a.jam_invite(invited.feed_id()).unwrap();
    assert!(wait_until(T, || invite(&invited, &a.feed_id()).is_some()).is_some());
    let card = invite(&invited, &a.feed_id()).unwrap();
    assert!(
        !card.jam.as_ref().unwrap().is_private,
        "an invite made while private"
    );
    invited.jam_join(a.feed_id(), card.id).unwrap();
    // The member who was in stays.
    assert!(jam(&member).is_some_and(|j| j.room == v.room));

    // Public again: listed, and the link works.
    a.jam_command(JamCommand::SetPrivate { on: false }).unwrap();
    assert!(
        wait_until(T, || friend
            .friends_jams()
            .unwrap()
            .iter()
            .any(|j| j.room == v.room))
        .is_some(),
        "listed again"
    );
    // The link from before stays off; sharing again makes a fresh one that works.
    let e = err(stranger.jam_join_link(code.clone()));
    assert!(e.contains("doesn't work anymore"), "{e}");
    let fresh = a.jam_share_link(false).unwrap();
    assert_ne!(fresh, code);
    stranger.jam_join_link(fresh).unwrap();
}

#[test]
fn a_private_chat_jam_card_cannot_be_joined() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    let c = node(&mut net);
    friends(&a, &b);
    friends(&a, &c);
    // A starts a Jam in its chat with B, then shares the card with C too.
    a.jam_start(b.feed_id(), "Chat Jam".into()).unwrap();
    a.jam_invite(c.feed_id()).unwrap();
    assert!(wait_until(T, || invite(&c, &a.feed_id()).is_some()).is_some());
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    // B joins while it's public.
    b.jam_join(a.feed_id(), invite(&b, &a.feed_id()).unwrap().id)
        .unwrap();
    a.jam_command(JamCommand::SetPrivate { on: true }).unwrap();
    // C's card turns private (no Join) within seconds; joining is refused.
    assert!(
        wait_until(T, || invite(&c, &a.feed_id())
            .and_then(|i| i.jam)
            .is_some_and(|j| j.is_private && !j.ended))
        .is_some(),
        "C's card says private"
    );
    let e = err(c.jam_join(a.feed_id(), invite(&c, &a.feed_id()).unwrap().id));
    assert!(e.contains("private"), "{e}");
    // B, in it, doesn't see its own card as private.
    assert!(jam(&b).is_some_and(|j| j.is_private));
}
