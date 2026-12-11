//! Jam rooms over `hop/jam/1`: one host, everyone else connected to it (see
//! `hop_proto::jam` for the frames and the shared state).
//!
//! ```text
//!            ┌──────── host (authoritative JamState, chat history) ────────┐
//!   member ──┘ Join → Welcome · Command → State to all · Chat → Chat to all └── member
//! ```
//!
//! Nothing is stored: the room lives in [`Jams`] in memory. A phone is in at
//! most one room. When the host leaves (a `Leave` frame) or can't be reached,
//! the first remaining member in join order takes over with the state everyone
//! already holds, and the others reconnect to it. A host that leaves with
//! nobody else in the room ends it.
//!
//! Joining tries the invite's host first, then (concurrently) every other
//! candidate the caller knows, such as the chat's members: a member who is in
//! the room but not hosting answers `Redirect { host }`.
//!
//! Links negotiate `hop/jam/2` when both phones speak it (0.7), else
//! `hop/jam/1`; only `hop/jam/2` links carry [`Frame::Control`]. The host keeps
//! the room's [`Control`] and ignores commands from members without control.
//! "Make host" ([`Shared::jam_make_host`]) is a hand-over to a chosen member:
//! it uses only 0.6 frames, so it works with 0.6 phones too.
//!
//! Long queues (0.7, up to [`MAX_QUEUE_V2`] tracks): `hop/jam/1` links get a
//! window of [`MAX_QUEUE`] tracks around the current one, `hop/jam/2` links get
//! [`Frame::Applied`] after each change and the whole state, in parts when
//! long, on joining or asking ([`Frame::Resync`]).

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::Arc;
use std::time::Duration;

use bytes::Bytes;
use hop_proto::jam::{
    ALPN, ALPN_V2, ChatLine, Command, Control, ControlMode, Frame, JamState, MAX_CHAT_CHARS,
    MAX_CHAT_HISTORY, MAX_FRAME, MAX_MEMBERS, MAX_QUEUE, MAX_QUEUE_V2, Modes, Refusal, RoomId,
    SyncAssembler, Token, Welcome, room_title_ok,
};
use hop_proto::{PublicKey, now_ms};
use iroh::EndpointAddr;
use iroh::endpoint::{ConnectOptions, Connection, RecvStream, SendStream};
use tokio::sync::mpsc;
use tokio_util::sync::CancellationToken;

use crate::NetEvent;
use crate::shared::{Shared, lock};

/// A join that nobody answered (as opposed to one refused because the room ended).
pub(crate) const JAM_UNREACHABLE: &str = "couldn't reach this Jam. Try again in a moment";
/// #130: what a join refused by a private room says.
pub const JAM_PRIVATE: &str = "this Jam is private now";
/// The join handshake (stream, Join, first answer) is given this long.
pub(crate) const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
/// Members ping the host this often (clock offset and liveness).
const PING_EVERY: Duration = Duration::from_secs(2);
/// No frame from the host for this long: the host is gone.
const HOST_SILENCE: Duration = Duration::from_secs(10);
/// No frame from a member for this long: the member is gone.
pub(crate) const MEMBER_SILENCE: Duration = Duration::from_secs(15);
/// A frame write that takes longer than this drops the link.
pub(crate) const WRITE_TIMEOUT: Duration = Duration::from_secs(10);
/// Frames waiting to be written on one link; a link that falls this far behind is dropped.
/// (A whole 5,000-track state is 26 frames.)
const LINK_QUEUE: usize = 128;
/// After losing the host without a `Leave`, try it again this many times before taking over.
const HOST_RETRIES: u32 = 3;
const RETRY_GAP: Duration = Duration::from_millis(1500);
/// How long to keep trying a successor before skipping it.
const SUCCESSOR_PATIENCE: Duration = Duration::from_secs(15);
/// Redirects followed per join attempt.
pub(crate) const MAX_REDIRECTS: usize = 2;
/// Clock samples kept; the one with the shortest round trip wins.
pub(crate) const CLOCK_SAMPLES: usize = 8;
/// Candidates dialled at once when the invite's host does not answer.
pub(crate) const MAX_PARALLEL_DIALS: usize = 12;

/// A room as the app sees it. `state.at_ms` is on this phone's clock.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct JamSnapshot {
    pub room: RoomId,
    pub title: String,
    pub host: PublicKey,
    pub am_host: bool,
    /// In join order, the host first.
    pub members: Vec<PublicKey>,
    pub state: JamState,
    /// False while reconnecting to a new host.
    pub connected: bool,
    /// Who may control the player (what a 0.6 host does: everyone).
    pub control: Control,
    /// A chat's Jam or a personal one (0.8 rooms are always a chat's).
    pub kind: hop_proto::jam_room::RoomKind,
    /// Shuffle and Keep it going (a 0.8 room has none).
    pub modes: Modes,
}

/// Why I am no longer in a room.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum JamEndReason {
    /// I left.
    Left,
    /// The host ended it for everyone (or I did, as host).
    Ended,
    /// Nobody in the room could be reached any more.
    Lost,
}

/// Jam events for the app layer (as `NetEvent::Jam`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum JamEvent {
    /// State, members or host changed.
    Changed(JamSnapshot),
    Chat(ChatLine),
    /// The room is over for me. `was_host`: I hosted it at the end, so it is
    /// over for everyone (the app may tell the chat).
    Ended {
        room: RoomId,
        reason: JamEndReason,
        was_host: bool,
    },
    /// `by` changed the room with `cmd` (for "who did what"). `title` names the
    /// track it was about: the one added (first of them), removed, moved or
    /// picked, or the one now playing after Next / Prev. Not sent for `Ended`
    /// (nobody did that) nor where the host doesn't say who (a 0.6 host).
    Did {
        by: PublicKey,
        cmd: Command,
        title: Option<String>,
    },
    /// My new events in the room, to post to my feed (sealed with the room
    /// key) so pubs carry them like group messages.
    Relay {
        room: RoomId,
        events: Vec<hop_proto::jam_room::Event>,
    },
}

/// The track a command is about, before it is applied (it may be gone after).
pub(crate) fn title_before(cmd: &Command, s: &JamState) -> Option<String> {
    match cmd {
        Command::Remove { item } | Command::Move { item, .. } | Command::Select { item } => s
            .queue
            .iter()
            .find(|t| t.id == *item)
            .map(|t| t.title.clone()),
        Command::Add { tracks, .. } => tracks.first().map(|t| t.title.clone()),
        _ => None,
    }
}

/// What playing after Next / Prev.
pub(crate) fn title_after(cmd: &Command, s: &JamState) -> Option<String> {
    match cmd {
        Command::Next | Command::Prev => s.current_index().map(|i| s.queue[i].title.clone()),
        _ => None,
    }
}

/// One live link to a peer: frames for it go through `tx`; cancelling `cancel` drops it.
struct Link {
    tx: mpsc::Sender<Bytes>,
    cancel: CancellationToken,
    id: u64,
    /// Negotiated `hop/jam/2`: the peer understands [`Frame::Control`],
    /// [`Frame::Applied`] and the long-queue frames.
    v2: bool,
}

enum Role {
    Host {
        links: HashMap<PublicKey, Link>,
    },
    Member {
        link: Link,
    },
    /// Looking for the new host.
    Reconnecting,
}

pub(crate) struct Room {
    room: RoomId,
    token: Token,
    /// Who opened it (the invite's host): a 0.9 room made from it keeps it as founder.
    founder: PublicKey,
    title: String,
    host: PublicKey,
    members: Vec<PublicKey>,
    /// Host clock: `at_ms` as the host wrote it. Member of a 0.7 host over
    /// `hop/jam/1`: only a window of the queue.
    state: JamState,
    /// Member over `hop/jam/2`: a whole state arriving in parts.
    sync: SyncAssembler,
    /// Member over `hop/jam/2`: asked the host for the whole state, not here yet.
    resyncing: bool,
    chat: VecDeque<ChatLine>,
    next_chat_id: u64,
    role: Role,
    /// Who may control the player. Hosting: what I enforce. Member: what the host said.
    control: Control,
    /// Host clock minus mine (0 while hosting).
    offset_ms: i64,
    samples: VecDeque<(i64, i64)>,
    /// Cancels every task of this room.
    cancel: CancellationToken,
    /// Hosting only because the host stopped answering and nobody else was found, with
    /// nobody joined since. The room may well go on at the old host (it was only
    /// unreachable from here), so leaving does not end it for everyone.
    took_over: bool,
}

#[derive(Default)]
pub(crate) struct Jams {
    /// A room run the 0.8 way: hosted here (0.8 emulation in tests) or followed
    /// (a 0.8 phone hosts it).
    pub(crate) room: std::sync::Mutex<Option<Room>>,
    pub(crate) joining: std::sync::atomic::AtomicBool,
    /// A 0.9 room (`crate::jam_mesh`).
    pub(crate) mesh: std::sync::Mutex<Option<crate::jam_mesh::Mesh>>,
    /// Signs my events.
    pub(crate) identity: std::sync::Mutex<Option<hop_proto::Identity>>,
    /// The last 0.9 room that closed here.
    pub(crate) last_ended: std::sync::Mutex<RoomId>,
    /// Tests: the 0.9 room is frozen (see [`crate::Net::jam_freeze`]).
    pub(crate) frozen: std::sync::atomic::AtomicBool,
}

impl Room {
    fn snapshot(&self, me: PublicKey) -> JamSnapshot {
        let mut state = self.state.clone();
        state.at_ms = state.at_ms.saturating_sub(self.offset_ms);
        JamSnapshot {
            room: self.room,
            title: self.title.clone(),
            host: self.host,
            am_host: self.host == me && matches!(self.role, Role::Host { .. }),
            members: self.members.clone(),
            state,
            connected: !matches!(self.role, Role::Reconnecting),
            control: self.control.clone(),
            kind: hop_proto::jam_room::RoomKind::Chat,
            modes: Modes::default(),
        }
    }

    fn push_chat(&mut self, line: ChatLine) {
        self.next_chat_id = self.next_chat_id.max(line.id.saturating_add(1));
        self.chat.push_back(line);
        // A little more than a Welcome carries, for the app's log after a reconnect.
        while self.chat.len() > MAX_CHAT_HISTORY * 4 {
            self.chat.pop_front();
        }
    }

    fn welcome(&self) -> Welcome {
        let skip = self.chat.len().saturating_sub(MAX_CHAT_HISTORY);
        Welcome {
            room: self.room,
            title: self.title.clone(),
            host: self.host.0,
            members: self.members.iter().map(|m| m.0).collect(),
            // The whole queue when it fits; a hop/jam/2 joiner gets the rest next.
            state: self.state.window(),
            chat: self.chat.iter().skip(skip).cloned().collect(),
        }
    }

    /// Sends `frame` to every member link (hosting only). Links that can't keep up are dropped.
    fn broadcast(&self, frame: &Frame) {
        let Role::Host { links } = &self.role else {
            return;
        };
        let Ok(wire) = frame.encode() else {
            tracing::warn!("jam: frame too large to broadcast");
            return;
        };
        let wire = Bytes::from(wire);
        for (peer, link) in links {
            if link.tx.try_send(wire.clone()).is_err() {
                tracing::debug!(?peer, "jam: member link backed up; dropping it");
                link.cancel.cancel();
            }
        }
    }

    /// Sends `frame` to the members whose link speaks `hop/jam/2` (hosting only).
    fn broadcast_v2(&self, frame: &Frame) {
        let Role::Host { links } = &self.role else {
            return;
        };
        let Ok(wire) = frame.encode() else {
            return;
        };
        let wire = Bytes::from(wire);
        for link in links.values().filter(|l| l.v2) {
            if link.tx.try_send(wire.clone()).is_err() {
                link.cancel.cancel();
            }
        }
    }

    /// Hosting: tells everyone that `cmd` from `by` changed the state at `at_ms`:
    /// `hop/jam/2` links get the command, `hop/jam/1` links the (window of the) state.
    fn broadcast_change(&self, cmd: &Command, by: PublicKey, at_ms: i64) {
        let Role::Host { links } = &self.role else {
            return;
        };
        let encode = |f: Frame| f.encode().ok().map(Bytes::from);
        let v1 = links
            .values()
            .any(|l| !l.v2)
            .then(|| encode(Frame::State(self.state.window())))
            .flatten();
        let v2 = links
            .values()
            .any(|l| l.v2)
            .then(|| {
                encode(Frame::Applied {
                    cmd: cmd.clone(),
                    by: by.0,
                    at_ms,
                    rev: self.state.rev,
                })
            })
            .flatten();
        for (peer, link) in links {
            let Some(wire) = (if link.v2 { &v2 } else { &v1 }) else {
                tracing::warn!("jam: change too large to send");
                continue;
            };
            if link.tx.try_send(wire.clone()).is_err() {
                tracing::debug!(?peer, "jam: member link backed up; dropping it");
                link.cancel.cancel();
            }
        }
    }

    /// Hosting: the whole state to one member (on `hop/jam/1`, its window).
    fn send_state(&self, to: &Link) -> Result<(), String> {
        if to.v2 {
            self.state
                .sync_frames()
                .iter()
                .try_for_each(|f| send_on(to, f))
        } else {
            send_on(to, &Frame::State(self.state.window()))
        }
    }

    /// Hosting, about to leave a long queue behind: a 0.6 successor would only
    /// hold its window of it, so a 0.7 member goes first in the member list
    /// (`Presence`, which every phone follows to hand over).
    fn prefer_v2_successor(&mut self) {
        let Role::Host { links } = &self.role else {
            return;
        };
        if self.state.queue.len() <= MAX_QUEUE {
            return;
        }
        let is_v2 = |m: &PublicKey| links.get(m).is_some_and(|l| l.v2);
        let next = self.members.iter().skip(1).find(|m| links.contains_key(m));
        if next.is_none_or(is_v2) {
            return;
        }
        let Some(pick) = self.members.iter().skip(1).find(|m| is_v2(m)).copied() else {
            return;
        };
        self.members.retain(|m| *m != pick);
        self.members.insert(1, pick);
        self.broadcast(&self.presence());
    }

    /// May `who` control the player here?
    fn may(&self, cmd: &Command, who: PublicKey) -> bool {
        self.control.permits(cmd, &self.state, &who.0, &self.host.0)
    }

    fn presence(&self) -> Frame {
        Frame::Presence {
            members: self.members.iter().map(|m| m.0).collect(),
        }
    }
}

pub(crate) async fn read_frame(recv: &mut RecvStream) -> Result<Frame, String> {
    let mut len = [0u8; 4];
    recv.read_exact(&mut len).await.map_err(|e| e.to_string())?;
    let len = u32::from_be_bytes(len) as usize;
    if len > MAX_FRAME {
        return Err("jam frame too large".into());
    }
    let mut buf = vec![0u8; len];
    recv.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
    Frame::decode(&buf).map_err(|e| e.to_string())
}

pub(crate) async fn write_frame(send: &mut SendStream, frame: &Frame) -> Result<(), String> {
    let wire = frame.encode().map_err(|e| e.to_string())?;
    tokio::time::timeout(WRITE_TIMEOUT, send.write_all(&wire))
        .await
        .map_err(|_| "write timed out".to_string())?
        .map_err(|e| e.to_string())
}

/// Writes queued frames until the queue closes (then finishes the stream politely and closes
/// the connection) or the link is cancelled.
pub(crate) async fn writer(
    conn: Connection,
    mut send: SendStream,
    mut rx: mpsc::Receiver<Bytes>,
    cancel: CancellationToken,
) {
    loop {
        let next = tokio::select! {
            _ = cancel.cancelled() => break,
            n = rx.recv() => n,
        };
        let Some(bytes) = next else {
            // Queue closed: the last frame (Leave or End) is written; let it arrive.
            let _ = send.finish();
            let _ = tokio::time::timeout(Duration::from_secs(2), send.stopped()).await;
            break;
        };
        match tokio::time::timeout(WRITE_TIMEOUT, send.write_all(&bytes)).await {
            Ok(Ok(())) => {}
            _ => {
                cancel.cancel();
                break;
            }
        }
    }
    conn.close(0u32.into(), b"bye");
}

/// A host's Welcome and the open link it came on.
pub(crate) struct Joined {
    pub(crate) w: Welcome,
    pub(crate) conn: Connection,
    pub(crate) send: SendStream,
    pub(crate) recv: RecvStream,
    /// The link negotiated `hop/jam/2`.
    pub(crate) v2: bool,
}

/// What a join attempt came to.
pub(crate) enum Answer {
    Welcome(Box<Joined>),
    Redirect(PublicKey),
    Refused(Refusal),
    Failed(String),
    /// A 0.9 phone let me into its room (`hop/jam/3`).
    Mesh(Box<crate::jam_mesh::Linked3>),
}

impl Shared {
    fn jam_emit(&self, e: JamEvent) {
        self.emit(NetEvent::Jam(e));
    }

    fn jam_changed(&self, room: &Room) {
        self.jam_emit(JamEvent::Changed(room.snapshot(self.me)));
    }

    /// Says who changed the room with `cmd` (an end of a track is nobody's doing).
    fn jam_did(&self, by: PublicKey, cmd: Command, before: Option<String>, after: &JamState) {
        if matches!(cmd, Command::Ended { .. }) {
            return;
        }
        let title = before.or_else(|| title_after(&cmd, after));
        self.jam_emit(JamEvent::Did { by, cmd, title });
    }

    pub(crate) fn jam_snapshot(&self) -> Option<JamSnapshot> {
        if let Some(s) = self.mesh_snapshot() {
            return Some(s);
        }
        lock(&self.jams.room).as_ref().map(|r| r.snapshot(self.me))
    }

    /// 0.8 behaviour only (tests stand in for 0.8 and 0.6 phones with it).
    pub(crate) fn jam_legacy_only(&self) -> bool {
        self.cfg.jam_legacy_only || self.cfg.jam_v1_only
    }

    pub(crate) fn jam_chat_log(&self) -> Vec<ChatLine> {
        if let Some(l) = self.mesh_chat_log() {
            return l;
        }
        lock(&self.jams.room)
            .as_ref()
            .map(|r| r.chat.iter().cloned().collect())
            .unwrap_or_default()
    }

    /// Opens a room hosted here.
    pub(crate) fn jam_host(
        &self,
        room: RoomId,
        token: Token,
        title: String,
        state: JamState,
    ) -> Result<JamSnapshot, String> {
        if !room_title_ok(&title) {
            return Err("bad title".into());
        }
        state
            .validate_up_to(MAX_QUEUE_V2)
            .map_err(|e| e.to_string())?;
        let mut slot = lock(&self.jams.room);
        if slot.is_some()
            || self.mesh_active()
            || self.jams.joining.load(std::sync::atomic::Ordering::Relaxed)
        {
            return Err("already in a Jam".into());
        }
        let r = Room {
            room,
            token,
            founder: self.me,
            title,
            host: self.me,
            members: vec![self.me],
            state,
            sync: SyncAssembler::default(),
            resyncing: false,
            chat: VecDeque::new(),
            next_chat_id: 1,
            role: Role::Host {
                links: HashMap::new(),
            },
            control: Control::default(),
            offset_ms: 0,
            samples: VecDeque::new(),
            cancel: self.cancel.child_token(),
            took_over: false,
        };
        let snap = r.snapshot(self.me);
        *slot = Some(r);
        Ok(snap)
    }

    /// Applies (hosting) or sends (member) a command.
    pub(crate) fn jam_command(&self, cmd: Command) -> Result<(), String> {
        if self.mesh_active() {
            return self.mesh_command(cmd);
        }
        cmd.validate().map_err(|e| e.to_string())?;
        let mut slot = lock(&self.jams.room);
        let r = slot.as_mut().ok_or("not in a Jam")?;
        if !r.may(&cmd, self.me) {
            return Err("only people with control can do that".into());
        }
        match &r.role {
            Role::Host { .. } => {
                let now = now_ms();
                let controls = r.control.can_control(&self.me.0, &r.host.0);
                let before = title_before(&cmd, &r.state);
                if r.state.apply_as(&cmd, self.me.0, now, controls) {
                    r.broadcast_change(&cmd, self.me, now);
                    self.jam_changed(r);
                    self.jam_did(self.me, cmd, before, &r.state);
                }
                Ok(())
            }
            // A 0.6 host can't read Clear (it would drop the link).
            Role::Member { link } if !link.v2 && cmd == Command::Clear => {
                Err("the host's Hop is too old to clear the queue".into())
            }
            // A 0.6 host can't read Shuffle either: the same order as moves, one track at a
            // time into place after the current one.
            Role::Member { link } if !link.v2 && matches!(cmd, Command::Shuffle { .. }) => {
                let Command::Shuffle { order } = &cmd else {
                    unreachable!()
                };
                let mut q: Vec<u32> = r.state.queue.iter().map(|t| t.id).collect();
                let start = r.state.current_index().map_or(0, |i| i + 1);
                let mut to = start;
                for id in order {
                    let Some(from) = q.iter().position(|x| x == id) else {
                        continue;
                    };
                    if from < start {
                        continue;
                    }
                    if from != to {
                        let x = q.remove(from);
                        q.insert(to, x);
                        send_on(
                            link,
                            &Frame::Command(Command::Move {
                                item: *id,
                                to: to as u32,
                            }),
                        )?;
                    }
                    to += 1;
                }
                Ok(())
            }
            Role::Member { link } => send_on(link, &Frame::Command(cmd)),
            Role::Reconnecting => Err("reconnecting to the Jam".into()),
        }
    }

    /// Says something in the room's chat.
    pub(crate) fn jam_say(&self, text: String) -> Result<(), String> {
        if self.mesh_active() {
            return self.mesh_say(text);
        }
        let text = text.trim().to_string();
        if text.is_empty() || text.chars().count() > MAX_CHAT_CHARS {
            return Err("bad message".into());
        }
        let mut slot = lock(&self.jams.room);
        let r = slot.as_mut().ok_or("not in a Jam")?;
        let line = ChatLine {
            id: 0,
            from: self.me.0,
            text,
            ts: 0,
        };
        match &r.role {
            Role::Host { .. } => {
                let line = ChatLine {
                    id: r.next_chat_id,
                    ts: now_ms(),
                    ..line
                };
                let frame = Frame::Chat(line.clone());
                frame.validate().map_err(|e| e.to_string())?;
                r.push_chat(line.clone());
                r.broadcast(&frame);
                self.jam_emit(JamEvent::Chat(line));
                Ok(())
            }
            Role::Member { link } => send_on(link, &Frame::Chat(line)),
            Role::Reconnecting => Err("reconnecting to the Jam".into()),
        }
    }

    /// Hosting: changes who may control the player. `grant` gives or takes
    /// back one member's control (kept for [`ControlMode::Chosen`]).
    pub(crate) fn jam_set_control(
        &self,
        mode: Option<ControlMode>,
        grant: Option<(PublicKey, bool)>,
    ) -> Result<(), String> {
        if self.mesh_active() {
            return self.mesh_set_control(mode, grant);
        }
        let mut slot = lock(&self.jams.room);
        let r = slot.as_mut().ok_or("not in a Jam")?;
        if !matches!(r.role, Role::Host { .. }) {
            return Err("only the host can change that".into());
        }
        let mut c = r.control.clone();
        if let Some(m) = mode {
            c.mode = m;
        }
        if let Some((who, on)) = grant {
            let members: Vec<[u8; 32]> = r.members.iter().map(|m| m.0).collect();
            if !members.contains(&who.0) {
                return Err("they are not in the Jam".into());
            }
            c.grant(who.0, on, &members);
        }
        c.validate().map_err(|e| e.to_string())?;
        if c != r.control {
            r.control = c;
            r.broadcast_v2(&Frame::Control(r.control.clone()));
            self.jam_changed(r);
        }
        Ok(())
    }

    /// Hosting: hands the host role to `to`, a member, and stays in the room.
    /// Only 0.6 frames: `to` goes to the front of the member list (Presence),
    /// then I leave (Leave), so everyone hands over to `to`; then I rejoin it.
    pub(crate) fn jam_make_host(self: &Arc<Self>, to: PublicKey) -> Result<(), String> {
        if self.mesh_active() {
            return self.mesh_make_host(to);
        }
        let (room, token, founder) = {
            let mut slot = lock(&self.jams.room);
            let r = slot.as_mut().ok_or("not in a Jam")?;
            if !matches!(r.role, Role::Host { .. }) {
                return Err("only the host can do that".into());
            }
            if to == self.me || !r.members.contains(&to) {
                return Err("they are not in the Jam".into());
            }
            r.members.retain(|m| *m != to);
            r.members.insert(1, to);
            r.broadcast(&r.presence());
            r.broadcast(&Frame::Leave);
            // Dropping the links closes them once Leave is written.
            r.role = Role::Reconnecting;
            r.host = to;
            r.members.retain(|m| *m != self.me);
            r.members.push(self.me);
            self.jam_changed(r);
            (r.room, r.token, r.founder)
        };
        let me = self.clone();
        self.rt
            .spawn(async move { me.rejoin_new_host(room, token, to, founder).await });
        Ok(())
    }

    /// After making `to` host: knocks until it hosts (it may take a moment to
    /// notice), then falls back to the usual search for whoever hosts.
    async fn rejoin_new_host(
        self: Arc<Self>,
        room: RoomId,
        token: Token,
        to: PublicKey,
        founder: PublicKey,
    ) {
        let avoid = HashSet::from([self.me]);
        let deadline = tokio::time::Instant::now() + SUCCESSOR_PATIENCE;
        while tokio::time::Instant::now() < deadline {
            if !self.still_reconnecting(room) {
                return;
            }
            let done = match self.knock_following(to, room, token, &avoid).await {
                Answer::Welcome(j) => self.install_member(*j, token, Some(room), founder).is_ok(),
                Answer::Mesh(l) => self.legacy_to_mesh(room, token, *l).is_ok(),
                _ => false,
            };
            if done {
                return;
            }
            tokio::time::sleep(RETRY_GAP).await;
        }
        self.find_successor(room, token, HashSet::from([to]), true)
            .await;
    }

    /// A 0.8 room I was in carries on as a 0.9 room on `link`'s phone: follow it there.
    fn legacy_to_mesh(
        self: &Arc<Self>,
        room: RoomId,
        token: Token,
        link: crate::jam_mesh::Linked3,
    ) -> Result<JamSnapshot, String> {
        let old = lock(&self.jams.room).take();
        let founder = old.as_ref().map_or(self.me, |r| r.founder);
        if let Some(r) = old {
            r.cancel.cancel();
        }
        self.mesh_from_legacy(room, token, founder, link)
    }

    /// Leaves the room. A host hands it to the next member, or with `end` (or
    /// alone) ends it for everyone.
    pub(crate) fn jam_leave(&self, end: bool) {
        if self.mesh_active() {
            return self.mesh_leave(end);
        }
        let Some(mut r) = lock(&self.jams.room).take() else {
            return;
        };
        if !end {
            r.prefer_v2_successor();
        }
        let (reason, was_host) = match &r.role {
            Role::Host { links } => {
                let ending = end || links.is_empty();
                let last = if ending { Frame::End } else { Frame::Leave };
                if let Ok(wire) = last.encode() {
                    for link in links.values() {
                        let _ = link.tx.try_send(Bytes::from(wire.clone()));
                    }
                }
                if ending && !end && r.took_over {
                    // Alone in a room I only took over because its host stopped answering:
                    // it may go on there, so it isn't over for everyone.
                    (JamEndReason::Left, false)
                } else if ending {
                    (JamEndReason::Ended, true)
                } else {
                    (JamEndReason::Left, false)
                }
            }
            Role::Member { link } => {
                let _ = send_on(link, &Frame::Leave);
                (JamEndReason::Left, false)
            }
            Role::Reconnecting => (JamEndReason::Left, false),
        };
        // Dropping the room closes every queue: writers flush the last frame, then hang up.
        let cancel = r.cancel.clone();
        let room = r.room;
        drop(r);
        self.rt.spawn(async move {
            tokio::time::sleep(Duration::from_secs(3)).await;
            cancel.cancel();
        });
        self.jam_emit(JamEvent::Ended {
            room,
            reason,
            was_host,
        });
    }

    /// Network shutdown: leave politely.
    pub(crate) fn jam_shutdown(&self) {
        self.jam_leave(false);
    }

    // ------------------------------------------------------------- hosting

    /// An inbound `hop/jam/1` connection (blocked peers were already refused).
    pub(crate) async fn handle_jam_conn(self: Arc<Self>, conn: Connection) {
        let v2 = conn.alpn() == ALPN_V2;
        let remote = PublicKey(*conn.remote_id().as_bytes());
        let opened = tokio::time::timeout(HANDSHAKE_TIMEOUT, async {
            let (send, mut recv) = conn.accept_bi().await.map_err(|e| e.to_string())?;
            let first = read_frame(&mut recv).await?;
            Ok::<_, String>((send, recv, first))
        })
        .await;
        let (mut send, recv, first) = match opened {
            Ok(Ok(x)) => x,
            _ => {
                conn.close(1u32.into(), b"no join");
                return;
            }
        };
        let Frame::Join { room, token } = first else {
            conn.close(1u32.into(), b"expected join");
            return;
        };
        // A 0.8 phone (or 0.6) joining the 0.9 room I am in: I bridge for it.
        if self.mesh_has(room) {
            return self.bridge_serve(conn, send, recv, room, token, v2).await;
        }
        // Decide under the lock, answer outside it.
        enum Verdict {
            Answer(Frame),
            Admit(mpsc::Receiver<Bytes>, CancellationToken, u64),
        }
        let verdict = {
            let mut slot = lock(&self.jams.room);
            match slot.as_mut() {
                Some(r) if r.room == room => match &mut r.role {
                    Role::Host { links } => {
                        if r.token != token {
                            Verdict::Answer(Frame::Refused {
                                reason: Refusal::BadToken,
                            })
                        } else if !r.members.contains(&remote) && r.members.len() >= MAX_MEMBERS {
                            Verdict::Answer(Frame::Refused {
                                reason: Refusal::Full,
                            })
                        } else {
                            let (tx, rx) = mpsc::channel(LINK_QUEUE);
                            let cancel = r.cancel.child_token();
                            let id = self
                                .next_conn_id
                                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                            if let Some(old) = links.insert(
                                remote,
                                Link {
                                    tx,
                                    cancel: cancel.clone(),
                                    id,
                                    v2,
                                },
                            ) {
                                old.cancel.cancel();
                            }
                            if !r.members.contains(&remote) {
                                r.members.push(remote);
                            }
                            // Someone came to me: I host this room for real now.
                            r.took_over = false;
                            let welcome = Frame::Welcome(r.welcome());
                            let control = Frame::Control(r.control.clone());
                            let presence = r.presence();
                            // The newcomer gets the Welcome first (and on hop/jam/2 the
                            // control setting), everyone else the new list.
                            // A queue too long for the Welcome follows in parts.
                            let rest = v2 && r.state.queue.len() > MAX_QUEUE;
                            if let Role::Host { links } = &r.role
                                && let Some(l) = links.get(&remote)
                                && (send_on(l, &welcome).is_err()
                                    || (v2 && send_on(l, &control).is_err())
                                    || (rest && r.send_state(l).is_err()))
                            {
                                cancel.cancel();
                            }
                            if let Role::Host { links } = &r.role
                                && let Ok(wire) = presence.encode()
                            {
                                let wire = Bytes::from(wire);
                                for (p, l) in links {
                                    if *p != remote && l.tx.try_send(wire.clone()).is_err() {
                                        l.cancel.cancel();
                                    }
                                }
                            }
                            self.jam_changed(r);
                            Verdict::Admit(rx, cancel, id)
                        }
                    }
                    _ if r.host != remote => Verdict::Answer(Frame::Redirect { host: r.host.0 }),
                    _ => Verdict::Answer(Frame::Refused {
                        reason: Refusal::NoRoom,
                    }),
                },
                _ => Verdict::Answer(Frame::Refused {
                    reason: Refusal::NoRoom,
                }),
            }
        };
        let (rx, cancel, id) = match verdict {
            Verdict::Answer(f) => {
                let _ = write_frame(&mut send, &f).await;
                let _ = send.finish();
                let _ = tokio::time::timeout(Duration::from_secs(2), send.stopped()).await;
                conn.close(0u32.into(), b"answered");
                return;
            }
            Verdict::Admit(rx, cancel, id) => (rx, cancel, id),
        };
        tracing::debug!(peer = ?remote, "jam: member joined");
        tokio::spawn(writer(conn.clone(), send, rx, cancel.clone()));
        self.clone()
            .serve_member(remote, id, recv, cancel.clone())
            .await;
        cancel.cancel();
        conn.close(0u32.into(), b"bye");
        self.drop_member(remote, id);
    }

    /// Reads one member's frames until it leaves, goes quiet or the link is dropped.
    async fn serve_member(
        self: Arc<Self>,
        remote: PublicKey,
        id: u64,
        mut recv: RecvStream,
        cancel: CancellationToken,
    ) {
        loop {
            let next = tokio::select! {
                _ = cancel.cancelled() => return,
                f = tokio::time::timeout(MEMBER_SILENCE, read_frame(&mut recv)) => f,
            };
            let frame = match next {
                Ok(Ok(f)) => f,
                Ok(Err(e)) => {
                    tracing::debug!(peer = ?remote, "jam: member link ended: {e}");
                    return;
                }
                Err(_) => {
                    tracing::debug!(peer = ?remote, "jam: member went quiet");
                    return;
                }
            };
            let mut slot = lock(&self.jams.room);
            let Some(r) = slot.as_mut() else {
                return;
            };
            let mine = matches!(&r.role, Role::Host { links } if links.get(&remote).is_some_and(|l| l.id == id));
            if !mine {
                return;
            }
            let v2 =
                matches!(&r.role, Role::Host { links } if links.get(&remote).is_some_and(|l| l.v2));
            match frame {
                Frame::Command(mut cmd) => {
                    // A hop/jam/1 member sees a window: its indices start there.
                    if let Command::Move { to, .. } = &mut cmd
                        && !v2
                    {
                        *to = to.saturating_add(r.state.window_start() as u32);
                    }
                    if !r.may(&cmd, remote) {
                        tracing::debug!(peer = ?remote, "jam: command without control ignored");
                        // Their screen may have moved ahead of the room: show them the room.
                        if let Role::Host { links } = &r.role
                            && let Some(l) = links.get(&remote)
                        {
                            let _ = r.send_state(l);
                        }
                    } else {
                        let now = now_ms();
                        let controls = r.control.can_control(&remote.0, &r.host.0);
                        let before = title_before(&cmd, &r.state);
                        if r.state.apply_as(&cmd, remote.0, now, controls) {
                            r.broadcast_change(&cmd, remote, now);
                            self.jam_changed(r);
                            self.jam_did(remote, cmd, before, &r.state);
                        }
                    }
                }
                Frame::Resync => {
                    if let Role::Host { links } = &r.role
                        && let Some(l) = links.get(&remote)
                        && l.v2
                    {
                        let _ = r.send_state(l);
                    }
                }
                Frame::Chat(line) => {
                    let line = ChatLine {
                        id: r.next_chat_id,
                        from: remote.0,
                        text: line.text,
                        ts: now_ms(),
                    };
                    r.push_chat(line.clone());
                    r.broadcast(&Frame::Chat(line.clone()));
                    self.jam_emit(JamEvent::Chat(line));
                }
                Frame::Ping { t_ms } => {
                    if let Role::Host { links } = &r.role
                        && let Some(l) = links.get(&remote)
                    {
                        let _ = send_on(
                            l,
                            &Frame::Pong {
                                t_ms,
                                host_ms: now_ms(),
                            },
                        );
                    }
                }
                Frame::Leave => return,
                _ => {}
            }
        }
    }

    /// Takes a member out of the room once its link is gone (unless it has
    /// reconnected on another link meanwhile).
    fn drop_member(&self, remote: PublicKey, id: u64) {
        let mut slot = lock(&self.jams.room);
        let Some(r) = slot.as_mut() else {
            return;
        };
        let Role::Host { links } = &mut r.role else {
            return;
        };
        if !links.get(&remote).is_some_and(|l| l.id == id) {
            return;
        }
        links.remove(&remote);
        r.members.retain(|m| *m != remote);
        r.broadcast(&r.presence());
        self.jam_changed(r);
    }

    // ------------------------------------------------------------- joining

    /// Opens a Jam link to `peer` and asks to join: `hop/jam/3` first (a 0.9
    /// phone lets me into its room), else as a 0.8 member.
    async fn knock(&self, peer: PublicKey, room: RoomId, token: Token) -> Answer {
        let Ok(id) = iroh::PublicKey::from_bytes(peer.as_bytes()) else {
            return Answer::Failed("bad peer".into());
        };
        let dial = async {
            let (first, rest): (&[u8], Vec<Vec<u8>>) = if self.cfg.jam_v1_only {
                (ALPN, vec![])
            } else if self.jam_legacy_only() {
                (ALPN_V2, vec![ALPN.to_vec()])
            } else {
                (
                    hop_proto::jam_room::ALPN_V3,
                    vec![ALPN_V2.to_vec(), ALPN.to_vec()],
                )
            };
            let opts = ConnectOptions::new().with_additional_alpns(rest);
            match self
                .endpoint
                .connect_with_opts(EndpointAddr::new(id), first, opts)
                .await
            {
                Ok(c) => c.await.map_err(|e| e.to_string()),
                Err(e) => Err(e.to_string()),
            }
        };
        let conn = match tokio::time::timeout(self.cfg.dial_timeout, dial).await {
            Ok(Ok(c)) => c,
            Ok(Err(e)) => return Answer::Failed(e),
            Err(_) => return Answer::Failed("dial timed out".into()),
        };
        if conn.alpn() == hop_proto::jam_room::ALPN_V3 {
            use crate::jam_mesh::Answer3;
            use hop_proto::jam_room::{Frame3, Refusal3, join_key, join_proof};
            let hello = Frame3::Hello {
                room,
                proof: join_proof(&join_key(&room, &token), &self.me.0),
                have: Vec::new(),
            };
            return match self.hello3(conn, peer.0, hello).await {
                Ok(Answer3::Mesh(l)) => Answer::Mesh(l),
                Ok(Answer3::Refused(r)) => Answer::Refused(match r {
                    Refusal3::BadToken => Refusal::BadToken,
                    Refusal3::Full => Refusal::Full,
                    Refusal3::NoRoom | Refusal3::Ended | Refusal3::Private => Refusal::NoRoom,
                }),
                Ok(_) => Answer::Failed("unexpected answer".into()),
                Err(e) => Answer::Failed(e),
            };
        }
        self.legacy_handshake(conn, room, token).await
    }

    /// Knocks on `peer`, following redirects (never back to anyone in `avoid`).
    pub(crate) async fn knock_following(
        &self,
        peer: PublicKey,
        room: RoomId,
        token: Token,
        avoid: &HashSet<PublicKey>,
    ) -> Answer {
        self.knock_claiming(peer, room, token, avoid, None).await
    }

    /// As [`Self::knock_following`]; with `claimed`, shared by asks running at once, a
    /// redirect is followed only to a peer no other ask has claimed. Two joins to the same
    /// host would leave it keeping one link (the last it admitted) and me the other (the
    /// first Welcome to arrive): its frames, an End among them, would go where I'm not.
    async fn knock_claiming(
        &self,
        mut peer: PublicKey,
        room: RoomId,
        token: Token,
        avoid: &HashSet<PublicKey>,
        claimed: Option<&std::sync::Mutex<HashSet<PublicKey>>>,
    ) -> Answer {
        let mut seen = HashSet::new();
        for _ in 0..=MAX_REDIRECTS {
            seen.insert(peer);
            match self.knock(peer, room, token).await {
                Answer::Redirect(h)
                    if h != self.me && !seen.contains(&h) && !avoid.contains(&h) =>
                {
                    if let Some(c) = claimed
                        && !lock(c).insert(h)
                    {
                        // Another ask has that host already.
                        return Answer::Failed("asked already".into());
                    }
                    peer = h;
                }
                Answer::Redirect(_) => return Answer::Failed("redirect loop".into()),
                other => return other,
            }
        }
        Answer::Failed("too many redirects".into())
    }

    /// Joins a room: the invite's host first (`candidates[0]`), then everyone
    /// else in `candidates` at once (a member that is in the room redirects).
    pub(crate) async fn jam_join(
        self: Arc<Self>,
        room: RoomId,
        token: Token,
        candidates: Vec<PublicKey>,
    ) -> Result<JamSnapshot, String> {
        use std::sync::atomic::Ordering;
        if lock(&self.jams.room).is_some() || self.jams.joining.swap(true, Ordering::SeqCst) {
            return Err("already in a Jam".into());
        }
        let founder = candidates.first().copied().unwrap_or(self.me);
        let res = self.clone().find_room(room, token, candidates).await;
        let out = match res {
            Ok(j) => self.install_member(*j, token, None, founder),
            Err(e) => Err(e),
        };
        self.jams.joining.store(false, Ordering::SeqCst);
        out
    }

    async fn find_room(
        self: Arc<Self>,
        room: RoomId,
        token: Token,
        candidates: Vec<PublicKey>,
    ) -> Result<Box<Joined>, String> {
        // Only the invite's host can say the room is gone: another member not being in
        // it says nothing while the host is out of reach. If that host is me, I know.
        let mut refused = (candidates.first() == Some(&self.me)).then_some(Refusal::NoRoom);
        let mut seen = HashSet::new();
        let list: Vec<PublicKey> = candidates
            .iter()
            .copied()
            .filter(|c| *c != self.me && seen.insert(*c))
            .collect();
        let none = HashSet::new();
        let rest = if refused.is_some() {
            &list[..]
        } else {
            let Some((&first, rest)) = list.split_first() else {
                return Err("nobody to ask".into());
            };
            match self.knock_following(first, room, token, &none).await {
                Answer::Welcome(j) => return Ok(j),
                Answer::Refused(Refusal::BadToken) => {
                    return Err("this invite is not valid".into());
                }
                Answer::Refused(Refusal::Full) => return Err("this Jam is full".into()),
                Answer::Refused(Refusal::NoRoom) => refused = Some(Refusal::NoRoom),
                Answer::Failed(e) => {
                    tracing::debug!(peer = ?first, "jam: invite's host did not answer: {e}")
                }
                Answer::Redirect(_) | Answer::Mesh(_) => {}
            }
            rest
        };
        let mut asks = tokio::task::JoinSet::new();
        let asked: Vec<PublicKey> = rest.iter().copied().take(MAX_PARALLEL_DIALS).collect();
        // Everyone asked directly answers for themselves; a redirect never adds a second ask.
        let claimed = Arc::new(std::sync::Mutex::new(
            asked.iter().copied().collect::<HashSet<_>>(),
        ));
        for peer in asked {
            let me = self.clone();
            let claimed = claimed.clone();
            asks.spawn(async move {
                me.knock_claiming(peer, room, token, &HashSet::new(), Some(&claimed))
                    .await
            });
        }
        let mut found = None;
        while let Some(done) = asks.join_next().await {
            match done {
                Ok(Answer::Welcome(j)) => {
                    if found.is_none() {
                        found = Some(j);
                        asks.abort_all();
                    } else {
                        j.conn.close(0u32.into(), b"bye");
                    }
                }
                Ok(Answer::Refused(Refusal::Full)) => refused = Some(Refusal::Full),
                _ => {}
            }
        }
        match (found, refused) {
            (Some(f), _) => Ok(f),
            (None, Some(Refusal::Full)) => Err("this Jam is full".into()),
            // Its host answered that the room isn't there (and no one else has it): it ended.
            (None, Some(Refusal::NoRoom)) => Err("this Jam has ended".into()),
            // Nobody answered at all: the host may only be out of reach for now (a phone
            // asleep, a network change). Not "ended", or the invite would say so for good.
            _ => Err(JAM_UNREACHABLE.into()),
        }
    }

    /// Becomes (or, with `existing`, stays) a member of the room in `w`.
    pub(crate) fn install_member(
        self: &Arc<Self>,
        joined: Joined,
        token: Token,
        reconnect_of: Option<RoomId>,
        founder: PublicKey,
    ) -> Result<JamSnapshot, String> {
        let Joined {
            w,
            conn,
            send,
            recv,
            v2,
        } = joined;
        let host = PublicKey(w.host);
        let (tx, rx) = mpsc::channel(LINK_QUEUE);
        let mut slot = lock(&self.jams.room);
        let cancel;
        let id = self
            .next_conn_id
            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        match (slot.as_mut(), reconnect_of) {
            (None, None) => {
                let room_cancel = self.cancel.child_token();
                cancel = room_cancel.child_token();
                let next_chat_id = w.chat.iter().map(|c| c.id + 1).max().unwrap_or(1);
                *slot = Some(Room {
                    room: w.room,
                    token,
                    founder,
                    title: w.title,
                    host,
                    members: w.members.into_iter().map(PublicKey).collect(),
                    state: w.state,
                    sync: SyncAssembler::default(),
                    resyncing: false,
                    chat: w.chat.into_iter().collect(),
                    next_chat_id,
                    role: Role::Member {
                        link: Link {
                            tx,
                            cancel: cancel.clone(),
                            id,
                            v2,
                        },
                    },
                    // A hop/jam/2 host says otherwise right after the Welcome.
                    control: Control::default(),
                    offset_ms: 0,
                    samples: VecDeque::new(),
                    cancel: room_cancel,
                    took_over: false,
                });
            }
            (Some(r), Some(room)) if r.room == room => {
                cancel = r.cancel.child_token();
                if let Role::Member { link } = &r.role {
                    link.cancel.cancel();
                }
                r.host = host;
                r.members = w.members.into_iter().map(PublicKey).collect();
                r.state = w.state;
                r.sync = SyncAssembler::default();
                r.resyncing = false;
                r.title = w.title;
                // Keep my log; add lines I missed while away.
                for line in w.chat {
                    if !r
                        .chat
                        .iter()
                        .any(|l| l.from == line.from && l.ts == line.ts && l.text == line.text)
                    {
                        r.push_chat(line.clone());
                        self.jam_emit(JamEvent::Chat(line));
                    }
                }
                r.offset_ms = 0;
                r.samples.clear();
                // A 0.6 host lets everyone control; a 0.7 one says what it keeps.
                if !v2 {
                    r.control = Control::default();
                }
                r.role = Role::Member {
                    link: Link {
                        tx,
                        cancel: cancel.clone(),
                        id,
                        v2,
                    },
                };
            }
            _ => {
                conn.close(0u32.into(), b"bye");
                return Err("already in a Jam".into());
            }
        }
        let Some(r) = slot.as_ref() else {
            return Err("not in a Jam".into());
        };
        let snap = r.snapshot(self.me);
        self.jam_changed(r);
        drop(slot);
        tokio::spawn(writer(conn.clone(), send, rx, cancel.clone()));
        tokio::spawn(self.clone().follow_host(host, id, conn, recv, cancel));
        Ok(snap)
    }

    /// A member's link to the host: reads its frames, pings it, and hands over
    /// when it goes away.
    async fn follow_host(
        self: Arc<Self>,
        host: PublicKey,
        id: u64,
        conn: Connection,
        mut recv: RecvStream,
        cancel: CancellationToken,
    ) {
        // Reads run in their own task: a read cut short by a ping tick would lose its place.
        let (frames_tx, mut frames) = mpsc::channel::<Frame>(LINK_QUEUE);
        let reader_cancel = cancel.clone();
        tokio::spawn(async move {
            loop {
                let f = tokio::select! {
                    _ = reader_cancel.cancelled() => return,
                    f = read_frame(&mut recv) => f,
                };
                match f {
                    Ok(f) => {
                        if frames_tx.send(f).await.is_err() {
                            return;
                        }
                    }
                    Err(e) => {
                        tracing::debug!(?host, "jam: host link ended: {e}");
                        return;
                    }
                }
            }
        });
        let mut ping = tokio::time::interval(PING_EVERY);
        let mut last_heard = tokio::time::Instant::now();
        // Some(graceful) once the host is gone.
        let gone: Option<bool> = loop {
            tokio::select! {
                _ = cancel.cancelled() => break None,
                _ = ping.tick() => {
                    if last_heard.elapsed() > HOST_SILENCE {
                        break Some(false);
                    }
                    let slot = lock(&self.jams.room);
                    if let Some(Room { role: Role::Member { link }, .. }) = slot.as_ref()
                        && link.id == id
                    {
                        let _ = send_on(link, &Frame::Ping { t_ms: now_ms() });
                    }
                }
                f = frames.recv() => {
                    let Some(frame) = f else {
                        break Some(false);
                    };
                    last_heard = tokio::time::Instant::now();
                    match self.on_host_frame(id, frame) {
                        HostSaid::Continue => {}
                        HostSaid::Left => break Some(true),
                        HostSaid::Ended | HostSaid::NotMine => break None,
                    }
                }
            }
        };
        cancel.cancel();
        conn.close(0u32.into(), b"bye");
        if let Some(graceful) = gone {
            self.host_lost(host, id, graceful).await;
        }
    }

    fn on_host_frame(&self, id: u64, frame: Frame) -> HostSaid {
        let mut slot = lock(&self.jams.room);
        let Some(r) = slot.as_mut() else {
            return HostSaid::NotMine;
        };
        if !matches!(&r.role, Role::Member { link } if link.id == id) {
            return HostSaid::NotMine;
        }
        match frame {
            Frame::State(s) => {
                if s.rev > r.state.rev || (r.resyncing && s.rev == r.state.rev) {
                    r.state = s;
                    r.resyncing = false;
                    self.jam_changed(r);
                }
            }
            Frame::Applied {
                cmd,
                by,
                at_ms,
                rev,
            } => {
                let before = title_before(&cmd, &r.state);
                if rev <= r.state.rev || r.resyncing {
                    // Old news, or the whole state is on its way.
                } else if rev == r.state.rev + 1
                    && r.state
                        .apply_as(&cmd, by, at_ms, r.control.can_control(&by, &r.host.0))
                    && r.state.rev == rev
                {
                    self.jam_changed(r);
                    self.jam_did(PublicKey(by), cmd, before, &r.state);
                } else {
                    // Missed something: ask for the whole state.
                    tracing::debug!("jam: out of step with the host; resyncing");
                    r.resyncing = true;
                    if let Role::Member { link } = &r.role {
                        let _ = send_on(link, &Frame::Resync);
                    }
                }
            }
            Frame::Sync(head) => r.sync.head(head),
            Frame::Tracks { rev, tracks } => match r.sync.tracks(rev, tracks) {
                Some(Ok(s)) if s.rev >= r.state.rev => {
                    r.state = s;
                    r.resyncing = false;
                    self.jam_changed(r);
                }
                Some(Err(e)) => {
                    tracing::debug!("jam: bad sync from the host: {e}");
                    r.resyncing = true;
                    if let Role::Member { link } = &r.role {
                        let _ = send_on(link, &Frame::Resync);
                    }
                }
                _ => {}
            },
            Frame::Presence { members } => {
                r.members = members.into_iter().map(PublicKey).collect();
                self.jam_changed(r);
            }
            Frame::Chat(line) => {
                r.push_chat(line.clone());
                self.jam_emit(JamEvent::Chat(line));
            }
            Frame::Pong { t_ms, host_ms } => {
                let now = now_ms();
                let rtt = now.saturating_sub(t_ms).max(0);
                let offset = host_ms.saturating_sub(t_ms.saturating_add(rtt / 2));
                r.samples.push_back((rtt, offset));
                while r.samples.len() > CLOCK_SAMPLES {
                    r.samples.pop_front();
                }
                let best = r.samples.iter().min_by_key(|s| s.0).map(|s| s.1);
                if let Some(best) = best
                    && (best - r.offset_ms).abs() > 50
                {
                    r.offset_ms = best;
                    self.jam_changed(r);
                }
            }
            Frame::Control(c) => {
                if c != r.control {
                    r.control = c;
                    self.jam_changed(r);
                }
            }
            Frame::Leave => return HostSaid::Left,
            Frame::End => {
                let room = r.room;
                *slot = None;
                self.jam_emit(JamEvent::Ended {
                    room,
                    reason: JamEndReason::Ended,
                    was_host: false,
                });
                return HostSaid::Ended;
            }
            _ => {}
        }
        HostSaid::Continue
    }

    /// The host left (`graceful`) or stopped answering. Unless it comes back,
    /// the first remaining member in join order hosts from now on.
    async fn host_lost(self: Arc<Self>, old: PublicKey, id: u64, graceful: bool) {
        let (room, token, founder) = {
            let mut slot = lock(&self.jams.room);
            let Some(r) = slot.as_mut() else {
                return;
            };
            if !matches!(&r.role, Role::Member { link } if link.id == id) {
                return;
            }
            r.role = Role::Reconnecting;
            r.members.retain(|m| *m != old);
            self.jam_changed(r);
            (r.room, r.token, r.founder)
        };
        if !graceful {
            // A blip, not a departure? The host may still be there.
            for _ in 0..HOST_RETRIES {
                match self.knock(old, room, token).await {
                    Answer::Welcome(j) => {
                        let _ = self.install_member(*j, token, Some(room), founder);
                        return;
                    }
                    Answer::Mesh(l) => {
                        let _ = self.legacy_to_mesh(room, token, *l);
                        return;
                    }
                    _ => {}
                }
                if !self.still_reconnecting(room) {
                    return;
                }
                tokio::time::sleep(RETRY_GAP).await;
            }
        }
        self.find_successor(room, token, HashSet::from([old]), !graceful)
            .await;
    }

    /// Reconnecting: joins the first member in join order (not in `skipped`)
    /// that hosts, or hosts when that's me. Gives up when nobody is left.
    async fn find_successor(
        self: Arc<Self>,
        room: RoomId,
        token: Token,
        mut skipped: HashSet<PublicKey>,
        // The host stopped answering (rather than handing the room over).
        lost: bool,
    ) {
        let founder = lock(&self.jams.room)
            .as_ref()
            .map_or(self.me, |r| r.founder);
        loop {
            let successor = {
                let mut slot = lock(&self.jams.room);
                let Some(r) = slot.as_mut() else {
                    return;
                };
                if r.room != room || !matches!(r.role, Role::Reconnecting) {
                    return;
                }
                let next = r.members.iter().find(|m| !skipped.contains(m)).copied();
                match next {
                    Some(m) if m != self.me => m,
                    _ if !self.jam_legacy_only() => {
                        // My turn, and I speak hop/jam/3: the room goes on as a 0.9 room
                        // (no host to lose from now on); 0.8 phones that look for me are
                        // bridged, 0.9 ones join it.
                        let r = slot.take();
                        drop(slot);
                        if let Some(r) = r {
                            let mut state = r.state.clone();
                            state.at_ms = state.at_ms.saturating_sub(r.offset_ms);
                            r.cancel.cancel();
                            if let Err(e) = self.mesh_take_over(
                                r.room,
                                r.token,
                                r.title.clone(),
                                state,
                                r.control.clone(),
                            ) {
                                tracing::debug!("jam: could not carry the room on: {e}");
                                self.jam_emit(JamEvent::Ended {
                                    room: r.room,
                                    reason: JamEndReason::Lost,
                                    was_host: false,
                                });
                            }
                        }
                        return;
                    }
                    _ => {
                        // My turn: everyone else will find me.
                        r.state.at_ms = r.state.at_ms.saturating_sub(r.offset_ms);
                        r.offset_ms = 0;
                        r.samples.clear();
                        r.host = self.me;
                        r.members = vec![self.me];
                        r.role = Role::Host {
                            links: HashMap::new(),
                        };
                        r.took_over = lost;
                        tracing::debug!("jam: now hosting");
                        self.jam_changed(r);
                        return;
                    }
                }
            };
            let deadline = tokio::time::Instant::now() + SUCCESSOR_PATIENCE;
            while tokio::time::Instant::now() < deadline {
                if !self.still_reconnecting(room) {
                    return;
                }
                match self.knock_following(successor, room, token, &skipped).await {
                    Answer::Welcome(j) => {
                        if self.install_member(*j, token, Some(room), founder).is_ok() {
                            return;
                        }
                    }
                    Answer::Mesh(l) => {
                        if self.legacy_to_mesh(room, token, *l).is_ok() {
                            return;
                        }
                    }
                    // The successor is not in the room any more.
                    Answer::Refused(_) => break,
                    _ => {}
                }
                tokio::time::sleep(RETRY_GAP).await;
            }
            skipped.insert(successor);
            let alone = {
                let slot = lock(&self.jams.room);
                slot.as_ref()
                    .is_some_and(|r| r.members.iter().all(|m| skipped.contains(m)))
            };
            if alone {
                // Nobody left to ask, and I am not in the list (should not happen): give up.
                let room_over = lock(&self.jams.room).take();
                if let Some(r) = room_over {
                    self.jam_emit(JamEvent::Ended {
                        room: r.room,
                        reason: JamEndReason::Lost,
                        was_host: false,
                    });
                }
                return;
            }
        }
    }

    fn still_reconnecting(&self, room: RoomId) -> bool {
        lock(&self.jams.room)
            .as_ref()
            .is_some_and(|r| r.room == room && matches!(r.role, Role::Reconnecting))
    }
}

enum HostSaid {
    Continue,
    Left,
    Ended,
    NotMine,
}

fn send_on(link: &Link, frame: &Frame) -> Result<(), String> {
    let wire = frame.encode().map_err(|e| e.to_string())?;
    link.tx.try_send(Bytes::from(wire)).map_err(|_| {
        link.cancel.cancel();
        "the Jam connection is backed up".to_string()
    })
}
