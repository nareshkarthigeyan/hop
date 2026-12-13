//! account: "Delete account" withdraws what I published, reaches my
//! friends' phones, and leaves nothing of the identity on mine.

mod common;

use std::path::Path;

use common::*;

#[test]
fn delete_account_withdraws_everything_and_wipes_the_phone() {
    let mut net = Net::new();
    let dir_a = net.dir();
    let a = net.node_at(&dir_a, hop_core::NodeConfig::default());
    let b = net.node();
    a.set_profile(Some("Ada".into()), Some("hello there".into()))
        .unwrap();
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    a.post("first".into(), None, None).unwrap();
    a.post("second".into(), None, None).unwrap();
    let theirs = b.post("from b".into(), None, None).unwrap();
    assert!(wait_until(T, || has_post(&b, &a.feed_id(), "second")).is_some());
    assert!(wait_until(T, || has_post(&a, &b.feed_id(), "from b")).is_some());
    a.like(theirs.id.clone()).unwrap();
    a.post("a reply".into(), Some(theirs.id.clone()), None)
        .unwrap();
    let reply_held = |n: &hop_core::HopNode, feed: &str| {
        n.replies_by(feed.to_string(), 100, None)
            .is_ok_and(|v| v.iter().any(|p| p.text.as_deref() == Some("a reply")))
    };
    assert!(wait_until(T, || reply_held(&b, &a.feed_id())).is_some());

    // The words are checked first: nothing happens with the wrong ones.
    let words = a.export_mnemonic().unwrap();
    assert!(a.check_mnemonic(words.to_uppercase().replace(' ', "  ")));
    let other = b.export_mnemonic().unwrap();
    assert!(!a.check_mnemonic(other.clone()));
    assert!(!a.check_mnemonic("not words".into()));
    assert!(a.delete_account(other, 1).is_err());
    assert!(has_post(&b, &a.feed_id(), "first"));
    assert!(Path::new(&dir_a).join("identity.key").exists());

    let done = a.delete_account(words, 10).unwrap();
    assert_eq!(done.posts_deleted, 3);
    assert_eq!(done.likes_removed, 1);
    assert_eq!(done.unfollowed, 1);
    assert!(done.wiped);
    assert!(done.peers_reached >= 1, "{done:?}");

    // B's phone drops the posts, the like, the profile and the follow. A
    // peer counts as reached only once it has stored everything, so the
    // deletions are already on B when delete_account returns.
    let a_id = a.feed_id();
    assert!(!has_post(&b, &a_id, "first"));
    assert!(!has_post(&b, &a_id, "second"));
    assert!(!reply_held(&b, &a_id));
    assert!(
        wait_until(T, || {
            b.profile(a_id.clone())
                .is_ok_and(|p| p.display_name.is_none() && p.bio.is_none() && !p.follows_me)
        })
        .is_some(),
        "{:?}",
        b.profile(a_id.clone())
    );
    assert!(
        wait_until(T, || b
            .thread(theirs.id.clone())
            .is_ok_and(|t| t.post.like_count == 0))
        .is_some()
    );

    // Nothing of the identity is left on A's phone.
    let d = Path::new(&dir_a);
    assert!(!d.join("identity.key").exists());
    assert!(!d.join("hop.db").exists());
    assert!(!d.join("blobs").exists());
    assert!(!hop_core::has_identity(dir_a.clone()));
}
