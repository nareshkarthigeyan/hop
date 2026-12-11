//! Multi-device accounts (#126; `docs/MULTI_DEVICE.md`).
//!
//! - Every account's latest `Devices` record is indexed (`device_lists`, `device_keys`), so a
//!   device key maps to its account, and own-device sync records can be checked.
//! - Own-device sync records (`DeviceSync` in the account's device feeds) are opened here.
//!   Read marks, synced settings, device names, forwarded messages and friend keys are applied
//!   at once; everything the node acts on (requests, results, wipes, sessions, handovers,
//!   pubs) waits in `sync_inbox`.
//! - A linked installation opens messages with its device key and is never allowed to sign
//!   the account feed (`Store::publish` refuses); it signs only its own device feed.

use std::collections::HashSet;

use hop_proto::devices::{
    Convo, DeviceList, DeviceName, OpenedItem, SessionPolicy, SyncItem, open_sync,
};
use hop_proto::{Content, ContentKind, Identity, Message, MsgId, PublicKey};
use rusqlite::{Connection, OptionalExtension, params};

use crate::{Ingested, Result, Store, StoreError, col_pk, now_ms};

/// Role of a key in `device_keys`.
pub mod role {
    /// The main device's sync feed (`S`).
    pub const SYNC: i64 = 0;
    /// A linked device.
    pub const LINKED: i64 = 1;
    /// No longer part of the account; records up to `last_seq` count.
    pub const REVOKED: i64 = 2;
}

pub(crate) const SCHEMA: &str = r#"
CREATE TABLE device_lists (
    account BLOB PRIMARY KEY,
    seq     INTEGER NOT NULL,
    list    BLOB NOT NULL
) WITHOUT ROWID;
CREATE TABLE device_keys (
    device   BLOB PRIMARY KEY,
    account  BLOB NOT NULL,
    role     INTEGER NOT NULL,
    added    INTEGER NOT NULL,
    kind     INTEGER NOT NULL,
    last_seq INTEGER
) WITHOUT ROWID;
CREATE INDEX device_keys_account ON device_keys (account);
CREATE TABLE proxy_opened (
    id      BLOB PRIMARY KEY,
    author  BLOB NOT NULL,
    seq     INTEGER NOT NULL,
    version INTEGER NOT NULL,
    plain   BLOB NOT NULL
) WITHOUT ROWID;
CREATE TABLE sync_done (
    author BLOB NOT NULL,
    seq    INTEGER NOT NULL,
    PRIMARY KEY (author, seq)
) WITHOUT ROWID;
CREATE TABLE sync_inbox (
    id       INTEGER PRIMARY KEY AUTOINCREMENT,
    writer   BLOB NOT NULL,
    seq      INTEGER NOT NULL,
    ts       INTEGER NOT NULL,
    item     BLOB NOT NULL
);
CREATE TABLE read_marks (
    convo   BLOB PRIMARY KEY,
    sort_ts INTEGER NOT NULL
) WITHOUT ROWID;
CREATE TABLE synced_settings (
    key    TEXT PRIMARY KEY,
    value  BLOB NOT NULL,
    ts     INTEGER NOT NULL,
    writer BLOB NOT NULL
) WITHOUT ROWID;
CREATE TABLE device_names (
    device BLOB PRIMARY KEY,
    name   TEXT NOT NULL,
    kind   INTEGER NOT NULL
) WITHOUT ROWID;
CREATE TABLE device_seen (
    device      BLOB PRIMARY KEY,
    last_active INTEGER NOT NULL
) WITHOUT ROWID;
CREATE TABLE device_sessions (
    device BLOB PRIMARY KEY,
    policy BLOB NOT NULL,
    set_ms INTEGER NOT NULL
) WITHOUT ROWID;
CREATE TABLE device_requests (
    id      BLOB PRIMARY KEY,
    created INTEGER NOT NULL,
    item    BLOB NOT NULL,
    state   INTEGER NOT NULL,
    result  BLOB
) WITHOUT ROWID;
CREATE TABLE pending_ids (
    placeholder BLOB PRIMARY KEY,
    real        BLOB NOT NULL,
    at          INTEGER NOT NULL
) WITHOUT ROWID;
"#;

/// State of a row in `device_requests`.
pub mod request_state {
    /// linked: written, no result yet.
    pub const PENDING: i64 = 0;
    /// linked: done; main: executed (the result is kept for repeats).
    pub const DONE: i64 = 1;
    /// linked: failed.
    pub const FAILED: i64 = 2;
}

fn enc<T: serde::Serialize>(v: &T) -> Result<Vec<u8>> {
    postcard::to_allocvec(v).map_err(|e| crate::sql_err(&e.to_string()))
}

fn dec<T: for<'de> serde::Deserialize<'de>>(b: &[u8]) -> Option<T> {
    postcard::from_bytes(b).ok()
}

fn convo_bytes(c: &Convo) -> Vec<u8> {
    match c {
        Convo::Dm(p) => p.0.to_vec(),
        Convo::Group(g) => g.to_vec(),
        Convo::Notifications => vec![0],
    }
}

pub(crate) fn list_tx(tx: &Connection, account: &PublicKey) -> Result<Option<(u64, DeviceList)>> {
    let row: Option<(i64, Vec<u8>)> = tx
        .query_row(
            "SELECT seq, list FROM device_lists WHERE account = ?1",
            [&account.0[..]],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()?;
    Ok(row.and_then(|(s, b)| dec(&b).map(|l| (s as u64, l))))
}

/// Indexes a `Devices` record if it is the author's newest.
pub(crate) fn index_list(
    tx: &Connection,
    msg: &Message,
    list: &DeviceList,
    out: &mut Ingested,
) -> Result<()> {
    let a = &msg.author.0[..];
    if let Some((seq, _)) = list_tx(tx, &msg.author)?
        && seq >= msg.seq
    {
        return Ok(());
    }
    tx.execute(
        "INSERT OR REPLACE INTO device_lists (account, seq, list) VALUES (?1, ?2, ?3)",
        params![a, msg.seq as i64, enc(list)?],
    )?;
    tx.execute("DELETE FROM device_keys WHERE account = ?1", [a])?;
    let put = |key: &PublicKey, role: i64, added: i64, kind: i64, last: Option<i64>| {
        tx.execute(
            "INSERT OR REPLACE INTO device_keys (device, account, role, added, kind, last_seq)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![&key.0[..], a, role, added, kind, last],
        )
    };
    put(&list.sync_key, role::SYNC, msg.ts, 0, None)?;
    for d in &list.devices {
        put(&d.key, role::LINKED, d.added_ms, d.kind as i64, None)?;
    }
    for r in &list.revoked {
        put(
            &r.key,
            role::REVOKED,
            r.at_ms,
            0,
            Some(r.last_seq.min(i64::MAX as u64) as i64),
        )?;
    }
    out.devices_changed = Some(msg.author);
    // Device feeds join or leave replication sets (mine; a pub's members').
    out.graph_changed = true;
    Ok(())
}

/// Opens every own-device sync record not handled yet: in the device feeds of my account
/// (`my_pk`), within each feed's `last_seq`. `my_device` is my own device feed (skipped).
pub(crate) fn process_sync(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    my_device: Option<PublicKey>,
    out: &mut Ingested,
) -> Result<()> {
    let Some((_, list)) = list_tx(tx, &my_pk)? else {
        return Ok(());
    };
    let rows: Vec<(Vec<u8>, i64)> = {
        let mut st = tx.prepare_cached(
            "SELECT m.raw, m.received_at FROM messages m
             JOIN device_keys k ON k.device = m.author AND k.account = ?1
             WHERE m.kind = ?2 AND (k.last_seq IS NULL OR m.seq <= k.last_seq)
               AND NOT EXISTS (SELECT 1 FROM sync_done d WHERE d.author = m.author AND d.seq = m.seq)
             ORDER BY m.author, m.seq",
        )?;
        st.query_map(
            params![&my_pk.0[..], ContentKind::DeviceSync as u8 as i64],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )?
        .collect::<rusqlite::Result<_>>()?
    };
    for (raw, _) in rows {
        let Ok(msg) = Message::decode(&raw) else {
            continue;
        };
        tx.execute(
            "INSERT OR IGNORE INTO sync_done (author, seq) VALUES (?1, ?2)",
            params![&msg.author.0[..], msg.seq as i64],
        )?;
        tx.execute(
            "INSERT INTO device_seen (device, last_active) VALUES (?1, ?2)
             ON CONFLICT(device) DO UPDATE SET last_active = MAX(last_active, excluded.last_active)",
            params![&msg.author.0[..], msg.ts],
        )?;
        if Some(msg.author) == my_device {
            continue;
        }
        let Content::DeviceSync { envelope } = &msg.content else {
            continue;
        };
        let Some(plain) = open_sync(me, &msg.author, envelope) else {
            continue;
        };
        if plain.account != my_pk {
            continue;
        }
        let from_main = msg.author == list.sync_key;
        for item in plain.items() {
            if item.main_only() && !from_main {
                continue;
            }
            apply_item(tx, me, my_pk, &msg, &item, out)?;
        }
    }
    Ok(())
}

fn apply_item(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    msg: &Message,
    item: &SyncItem,
    out: &mut Ingested,
) -> Result<()> {
    match item {
        SyncItem::ReadUpTo { convo, sort_ts } => apply_read_mark(tx, convo, *sort_ts)?,
        SyncItem::Setting { key, value, ts } => {
            put_setting(tx, key, value, *ts, &msg.author)?;
        }
        SyncItem::Names(names) => {
            for n in names {
                put_name(tx, n)?;
            }
        }
        SyncItem::Opened(o) => put_opened(tx, me, my_pk, o, out)?,
        SyncItem::FriendKeys { author, keys } => {
            crate::profile_lane::add_epoch_keys(tx, author, keys, out)?;
        }
        SyncItem::Request { .. }
        | SyncItem::Result { .. }
        | SyncItem::Wipe { .. }
        | SyncItem::Pubs(_)
        | SyncItem::Session { .. }
        | SyncItem::SignedOut { .. }
        | SyncItem::Handover { .. } => {
            tx.execute(
                "INSERT INTO sync_inbox (writer, seq, ts, item) VALUES (?1, ?2, ?3, ?4)",
                params![&msg.author.0[..], msg.seq as i64, msg.ts, enc(item)?],
            )?;
            out.sync_items = true;
        }
    }
    Ok(())
}

fn put_name(tx: &Connection, n: &DeviceName) -> Result<()> {
    tx.execute(
        "INSERT OR REPLACE INTO device_names (device, name, kind) VALUES (?1, ?2, ?3)",
        params![&n.key.0[..], n.name, n.kind as i64],
    )?;
    Ok(())
}

/// Stores a synced setting if it is newer (by `(ts, writer)`). True if it changed.
fn put_setting(
    tx: &Connection,
    key: &str,
    value: &[u8],
    ts: i64,
    writer: &PublicKey,
) -> Result<bool> {
    Ok(tx.execute(
        "INSERT INTO synced_settings (key, value, ts, writer) VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value, ts = excluded.ts,
            writer = excluded.writer
         WHERE excluded.ts > synced_settings.ts
            OR (excluded.ts = synced_settings.ts AND excluded.writer > synced_settings.writer)",
        params![key, value, ts, &writer.0[..]],
    )? > 0)
}

/// Marks a conversation read up to `sort_ts` (marks only move forward).
pub(crate) fn apply_read_mark(tx: &Connection, convo: &Convo, sort_ts: i64) -> Result<()> {
    let c = convo_bytes(convo);
    tx.execute(
        "INSERT INTO read_marks (convo, sort_ts) VALUES (?1, ?2)
         ON CONFLICT(convo) DO UPDATE SET sort_ts = MAX(sort_ts, excluded.sort_ts)",
        params![c, sort_ts],
    )?;
    let upto: i64 = tx.query_row(
        "SELECT sort_ts FROM read_marks WHERE convo = ?1",
        [&c],
        |r| r.get(0),
    )?;
    match convo {
        Convo::Dm(p) => {
            tx.execute(
                "UPDATE chat_items SET read = 1 WHERE convo = ?1 AND read = 0 AND sort_ts <= ?2",
                params![&p.0[..], upto],
            )?;
            tx.execute(
                "UPDATE dms SET read = 1 WHERE peer = ?1 AND read = 0 AND sort_ts <= ?2",
                params![&p.0[..], upto],
            )?;
        }
        Convo::Group(g) => {
            tx.execute(
                "UPDATE chat_items SET read = 1 WHERE convo = ?1 AND read = 0 AND sort_ts <= ?2",
                params![&g[..], upto],
            )?;
            tx.execute(
                "UPDATE group_events SET read = 1 WHERE group_id = ?1 AND read = 0 AND sort_ts <= ?2",
                params![&g[..], upto],
            )?;
        }
        Convo::Notifications => {
            tx.execute(
                "UPDATE notifications SET read = 1 WHERE read = 0 AND ts <= ?1",
                [upto],
            )?;
        }
    }
    Ok(())
}

/// Re-applies a stored read mark after new items of `convo` arrived.
pub(crate) fn reapply_read_mark(tx: &Connection, convo: &Convo) -> Result<()> {
    let mark: Option<i64> = tx
        .query_row(
            "SELECT sort_ts FROM read_marks WHERE convo = ?1",
            [convo_bytes(convo)],
            |r| r.get(0),
        )
        .optional()?;
    if let Some(m) = mark {
        apply_read_mark(tx, convo, m)?;
    }
    Ok(())
}

/// A message my main device opened for me. If I already hold the message, it is indexed now.
fn put_opened(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    o: &OpenedItem,
    out: &mut Ingested,
) -> Result<()> {
    let (&version, plain) = match o.plain.split_first() {
        Some(x) => x,
        None => return Ok(()),
    };
    tx.execute(
        "INSERT OR IGNORE INTO proxy_opened (id, author, seq, version, plain)
         VALUES (?1, ?2, ?3, ?4, ?5)",
        params![
            &o.msg.0[..],
            &o.author.0[..],
            o.seq as i64,
            version as i64,
            plain
        ],
    )?;
    let row: Option<(Vec<u8>, i64)> = tx
        .query_row(
            "SELECT raw, received_at FROM messages WHERE id = ?1",
            [&o.msg.0[..]],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()?;
    match row {
        Some((raw, received_at)) => {
            if let Ok(msg) = Message::decode(&raw)
                && msg.author == o.author
                && msg.seq == o.seq
            {
                crate::ingest::index_private(tx, me, my_pk, &msg, msg.ts.min(received_at), out)?;
            }
        }
        // Not here yet: replicate its author so it comes.
        None if o.author != my_pk => {
            out.graph_changed |= tx.execute(
                "INSERT OR IGNORE INTO correspondents (feed, added) VALUES (?1, ?2)",
                params![&o.author.0[..], now_ms()],
            )? > 0;
        }
        None => {}
    }
    Ok(())
}

/// The plaintext my main device forwarded for `msg`, if any and if it names the same author
/// and seq: `(envelope version, plaintext)`.
pub(crate) fn proxy_plain(tx: &Connection, msg: &Message) -> Result<Option<(u8, Vec<u8>)>> {
    let row: Option<(Vec<u8>, i64, i64, Vec<u8>)> = tx
        .query_row(
            "SELECT author, seq, version, plain FROM proxy_opened WHERE id = ?1",
            [&msg.id.0[..]],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        )
        .optional()?;
    Ok(row.and_then(|(a, s, v, p)| {
        (a == msg.author.0 && s as u64 == msg.seq).then_some((v as u8, p))
    }))
}

/// One linked or sync device of an account, as indexed.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DeviceRow {
    pub key: PublicKey,
    pub account: PublicKey,
    pub role: i64,
    pub added_ms: i64,
    pub kind: u8,
    pub last_seq: Option<u64>,
    pub name: Option<String>,
    pub last_active: Option<i64>,
}

/// An own-device sync item waiting for the node (`Store::sync_inbox`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct InboxItem {
    /// Row id, for `Store::sync_inbox_done`.
    pub id: i64,
    /// The device feed that wrote it.
    pub writer: PublicKey,
    /// The writer's seq.
    pub seq: u64,
    pub ts: i64,
    pub item: SyncItem,
}

/// A request a linked device made, as it stands.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RequestRow {
    pub id: [u8; 16],
    pub created: i64,
    /// The `SyncItem::Request` (linked) as written.
    pub item: SyncItem,
    pub state: i64,
    pub result: Option<hop_proto::devices::Outcome>,
}

impl Store {
    /// The installation is a linked device (it can't sign the account feed).
    pub fn is_linked(&self) -> bool {
        self.linked
    }

    /// The key of this installation's own device feed (`S` on a main device once created, the
    /// device key on a linked one).
    pub fn device_feed(&self) -> Option<PublicKey> {
        self.device_feed
    }

    pub fn set_device_feed(&mut self, key: Option<PublicKey>) {
        self.device_feed = key;
    }

    /// `account`'s newest device list and its seq.
    pub fn device_list(&self, account: &PublicKey) -> Result<Option<(u64, DeviceList)>> {
        list_tx(&self.conn, account)
    }

    /// linked: adopts my account's device list from the signed `Devices` message the main
    /// device sent while linking, before the account feed itself arrives.
    pub fn adopt_device_list(&mut self, raw: &[u8]) -> Result<DeviceList> {
        let msg = Message::decode(raw).map_err(StoreError::Invalid)?;
        let Content::Devices { list } = &msg.content else {
            return Err(StoreError::Invalid(hop_proto::ProtoError::Invalid(
                "not a device list".into(),
            )));
        };
        if msg.author != self.my_pk {
            return Err(StoreError::Invalid(hop_proto::ProtoError::Invalid(
                "a device list of another account".into(),
            )));
        }
        let tx = self.conn.transaction()?;
        let mut out = crate::ingest::blank(msg.author, msg.seq, msg.id, ContentKind::Devices);
        index_list(&tx, &msg, list, &mut out)?;
        tx.commit()?;
        Ok(list.clone())
    }

    /// Every friend key this store holds, by owner (what a main device hands its devices).
    pub fn all_friend_keys(
        &self,
    ) -> Result<Vec<(PublicKey, Vec<hop_proto::friend_keys::EpochKey>)>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT owner, epoch, key FROM friend_keys ORDER BY owner, epoch")?;
        let rows = st.query_map([], |r| {
            let k: Vec<u8> = r.get(2)?;
            Ok((
                col_pk(r, 0)?,
                hop_proto::friend_keys::EpochKey {
                    epoch: r.get::<_, i64>(1)? as u32,
                    key: k.try_into().map_err(|_| crate::bad_blob("key"))?,
                },
            ))
        })?;
        let mut out: Vec<(PublicKey, Vec<hop_proto::friend_keys::EpochKey>)> = Vec::new();
        for row in rows {
            let (owner, k) = row?;
            match out.last_mut() {
                Some((o, ks)) if *o == owner => ks.push(k),
                _ => out.push((owner, vec![k])),
            }
        }
        Ok(out)
    }

    /// My account's newest device list.
    pub fn my_device_list(&self) -> Result<Option<(u64, DeviceList)>> {
        list_tx(&self.conn, &self.my_pk)
    }

    /// The account `device` belongs to, and the last seq that counts (`None` while current).
    /// Revoked devices are returned with their cut-off; callers that only want current devices
    /// use [`Store::current_account_of`].
    pub fn account_of(&self, device: &PublicKey) -> Result<Option<(PublicKey, Option<u64>)>> {
        Ok(self
            .conn
            .query_row(
                "SELECT account, last_seq FROM device_keys WHERE device = ?1",
                [&device.0[..]],
                |r| Ok((col_pk(r, 0)?, r.get::<_, Option<i64>>(1)?)),
            )
            .optional()?
            .map(|(a, l)| (a, l.map(|l| l as u64))))
    }

    /// The account a currently linked device belongs to (not sync feeds, not revoked ones).
    pub fn current_account_of(&self, device: &PublicKey) -> Result<Option<PublicKey>> {
        Ok(self
            .conn
            .query_row(
                "SELECT account FROM device_keys WHERE device = ?1 AND role = ?2",
                params![&device.0[..], role::LINKED],
                |r| col_pk(r, 0),
            )
            .optional()?)
    }

    /// A connected peer's account: itself, or the account it is a current linked device of.
    pub fn resolve_peer(&self, peer: &PublicKey) -> Result<PublicKey> {
        Ok(self.current_account_of(peer)?.unwrap_or(*peer))
    }

    /// Current linked devices of `account`.
    pub fn linked_devices_of(&self, account: &PublicKey) -> Result<Vec<PublicKey>> {
        let mut st = self.conn.prepare_cached(
            "SELECT device FROM device_keys WHERE account = ?1 AND role = ?2 ORDER BY device",
        )?;
        let rows = st.query_map(params![&account.0[..], role::LINKED], |r| col_pk(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Whether `account` publishes a device list (so it reads DM v4 and device slots).
    pub fn has_device_list(&self, account: &PublicKey) -> Result<bool> {
        Ok(list_tx(&self.conn, account)?.is_some())
    }

    /// My account's device feeds that count: the sync feed and current linked devices, then
    /// revoked ones (their records up to `last_seq` still count).
    pub fn my_device_feeds(&self) -> Result<Vec<PublicKey>> {
        let mut st = self.conn.prepare_cached(
            "SELECT device FROM device_keys WHERE account = ?1 ORDER BY role, device",
        )?;
        let rows = st.query_map([&self.my_pk.0[..]], |r| col_pk(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// multi-device (#126): the nodes of my account this node should stay connected to: the
    /// account (main device) and its current linked devices. Includes this node's own key,
    /// which callers skip.
    pub fn my_installations(&self) -> Result<Vec<PublicKey>> {
        if !self.linked && !self.has_device_list(&self.my_pk)? {
            return Ok(Vec::new());
        }
        let mut out = vec![self.my_pk];
        out.extend(self.linked_devices_of(&self.my_pk)?);
        Ok(out)
    }

    /// Every device of my account with what this store knows of it.
    pub fn my_devices(&self) -> Result<Vec<DeviceRow>> {
        let mut st = self.conn.prepare_cached(
            "SELECT k.device, k.account, k.role, k.added, k.kind, k.last_seq, n.name, s.last_active
             FROM device_keys k
             LEFT JOIN device_names n ON n.device = k.device
             LEFT JOIN device_seen s ON s.device = k.device
             WHERE k.account = ?1 ORDER BY k.role, k.added",
        )?;
        let rows = st.query_map([&self.my_pk.0[..]], |r| {
            Ok(DeviceRow {
                key: col_pk(r, 0)?,
                account: col_pk(r, 1)?,
                role: r.get(2)?,
                added_ms: r.get(3)?,
                kind: r.get::<_, i64>(4)? as u8,
                last_seq: r.get::<_, Option<i64>>(5)?.map(|v| v as u64),
                name: r.get(6)?,
                last_active: r.get(7)?,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Processes own-device sync records again (after my device list changed, or my sync
    /// feed became known).
    pub fn process_device_sync(&mut self) -> Result<Ingested> {
        let tx = self.conn.transaction()?;
        let mut out = crate::ingest::blank(self.my_pk, 0, MsgId::of(b""), ContentKind::DeviceSync);
        process_sync(&tx, &self.me, self.my_pk, self.device_feed, &mut out)?;
        tx.commit()?;
        Ok(out)
    }

    /// Items waiting for the node, oldest first.
    pub fn sync_inbox(&self, limit: usize) -> Result<Vec<InboxItem>> {
        let mut st = self.conn.prepare_cached(
            "SELECT id, writer, seq, ts, item FROM sync_inbox ORDER BY id LIMIT ?1",
        )?;
        let rows = st.query_map([limit as i64], |r| {
            Ok((
                r.get::<_, i64>(0)?,
                col_pk(r, 1)?,
                r.get::<_, i64>(2)? as u64,
                r.get::<_, i64>(3)?,
                r.get::<_, Vec<u8>>(4)?,
            ))
        })?;
        let mut out = Vec::new();
        for row in rows {
            let (id, w, s, ts, b) = row?;
            match dec::<SyncItem>(&b) {
                Some(item) => out.push(InboxItem {
                    id,
                    writer: w,
                    seq: s,
                    ts,
                    item,
                }),
                None => {
                    self.conn
                        .execute("DELETE FROM sync_inbox WHERE id = ?1", [id])?;
                }
            }
        }
        Ok(out)
    }

    pub fn sync_inbox_done(&mut self, id: i64) -> Result<()> {
        self.conn
            .execute("DELETE FROM sync_inbox WHERE id = ?1", [id])?;
        Ok(())
    }

    /// Marks a conversation read up to `sort_ts` here (the node also tells my other devices).
    pub fn set_read_mark(&mut self, convo: &Convo, sort_ts: i64) -> Result<()> {
        let tx = self.conn.transaction()?;
        apply_read_mark(&tx, convo, sort_ts)?;
        tx.commit()?;
        Ok(())
    }

    /// The newest `sort_ts` in a conversation (what "read everything" covers).
    pub fn convo_latest(&self, convo: &Convo) -> Result<i64> {
        let q = match convo {
            Convo::Dm(_) => {
                "SELECT MAX(t) FROM (SELECT MAX(sort_ts) t FROM chat_items WHERE convo = ?1
                 UNION ALL SELECT MAX(sort_ts) FROM dms WHERE peer = ?1)"
            }
            Convo::Group(_) => {
                "SELECT MAX(t) FROM (SELECT MAX(sort_ts) t FROM chat_items WHERE convo = ?1
                 UNION ALL SELECT MAX(sort_ts) FROM group_events WHERE group_id = ?1)"
            }
            Convo::Notifications => "SELECT MAX(ts) FROM notifications WHERE ?1 IS NOT NULL",
        };
        Ok(self
            .conn
            .query_row(q, [convo_bytes(convo)], |r| r.get::<_, Option<i64>>(0))?
            .unwrap_or(0))
    }

    pub fn read_mark(&self, convo: &Convo) -> Result<Option<i64>> {
        Ok(self
            .conn
            .query_row(
                "SELECT sort_ts FROM read_marks WHERE convo = ?1",
                [convo_bytes(convo)],
                |r| r.get(0),
            )
            .optional()?)
    }

    /// Stores a synced setting written by `writer` if newer. True if it changed.
    pub fn put_synced_setting(
        &mut self,
        key: &str,
        value: &[u8],
        ts: i64,
        writer: &PublicKey,
    ) -> Result<bool> {
        put_setting(&self.conn, key, value, ts, writer)
    }

    pub fn synced_setting(&self, key: &str) -> Result<Option<(Vec<u8>, i64)>> {
        Ok(self
            .conn
            .query_row(
                "SELECT value, ts FROM synced_settings WHERE key = ?1",
                [key],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?)
    }

    pub fn synced_settings(&self) -> Result<Vec<(String, Vec<u8>, i64)>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT key, value, ts FROM synced_settings ORDER BY key")?;
        let rows = st.query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn set_device_name(&mut self, name: &DeviceName) -> Result<()> {
        put_name(&self.conn, name)
    }

    pub fn device_names(&self) -> Result<Vec<DeviceName>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT device, name, kind FROM device_names ORDER BY device")?;
        let rows = st.query_map([], |r| {
            Ok(DeviceName {
                key: col_pk(r, 0)?,
                name: r.get(1)?,
                kind: r.get::<_, i64>(2)? as u8,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Notes that `device` was active at `ms` (a connection, or one of its records).
    pub fn note_device_active(&mut self, device: &PublicKey, ms: i64) -> Result<()> {
        self.conn.execute(
            "INSERT INTO device_seen (device, last_active) VALUES (?1, ?2)
             ON CONFLICT(device) DO UPDATE SET last_active = MAX(last_active, excluded.last_active)",
            params![&device.0[..], ms],
        )?;
        Ok(())
    }

    pub fn device_last_active(&self, device: &PublicKey) -> Result<Option<i64>> {
        Ok(self
            .conn
            .query_row(
                "SELECT last_active FROM device_seen WHERE device = ?1",
                [&device.0[..]],
                |r| r.get(0),
            )
            .optional()?)
    }

    /// Stores a session policy if newer. True if it changed.
    pub fn put_session(
        &mut self,
        device: &PublicKey,
        policy: &SessionPolicy,
        set_ms: i64,
    ) -> Result<bool> {
        Ok(self.conn.execute(
            "INSERT INTO device_sessions (device, policy, set_ms) VALUES (?1, ?2, ?3)
             ON CONFLICT(device) DO UPDATE SET policy = excluded.policy, set_ms = excluded.set_ms
             WHERE excluded.set_ms > device_sessions.set_ms",
            params![&device.0[..], enc(policy)?, set_ms],
        )? > 0)
    }

    pub fn session(&self, device: &PublicKey) -> Result<Option<(SessionPolicy, i64)>> {
        let row: Option<(Vec<u8>, i64)> = self
            .conn
            .query_row(
                "SELECT policy, set_ms FROM device_sessions WHERE device = ?1",
                [&device.0[..]],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        Ok(row.and_then(|(p, s)| dec(&p).map(|p| (p, s))))
    }

    /// linked: records a request it wrote.
    pub fn add_request(&mut self, id: &[u8; 16], created: i64, item: &SyncItem) -> Result<()> {
        self.conn.execute(
            "INSERT OR IGNORE INTO device_requests (id, created, item, state, result)
             VALUES (?1, ?2, ?3, ?4, NULL)",
            params![&id[..], created, enc(item)?, request_state::PENDING],
        )?;
        Ok(())
    }

    /// Stores a request's outcome (linked: from the main device's `Result`; main: after
    /// executing it). False if it already had one.
    pub fn set_request_result(
        &mut self,
        id: &[u8; 16],
        outcome: &hop_proto::devices::Outcome,
        item: Option<&SyncItem>,
    ) -> Result<bool> {
        let state = match outcome {
            hop_proto::devices::Outcome::Done(_) => request_state::DONE,
            hop_proto::devices::Outcome::Failed { .. } => request_state::FAILED,
        };
        let placeholder = enc(&SyncItem::Result {
            id: *id,
            outcome: outcome.clone(),
        })?;
        let item_bytes = match item {
            Some(i) => enc(i)?,
            None => placeholder,
        };
        let n = self.conn.execute(
            "INSERT INTO device_requests (id, created, item, state, result)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(id) DO UPDATE SET state = excluded.state, result = excluded.result
             WHERE device_requests.result IS NULL",
            params![&id[..], now_ms(), item_bytes, state, enc(outcome)?],
        )?;
        Ok(n > 0)
    }

    pub fn request(&self, id: &[u8; 16]) -> Result<Option<RequestRow>> {
        Ok(self
            .requests_where("WHERE id = ?1", params![&id[..]])?
            .pop())
    }

    /// Requests that are still pending or failed (linked), oldest first.
    pub fn open_requests(&self) -> Result<Vec<RequestRow>> {
        self.requests_where(
            "WHERE state != ?1 ORDER BY created",
            params![request_state::DONE],
        )
    }

    pub fn discard_request(&mut self, id: &[u8; 16]) -> Result<()> {
        self.conn
            .execute("DELETE FROM device_requests WHERE id = ?1", [&id[..]])?;
        Ok(())
    }

    fn requests_where(&self, clause: &str, p: impl rusqlite::Params) -> Result<Vec<RequestRow>> {
        let mut st = self.conn.prepare(&format!(
            "SELECT id, created, item, state, result FROM device_requests {clause}"
        ))?;
        let rows = st.query_map(p, |r| {
            Ok((
                r.get::<_, Vec<u8>>(0)?,
                r.get::<_, i64>(1)?,
                r.get::<_, Vec<u8>>(2)?,
                r.get::<_, i64>(3)?,
                r.get::<_, Option<Vec<u8>>>(4)?,
            ))
        })?;
        let mut out = Vec::new();
        for row in rows {
            let (id, created, item, state, result) = row?;
            let (Ok(id), Some(item)) = (<[u8; 16]>::try_from(id.as_slice()), dec(&item)) else {
                continue;
            };
            out.push(RequestRow {
                id,
                created,
                item,
                state,
                result: result.and_then(|r| dec(&r)),
            });
        }
        Ok(out)
    }

    /// Remembers that a placeholder became a real message id.
    pub fn map_placeholder(&mut self, placeholder: &MsgId, real: &MsgId) -> Result<()> {
        self.conn.execute(
            "INSERT OR REPLACE INTO pending_ids (placeholder, real, at) VALUES (?1, ?2, ?3)",
            params![&placeholder.0[..], &real.0[..], now_ms()],
        )?;
        Ok(())
    }

    pub fn resolve_placeholder(&self, placeholder: &MsgId) -> Result<Option<MsgId>> {
        Ok(self
            .conn
            .query_row(
                "SELECT real FROM pending_ids WHERE placeholder = ?1",
                [&placeholder.0[..]],
                |r| crate::col_hash(r, 0),
            )
            .optional()?)
    }

    /// Forgets placeholders older than `before_ms`.
    pub fn prune_placeholders(&mut self, before_ms: i64) -> Result<()> {
        self.conn
            .execute("DELETE FROM pending_ids WHERE at < ?1", [before_ms])?;
        Ok(())
    }

    /// Stores a plaintext forwarded for a linked device's own use (main: what it forwards is
    /// also kept, so a handover keeps the history) and indexes the message if held.
    pub fn put_opened(&mut self, item: &OpenedItem) -> Result<Ingested> {
        let tx = self.conn.transaction()?;
        let mut out = crate::ingest::blank(item.author, item.seq, item.msg, ContentKind::Dm);
        put_opened(&tx, &self.me, self.my_pk, item, &mut out)?;
        tx.commit()?;
        Ok(out)
    }

    /// Private and group messages addressed to my account that I can open, newest last, since
    /// `since_ms` (by sort time): what a new device gets as history, or what the main device
    /// forwards. `(message, envelope version, plaintext)`.
    pub fn openable_private(&self, since_ms: i64, limit: usize) -> Result<Vec<OpenedItem>> {
        let mut st = self.conn.prepare_cached(
            "SELECT raw FROM messages WHERE kind IN (?1, ?2) AND ts >= ?3 ORDER BY ts, author, seq",
        )?;
        let rows = st.query_map(
            params![
                ContentKind::Dm as u8 as i64,
                ContentKind::GroupMsg as u8 as i64,
                since_ms
            ],
            |r| r.get::<_, Vec<u8>>(0),
        )?;
        let mut out = Vec::new();
        for raw in rows {
            let raw = raw?;
            let Ok(msg) = Message::decode(&raw) else {
                continue;
            };
            if let Some(item) = self.open_for_forward(&msg)? {
                out.push(item);
                if out.len() >= limit {
                    break;
                }
            }
        }
        Ok(out)
    }

    /// What I'd forward for `msg`: the opened plaintext, never a view-once key.
    pub fn open_for_forward(&self, msg: &Message) -> Result<Option<OpenedItem>> {
        use hop_proto::chat::{APP_VIEW_ONCE, ChatBody};
        let view_once = |b: &ChatBody| matches!(b, ChatBody::App(r) if r.kind == APP_VIEW_ONCE);
        let (v, plain) = match &msg.content {
            Content::Dm { envelope } => {
                let Some((v, plain)) = hop_proto::dm::open_plaintext(&self.me, envelope) else {
                    return Ok(None);
                };
                match hop_proto::dm::open_plain(&self.my_pk, &msg.author, v, &plain) {
                    None => return Ok(None),
                    Some(hop_proto::dm::Opened::Chat(c)) if view_once(&c.body) => return Ok(None),
                    Some(_) => (v, plain.to_vec()),
                }
            }
            Content::GroupMsg { envelope } => {
                let Some((v, plain)) = hop_proto::group::open_plaintext(&self.me, envelope) else {
                    return Ok(None);
                };
                match hop_proto::group::open_plain(&msg.author, v, &plain) {
                    None => return Ok(None),
                    Some(hop_proto::group::OpenedGroup::Chat(c)) if view_once(&c.body) => {
                        return Ok(None);
                    }
                    Some(_) => (v, plain.to_vec()),
                }
            }
            _ => return Ok(None),
        };
        let mut bytes = vec![v];
        bytes.extend(plain);
        Ok(Some(OpenedItem {
            msg: msg.id,
            author: msg.author,
            seq: msg.seq,
            plain: bytes,
        }))
    }

    /// Feeds whose devices this node should replicate too: for a pub, every member's devices.
    pub fn devices_of_feeds(&self, feeds: &[PublicKey]) -> Result<Vec<PublicKey>> {
        let mut out = Vec::new();
        let mut seen = HashSet::new();
        for f in feeds {
            let mut st = self.conn.prepare_cached(
                "SELECT device FROM device_keys WHERE account = ?1 AND role IN (?2, ?3)
                 ORDER BY role, device LIMIT 5",
            )?;
            let rows = st.query_map(params![&f.0[..], role::SYNC, role::LINKED], |r| {
                col_pk(r, 0)
            })?;
            for d in rows {
                let d = d?;
                if seen.insert(d) {
                    out.push(d);
                }
            }
        }
        Ok(out)
    }
}
