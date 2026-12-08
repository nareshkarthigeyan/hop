//! Pub connections are pinned: they never count against the outbound limit,
//! are never rotated out, and are redialed after the pub restarts.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use hop_net::iroh::address_lookup::MemoryLookup;
use hop_net::{Net, NetConfig};
use hop_proto::{Content, Identity};
use hop_store::Store;

async fn start(
    lookup: &MemoryLookup,
    id: &Identity,
    max_outbound: usize,
) -> (Arc<Mutex<Store>>, Net) {
    let store = Arc::new(Mutex::new(Store::open_in_memory(id.clone()).unwrap()));
    let dir = tempfile::tempdir().unwrap().keep();
    let blobs = Arc::new(Mutex::new(
        hop_store::BlobStore::open(&dir, 1 << 20).unwrap(),
    ));
    let cfg = NetConfig {
        max_outbound,
        ..NetConfig::local_test(lookup.clone())
    };
    let net = Net::start(store.clone(), blobs, id, cfg).await.unwrap();
    (store, net)
}

async fn eventually(secs: u64, mut f: impl FnMut() -> bool) -> bool {
    for _ in 0..secs * 10 {
        if f() {
            return true;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    false
}

#[tokio::test(flavor = "multi_thread")]
async fn pub_connection_is_pinned_and_redialed() {
    let lookup = MemoryLookup::new();
    let a = Identity::generate();
    // One outbound slot, several followed feeds competing for it.
    let (sa, na) = start(&lookup, &a, 1).await;
    let mut others = Vec::new();
    for _ in 0..3 {
        let id = Identity::generate();
        let (s, n) = start(&lookup, &id, 1).await;
        let m = s
            .lock()
            .unwrap()
            .publish(Content::post("hi", None, None, None))
            .unwrap();
        n.announce(&m, false);
        let f = sa
            .lock()
            .unwrap()
            .publish(Content::Follow { feed: id.public() })
            .unwrap();
        na.announce(&f, true);
        others.push((id, s, n));
    }
    // The single slot is in use before the pub is added.
    assert!(
        eventually(10, || others
            .iter()
            .any(|(id, _, _)| na.is_connected(&id.public())))
        .await,
        "a followed peer connects"
    );

    let p = Identity::generate();
    let (_sp, np) = start(&lookup, &p, 1).await;
    sa.lock().unwrap().add_pub(&p.public(), None).unwrap();
    na.refresh();
    assert!(
        eventually(5, || na.is_connected(&p.public())).await,
        "pub dialed even though the outbound slot is taken"
    );

    // Through several rotation periods (local_test rotates every 5 s, faster
    // when feeds are uncovered) the pub stays connected and the regular slot
    // keeps being used by a followed peer.
    for _ in 0..120 {
        tokio::time::sleep(Duration::from_millis(100)).await;
        assert!(na.is_connected(&p.public()), "pub rotated out");
    }
    // Rotation churns the regular slot, but it stays in use next to the pub.
    assert!(
        eventually(10, || others
            .iter()
            .any(|(id, _, _)| na.is_connected(&id.public())))
        .await,
        "the pub must not take the regular outbound slot"
    );

    // The pub restarts (same identity, new process): A redials it.
    np.shutdown().await;
    assert!(
        eventually(10, || !na.is_connected(&p.public())).await,
        "pub went away"
    );
    tokio::time::sleep(Duration::from_secs(2)).await;
    let (_sp2, np2) = start(&lookup, &p, 1).await;
    assert!(
        eventually(15, || na.is_connected(&p.public())).await,
        "pub redialed after restart"
    );

    np2.shutdown().await;
    na.shutdown().await;
    for (_, _, n) in others {
        n.shutdown().await;
    }
}
