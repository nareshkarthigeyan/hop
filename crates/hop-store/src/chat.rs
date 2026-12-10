//! 0.4 chat: storage of chat bodies, their resolution into a timeline
//! (edits, unsends, latest-reaction-wins) and delivery ticks inferred from
//! what peers hold of my feed.
//!
//! A conversation is the 0.3 rows (`dms` for a private chat, `group_events`
//! for a group) plus `chat_items` (0.4 bodies). Messages are the base rows;
//! reactions, edits and unsends are annotations that point at one by id.

use std::collections::{HashMap, HashSet};

use hop_proto::chat::{AppRecord, ChatBody, ChatMedia};
use hop_proto::group::{GroupBody, GroupId};
use hop_proto::jam::JamInvite;
use hop_proto::{Message, MsgId, PublicKey, now_ms};
use rusqlite::{Connection, OptionalExtension, params};

use crate::groups::{load_events, replay_full};
use crate::{Ingested, Result, Store, col_hash, col_pk};

/// A conversation.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum ChatKey {
    Direct(PublicKey),
    Group(GroupId),
}

impl ChatKey {
    pub(crate) fn bytes(&self) -> Vec<u8> {
        match self {
            ChatKey::Direct(p) => p.0.to_vec(),
            ChatKey::Group(g) => g.to_vec(),
        }
    }

    fn from_bytes(b: &[u8]) -> Option<ChatKey> {
        match b.len() {
            32 => Some(ChatKey::Direct(PublicKey(b.try_into().ok()?))),
            16 => Some(ChatKey::Group(b.try_into().ok()?)),
            _ => None,
        }
    }
}

/// What a stored conversation entry is.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum EntryKind {
    /// 0.3 plain text (private or group).
    Text(String),
    /// 0.3 group membership event (create, add, remove, rename, leave).
    Event(GroupBody),
    /// 0.4 chat body.
    Chat(ChatBody),
}

/// One stored entry of a conversation, before resolution.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ChatEntry {
    pub id: MsgId,
    pub author: PublicKey,
    /// The author's feed seq (orders one person's edits and reactions).
    pub seq: u64,
    pub ts: i64,
    pub sort_ts: i64,
    pub read: bool,
    pub kind: EntryKind,
}

/// A message or event after applying edits, unsends and reactions.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ResolvedItem {
    pub id: MsgId,
    pub author: PublicKey,
    pub seq: u64,
    pub ts: i64,
    pub sort_ts: i64,
    pub read: bool,
    /// Current text ("" for an attachment or shared post without text).
    /// `None` for events and removed messages.
    pub text: Option<String>,
    /// Group membership event.
    pub event: Option<GroupBody>,
    pub reply_to: Option<MsgId>,
    pub media: Vec<ChatMedia>,
    pub shared_post: Option<Vec<u8>>,
    pub edited: bool,
    /// The author unsent it: show "Message removed".
    pub removed: bool,
    /// Latest non-empty reaction per person, oldest first.
    pub reactions: Vec<(PublicKey, String)>,
    /// 0.6: a nudge from `author` (private chats): a system row, no text.
    pub nudge: bool,
    /// jam: an invitation to a Jam room.
    pub jam: Option<JamInvite>,
    /// jam: a "Jam ended" for that room is in this conversation.
    pub jam_ended: bool,
    /// 0.7: the author labelled it a forwarded copy (`ChatBody::Forwarded`).
    pub forwarded: bool,
    /// chat lane: the message is a card of this kind (30-39): its author sent a card record
    /// for it. The text is then the line written for older apps.
    pub app_card: Option<u8>,
    /// chat lane: app records pointing at this item (card data, moves, edits, nudge kinds),
    /// in (ts, author, seq) order.
    pub apps: Vec<AppEntry>,
}

/// chat lane: one app record on an item.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AppEntry {
    pub author: PublicKey,
    pub seq: u64,
    pub ts: i64,
    pub kind: u8,
    pub data: Vec<u8>,
}

/// Applies annotations to base messages. Rules:
/// - an edit or unsend only counts from the target's own author;
/// - the newest edit (by the author's feed seq) wins; an unsend is final;
/// - one reaction per person per message: the newest by that person's seq
///   wins, and an empty one removes theirs;
/// - annotations whose target is unknown are ignored;
/// - chat lane: app records attach to their target; a card record makes the target a card only
///   when it comes from the target's author and the target is a message (the first such record
///   by seq names the kind).
pub fn resolve(entries: Vec<ChatEntry>) -> Vec<ResolvedItem> {
    let mut base: Vec<ResolvedItem> = Vec::new();
    let mut notes: Vec<ChatEntry> = Vec::new();
    for e in entries {
        let item = |text, event, reply_to, media, shared_post| ResolvedItem {
            id: e.id,
            author: e.author,
            seq: e.seq,
            ts: e.ts,
            sort_ts: e.sort_ts,
            read: e.read,
            text,
            event,
            reply_to,
            media,
            shared_post,
            edited: false,
            removed: false,
            reactions: Vec::new(),
            nudge: false,
            jam: None,
            jam_ended: false,
            forwarded: false,
            app_card: None,
            apps: Vec::new(),
        };
        match &e.kind {
            EntryKind::Text(t) => base.push(item(Some(t.clone()), None, None, vec![], None)),
            EntryKind::Event(b) => base.push(item(None, Some(b.clone()), None, vec![], None)),
            EntryKind::Chat(ChatBody::Message(m)) => base.push(item(
                Some(m.text.clone()),
                None,
                m.reply_to,
                m.media.clone(),
                m.shared_post.clone(),
            )),
            EntryKind::Chat(ChatBody::Nudge) => {
                let mut n = item(None, None, None, vec![], None);
                n.nudge = true;
                base.push(n);
            }
            EntryKind::Chat(ChatBody::JamInvite(j)) => {
                let mut it = item(None, None, None, vec![], None);
                it.jam = Some(j.clone());
                base.push(it);
            }
            EntryKind::Chat(_) => notes.push(e),
        }
    }
    base.sort_by_key(|a| (a.sort_ts, a.author, a.seq));
    let index: HashMap<MsgId, usize> = base.iter().enumerate().map(|(i, b)| (b.id, i)).collect();
    notes.sort_by_key(|n| (n.author, n.seq));
    // (target index, reactor) -> (seq, emoji)
    let mut reactions: HashMap<(usize, PublicKey), (u64, String)> = HashMap::new();
    for n in notes {
        let EntryKind::Chat(body) = n.kind else {
            continue;
        };
        match body {
            ChatBody::Edit { target, text } => {
                if let Some(&i) = index.get(&target) {
                    let b = &mut base[i];
                    if b.author == n.author && b.event.is_none() && !b.removed && !b.nudge {
                        b.text = Some(text);
                        b.edited = true;
                    }
                }
            }
            ChatBody::Unsend { target } => {
                if let Some(&i) = index.get(&target) {
                    let b = &mut base[i];
                    if b.author == n.author && b.event.is_none() {
                        b.removed = true;
                    }
                }
            }
            ChatBody::Reaction { target, emoji } => {
                if let Some(&i) = index.get(&target)
                    && base[i].event.is_none()
                {
                    let slot = reactions.entry((i, n.author)).or_insert((0, String::new()));
                    if n.seq >= slot.0 {
                        *slot = (n.seq, emoji);
                    }
                }
            }
            // Whoever hosted last ends the room, so any participant's "ended" counts.
            ChatBody::JamEnded { room } => {
                for b in base.iter_mut() {
                    if b.jam.as_ref().is_some_and(|j| j.room == room) {
                        b.jam_ended = true;
                    }
                }
            }
            // Only the message's author can label it, and only a message.
            ChatBody::Forwarded { target } => {
                if let Some(&i) = index.get(&target) {
                    let b = &mut base[i];
                    if b.author == n.author && b.event.is_none() && !b.nudge && b.jam.is_none() {
                        b.forwarded = true;
                    }
                }
            }
            // Group events take no records.
            ChatBody::App(AppRecord { kind, target, data }) => {
                if let Some(&i) = index.get(&target)
                    && base[i].event.is_none()
                {
                    let b = &mut base[i];
                    let message = !b.nudge && b.jam.is_none();
                    if kind <= hop_proto::chat::APP_CARD_MAX
                        && b.app_card.is_none()
                        && b.author == n.author
                        && message
                    {
                        b.app_card = Some(kind);
                    }
                    b.apps.push(AppEntry {
                        author: n.author,
                        seq: n.seq,
                        ts: n.ts,
                        kind,
                        data,
                    });
                }
            }
            ChatBody::Message(_) | ChatBody::Nudge | ChatBody::JamInvite(_) => {}
        }
    }
    for b in &mut base {
        b.apps.sort_by_key(|a| (a.ts, a.author, a.seq));
    }
    let mut per_item: HashMap<usize, Vec<(u64, PublicKey, String)>> = HashMap::new();
    for ((i, who), (seq, emoji)) in reactions {
        if !emoji.is_empty() {
            per_item.entry(i).or_default().push((seq, who, emoji));
        }
    }
    for (i, mut list) in per_item {
        list.sort();
        base[i].reactions = list.into_iter().map(|(_, w, e)| (w, e)).collect();
    }
    for b in &mut base {
        if b.removed {
            b.text = None;
            b.edited = false;
            b.reply_to = None;
            b.media.clear();
            b.shared_post = None;
            b.reactions.clear();
            b.jam = None;
            b.forwarded = false;
            b.app_card = None;
            b.apps.clear();
        }
    }
    base
}

// ------------------------------------------------------------------ ticks

/// Delivery state of one of my messages.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum Tick {
    /// Only on this phone so far.
    Pending,
    /// Some other node (a pub, or a friend who relays my feed) holds it.
    Sent,
    /// The recipient's phone holds it (every member's, in a group).
    Delivered,
    /// The recipient opened the chat after it arrived (every member, in a
    /// group; only when they turned read receipts on).
    Seen,
}

/// Kinds of `receipt_log` rows.
const LOG_DELIVERED: i64 = 0;
const LOG_SEEN: i64 = 1;
const LOG_SEEN_GROUP: i64 = 2;

/// Delivery and read state of one of my messages for one recipient.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Receipt {
    pub delivered: bool,
    pub seen: bool,
    /// When it was first known (ms), if this phone recorded it.
    pub delivered_at: Option<i64>,
    pub seen_at: Option<i64>,
}

/// What a peer is known to hold (`seq`) and have seen (`seen`) of my feed.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Ack {
    pub seq: u64,
    pub seen: u64,
}

/// Infers the tick of my message at `seq` sent to `recipients` (one for a
/// private chat, every other member for a group). `group_seen` is how far
/// each member has read the group (`Store::group_seen`); `None` for a
/// private chat, whose read state is `Ack::seen`. A private receipt never
/// marks a group message read, nor the other way round.
pub fn tick(
    seq: u64,
    recipients: &[PublicKey],
    acks: &HashMap<PublicKey, Ack>,
    group_seen: Option<&HashMap<PublicKey, u64>>,
) -> Tick {
    let get = |p: &PublicKey| acks.get(p).copied().unwrap_or_default();
    let seen = |p: &PublicKey| match group_seen {
        Some(g) => g.get(p).copied().unwrap_or(0),
        None => get(p).seen,
    };
    if !recipients.is_empty() {
        if recipients.iter().all(|r| seen(r) >= seq) {
            return Tick::Seen;
        }
        // Any read receipt means their phone holds my feed up to it.
        if recipients
            .iter()
            .all(|r| get(r).seq >= seq || get(r).seen >= seq || seen(r) >= seq)
        {
            return Tick::Delivered;
        }
    }
    if acks.values().any(|a| a.seq >= seq) {
        Tick::Sent
    } else {
        Tick::Pending
    }
}

// ------------------------------------------------------------------ ingest

/// Stores a 0.4 chat body (called while indexing a `Dm` or `GroupMsg`).
pub(crate) fn record(
    tx: &Connection,
    my_pk: PublicKey,
    msg: &Message,
    sort_ts: i64,
    key: ChatKey,
    body: &ChatBody,
    out: &mut Ingested,
) -> Result<()> {
    let from_me = msg.author == my_pk;
    // 0.6: nudges belong in private chats only.
    if matches!(body, ChatBody::Nudge) && !matches!(key, ChatKey::Direct(_)) {
        return Ok(());
    }
    // A chat deleted on this phone takes nothing from before its deletion.
    if deleted_before(tx, &key.bytes(), sort_ts)? {
        return Ok(());
    }
    // Only messages (and Jam invites) from others are unread; annotations (and nudges, which
    // notify on their own) never are.
    let read = from_me || !matches!(body, ChatBody::Message(_) | ChatBody::JamInvite(_));
    // chat lane (#121): a view-once card is stored without its key; the app gets the key once,
    // from the ingest report, and keeps it wrapped by the phone's keystore.
    let stored = match body {
        ChatBody::App(a) if a.kind == hop_proto::chat::APP_VIEW_ONCE => {
            ChatBody::App(a.strip_secret())
        }
        _ => body.clone(),
    };
    let bytes = stored
        .encode()
        .map_err(|e| crate::sql_err(&format!("chat body: {e}")))?;
    let added = tx.execute(
        "INSERT OR IGNORE INTO chat_items (id, convo, author, seq, ts, sort_ts, body, read)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
        params![
            &msg.id.0[..],
            key.bytes(),
            &msg.author.0[..],
            msg.seq as i64,
            msg.ts,
            sort_ts,
            bytes,
            read as i64
        ],
    )? > 0;
    if added && !from_me && matches!(body, ChatBody::Nudge) {
        out.nudged = Some(msg.ts);
    }
    if added && !from_me && matches!(body, ChatBody::JamInvite(_)) {
        out.jam_invite = true;
    }
    if let ChatBody::App(a) = body
        && added
        && !from_me
    {
        out.chat_apps.push(a.clone());
    }
    if let ChatBody::Message(m) = body {
        for x in &m.media {
            tx.execute(
                "INSERT OR IGNORE INTO chat_media (hash, key, size, author) VALUES (?1, ?2, ?3, ?4)",
                params![&x.hash[..], &x.key[..], x.size as i64, &msg.author.0[..]],
            )?;
            if added && !from_me {
                out.chat_media.push((x.hash, x.size));
            }
        }
    }
    Ok(())
}

/// True if the chat `convo` was deleted on this phone at or after `ts`.
pub(crate) fn deleted_before(tx: &Connection, convo: &[u8], ts: i64) -> Result<bool> {
    let at: Option<i64> = tx
        .query_row(
            "SELECT at FROM deleted_chats WHERE convo = ?1",
            [convo],
            |r| r.get(0),
        )
        .optional()?;
    Ok(at.is_some_and(|at| ts <= at))
}

/// People whose receipt times are worth keeping: everyone I have a private
/// chat with, and the members of my groups.
fn chat_peers_tx(conn: &Connection, me: &PublicKey) -> Result<HashSet<PublicKey>> {
    let mut out = HashSet::new();
    let mut st = conn.prepare_cached(
        "SELECT peer FROM dms UNION SELECT convo FROM chat_items WHERE length(convo) = 32",
    )?;
    for p in st.query_map([], |r| col_pk(r, 0))? {
        out.insert(p?);
    }
    let mut st = conn.prepare_cached("SELECT DISTINCT group_id FROM group_events")?;
    let gids: Vec<Vec<u8>> = st
        .query_map([], |r| r.get(0))?
        .collect::<rusqlite::Result<_>>()?;
    for g in gids {
        let Ok(gid) = <GroupId>::try_from(g.as_slice()) else {
            continue;
        };
        if let Some(s) = crate::groups::state_of(conn, &gid, me)?
            && s.members.contains(me)
        {
            out.extend(s.members.into_iter().filter(|m| m != me));
        }
    }
    Ok(out)
}

fn log_receipt(conn: &Connection, peer: &PublicKey, grp: &[u8], kind: i64, seq: u64) -> Result<()> {
    conn.execute(
        "INSERT INTO receipt_log (peer, grp, kind, seq, at) VALUES (?1, ?2, ?3, ?4, ?5)",
        params![&peer.0[..], grp, kind, seq as i64, now_ms()],
    )?;
    Ok(())
}

fn load_chat_items(conn: &Connection, key: &ChatKey) -> Result<Vec<ChatEntry>> {
    let mut st = conn.prepare_cached(
        "SELECT id, author, seq, ts, sort_ts, body, read FROM chat_items WHERE convo = ?1",
    )?;
    let rows = st.query_map([key.bytes()], |r| {
        Ok((
            col_hash(r, 0)?,
            col_pk(r, 1)?,
            r.get::<_, i64>(2)? as u64,
            r.get::<_, i64>(3)?,
            r.get::<_, i64>(4)?,
            r.get::<_, Vec<u8>>(5)?,
            r.get::<_, i64>(6)? != 0,
        ))
    })?;
    let mut out = Vec::new();
    for row in rows {
        let (id, author, seq, ts, sort_ts, body, read) = row?;
        // Bodies were validated before storing; skip anything unreadable.
        if let Some(b) = ChatBody::decode(&body) {
            out.push(ChatEntry {
                id,
                author,
                seq,
                ts,
                sort_ts,
                read,
                kind: EntryKind::Chat(b),
            });
        }
    }
    Ok(out)
}

impl Store {
    /// Every stored entry of a conversation (0.3 and 0.4), unresolved. In a
    /// group, only what group membership accepts (see `groups`).
    pub fn chat_entries(&self, key: &ChatKey) -> Result<Vec<ChatEntry>> {
        match key {
            ChatKey::Direct(peer) => {
                let mut out = Vec::new();
                {
                    let mut st = self.conn.prepare_cached(
                        "SELECT d.id, d.author, COALESCE(m.seq, 0), d.ts, d.sort_ts, d.text, d.read
                         FROM dms d LEFT JOIN messages m ON m.id = d.id WHERE d.peer = ?1",
                    )?;
                    let rows = st.query_map([&peer.0[..]], |r| {
                        Ok(ChatEntry {
                            id: col_hash(r, 0)?,
                            author: col_pk(r, 1)?,
                            seq: r.get::<_, i64>(2)? as u64,
                            ts: r.get(3)?,
                            sort_ts: r.get(4)?,
                            kind: EntryKind::Text(r.get(5)?),
                            read: r.get::<_, i64>(6)? != 0,
                        })
                    })?;
                    for r in rows {
                        out.push(r?);
                    }
                }
                out.extend(load_chat_items(&self.conn, key)?);
                Ok(out)
            }
            ChatKey::Group(gid) => {
                let events = load_events(&self.conn, gid)?;
                let chats = load_chat_items(&self.conn, key)?;
                let keys: Vec<crate::groups::ChatSlot> = chats
                    .iter()
                    .map(|c| {
                        let message = matches!(c.kind, EntryKind::Chat(ChatBody::Message(_)));
                        (c.ts, c.author, c.seq, message)
                    })
                    .collect();
                let (_, accepted, accepted_chats) = replay_full(gid, &events, &keys, &self.my_pk);
                let mut out = Vec::with_capacity(accepted.len() + accepted_chats.len());
                for i in accepted {
                    let e = &events[i];
                    out.push(ChatEntry {
                        id: e.id,
                        author: e.author,
                        seq: e.seq,
                        ts: e.ts,
                        sort_ts: e.sort_ts,
                        read: e.read,
                        kind: match &e.body {
                            GroupBody::Text(t) => EntryKind::Text(t.clone()),
                            b => EntryKind::Event(b.clone()),
                        },
                    });
                }
                for i in accepted_chats {
                    out.push(chats[i].clone());
                }
                Ok(out)
            }
        }
    }

    /// The resolved conversation, oldest first (all of it).
    pub fn chat_timeline(&self, key: &ChatKey) -> Result<Vec<ResolvedItem>> {
        Ok(resolve(self.chat_entries(key)?))
    }

    /// Marks every 0.4 item of a conversation read (0.3 rows: `mark_dms_read`,
    /// `mark_group_read`).
    pub fn mark_chat_read(&mut self, key: &ChatKey) -> Result<()> {
        self.conn.execute(
            "UPDATE chat_items SET read = 1 WHERE convo = ?1 AND read = 0",
            [key.bytes()],
        )?;
        Ok(())
    }

    /// 0.6: time (the message's `ts`) of the latest nudge `author` sent in
    /// the private chat with `peer` (my chat with them: `peer` is the other
    /// person whoever the author is).
    pub fn last_nudge(&self, peer: &PublicKey, author: &PublicKey) -> Result<Option<i64>> {
        let nudge = ChatBody::Nudge
            .encode()
            .map_err(|e| crate::sql_err(&format!("chat body: {e}")))?;
        Ok(self.conn.query_row(
            "SELECT MAX(ts) FROM chat_items WHERE convo = ?1 AND author = ?2 AND body = ?3",
            params![&peer.0[..], &author.0[..], nudge],
            |r| r.get::<_, Option<i64>>(0),
        )?)
    }

    /// Private chats with any message, 0.3 or 0.4.
    pub fn direct_chat_peers(&self) -> Result<Vec<PublicKey>> {
        let mut st = self.conn.prepare_cached(
            "SELECT peer FROM dms UNION SELECT convo FROM chat_items WHERE length(convo) = 32",
        )?;
        let rows = st.query_map([], |r| col_pk(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// The key, ciphertext size and author of a chat attachment.
    pub fn chat_media(&self, hash: &[u8; 32]) -> Result<Option<([u8; 32], u32, PublicKey)>> {
        Ok(self
            .conn
            .query_row(
                "SELECT key, size, author FROM chat_media WHERE hash = ?1",
                [&hash[..]],
                |r| {
                    let k: Vec<u8> = r.get(0)?;
                    Ok((
                        k.try_into().map_err(|_| crate::bad_blob("key"))?,
                        r.get::<_, i64>(1)? as u32,
                        col_pk(r, 2)?,
                    ))
                },
            )
            .optional()?)
    }

    /// Attachments of chat messages from others (up to `limit`), to fetch
    /// after a start.
    pub fn recent_chat_media(&self, limit: u32) -> Result<Vec<([u8; 32], u32, PublicKey)>> {
        let mut st = self.conn.prepare_cached(
            "SELECT hash, size, author FROM chat_media WHERE author != ?1 LIMIT ?2",
        )?;
        let rows = st.query_map(params![&self.my_pk.0[..], limit as i64], |r| {
            let h: Vec<u8> = r.get(0)?;
            Ok((
                h.try_into().map_err(|_| crate::bad_blob("hash"))?,
                r.get::<_, i64>(1)? as u32,
                col_pk(r, 2)?,
            ))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Is this hash a chat attachment?
    pub fn is_chat_media(&self, hash: &[u8; 32]) -> Result<bool> {
        Ok(self.chat_media(hash)?.is_some())
    }

    /// My most recent 0.4 private message to `peer` (raw), for a delivery hint.
    pub(crate) fn my_chat_dm_to(&self, peer: &PublicKey) -> Result<Option<Vec<u8>>> {
        Ok(self
            .conn
            .query_row(
                "SELECT m.raw FROM chat_items c JOIN messages m ON m.id = c.id
                 WHERE c.convo = ?1 AND c.author = ?2 ORDER BY c.sort_ts DESC LIMIT 1",
                params![&peer.0[..], &self.my_pk.0[..]],
                |r| r.get(0),
            )
            .optional()?)
    }

    // -------------------------------------------------------------- acks

    /// Records what connected peers hold of my feed (only increases).
    /// Returns `(peer, old, new)` for every peer whose seq went up.
    pub fn record_acks(&mut self, held: &[(PublicKey, u64)]) -> Result<Vec<(PublicKey, u64, u64)>> {
        let mut changed = Vec::new();
        if held.is_empty() {
            return Ok(changed);
        }
        let my_head = crate::ingest::head_tx(&self.conn, &self.my_pk)?
            .map(|h| h.0)
            .unwrap_or(0);
        // Receipt times are kept for the people I chat with only.
        let mut chat_peers: Option<HashSet<PublicKey>> = None;
        let tx = self.conn.transaction()?;
        for (peer, seq) in held {
            let seq = (*seq).min(my_head);
            if seq == 0 || *peer == self.my_pk {
                continue;
            }
            let old: u64 = tx
                .query_row(
                    "SELECT seq FROM feed_acks WHERE peer = ?1",
                    [&peer.0[..]],
                    |r| r.get::<_, i64>(0),
                )
                .optional()?
                .unwrap_or(0) as u64;
            if seq > old {
                tx.execute(
                    "INSERT INTO feed_acks (peer, seq, seen, updated) VALUES (?1, ?2, 0, ?3)
                     ON CONFLICT(peer) DO UPDATE SET seq = excluded.seq, updated = excluded.updated",
                    params![&peer.0[..], seq as i64, now_ms()],
                )?;
                let peers = match &mut chat_peers {
                    Some(p) => p,
                    None => chat_peers.insert(chat_peers_tx(&tx, &self.my_pk)?),
                };
                if peers.contains(peer) {
                    log_receipt(&tx, peer, &[], LOG_DELIVERED, seq)?;
                }
                changed.push((*peer, old, seq));
            }
        }
        tx.commit()?;
        Ok(changed)
    }

    /// Records a read receipt from `peer`. Returns the previous value if it
    /// went up. Claims beyond my head are capped.
    pub fn record_seen(&mut self, peer: &PublicKey, seq: u64) -> Result<Option<u64>> {
        let my_head = crate::ingest::head_tx(&self.conn, &self.my_pk)?
            .map(|h| h.0)
            .unwrap_or(0);
        let seq = seq.min(my_head);
        if seq == 0 || *peer == self.my_pk {
            return Ok(None);
        }
        let old: u64 = self
            .conn
            .query_row(
                "SELECT seen FROM feed_acks WHERE peer = ?1",
                [&peer.0[..]],
                |r| r.get::<_, i64>(0),
            )
            .optional()?
            .unwrap_or(0) as u64;
        if seq <= old {
            return Ok(None);
        }
        let tx = self.conn.transaction()?;
        tx.execute(
            "INSERT INTO feed_acks (peer, seq, seen, updated) VALUES (?1, 0, ?2, ?3)
             ON CONFLICT(peer) DO UPDATE SET seen = excluded.seen, updated = excluded.updated",
            params![&peer.0[..], seq as i64, now_ms()],
        )?;
        log_receipt(&tx, peer, &[], LOG_SEEN, seq)?;
        tx.commit()?;
        Ok(Some(old))
    }

    /// Records a group read receipt from `peer`: they have read my messages
    /// in `group` up to `seq`. Only from a current member of a group I am in;
    /// claims beyond my head are capped. Returns true if it went up.
    pub fn record_group_seen(
        &mut self,
        peer: &PublicKey,
        group: &GroupId,
        seq: u64,
    ) -> Result<bool> {
        let my_head = crate::ingest::head_tx(&self.conn, &self.my_pk)?
            .map(|h| h.0)
            .unwrap_or(0);
        let seq = seq.min(my_head);
        if seq == 0 || *peer == self.my_pk {
            return Ok(false);
        }
        match self.group_state(group)? {
            Some(s) if s.members.contains(peer) && s.members.contains(&self.my_pk) => {}
            _ => return Ok(false),
        }
        let old: u64 = self
            .conn
            .query_row(
                "SELECT seq FROM group_seen WHERE grp = ?1 AND peer = ?2",
                params![&group[..], &peer.0[..]],
                |r| r.get::<_, i64>(0),
            )
            .optional()?
            .unwrap_or(0) as u64;
        if seq <= old {
            return Ok(false);
        }
        let tx = self.conn.transaction()?;
        tx.execute(
            "INSERT INTO group_seen (grp, peer, seq, updated) VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(grp, peer) DO UPDATE SET seq = excluded.seq, updated = excluded.updated",
            params![&group[..], &peer.0[..], seq as i64, now_ms()],
        )?;
        log_receipt(&tx, peer, &group[..], LOG_SEEN_GROUP, seq)?;
        tx.commit()?;
        Ok(true)
    }

    /// How far each member has read my messages in `group` (seq of my feed).
    pub fn group_seen(&self, group: &GroupId) -> Result<HashMap<PublicKey, u64>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT peer, seq FROM group_seen WHERE grp = ?1")?;
        let rows = st.query_map([&group[..]], |r| {
            Ok((col_pk(r, 0)?, r.get::<_, i64>(1)? as u64))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Delivery and read state of my message at `seq` in `key` for `peer`,
    /// with the times this phone first learnt them.
    pub fn receipt(&self, key: &ChatKey, peer: &PublicKey, seq: u64) -> Result<Receipt> {
        let ack = self.acks()?.get(peer).copied().unwrap_or_default();
        let (seen, seen_kind, grp): (u64, i64, Vec<u8>) = match key {
            ChatKey::Direct(_) => (ack.seen, LOG_SEEN, Vec::new()),
            ChatKey::Group(g) => (
                self.group_seen(g)?.get(peer).copied().unwrap_or(0),
                LOG_SEEN_GROUP,
                g.to_vec(),
            ),
        };
        let first = |kind: i64, grp: &[u8]| -> Result<Option<i64>> {
            Ok(self.conn.query_row(
                "SELECT MIN(at) FROM receipt_log WHERE peer = ?1 AND kind = ?2 AND grp = ?3 AND seq >= ?4",
                params![&peer.0[..], kind, grp, seq as i64],
                |r| r.get(0),
            )?)
        };
        let is_seen = seen >= seq;
        let delivered = is_seen || ack.seq >= seq || ack.seen >= seq;
        let seen_at = if is_seen {
            first(seen_kind, &grp)?
        } else {
            None
        };
        let delivered_at = if delivered {
            let d = first(LOG_DELIVERED, &[])?;
            let s = first(LOG_SEEN, &[])?;
            [d, s, seen_at].into_iter().flatten().min()
        } else {
            None
        };
        Ok(Receipt {
            delivered,
            seen: is_seen,
            delivered_at,
            seen_at,
        })
    }

    /// Whether a conversation has any unread row from someone else, shown
    /// in its timeline or not.
    pub fn has_unread_rows(&self, key: &ChatKey) -> Result<bool> {
        let me = &self.my_pk.0[..];
        let k = key.bytes();
        let sql = match key {
            ChatKey::Direct(_) => {
                "SELECT EXISTS(SELECT 1 FROM dms WHERE peer = ?1 AND read = 0 AND from_me = 0)
                 OR EXISTS(SELECT 1 FROM chat_items WHERE convo = ?1 AND read = 0 AND author != ?2)"
            }
            ChatKey::Group(_) => {
                "SELECT EXISTS(SELECT 1 FROM group_events WHERE group_id = ?1 AND read = 0 AND author != ?2)
                 OR EXISTS(SELECT 1 FROM chat_items WHERE convo = ?1 AND read = 0 AND author != ?2)"
            }
        };
        Ok(self
            .conn
            .query_row(sql, params![k, me], |r| r.get::<_, bool>(0))?)
    }

    /// Conversations with an unread row from someone else (a superset of
    /// those with unread messages: group events and unsent messages count
    /// here, not in the resolved unread count).
    pub fn chats_with_unread(&self) -> Result<Vec<ChatKey>> {
        let me = &self.my_pk.0[..];
        let mut keys: Vec<Vec<u8>> = Vec::new();
        for sql in [
            "SELECT DISTINCT peer FROM dms WHERE read = 0 AND from_me = 0",
            "SELECT DISTINCT convo FROM chat_items WHERE read = 0 AND author != ?1",
            "SELECT DISTINCT group_id FROM group_events WHERE read = 0 AND author != ?1",
        ] {
            let mut st = self.conn.prepare_cached(sql)?;
            let rows = if sql.contains("?1") {
                st.query_map([me], |r| r.get(0))?
                    .collect::<rusqlite::Result<Vec<Vec<u8>>>>()?
            } else {
                st.query_map([], |r| r.get(0))?
                    .collect::<rusqlite::Result<Vec<Vec<u8>>>>()?
            };
            keys.extend(rows);
        }
        let mut out: Vec<ChatKey> = Vec::new();
        for k in keys.iter().filter_map(|k| ChatKey::from_bytes(k)) {
            if !out.contains(&k) {
                out.push(k);
            }
        }
        Ok(out)
    }

    pub fn acks(&self) -> Result<HashMap<PublicKey, Ack>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT peer, seq, seen FROM feed_acks")?;
        let rows = st.query_map([], |r| {
            Ok((
                col_pk(r, 0)?,
                Ack {
                    seq: r.get::<_, i64>(1)? as u64,
                    seen: r.get::<_, i64>(2)? as u64,
                },
            ))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Conversations holding my messages with feed seq in `(from, to]`
    /// (whose ticks may have changed).
    pub fn my_chats_between(&self, from: u64, to: u64) -> Result<Vec<ChatKey>> {
        let me = &self.my_pk.0[..];
        let (a, b) = (from as i64, to as i64);
        let mut keys: Vec<Vec<u8>> = Vec::new();
        let mut st = self.conn.prepare_cached(
            "SELECT DISTINCT d.peer FROM dms d JOIN messages m ON m.id = d.id
             WHERE d.from_me = 1 AND m.seq > ?1 AND m.seq <= ?2",
        )?;
        for r in st.query_map(params![a, b], |r| r.get(0))? {
            keys.push(r?);
        }
        let mut st = self.conn.prepare_cached(
            "SELECT DISTINCT convo FROM chat_items WHERE author = ?1 AND seq > ?2 AND seq <= ?3",
        )?;
        for r in st.query_map(params![me, a, b], |r| r.get(0))? {
            keys.push(r?);
        }
        let mut st = self.conn.prepare_cached(
            "SELECT DISTINCT group_id FROM group_events WHERE author = ?1 AND seq > ?2 AND seq <= ?3",
        )?;
        for r in st.query_map(params![me, a, b], |r| r.get(0))? {
            keys.push(r?);
        }
        let mut out: Vec<ChatKey> = keys.iter().filter_map(|k| ChatKey::from_bytes(k)).collect();
        out.dedup();
        Ok(out)
    }

    /// The newest seq of `author`'s feed among their messages in a private
    /// chat with me (what a read receipt to them covers).
    pub fn latest_seq_from(&self, author: &PublicKey) -> Result<u64> {
        let a = &author.0[..];
        let v1: Option<i64> = self.conn.query_row(
            "SELECT MAX(m.seq) FROM dms d JOIN messages m ON m.id = d.id
             WHERE d.peer = ?1 AND d.from_me = 0",
            [a],
            |r| r.get(0),
        )?;
        let v2: Option<i64> = self.conn.query_row(
            "SELECT MAX(seq) FROM chat_items WHERE convo = ?1 AND author = ?1",
            [a],
            |r| r.get(0),
        )?;
        Ok(v1.unwrap_or(0).max(v2.unwrap_or(0)).max(0) as u64)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use hop_proto::Hash;
    use hop_proto::chat::ChatMessage;

    fn pk(b: u8) -> PublicKey {
        PublicKey([b; 32])
    }

    fn id(n: u8) -> MsgId {
        Hash([n; 32])
    }

    fn entry(n: u8, author: u8, seq: u64, kind: EntryKind) -> ChatEntry {
        ChatEntry {
            id: id(n),
            author: pk(author),
            seq,
            ts: n as i64 * 10,
            sort_ts: n as i64 * 10,
            read: true,
            kind,
        }
    }

    fn msg(text: &str) -> EntryKind {
        EntryKind::Chat(ChatBody::Message(ChatMessage {
            text: text.into(),
            reply_to: None,
            media: vec![],
            shared_post: None,
        }))
    }

    fn react(target: u8, emoji: &str) -> EntryKind {
        EntryKind::Chat(ChatBody::Reaction {
            target: id(target),
            emoji: emoji.into(),
        })
    }

    #[test]
    fn jam_invites_are_items_and_end() {
        let invite = |room: u8| {
            EntryKind::Chat(ChatBody::JamInvite(JamInvite {
                room: [room; 16],
                host: [1; 32],
                title: "Jam".into(),
                token: [9; 16],
            }))
        };
        let entries = vec![
            entry(1, 1, 1, invite(7)),
            entry(2, 2, 1, msg("joining")),
            entry(3, 1, 2, invite(8)),
            // Anyone who hosted last may end it.
            entry(
                4,
                2,
                2,
                EntryKind::Chat(ChatBody::JamEnded { room: [7; 16] }),
            ),
            entry(
                5,
                2,
                3,
                EntryKind::Chat(ChatBody::JamEnded { room: [99; 16] }),
            ),
        ];
        let out = resolve(entries);
        assert_eq!(out.len(), 3, "ended markers are not rows");
        assert_eq!(out[0].jam.as_ref().unwrap().room, [7; 16]);
        assert!(out[0].jam_ended);
        assert!(out[0].text.is_none());
        assert!(out[1].jam.is_none());
        assert_eq!(out[2].jam.as_ref().unwrap().room, [8; 16]);
        assert!(!out[2].jam_ended);
    }

    #[test]
    fn forwarded_labels_count_only_from_the_author() {
        let fwd = |target: u8| EntryKind::Chat(ChatBody::Forwarded { target: id(target) });
        let entries = vec![
            entry(1, 1, 1, msg("forwarded")),
            entry(2, 1, 2, fwd(1)),
            entry(3, 2, 1, msg("theirs")),
            entry(4, 1, 3, fwd(3)), // not mine to label
            entry(5, 1, 4, EntryKind::Text("0.3 text".into())),
            entry(6, 1, 5, fwd(5)),
            entry(7, 1, 6, EntryKind::Event(GroupBody::Rename("x".into()))),
            entry(8, 1, 7, fwd(7)), // events are never forwarded
            entry(9, 1, 8, msg("then unsent")),
            entry(10, 1, 9, fwd(9)),
            entry(
                11,
                1,
                10,
                EntryKind::Chat(ChatBody::Unsend { target: id(9) }),
            ),
            entry(12, 1, 11, fwd(99)), // unknown target
        ];
        let out = resolve(entries);
        assert_eq!(out.len(), 5, "labels are not rows");
        let flags: Vec<bool> = out.iter().map(|i| i.forwarded).collect();
        assert_eq!(flags, vec![true, false, true, false, false]);
    }

    #[test]
    fn app_records_attach_and_cards_need_the_author() {
        let app = |kind: u8, target: u8, data: &[u8]| {
            EntryKind::Chat(ChatBody::App(AppRecord {
                kind,
                target: id(target),
                data: data.to_vec(),
            }))
        };
        let entries = vec![
            entry(1, 1, 1, msg("Maya started tic-tac-toe")),
            entry(2, 1, 2, app(32, 1, b"start")),
            // A move by the other player, then one by the starter (arriving out of order).
            entry(4, 1, 4, app(43, 1, b"m2")),
            entry(3, 2, 1, app(43, 1, b"m1")),
            // Someone else's card record never makes my message a card.
            entry(5, 1, 3, EntryKind::Text("0.3 text".into())),
            entry(6, 2, 2, app(30, 5, b"list")),
            // A card record on an event or an unknown target is dropped.
            entry(7, 1, 5, EntryKind::Event(GroupBody::Rename("x".into()))),
            entry(8, 1, 6, app(31, 7, b"x")),
            entry(9, 1, 7, app(31, 99, b"x")),
            // A second card record keeps the first kind.
            entry(10, 1, 8, app(33, 1, b"again")),
            // A plain-text (0.3) message can be a card too.
            entry(11, 2, 3, EntryKind::Text("Kenji made a list".into())),
            entry(12, 2, 4, app(30, 11, b"groceries")),
        ];
        let out = resolve(entries);
        assert_eq!(out.len(), 4, "records are not rows");
        let card = &out[0];
        assert_eq!(card.app_card, Some(32));
        let data: Vec<&[u8]> = card.apps.iter().map(|a| a.data.as_slice()).collect();
        assert_eq!(data, vec![&b"start"[..], b"m1", b"m2", b"again"]);
        assert_eq!(card.apps[1].author, pk(2));
        assert_eq!(out[1].app_card, None, "not the author's card");
        assert_eq!(out[1].apps.len(), 1);
        assert_eq!(out[2].app_card, None, "events are never cards");
        assert!(out[2].apps.is_empty());
        assert_eq!(out[3].app_card, Some(30));
    }

    #[test]
    fn unsending_a_card_removes_its_records() {
        let entries = vec![
            entry(1, 1, 1, msg("card")),
            entry(
                2,
                1,
                2,
                EntryKind::Chat(ChatBody::App(AppRecord {
                    kind: 30,
                    target: id(1),
                    data: vec![1],
                })),
            ),
            entry(3, 1, 3, EntryKind::Chat(ChatBody::Unsend { target: id(1) })),
        ];
        let out = resolve(entries);
        assert!(out[0].removed);
        assert_eq!(out[0].app_card, None);
        assert!(out[0].apps.is_empty());
    }

    #[test]
    fn latest_reaction_per_person_wins() {
        let entries = vec![
            entry(1, 1, 1, EntryKind::Text("hello".into())),
            entry(2, 2, 5, react(1, "a")),
            entry(3, 2, 7, react(1, "b")), // replaces a
            entry(4, 3, 2, react(1, "c")),
            entry(5, 3, 3, react(1, "")), // removes c
            entry(6, 4, 9, react(1, "d")),
            entry(7, 4, 8, react(1, "older")), // arrives later, older seq: ignored
            entry(8, 5, 1, react(99, "x")),    // unknown target
        ];
        let out = resolve(entries);
        assert_eq!(out.len(), 1);
        assert_eq!(
            out[0].reactions,
            vec![(pk(2), "b".to_string()), (pk(4), "d".to_string())]
        );
    }

    #[test]
    fn edits_and_unsends_resolve_by_author_and_order() {
        let entries = vec![
            entry(1, 1, 1, msg("first")),
            entry(2, 2, 1, msg("theirs")),
            entry(
                3,
                1,
                3,
                EntryKind::Chat(ChatBody::Edit {
                    target: id(1),
                    text: "second".into(),
                }),
            ),
            entry(
                4,
                1,
                2,
                EntryKind::Chat(ChatBody::Edit {
                    target: id(1),
                    text: "older edit".into(),
                }),
            ),
            // Someone else cannot edit or unsend my message.
            entry(
                5,
                2,
                4,
                EntryKind::Chat(ChatBody::Edit {
                    target: id(1),
                    text: "hijack".into(),
                }),
            ),
            entry(6, 1, 5, EntryKind::Chat(ChatBody::Unsend { target: id(2) })),
            // They unsend their own, then try to edit it: removal is final.
            entry(7, 2, 6, EntryKind::Chat(ChatBody::Unsend { target: id(2) })),
            entry(
                8,
                2,
                7,
                EntryKind::Chat(ChatBody::Edit {
                    target: id(2),
                    text: "back".into(),
                }),
            ),
            entry(9, 1, 6, react(2, "x")),
        ];
        let out = resolve(entries);
        assert_eq!(out.len(), 2);
        assert_eq!(out[0].text.as_deref(), Some("second"));
        assert!(out[0].edited && !out[0].removed);
        assert!(out[1].removed);
        assert_eq!(out[1].text, None);
        assert!(out[1].reactions.is_empty());
    }

    #[test]
    fn events_are_not_editable_and_order_is_by_time() {
        let entries = vec![
            entry(2, 1, 2, EntryKind::Text("later".into())),
            entry(1, 1, 1, EntryKind::Event(GroupBody::Rename("x".into()))),
            entry(
                3,
                1,
                3,
                EntryKind::Chat(ChatBody::Edit {
                    target: id(1),
                    text: "no".into(),
                }),
            ),
            entry(4, 1, 4, EntryKind::Chat(ChatBody::Unsend { target: id(1) })),
        ];
        let out = resolve(entries);
        assert_eq!(out[0].event, Some(GroupBody::Rename("x".into())));
        assert!(!out[0].removed && !out[0].edited);
        assert_eq!(out[1].text.as_deref(), Some("later"));
    }

    #[test]
    fn tick_inference() {
        let (bob, carol, pub_) = (pk(2), pk(3), pk(9));
        let mut acks = HashMap::new();
        assert_eq!(tick(5, &[bob], &acks, None), Tick::Pending);
        acks.insert(pub_, Ack { seq: 5, seen: 0 });
        assert_eq!(tick(5, &[bob], &acks, None), Tick::Sent);
        assert_eq!(tick(6, &[bob], &acks, None), Tick::Pending);
        acks.insert(bob, Ack { seq: 7, seen: 0 });
        assert_eq!(tick(5, &[bob], &acks, None), Tick::Delivered);
        assert_eq!(tick(6, &[bob], &acks, None), Tick::Delivered);
        acks.insert(bob, Ack { seq: 7, seen: 6 });
        assert_eq!(tick(6, &[bob], &acks, None), Tick::Seen);
        assert_eq!(tick(7, &[bob], &acks, None), Tick::Delivered);
        // Groups: delivered when every member holds it; private receipts
        // never make a group message seen.
        let mut gseen = HashMap::new();
        assert_eq!(tick(5, &[bob, carol], &acks, Some(&gseen)), Tick::Sent);
        acks.insert(carol, Ack { seq: 5, seen: 5 });
        assert_eq!(tick(5, &[bob, carol], &acks, Some(&gseen)), Tick::Delivered);
        assert_eq!(tick(5, &[bob], &acks, Some(&gseen)), Tick::Delivered);
        // Seen once every member has read the group that far.
        gseen.insert(bob, 5);
        assert_eq!(tick(5, &[bob, carol], &acks, Some(&gseen)), Tick::Delivered);
        gseen.insert(carol, 6);
        assert_eq!(tick(5, &[bob, carol], &acks, Some(&gseen)), Tick::Seen);
        assert_eq!(tick(6, &[bob, carol], &acks, Some(&gseen)), Tick::Delivered);
        // A seen receipt implies delivery.
        let mut only_seen = HashMap::new();
        only_seen.insert(bob, Ack { seq: 0, seen: 4 });
        assert_eq!(tick(4, &[bob], &only_seen, None), Tick::Seen);
        let mut g = HashMap::new();
        g.insert(bob, 4);
        assert_eq!(tick(4, &[bob], &HashMap::new(), Some(&g)), Tick::Seen);
    }
}
