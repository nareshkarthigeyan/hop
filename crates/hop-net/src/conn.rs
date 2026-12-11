//! One sync connection: a reader task that ingests, and a writer task that
//! sends Hellos, answers and live pushes. The two never wait on each other,
//! so a slow peer can never deadlock us.

use std::collections::{HashMap, HashSet};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use hop_proto::PublicKey;
use hop_proto::wire::{
    Frame, HELLO_FLAG_GROUP_RECEIPTS, HELLO_FLAG_PUB, HELLO_FLAG_RECEIPTS, HELLO_FLAG_TYPING,
    MAX_BATCH, MAX_BATCH_BYTES, MAX_FRAME, PROTOCOL_VERSION,
};
use iroh::endpoint::{Connection, RecvStream, SendStream};
use tokio::sync::{Notify, mpsc};

use crate::NetEvent;
use crate::shared::{Peer, Shared, add};

/// At most this many ingest-triggered Hellos per window (fixpoint round cap).
const MAX_ROUNDS: u32 = 8;
const ROUND_WINDOW: Duration = Duration::from_secs(10);
/// Past the cap, pending re-Hellos are coalesced and sent at most this often.
const REHELLO_DEBOUNCE: Duration = Duration::from_millis(500);
/// Group introductions passed on per connection (0.6).
const MAX_JOIN_HINTS: usize = 8;

pub(crate) async fn read_frame(recv: &mut RecvStream) -> Result<Option<Frame>, String> {
    let mut len = [0u8; 4];
    match recv.read_exact(&mut len).await {
        Ok(()) => {}
        Err(iroh::endpoint::ReadExactError::FinishedEarly(0)) => return Ok(None),
        Err(e) => return Err(e.to_string()),
    }
    let len = u32::from_be_bytes(len) as usize;
    if len > MAX_FRAME {
        return Err(format!("frame too large: {len}"));
    }
    let mut buf = vec![0u8; len];
    recv.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
    Frame::decode(&buf).map(Some).map_err(|e| e.to_string())
}

struct Writer {
    shared: Arc<Shared>,
    peer: Arc<Peer>,
    send: SendStream,
    round: u32,
    rounds_in_window: u32,
    window_start: Instant,
    hello_pending: bool,
    last_hello: Instant,
}

impl Writer {
    async fn write(&mut self, f: &Frame) -> Result<(), String> {
        let bytes = f.encode().map_err(|e| e.to_string())?;
        let n = bytes.len() as u64;
        tokio::time::timeout(self.shared.cfg.write_timeout, self.send.write_all(&bytes))
            .await
            .map_err(|_| "write timeout".to_string())?
            .map_err(|e| e.to_string())?;
        add(&self.shared.stats.bytes_sent, n);
        add(&self.shared.stats.frames_sent, 1);
        Ok(())
    }

    async fn send_hello(&mut self) -> Result<(), String> {
        let list = self.shared.repl_list();
        let heads = {
            let store = self.shared.store();
            let all = store.heads().unwrap_or_default();
            list.iter()
                .map(|f| (*f, all.get(f).copied().unwrap_or(0)))
                .collect::<Vec<_>>()
        };
        let flags = if self.shared.cfg.is_pub {
            HELLO_FLAG_PUB
        } else {
            0
        } | HELLO_FLAG_RECEIPTS
            | HELLO_FLAG_GROUP_RECEIPTS
            | HELLO_FLAG_TYPING; // chat
        self.hello_pending = false;
        self.last_hello = Instant::now();
        self.write(&Frame::Hello {
            version: PROTOCOL_VERSION,
            heads,
            flags,
        })
        .await
    }

    /// Re-Hello caused by our set changing; capped per window.
    async fn maybe_rehello(&mut self) -> Result<(), String> {
        if self.window_start.elapsed() > ROUND_WINDOW {
            self.window_start = Instant::now();
            self.rounds_in_window = 0;
        }
        if self.rounds_in_window >= MAX_ROUNDS {
            self.hello_pending = true;
            return Ok(());
        }
        self.rounds_in_window += 1;
        self.send_hello().await
    }

    /// Sends everything the peer lacks for `feeds` (all wanted feeds if None).
    async fn send_diffs(&mut self, feeds: Option<Vec<PublicKey>>) -> Result<(), String> {
        let wants: HashMap<PublicKey, u64> = {
            let w = self.peer.wants();
            match &feeds {
                None => w.clone(),
                Some(fs) => fs
                    .iter()
                    .filter_map(|f| w.get(f).map(|s| (*f, *s)))
                    .collect(),
            }
        };
        if wants.is_empty() {
            return Ok(());
        }
        let heads = self.shared.store().heads().unwrap_or_default();
        let mut batch: Vec<Vec<u8>> = Vec::new();
        let mut batch_bytes = 0usize;
        let mut written: Vec<(PublicKey, u64)> = Vec::new();
        for (feed, peer_seq) in wants {
            let ours = heads.get(&feed).copied().unwrap_or(0);
            let mut next = peer_seq + 1;
            while next <= ours {
                let msgs =
                    self.shared
                        .store()
                        .messages_from(&feed, next, MAX_BATCH, MAX_BATCH_BYTES);
                let msgs = msgs.map_err(|e| e.to_string())?;
                if msgs.is_empty() {
                    break;
                }
                let count = msgs.len() as u64;
                for m in msgs {
                    if batch.len() >= MAX_BATCH || batch_bytes + m.len() > MAX_BATCH_BYTES {
                        self.flush(&mut batch, &mut batch_bytes).await?;
                    }
                    batch_bytes += m.len();
                    batch.push(m);
                }
                next += count;
                if let Some(w) = self.peer.wants().get_mut(&feed) {
                    *w = (*w).max(next - 1);
                }
                written.push((feed, next - 1));
            }
        }
        self.flush(&mut batch, &mut batch_bytes).await?;
        for (feed, seq) in written {
            self.peer.wrote(feed, seq);
        }
        Ok(())
    }

    async fn flush(&mut self, batch: &mut Vec<Vec<u8>>, bytes: &mut usize) -> Result<(), String> {
        if batch.is_empty() {
            return Ok(());
        }
        let n = batch.len() as u64;
        let frame = if batch.len() == 1 {
            Frame::Push(batch.pop().unwrap_or_default())
        } else {
            Frame::Messages(std::mem::take(batch))
        };
        batch.clear();
        *bytes = 0;
        self.write(&frame).await?;
        add(&self.shared.stats.msgs_sent, n);
        Ok(())
    }

    /// First-contact extras: pending invite accepts, DM hints.
    async fn on_first_hello(&mut self) -> Result<(), String> {
        let me = self.shared.me;
        let (pending, dm_hint) = {
            let store = self.shared.store();
            let pending: Vec<[u8; 16]> = store
                .pending_accepts()
                .unwrap_or_default()
                .into_iter()
                .filter(|(inviter, _)| *inviter == self.peer.remote)
                .map(|(_, n)| n)
                .collect();
            let wanted: HashSet<PublicKey> = self.peer.wants().keys().copied().collect();
            let mut hints: Vec<Vec<u8>> = if wanted.contains(&me) {
                Vec::new()
            } else {
                let dm = store
                    .my_dms_to(&self.peer.remote, 1)
                    .ok()
                    .and_then(|mut v| v.pop());
                let group = store.my_group_msg_for(&self.peer.remote).ok().flatten();
                // groups (0.8): my request to join a group this peer is an
                // admin of (through its invite link).
                let since = hop_proto::now_ms()
                    .saturating_sub(crate::dialer::JOIN_REACH_WINDOW.as_millis() as i64);
                let joins = store
                    .pending_join_hints_for(&self.peer.remote, since)
                    .unwrap_or_default();
                dm.into_iter().chain(group).chain(joins).collect()
            };
            // 0.6: introduce the peer to groups it was added to whose adder's
            // feed it does not replicate yet (the adder may be offline).
            for raw in store
                .group_join_hints(&self.peer.remote, &wanted, MAX_JOIN_HINTS)
                .unwrap_or_default()
            {
                if !hints.contains(&raw) {
                    hints.push(raw);
                }
            }
            (pending, hints)
        };
        for nonce in pending {
            self.write(&Frame::AcceptInvite { nonce }).await?;
        }
        for raw in dm_hint {
            self.write(&Frame::DmNotify(raw)).await?;
        }
        // chat: a read receipt that waited for this connection.
        if self.peer.receipts.load(Ordering::Relaxed)
            && let Some(seq) = self.shared.take_pending_seen(&self.peer.remote)
        {
            self.write(&Frame::Seen { seq }).await?;
        }
        if self.peer.group_receipts.load(Ordering::Relaxed) {
            for (group, seq) in self.shared.take_pending_seen_group(&self.peer.remote) {
                self.write(&Frame::SeenGroup { group, seq }).await?;
            }
        }
        Ok(())
    }

    async fn run(
        mut self,
        mut dirty: mpsc::Receiver<PublicKey>,
        mut control: mpsc::Receiver<Frame>,
    ) -> Result<(), String> {
        self.send_hello().await?;
        let mut catchup = tokio::time::interval(self.shared.cfg.catchup_every);
        catchup.tick().await;
        let mut answered_first = false;
        let cancel = self.peer.cancel.clone();
        let peer = self.peer.clone();
        loop {
            tokio::select! {
                _ = cancel.cancelled() => return Ok(()),
                _ = peer.answer.notified() => {
                    self.send_diffs(None).await?;
                    self.round += 1;
                    let round = self.round;
                    self.write(&Frame::Done { round }).await?;
                    if !answered_first {
                        answered_first = true;
                        self.on_first_hello().await?;
                    }
                }
                _ = peer.rehello.notified() => self.maybe_rehello().await?,
                _ = peer.drain.notified() => {
                    // account: everything the peer lacks, then the end of our stream. The
                    // peer's reader stores every frame before it reads the end, and then
                    // closes the connection: that close is the proof it has it all. Don't
                    // close it ourselves (that would drop data still in flight).
                    self.send_diffs(None).await?;
                    let _ = self.send.finish();
                    peer.conn.closed().await;
                    return Ok(());
                }
                Some(f) = control.recv() => self.write(&f).await?,
                Some(feed) = dirty.recv() => {
                    let mut feeds = vec![feed];
                    while let Ok(f) = dirty.try_recv() {
                        if !feeds.contains(&f) {
                            feeds.push(f);
                        }
                    }
                    self.send_diffs(Some(feeds)).await?;
                }
                _ = tokio::time::sleep_until((self.last_hello + REHELLO_DEBOUNCE).into()),
                    if self.hello_pending => {
                    self.send_hello().await?;
                }
                _ = catchup.tick() => {
                    if self.hello_pending {
                        self.send_hello().await?;
                    }
                    if peer.got_hello.load(Ordering::Relaxed) {
                        self.send_diffs(None).await?;
                    }
                }
            }
        }
    }
}

async fn reader(
    shared: Arc<Shared>,
    peer: Arc<Peer>,
    mut recv: RecvStream,
    rehello_self: Arc<Notify>,
) -> Result<(), String> {
    let me = shared.me;
    loop {
        let frame = tokio::select! {
            _ = peer.cancel.cancelled() => return Ok(()),
            f = read_frame(&mut recv) => f?,
        };
        let Some(frame) = frame else {
            return Ok(());
        };
        add(&shared.stats.frames_recv, 1);
        match frame {
            Frame::Hello {
                version,
                heads,
                flags,
            } => {
                if version != PROTOCOL_VERSION {
                    return Err(format!("unsupported protocol version {version}"));
                }
                add(&shared.stats.bytes_recv, 8 + heads.len() as u64 * 36);
                for (f, s) in &heads {
                    peer.confirm(*f, *s);
                }
                *peer.wants() = heads.into_iter().collect();
                let is_pub = flags & HELLO_FLAG_PUB != 0;
                if is_pub && !peer.is_pub.swap(true, Ordering::Relaxed) {
                    // reconnect (#124): one line, so reconnects can be timed from logcat.
                    tracing::info!(pub_ = ?peer.remote, "pub connected");
                } else if !is_pub {
                    peer.is_pub.store(false, Ordering::Relaxed);
                }
                peer.receipts
                    .store(flags & HELLO_FLAG_RECEIPTS != 0, Ordering::Relaxed);
                peer.group_receipts
                    .store(flags & HELLO_FLAG_GROUP_RECEIPTS != 0, Ordering::Relaxed);
                peer.typing
                    .store(flags & HELLO_FLAG_TYPING != 0, Ordering::Relaxed);
                peer.got_hello.store(true, Ordering::Relaxed);
                peer.answer.notify_one();
            }
            Frame::Messages(raws) => {
                add(
                    &shared.stats.bytes_recv,
                    raws.iter().map(|r| r.len() as u64).sum(),
                );
                if shared.ingest_from(&peer, raws) {
                    rehello_self.notify_one();
                }
            }
            Frame::Push(raw) => {
                add(&shared.stats.bytes_recv, raw.len() as u64);
                if shared.ingest_from(&peer, vec![raw]) {
                    rehello_self.notify_one();
                }
            }
            Frame::Done { .. } => {
                let has_my_feed = peer.wants().contains_key(&me);
                shared.emit(NetEvent::SyncDone {
                    peer: peer.remote,
                    has_my_feed,
                });
            }
            Frame::AcceptInvite { nonce } => shared.handle_accept_invite(&peer, nonce),
            Frame::InviteAccepted { nonce } => shared.handle_invite_accepted(peer.remote, nonce),
            Frame::InviteDeclined { nonce, reason } => {
                shared.handle_invite_declined(peer.remote, nonce, reason)
            }
            Frame::DmNotify(raw) => shared.handle_dm_notify(peer.remote, &raw),
            Frame::Seen { seq } => shared.handle_seen(peer.remote, seq),
            Frame::SeenGroup { group, seq } => shared.handle_seen_group(peer.remote, group, seq),
            Frame::Typing { group } => shared.handle_typing(&peer, group),
        }
    }
}

/// Runs a sync connection until it closes. `send`/`recv` is the single
/// bi-stream (opened by the dialer).
pub(crate) async fn run(
    shared: Arc<Shared>,
    conn: Connection,
    send: SendStream,
    recv: RecvStream,
    outbound: bool,
) {
    let remote = PublicKey(*conn.remote_id().as_bytes());
    let (dirty_tx, dirty_rx) = mpsc::channel(1024);
    let (control_tx, control_rx) = mpsc::channel(64);
    let cancel = shared.cancel.child_token();
    let peer = Arc::new(Peer {
        id: shared.next_conn_id.fetch_add(1, Ordering::Relaxed),
        remote,
        outbound,
        conn: conn.clone(),
        since: Instant::now(),
        wants: Default::default(),
        held: Default::default(),
        unconfirmed: Default::default(),
        got_hello: false.into(),
        is_pub: false.into(),
        receipts: false.into(),
        group_receipts: false.into(),
        typing: false.into(),
        typing_at: Mutex::new(None),
        dirty: dirty_tx,
        rehello: Notify::new(),
        answer: Notify::new(),
        drain: Notify::new(),
        control: control_tx,
        cancel: cancel.clone(),
    });
    if !shared.register(peer.clone()) {
        conn.close(2u32.into(), b"duplicate");
        return;
    }
    tracing::debug!(me = ?shared.me, ?remote, outbound, "sync connection up");

    let writer = Writer {
        shared: shared.clone(),
        peer: peer.clone(),
        send,
        round: 0,
        rounds_in_window: 0,
        last_hello: Instant::now(),
        window_start: Instant::now(),
        hello_pending: false,
    };
    // Gaps found by the reader ask our writer for a fresh Hello.
    let rehello_self = Arc::new(Notify::new());
    let rs = rehello_self.clone();
    let p2 = peer.clone();
    let relay = tokio::spawn(async move {
        loop {
            rs.notified().await;
            p2.rehello.notify_one();
        }
    });
    let mut wtask = tokio::spawn(writer.run(dirty_rx, control_rx));
    let mut rtask = tokio::spawn(reader(shared.clone(), peer.clone(), recv, rehello_self));
    let closed = conn.clone();
    tokio::select! {
        r = &mut wtask => if let Ok(Err(e)) = r { tracing::debug!(?remote, "writer ended: {e}") },
        r = &mut rtask => if let Ok(Err(e)) = r { tracing::debug!(?remote, "reader ended: {e}") },
        _ = closed.closed() => {},
        _ = cancel.cancelled() => {},
    }
    relay.abort();
    wtask.abort();
    rtask.abort();
    cancel.cancel();
    shared.unregister(&remote, peer.id);
    conn.close(0u32.into(), b"bye");
    tracing::debug!(me = ?shared.me, ?remote, "sync connection down");
}
