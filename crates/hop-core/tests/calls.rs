//! 1:1 calls end to end over real iroh endpoints on localhost.

mod common;

use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use common::*;
use hop_core::hop_net::MediaSink;
use hop_core::{CallState, HopEvent, HopListener, HopNode, NodeConfig};

fn follow(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
}

fn node(net: &mut Net) -> Arc<HopNode> {
    let n = net.node();
    n.post("hello".into(), None, None).unwrap();
    n
}

/// Mutual follows, waiting until each holds the other.
fn friends(a: &HopNode, b: &HopNode) {
    follow(a, b);
    follow(b, a);
    assert!(wait_until(T, || holds(a, b) && holds(b, a)).is_some());
}

#[derive(Clone, Default)]
struct Recorder(Arc<Mutex<Vec<HopEvent>>>);

impl HopListener for Recorder {
    fn on_event(&self, event: HopEvent) {
        self.0.lock().unwrap().push(event);
    }
}

impl Recorder {
    /// States seen for `call_id` (or any call when empty), in order.
    fn states(&self, call_id: &str) -> Vec<CallState> {
        self.0
            .lock()
            .unwrap()
            .iter()
            .filter_map(|e| match e {
                HopEvent::CallState {
                    call_id: id, state, ..
                } if call_id.is_empty() || id == call_id => Some(state.clone()),
                _ => None,
            })
            .collect()
    }
    fn has_state(&self, call_id: &str, s: &CallState) -> bool {
        self.states(call_id).contains(s)
    }
    fn ended(&self, call_id: &str) -> Option<String> {
        self.states(call_id).into_iter().find_map(|s| match s {
            CallState::Ended { reason } => Some(reason),
            _ => None,
        })
    }
    fn incoming(&self) -> Option<String> {
        self.0.lock().unwrap().iter().find_map(|e| match e {
            HopEvent::CallState {
                call_id,
                state: CallState::Incoming,
                ..
            } => Some(call_id.clone()),
            _ => None,
        })
    }
    fn remote_muted(&self, call_id: &str) -> bool {
        self.0.lock().unwrap().iter().any(|e| {
            matches!(e, HopEvent::CallState { call_id: id, remote_muted: true, .. } if id == call_id)
        })
    }
}

#[derive(Default)]
struct SinkData {
    audio: Vec<(Instant, f64)>,
    video: Vec<(u32, bool)>,
    keyframe_requests: u32,
    bitrate_hints: Vec<u32>,
}

#[derive(Clone, Default)]
struct Sink(Arc<Mutex<SinkData>>);

impl MediaSink for Sink {
    fn on_audio(&self, _call_id: &str, pcm: Vec<i16>) {
        let rms =
            (pcm.iter().map(|&s| (s as f64).powi(2)).sum::<f64>() / pcm.len().max(1) as f64).sqrt();
        self.0.lock().unwrap().audio.push((Instant::now(), rms));
    }
    fn on_video(&self, _call_id: &str, frame: Vec<u8>, keyframe: bool, _ts_us: i64) {
        let seq = u32::from_be_bytes(frame[..4].try_into().unwrap());
        self.0.lock().unwrap().video.push((seq, keyframe));
    }
    fn on_bitrate_hint(&self, _call_id: &str, kbps: u32) {
        self.0.lock().unwrap().bitrate_hints.push(kbps);
    }
    fn on_keyframe_request(&self, _call_id: &str) {
        self.0.lock().unwrap().keyframe_requests += 1;
    }
}

struct Party {
    node: Arc<HopNode>,
    rec: Recorder,
    sink: Sink,
}

fn party(n: Arc<HopNode>) -> Party {
    let rec = Recorder::default();
    n.set_listener(Box::new(rec.clone()));
    let sink = Sink::default();
    n.set_media_sink(Some(Arc::new(sink.clone())));
    Party { node: n, rec, sink }
}

/// Starts a call from `a` to `b`, `b` accepts; both reach Active.
fn connect(a: &Party, b: &Party, video: bool) -> String {
    let id = a.node.call_start(b.node.feed_id(), video).unwrap();
    assert!(wait_until(T, || b.rec.incoming().as_deref() == Some(id.as_str())).is_some());
    assert!(wait_until(T, || a.rec.has_state(&id, &CallState::Ringing)).is_some());
    b.node.call_accept(id.clone(), video).unwrap();
    assert!(
        wait_until(T, || a.rec.has_state(&id, &CallState::Active)
            && b.rec.has_state(&id, &CallState::Active))
        .is_some(),
        "both sides should become Active: {:?} / {:?}",
        a.rec.states(&id),
        b.rec.states(&id)
    );
    id
}

const FRAME: usize = 960; // 20 ms at 48 kHz

/// The tests in this file run real-time calls (paced audio, latency and jitter
/// measurements). Run in parallel they compete for the same cores and the
/// measurements become meaningless on small CI machines, so they take turns.
static REALTIME: Mutex<()> = Mutex::new(());

fn serial() -> std::sync::MutexGuard<'static, ()> {
    REALTIME.lock().unwrap_or_else(|e| e.into_inner())
}

#[test]
fn full_call_audio_video_mute_end() {
    let _serial = serial();
    let mut net = Net::new();
    let (a, b) = (node(&mut net), node(&mut net));
    friends(&a, &b);
    let (a, b) = (party(a), party(b));
    let id = connect(&a, &b, true);

    // ---- 5 s of 440 Hz in 0.5 s bursts (one per second), paced at 20 ms.
    let frames = 250;
    let mut burst_starts = Vec::new();
    let t0 = Instant::now();
    for i in 0..frames {
        let on = i % 50 < 25;
        let pcm: Vec<i16> = (0..FRAME)
            .map(|k| {
                if on {
                    let t = (i * FRAME + k) as f64 / 48_000.0;
                    (8000.0 * (2.0 * std::f64::consts::PI * 440.0 * t).sin()) as i16
                } else {
                    0
                }
            })
            .collect();
        if i % 50 == 0 {
            burst_starts.push(Instant::now());
        }
        a.node.call_send_audio(id.clone(), pcm).unwrap();
        // Pace like a real capture device.
        let next = t0 + Duration::from_millis(20 * (i as u64 + 1));
        if let Some(d) = next.checked_duration_since(Instant::now()) {
            std::thread::sleep(d);
        }
    }
    // Let the jitter buffer drain.
    std::thread::sleep(Duration::from_millis(500));
    let audio = b.sink.0.lock().unwrap().audio.clone();
    // Rising edges of energy at the receiver.
    let mut edges = Vec::new();
    let mut quiet = 0;
    for (t, rms) in &audio {
        if *rms > 1500.0 {
            if quiet >= 5 {
                edges.push(*t);
            }
            quiet = 0;
        } else if *rms < 300.0 {
            quiet += 1;
        }
    }
    let mut latencies = Vec::new();
    for e in &edges {
        if let Some(s) = burst_starts.iter().rev().find(|s| *s <= e) {
            latencies.push(e.duration_since(*s).as_secs_f64() * 1000.0);
        }
    }
    let sa = a.node.call_stats_full(&id).unwrap();
    let sb = b.node.call_stats_full(&id).unwrap();
    let loss = 1.0 - sb.audio_received as f64 / sa.audio_sent.max(1) as f64;
    let mean = latencies.iter().sum::<f64>() / latencies.len().max(1) as f64;
    println!(
        "AUDIO sent={} received={} played={} fec={} concealed={} loss={:.2}% \
         latency_ms(mean)={:.1} edges={:?} rtt_ms={} jitter_ms={:.2} kbps={}",
        sa.audio_sent,
        sb.audio_received,
        sb.audio_played,
        sb.audio_fec,
        sb.audio_concealed,
        loss * 100.0,
        mean,
        latencies.iter().map(|l| *l as u32).collect::<Vec<_>>(),
        sb.rtt_ms,
        sb.jitter_ms,
        sb.audio_kbps,
    );
    assert_eq!(sa.audio_sent, frames as u64);
    assert!(loss < 0.02, "audio loss {loss}");
    assert!(latencies.len() >= 4, "bursts detected: {}", latencies.len());
    assert!(mean < 250.0, "mouth-to-ear latency {mean} ms");
    // Audio is real audio: the bursts carry energy, the gaps are quiet.
    assert!(audio.iter().filter(|(_, r)| *r > 3000.0).count() >= 100);
    assert!(audio.iter().filter(|(_, r)| *r < 100.0).count() >= 100);
    // No artefacts: nothing louder than the source (8000/√2 ≈ 5657).
    let loudest = audio.iter().map(|(_, r)| *r).fold(0.0, f64::max);
    assert!(loudest < 7000.0, "loudest frame rms {loudest}");

    // ---- Video: 60 frames at 30 fps, keyframe every 30.
    let kf_before = a.sink.0.lock().unwrap().keyframe_requests;
    for seq in 0u32..60 {
        let mut f = seq.to_be_bytes().to_vec();
        f.resize(4000, (seq % 251) as u8);
        a.node
            .call_send_video(id.clone(), f, seq % 30 == 0, seq as i64 * 33_333)
            .unwrap();
        std::thread::sleep(Duration::from_millis(33));
    }
    assert!(wait_until(T, || b.sink.0.lock().unwrap().video.len() >= 55).is_some());
    let video = b.sink.0.lock().unwrap().video.clone();
    assert!(
        video.windows(2).all(|w| w[0].0 < w[1].0),
        "video out of order"
    );
    assert!(video[0].1, "first delivered frame must be a keyframe");
    b.node.call_request_keyframe(id.clone()).unwrap();
    assert!(
        wait_until(T, || a.sink.0.lock().unwrap().keyframe_requests > kf_before).is_some(),
        "keyframe request should reach the sender"
    );
    let sb = b.node.call_stats(id.clone()).unwrap();
    println!(
        "VIDEO delivered={} of 60, stats={sb:?}, hints={:?}",
        video.len(),
        b.sink.0.lock().unwrap().bitrate_hints
    );

    // ---- Mute propagates.
    a.node.call_set_muted(id.clone(), true).unwrap();
    assert!(wait_until(T, || b.rec.remote_muted(&id)).is_some());

    // ---- End.
    a.node.call_end(id.clone()).unwrap();
    assert!(
        wait_until(T, || a.rec.ended(&id).is_some()
            && b.rec.ended(&id).is_some())
        .is_some()
    );
    assert_eq!(a.rec.ended(&id).as_deref(), Some("hangup"));
    assert_eq!(b.rec.ended(&id).as_deref(), Some("ended"));
    assert!(a.node.call_send_audio(id.clone(), vec![0; FRAME]).is_err());
}

#[test]
fn decline_and_busy() {
    let _serial = serial();
    let mut net = Net::new();
    let (a, b, c) = (node(&mut net), node(&mut net), node(&mut net));
    friends(&a, &b);
    friends(&c, &b);
    let (a, b, c) = (party(a), party(b), party(c));

    let id = a.node.call_start(b.node.feed_id(), false).unwrap();
    assert!(wait_until(T, || b.rec.incoming().as_deref() == Some(id.as_str())).is_some());
    b.node.call_decline(id.clone()).unwrap();
    assert!(wait_until(T, || a.rec.ended(&id).is_some()).is_some());
    assert_eq!(a.rec.ended(&id).as_deref(), Some("declined"));
    assert_eq!(b.rec.ended(&id).as_deref(), Some("declined"));

    // B is in a call with A; C gets "busy".
    b.rec.0.lock().unwrap().clear();
    let id = connect(&a, &b, false);
    let cid = c.node.call_start(b.node.feed_id(), false).unwrap();
    assert!(wait_until(T, || c.rec.ended(&cid).is_some()).is_some());
    assert_eq!(c.rec.ended(&cid).as_deref(), Some("busy"));
    assert!(!b.rec.has_state(&cid, &CallState::Incoming));
    // One call at a time on my side too.
    assert!(a.node.call_start(c.node.feed_id(), false).is_err());
    a.node.call_end(id.clone()).unwrap();
    assert!(wait_until(T, || b.rec.ended(&id).is_some()).is_some());
}

#[test]
fn ring_timeout() {
    let _serial = serial();
    let mut net = Net::new();
    let mut opts = net.opts(false);
    opts.net.as_mut().unwrap().ring_timeout = Duration::from_secs(3);
    let (da, db) = (net.dir(), net.dir());
    let a = HopNode::open_with(&da, NodeConfig::default(), opts.clone()).unwrap();
    let b = HopNode::open_with(&db, NodeConfig::default(), opts).unwrap();
    for n in [&a, &b] {
        n.start().unwrap();
        n.post("hello".into(), None, None).unwrap();
    }
    friends(&a, &b);
    let (a, b) = (party(a), party(b));
    let id = a.node.call_start(b.node.feed_id(), false).unwrap();
    assert!(wait_until(T, || b.rec.incoming().is_some()).is_some());
    assert!(
        wait_until(Duration::from_secs(10), || a.rec.ended(&id).is_some()
            && b.rec.ended(&id).is_some())
        .is_some()
    );
    assert_eq!(a.rec.ended(&id).as_deref(), Some("no answer"));
    assert_eq!(b.rec.ended(&id).as_deref(), Some("missed"));
    assert!(b.node.call_accept(id, false).is_err());
}

#[test]
fn default_ring_timeout_is_45s() {
    let _serial = serial();
    assert_eq!(
        hop_core::hop_net::call::RING_TIMEOUT,
        Duration::from_secs(45)
    );
    assert_eq!(
        hop_core::NetConfig::default().ring_timeout,
        Duration::from_secs(45)
    );
}

#[test]
fn calls_outside_network_or_blocked_are_refused() {
    let _serial = serial();
    let mut net = Net::new();
    let (a, b, d, e) = (
        node(&mut net),
        node(&mut net),
        node(&mut net),
        node(&mut net),
    );
    friends(&a, &b);
    // D follows A, but A does not replicate D.
    follow(&d, &a);
    assert!(wait_until(T, || holds(&d, &a)).is_some());
    let (a, b, d) = (party(a), party(b), party(d));

    // Outgoing to someone outside my network: refused locally.
    assert!(a.node.call_start(e.feed_id(), false).is_err());
    assert!(a.node.call_start(a.node.feed_id(), false).is_err());

    // Incoming from someone outside my network: refused by A.
    let id = d.node.call_start(a.node.feed_id(), false).unwrap();
    assert!(wait_until(T, || d.rec.ended(&id).is_some()).is_some());
    assert_eq!(d.rec.ended(&id).as_deref(), Some("refused"));
    assert!(a.rec.states("").is_empty(), "A must never ring");

    // Blocked: B blocks A. B cannot call A; A's call to B never rings.
    b.node.block(a.node.feed_id()).unwrap();
    assert!(b.node.call_start(a.node.feed_id(), false).is_err());
    let id = a.node.call_start(b.node.feed_id(), false).unwrap();
    assert!(wait_until(T, || a.rec.ended(&id).is_some()).is_some());
    let r = a.rec.ended(&id).unwrap();
    assert!(r == "refused" || r == "unreachable", "{r}");
    assert!(b.rec.incoming().is_none(), "B must never ring");
}
