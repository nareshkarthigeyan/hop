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

#[test]
fn group_read_receipts_and_unread_total() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let c = node(&mut net);
    c.follow(a.feed_id()).unwrap();
    a.follow(c.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c) && holds(&c, &a)).is_some());
    let g = a
        .create_group("Read".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    let m = a
        .chat_send(g.id.clone(), text("did you read this?"))
        .unwrap();

    // B's unread total counts the group until B opens it; muting leaves it out.
    assert!(
        wait_until(T, || b.chat_unread_total(vec![]).unwrap() >= 1).is_some(),
        "the group message counts as unread"
    );
    let all = b.chat_unread_total(vec![]).unwrap();
    assert_eq!(b.chat_unread_total(vec![g.id.clone()]).unwrap(), all - 1);
    let preview_sum: u32 = b.chat_previews().unwrap().iter().map(|p| p.unread).sum();
    assert_eq!(all, preview_sum);
    // Inbox lines say who wrote the last message.
    let pb = b
        .chat_previews()
        .unwrap()
        .into_iter()
        .find(|p| p.chat == g.id)
        .unwrap();
    assert!(!pb.last_from_me && pb.last_kind == hop_core::PREVIEW_TEXT);
    assert!(pb.last_author.is_some_and(|n| n != "You"));
    let pa = a
        .chat_previews()
        .unwrap()
        .into_iter()
        .find(|p| p.chat == g.id)
        .unwrap();
    assert!(pa.last_from_me && pa.last_author.as_deref() == Some("You"));

    // Nobody has read it yet.
    let info = a.chat_item_receipts(g.id.clone(), m.id.clone()).unwrap();
    assert!(info.seen.is_empty());
    assert_eq!(
        info.seen.len() + info.delivered.len() + info.waiting.len(),
        2
    );

    // B opens the group: A sees "read by B", not yet Seen.
    assert!(find(&items(&b, &g.id), &m.id).is_some());
    assert_eq!(b.chat_unread_total(vec![]).unwrap(), all - 1);
    assert!(
        wait_until(T, || a
            .chat_item_receipts(g.id.clone(), m.id.clone())
            .unwrap()
            .seen
            .iter()
            .any(|r| r.person.feed == b.feed_id() && r.seen_at.is_some()))
        .is_some(),
        "A learns that B read it"
    );
    let mine = find(&items(&a, &g.id), &m.id).cloned().unwrap();
    assert_eq!(mine.seen_by, 1);
    assert_ne!(mine.tick, Some(ChatTick::Seen));
    // B's group read says nothing about A's private chat with B.
    let dm = a.chat_send(b.feed_id(), text("private")).unwrap();
    assert!(wait_until(T, || b.chat_unread_total(vec![]).unwrap() >= 1).is_some());
    std::thread::sleep(std::time::Duration::from_secs(1));
    assert_ne!(
        find(&items(&a, &b.feed_id()), &dm.id).unwrap().tick,
        Some(ChatTick::Seen)
    );

    // C opens it too: Seen by everyone.
    assert!(wait_until(T, || find(&items(&c, &g.id), &m.id).is_some()).is_some());
    assert!(
        wait_until(T, || find(&items(&a, &g.id), &m.id)
            .is_some_and(|i| i.tick == Some(ChatTick::Seen) && i.seen_by == 2))
        .is_some(),
        "seen once every member read it"
    );
    let info = a.chat_item_receipts(g.id.clone(), m.id.clone()).unwrap();
    assert_eq!(info.seen.len(), 2);
    assert!(info.waiting.is_empty());
}

/// The inbox line of `chat` on `n`: its last text.
fn preview_text(n: &HopNode, chat: &str) -> Option<String> {
    n.chat_previews()
        .unwrap()
        .into_iter()
        .find(|p| p.chat == chat)
        .and_then(|p| p.last_text)
}

/// The newest row of the thread, as the inbox would summarize it.
fn thread_last_text(n: &HopNode, chat: &str) -> Option<String> {
    items(n, chat)
        .last()
        .map(|i| i.event.clone().or(i.text.clone()).unwrap_or_default())
}

/// The reported bug: the inbox showed a group message the group's thread did
/// not. The inbox line and the thread must come from the same visible items:
/// a member added later, the people the app hides (its local block list) and
/// annotations arriving after a message never make them disagree.
#[test]
fn group_inbox_line_and_thread_always_agree() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let c = node(&mut net);
    c.follow(a.feed_id()).unwrap();
    a.follow(c.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c) && holds(&c, &a)).is_some());
    let g = a.create_group("Later".into(), vec![b.feed_id()]).unwrap();
    let first = a.chat_send(g.id.clone(), text("first")).unwrap();
    assert!(wait_until(T, || find(&items(&b, &g.id), &first.id).is_some()).is_some());

    // C joins after B's thread loaded, then writes.
    a.group_add(g.id.clone(), vec![c.feed_id()]).unwrap();
    assert!(
        wait_until(T, || c
            .groups()
            .unwrap()
            .iter()
            .any(|x| x.id == g.id && x.i_am_member))
        .is_some()
    );
    let from_c = c
        .chat_send(g.id.clone(), text("from the new member"))
        .unwrap();
    assert!(
        wait_until(T, || find(&items(&b, &g.id), &from_c.id).is_some()).is_some(),
        "the new member's message reaches the thread"
    );
    assert_eq!(
        preview_text(&b, &g.id).as_deref(),
        Some("from the new member")
    );
    assert_eq!(preview_text(&b, &g.id), thread_last_text(&b, &g.id));

    // A reaction (an annotation, not a row) leaves both on the message.
    a.chat_react(g.id.clone(), from_c.id.clone(), "👍".into())
        .unwrap();
    assert!(
        wait_until(T, || find(&items(&b, &g.id), &from_c.id)
            .is_some_and(|i| i.reactions.len() == 1))
        .is_some()
    );
    assert_eq!(preview_text(&b, &g.id), thread_last_text(&b, &g.id));

    // B's app hides C (a local block): C's message leaves the thread and the
    // inbox line alike, and does not count as unread.
    b.set_chat_hidden(vec![c.feed_id()]);
    assert!(find(&items(&b, &g.id), &from_c.id).is_none());
    assert_ne!(
        preview_text(&b, &g.id).as_deref(),
        Some("from the new member")
    );
    assert_eq!(preview_text(&b, &g.id), thread_last_text(&b, &g.id));
    b.set_chat_hidden(vec![]);
    assert_eq!(preview_text(&b, &g.id), thread_last_text(&b, &g.id));
    assert_eq!(
        preview_text(&b, &g.id).as_deref(),
        Some("from the new member")
    );
}

#[test]
fn forwarding_text_photos_and_posts_to_chats_and_groups() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let c = node(&mut net);
    c.follow(b.feed_id()).unwrap();
    b.follow(c.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&b, &c) && holds(&c, &b)).is_some());
    let g = b.create_group("Fwd".into(), vec![c.feed_id()]).unwrap();

    // A sends B a link and a photo.
    let link = a
        .chat_send(b.feed_id(), text("https://example.com/a"))
        .unwrap();
    let photo = webp(30_000, 3);
    let mut m = text("");
    m.media = vec![ChatMediaInput {
        kind: 0,
        data: photo.clone(),
        mime: "image/webp".into(),
        width: 640,
        height: 480,
        duration_ms: 0,
        preview: webp(200, 4),
    }];
    let pic = a.chat_send(b.feed_id(), m).unwrap();
    let hash = pic.media[0].hash.clone();
    assert!(wait_until(T, || find(&items(&b, &a.feed_id()), &link.id).is_some()).is_some());
    // A photo not downloaded yet cannot be forwarded.
    if b.chat_media(hash.clone()).is_none() {
        assert!(
            b.chat_forward(a.feed_id(), pic.id.clone(), vec![g.id.clone()])
                .is_err()
        );
    }
    assert!(wait_until(T, || b.chat_media(hash.clone()).is_some()).is_some());

    // B forwards both to the group and to C privately.
    for id in [&link.id, &pic.id] {
        let r = b
            .chat_forward(a.feed_id(), id.clone(), vec![g.id.clone(), c.feed_id()])
            .unwrap();
        assert_eq!(r.len(), 2);
        assert!(r.iter().all(|x| x.error.is_none()), "{r:?}");
    }
    let mine = items(&b, &g.id);
    let fwd_link = mine
        .iter()
        .find(|i| i.text.as_deref() == Some("https://example.com/a"))
        .unwrap();
    assert!(fwd_link.forwarded && fwd_link.from_me && fwd_link.reply.is_none());
    for chat in [g.id.clone(), b.feed_id()] {
        assert!(
            wait_until(T, || {
                let v = items(&c, &chat);
                v.iter()
                    .any(|i| i.forwarded && i.text.as_deref() == Some("https://example.com/a"))
                    && v.iter()
                        .any(|i| i.forwarded && i.media.first().is_some_and(|m| m.hash == hash))
            })
            .is_some(),
            "C gets both forwards, labelled, in {chat}"
        );
    }
    // The forwarded photo opens on C's phone (fetched from B).
    assert!(
        wait_until(T, || c.chat_media(hash.clone()).as_deref()
            == Some(&photo[..]))
        .is_some()
    );

    // Nothing that is not a message can be forwarded; neither can a removed one.
    a.chat_unsend(b.feed_id(), link.id.clone()).unwrap();
    assert!(
        wait_until(T, || find(&items(&b, &a.feed_id()), &link.id)
            .is_some_and(|i| i.removed))
        .is_some()
    );
    assert!(
        b.chat_forward(a.feed_id(), link.id.clone(), vec![c.feed_id()])
            .is_err()
    );
    let event = items(&b, &g.id).first().unwrap().clone();
    assert!(event.event.is_some());
    assert!(
        b.chat_forward(g.id.clone(), event.id, vec![c.feed_id()])
            .is_err()
    );
    // A target that refuses does not stop the others.
    let r = b
        .chat_forward(a.feed_id(), pic.id.clone(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    assert!(r[0].error.is_some() && r[1].error.is_none());
}

#[test]
fn leaving_or_being_removed_keeps_the_history_until_deleted() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let c = node(&mut net);
    c.follow(a.feed_id()).unwrap();
    a.follow(c.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c) && holds(&c, &a)).is_some());
    let g = a
        .create_group("Keep".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    let hi = a.chat_send(g.id.clone(), text("keep me")).unwrap();
    for n in [&b, &c] {
        assert!(wait_until(T, || find(&items(n, &g.id), &hi.id).is_some()).is_some());
    }
    let view = |n: &HopNode| n.groups().unwrap().into_iter().find(|x| x.id == g.id);

    // B leaves: still listed, marked, with its history, and read-only.
    b.leave_group(g.id.clone()).unwrap();
    let v = view(&b).unwrap();
    assert!(!v.i_am_member && !v.can_send);
    assert_eq!(v.exit, Some(hop_core::GroupExitKind::Left));
    assert!(find(&items(&b, &g.id), &hi.id).is_some());
    assert!(b.chat_previews().unwrap().iter().any(|p| p.chat == g.id));
    assert!(b.chat_send(g.id.clone(), text("still here?")).is_err());

    // C is removed by A: the same, and C knows who did it.
    a.group_remove(g.id.clone(), vec![c.feed_id()]).unwrap();
    assert!(
        wait_until(T, || view(&c)
            .is_some_and(|v| v.exit == Some(hop_core::GroupExitKind::Removed)))
        .is_some()
    );
    let v = view(&c).unwrap();
    assert_eq!(v.removed_by.unwrap().feed, a.feed_id());
    assert!(find(&items(&c, &g.id), &hi.id).is_some());

    // Members cannot delete; B can, and the group is gone from B's phone.
    assert!(a.delete_group_chat(g.id.clone()).is_err());
    b.delete_group_chat(g.id.clone()).unwrap();
    assert!(view(&b).is_none());
    assert!(!b.chat_previews().unwrap().iter().any(|p| p.chat == g.id));
    assert!(items(&b, &g.id).is_empty());
    // New messages in the group never reach B (sealed to members only).
    let after = a.chat_send(g.id.clone(), text("after you left")).unwrap();
    std::thread::sleep(std::time::Duration::from_secs(2));
    assert!(find(&items(&b, &g.id), &after.id).is_none());
    assert!(view(&b).is_none());
}

#[test]
fn a_group_i_left_never_counts_as_unread_even_after_a_restore() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let g = a.create_group("Gone".into(), vec![b.feed_id()]).unwrap();
    let mut sent = Vec::new();
    for t in ["one", "two", "three"] {
        sent.push(a.chat_send(g.id.clone(), text(t)).unwrap().id);
    }
    assert!(
        wait_until(T, || sent
            .iter()
            .all(|id| find(&items(&b, &g.id), id).is_some()))
        .is_some()
    );
    // B reads everything (opening the chat marks it read), then leaves.
    assert_eq!(b.chat_unread_total(vec![]).unwrap(), 0);
    b.leave_group(g.id.clone()).unwrap();
    let b_feed = b.feed_id();
    assert!(
        wait_until(T, || a.head_seq(&b.public_key())
            == b.head_seq(&b.public_key()))
        .is_some()
    );
    let words = b.export_mnemonic().unwrap();
    b.stop();
    drop(b);

    // A keeps chatting in the group (sealed to members only: B can't read it).
    a.chat_send(g.id.clone(), text("after b left")).unwrap();

    // B restores on a new phone: the history replays, every row unread.
    let dir = net.dir();
    let b2 = HopNode::restore_with(
        &dir,
        &words,
        hop_core::NodeConfig::default(),
        net.opts(false),
    )
    .unwrap();
    b2.start().unwrap();
    assert!(
        wait_until(T, || !b2.is_restoring()
            && b2
                .groups()
                .unwrap()
                .iter()
                .any(|x| x.id == g.id && x.exit.is_some()))
        .is_some(),
        "the group comes back, as left"
    );
    assert_eq!(b2.feed_id(), b_feed);
    // Wait for A's messages to replay too.
    assert!(
        wait_until(T, || b2
            .chat_previews()
            .unwrap()
            .iter()
            .any(|p| p.chat == g.id && p.last_ts.is_some()))
        .is_some()
    );
    std::thread::sleep(std::time::Duration::from_secs(2));

    // A group I am out of never counts: not in the total, not on its line.
    let preview = b2
        .chat_previews()
        .unwrap()
        .into_iter()
        .find(|p| p.chat == g.id)
        .unwrap();
    assert_eq!(preview.unread, 0, "inbox line of a left group");
    let view = b2
        .groups()
        .unwrap()
        .into_iter()
        .find(|x| x.id == g.id)
        .unwrap();
    assert_eq!(view.unread, 0, "group view of a left group");
    assert_eq!(b2.chat_unread_total(vec![]).unwrap(), 0, "total");

    // And opening it leaves nothing unread behind.
    let _ = items(&b2, &g.id);
    assert_eq!(b2.chat_unread_total(vec![]).unwrap(), 0);
}

#[derive(Default, Clone)]
struct Events(Arc<std::sync::Mutex<Vec<hop_core::HopEvent>>>);

impl hop_core::HopListener for Events {
    fn on_event(&self, event: hop_core::HopEvent) {
        self.0.lock().unwrap().push(event);
    }
}

impl Events {
    fn typing(&self, chat: &str, from: &str) -> bool {
        self.0.lock().unwrap().iter().any(|e| {
            matches!(e, hop_core::HopEvent::Typing { chat: c, from_feed: f } if c == chat && f == from)
        })
    }
}

#[test]
fn typing_reaches_people_in_the_chat_only_and_is_never_stored() {
    let mut net = Net::new();
    let (a, b) = pair(&mut net);
    let c = node(&mut net);
    c.follow(a.feed_id()).unwrap();
    a.follow(c.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &c) && holds(&c, &a)).is_some());
    let (eb, ec) = (Events::default(), Events::default());
    b.set_listener(Box::new(eb.clone()));
    c.set_listener(Box::new(ec.clone()));
    let heads = a.head_seq(&a.public_key());

    // Private chat: B hears it, C does not.
    assert!(
        wait_until(T, || a.chat_typing(b.feed_id()).unwrap() == 1
            && eb.typing(&a.feed_id(), &a.feed_id()))
        .is_some()
    );
    std::thread::sleep(std::time::Duration::from_millis(500));
    assert!(!ec.typing(&a.feed_id(), &a.feed_id()));

    // Group: every connected member hears it, under the group's id.
    let g = a
        .create_group("Typing".into(), vec![b.feed_id(), c.feed_id()])
        .unwrap();
    let heads = heads + 1;
    assert!(
        wait_until(T, || {
            let _ = a.chat_typing(g.id.clone());
            eb.typing(&g.id, &a.feed_id()) && ec.typing(&g.id, &a.feed_id())
        })
        .is_some()
    );
    // Nothing was written to a feed for it.
    assert_eq!(a.head_seq(&a.public_key()), heads);

    // Out of the group: nothing goes out, and others ignore it.
    a.group_remove(g.id.clone(), vec![c.feed_id()]).unwrap();
    assert!(
        wait_until(T, || c
            .groups()
            .unwrap()
            .iter()
            .any(|x| x.id == g.id && x.exit.is_some()))
        .is_some()
    );
    assert_eq!(c.chat_typing(g.id.clone()).unwrap(), 0);
    // Not a chat id at all.
    assert!(a.chat_typing("nope".into()).is_err());
}
