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

use std::io::Write;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::{Duration, Instant};

use common::link::{Link, Relay, env, phone_like, test_file};
use common::*;
use hop_core::{HopNode, NetConfig, NodeConfig, NodeOptions, RelayChoice};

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
            let link = Link::from_env();
            let (relay, url) = Relay::behind(&link);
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
