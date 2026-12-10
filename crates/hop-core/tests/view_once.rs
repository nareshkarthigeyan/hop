//! chat lane (#121): view-once photos end to end over real iroh endpoints on localhost.

mod common;

use std::sync::{Arc, Mutex};

use common::*;
use hop_core::{HopEvent, HopListener, HopNode};

type Records = Arc<Mutex<Vec<(u8, Vec<u8>)>>>;

#[derive(Clone, Default)]
struct Keys(Records);

impl HopListener for Keys {
    fn on_event(&self, event: HopEvent) {
        if let HopEvent::ChatApp { kind, data, .. } = event {
            self.0.lock().unwrap().push((kind, data));
        }
    }
}

fn friends(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(a, b) && holds(b, a)).is_some());
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

#[test]
fn only_the_recipient_opens_it_and_only_once() {
    let mut net = Net::new();
    let (a, b, c) = (net.node(), net.node(), net.node());
    friends(&a, &b);
    friends(&a, &c); // C replicates A's feed, sealed messages to B included
    let keys = Keys::default();
    b.set_listener(Box::new(keys.clone()));
    let c_keys = Keys::default();
    c.set_listener(Box::new(c_keys.clone()));

    let secret = b"a very secret photo".repeat(40);
    let card = a
        .chat_view_once_send(
            b.feed_id(),
            "📷 Photo · view once\nUpdate Hop to open it".into(),
            secret.clone(),
            br#"{"t":0}"#.to_vec(),
        )
        .unwrap();
    assert_eq!(card.app_card, Some(34));
    // The sender's own copy keeps no key.
    assert!(card.apps[0].data[..32].iter().all(|x| *x == 0));
    let hash = hex(&card.apps[0].data[32..64]);

    // B hears the key once, in the event.
    assert!(wait_until(T, || keys.0.lock().unwrap().iter().any(|(k, _)| *k == 34)).is_some());
    let data = keys
        .0
        .lock()
        .unwrap()
        .iter()
        .find(|(k, _)| *k == 34)
        .unwrap()
        .1
        .clone();
    let key = data[..32].to_vec();
    assert!(key.iter().any(|x| *x != 0));
    assert_eq!(hex(&data[32..64]), hash);
    // ... while B's stored card has it zeroed.
    let to_a = a.feed_id();
    assert!(
        wait_until(T, || b
            .chat_messages(to_a.clone(), 50)
            .unwrap()
            .iter()
            .any(|i| i.app_card == Some(34)))
        .is_some()
    );
    let theirs = b
        .chat_messages(to_a.clone(), 50)
        .unwrap()
        .into_iter()
        .find(|i| i.app_card == Some(34))
        .unwrap();
    assert!(theirs.apps[0].data[..32].iter().all(|x| *x == 0));

    // C holds A's feed but never sees the record or the key, and can't open the blob.
    assert!(wait_until(T, || holds(&c, &a)).is_some());
    assert!(c_keys.0.lock().unwrap().iter().all(|(k, _)| *k != 34));
    assert!(
        c.chat_previews()
            .unwrap()
            .iter()
            .all(|p| p.chat != b.feed_id())
    );
    c.view_once_fetch(hash.clone(), 4096, a.feed_id()).unwrap();
    std::thread::sleep(std::time::Duration::from_secs(3));
    assert_eq!(c.view_once_open(hash.clone(), vec![0u8; 32]), None);
    assert_eq!(c.view_once_open(hash.clone(), vec![7u8; 32]), None);

    // B: the ciphertext arrives, opens once, then it's gone.
    assert!(wait_until(T, || b.view_once_held(hash.clone())).is_some());
    let plain = b.view_once_open(hash.clone(), key.clone()).unwrap();
    assert_eq!(plain, secret);
    assert!(!b.view_once_held(hash.clone()));
    assert_eq!(b.view_once_open(hash.clone(), key.clone()), None);

    // The sender drops its copy when told it was opened.
    assert!(a.view_once_forget(hash.clone()));
    assert!(!a.view_once_held(hash));
}
