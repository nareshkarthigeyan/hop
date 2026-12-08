//! Network health ("How reachable am I"): which pubs hold my feed, when each
//! last finished a sync with me, and how far my posts can travel (hop 1 and
//! hop 2 of the follow graph).
//!
//! Everything here is cheap: one hop-graph query, two indexed post lookups,
//! and one small meta row per pub. Sync times are recorded when a pub
//! finishes answering our Hello (`NetEvent::SyncDone`), throttled so a busy
//! connection writes at most once a minute per pub.

use std::time::{SystemTime, UNIX_EPOCH};

use hop_proto::PublicKey;

use crate::node::HopNode;
use crate::types::HopError;

/// Meta key prefix for a pub's last sync: `pub_sync:<feed id>` →
/// 16 bytes, big-endian `i64` unix ms ‖ `u64` seq of my feed the pub holds.
const META_PUB_SYNC: &str = "pub_sync:";
/// Rewrite an unchanged record at most this often.
const SYNC_WRITE_EVERY_MS: i64 = 60_000;

/// One pub, as seen from this phone.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct PubHealth {
    pub feed: String,
    /// Display name from the pub's profile, if known.
    pub name: Option<String>,
    /// Chosen automatically from the directory (not configured).
    pub auto: bool,
    /// A sync connection to it is open right now.
    pub connected: bool,
    /// Unix ms of the last finished sync, if there ever was one.
    pub last_sync_ms: Option<i64>,
    /// Highest seq of my feed the pub is known to hold (0 = none).
    pub my_seq: u64,
}

/// Snapshot for the "How reachable am I" screen.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct NetworkHealth {
    /// Connected to a relay or any peer.
    pub online: bool,
    /// Live sync connections (friends, pubs, anyone).
    pub peers: u32,
    /// Accounts I follow (hop 1).
    pub following: u32,
    /// Friends of friends (hop 2): followed by someone I follow, not by me.
    pub friends_of_friends: u32,
    pub pubs: Vec<PubHealth>,
    /// Seq of my newest post or reply; None if I never posted.
    pub latest_post_seq: Option<u64>,
    /// Unix ms of that post.
    pub latest_post_ts: Option<i64>,
    /// Pubs known to hold that post (live connections and recorded syncs).
    pub latest_post_pubs: u32,
}

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn sync_key(pk: &PublicKey) -> String {
    format!("{META_PUB_SYNC}{}", pk.to_feed_id())
}

/// Decodes a `pub_sync` record; anything malformed reads as none.
fn decode_sync(bytes: &[u8]) -> Option<(i64, u64)> {
    let ms: [u8; 8] = bytes.get(0..8)?.try_into().ok()?;
    let seq: [u8; 8] = bytes.get(8..16)?.try_into().ok()?;
    Some((i64::from_be_bytes(ms), u64::from_be_bytes(seq)))
}

fn encode_sync(ms: i64, seq: u64) -> [u8; 16] {
    let mut out = [0u8; 16];
    out[..8].copy_from_slice(&ms.to_be_bytes());
    out[8..].copy_from_slice(&seq.to_be_bytes());
    out
}

impl HopNode {
    fn pub_sync(&self, pk: &PublicKey) -> Option<(i64, u64)> {
        let raw = self.store().meta_get(&sync_key(pk)).ok().flatten()?;
        decode_sync(&raw)
    }

    /// The seq of my feed each live peer is known to hold.
    fn live_my_seqs(&self) -> Vec<(PublicKey, u64)> {
        let me = self.public_key();
        self.with_net(|n| n.peers_listing(&me)).unwrap_or_default()
    }

    /// A peer finished a sync round with us. If it is one of my pubs, record
    /// when, and how much of my feed it holds.
    pub(crate) fn record_sync_done(&self, peer: PublicKey) {
        if !self.store().is_pub(&peer).unwrap_or(false) {
            return;
        }
        let seq = self
            .live_my_seqs()
            .into_iter()
            .find(|(p, _)| *p == peer)
            .map(|(_, s)| s)
            .unwrap_or(0);
        let now = now_ms();
        let prev = self.pub_sync(&peer);
        let stale = match prev {
            Some((ms, s)) => s != seq || now - ms >= SYNC_WRITE_EVERY_MS,
            None => true,
        };
        if stale {
            // A pub never loses messages it held; keep the higher seq.
            let seq = seq.max(prev.map(|(_, s)| s).unwrap_or(0));
            let _ = self
                .store()
                .meta_set(&sync_key(&peer), &encode_sync(now, seq));
        }
    }
}

#[uniffi::export]
impl HopNode {
    /// Kotlin: `networkHealth`. How reachable this phone and its posts are.
    pub fn network_health(&self) -> Result<NetworkHealth, HopError> {
        let status = self.status()?;
        let me = self.public_key();
        let (following, fof, latest) = {
            let store = self.store();
            let hops = store.hops()?;
            let top = store.posts_by(&me, false, 1, None)?;
            let replies = store.posts_by(&me, true, 1, None)?;
            let latest = top
                .into_iter()
                .chain(replies)
                .max_by_key(|p| p.seq)
                .map(|p| (p.seq, p.ts));
            (hops.at(1).len() as u32, hops.at(2).len() as u32, latest)
        };
        let live = self.live_my_seqs();
        let mut pubs = Vec::new();
        for info in self.pubs_info()? {
            let Ok(pk) = PublicKey::parse(&info.feed) else {
                continue;
            };
            let recorded = self.pub_sync(&pk);
            let live_seq = live.iter().find(|(p, _)| *p == pk).map(|(_, s)| *s);
            let my_seq = live_seq
                .unwrap_or(0)
                .max(recorded.map(|(_, s)| s).unwrap_or(0));
            pubs.push(PubHealth {
                feed: info.feed,
                name: info.name,
                auto: info.auto,
                connected: info.connected,
                last_sync_ms: recorded.map(|(ms, _)| ms),
                my_seq,
            });
        }
        let latest_post_pubs = match latest {
            Some((seq, _)) => pubs.iter().filter(|p| p.my_seq >= seq).count() as u32,
            None => 0,
        };
        Ok(NetworkHealth {
            online: status.online,
            peers: status.peers,
            following,
            friends_of_friends: fof,
            pubs,
            latest_post_seq: latest.map(|(s, _)| s),
            latest_post_ts: latest.map(|(_, t)| t),
            latest_post_pubs,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sync_record_round_trips() {
        let b = encode_sync(1_700_000_000_123, 42);
        assert_eq!(decode_sync(&b), Some((1_700_000_000_123, 42)));
    }

    #[test]
    fn malformed_sync_record_reads_as_none() {
        assert_eq!(decode_sync(&[]), None);
        assert_eq!(decode_sync(&[1, 2, 3]), None);
        assert_eq!(decode_sync(&[0u8; 15]), None);
        // Longer records (a future format) still read their prefix.
        assert_eq!(decode_sync(&[0u8; 20]), Some((0, 0)));
    }
}
