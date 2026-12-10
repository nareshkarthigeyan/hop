//! profile: link lists (#106), over real iroh endpoints on localhost.

mod common;

use common::*;
use hop_core::{BirthdayView, ImageInput, ProfileLinkView};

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

/// A fake but well-formed WebP of exactly `n` bytes.
fn webp(n: usize, seed: u32) -> Vec<u8> {
    let mut v = Vec::with_capacity(n);
    v.extend_from_slice(b"RIFF");
    v.extend_from_slice(&((n - 8) as u32).to_le_bytes());
    v.extend_from_slice(b"WEBPVP8 ");
    let mut x = seed.wrapping_mul(2654435761).wrapping_add(1);
    while v.len() < n {
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        v.push(x as u8);
    }
    v
}

fn image(seed: u32) -> ImageInput {
    ImageInput {
        data: webp(20_000, seed),
        preview: vec![1, 2, 3],
        width: 800,
        height: 600,
        mime: "image/webp".into(),
    }
}

#[test]
fn a_private_profile_seals_photos_to_friends() {
    let mut net = Net::new();
    let (a, b, c) = (net.node(), net.node(), net.node());
    for n in [&a, &b, &c] {
        n.post("hello".into(), None, None).unwrap();
    }
    // A and B are friends; C follows A (and B), A doesn't follow C back.
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    b.follow(c.feed_id()).unwrap();
    c.follow(b.feed_id()).unwrap();
    c.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&b, &a) && holds(&c, &a)).is_some());

    assert!(!b.profile_private(a.feed_id()).unwrap());
    a.set_profile_private(true).unwrap();
    let head = a.head_seq(&a.public_key());
    a.set_profile_private(true).unwrap();
    assert_eq!(
        a.head_seq(&a.public_key()),
        head,
        "no change, nothing published"
    );

    let img = image(1);
    let photo = a
        .post_photo("lake".into(), vec![img.clone()], false)
        .unwrap();
    assert!(photo.is_photo);
    // A text post stays public.
    let text = a.post("public words".into(), None, None).unwrap();
    // A sees their own photo, image decrypted.
    let hash = photo.images[0].hash.clone();
    assert_eq!(a.image(hash.clone()), Some(img.data.clone()));

    let has = |n: &hop_core::HopNode, id: &str| {
        n.posts_by(a.feed_id(), 50, None)
            .unwrap()
            .iter()
            .any(|p| p.id == id)
    };
    // B, a friend, sees the photo and gets the picture.
    assert!(
        wait_until(T, || has(&b, &photo.id)
            && b.profile_private(a.feed_id()).unwrap())
        .is_some(),
        "B sees the private photo"
    );
    assert!(
        wait_until(T, || b.image(hash.clone()) == Some(img.data.clone())).is_some(),
        "B opens the picture"
    );
    // C holds all of A's feed but sees only the text post; the photo stays sealed.
    let a_head = a.head_seq(&a.public_key());
    assert!(wait_until(T, || c.head_seq(&a.public_key()) >= a_head).is_some());
    assert!(has(&c, &text.id));
    assert!(!has(&c, &photo.id));
    assert!(c.profile_private(a.feed_id()).unwrap());
    assert_eq!(c.sealed_photo_count(a.feed_id()).unwrap(), 1);
    if let Some(bytes) = c.image(hash.clone()) {
        assert_ne!(
            bytes, img.data,
            "C may relay the blob but never sees the picture"
        );
    }

    // A follows C back: C becomes a friend and can open the earlier photo.
    a.follow(c.feed_id()).unwrap();
    assert!(
        wait_until(T, || has(&c, &photo.id)).is_some(),
        "a new friend sees earlier private photos"
    );
    assert_eq!(c.sealed_photo_count(a.feed_id()).unwrap(), 0);

    // Going public: the next photo is an ordinary one.
    a.set_profile_private(false).unwrap();
    let open = a
        .post_photo("public now".into(), vec![image(2)], false)
        .unwrap();
    assert!(wait_until(T, || has(&c, &open.id)).is_some());
}
