//! Multi-device accounts (#126) end to end over real iroh endpoints on localhost: linking
//! with approval and history in both directions (the new device dials, or shows a code the
//! main device scans), reading on a linked device (v4 slots and forwarded messages), writing
//! through the main device, read marks, sessions and revocation.

mod common;

use std::sync::mpsc;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use common::*;
use hop_core::{
    ChatSendInput, HopEvent, HopListener, HopNode, LinkWatcher, NodeConfig, SessionView,
};

struct Events(Mutex<mpsc::Sender<HopEvent>>);

impl HopListener for Events {
    fn on_event(&self, e: HopEvent) {
        let _ = self.0.lock().unwrap().send(e);
    }
}

/// The new device's side of a reversed link: who dialed it, and the digits it shows.
struct Dialed(Mutex<mpsc::Sender<(String, String)>>);

impl LinkWatcher for Dialed {
    fn on_dialed(&self, account: String, confirm_code: String) {
        let _ = self.0.lock().unwrap().send((account, confirm_code));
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

/// Links a new device the other way round: the new device shows a request code and `main`
/// scans it, which is the only direction that needs no typing when the new device is a
/// computer with no camera. Everything from the approval on is the forward flow's code.
fn link_by_scan(
    net: &Net,
    dir: String,
    main: &HopNode,
    events: &mpsc::Receiver<HopEvent>,
    history: u8,
    session: SessionView,
) -> Arc<HopNode> {
    let opts = net.opts(false);
    let lookup = net.lookup.clone();
    let shown = hop_core::link_request_code(dir.clone()).unwrap();
    assert!(shown.code.starts_with("hopr1."));
    assert_eq!(
        shown.qr,
        shown.code.to_uppercase(),
        "the QR payload is uppercase"
    );
    assert_eq!(
        hop_core::link_request_code(dir.clone()).unwrap(),
        shown,
        "the same code comes back while it lives, so a recomposing screen doesn't change it"
    );

    let listening = hop_proto::device_link::LinkRequest::parse(&shown.code)
        .unwrap()
        .device;
    let listening = hop_core::hop_net::iroh::PublicKey::from_bytes(listening.as_bytes()).unwrap();
    let addrs = move || {
        lookup
            .get_endpoint_info(listening)
            .map_or(0, |i| i.data.addrs().count())
    };
    let known = addrs();

    let (tx, dialed) = mpsc::channel();
    let d2 = dir.clone();
    let code = shown.code.clone();
    let t = std::thread::spawn(move || {
        HopNode::link_awaiting_with(
            &d2,
            "Desktop",
            2,
            60_000,
            NodeConfig::default(),
            opts,
            Box::new(Dialed(Mutex::new(tx))),
        )
    });
    // The main device scans it. Nothing can be dialed until the new device is listening and
    // its address is in the shared book, which on a real pair of devices is the time it takes
    // to pick the phone up; dialing before that burns the whole 30-second dial timeout. A
    // directory that has waited before leaves the address it had then on file, so what says
    // this wait is listening is one more.
    assert!(
        wait_until(T, || addrs() > known).is_some(),
        "the new device is listening and reachable"
    );
    main.link_scan(code).unwrap();
    let (account, digits) = dialed.recv_timeout(T).expect("the main device dialed");
    assert_eq!(account, main.feed_id());
    // The main device is asked, with the same digits on both screens.
    let (device, sheet_digits) = loop {
        match events.recv_timeout(T).expect("a link request") {
            HopEvent::DeviceLinkRequest {
                device,
                confirm_code,
                name,
                kind,
            } => {
                assert_eq!((name.as_str(), kind), ("Desktop", 2));
                break (device, confirm_code);
            }
            _ => continue,
        }
    };
    assert_eq!(digits, sheet_digits);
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
    // A linked device has only its device key: its words would restore a new, empty account.
    assert!(
        b.export_mnemonic().is_err(),
        "no backup words on a linked device"
    );
    assert!(a.export_mnemonic().is_ok());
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

/// The reversed direction: the main device dials the new device. Linking a computer must
/// need no typing, so the new device shows the QR and the phone with the camera scans it.
#[test]
fn the_main_device_links_a_device_that_shows_a_code() {
    let mut net = Net::new();
    let (a, rx, c) = setup(&mut net);
    let (to_a, to_c) = (a.feed_id(), c.feed_id());

    // A message from before the link, so the history path is exercised too.
    c.chat_send(to_a.clone(), text("before the scan")).unwrap();
    assert!(
        wait_until(T, || texts(&a, &to_c)
            .contains(&"before the scan".to_string()))
        .is_some()
    );

    let dir = net.dir();
    let b = link_by_scan(&net, dir, &a, &rx, 1, FOREVER);
    assert!(b.is_linked_device());
    assert!(!a.is_linked_device());
    assert_eq!(b.feed_id(), a.feed_id(), "same account");
    let devs = a.devices().unwrap();
    assert_eq!(devs.len(), 2);
    assert!(devs[0].is_main && devs[0].this_device);
    assert_eq!((devs[1].name.as_str(), devs[1].kind), ("Desktop", 2));
    assert!(
        wait_until(T, || texts(&b, &to_c)
            .contains(&"before the scan".to_string()))
        .is_some(),
        "history arrives on the scanned device"
    );
    assert!(
        wait_until(T, || has_post(&b, &to_a, "hello from a")).is_some(),
        "the account feed replicates to it"
    );

    // It is a linked device like any other: it writes through the main device.
    b.chat_send(to_c.clone(), text("from the desktop")).unwrap();
    assert!(
        wait_until(T, || texts(&c, &to_a)
            .contains(&"from the desktop".to_string()))
        .is_some(),
        "the main device published the desktop's message"
    );

    // The forward direction still works on the same account: a code pasted into a phone.
    let forward = link(&mut net, &a, &rx, 0, FOREVER);
    assert_eq!(a.devices().unwrap().len(), 3);
    assert!(forward.is_linked_device());
}

/// A wait to be scanned can be stopped. The screen that shows a request code waits for the
/// code's whole life in one call, because the endpoint it binds lives as long as the call and
/// rebinding it would cost a dialer on its way its connection. That call holds the lock that
/// opens a node, so "Paste a code instead", Back and making a new account all wait behind it:
/// `link_cancel` is what gets them their app back, and the directory has to be able to wait
/// again afterwards.
#[test]
fn a_wait_to_be_scanned_stops_when_it_is_cancelled() {
    let mut net = Net::new();
    let a = net.node();
    let rx = listen(&a);
    let dir = net.dir();
    let shown = hop_core::link_request_code(dir.clone()).unwrap();
    let listening = hop_proto::device_link::LinkRequest::parse(&shown.code)
        .unwrap()
        .device;
    let listening = hop_core::hop_net::iroh::PublicKey::from_bytes(listening.as_bytes()).unwrap();

    // The wait the app asks for: the code's whole life, ten minutes of it.
    let life = shown.expires_ms - hop_proto::now_ms();
    assert!(
        life > 8 * 60 * 1000,
        "a fresh code lives ten minutes: {life}"
    );
    let (tx, _dialed) = mpsc::channel();
    let (d2, opts) = (dir.clone(), net.opts(false));
    let t = std::thread::spawn(move || {
        HopNode::link_awaiting_with(
            &d2,
            "Desktop",
            2,
            life,
            NodeConfig::default(),
            opts,
            Box::new(Dialed(Mutex::new(tx))),
        )
    });
    // Stop a wait that has really started: it is listening, and reachable to a dialer.
    let lookup = net.lookup.clone();
    assert!(
        wait_until(T, || lookup.get_endpoint_info(listening).is_some()).is_some(),
        "the new device is listening"
    );
    let asked = Instant::now();
    hop_core::link_cancel(dir.clone());
    let e = match t.join().unwrap() {
        Err(e) => e,
        Ok(_) => panic!("a stopped wait links nothing"),
    };
    let took = asked.elapsed();
    assert!(
        took < Duration::from_secs(15),
        "the wait came back when it was asked to, not ten minutes later at its deadline: \
         {took:?} ({e})"
    );

    // Nothing is left behind in that directory: it binds again, and the code it has been
    // showing all along is scanned and links it for real.
    let b = link_by_scan(&net, dir, &a, &rx, 1, FOREVER);
    assert!(b.is_linked_device());
    assert_eq!(b.feed_id(), a.feed_id(), "same account");
    assert_eq!(a.devices().unwrap().len(), 2);
}

#[test]
fn a_scanned_code_is_refused_once_it_is_not_worth_dialing() {
    let mut net = Net::new();
    let a = net.node();
    assert!(a.link_scan("hopd1.aaaa".into()).is_err(), "a link code");
    assert!(a.link_scan("nonsense".into()).is_err());
    // An expired code is not dialed at all.
    let dir = net.dir();
    let shown = hop_core::link_request_code(dir).unwrap();
    let request = hop_proto::device_link::LinkRequest::parse(&shown.code).unwrap();
    let stale = hop_proto::device_link::LinkRequest {
        expires_ms: 0,
        ..request
    }
    .encode()
    .unwrap();
    let e = a.link_scan(stale).expect_err("expired");
    assert!(format!("{e}").contains("expired"), "{e}");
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

/// The choice the approval sheet starts on, which is every zero: the laptop is a device of
/// the account and stays signed in until somebody signs it out. Then the 30-day option on the
/// same device, so this pins the choices working and not only that zero means zero.
#[test]
fn the_sheets_own_choice_links_a_device_that_never_expires() {
    const DAY: i64 = 24 * 3600 * 1000;
    let mut net = Net::new();
    let a = net.node();
    let rx = listen(&a);
    let b = link(&mut net, &a, &rx, 0, FOREVER);

    // Nothing ends this session: no end time on the main device, no limit on the laptop, and
    // closing Hop there leaves it linked.
    assert_eq!(a.devices().unwrap()[1].ends_ms, None, "no end time");
    assert_eq!(b.session_left_ms(), None, "no age or idle limit");
    assert!(!b.app_closing(), "stays signed in when Hop closes");
    assert!(b.is_linked_device());
    assert_eq!(a.devices().unwrap().len(), 2, "still linked");

    // The 30-day option, set from the main device: now it ends, a month after it was linked.
    let dev = a.devices().unwrap()[1].device.clone();
    a.device_session(
        dev,
        SessionView {
            max_age_days: 30,
            idle_days: 30,
            sign_out_on_close: false,
        },
    )
    .unwrap();
    let d = a.devices().unwrap().remove(1);
    assert_eq!(
        d.ends_ms,
        Some(d.added_ms + 30 * DAY),
        "a month from linking"
    );
    assert!(
        wait_until(T, || b
            .session_left_ms()
            .is_some_and(|l| l > 0 && l <= 30 * DAY))
        .is_some(),
        "the laptop hears its new timer"
    );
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
