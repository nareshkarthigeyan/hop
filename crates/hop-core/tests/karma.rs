//! Karma over real nodes: both phones compute the same numbers from the
//! same signed messages, and my phone tells the app when mine changes.

mod common;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use common::*;
use hop_core::{HopEvent, HopListener, KarmaKind, KarmaTier};

#[derive(Clone, Default)]
struct Recorder(Arc<Mutex<Vec<HopEvent>>>);

impl HopListener for Recorder {
    fn on_event(&self, event: HopEvent) {
        self.0.lock().unwrap().push(event);
    }
}

impl Recorder {
    fn karma(&self) -> Vec<(u64, u64)> {
        self.0
            .lock()
            .unwrap()
            .iter()
            .filter_map(|e| match e {
                HopEvent::KarmaChanged {
                    total, previous, ..
                } => Some((*previous, *total)),
                _ => None,
            })
            .collect()
    }
}

fn points(v: &hop_core::KarmaView, kind: KarmaKind) -> u64 {
    v.breakdown
        .iter()
        .find(|l| l.kind == kind)
        .map_or(0, |l| l.points)
}

#[test]
fn friends_compute_the_same_karma_and_events_follow_changes() {
    let mut net = Net::new();
    let a = net.node();
    let b = net.node();
    let rec = Recorder::default();
    a.set_listener(Box::new(rec.clone()));
    // Give the priming task a moment to remember A's starting total.
    std::thread::sleep(Duration::from_millis(200));

    a.set_profile(Some("Ada".into()), None).unwrap();
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    let post = a.post("hello".into(), None, None).unwrap();

    // A: name 5 + post 3 + active day 2 at once; the friend +10 once B's
    // follow arrives.
    let mine = a.karma(a.feed_id()).unwrap();
    assert!(mine.total >= 10, "{mine:?}");
    assert_eq!(points(&mine, KarmaKind::Name), 5);

    // B likes and replies once A's post reaches B.
    assert!(wait_until(T, || has_post(&b, &a.feed_id(), "hello")).is_some());
    b.like(post.id.clone()).unwrap();
    b.post("nice".into(), Some(post.id.clone()), None).unwrap();

    let want = 5 + 10 + 3 + 2 + 2 + 3;
    let t = wait_until(T, || a.karma(a.feed_id()).unwrap().total == want);
    assert!(t.is_some(), "{:?}", a.karma(a.feed_id()).unwrap());
    // B's phone holds the same messages and agrees.
    let t = wait_until(T, || b.karma(a.feed_id()).unwrap().total == want);
    assert!(t.is_some(), "{:?}", b.karma(a.feed_id()).unwrap());
    let on_a = a.karma(a.feed_id()).unwrap();
    assert_eq!(on_a.received_total, 5);
    assert_eq!(on_a.tier, KarmaTier::Bronze);
    assert_eq!(on_a.points_to_next, 100 - want);
    assert_eq!(on_a.next_tier, Some(KarmaTier::Silver));

    // karma_many agrees and keeps order; bad ids are skipped.
    let many = b
        .karma_many(vec![b.feed_id(), "nope".into(), a.feed_id()])
        .unwrap();
    assert_eq!(many.len(), 2);
    assert_eq!(many[0].feed, b.feed_id());
    assert_eq!(many[1].total, want);
    assert_eq!(
        many[0].total,
        b.karma(b.feed_id()).unwrap().total,
        "brief and full view agree"
    );

    // A was told about every change, ending at the final total.
    let t = wait_until(T, || rec.karma().last().map(|e| e.1) == Some(want));
    assert!(t.is_some(), "{:?}", rec.karma());
    for (prev, total) in rec.karma() {
        assert_ne!(prev, total);
    }
    assert!(a.karma("@bad".into()).is_err());
}

// account: invited a friend.
#[test]
fn accepting_an_invite_earns_the_inviter_karma_on_every_phone() {
    let mut net = Net::new();
    let a = net.node();
    let b = net.node();
    let c = net.node();
    let code = a.create_invite().unwrap();
    b.accept_invite(code.clone()).unwrap();
    // A follows B back on the accept; both phones then agree on +15 for the
    // invite, on top of the +10 friendship.
    let invited = |n: &hop_core::HopNode| {
        n.karma(a.feed_id())
            .map(|v| points(&v, KarmaKind::InvitedFriend))
            .unwrap_or(0)
    };
    assert!(wait_until(T, || invited(&a) == 15).is_some());
    assert!(wait_until(T, || invited(&b) == 15).is_some());
    assert_eq!(
        points(&a.karma(a.feed_id()).unwrap(), KarmaKind::Friend),
        10
    );
    // B accepting another invite later credits nobody else: only the first
    // `Joined` counts.
    let code_c = c.create_invite().unwrap();
    b.accept_invite(code_c).unwrap();
    assert!(
        wait_until(T, || c
            .profile(b.feed_id())
            .map(|p| p.i_follow && p.follows_me)
            .unwrap_or(false))
        .is_some()
    );
    assert_eq!(
        points(&c.karma(c.feed_id()).unwrap(), KarmaKind::InvitedFriend),
        0
    );
}
