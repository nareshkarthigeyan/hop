//! money lane (#94): file transfer between this build and another one (0.9.1's, say), both
//! ways, through a real relay behind a modelled link: a fast one and a slow one. The other build
//! runs as its own process, its `file_peer` example. Ignored by default (it needs that binary and
//! an `iroh-relay` 1.6):
//!
//! ```text
//! git worktree add --detach /tmp/hop-091 v0.9.1 && cp crates/hop-core/examples/file_peer.rs \
//!   /tmp/hop-091/crates/hop-core/examples/ && (cd /tmp/hop-091 && cargo build -p hop-core \
//!   --example file_peer)
//! HOP_PEER_OLD=<its target>/debug/examples/file_peer HOP_RELAY_BIN=$(which iroh-relay) \
//!   cargo test -p hop-core --test file_interop -- --ignored --nocapture
//! ```

mod common;

use std::io::{BufRead, BufReader, Write};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::mpsc::{Receiver, channel};
use std::time::{Duration, Instant};

use common::link::{Link, Relay, phone_like, test_file};
use common::*;
use hop_core::{HopNode, NetConfig, NodeConfig, NodeOptions, RelayChoice};

/// The other build, answering one line per command (see `examples/file_peer.rs`).
struct Peer {
    child: Child,
    stdin: ChildStdin,
    lines: Receiver<String>,
    _dir: tempfile::TempDir,
}

impl Peer {
    fn start(bin: &str, url: &str) -> Peer {
        let dir = tempfile::tempdir().unwrap();
        let mut child = Command::new(bin)
            .arg(dir.path())
            .arg("relay4")
            .arg(url)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .expect("HOP_PEER_OLD runs");
        let stdin = child.stdin.take().unwrap();
        let out = BufReader::new(child.stdout.take().unwrap());
        let (tx, lines) = channel();
        std::thread::spawn(move || {
            for l in out.lines().map_while(Result::ok) {
                if tx.send(l).is_err() {
                    break;
                }
            }
        });
        Peer {
            child,
            stdin,
            lines,
            _dir: dir,
        }
    }

    fn ask(&mut self, line: &str) -> String {
        writeln!(self.stdin, "{line}").unwrap();
        self.lines
            .recv_timeout(Duration::from_secs(90))
            .unwrap_or_else(|_| panic!("the other build answers {line:?}"))
    }
}

impl Drop for Peer {
    fn drop(&mut self) {
        let _ = writeln!(self.stdin, "quit");
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

fn newest_card(n: &HopNode, chat: &str) -> Option<String> {
    n.chat_messages(chat.to_string(), 50)
        .ok()?
        .into_iter()
        .filter(|i| i.app_card == Some(62) && !i.from_me)
        .max_by_key(|i| i.ts)
        .map(|i| i.id)
}

/// Sends 2.3 MB each way between the other build and this one over `link`, and checks each
/// arrives identical within `limit`.
fn both_ways(old_bin: &str, link: Link, limit: Duration) {
    let (_relay, url) = Relay::behind(&link);
    let mut old = Peer::start(old_bin, &url);
    let mut net = Net::new();
    let dir = net.dir();
    let me = HopNode::open_with(
        &dir,
        NodeConfig::default(),
        NodeOptions {
            net: Some(NetConfig {
                relay: RelayChoice::Custom(vec![url.clone()]),
                // IPv6 only, the other build IPv4 only: everything goes through the relay.
                ..phone_like(&net, "[::1]:0")
            }),
            ..net.opts(false)
        },
    )
    .unwrap();
    me.start().unwrap();

    let old_feed = old.ask("feed");
    me.accept_invite(old.ask("invite")).unwrap();
    assert_eq!(old.ask(&format!("follow {}", me.feed_id())), "ok");
    assert_eq!(old.ask(&format!("friends {}", me.feed_id())), "ok");
    let old_key = hop_core::hop_proto::PublicKey::parse(&old_feed).unwrap();
    assert!(
        wait_until(Duration::from_secs(60), || me.head_seq(&old_key) > 0
            && me.friends_count(me.feed_id()).unwrap() == Some(1))
        .is_some(),
        "friends"
    );
    let work = tempfile::tempdir().unwrap();
    let size = 2_411_724;

    // The other build sends, this one receives.
    let data = test_file(size, 1);
    let src = work.path().join("from-old.pdf");
    std::fs::write(&src, &data).unwrap();
    let id = old.ask(&format!("offer {} {}", me.feed_id(), src.display()));
    assert!(!id.starts_with("error"), "{id}");
    assert!(wait_until(T, || newest_card(&me, &old_feed).is_some()).is_some());
    let dest = work.path().join("in-new.pdf");
    let t0 = Instant::now();
    me.file_accept_path(
        old_feed.clone(),
        newest_card(&me, &old_feed).unwrap(),
        dest.to_string_lossy().into(),
    )
    .unwrap();
    let done = wait_until(limit, || {
        me.file_transfers()
            .iter()
            .any(|t| t.id == id && t.state == "done")
    });
    println!(
        "old sends, new receives over {link:?}: {:?}",
        done.map(|_| t0.elapsed())
    );
    assert!(done.is_some(), "this build received from the other");
    assert_eq!(std::fs::read(&dest).unwrap(), data);

    // This build sends, the other receives.
    let data = test_file(size, 2);
    let src = work.path().join("from-new.pdf");
    std::fs::write(&src, &data).unwrap();
    let offer = me
        .file_offer_path(
            old_feed.clone(),
            src.to_string_lossy().into(),
            "from-new.pdf".into(),
            "application/pdf".into(),
        )
        .unwrap();
    let dest = work.path().join("in-old.pdf");
    let t0 = Instant::now();
    let id = old.ask(&format!("take {} {}", me.feed_id(), dest.display()));
    assert_eq!(id, offer.id);
    let done = wait_until(limit, || {
        old.ask(&format!("state {id}")).starts_with("done ")
    });
    println!(
        "new sends, old receives over {link:?}: {:?}",
        done.map(|_| t0.elapsed())
    );
    assert!(done.is_some(), "the other build received from this one");
    assert_eq!(std::fs::read(&dest).unwrap(), data);
}

#[test]
#[ignore = "needs HOP_PEER_OLD (another build's file_peer) and HOP_RELAY_BIN"]
fn files_cross_builds_both_ways() {
    let old = std::env::var("HOP_PEER_OLD").expect("HOP_PEER_OLD");
    // 10 Mbit/s with a 160 ms round trip: a few seconds.
    both_ways(&old, Link::new(40, 1_250_000.0, 256 * 1024), T);
    // 40 KB/s: about 60 s of bytes. 0.9.1 to 0.9.1 took 126 s here (two of its 60 s
    // deadlines ran out); each way must now take well under that.
    both_ways(
        &old,
        Link::new(40, 40_000.0, 256 * 1024),
        Duration::from_secs(100),
    );
}
