//! jam: listen and watch together. The uniffi surface over `hop_net::jam`.
//!
//! A Jam starts from a chat: `jam_start` opens a room on this phone and posts
//! a `JamInvite` chat body to that chat (every member of a group gets it).
//! `jam_join` joins from such an invite. From 0.9 a room has no owner phone:
//! every change is a signed event that every member holds
//! (`hop_proto::jam_room`, `hop_net::jam_mesh`), sent to the members directly
//! and posted to my feed sealed with the room key (`Content::JamRelay`), so
//! pubs carry it like group messages and late joiners catch up from feeds.
//! The room's chat lives in memory only. The host that ends a room posts
//! `JamEnded` to the chat so invite cards can say so.
//!
//! A phone that drops out without a word (killed, switched off, crashed)
//! posts no `JamEnded`, so a card can't wait for one. While I'm in a chat
//! Jam I say "still here" in it every [`crate::jam_live::REANNOUNCE_MS`]
//! (a `Join` while present, relayed like any event), and an invite older
//! than the quiet window with nothing posted in its room within it, by
//! anyone in the chat, counts as ended ([`HopNode::chat_jam_quiet`]). That
//! also hides the stale invites of phones without the heartbeat.

use std::collections::{HashMap, HashSet};

use hop_net::jam::{JamEndReason, JamEvent, JamSnapshot};
use hop_proto::chat::ChatBody;
use hop_proto::jam::{self, ChatLine, Command, ControlMode, JamInvite, NewTrack, RoomId, Token};
use hop_proto::jam_room::{self, Event, RoomKind};
use hop_proto::keys::random_bytes;
use hop_proto::{Content, ContentKind, MsgId, PublicKey};
use hop_store::ChatKey;

use crate::chat::{chat_id, parse_chat};
use crate::node::{HopNode, lock};
use crate::types::{HopError, HopEvent, ProfileView};
use crate::views::{Ctx, hex};

/// Rooms whose end this phone has seen, kept so invite cards can say "Ended".
const MAX_ENDED: usize = 256;
/// At most this many of my own old invites in a chat are closed when I start a new Jam there.
const MAX_STALE_CLOSED: usize = 8;

/// Relay records read per author when joining (about an hour of busy Jam).
const RELAY_READ_LIMIT: u32 = 600;
/// Relay records older than this are not read when joining.
pub(crate) const RELAY_HORIZON_MS: i64 = 24 * 60 * 60 * 1000;
/// Rooms whose relay keys are kept (my last events go out after I leave).
const MAX_RELAY_KEYS: usize = 16;
/// How long a "has this chat Jam gone quiet?" answer is reused: timelines are
/// read often, and the answer needs a look into every member's feed.
const QUIET_CHECK_MS: i64 = 30_000;
/// Relay records read per author for that look (a busy Jam posts ~200 in the window).
const QUIET_READ: u32 = 300;
/// Answers kept.
const MAX_QUIET_CHECKS: usize = 256;

/// The room I am in, as far as the core is concerned.
#[derive(Clone)]
pub(crate) struct Current {
    pub(crate) room: RoomId,
    /// The chat it was started from or joined through; `None` for a personal Jam.
    pub(crate) chat: Option<ChatKey>,
    /// Room, opener, title and token (for a personal Jam, as announced).
    pub(crate) invite: JamInvite,
}

/// What the core remembers about the room it is in, besides the network's state.
#[derive(Default)]
pub(crate) struct JamCtx {
    pub(crate) current: Option<Current>,
    ended: HashSet<RoomId>,
    /// Relay key and tag of rooms I have been in.
    relay: HashMap<RoomId, ([u8; 32], [u8; 16])>,
    /// Tokens of personal Jams I opened, so I can go back into one I left
    /// even when its announcement doesn't carry the token.
    pub(crate) opened: HashMap<RoomId, Token>,
    /// Chat Jams looked into: when, and whether they had gone quiet.
    quiet: HashMap<RoomId, (i64, bool)>,
}

impl JamCtx {
    pub(crate) fn remember_relay(&mut self, room: RoomId, token: &Token) {
        if self.relay.len() >= MAX_RELAY_KEYS && !self.relay.contains_key(&room) {
            self.relay.clear();
        }
        self.relay.insert(room, jam_room::relay_keys(&room, token));
    }

    pub(crate) fn remember_opened(&mut self, room: RoomId, token: Token) {
        if self.opened.len() >= MAX_RELAY_KEYS && !self.opened.contains_key(&room) {
            self.opened.clear();
        }
        self.opened.insert(room, token);
    }
}

// ------------------------------------------------------------------ records

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct JamTrackView {
    pub id: u32,
    /// 11-character YouTube video id.
    pub video_id: String,
    pub title: String,
    pub artist: String,
    /// 0 when unknown.
    pub duration_ms: u32,
    pub added_by: ProfileView,
}

/// The room I am in.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct JamView {
    /// 32 hex characters.
    pub room: String,
    /// The chat the Jam belongs to.
    pub chat: String,
    pub title: String,
    pub host: ProfileView,
    pub am_host: bool,
    /// In join order, the host first.
    pub members: Vec<ProfileView>,
    pub queue: Vec<JamTrackView>,
    /// Id of the current track.
    pub current: Option<u32>,
    pub playing: bool,
    /// Position at `at_ms` (this phone's clock, unix ms); it advances in real time while playing.
    pub position_ms: u64,
    pub at_ms: i64,
    pub rev: u64,
    /// False while finding a new host.
    pub connected: bool,
    /// Who may play, pause, seek, skip and reorder (a 0.6 host: everyone).
    pub control: JamControlMode,
    /// A personal Jam (#92): not tied to a chat (`chat` is empty).
    pub personal: bool,
    /// Feed ids the host chose (counts while `control` is `Chosen`).
    pub controllers: Vec<String>,
    /// I may control the player now.
    pub can_control: bool,
}

/// Who may control a Jam's player besides the host.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum JamControlMode {
    Everyone,
    HostOnly,
    /// The host and the members it chose.
    Chosen,
}

impl From<ControlMode> for JamControlMode {
    fn from(m: ControlMode) -> Self {
        match m {
            ControlMode::Everyone => JamControlMode::Everyone,
            ControlMode::HostOnly => JamControlMode::HostOnly,
            ControlMode::Chosen => JamControlMode::Chosen,
        }
    }
}

impl From<JamControlMode> for ControlMode {
    fn from(m: JamControlMode) -> Self {
        match m {
            JamControlMode::Everyone => ControlMode::Everyone,
            JamControlMode::HostOnly => ControlMode::HostOnly,
            JamControlMode::Chosen => ControlMode::Chosen,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct JamChatLine {
    pub id: u64,
    pub author: ProfileView,
    pub from_me: bool,
    pub text: String,
    pub ts: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct JamTrackInput {
    pub video_id: String,
    pub title: String,
    pub artist: String,
    pub duration_ms: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum JamCommand {
    /// Appends, or with `play_next` puts them right after the current track.
    Add {
        tracks: Vec<JamTrackInput>,
        play_next: bool,
    },
    Remove {
        item: u32,
    },
    /// Moves `item` to index `to`.
    Move {
        item: u32,
        to: u32,
    },
    /// Plays `item` from its start.
    Select {
        item: u32,
    },
    Play,
    Pause,
    Seek {
        position_ms: u64,
    },
    Next,
    Prev,
    /// `item` finished on my player.
    Ended {
        item: u32,
    },
    /// Takes every track out of the queue except the one playing (needs
    /// control, and a 0.7 host).
    Clear,
    /// Puts what's after the current track in this order (a shuffle, drawn by
    /// the app). Needs control; with a 0.6 host it goes as moves.
    Shuffle {
        order: Vec<u32>,
    },
}

/// Who did what in the Jam, for its chat ("Maya skipped to Song") and a toast.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct JamAction {
    pub by: ProfileView,
    pub from_me: bool,
    /// "added", "added_next", "removed", "moved", "picked", "played",
    /// "paused", "seeked", "next", "prev", "cleared" or "shuffled".
    pub kind: String,
    /// The track it was about (the first one added), or the one now playing after next / prev.
    pub title: Option<String>,
    /// Tracks added.
    pub count: u32,
    /// Where "seeked" went.
    pub position_ms: u64,
}

/// A Jam invite in a chat timeline.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct JamInviteView {
    pub room: String,
    pub title: String,
    pub host: ProfileView,
    /// Someone posted "ended" for it, or this phone saw it end.
    pub ended: bool,
    /// I am in this room right now.
    pub joined: bool,
}

// ------------------------------------------------------------------ helpers

pub(crate) fn net_err(e: String) -> HopError {
    HopError::Invalid { msg: e }
}

fn to_command(c: JamCommand) -> Command {
    match c {
        JamCommand::Add { tracks, play_next } => Command::Add {
            tracks: tracks
                .into_iter()
                .map(|t| NewTrack {
                    video: t.video_id,
                    title: clip(&t.title, jam::MAX_TRACK_TITLE_CHARS),
                    artist: clip(&t.artist, jam::MAX_ARTIST_CHARS),
                    duration_ms: t.duration_ms,
                })
                .collect(),
            next: play_next,
        },
        JamCommand::Remove { item } => Command::Remove { item },
        JamCommand::Move { item, to } => Command::Move { item, to },
        JamCommand::Select { item } => Command::Select { item },
        JamCommand::Play => Command::Play,
        JamCommand::Pause => Command::Pause,
        JamCommand::Seek { position_ms } => Command::Seek { position_ms },
        JamCommand::Next => Command::Next,
        JamCommand::Prev => Command::Prev,
        JamCommand::Ended { item } => Command::Ended { item },
        JamCommand::Clear => Command::Clear,
        JamCommand::Shuffle { order } => Command::Shuffle { order },
    }
}

/// Trims, flattens to one line and cuts at `max` characters (titles from web pages can be long).
pub(crate) fn clip(s: &str, max: usize) -> String {
    let one: String = s
        .chars()
        .map(|c| if c.is_control() { ' ' } else { c })
        .filter(|c| *c != '\u{FEFF}')
        .collect();
    one.trim()
        .chars()
        .take(max)
        .collect::<String>()
        .trim()
        .to_string()
}

impl HopNode {
    fn jam_view(&self, ctx: &Ctx, snap: &JamSnapshot, chat: &str) -> Result<JamView, HopError> {
        let s = &snap.state;
        let mut queue = Vec::with_capacity(s.queue.len());
        // A long queue has thousands of tracks from a handful of people: look each up once.
        let mut people: HashMap<[u8; 32], ProfileView> = HashMap::new();
        for t in &s.queue {
            let added_by = match people.get(&t.added_by) {
                Some(p) => p.clone(),
                None => {
                    let p = ctx.profile(&PublicKey(t.added_by))?;
                    people.insert(t.added_by, p.clone());
                    p
                }
            };
            queue.push(JamTrackView {
                id: t.id,
                video_id: t.video.clone(),
                title: t.title.clone(),
                artist: t.artist.clone(),
                duration_ms: t.duration_ms,
                added_by,
            });
        }
        Ok(JamView {
            room: hex(&snap.room),
            chat: chat.to_string(),
            title: snap.title.clone(),
            host: ctx.profile(&snap.host)?,
            am_host: snap.am_host,
            members: snap
                .members
                .iter()
                .map(|m| ctx.profile(m))
                .collect::<Result<_, _>>()?,
            queue,
            current: s.current,
            playing: s.playing,
            position_ms: s.position_at(s.at_ms),
            at_ms: s.at_ms,
            rev: s.rev,
            connected: snap.connected,
            control: snap.control.mode.into(),
            personal: matches!(snap.kind, RoomKind::Personal { .. }),
            controllers: snap
                .control
                .allowed
                .iter()
                .map(|k| PublicKey(*k).to_feed_id())
                .collect(),
            can_control: snap.control.can_control(&self.inner.me.0, &snap.host.0),
        })
    }

    fn jam_line(&self, ctx: &Ctx, line: &ChatLine) -> Result<JamChatLine, HopError> {
        let from = PublicKey(line.from);
        Ok(JamChatLine {
            id: line.id,
            author: ctx.profile(&from)?,
            from_me: from == self.inner.me,
            text: line.text.clone(),
            ts: line.ts,
        })
    }

    fn jam_chat_id(&self) -> String {
        lock(&self.inner.jam)
            .current
            .as_ref()
            .and_then(|c| c.chat.as_ref())
            .map(chat_id)
            .unwrap_or_default()
    }

    pub(crate) fn current_view(&self) -> Result<Option<JamView>, HopError> {
        let Some(snap) = self.with_net(|n| n.jam_snapshot()).flatten() else {
            return Ok(None);
        };
        let chat = self.jam_chat_id();
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        Ok(Some(self.jam_view(&ctx, &snap, &chat)?))
    }

    /// The invite card of a chat item (chat timeline): `item` is the
    /// timeline item carrying `invite`, in `key`.
    pub(crate) fn jam_invite_view(
        &self,
        ctx: &Ctx,
        key: &ChatKey,
        invite: &JamInvite,
        item: &hop_store::ResolvedItem,
    ) -> Result<JamInviteView, HopError> {
        let (joined, seen_end) = {
            let jam = lock(&self.inner.jam);
            (
                jam.current.as_ref().is_some_and(|c| c.room == invite.room),
                jam.ended.contains(&invite.room),
            )
        };
        let ended = !joined
            && (item.jam_ended
                || seen_end
                || self.chat_jam_quiet(ctx.store, key, invite, item.ts, hop_proto::now_ms()));
        Ok(JamInviteView {
            room: hex(&invite.room),
            title: invite.title.clone(),
            host: ctx.profile(&PublicKey(invite.host))?,
            ended,
            joined,
        })
    }

    /// Has the chat Jam of `invite` (posted at `posted_ms` in `key`) gone
    /// quiet? It is older than the quiet window and nobody in the chat (nor
    /// its host, nor me) posted anything in its room within it: no event, no
    /// "still here". Then nobody is in it, as far as this phone can tell: its
    /// phones dropped out without saying so. Not when I'm in it.
    pub(crate) fn chat_jam_quiet(
        &self,
        store: &hop_store::Store,
        key: &ChatKey,
        invite: &JamInvite,
        posted_ms: i64,
        now: i64,
    ) -> bool {
        let quiet = self.live_times().0;
        if now.saturating_sub(posted_ms) < quiet {
            return false;
        }
        let room = invite.room;
        let ttl = QUIET_CHECK_MS.min(quiet / 10);
        {
            let jam = lock(&self.inner.jam);
            if jam.current.as_ref().is_some_and(|c| c.room == room) {
                return false;
            }
            if let Some((at, q)) = jam.quiet.get(&room)
                && now.saturating_sub(*at) < ttl
            {
                return *q;
            }
        }
        let mut authors = vec![PublicKey(invite.host), self.inner.me];
        match key {
            ChatKey::Direct(p) => authors.push(*p),
            ChatKey::Group(g) => {
                if let Ok(Some(s)) = store.group_state(g) {
                    authors.extend(s.members);
                }
            }
        }
        let (_, tag) = jam_room::relay_keys(&room, &invite.token);
        let since = now - quiet;
        let mut seen = HashSet::new();
        // The tag comes from the room's token: only someone in the chat could post it.
        let active = authors.iter().filter(|a| seen.insert(**a)).any(|a| {
            store
                .messages_of_kind(a, ContentKind::JamRelay, since, QUIET_READ)
                .unwrap_or_default()
                .iter()
                .any(|m| matches!(&m.content, Content::JamRelay { tag: t, .. } if *t == tag))
        });
        let mut jam = lock(&self.inner.jam);
        if jam.quiet.len() >= MAX_QUIET_CHECKS {
            jam.quiet.clear();
        }
        jam.quiet.insert(room, (now, !active));
        !active
    }

    /// Forgets the room I was in; `over` remembers that it ended for everyone.
    fn forget_room(&self, room: RoomId, over: bool) {
        let mut jam = lock(&self.inner.jam);
        if over {
            if jam.ended.len() >= MAX_ENDED {
                jam.ended.clear();
            }
            jam.ended.insert(room);
        }
        if jam.current.as_ref().is_some_and(|c| c.room == room) {
            jam.current = None;
        }
    }

    /// Turns a network Jam event into app events (called by the event pump).
    pub(crate) fn jam_event(&self, e: JamEvent) -> Vec<HopEvent> {
        let mut out = Vec::new();
        match e {
            JamEvent::Changed(snap) => {
                let chat = self.jam_chat_id();
                let store = self.store();
                let blobs = self.blobs();
                if let Ok(ctx) = Ctx::new(&store, &blobs)
                    && let Ok(jam) = self.jam_view(&ctx, &snap, &chat)
                {
                    out.push(HopEvent::JamChanged { jam });
                }
            }
            JamEvent::Chat(line) => {
                let store = self.store();
                let blobs = self.blobs();
                if let Ok(ctx) = Ctx::new(&store, &blobs)
                    && let Ok(line) = self.jam_line(&ctx, &line)
                {
                    out.push(HopEvent::JamChat { line });
                }
            }
            JamEvent::Did { by, cmd, title } => {
                let (kind, count, position_ms) = match &cmd {
                    Command::Add { tracks, next } => (
                        if *next { "added_next" } else { "added" },
                        tracks.len() as u32,
                        0,
                    ),
                    Command::Remove { .. } => ("removed", 0, 0),
                    Command::Move { .. } => ("moved", 0, 0),
                    Command::Select { .. } => ("picked", 0, 0),
                    Command::Play => ("played", 0, 0),
                    Command::Pause => ("paused", 0, 0),
                    Command::Seek { position_ms } => ("seeked", 0, *position_ms),
                    Command::Next => ("next", 0, 0),
                    Command::Prev => ("prev", 0, 0),
                    Command::Clear => ("cleared", 0, 0),
                    Command::Shuffle { .. } => ("shuffled", 0, 0),
                    Command::Ended { .. } => return out,
                };
                let store = self.store();
                let blobs = self.blobs();
                if let Ok(ctx) = Ctx::new(&store, &blobs)
                    && let Ok(p) = ctx.profile(&by)
                {
                    out.push(HopEvent::JamAction {
                        action: JamAction {
                            by: p,
                            from_me: by == self.inner.me,
                            kind: kind.into(),
                            title,
                            count,
                            position_ms,
                        },
                    });
                }
            }
            JamEvent::Relay { room, events } => self.post_relay(room, &events),
            JamEvent::Ended {
                room,
                reason,
                was_host,
            } => {
                let key = lock(&self.inner.jam)
                    .current
                    .as_ref()
                    .filter(|c| c.room == room)
                    .and_then(|c| c.chat);
                self.forget_room(room, reason != JamEndReason::Left || was_host);
                // The last host tells the chat, so invite cards everywhere say "Ended".
                if was_host
                    && let Some(k) = key
                    && let Err(e) = self.send_chat_body(&k, ChatBody::JamEnded { room })
                {
                    tracing::debug!("jam: could not post the end: {e}");
                }
                let chat = key.map(|k| chat_id(&k)).unwrap_or_default();
                out.push(HopEvent::JamEnded {
                    room: hex(&room),
                    chat: chat.clone(),
                    reason: match reason {
                        JamEndReason::Left => "left",
                        JamEndReason::Ended => "ended",
                        JamEndReason::Lost => "lost",
                    }
                    .into(),
                });
                if let Some(k) = key {
                    out.push(match k {
                        ChatKey::Direct(p) => HopEvent::MessagesChanged {
                            with_feed: p.to_feed_id(),
                        },
                        ChatKey::Group(g) => HopEvent::GroupsChanged { group_id: hex(&g) },
                    });
                }
            }
        }
        out
    }

    /// A Jam invite from someone else arrived (event pump): what to ring with.
    pub(crate) fn jam_invited(
        &self,
        author: PublicKey,
        id: MsgId,
        key: ChatKey,
    ) -> Option<HopEvent> {
        let item = self.chat_item(&key, &id).ok()?;
        let invite = item.jam.clone()?;
        if item.jam_ended || lock(&self.inner.jam).ended.contains(&invite.room) {
            return None;
        }
        let store = self.store();
        // An old invite that arrives late (synced after days) doesn't ring for a room nobody is in.
        if self.chat_jam_quiet(&store, &key, &invite, item.ts, hop_proto::now_ms()) {
            return None;
        }
        let from = {
            let blobs = self.blobs();
            let ctx = Ctx::new(&store, &blobs).ok()?;
            ctx.profile(&author).ok()?
        };
        Some(HopEvent::JamInvited {
            chat: chat_id(&key),
            message_id: id.to_msg_id(),
            from,
            title: invite.title,
        })
    }

    /// Everyone who might be in a room started in `key` (to ask when its host is gone).
    /// The invite's host comes first, even when it is me (then the network knows I
    /// don't hold the room and asks only the others).
    fn jam_candidates(&self, key: &ChatKey, host: PublicKey) -> Result<Vec<PublicKey>, HopError> {
        let mut out = vec![host];
        match key {
            ChatKey::Direct(p) => out.push(*p),
            ChatKey::Group(g) => {
                if let Some(s) = self.store().group_state(g)? {
                    out.extend(s.members);
                }
            }
        }
        let me = self.inner.me;
        let mut i = 0;
        out.retain(|p| {
            i += 1;
            i == 1 || *p != me
        });
        Ok(out)
    }

    /// Tells `key` that `room` is over, so its invite cards say "Ended" everywhere.
    fn post_ended(&self, key: &ChatKey, room: RoomId) {
        lock(&self.inner.jam).ended.insert(room);
        if let Err(e) = self.send_chat_body(key, ChatBody::JamEnded { room }) {
            tracing::debug!("jam: could not post the end: {e}");
        }
    }

    /// My own invites in `key` still showing live that are not the room I am in:
    /// a chat has one Jam at a time, so a new one of mine closes them.
    fn my_stale_rooms(&self, key: &ChatKey, keep: RoomId) -> Vec<RoomId> {
        let ended = lock(&self.inner.jam).ended.clone();
        let mut out: Vec<RoomId> = Vec::new();
        for item in self
            .store()
            .chat_timeline(key)
            .unwrap_or_default()
            .into_iter()
            .rev()
        {
            if let Some(j) = item.jam
                && j.host == self.inner.me.0
                && j.room != keep
                && !item.jam_ended
                && !ended.contains(&j.room)
                && !out.contains(&j.room)
            {
                out.push(j.room);
                if out.len() >= MAX_STALE_CLOSED {
                    break;
                }
            }
        }
        out
    }

    /// Posts my new events of `room` to my feed, sealed with the room key, so
    /// pubs and members who are out of reach get them like group messages.
    fn post_relay(&self, room: RoomId, events: &[Event]) {
        let Some((key, tag)) = lock(&self.inner.jam).relay.get(&room).copied() else {
            return;
        };
        for batch in jam_room::relay_batches(events) {
            let sealed = match jam_room::seal_relay(&key, &tag, &batch) {
                Ok(s) => s,
                Err(e) => {
                    tracing::debug!("jam: could not seal events: {e}");
                    continue;
                }
            };
            if let Err(e) = self.publish_raw(Content::JamRelay { tag, sealed }) {
                tracing::debug!("jam: could not post events: {e}");
            }
        }
    }

    /// A relay record arrived in someone's feed (event pump): the room I am
    /// in takes its events.
    /// A relay record arrived; true when it was of the room I am in.
    pub(crate) fn jam_relay_ingested(&self, id: &MsgId) -> bool {
        let Some(cur) = lock(&self.inner.jam).current.clone() else {
            return false;
        };
        let (key, tag) = jam_room::relay_keys(&cur.room, &cur.invite.token);
        let Ok(Some(msg)) = self.store().message(id) else {
            return false;
        };
        if let Content::JamRelay { tag: t, sealed } = msg.content
            && t == tag
        {
            if let Some(events) = jam_room::open_relay(&key, &tag, &sealed) {
                self.with_net(|n| n.jam_relay_in(cur.room, events));
            }
            return true;
        }
        false
    }

    /// The events of `room` that `authors` posted to their feeds (newest day).
    pub(crate) fn relay_events(
        &self,
        room: &RoomId,
        token: &Token,
        authors: &[PublicKey],
    ) -> Vec<Event> {
        let (key, tag) = jam_room::relay_keys(room, token);
        let since = hop_proto::now_ms() - RELAY_HORIZON_MS;
        let mut out = Vec::new();
        let store = self.store();
        let mut seen = HashSet::new();
        for a in authors {
            if !seen.insert(*a) {
                continue;
            }
            for m in store
                .messages_of_kind(a, ContentKind::JamRelay, since, RELAY_READ_LIMIT)
                .unwrap_or_default()
            {
                if let Content::JamRelay { tag: t, sealed } = m.content
                    && t == tag
                    && let Some(evs) = jam_room::open_relay(&key, &tag, &sealed)
                {
                    out.extend(evs);
                }
            }
        }
        out
    }

    /// Rust-only (tests): leaves the room the way a phone that dies does
    /// (nothing said, nothing posted); `stop` after it sends nothing either.
    pub fn jam_vanish(&self) {
        self.with_net(|n| n.jam_vanish());
        lock(&self.inner.jam).current = None;
    }

    /// Rust-only (tests): tries to join the room of an invite with another token.
    pub fn jam_join_with_token(
        &self,
        chat: String,
        message_id: String,
        token: [u8; 16],
    ) -> Result<(), HopError> {
        let key = parse_chat(&chat)?;
        let id = hop_proto::Hash::parse(message_id.trim())
            .map_err(|_| HopError::invalid("not a message id"))?;
        let invite = self
            .chat_item(&key, &id)?
            .jam
            .ok_or_else(|| HopError::invalid("that is not a Jam invite"))?;
        let join = self
            .with_net(|n| {
                n.jam_join_room(
                    invite.room,
                    token,
                    PublicKey(invite.host),
                    vec![PublicKey(invite.host)],
                    Vec::new(),
                )
            })
            .ok_or_else(|| HopError::invalid("not started"))?;
        self.block_on(join).map(|_| ()).map_err(net_err)
    }

    fn post_invite(&self, key: &ChatKey, invite: &JamInvite) -> Result<(), HopError> {
        self.send_chat_body(key, ChatBody::JamInvite(invite.clone()))?;
        Ok(())
    }
}

#[uniffi::export]
impl HopNode {
    /// Starts a Jam hosted on this phone and invites `chat` (a private chat or a group).
    pub fn jam_start(&self, chat: String, title: String) -> Result<JamView, HopError> {
        let key = parse_chat(&chat)?;
        let title = clip(&title, jam::MAX_ROOM_TITLE_CHARS);
        let title = if title.is_empty() {
            "Jam".to_string()
        } else {
            title
        };
        if self.with_net(|n| n.jam_snapshot()).flatten().is_some() {
            return Err(HopError::invalid("you are already in a Jam"));
        }
        let mut room = [0u8; 16];
        let mut token = [0u8; 16];
        random_bytes(&mut room);
        random_bytes(&mut token);
        let invite = JamInvite {
            room,
            host: self.inner.me.0,
            title: title.clone(),
            token,
        };
        invite.validate()?;
        {
            let mut jam = lock(&self.inner.jam);
            jam.remember_relay(room, &token);
            jam.current = Some(Current {
                room,
                chat: Some(key),
                invite: invite.clone(),
            });
        }
        if let Err(e) = self
            .with_net(|n| n.jam_open(room, token, title, RoomKind::Chat))
            .ok_or_else(|| HopError::Network {
                msg: "not started".into(),
            })
            .and_then(|r| r.map_err(net_err))
        {
            lock(&self.inner.jam).current = None;
            return Err(e);
        }
        if let Err(e) = self.post_invite(&key, &invite) {
            lock(&self.inner.jam).current = None;
            self.with_net(|n| n.jam_leave(true));
            return Err(e);
        }
        for old in self.my_stale_rooms(&key, room) {
            self.post_ended(&key, old);
        }
        self.keep_announcing(room, None);
        self.current_view()?
            .ok_or_else(|| HopError::invalid("the Jam closed"))
    }

    /// Joins the Jam of the invite `message_id` in `chat`. Blocks while the
    /// host (or, if it is gone, another member) is found: up to ~30 s.
    pub fn jam_join(&self, chat: String, message_id: String) -> Result<JamView, HopError> {
        let key = parse_chat(&chat)?;
        let id = hop_proto::Hash::parse(message_id.trim())
            .map_err(|_| HopError::invalid("not a message id"))?;
        let item = self.chat_item(&key, &id)?;
        let invite = item
            .jam
            .ok_or_else(|| HopError::invalid("that is not a Jam invite"))?;
        if let Some(snap) = self.with_net(|n| n.jam_snapshot()).flatten() {
            if snap.room == invite.room {
                return self
                    .current_view()?
                    .ok_or_else(|| HopError::invalid("the Jam closed"));
            }
            return Err(HopError::invalid("leave your Jam first"));
        }
        // Nobody has been in it for the quiet window: don't knock on an empty room.
        // Not remembered as ended: the card follows the room's activity.
        if !item.jam_ended && {
            let store = self.store();
            self.chat_jam_quiet(&store, &key, &invite, item.ts, hop_proto::now_ms())
        } {
            return Err(HopError::invalid("this Jam has ended"));
        }
        let candidates = self.jam_candidates(&key, PublicKey(invite.host))?;
        // What members posted to their feeds: the room so far, even with nobody in reach.
        let relay = self.relay_events(&invite.room, &invite.token, &candidates);
        let join = self
            .with_net(|n| {
                n.jam_join_room(
                    invite.room,
                    invite.token,
                    PublicKey(invite.host),
                    candidates,
                    relay,
                )
            })
            .ok_or_else(|| HopError::Network {
                msg: "not started".into(),
            })?;
        {
            let mut jam = lock(&self.inner.jam);
            jam.remember_relay(invite.room, &invite.token);
            jam.current = Some(Current {
                room: invite.room,
                chat: Some(key),
                invite: invite.clone(),
            });
        }
        match self.block_on(join) {
            Ok(_) => {}
            Err(e) => {
                lock(&self.inner.jam).current = None;
                // Its host said so: tell the chat, so the card (and the bar) stop
                // saying "Live" on every phone, after restarts too.
                if e.contains("ended") {
                    self.post_ended(&key, invite.room);
                }
                return Err(net_err(e));
            }
        }
        self.keep_announcing(invite.room, None);
        self.current_view()?
            .ok_or_else(|| HopError::invalid("the Jam closed"))
    }

    /// Posts the invite of the Jam I am in to another chat.
    pub fn jam_invite(&self, chat: String) -> Result<(), HopError> {
        let key = parse_chat(&chat)?;
        let invite = lock(&self.inner.jam)
            .current
            .as_ref()
            .map(|c| c.invite.clone())
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))?;
        self.post_invite(&key, &invite)
    }

    pub fn jam_command(&self, command: JamCommand) -> Result<(), HopError> {
        self.with_net(|n| n.jam_command(to_command(command)))
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))?
            .map_err(net_err)
    }

    /// Hosting: who may play, pause, seek, skip and reorder.
    pub fn jam_set_control(&self, mode: JamControlMode) -> Result<(), HopError> {
        self.with_net(|n| n.jam_set_control(Some(mode.into()), None))
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))?
            .map_err(net_err)
    }

    /// Hosting: gives `member` (a feed id) control, or takes it back. It counts
    /// while the control mode is `Chosen`.
    pub fn jam_grant_control(&self, member: String, granted: bool) -> Result<(), HopError> {
        let who =
            PublicKey::parse(member.trim()).map_err(|_| HopError::invalid("not a feed id"))?;
        self.with_net(|n| n.jam_set_control(None, Some((who, granted))))
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))?
            .map_err(net_err)
    }

    /// Hosting: hands the host role to `member` (a feed id); I stay in the Jam.
    pub fn jam_make_host(&self, member: String) -> Result<(), HopError> {
        let who =
            PublicKey::parse(member.trim()).map_err(|_| HopError::invalid("not a feed id"))?;
        self.with_net(|n| n.jam_make_host(who))
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))?
            .map_err(net_err)
    }

    /// Says something in the Jam's chat (≤ 300 characters; never stored).
    pub fn jam_chat(&self, text: String) -> Result<(), HopError> {
        self.with_net(|n| n.jam_say(text))
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))?
            .map_err(net_err)
    }

    /// Leaves the Jam. A host hands it to the next person, or with
    /// `end_for_everyone` (or when alone) ends it.
    pub fn jam_leave(&self, end_for_everyone: bool) {
        self.with_net(|n| n.jam_leave(end_for_everyone));
    }

    /// The Jam I am in, if any.
    pub fn jam_current(&self) -> Result<Option<JamView>, HopError> {
        self.current_view()
    }

    /// The Jam's chat as this phone saw it, oldest first.
    pub fn jam_chat_log(&self) -> Result<Vec<JamChatLine>, HopError> {
        let lines = self.with_net(|n| n.jam_chat_log()).unwrap_or_default();
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        lines.iter().map(|l| self.jam_line(&ctx, l)).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn titles_are_clipped() {
        assert_eq!(clip("  a\nb\u{FEFF}  ", 10), "a b");
        assert_eq!(clip(&"x".repeat(200), 5), "xxxxx");
    }
}
