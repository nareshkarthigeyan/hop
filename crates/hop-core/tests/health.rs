//! Network health: a pub's last sync and whether my latest post reached it;
//! hop 1 / hop 2 reach.

mod common;

use common::*;
use hop_core::NodeConfig;

#[test]
fn network_health_reports_pubs_reach_and_latest_post() {
    let mut net = Net::new();
    let d = net.pub_node();
    let cfg = || NodeConfig {
        pubs: vec![d.pub_invite().unwrap()],
        relay_mode: false,
    };
    let p_dir = net.dir();
    let p = net.node_at(&p_dir, cfg());
    let q_dir = net.dir();
    let q = net.node_at(&q_dir, cfg());
    let r_dir = net.dir();
    let r = net.node_at(&r_dir, cfg());
    // P follows Q, Q follows R: R is a friend of a friend for P.
    p.follow(q.feed_id()).unwrap();
    q.follow(r.feed_id()).unwrap();

    let before = p.network_health().unwrap();
    assert_eq!(before.latest_post_seq, None);
    assert_eq!(before.latest_post_pubs, 0);

    p.post("hello pub".into(), None, None).unwrap();
    let t = wait_until(T, || {
        let h = p.network_health().unwrap();
        h.latest_post_seq.is_some()
            && h.latest_post_pubs >= 1
            && h.following == 1
            && h.friends_of_friends == 1
            && h.pubs
                .iter()
                .any(|x| x.feed == d.feed_id() && x.last_sync_ms.is_some())
    });
    assert!(t.is_some(), "{:?}", p.network_health().unwrap());

    // The record survives the connection: with the pub down it still says
    // when it last synced and that it holds the post.
    d.stop();
    let h = p.network_health().unwrap();
    let pubh = h.pubs.iter().find(|x| x.feed == d.feed_id()).unwrap();
    assert!(pubh.last_sync_ms.is_some());
    assert!(h.latest_post_pubs >= 1);
}
