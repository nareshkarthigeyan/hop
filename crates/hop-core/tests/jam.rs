//! jam: listening and watching together over real iroh endpoints on localhost.
//! Joining from an invite, command ordering and state sync, the room's chat,
//! token checks, host hand-off and the end of a room, with two and three people.

mod common;

use std::sync::{Arc, Mutex};

use common::*;
use hop_core::{
    ChatItemView, HopEvent, HopListener, HopNode, JamCommand, JamControlMode, JamTrackInput,
    JamView, NodeConfig,
};

struct Events(Arc<Mutex<Vec<HopEvent>>>);

impl HopListener for Events {
    fn on_event(&self, event: HopEvent) {
        self.0.lock().unwrap().push(event);
    }
}

fn listen(n: &HopNode) -> Arc<Mutex<Vec<HopEvent>>> {
    let log = Arc::new(Mutex::new(Vec::new()));
    n.set_listener(Box::new(Events(log.clone())));
    log
}

fn node(net: &mut Net) -> Arc<HopNode> {
    let n = net.node();
    n.post("hello".into(), None, None).unwrap();
    n
}

/// A phone that speaks Jam like 0.6: only `hop/jam/1`, no control frames.
fn old_node(net: &mut Net) -> Arc<HopNode> {
    let dir = net.dir();
    let mut opts = net.opts(false);
    opts.net.as_mut().unwrap().jam_v1_only = true;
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

fn items(n: &HopNode, chat: &str) -> Vec<ChatItemView> {
    n.chat_messages(chat.to_string(), 200).unwrap_or_default()
}

/// The newest Jam invite `n` holds in `chat`.
fn invite(n: &HopNode, chat: &str) -> Option<ChatItemView> {
    items(n, chat).into_iter().rev().find(|i| i.jam.is_some())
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

/// Both see the same queue, current track and play state at the same revision.
fn in_sync(a: &HopNode, b: &HopNode) -> bool {
    match (jam(a), jam(b)) {
        (Some(x), Some(y)) => {
            x.rev == y.rev
                && videos(&x) == videos(&y)
                && x.current == y.current
                && x.playing == y.playing
                && x.position_ms == y.position_ms
        }
        _ => false,
    }
}

#[test]
fn two_people_jam_from_a_private_chat() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    let b_events = listen(&b);

    let started = a.jam_start(b.feed_id(), "Friday night".into()).unwrap();
    assert!(started.am_host);
    assert_eq!(started.members.len(), 1);
    assert_eq!(started.chat, b.feed_id());
    // My own invite shows as joined.
    let mine = invite(&a, &b.feed_id()).expect("my invite is in the chat");
    assert!(mine.jam.as_ref().unwrap().joined);

    // B gets the invite card and an event to ring with.
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    let card = invite(&b, &a.feed_id()).unwrap();
    let j = card.jam.clone().unwrap();
    assert_eq!(j.title, "Friday night");
    assert_eq!(j.host.feed, a.feed_id());
    assert!(!j.ended && !j.joined);
    assert!(
        wait_until(T, || b_events.lock().unwrap().iter().any(
            |e| matches!(e, HopEvent::JamInvited { title, .. } if title == "Friday night")
        ))
        .is_some()
    );
    // The inbox line says what it is.
    let preview = b.chat_previews().unwrap();
    assert!(
        preview
            .iter()
            .any(|p| p.last_text.as_deref() == Some("Started a Jam: Friday night"))
    );

    // B joins.
    let joined = b.jam_join(a.feed_id(), card.id.clone()).unwrap();
    assert!(!joined.am_host);
    assert_eq!(joined.host.feed, a.feed_id());
    assert_eq!(joined.chat, a.feed_id());
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == 2)).is_some());
    assert!(invite(&b, &a.feed_id()).unwrap().jam.unwrap().joined);

    // B adds tracks: the idle room starts playing for both.
    b.jam_command(JamCommand::Add {
        tracks: vec![
            track("aaaaaaaaaaa", "One"),
            track("bbbbbbbbbbb", "Two"),
            track("ccccccccccc", "Three"),
        ],
        play_next: false,
    })
    .unwrap();
    assert!(wait_until(T, || in_sync(&a, &b) && jam(&a).unwrap().queue.len() == 3).is_some());
    let v = jam(&a).unwrap();
    assert!(v.playing);
    assert_eq!(v.current, Some(v.queue[0].id));
    assert_eq!(v.queue[0].added_by.feed, b.feed_id());

    // Pause, seek, reorder and remove from either side converge.
    a.jam_command(JamCommand::Pause).unwrap();
    assert!(wait_until(T, || in_sync(&a, &b) && !jam(&b).unwrap().playing).is_some());
    b.jam_command(JamCommand::Seek {
        position_ms: 61_000,
    })
    .unwrap();
    assert!(
        wait_until(T, || in_sync(&a, &b)
            && jam(&a).unwrap().position_ms == 61_000)
        .is_some()
    );
    let third = v.queue[2].id;
    a.jam_command(JamCommand::Move { item: third, to: 0 })
        .unwrap();
    assert!(
        wait_until(T, || in_sync(&a, &b)
            && videos(&jam(&b).unwrap())
                == ["ccccccccccc", "aaaaaaaaaaa", "bbbbbbbbbbb"])
        .is_some()
    );
    b.jam_command(JamCommand::Remove {
        item: v.queue[1].id,
    })
    .unwrap();
    a.jam_command(JamCommand::Play).unwrap();
    assert!(
        wait_until(T, || in_sync(&a, &b)
            && videos(&jam(&a).unwrap()) == ["ccccccccccc", "aaaaaaaaaaa"]
            && jam(&a).unwrap().playing)
        .is_some()
    );

    // A burst of commands from both sides: the host applies them in arrival
    // order and both end on the same state.
    for i in 0..10u32 {
        let c = if i % 2 == 0 {
            JamCommand::Next
        } else {
            JamCommand::Prev
        };
        if i % 3 == 0 { &a } else { &b }.jam_command(c).unwrap();
        a.jam_command(JamCommand::Add {
            tracks: vec![track("ddddddddddd", &format!("Extra {i}"))],
            play_next: i % 2 == 0,
        })
        .unwrap();
    }
    assert!(
        wait_until(T, || in_sync(&a, &b) && jam(&b).unwrap().queue.len() == 12).is_some(),
        "both converge after a burst"
    );
    // Ended counts once, however many players report it.
    let v = jam(&a).unwrap();
    let cur = v.current.unwrap();
    a.jam_command(JamCommand::Ended { item: cur }).unwrap();
    b.jam_command(JamCommand::Ended { item: cur }).unwrap();
    assert!(wait_until(T, || in_sync(&a, &b) && jam(&a).unwrap().rev > v.rev).is_some());
    std::thread::sleep(std::time::Duration::from_millis(500));
    assert_eq!(
        jam(&a).unwrap().rev,
        v.rev + 1,
        "a second Ended for the same track changes nothing"
    );

    // The room's chat.
    b.jam_chat("this one!".into()).unwrap();
    a.jam_chat("turn it up".into()).unwrap();
    assert!(
        wait_until(T, || {
            let la = a.jam_chat_log().unwrap();
            let lb = b.jam_chat_log().unwrap();
            la.len() == 2 && lb.len() == 2
        })
        .is_some()
    );
    let log = a.jam_chat_log().unwrap();
    assert!(
        log.iter()
            .any(|l| l.text == "this one!" && l.author.feed == b.feed_id() && !l.from_me)
    );
    assert!(log.iter().any(|l| l.text == "turn it up" && l.from_me));
    assert!(b.jam_chat(" ".into()).is_err());

    // B leaves; A ends it; the card on B says Ended and the chat holds the end.
    b.jam_leave(false);
    assert!(jam(&b).is_none());
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == 1)).is_some());
    a.jam_leave(false);
    assert!(jam(&a).is_none());
    assert!(
        wait_until(T, || invite(&b, &a.feed_id())
            .is_some_and(|i| i.jam.unwrap().ended))
        .is_some(),
        "the host's end reaches the chat"
    );
    assert!(
        b.jam_join(a.feed_id(), card.id).is_err(),
        "an ended Jam can't be joined"
    );
}

/// "Ended" means someone said so. A host that is only out of reach (asleep, offline for a
/// moment) leaves the invite live; once a phone answers that the room is gone, it is Ended.
#[test]
fn an_unreachable_host_is_not_an_ended_jam() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    a.jam_start(b.feed_id(), "Friday".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    let card = invite(&b, &a.feed_id()).unwrap();

    // A goes offline: B can't reach it, and the card stays live.
    a.stop();
    let err = b
        .jam_join(a.feed_id(), card.id.clone())
        .unwrap_err()
        .to_string();
    assert!(err.contains("reach"), "{err}");
    assert!(!err.contains("ended"), "{err}");
    let j = invite(&b, &a.feed_id()).unwrap().jam.unwrap();
    assert!(!j.ended, "an unreachable host is not an ended Jam");
    assert!(jam(&b).is_none());

    // A is back without the room (stopping ended it there): now it has ended.
    a.start().unwrap();
    assert!(
        wait_until(T, || {
            b.jam_join(a.feed_id(), card.id.clone())
                .is_err_and(|e| e.to_string().contains("ended"))
        })
        .is_some(),
        "a phone that answers it has no such room ends it"
    );
    assert!(invite(&b, &a.feed_id()).unwrap().jam.unwrap().ended);
    // B told the chat, so A's own card says so too (and keeps saying it after restarts).
    assert!(
        wait_until(T, || invite(&a, &b.feed_id())
            .is_some_and(|i| i.jam.unwrap().ended))
        .is_some(),
        "the end reaches the host's card"
    );
}

#[test]
fn in_a_group_only_the_host_can_say_its_jam_ended() {
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    friends(&a, &b);
    friends(&a, &c);
    friends(&b, &c);
    let g = a
        .create_group("Trio".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    a.jam_start(g.id.clone(), "Trio jam".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &g.id).is_some()).is_some());
    // A is out of reach; C answers but isn't in the room. That isn't "ended".
    a.stop();
    let err = b
        .jam_join(g.id.clone(), invite(&b, &g.id).unwrap().id)
        .unwrap_err()
        .to_string();
    assert!(err.contains("reach"), "{err}");
    assert!(!invite(&b, &g.id).unwrap().jam.unwrap().ended);
}

#[test]
fn a_new_jam_closes_my_old_ones_in_that_chat() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    a.jam_start(b.feed_id(), "First".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    let first = invite(&b, &a.feed_id()).unwrap();
    // The app dies with the room (no "ended" posted), then starts again.
    a.stop();
    a.start().unwrap();
    assert!(!invite(&b, &a.feed_id()).unwrap().jam.unwrap().ended);
    a.jam_start(b.feed_id(), "Second".into()).unwrap();
    let live = |n: &HopNode, chat: &str| {
        items(n, chat)
            .into_iter()
            .filter(|i| i.jam.as_ref().is_some_and(|j| !j.ended))
            .map(|i| i.jam.unwrap().title)
            .collect::<Vec<_>>()
    };
    assert!(
        wait_until(T, || live(&b, &a.feed_id()) == vec!["Second".to_string()]).is_some(),
        "one live Jam in the chat: {:?}",
        live(&b, &a.feed_id())
    );
    assert_eq!(live(&a, &b.feed_id()), vec!["Second".to_string()]);
    assert!(
        items(&b, &a.feed_id())
            .iter()
            .any(|i| i.id == first.id && i.jam.as_ref().unwrap().ended)
    );
}

#[test]
fn a_wrong_token_is_refused() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    a.jam_start(b.feed_id(), "Secret".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    let card = invite(&b, &a.feed_id()).unwrap();
    let err = b
        .jam_join_with_token(a.feed_id(), card.id.clone(), [0; 16])
        .unwrap_err();
    assert!(err.to_string().contains("not valid"), "{err}");
    assert!(jam(&b).is_none());
    assert_eq!(jam(&a).unwrap().members.len(), 1);
    // The real token still works.
    b.jam_join(a.feed_id(), card.id).unwrap();
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == 2)).is_some());
}

#[test]
fn three_people_in_a_group_and_the_host_hands_over() {
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    friends(&a, &b);
    friends(&a, &c);
    friends(&b, &c);
    let g = a
        .create_group("Trio".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    a.jam_start(g.id.clone(), "Trio jam".into()).unwrap();
    for n in [&b, &c] {
        assert!(wait_until(T, || invite(n, &g.id).is_some()).is_some());
    }
    let card = invite(&b, &g.id).unwrap();
    b.jam_join(g.id.clone(), card.id.clone()).unwrap();
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == 2)).is_some());
    c.jam_join(g.id.clone(), invite(&c, &g.id).unwrap().id)
        .unwrap();
    assert!(
        wait_until(T, || [&a, &b, &c]
            .iter()
            .all(|n| jam(n).is_some_and(|v| v.members.len() == 3)))
        .is_some()
    );
    c.jam_command(JamCommand::Add {
        tracks: vec![track("aaaaaaaaaaa", "One"), track("bbbbbbbbbbb", "Two")],
        play_next: false,
    })
    .unwrap();
    c.jam_chat("hi all".into()).unwrap();
    assert!(
        wait_until(T, || in_sync(&a, &b)
            && in_sync(&b, &c)
            && jam(&a).unwrap().queue.len() == 2)
        .is_some()
    );
    assert!(wait_until(T, || b.jam_chat_log().unwrap().len() == 1).is_some());

    // The host leaves: B joined first, so B hosts now; C follows B; nothing is lost.
    a.jam_leave(false);
    assert!(
        wait_until(T, || jam(&b).is_some_and(|v| v.am_host)
            && jam(&c)
                .is_some_and(|v| v.connected && v.host.feed == b.feed_id())
            && jam(&b).unwrap().members.len() == 2)
        .is_some(),
        "hand-off to the earliest joiner"
    );
    let v = jam(&c).unwrap();
    assert_eq!(videos(&v), ["aaaaaaaaaaa", "bbbbbbbbbbb"]);
    assert_eq!(
        c.jam_chat_log().unwrap().len(),
        1,
        "the chat survives the hand-off"
    );
    // The room is not over: A's card still offers to join.
    assert!(!invite(&a, &g.id).unwrap().jam.unwrap().ended);
    c.jam_command(JamCommand::Next).unwrap();
    assert!(
        wait_until(T, || in_sync(&b, &c)
            && jam(&b).unwrap().current == Some(v.queue[1].id))
        .is_some()
    );

    // A comes back through the old invite: the original host is gone, a member redirects.
    a.jam_join(g.id.clone(), invite(&a, &g.id).unwrap().id)
        .unwrap();
    assert!(
        wait_until(T, || jam(&a).is_some_and(|v| v.host.feed == b.feed_id())
            && in_sync(&a, &b))
        .is_some()
    );

    // The new host ends it for everyone: the chat says so.
    b.jam_leave(true);
    assert!(wait_until(T, || jam(&a).is_none() && jam(&c).is_none()).is_some());
    for n in [&a, &b, &c] {
        assert!(
            wait_until(T, || invite(n, &g.id).is_some_and(|i| i.jam.unwrap().ended)).is_some(),
            "the end reaches every member"
        );
    }
}

/// A hosts a group Jam with B (0.7) and C (speaks only hop/jam/1, like 0.6).
fn trio_with_an_old_phone() -> (Net, Arc<HopNode>, Arc<HopNode>, Arc<HopNode>) {
    trio(false)
}

/// As [`trio_with_an_old_phone`]; with `old_first` C joins before B.
fn trio(old_first: bool) -> (Net, Arc<HopNode>, Arc<HopNode>, Arc<HopNode>) {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    let c = old_node(&mut net);
    friends(&a, &b);
    friends(&a, &c);
    friends(&b, &c);
    let g = a
        .create_group("Mixed".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    a.jam_start(g.id.clone(), "Mixed".into()).unwrap();
    let order = if old_first { [&c, &b] } else { [&b, &c] };
    for n in order {
        assert!(wait_until(T, || invite(n, &g.id).is_some()).is_some());
        n.jam_join(g.id.clone(), invite(n, &g.id).unwrap().id)
            .unwrap();
        let joined = order.iter().take_while(|m| !Arc::ptr_eq(m, n)).count() + 2;
        assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == joined)).is_some());
    }
    assert!(
        wait_until(T, || [&a, &b, &c]
            .iter()
            .all(|n| jam(n).is_some_and(|v| v.members.len() == 3)))
        .is_some()
    );
    a.jam_command(JamCommand::Add {
        tracks: vec![
            track("aaaaaaaaaaa", "One"),
            track("bbbbbbbbbbb", "Two"),
            track("ccccccccccc", "Three"),
        ],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || in_sync(&a, &b)
            && in_sync(&a, &c)
            && jam(&a).unwrap().queue.len() == 3)
        .is_some()
    );
    (net, a, b, c)
}

#[test]
fn the_host_decides_who_controls_the_player() {
    let (_net, a, b, c) = trio_with_an_old_phone();
    // By default everyone controls, as in 0.6.
    let v = jam(&b).unwrap();
    assert_eq!(v.control, JamControlMode::Everyone);
    assert!(v.can_control);
    b.jam_command(JamCommand::Pause).unwrap();
    assert!(wait_until(T, || in_sync(&a, &c) && !jam(&c).unwrap().playing).is_some());
    c.jam_command(JamCommand::Play).unwrap();
    assert!(wait_until(T, || in_sync(&a, &b) && jam(&b).unwrap().playing).is_some());

    // Only the host: B (0.7) sees it and can't send; C (0.6) doesn't know and is ignored.
    assert!(
        b.jam_set_control(JamControlMode::HostOnly).is_err(),
        "only the host"
    );
    a.jam_set_control(JamControlMode::HostOnly).unwrap();
    assert!(
        wait_until(T, || jam(&b).is_some_and(|v| v.control
            == JamControlMode::HostOnly
            && !v.can_control))
        .is_some()
    );
    assert!(jam(&a).unwrap().can_control);
    assert!(b.jam_command(JamCommand::Pause).is_err());
    let rev = jam(&a).unwrap().rev;
    c.jam_command(JamCommand::Pause).unwrap();
    c.jam_command(JamCommand::Next).unwrap();
    std::thread::sleep(std::time::Duration::from_millis(800));
    let v = jam(&a).unwrap();
    assert_eq!(v.rev, rev, "the host ignores commands without control");
    assert!(v.playing);
    assert_eq!(v.current, Some(v.queue[0].id));
    // Anyone may still add to the end of the queue and report an end.
    b.jam_command(JamCommand::Add {
        tracks: vec![track("ddddddddddd", "Four")],
        play_next: false,
    })
    .unwrap();
    assert!(wait_until(T, || in_sync(&a, &b) && jam(&a).unwrap().queue.len() == 4).is_some());
    assert!(
        b.jam_command(JamCommand::Add {
            tracks: vec![track("eeeeeeeeeee", "Five")],
            play_next: true,
        })
        .is_err(),
        "play next jumps the queue: that needs control"
    );

    // Chosen people: the host gives B control.
    a.jam_set_control(JamControlMode::Chosen).unwrap();
    a.jam_grant_control(b.feed_id(), true).unwrap();
    assert!(
        wait_until(T, || jam(&b).is_some_and(
            |v| v.can_control && v.controllers == vec![b.feed_id()]
        ))
        .is_some()
    );
    b.jam_command(JamCommand::Pause).unwrap();
    assert!(wait_until(T, || in_sync(&a, &b) && !jam(&a).unwrap().playing).is_some());
    let rev = jam(&a).unwrap().rev;
    c.jam_command(JamCommand::Play).unwrap();
    std::thread::sleep(std::time::Duration::from_millis(800));
    assert_eq!(jam(&a).unwrap().rev, rev, "C was not chosen");
    assert!(
        wait_until(T, || in_sync(&a, &c)).is_some(),
        "C's player follows the room"
    );
    // Taking it back.
    a.jam_grant_control(b.feed_id(), false).unwrap();
    assert!(wait_until(T, || jam(&b).is_some_and(|v| !v.can_control)).is_some());
    assert!(a.jam_grant_control("not a feed".into(), true).is_err());
}

#[test]
fn the_host_makes_someone_else_host_and_stays() {
    let (_net, a, b, c) = trio_with_an_old_phone();
    a.jam_set_control(JamControlMode::Chosen).unwrap();
    a.jam_grant_control(b.feed_id(), true).unwrap();
    assert!(wait_until(T, || jam(&b).is_some_and(|v| v.can_control)).is_some());
    a.jam_chat("handing over".into()).unwrap();
    let queue = videos(&jam(&a).unwrap());

    assert!(b.jam_make_host(a.feed_id()).is_err(), "only the host");
    a.jam_make_host(b.feed_id()).unwrap();
    assert!(
        wait_until(T, || jam(&b)
            .is_some_and(|v| v.am_host && v.members.len() == 3)
            && jam(&a).is_some_and(|v| v.connected
                && !v.am_host
                && v.host.feed == b.feed_id())
            && jam(&c)
                .is_some_and(|v| v.connected && v.host.feed == b.feed_id()))
        .is_some(),
        "B hosts; A (the old host) and C (0.6) are members of B's room"
    );
    let v = jam(&a).unwrap();
    assert_eq!(videos(&v), queue, "nothing is lost");
    // B keeps the control setting: chosen people, and A was not chosen.
    assert_eq!(v.control, JamControlMode::Chosen);
    assert!(!v.can_control);
    assert!(a.jam_command(JamCommand::Next).is_err());
    b.jam_command(JamCommand::Next).unwrap();
    assert!(
        wait_until(T, || in_sync(&a, &b)
            && in_sync(&b, &c)
            && jam(&a).unwrap().current == Some(v.queue[1].id))
        .is_some()
    );
    assert!(
        b.jam_chat_log()
            .unwrap()
            .iter()
            .any(|l| l.text == "handing over")
    );
}

#[test]
fn a_0_6_phone_can_be_made_host() {
    let (_net, a, b, c) = trio_with_an_old_phone();
    a.jam_set_control(JamControlMode::HostOnly).unwrap();
    assert!(wait_until(T, || jam(&b).is_some_and(|v| !v.can_control)).is_some());
    a.jam_make_host(c.feed_id()).unwrap();
    assert!(
        wait_until(T, || jam(&c)
            .is_some_and(|v| v.am_host && v.members.len() == 3)
            && jam(&a)
                .is_some_and(|v| v.connected && v.host.feed == c.feed_id())
            && jam(&b)
                .is_some_and(|v| v.connected && v.host.feed == c.feed_id()))
        .is_some()
    );
    // A 0.6 host lets everyone control.
    assert!(
        wait_until(T, || jam(&b).is_some_and(|v| v.control
            == JamControlMode::Everyone
            && v.can_control))
        .is_some()
    );
    b.jam_command(JamCommand::Pause).unwrap();
    assert!(
        wait_until(T, || in_sync(&b, &c)
            && in_sync(&a, &c)
            && !jam(&c).unwrap().playing)
        .is_some()
    );
}

/// Adds `n` tracks (numbered video ids) as `by`, in Adds of 200.
fn add_many(by: &HopNode, n: usize) {
    let tracks: Vec<JamTrackInput> = (0..n)
        .map(|i| track(&format!("v{i:010}"), &format!("Song {i}")))
        .collect();
    for chunk in tracks.chunks(200) {
        by.jam_command(JamCommand::Add {
            tracks: chunk.to_vec(),
            play_next: false,
        })
        .unwrap();
    }
}

/// What a 0.6 phone holds of `full`: the window around the current track.
fn window_of(full: &JamView, old: &JamView) -> bool {
    let start = full
        .queue
        .iter()
        .position(|t| Some(t.id) == full.current)
        .map_or(0, |i| i.saturating_sub(10))
        .min(full.queue.len().saturating_sub(200));
    let end = (start + 200).min(full.queue.len());
    old.rev == full.rev
        && old.current == full.current
        && videos(old)
            == full.queue[start..end]
                .iter()
                .map(|t| t.video_id.clone())
                .collect::<Vec<_>>()
}

#[test]
fn a_long_queue_reaches_0_7_whole_and_0_6_as_a_window() {
    let (_net, a, b, c) = trio_with_an_old_phone();
    add_many(&a, 897);
    assert!(
        wait_until(T, || jam(&a).unwrap().queue.len() == 900
            && in_sync(&a, &b)
            && window_of(&jam(&a).unwrap(), &jam(&c).unwrap()))
        .is_some(),
        "B (0.7) holds all 900, C (0.6) the 200 around the current track"
    );
    // Further on in the queue, C's window moves with the current track.
    let far = jam(&a).unwrap().queue[500].id;
    b.jam_command(JamCommand::Select { item: far }).unwrap();
    assert!(
        wait_until(T, || jam(&c).is_some_and(|v| v.current == Some(far))
            && window_of(&jam(&a).unwrap(), &jam(&c).unwrap())
            && in_sync(&a, &b))
        .is_some()
    );
    // C's indices are in its window: moving its 3rd track to its 1st place.
    let w = jam(&c).unwrap();
    let item = w.queue[2].id;
    c.jam_command(JamCommand::Move { item, to: 0 }).unwrap();
    assert!(
        wait_until(T, || jam(&c).is_some_and(|v| v.queue[0].id == item)
            && in_sync(&a, &b))
        .is_some()
    );
    let full = jam(&a).unwrap();
    assert_eq!(
        full.queue[490].id, item,
        "the window starts 10 before the current track"
    );

    // B rejoins: the whole queue arrives in parts.
    b.jam_leave(false);
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == 2)).is_some());
    let g = jam(&a).unwrap().chat;
    b.jam_join(g.clone(), invite(&b, &g).unwrap().id).unwrap();
    assert!(wait_until(T, || in_sync(&a, &b) && jam(&b).unwrap().queue.len() == 900).is_some());

    // Clear: everything but the current track, for everyone.
    b.jam_command(JamCommand::Clear).unwrap();
    assert!(
        wait_until(T, || in_sync(&a, &b)
            && jam(&a).unwrap().queue.len() == 1
            && jam(&c)
                .is_some_and(|v| v.queue.len() == 1 && v.current == Some(far)))
        .is_some()
    );
    assert!(jam(&a).unwrap().playing, "the current song keeps playing");
}

#[test]
fn clearing_needs_control_and_a_0_7_host() {
    let (_net, a, b, c) = trio_with_an_old_phone();
    a.jam_set_control(JamControlMode::HostOnly).unwrap();
    assert!(wait_until(T, || jam(&b).is_some_and(|v| !v.can_control)).is_some());
    assert!(b.jam_command(JamCommand::Clear).is_err());
    a.jam_set_control(JamControlMode::Everyone).unwrap();
    a.jam_make_host(c.feed_id()).unwrap();
    assert!(
        wait_until(T, || jam(&b)
            .is_some_and(|v| v.connected && v.host.feed == c.feed_id()))
        .is_some()
    );
    let e = b.jam_command(JamCommand::Clear).unwrap_err();
    assert!(e.to_string().contains("too old"), "{e}");
    assert_eq!(jam(&c).unwrap().queue.len(), 3);
}

#[test]
fn a_host_leaving_a_long_queue_hands_it_to_a_0_7_phone() {
    // C (0.6) joined before B, so C would be next; with a long queue B is.
    let (_net, a, b, c) = trio(true);
    add_many(&a, 400);
    assert!(wait_until(T, || in_sync(&a, &b) && jam(&b).unwrap().queue.len() == 403).is_some());
    a.jam_leave(false);
    assert!(
        wait_until(T, || jam(&b)
            .is_some_and(|v| v.am_host && v.members.len() == 2)
            && jam(&c)
                .is_some_and(|v| v.connected && v.host.feed == b.feed_id()))
        .is_some()
    );
    assert_eq!(jam(&b).unwrap().queue.len(), 403, "nothing lost");
    assert!(wait_until(T, || window_of(&jam(&b).unwrap(), &jam(&c).unwrap())).is_some());
}

/// What follows the current track, by id.
fn up_next(v: &JamView) -> Vec<u32> {
    let at = v
        .current
        .and_then(|c| v.queue.iter().position(|t| t.id == c))
        .map_or(0, |i| i + 1);
    v.queue[at..].iter().map(|t| t.id).collect()
}

#[test]
fn a_shuffle_reaches_everyone_and_works_with_a_0_6_host() {
    let (_net, a, b, c) = trio_with_an_old_phone();
    add_many(&a, 3);
    a.jam_command(JamCommand::Select {
        item: jam(&a).unwrap().queue[0].id,
    })
    .unwrap();
    assert!(
        wait_until(T, || in_sync(&a, &b)
            && in_sync(&a, &c)
            && up_next(&jam(&c).unwrap()).len() == 5)
        .is_some()
    );
    let current = jam(&a).unwrap().current;
    let mut order = up_next(&jam(&b).unwrap());
    order.reverse();

    // B (0.7) shuffles on a 0.7 host: C (0.6) just sees the new order; the song plays on.
    b.jam_command(JamCommand::Shuffle {
        order: order.clone(),
    })
    .unwrap();
    for n in [&a, &b, &c] {
        assert!(
            wait_until(T, || jam(n)
                .is_some_and(|v| up_next(&v) == order && v.current == current))
            .is_some(),
            "everyone has the shuffled order"
        );
    }

    // C (0.6) hosts: B's shuffle goes as moves and lands the same.
    a.jam_make_host(c.feed_id()).unwrap();
    assert!(
        wait_until(T, || jam(&b)
            .is_some_and(|v| v.connected && v.host.feed == c.feed_id()))
        .is_some()
    );
    order.rotate_left(2);
    b.jam_command(JamCommand::Shuffle {
        order: order.clone(),
    })
    .unwrap();
    for n in [&a, &b, &c] {
        assert!(
            wait_until(T, || jam(n)
                .is_some_and(|v| up_next(&v) == order && v.current == current))
            .is_some(),
            "a 0.6 host takes the shuffle as moves"
        );
    }
}

/// Who did what, as `n` heard it: (who, kind, title, count).
fn actions(log: &Arc<Mutex<Vec<HopEvent>>>) -> Vec<(String, String, Option<String>, u32, bool)> {
    log.lock()
        .unwrap()
        .iter()
        .filter_map(|e| match e {
            HopEvent::JamAction { action: a } => Some((
                a.by.feed.clone(),
                a.kind.clone(),
                a.title.clone(),
                a.count,
                a.from_me,
            )),
            _ => None,
        })
        .collect()
}

#[test]
fn everyone_hears_who_did_what() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    let (a_log, b_log) = (listen(&a), listen(&b));
    a.jam_start(b.feed_id(), "Who".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    b.jam_join(a.feed_id(), invite(&b, &a.feed_id()).unwrap().id)
        .unwrap();
    assert!(wait_until(T, || jam(&a).is_some_and(|v| v.members.len() == 2)).is_some());

    // B adds two songs (a 0.7 member): A, the host, and B both hear it was B.
    b.jam_command(JamCommand::Add {
        tracks: vec![track("aaaaaaaaaaa", "One"), track("bbbbbbbbbbb", "Two")],
        play_next: false,
    })
    .unwrap();
    let added = (b.feed_id(), "added".to_string(), Some("One".to_string()), 2);
    for (log, me) in [(&a_log, false), (&b_log, true)] {
        assert!(
            wait_until(T, || actions(log).iter().any(|x| (
                x.0.clone(),
                x.1.clone(),
                x.2.clone(),
                x.3
            ) == added
                && x.4 == me))
            .is_some(),
            "{:?}",
            actions(log)
        );
    }
    // A skips: B hears A skipped to Two; an end of a track is nobody's doing.
    a.jam_command(JamCommand::Next).unwrap();
    assert!(
        wait_until(T, || actions(&b_log).iter().any(|x| x.0 == a.feed_id()
            && x.1 == "next"
            && x.2.as_deref() == Some("Two")))
        .is_some(),
        "{:?}",
        actions(&b_log)
    );
    let item = jam(&b).unwrap().current.unwrap();
    b.jam_command(JamCommand::Ended { item }).unwrap();
    std::thread::sleep(std::time::Duration::from_millis(500));
    assert!(!actions(&a_log).iter().any(|x| x.1 == "ended"));
}

// ------------------------------------------------------------- splits (#87)

/// A phone that speaks Jam like 0.7.0: `hop/jam/2` at most, and never merges rooms.
fn v07_node(net: &mut Net) -> Arc<HopNode> {
    let dir = net.dir();
    let mut opts = net.opts(false);
    opts.net.as_mut().unwrap().jam_v2_only = true;
    let n = HopNode::open_with(&dir, NodeConfig::default(), opts).unwrap();
    n.start().unwrap();
    n.post("hello".into(), None, None).unwrap();
    n
}

/// Long enough for a host to be given up on, a successor to be skipped and a
/// split to be found again.
const SPLIT: std::time::Duration = std::time::Duration::from_secs(120);

/// The network between `n` and `others` is gone (for Jam frames) until the next cut.
fn cut(n: &HopNode, others: &[&Arc<HopNode>]) {
    n.jam_test_cut(others.iter().map(|o| o.feed_id()).collect());
}

/// Everyone in `group` follows the same host, which hosts all of them (and
/// only them), and they're in sync.
fn one_room(group: &[&Arc<HopNode>]) -> bool {
    let Some(first) = jam(group[0]) else {
        return false;
    };
    let host = first.host.feed.clone();
    group.iter().all(|n| {
        jam(n).is_some_and(|v| {
            v.connected
                && v.host.feed == host
                && v.am_host == (n.feed_id() == host)
                && v.members.len() == group.len()
        })
    }) && group.windows(2).all(|w| in_sync(w[0], w[1]))
}

/// A group Jam hosted by the first of `n` phones, everyone else joined in order.
fn group_jam(people: Vec<Arc<HopNode>>) -> String {
    for (i, a) in people.iter().enumerate() {
        for b in &people[i + 1..] {
            friends(a, b);
        }
    }
    let g = people[0]
        .create_group(
            "Room".into(),
            people[1..].iter().map(|p| p.feed_id()).collect(),
        )
        .unwrap();
    people[0].jam_start(g.id.clone(), "Room".into()).unwrap();
    for (i, n) in people.iter().enumerate().skip(1) {
        assert!(wait_until(T, || invite(n, &g.id).is_some()).is_some());
        n.jam_join(g.id.clone(), invite(n, &g.id).unwrap().id)
            .unwrap();
        assert!(
            wait_until(T, || jam(&people[0])
                .is_some_and(|v| v.members.len() == i + 1))
            .is_some()
        );
    }
    g.id
}

#[test]
fn the_host_drops_and_two_members_take_over_at_once() {
    let mut net = Net::new();
    let (h, a, b, c) = (
        node(&mut net),
        node(&mut net),
        node(&mut net),
        node(&mut net),
    );
    group_jam(vec![h.clone(), a.clone(), b.clone(), c.clone()]);
    h.jam_command(JamCommand::Add {
        tracks: vec![track("aaaaaaaaaaa", "One"), track("bbbbbbbbbbb", "Two")],
        play_next: false,
    })
    .unwrap();
    assert!(wait_until(T, || one_room(&[&h, &a, &b, &c])).is_some());

    // H's phone dies. A is next, but B can't reach A: B takes over too.
    cut(&h, &[&a, &b, &c]);
    cut(&a, &[&h, &b]);
    cut(&b, &[&h, &a]);
    cut(&c, &[&h]);
    assert!(
        wait_until(SPLIT, || jam(&a).is_some_and(|v| v.am_host)
            && jam(&b).is_some_and(|v| v.am_host))
        .is_some(),
        "two members host the same room"
    );

    // A and B can reach each other again: one room, nothing lost.
    cut(&a, &[&h]);
    cut(&b, &[&h]);
    assert!(
        wait_until(SPLIT, || one_room(&[&a, &b, &c])).is_some(),
        "the two hosts merge: {:?}",
        [&a, &b, &c].map(|n| jam(n).map(|v| (v.host.feed, v.members.len())))
    );
    assert_eq!(videos(&jam(&c).unwrap()), ["aaaaaaaaaaa", "bbbbbbbbbbb"]);
}

#[test]
fn two_rooms_with_the_same_id_merge() {
    let mut net = Net::new();
    let (h, a, b, c) = (
        node(&mut net),
        node(&mut net),
        node(&mut net),
        node(&mut net),
    );
    for (x, y) in [(&h, &a), (&h, &b), (&h, &c), (&a, &b), (&a, &c), (&b, &c)] {
        friends(x, y);
    }
    let g = h
        .create_group("Room".into(), vec![a.feed_id(), b.feed_id(), c.feed_id()])
        .unwrap();
    h.jam_start(g.id.clone(), "Room".into()).unwrap();
    for n in [&a, &b, &c] {
        assert!(wait_until(T, || invite(n, &g.id).is_some()).is_some());
    }
    a.jam_join(g.id.clone(), invite(&a, &g.id).unwrap().id)
        .unwrap();
    assert!(wait_until(T, || one_room(&[&h, &a])).is_some());

    // H and A lose each other: each hosts the room alone.
    cut(&h, &[&a, &c]);
    cut(&a, &[&h]);
    cut(&c, &[&h]);
    assert!(
        wait_until(SPLIT, || jam(&a).is_some_and(|v| v.am_host)
            && jam(&h).is_some_and(|v| v.am_host && v.members.len() == 1))
        .is_some()
    );
    // B joins through H, C (who can't reach H) through A: two rooms with one id.
    b.jam_join(g.id.clone(), invite(&b, &g.id).unwrap().id)
        .unwrap();
    c.jam_join(g.id.clone(), invite(&c, &g.id).unwrap().id)
        .unwrap();
    assert!(wait_until(T, || one_room(&[&h, &b]) && one_room(&[&a, &c])).is_some());
    b.jam_command(JamCommand::Add {
        tracks: vec![track("hhhhhhhhhhh", "Here")],
        play_next: false,
    })
    .unwrap();
    c.jam_command(JamCommand::Add {
        tracks: vec![track("ttttttttttt", "There")],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || jam(&h).is_some_and(|v| v.queue.len() == 1)
            && jam(&a).is_some_and(|v| v.queue.len() == 1))
        .is_some()
    );

    // The network heals: one room of four with both songs.
    for n in [&h, &a, &b, &c] {
        cut(n, &[]);
    }
    assert!(
        wait_until(SPLIT, || one_room(&[&h, &a, &b, &c])
            && jam(&h).is_some_and(|v| v.queue.len() == 2))
        .is_some(),
        "the rooms merge: {:?}",
        [&h, &a, &b, &c].map(|n| jam(n).map(|v| (v.host.feed, v.members.len(), v.queue.len())))
    );
    let mut songs = videos(&jam(&b).unwrap());
    songs.sort();
    assert_eq!(songs, ["hhhhhhhhhhh", "ttttttttttt"]);
}

#[test]
fn a_0_8_host_moves_to_a_0_7_host_of_the_same_room() {
    let mut net = Net::new();
    let h = v07_node(&mut net);
    let a = node(&mut net);
    group_jam(vec![h.clone(), a.clone()]);
    add_many(&h, 3);
    assert!(wait_until(T, || one_room(&[&h, &a])).is_some());

    // A loses H and takes over; H (0.7.0) never looks for other hosts.
    cut(&h, &[&a]);
    cut(&a, &[&h]);
    assert!(
        wait_until(SPLIT, || jam(&a).is_some_and(|v| v.am_host)
            && jam(&h).is_some_and(|v| v.members.len() == 1))
        .is_some()
    );
    cut(&h, &[]);
    cut(&a, &[]);
    assert!(
        wait_until(SPLIT, || one_room(&[&h, &a])
            && jam(&a).is_some_and(|v| v.host.feed == h.feed_id()))
        .is_some(),
        "A moves to the 0.7.0 host"
    );

    // A 0.7.0 host can't read Shuffle: it goes as moves, and A stays in the room.
    let mut order = up_next(&jam(&a).unwrap());
    order.reverse();
    a.jam_command(JamCommand::Shuffle {
        order: order.clone(),
    })
    .unwrap();
    assert!(
        wait_until(T, || one_room(&[&h, &a])
            && jam(&h).is_some_and(|v| up_next(&v) == order))
        .is_some(),
        "a 0.7.0 host takes the shuffle as moves"
    );
}
