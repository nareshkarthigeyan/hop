//! End-to-end tests over real iroh endpoints on localhost, fully offline.

mod common;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use common::*;
use hop_core::{HopEvent, HopListener, HopNode, NodeConfig, NotificationKind};

fn follow(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
}

#[test]
fn two_hop_replication_and_no_leakage() {
    let mut net = Net::new();
    let (a, b, c, d) = (net.node(), net.node(), net.node(), net.node());
    for n in [&b, &c, &d] {
        n.post(format!("hello from {}", n.feed_id()), None, None)
            .unwrap();
    }
    follow(&a, &b);
    follow(&b, &c);
    follow(&c, &d);
    assert!(
        wait_until(T, || holds(&a, &b) && holds(&a, &c)).is_some(),
        "A should hold B and C"
    );
    assert!(has_post(
        &a,
        &c.feed_id(),
        &format!("hello from {}", c.feed_id())
    ));
    // Give D's feed every chance to leak.
    std::thread::sleep(Duration::from_secs(2));
    assert!(!holds(&a, &d), "A must not replicate D (3 hops)");
    let hops = a.hops().unwrap();
    assert_eq!(hops.get(&b.public_key()), Some(1));
    assert_eq!(hops.get(&c.public_key()), Some(2));
    assert_eq!(hops.get(&d.public_key()), None);
    // Network timeline shows hop 2, home shows hop 0..1.
    let home = a.home_timeline(50, None).unwrap();
    assert!(home.iter().all(|p| p.author.feed != c.feed_id()));
    let netw = a.network_timeline(50, None).unwrap();
    assert!(netw.iter().any(|p| p.author.feed == c.feed_id()));
    assert_eq!(a.profile(c.feed_id()).unwrap().hop, Some(2));
    let sugg = a.suggestions(10).unwrap();
    assert_eq!(sugg.len(), 1);
    assert_eq!(sugg[0].feed, c.feed_id());

    // Unfollow drops B and C and prunes them.
    a.unfollow(b.feed_id()).unwrap();
    assert!(
        wait_until(T, || !holds(&a, &b) && !holds(&a, &c)).is_some(),
        "pruned after unfollow"
    );
}

#[test]
fn live_post_propagates_quickly() {
    let mut net = Net::new();
    let (a, b, c) = (net.node(), net.node(), net.node());
    follow(&a, &b);
    follow(&b, &c);
    assert!(wait_until(T, || a.replication_set().unwrap().contains(&c.public_key())).is_some());
    // Let the initial sync settle.
    assert!(wait_until(T, || !a.connected_peers().is_empty()).is_some());
    std::thread::sleep(Duration::from_millis(500));
    b.post("live from B".into(), None, None).unwrap();
    let t = wait_until(Duration::from_secs(5), || {
        has_post(&a, &b.feed_id(), "live from B")
    });
    assert!(t.is_some(), "B's post should reach A within 5s");
    // Two hops away, possibly relayed through B.
    c.post("live from C".into(), None, None).unwrap();
    let t2 = wait_until(Duration::from_secs(5), || {
        has_post(&a, &c.feed_id(), "live from C")
    });
    assert!(t2.is_some(), "C's post should reach A within 5s");
    eprintln!("propagation: hop1 {:?}, hop2 {:?}", t.unwrap(), t2.unwrap());
}

#[test]
fn likes_replies_threads_notifications() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    follow(&a, &b);
    // B's follow must come after A's (by the clock) to read as accepting A's
    // friend request; in the same millisecond it reads as a request.
    std::thread::sleep(Duration::from_millis(5));
    follow(&b, &a);
    let root = a.post("what do you think?".into(), None, None).unwrap();
    assert!(wait_until(T, || b.thread(root.id.clone()).is_ok()).is_some());
    b.like(root.id.clone()).unwrap();
    let reply = b
        .post("great question".into(), Some(root.id.clone()), None)
        .unwrap();
    let nested = a
        .post("thanks!".into(), Some(reply.id.clone()), None)
        .unwrap();
    b.repost(root.id.clone()).unwrap();
    b.post("quoting".into(), None, Some(root.id.clone()))
        .unwrap();

    assert!(
        wait_until(T, || {
            a.thread(root.id.clone())
                .map(|t| t.post.like_count == 1 && t.replies.len() == 1 && t.post.repost_count == 1)
                .unwrap_or(false)
        })
        .is_some(),
        "A sees like, reply and repost"
    );
    let t = a.thread(nested.id.clone()).unwrap();
    assert_eq!(t.ancestors.len(), 2);
    assert_eq!(t.ancestors[0].id, root.id);
    assert_eq!(
        t.post.reply_to_handle.as_deref(),
        Some(b.me().unwrap().handle.as_str())
    );

    assert!(
        wait_until(T, || {
            let kinds: Vec<_> = a
                .notifications(50)
                .unwrap()
                .iter()
                .map(|n| n.kind)
                .collect();
            [
                NotificationKind::Like,
                NotificationKind::Reply,
                NotificationKind::Repost,
                NotificationKind::Quote,
                // A followed B first, so B's follow reads as accepting A's
                // friend request (0.6).
                NotificationKind::FriendAccepted,
            ]
            .iter()
            .all(|k| kinds.contains(k))
        })
        .is_some(),
        "A gets like/reply/repost/quote/friend notifications"
    );
    a.mark_notifications_read().unwrap();
    assert!(a.notifications(50).unwrap().iter().all(|n| n.read));

    // B's timeline shows the repost with reposted_by.
    let home = b.home_timeline(50, None).unwrap();
    assert!(
        home.iter().any(|p| p.id == root.id
            && p.reposted_by.as_ref().map(|r| r.feed.clone()) == Some(b.feed_id()))
    );
    // Quote is resolved.
    assert!(
        home.iter()
            .any(|p| p.quote.as_ref().is_some_and(|q| q.id == root.id))
    );

    // Delete propagates as a tombstone.
    a.delete_post(root.id.clone()).unwrap();
    assert!(
        wait_until(T, || b
            .thread(root.id.clone())
            .map(|t| t.post.text.is_none())
            .unwrap_or(false))
        .is_some()
    );
    // Unlike.
    b.unlike(root.id.clone()).unwrap();
    assert!(
        wait_until(T, || a
            .thread(root.id.clone())
            .map(|t| t.post.like_count == 0)
            .unwrap_or(false))
        .is_some()
    );
    assert_eq!(a.likes_by(b.feed_id(), 10, None).unwrap().len(), 0);
    assert_eq!(a.replies_by(b.feed_id(), 10, None).unwrap().len(), 1);
    let found = a.search("great".into()).unwrap();
    assert_eq!(found.posts.len(), 1);
}

#[test]
fn dms_between_two_hop_peers_private_to_third_party() {
    let mut net = Net::new();
    let (a, b, c) = (net.node(), net.node(), net.node());
    follow(&a, &b);
    follow(&b, &c);
    follow(&b, &a);
    assert!(wait_until(T, || a.hops().unwrap().get(&c.public_key()) == Some(2)).is_some());
    a.send_message(c.feed_id(), "hi C, it's A".into()).unwrap();
    // C does not replicate A; the DM hint makes C start.
    assert!(
        wait_until(T, || {
            c.messages(a.feed_id(), 10)
                .map(|m| m.iter().any(|x| x.text == "hi C, it's A" && !x.from_me))
                .unwrap_or(false)
        })
        .is_some(),
        "C receives A's DM"
    );
    c.send_message(a.feed_id(), "hey A".into()).unwrap();
    assert!(
        wait_until(T, || {
            a.messages(c.feed_id(), 10)
                .map(|m| m.len() == 2 && m[1].text == "hey A")
                .unwrap_or(false)
        })
        .is_some(),
        "A receives C's reply"
    );
    let conv = a.conversations().unwrap();
    assert_eq!(conv.len(), 1);
    assert_eq!(conv[0].peer.feed, c.feed_id());
    // B replicates A's feed (incl. the DM message) but cannot read it.
    assert!(wait_until(T, || b.head_seq(&a.public_key()) >= 2).is_some());
    assert!(b.conversations().unwrap().is_empty());
    // Messaging someone outside 2 hops is refused.
    let far = net.node();
    assert!(a.send_message(far.feed_id(), "x".into()).is_err());
}

#[test]
fn invite_accept_auto_follows_both_ways() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    a.set_profile(Some("Alice".into()), Some("hi".into()))
        .unwrap();
    let code = a.create_invite().unwrap();
    assert!(code.starts_with("hop1."));
    let inviter = b.accept_invite(code).unwrap();
    assert_eq!(inviter.feed, a.feed_id());
    assert!(
        wait_until(T, || {
            a.profile(b.feed_id())
                .map(|p| p.i_follow && p.follows_me)
                .unwrap_or(false)
        })
        .is_some(),
        "both follow each other"
    );
    assert!(
        wait_until(T, || b
            .profile(a.feed_id())
            .unwrap()
            .display_name
            .as_deref()
            == Some("Alice"))
        .is_some()
    );
    assert!(
        a.notifications(10)
            .unwrap()
            .iter()
            .any(|n| n.kind == NotificationKind::InviteAccepted)
    );
    // Bad codes are rejected cleanly.
    assert!(b.accept_invite("hop1.notbase32!".into()).is_err());
    assert!(a.accept_invite(a.create_invite().unwrap()).is_err());
}

#[test]
fn block_stops_replication() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    follow(&a, &b);
    b.post("before block".into(), None, None).unwrap();
    assert!(wait_until(T, || has_post(&a, &b.feed_id(), "before block")).is_some());
    a.block(b.feed_id()).unwrap();
    assert!(!holds(&a, &b), "blocked feed is pruned");
    assert!(a.profile(b.feed_id()).unwrap().blocked);
    b.post("after block".into(), None, None).unwrap();
    std::thread::sleep(Duration::from_secs(2));
    assert!(!holds(&a, &b), "blocked feed never replicated again");
    assert!(
        a.home_timeline(50, None)
            .unwrap()
            .iter()
            .all(|p| p.author.feed != b.feed_id())
    );
    a.unblock(b.feed_id()).unwrap();
    a.follow(b.feed_id()).unwrap();
    assert!(wait_until(T, || has_post(&a, &b.feed_id(), "after block")).is_some());
}

#[test]
fn pub_caches_feeds_for_offline_authors() {
    let mut net = Net::new();
    let p = net.pub_node();
    let code = p.pub_invite().unwrap();
    assert_eq!(code, p.pub_invite().unwrap(), "pub invite is stable");
    let a_dir = net.dir();
    let a = net.node_at(
        &a_dir,
        NodeConfig {
            pubs: vec![code.clone()],
            relay_mode: false,
        },
    );
    let b = net.node();
    let c = net.node();
    b.accept_invite(code.clone()).unwrap();
    c.accept_invite(code.clone()).unwrap();
    // The pub follows its members...
    assert!(
        wait_until(T, || {
            let h = p.hops().unwrap();
            [&a, &b, &c]
                .iter()
                .all(|n| h.get(&n.public_key()) == Some(1))
        })
        .is_some(),
        "pub follows all members"
    );
    // ...but members are not 2 hops apart through the pub.
    follow(&a, &b);
    assert!(
        wait_until(T, || holds(&a, &p)).is_some(),
        "A replicates the pub's feed"
    );
    std::thread::sleep(Duration::from_secs(1));
    assert_eq!(
        a.hops().unwrap().get(&c.public_key()),
        None,
        "pub edges ignored"
    );
    assert!(
        !a.home_timeline(10, None)
            .unwrap()
            .iter()
            .any(|x| x.author.feed == p.feed_id())
    );

    a.stop();
    b.post("cached by the pub".into(), None, None).unwrap();
    assert!(wait_until(T, || has_post(&p, &b.feed_id(), "cached by the pub")).is_some());
    b.stop();
    drop(a);
    let a = net.node_at(
        &a_dir,
        NodeConfig {
            pubs: vec![code],
            relay_mode: false,
        },
    );
    assert!(
        wait_until(T, || has_post(&a, &b.feed_id(), "cached by the pub")).is_some(),
        "A gets B's post from the pub while B is offline"
    );
    assert!(!a.connected_peers().contains(&b.public_key()));
}

#[test]
fn restart_persists_everything() {
    let mut net = Net::new();
    let dir = net.dir();
    let b = net.node();
    let (id, post_id) = {
        let a = net.node_at(&dir, NodeConfig::default());
        follow(&a, &b);
        let p = a.post("persisted".into(), None, None).unwrap();
        b.post("from b".into(), None, None).unwrap();
        assert!(wait_until(T, || has_post(&a, &b.feed_id(), "from b")).is_some());
        a.stop();
        (a.feed_id(), p.id)
    };
    let a = HopNode::open_with(&dir, NodeConfig::default(), net.opts(false)).unwrap();
    assert_eq!(a.feed_id(), id);
    assert!(a.thread(post_id).is_ok());
    assert!(has_post(&a, &b.feed_id(), "from b"));
    assert!(a.profile(b.feed_id()).unwrap().i_follow);
    a.start().unwrap();
    b.post("while restarted".into(), None, None).unwrap();
    assert!(wait_until(T, || has_post(&a, &b.feed_id(), "while restarted")).is_some());
}

#[test]
fn restore_from_mnemonic() {
    let mut net = Net::new();
    let b = net.node();
    let words;
    let a_feed;
    {
        let a = net.node();
        follow(&a, &b);
        follow(&b, &a);
        a.post("my first post".into(), None, None).unwrap();
        a.post("my second post".into(), None, None).unwrap();
        assert!(wait_until(T, || b.head_seq(&a.public_key()) == 3).is_some());
        words = a.export_mnemonic().unwrap();
        a_feed = a.feed_id();
        a.stop();
    }
    assert_eq!(words.split(' ').count(), 24);
    let dir = net.dir();
    let a2 = HopNode::restore_with(&dir, &words, NodeConfig::default(), net.opts(false)).unwrap();
    assert_eq!(a2.feed_id(), a_feed);
    assert!(a2.is_restoring());
    assert!(
        a2.post("too early".into(), None, None).is_err(),
        "no forking own feed while restoring"
    );
    a2.start().unwrap();
    // B follows A, so B dials A's (unchanged) node id and hands back A's feed.
    assert!(
        wait_until(T, || !a2.is_restoring()
            && a2.head_seq(&a2.public_key()) == 3)
        .is_some(),
        "own feed restored"
    );
    assert!(has_post(&a2, &a_feed, "my second post"));
    assert!(
        a2.profile(b.feed_id()).unwrap().i_follow,
        "follows restored"
    );
    a2.post("after restore".into(), None, None).unwrap();
    assert_eq!(a2.head_seq(&a2.public_key()), 4);
    assert!(wait_until(T, || has_post(&b, &a_feed, "after restore")).is_some());
    // Restoring into a directory owned by someone else is refused.
    let other = net.dir();
    let _ = net.node_at(&other, NodeConfig::default());
    assert!(HopNode::restore_with(&other, &words, NodeConfig::default(), net.opts(false)).is_err());
}

#[derive(Default, Clone)]
struct Recorder(Arc<Mutex<Vec<HopEvent>>>);

impl HopListener for Recorder {
    fn on_event(&self, event: HopEvent) {
        self.0.lock().unwrap().push(event);
    }
}

#[test]
fn listener_receives_events_and_status() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    let rec = Recorder::default();
    a.set_listener(Box::new(rec.clone()));
    follow(&a, &b);
    follow(&b, &a);
    b.post("ping".into(), None, None).unwrap();
    b.send_message(a.feed_id(), "dm ping".into()).unwrap();
    assert!(
        wait_until(T, || {
            let ev = rec.0.lock().unwrap();
            ev.contains(&HopEvent::TimelineChanged)
                && ev.contains(&HopEvent::StatusChanged)
                && ev.contains(&HopEvent::MessagesChanged {
                    with_feed: b.feed_id(),
                })
        })
        .is_some()
    );
    let s = a.status().unwrap();
    assert!(s.online && s.peers >= 1 && s.feeds >= 2 && s.messages >= 3);
    assert_eq!(s.node_id, a.feed_id());
}

/// With fewer outbound slots than followed feeds, rotation must give every
/// followed author a turn. Each author here is the only source of its feed,
/// so a peer that never gets a slot again never delivers anything new (the
/// dialer used to hand each freed slot back to the same peers, in key order).
#[test]
fn rotation_gives_every_followed_author_a_turn() {
    let mut net = Net::new();
    let dir = net.dir();
    let mut opts = net.opts(false);
    if let Some(cfg) = opts.net.as_mut() {
        cfg.max_outbound = 1;
    }
    let a = HopNode::open_with(&dir, NodeConfig::default(), opts).unwrap();
    a.start().unwrap();
    let authors = [net.node(), net.node(), net.node()];
    for x in &authors {
        follow(&a, x);
    }
    // Follows dial at once (above the limit); wait until rotation has
    // trimmed A back to its single slot, so everything after this has to
    // come through rotation.
    assert!(wait_until(T, || a.connected_peers().len() == 1).is_some());
    std::thread::sleep(Duration::from_secs(2));
    for x in &authors {
        x.post(format!("news from {}", x.feed_id()), None, None)
            .unwrap();
    }
    for x in &authors {
        let text = format!("news from {}", x.feed_id());
        assert!(
            wait_until(T, || has_post(&a, &x.feed_id(), &text)).is_some(),
            "a followed author never got a connection slot"
        );
    }
}

/// Backup words restored on a second device instead of linking it: both copies posted at the
/// same place, so friends refuse the phone's posts from then on. Refetching its own feed puts
/// the phone on the version friends kept, and its posts reach them again.
#[test]
fn a_copy_that_went_apart_refetches_its_feed_and_posts_again() {
    let mut net = Net::new();
    let b = net.node();
    let phone_dir = net.dir();
    let words;
    let feed;
    let head;
    {
        let phone = net.node_at(&phone_dir, NodeConfig::default());
        follow(&phone, &b);
        follow(&b, &phone);
        phone.post("before".into(), None, None).unwrap();
        head = phone.head_seq(&phone.public_key());
        assert!(wait_until(T, || b.head_seq(&phone.public_key()) == head).is_some());
        words = phone.export_mnemonic().unwrap();
        feed = phone.feed_id();
        phone.stop();
    }
    // The laptop restores the words and posts while the phone is away.
    let laptop =
        HopNode::restore_with(&net.dir(), &words, NodeConfig::default(), net.opts(false)).unwrap();
    laptop.start().unwrap();
    assert!(
        wait_until(T, || !laptop.is_restoring()
            && laptop.head_seq(&laptop.public_key()) == head)
        .is_some()
    );
    laptop.post("from the laptop".into(), None, None).unwrap();
    laptop
        .post("more from the laptop".into(), None, None)
        .unwrap();
    assert!(wait_until(T, || has_post(&b, &feed, "more from the laptop")).is_some());
    laptop.stop();
    drop(laptop);

    // The phone, offline meanwhile, posted at the same place; friends never take it.
    let phone = HopNode::open_with(&phone_dir, NodeConfig::default(), net.opts(false)).unwrap();
    phone.post("from the phone".into(), None, None).unwrap();
    assert!(!phone.own_feed_apart());
    phone.start().unwrap();
    // The friend's longer copy doesn't chain on the phone's: the phone sees it went apart.
    assert!(
        wait_until(T, || phone.own_feed_apart()).is_some(),
        "the phone notices"
    );
    let refused = phone.post("still the phone".into(), None, None);
    assert!(
        refused.is_err_and(|e| e.to_string().contains("another device")),
        "and stops posting"
    );
    assert!(
        !has_post(&b, &feed, "from the phone"),
        "a friend refuses the phone's version"
    );

    assert!(phone.refetch_own_feed().unwrap() >= 1);
    assert!(
        phone.post("too early".into(), None, None).is_err(),
        "no posting before the feed is back"
    );
    assert!(
        wait_until(T, || !phone.is_restoring()
            && has_post(&phone, &feed, "from the laptop"))
        .is_some(),
        "the phone takes back the version friends kept"
    );
    assert!(!has_post(&phone, &feed, "from the phone"));
    assert!(!phone.own_feed_apart() && !phone.own_feed_refetching());
    phone.post("phone again".into(), None, None).unwrap();
    assert!(
        wait_until(T, || has_post(&b, &feed, "phone again")).is_some(),
        "and friends take its posts again"
    );
}
