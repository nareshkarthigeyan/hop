//! A chat or group Jam counts as live only while someone is in it. Its phones
//! say "still here" in the room while they are; an invite with nothing posted
//! in its room for the quiet window (its phones dropped out without a word:
//! killed, switched off, crashed) shows as ended. Over real iroh endpoints on
//! localhost, with a short quiet window.

mod common;

use std::sync::Arc;
use std::time::Duration;

use common::*;
use hop_core::{ChatItemView, HopNode, NodeConfig};

/// A node whose quiet window is `quiet` and which says "still here" every `again`.
fn node_timed(net: &mut Net, quiet: Duration, again: Duration) -> Arc<HopNode> {
    let dir = net.dir();
    let mut opts = net.opts(false);
    opts.jam_live_times = Some((quiet, again));
    let n = HopNode::open_with(&dir, NodeConfig::default(), opts).unwrap();
    n.start().unwrap();
    n.post("hello".into(), None, None).unwrap();
    n
}

fn friends(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(a, b) && holds(b, a)).is_some());
}

/// The newest Jam invite `n` holds in `chat`.
fn invite(n: &HopNode, chat: &str) -> Option<ChatItemView> {
    n.chat_messages(chat.to_string(), 200)
        .unwrap_or_default()
        .into_iter()
        .rev()
        .find(|i| i.jam.is_some())
}

fn ended(n: &HopNode, chat: &str) -> bool {
    invite(n, chat).is_some_and(|i| i.jam.unwrap().ended)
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

fn trio(
    quiet: Duration,
    again: Duration,
) -> (Net, Arc<HopNode>, Arc<HopNode>, Arc<HopNode>, String) {
    let mut net = Net::new();
    let a = node_timed(&mut net, quiet, again);
    let b = node_timed(&mut net, quiet, again);
    let c = node_timed(&mut net, quiet, again);
    friends(&a, &b);
    friends(&a, &c);
    friends(&b, &c);
    let g = a
        .create_group("Trio".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    (net, a, b, c, g.id)
}

#[test]
fn a_group_jam_whose_phones_all_vanished_ends_after_the_quiet_window() {
    let quiet = Duration::from_secs(4);
    let (_net, a, b, c, g) = trio(quiet, Duration::from_secs(1));
    a.jam_start(g.clone(), "Gone".into()).unwrap();
    for n in [&b, &c] {
        assert!(wait_until(T, || invite(n, &g).is_some()).is_some());
    }
    b.jam_join(g.clone(), invite(&b, &g).unwrap().id).unwrap();
    assert!(
        wait_until(T, || a
            .jam_current()
            .unwrap()
            .is_some_and(|j| j.members.len() == 2))
        .is_some()
    );
    // Their events reach the feeds first.
    std::thread::sleep(Duration::from_secs(2));
    assert!(!ended(&c, &g), "live while they are in it");

    // Both phones die: no Leave, no JamEnded.
    a.jam_vanish();
    b.jam_vanish();
    for n in [&a, &b, &c] {
        assert!(
            wait_until(T, || ended(n, &g)).is_some(),
            "everyone's card says it ended, the host's own too"
        );
    }
    // It can't be joined: the error says ended, so the app starts a new one instead.
    let err = c
        .jam_join(g.clone(), invite(&c, &g).unwrap().id)
        .unwrap_err()
        .to_string();
    assert!(err.contains("ended"), "{err}");
    assert!(c.jam_current().unwrap().is_none());

    // Starting a Jam there starts a fresh one, live on every phone.
    let fresh = c.jam_start(g.clone(), "Fresh".into()).unwrap();
    for n in [&a, &b, &c] {
        assert!(
            wait_until(T, || invite(n, &g).is_some_and(|i| i
                .jam
                .as_ref()
                .is_some_and(|j| j.room == fresh.room && !j.ended)))
            .is_some()
        );
    }
}

#[test]
fn a_group_jam_with_someone_in_it_stays_live() {
    let quiet = Duration::from_secs(4);
    let (_net, a, b, c, g) = trio(quiet, Duration::from_secs(1));
    a.jam_start(g.clone(), "Still here".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &g).is_some()).is_some());
    b.jam_join(g.clone(), invite(&b, &g).unwrap().id).unwrap();
    // The opener drops out without a word; B is still in it (and hosts it now).
    a.jam_vanish();
    assert!(wait_until(T, || invite(&c, &g).is_some()).is_some());
    // Nothing happens in the room, well past the quiet window: still live.
    assert!(
        holds_for(quiet * 2 + Duration::from_secs(1), || !ended(&c, &g)
            && !ended(&a, &g)),
        "C lost a Jam B is still in"
    );
    c.jam_join(g.clone(), invite(&c, &g).unwrap().id).unwrap();
    assert!(
        wait_until(T, || b
            .jam_current()
            .unwrap()
            .is_some_and(|j| j.members.len() == 2))
        .is_some()
    );
}

#[test]
fn my_own_chat_jam_ends_after_my_phone_dropped_out() {
    let quiet = Duration::from_secs(3);
    let mut net = Net::new();
    let a = node_timed(&mut net, quiet, Duration::from_secs(1));
    let b = node_timed(&mut net, quiet, Duration::from_secs(1));
    friends(&a, &b);
    a.jam_start(b.feed_id(), "Mine".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    std::thread::sleep(Duration::from_secs(2));
    assert!(!ended(&a, &b.feed_id()) && !ended(&b, &a.feed_id()));
    // The app is killed with the room.
    a.jam_vanish();
    assert!(
        wait_until(T, || ended(&a, &b.feed_id())).is_some(),
        "my own card ends"
    );
    assert!(wait_until(T, || ended(&b, &a.feed_id())).is_some());
    let err = a
        .jam_join(b.feed_id(), invite(&a, &b.feed_id()).unwrap().id)
        .unwrap_err()
        .to_string();
    assert!(err.contains("ended"), "{err}");
    // Start a Jam: a new one.
    let fresh = a.jam_start(b.feed_id(), "Again".into()).unwrap();
    assert!(
        wait_until(T, || invite(&b, &a.feed_id()).is_some_and(|i| i
            .jam
            .as_ref()
            .is_some_and(|j| j.room == fresh.room && !j.ended)))
        .is_some()
    );
}
