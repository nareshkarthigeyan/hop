//! Content-addressed blob store for images: `data_dir/blobs/`.
//!
//! ```text
//! blobs/own/<hex blake3>     my own images, pinned forever
//! blobs/cache/<hex blake3>   everyone else's, LRU by last access, byte-limited
//! ```
//!
//! The index lives in memory and is rebuilt from the directory on open
//! (a file's mtime is its last access, so LRU order survives restarts).
//! Writes go to a temp file and are renamed into place; every blob is
//! verified against its hash on the way in and on the way out.

use std::collections::HashMap;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const DEFAULT_CACHE_LIMIT: u64 = 200 * 1024 * 1024;

pub type BlobHash = [u8; 32];

#[derive(Clone, Copy, Debug)]
struct Entry {
    size: u64,
    /// Unix millis of last access.
    access: u64,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct BlobUsage {
    pub own_bytes: u64,
    pub cache_bytes: u64,
    pub limit_bytes: u64,
    pub own_count: u32,
    pub cache_count: u32,
}

#[derive(Debug)]
pub struct BlobStore {
    own_dir: PathBuf,
    cache_dir: PathBuf,
    own: HashMap<BlobHash, u64>,
    cache: HashMap<BlobHash, Entry>,
    cache_bytes: u64,
    own_bytes: u64,
    limit: u64,
    /// Monotonic tie-breaker so accesses within one millisecond keep order.
    clock: u64,
}

pub fn to_hex(h: &BlobHash) -> String {
    h.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn from_hex(s: &str) -> Option<BlobHash> {
    if s.len() != 64 || !s.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let mut out = [0u8; 32];
    for (i, c) in s.as_bytes().chunks(2).enumerate() {
        out[i] = u8::from_str_radix(std::str::from_utf8(c).ok()?, 16).ok()?;
    }
    Some(out)
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn scan(dir: &Path) -> std::io::Result<Vec<(BlobHash, u64, u64)>> {
    let mut out = Vec::new();
    for entry in fs::read_dir(dir)? {
        let entry = entry?;
        let name = entry.file_name();
        let name = name.to_string_lossy();
        let path = entry.path();
        if name.ends_with(".tmp") {
            let _ = fs::remove_file(&path);
            continue;
        }
        let Some(h) = from_hex(&name) else {
            continue;
        };
        let meta = entry.metadata()?;
        if !meta.is_file() {
            continue;
        }
        let access = meta
            .modified()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0);
        out.push((h, meta.len(), access));
    }
    Ok(out)
}

fn write_atomic(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let tmp = path.with_extension("tmp");
    {
        let mut f = fs::File::create(&tmp)?;
        f.write_all(bytes)?;
        f.sync_data()?;
    }
    fs::rename(&tmp, path)
}

impl BlobStore {
    /// Opens (creating if needed) the store rooted at `dir`.
    pub fn open(dir: &Path, limit: u64) -> std::io::Result<BlobStore> {
        let own_dir = dir.join("own");
        let cache_dir = dir.join("cache");
        fs::create_dir_all(&own_dir)?;
        fs::create_dir_all(&cache_dir)?;
        let mut s = BlobStore {
            own_dir,
            cache_dir,
            own: HashMap::new(),
            cache: HashMap::new(),
            cache_bytes: 0,
            own_bytes: 0,
            limit,
            clock: 0,
        };
        for (h, size, _) in scan(&s.own_dir)? {
            s.own_bytes += size;
            s.own.insert(h, size);
        }
        for (h, size, access) in scan(&s.cache_dir)? {
            if s.own.contains_key(&h) {
                let _ = fs::remove_file(s.cache_dir.join(to_hex(&h)));
                continue;
            }
            s.cache_bytes += size;
            s.clock = s.clock.max(access);
            s.cache.insert(h, Entry { size, access });
        }
        s.evict();
        Ok(s)
    }

    fn tick(&mut self) -> u64 {
        self.clock = (self.clock + 1).max(now_ms());
        self.clock
    }

    pub fn has(&self, h: &BlobHash) -> bool {
        self.own.contains_key(h) || self.cache.contains_key(h)
    }

    pub fn is_pinned(&self, h: &BlobHash) -> bool {
        self.own.contains_key(h)
    }

    /// Reads a blob, verifying it (a corrupt file is removed). Counts as an
    /// access for LRU purposes.
    pub fn get(&mut self, h: &BlobHash) -> Option<Vec<u8>> {
        let (path, own) = if self.own.contains_key(h) {
            (self.own_dir.join(to_hex(h)), true)
        } else if self.cache.contains_key(h) {
            (self.cache_dir.join(to_hex(h)), false)
        } else {
            return None;
        };
        let bytes = match fs::read(&path) {
            Ok(b) if blake3::hash(&b).as_bytes() == h => b,
            _ => {
                tracing::warn!("blob {} missing or corrupt; dropping", to_hex(h));
                self.forget(h);
                let _ = fs::remove_file(&path);
                return None;
            }
        };
        if !own {
            let t = self.tick();
            if let Some(e) = self.cache.get_mut(h) {
                e.access = t;
            }
            if let Ok(f) = fs::File::options().write(true).open(&path) {
                let _ = f.set_modified(UNIX_EPOCH + Duration::from_millis(t));
            }
        }
        Some(bytes)
    }

    fn forget(&mut self, h: &BlobHash) {
        if let Some(size) = self.own.remove(h) {
            self.own_bytes -= size;
        }
        if let Some(e) = self.cache.remove(h) {
            self.cache_bytes -= e.size;
        }
    }

    /// chat lane (#121): deletes a blob (pinned or cached) from disk. True if it was held.
    pub fn remove(&mut self, h: &BlobHash) -> bool {
        let held = self.has(h);
        self.forget(h);
        let _ = fs::remove_file(self.own_dir.join(to_hex(h)));
        let _ = fs::remove_file(self.cache_dir.join(to_hex(h)));
        held
    }

    /// Stores one of my own images (pinned). Returns its hash.
    pub fn put_own(&mut self, bytes: &[u8]) -> std::io::Result<BlobHash> {
        let h = *blake3::hash(bytes).as_bytes();
        if self.own.contains_key(&h) {
            return Ok(h);
        }
        write_atomic(&self.own_dir.join(to_hex(&h)), bytes)?;
        if let Some(e) = self.cache.remove(&h) {
            self.cache_bytes -= e.size;
            let _ = fs::remove_file(self.cache_dir.join(to_hex(&h)));
        }
        self.own_bytes += bytes.len() as u64;
        self.own.insert(h, bytes.len() as u64);
        Ok(h)
    }

    /// Pins a blob already held in the cache (e.g. my own image fetched back
    /// after a restore). Returns false if not held.
    pub fn pin(&mut self, h: &BlobHash) -> bool {
        if self.own.contains_key(h) {
            return true;
        }
        if !self.cache.contains_key(h) {
            return false;
        }
        let from = self.cache_dir.join(to_hex(h));
        let to = self.own_dir.join(to_hex(h));
        if fs::rename(&from, &to).is_err() {
            return false;
        }
        if let Some(e) = self.cache.remove(h) {
            self.cache_bytes -= e.size;
            self.own_bytes += e.size;
            self.own.insert(*h, e.size);
        }
        true
    }

    /// Stores someone else's blob in the LRU cache after verifying it.
    /// Returns false if the bytes do not match `h` (nothing is stored).
    pub fn put_cached(&mut self, h: &BlobHash, bytes: &[u8]) -> std::io::Result<bool> {
        if blake3::hash(bytes).as_bytes() != h {
            return Ok(false);
        }
        if self.has(h) {
            return Ok(true);
        }
        write_atomic(&self.cache_dir.join(to_hex(h)), bytes)?;
        let t = self.tick();
        self.cache_bytes += bytes.len() as u64;
        self.cache.insert(
            *h,
            Entry {
                size: bytes.len() as u64,
                access: t,
            },
        );
        self.evict();
        Ok(true)
    }

    pub fn limit(&self) -> u64 {
        self.limit
    }

    pub fn set_limit(&mut self, limit: u64) {
        self.limit = limit;
        self.evict();
    }

    /// Removes least-recently-used cached blobs until within the limit.
    /// Pinned (own) blobs are never evicted.
    fn evict(&mut self) {
        if self.cache_bytes <= self.limit {
            return;
        }
        let mut order: Vec<(u64, BlobHash)> =
            self.cache.iter().map(|(h, e)| (e.access, *h)).collect();
        order.sort();
        for (_, h) in order {
            if self.cache_bytes <= self.limit {
                break;
            }
            if let Some(e) = self.cache.remove(&h) {
                self.cache_bytes -= e.size;
                let _ = fs::remove_file(self.cache_dir.join(to_hex(&h)));
            }
        }
    }

    pub fn usage(&self) -> BlobUsage {
        BlobUsage {
            own_bytes: self.own_bytes,
            cache_bytes: self.cache_bytes,
            limit_bytes: self.limit,
            own_count: self.own.len() as u32,
            cache_count: self.cache.len() as u32,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn blob(i: u32, n: usize) -> Vec<u8> {
        let mut v = i.to_le_bytes().to_vec();
        v.resize(n, (i % 251) as u8);
        v
    }

    fn h(b: &[u8]) -> BlobHash {
        *blake3::hash(b).as_bytes()
    }

    #[test]
    fn lru_respects_limit_and_never_evicts_own() {
        let dir = tempfile::tempdir().unwrap();
        let mut s = BlobStore::open(dir.path(), 10_000).unwrap();
        let own: Vec<_> = (0..5).map(|i| blob(1000 + i, 4_000)).collect();
        for b in &own {
            s.put_own(b).unwrap();
        }
        let cached: Vec<_> = (0..10).map(|i| blob(i, 3_000)).collect();
        for (i, b) in cached.iter().enumerate() {
            assert!(s.put_cached(&h(b), b).unwrap());
            assert!(s.usage().cache_bytes <= 10_000, "after {i}");
            // Keep blob 0 hot.
            assert!(s.get(&h(&cached[0])).is_some());
        }
        let u = s.usage();
        assert_eq!(u.own_bytes, 20_000);
        assert_eq!(u.cache_count, 3);
        for b in &own {
            assert_eq!(s.get(&h(b)).unwrap(), *b);
        }
        assert!(s.has(&h(&cached[0])), "recently used survives");
        assert!(s.has(&h(&cached[9])));
        assert!(!s.has(&h(&cached[1])));
        // Shrinking the limit evicts more, still never own.
        s.set_limit(0);
        assert_eq!(s.usage().cache_bytes, 0);
        assert_eq!(s.usage().own_bytes, 20_000);
        // Persisted across reopen.
        drop(s);
        let s = BlobStore::open(dir.path(), 10_000).unwrap();
        assert_eq!(s.usage().own_count, 5);
    }

    #[test]
    fn verification_pin_and_lru_across_reopen() {
        let dir = tempfile::tempdir().unwrap();
        let mut s = BlobStore::open(dir.path(), 1_000_000).unwrap();
        let a = blob(1, 100);
        let b = blob(2, 100);
        assert!(!s.put_cached(&h(&a), &b).unwrap(), "wrong bytes refused");
        assert!(!s.has(&h(&a)));
        assert!(s.put_cached(&h(&a), &a).unwrap());
        assert!(s.put_cached(&h(&b), &b).unwrap());
        assert!(s.get(&h(&a)).is_some()); // a newer than b now
        assert!(s.pin(&h(&b)));
        assert!(s.is_pinned(&h(&b)));
        assert_eq!(s.usage().own_bytes, 100);
        assert_eq!(s.usage().cache_bytes, 100);
        // Corrupt a cached file: get() drops it.
        fs::write(dir.path().join("cache").join(to_hex(&h(&a))), b"junk").unwrap();
        assert!(s.get(&h(&a)).is_none());
        assert!(!s.has(&h(&a)));
        // Stray files are ignored, temp files cleaned.
        fs::write(dir.path().join("cache").join("x.tmp"), b"t").unwrap();
        fs::write(dir.path().join("cache").join("notahash"), b"t").unwrap();
        let s = BlobStore::open(dir.path(), 1_000_000).unwrap();
        assert!(s.has(&h(&b)));
        assert!(!dir.path().join("cache").join("x.tmp").exists());
        assert_eq!(from_hex(&to_hex(&h(&a))), Some(h(&a)));
        assert_eq!(from_hex("zz"), None);
    }
}
