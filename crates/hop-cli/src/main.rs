//! `hop`: command-line client for local testing, plus an in-process
//! multi-node simulator (`hop sim`).

mod sim;

use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail};
use clap::{Parser, Subcommand};
use hop_core::{
    HopNode, ImageInput, NetConfig, NodeConfig, NodeOptions, PostView, ProfileView, RelayChoice,
};

#[derive(Parser)]
#[command(
    name = "hop",
    version = hop_core::VERSION,
    about = "Hop: a social network with no servers"
)]
struct Cli {
    /// Data directory (identity + database).
    #[arg(long, env = "HOP_DIR", global = true)]
    data_dir: Option<PathBuf>,
    /// Pub invite codes to use as sync peers (repeatable), in addition to the
    /// default pubs.
    #[arg(long = "pub", global = true)]
    pubs: Vec<String>,
    /// Don't use the default pubs listed in the repository's pubs.json.
    #[arg(long, global = true)]
    no_default_pubs: bool,
    /// LAN only: no public relays and no DNS discovery (mDNS still on).
    #[arg(long, global = true)]
    lan: bool,
    #[command(subcommand)]
    cmd: Cmd,
}

#[derive(Subcommand)]
enum Cmd {
    /// Create an identity (or show the existing one).
    Init {
        /// Restore from a 24-word mnemonic instead of creating a new identity.
        #[arg(long)]
        restore: Option<String>,
    },
    /// Show my feed id, handle and name.
    Id {
        /// Also print the 24-word backup.
        #[arg(long)]
        mnemonic: bool,
    },
    /// Publish a post.
    Post {
        text: String,
        #[arg(long)]
        quote: Option<String>,
    },
    /// Reply to a post.
    Reply { id: String, text: String },
    /// Like a post.
    Like { id: String },
    /// Follow a feed (`@...`).
    Follow { feed: String },
    /// Unfollow a feed.
    Unfollow { feed: String },
    /// Home timeline (hops 0..1), or the network timeline (hop 2).
    Timeline {
        #[arg(long)]
        network: bool,
        #[arg(long, default_value_t = 20)]
        limit: u32,
    },
    /// Show a profile (mine by default).
    Profile {
        feed: Option<String>,
        /// Set my display name.
        #[arg(long)]
        name: Option<String>,
        /// Set my bio.
        #[arg(long)]
        bio: Option<String>,
    },
    /// Print an invite code (starts networking briefly to learn addresses).
    Invite,
    /// Accept an invite code.
    Accept { code: String },
    /// Send a direct message.
    Dm { feed: String, text: String },
    /// List conversations, or the messages with one feed.
    Inbox { feed: Option<String> },
    /// Run the node until Ctrl-C, syncing continuously.
    Run {
        /// Print status every N seconds.
        #[arg(long, default_value_t = 10)]
        every: u64,
        /// Read commands from stdin while running (one per line; `help` lists
        /// them). Lets scripts drive a live node: `tail -f cmds | hop run --control`.
        #[arg(long)]
        control: bool,
    },
    /// In-process multi-node simulation and convergence eval.
    Sim(sim::SimArgs),
}

fn data_dir(cli: &Cli) -> Result<PathBuf> {
    if let Some(d) = &cli.data_dir {
        return Ok(d.clone());
    }
    let home = std::env::var_os("HOME").context("no HOME; pass --data-dir")?;
    Ok(PathBuf::from(home).join(".hop"))
}

fn options(cli: &Cli) -> NodeOptions {
    let net = cli.lan.then(|| NetConfig {
        relay: RelayChoice::Disabled,
        n0_discovery: false,
        mdns: true,
        ..NetConfig::default()
    });
    NodeOptions {
        net,
        ..NodeOptions::default()
    }
}

fn pub_codes(cli: &Cli) -> Vec<String> {
    let mut pubs = cli.pubs.clone();
    if !cli.no_default_pubs {
        let dir = data_dir(cli).unwrap_or_else(|_| PathBuf::from("."));
        pubs.extend(
            hop_core::default_pubs_cached(&dir)
                .into_iter()
                .map(|p| p.invite),
        );
    }
    pubs.dedup();
    pubs
}

/// `2026-12-08 14:03 UTC (5 min ago)`.
fn human_time(ts_ms: i64) -> String {
    let secs = ts_ms.div_euclid(1000);
    let days = secs.div_euclid(86_400);
    let rem = secs.rem_euclid(86_400);
    // Civil date from days since 1970-01-01 (Howard Hinnant's algorithm).
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(secs);
    let ago = now - secs;
    let rel = match ago {
        i64::MIN..=-60 => "in the future".to_string(),
        -59..=59 => "just now".to_string(),
        60..=3599 => format!("{} min ago", ago / 60),
        3600..=86_399 => format!("{} h ago", ago / 3600),
        _ => format!("{} d ago", ago / 86_400),
    };
    format!(
        "{y:04}-{m:02}-{d:02} {:02}:{:02} UTC ({rel})",
        rem / 3600,
        (rem % 3600) / 60
    )
}

fn open(cli: &Cli) -> Result<Arc<HopNode>> {
    let dir = data_dir(cli)?;
    let config = NodeConfig {
        pubs: pub_codes(cli),
        relay_mode: true,
    };
    Ok(HopNode::open_with(
        &dir.to_string_lossy(),
        config,
        options(cli),
    )?)
}

fn name(p: &ProfileView) -> String {
    match &p.display_name {
        Some(d) => format!("{d} (@{})", p.handle),
        None => format!("{} (@{})", p.generated_name, p.handle),
    }
}

fn print_post(p: &PostView) {
    if let Some(r) = &p.reposted_by {
        println!("  ↻ reposted by {}", name(r));
    }
    println!("{}  · {}", name(&p.author), human_time(p.ts));
    if let Some(h) = &p.reply_to_handle {
        println!("  replying to @{h}");
    }
    println!("  {}", p.text.as_deref().unwrap_or("[deleted]"));
    if let Some(q) = &p.quote {
        println!(
            "  ┃ {}: {}",
            name(&q.author),
            q.text.as_deref().unwrap_or("[deleted]")
        );
    }
    println!(
        "  ♥ {}  ↩ {}  ↻ {}   {}",
        p.like_count, p.reply_count, p.repost_count, p.id
    );
    println!();
}

/// Starts networking and waits until we have a relay or a peer (or timeout).
fn start_and_settle(node: &HopNode, wait: Duration) -> Result<()> {
    node.start()?;
    let t = Instant::now();
    while t.elapsed() < wait {
        let s = node.status()?;
        if s.relay_url.is_some() || s.peers > 0 {
            break;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    Ok(())
}

/// One line per post for scripts: `post <id> <author> <likes> <replies> <text>`.
fn post_line(p: &PostView) -> String {
    format!(
        "post {} {} {} {} {}",
        p.id,
        p.author.feed,
        p.like_count,
        p.reply_count,
        p.text.as_deref().unwrap_or("[deleted]").replace('\n', " ")
    )
}

/// Executes one `hop run --control` command. Returns false on `quit`.
fn control_command(node: &HopNode, line: &str) -> Result<bool> {
    let (cmd, rest) = line.split_once(' ').unwrap_or((line, ""));
    let rest = rest.trim();
    let arg2 = || -> Result<(String, String)> {
        let (a, b) = rest.split_once(' ').context("needs two arguments")?;
        Ok((a.to_string(), b.trim().to_string()))
    };
    match cmd {
        "" => {}
        "help" => println!(
            "commands: post TEXT | postimg FILE PREVIEW W H TEXT | reply ID TEXT | like ID | follow FEED | unfollow FEED | \
             block FEED | unblock FEED | name TEXT | invite | accept CODE | dm FEED TEXT | \
             inbox FEED | timeline | network | hops | status | groups | \
             gcreate NAME FEED[,FEED…] | gsend GROUP TEXT | gmsgs GROUP | gadd GROUP FEED | \
             gremove GROUP FEED | grename GROUP NAME | gleave GROUP | gpromote GROUP FEED | \
             gdemote GROUP FEED | gowner GROUP FEED | gdesc GROUP TEXT | \
             gsettings GROUP add|edit|announce|none[,…] | pubs | \
             chat CHAT | receipts CHAT ID | unread | \
             call FEED [video] | answer CALL | hangup CALL | quit"
        ),
        "post" => println!("posted {}", node.post(rest.to_string(), None, None)?.id),
        "postimg" => {
            // postimg FILE PREVIEW W H TEXT: one image (PNG/JPEG/WebP ≤ 200 KiB) plus its tiny
            // preview (≤ 1200 bytes), as the app would encode them.
            let mut it = rest.splitn(5, ' ');
            let (Some(file), Some(preview), Some(w), Some(h)) =
                (it.next(), it.next(), it.next(), it.next())
            else {
                bail!("usage: postimg FILE PREVIEW W H TEXT");
            };
            let text = it.next().unwrap_or("").trim().to_string();
            let mime = match file
                .rsplit('.')
                .next()
                .map(str::to_ascii_lowercase)
                .as_deref()
            {
                Some("png") => "image/png",
                Some("jpg" | "jpeg") => "image/jpeg",
                Some("webp") => "image/webp",
                _ => bail!("image must be .png, .jpg or .webp"),
            };
            let image = ImageInput {
                data: std::fs::read(file).with_context(|| format!("reading {file}"))?,
                preview: std::fs::read(preview).with_context(|| format!("reading {preview}"))?,
                width: w.parse().context("width")?,
                height: h.parse().context("height")?,
                mime: mime.to_string(),
            };
            println!(
                "posted {}",
                node.post_with_images(text, None, None, vec![image])?.id
            );
        }
        "reply" => {
            let (id, text) = arg2()?;
            println!("posted {}", node.post(text, Some(id), None)?.id);
        }
        "like" => {
            node.like(rest.to_string())?;
            println!("ok like");
        }
        "follow" => {
            node.follow(rest.to_string())?;
            println!("ok follow");
        }
        "unfollow" => {
            node.unfollow(rest.to_string())?;
            println!("ok unfollow");
        }
        "block" => {
            node.block(rest.to_string())?;
            println!("ok block");
        }
        "unblock" => {
            node.unblock(rest.to_string())?;
            println!("ok unblock");
        }
        "name" => {
            let me = node.me()?;
            node.set_profile(Some(rest.to_string()), me.bio)?;
            println!("ok name");
        }
        "invite" => println!("invite {}", node.create_invite()?),
        "accept" => println!("accepted {}", node.accept_invite(rest.to_string())?.feed),
        "dm" => {
            let (feed, text) = arg2()?;
            println!("sent {}", node.send_message(feed, text)?.id);
        }
        "inbox" => {
            for m in node.messages(rest.to_string(), 100)? {
                println!("msg {} {}", if m.from_me { "me" } else { "them" }, m.text);
            }
            println!("end inbox");
        }
        "timeline" | "network" => {
            let posts = if cmd == "network" {
                node.network_timeline(100, None)?
            } else {
                node.home_timeline(100, None)?
            };
            for p in &posts {
                println!("{}", post_line(p));
            }
            println!("end {cmd}");
        }
        "hops" => {
            let hops = node.hops()?;
            for h in 0..=2u8 {
                for f in hops.at(h) {
                    println!("hop {h} {}", f.to_feed_id());
                }
            }
            println!("end hops");
        }
        "status" => {
            let s = node.status()?;
            println!(
                "status online={} peers={} feeds={} messages={}",
                s.online, s.peers, s.feeds, s.messages
            );
        }
        "groups" => {
            for g in node.groups()? {
                let members: Vec<String> = g.members.iter().map(|m| m.feed.clone()).collect();
                println!(
                    "group {} member={} unread={} role={:?} owner={} admins={} name={} members={}",
                    g.id,
                    g.i_am_member,
                    g.unread,
                    g.my_role,
                    g.admin,
                    g.admins.join(","),
                    g.name,
                    members.join(",")
                );
            }
            println!("end groups");
        }
        "gcreate" => {
            let (name, members) = arg2()?;
            let members = members.split(',').map(|m| m.trim().to_string()).collect();
            println!("group {}", node.create_group(name, members)?.id);
        }
        "gsend" => {
            let (g, text) = arg2()?;
            println!("sent {}", node.send_group_message(g, text)?.id);
        }
        "gmsgs" => {
            for m in node.group_messages(rest.to_string(), 200)? {
                match (&m.text, &m.event) {
                    (Some(t), _) => println!(
                        "gmsg {} {} {}",
                        m.author.feed,
                        if m.from_me { "me" } else { "them" },
                        t
                    ),
                    (None, Some(e)) => println!("gevent {e}"),
                    _ => {}
                }
            }
            println!("end gmsgs");
        }
        // chat: opens a chat (marks it read and sends read receipts, like
        // the app) and lists it: `item ID me|them TICK SEEN_BY TEXT`.
        "chat" => {
            for m in node.chat_messages(rest.to_string(), 200)? {
                let tick = m.tick.map(|t| format!("{t:?}").to_lowercase());
                println!(
                    "item {} {} {} {} {}",
                    m.id,
                    if m.from_me { "me" } else { "them" },
                    tick.as_deref().unwrap_or("-"),
                    m.seen_by,
                    m.text.or(m.event).unwrap_or_default()
                );
            }
            println!("end chat");
        }
        "receipts" => {
            let (chat, id) = arg2()?;
            let r = node.chat_item_receipts(chat, id)?;
            let list = |v: &[hop_core::ChatReceiptView]| {
                v.iter()
                    .map(|x| x.person.feed.clone())
                    .collect::<Vec<_>>()
                    .join(",")
            };
            println!(
                "receipts {:?} seen={} delivered={} waiting={}",
                r.tick,
                list(&r.seen),
                list(&r.delivered),
                list(&r.waiting)
            );
        }
        "unread" => println!("unread {}", node.chat_unread_total(vec![])?),
        "gadd" => {
            let (g, f) = arg2()?;
            node.group_add(g, vec![f])?;
            println!("ok gadd");
        }
        "gremove" => {
            let (g, f) = arg2()?;
            node.group_remove(g, vec![f])?;
            println!("ok gremove");
        }
        "grename" => {
            let (g, n) = arg2()?;
            node.group_rename(g, n)?;
            println!("ok grename");
        }
        "gleave" => {
            node.leave_group(rest.to_string())?;
            println!("ok gleave");
        }
        "gpromote" => {
            let (g, f) = arg2()?;
            node.group_promote(g, vec![f])?;
            println!("ok gpromote");
        }
        "gdemote" => {
            let (g, f) = arg2()?;
            node.group_demote(g, vec![f])?;
            println!("ok gdemote");
        }
        "gowner" => {
            let (g, f) = arg2()?;
            node.group_transfer_ownership(g, f)?;
            println!("ok gowner");
        }
        "gdesc" => {
            let (g, d) = rest
                .split_once(' ')
                .map(|(a, b)| (a.to_string(), b.trim().to_string()))
                .unwrap_or_else(|| (rest.to_string(), String::new()));
            node.group_set_description(g, d)?;
            println!("ok gdesc");
        }
        "gsettings" => {
            let (g, list) = arg2()?;
            let has = |w: &str| list.split(',').any(|x| x.trim() == w);
            node.group_set_settings(
                g,
                hop_core::GroupSettingsView {
                    members_can_add: has("add"),
                    members_can_edit: has("edit"),
                    admins_only_send: has("announce"),
                },
            )?;
            println!("ok gsettings");
        }
        "pubs" => {
            for p in node.pubs()? {
                println!(
                    "pub {p} connected={}",
                    node.connected_peers().iter().any(|c| c.to_feed_id() == p)
                );
            }
            println!("end pubs");
        }
        "call" => {
            // call FEED [video]
            let (feed, video) = match rest.split_once(' ') {
                Some((f, v)) => (f.to_string(), v.trim() == "video"),
                None => (rest.to_string(), false),
            };
            println!("call {}", node.call_start(feed, video)?);
        }
        "answer" => {
            node.call_accept(rest.to_string(), false)?;
            println!("ok answer");
        }
        "hangup" => {
            node.call_end(rest.to_string())?;
            println!("ok hangup");
        }
        "quit" | "exit" => return Ok(false),
        other => bail!("unknown command {other:?} (try help)"),
    }
    use std::io::Write;
    let _ = std::io::stdout().flush();
    Ok(true)
}

fn main() -> Result<()> {
    let cli = Cli::parse();
    tracing_subscriber::fmt()
        .with_env_filter(std::env::var("RUST_LOG").unwrap_or_else(|_| "warn".into()))
        .with_writer(std::io::stderr)
        .init();

    if let Cmd::Sim(args) = &cli.cmd {
        return sim::run(args);
    }

    match &cli.cmd {
        Cmd::Init { restore } => {
            let dir = data_dir(&cli)?;
            let node = match restore {
                Some(words) => HopNode::restore_with(
                    &dir.to_string_lossy(),
                    words,
                    NodeConfig::default(),
                    options(&cli),
                )?,
                None => open(&cli)?,
            };
            let me = node.me()?;
            println!("feed:   {}", me.feed);
            println!("handle: @{}", me.handle);
            println!("name:   {}", me.generated_name);
            println!("data:   {}", dir.display());
            if restore.is_some() {
                println!("restored: run `hop run` to fetch your feed from peers");
            } else {
                println!("back up your identity with `hop id --mnemonic`");
            }
        }
        Cmd::Id { mnemonic } => {
            let node = open(&cli)?;
            let me = node.me()?;
            println!("{}", me.feed);
            println!("@{}  {}", me.handle, name(&me));
            if *mnemonic {
                println!("{}", node.export_mnemonic()?);
            }
        }
        Cmd::Post { text, quote } => {
            let node = open(&cli)?;
            let p = node.post(text.clone(), None, quote.clone())?;
            print_post(&p);
        }
        Cmd::Reply { id, text } => {
            let node = open(&cli)?;
            let p = node.post(text.clone(), Some(id.clone()), None)?;
            print_post(&p);
        }
        Cmd::Like { id } => {
            open(&cli)?.like(id.clone())?;
            println!("liked {id}");
        }
        Cmd::Follow { feed } => {
            open(&cli)?.follow(feed.clone())?;
            println!("following {feed}");
        }
        Cmd::Unfollow { feed } => {
            open(&cli)?.unfollow(feed.clone())?;
            println!("unfollowed {feed}");
        }
        Cmd::Timeline { network, limit } => {
            let node = open(&cli)?;
            let posts = if *network {
                node.network_timeline(*limit, None)?
            } else {
                node.home_timeline(*limit, None)?
            };
            if posts.is_empty() {
                println!("(nothing yet: follow someone and `hop run` to sync)");
            }
            for p in &posts {
                print_post(p);
            }
        }
        Cmd::Profile { feed, name: n, bio } => {
            let node = open(&cli)?;
            if n.is_some() || bio.is_some() {
                let me = node.me()?;
                node.set_profile(n.clone().or(me.display_name), bio.clone().or(me.bio))?;
            }
            let p = match feed {
                Some(f) => node.profile(f.clone())?,
                None => node.me()?,
            };
            println!("{}", name(&p));
            println!("{}", p.feed);
            if let Some(b) = &p.bio {
                println!("{b}");
            }
            println!(
                "{} posts · {} following · {} followers · hop {}",
                p.posts_count,
                p.following_count,
                p.followers_count,
                p.hop.map(|h| h.to_string()).unwrap_or_else(|| "-".into())
            );
            if !p.is_me {
                println!(
                    "{}{}{}",
                    if p.i_follow { "you follow · " } else { "" },
                    if p.follows_me { "follows you · " } else { "" },
                    if p.blocked { "blocked" } else { "" }
                );
            }
        }
        Cmd::Invite => {
            let node = open(&cli)?;
            start_and_settle(&node, Duration::from_secs(8))?;
            println!("{}", node.create_invite()?);
            eprintln!("(run `hop run` so the invitee can reach you)");
            node.stop();
        }
        Cmd::Accept { code } => {
            let node = open(&cli)?;
            start_and_settle(&node, Duration::from_secs(8))?;
            let p = node.accept_invite(code.clone())?;
            println!("accepted invite from {}", name(&p));
            node.stop();
        }
        Cmd::Dm { feed, text } => {
            let node = open(&cli)?;
            let m = node.send_message(feed.clone(), text.clone())?;
            println!("sent {}", m.id);
        }
        Cmd::Inbox { feed } => {
            let node = open(&cli)?;
            match feed {
                None => {
                    let convs = node.conversations()?;
                    if convs.is_empty() {
                        println!("(no messages)");
                    }
                    for c in convs {
                        println!(
                            "{} {}  {}",
                            if c.unread > 0 { "●" } else { " " },
                            name(&c.peer),
                            c.last_text
                        );
                        println!("    {}", c.peer.feed);
                    }
                }
                Some(f) => {
                    for m in node.messages(f.clone(), 100)? {
                        println!(
                            "{} {}  · {}",
                            if m.from_me { "me:  " } else { "them:" },
                            m.text,
                            human_time(m.ts)
                        );
                    }
                }
            }
        }
        Cmd::Run { every, control } => {
            let node = open(&cli)?;
            node.start()?;
            let stop = Arc::new(AtomicBool::new(false));
            let s2 = stop.clone();
            ctrlc::set_handler(move || s2.store(true, Ordering::SeqCst))
                .context("installing Ctrl-C handler")?;
            println!("running as {} (Ctrl-C to stop)", node.feed_id());
            if *control {
                // Call state changes, one line each: `callstate ID PEER STATE`.
                struct CallPrinter;
                impl hop_core::HopListener for CallPrinter {
                    fn on_event(&self, event: hop_core::HopEvent) {
                        if let hop_core::HopEvent::CallState {
                            call_id,
                            peer,
                            state,
                            ..
                        } = event
                        {
                            let st = match state {
                                hop_core::CallState::Ended { reason } => format!("ended:{reason}"),
                                other => format!("{other:?}").to_lowercase(),
                            };
                            println!("callstate {call_id} {peer} {st}");
                        }
                    }
                }
                node.set_listener(Box::new(CallPrinter));
                let node = node.clone();
                let stop = stop.clone();
                std::thread::spawn(move || {
                    use std::io::BufRead;
                    for line in std::io::stdin().lock().lines() {
                        let Ok(line) = line else { break };
                        match control_command(&node, line.trim()) {
                            Ok(true) => {}
                            Ok(false) => {
                                stop.store(true, Ordering::SeqCst);
                                break;
                            }
                            Err(e) => println!("error {e:#}"),
                        }
                    }
                });
            }
            let mut last = Instant::now() - Duration::from_secs(*every);
            while !stop.load(Ordering::SeqCst) {
                if last.elapsed() >= Duration::from_secs(*every) {
                    last = Instant::now();
                    let s = node.status()?;
                    println!(
                        "online={} peers={} feeds={} messages={} relay={}",
                        s.online,
                        s.peers,
                        s.feeds,
                        s.messages,
                        s.relay_url.as_deref().unwrap_or("-")
                    );
                }
                std::thread::sleep(Duration::from_millis(200));
            }
            println!("stopping…");
            node.stop();
        }
        Cmd::Sim(_) => bail!("unreachable"),
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn human_time_formats_utc() {
        assert!(human_time(0).starts_with("1970-01-01 00:00 UTC"));
        assert!(human_time(1_796_738_400_000).starts_with("2026-12-08 14:00 UTC"));
    }
}
