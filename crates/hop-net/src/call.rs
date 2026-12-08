//! 1:1 voice and video calls over `hop/call/1`.
//!
//! ```text
//! caller                                    callee
//!   connect(hop/call/1), open bi ──Offer──►  (refused unless caller is in
//!                                ◄─Ringing─   the replication set, not blocked;
//!                                             a 1:1 offer also needs mutual follows;
//!                                             Busy if already in a call)
//!                         (user accepts) ◄─Accept{video}─
//!   Ping ─►  ◄─ Pong          both: Connecting → Active on first ping/pong
//!   audio: datagrams [A1 seq opus]           video: one uni stream per frame
//!   Report (1/s) ─► rate control, bitrate hints, keyframe requests
//!   End / Decline / Busy / ring timeout (45 s) / silence (15 s) → Ended(reason)
//! ```
//!
//! Received audio goes through an adaptive jitter buffer, Opus decode with
//! FEC and concealment, and is handed to the [`MediaSink`] every 20 ms on a
//! dedicated delivery thread (so a slow sink never stalls the network).

use std::collections::{BTreeMap, HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant};

use bytes::Bytes;
use hop_media::{Decoder, Encoder, JitterBuffer, Playout, RateController};
use hop_proto::PublicKey;
use hop_proto::call::{
    ALPN, AudioPacket, CallId, EndReason, MAX_SIGNAL, MAX_VIDEO_FRAME, SESSION_GROUP_BYTES, Signal,
    VIDEO_HEADER_LEN, VideoHeader, session_codec, session_group_prefix, session_of, valid_session,
};
use iroh::EndpointAddr;
use iroh::endpoint::{Connection, RecvStream, SendStream};
use tokio::sync::{mpsc, oneshot};
use tokio_util::sync::CancellationToken;

use crate::NetEvent;
use crate::shared::{Shared, lock};

pub const RING_TIMEOUT: Duration = Duration::from_secs(45);
/// No signal (pings are every 2 s) for this long ends the call.
const SILENCE_TIMEOUT: Duration = Duration::from_secs(15);
const PING_EVERY: Duration = Duration::from_secs(2);
const REPORT_EVERY: Duration = Duration::from_secs(1);
/// Log the call's figures every this many reports.
const STATS_LOG_EVERY: u32 = 5;
/// Video frames in flight (not yet acknowledged) before deltas are dropped.
const MAX_VIDEO_INFLIGHT: usize = 6;
/// How long to wait for a missing video frame before skipping it.
const VIDEO_REORDER_WAIT: Duration = Duration::from_millis(150);
const KEYFRAME_REQUEST_GAP: Duration = Duration::from_millis(500);
/// Calls (any phase) held at once. A group call of up to four is three legs, and a leg can ring
/// from two directions while the mesh forms.
const MAX_CALLS_INBOUND_PENDING: usize = 8;
/// Most people in one group call, counting yourself (the app's limit too).
pub(crate) const MAX_GROUP_CALL: usize = 4;
/// End reason (both sides) of a one-to-one call refused because the two people don't follow
/// each other. The callee closes the connection with [`CLOSE_NOT_FOLLOWING`] and this reason;
/// builds older than 0.4 don't look at the code and end the call "refused".
pub const NOT_FOLLOWING: &str = "not following";
/// Connection close code for [`NOT_FOLLOWING`] (3 is "refused", 5 "busy").
const CLOSE_NOT_FOLLOWING: u32 = 6;

/// Where call media goes (implemented by the app layer).
pub trait MediaSink: Send + Sync {
    /// 960 samples of 48 kHz mono PCM, every 20 ms while the call is active.
    fn on_audio(&self, call_id: &str, pcm: Vec<i16>);
    /// One encoded video access unit, in order.
    fn on_video(&self, call_id: &str, frame: Vec<u8>, keyframe: bool, ts_us: i64);
    /// Suggested video encoder bitrate.
    fn on_bitrate_hint(&self, call_id: &str, kbps: u32);
    /// The remote decoder (or our congestion control) needs a keyframe.
    fn on_keyframe_request(&self, call_id: &str);
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum CallPhase {
    Outgoing,
    Ringing,
    Incoming,
    Connecting,
    Active,
    Ended(String),
}

/// A call-state change (emitted as `NetEvent::Call`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CallInfo {
    pub call_id: String,
    pub peer: PublicKey,
    pub phase: CallPhase,
    pub video: bool,
    pub remote_muted: bool,
    pub remote_camera_on: bool,
    pub outgoing: bool,
    /// The group-call session this call is a leg of, if any.
    pub session: Option<String>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct CallStatsSnapshot {
    pub rtt_ms: u32,
    pub loss_pct: f32,
    pub jitter_ms: f32,
    pub audio_kbps: u32,
    pub video_kbps: u32,
    pub direct: bool,
    /// Totals (for tests and evals).
    pub audio_sent: u64,
    pub audio_received: u64,
    pub audio_played: u64,
    pub audio_fec: u64,
    pub audio_concealed: u64,
    pub video_sent: u64,
    pub video_delivered: u64,
    pub video_dropped_send: u64,
    pub keyframe_requests_sent: u64,
    pub keyframe_requests_received: u64,
}

pub fn call_id_str(id: &CallId) -> String {
    id.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn parse_call_id(s: &str) -> Option<CallId> {
    let s = s.trim();
    if s.len() != 32 || !s.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let mut out = [0u8; 16];
    for (i, c) in s.as_bytes().chunks(2).enumerate() {
        out[i] = u8::from_str_radix(std::str::from_utf8(c).ok()?, 16).ok()?;
    }
    Some(out)
}

enum Out {
    Audio(Vec<i16>),
    Video(Vec<u8>, bool, i64),
    Bitrate(u32),
    Keyframe,
}

#[derive(Default)]
struct Counters {
    audio_sent: AtomicU64,
    audio_bytes_rx: AtomicU64,
    video_bytes_rx: AtomicU64,
    video_sent: AtomicU64,
    video_delivered: AtomicU64,
    video_lost: AtomicU64,
    video_dropped_send: AtomicU64,
    kf_sent: AtomicU64,
    kf_recv: AtomicU64,
}

#[derive(Default)]
struct Window {
    /// Audio seq range seen this interval.
    first: Option<u32>,
    last: Option<u32>,
    received: u32,
    video_frames: u32,
    video_lost: u32,
    bytes: u64,
    started: Option<Instant>,
}

/// Last computed receive-side figures.
#[derive(Default, Clone, Copy)]
struct Measured {
    loss_pct: f32,
    audio_kbps: u32,
    video_kbps: u32,
    rtt_ms: u32,
}

struct VideoRx {
    next: Option<u32>,
    pending: BTreeMap<u32, (Vec<u8>, bool, i64)>,
    gap_since: Option<Instant>,
    need_keyframe: bool,
    last_kf_request: Option<Instant>,
}

struct VideoTx {
    seq: u32,
    inflight: VecDeque<(u32, CancellationToken)>,
    /// A delta frame was dropped: drop deltas until the next keyframe.
    need_keyframe: bool,
}

pub(crate) struct Call {
    id: CallId,
    id_str: String,
    peer: PublicKey,
    outgoing: bool,
    session: Option<String>,
    info: Mutex<CallInfo>,
    conn: Mutex<Option<Connection>>,
    signal_tx: mpsc::UnboundedSender<Signal>,
    media_on: AtomicBool,
    muted: AtomicBool,
    camera_on: AtomicBool,
    encoder: Mutex<Option<Encoder>>,
    audio_seq: AtomicU32,
    jitter: Mutex<JitterBuffer>,
    rate: Mutex<RateController>,
    video_rx: Mutex<VideoRx>,
    video_tx: Mutex<VideoTx>,
    window: Mutex<Window>,
    measured: Mutex<Measured>,
    counters: Counters,
    /// Video, keyframe requests and bitrate hints. Audio has its own thread: a slow video
    /// callback (a big keyframe, a busy phone) must never delay the next audio frame.
    out: Mutex<Option<std::sync::mpsc::Sender<Out>>>,
    out_audio: Mutex<Option<std::sync::mpsc::Sender<Out>>>,
    accept: Mutex<Option<oneshot::Sender<Option<bool>>>>,
    last_signal: Mutex<Instant>,
    cancel: CancellationToken,
}

#[derive(Default)]
pub(crate) struct Calls {
    map: Mutex<HashMap<CallId, Arc<Call>>>,
    sink: RwLock<Option<Arc<dyn MediaSink>>>,
    /// Presence questions being answered right now (bounded; see `presence`).
    pub(crate) presence_inflight: std::sync::atomic::AtomicUsize,
}

impl Call {
    #[allow(clippy::too_many_arguments)]
    fn new(
        id: CallId,
        peer: PublicKey,
        outgoing: bool,
        video: bool,
        session: Option<String>,
        signal_tx: mpsc::UnboundedSender<Signal>,
        sink: Option<Arc<dyn MediaSink>>,
        calls: &Arc<Shared>,
    ) -> Arc<Call> {
        let id_str = call_id_str(&id);
        let call = Arc::new(Call {
            id,
            id_str: id_str.clone(),
            peer,
            outgoing,
            session: session.clone(),
            info: Mutex::new(CallInfo {
                call_id: id_str,
                peer,
                phase: if outgoing {
                    CallPhase::Outgoing
                } else {
                    CallPhase::Incoming
                },
                video,
                remote_muted: false,
                remote_camera_on: video,
                outgoing,
                session,
            }),
            conn: Mutex::new(None),
            signal_tx,
            media_on: AtomicBool::new(false),
            muted: AtomicBool::new(false),
            camera_on: AtomicBool::new(video),
            encoder: Mutex::new(None),
            audio_seq: AtomicU32::new(0),
            jitter: Mutex::new(JitterBuffer::new()),
            rate: Mutex::new(RateController::new()),
            video_rx: Mutex::new(VideoRx {
                next: None,
                pending: BTreeMap::new(),
                gap_since: None,
                need_keyframe: true,
                last_kf_request: None,
            }),
            video_tx: Mutex::new(VideoTx {
                seq: 0,
                inflight: VecDeque::new(),
                need_keyframe: false,
            }),
            window: Mutex::new(Window::default()),
            measured: Mutex::new(Measured::default()),
            counters: Counters::default(),
            out: Mutex::new(None),
            out_audio: Mutex::new(None),
            accept: Mutex::new(None),
            last_signal: Mutex::new(Instant::now()),
            cancel: calls.cancel.child_token(),
        });
        // Delivery threads: calls into the sink never block network tasks, and audio is kept
        // apart from video so neither can hold up the other.
        let (tx, rx) = std::sync::mpsc::channel::<Out>();
        *lock(&call.out) = Some(tx);
        let (atx, arx) = std::sync::mpsc::channel::<Out>();
        *lock(&call.out_audio) = Some(atx);
        for (name, rx) in [("hop-call-media", rx), ("hop-call-audio", arx)] {
            let id = call.id_str.clone();
            let shared = calls.clone();
            let fallback = sink.clone();
            let _ = std::thread::Builder::new()
                .name(name.into())
                .spawn(move || {
                    while let Ok(o) = rx.recv() {
                        let sink = shared
                            .calls
                            .sink
                            .read()
                            .unwrap_or_else(|e| e.into_inner())
                            .clone()
                            .or_else(|| fallback.clone());
                        let Some(sink) = sink else { continue };
                        match o {
                            Out::Audio(pcm) => sink.on_audio(&id, pcm),
                            Out::Video(f, k, ts) => sink.on_video(&id, f, k, ts),
                            Out::Bitrate(k) => sink.on_bitrate_hint(&id, k),
                            Out::Keyframe => sink.on_keyframe_request(&id),
                        }
                    }
                });
        }
        call
    }

    fn deliver(&self, o: Out) {
        let channel = if matches!(o, Out::Audio(_)) {
            &self.out_audio
        } else {
            &self.out
        };
        if let Some(tx) = lock(channel).as_ref() {
            let _ = tx.send(o);
        }
    }

    fn phase(&self) -> CallPhase {
        lock(&self.info).phase.clone()
    }

    fn is_ended(&self) -> bool {
        matches!(self.phase(), CallPhase::Ended(_))
    }

    fn signal(&self, s: Signal) {
        let _ = self.signal_tx.send(s);
    }
}

fn now_us() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_micros() as u64)
        .unwrap_or(0)
}

async fn read_signal(recv: &mut RecvStream) -> Result<Option<Signal>, String> {
    let mut len = [0u8; 4];
    match recv.read_exact(&mut len).await {
        Ok(()) => {}
        Err(iroh::endpoint::ReadExactError::FinishedEarly(0)) => return Ok(None),
        Err(e) => return Err(e.to_string()),
    }
    let len = u32::from_be_bytes(len) as usize;
    if len > MAX_SIGNAL {
        return Err("signal too large".into());
    }
    let mut buf = vec![0u8; len];
    recv.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
    Signal::decode(&buf).map(Some).map_err(|e| e.to_string())
}

async fn signal_writer(
    mut send: SendStream,
    mut rx: mpsc::UnboundedReceiver<Signal>,
    cancel: CancellationToken,
) {
    loop {
        let s = tokio::select! {
            s = rx.recv() => s,
            _ = cancel.cancelled() => {
                // Flush anything queued (e.g. End) before closing.
                while let Ok(s) = rx.try_recv() {
                    if let Ok(b) = s.encode() {
                        let _ = tokio::time::timeout(Duration::from_secs(1), send.write_all(&b)).await;
                    }
                }
                let _ = send.finish();
                let _ = tokio::time::timeout(Duration::from_millis(500), send.stopped()).await;
                return;
            }
        };
        let Some(s) = s else { return };
        let Ok(b) = s.encode() else { continue };
        if tokio::time::timeout(Duration::from_secs(10), send.write_all(&b))
            .await
            .map(|r| r.is_err())
            .unwrap_or(true)
        {
            return;
        }
    }
}

impl Shared {
    pub(crate) fn set_media_sink(&self, sink: Option<Arc<dyn MediaSink>>) {
        *self.calls.sink.write().unwrap_or_else(|e| e.into_inner()) = sink;
    }

    fn sink(&self) -> Option<Arc<dyn MediaSink>> {
        self.calls
            .sink
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    fn call(&self, id: &CallId) -> Option<Arc<Call>> {
        lock(&self.calls.map).get(id).cloned()
    }

    /// Whether a new call (or offer) in `session` has to be refused as busy. A phone can be
    /// in several calls at once only if they are all legs of the same group call.
    fn busy_for(&self, session: Option<&str>) -> bool {
        lock(&self.calls.map)
            .values()
            .any(|c| !c.is_ended() && (session.is_none() || c.session.as_deref() != session))
    }

    /// A group-call leg is only allowed with someone who is, like me, a current member of the
    /// group the session names, and only for groups small enough for a group call. An unknown
    /// group allows nothing: a session is easy to learn or guess, membership is not.
    fn session_allows(&self, session: &str, peer: &PublicKey) -> bool {
        let Some(prefix) = session_group_prefix(session) else {
            return false;
        };
        let store = self.store();
        let Ok(ids) = store.group_ids() else {
            return false;
        };
        let mut found = ids
            .iter()
            .filter(|g| g[..SESSION_GROUP_BYTES] == prefix)
            .filter_map(|g| store.group_state(g).ok().flatten());
        // A prefix shared by two groups is ambiguous: refuse rather than guess.
        match (found.next(), found.next()) {
            (Some(g), None) => {
                g.members.len() <= MAX_GROUP_CALL
                    && g.members.contains(&self.me)
                    && g.members.contains(peer)
            }
            _ => false,
        }
    }

    /// What this node can tell `asker` about a live call in the group whose id starts with
    /// `prefix` (the presence protocol). Only a member of that group, like me, learns anything.
    /// Participants: me, if I am in the call (any leg I placed or picked up), everyone on a leg
    /// that is up or coming up, and anyone ringing me (they are in it).
    pub(crate) fn live_session(
        &self,
        prefix: &[u8; SESSION_GROUP_BYTES],
        asker: &PublicKey,
    ) -> hop_proto::call::SessionAnswer {
        use hop_proto::call::SessionAnswer;
        let legs: Vec<(String, PublicKey, CallPhase, bool)> = lock(&self.calls.map)
            .values()
            .filter_map(|c| {
                let s = c.session.as_ref()?;
                if session_group_prefix(s).as_ref() != Some(prefix) {
                    return None;
                }
                let info = lock(&c.info);
                (!matches!(info.phase, CallPhase::Ended(_)))
                    .then(|| (s.clone(), c.peer, info.phase.clone(), info.video))
            })
            .collect();
        // Live legs always share one session (see `busy_for`).
        let Some(session) = legs.first().map(|l| l.0.clone()) else {
            return SessionAnswer::none();
        };
        if !self.session_allows(&session, asker) {
            return SessionAnswer::none();
        }
        let mut participants: Vec<[u8; 32]> = Vec::new();
        if legs.iter().any(|l| l.2 != CallPhase::Incoming) {
            participants.push(self.me.0);
        }
        for (_, peer, phase, _) in &legs {
            let in_call = matches!(
                phase,
                CallPhase::Active | CallPhase::Connecting | CallPhase::Incoming
            );
            if in_call && !participants.contains(&peer.0) {
                participants.push(peer.0);
            }
        }
        participants.truncate(hop_proto::call::MAX_PARTICIPANTS);
        SessionAnswer {
            video: legs.iter().any(|l| l.3),
            session: Some(session),
            participants,
        }
    }

    /// Calls are only allowed with feeds in my replication set that I have not blocked.
    pub(crate) fn may_call(&self, peer: &PublicKey) -> bool {
        *peer != self.me && self.wants_feed(peer) && !self.store().is_blocked(peer).unwrap_or(true)
    }

    /// A one-to-one call needs both of us to follow the other. Group-call legs don't: members
    /// chose to be in the group, and [`Shared::session_allows`] checks membership instead.
    pub(crate) fn takes_calls_from(&self, peer: &PublicKey) -> bool {
        let store = self.store();
        store.follows(&self.me, peer).unwrap_or(false)
            && store.follows(peer, &self.me).unwrap_or(false)
    }

    fn update_call(&self, call: &Call, f: impl FnOnce(&mut CallInfo)) {
        let info = {
            let mut i = lock(&call.info);
            if matches!(i.phase, CallPhase::Ended(_)) {
                return;
            }
            let before = i.clone();
            f(&mut i);
            if *i == before {
                return;
            }
            i.clone()
        };
        self.emit(NetEvent::Call(info));
    }

    fn end_call(&self, call: &Arc<Call>, reason: &str, tell_peer: Option<EndReason>) {
        let info = {
            let mut i = lock(&call.info);
            if matches!(i.phase, CallPhase::Ended(_)) {
                return;
            }
            i.phase = CallPhase::Ended(reason.to_string());
            i.clone()
        };
        if let Some(r) = tell_peer {
            call.signal(Signal::End { reason: r });
        }
        call.media_on.store(false, Ordering::Relaxed);
        if let Some(tx) = lock(&call.accept).take() {
            let _ = tx.send(None);
        }
        self.log_stats(call, "call totals");
        tracing::info!(call = %call.id_str, %reason, "call ended");
        self.emit(NetEvent::Call(info));
        let call2 = call.clone();
        let shared_map = &self.calls.map;
        lock(shared_map).remove(&call.id);
        // Give the signal writer a moment to flush End, then tear down.
        self.rt.spawn(async move {
            tokio::time::sleep(Duration::from_millis(300)).await;
            call2.cancel.cancel();
            // Dropping the senders ends both delivery threads once they have drained.
            *lock(&call2.out) = None;
            *lock(&call2.out_audio) = None;
            if let Some(c) = lock(&call2.conn).take() {
                c.close(0u32.into(), b"call ended");
            }
        });
    }

    // ------------------------------------------------------------- API

    pub(crate) fn start_call(
        self: &Arc<Self>,
        peer: PublicKey,
        video: bool,
        session: Option<String>,
    ) -> Result<String, String> {
        if let Some(s) = &session
            && !valid_session(s)
        {
            return Err("not a group call session id".into());
        }
        if !self.may_call(&peer) {
            return Err(
                "you can only call people within your network who you have not blocked".into(),
            );
        }
        if let Some(s) = &session
            && !self.session_allows(s, &peer)
        {
            return Err("only members of the group can join its call".into());
        }
        if self.busy_for(session.as_deref()) {
            return Err("already in a call".into());
        }
        // One leg per person per group call.
        if let Some(s) = &session
            && lock(&self.calls.map)
                .values()
                .any(|c| !c.is_ended() && c.peer == peer && c.session.as_deref() == Some(s))
        {
            return Err("already in this call with that person".into());
        }
        let mut id = [0u8; 16];
        hop_proto::keys::random_bytes(&mut id);
        let (tx, rx) = mpsc::unbounded_channel();
        let call = Call::new(id, peer, true, video, session, tx, self.sink(), self);
        lock(&self.calls.map).insert(id, call.clone());
        self.emit(NetEvent::Call(lock(&call.info).clone()));
        self.rt
            .spawn(self.clone().run_outgoing(call.clone(), rx, video));
        Ok(call.id_str.clone())
    }

    pub(crate) fn accept_call(&self, id: &CallId, video: bool) -> Result<(), String> {
        let call = self.call(id).ok_or("no such call")?;
        if call.outgoing {
            return Err("cannot accept an outgoing call".into());
        }
        let tx = lock(&call.accept).take().ok_or("call is not ringing")?;
        let _ = tx.send(Some(video));
        Ok(())
    }

    pub(crate) fn decline_call(&self, id: &CallId) -> Result<(), String> {
        let call = self.call(id).ok_or("no such call")?;
        let ringing = lock(&call.accept).take();
        match ringing {
            Some(tx) => {
                call.signal(Signal::Decline);
                let _ = tx.send(None);
                self.end_call(&call, "declined", None);
            }
            None => self.end_call(&call, "hangup", Some(EndReason::Hangup)),
        }
        Ok(())
    }

    pub(crate) fn hangup_call(&self, id: &CallId) -> Result<(), String> {
        let call = self.call(id).ok_or("no such call")?;
        if lock(&call.accept).is_some() {
            return self.decline_call(id);
        }
        self.end_call(&call, "hangup", Some(EndReason::Hangup));
        Ok(())
    }

    pub(crate) fn set_call_muted(&self, id: &CallId, muted: bool) -> Result<(), String> {
        let call = self.call(id).ok_or("no such call")?;
        call.muted.store(muted, Ordering::Relaxed);
        call.signal(Signal::MediaState {
            muted,
            camera_on: call.camera_on.load(Ordering::Relaxed),
        });
        Ok(())
    }

    pub(crate) fn set_call_camera(&self, id: &CallId, on: bool) -> Result<(), String> {
        let call = self.call(id).ok_or("no such call")?;
        call.camera_on.store(on, Ordering::Relaxed);
        if on {
            // The receiver needs a fresh keyframe to start decoding.
            lock(&call.video_tx).need_keyframe = true;
            call.deliver(Out::Keyframe);
        }
        call.signal(Signal::MediaState {
            muted: call.muted.load(Ordering::Relaxed),
            camera_on: on,
        });
        Ok(())
    }

    pub(crate) fn request_keyframe(&self, id: &CallId) -> Result<(), String> {
        let call = self.call(id).ok_or("no such call")?;
        call.counters.kf_sent.fetch_add(1, Ordering::Relaxed);
        call.signal(Signal::KeyframeRequest);
        Ok(())
    }

    /// Encodes and sends one 20 ms frame (dropped unless the call is up and unmuted).
    pub(crate) fn send_audio(&self, id: &CallId, pcm: &[i16]) -> Result<(), String> {
        let call = self.call(id).ok_or("no such call")?;
        if !call.media_on.load(Ordering::Relaxed) || call.muted.load(Ordering::Relaxed) {
            return Ok(());
        }
        let Some(conn) = lock(&call.conn).clone() else {
            return Ok(());
        };
        let packet = {
            let mut enc = lock(&call.encoder);
            let Some(e) = enc.as_mut() else {
                return Ok(());
            };
            e.encode(pcm).map_err(|e| e.to_string())?
        };
        let seq = call.audio_seq.fetch_add(1, Ordering::Relaxed);
        let dg = AudioPacket {
            seq,
            payload: packet,
        }
        .encode();
        // Datagrams are unreliable by design; a full buffer just drops.
        if conn.send_datagram(Bytes::from(dg)).is_ok() {
            call.counters.audio_sent.fetch_add(1, Ordering::Relaxed);
        }
        Ok(())
    }

    /// Queues one encoded video frame (dropped under congestion; see module docs).
    pub(crate) fn send_video(
        self: &Arc<Self>,
        id: &CallId,
        frame: Vec<u8>,
        keyframe: bool,
        ts_us: i64,
    ) -> Result<(), String> {
        let call = self.call(id).ok_or("no such call")?;
        if frame.is_empty() || frame.len() > MAX_VIDEO_FRAME {
            return Err("bad video frame size".into());
        }
        if !call.media_on.load(Ordering::Relaxed) || !call.camera_on.load(Ordering::Relaxed) {
            return Ok(());
        }
        let Some(conn) = lock(&call.conn).clone() else {
            return Ok(());
        };
        let (seq, token, stale) = {
            let mut tx = lock(&call.video_tx);
            // Forget finished streams.
            tx.inflight.retain(|(_, t)| !t.is_cancelled());
            if keyframe {
                tx.need_keyframe = false;
            } else if tx.need_keyframe || tx.inflight.len() >= MAX_VIDEO_INFLIGHT {
                let first_drop = !tx.need_keyframe;
                tx.need_keyframe = true;
                drop(tx);
                call.counters
                    .video_dropped_send
                    .fetch_add(1, Ordering::Relaxed);
                if first_drop {
                    // Ask our own encoder for a keyframe to resynchronise.
                    call.deliver(Out::Keyframe);
                }
                return Ok(());
            }
            let seq = tx.seq;
            tx.seq = tx.seq.wrapping_add(1);
            // A keyframe makes every older frame useless: reset them.
            let stale: Vec<CancellationToken> = if keyframe {
                tx.inflight.drain(..).map(|(_, t)| t).collect()
            } else {
                Vec::new()
            };
            let token = call.cancel.child_token();
            tx.inflight.push_back((seq, token.clone()));
            (seq, token, stale)
        };
        for t in stale {
            t.cancel();
        }
        let header = VideoHeader {
            seq,
            keyframe,
            ts_us,
            len: frame.len() as u32,
        };
        let call2 = call.clone();
        self.rt.spawn(async move {
            let res = async {
                let mut s = conn.open_uni().await.map_err(|e| e.to_string())?;
                // Newer frames first when the connection is congested.
                let _ = s.set_priority((seq & 0x3fff_ffff) as i32);
                let write = async {
                    s.write_all(&header.encode())
                        .await
                        .map_err(|e| e.to_string())?;
                    s.write_all(&frame).await.map_err(|e| e.to_string())?;
                    s.finish().map_err(|e| e.to_string())?;
                    // In flight until the peer acknowledged everything.
                    let _ = tokio::time::timeout(Duration::from_secs(5), s.stopped()).await;
                    Ok::<(), String>(())
                };
                tokio::select! {
                    r = write => r,
                    _ = token.cancelled() => {
                        let _ = s.reset(1u32.into());
                        Ok(())
                    }
                }
            }
            .await;
            if res.is_ok() {
                call2.counters.video_sent.fetch_add(1, Ordering::Relaxed);
            }
            token.cancel();
        });
        Ok(())
    }

    pub(crate) fn call_stats(&self, id: &CallId) -> Result<CallStatsSnapshot, String> {
        let call = self.call(id).ok_or("no such call")?;
        let m = *lock(&call.measured);
        let js = lock(&call.jitter).stats();
        let (rtt, direct) = match lock(&call.conn).as_ref() {
            Some(c) => {
                let paths = c.paths();
                let sel = paths.iter().find(|p| p.is_selected());
                (
                    sel.as_ref().map(|p| p.rtt().as_millis() as u32),
                    sel.is_some_and(|p| p.is_ip()),
                )
            }
            None => (None, false),
        };
        let c = &call.counters;
        let l = |a: &AtomicU64| a.load(Ordering::Relaxed);
        Ok(CallStatsSnapshot {
            rtt_ms: rtt.unwrap_or(m.rtt_ms),
            loss_pct: m.loss_pct,
            jitter_ms: js.jitter_ms as f32,
            audio_kbps: m.audio_kbps,
            video_kbps: m.video_kbps,
            direct,
            audio_sent: l(&c.audio_sent),
            audio_received: js.received,
            audio_played: js.played,
            audio_fec: js.fec,
            audio_concealed: js.concealed,
            video_sent: l(&c.video_sent),
            video_delivered: l(&c.video_delivered),
            video_dropped_send: l(&c.video_dropped_send),
            keyframe_requests_sent: l(&c.kf_sent),
            keyframe_requests_received: l(&c.kf_recv),
        })
    }

    // ------------------------------------------------------------- caller

    async fn run_outgoing(
        self: Arc<Self>,
        call: Arc<Call>,
        signal_rx: mpsc::UnboundedReceiver<Signal>,
        video: bool,
    ) {
        let deadline = tokio::time::Instant::now() + self.cfg.ring_timeout;
        let setup = async {
            let id =
                iroh::PublicKey::from_bytes(call.peer.as_bytes()).map_err(|e| e.to_string())?;
            let conn = tokio::time::timeout(
                self.cfg.dial_timeout,
                self.endpoint.connect(EndpointAddr::new(id), ALPN),
            )
            .await
            .map_err(|_| "unreachable".to_string())?
            .map_err(|_| "unreachable".to_string())?;
            let (send, recv) = tokio::time::timeout(self.cfg.dial_timeout, conn.open_bi())
                .await
                .map_err(|_| "unreachable".to_string())?
                .map_err(|_| "unreachable".to_string())?;
            Ok::<_, String>((conn, send, recv))
        };
        let (conn, send, mut recv) = tokio::select! {
            r = setup => match r {
                Ok(x) => x,
                Err(e) => return self.end_call(&call, &e, None),
            },
            _ = call.cancel.cancelled() => return,
        };
        *lock(&call.conn) = Some(conn.clone());
        self.rt
            .spawn(signal_writer(send, signal_rx, call.cancel.clone()));
        let mut codecs: Vec<String> = vec!["opus".into(), "h264".into()];
        codecs.extend(call.session.as_deref().and_then(session_codec));
        call.signal(Signal::Offer {
            call_id: call.id,
            video,
            codecs,
        });
        // Wait for the answer.
        loop {
            let s = tokio::select! {
                _ = call.cancel.cancelled() => return,
                _ = tokio::time::sleep_until(deadline) => {
                    return self.end_call(&call, "no answer", Some(EndReason::Timeout));
                }
                s = read_signal(&mut recv) => s,
            };
            match s {
                Ok(Some(Signal::Ringing)) => {
                    self.update_call(&call, |i| i.phase = CallPhase::Ringing);
                }
                Ok(Some(Signal::Accept { video: v })) => {
                    self.update_call(&call, |i| {
                        i.phase = CallPhase::Connecting;
                        i.video = video && v;
                        i.remote_camera_on = v;
                    });
                    break;
                }
                Ok(Some(Signal::Decline)) => return self.end_call(&call, "declined", None),
                Ok(Some(Signal::Busy)) => return self.end_call(&call, "busy", None),
                Ok(Some(Signal::End { .. })) => return self.end_call(&call, "ended", None),
                Ok(Some(_)) => {}
                Ok(None) | Err(_) => {
                    let reason = match conn.close_reason() {
                        Some(iroh::endpoint::ConnectionError::ApplicationClosed(c))
                            if c.error_code == CLOSE_NOT_FOLLOWING.into() =>
                        {
                            NOT_FOLLOWING
                        }
                        Some(_) => "refused",
                        None => "connection lost",
                    };
                    return self.end_call(&call, reason, None);
                }
            }
        }
        self.start_media(&call, conn);
        call.signal(Signal::Ping { t_us: now_us() });
        self.signal_loop(call, recv).await;
    }

    // ------------------------------------------------------------- callee

    pub(crate) async fn handle_call_conn(self: Arc<Self>, conn: Connection) {
        let remote = PublicKey(*conn.remote_id().as_bytes());
        if !self.may_call(&remote) {
            conn.close(3u32.into(), b"refused");
            return;
        }
        let pending = lock(&self.calls.map).len();
        if pending >= MAX_CALLS_INBOUND_PENDING {
            conn.close(5u32.into(), b"busy");
            return;
        }
        let Ok(Ok((mut send, mut recv))) =
            tokio::time::timeout(Duration::from_secs(10), conn.accept_bi()).await
        else {
            conn.close(1u32.into(), b"no stream");
            return;
        };
        let offer = tokio::time::timeout(Duration::from_secs(10), read_signal(&mut recv)).await;
        let (id, video, session) = match offer {
            Ok(Ok(Some(Signal::Offer {
                call_id,
                video,
                codecs,
            }))) => (call_id, video, session_of(&codecs)),
            _ => {
                conn.close(1u32.into(), b"bad offer");
                return;
            }
        };
        if let Some(s) = &session
            && !self.session_allows(s, &remote)
        {
            // Not a member of the group (or a group we don't know): never ring, never let it
            // past the busy check that lets legs of one group call in together.
            tracing::info!(peer = ?remote, "group call offer from outside the group refused");
            conn.close(3u32.into(), b"refused");
            return;
        }
        if session.is_none() && !self.takes_calls_from(&remote) {
            // In my network but not a mutual follow: never ring. The app hears of it (an Ended
            // event that was never Incoming) so it can note the missed call; the caller ends
            // "not following" (0.4) or "refused" (older builds), never left hanging.
            tracing::info!(peer = ?remote, "call from someone who is not a mutual follow refused");
            self.emit(NetEvent::Call(CallInfo {
                call_id: call_id_str(&id),
                peer: remote,
                phase: CallPhase::Ended(NOT_FOLLOWING.into()),
                video,
                remote_muted: false,
                remote_camera_on: false,
                outgoing: false,
                session: None,
            }));
            conn.close(CLOSE_NOT_FOLLOWING.into(), NOT_FOLLOWING.as_bytes());
            return;
        }
        if self.busy_for(session.as_deref()) || self.call(&id).is_some() {
            if let Ok(b) = Signal::Busy.encode() {
                let _ = send.write_all(&b).await;
            }
            let _ = send.finish();
            let _ = tokio::time::timeout(Duration::from_secs(2), send.stopped()).await;
            conn.close(0u32.into(), b"busy");
            return;
        }
        let (tx, rx) = mpsc::unbounded_channel();
        let call = Call::new(id, remote, false, video, session, tx, self.sink(), &self);
        *lock(&call.conn) = Some(conn.clone());
        let (acc_tx, acc_rx) = oneshot::channel();
        *lock(&call.accept) = Some(acc_tx);
        lock(&self.calls.map).insert(id, call.clone());
        self.rt.spawn(signal_writer(send, rx, call.cancel.clone()));
        call.signal(Signal::Ringing);
        tracing::info!(call = %call.id_str, peer = ?remote, video, "incoming call");
        self.emit(NetEvent::Call(lock(&call.info).clone()));

        // Ring until the user answers, the caller gives up, or timeout.
        let deadline = tokio::time::Instant::now() + self.cfg.ring_timeout + Duration::from_secs(2);
        tokio::pin!(acc_rx);
        let accepted = loop {
            tokio::select! {
                _ = call.cancel.cancelled() => return,
                _ = tokio::time::sleep_until(deadline) => {
                    lock(&call.accept).take();
                    return self.end_call(&call, "missed", Some(EndReason::Timeout));
                }
                a = &mut acc_rx => match a {
                    Ok(Some(v)) => break v,
                    _ => return, // declined (already ended)
                },
                s = read_signal(&mut recv) => match s {
                    Ok(Some(Signal::End { .. })) | Ok(None) | Err(_) => {
                        lock(&call.accept).take();
                        return self.end_call(&call, "missed", None);
                    }
                    Ok(Some(_)) => {}
                },
            }
        };
        let video = video && accepted;
        call.camera_on.store(accepted, Ordering::Relaxed);
        self.update_call(&call, |i| {
            i.phase = CallPhase::Connecting;
            i.video = video;
        });
        call.signal(Signal::Accept { video: accepted });
        self.start_media(&call, conn);
        self.signal_loop(call, recv).await;
    }

    // ------------------------------------------------------------- both sides

    fn start_media(self: &Arc<Self>, call: &Arc<Call>, conn: Connection) {
        match Encoder::new(24_000) {
            Ok(e) => *lock(&call.encoder) = Some(e),
            Err(e) => tracing::warn!("opus encoder: {e}"),
        }
        call.media_on.store(true, Ordering::Relaxed);
        *lock(&call.last_signal) = Instant::now();
        self.rt
            .spawn(self.clone().audio_rx(call.clone(), conn.clone()));
        self.rt.spawn(self.clone().playout(call.clone()));
        self.rt
            .spawn(self.clone().video_rx_loop(call.clone(), conn));
        self.rt.spawn(self.clone().periodic(call.clone()));
        if call.camera_on.load(Ordering::Relaxed) {
            call.deliver(Out::Keyframe);
        }
    }

    async fn signal_loop(self: Arc<Self>, call: Arc<Call>, mut recv: RecvStream) {
        loop {
            let s = tokio::select! {
                _ = call.cancel.cancelled() => return,
                s = read_signal(&mut recv) => s,
            };
            let s = match s {
                Ok(Some(s)) => s,
                Ok(None) | Err(_) => return self.end_call(&call, "connection lost", None),
            };
            *lock(&call.last_signal) = Instant::now();
            match s {
                Signal::Ping { t_us } => {
                    call.signal(Signal::Pong { t_us });
                    self.update_call(&call, |i| i.phase = CallPhase::Active);
                }
                Signal::Pong { t_us } => {
                    let rtt = now_us().saturating_sub(t_us) / 1000;
                    lock(&call.measured).rtt_ms = rtt.min(u32::MAX as u64) as u32;
                    self.update_call(&call, |i| i.phase = CallPhase::Active);
                }
                Signal::MediaState { muted, camera_on } => {
                    self.update_call(&call, |i| {
                        i.remote_muted = muted;
                        i.remote_camera_on = camera_on;
                    });
                    if camera_on {
                        lock(&call.video_rx).need_keyframe = true;
                    }
                }
                Signal::KeyframeRequest => {
                    call.counters.kf_recv.fetch_add(1, Ordering::Relaxed);
                    lock(&call.video_tx).need_keyframe = true;
                    call.deliver(Out::Keyframe);
                }
                Signal::Report {
                    audio_received,
                    audio_expected,
                    video_frames,
                    video_lost,
                    ..
                } => {
                    let a_loss = if audio_expected > 0 {
                        1.0 - audio_received.min(audio_expected) as f64 / audio_expected as f64
                    } else {
                        0.0
                    };
                    let v_loss = if video_frames + video_lost > 0 {
                        video_lost as f64 / (video_frames + video_lost) as f64
                    } else {
                        0.0
                    };
                    let bw = lock(&call.conn).as_ref().and_then(|c| {
                        c.paths()
                            .iter()
                            .find(|p| p.is_selected())
                            .and_then(|p| p.stats().bandwidth_estimate)
                            .map(|b| (b / 1000).min(u32::MAX as u64) as u32)
                    });
                    let (hint, abps, aloss) = {
                        let mut r = lock(&call.rate);
                        let h = r.on_report(a_loss.max(v_loss), bw);
                        (h, r.audio_bps, r.audio_loss_pct)
                    };
                    if let Some(e) = lock(&call.encoder).as_mut() {
                        e.set_bitrate(abps);
                        e.set_packet_loss(aloss);
                    }
                    if let Some(k) = hint {
                        call.deliver(Out::Bitrate(k));
                    }
                }
                Signal::End { .. } => return self.end_call(&call, "ended", None),
                Signal::Decline => return self.end_call(&call, "declined", None),
                Signal::Busy => return self.end_call(&call, "busy", None),
                Signal::Offer { .. } | Signal::Ringing | Signal::Accept { .. } => {}
            }
        }
    }

    async fn audio_rx(self: Arc<Self>, call: Arc<Call>, conn: Connection) {
        loop {
            let d = tokio::select! {
                _ = call.cancel.cancelled() => return,
                d = conn.read_datagram() => d,
            };
            let Ok(d) = d else { return };
            let Ok(p) = AudioPacket::decode(&d) else {
                continue;
            };
            let now = Instant::now();
            {
                let mut w = lock(&call.window);
                w.received += 1;
                w.bytes += d.len() as u64;
                w.first = Some(match w.first {
                    Some(f) if (p.seq.wrapping_sub(f) as i32) >= 0 => f,
                    _ => p.seq,
                });
                w.last = Some(match w.last {
                    Some(l) if (l.wrapping_sub(p.seq) as i32) >= 0 => l,
                    _ => p.seq,
                });
            }
            call.counters
                .audio_bytes_rx
                .fetch_add(d.len() as u64, Ordering::Relaxed);
            lock(&call.jitter).push(p.seq, p.payload, now);
        }
    }

    async fn playout(self: Arc<Self>, call: Arc<Call>) {
        let mut dec = match Decoder::new() {
            Ok(d) => d,
            Err(e) => {
                tracing::warn!("opus decoder: {e}");
                return;
            }
        };
        let mut tick = tokio::time::interval(Duration::from_millis(20));
        // Burst keeps the long-run rate at exactly 50 frames a second: a late tick is followed by
        // catch-up ticks. (Delay would shift the schedule for good on every stall, so the phone
        // would receive a little less than real time and its speaker queue would run dry.) A
        // catch-up pop finds its packet because the jitter buffer is sized for the worst recent
        // delay, not the average.
        tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Burst);
        loop {
            tokio::select! {
                _ = call.cancel.cancelled() => return,
                _ = tick.tick() => {}
            }
            if !call.media_on.load(Ordering::Relaxed) {
                return;
            }
            let p = lock(&call.jitter).pop();
            let pcm = match p {
                Playout::Packet(b) => dec.decode(&b),
                Playout::Fec(next) => dec.decode_fec(&next),
                Playout::Conceal => dec.conceal(),
                Playout::Silence => vec![0i16; hop_media::FRAME],
            };
            call.deliver(Out::Audio(pcm));
        }
    }

    async fn video_rx_loop(self: Arc<Self>, call: Arc<Call>, conn: Connection) {
        let mut check = tokio::time::interval(Duration::from_millis(50));
        loop {
            tokio::select! {
                _ = call.cancel.cancelled() => return,
                _ = check.tick() => self.drain_video(&call, Instant::now()),
                s = conn.accept_uni() => {
                    let Ok(mut s) = s else { return };
                    let call = call.clone();
                    let me = self.clone();
                    self.rt.spawn(async move {
                        let res = tokio::time::timeout(Duration::from_secs(10), async {
                            let mut hdr = [0u8; VIDEO_HEADER_LEN];
                            s.read_exact(&mut hdr).await.map_err(|e| e.to_string())?;
                            let h = VideoHeader::decode(&hdr).map_err(|e| e.to_string())?;
                            let mut buf = vec![0u8; h.len as usize];
                            s.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
                            Ok::<_, String>((h, buf))
                        })
                        .await;
                        if let Ok(Ok((h, buf))) = res {
                            call.counters
                                .video_bytes_rx
                                .fetch_add(buf.len() as u64, Ordering::Relaxed);
                            lock(&call.video_rx)
                                .pending
                                .insert(h.seq, (buf, h.keyframe, h.ts_us));
                            me.drain_video(&call, Instant::now());
                        }
                    });
                }
            }
        }
    }

    /// Delivers pending video frames in order, skipping a missing frame
    /// after a short wait (then dropping deltas until a keyframe, which is
    /// requested from the sender).
    fn drain_video(&self, call: &Arc<Call>, now: Instant) {
        let mut out = Vec::new();
        let mut request = false;
        {
            let mut v = lock(&call.video_rx);
            // Bounded memory: keep at most 64 pending frames.
            while v.pending.len() > 64 {
                let first = v.pending.keys().next().copied();
                if let Some(f) = first {
                    v.pending.remove(&f);
                }
            }
            loop {
                let Some((&first, _)) = v.pending.iter().next() else {
                    v.gap_since = None;
                    break;
                };
                let next = *v.next.get_or_insert(first);
                if (first.wrapping_sub(next) as i32) < 0 {
                    // Stale (older than what we already delivered or skipped).
                    v.pending.remove(&first);
                    continue;
                }
                if first == next {
                    let Some((f, k, ts)) = v.pending.remove(&first) else {
                        break;
                    };
                    v.next = Some(next.wrapping_add(1));
                    v.gap_since = None;
                    if v.need_keyframe && !k {
                        continue;
                    }
                    v.need_keyframe = false;
                    out.push((f, k, ts));
                    continue;
                }
                // Gap before `first`: jump at once to a pending keyframe,
                // else wait a little for the missing frame.
                let kf = v.pending.iter().find(|(_, (_, k, _))| *k).map(|(s, _)| *s);
                let since = *v.gap_since.get_or_insert(now);
                if let Some(k) = kf {
                    let lost = k.wrapping_sub(next);
                    call.counters
                        .video_lost
                        .fetch_add(lost as u64, Ordering::Relaxed);
                    lock(&call.window).video_lost += lost;
                    v.next = Some(k);
                    v.gap_since = None;
                    continue;
                }
                if now.duration_since(since) >= VIDEO_REORDER_WAIT {
                    let lost = first.wrapping_sub(next);
                    call.counters
                        .video_lost
                        .fetch_add(lost as u64, Ordering::Relaxed);
                    lock(&call.window).video_lost += lost;
                    v.next = Some(first);
                    v.gap_since = None;
                    v.need_keyframe = true;
                    continue;
                }
                break;
            }
            if v.need_keyframe
                && (!v.pending.is_empty() || v.next.is_some())
                && v.last_kf_request
                    .is_none_or(|t| now.duration_since(t) >= KEYFRAME_REQUEST_GAP)
            {
                v.last_kf_request = Some(now);
                request = true;
            }
        }
        if request && call.media_on.load(Ordering::Relaxed) && lock(&call.info).remote_camera_on {
            call.counters.kf_sent.fetch_add(1, Ordering::Relaxed);
            call.signal(Signal::KeyframeRequest);
        }
        for (f, k, ts) in out {
            call.counters
                .video_delivered
                .fetch_add(1, Ordering::Relaxed);
            lock(&call.window).video_frames += 1;
            call.deliver(Out::Video(f, k, ts));
        }
    }

    /// Pings, receiver reports, and the silence watchdog.
    async fn periodic(self: Arc<Self>, call: Arc<Call>) {
        let mut ping = tokio::time::interval(PING_EVERY);
        let mut report = tokio::time::interval(REPORT_EVERY);
        let mut reports: u32 = 0;
        lock(&call.window).started = Some(Instant::now());
        loop {
            tokio::select! {
                _ = call.cancel.cancelled() => return,
                _ = ping.tick() => {
                    call.signal(Signal::Ping { t_us: now_us() });
                    if lock(&call.last_signal).elapsed() > SILENCE_TIMEOUT {
                        return self.end_call(&call, "connection lost", Some(EndReason::Error));
                    }
                }
                _ = report.tick() => {
                    let w = std::mem::take(&mut *lock(&call.window));
                    let now = Instant::now();
                    lock(&call.window).started = Some(now);
                    let interval = w.started.map(|s| now.duration_since(s)).unwrap_or(REPORT_EVERY);
                    let ms = interval.as_millis().max(1) as u32;
                    let expected = match (w.first, w.last) {
                        (Some(f), Some(l)) => l.wrapping_sub(f).saturating_add(1),
                        _ => 0,
                    };
                    let js = lock(&call.jitter).stats();
                    let video_bytes = call.counters.video_bytes_rx.swap(0, Ordering::Relaxed);
                    {
                        let mut m = lock(&call.measured);
                        if expected > 0 {
                            m.loss_pct = 100.0 * (1.0 - w.received.min(expected) as f32 / expected as f32);
                        }
                        m.audio_kbps = (w.bytes * 8 / ms as u64) as u32;
                        m.video_kbps = (video_bytes * 8 / ms as u64) as u32;
                    }
                    reports += 1;
                    if reports.is_multiple_of(STATS_LOG_EVERY) {
                        self.log_stats(&call, "call stats");
                    }
                    call.signal(Signal::Report {
                        audio_received: w.received,
                        audio_expected: expected,
                        jitter_us: (js.jitter_ms * 1000.0) as u32,
                        video_frames: w.video_frames,
                        video_lost: w.video_lost,
                        recv_bytes: (w.bytes + video_bytes).min(u32::MAX as u64) as u32,
                        interval_ms: ms,
                    });
                }
            }
        }
    }

    /// One logcat/stderr line with the live figures and totals, for field debugging
    /// (`adb logcat -s hop | grep "call stats"`).
    fn log_stats(&self, call: &Arc<Call>, what: &'static str) {
        if let Ok(s) = self.call_stats(&call.id) {
            let js = lock(&call.jitter).stats();
            tracing::info!(
                call = %call.id_str,
                rtt_ms = s.rtt_ms,
                loss_pct = format_args!("{:.1}", s.loss_pct),
                jitter_ms = format_args!("{:.1}", s.jitter_ms),
                audio_kbps = s.audio_kbps,
                video_kbps = s.video_kbps,
                direct = s.direct,
                audio_sent = s.audio_sent,
                audio_received = s.audio_received,
                audio_played = s.audio_played,
                audio_fec = s.audio_fec,
                audio_concealed = s.audio_concealed,
                audio_late = js.late,
                audio_trimmed = js.dropped_for_latency,
                jitter_depth_ms = format_args!("{:.0}", js.depth_ms),
                jitter_target_ms = format_args!("{:.0}", js.target_ms),
                video_sent = s.video_sent,
                video_delivered = s.video_delivered,
                video_dropped_send = s.video_dropped_send,
                kf_req_sent = s.keyframe_requests_sent,
                kf_req_recv = s.keyframe_requests_received,
                "{what}"
            );
        }
    }

    pub(crate) fn end_all_calls(&self) {
        let calls: Vec<Arc<Call>> = lock(&self.calls.map).values().cloned().collect();
        for c in calls {
            c.signal(Signal::End {
                reason: EndReason::Hangup,
            });
            c.cancel.cancel();
            if let Some(conn) = lock(&c.conn).take() {
                conn.close(0u32.into(), b"shutdown");
            }
        }
        lock(&self.calls.map).clear();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn call_id_roundtrip() {
        let id = [0xab; 16];
        assert_eq!(parse_call_id(&call_id_str(&id)), Some(id));
        assert_eq!(parse_call_id("zz"), None);
        assert_eq!(parse_call_id(&"g".repeat(32)), None);
    }
}
