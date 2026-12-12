//! Jam: listening to music and watching videos together (ALPN `hop/jam/1`).
//!
//! A Jam is a fleeting room: nothing about it is written to a feed except the
//! invite ([`JamInvite`], a chat body) and, when it is over, a [`crate::chat::ChatBody::JamEnded`].
//! The room itself lives in memory on the phones in it.
//!
//! One phone hosts (star topology): every member keeps one QUIC connection to
//! the host with one bi-stream carrying `u32 BE length ‖ postcard(Frame)`, each
//! ≤ [`MAX_FRAME`]. The host is authoritative: members send [`Command`]s, the
//! host applies them to its [`JamState`] in arrival order and sends the new
//! state (with a higher `rev`) to everyone, the sender included.
//!
//! ```text
//! member                                     host
//!   connect(hop/jam/1), open bi ──Join{room, token}──►
//!                               ◄──Welcome{state, members, chat}──   (or Redirect / Refused)
//!   Command ─►  ◄─ State          Chat ─►  ◄─ Chat(with id, from, ts)
//!   Ping ─►  ◄─ Pong{host clock}  ◄─ Presence on join/leave
//!   Leave ─►                      ◄─ Leave (host hands over) / End (room over)
//! ```
//!
//! The play position is a timeline, not a stream of positions: `position_ms`
//! at `at_ms` on the host's clock, advancing in real time while `playing`.
//! Members estimate the host's clock from Ping/Pong and seek when their player
//! drifts from the timeline by more than [`DRIFT_MS`].
//!
//! ## `hop/jam/2` (0.7): who may control the player
//!
//! Frames are strict postcard (canonical, no trailing bytes), so a 0.6 phone
//! can't skip a frame or field it doesn't know: it drops the link. New frames
//! therefore travel only on links that negotiated [`ALPN_V2`]. A 0.7 phone
//! offers `hop/jam/2` first and `hop/jam/1` second and serves both; a 0.6 phone
//! offers and serves only `hop/jam/1`, and gets exactly the 0.6 frames. Every
//! frame of `hop/jam/1` encodes the same on both.
//!
//! On a `hop/jam/2` link the host also sends [`Frame::Control`] (after the
//! Welcome and on every change): whether everyone, only the host, or chosen
//! members may play, pause, seek, skip and reorder ([`Control::permits`]). The
//! host ignores commands from members without control. The default,
//! [`ControlMode::Everyone`], is how 0.6 rooms work; a member of a 0.6 host
//! assumes it. Handing the host role to someone ("make host") needs no new
//! frame: the host moves them to the front of the member list (`Presence`) and
//! leaves (`Leave`); everyone, a 0.6 phone included, then follows the usual
//! hand-over to the first remaining member, and the old host rejoins.
//!
//! ## Long queues (0.7)
//!
//! A 0.6 phone accepts at most [`MAX_QUEUE`] tracks in a [`JamState`], and every
//! frame is at most [`MAX_FRAME`]. A 0.7 host keeps up to [`MAX_QUEUE_V2`]:
//!
//! - `hop/jam/1` links get [`JamState::window`]: the same state with a slice of
//!   at most [`MAX_QUEUE`] tracks around the current one. A `Move` from such a
//!   member names an index in that slice; the host shifts it by
//!   [`JamState::window_start`].
//! - `hop/jam/2` links get [`Frame::Applied`] after every change (the command,
//!   which members replay with [`JamState::apply`]) instead of the whole state,
//!   and the whole state only when they need it (joining, [`Frame::Resync`]):
//!   a `State` when it fits, else [`Frame::Sync`] followed by [`Frame::Tracks`]
//!   ([`JamState::sync_frames`], put back together by [`SyncAssembler`]).
//! - [`Command::Clear`] travels only on `hop/jam/2` links.

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::message::bad_chars;

pub const ALPN: &[u8] = b"hop/jam/1";
/// `hop/jam/1` plus [`Frame::Control`] (0.7). Offered first; 0.6 phones only speak [`ALPN`].
pub const ALPN_V2: &[u8] = b"hop/jam/2";
/// Largest frame body (a Welcome with a full `hop/jam/1` queue and recent chat fits).
pub const MAX_FRAME: usize = 256 * 1024;
/// People in one room, the host included.
pub const MAX_MEMBERS: usize = 16;
/// Tracks in a `JamState` on the wire: the most a 0.6 phone accepts in a queue,
/// so the most a `State` or `Welcome` carries, and the most tracks in one `Add`
/// or one [`Frame::Tracks`].
pub const MAX_QUEUE: usize = 200;
/// Tracks in a room's queue on a 0.7 host. Not unlimited: every member holds
/// the whole queue in memory and the app shows it as one list, and a new
/// member downloads it (25 frames at most). 5,000 songs is two weeks of music.
pub const MAX_QUEUE_V2: usize = 5000;
/// Tracks before the current one that a `hop/jam/1` window keeps (for `Prev`).
pub const WINDOW_BEHIND: usize = 10;
pub const MAX_ROOM_TITLE_CHARS: usize = 64;
pub const MAX_TRACK_TITLE_CHARS: usize = 100;
pub const MAX_ARTIST_CHARS: usize = 60;
pub const MAX_CHAT_CHARS: usize = 300;
/// Chat lines a Welcome carries (the newest).
pub const MAX_CHAT_HISTORY: usize = 40;
/// YouTube video ids are 11 characters of `[A-Za-z0-9_-]`.
pub const VIDEO_ID_LEN: usize = 11;
/// Players seek back onto the shared timeline when they drift further than this.
pub const DRIFT_MS: u64 = 1500;
/// "Previous" within this much of a track's start goes to the previous track;
/// later it restarts the current one.
pub const PREV_RESTART_MS: u64 = 3000;

pub type RoomId = [u8; 16];
pub type Token = [u8; 16];

/// The invitation posted in a chat (private or group) as a chat body. Anyone
/// holding it may join: the token is the capability, and it only ever travels
/// inside end-to-end encrypted chat messages.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct JamInvite {
    pub room: RoomId,
    /// The host's feed (= node) id when the invite was sent.
    pub host: [u8; 32],
    pub title: String,
    pub token: Token,
}

impl JamInvite {
    pub fn validate(&self) -> Result<(), ProtoError> {
        if !room_title_ok(&self.title) {
            return Err(ProtoError::Invalid("bad jam title".into()));
        }
        Ok(())
    }
}

fn text_ok(t: &str, max: usize, may_be_empty: bool) -> bool {
    t.chars().count() <= max && !bad_chars(t) && (may_be_empty || !t.trim().is_empty())
}

pub fn room_title_ok(t: &str) -> bool {
    text_ok(t, MAX_ROOM_TITLE_CHARS, false) && !t.contains('\n')
}

/// True for an 11-character YouTube video id.
pub fn video_id_ok(v: &str) -> bool {
    v.len() == VIDEO_ID_LEN
        && v.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

/// A track to add: a YouTube video with what the adder knows about it.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct NewTrack {
    pub video: String,
    pub title: String,
    pub artist: String,
    /// 0 when unknown.
    pub duration_ms: u32,
}

impl NewTrack {
    pub fn validate(&self) -> Result<(), ProtoError> {
        if !video_id_ok(&self.video)
            || !text_ok(&self.title, MAX_TRACK_TITLE_CHARS, true)
            || !text_ok(&self.artist, MAX_ARTIST_CHARS, true)
        {
            return Err(ProtoError::Invalid("bad track".into()));
        }
        Ok(())
    }
}

/// A track in the queue. `id` is unique within the room (never reused).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Track {
    pub id: u32,
    pub video: String,
    pub title: String,
    pub artist: String,
    pub duration_ms: u32,
    pub added_by: [u8; 32],
}

impl Track {
    pub fn validate(&self) -> Result<(), ProtoError> {
        if !video_id_ok(&self.video)
            || !text_ok(&self.title, MAX_TRACK_TITLE_CHARS, true)
            || !text_ok(&self.artist, MAX_ARTIST_CHARS, true)
        {
            return Err(ProtoError::Invalid("bad track".into()));
        }
        Ok(())
    }
}

/// What members ask the host to do. Tracks are named by id, so a command
/// still means the same thing after someone else reordered the queue.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Command {
    /// Appends (or with `next`, inserts after the current track). An idle room starts playing.
    Add {
        tracks: Vec<NewTrack>,
        next: bool,
    },
    Remove {
        item: u32,
    },
    /// Moves `item` to index `to` (clamped to the end).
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
    /// `item` finished playing on the sender's player. Only counts while `item`
    /// is current, so every member reporting the same end advances once.
    Ended {
        item: u32,
    },
    /// `hop/jam/2` only (0.7): takes every track out of the queue except the
    /// current one, which keeps playing.
    Clear,
    /// `hop/jam/2` only (0.7): puts the tracks after the current one (all of
    /// them with none current) in this order, by id: a shuffle, drawn by the
    /// sender. Ids that aren't there are skipped; tracks not named keep their
    /// order after the named ones. The current track keeps playing. A member of
    /// a 0.6 host sends the same as `Move`s.
    Shuffle {
        order: Vec<u32>,
    },
}

/// The shared player.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct JamState {
    pub queue: Vec<Track>,
    /// Id of the track playing (or paused), if any.
    pub current: Option<u32>,
    pub playing: bool,
    /// Position at `at_ms`.
    pub position_ms: u64,
    /// Host clock (unix ms) at which the position was `position_ms`.
    pub at_ms: i64,
    /// Bumped on every change; members ignore anything not newer.
    pub rev: u64,
    /// Next track id (carried so that a new host never reuses one).
    pub next_id: u32,
}

impl JamState {
    /// The position on the timeline at host time `now_ms`.
    pub fn position_at(&self, now_ms: i64) -> u64 {
        if !self.playing {
            return self.position_ms;
        }
        let elapsed = now_ms.saturating_sub(self.at_ms).max(0) as u64;
        let pos = self.position_ms.saturating_add(elapsed);
        match self.current_track() {
            Some(t) if t.duration_ms > 0 => pos.min(t.duration_ms as u64),
            _ => pos,
        }
    }

    /// The track playing, if the timeline at host time `now_ms` is more than
    /// `grace_ms` past its end: a song no player said had ended (held back on
    /// a hidden phone, or stalled at its very end).
    pub fn overrun(&self, now_ms: i64, grace_ms: u64) -> Option<u32> {
        let t = self.current_track().filter(|t| t.duration_ms > 0)?;
        let elapsed = now_ms.saturating_sub(self.at_ms).max(0) as u64;
        let pos = self.position_ms.saturating_add(elapsed);
        (self.playing && pos > u64::from(t.duration_ms).saturating_add(grace_ms)).then_some(t.id)
    }

    pub fn index_of(&self, item: u32) -> Option<usize> {
        self.queue.iter().position(|t| t.id == item)
    }

    pub fn current_index(&self) -> Option<usize> {
        self.current.and_then(|c| self.index_of(c))
    }

    pub fn current_track(&self) -> Option<&Track> {
        self.current_index().and_then(|i| self.queue.get(i))
    }

    /// The tracks after the current one (all of them with none current): what `Shuffle` reorders.
    pub fn up_next(&self) -> &[Track] {
        let start = self.current_index().map_or(0, |i| i + 1);
        self.queue.get(start..).unwrap_or_default()
    }

    fn start(&mut self, item: Option<u32>, playing: bool, now_ms: i64) {
        self.current = item;
        self.playing = playing && item.is_some();
        self.position_ms = 0;
        self.at_ms = now_ms;
    }

    /// To the track after the current one, or stopped at the start of the last.
    fn advance(&mut self, now_ms: i64) {
        let next = self
            .current_index()
            .and_then(|i| self.queue.get(i + 1))
            .map(|t| t.id);
        match next {
            Some(id) => self.start(Some(id), true, now_ms),
            None => {
                // The queue finished: stay on the last track, stopped at its end.
                let cur = self.current;
                self.start(cur, false, now_ms);
                if let Some(t) = self.current_track() {
                    self.position_ms = t.duration_ms as u64;
                }
            }
        }
    }

    /// The queue played to its end: stopped at the end of the last track (a
    /// track of unknown length can't tell, so it counts as paused).
    pub fn finished(&self) -> bool {
        !self.playing
            && self
                .current_index()
                .is_some_and(|i| i + 1 == self.queue.len())
            && self
                .current_track()
                .is_some_and(|t| t.duration_ms > 0 && self.position_ms >= t.duration_ms as u64)
    }

    /// Applies `cmd` from `by` at host time `now_ms`. Returns true (and bumps
    /// `rev`) if anything changed. Commands about unknown tracks change nothing.
    pub fn apply(&mut self, cmd: &Command, by: [u8; 32], now_ms: i64) -> bool {
        self.apply_as(cmd, by, now_ms, true)
    }

    /// [`JamState::apply`], where `controls` says whether `by` controls the player
    /// ([`Control::can_control`]): adding to an idle or finished queue starts playing
    /// only for someone who does (anyone else just queues). Every phone in the room
    /// knows the control setting, so all of them come to the same state.
    pub fn apply_as(&mut self, cmd: &Command, by: [u8; 32], now_ms: i64, controls: bool) -> bool {
        let before = self.clone();
        self.apply_effect(cmd, by, now_ms, controls);
        let changed = *self != before;
        self.rev = before.rev;
        if changed {
            self.rev = before.rev + 1;
        }
        changed
    }

    /// [`JamState::apply_as`] without telling whether anything changed (and
    /// without touching `rev`): no copy of the state, for replaying long logs
    /// (`crate::jam_room`).
    pub fn apply_effect(&mut self, cmd: &Command, by: [u8; 32], now_ms: i64, controls: bool) {
        let pos = self.position_at(now_ms);
        match cmd {
            Command::Add { tracks, next } => {
                let room = MAX_QUEUE_V2.saturating_sub(self.queue.len());
                let start_at = match (next, self.current_index()) {
                    (true, Some(i)) => i + 1,
                    _ => self.queue.len(),
                };
                let idle = controls && (self.current_index().is_none() || self.finished());
                let mut first = None;
                let valid = tracks.iter().filter(|t| t.validate().is_ok()).take(room);
                for (at, t) in (start_at..).zip(valid) {
                    let id = self.next_id;
                    self.next_id = self.next_id.wrapping_add(1);
                    first.get_or_insert(id);
                    self.queue.insert(
                        at,
                        Track {
                            id,
                            video: t.video.clone(),
                            title: t.title.clone(),
                            artist: t.artist.clone(),
                            duration_ms: t.duration_ms,
                            added_by: by,
                        },
                    );
                }
                if idle && first.is_some() {
                    self.start(first, true, now_ms);
                }
            }
            Command::Remove { item } => {
                if let Some(i) = self.index_of(*item) {
                    if self.current == Some(*item) {
                        match self.queue.get(i + 1).map(|t| t.id) {
                            Some(next) => {
                                let playing = self.playing;
                                self.start(Some(next), playing, now_ms);
                            }
                            None => self.start(None, false, now_ms),
                        }
                    }
                    self.queue.remove(i);
                }
            }
            Command::Move { item, to } => {
                if let Some(i) = self.index_of(*item) {
                    let t = self.queue.remove(i);
                    let to = (*to as usize).min(self.queue.len());
                    self.queue.insert(to, t);
                }
            }
            Command::Select { item } => {
                if self.index_of(*item).is_some() {
                    self.start(Some(*item), true, now_ms);
                }
            }
            Command::Play => {
                if self.finished() {
                    // Play again after the end: the last track from its start.
                    let cur = self.current;
                    self.start(cur, true, now_ms);
                } else if self.current_index().is_none() {
                    let first = self.queue.first().map(|t| t.id);
                    self.start(first, true, now_ms);
                } else if !self.playing {
                    self.playing = true;
                    self.position_ms = pos;
                    self.at_ms = now_ms;
                }
            }
            Command::Pause => {
                if self.playing {
                    self.playing = false;
                    self.position_ms = pos;
                    self.at_ms = now_ms;
                }
            }
            Command::Seek { position_ms } => {
                if let Some(t) = self.current_track() {
                    let mut p = *position_ms;
                    if t.duration_ms > 0 {
                        p = p.min(t.duration_ms as u64);
                    }
                    self.position_ms = p;
                    self.at_ms = now_ms;
                }
            }
            Command::Next => {
                if self.current_index().is_some() {
                    self.advance(now_ms);
                }
            }
            Command::Prev => {
                if let Some(i) = self.current_index() {
                    if pos > PREV_RESTART_MS || i == 0 {
                        self.position_ms = 0;
                        self.at_ms = now_ms;
                    } else {
                        let prev = self.queue.get(i - 1).map(|t| t.id);
                        self.start(prev, true, now_ms);
                    }
                }
            }
            Command::Ended { item } => {
                if self.current == Some(*item) && !self.finished() {
                    // The end of a track of unknown length tells its length: a finished
                    // queue then shows as finished (stopped at the end).
                    if let Some(i) = self.current_index()
                        && i + 1 == self.queue.len()
                        && self.queue[i].duration_ms == 0
                        && pos > 0
                    {
                        self.queue[i].duration_ms = u32::try_from(pos).unwrap_or(u32::MAX);
                    }
                    self.advance(now_ms);
                }
            }
            Command::Clear => {
                let cur = self.current;
                self.queue.retain(|t| Some(t.id) == cur);
            }
            Command::Shuffle { order } => {
                let start = self.current_index().map_or(0, |i| i + 1);
                let mut rest = self.queue.split_off(start);
                let mut placed = Vec::with_capacity(rest.len());
                for id in order {
                    if let Some(p) = rest.iter().position(|t| t.id == *id) {
                        placed.push(rest.remove(p));
                    }
                }
                self.queue.extend(placed);
                self.queue.extend(rest);
            }
        }
    }

    /// A state as it may travel in a `State` or `Welcome` (at most [`MAX_QUEUE`] tracks).
    pub fn validate(&self) -> Result<(), ProtoError> {
        self.validate_up_to(MAX_QUEUE)
    }

    /// Consistency, with at most `max_queue` tracks.
    pub fn validate_up_to(&self, max_queue: usize) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        if self.queue.len() > max_queue {
            return bad("queue too long");
        }
        let mut ids = std::collections::HashSet::new();
        for t in &self.queue {
            if !ids.insert(t.id) || t.id >= self.next_id {
                return bad("bad track id");
            }
            t.validate()?;
        }
        if let Some(c) = self.current
            && !ids.contains(&c)
        {
            return bad("current track not in queue");
        }
        if self.playing && self.current.is_none() {
            return bad("playing nothing");
        }
        Ok(())
    }
}

impl JamState {
    /// Where [`JamState::window`] starts in the queue: up to [`WINDOW_BEHIND`]
    /// tracks before the current one, never so late that the window is short.
    pub fn window_start(&self) -> usize {
        let len = self.queue.len();
        if len <= MAX_QUEUE {
            return 0;
        }
        self.current_index()
            .map_or(0, |i| i.saturating_sub(WINDOW_BEHIND))
            .min(len - MAX_QUEUE)
    }

    /// The state for a `hop/jam/1` (0.6) member: at most [`MAX_QUEUE`] tracks
    /// around the current one, everything else the same.
    pub fn window(&self) -> JamState {
        if self.queue.len() <= MAX_QUEUE {
            return self.clone();
        }
        let start = self.window_start();
        JamState {
            queue: self.queue[start..start + MAX_QUEUE].to_vec(),
            ..self.clone()
        }
    }

    /// The whole state for a `hop/jam/2` member: a `State` when the queue fits
    /// in one, else a [`Frame::Sync`] and [`Frame::Tracks`] of [`MAX_QUEUE`] each.
    pub fn sync_frames(&self) -> Vec<Frame> {
        if self.queue.len() <= MAX_QUEUE {
            return vec![Frame::State(self.clone())];
        }
        let mut out = vec![Frame::Sync(SyncHead {
            current: self.current,
            playing: self.playing,
            position_ms: self.position_ms,
            at_ms: self.at_ms,
            rev: self.rev,
            next_id: self.next_id,
            total: self.queue.len() as u32,
        })];
        out.extend(self.queue.chunks(MAX_QUEUE).map(|c| Frame::Tracks {
            rev: self.rev,
            tracks: c.to_vec(),
        }));
        out
    }
}

/// The start of a whole state sent in parts: everything but the queue, and
/// how many tracks follow in [`Frame::Tracks`].
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SyncHead {
    pub current: Option<u32>,
    pub playing: bool,
    pub position_ms: u64,
    pub at_ms: i64,
    pub rev: u64,
    pub next_id: u32,
    pub total: u32,
}

/// Puts a [`Frame::Sync`] and its [`Frame::Tracks`] back together.
#[derive(Debug, Default)]
pub struct SyncAssembler {
    head: Option<SyncHead>,
    tracks: Vec<Track>,
}

impl SyncAssembler {
    /// Starts over with `head` (dropping anything half received).
    pub fn head(&mut self, head: SyncHead) {
        self.head = Some(head);
        self.tracks.clear();
    }

    /// Adds a part. The whole state once the last part is in (`Err` if it is
    /// not consistent); `None` while more is due, or for a part of no sync in
    /// progress (dropped).
    pub fn tracks(&mut self, rev: u64, tracks: Vec<Track>) -> Option<Result<JamState, ProtoError>> {
        let h = self.head.as_ref()?;
        let total = h.total as usize;
        if h.rev != rev || self.tracks.len() + tracks.len() > total {
            self.head = None;
            self.tracks.clear();
            return Some(Err(ProtoError::Invalid("sync out of step".into())));
        }
        self.tracks.extend(tracks);
        if self.tracks.len() < total {
            return None;
        }
        let h = self.head.take()?;
        let s = JamState {
            queue: std::mem::take(&mut self.tracks),
            current: h.current,
            playing: h.playing,
            position_ms: h.position_ms,
            at_ms: h.at_ms,
            rev: h.rev,
            next_id: h.next_id,
        };
        Some(s.validate_up_to(MAX_QUEUE_V2).map(|_| s))
    }

    /// A sync is half received.
    pub fn busy(&self) -> bool {
        self.head.is_some()
    }
}

impl Command {
    /// A `Shuffle` that puts up next in `order` (track ids) and sets `modes`.
    pub fn with_modes(mut order: Vec<u32>, modes: &[Mode]) -> Command {
        order.retain(|id| Mode::of(*id).is_none());
        order.extend(modes.iter().map(|m| m.id()));
        Command::Shuffle { order }
    }

    /// The modes this command sets (only a `Shuffle` sets any).
    pub fn modes(&self) -> impl Iterator<Item = Mode> + '_ {
        let ids: &[u32] = match self {
            Command::Shuffle { order } => order,
            _ => &[],
        };
        ids.iter().filter_map(|id| Mode::of(*id))
    }

    pub fn validate(&self) -> Result<(), ProtoError> {
        if let Command::Shuffle { order } = self {
            let mut seen = std::collections::HashSet::new();
            if order.len() > MAX_QUEUE_V2 || !order.iter().all(|id| seen.insert(*id)) {
                return Err(ProtoError::Invalid("bad order".into()));
            }
        }
        if let Command::Add { tracks, .. } = self {
            if tracks.is_empty() || tracks.len() > MAX_QUEUE {
                return Err(ProtoError::Invalid("bad track list".into()));
            }
            for t in tracks {
                t.validate()?;
            }
        }
        Ok(())
    }
}

/// What a room is set to besides its player (#129), the same on every phone in
/// it. A mode rides a `Shuffle` order as an id no track has (track ids stay
/// below 2^30): 0.9.0 and 0.9.1 phones skip it, so their queue comes out the same.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    /// Up next is shuffled; the order it was in is kept, to put back.
    Shuffle(bool),
    /// Keep it going (#125): the acting host adds suggestions as the queue runs out.
    KeepGoing(bool),
    /// Private (#130): off every list, and only people who have been in the
    /// room or were invited while it is private are let in. Phones without it
    /// skip it like any id no track has.
    Private(bool),
}

/// The first id a [`Mode`] rides on (`Private` takes the two below it).
const MODE_BASE: u32 = u32::MAX - 5;

impl Mode {
    pub fn id(self) -> u32 {
        MODE_BASE
            + match self {
                Mode::Private(false) => 0,
                Mode::Private(true) => 1,
                Mode::Shuffle(false) => 2,
                Mode::Shuffle(true) => 3,
                Mode::KeepGoing(false) => 4,
                Mode::KeepGoing(true) => 5,
            }
    }

    pub fn of(id: u32) -> Option<Mode> {
        match id.checked_sub(MODE_BASE)? {
            0 => Some(Mode::Private(false)),
            1 => Some(Mode::Private(true)),
            2 => Some(Mode::Shuffle(false)),
            3 => Some(Mode::Shuffle(true)),
            4 => Some(Mode::KeepGoing(false)),
            5 => Some(Mode::KeepGoing(true)),
            _ => None,
        }
    }
}

/// The room's modes as its commands leave them.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Modes {
    pub shuffle: bool,
    /// Up next (track ids) as it was when shuffle went on: the order to put back.
    pub unshuffled: Vec<u32>,
    pub keep_going: bool,
    /// #130: see [`Mode::Private`].
    pub private: bool,
}

impl Modes {
    /// Takes the modes `cmd` sets, `s` being the state before it applies.
    /// True if any changed.
    pub fn take(&mut self, cmd: &Command, s: &JamState) -> bool {
        let mut changed = false;
        for m in cmd.modes() {
            match m {
                Mode::Shuffle(true) if !self.shuffle => {
                    self.shuffle = true;
                    self.unshuffled = s.up_next().iter().map(|t| t.id).collect();
                }
                Mode::Shuffle(false) if self.shuffle => {
                    self.shuffle = false;
                    self.unshuffled.clear();
                }
                Mode::KeepGoing(on) if self.keep_going != on => self.keep_going = on,
                Mode::Private(on) if self.private != on => self.private = on,
                _ => continue,
            }
            changed = true;
        }
        changed
    }
}

/// Who may control the shared player besides the host.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum ControlMode {
    /// Anyone in the room (0.6 rooms work this way).
    #[default]
    Everyone,
    HostOnly,
    /// The host and the members in [`Control::allowed`].
    Chosen,
}

/// The host's control setting. `allowed` is kept while the mode is not
/// `Chosen`, so switching back restores the host's picks.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Control {
    pub mode: ControlMode,
    pub allowed: Vec<[u8; 32]>,
}

impl Control {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let a = &self.allowed;
        if a.len() > MAX_MEMBERS || a.iter().enumerate().any(|(i, x)| a[..i].contains(x)) {
            return Err(ProtoError::Invalid("bad control list".into()));
        }
        Ok(())
    }

    /// May `who` play, pause, seek, skip, reorder and remove in a room hosted by `host`?
    pub fn can_control(&self, who: &[u8; 32], host: &[u8; 32]) -> bool {
        who == host
            || match self.mode {
                ControlMode::Everyone => true,
                ControlMode::HostOnly => false,
                ControlMode::Chosen => self.allowed.contains(who),
            }
    }

    /// Does the host apply `cmd` from `by`? Without control a member may still
    /// add to the end of the queue, take out a track they added that is not
    /// playing, and report the end of the current track (every player does).
    pub fn permits(&self, cmd: &Command, state: &JamState, by: &[u8; 32], host: &[u8; 32]) -> bool {
        if self.can_control(by, host) {
            return true;
        }
        match cmd {
            Command::Add { next, .. } => !next,
            Command::Ended { .. } => true,
            Command::Remove { item } => {
                state.current != Some(*item)
                    && state
                        .queue
                        .iter()
                        .any(|t| t.id == *item && &t.added_by == by)
            }
            _ => false,
        }
    }

    /// Grants or takes back control for `who`, keeping only people in `members`.
    pub fn grant(&mut self, who: [u8; 32], on: bool, members: &[[u8; 32]]) {
        self.allowed.retain(|a| members.contains(a) && *a != who);
        if on && members.contains(&who) {
            self.allowed.push(who);
        }
    }
}

/// A chat line. Members send one with `id`, `from` and `ts` zero; the host
/// fills them in and sends it to everyone.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChatLine {
    pub id: u64,
    pub from: [u8; 32],
    pub text: String,
    pub ts: i64,
}

/// Why a join was turned away.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Refusal {
    /// No such room here (it ended, or this phone is not in it).
    NoRoom,
    BadToken,
    Full,
}

/// What a joiner gets: everything needed to play along, and to take over as
/// host should the host leave.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Welcome {
    pub room: RoomId,
    pub title: String,
    pub host: [u8; 32],
    /// Everyone in the room in the order they joined, the host first.
    pub members: Vec<[u8; 32]>,
    pub state: JamState,
    /// The newest chat lines, oldest first.
    pub chat: Vec<ChatLine>,
}

/// Variant order is part of the wire format.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Frame {
    Join {
        room: RoomId,
        token: Token,
    },
    Welcome(Welcome),
    /// "I am in that room but not its host: ask `host`."
    Redirect {
        host: [u8; 32],
    },
    Refused {
        reason: Refusal,
    },
    State(JamState),
    Command(Command),
    Chat(ChatLine),
    /// Everyone in the room in join order, the host first.
    Presence {
        members: Vec<[u8; 32]>,
    },
    /// From a member: I am leaving. From the host: I am leaving; the first
    /// remaining member in join order hosts from now on.
    Leave,
    /// From the host: the room is over for everyone.
    End,
    Ping {
        t_ms: i64,
    },
    /// `host_ms`: the host's clock when it answered.
    Pong {
        t_ms: i64,
        host_ms: i64,
    },
    /// `hop/jam/2` only, from the host: who may control the player.
    Control(Control),
    /// `hop/jam/2` only, from the host, after every change instead of `State`:
    /// it applied `cmd` from `by` at its time `at_ms`, and the state is now at
    /// `rev`. A member whose state is at `rev - 1` replays it
    /// ([`JamState::apply`]); any other member asks for [`Frame::Resync`].
    Applied {
        cmd: Command,
        by: [u8; 32],
        at_ms: i64,
        rev: u64,
    },
    /// `hop/jam/2` only, member → host: send me the whole state.
    Resync,
    /// `hop/jam/2` only, from the host: a whole state too long for a `State`.
    /// [`Frame::Tracks`] with the same `rev` follow, in order, until `total`
    /// tracks have come.
    Sync(SyncHead),
    /// `hop/jam/2` only, from the host: the next tracks of a [`Frame::Sync`].
    Tracks {
        rev: u64,
        tracks: Vec<Track>,
    },
}

fn members_ok(m: &[[u8; 32]]) -> bool {
    !m.is_empty()
        && m.len() <= MAX_MEMBERS
        && m.iter().enumerate().all(|(i, a)| !m[..i].contains(a))
}

fn chat_ok(c: &ChatLine) -> bool {
    text_ok(&c.text, MAX_CHAT_CHARS, false)
}

impl Frame {
    /// Limits and consistency of everything in the frame.
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        match self {
            Frame::Welcome(w) => {
                if !room_title_ok(&w.title)
                    || !members_ok(&w.members)
                    || w.members.first() != Some(&w.host)
                    || w.chat.len() > MAX_CHAT_HISTORY
                    || !w.chat.iter().all(chat_ok)
                {
                    return bad("bad welcome");
                }
                w.state.validate()?;
            }
            Frame::State(s) => s.validate()?,
            Frame::Command(c) => c.validate()?,
            Frame::Chat(c) => {
                if !chat_ok(c) {
                    return bad("bad chat line");
                }
            }
            Frame::Presence { members } if !members_ok(members) => {
                return bad("bad member list");
            }
            Frame::Control(c) => c.validate()?,
            Frame::Applied { cmd, .. } => cmd.validate()?,
            Frame::Sync(h) => {
                if h.total as usize > MAX_QUEUE_V2 || (h.playing && h.current.is_none()) {
                    return bad("bad sync");
                }
            }
            Frame::Tracks { tracks, .. } => {
                if tracks.is_empty() || tracks.len() > MAX_QUEUE {
                    return bad("bad tracks");
                }
                for t in tracks {
                    t.validate()?;
                }
            }
            _ => {}
        }
        Ok(())
    }

    /// `u32 BE length ‖ postcard(frame)`.
    pub fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        self.validate()?;
        let body = postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if body.len() > MAX_FRAME {
            return Err(ProtoError::TooLarge);
        }
        let mut out = (body.len() as u32).to_be_bytes().to_vec();
        out.extend(body);
        Ok(out)
    }

    /// Decodes a frame body (without the length prefix): canonical, within
    /// limits, no trailing bytes. Never panics.
    pub fn decode(body: &[u8]) -> Result<Frame, ProtoError> {
        if body.len() > MAX_FRAME {
            return Err(ProtoError::TooLarge);
        }
        let (f, rest): (Frame, &[u8]) =
            postcard::take_from_bytes(body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !rest.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes".into()));
        }
        f.validate()?;
        let again = postcard::to_allocvec(&f).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if again != body {
            return Err(ProtoError::Encoding("non-canonical frame".into()));
        }
        Ok(f)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    const A: [u8; 32] = [1; 32];
    const B: [u8; 32] = [2; 32];

    fn nt(v: &str) -> NewTrack {
        NewTrack {
            video: v.into(),
            title: format!("song {v}"),
            artist: "someone".into(),
            duration_ms: 200_000,
        }
    }

    fn ids(s: &JamState) -> Vec<u32> {
        s.queue.iter().map(|t| t.id).collect()
    }

    fn add(s: &mut JamState, vids: &[&str], now: i64) {
        let tracks = vids.iter().map(|v| nt(v)).collect();
        assert!(s.apply(
            &Command::Add {
                tracks,
                next: false
            },
            A,
            now
        ));
    }

    #[test]
    fn video_ids() {
        assert!(video_id_ok("dQw4w9WgXcQ"));
        assert!(video_id_ok("a-b_c123456"));
        assert!(!video_id_ok("dQw4w9WgXc"));
        assert!(!video_id_ok("dQw4w9WgXc!"));
        assert!(!video_id_ok("dQw4w9WgXcQQ"));
    }

    #[test]
    fn a_song_overruns_only_while_it_plays_past_its_end_and_the_grace() {
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa", "bbbbbbbbbbb"], 1000);
        // 200 s from 1000: past its end, but within the grace.
        assert_eq!(s.overrun(1000 + 200_000 + 5_000, 5_000), None);
        assert_eq!(s.overrun(1000 + 200_000 + 5_001, 5_000), Some(0));
        // Paused, or of unknown length: never.
        s.apply(&Command::Pause, A, 2000);
        assert_eq!(s.overrun(1_000_000, 5_000), None);
        s.apply(&Command::Play, A, 3000);
        s.queue[0].duration_ms = 0;
        assert_eq!(s.overrun(1_000_000, 5_000), None);
    }

    #[test]
    fn adding_to_an_idle_room_starts_playing() {
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa", "bbbbbbbbbbb"], 1000);
        assert_eq!(ids(&s), vec![0, 1]);
        assert_eq!(s.current, Some(0));
        assert!(s.playing);
        assert_eq!(s.rev, 1);
        assert_eq!(s.queue[0].added_by, A);
        // Later adds append and do not interrupt.
        add(&mut s, &["ccccccccccc"], 2000);
        assert_eq!(s.current, Some(0));
        assert_eq!(s.position_at(2000), 1000);
        // "Play next" goes right after the current track.
        s.apply(
            &Command::Add {
                tracks: vec![nt("ddddddddddd")],
                next: true,
            },
            B,
            3000,
        );
        assert_eq!(ids(&s), vec![0, 3, 1, 2]);
        assert_eq!(s.queue[1].added_by, B);
    }

    #[test]
    fn timeline_play_pause_seek() {
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa"], 0);
        assert_eq!(s.position_at(5000), 5000);
        assert!(s.apply(&Command::Pause, B, 5000));
        assert!(!s.playing);
        assert_eq!(s.position_at(60_000), 5000);
        assert!(
            !s.apply(&Command::Pause, B, 6000),
            "pausing twice changes nothing"
        );
        assert!(s.apply(&Command::Play, B, 10_000));
        assert_eq!(s.position_at(12_000), 7000);
        assert!(s.apply(
            &Command::Seek {
                position_ms: 90_000
            },
            B,
            12_000
        ));
        assert_eq!(s.position_at(13_000), 91_000);
        // Seeks past the end clamp to the duration, and so does the timeline.
        s.apply(
            &Command::Seek {
                position_ms: 999_999,
            },
            B,
            14_000,
        );
        assert_eq!(s.position_at(20_000), 200_000);
    }

    #[test]
    fn adding_to_an_idle_or_finished_queue_plays_it_for_whoever_controls() {
        let add_as = |s: &mut JamState, v: &str, next: bool, controls: bool, now: i64| {
            s.apply_as(
                &Command::Add {
                    tracks: vec![nt(v)],
                    next,
                },
                B,
                now,
                controls,
            )
        };
        // Empty: someone without control only queues; with control it plays.
        let mut s = JamState::default();
        assert!(add_as(&mut s, "aaaaaaaaaaa", false, false, 0));
        assert_eq!((s.current, s.playing), (None, false));
        assert!(add_as(&mut s, "bbbbbbbbbbb", false, true, 10));
        assert_eq!((s.current, s.playing), (Some(1), true));
        // Played to the end: the next addition (or Play next) starts right away.
        assert!(s.apply(&Command::Ended { item: 1 }, A, 200_010));
        assert!(s.finished());
        assert!(add_as(&mut s, "ccccccccccc", true, true, 300_000));
        assert_eq!((s.current, s.playing), (Some(2), true));
        assert_eq!(s.position_at(300_000), 0);
        // Paused part-way through, adding only queues.
        assert!(s.apply(&Command::Pause, A, 310_000));
        assert!(add_as(&mut s, "ddddddddddd", false, true, 320_000));
        assert_eq!((s.current, s.playing), (Some(2), false));
        // A finished queue without control: queued after the end, nothing plays.
        assert!(s.apply(&Command::Select { item: 3 }, A, 330_000));
        assert!(s.apply(&Command::Ended { item: 3 }, A, 600_000));
        assert!(add_as(&mut s, "eeeeeeeeeee", false, false, 610_000));
        assert_eq!((s.current, s.playing), (Some(3), false));
        // Play after the end plays the last track again.
        let mut f = JamState::default();
        add(&mut f, &["aaaaaaaaaaa"], 0);
        assert!(f.apply(&Command::Ended { item: 0 }, A, 200_000));
        assert!(f.apply(&Command::Play, A, 210_000));
        assert_eq!((f.current, f.playing), (Some(0), true));
        assert_eq!(f.position_at(210_000), 0);
    }

    #[test]
    fn next_prev_ended_and_select() {
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc"], 0);
        assert!(s.apply(&Command::Next, A, 10));
        assert_eq!(s.current, Some(1));
        // Ended for a track that is no longer current is ignored (several members report it).
        assert!(!s.apply(&Command::Ended { item: 0 }, B, 20));
        assert!(s.apply(&Command::Ended { item: 1 }, B, 30));
        assert_eq!(s.current, Some(2));
        assert!(!s.apply(&Command::Ended { item: 1 }, A, 31));
        // Prev near the start goes back; later it restarts.
        assert!(s.apply(&Command::Prev, A, 40));
        assert_eq!(s.current, Some(1));
        assert!(s.apply(&Command::Prev, A, 40 + 10_000));
        assert_eq!(s.current, Some(1));
        assert_eq!(s.position_at(40 + 10_000), 0);
        // The end of the last track stops at its end: the queue finished.
        s.apply(&Command::Select { item: 2 }, A, 50_000);
        assert!(!s.finished());
        assert!(s.apply(&Command::Ended { item: 2 }, A, 60_000));
        assert_eq!(s.current, Some(2));
        assert!(!s.playing);
        assert!(s.finished());
        assert_eq!(s.position_at(70_000), 200_000);
        // A player parked at the end reports it again: nothing changes.
        assert!(!s.apply(&Command::Ended { item: 2 }, B, 80_000));
        // A track of unknown length learns it from its end, and the queue is finished.
        let mut u = JamState::default();
        let mut t = nt("aaaaaaaaaaa");
        t.duration_ms = 0;
        u.apply(
            &Command::Add {
                tracks: vec![t],
                next: false,
            },
            A,
            1_000,
        );
        assert!(u.apply(&Command::Ended { item: 0 }, A, 181_000));
        assert_eq!(u.queue[0].duration_ms, 180_000);
        assert!(u.finished());
        assert!(!s.apply(&Command::Select { item: 99 }, A, 1));
    }

    #[test]
    fn remove_and_move() {
        let mut s = JamState::default();
        add(
            &mut s,
            &["aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd"],
            0,
        );
        assert!(s.apply(&Command::Move { item: 3, to: 0 }, A, 1));
        assert_eq!(ids(&s), vec![3, 0, 1, 2]);
        assert!(s.apply(&Command::Move { item: 3, to: 99 }, A, 2));
        assert_eq!(ids(&s), vec![0, 1, 2, 3]);
        assert!(!s.apply(&Command::Move { item: 3, to: 3 }, A, 3));
        // Removing the current track plays the next one.
        assert!(s.apply(&Command::Remove { item: 0 }, A, 4));
        assert_eq!(s.current, Some(1));
        assert!(s.playing);
        assert!(s.apply(&Command::Remove { item: 2 }, A, 5));
        assert_eq!(ids(&s), vec![1, 3]);
        assert_eq!(s.current, Some(1));
        // Removing the last current track leaves nothing playing.
        s.apply(&Command::Select { item: 3 }, A, 6);
        assert!(s.apply(&Command::Remove { item: 3 }, A, 7));
        assert_eq!(s.current, None);
        assert!(!s.playing);
        s.validate().unwrap();
        // Ids are never reused.
        add(&mut s, &["eeeeeeeeeee"], 8);
        assert_eq!(ids(&s), vec![1, 4]);
        assert_eq!(s.current, Some(4), "adding to a stopped room starts it");
    }

    /// A queue of `n` tracks, the `cur`-th playing.
    fn long(n: usize, cur: usize) -> JamState {
        let mut s = JamState::default();
        let mut left = n;
        while left > 0 {
            let k = left.min(MAX_QUEUE);
            add(&mut s, &vec!["aaaaaaaaaaa"; k], 0);
            left -= k;
        }
        s.apply(&Command::Select { item: cur as u32 }, A, 1);
        s
    }

    #[test]
    fn queue_is_capped() {
        let mut s = long(MAX_QUEUE_V2 - 3, 0);
        assert_eq!(s.queue.len(), MAX_QUEUE_V2 - 3);
        add(&mut s, &["bbbbbbbbbbb"; 5], 2);
        assert_eq!(s.queue.len(), MAX_QUEUE_V2);
        assert!(!s.apply(
            &Command::Add {
                tracks: vec![nt("bbbbbbbbbbb")],
                next: false
            },
            A,
            3
        ));
        s.validate_up_to(MAX_QUEUE_V2).unwrap();
        assert!(s.validate().is_err(), "too long for one State");
        // One Add carries at most MAX_QUEUE tracks.
        let big = Command::Add {
            tracks: vec![nt("aaaaaaaaaaa"); MAX_QUEUE + 1],
            next: false,
        };
        assert!(big.validate().is_err());
    }

    #[test]
    fn shuffle_reorders_what_comes_after_the_current_track() {
        let mut s = JamState::default();
        s.apply(
            &Command::Add {
                tracks: vec![nt("aaaaaaaaaaa"); 5],
                next: false,
            },
            A,
            1,
        );
        s.apply(&Command::Select { item: 1 }, A, 2);
        let ids = |s: &JamState| s.queue.iter().map(|t| t.id).collect::<Vec<_>>();
        assert_eq!(ids(&s), [0, 1, 2, 3, 4]);
        // Unknown and already-played ids are skipped; tracks not named keep their place after.
        assert!(s.apply(
            &Command::Shuffle {
                order: vec![4, 99, 0, 2]
            },
            A,
            3
        ));
        assert_eq!(ids(&s), [0, 1, 4, 2, 3]);
        assert_eq!(s.current, Some(1));
        assert!(s.playing, "the song plays on");
        assert!(
            !s.apply(
                &Command::Shuffle {
                    order: vec![4, 2, 3]
                },
                A,
                4
            ),
            "same order: no change"
        );
        assert!(Command::Shuffle { order: vec![1, 1] }.validate().is_err());
        let c = Control {
            mode: ControlMode::HostOnly,
            allowed: vec![],
        };
        assert!(!c.permits(&Command::Shuffle { order: vec![] }, &s, &B, &H));
    }

    #[test]
    fn clear_keeps_only_the_current_track() {
        let mut s = long(5, 2);
        assert!(s.apply(&Command::Clear, A, 10));
        assert_eq!(ids(&s), vec![2]);
        assert_eq!(s.current, Some(2));
        assert!(s.playing, "the current track keeps playing");
        assert!(!s.apply(&Command::Clear, A, 11), "nothing left to clear");
        // With nothing playing it empties the queue.
        let mut idle = long(3, 0);
        idle.current = None;
        idle.playing = false;
        assert!(idle.apply(&Command::Clear, A, 9));
        assert!(idle.queue.is_empty());
        idle.validate().unwrap();
        // Only people with control may clear.
        let c = Control {
            mode: ControlMode::HostOnly,
            allowed: vec![],
        };
        assert!(!c.permits(&Command::Clear, &s, &B, &H));
        assert!(c.permits(&Command::Clear, &s, &H, &H));
    }

    #[test]
    fn a_window_is_what_a_0_6_phone_accepts() {
        // Short queues travel whole.
        let s = long(MAX_QUEUE, 150);
        assert_eq!(s.window(), s);
        assert_eq!(s.window_start(), 0);
        // Long ones: a few played tracks, the current one, and what comes next.
        let s = long(3000, 1000);
        let w = s.window();
        assert_eq!(w.queue.len(), MAX_QUEUE);
        assert_eq!(s.window_start(), 1000 - WINDOW_BEHIND);
        assert_eq!(w.queue[WINDOW_BEHIND].id, 1000);
        assert_eq!(w.current_index(), Some(WINDOW_BEHIND));
        assert_eq!((w.rev, w.next_id, w.playing), (s.rev, s.next_id, s.playing));
        Frame::State(w).encode().expect("a 0.6 phone takes it");
        // Near either end the window stays full.
        assert_eq!(long(3000, 3).window_start(), 0);
        assert_eq!(long(3000, 2995).window_start(), 3000 - MAX_QUEUE);
        let mut none = long(3000, 0);
        none.current = None;
        none.playing = false;
        assert_eq!(none.window_start(), 0);
        none.window().validate().unwrap();
    }

    #[test]
    fn a_whole_long_queue_syncs_in_parts() {
        let s = long(MAX_QUEUE_V2, 4321);
        let frames = s.sync_frames();
        assert_eq!(frames.len(), 1 + MAX_QUEUE_V2 / MAX_QUEUE);
        let mut asm = SyncAssembler::default();
        let mut out = None;
        for f in frames {
            let wire = f.encode().unwrap();
            match Frame::decode(&wire[4..]).unwrap() {
                Frame::Sync(h) => asm.head(h),
                Frame::Tracks { rev, tracks } => {
                    assert!(out.is_none());
                    out = asm.tracks(rev, tracks);
                }
                other => panic!("{other:?}"),
            }
        }
        assert_eq!(out.unwrap().unwrap(), s);
        assert!(!asm.busy());
        // A short queue is one State.
        let short = long(3, 1);
        assert_eq!(short.sync_frames(), vec![Frame::State(short.clone())]);
        // Parts of another sync, or too many, are refused; stray parts dropped.
        let parts = long(450, 0).sync_frames();
        let (Frame::Sync(h), Frame::Tracks { rev, tracks }) = (&parts[0], &parts[1]) else {
            panic!()
        };
        let mut asm = SyncAssembler::default();
        assert!(asm.tracks(*rev, tracks.clone()).is_none(), "no sync going");
        asm.head(h.clone());
        assert!(asm.tracks(rev + 1, tracks.clone()).unwrap().is_err());
        asm.head(h.clone());
        assert!(asm.tracks(*rev, tracks.clone()).is_none());
        assert!(asm.tracks(*rev, tracks.clone()).is_none());
        assert!(
            asm.tracks(*rev, tracks.clone()).unwrap().is_err(),
            "450 + 150 too many"
        );
    }

    #[test]
    fn members_replaying_applied_commands_stay_in_step() {
        let mut host = long(600, 10);
        let mut member = host.clone();
        let cmds = [
            Command::Add {
                tracks: vec![nt("bbbbbbbbbbb"); 50],
                next: true,
            },
            Command::Move { item: 3, to: 590 },
            Command::Remove { item: 11 },
            Command::Seek { position_ms: 9000 },
            Command::Clear,
        ];
        for (i, cmd) in cmds.iter().enumerate() {
            let at = 100 + i as i64;
            assert!(host.apply(cmd, B, at));
            let f = Frame::Applied {
                cmd: cmd.clone(),
                by: B,
                at_ms: at,
                rev: host.rev,
            };
            let wire = f.encode().unwrap();
            let Frame::Applied {
                cmd,
                by,
                at_ms,
                rev,
            } = Frame::decode(&wire[4..]).unwrap()
            else {
                panic!()
            };
            assert_eq!(member.rev + 1, rev);
            member.apply(&cmd, by, at_ms);
            assert_eq!(member, host);
        }
    }

    fn sample_frames() -> Vec<Frame> {
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa", "bbbbbbbbbbb"], 1);
        let s2 = s.clone();
        let line = ChatLine {
            id: 7,
            from: B,
            text: "this one 🔥".into(),
            ts: 123,
        };
        vec![
            Frame::Join {
                room: [3; 16],
                token: [4; 16],
            },
            Frame::Welcome(Welcome {
                room: [3; 16],
                title: "Friday".into(),
                host: A,
                members: vec![A, B],
                state: s.clone(),
                chat: vec![line.clone()],
            }),
            Frame::Redirect { host: B },
            Frame::Refused {
                reason: Refusal::BadToken,
            },
            Frame::State(s),
            Frame::Command(Command::Add {
                tracks: vec![nt("ccccccccccc")],
                next: true,
            }),
            Frame::Command(Command::Move { item: 1, to: 0 }),
            Frame::Command(Command::Seek { position_ms: 5000 }),
            Frame::Command(Command::Ended { item: 1 }),
            Frame::Chat(line),
            Frame::Presence {
                members: vec![A, B],
            },
            Frame::Leave,
            Frame::End,
            Frame::Ping { t_ms: -5 },
            Frame::Pong {
                t_ms: 5,
                host_ms: 1_700_000_000_000,
            },
            Frame::Control(Control {
                mode: ControlMode::Chosen,
                allowed: vec![B],
            }),
            Frame::Applied {
                cmd: Command::Clear,
                by: B,
                at_ms: 9,
                rev: 4,
            },
            Frame::Resync,
            Frame::Sync(SyncHead {
                current: Some(1),
                playing: true,
                position_ms: 5,
                at_ms: 6,
                rev: 7,
                next_id: 2,
                total: 2,
            }),
            Frame::Tracks {
                rev: 7,
                tracks: s2.queue.clone(),
            },
        ]
    }

    #[test]
    fn frames_roundtrip() {
        for f in sample_frames() {
            let wire = f.encode().unwrap();
            let len = u32::from_be_bytes(wire[..4].try_into().unwrap()) as usize;
            assert_eq!(len, wire.len() - 4);
            assert_eq!(Frame::decode(&wire[4..]).unwrap(), f);
        }
    }

    #[test]
    fn invalid_frames_are_refused() {
        let bad_track = Frame::Command(Command::Add {
            tracks: vec![nt("short")],
            next: false,
        });
        assert!(bad_track.encode().is_err());
        let empty_add = Frame::Command(Command::Add {
            tracks: vec![],
            next: false,
        });
        assert!(empty_add.encode().is_err());
        let blank = Frame::Chat(ChatLine {
            id: 0,
            from: A,
            text: "  ".into(),
            ts: 0,
        });
        assert!(blank.encode().is_err());
        let long = Frame::Chat(ChatLine {
            id: 0,
            from: A,
            text: "x".repeat(MAX_CHAT_CHARS + 1),
            ts: 0,
        });
        assert!(long.encode().is_err());
        let dup = Frame::Presence {
            members: vec![A, A],
        };
        assert!(dup.encode().is_err());
        let too_many = Frame::Presence {
            members: (0..=MAX_MEMBERS as u8).map(|i| [i; 32]).collect(),
        };
        assert!(too_many.encode().is_err());
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa"], 0);
        let mut ghost = s.clone();
        ghost.current = Some(42);
        assert!(Frame::State(ghost).encode().is_err());
        let mut reused = s.clone();
        reused.next_id = 0;
        assert!(Frame::State(reused).encode().is_err());
        // A welcome must name the host first.
        let w = Frame::Welcome(Welcome {
            room: [0; 16],
            title: "x".into(),
            host: B,
            members: vec![A, B],
            state: s,
            chat: vec![],
        });
        assert!(w.encode().is_err());
        // Trailing bytes and oversize bodies.
        let mut wire = Frame::Leave.encode().unwrap();
        wire.push(0);
        assert!(Frame::decode(&wire[4..]).is_err());
        assert!(Frame::decode(&vec![0u8; MAX_FRAME + 1]).is_err());
    }

    #[test]
    fn a_full_welcome_fits() {
        let mut s = JamState::default();
        let tracks: Vec<NewTrack> = (0..MAX_QUEUE)
            .map(|_| NewTrack {
                video: "aaaaaaaaaaa".into(),
                title: "\u{1F3B6}".repeat(MAX_TRACK_TITLE_CHARS),
                artist: "\u{1F3B6}".repeat(MAX_ARTIST_CHARS),
                duration_ms: u32::MAX,
            })
            .collect();
        s.apply(
            &Command::Add {
                tracks,
                next: false,
            },
            A,
            0,
        );
        let chat = (0..MAX_CHAT_HISTORY as u64)
            .map(|i| ChatLine {
                id: i,
                from: B,
                text: "\u{1F3B6}".repeat(MAX_CHAT_CHARS),
                ts: i as i64,
            })
            .collect();
        let members: Vec<[u8; 32]> = (0..MAX_MEMBERS as u8).map(|i| [i; 32]).collect();
        let w = Frame::Welcome(Welcome {
            room: [0; 16],
            title: "\u{1F3B6}".repeat(MAX_ROOM_TITLE_CHARS),
            host: members[0],
            members,
            state: s,
            chat,
        });
        assert!(w.encode().unwrap().len() <= MAX_FRAME + 4);
    }

    #[test]
    fn full_parts_and_adds_fit() {
        let big = NewTrack {
            video: "aaaaaaaaaaa".into(),
            title: "\u{1F3B6}".repeat(MAX_TRACK_TITLE_CHARS),
            artist: "\u{1F3B6}".repeat(MAX_ARTIST_CHARS),
            duration_ms: u32::MAX,
        };
        let add = Command::Add {
            tracks: vec![big.clone(); MAX_QUEUE],
            next: true,
        };
        let applied = Frame::Applied {
            cmd: add.clone(),
            by: A,
            at_ms: i64::MAX,
            rev: u64::MAX,
        };
        assert!(applied.encode().unwrap().len() <= MAX_FRAME + 4);
        let mut s = JamState {
            next_id: u32::MAX - 1,
            ..Default::default()
        };
        s.apply(&add, A, 0);
        s.apply(&add, A, 0);
        let tracks = Frame::Tracks {
            rev: u64::MAX,
            tracks: s.queue[..MAX_QUEUE].to_vec(),
        };
        assert!(tracks.encode().unwrap().len() <= MAX_FRAME + 4);
        assert!(
            Frame::Tracks {
                rev: 1,
                tracks: vec![]
            }
            .encode()
            .is_err()
        );
        assert!(
            Frame::Sync(SyncHead {
                current: None,
                playing: true,
                position_ms: 0,
                at_ms: 0,
                rev: 0,
                next_id: 0,
                total: 1,
            })
            .encode()
            .is_err()
        );
    }

    const H: [u8; 32] = [9; 32];

    fn control_cmds() -> Vec<Command> {
        vec![
            Command::Play,
            Command::Pause,
            Command::Seek { position_ms: 1 },
            Command::Next,
            Command::Prev,
            Command::Select { item: 1 },
            Command::Move { item: 1, to: 0 },
            Command::Add {
                tracks: vec![nt("ccccccccccc")],
                next: true,
            },
        ]
    }

    #[test]
    fn control_everyone_is_the_default_and_lets_anyone_do_anything() {
        let c = Control::default();
        assert_eq!(c.mode, ControlMode::Everyone);
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa", "bbbbbbbbbbb"], 0);
        for cmd in control_cmds() {
            assert!(c.permits(&cmd, &s, &B, &H), "{cmd:?}");
        }
        assert!(c.permits(&Command::Remove { item: 0 }, &s, &B, &H));
    }

    #[test]
    fn control_host_only() {
        let c = Control {
            mode: ControlMode::HostOnly,
            allowed: vec![B],
        };
        let mut s = JamState::default();
        // A added both tracks; 0 is playing.
        add(&mut s, &["aaaaaaaaaaa", "bbbbbbbbbbb"], 0);
        assert!(c.can_control(&H, &H));
        assert!(!c.can_control(&B, &H), "the list only counts in Chosen");
        for cmd in control_cmds() {
            assert!(c.permits(&cmd, &s, &H, &H), "the host always may: {cmd:?}");
            assert!(!c.permits(&cmd, &s, &B, &H), "{cmd:?}");
        }
        // Without control: append, report an end, remove my own track unless it plays.
        let append = Command::Add {
            tracks: vec![nt("ccccccccccc")],
            next: false,
        };
        assert!(c.permits(&append, &s, &B, &H));
        assert!(c.permits(&Command::Ended { item: 0 }, &s, &B, &H));
        assert!(
            !c.permits(&Command::Remove { item: 1 }, &s, &B, &H),
            "A's track"
        );
        assert!(
            c.permits(&Command::Remove { item: 1 }, &s, &A, &H),
            "my own, not playing"
        );
        assert!(
            !c.permits(&Command::Remove { item: 0 }, &s, &A, &H),
            "my own, but playing"
        );
        assert!(!c.permits(&Command::Remove { item: 99 }, &s, &A, &H));
    }

    #[test]
    fn control_chosen_people() {
        let members = [H, A, B];
        let mut c = Control {
            mode: ControlMode::Chosen,
            allowed: vec![],
        };
        c.grant(A, true, &members);
        c.grant(A, true, &members);
        assert_eq!(c.allowed, vec![A], "granting twice adds once");
        assert!(c.can_control(&A, &H));
        assert!(!c.can_control(&B, &H));
        assert!(c.can_control(&H, &H));
        c.grant([7; 32], true, &members);
        assert_eq!(c.allowed, vec![A], "only people in the room");
        c.grant(B, true, &members);
        c.grant(A, false, &members);
        assert_eq!(c.allowed, vec![B]);
        // People who left are dropped from the list on the next change.
        c.grant(H, false, &[H, A]);
        assert!(c.allowed.is_empty());
        // Switching modes keeps the picks for later.
        c.grant(A, true, &members);
        c.mode = ControlMode::Everyone;
        assert!(c.can_control(&B, &H));
        c.mode = ControlMode::Chosen;
        assert!(c.can_control(&A, &H) && !c.can_control(&B, &H));
        c.validate().unwrap();
    }

    #[test]
    fn control_lists_are_bounded() {
        let dup = Control {
            mode: ControlMode::Chosen,
            allowed: vec![A, A],
        };
        assert!(Frame::Control(dup).encode().is_err());
        let many = Control {
            mode: ControlMode::Chosen,
            allowed: (0..=MAX_MEMBERS as u8).map(|i| [i; 32]).collect(),
        };
        assert!(Frame::Control(many).encode().is_err());
    }

    /// Whatever a member without control sends, the host's state stays as the
    /// host left it, apart from appends, own removals and ends.
    #[test]
    fn a_member_without_control_cannot_move_the_player() {
        let c = Control {
            mode: ControlMode::HostOnly,
            allowed: vec![],
        };
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa", "bbbbbbbbbbb"], 0);
        let before = s.clone();
        for cmd in control_cmds() {
            if c.permits(&cmd, &s, &B, &H) {
                s.apply(&cmd, B, 10);
            }
        }
        assert_eq!(s, before);
    }

    proptest! {
        #[test]
        fn decode_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..800)) {
            if let Ok(f) = Frame::decode(&bytes) {
                prop_assert_eq!(f.encode().unwrap()[4..].to_vec(), bytes);
            }
        }

        #[test]
        fn mutated_frames_never_panic(pick in 0usize..20, flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..6)) {
            let frames = sample_frames();
            let mut body = frames[pick % frames.len()].encode().unwrap()[4..].to_vec();
            for (p, v) in flips {
                let i = p % body.len();
                body[i] = v;
            }
            if let Ok(f) = Frame::decode(&body) {
                prop_assert_eq!(f.encode().unwrap()[4..].to_vec(), body);
            }
        }

        /// Whatever members send, the host's state stays valid.
        #[test]
        fn any_command_sequence_keeps_the_state_valid(cmds in proptest::collection::vec((0u8..10, 0u32..8, 0u64..400_000, any::<bool>()), 0..60)) {
            let mut s = JamState::default();
            let mut now = 0i64;
            for (k, item, ms, flag) in cmds {
                now += 700;
                let c = match k {
                    0 => Command::Add { tracks: vec![nt("aaaaaaaaaaa"); (item % 3 + 1) as usize], next: flag },
                    1 => Command::Remove { item },
                    2 => Command::Move { item, to: (ms % 9) as u32 },
                    3 => Command::Select { item },
                    4 => Command::Play,
                    5 => Command::Pause,
                    6 => Command::Seek { position_ms: ms },
                    7 => Command::Next,
                    8 => Command::Prev,
                    9 if flag && item == 0 => Command::Clear,
                    9 if flag && item == 1 => Command::Shuffle { order: (0..(ms % 9) as u32).rev().collect() },
                    _ => Command::Ended { item },
                };
                let rev = s.rev;
                let changed = s.apply(&c, A, now);
                prop_assert_eq!(s.rev, if changed { rev + 1 } else { rev });
                prop_assert!(s.validate_up_to(MAX_QUEUE_V2).is_ok());
                prop_assert!(Frame::State(s.window()).encode().is_ok());
            }
        }
    }
}
