//! money lane (#94): a node driven line by line on stdin, for file transfer tests across
//! builds (it compiles against older cores too, e.g. 0.9.1's, so a test can run one side old).
//!
//! `file_peer <data dir> <loopback|relay4|relay6> [relay url]`, then one command per line, one
//! answer line each:
//!
//! ```text
//! feed                          → my feed id
//! invite                        → an invite code
//! accept_invite <code>          → ok
//! follow <feed>                 → ok
//! friends <feed>                → ok once we're friends (waits up to 60 s)
//! offer <feed> <path>           → the offer id
//! take <feed> <dest>            → accepts their newest file offer; its id
//! state <id>                    → state done size direct
//! quit
//! ```

use std::io::BufRead;
use std::time::{Duration, Instant};

use hop_core::hop_net::iroh::address_lookup::MemoryLookup;
use hop_core::{HopNode, NetConfig, NodeConfig, NodeOptions, RelayChoice};

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let (dir, mode) = (&args[1], args[2].as_str());
    let local = NetConfig::local_test(MemoryLookup::new());
    let phone = NetConfig::default();
    let net = match mode {
        "loopback" => local,
        "relay4" | "relay6" => NetConfig {
            relay: RelayChoice::Custom(vec![args[3].clone()]),
            bind_addr: Some(if mode == "relay4" {
                "127.0.0.1:0".parse().unwrap()
            } else {
                "[::1]:0".parse().unwrap()
            }),
            dial_timeout: phone.dial_timeout,
            hello_timeout: phone.hello_timeout,
            write_timeout: phone.write_timeout,
            ..local
        },
        m => panic!("unknown mode {m}"),
    };
    let node = HopNode::open_with(
        dir,
        NodeConfig::default(),
        NodeOptions {
            net: Some(net),
            ..Default::default()
        },
    )
    .unwrap();
    node.start().unwrap();
    for line in std::io::stdin().lock().lines() {
        let line = line.unwrap();
        let mut w = line.split_whitespace();
        let cmd = w.next().unwrap_or("");
        let arg: Vec<String> = w.map(String::from).collect();
        let answer = match cmd {
            "feed" => node.feed_id(),
            "invite" => node.create_invite().unwrap(),
            "accept_invite" => node
                .accept_invite(arg[0].clone())
                .map(|_| "ok".into())
                .unwrap_or_else(|e| format!("error {e}")),
            "follow" => node
                .follow(arg[0].clone())
                .map(|_| "ok".into())
                .unwrap_or_else(|e| format!("error {e}")),
            "friends" => {
                let start = Instant::now();
                loop {
                    let theirs = hop_core::hop_proto::PublicKey::parse(&arg[0]).unwrap();
                    if node.head_seq(&theirs) > 0
                        && node.friends_count(node.feed_id()).ok().flatten() == Some(1)
                    {
                        break "ok".into();
                    }
                    if start.elapsed() > Duration::from_secs(60) {
                        break "error not friends".into();
                    }
                    std::thread::sleep(Duration::from_millis(100));
                }
            }
            "offer" => node
                .file_offer_path(
                    arg[0].clone(),
                    arg[1].clone(),
                    "doc.pdf".into(),
                    "application/pdf".into(),
                )
                .map(|v| v.id)
                .unwrap_or_else(|e| format!("error {e}")),
            "take" => {
                let start = Instant::now();
                loop {
                    let card = node
                        .chat_messages(arg[0].clone(), 50)
                        .unwrap_or_default()
                        .into_iter()
                        .filter(|i| i.app_card == Some(62) && !i.from_me)
                        .max_by_key(|i| i.ts)
                        .map(|i| i.id);
                    if let Some(card) = card {
                        break node
                            .file_accept_path(arg[0].clone(), card, arg[1].clone())
                            .map(|v| v.id)
                            .unwrap_or_else(|e| format!("error {e}"));
                    }
                    if start.elapsed() > Duration::from_secs(60) {
                        break "error no offer".into();
                    }
                    std::thread::sleep(Duration::from_millis(100));
                }
            }
            "state" => node
                .file_transfers()
                .into_iter()
                .find(|t| t.id == arg[0])
                .map(|t| format!("{} {} {} {:?}", t.state, t.done, t.size, t.direct))
                .unwrap_or_else(|| "none".into()),
            "quit" => break,
            other => format!("error unknown {other}"),
        };
        println!("{answer}");
    }
    node.stop();
}
