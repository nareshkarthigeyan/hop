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

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::Arc;
use std::time::Duration;

use bytes::Bytes;
use hop_proto::jam::{
    ALPN, ChatLine, Command, Frame, JamState, MAX_CHAT_CHARS, MAX_CHAT_HISTORY, MAX_FRAME,
    MAX_MEMBERS, Refusal, RoomId, Token, Welcome, room_title_ok,
};
use hop_proto::{PublicKey, now_ms};
use iroh::EndpointAddr;
use iroh::endpoint::{Connection, RecvStream, SendStream};
use tokio::sync::mpsc;
use tokio_util::sync::CancellationToken;

use crate::NetEvent;
use crate::shared::{Shared, lock};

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
const LINK_QUEUE: usize = 64;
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
}

/// One live link to a peer: frames for it go through `tx`; cancelling `cancel` drops it.
struct Link {
    tx: mpsc::Sender<Bytes>,
    cancel: CancellationToken,
    id: u64,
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
    /// Host clock: `at_ms` as the host wrote it.
    state: JamState,
    chat: VecDeque<ChatLine>,
    next_chat_id: u64,
    role: Role,
    /// Host clock minus mine (0 while hosting).
    offset_ms: i64,
    samples: VecDeque<(i64, i64)>,
    /// Cancels every task of this room.
    cancel: CancellationToken,
}

#[derive(Default)]
pub(crate) struct Jams {
    room: std::sync::Mutex<Option<Room>>,
    joining: std::sync::atomic::AtomicBool,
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
            state: self.state.clone(),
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

/// What a join attempt came to.
enum Answer {
    Welcome(Box<Welcome>, Connection, SendStream, RecvStream),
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
        &self,
        room: RoomId,
        token: Token,
        title: String,
        state: JamState,
    ) -> Result<JamSnapshot, String> {
        if !room_title_ok(&title) {
            return Err("bad title".into());
        }
        state.validate().map_err(|e| e.to_string())?;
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
            chat: VecDeque::new(),
            next_chat_id: 1,
            role: Role::Host {
                links: HashMap::new(),
            },
            offset_ms: 0,
            samples: VecDeque::new(),
            cancel: self.cancel.child_token(),
        };
        let snap = r.snapshot(self.me);
        *slot = Some(r);
        Ok(snap)
    }

    /// Applies (hosting) or sends (member) a command.
    pub(crate) fn jam_command(&self, cmd: Command) -> Result<(), String> {
        cmd.validate().map_err(|e| e.to_string())?;
        let mut slot = lock(&self.jams.room);
        let r = slot.as_mut().ok_or("not in a Jam")?;
        match &r.role {
            Role::Host { .. } => {
                if r.state.apply(&cmd, self.me.0, now_ms()) {
                    r.broadcast(&Frame::State(r.state.clone()));
                    self.jam_changed(r);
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

    /// Leaves the room. A host hands it to the next member, or with `end` (or
    /// alone) ends it for everyone.
    pub(crate) fn jam_leave(&self, end: bool) {
        let Some(r) = lock(&self.jams.room).take() else {
            return;
        };
        let (reason, was_host) = match &r.role {
            Role::Host { links } => {
                let ending = end || links.is_empty();
                let last = if ending { Frame::End } else { Frame::Leave };
                if let Ok(wire) = last.encode() {
                    for link in links.values() {
                        let _ = link.tx.try_send(Bytes::from(wire.clone()));
                    }
                }
                if ending {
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
                                },
                            ) {
                                old.cancel.cancel();
                            }
                            if !r.members.contains(&remote) {
                                r.members.push(remote);
                            }
                            let welcome = Frame::Welcome(r.welcome());
                            let presence = r.presence();
                            // The newcomer gets the Welcome first, everyone else the new list.
                            if let Role::Host { links } = &r.role
                                && let Some(l) = links.get(&remote)
                                && send_on(l, &welcome).is_err()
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
            match frame {
                Frame::Command(cmd) => {
                    if r.state.apply(&cmd, remote.0, now_ms()) {
                        r.broadcast(&Frame::State(r.state.clone()));
                        self.jam_changed(r);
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

    /// Opens `hop/jam/1` to `peer` and asks to join.
    async fn knock(&self, peer: PublicKey, room: RoomId, token: Token) -> Answer {
        let Ok(id) = iroh::PublicKey::from_bytes(peer.as_bytes()) else {
            return Answer::Failed("bad peer".into());
        };
        let attempt = async {
            let conn = tokio::time::timeout(
                self.cfg.dial_timeout,
                self.endpoint.connect(EndpointAddr::new(id), ALPN),
            )
            .await
            .map_err(|_| "dial timed out".to_string())?
            .map_err(|e| e.to_string())?;
            let (mut send, mut recv) = tokio::time::timeout(HANDSHAKE_TIMEOUT, conn.open_bi())
                .await
                .map_err(|_| "no stream".to_string())?
                .map_err(|e| e.to_string())?;
            write_frame(&mut send, &Frame::Join { room, token }).await?;
            let first = tokio::time::timeout(HANDSHAKE_TIMEOUT, read_frame(&mut recv))
                .await
                .map_err(|_| "no answer".to_string())??;
            Ok::<_, String>((conn, send, recv, first))
        };
        match attempt.await {
            Ok((conn, send, recv, Frame::Welcome(w))) if w.room == room => {
                Answer::Welcome(Box::new(w), conn, send, recv)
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
        mut peer: PublicKey,
        room: RoomId,
        token: Token,
        avoid: &HashSet<PublicKey>,
    ) -> Answer {
        let mut seen = HashSet::new();
        for _ in 0..=MAX_REDIRECTS {
            seen.insert(peer);
            match self.knock(peer, room, token).await {
                Answer::Redirect(h)
                    if h != self.me && !seen.contains(&h) && !avoid.contains(&h) =>
                {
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
        let res = self.clone().find_room(room, token, candidates).await;
        let out = match res {
            Ok((w, conn, send, recv)) => self.install_member(*w, token, conn, send, recv, None),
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
    ) -> Result<(Box<Welcome>, Connection, SendStream, RecvStream), String> {
        let mut seen = HashSet::new();
        let list: Vec<PublicKey> = candidates
            .into_iter()
            .filter(|c| *c != self.me && seen.insert(*c))
            .collect();
        let Some((&first, rest)) = list.split_first() else {
            return Err("nobody to ask".into());
        };
        let none = HashSet::new();
        let mut refused = None;
        match self.knock_following(first, room, token, &none).await {
            Answer::Welcome(w, c, s, r) => return Ok((w, c, s, r)),
            Answer::Refused(Refusal::BadToken) => return Err("this invite is not valid".into()),
            Answer::Refused(Refusal::Full) => return Err("this Jam is full".into()),
            Answer::Refused(Refusal::NoRoom) => refused = Some(Refusal::NoRoom),
            Answer::Failed(e) => {
                tracing::debug!(peer = ?first, "jam: invite's host did not answer: {e}")
            }
            Answer::Redirect(_) => {}
        }
        let mut asks = tokio::task::JoinSet::new();
        for peer in rest.iter().copied().take(MAX_PARALLEL_DIALS) {
            let me = self.clone();
            asks.spawn(async move { me.knock_following(peer, room, token, &HashSet::new()).await });
        }
        let mut found = None;
        while let Some(done) = asks.join_next().await {
            match done {
                Ok(Answer::Welcome(w, c, s, r)) => {
                    if found.is_none() {
                        found = Some((w, c, s, r));
                        asks.abort_all();
                    } else {
                        c.close(0u32.into(), b"bye");
                    }
                }
                Ok(Answer::Refused(Refusal::Full)) => refused = Some(Refusal::Full),
                _ => {}
            }
        }
        match (found, refused) {
            (Some(f), _) => Ok(f),
            (None, Some(Refusal::Full)) => Err("this Jam is full".into()),
            _ => Err("this Jam has ended".into()),
        }
    }

    /// Becomes (or, with `existing`, stays) a member of the room in `w`.
    fn install_member(
        self: &Arc<Self>,
        w: Welcome,
        token: Token,
        conn: Connection,
        send: SendStream,
        recv: RecvStream,
        reconnect_of: Option<RoomId>,
    ) -> Result<JamSnapshot, String> {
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
                    title: w.title,
                    host,
                    members: w.members.into_iter().map(PublicKey).collect(),
                    state: w.state,
                    chat: w.chat.into_iter().collect(),
                    next_chat_id,
                    role: Role::Member {
                        link: Link {
                            tx,
                            cancel: cancel.clone(),
                            id,
                        },
                    },
                    offset_ms: 0,
                    samples: VecDeque::new(),
                    cancel: room_cancel,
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
                r.role = Role::Member {
                    link: Link {
                        tx,
                        cancel: cancel.clone(),
                        id,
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
                if s.rev > r.state.rev {
                    r.state = s;
                    self.jam_changed(r);
                }
            }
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
            self.jam_changed(r);
            (r.room, r.token)
        };
        if !graceful {
            // A blip, not a departure? The host may still be there.
            for _ in 0..HOST_RETRIES {
                if let Answer::Welcome(w, c, s, rv) = self.knock(old, room, token).await {
                    let _ = self.install_member(*w, token, c, s, rv, Some(room));
                    return;
                }
                if !self.still_reconnecting(room) {
                    return;
                }
                tokio::time::sleep(RETRY_GAP).await;
            }
        }
        let mut skipped: HashSet<PublicKey> = HashSet::from([old]);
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
                    Answer::Welcome(w, c, s, rv) => {
                        if self.install_member(*w, token, c, s, rv, Some(room)).is_ok() {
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
