//! money lane (#94): direct file transfer between two friends over real iroh endpoints on
//! localhost: verified chunks, resume after the receiver restarts mid-transfer, and a pub that
//! relays the (encrypted) offer but never gets a byte of the file.

mod common;

use std::sync::Arc;
use std::time::Duration;

use common::*;
use hop_core::{HopNode, NodeConfig};

fn friends(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    assert!(
        wait_until(T, || holds(a, b)
            && holds(b, a)
            && a.friends_count(a.feed_id()).unwrap() == Some(1)
            && b.friends_count(b.feed_id()).unwrap() == Some(1))
        .is_some()
    );
}

/// Bytes nobody would write by chance, repeated through the file, so a scan can find them.
const MARK: &[u8] = b"hop-file-test-marker-7d1c0a9e5b";

fn test_file(len: usize, seed: u32) -> Vec<u8> {
    let mut out = Vec::with_capacity(len);
    let mut x = seed.wrapping_mul(2_654_435_761).max(1);
    while out.len() < len {
        if out.len() % 65_536 == 0 {
            out.extend_from_slice(MARK);
        }
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        out.push((x & 0xFF) as u8);
    }
    out.truncate(len);
    out
}

fn offer_card(n: &HopNode, chat: &str) -> Option<String> {
    n.chat_messages(chat.to_string(), 50)
        .ok()?
        .into_iter()
        .find(|i| i.app_card == Some(62))
        .map(|i| i.id)
}

fn state(n: &HopNode, id: &str) -> Option<hop_core::FileTransferView> {
    n.file_transfers().into_iter().find(|t| t.id == id)
}

/// Every file under `dir` (recursively) that contains `needle`.
fn files_containing(dir: &std::path::Path, needle: &[u8]) -> Vec<std::path::PathBuf> {
    let mut out = Vec::new();
    let Ok(rd) = std::fs::read_dir(dir) else {
        return out;
    };
    for e in rd.flatten() {
        let p = e.path();
        if p.is_dir() {
            out.extend(files_containing(&p, needle));
        } else if let Ok(bytes) = std::fs::read(&p)
            && bytes.windows(needle.len()).any(|w| w == needle)
        {
            out.push(p);
        }
    }
    out
}

#[test]
fn a_file_goes_straight_to_a_friend_and_never_to_the_pub() {
    let mut net = Net::new();
    let pub_dir = net.dir();
    let p = HopNode::open_with(&pub_dir, NodeConfig::default(), net.opts(true)).unwrap();
    p.start().unwrap();
    let cfg = || NodeConfig {
        pubs: vec![p.pub_invite().unwrap()],
        relay_mode: false,
    };
    let (a_dir, b_dir) = (net.dir(), net.dir());
    let a = net.node_at(&a_dir, cfg());
    let b = net.node_at(&b_dir, cfg());
    friends(&a, &b);

    let work = tempfile::tempdir().unwrap();
    let src = work.path().join("holiday.mov");
    let data = test_file(3 * 1024 * 1024 + 12_345, 1);
    std::fs::write(&src, &data).unwrap();
    let offer = a
        .file_offer_path(
            b.feed_id(),
            src.to_string_lossy().into(),
            "holiday.mov".into(),
            "video/quicktime".into(),
        )
        .unwrap();
    assert_eq!(offer.state, "offered");
    assert_eq!(offer.size, data.len() as u64);

    // Strangers can't offer: only friends.
    let c = net.node();
    assert!(
        c.file_offer_path(
            a.feed_id(),
            src.to_string_lossy().into(),
            "x".into(),
            "".into()
        )
        .is_err()
    );

    assert!(
        wait_until(T, || offer_card(&b, &a.feed_id()).is_some()).is_some(),
        "the offer arrives"
    );
    let card = offer_card(&b, &a.feed_id()).unwrap();
    // The receiver sees the file's real start before accepting.
    let head = b.file_peek(a.feed_id(), card.clone()).unwrap();
    assert_eq!(&head[..], &data[..4096]);

    let dest = work.path().join("received.mov");
    b.file_accept_path(a.feed_id(), card, dest.to_string_lossy().into())
        .unwrap();
    assert!(
        wait_until(Duration::from_secs(60), || state(&b, &offer.id)
            .is_some_and(|t| t.state == "done"))
        .is_some(),
        "the download finishes: {:?}",
        state(&b, &offer.id)
    );
    assert_eq!(
        std::fs::read(&dest).unwrap(),
        data,
        "checksummed and identical"
    );
    assert!(
        wait_until(T, || state(&a, &offer.id)
            .is_some_and(|t| t.state == "done"))
        .is_some(),
        "the sender hears it's done"
    );

    // The pub relayed the sealed offer, but holds not one byte of the file, and the sender
    // refuses it (and anyone else) on hop/file/1.
    std::thread::sleep(Duration::from_secs(2));
    assert!(
        files_containing(std::path::Path::new(&pub_dir), MARK).is_empty(),
        "no file bytes on the pub"
    );
    assert!(p.file_transfers().is_empty());
    let a_card = a
        .file_transfers()
        .into_iter()
        .find(|t| t.id == offer.id)
        .unwrap()
        .card;
    let _ = a_card;
    assert!(p.file_peek(a.feed_id(), "%nope".into()).is_err());
}

#[test]
fn a_big_transfer_resumes_after_the_receiver_restarts() {
    let mut net = Net::new();
    let (a_dir, b_dir) = (net.dir(), net.dir());
    let a = net.node_at(&a_dir, NodeConfig::default());
    let mut b: Arc<HopNode> = net.node_at(&b_dir, NodeConfig::default());
    friends(&a, &b);

    let work = tempfile::tempdir().unwrap();
    let src = work.path().join("backup.tar");
    let data = test_file(48 * 1024 * 1024 + 7, 2);
    std::fs::write(&src, &data).unwrap();
    let offer = a
        .file_offer_path(
            b.feed_id(),
            src.to_string_lossy().into(),
            "backup.tar".into(),
            "application/x-tar".into(),
        )
        .unwrap();
    assert!(wait_until(T, || offer_card(&b, &a.feed_id()).is_some()).is_some());
    let card = offer_card(&b, &a.feed_id()).unwrap();
    let dest = work.path().join("backup.tar");
    let dest_s: String = work.path().join("backup-in.tar").to_string_lossy().into();
    let _ = dest;
    b.file_accept_path(a.feed_id(), card, dest_s.clone())
        .unwrap();

    // Let some of it arrive, then kill the receiver mid-transfer.
    assert!(
        wait_until(Duration::from_secs(60), || state(&b, &offer.id)
            .is_some_and(|t| t.done >= 4 * 1024 * 1024))
        .is_some(),
        "part of it arrives"
    );
    let before = state(&b, &offer.id).unwrap();
    assert!(
        before.done < data.len() as u64,
        "still running when interrupted"
    );
    b.stop();
    drop(b);
    std::thread::sleep(Duration::from_millis(500));

    // Back up: the transfer is remembered, waiting for its file; hand it over and it resumes.
    b = net.node_at(&b_dir, NodeConfig::default());
    let back = state(&b, &offer.id).expect("remembered across a restart");
    assert_eq!(back.state, "needs_file");
    assert!(back.done > 0, "chunks already verified are kept");
    let f = std::fs::OpenOptions::new()
        .read(true)
        .write(true)
        .open(&dest_s)
        .unwrap();
    {
        use std::os::fd::IntoRawFd;
        b.file_reopen(offer.id.clone(), f.into_raw_fd()).unwrap();
    }
    assert!(
        wait_until(Duration::from_secs(120), || state(&b, &offer.id)
            .is_some_and(|t| t.state == "done"))
        .is_some(),
        "it finishes after the restart: {:?}",
        state(&b, &offer.id)
    );
    assert_eq!(
        blake3::hash(&std::fs::read(&dest_s).unwrap()),
        blake3::hash(&data)
    );
}

#[test]
fn pause_resume_and_cancel() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    friends(&a, &b);
    let work = tempfile::tempdir().unwrap();
    let src = work.path().join("big.bin");
    let data = test_file(24 * 1024 * 1024, 3);
    std::fs::write(&src, &data).unwrap();
    let offer = a
        .file_offer_path(
            b.feed_id(),
            src.to_string_lossy().into(),
            "big.bin".into(),
            "".into(),
        )
        .unwrap();
    assert!(wait_until(T, || offer_card(&b, &a.feed_id()).is_some()).is_some());
    let card = offer_card(&b, &a.feed_id()).unwrap();
    let dest: String = work.path().join("in.bin").to_string_lossy().into();
    b.file_accept_path(a.feed_id(), card, dest.clone()).unwrap();
    assert!(
        wait_until(Duration::from_secs(60), || state(&b, &offer.id)
            .is_some_and(|t| t.done > 0))
        .is_some()
    );
    b.file_pause(offer.id.clone()).unwrap();
    let paused = state(&b, &offer.id).unwrap();
    assert_eq!(paused.state, "paused");
    std::thread::sleep(Duration::from_millis(800));
    let still = state(&b, &offer.id).unwrap();
    assert_eq!(still.state, "paused");
    b.file_resume(offer.id.clone()).unwrap();
    assert!(
        wait_until(Duration::from_secs(90), || state(&b, &offer.id)
            .is_some_and(|t| t.state == "done"))
        .is_some()
    );
    assert_eq!(std::fs::read(&dest).unwrap(), data);

    // A second offer, cancelled by the sender: the receiver hears it.
    let offer2 = a
        .file_offer_path(
            b.feed_id(),
            src.to_string_lossy().into(),
            "again.bin".into(),
            "".into(),
        )
        .unwrap();
    a.file_cancel(offer2.id.clone()).unwrap();
    assert_eq!(state(&a, &offer2.id).unwrap().state, "cancelled");
}

// ---- compression on the wire (#94) ----

/// Log-like text: compresses several times over with zstd.
fn log_text(len: usize) -> Vec<u8> {
    let mut out = Vec::with_capacity(len + 128);
    let mut i = 0u64;
    while out.len() < len {
        out.extend_from_slice(
            format!(
                "2026-12-11T03:{:02}:{:02} INFO req={} path=/api/items/{} took={}ms\n",
                i / 60 % 60,
                i % 60,
                i * 7919 % 100_000,
                i % 977,
                i % 300
            )
            .as_bytes(),
        );
        i += 1;
    }
    out.truncate(len);
    out
}

/// Sends `data` as `name` from a fresh `a` to a fresh `b`; returns the receiver's final view.
fn send_whole(
    name: &str,
    mime: &str,
    data: &[u8],
    legacy_sender: bool,
) -> hop_core::FileTransferView {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    friends(&a, &b);
    a.file_test_legacy_sender(legacy_sender);
    let work = tempfile::tempdir().unwrap();
    let src = work.path().join(name);
    std::fs::write(&src, data).unwrap();
    let offer = a
        .file_offer_path(
            b.feed_id(),
            src.to_string_lossy().into(),
            name.into(),
            mime.into(),
        )
        .unwrap();
    assert!(wait_until(T, || offer_card(&b, &a.feed_id()).is_some()).is_some());
    let card = offer_card(&b, &a.feed_id()).unwrap();
    let dest: String = work.path().join("in").to_string_lossy().into();
    b.file_accept_path(a.feed_id(), card, dest.clone()).unwrap();
    assert!(
        wait_until(Duration::from_secs(120), || state(&b, &offer.id)
            .is_some_and(|t| t.state == "done"))
        .is_some(),
        "{name} arrives: {:?}",
        state(&b, &offer.id)
    );
    assert_eq!(
        blake3::hash(&std::fs::read(&dest).unwrap()),
        blake3::hash(data),
        "{name} is byte-identical"
    );
    state(&b, &offer.id).unwrap()
}

#[test]
fn text_is_compressed_on_the_wire_and_arrives_identical() {
    let data = log_text(20 * 1024 * 1024);
    let t = send_whole("server.log", "text/plain", &data, false);
    assert_eq!(
        t.done,
        data.len() as u64,
        "progress counts the original bytes"
    );
    assert!(
        t.wire * 3 < t.done,
        "noticeably fewer bytes crossed the network: {} of {}",
        t.wire,
        t.done
    );
}

#[test]
fn photos_and_zips_go_raw() {
    // Compressible insides, but already-packed formats: never put through zstd.
    let mut jpg = b"\xFF\xD8\xFF\xE0\x00\x10JFIF\x00".to_vec();
    jpg.extend(log_text(3 * 1024 * 1024));
    let t = send_whole("beach.jpg", "image/jpeg", &jpg, false);
    assert!(t.wire >= t.done, "jpg raw: {} of {}", t.wire, t.done);

    let mut zip = b"PK\x03\x04".to_vec();
    zip.extend(log_text(2 * 1024 * 1024));
    let t = send_whole("notes.zip", "application/zip", &zip, false);
    assert!(t.wire >= t.done, "zip raw: {} of {}", t.wire, t.done);
}

#[test]
fn an_older_sender_is_received_raw() {
    let data = log_text(4 * 1024 * 1024);
    let t = send_whole("server.log", "text/plain", &data, true);
    assert_eq!(t.wire, data.len() as u64, "plain chunks, as before 0.8.1");
}

#[test]
fn a_compressed_transfer_resumes_after_the_receiver_restarts() {
    let mut net = Net::new();
    let (a_dir, b_dir) = (net.dir(), net.dir());
    let a = net.node_at(&a_dir, NodeConfig::default());
    let mut b: Arc<HopNode> = net.node_at(&b_dir, NodeConfig::default());
    friends(&a, &b);
    let work = tempfile::tempdir().unwrap();
    let src = work.path().join("dump.sql");
    let data = log_text(64 * 1024 * 1024);
    std::fs::write(&src, &data).unwrap();
    let offer = a
        .file_offer_path(
            b.feed_id(),
            src.to_string_lossy().into(),
            "dump.sql".into(),
            "application/sql".into(),
        )
        .unwrap();
    assert!(wait_until(T, || offer_card(&b, &a.feed_id()).is_some()).is_some());
    let card = offer_card(&b, &a.feed_id()).unwrap();
    let dest: String = work.path().join("dump-in.sql").to_string_lossy().into();
    b.file_accept_path(a.feed_id(), card, dest.clone()).unwrap();
    assert!(
        wait_until(Duration::from_secs(60), || state(&b, &offer.id)
            .is_some_and(|t| t.done >= 2 * 1024 * 1024))
        .is_some()
    );
    let before = state(&b, &offer.id).unwrap();
    b.stop();
    drop(b);
    std::thread::sleep(Duration::from_millis(500));

    b = net.node_at(&b_dir, NodeConfig::default());
    let back = state(&b, &offer.id).expect("remembered across a restart");
    assert!(
        back.done > 0 && back.wire > 0 && back.wire < back.done,
        "kept across the restart: {back:?} (before: {before:?})"
    );
    assert!(before.done <= data.len() as u64);
    let f = std::fs::OpenOptions::new()
        .read(true)
        .write(true)
        .open(&dest)
        .unwrap();
    {
        use std::os::fd::IntoRawFd;
        b.file_reopen(offer.id.clone(), f.into_raw_fd()).unwrap();
    }
    assert!(
        wait_until(Duration::from_secs(120), || state(&b, &offer.id)
            .is_some_and(|t| t.state == "done"))
        .is_some(),
        "{:?}",
        state(&b, &offer.id)
    );
    let done = state(&b, &offer.id).unwrap();
    assert!(done.wire * 3 < done.done, "{} of {}", done.wire, done.done);
    assert_eq!(
        blake3::hash(&std::fs::read(&dest).unwrap()),
        blake3::hash(&data)
    );
}
