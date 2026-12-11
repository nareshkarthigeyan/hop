//! multi-device (#126): device lists, linked stores, own-device sync.

use hop_proto::chat::{ChatBody, ChatMessage};
use hop_proto::devices::{
    CAP_DEVICE_SLOTS, Convo, DEVICES_VERSION, DeviceEntry, DeviceList, Op, Outcome, Revoked,
    SyncItem, SyncPlain, kind, seal_sync,
};
use hop_proto::{Content, Hash, Identity, Message, PublicKey, dm};

use crate::{ChatKey, Store, StoreError};

/// A detached feed.
struct Feed {
    id: Identity,
    seq: u64,
    prev: Option<Hash>,
}

impl Feed {
    fn new() -> Self {
        Self::of(Identity::generate())
    }
    fn of(id: Identity) -> Self {
        Feed {
            id,
            seq: 0,
            prev: None,
        }
    }
    fn pk(&self) -> PublicKey {
        self.id.public()
    }
    fn next(&mut self, c: Content) -> Message {
        self.seq += 1;
        let m =
            Message::create(&self.id, self.seq, self.prev, 10_000 + self.seq as i64, c).unwrap();
        self.prev = Some(m.id);
        m
    }
}

fn text(t: &str) -> ChatBody {
    ChatBody::Message(ChatMessage {
        text: t.into(),
        reply_to: None,
        media: vec![],
        shared_post: None,
    })
}

fn list(sync: &PublicKey, devices: &[PublicKey], revoked: Vec<Revoked>) -> DeviceList {
    DeviceList {
        version: DEVICES_VERSION,
        sync_key: *sync,
        devices: devices
            .iter()
            .map(|k| DeviceEntry {
                key: *k,
                added_ms: 5,
                kind: kind::DESKTOP,
            })
            .collect(),
        revoked,
        caps: CAP_DEVICE_SLOTS,
    }
}

/// An account (main feed `a`), its sync feed `s`, one linked device `d` with its store.
struct Setup {
    a: Feed,
    s: Feed,
    d: Feed,
    linked: Store,
}

fn setup() -> Setup {
    let mut a = Feed::new();
    let s = Feed::new();
    let d = Feed::new();
    let mut linked = Store::open_in_memory_linked(a.pk(), d.id.clone()).unwrap();
    let m = a.next(Content::Devices {
        list: list(&s.pk(), &[d.pk()], vec![]),
    });
    let r = linked.ingest(&m.raw).unwrap();
    assert_eq!(r.devices_changed, Some(a.pk()));
    Setup { a, s, d, linked }
}

/// A sync record in `writer`'s feed for the account's devices.
fn sync_msg(
    writer: &mut Feed,
    account: &PublicKey,
    to: &[PublicKey],
    items: &[SyncItem],
) -> Message {
    let plain = SyncPlain::new(*account, writer.pk(), items).unwrap();
    let env = seal_sync(&writer.id, to, &plain).unwrap();
    writer.next(Content::DeviceSync { envelope: env })
}

#[test]
fn device_lists_newest_wins_and_map_devices() {
    let mut x = setup();
    assert_eq!(x.linked.me(), x.a.pk());
    assert_eq!(
        x.linked.current_account_of(&x.d.pk()).unwrap(),
        Some(x.a.pk())
    );
    assert_eq!(x.linked.resolve_peer(&x.d.pk()).unwrap(), x.a.pk());
    assert_eq!(
        x.linked.linked_devices_of(&x.a.pk()).unwrap(),
        vec![x.d.pk()]
    );
    assert!(x.linked.has_device_list(&x.a.pk()).unwrap());
    let set = x.linked.replication_set(100).unwrap();
    assert_eq!(set[0], x.a.pk());
    assert!(set.contains(&x.s.pk()) && set.contains(&x.d.pk()));

    // Revoke: the device keeps its cut-off, and is no longer current.
    let m = x.a.next(Content::Devices {
        list: list(
            &x.s.pk(),
            &[],
            vec![Revoked {
                key: x.d.pk(),
                last_seq: 3,
                at_ms: 9,
            }],
        ),
    });
    x.linked.ingest(&m.raw).unwrap();
    assert_eq!(x.linked.current_account_of(&x.d.pk()).unwrap(), None);
    assert_eq!(
        x.linked.account_of(&x.d.pk()).unwrap(),
        Some((x.a.pk(), Some(3)))
    );
    assert_eq!(x.linked.resolve_peer(&x.d.pk()).unwrap(), x.d.pk());
}

#[test]
fn a_linked_store_never_signs_the_account_feed() {
    let mut x = setup();
    assert!(x.linked.is_linked());
    assert!(matches!(
        x.linked.publish(Content::post("hi", None, None, None)),
        Err(StoreError::NotMain)
    ));
    // Its own device feed is fine.
    let did = x.d.id.clone();
    let plain = SyncPlain::new(
        x.a.pk(),
        did.public(),
        &[SyncItem::ReadUpTo {
            convo: Convo::Notifications,
            sort_ts: 1,
        }],
    )
    .unwrap();
    let env = seal_sync(&did, &[x.a.pk(), did.public()], &plain).unwrap();
    let m = x
        .linked
        .publish_feed(&did, Content::DeviceSync { envelope: env })
        .unwrap();
    assert_eq!(m.author, did.public());
    assert_eq!(m.seq, 1);
}

#[test]
fn a_linked_store_reads_v4_messages_sealed_to_it() {
    let mut x = setup();
    let mut c = Feed::new();
    // C writes to A with A's device in the envelope.
    let env = dm::seal_chat_multi(&c.id, &x.a.pk(), &[x.d.pk()], &text("hello desktop")).unwrap();
    let m = c.next(Content::Dm { envelope: env });
    let r = x.linked.ingest(&m.raw).unwrap();
    assert_eq!(r.dm_with, Some(c.pk()));
    let t = x.linked.chat_timeline(&ChatKey::Direct(c.pk())).unwrap();
    assert_eq!(t.len(), 1);
    assert_eq!(t[0].text.as_deref(), Some("hello desktop"));
    assert!(!t[0].read);
    // And what the account itself sent (from the main device) reads as mine.
    let env = dm::seal_chat_multi(&x.a.id, &c.pk(), &[x.d.pk()], &text("hi back")).unwrap();
    let m = x.a.next(Content::Dm { envelope: env });
    x.linked.ingest(&m.raw).unwrap();
    let t = x.linked.chat_timeline(&ChatKey::Direct(c.pk())).unwrap();
    assert_eq!(t.len(), 2);
    assert_eq!(t[1].author, x.a.pk());
}

#[test]
fn forwarded_messages_index_in_either_order() {
    for opened_first in [false, true] {
        let mut x = setup();
        let mut c = Feed::new();
        // A 0.9-style message: only the account can open it.
        let env = dm::seal_chat(&c.id, &x.a.pk(), &text("old app says hi")).unwrap();
        let m = c.next(Content::Dm {
            envelope: env.clone(),
        });
        assert!(dm::open_any_as(&x.d.id, &x.a.pk(), &c.pk(), &env).is_none());

        // The main device opens it and forwards the plaintext.
        let main = Store::open_in_memory(x.a.id.clone()).unwrap();
        let item = main.open_for_forward(&m).unwrap().unwrap();
        let fwd = sync_msg(
            &mut x.s,
            &x.a.pk(),
            &[x.a.pk(), x.d.pk()],
            &[SyncItem::Opened(item)],
        );
        if opened_first {
            x.linked.ingest(&fwd.raw).unwrap();
            x.linked.ingest(&m.raw).unwrap();
        } else {
            x.linked.ingest(&m.raw).unwrap();
            assert!(
                x.linked
                    .chat_timeline(&ChatKey::Direct(c.pk()))
                    .unwrap()
                    .is_empty()
            );
            x.linked.ingest(&fwd.raw).unwrap();
        }
        let t = x.linked.chat_timeline(&ChatKey::Direct(c.pk())).unwrap();
        assert_eq!(t.len(), 1, "opened_first = {opened_first}");
        assert_eq!(t[0].text.as_deref(), Some("old app says hi"));
    }
}

#[test]
fn forwards_count_only_from_the_main_device() {
    let mut x = setup();
    let mut c = Feed::new();
    let env = dm::seal_chat(&c.id, &x.a.pk(), &text("real")).unwrap();
    let m = c.next(Content::Dm { envelope: env });
    x.linked.ingest(&m.raw).unwrap();
    // Another linked device (or a stolen one) can't plant plaintext under C's message.
    let mut other = Feed::new();
    let l = x.a.next(Content::Devices {
        list: list(&x.s.pk(), &[x.d.pk(), other.pk()], vec![]),
    });
    x.linked.ingest(&l.raw).unwrap();
    let main = Store::open_in_memory(x.a.id.clone()).unwrap();
    let mut item = main.open_for_forward(&m).unwrap().unwrap();
    item.plain = {
        let forged = dm::seal_chat(&c.id, &x.a.pk(), &text("forged")).unwrap();
        let (v, p) = dm::open_plaintext(&x.a.id, &forged).unwrap();
        let mut b = vec![v];
        b.extend(p.iter());
        b
    };
    let fwd = sync_msg(
        &mut other,
        &x.a.pk(),
        &[x.a.pk(), x.d.pk()],
        &[SyncItem::Opened(item)],
    );
    x.linked.ingest(&fwd.raw).unwrap();
    assert!(
        x.linked
            .chat_timeline(&ChatKey::Direct(c.pk()))
            .unwrap()
            .is_empty()
    );
}

#[test]
fn read_marks_settings_and_inbox() {
    let mut x = setup();
    let mut c = Feed::new();
    let env = dm::seal_chat_multi(&c.id, &x.a.pk(), &[x.d.pk()], &text("one")).unwrap();
    let m = c.next(Content::Dm { envelope: env });
    x.linked.ingest(&m.raw).unwrap();
    let to = [x.a.pk(), x.d.pk()];
    let rec = sync_msg(
        &mut x.s,
        &x.a.pk(),
        &to,
        &[
            SyncItem::ReadUpTo {
                convo: Convo::Dm(c.pk()),
                sort_ts: i64::MAX / 2,
            },
            SyncItem::Setting {
                key: "typing".into(),
                value: vec![0],
                ts: 50,
            },
            SyncItem::Wipe { device: x.d.pk() },
        ],
    );
    let r = x.linked.ingest(&rec.raw).unwrap();
    assert!(r.sync_items);
    assert!(x.linked.chat_timeline(&ChatKey::Direct(c.pk())).unwrap()[0].read);
    assert_eq!(
        x.linked.synced_setting("typing").unwrap(),
        Some((vec![0], 50))
    );
    let inbox = x.linked.sync_inbox(10).unwrap();
    assert_eq!(inbox.len(), 1);
    assert_eq!(inbox[0].item, SyncItem::Wipe { device: x.d.pk() });
    x.linked.sync_inbox_done(inbox[0].id).unwrap();
    assert!(x.linked.sync_inbox(10).unwrap().is_empty());
    // An older setting loses; messages arriving later under a read mark are read.
    assert!(
        !x.linked
            .put_synced_setting("typing", &[1], 40, &x.s.pk())
            .unwrap()
    );
    let env = dm::seal_chat_multi(&c.id, &x.a.pk(), &[x.d.pk()], &text("two")).unwrap();
    let m = c.next(Content::Dm { envelope: env });
    x.linked.ingest(&m.raw).unwrap();
    assert!(x.linked.chat_timeline(&ChatKey::Direct(c.pk())).unwrap()[1].read);
}

#[test]
fn main_only_items_from_a_linked_device_are_ignored_and_requests_reach_the_main() {
    let mut a = Feed::new();
    let s = Feed::new();
    let mut d = Feed::new();
    let mut main = Store::open_in_memory(a.id.clone()).unwrap();
    main.set_device_feed(Some(s.pk()));
    let l = a.next(Content::Devices {
        list: list(&s.pk(), &[d.pk()], vec![]),
    });
    main.ingest(&l.raw).unwrap();
    let request = SyncItem::Request {
        id: [1; 16],
        created_ms: 7,
        ops: vec![Op::Publish(
            Content::post("from desktop", None, None, None)
                .to_bytes()
                .unwrap(),
        )],
    };
    let dk = d.pk();
    let rec = sync_msg(
        &mut d,
        &a.pk(),
        &[a.pk(), dk],
        &[
            request.clone(),
            SyncItem::Wipe { device: dk },
            SyncItem::Result {
                id: [2; 16],
                outcome: Outcome::Done(vec![]),
            },
        ],
    );
    main.ingest(&rec.raw).unwrap();
    let inbox = main.sync_inbox(10).unwrap();
    assert_eq!(inbox.len(), 1);
    assert_eq!(inbox[0].writer, d.pk());
    assert_eq!(inbox[0].item, request);
    assert!(main.device_last_active(&d.pk()).unwrap().is_some());
}

#[test]
fn records_past_a_revocation_are_ignored() {
    let mut a = Feed::new();
    let s = Feed::new();
    let mut d = Feed::new();
    let mut main = Store::open_in_memory(a.id.clone()).unwrap();
    main.set_device_feed(Some(s.pk()));
    let l = a.next(Content::Devices {
        list: list(&s.pk(), &[d.pk()], vec![]),
    });
    main.ingest(&l.raw).unwrap();
    let req = |n: u8| SyncItem::Request {
        id: [n; 16],
        created_ms: 7,
        ops: vec![Op::AcceptInvite("x".into())],
    };
    let dk = d.pk();
    let r1 = sync_msg(&mut d, &a.pk(), &[a.pk(), dk], &[req(1)]);
    main.ingest(&r1.raw).unwrap();
    let l = a.next(Content::Devices {
        list: list(
            &s.pk(),
            &[],
            vec![Revoked {
                key: d.pk(),
                last_seq: 1,
                at_ms: 1,
            }],
        ),
    });
    main.ingest(&l.raw).unwrap();
    // Revoked devices' feeds still replicate (their records up to the cut-off count).
    let r2 = sync_msg(&mut d, &a.pk(), &[a.pk(), dk], &[req(2)]);
    main.ingest(&r2.raw).unwrap();
    let ids: Vec<_> = main
        .sync_inbox(10)
        .unwrap()
        .into_iter()
        .map(|i| i.item)
        .collect();
    assert_eq!(ids, vec![req(1)]);
}

#[test]
fn requests_and_placeholders() {
    let mut x = setup();
    let item = SyncItem::Request {
        id: [4; 16],
        created_ms: 1,
        ops: vec![Op::AcceptInvite("code".into())],
    };
    x.linked.add_request(&[4; 16], 1, &item).unwrap();
    assert_eq!(x.linked.open_requests().unwrap().len(), 1);
    assert!(
        x.linked
            .set_request_result(&[4; 16], &Outcome::Done(vec![None]), None)
            .unwrap()
    );
    assert!(
        !x.linked
            .set_request_result(&[4; 16], &Outcome::Done(vec![None]), None)
            .unwrap(),
        "a result is final"
    );
    assert!(x.linked.open_requests().unwrap().is_empty());
    let ph = hop_proto::devices::placeholder(&[4; 16], 0);
    let real = Hash([3; 32]);
    x.linked.map_placeholder(&ph, &real).unwrap();
    assert_eq!(x.linked.resolve_placeholder(&ph).unwrap(), Some(real));
}

#[test]
fn view_once_keys_are_never_forwarded() {
    let a = Identity::generate();
    let c = Identity::generate();
    let main = Store::open_in_memory(a.clone()).unwrap();
    let mut data = vec![7u8; hop_proto::chat::VIEW_ONCE_HEAD];
    data.extend_from_slice(br#"{"t":"photo","w":1,"h":1}"#);
    let body = ChatBody::App(hop_proto::chat::AppRecord {
        kind: hop_proto::chat::APP_VIEW_ONCE,
        target: Hash([1; 32]),
        data,
    });
    let env = dm::seal_chat(&c, &a.public(), &body).unwrap();
    let m = Message::create(&c, 1, None, 1, Content::Dm { envelope: env }).unwrap();
    assert!(main.open_for_forward(&m).unwrap().is_none());
    let env = dm::seal_chat(&c, &a.public(), &text("normal")).unwrap();
    let m = Message::create(&c, 1, None, 1, Content::Dm { envelope: env }).unwrap();
    assert!(main.open_for_forward(&m).unwrap().is_some());
}
