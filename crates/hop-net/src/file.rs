//! money lane (#94): `hop/file/1`, direct file transfer between friends (see
//! `hop_proto::file`). This module only moves bytes: which offers exist, who may fetch them and
//! where the bytes live is the [`FileSource`] the core installs. A peer the source refuses (a
//! pub, a stranger) gets [`FileResponse::Refused`] and nothing else.

use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

use hop_proto::PublicKey;
use hop_proto::file::{ALPN, FilePart, FileRequest, FileResponse, MAX_CHUNK, MAX_HEADER};
use iroh::EndpointAddr;
use iroh::endpoint::{Connection, RecvStream};

use crate::shared::Shared;

/// Each request (ask and answer, one chunk) is given this long.
pub const FILE_TIMEOUT: Duration = Duration::from_secs(60);
/// Dialing the sender is given this long.
pub const FILE_DIAL_TIMEOUT: Duration = Duration::from_secs(25);
/// Requests served at once (all peers); more are told to wait.
const MAX_INFLIGHT: usize = 8;

/// What the core serves on `hop/file/1`. Called off the network threads (it may read disk).
pub trait FileSource: Send + Sync {
    /// `part` of `offer` for `who`: its bytes, or why not.
    fn serve(
        &self,
        who: &PublicKey,
        offer: &[u8; 32],
        part: FilePart,
    ) -> Result<Vec<u8>, FileResponse>;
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
        loop {
            let streams = tokio::select! {
                s = conn.accept_bi() => s,
                _ = self.cancel.cancelled() => break,
            };
            let Ok((mut send, mut recv)) = streams else {
                break;
            };
            let me = self.clone();
            let source = source.clone();
            tokio::spawn(async move {
                let answer = async {
                    let body = read_header(&mut recv).await?;
                    let req = FileRequest::decode(&body).map_err(|e| e.to_string())?;
                    let inflight = &me.files.inflight;
                    let busy = inflight.fetch_add(1, Ordering::Relaxed) >= MAX_INFLIGHT;
                    let _slot = Slot(inflight);
                    let reply = if busy {
                        Err(FileResponse::Busy)
                    } else {
                        let src = source.clone();
                        tokio::task::spawn_blocking(move || {
                            src.serve(&remote, &req.offer, req.part)
                        })
                        .await
                        .unwrap_or(Err(FileResponse::Unavailable))
                    };
                    match reply {
                        Ok(bytes) => {
                            let head = FileResponse::Ok {
                                len: bytes.len() as u32,
                            }
                            .encode()
                            .map_err(|e| e.to_string())?;
                            send.write_all(&head).await.map_err(|e| e.to_string())?;
                            send.write_all(&bytes).await.map_err(|e| e.to_string())?;
                        }
                        Err(no) => {
                            let head = no.encode().map_err(|e| e.to_string())?;
                            send.write_all(&head).await.map_err(|e| e.to_string())?;
                        }
                    }
                    send.finish().map_err(|e| e.to_string())?;
                    let _ = send.stopped().await;
                    Ok::<(), String>(())
                };
                if let Ok(Err(e)) = tokio::time::timeout(FILE_TIMEOUT, answer).await {
                    tracing::debug!(peer = ?remote, "file request failed: {e}");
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
}

impl FileConn {
    /// One part of an offer, at most `max_len` bytes.
    pub async fn fetch(
        &self,
        offer: [u8; 32],
        part: FilePart,
        max_len: usize,
    ) -> Result<Vec<u8>, FileFetchError> {
        let net = |e: String| FileFetchError::Network(e);
        let run = async {
            let (mut send, mut recv) = self.conn.open_bi().await.map_err(|e| net(e.to_string()))?;
            let wire = FileRequest { offer, part }
                .encode()
                .map_err(|e| net(e.to_string()))?;
            send.write_all(&wire)
                .await
                .map_err(|e| net(e.to_string()))?;
            send.finish().map_err(|e| net(e.to_string()))?;
            let head = read_header(&mut recv).await.map_err(net)?;
            match FileResponse::decode(&head).map_err(|e| net(e.to_string()))? {
                FileResponse::Ok { len } => {
                    let len = len as usize;
                    if len > max_len || len > MAX_CHUNK as usize * 2 {
                        return Err(net("answer longer than asked".into()));
                    }
                    let mut buf = vec![0u8; len];
                    recv.read_exact(&mut buf)
                        .await
                        .map_err(|e| net(e.to_string()))?;
                    Ok(buf)
                }
                FileResponse::Refused => Err(FileFetchError::Refused),
                FileResponse::Unavailable | FileResponse::Busy => Err(FileFetchError::Unavailable),
            }
        };
        tokio::time::timeout(FILE_TIMEOUT, run)
            .await
            .unwrap_or_else(|_| Err(net("timed out".into())))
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
            Ok(Ok(conn)) => Ok(FileConn { conn }),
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
