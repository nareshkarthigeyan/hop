//! Karma: points for public, signed activity.
//!
//! Nothing here is on the wire. Every phone computes everyone's karma the
//! same way from the signed messages it holds (posts, likes, reposts,
//! follows, profiles), so the number is deterministic for a given set of
//! messages: my own karma is exact on my phone, and a far-away person's is a
//! partial view, like their like counts. History needs no migration of its
//! own: karma is recomputed from everything held, so activity from before
//! this version counts.
//!
//! Rules (the app's "How karma works" text mirrors them):
//!
//! * Doing, capped per UTC day of the message's own timestamp: text post +3
//!   (first 5 a day), media post +4 (3 a day), reply +2 (10 a day), like +1
//!   (20 a day), repost or quote +1 (5 a day; the first share of a given post
//!   only). Active day +2, once for each day with any of those.
//! * New friend +10 for each mutual follow, once per pair ever: both people
//!   have followed each other at some point (the later of the two first
//!   follows is when it formed). Unfollowing and following again earns
//!   nothing more, and does not take it back.
//! * Invited a friend +15 for each person who joined through my invite and is
//!   my friend, at most 3 a UTC day (of the later of joining and the
//!   friendship). The proof is two signed messages: my `Invite { nonce }`
//!   and their `Joined { inviter: me, nonce }`, the first `Joined` in their
//!   feed (so each account credits one inviter, once). On top of the +10 for
//!   the friendship itself.
//! * Profile photo +5 and name +5, once each, ever.
//! * Received from others on my posts: like +2, reply +3, repost or quote +4.
//!   The first of each kind per person per post only, at most 60 points per
//!   post.
//! * Nothing for actions on one's own posts, on either side. An unlike
//!   removes the like's points on both sides (the likes table keeps only the
//!   latest state). A deleted post earns nothing and its received points go
//!   too, as do the points of a deleted reply or quote.
//!
//! [`karma_firsts`] (migration 13) keeps, per feed, the first follow of each
//! other feed and the first name and photo, so the "once ever" rules hold
//! after unfollows and profile changes, and every invite nonce and `Joined`
//! claim. It is filled on ingest and, once, from
//! the stored history ([`Store::backfill_karma`]).

use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::sync::Mutex;

use hop_proto::{AvatarField, Content, ContentKind, Message, MsgId, PublicKey};
use rusqlite::{Connection, params};

use crate::{Result, Store, col_hash, col_pk};

/// One UTC day in milliseconds.
pub const DAY_MS: i64 = 86_400_000;
/// Most points one post can earn its author from others.
pub const RECEIVED_CAP_PER_POST: u32 = 60;
/// Most feeds `karma_totals` computes in one call.
pub const MAX_BATCH: usize = 500;

const FIRST_FOLLOW: i64 = 1;
const FIRST_NAME: i64 = 2;
const FIRST_PHOTO: i64 = 3;
/// account: an `Invite { nonce }` (target = nonce).
const FIRST_INVITE: i64 = 4;
/// account: a `Joined { inviter, nonce }` (target = inviter ‖ nonce).
const FIRST_JOINED: i64 = 5;
/// v2 (account) adds invites and `Joined` claims.
const META_BACKFILL: &str = "karma_backfill_v2";

/// What earned points.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum KarmaKind {
    TextPost,
    MediaPost,
    Reply,
    Like,
    Share,
    ActiveDay,
    Friend,
    /// account: someone joined through my invite and is my friend.
    InvitedFriend,
    ProfilePhoto,
    Name,
    LikeReceived,
    ReplyReceived,
    ShareReceived,
}

impl KarmaKind {
    pub const ALL: [KarmaKind; 13] = [
        KarmaKind::TextPost,
        KarmaKind::MediaPost,
        KarmaKind::Reply,
        KarmaKind::Like,
        KarmaKind::Share,
        KarmaKind::ActiveDay,
        KarmaKind::Friend,
        KarmaKind::InvitedFriend,
        KarmaKind::ProfilePhoto,
        KarmaKind::Name,
        KarmaKind::LikeReceived,
        KarmaKind::ReplyReceived,
        KarmaKind::ShareReceived,
    ];

    pub fn points(self) -> u32 {
        match self {
            KarmaKind::TextPost => 3,
            KarmaKind::MediaPost => 4,
            KarmaKind::Reply => 2,
            KarmaKind::Like => 1,
            KarmaKind::Share => 1,
            KarmaKind::ActiveDay => 2,
            KarmaKind::Friend => 10,
            KarmaKind::InvitedFriend => 15,
            KarmaKind::ProfilePhoto => 5,
            KarmaKind::Name => 5,
            KarmaKind::LikeReceived => 2,
            KarmaKind::ReplyReceived => 3,
            KarmaKind::ShareReceived => 4,
        }
    }

    /// Most of these per UTC day that earn points (None = no daily cap).
    pub fn daily_cap(self) -> Option<u32> {
        match self {
            KarmaKind::TextPost => Some(5),
            KarmaKind::MediaPost => Some(3),
            KarmaKind::Reply => Some(10),
            KarmaKind::Like => Some(20),
            KarmaKind::Share => Some(5),
            KarmaKind::InvitedFriend => Some(3),
            _ => None,
        }
    }

    /// Received from someone else (as opposed to done by the author).
    pub fn is_received(self) -> bool {
        matches!(
            self,
            KarmaKind::LikeReceived | KarmaKind::ReplyReceived | KarmaKind::ShareReceived
        )
    }

    /// Counts towards an active day.
    fn is_activity(self) -> bool {
        matches!(
            self,
            KarmaKind::TextPost
                | KarmaKind::MediaPost
                | KarmaKind::Reply
                | KarmaKind::Like
                | KarmaKind::Share
        )
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Tier {
    Bronze,
    Silver,
    Gold,
    Platinum,
    Diamond,
}

impl Tier {
    pub const ALL: [Tier; 5] = [
        Tier::Bronze,
        Tier::Silver,
        Tier::Gold,
        Tier::Platinum,
        Tier::Diamond,
    ];

    /// Lowest total in this tier.
    pub fn threshold(self) -> u64 {
        match self {
            Tier::Bronze => 0,
            Tier::Silver => 100,
            Tier::Gold => 500,
            Tier::Platinum => 2_000,
            Tier::Diamond => 10_000,
        }
    }

    /// The longest post this tier may write. Bronze keeps the limit every
    /// node has always taken; the rest earn more room, up to
    /// [`hop_proto::message::MAX_POST_CHARS_EXT`] at the top. Anything over
    /// [`hop_proto::message::MAX_POST_CHARS`] rides the extension envelope,
    /// so older nodes keep the message rather than break the chain.
    pub fn post_limit(self) -> usize {
        match self {
            Tier::Bronze => hop_proto::message::MAX_POST_CHARS,
            Tier::Silver => 750,
            Tier::Gold => 1_000,
            Tier::Platinum => 1_500,
            Tier::Diamond => hop_proto::message::MAX_POST_CHARS_EXT,
        }
    }

    pub fn for_total(total: u64) -> Tier {
        Tier::ALL
            .into_iter()
            .rev()
            .find(|t| total >= t.threshold())
            .unwrap_or(Tier::Bronze)
    }

    pub fn next(self) -> Option<Tier> {
        match self {
            Tier::Bronze => Some(Tier::Silver),
            Tier::Silver => Some(Tier::Gold),
            Tier::Gold => Some(Tier::Platinum),
            Tier::Platinum => Some(Tier::Diamond),
            Tier::Diamond => None,
        }
    }
}

/// Something the author did. `key` breaks ties between equal timestamps so
/// the result never depends on query order.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Act {
    pub kind: KarmaKind,
    pub ts: i64,
    pub key: Vec<u8>,
}

/// Something someone else did to one of the author's posts.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Received {
    /// LikeReceived, ReplyReceived or ShareReceived.
    pub kind: KarmaKind,
    pub ts: i64,
    pub post: MsgId,
    pub actor: PublicKey,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Karma {
    pub total: u64,
    pub tier: Tier,
    /// (kind, actions that earned points, points): only kinds that earned
    /// something, in [`KarmaKind::ALL`] order. A partly capped action counts.
    pub breakdown: Vec<(KarmaKind, u32, u64)>,
    pub received_total: u64,
    /// Points earned by actions dated in the current UTC day.
    pub today_points: u64,
    pub next_tier: Option<Tier>,
    pub points_to_next: u64,
}

pub fn day_of(ts: i64) -> i64 {
    ts.div_euclid(DAY_MS)
}

/// Applies the rules to everything a feed did and received. Pure: the same
/// inputs give the same result in any order.
pub fn score(mut acts: Vec<Act>, received: Vec<Received>, now_ms: i64) -> Karma {
    let today = day_of(now_ms);
    let mut lines: BTreeMap<KarmaKind, (u32, u64)> = BTreeMap::new();
    let mut today_points = 0u64;
    let mut earn = |kind: KarmaKind, ts: i64, pts: u64, lines: &mut BTreeMap<_, _>| {
        let e: &mut (u32, u64) = lines.entry(kind).or_insert((0, 0));
        e.0 += 1;
        e.1 += pts;
        if day_of(ts) == today {
            today_points += pts;
        }
    };

    acts.sort_by(|a, b| (a.ts, &a.key, a.kind).cmp(&(b.ts, &b.key, b.kind)));
    let mut per_day: HashMap<(i64, KarmaKind), u32> = HashMap::new();
    let mut active_days: BTreeSet<i64> = BTreeSet::new();
    let mut once_done: BTreeSet<KarmaKind> = BTreeSet::new();
    for a in &acts {
        let day = day_of(a.ts);
        match a.kind {
            KarmaKind::Name | KarmaKind::ProfilePhoto => {
                if once_done.insert(a.kind) {
                    earn(a.kind, a.ts, a.kind.points() as u64, &mut lines);
                }
            }
            KarmaKind::Friend => earn(a.kind, a.ts, a.kind.points() as u64, &mut lines),
            k if k.is_activity() || k == KarmaKind::InvitedFriend => {
                if k.is_activity() {
                    active_days.insert(day);
                }
                let n = per_day.entry((day, k)).or_insert(0);
                if k.daily_cap().is_none_or(|cap| *n < cap) {
                    *n += 1;
                    earn(k, a.ts, k.points() as u64, &mut lines);
                }
            }
            // Received kinds and active days are not acts.
            _ => {}
        }
    }
    for day in active_days {
        earn(
            KarmaKind::ActiveDay,
            day * DAY_MS,
            KarmaKind::ActiveDay.points() as u64,
            &mut lines,
        );
    }

    // Received: the first of each kind per person per post, oldest first,
    // until the post's cap.
    let mut firsts: HashMap<(MsgId, PublicKey, KarmaKind), i64> = HashMap::new();
    for r in received {
        if !r.kind.is_received() {
            continue;
        }
        let e = firsts.entry((r.post, r.actor, r.kind)).or_insert(r.ts);
        *e = (*e).min(r.ts);
    }
    let mut firsts: Vec<_> = firsts.into_iter().collect();
    firsts.sort_by(|((pa, aa, ka), ta), ((pb, ab, kb), tb)| {
        (ta, &pa.0, &aa.0, ka).cmp(&(tb, &pb.0, &ab.0, kb))
    });
    let mut per_post: HashMap<MsgId, u32> = HashMap::new();
    let mut received_total = 0u64;
    for ((post, _, kind), ts) in firsts {
        let used = per_post.entry(post).or_insert(0);
        let pts = kind.points().min(RECEIVED_CAP_PER_POST - *used);
        if pts == 0 {
            continue;
        }
        *used += pts;
        received_total += pts as u64;
        earn(kind, ts, pts as u64, &mut lines);
    }

    let total: u64 = lines.values().map(|(_, p)| p).sum();
    let tier = Tier::for_total(total);
    let next_tier = tier.next();
    Karma {
        total,
        tier,
        breakdown: KarmaKind::ALL
            .into_iter()
            .filter_map(|k| lines.get(&k).map(|(c, p)| (k, *c, *p)))
            .collect(),
        received_total,
        today_points,
        next_tier,
        points_to_next: next_tier.map_or(0, |t| t.threshold().saturating_sub(total)),
    }
}

/// Records the first follow of each feed and the first name and photo of
/// the author of `msg`. Runs inside the ingest transaction; messages arrive
/// in seq order, and the lowest seq wins regardless.
pub(crate) fn record(tx: &Connection, msg: &Message) -> Result<()> {
    let a = &msg.author.0[..];
    let put = |kind: i64, target: &[u8]| -> Result<()> {
        tx.execute(
            "INSERT INTO karma_firsts (feed, kind, target, seq, ts) VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(feed, kind, target) DO UPDATE SET seq = excluded.seq, ts = excluded.ts
             WHERE excluded.seq < karma_firsts.seq",
            params![a, kind, target, msg.seq as i64, msg.ts],
        )?;
        Ok(())
    };
    match &msg.content {
        Content::Follow { feed } if *feed != msg.author => put(FIRST_FOLLOW, &feed.0[..]),
        // account: invites and who invited whom.
        Content::Invite { nonce } => put(FIRST_INVITE, &nonce[..]),
        Content::Joined { inviter, nonce } if *inviter != msg.author => {
            let mut target = inviter.0.to_vec();
            target.extend_from_slice(nonce);
            put(FIRST_JOINED, &target)
        }
        Content::Profile {
            display_name,
            avatar,
            ..
        } => {
            if display_name
                .as_deref()
                .is_some_and(|n| !n.trim().is_empty())
            {
                put(FIRST_NAME, &[])?;
            }
            if matches!(avatar, Some(AvatarField::Set(b)) if !b.is_empty()) {
                put(FIRST_PHOTO, &[])?;
            }
            Ok(())
        }
        _ => Ok(()),
    }
}

/// Totals computed since the store last changed.
#[derive(Debug, Default)]
pub(crate) struct Cache {
    changes: u64,
    totals: HashMap<PublicKey, u64>,
    /// My total when the app was last told (None until first computed).
    mine: Option<u64>,
}

pub(crate) type SharedCache = Mutex<Cache>;

fn tag(prefix: u8, id: &[u8]) -> Vec<u8> {
    let mut k = Vec::with_capacity(1 + id.len());
    k.push(prefix);
    k.extend_from_slice(id);
    k
}

impl Store {
    /// Fills `karma_firsts` from the stored history once (databases from
    /// before karma; later messages are recorded on ingest).
    pub(crate) fn backfill_karma(&mut self) -> Result<()> {
        if self.meta_get(META_BACKFILL)?.is_some() {
            return Ok(());
        }
        let tx = self.conn.transaction()?;
        let raws: Vec<Vec<u8>> = {
            let mut st = tx.prepare(
                "SELECT raw FROM messages WHERE kind IN (?1, ?2, ?3, ?4) ORDER BY author, seq",
            )?;
            st.query_map(
                params![
                    ContentKind::Follow as u8 as i64,
                    ContentKind::Profile as u8 as i64,
                    ContentKind::Invite as u8 as i64,
                    ContentKind::Joined as u8 as i64
                ],
                |r| r.get(0),
            )?
            .collect::<rusqlite::Result<_>>()?
        };
        for raw in raws {
            if let Ok(msg) = Message::decode(&raw) {
                record(&tx, &msg)?;
            }
        }
        tx.execute(
            "INSERT OR REPLACE INTO meta (key, value) VALUES (?1, ?2)",
            params![META_BACKFILL, &b"1"[..]],
        )?;
        tx.commit()?;
        Ok(())
    }

    /// account: whether `feed` has published a `Joined` (only the first
    /// counts, so the app publishes one at most).
    pub fn has_joined(&self, feed: &PublicKey) -> Result<bool> {
        Ok(self.conn.query_row(
            "SELECT EXISTS (SELECT 1 FROM karma_firsts WHERE feed = ?1 AND kind = ?2)",
            params![&feed.0[..], FIRST_JOINED],
            |r| r.get(0),
        )?)
    }

    /// Forgets `karma_firsts` and rebuilds it from the stored history.
    pub fn rebuild_karma(&mut self) -> Result<()> {
        self.conn.execute("DELETE FROM karma_firsts", [])?;
        self.conn
            .execute("DELETE FROM meta WHERE key = ?1", [META_BACKFILL])?;
        self.backfill_karma()
    }

    /// Everything `feed` did and received, as held on this phone.
    pub fn karma_inputs(&self, feed: &PublicKey) -> Result<(Vec<Act>, Vec<Received>)> {
        let f = &feed.0[..];
        let mut acts = Vec::new();

        // Posts, replies and quotes.
        {
            let mut st = self.conn.prepare_cached(
                "SELECT p.id, p.ts, p.reply_to IS NOT NULL, rp.author, p.quote,
                        qp.author,
                        p.photo = 1 OR EXISTS (SELECT 1 FROM post_images i WHERE i.post = p.id)
                 FROM posts p
                 LEFT JOIN posts rp ON rp.id = p.reply_to
                 LEFT JOIN posts qp ON qp.id = p.quote
                 WHERE p.author = ?1 AND p.deleted = 0
                 ORDER BY p.seq",
            )?;
            let mut shared: BTreeSet<Vec<u8>> = BTreeSet::new();
            let mut rows = st.query([f])?;
            while let Some(r) = rows.next()? {
                let id = col_hash(r, 0)?;
                let ts: i64 = r.get(1)?;
                let is_reply: bool = r.get(2)?;
                let reply_author: Option<Vec<u8>> = r.get(3)?;
                let quote: Option<Vec<u8>> = r.get(4)?;
                let quote_author: Option<Vec<u8>> = r.get(5)?;
                let media: bool = r.get(6)?;
                let kind = if is_reply {
                    if reply_author.as_deref() == Some(f) {
                        continue;
                    }
                    KarmaKind::Reply
                } else if let Some(target) = quote {
                    if quote_author.as_deref() == Some(f) {
                        continue;
                    }
                    // The first share of a post only (shared with reposts below).
                    if !shared.insert(target) {
                        continue;
                    }
                    KarmaKind::Share
                } else if media {
                    KarmaKind::MediaPost
                } else {
                    KarmaKind::TextPost
                };
                acts.push(Act {
                    kind,
                    ts,
                    key: tag(0, &id.0),
                });
            }
            drop(rows);

            // Reposts: the first share of a post only (a quote of it, or the
            // oldest repost).
            let mut st = self.conn.prepare_cached(
                "SELECT r.id, r.target, m.ts, t.author
                 FROM reposts r
                 JOIN messages m ON m.id = r.id
                 LEFT JOIN posts t ON t.id = r.target
                 WHERE r.author = ?1 AND r.active = 1
                 ORDER BY r.seq",
            )?;
            let mut rows = st.query([f])?;
            while let Some(r) = rows.next()? {
                let id: Vec<u8> = r.get(0)?;
                let target: Vec<u8> = r.get(1)?;
                let ts: i64 = r.get(2)?;
                let author: Option<Vec<u8>> = r.get(3)?;
                if author.as_deref() == Some(f) || !shared.insert(target) {
                    continue;
                }
                acts.push(Act {
                    kind: KarmaKind::Share,
                    ts,
                    key: tag(1, &id),
                });
            }
        }

        // Likes (the latest state per post; an unlike is inactive).
        {
            let mut st = self.conn.prepare_cached(
                "SELECT l.target, m.ts, t.author
                 FROM likes l
                 JOIN messages m ON m.author = l.author AND m.seq = l.seq
                 LEFT JOIN posts t ON t.id = l.target
                 WHERE l.author = ?1 AND l.active = 1",
            )?;
            let mut rows = st.query([f])?;
            while let Some(r) = rows.next()? {
                let target: Vec<u8> = r.get(0)?;
                let ts: i64 = r.get(1)?;
                let author: Option<Vec<u8>> = r.get(2)?;
                if author.as_deref() == Some(f) {
                    continue;
                }
                acts.push(Act {
                    kind: KarmaKind::Like,
                    ts,
                    key: tag(2, &target),
                });
            }
        }

        // Friends: both have followed each other at some point.
        {
            let mut st = self.conn.prepare_cached(
                "SELECT a.target, MAX(a.ts, b.ts)
                 FROM karma_firsts a
                 JOIN karma_firsts b ON b.feed = a.target AND b.kind = ?2 AND b.target = a.feed
                 WHERE a.feed = ?1 AND a.kind = ?2 AND a.target != ?1",
            )?;
            let mut rows = st.query(params![f, FIRST_FOLLOW])?;
            while let Some(r) = rows.next()? {
                let other: Vec<u8> = r.get(0)?;
                acts.push(Act {
                    kind: KarmaKind::Friend,
                    ts: r.get(1)?,
                    key: tag(3, &other),
                });
            }
            // account: people who joined through one of my invites (their
            // first `Joined` names me and a nonce I published) and are my
            // friends.
            let mut st = self.conn.prepare_cached(
                "SELECT j.feed, MAX(j.ts, a.ts, b.ts)
                 FROM karma_firsts j
                 JOIN karma_firsts i ON i.feed = ?1 AND i.kind = ?3
                      AND i.target = substr(j.target, 33, 16)
                 JOIN karma_firsts a ON a.feed = ?1 AND a.kind = ?4 AND a.target = j.feed
                 JOIN karma_firsts b ON b.feed = j.feed AND b.kind = ?4 AND b.target = ?1
                 WHERE j.kind = ?2 AND substr(j.target, 1, 32) = ?1 AND j.feed != ?1
                   AND j.seq = (SELECT MIN(seq) FROM karma_firsts f
                                WHERE f.feed = j.feed AND f.kind = ?2)",
            )?;
            let mut rows = st.query(params![f, FIRST_JOINED, FIRST_INVITE, FIRST_FOLLOW])?;
            while let Some(r) = rows.next()? {
                let other: Vec<u8> = r.get(0)?;
                acts.push(Act {
                    kind: KarmaKind::InvitedFriend,
                    ts: r.get(1)?,
                    key: tag(5, &other),
                });
            }
            drop(rows);

            let mut st = self.conn.prepare_cached(
                "SELECT kind, ts FROM karma_firsts WHERE feed = ?1 AND kind IN (?2, ?3)",
            )?;
            let mut rows = st.query(params![f, FIRST_NAME, FIRST_PHOTO])?;
            while let Some(r) = rows.next()? {
                let kind: i64 = r.get(0)?;
                acts.push(Act {
                    kind: if kind == FIRST_NAME {
                        KarmaKind::Name
                    } else {
                        KarmaKind::ProfilePhoto
                    },
                    ts: r.get(1)?,
                    key: tag(4, &[kind as u8]),
                });
            }
        }

        // Received on my live posts from everyone else.
        let mut received = Vec::new();
        for (kind, sql) in [
            (
                KarmaKind::LikeReceived,
                "SELECT l.author, l.target, m.ts
                 FROM posts p
                 JOIN likes l ON l.target = p.id AND l.active = 1
                 JOIN messages m ON m.author = l.author AND m.seq = l.seq
                 WHERE p.author = ?1 AND p.deleted = 0 AND l.author != ?1",
            ),
            (
                KarmaKind::ReplyReceived,
                "SELECT c.author, c.reply_to, c.ts
                 FROM posts p
                 JOIN posts c ON c.reply_to = p.id
                 WHERE p.author = ?1 AND p.deleted = 0 AND c.deleted = 0 AND c.author != ?1",
            ),
            (
                KarmaKind::ShareReceived,
                "SELECT c.author, c.quote, c.ts
                 FROM posts p
                 JOIN posts c ON c.quote = p.id
                 WHERE p.author = ?1 AND p.deleted = 0 AND c.deleted = 0 AND c.author != ?1
                   AND c.reply_to IS NULL",
            ),
            (
                KarmaKind::ShareReceived,
                "SELECT r.author, r.target, m.ts
                 FROM posts p
                 JOIN reposts r ON r.target = p.id AND r.active = 1
                 JOIN messages m ON m.id = r.id
                 WHERE p.author = ?1 AND p.deleted = 0 AND r.author != ?1",
            ),
        ] {
            let mut st = self.conn.prepare_cached(sql)?;
            let rows = st.query_map([f], |r| {
                Ok(Received {
                    kind,
                    actor: col_pk(r, 0)?,
                    post: col_hash(r, 1)?,
                    ts: r.get(2)?,
                })
            })?;
            for r in rows {
                received.push(r?);
            }
        }
        Ok((acts, received))
    }

    /// `feed`'s karma as of `now_ms` (which decides "today").
    pub fn karma(&self, feed: &PublicKey, now_ms: i64) -> Result<Karma> {
        let (acts, received) = self.karma_inputs(feed)?;
        let k = score(acts, received, now_ms);
        let changes = self.conn.total_changes();
        let mut c = self.karma_cache.lock().unwrap_or_else(|e| e.into_inner());
        if c.changes != changes {
            c.totals.clear();
            c.changes = changes;
        }
        c.totals.insert(*feed, k.total);
        Ok(k)
    }

    /// Totals of several feeds (lists, timelines), cached until the store
    /// changes. At most [`MAX_BATCH`] feeds; duplicates are fine.
    pub fn karma_totals(&self, feeds: &[PublicKey]) -> Result<Vec<u64>> {
        let feeds = &feeds[..feeds.len().min(MAX_BATCH)];
        let mut out = Vec::with_capacity(feeds.len());
        for f in feeds {
            out.push(self.karma_total(f)?);
        }
        Ok(out)
    }

    fn karma_total(&self, feed: &PublicKey) -> Result<u64> {
        let changes = self.conn.total_changes();
        {
            let mut c = self.karma_cache.lock().unwrap_or_else(|e| e.into_inner());
            if c.changes != changes {
                c.totals.clear();
                c.changes = changes;
            } else if let Some(t) = c.totals.get(feed) {
                return Ok(*t);
            }
        }
        // "Today" does not affect the total.
        Ok(self.karma(feed, 0)?.total)
    }

    /// My total if it changed since the last call (old, new). The first call
    /// only remembers the total.
    pub fn my_karma_change(&self) -> Result<Option<(u64, u64)>> {
        let now = self.karma_total(&self.my_pk)?;
        let mut c = self.karma_cache.lock().unwrap_or_else(|e| e.into_inner());
        let prev = c.mine.replace(now);
        Ok(prev.filter(|p| *p != now).map(|p| (p, now)))
    }
}

#[cfg(test)]
#[path = "karma_tests.rs"]
mod tests;
