//! 1:1 voice and video calls: the uniffi surface over `hop_net::call`.

use std::sync::Arc;

use hop_net::MediaSink;
use hop_net::call::{CallInfo, CallPhase};
use hop_proto::PublicKey;

use crate::node::{HopNode, lock};
use crate::types::*;

pub(crate) fn call_event(info: CallInfo) -> HopEvent {
    let state = match info.phase {
        CallPhase::Outgoing => CallState::Outgoing,
        CallPhase::Ringing => CallState::Ringing,
        CallPhase::Incoming => CallState::Incoming,
        CallPhase::Connecting => CallState::Connecting,
        CallPhase::Active => CallState::Active,
        CallPhase::Ended(reason) => CallState::Ended { reason },
    };
    HopEvent::CallState {
        call_id: info.call_id,
        peer: info.peer.to_feed_id(),
        state,
        video: info.video,
        remote_muted: info.remote_muted,
        remote_camera_on: info.remote_camera_on,
        session: info.session,
    }
}

/// Adapts the app's callback interface to the network's media sink.
struct SinkAdapter(Arc<dyn CallMediaListener>);

impl MediaSink for SinkAdapter {
    fn on_audio(&self, call_id: &str, pcm: Vec<i16>) {
        self.0.on_audio(call_id.to_string(), pcm);
    }
    fn on_video(&self, call_id: &str, frame: Vec<u8>, keyframe: bool, ts_us: i64) {
        self.0.on_video(call_id.to_string(), frame, keyframe, ts_us);
    }
    fn on_bitrate_hint(&self, call_id: &str, kbps: u32) {
        self.0.on_bitrate_hint(call_id.to_string(), kbps);
    }
    fn on_keyframe_request(&self, call_id: &str) {
        self.0.on_keyframe_request(call_id.to_string());
    }
}

fn net_err(e: String) -> HopError {
    if e.contains("no such call") {
        HopError::NotFound
    } else if e.contains("not started") {
        HopError::Network { msg: e }
    } else {
        HopError::Invalid { msg: e }
    }
}

impl HopNode {
    fn call_net<R>(
        &self,
        f: impl FnOnce(&hop_net::Net) -> Result<R, String>,
    ) -> Result<R, HopError> {
        self.with_net(f)
            .ok_or_else(|| HopError::Network {
                msg: "not started".into(),
            })?
            .map_err(net_err)
    }

    /// Sets a Rust-side media sink (tests, CLI).
    pub fn set_media_sink(&self, sink: Option<Arc<dyn MediaSink>>) {
        *lock(&self.inner.media) = sink.clone();
        self.with_net(|n| n.set_media_sink(sink));
    }

    /// Full call statistics including totals (tests, evals).
    pub fn call_stats_full(
        &self,
        call_id: &str,
    ) -> Result<hop_net::call::CallStatsSnapshot, HopError> {
        self.call_net(|n| n.call_stats(call_id))
    }
}

#[uniffi::export]
impl HopNode {
    /// Receives decoded audio and encoded video of every call.
    pub fn set_call_media_listener(&self, listener: Box<dyn CallMediaListener>) {
        let sink: Arc<dyn MediaSink> = Arc::new(SinkAdapter(Arc::from(listener)));
        self.set_media_sink(Some(sink));
    }

    /// Calls `feed` (who must be in my network and not blocked). Returns the call id.
    pub fn call_start(&self, feed: String, video: bool) -> Result<String, HopError> {
        let peer = PublicKey::parse(&feed)
            .map_err(|_| HopError::invalid(format!("not a feed id: {feed}")))?;
        if peer == self.inner.me {
            return Err(HopError::invalid("you cannot call yourself"));
        }
        self.call_net(|n| n.call_start(peer, video))
    }

    /// Starts one leg of a group call. Every leg of the same group call uses the same
    /// `session` (24 lowercase hex characters, see [`HopNode::call_new_session`]); a phone can
    /// be in several calls at once only within one session, and only with other members of
    /// the group the session names.
    pub fn call_start_session(
        &self,
        feed: String,
        video: bool,
        session: String,
    ) -> Result<String, HopError> {
        let peer = PublicKey::parse(&feed)
            .map_err(|_| HopError::invalid(format!("not a feed id: {feed}")))?;
        if peer == self.inner.me {
            return Err(HopError::invalid("you cannot call yourself"));
        }
        if !hop_proto::call::valid_session(&session) {
            return Err(HopError::invalid("not a group call session id"));
        }
        self.call_net(|n| n.call_start_in_session(peer, video, &session))
    }

    /// A fresh session for a new call in group `group_id` (which I must be a member of): the
    /// start of the group's id, so members can find the group, plus random bytes, so every call
    /// has its own session.
    pub fn call_new_session(&self, group_id: String) -> Result<String, HopError> {
        let (gid, s) = self.my_group(&group_id)?;
        if !s.members.contains(&self.inner.me) {
            return Err(HopError::invalid("you are not in this group"));
        }
        let mut nonce = [0u8; 4];
        hop_proto::keys::random_bytes(&mut nonce);
        Ok(hop_proto::call::group_session(&gid, nonce))
    }

    /// Answers an incoming call (`video`: whether I send video).
    pub fn call_accept(&self, call_id: String, video: bool) -> Result<(), HopError> {
        self.call_net(|n| n.call_accept(&call_id, video))
    }

    pub fn call_decline(&self, call_id: String) -> Result<(), HopError> {
        self.call_net(|n| n.call_decline(&call_id))
    }

    /// Hangs up (or cancels an outgoing call that is still ringing).
    pub fn call_end(&self, call_id: String) -> Result<(), HopError> {
        self.call_net(|n| n.call_end(&call_id))
    }

    pub fn call_set_muted(&self, call_id: String, muted: bool) -> Result<(), HopError> {
        self.call_net(|n| n.call_set_muted(&call_id, muted))
    }

    pub fn call_set_camera(&self, call_id: String, on: bool) -> Result<(), HopError> {
        self.call_net(|n| n.call_set_camera(&call_id, on))
    }

    /// 20 ms of 48 kHz mono PCM (960 samples).
    pub fn call_send_audio(&self, call_id: String, pcm: Vec<i16>) -> Result<(), HopError> {
        self.call_net(|n| n.call_send_audio(&call_id, &pcm))
    }

    /// One encoded H.264 access unit (Annex B).
    pub fn call_send_video(
        &self,
        call_id: String,
        frame: Vec<u8>,
        keyframe: bool,
        ts_us: i64,
    ) -> Result<(), HopError> {
        self.call_net(|n| n.call_send_video(&call_id, frame, keyframe, ts_us))
    }

    /// Asks the peer for a keyframe (e.g. my decoder lost sync).
    pub fn call_request_keyframe(&self, call_id: String) -> Result<(), HopError> {
        self.call_net(|n| n.call_request_keyframe(&call_id))
    }

    /// Asks the other members of group `group_id` (which I must be in) whether a call is
    /// running in it, and who is in it. Blocks for up to about 6 s; members on builds older
    /// than 0.4 can't answer. `None` when nobody who answered knows of a call. To join, call
    /// `call_start_session` with the returned session for each participant.
    pub fn call_probe_group(&self, group_id: String) -> Result<Option<LiveGroupCall>, HopError> {
        let (gid, s) = self.my_group(&group_id)?;
        if !s.members.contains(&self.inner.me) {
            return Err(HopError::invalid("you are not in this group"));
        }
        let probe =
            self.with_net(|n| n.call_probe_group(gid))
                .ok_or_else(|| HopError::Network {
                    msg: "not started".into(),
                })?;
        Ok(self.block_on(probe).map(|l| LiveGroupCall {
            session: l.session,
            video: l.video,
            participants: l.participants.iter().map(|p| p.to_feed_id()).collect(),
        }))
    }

    pub fn call_stats(&self, call_id: String) -> Result<CallStats, HopError> {
        let s = self.call_stats_full(&call_id)?;
        Ok(CallStats {
            rtt_ms: s.rtt_ms,
            loss_pct: s.loss_pct,
            jitter_ms: s.jitter_ms,
            audio_kbps: s.audio_kbps,
            video_kbps: s.video_kbps,
            direct: s.direct,
        })
    }
}
