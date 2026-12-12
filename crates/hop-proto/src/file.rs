//! money lane (#94): direct file transfer between two friends (ALPN `hop/file/1`).
//!
//! A file is never sent to a pub. The sender offers it in the private chat (an app record card,
//! kind 62, whose JSON carries a [`FileOffer`]); the receiver accepts and then dials the sender
//! directly and pulls the file in verified chunks:
//!
//! ```text
//! receiver                                         sender
//!   connect(hop/file/1), per request one bi-stream:
//!     FileRequest { offer, Manifest }      ──►   ◄── FileResponse::Ok { len } ‖ manifest
//!     FileRequest { offer, Chunk(i) }      ──►   ◄── FileResponse::Ok { len } ‖ chunk i
//!     FileRequest { offer, Head }          ──►   ◄── FileResponse::Ok { len } ‖ first ≤ 4 KiB
//! ```
//!
//! - The **manifest** is the BLAKE3 hash of every chunk, in order (32 bytes each). Its own
//!   BLAKE3 is `FileOffer::manifest`, so the receiver checks it before trusting any chunk hash.
//! - Each **chunk** is checked against its manifest entry on arrival; the whole file is then
//!   checked against `FileOffer::root` (BLAKE3 of the whole file).
//! - The **head** (the first [`HEAD_BYTES`]) lets the receiver see what a file really is (its
//!   magic bytes) before accepting it; it is checked against `FileOffer::head`, and again
//!   against the finished file.
//! - **Compression** (0.8.1): a receiver first asks for `Caps`; a sender with [`CAP_ZSTD`] then
//!   answers `ChunkZ(i)` with a flag byte and the chunk, zstd-compressed when the file is worth
//!   it and the frame is smaller. Hashes and sizes are always of the original bytes, so the
//!   receiver decompresses (capped at the chunk's length), then checks as before. An older
//!   sender drops the `Caps` stream and is asked for plain `Chunk(i)`.
//! - The sender answers only the offer's recipient (the QUIC connection authenticates the
//!   remote's key), so a pub, or anyone else, is refused. iroh may carry the QUIC packets over a
//!   relay when there is no direct path; the relay only forwards end-to-end encrypted packets
//!   and keeps nothing.

use serde::{Deserialize, Serialize};

use crate::ProtoError;

pub const ALPN: &[u8] = b"hop/file/1";
/// Smallest and largest chunk sizes (powers of two).
pub const MIN_CHUNK: u32 = 64 * 1024;
pub const MAX_CHUNK: u32 = 16 * 1024 * 1024;
/// Most chunks in one file (so a manifest is at most 2 MiB).
pub const MAX_CHUNKS: u64 = 65_536;
/// Largest file: 1 TiB (16 MiB chunks × 65,536).
pub const MAX_FILE_SIZE: u64 = MAX_CHUNK as u64 * MAX_CHUNKS;
/// Bytes of the head (the start of the file, for its type).
pub const HEAD_BYTES: usize = 4096;
/// Largest request or response header frame.
pub const MAX_HEADER: usize = 96;
/// File names are at most this many bytes.
pub const MAX_NAME_BYTES: usize = 255;

/// The chunk size for a file of `size` bytes.
///
/// Up to 16 MiB: 256 KiB, small enough that a receiver up to 0.9.1 (four chunks asked for at
/// once, 60 s for each) still finishes on a path of about 20 KB/s; with 1 MiB it needed about
/// 70 KB/s. Larger files: 1 MiB, so the four chunks a receiver asks for at once keep a fast,
/// distant path full, and more for very large files so there are at most [`MAX_CHUNKS`].
pub fn chunk_size_for(size: u64) -> u32 {
    if size <= 16 << 20 {
        return 256 * 1024;
    }
    let mut c: u64 = 1024 * 1024;
    while size.div_ceil(c) > MAX_CHUNKS && c < MAX_CHUNK as u64 {
        c *= 2;
    }
    c as u32
}

/// How many chunks a file has.
pub fn chunk_count(size: u64, chunk: u32) -> u64 {
    size.div_ceil(chunk as u64).max(1)
}

/// What a sender offers (inside the chat card; all fields are checked by the receiver).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FileOffer {
    /// Random per offer: names the transfer in requests.
    pub id: [u8; 32],
    pub name: String,
    pub size: u64,
    pub mime: String,
    pub chunk: u32,
    /// BLAKE3 of the manifest (the chunk hashes, concatenated).
    pub manifest: [u8; 32],
    /// BLAKE3 of the whole file.
    pub root: [u8; 32],
    /// BLAKE3 of the head (the first `min(size, HEAD_BYTES)` bytes).
    pub head: [u8; 32],
}

impl FileOffer {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        if self.size > MAX_FILE_SIZE {
            return bad("file too large");
        }
        if !self.chunk.is_power_of_two() || !(MIN_CHUNK..=MAX_CHUNK).contains(&self.chunk) {
            return bad("bad chunk size");
        }
        if chunk_count(self.size, self.chunk) > MAX_CHUNKS {
            return bad("too many chunks");
        }
        if self.name.is_empty()
            || self.name.len() > MAX_NAME_BYTES
            || self.name.contains(['/', '\\', '\0'])
            || self.name == "."
            || self.name == ".."
        {
            return bad("bad file name");
        }
        if self.mime.len() > 127 {
            return bad("bad type");
        }
        Ok(())
    }

    /// Manifest length in bytes.
    pub fn manifest_len(&self) -> usize {
        chunk_count(self.size, self.chunk) as usize * 32
    }

    /// The byte range of chunk `i`.
    pub fn chunk_range(&self, i: u64) -> Option<(u64, u64)> {
        if i >= chunk_count(self.size, self.chunk) {
            return None;
        }
        let start = i * self.chunk as u64;
        Some((start, (start + self.chunk as u64).min(self.size)))
    }

    pub fn head_len(&self) -> usize {
        (self.size as usize).min(HEAD_BYTES)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum FilePart {
    Manifest,
    Chunk(u32),
    Head,
    /// What the sender supports: one byte of [`CAP_ZSTD`]-style bits. Older senders can't decode
    /// this request and drop the stream, which the receiver reads as "nothing extra".
    Caps,
    /// Chunk `i`, maybe compressed: one flag byte ([`CHUNK_RAW`] or [`CHUNK_ZSTD`]) then the
    /// bytes. Only asked of senders whose [`FilePart::Caps`] include [`CAP_ZSTD`].
    ChunkZ(u32),
}

/// Capability bit: the sender can answer [`FilePart::ChunkZ`] (zstd, per chunk).
pub const CAP_ZSTD: u8 = 1;
/// A [`FilePart::ChunkZ`] payload flag: the chunk as is.
pub const CHUNK_RAW: u8 = 0;
/// A [`FilePart::ChunkZ`] payload flag: one zstd frame that decodes to exactly the chunk.
pub const CHUNK_ZSTD: u8 = 1;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct FileRequest {
    pub offer: [u8; 32],
    pub part: FilePart,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum FileResponse {
    /// `len` raw bytes follow.
    Ok { len: u32 },
    /// Not for you, or no such offer.
    Refused,
    /// The sender paused or cancelled, or can't read the file right now.
    Unavailable,
    /// Too many requests at once.
    Busy,
}

fn frame<T: Serialize>(v: &T) -> Result<Vec<u8>, ProtoError> {
    let body = postcard::to_allocvec(v).map_err(|e| ProtoError::Encoding(e.to_string()))?;
    let mut out = (body.len() as u32).to_be_bytes().to_vec();
    out.extend(body);
    Ok(out)
}

fn unframe<T: for<'de> Deserialize<'de>>(body: &[u8]) -> Result<T, ProtoError> {
    if body.len() > MAX_HEADER {
        return Err(ProtoError::TooLarge);
    }
    let (v, rest): (T, &[u8]) =
        postcard::take_from_bytes(body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
    if !rest.is_empty() {
        return Err(ProtoError::Encoding("trailing bytes".into()));
    }
    Ok(v)
}

impl FileRequest {
    /// Length-prefixed frame.
    pub fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        frame(self)
    }
    /// Decodes a frame body (without the 4-byte length prefix).
    pub fn decode(body: &[u8]) -> Result<Self, ProtoError> {
        unframe(body)
    }
}

impl FileResponse {
    pub fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        frame(self)
    }
    pub fn decode(body: &[u8]) -> Result<Self, ProtoError> {
        unframe(body)
    }
}

/// Largest payload a response may announce for `part` of `offer`.
pub fn max_len(offer: &FileOffer, part: FilePart) -> usize {
    match part {
        FilePart::Manifest => offer.manifest_len(),
        FilePart::Chunk(_) => offer.chunk as usize,
        FilePart::Head => offer.head_len(),
        FilePart::Caps => 1,
        // The flag byte, then never more than the raw chunk (the sender sends raw otherwise).
        FilePart::ChunkZ(_) => offer.chunk as usize + 1,
    }
}

/// Checks a received chunk against the manifest.
pub fn chunk_ok(manifest: &[u8], i: u64, bytes: &[u8]) -> bool {
    let at = i as usize * 32;
    manifest
        .get(at..at + 32)
        .is_some_and(|h| h == blake3::hash(bytes).as_bytes())
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    fn offer(size: u64) -> FileOffer {
        FileOffer {
            id: [1; 32],
            name: "report.pdf".into(),
            size,
            mime: "application/pdf".into(),
            chunk: chunk_size_for(size),
            manifest: [2; 32],
            root: [3; 32],
            head: [4; 32],
        }
    }

    #[test]
    fn chunk_sizes_keep_manifests_small() {
        assert_eq!(chunk_size_for(0), 256 << 10);
        assert_eq!(chunk_size_for(16 << 20), 256 << 10);
        assert_eq!(chunk_size_for((16 << 20) + 1), 1 << 20);
        assert_eq!(chunk_size_for(5 << 30), 1 << 20);
        assert_eq!(chunk_size_for(64 << 30), 1 << 20);
        assert_eq!(chunk_size_for((64 << 30) + 1), 2 << 20);
        assert_eq!(chunk_size_for(MAX_FILE_SIZE), MAX_CHUNK);
        for s in [0, 1, 1 << 20, 3 << 30, MAX_FILE_SIZE] {
            let o = offer(s);
            assert!(o.validate().is_ok(), "{s}");
            assert!(o.manifest_len() <= 2 << 20);
        }
        assert_eq!(chunk_count(0, 1 << 20), 1);
        assert_eq!(offer(0).chunk_range(0), Some((0, 0)));
        assert_eq!(offer(5).chunk_range(0), Some((0, 5)));
        assert_eq!(offer(5).chunk_range(1), None);
    }

    #[test]
    fn bad_offers_are_refused() {
        let mut o = offer(10);
        o.name = "../etc/passwd".into();
        assert!(o.validate().is_err());
        let mut o = offer(10);
        o.chunk = 1000;
        assert!(o.validate().is_err());
        let mut o = offer(MAX_FILE_SIZE + 1);
        o.chunk = MAX_CHUNK;
        assert!(o.validate().is_err());
        let mut o = offer(10);
        o.name = String::new();
        assert!(o.validate().is_err());
    }

    #[test]
    fn chunk_checks() {
        let data = b"hello";
        let m = blake3::hash(data).as_bytes().to_vec();
        assert!(chunk_ok(&m, 0, data));
        assert!(!chunk_ok(&m, 0, b"hellp"));
        assert!(!chunk_ok(&m, 1, data));
    }

    proptest! {
        #[test]
        fn frames_roundtrip(offer_id in any::<[u8; 32]>(), i in any::<u32>(), kind in 0u8..3) {
            let part = match kind { 0 => FilePart::Manifest, 1 => FilePart::Chunk(i), _ => FilePart::Head };
            let r = FileRequest { offer: offer_id, part };
            let enc = r.encode().unwrap();
            prop_assert_eq!(FileRequest::decode(&enc[4..]).unwrap(), r);
            let a = FileResponse::Ok { len: i };
            let enc = a.encode().unwrap();
            prop_assert_eq!(FileResponse::decode(&enc[4..]).unwrap(), a);
        }

        #[test]
        fn decoders_never_panic(bytes in proptest::collection::vec(any::<u8>(), 0..200)) {
            if let Ok(r) = FileRequest::decode(&bytes) {
                // Whatever decodes re-encodes and decodes to the same request.
                let enc = r.encode().unwrap();
                prop_assert_eq!(FileRequest::decode(&enc[4..]).unwrap(), r);
            }
            let _ = FileResponse::decode(&bytes);
        }
    }
}
