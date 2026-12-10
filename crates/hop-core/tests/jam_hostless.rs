//! jam (0.9, #90): rooms without an owner phone. Every change is a signed
//! event every member holds; host and control are roles every phone checks.
//! Over real iroh endpoints on localhost.

mod common;

use std::sync::Arc;
use std::time::Duration;

use common::*;
use hop_core::{
    ChatItemView, HopNode, JamCommand, JamControlMode, JamTrackInput, JamView, NodeConfig,
};

/// Long enough for a silent phone to be marked gone (20 s and a stagger).
const GONE: Duration = Duration::from_secs(60);

fn node(net: &mut Net) -> Arc<HopNode> {
    let n = net.node();
    n.post("hello".into(), None, None).unwrap();
    n
}

/// A phone that speaks Jam like 0.8 (`hop/jam/2`, one host).
fn node_0_8(net: &mut Net) -> Arc<HopNode> {
    let dir = net.dir();
    let mut opts = net.opts(false);
    opts.net.as_mut().unwrap().jam_legacy_only = true;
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

fn invite(n: &HopNode, chat: &str) -> Option<ChatItemView> {
    n.chat_messages(chat.to_string(), 200)
        .unwrap_or_default()
        .into_iter()
        .rev()
        .find(|i| i.jam.is_some())
}

fn track(v: &str, title: &str) -> JamTrackInput {
    JamTrackInput {
        video_id: v.into(),
        title: title.into(),
        artist: "Artist".into(),
        duration_ms: 240_000,
    }
}

fn jam(n: &HopNode) -> Option<JamView> {
    n.jam_current().unwrap()
}

fn videos(v: &JamView) -> Vec<String> {
    v.queue.iter().map(|t| t.video_id.clone()).collect()
}

/// The same room: queue, track, play state, host and people.
fn same(a: &HopNode, b: &HopNode) -> bool {
    match (jam(a), jam(b)) {
        (Some(x), Some(y)) => {
            x.room == y.room
                && videos(&x) == videos(&y)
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
fn the_host_drops_and_the_rest_stay_one_room_with_one_host() {
    let mut net = Net::new();
    let (a, b, c, d) = (
        node(&mut net),
        node(&mut net),
        node(&mut net),
        node(&mut net),
    );
    group_jam(&[&a, &b, &c, &d]);
    c.jam_command(JamCommand::Add {
        tracks: vec![track("aaaaaaaaaaa", "One"), track("bbbbbbbbbbb", "Two")],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c, &d])
            && jam(&d).unwrap().queue.len() == 2)
        .is_some()
    );
    assert!(jam(&a).unwrap().am_host);

    // The host's phone dies (no goodbye). B, C and D all stop hearing it at once.
    let t0 = std::time::Instant::now();
    a.jam_vanish();
    a.stop();
    assert!(
        wait_until(GONE, || all_same(&[&b, &c, &d])
            && jam(&b).is_some_and(|v| v.am_host && v.members.len() == 3)
            && jam(&c)
                .is_some_and(|v| !v.am_host && v.host.feed == b.feed_id())
            && jam(&d)
                .is_some_and(|v| !v.am_host && v.host.feed == b.feed_id()))
        .is_some(),
        "one room, hosted by the earliest joiner still there: {:?} {:?} {:?}",
        jam(&b).map(|v| (v.host.feed, v.members.len())),
        jam(&c).map(|v| (v.host.feed, v.members.len())),
        jam(&d).map(|v| (v.host.feed, v.members.len())),
    );
    assert!(
        t0.elapsed() >= Duration::from_secs(15),
        "the host was given up on only after it went silent, not told it left"
    );
    // Exactly one phone thinks it hosts.
    let hosts = [&b, &c, &d]
        .iter()
        .filter(|n| jam(n).unwrap().am_host)
        .count();
    assert_eq!(hosts, 1);
    // And it is still one room: what D does reaches B and C.
    d.jam_command(JamCommand::Next).unwrap();
    let second = jam(&b).unwrap().queue[1].id;
    assert!(
        wait_until(T, || all_same(&[&b, &c, &d])
            && jam(&c).unwrap().current == Some(second))
        .is_some()
    );
}

#[test]
fn members_without_control_cannot_change_the_player() {
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    group_jam(&[&a, &b, &c]);
    a.jam_command(JamCommand::Add {
        tracks: vec![track("aaaaaaaaaaa", "One"), track("bbbbbbbbbbb", "Two")],
        play_next: false,
    })
    .unwrap();
    assert!(wait_until(T, || all_same(&[&a, &b, &c]) && jam(&c).unwrap().playing).is_some());

    a.jam_set_control(JamControlMode::HostOnly).unwrap();
    assert!(
        wait_until(T, || [&b, &c]
            .iter()
            .all(|n| jam(n).is_some_and(|v| v.control
                == JamControlMode::HostOnly
                && !v.can_control)))
        .is_some()
    );
    // Refused before anything is sent, and the room does not move.
    assert!(b.jam_command(JamCommand::Pause).is_err());
    assert!(c.jam_command(JamCommand::Next).is_err());
    assert!(b.jam_set_control(JamControlMode::Everyone).is_err());
    std::thread::sleep(Duration::from_millis(800));
    assert!([&a, &b, &c].iter().all(|n| jam(n).unwrap().playing));
    assert!(all_same(&[&a, &b, &c]));
    // The host still can, and everyone follows.
    a.jam_command(JamCommand::Pause).unwrap();
    assert!(wait_until(T, || all_same(&[&a, &b, &c]) && !jam(&c).unwrap().playing).is_some());
    // Handing the host role over hands the control over with it.
    a.jam_make_host(c.feed_id()).unwrap();
    assert!(
        wait_until(T, || jam(&c).is_some_and(|v| v.am_host && v.can_control)
            && jam(&a).is_some_and(|v| !v.am_host && !v.can_control)
            && all_same(&[&a, &b, &c]))
        .is_some()
    );
    assert!(a.jam_command(JamCommand::Play).is_err());
    c.jam_command(JamCommand::Play).unwrap();
    assert!(wait_until(T, || all_same(&[&a, &b, &c]) && jam(&a).unwrap().playing).is_some());
}

#[test]
fn a_late_joiner_and_a_rejoiner_converge() {
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    friends(&a, &b);
    friends(&a, &c);
    friends(&b, &c);
    let g = a
        .create_group("Three".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    a.jam_start(g.id.clone(), "Later".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &g.id).is_some()).is_some());
    b.jam_join(g.id.clone(), invite(&b, &g.id).unwrap().id)
        .unwrap();
    b.jam_command(JamCommand::Add {
        tracks: vec![
            track("aaaaaaaaaaa", "One"),
            track("bbbbbbbbbbb", "Two"),
            track("ccccccccccc", "Three"),
        ],
        play_next: false,
    })
    .unwrap();
    // A skips once it has B's tracks (a skip it sent before them would rightly come first).
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.queue.len() == 3)).is_some());
    a.jam_command(JamCommand::Next).unwrap();
    a.jam_command(JamCommand::Pause).unwrap();
    a.jam_command(JamCommand::Seek {
        position_ms: 61_000,
    })
    .unwrap();
    assert!(
        wait_until(T, || same(&a, &b)
            && jam(&b).is_some_and(|v| !v.playing && v.position_ms == 61_000))
        .is_some()
    );

    // C arrives late: it gets the whole room at once.
    assert!(wait_until(T, || invite(&c, &g.id).is_some()).is_some());
    let v = c
        .jam_join(g.id.clone(), invite(&c, &g.id).unwrap().id)
        .unwrap();
    assert_eq!(v.queue.len(), 3);
    assert!(wait_until(T, || all_same(&[&a, &b, &c])).is_some());
    let v = jam(&c).unwrap();
    assert_eq!(v.position_ms, 61_000);
    assert_eq!(v.current, Some(v.queue[1].id));

    // B leaves and comes back through the invite: same room, nothing lost.
    b.jam_leave(false);
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == 2)).is_some());
    a.jam_command(JamCommand::Play).unwrap();
    b.jam_join(g.id.clone(), invite(&b, &g.id).unwrap().id)
        .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && jam(&b).is_some_and(|v| v.playing && v.members.len() == 3))
        .is_some()
    );
}

#[test]
fn the_room_goes_on_after_its_starter_leaves() {
    // #83: the invite's host is gone, the Jam is not.
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    friends(&a, &b);
    friends(&a, &c);
    friends(&b, &c);
    let g = a
        .create_group("Three".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    a.jam_start(g.id.clone(), "Keeps going".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &g.id).is_some()).is_some());
    b.jam_join(g.id.clone(), invite(&b, &g.id).unwrap().id)
        .unwrap();
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == 2)).is_some());
    a.jam_leave(false);
    assert!(
        wait_until(T, || jam(&b)
            .is_some_and(|v| v.am_host && v.members.len() == 1))
        .is_some()
    );
    // A's phone answers it has no such room; the room is on at B: C gets in.
    assert!(wait_until(T, || invite(&c, &g.id).is_some()).is_some());
    let card = invite(&c, &g.id).unwrap();
    assert!(!card.jam.as_ref().unwrap().ended);
    let v = c.jam_join(g.id.clone(), card.id.clone()).unwrap();
    assert_eq!(v.host.feed, b.feed_id());
    assert!(wait_until(T, || same(&b, &c) && jam(&b).unwrap().members.len() == 2).is_some());
    for n in [&a, &b, &c] {
        assert!(
            !invite(n, &g.id).unwrap().jam.unwrap().ended,
            "nobody's card says it ended"
        );
    }
    // Only an explicit end ends it.
    b.jam_leave(true);
    assert!(wait_until(T, || jam(&c).is_none()).is_some());
    for n in [&a, &b, &c] {
        assert!(wait_until(T, || invite(n, &g.id).is_some_and(|i| i.jam.unwrap().ended)).is_some());
    }
}

#[test]
fn a_0_8_phone_joins_a_0_9_room_through_a_bridge() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    let old = node_0_8(&mut net);
    group_jam(&[&a, &b, &old]);
    // The 0.8 phone sees the phone it joined through as host, and follows the room.
    old.jam_command(JamCommand::Add {
        tracks: vec![track("aaaaaaaaaaa", "One"), track("bbbbbbbbbbb", "Two")],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || {
            let (x, y, z) = (jam(&a), jam(&b), jam(&old));
            [&x, &y, &z]
                .iter()
                .all(|v| v.as_ref().is_some_and(|v| v.queue.len() == 2 && v.playing))
                && videos(x.as_ref().unwrap()) == videos(z.as_ref().unwrap())
        })
        .is_some(),
        "a 0.8 phone's add reaches everyone"
    );
    b.jam_command(JamCommand::Next).unwrap();
    assert!(
        wait_until(T, || jam(&old)
            .is_some_and(|v| v.current == Some(v.queue[1].id)))
        .is_some(),
        "and the room reaches it"
    );
}

#[test]
fn a_0_9_phone_joins_a_0_8_hosted_room() {
    let mut net = Net::new();
    let old = node_0_8(&mut net);
    let a = node(&mut net);
    group_jam(&[&old, &a]);
    a.jam_command(JamCommand::Add {
        tracks: vec![track("aaaaaaaaaaa", "One")],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || jam(&old).is_some_and(|v| v.queue.len() == 1)
            && jam(&a).is_some_and(
                |v| v.queue.len() == 1 && v.host.feed == old.feed_id()
            ))
        .is_some()
    );
    // The 0.8 host leaves: the 0.9 phone carries the room on (now without an owner).
    old.jam_leave(false);
    assert!(
        wait_until(T, || jam(&a)
            .is_some_and(|v| v.am_host && v.queue.len() == 1))
        .is_some()
    );
}

#[test]
fn a_0_8_phone_is_not_made_host_of_a_0_9_room() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    let old = node_0_8(&mut net);
    group_jam(&[&a, &b, &old]);
    // It can't check other phones' events, so it can't hold the role: refused, and said why.
    let err = a.jam_make_host(old.feed_id()).unwrap_err().to_string();
    assert!(err.contains("too old"), "{err}");
    // A 0.9 phone can.
    a.jam_make_host(b.feed_id()).unwrap();
    assert!(wait_until(T, || jam(&b).is_some_and(|v| v.am_host) && same(&a, &b)).is_some());
}
