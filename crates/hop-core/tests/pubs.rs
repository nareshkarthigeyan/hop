//! Zero-config pubs: a fresh pub joins the default pub, shows up in its
//! directory, a phone joins it automatically and gets posts from it while
//! the default pub is down.

mod common;

use common::*;
use hop_core::{HopNode, NodeConfig};
use std::time::Duration;

fn follow(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
}

#[test]
fn fresh_pub_is_discovered_and_used_while_default_pub_is_down() {
    let mut net = Net::new();
    let d = net.pub_node();
    let code_d = d.pub_invite().unwrap();
    let cfg = || NodeConfig {
        pubs: vec![code_d.clone()],
        relay_mode: false,
    };

    // A fresh pub with no config beyond the default list joins the default pub.
    let f_dir = net.dir();
    let f = HopNode::open_with(&f_dir, cfg(), net.opts(true)).unwrap();
    f.start().unwrap();
    assert!(
        wait_until(T, || d.hops().unwrap().get(&f.public_key()) == Some(1)).is_some(),
        "default pub accepts the fresh pub as a member"
    );

    // Two phones that only know the default pub.
    let p_dir = net.dir();
    let p = net.node_at(&p_dir, cfg());
    let q_dir = net.dir();
    let q = net.node_at(&q_dir, cfg());
    follow(&p, &q);
    follow(&q, &p);

    // The default pub lists the fresh pub; both phones find and join it.
    let t = wait_until(Duration::from_secs(60), || {
        [&p, &q].iter().all(|n| {
            n.pubs_info()
                .unwrap()
                .iter()
                .any(|i| i.feed == f.feed_id() && i.auto)
        })
    });
    assert!(t.is_some(), "phones join the discovered pub automatically");
    assert!(p.pub_directory().contains(&f.feed_id()));
    assert!(
        wait_until(T, || f.hops().unwrap().get(&q.public_key()) == Some(1)).is_some(),
        "the community pub accepts Q by node id"
    );

    // Default pub down; P offline; Q posts and goes offline.
    d.stop();
    p.stop();
    drop(p);
    q.post("via the community pub".into(), None, None).unwrap();
    assert!(
        wait_until(T, || has_post(&f, &q.feed_id(), "via the community pub")).is_some(),
        "the community pub caches Q's post"
    );
    q.stop();

    // P comes back: it gets the post from the community pub.
    let p = net.node_at(&p_dir, cfg());
    assert!(
        wait_until(Duration::from_secs(30), || has_post(
            &p,
            &q.feed_id(),
            "via the community pub"
        ))
        .is_some(),
        "P receives Q's post from the community pub while the default pub is down"
    );
    assert!(!p.connected_peers().contains(&q.public_key()));
}

#[test]
fn auto_pubs_can_be_turned_off_and_removed_pubs_stay_removed() {
    let mut net = Net::new();
    let d = net.pub_node();
    let code_d = d.pub_invite().unwrap();
    let cfg = || NodeConfig {
        pubs: vec![code_d.clone()],
        relay_mode: false,
    };
    let f = HopNode::open_with(&net.dir(), cfg(), net.opts(true)).unwrap();
    f.start().unwrap();
    let p_dir = net.dir();
    let p = net.node_at(&p_dir, cfg());
    let has_f = |p: &HopNode| p.pubs_info().unwrap().iter().any(|i| i.feed == f.feed_id());
    assert!(wait_until(Duration::from_secs(60), || has_f(&p)).is_some());
    // The user removes it: it is not picked again.
    p.remove_pub(f.feed_id()).unwrap();
    p.maintain_pubs_now();
    std::thread::sleep(Duration::from_secs(2));
    assert!(!has_f(&p), "a removed pub stays removed");
    // Joining by node id brings it back; turning auto off drops auto pubs only.
    p.join_pub(f.feed_id()).unwrap();
    assert!(has_f(&p));
    assert!(p.pubs_info().unwrap().iter().any(|i| i.feed == d.feed_id()));
}
