//! reconnect (#124): the app's self-healing hooks over real iroh endpoints on
//! localhost: link health, network changes and the in-process restart.

mod common;

use std::time::Duration;

use common::*;

#[test]
fn restart_keeps_identity_and_data_and_reconnects() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    b.post("before".into(), None, None).unwrap();
    assert!(wait_until(T, || has_post(&a, &b.feed_id(), "before")).is_some());
    let h = a.link_health().expect("running");
    assert!(h.peers > 0, "{h:?}");
    let id = a.feed_id();

    a.restart_network().unwrap();

    assert_eq!(a.feed_id(), id, "same identity");
    assert!(has_post(&a, &b.feed_id(), "before"), "same store");
    assert!(a.link_health().is_some(), "running again");
    assert!(
        wait_until(T, || !a.connected_peers().is_empty()).is_some(),
        "reconnects to b"
    );
    b.post("after".into(), None, None).unwrap();
    assert!(
        wait_until(T, || has_post(&a, &b.feed_id(), "after")).is_some(),
        "new posts flow after the restart"
    );
    // And the other way: b sees a again (a's presence came back).
    a.post("a is back".into(), None, None).unwrap();
    assert!(wait_until(T, || has_post(&b, &a.feed_id(), "a is back")).is_some());
}

#[test]
fn a_stopped_node_reports_nothing_and_is_not_restarted() {
    let mut net = Net::new();
    let a = net.node();
    assert!(a.link_health().is_some());
    a.stop();
    assert_eq!(a.link_health(), None);
    a.restart_network().unwrap();
    assert_eq!(a.link_health(), None, "stopped on purpose stays stopped");
    a.network_changed(); // harmless while stopped
}

#[test]
fn a_network_change_redials_a_pub_that_came_back() {
    let mut net = Net::new();
    let p = net.pub_node();
    let a = net.node();
    a.join_pub(p.feed_id()).unwrap();
    assert!(
        wait_until(T, || a.link_health().is_some_and(|h| h.pub_connected)).is_some(),
        "a reaches its pub"
    );
    assert_eq!(a.link_health().unwrap().pubs, 1);

    // The pub goes away long enough for a's redials to fail and back off.
    p.stop();
    assert!(
        wait_until(T, || !a.link_health().unwrap().pub_connected).is_some(),
        "a notices"
    );
    std::thread::sleep(Duration::from_secs(4));
    p.start().unwrap();
    a.network_changed();
    let t = wait_until(T, || a.link_health().unwrap().pub_connected);
    assert!(t.is_some(), "a reaches the pub again");
}
