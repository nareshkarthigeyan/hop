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

#[test]
fn a_song_no_player_finishes_ends_on_the_rooms_timeline() {
    // The host's app is hidden (its player is held back, its node kept on) and
    // the members' players stall at the very end: no player says the song
    // ended. The room's timeline still moves on to the next song.
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    group_jam(&[&a, &b, &c]);
    a.jam_command(JamCommand::Add {
        tracks: vec![
            song("aaaaaaaaaaa", "One", 4),
            song("bbbbbbbbbbb", "Two", 240),
            song("ccccccccccc", "Three", 240),
        ],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && jam(&c).is_some_and(|v| v.queue.len() == 3 && v.playing))
        .is_some()
    );
    a.jam_command(JamCommand::Seek { position_ms: 0 }).unwrap();
    let from = std::time::Instant::now();
    assert!(
        wait_until(Duration::from_secs(20), || [&a, &b, &c]
            .iter()
            .all(|n| playing_title(n).as_deref() == Some("Two")))
        .is_some(),
        "One ends with nobody saying so: {:?}",
        playing_title(&b)
    );
    // Not before a player a few seconds behind the room has played it out.
    assert!(
        from.elapsed() > Duration::from_secs(8),
        "{:?}",
        from.elapsed()
    );

    // And with the host gone quiet as well: the members move on without it.
    a.jam_command(JamCommand::Seek {
        position_ms: 236_000,
    })
    .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && jam(&c).unwrap().position_ms == 236_000)
        .is_some()
    );
    a.jam_freeze(true);
    let frozen_at = std::time::Instant::now();
    assert!(
        wait_until(Duration::from_secs(20), || [&b, &c]
            .iter()
            .all(|n| playing_title(n).as_deref() == Some("Three")))
        .is_some(),
        "Two ends without the host: {:?}",
        playing_title(&b)
    );
    assert!(
        frozen_at.elapsed() < Duration::from_secs(20),
        "before A was given up on"
    );
    a.jam_freeze(false);
}

/// Up next on `n` (track ids).
fn up_next(n: &HopNode) -> Vec<u32> {
    let v = jam(n).unwrap();
    let start = v
        .current
        .and_then(|c| v.queue.iter().position(|t| t.id == c))
        .map_or(0, |i| i + 1);
    v.queue[start..].iter().map(|t| t.id).collect()
}

/// What the app sends to turn shuffle off on `n`: the order the room had
/// before it, then whatever came since (`JamShuffle.restoreOrder`).
fn shuffle_off(n: &HopNode) -> JamCommand {
    let v = jam(n).unwrap();
    let upcoming = up_next(n);
    let mut order: Vec<u32> = v
        .unshuffled
        .iter()
        .copied()
        .filter(|id| upcoming.contains(id))
        .collect();
    order.extend(upcoming.iter().filter(|id| !v.unshuffled.contains(id)));
    JamCommand::SetShuffle { on: false, order }
}

/// Shuffle, its order to put back and Keep it going: the same everywhere.
fn same_modes(ns: &[&Arc<HopNode>]) -> bool {
    let modes = |n: &HopNode| jam(n).map(|v| (v.shuffle, v.unshuffled, v.keep_going));
    ns.windows(2).all(|w| modes(w[0]) == modes(w[1]))
}

#[test]
fn shuffle_and_keep_it_going_are_the_same_on_every_phone() {
    let mut net = Net::new();
    let (a, b, c, d) = (
        node(&mut net),
        node(&mut net),
        node(&mut net),
        node(&mut net),
    );
    // D is in the group but joins the Jam late.
    for x in [&b, &c, &d] {
        friends(&a, x);
    }
    friends(&b, &c);
    friends(&b, &d);
    friends(&c, &d);
    let g = a
        .create_group(
            "Jam group".into(),
            vec![b.feed_id(), c.feed_id(), d.feed_id()],
        )
        .unwrap()
        .id;
    a.jam_start(g.clone(), "Room".into()).unwrap();
    for n in [&b, &c] {
        assert!(wait_until(T, || invite(n, &g).is_some()).is_some());
        n.jam_join(g.clone(), invite(n, &g).unwrap().id).unwrap();
    }
    assert!(
        wait_until(T, || [&a, &b, &c]
            .iter()
            .all(|n| jam(n).is_some_and(|v| v.members.len() == 3)))
        .is_some()
    );
    a.jam_command(JamCommand::Add {
        tracks: ["One", "Two", "Three", "Four", "Five"]
            .iter()
            .enumerate()
            .map(|(i, t)| song(&format!("{i}aaaaaaaaaa"), t, 240))
            .collect(),
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && jam(&c).unwrap().queue.len() == 5)
        .is_some()
    );
    let before = up_next(&b);

    // B turns shuffle on: on for everyone, with the order it was in.
    let drawn: Vec<u32> = before.iter().rev().copied().collect();
    b.jam_command(JamCommand::SetShuffle {
        on: true,
        order: drawn.clone(),
    })
    .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && same_modes(&[&a, &b, &c])
            && jam(&a).unwrap().shuffle)
        .is_some()
    );
    assert_eq!(up_next(&a), drawn);
    assert_eq!(jam(&c).unwrap().unshuffled, before);

    // C, who didn't turn it on, turns it off: back to how it was, everywhere.
    c.jam_command(shuffle_off(&c)).unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && same_modes(&[&a, &b, &c])
            && !jam(&b).unwrap().shuffle)
        .is_some()
    );
    assert_eq!(up_next(&b), before);

    // B turns Keep it going on; then the room talks. D, joining now, gets only the
    // last 40 lines of chat, and has Keep it going on all the same.
    b.jam_command(JamCommand::SetKeepGoing { on: true })
        .unwrap();
    for i in 0..50 {
        a.jam_chat(format!("line {i}")).unwrap();
    }
    assert!(wait_until(T, || jam(&c).is_some_and(|v| v.keep_going)).is_some());
    assert!(wait_until(T, || invite(&d, &g).is_some()).is_some());
    d.jam_join(g.clone(), invite(&d, &g).unwrap().id).unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c, &d])
            && same_modes(&[&a, &b, &c, &d])
            && jam(&d).unwrap().keep_going)
        .is_some()
    );
    // Off again, by someone else.
    a.jam_command(JamCommand::SetKeepGoing { on: false })
        .unwrap();
    assert!(
        wait_until(T, || [&a, &b, &c, &d]
            .iter()
            .all(|n| !jam(n).unwrap().keep_going))
        .is_some()
    );
}

#[test]
fn a_shuffle_an_add_and_keep_it_going_at_a_song_end_all_land() {
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    group_jam(&[&a, &b, &c]);
    a.jam_command(JamCommand::Add {
        tracks: vec![
            song("aaaaaaaaaaa", "One", 10),
            song("bbbbbbbbbbb", "Two", 240),
            song("ccccccccccc", "Three", 240),
            song("ddddddddddd", "Four", 240),
        ],
        play_next: false,
    })
    .unwrap();
    a.jam_command(JamCommand::SetKeepGoing { on: true })
        .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && same_modes(&[&a, &b, &c])
            && jam(&c).is_some_and(|v| v.queue.len() == 4 && v.keep_going))
        .is_some()
    );
    a.jam_command(JamCommand::Seek { position_ms: 0 }).unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && jam(&c).unwrap().position_ms == 0)
        .is_some()
    );

    // When One ends, at once: every player says so, B turns shuffle on with
    // the order it sees, C adds a song, and A (the acting host) adds Keep it
    // going's suggestions.
    let drawn: Vec<u32> = up_next(&b).into_iter().rev().collect();
    let at = ends_at(&b);
    let go = std::sync::Barrier::new(3);
    let one = jam(&a).unwrap().current.unwrap();
    let wait = || {
        let ms = at - now_ms();
        if ms > 0 {
            std::thread::sleep(Duration::from_millis(ms as u64));
        }
        go.wait();
    };
    std::thread::scope(|s| {
        s.spawn(|| {
            wait();
            b.jam_command(JamCommand::SetShuffle {
                on: true,
                order: drawn.clone(),
            })
            .unwrap();
            b.jam_command(JamCommand::Ended { item: one }).unwrap();
        });
        s.spawn(|| {
            wait();
            c.jam_command(JamCommand::Add {
                tracks: vec![song("eeeeeeeeeee", "Five", 240)],
                play_next: false,
            })
            .unwrap();
            c.jam_command(JamCommand::Ended { item: one }).unwrap();
        });
        s.spawn(|| {
            wait();
            a.jam_command(JamCommand::Ended { item: one }).unwrap();
            a.jam_command(JamCommand::Add {
                tracks: ["Six", "Seven", "Eight"]
                    .iter()
                    .enumerate()
                    .map(|(i, t)| song(&format!("{i}ffffffffff"), t, 240))
                    .collect(),
                play_next: false,
            })
            .unwrap();
        });
    });
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && same_modes(&[&a, &b, &c])
            && jam(&a).is_some_and(|v| v.queue.len() == 8))
        .is_some(),
        "{:?}\n{:?}\n{:?}",
        jam(&a).map(|v| (titles(&v), v.current, v.shuffle, v.unshuffled)),
        jam(&b).map(|v| (titles(&v), v.current, v.shuffle, v.unshuffled)),
        jam(&c).map(|v| (titles(&v), v.current, v.shuffle, v.unshuffled)),
    );
    let v = jam(&a).unwrap();
    let mut all = titles(&v);
    all.sort();
    assert_eq!(
        all,
        [
            "Eight", "Five", "Four", "One", "Seven", "Six", "Three", "Two"
        ],
        "nothing lost, nothing twice"
    );
    assert!(v.shuffle && v.keep_going);
    assert_eq!(titles(&v)[0], "One", "One played first");
    assert_ne!(playing_title(&a).as_deref(), Some("One"), "and ended once");
    assert_eq!(v.queue[1].id, v.current.unwrap(), "the next song plays");

    // Whoever turns shuffle off gets the order from before it, what came since after.
    let before = v.unshuffled.clone();
    c.jam_command(shuffle_off(&c)).unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && same_modes(&[&a, &b, &c])
            && !jam(&a).unwrap().shuffle)
        .is_some()
    );
    let up = up_next(&a);
    let kept: Vec<u32> = before.into_iter().filter(|id| up.contains(id)).collect();
    assert_eq!(up[..kept.len()], kept[..]);
    assert_eq!(jam(&a).unwrap().queue.len(), 8);
}

#[test]
fn a_0_9_1_phone_in_the_room_keeps_the_same_queue() {
    // C stands in for a 0.9.1 phone: it only sends what 0.9.1 sends (a plain
    // Shuffle, adds, its player's ends) and never sets a mode.
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    group_jam(&[&a, &b, &c]);
    a.jam_command(JamCommand::Add {
        tracks: ["One", "Two", "Three", "Four"]
            .iter()
            .enumerate()
            .map(|(i, t)| song(&format!("{i}aaaaaaaaaa"), t, 240))
            .collect(),
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && jam(&c).unwrap().queue.len() == 4)
        .is_some()
    );
    let before = up_next(&a);

    // A turns shuffle and Keep it going on: C's queue moves as the shuffle says, nothing more.
    let drawn: Vec<u32> = before.iter().rev().copied().collect();
    a.jam_command(JamCommand::SetShuffle {
        on: true,
        order: drawn.clone(),
    })
    .unwrap();
    a.jam_command(JamCommand::SetKeepGoing { on: true })
        .unwrap();
    assert!(wait_until(T, || all_same(&[&a, &b, &c]) && up_next(&c) == drawn).is_some());

    // C shuffles the 0.9.1 way and adds a song: the room's modes stay as they are.
    c.jam_command(JamCommand::Shuffle {
        order: before.clone(),
    })
    .unwrap();
    c.jam_command(JamCommand::Add {
        tracks: vec![song("eeeeeeeeeee", "Five", 240)],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || all_same(&[&a, &b, &c])
            && same_modes(&[&a, &b, &c])
            && jam(&b).unwrap().queue.len() == 5)
        .is_some()
    );
    let v = jam(&b).unwrap();
    assert!(v.shuffle && v.keep_going);
    assert_eq!(v.unshuffled, before);
    assert_eq!(
        up_next(&b),
        [&before[..], &[jam(&b).unwrap().queue[4].id]].concat()
    );

    // B turns shuffle off: the order from before A's shuffle, Five after it.
    b.jam_command(shuffle_off(&b)).unwrap();
    assert!(wait_until(T, || all_same(&[&a, &b, &c]) && !jam(&c).unwrap().shuffle).is_some());
    assert_eq!(&up_next(&c)[..before.len()], &before[..]);
    assert_eq!(titles(&jam(&c).unwrap()).last().unwrap(), "Five");
}
