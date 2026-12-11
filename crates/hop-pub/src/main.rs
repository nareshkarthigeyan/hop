//! `hop-pub`: an always-on Hop peer. It stores and serves the feeds of its
//! members and their follows (a store-and-forward cache), auto-follows
//! anyone who accepts its multi-use invite, and prints that invite on start.
//!
//! A pub marks itself with `Profile { is_pub: true }`; clients ignore a pub's
//! follow edges when computing hops, so joining a pub never makes its
//! members two hops apart.

use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use anyhow::{Context, Result};
use clap::Parser;
use hop_core::{HopNode, NetConfig, NodeConfig, NodeOptions, RelayChoice};
use tracing::{error, info};

#[derive(Parser, Debug)]
#[command(
    name = "hop-pub",
    version = hop_core::VERSION,
    about = "Always-on Hop peer (store-and-forward cache)"
)]
struct Args {
    /// Where the pub keeps its identity and database.
    #[arg(long, env = "HOP_PUB_DIR", default_value = "./hop-pub-data")]
    data_dir: PathBuf,
    /// UDP address to listen on (QUIC). Open this port for direct connections.
    #[arg(long, env = "HOP_PUB_LISTEN", default_value = "0.0.0.0:7777")]
    listen: SocketAddr,
    /// Display name of the pub.
    #[arg(long, env = "HOP_PUB_NAME", default_value = "Hop pub")]
    name: String,
    /// Relays: "default" (n0 public relays), "none", or a relay URL.
    #[arg(long, env = "HOP_PUB_RELAY", default_value = "default")]
    relay: String,
    /// Disable n0 DNS/pkarr discovery (LAN/testing).
    #[arg(long)]
    no_dns: bool,
    /// Disable local-network discovery.
    #[arg(long)]
    no_mdns: bool,
    /// Maximum simultaneous inbound connections.
    #[arg(long, env = "HOP_PUB_MAX_INBOUND", default_value_t = 512)]
    max_inbound: usize,
    /// Seconds between status log lines.
    #[arg(long, default_value_t = 60)]
    status_every: u64,
    /// Bytes of members' images to keep (older ones are evicted first), in MB.
    #[arg(long, env = "HOP_PUB_IMAGE_CACHE_MB", default_value_t = 2048)]
    image_cache_mb: u64,
    /// Don't join the default pubs (a private pub nobody discovers).
    #[arg(long, env = "HOP_PUB_NO_DEFAULT_PUBS")]
    no_default_pubs: bool,
    /// Only accept members who have this pub's invite code (default: anyone
    /// may join by the pub's node id).
    #[arg(long, env = "HOP_PUB_INVITE_ONLY")]
    invite_only: bool,
    /// Most members accepted.
    #[arg(long, env = "HOP_PUB_MAX_MEMBERS", default_value_t = 100_000)]
    max_members: usize,
    /// Extra pubs to join (invite codes), repeatable.
    #[arg(long = "pub", env = "HOP_PUB_PEERS", value_delimiter = ',')]
    pubs: Vec<String>,
}

fn main() -> Result<()> {
    let args = Args::parse();
    tracing_subscriber::fmt()
        .with_env_filter(
            std::env::var("RUST_LOG").unwrap_or_else(|_| "info,iroh=warn,noq=warn".into()),
        )
        .init();

    let relay = match args.relay.as_str() {
        "default" => RelayChoice::Default,
        "none" | "disabled" => RelayChoice::Disabled,
        url => RelayChoice::Custom(vec![url.to_string()]),
    };
    let net = NetConfig {
        relay,
        n0_discovery: !args.no_dns,
        mdns: !args.no_mdns,
        bind_addr: Some(args.listen),
        max_inbound: args.max_inbound,
        max_outbound: 8,
        is_pub: true,
        open_joins: !args.invite_only,
        max_members: args.max_members,
        ..NetConfig::default()
    };
    // Join the default pubs (so they list this pub in their directory and
    // phones find it), plus any given with --pub.
    let mut pubs = args.pubs.clone();
    if !args.no_default_pubs {
        std::fs::create_dir_all(&args.data_dir).context("creating data dir")?;
        pubs.extend(
            hop_core::default_pubs_cached(&args.data_dir)
                .into_iter()
                .map(|p| p.invite),
        );
    }
    for code in &pubs {
        hop_core::parse_invite(code.clone()).context("bad --pub invite code")?;
    }
    std::fs::create_dir_all(&args.data_dir).context("creating data dir")?;
    let node = HopNode::open_with(
        &args.data_dir.to_string_lossy(),
        NodeConfig {
            pubs,
            relay_mode: true,
        },
        NodeOptions {
            net: Some(net),
            is_pub: true,
            pub_name: Some(args.name.clone()),
            image_cache_limit: Some(args.image_cache_mb.saturating_mul(1_000_000)),
            pub_maintenance_every: Some(Duration::from_secs(60)),
            jam_live_times: None,
        },
    )?;
    node.start()?;
    info!(feed = %node.feed_id(), listen = %args.listen, "hop-pub started");

    // Give the endpoint a moment to learn its relay and addresses so the
    // invite is as useful as possible.
    let t = Instant::now();
    while t.elapsed() < Duration::from_secs(10) {
        if node.status()?.relay_url.is_some() {
            break;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    let invite = node.pub_invite()?;
    println!(
        "\nHop pub invite (multi-use; share it or put it in clients' pub list):\n\n{invite}\n"
    );
    info!("invite: {invite}");
    info!(
        open = !args.invite_only,
        default_pubs = !args.no_default_pubs,
        "{}",
        if args.invite_only {
            "members need the invite code"
        } else {
            "anyone may join this pub by its node id"
        }
    );
    if let Some(seq) = node.own_fork() {
        error!(
            seq,
            "FORK: this pub's feed is forked: another machine runs the same identity. \
             Publishing is stopped. Stop the other instance and keep one data directory."
        );
    }

    let stop = Arc::new(AtomicBool::new(false));
    let s2 = stop.clone();
    ctrlc::set_handler(move || s2.store(true, Ordering::SeqCst)).context("signal handler")?;

    let mut last = Instant::now();
    while !stop.load(Ordering::SeqCst) {
        std::thread::sleep(Duration::from_millis(250));
        if last.elapsed() >= Duration::from_secs(args.status_every) {
            last = Instant::now();
            let s = node.status()?;
            let members = node.hops().map(|h| h.at(1).len()).unwrap_or(0);
            if let Some(seq) = node.own_fork() {
                error!(
                    seq,
                    "FORK: another machine is running this pub's identity; publishing stopped"
                );
            }
            info!(
                peers = s.peers,
                members,
                feeds = s.feeds,
                messages = s.messages,
                relay = s.relay_url.as_deref().unwrap_or("-"),
                "status"
            );
        }
    }
    info!("shutting down");
    node.stop();
    info!("bye");
    Ok(())
}
