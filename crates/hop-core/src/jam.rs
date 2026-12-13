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
use hop_proto::jam::{
    self, ChatLine, Command, ControlMode, JamInvite, Mode, NewTrack, RoomId, Token,
};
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
/// A room whose log says nobody is in it counts as over once nothing came for this long.
const EMPTY_SETTLE_MS: i64 = 15_000;

/// The room I am in, as far as the core is concerned.
#[derive(Clone)]
pub(crate) struct Current {
    pub(crate) room: RoomId,
    /// The chat it was started from or joined through; `None` for a personal Jam.
    pub(crate) chat: Option<ChatKey>,
    /// Room, opener, title and token (for a personal Jam, as announced).
    pub(crate) invite: JamInvite,
}

/// A chat Jam looked into (see [`HopNode::chat_jam_check`]).
#[derive(Clone, Copy)]
pub(crate) struct QuietCheck {
    at: i64,
    /// See [`HopNode::chat_jam_quiet`].
    quiet: bool,
    /// Is it over, as far as this phone can tell? The one check behind its
    /// card, Live now, Discover, ringing and joining. Not when I'm in it.
    /// Over when:
    /// - it is older than the quiet window and nobody in the chat (nor its
    ///   host, nor me) posted anything in its room within it: no event, no
    ///   "still here" (its phones dropped out without saying so, or they are
    ///   0.9.0/0.9.1 phones that don't say it and nothing happened);
    /// - or its log (the members' relay records here) says it ended, or that
    ///   only I am in it, though I'm not (my phone dropped out of it alone),
    ///   or (for [`EMPTY_SETTLE_MS`]) that nobody is.
    over: bool,
    /// #130: private, and I haven't been in it: since when (the newest
    /// event that made it private). A card posted after that is an invite
    /// made while it is private, which lets me in.
    private_since: Option<i64>,
    /// Its relay tag and the chat whose card it is: a relay record with this
    /// tag makes the card look again at once.
    tag: [u8; 16],
    chat: ChatKey,
}

/// What the core remembers about the room it is in, besides the network's state.
#[derive(Default)]
pub(crate) struct JamCtx {
    pub(crate) current: Option<Current>,
    pub(crate) ended: HashSet<RoomId>,
    /// Relay key and tag of rooms I have been in.
    relay: HashMap<RoomId, ([u8; 32], [u8; 16])>,
    /// Tokens of personal Jams I opened, so I can go back into one I left
    /// even when its announcement doesn't carry the token.
    pub(crate) opened: HashMap<RoomId, Token>,
    /// Chat Jams looked into: when, and what was found.
    quiet: HashMap<RoomId, QuietCheck>,
    /// What says "still here" for the room I am in (see `keep_announcing`):
    /// the room and, for my announced personal Jam, the announcement. Kept so
    /// a network restart can start it again.
    pub(crate) announcing: Option<(RoomId, Option<jam_room::LiveBody>)>,
    /// Bumped by every new `keep_announcing` loop; older loops stop.
    pub(crate) beat: u64,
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
    /// Shuffle is on for the room (#129).
    pub shuffle: bool,
    /// While shuffled: up next (track ids) as it was before, the order to put back.
    pub unshuffled: Vec<u32>,
    /// Keep it going is on for the room (#125, #129).
    pub keep_going: bool,
    /// #130: private: off every list; only people who have been in it, or
    /// were invited while it is private, get in.
    pub is_private: bool,
    /// #130: I may share a link to it: it is public, and I can control the
    /// player or it is a personal Jam that lets friends join.
    pub can_share: bool,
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
    /// Turns shuffle on or off for the room, putting what's after the current
    /// track in `order` (a shuffle drawn by the app, or the order to put back).
    /// Needs control.
    SetShuffle {
        on: bool,
        order: Vec<u32>,
    },
    /// Turns Keep it going on or off for the room. Needs control.
    SetKeepGoing {
        on: bool,
    },
    /// #130: makes the room private, or public again. Needs control.
    SetPrivate {
        on: bool,
    },
}

/// Who did what in the Jam, for its chat ("Maya skipped to Song") and a toast.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct JamAction {
    pub by: ProfileView,
    pub from_me: bool,
    /// "added", "added_next", "removed", "moved", "picked", "played",
    /// "paused", "seeked", "next", "prev", "cleared", "shuffled",
    /// "shuffle_on", "shuffle_off", "keep_going_on", "keep_going_off",
    /// "private_on" or "private_off".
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
    /// #130: it was made private and I haven't been in it: no joining from here.
    pub is_private: bool,
}

// ------------------------------------------------------------------ helpers

pub(crate) fn net_err(e: String) -> HopError {
    HopError::Invalid { msg: e }
}

/// Where the tokens of my personal Jams are kept (room ‖ token, 32 bytes each).
const OPENED_META: &str = "jam.opened";

/// The event that makes the app read `key` (and its Jam card) again.
fn chat_changed(key: ChatKey) -> HopEvent {
    match key {
        ChatKey::Direct(p) => HopEvent::MessagesChanged {
            with_feed: p.to_feed_id(),
        },
        ChatKey::Group(g) => HopEvent::GroupsChanged { group_id: hex(&g) },
    }
}

/// The events of the room sealed with `key` and `tag` that `authors` posted
/// to their feeds (newest day), read from `store`.
pub(crate) fn relay_events_in(
    store: &hop_store::Store,
    key: &[u8; 32],
    tag: &[u8; 16],
    authors: &[PublicKey],
    limit: u32,
) -> Vec<Event> {
    let since = hop_proto::now_ms() - RELAY_HORIZON_MS;
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for a in authors {
        if !seen.insert(*a) {
            continue;
        }
        for m in store
            .messages_of_kind(a, ContentKind::JamRelay, since, limit)
            .unwrap_or_default()
        {
            if let Content::JamRelay { tag: t, sealed } = m.content
                && t == *tag
                && let Some(evs) = jam_room::open_relay(key, tag, &sealed)
            {
                out.extend(evs);
            }
        }
    }
    out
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
        JamCommand::SetShuffle { on, order } => Command::with_modes(order, &[Mode::Shuffle(on)]),
        JamCommand::SetKeepGoing { on } => Command::with_modes(Vec::new(), &[Mode::KeepGoing(on)]),
        JamCommand::SetPrivate { on } => Command::with_modes(Vec::new(), &[Mode::Private(on)]),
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
                    let p = ctx.person(&PublicKey(t.added_by))?;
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
            host: ctx.person(&snap.host)?,
            am_host: snap.am_host,
            members: snap
                .members
                .iter()
                .map(|m| ctx.person(m))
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
            shuffle: snap.modes.shuffle,
            unshuffled: snap.modes.unshuffled.clone(),
            keep_going: snap.modes.keep_going,
            is_private: snap.modes.private,
            can_share: crate::jam_links::can_share(snap, &self.inner.me),
        })
    }

    fn jam_line(&self, ctx: &Ctx, line: &ChatLine) -> Result<JamChatLine, HopError> {
        let from = PublicKey(line.from);
        let author = ctx.person(&from)?;
        Ok(JamChatLine {
            id: line.id,
            from_me: from == self.inner.me || from == self.inner.identity.public(),
            author,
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
        let check = (!joined && !item.jam_ended && !seen_end)
            .then(|| self.chat_jam_check(ctx.store, key, invite, item.ts, hop_proto::now_ms()));
        let ended = !joined && (item.jam_ended || seen_end || check.is_some_and(|c| c.over));
        Ok(JamInviteView {
            room: hex(&invite.room),
            title: invite.title.clone(),
            host: ctx.person(&PublicKey(invite.host))?,
            ended,
            joined,
            is_private: !ended
                && check.is_some_and(|c| c.private_since.is_some_and(|t| item.ts < t)),
        })
    }

    /// Has the chat Jam of `invite` gone quiet: older than the quiet window
    /// with nothing posted in its room within it, by anyone? Joining and
    /// ringing go by this alone: who its log says is in it may be behind
    /// (their records still on the way), so a room it calls empty is still
    /// knocked on, and joined if someone answers.
    pub(crate) fn chat_jam_quiet(
        &self,
        store: &hop_store::Store,
        key: &ChatKey,
        invite: &JamInvite,
        posted_ms: i64,
        now: i64,
    ) -> bool {
        self.chat_jam_check(store, key, invite, posted_ms, now)
            .quiet
    }

    /// Looks into the chat Jam of `invite` (posted at `posted_ms` in `key`):
    /// see [`QuietCheck`].
    fn chat_jam_check(
        &self,
        store: &hop_store::Store,
        key: &ChatKey,
        invite: &JamInvite,
        posted_ms: i64,
        now: i64,
    ) -> QuietCheck {
        let quiet = self.live_times().0;
        let fresh = now.saturating_sub(posted_ms) < quiet;
        let room = invite.room;
        let ttl = QUIET_CHECK_MS.min(quiet / 10);
        let (rkey, tag) = jam_room::relay_keys(&room, &invite.token);
        let mut check = QuietCheck {
            at: now,
            quiet: false,
            over: false,
            private_since: None,
            tag,
            chat: *key,
        };
        {
            let jam = lock(&self.inner.jam);
            if jam.current.as_ref().is_some_and(|c| c.room == room) {
                return check;
            }
            if let Some(c) = jam.quiet.get(&room)
                && now.saturating_sub(c.at) < ttl
            {
                return *c;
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
        let mut seen = HashSet::new();
        authors.retain(|a| seen.insert(*a));
        let since = now - quiet;
        // The tag comes from the room's token: only someone in the chat could post it.
        let active = fresh
            || authors.iter().any(|a| {
                store
                    .messages_of_kind(a, ContentKind::JamRelay, since, QUIET_READ)
                    .unwrap_or_default()
                    .iter()
                    .any(|m| matches!(&m.content, Content::JamRelay { tag: t, .. } if *t == tag))
            });
        let over = !active
            || {
                // Something happened lately: who does its log say is in it?
                let mut log = jam_room::RoomLog::new(room, &invite.token, invite.host);
                for e in relay_events_in(store, &rkey, &tag, &authors, RELAY_READ_LIMIT) {
                    let _ = log.insert(e);
                }
                let v = log.view();
                if v.modes.private && !v.has_been_in(&self.inner.me.0) {
                    check.private_since = Some(
                    log.events()
                        .filter(|e| matches!(&e.body.action, jam_room::Action::Cmd(c) if c.modes().any(|m| m == Mode::Private(true))))
                        .map(|e| e.body.ts)
                        .max()
                        .unwrap_or(i64::MAX),
                );
                }
                let present = v.present();
                let only_me = !present.is_empty() && present.iter().all(|k| *k == self.inner.me.0);
                // Mine are always here: "only me, and I'm not in" is sure. Nobody
                // in it is sure once it has settled: the last ones out leaving at
                // the same moment don't end it, but right after a Leave an empty
                // room may only be one whose newer members' records are on the way.
                let settled = now.saturating_sub(v.last_ts) >= EMPTY_SETTLE_MS;
                v.ended || (v.opened && (only_me || (present.is_empty() && settled)))
            };
        check.quiet = !active;
        check.over = over;
        let mut jam = lock(&self.inner.jam);
        if jam.current.as_ref().is_some_and(|c| c.room == room) {
            return QuietCheck {
                quiet: false,
                over: false,
                private_since: None,
                ..check
            };
        }
        if jam.quiet.len() >= MAX_QUIET_CHECKS {
            jam.quiet.clear();
        }
        jam.quiet.insert(room, check);
        check
    }

    /// #130: a relay record of a room I'm not in arrived (event pump): the
    /// cards of that room look again now, not after the cache runs out (so a
    /// Jam made private drops off within seconds). The chats to reload.
    pub(crate) fn jam_relay_elsewhere(&self, id: &MsgId) -> Vec<HopEvent> {
        let Ok(Some(msg)) = self.store().message(id) else {
            return Vec::new();
        };
        let Content::JamRelay { tag, .. } = msg.content else {
            return Vec::new();
        };
        let mut jam = lock(&self.inner.jam);
        let mut chats = Vec::new();
        jam.quiet.retain(|_, c| {
            if c.tag == tag {
                chats.push(c.chat);
                false
            } else {
                true
            }
        });
        chats.into_iter().map(chat_changed).collect()
    }

    /// The network was restarted in-process (`restart_network`): `cur` is the
    /// room I was in and `carry` what the old network held of it. Carries on
    /// in it, or, when that can't be done, leaves it and says so, so the app
    /// never shows a player for a room the network isn't in.
    pub(crate) fn jam_after_restart(
        &self,
        cur: Option<Current>,
        carry: Option<hop_net::jam_mesh::JamCarry>,
        announcing: Option<(RoomId, Option<jam_room::LiveBody>)>,
    ) {
        let Some(cur) = cur else {
            return;
        };
        let room = cur.room;
        let resumed = match carry.filter(|c| c.room == room) {
            Some(c) => match self.with_net(|n| n.jam_resume(c)) {
                Some(Ok(_)) => true,
                Some(Err(e)) => {
                    tracing::warn!("jam: could not carry on after the restart: {e}");
                    false
                }
                None => false,
            },
            None => false,
        };
        if resumed {
            lock(&self.inner.jam).current = Some(cur);
            let body = announcing.filter(|(r, _)| *r == room).and_then(|(_, b)| b);
            self.keep_announcing(room, body);
            tracing::info!("jam: carried on in the room after the network restart");
            return;
        }
        self.jam_gone(cur);
    }

    /// I'm out of `cur` without having left it (the network dropped it, or
    /// was stopped): forget it and tell the app, which closes its player and
    /// looks at its lists again.
    pub(crate) fn jam_gone(&self, cur: Current) {
        self.forget_room(cur.room, false);
        let mut out = vec![HopEvent::JamEnded {
            room: hex(&cur.room),
            chat: cur.chat.as_ref().map(chat_id).unwrap_or_default(),
            reason: "gone".into(),
        }];
        out.extend(cur.chat.map(chat_changed));
        if cur.chat.is_none() {
            out.push(HopEvent::FriendsJamsChanged);
        }
        self.emit(out);
    }

    /// The core thinks I'm in a room the network isn't in (it dropped out
    /// under me): forget it and tell the app, so it stops showing a player.
    fn jam_lost_check(&self) {
        let cur = lock(&self.inner.jam).current.clone();
        let Some(cur) = cur else {
            return;
        };
        if self
            .with_net(|n| n.jam_snapshot())
            .flatten()
            .is_some_and(|s| s.room == cur.room)
        {
            return;
        }
        self.jam_after_restart(Some(cur), None, None);
    }

    /// My personal Jams' tokens, also those from before the app restarted.
    pub(crate) fn opened_tokens(&self) -> HashMap<RoomId, Token> {
        let mut out = HashMap::new();
        if let Ok(Some(raw)) = self.store().meta_get(OPENED_META) {
            for c in raw.as_chunks::<32>().0 {
                let mut r = [0u8; 16];
                let mut t = [0u8; 16];
                r.copy_from_slice(&c[..16]);
                t.copy_from_slice(&c[16..]);
                out.insert(r, t);
            }
        }
        out.extend(lock(&self.inner.jam).opened.iter().map(|(r, t)| (*r, *t)));
        out
    }

    /// Remembers that I opened the personal Jam `room`, also across app restarts.
    pub(crate) fn remember_opened(&self, room: RoomId, token: Token) {
        lock(&self.inner.jam).remember_opened(room, token);
        let mut all: Vec<u8> = Vec::new();
        let mut store = self.store();
        if let Ok(Some(raw)) = store.meta_get(OPENED_META) {
            for c in raw.as_chunks::<32>().0 {
                if c[..16] != room {
                    all.extend_from_slice(c);
                }
            }
        }
        let keep = (MAX_RELAY_KEYS - 1) * 32;
        if all.len() > keep {
            all.drain(..all.len() - keep);
        }
        all.extend_from_slice(&room);
        all.extend_from_slice(&token);
        if let Err(e) = store.meta_set(OPENED_META, &all) {
            tracing::debug!("jam: could not keep the token: {e}");
        }
    }

    /// Forgets the room I was in; `over` remembers that it ended for everyone.
    fn forget_room(&self, room: RoomId, over: bool) {
        let mut jam = lock(&self.inner.jam);
        // Its card, Live now and Discover look again at once.
        jam.quiet.remove(&room);
        if over {
            if jam.ended.len() >= MAX_ENDED {
                jam.ended.clear();
            }
            jam.ended.insert(room);
        }
        if jam.current.as_ref().is_some_and(|c| c.room == room) {
            jam.current = None;
        }
        drop(jam);
        if over {
            self.links_ended(room);
        }
    }

    /// Turns a network Jam event into app events (called by the event pump).
    pub(crate) fn jam_event(&self, e: JamEvent) -> Vec<HopEvent> {
        let mut out = Vec::new();
        match e {
            JamEvent::Changed(snap) => {
                if snap.modes.private {
                    self.links_closed(snap.room); // #130
                }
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
                    Command::Shuffle { .. } => match cmd.modes().last() {
                        Some(Mode::Shuffle(true)) => ("shuffle_on", 0, 0),
                        Some(Mode::Shuffle(false)) => ("shuffle_off", 0, 0),
                        Some(Mode::KeepGoing(true)) => ("keep_going_on", 0, 0),
                        Some(Mode::KeepGoing(false)) => ("keep_going_off", 0, 0),
                        Some(Mode::Private(true)) => ("private_on", 0, 0),
                        Some(Mode::Private(false)) => ("private_off", 0, 0),
                        None => ("shuffled", 0, 0),
                    },
                    Command::Ended { .. } => return out,
                };
                let store = self.store();
                let blobs = self.blobs();
                if let Ok(ctx) = Ctx::new(&store, &blobs)
                    && let Ok(p) = ctx.person(&by)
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
                    out.push(chat_changed(k));
                } else {
                    out.push(HopEvent::FriendsJamsChanged);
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
    pub(crate) fn post_relay(&self, room: RoomId, events: &[Event]) {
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

    /// Rust-only (tests): goes silent in the room without a word (an app
    /// frozen in the background): links stay open, nothing is read or sent.
    /// `false` thaws it.
    pub fn jam_freeze(&self, frozen: bool) {
        self.with_net(|n| n.jam_freeze(frozen));
    }

    /// Rust-only (tests): the network loses the room under me (as a restart
    /// of 0.9.1 did): the core still thinks I'm in it.
    pub fn jam_net_drop(&self) {
        self.with_net(|n| n.jam_vanish());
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
        let mut candidates = self.jam_candidates(&key, PublicKey(invite.host))?;
        // Whoever posted the card next (#130: while the room is private, its
        // phone is the one that lets me in), before a big group's cut-off.
        if let Some(i) = candidates.iter().skip(1).position(|p| *p == item.author) {
            let who = candidates.remove(i + 1);
            candidates.insert(1, who);
        }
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

    /// Posts the invite of the Jam I am in to another chat. While the room is
    /// private (#130), this phone lets the chat's people in.
    pub fn jam_invite(&self, chat: String) -> Result<(), HopError> {
        let key = parse_chat(&chat)?;
        let invite = lock(&self.inner.jam)
            .current
            .as_ref()
            .map(|c| c.invite.clone())
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))?;
        let people = match key {
            ChatKey::Direct(p) => vec![p],
            ChatKey::Group(g) => self
                .store()
                .group_state(&g)?
                .map(|s| s.members)
                .unwrap_or_default(),
        };
        self.with_net(|n| n.jam_allow(&people));
        self.post_invite(&key, &invite)
    }

    pub fn jam_command(&self, command: JamCommand) -> Result<(), HopError> {
        let r = self
            .with_net(|n| n.jam_command(to_command(command)))
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))
            .and_then(|r| r.map_err(net_err));
        if r.is_err() {
            self.jam_lost_check();
        }
        r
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
        let r = self
            .with_net(|n| n.jam_say(text))
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))
            .and_then(|r| r.map_err(net_err));
        if r.is_err() {
            self.jam_lost_check();
        }
        r
    }

    /// Leaves the Jam. A host hands it to the next person, or with
    /// `end_for_everyone` (or when alone) ends it.
    pub fn jam_leave(&self, end_for_everyone: bool) {
        let in_net = self.with_net(|n| n.jam_snapshot()).flatten().is_some();
        if !in_net {
            // The network wasn't in it (it dropped out under me): the app
            // still hears that I'm out, and its lists look again.
            self.jam_lost_check();
            return;
        }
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
