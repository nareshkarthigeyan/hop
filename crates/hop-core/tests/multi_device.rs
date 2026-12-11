//! Multi-device accounts (#126) end to end over real iroh endpoints on localhost: linking
//! with approval and history, reading on a linked device (v4 slots and forwarded messages),
//! writing through the main device, read marks, sessions and revocation.

mod common;

use std::sync::mpsc;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use common::*;
use hop_core::{ChatSendInput, HopEvent, HopListener, HopNode, NodeConfig, SessionView};

struct Events(Mutex<mpsc::Sender<HopEvent>>);

impl HopListener for Events {
    fn on_event(&self, e: HopEvent) {
        let _ = self.0.lock().unwrap().send(e);
    }
}

fn listen(n: &HopNode) -> mpsc::Receiver<HopEvent> {
    let (tx, rx) = mpsc::channel();
    n.set_listener(Box::new(Events(Mutex::new(tx))));
    rx
}

fn text(t: &str) -> ChatSendInput {
    ChatSendInput {
        text: t.into(),
        reply_to: None,
        media: vec![],
        shared_post_id: None,
    }
}

const FOREVER: SessionView = SessionView {
    max_age_days: 0,
    idle_days: 0,
    sign_out_on_close: false,
};

fn webp(n: usize, seed: u32) -> Vec<u8> {
    let mut v = Vec::with_capacity(n);
    v.extend_from_slice(b"RIFF");
    v.extend_from_slice(&((n - 8) as u32).to_le_bytes());
    v.extend_from_slice(b"WEBPVP8 ");
    let mut x = seed.wrapping_mul(2654435761).wrapping_add(1);
    while v.len() < n {
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        v.push(x as u8);
    }
    v
}

fn texts(n: &HopNode, chat: &str) -> Vec<String> {
    n.chat_messages(chat.to_string(), 200)
        .unwrap_or_default()
        .into_iter()
        .filter_map(|i| i.text)
        .collect()
}

/// Links a new device to `main` (approving it with `history`) and starts it.
fn link(
    net: &mut Net,
    main: &HopNode,
    events: &mpsc::Receiver<HopEvent>,
    history: u8,
    session: SessionView,
) -> Arc<HopNode> {
    let code = main.link_code().unwrap();
    assert!(code.starts_with("hopd1."));
    let dir = net.dir();
    let preview = hop_core::link_prepare(dir.clone(), code.clone()).unwrap();
    assert_eq!(preview.account, main.feed_id());
    let opts = net.opts(false);
    let d2 = dir.clone();
    let t = std::thread::spawn(move || {
        HopNode::link_with(&d2, &code, "Laptop", 2, NodeConfig::default(), opts)
    });
    // The main device is asked, with the same digits.
    let (device, digits) = loop {
        match events.recv_timeout(T).expect("a link request") {
            HopEvent::DeviceLinkRequest {
                device,
                confirm_code,
                name,
                ..
            } => {
                assert_eq!(name, "Laptop");
                break (device, confirm_code);
            }
            _ => continue,
        }
    };
    assert_eq!(digits, preview.confirm_code);
    main.link_approve(device, history, session).unwrap();
    let linked = t.join().unwrap().expect("linked");
    linked.start().unwrap();
    linked
}

/// Main device `a` with a friend `c` (mutual follows).
fn setup(net: &mut Net) -> (Arc<HopNode>, mpsc::Receiver<HopEvent>, Arc<HopNode>) {
    let a = net.node();
    let rx = listen(&a);
    let c = net.node();
    a.post("hello from a".into(), None, None).unwrap();
    c.post("hello from c".into(), None, None).unwrap();
    a.follow(c.feed_id()).unwrap();
    c.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c) && holds(&c, &a)).is_some());
    (a, rx, c)
}

#[test]
fn link_read_write_and_revoke() {
    let mut net = Net::new();
    let (a, rx, c) = setup(&mut net);
    let (to_a, to_c) = (a.feed_id(), c.feed_id());

    // History: a message from before the link.
    c.chat_send(to_a.clone(), text("before the link")).unwrap();
    assert!(
        wait_until(T, || texts(&a, &to_c)
            .contains(&"before the link".to_string()))
        .is_some()
    );

    let b = link(&mut net, &a, &rx, 1, FOREVER);
    assert!(b.is_linked_device());
    assert!(!a.is_linked_device());
    assert_eq!(b.feed_id(), a.feed_id(), "same account");
    let devs = a.devices().unwrap();
    assert_eq!(devs.len(), 2);
    assert!(devs[0].is_main && devs[0].this_device);
    assert_eq!(devs[1].name, "Laptop");
    assert!(
        wait_until(T, || texts(&b, &to_c)
            .contains(&"before the link".to_string()))
        .is_some(),
        "history arrives on the linked device"
    );
    assert!(
        wait_until(T, || has_post(&b, &to_a, "hello from a")).is_some(),
        "the account feed replicates to the linked device"
    );

    // Someone writes to the account: the linked device reads it too (v4 once c knows the
    // device list, forwarded before).
    let a_pk = a.public_key();
    assert!(wait_until(T, || c.head_seq(&a_pk) >= a.head_seq(&a_pk)).is_some());
    c.chat_send(to_a.clone(), text("hi both")).unwrap();
    assert!(wait_until(T, || texts(&b, &to_c).contains(&"hi both".to_string())).is_some());

    // The linked device writes through the main device.
    let sent = b.chat_send(to_c.clone(), text("from the laptop")).unwrap();
    assert!(sent.from_me);
    assert!(
        wait_until(T, || texts(&c, &to_a)
            .contains(&"from the laptop".to_string()))
        .is_some(),
        "the main device published the laptop's message"
    );
    assert!(
        wait_until(T, || texts(&a, &to_c)
            .contains(&"from the laptop".to_string()))
        .is_some()
    );
    assert!(
        wait_until(T, || texts(&b, &to_c)
            .contains(&"from the laptop".to_string()))
        .is_some(),
        "and the laptop sees it as sent"
    );
    assert!(wait_until(T, || b.pending_requests().unwrap().is_empty()).is_some());
    b.post("posted on the laptop".into(), None, None).unwrap();
    assert!(
        wait_until(T, || has_post(&c, &to_a, "posted on the laptop")).is_some(),
        "a post from the laptop appears in the account's feed"
    );

    // A photo posted on the laptop: the main device fetches it from the laptop first.
    let img = hop_core::ImageInput {
        data: webp(20_000, 1),
        preview: webp(300, 2),
        width: 1080,
        height: 720,
        mime: "image/webp".into(),
    };
    let data = img.data.clone();
    let p = b
        .post_with_images("a photo from the laptop".into(), None, None, vec![img])
        .unwrap();
    let h = p.images[0].hash.clone();
    assert!(
        wait_until(Duration::from_secs(40), || c.image(h.clone()).as_ref()
            == Some(&data))
        .is_some(),
        "the photo reaches friends"
    );

    // Read marks follow the account.
    c.chat_send(to_a.clone(), text("unread on both")).unwrap();
    let unread = |n: &HopNode| {
        n.chat_previews()
            .unwrap()
            .iter()
            .find(|p| p.chat == to_c)
            .is_some_and(|p| p.unread > 0)
    };
    assert!(wait_until(T, || unread(&a) && unread(&b)).is_some());
    let _ = a.chat_messages(to_c.clone(), 50).unwrap(); // opening it reads it
    assert!(
        wait_until(T, || !unread(&b)).is_some(),
        "read on the laptop too"
    );

    // Revoke: the laptop erases itself.
    let brx = listen(&b);
    let dev = a.devices().unwrap()[1].device.clone();
    a.device_revoke(dev).unwrap();
    let wiped = wait_until(T, || {
        brx.try_iter().any(|e| matches!(e, HopEvent::Wiped { .. }))
    });
    assert!(wiped.is_some(), "the laptop wiped itself");
    assert_eq!(a.devices().unwrap().len(), 1);
}

#[test]
fn a_declined_device_gets_nothing() {
    let mut net = Net::new();
    let a = net.node();
    let rx = listen(&a);
    let code = a.link_code().unwrap();
    let dir = net.dir();
    let opts = net.opts(false);
    let d2 = dir.clone();
    let t = std::thread::spawn(move || {
        HopNode::link_with(&d2, &code, "Tablet", 1, NodeConfig::default(), opts)
    });
    let device = loop {
        if let HopEvent::DeviceLinkRequest { device, .. } = rx.recv_timeout(T).unwrap() {
            break device;
        }
    };
    a.link_deny(device).unwrap();
    assert!(t.join().unwrap().is_err());
    assert!(!HopNode::has_identity_at(std::path::Path::new(&dir)));
    assert_eq!(a.devices().unwrap().len(), 1);
}

#[test]
fn a_session_signs_the_device_out() {
    let mut net = Net::new();
    let (a, rx, _c) = setup(&mut net);
    let b = link(
        &mut net,
        &a,
        &rx,
        0,
        SessionView {
            max_age_days: 1,
            idle_days: 1,
            sign_out_on_close: true,
        },
    );
    let left = b.session_left_ms().expect("a limit");
    assert!(left > 0 && left <= 24 * 3600 * 1000);
    assert!(a.devices().unwrap()[1].ends_ms.is_some());
    // A linked device may only shorten its own session.
    let me = a.devices().unwrap()[1].device.clone();
    assert!(b.device_session(me.clone(), FOREVER).is_err());
    let brx = listen(&b);
    // Sign out when Hop closes.
    assert!(b.app_closing());
    assert!(
        wait_until(T, || brx
            .try_iter()
            .any(|e| matches!(e, HopEvent::Wiped { .. })))
        .is_some()
    );
    assert!(
        wait_until(Duration::from_secs(30), || a.devices().unwrap().len() == 1).is_some(),
        "the main device removes it when it hears"
    );
}

#[test]
fn groups_reach_linked_devices_both_ways() {
    let mut net = Net::new();
    let (a, rx, c) = setup(&mut net);
    let b = link(&mut net, &a, &rx, 2, FOREVER);
    let a_pk = a.public_key();
    assert!(wait_until(T, || c.head_seq(&a_pk) >= a.head_seq(&a_pk)).is_some());
    // A group made after the link: device slots in every message.
    let g = c.create_group("Trio".into(), vec![a.feed_id()]).unwrap();
    c.chat_send(g.id.clone(), text("plans?")).unwrap();
    assert!(
        wait_until(T, || texts(&b, &g.id).contains(&"plans?".to_string())).is_some(),
        "the linked device reads the group"
    );
    b.chat_send(g.id.clone(), text("saturday")).unwrap();
    assert!(
        wait_until(T, || texts(&c, &g.id).contains(&"saturday".to_string())).is_some(),
        "the group hears the linked device"
    );
    // A group made from the linked device.
    let g2 = b
        .create_group("Made on the laptop".into(), vec![c.feed_id()])
        .expect("the main device creates it");
    b.chat_send(g2.id.clone(), text("first")).unwrap();
    assert!(wait_until(T, || texts(&c, &g2.id).contains(&"first".to_string())).is_some());
    assert!(wait_until(T, || texts(&a, &g2.id).contains(&"first".to_string())).is_some());
}

#[test]
fn requests_wait_at_the_pub_while_the_main_device_is_off() {
    let mut net = Net::new();
    let p = net.pub_node();
    let code = p.pub_invite().unwrap();
    let cfg = NodeConfig {
        pubs: vec![code],
        relay_mode: false,
    };
    let a_dir = net.dir();
    let a = net.node_at(&a_dir, cfg.clone());
    let rx = listen(&a);
    a.post("a's first post".into(), None, None).unwrap();
    let a_pk = a.public_key();
    assert!(
        wait_until(T, || p.head_seq(&a_pk) >= 1).is_some(),
        "the pub took a in"
    );
    let b = link(&mut net, &a, &rx, 0, FOREVER);
    assert!(wait_until(T, || p.head_seq(&a_pk) >= a.head_seq(&a_pk)).is_some());

    a.stop();
    b.post("written while the phone was off".into(), None, None)
        .unwrap();
    assert_eq!(b.pending_requests().unwrap().len(), 1);
    let dev = hop_proto::PublicKey::parse(&a.devices().unwrap()[1].device).unwrap();
    assert!(
        wait_until(T, || p.head_seq(&dev) >= 1).is_some(),
        "the pub holds the request (pub has b: {}, b connected to {:?}, b's set {:?})",
        p.head_seq(&dev),
        b.connected_peers(),
        b.replication_set().unwrap().len()
    );
    // b's request reaches the pub; the main device picks it up when it is back.
    std::thread::sleep(Duration::from_secs(2));
    drop(b);
    a.start().unwrap();
    assert!(
        wait_until(Duration::from_secs(40), || has_post(
            &a,
            &a.feed_id(),
            "written while the phone was off"
        ))
        .is_some(),
        "the main device published it from the pub's copy"
    );
}

#[test]
fn the_main_role_moves_without_forking_the_feed() {
    let mut net = Net::new();
    let (a, rx, c) = setup(&mut net);
    let b_dir_holder = net.dirs.len();
    let b = link(&mut net, &a, &rx, 0, FOREVER);
    let b_dir = net.dirs[b_dir_holder].path().to_string_lossy().to_string();
    let a_pk = a.public_key();
    assert!(wait_until(T, || b.head_seq(&a_pk) >= a.head_seq(&a_pk)).is_some());
    let brx = listen(&b);
    let arx = listen(&a);
    let target = a.devices().unwrap()[1].device.clone();
    let before = a.head_seq(&a_pk);
    a.handover_start(target).expect("handover");
    // The old main device erased itself; the target asks to be reopened.
    assert!(
        wait_until(T, || arx
            .try_iter()
            .any(|e| matches!(e, HopEvent::Wiped { .. })))
        .is_some()
    );
    assert!(
        wait_until(T, || brx.try_iter().any(|e| e
            == HopEvent::HandoverState {
                state: "restart".into()
            }))
        .is_some()
    );
    a.stop();
    drop(a);
    b.stop();
    drop(b);
    let b = net.node_at(&b_dir, NodeConfig::default());
    assert!(!b.is_linked_device(), "the laptop is the main device now");
    assert_eq!(b.public_key(), a_pk);
    // Its first record continues the chain: Handover at H, then Devices at H + 1.
    assert_eq!(b.head_seq(&a_pk), before + 2);
    assert_eq!(
        b.devices().unwrap().len(),
        1,
        "the old device keys are revoked"
    );
    b.post("from the new main".into(), None, None).unwrap();
    assert!(
        wait_until(T, || has_post(&c, &a_pk.to_feed_id(), "from the new main")).is_some(),
        "friends follow the same account, no fork"
    );
}
