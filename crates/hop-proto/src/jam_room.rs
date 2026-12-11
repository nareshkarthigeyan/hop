//! Hostless Jam rooms (0.9, `hop/jam/3`): shared signed state, like a group.
//!
//! Up to 0.8 one phone owned a room and the others followed it; when it went
//! quiet, members took over on their own, and two of them doing so at once
//! split the room (#87). From 0.9 no phone carries the room. Every change is a
//! signed, timestamped [`Event`]; every phone keeps the room's events and
//! applies the same deterministic rule to them ([`RoomLog`]), so phones that
//! hold the same events hold the same room, whatever order they came in.
//!
//! ```text
//! Event      = { body: EventBody, sig: ed25519(author, "hop/jam-event/1" ‖ postcard(body)) }
//! EventBody  = { room: [u8;16], author: [u8;32], lamport: u64, ts: i64 /* room clock */, action }
//! Action     = 0 Open { title, kind, control }        // the room's first event
//!            | 1 Seed { tracks, head }                // opener only: a queue carried over
//!            | 2 Join { proof }                       // proof = keyed_hash(join_key(room, token), author)
//!            | 3 Leave | 4 Gone { who }               // left / not heard from
//!            | 5 Cmd(Command)                         // play, pause, seek, skip, queue edits
//!            | 6 Control(Control) | 7 MakeHost { to } | 8 End   // host only
//!            | 9 Bridged { who, act }                 // a 0.9 member acting for a 0.8 phone
//! ```
//!
//! **The rule** ([`RoomLog`]): events are applied in the total order
//! `(lamport, ts, author, event id)`. Lamport clocks make every event come
//! after everything its author had seen, so the latest event wins and
//! concurrent events fall in the same order everywhere. Play, pause and seek
//! set the timeline's anchor (`position_ms` at the event's `ts`), so the
//! position is computed from the last anchor. Tracks added by an event get ids
//! derived from the event's id, so the same event names the same tracks on
//! every phone even when a concurrent event lands before it.
//!
//! **Roles stay.** The room has a host and a control policy
//! ([`Control`]), and they are part of the shared state: an event from
//! someone without the right at that point in the order is ignored on every
//! phone, so a modified client can't take control. The opener is the first
//! host; `MakeHost` hands it on; when the host leaves (`Leave`) the
//! earliest-joined member still present becomes host for good, and while the
//! host is only absent (`Gone`) the earliest-joined present member acts as
//! host until it is back. Presence is part of the log too, so every phone
//! works out the same host.
//!
//! Events travel to every member directly over `hop/jam/3` ([`Frame3`]) and
//! through feeds sealed with the room key ([`seal_relay`], `Content::JamRelay`),
//! so pubs carry them like group messages and a phone that was away, or joins
//! late, catches up from either.

use std::collections::{BTreeMap, HashMap, HashSet};

use chacha20poly1305::ChaCha20Poly1305;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use hkdf::Hkdf;
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use zeroize::Zeroizing;

use crate::ProtoError;
use crate::jam::{
    Command, Control, JamState, MAX_CHAT_CHARS, MAX_FRAME, MAX_MEMBERS, MAX_QUEUE, MAX_QUEUE_V2,
    Modes, RoomId, Token, Track, room_title_ok,
};
use crate::keys::{Identity, PublicKey, Signature, random_bytes, x25519_public};
use crate::message::bad_chars;

/// The hostless Jam protocol (0.9). 0.9 phones dial it first and serve it
/// alongside `hop/jam/2` and `hop/jam/1`, which they answer as a bridge.
pub const ALPN_V3: &[u8] = b"hop/jam/3";
const EVENT_DOMAIN: &[u8] = b"hop/jam-event/1";
const CHAT_DOMAIN: &[u8] = b"hop/jam-chat/1";
const RELAY_AAD: &[u8] = b"hop/jam-relay/1";
const LIVE_WRAP_INFO: &[u8] = b"hop/jam-live/1/wrap";
const LIVE_VERSION: u8 = 1;

/// Largest encoded event: one always fits a feed relay record on its own.
pub const MAX_EVENT_BYTES: usize = 10 * 1024;
/// Events one room keeps. Each phone holds the whole log in memory and a
/// joiner downloads it; 20,000 is days of steady listening.
pub const MAX_LOG_EVENTS: usize = 20_000;
/// Chat lines a `Hi` carries (the newest).
pub const MAX_CHAT_IN_HI: usize = 40;
/// Track ids derived from event ids stay below this, so `next_id` never wraps.
const ID_SPACE: u32 = 1 << 30;
/// Plaintext room in one relay record (the extension envelope is ≤ 12 KiB).
pub const MAX_RELAY_PLAIN: usize = 11 * 1024 + 512;
/// Recipients of one personal-Jam announcement (the author is one more).
pub const MAX_LIVE_RECIPIENTS: usize = 31;

pub type Key = [u8; 32];

/// What a room belongs to.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum RoomKind {
    /// Started from a chat (private or group): its invite is in that chat.
    #[default]
    Chat,
    /// A personal Jam (#92): announced to the opener's friends.
    /// `friends_can_join` false: friends see it but only invited people join.
    Personal { friends_can_join: bool },
}

/// Where the player was when a queue was carried over ([`Action::Seed`]).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SeedHead {
    pub current: Option<u32>,
    pub playing: bool,
    pub position_ms: u64,
}

/// What a bridge did for a 0.8 phone linked to it over `hop/jam/2`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum BridgedAct {
    Join,
    Leave,
    Cmd(Command),
}

/// Variant order is part of the wire format.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Action {
    /// The room's first event: its opener is its first host.
    Open {
        title: String,
        kind: RoomKind,
        control: Control,
    },
    /// Opener only: tracks (with their ids) carried over from a 0.8 room this
    /// phone took over, and on the last part where its player was.
    Seed {
        tracks: Vec<Track>,
        head: Option<SeedHead>,
    },
    /// I am in the room. `proof` shows I hold the room's token ([`join_proof`]).
    Join {
        proof: [u8; 32],
    },
    /// I left. If I was the host, the earliest-joined member still here is host from now on.
    Leave,
    /// `who` has not been heard from: not present until it joins again.
    Gone {
        who: Key,
    },
    Cmd(Command),
    /// Host only: who may control the player.
    Control(Control),
    /// Host only: `to` (present) is host from now on.
    MakeHost {
        to: Key,
    },
    /// Host only: the room is over for everyone.
    End,
    /// A 0.9 member (the author) acting for `who`, a 0.8 phone linked to it.
    Bridged {
        who: Key,
        act: BridgedAct,
    },
}

/// The signed part of an event.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct EventBody {
    pub room: RoomId,
    pub author: Key,
    /// Greater than the lamport of every event the author had seen.
    pub lamport: u64,
    /// Room clock (unix ms): the host's clock as members estimate it.
    pub ts: i64,
    pub action: Action,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Event {
    pub body: EventBody,
    pub sig: Signature,
}

/// Total order of events: lamport, then time, then author, then event id.
pub type OrderKey = (u64, i64, Key, [u8; 32]);

fn text_ok(t: &str, max: usize) -> bool {
    !t.trim().is_empty() && t.chars().count() <= max && !bad_chars(t)
}

fn tracks_ok(tracks: &[Track]) -> bool {
    let mut seen = HashSet::new();
    tracks.len() <= MAX_QUEUE
        && tracks
            .iter()
            .all(|t| t.validate().is_ok() && seen.insert(t.id) && t.id < u32::MAX)
}

impl Action {
    /// Limits that don't depend on the room.
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        match self {
            Action::Open { title, control, .. } => {
                if !room_title_ok(title) {
                    return bad("bad jam title");
                }
                control.validate()
            }
            Action::Seed { tracks, .. } => {
                if !tracks_ok(tracks) {
                    return bad("bad seed");
                }
                Ok(())
            }
            Action::Cmd(c)
            | Action::Bridged {
                act: BridgedAct::Cmd(c),
                ..
            } => c.validate(),
            Action::Control(c) => c.validate(),
            _ => Ok(()),
        }
    }
}

fn signing_input(domain: &[u8], body: &[u8]) -> Vec<u8> {
    let mut v = Vec::with_capacity(domain.len() + body.len());
    v.extend_from_slice(domain);
    v.extend_from_slice(body);
    v
}

impl Event {
    /// Signs `body` (whose author must be `id`'s key).
    pub fn sign(id: &Identity, body: EventBody) -> Result<Event, ProtoError> {
        if body.author != id.public().0 {
            return Err(ProtoError::Invalid("event author is not the signer".into()));
        }
        body.action.validate()?;
        let bytes =
            postcard::to_allocvec(&body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        let sig = id.sign(&signing_input(EVENT_DOMAIN, &bytes));
        let ev = Event { body, sig };
        if ev.encode()?.len() > MAX_EVENT_BYTES {
            return Err(ProtoError::TooLarge);
        }
        Ok(ev)
    }

    /// Checks limits and the author's signature.
    pub fn verify(&self) -> Result<(), ProtoError> {
        self.body.action.validate()?;
        let bytes =
            postcard::to_allocvec(&self.body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        PublicKey(self.body.author).verify(&signing_input(EVENT_DOMAIN, &bytes), &self.sig)
    }

    pub fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))
    }

    /// Decodes and verifies one event: canonical, within limits, signed. Never panics.
    pub fn decode(bytes: &[u8]) -> Result<Event, ProtoError> {
        if bytes.len() > MAX_EVENT_BYTES {
            return Err(ProtoError::TooLarge);
        }
        let (ev, rest): (Event, &[u8]) =
            postcard::take_from_bytes(bytes).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !rest.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes".into()));
        }
        if ev.encode()? != bytes {
            return Err(ProtoError::Encoding("non-canonical event".into()));
        }
        ev.verify()?;
        Ok(ev)
    }

    /// blake3 of the encoded event.
    pub fn id(&self) -> [u8; 32] {
        *blake3::hash(&self.encode().unwrap_or_default()).as_bytes()
    }

    pub fn order_key(&self) -> OrderKey {
        (self.body.lamport, self.body.ts, self.body.author, self.id())
    }
}

/// The first 8 bytes of an event id, to say which events a phone holds.
pub fn short_id(id: &[u8; 32]) -> u64 {
    let mut b = [0u8; 8];
    b.copy_from_slice(&id[..8]);
    u64::from_le_bytes(b)
}

/// The key members prove they hold the token with.
pub fn join_key(room: &RoomId, token: &Token) -> [u8; 32] {
    let mut m = Vec::with_capacity(32);
    m.extend_from_slice(room);
    m.extend_from_slice(token);
    blake3::derive_key("hop/jam/join/1", &m)
}

/// `author` holds the token: only token holders can compute it.
pub fn join_proof(join_key: &[u8; 32], author: &Key) -> [u8; 32] {
    *blake3::keyed_hash(join_key, author).as_bytes()
}

/// The key and tag of a room's feed relay records. Both come from the token,
/// so only people who hold it (or were given the key by a personal Jam's
/// announcement) can find and read them.
pub fn relay_keys(room: &RoomId, token: &Token) -> ([u8; 32], [u8; 16]) {
    let mut m = Vec::with_capacity(32);
    m.extend_from_slice(room);
    m.extend_from_slice(token);
    let key = blake3::derive_key("hop/jam/relay-key/1", &m);
    let t = blake3::derive_key("hop/jam/relay-tag/1", &m);
    let mut tag = [0u8; 16];
    tag.copy_from_slice(&t[..16]);
    (key, tag)
}

// ------------------------------------------------------------------ the room

/// Someone who has been in the room, in join order.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Member {
    pub key: Key,
    /// Here now (not left, not gone quiet).
    pub present: bool,
    /// Left on purpose (a `Leave`): acts only after joining again.
    pub left: bool,
    /// A 0.8 phone linked through this 0.9 member.
    pub via: Option<Key>,
}

/// The room every phone works out from the same events.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct RoomView {
    pub opened: bool,
    pub opener: Option<Key>,
    pub title: String,
    pub kind: RoomKind,
    /// `at_ms` on the room clock.
    pub state: JamState,
    pub control: Control,
    /// The host by `Open`, `MakeHost` or succession after a `Leave`. While it
    /// is not present, [`RoomView::host`] is the earliest-joined present member.
    pub designated: Option<Key>,
    /// Everyone who has been in the room, in join order.
    pub members: Vec<Member>,
    pub ended: bool,
    /// Room time of the newest applied event.
    pub last_ts: i64,
    /// Shuffle and Keep it going (0.9.2): what the room is set to.
    pub modes: Modes,
}

/// What a phone applies events with besides the events themselves.
#[derive(Clone, Copy)]
struct Rules {
    join_key: [u8; 32],
    founder: Key,
    founder_open: bool,
    /// A viewer without the token: joins can't be checked, so they count.
    viewer: bool,
}

impl RoomView {
    fn member(&self, k: &Key) -> Option<&Member> {
        self.members.iter().find(|m| m.key == *k)
    }

    fn member_mut(&mut self, k: &Key) -> Option<&mut Member> {
        self.members.iter_mut().find(|m| m.key == *k)
    }

    /// Here now and linked directly (not through a bridge).
    pub fn is_present_native(&self, k: &Key) -> bool {
        self.member(k).is_some_and(|m| m.present && m.via.is_none())
    }

    pub fn is_present(&self, k: &Key) -> bool {
        self.member(k).is_some_and(|m| m.present)
    }

    /// #130: `k` has been in the room (it may be back while the room is private).
    pub fn has_been_in(&self, k: &Key) -> bool {
        self.member(k).is_some()
    }

    /// #130: may `k` come in? Anyone while the room is public; while it is
    /// private, people who have been in it, and people `invited` (by the
    /// phone that answers) while it is.
    pub fn lets_in(&self, k: &Key, invited: bool) -> bool {
        !self.modes.private || invited || self.has_been_in(k)
    }

    /// The host now: the designated host while present, else the
    /// earliest-joined member present (0.8 phones never host a 0.9 room).
    pub fn host(&self) -> Option<Key> {
        if let Some(d) = self.designated
            && self.is_present_native(&d)
        {
            return Some(d);
        }
        self.members
            .iter()
            .find(|m| m.present && m.via.is_none())
            .map(|m| m.key)
    }

    /// Present members, the host first, then in join order.
    pub fn present(&self) -> Vec<Key> {
        let host = self.host();
        let mut out: Vec<Key> = host.into_iter().collect();
        out.extend(
            self.members
                .iter()
                .filter(|m| m.present && Some(m.key) != host)
                .map(|m| m.key),
        );
        out
    }

    fn present_count(&self) -> usize {
        self.members.iter().filter(|m| m.present).count()
    }

    pub fn can_control(&self, who: &Key) -> bool {
        let host = self.host().unwrap_or([0; 32]);
        self.control.can_control(who, &host)
    }

    fn admit(&mut self, k: Key, via: Option<Key>) -> bool {
        let full = self.present_count() >= MAX_MEMBERS;
        match self.member_mut(&k) {
            Some(m) => {
                if m.via.is_none() && via.is_some() {
                    // A bridge can't speak for a member that joined on its own.
                    return false;
                }
                if m.present && m.via == via {
                    return false;
                }
                if !m.present && full {
                    return false;
                }
                m.present = true;
                m.left = false;
                m.via = via;
                true
            }
            None => {
                if full {
                    return false;
                }
                self.members.push(Member {
                    key: k,
                    present: true,
                    left: false,
                    via,
                });
                true
            }
        }
    }

    /// `k` is not here any more (`left`: on purpose); 0.8 phones it bridged go with it.
    fn depart(&mut self, k: Key, left: bool) -> bool {
        let Some(m) = self.member_mut(&k) else {
            return false;
        };
        if !m.present && (m.left || !left) {
            return false;
        }
        m.present = false;
        m.left |= left;
        for b in self.members.iter_mut().filter(|b| b.via == Some(k)) {
            b.present = false;
        }
        if left && self.designated == Some(k) {
            // Succession for good: the earliest-joined member still here.
            self.designated = self
                .members
                .iter()
                .find(|m| m.present && m.via.is_none())
                .map(|m| m.key);
        }
        true
    }

    fn command(&mut self, who: Key, cmd: &Command, ts: i64, id: &[u8; 32], exact: bool) -> bool {
        let Some(m) = self.member(&who) else {
            return false;
        };
        if m.left || (m.via.is_some() && !m.present) {
            return false;
        }
        let host = self.host().unwrap_or([0; 32]);
        if !self.control.permits(cmd, &self.state, &who, &host) {
            return false;
        }
        let controls = self.control.can_control(&who, &host);
        let moded = self.modes.take(cmd, &self.state);
        let keep_next = self.state.next_id;
        if let Command::Add { tracks, .. } = cmd {
            self.state.next_id = self.fresh_ids(id, tracks.len());
        }
        let changed = if exact {
            // `rev` stays put: a room's revision is the app layer's business.
            let rev = self.state.rev;
            let c = self.state.apply_as(cmd, who, ts, controls);
            self.state.rev = rev;
            c
        } else {
            self.state.apply_effect(cmd, who, ts, controls);
            true
        };
        if matches!(cmd, Command::Add { .. }) {
            self.state.next_id = self.state.next_id.max(keep_next);
        }
        changed || moded
    }

    /// The first of `n` consecutive free track ids, derived from the event id.
    fn fresh_ids(&self, id: &[u8; 32], n: usize) -> u32 {
        let used: HashSet<u32> = self.state.queue.iter().map(|t| t.id).collect();
        let n = n as u32;
        let mut b = [0u8; 4];
        b.copy_from_slice(&id[..4]);
        let mut base = u32::from_le_bytes(b) % (ID_SPACE - MAX_QUEUE as u32 - 1);
        for _ in 0..64 {
            if (base..base + n).all(|x| !used.contains(&x)) {
                return base;
            }
            base = (base + n + 1) % (ID_SPACE - MAX_QUEUE as u32 - 1);
        }
        // 64 collisions in a row can't happen with ≤ 5,000 tracks in 2^30 ids;
        // fall back to after the highest id, still the same on every phone.
        self.state.queue.iter().map(|t| t.id + 1).max().unwrap_or(0)
    }

    /// Applies one event (in order). True if it counted (with `exact`; else
    /// commands always say so).
    fn apply(&mut self, ev: &Event, id: &[u8; 32], rules: &Rules, exact: bool) -> bool {
        if self.ended {
            return false;
        }
        let took = self.apply_inner(ev, id, rules, exact);
        if self.opened {
            // Every event of an open room counts as activity, whether or not it changed it.
            self.last_ts = self.last_ts.max(ev.body.ts);
        }
        took
    }

    fn apply_inner(&mut self, ev: &Event, id: &[u8; 32], rules: &Rules, exact: bool) -> bool {
        let a = ev.body.author;
        let ts = ev.body.ts;
        match &ev.body.action {
            Action::Open {
                title,
                kind,
                control,
            } => {
                if self.opened || (rules.founder_open && a != rules.founder) {
                    return false;
                }
                self.opened = true;
                self.opener = Some(a);
                self.title = title.clone();
                self.kind = *kind;
                self.control = control.clone();
                self.designated = Some(a);
                self.members = vec![Member {
                    key: a,
                    present: true,
                    left: false,
                    via: None,
                }];
                self.state = JamState {
                    at_ms: ts,
                    ..JamState::default()
                };
                true
            }
            _ if !self.opened => false,
            Action::Seed { tracks, head } => {
                if self.opener != Some(a) {
                    return false;
                }
                for t in tracks {
                    if self.state.queue.len() < MAX_QUEUE_V2 && self.state.index_of(t.id).is_none()
                    {
                        self.state.queue.push(t.clone());
                        self.state.next_id = self.state.next_id.max(t.id + 1);
                    }
                }
                if let Some(h) = head
                    && h.current.is_none_or(|c| self.state.index_of(c).is_some())
                {
                    self.state.current = h.current;
                    self.state.playing = h.playing && h.current.is_some();
                    self.state.position_ms = h.position_ms;
                    self.state.at_ms = ts;
                }
                true
            }
            Action::Join { proof } => {
                (rules.viewer || *proof == join_proof(&rules.join_key, &a)) && self.admit(a, None)
            }
            Action::Leave => self.depart(a, true),
            Action::Gone { who } => {
                *who != a && self.is_present_native(&a) && self.depart(*who, false)
            }
            Action::Cmd(c) => self.command(a, c, ts, id, exact),
            Action::Control(c) => {
                if self.host() != Some(a) {
                    return false;
                }
                let mut c = c.clone();
                c.allowed.retain(|k| self.member(k).is_some());
                if c == self.control {
                    return false;
                }
                self.control = c;
                true
            }
            Action::MakeHost { to } => {
                if self.host() != Some(a) || *to == a || !self.is_present_native(to) {
                    return false;
                }
                self.designated = Some(*to);
                true
            }
            Action::End => {
                if self.host() != Some(a) {
                    return false;
                }
                self.ended = true;
                true
            }
            Action::Bridged { who, act } => {
                if *who == a || !self.is_present_native(&a) {
                    return false;
                }
                match act {
                    BridgedAct::Join => self.admit(*who, Some(a)),
                    BridgedAct::Leave => {
                        if self.member(who).is_some_and(|m| m.via == Some(a)) {
                            self.depart(*who, true)
                        } else {
                            false
                        }
                    }
                    BridgedAct::Cmd(c) => {
                        if self
                            .member(who)
                            .is_some_and(|m| m.via == Some(a) && m.present)
                        {
                            self.command(*who, c, ts, id, exact)
                        } else {
                            false
                        }
                    }
                }
            }
        }
    }
}

/// What [`RoomLog::insert`] did with an event.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Inserted {
    /// Had it already.
    Duplicate,
    /// New, and appended at the end of the order: `took` says whether it counted.
    Appended { took: bool },
    /// New, but ordered before events already applied: the room was worked out again.
    Reordered,
}

/// A room's events and what they come to. Phones holding the same events
/// hold the same [`RoomView`], whatever order the events arrived in.
#[derive(Clone, Debug)]
pub struct RoomLog {
    room: RoomId,
    founder: Key,
    join_key: [u8; 32],
    events: BTreeMap<OrderKey, Event>,
    short: HashMap<u64, OrderKey>,
    view: RoomView,
    founder_open: bool,
    max_lamport: u64,
    viewer: bool,
}

impl RoomLog {
    /// A read-only log for showing a room I can't join (a friend's personal
    /// Jam without "Friends can join"): signatures and roles are checked,
    /// joins are taken as they come. Never author events into it.
    pub fn viewer(room: RoomId, founder: Key) -> RoomLog {
        RoomLog {
            viewer: true,
            ..RoomLog::new(room, &[0; 16], founder)
        }
    }

    /// An empty log for `room`. `founder` is the room's opener as its invite
    /// or announcement says: its `Open` beats any other.
    pub fn new(room: RoomId, token: &Token, founder: Key) -> RoomLog {
        RoomLog {
            room,
            founder,
            join_key: join_key(&room, token),
            events: BTreeMap::new(),
            short: HashMap::new(),
            view: RoomView::default(),
            founder_open: false,
            max_lamport: 0,
            viewer: false,
        }
    }

    pub fn room(&self) -> RoomId {
        self.room
    }

    pub fn view(&self) -> &RoomView {
        &self.view
    }

    pub fn len(&self) -> usize {
        self.events.len()
    }

    pub fn is_empty(&self) -> bool {
        self.events.is_empty()
    }

    /// The lamport for my next event.
    pub fn next_lamport(&self) -> u64 {
        self.max_lamport.saturating_add(1)
    }

    pub fn join_key(&self) -> &[u8; 32] {
        &self.join_key
    }

    /// Events in order.
    pub fn events(&self) -> impl Iterator<Item = &Event> {
        self.events.values()
    }

    pub fn has(&self, short: u64) -> bool {
        self.short.contains_key(&short)
    }

    /// Short ids of every event held.
    pub fn short_ids(&self) -> Vec<u64> {
        self.short.keys().copied().collect()
    }

    /// Events held whose short id is not in `theirs`, in order.
    pub fn missing_from(&self, theirs: &HashSet<u64>) -> Vec<Event> {
        self.events
            .iter()
            .filter(|(k, _)| !theirs.contains(&short_id(&k.3)))
            .map(|(_, e)| e.clone())
            .collect()
    }

    fn rules(&self) -> Rules {
        Rules {
            join_key: self.join_key,
            founder: self.founder,
            founder_open: self.founder_open,
            viewer: self.viewer,
        }
    }

    fn refold(&mut self) {
        let rules = self.rules();
        let mut v = RoomView::default();
        for (k, e) in &self.events {
            v.apply(e, &k.3, &rules, false);
        }
        self.view = v;
    }

    /// Adds a verified-or-not event: checks the room and signature, drops
    /// duplicates, and works out the room again.
    pub fn insert(&mut self, ev: Event) -> Result<Inserted, ProtoError> {
        if ev.body.room != self.room {
            return Err(ProtoError::Invalid("event of another room".into()));
        }
        let id = ev.id();
        let s = short_id(&id);
        if self.short.contains_key(&s) {
            return Ok(Inserted::Duplicate);
        }
        ev.verify()?;
        if self.events.len() >= MAX_LOG_EVENTS {
            return Err(ProtoError::Invalid("the Jam's log is full".into()));
        }
        let key = (ev.body.lamport, ev.body.ts, ev.body.author, id);
        self.max_lamport = self.max_lamport.max(ev.body.lamport);
        let last = self.events.keys().next_back().copied();
        let founder_open_now = matches!(ev.body.action, Action::Open { .. })
            && ev.body.author == self.founder
            && !self.founder_open;
        self.short.insert(s, key);
        self.events.insert(key, ev);
        if founder_open_now {
            self.founder_open = true;
            self.refold();
            return Ok(Inserted::Reordered);
        }
        if last.is_none_or(|l| key > l) {
            let rules = self.rules();
            let Some(ev) = self.events.get(&key) else {
                return Ok(Inserted::Duplicate);
            };
            let mut v = std::mem::take(&mut self.view);
            let took = v.apply(ev, &id, &rules, true);
            self.view = v;
            Ok(Inserted::Appended { took })
        } else {
            self.refold();
            Ok(Inserted::Reordered)
        }
    }

    /// Signs and inserts my next event. The event, to send everywhere.
    pub fn author(&mut self, me: &Identity, ts: i64, action: Action) -> Result<Event, ProtoError> {
        if self.viewer {
            return Err(ProtoError::Invalid("a viewer does not take part".into()));
        }
        let ev = Event::sign(
            me,
            EventBody {
                room: self.room,
                author: me.public().0,
                lamport: self.next_lamport(),
                ts,
                action,
            },
        )?;
        self.insert(ev.clone())?;
        Ok(ev)
    }
}

// ------------------------------------------------------------------ chat

/// A line in the room's chat. Never stored and never relayed through feeds.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChatBody3 {
    pub room: RoomId,
    /// Who said it: the signer, or a 0.8 phone it bridges.
    pub from: Key,
    /// Who signed it.
    pub by: Key,
    /// Random, to tell lines apart.
    pub id: u64,
    pub ts: i64,
    pub text: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SignedChat {
    pub body: ChatBody3,
    pub sig: Signature,
}

impl SignedChat {
    pub fn sign(me: &Identity, body: ChatBody3) -> Result<SignedChat, ProtoError> {
        if body.by != me.public().0 {
            return Err(ProtoError::Invalid("chat signer".into()));
        }
        if !text_ok(&body.text, MAX_CHAT_CHARS) {
            return Err(ProtoError::Invalid("bad chat line".into()));
        }
        let bytes =
            postcard::to_allocvec(&body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        let sig = me.sign(&signing_input(CHAT_DOMAIN, &bytes));
        Ok(SignedChat { body, sig })
    }

    pub fn verify(&self) -> Result<(), ProtoError> {
        if !text_ok(&self.body.text, MAX_CHAT_CHARS) {
            return Err(ProtoError::Invalid("bad chat line".into()));
        }
        let bytes =
            postcard::to_allocvec(&self.body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        PublicKey(self.body.by).verify(&signing_input(CHAT_DOMAIN, &bytes), &self.sig)
    }
}

// ------------------------------------------------------------------ frames

/// Why a `hop/jam/3` hello was turned away.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Refusal3 {
    /// This phone is not in that room (it may still go on elsewhere).
    NoRoom,
    BadToken,
    Full,
    /// The room is over (its host ended it).
    Ended,
    /// #130: the room is private and the asker was neither in it nor invited
    /// while it is. A phone without private Jams can't decode it and takes it
    /// as no answer: it doesn't get in, and never takes the room for ended.
    Private,
}

/// `hop/jam/3` frames: `u32 BE length ‖ postcard(Frame3)`, each ≤ [`MAX_FRAME`],
/// canonical. One bi-stream per link; either side may send any frame after
/// the handshake. Variant order is part of the wire format.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Frame3 {
    /// Dialer → acceptor, first: I hold the token (`proof` for my key, which
    /// the connection authenticates) and these events.
    Hello {
        room: RoomId,
        proof: [u8; 32],
        have: Vec<u64>,
    },
    /// Acceptor → dialer: in. The events it holds and the recent chat.
    Hi {
        have: Vec<u64>,
        chat: Vec<SignedChat>,
    },
    Refused {
        reason: Refusal3,
    },
    /// Events the other side may not hold (each verified on receipt).
    Events(Vec<Event>),
    Chat(SignedChat),
    Ping {
        t_ms: i64,
    },
    /// `room_ms`: the answerer's room clock when it answered.
    Pong {
        t_ms: i64,
        room_ms: i64,
    },
    /// Closing this link (not leaving the room: that is an event).
    Bye,
}

impl Frame3 {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        match self {
            Frame3::Hello { have, .. } | Frame3::Hi { have, .. } if have.len() > MAX_LOG_EVENTS => {
                bad("too many ids")
            }
            Frame3::Hi { chat, .. } if chat.len() > MAX_CHAT_IN_HI => bad("too much chat"),
            Frame3::Events(evs) if evs.is_empty() => bad("no events"),
            _ => Ok(()),
        }
    }

    /// `u32 BE length ‖ postcard(frame)`.
    pub fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        self.validate()?;
        let body = postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if body.len() > MAX_FRAME {
            return Err(ProtoError::TooLarge);
        }
        let mut out = (body.len() as u32).to_be_bytes().to_vec();
        out.extend(body);
        Ok(out)
    }

    /// Decodes a frame body: canonical, within limits, no trailing bytes.
    /// Events and chat lines inside are checked by whoever applies them.
    pub fn decode(body: &[u8]) -> Result<Frame3, ProtoError> {
        if body.len() > MAX_FRAME {
            return Err(ProtoError::TooLarge);
        }
        let (f, rest): (Frame3, &[u8]) =
            postcard::take_from_bytes(body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !rest.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes".into()));
        }
        f.validate()?;
        let again = postcard::to_allocvec(&f).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if again != body {
            return Err(ProtoError::Encoding("non-canonical frame".into()));
        }
        Ok(f)
    }

    /// Splits `events` into `Events` frames that fit.
    pub fn events_frames(events: &[Event]) -> Vec<Frame3> {
        let mut out = Vec::new();
        let mut cur: Vec<Event> = Vec::new();
        let mut size = 16usize;
        for e in events {
            let n = e.encode().map(|b| b.len()).unwrap_or(MAX_EVENT_BYTES) + 4;
            if !cur.is_empty() && size + n > MAX_FRAME - 1024 {
                out.push(Frame3::Events(std::mem::take(&mut cur)));
                size = 16;
            }
            size += n;
            cur.push(e.clone());
        }
        if !cur.is_empty() {
            out.push(Frame3::Events(cur));
        }
        out
    }
}

// ------------------------------------------------------------------ feed relay

#[derive(Serialize, Deserialize)]
struct RelayPlain {
    events: Vec<Vec<u8>>,
}

fn cipher(key: &[u8; 32]) -> Result<ChaCha20Poly1305, ProtoError> {
    ChaCha20Poly1305::new_from_slice(key).map_err(|_| ProtoError::Crypto("key".into()))
}

fn nonce_from(bytes: &[u8]) -> Result<chacha20poly1305::Nonce, ProtoError> {
    chacha20poly1305::Nonce::try_from(bytes).map_err(|_| ProtoError::Crypto("nonce".into()))
}

fn relay_aad(tag: &[u8; 16]) -> Vec<u8> {
    let mut aad = RELAY_AAD.to_vec();
    aad.extend_from_slice(tag);
    aad
}

/// Packs events into as few relay plaintexts as fit (each ≤ [`MAX_RELAY_PLAIN`]).
pub fn relay_batches(events: &[Event]) -> Vec<Vec<Event>> {
    let mut out: Vec<Vec<Event>> = Vec::new();
    let mut cur: Vec<Event> = Vec::new();
    let mut size = 8usize;
    for e in events {
        let n = e.encode().map(|b| b.len()).unwrap_or(MAX_EVENT_BYTES) + 4;
        if !cur.is_empty() && size + n > MAX_RELAY_PLAIN {
            out.push(std::mem::take(&mut cur));
            size = 8;
        }
        size += n;
        cur.push(e.clone());
    }
    if !cur.is_empty() {
        out.push(cur);
    }
    out
}

/// `nonce[12] ‖ ChaCha20-Poly1305(key, nonce, postcard(encoded events), aad = "hop/jam-relay/1" ‖ tag)`.
pub fn seal_relay(key: &[u8; 32], tag: &[u8; 16], events: &[Event]) -> Result<Vec<u8>, ProtoError> {
    let plain = RelayPlain {
        events: events
            .iter()
            .map(|e| e.encode())
            .collect::<Result<_, _>>()?,
    };
    let plain = Zeroizing::new(
        postcard::to_allocvec(&plain).map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    if plain.len() > MAX_RELAY_PLAIN {
        return Err(ProtoError::TooLarge);
    }
    let mut nonce = [0u8; 12];
    random_bytes(&mut nonce);
    let ct = cipher(key)?
        .encrypt(
            &nonce_from(&nonce)?,
            Payload {
                msg: &plain,
                aad: &relay_aad(tag),
            },
        )
        .map_err(|_| ProtoError::Crypto("seal".into()))?;
    let mut out = nonce.to_vec();
    out.extend(ct);
    Ok(out)
}

/// Opens a relay record: the events in it that decode and verify. `None` if it
/// is not this room's.
pub fn open_relay(key: &[u8; 32], tag: &[u8; 16], sealed: &[u8]) -> Option<Vec<Event>> {
    if sealed.len() < 12 + 16 || sealed.len() > MAX_RELAY_PLAIN + 64 {
        return None;
    }
    let plain = cipher(key)
        .ok()?
        .decrypt(
            &nonce_from(&sealed[..12]).ok()?,
            Payload {
                msg: &sealed[12..],
                aad: &relay_aad(tag),
            },
        )
        .ok()?;
    let p: RelayPlain = postcard::from_bytes(&plain).ok()?;
    Some(
        p.events
            .iter()
            .filter_map(|b| Event::decode(b).ok())
            .collect(),
    )
}

// ------------------------------------------------------------------ personal Jam announcement

/// "I'm in a Jam" for my friends (#92), sealed to them.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct LiveBody {
    pub room: RoomId,
    /// The opener (the announcement's author).
    pub host: Key,
    pub title: String,
    pub started_ms: i64,
    /// Reads the room's relay records: what's playing and who is in.
    pub relay_key: [u8; 32],
    pub relay_tag: [u8; 16],
    /// Lets friends join; `None` when only invited people may.
    pub token: Option<Token>,
}

impl LiveBody {
    pub fn validate(&self) -> Result<(), ProtoError> {
        if !room_title_ok(&self.title) {
            return Err(ProtoError::Invalid("bad jam title".into()));
        }
        Ok(())
    }
}

const SLOT: usize = 48;

fn live_wrap_key(dh: &[u8; 32], eph_pub: &[u8; 32], party_x: &[u8; 32]) -> Zeroizing<[u8; 32]> {
    let mut salt = [0u8; 64];
    salt[..32].copy_from_slice(eph_pub);
    salt[32..].copy_from_slice(party_x);
    let hk = Hkdf::<Sha256>::new(Some(&salt), dh);
    let mut okm = Zeroizing::new([0u8; 32]);
    let _ = hk.expand(LIVE_WRAP_INFO, okm.as_mut());
    okm
}

/// Seals an announcement for `recipients` (at most [`MAX_LIVE_RECIPIENTS`]) and
/// me: the group-chat envelope layout (one wrapped key per reader, padded,
/// shuffled) with its own HKDF info, so it never opens as anything else.
///
/// ```text
/// envelope = 1 ‖ eph_pub(32) ‖ n(1) ‖ slot[48]·n ‖ nonce(12) ‖ ChaCha20-Poly1305(content_key, nonce, postcard(LiveBody), aad = header)
/// ```
pub fn seal_live(
    me: &Identity,
    recipients: &[PublicKey],
    body: &LiveBody,
) -> Result<Vec<u8>, ProtoError> {
    body.validate()?;
    if body.host != me.public().0 {
        return Err(ProtoError::Invalid("announcement host".into()));
    }
    let mut parties = vec![me.public()];
    for r in recipients {
        if !parties.contains(r) {
            parties.push(*r);
        }
    }
    if parties.len() > MAX_LIVE_RECIPIENTS + 1 {
        return Err(ProtoError::Invalid("too many recipients".into()));
    }
    let mut eph_bytes = Zeroizing::new([0u8; 32]);
    random_bytes(eph_bytes.as_mut());
    let eph = x25519_dalek::StaticSecret::from(*eph_bytes);
    let eph_pub = x25519_dalek::PublicKey::from(&eph).to_bytes();
    let mut content_key = Zeroizing::new([0u8; 32]);
    random_bytes(content_key.as_mut());
    let zero = nonce_from(&[0u8; 12])?;
    let mut slots: Vec<Vec<u8>> = Vec::with_capacity(32);
    for p in &parties {
        let px = x25519_public(p)?;
        let dh = eph.diffie_hellman(&px);
        if !dh.was_contributory() {
            return Err(ProtoError::Crypto("low-order key".into()));
        }
        let k = live_wrap_key(dh.as_bytes(), &eph_pub, px.as_bytes());
        slots.push(
            cipher(&k)?
                .encrypt(&zero, content_key.as_ref())
                .map_err(|_| ProtoError::Crypto("wrap".into()))?,
        );
    }
    let target = [2usize, 4, 8, 16, 32]
        .into_iter()
        .find(|b| *b >= slots.len())
        .unwrap_or(slots.len());
    while slots.len() < target {
        let mut dummy = vec![0u8; SLOT];
        random_bytes(&mut dummy);
        slots.push(dummy);
    }
    for i in (1..slots.len()).rev() {
        let mut r = [0u8; 4];
        random_bytes(&mut r);
        let j = (u32::from_le_bytes(r) as usize) % (i + 1);
        slots.swap(i, j);
    }
    let mut header = vec![LIVE_VERSION];
    header.extend_from_slice(&eph_pub);
    header.push(slots.len() as u8);
    for s in &slots {
        header.extend_from_slice(s);
    }
    let plain = Zeroizing::new(
        postcard::to_allocvec(body).map_err(|e| ProtoError::Encoding(e.to_string()))?,
    );
    let mut nonce = [0u8; 12];
    random_bytes(&mut nonce);
    let ct = cipher(&content_key)?
        .encrypt(
            &nonce_from(&nonce)?,
            Payload {
                msg: &plain,
                aad: &header,
            },
        )
        .map_err(|_| ProtoError::Crypto("seal".into()))?;
    let mut out = header;
    out.extend_from_slice(&nonce);
    out.extend(ct);
    Ok(out)
}

/// Opens an announcement found in `author`'s feed, if it was sealed for me
/// and its host is its author. Never panics.
pub fn open_live(me: &Identity, author: &PublicKey, envelope: &[u8]) -> Option<LiveBody> {
    if envelope.len() < 34 || envelope[0] != LIVE_VERSION {
        return None;
    }
    let n = envelope[33] as usize;
    if n == 0 || n > 32 {
        return None;
    }
    let header_len = 34 + n * SLOT;
    if envelope.len() < header_len + 12 + 16 {
        return None;
    }
    let eph_pub: [u8; 32] = envelope[1..33].try_into().ok()?;
    let my_x = me.x25519_secret();
    let my_x_pub = x25519_dalek::PublicKey::from(&my_x);
    let dh = my_x.diffie_hellman(&x25519_dalek::PublicKey::from(eph_pub));
    if !dh.was_contributory() {
        return None;
    }
    let k = live_wrap_key(dh.as_bytes(), &eph_pub, my_x_pub.as_bytes());
    let wrap = cipher(&k).ok()?;
    let zero = nonce_from(&[0u8; 12]).ok()?;
    let ck = (0..n).find_map(|i| {
        let s = 34 + i * SLOT;
        wrap.decrypt(&zero, &envelope[s..s + SLOT]).ok()
    })?;
    let ck: Zeroizing<[u8; 32]> = Zeroizing::new(ck.as_slice().try_into().ok()?);
    let plain = cipher(&ck)
        .ok()?
        .decrypt(
            &nonce_from(&envelope[header_len..header_len + 12]).ok()?,
            Payload {
                msg: &envelope[header_len + 12..],
                aad: &envelope[..header_len],
            },
        )
        .ok()?;
    let body: LiveBody = postcard::from_bytes(&plain).ok()?;
    (body.host == author.0 && body.validate().is_ok()).then_some(body)
}

#[cfg(test)]
mod tests;
