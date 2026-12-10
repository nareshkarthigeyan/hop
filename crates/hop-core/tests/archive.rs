//! Photo archive (feed) over real iroh endpoints on localhost.

mod common;

use common::*;

#[test]
fn archiving_hides_a_post_on_followers_phones_and_restoring_shows_it() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    a.post("hello".into(), None, None).unwrap();
    b.post("hello".into(), None, None).unwrap();
    b.follow(a.feed_id()).unwrap();
    a.follow(b.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&b, &a)).is_some());

    let keep = a.post("keep this".into(), None, None).unwrap();
    let hide = a.post("hide this".into(), None, None).unwrap();
    let b_sees = |id: &str| {
        b.posts_by(a.feed_id(), 50, None)
            .unwrap()
            .iter()
            .any(|x| x.id == id)
    };
    assert!(wait_until(T, || b_sees(&keep.id) && b_sees(&hide.id)).is_some());

    a.archive_post(hide.id.clone()).unwrap();
    // Gone from the author's own profile and timeline, listed in the archive.
    assert!(
        !a.posts_by(a.feed_id(), 50, None)
            .unwrap()
            .iter()
            .any(|x| x.id == hide.id)
    );
    assert!(
        !a.home_timeline(50, None)
            .unwrap()
            .iter()
            .any(|x| x.id == hide.id)
    );
    let mine = a.archived_posts(50, None).unwrap();
    assert_eq!(
        mine.iter().map(|p| p.id.clone()).collect::<Vec<_>>(),
        vec![hide.id.clone()]
    );
    // ...and from the follower's phone once the message arrives.
    assert!(
        wait_until(T, || !b_sees(&hide.id)).is_some(),
        "B stops showing the archived post"
    );
    assert!(b_sees(&keep.id));
    assert!(
        !b.home_timeline(50, None)
            .unwrap()
            .iter()
            .any(|x| x.id == hide.id)
    );
    // Archiving twice is harmless.
    a.archive_post(hide.id.clone()).unwrap();

    a.unarchive_post(hide.id.clone()).unwrap();
    assert!(a.archived_posts(50, None).unwrap().is_empty());
    assert!(
        wait_until(T, || b_sees(&hide.id)).is_some(),
        "B shows it again"
    );
}

#[test]
fn only_my_own_live_posts_can_be_archived() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    let mine = a.post("mine".into(), None, None).unwrap();
    assert!(b.archive_post(mine.id.clone()).is_err(), "not B's post");
    assert!(a.archive_post("nonsense".into()).is_err());
    a.delete_post(mine.id.clone()).unwrap();
    assert!(
        a.archive_post(mine.id).is_err(),
        "deleted posts can't be archived"
    );
}

#[test]
fn photos_are_marked_and_attached_images_are_not() {
    use hop_core::ImageInput;
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    a.post("hello".into(), None, None).unwrap();
    b.post("hello".into(), None, None).unwrap();
    b.follow(a.feed_id()).unwrap();
    a.follow(b.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&b, &a)).is_some());

    // A tiny valid WebP header is enough for the core's type sniffing.
    let webp = {
        let mut v = b"RIFF".to_vec();
        v.extend_from_slice(&[0x1a, 0, 0, 0]);
        v.extend_from_slice(b"WEBPVP8 ");
        v.extend_from_slice(&[0; 16]);
        v
    };
    let img = || ImageInput {
        data: webp.clone(),
        preview: vec![1, 2, 3],
        width: 4,
        height: 4,
        mime: "image/webp".into(),
    };
    assert!(a.post_photo("no pictures".into(), vec![], false).is_err());
    let photo = a.post_photo("sunset".into(), vec![img()], false).unwrap();
    let mut quiet_img = img();
    quiet_img.data.push(9); // a different image
    let quiet = a
        .post_photo("just for my profile".into(), vec![quiet_img], true)
        .unwrap();
    assert!(quiet.is_photo && quiet.is_quiet && !photo.is_quiet);
    let attached = a
        .post_with_images("text with a picture".into(), None, None, vec![img()])
        .unwrap();
    assert!(photo.is_photo);
    assert!(!attached.is_photo);

    let seen = |id: &str| {
        b.posts_by(a.feed_id(), 50, None)
            .unwrap()
            .into_iter()
            .find(|x| x.id == id)
    };
    assert!(
        wait_until(T, || seen(&photo.id).is_some_and(|p| p.is_photo)).is_some(),
        "B sees a photo"
    );
    assert!(
        wait_until(T, || seen(&quiet.id)
            .is_some_and(|p| p.is_photo && p.is_quiet))
        .is_some(),
        "B knows the quiet photo is quiet"
    );
    // The attached-pictures post may replicate after the photo: wait for it too.
    assert!(
        wait_until(T, || seen(&attached.id).is_some_and(|p| !p.is_photo)).is_some(),
        "B sees a post with pictures, not a photo"
    );
}

#[test]
fn albums_replicate_and_can_be_renamed_and_deleted() {
    use hop_core::ImageInput;
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    a.post("hello".into(), None, None).unwrap();
    b.post("hello".into(), None, None).unwrap();
    b.follow(a.feed_id()).unwrap();
    a.follow(b.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&b, &a)).is_some());

    let webp = {
        let mut v = b"RIFF".to_vec();
        v.extend_from_slice(&[0x1a, 0, 0, 0]);
        v.extend_from_slice(b"WEBPVP8 ");
        v.extend_from_slice(&[0; 16]);
        v
    };
    let shoot = |caption: &str, n: u8| {
        let mut data = webp.clone();
        data.push(n); // a different image each time
        a.post_photo(
            caption.into(),
            vec![ImageInput {
                data,
                preview: vec![1, 2, 3],
                width: 4,
                height: 4,
                mime: "image/webp".into(),
            }],
            false,
        )
        .unwrap()
    };
    let (p1, p2, p3) = (shoot("one", 1), shoot("two", 2), shoot("three", 3));
    let plain = a.post("not a photo".into(), None, None).unwrap();
    // A text post with pictures is media too, and can go in an album (#40).
    let mut pic = webp.clone();
    pic.push(9);
    let pictured = a
        .post_with_images(
            "a post with a picture".into(),
            None,
            None,
            vec![ImageInput {
                data: pic,
                preview: vec![1, 2, 3],
                width: 4,
                height: 4,
                mime: "image/webp".into(),
            }],
        )
        .unwrap();
    a.set_photo_album(pictured.id.clone(), Some("Photography".into()))
        .unwrap();

    a.set_photo_album(p1.id.clone(), Some("Art".into()))
        .unwrap();
    a.set_photo_album(p2.id.clone(), Some(" Art ".into()))
        .unwrap(); // trimmed
    a.set_photo_album(p3.id.clone(), Some("Photography".into()))
        .unwrap();
    assert!(
        a.set_photo_album(plain.id.clone(), Some("Art".into()))
            .is_err(),
        "only media"
    );
    assert!(
        b.set_photo_album(p1.id.clone(), Some("Mine".into()))
            .is_err(),
        "only the author"
    );
    assert!(
        a.set_photo_album(p1.id.clone(), Some("x".repeat(31)))
            .is_err(),
        "name too long"
    );

    let names = |n: &hop_core::HopNode| -> Vec<(String, u32)> {
        n.photo_albums(a.feed_id())
            .unwrap()
            .into_iter()
            .map(|x| (x.name, x.count))
            .collect()
    };
    let want = vec![("Photography".to_string(), 2), ("Art".to_string(), 2)];
    assert_eq!(names(&a), want);
    assert!(
        wait_until(T, || names(&b) == want).is_some(),
        "B sees the albums: {:?}",
        names(&b)
    );
    assert_eq!(
        b.album_photos(a.feed_id(), "Art".into(), 10, None)
            .unwrap()
            .len(),
        2
    );

    // The album others see first: only an album that exists, and it replicates.
    assert_eq!(
        b.default_album(a.feed_id()).unwrap(),
        None,
        "all photos until chosen"
    );
    assert!(a.set_default_album(Some("Nope".into())).is_err());
    a.set_default_album(Some("Art".into())).unwrap();
    assert!(
        wait_until(T, || b.default_album(a.feed_id()).unwrap().as_deref()
            == Some("Art"))
        .is_some(),
        "B opens A's photos on Art"
    );

    // The grid layout others see: published once per change, and it replicates.
    assert_eq!(b.profile_grid(a.feed_id()).unwrap(), None);
    a.set_profile_grid(2).unwrap();
    let head = a.head_seq(&a.public_key());
    a.set_profile_grid(2).unwrap();
    assert_eq!(
        a.head_seq(&a.public_key()),
        head,
        "no new message when it doesn't change"
    );
    assert!(
        wait_until(T, || b.profile_grid(a.feed_id()).unwrap() == Some(2)).is_some(),
        "B lays out A's grid as A chose"
    );

    a.rename_photo_album("Art".into(), "Paintings".into())
        .unwrap();
    let renamed = vec![("Paintings".to_string(), 2), ("Photography".to_string(), 1)];
    let got = names(&a);
    assert!(
        got.iter().any(|(n, c)| n == "Paintings" && *c == 2),
        "{got:?}"
    );
    assert!(
        wait_until(T, || {
            let n = names(&b);
            n.iter().any(|(x, c)| x == "Paintings" && *c == 2) && !n.iter().any(|(x, _)| x == "Art")
        })
        .is_some()
    );
    let _ = renamed;
    assert!(
        wait_until(T, || b.default_album(a.feed_id()).unwrap().as_deref()
            == Some("Paintings"))
        .is_some(),
        "the default follows a rename"
    );

    a.delete_photo_album("Paintings".into()).unwrap();
    assert!(wait_until(T, || names(&b) == vec![("Photography".to_string(), 2)]).is_some());
    assert_eq!(
        b.default_album(a.feed_id()).unwrap(),
        None,
        "a deleted default falls back to all"
    );
    // The photos themselves are still on the profile.
    assert_eq!(
        b.posts_by(a.feed_id(), 50, None)
            .unwrap()
            .iter()
            .filter(|p| p.is_photo)
            .count(),
        3
    );
    assert_eq!(
        a.album_photos(a.feed_id(), "Photography".into(), 10, None)
            .unwrap()[0]
            .album
            .as_deref(),
        Some("Photography")
    );
}

#[test]
fn a_person_can_have_at_most_twelve_albums() {
    use hop_core::ImageInput;
    let mut net = Net::new();
    let a = net.node();
    let mk = |n: u8| {
        let mut v = b"RIFF".to_vec();
        v.extend_from_slice(&[0x1a, 0, 0, 0]);
        v.extend_from_slice(b"WEBPVP8 ");
        v.extend_from_slice(&[0; 16]);
        v.push(n);
        a.post_photo(
            "p".into(),
            vec![ImageInput {
                data: v,
                preview: vec![1],
                width: 4,
                height: 4,
                mime: "image/webp".into(),
            }],
            false,
        )
        .unwrap()
    };
    for i in 0..12u8 {
        let p = mk(i);
        a.set_photo_album(p.id, Some(format!("album {i}"))).unwrap();
    }
    let extra = mk(99);
    assert!(
        a.set_photo_album(extra.id.clone(), Some("one too many".into()))
            .is_err()
    );
    // An existing album still takes more photos.
    a.set_photo_album(extra.id, Some("album 3".into())).unwrap();
}
