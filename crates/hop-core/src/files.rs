//! money lane (#94): send any file to a friend, phone to phone, never through a pub.
//!
//! The offer is a card in our private chat (app record kind [`OFFER_KIND`], JSON below), so it
//! is sealed and synced like any message (a pub only ever relays the encrypted record). The
//! bytes go only over `hop/file/1` (`hop_proto::file`), straight from the sender's phone to the
//! receiver's: the sender answers nobody but the offer's recipient. Answers (accepted, declined,
//! done, cancelled) are [`ANSWER_KIND`] records on the card.
//!
//! The receiver pulls verified chunks (BLAKE3 per chunk, against a manifest whose own hash is in
//! the offer; then the whole file against the offer's root hash), writes each where it belongs
//! in the destination the app chose, and remembers which chunks it has in
//! `<data>/files/in/<id>.json`, so a drop or an app restart only costs the chunks in flight.
//!
//! The app hands files over as file descriptors (Android's content URIs) or, on desktop and in
//! tests, as paths. Descriptors don't survive a restart: the app opens the same URI again and
//! calls `file_reopen`.

use std::collections::{HashMap, VecDeque};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, Weak};
use std::time::{Duration, Instant};

use hop_net::{FileFetchError, FileSource};
use hop_proto::PublicKey;
use hop_proto::file::{
    CAP_ZSTD, CHUNK_RAW, CHUNK_ZSTD, FileOffer, FilePart, FileResponse, HEAD_BYTES, chunk_count,
    chunk_ok, chunk_size_for, max_len,
};
use hop_store::ChatKey;
use serde_json::{Value, json};
use tokio::task::JoinHandle;

use crate::node::{HopNode, Inner, lock};
use crate::types::{HopError, HopEvent};
use crate::views::hex;

/// The offer card's kind (money lane block, 60-69).
pub const OFFER_KIND: u8 = 62;
/// An answer on an offer card: `{"a":"accept"|"decline"|"done"|"cancel"}`.
pub const ANSWER_KIND: u8 = 72;
/// Most chunks asked for at once.
const PARALLEL: usize = 4;
/// Chunks asked for at once are what the path moves in this long (at least one).
const WINDOW: Duration = Duration::from_secs(30);
/// How often a download looks at its speed to ask for more at once.
const WINDOW_TICK: Duration = Duration::from_millis(250);
/// Progress events at most this often per transfer.
const EVENT_GAP: Duration = Duration::from_millis(250);

/// A transfer as the app shows it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FileTransferView {
    /// The offer id (hex).
    pub id: String,
    /// The other person's feed id (the private chat).
    pub chat: String,
    /// The offer card's message id.
    pub card: String,
    pub incoming: bool,
    pub name: String,
    pub size: u64,
    pub mime: String,
    /// Bytes received (incoming) or served (outgoing, approximate).
    pub done: u64,
    pub bytes_per_sec: u64,
    /// "offered", "waiting" (connecting), "receiving", "sending", "paused", "done",
    /// "cancelled", "declined", "failed", "needs_file" (open the file again after a restart).
    pub state: String,
    /// Over a direct path (`Some(true)`), through a relay (`Some(false)`), or not connected.
    pub direct: Option<bool>,
    pub error: Option<String>,
    /// Bytes that crossed the network for `done` (less when compressed).
    pub wire: u64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum State {
    Offered,
    Waiting,
    Active,
    Paused,
    Done,
    Cancelled,
    Declined,
    Failed,
}

impl State {
    fn name(self, incoming: bool) -> &'static str {
        match self {
            State::Offered => "offered",
            State::Waiting => "waiting",
            State::Active if incoming => "receiving",
            State::Active => "sending",
            State::Paused => "paused",
            State::Done => "done",
            State::Cancelled => "cancelled",
            State::Declined => "declined",
            State::Failed => "failed",
        }
    }
    fn parse(s: &str) -> State {
        match s {
            "offered" => State::Offered,
            "waiting" | "receiving" | "sending" => State::Waiting,
            "paused" => State::Paused,
            "done" => State::Done,
            "cancelled" => State::Cancelled,
            "declined" => State::Declined,
            _ => State::Failed,
        }
    }
    fn finished(self) -> bool {
        matches!(
            self,
            State::Done | State::Cancelled | State::Declined | State::Failed
        )
    }
}

/// Bytes per second over about the last 5 s, and since the piece before the last when pieces
/// come further apart (a sender hears of whole chunks, seconds apart on a slow path). A burst
/// after a quiet spell is spread over the quiet spell.
#[derive(Default)]
struct Rate {
    since: Option<Instant>,
    samples: VecDeque<(Instant, u64)>,
}

impl Rate {
    const SPAN: Duration = Duration::from_secs(5);
    /// Nothing for this long: 0.
    const QUIET: Duration = Duration::from_secs(30);

    fn add(&mut self, n: u64) {
        self.add_at(Instant::now(), n);
    }

    fn add_at(&mut self, now: Instant, n: u64) {
        self.since.get_or_insert(now);
        self.samples.push_back((now, n));
        // Kept: the pieces of the last 5 s, the one before them, and the last two.
        while self.samples.len() > 2 && now.duration_since(self.samples[1].0) >= Self::SPAN {
            self.samples.pop_front();
        }
    }

    fn per_sec(&self) -> u64 {
        self.per_sec_at(Instant::now())
    }

    fn per_sec_at(&self, now: Instant) -> u64 {
        let (Some(since), Some((last, _))) = (self.since, self.samples.back()) else {
            return 0;
        };
        if now.duration_since(*last) > Self::QUIET {
            return 0;
        }
        // A piece's bytes were on their way since the piece before it, so the pieces counted
        // are those after `from`, over the time since `from`.
        let older = self
            .samples
            .iter()
            .rev()
            .find(|(t, _)| now.duration_since(*t) >= Self::SPAN)
            .map(|(t, _)| *t);
        let before_last = self.samples.iter().rev().nth(1).map(|(t, _)| *t);
        let from = older.unwrap_or(since).min(before_last.unwrap_or(since));
        let bytes: u64 = self
            .samples
            .iter()
            .filter(|(t, _)| *t > from)
            .map(|(_, n)| n)
            .sum();
        (bytes as f64 / now.duration_since(from).as_secs_f64().max(1.0)) as u64
    }
}

struct Transfer {
    offer: FileOffer,
    peer: PublicKey,
    card: String,
    incoming: bool,
    state: State,
    file: Option<Arc<Mutex<File>>>,
    manifest: Option<Arc<Vec<u8>>>,
    /// Incoming: chunks verified and written.
    have: Vec<bool>,
    done: u64,
    /// Incoming: bytes of chunks still on their way (shown as progress; dropped with an
    /// attempt that fails).
    arriving: u64,
    rate: Rate,
    direct: Option<bool>,
    error: Option<String>,
    task: Option<JoinHandle<()>>,
    last_event: Option<Instant>,
    /// Was running when the app stopped: resumes as soon as the app hands its file over.
    interrupted: bool,
    /// Outgoing: the file is worth compressing on the wire (decided once, from its type and a
    /// sample).
    compress: bool,
    /// Bytes over the network so far (see `FileTransferView::wire`).
    wire: u64,
}

impl Transfer {
    fn view(&self) -> FileTransferView {
        // Not finished, but its file went with an app restart.
        let needs_file = self.file.is_none() && !self.state.finished();
        FileTransferView {
            id: hex(&self.offer.id),
            chat: self.peer.to_feed_id(),
            card: self.card.clone(),
            incoming: self.incoming,
            name: self.offer.name.clone(),
            size: self.offer.size,
            mime: self.offer.mime.clone(),
            done: (self.done + self.arriving).min(self.offer.size),
            bytes_per_sec: if self.state == State::Active {
                self.rate.per_sec()
            } else {
                0
            },
            state: if needs_file {
                "needs_file".into()
            } else {
                self.state.name(self.incoming).into()
            },
            direct: if self.state == State::Active || self.state == State::Waiting {
                self.direct
            } else {
                None
            },
            error: self.error.clone(),
            wire: self.wire,
        }
    }

    fn save(&self, dir: &Path) {
        let side = if self.incoming { "in" } else { "out" };
        let have: String = self
            .have
            .iter()
            .map(|h| if *h { '1' } else { '0' })
            .collect();
        let v = json!({
            "offer": offer_json(&self.offer),
            "peer": self.peer.to_feed_id(),
            "card": self.card,
            "state": self.state.name(self.incoming),
            "have": have,
            "error": self.error,
            "z": self.compress,
            "w": self.wire,
        });
        let path = dir.join(side).join(format!("{}.json", hex(&self.offer.id)));
        let tmp = path.with_extension("tmp");
        let ok = std::fs::create_dir_all(dir.join(side)).is_ok()
            && std::fs::write(&tmp, v.to_string()).is_ok()
            && std::fs::rename(&tmp, &path).is_ok();
        if !ok {
            tracing::warn!("couldn't save a file transfer's state");
        }
        if let Some(m) = &self.manifest {
            let mp = dir
                .join(side)
                .join(format!("{}.manifest", hex(&self.offer.id)));
            if !mp.exists() {
                let _ = std::fs::write(mp, m.as_slice());
            }
        }
    }
}

/// The offer's JSON (the card's data).
pub fn offer_json(o: &FileOffer) -> Value {
    json!({
        "v": 1, "id": hex(&o.id), "n": o.name, "s": o.size, "m": o.mime, "k": o.chunk,
        "h": hex(&o.manifest), "r": hex(&o.root), "hh": hex(&o.head),
    })
}

fn unhex32(s: &str) -> Option<[u8; 32]> {
    if s.len() != 64 {
        return None;
    }
    let mut out = [0u8; 32];
    for (i, b) in out.iter_mut().enumerate() {
        *b = u8::from_str_radix(s.get(i * 2..i * 2 + 2)?, 16).ok()?;
    }
    Some(out)
}

/// Reads an offer from its JSON; checks every field.
pub fn parse_offer(v: &Value) -> Option<FileOffer> {
    if v.get("v")?.as_u64()? != 1 {
        return None;
    }
    let o = FileOffer {
        id: unhex32(v.get("id")?.as_str()?)?,
        name: v.get("n")?.as_str()?.to_string(),
        size: v.get("s")?.as_u64()?,
        mime: v.get("m")?.as_str()?.to_string(),
        chunk: u32::try_from(v.get("k")?.as_u64()?).ok()?,
        manifest: unhex32(v.get("h")?.as_str()?)?,
        root: unhex32(v.get("r")?.as_str()?)?,
        head: unhex32(v.get("hh")?.as_str()?)?,
    };
    o.validate().ok()?;
    Some(o)
}

/// Every transfer on this phone, in and out.
pub(crate) struct Files {
    dir: PathBuf,
    all: Mutex<HashMap<[u8; 32], Transfer>>,
    node: Mutex<Weak<Inner>>,
    /// Tests: answer like a sender from before compression (no `Caps`, no `ChunkZ`).
    legacy: std::sync::atomic::AtomicBool,
}

impl Files {
    pub(crate) fn open(dir: PathBuf) -> Arc<Files> {
        let mut all = HashMap::new();
        for (side, incoming) in [("in", true), ("out", false)] {
            let Ok(rd) = std::fs::read_dir(dir.join(side)) else {
                continue;
            };
            for e in rd.flatten() {
                let p = e.path();
                if p.extension().and_then(|x| x.to_str()) != Some("json") {
                    continue;
                }
                let Some(v) = std::fs::read(&p)
                    .ok()
                    .and_then(|b| serde_json::from_slice::<Value>(&b).ok())
                else {
                    continue;
                };
                let Some(offer) = v.get("offer").and_then(parse_offer) else {
                    continue;
                };
                let Some(peer) = v
                    .get("peer")
                    .and_then(|x| x.as_str())
                    .and_then(|s| PublicKey::parse(s).ok())
                else {
                    continue;
                };
                let n = chunk_count(offer.size, offer.chunk) as usize;
                let mut have: Vec<bool> = v
                    .get("have")
                    .and_then(|x| x.as_str())
                    .unwrap_or("")
                    .chars()
                    .map(|c| c == '1')
                    .collect();
                have.resize(n, false);
                let manifest = std::fs::read(p.with_extension("manifest"))
                    .ok()
                    .filter(|m| {
                        blake3::hash(m).as_bytes() == &offer.manifest
                            && m.len() == offer.manifest_len()
                    })
                    .map(Arc::new);
                if manifest.is_none() {
                    have.iter_mut().for_each(|h| *h = false);
                }
                let state = State::parse(v.get("state").and_then(|x| x.as_str()).unwrap_or(""));
                let done = done_bytes(&offer, &have);
                let t = Transfer {
                    peer,
                    card: v
                        .get("card")
                        .and_then(|x| x.as_str())
                        .unwrap_or("")
                        .to_string(),
                    incoming,
                    // A transfer that was running waits for the app to hand the file over again.
                    state: match state {
                        State::Waiting if incoming => State::Paused,
                        State::Waiting => State::Offered,
                        s => s,
                    },
                    file: None,
                    manifest,
                    have,
                    done: if incoming { done } else { 0 },
                    arriving: 0,
                    rate: Rate::default(),
                    direct: None,
                    error: v.get("error").and_then(|x| x.as_str()).map(String::from),
                    task: None,
                    last_event: None,
                    interrupted: incoming && state == State::Waiting,
                    compress: v.get("z").and_then(|x| x.as_bool()).unwrap_or(false),
                    wire: v.get("w").and_then(|x| x.as_u64()).unwrap_or(0),
                    offer,
                };
                all.insert(t.offer.id, t);
            }
        }
        Arc::new(Files {
            dir,
            all: Mutex::new(all),
            node: Mutex::new(Weak::new()),
            legacy: Default::default(),
        })
    }

    pub(crate) fn attach(&self, inner: &Arc<Inner>) {
        *lock(&self.node) = Arc::downgrade(inner);
    }

    fn node(&self) -> Option<HopNode> {
        lock(&self.node).upgrade().map(|inner| HopNode { inner })
    }

    fn event(&self, id: &[u8; 32], force: bool) {
        let send = {
            let mut all = lock(&self.all);
            match all.get_mut(id) {
                Some(t) if force || t.last_event.is_none_or(|l| l.elapsed() >= EVENT_GAP) => {
                    t.last_event = Some(Instant::now());
                    true
                }
                _ => false,
            }
        };
        if send && let Some(n) = self.node() {
            n.emit(vec![HopEvent::FileTransfer { id: hex(id) }]);
        }
    }

    /// `n` more bytes of a chunk arrived (counted in the speed as they come).
    fn arriving(&self, id: &[u8; 32], n: usize) {
        if let Some(t) = lock(&self.all).get_mut(id) {
            t.arriving += n as u64;
            t.rate.add(n as u64);
        }
        self.event(id, false);
    }

    fn save(&self, id: &[u8; 32]) {
        if let Some(t) = lock(&self.all).get(id) {
            t.save(&self.dir);
        }
    }

    /// The node is stopping: stop every download and write down exactly how far each got (the
    /// running saves are throttled), so a restart resumes from here.
    pub(crate) fn halt(&self) {
        let mut all = lock(&self.all);
        for t in all.values_mut() {
            if let Some(task) = t.task.take() {
                task.abort();
            }
            t.save(&self.dir);
        }
    }
}

fn done_bytes(o: &FileOffer, have: &[bool]) -> u64 {
    have.iter()
        .enumerate()
        .filter(|(_, h)| **h)
        .filter_map(|(i, _)| o.chunk_range(i as u64).map(|(a, b)| b - a))
        .sum()
}

fn read_at(f: &Mutex<File>, at: u64, len: usize) -> std::io::Result<Vec<u8>> {
    let mut f = lock(f);
    f.seek(SeekFrom::Start(at))?;
    let mut buf = vec![0u8; len];
    f.read_exact(&mut buf)?;
    Ok(buf)
}

fn write_at(f: &Mutex<File>, at: u64, bytes: &[u8]) -> std::io::Result<()> {
    let mut f = lock(f);
    f.seek(SeekFrom::Start(at))?;
    f.write_all(bytes)
}

// ---- compression on the wire ----

/// How much of a file is tried before deciding whether it compresses.
const SAMPLE_BYTES: usize = 256 * 1024;
/// zstd level: fast on phones, most of the gain.
const ZSTD_LEVEL: i32 = 3;

/// Formats that are compressed already (by name): sending them through zstd only costs time.
const PACKED_EXTENSIONS: &[&str] = &[
    "jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif", "mp4", "m4v", "mkv", "mov",
    "webm", "3gp", "mp3", "aac", "m4a", "ogg", "opus", "oga", "flac", "zip", "7z", "rar", "gz",
    "tgz", "xz", "zst", "br", "bz2", "apk", "apks", "aab", "jar", "ipa", "pdf", "docx", "xlsx",
    "pptx", "odt", "ods", "odp", "epub", "dmg",
];

/// Starts of compressed formats (magic bytes), for files whose name says nothing.
fn looks_packed(head: &[u8]) -> bool {
    const MAGIC: &[&[u8]] = &[
        b"\xFF\xD8\xFF",     // jpeg
        b"\x89PNG",          // png
        b"GIF8",             // gif
        b"PK\x03\x04",       // zip and everything zip-based
        b"7z\xBC\xAF",       // 7z
        b"Rar!",             // rar
        b"\x1F\x8B",         // gzip
        b"\xFD7zXZ",         // xz
        b"\x28\xB5\x2F\xFD", // zstd
        b"BZh",              // bzip2
        b"%PDF",             // pdf
        b"OggS",             // ogg
        b"fLaC",             // flac
        b"ID3",              // mp3
        b"\x1A\x45\xDF\xA3", // matroska / webm
    ];
    MAGIC.iter().any(|m| head.starts_with(m))
        || head.get(4..8) == Some(b"ftyp") // mp4, mov, heic
        || (head.starts_with(b"RIFF") && head.get(8..12) == Some(b"WEBP"))
}

/// Does sending this file compressed pay off? Packed formats never; text and other known
/// compressible kinds always; anything else if zstd saves at least 10% of `sample`.
pub(crate) fn worth_compressing(name: &str, mime: &str, sample: &[u8]) -> bool {
    let ext = name
        .rsplit_once('.')
        .map(|(_, e)| e.to_ascii_lowercase())
        .unwrap_or_default();
    let mime = mime.to_ascii_lowercase();
    let wav = mime == "audio/wav" || mime == "audio/x-wav";
    if PACKED_EXTENSIONS.contains(&ext.as_str())
        || looks_packed(sample)
        || [
            "image/jpeg",
            "image/png",
            "image/webp",
            "image/heic",
            "image/gif",
        ]
        .iter()
        .any(|m| mime.starts_with(m))
        || mime.starts_with("video/")
        || (mime.starts_with("audio/") && !wav)
        || mime.contains("zip")
        || mime == "application/pdf"
    {
        return false;
    }
    if sample.len() < 512 {
        return false; // too small to matter
    }
    let known = mime.starts_with("text/")
        || ["json", "xml", "svg", "sql", "x-tar"]
            .iter()
            .any(|m| mime.contains(m))
        || mime == "image/bmp"
        || mime == "image/tiff"
        || wav;
    if known {
        return true;
    }
    match zstd::bulk::compress(sample, ZSTD_LEVEL) {
        Ok(z) => (z.len() as f64) < sample.len() as f64 * 0.9,
        Err(_) => false,
    }
}

/// A `ChunkZ` payload for `raw`: zstd when asked and smaller, otherwise the bytes as they are.
pub(crate) fn encode_chunk(raw: &[u8], compress: bool) -> Vec<u8> {
    if compress
        && let Ok(z) = zstd::bulk::compress(raw, ZSTD_LEVEL)
        && z.len() < raw.len()
    {
        let mut out = Vec::with_capacity(z.len() + 1);
        out.push(CHUNK_ZSTD);
        out.extend_from_slice(&z);
        return out;
    }
    let mut out = Vec::with_capacity(raw.len() + 1);
    out.push(CHUNK_RAW);
    out.extend_from_slice(raw);
    out
}

/// The chunk in a `ChunkZ` payload, which must come to exactly `len` bytes. A frame that would
/// decode to more (a decompression bomb) is refused without writing past `len`.
pub(crate) fn decode_chunk(payload: &[u8], len: usize) -> Result<Vec<u8>, &'static str> {
    let (flag, body) = payload.split_first().ok_or("empty chunk")?;
    let out = match *flag {
        CHUNK_RAW => body.to_vec(),
        CHUNK_ZSTD => zstd::bulk::decompress(body, len).map_err(|_| "a chunk didn't decompress")?,
        _ => return Err("unknown chunk encoding"),
    };
    if out.len() != len {
        return Err("a chunk had the wrong length");
    }
    Ok(out)
}

/// Hashes a file for an offer: (manifest, root, head).
fn hash_file(
    f: &mut File,
    size: u64,
    chunk: u32,
) -> std::io::Result<(Vec<u8>, [u8; 32], [u8; 32])> {
    f.seek(SeekFrom::Start(0))?;
    let mut root = blake3::Hasher::new();
    let mut manifest = Vec::with_capacity(chunk_count(size, chunk) as usize * 32);
    let mut head = Vec::new();
    let mut buf = vec![0u8; chunk as usize];
    let mut left = size;
    loop {
        let n = left.min(chunk as u64) as usize;
        f.read_exact(&mut buf[..n])?;
        root.update(&buf[..n]);
        manifest.extend_from_slice(blake3::hash(&buf[..n]).as_bytes());
        if head.len() < HEAD_BYTES {
            let want = (HEAD_BYTES - head.len()).min(n);
            head.extend_from_slice(&buf[..want]);
        }
        left -= n as u64;
        if left == 0 {
            break;
        }
    }
    Ok((
        manifest,
        *root.finalize().as_bytes(),
        *blake3::hash(&head).as_bytes(),
    ))
}

/// Checks a finished file: its root hash and its head.
fn verify_file(f: &Mutex<File>, o: &FileOffer) -> std::io::Result<bool> {
    let mut f = lock(f);
    f.seek(SeekFrom::Start(0))?;
    let mut root = blake3::Hasher::new();
    let mut buf = vec![0u8; 1 << 20];
    let mut left = o.size;
    let mut head = Vec::new();
    while left > 0 {
        let n = left.min(buf.len() as u64) as usize;
        f.read_exact(&mut buf[..n])?;
        root.update(&buf[..n]);
        if head.len() < HEAD_BYTES {
            let want = (HEAD_BYTES - head.len()).min(n);
            head.extend_from_slice(&buf[..want]);
        }
        left -= n as u64;
    }
    Ok(root.finalize().as_bytes() == &o.root && blake3::hash(&head).as_bytes() == &o.head)
}

impl FileSource for Files {
    fn serve(
        &self,
        who: &PublicKey,
        offer: &[u8; 32],
        part: FilePart,
    ) -> Result<Vec<u8>, FileResponse> {
        let legacy = self.legacy.load(std::sync::atomic::Ordering::Relaxed);
        if legacy && matches!(part, FilePart::Caps | FilePart::ChunkZ(_)) {
            // Like a sender from before compression: it can't read these requests.
            return Err(FileResponse::Refused);
        }
        let (file, manifest, o, compress) = {
            let all = lock(&self.all);
            let t = all
                .get(offer)
                .filter(|t| !t.incoming && t.peer == *who)
                .ok_or(FileResponse::Refused)?;
            if t.state.finished() && t.state != State::Done || t.state == State::Paused {
                return Err(FileResponse::Unavailable);
            }
            (
                t.file.clone().ok_or(FileResponse::Unavailable)?,
                t.manifest.clone().ok_or(FileResponse::Unavailable)?,
                t.offer.clone(),
                t.compress,
            )
        };
        let bytes = match part {
            FilePart::Caps => return Ok(vec![CAP_ZSTD]),
            FilePart::Manifest => return Ok(manifest.to_vec()),
            FilePart::Head => {
                read_at(&file, 0, o.head_len()).map_err(|_| FileResponse::Unavailable)?
            }
            FilePart::Chunk(i) | FilePart::ChunkZ(i) => {
                let (a, b) = o.chunk_range(i as u64).ok_or(FileResponse::Refused)?;
                let bytes =
                    read_at(&file, a, (b - a) as usize).map_err(|_| FileResponse::Unavailable)?;
                if !chunk_ok(&manifest, i as u64, &bytes) {
                    // The file changed since it was offered: stop rather than send something else.
                    if let Some(t) = lock(&self.all).get_mut(offer) {
                        t.state = State::Failed;
                        t.error = Some("The file changed after it was offered".into());
                    }
                    self.save(offer);
                    self.event(offer, true);
                    return Err(FileResponse::Unavailable);
                }
                let bytes = if matches!(part, FilePart::ChunkZ(_)) {
                    encode_chunk(&bytes, compress)
                } else {
                    bytes
                };
                if let Some(t) = lock(&self.all).get_mut(offer)
                    && (t.state == State::Offered || t.state == State::Waiting)
                {
                    t.state = State::Active;
                }
                self.event(offer, false);
                bytes
            }
        };
        Ok(bytes)
    }

    fn delivered(&self, who: &PublicKey, offer: &[u8; 32], part: FilePart, bytes: usize) {
        let (FilePart::Chunk(i) | FilePart::ChunkZ(i)) = part else {
            return;
        };
        {
            let mut all = lock(&self.all);
            let Some(t) = all.get_mut(offer).filter(|t| !t.incoming && t.peer == *who) else {
                return;
            };
            let Some((a, b)) = t.offer.chunk_range(i as u64) else {
                return;
            };
            t.done += b - a;
            t.wire += bytes as u64;
            t.rate.add(b - a);
        }
        self.event(offer, false);
    }
}

#[cfg(unix)]
fn file_from_fd(fd: i32) -> Result<File, HopError> {
    use std::os::fd::FromRawFd;
    if fd < 0 {
        return Err(HopError::invalid("no file"));
    }
    // SAFETY: the app hands over an open descriptor it detached (ParcelFileDescriptor.detachFd),
    // so this File is its only owner.
    Ok(unsafe { File::from_raw_fd(fd) })
}

#[cfg(not(unix))]
fn file_from_fd(_fd: i32) -> Result<File, HopError> {
    Err(HopError::invalid("file descriptors need a unix system"))
}

impl HopNode {
    fn files(&self) -> &Arc<Files> {
        &self.inner.files
    }

    fn file_reopen_file(&self, id: String, f: File) -> Result<FileTransferView, HopError> {
        let id = unhex32(&id).ok_or(HopError::NotFound)?;
        let resume = {
            let mut all = lock(&self.files().all);
            let t = all.get_mut(&id).ok_or(HopError::NotFound)?;
            t.file = Some(Arc::new(Mutex::new(f)));
            let resume = t.incoming && t.interrupted;
            t.interrupted = false;
            resume
        };
        if resume {
            self.file_start(id);
        }
        self.file_view(&id)
    }

    fn file_peer(&self, chat: &str) -> Result<PublicKey, HopError> {
        let pk = crate::friends::parse_feed_id(chat)?;
        if !self.my_friends()?.contains(&pk) {
            return Err(HopError::invalid("You can only send files to friends"));
        }
        Ok(pk)
    }

    /// Offers `file` to `chat` (a friend): hashes it and posts the offer card.
    pub fn file_offer_file(
        &self,
        chat: String,
        mut file: File,
        name: String,
        mime: String,
    ) -> Result<FileTransferView, HopError> {
        let peer = self.file_peer(&chat)?;
        let size = file.metadata()?.len();
        let chunk = chunk_size_for(size);
        let (manifest, root, head) = hash_file(&mut file, size, chunk)?;
        let name = name.trim().replace(['/', '\\', '\0'], "_");
        let compress = {
            let mut sample = vec![0u8; (size as usize).min(SAMPLE_BYTES)];
            file.seek(SeekFrom::Start(0))?;
            file.read_exact(&mut sample)?;
            worth_compressing(&name, &mime, &sample)
        };
        let mut id = [0u8; 32];
        hop_proto::keys::random_bytes(&mut id);
        let offer = FileOffer {
            id,
            name: if name.is_empty() || name == "." || name == ".." {
                "file".into()
            } else {
                name.chars().take(120).collect()
            },
            size,
            mime: mime.chars().take(100).collect(),
            chunk,
            manifest: *blake3::hash(&manifest).as_bytes(),
            root,
            head,
        };
        offer
            .validate()
            .map_err(|e| HopError::invalid(e.to_string()))?;
        let me = self.my_profile_name();
        let text = format!(
            "📎 {me} wants to send you {} ({})\nUpdate Hop to receive files",
            offer.name,
            human_size(size)
        );
        let card = self.chat_card_send(
            chat,
            OFFER_KIND,
            text,
            offer_json(&offer).to_string().into_bytes(),
        )?;
        let t = Transfer {
            peer,
            card: card.id,
            incoming: false,
            state: State::Offered,
            file: Some(Arc::new(Mutex::new(file))),
            manifest: Some(Arc::new(manifest)),
            have: Vec::new(),
            done: 0,
            arriving: 0,
            rate: Rate::default(),
            direct: None,
            error: None,
            task: None,
            last_event: None,
            interrupted: false,
            compress,
            wire: 0,
            offer: offer.clone(),
        };
        t.save(&self.files().dir);
        let view = t.view();
        lock(&self.files().all).insert(offer.id, t);
        Ok(view)
    }

    fn my_profile_name(&self) -> String {
        self.store()
            .profile(&self.inner.me)
            .ok()
            .and_then(|p| p.display_name)
            .unwrap_or_else(|| hop_proto::names::generated_name(&self.inner.me))
    }

    /// The offer on card `card` in my private chat with `chat`.
    fn offer_on_card(
        &self,
        chat: &str,
    ) -> impl Fn(&str) -> Result<(PublicKey, FileOffer), HopError> + '_ {
        let chat = chat.to_string();
        move |card: &str| {
            let pk = crate::friends::parse_feed_id(&chat)?;
            let id = crate::chat::parse_msg_id(card)?;
            let item = self.chat_item(&ChatKey::Direct(pk), &id)?;
            if item.author != pk {
                return Err(HopError::invalid("that offer isn't theirs"));
            }
            let rec = item
                .apps
                .iter()
                .filter(|a| a.kind == OFFER_KIND && a.author == pk)
                .min_by_key(|a| a.seq)
                .ok_or(HopError::NotFound)?;
            let v: Value = serde_json::from_slice(&rec.data)
                .map_err(|_| HopError::invalid("that offer doesn't read"))?;
            let offer =
                parse_offer(&v).ok_or_else(|| HopError::invalid("that offer doesn't read"))?;
            Ok((pk, offer))
        }
    }

    fn answer(&self, chat: &str, card: &str, what: &str) {
        if let Err(e) = self.chat_app_send(
            chat.to_string(),
            card.to_string(),
            ANSWER_KIND,
            json!({ "a": what }).to_string().into_bytes(),
        ) {
            tracing::debug!("file answer not sent: {e}");
        }
    }

    /// Accepts the offer on `card` from friend `chat`, receiving into `dest` (empty or partly
    /// written by an earlier accept of the same offer).
    pub fn file_accept_file(
        &self,
        chat: String,
        card: String,
        dest: File,
    ) -> Result<FileTransferView, HopError> {
        let peer = self.file_peer(&chat)?;
        let (_, offer) = self.offer_on_card(&chat)(&card)?;
        let id = offer.id;
        let first = {
            let mut all = lock(&self.files().all);
            match all.get_mut(&id) {
                Some(t) => {
                    if !t.incoming || t.state == State::Done {
                        return Ok(t.view());
                    }
                    t.file = Some(Arc::new(Mutex::new(dest)));
                    false
                }
                None => {
                    let n = chunk_count(offer.size, offer.chunk) as usize;
                    all.insert(
                        id,
                        Transfer {
                            peer,
                            card: card.clone(),
                            incoming: true,
                            state: State::Waiting,
                            file: Some(Arc::new(Mutex::new(dest))),
                            manifest: None,
                            have: vec![false; n],
                            done: 0,
                            arriving: 0,
                            rate: Rate::default(),
                            direct: None,
                            error: None,
                            task: None,
                            last_event: None,
                            interrupted: false,
                            compress: false,
                            wire: 0,
                            offer,
                        },
                    );
                    true
                }
            }
        };
        if first {
            self.answer(&chat, &card, "accept");
        }
        self.file_start(id);
        self.file_view(&id)
    }

    fn file_view(&self, id: &[u8; 32]) -> Result<FileTransferView, HopError> {
        lock(&self.files().all)
            .get(id)
            .map(Transfer::view)
            .ok_or(HopError::NotFound)
    }

    /// Starts (or restarts) the download task for incoming transfer `id`.
    fn file_start(&self, id: [u8; 32]) {
        let files = self.files().clone();
        let Some(handle) = self.with_net(|n| n.handle()) else {
            if let Some(t) = lock(&files.all).get_mut(&id) {
                t.state = State::Paused;
                t.error = Some("Hop is offline".into());
            }
            files.save(&id);
            files.event(&id, true);
            return;
        };
        let mut all = lock(&files.all);
        let Some(t) = all.get_mut(&id) else { return };
        if let Some(old) = t.task.take() {
            old.abort();
        }
        t.state = State::Waiting;
        t.error = None;
        let f2 = files.clone();
        t.task = Some(
            self.inner
                .handle
                .spawn(async move { download(f2, handle, id).await }),
        );
        drop(all);
        files.save(&id);
        files.event(&id, true);
    }

    /// The head (first ≤ 4 KiB) of the offer on `card`, fetched from the sender and checked,
    /// so the app can show what the file really is before it's accepted.
    pub(crate) fn file_peek_inner(&self, chat: String, card: String) -> Result<Vec<u8>, HopError> {
        let (peer, offer) = self.offer_on_card(&chat)(&card)?;
        let handle = self
            .with_net(|n| n.handle())
            .ok_or_else(|| HopError::Network {
                msg: "offline".into(),
            })?;
        self.block_on(async move {
            let conn = handle.file_connect(peer).await.map_err(net_err)?;
            let head = conn
                .fetch(
                    offer.id,
                    FilePart::Head,
                    max_len(&offer, FilePart::Head),
                    |_| {},
                )
                .await
                .map_err(net_err);
            conn.close();
            let head = head?;
            if head.len() != offer.head_len() || blake3::hash(&head).as_bytes() != &offer.head {
                return Err(HopError::invalid("the file's start didn't match its offer"));
            }
            Ok(head)
        })
    }
}

fn net_err(e: FileFetchError) -> HopError {
    match e {
        FileFetchError::Refused => HopError::invalid("They aren't offering that file any more"),
        FileFetchError::Unavailable => HopError::Network {
            msg: "Their phone isn't sending right now".into(),
        },
        FileFetchError::Network(m) => HopError::Network { msg: m },
        FileFetchError::Corrupt(m) => HopError::invalid(m),
    }
}

pub(crate) fn human_size(n: u64) -> String {
    let f = n as f64;
    match n {
        0..=1023 => format!("{n} B"),
        1024..=1_048_575 => format!("{:.0} KB", f / 1024.0),
        1_048_576..=1_073_741_823 => format!("{:.1} MB", f / 1_048_576.0),
        _ => format!("{:.1} GB", f / 1_073_741_824.0),
    }
}

/// What a download attempt ended with.
enum Outcome {
    Done,
    Retry(String),
    Stop(State, String),
}

/// Downloads incoming transfer `id` until it's done, failed or stopped, reconnecting after drops.
async fn download(files: Arc<Files>, net: hop_net::NetHandle, id: [u8; 32]) {
    const FIRST_BACKOFF: Duration = Duration::from_secs(1);
    let mut backoff = FIRST_BACKOFF;
    let done = |files: &Files| lock(&files.all).get(&id).map_or(0, |t| t.done);
    loop {
        let before = done(&files);
        let outcome = attempt(&files, &net, id).await;
        // An attempt that got chunks in was worth it: the next one comes as quickly.
        if done(&files) > before {
            backoff = FIRST_BACKOFF;
        }
        match outcome {
            Outcome::Done => break,
            Outcome::Stop(state, why) => {
                if let Some(t) = lock(&files.all).get_mut(&id) {
                    t.state = state;
                    t.error = Some(why);
                    t.direct = None;
                }
                files.save(&id);
                files.event(&id, true);
                return;
            }
            Outcome::Retry(why) => {
                tracing::debug!("file transfer will retry: {why}");
                if let Some(t) = lock(&files.all).get_mut(&id) {
                    t.state = State::Waiting;
                    t.direct = None;
                    t.error = Some("Waiting for them to come online".into());
                }
                files.save(&id);
                files.event(&id, true);
                tokio::time::sleep(backoff).await;
                backoff = (backoff * 2).min(Duration::from_secs(20));
            }
        }
    }
    // All chunks are in: check the whole file.
    let file = lock(&files.all)
        .get(&id)
        .and_then(|t| t.file.clone().map(|f| (f, t.offer.clone())));
    let Some((file, offer)) = file else { return };
    let ok = tokio::task::spawn_blocking(move || verify_file(&file, &offer).unwrap_or(false))
        .await
        .unwrap_or(false);
    let (chat, card) = {
        let mut all = lock(&files.all);
        let Some(t) = all.get_mut(&id) else { return };
        if ok {
            t.state = State::Done;
            t.error = None;
        } else {
            // Start over: something on disk didn't match.
            t.have.iter_mut().for_each(|h| *h = false);
            t.done = 0;
            t.state = State::Failed;
            t.error = Some("The file didn't match what was offered".into());
        }
        t.direct = None;
        (t.peer.to_feed_id(), t.card.clone())
    };
    files.save(&id);
    files.event(&id, true);
    if ok && let Some(n) = files.node() {
        tokio::task::spawn_blocking(move || n.answer(&chat, &card, "done"));
    }
}

async fn attempt(files: &Arc<Files>, net: &hop_net::NetHandle, id: [u8; 32]) -> Outcome {
    let (peer, offer, file, manifest) = {
        let all = lock(&files.all);
        let Some(t) = all.get(&id) else {
            return Outcome::Stop(State::Cancelled, "gone".into());
        };
        let Some(f) = t.file.clone() else {
            return Outcome::Stop(State::Paused, "Open the file again to resume".into());
        };
        (t.peer, t.offer.clone(), f, t.manifest.clone())
    };
    let conn = match net.file_connect(peer).await {
        Ok(c) => c,
        Err(FileFetchError::Refused) => {
            return Outcome::Stop(
                State::Failed,
                "They aren't offering that file any more".into(),
            );
        }
        Err(e) => return Outcome::Retry(format!("{e:?}")),
    };
    // The manifest (unless we have it) and whether the sender can compress, both at once. An
    // older sender can't read the question about compressing and drops it: then raw.
    let had_manifest = manifest.is_some();
    let caps = conn.fetch(id, FilePart::Caps, max_len(&offer, FilePart::Caps), |_| {});
    let fetch_manifest = async {
        match manifest {
            Some(m) => Ok(m),
            None => conn
                .fetch(id, FilePart::Manifest, offer.manifest_len(), |_| {})
                .await
                .map(Arc::new),
        }
    };
    let (caps, manifest) = tokio::join!(caps, fetch_manifest);
    let zstd = matches!(caps, Ok(caps) if caps.first().is_some_and(|c| c & CAP_ZSTD != 0));
    let manifest = match manifest {
        Ok(m)
            if m.len() == offer.manifest_len()
                && blake3::hash(&m).as_bytes() == &offer.manifest =>
        {
            if !had_manifest {
                if let Some(t) = lock(&files.all).get_mut(&id) {
                    t.manifest = Some(m.clone());
                }
                files.save(&id);
            }
            m
        }
        Ok(_) => {
            return Outcome::Stop(State::Failed, "Their file didn't match its offer".into());
        }
        Err(FileFetchError::Refused) => {
            return Outcome::Stop(
                State::Failed,
                "They aren't offering that file any more".into(),
            );
        }
        Err(e) => return Outcome::Retry(format!("{e:?}")),
    };
    if let Some(t) = lock(&files.all).get_mut(&id) {
        t.state = State::Active;
        t.direct = Some(conn.is_direct());
        t.error = None;
    }
    files.event(&id, true);
    let missing: Vec<u64> = {
        let all = lock(&files.all);
        let Some(t) = all.get(&id) else {
            return Outcome::Stop(State::Cancelled, "gone".into());
        };
        t.have
            .iter()
            .enumerate()
            .filter(|(_, h)| !**h)
            .map(|(i, _)| i as u64)
            .collect()
    };
    let mut queue = missing.into_iter();
    let mut running = tokio::task::JoinSet::new();
    let mut last_save = Instant::now();
    type Fetched = (u64, Result<(Vec<u8>, u64), FileFetchError>);
    let spawn = |running: &mut tokio::task::JoinSet<Fetched>, i: u64| {
        let conn = conn.clone();
        let o = offer.clone();
        let files = files.clone();
        running.spawn(async move {
            let part = if zstd {
                FilePart::ChunkZ(i as u32)
            } else {
                FilePart::Chunk(i as u32)
            };
            let got = conn
                .fetch(o.id, part, max_len(&o, part), |n| files.arriving(&id, n))
                .await;
            let res = match got {
                Ok(payload) if zstd => {
                    let wire = payload.len() as u64;
                    let len = o.chunk_range(i).map(|(a, b)| (b - a) as usize).unwrap_or(0);
                    // Never more than the chunk: a frame that grows past it is refused.
                    tokio::task::spawn_blocking(move || decode_chunk(&payload, len))
                        .await
                        .map_err(|e| e.to_string())
                        .and_then(|r| r.map_err(str::to_string))
                        .map(|raw| (raw, wire))
                        .map_err(FileFetchError::Corrupt)
                }
                Ok(raw) => {
                    let wire = raw.len() as u64;
                    Ok((raw, wire))
                }
                Err(e) => Err(e),
            };
            (i, res)
        });
    };
    let mut tick = tokio::time::interval(WINDOW_TICK);
    let mut failure: Option<Outcome> = None;
    loop {
        // Keep as many chunks asked for as the path moves in WINDOW: on a fast path that's
        // PARALLEL, on a slow one fewer, so no answer waits behind others long enough for an
        // older sender to give up on it (it allowed 60 s per answer).
        if failure.is_none() {
            let rate = lock(&files.all).get(&id).map_or(0, |t| t.rate.per_sec());
            let window = (rate * WINDOW.as_secs() / offer.chunk as u64).clamp(1, PARALLEL as u64);
            while (running.len() as u64) < window
                && let Some(i) = queue.next()
            {
                spawn(&mut running, i);
            }
        }
        if running.is_empty() {
            break;
        }
        let done = tokio::select! {
            d = running.join_next() => d,
            _ = tick.tick() => continue,
        };
        let Some(Ok((i, res))) = done else { continue };
        match res {
            Ok((bytes, wire)) => {
                let Some((a, b)) = offer.chunk_range(i) else {
                    continue;
                };
                if bytes.len() as u64 != b - a || !chunk_ok(&manifest, i, &bytes) {
                    failure.get_or_insert(Outcome::Retry("a chunk didn't verify".into()));
                    continue;
                }
                let f = file.clone();
                let n = bytes.len() as u64;
                let wrote = tokio::task::spawn_blocking(move || write_at(&f, a, &bytes)).await;
                if !matches!(wrote, Ok(Ok(()))) {
                    failure = Some(Outcome::Stop(
                        State::Failed,
                        "Couldn't write the file (is the phone full?)".into(),
                    ));
                    running.abort_all();
                    break;
                }
                if let Some(t) = lock(&files.all).get_mut(&id) {
                    if let Some(h) = t.have.get_mut(i as usize) {
                        *h = true;
                    }
                    t.done += n;
                    t.arriving = t.arriving.saturating_sub(wire);
                    t.wire += wire;
                    t.direct = Some(conn.is_direct());
                }
                files.event(&id, false);
                if last_save.elapsed() > Duration::from_secs(1) {
                    files.save(&id);
                    last_save = Instant::now();
                }
            }
            Err(FileFetchError::Refused) => {
                failure = Some(Outcome::Stop(
                    State::Failed,
                    "They aren't offering that file any more".into(),
                ));
                running.abort_all();
                break;
            }
            Err(FileFetchError::Unavailable) => {
                failure.get_or_insert(Outcome::Retry("sender unavailable".into()));
            }
            Err(FileFetchError::Corrupt(why)) => {
                // A chunk that won't decompress to its size (or is a bomb): stop for good.
                tracing::warn!("file transfer aborted: {why}");
                failure = Some(Outcome::Stop(
                    State::Failed,
                    "Their phone sent a broken piece of the file".into(),
                ));
                running.abort_all();
                break;
            }
            Err(FileFetchError::Network(e)) => {
                failure.get_or_insert(Outcome::Retry(e));
            }
        }
    }
    conn.close();
    // Pieces of chunks that didn't finish are asked for again next time.
    if let Some(t) = lock(&files.all).get_mut(&id) {
        t.arriving = 0;
    }
    files.save(&id);
    if let Some(f) = failure {
        return f;
    }
    let complete = lock(&files.all)
        .get(&id)
        .is_some_and(|t| t.have.iter().all(|h| *h));
    if complete {
        Outcome::Done
    } else {
        Outcome::Retry("chunks left".into())
    }
}

#[uniffi::export]
impl HopNode {
    /// money lane (#94): offers a file to a friend (`chat` is their feed id). `fd` is an open
    /// file descriptor the app hands over (it's closed when the offer ends). Hashes the file,
    /// then posts the offer card in our private chat.
    pub fn file_offer(
        &self,
        chat: String,
        fd: i32,
        name: String,
        mime: String,
    ) -> Result<FileTransferView, HopError> {
        self.file_offer_file(chat, file_from_fd(fd)?, name, mime)
    }

    /// money lane: offers the file at `path` (desktop, tests).
    pub fn file_offer_path(
        &self,
        chat: String,
        path: String,
        name: String,
        mime: String,
    ) -> Result<FileTransferView, HopError> {
        self.file_offer_file(chat, File::open(path)?, name, mime)
    }

    /// money lane: accepts the offer on `card` from `chat`, writing into `fd` (opened for
    /// reading and writing). Starts the download; progress comes as `FileTransfer` events.
    pub fn file_accept(
        &self,
        chat: String,
        card: String,
        fd: i32,
    ) -> Result<FileTransferView, HopError> {
        self.file_accept_file(chat, card, file_from_fd(fd)?)
    }

    /// money lane: accepts into the file at `path` (created if missing).
    pub fn file_accept_path(
        &self,
        chat: String,
        card: String,
        path: String,
    ) -> Result<FileTransferView, HopError> {
        let f = std::fs::OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .truncate(false)
            .open(path)?;
        self.file_accept_file(chat, card, f)
    }

    /// money lane: declines the offer on `card`.
    /// The first bytes of the file offered on `card` (up to 4 KiB), fetched from the sender and
    /// checked against the offer, so the app can tell what it really is before accepting.
    pub fn file_peek(&self, chat: String, card: String) -> Result<Vec<u8>, HopError> {
        self.file_peek_inner(chat, card)
    }

    pub fn file_decline(&self, chat: String, card: String) -> Result<(), HopError> {
        self.offer_on_card(&chat)(&card)?;
        self.answer(&chat, &card, "decline");
        Ok(())
    }

    /// money lane: hands a transfer its file again after a restart (the original for an
    /// offer, the destination for a download), and resumes it unless it was paused.
    pub fn file_reopen(&self, id: String, fd: i32) -> Result<FileTransferView, HopError> {
        self.file_reopen_file(id, file_from_fd(fd)?)
    }

    /// money lane: [Self::file_reopen] with the file at `path` (desktop): the original for an
    /// offer (read), the destination for a download (read and write).
    pub fn file_reopen_path(&self, id: String, path: String) -> Result<FileTransferView, HopError> {
        let key = unhex32(&id).ok_or(HopError::NotFound)?;
        let incoming = lock(&self.files().all)
            .get(&key)
            .ok_or(HopError::NotFound)?
            .incoming;
        let f = std::fs::OpenOptions::new()
            .read(true)
            .write(incoming)
            .open(path)?;
        self.file_reopen_file(id, f)
    }

    /// money lane: pauses a transfer (mine or theirs). Nothing is lost.
    pub fn file_pause(&self, id: String) -> Result<(), HopError> {
        let id = unhex32(&id).ok_or(HopError::NotFound)?;
        if let Some(t) = lock(&self.files().all).get_mut(&id) {
            if let Some(task) = t.task.take() {
                task.abort();
            }
            if !t.state.finished() {
                t.state = State::Paused;
                t.error = None;
                t.direct = None;
            }
        }
        self.files().save(&id);
        self.files().event(&id, true);
        Ok(())
    }

    /// money lane: resumes a paused transfer.
    pub fn file_resume(&self, id: String) -> Result<(), HopError> {
        let id = unhex32(&id).ok_or(HopError::NotFound)?;
        let incoming = {
            let mut all = lock(&self.files().all);
            let t = all.get_mut(&id).ok_or(HopError::NotFound)?;
            if t.file.is_none() {
                return Err(HopError::invalid("Open the file again to resume"));
            }
            if t.state.finished() && t.state != State::Failed {
                return Ok(());
            }
            if !t.incoming {
                t.state = if t.done > 0 {
                    State::Active
                } else {
                    State::Offered
                };
                t.error = None;
            }
            t.incoming
        };
        if incoming {
            self.file_start(id);
        } else {
            self.files().save(&id);
            self.files().event(&id, true);
        }
        Ok(())
    }

    /// money lane: cancels a transfer for both of us (the other phone hears it).
    pub fn file_cancel(&self, id: String) -> Result<(), HopError> {
        let id = unhex32(&id).ok_or(HopError::NotFound)?;
        let (chat, card) = {
            let mut all = lock(&self.files().all);
            let t = all.get_mut(&id).ok_or(HopError::NotFound)?;
            if let Some(task) = t.task.take() {
                task.abort();
            }
            if t.state == State::Done {
                return Ok(());
            }
            t.state = State::Cancelled;
            t.file = None;
            t.direct = None;
            (t.peer.to_feed_id(), t.card.clone())
        };
        self.files().save(&id);
        self.files().event(&id, true);
        self.answer(&chat, &card, "cancel");
        Ok(())
    }

    /// money lane: every transfer on this phone, newest offers first.
    pub fn file_transfers(&self) -> Vec<FileTransferView> {
        let all = lock(&self.files().all);
        let mut v: Vec<FileTransferView> = all.values().map(Transfer::view).collect();
        v.sort_by(|a, b| a.id.cmp(&b.id));
        v
    }

    /// money lane: forgets a finished transfer (the received file stays where it was saved).
    pub fn file_forget(&self, id: String) -> Result<(), HopError> {
        let id = unhex32(&id).ok_or(HopError::NotFound)?;
        let t = lock(&self.files().all).remove(&id);
        if let Some(t) = t {
            if let Some(task) = t.task {
                task.abort();
            }
            let side = if t.incoming { "in" } else { "out" };
            for ext in ["json", "manifest"] {
                let _ = std::fs::remove_file(
                    self.files()
                        .dir
                        .join(side)
                        .join(format!("{}.{ext}", hex(&id))),
                );
            }
        }
        Ok(())
    }
}

impl HopNode {
    /// Tests only: serve files like a sender from before compression (0.8.0), which can't read
    /// `Caps` or `ChunkZ` requests.
    #[doc(hidden)]
    pub fn file_test_legacy_sender(&self, on: bool) {
        self.files()
            .legacy
            .store(on, std::sync::atomic::Ordering::Relaxed);
    }

    /// An answer on card `card` from `from`.
    pub(crate) fn file_answer_on(&self, from: &PublicKey, card: &str, data: &[u8]) {
        let Ok(v) = serde_json::from_slice::<Value>(data) else {
            return;
        };
        let what = v
            .get("a")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string();
        let id = {
            let all = lock(&self.files().all);
            all.values()
                .find(|t| t.peer == *from && t.card == card)
                .map(|t| t.offer.id)
        };
        let Some(id) = id else { return };
        {
            let mut all = lock(&self.files().all);
            let Some(t) = all.get_mut(&id) else { return };
            match (t.incoming, what.as_str()) {
                (false, "accept") if t.state == State::Offered => t.state = State::Waiting,
                (false, "decline") => {
                    t.state = State::Declined;
                    t.file = None;
                }
                (false, "done") => {
                    t.state = State::Done;
                    t.done = t.offer.size;
                    t.file = None;
                }
                (_, "cancel") => {
                    if let Some(task) = t.task.take() {
                        task.abort();
                    }
                    if t.state != State::Done {
                        t.state = State::Cancelled;
                        if !t.incoming {
                            t.file = None;
                        }
                    }
                }
                _ => return,
            }
        }
        self.files().save(&id);
        self.files().event(&id, true);
    }

    /// When the network starts: serve my offers, and pick up downloads that were running.
    pub(crate) fn files_started(&self, net: &hop_net::Net) {
        self.files().attach(&self.inner);
        net.set_file_source(Some(self.files().clone() as Arc<dyn FileSource>));
        let resume: Vec<[u8; 32]> = {
            let all = lock(&self.files().all);
            all.values()
                .filter(|t| {
                    t.incoming
                        && t.file.is_some()
                        && matches!(t.state, State::Waiting | State::Active)
                })
                .map(|t| t.offer.id)
                .collect()
        };
        for id in resume {
            self.file_start(id);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn offers_roundtrip_through_json() {
        let o = FileOffer {
            id: [7; 32],
            name: "Trip photos.zip".into(),
            size: 123_456_789,
            mime: "application/zip".into(),
            chunk: chunk_size_for(123_456_789),
            manifest: [1; 32],
            root: [2; 32],
            head: [3; 32],
        };
        assert_eq!(parse_offer(&offer_json(&o)), Some(o.clone()));
        let mut bad = offer_json(&o);
        bad["n"] = json!("../../x");
        assert_eq!(parse_offer(&bad), None);
        let mut bad = offer_json(&o);
        bad["h"] = json!("zz");
        assert_eq!(parse_offer(&bad), None);
    }

    #[test]
    fn sizes_read_like_people_say_them() {
        assert_eq!(human_size(512), "512 B");
        assert_eq!(human_size(2048), "2 KB");
        assert_eq!(human_size(5 * 1_048_576 + 300_000), "5.3 MB");
        assert_eq!(human_size(3 * 1_073_741_824), "3.0 GB");
    }

    #[test]
    fn speed_is_steady_on_slow_and_bursty_paths() {
        let t0 = Instant::now();
        let at = |ms: u64| t0 + Duration::from_millis(ms);
        // A receiver on a 40 KB/s path hears of 64 KiB every 1.6 s.
        let mut r = Rate::default();
        for i in 0..10 {
            r.add_at(at(i * 1600), 64 << 10);
        }
        let v = r.per_sec_at(at(9 * 1600 + 100));
        assert!((32_000..=48_000).contains(&v), "{v}");
        // A sender on that path hears of a 256 KiB chunk every 6.5 s: never 0 in between.
        let mut r = Rate::default();
        for i in 0..4 {
            r.add_at(at(i * 6500), 256 << 10);
        }
        for ms in [19_600, 22_000, 25_900] {
            let v = r.per_sec_at(at(ms));
            assert!((15_000..=45_000).contains(&v), "{ms}: {v}");
        }
        // Quiet for 30 s: nothing moves.
        assert_eq!(r.per_sec_at(at(19_500 + 30_100)), 0);
        // A relay holds bytes back for 10 s, then lets 256 KiB through in 0.3 s: that is
        // 25 KB/s, not 0.8 MB/s.
        let mut r = Rate::default();
        r.add_at(at(0), 64 << 10);
        for i in 0..4 {
            r.add_at(at(10_000 + i * 100), 64 << 10);
        }
        let v = r.per_sec_at(at(10_300));
        assert!(v <= 60_000, "{v}");
    }

    #[test]
    fn hashing_matches_the_chunks() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("f");
        let data: Vec<u8> = (0..3_000_000u32).map(|i| (i * 7 % 251) as u8).collect();
        std::fs::write(&p, &data).unwrap();
        let mut f = File::open(&p).unwrap();
        let chunk = chunk_size_for(data.len() as u64);
        let (m, root, head) = hash_file(&mut f, data.len() as u64, chunk).unwrap();
        let chunks = data.len().div_ceil(chunk as usize) as u64;
        assert_eq!(m.len() as u64, chunks * 32);
        assert_eq!(&root, blake3::hash(&data).as_bytes());
        assert_eq!(&head, blake3::hash(&data[..HEAD_BYTES]).as_bytes());
        for i in 0..chunks {
            let a = (i * chunk as u64) as usize;
            let b = (a + chunk as usize).min(data.len());
            assert!(chunk_ok(&m, i, &data[a..b]));
        }
        // Empty files work too.
        std::fs::write(&p, b"").unwrap();
        let mut f = File::open(&p).unwrap();
        let (m, root, _) = hash_file(&mut f, 0, chunk_size_for(0)).unwrap();
        assert_eq!(m.len(), 32);
        assert_eq!(&root, blake3::hash(b"").as_bytes());
    }

    fn log_text(len: usize) -> Vec<u8> {
        let mut out = Vec::with_capacity(len + 128);
        let mut i = 0u64;
        while out.len() < len {
            out.extend_from_slice(
                format!(
                    "2026-12-11T03:{:02}:{:02} INFO req={} path=/api/items/{} took={}ms\n",
                    i / 60 % 60,
                    i % 60,
                    i * 7919 % 100_000,
                    i % 977,
                    i % 300
                )
                .as_bytes(),
            );
            i += 1;
        }
        out.truncate(len);
        out
    }

    #[test]
    fn packed_formats_are_never_compressed() {
        let text = log_text(SAMPLE_BYTES);
        // By name, by type, and by the file's first bytes, whatever the rest looks like.
        for name in [
            "a.jpg", "b.PNG", "c.mp4", "d.zip", "e.apk", "f.pdf", "g.docx", "h.gz",
        ] {
            assert!(!worth_compressing(name, "", &text), "{name}");
        }
        assert!(!worth_compressing("x", "video/mp4", &text));
        assert!(!worth_compressing("x", "audio/mpeg", &text));
        let mut zip = b"PK\x03\x04".to_vec();
        zip.extend_from_slice(&text);
        assert!(!worth_compressing("blob", "", &zip));
        let mut jpg = b"\xFF\xD8\xFF\xE0".to_vec();
        jpg.extend_from_slice(&text);
        assert!(!worth_compressing("blob", "", &jpg));
    }

    #[test]
    fn text_and_unknown_compressible_files_are() {
        let text = log_text(SAMPLE_BYTES);
        assert!(worth_compressing("server.log", "text/plain", &text));
        assert!(worth_compressing("data.json", "application/json", &text));
        assert!(
            worth_compressing("dump", "", &text),
            "unknown, but the sample shrinks"
        );
        assert!(worth_compressing("song.wav", "audio/wav", &text));
        // Unknown and incompressible (noise): raw.
        let mut x = 1u32;
        let noise: Vec<u8> = (0..SAMPLE_BYTES)
            .map(|_| {
                x ^= x << 13;
                x ^= x >> 17;
                x ^= x << 5;
                x as u8
            })
            .collect();
        assert!(!worth_compressing("blob.bin", "", &noise));
        assert!(
            !worth_compressing("tiny.txt", "text/plain", b"hi"),
            "too small to bother"
        );
    }

    #[test]
    fn chunks_round_trip_and_bombs_are_refused() {
        let raw = log_text(1 << 20);
        let z = encode_chunk(&raw, true);
        assert_eq!(z[0], CHUNK_ZSTD);
        assert!(z.len() < raw.len() / 4);
        assert_eq!(decode_chunk(&z, raw.len()).unwrap(), raw);
        // Raw when not asked, and when zstd wouldn't help.
        let r = encode_chunk(&raw, false);
        assert_eq!(r[0], CHUNK_RAW);
        assert_eq!(decode_chunk(&r, raw.len()).unwrap(), raw);
        let mut x = 7u32;
        let noise: Vec<u8> = (0..4096)
            .map(|_| {
                x ^= x << 13;
                x ^= x >> 17;
                x ^= x << 5;
                x as u8
            })
            .collect();
        assert_eq!(encode_chunk(&noise, true)[0], CHUNK_RAW);

        // A bomb: 64 MiB of zeros in a few KB, claimed as a 1 MiB chunk.
        let bomb_raw = vec![0u8; 64 << 20];
        let mut bomb = vec![CHUNK_ZSTD];
        bomb.extend(zstd::bulk::compress(&bomb_raw, 3).unwrap());
        assert!(bomb.len() < 64 * 1024);
        assert!(decode_chunk(&bomb, 1 << 20).is_err());
        // Just one byte too many, too few, garbage and unknown flags are refused too.
        let mut over = vec![CHUNK_ZSTD];
        over.extend(zstd::bulk::compress(&raw, 3).unwrap());
        assert!(decode_chunk(&over, raw.len() - 1).is_err());
        assert!(decode_chunk(&over, raw.len() + 1).is_err());
        assert!(decode_chunk(&[CHUNK_ZSTD, 1, 2, 3], 10).is_err());
        assert!(decode_chunk(&[9, 1, 2], 2).is_err());
        assert!(decode_chunk(&[], 0).is_err());
    }
}
