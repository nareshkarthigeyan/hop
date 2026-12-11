//! Follow graph, hop distances, replication set and node-local tables
//! (pubs, pending invite accepts, DM correspondents, address hints, meta).

use std::collections::{HashMap, HashSet};

use hop_proto::{MsgId, PublicKey, now_ms};
use rusqlite::{OptionalExtension, params};

use crate::ingest::add_notif;
use crate::{NotifKind, Result, Store, bad_blob, col_pk};

/// Hop distances from me. Blocked feeds never appear.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Hops {
    pub map: HashMap<PublicKey, u8>,
}

impl Hops {
    pub fn get(&self, pk: &PublicKey) -> Option<u8> {
        self.map.get(pk).copied()
    }

    pub fn at(&self, hop: u8) -> Vec<PublicKey> {
        let mut v: Vec<_> = self
            .map
            .iter()
            .filter(|(_, h)| **h == hop)
            .map(|(k, _)| *k)
            .collect();
        v.sort();
        v
    }
}

impl Store {
    fn pk_list(&self, sql: &str, arg: Option<&[u8]>) -> Result<Vec<PublicKey>> {
        let mut st = self.conn.prepare_cached(sql)?;
        let rows: Vec<PublicKey> = match arg {
            Some(a) => st
                .query_map([a], |r| col_pk(r, 0))?
                .collect::<rusqlite::Result<_>>()?,
            None => st
                .query_map([], |r| col_pk(r, 0))?
                .collect::<rusqlite::Result<_>>()?,
        };
        Ok(rows)
    }

    fn flag(&self, sql: &str, a: &[u8], b: &[u8]) -> Result<bool> {
        Ok(self
            .conn
            .query_row(sql, params![a, b], |r| r.get::<_, i64>(0))
            .optional()?
            == Some(1))
    }

    pub fn follows_of(&self, feed: &PublicKey) -> Result<Vec<PublicKey>> {
        self.pk_list(
            "SELECT feed FROM follows WHERE author = ?1 AND state = 1 ORDER BY seq",
            Some(&feed.0),
        )
    }

    pub fn followers_of(&self, feed: &PublicKey) -> Result<Vec<PublicKey>> {
        self.pk_list(
            "SELECT author FROM follows WHERE feed = ?1 AND state = 1",
            Some(&feed.0),
        )
    }

    /// 0.6 friends: feeds that `feed` follows and that follow `feed` back,
    /// as far as this phone knows (it needs both feeds' follow messages).
    pub fn friends_of(&self, feed: &PublicKey) -> Result<Vec<PublicKey>> {
        self.pk_list(
            "SELECT a.feed FROM follows a
             JOIN follows b ON b.author = a.feed AND b.feed = a.author
             WHERE a.author = ?1 AND a.state = 1 AND b.state = 1 AND a.feed != a.author
             ORDER BY a.seq",
            Some(&feed.0),
        )
    }

    /// When `author` last started following `feed` (the `ts` of that Follow
    /// message), if they follow it now and the message is here.
    pub fn follow_ts(&self, author: &PublicKey, feed: &PublicKey) -> Result<Option<i64>> {
        Ok(self
            .conn
            .query_row(
                "SELECT m.ts FROM follows f
                 JOIN messages m ON m.author = f.author AND m.seq = f.seq
                 WHERE f.author = ?1 AND f.feed = ?2 AND f.state = 1",
                params![&author.0[..], &feed.0[..]],
                |r| r.get(0),
            )
            .optional()?)
    }

    pub fn follows(&self, author: &PublicKey, feed: &PublicKey) -> Result<bool> {
        self.flag(
            "SELECT state FROM follows WHERE author = ?1 AND feed = ?2",
            &author.0,
            &feed.0,
        )
    }

    pub fn blocked_by_me(&self) -> Result<HashSet<PublicKey>> {
        Ok(self
            .pk_list(
                "SELECT feed FROM blocks WHERE author = ?1 AND state = 1",
                Some(&self.my_pk.0),
            )?
            .into_iter()
            .collect())
    }

    pub fn is_blocked(&self, feed: &PublicKey) -> Result<bool> {
        self.flag(
            "SELECT state FROM blocks WHERE author = ?1 AND feed = ?2",
            &self.my_pk.0,
            &feed.0,
        )
    }

    /// Feeds whose latest profile marks them as a pub.
    pub fn pub_marked_feeds(&self) -> Result<HashSet<PublicKey>> {
        Ok(self
            .pk_list("SELECT feed FROM profiles WHERE is_pub = 1", None)?
            .into_iter()
            .collect())
    }

    /// The latest `PubDirectory` published by `feed`, keeping only feeds it
    /// still follows (the directory may be older than an unfollow).
    pub fn pub_directory(&self, feed: &PublicKey) -> Result<Vec<PublicKey>> {
        let raw: Option<Vec<u8>> = self
            .conn
            .query_row(
                "SELECT raw FROM messages WHERE author = ?1 AND kind = ?2
                 ORDER BY seq DESC LIMIT 1",
                params![&feed.0[..], hop_proto::ContentKind::PubDirectory as u8],
                |r| r.get(0),
            )
            .optional()?;
        let Some(raw) = raw else {
            return Ok(Vec::new());
        };
        let pubs = match hop_proto::Message::decode(&raw).map(|m| m.content) {
            Ok(hop_proto::Content::PubDirectory { pubs }) => pubs,
            _ => return Ok(Vec::new()),
        };
        let follows: HashSet<PublicKey> = self.follows_of(feed)?.into_iter().collect();
        Ok(pubs
            .into_iter()
            .filter(|p| follows.contains(p) && *p != self.my_pk)
            .collect())
    }

    /// True if `feed` has a message of `kind` here.
    pub fn has_kind(&self, feed: &PublicKey, kind: hop_proto::ContentKind) -> Result<bool> {
        Ok(self
            .conn
            .query_row(
                "SELECT 1 FROM messages WHERE author = ?1 AND kind = ?2 LIMIT 1",
                params![&feed.0[..], kind as u8],
                |_| Ok(()),
            )
            .optional()?
            .is_some())
    }

    /// What my own `PubDirectory` should say now: feeds I follow whose
    /// profile marks them as pubs.
    pub fn my_member_pubs(&self) -> Result<Vec<PublicKey>> {
        let pubs = self.pub_marked_feeds()?;
        let mut out: Vec<PublicKey> = self
            .follows_of(&self.my_pk)?
            .into_iter()
            .filter(|f| pubs.contains(f))
            .collect();
        out.sort();
        out.truncate(hop_proto::message::MAX_DIRECTORY_PUBS);
        Ok(out)
    }

    /// Seq at which my own feed forked (another node published with my
    /// key), if it did. Publishing is refused from then on.
    pub fn my_fork(&self) -> Result<Option<u64>> {
        Ok(self.head(&self.my_pk)?.and_then(|(_, _, f)| f))
    }

    /// Hop distances: 0 = me, 1 = I follow, 2 = they follow. Blocked feeds
    /// (by me) are excluded. Follow edges of feeds marked as pubs are ignored,
    /// so a pub (which follows everyone who accepts its invite) never makes
    /// its members 2 hops apart.
    pub fn hops(&self) -> Result<Hops> {
        let blocked = self.blocked_by_me()?;
        let pubs = self.pub_marked_feeds()?;
        let mut map = HashMap::new();
        map.insert(self.my_pk, 0u8);
        for f in self.follows_of(&self.my_pk)? {
            if f != self.my_pk && !blocked.contains(&f) {
                map.insert(f, 1);
            }
        }
        let mut st = self.conn.prepare_cached(
            "SELECT f1.feed, f2.feed FROM follows f1
             JOIN follows f2 ON f2.author = f1.feed
             WHERE f1.author = ?1 AND f1.state = 1 AND f2.state = 1",
        )?;
        let rows = st.query_map([&self.my_pk.0[..]], |r| Ok((col_pk(r, 0)?, col_pk(r, 1)?)))?;
        for row in rows {
            let (via, target) = row?;
            if via == self.my_pk || blocked.contains(&via) || pubs.contains(&via) {
                continue;
            }
            if blocked.contains(&target) || map.contains_key(&target) {
                continue;
            }
            map.insert(target, 2);
        }
        Ok(Hops { map })
    }

    /// Everything this node replicates: hops 0..=2, pubs, DM correspondents,
    /// members of my group chats; minus blocked feeds. Ordered by priority and capped at `cap`.
    pub fn replication_set(&self, cap: usize) -> Result<Vec<PublicKey>> {
        let hops = self.hops()?;
        let blocked = self.blocked_by_me()?;
        let mut out = vec![self.my_pk];
        let mut seen: HashSet<PublicKey> = out.iter().copied().collect();
        // multi-device (#126): my account's device feeds come right after mine, and a pub
        // also keeps its members' device feeds (own-device sync is stored and forwarded).
        let hop1 = hops.at(1);
        let member_devices = if self.profile(&self.my_pk)?.is_pub {
            self.devices_of_feeds(&hop1)?
        } else {
            Vec::new()
        };
        let extra = self
            .my_device_feeds()?
            .into_iter()
            .chain(hop1)
            .chain(member_devices)
            .chain(self.pubs()?.into_iter().map(|(p, _)| p))
            .chain(self.correspondents()?)
            .chain(self.group_member_feeds()?)
            .chain(hops.at(2));
        for pk in extra {
            if !blocked.contains(&pk) && seen.insert(pk) {
                out.push(pk);
            }
        }
        out.truncate(cap.max(1));
        Ok(out)
    }

    // ------------------------------------------------------------------ pubs

    pub fn add_pub(&mut self, feed: &PublicKey, addr: Option<&[u8]>) -> Result<()> {
        if *feed == self.my_pk {
            return Ok(());
        }
        self.conn.execute(
            "INSERT INTO pubs (feed, addr, added) VALUES (?1, ?2, ?3)
             ON CONFLICT(feed) DO UPDATE SET addr = COALESCE(excluded.addr, pubs.addr)",
            params![&feed.0[..], addr, now_ms()],
        )?;
        Ok(())
    }

    pub fn remove_pub(&mut self, feed: &PublicKey) -> Result<()> {
        self.conn
            .execute("DELETE FROM pubs WHERE feed = ?1", [&feed.0[..]])?;
        Ok(())
    }

    pub fn pubs(&self) -> Result<Vec<(PublicKey, Option<Vec<u8>>)>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT feed, addr FROM pubs ORDER BY added")?;
        let rows = st.query_map([], |r| Ok((col_pk(r, 0)?, r.get(1)?)))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn is_pub(&self, feed: &PublicKey) -> Result<bool> {
        Ok(self
            .conn
            .query_row("SELECT 1 FROM pubs WHERE feed = ?1", [&feed.0[..]], |_| {
                Ok(())
            })
            .optional()?
            .is_some())
    }

    // ------------------------------------------------------------------ invites

    pub fn add_pending_accept(&mut self, inviter: &PublicKey, nonce: &[u8; 16]) -> Result<()> {
        self.conn.execute(
            "INSERT OR IGNORE INTO pending_accepts (inviter, nonce, added) VALUES (?1, ?2, ?3)",
            params![&inviter.0[..], &nonce[..], now_ms()],
        )?;
        Ok(())
    }

    pub fn remove_pending_accept(&mut self, inviter: &PublicKey, nonce: &[u8; 16]) -> Result<bool> {
        Ok(self.conn.execute(
            "DELETE FROM pending_accepts WHERE inviter = ?1 AND nonce = ?2",
            params![&inviter.0[..], &nonce[..]],
        )? > 0)
    }

    pub fn pending_accepts(&self) -> Result<Vec<(PublicKey, [u8; 16])>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT inviter, nonce FROM pending_accepts ORDER BY added")?;
        let rows = st.query_map([], |r| {
            let n: Vec<u8> = r.get(1)?;
            let n: [u8; 16] = n.try_into().map_err(|_| bad_blob("nonce"))?;
            Ok((col_pk(r, 0)?, n))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// True if `nonce` was issued by me in an `Invite` message.
    pub fn has_invite(&self, nonce: &[u8; 16]) -> Result<bool> {
        Ok(self
            .conn
            .query_row(
                "SELECT 1 FROM invites WHERE nonce = ?1",
                [&nonce[..]],
                |_| Ok(()),
            )
            .optional()?
            .is_some())
    }

    // ------------------------------------------------------------------ correspondents

    pub fn add_correspondent(&mut self, feed: &PublicKey) -> Result<bool> {
        if *feed == self.my_pk {
            return Ok(false);
        }
        Ok(self.conn.execute(
            "INSERT OR IGNORE INTO correspondents (feed, added) VALUES (?1, ?2)",
            params![&feed.0[..], now_ms()],
        )? > 0)
    }

    pub fn remove_correspondent(&mut self, feed: &PublicKey) -> Result<()> {
        self.conn
            .execute("DELETE FROM correspondents WHERE feed = ?1", [&feed.0[..]])?;
        Ok(())
    }

    pub fn correspondents(&self) -> Result<Vec<PublicKey>> {
        self.pk_list("SELECT feed FROM correspondents ORDER BY added", None)
    }

    // ------------------------------------------------------------------ addresses & meta

    pub fn set_addr(&mut self, feed: &PublicKey, addr: &[u8]) -> Result<()> {
        self.conn.execute(
            "INSERT INTO addrs (feed, addr, updated) VALUES (?1, ?2, ?3)
             ON CONFLICT(feed) DO UPDATE SET addr = excluded.addr, updated = excluded.updated",
            params![&feed.0[..], addr, now_ms()],
        )?;
        Ok(())
    }

    pub fn addrs(&self) -> Result<Vec<(PublicKey, Vec<u8>)>> {
        let mut st = self.conn.prepare_cached("SELECT feed, addr FROM addrs")?;
        let rows = st.query_map([], |r| Ok((col_pk(r, 0)?, r.get(1)?)))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn meta_get(&self, key: &str) -> Result<Option<Vec<u8>>> {
        Ok(self
            .conn
            .query_row("SELECT value FROM meta WHERE key = ?1", [key], |r| r.get(0))
            .optional()?)
    }

    pub fn meta_set(&mut self, key: &str, value: &[u8]) -> Result<()> {
        self.conn.execute(
            "INSERT INTO meta (key, value) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn meta_delete(&mut self, key: &str) -> Result<()> {
        self.conn
            .execute("DELETE FROM meta WHERE key = ?1", [key])?;
        Ok(())
    }

    /// Records a notification (deduplicated). Returns true if new.
    pub fn add_notification(
        &mut self,
        kind: NotifKind,
        actor: &PublicKey,
        post: Option<&MsgId>,
        ts: i64,
    ) -> Result<bool> {
        add_notif(&self.conn, kind, actor, post, ts)
    }
}
