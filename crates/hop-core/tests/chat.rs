//! 0.4 chat end to end over real iroh endpoints on localhost: replies,
//! reactions, edits, unsends, attachments, shared posts, ticks and read
//! receipts, in private chats and groups.

mod common;

use std::sync::Arc;

use common::*;
use hop_core::{ChatItemView, ChatMediaInput, ChatSendInput, ChatTick, HopNode};

fn node(net: &mut Net) -> Arc<HopNode> {
    let n = net.node();
    n.post("hello".into(), None, None).unwrap();
    n
}

fn text(t: &str) -> ChatSendInput {
    ChatSendInput {
        text: t.into(),
        reply_to: None,
        media: vec![],
        shared_post_id: None,
    }
}

fn items(n: &HopNode, chat: &str) -> Vec<ChatItemView> {
    n.chat_messages(chat.to_string(), 200).unwrap_or_default()
}

fn find<'a>(v: &'a [ChatItemView], id: &str) -> Option<&'a ChatItemView> {
    v.iter().find(|i| i.id == id)
}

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

fn pair(net: &mut Net) -> (Arc<HopNode>, Arc<HopNode>) {
    let (a, b) = (node(net), node(net));
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&b, &a)).is_some());
    (a, b)
}

#[test]
fn private_chat_replies_reactions_edits_and_unsends() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let (to_b, to_a) = (b.feed_id(), a.feed_id());

    // Plain text keeps the 0.3 path (and so the 0.3 API sees it).
    let hi = a.chat_send(to_b.clone(), text("hi")).unwrap();
    assert!(
        wait_until(T, || find(&items(&b, &to_a), &hi.id).is_some()).is_some(),
        "plain text arrives"
    );
    assert!(
        b.messages(to_a.clone(), 10)
            .unwrap()
            .iter()
            .any(|m| m.text == "hi")
    );

    // A reply (0.4 body) quotes the original.
    let mut r = text("hey back");
    r.reply_to = Some(hi.id.clone());
    let reply = b.chat_send(to_a.clone(), r).unwrap();
    assert!(
        wait_until(T, || find(&items(&a, &to_b), &reply.id)
            .and_then(|i| i.reply.clone())
            .is_some_and(|q| q.id == hi.id && q.text.as_deref() == Some("hi")))
        .is_some(),
        "reply arrives with its quote"
    );

    // Reactions: latest per person wins; "" removes.
    a.chat_react(to_b.clone(), reply.id.clone(), "❤️".into())
        .unwrap();
    a.chat_react(to_b.clone(), reply.id.clone(), "😂".into())
        .unwrap();
    assert!(
        wait_until(T, || find(&items(&b, &to_a), &reply.id).is_some_and(|i| i
            .reactions
            .len()
            == 1
            && i.reactions[0].emoji == "😂"))
        .is_some()
    );
    a.chat_react(to_b.clone(), reply.id.clone(), "".into())
        .unwrap();
    assert!(
        wait_until(T, || find(&items(&b, &to_a), &reply.id)
            .is_some_and(|i| i.reactions.is_empty()))
        .is_some()
    );

    // Edits by the author only; unsend is final.
    b.chat_edit(to_a.clone(), reply.id.clone(), "hey there".into())
        .unwrap();
    assert!(
        a.chat_edit(to_b.clone(), reply.id.clone(), "nope".into())
            .is_err()
    );
    assert!(
        wait_until(T, || {
            find(&items(&a, &to_b), &reply.id)
                .is_some_and(|i| i.edited && i.text.as_deref() == Some("hey there"))
        })
        .is_some()
    );
    b.chat_unsend(to_a.clone(), reply.id.clone()).unwrap();
    assert!(
        wait_until(T, || find(&items(&a, &to_b), &reply.id)
            .is_some_and(|i| i.removed && i.text.is_none()))
        .is_some()
    );
}

#[test]
fn photos_arrive_encrypted_and_open() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let photo = webp(50_000, 7);
    let mut m = text("");
    m.media = vec![ChatMediaInput {
        kind: 0,
        data: photo.clone(),
        mime: "image/webp".into(),
        width: 800,
        height: 600,
        duration_ms: 0,
        preview: webp(200, 8),
    }];
    let sent = a.chat_send(b.feed_id(), m).unwrap();
    let hash = sent.media[0].hash.clone();
    assert_eq!(a.chat_media(hash.clone()), Some(photo.clone()));
    // The blob itself is ciphertext.
    assert_ne!(a.image(hash.clone()), Some(photo.clone()));
    assert!(
        wait_until(T, || b.chat_media(hash.clone()).as_deref()
            == Some(&photo[..]))
        .is_some(),
        "receiver fetches and decrypts the photo"
    );
    let v = items(&b, &a.feed_id());
    assert_eq!(v.last().unwrap().text.as_deref(), Some(""));
    assert!(v.last().unwrap().media[0].available);
    // A voice note longer than the limit is refused.
    let mut long = text("");
    long.media = vec![ChatMediaInput {
        kind: 1,
        data: vec![1; 1000],
        mime: "audio/mp4".into(),
        width: 0,
        height: 0,
        duration_ms: 5 * 60 * 1000,
        preview: vec![],
    }];
    assert!(a.chat_send(b.feed_id(), long).is_err());
}

#[test]
fn ticks_and_read_receipts() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let (to_b, to_a) = (b.feed_id(), a.feed_id());
    let m = a.chat_send(to_b.clone(), text("tick?")).unwrap();
    assert!(
        wait_until(T, || find(&items(&a, &to_b), &m.id)
            .is_some_and(|i| i.tick == Some(ChatTick::Delivered)))
        .is_some(),
        "two ticks once B holds it"
    );
    // Receipts are on by default (from 0.4.1). With B's off, B opening the
    // chat sends nothing.
    assert!(a.read_receipts() && b.read_receipts());
    b.set_read_receipts(false).unwrap();
    assert!(!b.read_receipts());
    assert!(wait_until(T, || find(&items(&b, &to_a), &m.id).is_some()).is_some());
    std::thread::sleep(std::time::Duration::from_secs(1));
    assert_eq!(
        find(&items(&a, &to_b), &m.id).unwrap().tick,
        Some(ChatTick::Delivered)
    );
    // B turns them back on and reads a new message: A sees "Seen".
    b.set_read_receipts(true).unwrap();
    let m2 = a.chat_send(to_b.clone(), text("seen?")).unwrap();
    assert!(wait_until(T, || find(&items(&b, &to_a), &m2.id).is_some()).is_some());
    assert!(
        wait_until(T, || find(&items(&a, &to_b), &m2.id)
            .is_some_and(|i| i.tick == Some(ChatTick::Seen)))
        .is_some(),
        "seen after B opens the chat"
    );
}

#[test]
fn shared_posts_and_groups() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let c = node(&mut net);
    c.follow(a.feed_id()).unwrap();
    a.follow(c.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c) && holds(&c, &a)).is_some());

    // A shares B's post with C. C is 2 hops from B (C → A → B): in network.
    let post = b.post("look at this".into(), None, None).unwrap();
    assert!(wait_until(T, || a.thread(post.id.clone()).is_ok()).is_some());
    let mut s = text("");
    s.shared_post_id = Some(post.id.clone());
    a.chat_send(c.feed_id(), s).unwrap();
    assert!(
        wait_until(T, || items(&c, &a.feed_id())
            .last()
            .and_then(|i| i.shared_post.clone())
            .is_some_and(|p| p.text == "look at this" && p.in_network))
        .is_some()
    );

    // A stranger's post sent to B is "from outside your network" once A unfollows them.
    let stranger = node(&mut net);
    let far = stranger.post("far away".into(), None, None).unwrap();
    stranger.follow(a.feed_id()).unwrap();
    a.follow(stranger.feed_id()).unwrap();
    assert!(wait_until(T, || a.thread(far.id.clone()).is_ok()).is_some());
    let mut s = text("");
    s.shared_post_id = Some(far.id.clone());
    a.chat_send(b.feed_id(), s).unwrap();
    // Once A unfollows, the stranger is more than 2 hops from B.
    a.unfollow(stranger.feed_id()).unwrap();
    assert!(
        wait_until(T, || items(&b, &a.feed_id())
            .last()
            .and_then(|i| i.shared_post.clone())
            .is_some_and(|p| p.text == "far away" && !p.in_network))
        .is_some()
    );

    // Groups: a reply and a reaction reach every member.
    let g = a
        .create_group("Trio".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    let first = a.chat_send(g.id.clone(), text("plans?")).unwrap();
    for n in [&b, &c] {
        assert!(wait_until(T, || find(&items(n, &g.id), &first.id).is_some()).is_some());
    }
    let mut r = text("saturday");
    r.reply_to = Some(first.id.clone());
    let reply = b.chat_send(g.id.clone(), r).unwrap();
    c.chat_react(g.id.clone(), first.id.clone(), "👍".into())
        .unwrap();
    assert!(
        wait_until(T, || {
            let v = items(&a, &g.id);
            find(&v, &reply.id).is_some_and(|i| i.reply.is_some())
                && find(&v, &first.id).is_some_and(|i| i.reactions.len() == 1)
        })
        .is_some(),
        "group reply and reaction arrive"
    );
    let previews = a.chat_previews().unwrap();
    assert!(previews.iter().any(|p| p.chat == g.id));
    assert!(previews.iter().any(|p| p.chat == b.feed_id()));
}
