//! jam (#129): a Jam with several people keeps going whoever drops out, and
//! what the room is set to (shuffle, Keep it going) is the same on every
//! phone. Over real iroh endpoints on localhost.

mod common;

use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use common::*;
use hop_core::{ChatItemView, HopNode, JamCommand, JamTrackInput, JamView};

/// Long enough for a silent phone to be marked gone (20 s and a stagger).
const GONE: Duration = Duration::from_secs(60);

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

fn invite(n: &HopNode, chat: &str) -> Option<ChatItemView> {
    n.chat_messages(chat.to_string(), 200)
        .unwrap_or_default()
        .into_iter()
        .rev()
        .find(|i| i.jam.is_some())
}

fn song(v: &str, title: &str, secs: u32) -> JamTrackInput {
    JamTrackInput {
        video_id: v.into(),
        title: title.into(),
        artist: "Artist".into(),
        duration_ms: secs * 1000,
    }
}

fn jam(n: &HopNode) -> Option<JamView> {
    n.jam_current().unwrap()
}

fn titles(v: &JamView) -> Vec<String> {
    v.queue.iter().map(|t| t.title.clone()).collect()
}

fn playing_title(n: &HopNode) -> Option<String> {
    let v = jam(n)?;
    let cur = v.current?;
    v.queue
        .iter()
        .find(|t| t.id == cur)
        .map(|t| t.title.clone())
}

/// The same room: queue, track, play state, host and people.
fn same(a: &HopNode, b: &HopNode) -> bool {
    match (jam(a), jam(b)) {
        (Some(x), Some(y)) => {
            x.room == y.room
                && titles(&x) == titles(&y)
                && x.current == y.current
                && x.playing == y.playing
                && x.position_ms == y.position_ms
                && x.host.feed == y.host.feed
                && x.members.len() == y.members.len()
        }
        _ => false,
    }
}

fn all_same(ns: &[&Arc<HopNode>]) -> bool {
    ns.windows(2).all(|w| same(w[0], w[1]))
}

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
}

/// When the song playing on `n` ends (this phone's clock, unix ms).
fn ends_at(n: &HopNode) -> i64 {
    let v = jam(n).unwrap();
    let cur = v.current.unwrap();
    let t = v.queue.iter().find(|t| t.id == cur).unwrap();
    v.at_ms + i64::from(t.duration_ms) - v.position_ms as i64
}

/// What `n`'s player does when the song playing ends: says so.
fn player_reports_the_end(n: &HopNode) {
    let at = ends_at(n);
    let wait = at - now_ms();
    if wait > 0 {
        std::thread::sleep(Duration::from_millis(wait as u64));
    }
    let item = jam(n).unwrap().current.unwrap();
    n.jam_command(JamCommand::Ended { item }).unwrap();
}

/// Everyone befriends everyone, `phones[0]` makes a group and starts a Jam in
/// it, and the others join in order.
fn group_jam(phones: &[&Arc<HopNode>]) -> String {
    for (i, a) in phones.iter().enumerate() {
        for b in &phones[i + 1..] {
            friends(a, b);
        }
    }
    let host = phones[0];
    let g = host
        .create_group(
            "Jam group".into(),
            phones[1..].iter().map(|n| n.feed_id()).collect(),
        )
        .unwrap();
    host.jam_start(g.id.clone(), "Room".into()).unwrap();
    for (i, n) in phones[1..].iter().enumerate() {
        assert!(wait_until(T, || invite(n, &g.id).is_some()).is_some());
        n.jam_join(g.id.clone(), invite(n, &g.id).unwrap().id)
            .unwrap();
        assert!(
            wait_until(T, || jam(host).is_some_and(|v| v.members.len() == i + 2)).is_some(),
            "{} joined",
            i + 2
        );
    }
    assert!(
        wait_until(T, || phones
            .iter()
            .all(|n| jam(n).is_some_and(|v| v.members.len() == phones.len())))
        .is_some()
    );
    g.id
}

#[test]
fn a_host_that_goes_silent_mid_song_stops_nothing() {
    // The premise of the owner's report: the host's phone goes quiet without
    // closing anything, so members' edits and the next song wait on it.
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    group_jam(&[&a, &b, &c]);
    a.jam_command(JamCommand::Add {
        tracks: vec![
            song("aaaaaaaaaaa", "One", 15),
            song("bbbbbbbbbbb", "Two", 240),
        ],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && jam(&c).is_some_and(|v| v.queue.len() == 2 && v.playing))
        .is_some()
    );
    assert!(jam(&a).unwrap().am_host);
    // From the top, so One ends 15 s from now: while A is silent but not yet given up on.
    a.jam_command(JamCommand::Seek { position_ms: 0 }).unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && jam(&c).unwrap().position_ms == 0)
        .is_some()
    );

    a.jam_freeze(true);
    let frozen_at = std::time::Instant::now();
    b.jam_command(JamCommand::Add {
        tracks: vec![song("ccccccccccc", "Three", 240)],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || jam(&c)
            .is_some_and(|v| titles(&v) == ["One", "Two", "Three"]))
        .is_some(),
        "B's song reaches C while the host is silent"
    );
    // B's screen is on: its player says when One ends.
    player_reports_the_end(&b);
    assert!(
        wait_until(T, || [&b, &c]
            .iter()
            .all(|n| playing_title(n).as_deref() == Some("Two")))
        .is_some(),
        "the next song plays: {:?} {:?}",
        playing_title(&b),
        playing_title(&c)
    );
    assert!(
        frozen_at.elapsed() < Duration::from_secs(20),
        "it moved on before A was given up on"
    );
    // A is given up on, and B (the earliest joiner still here) acts as host.
    assert!(
        wait_until(GONE, || jam(&b)
            .is_some_and(|v| v.am_host && v.members.len() == 2)
            && jam(&c).is_some_and(|v| v.host.feed == b.feed_id()))
        .is_some()
    );

    // A comes back: it catches up and is one room with them again.
    a.jam_freeze(false);
    assert!(
        wait_until(GONE, || all_same(&[&a, &b, &c])
            && jam(&a).is_some_and(
                |v| v.members.len() == 3 && titles(&v) == ["One", "Two", "Three"]
            ))
        .is_some(),
        "A rejoins: {:?} / {:?}",
        jam(&a).map(|v| (titles(&v), v.current, v.members.len())),
        jam(&b).map(|v| (titles(&v), v.current, v.members.len())),
    );
    assert_eq!(playing_title(&a).as_deref(), Some("Two"));
}
