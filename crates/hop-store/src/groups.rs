//! Group chats: decrypted group events and the membership they imply.
//!
//! Every readable `GroupMsg` is stored as an event. Membership is not stored;
//! it is recomputed by replaying a group's events in (ts, author, seq) order
//! (the founding `Create` always first), so every member converges to the
//! same state whatever order the events arrived in.

use std::collections::HashSet;

use hop_proto::group::{GroupBody, GroupId, GroupPlain, MAX_GROUP_MEMBERS};
use hop_proto::{Message, MsgId, PublicKey};
use rusqlite::{Connection, params};

use crate::{Ingested, NotifKind, Result, Store, col_hash, col_pk};

/// A stored, decrypted group message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupEvent {
    pub id: MsgId,
    pub author: PublicKey,
    pub seq: u64,
    pub ts: i64,
    pub sort_ts: i64,
    pub body: GroupBody,
    pub read: bool,
}

/// Membership and name of a group after replaying its events.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupState {
    pub id: GroupId,
    pub admin: PublicKey,
    pub name: String,
    /// Current members, in the order they joined (admin first).
    pub members: Vec<PublicKey>,
    /// Number of applied membership changes.
    pub epoch: u32,
}

/// Replays `events` (any order). Returns the final state and, for each
/// accepted event, its index in `events`, in replay order.
pub(crate) fn replay(gid: &GroupId, events: &[GroupEvent]) -> (Option<GroupState>, Vec<usize>) {
    let (state, accepted, _) = replay_full(gid, events, &[]);
    (state, accepted)
}

/// chat: [`replay`] with 0.4 chat items interleaved. `chats` holds each chat
/// item's `(ts, author, seq)`; like text, an item is accepted only if its
/// author is a member at that point of the replay. Returns the indices of
/// accepted chat items too (in replay order).
pub(crate) fn replay_full(
    gid: &GroupId,
    events: &[GroupEvent],
    chats: &[(i64, PublicKey, u64)],
) -> (Option<GroupState>, Vec<usize>, Vec<usize>) {
    // Entries: (is_chat, index). Sorted by (ts, author, seq).
    let key = |e: &(bool, usize)| -> (i64, PublicKey, u64) {
        if e.0 {
            chats[e.1]
        } else {
            let x = &events[e.1];
            (x.ts, x.author, x.seq)
        }
    };
    let mut order: Vec<(bool, usize)> = (0..events.len())
        .map(|i| (false, i))
        .chain((0..chats.len()).map(|i| (true, i)))
        .collect();
    order.sort_by_key(|e| key(e));
    // The founding Create (ids are bound to the admin, so only the admin's
    // Create can match; if the admin sent several, the earliest wins).
    let create = order
        .iter()
        .find(|e| !e.0 && matches!(events[e.1].body, GroupBody::Create { .. }))
        .map(|e| e.1);
    let Some(ci) = create else {
        return (None, Vec::new(), Vec::new());
    };
    let mut state = match &events[ci].body {
        GroupBody::Create { name, members, .. } => {
            let mut m = vec![events[ci].author];
            for p in members {
                if !m.contains(p) && m.len() < MAX_GROUP_MEMBERS {
                    m.push(*p);
                }
            }
            GroupState {
                id: *gid,
                admin: events[ci].author,
                name: name.clone(),
                members: m,
                epoch: 0,
            }
        }
        _ => return (None, Vec::new(), Vec::new()),
    };
    let mut accepted = vec![ci];
    let mut accepted_chats = Vec::new();
    for (is_chat, i) in order {
        if is_chat {
            if state.members.contains(&chats[i].1) {
                accepted_chats.push(i);
            }
            continue;
        }
        if i == ci {
            continue;
        }
        let e = &events[i];
        let is_member = state.members.contains(&e.author);
        let is_admin = e.author == state.admin && is_member;
        let ok = match &e.body {
            GroupBody::Create { .. } => false,
            GroupBody::Text(_) => is_member,
            GroupBody::AddMembers(list) if is_admin => {
                let mut changed = false;
                for p in list {
                    if !state.members.contains(p) && state.members.len() < MAX_GROUP_MEMBERS {
                        state.members.push(*p);
                        changed = true;
                    }
                }
                changed
            }
            GroupBody::RemoveMembers(list) if is_admin => {
                let before = state.members.len();
                state
                    .members
                    .retain(|m| *m == state.admin || !list.contains(m));
                state.members.len() != before
            }
            GroupBody::Rename(name) if is_admin => {
                state.name = name.clone();
                true
            }
            GroupBody::Leave if is_member => {
                state.members.retain(|m| *m != e.author);
                true
            }
            _ => false,
        };
        if ok {
            if !matches!(e.body, GroupBody::Text(_)) {
                state.epoch = state.epoch.saturating_add(1);
            }
            accepted.push(i);
        }
    }
    (Some(state), accepted, accepted_chats)
}

pub(crate) fn load_events(conn: &Connection, gid: &GroupId) -> Result<Vec<GroupEvent>> {
    let mut st = conn.prepare_cached(
        "SELECT id, author, seq, ts, sort_ts, body, read FROM group_events WHERE group_id = ?1",
    )?;
    let rows = st.query_map([&gid[..]], |r| {
        let body: Vec<u8> = r.get(5)?;
        Ok((
            col_hash(r, 0)?,
            col_pk(r, 1)?,
            r.get::<_, i64>(2)? as u64,
            r.get::<_, i64>(3)?,
            r.get::<_, i64>(4)?,
            body,
            r.get::<_, i64>(6)? != 0,
        ))
    })?;
    let mut out = Vec::new();
    for row in rows {
        let (id, author, seq, ts, sort_ts, body, read) = row?;
        // Bodies were validated before storing; skip anything unreadable.
        if let Ok(body) = postcard::from_bytes::<GroupBody>(&body) {
            out.push(GroupEvent {
                id,
                author,
                seq,
                ts,
                sort_ts,
                body,
                read,
            });
        }
    }
    Ok(out)
}

pub(crate) fn state_of(conn: &Connection, gid: &GroupId) -> Result<Option<GroupState>> {
    Ok(replay(gid, &load_events(conn, gid)?).0)
}

/// Stores a decrypted group message and reports what it changed.
pub(crate) fn record_event(
    tx: &Connection,
    my_pk: PublicKey,
    msg: &Message,
    sort_ts: i64,
    plain: &GroupPlain,
    out: &mut Ingested,
) -> Result<()> {
    let gid = plain.group_id;
    let was_member = state_of(tx, &gid)?.is_some_and(|s| s.members.contains(&my_pk));
    let body = postcard::to_allocvec(&plain.body)
        .map_err(|e| crate::sql_err(&format!("group body: {e}")))?;
    tx.execute(
        "INSERT OR IGNORE INTO group_events (id, group_id, author, seq, ts, sort_ts, body, read)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
        params![
            &msg.id.0[..],
            &gid[..],
            &msg.author.0[..],
            msg.seq as i64,
            msg.ts,
            sort_ts,
            body,
            (msg.author == my_pk) as i64
        ],
    )?;
    out.group = Some(gid);
    let is_member = state_of(tx, &gid)?.is_some_and(|s| s.members.contains(&my_pk));
    if !matches!(plain.body, GroupBody::Text(_)) {
        // Membership may have changed: the replication set follows members.
        out.graph_changed = true;
    }
    if is_member && !was_member && msg.author != my_pk {
        out.group_joined = true;
        // The 16-byte group id stands in for the post (keeps one per group).
        out.notified |= add_notif_group(tx, &msg.author, &gid, sort_ts)?;
    }
    Ok(())
}

fn add_notif_group(tx: &Connection, actor: &PublicKey, gid: &GroupId, ts: i64) -> Result<bool> {
    Ok(tx.execute(
        "INSERT OR IGNORE INTO notifications (kind, actor, post, ts, read)
         VALUES (?1, ?2, ?3, ?4, 0)",
        params![
            NotifKind::GroupMessage as u8 as i64,
            &actor.0[..],
            &gid[..],
            ts
        ],
    )? > 0)
}

impl Store {
    /// Every group I hold events of (member now or formerly).
    pub fn group_ids(&self) -> Result<Vec<GroupId>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT DISTINCT group_id FROM group_events")?;
        let rows = st.query_map([], |r| {
            let b: Vec<u8> = r.get(0)?;
            b.try_into().map_err(|_| crate::bad_blob("group id"))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn group_state(&self, gid: &GroupId) -> Result<Option<GroupState>> {
        state_of(&self.conn, gid)
    }

    /// Accepted events of a group in replay order (the last `limit`).
    pub fn group_timeline(&self, gid: &GroupId, limit: u32) -> Result<Vec<GroupEvent>> {
        let events = load_events(&self.conn, gid)?;
        let (_, accepted) = replay(gid, &events);
        let skip = accepted.len().saturating_sub(limit as usize);
        Ok(accepted
            .into_iter()
            .skip(skip)
            .map(|i| events[i].clone())
            .collect())
    }

    /// Unread accepted text messages from others.
    pub fn group_unread(&self, gid: &GroupId) -> Result<u32> {
        let events = load_events(&self.conn, gid)?;
        let (_, accepted) = replay(gid, &events);
        Ok(accepted
            .into_iter()
            .filter(|&i| {
                let e = &events[i];
                !e.read && e.author != self.my_pk && matches!(e.body, GroupBody::Text(_))
            })
            .count() as u32)
    }

    pub fn mark_group_read(&mut self, gid: &GroupId) -> Result<()> {
        self.conn.execute(
            "UPDATE group_events SET read = 1 WHERE group_id = ?1 AND read = 0",
            [&gid[..]],
        )?;
        Ok(())
    }

    /// Members of every group I am currently in (excluding me).
    pub fn group_member_feeds(&self) -> Result<Vec<PublicKey>> {
        let mut out = Vec::new();
        let mut seen = HashSet::new();
        for gid in self.group_ids()? {
            if let Some(s) = self.group_state(&gid)?
                && s.members.contains(&self.my_pk)
            {
                for m in s.members {
                    if m != self.my_pk && seen.insert(m) {
                        out.push(m);
                    }
                }
            }
        }
        Ok(out)
    }

    /// My most recent group message (raw) in a group `peer` is a member of,
    /// for a direct-delivery hint.
    pub fn my_group_msg_for(&self, peer: &PublicKey) -> Result<Option<Vec<u8>>> {
        let mut best: Option<(i64, MsgId)> = None;
        for gid in self.group_ids()? {
            let Some(s) = self.group_state(&gid)? else {
                continue;
            };
            if !s.members.contains(peer) {
                continue;
            }
            for e in load_events(&self.conn, &gid)? {
                if e.author == self.my_pk && best.is_none_or(|(t, _)| e.sort_ts > t) {
                    best = Some((e.sort_ts, e.id));
                }
            }
        }
        match best {
            Some((_, id)) => Ok(self.message(&id)?.map(|m| m.raw)),
            None => Ok(None),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ev(author: u8, ts: i64, body: GroupBody) -> GroupEvent {
        GroupEvent {
            id: hop_proto::Hash([ts as u8; 32]),
            author: PublicKey([author; 32]),
            seq: ts as u64,
            ts,
            sort_ts: ts,
            body,
            read: false,
        }
    }

    fn pk(b: u8) -> PublicKey {
        PublicKey([b; 32])
    }

    #[test]
    fn replay_rules() {
        let gid = [0u8; 16];
        let create = GroupBody::Create {
            name: "g".into(),
            salt: [0; 16],
            members: vec![pk(2), pk(3)],
        };
        let events = vec![
            ev(3, 50, GroupBody::Text("early by clock skew".into())),
            ev(1, 100, create),
            ev(2, 110, GroupBody::Text("hi".into())),
            ev(4, 120, GroupBody::Text("outsider".into())),
            ev(2, 130, GroupBody::AddMembers(vec![pk(4)])), // not admin
            ev(1, 140, GroupBody::AddMembers(vec![pk(4)])),
            ev(4, 150, GroupBody::Text("now in".into())),
            ev(1, 160, GroupBody::RemoveMembers(vec![pk(2), pk(1)])), // admin stays
            ev(2, 170, GroupBody::Text("removed".into())),
            ev(3, 180, GroupBody::Rename("nope".into())),
            ev(1, 190, GroupBody::Rename("Hikers".into())),
            ev(3, 200, GroupBody::Leave),
            ev(3, 210, GroupBody::Text("gone".into())),
        ];
        let (state, acc) = replay(&gid, &events);
        let s = state.unwrap();
        assert_eq!(s.admin, pk(1));
        assert_eq!(s.name, "Hikers");
        assert_eq!(s.members, vec![pk(1), pk(4)]);
        let texts: Vec<_> = acc
            .iter()
            .filter_map(|&i| match &events[i].body {
                GroupBody::Text(t) => Some(t.as_str()),
                _ => None,
            })
            .collect();
        assert_eq!(texts, vec!["early by clock skew", "hi", "now in"]);
        assert_eq!(s.epoch, 4);
        // Order of arrival does not matter.
        let mut rev = events.clone();
        rev.reverse();
        assert_eq!(replay(&gid, &rev).0.unwrap(), s);
        // No Create: nothing.
        assert!(replay(&gid, &events[2..3]).0.is_none());
    }
}
