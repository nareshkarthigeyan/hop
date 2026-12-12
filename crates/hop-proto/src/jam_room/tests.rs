use super::*;
use crate::jam::{ControlMode, Mode, NewTrack};
use proptest::prelude::*;
use proptest::test_runner::RngSeed;

const ROOM: RoomId = [7; 16];
const TOKEN: Token = [9; 16];

fn ids() -> Vec<Identity> {
    (1u8..=5).map(|i| Identity::from_seed(&[i; 32])).collect()
}

fn k(i: &Identity) -> Key {
    i.public().0
}

fn log_for(founder: &Identity) -> RoomLog {
    RoomLog::new(ROOM, &TOKEN, k(founder))
}

fn nt(v: &str) -> NewTrack {
    NewTrack {
        video: v.into(),
        title: format!("song {v}"),
        artist: "someone".into(),
        duration_ms: 200_000,
    }
}

fn open(log: &mut RoomLog, who: &Identity, ts: i64) -> Event {
    log.author(
        who,
        ts,
        Action::Open {
            title: "Jam".into(),
            kind: RoomKind::Chat,
            control: Control::default(),
        },
    )
    .unwrap()
}

fn join(log: &mut RoomLog, who: &Identity, ts: i64) -> Event {
    let proof = join_proof(log.join_key(), &k(who));
    log.author(who, ts, Action::Join { proof }).unwrap()
}

fn cmd(log: &mut RoomLog, who: &Identity, ts: i64, c: Command) -> Event {
    log.author(who, ts, Action::Cmd(c)).unwrap()
}

/// A room opened by `ids[0]` with everyone else joined, as one log.
fn room_of(people: &[Identity]) -> (RoomLog, Vec<Event>) {
    let mut log = log_for(&people[0]);
    let mut all = vec![open(&mut log, &people[0], 1000)];
    for (n, p) in people.iter().enumerate().skip(1) {
        all.push(join(&mut log, p, 1000 + n as i64));
    }
    (log, all)
}

/// The room without its activity time (rejected events still count as activity).
fn room(v: &RoomView) -> RoomView {
    RoomView {
        last_ts: 0,
        ..v.clone()
    }
}

fn deliver(founder: &Identity, events: &[Event]) -> RoomLog {
    let mut log = log_for(founder);
    for e in events {
        log.insert(e.clone()).unwrap();
    }
    log
}

#[test]
fn events_roundtrip_and_refuse_tampering() {
    let p = ids();
    let (_, all) = room_of(&p[..2]);
    for e in &all {
        let b = e.encode().unwrap();
        assert_eq!(Event::decode(&b).unwrap(), *e);
        let mut bad = b.clone();
        let last = bad.len() - 1;
        bad[last] ^= 1;
        assert!(Event::decode(&bad).is_err(), "a changed signature fails");
    }
    // Signed by someone else than the author: refused.
    let body = EventBody {
        room: ROOM,
        author: k(&p[1]),
        lamport: 9,
        ts: 0,
        action: Action::End,
    };
    assert!(Event::sign(&p[0], body).is_err());
}

#[test]
fn the_opener_hosts_and_joiners_follow_in_order() {
    let p = ids();
    let (log, _) = room_of(&p[..4]);
    let v = log.view();
    assert!(v.opened);
    assert_eq!(v.host(), Some(k(&p[0])));
    assert_eq!(
        v.present(),
        p[..4].iter().map(k).collect::<Vec<_>>(),
        "host first, then join order"
    );
}

#[test]
fn a_join_without_the_token_does_not_count() {
    let p = ids();
    let (mut log, _) = room_of(&p[..2]);
    let ev = log
        .author(&p[2], 5000, Action::Join { proof: [0; 32] })
        .unwrap();
    assert!(!log.view().is_present(&k(&p[2])));
    // And a member's command from someone who never joined is ignored.
    let before = log.view().clone();
    cmd(
        &mut log,
        &p[3],
        6000,
        Command::Add {
            tracks: vec![nt("aaaaaaaaaaa")],
            next: false,
        },
    );
    assert_eq!(log.view().state, before.state);
    assert!(ev.verify().is_ok(), "the event itself is well formed");
}

#[test]
fn an_unauthorised_control_event_is_rejected_everywhere() {
    let p = ids();
    let (mut log, mut all) = room_of(&p[..3]);
    all.push(cmd(
        &mut log,
        &p[1],
        2000,
        Command::Add {
            tracks: vec![nt("aaaaaaaaaaa"), nt("bbbbbbbbbbb")],
            next: false,
        },
    ));
    assert!(log.view().state.playing);
    // The host gives control to nobody else.
    all.push(
        log.author(
            &p[0],
            3000,
            Action::Control(Control {
                mode: ControlMode::HostOnly,
                allowed: vec![],
            }),
        )
        .unwrap(),
    );
    let before = log.view().clone();
    // A member (a modified client: its own app would not send these) tries anyway.
    all.push(cmd(&mut log, &p[1], 4000, Command::Pause));
    all.push(cmd(&mut log, &p[1], 4001, Command::Next));
    all.push(
        log.author(
            &p[1],
            4002,
            Action::Control(Control {
                mode: ControlMode::Everyone,
                allowed: vec![],
            }),
        )
        .unwrap(),
    );
    all.push(
        log.author(&p[1], 4003, Action::MakeHost { to: k(&p[1]) })
            .unwrap(),
    );
    all.push(log.author(&p[2], 4004, Action::End).unwrap());
    assert_eq!(
        room(log.view()),
        room(&before),
        "nothing a member without control sent counted"
    );
    // Appending stays open to everyone.
    all.push(cmd(
        &mut log,
        &p[2],
        5000,
        Command::Add {
            tracks: vec![nt("ccccccccccc")],
            next: false,
        },
    ));
    assert_eq!(log.view().state.queue.len(), 3);
    // Every phone that gets the same events, in any order, agrees.
    let mut rev = all.clone();
    rev.reverse();
    assert_eq!(deliver(&p[0], &rev).view(), log.view());
}

#[test]
fn the_host_hands_over_and_leaving_passes_it_on() {
    let p = ids();
    let (mut log, _) = room_of(&p[..4]);
    log.author(&p[0], 2000, Action::MakeHost { to: k(&p[2]) })
        .unwrap();
    assert_eq!(log.view().host(), Some(k(&p[2])));
    // The new host leaves: the earliest-joined member still here (the old host) hosts.
    log.author(&p[2], 3000, Action::Leave).unwrap();
    assert_eq!(log.view().host(), Some(k(&p[0])));
    log.author(&p[0], 3500, Action::Leave).unwrap();
    assert_eq!(log.view().host(), Some(k(&p[1])));
    // Coming back does not take the role back.
    join(&mut log, &p[0], 4000);
    assert_eq!(log.view().host(), Some(k(&p[1])));
}

#[test]
fn a_silent_host_is_stood_in_for_and_gets_the_role_back() {
    let p = ids();
    let (log, _) = room_of(&p[..4]);
    // The host drops; two members time out at once and both say so.
    let mut b = log.clone();
    let mut c = log.clone();
    let g1 = b
        .author(&p[1], 20_000, Action::Gone { who: k(&p[0]) })
        .unwrap();
    let g2 = c
        .author(&p[2], 20_000, Action::Gone { who: k(&p[0]) })
        .unwrap();
    // Each sees the other's too.
    b.insert(g2.clone()).unwrap();
    c.insert(g1.clone()).unwrap();
    assert_eq!(b.view(), c.view());
    assert_eq!(
        b.view().host(),
        Some(k(&p[1])),
        "earliest-joined present member"
    );
    // The host returns: it joins again and is host again (it never left).
    let back = join(&mut b, &p[0], 30_000);
    c.insert(back).unwrap();
    assert_eq!(c.view().host(), Some(k(&p[0])));
    assert_eq!(b.view(), c.view());
}

#[test]
fn a_late_joiner_converges_on_the_same_room() {
    let p = ids();
    let (mut log, _) = room_of(&p[..3]);
    cmd(
        &mut log,
        &p[1],
        2000,
        Command::Add {
            tracks: vec![nt("aaaaaaaaaaa"), nt("bbbbbbbbbbb"), nt("ccccccccccc")],
            next: false,
        },
    );
    cmd(&mut log, &p[2], 3000, Command::Next);
    cmd(&mut log, &p[0], 4000, Command::Pause);
    log.author(
        &p[0],
        4500,
        Action::Control(Control {
            mode: ControlMode::Chosen,
            allowed: vec![k(&p[2])],
        }),
    )
    .unwrap();
    // A newcomer gets everything (from any member or the relay) in some order.
    let mut got = log.missing_from(&HashSet::new());
    got.rotate_left(3);
    let mut late = deliver(&p[0], &got);
    assert_eq!(late.view(), log.view());
    // Then joins: both agree again.
    let j = join(&mut late, &p[3], 5000);
    log.insert(j).unwrap();
    assert_eq!(late.view(), log.view());
    assert!(late.view().is_present(&k(&p[3])));
    // Its next event comes after everything it has seen.
    assert!(late.next_lamport() > log.events().map(|e| e.body.lamport).max().unwrap() - 1);
}

#[test]
fn concurrent_adds_name_the_same_tracks_everywhere() {
    let p = ids();
    let (base, _) = room_of(&p[..3]);
    let mut a = base.clone();
    let mut b = base.clone();
    let ea = cmd(
        &mut a,
        &p[1],
        2000,
        Command::Add {
            tracks: vec![nt("aaaaaaaaaaa")],
            next: false,
        },
    );
    let eb = cmd(
        &mut b,
        &p[2],
        2000,
        Command::Add {
            tracks: vec![nt("bbbbbbbbbbb")],
            next: false,
        },
    );
    let b_id = b.view().state.queue[0].id;
    // B removes its own track before hearing about A's.
    let er = cmd(&mut b, &p[2], 2100, Command::Remove { item: b_id });
    a.insert(eb).unwrap();
    a.insert(er.clone()).unwrap();
    b.insert(ea).unwrap();
    assert_eq!(a.view(), b.view());
    let vids: Vec<&str> = a
        .view()
        .state
        .queue
        .iter()
        .map(|t| t.video.as_str())
        .collect();
    assert_eq!(
        vids,
        vec!["aaaaaaaaaaa"],
        "B's remove took B's track, not A's"
    );
}

#[test]
fn the_founders_open_beats_any_other() {
    let p = ids();
    let mut log = log_for(&p[0]);
    // Someone else opens first (say, a phone that took over a 0.8 room).
    let mut other = RoomLog::new(ROOM, &TOKEN, k(&p[1]));
    let o = open(&mut other, &p[1], 10);
    log.insert(o).unwrap();
    assert_eq!(log.view().opener, Some(k(&p[1])));
    let mut f = log_for(&p[0]);
    let fo = open(&mut f, &p[0], 20);
    log.insert(fo).unwrap();
    assert_eq!(log.view().opener, Some(k(&p[0])));
}

#[test]
fn a_bridge_acts_for_a_0_8_phone_within_its_rights() {
    let p = ids();
    let (mut log, _) = room_of(&p[..2]);
    let old = k(&p[4]);
    log.author(
        &p[1],
        2000,
        Action::Bridged {
            who: old,
            act: BridgedAct::Join,
        },
    )
    .unwrap();
    assert!(log.view().is_present(&old));
    assert_ne!(log.view().host(), Some(old));
    log.author(
        &p[1],
        2100,
        Action::Bridged {
            who: old,
            act: BridgedAct::Cmd(Command::Add {
                tracks: vec![nt("aaaaaaaaaaa")],
                next: false,
            }),
        },
    )
    .unwrap();
    assert_eq!(log.view().state.queue[0].added_by, old);
    // A bridge can't speak for a member that joined on its own.
    let before = log.view().clone();
    log.author(
        &p[1],
        2200,
        Action::Bridged {
            who: k(&p[0]),
            act: BridgedAct::Cmd(Command::Pause),
        },
    )
    .unwrap();
    assert_eq!(room(log.view()), room(&before));
    // The bridge leaves: the 0.8 phone is gone with it until another bridge takes it.
    log.author(&p[1], 3000, Action::Leave).unwrap();
    assert!(!log.view().is_present(&old));
}

#[test]
fn shuffle_and_keep_it_going_are_the_rooms_and_move_no_track_on_older_phones() {
    let p = ids();
    let (mut log, _) = room_of(&p[..3]);
    let tracks = ["aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd"];
    cmd(
        &mut log,
        &p[0],
        2000,
        Command::Add {
            tracks: tracks.iter().map(|v| nt(v)).collect(),
            next: false,
        },
    );
    let up = |l: &RoomLog| -> Vec<u32> { l.view().state.up_next().iter().map(|t| t.id).collect() };
    let before = up(&log);
    assert_eq!(before.len(), 3, "the first plays, three are up next");

    // B turns shuffle on: every phone holds the order it was in.
    let drawn: Vec<u32> = before.iter().rev().copied().collect();
    cmd(
        &mut log,
        &p[1],
        3000,
        Command::with_modes(drawn.clone(), &[Mode::Shuffle(true)]),
    );
    assert!(log.view().modes.shuffle);
    assert_eq!(log.view().modes.unshuffled, before);
    assert_eq!(up(&log), drawn);

    // C turns Keep it going on: no track moves.
    let queue = log.view().state.queue.clone();
    cmd(
        &mut log,
        &p[2],
        4000,
        Command::with_modes(Vec::new(), &[Mode::KeepGoing(true)]),
    );
    assert!(log.view().modes.keep_going);
    assert_eq!(log.view().state.queue, queue);

    // A song added while shuffled, then C turns shuffle off with the order to put back.
    cmd(
        &mut log,
        &p[0],
        5000,
        Command::Add {
            tracks: vec![nt("eeeeeeeeeee")],
            next: false,
        },
    );
    let added = *up(&log).last().unwrap();
    cmd(
        &mut log,
        &p[2],
        6000,
        Command::with_modes(before.clone(), &[Mode::Shuffle(false)]),
    );
    assert!(!log.view().modes.shuffle && log.view().modes.unshuffled.is_empty());
    let mut back = before.clone();
    back.push(added);
    assert_eq!(up(&log), back, "the old order, what came since after it");

    // Without control nobody sets them, on any phone.
    let mut host_only = log.view().control.clone();
    host_only.mode = ControlMode::HostOnly;
    log.author(&p[0], 7000, Action::Control(host_only)).unwrap();
    cmd(
        &mut log,
        &p[1],
        8000,
        Command::with_modes(Vec::new(), &[Mode::KeepGoing(false)]),
    );
    assert!(log.view().modes.keep_going);

    // 0.9.0 and 0.9.1 phones apply the same commands with `JamState::apply`, which
    // skips ids no track has: their queue is the one these phones hold.
    let mut old = JamState::default();
    for e in log.events() {
        if let Action::Cmd(c) = &e.body.action {
            old.apply(c, e.body.author, e.body.ts);
        }
    }
    let titles = |s: &JamState| s.queue.iter().map(|t| t.title.clone()).collect::<Vec<_>>();
    assert_eq!(titles(&old), titles(&log.view().state));
}

#[test]
fn private_is_the_rooms_and_lets_in_only_who_was_in_or_invited() {
    let p = ids();
    let (mut log, _) = room_of(&p[..2]);
    let outsider = p[3].public().0;
    assert!(log.view().lets_in(&outsider, false), "public: anyone");
    // B (with control, as everyone has by default) makes it private.
    cmd(
        &mut log,
        &p[1],
        2000,
        Command::with_modes(Vec::new(), &[Mode::Private(true)]),
    );
    let v = log.view();
    assert!(v.modes.private);
    assert!(v.lets_in(&p[0].public().0, false), "people who were in");
    assert!(v.lets_in(&p[1].public().0, false));
    assert!(!v.lets_in(&outsider, false), "nobody new");
    assert!(v.lets_in(&outsider, true), "unless invited while private");
    // Someone who left may come back.
    log.author(&p[1], 2500, Action::Leave).unwrap();
    assert!(log.view().lets_in(&p[1].public().0, false));

    // Without control nobody changes it, on any phone.
    let mut host_only = log.view().control.clone();
    host_only.mode = ControlMode::HostOnly;
    log.author(&p[0], 3000, Action::Control(host_only)).unwrap();
    join(&mut log, &p[2], 3100);
    cmd(
        &mut log,
        &p[2],
        3200,
        Command::with_modes(Vec::new(), &[Mode::Private(false)]),
    );
    assert!(log.view().modes.private);
    cmd(
        &mut log,
        &p[0],
        3300,
        Command::with_modes(Vec::new(), &[Mode::Private(false)]),
    );
    assert!(!log.view().modes.private);
    assert!(log.view().lets_in(&outsider, false));
}

#[test]
fn mode_ids_keep_their_values() {
    // Phones that know Shuffle and Keep it going hold them at these ids; Private sits below.
    assert_eq!(Mode::Shuffle(false).id(), u32::MAX - 3);
    assert_eq!(Mode::Shuffle(true).id(), u32::MAX - 2);
    assert_eq!(Mode::KeepGoing(false).id(), u32::MAX - 1);
    assert_eq!(Mode::KeepGoing(true).id(), u32::MAX);
    assert_eq!(Mode::Private(false).id(), u32::MAX - 5);
    assert_eq!(Mode::Private(true).id(), u32::MAX - 4);
    for m in [
        Mode::Private(true),
        Mode::Private(false),
        Mode::KeepGoing(true),
    ] {
        assert_eq!(Mode::of(m.id()), Some(m));
    }
    assert_eq!(Mode::of(u32::MAX - 6), None);
}

#[test]
fn the_end_is_final() {
    let p = ids();
    let (mut log, _) = room_of(&p[..2]);
    log.author(&p[0], 2000, Action::End).unwrap();
    assert!(log.view().ended);
    let before = log.view().clone();
    join(&mut log, &p[2], 3000);
    cmd(&mut log, &p[1], 3001, Command::Play);
    assert_eq!(room(log.view()), room(&before));
}

#[test]
fn frames_roundtrip_and_refuse_junk() {
    let p = ids();
    let (log, all) = room_of(&p[..3]);
    let chat = SignedChat::sign(
        &p[1],
        ChatBody3 {
            room: ROOM,
            from: k(&p[1]),
            by: k(&p[1]),
            id: 42,
            ts: 5,
            text: "hi".into(),
        },
    )
    .unwrap();
    assert!(chat.verify().is_ok());
    let frames = vec![
        Frame3::Hello {
            room: ROOM,
            proof: join_proof(log.join_key(), &k(&p[1])),
            have: log.short_ids(),
        },
        Frame3::Hi {
            have: vec![1, 2, 3],
            chat: vec![chat.clone()],
        },
        Frame3::Refused {
            reason: Refusal3::Ended,
        },
        Frame3::Events(all.clone()),
        Frame3::Chat(chat),
        Frame3::Ping { t_ms: 9 },
        Frame3::Pong {
            t_ms: 9,
            room_ms: 10,
        },
        Frame3::Bye,
    ];
    for f in frames {
        let wire = f.encode().unwrap();
        assert_eq!(Frame3::decode(&wire[4..]).unwrap(), f);
    }
    assert!(Frame3::Events(vec![]).encode().is_err());
    assert!(Frame3::decode(&[200, 1, 2]).is_err());
}

#[test]
fn relay_records_open_only_with_the_room_key() {
    let p = ids();
    let (_, all) = room_of(&p[..3]);
    let (key, tag) = relay_keys(&ROOM, &TOKEN);
    let sealed = seal_relay(&key, &tag, &all).unwrap();
    assert_eq!(open_relay(&key, &tag, &sealed).unwrap(), all);
    let (other, otag) = relay_keys(&ROOM, &[1; 16]);
    assert!(open_relay(&other, &tag, &sealed).is_none());
    assert!(open_relay(&key, &otag, &sealed).is_none());
    // Batches always fit a record.
    let many: Vec<Event> = (0..200).map(|i| all[i % all.len()].clone()).collect();
    for b in relay_batches(&many) {
        assert!(seal_relay(&key, &tag, &b).is_ok());
    }
}

#[test]
fn announcements_open_for_friends_only() {
    let p = ids();
    let (key, tag) = relay_keys(&ROOM, &TOKEN);
    let body = LiveBody {
        room: ROOM,
        host: k(&p[0]),
        title: "Naresh's Jam".into(),
        started_ms: 5,
        relay_key: key,
        relay_tag: tag,
        token: Some(TOKEN),
    };
    let env = seal_live(&p[0], &[p[1].public(), p[2].public()], &body).unwrap();
    assert_eq!(open_live(&p[1], &p[0].public(), &env), Some(body.clone()));
    assert_eq!(open_live(&p[0], &p[0].public(), &env), Some(body.clone()));
    assert_eq!(open_live(&p[3], &p[0].public(), &env), None);
    // Claiming another author fails.
    assert_eq!(open_live(&p[1], &p[2].public(), &env), None);
    let too_many: Vec<PublicKey> = (0..40u8)
        .map(|i| Identity::from_seed(&[100 + i; 32]).public())
        .collect();
    assert!(seal_live(&p[0], &too_many, &body).is_err());
}

// ------------------------------------------------------------------ convergence

/// Deterministic pseudo-randomness for shuffles inside a case.
struct Lcg(u64);
impl Lcg {
    fn next(&mut self) -> u64 {
        self.0 = self
            .0
            .wrapping_mul(6364136223846793005)
            .wrapping_add(1442695040888963407);
        self.0 >> 33
    }
    fn below(&mut self, n: usize) -> usize {
        (self.next() as usize) % n.max(1)
    }
}

fn action_for(kind: u8, param: u32, log: &RoomLog, people: &[Identity]) -> Action {
    let q: Vec<u32> = log.view().state.queue.iter().map(|t| t.id).collect();
    let item = if q.is_empty() {
        param
    } else {
        q[param as usize % q.len()]
    };
    let vids = ["aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd"];
    match kind {
        0 | 1 => Action::Cmd(Command::Add {
            tracks: (0..=(param % 3))
                .map(|i| nt(vids[((param + i) % 4) as usize]))
                .collect(),
            next: kind == 1,
        }),
        2 => Action::Cmd(Command::Remove { item }),
        3 => Action::Cmd(Command::Move {
            item,
            to: param % 5,
        }),
        4 => Action::Cmd(Command::Select { item }),
        5 => Action::Cmd(Command::Play),
        6 => Action::Cmd(Command::Pause),
        7 => Action::Cmd(Command::Seek {
            position_ms: param as u64 * 997,
        }),
        8 => Action::Cmd(Command::Next),
        9 => Action::Cmd(Command::Prev),
        10 => Action::Cmd(Command::Ended { item }),
        11 => Action::Cmd(Command::Shuffle {
            order: q.iter().rev().copied().collect(),
        }),
        // Shuffle on or off (with an order), Keep it going on or off.
        17 => Action::Cmd(Command::with_modes(
            q.iter().rev().copied().collect(),
            &[crate::jam::Mode::Shuffle(param.is_multiple_of(2))],
        )),
        18 => Action::Cmd(Command::with_modes(
            Vec::new(),
            &[crate::jam::Mode::KeepGoing(param.is_multiple_of(2))],
        )),
        19 => Action::Cmd(Command::with_modes(
            Vec::new(),
            &[crate::jam::Mode::Private(param.is_multiple_of(2))],
        )),
        12 => Action::Control(Control {
            mode: [
                ControlMode::Everyone,
                ControlMode::HostOnly,
                ControlMode::Chosen,
            ][param as usize % 3],
            allowed: vec![people[param as usize % people.len()].public().0],
        }),
        13 => Action::MakeHost {
            to: people[param as usize % people.len()].public().0,
        },
        14 => Action::Gone {
            who: people[param as usize % people.len()].public().0,
        },
        15 => Action::Leave,
        16 => Action::Join {
            proof: join_proof(
                log.join_key(),
                &people[param as usize % people.len()].public().0,
            ),
        },
        _ => Action::End,
    }
}

proptest! {
    #![proptest_config(ProptestConfig {
        cases: 300,
        rng_seed: RngSeed::Fixed(0x4a4d_0090),
        failure_persistence: None,
        ..ProptestConfig::default()
    })]

    /// Four phones each author events from what they have heard so far (a
    /// random part of everything). Three receivers get every event, shuffled
    /// and duplicated: they all end in the same room, the same as getting
    /// them in order, with one host.
    #[test]
    fn convergence_under_reordering_and_duplication(
        steps in proptest::collection::vec((0usize..4, 0u8..21, 0u32..50, any::<u64>()), 1..70),
        seed in any::<u64>(),
    ) {
        let p = ids();
        let people = &p[..4];
        let mut logs: Vec<RoomLog> = (0..4).map(|_| log_for(&people[0])).collect();
        let mut all: Vec<Event> = Vec::new();
        all.push(open(&mut logs[0], &people[0], 1000));
        for i in 1..4 {
            logs[i].insert(all[0].clone()).unwrap();
            let j = join(&mut logs[i], &people[i], 1000 + i as i64);
            all.push(j);
        }
        let mut ts = 2000i64;
        for (who, kind, param, mask) in steps {
            // Hear a random part of what has been said so far.
            for (n, e) in all.iter().enumerate() {
                if mask >> (n % 64) & 1 == 1 {
                    let _ = logs[who].insert(e.clone());
                }
            }
            ts += (param as i64 % 7) * 300 - 600; // clocks drift, sometimes backwards
            let action = action_for(kind, param, &logs[who], people);
            if let Ok(e) = logs[who].author(&people[who], ts, action) {
                all.push(e);
            }
        }
        let in_order = deliver(&people[0], &all);
        let mut rng = Lcg(seed);
        for _ in 0..3 {
            let mut shuffled = all.clone();
            for i in (1..shuffled.len()).rev() {
                let j = rng.below(i + 1);
                shuffled.swap(i, j);
            }
            // Duplicates, too.
            for _ in 0..rng.below(10) {
                let d = shuffled[rng.below(shuffled.len())].clone();
                let at = rng.below(shuffled.len());
                shuffled.insert(at, d);
            }
            let got = deliver(&people[0], &shuffled);
            prop_assert_eq!(got.view(), in_order.view());
            prop_assert!(got.view().state.validate_up_to(MAX_QUEUE_V2).is_ok());
            let hosts = got.view().present().first().copied();
            prop_assert_eq!(hosts, got.view().host());
        }
    }

    #[test]
    fn event_decode_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..600)) {
        if let Ok(e) = Event::decode(&bytes) {
            prop_assert_eq!(e.encode().unwrap(), bytes);
        }
    }

    #[test]
    fn frame3_decode_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..600)) {
        if let Ok(f) = Frame3::decode(&bytes) {
            prop_assert_eq!(f.encode().unwrap()[4..].to_vec(), bytes);
        }
    }

    #[test]
    fn mutated_events_never_panic(flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..6)) {
        let p = ids();
        let (_, all) = room_of(&p[..2]);
        let mut b = all[1].encode().unwrap();
        for (at, v) in flips {
            let i = at % b.len();
            b[i] = v;
        }
        if let Ok(e) = Event::decode(&b) {
            prop_assert_eq!(e.encode().unwrap(), b);
        }
    }

    #[test]
    fn relay_and_live_opening_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..2000)) {
        let p = ids();
        let (key, tag) = relay_keys(&ROOM, &TOKEN);
        let _ = open_relay(&key, &tag, &bytes);
        let _ = open_live(&p[0], &p[1].public(), &bytes);
    }
}
