//! Karma rules, one test per rule, through real signed messages.

use super::*;
use hop_proto::{Content, Hash, Identity, ImageMeta, Message, MsgId, PublicKey};

/// Monday 2024-10-07 00:00 UTC, a day boundary.
const D0: i64 = 20_003 * DAY_MS;
const HOUR: i64 = 3_600_000;
/// "Now" in most tests: the afternoon of D0.
const NOW: i64 = D0 + 15 * HOUR;

struct Person {
    id: Identity,
    seq: u64,
    prev: Option<Hash>,
}

impl Person {
    fn new() -> Self {
        Person {
            id: Identity::generate(),
            seq: 0,
            prev: None,
        }
    }
    fn pk(&self) -> PublicKey {
        self.id.public()
    }
    fn msg(&mut self, ts: i64, c: Content) -> Message {
        self.seq += 1;
        let m = Message::create(&self.id, self.seq, self.prev, ts, c).unwrap();
        self.prev = Some(m.id);
        m
    }
    /// Signs and ingests `c` at `ts`.
    fn put(&mut self, s: &mut Store, ts: i64, c: Content) -> MsgId {
        let m = self.msg(ts, c);
        assert!(s.ingest(&m.raw).unwrap().new);
        m.id
    }
    fn post(&mut self, s: &mut Store, ts: i64) -> MsgId {
        self.put(s, ts, Content::post("hello", None, None, None))
    }
    fn media(&mut self, s: &mut Store, ts: i64, tag: u8) -> MsgId {
        self.put(
            s,
            ts,
            Content::Post {
                text: String::new(),
                reply_to: None,
                root: None,
                quote: None,
                images: vec![image(tag)],
            },
        )
    }
    fn reply(&mut self, s: &mut Store, ts: i64, to: MsgId) -> MsgId {
        self.put(s, ts, Content::post("re", Some(to), Some(to), None))
    }
    fn quote(&mut self, s: &mut Store, ts: i64, of: MsgId) -> MsgId {
        self.put(s, ts, Content::post("look", None, None, Some(of)))
    }
    fn like(&mut self, s: &mut Store, ts: i64, target: MsgId) -> MsgId {
        self.put(s, ts, Content::Like { target })
    }
    fn unlike(&mut self, s: &mut Store, ts: i64, target: MsgId) -> MsgId {
        self.put(s, ts, Content::Unlike { target })
    }
    fn repost(&mut self, s: &mut Store, ts: i64, target: MsgId) -> MsgId {
        self.put(s, ts, Content::Repost { target })
    }
    fn delete(&mut self, s: &mut Store, ts: i64, target: MsgId) -> MsgId {
        self.put(s, ts, Content::Delete { target })
    }
    fn follow(&mut self, s: &mut Store, ts: i64, feed: PublicKey) -> MsgId {
        self.put(s, ts, Content::Follow { feed })
    }
    fn unfollow(&mut self, s: &mut Store, ts: i64, feed: PublicKey) -> MsgId {
        self.put(s, ts, Content::Unfollow { feed })
    }
    fn profile(
        &mut self,
        s: &mut Store,
        ts: i64,
        name: Option<&str>,
        avatar: Option<AvatarField>,
    ) -> MsgId {
        self.put(
            s,
            ts,
            Content::Profile {
                display_name: name.map(str::to_string),
                bio: None,
                is_pub: false,
                avatar,
            },
        )
    }
}

fn image(tag: u8) -> ImageMeta {
    ImageMeta {
        hash: [tag; 32],
        size: 1000,
        width: 64,
        height: 64,
        mime: 0,
        preview: vec![tag; 8],
    }
}

fn webp(tag: u8) -> Vec<u8> {
    let mut v = b"RIFF\0\0\0\0WEBPVP8 ".to_vec();
    v.extend([tag; 64]);
    v
}

fn store() -> Store {
    Store::open_in_memory(Identity::generate()).unwrap()
}

fn k(s: &Store, p: &Person) -> Karma {
    s.karma(&p.pk(), NOW).unwrap()
}

/// (count, points) of one kind, (0, 0) if absent.
fn line(k: &Karma, kind: KarmaKind) -> (u32, u64) {
    k.breakdown
        .iter()
        .find(|(kk, _, _)| *kk == kind)
        .map(|(_, c, p)| (*c, *p))
        .unwrap_or((0, 0))
}

/// The breakdown always adds up to the total.
fn check_sums(k: &Karma) {
    assert_eq!(k.breakdown.iter().map(|l| l.2).sum::<u64>(), k.total);
    let received: u64 = k
        .breakdown
        .iter()
        .filter(|l| l.0.is_received())
        .map(|l| l.2)
        .sum();
    assert_eq!(received, k.received_total);
    assert_eq!(k.tier, Tier::for_total(k.total));
}

#[test]
fn nothing_is_zero_bronze() {
    let s = store();
    let a = Person::new();
    let r = k(&s, &a);
    assert_eq!(r.total, 0);
    assert_eq!(r.tier, Tier::Bronze);
    assert!(r.breakdown.is_empty());
    assert_eq!(r.next_tier, Some(Tier::Silver));
    assert_eq!(r.points_to_next, 100);
}

#[test]
fn text_posts_capped_at_five_a_day() {
    let mut s = store();
    let mut a = Person::new();
    for i in 0..7 {
        a.post(&mut s, D0 + i * HOUR);
    }
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::TextPost), (5, 15));
    assert_eq!(line(&r, KarmaKind::ActiveDay), (1, 2));
    assert_eq!(r.total, 17);
    check_sums(&r);
}

#[test]
fn day_boundary_is_utc_midnight_by_message_ts() {
    let mut s = store();
    let mut a = Person::new();
    // Five in the last millisecond of the previous day, five at midnight.
    for _ in 0..5 {
        a.post(&mut s, D0 - 1);
    }
    for _ in 0..6 {
        a.post(&mut s, D0);
    }
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::TextPost), (10, 30));
    assert_eq!(line(&r, KarmaKind::ActiveDay), (2, 4));
    assert_eq!(r.today_points, 15 + 2);
    check_sums(&r);
}

#[test]
fn negative_timestamps_use_floor_days() {
    assert_eq!(day_of(-1), -1);
    assert_eq!(day_of(0), 0);
    assert_eq!(day_of(DAY_MS - 1), 0);
    assert_eq!(day_of(-DAY_MS), -1);
    assert_eq!(day_of(-DAY_MS - 1), -2);
}

#[test]
fn media_posts_capped_at_three_a_day_separately_from_text() {
    let mut s = store();
    let mut a = Person::new();
    for i in 0..4 {
        a.media(&mut s, D0 + i, i as u8 + 1);
    }
    // A photo marker on a text-only post also makes it a media post.
    let p = a.post(&mut s, D0 + DAY_MS);
    a.put(
        &mut s,
        D0 + DAY_MS + 1,
        Content::Photo {
            post: p,
            quiet: false,
        },
    );
    for i in 0..5 {
        a.post(&mut s, D0 + 10 + i);
    }
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::MediaPost), (4, 16));
    assert_eq!(line(&r, KarmaKind::TextPost), (5, 15));
    assert_eq!(line(&r, KarmaKind::ActiveDay), (2, 4));
    check_sums(&r);
}

#[test]
fn replies_capped_at_ten_a_day_and_received_once_per_person() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let p = a.post(&mut s, D0);
    for i in 0..12 {
        b.reply(&mut s, D0 + 1 + i, p);
    }
    let rb = k(&s, &b);
    assert_eq!(line(&rb, KarmaKind::Reply), (10, 20));
    assert_eq!(line(&rb, KarmaKind::TextPost), (0, 0));
    assert_eq!(rb.total, 22);
    let ra = k(&s, &a);
    assert_eq!(line(&ra, KarmaKind::ReplyReceived), (1, 3));
    assert_eq!(ra.received_total, 3);
    assert_eq!(ra.total, 3 + 2 + 3);
    check_sums(&ra);
    check_sums(&rb);
}

#[test]
fn likes_capped_at_twenty_a_day() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let posts: Vec<MsgId> = (0..22).map(|i| a.post(&mut s, D0 - DAY_MS + i)).collect();
    for (i, p) in posts.iter().enumerate() {
        b.like(&mut s, D0 + i as i64, *p);
    }
    let rb = k(&s, &b);
    assert_eq!(line(&rb, KarmaKind::Like), (20, 20));
    assert_eq!(rb.total, 22);
    // The author gets +2 for each like, uncapped across posts.
    let ra = k(&s, &a);
    assert_eq!(line(&ra, KarmaKind::LikeReceived), (22, 44));
    check_sums(&ra);
}

#[test]
fn likes_on_posts_not_held_count_for_the_liker() {
    let mut s = store();
    let mut b = Person::new();
    b.like(&mut s, D0, Hash::of(b"somewhere else"));
    assert_eq!(line(&k(&s, &b), KarmaKind::Like), (1, 1));
}

#[test]
fn shares_capped_at_five_a_day_first_per_post_and_quotes_count() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let posts: Vec<MsgId> = (0..8).map(|i| a.post(&mut s, D0 - DAY_MS + i)).collect();
    // Reposting the same post again, or quoting it after, earns nothing more.
    b.repost(&mut s, D0, posts[0]);
    b.repost(&mut s, D0 + 1, posts[0]);
    b.quote(&mut s, D0 + 2, posts[0]);
    b.quote(&mut s, D0 + 3, posts[1]);
    for (i, p) in posts[2..7].iter().enumerate() {
        b.repost(&mut s, D0 + 10 + i as i64, *p);
    }
    let rb = k(&s, &b);
    assert_eq!(line(&rb, KarmaKind::Share), (5, 5));
    assert_eq!(line(&rb, KarmaKind::TextPost), (0, 0));
    // The next day, the cap resets.
    b.repost(&mut s, D0 + DAY_MS, posts[7]);
    assert_eq!(line(&k(&s, &b), KarmaKind::Share), (6, 6));
    // A: +4 once per sharer per post, on 8 posts.
    let ra = k(&s, &a);
    assert_eq!(line(&ra, KarmaKind::ShareReceived), (8, 32));
    check_sums(&ra);
}

#[test]
fn active_day_once_per_day_with_any_activity() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let p = b.post(&mut s, D0 - 5 * DAY_MS);
    a.post(&mut s, D0);
    a.like(&mut s, D0 + 1, p);
    a.reply(&mut s, D0 + 2, p);
    a.repost(&mut s, D0 + 3, p);
    a.media(&mut s, D0 + 4, 9);
    a.like(&mut s, D0 + 2 * DAY_MS, Hash::of(b"x"));
    a.post(&mut s, D0 - 3 * DAY_MS);
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::ActiveDay), (3, 6));
    check_sums(&r);
}

#[test]
fn capped_actions_still_make_an_active_day_but_profile_and_friends_do_not() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    a.profile(&mut s, D0, Some("A"), None);
    a.follow(&mut s, D0, b.pk());
    b.follow(&mut s, D0, a.pk());
    assert_eq!(line(&k(&s, &a), KarmaKind::ActiveDay), (0, 0));
    a.post(&mut s, D0 + 1);
    assert_eq!(line(&k(&s, &a), KarmaKind::ActiveDay), (1, 2));
}

#[test]
fn friend_once_per_mutual_pair_ever() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let mut c = Person::new();
    a.follow(&mut s, D0, b.pk());
    assert_eq!(line(&k(&s, &a), KarmaKind::Friend), (0, 0));
    b.follow(&mut s, D0 + HOUR, a.pk());
    assert_eq!(line(&k(&s, &a), KarmaKind::Friend), (1, 10));
    assert_eq!(line(&k(&s, &b), KarmaKind::Friend), (1, 10));
    // Unfollow and follow again: still one friend, still 10.
    a.unfollow(&mut s, D0 + 2 * HOUR, b.pk());
    assert_eq!(line(&k(&s, &a), KarmaKind::Friend), (1, 10));
    a.follow(&mut s, D0 + 3 * HOUR, b.pk());
    b.unfollow(&mut s, D0 + 3 * HOUR, a.pk());
    b.follow(&mut s, D0 + 4 * HOUR, a.pk());
    assert_eq!(line(&k(&s, &a), KarmaKind::Friend), (1, 10));
    // One-way is no friend; following yourself is nothing.
    c.follow(&mut s, D0, a.pk());
    c.follow(&mut s, D0, c.pk());
    assert_eq!(line(&k(&s, &a), KarmaKind::Friend), (1, 10));
    assert_eq!(line(&k(&s, &c), KarmaKind::Friend), (0, 0));
    // A second mutual pair.
    a.follow(&mut s, D0 + DAY_MS, c.pk());
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::Friend), (2, 20));
    // Formed when the later first-follow happened: tomorrow is not today.
    assert_eq!(r.today_points, 10);
    check_sums(&r);
}

// account: invited a friend.
#[test]
fn invited_friend_needs_my_invite_their_joined_and_a_friendship() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let nonce = [4; 16];
    a.put(&mut s, D0, Content::Invite { nonce });
    // b joins through it: follows a, says so, and a follows back.
    b.follow(&mut s, D0 + 1, a.pk());
    b.put(
        &mut s,
        D0 + 1,
        Content::Joined {
            inviter: a.pk(),
            nonce,
        },
    );
    assert_eq!(line(&k(&s, &a), KarmaKind::InvitedFriend), (0, 0));
    a.follow(&mut s, D0 + 2, b.pk());
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::InvitedFriend), (1, 15));
    assert_eq!(line(&r, KarmaKind::Friend), (1, 10));
    // Not an activity: no active day from it.
    assert_eq!(line(&r, KarmaKind::ActiveDay), (0, 0));
    assert_eq!(r.today_points, 25);
    check_sums(&r);
    // The invitee earns nothing for being invited.
    assert_eq!(line(&k(&s, &b), KarmaKind::InvitedFriend), (0, 0));
}

#[test]
fn invited_friend_rejects_unknown_nonces_and_later_claims() {
    let mut s = store();
    let mut a = Person::new();
    let mut c = Person::new();
    let mut b = Person::new();
    a.put(&mut s, D0, Content::Invite { nonce: [1; 16] });
    c.put(&mut s, D0, Content::Invite { nonce: [2; 16] });
    // b claims a nonce a never published: nothing.
    b.put(
        &mut s,
        D0,
        Content::Joined {
            inviter: a.pk(),
            nonce: [9; 16],
        },
    );
    // A second, valid claim later in b's feed does not count either: only
    // the first Joined does, so one account credits one inviter once.
    b.put(
        &mut s,
        D0,
        Content::Joined {
            inviter: a.pk(),
            nonce: [1; 16],
        },
    );
    a.follow(&mut s, D0, b.pk());
    b.follow(&mut s, D0, a.pk());
    assert_eq!(line(&k(&s, &a), KarmaKind::InvitedFriend), (0, 0));
    // Someone whose first claim is right counts; claiming yourself never does.
    let mut d = Person::new();
    d.put(
        &mut s,
        D0,
        Content::Joined {
            inviter: c.pk(),
            nonce: [2; 16],
        },
    );
    d.follow(&mut s, D0, c.pk());
    c.follow(&mut s, D0, d.pk());
    c.put(
        &mut s,
        D0,
        Content::Joined {
            inviter: c.pk(),
            nonce: [2; 16],
        },
    );
    assert_eq!(line(&k(&s, &c), KarmaKind::InvitedFriend), (1, 15));
}

#[test]
fn invited_friends_capped_at_three_a_day() {
    let mut s = store();
    let mut a = Person::new();
    let nonce = [5; 16];
    a.put(&mut s, D0, Content::Invite { nonce });
    for i in 0..5 {
        let mut b = Person::new();
        let ts = D0 + i * HOUR;
        b.put(
            &mut s,
            ts,
            Content::Joined {
                inviter: a.pk(),
                nonce,
            },
        );
        b.follow(&mut s, ts, a.pk());
        a.follow(&mut s, ts, b.pk());
    }
    // Two more tomorrow.
    for i in 0..2 {
        let mut b = Person::new();
        let ts = D0 + DAY_MS + i * HOUR;
        b.put(
            &mut s,
            ts,
            Content::Joined {
                inviter: a.pk(),
                nonce,
            },
        );
        b.follow(&mut s, ts, a.pk());
        a.follow(&mut s, ts, b.pk());
    }
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::InvitedFriend), (5, 75));
    assert_eq!(line(&r, KarmaKind::Friend), (7, 70));
    check_sums(&r);
}

#[test]
fn name_and_photo_once_each_ever() {
    let mut s = store();
    let mut a = Person::new();
    a.profile(&mut s, D0, Some("  "), None);
    assert_eq!(k(&s, &a).total, 0);
    a.profile(&mut s, D0 + 1, Some("Ada"), None);
    a.profile(&mut s, D0 + 2, Some("Ada L"), None);
    a.profile(&mut s, D0 + 3, None, None);
    a.profile(&mut s, D0 + 4, Some("Ada"), None);
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::Name), (1, 5));
    assert_eq!(line(&r, KarmaKind::ProfilePhoto), (0, 0));
    a.profile(&mut s, D0 + 5, Some("Ada"), Some(AvatarField::Set(webp(1))));
    a.profile(&mut s, D0 + 6, Some("Ada"), Some(AvatarField::Clear));
    a.profile(&mut s, D0 + 7, Some("Ada"), Some(AvatarField::Set(webp(4))));
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::ProfilePhoto), (1, 5));
    assert_eq!(r.total, 10);
    check_sums(&r);
}

#[test]
fn received_points_per_kind_first_per_person_per_post() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let p = a.post(&mut s, D0);
    b.like(&mut s, D0 + 1, p);
    b.reply(&mut s, D0 + 2, p);
    b.reply(&mut s, D0 + 3, p);
    b.repost(&mut s, D0 + 4, p);
    b.quote(&mut s, D0 + 5, p); // same kind as the repost: no more
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::LikeReceived), (1, 2));
    assert_eq!(line(&r, KarmaKind::ReplyReceived), (1, 3));
    assert_eq!(line(&r, KarmaKind::ShareReceived), (1, 4));
    assert_eq!(r.received_total, 9);
    assert_eq!(r.total, 9 + 3 + 2);
    check_sums(&r);
}

#[test]
fn received_capped_at_sixty_per_post() {
    let mut s = store();
    let mut a = Person::new();
    let p = a.post(&mut s, D0);
    let q = a.post(&mut s, D0 + 1);
    // 29 likers = 58, then a reply (3) only fits 2.
    for i in 0..29 {
        Person::new().like(&mut s, D0 + 10 + i, p);
    }
    Person::new().reply(&mut s, D0 + 100, p);
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::LikeReceived), (29, 58));
    assert_eq!(line(&r, KarmaKind::ReplyReceived), (1, 2));
    assert_eq!(r.received_total, 60);
    // Further actions on the capped post earn nothing; another post has its own cap.
    Person::new().repost(&mut s, D0 + 200, p);
    Person::new().repost(&mut s, D0 + 200, q);
    let r = k(&s, &a);
    assert_eq!(r.received_total, 64);
    assert_eq!(line(&r, KarmaKind::ShareReceived), (1, 4));
    check_sums(&r);
}

#[test]
fn nothing_for_actions_on_your_own_posts() {
    let mut s = store();
    let mut a = Person::new();
    let p = a.post(&mut s, D0);
    a.like(&mut s, D0 + 1, p);
    a.reply(&mut s, D0 + 2, p);
    a.repost(&mut s, D0 + 3, p);
    a.quote(&mut s, D0 + 4, p);
    let r = k(&s, &a);
    assert_eq!(line(&r, KarmaKind::TextPost), (1, 3));
    assert_eq!(line(&r, KarmaKind::Like), (0, 0));
    assert_eq!(line(&r, KarmaKind::Reply), (0, 0));
    assert_eq!(line(&r, KarmaKind::Share), (0, 0));
    assert_eq!(r.received_total, 0);
    assert_eq!(r.total, 3 + 2);
    check_sums(&r);
}

#[test]
fn unlike_removes_points_on_both_sides_and_relike_restores() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let p = a.post(&mut s, D0);
    b.like(&mut s, D0 + 1, p);
    assert_eq!(k(&s, &b).total, 1 + 2);
    assert_eq!(k(&s, &a).received_total, 2);
    b.unlike(&mut s, D0 + 2, p);
    assert_eq!(k(&s, &b).total, 0);
    assert_eq!(k(&s, &a).received_total, 0);
    assert_eq!(k(&s, &a).total, 5);
    // Liking again counts once more (on the day of the new like).
    b.like(&mut s, D0 + DAY_MS, p);
    let rb = k(&s, &b);
    assert_eq!(line(&rb, KarmaKind::Like), (1, 1));
    assert_eq!(rb.today_points, 0);
    assert_eq!(k(&s, &a).received_total, 2);
}

#[test]
fn deleted_posts_lose_their_points_and_what_they_received() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let p = a.post(&mut s, D0);
    let reply = b.reply(&mut s, D0 + 1, p);
    b.like(&mut s, D0 + 2, p);
    let rp = b.repost(&mut s, D0 + 3, p);
    assert_eq!(k(&s, &a).total, 3 + 2 + 3 + 2 + 4);
    // B deletes the reply: B loses +2, A loses +3.
    b.delete(&mut s, D0 + 4, reply);
    assert_eq!(line(&k(&s, &b), KarmaKind::Reply), (0, 0));
    assert_eq!(line(&k(&s, &a), KarmaKind::ReplyReceived), (0, 0));
    // B deletes the repost: the share goes on both sides.
    b.delete(&mut s, D0 + 5, rp);
    assert_eq!(line(&k(&s, &b), KarmaKind::Share), (0, 0));
    assert_eq!(line(&k(&s, &a), KarmaKind::ShareReceived), (0, 0));
    // A deletes the post: its +3, the active day it made and the like's +2 go.
    a.delete(&mut s, D0 + 6, p);
    let ra = k(&s, &a);
    assert_eq!(ra.total, 0);
    // B keeps the +1 for liking (B's own action).
    assert_eq!(line(&k(&s, &b), KarmaKind::Like), (1, 1));
    // Someone else cannot delete A's post.
    let q = a.post(&mut s, D0 + 7);
    b.delete(&mut s, D0 + 8, q);
    assert_eq!(line(&k(&s, &a), KarmaKind::TextPost), (1, 3));
}

#[test]
fn today_points_count_only_todays_actions() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let old = a.post(&mut s, D0 - DAY_MS);
    a.post(&mut s, D0 + HOUR);
    b.like(&mut s, D0 + 2 * HOUR, old); // received today on an old post
    let r = k(&s, &a);
    assert_eq!(r.total, 3 + 2 + 3 + 2 + 2);
    assert_eq!(r.today_points, 3 + 2 + 2);
}

#[test]
fn tiers_and_progress() {
    for (total, tier) in [
        (0, Tier::Bronze),
        (99, Tier::Bronze),
        (100, Tier::Silver),
        (499, Tier::Silver),
        (500, Tier::Gold),
        (1_999, Tier::Gold),
        (2_000, Tier::Platinum),
        (9_999, Tier::Platinum),
        (10_000, Tier::Diamond),
        (u64::MAX, Tier::Diamond),
    ] {
        assert_eq!(Tier::for_total(total), tier, "{total}");
    }
    assert_eq!(Tier::Diamond.next(), None);
    // Through score(): 342 points is Silver, 158 to Gold.
    let acts: Vec<Act> = (0..171)
        .map(|i| Act {
            kind: KarmaKind::Like,
            ts: i * DAY_MS,
            key: vec![],
        })
        .collect();
    // 171 days × (1 like + active day 2) = 513 → Gold, 1487 to Platinum.
    let r = score(acts, vec![], 0);
    assert_eq!(r.total, 513);
    assert_eq!(r.tier, Tier::Gold);
    assert_eq!(r.next_tier, Some(Tier::Platinum));
    assert_eq!(r.points_to_next, 1_487);
    let r = score(
        vec![Act {
            kind: KarmaKind::Friend,
            ts: 0,
            key: vec![],
        }],
        vec![],
        0,
    );
    assert_eq!((r.tier, r.points_to_next), (Tier::Bronze, 90));
    let many: Vec<Act> = (0..1_000)
        .map(|i| Act {
            kind: KarmaKind::Friend,
            ts: 0,
            key: vec![i as u8, (i >> 8) as u8],
        })
        .collect();
    let r = score(many, vec![], 0);
    assert_eq!(
        (r.tier, r.next_tier, r.points_to_next),
        (Tier::Diamond, None, 0)
    );
}

#[test]
fn score_is_order_independent() {
    let pk = |b: u8| PublicKey([b; 32]);
    let post = |b: u8| Hash([b; 32]);
    let mut acts = Vec::new();
    for i in 0..40i64 {
        let kind = [
            KarmaKind::TextPost,
            KarmaKind::MediaPost,
            KarmaKind::Reply,
            KarmaKind::Like,
            KarmaKind::Share,
        ][(i % 5) as usize];
        acts.push(Act {
            kind,
            ts: D0 + (i % 7) * HOUR,
            key: vec![i as u8],
        });
    }
    let mut received = Vec::new();
    for i in 0..50u8 {
        received.push(Received {
            kind: [
                KarmaKind::LikeReceived,
                KarmaKind::ReplyReceived,
                KarmaKind::ShareReceived,
            ][(i % 3) as usize],
            ts: D0 + i as i64,
            post: post(i % 2),
            actor: pk(i % 20),
        });
    }
    let base = score(acts.clone(), received.clone(), NOW);
    for rot in 1..10 {
        let mut a = acts.clone();
        a.rotate_left(rot * 3);
        a.reverse();
        let mut r = received.clone();
        r.rotate_left(rot * 5);
        assert_eq!(score(a, r, NOW), base);
    }
    check_sums(&base);
}

#[test]
fn totals_cache_follows_changes() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    let p = a.post(&mut s, D0);
    assert_eq!(
        s.karma_totals(&[a.pk(), b.pk(), a.pk()]).unwrap(),
        vec![5, 0, 5]
    );
    b.like(&mut s, D0 + 1, p);
    assert_eq!(s.karma_totals(&[a.pk(), b.pk()]).unwrap(), vec![7, 3]);
    let many = vec![a.pk(); MAX_BATCH + 10];
    assert_eq!(s.karma_totals(&many).unwrap().len(), MAX_BATCH);
}

#[test]
fn my_karma_change_reports_old_and_new() {
    let mut s = store();
    let me = s.me();
    assert_eq!(s.my_karma_change().unwrap(), None);
    s.publish_at(Content::post("mine", None, None, None), D0)
        .unwrap();
    assert_eq!(s.my_karma_change().unwrap(), Some((0, 5)));
    assert_eq!(s.my_karma_change().unwrap(), None);
    let mine = s.posts_by(&me, false, 1, None).unwrap()[0].id;
    Person::new().like(&mut s, D0 + 1, mine);
    assert_eq!(s.my_karma_change().unwrap(), Some((5, 7)));
}

#[test]
fn backfill_counts_history_from_before_karma() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("db.sqlite");
    let me = Identity::generate();
    let mut a = Person::new();
    let mut b = Person::new();
    let expected;
    {
        let mut s = Store::open(&path, me.clone()).unwrap();
        a.profile(&mut s, D0, Some("Ada"), Some(AvatarField::Set(webp(9))));
        a.follow(&mut s, D0, b.pk());
        b.follow(&mut s, D0, a.pk());
        a.unfollow(&mut s, D0 + 1, b.pk());
        let p = a.post(&mut s, D0);
        b.like(&mut s, D0, p);
        // account: b joined through a's invite.
        a.put(&mut s, D0, Content::Invite { nonce: [3; 16] });
        b.put(
            &mut s,
            D0,
            Content::Joined {
                inviter: a.pk(),
                nonce: [3; 16],
            },
        );
        expected = k(&s, &a);
        assert_eq!(expected.total, 5 + 5 + 10 + 15 + 3 + 2 + 2);
        // Make it look like a database from before karma.
        s.conn
            .execute_batch(
                "DELETE FROM karma_firsts; DELETE FROM meta WHERE key = 'karma_backfill_v2';",
            )
            .unwrap();
        assert_eq!(k(&s, &a).total, 3 + 2 + 2);
    }
    let mut s = Store::open(&path, me).unwrap();
    assert_eq!(k(&s, &a), expected);
    s.rebuild_karma().unwrap();
    assert_eq!(k(&s, &a), expected);
}

#[test]
fn pruned_feeds_drop_their_firsts() {
    let mut s = store();
    let mut a = Person::new();
    let mut b = Person::new();
    a.follow(&mut s, D0, b.pk());
    b.follow(&mut s, D0, a.pk());
    assert_eq!(line(&k(&s, &a), KarmaKind::Friend), (1, 10));
    s.prune_feed(&b.pk()).unwrap();
    assert_eq!(line(&k(&s, &a), KarmaKind::Friend), (0, 0));
}

/// karma: how long a post each tier may write. Bronze keeps the limit every
/// node has always taken, so nothing an existing account writes changes.
#[test]
fn each_tier_earns_more_room_to_write() {
    use crate::karma::Tier;
    use hop_proto::message::{MAX_POST_CHARS, MAX_POST_CHARS_EXT};

    assert_eq!(Tier::Bronze.post_limit(), MAX_POST_CHARS);
    assert_eq!(Tier::Silver.post_limit(), 750);
    assert_eq!(Tier::Gold.post_limit(), 1_000);
    assert_eq!(Tier::Platinum.post_limit(), 1_500);
    assert_eq!(Tier::Diamond.post_limit(), MAX_POST_CHARS_EXT);

    // It only ever grows, and never past the one limit every node enforces.
    for pair in Tier::ALL.windows(2) {
        assert!(
            pair[0].post_limit() < pair[1].post_limit(),
            "{:?} should give less room than {:?}",
            pair[0],
            pair[1]
        );
    }
    assert!(
        Tier::ALL
            .iter()
            .all(|t| t.post_limit() <= MAX_POST_CHARS_EXT)
    );

    // The tier a total lands in decides the room: 500 karma is Gold's 1,000.
    assert_eq!(Tier::for_total(0).post_limit(), MAX_POST_CHARS);
    assert_eq!(Tier::for_total(99).post_limit(), MAX_POST_CHARS);
    assert_eq!(Tier::for_total(100).post_limit(), 750);
    assert_eq!(Tier::for_total(500).post_limit(), 1_000);
    assert_eq!(Tier::for_total(10_000).post_limit(), MAX_POST_CHARS_EXT);
}
