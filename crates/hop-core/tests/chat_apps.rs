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

    // #99: both phones read the same nudges, with their kinds, without opening the chat.
    // Reading them marks nothing read (a message from B stays unread on A).
    b.chat_send(
        to_a.clone(),
        hop_core::ChatSendInput {
            text: "hi".into(),
            reply_to: None,
            media: vec![],
            shared_post_id: None,
        },
    )
    .unwrap();
    let unread = |n: &HopNode, chat: &str| {
        n.chat_previews()
            .unwrap()
            .into_iter()
            .find(|p| p.chat == chat)
            .map_or(0, |p| p.unread)
    };
    assert!(wait_until(T, || unread(&a, &b.feed_id()) == 1).is_some());
    let on_a = a.nudges_with(b.feed_id(), 50).unwrap();
    assert_eq!(
        on_a.iter()
            .map(|n| (n.from_me, n.record_kind, n.record_data.clone()))
            .collect::<Vec<_>>(),
        vec![
            (true, Some(40), br#"{"k":"wave"}"#.to_vec()),
            (false, Some(40), br#"{"k":"poke"}"#.to_vec()),
        ]
    );
    assert!(on_a[0].ts <= on_a[1].ts);
    assert_eq!(
        unread(&a, &b.feed_id()),
        1,
        "reading nudges marks nothing read"
    );
    let on_b = b.nudges_with(to_a.clone(), 50).unwrap();
    assert_eq!(
        on_b.iter().map(|n| (n.from_me, n.ts)).collect::<Vec<_>>(),
        on_a.iter().map(|n| (!n.from_me, n.ts)).collect::<Vec<_>>()
    );
    // The newest `limit`.
    assert_eq!(
        a.nudges_with(b.feed_id(), 1).unwrap(),
        vec![on_a[1].clone()]
    );

    std::thread::sleep(std::time::Duration::from_millis(5_100));
    a.nudge(b.feed_id()).unwrap();
}

/// fix091 (games): my moves carry ticks the way my messages do: only here (no peer holds my
/// feed yet), then delivered once the other phone holds it. A move is in my feed (and stays
/// there over a restart) as soon as `chat_app_send` returns.
#[test]
fn my_moves_get_delivery_ticks_and_are_durable() {
    use hop_core::{ChatTick, NodeConfig};
    let mut net = Net::new();
    let dir_a = net.dir();
    let a = net.node_at(&dir_a, NodeConfig::default());
    let b = net.node();
    friends(&a, &b);
    let card = a
        .chat_card_send(
            b.feed_id(),
            32,
            "Ana started a game of tic-tac-toe\nUpdate Hop to play".into(),
            br#"{"g":"ttt"}"#.to_vec(),
        )
        .unwrap();
    // Others' records carry no tick; mine do, for one recipient in a private chat.
    assert!(
        wait_until(T, || card_on(&a, &b.feed_id(), 32).is_some_and(|c| c.apps
            [0]
        .tick
            == Some(ChatTick::Delivered)
            && c.apps[0].delivered_to == vec![b.feed_id()]
            && c.apps[0].recipients == 1))
        .is_some(),
        "the card record reaches B"
    );
    assert!(
        wait_until(T, || card_on(&b, &a.feed_id(), 32).is_some_and(|c| c.apps
            [0]
        .tick
        .is_none()
            && c.apps[0].delivered_to.is_empty()))
        .is_some()
    );

    // B goes offline. A's move is in A's feed right away, waiting.
    b.stop();
    a.chat_app_send(
        b.feed_id(),
        card.id.clone(),
        43,
        br#"{"g":"ttt","at":4,"ply":0}"#.to_vec(),
    )
    .unwrap();
    let mv = card_on(&a, &b.feed_id(), 32).unwrap().apps[1].clone();
    assert_eq!(mv.kind, 43);
    assert_eq!(mv.tick, Some(ChatTick::Pending));
    assert!(mv.delivered_to.is_empty());

    // A is killed right after: the move is still there when it opens again.
    a.stop();
    drop(a);
    let a = net.node_at(&dir_a, NodeConfig::default());
    let again = card_on(&a, &b.feed_id(), 32).unwrap();
    assert_eq!(again.apps.len(), 2, "the move survived the restart");
    assert_eq!(
        again.apps[1].data,
        br#"{"g":"ttt","at":4,"ply":0}"#.to_vec()
    );

    // B comes back: it gets the move and A sees it delivered.
    b.start().unwrap();
    assert!(
        wait_until(T, || card_on(&b, &a.feed_id(), 32)
            .is_some_and(|c| c.apps.len() == 2))
        .is_some(),
        "B gets the move"
    );
    assert!(
        wait_until(T, || card_on(&a, &b.feed_id(), 32).is_some_and(
            |c| matches!(c.apps[1].tick, Some(ChatTick::Delivered | ChatTick::Seen))
                && c.apps[1].delivered_to == vec![b.feed_id()]
        ))
        .is_some(),
        "A sees the move delivered"
    );
}

/// fix091 (games): in a group a move says which members hold it, out of how many.
#[test]
fn group_moves_count_who_has_them() {
    let mut net = Net::new();
    let (a, b, c) = (net.node(), net.node(), net.node());
    friends(&a, &b);
    a.follow(c.feed_id()).unwrap();
    c.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c) && holds(&c, &a)).is_some());
    let gid = a
        .create_group("Games".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap()
        .id;
    assert!(
        wait_until(T, || [&b, &c].iter().all(|n| n
            .groups()
            .unwrap()
            .iter()
            .any(|g| g.id == gid && g.i_am_member)))
        .is_some()
    );
    c.stop();
    let card = a
        .chat_card_send(
            gid.clone(),
            32,
            "Ana started a game of Connect Four\nUpdate Hop to play".into(),
            br#"{"g":"c4"}"#.to_vec(),
        )
        .unwrap();
    assert!(
        wait_until(T, || card_on(&a, &gid, 32).is_some_and(|k| k.apps[0]
            .delivered_to
            == vec![b.feed_id()]
            && k.apps[0].recipients == 2
            && k.apps[0].tick == Some(hop_core::ChatTick::Sent)))
        .is_some(),
        "1 of 2 while C is away"
    );
    let _ = card;
    c.start().unwrap();
    assert!(
        wait_until(T, || card_on(&a, &gid, 32).is_some_and(|k| k.apps[0]
            .delivered_to
            .len()
            == 2
            && matches!(
                k.apps[0].tick,
                Some(hop_core::ChatTick::Delivered | hop_core::ChatTick::Seen)
            )))
        .is_some(),
        "2 of 2 once C is back"
    );
}
