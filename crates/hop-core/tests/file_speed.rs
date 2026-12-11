//! money lane (#94): how fast a file goes from one phone to another, through the real offer,
//! accept and `hop/file/1` code, on two paths:
//!
//! - `direct`: both nodes on loopback (the link is the machine).
//! - `relay`: no direct path at all (one node speaks only IPv4, the other only IPv6), so every
//!   packet goes through a real `iroh-relay` process. Each node reaches the relay through a link
//!   with a one-way delay, a bandwidth cap per direction and a drop-free queue (a phone's
//!   network plus the relay's), so the relay path has a real round trip and a real bottleneck.
//!
//! Ignored by default (slow, and `relay` needs an `iroh-relay` 1.6 binary):
//!
//! ```text
//! HOP_RELAY_BIN=$(which iroh-relay) HOP_BENCH_OUT=/tmp/runs.jsonl \
//!   cargo test -p hop-core --test file_speed -- --ignored --nocapture
//! ```
//!
//! Knobs: `HOP_BENCH_PATHS` (`direct,relay`), `HOP_BENCH_SIZES` (bytes, comma separated),
//! `HOP_BENCH_ONE_WAY_MS` (per link, so the relayed round trip is four of them),
//! `HOP_BENCH_BW` (bytes per second per link direction), `HOP_BENCH_QUEUE` (bytes a link holds
//! beyond its bandwidth-delay product), `HOP_BENCH_RUNS`, `HOP_BENCH_LIMIT_S` (give up on a run).
//! Each run prints one JSON line (and appends it to `HOP_BENCH_OUT`).

mod common;

use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::process::{Child, Command};
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::sync_channel;
use std::time::{Duration, Instant};

use common::*;
use hop_core::{HopNode, NetConfig, NodeConfig, NodeOptions, RelayChoice};

fn env<T: std::str::FromStr>(k: &str, d: T) -> T {
    std::env::var(k)
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(d)
}

/// One direction of a link: bytes leave at `bw` bytes/s and arrive `one_way` later; the link
/// holds at most `cap` bytes (in flight plus queued), then the writer is pushed back on.
#[derive(Clone, Copy, Debug)]
struct Link {
    one_way: Duration,
    bw: f64,
    cap: usize,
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
fn link_proxy(l: TcpListener, target: SocketAddr, link: Link) {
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

fn free_port() -> u16 {
    TcpListener::bind("127.0.0.1:0")
        .unwrap()
        .local_addr()
        .unwrap()
        .port()
}

/// A real `iroh-relay` (HTTP only, no QUIC address discovery: like Hop's own relay).
struct Relay {
    child: Child,
    _dir: tempfile::TempDir,
    port: u16,
}

impl Relay {
    fn start(bin: &str, public_url: &str) -> Relay {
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

/// Counts the core's "will retry" lines (each is one failed attempt: a reconnect and a back-off).
struct Retries;
static RETRIES: AtomicUsize = AtomicUsize::new(0);

impl<S: tracing::Subscriber> tracing_subscriber::Layer<S> for Retries {
    fn on_event(&self, e: &tracing::Event<'_>, _: tracing_subscriber::layer::Context<'_, S>) {
        struct Msg(bool);
        impl tracing::field::Visit for Msg {
            fn record_debug(&mut self, f: &tracing::field::Field, v: &dyn std::fmt::Debug) {
                if f.name() == "message" && format!("{v:?}").contains("will retry") {
                    self.0 = true;
                }
            }
        }
        let mut m = Msg(false);
        e.record(&mut m);
        if m.0 {
            RETRIES.fetch_add(1, Ordering::Relaxed);
        }
    }
}

fn init_tracing() {
    use tracing_subscriber::prelude::*;
    use tracing_subscriber::{EnvFilter, filter::Targets};
    let _ = tracing_subscriber::registry()
        .with(Retries.with_filter(Targets::new().with_target("hop_core", tracing::Level::DEBUG)))
        .with(
            tracing_subscriber::fmt::layer()
                .with_test_writer()
                .with_filter(EnvFilter::new(
                    std::env::var("RUST_LOG").unwrap_or_else(|_| "warn".into()),
                )),
        )
        .try_init();
}

fn test_file(len: usize, seed: u32) -> Vec<u8> {
    // Incompressible (xorshift), like a PDF's or a video's compressed streams.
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

fn friends(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    assert!(
        wait_until(Duration::from_secs(60), || holds(a, b)
            && holds(b, a)
            && a.friends_count(a.feed_id()).unwrap() == Some(1)
            && b.friends_count(b.feed_id()).unwrap() == Some(1))
        .is_some(),
        "friends"
    );
}

fn offer_cards(n: &HopNode, chat: &str) -> Vec<String> {
    n.chat_messages(chat.to_string(), 200)
        .unwrap_or_default()
        .into_iter()
        .filter(|i| i.app_card == Some(62))
        .map(|i| i.id)
        .collect()
}

fn view(n: &HopNode, id: &str) -> Option<hop_core::FileTransferView> {
    n.file_transfers().into_iter().find(|t| t.id == id)
}

/// Offline discovery (the shared lookup) and a quick peer manager, but a phone's handshake and
/// write timeouts: a slow link must meet the same deadlines it meets on a phone.
fn phone_like(net: &Net, bind: &str) -> NetConfig {
    let phone = NetConfig::default();
    NetConfig {
        bind_addr: Some(bind.parse().unwrap()),
        dial_timeout: phone.dial_timeout,
        hello_timeout: phone.hello_timeout,
        write_timeout: phone.write_timeout,
        ..NetConfig::local_test(net.lookup.clone())
    }
}

struct Pair {
    a: Arc<HopNode>,
    b: Arc<HopNode>,
    _net: Net,
    _relay: Option<Relay>,
}

fn pair(path: &str) -> Pair {
    let mut net = Net::new();
    let (a_dir, b_dir) = (net.dir(), net.dir());
    let (relay, a_cfg, b_cfg) = match path {
        "direct" => (
            None,
            NetConfig::local_test(net.lookup.clone()),
            NetConfig::local_test(net.lookup.clone()),
        ),
        "relay" => {
            let bin = std::env::var("HOP_RELAY_BIN").expect("HOP_RELAY_BIN: an iroh-relay 1.6");
            let one_way = Duration::from_millis(env("HOP_BENCH_ONE_WAY_MS", 40));
            let bw: f64 = env("HOP_BENCH_BW", 1_250_000.0);
            let queue: usize = env("HOP_BENCH_QUEUE", 256 * 1024);
            let link = Link {
                one_way,
                bw,
                cap: (bw * one_way.as_secs_f64()) as usize + queue,
            };
            // The proxy is the relay's public URL (what clients dial, and what it signs for).
            let front = TcpListener::bind("127.0.0.1:0").unwrap();
            let url = format!("http://{}/", front.local_addr().unwrap());
            let relay = Relay::start(&bin, &url);
            link_proxy(front, ([127, 0, 0, 1], relay.port).into(), link);
            let cfg = |bind: &str| NetConfig {
                relay: RelayChoice::Custom(vec![url.clone()]),
                ..phone_like(&net, bind)
            };
            // Different address families: no direct path can exist, only the relay.
            (Some(relay), cfg("127.0.0.1:0"), cfg("[::1]:0"))
        }
        // A relay out on the internet (`HOP_BENCH_RELAY_URL`, or iroh's default relays), still
        // with no direct path: what two phones that can't hole-punch get.
        "internet" => {
            let relay = match std::env::var("HOP_BENCH_RELAY_URL") {
                Ok(url) => RelayChoice::Custom(vec![url]),
                Err(_) => RelayChoice::Default,
            };
            let cfg = |bind: &str| NetConfig {
                relay: relay.clone(),
                ..phone_like(&net, bind)
            };
            (None, cfg("127.0.0.1:0"), cfg("[::1]:0"))
        }
        other => panic!("unknown path {other}"),
    };
    let open = |dir: &str, cfg: NetConfig| {
        let n = HopNode::open_with(
            dir,
            NodeConfig::default(),
            NodeOptions {
                net: Some(cfg),
                ..net.opts(false)
            },
        )
        .unwrap();
        n.start().unwrap();
        n
    };
    let a = open(&a_dir, a_cfg);
    let b = open(&b_dir, b_cfg);
    friends(&a, &b);
    Pair {
        a,
        b,
        _net: net,
        _relay: relay,
    }
}

/// Offers `size` bytes from A to B, accepts, and times accept → done.
fn run_one(p: &Pair, path: &str, size: usize, seed: u32) -> String {
    let work = tempfile::tempdir().unwrap();
    let src = work.path().join("doc.pdf");
    let data = test_file(size, seed);
    std::fs::write(&src, &data).unwrap();
    let before = offer_cards(&p.b, &p.a.feed_id());
    let offer =
        p.a.file_offer_path(
            p.b.feed_id(),
            src.to_string_lossy().into(),
            "doc.pdf".into(),
            "application/pdf".into(),
        )
        .unwrap();
    let mut card = None;
    assert!(
        wait_until(Duration::from_secs(60), || {
            card = offer_cards(&p.b, &p.a.feed_id())
                .into_iter()
                .find(|c| !before.contains(c));
            card.is_some()
        })
        .is_some(),
        "the offer arrives"
    );
    let dest = work.path().join("in.pdf");
    RETRIES.store(0, Ordering::Relaxed);
    let limit = Duration::from_secs(env("HOP_BENCH_LIMIT_S", 600));
    let t0 = Instant::now();
    p.b.file_accept_path(p.a.feed_id(), card.unwrap(), dest.to_string_lossy().into())
        .unwrap();
    let (mut first, mut direct, mut relayed, mut last) = (None, 0u32, 0u32, None);
    let mut speeds = Vec::new();
    while t0.elapsed() < limit {
        let v = view(&p.b, &offer.id);
        if let Some(v) = &v {
            if first.is_none() && v.done > 0 {
                first = Some(t0.elapsed());
            }
            match v.direct {
                Some(true) => direct += 1,
                Some(false) => relayed += 1,
                None => {}
            }
            if v.bytes_per_sec > 0 {
                speeds.push(v.bytes_per_sec);
            }
            if matches!(v.state.as_str(), "done" | "failed" | "cancelled") {
                last = Some(v.clone());
                break;
            }
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    let secs = t0.elapsed().as_secs_f64();
    let state = last.as_ref().map(|v| v.state.clone());
    let ok = state.as_deref() == Some("done") && std::fs::read(&dest).ok() == Some(data);
    if !ok {
        let _ = p.b.file_cancel(offer.id.clone());
    }
    let shown = speeds.iter().copied().max().unwrap_or(0);
    let line = format!(
        "{{\"build\":\"{}\",\"path\":\"{path}\",\"relay\":\"{}\",\"one_way_ms\":{},\"bw\":{},\"size\":{size},\
         \"ok\":{ok},\"state\":\"{}\",\"secs\":{secs:.3},\"first_byte_s\":{:.3},\
         \"mb_per_s\":{:.3},\"retries\":{},\"direct_samples\":{direct},\
         \"relay_samples\":{relayed},\"max_shown_bps\":{shown}}}",
        std::env::var("HOP_BENCH_BUILD").unwrap_or_default(),
        match path {
            "relay" => "local".to_string(),
            "internet" => std::env::var("HOP_BENCH_RELAY_URL").unwrap_or_else(|_| "n0".into()),
            _ => String::new(),
        },
        if path == "relay" {
            env("HOP_BENCH_ONE_WAY_MS", 40u64)
        } else {
            0
        },
        if path == "relay" {
            env("HOP_BENCH_BW", 1_250_000u64)
        } else {
            0
        },
        state.unwrap_or_else(|| "timeout".into()),
        first.map(|d| d.as_secs_f64()).unwrap_or(-1.0),
        size as f64 / secs / 1e6,
        RETRIES.load(Ordering::Relaxed),
    );
    println!("{line}");
    if let Ok(out) = std::env::var("HOP_BENCH_OUT") {
        let mut f = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(out)
            .unwrap();
        writeln!(f, "{line}").unwrap();
    }
    line
}

#[test]
#[ignore = "benchmark: run with --ignored (relay needs HOP_RELAY_BIN)"]
fn file_speed() {
    init_tracing();
    let paths = std::env::var("HOP_BENCH_PATHS").unwrap_or_else(|_| "direct,relay".into());
    let sizes: Vec<usize> = std::env::var("HOP_BENCH_SIZES")
        .unwrap_or_else(|_| "2411724,52428800".into())
        .split(',')
        .filter_map(|s| s.trim().parse().ok())
        .collect();
    let runs = env("HOP_BENCH_RUNS", 1u32);
    for path in paths.split(',').map(str::trim) {
        let p = pair(path);
        for r in 0..runs {
            for &size in &sizes {
                run_one(&p, path, size, r * 7 + size as u32);
            }
        }
    }
}
