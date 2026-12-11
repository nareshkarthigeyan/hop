//! jam (#92): personal Jams. Friends see I'm in one (sealed to them) and can
//! join; others can't read it. Over real iroh endpoints on localhost.

mod common;

use std::sync::Arc;
use std::time::Duration;

use common::*;
use hop_core::{HopNode, JamCommand, JamTrackInput, NodeConfig};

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

/// A node whose friends' quiet Jams count as on for `quiet`, and which tells
/// its friends again that its own is on every `again`.
fn node_timed(net: &mut Net, quiet: Duration, again: Duration) -> Arc<HopNode> {
    let dir = net.dir();
    let mut opts = net.opts(false);
    opts.jam_live_times = Some((quiet, again));
    let n = HopNode::open_with(&dir, NodeConfig::default(), opts).unwrap();
    n.start().unwrap();
    n.post("hello".into(), None, None).unwrap();
    n
}

/// Holds for the whole of `d`, checked every 200 ms.
fn holds_for(d: Duration, mut f: impl FnMut() -> bool) -> bool {
    let end = std::time::Instant::now() + d;
    while std::time::Instant::now() < end {
        if !f() {
            return false;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    true
}

#[test]
fn a_quiet_jam_stays_on_while_its_host_is_in_it() {
    // #124: a Jam with nothing happening in it (no song yet, paused, one long
    // video) dropped off friends' Discover after the quiet window, though its
    // host was still in it. Now the host tells friends again while it's on.
    let quiet = Duration::from_secs(4);
    let mut net = Net::new();
    let a = node_timed(&mut net, quiet, Duration::from_secs(1));
    let b = node_timed(&mut net, quiet, Duration::from_secs(1));
    friends(&a, &b);
    a.jam_start_personal("Waiting for you".into(), true, true)
        .unwrap();
    assert!(wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some());
    // Well past the quiet window with nothing happening in the room: still on.
    assert!(
        holds_for(quiet * 2, || b.friends_jams().unwrap().len() == 1),
        "B lost A's quiet Jam"
    );
    assert!(
        b.jam_join_friend(a.feed_id()).is_ok(),
        "and B can still join it"
    );
}

#[test]
fn a_quiet_jam_nobody_vouches_for_drops_off() {
    // The other side: a host that doesn't say it again (a 0.9.0 phone, or one
    // that went away without ending it) drops off after the quiet window.
    let quiet = Duration::from_secs(3);
    let mut net = Net::new();
    let a = node_timed(&mut net, quiet, Duration::from_secs(3600));
    let b = node_timed(&mut net, quiet, Duration::from_secs(3600));
    friends(&a, &b);
    a.jam_start_personal("Gone quiet".into(), true, true)
        .unwrap();
    assert!(wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some());
    assert!(wait_until(T, || b.friends_jams().unwrap().is_empty()).is_some());
}

/// `n`'s own personal Jam as its list shows it.
fn own(n: &HopNode) -> Option<hop_core::FriendJamView> {
    n.friends_jams().unwrap().into_iter().find(|j| j.host.is_me)
}

#[test]
fn my_own_jam_is_listed_and_i_can_go_back_in_while_others_are_in_it() {
    // 0.9.1: a public personal Jam showed on friends' phones but never on its
    // opener's, so after leaving it there was no way back in.
    let quiet = Duration::from_secs(4);
    let mut net = Net::new();
    let a = node_timed(&mut net, quiet, Duration::from_secs(1));
    let b = node_timed(&mut net, quiet, Duration::from_secs(1));
    friends(&a, &b);
    let a_feed = a.feed_id();
    let v = a.jam_start_personal("Mine".into(), true, true).unwrap();
    assert!(
        wait_until(T, || own(&a).is_some_and(|j| j.joined && j.room == v.room)).is_some(),
        "A sees its own Jam, joined"
    );
    assert!(own(&a).unwrap().can_join);

    // B joins; A leaves. The room goes on with B, and A still sees it.
    assert!(wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some());
    b.jam_join_friend(a_feed.clone()).unwrap();
    let b_feed = b.feed_id();
    let with_b = |n: &HopNode| {
        n.friends_jams()
            .unwrap()
            .into_iter()
            .find(|j| j.room == v.room && j.listeners.iter().map(|p| &p.feed).eq([&b_feed]))
    };
    assert!(
        wait_until(T, || a
            .jam_current()
            .unwrap()
            .is_some_and(|j| j.members.len() == 2))
        .is_some()
    );
    a.jam_leave(false);
    assert!(
        wait_until(T, || with_b(&a).is_some_and(|j| !j.joined && j.host.is_me)).is_some(),
        "A still sees its Jam with B in it"
    );
    assert!(with_b(&b).is_some_and(|j| j.joined), "B too");
    // Nothing happens in it for well past the quiet window: B, hosting it
    // now, keeps it on for A (and A's friends).
    assert!(
        holds_for(quiet * 2, || with_b(&a).is_some()),
        "A's own Jam dropped off while B was still in it"
    );

    // A goes back in from the list.
    let back = a.jam_join_friend(a_feed).unwrap();
    assert_eq!(back.room, v.room);
    assert!(
        wait_until(T, || own(&a)
            .is_some_and(|j| j.joined && j.listeners.len() == 2))
        .is_some()
    );

    // Both leave: it's gone on both.
    a.jam_leave(false);
    b.jam_leave(false);
    assert!(
        wait_until(T, || own(&a).is_none()
            && b.friends_jams().unwrap().is_empty())
        .is_some(),
        "an empty room is not listed"
    );
}

#[test]
fn my_own_jam_goes_away_when_i_end_it() {
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    friends(&a, &b);
    a.jam_start_personal("Short".into(), false, true).unwrap();
    assert!(wait_until(T, || own(&a).is_some()).is_some());
    // Friends can't join this one, but I can (I hold its token).
    assert!(own(&a).unwrap().can_join);
    assert!(wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some());
    a.jam_leave(true);
    assert!(wait_until(T, || own(&a).is_none()).is_some());
    assert!(wait_until(T, || b.friends_jams().unwrap().is_empty()).is_some());
}

#[test]
fn a_room_its_opener_left_goes_quiet_when_its_last_member_vanishes() {
    // Nobody left to say "still here": it drops off after the quiet window.
    let quiet = Duration::from_secs(3);
    let mut net = Net::new();
    let a = node_timed(&mut net, quiet, Duration::from_secs(1));
    let b = node_timed(&mut net, quiet, Duration::from_secs(1));
    friends(&a, &b);
    a.jam_start_personal("Fades".into(), true, true).unwrap();
    assert!(wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some());
    b.jam_join_friend(a.feed_id()).unwrap();
    assert!(
        wait_until(T, || a
            .jam_current()
            .unwrap()
            .is_some_and(|j| j.members.len() == 2))
        .is_some()
    );
    a.jam_leave(false);
    assert!(wait_until(T, || own(&a).is_some_and(|j| !j.joined)).is_some());
    b.jam_vanish();
    assert!(wait_until(T, || own(&a).is_none()).is_some());
}

#[test]
fn my_jam_i_dropped_out_of_alone_is_not_listed() {
    // My phone left the room without a word (killed, restarted) and nobody
    // else was in it: no Rejoin that can't work.
    let mut net = Net::new();
    let a = node(&mut net);
    let b = node(&mut net);
    friends(&a, &b);
    a.jam_start_personal("Alone".into(), true, true).unwrap();
    assert!(wait_until(T, || own(&a).is_some_and(|j| j.joined)).is_some());
    // Its events reach my feed first (the relay flushes after a moment).
    std::thread::sleep(Duration::from_secs(3));
    a.jam_vanish();
    assert!(own(&a).is_none());
    assert!(a.jam_join_friend(a.feed_id()).is_err());
}

#[test]
fn my_own_jam_is_listed_before_i_have_friends() {
    let mut net = Net::new();
    let a = node(&mut net);
    a.jam_start_personal("First".into(), true, true).unwrap();
    assert!(wait_until(T, || own(&a).is_some_and(|j| j.joined)).is_some());
    a.jam_leave(false);
    assert!(wait_until(T, || own(&a).is_none()).is_some());
}
