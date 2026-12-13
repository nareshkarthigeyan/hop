use super::*;
use hop_proto::{Content, Identity, Message, dm};
use proptest::prelude::*;

fn post(text: &str) -> Content {
    Content::post(text, None, None, None)
}

fn store() -> (Identity, Store) {
    let id = Identity::generate();
    let s = Store::open_in_memory(id.clone()).unwrap();
    (id, s)
}

/// A detached author that builds a valid chain outside any store.
struct Author {
    id: Identity,
    seq: u64,
    prev: Option<Hash>,
}

impl Author {
    fn new() -> Self {
        Author {
            id: Identity::generate(),
            seq: 0,
            prev: None,
        }
    }
    fn pk(&self) -> PublicKey {
        self.id.public()
    }
    fn next(&mut self, c: Content) -> Message {
        self.seq += 1;
        let m = Message::create(&self.id, self.seq, self.prev, 1_000 + self.seq as i64, c).unwrap();
        self.prev = Some(m.id);
        m
    }

    /// The same, at a timestamp the test chooses (for anything time weighs).
    fn next_at(&mut self, c: Content, ts: i64) -> Message {
        self.seq += 1;
        let m = Message::create(&self.id, self.seq, self.prev, ts, c).unwrap();
        self.prev = Some(m.id);
        m
    }
}

/// Migration numbers are not contiguous on every branch; the newest wins.
fn last_migration() -> i64 {
    schema::MIGRATIONS.iter().map(|m| m.0).max().unwrap()
}

#[test]
fn migrations_idempotent_and_persistent() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let id = Identity::generate();
    {
        let mut s = Store::open(&path, id.clone()).unwrap();
        assert_eq!(s.schema_version().unwrap(), last_migration());
        s.publish(post("persist me")).unwrap();
    }
    let s = Store::open(&path, id.clone()).unwrap();
    assert_eq!(s.schema_version().unwrap(), last_migration());
    assert_eq!(s.head(&id.public()).unwrap().unwrap().0, 1);
    assert_eq!(s.posts_by(&id.public(), false, 10, None).unwrap().len(), 1);
}

#[test]
fn ingest_chain_and_duplicates() {
    let (_, mut s) = store();
    let mut b = Author::new();
    let m1 = b.next(post("one"));
    let m2 = b.next(post("two"));
    assert!(s.ingest(&m1.raw).unwrap().new);
    assert!(!s.ingest(&m1.raw).unwrap().new);
    assert!(s.ingest(&m2.raw).unwrap().new);
    assert_eq!(s.head(&b.pk()).unwrap().unwrap().0, 2);
    assert_eq!(s.messages_from(&b.pk(), 1, 10, 1 << 20).unwrap().len(), 2);
    assert_eq!(
        s.messages_from(&b.pk(), 2, 10, 1 << 20).unwrap(),
        vec![m2.raw]
    );
}

#[test]
fn gap_rejected() {
    let (_, mut s) = store();
    let mut b = Author::new();
    let _m1 = b.next(post("one"));
    let m2 = b.next(post("two"));
    assert!(matches!(
        s.ingest(&m2.raw),
        Err(StoreError::Rejected(Reject::Gap { have: 0, got: 2 }))
    ));
}

#[test]
fn prev_mismatch_rejected() {
    let (_, mut s) = store();
    let b = Identity::generate();
    let m1 = Message::create(&b, 1, None, 1, post("one")).unwrap();
    let bogus = Message::create(&b, 2, Some(Hash::of(b"nope")), 2, post("two")).unwrap();
    s.ingest(&m1.raw).unwrap();
    assert!(matches!(
        s.ingest(&bogus.raw),
        Err(StoreError::Rejected(Reject::PrevMismatch))
    ));
    assert_eq!(s.head(&b.public()).unwrap().unwrap().0, 1);
}

#[test]
fn tampered_rejected_store_unchanged() {
    let (_, mut s) = store();
    let mut b = Author::new();
    let m1 = b.next(post("hello"));
    let mut raw = m1.raw.clone();
    let n = raw.len();
    raw[n - 70] ^= 1;
    assert!(matches!(s.ingest(&raw), Err(StoreError::Invalid(_))));
    assert_eq!(s.message_count().unwrap(), 0);
}

#[test]
fn fork_detected_and_feed_frozen() {
    let (_, mut s) = store();
    let b = Identity::generate();
    let m1 = Message::create(&b, 1, None, 1, post("one")).unwrap();
    let m2 = Message::create(&b, 2, Some(m1.id), 2, post("two")).unwrap();
    let m2b = Message::create(&b, 2, Some(m1.id), 2, post("other two")).unwrap();
    let m3 = Message::create(&b, 3, Some(m1.id), 3, post("three")).unwrap();
    s.ingest(&m1.raw).unwrap();
    s.ingest(&m2.raw).unwrap();
    assert!(matches!(
        s.ingest(&m2b.raw),
        Err(StoreError::Rejected(Reject::ForkDetected(2)))
    ));
    assert_eq!(s.fork_count().unwrap(), 1);
    assert_eq!(s.head(&b.public()).unwrap().unwrap().2, Some(2));
    // Replication past the fork point stops unless it goes on from one of the two versions.
    assert!(matches!(
        s.ingest(&m3.raw),
        Err(StoreError::Rejected(Reject::Forked(2)))
    ));
    // Known messages are still recognised as duplicates.
    assert!(!s.ingest(&m1.raw).unwrap().new);
}

#[test]
fn own_feed_fork_stops_publishing() {
    // The same identity running on two machines: each publishes its own seq 1.
    let (me, mut here) = store();
    let mut there = Store::open_in_memory(me.clone()).unwrap();
    here.publish(post("here")).unwrap();
    let other = there.publish(post("there")).unwrap();
    assert_eq!(here.my_fork().unwrap(), None);
    assert!(matches!(
        here.ingest_batch(std::slice::from_ref(&other.raw))
            .remove(0),
        Err(StoreError::Rejected(Reject::ForkDetected(1)))
    ));
    assert_eq!(here.my_fork().unwrap(), Some(1));
    assert!(
        here.publish(post("more")).is_err(),
        "publishing refused once forked"
    );
}

#[test]
fn pub_directory_lists_followed_pubs_only() {
    let (_, mut s) = store();
    let p = Identity::generate();
    let (a, b) = (Identity::generate(), Identity::generate());
    let f1 = Message::create(&p, 1, None, 1, Content::Follow { feed: a.public() }).unwrap();
    let d = Message::create(
        &p,
        2,
        Some(f1.id),
        2,
        Content::PubDirectory {
            pubs: vec![a.public(), b.public()],
        },
    )
    .unwrap();
    s.ingest(&f1.raw).unwrap();
    s.ingest(&d.raw).unwrap();
    assert_eq!(s.pub_directory(&p.public()).unwrap(), vec![a.public()]);
    assert!(
        s.has_kind(&p.public(), hop_proto::ContentKind::PubDirectory)
            .unwrap()
    );
    // My own view: follows marked as pubs.
    let prof = Message::create(
        &a,
        1,
        None,
        1,
        Content::Profile {
            display_name: Some("pub a".into()),
            bio: None,
            is_pub: true,
            avatar: None,
        },
    )
    .unwrap();
    s.ingest(&prof.raw).unwrap();
    s.publish(Content::Follow { feed: a.public() }).unwrap();
    s.publish(Content::Follow { feed: b.public() }).unwrap();
    assert_eq!(s.my_member_pubs().unwrap(), vec![a.public()]);
}

#[test]
fn fork_detected_in_batch() {
    let (_, mut s) = store();
    let b = Identity::generate();
    let m1 = Message::create(&b, 1, None, 1, post("one")).unwrap();
    let m1b = Message::create(&b, 1, None, 1, post("uno")).unwrap();
    let res = s.ingest_batch(&[m1.raw.clone(), m1b.raw.clone(), vec![1, 2, 3]]);
    assert!(res[0].is_ok());
    assert!(matches!(
        res[1],
        Err(StoreError::Rejected(Reject::ForkDetected(1)))
    ));
    assert!(matches!(res[2], Err(StoreError::Invalid(_))));
    assert_eq!(s.fork_count().unwrap(), 1);
}

#[test]
fn hops_follow_unfollow_block() {
    let (_me, mut s) = store();
    let mut b = Author::new();
    let mut c = Author::new();
    let d = Author::new();
    s.publish(Content::Follow { feed: b.pk() }).unwrap();
    s.ingest(&b.next(Content::Follow { feed: c.pk() }).raw)
        .unwrap();
    s.ingest(&c.next(Content::Follow { feed: d.pk() }).raw)
        .unwrap();
    let h = s.hops().unwrap();
    assert_eq!(h.get(&s.me()), Some(0));
    assert_eq!(h.get(&b.pk()), Some(1));
    assert_eq!(h.get(&c.pk()), Some(2));
    assert_eq!(h.get(&d.pk()), None, "hop 3 must not be replicated");
    let set = s.replication_set(100).unwrap();
    assert!(set.contains(&c.pk()) && !set.contains(&d.pk()));

    // B unfollows C: C drops out.
    s.ingest(&b.next(Content::Unfollow { feed: c.pk() }).raw)
        .unwrap();
    assert_eq!(s.hops().unwrap().get(&c.pk()), None);
    s.ingest(&b.next(Content::Follow { feed: c.pk() }).raw)
        .unwrap();
    assert_eq!(s.hops().unwrap().get(&c.pk()), Some(2));

    // I block C: gone from hops and replication even though B follows C.
    s.publish(Content::Block { feed: c.pk() }).unwrap();
    assert!(s.is_blocked(&c.pk()).unwrap());
    assert_eq!(s.hops().unwrap().get(&c.pk()), None);
    assert!(!s.replication_set(100).unwrap().contains(&c.pk()));
    s.publish(Content::Unblock { feed: c.pk() }).unwrap();
    assert_eq!(s.hops().unwrap().get(&c.pk()), Some(2));

    // I unfollow B: B and C gone.
    s.publish(Content::Unfollow { feed: b.pk() }).unwrap();
    let h = s.hops().unwrap();
    assert_eq!(h.map.len(), 1);
}

#[test]
fn pub_follow_edges_ignored() {
    let (_, mut s) = store();
    let mut pubf = Author::new();
    let x = Author::new();
    s.publish(Content::Follow { feed: pubf.pk() }).unwrap();
    s.ingest(&pubf.next(Content::Follow { feed: x.pk() }).raw)
        .unwrap();
    assert_eq!(s.hops().unwrap().get(&x.pk()), Some(2));
    let r = s
        .ingest(
            &pubf
                .next(Content::Profile {
                    display_name: Some("pub".into()),
                    bio: None,
                    is_pub: true,
                    avatar: None,
                })
                .raw,
        )
        .unwrap();
    assert!(r.graph_changed);
    assert_eq!(s.hops().unwrap().get(&x.pk()), None);
    assert_eq!(s.hops().unwrap().get(&pubf.pk()), Some(1));
}

#[test]
fn replication_set_includes_pubs_and_correspondents() {
    let (_, mut s) = store();
    let p = Identity::generate().public();
    let c = Identity::generate().public();
    s.add_pub(&p, Some(b"addr")).unwrap();
    s.add_correspondent(&c).unwrap();
    let set = s.replication_set(100).unwrap();
    assert_eq!(set[0], s.me());
    assert!(set.contains(&p) && set.contains(&c));
    assert_eq!(s.replication_set(1).unwrap(), vec![s.me()]);
}

#[test]
fn likes_replies_reposts_notifications_and_thread() {
    let (_me, mut s) = store();
    let mut b = Author::new();
    let mine = s.publish(post("my post")).unwrap();
    s.ingest(&b.next(Content::Like { target: mine.id }).raw)
        .unwrap();
    let reply = b.next(Content::post("nice", Some(mine.id), Some(mine.id), None));
    s.ingest(&reply.raw).unwrap();
    s.ingest(&b.next(Content::Repost { target: mine.id }).raw)
        .unwrap();
    s.ingest(&b.next(Content::Follow { feed: s.me() }).raw)
        .unwrap();
    let mention = format!("hi @{}", names::handle(&s.me()));
    s.ingest(&b.next(post(&mention)).raw).unwrap();
    // Not a mention: handle followed by more handle characters.
    s.ingest(&b.next(post(&format!("{mention}x"))).raw).unwrap();

    let st = s.post_stats(&mine.id).unwrap();
    assert_eq!((st.like_count, st.reply_count, st.repost_count), (1, 1, 1));
    assert!(!st.liked_by_me);
    let replies = s.replies_to(&mine.id, 10).unwrap();
    assert_eq!(replies.len(), 1);
    assert_eq!(replies[0].id, reply.id);

    let n = s.notifications(50).unwrap();
    let kinds: Vec<_> = n.iter().map(|n| n.kind).collect();
    for k in [
        NotifKind::Like,
        NotifKind::Reply,
        NotifKind::Repost,
        NotifKind::Follow,
        NotifKind::Mention,
    ] {
        assert!(kinds.contains(&k), "{k:?} missing in {kinds:?}");
    }
    assert_eq!(n.len(), 5);
    assert_eq!(s.unread_notifications().unwrap(), 5);
    s.mark_notifications_read().unwrap();
    assert_eq!(s.unread_notifications().unwrap(), 0);

    // Unlike.
    s.ingest(&b.next(Content::Unlike { target: mine.id }).raw)
        .unwrap();
    assert_eq!(s.post_stats(&mine.id).unwrap().like_count, 0);
    // My like.
    s.publish(Content::Like { target: reply.id }).unwrap();
    assert!(s.post_stats(&reply.id).unwrap().liked_by_me);
    assert_eq!(s.likes_by(&s.me(), 10, None).unwrap().len(), 1);
}

#[test]
fn delete_only_by_author() {
    let (_, mut s) = store();
    let mut b = Author::new();
    let mut c = Author::new();
    let p = b.next(post("deletable"));
    s.ingest(&p.raw).unwrap();
    s.ingest(&c.next(Content::Delete { target: p.id }).raw)
        .unwrap();
    assert!(!s.post(&p.id).unwrap().unwrap().deleted);
    s.ingest(&b.next(Content::Delete { target: p.id }).raw)
        .unwrap();
    let row = s.post(&p.id).unwrap().unwrap();
    assert!(row.deleted && row.text.is_none());
}

#[test]
fn timeline_with_reposts_and_paging() {
    let (_, mut s) = store();
    let mut b = Author::new();
    let mut c = Author::new();
    let cp = c.next(post("c post"));
    s.ingest(&cp.raw).unwrap();
    for i in 0..5 {
        s.ingest(&b.next(post(&format!("b{i}"))).raw).unwrap();
    }
    s.ingest(&b.next(Content::Repost { target: cp.id }).raw)
        .unwrap();
    let tl = s.timeline(&[b.pk()], true, 3, None).unwrap();
    assert_eq!(tl.len(), 3);
    assert_eq!(tl[0].post, cp.id);
    assert_eq!(tl[0].reposted_by, Some(b.pk()));
    let rest = s
        .timeline(&[b.pk()], true, 10, Some(tl[2].sort_ts))
        .unwrap();
    assert_eq!(rest.len(), 3);
    let no_reposts = s.timeline(&[b.pk()], false, 10, None).unwrap();
    assert_eq!(no_reposts.len(), 5);
}

#[test]
fn dms_trial_decrypt() {
    let (me, mut s) = store();
    let a = Identity::generate();
    let eve = Identity::generate();
    let env = dm::seal(&a, &me.public(), "hello me").unwrap();
    let m = Message::create(&a, 1, None, 5, Content::Dm { envelope: env }).unwrap();
    let r = s.ingest(&m.raw).unwrap();
    assert_eq!(r.dm_with, Some(a.public()));
    assert!(s.correspondents().unwrap().contains(&a.public()));
    // A DM between others is stored as a message but not readable.
    let env2 = dm::seal(&a, &eve.public(), "not for you").unwrap();
    let m2 = Message::create(&a, 2, Some(m.id), 6, Content::Dm { envelope: env2 }).unwrap();
    assert_eq!(s.ingest(&m2.raw).unwrap().dm_with, None);

    let sent = dm::seal(&me, &a.public(), "hi back").unwrap();
    s.publish(Content::Dm { envelope: sent }).unwrap();
    let conv = s.conversations().unwrap();
    assert_eq!(conv.len(), 1);
    assert_eq!(conv[0].peer, a.public());
    assert_eq!(conv[0].last_text, "hi back");
    assert_eq!(conv[0].unread, 1);
    let msgs = s.dm_messages(&a.public(), 10).unwrap();
    assert_eq!(msgs.len(), 2);
    assert!(!msgs[0].from_me && msgs[1].from_me);
    s.mark_dms_read(&a.public()).unwrap();
    assert_eq!(s.conversations().unwrap()[0].unread, 0);
    assert_eq!(s.dm_recipients().unwrap(), vec![a.public()]);
    assert_eq!(s.my_dms_to(&a.public(), 5).unwrap().len(), 1);
}

#[test]
fn profiles_search_and_invites() {
    let (_, mut s) = store();
    let mut b = Author::new();
    s.ingest(
        &b.next(Content::Profile {
            display_name: Some("Ada 100%".into()),
            bio: Some("math".into()),
            is_pub: false,
            avatar: None,
        })
        .raw,
    )
    .unwrap();
    s.ingest(&b.next(post("analytical engine")).raw).unwrap();
    assert_eq!(s.search_people("ada", 10).unwrap(), vec![b.pk()]);
    assert_eq!(s.search_people("100%", 10).unwrap(), vec![b.pk()]);
    assert!(s.search_people("zzz%_", 10).unwrap().is_empty());
    let handle = names::handle(&b.pk());
    assert_eq!(
        s.search_people(&format!("@{handle}"), 10).unwrap(),
        vec![b.pk()]
    );
    assert_eq!(s.search_posts("ENGINE", 10).unwrap().len(), 1);
    let p = s.profile(&b.pk()).unwrap();
    assert_eq!(p.display_name.as_deref(), Some("Ada 100%"));
    assert_eq!(p.posts_count, 1);

    s.publish(Content::Invite { nonce: [9; 16] }).unwrap();
    assert!(s.has_invite(&[9; 16]).unwrap());
    assert!(!s.has_invite(&[8; 16]).unwrap());
    // Invites recorded in someone else's feed are not mine.
    s.ingest(&b.next(Content::Invite { nonce: [7; 16] }).raw)
        .unwrap();
    assert!(!s.has_invite(&[7; 16]).unwrap());
}

#[test]
fn prune_removes_feed_but_keeps_my_dms() {
    let (me, mut s) = store();
    let a = Identity::generate();
    let env = dm::seal(&a, &me.public(), "keep").unwrap();
    let m = Message::create(&a, 1, None, 5, Content::Dm { envelope: env }).unwrap();
    s.ingest(&m.raw).unwrap();
    let m2 = Message::create(&a, 2, Some(m.id), 6, post("x")).unwrap();
    s.ingest(&m2.raw).unwrap();
    s.prune_feed(&a.public()).unwrap();
    assert!(s.head(&a.public()).unwrap().is_none());
    assert!(s.posts_by(&a.public(), false, 10, None).unwrap().is_empty());
    assert_eq!(s.dm_messages(&a.public(), 10).unwrap().len(), 1);
    // Re-ingest works from scratch.
    s.ingest(&m.raw).unwrap();
    s.prune_feed(&s.me()).unwrap(); // no-op on my own feed
}

#[test]
fn local_tables() {
    let (_, mut s) = store();
    let p = Identity::generate().public();
    s.add_pub(&p, None).unwrap();
    s.add_pub(&p, Some(b"x")).unwrap();
    s.add_pub(&p, None).unwrap();
    assert_eq!(s.pubs().unwrap(), vec![(p, Some(b"x".to_vec()))]);
    assert!(s.is_pub(&p).unwrap());
    s.remove_pub(&p).unwrap();
    assert!(s.pubs().unwrap().is_empty());
    s.add_pending_accept(&p, &[1; 16]).unwrap();
    assert_eq!(s.pending_accepts().unwrap(), vec![(p, [1; 16])]);
    assert!(s.remove_pending_accept(&p, &[1; 16]).unwrap());
    s.meta_set("k", b"v").unwrap();
    assert_eq!(s.meta_get("k").unwrap(), Some(b"v".to_vec()));
    s.meta_delete("k").unwrap();
    assert_eq!(s.meta_get("k").unwrap(), None);
    s.set_addr(&p, b"a").unwrap();
    assert_eq!(s.addrs().unwrap().len(), 1);
}

#[test]
fn future_timestamps_clamped() {
    let (_, mut s) = store();
    let b = Identity::generate();
    let m = Message::create(&b, 1, None, i64::MAX, post("from the future")).unwrap();
    s.ingest(&m.raw).unwrap();
    let row = s.post(&m.id).unwrap().unwrap();
    assert!(row.sort_ts <= hop_proto::now_ms());
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(300))]

    /// Arbitrary bytes, truncations and bit flips of valid messages never
    /// panic and never corrupt the store.
    #[test]
    fn ingest_garbage_never_panics(
        garbage in proptest::collection::vec(proptest::collection::vec(any::<u8>(), 0..300), 0..10),
        flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 0..5),
    ) {
        let (_, mut s) = store();
        let b = Identity::generate();
        let m1 = Message::create(&b, 1, None, 1, post("seed")).unwrap();
        let m2 = Message::create(&b, 2, Some(m1.id), 2, post("next")).unwrap();
        s.ingest(&m1.raw).unwrap();
        let mut bad = m2.raw.clone();
        for (p, v) in &flips {
            let i = p % bad.len();
            bad[i] = *v;
        }
        let mut batch = garbage.clone();
        batch.push(bad.clone());
        batch.push(m2.raw[..m2.raw.len() / 2].to_vec());
        let _ = s.ingest_batch(&batch);
        for g in &garbage {
            let _ = s.ingest(g);
        }
        let head = s.head(&b.public()).unwrap().unwrap();
        // Head is either still 1, or 2 with the genuine message (flips may be no-ops).
        prop_assert!(head.0 == 1 || head.1 == m2.id);
        prop_assert!(s.fork_count().unwrap() == 0);
    }

    /// Random interleavings of a valid chain converge to the full chain.
    #[test]
    fn out_of_order_delivery_converges(order in Just((0..12usize).collect::<Vec<_>>()).prop_shuffle()) {
        let (_, mut s) = store();
        let mut b = Author::new();
        let msgs: Vec<Message> = (0..12).map(|i| b.next(post(&format!("m{i}")))).collect();
        // Deliver in random order, retrying the rejected ones (as sync would).
        let mut pending: Vec<usize> = order;
        for _ in 0..12 {
            pending.retain(|i| s.ingest(&msgs[*i].raw).is_err());
        }
        prop_assert!(pending.is_empty());
        prop_assert_eq!(s.head(&b.pk()).unwrap().unwrap().0, 12);
    }
}

// ---------------------------------------------------------------- 0.2

fn webp(tag: u8) -> Vec<u8> {
    let mut v = b"RIFF\0\0\0\0WEBPVP8 ".to_vec();
    v.extend([tag; 64]);
    v
}

fn profile(name: &str, avatar: Option<hop_proto::AvatarField>) -> Content {
    Content::Profile {
        display_name: Some(name.into()),
        bio: None,
        is_pub: false,
        avatar,
    }
}

#[test]
fn avatar_set_kept_and_cleared() {
    use hop_proto::AvatarField;
    let (_, mut s) = store();
    let mut b = Author::new();
    let r = s
        .ingest(&b.next(profile("B", Some(AvatarField::Set(webp(1))))).raw)
        .unwrap();
    assert!(r.profile_changed);
    assert_eq!(s.profile(&b.pk()).unwrap().avatar, Some(webp(1)));
    // A name-only update (0.1-style, avatar absent) keeps the photo.
    s.ingest(&b.next(profile("B2", None)).raw).unwrap();
    let p = s.profile(&b.pk()).unwrap();
    assert_eq!(p.display_name.as_deref(), Some("B2"));
    assert_eq!(p.avatar, Some(webp(1)));
    s.ingest(&b.next(profile("B2", Some(AvatarField::Set(webp(2))))).raw)
        .unwrap();
    assert_eq!(s.profile(&b.pk()).unwrap().avatar, Some(webp(2)));
    s.ingest(&b.next(profile("B3", Some(AvatarField::Clear))).raw)
        .unwrap();
    assert_eq!(s.profile(&b.pk()).unwrap().avatar, None);
}

fn image_meta(tag: u8) -> hop_proto::ImageMeta {
    hop_proto::ImageMeta {
        hash: [tag; 32],
        size: 1000 + tag as u32,
        width: 640,
        height: 480,
        mime: 0,
        preview: vec![tag; 10],
    }
}

#[test]
fn images_indexed_and_pruned() {
    let (_, mut s) = store();
    let mut b = Author::new();
    let m = b.next(Content::Post {
        text: "two pics".into(),
        reply_to: None,
        root: None,
        quote: None,
        images: vec![image_meta(1), image_meta(2)],
    });
    let r = s.ingest(&m.raw).unwrap();
    assert_eq!(r.images, vec![([1; 32], 1001), ([2; 32], 1002)]);
    assert_eq!(
        s.post_images(&m.id).unwrap(),
        vec![image_meta(1), image_meta(2)]
    );
    assert_eq!(s.image_size(&[2; 32]).unwrap(), Some(1002));
    assert_eq!(s.image_authors(&[1; 32]).unwrap(), vec![b.pk()]);
    assert_eq!(s.recent_images_by(&[b.pk()], 10).unwrap().len(), 2);
    assert!(s.recent_images_by(&[], 10).unwrap().is_empty());
    s.prune_feed(&b.pk()).unwrap();
    assert!(s.post_images(&m.id).unwrap().is_empty());
}

#[test]
fn reply_authors_newest_first() {
    let (_, mut s) = store();
    let mine = s.publish(post("root")).unwrap();
    let mut authors = Vec::new();
    for i in 0..4 {
        let mut a = Author::new();
        let r = a.next(Content::post(
            format!("reply {i}"),
            Some(mine.id),
            Some(mine.id),
            None,
        ));
        s.ingest(&r.raw).unwrap();
        authors.push(a.pk());
    }
    let got = s.reply_authors(&mine.id, 10).unwrap();
    assert_eq!(got.len(), 4);
    assert!(got.windows(2).all(|w| w[0].1 >= w[1].1));
}

/// Ingests the same group messages into each member's store and checks
/// membership, visibility and that removed members and outsiders read
/// nothing after their removal.
#[test]
fn group_lifecycle_through_ingest() {
    use hop_proto::group::{self, GroupBody, GroupPlain};
    let mut admin = Author::new();
    let mut b = Author::new();
    let c = Author::new();
    let outsider = Identity::generate();
    let mut sa = Store::open_in_memory(admin.id.clone()).unwrap();
    let mut sb = Store::open_in_memory(b.id.clone()).unwrap();
    let mut sc = Store::open_in_memory(c.id.clone()).unwrap();
    let mut so = Store::open_in_memory(outsider.clone()).unwrap();
    let salt = [9u8; 16];
    let gid = group::group_id(&admin.pk(), &salt);
    let plain = |from: &Author, body: GroupBody| GroupPlain {
        from: from.pk(),
        group_id: gid,
        epoch: 0,
        body,
    };
    let send = |from: &mut Author, to: &[PublicKey], body: GroupBody| {
        let p = plain(from, body);
        let env = group::seal(&from.id, to, &p).unwrap();
        from.next(Content::GroupMsg { envelope: env })
    };
    let everyone = [admin.pk(), b.pk(), c.pk()];
    let m1 = send(
        &mut admin,
        &everyone,
        GroupBody::Create {
            name: "Hikers".into(),
            salt,
            members: vec![b.pk(), c.pk()],
        },
    );
    let m2 = send(&mut admin, &everyone, GroupBody::Text("hello all".into()));
    let m3 = send(&mut b, &everyone, GroupBody::Text("hi from b".into()));
    let m4 = send(
        &mut admin,
        &everyone,
        GroupBody::RemoveMembers(vec![c.pk()]),
    );
    let after = [admin.pk(), b.pk()];
    let m5 = send(&mut admin, &after, GroupBody::Text("c is gone".into()));
    let m6 = send(&mut admin, &after, GroupBody::Rename("Hikers 2".into()));

    let feed_admin = [&m1, &m2, &m4, &m5, &m6];
    for st in [&mut sa, &mut sb, &mut sc, &mut so] {
        for m in feed_admin {
            st.ingest(&m.raw).unwrap();
        }
        st.ingest(&m3.raw).unwrap();
    }
    // B: member, sees everything, joined via the admin's Create.
    let s = sb.group_state(&gid).unwrap().unwrap();
    assert_eq!(s.name, "Hikers 2");
    assert_eq!(s.members, vec![admin.pk(), b.pk()]);
    let texts = |st: &Store| -> Vec<String> {
        st.group_timeline(&gid, 100)
            .unwrap()
            .into_iter()
            .filter_map(|e| match e.body {
                GroupBody::Text(t) => Some(t),
                _ => None,
            })
            .collect()
    };
    // Ordered by (ts, author, seq): B's message carries an earlier ts.
    assert_eq!(texts(&sb), vec!["hi from b", "hello all", "c is gone"]);
    assert_eq!(sb.group_unread(&gid).unwrap(), 2);
    sb.mark_group_read(&gid).unwrap();
    assert_eq!(sb.group_unread(&gid).unwrap(), 0);
    assert_eq!(sb.group_member_feeds().unwrap(), vec![admin.pk()]);
    assert!(
        sb.notifications(10)
            .unwrap()
            .iter()
            .any(|n| n.kind == NotifKind::GroupMessage && n.actor == admin.pk())
    );
    // C: removed; cannot read anything after the removal.
    assert_eq!(texts(&sc), vec!["hi from b", "hello all"]);
    let sc_state = sc.group_state(&gid).unwrap().unwrap();
    assert!(!sc_state.members.contains(&c.pk()));
    assert_eq!(sc_state.name, "Hikers", "rename after removal unreadable");
    assert!(sc.group_member_feeds().unwrap().is_empty());
    // Outsider: nothing at all.
    assert!(so.group_ids().unwrap().is_empty());
    // Admin's own view and the direct-delivery hint for B.
    assert_eq!(texts(&sa).len(), 3);
    let hint = sa.my_group_msg_for(&b.pk()).unwrap().unwrap();
    assert_eq!(hint, m6.raw);
    // Replication set includes group members.
    assert!(sb.replication_set(100).unwrap().contains(&admin.pk()));
}

#[test]
fn reindexes_extension_content_stored_by_01() {
    use hop_proto::AvatarField;
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let me = Identity::generate();
    let mut b = Author::new();
    let m1 = b.next(Content::Post {
        text: "pic".into(),
        reply_to: None,
        root: None,
        quote: None,
        images: vec![image_meta(3)],
    });
    let m2 = b.next(profile("B", Some(AvatarField::Set(webp(5)))));
    {
        let mut s = Store::open(&path, me.clone()).unwrap();
        s.ingest(&m1.raw).unwrap();
        s.ingest(&m2.raw).unwrap();
        // Make it look like a 0.1 store: opaque Dm rows, no 0.2 indexes.
        s.conn
            .execute_batch(
                "UPDATE messages SET kind = 10; DELETE FROM posts; DELETE FROM post_images;
                 DELETE FROM profiles; DELETE FROM meta WHERE key LIKE 'reindexed_ext_%';",
            )
            .unwrap();
    }
    let s = Store::open(&path, me).unwrap();
    assert_eq!(s.post_images(&m1.id).unwrap(), vec![image_meta(3)]);
    assert_eq!(
        s.post(&m1.id).unwrap().unwrap().text.as_deref(),
        Some("pic")
    );
    assert_eq!(s.profile(&b.pk()).unwrap().avatar, Some(webp(5)));
}

// feed: 0.4 polls.

fn poll_of(anchor: Hash, closes_at: i64) -> Content {
    Content::Poll {
        post: anchor,
        question: "Lunch?".into(),
        options: vec!["Ramen".into(), "Tacos".into()],
        closes_at,
    }
}

#[test]
fn polls_and_votes_are_indexed_and_tallied() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let mut v = Author::new();
    let anchor = a.next(post("Lunch?\n\n1. Ramen\n2. Tacos"));
    let poll = a.next(poll_of(anchor.id, 10_000));
    let v1 = v.next(Content::PollVote {
        poll: anchor.id,
        choice: 0,
    });
    let v2 = v.next(Content::PollVote {
        poll: anchor.id,
        choice: 1,
    });
    // A vote can arrive before the poll itself.
    for m in [&v1, &v2, &anchor, &poll] {
        s.ingest(&m.raw).unwrap();
    }
    let row = s.poll(&anchor.id).unwrap().unwrap();
    assert_eq!(row.options, vec!["Ramen", "Tacos"]);
    assert_eq!(row.author, a.pk());
    let votes = s.poll_votes(&anchor.id).unwrap();
    assert_eq!(polls::tally(2, row.closes_at, &votes), vec![0, 1]);
    // Pruning the voter drops their votes.
    s.prune_feed(&v.pk()).unwrap();
    assert!(s.poll_votes(&anchor.id).unwrap().is_empty());
}

#[test]
fn only_the_anchor_author_can_make_a_post_a_poll() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let mut mallory = Author::new();
    let anchor = a.next(post("just a post"));
    s.ingest(&anchor.raw).unwrap();
    let fake = mallory.next(poll_of(anchor.id, 10_000));
    // Accepted into Mallory's chain, but it makes nothing a poll.
    s.ingest(&fake.raw).unwrap();
    assert_eq!(s.poll(&anchor.id).unwrap(), None);
    assert_eq!(s.head(&mallory.pk()).unwrap().unwrap().0, 1);
}

/// What an older node or pub does with a poll: the extension variant is
/// unknown to it, so the message is an opaque `Dm` it cannot open. It is
/// stored and relayed, and the author's chain continues past it.
#[test]
fn unknown_extension_content_keeps_the_chain_going() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let m1 = a.next(post("before"));
    // A variant from a version after this one (0x7f), as 0.3 sees a poll.
    let m2 = a.next(Content::Dm {
        envelope: vec![hop_proto::message::EXT_TAG, 0x7f, 1, 2, 3],
    });
    let m3 = a.next(post("after"));
    for m in [&m1, &m2, &m3] {
        s.ingest(&m.raw).unwrap();
    }
    assert_eq!(s.head(&a.pk()).unwrap().unwrap().0, 3);
    assert_eq!(
        s.messages_from(&a.pk(), 1, 10, 1 << 20).unwrap(),
        vec![m1.raw.clone(), m2.raw.clone(), m3.raw.clone()],
        "relayed in full"
    );
    assert!(s.post(&m3.id).unwrap().is_some());
}

#[test]
fn reindexes_polls_stored_by_an_older_version() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let me = Identity::generate();
    let mut a = Author::new();
    let anchor = a.next(post("Lunch?"));
    let poll = a.next(poll_of(anchor.id, 10_000));
    let vote = a.next(Content::PollVote {
        poll: anchor.id,
        choice: 1,
    });
    {
        let mut s = Store::open(&path, me.clone()).unwrap();
        for m in [&anchor, &poll, &vote] {
            s.ingest(&m.raw).unwrap();
        }
        // Make it look like a 0.3 store: opaque Dm rows, no poll indexes.
        s.conn
            .execute_batch(
                "UPDATE messages SET kind = 10 WHERE seq > 1; DELETE FROM polls;
                 DELETE FROM poll_votes; DELETE FROM meta WHERE key = 'reindexed_ext_v4';",
            )
            .unwrap();
        assert_eq!(s.poll(&anchor.id).unwrap(), None);
    }
    let s = Store::open(&path, me).unwrap();
    assert!(s.poll(&anchor.id).unwrap().is_some());
    assert_eq!(s.poll_votes(&anchor.id).unwrap().len(), 1);
}

// ---- chat (0.4) ---------------------------------------------------------------

fn chat_msg(text: &str, reply_to: Option<MsgId>) -> hop_proto::chat::ChatBody {
    hop_proto::chat::ChatBody::Message(hop_proto::chat::ChatMessage {
        text: text.into(),
        reply_to,
        media: vec![],
        shared_post: None,
    })
}

#[test]
fn chat_bodies_resolve_in_private_chats() {
    use hop_proto::chat::{ChatBody, ChatMedia, ChatMessage, MEDIA_IMAGE};
    let (me, mut s) = store();
    let mut a = Author::new();
    // 0.3 plain text from A, then a 0.4 reply, reaction, edit and unsend.
    let m1 = a.next(Content::Dm {
        envelope: dm::seal(&a.id, &me.public(), "plain").unwrap(),
    });
    let reply = a.next(Content::Dm {
        envelope: dm::seal_chat(&a.id, &me.public(), &chat_msg("a reply", Some(m1.id))).unwrap(),
    });
    let media = ChatMedia {
        kind: MEDIA_IMAGE,
        hash: [7; 32],
        size: 900,
        key: [8; 32],
        mime: 0,
        width: 10,
        height: 10,
        duration_ms: 0,
        preview: vec![],
    };
    let pic = a.next(Content::Dm {
        envelope: dm::seal_chat(
            &a.id,
            &me.public(),
            &ChatBody::Message(ChatMessage {
                text: String::new(),
                reply_to: None,
                media: vec![media.clone()],
                shared_post: None,
            }),
        )
        .unwrap(),
    });
    let edit = a.next(Content::Dm {
        envelope: dm::seal_chat(
            &a.id,
            &me.public(),
            &ChatBody::Edit {
                target: reply.id,
                text: "an edited reply".into(),
            },
        )
        .unwrap(),
    });
    for m in [&m1, &reply, &pic, &edit] {
        let r = s.ingest(&m.raw).unwrap();
        assert_eq!(r.dm_with, Some(a.pk()));
    }
    assert!(s.correspondents().unwrap().contains(&a.pk()));
    assert_eq!(
        s.chat_media(&[7; 32]).unwrap(),
        Some(([8; 32], 900, a.pk()))
    );
    // I react to the plain text and unsend nothing of theirs (not allowed).
    let react = s
        .publish(Content::Dm {
            envelope: dm::seal_chat(
                &me,
                &a.pk(),
                &ChatBody::Reaction {
                    target: m1.id,
                    emoji: "\u{1F525}".into(),
                },
            )
            .unwrap(),
        })
        .unwrap();
    let key = ChatKey::Direct(a.pk());
    let tl = s.chat_timeline(&key).unwrap();
    assert_eq!(tl.len(), 3);
    assert_eq!(tl[0].text.as_deref(), Some("plain"));
    assert_eq!(
        tl[0].reactions,
        vec![(me.public(), "\u{1F525}".to_string())]
    );
    assert_eq!(tl[1].text.as_deref(), Some("an edited reply"));
    assert!(tl[1].edited);
    assert_eq!(tl[1].reply_to, Some(m1.id));
    assert_eq!(tl[2].media, vec![media]);
    // Three unread messages from A (annotations never count).
    let unread = s
        .chat_entries(&key)
        .unwrap()
        .iter()
        .filter(|e| !e.read)
        .count();
    assert_eq!(unread, 3);
    s.mark_dms_read(&a.pk()).unwrap();
    s.mark_chat_read(&key).unwrap();
    assert!(s.chat_entries(&key).unwrap().iter().all(|e| e.read));
    // A unsends the picture.
    let unsend = a.next(Content::Dm {
        envelope: dm::seal_chat(&a.id, &me.public(), &ChatBody::Unsend { target: pic.id }).unwrap(),
    });
    s.ingest(&unsend.raw).unwrap();
    let tl = s.chat_timeline(&key).unwrap();
    assert!(tl[2].removed && tl[2].media.is_empty() && tl[2].text.is_none());
    // Delivery hints and recipients include 0.4 messages.
    assert_eq!(s.dm_recipients().unwrap(), vec![a.pk()]);
    assert_eq!(s.my_dms_to(&a.pk(), 1).unwrap(), vec![react.raw]);
    assert_eq!(s.direct_chat_peers().unwrap(), vec![a.pk()]);
    assert_eq!(s.latest_seq_from(&a.pk()).unwrap(), unsend.seq);
}

/// What a 0.3 node does with a body it cannot read, mirrored with an
/// envelope version that even 0.4 does not know: the message is stored as
/// an opaque DM, nothing is indexed, and the author's chain continues.
#[test]
fn unreadable_envelopes_are_skipped_and_the_chain_continues() {
    let (me, mut s) = store();
    let mut a = Author::new();
    let mut future = dm::seal(&a.id, &me.public(), "x").unwrap();
    future[0] = 0x09;
    let m1 = a.next(Content::Dm { envelope: future });
    let m2 = a.next(post("after"));
    let r = s.ingest(&m1.raw).unwrap();
    assert!(r.new);
    assert_eq!(r.dm_with, None);
    assert!(s.ingest(&m2.raw).unwrap().new);
    assert_eq!(s.head(&a.pk()).unwrap().unwrap().0, 2);
    assert!(s.direct_chat_peers().unwrap().is_empty());
}

#[test]
fn reindexes_chat_stored_by_03() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let me = Identity::generate();
    let mut a = Author::new();
    let m = a.next(Content::Dm {
        envelope: dm::seal_chat(&a.id, &me.public(), &chat_msg("from 0.4", None)).unwrap(),
    });
    {
        let mut s = Store::open(&path, me.clone()).unwrap();
        s.ingest(&m.raw).unwrap();
        // Make it look like 0.3 stored it: an opaque DM, nothing indexed.
        s.conn
            .execute_batch(
                "DELETE FROM chat_items; DELETE FROM meta WHERE key = 'reindexed_chat_v4';",
            )
            .unwrap();
    }
    let s = Store::open(&path, me).unwrap();
    let tl = s.chat_timeline(&ChatKey::Direct(a.pk())).unwrap();
    assert_eq!(tl.len(), 1);
    assert_eq!(tl[0].text.as_deref(), Some("from 0.4"));
}

#[test]
fn group_chat_items_follow_membership() {
    use hop_proto::chat::ChatBody;
    use hop_proto::group::{self, GroupBody, GroupChatPlain, GroupPlain};
    let mut admin = Author::new();
    let mut b = Author::new();
    let mut c = Author::new();
    let mut sb = Store::open_in_memory(b.id.clone()).unwrap();
    let salt = [3u8; 16];
    let gid = group::group_id(&admin.pk(), &salt);
    let all = [admin.pk(), b.pk(), c.pk()];
    let create = admin.next(Content::GroupMsg {
        envelope: group::seal(
            &admin.id,
            &all,
            &GroupPlain {
                from: admin.pk(),
                group_id: gid,
                epoch: 0,
                body: GroupBody::Create {
                    name: "G".into(),
                    salt,
                    members: vec![b.pk()],
                },
            },
        )
        .unwrap(),
    });
    let chat = |from: &mut Author, body: ChatBody| {
        let p = GroupChatPlain {
            from: from.pk(),
            group_id: gid,
            epoch: 0,
            body,
        };
        let env = group::seal_chat(&from.id, &all, &p).unwrap();
        from.next(Content::GroupMsg { envelope: env })
    };
    let hello = chat(&mut admin, chat_msg("hello", None));
    let react = chat(
        &mut b,
        ChatBody::Reaction {
            target: hello.id,
            emoji: "x".into(),
        },
    );
    // C is not a member: their message and reaction are ignored.
    let intruder = chat(&mut c, chat_msg("let me in", None));
    let intruder_react = chat(
        &mut c,
        ChatBody::Reaction {
            target: hello.id,
            emoji: "y".into(),
        },
    );
    for m in [&create, &hello, &react, &intruder, &intruder_react] {
        let r = sb.ingest(&m.raw).unwrap();
        if m.id != create.id {
            assert_eq!(r.group, Some(gid));
        }
    }
    let tl = sb.chat_timeline(&ChatKey::Group(gid)).unwrap();
    let texts: Vec<_> = tl.iter().filter_map(|i| i.text.clone()).collect();
    assert_eq!(texts, vec!["hello"]);
    let hello_item = tl.iter().find(|i| i.id == hello.id).unwrap();
    assert_eq!(hello_item.reactions, vec![(b.pk(), "x".to_string())]);
    assert!(tl[0].event.is_some(), "the Create shows as an event");
    // 0.3 views are unchanged by 0.4 items.
    assert_eq!(sb.group_timeline(&gid, 10).unwrap().len(), 1);
}

#[test]
fn acks_and_receipts() {
    let (me, mut s) = store();
    let bob = Identity::generate().public();
    let pub_ = Identity::generate().public();
    let sent = s
        .publish(Content::Dm {
            envelope: dm::seal(&me, &bob, "one").unwrap(),
        })
        .unwrap();
    let sent2 = s
        .publish(Content::Dm {
            envelope: dm::seal_chat(&me, &bob, &chat_msg("two", None)).unwrap(),
        })
        .unwrap();
    assert_eq!((sent.seq, sent2.seq), (1, 2));
    // Claims past my head are capped; only increases are reported.
    let ch = s.record_acks(&[(pub_, 9), (bob, 1)]).unwrap();
    assert_eq!(ch, vec![(pub_, 0, 2), (bob, 0, 1)]);
    assert!(s.record_acks(&[(pub_, 1)]).unwrap().is_empty());
    let acks = s.acks().unwrap();
    assert_eq!(tick(2, &[bob], &acks, None), Tick::Sent);
    assert_eq!(tick(1, &[bob], &acks, None), Tick::Delivered);
    assert_eq!(s.record_seen(&bob, 2).unwrap(), Some(0));
    assert_eq!(s.record_seen(&bob, 1).unwrap(), None);
    assert_eq!(tick(2, &[bob], &s.acks().unwrap(), None), Tick::Seen);
    // Bob is a correspondent: the times are kept.
    let key = ChatKey::Direct(bob);
    let r = s.receipt(&key, &bob, 1).unwrap();
    assert!(r.delivered && r.seen && r.delivered_at.is_some() && r.seen_at.is_some());
    assert!(r.delivered_at <= r.seen_at);
    assert_eq!(
        s.my_chats_between(0, 2).unwrap(),
        vec![ChatKey::Direct(bob)]
    );
    assert!(s.my_chats_between(2, 5).unwrap().is_empty());
}

#[test]
fn group_read_receipts() {
    use hop_proto::group::{self, GroupBody, GroupChatPlain, GroupPlain};
    let (me, mut s) = store();
    let bob = Identity::generate().public();
    let carol = Identity::generate().public();
    let dave = Identity::generate().public();
    let salt = [5u8; 16];
    let gid = group::group_id(&me.public(), &salt);
    let all = [me.public(), bob, carol];
    s.publish(Content::GroupMsg {
        envelope: group::seal(
            &me,
            &all,
            &GroupPlain {
                from: me.public(),
                group_id: gid,
                epoch: 0,
                body: GroupBody::Create {
                    name: "G".into(),
                    salt,
                    members: vec![bob, carol],
                },
            },
        )
        .unwrap(),
    })
    .unwrap();
    let hi = s
        .publish(Content::GroupMsg {
            envelope: group::seal_chat(
                &me,
                &all,
                &GroupChatPlain {
                    from: me.public(),
                    group_id: gid,
                    epoch: 0,
                    body: chat_msg("hi all", None),
                },
            )
            .unwrap(),
        })
        .unwrap();
    assert_eq!(hi.seq, 2);
    let key = ChatKey::Group(gid);
    let members = [bob, carol];
    s.record_acks(&[(bob, 2), (carol, 2)]).unwrap();
    let seen = s.group_seen(&gid).unwrap();
    assert_eq!(
        tick(2, &members, &s.acks().unwrap(), Some(&seen)),
        Tick::Delivered
    );
    // A private receipt from Bob says nothing about the group.
    s.record_seen(&bob, 2).unwrap();
    let seen = s.group_seen(&gid).unwrap();
    assert!(seen.is_empty());
    assert_eq!(
        tick(2, &members, &s.acks().unwrap(), Some(&seen)),
        Tick::Delivered
    );
    // Group receipts: only from members, only increases, capped at my head.
    assert!(!s.record_group_seen(&dave, &gid, 2).unwrap());
    assert!(s.record_group_seen(&bob, &gid, 9).unwrap());
    assert!(!s.record_group_seen(&bob, &gid, 1).unwrap());
    let seen = s.group_seen(&gid).unwrap();
    assert_eq!(seen.get(&bob), Some(&2));
    assert_eq!(
        tick(2, &members, &s.acks().unwrap(), Some(&seen)),
        Tick::Delivered
    );
    let rb = s.receipt(&key, &bob, 2).unwrap();
    assert!(rb.seen && rb.seen_at.is_some() && rb.delivered_at.is_some());
    let rc = s.receipt(&key, &carol, 2).unwrap();
    assert!(rc.delivered && !rc.seen && rc.delivered_at.is_some());
    assert!(!s.receipt(&key, &dave, 2).unwrap().delivered);
    assert!(s.record_group_seen(&carol, &gid, 2).unwrap());
    let seen = s.group_seen(&gid).unwrap();
    assert_eq!(
        tick(2, &members, &s.acks().unwrap(), Some(&seen)),
        Tick::Seen
    );
}

#[test]
fn chats_with_unread_lists_only_unread() {
    let (me, mut s) = store();
    let mut a = Author::new();
    assert!(s.chats_with_unread().unwrap().is_empty());
    let m = a.next(Content::Dm {
        envelope: dm::seal(&a.id, &me.public(), "hey").unwrap(),
    });
    s.ingest(&m.raw).unwrap();
    assert_eq!(
        s.chats_with_unread().unwrap(),
        vec![ChatKey::Direct(a.pk())]
    );
    s.mark_dms_read(&a.pk()).unwrap();
    assert!(s.chats_with_unread().unwrap().is_empty());
}

// feed: photo archive.
fn archive(post: Hash, archived: bool) -> Content {
    Content::Archive { post, archived }
}

#[test]
fn archived_posts_leave_every_view_and_come_back() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let keep = a.next(post("keep marker"));
    let hide = a.next(post("hide marker"));
    s.ingest(&keep.raw).unwrap();
    s.ingest(&hide.raw).unwrap();
    let pk = a.pk();
    let ids = |s: &mut Store| -> Vec<Hash> {
        s.timeline(&[pk], true, 50, None)
            .unwrap()
            .iter()
            .map(|i| i.post)
            .collect()
    };
    assert_eq!(ids(&mut s).len(), 2);

    let arch = a.next(archive(hide.id, true));
    s.ingest(&arch.raw).unwrap();
    assert_eq!(ids(&mut s), vec![keep.id]);
    let by: Vec<_> = s.posts_by(&a.pk(), false, 50, None).unwrap();
    assert_eq!(by.iter().map(|p| p.id).collect::<Vec<_>>(), vec![keep.id]);
    assert!(s.search_posts("hide marker", 10).unwrap().is_empty());
    assert_eq!(s.profile(&a.pk()).unwrap().posts_count, 1);
    // Still reachable by id, and listed in the author's archive.
    assert!(s.post(&hide.id).unwrap().is_some());
    let listed = s.archived_posts(&a.pk(), 10, None).unwrap();
    assert_eq!(
        listed.iter().map(|p| p.id).collect::<Vec<_>>(),
        vec![hide.id]
    );

    // Restoring brings it back everywhere.
    let back = a.next(archive(hide.id, false));
    s.ingest(&back.raw).unwrap();
    assert_eq!(ids(&mut s).len(), 2);
    assert!(s.archived_posts(&a.pk(), 10, None).unwrap().is_empty());
}

#[test]
fn only_the_author_can_archive_their_post() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let mut mallory = Author::new();
    let p = a.next(post("mine"));
    s.ingest(&p.raw).unwrap();
    let attack = mallory.next(archive(p.id, true));
    s.ingest(&attack.raw).unwrap();
    assert_eq!(s.posts_by(&a.pk(), false, 10, None).unwrap().len(), 1);
    assert!(s.archived_posts(&a.pk(), 10, None).unwrap().is_empty());
}

#[test]
fn the_latest_archive_message_wins_whatever_order_it_arrives_in() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let p = a.next(post("flip"));
    let on = a.next(archive(p.id, true));
    let off = a.next(archive(p.id, false));
    let on_again = a.next(archive(p.id, true));
    s.ingest(&p.raw).unwrap();
    // A feed is ingested in order, but the guard must hold regardless of how
    // the rows are replayed: an older message never overrides a newer one.
    for m in [&on, &off, &on_again] {
        s.ingest(&m.raw).unwrap();
    }
    assert!(s.posts_by(&a.pk(), false, 10, None).unwrap().is_empty());
    assert_eq!(s.archived_posts(&a.pk(), 10, None).unwrap().len(), 1);
}

#[test]
fn archive_messages_stored_by_an_older_version_are_indexed_on_upgrade() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let me = Identity::generate();
    let mut a = Author::new();
    let p = a.next(post("hide me"));
    let arch = a.next(archive(p.id, true));
    {
        let mut s = Store::open(&path, me.clone()).unwrap();
        s.ingest(&p.raw).unwrap();
        s.ingest(&arch.raw).unwrap();
        assert!(s.posts_by(&a.pk(), false, 10, None).unwrap().is_empty());
        // Back to what a version without archiving left behind: the message
        // stored as opaque `Dm`, the post not hidden, the pass not yet run.
        s.conn
            .execute_batch(
                "UPDATE messages SET kind = 10 WHERE seq > 1;
                 UPDATE posts SET archived = 0, archive_seq = 0;
                 DELETE FROM meta WHERE key = 'reindexed_ext_v5';",
            )
            .unwrap();
        assert_eq!(s.posts_by(&a.pk(), false, 10, None).unwrap().len(), 1);
    }
    let s = Store::open(&path, me).unwrap();
    assert!(s.posts_by(&a.pk(), false, 10, None).unwrap().is_empty());
    assert_eq!(s.archived_posts(&a.pk(), 10, None).unwrap().len(), 1);
}

#[test]
fn only_the_author_can_mark_their_post_as_a_photo() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let mut mallory = Author::new();
    let p = a.next(post("a picture"));
    let plain = a.next(post("just text"));
    s.ingest(&p.raw).unwrap();
    s.ingest(&plain.raw).unwrap();
    assert!(!s.post_is_photo(&p.id).unwrap());
    s.ingest(
        &mallory
            .next(Content::Photo {
                post: p.id,
                quiet: false,
            })
            .raw,
    )
    .unwrap();
    assert!(!s.post_is_photo(&p.id).unwrap(), "not Mallory's post");
    s.ingest(
        &a.next(Content::Photo {
            post: p.id,
            quiet: false,
        })
        .raw,
    )
    .unwrap();
    assert!(s.post_is_photo(&p.id).unwrap());
    assert!(!s.post_is_photo(&plain.id).unwrap());
}

// feed: photo albums.
fn album_of(post: Hash, album: &str) -> Content {
    Content::PhotoAlbum {
        post,
        album: album.into(),
    }
}

/// An author who posted `n` photos (marked), ingested into `s`.
fn photos(s: &mut Store, a: &mut Author, n: usize) -> Vec<Hash> {
    (0..n)
        .map(|i| {
            let p = a.next(post(&format!("photo {i}")));
            s.ingest(&p.raw).unwrap();
            s.ingest(
                &a.next(Content::Photo {
                    post: p.id,
                    quiet: false,
                })
                .raw,
            )
            .unwrap();
            p.id
        })
        .collect()
}

// feed: the media grid layout others see.
#[test]
fn the_profile_grid_is_the_authors_latest_choice() {
    let (_, mut s) = store();
    let mut a = Author::new();
    assert_eq!(s.profile_grid(&a.pk()).unwrap(), None);
    let early = a.next(Content::ProfileGrid { style: 1 });
    let late = a.next(Content::ProfileGrid { style: 3 });
    // The later choice wins, and replaying the earlier one changes nothing.
    s.ingest(&early.raw).unwrap();
    s.ingest(&late.raw).unwrap();
    s.ingest(&early.raw).unwrap();
    assert_eq!(s.profile_grid(&a.pk()).unwrap(), Some(3));
    // Someone else can't set it for them.
    let mut mallory = Author::new();
    s.ingest(&mallory.next(Content::ProfileGrid { style: 2 }).raw)
        .unwrap();
    assert_eq!(s.profile_grid(&a.pk()).unwrap(), Some(3));
    assert_eq!(s.profile_grid(&mallory.pk()).unwrap(), Some(2));
    // A newer one replaces it; unknown codes are kept for newer apps.
    s.ingest(&a.next(Content::ProfileGrid { style: 200 }).raw)
        .unwrap();
    assert_eq!(s.profile_grid(&a.pk()).unwrap(), Some(200));
}

#[test]
fn a_grid_layout_stored_by_an_older_version_is_indexed_after_an_upgrade() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let me = Identity::generate();
    let mut a = Author::new();
    {
        let mut s = Store::open(&path, me.clone()).unwrap();
        s.ingest(&a.next(Content::ProfileGrid { style: 2 }).raw)
            .unwrap();
        assert_eq!(s.profile_grid(&a.pk()).unwrap(), Some(2));
        // Back to what a version without grid layouts left behind.
        s.conn
            .execute_batch(
                "UPDATE messages SET kind = 10 WHERE seq = 1;
                 DELETE FROM profile_grids;
                 DELETE FROM meta WHERE key = 'reindexed_ext_v9';",
            )
            .unwrap();
        assert_eq!(s.profile_grid(&a.pk()).unwrap(), None);
    }
    let s = Store::open(&path, me).unwrap();
    assert_eq!(s.profile_grid(&a.pk()).unwrap(), Some(2));
}

#[test]
fn the_default_album_is_the_authors_latest_choice_and_must_exist() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let ids = photos(&mut s, &mut a, 2);
    s.ingest(&a.next(album_of(ids[0], "Art")).raw).unwrap();
    assert_eq!(s.default_album(&a.pk()).unwrap(), None);
    let early = a.next(Content::ProfileAlbum {
        album: "Gone".into(),
    });
    let late = a.next(Content::ProfileAlbum {
        album: "Art".into(),
    });
    // The later choice wins.
    s.ingest(&early.raw).unwrap();
    assert_eq!(
        s.default_album(&a.pk()).unwrap(),
        None,
        "no album called Gone"
    );
    s.ingest(&late.raw).unwrap();
    assert_eq!(s.default_album(&a.pk()).unwrap().as_deref(), Some("Art"));
    // Someone else can't set it for them.
    let mut mallory = Author::new();
    s.ingest(
        &mallory
            .next(Content::ProfileAlbum { album: "x".into() })
            .raw,
    )
    .unwrap();
    assert_eq!(s.default_album(&a.pk()).unwrap().as_deref(), Some("Art"));
    // Emptying the album falls back to all photos.
    s.ingest(&a.next(album_of(ids[0], "")).raw).unwrap();
    assert_eq!(s.default_album(&a.pk()).unwrap(), None);
}

#[test]
fn albums_group_an_authors_photos_and_the_newest_wins() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let ids = photos(&mut s, &mut a, 4);
    for (i, album) in ["Art", "Art", "Photography", ""].iter().enumerate() {
        if !album.is_empty() {
            s.ingest(&a.next(album_of(ids[i], album)).raw).unwrap();
        }
    }
    let albums = s.photo_albums(&a.pk(), 20).unwrap();
    assert_eq!(
        albums
            .iter()
            .map(|(n, c)| (n.as_str(), *c))
            .collect::<Vec<_>>(),
        vec![("Photography", 1), ("Art", 2)],
        "newest photo's album first"
    );
    assert_eq!(s.album_posts(&a.pk(), "Art", 10, None).unwrap().len(), 2);

    // Moving a photo: the later label replaces the earlier.
    s.ingest(&a.next(album_of(ids[0], "Photography")).raw)
        .unwrap();
    assert_eq!(s.post_album(&ids[0]).unwrap(), "Photography");
    assert_eq!(s.album_posts(&a.pk(), "Art", 10, None).unwrap().len(), 1);
    // Clearing takes it out of every album.
    s.ingest(&a.next(album_of(ids[0], "")).raw).unwrap();
    assert_eq!(s.post_album(&ids[0]).unwrap(), "");
    assert_eq!(s.album_post_ids(&a.pk(), "Photography").unwrap().len(), 1);
}

#[test]
fn only_the_author_can_label_their_photo_and_archived_ones_leave_the_count() {
    let (_, mut s) = store();
    let mut a = Author::new();
    let mut mallory = Author::new();
    let ids = photos(&mut s, &mut a, 2);
    s.ingest(&mallory.next(album_of(ids[0], "Hijacked")).raw)
        .unwrap();
    assert_eq!(s.post_album(&ids[0]).unwrap(), "");

    s.ingest(&a.next(album_of(ids[0], "Art")).raw).unwrap();
    s.ingest(&a.next(album_of(ids[1], "Art")).raw).unwrap();
    assert_eq!(
        s.photo_albums(&a.pk(), 20).unwrap(),
        vec![("Art".to_string(), 2)]
    );
    s.ingest(
        &a.next(Content::Archive {
            post: ids[1],
            archived: true,
        })
        .raw,
    )
    .unwrap();
    assert_eq!(
        s.photo_albums(&a.pk(), 20).unwrap(),
        vec![("Art".to_string(), 1)]
    );
    s.ingest(&a.next(Content::Delete { target: ids[0] }).raw)
        .unwrap();
    assert!(
        s.photo_albums(&a.pk(), 20).unwrap().is_empty(),
        "no live photo, no album"
    );
}

#[test]
fn album_labels_stored_by_an_older_version_are_indexed_on_upgrade() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let me = Identity::generate();
    let mut a = Author::new();
    let (post_id, label);
    {
        let mut s = Store::open(&path, me.clone()).unwrap();
        post_id = photos(&mut s, &mut a, 1)[0];
        label = a.next(album_of(post_id, "Art"));
        s.ingest(&label.raw).unwrap();
        assert_eq!(s.post_album(&post_id).unwrap(), "Art");
        // Back to what a version without albums left behind.
        s.conn
            .execute_batch(
                "UPDATE messages SET kind = 10 WHERE seq = 3;
                 UPDATE posts SET album = '', album_seq = 0;
                 DELETE FROM meta WHERE key = 'reindexed_ext_v7';",
            )
            .unwrap();
        assert_eq!(s.post_album(&post_id).unwrap(), "");
    }
    let s = Store::open(&path, me).unwrap();
    assert_eq!(s.post_album(&post_id).unwrap(), "Art");
}

#[test]
fn a_profile_counts_photos_apart_from_all_posts() {
    let (_, mut s) = store();
    let mut a = Author::new();
    s.ingest(&a.next(post("words")).raw).unwrap();
    let ids = photos(&mut s, &mut a, 3);
    let p = s.profile(&a.pk()).unwrap();
    assert_eq!((p.posts_count, p.photos_count), (4, 3));
    s.ingest(
        &a.next(Content::Archive {
            post: ids[0],
            archived: true,
        })
        .raw,
    )
    .unwrap();
    s.ingest(&a.next(Content::Delete { target: ids[1] }).raw)
        .unwrap();
    let p = s.profile(&a.pk()).unwrap();
    assert_eq!(
        (p.posts_count, p.photos_count),
        (2, 1),
        "archived and deleted photos leave both counts"
    );
}

/// The hot reads use an index, not a scan of the whole table (migration 10).
#[test]
fn hot_reads_use_indexes() {
    let (_, s) = store();
    let plan = |sql: &str| -> String {
        let mut st = s
            .conn
            .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
            .unwrap();
        let rows = st.query_map([], |r| r.get::<_, String>(3)).unwrap();
        rows.map(|r| r.unwrap()).collect::<Vec<_>>().join(" | ")
    };
    let cases = [
        (
            "SELECT r.target FROM reposts r JOIN temp.scope s ON s.feed = r.author
             JOIN posts p ON p.id = r.target WHERE r.active = 1 AND p.archived = 0
             AND r.sort_ts < 5 ORDER BY r.sort_ts DESC LIMIT 50",
            "reposts_live_ts",
        ),
        (
            "SELECT COUNT(*) FROM notifications WHERE read = 0",
            "notifications_unread",
        ),
        (
            "SELECT COUNT(*) FROM posts WHERE author = x'00' AND deleted = 0 AND archived = 0 AND photo = 1",
            "COVERING INDEX posts_author_live",
        ),
        (
            "SELECT COUNT(*) FROM likes WHERE target = x'00' AND active = 1",
            "COVERING INDEX likes_target_active",
        ),
        ("DELETE FROM polls WHERE author = x'00'", "polls_author"),
        (
            "DELETE FROM poll_votes WHERE voter = x'00'",
            "poll_votes_voter",
        ),
    ];
    for (sql, index) in cases {
        let p = plan(sql);
        assert!(p.contains(index), "{sql}\n  plan: {p}\n  expected {index}");
        assert!(!p.contains("TEMP B-TREE"), "{sql}\n  plan: {p}");
    }
}

// ---- friends and nudges (0.6) ---------------------------------------------------

#[test]
fn friends_are_mutual_follows() {
    let (me, mut s) = store();
    let mut a = Author::new();
    let mut b = Author::new();
    let mut c = Author::new();
    // I follow A and B; A follows me back; C follows me (a request to me).
    s.publish(Content::Follow { feed: a.pk() }).unwrap();
    s.publish(Content::Follow { feed: b.pk() }).unwrap();
    s.ingest(&a.next(Content::Follow { feed: me.public() }).raw)
        .unwrap();
    s.ingest(&c.next(Content::Follow { feed: me.public() }).raw)
        .unwrap();
    // A and B are friends with each other too.
    s.ingest(&a.next(Content::Follow { feed: b.pk() }).raw)
        .unwrap();
    s.ingest(&b.next(Content::Follow { feed: a.pk() }).raw)
        .unwrap();
    assert_eq!(s.friends_of(&me.public()).unwrap(), vec![a.pk()]);
    let mut of_a = s.friends_of(&a.pk()).unwrap();
    of_a.sort();
    let mut want = vec![me.public(), b.pk()];
    want.sort();
    assert_eq!(of_a, want);
    // Follow times: mine of A (ts of my Follow), A's of me (1000 + seq).
    assert!(s.follow_ts(&me.public(), &a.pk()).unwrap().is_some());
    assert_eq!(s.follow_ts(&a.pk(), &me.public()).unwrap(), Some(1_001));
    assert_eq!(s.follow_ts(&me.public(), &c.pk()).unwrap(), None);
    // A unfollows me: no longer a friend, and its follow time is gone.
    s.ingest(&a.next(Content::Unfollow { feed: me.public() }).raw)
        .unwrap();
    assert!(s.friends_of(&me.public()).unwrap().is_empty());
    assert_eq!(s.follow_ts(&a.pk(), &me.public()).unwrap(), None);
}

#[test]
fn nudges_are_rows_not_unread_and_found_by_last_nudge() {
    use hop_proto::chat::ChatBody;
    let (me, mut s) = store();
    let mut a = Author::new();
    let hi = a.next(Content::Dm {
        envelope: dm::seal_chat(&a.id, &me.public(), &chat_msg("hi", None)).unwrap(),
    });
    let n1 = a.next(Content::Dm {
        envelope: dm::seal_chat(&a.id, &me.public(), &ChatBody::Nudge).unwrap(),
    });
    let n2 = a.next(Content::Dm {
        envelope: dm::seal_chat(&a.id, &me.public(), &ChatBody::Nudge).unwrap(),
    });
    assert_eq!(s.ingest(&hi.raw).unwrap().nudged, None);
    assert_eq!(s.ingest(&n1.raw).unwrap().nudged, Some(n1.ts));
    // A duplicate is not news.
    assert_eq!(s.ingest(&n1.raw).unwrap().nudged, None);
    assert_eq!(s.ingest(&n2.raw).unwrap().nudged, Some(n2.ts));
    assert_eq!(s.last_nudge(&a.pk(), &a.pk()).unwrap(), Some(n2.ts));
    assert_eq!(s.last_nudge(&a.pk(), &me.public()).unwrap(), None);
    // Mine: not news for me, found as my last nudge.
    let mine = s
        .publish(Content::Dm {
            envelope: dm::seal_chat(&me, &a.pk(), &ChatBody::Nudge).unwrap(),
        })
        .unwrap();
    assert_eq!(s.last_nudge(&a.pk(), &me.public()).unwrap(), Some(mine.ts));
    let key = ChatKey::Direct(a.pk());
    let tl = s.chat_timeline(&key).unwrap();
    assert_eq!(tl.len(), 4);
    assert!(!tl[0].nudge && tl[0].text.as_deref() == Some("hi"));
    assert!(tl[1..].iter().all(|i| i.nudge && i.text.is_none()));
    // Only "hi" is unread.
    let unread = s
        .chat_entries(&key)
        .unwrap()
        .iter()
        .filter(|e| !e.read)
        .count();
    assert_eq!(unread, 1);
    // An edit cannot give a nudge text.
    let edit = a.next(Content::Dm {
        envelope: dm::seal_chat(
            &a.id,
            &me.public(),
            &ChatBody::Edit {
                target: n1.id,
                text: "sneaky".into(),
            },
        )
        .unwrap(),
    });
    s.ingest(&edit.raw).unwrap();
    let tl = s.chat_timeline(&key).unwrap();
    assert!(tl.iter().filter(|i| i.nudge).all(|i| i.text.is_none()));
}

#[test]
fn reindexes_nudges_stored_by_05() {
    use hop_proto::chat::ChatBody;
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let me = Identity::generate();
    let mut a = Author::new();
    let m = a.next(Content::Dm {
        envelope: dm::seal_chat(&a.id, &me.public(), &ChatBody::Nudge).unwrap(),
    });
    {
        let mut s = Store::open(&path, me.clone()).unwrap();
        s.ingest(&m.raw).unwrap();
        // 0.5 could not decode it: an opaque DM, nothing indexed.
        s.conn
            .execute_batch(
                "DELETE FROM chat_items; DELETE FROM meta WHERE key = 'reindexed_chat_nudge';",
            )
            .unwrap();
    }
    let s = Store::open(&path, me).unwrap();
    let tl = s.chat_timeline(&ChatKey::Direct(a.pk())).unwrap();
    assert_eq!(tl.len(), 1);
    assert!(tl[0].nudge);
}

/// chat: leaving (or being removed) keeps a group's history; "Delete chat"
/// removes it, and a late copy of something from before the deletion does
/// not bring it back. Being added back later does.
#[test]
fn leaving_keeps_the_chat_and_deleting_it_sticks() {
    use hop_proto::group::{self, GroupBody, GroupPlain};
    let mut admin = Author::new();
    let mut b = Author::new();
    let c = Author::new();
    let mut d = Author::new();
    let mut sa = Store::open_in_memory(admin.id.clone()).unwrap();
    let mut sb = Store::open_in_memory(b.id.clone()).unwrap();
    let mut sc = Store::open_in_memory(c.id.clone()).unwrap();
    let salt = [5u8; 16];
    let gid = group::group_id(&admin.pk(), &salt);
    let send = |from: &mut Author, to: &[PublicKey], body: GroupBody| {
        let p = GroupPlain {
            from: from.pk(),
            group_id: gid,
            epoch: 0,
            body,
        };
        from.next(Content::GroupMsg {
            envelope: group::seal(&from.id, to, &p).unwrap(),
        })
    };
    let (pa, pb, pc, pd) = (admin.pk(), b.pk(), c.pk(), d.pk());
    let everyone = [pa, pb, pc, pd];
    let create = send(
        &mut admin,
        &everyone,
        GroupBody::Create {
            name: "Walks".into(),
            salt,
            members: vec![b.pk(), c.pk(), d.pk()],
        },
    );
    let hello = send(&mut admin, &everyone, GroupBody::Text("hello".into()));
    let leave = send(&mut b, &everyone, GroupBody::Leave);
    let remove = send(
        &mut admin,
        &[pa, pc, pd],
        GroupBody::RemoveMembers(vec![pc]),
    );
    // Sent before B left, but B's phone only gets it after deleting the chat.
    let late = send(&mut d, &everyone, GroupBody::Text("late copy".into()));
    for st in [&mut sa, &mut sb, &mut sc] {
        for m in [&create, &hello, &leave, &remove] {
            st.ingest(&m.raw).unwrap();
        }
    }
    sa.ingest(&late.raw).unwrap();

    // Out of the group, with the history kept and the reason known.
    assert_eq!(sb.group_exit(&gid).unwrap(), Some(GroupExit::Left));
    assert_eq!(
        sc.group_exit(&gid).unwrap(),
        Some(GroupExit::Removed { by: admin.pk() })
    );
    assert_eq!(sa.group_exit(&gid).unwrap(), None);
    let key = ChatKey::Group(gid);
    assert!(
        sb.chat_timeline(&key)
            .unwrap()
            .iter()
            .any(|i| i.text.as_deref() == Some("hello"))
    );
    assert!(sc.group_ids().unwrap().contains(&gid));

    // A member cannot delete; someone out of it can.
    assert!(sa.delete_group_chat(&gid).is_err());
    assert!(sb.delete_group_chat(&gid).unwrap());
    assert!(sb.group_ids().unwrap().is_empty());
    assert!(sb.chat_timeline(&key).unwrap().is_empty());
    assert!(sb.group_state(&gid).unwrap().is_none());
    // A late copy from before the deletion is not stored again.
    let r = sb.ingest(&late.raw).unwrap();
    assert_eq!(r.group, None);
    assert!(sb.group_ids().unwrap().is_empty());

    // Added back later: the group (from the welcome on) returns.
    std::thread::sleep(std::time::Duration::from_millis(5));
    let snapshot = sa.group_state(&gid).unwrap().unwrap().snapshot();
    let future = hop_proto::now_ms() + 60_000;
    let at = |from: &mut Author, to: &[PublicKey], body: GroupBody, ts: i64| {
        let p = GroupPlain {
            from: from.pk(),
            group_id: gid,
            epoch: 0,
            body,
        };
        from.seq += 1;
        let m = Message::create(
            &from.id,
            from.seq,
            from.prev,
            ts,
            Content::GroupMsg {
                envelope: group::seal(&from.id, to, &p).unwrap(),
            },
        )
        .unwrap();
        from.prev = Some(m.id);
        m
    };
    let welcome = at(
        &mut admin,
        &[pa, pb, pd],
        GroupBody::Welcome(Box::new(snapshot)),
        future,
    );
    let add = at(
        &mut admin,
        &[pa, pb, pd],
        GroupBody::AddMembers(vec![pb]),
        future + 1,
    );
    sb.ingest(&welcome.raw).unwrap();
    sb.ingest(&add.raw).unwrap();
    let s = sb.group_state(&gid).unwrap().unwrap();
    assert!(s.is_member(&b.pk()));
    assert_eq!(sb.group_exit(&gid).unwrap(), None);
    // The old messages stay gone.
    assert!(
        !sb.chat_timeline(&key)
            .unwrap()
            .iter()
            .any(|i| i.text.as_deref() == Some("hello"))
    );
}

// ---- profile (#97): "Popular with your friends" ------------------------------

/// A fixed clock the tests read from, far enough in for a week to fit behind it.
const NOW: i64 = 1_765_400_000_000;
const HOUR: i64 = 60 * 60 * 1000;
const DAY: i64 = 24 * HOUR;

/// An author, a post of theirs, and friends who like it at a given time.
struct Pop {
    s: Store,
    authors: Vec<Author>,
}

impl Pop {
    fn new() -> Pop {
        let (_me, s) = store();
        Pop {
            s,
            authors: (0..8).map(|_| Author::new()).collect(),
        }
    }

    /// The post `who` wrote, published `ago` before [`NOW`].
    fn post_by(&mut self, who: usize, text: &str, ago: i64) -> Hash {
        let m = self.authors[who].next_at(post(text), NOW - ago);
        self.s.ingest(&m.raw).unwrap();
        m.id
    }

    fn like(&mut self, who: usize, target: Hash, ago: i64) {
        let m = self.authors[who].next_at(Content::Like { target }, NOW - ago);
        self.s.ingest(&m.raw).unwrap();
    }

    fn pk(&self, who: usize) -> PublicKey {
        self.authors[who].pk()
    }

    /// The running order, as texts, at `now`.
    fn popular(&self, friends: &[usize], now: i64, limit: usize, refresh: bool) -> Vec<String> {
        self.popular_wider(friends, &[], now, limit, refresh)
    }

    fn popular_wider(
        &self,
        friends: &[usize],
        wider: &[usize],
        now: i64,
        limit: usize,
        refresh: bool,
    ) -> Vec<String> {
        let f: Vec<_> = friends.iter().map(|i| self.pk(*i)).collect();
        let w: Vec<_> = wider.iter().map(|i| self.pk(*i)).collect();
        self.s
            .popular_with(&self.s.me(), &f, &w, now, limit, refresh)
            .unwrap()
            .into_iter()
            .map(|r| r.post.text.unwrap_or_default())
            .collect()
    }
}

#[test]
fn popular_puts_fresh_engagement_above_an_older_pile() {
    let mut p = Pop::new();
    // Three friends liked "old" five days ago; two liked "new" an hour ago.
    let old = p.post_by(0, "old", 6 * DAY);
    let new = p.post_by(0, "new", 2 * HOUR);
    for f in 1..=3 {
        p.like(f, old, 5 * DAY);
    }
    for f in 4..=5 {
        p.like(f, new, HOUR);
    }
    // Counting friends alone would put "old" first; the decay puts "new" there.
    assert_eq!(p.popular(&[1, 2, 3, 4, 5], NOW, 10, false), ["new", "old"]);
}

#[test]
fn popular_is_the_same_answer_for_the_same_clock_and_store() {
    let mut p = Pop::new();
    for i in 0..5 {
        let id = p.post_by(0, &format!("p{i}"), HOUR);
        p.like(1, id, HOUR);
    }
    let first = p.popular(&[1], NOW, 5, false);
    // A quiet reload, over and over, leaves the page exactly as it was.
    for _ in 0..4 {
        assert_eq!(p.popular(&[1], NOW, 5, false), first);
    }
    assert_eq!(first.len(), 5);
}

#[test]
fn popular_moves_on_when_the_reader_pulls_to_refresh() {
    let mut p = Pop::new();
    for i in 0..6 {
        let id = p.post_by(0, &format!("p{i}"), HOUR);
        p.like(1, id, HOUR);
    }
    let first = p.popular(&[1], NOW, 2, false);
    // Pulling down steps past what is on screen.
    let second = p.popular(&[1], NOW, 2, true);
    assert_ne!(first, second, "a refresh deals a new hand");
    assert!(
        second.iter().all(|t| !first.contains(t)),
        "{second:?} should not repeat {first:?}"
    );
    // Everything is shown once before anything comes round again.
    let third = p.popular(&[1], NOW, 2, true);
    assert!(
        third
            .iter()
            .all(|t| !first.contains(t) && !second.contains(t))
    );
}

#[test]
fn popular_changes_as_time_passes() {
    let mut p = Pop::new();
    for i in 0..4 {
        let id = p.post_by(0, &format!("p{i}"), HOUR);
        p.like(1, id, HOUR);
    }
    let now = p.popular(&[1], NOW, 2, false);
    // An hour on, what was on screen steps aside for what was behind it.
    let later = p.popular(&[1], NOW + HOUR, 2, false);
    assert!(
        later.iter().all(|t| !now.contains(t)),
        "{later:?} should not repeat {now:?}"
    );
    // A day later every showing is forgotten, so the best posts come back.
    let much_later = p.popular(&[1], NOW + 3 * DAY, 2, false);
    assert_eq!(much_later.len(), 2);
}

#[test]
fn popular_leaves_out_what_i_liked_or_wrote_myself() {
    let mut p = Pop::new();
    let seen = p.post_by(0, "already liked", HOUR);
    let fresh = p.post_by(0, "not yet", HOUR);
    p.like(1, seen, HOUR);
    p.like(1, fresh, HOUR);
    // My own like on the first takes it out: I have read that one.
    p.s.publish(Content::Like { target: seen }).unwrap();
    assert_eq!(p.popular(&[1], NOW, 10, false), ["not yet"]);

    // My own posts never show, however popular they are.
    let mine = p.s.publish(post("mine")).unwrap();
    p.like(1, mine.id, HOUR);
    assert!(
        !p.popular(&[1], NOW, 10, false)
            .contains(&"mine".to_string())
    );
}

#[test]
fn popular_widens_to_friends_of_friends_when_friends_are_quiet() {
    let mut p = Pop::new();
    let quiet = p.post_by(0, "a friend liked", HOUR);
    let wider = p.post_by(0, "a friend of a friend liked", HOUR);
    p.like(1, quiet, HOUR);
    p.like(5, wider, HOUR);

    // Friend 1 alone fills one slot of three, so friends of friends join in,
    // and a friend's like leads one of theirs, which counts for half.
    assert_eq!(
        p.popular_wider(&[1], &[5], NOW, 3, false),
        ["a friend liked", "a friend of a friend liked"]
    );

    // Asked for only what the friend fills, there is nothing to widen for.
    assert_eq!(
        p.popular_wider(&[1], &[5], NOW + 3 * DAY, 1, false),
        ["a friend liked"]
    );
}

/// karma: a long post from someone else. A receiver holds to the one global
/// limit, never to the author's tier: karma is a partial view of anyone far
/// away, so judging an arriving post by a tier this phone computed would
/// reject posts the author was entitled to write and stall their feed.
#[test]
fn a_long_post_arrives_whole_and_the_chain_carries_on() {
    use hop_proto::message::{MAX_POST_CHARS, MAX_POST_CHARS_EXT};
    let (_me, mut s) = store();
    let mut b = Author::new();

    let long = "e".repeat(MAX_POST_CHARS_EXT);
    let m = b.next(post(&long));
    s.ingest(&m.raw).unwrap();
    // Stored as written: not cut short, not turned into anything else.
    let stored = s.post(&m.id).unwrap().expect("the long post is stored");
    assert_eq!(stored.text.as_deref(), Some(long.as_str()));
    assert_eq!(stored.text.unwrap().chars().count(), MAX_POST_CHARS_EXT);

    // And the feed carries on through it: the next message still lands.
    let after = b.next(post("after the long one"));
    s.ingest(&after.raw).unwrap();
    assert_eq!(s.head(&b.pk()).unwrap().unwrap().0, 2);

    // One over the global limit is not a message at all, so nothing to ingest.
    assert!(Message::create(&b.id, 1, None, 1, post(&"f".repeat(MAX_POST_CHARS_EXT + 1))).is_err());

    // A post at the old limit still goes out as plain 0.1 content.
    let mut c = Author::new();
    let plain = c.next(post(&"g".repeat(MAX_POST_CHARS)));
    s.ingest(&plain.raw).unwrap();
    assert_eq!(
        s.post(&plain.id)
            .unwrap()
            .unwrap()
            .text
            .unwrap()
            .chars()
            .count(),
        MAX_POST_CHARS
    );
}

#[test]
fn a_dropped_own_fork_takes_the_kept_version_and_publishes_again() {
    // My key ran on two installations: both published their own seq 2 and 3.
    let (me, mut here) = store();
    let mut there = Store::open_in_memory(me.clone()).unwrap();
    let first = here.publish(post("both")).unwrap();
    there.ingest(&first.raw).unwrap();
    here.publish(post("here 2")).unwrap();
    here.publish(post("here 3")).unwrap();
    let kept: Vec<_> = ["there 2", "there 3"]
        .into_iter()
        .map(|t| there.publish(post(t)).unwrap())
        .collect();
    assert!(here.ingest(&kept[0].raw).is_err());
    assert_eq!(here.my_fork().unwrap(), Some(2));
    assert!(here.publish(post("stuck")).is_err());

    assert_eq!(here.drop_own_fork().unwrap(), Some(2));
    assert_eq!(here.my_fork().unwrap(), None);
    assert_eq!(here.fork_count().unwrap(), 0);
    assert_eq!(here.head(&me.public()).unwrap().map(|h| h.0), Some(1));
    // The version my peers kept replicates back in order, and I continue after it.
    for m in &kept {
        assert!(here.ingest(&m.raw).unwrap().new);
    }
    let next = here.publish(post("after")).unwrap();
    assert_eq!(next.seq, 4);
    assert!(
        there.ingest(&next.raw).unwrap().new,
        "the other copy accepts it: no fork"
    );
    assert_eq!(
        here.drop_own_fork().unwrap(),
        None,
        "nothing to drop when not forked"
    );
}

#[test]
fn a_fork_at_my_first_message_drops_the_whole_feed() {
    let (me, mut here) = store();
    let mut there = Store::open_in_memory(me.clone()).unwrap();
    here.publish(post("here")).unwrap();
    let other = there.publish(post("there")).unwrap();
    assert!(here.ingest(&other.raw).is_err());
    assert_eq!(here.drop_own_fork().unwrap(), Some(1));
    assert_eq!(here.head(&me.public()).unwrap(), None);
    assert!(here.ingest(&other.raw).unwrap().new);
    assert_eq!(here.publish(post("next")).unwrap().seq, 2);
}

#[test]
fn a_friend_unfreezes_when_the_author_goes_on_from_either_version() {
    let author = Identity::generate();
    let mut a = Store::open_in_memory(author.clone()).unwrap();
    let mut b = Store::open_in_memory(author.clone()).unwrap();
    let first = a.publish(post("both")).unwrap();
    b.ingest(&first.raw).unwrap();
    let from_a = a.publish(post("a")).unwrap();
    let from_b = b.publish(post("b")).unwrap();

    // Goes on from the version the friend holds.
    let (_, mut friend) = store();
    for m in [&first, &from_a] {
        friend.ingest(&m.raw).unwrap();
    }
    assert!(friend.ingest(&from_b.raw).is_err());
    let next_a = a.publish(post("a again")).unwrap();
    assert!(
        friend.ingest(&next_a.raw).unwrap().new,
        "the next message after mine unfreezes it"
    );
    assert_eq!(friend.fork_count().unwrap(), 0);
    assert_eq!(
        friend.head(&author.public()).unwrap().map(|h| (h.0, h.2)),
        Some((3, None))
    );

    // Goes on from the other version: the friend swaps it in.
    let (_, mut other) = store();
    for m in [&first, &from_a] {
        other.ingest(&m.raw).unwrap();
    }
    assert!(other.ingest(&from_b.raw).is_err());
    let next_b = b.publish(post("b again")).unwrap();
    assert!(other.ingest(&next_b.raw).unwrap().new);
    let feed = author.public().to_feed_id();
    let texts: Vec<_> = other
        .posts_by(&author.public(), false, 10, None)
        .unwrap()
        .into_iter()
        .filter_map(|p| p.text)
        .collect();
    assert!(
        texts.contains(&"b".to_string()) && !texts.contains(&"a".to_string()),
        "{feed}: {texts:?}"
    );
    assert_eq!(
        other.head(&author.public()).unwrap().map(|h| (h.0, h.2)),
        Some((3, None))
    );
}
