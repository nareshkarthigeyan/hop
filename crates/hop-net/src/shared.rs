//! State shared by all network tasks.

use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, RwLock};
use std::time::Instant;

use hop_proto::wire::Frame;
use hop_proto::{Content, InviteAddr, Message, PublicKey, dm};
use hop_store::{BlobStore, NotifKind, Store};
use iroh::Endpoint;
use iroh::address_lookup::MemoryLookup;
use iroh::endpoint::Connection;
use tokio::sync::{Notify, broadcast, mpsc};
use tokio_util::sync::CancellationToken;

use crate::{NetConfig, NetError, NetEvent, NetStatus, to_endpoint_addr};

/// Counters for evaluation and status.
#[derive(Default)]
pub(crate) struct Stats {
    pub msgs_sent: AtomicU64,
    pub msgs_recv: AtomicU64,
    pub msgs_new: AtomicU64,
    pub msgs_dup: AtomicU64,
    pub msgs_rejected: AtomicU64,
    pub msgs_unwanted: AtomicU64,
    pub bytes_sent: AtomicU64,
    pub bytes_recv: AtomicU64,
    pub frames_sent: AtomicU64,
    pub frames_recv: AtomicU64,
    pub dials_ok: AtomicU64,
    pub dials_failed: AtomicU64,
    pub conns_accepted: AtomicU64,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct StatsSnapshot {
    pub msgs_sent: u64,
    pub msgs_recv: u64,
    pub msgs_new: u64,
    pub msgs_dup: u64,
    pub msgs_rejected: u64,
    pub msgs_unwanted: u64,
    pub bytes_sent: u64,
    pub bytes_recv: u64,
    pub frames_sent: u64,
    pub frames_recv: u64,
    pub dials_ok: u64,
    pub dials_failed: u64,
    pub conns_accepted: u64,
}

impl Stats {
    pub fn snapshot(&self) -> StatsSnapshot {
        let l = |a: &AtomicU64| a.load(Ordering::Relaxed);
        StatsSnapshot {
            msgs_sent: l(&self.msgs_sent),
            msgs_recv: l(&self.msgs_recv),
            msgs_new: l(&self.msgs_new),
            msgs_dup: l(&self.msgs_dup),
            msgs_rejected: l(&self.msgs_rejected),
            msgs_unwanted: l(&self.msgs_unwanted),
            bytes_sent: l(&self.bytes_sent),
            bytes_recv: l(&self.bytes_recv),
            frames_sent: l(&self.frames_sent),
            frames_recv: l(&self.frames_recv),
            dials_ok: l(&self.dials_ok),
            dials_failed: l(&self.dials_failed),
            conns_accepted: l(&self.conns_accepted),
        }
    }
}

pub(crate) fn add(a: &AtomicU64, v: u64) {
    a.fetch_add(v, Ordering::Relaxed);
}

/// One live sync connection.
pub(crate) struct Peer {
    pub id: u64,
    pub remote: PublicKey,
    pub outbound: bool,
    pub conn: Connection,
    pub since: Instant,
    /// Feeds the peer asked for and the seq we believe it has (counting what we
    /// have written to it: that is what we don't send again).
    pub wants: Mutex<HashMap<PublicKey, u64>>,
    /// What the peer is known to hold: its Hello, what it sent us, and what we
    /// wrote to it once its QUIC stack acknowledged packets sent after that
    /// write. Delivery ticks read this, never `wants`: a dead link (the phone
    /// in airplane mode, its connection not timed out yet) takes our writes
    /// without a word, and those must not count as delivered.
    pub held: Mutex<HashMap<PublicKey, u64>>,
    /// Writes waiting for that proof: `(feed, seq, acks received when written)`.
    pub unconfirmed: Mutex<Vec<(PublicKey, u64, u64)>>,
    pub got_hello: AtomicBool,
    pub is_pub: AtomicBool,
    /// chat: the peer's Hello set `HELLO_FLAG_RECEIPTS` (it decodes `Seen`).
    pub receipts: AtomicBool,
    /// chat: the peer's Hello set `HELLO_FLAG_GROUP_RECEIPTS` (it decodes
    /// `SeenGroup`).
    pub group_receipts: AtomicBool,
    /// chat: the peer's Hello set `HELLO_FLAG_TYPING` (it decodes `Typing`).
    pub typing: AtomicBool,
    /// chat: when the peer's last `Typing` was passed on (memory only; at
    /// most one per `TYPING_MIN_GAP`).
    pub typing_at: Mutex<Option<Instant>>,
    /// Feeds with new data for this peer.
    pub dirty: mpsc::Sender<PublicKey>,
    /// Our replication set changed: send a new Hello.
    pub rehello: Notify,
    /// The peer sent a Hello: answer it.
    pub answer: Notify,
    /// account: send what the peer lacks, then end our stream and wait for
    /// the peer to close the connection (see `Net::drain`).
    pub drain: Notify,
    /// Extra frames to send (invite handshake, DM hints).
    pub control: mpsc::Sender<Frame>,
    pub cancel: CancellationToken,
}

impl Peer {
    pub fn wants(&self) -> MutexGuard<'_, HashMap<PublicKey, u64>> {
        self.wants.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn held(&self) -> MutexGuard<'_, HashMap<PublicKey, u64>> {
        self.held.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// The peer holds `feed` up to `seq` (only ever goes up).
    pub fn confirm(&self, feed: PublicKey, seq: u64) {
        let mut h = self.held();
        let e = h.entry(feed).or_insert(0);
        *e = (*e).max(seq);
    }

    /// ACK frames received on the connection so far.
    pub fn acks_received(&self) -> u64 {
        let s = self.conn.stats();
        s.frame_rx.acks + s.frame_rx.path_acks
    }

    /// We wrote `feed` up to `seq`: it counts once the peer acknowledges a packet sent after.
    pub fn wrote(&self, feed: PublicKey, seq: u64) {
        let at = self.acks_received();
        let mut u = self.unconfirmed.lock().unwrap_or_else(|e| e.into_inner());
        u.retain(|(f, s, _)| !(*f == feed && *s <= seq));
        u.push((feed, seq, at));
    }

    /// What the peer is known to hold of `feed`, after promoting acknowledged writes.
    pub fn holds(&self, feed: &PublicKey) -> Option<u64> {
        let now = self.acks_received();
        let done: Vec<(PublicKey, u64)> = {
            let mut u = self.unconfirmed.lock().unwrap_or_else(|e| e.into_inner());
            let done = u
                .iter()
                .filter(|(_, _, at)| now > *at)
                .map(|(f, s, _)| (*f, *s))
                .collect();
            u.retain(|(_, _, at)| now <= *at);
            done
        };
        for (f, s) in done {
            self.confirm(f, s);
        }
        self.held().get(feed).copied()
    }
}

#[derive(Clone, Copy, Debug)]
pub(crate) struct Backoff {
    pub failures: u32,
    pub next: Instant,
}

/// reconnect (#124): a flapping network sends many changes in a row. The
/// first redials at once, the rest fold into one more redial once the network
/// has been quiet for [`NET_CHANGE_QUIET`] and iroh has re-checked its paths.
#[derive(Default)]
pub(crate) struct NetChange {
    quiet_until: Option<Instant>,
    trailing: bool,
}

pub(crate) const NET_CHANGE_QUIET: std::time::Duration = std::time::Duration::from_millis(1500);

pub(crate) struct Shared {
    /// This node's key (the endpoint id): the account key on a main device, the device key
    /// on a linked one (multi-device, #126).
    pub me: PublicKey,
    /// multi-device (#126): the account this node belongs to (`me` unless linked).
    pub account: PublicKey,
    /// multi-device (#126): where incoming `hop/link/1` connections go (the node's pairing
    /// handler); refused while unset.
    pub link_tx: Mutex<Option<tokio::sync::mpsc::UnboundedSender<iroh::endpoint::Connection>>>,
    pub cfg: NetConfig,
    pub endpoint: Endpoint,
    pub lookup: MemoryLookup,
    store: Arc<Mutex<Store>>,
    pub conns: Mutex<HashMap<PublicKey, Arc<Peer>>>,
    /// Current replication set (ordered list + set).
    pub repl: RwLock<(Vec<PublicKey>, HashSet<PublicKey>)>,
    pub events: broadcast::Sender<NetEvent>,
    pub stats: Stats,
    pub backoff: Mutex<HashMap<PublicKey, Backoff>>,
    pub dialing: Mutex<HashSet<PublicKey>>,
    pub urgent: Mutex<Vec<PublicKey>>,
    /// 0.6: group members behind on my group messages (dialer; shorter back-off).
    pub(crate) group_behind: Mutex<HashSet<PublicKey>>,
    pub dial_notify: Notify,
    /// reconnect (#124): debounce for network changes (see `network_changed`).
    pub(crate) net_change: Mutex<NetChange>,
    /// reconnect (#124): redials started by network changes (tests check the debounce).
    pub(crate) net_redials: AtomicU64,
    pub cancel: CancellationToken,
    pub next_conn_id: AtomicU64,
    blobs: Arc<Mutex<BlobStore>>,
    pub blob_stats: crate::blob::BlobStats,
    pub fetcher: crate::blob::Fetcher,
    pub calls: crate::call::Calls,
    /// money lane (#94): what `hop/file/1` serves.
    pub(crate) files: crate::file::Files,
    /// The runtime the network runs on (API calls may come from other threads).
    pub rt: tokio::runtime::Handle,
    /// Restoring my own feed from peers (a pub moved to a new machine with
    /// only its key): publishing now would fork my chain, so invite accepts
    /// wait in `deferred_accepts` until the restore is over.
    pub restoring: AtomicBool,
    pub deferred_accepts: Mutex<Vec<(PublicKey, [u8; 16])>>,
    /// Pub side: recent new-member joins (rate limit).
    pub joins: Mutex<std::collections::VecDeque<Instant>>,
    /// Invalid messages (bad signature, malformed) received per peer.
    pub bad_data: Mutex<HashMap<PublicKey, u32>>,
    /// When our last connection to each peer ended. The dialer gives waiting
    /// peers their turn longest-disconnected first, so rotation cycles
    /// through all candidates instead of handing every freed slot back to
    /// the same few.
    pub disconnected_at: Mutex<HashMap<PublicKey, Instant>>,
    /// chat: read receipts waiting for a connection to their author
    /// (ephemeral: kept in memory only, newest seq per peer).
    pub pending_seen: Mutex<HashMap<PublicKey, u64>>,
    /// chat: group read receipts waiting for a connection to their author
    /// (newest seq per author and group; at most `MAX_PENDING_SEEN_GROUP`).
    pub pending_seen_group: Mutex<HashMap<(PublicKey, [u8; 16]), u64>>,
    /// jam: the room this phone is in (memory only).
    pub jams: crate::jam::Jams,
    /// Test hook run once, right after a set recomputation has read the store.
    #[cfg(test)]
    pub set_read_hook: Mutex<Option<Box<dyn FnOnce() + Send>>>,
}

/// Group read receipts kept for peers we are not connected to.
pub(crate) const MAX_PENDING_SEEN_GROUP: usize = 4096;

/// chat: `Typing` frames from one peer closer together than this are ignored.
pub(crate) const TYPING_MIN_GAP: std::time::Duration = std::time::Duration::from_millis(1000);

/// New members a pub accepts per minute.
pub(crate) const JOINS_PER_MINUTE: usize = 30;

pub(crate) fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

impl Shared {
    pub fn new(
        store: Arc<Mutex<Store>>,
        blobs: Arc<Mutex<BlobStore>>,
        me: PublicKey,
        cfg: NetConfig,
        endpoint: Endpoint,
        lookup: MemoryLookup,
    ) -> Result<(Arc<Shared>, tokio::sync::mpsc::UnboundedReceiver<[u8; 32]>), NetError> {
        let (events, _) = broadcast::channel(4096);
        let (fetcher, fetch_rx) = crate::blob::Fetcher::new();
        let account = lock(&store).me();
        let shared = Arc::new(Shared {
            me,
            account,
            link_tx: Mutex::new(None),
            cfg,
            endpoint,
            lookup,
            store,
            conns: Mutex::new(HashMap::new()),
            repl: RwLock::new((Vec::new(), HashSet::new())),
            events,
            stats: Stats::default(),
            backoff: Mutex::new(HashMap::new()),
            dialing: Mutex::new(HashSet::new()),
            urgent: Mutex::new(Vec::new()),
            group_behind: Mutex::new(HashSet::new()),
            dial_notify: Notify::new(),
            net_change: Mutex::new(NetChange::default()),
            net_redials: AtomicU64::new(0),
            cancel: CancellationToken::new(),
            next_conn_id: AtomicU64::new(1),
            blobs,
            blob_stats: Default::default(),
            fetcher,
            calls: Default::default(),
            files: Default::default(),
            rt: tokio::runtime::Handle::current(),
            restoring: AtomicBool::new(false),
            deferred_accepts: Mutex::new(Vec::new()),
            joins: Mutex::new(Default::default()),
            bad_data: Mutex::new(HashMap::new()),
            disconnected_at: Mutex::new(HashMap::new()),
            pending_seen: Mutex::new(HashMap::new()),
            pending_seen_group: Mutex::new(HashMap::new()),
            jams: Default::default(),
            #[cfg(test)]
            set_read_hook: Mutex::new(None),
        });
        shared.compute_set().map_err(NetError::Store)?;
        Ok((shared, fetch_rx))
    }

    pub fn store(&self) -> MutexGuard<'_, Store> {
        lock(&self.store)
    }

    pub fn blobs(&self) -> MutexGuard<'_, BlobStore> {
        lock(&self.blobs)
    }

    pub fn emit(&self, e: NetEvent) {
        let _ = self.events.send(e);
    }

    // ------------------------------------------------------------- replication set

    /// Recomputes the replication set. Returns (added, removed).
    ///
    /// Runs with the store locked from the read until the new set is in
    /// place (and anything that left it is pruned), so concurrent graph
    /// changes (ingest on several connections, local follows) apply in
    /// order: a recomputation that read an older graph can never overwrite
    /// a newer set. That once left a just-added feed out of every Hello until
    /// the next graph change, so it was never replicated.
    fn compute_set(&self) -> Result<(Vec<PublicKey>, Vec<PublicKey>), String> {
        let mut store = self.store();
        let list = store
            .replication_set(self.cfg.max_feeds)
            .map_err(|e| e.to_string())?;
        #[cfg(test)]
        self.run_set_read_hook();
        let set: HashSet<PublicKey> = list.iter().copied().collect();
        let (added, removed): (Vec<PublicKey>, Vec<PublicKey>) = {
            let mut repl = self.repl.write().unwrap_or_else(|e| e.into_inner());
            let added = set.difference(&repl.1).copied().collect();
            let removed = repl.1.difference(&set).copied().collect();
            *repl = (list, set);
            (added, removed)
        };
        if self.cfg.prune {
            for f in &removed {
                if let Err(e) = store.prune_feed(f) {
                    tracing::warn!("prune: {e}");
                }
            }
        }
        Ok((added, removed))
    }

    #[cfg(test)]
    fn run_set_read_hook(&self) {
        let hook = lock(&self.set_read_hook).take();
        if let Some(h) = hook {
            h();
        }
    }

    pub fn wants_feed(&self, feed: &PublicKey) -> bool {
        self.repl
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .1
            .contains(feed)
    }

    pub fn repl_list(&self) -> Vec<PublicKey> {
        self.repl
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .0
            .clone()
    }

    /// Recompute the set; if it changed, re-Hello all peers and prune.
    pub fn refresh_set(&self) {
        let (added, removed) = match self.compute_set() {
            Ok(x) => x,
            Err(e) => {
                tracing::warn!("replication set: {e}");
                return;
            }
        };
        if added.is_empty() && removed.is_empty() {
            return;
        }
        tracing::debug!(
            added = added.len(),
            removed = removed.len(),
            "replication set changed"
        );
        for p in self.peers() {
            p.rehello.notify_one();
        }
        if !added.is_empty() {
            self.dial_notify.notify_one();
        }
    }

    // ------------------------------------------------------------- peers

    pub fn peers(&self) -> Vec<Arc<Peer>> {
        lock(&self.conns).values().cloned().collect()
    }

    pub fn is_connected(&self, pk: &PublicKey) -> bool {
        lock(&self.conns).contains_key(pk)
    }

    pub fn connected_peers(&self) -> Vec<PublicKey> {
        lock(&self.conns).keys().copied().collect()
    }

    pub fn inbound_count(&self) -> usize {
        lock(&self.conns).values().filter(|p| !p.outbound).count()
    }

    /// Registers a connection, resolving duplicates deterministically: the
    /// connection initiated by the smaller key wins on both sides.
    pub fn register(&self, peer: Arc<Peer>) -> bool {
        let mut conns = lock(&self.conns);
        if let Some(existing) = conns.get(&peer.remote) {
            let preferred_initiator = std::cmp::min(self.me, peer.remote);
            let initiator = |p: &Peer| if p.outbound { self.me } else { p.remote };
            let new_ok = initiator(&peer) == preferred_initiator;
            let old_ok = initiator(existing) == preferred_initiator;
            if old_ok && !new_ok {
                return false;
            }
            existing.cancel.cancel();
            existing.conn.close(2u32.into(), b"duplicate");
        }
        let remote = peer.remote;
        conns.insert(peer.remote, peer);
        drop(conns);
        self.emit(NetEvent::PeersChanged);
        self.blob_peer_connected(remote);
        true
    }

    pub fn unregister(&self, remote: &PublicKey, id: u64) {
        let mut conns = lock(&self.conns);
        if conns.get(remote).is_some_and(|p| p.id == id) {
            let was_pub = conns
                .remove(remote)
                .is_some_and(|p| p.is_pub.load(std::sync::atomic::Ordering::Relaxed));
            drop(conns);
            if was_pub && !self.cancel.is_cancelled() {
                // reconnect (#124): one line, so reconnects can be timed from logcat.
                tracing::info!(pub_ = ?remote, "pub lost");
            }
            lock(&self.disconnected_at).insert(*remote, Instant::now());
            self.emit(NetEvent::PeersChanged);
        }
    }

    pub fn close_all(&self) {
        for p in self.peers() {
            p.cancel.cancel();
            p.conn.close(0u32.into(), b"shutdown");
        }
        lock(&self.conns).clear();
    }

    pub fn dial_soon(&self, pk: PublicKey) {
        if pk == self.me {
            return;
        }
        lock(&self.backoff).remove(&pk);
        lock(&self.urgent).push(pk);
        self.dial_notify.notify_one();
    }

    pub fn status(&self) -> NetStatus {
        let peers = lock(&self.conns).len() as u32;
        let relay_url = self
            .endpoint
            .addr()
            .relay_urls()
            .next()
            .map(|u| u.to_string());
        NetStatus {
            // reconnect (#124): a known home relay is not a live one; the
            // phone that looked online while nobody could reach it had one.
            online: peers > 0 || self.relay_connected(),
            peers,
            relay_url,
        }
    }

    /// reconnect (#124): connected to a home relay right now.
    pub fn relay_connected(&self) -> bool {
        use iroh::Watcher as _;
        self.endpoint
            .home_relay_status()
            .get()
            .iter()
            .any(|s| s.is_connected())
    }

    /// reconnect (#124): what this node reaches right now.
    pub fn link_health(&self) -> crate::LinkHealth {
        let pubs = self.pinned();
        let (peers, pub_connected) = {
            let conns = lock(&self.conns);
            (
                conns.len() as u32,
                pubs.iter().any(|p| conns.contains_key(p)),
            )
        };
        crate::LinkHealth {
            relay_connected: self.relay_connected(),
            peers,
            pubs: pubs.len() as u32,
            pub_connected,
        }
    }

    /// reconnect (#124): the phone's network changed (Android cannot tell iroh
    /// itself). Redials now, and once more after the network has settled and
    /// iroh has re-checked its paths; any number of changes in between add
    /// nothing (at most two redials per burst).
    pub(crate) fn network_changed(self: &Arc<Self>) {
        if self.cancel.is_cancelled() {
            return;
        }
        let now = Instant::now();
        let mut nc = lock(&self.net_change);
        let in_burst = nc.quiet_until.is_some_and(|t| now < t);
        nc.quiet_until = Some(now + NET_CHANGE_QUIET);
        let spawn_trailing = !nc.trailing;
        nc.trailing = true;
        drop(nc);
        if !in_burst {
            tracing::info!("network changed: redialing");
            let shared = self.clone();
            self.rt
                .spawn(async move { shared.endpoint.network_change().await });
            self.redial_after_network_change();
        }
        if spawn_trailing {
            let shared = self.clone();
            self.rt.spawn(async move {
                loop {
                    let until = lock(&shared.net_change).quiet_until;
                    let Some(until) = until else { break };
                    tokio::time::sleep_until(until.into()).await;
                    let mut nc = lock(&shared.net_change);
                    if nc.quiet_until.is_none_or(|t| Instant::now() >= t) {
                        nc.trailing = false;
                        break;
                    }
                }
                if shared.cancel.is_cancelled() {
                    return;
                }
                let t = Instant::now();
                shared.endpoint.network_change().await;
                tracing::info!(
                    took_ms = t.elapsed().as_millis() as u64,
                    "network settled: paths re-checked, redialing"
                );
                shared.redial_after_network_change();
            });
        }
    }

    fn redial_after_network_change(&self) {
        add(&self.net_redials, 1);
        self.forget_dial_failures();
        self.dial_notify.notify_one();
    }

    /// reconnect (#124): dial failures from before a network change say
    /// nothing about the peers (most were "no network"), so their back-off
    /// goes: pubs (at most 30 s away) and friends (up to 10 min) are dialed
    /// at once, as on a cold start.
    pub(crate) fn forget_dial_failures(&self) {
        lock(&self.backoff).clear();
    }

    // ------------------------------------------------------------- addresses

    pub fn add_addr_hint(&self, peer: PublicKey, addr: &InviteAddr, persist: bool) {
        if addr.direct.is_empty() && addr.relay_url.is_none() {
            return;
        }
        if let Some(ea) = to_endpoint_addr(&peer, addr) {
            self.lookup.add_endpoint_info(ea);
        }
        if persist && let Ok(bytes) = postcard_addr(addr) {
            let _ = self.store().set_addr(&peer, &bytes);
        }
    }

    pub fn load_addr_hints(&self) {
        let hints = self.store().addrs().unwrap_or_default();
        for (pk, bytes) in hints {
            if let Some(addr) = decode_addr(&bytes) {
                self.add_addr_hint(pk, &addr, false);
            }
        }
    }

    /// With a shared lookup (tests/sim), publish our own address into it.
    pub fn publish_own_addr(&self) {
        if self.cfg.shared_lookup.is_some() {
            let addr = self.endpoint.addr();
            if !addr.is_empty() {
                self.lookup.add_endpoint_info(addr);
            }
        }
    }

    // ------------------------------------------------------------- data flow

    /// A locally published message: push to peers that want my feed.
    pub fn on_local_message(&self, msg: &Message, graph_changed: bool) {
        self.mark_dirty(&msg.author, None);
        if graph_changed {
            self.refresh_set();
        }
    }

    /// Queue `feed` for sending to every peer that wants it (except `except`).
    pub fn mark_dirty(&self, feed: &PublicKey, except: Option<u64>) {
        for p in self.peers() {
            if Some(p.id) == except {
                continue;
            }
            if p.wants().contains_key(feed) {
                // Full queue: the periodic catch-up repairs it.
                let _ = p.dirty.try_send(*feed);
            }
        }
    }

    /// Ingest a batch received from `from`; returns per-message results.
    pub fn ingest_from(&self, from: &Arc<Peer>, raws: Vec<Vec<u8>>) -> bool {
        let n = raws.len() as u64;
        add(&self.stats.msgs_recv, n);
        // Only feeds in our replication set are accepted.
        let mut wanted = Vec::with_capacity(raws.len());
        for raw in raws {
            match feed_of(&raw) {
                Some(author) if self.wants_feed(&author) => wanted.push(raw),
                _ => add(&self.stats.msgs_unwanted, 1),
            }
        }
        if wanted.is_empty() {
            return false;
        }
        let results = self.store().ingest_batch(&wanted);
        let mut new = Vec::new();
        let mut gap = false;
        let mut graph = false;
        {
            let mut wants = from.wants();
            for r in results {
                match r {
                    Ok(i) if i.new => {
                        if let Some(w) = wants.get_mut(&i.author) {
                            *w = (*w).max(i.seq);
                        }
                        from.confirm(i.author, i.seq);
                        graph |= i.graph_changed;
                        new.push(i);
                    }
                    Ok(i) => {
                        add(&self.stats.msgs_dup, 1);
                        if let Some(w) = wants.get_mut(&i.author) {
                            *w = (*w).max(i.seq);
                        }
                        from.confirm(i.author, i.seq);
                    }
                    // A message that doesn't chain on what I hold: the sender's idea of my
                    // head is off (its feed went apart, or it dropped and refetched it), so
                    // tell it again with a Hello.
                    Err(hop_store::StoreError::Rejected(
                        hop_store::Reject::Gap { .. } | hop_store::Reject::PrevMismatch,
                    )) => {
                        add(&self.stats.msgs_rejected, 1);
                        gap = true;
                    }
                    Err(hop_store::StoreError::Rejected(hop_store::Reject::ForkDetected(seq)))
                        if self.forked_me(seq) =>
                    {
                        add(&self.stats.msgs_rejected, 1);
                    }
                    Err(e) => {
                        add(&self.stats.msgs_rejected, 1);
                        if matches!(e, hop_store::StoreError::Invalid(_)) {
                            *lock(&self.bad_data).entry(from.remote).or_insert(0) += 1;
                        }
                        tracing::debug!("rejected message from {:?}: {e}", from.remote);
                    }
                }
            }
        }
        add(&self.stats.msgs_new, new.len() as u64);
        if !new.is_empty() {
            let feeds: HashSet<PublicKey> = new.iter().map(|i| i.author).collect();
            for f in feeds {
                self.mark_dirty(&f, Some(from.id));
            }
            self.emit(NetEvent::Ingested(new));
        }
        if graph {
            self.refresh_set();
        }
        gap
    }

    /// Inviter side: `remote` proves it holds one of my invite nonces. A
    /// nonce that isn't one may be one of my Jam links (#130): the app
    /// decides ([`NetEvent::InviteKnock`]) and answers with
    /// [`SharedState::confirm_invite`] or [`SharedState::decline_invite`].
    pub fn handle_accept_invite(&self, peer: &Arc<Peer>, nonce: [u8; 16]) {
        let known = {
            let store = self.store();
            // Open pubs accept anyone (joining by node id alone); otherwise
            // the nonce must be one of my invites.
            store.has_invite(&nonce).unwrap_or(false)
                || (self.cfg.is_pub
                    && (self.cfg.open_joins
                        || nonce == hop_proto::invite::pub_nonce(store.identity())))
        };
        if known {
            self.admit_invite(peer, nonce);
        } else if !self.cfg.is_pub {
            self.emit(NetEvent::InviteKnock {
                peer: peer.remote,
                nonce,
            });
        } else {
            tracing::info!("unknown invite nonce from {:?}", peer.remote);
        }
    }

    /// The app let `remote` in with `nonce` (a Jam link): as for an invite of
    /// mine, I follow them and confirm. Needs the connection the knock came on.
    pub fn confirm_invite(&self, remote: PublicKey, nonce: [u8; 16]) {
        let peer = lock(&self.conns).get(&remote).cloned();
        if let Some(p) = peer {
            self.admit_invite(&p, nonce);
        }
    }

    /// The app turned `remote`'s knock with `nonce` down, saying why.
    pub fn decline_invite(&self, remote: PublicKey, nonce: [u8; 16], reason: u8) {
        let peer = lock(&self.conns).get(&remote).cloned();
        if let Some(p) = peer {
            let _ = p.control.try_send(Frame::InviteDeclined { nonce, reason });
        }
    }

    /// Lets `peer` in through `nonce`: I follow them, note it, and confirm.
    fn admit_invite(&self, peer: &Arc<Peer>, nonce: [u8; 16]) {
        let remote = peer.remote;
        let published = {
            let mut store = self.store();
            if self.restoring.load(Ordering::Relaxed) {
                tracing::info!("invite accept from {remote:?} deferred until my feed is restored");
                lock(&self.deferred_accepts).push((remote, nonce));
                return;
            }
            if store.is_blocked(&remote).unwrap_or(true) {
                return;
            }
            let already = store.follows(&self.me, &remote).unwrap_or(false);
            if !already && self.cfg.is_pub {
                let members = store.follows_of(&self.me).map(|v| v.len()).unwrap_or(0);
                if members >= self.cfg.max_members {
                    tracing::warn!(
                        "member limit ({}) reached; not accepting {remote:?}",
                        self.cfg.max_members
                    );
                    return;
                }
                let mut joins = lock(&self.joins);
                let now = Instant::now();
                while joins
                    .front()
                    .is_some_and(|t| now.duration_since(*t) > std::time::Duration::from_secs(60))
                {
                    joins.pop_front();
                }
                if joins.len() >= JOINS_PER_MINUTE {
                    tracing::info!("join rate limit; {remote:?} will retry on its next connection");
                    return;
                }
                joins.push_back(now);
            }
            let msg = if already {
                None
            } else {
                store.publish(Content::Follow { feed: remote }).ok()
            };
            let _ = store.add_notification(
                NotifKind::InviteAccepted,
                &remote,
                None,
                hop_proto::now_ms(),
            );
            msg
        };
        if let Some(m) = published {
            self.on_local_message(&m, true);
        }
        let _ = peer.control.try_send(Frame::InviteAccepted { nonce });
        self.emit(NetEvent::InviteAccepted { peer: remote });
    }

    /// True (and a loud error) if my own feed is now forked at `seq`:
    /// another node is publishing with my key.
    fn forked_me(&self, seq: u64) -> bool {
        if self.store().my_fork().ok().flatten().is_none() {
            return false;
        }
        tracing::error!(
            seq,
            "FORK: another node is publishing with this node's identity (my feed forked at seq {seq}). \
             Two machines are running the same identity. Publishing is stopped: stop the other \
             instance, keep one data directory, and restart."
        );
        true
    }

    /// Invalid messages this peer sent (bad signatures, malformed data).
    pub fn bad_data_from(&self, peer: &PublicKey) -> u32 {
        lock(&self.bad_data).get(peer).copied().unwrap_or(0)
    }

    /// Consecutive failed dials to `peer` (0 once a dial succeeds).
    pub fn dial_failures(&self, peer: &PublicKey) -> u32 {
        lock(&self.backoff)
            .get(peer)
            .map(|b| b.failures)
            .unwrap_or(0)
    }

    /// Restore finished (or started): replay invite accepts that waited.
    pub fn set_restoring(&self, on: bool) {
        self.restoring.store(on, Ordering::Relaxed);
        if on {
            return;
        }
        let deferred: Vec<_> = lock(&self.deferred_accepts).drain(..).collect();
        for (remote, nonce) in deferred {
            let peer = lock(&self.conns).get(&remote).cloned();
            if let Some(p) = peer {
                self.handle_accept_invite(&p, nonce);
            }
        }
    }

    pub fn handle_invite_accepted(&self, remote: PublicKey, nonce: [u8; 16]) {
        let removed = self
            .store()
            .remove_pending_accept(&remote, &nonce)
            .unwrap_or(false);
        if removed {
            self.emit(NetEvent::InviteConfirmed { inviter: remote });
        }
    }

    /// #130: `remote` turned down my knock with `nonce` (one of its Jam links).
    pub fn handle_invite_declined(&self, remote: PublicKey, nonce: [u8; 16], reason: u8) {
        let removed = self
            .store()
            .remove_pending_accept(&remote, &nonce)
            .unwrap_or(false);
        if removed {
            self.emit(NetEvent::InviteDeclined {
                inviter: remote,
                nonce,
                reason,
            });
        }
    }

    /// A DM hint: if it is a valid DM to me from an unblocked author, start
    /// replicating the author. 0.6: a group message may also be passed on by
    /// someone other than its author (another member introducing me to a
    /// group I was added to); the signature proves the author, and I must be
    /// able to open it.
    pub fn handle_dm_notify(&self, remote: PublicKey, raw: &[u8]) {
        let Ok(msg) = Message::decode(raw) else {
            return;
        };
        let author = msg.author;
        let forwarded = author != remote;
        if author == self.account
            || (forwarded && !matches!(msg.content, Content::GroupMsg { .. }))
            || self.wants_feed(&author)
        {
            return;
        }
        let added = {
            let mut store = self.store();
            if store.is_blocked(&author).unwrap_or(true) {
                return;
            }
            let readable = match &msg.content {
                Content::Dm { envelope } => {
                    match dm::open_any_as(store.identity(), &self.account, &author, envelope) {
                        Some(dm::Opened::Text(o)) => o.to == self.account,
                        Some(dm::Opened::Chat(o)) => o.to == self.account,
                        None => false,
                    }
                }
                // A group message wrapped for me: someone added me to a group.
                Content::GroupMsg { envelope } => {
                    hop_proto::group::open_any(store.identity(), &author, envelope).is_some()
                }
                _ => false,
            };
            readable && store.add_correspondent(&author).unwrap_or(false)
        };
        if added {
            if forwarded {
                tracing::debug!("group introduced by {remote:?}: now replicating {author:?}");
            } else {
                tracing::debug!("new DM correspondent {author:?}");
            }
            self.refresh_set();
        }
    }

    pub fn accept_invite(&self, inviter: PublicKey, nonce: [u8; 16]) {
        let peer = lock(&self.conns).get(&inviter).cloned();
        match peer {
            Some(p) => {
                let _ = p.control.try_send(Frame::AcceptInvite { nonce });
            }
            None => self.dial_soon(inviter),
        }
    }

    /// After sending a group message: hand it directly to members that do
    /// not replicate us (dialing those we are not connected to).
    pub fn group_sent(&self, members: &[PublicKey], raw: Vec<u8>) {
        if raw.is_empty() {
            return; // multi-device: a request my main device will publish
        }
        for m in members {
            if *m != self.account {
                self.dm_sent(*m, raw.clone());
            }
        }
    }

    /// After sending a DM: if connected to the recipient and they do not
    /// replicate us, hand them a hint so they start doing so.
    pub fn dm_sent(&self, to: PublicKey, raw: Vec<u8>) {
        if raw.is_empty() {
            return; // multi-device: a request my main device will publish
        }
        let peer = lock(&self.conns).get(&to).cloned();
        if let Some(p) = peer {
            if p.got_hello.load(Ordering::Relaxed) && !p.wants().contains_key(&self.account) {
                let _ = p.control.try_send(Frame::DmNotify(raw));
            }
        } else {
            self.dial_soon(to);
        }
    }
}

/// Author of a raw message without full decoding (version byte, then 32 key bytes).
fn feed_of(raw: &[u8]) -> Option<PublicKey> {
    if raw.len() < 33 {
        return None;
    }
    let mut pk = [0u8; 32];
    pk.copy_from_slice(&raw[1..33]);
    Some(PublicKey(pk))
}

pub(crate) fn postcard_addr(addr: &InviteAddr) -> Result<Vec<u8>, ()> {
    // Reuse the invite encoding for compactness and validation.
    let inv = hop_proto::Invite {
        inviter: PublicKey([0; 32]),
        addr: addr.clone(),
        nonce: [0; 16],
        flags: 0,
    };
    Ok(inv.encode().into_bytes())
}

pub(crate) fn decode_addr(bytes: &[u8]) -> Option<InviteAddr> {
    let s = std::str::from_utf8(bytes).ok()?;
    hop_proto::Invite::decode(s).ok().map(|i| i.addr)
}

// chat: ephemeral read receipts ------------------------------------------------

impl Shared {
    /// Tells `author` that I have seen their messages up to `seq` of their
    /// feed: now if connected to them (and they understand it), otherwise
    /// on the next connection. Never stored in any feed.
    pub(crate) fn send_seen(&self, author: PublicKey, seq: u64) {
        let peer = lock(&self.conns).get(&author).cloned();
        if let Some(p) = peer
            && p.receipts.load(Ordering::Relaxed)
            && p.control.try_send(Frame::Seen { seq }).is_ok()
        {
            lock(&self.pending_seen).remove(&author);
            return;
        }
        let mut pending = lock(&self.pending_seen);
        let e = pending.entry(author).or_insert(0);
        *e = (*e).max(seq);
    }

    /// Tells `author` that I have read their messages in `group` up to `seq`
    /// of their feed: now if connected to them and they understand it,
    /// otherwise on the next connection. Never stored in any feed.
    pub(crate) fn send_seen_group(&self, author: PublicKey, group: [u8; 16], seq: u64) {
        if seq == 0 || author == self.me {
            return;
        }
        let peer = lock(&self.conns).get(&author).cloned();
        if let Some(p) = peer
            && p.group_receipts.load(Ordering::Relaxed)
            && p.control.try_send(Frame::SeenGroup { group, seq }).is_ok()
        {
            lock(&self.pending_seen_group).remove(&(author, group));
            return;
        }
        let mut pending = lock(&self.pending_seen_group);
        if pending.len() >= MAX_PENDING_SEEN_GROUP && !pending.contains_key(&(author, group)) {
            return; // receipts are best effort
        }
        let e = pending.entry((author, group)).or_insert(0);
        *e = (*e).max(seq);
    }

    /// Group receipts waiting for `peer` (taken).
    pub(crate) fn take_pending_seen_group(&self, peer: &PublicKey) -> Vec<([u8; 16], u64)> {
        let mut pending = lock(&self.pending_seen_group);
        let keys: Vec<_> = pending.keys().filter(|(p, _)| p == peer).copied().collect();
        keys.into_iter()
            .filter_map(|k| pending.remove(&k).map(|seq| (k.1, seq)))
            .collect()
    }

    /// `remote` says it has read my messages in `group` up to `seq`.
    pub(crate) fn handle_seen_group(&self, remote: PublicKey, group: [u8; 16], seq: u64) {
        if seq == 0 || self.store().is_blocked(&remote).unwrap_or(true) {
            return;
        }
        self.emit(NetEvent::SeenGroup {
            peer: remote,
            group,
            seq,
        });
    }

    /// Tells `peer` that I am typing to them (`group: None`) or in `group`.
    /// Only over a live connection to a peer that understands it: never
    /// queued, never a reason to dial. Returns whether it went out.
    pub(crate) fn send_typing(&self, peer: PublicKey, group: Option<[u8; 16]>) -> bool {
        if peer == self.me {
            return false;
        }
        let p = lock(&self.conns).get(&peer).cloned();
        p.is_some_and(|p| {
            p.typing.load(Ordering::Relaxed) && p.control.try_send(Frame::Typing { group }).is_ok()
        })
    }

    /// `peer` says it is typing to me, or in `group`. Passed on only if it
    /// is not blocked and, for a group, we are both current members.
    pub(crate) fn handle_typing(&self, peer: &Peer, group: Option<[u8; 16]>) {
        {
            let mut at = lock(&peer.typing_at);
            if at.is_some_and(|t| t.elapsed() < TYPING_MIN_GAP) {
                return;
            }
            *at = Some(Instant::now());
        }
        let remote = peer.remote;
        {
            let store = self.store();
            if store.is_blocked(&remote).unwrap_or(true) {
                return;
            }
            if let Some(g) = &group {
                let ok = store
                    .group_state(g)
                    .ok()
                    .flatten()
                    .is_some_and(|s| s.is_member(&remote) && s.is_member(&self.me));
                if !ok {
                    return;
                }
            }
        }
        self.emit(NetEvent::Typing {
            peer: remote,
            group,
        });
    }

    /// A receipt waiting for `peer`, if any (taken).
    pub(crate) fn take_pending_seen(&self, peer: &PublicKey) -> Option<u64> {
        lock(&self.pending_seen).remove(peer)
    }

    /// `remote` says it has seen my messages up to `seq`.
    pub(crate) fn handle_seen(&self, remote: PublicKey, seq: u64) {
        if seq == 0 || self.store().is_blocked(&remote).unwrap_or(true) {
            return;
        }
        self.emit(NetEvent::Seen { peer: remote, seq });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn feed_of_matches_message_author() {
        let id = hop_proto::Identity::generate();
        let m = Message::create(&id, 1, None, 1, Content::Follow { feed: id.public() }).unwrap();
        assert_eq!(feed_of(&m.raw), Some(id.public()));
        assert_eq!(feed_of(&[1, 2]), None);
    }

    #[test]
    fn addr_roundtrip() {
        let a = InviteAddr {
            relay_url: Some("https://r.example/".into()),
            direct: vec!["127.0.0.1:5".parse().unwrap()],
        };
        assert_eq!(decode_addr(&postcard_addr(&a).unwrap()), Some(a));
        assert_eq!(decode_addr(b"\xff"), None);
    }

    /// Two graph changes race: the first recomputation reads the store, then a
    /// second change is published and fully applied before the first one
    /// stores its result. The active set must still end up with both follows
    /// (the stale result used to overwrite the newer one, so the second feed
    /// was left out of every Hello until the next graph change).
    #[tokio::test(flavor = "multi_thread")]
    async fn a_stale_set_recomputation_never_overwrites_a_newer_one() {
        let id = hop_proto::Identity::generate();
        let store = Arc::new(Mutex::new(Store::open_in_memory(id.clone()).unwrap()));
        let dir = tempfile::tempdir().unwrap();
        let blobs = Arc::new(Mutex::new(BlobStore::open(dir.path(), 1 << 20).unwrap()));
        let cfg = NetConfig::local_test(MemoryLookup::new());
        let net = crate::Net::start(store.clone(), blobs, &id, cfg)
            .await
            .unwrap();
        let shared = net.shared.clone();
        let f1 = hop_proto::Identity::generate().public();
        let f2 = hop_proto::Identity::generate().public();

        let (s2, st2) = (shared.clone(), store.clone());
        *lock(&shared.set_read_hook) = Some(Box::new(move || {
            // Another connection ingests a follow and refreshes the set while
            // this recomputation is between reading the store and storing.
            let _ = std::thread::spawn(move || {
                let m = lock(&st2).publish(Content::Follow { feed: f2 }).unwrap();
                s2.on_local_message(&m, true);
            });
            std::thread::sleep(std::time::Duration::from_millis(300));
        }));
        let m = lock(&store).publish(Content::Follow { feed: f1 }).unwrap();
        shared.on_local_message(&m, true);

        let mut ok = false;
        for _ in 0..40 {
            let stored: HashSet<PublicKey> = lock(&store)
                .replication_set(shared.cfg.max_feeds)
                .unwrap()
                .into_iter()
                .collect();
            let active: HashSet<PublicKey> = shared.repl_list().into_iter().collect();
            if stored.contains(&f2) && active == stored {
                ok = true;
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        }
        assert!(
            ok,
            "the active replication set is stale: {:?}",
            shared.repl_list().contains(&f2)
        );
        assert!(shared.wants_feed(&f1) && shared.wants_feed(&f2));
        net.shutdown().await;
    }
}
