//! chat lane: app records (cards, moves, nudge kinds and nudge wars) end to end over real iroh
//! endpoints on localhost, in a private chat and in a group.

mod common;

use std::sync::{Arc, Mutex};

use common::*;
use hop_core::{HopEvent, HopListener, HopNode};

#[derive(Clone, Default)]
struct Recorder(Arc<Mutex<Vec<HopEvent>>>);

impl HopListener for Recorder {
    fn on_event(&self, event: HopEvent) {
        self.0.lock().unwrap().push(event);
    }
}

impl Recorder {
    fn apps(&self) -> Vec<(String, String, u8, Vec<u8>)> {
        self.0
            .lock()
            .unwrap()
            .iter()
            .filter_map(|e| match e {
                HopEvent::ChatApp {
                    chat,
                    from_feed,
                    kind,
                    data,
                    ..
                } => Some((chat.clone(), from_feed.clone(), *kind, data.clone())),
                _ => None,
            })
            .collect()
    }
}

fn friends(a: &HopNode, b: &HopNode) {
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    assert!(
        wait_until(T, || holds(a, b)
            && holds(b, a)
            && a.friends_count(a.feed_id()).unwrap() == Some(1))
        .is_some()
    );
}

fn card_on(n: &HopNode, chat: &str, kind: u8) -> Option<hop_core::ChatItemView> {
    n.chat_messages(chat.to_string(), 100)
        .ok()?
        .into_iter()
        .find(|i| i.app_card == Some(kind))
}

#[test]
fn a_card_and_its_moves_in_a_private_chat() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    friends(&a, &b);
    let rec = Recorder::default();
    a.set_listener(Box::new(rec.clone()));

    let card = a
        .chat_card_send(
            b.feed_id(),
            32,
            "Ana started a game of tic-tac-toe\nUpdate Hop to play".into(),
            br#"{"g":"ttt"}"#.to_vec(),
        )
        .unwrap();
    assert_eq!(card.app_card, Some(32));
    assert_eq!(card.apps.len(), 1);
    assert!(card.apps[0].from_me);
    // Not a card kind, or too big: refused.
    assert!(
        a.chat_card_send(b.feed_id(), 40, "x".into(), vec![])
            .is_err()
    );
    assert!(
        a.chat_card_send(b.feed_id(), 32, "x".into(), vec![0; 5000])
            .is_err()
    );

    let to_a = a.feed_id();
    assert!(
        wait_until(T, || card_on(&b, &to_a, 32).is_some()).is_some(),
        "B sees the card"
    );
    let theirs = card_on(&b, &to_a, 32).unwrap();
    assert!(!theirs.from_me);
    // The inbox shows the card's first line only.
    let p = b
        .chat_previews()
        .unwrap()
        .into_iter()
        .find(|p| p.chat == to_a)
        .unwrap();
    assert_eq!(
        p.last_text.as_deref(),
        Some("Ana started a game of tic-tac-toe")
    );

    // B moves; A hears about it and both phones attach the move to the card.
    b.chat_app_send(to_a.clone(), theirs.id.clone(), 43, br#"{"p":0}"#.to_vec())
        .unwrap();
    assert!(
        wait_until(T, || rec.apps().iter().any(
            |(chat, from, kind, data)| *chat == b.feed_id()
                && *from == b.feed_id()
                && *kind == 43
                && data == br#"{"p":0}"#
        ))
        .is_some(),
        "A gets a ChatApp event"
    );
    let mine = card_on(&a, &b.feed_id(), 32).unwrap();
    assert_eq!(mine.apps.len(), 2);
    assert_eq!(mine.apps[1].kind, 43);
    assert_eq!(mine.apps[1].author_feed, b.feed_id());
    // A record about a message that isn't in the chat is refused.
    let post = a.post("elsewhere".into(), None, None).unwrap();
    assert!(a.chat_app_send(b.feed_id(), post.id, 43, vec![]).is_err());
    // Unsending the card takes its records with it.
    a.chat_unsend(b.feed_id(), card.id.clone()).unwrap();
    assert!(
        wait_until(T, || b
            .chat_messages(to_a.clone(), 100)
            .unwrap()
            .iter()
            .any(|i| i.id == card.id
                && i.removed
                && i.app_card.is_none()
                && i.apps.is_empty()))
        .is_some()
    );
}

#[test]
fn a_card_in_a_group() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    friends(&a, &b);
    let gid = a.create_group("Trip".into(), vec![b.feed_id()]).unwrap().id;
    assert!(
        wait_until(T, || b
            .groups()
            .unwrap()
            .iter()
            .any(|g| g.id == gid && g.i_am_member))
        .is_some()
    );
    let card = a
        .chat_card_send(
            gid.clone(),
            30,
            "Ana made a list: Packing\nUpdate Hop to see it".into(),
            b"{}".to_vec(),
        )
        .unwrap();
    assert!(wait_until(T, || card_on(&b, &gid, 30).is_some()).is_some());
    b.chat_app_send(gid.clone(), card.id.clone(), 41, b"tick".to_vec())
        .unwrap();
    assert!(
        wait_until(T, || card_on(&a, &gid, 30)
            .is_some_and(|c| c.apps.len() == 2))
        .is_some()
    );
}

#[test]
fn nudge_kinds_and_wars() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    friends(&a, &b);
    let rec = Recorder::default();
    b.set_listener(Box::new(rec.clone()));
    // A nudge with a kind: a plain nudge plus a record on it.
    a.nudge_with(b.feed_id(), 40, br#"{"k":"wave"}"#.to_vec())
        .unwrap();
    // Card kinds are not nudge kinds.
    assert!(a.nudge_with(b.feed_id(), 32, vec![]).is_err());
    let to_a = a.feed_id();
    assert!(
        wait_until(T, || rec
            .apps()
            .iter()
            .any(|(_, _, k, d)| *k == 40 && d == br#"{"k":"wave"}"#))
        .is_some()
    );
    let row = b
        .chat_messages(to_a.clone(), 50)
        .unwrap()
        .into_iter()
        .find(|i| i.nudge)
        .unwrap();
    assert_eq!(row.apps.len(), 1);
    assert_eq!(row.apps[0].kind, 40);

    // A can't nudge again (hourly)…
    assert!(a.nudge(b.feed_id()).is_err());
    // …but B replies at once (a war), and then A may reply to B's fresh nudge.
    b.nudge_with(to_a.clone(), 40, br#"{"k":"poke"}"#.to_vec())
        .unwrap();
    assert!(
        wait_until(T, || a
            .chat_messages(b.feed_id(), 50)
            .unwrap()
            .iter()
            .filter(|i| i.nudge)
            .count()
            == 2)
        .is_some()
    );
    // B can't fire twice in a row: its own nudge is now the newest.
    assert!(b.nudge(to_a.clone()).is_err());
    std::thread::sleep(std::time::Duration::from_millis(5_100));
    a.nudge(b.feed_id()).unwrap();
}
