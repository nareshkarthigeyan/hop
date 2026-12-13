//! Pubs: the default list (`pubs.json`), joining pubs by node id, the pub
//! directory, and automatic choice of extra ("community") pubs.
//!
//! Directory: a pub publishes `PubDirectory` listing the pubs among its
//! members. A phone reads the directories of the pubs it already uses
//! (configured ones: default and user-added), probes the listed pubs and
//! joins the healthiest few, so posts keep flowing when one pub is down.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;

use hop_proto::{Content, Invite, PublicKey};
use tokio::task::JoinHandle;

use crate::node::{HopNode, lock};
use crate::types::*;

/// The default pubs list, baked in from the repository's `pubs.json`.
pub const BAKED_PUBS_JSON: &str = include_str!("../../../pubs.json");
/// Where clients refresh the default list (at most daily).
pub const PUBS_JSON_URL: &str =
    "https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/pubs.json";

const META_AUTO_PUBS: &str = "auto_pubs";
const META_AVOID_PUBS: &str = "avoid_pubs";
const META_AUTO_OFF: &str = "auto_pubs_off";
const META_AUTO_EVAL: &str = "auto_pubs_eval";

/// Community pubs chosen automatically, at most.
pub const MAX_AUTO_PUBS: usize = 2;
/// Pubs in use at most (configured + automatic).
pub const MAX_TOTAL_PUBS: usize = 4;
/// Re-evaluate the automatic choice this often.
const EVAL_EVERY_MS: i64 = 24 * 60 * 60 * 1000;
/// An automatic pub that failed this many dials in a row is dropped and avoided.
const MAX_DIAL_FAILURES: u32 = 6;
/// An automatic pub that sent this many invalid messages is dropped and avoided.
const MAX_BAD_DATA: u32 = 3;
/// Candidates probed per evaluation.
const MAX_PROBES: usize = 8;
const PROBE_TIMEOUT: Duration = Duration::from_secs(10);

/// One entry of `pubs.json`, validated.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct DefaultPub {
    pub name: String,
    pub invite: String,
    /// Feed id of the pub.
    pub feed: String,
}

/// A pub this node uses.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct PubInfo {
    pub feed: String,
    /// Display name from the pub's profile, if known.
    pub name: Option<String>,
    /// Chosen automatically from the directory (not configured).
    pub auto: bool,
    pub connected: bool,
}

/// Parses a `pubs.json` document strictly:
/// `{"version":1,"pubs":[{"name":"…","invite":"hop1.…"}, …]}` with at most
/// 32 pubs, names 1..=64 chars, every invite a valid **pub** invite.
/// Kotlin: `uniffi.hop.parsePubsJson(text)`.
#[uniffi::export]
pub fn parse_pubs_json(text: String) -> Result<Vec<DefaultPub>, HopError> {
    let bad = |m: &str| HopError::invalid(format!("pubs.json: {m}"));
    if text.len() > 64 * 1024 {
        return Err(bad("too large"));
    }
    let v: serde_json::Value = serde_json::from_str(&text).map_err(|_| bad("not JSON"))?;
    let obj = v.as_object().ok_or_else(|| bad("not an object"))?;
    if obj.get("version").and_then(|v| v.as_u64()) != Some(1) {
        return Err(bad("unsupported version"));
    }
    let list = obj
        .get("pubs")
        .and_then(|p| p.as_array())
        .ok_or_else(|| bad("no pubs list"))?;
    if list.len() > 32 {
        return Err(bad("too many pubs"));
    }
    let mut out: Vec<DefaultPub> = Vec::new();
    for p in list {
        let name = p.get("name").and_then(|n| n.as_str()).unwrap_or("").trim();
        let invite = p
            .get("invite")
            .and_then(|n| n.as_str())
            .unwrap_or("")
            .trim();
        if name.is_empty() || name.chars().count() > 64 || name.chars().any(char::is_control) {
            return Err(bad("bad pub name"));
        }
        let inv = Invite::decode(invite).map_err(|e| bad(&e.to_string()))?;
        if !inv.is_pub() {
            return Err(bad(&format!("{name} is not a pub invite")));
        }
        let feed = inv.inviter.to_feed_id();
        if out.iter().any(|d| d.feed == feed) {
            continue;
        }
        out.push(DefaultPub {
            name: name.to_string(),
            invite: invite.to_string(),
            feed,
        });
    }
    Ok(out)
}

/// The default pubs baked into this build. Kotlin: `uniffi.hop.bakedDefaultPubs()`.
#[uniffi::export]
pub fn baked_default_pubs() -> Vec<DefaultPub> {
    parse_pubs_json(BAKED_PUBS_JSON.to_string()).unwrap_or_default()
}

/// The default pubs for the CLI and `hop-pub`: `pubs.json` from GitHub,
/// cached in `dir` and refreshed at most once a day (ETag, 10 s timeout,
/// strict validation); on any problem the cached or baked list is used.
#[cfg(not(target_os = "android"))]
pub fn default_pubs_cached(dir: &std::path::Path) -> Vec<DefaultPub> {
    let cache = dir.join("pubs.json");
    let etag_file = dir.join("pubs.json.etag");
    let cached = std::fs::read_to_string(&cache)
        .ok()
        .and_then(|t| parse_pubs_json(t).ok())
        .filter(|l| !l.is_empty());
    let checked = dir.join("pubs.json.checked");
    let fresh = std::fs::metadata(&checked)
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| t.elapsed().ok())
        .is_some_and(|age| age < Duration::from_secs(24 * 60 * 60));
    if fresh {
        return cached.unwrap_or_else(baked_default_pubs);
    }
    let _ = std::fs::create_dir_all(dir);
    let _ = std::fs::write(&checked, b"");
    let etag = std::fs::read_to_string(&etag_file)
        .ok()
        .filter(|_| cached.is_some());
    // HOP_PUBS_URL overrides the source (testing, mirrors).
    let url = std::env::var("HOP_PUBS_URL").unwrap_or_else(|_| PUBS_JSON_URL.to_string());
    match fetch_pubs_json(&url, etag.as_deref()) {
        Some(FetchResult::Fresh(body, tag)) => {
            if let Ok(list) = parse_pubs_json(body.clone())
                && !list.is_empty()
            {
                let _ = std::fs::create_dir_all(dir);
                let _ = std::fs::write(&cache, &body);
                match tag {
                    Some(t) => {
                        let _ = std::fs::write(&etag_file, t);
                    }
                    None => {
                        let _ = std::fs::remove_file(&etag_file);
                    }
                }
                return list;
            }
        }
        Some(FetchResult::NotModified) | None => {}
    }
    cached.unwrap_or_else(baked_default_pubs)
}

#[cfg(not(target_os = "android"))]
enum FetchResult {
    Fresh(String, Option<String>),
    NotModified,
}

#[cfg(not(target_os = "android"))]
fn fetch_pubs_json(url: &str, etag: Option<&str>) -> Option<FetchResult> {
    #[allow(deprecated)] // the same provider iroh uses
    let _ = rustls::crypto::ring::default_provider().install_default();
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .ok()?;
    rt.block_on(async {
        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(10))
            .connect_timeout(Duration::from_secs(10))
            .user_agent(format!("hop/{}", crate::VERSION))
            .build()
            .ok()?;
        let mut req = client.get(url);
        if let Some(e) = etag {
            req = req.header("If-None-Match", e.trim());
        }
        let resp = req.send().await.ok()?;
        if resp.status() == reqwest::StatusCode::NOT_MODIFIED {
            return Some(FetchResult::NotModified);
        }
        if !resp.status().is_success() {
            return None;
        }
        let tag = resp
            .headers()
            .get("etag")
            .and_then(|v| v.to_str().ok())
            .map(str::to_string);
        let bytes = resp.bytes().await.ok()?;
        if bytes.len() > 64 * 1024 {
            return None;
        }
        Some(FetchResult::Fresh(
            String::from_utf8(bytes.to_vec()).ok()?,
            tag,
        ))
    })
}

fn keys_from(v: Option<Vec<u8>>) -> Vec<PublicKey> {
    v.unwrap_or_default()
        .as_chunks::<32>()
        .0
        .iter()
        .map(|c| PublicKey(*c))
        .collect()
}

fn keys_to(v: &[PublicKey]) -> Vec<u8> {
    v.iter().flat_map(|k| k.0).collect()
}

#[derive(Clone, Copy, Debug, Default)]
pub(crate) struct Health {
    ok: u32,
    failed: u32,
    best_rtt: Option<Duration>,
}

impl Health {
    /// Higher is better: uptime seen, then round-trip time.
    fn score(&self) -> (u32, i64) {
        let total = self.ok + self.failed;
        let uptime = (self.ok * 100).checked_div(total).unwrap_or(0);
        let rtt = self
            .best_rtt
            .map(|d| d.as_millis() as i64)
            .unwrap_or(i64::MAX / 2);
        (uptime, -rtt)
    }
}

impl HopNode {
    fn meta_keys(&self, key: &str) -> Vec<PublicKey> {
        keys_from(self.store().meta_get(key).ok().flatten())
    }

    fn set_meta_keys(&self, key: &str, v: &[PublicKey]) {
        let _ = self.store().meta_set(key, &keys_to(v));
    }

    /// Pubs from `NodeConfig.pubs` (default + added by the user).
    fn configured_pubs(&self) -> HashSet<PublicKey> {
        self.inner
            .config
            .pubs
            .iter()
            .filter_map(|c| Invite::decode(c).ok())
            .map(|i| i.inviter)
            .collect()
    }

    /// Pub side: publish my directory when the pubs among my members changed.
    pub fn refresh_pub_directory(&self) -> Result<(), HopError> {
        if !self.inner.opts.is_pub || self.is_restoring() {
            return Ok(());
        }
        let (want, have, forked) = {
            let store = self.store();
            (
                store.my_member_pubs()?,
                store.pub_directory(&self.inner.me)?,
                store.my_fork()?.is_some(),
            )
        };
        if forked {
            return Ok(());
        }
        let have_set: HashSet<_> = have.iter().collect();
        let want_set: HashSet<_> = want.iter().collect();
        if want_set != have_set && !(want.is_empty() && !self.has_published_directory()) {
            tracing::info!(pubs = want.len(), "publishing pub directory");
            self.publish_raw(Content::PubDirectory { pubs: want })?;
        }
        Ok(())
    }

    fn has_published_directory(&self) -> bool {
        self.store()
            .has_kind(&self.inner.me, hop_proto::ContentKind::PubDirectory)
            .unwrap_or(false)
    }

    /// Pubs listed by the directories of the pubs I use (configured ones).
    fn directory_candidates(&self) -> Vec<PublicKey> {
        let sources = self.configured_pubs();
        let store = self.store();
        let blocked = store.blocked_by_me().unwrap_or_default();
        let mut out = Vec::new();
        let mut seen = HashSet::new();
        for s in sources {
            for p in store.pub_directory(&s).unwrap_or_default() {
                if p != self.inner.me && !blocked.contains(&p) && seen.insert(p) {
                    out.push(p);
                }
            }
        }
        out
    }

    /// One maintenance pass: drop failing automatic pubs, and (daily, or
    /// when fewer than wanted) probe the directory and join the best.
    pub(crate) async fn maintain_pubs(self: Arc<Self>, force: bool) {
        if self.inner.opts.is_pub {
            if let Err(e) = self.refresh_pub_directory() {
                tracing::warn!("pub directory: {e}");
            }
            return;
        }
        let enabled = self.auto_pubs_enabled();
        let mut auto = self.meta_keys(META_AUTO_PUBS);
        if !enabled {
            if !auto.is_empty() {
                for p in &auto {
                    let _ = self.store().remove_pub(p);
                }
                self.set_meta_keys(META_AUTO_PUBS, &[]);
                self.with_net(|n| n.refresh());
            }
            return;
        }
        let mut avoid = self.meta_keys(META_AVOID_PUBS);
        // Drop misbehaving or unreachable automatic pubs.
        let failing: Vec<PublicKey> = self
            .with_net(|n| {
                auto.iter()
                    .filter(|p| {
                        n.dial_failures(p) >= MAX_DIAL_FAILURES
                            || n.bad_data_from(p) >= MAX_BAD_DATA
                    })
                    .copied()
                    .collect()
            })
            .unwrap_or_default();
        for p in &failing {
            tracing::info!(pub_ = %p.to_feed_id(), "dropping an unreachable or misbehaving pub");
            let _ = self.store().remove_pub(p);
            auto.retain(|a| a != p);
            if !avoid.contains(p) {
                avoid.push(*p);
            }
        }
        if !failing.is_empty() {
            self.set_meta_keys(META_AUTO_PUBS, &auto);
            self.set_meta_keys(META_AVOID_PUBS, &avoid);
        }

        let configured = self.configured_pubs();
        let wanted = MAX_AUTO_PUBS.min(MAX_TOTAL_PUBS.saturating_sub(configured.len()));
        let last = self
            .store()
            .meta_get(META_AUTO_EVAL)
            .ok()
            .flatten()
            .and_then(|v| <[u8; 8]>::try_from(v.as_slice()).ok())
            .map(i64::from_be_bytes)
            .unwrap_or(0);
        let due = hop_proto::now_ms() - last >= EVAL_EVERY_MS;
        let candidates: Vec<PublicKey> = self
            .directory_candidates()
            .into_iter()
            .filter(|p| !configured.contains(p) && !avoid.contains(p))
            .collect();
        if !(force || due || auto.len() < wanted) || candidates.is_empty() {
            return;
        }
        // Probe current automatic pubs and new candidates.
        let mut probe: Vec<PublicKey> = auto.clone();
        for c in &candidates {
            if probe.len() >= MAX_PROBES.max(auto.len()) {
                break;
            }
            if !probe.contains(c) {
                probe.push(*c);
            }
        }
        for p in &probe {
            let rtt = match self.net_handle() {
                Some(net) => net.probe(*p, PROBE_TIMEOUT).await,
                None => return,
            };
            let mut h = lock(&self.inner.pub_health);
            let e = h.entry(*p).or_default();
            match rtt {
                Some(d) => {
                    e.ok += 1;
                    e.best_rtt = Some(e.best_rtt.map_or(d, |b| b.min(d)));
                }
                None => e.failed += 1,
            }
        }
        let health = lock(&self.inner.pub_health).clone();
        let mut ranked: Vec<PublicKey> = probe
            .into_iter()
            .filter(|p| health.get(p).is_some_and(|h| h.ok > 0))
            .collect();
        ranked
            .sort_by_key(|p| std::cmp::Reverse(health.get(p).copied().unwrap_or_default().score()));
        ranked.truncate(wanted);
        // Join new picks, leave automatic pubs no longer chosen.
        for p in &auto {
            if !ranked.contains(p) {
                let _ = self.store().remove_pub(p);
            }
        }
        for p in &ranked {
            if !auto.contains(p) {
                tracing::info!(pub_ = %p.to_feed_id(), "joining a community pub");
                let mut store = self.store();
                let _ = store.add_pub(p, None);
                let _ = store.add_pending_accept(p, &[0; 16]);
            }
        }
        self.with_net(|n| {
            for p in &ranked {
                if !auto.contains(p) {
                    n.accept_invite(*p, [0; 16]);
                }
            }
        });
        self.set_meta_keys(META_AUTO_PUBS, &ranked);
        let _ = self
            .store()
            .meta_set(META_AUTO_EVAL, &hop_proto::now_ms().to_be_bytes());
        self.with_net(|n| n.refresh());
        self.emit(vec![HopEvent::StatusChanged]);
    }

    fn net_handle(&self) -> Option<hop_net::NetHandle> {
        lock(&self.inner.net).as_ref().map(|n| n.handle())
    }

    /// Starts the periodic pub maintenance task (every `every`).
    pub(crate) fn spawn_pub_task(&self, every: Duration) -> JoinHandle<()> {
        let weak = Arc::downgrade(&self.inner);
        self.inner.handle.spawn(async move {
            let mut first = true;
            loop {
                let wait = if first {
                    every.min(Duration::from_secs(20))
                } else {
                    every
                };
                first = false;
                tokio::time::sleep(wait).await;
                let Some(inner) = weak.upgrade() else {
                    return;
                };
                let node = Arc::new(HopNode { inner });
                node.clone().maintain_pubs(false).await;
            }
        })
    }

    pub(crate) fn pub_task_every(&self) -> Duration {
        self.inner
            .opts
            .pub_maintenance_every
            .unwrap_or(Duration::from_secs(10 * 60))
    }
}

pub(crate) type HealthMap = HashMap<PublicKey, Health>;

pub(crate) fn new_health() -> std::sync::Mutex<HealthMap> {
    std::sync::Mutex::new(HashMap::new())
}

#[uniffi::export]
impl HopNode {
    /// Joins a pub by its node id alone (open pubs accept anyone). Used for
    /// a pub found in a directory or typed by the user. Kotlin: `joinPub`.
    pub fn join_pub(&self, feed: String) -> Result<(), HopError> {
        let pk = PublicKey::parse(&feed).map_err(|_| HopError::invalid("not a feed id"))?;
        if pk == self.inner.me {
            return Err(HopError::invalid("that's you"));
        }
        {
            let mut store = self.store();
            if store.is_blocked(&pk)? {
                return Err(HopError::invalid("you blocked this pub"));
            }
            store.add_pub(&pk, None)?;
            store.add_pending_accept(&pk, &[0; 16])?;
        }
        let mut avoid = self.meta_keys(META_AVOID_PUBS);
        avoid.retain(|a| *a != pk);
        self.set_meta_keys(META_AVOID_PUBS, &avoid);
        self.with_net(|n| {
            n.refresh();
            n.accept_invite(pk, [0; 16]);
        });
        self.emit(vec![HopEvent::StatusChanged]);
        Ok(())
    }

    /// Stops using a pub: no longer dialed, pinned or replicated, and never
    /// chosen automatically again. Remove it from `NodeConfig.pubs` too, or
    /// it is added back on the next open.
    pub fn remove_pub(&self, feed: String) -> Result<(), HopError> {
        let pk = PublicKey::parse(&feed).map_err(|_| HopError::invalid("not a feed id"))?;
        {
            let mut store = self.store();
            store.remove_pub(&pk)?;
            for (inviter, nonce) in store.pending_accepts()? {
                if inviter == pk {
                    store.remove_pending_accept(&inviter, &nonce)?;
                }
            }
        }
        let mut auto = self.meta_keys(META_AUTO_PUBS);
        auto.retain(|a| *a != pk);
        self.set_meta_keys(META_AUTO_PUBS, &auto);
        let mut avoid = self.meta_keys(META_AVOID_PUBS);
        if !avoid.contains(&pk) {
            avoid.push(pk);
        }
        self.set_meta_keys(META_AVOID_PUBS, &avoid);
        self.with_net(|n| n.refresh());
        self.emit(vec![HopEvent::StatusChanged]);
        Ok(())
    }

    /// The pubs I use, configured and automatic.
    pub fn pubs_info(&self) -> Result<Vec<PubInfo>, HopError> {
        let auto: HashSet<PublicKey> = self.meta_keys(META_AUTO_PUBS).into_iter().collect();
        let connected: HashSet<PublicKey> = self.connected_peers().into_iter().collect();
        let store = self.store();
        let mut out = Vec::new();
        for (pk, _) in store.pubs()? {
            let name = store.profile(&pk).ok().and_then(|p| p.display_name);
            out.push(PubInfo {
                feed: pk.to_feed_id(),
                name,
                auto: auto.contains(&pk),
                connected: connected.contains(&pk),
            });
        }
        Ok(out)
    }

    /// Pubs listed in the directories of the pubs I use.
    pub fn pub_directory(&self) -> Vec<String> {
        self.directory_candidates()
            .into_iter()
            .map(|p| p.to_feed_id())
            .collect()
    }

    /// "Use community pubs automatically" (default on; persisted).
    pub fn set_auto_pubs(&self, on: bool) -> Result<(), HopError> {
        if on {
            self.store().meta_delete(META_AUTO_OFF)?;
        } else {
            self.store().meta_set(META_AUTO_OFF, b"1")?;
        }
        let node = HopNode {
            inner: self.inner.clone(),
        };
        self.inner
            .handle
            .spawn(async move { Arc::new(node).maintain_pubs(on).await });
        Ok(())
    }

    pub fn auto_pubs_enabled(&self) -> bool {
        self.store()
            .meta_get(META_AUTO_OFF)
            .ok()
            .flatten()
            .is_none()
    }

    /// Runs pub maintenance now (directory, automatic choice) and waits.
    pub fn maintain_pubs_now(&self) {
        let node = Arc::new(HopNode {
            inner: self.inner.clone(),
        });
        self.block_on(node.maintain_pubs(true));
    }

    /// The seq at which my own feed forked (another machine runs my
    /// identity), if it did. Publishing is refused once forked.
    pub fn own_fork(&self) -> Option<u64> {
        self.store().my_fork().ok().flatten()
    }

    /// Another installation used my key, so my feed here went apart from the copy my peers
    /// hold and posts from here reach no one. [HopNode::refetch_own_feed] fixes it.
    pub fn own_feed_apart(&self) -> bool {
        !self.inner.linked && self.store().my_feed_apart().unwrap_or(false)
    }

    /// A [HopNode::refetch_own_feed] is still waiting for a peer to hand my feed back.
    pub fn own_feed_refetching(&self) -> bool {
        self.inner
            .refetching
            .load(std::sync::atomic::Ordering::Relaxed)
    }

    /// Gets my feed going again after another installation used my key (backup words restored
    /// on a second device instead of linking it). The two copies' feeds went apart: a recorded
    /// fork stops publishing here, and even without one, peers refuse what follows a message
    /// they don't hold, so posts from here stop reaching anyone. Drops my messages from the fork
    /// (or all of them when none was recorded) and fetches my feed back from peers the way a
    /// restore does, holding publishing until it arrives. The other installation must stop
    /// using my key first. Returns the seq it dropped from.
    pub fn refetch_own_feed(&self) -> Result<u64, HopError> {
        if self.inner.linked {
            return Err(HopError::invalid(
                "a linked device's feed is its main device's to fix",
            ));
        }
        let at = {
            let mut store = self.store();
            let at = store.my_fork()?.unwrap_or(1);
            store.drop_own_feed_from(at)?;
            store.meta_set(crate::node::META_RESTORE, crate::node::META_REFETCH)?;
            at
        };
        self.inner
            .refetching
            .store(true, std::sync::atomic::Ordering::Relaxed);
        self.inner
            .restoring
            .store(true, std::sync::atomic::Ordering::Relaxed);
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.set_restoring(true);
            net.resend_from(self.inner.me, at);
        }
        self.emit(vec![HopEvent::TimelineChanged, HopEvent::StatusChanged]);
        Ok(at)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn baked_list_is_valid() {
        let list = parse_pubs_json(BAKED_PUBS_JSON.to_string()).unwrap();
        assert_eq!(list, baked_default_pubs());
    }

    #[test]
    fn bad_documents_are_rejected() {
        for bad in [
            "",
            "[]",
            "{\"version\":2,\"pubs\":[]}",
            "{\"version\":1}",
            "{\"version\":1,\"pubs\":[{\"name\":\"x\",\"invite\":\"hop1.zzz\"}]}",
            "{\"version\":1,\"pubs\":[{\"name\":\"\",\"invite\":\"x\"}]}",
        ] {
            assert!(parse_pubs_json(bad.to_string()).is_err(), "{bad}");
        }
    }

    #[test]
    fn non_pub_invites_are_rejected() {
        let inv = Invite {
            inviter: hop_proto::Identity::generate().public(),
            addr: Default::default(),
            nonce: [1; 16],
            flags: 0,
        }
        .encode();
        let doc = format!("{{\"version\":1,\"pubs\":[{{\"name\":\"x\",\"invite\":\"{inv}\"}}]}}");
        assert!(parse_pubs_json(doc).is_err());
        let pubinv = Invite {
            flags: hop_proto::invite::FLAG_PUB,
            ..Invite::decode(&inv).unwrap()
        }
        .encode();
        let doc = format!(
            "{{\"version\":1,\"pubs\":[{{\"name\":\"x\",\"invite\":\"{pubinv}\"}},{{\"name\":\"y\",\"invite\":\"{pubinv}\"}}]}}"
        );
        assert_eq!(
            parse_pubs_json(doc).unwrap().len(),
            1,
            "duplicates collapse"
        );
    }
}
