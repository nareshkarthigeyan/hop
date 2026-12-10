//! profile: link lists (#106), over real iroh endpoints on localhost.

mod common;

use common::*;
use hop_core::{BirthdayView, ProfileLinkView};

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

fn bday(day: u8, month: u8) -> Option<BirthdayView> {
    Some(BirthdayView { day, month })
}

#[test]
fn birthdays_reach_friends_only_and_new_friends_too() {
    let mut net = Net::new();
    let (a, b, c) = (net.node(), net.node(), net.node());
    for n in [&a, &b, &c] {
        n.post("hello".into(), None, None).unwrap();
    }
    // A and B are friends; B and C are friends; C follows A, but A doesn't
    // follow C: C is a friend of a friend.
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    b.follow(c.feed_id()).unwrap();
    c.follow(b.feed_id()).unwrap();
    c.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&b, &a) && holds(&c, &a)).is_some());

    assert!(
        a.set_birthday(bday(30, 2)).is_err(),
        "not a day of the year"
    );
    a.set_birthday(bday(14, 3)).unwrap();
    assert_eq!(a.birthday(a.feed_id()).unwrap(), bday(14, 3));
    let head = a.head_seq(&a.public_key());
    a.set_birthday(bday(14, 3)).unwrap();
    assert_eq!(
        a.head_seq(&a.public_key()),
        head,
        "no change, nothing published"
    );
    assert!(
        wait_until(T, || b.birthday(a.feed_id()).unwrap() == bday(14, 3)).is_some(),
        "B, a friend, sees it"
    );
    let friends = b.friend_birthdays().unwrap();
    assert_eq!(friends.len(), 1);
    assert_eq!(friends[0].feed, a.feed_id());
    // C holds everything A published, and still can't read it.
    assert!(wait_until(T, || c.head_seq(&a.public_key()) >= head).is_some());
    assert_eq!(c.birthday(a.feed_id()).unwrap(), None);
    assert!(c.friend_birthdays().unwrap().is_empty());

    // A follows C back: C is a friend now and gets A's key for the date
    // shared before.
    a.follow(c.feed_id()).unwrap();
    assert!(
        wait_until(T, || c.birthday(a.feed_id()).unwrap() == bday(14, 3)).is_some(),
        "a new friend can read it"
    );

    // Stopping sharing reaches friends too.
    a.set_birthday(None).unwrap();
    assert!(
        wait_until(T, || b.birthday(a.feed_id()).unwrap().is_none()
            && c.birthday(a.feed_id()).unwrap().is_none())
        .is_some()
    );
    assert_eq!(a.birthday(a.feed_id()).unwrap(), None);
}
