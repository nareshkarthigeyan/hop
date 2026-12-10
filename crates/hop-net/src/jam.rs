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
//! Who takes over is the same on every phone (the member list is the host's
//! `Presence`), but whether the host is gone is each phone's own guess, and a
//! successor that one member can't reach is skipped by that member only. So a
//! room can split: members that lost the host take over while others still
//! have it, or two members each take over. Splits don't last: the successor
//! takes over as soon as someone knocks on it, and a host keeps asking
//! everyone it has seen in the room and isn't linked to who hosts it
//! ([`Frame::Probe`]). When it finds another host of the same room, the one
//! with the lower key moves itself and its members to the other one ("make
//! host" frames, so every version follows) and adds the tracks only it had.
//! A 0.6 or 0.7.0 host never looks, so a 0.8 host that finds one moves to it.
//!
//! Joining tries the invite's host first, then (concurrently) every other
//! candidate the caller knows, such as the chat's members: a member who is in
//! the room but not hosting answers `Redirect { host }`.
//!
//! Links negotiate the newest of `hop/jam/3` (0.8), `hop/jam/2` (0.7.0) and
//! `hop/jam/1` (0.6) both phones speak; only `hop/jam/2` and `hop/jam/3` links
//! carry [`Frame::Control`]. The host keeps
//! the room's [`Control`] and ignores commands from members without control.
//! "Make host" ([`Shared::jam_make_host`]) is a hand-over to a chosen member:
//! it uses only 0.6 frames, so it works with 0.6 phones too.
//!
//! Long queues (0.8, up to [`MAX_QUEUE_V2`] tracks): `hop/jam/1` and `hop/jam/2`
//! links get a window of [`MAX_QUEUE`] tracks around the current one, `hop/jam/3` links get
//! [`Frame::Applied`] after each change and the whole state, in parts when
//! long, on joining or asking ([`Frame::Resync`]).

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::Arc;
use std::time::Duration;

use bytes::Bytes;
use hop_proto::jam::{
    ALPN, ALPN_V2, ALPN_V3, ChatLine, Command, Control, ControlMode, Frame, JamState,
    MAX_CHAT_CHARS, MAX_CHAT_HISTORY, MAX_FRAME, MAX_MEMBERS, MAX_QUEUE, MAX_QUEUE_V2, NewTrack,
    Refusal, RoomId, SyncAssembler, Token, Welcome, room_title_ok,
};
use hop_proto::{PublicKey, now_ms};
use iroh::EndpointAddr;
use iroh::endpoint::{ConnectOptions, Connection, RecvStream, SendStream};
use tokio::sync::mpsc;
use tokio_util::sync::CancellationToken;

use crate::NetEvent;
use crate::shared::{Shared, lock};

/// A join that nobody answered (as opposed to one refused because the room ended).
const JAM_UNREACHABLE: &str = "couldn't reach this Jam. Try again in a moment";
/// The join handshake (stream, Join, first answer) is given this long.
const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
/// Members ping the host this often (clock offset and liveness).
const PING_EVERY: Duration = Duration::from_secs(2);
/// No frame from the host for this long: the host is gone.
const HOST_SILENCE: Duration = Duration::from_secs(10);
/// No frame from a member for this long: the member is gone.
const MEMBER_SILENCE: Duration = Duration::from_secs(15);
/// A frame write that takes longer than this drops the link.
const WRITE_TIMEOUT: Duration = Duration::from_secs(10);
/// Frames waiting to be written on one link; a link that falls this far behind is dropped.
/// (A whole 5,000-track state is 26 frames.)
const LINK_QUEUE: usize = 128;
/// After losing the host without a `Leave`, try it again this many times before taking over.
const HOST_RETRIES: u32 = 3;
const RETRY_GAP: Duration = Duration::from_millis(1500);
/// How long to keep trying a successor before skipping it.
const SUCCESSOR_PATIENCE: Duration = Duration::from_secs(15);
/// Redirects followed per join attempt.
const MAX_REDIRECTS: usize = 2;
/// Clock samples kept; the one with the shortest round trip wins.
const CLOCK_SAMPLES: usize = 8;
/// Candidates dialled at once when the invite's host does not answer.
const MAX_PARALLEL_DIALS: usize = 12;
/// Hosting: how often to look for another host of the room among the people
/// seen in it, and the longest wait before asking the same person again.
const PROBE_EVERY: Duration = Duration::from_secs(5);
const PROBE_MAX_GAP: Duration = Duration::from_secs(30);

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
}

/// The track a command is about, before it is applied (it may be gone after).
fn title_before(cmd: &Command, s: &JamState) -> Option<String> {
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
fn title_after(cmd: &Command, s: &JamState) -> Option<String> {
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
    /// Negotiated `hop/jam/2` or `hop/jam/3`: the peer understands [`Frame::Control`].
    v2: bool,
    /// Negotiated `hop/jam/3`: the peer understands [`Frame::Applied`], the
    /// long-queue frames, Clear and Shuffle.
    v3: bool,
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

struct Room {
    room: RoomId,
    token: Token,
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
    /// Everyone seen in this room but me, kept across hand-overs: whom a host
    /// asks whether the room has another host (a split).
    known: HashSet<PublicKey>,
    /// Reconnecting: successors given up on (they didn't answer).
    skipped: HashSet<PublicKey>,
}

#[derive(Default)]
pub(crate) struct Jams {
    room: std::sync::Mutex<Option<Room>>,
    joining: std::sync::atomic::AtomicBool,
    /// Tests: peers the network to is "gone" ([`Shared::jam_test_cut`]).
    cut: std::sync::Mutex<HashSet<PublicKey>>,
}

/// How a Welcome becomes my room.
#[derive(Clone, Copy)]
enum Install {
    /// A room I wasn't in.
    New,
    /// Reconnecting to this room (its host changed or blipped).
    Reconnect(RoomId),
    /// Hosting this room, moving to its other host (a merge).
    Merge(RoomId),
}

impl Room {
    /// Reconnecting: the member that hosts next, by join order, skipping those
    /// given up on; me when nobody is left before me.
    fn successor(&self, me: PublicKey) -> PublicKey {
        self.members
            .iter()
            .find(|m| !self.skipped.contains(m))
            .copied()
            .unwrap_or(me)
    }

    /// Hosts from now on, with the state everyone already holds. `lost`: the
    /// host stopped answering (see `took_over`).
    fn take_over(&mut self, me: PublicKey, lost: bool) {
        self.state.at_ms = self.state.at_ms.saturating_sub(self.offset_ms);
        self.offset_ms = 0;
        self.samples.clear();
        self.host = me;
        self.members = vec![me];
        self.role = Role::Host {
            links: HashMap::new(),
        };
        self.took_over = lost;
        self.skipped.clear();
    }

    /// Reconnecting or merging: the room as the host in `w` has it (on a link
    /// with `v2` or not). My chat log stays, with the lines I missed added.
    fn install_from(&mut self, net: &Shared, w: Welcome, v2: bool) {
        self.host = PublicKey(w.host);
        self.members = w.members.into_iter().map(PublicKey).collect();
        self.saw(net.me, self.members.clone());
        self.skipped.clear();
        self.state = w.state;
        self.sync = SyncAssembler::default();
        self.resyncing = false;
        self.title = w.title;
        for line in w.chat {
            if !self
                .chat
                .iter()
                .any(|l| l.from == line.from && l.ts == line.ts && l.text == line.text)
            {
                self.push_chat(line.clone());
                net.jam_emit(JamEvent::Chat(line));
            }
        }
        self.offset_ms = 0;
        self.samples.clear();
        // A 0.6 host lets everyone control; a newer one says what it keeps.
        if !v2 {
            self.control = Control::default();
        }
    }

    /// Remembers who is in the room.
    fn saw(&mut self, me: PublicKey, people: impl IntoIterator<Item = PublicKey>) {
        self.known.extend(people.into_iter().filter(|p| *p != me));
    }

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
    /// `hop/jam/3` links get the command, older links the (window of the) state.
    fn broadcast_change(&self, cmd: &Command, by: PublicKey, at_ms: i64) {
        let Role::Host { links } = &self.role else {
            return;
        };
        let encode = |f: Frame| f.encode().ok().map(Bytes::from);
        let v1 = links
            .values()
            .any(|l| !l.v3)
            .then(|| encode(Frame::State(self.state.window())))
            .flatten();
        let v2 = links
            .values()
            .any(|l| l.v3)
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
            let Some(wire) = (if link.v3 { &v2 } else { &v1 }) else {
                tracing::warn!("jam: change too large to send");
                continue;
            };
            if link.tx.try_send(wire.clone()).is_err() {
                tracing::debug!(?peer, "jam: member link backed up; dropping it");
                link.cancel.cancel();
            }
        }
    }

    /// Hosting: the whole state to one member (before `hop/jam/3`, its window).
    fn send_state(&self, to: &Link) -> Result<(), String> {
        if to.v3 {
            self.state
                .sync_frames()
                .iter()
                .try_for_each(|f| send_on(to, f))
        } else {
            send_on(to, &Frame::State(self.state.window()))
        }
    }

    /// Hosting, about to leave a long queue behind: a 0.6 or 0.7.0 successor would only
    /// hold its window of it, so a 0.8 member goes first in the member list
    /// (`Presence`, which every phone follows to hand over).
    fn prefer_v2_successor(&mut self) {
        let Role::Host { links } = &self.role else {
            return;
        };
        if self.state.queue.len() <= MAX_QUEUE {
            return;
        }
        let is_v2 = |m: &PublicKey| links.get(m).is_some_and(|l| l.v3);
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

async fn read_frame(recv: &mut RecvStream) -> Result<Frame, String> {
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

async fn write_frame(send: &mut SendStream, frame: &Frame) -> Result<(), String> {
    let wire = frame.encode().map_err(|e| e.to_string())?;
    tokio::time::timeout(WRITE_TIMEOUT, send.write_all(&wire))
        .await
        .map_err(|_| "write timed out".to_string())?
        .map_err(|e| e.to_string())
}

/// Writes queued frames until the queue closes (then finishes the stream politely and closes
/// the connection) or the link is cancelled.
async fn writer(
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
struct Joined {
    w: Welcome,
    conn: Connection,
    send: SendStream,
    recv: RecvStream,
    /// The link negotiated `hop/jam/2` or newer.
    v2: bool,
    /// The link negotiated `hop/jam/3`.
    v3: bool,
}

/// What a join attempt came to.
enum Answer {
    Welcome(Box<Joined>),
    Redirect(PublicKey),
    Refused(Refusal),
    Failed(String),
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
        lock(&self.jams.room).as_ref().map(|r| r.snapshot(self.me))
    }

    pub(crate) fn jam_chat_log(&self) -> Vec<ChatLine> {
        lock(&self.jams.room)
            .as_ref()
            .map(|r| r.chat.iter().cloned().collect())
            .unwrap_or_default()
    }

    /// Opens a room hosted here.
    pub(crate) fn jam_host(
        self: &Arc<Self>,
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
        if slot.is_some() || self.jams.joining.load(std::sync::atomic::Ordering::Relaxed) {
            return Err("already in a Jam".into());
        }
        let r = Room {
            room,
            token,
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
            known: HashSet::new(),
            skipped: HashSet::new(),
        };
        let snap = r.snapshot(self.me);
        self.watch_room(&r);
        *slot = Some(r);
        Ok(snap)
    }

    /// Applies (hosting) or sends (member) a command.
    pub(crate) fn jam_command(&self, cmd: Command) -> Result<(), String> {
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
            // A 0.6 or 0.7.0 host can't read Clear (it would drop the link).
            Role::Member { link } if !link.v3 && cmd == Command::Clear => {
                Err("the host's Hop is too old to clear the queue".into())
            }
            // Nor Shuffle: the same order as moves, one track at a time into place after
            // the current one.
            Role::Member { link } if !link.v3 && matches!(cmd, Command::Shuffle { .. }) => {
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
        let (room, token) = {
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
            (r.room, r.token)
        };
        let me = self.clone();
        self.rt
            .spawn(async move { me.rejoin_new_host(room, token, to).await });
        Ok(())
    }

    /// After making `to` host: knocks until it hosts (it may take a moment to
    /// notice), then falls back to the usual search for whoever hosts.
    async fn rejoin_new_host(self: Arc<Self>, room: RoomId, token: Token, to: PublicKey) {
        let avoid = HashSet::from([self.me]);
        let deadline = tokio::time::Instant::now() + SUCCESSOR_PATIENCE;
        while tokio::time::Instant::now() < deadline {
            if !self.still_reconnecting(room) {
                return;
            }
            if let Answer::Welcome(j) = self.knock_following(to, room, token, &avoid).await
                && self
                    .install_member(*j, token, Install::Reconnect(room))
                    .is_ok()
            {
                return;
            }
            tokio::time::sleep(RETRY_GAP).await;
        }
        self.find_successor(room, token, HashSet::from([to]), true)
            .await;
    }

    /// Leaves the room. A host hands it to the next member, or with `end` (or
    /// alone) ends it for everyone.
    pub(crate) fn jam_leave(&self, end: bool) {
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
        let v3 = conn.alpn() == ALPN_V3;
        let v2 = v3 || conn.alpn() == ALPN_V2;
        let remote = PublicKey(*conn.remote_id().as_bytes());
        if self.is_cut(remote) {
            conn.close(1u32.into(), b"cut");
            return;
        }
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
        let (room, token) = match first {
            Frame::Join { room, token } => (room, token),
            Frame::Probe { room, token } if v3 => {
                let answer = self.probe_answer(room, token);
                let _ = write_frame(&mut send, &answer).await;
                let _ = send.finish();
                let _ = tokio::time::timeout(Duration::from_secs(2), send.stopped()).await;
                conn.close(0u32.into(), b"answered");
                return;
            }
            _ => {
                conn.close(1u32.into(), b"expected join");
                return;
            }
        };
        // Decide under the lock, answer outside it.
        enum Verdict {
            Answer(Frame),
            Admit(mpsc::Receiver<Bytes>, CancellationToken, u64),
        }
        let verdict = {
            let mut slot = lock(&self.jams.room);
            // Looking for the new host and someone is looking for me: if I'm next
            // (as far as I know), I host from now on rather than keep them waiting.
            let mut redirect = None;
            if let Some(r) = slot.as_mut()
                && r.room == room
                && r.token == token
                && matches!(r.role, Role::Reconnecting)
            {
                let next = r.successor(self.me);
                if next == self.me {
                    tracing::debug!(peer = ?remote, "jam: asked to host; now hosting");
                    r.take_over(self.me, true);
                } else if next != remote {
                    redirect = Some(next);
                }
            }
            match (slot.as_mut(), redirect) {
                (_, Some(next)) => Verdict::Answer(Frame::Redirect { host: next.0 }),
                (Some(r), None) if r.room == room => match &mut r.role {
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
                                    v3,
                                },
                            ) {
                                old.cancel.cancel();
                            }
                            if !r.members.contains(&remote) {
                                r.members.push(remote);
                            }
                            r.saw(self.me, [remote]);
                            // Someone came to me: I host this room for real now.
                            r.took_over = false;
                            let welcome = Frame::Welcome(r.welcome());
                            let control = Frame::Control(r.control.clone());
                            let presence = r.presence();
                            // The newcomer gets the Welcome first (and from hop/jam/2 on the
                            // control setting), everyone else the new list.
                            // A queue too long for the Welcome follows in parts (hop/jam/3).
                            let rest = v3 && r.state.queue.len() > MAX_QUEUE;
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
                // Tests: the network to them is "gone"; they fall silent.
                Ok(Ok(_)) if self.is_cut(remote) => continue,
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
            let v3 =
                matches!(&r.role, Role::Host { links } if links.get(&remote).is_some_and(|l| l.v3));
            match frame {
                Frame::Command(mut cmd) => {
                    // A member before hop/jam/3 sees a window: its indices start there.
                    if let Command::Move { to, .. } = &mut cmd
                        && !v3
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
                        && l.v3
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
                Frame::Leave => {
                    // Gone for good: no need to look for them in another host's room.
                    r.known.remove(&remote);
                    return;
                }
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

    /// Opens the newest `hop/jam/*` both phones speak to `peer` and sends the
    /// first frame `first` makes for it (told whether the link is `hop/jam/3`).
    /// Returns the link and the first answer.
    async fn ask(
        &self,
        peer: PublicKey,
        first: impl FnOnce(bool) -> Frame,
    ) -> Result<(Connection, SendStream, RecvStream, Frame), String> {
        if self.is_cut(peer) {
            return Err("cut".into());
        }
        let id = iroh::PublicKey::from_bytes(peer.as_bytes()).map_err(|_| "bad peer")?;
        let (alpn, older): (&[u8], Vec<Vec<u8>>) = if self.cfg.jam_v1_only {
            (ALPN, vec![])
        } else if self.cfg.jam_v2_only {
            (ALPN_V2, vec![ALPN.to_vec()])
        } else {
            (ALPN_V3, vec![ALPN_V2.to_vec(), ALPN.to_vec()])
        };
        let dial = async {
            let opts = ConnectOptions::new().with_additional_alpns(older);
            match self
                .endpoint
                .connect_with_opts(EndpointAddr::new(id), alpn, opts)
                .await
            {
                Ok(c) => c.await.map_err(|e| e.to_string()),
                Err(e) => Err(e.to_string()),
            }
        };
        let conn = tokio::time::timeout(self.cfg.dial_timeout, dial)
            .await
            .map_err(|_| "dial timed out".to_string())??;
        let v3 = conn.alpn() == ALPN_V3;
        let (mut send, mut recv) = tokio::time::timeout(HANDSHAKE_TIMEOUT, conn.open_bi())
            .await
            .map_err(|_| "no stream".to_string())?
            .map_err(|e| e.to_string())?;
        write_frame(&mut send, &first(v3)).await?;
        let answer = tokio::time::timeout(HANDSHAKE_TIMEOUT, read_frame(&mut recv))
            .await
            .map_err(|_| "no answer".to_string())??;
        Ok((conn, send, recv, answer))
    }

    /// Asks `peer` to join.
    async fn knock(&self, peer: PublicKey, room: RoomId, token: Token) -> Answer {
        let answer = self.ask(peer, |_| Frame::Join { room, token }).await;
        match answer {
            Ok((conn, send, recv, Frame::Welcome(w))) if w.room == room => {
                let v3 = conn.alpn() == ALPN_V3;
                let v2 = v3 || conn.alpn() == ALPN_V2;
                Answer::Welcome(Box::new(Joined {
                    w,
                    conn,
                    send,
                    recv,
                    v2,
                    v3,
                }))
            }
            Ok((conn, _, _, f)) => {
                conn.close(0u32.into(), b"thanks");
                match f {
                    Frame::Redirect { host } => Answer::Redirect(PublicKey(host)),
                    Frame::Refused { reason } => Answer::Refused(reason),
                    _ => Answer::Failed("unexpected answer".into()),
                }
            }
            Err(e) => Answer::Failed(e),
        }
    }

    /// Knocks on `peer`, following redirects (never back to anyone in `avoid`).
    async fn knock_following(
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
        let invite_host = candidates.first().copied();
        let res = self.clone().find_room(room, token, candidates).await;
        let out = match res {
            Ok(j) => self.install_member(*j, token, Install::New),
            Err(e) => Err(e),
        };
        // The invite's host is where a split room is most likely to go on.
        if out.is_ok()
            && let Some(h) = invite_host
            && let Some(r) = lock(&self.jams.room).as_mut()
        {
            r.saw(self.me, [h]);
        }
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
                Answer::Redirect(_) => {}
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

    /// Becomes (or, reconnecting or merging, stays) a member of the room in `w`.
    fn install_member(
        self: &Arc<Self>,
        joined: Joined,
        token: Token,
        how: Install,
    ) -> Result<JamSnapshot, String> {
        let Joined {
            w,
            conn,
            send,
            recv,
            v2,
            v3,
        } = joined;
        let host = PublicKey(w.host);
        let (tx, rx) = mpsc::channel(LINK_QUEUE);
        let mut slot = lock(&self.jams.room);
        let cancel;
        let id = self
            .next_conn_id
            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        match (slot.as_mut(), how) {
            (None, Install::New) => {
                let room_cancel = self.cancel.child_token();
                cancel = room_cancel.child_token();
                let next_chat_id = w.chat.iter().map(|c| c.id + 1).max().unwrap_or(1);
                *slot = Some(Room {
                    room: w.room,
                    token,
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
                            v3,
                        },
                    },
                    // A hop/jam/2 host says otherwise right after the Welcome.
                    control: Control::default(),
                    offset_ms: 0,
                    samples: VecDeque::new(),
                    cancel: room_cancel,
                    took_over: false,
                    known: HashSet::new(),
                    skipped: HashSet::new(),
                });
                if let Some(r) = slot.as_mut() {
                    r.saw(self.me, r.members.clone());
                    self.watch_room(r);
                }
            }
            // A new host while looking for one (not after taking over meanwhile), or the
            // other host of my room while hosting it.
            (Some(r), Install::Reconnect(room))
                if r.room == room && matches!(r.role, Role::Reconnecting) =>
            {
                cancel = r.cancel.child_token();
                r.install_from(self, w, v2);
                r.role = Role::Member {
                    link: Link {
                        tx,
                        cancel: cancel.clone(),
                        id,
                        v2,
                        v3,
                    },
                };
            }
            (Some(r), Install::Merge(room))
                if r.room == room && matches!(r.role, Role::Host { .. }) =>
            {
                cancel = r.cancel.child_token();
                r.install_from(self, w, v2);
                r.took_over = false;
                // Dropping my links closes them once what's queued (Leave) is written.
                r.role = Role::Member {
                    link: Link {
                        tx,
                        cancel: cancel.clone(),
                        id,
                        v2,
                        v3,
                    },
                };
            }
            (Some(r), Install::Reconnect(room) | Install::Merge(room)) if r.room == room => {
                conn.close(0u32.into(), b"bye");
                return Err("not looking for a host any more".into());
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
        let me = self.clone();
        tokio::spawn(async move {
            loop {
                let f = tokio::select! {
                    _ = reader_cancel.cancelled() => return,
                    f = read_frame(&mut recv) => f,
                };
                match f {
                    // Tests: the network to the host is "gone"; it falls silent.
                    Ok(_) if me.is_cut(host) => {}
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
                        && !self.is_cut(host)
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
                r.saw(self.me, r.members.clone());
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
        let (room, token) = {
            let mut slot = lock(&self.jams.room);
            let Some(r) = slot.as_mut() else {
                return;
            };
            if !matches!(&r.role, Role::Member { link } if link.id == id) {
                return;
            }
            r.role = Role::Reconnecting;
            r.members.retain(|m| *m != old);
            r.skipped = HashSet::from([old]);
            if graceful {
                // It left (or moved to another host, which will say so in its Presence).
                r.known.remove(&old);
            }
            self.jam_changed(r);
            (r.room, r.token)
        };
        if !graceful {
            // A blip, not a departure? The host may still be there.
            for _ in 0..HOST_RETRIES {
                if let Answer::Welcome(j) = self.knock(old, room, token).await {
                    // (Unless I host by now: then the two of us merge.)
                    let _ = self.install_member(*j, token, Install::Reconnect(room));
                    return;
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
        loop {
            let successor = {
                let mut slot = lock(&self.jams.room);
                let Some(r) = slot.as_mut() else {
                    return;
                };
                if r.room != room || !matches!(r.role, Role::Reconnecting) {
                    return;
                }
                r.skipped.extend(skipped.iter().copied());
                skipped.clone_from(&r.skipped);
                let next = r.successor(self.me);
                if next != self.me {
                    next
                } else {
                    // My turn: everyone else will find me.
                    r.take_over(self.me, lost);
                    tracing::debug!("jam: now hosting");
                    self.jam_changed(r);
                    return;
                }
            };
            let deadline = tokio::time::Instant::now() + SUCCESSOR_PATIENCE;
            while tokio::time::Instant::now() < deadline {
                if !self.still_reconnecting(room) {
                    return;
                }
                match self.knock_following(successor, room, token, &skipped).await {
                    Answer::Welcome(j) => {
                        if self
                            .install_member(*j, token, Install::Reconnect(room))
                            .is_ok()
                        {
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
                let mut slot = lock(&self.jams.room);
                if let Some(r) = slot.as_mut()
                    && r.room == room
                {
                    r.skipped.insert(successor);
                }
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

    // ------------------------------------------------------------- splits

    /// Does this phone look for other hosts of its room and merge (0.8)?
    fn merges(&self) -> bool {
        !self.cfg.jam_v1_only && !self.cfg.jam_v2_only
    }

    fn is_cut(&self, peer: PublicKey) -> bool {
        lock(&self.jams.cut).contains(&peer)
    }

    pub(crate) fn jam_test_cut(&self, peers: Vec<PublicKey>) {
        *lock(&self.jams.cut) = peers.into_iter().collect();
    }

    /// The answer to a [`Frame::Probe`]: who hosts `room` as far as I know.
    fn probe_answer(&self, room: RoomId, token: Token) -> Frame {
        let slot = lock(&self.jams.room);
        match slot.as_ref() {
            Some(r) if r.room == room && r.token != token => Frame::Refused {
                reason: Refusal::BadToken,
            },
            Some(r) if r.room == room => match r.role {
                Role::Host { .. } => Frame::Redirect { host: self.me.0 },
                Role::Member { .. } => Frame::Redirect { host: r.host.0 },
                // Ask again when I know.
                Role::Reconnecting => Frame::Refused {
                    reason: Refusal::NoRoom,
                },
            },
            _ => Frame::Refused {
                reason: Refusal::NoRoom,
            },
        }
    }

    /// Starts looking, while hosting `r`, for another host of the same room
    /// among everyone seen in it, until the room is left.
    fn watch_room(self: &Arc<Self>, r: &Room) {
        if !self.merges() {
            return;
        }
        let me = self.clone();
        let (room, token, cancel) = (r.room, r.token, r.cancel.clone());
        self.rt.spawn(async move {
            // When to ask each one next, and the gap after that.
            let mut next: HashMap<PublicKey, (tokio::time::Instant, Duration)> = HashMap::new();
            loop {
                tokio::select! {
                    _ = cancel.cancelled() => return,
                    _ = tokio::time::sleep(PROBE_EVERY) => {}
                }
                let now = tokio::time::Instant::now();
                let ask: Vec<PublicKey> = {
                    let slot = lock(&me.jams.room);
                    let Some(r) = slot.as_ref().filter(|r| r.room == room) else {
                        continue;
                    };
                    let Role::Host { links } = &r.role else {
                        continue;
                    };
                    r.known
                        .iter()
                        .filter(|p| !links.contains_key(p))
                        .filter(|p| next.get(p).is_none_or(|(at, _)| *at <= now))
                        .copied()
                        .collect()
                };
                if ask.is_empty() {
                    continue;
                }
                let mut probes = tokio::task::JoinSet::new();
                for peer in ask {
                    let me = me.clone();
                    probes.spawn(async move { (peer, me.find_host(peer, room, token).await) });
                }
                let mut found = Vec::new();
                while let Some(done) = probes.join_next().await {
                    let Ok((peer, host)) = done else { continue };
                    let gap = next
                        .get(&peer)
                        .map_or(PROBE_EVERY, |(_, g)| (*g * 2).min(PROBE_MAX_GAP));
                    next.insert(peer, (tokio::time::Instant::now() + gap, gap));
                    if let Some(h) = host {
                        found.push(h);
                    }
                }
                // One merge per round; anything else found is closed.
                let mut merged = false;
                for h in found {
                    match h {
                        Found::Old(j) if !merged => {
                            merged = me.merge_into(*j, room, token).await;
                        }
                        Found::Old(j) => j.conn.close(0u32.into(), b"bye"),
                        // The lower key moves; a higher one waits for the other to come.
                        Found::Host(x) if !merged && x.0 > me.me.0 => {
                            if let Answer::Welcome(j) = me.knock(x, room, token).await {
                                merged = me.merge_into(*j, room, token).await;
                            }
                        }
                        Found::Host(_) => {}
                    }
                }
            }
        });
    }

    /// Hosting: who hosts my room as far as `peer` knows, when it isn't me.
    /// A 0.6 or 0.7.0 phone can't be asked without joining: its host (it may be
    /// one) admits me, and since it never merges, I move to it.
    async fn find_host(&self, mut peer: PublicKey, room: RoomId, token: Token) -> Option<Found> {
        let mut seen = HashSet::new();
        for _ in 0..=MAX_REDIRECTS {
            seen.insert(peer);
            let answer = self
                .ask(peer, |v3| {
                    if v3 {
                        Frame::Probe { room, token }
                    } else {
                        Frame::Join { room, token }
                    }
                })
                .await;
            let (conn, send, recv, f) = answer.ok()?;
            let v3 = conn.alpn() == ALPN_V3;
            match f {
                Frame::Welcome(w) if w.room == room && !v3 && w.host != self.me.0 => {
                    let v2 = conn.alpn() == ALPN_V2;
                    return Some(Found::Old(Box::new(Joined {
                        w,
                        conn,
                        send,
                        recv,
                        v2,
                        v3,
                    })));
                }
                Frame::Redirect { host } if v3 && host == peer.0 => {
                    conn.close(0u32.into(), b"thanks");
                    return Some(Found::Host(peer));
                }
                Frame::Redirect { host } => {
                    conn.close(0u32.into(), b"thanks");
                    let host = PublicKey(host);
                    if host == self.me || seen.contains(&host) {
                        return None;
                    }
                    peer = host;
                }
                _ => {
                    conn.close(0u32.into(), b"thanks");
                    return None;
                }
            }
        }
        None
    }

    /// Hosting: moves me and my members to `j`, the other host of my room, and
    /// adds the tracks only I had. Whether it did.
    async fn merge_into(self: &Arc<Self>, j: Joined, room: RoomId, token: Token) -> bool {
        let to = PublicKey(j.w.host);
        let extra: Vec<NewTrack> = {
            let mut slot = lock(&self.jams.room);
            let Some(r) = slot.as_mut().filter(|r| r.room == room) else {
                j.conn.close(0u32.into(), b"bye");
                return false;
            };
            let Role::Host { links } = &r.role else {
                j.conn.close(0u32.into(), b"bye");
                return false;
            };
            let theirs: HashSet<[u8; 32]> = j.w.members.iter().copied().collect();
            let joining = r.members.iter().filter(|m| !theirs.contains(&m.0)).count();
            if theirs.len() + joining > MAX_MEMBERS {
                tracing::debug!("jam: another host of this room, but together we're too many");
                j.conn.close(0u32.into(), b"bye");
                return false;
            }
            tracing::debug!(host = ?to, "jam: another host of this room; moving there");
            // A Welcome holds at most MAX_QUEUE tracks: with that many it may be a window,
            // and what's missing from it isn't known.
            let extra = if j.w.state.queue.len() < MAX_QUEUE {
                let have: HashSet<&str> =
                    j.w.state.queue.iter().map(|t| t.video.as_str()).collect();
                let mut seen = HashSet::new();
                r.state
                    .queue
                    .iter()
                    .filter(|t| !have.contains(t.video.as_str()) && seen.insert(t.video.as_str()))
                    .map(|t| NewTrack {
                        video: t.video.clone(),
                        title: t.title.clone(),
                        artist: t.artist.clone(),
                        duration_ms: t.duration_ms,
                    })
                    .collect()
            } else {
                Vec::new()
            };
            // Everyone here follows me there: `to` first in the list, then I leave
            // (as "make host" does; every version follows it).
            let mut list = vec![to];
            list.extend(
                r.members
                    .iter()
                    .copied()
                    .filter(|m| *m != to && *m != self.me),
            );
            list.truncate(MAX_MEMBERS);
            let presence = Frame::Presence {
                members: list.iter().map(|m| m.0).collect(),
            };
            if !links.is_empty() {
                r.broadcast(&presence);
                r.broadcast(&Frame::Leave);
            }
            extra
        };
        if self.install_member(j, token, Install::Merge(room)).is_err() {
            return false;
        }
        if !extra.is_empty() {
            let slot = lock(&self.jams.room);
            if let Some(Room {
                role: Role::Member { link },
                ..
            }) = slot.as_ref()
            {
                for tracks in extra.chunks(MAX_QUEUE) {
                    let _ = send_on(
                        link,
                        &Frame::Command(Command::Add {
                            tracks: tracks.to_vec(),
                            next: false,
                        }),
                    );
                }
            }
        }
        true
    }

    fn still_reconnecting(&self, room: RoomId) -> bool {
        lock(&self.jams.room)
            .as_ref()
            .is_some_and(|r| r.room == room && matches!(r.role, Role::Reconnecting))
    }
}

/// Another host of my room.
enum Found {
    /// A 0.8 host.
    Host(PublicKey),
    /// A 0.6 or 0.7.0 host, which admitted me.
    Old(Box<Joined>),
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
