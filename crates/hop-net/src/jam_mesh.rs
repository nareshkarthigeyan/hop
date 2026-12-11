//! Hostless Jam rooms (0.9) over `hop/jam/3`: every member links to every
//! other member, and everyone holds the room's signed events
//! ([`hop_proto::jam_room`]).
//!
//! ```text
//!   A ──── B        every link: Hello/Hi (with the events each holds), then the
//!   │ ╲  ╱ │        events the other lacks; afterwards every new event and chat
//!   │  ╳   │        line is sent to every link (and passed on once by whoever
//!   │ ╱  ╲ │        hears it first), Ping/Pong for liveness and the room clock.
//!   C ──── D
//! ```
//!
//! No phone carries the room: a phone leaving or dropping out takes nothing
//! with it. Presence is in the log too. A member not heard from for
//! [`GONE_AFTER`] (the earliest-joined present member first, then the others a
//! few seconds apart) is marked `Gone`; it joins again when it is back. Every
//! phone works out the same host from the same events, so there is no
//! takeover race and nothing to split.
//!
//! Events also go to my feed, sealed with the room key (the app layer posts
//! [`JamEvent::Relay`]), so the pub carries them like group messages: a phone
//! that was away, or joins late, catches up from any member or the relay.
//!
//! **0.8 phones.** They speak `hop/jam/2` (0.7/0.8) or `hop/jam/1` (0.6) and
//! expect one host. A 0.9 member they reach answers as their host and acts as
//! a *bridge*: their commands become `Bridged` events (checked against the
//! control policy like anyone's), and they get the room's state after every
//! change. When a bridge leaves, it lists another 0.9 member first so they
//! move to it. A 0.9 phone joining a room hosted by a 0.8 phone follows it as
//! a 0.8 member would ([`crate::jam`]); if that host goes, the 0.9 phone that
//! would take over turns the room into a 0.9 room instead.

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::Arc;
use std::time::{Duration, Instant};

use bytes::Bytes;
use hop_proto::jam::{
    ALPN, ALPN_V2, ChatLine, Command, Control, ControlMode, Frame, JamState, MAX_CHAT_CHARS,
    MAX_CHAT_HISTORY, MAX_FRAME, MAX_MEMBERS, MAX_QUEUE, Refusal, RoomId, Token, Track, Welcome,
    room_title_ok,
};
use hop_proto::jam_room::{
    ALPN_V3, Action, BridgedAct, ChatBody3, Event, Frame3, Inserted, Key, MAX_CHAT_IN_HI,
    MAX_EVENT_BYTES, Refusal3, RoomKind, RoomLog, SeedHead, SignedChat, join_proof,
};
use hop_proto::{Identity, PublicKey, now_ms};
use iroh::EndpointAddr;
use iroh::endpoint::{ConnectOptions, Connection, RecvStream, SendStream};
use tokio::sync::mpsc;
use tokio_util::sync::CancellationToken;

use crate::jam::{
    Answer, CLOCK_SAMPLES, HANDSHAKE_TIMEOUT, JAM_PRIVATE, JAM_UNREACHABLE, JamEndReason, JamEvent,
    JamSnapshot, Joined, MAX_PARALLEL_DIALS, MEMBER_SILENCE, WRITE_TIMEOUT, read_frame,
    title_after, title_before, write_frame, writer,
};
use crate::shared::{Shared, lock};

/// A link with no frame for this long is dropped.
const LINK_SILENCE: Duration = Duration::from_secs(15);
/// Pings on every link this often (liveness; the host's answers set the room clock).
const PING_EVERY: Duration = Duration::from_secs(2);
/// A present member not heard from (directly or through anyone's events) for
/// this long is marked `Gone`...
pub(crate) const GONE_AFTER: Duration = Duration::from_secs(20);
/// ...by the earliest-joined present member first, the next this much later, and so on.
const GONE_STAGGER: Duration = Duration::from_secs(3);
/// The phone with the lower key dials; the other dials too if no link came after this.
const DIAL_WAIT: Duration = Duration::from_secs(4);
/// My events go to my feed at most this long after I make them.
const RELAY_FLUSH: Duration = Duration::from_millis(1500);
/// "This track ended": the host says so at once, anyone else after this (plus a
/// little per place in the room), unless someone already did.
const ENDED_DELAY: Duration = Duration::from_millis(1500);
/// A song whose end no player reported ends this long after the room's
/// timeline passed it: a player a few seconds behind the room still plays it out.
const OVERRUN_GRACE_MS: u64 = 5_000;
/// Joining again after being marked gone, at most this often.
const REJOIN_GAP: Duration = Duration::from_secs(5);
/// Chat lines kept (for the app's log and for joiners).
const CHAT_KEEP: usize = 160;
/// Frames waiting on one link.
const LINK_QUEUE: usize = 256;
/// The maintenance tick.
const TICK: Duration = Duration::from_millis(400);
/// Encoded size budget for the tracks of one event.
const TRACKS_PER_EVENT_BYTES: usize = MAX_EVENT_BYTES - 1024;

struct MLink {
    tx: mpsc::Sender<Bytes>,
    cancel: CancellationToken,
    id: u64,
    /// Who dialed: of two links to the same peer, both keep the one the lower key dialed.
    dialer: Key,
}

/// A 0.8 (or 0.6) phone linked to me over `hop/jam/2` (`hop/jam/1`), for which I bridge.
struct LLink {
    tx: mpsc::Sender<Bytes>,
    cancel: CancellationToken,
    id: u64,
    v2: bool,
}

pub(crate) struct Mesh {
    pub(crate) room: RoomId,
    token: Token,
    me: Identity,
    my: Key,
    log: RoomLog,
    links: HashMap<Key, MLink>,
    dialing: HashSet<Key>,
    retry: HashMap<Key, (Instant, Duration)>,
    legacy: HashMap<Key, LLink>,
    /// `rev` of what 0.8 phones were last sent (they ignore states that aren't newer).
    legacy_rev: u64,
    legacy_control: Option<Control>,
    legacy_members: Vec<Key>,
    /// When each member was last heard from (frames, or events they wrote).
    heard: HashMap<Key, Instant>,
    /// When I first saw each member present.
    seen_present: HashMap<Key, Instant>,
    gone_said: HashMap<Key, Instant>,
    chat: VecDeque<SignedChat>,
    chat_ids: HashSet<u64>,
    /// Room clock minus mine.
    offset_ms: i64,
    samples: VecDeque<(i64, i64)>,
    last_ping: Instant,
    /// My events not yet in my feed.
    relay_out: Vec<Event>,
    relay_since: Option<Instant>,
    cancel: CancellationToken,
    /// What the app was last told, and the revision it carried.
    last_snap: Option<JamSnapshot>,
    rev_out: u64,
    last_rejoin: Option<Instant>,
    ended_due: Option<(u32, Instant)>,
    started: Instant,
    left: bool,
    /// #130: people I invited while the room is private: I let them in.
    invited: HashSet<Key>,
}

/// The 0.9 room I am in, taken out of a network that is going away (an
/// in-process restart) to carry on in the next one: no `Leave`, no `Bye`;
/// the other members see a link drop and come back.
pub struct JamCarry {
    pub room: RoomId,
    token: Token,
    log: RoomLog,
    chat: VecDeque<SignedChat>,
    offset_ms: i64,
    /// My events not yet in my feed.
    relay_out: Vec<Event>,
}

impl JamCarry {
    /// My events of the room not yet in my feed.
    pub fn pending(&self) -> &[Event] {
        &self.relay_out
    }
}

/// A `hop/jam/3` link that answered `Hi`, with the events it sent after it.
pub(crate) struct Linked3 {
    conn: Connection,
    send: SendStream,
    recv: RecvStream,
    peer: Key,
    events: Vec<Event>,
    chat: Vec<SignedChat>,
    /// Ids the peer holds (to send it what it lacks).
    have: HashSet<u64>,
}

/// What a `hop/jam/3` (or older) knock came to.
pub(crate) enum Answer3 {
    Mesh(Box<Linked3>),
    Legacy(Answer),
    Refused(Refusal3),
    Failed(String),
}

impl Mesh {
    /// Gone without a word (tests: a phone that dies): every task of the room
    /// stops and the links drop as if the network went away.
    pub(crate) fn vanish(self) {
        for l in self.links.values() {
            l.cancel.cancel();
        }
        for l in self.legacy.values() {
            l.cancel.cancel();
        }
        self.cancel.cancel();
    }

    fn new(
        room: RoomId,
        token: Token,
        me: Identity,
        log: RoomLog,
        cancel: CancellationToken,
    ) -> Mesh {
        let my = me.public().0;
        Mesh {
            room,
            token,
            me,
            my,
            log,
            links: HashMap::new(),
            dialing: HashSet::new(),
            retry: HashMap::new(),
            legacy: HashMap::new(),
            legacy_rev: 0,
            legacy_control: None,
            legacy_members: Vec::new(),
            heard: HashMap::new(),
            seen_present: HashMap::new(),
            gone_said: HashMap::new(),
            chat: VecDeque::new(),
            chat_ids: HashSet::new(),
            offset_ms: 0,
            samples: VecDeque::new(),
            last_ping: Instant::now(),
            relay_out: Vec::new(),
            relay_since: None,
            cancel,
            last_snap: None,
            rev_out: 0,
            last_rejoin: None,
            ended_due: None,
            started: Instant::now(),
            left: false,
            invited: HashSet::new(),
        }
    }

    fn room_now(&self) -> i64 {
        now_ms().saturating_add(self.offset_ms)
    }

    fn host(&self) -> Key {
        self.log.view().host().unwrap_or(self.my)
    }

    /// `item` ended: the host says so at once; anyone else only if nobody
    /// before them (the host first, then by when they joined) has, a moment
    /// later. True if the room changed.
    fn end(&mut self, item: u32) -> bool {
        let v = self.log.view();
        if v.state.current != Some(item) || v.state.finished() {
            return false;
        }
        if self.host() == self.my {
            return self.author(Action::Cmd(Command::Ended { item })).is_ok();
        }
        let rank = v.present().iter().position(|k| *k == self.my).unwrap_or(0) as u32;
        let due = Instant::now() + ENDED_DELAY + Duration::from_millis(400) * rank;
        if self.ended_due.is_none_or(|(i, _)| i != item) {
            self.ended_due = Some((item, due));
        }
        false
    }

    fn snapshot(&self) -> JamSnapshot {
        let v = self.log.view();
        let host = v.host().unwrap_or(self.my);
        let mut state = v.state.clone();
        state.at_ms = state.at_ms.saturating_sub(self.offset_ms);
        state.rev = self.rev_out;
        let mut members: Vec<PublicKey> = v.present().into_iter().map(PublicKey).collect();
        if members.is_empty() {
            members.push(PublicKey(self.my));
        }
        let others = members.iter().any(|m| m.0 != self.my);
        JamSnapshot {
            room: self.room,
            title: v.title.clone(),
            host: PublicKey(host),
            am_host: host == self.my,
            members,
            state,
            connected: !others || !self.links.is_empty() || !self.legacy.is_empty(),
            control: v.control.clone(),
            kind: v.kind,
            modes: v.modes.clone(),
        }
    }

    fn send_frame(&self, to: &Key, f: &Frame3) {
        let Some(l) = self.links.get(to) else {
            return;
        };
        if let Ok(w) = f.encode()
            && l.tx.try_send(Bytes::from(w)).is_err()
        {
            l.cancel.cancel();
        }
    }

    /// Sends `f` on every mesh link but `except`.
    fn broadcast(&self, f: &Frame3, except: Option<&Key>) {
        let Ok(w) = f.encode() else {
            tracing::warn!("jam: frame too large to send");
            return;
        };
        let w = Bytes::from(w);
        for (k, l) in &self.links {
            if Some(k) == except {
                continue;
            }
            if l.tx.try_send(w.clone()).is_err() {
                tracing::debug!("jam: a link backed up; dropping it");
                l.cancel.cancel();
            }
        }
    }

    /// Writes my next event, sends it everywhere and queues it for my feed.
    fn author(&mut self, action: Action) -> Result<Event, String> {
        let ts = self.room_now();
        let ev = self
            .log
            .author(&self.me, ts, action)
            .map_err(|e| e.to_string())?;
        for f in Frame3::events_frames(std::slice::from_ref(&ev)) {
            self.broadcast(&f, None);
        }
        self.relay_out.push(ev.clone());
        self.relay_since.get_or_insert_with(Instant::now);
        Ok(ev)
    }

    fn chat_lines(&self) -> Vec<ChatLine> {
        self.chat.iter().map(|c| self.chat_line(c)).collect()
    }

    fn chat_line(&self, c: &SignedChat) -> ChatLine {
        ChatLine {
            id: c.body.id,
            from: c.body.from,
            text: c.body.text.clone(),
            ts: c.body.ts.saturating_sub(self.offset_ms),
        }
    }

    fn push_chat(&mut self, c: SignedChat) -> bool {
        if !self.chat_ids.insert(c.body.id) {
            return false;
        }
        self.chat.push_back(c);
        while self.chat.len() > CHAT_KEEP {
            if let Some(old) = self.chat.pop_front() {
                self.chat_ids.remove(&old.body.id);
            }
        }
        true
    }

    // ------------------------------------------------------------- bridge (0.8 phones)

    /// The room as a 0.8 phone sees it: me as its host, the state at `legacy_rev`.
    fn legacy_state(&self) -> JamState {
        let mut s = self.log.view().state.clone();
        s.rev = self.legacy_rev;
        s
    }

    /// Everyone present, me first (a 0.8 phone takes the first as its host and,
    /// when I leave, moves to the next).
    fn legacy_member_list(&self) -> Vec<Key> {
        let v = self.log.view();
        let mut out = vec![self.my];
        out.extend(v.present().into_iter().filter(|k| *k != self.my));
        out.truncate(MAX_MEMBERS);
        out
    }

    fn legacy_welcome(&self) -> Welcome {
        let skip = self.chat.len().saturating_sub(MAX_CHAT_HISTORY);
        Welcome {
            room: self.room,
            title: self.log.view().title.clone(),
            host: self.my,
            members: self.legacy_member_list(),
            state: self.legacy_state().window(),
            chat: self
                .chat
                .iter()
                .skip(skip)
                .map(|c| self.chat_line(c))
                .filter(|l| !l.text.trim().is_empty())
                .collect(),
        }
    }

    fn legacy_send(l: &LLink, f: &Frame) {
        if let Ok(w) = f.encode()
            && l.tx.try_send(Bytes::from(w)).is_err()
        {
            l.cancel.cancel();
        }
    }

    fn legacy_state_to(&self, l: &LLink) {
        let s = self.legacy_state();
        if l.v2 {
            for f in s.sync_frames() {
                Self::legacy_send(l, &f);
            }
        } else {
            Self::legacy_send(l, &Frame::State(s.window()));
        }
    }

    /// After a change: the new state (and members, control) to every 0.8 phone.
    fn push_legacy(&mut self) {
        if self.legacy.is_empty() {
            return;
        }
        self.legacy_rev += 1;
        let members = self.legacy_member_list();
        let control = self.log.view().control.clone();
        let members_changed = members != self.legacy_members;
        let control_changed = self.legacy_control.as_ref() != Some(&control);
        for l in self.legacy.values() {
            if members_changed {
                Self::legacy_send(
                    l,
                    &Frame::Presence {
                        members: members.clone(),
                    },
                );
            }
            if control_changed && l.v2 {
                Self::legacy_send(l, &Frame::Control(control.clone()));
            }
            self.legacy_state_to(l);
        }
        self.legacy_members = members;
        self.legacy_control = Some(control);
    }
}

/// `u32 BE length ‖ postcard(Frame3)`.
async fn read3(recv: &mut RecvStream) -> Result<Frame3, String> {
    let mut len = [0u8; 4];
    recv.read_exact(&mut len).await.map_err(|e| e.to_string())?;
    let len = u32::from_be_bytes(len) as usize;
    if len > MAX_FRAME {
        return Err("jam frame too large".into());
    }
    let mut buf = vec![0u8; len];
    recv.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
    Frame3::decode(&buf).map_err(|e| e.to_string())
}

async fn write3(send: &mut SendStream, f: &Frame3) -> Result<(), String> {
    let wire = f.encode().map_err(|e| e.to_string())?;
    tokio::time::timeout(WRITE_TIMEOUT, send.write_all(&wire))
        .await
        .map_err(|_| "write timed out".to_string())?
        .map_err(|e| e.to_string())
}

/// Splits an `Add` (and a `Shuffle`) into commands whose events fit
/// [`MAX_EVENT_BYTES`], in the order to apply them.
pub(crate) fn split_command(cmd: Command) -> Vec<Command> {
    match cmd {
        Command::Add { tracks, next } => {
            let mut parts: Vec<Vec<_>> = Vec::new();
            let mut cur = Vec::new();
            let mut size = 0usize;
            for t in tracks {
                let n = t.video.len() + t.title.len() + t.artist.len() + 16;
                if !cur.is_empty() && size + n > TRACKS_PER_EVENT_BYTES {
                    parts.push(std::mem::take(&mut cur));
                    size = 0;
                }
                size += n;
                cur.push(t);
            }
            if !cur.is_empty() {
                parts.push(cur);
            }
            // "Play next" in parts: the last part first, so the first ends up first.
            if next {
                parts.reverse();
            }
            parts
                .into_iter()
                .map(|tracks| Command::Add { tracks, next })
                .collect()
        }
        Command::Shuffle { order } => {
            // Each part puts its tracks first; applying the last part first leaves
            // the whole order in place.
            let per = (TRACKS_PER_EVENT_BYTES / 5).max(1);
            let mut parts: Vec<Vec<u32>> = order.chunks(per).map(|c| c.to_vec()).collect();
            if parts.is_empty() {
                parts.push(Vec::new());
            }
            parts.reverse();
            parts
                .into_iter()
                .map(|order| Command::Shuffle { order })
                .collect()
        }
        c => vec![c],
    }
}

/// Seed events carrying a 0.8 room's queue into a 0.9 room.
fn seed_actions(state: &JamState, now_room: i64) -> Vec<Action> {
    let mut out = Vec::new();
    let mut cur: Vec<Track> = Vec::new();
    let mut size = 0usize;
    for t in &state.queue {
        let n = t.video.len() + t.title.len() + t.artist.len() + 48;
        if !cur.is_empty() && (size + n > TRACKS_PER_EVENT_BYTES || cur.len() >= MAX_QUEUE) {
            out.push(Action::Seed {
                tracks: std::mem::take(&mut cur),
                head: None,
            });
            size = 0;
        }
        size += n;
        cur.push(t.clone());
    }
    out.push(Action::Seed {
        tracks: cur,
        head: Some(SeedHead {
            current: state.current,
            playing: state.playing,
            position_ms: state.position_at(now_room),
        }),
    });
    out
}

impl Shared {
    fn identity(&self) -> Result<Identity, String> {
        lock(&self.jams.identity)
            .clone()
            .ok_or_else(|| "Jam is not set up".to_string())
    }

    /// Tests: frozen ([`crate::Net::jam_freeze`]); waits until thawed.
    async fn mesh_thawed(&self) {
        while self.jams.frozen.load(std::sync::atomic::Ordering::SeqCst) {
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
    }

    pub(crate) fn mesh_active(&self) -> bool {
        lock(&self.jams.mesh).is_some()
    }

    /// Tells the app what changed (once per real change) and 0.8 phones the new state.
    fn mesh_changed(&self, m: &mut Mesh) {
        // #130: invites made while private count only while it stays private.
        if !m.log.view().modes.private {
            m.invited.clear();
        }
        let mut snap = m.snapshot();
        let same = m.last_snap.as_ref().is_some_and(|old| {
            let mut o = old.clone();
            o.state.rev = snap.state.rev;
            o == snap
        });
        if same {
            return;
        }
        m.rev_out += 1;
        snap.state.rev = m.rev_out;
        m.push_legacy();
        m.last_snap = Some(snap.clone());
        self.jam_emit_pub(JamEvent::Changed(snap));
    }

    pub(crate) fn jam_emit_pub(&self, e: JamEvent) {
        self.emit(crate::NetEvent::Jam(e));
    }

    /// Takes in events (from a link, the relay or a joiner's catch-up); passes
    /// new ones on to every other link.
    fn mesh_ingest(&self, m: &mut Mesh, evs: Vec<Event>, from: Option<&Key>) {
        let mut fresh = Vec::new();
        for ev in evs {
            let before = match &ev.body.action {
                Action::Cmd(c)
                | Action::Bridged {
                    act: BridgedAct::Cmd(c),
                    ..
                } => title_before(c, &m.log.view().state),
                _ => None,
            };
            let res = m.log.insert(ev.clone());
            match res {
                Ok(Inserted::Duplicate) => continue,
                Ok(r) => {
                    m.heard.insert(ev.body.author, Instant::now());
                    if let Inserted::Appended { took: true } = r {
                        let did = match &ev.body.action {
                            Action::Cmd(c) => Some((ev.body.author, c.clone())),
                            Action::Bridged {
                                who,
                                act: BridgedAct::Cmd(c),
                            } => Some((*who, c.clone())),
                            _ => None,
                        };
                        if let Some((by, cmd)) = did
                            && !matches!(cmd, Command::Ended { .. })
                        {
                            let title = before.or_else(|| title_after(&cmd, &m.log.view().state));
                            self.jam_emit_pub(JamEvent::Did {
                                by: PublicKey(by),
                                cmd,
                                title,
                            });
                        }
                    }
                    fresh.push(ev);
                }
                Err(e) => tracing::debug!("jam: event refused: {e}"),
            }
        }
        if fresh.is_empty() {
            return;
        }
        for f in Frame3::events_frames(&fresh) {
            m.broadcast(&f, from);
        }
        self.mesh_changed(m);
    }

    /// The room ended (an `End` was applied): over for me too.
    fn mesh_check_end(&self) {
        let ended = {
            let mut slot = lock(&self.jams.mesh);
            match slot.as_ref() {
                Some(m) if m.log.view().ended => slot.take(),
                _ => None,
            }
        };
        if let Some(m) = ended {
            let was_host = m
                .log
                .events()
                .filter(|e| matches!(e.body.action, Action::End))
                .last()
                .is_some_and(|e| e.body.author == m.my);
            let room = m.room;
            self.mesh_close(m, true);
            self.jam_emit_pub(JamEvent::Ended {
                room,
                reason: JamEndReason::Ended,
                was_host,
            });
        }
    }

    /// Closes everything of a room I am out of: flushes my last events to the
    /// relay, says goodbye on every link.
    fn mesh_close(&self, mut m: Mesh, ending: bool) {
        *lock(&self.jams.last_ended) = m.room;
        if !m.relay_out.is_empty() {
            self.jam_emit_pub(JamEvent::Relay {
                room: m.room,
                events: std::mem::take(&mut m.relay_out),
            });
        }
        m.broadcast(&Frame3::Bye, None);
        // 0.8 phones: over, or move to another 0.9 member.
        let next: Vec<Key> = m
            .log
            .view()
            .present()
            .into_iter()
            .filter(|k| *k != m.my && m.log.view().is_present_native(k))
            .collect();
        for l in m.legacy.values() {
            if ending || next.is_empty() {
                Mesh::legacy_send(l, &Frame::End);
            } else {
                let mut members = next.clone();
                for k in m.legacy.keys() {
                    if !members.contains(k) {
                        members.push(*k);
                    }
                }
                members.truncate(MAX_MEMBERS);
                Mesh::legacy_send(l, &Frame::Presence { members });
                Mesh::legacy_send(l, &Frame::Leave);
            }
        }
        let cancel = m.cancel.clone();
        drop(m);
        self.rt.spawn(async move {
            tokio::time::sleep(Duration::from_secs(3)).await;
            cancel.cancel();
        });
    }

    // ------------------------------------------------------------- API

    /// Opens a room here (I am its opener and first host).
    pub(crate) fn mesh_open(
        self: &Arc<Self>,
        room: RoomId,
        token: Token,
        title: String,
        kind: RoomKind,
    ) -> Result<JamSnapshot, String> {
        if !room_title_ok(&title) {
            return Err("bad title".into());
        }
        let me = self.identity()?;
        let mut log = RoomLog::new(room, &token, me.public().0);
        let mut slot = lock(&self.jams.mesh);
        if slot.is_some() || lock(&self.jams.room).is_some() {
            return Err("already in a Jam".into());
        }
        let cancel = self.cancel.child_token();
        let open = log
            .author(
                &me,
                now_ms(),
                Action::Open {
                    title,
                    kind,
                    control: Control::default(),
                },
            )
            .map_err(|e| e.to_string())?;
        let mut m = Mesh::new(room, token, me, log, cancel.clone());
        m.relay_out.push(open);
        m.relay_since = Some(Instant::now());
        self.mesh_changed(&mut m);
        let snap = m.snapshot();
        *slot = Some(m);
        drop(slot);
        self.rt.spawn(self.clone().mesh_loop(room, cancel));
        Ok(snap)
    }

    /// Turns a 0.8 room I was about to host (its host left) into a 0.9 room:
    /// same id, token, title, queue and player; I open it.
    pub(crate) fn mesh_take_over(
        self: &Arc<Self>,
        room: RoomId,
        token: Token,
        title: String,
        state: JamState,
        control: Control,
    ) -> Result<(), String> {
        let me = self.identity()?;
        let mut log = RoomLog::new(room, &token, me.public().0);
        let now = now_ms();
        let mut out = vec![
            log.author(
                &me,
                now,
                Action::Open {
                    title,
                    kind: RoomKind::Chat,
                    control,
                },
            )
            .map_err(|e| e.to_string())?,
        ];
        for a in seed_actions(&state, now) {
            out.push(log.author(&me, now, a).map_err(|e| e.to_string())?);
        }
        let cancel = self.cancel.child_token();
        let mut slot = lock(&self.jams.mesh);
        if slot.is_some() {
            return Err("already in a Jam".into());
        }
        let mut m = Mesh::new(room, token, me, log, cancel.clone());
        m.relay_out = out;
        m.relay_since = Some(Instant::now());
        self.mesh_changed(&mut m);
        *slot = Some(m);
        drop(slot);
        tracing::debug!("jam: the 0.8 host left; carrying on as a 0.9 room");
        self.rt.spawn(self.clone().mesh_loop(room, cancel));
        Ok(())
    }

    pub(crate) fn mesh_snapshot(&self) -> Option<JamSnapshot> {
        lock(&self.jams.mesh).as_ref().map(|m| {
            let mut s = m.snapshot();
            s.state.rev = m.rev_out;
            s
        })
    }

    pub(crate) fn mesh_chat_log(&self) -> Option<Vec<ChatLine>> {
        lock(&self.jams.mesh).as_ref().map(|m| m.chat_lines())
    }

    pub(crate) fn mesh_command(&self, cmd: Command) -> Result<(), String> {
        cmd.validate().map_err(|e| e.to_string())?;
        let mut slot = lock(&self.jams.mesh);
        let m = slot.as_mut().ok_or("not in a Jam")?;
        let v = m.log.view();
        if !v.is_present(&m.my) {
            return Err("reconnecting to the Jam".into());
        }
        let host = m.host();
        if !v.control.permits(&cmd, &v.state, &m.my, &host) {
            return Err("only people with control can do that".into());
        }
        if let Command::Ended { item } = cmd {
            if m.end(item) {
                self.mesh_changed(m);
            }
            return Ok(());
        }
        for part in split_command(cmd) {
            let before = title_before(&part, &m.log.view().state);
            let v = m.log.view();
            let changed_before = (v.state.clone(), v.modes.clone());
            m.author(Action::Cmd(part.clone()))?;
            let v = m.log.view();
            if (&v.state, &v.modes) != (&changed_before.0, &changed_before.1)
                && !matches!(part, Command::Ended { .. })
            {
                let title = before.or_else(|| title_after(&part, &m.log.view().state));
                self.jam_emit_pub(JamEvent::Did {
                    by: PublicKey(m.my),
                    cmd: part,
                    title,
                });
            }
        }
        self.mesh_changed(m);
        Ok(())
    }

    pub(crate) fn mesh_say(&self, text: String) -> Result<(), String> {
        let text = text.trim().to_string();
        if text.is_empty() || text.chars().count() > MAX_CHAT_CHARS {
            return Err("bad message".into());
        }
        let mut slot = lock(&self.jams.mesh);
        let m = slot.as_mut().ok_or("not in a Jam")?;
        let mut id = [0u8; 8];
        hop_proto::keys::random_bytes(&mut id);
        let c = SignedChat::sign(
            &m.me,
            ChatBody3 {
                room: m.room,
                from: m.my,
                by: m.my,
                id: u64::from_le_bytes(id),
                ts: m.room_now(),
                text,
            },
        )
        .map_err(|e| e.to_string())?;
        self.mesh_chat(m, c, None);
        Ok(())
    }

    /// A chat line from me, a link or a bridged 0.8 phone: kept, passed on, shown.
    fn mesh_chat(&self, m: &mut Mesh, c: SignedChat, from: Option<&Key>) {
        if c.body.room != m.room || c.verify().is_err() {
            return;
        }
        let v = m.log.view();
        let signer_ok = c.body.by == m.my || v.members.iter().any(|x| x.key == c.body.by);
        let from_ok = c.body.from == c.body.by
            || v.members
                .iter()
                .any(|x| x.key == c.body.from && x.via == Some(c.body.by));
        if !signer_ok || !from_ok {
            return;
        }
        if !m.push_chat(c.clone()) {
            return;
        }
        m.broadcast(&Frame3::Chat(c.clone()), from);
        let line = m.chat_line(&c);
        for (k, l) in &m.legacy {
            if *k != c.body.from {
                Mesh::legacy_send(l, &Frame::Chat(line.clone()));
            }
        }
        self.jam_emit_pub(JamEvent::Chat(line));
    }

    pub(crate) fn mesh_set_control(
        &self,
        mode: Option<ControlMode>,
        grant: Option<(PublicKey, bool)>,
    ) -> Result<(), String> {
        let mut slot = lock(&self.jams.mesh);
        let m = slot.as_mut().ok_or("not in a Jam")?;
        if m.host() != m.my {
            return Err("only the host can change that".into());
        }
        let v = m.log.view();
        let mut c = v.control.clone();
        if let Some(md) = mode {
            c.mode = md;
        }
        if let Some((who, on)) = grant {
            let members: Vec<[u8; 32]> = v.present();
            if !members.contains(&who.0) {
                return Err("they are not in the Jam".into());
            }
            c.grant(who.0, on, &members);
        }
        c.validate().map_err(|e| e.to_string())?;
        if c != v.control {
            m.author(Action::Control(c))?;
            self.mesh_changed(m);
        }
        Ok(())
    }

    /// Says "still here" in the room I am in: a `Join` while present, which
    /// changes nothing on any phone (0.9.0 included) but is an event, so it
    /// goes to my feed and counts as activity for friends watching a quiet
    /// personal Jam whose opener has left. Nothing when I'm not present.
    pub(crate) fn mesh_touch(&self) -> bool {
        let mut slot = lock(&self.jams.mesh);
        let Some(m) = slot.as_mut() else {
            return false;
        };
        let v = m.log.view();
        if v.ended || m.left || !v.is_present(&m.my) {
            return false;
        }
        let proof = join_proof(m.log.join_key(), &m.my);
        m.author(Action::Join { proof }).is_ok()
    }

    pub(crate) fn mesh_make_host(&self, to: PublicKey) -> Result<(), String> {
        let mut slot = lock(&self.jams.mesh);
        let m = slot.as_mut().ok_or("not in a Jam")?;
        if m.host() != m.my {
            return Err("only the host can do that".into());
        }
        let v = m.log.view();
        if to.0 == m.my || !v.is_present(&to.0) {
            return Err("they are not in the Jam".into());
        }
        if !v.is_present_native(&to.0) {
            return Err("their Hop is too old to host. They can update it".into());
        }
        m.author(Action::MakeHost { to: to.0 })?;
        self.mesh_changed(m);
        Ok(())
    }

    /// Leaves; with `end` (as host), or as the last one here, ends it for everyone.
    pub(crate) fn mesh_leave(&self, end: bool) {
        let Some(mut m) = lock(&self.jams.mesh).take() else {
            return;
        };
        let v = m.log.view();
        let am_host = m.host() == m.my;
        let alone = v.present().iter().all(|k| *k == m.my);
        let ending = am_host && (end || alone);
        let action = if ending { Action::End } else { Action::Leave };
        let _ = m.author(action);
        m.left = true;
        let room = m.room;
        self.mesh_close(m, ending);
        self.jam_emit_pub(JamEvent::Ended {
            room,
            reason: if ending {
                JamEndReason::Ended
            } else {
                JamEndReason::Left
            },
            was_host: ending,
        });
    }

    /// Events from feeds (the relay) for the room I am in.
    pub(crate) fn mesh_relay_in(&self, room: RoomId, events: Vec<Event>) {
        if self.jams.frozen.load(std::sync::atomic::Ordering::SeqCst) {
            return;
        }
        {
            let mut slot = lock(&self.jams.mesh);
            let Some(m) = slot.as_mut().filter(|m| m.room == room) else {
                return;
            };
            self.mesh_ingest(m, events, None);
        }
        self.mesh_check_end();
    }

    // ------------------------------------------------------------- the room's upkeep

    async fn mesh_loop(self: Arc<Self>, room: RoomId, cancel: CancellationToken) {
        loop {
            tokio::select! {
                _ = cancel.cancelled() => return,
                _ = tokio::time::sleep(TICK) => {}
            }
            self.mesh_thawed().await;
            let mut dial = Vec::new();
            let mut relay = None;
            {
                let mut slot = lock(&self.jams.mesh);
                let Some(m) = slot.as_mut().filter(|m| m.room == room) else {
                    return;
                };
                let now = Instant::now();
                if m.last_ping.elapsed() >= PING_EVERY {
                    m.last_ping = now;
                    m.broadcast(&Frame3::Ping { t_ms: now_ms() }, None);
                }
                let my = m.my;
                let v = m.log.view();
                let present: Vec<Key> = v
                    .members
                    .iter()
                    .filter(|x| x.present && x.via.is_none())
                    .map(|x| x.key)
                    .collect();
                let me_here = v.is_present(&my);
                let ended = v.ended;
                let current = v.state.current;
                let finished = v.state.finished();
                let overrun = v.state.overrun(m.room_now(), OVERRUN_GRACE_MS);
                for x in &present {
                    m.seen_present.entry(*x).or_insert(now);
                }
                // Links to everyone present.
                for x in present.iter().filter(|x| **x != my) {
                    if m.links.contains_key(x) || m.dialing.contains(x) {
                        continue;
                    }
                    if m.retry.get(x).is_some_and(|(at, _)| now < *at) {
                        continue;
                    }
                    let since = m.seen_present.get(x).copied().unwrap_or(now);
                    if my < *x || since.elapsed() > DIAL_WAIT {
                        m.dialing.insert(*x);
                        dial.push(*x);
                    }
                }
                // Members nobody hears from any more are gone (only while I hear someone:
                // a phone that lost its own network shouldn't mark everyone else gone).
                let others_live = m
                    .heard
                    .iter()
                    .any(|(k, t)| *k != my && t.elapsed() < LINK_SILENCE);
                let mut gone = Vec::new();
                if me_here && !ended && (others_live || present.len() == 2) {
                    for x in present.iter().filter(|x| **x != my) {
                        if m.gone_said
                            .get(x)
                            .is_some_and(|t| t.elapsed() < GONE_AFTER * 2)
                        {
                            continue;
                        }
                        let last = m
                            .heard
                            .get(x)
                            .copied()
                            .or_else(|| m.seen_present.get(x).copied())
                            .unwrap_or(now)
                            .max(m.started);
                        let rank = present
                            .iter()
                            .filter(|k| *k != x)
                            .position(|k| *k == my)
                            .unwrap_or(0) as u32;
                        if last.elapsed() > GONE_AFTER + GONE_STAGGER * rank {
                            gone.push(*x);
                        }
                    }
                }
                let mut changed = false;
                for x in gone {
                    m.gone_said.insert(x, now);
                    tracing::debug!(who = ?PublicKey(x), "jam: not heard from; marking gone");
                    changed |= m.author(Action::Gone { who: x }).is_ok();
                }
                // Marked gone myself (I was away): join again.
                if !me_here
                    && !ended
                    && !m.left
                    && m.last_rejoin.is_none_or(|t| t.elapsed() > REJOIN_GAP)
                {
                    m.last_rejoin = Some(now);
                    let proof = join_proof(m.log.join_key(), &my);
                    changed |= m.author(Action::Join { proof }).is_ok();
                }
                // A song no player said had ended ends on the room's timeline.
                if let Some(item) = overrun
                    && me_here
                    && !ended
                {
                    changed |= m.end(item);
                }
                // A track end nobody else reported.
                if let Some((item, due)) = m.ended_due
                    && now >= due
                {
                    m.ended_due = None;
                    if current == Some(item) && !finished {
                        changed |= m.author(Action::Cmd(Command::Ended { item })).is_ok();
                    }
                }
                if changed {
                    self.mesh_changed(m);
                }
                if !m.relay_out.is_empty()
                    && m.relay_since.is_some_and(|t| t.elapsed() >= RELAY_FLUSH)
                {
                    m.relay_since = None;
                    relay = Some(std::mem::take(&mut m.relay_out));
                }
            }
            if let Some(events) = relay {
                self.jam_emit_pub(JamEvent::Relay { room, events });
            }
            for peer in dial {
                let me = self.clone();
                self.rt.spawn(async move { me.mesh_dial(room, peer).await });
            }
        }
    }

    // ------------------------------------------------------------- links

    fn mesh_hello(&self, room: RoomId) -> Option<Frame3> {
        let slot = lock(&self.jams.mesh);
        let m = slot.as_ref().filter(|m| m.room == room)?;
        Some(Frame3::Hello {
            room,
            proof: join_proof(m.log.join_key(), &m.my),
            have: m.log.short_ids(),
        })
    }

    /// Dials a member for a mesh link.
    async fn mesh_dial(self: Arc<Self>, room: RoomId, peer: Key) {
        let res = async {
            let hello = self.mesh_hello(room).ok_or("left")?;
            let id = iroh::PublicKey::from_bytes(&peer).map_err(|_| "bad peer")?;
            let conn = tokio::time::timeout(
                self.cfg.dial_timeout,
                self.endpoint.connect(EndpointAddr::new(id), ALPN_V3),
            )
            .await
            .map_err(|_| "dial timed out".to_string())?
            .map_err(|e| e.to_string())?;
            self.hello3(conn, peer, hello).await
        }
        .await;
        let ok = match res {
            Ok(Answer3::Mesh(l)) => self.clone().mesh_attach(room, *l, true),
            Ok(_) => false,
            Err(e) => {
                tracing::debug!(peer = ?PublicKey(peer), "jam: link failed: {e}");
                false
            }
        };
        let mut slot = lock(&self.jams.mesh);
        if let Some(m) = slot.as_mut().filter(|m| m.room == room) {
            m.dialing.remove(&peer);
            if ok {
                m.retry.remove(&peer);
            } else {
                let gap = m.retry.get(&peer).map_or(Duration::from_secs(2), |(_, g)| {
                    (*g * 2).min(Duration::from_secs(30))
                });
                m.retry.insert(peer, (Instant::now() + gap, gap));
            }
        }
    }

    /// The `hop/jam/3` handshake on a connection I opened: Hello, then Hi (and
    /// the events the peer sends after it) or Refused.
    pub(crate) async fn hello3(
        &self,
        conn: Connection,
        peer: Key,
        hello: Frame3,
    ) -> Result<Answer3, String> {
        let mine: HashSet<u64> = match &hello {
            Frame3::Hello { have, .. } => have.iter().copied().collect(),
            _ => HashSet::new(),
        };
        let (mut send, mut recv) = tokio::time::timeout(HANDSHAKE_TIMEOUT, conn.open_bi())
            .await
            .map_err(|_| "no stream".to_string())?
            .map_err(|e| e.to_string())?;
        write3(&mut send, &hello).await?;
        let first = tokio::time::timeout(HANDSHAKE_TIMEOUT, read3(&mut recv))
            .await
            .map_err(|_| "no answer".to_string())??;
        let (have, chat) = match first {
            Frame3::Hi { have, chat } => (have, chat),
            Frame3::Refused { reason } => {
                conn.close(0u32.into(), b"thanks");
                return Ok(Answer3::Refused(reason));
            }
            _ => {
                conn.close(1u32.into(), b"unexpected");
                return Err("unexpected answer".into());
            }
        };
        // The events I lack follow right after Hi.
        let mut want: HashSet<u64> = have.iter().copied().filter(|h| !mine.contains(h)).collect();
        let mut events = Vec::new();
        let deadline = tokio::time::Instant::now() + HANDSHAKE_TIMEOUT * 3;
        while !want.is_empty() {
            let f = tokio::time::timeout_at(deadline, read3(&mut recv))
                .await
                .map_err(|_| "catching up timed out".to_string())??;
            if let Frame3::Events(evs) = f {
                for e in evs {
                    want.remove(&hop_proto::jam_room::short_id(&e.id()));
                    events.push(e);
                }
            }
        }
        Ok(Answer3::Mesh(Box::new(Linked3 {
            conn,
            send,
            recv,
            peer,
            events,
            chat,
            have: have.into_iter().collect(),
        })))
    }

    /// Takes a handshaken link into the room: catch-up events in, what the peer
    /// lacks out, then reads it until it ends.
    fn mesh_attach(self: Arc<Self>, room: RoomId, l: Linked3, i_dialed: bool) -> bool {
        let Linked3 {
            conn,
            send,
            recv,
            peer,
            events,
            chat,
            have,
        } = l;
        let (tx, rx) = mpsc::channel(LINK_QUEUE);
        let id = self
            .next_conn_id
            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let cancel;
        {
            let mut slot = lock(&self.jams.mesh);
            let Some(m) = slot.as_mut().filter(|m| m.room == room) else {
                conn.close(0u32.into(), b"bye");
                return false;
            };
            cancel = m.cancel.child_token();
            let dialer = if i_dialed { m.my } else { peer };
            let preferred = m.my.min(peer);
            if let Some(old) = m.links.get(&peer)
                && !old.cancel.is_cancelled()
                && old.dialer == preferred
                && dialer != preferred
            {
                // Both dialed at once: keep the link the lower key dialed (so does the peer).
                conn.close(0u32.into(), b"duplicate");
                return true;
            }
            if let Some(old) = m.links.insert(
                peer,
                MLink {
                    tx: tx.clone(),
                    cancel: cancel.clone(),
                    id,
                    dialer,
                },
            ) {
                old.cancel.cancel();
            }
            m.heard.insert(peer, Instant::now());
            self.mesh_ingest(m, events, Some(&peer));
            for c in chat {
                self.mesh_chat(m, c, Some(&peer));
            }
            for f in Frame3::events_frames(&m.log.missing_from(&have)) {
                m.send_frame(&peer, &f);
            }
            self.mesh_changed(m);
        }
        self.mesh_check_end();
        tokio::spawn(writer(conn.clone(), send, rx, cancel.clone()));
        tokio::spawn(self.mesh_read(room, peer, id, conn, recv, cancel));
        true
    }

    async fn mesh_read(
        self: Arc<Self>,
        room: RoomId,
        peer: Key,
        id: u64,
        conn: Connection,
        mut recv: RecvStream,
        cancel: CancellationToken,
    ) {
        // Reads in their own task: a read cut short by the select would lose its place.
        let (ftx, mut frames) = mpsc::channel::<Frame3>(64);
        let rc = cancel.clone();
        tokio::spawn(async move {
            loop {
                let f = tokio::select! {
                    _ = rc.cancelled() => return,
                    f = read3(&mut recv) => f,
                };
                match f {
                    Ok(f) => {
                        if ftx.send(f).await.is_err() {
                            return;
                        }
                    }
                    Err(e) => {
                        tracing::debug!("jam: link ended: {e}");
                        return;
                    }
                }
            }
        });
        loop {
            self.mesh_thawed().await;
            let next = tokio::select! {
                _ = cancel.cancelled() => break,
                f = tokio::time::timeout(LINK_SILENCE, frames.recv()) => f,
            };
            let frame = match next {
                Ok(Some(f)) => f,
                _ => break,
            };
            {
                let mut slot = lock(&self.jams.mesh);
                let Some(m) = slot.as_mut().filter(|m| m.room == room) else {
                    break;
                };
                if !m.links.get(&peer).is_some_and(|l| l.id == id) {
                    break;
                }
                m.heard.insert(peer, Instant::now());
                match frame {
                    Frame3::Events(evs) => self.mesh_ingest(m, evs, Some(&peer)),
                    Frame3::Chat(c) => self.mesh_chat(m, c, Some(&peer)),
                    Frame3::Ping { t_ms } => {
                        let room_ms = m.room_now();
                        m.send_frame(&peer, &Frame3::Pong { t_ms, room_ms });
                    }
                    Frame3::Pong { t_ms, room_ms } => {
                        if peer == m.host() && m.host() != m.my {
                            let now = now_ms();
                            let rtt = now.saturating_sub(t_ms).max(0);
                            let local = t_ms.saturating_add(rtt / 2);
                            m.samples.push_back((rtt, room_ms.saturating_sub(local)));
                            while m.samples.len() > CLOCK_SAMPLES {
                                m.samples.pop_front();
                            }
                            if let Some(best) = m.samples.iter().min_by_key(|s| s.0).map(|s| s.1)
                                && (best - m.offset_ms).abs() > 50
                            {
                                m.offset_ms = best;
                                self.mesh_changed(m);
                            }
                        }
                    }
                    Frame3::Bye => break,
                    _ => {}
                }
            }
            self.mesh_check_end();
        }
        cancel.cancel();
        conn.close(0u32.into(), b"bye");
        let mut slot = lock(&self.jams.mesh);
        if let Some(m) = slot.as_mut().filter(|m| m.room == room)
            && m.links.get(&peer).is_some_and(|l| l.id == id)
        {
            m.links.remove(&peer);
            m.samples.clear();
            self.mesh_changed(m);
        }
    }

    /// An inbound `hop/jam/3` connection.
    pub(crate) async fn handle_jam3_conn(self: Arc<Self>, conn: Connection) {
        self.mesh_thawed().await;
        let remote = *conn.remote_id().as_bytes();
        let opened = tokio::time::timeout(HANDSHAKE_TIMEOUT, async {
            let (send, mut recv) = conn.accept_bi().await.map_err(|e| e.to_string())?;
            let first = read3(&mut recv).await?;
            Ok::<_, String>((send, recv, first))
        })
        .await;
        let (mut send, recv, first) = match opened {
            Ok(Ok(x)) => x,
            _ => {
                conn.close(1u32.into(), b"no hello");
                return;
            }
        };
        let Frame3::Hello { room, proof, have } = first else {
            conn.close(1u32.into(), b"expected hello");
            return;
        };
        let answer = {
            let slot = lock(&self.jams.mesh);
            match slot.as_ref().filter(|m| m.room == room) {
                None => Err(Refusal3::NoRoom),
                Some(m) => {
                    let v = m.log.view();
                    if proof != join_proof(m.log.join_key(), &remote) {
                        Err(Refusal3::BadToken)
                    } else if v.ended {
                        Err(Refusal3::Ended)
                    } else if !v.lets_in(&remote, m.invited.contains(&remote)) {
                        Err(Refusal3::Private)
                    } else if !v.is_present(&remote) && v.present().len() >= MAX_MEMBERS {
                        Err(Refusal3::Full)
                    } else {
                        let skip = m.chat.len().saturating_sub(MAX_CHAT_IN_HI);
                        Ok(Frame3::Hi {
                            have: m.log.short_ids(),
                            chat: m.chat.iter().skip(skip).cloned().collect(),
                        })
                    }
                }
            }
        };
        match answer {
            Err(reason) => {
                let _ = write3(&mut send, &Frame3::Refused { reason }).await;
                let _ = send.finish();
                let _ = tokio::time::timeout(Duration::from_secs(2), send.stopped()).await;
                conn.close(0u32.into(), b"answered");
            }
            Ok(hi) => {
                if write3(&mut send, &hi).await.is_err() {
                    conn.close(0u32.into(), b"bye");
                    return;
                }
                let l = Linked3 {
                    conn,
                    send,
                    recv,
                    peer: remote,
                    events: Vec::new(),
                    chat: Vec::new(),
                    have: have.into_iter().collect(),
                };
                self.mesh_attach(room, l, false);
            }
        }
    }

    // ------------------------------------------------------------- joining

    /// Knocks on `peer`: `hop/jam/3` if it speaks it, else as a 0.8 member would.
    async fn knock3(&self, peer: PublicKey, room: RoomId, token: Token, hello: Frame3) -> Answer3 {
        let Ok(id) = iroh::PublicKey::from_bytes(peer.as_bytes()) else {
            return Answer3::Failed("bad peer".into());
        };
        let dial = async {
            let opts =
                ConnectOptions::new().with_additional_alpns(vec![ALPN_V2.to_vec(), ALPN.to_vec()]);
            match self
                .endpoint
                .connect_with_opts(EndpointAddr::new(id), ALPN_V3, opts)
                .await
            {
                Ok(c) => c.await.map_err(|e| e.to_string()),
                Err(e) => Err(e.to_string()),
            }
        };
        let conn = match tokio::time::timeout(self.cfg.dial_timeout, dial).await {
            Ok(Ok(c)) => c,
            Ok(Err(e)) => return Answer3::Failed(e),
            Err(_) => return Answer3::Failed("dial timed out".into()),
        };
        if conn.alpn() == ALPN_V3 {
            return match self.hello3(conn, peer.0, hello).await {
                Ok(a) => a,
                Err(e) => Answer3::Failed(e),
            };
        }
        Answer3::Legacy(self.legacy_handshake(conn, room, token).await)
    }

    /// The 0.8 join handshake on an open connection.
    pub(crate) async fn legacy_handshake(
        &self,
        conn: Connection,
        room: RoomId,
        token: Token,
    ) -> Answer {
        let attempt = async {
            let (mut send, mut recv) = tokio::time::timeout(HANDSHAKE_TIMEOUT, conn.open_bi())
                .await
                .map_err(|_| "no stream".to_string())?
                .map_err(|e| e.to_string())?;
            write_frame(&mut send, &Frame::Join { room, token }).await?;
            let first = tokio::time::timeout(HANDSHAKE_TIMEOUT, read_frame(&mut recv))
                .await
                .map_err(|_| "no answer".to_string())??;
            Ok::<_, String>((send, recv, first))
        };
        match attempt.await {
            Ok((send, recv, Frame::Welcome(w))) if w.room == room => {
                let v2 = conn.alpn() == ALPN_V2;
                Answer::Welcome(Box::new(Joined {
                    w,
                    conn,
                    send,
                    recv,
                    v2,
                }))
            }
            Ok((_, _, f)) => {
                conn.close(0u32.into(), b"thanks");
                match f {
                    Frame::Redirect { host } => Answer::Redirect(PublicKey(host)),
                    Frame::Refused { reason } => Answer::Refused(reason),
                    _ => Answer::Failed("unexpected answer".into()),
                }
            }
            Err(e) => {
                conn.close(0u32.into(), b"bye");
                Answer::Failed(e)
            }
        }
    }

    /// Joins a room: dials the invite's host and everyone else who may be in it
    /// at once. A 0.9 member lets me in (`hop/jam/3`); a 0.8 host is followed
    /// as before. With nobody reachable, a room the relay shows live is joined
    /// through the relay (links come as members come in reach).
    pub(crate) async fn mesh_join(
        self: Arc<Self>,
        room: RoomId,
        token: Token,
        founder: PublicKey,
        candidates: Vec<PublicKey>,
        relay: Vec<Event>,
    ) -> Result<JamSnapshot, String> {
        let me = self.identity()?;
        let mut log = RoomLog::new(room, &token, founder.0);
        for e in relay {
            let _ = log.insert(e);
        }
        if log.view().ended {
            return Err("this Jam has ended".into());
        }
        let my = me.public();
        let mut seen = HashSet::new();
        let mut list: Vec<PublicKey> = Vec::new();
        for c in candidates
            .iter()
            .copied()
            .chain(log.view().present().into_iter().map(PublicKey))
        {
            if c != my && seen.insert(c) {
                list.push(c);
            }
        }
        list.truncate(MAX_PARALLEL_DIALS);
        let hello = Frame3::Hello {
            room,
            proof: join_proof(log.join_key(), &my.0),
            have: log.short_ids(),
        };
        let invite_host = candidates.first().copied();
        let mut asks = tokio::task::JoinSet::new();
        for peer in list {
            let s = self.clone();
            let h = hello.clone();
            asks.spawn(async move { (peer, s.knock3(peer, room, token, h).await) });
        }
        let mut found: Option<Box<Linked3>> = None;
        let mut legacy: Option<Box<Joined>> = None;
        let mut redirects: Vec<PublicKey> = Vec::new();
        let mut ended = false;
        let mut full = false;
        let mut bad_token = false;
        let mut private = false;
        // Phones that answered they are not in the room.
        let mut not_in: HashSet<PublicKey> = HashSet::new();
        while let Some(done) = asks.join_next().await {
            let Ok((peer, answer)) = done else {
                continue;
            };
            match answer {
                Answer3::Mesh(l) => {
                    if found.is_none() {
                        found = Some(l);
                        asks.abort_all();
                    } else {
                        l.conn.close(0u32.into(), b"bye");
                    }
                }
                Answer3::Legacy(Answer::Welcome(j)) => {
                    if legacy.is_none() {
                        legacy = Some(j);
                    } else {
                        j.conn.close(0u32.into(), b"bye");
                    }
                }
                Answer3::Legacy(Answer::Redirect(h)) => redirects.push(h),
                Answer3::Legacy(Answer::Refused(Refusal::NoRoom))
                | Answer3::Refused(Refusal3::NoRoom) => {
                    not_in.insert(peer);
                }
                Answer3::Legacy(Answer::Refused(Refusal::Full)) => full = true,
                Answer3::Legacy(Answer::Refused(Refusal::BadToken)) => bad_token = true,
                Answer3::Refused(Refusal3::Ended) => ended = true,
                Answer3::Refused(Refusal3::Full) => full = true,
                Answer3::Refused(Refusal3::BadToken) => bad_token = true,
                Answer3::Refused(Refusal3::Private) => private = true,
                Answer3::Failed(e) => tracing::debug!(?peer, "jam: no answer: {e}"),
                _ => {}
            }
        }
        if let Some(l) = found {
            if let Some(j) = legacy {
                j.conn.close(0u32.into(), b"bye");
            }
            return self.mesh_install(room, token, me, log, Some(*l));
        }
        // A 0.8 host (directly, or through a 0.8 member's redirect).
        if legacy.is_none()
            && let Some(h) = redirects.first().copied()
            && let Answer::Welcome(j) = self
                .knock_following(h, room, token, &HashSet::from([my]))
                .await
        {
            legacy = Some(j);
        }
        if let Some(j) = legacy {
            return self.install_member(*j, token, None, founder);
        }
        if ended {
            return Err("this Jam has ended".into());
        }
        if private {
            return Err(JAM_PRIVATE.into());
        }
        if bad_token {
            return Err("this invite is not valid".into());
        }
        if full {
            return Err("this Jam is full".into());
        }
        // Over only when everyone who could still be in it says they are not
        // (a phone that is out of reach may be: #83). Without the relay's
        // view, the invite's host is the one who knows.
        let present = log.view().present();
        let over = if log.view().opened {
            present
                .iter()
                .all(|p| *p == my.0 || not_in.contains(&PublicKey(*p)))
        } else {
            invite_host.is_some_and(|h| not_in.contains(&h))
        };
        if over {
            return Err("this Jam has ended".into());
        }
        Err(JAM_UNREACHABLE.into())
    }

    /// Becomes a member: the log so far, my `Join`, and the first link if any.
    pub(crate) fn mesh_install(
        self: &Arc<Self>,
        room: RoomId,
        token: Token,
        me: Identity,
        log: RoomLog,
        link: Option<Linked3>,
    ) -> Result<JamSnapshot, String> {
        let cancel = self.cancel.child_token();
        {
            let mut slot = lock(&self.jams.mesh);
            if slot.is_some() || lock(&self.jams.room).is_some() {
                if let Some(l) = link {
                    l.conn.close(0u32.into(), b"bye");
                }
                return Err("already in a Jam".into());
            }
            let mut m = Mesh::new(room, token, me, log, cancel.clone());
            if let Some(l) = &link {
                for e in &l.events {
                    let _ = m.log.insert(e.clone());
                }
            }
            if m.log.view().ended {
                return Err("this Jam has ended".into());
            }
            let proof = join_proof(m.log.join_key(), &m.my);
            m.author(Action::Join { proof })?;
            m.relay_since = Some(Instant::now() - RELAY_FLUSH);
            *slot = Some(m);
        }
        if let Some(mut l) = link {
            l.events.clear();
            self.clone().mesh_attach(room, l, true);
        } else {
            let mut slot = lock(&self.jams.mesh);
            if let Some(m) = slot.as_mut() {
                self.mesh_changed(m);
            }
        }
        self.rt.spawn(self.clone().mesh_loop(room, cancel));
        self.mesh_snapshot().ok_or_else(|| "the Jam closed".into())
    }

    /// Takes the room I am in out of this network without a word (it is
    /// shutting down to start again): its tasks stop, the links drop, and
    /// [`Shared::mesh_resume`] carries on with it in the next one.
    pub(crate) fn mesh_detach(&self) -> Option<JamCarry> {
        let m = lock(&self.jams.mesh).take()?;
        if m.left || m.log.view().ended {
            return None;
        }
        let carry = JamCarry {
            room: m.room,
            token: m.token,
            log: m.log.clone(),
            chat: m.chat.clone(),
            offset_ms: m.offset_ms,
            relay_out: m.relay_out.clone(),
        };
        m.vanish();
        Some(carry)
    }

    /// Carries on in the room of `carry` (taken out of the network before
    /// this one): the same log, chat and room clock; my `Join` says I am
    /// still here, and the upkeep links to everyone present again.
    pub(crate) fn mesh_resume(self: &Arc<Self>, carry: JamCarry) -> Result<JamSnapshot, String> {
        let me = self.identity()?;
        let room = carry.room;
        let cancel = self.cancel.child_token();
        {
            let mut slot = lock(&self.jams.mesh);
            if slot.is_some() || lock(&self.jams.room).is_some() {
                return Err("already in a Jam".into());
            }
            let mut m = Mesh::new(room, carry.token, me, carry.log, cancel.clone());
            for c in carry.chat {
                m.push_chat(c);
            }
            m.offset_ms = carry.offset_ms;
            m.relay_out = carry.relay_out;
            let proof = join_proof(m.log.join_key(), &m.my);
            m.author(Action::Join { proof })?;
            m.relay_since = Some(Instant::now() - RELAY_FLUSH);
            self.mesh_changed(&mut m);
            *slot = Some(m);
        }
        self.rt.spawn(self.clone().mesh_loop(room, cancel));
        self.mesh_snapshot().ok_or_else(|| "the Jam closed".into())
    }

    /// #130: lets `who` in while the room is private (see [`Mesh::invited`]).
    pub(crate) fn mesh_allow(&self, who: &[PublicKey]) {
        let mut slot = lock(&self.jams.mesh);
        if let Some(m) = slot.as_mut()
            && m.log.view().modes.private
        {
            m.invited.extend(who.iter().map(|p| p.0));
        }
    }

    /// The token of the room I am in (to check a 0.8 phone's join).
    pub(crate) fn mesh_has(&self, room: RoomId) -> bool {
        lock(&self.jams.mesh)
            .as_ref()
            .is_some_and(|m| m.room == room)
    }

    /// Takes a mesh link a 0.8-era join handshake found (I was a 0.8 room's
    /// member and its successor is a 0.9 room now).
    pub(crate) fn mesh_from_legacy(
        self: &Arc<Self>,
        room: RoomId,
        token: Token,
        founder: PublicKey,
        link: Linked3,
    ) -> Result<JamSnapshot, String> {
        let me = self.identity()?;
        let log = RoomLog::new(room, &token, founder.0);
        self.mesh_install(room, token, me, log, Some(link))
    }

    // ------------------------------------------------------------- bridging 0.8 phones

    /// A 0.8 phone joining the 0.9 room I am in: I answer as its host.
    pub(crate) async fn bridge_serve(
        self: Arc<Self>,
        conn: Connection,
        mut send: SendStream,
        recv: RecvStream,
        room: RoomId,
        token: Token,
        v2: bool,
    ) {
        let remote = *conn.remote_id().as_bytes();
        let (tx, rx) = mpsc::channel(LINK_QUEUE);
        let id = self
            .next_conn_id
            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let admitted = {
            let mut slot = lock(&self.jams.mesh);
            match slot.as_mut().filter(|m| m.room == room) {
                None => Err(Refusal::NoRoom),
                Some(m) => {
                    let v = m.log.view();
                    if m.token != token {
                        Err(Refusal::BadToken)
                    } else if v.ended || !v.lets_in(&remote, m.invited.contains(&remote)) {
                        // #130: a 0.8 phone can't be told "private"; it is turned away.
                        Err(Refusal::NoRoom)
                    } else if v.is_present_native(&remote) {
                        // A 0.9 phone that knocked the old way: it may only speak
                        // hop/jam/2 to me now; bridge it all the same.
                        Ok(m.cancel.child_token())
                    } else if !v.is_present(&remote) && v.present().len() >= MAX_MEMBERS {
                        Err(Refusal::Full)
                    } else {
                        Ok(m.cancel.child_token())
                    }
                }
            }
        };
        let cancel = match admitted {
            Err(reason) => {
                let _ = write_frame(&mut send, &Frame::Refused { reason }).await;
                let _ = send.finish();
                let _ = tokio::time::timeout(Duration::from_secs(2), send.stopped()).await;
                conn.close(0u32.into(), b"answered");
                return;
            }
            Ok(c) => c,
        };
        {
            let mut slot = lock(&self.jams.mesh);
            let Some(m) = slot.as_mut().filter(|m| m.room == room) else {
                return;
            };
            if !m.log.view().is_present_native(&remote) {
                let _ = m.author(Action::Bridged {
                    who: remote,
                    act: BridgedAct::Join,
                });
            }
            let link = LLink {
                tx,
                cancel: cancel.clone(),
                id,
                v2,
            };
            Mesh::legacy_send(&link, &Frame::Welcome(m.legacy_welcome()));
            if v2 {
                Mesh::legacy_send(&link, &Frame::Control(m.log.view().control.clone()));
                if m.log.view().state.queue.len() > MAX_QUEUE {
                    m.legacy_state_to(&link);
                }
            }
            if let Some(old) = m.legacy.insert(remote, link) {
                old.cancel.cancel();
            }
            m.heard.insert(remote, Instant::now());
            self.mesh_changed(m);
            m.legacy_members = m.legacy_member_list();
            m.legacy_control = Some(m.log.view().control.clone());
        }
        tracing::debug!(peer = ?PublicKey(remote), "jam: bridging a 0.8 phone");
        tokio::spawn(writer(conn.clone(), send, rx, cancel.clone()));
        self.clone()
            .bridge_read(room, remote, id, recv, cancel.clone(), v2)
            .await;
        cancel.cancel();
        conn.close(0u32.into(), b"bye");
        let mut slot = lock(&self.jams.mesh);
        if let Some(m) = slot.as_mut().filter(|m| m.room == room)
            && m.legacy.get(&remote).is_some_and(|l| l.id == id)
        {
            m.legacy.remove(&remote);
            if m.log.view().member_via(&remote) == Some(m.my) {
                let _ = m.author(Action::Bridged {
                    who: remote,
                    act: BridgedAct::Leave,
                });
            }
            self.mesh_changed(m);
        }
    }

    async fn bridge_read(
        self: Arc<Self>,
        room: RoomId,
        remote: Key,
        id: u64,
        mut recv: RecvStream,
        cancel: CancellationToken,
        v2: bool,
    ) {
        loop {
            let next = tokio::select! {
                _ = cancel.cancelled() => return,
                f = tokio::time::timeout(MEMBER_SILENCE, read_frame(&mut recv)) => f,
            };
            let frame = match next {
                Ok(Ok(f)) => f,
                _ => return,
            };
            {
                let mut slot = lock(&self.jams.mesh);
                let Some(m) = slot.as_mut().filter(|m| m.room == room) else {
                    return;
                };
                if !m.legacy.get(&remote).is_some_and(|l| l.id == id) {
                    return;
                }
                m.heard.insert(remote, Instant::now());
                match frame {
                    Frame::Command(mut cmd) => {
                        if let Command::Move { to, .. } = &mut cmd
                            && !v2
                        {
                            *to = to.saturating_add(m.log.view().state.window_start() as u32);
                        }
                        let before_state = m.log.view().state.clone();
                        let before = title_before(&cmd, &before_state);
                        let ok = m
                            .author(Action::Bridged {
                                who: remote,
                                act: BridgedAct::Cmd(cmd.clone()),
                            })
                            .is_ok();
                        if ok && m.log.view().state != before_state {
                            if !matches!(cmd, Command::Ended { .. }) {
                                let title =
                                    before.or_else(|| title_after(&cmd, &m.log.view().state));
                                self.jam_emit_pub(JamEvent::Did {
                                    by: PublicKey(remote),
                                    cmd,
                                    title,
                                });
                            }
                            self.mesh_changed(m);
                        } else if let Some(l) = m.legacy.get(&remote) {
                            // Not allowed (or no change): show it the room as it is.
                            m.legacy_rev += 1;
                            m.legacy_state_to(l);
                        }
                    }
                    Frame::Chat(line) => {
                        let mut cid = [0u8; 8];
                        hop_proto::keys::random_bytes(&mut cid);
                        let body = ChatBody3 {
                            room,
                            from: remote,
                            by: m.my,
                            id: u64::from_le_bytes(cid),
                            ts: m.room_now(),
                            text: line.text,
                        };
                        if let Ok(c) = SignedChat::sign(&m.me, body) {
                            self.mesh_chat(m, c, None);
                        }
                    }
                    Frame::Ping { t_ms } => {
                        let host_ms = m.room_now();
                        if let Some(l) = m.legacy.get(&remote) {
                            Mesh::legacy_send(l, &Frame::Pong { t_ms, host_ms });
                        }
                    }
                    Frame::Resync => {
                        if let Some(l) = m.legacy.get(&remote) {
                            m.legacy_rev += 1;
                            m.legacy_state_to(l);
                        }
                    }
                    Frame::Leave => return,
                    _ => {}
                }
            }
            self.mesh_check_end();
        }
    }
}

trait ViaExt {
    fn member_via(&self, k: &Key) -> Option<Key>;
}

impl ViaExt for hop_proto::jam_room::RoomView {
    fn member_via(&self, k: &Key) -> Option<Key> {
        self.members
            .iter()
            .find(|m| m.key == *k)
            .and_then(|m| m.via)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use hop_proto::jam::NewTrack;

    #[test]
    fn long_adds_and_shuffles_split_into_events_that_fit() {
        let tracks: Vec<NewTrack> = (0..200)
            .map(|i| NewTrack {
                video: format!("{:011}", i),
                title: "t".repeat(100),
                artist: "a".repeat(60),
                duration_ms: 1,
            })
            .collect();
        let parts = split_command(Command::Add {
            tracks: tracks.clone(),
            next: true,
        });
        assert!(parts.len() > 1);
        let me = Identity::from_seed(&[1; 32]);
        for p in &parts {
            let ev = Event::sign(
                &me,
                hop_proto::jam_room::EventBody {
                    room: [0; 16],
                    author: me.public().0,
                    lamport: 1,
                    ts: 0,
                    action: Action::Cmd(p.clone()),
                },
            );
            assert!(ev.is_ok(), "every part fits an event");
        }
        // Play next in parts: the last part goes first, so the first ends up first.
        let Command::Add { tracks: first, .. } = &parts[parts.len() - 1] else {
            panic!()
        };
        assert_eq!(first[0].video, tracks[0].video);
        let order: Vec<u32> = (0..5000).collect();
        let parts = split_command(Command::Shuffle {
            order: order.clone(),
        });
        let Command::Shuffle { order: last } = parts.last().unwrap() else {
            panic!()
        };
        assert_eq!(last[0], 0, "the first part is applied last");
        assert!(parts.len() > 1);
    }
}
