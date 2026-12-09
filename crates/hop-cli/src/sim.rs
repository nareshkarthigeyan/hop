//! `hop sim`: runs N real nodes in-process (real iroh endpoints on
//! localhost, no internet), drives a random workload and measures
//! convergence against a ground-truth model of who should hold what.

use std::collections::{BTreeSet, HashMap};
use std::sync::Arc;
use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail};
use clap::Args;
use hop_core::hop_net::iroh::address_lookup::MemoryLookup;
use hop_core::hop_proto::PublicKey;
use hop_core::{HopNode, ImageInput, NetConfig, NodeConfig, NodeOptions, StatsSnapshot};

#[derive(Args, Clone, Debug)]
pub struct SimArgs {
    /// Number of nodes.
    #[arg(long, default_value_t = 30)]
    pub nodes: usize,
    /// RNG seed (graph and workload are deterministic per seed).
    #[arg(long, default_value_t = 1)]
    pub seed: u64,
    /// Average follows per node.
    #[arg(long, default_value_t = 3)]
    pub follows: usize,
    /// Posts per node.
    #[arg(long, default_value_t = 3)]
    pub posts: usize,
    /// Likes per node (of followees' posts).
    #[arg(long, default_value_t = 2)]
    pub likes: usize,
    /// Fraction of nodes that send one DM (percent).
    #[arg(long, default_value_t = 30)]
    pub dm_percent: u64,
    /// Max outbound connections per node.
    #[arg(long, default_value_t = 8)]
    pub max_conns: usize,
    /// Per-phase convergence timeout in seconds.
    #[arg(long, default_value_t = 90)]
    pub timeout: u64,
    /// Fraction of nodes that post one image (percent).
    #[arg(long, default_value_t = 30)]
    pub image_percent: u64,
    /// Number of group chats (default: one per 10 nodes).
    #[arg(long)]
    pub groups: Option<usize>,
    /// Skip the unfollow/block churn phase.
    #[arg(long)]
    pub no_churn: bool,
    /// Print a markdown report section.
    #[arg(long)]
    pub markdown: bool,
}

/// splitmix64: tiny deterministic PRNG.
struct Rng(u64);

impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }
    fn below(&mut self, n: usize) -> usize {
        (self.next() % n.max(1) as u64) as usize
    }
    fn percent(&mut self, p: u64) -> bool {
        self.next() % 100 < p
    }
}

/// Ground truth.
#[derive(Default)]
struct Model {
    follows: Vec<BTreeSet<usize>>,
    blocks: Vec<BTreeSet<usize>>,
    /// recipient -> senders
    dm_from: Vec<BTreeSet<usize>>,
    /// member -> fellow members of its groups (replicated like correspondents)
    group_peers: Vec<BTreeSet<usize>>,
}

impl Model {
    fn expected(&self, i: usize) -> BTreeSet<usize> {
        let blocked = &self.blocks[i];
        let mut set = BTreeSet::from([i]);
        let hop1: BTreeSet<usize> = self.follows[i]
            .iter()
            .copied()
            .filter(|f| *f != i && !blocked.contains(f))
            .collect();
        set.extend(&hop1);
        for j in &hop1 {
            for k in &self.follows[*j] {
                if !blocked.contains(k) {
                    set.insert(*k);
                }
            }
        }
        for s in self.dm_from[i].iter().chain(&self.group_peers[i]) {
            if !blocked.contains(s) {
                set.insert(*s);
            }
        }
        set
    }
}

struct PhaseResult {
    name: &'static str,
    converged: bool,
    time: Duration,
    max_leak: usize,
    final_leak: usize,
    missing: usize,
    stats: StatsSnapshot,
}

struct Sim {
    nodes: Vec<Arc<HopNode>>,
    keys: Vec<PublicKey>,
    index: HashMap<PublicKey, usize>,
    model: Model,
    _dirs: Vec<std::path::PathBuf>,
}

fn sub(a: StatsSnapshot, b: StatsSnapshot) -> StatsSnapshot {
    StatsSnapshot {
        msgs_sent: a.msgs_sent - b.msgs_sent,
        msgs_recv: a.msgs_recv - b.msgs_recv,
        msgs_new: a.msgs_new - b.msgs_new,
        msgs_dup: a.msgs_dup - b.msgs_dup,
        msgs_rejected: a.msgs_rejected - b.msgs_rejected,
        msgs_unwanted: a.msgs_unwanted - b.msgs_unwanted,
        bytes_sent: a.bytes_sent - b.bytes_sent,
        bytes_recv: a.bytes_recv - b.bytes_recv,
        frames_sent: a.frames_sent - b.frames_sent,
        frames_recv: a.frames_recv - b.frames_recv,
        dials_ok: a.dials_ok - b.dials_ok,
        dials_failed: a.dials_failed - b.dials_failed,
        conns_accepted: a.conns_accepted - b.conns_accepted,
    }
}

impl Sim {
    fn total_stats(&self) -> StatsSnapshot {
        let mut t = StatsSnapshot::default();
        for n in &self.nodes {
            if let Some(s) = n.net_stats() {
                t.msgs_sent += s.msgs_sent;
                t.msgs_recv += s.msgs_recv;
                t.msgs_new += s.msgs_new;
                t.msgs_dup += s.msgs_dup;
                t.msgs_rejected += s.msgs_rejected;
                t.msgs_unwanted += s.msgs_unwanted;
                t.bytes_sent += s.bytes_sent;
                t.bytes_recv += s.bytes_recv;
                t.frames_sent += s.frames_sent;
                t.frames_recv += s.frames_recv;
                t.dials_ok += s.dials_ok;
                t.dials_failed += s.dials_failed;
                t.conns_accepted += s.conns_accepted;
            }
        }
        t
    }

    /// (leaked feeds, missing feeds/messages) across all nodes.
    fn check(&self) -> (usize, usize) {
        let heads: Vec<u64> = (0..self.nodes.len())
            .map(|i| self.nodes[i].head_seq(&self.keys[i]))
            .collect();
        let mut leak = 0;
        let mut missing = 0;
        for (i, n) in self.nodes.iter().enumerate() {
            let expected = self.model.expected(i);
            let held: BTreeSet<usize> = n
                .held_feeds()
                .unwrap_or_default()
                .iter()
                .filter_map(|k| self.index.get(k).copied())
                .collect();
            leak += held.difference(&expected).count();
            for e in &expected {
                if heads[*e] == 0 {
                    continue;
                }
                if n.head_seq(&self.keys[*e]) != heads[*e] {
                    missing += 1;
                }
            }
        }
        (leak, missing)
    }

    /// Describe up to `max` missing (node, feed) pairs, for HOP_SIM_DEBUG.
    fn describe_missing(&self, max: usize) -> Vec<String> {
        let mut out = Vec::new();
        for (i, n) in self.nodes.iter().enumerate() {
            let conns = n.connected_peers();
            let stored: BTreeSet<PublicKey> = n
                .replication_set()
                .unwrap_or_default()
                .into_iter()
                .collect();
            let active: BTreeSet<PublicKey> = n
                .active_replication_set()
                .unwrap_or_default()
                .into_iter()
                .collect();
            for e in self.model.expected(i) {
                let want = self.nodes[e].head_seq(&self.keys[e]);
                let have = n.head_seq(&self.keys[e]);
                if want != 0 && have != want && out.len() < max {
                    let holders: Vec<usize> = conns
                        .iter()
                        .filter_map(|c| self.index.get(c).copied())
                        .filter(|c| self.model.expected(*c).contains(&e))
                        .collect();
                    // (peer, seq we think it has, seq it really has)
                    let listing: Vec<(usize, u64, u64)> = n
                        .peers_listing(&self.keys[e])
                        .into_iter()
                        .filter_map(|(pk, s)| {
                            let c = *self.index.get(&pk)?;
                            Some((c, s, self.nodes[c].head_seq(&self.keys[e])))
                        })
                        .collect();
                    out.push(format!(
                        "node {i} feed {e}: have {have}/{want}, follows={}, in set (store/active)={}/{}, direct={}, conns={}, connected holders={holders:?}, listed by (peer, believed, actual)={listing:?}",
                        self.model.follows[i].contains(&e),
                        stored.contains(&self.keys[e]),
                        active.contains(&self.keys[e]),
                        conns.contains(&self.keys[e]),
                        conns.len()
                    ));
                }
            }
        }
        out
    }

    /// Baseline taken before a phase's actions, so background sync that starts
    /// while the actions run is included in the phase's time and traffic.
    fn begin(&self) -> (Instant, StatsSnapshot) {
        (Instant::now(), self.total_stats())
    }

    fn converge(
        &self,
        name: &'static str,
        (start, before): (Instant, StatsSnapshot),
        timeout: Duration,
    ) -> PhaseResult {
        let mut max_leak = 0;
        let debug = std::env::var_os("HOP_SIM_DEBUG").is_some();
        let mut next_debug = Duration::from_secs(1);
        let (converged, leak, missing) = loop {
            let (leak, missing) = self.check();
            max_leak = max_leak.max(leak);
            if leak == 0 && missing == 0 {
                break (true, leak, missing);
            }
            if start.elapsed() > timeout {
                break (false, leak, missing);
            }
            if debug && start.elapsed() > next_debug {
                next_debug += Duration::from_secs(1);
                eprintln!(
                    "[{name}] {:.1}s leak={leak} missing={missing}",
                    start.elapsed().as_secs_f64()
                );
                for line in self.describe_missing(8) {
                    eprintln!("  {line}");
                }
            }
            std::thread::sleep(Duration::from_millis(10));
        };
        let time = start.elapsed();
        // Let in-flight duplicates land so byte counts are complete.
        std::thread::sleep(Duration::from_millis(300));
        PhaseResult {
            name,
            converged,
            time,
            max_leak,
            final_leak: leak,
            missing,
            stats: sub(self.total_stats(), before),
        }
    }
}

/// A fake but well-formed WebP of `n` bytes (content is incompressible noise).
fn fake_webp(n: usize, rng: &mut Rng) -> Vec<u8> {
    let mut v = Vec::with_capacity(n);
    v.extend_from_slice(b"RIFF");
    v.extend_from_slice(&((n - 8) as u32).to_le_bytes());
    v.extend_from_slice(b"WEBPVP8 ");
    while v.len() < n {
        v.extend_from_slice(&rng.next().to_le_bytes());
    }
    v.truncate(n);
    v
}

/// Results of the images + groups phase.
struct MediaResult {
    images: usize,
    image_bytes: u64,
    /// Sum of the sizes of all expected downloads.
    needed_bytes: u64,
    /// (holder, image) pairs the policy says must auto-download (hop 0..1).
    expected_fetches: usize,
    fetched_ok: usize,
    /// Hop-2 holders that downloaded anyway (must be 0).
    hop2_downloads: usize,
    image_time: Duration,
    blob_bytes_sent: u64,
    blob_fetch_failed: u64,
    storage_avg: f64,
    storage_max: u64,
    groups: usize,
    group_msgs: usize,
    /// (member, message) pairs readable.
    group_reads: usize,
    group_expected: usize,
    /// Non-members that can see a group (must be 0).
    group_leaks: usize,
    /// From creation until every member knows the group.
    group_join_time: Duration,
    /// From creation until every member read every message.
    group_time: Duration,
    /// 0.6: members added after the group started (one per group, by its
    /// founder) and how many of them joined and read the welcome message.
    late_added: usize,
    late_ok: usize,
    late_time: Duration,
}

/// Polls `f` every 10 ms until it returns true or `timeout` passes.
fn poll(timeout: Duration, mut f: impl FnMut() -> bool) -> (bool, Duration) {
    let t = Instant::now();
    loop {
        if f() {
            return (true, t.elapsed());
        }
        if t.elapsed() > timeout {
            return (false, t.elapsed());
        }
        std::thread::sleep(Duration::from_millis(10));
    }
}

fn media_phase(
    sim: &mut Sim,
    rng: &mut Rng,
    args: &SimArgs,
    timeout: Duration,
) -> Result<MediaResult> {
    let n = sim.nodes.len();
    let blob_sent = |sim: &Sim| -> (u64, u64) {
        sim.nodes
            .iter()
            .filter_map(|x| x.blob_stats())
            .fold((0, 0), |a, s| (a.0 + s.served_bytes, a.1 + s.fetch_failed))
    };
    let before = blob_sent(sim);
    // Images: hop 0..1 holders must auto-download, hop 2 must not.
    let mut images = Vec::new();
    let mut image_bytes = 0u64;
    for (i, node) in sim.nodes.iter().enumerate().take(n) {
        if !rng.percent(args.image_percent) {
            continue;
        }
        let size = 60 * 1024 + rng.below(120 * 1024);
        let data = fake_webp(size, rng);
        image_bytes += size as u64;
        let p = node
            .post_with_images(
                format!("picture from {i}"),
                None,
                None,
                vec![ImageInput {
                    data,
                    preview: fake_webp(400, rng),
                    width: 1280,
                    height: 960,
                    mime: "image/webp".into(),
                }],
            )
            .with_context(|| format!("post_with_images by node {i}"))?;
        images.push((i, p.images[0].hash.clone(), size as u64));
    }
    let mut must = Vec::new();
    let mut must_not = Vec::new();
    let mut needed_bytes = 0u64;
    for (author, hash, size) in &images {
        for h in 0..n {
            if h == *author {
                continue;
            }
            if sim.model.follows[h].contains(author) {
                must.push((h, hash.clone()));
                needed_bytes += size;
            } else if sim.model.expected(h).contains(author) {
                must_not.push((h, hash.clone()));
            }
        }
    }
    let (_, image_time) = poll(timeout, || {
        must.iter()
            .all(|(h, hash)| sim.nodes[*h].image(hash.clone()).is_some())
    });
    let fetched_ok = must
        .iter()
        .filter(|(h, hash)| sim.nodes[*h].image(hash.clone()).is_some())
        .count();
    // Give stray downloads a moment to show up.
    std::thread::sleep(Duration::from_millis(500));
    let hop2_downloads = must_not
        .iter()
        .filter(|(h, hash)| sim.nodes[*h].image(hash.clone()).is_some())
        .count();
    let after = blob_sent(sim);
    let storage: Vec<u64> = sim
        .nodes
        .iter()
        .map(|x| x.storage_usage().map(|u| u.images_bytes).unwrap_or(0))
        .collect();

    // Groups: a random creator with 2-5 members from its own follows.
    let want_groups = args.groups.unwrap_or(n.div_ceil(10));
    let t_groups = Instant::now();
    let mut groups = Vec::new();
    for g in 0..want_groups {
        let admin = rng.below(n);
        let pool: Vec<usize> = sim.model.follows[admin].iter().copied().collect();
        if pool.len() < 2 {
            continue;
        }
        let k = 2 + rng.below(4).min(pool.len() - 2);
        let mut members = BTreeSet::new();
        while members.len() < k {
            members.insert(pool[rng.below(pool.len())]);
        }
        let view = sim.nodes[admin]
            .create_group(
                format!("group {g}"),
                members.iter().map(|m| sim.keys[*m].to_feed_id()).collect(),
            )
            .with_context(|| format!("create_group by node {admin} with {members:?}"))?;
        members.insert(admin);
        for m in &members {
            let others = members.iter().filter(|x| *x != m).copied();
            sim.model.group_peers[*m].extend(others);
        }
        groups.push((view.id, members));
    }
    // Members learn of the group (direct-delivery hint or sync) before talking.
    let (_, group_join_time) = poll(timeout, || {
        groups.iter().all(|(gid, members)| {
            members
                .iter()
                .all(|m| sim.nodes[*m].group_messages(gid.clone(), 1).is_ok())
        })
    });
    let mut msgs = Vec::new();
    for (gid, members) in &groups {
        for m in members {
            let text = format!("hi from {m} in {gid}");
            sim.nodes[*m]
                .send_group_message(gid.clone(), text.clone())
                .with_context(|| format!("send_group_message by node {m} in {gid}"))?;
            msgs.push((gid.clone(), members.clone(), text));
        }
    }
    let reads = |sim: &Sim| -> usize {
        let mut ok = 0;
        for (gid, members, text) in &msgs {
            for m in members {
                if sim.nodes[*m]
                    .group_messages(gid.clone(), 200)
                    .map(|v| v.iter().any(|x| x.text.as_deref() == Some(text)))
                    .unwrap_or(false)
                {
                    ok += 1;
                }
            }
        }
        ok
    };
    let group_expected: usize = msgs.iter().map(|(_, m, _)| m.len()).sum();
    let _ = poll(timeout, || reads(sim) == group_expected);
    let group_time = t_groups.elapsed();
    let group_reads = reads(sim);
    let mut group_leaks = 0;
    for (gid, members) in &groups {
        for (k, node) in sim.nodes.iter().enumerate() {
            if !members.contains(&k)
                && node
                    .groups()
                    .map(|v| v.iter().any(|g| &g.id == gid))
                    .unwrap_or(false)
            {
                group_leaks += 1;
            }
        }
    }
    // 0.6: one member added later per group. They cannot open the founding
    // Create, so they must start from the Welcome (and be told of the group
    // by whoever reaches them first), then read what is said after.
    let t_late = Instant::now();
    let mut late = Vec::new();
    for (gid, members) in groups.iter_mut() {
        // The founder (still the owner: nobody left).
        let Some(admin) = members.iter().copied().find(|m| {
            let me = sim.keys[*m].to_feed_id();
            sim.nodes[*m]
                .groups()
                .map(|v| v.iter().any(|g| &g.id == gid && g.admin == me))
                .unwrap_or(false)
        }) else {
            continue;
        };
        let Some(&newcomer) = sim.model.follows[admin]
            .iter()
            .find(|f| !members.contains(*f))
        else {
            continue;
        };
        sim.nodes[admin]
            .group_add(gid.clone(), vec![sim.keys[newcomer].to_feed_id()])
            .with_context(|| format!("group_add by node {admin} in {gid}"))?;
        let text = format!("welcome {newcomer} to {gid}");
        sim.nodes[admin]
            .send_group_message(gid.clone(), text.clone())
            .with_context(|| format!("send_group_message by node {admin} in {gid}"))?;
        for m in members.iter() {
            sim.model.group_peers[*m].insert(newcomer);
            sim.model.group_peers[newcomer].insert(*m);
        }
        members.insert(newcomer);
        late.push((gid.clone(), newcomer, text));
    }
    let late_reads = |sim: &Sim| -> usize {
        late.iter()
            .filter(|(gid, m, text)| {
                let node = &sim.nodes[*m];
                node.groups()
                    .map(|v| v.iter().any(|g| &g.id == gid && g.i_am_member))
                    .unwrap_or(false)
                    && node
                        .group_messages(gid.clone(), 200)
                        .map(|v| v.iter().any(|x| x.text.as_deref() == Some(text)))
                        .unwrap_or(false)
            })
            .count()
    };
    let (_, late_time) = poll(timeout, || late_reads(sim) == late.len());
    let late_ok = late_reads(sim);
    Ok(MediaResult {
        late_added: late.len(),
        late_ok,
        late_time: if late_ok == late.len() {
            late_time
        } else {
            t_late.elapsed()
        },
        images: images.len(),
        image_bytes,
        needed_bytes,
        expected_fetches: must.len(),
        fetched_ok,
        hop2_downloads,
        image_time,
        blob_bytes_sent: after.0 - before.0,
        blob_fetch_failed: after.1 - before.1,
        storage_avg: storage.iter().sum::<u64>() as f64 / n as f64,
        storage_max: storage.iter().copied().max().unwrap_or(0),
        groups: groups.len(),
        group_msgs: msgs.len(),
        group_reads,
        group_expected,
        group_leaks,
        group_join_time,
        group_time,
    })
}

pub fn run(args: &SimArgs) -> Result<()> {
    if args.nodes < 2 {
        bail!("need at least 2 nodes");
    }
    let mut rng = Rng(args.seed ^ 0xA5A5_5A5A_DEAD_BEEF);
    let lookup = MemoryLookup::new();
    let base = std::env::temp_dir().join(format!("hop-sim-{}-{}", args.seed, std::process::id()));
    let _ = std::fs::remove_dir_all(&base);
    std::fs::create_dir_all(&base)?;
    let mut cfg = NetConfig::local_test(lookup.clone());
    cfg.max_outbound = args.max_conns;

    eprintln!("starting {} nodes…", args.nodes);
    let t0 = Instant::now();
    let mut nodes = Vec::new();
    let mut dirs = Vec::new();
    for i in 0..args.nodes {
        let dir = base.join(format!("n{i}"));
        let node = HopNode::open_with(
            &dir.to_string_lossy(),
            NodeConfig::default(),
            NodeOptions {
                net: Some(cfg.clone()),
                ..NodeOptions::default()
            },
        )?;
        node.start()?;
        nodes.push(node);
        dirs.push(dir);
    }
    let keys: Vec<PublicKey> = nodes.iter().map(|n| n.public_key()).collect();
    let index = keys.iter().enumerate().map(|(i, k)| (*k, i)).collect();
    let n = args.nodes;
    let mut sim = Sim {
        nodes,
        keys,
        index,
        model: Model {
            follows: vec![BTreeSet::new(); n],
            blocks: vec![BTreeSet::new(); n],
            dm_from: vec![BTreeSet::new(); n],
            group_peers: vec![BTreeSet::new(); n],
        },
        _dirs: dirs,
    };
    eprintln!("nodes up in {:?}", t0.elapsed());
    if std::env::var_os("HOP_SIM_DEBUG").is_some() {
        for (i, k) in sim.keys.iter().enumerate() {
            eprintln!("node {i} = {k:?}");
        }
    }
    let timeout = Duration::from_secs(args.timeout);
    let mut results = Vec::new();

    // Phase 1: random follow graph + posts.
    let phase = sim.begin();
    let mut posts: Vec<Vec<String>> = vec![Vec::new(); n];
    for (i, mine) in posts.iter_mut().enumerate() {
        let k = 1 + rng.below(2 * args.follows.max(1) - 1);
        while sim.model.follows[i].len() < k.min(n - 1) {
            let j = rng.below(n);
            if j != i {
                sim.model.follows[i].insert(j);
            }
        }
        for j in sim.model.follows[i].clone() {
            sim.nodes[i].follow(sim.keys[j].to_feed_id())?;
        }
        for p in 0..args.posts {
            let v = sim.nodes[i].post(format!("post {p} from node {i}"), None, None)?;
            mine.push(v.id);
        }
    }
    let edges: usize = sim.model.follows.iter().map(|f| f.len()).sum();
    results.push(sim.converge("follows + posts", phase, timeout));
    eprintln!(
        "phase 1: {:?}",
        results.last().map(|r| (r.converged, r.time))
    );

    // Phase 2: likes and replies on followees' posts, DMs within 2 hops.
    let phase = sim.begin();
    let mut dms = Vec::new();
    for i in 0..n {
        let followees: Vec<usize> = sim.model.follows[i].iter().copied().collect();
        for _ in 0..args.likes {
            let j = followees[rng.below(followees.len())];
            if posts[j].is_empty() {
                continue;
            }
            let id = posts[j][rng.below(posts[j].len())].clone();
            sim.nodes[i].like(id.clone())?;
            if rng.percent(30) {
                sim.nodes[i].post(format!("reply from {i}"), Some(id), None)?;
            }
        }
        if rng.percent(args.dm_percent) {
            let reach: Vec<usize> = sim
                .model
                .expected(i)
                .into_iter()
                .filter(|x| *x != i)
                .collect();
            if !reach.is_empty() {
                let r = reach[rng.below(reach.len())];
                let text = format!("secret {i}->{r}");
                sim.nodes[i].send_message(sim.keys[r].to_feed_id(), text.clone())?;
                sim.model.dm_from[r].insert(i);
                dms.push((i, r, text));
            }
        }
    }
    results.push(sim.converge("likes + replies + DMs", phase, timeout));
    eprintln!(
        "phase 2: {:?}",
        results.last().map(|r| (r.converged, r.time))
    );
    let delivered = dms
        .iter()
        .filter(|(s, r, text)| {
            sim.nodes[*r]
                .messages(sim.keys[*s].to_feed_id(), 100)
                .map(|m| m.iter().any(|x| &x.text == text && !x.from_me))
                .unwrap_or(false)
        })
        .count();
    // Nobody but sender and recipient can read a DM.
    let mut dm_leaks = 0;
    for (s, r, text) in &dms {
        for (k, node) in sim.nodes.iter().enumerate() {
            if k == *s || k == *r {
                continue;
            }
            // Texts are unique per DM, so seeing this one anywhere else is a leak
            // (k may legitimately have its own conversation with s).
            if node
                .messages(sim.keys[*s].to_feed_id(), 100)
                .map(|m| m.iter().any(|x| &x.text == text))
                .unwrap_or(false)
            {
                dm_leaks += 1;
            }
        }
    }

    // Images and group chats (before churn, so the hop model is stable).
    let media = media_phase(&mut sim, &mut rng, args, timeout)?;
    eprintln!(
        "images: {}/{} fetched in {:?}; groups: {}/{} reads in {:?}",
        media.fetched_ok,
        media.expected_fetches,
        media.image_time,
        media.group_reads,
        media.group_expected,
        media.group_time
    );

    // Phase 3: churn — some unfollows and blocks.
    if !args.no_churn {
        let phase = sim.begin();
        for i in 0..n {
            if rng.percent(20) && !sim.model.follows[i].is_empty() {
                let f: Vec<usize> = sim.model.follows[i].iter().copied().collect();
                let j = f[rng.below(f.len())];
                sim.nodes[i].unfollow(sim.keys[j].to_feed_id())?;
                sim.model.follows[i].remove(&j);
            }
            if rng.percent(10) {
                let reach: Vec<usize> = sim
                    .model
                    .expected(i)
                    .into_iter()
                    .filter(|x| *x != i)
                    .collect();
                if !reach.is_empty() {
                    let j = reach[rng.below(reach.len())];
                    sim.nodes[i].block(sim.keys[j].to_feed_id())?;
                    sim.model.follows[i].remove(&j);
                    sim.model.blocks[i].insert(j);
                }
            }
        }
        results.push(sim.converge("unfollow + block churn", phase, timeout));
        eprintln!(
            "phase 3: {:?}",
            results.last().map(|r| (r.converged, r.time))
        );
    }

    let sizes: Vec<usize> = (0..n).map(|i| sim.model.expected(i).len()).collect();
    let avg_set = sizes.iter().sum::<usize>() as f64 / n as f64;
    let total_msgs: u64 = (0..n).map(|i| sim.nodes[i].head_seq(&sim.keys[i])).sum();
    let all_ok = results.iter().all(|r| r.converged && r.final_leak == 0)
        && delivered == dms.len()
        && dm_leaks == 0
        && media.fetched_ok == media.expected_fetches
        && media.hop2_downloads == 0
        && media.group_reads == media.group_expected
        && media.group_leaks == 0
        && media.late_ok == media.late_added;

    if args.markdown {
        println!(
            "### seed {} — {} nodes, {} follow edges, {} messages authored\n",
            args.seed, n, edges, total_msgs
        );
        println!(
            "Replication set per node: avg {:.1}, min {}, max {} (of {} nodes). DMs delivered {}/{}, readable by third parties: {}.\n",
            avg_set,
            sizes.iter().min().copied().unwrap_or(0),
            sizes.iter().max().copied().unwrap_or(0),
            n,
            delivered,
            dms.len(),
            dm_leaks
        );
        println!(
            "| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |"
        );
        println!("|---|---|---|---|---|---|---|---|---|---|---|---|");
        for r in &results {
            println!(
                "| {} | {} | {:.2}s | {} / {} | {} | {} | {} | {} | {} | {} | {:.1} | {}/{} |",
                r.name,
                if r.converged { "yes" } else { "NO" },
                r.time.as_secs_f64(),
                r.max_leak,
                r.final_leak,
                r.missing,
                r.stats.msgs_sent,
                r.stats.msgs_new,
                r.stats.msgs_dup,
                r.stats.msgs_rejected,
                r.stats.msgs_unwanted,
                r.stats.bytes_sent as f64 / 1024.0,
                r.stats.dials_ok,
                r.stats.dials_failed
            );
        }
        println!();
        println!(
            "Images: {} posted ({:.0} KiB); hop 0-1 auto-downloads {}/{} in {:.2}s; hop-2 auto-downloads {}; \
             blob bytes served {:.0} KiB ({:.2}× the bytes needed), failed fetch attempts {}; \
             image storage per node avg {:.0} KiB, max {:.0} KiB.\n",
            media.images,
            media.image_bytes as f64 / 1024.0,
            media.fetched_ok,
            media.expected_fetches,
            media.image_time.as_secs_f64(),
            media.hop2_downloads,
            media.blob_bytes_sent as f64 / 1024.0,
            media.blob_bytes_sent as f64 / (media.needed_bytes as f64).max(1.0),
            media.blob_fetch_failed,
            media.storage_avg / 1024.0,
            media.storage_max as f64 / 1024.0,
        );
        println!(
            "Groups: {} groups, {} messages; all members joined in {:.2}s; member reads {}/{} in {:.2}s (from creation); visible to non-members: {}.\n",
            media.groups,
            media.group_msgs,
            media.group_join_time.as_secs_f64(),
            media.group_reads,
            media.group_expected,
            media.group_time.as_secs_f64(),
            media.group_leaks
        );
        println!(
            "Added later: {}/{} joined and read in {:.2}s.\n",
            media.late_ok,
            media.late_added,
            media.late_time.as_secs_f64()
        );
    } else {
        println!(
            "nodes={n} edges={edges} avg_set={avg_set:.1} dms={}/{} dm_leaks={dm_leaks}",
            delivered,
            dms.len()
        );
        for r in &results {
            println!(
                "{:<24} converged={} time={:.2}s leak(max/final)={}/{} missing={} sent={} new={} dup={} bytes={}",
                r.name,
                r.converged,
                r.time.as_secs_f64(),
                r.max_leak,
                r.final_leak,
                r.missing,
                r.stats.msgs_sent,
                r.stats.msgs_new,
                r.stats.msgs_dup,
                r.stats.bytes_sent
            );
        }
        println!(
            "images={} fetched={}/{} hop2_downloads={} blob_kib_served={:.0} storage_avg_kib={:.0} storage_max_kib={:.0} time={:.2}s",
            media.images,
            media.fetched_ok,
            media.expected_fetches,
            media.hop2_downloads,
            media.blob_bytes_sent as f64 / 1024.0,
            media.storage_avg / 1024.0,
            media.storage_max as f64 / 1024.0,
            media.image_time.as_secs_f64()
        );
        println!(
            "groups={} msgs={} reads={}/{} leaks={} time={:.2}s",
            media.groups,
            media.group_msgs,
            media.group_reads,
            media.group_expected,
            media.group_leaks,
            media.group_time.as_secs_f64()
        );
        println!(
            "late_added={} late_ok={} late_time={:.2}s",
            media.late_added,
            media.late_ok,
            media.late_time.as_secs_f64()
        );
        println!("{}", if all_ok { "PASS" } else { "FAIL" });
    }

    // Stop in parallel: each node's endpoint close waits briefly for its peers.
    std::thread::scope(|sc| {
        for node in &sim.nodes {
            sc.spawn(move || node.stop());
        }
    });
    drop(sim);
    let _ = std::fs::remove_dir_all(&base);
    if !all_ok {
        bail!("simulation did not converge cleanly");
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use clap::Parser;

    #[derive(Parser)]
    struct Wrap {
        #[command(flatten)]
        sim: SimArgs,
    }

    #[test]
    fn small_simulation_converges_without_leaks() {
        let w = Wrap::parse_from(["sim", "--nodes", "12", "--seed", "3", "--timeout", "60"]);
        run(&w.sim).expect("simulation converges with zero leakage");
    }
}
