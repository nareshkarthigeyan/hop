//! profile: link lists (#106), over real iroh endpoints on localhost.

mod common;

use common::*;
use hop_core::ProfileLinkView;

fn link(url: &str, title: &str) -> ProfileLinkView {
    ProfileLinkView {
        url: url.into(),
        title: title.into(),
    }
}

#[test]
fn links_replicate_and_unsafe_ones_are_refused() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    a.post("hello".into(), None, None).unwrap();
    b.follow(a.feed_id()).unwrap();
    a.follow(b.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&b, &a)).is_some());

    assert!(b.profile_links(a.feed_id()).unwrap().is_empty());
    a.set_profile_links(vec![
        link(" https://github.com/maya ", ""),
        link("https://letterboxd.com/maya", "  Films "),
    ])
    .unwrap();
    // Trimmed on the way in.
    let mine = a.profile_links(a.feed_id()).unwrap();
    assert_eq!(mine[0].url, "https://github.com/maya");
    assert_eq!(mine[1].title, "Films");
    // Publishing the same list again is a no-op.
    let head = a.head_seq(&a.public_key());
    a.set_profile_links(mine.clone()).unwrap();
    assert_eq!(a.head_seq(&a.public_key()), head);
    assert!(
        wait_until(T, || b.profile_links(a.feed_id()).unwrap() == mine).is_some(),
        "B sees A's links"
    );

    // Unsafe schemes, too many links and repeats are refused, and nothing is published.
    for bad in [
        vec![link("javascript:alert(1)", "")],
        vec![link("data:text/html,x", "")],
        (0..11)
            .map(|i| link(&format!("https://e.com/{i}"), ""))
            .collect(),
        vec![link("https://a.b", ""), link("https://a.b", "")],
        vec![link("https://a.b", &"x".repeat(41))],
    ] {
        assert!(a.set_profile_links(bad).is_err());
    }
    assert_eq!(a.head_seq(&a.public_key()), head);

    // Clearing them replicates too.
    a.set_profile_links(vec![]).unwrap();
    assert!(
        wait_until(T, || b.profile_links(a.feed_id()).unwrap().is_empty()).is_some(),
        "B sees the links cleared"
    );
}
