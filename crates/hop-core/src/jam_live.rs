//! jam (#92): personal Jams. A Jam that isn't tied to a chat: my friends see
//! I'm in one (what's playing, who's in) and, if I let them, join it.
//!
//! Starting one posts `Content::JamLive` to my feed: a [`LiveBody`] sealed
//! to my friends (up to 31 per record, as many records as it takes), carrying
//! the room, its relay key and tag, and with "Friends can join" the token. A
//! friend's phone opens it, reads the room's relay records (`JamRelay`, sealed
//! with that key) from the host's and our friends' feeds, and folds them like
//! a member does: that's the "in a Jam · Song" line. It is over when the room
//! has ended, or nothing happened in it for [`QUIET_MS`]. Only friends can
//! read the announcement, so only friends can join: membership is "friends of
//! the host".
//!
//! While I'm in my own room I post the announcement again every
//! [`REANNOUNCE_MS`], so a Jam that is just quiet (paused, one long video,
//! nobody's picked a song yet) doesn't drop off my friends' screens: the
//! newest announcement's time counts as activity.
//!
//! Rooms are hostless, so a Jam goes on after its opener leaves. Then whoever
//! hosts it now says "still here" every [`REANNOUNCE_MS`] instead (a `Join`
//! while present: an event that changes nothing, carried by their feed like
//! any other), and the room's own log says when it is over: ended, or nobody
//! left in it. My own Jam is listed too (its `host` is me), so I can go back
//! into one I left.

use std::collections::HashSet;

use hop_proto::jam::{self, JamInvite, RoomId, Token};
use hop_proto::jam_room::{self, Event, LiveBody, MAX_LIVE_RECIPIENTS, RoomKind, RoomLog};
use hop_proto::keys::random_bytes;
use hop_proto::{Content, ContentKind, PublicKey};

use crate::jam::{Current, JamTrackView, JamView, clip, net_err};
use crate::node::{HopNode, lock};
use crate::types::HopError;
use crate::types::ProfileView;
use crate::views::{Ctx, hex};

fn parse_feed(s: &str) -> Result<PublicKey, HopError> {
    PublicKey::parse(s.trim()).map_err(|_| HopError::invalid(format!("not a feed id: {s}")))
}

/// Announcements older than this are not read.
const LIVE_HORIZON_MS: i64 = 12 * 60 * 60 * 1000;
/// A room with nothing happening this long is not shown as live.
pub(crate) const QUIET_MS: i64 = 20 * 60 * 1000;
/// While I'm in my personal Jam, my friends are told again this often
/// (well inside [`QUIET_MS`], so one missed turn doesn't hide it).
pub(crate) const REANNOUNCE_MS: i64 = 8 * 60 * 1000;
/// Announcements read per friend (the newest that opens wins).
const LIVE_READ: u32 = 6;
/// Relay records read per author for a friend's room.
const RELAY_READ: u32 = 300;

/// A friend's personal Jam, as my phone sees it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FriendJamView {
    /// Hex room id.
    pub room: String,
    pub host: ProfileView,
    pub title: String,
    /// What's playing (None before the first song).
    pub track: Option<JamTrackView>,
    pub playing: bool,
    /// Who's in, the host first.
    pub listeners: Vec<ProfileView>,
    /// The host lets friends join ("Friends can join").
    pub can_join: bool,
    /// I'm in it.
    pub joined: bool,
    pub started_ms: i64,
    /// When something last happened in it.
    pub active_ms: i64,
}

/// A friend's announcement that opened, and the room it comes to.
struct Live {
    body: LiveBody,
    log: RoomLog,
    /// When the newest announcement of this room was posted (its record's time).
    announced_ms: i64,
}

impl HopNode {
    /// Posts the announcement of my room to my friends (sealed, in batches;
    /// every batch opens for me too). With no friends yet it is sealed to me
    /// alone, so my own Jam is still listed on my phone.
    fn announce_live(&self, body: &LiveBody) -> Result<(), HopError> {
        let friends = self.my_friends()?;
        if friends.is_empty() {
            let sealed = jam_room::seal_live(&self.inner.identity, &[], body)?;
            self.publish_raw(Content::JamLive { sealed })?;
            return Ok(());
        }
        for chunk in friends.chunks(MAX_LIVE_RECIPIENTS) {
            let sealed = jam_room::seal_live(&self.inner.identity, chunk, body)?;
            self.publish_raw(Content::JamLive { sealed })?;
        }
        Ok(())
    }

    /// The events of a room sealed with `key` and `tag` that `authors` posted (newest day).
    pub(crate) fn relay_events_with(
        &self,
        key: &[u8; 32],
        tag: &[u8; 16],
        authors: &[PublicKey],
        limit: u32,
    ) -> Vec<Event> {
        let since = hop_proto::now_ms() - crate::jam::RELAY_HORIZON_MS;
        let store = self.store();
        let mut seen = HashSet::new();
        let mut out = Vec::new();
        for a in authors {
            if !seen.insert(*a) {
                continue;
            }
            for m in store
                .messages_of_kind(a, ContentKind::JamRelay, since, limit)
                .unwrap_or_default()
            {
                if let Content::JamRelay { tag: t, sealed } = m.content
                    && t == *tag
                    && let Some(evs) = jam_room::open_relay(key, tag, &sealed)
                {
                    out.extend(evs);
                }
            }
        }
        out
    }

    /// `friend`'s newest announcement that opens for me, with its room folded
    /// from the relay records here.
    fn live_of(&self, friend: &PublicKey, friends: &[PublicKey]) -> Option<Live> {
        let since = hop_proto::now_ms() - LIVE_HORIZON_MS;
        let (body, announced_ms) = self
            .store()
            .messages_of_kind(friend, ContentKind::JamLive, since, LIVE_READ)
            .ok()?
            .into_iter()
            .find_map(|m| match m.content {
                Content::JamLive { sealed } => {
                    jam_room::open_live(&self.inner.identity, friend, &sealed).map(|b| (b, m.ts))
                }
                _ => None,
            })?;
        let mut log = match &body.token {
            Some(t) => RoomLog::new(body.room, t, body.host),
            None => RoomLog::viewer(body.room, body.host),
        };
        let mut authors = vec![*friend, self.inner.me];
        authors.extend_from_slice(friends);
        for e in self.relay_events_with(&body.relay_key, &body.relay_tag, &authors, RELAY_READ) {
            let _ = log.insert(e);
        }
        Some(Live {
            body,
            log,
            announced_ms,
        })
    }

    /// #130: a private room is off the list for people who haven't been in it.
    fn hidden(live: &Live, me: &PublicKey) -> bool {
        let v = live.log.view();
        v.modes.private && !v.has_been_in(&me.0)
    }

    /// When something last happened in `live`: an event in the room, or its
    /// host saying again that it's on.
    fn active_ms(live: &Live) -> i64 {
        live.log
            .view()
            .last_ts
            .max(live.body.started_ms)
            .max(live.announced_ms)
    }

    /// [`QUIET_MS`] and [`REANNOUNCE_MS`], or what the tests set.
    pub(crate) fn live_times(&self) -> (i64, i64) {
        match self.inner.opts.jam_live_times {
            Some((quiet, again)) => (quiet.as_millis() as i64, again.as_millis() as i64),
            None => (QUIET_MS, REANNOUNCE_MS),
        }
    }

    /// Is `live` still going, as far as this phone can tell? Not when it
    /// ended, when everyone in it has left (once its log is here: an
    /// announcement can arrive before the room's first events), or when
    /// nothing happened in it for the quiet window. Nor when the only one
    /// it says is in is me, though I'm not (my phone dropped out of it
    /// without a word: closed, killed, restarted): nobody holds it.
    fn is_live(&self, live: &Live, now: i64) -> bool {
        let quiet = self.live_times().0;
        let v = live.log.view();
        let present = v.present();
        let me = self.inner.me.0;
        let only_me_gone = !present.is_empty()
            && present.iter().all(|k| *k == me)
            && lock(&self.inner.jam).current.as_ref().map(|c| c.room) != Some(live.body.room);
        !v.ended
            && !(v.opened && (present.is_empty() || only_me_gone))
            && now.saturating_sub(Self::active_ms(live)) < quiet
    }

    /// While I'm in the Jam `room`, every [`REANNOUNCE_MS`]: with `body` (I
    /// opened the personal Jam and announced it) I tell my friends again that
    /// it's on; otherwise I say "still here" in the room: in a personal Jam
    /// while I host it, so it doesn't drop off after its opener left; in a
    /// chat Jam always, so its invite cards don't go quiet while I'm in it.
    pub(crate) fn keep_announcing(&self, room: RoomId, body: Option<LiveBody>) {
        let every = std::time::Duration::from_millis(self.live_times().1.max(1) as u64);
        let weak = std::sync::Arc::downgrade(&self.inner);
        let beat = {
            let mut jam = lock(&self.inner.jam);
            jam.beat += 1;
            jam.announcing = Some((room, body.clone()));
            jam.beat
        };
        self.inner.handle.spawn(async move {
            loop {
                tokio::time::sleep(every).await;
                let Some(inner) = weak.upgrade() else {
                    return;
                };
                let node = HopNode { inner };
                // A newer loop took over (a network restart started one again).
                if lock(&node.inner.jam).beat != beat {
                    return;
                }
                let mine = lock(&node.inner.jam).current.as_ref().map(|c| c.room);
                let snap = node
                    .with_net(|n| n.jam_snapshot())
                    .flatten()
                    .filter(|s| s.room == room);
                let Some(snap) = snap else {
                    return;
                };
                if mine != Some(room) {
                    return;
                }
                let Some(b) = body.clone() else {
                    // A chat Jam: everyone in it says so, so its invite cards stay
                    // live while anyone is (see `HopNode::chat_jam_quiet`).
                    let chat = lock(&node.inner.jam)
                        .current
                        .as_ref()
                        .is_some_and(|c| c.chat.is_some());
                    if snap.am_host || chat {
                        node.with_net(|n| n.jam_touch());
                    }
                    continue;
                };
                let n = HopNode {
                    inner: node.inner.clone(),
                };
                drop(node);
                // Sealing and posting block: off the runtime's worker.
                let _ = tokio::task::spawn_blocking(move || {
                    if let Err(e) = n.announce_live(&b) {
                        tracing::debug!("jam: could not tell friends again: {e}");
                    }
                })
                .await;
            }
        });
    }

    fn friend_jam_view(
        &self,
        ctx: &Ctx,
        live: &Live,
        joined: bool,
    ) -> Result<FriendJamView, HopError> {
        let v = live.log.view();
        let s = &v.state;
        let track = match s.current.and_then(|c| s.queue.iter().find(|t| t.id == c)) {
            Some(t) => Some(JamTrackView {
                id: t.id,
                video_id: t.video.clone(),
                title: t.title.clone(),
                artist: t.artist.clone(),
                duration_ms: t.duration_ms,
                added_by: ctx.profile(&PublicKey(t.added_by))?,
            }),
            None => None,
        };
        let mut listeners = Vec::new();
        for k in v.present() {
            listeners.push(ctx.profile(&PublicKey(k))?);
        }
        Ok(FriendJamView {
            room: hex(&live.body.room),
            host: ctx.profile(&PublicKey(live.body.host))?,
            title: live.body.title.clone(),
            track,
            playing: s.playing,
            listeners,
            can_join: live.body.token.is_some(),
            joined,
            started_ms: live.body.started_ms,
            active_ms: Self::active_ms(live),
        })
    }
}

#[uniffi::export]
impl HopNode {
    /// Starts a personal Jam (#92): not tied to a chat. With `show_to_friends`
    /// my friends see it (sealed to them); with `friends_can_join` any of them
    /// can join, otherwise they only see it.
    pub fn jam_start_personal(
        &self,
        title: String,
        friends_can_join: bool,
        show_to_friends: bool,
    ) -> Result<JamView, HopError> {
        let title = clip(&title, jam::MAX_ROOM_TITLE_CHARS);
        let title = if title.is_empty() {
            "Jam".to_string()
        } else {
            title
        };
        if self.with_net(|n| n.jam_snapshot()).flatten().is_some() {
            return Err(HopError::invalid("you are already in a Jam"));
        }
        let mut room: RoomId = [0u8; 16];
        let mut token: Token = [0u8; 16];
        random_bytes(&mut room);
        random_bytes(&mut token);
        let invite = JamInvite {
            room,
            host: self.inner.me.0,
            title: title.clone(),
            token,
        };
        invite.validate()?;
        self.remember_opened(room, token);
        {
            let mut jam = lock(&self.inner.jam);
            jam.remember_relay(room, &token);
            jam.current = Some(Current {
                room,
                chat: None,
                invite,
            });
        }
        let kind = RoomKind::Personal { friends_can_join };
        if let Err(e) = self
            .with_net(|n| n.jam_open(room, token, title.clone(), kind))
            .ok_or_else(|| HopError::Network {
                msg: "not started".into(),
            })
            .and_then(|r| r.map_err(net_err))
        {
            lock(&self.inner.jam).current = None;
            return Err(e);
        }
        if show_to_friends {
            let (relay_key, relay_tag) = jam_room::relay_keys(&room, &token);
            let body = LiveBody {
                room,
                host: self.inner.me.0,
                title,
                started_ms: hop_proto::now_ms(),
                relay_key,
                relay_tag,
                token: friends_can_join.then_some(token),
            };
            if let Err(e) = self.announce_live(&body) {
                tracing::debug!("jam: could not tell friends: {e}");
            }
            self.keep_announcing(room, Some(body));
        }
        self.current_view()?
            .ok_or_else(|| HopError::invalid("the Jam closed"))
    }

    /// My friends' personal Jams going on now, and mine (its host is me:
    /// listed while it goes on, also after I left it), most recently active
    /// first.
    pub fn friends_jams(&self) -> Result<Vec<FriendJamView>, HopError> {
        let friends = self.my_friends()?;
        let now = hop_proto::now_ms();
        let me = self.inner.me;
        let mine = lock(&self.inner.jam).current.as_ref().map(|c| c.room);
        let opened = self.opened_tokens();
        // Read first: the store is locked while the views are made.
        let lives: Vec<Live> = std::iter::once(&me)
            .chain(friends.iter().filter(|f| **f != me))
            .filter_map(|f| self.live_of(f, &friends))
            .filter(|l| self.is_live(l, now) && !Self::hidden(l, &me))
            .map(|mut l| {
                // My own: I can go back in with the token I opened it with.
                if l.body.host == me.0 && l.body.token.is_none() {
                    l.body.token = opened.get(&l.body.room).copied();
                }
                l
            })
            .collect();
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut out = Vec::new();
        for live in &lives {
            out.push(self.friend_jam_view(&ctx, live, mine == Some(live.body.room))?);
        }
        out.sort_by(|a, b| b.active_ms.cmp(&a.active_ms).then(a.room.cmp(&b.room)));
        Ok(out)
    }

    /// Joins `host_feed`'s personal Jam (it must let friends join), or goes
    /// back into my own (`host_feed` is me) while others are still in it.
    /// Blocks while someone in it is found: up to ~30 s.
    pub fn jam_join_friend(&self, host_feed: String) -> Result<JamView, HopError> {
        let host = parse_feed(&host_feed)?;
        let friends = self.my_friends()?;
        let own = host == self.inner.me;
        if !own && !friends.contains(&host) {
            return Err(HopError::invalid("only their friends can join their Jams"));
        }
        let live = self
            .live_of(&host, &friends)
            .filter(|l| self.is_live(l, hop_proto::now_ms()))
            .ok_or_else(|| HopError::invalid("this Jam has ended"))?;
        if Self::hidden(&live, &self.inner.me) {
            return Err(HopError::invalid(hop_net::jam::JAM_PRIVATE));
        }
        let token = live
            .body
            .token
            .or_else(|| {
                own.then(|| self.opened_tokens().get(&live.body.room).copied())
                    .flatten()
            })
            .ok_or_else(|| HopError::invalid("they haven't let friends join this Jam"))?;
        let room = live.body.room;
        if let Some(snap) = self.with_net(|n| n.jam_snapshot()).flatten() {
            if snap.room == room {
                return self
                    .jam_current()?
                    .ok_or_else(|| HopError::invalid("the Jam closed"));
            }
            return Err(HopError::invalid("leave your Jam first"));
        }
        let relay: Vec<Event> = live.log.events().cloned().collect();
        // Whoever is in, the host first: any of them lets me in. When the host
        // is me, the network knows I don't hold the room and asks the others.
        let mut candidates = vec![host];
        for k in live.log.view().present() {
            if k != host.0 && k != self.inner.me.0 {
                candidates.push(PublicKey(k));
            }
        }
        let invite = JamInvite {
            room,
            host: host.0,
            title: live.body.title.clone(),
            token,
        };
        let join = self
            .with_net(|n| n.jam_join_room(room, token, host, candidates, relay))
            .ok_or_else(|| HopError::Network {
                msg: "not started".into(),
            })?;
        {
            let mut jam = lock(&self.inner.jam);
            jam.remember_relay(room, &token);
            jam.current = Some(Current {
                room,
                chat: None,
                invite,
            });
        }
        if let Err(e) = self.block_on(join) {
            lock(&self.inner.jam).current = None;
            return Err(net_err(e));
        }
        // Back in my own: tell friends again it's on (as when I started it).
        self.keep_announcing(room, own.then(|| live.body.clone()));
        self.current_view()?
            .ok_or_else(|| HopError::invalid("the Jam closed"))
    }
}
