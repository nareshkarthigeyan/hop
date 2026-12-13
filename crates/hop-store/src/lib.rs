//! SQLite-backed feed store with indexes for timelines, threads, likes, the
//! follow graph, notifications and decrypted DMs.
//!
//! All ingest happens in a transaction (a savepoint per message in batches),
//! so a failure leaves the store unchanged. The store never panics on input.

pub mod account; // account: delete account
pub mod blobs;
mod chat;
pub mod devices; // multi-device (#126)
mod graph;
mod group_links;
mod groups;
mod ingest;
pub mod karma; // karma
pub mod polls; // feed
mod profile_lane; // profile
mod schema;
mod views;

use std::collections::HashMap;
use std::path::Path;

use hop_proto::{Content, ContentKind, Hash, Identity, Message, MsgId, PublicKey, names, now_ms};
use rusqlite::{Connection, OptionalExtension, Row, params};

use ingest::{apply, head_tx, index_content, record_fork};

pub use blobs::BlobStore;
pub use chat::{Ack, ChatEntry, ChatKey, EntryKind, Receipt, ResolvedItem, Tick, resolve, tick};
pub use devices::{DeviceRow, InboxItem, RequestRow};
pub use graph::Hops;
pub use group_links::PendingJoin;
pub use groups::{ActiveLink, GroupEvent, GroupExit, GroupState, JoinRequest};
pub use polls::{PollRow, PollVoteRow}; // feed
pub use profile_lane::PublicGroupRow; // profile (#97)
pub use rusqlite;
pub use views::PopularRow; // profile (#97)

#[derive(Debug, thiserror::Error)]
pub enum StoreError {
    #[error("storage: {0}")]
    Sql(#[from] rusqlite::Error),
    #[error("invalid message: {0}")]
    Invalid(#[from] hop_proto::ProtoError),
    #[error("rejected: {0}")]
    Rejected(Reject),
    #[error("not found")]
    NotFound,
    /// multi-device (#126): only the main device signs the account feed.
    #[error("only the main device can publish to the account feed")]
    NotMain,
}

/// Why a well-formed, correctly signed message was not appended.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub enum Reject {
    #[error("gap: have seq {have}, got {got}")]
    Gap { have: u64, got: u64 },
    #[error("prev does not match head")]
    PrevMismatch,
    #[error("feed is forked at seq {0}")]
    Forked(u64),
    #[error("fork detected at seq {0}")]
    ForkDetected(u64),
}

pub type Result<T> = std::result::Result<T, StoreError>;

/// Outcome of ingesting one message.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Ingested {
    pub author: PublicKey,
    pub seq: u64,
    pub id: MsgId,
    pub kind: ContentKind,
    /// False if we already had this exact message.
    pub new: bool,
    /// Follow graph, blocks, pub markers or correspondents changed.
    pub graph_changed: bool,
    /// A notification for me was created.
    pub notified: bool,
    /// A DM readable by me was stored, with this peer.
    pub dm_with: Option<PublicKey>,
    /// Images attached to a new post: (blake3 hash, size).
    pub images: Vec<([u8; 32], u32)>,
    /// A Profile message (name, bio or photo may have changed).
    pub profile_changed: bool,
    /// A group message readable by me was stored, for this group.
    pub group: Option<[u8; 16]>,
    /// That message made me a member of the group.
    pub group_joined: bool,
    /// 0.8: it is a join request (through the group's invite link) for a
    /// group I am an admin of, now waiting.
    pub join_request: bool,
    /// chat: attachments of a new 0.4 chat message from someone else:
    /// (blake3 hash of the encrypted blob, size).
    pub chat_media: Vec<([u8; 32], u32)>,
    /// 0.6: a new nudge from someone else to me arrived; its message `ts`.
    pub nudged: Option<i64>,
    /// jam: a new Jam invite from someone else (in `dm_with` or `group`).
    pub jam_invite: bool,
    /// chat lane: new app records from someone else (in `dm_with` or `group`).
    pub chat_apps: Vec<hop_proto::chat::AppRecord>,
    /// multi-device (#126): this account's device list changed.
    pub devices_changed: Option<PublicKey>,
    /// multi-device (#126): own-device sync items are waiting (`Store::sync_inbox`).
    pub sync_items: bool,
}

/// Notification kinds (stored as integers).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum NotifKind {
    Like = 0,
    Reply = 1,
    Repost = 2,
    Mention = 3,
    Follow = 4,
    Quote = 5,
    InviteAccepted = 6,
    /// Someone added me to a group chat (`post` holds the 16-byte group id).
    GroupMessage = 7,
}

impl NotifKind {
    fn from_i64(v: i64) -> Option<NotifKind> {
        Some(match v {
            0 => NotifKind::Like,
            1 => NotifKind::Reply,
            2 => NotifKind::Repost,
            3 => NotifKind::Mention,
            4 => NotifKind::Follow,
            5 => NotifKind::Quote,
            6 => NotifKind::InviteAccepted,
            7 => NotifKind::GroupMessage,
            _ => return None,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PostRow {
    pub id: MsgId,
    pub author: PublicKey,
    pub seq: u64,
    pub ts: i64,
    pub sort_ts: i64,
    pub text: Option<String>,
    pub reply_to: Option<MsgId>,
    pub root: Option<MsgId>,
    pub quote: Option<MsgId>,
    pub deleted: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PostStats {
    pub reply_count: u32,
    pub like_count: u32,
    pub repost_count: u32,
    pub liked_by_me: bool,
    pub reposted_by_me: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TimelineItem {
    pub post: MsgId,
    pub reposted_by: Option<PublicKey>,
    pub sort_ts: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ProfileRow {
    pub display_name: Option<String>,
    pub bio: Option<String>,
    pub is_pub: bool,
    /// Latest profile photo (WebP/JPEG/PNG, ≤ 4 KiB).
    pub avatar: Option<Vec<u8>>,
    pub following_count: u32,
    pub followers_count: u32,
    pub posts_count: u32,
    /// Of those, the photos (shared with the photo flow).
    pub photos_count: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NotificationRow {
    pub id: i64,
    pub kind: NotifKind,
    pub actor: PublicKey,
    pub post: Option<MsgId>,
    pub ts: i64,
    pub read: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DmRow {
    pub id: MsgId,
    pub peer: PublicKey,
    pub from_me: bool,
    pub text: String,
    pub ts: i64,
    pub read: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConversationRow {
    pub peer: PublicKey,
    pub last_text: String,
    pub last_ts: i64,
    pub unread: u32,
}

pub(crate) fn bad_blob(what: &str) -> rusqlite::Error {
    rusqlite::Error::InvalidColumnType(0, what.into(), rusqlite::types::Type::Blob)
}

pub(crate) fn col_pk(r: &Row, i: usize) -> rusqlite::Result<PublicKey> {
    let b: Vec<u8> = r.get(i)?;
    Ok(PublicKey(b.try_into().map_err(|_| bad_blob("pk"))?))
}

pub(crate) fn col_hash(r: &Row, i: usize) -> rusqlite::Result<Hash> {
    let b: Vec<u8> = r.get(i)?;
    Ok(Hash(b.try_into().map_err(|_| bad_blob("hash"))?))
}

pub(crate) fn col_opt_hash(r: &Row, i: usize) -> rusqlite::Result<Option<Hash>> {
    match r.get::<_, Option<Vec<u8>>>(i)? {
        Some(b) => Ok(Some(Hash(b.try_into().map_err(|_| bad_blob("hash"))?))),
        None => Ok(None),
    }
}

pub(crate) fn sql_err(msg: &str) -> StoreError {
    StoreError::Sql(rusqlite::Error::InvalidParameterName(msg.to_string()))
}

pub struct Store {
    pub(crate) conn: Connection,
    /// The key messages are opened with: the account key on a main device, the device key
    /// on a linked one (multi-device, #126).
    me: Identity,
    pub(crate) my_pk: PublicKey,
    my_handle: String,
    /// multi-device (#126): a linked installation never signs the account feed.
    pub(crate) linked: bool,
    /// multi-device (#126): this installation's own device feed.
    pub(crate) device_feed: Option<PublicKey>,
    pub(crate) karma_cache: karma::SharedCache, // karma
}

impl std::fmt::Debug for Store {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "Store({:?})", self.my_pk)
    }
}

impl Store {
    /// Opens (or creates) the database at `path` with WAL and runs migrations.
    pub fn open(path: &Path, me: Identity) -> Result<Store> {
        let pk = me.public();
        Self::init(Connection::open(path)?, me, pk, false)
    }

    pub fn open_in_memory(me: Identity) -> Result<Store> {
        let pk = me.public();
        Self::init(Connection::open_in_memory()?, me, pk, false)
    }

    /// multi-device (#126): a linked installation of `account`, opening messages with its
    /// `device` key and writing only its device feed.
    pub fn open_linked(path: &Path, account: PublicKey, device: Identity) -> Result<Store> {
        let mut s = Self::init(Connection::open(path)?, device.clone(), account, true)?;
        s.device_feed = Some(device.public());
        Ok(s)
    }

    pub fn open_in_memory_linked(account: PublicKey, device: Identity) -> Result<Store> {
        let mut s = Self::init(Connection::open_in_memory()?, device.clone(), account, true)?;
        s.device_feed = Some(device.public());
        Ok(s)
    }

    fn init(conn: Connection, me: Identity, my_pk: PublicKey, linked: bool) -> Result<Store> {
        conn.busy_timeout(std::time::Duration::from_secs(5))?;
        // journal_mode returns a row; in-memory databases report "memory".
        let _: String = conn.query_row("PRAGMA journal_mode = WAL", [], |r| r.get(0))?;
        conn.pragma_update(None, "synchronous", "NORMAL")?;
        conn.pragma_update(None, "foreign_keys", "OFF")?;
        conn.pragma_update(None, "temp_store", "MEMORY")?;
        let mut store = Store {
            my_pk,
            my_handle: names::handle(&my_pk),
            conn,
            me,
            linked,
            device_feed: None,
            karma_cache: Default::default(), // karma
        };
        store.migrate()?;
        store.reindex_extensions()?;
        store.reindex_chat()?;
        store.backfill_karma()?; // karma
        store.conn.execute_batch(
            "CREATE TEMP TABLE IF NOT EXISTS scope (feed BLOB PRIMARY KEY) WITHOUT ROWID;",
        )?;
        Ok(store)
    }

    fn migrate(&mut self) -> Result<()> {
        self.conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS schema_migrations (
                version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)",
        )?;
        for (version, sql) in schema::MIGRATIONS {
            let tx = self.conn.transaction()?;
            let done: Option<i64> = tx
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = ?1",
                    [version],
                    |r| r.get(0),
                )
                .optional()?;
            if done.is_none() {
                tx.execute_batch(sql)?;
                tx.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                    params![version, now_ms()],
                )?;
            }
            tx.commit()?;
        }
        Ok(())
    }

    /// Messages stored as opaque `Dm` content by an older version (0.1 kept
    /// 0.2 extension content it could not read) are indexed once now.
    fn reindex_extensions(&mut self) -> Result<()> {
        // v4 (feed): 0.4 polls. v5 (feed): photo archive. v6: photo posts. v7: photo albums. v8: default album. v9: grid layout. Each key is its own
        // pass, because a database that already ran v4 may hold archive
        // messages an older version stored as opaque `Dm`. Running again is
        // harmless: only rows still stored as opaque `Dm` are read.
        self.reindex_extensions_once("reindexed_ext_v4")?;
        self.reindex_extensions_once("reindexed_ext_v5")?;
        self.reindex_extensions_once("reindexed_ext_v6")?;
        self.reindex_extensions_once("reindexed_ext_v7")?;
        self.reindex_extensions_once("reindexed_ext_v8")?;
        self.reindex_extensions_once("reindexed_ext_v9")?;
        // account: joined by invite.
        self.reindex_extensions_once("reindexed_ext_joined")?;
        // profile: link lists.
        self.reindex_extensions_once("reindexed_ext_profile_links")?;
        self.reindex_extensions_once("reindexed_ext_birthdays")?;
        self.reindex_extensions_once("reindexed_ext_private")?; // profile: #76
        self.reindex_extensions_once("reindexed_ext_public_groups")?; // profile: #97
        self.reindex_extensions_once("reindexed_ext_devices") // multi-device: #126
    }

    fn reindex_extensions_once(&mut self, key: &str) -> Result<()> {
        if self.meta_get(key)?.is_some() {
            return Ok(());
        }
        let tx = self.conn.transaction()?;
        let rows: Vec<(Vec<u8>, i64)> = {
            let mut st = tx.prepare(
                "SELECT raw, received_at FROM messages WHERE kind = ?1 ORDER BY author, seq",
            )?;
            st.query_map([ContentKind::Dm as u8 as i64], |r| {
                Ok((r.get(0)?, r.get(1)?))
            })?
            .collect::<rusqlite::Result<_>>()?
        };
        let mut n = 0;
        for (raw, received_at) in rows {
            let Ok(msg) = Message::decode(&raw) else {
                continue;
            };
            if msg.content.kind() == ContentKind::Dm {
                continue;
            }
            let mut out = ingest::blank(msg.author, msg.seq, msg.id, msg.content.kind());
            out.new = true;
            index_content(
                &tx,
                &self.me,
                self.my_pk,
                &self.my_handle,
                &msg,
                msg.ts.min(received_at),
                &mut out,
            )?;
            tx.execute(
                "UPDATE messages SET kind = ?2 WHERE id = ?1",
                params![&msg.id.0[..], msg.content.kind() as u8 as i64],
            )?;
            n += 1;
        }
        tx.execute(
            "INSERT OR REPLACE INTO meta (key, value) VALUES (?1, ?2)",
            params![key, &b"1"[..]],
        )?;
        tx.commit()?;
        if n > 0 {
            tracing::info!("indexed {n} messages with 0.2 content stored by an older version");
        }
        Ok(())
    }

    /// chat: 0.4 chat envelopes stored by 0.3 (which kept them as unreadable
    /// DMs and group messages) are indexed once now. A second pass (0.6)
    /// picks up nudges, which 0.4 and 0.5 could not decode and skipped.
    fn reindex_chat(&mut self) -> Result<()> {
        self.reindex_chat_once("reindexed_chat_v4")?;
        self.reindex_chat_once("reindexed_chat_nudge")
    }

    fn reindex_chat_once(&mut self, key: &str) -> Result<()> {
        if self.meta_get(key)?.is_some() {
            return Ok(());
        }
        let tx = self.conn.transaction()?;
        let rows: Vec<(Vec<u8>, i64)> = {
            let mut st = tx.prepare(
                "SELECT raw, received_at FROM messages WHERE kind IN (?1, ?2)
                 AND id NOT IN (SELECT id FROM chat_items) ORDER BY author, seq",
            )?;
            st.query_map(
                params![
                    ContentKind::Dm as u8 as i64,
                    ContentKind::GroupMsg as u8 as i64
                ],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )?
            .collect::<rusqlite::Result<_>>()?
        };
        let mut n = 0;
        for (raw, received_at) in rows {
            let Ok(msg) = Message::decode(&raw) else {
                continue;
            };
            let mut out = ingest::blank(msg.author, msg.seq, msg.id, msg.content.kind());
            out.new = true;
            if ingest::index_chat(
                &tx,
                &self.me,
                self.my_pk,
                &msg,
                msg.ts.min(received_at),
                &mut out,
            )? {
                n += 1;
            }
        }
        tx.execute(
            "INSERT OR REPLACE INTO meta (key, value) VALUES (?1, ?2)",
            params![key, &b"1"[..]],
        )?;
        tx.commit()?;
        if n > 0 {
            tracing::info!("indexed {n} chat messages stored by an older version");
        }
        Ok(())
    }

    pub fn schema_version(&self) -> Result<i64> {
        Ok(self.conn.query_row(
            "SELECT COALESCE(MAX(version), 0) FROM schema_migrations",
            [],
            |r| r.get(0),
        )?)
    }

    pub fn me(&self) -> PublicKey {
        self.my_pk
    }

    pub fn identity(&self) -> &Identity {
        &self.me
    }

    // ------------------------------------------------------------------ ingest

    /// Validates and appends one message.
    pub fn ingest(&mut self, raw: &[u8]) -> Result<Ingested> {
        let msg = Message::decode(raw)?;
        self.ingest_decoded(&msg)
    }

    /// Ingests a batch in one transaction (a savepoint per message). Results
    /// are per message; one bad message does not affect the others.
    pub fn ingest_batch(&mut self, raws: &[Vec<u8>]) -> Vec<Result<Ingested>> {
        let decoded: Vec<_> = raws.iter().map(|r| Message::decode(r)).collect();
        let my_pk = self.my_pk;
        let mut tx = match self.conn.transaction() {
            Ok(tx) => tx,
            Err(e) => {
                let msg = e.to_string();
                return raws.iter().map(|_| Err(sql_err(&msg))).collect();
            }
        };
        let mut out = Vec::with_capacity(raws.len());
        for d in decoded {
            let r = match d {
                Err(e) => Err(StoreError::Invalid(e)),
                Ok(msg) => {
                    let res = (|| -> Result<Ingested> {
                        let sp = tx.savepoint()?;
                        let r = apply(&sp, &self.me, my_pk, &self.my_handle, &msg)?;
                        sp.commit()?;
                        Ok(r)
                    })();
                    // A fork must be recorded even though the message is refused.
                    let _ = note_refused(&tx, my_pk, &msg, &res);
                    res
                }
            };
            out.push(r);
        }
        if let Err(e) = tx.commit() {
            let msg = e.to_string();
            return out
                .into_iter()
                .map(|r| match r {
                    Ok(_) => Err(sql_err(&msg)),
                    other => other,
                })
                .collect();
        }
        out
    }

    pub fn ingest_decoded(&mut self, msg: &Message) -> Result<Ingested> {
        let tx = self.conn.transaction()?;
        match apply(&tx, &self.me, self.my_pk, &self.my_handle, msg) {
            Ok(r) => {
                tx.commit()?;
                Ok(r)
            }
            res @ Err(StoreError::Rejected(Reject::ForkDetected(_) | Reject::PrevMismatch)) => {
                note_refused(&tx, self.my_pk, msg, &res)?;
                tx.commit()?;
                res
            }
            Err(e) => Err(e),
        }
    }

    /// Signs and appends a new message to my own feed.
    pub fn publish(&mut self, content: Content) -> Result<Message> {
        self.publish_at(content, now_ms())
    }

    pub fn publish_at(&mut self, content: Content, ts: i64) -> Result<Message> {
        if self.linked {
            return Err(StoreError::NotMain);
        }
        let me = self.me.clone();
        self.publish_in(&me, content, ts)
    }

    /// multi-device (#126): signs and appends to `signer`'s own feed (a device feed: the main
    /// device's sync feed, or a linked device's feed). Never the account feed on a linked
    /// installation.
    pub fn publish_feed(&mut self, signer: &Identity, content: Content) -> Result<Message> {
        if self.linked && signer.public() == self.my_pk {
            return Err(StoreError::NotMain);
        }
        self.publish_in(signer, content, now_ms())
    }

    fn publish_in(&mut self, signer: &Identity, content: Content, ts: i64) -> Result<Message> {
        let tx = self.conn.transaction()?;
        let head = head_tx(&tx, &signer.public())?;
        if let Some((_, _, Some(f))) = head {
            return Err(StoreError::Rejected(Reject::Forked(f)));
        }
        if signer.public() == self.my_pk && own_feed_apart(&tx)? {
            return Err(StoreError::Rejected(Reject::Forked(0)));
        }
        let (seq, prev) = match head {
            Some((s, h, _)) => (s + 1, Some(h)),
            None => (1, None),
        };
        let msg = Message::create(signer, seq, prev, ts, content)?;
        apply(&tx, &self.me, self.my_pk, &self.my_handle, &msg)?;
        tx.commit()?;
        Ok(msg)
    }

    // ------------------------------------------------------------------ feeds

    /// (head seq, head id, forked_at).
    pub fn head(&self, feed: &PublicKey) -> Result<Option<(u64, Hash, Option<u64>)>> {
        head_tx(&self.conn, feed)
    }

    pub fn heads(&self) -> Result<HashMap<PublicKey, u64>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT feed, head_seq FROM feeds")?;
        let rows = st.query_map([], |r| Ok((col_pk(r, 0)?, r.get::<_, i64>(1)? as u64)))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Raw messages of `feed` with `seq >= from`, in order, bounded by count and bytes.
    pub fn messages_from(
        &self,
        feed: &PublicKey,
        from: u64,
        max_count: usize,
        max_bytes: usize,
    ) -> Result<Vec<Vec<u8>>> {
        let mut st = self.conn.prepare_cached(
            "SELECT raw FROM messages WHERE author = ?1 AND seq >= ?2 ORDER BY seq LIMIT ?3",
        )?;
        let from = from.min(i64::MAX as u64) as i64;
        let mut rows = st.query(params![&feed.0[..], from, max_count as i64])?;
        let mut out = Vec::new();
        let mut bytes = 0usize;
        while let Some(r) = rows.next()? {
            let raw: Vec<u8> = r.get(0)?;
            if !out.is_empty() && bytes + raw.len() > max_bytes {
                break;
            }
            bytes += raw.len();
            out.push(raw);
        }
        Ok(out)
    }

    pub fn message(&self, id: &MsgId) -> Result<Option<Message>> {
        let raw: Option<Vec<u8>> = self
            .conn
            .query_row("SELECT raw FROM messages WHERE id = ?1", [&id.0[..]], |r| {
                r.get(0)
            })
            .optional()?;
        match raw {
            Some(r) => Ok(Some(Message::decode(&r)?)),
            None => Ok(None),
        }
    }

    /// jam: `author`'s newest messages of `kind` sent at or after `since_ts`
    /// (their `ts`), newest first, at most `limit`.
    pub fn messages_of_kind(
        &self,
        author: &PublicKey,
        kind: hop_proto::ContentKind,
        since_ts: i64,
        limit: u32,
    ) -> Result<Vec<Message>> {
        let mut st = self.conn.prepare_cached(
            "SELECT raw FROM messages WHERE author = ?1 AND kind = ?2 AND ts >= ?3
             ORDER BY seq DESC LIMIT ?4",
        )?;
        let rows = st.query_map(
            rusqlite::params![&author.0[..], kind as u8 as i64, since_ts, limit as i64],
            |r| r.get::<_, Vec<u8>>(0),
        )?;
        let mut out = Vec::new();
        for raw in rows {
            if let Ok(m) = Message::decode(&raw?) {
                out.push(m);
            }
        }
        Ok(out)
    }

    pub fn held_feeds(&self) -> Result<Vec<PublicKey>> {
        let mut st = self.conn.prepare_cached("SELECT feed FROM feeds")?;
        let rows = st.query_map([], |r| col_pk(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn message_count(&self) -> Result<u64> {
        Ok(self
            .conn
            .query_row("SELECT COUNT(*) FROM messages", [], |r| r.get::<_, i64>(0))?
            as u64)
    }

    pub fn fork_count(&self) -> Result<u64> {
        Ok(self
            .conn
            .query_row("SELECT COUNT(*) FROM forks", [], |r| r.get::<_, i64>(0))? as u64)
    }

    /// Deletes everything indexed from `feed` (except my DMs and notifications).
    pub fn prune_feed(&mut self, feed: &PublicKey) -> Result<()> {
        if *feed == self.my_pk {
            return Ok(());
        }
        let tx = self.conn.transaction()?;
        let f = &feed.0[..];
        for sql in [
            "DELETE FROM post_images WHERE post IN (SELECT id FROM posts WHERE author = ?1)",
            "DELETE FROM messages WHERE author = ?1",
            "DELETE FROM posts WHERE author = ?1",
            "DELETE FROM likes WHERE author = ?1",
            "DELETE FROM reposts WHERE author = ?1",
            "DELETE FROM follows WHERE author = ?1",
            "DELETE FROM blocks WHERE author = ?1",
            "DELETE FROM profiles WHERE feed = ?1",
            "DELETE FROM feeds WHERE feed = ?1",
            "DELETE FROM polls WHERE author = ?1",      // feed
            "DELETE FROM poll_votes WHERE voter = ?1",  // feed
            "DELETE FROM karma_firsts WHERE feed = ?1", // karma
        ] {
            tx.execute(sql, [f])?;
        }
        profile_lane::prune(&tx, f)?; // profile
        tx.commit()?;
        Ok(())
    }

    /// My feed went apart from the copy my peers hold: another installation used my key (a
    /// recorded fork, or a peer's copy of my feed that doesn't chain on mine). Posts from here
    /// reach no one until [Store::drop_own_feed_from] and a refetch.
    pub fn my_feed_apart(&self) -> Result<bool> {
        Ok(self.my_fork()?.is_some() || own_feed_apart(&self.conn)?)
    }

    /// Recovers my own feed after a fork (another installation signed with my key, so two
    /// different messages share a seq and publishing stopped): [drop_own_feed_from] the fork.
    /// Returns the seq it forked at, or None when my feed isn't forked.
    pub fn drop_own_fork(&mut self) -> Result<Option<u64>> {
        let Some(at) = self.my_fork()? else {
            return Ok(None);
        };
        self.drop_own_feed_from(at)?;
        Ok(Some(at))
    }

    /// Forgets every message of mine from `at` on, and any fork record, so replication hands
    /// back whichever version of my feed my peers kept (from 1: all of it, as a restore does).
    /// For when another installation used my key and the two copies' feeds went apart; peers
    /// refuse what follows a message they don't hold, so that copy's posts stop reaching anyone.
    /// State that only the latest message decides (follows, profile…) stays as it is, but at a
    /// position before `at`, so anything that arrives replaces it. Chats keep their history:
    /// their rows come back unchanged when the messages do.
    pub fn drop_own_feed_from(&mut self, at: u64) -> Result<()> {
        let tx = self.conn.transaction()?;
        let me = self.my_pk;
        truncate_feed(&tx, &me, at)?;
        tx.execute("DELETE FROM meta WHERE key = ?1", [META_OWN_APART])?;
        tx.commit()?;
        tracing::warn!(
            seq = at,
            "dropped my own feed from here; refetching it from peers"
        );
        Ok(())
    }

    /// Checkpoints the WAL (used on shutdown).
    pub fn checkpoint(&self) -> Result<()> {
        self.conn
            .query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |_| Ok(()))
            .optional()?;
        Ok(())
    }
}

/// Meta key set when a peer's copy of my feed doesn't chain on mine.
const META_OWN_APART: &str = "own_feed_apart";

fn own_feed_apart(conn: &Connection) -> Result<bool> {
    Ok(conn
        .query_row(
            "SELECT 1 FROM meta WHERE key = ?1",
            [META_OWN_APART],
            |_| Ok(()),
        )
        .optional()?
        .is_some())
}

/// Keeps what a refused message proves: a fork, or that my own feed went apart.
fn note_refused(
    tx: &Connection,
    my_pk: PublicKey,
    msg: &Message,
    res: &Result<Ingested>,
) -> Result<()> {
    match res {
        Err(StoreError::Rejected(Reject::ForkDetected(_))) => record_fork(tx, msg),
        Err(StoreError::Rejected(Reject::PrevMismatch)) if msg.author == my_pk => {
            tx.execute(
                "INSERT OR IGNORE INTO meta (key, value) VALUES (?1, ?2)",
                params![META_OWN_APART, msg.seq as i64],
            )?;
            tracing::warn!(seq = msg.seq, "my feed went apart from my peers' copy");
            Ok(())
        }
        _ => Ok(()),
    }
}

/// Forgets every message of `feed` from `at` on, any fork recorded for it, and the rows those
/// messages made, so the feed continues from `at - 1` (or from nothing). State that only the
/// latest message decides stays, placed before `at` so anything that arrives replaces it.
pub(crate) fn truncate_feed(tx: &Connection, feed: &PublicKey, at: u64) -> Result<()> {
    let at = at.max(1).min(i64::MAX as u64) as i64;
    let f = &feed.0[..];
    tx.execute(
        "DELETE FROM post_images WHERE post IN (SELECT id FROM posts WHERE author = ?1 AND seq >= ?2)",
        params![f, at],
    )?;
    for (table, owner) in FEED_ROWS {
        tx.execute(
            &format!("DELETE FROM {table} WHERE {owner} = ?1 AND seq >= ?2"),
            params![f, at],
        )?;
    }
    for (table, owner) in FEED_LATEST {
        tx.execute(
            &format!("UPDATE {table} SET seq = ?2 - 1 WHERE {owner} = ?1 AND seq >= ?2"),
            params![f, at],
        )?;
    }
    tx.execute("DELETE FROM forks WHERE author = ?1", [f])?;
    let prev: Option<Vec<u8>> = tx
        .query_row(
            "SELECT id FROM messages WHERE author = ?1 AND seq = ?2",
            params![f, at - 1],
            |r| r.get(0),
        )
        .optional()?;
    match prev {
        Some(id) => {
            tx.execute(
                "UPDATE feeds SET head_seq = ?2, head_id = ?3, forked_at = NULL WHERE feed = ?1",
                params![f, at - 1, id],
            )?;
        }
        // Dropped from the first message: nothing is left to chain from.
        None => {
            tx.execute("DELETE FROM feeds WHERE feed = ?1", [f])?;
        }
    }
    Ok(())
}

/// Rows one message made, by table and the column naming its author: dropped with the message.
const FEED_ROWS: &[(&str, &str)] = &[
    ("messages", "author"),
    ("posts", "author"),
    ("reposts", "author"),
    ("poll_votes", "voter"),
    ("karma_firsts", "feed"),
];

/// State the latest message decides: kept, but placed before the dropped part.
const FEED_LATEST: &[(&str, &str)] = &[
    ("likes", "author"),
    ("follows", "author"),
    ("blocks", "author"),
    ("profiles", "feed"),
    ("profile_grids", "feed"),
    ("profile_links", "feed"),
    ("profile_privacy", "feed"),
    ("default_albums", "feed"),
    ("birthdays", "feed"),
    ("public_groups", "feed"),
    ("device_lists", "account"),
];

#[cfg(test)]
mod devices_tests;
#[cfg(test)]
mod tests; // multi-device (#126)
