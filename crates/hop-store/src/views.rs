//! Read-side queries used to build UI views.

use std::collections::{HashMap, HashSet};

use hop_proto::{Hash, ImageMeta, MsgId, PublicKey};
use rusqlite::{OptionalExtension, Row, params};

use crate::{
    ConversationRow, DmRow, NotifKind, NotificationRow, PostRow, PostStats, ProfileRow, Result,
    Store, TimelineItem, col_hash, col_opt_hash, col_pk,
};

const POST_COLS: &str = "id, author, seq, ts, sort_ts, text, reply_to, root, quote, deleted";

// ---- profile (#97): "Popular with your friends" ----------------------------

/// How far back "popular with your friends" looks.
pub const POPULAR_WINDOW_MS: i64 = 7 * 24 * 60 * 60 * 1000;
/// An engagement's weight halves every day it ages.
pub const POPULAR_HALF_LIFE_MS: i64 = 24 * 60 * 60 * 1000;
/// How long one running order lasts before close scores are dealt again.
pub const POPULAR_ROTATE_MS: i64 = 15 * 60 * 1000;
/// How long a post stays put away after it has been shown.
pub const POPULAR_FORGET_MS: i64 = 24 * 60 * 60 * 1000;
/// A friend of a friend's like counts for less than a friend's.
const POPULAR_WIDER_WEIGHT: f64 = 0.5;
/// Scores inside one step of each other count as tied. One step is a sixth of
/// a doubling, so a post needs a clear lead, not a rounding win, to stay top.
const POPULAR_TIER_STEP: f64 = 0.1155; // ln(2) / 6

/// Who liked or reposted a post, and when, with each engagement's weight.
#[derive(Clone, Default)]
struct Engagement {
    /// (who, when, weight, reposted rather than liked).
    by: Vec<(PublicKey, i64, f64, bool)>,
}

impl Engagement {
    fn add(&mut self, who: PublicKey, ts: i64, weight: f64, repost: bool) {
        if let Some(e) = self.by.iter_mut().find(|e| e.0 == who && e.3 == repost) {
            e.1 = e.1.max(ts);
            e.2 = e.2.max(weight);
        } else {
            self.by.push((who, ts, weight, repost));
        }
    }

    /// One person counts once, at whichever of their touches is most recent.
    fn score(&self, now: i64) -> f64 {
        let mut best: HashMap<PublicKey, (i64, f64)> = HashMap::new();
        for (who, ts, weight, _) in &self.by {
            let slot = best.entry(*who).or_insert((*ts, *weight));
            if *ts > slot.0 {
                *slot = (*ts, *weight);
            }
        }
        best.values()
            .map(|(ts, w)| w * 0.5f64.powf((now - ts).max(0) as f64 / POPULAR_HALF_LIFE_MS as f64))
            .sum()
    }

    fn who(&self, repost: bool) -> Vec<PublicKey> {
        let mut out = Vec::new();
        for (who, _, _, r) in &self.by {
            if *r == repost && !out.contains(who) {
                out.push(*who);
            }
        }
        out
    }
}

/// Has this post already been put in front of me? A post shown in an earlier
/// running order is put away; one shown in the order on screen stays, so a
/// quiet reload does not swap the page under the reader. A deliberate refresh
/// (`advance`) puts the order on screen away too, which is what moves it on.
/// Anything shown longer ago than [`POPULAR_FORGET_MS`] comes back.
fn put_away(seen: Option<&(i64, i64)>, now: i64, bucket: i64, advance: bool) -> bool {
    let Some((shown_in, at)) = seen else {
        return false;
    };
    if now - at > POPULAR_FORGET_MS {
        return false;
    }
    if advance {
        *shown_in <= bucket
    } else {
        *shown_in < bucket
    }
}

/// Scores within one step share a tier, and a tier is dealt by the running order.
fn tier(score: f64) -> i64 {
    if score <= 0.0 {
        return i64::MIN;
    }
    (score.ln() / POPULAR_TIER_STEP).floor() as i64
}

/// A post's place in the running order `bucket`: stable inside one bucket,
/// different in the next.
fn rotation_key(id: &MsgId, bucket: i64) -> u64 {
    let mut h = 0xcbf2_9ce4_8422_2325u64 ^ (bucket as u64);
    for b in id.0.iter() {
        h ^= *b as u64;
        h = h.wrapping_mul(0x0000_0001_0000_01b3);
    }
    h
}

fn post_from_row(r: &Row) -> rusqlite::Result<PostRow> {
    Ok(PostRow {
        id: col_hash(r, 0)?,
        author: col_pk(r, 1)?,
        seq: r.get::<_, i64>(2)? as u64,
        ts: r.get(3)?,
        sort_ts: r.get(4)?,
        text: r.get(5)?,
        reply_to: col_opt_hash(r, 6)?,
        root: col_opt_hash(r, 7)?,
        quote: col_opt_hash(r, 8)?,
        deleted: r.get::<_, i64>(9)? != 0,
    })
}

/// Escapes `%`, `_` and `\` for a LIKE pattern with `ESCAPE '\'`.
fn like_pattern(q: &str) -> String {
    let mut s = String::with_capacity(q.len() + 2);
    s.push('%');
    for c in q.chars().take(200) {
        if matches!(c, '%' | '_' | '\\') {
            s.push('\\');
        }
        s.push(c);
    }
    s.push('%');
    s
}

fn lim(limit: u32, max: u32) -> i64 {
    limit.min(max) as i64
}

impl Store {
    pub fn post(&self, id: &MsgId) -> Result<Option<PostRow>> {
        let mut st = self
            .conn
            .prepare_cached(&format!("SELECT {POST_COLS} FROM posts WHERE id = ?1"))?;
        Ok(st.query_row([&id.0[..]], post_from_row).optional()?)
    }

    pub fn post_stats(&self, id: &MsgId) -> Result<PostStats> {
        let i = &id.0[..];
        let count = |sql: &str| -> Result<u32> {
            Ok(self.conn.query_row(sql, [i], |r| r.get::<_, i64>(0))? as u32)
        };
        let reply_count = count("SELECT COUNT(*) FROM posts WHERE reply_to = ?1 AND deleted = 0")?;
        let like_count = count("SELECT COUNT(*) FROM likes WHERE target = ?1 AND active = 1")?;
        let repost_count =
            count("SELECT COUNT(DISTINCT author) FROM reposts WHERE target = ?1 AND active = 1")?;
        let liked_by_me = self
            .conn
            .query_row(
                "SELECT active FROM likes WHERE target = ?1 AND author = ?2",
                params![i, &self.my_pk.0[..]],
                |r| r.get::<_, i64>(0),
            )
            .optional()?
            == Some(1);
        let reposted_by_me = self.my_repost_of(id)?.is_some();
        Ok(PostStats {
            reply_count,
            like_count,
            repost_count,
            liked_by_me,
            reposted_by_me,
        })
    }

    /// My active repost of `target`, if any (to undo it).
    pub fn my_repost_of(&self, target: &MsgId) -> Result<Option<MsgId>> {
        Ok(self
            .conn
            .query_row(
                "SELECT id FROM reposts WHERE target = ?1 AND author = ?2 AND active = 1 LIMIT 1",
                params![&target.0[..], &self.my_pk.0[..]],
                |r| col_hash(r, 0),
            )
            .optional()?)
    }

    /// Posts (and optionally reposts) by `authors`, newest first. Each post
    /// appears once, at its newest appearance.
    pub fn timeline(
        &mut self,
        authors: &[PublicKey],
        include_reposts: bool,
        limit: u32,
        before: Option<i64>,
    ) -> Result<Vec<TimelineItem>> {
        let before = before.unwrap_or(i64::MAX);
        let limit = lim(limit, 500);
        let tx = self.conn.transaction()?;
        tx.execute("DELETE FROM temp.scope", [])?;
        {
            let mut st =
                tx.prepare_cached("INSERT OR IGNORE INTO temp.scope (feed) VALUES (?1)")?;
            for f in authors {
                st.execute([&f.0[..]])?;
            }
        }
        let mut items = Vec::new();
        {
            let mut st = tx.prepare_cached(
                "SELECT p.id, p.sort_ts FROM posts p JOIN temp.scope s ON s.feed = p.author
                 WHERE p.sort_ts < ?1 AND p.archived = 0 ORDER BY p.sort_ts DESC LIMIT ?2",
            )?;
            let rows = st.query_map(params![before, limit], |r| {
                Ok(TimelineItem {
                    post: col_hash(r, 0)?,
                    reposted_by: None,
                    sort_ts: r.get(1)?,
                })
            })?;
            for r in rows {
                items.push(r?);
            }
        }
        if include_reposts {
            let mut st = tx.prepare_cached(
                "SELECT r.target, r.author, r.sort_ts FROM reposts r
                 JOIN temp.scope s ON s.feed = r.author
                 JOIN posts p ON p.id = r.target
                 WHERE r.active = 1 AND p.archived = 0 AND r.sort_ts < ?1
                 ORDER BY r.sort_ts DESC LIMIT ?2",
            )?;
            let rows = st.query_map(params![before, limit], |r| {
                Ok(TimelineItem {
                    post: col_hash(r, 0)?,
                    reposted_by: Some(col_pk(r, 1)?),
                    sort_ts: r.get(2)?,
                })
            })?;
            for r in rows {
                items.push(r?);
            }
        }
        tx.execute("DELETE FROM temp.scope", [])?;
        tx.commit()?;
        items.sort_by(|a, b| b.sort_ts.cmp(&a.sort_ts).then(b.post.cmp(&a.post)));
        let mut seen = HashSet::new();
        items.retain(|i| seen.insert(i.post));
        items.truncate(limit as usize);
        Ok(items)
    }

    /// Posts by `feed`: top-level only (`replies = false`) or replies only.
    pub fn posts_by(
        &self,
        feed: &PublicKey,
        replies: bool,
        limit: u32,
        before: Option<i64>,
    ) -> Result<Vec<PostRow>> {
        let cond = if replies {
            "reply_to IS NOT NULL"
        } else {
            "reply_to IS NULL"
        };
        let mut st = self.conn.prepare_cached(&format!(
            "SELECT {POST_COLS} FROM posts WHERE author = ?1 AND sort_ts < ?2 AND {cond}
             AND archived = 0 ORDER BY sort_ts DESC LIMIT ?3"
        ))?;
        let rows = st.query_map(
            params![&feed.0[..], before.unwrap_or(i64::MAX), lim(limit, 500)],
            post_from_row,
        )?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// The album the author put photo `id` in ("" for none).
    pub fn post_album(&self, id: &MsgId) -> Result<String> {
        Ok(self
            .conn
            .query_row("SELECT album FROM posts WHERE id = ?1", [&id.0[..]], |r| {
                r.get::<_, String>(0)
            })
            .optional()?
            .unwrap_or_default())
    }

    /// The album `feed` chose for others to see first, if it still exists
    /// (some live, un-archived photo of theirs carries the name).
    pub fn default_album(&self, feed: &PublicKey) -> Result<Option<String>> {
        Ok(self
            .conn
            .query_row(
                "SELECT d.album FROM default_albums d
                 WHERE d.feed = ?1 AND d.album <> '' AND EXISTS (
                    SELECT 1 FROM posts p WHERE p.author = d.feed
                    AND (p.photo = 1 OR EXISTS (SELECT 1 FROM post_images i WHERE i.post = p.id))
                    AND p.album = d.album AND p.deleted = 0 AND p.archived = 0)",
                [&feed.0[..]],
                |r| r.get::<_, String>(0),
            )
            .optional()?)
    }

    /// The media grid layout `feed` chose for others (an app-defined code),
    /// if they published one.
    pub fn profile_grid(&self, feed: &PublicKey) -> Result<Option<u8>> {
        Ok(self
            .conn
            .query_row(
                "SELECT style FROM profile_grids WHERE feed = ?1",
                [&feed.0[..]],
                |r| r.get::<_, i64>(0),
            )
            .optional()?
            .and_then(|s| u8::try_from(s).ok()))
    }

    /// `feed`'s albums with their photo counts, the one with the newest photo
    /// first. Archived and deleted photos don't count.
    pub fn photo_albums(&self, feed: &PublicKey, limit: u32) -> Result<Vec<(String, u32)>> {
        let mut st = self.conn.prepare_cached(
            "SELECT album, COUNT(*) FROM posts
             WHERE author = ?1 AND (photo = 1 OR EXISTS (SELECT 1 FROM post_images i WHERE i.post = posts.id)) AND album <> '' AND deleted = 0 AND archived = 0
             GROUP BY album ORDER BY MAX(sort_ts) DESC, album ASC LIMIT ?2",
        )?;
        let rows = st.query_map(params![&feed.0[..], lim(limit, 200)], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?.max(0) as u32))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// `feed`'s photos in `album`, newest first.
    pub fn album_posts(
        &self,
        feed: &PublicKey,
        album: &str,
        limit: u32,
        before: Option<i64>,
    ) -> Result<Vec<PostRow>> {
        let mut st = self.conn.prepare_cached(&format!(
            "SELECT {POST_COLS} FROM posts
             WHERE author = ?1 AND (photo = 1 OR EXISTS (SELECT 1 FROM post_images i WHERE i.post = posts.id)) AND album = ?2 AND deleted = 0 AND archived = 0
               AND sort_ts < ?3
             ORDER BY sort_ts DESC LIMIT ?4"
        ))?;
        let rows = st.query_map(
            params![
                &feed.0[..],
                album,
                before.unwrap_or(i64::MAX),
                lim(limit, 500)
            ],
            post_from_row,
        )?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// My photos (live, not archived) in `album`, every one, for renaming or removing it.
    pub fn album_post_ids(&self, feed: &PublicKey, album: &str) -> Result<Vec<MsgId>> {
        let mut st = self.conn.prepare_cached(
            "SELECT id FROM posts WHERE author = ?1 AND (photo = 1 OR EXISTS (SELECT 1 FROM post_images i WHERE i.post = posts.id)) AND album = ?2 AND deleted = 0",
        )?;
        let rows = st.query_map(params![&feed.0[..], album], |r| col_hash(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Whether post `id` carries media: shared as a photo, or a post with
    /// pictures. Albums hold either (#40).
    pub fn post_has_media(&self, id: &MsgId) -> Result<bool> {
        Ok(self.conn.query_row(
            "SELECT EXISTS (SELECT 1 FROM posts WHERE id = ?1 AND photo = 1)
                 OR EXISTS (SELECT 1 FROM post_images WHERE post = ?1)",
            [&id.0[..]],
            |r| r.get::<_, i64>(0),
        )? != 0)
    }

    /// Whether the author marked post `id` as a photo.
    pub fn post_is_photo(&self, id: &MsgId) -> Result<bool> {
        Ok(self
            .conn
            .query_row("SELECT photo FROM posts WHERE id = ?1", [&id.0[..]], |r| {
                r.get::<_, i64>(0)
            })
            .optional()?
            == Some(1))
    }

    /// Whether the author shared photo `id` quietly (profile only, not home timelines).
    pub fn post_is_quiet(&self, id: &MsgId) -> Result<bool> {
        Ok(self
            .conn
            .query_row("SELECT quiet FROM posts WHERE id = ?1", [&id.0[..]], |r| {
                r.get::<_, i64>(0)
            })
            .optional()?
            == Some(1))
    }

    /// Whether the author has archived post `id` (false for an unknown post).
    pub fn post_archived(&self, id: &MsgId) -> Result<bool> {
        Ok(self
            .conn
            .query_row(
                "SELECT archived FROM posts WHERE id = ?1",
                [&id.0[..]],
                |r| r.get::<_, i64>(0),
            )
            .optional()?
            == Some(1))
    }

    /// Top-level posts by `feed` that their author archived, newest first (the
    /// author's own "archived" list; everything else hides them).
    pub fn archived_posts(
        &self,
        feed: &PublicKey,
        limit: u32,
        before: Option<i64>,
    ) -> Result<Vec<PostRow>> {
        let mut st = self.conn.prepare_cached(&format!(
            "SELECT {POST_COLS} FROM posts
             WHERE author = ?1 AND sort_ts < ?2 AND archived = 1 AND deleted = 0
             ORDER BY sort_ts DESC LIMIT ?3"
        ))?;
        let rows = st.query_map(
            params![&feed.0[..], before.unwrap_or(i64::MAX), lim(limit, 500)],
            post_from_row,
        )?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Posts liked by `feed` (that we hold), newest like first.
    pub fn likes_by(
        &self,
        feed: &PublicKey,
        limit: u32,
        before: Option<i64>,
    ) -> Result<Vec<PostRow>> {
        // The like's time stands in for sort_ts: it is this list's paging cursor.
        let mut st = self.conn.prepare_cached(
            "SELECT p.id, p.author, p.seq, p.ts, l.ts, p.text, p.reply_to, p.root, p.quote, p.deleted
             FROM likes l JOIN posts p ON p.id = l.target
             WHERE l.author = ?1 AND l.active = 1 AND p.archived = 0 AND l.ts < ?2
             ORDER BY l.ts DESC LIMIT ?3",
        )?;
        let rows = st.query_map(
            params![&feed.0[..], before.unwrap_or(i64::MAX), lim(limit, 500)],
            post_from_row,
        )?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// profile (#97): who engaged with each post `people` touched since `since`,
    /// each engagement carrying `weight` (less for a friend of a friend).
    fn gather_popular(
        &self,
        by: &mut HashMap<MsgId, Engagement>,
        people: &[PublicKey],
        since: i64,
        weight: f64,
    ) -> Result<()> {
        let mut likes = self.conn.prepare_cached(
            "SELECT target, ts FROM likes WHERE author = ?1 AND active = 1 AND ts >= ?2",
        )?;
        let mut reposts = self.conn.prepare_cached(
            "SELECT target, sort_ts FROM reposts WHERE author = ?1 AND active = 1 AND sort_ts >= ?2",
        )?;
        for f in people {
            for (st, repost) in [(&mut likes, false), (&mut reposts, true)] {
                let rows = st.query_map(params![&f.0[..], since], |r| {
                    Ok((col_hash(r, 0)?, r.get::<_, i64>(1)?))
                })?;
                for row in rows {
                    let (target, ts) = row?;
                    by.entry(target).or_default().add(*f, ts, weight, repost);
                }
            }
        }
        Ok(())
    }

    /// The posts behind [`Engagement`] that I may be shown: not mine, not a
    /// reply, not deleted or archived, and not one I liked or reposted myself.
    fn resolve_popular(
        &self,
        by: &HashMap<MsgId, Engagement>,
        me: &PublicKey,
        mine: &HashSet<MsgId>,
    ) -> Result<Vec<(PostRow, Engagement)>> {
        let mut post = self.conn.prepare_cached(&format!(
            "SELECT {POST_COLS} FROM posts WHERE id = ?1 AND deleted = 0 AND archived = 0
               AND reply_to IS NULL AND author <> ?2"
        ))?;
        let mut out = Vec::new();
        for (id, e) in by {
            if mine.contains(id) {
                continue;
            }
            if let Some(row) = post
                .query_row(params![&id.0[..], &me.0[..]], post_from_row)
                .optional()?
            {
                out.push((row, e.clone()));
            }
        }
        Ok(out)
    }

    /// Posts I have already liked or reposted: I have seen those.
    fn my_engagements(&self, me: &PublicKey) -> Result<HashSet<MsgId>> {
        let mut out = HashSet::new();
        for sql in [
            "SELECT target FROM likes WHERE author = ?1 AND active = 1",
            "SELECT target FROM reposts WHERE author = ?1 AND active = 1",
        ] {
            let mut st = self.conn.prepare_cached(sql)?;
            let rows = st.query_map([&me.0[..]], |r| col_hash(r, 0))?;
            for r in rows {
                out.insert(r?);
            }
        }
        Ok(out)
    }

    /// What this node has already put in front of me: the running order it was
    /// last shown in, and when.
    fn popular_seen(&self) -> Result<HashMap<MsgId, (i64, i64)>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT post, bucket, at FROM popular_seen")?;
        let rows = st.query_map([], |r| {
            Ok((col_hash(r, 0)?, (r.get::<_, i64>(1)?, r.get::<_, i64>(2)?)))
        })?;
        let mut out = HashMap::new();
        for r in rows {
            let (id, v) = r?;
            out.insert(id, v);
        }
        Ok(out)
    }

    /// Records what was just shown, so the next running order moves past it.
    fn mark_popular_seen(&self, ids: &[MsgId], now: i64, bucket: i64) -> Result<()> {
        let mut st = self.conn.prepare_cached(
            "INSERT INTO popular_seen (post, shows, bucket, at) VALUES (?1, 1, ?2, ?3)
             ON CONFLICT(post) DO UPDATE SET shows = shows + 1, bucket = ?2, at = ?3",
        )?;
        for id in ids {
            st.execute(params![&id.0[..], bucket, now])?;
        }
        Ok(())
    }

    /// profile (#97): posts my friends liked or reposted lately, best first.
    ///
    /// An engagement's weight halves every [`POPULAR_HALF_LIFE_MS`], so what
    /// friends touched today leads what they touched on Monday; posts already
    /// put in front of me step aside for a day; and posts whose scores are
    /// close are dealt in an order that turns over every [`POPULAR_ROTATE_MS`].
    /// With `friends` quiet, `wider` (friends of friends) joins in at a lower
    /// weight. Not my own posts, not replies, not deleted or archived ones, and
    /// nothing I liked or reposted myself.
    ///
    /// `advance` marks a deliberate refresh: it steps past what is on screen.
    /// A quiet reload leaves the page as it is.
    ///
    /// Everything that moves comes in through `now`, so a fixed clock and a
    /// fixed store give one fixed answer.
    pub fn popular_with(
        &self,
        me: &PublicKey,
        friends: &[PublicKey],
        wider: &[PublicKey],
        now: i64,
        limit: usize,
        advance: bool,
    ) -> Result<Vec<PopularRow>> {
        let since = now - POPULAR_WINDOW_MS;
        let mine = self.my_engagements(me)?;
        let mut by: HashMap<MsgId, Engagement> = HashMap::new();
        self.gather_popular(&mut by, friends, since, 1.0)?;
        let mut rows = self.resolve_popular(&by, me, &mine)?;
        // Friends have been quiet: widen to friends of friends, who count for less.
        if rows.len() < limit && !wider.is_empty() {
            self.gather_popular(&mut by, wider, since, POPULAR_WIDER_WEIGHT)?;
            rows = self.resolve_popular(&by, me, &mine)?;
        }
        let bucket = now.div_euclid(POPULAR_ROTATE_MS);
        let seen = self.popular_seen()?;
        // Fresh posts lead; ones already shown wait behind them, longest first,
        // so the list still fills when there is nothing new left to show.
        let mut fresh: Vec<(i64, u64, PostRow, Engagement)> = Vec::new();
        let mut held: Vec<(i64, PostRow, Engagement)> = Vec::new();
        for (row, e) in rows {
            let s = seen.get(&row.id);
            if put_away(s, now, bucket, advance) {
                held.push((s.map(|v| v.1).unwrap_or(0), row, e));
            } else {
                fresh.push((tier(e.score(now)), rotation_key(&row.id, bucket), row, e));
            }
        }
        // Best tier first; posts of one tier are dealt by the running order.
        fresh.sort_by(|a, b| {
            b.0.cmp(&a.0)
                .then(a.1.cmp(&b.1))
                .then(a.2.id.0.cmp(&b.2.id.0))
        });
        held.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.id.0.cmp(&b.1.id.0)));
        let mut out: Vec<(PostRow, Engagement)> = fresh
            .into_iter()
            .map(|(_, _, post, e)| (post, e))
            .chain(held.into_iter().map(|(_, post, e)| (post, e)))
            .collect();
        out.truncate(limit);
        let shown: Vec<MsgId> = out.iter().map(|s| s.0.id).collect();
        self.mark_popular_seen(&shown, now, bucket)?;
        Ok(out
            .into_iter()
            .map(|(post, e)| PopularRow {
                liked_by: e.who(false),
                reposted_by: e.who(true),
                post,
            })
            .collect())
    }

    /// Images attached to post `id`, in order.
    pub fn post_images(&self, id: &MsgId) -> Result<Vec<ImageMeta>> {
        let mut st = self.conn.prepare_cached(
            "SELECT hash, size, width, height, mime, preview FROM post_images
             WHERE post = ?1 ORDER BY idx",
        )?;
        let rows = st.query_map([&id.0[..]], |r| {
            let hash: Vec<u8> = r.get(0)?;
            Ok(ImageMeta {
                hash: hash.try_into().map_err(|_| crate::bad_blob("hash"))?,
                size: r.get::<_, i64>(1)? as u32,
                width: r.get::<_, i64>(2)? as u16,
                height: r.get::<_, i64>(3)? as u16,
                mime: r.get::<_, i64>(4)? as u8,
                preview: r.get(5)?,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Size of an image known from some post I hold (to bound a fetch).
    pub fn image_size(&self, hash: &[u8; 32]) -> Result<Option<u32>> {
        Ok(self
            .conn
            .query_row(
                "SELECT size FROM post_images WHERE hash = ?1 LIMIT 1",
                [&hash[..]],
                |r| r.get::<_, i64>(0),
            )
            .optional()?
            .map(|v| v as u32))
    }

    /// Authors of the posts that carry image `hash` (where to fetch it from).
    pub fn image_authors(&self, hash: &[u8; 32]) -> Result<Vec<PublicKey>> {
        let mut st = self.conn.prepare_cached(
            "SELECT DISTINCT p.author FROM post_images i JOIN posts p ON p.id = i.post
             WHERE i.hash = ?1 LIMIT 8",
        )?;
        let rows = st.query_map([&hash[..]], |r| col_pk(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Recent image hashes posted by `authors` (newest first), for re-queuing
    /// downloads after a restart.
    pub fn recent_images_by(
        &mut self,
        authors: &[PublicKey],
        limit: u32,
    ) -> Result<Vec<([u8; 32], u32, PublicKey)>> {
        let tx = self.conn.transaction()?;
        tx.execute("DELETE FROM temp.scope", [])?;
        {
            let mut st =
                tx.prepare_cached("INSERT OR IGNORE INTO temp.scope (feed) VALUES (?1)")?;
            for f in authors {
                st.execute([&f.0[..]])?;
            }
        }
        let out = {
            let mut st = tx.prepare_cached(
                "SELECT i.hash, i.size, p.author FROM post_images i
                 JOIN posts p ON p.id = i.post JOIN temp.scope s ON s.feed = p.author
                 WHERE p.deleted = 0 ORDER BY p.sort_ts DESC LIMIT ?1",
            )?;
            let rows = st.query_map([lim(limit, 10_000)], |r| {
                let h: Vec<u8> = r.get(0)?;
                Ok((
                    h.try_into().map_err(|_| crate::bad_blob("hash"))?,
                    r.get::<_, i64>(1)? as u32,
                    col_pk(r, 2)?,
                ))
            })?;
            rows.collect::<rusqlite::Result<Vec<_>>>()?
        };
        tx.execute("DELETE FROM temp.scope", [])?;
        tx.commit()?;
        Ok(out)
    }

    /// Image hashes of my own posts (pinned in the blob store).
    pub fn my_image_hashes(&self) -> Result<Vec<[u8; 32]>> {
        let mut st = self.conn.prepare_cached(
            "SELECT DISTINCT i.hash FROM post_images i JOIN posts p ON p.id = i.post
             WHERE p.author = ?1",
        )?;
        let rows = st.query_map([&self.my_pk.0[..]], |r| {
            let h: Vec<u8> = r.get(0)?;
            h.try_into().map_err(|_| crate::bad_blob("hash"))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Direct, non-deleted replies to `id`: (author, sort_ts), newest first.
    pub fn reply_authors(&self, id: &MsgId, limit: u32) -> Result<Vec<(PublicKey, i64)>> {
        let mut st = self.conn.prepare_cached(
            "SELECT author, sort_ts FROM posts WHERE reply_to = ?1 AND deleted = 0
             ORDER BY sort_ts DESC, ts DESC LIMIT ?2",
        )?;
        let rows = st.query_map(params![&id.0[..], lim(limit, 10_000)], |r| {
            Ok((col_pk(r, 0)?, r.get(1)?))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Approximate on-disk size of the database.
    pub fn db_bytes(&self) -> Result<u64> {
        let pages: i64 = self.conn.query_row("PRAGMA page_count", [], |r| r.get(0))?;
        let size: i64 = self.conn.query_row("PRAGMA page_size", [], |r| r.get(0))?;
        Ok((pages.max(0) as u64) * (size.max(0) as u64))
    }

    /// Direct replies to `id`, oldest first.
    pub fn replies_to(&self, id: &MsgId, limit: u32) -> Result<Vec<PostRow>> {
        let mut st = self.conn.prepare_cached(&format!(
            "SELECT {POST_COLS} FROM posts WHERE reply_to = ?1 ORDER BY sort_ts ASC LIMIT ?2"
        ))?;
        let rows = st.query_map(params![&id.0[..], lim(limit, 1000)], post_from_row)?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn profile(&self, feed: &PublicKey) -> Result<ProfileRow> {
        let f = &feed.0[..];
        type P = (Option<String>, Option<String>, i64, Option<Vec<u8>>);
        let p: Option<P> = self
            .conn
            .query_row(
                "SELECT display_name, bio, is_pub, avatar FROM profiles WHERE feed = ?1",
                [f],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()?;
        let count = |sql: &str| -> Result<u32> {
            Ok(self.conn.query_row(sql, [f], |r| r.get::<_, i64>(0))? as u32)
        };
        let following_count =
            count("SELECT COUNT(*) FROM follows WHERE author = ?1 AND state = 1")?;
        let followers_count = count("SELECT COUNT(*) FROM follows WHERE feed = ?1 AND state = 1")?;
        let posts_count =
            count("SELECT COUNT(*) FROM posts WHERE author = ?1 AND deleted = 0 AND archived = 0")?;
        let photos_count = count(
            "SELECT COUNT(*) FROM posts WHERE author = ?1 AND deleted = 0 AND archived = 0 AND (photo = 1 OR EXISTS (SELECT 1 FROM post_images i WHERE i.post = posts.id))",
        )?;
        let (display_name, bio, is_pub, avatar) = p.unwrap_or((None, None, 0, None));
        Ok(ProfileRow {
            display_name,
            bio,
            is_pub: is_pub != 0,
            avatar,
            following_count,
            followers_count,
            posts_count,
            photos_count,
        })
    }

    /// Held feeds whose display name, handle or generated name matches `q`.
    pub fn search_people(&self, q: &str, limit: u32) -> Result<Vec<PublicKey>> {
        let pat = like_pattern(q.trim().trim_start_matches('@'));
        let mut st = self.conn.prepare_cached(
            "SELECT f.feed FROM feeds f LEFT JOIN profiles p ON p.feed = f.feed
             WHERE f.handle LIKE ?1 ESCAPE '\\' OR f.gen_name LIKE ?1 ESCAPE '\\'
                OR p.display_name LIKE ?1 ESCAPE '\\'
             LIMIT ?2",
        )?;
        let rows = st.query_map(params![pat, lim(limit, 200)], |r| col_pk(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn search_posts(&self, q: &str, limit: u32) -> Result<Vec<PostRow>> {
        let pat = like_pattern(q.trim());
        let mut st = self.conn.prepare_cached(&format!(
            "SELECT {POST_COLS} FROM posts WHERE deleted = 0 AND archived = 0 AND text LIKE ?1 ESCAPE '\\'
             ORDER BY sort_ts DESC LIMIT ?2"
        ))?;
        let rows = st.query_map(params![pat, lim(limit, 200)], post_from_row)?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn notifications(&self, limit: u32) -> Result<Vec<NotificationRow>> {
        let mut st = self.conn.prepare_cached(
            "SELECT id, kind, actor, post, ts, read FROM notifications
             ORDER BY ts DESC, id DESC LIMIT ?1",
        )?;
        let rows = st.query_map([lim(limit, 500)], |r| {
            let post: Vec<u8> = r.get(3)?;
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, i64>(1)?,
                col_pk(r, 2)?,
                post,
                r.get::<_, i64>(4)?,
                r.get::<_, i64>(5)? != 0,
            ))
        })?;
        let mut out = Vec::new();
        for row in rows {
            let (id, kind, actor, post, ts, read) = row?;
            let Some(kind) = NotifKind::from_i64(kind) else {
                continue;
            };
            out.push(NotificationRow {
                id,
                kind,
                actor,
                post: <[u8; 32]>::try_from(post).ok().map(Hash),
                ts,
                read,
            });
        }
        Ok(out)
    }

    pub fn unread_notifications(&self) -> Result<u32> {
        Ok(self.conn.query_row(
            "SELECT COUNT(*) FROM notifications WHERE read = 0",
            [],
            |r| r.get::<_, i64>(0),
        )? as u32)
    }

    pub fn mark_notifications_read(&mut self) -> Result<()> {
        self.conn
            .execute("UPDATE notifications SET read = 1 WHERE read = 0", [])?;
        Ok(())
    }

    pub fn conversations(&self) -> Result<Vec<ConversationRow>> {
        let mut st = self.conn.prepare_cached(
            "SELECT d.peer, d.text, d.sort_ts,
                    (SELECT COUNT(*) FROM dms u WHERE u.peer = d.peer AND u.read = 0)
             FROM dms d
             WHERE d.id = (SELECT x.id FROM dms x WHERE x.peer = d.peer
                           ORDER BY x.sort_ts DESC, x.id DESC LIMIT 1)
             ORDER BY d.sort_ts DESC",
        )?;
        let rows = st.query_map([], |r| {
            Ok(ConversationRow {
                peer: col_pk(r, 0)?,
                last_text: r.get(1)?,
                last_ts: r.get(2)?,
                unread: r.get::<_, i64>(3)? as u32,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// The last `limit` messages with `peer`, oldest first.
    pub fn dm_messages(&self, peer: &PublicKey, limit: u32) -> Result<Vec<DmRow>> {
        let mut st = self.conn.prepare_cached(
            "SELECT id, peer, from_me, text, ts, read FROM dms WHERE peer = ?1
             ORDER BY sort_ts DESC, id DESC LIMIT ?2",
        )?;
        let rows = st.query_map(params![&peer.0[..], lim(limit, 1000)], |r| {
            Ok(DmRow {
                id: col_hash(r, 0)?,
                peer: col_pk(r, 1)?,
                from_me: r.get::<_, i64>(2)? != 0,
                text: r.get(3)?,
                ts: r.get(4)?,
                read: r.get::<_, i64>(5)? != 0,
            })
        })?;
        let mut v: Vec<DmRow> = rows.collect::<rusqlite::Result<_>>()?;
        v.reverse();
        Ok(v)
    }

    pub fn mark_dms_read(&mut self, peer: &PublicKey) -> Result<()> {
        self.conn.execute(
            "UPDATE dms SET read = 1 WHERE peer = ?1 AND read = 0",
            [&peer.0[..]],
        )?;
        Ok(())
    }

    /// My DMs to `peer` (raw messages), newest first, for delivery hints.
    /// Plain-text ones first (every version can open them); with none, the
    /// newest 0.4 chat message.
    pub fn my_dms_to(&self, peer: &PublicKey, limit: u32) -> Result<Vec<Vec<u8>>> {
        let mut st = self.conn.prepare_cached(
            "SELECT m.raw FROM dms d JOIN messages m ON m.id = d.id
             WHERE d.peer = ?1 AND d.from_me = 1 ORDER BY d.sort_ts DESC LIMIT ?2",
        )?;
        let rows = st.query_map(params![&peer.0[..], limit as i64], |r| r.get(0))?;
        let mut out: Vec<Vec<u8>> = rows.collect::<rusqlite::Result<_>>()?;
        if out.is_empty()
            && limit > 0
            && let Some(raw) = self.my_chat_dm_to(peer)?
        {
            out.push(raw);
        }
        Ok(out)
    }

    /// Peers I have sent DMs to (0.3 or 0.4).
    pub fn dm_recipients(&self) -> Result<Vec<PublicKey>> {
        let mut st = self.conn.prepare_cached(
            "SELECT DISTINCT peer FROM dms WHERE from_me = 1
             UNION SELECT convo FROM chat_items WHERE length(convo) = 32 AND author = ?1",
        )?;
        let rows = st.query_map([&self.my_pk.0[..]], |r| col_pk(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }
}

/// profile (#97): a post friends liked or reposted, and which friends did.
#[derive(Debug, Clone)]
pub struct PopularRow {
    pub post: PostRow,
    pub liked_by: Vec<PublicKey>,
    pub reposted_by: Vec<PublicKey>,
}
