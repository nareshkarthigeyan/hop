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

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::message::bad_chars;

pub const ALPN: &[u8] = b"hop/jam/1";
/// `hop/jam/1` plus [`Frame::Control`] (0.7). Offered first; 0.6 phones only speak [`ALPN`].
pub const ALPN_V2: &[u8] = b"hop/jam/2";
/// Largest frame body (a Welcome with a full queue and recent chat fits).
pub const MAX_FRAME: usize = 256 * 1024;
/// People in one room, the host included.
pub const MAX_MEMBERS: usize = 16;
/// Tracks in the queue.
pub const MAX_QUEUE: usize = 200;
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

    pub fn index_of(&self, item: u32) -> Option<usize> {
        self.queue.iter().position(|t| t.id == item)
    }

    pub fn current_index(&self) -> Option<usize> {
        self.current.and_then(|c| self.index_of(c))
    }

    pub fn current_track(&self) -> Option<&Track> {
        self.current_index().and_then(|i| self.queue.get(i))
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
                let cur = self.current;
                self.start(cur, false, now_ms);
            }
        }
    }

    /// Applies `cmd` from `by` at host time `now_ms`. Returns true (and bumps
    /// `rev`) if anything changed. Commands about unknown tracks change nothing.
    pub fn apply(&mut self, cmd: &Command, by: [u8; 32], now_ms: i64) -> bool {
        let before = self.clone();
        let pos = self.position_at(now_ms);
        match cmd {
            Command::Add { tracks, next } => {
                let room = MAX_QUEUE.saturating_sub(self.queue.len());
                let start_at = match (next, self.current_index()) {
                    (true, Some(i)) => i + 1,
                    _ => self.queue.len(),
                };
                let idle = self.current_index().is_none();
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
                if self.current_index().is_none() {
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
                if self.current == Some(*item) {
                    self.advance(now_ms);
                }
            }
        }
        let changed = *self != before;
        if changed {
            self.rev = before.rev + 1;
        }
        changed
    }

    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        if self.queue.len() > MAX_QUEUE {
            return bad("queue too long");
        }
        let mut ids = std::collections::HashSet::new();
        for t in &self.queue {
            if !ids.insert(t.id) || t.id >= self.next_id {
                return bad("bad track id");
            }
            NewTrack {
                video: t.video.clone(),
                title: t.title.clone(),
                artist: t.artist.clone(),
                duration_ms: t.duration_ms,
            }
            .validate()?;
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

impl Command {
    pub fn validate(&self) -> Result<(), ProtoError> {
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
        // The end of the last track stops at its start.
        s.apply(&Command::Select { item: 2 }, A, 50_000);
        assert!(s.apply(&Command::Ended { item: 2 }, A, 60_000));
        assert_eq!(s.current, Some(2));
        assert!(!s.playing);
        assert_eq!(s.position_at(70_000), 0);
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

    #[test]
    fn queue_is_capped() {
        let mut s = JamState::default();
        let many: Vec<NewTrack> = (0..MAX_QUEUE + 5).map(|_| nt("aaaaaaaaaaa")).collect();
        s.apply(
            &Command::Add {
                tracks: many,
                next: false,
            },
            A,
            0,
        );
        assert_eq!(s.queue.len(), MAX_QUEUE);
        assert!(!s.apply(
            &Command::Add {
                tracks: vec![nt("bbbbbbbbbbb")],
                next: false
            },
            A,
            1
        ));
        s.validate().unwrap();
    }

    fn sample_frames() -> Vec<Frame> {
        let mut s = JamState::default();
        add(&mut s, &["aaaaaaaaaaa", "bbbbbbbbbbb"], 1);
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
        fn mutated_frames_never_panic(pick in 0usize..16, flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..6)) {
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
                    _ => Command::Ended { item },
                };
                let rev = s.rev;
                let changed = s.apply(&c, A, now);
                prop_assert_eq!(s.rev, if changed { rev + 1 } else { rev });
                prop_assert!(s.validate().is_ok());
                prop_assert!(Frame::State(s.clone()).encode().is_ok());
            }
        }
    }
}
