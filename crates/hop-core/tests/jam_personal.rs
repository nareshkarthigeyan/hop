//! jam (#92): personal Jams. Friends see I'm in one (sealed to them) and can
//! join; others can't read it. Over real iroh endpoints on localhost.

mod common;

use std::sync::Arc;

use common::*;
use hop_core::{HopNode, JamCommand, JamTrackInput};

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

fn track(v: &str, title: &str) -> JamTrackInput {
    JamTrackInput {
        video_id: v.into(),
        title: title.into(),
        artist: "Artist".into(),
        duration_ms: 240_000,
    }
}

#[test]
fn friends_see_a_personal_jam_and_join_it() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    let c = node(&mut net);
    friends(&a, &b);
    // C follows A but A doesn't follow back: not a friend.
    c.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&c, &a)).is_some());
    let a_feed = a.feed_id();

    let v = a
        .jam_start_personal("Late night".into(), true, true)
        .unwrap();
    assert!(v.personal);
    assert_eq!(v.chat, "");
    a.jam_command(JamCommand::Add {
        tracks: vec![track("dQw4w9WgXcQ", "Song one")],
        play_next: false,
    })
    .unwrap();

    // B sees it, with what's playing (from the sealed relay records).
    let playing = |n: &HopNode| {
        n.friends_jams()
            .unwrap()
            .into_iter()
            .find(|j| j.track.as_ref().is_some_and(|t| t.title == "Song one"))
    };
    assert!(
        wait_until(T, || playing(&b).is_some()).is_some(),
        "B sees A's Jam and its song"
    );
    let seen = playing(&b).unwrap();
    assert_eq!(seen.host.feed, a_feed);
    assert_eq!(seen.title, "Late night");
    assert!(seen.can_join);
    assert!(!seen.joined);

    // C holds A's feed (and the announcement) but can't open it.
    assert!(wait_until(T, || has_post(&c, &a_feed, "hello")).is_some());
    assert!(c.friends_jams().unwrap().is_empty());
    assert!(c.jam_join_friend(a_feed.clone()).is_err());

    // B joins and lands in the same room.
    let j = b.jam_join_friend(a_feed).unwrap();
    assert_eq!(j.room, v.room);
    assert!(j.personal);
    assert!(
        wait_until(T, || b.jam_current().unwrap().is_some_and(|x| x
            .queue
            .len()
            == 1
            && x.members.len() == 2))
        .is_some()
    );
    assert!(
        wait_until(T, || b
            .friends_jams()
            .unwrap()
            .first()
            .is_some_and(|f| f.joined))
        .is_some()
    );
}

#[test]
fn a_jam_friends_cant_join_is_only_shown() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    friends(&a, &b);
    a.jam_start_personal("Focus".into(), false, true).unwrap();
    assert!(
        wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some(),
        "B sees it"
    );
    assert!(!b.friends_jams().unwrap()[0].can_join);
    assert!(b.jam_join_friend(a.feed_id()).is_err());
}

#[test]
fn a_hidden_jam_is_not_announced_and_an_ended_one_goes_away() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    friends(&a, &b);
    a.jam_start_personal("Quiet".into(), true, false).unwrap();
    a.post("after".into(), None, None).unwrap();
    // A's later post arrives; no Jam with it.
    let a_feed = a.feed_id();
    assert!(wait_until(T, || has_post(&b, &a_feed, "after")).is_some());
    assert!(b.friends_jams().unwrap().is_empty());
    a.jam_leave(true);

    a.jam_start_personal("Loud".into(), true, true).unwrap();
    assert!(wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some());
    a.jam_leave(true);
    assert!(wait_until(T, || b.friends_jams().unwrap().is_empty()).is_some());
}
