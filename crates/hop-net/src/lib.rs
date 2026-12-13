//! Hop networking: an iroh endpoint whose key is the identity key, the
//! `hop/sync/1` replication protocol, and peer management (dialing,
//! connection limits, rotation, back-off).
//!
//! ```text
//!  Net ──► Shared ──┬── accept loop ──► conn::run (reader task + writer task)
//!                   ├── dialer loop  ──► conn::run
//!                   └── conns: remote ─► Peer { wants, dirty queue, notifies }
//! ```

mod blob;
pub mod call;
mod conn;
mod dialer;
pub mod file;
pub mod jam;
pub mod jam_mesh;
pub mod presence;
mod shared;

use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use hop_proto::{Identity, InviteAddr, Message, PublicKey};
use hop_store::{BlobStore, Ingested, Store};
use iroh::address_lookup::MemoryLookup;
use iroh::endpoint::presets;
use iroh::{Endpoint, EndpointAddr, RelayMode, SecretKey, TransportAddr};
use tokio::sync::broadcast;
use tokio::task::JoinHandle;

pub use blob::BlobStatsSnapshot;
pub use call::{CallInfo, CallPhase, CallStatsSnapshot, MediaSink};
pub use file::{FileConn, FileFetchError, FileSource};
pub use iroh;
pub use shared::StatsSnapshot;

use shared::Shared;

/// Which relay servers to use.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum RelayChoice {
    /// No relays: direct connections only (tests, LAN).
    Disabled,
    /// n0's public relays.
    Default,
    /// Custom relay URLs.
    Custom(Vec<String>),
}

#[derive(Clone, Debug)]
pub struct NetConfig {
    pub relay: RelayChoice,
    /// n0 DNS/pkarr address publishing and resolution.
    pub n0_discovery: bool,
    /// Local-network discovery (mDNS-like swarm discovery).
    pub mdns: bool,
    /// Bind address. `None` = all interfaces, random port.
    pub bind_addr: Option<SocketAddr>,
    /// A shared in-memory address book (tests and the simulator use one to
    /// stand in for DNS discovery while staying offline).
    pub shared_lookup: Option<MemoryLookup>,
    /// Outbound connections to keep.
    pub max_outbound: usize,
    /// Inbound connections accepted at once.
    pub max_inbound: usize,
    /// Peer manager tick.
    pub tick: Duration,
    /// How often to rotate one outbound connection when at capacity.
    pub rotate_every: Duration,
    pub dial_timeout: Duration,
    /// Time allowed for a peer to open the sync stream.
    pub hello_timeout: Duration,
    /// Per-frame write timeout; a peer that stops reading is dropped.
    pub write_timeout: Duration,
    /// Re-send diffs to peers periodically (repairs lost pushes).
    pub catchup_every: Duration,
    /// Back-off bounds after failed dials.
    pub backoff_min: Duration,
    pub backoff_max: Duration,
    /// Announce this node as a pub in `Hello`.
    pub is_pub: bool,
    /// Delete feeds that leave the replication set.
    pub prune: bool,
    /// Max feeds in the replication set.
    pub max_feeds: usize,
    /// How long an unanswered call rings (45 s).
    pub ring_timeout: Duration,
    /// Pub: accept joins from anyone (no invite nonce needed). Off with
    /// `hop-pub --invite-only`.
    pub open_joins: bool,
    /// Pub: most members (feeds it follows) it accepts.
    pub max_members: usize,
    /// jam: speak only `hop/jam/1`, like 0.6 (tests of mixed rooms).
    pub jam_v1_only: bool,
    /// jam: behave like 0.8 (`hop/jam/2` and `hop/jam/1`, one host; no
    /// `hop/jam/3`), for tests of rooms with older phones.
    pub jam_legacy_only: bool,
}

impl Default for NetConfig {
    fn default() -> Self {
        NetConfig {
            relay: RelayChoice::Default,
            n0_discovery: true,
            mdns: true,
            bind_addr: None,
            shared_lookup: None,
            max_outbound: 8,
            max_inbound: 32,
            tick: Duration::from_secs(2),
            rotate_every: Duration::from_secs(120),
            dial_timeout: Duration::from_secs(15),
            hello_timeout: Duration::from_secs(20),
            write_timeout: Duration::from_secs(30),
            catchup_every: Duration::from_secs(30),
            backoff_min: Duration::from_secs(2),
            backoff_max: Duration::from_secs(600),
            is_pub: false,
            prune: true,
            max_feeds: hop_proto::wire::MAX_HELLO_FEEDS,
            ring_timeout: crate::call::RING_TIMEOUT,
            open_joins: true,
            max_members: 100_000,
            jam_v1_only: false,
            jam_legacy_only: false,
        }
    }
}

impl NetConfig {
    /// Fully offline, localhost-only configuration for tests and simulation.
    pub fn local_test(lookup: MemoryLookup) -> Self {
        NetConfig {
            relay: RelayChoice::Disabled,
            n0_discovery: false,
            mdns: false,
            bind_addr: Some(SocketAddr::from(([127, 0, 0, 1], 0))),
            shared_lookup: Some(lookup),
            tick: Duration::from_millis(250),
            rotate_every: Duration::from_secs(5),
            dial_timeout: Duration::from_secs(5),
            hello_timeout: Duration::from_secs(5),
            write_timeout: Duration::from_secs(10),
            catchup_every: Duration::from_secs(3),
            backoff_min: Duration::from_millis(300),
            backoff_max: Duration::from_secs(5),
            ..NetConfig::default()
        }
    }
}

#[derive(Debug, thiserror::Error)]
pub enum NetError {
    #[error("bind failed: {0}")]
    Bind(String),
    #[error("storage: {0}")]
    Store(String),
}

/// Events for the application layer.
#[derive(Clone, Debug)]
pub enum NetEvent {
    /// New messages were ingested from the network.
    Ingested(Vec<Ingested>),
    /// The set of live connections changed.
    PeersChanged,
    /// A peer finished answering our Hello. `has_my_feed` is true if the
    /// peer replicates my feed (used to finish a restore).
    SyncDone { peer: PublicKey, has_my_feed: bool },
    /// We are the inviter and `peer` accepted our invite.
    InviteAccepted { peer: PublicKey },
    /// We accepted `inviter`'s invite and they confirmed.
    InviteConfirmed { inviter: PublicKey },
    /// #130: `peer` sent an invite nonce that isn't one of my invites: maybe
    /// one of my Jam links. Answer with [`Net::confirm_invite`] or
    /// [`Net::decline_invite`], or not at all.
    InviteKnock { peer: PublicKey, nonce: [u8; 16] },
    /// #130: `inviter` turned my knock with `nonce` down (`reason`: a
    /// `hop_proto::jam_link::LinkRefusal` code).
    InviteDeclined {
        inviter: PublicKey,
        nonce: [u8; 16],
        reason: u8,
    },
    /// A requested blob is now held locally.
    BlobReady { hash: [u8; 32] },
    /// A call changed state.
    Call(CallInfo),
    /// chat: `peer` has seen my messages up to `seq` of my feed (ephemeral).
    Seen { peer: PublicKey, seq: u64 },
    /// chat: `peer` has read my messages in `group` up to `seq` of my feed
    /// (ephemeral).
    SeenGroup {
        peer: PublicKey,
        group: [u8; 16],
        seq: u64,
    },
    /// chat: `peer` is typing to me (`group: None`) or in `group`
    /// (ephemeral; lapses after a few seconds without another).
    Typing {
        peer: PublicKey,
        group: Option<[u8; 16]>,
    },
    /// jam: the room I am in changed, said something, or ended.
    Jam(jam::JamEvent),
}

/// reconnect (#124): what a running node reaches right now.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct LinkHealth {
    /// Connected to a home relay (reachable by anyone who knows our id).
    pub relay_connected: bool,
    /// Live sync connections.
    pub peers: u32,
    /// Pubs in use (pinned).
    pub pubs: u32,
    /// At least one of them is connected.
    pub pub_connected: bool,
}

#[derive(Clone, Debug, Default)]
pub struct NetStatus {
    pub online: bool,
    pub peers: u32,
    pub relay_url: Option<String>,
}

/// Running network node. Dropping it without `shutdown` aborts its tasks.
pub struct Net {
    shared: Arc<Shared>,
    tasks: Vec<JoinHandle<()>>,
}

impl Net {
    pub async fn start(
        store: Arc<Mutex<Store>>,
        blobs: Arc<Mutex<BlobStore>>,
        identity: &Identity,
        cfg: NetConfig,
    ) -> Result<Net, NetError> {
        let lookup = cfg.shared_lookup.clone().unwrap_or_default();
        let mut alpns = vec![
            hop_proto::wire::ALPN.to_vec(),
            hop_proto::blob::ALPN.to_vec(),
            hop_proto::call::ALPN.to_vec(),
            // calls: group-call presence (0.4)
            hop_proto::call::PRESENCE_ALPN.to_vec(),
            // money lane (#94): direct file transfer between friends
            hop_proto::file::ALPN.to_vec(),
            // multi-device (#126): pairing a new device
            hop_proto::device_link::ALPN.to_vec(),
        ];
        // jam: listen and watch together; hop/jam/3 (0.9, hostless) first, then
        // hop/jam/2 (0.7) and hop/jam/1, which a 0.9 phone answers as a bridge.
        if !cfg.jam_v1_only && !cfg.jam_legacy_only {
            alpns.push(hop_proto::jam_room::ALPN_V3.to_vec());
        }
        if !cfg.jam_v1_only {
            alpns.push(hop_proto::jam::ALPN_V2.to_vec());
        }
        alpns.push(hop_proto::jam::ALPN.to_vec());
        let endpoint = bind_endpoint(identity, &cfg, &lookup, alpns).await?;

        let (shared, fetch_rx) =
            Shared::new(store, blobs, identity.public(), cfg, endpoint, lookup)?;
        shared.load_addr_hints();
        shared.publish_own_addr();

        let tasks = vec![
            tokio::spawn(shared.clone().accept_loop()),
            tokio::spawn(shared.clone().dialer_loop()),
            tokio::spawn(shared.clone().fetch_loop(fetch_rx)),
            tokio::spawn(shared.clone().relay_watch_loop()), // reconnect (#124)
        ];
        Ok(Net { shared, tasks })
    }

    pub fn me(&self) -> PublicKey {
        self.shared.me
    }

    /// multi-device (#126): incoming `hop/link/1` connections from now on (replaces an
    /// earlier receiver).
    pub fn link_incoming(
        &self,
    ) -> tokio::sync::mpsc::UnboundedReceiver<iroh::endpoint::Connection> {
        let (tx, rx) = tokio::sync::mpsc::unbounded_channel();
        *shared::lock(&self.shared.link_tx) = Some(tx);
        rx
    }

    pub fn subscribe(&self) -> broadcast::Receiver<NetEvent> {
        self.shared.events.subscribe()
    }

    /// Call after publishing a local message.
    pub fn announce(&self, msg: &Message, graph_changed: bool) {
        self.shared.on_local_message(msg, graph_changed);
    }

    /// reconnect (#124): the phone's network changed, or the app came back
    /// after a long sleep (iroh cannot watch the network itself on Android):
    /// re-check paths now, forget back-offs earned while there was no network
    /// and redial at once. Bursts are debounced.
    pub fn network_changed(&self) {
        self.shared.network_changed();
    }

    /// reconnect (#124): relay and peer connections right now.
    pub fn link_health(&self) -> LinkHealth {
        self.shared.link_health()
    }

    /// Recompute the replication set (after local changes such as adding a pub).
    pub fn refresh(&self) {
        self.shared.refresh_set();
    }

    /// My copy of `feed` was dropped from `seq` on to be fetched back: forget what peers were
    /// sent from there (they may have refused it) and start a new sync round with each.
    pub fn resend_from(&self, feed: PublicKey, seq: u64) {
        for p in self.shared.peers() {
            if let Some(w) = p.wants().get_mut(&feed) {
                *w = (*w).min(seq.saturating_sub(1));
            }
            p.rehello.notify_one();
        }
    }

    /// Remember how to reach `peer` (from an invite or config).
    pub fn add_peer_addr(&self, peer: PublicKey, addr: &InviteAddr) {
        self.shared.add_addr_hint(peer, addr, true);
    }

    /// Ask the peer manager to dial `peer` as soon as possible.
    pub fn dial_now(&self, peer: PublicKey) {
        self.shared.dial_soon(peer);
    }

    /// Send an invite acceptance now if connected, otherwise dial (the
    /// acceptance is sent on connect from the pending list).
    /// Invalid messages received from `peer` (a misbehaving pub is dropped).
    pub fn bad_data_from(&self, peer: &PublicKey) -> u32 {
        self.shared.bad_data_from(peer)
    }

    /// Consecutive failed dials to `peer`.
    pub fn dial_failures(&self, peer: &PublicKey) -> u32 {
        self.shared.dial_failures(peer)
    }

    /// A cheap handle for async work outside the node's lock (pub probes).
    pub fn handle(&self) -> NetHandle {
        NetHandle(self.shared.clone())
    }

    /// While restoring my feed, hold back publishing on behalf of peers
    /// (invite accepts); `false` replays what waited.
    pub fn set_restoring(&self, on: bool) {
        self.shared.set_restoring(on);
    }

    pub fn accept_invite(&self, inviter: PublicKey, nonce: [u8; 16]) {
        self.shared.accept_invite(inviter, nonce);
    }

    /// #130: lets `peer` in after its [`NetEvent::InviteKnock`] (I follow it and confirm).
    pub fn confirm_invite(&self, peer: PublicKey, nonce: [u8; 16]) {
        self.shared.confirm_invite(peer, nonce);
    }

    /// #130: turns `peer`'s knock down, saying why (a `LinkRefusal` code).
    pub fn decline_invite(&self, peer: PublicKey, nonce: [u8; 16], reason: u8) {
        self.shared.decline_invite(peer, nonce, reason);
    }

    /// Deliver a DM hint directly if connected to `to`.
    pub fn dm_sent(&self, to: PublicKey, raw: Vec<u8>) {
        self.shared.dm_sent(to, raw);
    }

    /// Hand a group message directly to members that do not replicate us.
    pub fn group_sent(&self, members: &[PublicKey], raw: Vec<u8>) {
        self.shared.group_sent(members, raw);
    }

    /// chat: tells `author` (ephemerally) that I have seen their messages up
    /// to `seq` of their feed. Delivered now or on the next connection.
    pub fn send_seen(&self, author: PublicKey, seq: u64) {
        self.shared.send_seen(author, seq);
    }

    /// chat: tells `author` (ephemerally) that I have read their messages in
    /// `group` up to `seq` of their feed. Delivered now or on the next
    /// connection, and only to nodes that understand it.
    pub fn send_seen_group(&self, author: PublicKey, group: [u8; 16], seq: u64) {
        self.shared.send_seen_group(author, group, seq);
    }

    /// chat: tells `peer` (ephemerally) that I am typing to them, or in
    /// `group`. Only over a live connection; returns whether it went out.
    pub fn send_typing(&self, peer: PublicKey, group: Option<[u8; 16]>) -> bool {
        self.shared.send_typing(peer, group)
    }

    /// Download a blob from whoever has it (`hints`: likely holders).
    /// `NetEvent::BlobReady` follows on success.
    pub fn fetch_blob(&self, hash: [u8; 32], max_size: u32, hints: Vec<PublicKey>) {
        self.shared.want_blob(hash, max_size, hints);
    }

    pub fn blob_stats(&self) -> BlobStatsSnapshot {
        self.shared.blob_stats.snapshot()
    }

    // ------------------------------------------------------------- calls

    pub fn set_media_sink(&self, sink: Option<Arc<dyn MediaSink>>) {
        self.shared.set_media_sink(sink);
    }

    /// Starts a call; returns its id (hex).
    pub fn call_start(&self, peer: PublicKey, video: bool) -> Result<String, String> {
        self.shared.start_call(peer, video, None)
    }

    /// Starts one leg of a group call. All legs of one group call share `session`
    /// (24 lowercase hex characters); a phone may be in several calls only within one session.
    pub fn call_start_in_session(
        &self,
        peer: PublicKey,
        video: bool,
        session: &str,
    ) -> Result<String, String> {
        self.shared
            .start_call(peer, video, Some(session.to_string()))
    }

    pub fn call_accept(&self, id: &str, video: bool) -> Result<(), String> {
        self.shared.accept_call(&call_id(id)?, video)
    }

    pub fn call_decline(&self, id: &str) -> Result<(), String> {
        self.shared.decline_call(&call_id(id)?)
    }

    pub fn call_end(&self, id: &str) -> Result<(), String> {
        self.shared.hangup_call(&call_id(id)?)
    }

    pub fn call_set_muted(&self, id: &str, muted: bool) -> Result<(), String> {
        self.shared.set_call_muted(&call_id(id)?, muted)
    }

    pub fn call_set_camera(&self, id: &str, on: bool) -> Result<(), String> {
        self.shared.set_call_camera(&call_id(id)?, on)
    }

    pub fn call_send_audio(&self, id: &str, pcm: &[i16]) -> Result<(), String> {
        self.shared.send_audio(&call_id(id)?, pcm)
    }

    pub fn call_send_video(
        &self,
        id: &str,
        frame: Vec<u8>,
        keyframe: bool,
        ts_us: i64,
    ) -> Result<(), String> {
        self.shared
            .send_video(&call_id(id)?, frame, keyframe, ts_us)
    }

    pub fn call_request_keyframe(&self, id: &str) -> Result<(), String> {
        self.shared.request_keyframe(&call_id(id)?)
    }

    pub fn call_stats(&self, id: &str) -> Result<CallStatsSnapshot, String> {
        self.shared.call_stats(&call_id(id)?)
    }

    /// Asks the other members of group `gid` whether a call is running in it (blocks for up to
    /// [`presence::PRESENCE_TIMEOUT`] plus a dial). See [`presence`].
    /// The future owns what it needs, so the caller can let go of the `Net` while it runs.
    pub fn call_probe_group(
        &self,
        gid: hop_proto::group::GroupId,
    ) -> impl std::future::Future<Output = Option<presence::LiveSession>> + Send + use<> {
        let shared = self.shared.clone();
        async move { shared.probe_group_call(gid).await }
    }

    // ------------------------------------------------------------- jam

    /// Gives the Jam engine the key it signs room events with (call once after start).
    pub fn jam_set_identity(&self, id: &Identity) {
        *shared::lock(&self.shared.jams.identity) = Some(id.clone());
    }

    /// Speaks only the 0.8 Jam protocols (tests).
    pub fn jam_legacy_only(&self) -> bool {
        self.shared.jam_legacy_only()
    }

    /// Opens a 0.9 room (see [`jam_mesh`]); I am its opener and first host.
    pub fn jam_open(
        &self,
        room: hop_proto::jam::RoomId,
        token: hop_proto::jam::Token,
        title: String,
        kind: hop_proto::jam_room::RoomKind,
    ) -> Result<jam::JamSnapshot, String> {
        if self.shared.jam_legacy_only() {
            return self
                .shared
                .jam_host(room, token, title, hop_proto::jam::JamState::default());
        }
        self.shared.mesh_open(room, token, title, kind)
    }

    /// Joins a room (0.9 or, failing that, a 0.8 host's): everyone in
    /// `candidates` (the invite's host first) and in the relay's view of the
    /// room is asked at once. `relay`: the room's events read from feeds.
    pub fn jam_join_room(
        &self,
        room: hop_proto::jam::RoomId,
        token: hop_proto::jam::Token,
        founder: PublicKey,
        candidates: Vec<PublicKey>,
        relay: Vec<hop_proto::jam_room::Event>,
    ) -> impl std::future::Future<Output = Result<jam::JamSnapshot, String>> + Send + use<> {
        let shared = self.shared.clone();
        async move {
            if shared.jam_legacy_only() {
                return shared.jam_join(room, token, candidates).await;
            }
            use std::sync::atomic::Ordering;
            if shared.jam_snapshot().is_some() || shared.jams.joining.swap(true, Ordering::SeqCst) {
                return Err("already in a Jam".into());
            }
            let out = shared
                .clone()
                .mesh_join(room, token, founder, candidates, relay)
                .await;
            shared.jams.joining.store(false, Ordering::SeqCst);
            out
        }
    }

    /// Tests: drops out of the room as a phone that dies does: no `Leave`, no
    /// `Bye`, nothing posted; its links just go quiet.
    pub fn jam_vanish(&self) {
        if let Some(m) = shared::lock(&self.shared.jams.mesh).take() {
            m.vanish();
        }
    }

    /// Tests: the phone goes silent without a word, as an app frozen in the
    /// background or a network gone without a close does: the room stops
    /// reading, writing, ticking and answering, but its links stay open.
    /// `false` thaws it.
    pub fn jam_freeze(&self, frozen: bool) {
        self.shared
            .jams
            .frozen
            .store(frozen, std::sync::atomic::Ordering::SeqCst);
    }

    /// Before a restart: takes the 0.9 room I am in out of this network,
    /// without a word, to carry on in the next one ([`Net::jam_resume`]).
    /// None when I am in no room or in a 0.8 one.
    pub fn jam_detach(&self) -> Option<jam_mesh::JamCarry> {
        self.shared.mesh_detach()
    }

    /// After a restart: carries on in the room [`Net::jam_detach`] took out.
    pub fn jam_resume(&self, carry: jam_mesh::JamCarry) -> Result<jam::JamSnapshot, String> {
        self.shared.mesh_resume(carry)
    }

    /// Events of the room I am in, read from a feed (the relay).
    pub fn jam_relay_in(
        &self,
        room: hop_proto::jam::RoomId,
        events: Vec<hop_proto::jam_room::Event>,
    ) {
        self.shared.mesh_relay_in(room, events)
    }

    /// Opens a Jam room hosted here the 0.8 way (see [`jam`]). One room at a time.
    pub fn jam_host(
        &self,
        room: hop_proto::jam::RoomId,
        token: hop_proto::jam::Token,
        title: String,
        state: hop_proto::jam::JamState,
    ) -> Result<jam::JamSnapshot, String> {
        self.shared.jam_host(room, token, title, state)
    }

    /// Joins a room: `candidates[0]` is the invite's host, the rest are asked
    /// at once if it does not answer. The future owns what it needs.
    pub fn jam_join(
        &self,
        room: hop_proto::jam::RoomId,
        token: hop_proto::jam::Token,
        candidates: Vec<PublicKey>,
    ) -> impl std::future::Future<Output = Result<jam::JamSnapshot, String>> + Send + use<> {
        let shared = self.shared.clone();
        async move { shared.jam_join(room, token, candidates).await }
    }

    pub fn jam_command(&self, cmd: hop_proto::jam::Command) -> Result<(), String> {
        self.shared.jam_command(cmd)
    }

    pub fn jam_say(&self, text: String) -> Result<(), String> {
        self.shared.jam_say(text)
    }

    /// Hosting: who may control the player; `grant` gives or takes back one member's control.
    pub fn jam_set_control(
        &self,
        mode: Option<hop_proto::jam::ControlMode>,
        grant: Option<(PublicKey, bool)>,
    ) -> Result<(), String> {
        self.shared.jam_set_control(mode, grant)
    }

    /// Hosting: hands the host role to `to` and stays in the room as a member.
    pub fn jam_make_host(&self, to: PublicKey) -> Result<(), String> {
        self.shared.jam_make_host(to)
    }

    /// #130: while the room I am in is private, this phone lets `who` in
    /// (people I invited). No effect while it is public.
    pub fn jam_allow(&self, who: &[PublicKey]) {
        self.shared.mesh_allow(who)
    }

    /// Says "still here" in the 0.9 room I am in (see `jam_mesh`); false
    /// when there is nothing to say it in.
    pub fn jam_touch(&self) -> bool {
        self.shared.mesh_touch()
    }

    /// Leaves; a host hands the room over, or with `end` ends it for everyone.
    pub fn jam_leave(&self, end: bool) {
        self.shared.jam_leave(end)
    }

    pub fn jam_snapshot(&self) -> Option<jam::JamSnapshot> {
        self.shared.jam_snapshot()
    }

    /// The room's chat as this phone saw it, oldest first.
    pub fn jam_chat_log(&self) -> Vec<hop_proto::jam::ChatLine> {
        self.shared.jam_chat_log()
    }

    /// My current addresses, for invites.
    pub fn my_addr(&self) -> InviteAddr {
        to_invite_addr(&self.shared.endpoint.addr())
    }

    pub fn is_connected(&self, peer: &PublicKey) -> bool {
        self.shared.is_connected(peer)
    }

    pub fn connected_peers(&self) -> Vec<PublicKey> {
        self.shared.connected_peers()
    }

    pub fn status(&self) -> NetStatus {
        self.shared.status()
    }

    pub fn stats(&self) -> StatsSnapshot {
        self.shared.stats.snapshot()
    }

    /// The replication set the network is currently acting on (what our
    /// Hellos list and what ingest accepts).
    pub fn active_set(&self) -> Vec<PublicKey> {
        self.shared.repl_list()
    }

    /// account: before shutting down for good, makes sure connected peers
    /// that replicate my feed have *stored* all of it. Each is sent what it
    /// lacks, then the end of our sync stream; a peer closes the connection
    /// only after its reader has ingested every frame before that end.
    ///
    /// Keeps going until `timeout`: a peer whose connection ended some
    /// other way (replaced by a duplicate, rotated, lost) or that has not
    /// said hello yet is drained when it is back. Done early once at least
    /// one peer has confirmed and no connected one is left. Returns how many
    /// confirmed. Connections are gone afterwards: call it only right before
    /// `shutdown`.
    pub async fn drain(&self, timeout: Duration) -> u32 {
        let me = self.shared.me;
        let deadline = tokio::time::Instant::now() + timeout;
        let mut reached: std::collections::HashSet<PublicKey> = Default::default();
        loop {
            let peers: Vec<_> = self
                .shared
                .peers()
                .into_iter()
                .filter(|p| !reached.contains(&p.remote) && p.wants().contains_key(&me))
                .collect();
            if peers.is_empty() && !reached.is_empty() {
                break;
            }
            for p in &peers {
                p.drain.notify_one();
            }
            for p in &peers {
                match tokio::time::timeout_at(deadline, p.conn.closed()).await {
                    Ok(iroh::endpoint::ConnectionError::ApplicationClosed(c))
                        if c.error_code == 0u32.into() =>
                    {
                        reached.insert(p.remote);
                    }
                    Ok(e) => tracing::debug!(peer = ?p.remote, "drain: closed otherwise: {e}"),
                    Err(_) => tracing::debug!(peer = ?p.remote, "drain: timed out"),
                }
            }
            if tokio::time::Instant::now() >= deadline {
                break;
            }
            if peers.is_empty() {
                tokio::time::sleep(Duration::from_millis(100)).await;
            }
        }
        reached.len() as u32
    }

    /// Connected peers whose last Hello listed `feed`, with the seq we
    /// know each holds (delivery ticks; diagnostics: what makes the feed "covered").
    pub fn peers_listing(&self, feed: &PublicKey) -> Vec<(PublicKey, u64)> {
        self.shared
            .peers()
            .iter()
            .filter(|p| p.wants().contains_key(feed))
            .filter_map(|p| p.holds(feed).map(|s| (p.remote, s)))
            .collect()
    }

    /// Graceful shutdown: stop tasks, close connections, close the endpoint.
    pub async fn shutdown(mut self) {
        self.shared.end_all_calls();
        self.shared.jam_shutdown();
        self.shared.cancel.cancel();
        self.shared.close_all();
        // Tasks watch the cancel token; give them one shared deadline, then abort.
        let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
        for t in self.tasks.drain(..) {
            let abort = t.abort_handle();
            if tokio::time::timeout_at(deadline, t).await.is_err() {
                abort.abort();
            }
        }
        let _ = tokio::time::timeout(Duration::from_secs(3), self.shared.endpoint.close()).await;
    }
}

impl Drop for Net {
    fn drop(&mut self) {
        self.shared.cancel.cancel();
        for t in &self.tasks {
            t.abort();
        }
    }
}

fn call_id(s: &str) -> Result<hop_proto::call::CallId, String> {
    call::parse_call_id(s).ok_or_else(|| "not a call id".to_string())
}

/// Clonable handle to a running network for async helpers.
#[derive(Clone)]
pub struct NetHandle(Arc<Shared>);

impl NetHandle {
    /// multi-device (#126): dials `peer` on `alpn` from this node's endpoint. `addr` is a
    /// dialing hint (a scanned link request code's relay URL), used when discovery has not
    /// published the peer yet; nothing is remembered about `peer` afterwards, so a device
    /// that is never approved leaves nothing behind.
    pub async fn connect_alpn(
        &self,
        peer: PublicKey,
        alpn: &[u8],
        addr: Option<&InviteAddr>,
        timeout: Duration,
    ) -> Option<iroh::endpoint::Connection> {
        let id = iroh::PublicKey::from_bytes(peer.as_bytes()).ok()?;
        let target = match addr {
            Some(a) => to_endpoint_addr(&peer, a)?,
            None => EndpointAddr::new(id),
        };
        tokio::time::timeout(timeout, self.0.endpoint.connect(target, alpn))
            .await
            .ok()?
            .ok()
    }

    /// Dials `peer` once on the sync ALPN and reports the handshake time,
    /// without registering a sync connection (pub health checks).
    pub async fn probe(&self, peer: PublicKey, timeout: Duration) -> Option<Duration> {
        let id = iroh::PublicKey::from_bytes(peer.as_bytes()).ok()?;
        let t = std::time::Instant::now();
        let conn = tokio::time::timeout(
            timeout,
            self.0
                .endpoint
                .connect(EndpointAddr::new(id), hop_proto::wire::ALPN),
        )
        .await
        .ok()?
        .ok()?;
        let rtt = t.elapsed();
        conn.close(0u32.into(), b"probe");
        Some(rtt)
    }
}

/// An endpoint with `identity`'s key, configured like the network's.
async fn bind_endpoint(
    identity: &Identity,
    cfg: &NetConfig,
    lookup: &MemoryLookup,
    alpns: Vec<Vec<u8>>,
) -> Result<Endpoint, NetError> {
    let secret = SecretKey::from_bytes(&identity.seed());
    let mut builder = if cfg.n0_discovery {
        Endpoint::builder(presets::N0)
    } else {
        Endpoint::builder(presets::Minimal)
    };
    builder = builder
        .secret_key(secret)
        .alpns(alpns)
        .address_lookup(lookup.clone());
    builder = match &cfg.relay {
        RelayChoice::Disabled => builder.relay_mode(RelayMode::Disabled),
        RelayChoice::Default => builder.relay_mode(RelayMode::Default),
        RelayChoice::Custom(urls) => {
            let parsed: Vec<iroh::RelayUrl> = urls.iter().filter_map(|u| u.parse().ok()).collect();
            if parsed.is_empty() {
                builder.relay_mode(RelayMode::Default)
            } else {
                builder.relay_mode(RelayMode::custom(parsed))
            }
        }
    };
    if cfg.mdns {
        builder = builder.address_lookup(iroh_mdns_address_lookup::MdnsAddressLookup::builder());
    }
    if let Some(addr) = cfg.bind_addr {
        builder = builder
            .clear_ip_transports()
            .bind_addr(addr)
            .map_err(|e| NetError::Bind(e.to_string()))?;
    }
    builder
        .bind()
        .await
        .map_err(|e| NetError::Bind(e.to_string()))
}

/// multi-device (#126): a new device's one-off connection to the main device it is linking
/// to, before it runs a network of its own. The endpoint closes when the connection is
/// dropped and `endpoint` with it.
pub async fn link_dial(
    identity: &Identity,
    cfg: &NetConfig,
    target: PublicKey,
    relay_url: Option<&str>,
    timeout: Duration,
) -> Result<(Endpoint, iroh::endpoint::Connection), NetError> {
    let lookup = cfg.shared_lookup.clone().unwrap_or_default();
    let endpoint = bind_endpoint(
        identity,
        cfg,
        &lookup,
        vec![hop_proto::device_link::ALPN.to_vec()],
    )
    .await?;
    let addr = to_endpoint_addr(
        &target,
        &InviteAddr {
            relay_url: relay_url.map(str::to_string),
            direct: Vec::new(),
        },
    )
    .ok_or_else(|| NetError::Bind("bad device key".into()))?;
    let conn = tokio::time::timeout(
        timeout,
        endpoint.connect(addr, hop_proto::device_link::ALPN),
    )
    .await
    .map_err(|_| NetError::Bind("timed out reaching your other device".into()))?
    .map_err(|e| NetError::Bind(e.to_string()))?;
    Ok((endpoint, conn))
}

/// multi-device (#126): the new device's one-off endpoint, waiting for the main device to
/// dial it on `hop/link/1` (the reversed link flow, where the new device shows the code).
/// Mirrors [`link_dial`]. Read the address to put in the request code off the returned
/// endpoint with [`to_invite_addr`]; close the endpoint when the link is done.
pub async fn link_listen(identity: &Identity, cfg: &NetConfig) -> Result<Endpoint, NetError> {
    let lookup = cfg.shared_lookup.clone().unwrap_or_default();
    let endpoint = bind_endpoint(
        identity,
        cfg,
        &lookup,
        vec![hop_proto::device_link::ALPN.to_vec()],
    )
    .await?;
    // With a shared address book (tests, the simulator) there is no discovery to publish to,
    // so register ourselves the way `Shared::publish_own_addr` does or nobody can find us.
    if cfg.shared_lookup.is_some() {
        let addr = endpoint.addr();
        if !addr.is_empty() {
            lookup.add_endpoint_info(addr);
        }
    }
    Ok(endpoint)
}

/// How long a dialer gets to finish its handshake once it has arrived. Its own bound, not the
/// caller's `timeout`: that one is a polling interval, and a QUIC handshake through a relay
/// takes longer than a poll.
const LINK_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(30);

/// multi-device (#126): the next connection to a [`link_listen`] endpoint, or `Ok(None)` when
/// `timeout` passes with nobody dialing.
///
/// Nobody dialing is an ordinary outcome, not an error, because the endpoint stays bound
/// either way: a caller can poll with a short `timeout` and keep waiting on the same endpoint,
/// instead of rebinding, which costs a dialer in flight its connection and makes the device
/// unreachable until discovery has republished it.
pub async fn link_accept(
    endpoint: &Endpoint,
    timeout: Duration,
) -> Result<Option<iroh::endpoint::Connection>, NetError> {
    let waiting = |e: &str| NetError::Bind(e.to_string());
    let Ok(incoming) = tokio::time::timeout(timeout, endpoint.accept()).await else {
        return Ok(None);
    };
    let incoming = incoming.ok_or_else(|| waiting("this device stopped waiting"))?;
    let accepting = incoming
        .accept()
        .map_err(|e| NetError::Bind(e.to_string()))?;
    let conn = tokio::time::timeout(LINK_HANDSHAKE_TIMEOUT, accepting)
        .await
        .map_err(|_| waiting("your other device stopped answering"))?
        .map_err(|e| NetError::Bind(e.to_string()))?;
    Ok(Some(conn))
}

pub fn to_invite_addr(addr: &EndpointAddr) -> InviteAddr {
    InviteAddr {
        relay_url: addr.relay_urls().next().map(|u| u.to_string()),
        direct: addr.ip_addrs().copied().take(16).collect(),
    }
}

pub fn to_endpoint_addr(peer: &PublicKey, addr: &InviteAddr) -> Option<EndpointAddr> {
    let id = iroh::PublicKey::from_bytes(peer.as_bytes()).ok()?;
    let mut addrs: Vec<TransportAddr> = addr.direct.iter().map(|a| TransportAddr::Ip(*a)).collect();
    if let Some(u) = addr.relay_url.as_ref().and_then(|u| u.parse().ok()) {
        addrs.push(TransportAddr::Relay(u));
    }
    Some(EndpointAddr::from_parts(id, addrs))
}
