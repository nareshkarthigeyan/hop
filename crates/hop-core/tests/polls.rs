//! 0.4 polls (feed) over real iroh endpoints on localhost.

mod common;

use common::*;

#[test]
fn poll_votes_replicate_and_latest_vote_wins() {
    let mut net = Net::new();
    let (a, b) = (net.node(), net.node());
    a.post("hello".into(), None, None).unwrap();
    b.post("hello".into(), None, None).unwrap();
    a.follow(b.feed_id()).unwrap();
    b.follow(a.feed_id()).unwrap();
    assert!(wait_until(T, || holds(&a, &b) && holds(&b, &a)).is_some());

    let p = a
        .post_poll(
            "Lunch?".into(),
            vec!["Ramen".into(), " Tacos ".into()],
            3600,
        )
        .unwrap();
    let poll = p.poll.clone().expect("a poll");
    assert_eq!(poll.options, vec!["Ramen", "Tacos"]);
    assert_eq!(poll.counts, vec![0, 0]);
    assert!(!poll.ended);
    // The post text is the readable version older apps show.
    assert!(p.text.as_deref().unwrap().contains("2. Tacos"));

    assert!(
        wait_until(T, || b
            .posts_by(a.feed_id(), 10, None)
            .unwrap()
            .iter()
            .any(|x| x.id == p.id && x.poll.is_some()))
        .is_some(),
        "B sees the poll"
    );
    let mine = b.vote_poll(p.id.clone(), 0).unwrap().poll.unwrap();
    assert_eq!((mine.counts.clone(), mine.my_vote), (vec![1, 0], Some(0)));
    // Changing the vote: the latest one counts.
    let mine = b.vote_poll(p.id.clone(), 1).unwrap().poll.unwrap();
    assert_eq!((mine.counts.clone(), mine.my_vote), (vec![0, 1], Some(1)));
    assert!(b.vote_poll(p.id.clone(), 2).is_err(), "no such option");

    let tally = || {
        a.posts_by(a.feed_id(), 10, None)
            .unwrap()
            .into_iter()
            .find(|x| x.id == p.id)
            .and_then(|x| x.poll)
            .map(|x| x.counts)
    };
    assert!(
        wait_until(T, || tally() == Some(vec![0, 1])).is_some(),
        "A counts B's latest vote: {:?}",
        tally()
    );
}

#[test]
fn poll_input_is_validated() {
    let mut net = Net::new();
    let a = net.node();
    let ok = |q: &str, o: Vec<&str>, secs: u32| {
        a.post_poll(q.into(), o.into_iter().map(String::from).collect(), secs)
            .is_ok()
    };
    assert!(!ok("q", vec!["one"], 3600));
    assert!(!ok("q", vec!["a", "b", "c", "d", "e"], 3600));
    assert!(!ok("q", vec!["a", "  "], 3600));
    assert!(!ok("", vec!["a", "b"], 3600));
    assert!(!ok("q", vec!["a", "b"], 60), "too short");
    assert!(!ok("q", vec!["a", "b"], 8 * 24 * 3600), "too long");
    assert!(ok("q", vec!["a", "b"], 7 * 24 * 3600));
    // Nothing half-published by the refused polls: one post, one poll.
    let posts = a.posts_by(a.feed_id(), 10, None).unwrap();
    assert_eq!(posts.len(), 1);
    assert!(posts[0].poll.is_some());
}
