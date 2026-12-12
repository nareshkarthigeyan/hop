#![allow(dead_code)]

pub mod link;

use std::sync::Arc;
use std::time::{Duration, Instant};

use hop_core::hop_net::iroh::address_lookup::MemoryLookup;
use hop_core::{HopNode, NetConfig, NodeConfig, NodeOptions};

pub struct Net {
    pub lookup: MemoryLookup,
    pub dirs: Vec<tempfile::TempDir>,
}

impl Net {
    pub fn new() -> Self {
        let _ = tracing_subscriber::fmt()
            .with_env_filter(std::env::var("RUST_LOG").unwrap_or_else(|_| "warn".to_string()))
            .with_test_writer()
            .try_init();
        Net {
            lookup: MemoryLookup::new(),
            dirs: Vec::new(),
        }
    }

    pub fn opts(&self, is_pub: bool) -> NodeOptions {
        NodeOptions {
            net: Some(NetConfig::local_test(self.lookup.clone())),
            is_pub,
            pub_name: None,
            image_cache_limit: None,
            pub_maintenance_every: Some(Duration::from_secs(1)),
            jam_live_times: None,
        }
    }

    pub fn dir(&mut self) -> String {
        let d = tempfile::tempdir().unwrap();
        let p = d.path().to_string_lossy().to_string();
        self.dirs.push(d);
        p
    }

    /// A started node in a fresh directory.
    pub fn node(&mut self) -> Arc<HopNode> {
        let dir = self.dir();
        self.node_at(&dir, NodeConfig::default())
    }

    pub fn node_at(&self, dir: &str, config: NodeConfig) -> Arc<HopNode> {
        let n = HopNode::open_with(dir, config, self.opts(false)).unwrap();
        n.start().unwrap();
        n
    }

    pub fn pub_node(&mut self) -> Arc<HopNode> {
        let dir = self.dir();
        let n = HopNode::open_with(&dir, NodeConfig::default(), self.opts(true)).unwrap();
        n.start().unwrap();
        n
    }
}

/// Polls `f` until true or the timeout elapses. Returns elapsed time on success.
pub fn wait_until(timeout: Duration, mut f: impl FnMut() -> bool) -> Option<Duration> {
    let start = Instant::now();
    while start.elapsed() < timeout {
        if f() {
            return Some(start.elapsed());
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    if f() { Some(start.elapsed()) } else { None }
}

pub const T: Duration = Duration::from_secs(20);

pub fn has_post(n: &HopNode, feed: &str, text: &str) -> bool {
    n.posts_by(feed.to_string(), 100, None)
        .map(|v| v.iter().any(|p| p.text.as_deref() == Some(text)))
        .unwrap_or(false)
}

pub fn holds(n: &HopNode, other: &HopNode) -> bool {
    n.head_seq(&other.public_key()) > 0
}
