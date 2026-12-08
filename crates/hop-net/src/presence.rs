//! Group-call presence over `hop/callq/1`: lets a member who is not in a group call (they
//! declined, missed it, or came online late) learn that one is running, and who is in it, so
//! they can join by dialling the existing mesh with the call's session.
//!
//! ```text
//! asker                                      member
//!   connect(hop/callq/1), open bi ──SessionQuery{group prefix}──►
//!                                  ◄──SessionAnswer{session?, video, participants}── close
//! ```
//!
//! Only members of the group get an answer (the same check as for a call leg); anyone else
//! hears "no call". Older builds don't serve the ALPN, so asking them fails quietly.

use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;

use hop_proto::PublicKey;
use hop_proto::call::{
    MAX_PRESENCE, PRESENCE_ALPN, SESSION_GROUP_BYTES, SessionAnswer, SessionQuery,
    session_group_prefix,
};
use hop_proto::group::GroupId;
use iroh::EndpointAddr;
use iroh::endpoint::{Connection, RecvStream};

use crate::call::MAX_GROUP_CALL;
use crate::shared::Shared;

/// Each question (dial, ask, answer) is given this long.
pub const PRESENCE_TIMEOUT: Duration = Duration::from_secs(6);
/// Questions answered at once; more are turned away.
const MAX_INFLIGHT: usize = 16;

/// A group call that is running, as members told us.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LiveSession {
    pub session: String,
    pub video: bool,
    /// Members in the call (never me), in no particular order.
    pub participants: Vec<PublicKey>,
}

async fn read_frame(recv: &mut RecvStream) -> Result<Vec<u8>, String> {
    let mut len = [0u8; 4];
    recv.read_exact(&mut len).await.map_err(|e| e.to_string())?;
    let len = u32::from_be_bytes(len) as usize;
    if len > MAX_PRESENCE {
        return Err("presence frame too large".into());
    }
    let mut buf = vec![0u8; len];
    recv.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
    Ok(buf)
}

/// Releases a slot in the in-flight count when dropped.
struct Slot<'a>(&'a std::sync::atomic::AtomicUsize);

impl Drop for Slot<'_> {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::Relaxed);
    }
}

impl Shared {
    /// Answers one presence question on an accepted `hop/callq/1` connection.
    pub(crate) async fn handle_presence_conn(self: Arc<Self>, conn: Connection) {
        let remote = PublicKey(*conn.remote_id().as_bytes());
        if !self.may_call(&remote) {
            conn.close(3u32.into(), b"refused");
            return;
        }
        let inflight = &self.calls.presence_inflight;
        if inflight.fetch_add(1, Ordering::Relaxed) >= MAX_INFLIGHT {
            inflight.fetch_sub(1, Ordering::Relaxed);
            conn.close(5u32.into(), b"busy");
            return;
        }
        let _slot = Slot(inflight);
        let answer = async {
            let (mut send, mut recv) = conn.accept_bi().await.map_err(|e| e.to_string())?;
            let body = read_frame(&mut recv).await?;
            let q = SessionQuery::decode(&body).map_err(|e| e.to_string())?;
            let a = self.live_session(&q.group, &remote);
            let wire = a.encode().map_err(|e| e.to_string())?;
            send.write_all(&wire).await.map_err(|e| e.to_string())?;
            send.finish().map_err(|e| e.to_string())?;
            let _ = send.stopped().await;
            Ok::<(), String>(())
        };
        match tokio::time::timeout(PRESENCE_TIMEOUT, answer).await {
            Ok(Ok(())) => conn.close(0u32.into(), b"done"),
            Ok(Err(e)) => {
                tracing::debug!(peer = ?remote, "presence question failed: {e}");
                conn.close(1u32.into(), b"bad query");
            }
            Err(_) => conn.close(1u32.into(), b"timeout"),
        }
    }

    /// Asks `peer` about a call in the group starting with `prefix`.
    async fn ask_presence(
        &self,
        peer: PublicKey,
        prefix: [u8; SESSION_GROUP_BYTES],
    ) -> Result<SessionAnswer, String> {
        let id = iroh::PublicKey::from_bytes(peer.as_bytes()).map_err(|e| e.to_string())?;
        let conn = self
            .endpoint
            .connect(EndpointAddr::new(id), PRESENCE_ALPN)
            .await
            .map_err(|e| e.to_string())?;
        let (mut send, mut recv) = conn.open_bi().await.map_err(|e| e.to_string())?;
        let wire = SessionQuery { group: prefix }
            .encode()
            .map_err(|e| e.to_string())?;
        send.write_all(&wire).await.map_err(|e| e.to_string())?;
        send.finish().map_err(|e| e.to_string())?;
        let body = read_frame(&mut recv).await?;
        conn.close(0u32.into(), b"thanks");
        SessionAnswer::decode(&body).map_err(|e| e.to_string())
    }

    /// Asks every other member of group `gid` (concurrently, each within [`PRESENCE_TIMEOUT`])
    /// whether a call is running in it. Returns the session most members report, with everyone
    /// they say is in it; `None` when nobody who answered knows of one (or I am not a member).
    pub(crate) async fn probe_group_call(self: Arc<Self>, gid: GroupId) -> Option<LiveSession> {
        let group = self.store().group_state(&gid).ok().flatten()?;
        if !group.members.contains(&self.me) || group.members.len() > MAX_GROUP_CALL {
            return None;
        }
        let mut prefix = [0u8; SESSION_GROUP_BYTES];
        prefix.copy_from_slice(&gid[..SESSION_GROUP_BYTES]);
        let mut asks = tokio::task::JoinSet::new();
        for peer in group.members.iter().copied() {
            if peer == self.me || !self.may_call(&peer) {
                continue;
            }
            let me = self.clone();
            asks.spawn(async move {
                let r = tokio::time::timeout(PRESENCE_TIMEOUT, me.ask_presence(peer, prefix)).await;
                (peer, r)
            });
        }
        // session -> (video, participants, how many members reported it)
        let mut seen: HashMap<String, (bool, Vec<PublicKey>, usize)> = HashMap::new();
        while let Some(done) = asks.join_next().await {
            let Ok((peer, Ok(Ok(answer)))) = done else {
                continue;
            };
            let Some(session) = answer.session else {
                continue;
            };
            // Only a session of this group, and only members of it, count.
            if session_group_prefix(&session) != Some(prefix) {
                tracing::debug!(peer = ?peer, "presence answer for another group ignored");
                continue;
            }
            let e = seen.entry(session).or_insert((false, Vec::new(), 0));
            e.0 |= answer.video;
            e.2 += 1;
            for p in answer.participants.into_iter().map(PublicKey) {
                if p != self.me && group.members.contains(&p) && !e.1.contains(&p) {
                    e.1.push(p);
                }
            }
        }
        seen.into_iter()
            .filter(|(_, (_, people, _))| !people.is_empty())
            .max_by(|a, b| (a.1.2, a.1.1.len(), &b.0).cmp(&(b.1.2, b.1.1.len(), &a.0)))
            .map(|(session, (video, participants, _))| LiveSession {
                session,
                video,
                participants,
            })
    }
}
