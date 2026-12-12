//! money lane (#94): links and a relay for file transfer tests across real paths.

use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::process::{Child, Command};
use std::sync::mpsc::sync_channel;
use std::time::{Duration, Instant};

use hop_core::NetConfig;

use super::{Net, T, wait_until};

pub fn env<T: std::str::FromStr>(k: &str, d: T) -> T {
    std::env::var(k)
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(d)
}

/// One direction of a link: bytes leave at `bw` bytes/s and arrive `one_way` later; the link
/// holds at most `cap` bytes (in flight plus queued), then the writer is pushed back on.
#[derive(Clone, Copy, Debug)]
pub struct Link {
    pub one_way: Duration,
    pub bw: f64,
    pub cap: usize,
}

fn pump(mut from: TcpStream, mut to: TcpStream, link: Link) {
    const PIECE: usize = 16 * 1024;
    let (tx, rx) = sync_channel::<(Instant, Vec<u8>)>((link.cap / PIECE).max(4));
    std::thread::spawn(move || {
        let mut buf = vec![0u8; PIECE];
        while let Ok(n) = from.read(&mut buf) {
            if n == 0 || tx.send((Instant::now(), buf[..n].to_vec())).is_err() {
                break;
            }
        }
    });
    std::thread::spawn(move || {
        let mut free = Instant::now();
        while let Ok((arrived, bytes)) = rx.recv() {
            free = free.max(arrived) + Duration::from_secs_f64(bytes.len() as f64 / link.bw);
            let due = free + link.one_way;
            let now = Instant::now();
            if due > now {
                std::thread::sleep(due - now);
            }
            if to.write_all(&bytes).is_err() {
                break;
            }
        }
        let _ = to.shutdown(std::net::Shutdown::Write);
    });
}

/// A TCP proxy on `l` to `target` that puts `link` on both directions of every connection.
pub fn link_proxy(l: TcpListener, target: SocketAddr, link: Link) {
    std::thread::spawn(move || {
        for c in l.incoming().flatten() {
            let Ok(s) = TcpStream::connect(target) else {
                continue;
            };
            let _ = c.set_nodelay(true);
            let _ = s.set_nodelay(true);
            pump(c.try_clone().unwrap(), s.try_clone().unwrap(), link);
            pump(s, c, link);
        }
    });
}

pub fn free_port() -> u16 {
    TcpListener::bind("127.0.0.1:0")
        .unwrap()
        .local_addr()
        .unwrap()
        .port()
}

/// A real `iroh-relay` (HTTP only, no QUIC address discovery: like Hop's own relay).
pub struct Relay {
    child: Child,
    _dir: tempfile::TempDir,
    port: u16,
}

impl Relay {
    pub fn start(bin: &str, public_url: &str) -> Relay {
        let dir = tempfile::tempdir().unwrap();
        let port = free_port();
        let cfg = dir.path().join("relay.toml");
        std::fs::write(
            &cfg,
            format!(
                "enable_relay = true\nhttp_bind_addr = \"127.0.0.1:{port}\"\n\
                 enable_quic_addr_discovery = false\nenable_metrics = false\n\
                 relay_urls = [\"{public_url}\"]\n"
            ),
        )
        .unwrap();
        let child = Command::new(bin)
            .arg("-c")
            .arg(&cfg)
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .spawn()
            .expect("HOP_RELAY_BIN runs");
        assert!(
            wait_until(T, || TcpStream::connect(("127.0.0.1", port)).is_ok()).is_some(),
            "the relay listens"
        );
        Relay {
            child,
            _dir: dir,
            port,
        }
    }
}

impl Drop for Relay {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

impl Link {
    /// `HOP_BENCH_ONE_WAY_MS` (40), `HOP_BENCH_BW` (bytes/s, 1.25 MB/s) and `HOP_BENCH_QUEUE`
    /// (bytes held beyond the bandwidth-delay product, 256 KiB).
    pub fn from_env() -> Link {
        Link::new(
            env("HOP_BENCH_ONE_WAY_MS", 40),
            env("HOP_BENCH_BW", 1_250_000.0),
            env("HOP_BENCH_QUEUE", 256 * 1024),
        )
    }

    pub fn new(one_way_ms: u64, bw: f64, queue: usize) -> Link {
        let one_way = Duration::from_millis(one_way_ms);
        Link {
            one_way,
            bw,
            cap: (bw * one_way.as_secs_f64()) as usize + queue,
        }
    }
}

impl Relay {
    /// `HOP_RELAY_BIN` behind `link`: the relay and the URL clients use.
    pub fn behind(link: &Link) -> (Relay, String) {
        let bin = std::env::var("HOP_RELAY_BIN").expect("HOP_RELAY_BIN: an iroh-relay 1.6");
        // The proxy is the relay's public URL (what clients dial, and what it signs for).
        let front = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/", front.local_addr().unwrap());
        let relay = Relay::start(&bin, &url);
        link_proxy(front, ([127, 0, 0, 1], relay.port).into(), *link);
        (relay, url)
    }
}

/// Incompressible bytes (xorshift), like a PDF's or a video's compressed streams.
pub fn test_file(len: usize, seed: u32) -> Vec<u8> {
    let mut out = Vec::with_capacity(len);
    let mut x = seed.wrapping_mul(2_654_435_761).max(1);
    while out.len() < len {
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        out.extend_from_slice(&x.to_le_bytes());
    }
    out.truncate(len);
    out
}

/// Offline discovery (the shared lookup) and a quick peer manager, but a phone's handshake and
/// write timeouts: a slow link must meet the same deadlines it meets on a phone.
pub fn phone_like(net: &Net, bind: &str) -> NetConfig {
    let phone = NetConfig::default();
    NetConfig {
        bind_addr: Some(bind.parse().unwrap()),
        dial_timeout: phone.dial_timeout,
        hello_timeout: phone.hello_timeout,
        write_timeout: phone.write_timeout,
        ..NetConfig::local_test(net.lookup.clone())
    }
}
