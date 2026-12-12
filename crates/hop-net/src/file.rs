//! money lane (#94): `hop/file/1`, direct file transfer between friends (see
//! `hop_proto::file`). This module only moves bytes: which offers exist, who may fetch them and
//! where the bytes live is the [`FileSource`] the core installs. A peer the source refuses (a
//! pub, a stranger) gets [`FileResponse::Refused`] and nothing else.

use std::sync::Arc;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::time::{Duration, Instant};

use hop_proto::PublicKey;
use hop_proto::file::{ALPN, FilePart, FileRequest, FileResponse, MAX_CHUNK, MAX_HEADER};
use iroh::EndpointAddr;
use iroh::endpoint::{Connection, RecvStream, SendStream};

use crate::shared::Shared;

/// A connection is stalled, and its requests fail, when none of them moved a byte for this
/// long. How long one answer takes doesn't matter: a slow path is fine, a stalled one isn't. (Up
/// to 0.9.1 each request had 60 s in all, so on a path slower than a few chunks a minute nothing
/// finished.) The connection, not each request, is the unit: on a slow relayed path a request
/// can wait many seconds behind the others' bytes in the queues while the connection moves.
pub const FILE_IDLE_TIMEOUT: Duration = Duration::from_secs(20);
/// Dialing the sender is given this long.
pub const FILE_DIAL_TIMEOUT: Duration = Duration::from_secs(25);
/// Requests served at once (all peers); more are told to wait.
const MAX_INFLIGHT: usize = 8;
/// A fetch reports the bytes that arrived once they come to this many, or this long after its
/// last report, and at its end.
const REPORT_BYTES: usize = 64 * 1024;
const REPORT_GAP: Duration = Duration::from_millis(200);

/// When a connection last moved bytes of any of its requests.
struct Pulse {
    born: Instant,
    /// Milliseconds after `born`.
    last: AtomicU64,
}

impl Pulse {
    fn new() -> Arc<Pulse> {
        Arc::new(Pulse {
            born: Instant::now(),
            last: AtomicU64::new(0),
        })
    }

    fn beat(&self) {
        let now = self.born.elapsed().as_millis() as u64;
        self.last.fetch_max(now, Ordering::Relaxed);
    }

    fn quiet_for(&self) -> Duration {
        self.born
            .elapsed()
            .saturating_sub(Duration::from_millis(self.last.load(Ordering::Relaxed)))
    }

    /// `f`, unless it waits [`FILE_IDLE_TIMEOUT`] while the connection moves nothing.
    async fn moving<T, E: ToString>(
        &self,
        f: impl std::future::Future<Output = Result<T, E>>,
    ) -> Result<T, String> {
        tokio::pin!(f);
        let since = Instant::now();
        loop {
            let quiet = since.elapsed().min(self.quiet_for());
            let left = FILE_IDLE_TIMEOUT.saturating_sub(quiet);
            if left.is_zero() {
                return Err("stalled".into());
            }
            if let Ok(r) = tokio::time::timeout(left, &mut f).await {
                return r.map_err(|e| e.to_string());
            }
        }
    }

    /// Writes `bytes` while the connection keeps moving.
    async fn write(&self, send: &mut SendStream, mut bytes: &[u8]) -> Result<(), String> {
        while !bytes.is_empty() {
            let n = self.moving(send.write(bytes)).await?;
            self.beat();
            bytes = &bytes[n..];
        }
        Ok(())
    }
}

/// What the core serves on `hop/file/1`. Called off the network threads (it may read disk).
pub trait FileSource: Send + Sync {
    /// `part` of `offer` for `who`: its bytes, or why not.
    fn serve(
        &self,
        who: &PublicKey,
        offer: &[u8; 32],
        part: FilePart,
    ) -> Result<Vec<u8>, FileResponse>;

    /// The answer to `part` of `offer` (`bytes` on the wire) reached `who`: their QUIC stack
    /// acknowledged all of it. This, not `serve`, is what a sender counts as sent.
    fn delivered(&self, who: &PublicKey, offer: &[u8; 32], part: FilePart, bytes: usize);
}

#[derive(Default)]
pub(crate) struct Files {
    pub source: std::sync::Mutex<Option<Arc<dyn FileSource>>>,
    inflight: AtomicUsize,
}

struct Slot<'a>(&'a AtomicUsize);

impl Drop for Slot<'_> {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::Relaxed);
    }
}

async fn read_header(recv: &mut RecvStream) -> Result<Vec<u8>, String> {
    let mut len = [0u8; 4];
    recv.read_exact(&mut len).await.map_err(|e| e.to_string())?;
    let len = u32::from_be_bytes(len) as usize;
    if len > MAX_HEADER {
        return Err("file header too large".into());
    }
    let mut buf = vec![0u8; len];
    recv.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
    Ok(buf)
}

impl Shared {
    /// Serves requests on an accepted `hop/file/1` connection until the peer closes it.
    pub(crate) async fn handle_file_conn(self: Arc<Self>, conn: Connection) {
        let remote = PublicKey(*conn.remote_id().as_bytes());
        let Some(source) = self
            .files
            .source
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
        else {
            conn.close(3u32.into(), b"no files");
            return;
        };
        let pulse = Pulse::new();
        loop {
            let streams = tokio::select! {
                s = conn.accept_bi() => s,
                _ = self.cancel.cancelled() => break,
            };
            let Ok((mut send, mut recv)) = streams else {
                break;
            };
            pulse.beat();
            let me = self.clone();
            let source = source.clone();
            let pulse = pulse.clone();
            tokio::spawn(async move {
                let answer = async {
                    let body = pulse.moving(read_header(&mut recv)).await?;
                    pulse.beat();
                    let req = FileRequest::decode(&body).map_err(|e| e.to_string())?;
                    let inflight = &me.files.inflight;
                    let busy = inflight.fetch_add(1, Ordering::Relaxed) >= MAX_INFLIGHT;
                    let _slot = Slot(inflight);
                    let reply = if busy {
                        Err(FileResponse::Busy)
                    } else {
                        let src = source.clone();
                        let read = tokio::task::spawn_blocking(move || {
                            src.serve(&remote, &req.offer, req.part)
                        });
                        pulse
                            .moving(read)
                            .await
                            .unwrap_or(Err(FileResponse::Unavailable))
                    };
                    let (head, bytes) = match reply {
                        Ok(bytes) => (
                            FileResponse::Ok {
                                len: bytes.len() as u32,
                            },
                            bytes,
                        ),
                        Err(no) => (no, Vec::new()),
                    };
                    let head = head.encode().map_err(|e| e.to_string())?;
                    pulse.write(&mut send, &head).await?;
                    pulse.write(&mut send, &bytes).await?;
                    // The rest goes out after us: a finished stream is delivered, not dropped.
                    send.finish().map_err(|e| e.to_string())?;
                    Ok::<_, String>((req, bytes.len()))
                };
                let (req, len) = match answer.await {
                    Ok(sent) => sent,
                    Err(e) => {
                        tracing::debug!(peer = ?remote, "file request failed: {e}");
                        return;
                    }
                };
                // Delivered once acknowledged; a dead path ends the connection, and this with it.
                let acked = tokio::select! {
                    s = send.stopped() => matches!(s, Ok(None)),
                    _ = me.cancel.cancelled() => false,
                };
                if acked && len > 0 {
                    pulse.beat();
                    source.delivered(&remote, &req.offer, req.part, len);
                }
            });
        }
    }
}

/// Why a fetch failed.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum FileFetchError {
    /// The sender refused (not mine, or no such offer).
    Refused,
    /// The sender paused, cancelled or is busy: try again later.
    Unavailable,
    /// The connection or the stream failed (a drop): try again.
    Network(String),
    /// The bytes arrived but don't decode (set by the caller, e.g. a bad compressed chunk).
    Corrupt(String),
}

/// A `hop/file/1` connection to a sender.
#[derive(Clone)]
pub struct FileConn {
    conn: Connection,
    pulse: Arc<Pulse>,
}

impl FileConn {
    /// One part of an offer, at most `max_len` bytes. `moved` hears how many bytes of the
    /// answer arrived, as they arrive.
    pub async fn fetch(
        &self,
        offer: [u8; 32],
        part: FilePart,
        max_len: usize,
        mut moved: impl FnMut(usize),
    ) -> Result<Vec<u8>, FileFetchError> {
        let net = FileFetchError::Network;
        let pulse = &self.pulse;
        let (mut send, mut recv) = pulse.moving(self.conn.open_bi()).await.map_err(net)?;
        let wire = FileRequest { offer, part }
            .encode()
            .map_err(|e| net(e.to_string()))?;
        pulse.write(&mut send, &wire).await.map_err(net)?;
        send.finish().map_err(|e| net(e.to_string()))?;
        let head = pulse.moving(read_header(&mut recv)).await.map_err(net)?;
        pulse.beat();
        match FileResponse::decode(&head).map_err(|e| net(e.to_string()))? {
            FileResponse::Ok { len } => {
                let len = len as usize;
                if len > max_len || len > MAX_CHUNK as usize * 2 {
                    return Err(net("answer longer than asked".into()));
                }
                let mut buf = vec![0u8; len];
                let (mut got, mut unreported, mut reported) = (0, 0, Instant::now());
                while got < len {
                    let Some(n) = pulse
                        .moving(recv.read(&mut buf[got..]))
                        .await
                        .map_err(net)?
                    else {
                        return Err(net("the answer ended early".into()));
                    };
                    pulse.beat();
                    got += n;
                    unreported += n;
                    if unreported >= REPORT_BYTES || reported.elapsed() >= REPORT_GAP || got == len
                    {
                        moved(unreported);
                        unreported = 0;
                        reported = Instant::now();
                    }
                }
                Ok(buf)
            }
            FileResponse::Refused => Err(FileFetchError::Refused),
            FileResponse::Unavailable | FileResponse::Busy => Err(FileFetchError::Unavailable),
        }
    }

    /// True while the connection runs over a direct path (not through a relay).
    pub fn is_direct(&self) -> bool {
        let paths = self.conn.paths();
        let mut direct = false;
        for p in paths.iter() {
            if p.is_selected() {
                direct = p.is_ip();
            }
        }
        direct
    }

    pub fn is_closed(&self) -> bool {
        self.conn.close_reason().is_some()
    }

    pub fn close(&self) {
        self.conn.close(0u32.into(), b"done");
    }
}

impl crate::NetHandle {
    /// Dials `peer` directly for files (iroh falls back to its relay for the packets when there
    /// is no direct path; they stay end-to-end encrypted).
    pub async fn file_connect(&self, peer: PublicKey) -> Result<FileConn, FileFetchError> {
        let id = iroh::PublicKey::from_bytes(peer.as_bytes())
            .map_err(|e| FileFetchError::Network(e.to_string()))?;
        let dial = self.0.endpoint.connect(EndpointAddr::new(id), ALPN);
        match tokio::time::timeout(FILE_DIAL_TIMEOUT, dial).await {
            Ok(Ok(conn)) => Ok(FileConn {
                conn,
                pulse: Pulse::new(),
            }),
            Ok(Err(e)) => Err(FileFetchError::Network(e.to_string())),
            Err(_) => Err(FileFetchError::Network("couldn't reach them".into())),
        }
    }
}

impl crate::Net {
    /// Installs what `hop/file/1` serves (the core's offers).
    pub fn set_file_source(&self, source: Option<Arc<dyn FileSource>>) {
        *self
            .shared
            .files
            .source
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = source;
    }
}
