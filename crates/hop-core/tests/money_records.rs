//! money lane: app records numbered 60-79 (expenses, payments and their edits) travel and attach
//! exactly like the chat lane's 30-49, over real iroh endpoints on localhost.

mod common;

use common::*;
use hop_core::HopNode;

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

#[test]
fn an_expense_card_and_its_edit_reach_the_other_phone() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    friends(&a, &b);

    let card = a
        .chat_card_send(
            b.feed_id(),
            60,
            "Ana added ₹1,200 · Dinner\nUpdate Hop to see the split".into(),
            br#"{"v":1,"a":120000,"c":"INR"}"#.to_vec(),
        )
        .unwrap();
    assert_eq!(card.app_card, Some(60));
    a.chat_app_send(
        b.feed_id(),
        card.id.clone(),
        70,
        br#"{"op":"del"}"#.to_vec(),
    )
    .unwrap();
    // 70 is a record, not a card; 59 and 80 are nobody's.
    assert!(
        a.chat_card_send(b.feed_id(), 70, "x".into(), vec![])
            .is_err()
    );
    assert!(
        a.chat_card_send(b.feed_id(), 59, "x".into(), vec![])
            .is_err()
    );
    assert!(
        a.chat_app_send(b.feed_id(), card.id.clone(), 80, vec![])
            .is_err()
    );
    // A money record is never a nudge's kind.
    assert!(a.nudge_with(b.feed_id(), 70, vec![]).is_err());

    let find = || {
        b.chat_messages(a.feed_id(), 50)
            .ok()?
            .into_iter()
            .find(|i| i.app_card == Some(60) && i.apps.len() == 2)
    };
    assert!(
        wait_until(T, || find().is_some()).is_some(),
        "the expense and its edit arrive"
    );
    let on_b = find().unwrap();
    assert_eq!(on_b.apps[0].kind, 60);
    assert_eq!(on_b.apps[1].kind, 70);
    assert!(!on_b.apps[1].from_me);
}
