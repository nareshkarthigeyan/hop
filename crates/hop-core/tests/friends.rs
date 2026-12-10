//! 0.6 friends (mutual follows) and nudges, end to end over real iroh
//! endpoints on localhost.

mod common;

use std::sync::{Arc, Mutex};

use common::*;
use hop_core::{HopEvent, HopListener, HopNode, NotificationKind};

fn follow(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
}

fn feeds(v: Vec<hop_core::ProfileView>) -> Vec<String> {
    v.into_iter().map(|p| p.feed).collect()
}

#[derive(Default)]
struct Events(Mutex<Vec<HopEvent>>);

struct Collect(Arc<Events>);

impl HopListener for Collect {
    fn on_event(&self, event: HopEvent) {
        self.0.0.lock().unwrap().push(event);
    }
}

fn nudges_from(ev: &Events, feed: &str) -> usize {
    ev.0.lock()
        .unwrap()
        .iter()
        .filter(|e| matches!(e, HopEvent::Nudged { from_feed, .. } if from_feed == feed))
        .count()
}

#[test]
fn requests_friends_and_the_friends_feed() {
    let mut net = Net::new();
    let (a, b, c) = (net.node(), net.node(), net.node());
    // A and C are friends, B and C are friends: A and B are 2 hops apart
    // both ways, so a request from A reaches B through the normal sync.
    for (x, y) in [(&a, &c), (&c, &a), (&b, &c), (&c, &b)] {
        follow(x, y);
    }
    assert!(
        wait_until(T, || {
            a.friends_count(a.feed_id()).unwrap() == Some(1)
                && b.friends_count(b.feed_id()).unwrap() == Some(1)
                && a.replication_set().unwrap().contains(&b.public_key())
                && b.replication_set().unwrap().contains(&a.public_key())
        })
        .is_some(),
        "A and B each have one friend (C) and hold each other's feeds"
    );

    a.post("from a".into(), None, None).unwrap();
    b.post("from b".into(), None, None).unwrap();

    // A asks B.
    follow(&a, &b);
    assert_eq!(feeds(a.friend_requests_sent().unwrap()), vec![b.feed_id()]);
    assert!(a.friend_requests().unwrap().is_empty());
    assert!(
        wait_until(T, || feeds(b.friend_requests().unwrap())
            == vec![a.feed_id()])
        .is_some(),
        "B sees A's request"
    );
    assert!(
        wait_until(T, || b.notifications(20).unwrap().iter().any(|n| n.kind
            == NotificationKind::Follow
            && n.actor.feed == a.feed_id()))
        .is_some(),
        "the request is a plain Follow notification for B"
    );
    // Not friends yet, but A asked: B's posts already show in A's friends
    // feed (the request may wait days for B's phone to come online).
    assert!(
        wait_until(T, || a
            .friends_timeline(50, None)
            .unwrap()
            .iter()
            .any(|p| p.author.feed == b.feed_id()))
        .is_some(),
        "a request I sent shows their posts"
    );
    // B was asked, not asking: A's posts stay out of B's friends feed.
    assert!(
        !b.friends_timeline(50, None)
            .unwrap()
            .iter()
            .any(|p| p.author.feed == a.feed_id())
    );

    // B accepts (follows back).
    follow(&b, &a);
    assert!(b.friend_requests().unwrap().is_empty());
    assert!(
        wait_until(T, || {
            a.friend_requests_sent().unwrap().is_empty()
                && a.friends_count(a.feed_id()).unwrap() == Some(2)
                && a.notifications(20).unwrap().iter().any(|n| {
                    n.kind == NotificationKind::FriendAccepted && n.actor.feed == b.feed_id()
                })
        })
        .is_some(),
        "A sees B accept"
    );
    assert!(feeds(a.friends(a.feed_id()).unwrap()).contains(&b.feed_id()));
    // B's friends are knowable from A (B is followed by A): C and A.
    assert!(
        wait_until(T, || a.friends_count(b.feed_id()).unwrap() == Some(2)).is_some(),
        "{:?}",
        a.friends_count(b.feed_id())
    );
    assert!(
        wait_until(T, || a
            .friends_timeline(50, None)
            .unwrap()
            .iter()
            .any(|p| p.author.feed == b.feed_id()))
        .is_some(),
        "B's posts show in A's friends feed"
    );
    let mine = a.friends_timeline(50, None).unwrap();
    assert!(mine.iter().any(|p| p.text.as_deref() == Some("from a")));

    // Friends of someone 2 hops away are not knowable.
    let d = net.node();
    follow(&d, &b);
    follow(&b, &d);
    assert!(wait_until(T, || a.replication_set().unwrap().contains(&d.public_key())).is_some());
    assert_eq!(a.friends_count(d.feed_id()).unwrap(), None);
    assert!(a.friends(d.feed_id()).unwrap().is_empty());

    // Removing a friend makes it a request to the other side again.
    b.unfollow(a.feed_id()).unwrap();
    assert!(
        wait_until(T, || feeds(a.friend_requests_sent().unwrap())
            == vec![b.feed_id()])
        .is_some()
    );
    assert_eq!(feeds(b.friend_requests().unwrap()), vec![a.feed_id()]);
}

#[test]
fn nudges_between_friends() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    let ev = Arc::new(Events::default());
    b.set_listener(Box::new(Collect(ev.clone())));
    // Not friends: no nudge.
    follow(&a, &b);
    assert!(a.nudge(b.feed_id()).is_err());
    follow(&b, &a);
    assert!(
        wait_until(T, || a.friends_count(a.feed_id()).unwrap() == Some(1)
            && holds(&a, &b)
            && holds(&b, &a))
        .is_some()
    );
    assert_eq!(a.last_nudge_sent(b.feed_id()).unwrap(), None);
    let ts = a.nudge(b.feed_id()).unwrap();
    assert_eq!(a.last_nudge_sent(b.feed_id()).unwrap(), Some(ts));
    // Once an hour per friend.
    let err = a.nudge(b.feed_id()).unwrap_err().to_string();
    assert!(err.contains("again in 60 min"), "{err}");
    assert!(a.nudge(a.feed_id()).is_err());

    // B gets an event and a system row; nothing unread.
    let to_a = a.feed_id();
    assert!(
        wait_until(T, || nudges_from(&ev, &to_a) == 1).is_some(),
        "B is told about the nudge"
    );
    let items = b.chat_messages(to_a.clone(), 50).unwrap();
    let row = items.iter().find(|i| i.nudge).expect("nudge row");
    assert!(!row.from_me && row.text.is_none() && row.ts == ts);
    let p = b
        .chat_previews()
        .unwrap()
        .into_iter()
        .find(|p| p.chat == to_a)
        .unwrap();
    assert_eq!(p.unread, 0);
    assert!(p.last_text.unwrap().ends_with("nudged you"));
    // My own copy reads "You sent a nudge".
    let mine = a.chat_messages(b.feed_id(), 50).unwrap();
    assert!(mine.iter().any(|i| i.nudge && i.from_me));
    // B can nudge back right away (the limit is per sender).
    b.nudge(to_a).unwrap();
    // A restart re-reads nothing as new.
    std::thread::sleep(std::time::Duration::from_millis(300));
    assert_eq!(nudges_from(&ev, &a.feed_id()), 1);
}

#[test]
fn a_message_carries_a_request_to_a_stranger() {
    // B holds no feed that leads to A, so A's Follow alone never reaches B
    // (B only replicates its own 2 hops). A message from A makes A a
    // correspondent of B (DmNotify), B then replicates A's feed and sees
    // the request.
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    follow(&a, &b);
    a.send_message(b.feed_id(), "hi, it's A".into()).unwrap();
    assert!(
        wait_until(T, || feeds(b.friend_requests().unwrap())
            == vec![a.feed_id()])
        .is_some(),
        "the request arrives with the message"
    );
}
