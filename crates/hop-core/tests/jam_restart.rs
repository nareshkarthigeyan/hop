//! A Jam survives the in-process network restart (the 0.9.1 watchdog's
//! `restart_network`), and what lists a Jam agrees with what joins it.
//! Over real iroh endpoints on localhost.

mod common;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use common::*;
use hop_core::{
    ChatItemView, HopEvent, HopListener, HopNode, JamCommand, JamTrackInput, NodeConfig,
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

fn invite(n: &HopNode, chat: &str) -> Option<ChatItemView> {
    n.chat_messages(chat.to_string(), 200)
        .unwrap_or_default()
        .into_iter()
        .rev()
        .find(|i| i.jam.is_some())
}

fn queue_len(n: &HopNode) -> usize {
    n.jam_current().unwrap().map(|j| j.queue.len()).unwrap_or(0)
}

#[test]
fn a_network_restart_keeps_me_in_a_chat_jam() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    let v = a.jam_start(b.feed_id(), "Friday".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    b.jam_join(a.feed_id(), invite(&b, &a.feed_id()).unwrap().id)
        .unwrap();
    assert!(
        wait_until(T, || a
            .jam_current()
            .unwrap()
            .is_some_and(|j| j.members.len() == 2))
        .is_some()
    );

    // The watchdog restarts the network: the room comes along.
    a.restart_network().unwrap();
    let j = a.jam_current().unwrap().expect("still in the Jam");
    assert_eq!(j.room, v.room);
    assert!(j.am_host);
    a.jam_command(JamCommand::Add {
        tracks: vec![track("dQw4w9WgXcQ", "After the restart")],
        play_next: false,
    })
    .expect("controls work after the restart");
    assert!(
        wait_until(T, || queue_len(&a) == 1 && queue_len(&b) == 1).is_some(),
        "the change reaches the other member"
    );
    // And B's changes reach A again.
    b.jam_command(JamCommand::Add {
        tracks: vec![track("aaaaaaaaaaa", "From B")],
        play_next: false,
    })
    .unwrap();
    assert!(wait_until(T, || queue_len(&a) == 2).is_some());
    assert!(!invite(&a, &b.feed_id()).unwrap().jam.unwrap().ended);
}

#[test]
fn a_network_restart_keeps_me_in_my_personal_jam() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    a.jam_start_personal("Mine".into(), true, true).unwrap();
    assert!(wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some());
    a.restart_network().unwrap();
    assert!(a.jam_current().unwrap().is_some());
    a.jam_command(JamCommand::Add {
        tracks: vec![track("dQw4w9WgXcQ", "Song")],
        play_next: false,
    })
    .unwrap();
    assert!(
        wait_until(T, || b.friends_jams().unwrap().first().is_some_and(|f| f
            .track
            .as_ref()
            .is_some_and(|t| t.title == "Song")))
        .is_some()
    );
    b.jam_join_friend(a.feed_id()).unwrap();
    assert!(wait_until(T, || queue_len(&b) == 1).is_some());
}

#[test]
fn a_room_the_network_lost_is_left_and_said_so() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    let log = listen(&a);
    a.jam_start(b.feed_id(), "Lost".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    std::thread::sleep(Duration::from_secs(3));
    a.jam_net_drop();
    // A control fails, and the app hears the room is gone: no player for it.
    assert!(
        a.jam_command(JamCommand::Play).is_err(),
        "nothing to control"
    );
    assert!(a.jam_current().unwrap().is_none());
    assert!(
        wait_until(T, || log.lock().unwrap().iter().any(
            |e| matches!(e, HopEvent::JamEnded { reason, .. } if reason == "gone")
        ))
        .is_some()
    );
    // My card agrees with joining: nobody is in it but me, and I'm not.
    let card = invite(&a, &b.feed_id()).unwrap();
    assert!(card.jam.as_ref().unwrap().ended);
    let err = a.jam_join(b.feed_id(), card.id).unwrap_err().to_string();
    assert!(err.contains("ended"), "{err}");
}

#[test]
fn leaving_then_listing_and_joining_agree() {
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    a.jam_start(b.feed_id(), "Agree".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    b.jam_join(a.feed_id(), invite(&b, &a.feed_id()).unwrap().id)
        .unwrap();
    assert!(
        wait_until(T, || a
            .jam_current()
            .unwrap()
            .is_some_and(|j| j.members.len() == 2))
        .is_some()
    );

    // I leave; B is still in it: my card is live and joining works.
    a.jam_leave(false);
    assert!(wait_until(T, || a.jam_current().unwrap().is_none()).is_some());
    // (once B's records of the room are here: its log says B is in it)
    assert!(
        wait_until(T, || invite(&a, &b.feed_id())
            .is_some_and(|i| !i.jam.unwrap().ended))
        .is_some(),
        "B is still in it"
    );
    let card = invite(&a, &b.feed_id()).unwrap();
    a.jam_join(b.feed_id(), card.id.clone())
        .expect("listed live, so it joins");
    // Everyone leaves: it's over everywhere, and joining says so.
    b.jam_leave(false);
    assert!(wait_until(T, || b.jam_current().unwrap().is_none()).is_some());
    a.jam_leave(false);
    for (n, chat) in [(&a, b.feed_id()), (&b, a.feed_id())] {
        assert!(
            wait_until(T * 2, || invite(n, &chat)
                .is_some_and(|i| i.jam.unwrap().ended))
            .is_some()
        );
        let err = n
            .jam_join(chat.clone(), invite(n, &chat).unwrap().id)
            .unwrap_err()
            .to_string();
        assert!(err.contains("ended"), "{err}");
    }
}

#[test]
fn my_own_jam_can_be_rejoined_after_the_app_restarts() {
    let mut net = Net::new();
    let dir = net.dir();
    let a = net.node_at(&dir, NodeConfig::default());
    a.post("hello".into(), None, None).unwrap();
    let b = node(&mut net);
    friends(&a, &b);
    a.jam_start_personal("Back in".into(), true, true).unwrap();
    assert!(wait_until(T, || !b.friends_jams().unwrap().is_empty()).is_some());
    b.jam_join_friend(a.feed_id()).unwrap();
    assert!(
        wait_until(T, || a
            .jam_current()
            .unwrap()
            .is_some_and(|j| j.members.len() == 2))
        .is_some()
    );
    // The app is closed while B is still in it, and opened again.
    a.stop();
    drop(a);
    let a = net.node_at(&dir, NodeConfig::default());
    let own = |n: &HopNode| n.friends_jams().unwrap().into_iter().find(|j| j.host.is_me);
    assert!(
        wait_until(T, || own(&a).is_some_and(|j| j.can_join && !j.joined)).is_some(),
        "listed, joinable"
    );
    // Its network has just started: a moment to reach B, as the app's "try again" does.
    let mut last = None;
    let back = wait_until(T, || match a.jam_join_friend(a.feed_id()) {
        Ok(_) => true,
        Err(e) => {
            last = Some(e.to_string());
            false
        }
    });
    assert!(back.is_some(), "listed, so I can go back in: {last:?}");
    assert!(
        wait_until(T, || b
            .jam_current()
            .unwrap()
            .is_some_and(|j| j.members.len() == 2))
        .is_some()
    );
}

#[test]
fn stopping_the_node_in_a_jam_tells_the_app() {
    // The app used to stop the node 30 s after going to the background, with
    // the Jam's player still playing: the room went, nothing said so, and the
    // next song never came ("not in a Jam"). Now the app keeps the node while
    // in a Jam; and if it is stopped anyway, the app hears it.
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    let log = listen(&a);
    a.jam_start(b.feed_id(), "Background".into()).unwrap();
    a.stop();
    assert!(
        wait_until(T, || log.lock().unwrap().iter().any(
            |e| matches!(e, HopEvent::JamEnded { reason, .. } if reason == "gone")
        ))
        .is_some()
    );
    a.start().unwrap();
    assert!(a.jam_current().unwrap().is_none());
}

#[test]
fn songs_play_on_into_suggestions_after_a_restart() {
    // Keep it going: the host adds suggestions (artist marked with U+2063) as
    // the last song plays; when it ends, the next one plays on every phone.
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    a.jam_start(b.feed_id(), "Radio".into()).unwrap();
    assert!(wait_until(T, || invite(&b, &a.feed_id()).is_some()).is_some());
    b.jam_join(a.feed_id(), invite(&b, &a.feed_id()).unwrap().id)
        .unwrap();
    a.jam_command(JamCommand::Add {
        tracks: vec![track("dQw4w9WgXcQ", "First")],
        play_next: false,
    })
    .unwrap();
    a.jam_command(JamCommand::Play).unwrap();
    a.restart_network().unwrap();
    let suggested = |v: &str, t: &str| JamTrackInput {
        video_id: v.into(),
        title: t.into(),
        artist: "Someone\u{2063}".into(),
        duration_ms: 30_000,
    };
    a.jam_command(JamCommand::Add {
        tracks: vec![
            suggested("aaaaaaaaaaa", "S1"),
            suggested("bbbbbbbbbbb", "S2"),
            suggested("ccccccccccc", "S3"),
        ],
        play_next: false,
    })
    .expect("suggestions go in");
    assert!(wait_until(T, || queue_len(&b) == 4).is_some());
    let first = a.jam_current().unwrap().unwrap().current.unwrap();
    // Both players reach the end of the song.
    a.jam_command(JamCommand::Ended { item: first }).unwrap();
    b.jam_command(JamCommand::Ended { item: first }).unwrap();
    let now_title = |n: &HopNode| {
        n.jam_current().unwrap().and_then(|j| {
            let c = j.current?;
            j.queue
                .iter()
                .find(|t| t.id == c)
                .map(|t| (t.title.clone(), j.playing))
        })
    };
    for n in [&a, &b] {
        assert!(
            wait_until(T, || now_title(n) == Some(("S1".into(), true))).is_some(),
            "{:?}",
            now_title(n)
        );
    }
    // And controls keep working on both.
    b.jam_command(JamCommand::Next).unwrap();
    assert!(wait_until(T, || now_title(&a).is_some_and(|(t, _)| t == "S2")).is_some());
}
