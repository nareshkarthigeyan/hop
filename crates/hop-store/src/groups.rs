//! Group chats: decrypted group events and the membership they imply.
//!
//! Every readable `GroupMsg` is stored as an event. Membership is not stored;
//! it is recomputed by replaying a group's events in (ts, author, seq) order
//! (the founding `Create` always first), so every member converges to the
//! same state whatever order the events arrived in.

use std::collections::HashSet;

use hop_proto::chat::ChatMedia;
use hop_proto::group::{
    GroupBody, GroupId, GroupPlain, GroupSettings, GroupSnapshot, MAX_GROUP_MEMBERS,
};
use hop_proto::group_link::{GroupLink, LinkId};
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

/// Membership, roles, info and settings of a group after replaying its
/// events.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GroupState {
    pub id: GroupId,
    /// Who founded it (the `Create` author). The only admin 0.5 apps know.
    pub founder: PublicKey,
    /// The founding salt (with `founder`, it gives the group id).
    pub salt: [u8; 16],
    /// The owner: the founder until ownership moves (a transfer, or the
    /// owner leaving).
    pub owner: PublicKey,
    /// Admins besides the owner, longest-serving first. Always members.
    pub admins: Vec<PublicKey>,
    pub name: String,
    pub description: String,
    pub photo: Option<ChatMedia>,
    /// Who set the current photo (where to fetch it from first).
    pub photo_by: Option<PublicKey>,
    pub settings: GroupSettings,
    /// Current members, in the order they joined (founder first).
    pub members: Vec<PublicKey>,
    /// Number of applied membership changes.
    pub epoch: u32,
    /// Something only 0.6 understands was applied (roles, info, settings,
    /// or a change by someone other than the founder): 0.5 apps see this
    /// group differently.
    pub uses_06: bool,
    /// 0.8: the group's current invite link (the latest an admin shared,
    /// unless revoked). Only phones that got the `InviteLink` event know it.
    pub link: Option<ActiveLink>,
    /// profile (#97): an admin made the group public (listed for people
    /// around the admins). Private by default.
    pub public: bool,
    /// 0.8: join requests waiting for an admin, oldest first. Only the
    /// admins a link names receive requests.
    pub join_requests: Vec<JoinRequest>,
}

/// 0.8: a group's current invite link.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ActiveLink {
    pub link: GroupLink,
    /// The signed token (what the code encodes).
    pub token: Vec<u8>,
    /// When it was shared (the `InviteLink` event's time).
    pub ts: i64,
    /// People who joined through it: requesters later added by an admin.
    pub uses: u32,
}

/// 0.8: someone asked to join through the group's link.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct JoinRequest {
    pub from: PublicKey,
    /// The `JoinRequest` message.
    pub id: MsgId,
    pub ts: i64,
    pub link: LinkId,
    /// The link asks an admin to approve (otherwise any admin's phone adds
    /// the person by itself).
    pub approval: bool,
}

impl ActiveLink {
    /// The link still lets people in at `now_ms`.
    pub fn open_at(&self, now_ms: i64) -> bool {
        !self.link.expired_at(now_ms) && (self.link.max_uses == 0 || self.uses < self.link.max_uses)
    }
}

impl GroupState {
    /// What a 0.6 `Welcome` carries: this state, for people about to join.
    pub fn snapshot(&self) -> GroupSnapshot {
        GroupSnapshot {
            founder: self.founder,
            salt: self.salt,
            name: self.name.clone(),
            members: self.members.clone(),
            owner: self.owner,
            admins: self.admins.clone(),
            description: self.description.clone(),
            photo: self.photo.clone(),
            settings: self.settings,
            epoch: self.epoch,
        }
    }

    pub fn is_member(&self, pk: &PublicKey) -> bool {
        self.members.contains(pk)
    }

    /// Owner or admin, and a member.
    pub fn is_admin(&self, pk: &PublicKey) -> bool {
        self.is_member(pk) && (*pk == self.owner || self.admins.contains(pk))
    }

    pub fn can_add(&self, pk: &PublicKey) -> bool {
        self.is_admin(pk) || (self.is_member(pk) && self.settings.members_can_add)
    }

    /// May change the name, photo and description.
    pub fn can_edit(&self, pk: &PublicKey) -> bool {
        self.is_admin(pk) || (self.is_member(pk) && self.settings.members_can_edit)
    }

    pub fn can_send(&self, pk: &PublicKey) -> bool {
        self.is_member(pk) && (!self.settings.admins_only_send || self.is_admin(pk))
    }

    /// May remove `target`: admins remove members; only the owner removes
    /// admins; nobody removes the owner.
    pub fn can_remove(&self, by: &PublicKey, target: &PublicKey) -> bool {
        self.is_admin(by)
            && *target != self.owner
            && self.is_member(target)
            && (*by == self.owner || !self.admins.contains(target))
    }

    fn drop_member(&mut self, pk: &PublicKey) {
        self.members.retain(|m| m != pk);
        self.admins.retain(|m| m != pk);
        if *pk == self.owner {
            // The longest-serving admin, else the earliest-joined member.
            if let Some(next) = self.admins.first().copied() {
                self.admins.remove(0);
                self.owner = next;
            } else if let Some(next) = self.members.first().copied() {
                self.owner = next;
            }
        }
    }

    /// Applies a membership or management event by `author`. Returns whether
    /// it was accepted.
    fn apply(&mut self, author: &PublicKey, body: &GroupBody) -> bool {
        let is_owner = *author == self.owner && self.is_member(author);
        let ok = match body {
            GroupBody::Create { .. } => false,
            GroupBody::Text(_) => self.can_send(author),
            GroupBody::AddMembers(list) if self.can_add(author) => {
                let mut changed = false;
                for p in list {
                    if !self.members.contains(p) && self.members.len() < MAX_GROUP_MEMBERS {
                        self.members.push(*p);
                        changed = true;
                    }
                }
                changed
            }
            GroupBody::RemoveMembers(list) if self.is_admin(author) => {
                let gone: Vec<PublicKey> = list
                    .iter()
                    .filter(|t| self.can_remove(author, t))
                    .copied()
                    .collect();
                for g in &gone {
                    self.drop_member(g);
                }
                !gone.is_empty()
            }
            GroupBody::Rename(name) if self.can_edit(author) => {
                self.name = name.clone();
                true
            }
            GroupBody::Leave if self.is_member(author) => {
                self.drop_member(author);
                true
            }
            GroupBody::Promote(list) if is_owner => {
                let mut changed = false;
                for p in list {
                    if self.is_member(p) && *p != self.owner && !self.admins.contains(p) {
                        self.admins.push(*p);
                        changed = true;
                    }
                }
                changed
            }
            GroupBody::Demote(list) if self.is_admin(author) => {
                let before = self.admins.len();
                let author = *author;
                self.admins
                    .retain(|a| !(list.contains(a) && (is_owner || *a == author)));
                self.admins.len() != before
            }
            GroupBody::TransferOwnership(to) if is_owner => {
                if *to == self.owner || !self.is_member(to) {
                    false
                } else {
                    self.admins.retain(|a| a != to);
                    self.admins.insert(0, self.owner);
                    self.owner = *to;
                    true
                }
            }
            GroupBody::SetDescription(d) if self.can_edit(author) => {
                self.description = d.clone();
                true
            }
            GroupBody::SetPhoto(p) if self.can_edit(author) => {
                self.photo = p.clone();
                self.photo_by = p.as_ref().map(|_| *author);
                true
            }
            GroupBody::SetSettings(st) if self.is_admin(author) => {
                self.settings = *st;
                true
            }
            _ => false,
        };
        if ok && !matches!(body, GroupBody::Text(_)) {
            self.epoch = self.epoch.saturating_add(1);
            let old_kind = matches!(
                body,
                GroupBody::AddMembers(_)
                    | GroupBody::RemoveMembers(_)
                    | GroupBody::Rename(_)
                    | GroupBody::Leave
            );
            if !old_kind || (*author != self.founder && !matches!(body, GroupBody::Leave)) {
                self.uses_06 = true;
            }
        }
        ok
    }
}

/// Replays `events` (any order) as `me` sees them. Returns the final state
/// and, for each accepted event, its index in `events`, in replay order.
pub(crate) fn replay(
    gid: &GroupId,
    events: &[GroupEvent],
    me: &PublicKey,
) -> (Option<GroupState>, Vec<usize>) {
    let (state, accepted, _) = replay_full(gid, events, &[], me);
    (state, accepted)
}

/// A 0.4 chat item as replay sees it: `(ts, author, seq, is_message)`.
/// `is_message` is false for annotations (reactions, edits, unsends).
pub(crate) type ChatSlot = (i64, PublicKey, u64, bool);

fn from_create(gid: &GroupId, author: PublicKey, body: &GroupBody) -> Option<GroupState> {
    let GroupBody::Create {
        name,
        members,
        salt,
    } = body
    else {
        return None;
    };
    let mut m = vec![author];
    for p in members {
        if !m.contains(p) && m.len() < MAX_GROUP_MEMBERS {
            m.push(*p);
        }
    }
    Some(GroupState {
        id: *gid,
        founder: author,
        salt: *salt,
        owner: author,
        admins: Vec::new(),
        name: name.clone(),
        description: String::new(),
        photo: None,
        photo_by: None,
        settings: GroupSettings::default(),
        members: m,
        epoch: 0,
        uses_06: false,
        link: None,
        join_requests: Vec::new(),
        public: false,
    })
}

fn from_welcome(gid: &GroupId, author: PublicKey, w: &GroupSnapshot) -> GroupState {
    let uses_06 = w.owner != w.founder
        || !w.admins.is_empty()
        || w.settings != GroupSettings::default()
        || !w.description.is_empty()
        || w.photo.is_some();
    GroupState {
        id: *gid,
        founder: w.founder,
        salt: w.salt,
        owner: w.owner,
        admins: w.admins.clone(),
        name: w.name.clone(),
        description: w.description.clone(),
        photo: w.photo.clone(),
        photo_by: w.photo.as_ref().map(|_| author),
        settings: w.settings,
        members: w.members.clone(),
        epoch: w.epoch,
        uses_06,
        link: None,
        join_requests: Vec::new(),
        public: false,
    }
}

/// 0.8: applies an invite-link event (link, revocation, join request).
/// These never change membership and are never "accepted" timeline
/// events, so 0.7 phones (which cannot read them) agree on who is in.
/// Returns false if `body` is not one.
fn apply_link_event(gid: &GroupId, s: &mut GroupState, e: &GroupEvent) -> bool {
    match &e.body {
        GroupBody::InviteLink(token) => {
            if s.is_admin(&e.author)
                && let Ok(link) = GroupLink::verify(token)
                && link.group == *gid
                && link.admin == e.author
            {
                s.link = Some(ActiveLink {
                    link,
                    token: token.clone(),
                    ts: e.ts,
                    uses: 0,
                });
            }
            true
        }
        GroupBody::SetPublic(p) => {
            if s.is_admin(&e.author) {
                s.public = *p;
            }
            true
        }
        GroupBody::RevokeInviteLink(id) => {
            if s.is_admin(&e.author) && s.link.as_ref().is_some_and(|l| l.link.id == *id) {
                s.link = None;
            }
            true
        }
        GroupBody::JoinRequest(token) => {
            let ok = !s.is_member(&e.author)
                && GroupLink::verify(token).is_ok_and(|l| {
                    l.group == *gid
                        && s.link
                            .as_ref()
                            .is_some_and(|cur| cur.link.id == l.id && cur.open_at(e.ts))
                });
            if ok && let Some(cur) = &s.link {
                s.join_requests.retain(|r| r.from != e.author);
                s.join_requests.push(JoinRequest {
                    from: e.author,
                    id: e.id,
                    ts: e.ts,
                    link: cur.link.id,
                    approval: cur.link.approval,
                });
            }
            true
        }
        _ => false,
    }
}

/// 0.8: requests whose sender is now a member are done; each counts as a
/// use of the current link if it came through it.
fn settle_requests(s: &mut GroupState) {
    let members = s.members.clone();
    let current = s.link.as_ref().map(|l| l.link.id);
    let mut used = 0u32;
    s.join_requests.retain(|r| {
        if members.contains(&r.from) {
            if Some(r.link) == current {
                used += 1;
            }
            false
        } else {
            true
        }
    });
    if let Some(l) = s.link.as_mut() {
        l.uses = l.uses.saturating_add(used);
    }
}

/// chat: [`replay`] with 0.4 chat items interleaved. Like text, an item is
/// accepted only if its author is a member at that point of the replay; in
/// announcement mode new messages count only from admins (annotations, such
/// as reactions, from every member). Returns the indices of accepted chat
/// items too (in replay order).
///
/// The state starts at the founding `Create` (the founder's earliest; ids
/// are bound to the founder, so nobody else can found the group). Someone
/// added later never sees the `Create`, so for them it starts at the first
/// 0.6 `Welcome` they got; a `Welcome` also resets the state of someone who
/// was out of the group (removed or left) and is being added back, since
/// they missed what happened meanwhile. Nobody else is affected by one.
pub(crate) fn replay_full(
    gid: &GroupId,
    events: &[GroupEvent],
    chats: &[ChatSlot],
    me: &PublicKey,
) -> (Option<GroupState>, Vec<usize>, Vec<usize>) {
    // Entries: (is_chat, index). Sorted by (ts, author, seq).
    let key = |e: &(bool, usize)| -> (i64, PublicKey, u64) {
        if e.0 {
            let c = chats[e.1];
            (c.0, c.1, c.2)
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
    let create = order
        .iter()
        .find(|e| !e.0 && matches!(events[e.1].body, GroupBody::Create { .. }))
        .map(|e| e.1);
    let mut state = create.and_then(|ci| from_create(gid, events[ci].author, &events[ci].body));
    let mut accepted: Vec<usize> = create.into_iter().collect();
    let mut accepted_chats = Vec::new();
    for (is_chat, i) in order {
        if is_chat {
            let (_, author, _, is_message) = chats[i];
            let ok = state.as_ref().is_some_and(|s| {
                if is_message {
                    s.can_send(&author)
                } else {
                    s.is_member(&author)
                }
            });
            if ok {
                accepted_chats.push(i);
            }
            continue;
        }
        if Some(i) == create {
            continue;
        }
        let e = &events[i];
        if let GroupBody::Welcome(w) = &e.body {
            let fresh = state.as_ref().is_none_or(|s| !s.is_member(me));
            if fresh && e.author != *me && w.members.contains(&e.author) {
                state = Some(from_welcome(gid, e.author, w));
            }
            continue;
        }
        if let Some(s) = state.as_mut() {
            if apply_link_event(gid, s, e) {
                continue;
            }
            if s.apply(&e.author, &e.body) {
                accepted.push(i);
                if !s.join_requests.is_empty() {
                    settle_requests(s);
                }
            }
        }
    }
    (state, accepted, accepted_chats)
}

/// The accepted event that last made `peer` a member (a `Create` or
/// `AddMembers` naming it).
fn joined_by<'a>(
    events: &'a [GroupEvent],
    accepted: &[usize],
    peer: &PublicKey,
) -> Option<&'a GroupEvent> {
    accepted
        .iter()
        .rev()
        .map(|&i| &events[i])
        .find(|e| match &e.body {
            GroupBody::Create { members, .. } => members.contains(peer),
            GroupBody::AddMembers(list) => list.contains(peer),
            _ => false,
        })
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

pub(crate) fn state_of(
    conn: &Connection,
    gid: &GroupId,
    me: &PublicKey,
) -> Result<Option<GroupState>> {
    Ok(replay(gid, &load_events(conn, gid)?, me).0)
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
    // Deleted on this phone: nothing from before the deletion comes back.
    if crate::chat::deleted_before(tx, &gid, sort_ts)? {
        return Ok(());
    }
    let before = state_of(tx, &gid, &my_pk)?;
    // 0.8: a join request only matters to an admin of a group it holds. My
    // own requests (I am not in the group yet) are kept as pending joins
    // instead, so a group I only asked to join never shows up as a chat.
    if matches!(plain.body, GroupBody::JoinRequest(_)) && (msg.author == my_pk || before.is_none())
    {
        return Ok(());
    }
    let was_member = before.is_some_and(|s| s.members.contains(&my_pk));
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
    let state = state_of(tx, &gid, &my_pk)?;
    let is_member = state.as_ref().is_some_and(|s| s.members.contains(&my_pk));
    // 0.6: a group photo is an encrypted chat-media blob. Fetch (and pin) it
    // like a chat attachment once replay makes it the group's photo, whatever
    // order the events arrived in.
    if is_member
        && let Some(s) = &state
        && let (Some(m), Some(by)) = (&s.photo, s.photo_by)
    {
        let new = tx.execute(
            "INSERT OR IGNORE INTO chat_media (hash, key, size, author) VALUES (?1, ?2, ?3, ?4)",
            params![&m.hash[..], &m.key[..], m.size as i64, &by.0[..]],
        )? > 0;
        if new && by != my_pk {
            out.chat_media.push((m.hash, m.size));
        }
    }
    if !matches!(plain.body, GroupBody::Text(_)) {
        // Membership may have changed: the replication set follows members.
        out.graph_changed = true;
    }
    if let GroupBody::JoinRequest(_) = &plain.body
        && is_member
        && state
            .as_ref()
            .is_some_and(|s| s.is_admin(&my_pk) && s.join_requests.iter().any(|r| r.id == msg.id))
    {
        out.join_request = true;
    }
    if is_member && !was_member {
        // 0.8: in, so no longer waiting to join.
        tx.execute("DELETE FROM pending_group_joins WHERE grp = ?1", [&gid[..]])?;
    }
    if is_member && !was_member && msg.author != my_pk {
        out.group_joined = true;
        // The 16-byte group id stands in for the post (keeps one per group).
        out.notified |= add_notif_group(tx, &msg.author, &gid, sort_ts)?;
    }
    Ok(())
}

/// Why I am not (or no longer) in a group.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum GroupExit {
    /// I left.
    Left,
    /// An admin removed me.
    Removed { by: PublicKey },
    /// Not a member, and never left or was removed as far as this phone
    /// knows (e.g. I only hold a message sealed to me before I was added).
    Out,
}

/// How I came to be out of the group, from the accepted events (replay
/// order): the latest `Leave` of mine or `RemoveMembers` naming me.
fn exit_of(events: &[GroupEvent], accepted: &[usize], me: &PublicKey) -> GroupExit {
    for &i in accepted.iter().rev() {
        let e = &events[i];
        match &e.body {
            GroupBody::Leave if e.author == *me => return GroupExit::Left,
            GroupBody::RemoveMembers(list) if list.contains(me) => {
                return GroupExit::Removed { by: e.author };
            }
            GroupBody::Create { .. } | GroupBody::AddMembers(_) if e.author == *me => {
                return GroupExit::Out;
            }
            GroupBody::Create { members, .. } if members.contains(me) => return GroupExit::Out,
            GroupBody::AddMembers(list) if list.contains(me) => return GroupExit::Out,
            _ => {}
        }
    }
    GroupExit::Out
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
        state_of(&self.conn, gid, &self.my_pk)
    }

    /// Who last added `peer` to the group (`None` for the founder, or if
    /// `peer` was never added).
    pub fn group_added_by(&self, gid: &GroupId, peer: &PublicKey) -> Result<Option<PublicKey>> {
        let events = load_events(&self.conn, gid)?;
        let (_, accepted) = replay(gid, &events, &self.my_pk);
        Ok(joined_by(&events, &accepted, peer).map(|e| e.author))
    }

    /// Accepted events of a group in replay order (the last `limit`).
    pub fn group_timeline(&self, gid: &GroupId, limit: u32) -> Result<Vec<GroupEvent>> {
        let events = load_events(&self.conn, gid)?;
        let (_, accepted) = replay(gid, &events, &self.my_pk);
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
        let (_, accepted) = replay(gid, &events, &self.my_pk);
        Ok(accepted
            .into_iter()
            .filter(|&i| {
                let e = &events[i];
                !e.read && e.author != self.my_pk && matches!(e.body, GroupBody::Text(_))
            })
            .count() as u32)
    }

    /// `None` while I am a member (or the group is unknown); otherwise why
    /// I am out of it.
    pub fn group_exit(&self, gid: &GroupId) -> Result<Option<GroupExit>> {
        let events = load_events(&self.conn, gid)?;
        let (state, accepted) = replay(gid, &events, &self.my_pk);
        match state {
            Some(s) if !s.is_member(&self.my_pk) => {
                Ok(Some(exit_of(&events, &accepted, &self.my_pk)))
            }
            _ => Ok(None),
        }
    }

    /// Deletes a group's chat from this phone: its events, chat items,
    /// receipts and notifications. Only once I am out of the group (a member
    /// would lose the state the group needs). The group then stays gone,
    /// unless someone adds me back later (`deleted_chats`). Returns false if
    /// there was nothing to delete.
    pub fn delete_group_chat(&mut self, gid: &GroupId) -> Result<bool> {
        if self
            .group_state(gid)?
            .is_some_and(|s| s.is_member(&self.my_pk))
        {
            return Err(crate::StoreError::Invalid(hop_proto::ProtoError::Invalid(
                "leave the group before deleting it".into(),
            )));
        }
        // Everything up to now stays deleted, including my own messages
        // (whose time can be a little ahead of the clock).
        let at = hop_proto::now_ms().max(self.latest_group_ts(gid)?);
        let tx = self.conn.transaction()?;
        let mut n = tx.execute("DELETE FROM group_events WHERE group_id = ?1", [&gid[..]])?;
        n += tx.execute("DELETE FROM chat_items WHERE convo = ?1", [&gid[..]])?;
        tx.execute("DELETE FROM group_seen WHERE grp = ?1", [&gid[..]])?;
        tx.execute("DELETE FROM receipt_log WHERE grp = ?1", [&gid[..]])?;
        tx.execute(
            "DELETE FROM notifications WHERE kind = ?1 AND post = ?2",
            params![NotifKind::GroupMessage as u8 as i64, &gid[..]],
        )?;
        tx.execute(
            "INSERT INTO deleted_chats (convo, at) VALUES (?1, ?2)
             ON CONFLICT(convo) DO UPDATE SET at = MAX(at, excluded.at)",
            params![&gid[..], at],
        )?;
        tx.commit()?;
        Ok(n > 0)
    }

    /// Newest sort time of anything stored for a group.
    fn latest_group_ts(&self, gid: &GroupId) -> Result<i64> {
        Ok(self
            .conn
            .query_row(
                "SELECT MAX(t) FROM (SELECT MAX(sort_ts) AS t FROM group_events WHERE group_id = ?1
             UNION ALL SELECT MAX(sort_ts) FROM chat_items WHERE convo = ?1)",
                [&gid[..]],
                |r| r.get::<_, Option<i64>>(0),
            )?
            .unwrap_or(0))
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

    /// 0.6 join hints for `peer`: for every group `peer` and I are both
    /// in, the message that made `peer` a member (the founder's `Create` or
    /// the latest `AddMembers` naming it), unless its author is in `skip`
    /// (feeds `peer` already replicates) or is `peer`. It was sealed for
    /// `peer`, so `peer` can open it, learn who added it and replicate that
    /// feed, where the rest of the group is. Any member can pass it on, so
    /// people added while the adder is offline still find out. Raw
    /// messages, newest group first, at most `max`.
    pub fn group_join_hints(
        &self,
        peer: &PublicKey,
        skip: &HashSet<PublicKey>,
        max: usize,
    ) -> Result<Vec<Vec<u8>>> {
        let mut found: Vec<(i64, MsgId)> = Vec::new();
        for gid in self.group_ids()? {
            let events = load_events(&self.conn, &gid)?;
            let (Some(s), accepted) = replay(&gid, &events, &self.my_pk) else {
                continue;
            };
            if !s.is_member(&self.my_pk) || !s.is_member(peer) {
                continue;
            }
            if let Some(e) = joined_by(&events, &accepted, peer)
                && e.author != *peer
                && !skip.contains(&e.author)
                && !found.iter().any(|(_, id)| *id == e.id)
            {
                found.push((e.sort_ts, e.id));
            }
        }
        found.sort_by_key(|f| std::cmp::Reverse(f.0));
        let mut out = Vec::new();
        for (_, id) in found.into_iter().take(max) {
            if let Some(m) = self.message(&id)? {
                out.push(m.raw);
            }
        }
        Ok(out)
    }

    /// Members of my groups who may not hold my latest message in a group we
    /// share (sent since `since_ts`): what they last acknowledged of my feed
    /// (`feed_acks`) is below it. The dialer keeps reaching out to them, so
    /// someone added while offline hears about the group when they return.
    pub fn group_members_behind(&self, since_ts: i64) -> Result<Vec<PublicKey>> {
        let mut latest: Vec<(Vec<u8>, u64)> = Vec::new();
        {
            let mut st = self.conn.prepare_cached(
                "SELECT group_id, MAX(seq) FROM group_events
                 WHERE author = ?1 AND sort_ts >= ?2 GROUP BY group_id
                 UNION ALL
                 SELECT convo, MAX(seq) FROM chat_items
                 WHERE author = ?1 AND sort_ts >= ?2 AND length(convo) = 16 GROUP BY convo",
            )?;
            let rows = st.query_map(params![&self.my_pk.0[..], since_ts], |r| {
                Ok((r.get::<_, Vec<u8>>(0)?, r.get::<_, i64>(1)? as u64))
            })?;
            for row in rows {
                latest.push(row?);
            }
        }
        if latest.is_empty() {
            return Ok(Vec::new());
        }
        let acks = self.acks()?;
        let mut out = Vec::new();
        for (gid, seq) in latest {
            let Ok(gid) = GroupId::try_from(gid.as_slice()) else {
                continue;
            };
            let Some(s) = self.group_state(&gid)? else {
                continue;
            };
            if !s.is_member(&self.my_pk) {
                continue;
            }
            for m in s.members {
                if m != self.my_pk && acks.get(&m).is_none_or(|a| a.seq < seq) && !out.contains(&m)
                {
                    out.push(m);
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
        let (state, acc) = replay(&gid, &events, &pk(1));
        let s = state.unwrap();
        assert_eq!(s.owner, pk(1));
        assert_eq!(s.founder, pk(1));
        assert!(!s.uses_06);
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
        assert_eq!(replay(&gid, &rev, &pk(1)).0.unwrap(), s);
        // No Create: nothing.
        assert!(replay(&gid, &events[2..3], &pk(1)).0.is_none());
    }

    fn create(members: &[u8]) -> GroupBody {
        GroupBody::Create {
            name: "g".into(),
            salt: [0; 16],
            members: members.iter().map(|b| pk(*b)).collect(),
        }
    }

    fn check_order_independent(events: &[GroupEvent]) -> GroupState {
        let gid = [0u8; 16];
        let s = replay(&gid, events, &pk(1)).0.unwrap();
        let mut rev = events.to_vec();
        rev.reverse();
        assert_eq!(replay(&gid, &rev, &pk(1)).0.unwrap(), s);
        s
    }

    #[test]
    fn roles_promote_demote_and_admin_powers() {
        let events = vec![
            ev(1, 100, create(&[2, 3, 4])),
            ev(2, 110, GroupBody::Promote(vec![pk(3)])), // not the owner
            ev(1, 120, GroupBody::Promote(vec![pk(2), pk(9)])), // 9 is no member
            ev(2, 130, GroupBody::Rename("by admin".into())),
            ev(2, 140, GroupBody::AddMembers(vec![pk(5)])),
            ev(3, 150, GroupBody::AddMembers(vec![pk(6)])), // plain member
            ev(1, 160, GroupBody::Promote(vec![pk(3)])),
            ev(2, 170, GroupBody::RemoveMembers(vec![pk(3), pk(1), pk(4)])), // only 4 goes
            ev(2, 180, GroupBody::Demote(vec![pk(3)])), // admins demote only themselves
            ev(3, 190, GroupBody::Demote(vec![pk(3)])),
            ev(1, 200, GroupBody::SetDescription("Plot 4".into())),
        ];
        let s = check_order_independent(&events);
        assert_eq!(s.owner, pk(1));
        assert_eq!(s.admins, vec![pk(2)]);
        assert_eq!(s.name, "by admin");
        assert_eq!(s.description, "Plot 4");
        assert_eq!(s.members, vec![pk(1), pk(2), pk(3), pk(5)]);
        assert!(s.uses_06);
        assert!(s.is_admin(&pk(2)) && !s.is_admin(&pk(3)));
    }

    #[test]
    fn owner_transfer_and_succession() {
        let events = vec![
            ev(1, 100, create(&[2, 3, 4])),
            ev(1, 110, GroupBody::Promote(vec![pk(3), pk(2)])),
            ev(2, 120, GroupBody::TransferOwnership(pk(4))), // admins cannot
            ev(1, 130, GroupBody::TransferOwnership(pk(4))),
            ev(1, 140, GroupBody::Promote(vec![pk(2)])), // no longer the owner
        ];
        let s = check_order_independent(&events);
        assert_eq!(s.owner, pk(4));
        assert_eq!(s.admins, vec![pk(1), pk(3), pk(2)]);
        // The owner leaves: the longest-serving admin takes over.
        let mut more = events.clone();
        more.push(ev(4, 150, GroupBody::Leave));
        let s = check_order_independent(&more);
        assert_eq!(s.owner, pk(1));
        assert_eq!(s.admins, vec![pk(3), pk(2)]);
        // No admins: the earliest-joined member.
        let events = vec![
            ev(1, 100, create(&[2, 3])),
            ev(1, 110, GroupBody::AddMembers(vec![pk(4)])),
            ev(1, 120, GroupBody::Leave),
            ev(3, 130, GroupBody::Rename("mine now?".into())),
            ev(2, 140, GroupBody::Rename("Still here".into())),
        ];
        let s = check_order_independent(&events);
        assert_eq!(s.owner, pk(2));
        assert_eq!(s.name, "Still here");
        assert_eq!(s.members, vec![pk(2), pk(3), pk(4)]);
        // The owner cannot be removed, even by an admin.
        let events = vec![
            ev(1, 100, create(&[2, 3])),
            ev(1, 110, GroupBody::Promote(vec![pk(2)])),
            ev(2, 120, GroupBody::RemoveMembers(vec![pk(1)])),
        ];
        assert!(check_order_independent(&events).is_member(&pk(1)));
    }

    #[test]
    fn settings_and_announcement_mode() {
        let gid = [0u8; 16];
        let settings = |add, edit, announce| {
            GroupBody::SetSettings(GroupSettings {
                members_can_add: add,
                members_can_edit: edit,
                admins_only_send: announce,
            })
        };
        let events = vec![
            ev(1, 100, create(&[2, 3])),
            ev(3, 105, settings(true, true, false)), // members cannot
            ev(1, 110, settings(true, true, true)),
            ev(3, 120, GroupBody::Text("member talks".into())),
            ev(1, 130, GroupBody::Text("owner talks".into())),
            ev(3, 140, GroupBody::AddMembers(vec![pk(4)])),
            ev(3, 150, GroupBody::Rename("member renamed".into())),
            ev(1, 160, settings(false, false, false)),
            ev(3, 170, GroupBody::Text("member again".into())),
            ev(3, 180, GroupBody::Rename("refused".into())),
            ev(3, 190, GroupBody::RemoveMembers(vec![pk(4)])), // never for members
        ];
        let chats: Vec<ChatSlot> = vec![
            (125, pk(2), 1, true),  // message while announcing: refused
            (126, pk(2), 2, false), // reaction: fine
            (175, pk(2), 3, true),
        ];
        let (s, acc, acc_chats) = replay_full(&gid, &events, &chats, &pk(1));
        let s = s.unwrap();
        let texts: Vec<_> = acc
            .iter()
            .filter_map(|&i| match &events[i].body {
                GroupBody::Text(t) => Some(t.as_str()),
                _ => None,
            })
            .collect();
        assert_eq!(texts, vec!["owner talks", "member again"]);
        assert_eq!(s.name, "member renamed");
        assert_eq!(s.members, vec![pk(1), pk(2), pk(3), pk(4)]);
        assert_eq!(acc_chats, vec![1, 2]);
        assert_eq!(s.settings, GroupSettings::default());
    }

    /// 0.5 groups replay exactly as before and are not flagged.
    #[test]
    fn plain_05_groups_are_not_flagged() {
        let events = vec![
            ev(1, 100, create(&[2, 3])),
            ev(1, 110, GroupBody::AddMembers(vec![pk(4)])),
            ev(1, 120, GroupBody::Rename("x".into())),
            ev(3, 130, GroupBody::Leave),
            ev(1, 140, GroupBody::RemoveMembers(vec![pk(2)])),
        ];
        let s = check_order_independent(&events);
        assert!(!s.uses_06);
        assert_eq!(s.members, vec![pk(1), pk(4)]);
    }

    #[test]
    fn late_joiners_start_from_the_welcome() {
        // What 6 (added later) can open: the welcome and everything after.
        let base = vec![
            ev(1, 100, create(&[2, 3])),
            ev(1, 110, GroupBody::Promote(vec![pk(2)])),
            ev(2, 120, GroupBody::SetDescription("Plot 4".into())),
        ];
        let full = check_order_independent(&base);
        let gid = [0u8; 16];
        let welcome = |author: u8, ts: i64, s: &GroupState| {
            ev(author, ts, GroupBody::Welcome(Box::new(s.snapshot())))
        };
        let after = vec![
            welcome(2, 130, &full),
            ev(2, 131, GroupBody::AddMembers(vec![pk(6)])),
            ev(3, 140, GroupBody::Text("hi 6".into())),
        ];
        // The founding members ignore the welcome (they hold the history).
        let mut all = base.clone();
        all.extend(after.clone());
        let s_old = replay(&gid, &all, &pk(3)).0.unwrap();
        // 6 only holds the welcome onwards, yet ends up in the same state.
        let (s_new, acc) = replay(&gid, &after, &pk(6));
        let s_new = s_new.unwrap();
        assert_eq!(s_new.members, s_old.members);
        assert_eq!(s_new.admins, vec![pk(2)]);
        assert_eq!(s_new.description, "Plot 4");
        assert_eq!(s_new.owner, pk(1));
        assert!(s_new.is_member(&pk(6)));
        assert_eq!(acc, vec![1, 2]); // the welcome itself is not shown
        // Nothing before a welcome: nothing at all.
        assert!(replay(&gid, &after[1..], &pk(6)).0.is_none());
        // A welcome from someone outside its own snapshot is ignored.
        let mut forged = full.snapshot();
        forged.members.retain(|m| *m != pk(3));
        let bad = vec![ev(3, 130, GroupBody::Welcome(Box::new(forged)))];
        assert!(replay(&gid, &bad, &pk(6)).0.is_none());
        // Removed, then added back: the welcome brings back what was missed.
        let mut gone = all.clone();
        gone.push(ev(1, 150, GroupBody::RemoveMembers(vec![pk(3)])));
        let missed = ev(1, 160, GroupBody::Rename("New name".into()));
        let mut seen_by_all = gone.clone();
        seen_by_all.push(missed);
        let now = replay(&gid, &seen_by_all, &pk(1)).0.unwrap();
        let mut back = gone.clone(); // 3 never got the rename
        back.push(welcome(1, 170, &now));
        back.push(ev(1, 171, GroupBody::AddMembers(vec![pk(3)])));
        let s3 = replay(&gid, &back, &pk(3)).0.unwrap();
        assert_eq!(s3.name, "New name");
        assert!(s3.is_member(&pk(3)));
    }

    fn ev_by(author: PublicKey, ts: i64, body: GroupBody) -> GroupEvent {
        GroupEvent {
            author,
            ..ev(0, ts, body)
        }
    }

    #[test]
    fn invite_links_and_join_requests() {
        use hop_proto::Identity;
        let admin = Identity::generate();
        let a = admin.public();
        let gid = [3u8; 16];
        let token = |id: u8, max_uses: u32, expires_ms: i64, approval: bool| {
            GroupLink {
                group: gid,
                id: [id; 16],
                admin: a,
                admins: vec![a],
                name: "Allotment".into(),
                members: 2,
                created_ms: 0,
                expires_ms,
                max_uses,
                approval,
                relay_url: None,
            }
            .sign(&admin)
            .unwrap()
        };
        let create = GroupBody::Create {
            name: "Allotment".into(),
            salt: [0; 16],
            members: vec![pk(2)],
        };
        let t1 = token(1, 2, 0, true);
        let mut events = vec![
            ev_by(a, 100, create),
            ev_by(a, 110, GroupBody::InviteLink(t1.clone())),
            // A plain member cannot share a link (and it must be theirs anyway).
            ev_by(pk(2), 111, GroupBody::InviteLink(t1.clone())),
            ev_by(pk(7), 120, GroupBody::JoinRequest(t1.clone())),
            ev_by(pk(8), 121, GroupBody::JoinRequest(t1.clone())),
            // A member asking is ignored.
            ev_by(pk(2), 122, GroupBody::JoinRequest(t1.clone())),
        ];
        let (s, acc) = replay(&gid, &events, &a);
        let s = s.unwrap();
        assert_eq!(acc, vec![0], "link events are never timeline events");
        assert_eq!(s.epoch, 0);
        assert!(!s.uses_06);
        let link = s.link.clone().unwrap();
        assert_eq!(link.link.id, [1; 16]);
        assert_eq!(link.uses, 0);
        let from: Vec<PublicKey> = s.join_requests.iter().map(|r| r.from).collect();
        assert_eq!(from, vec![pk(7), pk(8)]);
        assert!(s.join_requests[0].approval);
        // Approving is an ordinary addition; it uses up the link.
        events.push(ev_by(a, 130, GroupBody::AddMembers(vec![pk(7)])));
        let s = replay(&gid, &events, &a).0.unwrap();
        assert!(s.is_member(&pk(7)));
        assert_eq!(s.join_requests.len(), 1);
        assert_eq!(s.link.as_ref().unwrap().uses, 1);
        events.push(ev_by(a, 131, GroupBody::AddMembers(vec![pk(8)])));
        let s = replay(&gid, &events, &a).0.unwrap();
        assert_eq!(s.link.as_ref().unwrap().uses, 2);
        // Used up: a third request is not taken.
        events.push(ev_by(pk(9), 140, GroupBody::JoinRequest(t1.clone())));
        let s = replay(&gid, &events, &a).0.unwrap();
        assert!(s.join_requests.is_empty());
        // A new link replaces it; requests through the old one are refused.
        let t2 = token(2, 0, 1000, false);
        events.push(ev_by(a, 150, GroupBody::InviteLink(t2.clone())));
        events.push(ev_by(pk(10), 151, GroupBody::JoinRequest(t1.clone())));
        events.push(ev_by(pk(11), 152, GroupBody::JoinRequest(t2.clone())));
        let s = replay(&gid, &events, &a).0.unwrap();
        assert_eq!(s.join_requests.len(), 1);
        assert_eq!(s.join_requests[0].from, pk(11));
        assert!(!s.join_requests[0].approval);
        // Expired (by the request's time): refused.
        events.push(ev_by(pk(12), 1000, GroupBody::JoinRequest(t2.clone())));
        // Revoked: no link, no new requests; waiting ones stay.
        events.push(ev_by(a, 1100, GroupBody::RevokeInviteLink([2; 16])));
        events.push(ev_by(pk(13), 1200, GroupBody::JoinRequest(t2.clone())));
        let s = replay(&gid, &events, &a).0.unwrap();
        assert!(s.link.is_none());
        let from: Vec<PublicKey> = s.join_requests.iter().map(|r| r.from).collect();
        assert_eq!(from, vec![pk(11)]);
        // Membership is exactly what a phone without the link events sees.
        let plain: Vec<GroupEvent> = events
            .iter()
            .filter(|e| {
                !matches!(
                    e.body,
                    GroupBody::InviteLink(_)
                        | GroupBody::RevokeInviteLink(_)
                        | GroupBody::JoinRequest(_)
                )
            })
            .cloned()
            .collect();
        let old = replay(&gid, &plain, &pk(2)).0.unwrap();
        assert_eq!(old.members, s.members);
        assert_eq!(old.epoch, s.epoch);
    }
}
