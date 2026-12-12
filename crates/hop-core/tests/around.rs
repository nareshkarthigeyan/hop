//! profile (#97): what Discover shows "around you": posts popular with my
//! friends this week, and which friends are connected right now.

mod common;

use std::sync::Arc;

use common::*;
use hop_core::HopNode;

fn befriend(a: &Arc<HopNode>, b: &Arc<HopNode>) {
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
}

#[test]
fn popular_with_friends_counts_friends_and_leaves_out_my_own_posts() {
    let mut net = Net::new();
    let (me, b, c, d) = (net.node(), net.node(), net.node(), net.node());
    // B and C are my friends; D is a friend of both (two hops from me).
    befriend(&me, &b);
    befriend(&me, &c);
    befriend(&b, &d);
    befriend(&c, &d);
    let hot = d.post("Ferry at dawn".into(), None, None).unwrap();
    let mild = d.post("New bike bell".into(), None, None).unwrap();
    let mine = me.post("My own post".into(), None, None).unwrap();
    let reply = d
        .post("a reply".into(), Some(hot.id.clone()), None)
        .unwrap();
    // B and C hold every post of D's and mine (D's last post is the reply).
    assert!(
        wait_until(T, || [&b, &c].iter().all(|n| n.head_seq(&d.public_key())
            == d.head_seq(&d.public_key())
            && n.head_seq(&me.public_key()) == me.head_seq(&me.public_key())))
        .is_some(),
        "B and C hold D's posts"
    );
    b.like(hot.id.clone()).unwrap();
    c.repost(hot.id.clone()).unwrap();
    c.like(mild.id.clone()).unwrap();
    b.like(mine.id.clone()).unwrap();
    b.like(reply.id.clone()).unwrap();

    assert!(
        wait_until(T, || {
            let p = me.popular_with_friends(10, false).unwrap();
            p.len() == 2
                && p[0].reposted_by.len() == 1
                && p[0].liked_by.len() == 1
                && p[1].liked_by.len() == 1
        })
        .is_some(),
        "both of D's posts show up: {:?}",
        me.popular_with_friends(10, false)
            .unwrap()
            .iter()
            .map(|p| p.post.text.clone())
            .collect::<Vec<_>>()
    );
    let top = me.popular_with_friends(10, false).unwrap();
    // Two friends on the first, one on the second; never my own post or a reply.
    assert_eq!(top[0].post.id, hot.id);
    assert_eq!(
        top[0]
            .liked_by
            .iter()
            .map(|p| p.feed.clone())
            .collect::<Vec<_>>(),
        vec![b.feed_id()]
    );
    assert_eq!(top[0].reposted_by[0].feed, c.feed_id());
    assert_eq!(top[1].post.id, mild.id);
    assert_eq!(top[1].liked_by[0].feed, c.feed_id());

    // Blocking a liker drops what only they liked.
    me.block(c.feed_id()).unwrap();
    let after = me.popular_with_friends(10, false).unwrap();
    assert_eq!(after.len(), 1);
    assert_eq!(after[0].post.id, hot.id);
    assert!(after[0].reposted_by.is_empty());
}

#[test]
fn friends_online_are_friends_connected_now() {
    let mut net = Net::new();
    let (me, b, c) = (net.node(), net.node(), net.node());
    befriend(&me, &b);
    // C only follows me: not a friend, never listed even when connected.
    c.follow(me.feed_id()).unwrap();
    me.post("hi".into(), None, None).unwrap();
    assert!(
        wait_until(T, || me
            .friends_online()
            .unwrap()
            .iter()
            .any(|p| p.feed == b.feed_id()))
        .is_some(),
        "B is online"
    );
    assert!(
        me.friends_online()
            .unwrap()
            .iter()
            .all(|p| p.feed != c.feed_id())
    );
    b.stop();
    assert!(
        wait_until(T, || me.friends_online().unwrap().is_empty()).is_some(),
        "B went offline"
    );
}
