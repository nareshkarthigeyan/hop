//! Accepting connections and the peer manager (who to dial, limits,
//! rotation, back-off).

use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

use hop_proto::PublicKey;
use iroh::EndpointAddr;
use iroh::endpoint::Incoming;

use crate::conn;
use crate::shared::{Backoff, Shared, add, lock};

/// Extra outbound slots for explicitly requested peers.
const URGENT_EXTRA: usize = 2;
/// Minimum ticks between rotations when coverage is missing (vs `rotate_every`).
const FAST_ROTATE_TICKS: u32 = 4;
/// Pubs are pinned: redialed with back-off, but never waiting longer than this.
pub(crate) const PUB_BACKOFF_MAX: Duration = Duration::from_secs(30);
/// Group members behind on my group messages are redialed at least this often.
pub(crate) const GROUP_BACKOFF_MAX: Duration = Duration::from_secs(120);
/// How far back a group message of mine keeps me reaching for its members.
const GROUP_REACH_WINDOW: Duration = Duration::from_secs(7 * 24 * 3600);
/// groups (0.8): how long the admins of a group I asked to join (through an
/// invite link) stay dial candidates, so the request reaches one of them.
pub(crate) const JOIN_REACH_WINDOW: Duration = Duration::from_secs(14 * 24 * 3600);

impl Shared {
    pub(crate) async fn accept_loop(self: Arc<Self>) {
        loop {
            let incoming = tokio::select! {
                _ = self.cancel.cancelled() => return,
                i = self.endpoint.accept() => i,
            };
            let Some(incoming) = incoming else {
                return;
            };
            if self.inbound_count() >= self.cfg.max_inbound {
                tracing::debug!("inbound limit reached; refusing");
                incoming.refuse();
                continue;
            }
            tokio::spawn(self.clone().handle_incoming(incoming));
        }
    }

    async fn handle_incoming(self: Arc<Self>, incoming: Incoming) {
        let Ok(accepting) = incoming.accept() else {
            return;
        };
        let timeout = self.cfg.hello_timeout;
        let conn = match tokio::time::timeout(timeout, accepting).await {
            Ok(Ok(c)) => c,
            Ok(Err(e)) => {
                tracing::debug!("incoming handshake failed: {e}");
                return;
            }
            Err(_) => return,
        };
        let remote = PublicKey(*conn.remote_id().as_bytes());
        if remote == self.me || self.store().is_blocked(&remote).unwrap_or(false) {
            conn.close(3u32.into(), b"refused");
            return;
        }
        match conn.alpn() {
            a if a == hop_proto::wire::ALPN => {}
            a if a == hop_proto::blob::ALPN => return self.serve_blobs(conn).await,
            a if a == hop_proto::call::ALPN => return self.handle_call_conn(conn).await,
            a if a == hop_proto::call::PRESENCE_ALPN => {
                return self.handle_presence_conn(conn).await;
            }
            a if a == hop_proto::file::ALPN => return self.handle_file_conn(conn).await,
            a if a == hop_proto::jam::ALPN || a == hop_proto::jam::ALPN_V2 => {
                return self.handle_jam_conn(conn).await;
            }
            a if a == hop_proto::jam_room::ALPN_V3 => {
                return self.handle_jam3_conn(conn).await;
            }
            // multi-device (#126): pairing, handled by the node.
            a if a == hop_proto::device_link::ALPN => {
                let tx = lock(&self.link_tx).clone();
                match tx {
                    Some(tx) => {
                        let _ = tx.send(conn);
                    }
                    None => conn.close(1u32.into(), b"not linking"),
                }
                return;
            }
            _ => {
                conn.close(1u32.into(), b"bad alpn");
                return;
            }
        }
        let (send, recv) = match tokio::time::timeout(timeout, conn.accept_bi()).await {
            Ok(Ok(s)) => s,
            _ => {
                conn.close(1u32.into(), b"no stream");
                return;
            }
        };
        add(&self.stats.conns_accepted, 1);
        conn::run(self, conn, send, recv, false).await;
    }

    /// How many connected peers replicate each feed (listed it in their Hello).
    fn coverage(&self) -> HashMap<PublicKey, usize> {
        let mut cov = HashMap::new();
        for p in self.peers() {
            for f in p.wants().keys() {
                *cov.entry(*f).or_insert(0) += 1;
            }
            *cov.entry(p.remote).or_insert(0) += 1;
        }
        cov
    }

    /// Dial candidates in priority order: explicit requests, pubs, pending
    /// inviters, DM recipients, then feeds that cannot reach us through any
    /// connected peer (uncovered hop 1, my followers when no connected peer
    /// replicates my feed, other uncovered feeds), then covered hop 1, DM
    /// correspondents, hop 2. "Uncovered" = no connected peer listed the feed
    /// in its Hello. Within each of the latter groups, peers we have not
    /// been connected to for longest come first (see `fair_order`). Also
    /// returns the explicit requests and the uncovered feeds.
    fn candidates(
        &self,
        cov: &HashMap<PublicKey, usize>,
    ) -> (Vec<PublicKey>, HashSet<PublicKey>, HashSet<PublicKey>) {
        let urgent: HashSet<PublicKey> = lock(&self.urgent).drain(..).collect();
        let store = self.store();
        let mut out: Vec<PublicKey> = Vec::new();
        let mut seen = HashSet::new();
        let blocked = store.blocked_by_me().unwrap_or_default();
        let mut push = |pk: PublicKey, out: &mut Vec<PublicKey>| {
            if pk != self.me && !blocked.contains(&pk) && seen.insert(pk) {
                out.push(pk);
            }
        };
        for pk in &urgent {
            push(*pk, &mut out);
        }
        // multi-device (#126): my own other devices always come first.
        for pk in store.my_installations().unwrap_or_default() {
            push(pk, &mut out);
        }
        for (pk, _) in store.pubs().unwrap_or_default() {
            push(pk, &mut out);
        }
        for (pk, _) in store.pending_accepts().unwrap_or_default() {
            push(pk, &mut out);
        }
        // groups (0.8): admins of groups I asked to join, like pending
        // inviters: they have no other reason to talk to me yet.
        let join_since = hop_proto::now_ms().saturating_sub(JOIN_REACH_WINDOW.as_millis() as i64);
        for pk in store.pending_join_admins(join_since).unwrap_or_default() {
            push(pk, &mut out);
        }
        for pk in store.dm_recipients().unwrap_or_default() {
            push(pk, &mut out);
        }
        // 0.6: group members who may not hold my latest group message (for
        // example added while offline): reach them directly, whatever covers
        // their feed, until they have it.
        let since = hop_proto::now_ms().saturating_sub(GROUP_REACH_WINDOW.as_millis() as i64);
        let behind = store.group_members_behind(since).unwrap_or_default();
        for pk in &behind {
            push(*pk, &mut out);
        }
        *lock(&self.group_behind) = behind.into_iter().collect();
        let hops = store.hops().unwrap_or_default();
        // Nobody connected replicates my feed, so my posts cannot leave this
        // node: reach out to followers I know of.
        let mut my_followers = if cov.contains_key(&self.account) {
            Vec::new()
        } else {
            let mut f = store.followers_of(&self.account).unwrap_or_default();
            shuffle(&mut f);
            f
        };
        drop(store);
        let repl = self.repl_list();
        // Feeds nobody we are connected to replicates: their posts cannot reach
        // us until we connect to the author (or someone holding it).
        let mut uncovered: HashSet<PublicKey> = repl
            .iter()
            .filter(|f| **f != self.me && **f != self.account && !cov.contains_key(f))
            .copied()
            .collect();
        uncovered.extend(my_followers.iter().copied());
        let last = lock(&self.disconnected_at).clone();
        let hop1 = hops.at(1);
        let (mut hop1_uncovered, mut hop1_covered): (Vec<_>, Vec<_>) =
            hop1.into_iter().partition(|f| uncovered.contains(f));
        let mut other_uncovered: Vec<PublicKey> = repl
            .iter()
            .filter(|f| uncovered.contains(f))
            .copied()
            .collect();
        let mut correspondents: Vec<PublicKey> = repl
            .iter()
            .filter(|p| hops.get(p).is_none())
            .copied()
            .collect();
        let mut hop2 = hops.at(2);
        shuffle(&mut hop2);
        // Uncovered feeds come before covered hop 1: a covered feed already
        // reaches us through some peer, an uncovered one never will until we
        // dial for it. Rotation frees a slot precisely so that they get one.
        for group in [
            &mut hop1_uncovered,
            &mut my_followers,
            &mut other_uncovered,
            &mut hop1_covered,
            &mut correspondents,
            &mut hop2,
        ] {
            fair_order(group, &last);
            for pk in group.iter() {
                push(*pk, &mut out);
            }
        }
        (out, urgent, uncovered)
    }

    fn ready(&self, pk: &PublicKey, now: Instant) -> bool {
        lock(&self.backoff).get(pk).is_none_or(|b| b.next <= now)
    }

    /// Pubs I use (pinned connections: outside the outbound limit, never
    /// rotated out, redialed with a short back-off cap).
    pub(crate) fn pinned(&self) -> HashSet<PublicKey> {
        self.store()
            .pubs()
            .unwrap_or_default()
            .into_iter()
            .map(|(p, _)| p)
            .collect()
    }

    /// Outbound connections that count against `max_outbound` (pubs don't).
    fn unpinned_outbound(&self, pinned: &HashSet<PublicKey>) -> usize {
        let dialing = lock(&self.dialing)
            .iter()
            .filter(|p| !pinned.contains(*p))
            .count();
        let conns = lock(&self.conns)
            .values()
            .filter(|p| p.outbound && !pinned.contains(&p.remote))
            .count();
        conns + dialing
    }

    fn record_failure(&self, pk: PublicKey) {
        let cap = if self.pinned().contains(&pk) {
            self.cfg.backoff_max.min(PUB_BACKOFF_MAX)
        } else if lock(&self.group_behind).contains(&pk) {
            self.cfg.backoff_max.min(GROUP_BACKOFF_MAX)
        } else {
            self.cfg.backoff_max
        };
        let mut b = lock(&self.backoff);
        let e = b.entry(pk).or_insert(Backoff {
            failures: 0,
            next: Instant::now(),
        });
        e.failures = e.failures.saturating_add(1);
        let base = self.cfg.backoff_min.as_millis() as u64;
        let exp = base.saturating_mul(1u64 << e.failures.min(16));
        let capped = exp.min(cap.as_millis() as u64);
        // ±25% jitter.
        let jitter = rand::random_range(0..=capped / 2);
        let delay = capped - capped / 4 + jitter;
        e.next = Instant::now() + Duration::from_millis(delay);
    }

    pub(crate) async fn dialer_loop(self: Arc<Self>) {
        let mut tick = tokio::time::interval(self.cfg.tick);
        let mut last_rotate = Instant::now();
        loop {
            tokio::select! {
                _ = self.cancel.cancelled() => return,
                _ = tick.tick() => {}
                _ = self.dial_notify.notified() => {}
            }
            self.publish_own_addr();
            let now = Instant::now();
            let cov = self.coverage();
            let (candidates, urgent, uncovered) = self.candidates(&cov);
            let pubs = self.pinned();
            let mut outbound = self.unpinned_outbound(&pubs);
            let mut waiting = 0usize;
            let mut waiting_uncovered = 0usize;
            for pk in candidates {
                if self.is_connected(&pk) || lock(&self.dialing).contains(&pk) {
                    continue;
                }
                if !self.ready(&pk, now) {
                    continue;
                }
                // Pubs are pinned: always dialed, outside the limit.
                if pubs.contains(&pk) {
                    lock(&self.dialing).insert(pk);
                    tokio::spawn(self.clone().dial(pk));
                    continue;
                }
                // Explicit requests (DM just sent, invite, follow) may exceed
                // the limit slightly; rotation trims back afterwards.
                let limit = if urgent.contains(&pk) {
                    self.cfg.max_outbound + URGENT_EXTRA
                } else {
                    self.cfg.max_outbound
                };
                if outbound >= limit {
                    waiting += 1;
                    if uncovered.contains(&pk) {
                        waiting_uncovered += 1;
                    }
                    continue;
                }
                outbound += 1;
                tracing::debug!(me = ?self.me, peer = ?pk, uncovered = uncovered.contains(&pk), "dialing");
                lock(&self.dialing).insert(pk);
                tokio::spawn(self.clone().dial(pk));
            }
            // Rotation: at capacity with peers waiting, drop an outbound
            // connection so others get a turn — sooner when some feed in our
            // set is not replicated by anyone we are connected to.
            let over = self.unpinned_outbound(&pubs) > self.cfg.max_outbound;
            let due = last_rotate.elapsed() >= self.cfg.rotate_every
                || ((waiting_uncovered > 0 || over)
                    && last_rotate.elapsed() >= self.cfg.tick * FAST_ROTATE_TICKS);
            if (waiting > 0 || over) && due {
                last_rotate = Instant::now();
                // Prefer the peer whose loss uncovers the fewest feeds, then the oldest.
                let victim = self
                    .peers()
                    .into_iter()
                    .filter(|p| {
                        p.outbound
                            && !pubs.contains(&p.remote)
                            && !p.is_pub.load(Ordering::Relaxed)
                            && !urgent.contains(&p.remote)
                    })
                    .min_by_key(|p| {
                        let unique = p
                            .wants()
                            .keys()
                            .chain(std::iter::once(&p.remote))
                            .filter(|f| cov.get(*f).copied().unwrap_or(0) <= 1)
                            .count();
                        (unique, p.since)
                    });
                if let Some(v) = victim {
                    tracing::debug!(me = ?self.me, peer = ?v.remote, waiting, waiting_uncovered, "rotating connection");
                    // Do not redial it immediately.
                    self.record_failure(v.remote);
                    v.cancel.cancel();
                    v.conn.close(4u32.into(), b"rotate");
                }
            }
        }
    }

    /// reconnect (#124): follows the home relay connection. Losing or
    /// regaining it changes whether the node is online (the app hears
    /// `PeersChanged`). Regaining it means the network works again: back-offs
    /// earned while it did not go, and everyone due is redialed at once,
    /// whether or not the app reported a network change.
    pub(crate) async fn relay_watch_loop(self: Arc<Self>) {
        use iroh::Watcher as _;
        let mut watcher = self.endpoint.home_relay_status();
        let mut was = self.relay_connected();
        loop {
            let status = tokio::select! {
                _ = self.cancel.cancelled() => return,
                s = watcher.updated() => match s {
                    Ok(s) => s,
                    Err(_) => return,
                },
            };
            let now = status.iter().any(|s| s.is_connected());
            if now == was {
                continue;
            }
            was = now;
            if now {
                tracing::info!("relay connected");
                self.forget_dial_failures();
                self.dial_notify.notify_one();
            } else {
                tracing::info!("relay lost");
            }
            self.emit(crate::NetEvent::PeersChanged);
        }
    }

    async fn dial(self: Arc<Self>, pk: PublicKey) {
        let res = self.dial_inner(pk).await;
        lock(&self.dialing).remove(&pk);
        match res {
            Ok((conn, send, recv)) => {
                add(&self.stats.dials_ok, 1);
                lock(&self.backoff).remove(&pk);
                conn::run(self, conn, send, recv, true).await;
            }
            Err(e) => {
                add(&self.stats.dials_failed, 1);
                tracing::debug!(peer = ?pk, "dial failed: {e}");
                self.record_failure(pk);
            }
        }
    }

    async fn dial_inner(
        &self,
        pk: PublicKey,
    ) -> Result<
        (
            iroh::endpoint::Connection,
            iroh::endpoint::SendStream,
            iroh::endpoint::RecvStream,
        ),
        String,
    > {
        let id = iroh::PublicKey::from_bytes(pk.as_bytes()).map_err(|e| e.to_string())?;
        let addr = EndpointAddr::new(id);
        let conn = tokio::time::timeout(
            self.cfg.dial_timeout,
            self.endpoint.connect(addr, hop_proto::wire::ALPN),
        )
        .await
        .map_err(|_| "dial timeout".to_string())?
        .map_err(|e| e.to_string())?;
        let (send, recv) = tokio::time::timeout(self.cfg.dial_timeout, conn.open_bi())
            .await
            .map_err(|_| "open stream timeout".to_string())?
            .map_err(|e| e.to_string())?;
        Ok((conn, send, recv))
    }
}

/// Never-connected peers first, then the ones whose last connection ended
/// longest ago; ties keep their order. A peer rotated out goes to the back,
/// so successive rotations give every waiting candidate a turn. (Ordering by
/// key alone handed every freed slot back to the same few peers, starving the
/// rest and any feed only they could provide.)
fn fair_order(v: &mut [PublicKey], disconnected_at: &HashMap<PublicKey, Instant>) {
    v.sort_by_key(|p| disconnected_at.get(p).copied());
}

fn shuffle<T>(v: &mut [T]) {
    for i in (1..v.len()).rev() {
        let j = rand::random_range(0..=i);
        v.swap(i, j);
    }
}

#[cfg(test)]
mod tests {
    use std::sync::Mutex;

    use hop_proto::{Content, Identity, Message};
    use hop_store::{BlobStore, Store};
    use iroh::address_lookup::MemoryLookup;

    use super::*;
    use crate::NetConfig;

    /// Candidate order for a node following h[0..4], where h[0] follows `far`
    /// (hop 2). Connected peers list every hop-1 feed but not `far`.
    #[tokio::test(flavor = "multi_thread")]
    async fn uncovered_feeds_and_long_waiting_peers_come_first() {
        let id = Identity::generate();
        let store = Arc::new(Mutex::new(Store::open_in_memory(id.clone()).unwrap()));
        let dir = tempfile::tempdir().unwrap();
        let blobs = Arc::new(Mutex::new(BlobStore::open(dir.path(), 1 << 20).unwrap()));
        let cfg = NetConfig::local_test(MemoryLookup::new());
        let net = crate::Net::start(store.clone(), blobs, &id, cfg)
            .await
            .unwrap();
        let shared = net.shared.clone();

        let h: Vec<Identity> = (0..4).map(|_| Identity::generate()).collect();
        let far = Identity::generate().public();
        {
            let mut s = lock(&store);
            for x in &h {
                s.publish(Content::Follow { feed: x.public() }).unwrap();
            }
            let m = Message::create(&h[0], 1, None, 1, Content::Follow { feed: far }).unwrap();
            s.ingest(&m.raw).unwrap();
        }
        shared.refresh_set();
        assert!(shared.wants_feed(&far));

        let cov: HashMap<PublicKey, usize> = h.iter().map(|x| (x.public(), 1)).collect();
        let pos = |order: &[PublicKey], pk: PublicKey| order.iter().position(|p| *p == pk);

        // `far` reaches us through nobody: it outranks every covered hop-1 peer.
        let (order, _, uncovered) = shared.candidates(&cov);
        assert!(uncovered.contains(&far));
        let far_at = pos(&order, far).unwrap();
        for x in &h {
            assert!(far_at < pos(&order, x.public()).unwrap(), "{order:?}");
        }

        // Among covered hop-1 peers: never connected first, then the one
        // disconnected longest ago; the peer just rotated out comes last.
        let now = Instant::now();
        {
            let mut d = lock(&shared.disconnected_at);
            d.insert(h[0].public(), now);
            d.insert(h[1].public(), now - Duration::from_secs(10));
            d.insert(h[2].public(), now - Duration::from_secs(5));
        }
        let (order, _, _) = shared.candidates(&cov);
        let hop1: Vec<PublicKey> = order
            .into_iter()
            .filter(|p| h.iter().any(|x| x.public() == *p))
            .collect();
        assert_eq!(
            hop1,
            vec![h[3].public(), h[1].public(), h[2].public(), h[0].public()]
        );
        net.shutdown().await;
    }

    async fn lone_net() -> (crate::Net, Arc<Mutex<Store>>) {
        let id = Identity::generate();
        let store = Arc::new(Mutex::new(Store::open_in_memory(id.clone()).unwrap()));
        let dir = tempfile::tempdir().unwrap();
        let blobs = Arc::new(Mutex::new(BlobStore::open(dir.path(), 1 << 20).unwrap()));
        let cfg = NetConfig::local_test(MemoryLookup::new());
        let net = crate::Net::start(store.clone(), blobs, &id, cfg)
            .await
            .unwrap();
        (net, store)
    }

    /// reconnect (#124): back-offs earned while there was no network go with
    /// a network change, so the pub (and friends) are dialed at once.
    #[tokio::test(flavor = "multi_thread")]
    async fn network_change_forgets_dial_failures() {
        let (net, store) = lone_net().await;
        let shared = net.shared.clone();
        let pubk = Identity::generate().public();
        let friend = Identity::generate().public();
        lock(&store).add_pub(&pubk, None).unwrap();
        for _ in 0..8 {
            shared.record_failure(pubk);
            shared.record_failure(friend);
        }
        let now = Instant::now();
        assert!(!shared.ready(&pubk, now));
        assert!(!shared.ready(&friend, now));
        net.network_changed();
        assert!(
            shared.ready(&pubk, Instant::now()),
            "the pub is dialable again"
        );
        assert!(shared.ready(&friend, Instant::now()), "so is the friend");
        net.shutdown().await;
    }

    /// reconnect (#124): a flapping network (10 changes in a row) redials at
    /// most twice: once at once, once after it settles.
    #[tokio::test(flavor = "multi_thread")]
    async fn flapping_network_redials_at_most_twice() {
        let (net, _store) = lone_net().await;
        for _ in 0..10 {
            net.network_changed();
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        assert_eq!(
            net.shared.net_redials.load(Ordering::Relaxed),
            1,
            "one redial at once"
        );
        tokio::time::sleep(crate::shared::NET_CHANGE_QUIET + Duration::from_secs(3)).await;
        assert_eq!(
            net.shared.net_redials.load(Ordering::Relaxed),
            2,
            "one more once settled"
        );
        // A later change is a new burst: redialed at once again.
        net.network_changed();
        assert_eq!(net.shared.net_redials.load(Ordering::Relaxed), 3);
        net.shutdown().await;
    }
}
