//! 0.6 friends and nudges.
//!
//! A friend is a mutual follow: no new message type. Following someone who
//! does not follow me is a pending friend request; someone who follows me
//! and whom I do not follow has sent me one. Pubs are never friends.
//!
//! A nudge is a [`ChatBody::Nudge`] in the private chat with a friend, at
//! most once an hour per person.

use std::collections::HashSet;

use hop_proto::chat::ChatBody;
use hop_proto::{PublicKey, now_ms};
use hop_store::{ChatKey, Store};

use crate::node::HopNode;
use crate::types::{HopError, NotificationKind, PostView, ProfileView};
use crate::views::Ctx;

/// One nudge per friend per hour.
pub const NUDGE_EVERY_MS: i64 = 60 * 60 * 1000;

/// The Follow notification from `actor` at `ts` reads as "accepted your
/// friend request" when I had followed them before they followed me.
pub(crate) fn follow_kind(store: &Store, actor: &PublicKey, ts: i64) -> NotificationKind {
    match store.follow_ts(&store.me(), actor) {
        // Strictly earlier: two follows in the same millisecond read as a request.
        Ok(Some(mine)) if mine < ts => NotificationKind::FriendAccepted,
        _ => NotificationKind::Follow,
    }
}

fn parse_feed(s: &str) -> Result<PublicKey, HopError> {
    PublicKey::parse(s.trim()).map_err(|_| HopError::invalid(format!("not a feed id: {s}")))
}

impl HopNode {
    /// Pubs (marked or configured): never friends, never requests.
    fn pub_feeds(&self) -> Result<HashSet<PublicKey>, HopError> {
        let store = self.store();
        let mut out = store.pub_marked_feeds()?;
        out.extend(store.pubs()?.into_iter().map(|(p, _)| p));
        Ok(out)
    }

    /// My friends' keys (mutual follows), without blocked feeds and pubs.
    pub(crate) fn my_friends(&self) -> Result<Vec<PublicKey>, HopError> {
        let pubs = self.pub_feeds()?;
        let store = self.store();
        let blocked = store.blocked_by_me()?;
        Ok(store
            .friends_of(&self.inner.me)?
            .into_iter()
            .filter(|p| !blocked.contains(p) && !pubs.contains(p))
            .collect())
    }

    /// `feed`'s friends when this phone can know them: mine, or those of
    /// someone I follow (their follows are all within my 2 hops, so both
    /// directions of each edge are here). `None` otherwise.
    fn friends_keys(&self, pk: &PublicKey) -> Result<Option<Vec<PublicKey>>, HopError> {
        if *pk == self.inner.me {
            return self.my_friends().map(Some);
        }
        let pubs = self.pub_feeds()?;
        let store = self.store();
        if store.hops()?.get(pk) != Some(1) || pubs.contains(pk) {
            return Ok(None);
        }
        let blocked = store.blocked_by_me()?;
        Ok(Some(
            store
                .friends_of(pk)?
                .into_iter()
                .filter(|p| !blocked.contains(p) && !pubs.contains(p))
                .collect(),
        ))
    }

    fn profiles_newest_first(
        &self,
        list: Vec<(Option<i64>, PublicKey)>,
    ) -> Result<Vec<ProfileView>, HopError> {
        let mut list = list;
        list.sort_by(|a, b| b.0.cmp(&a.0).then(a.1.cmp(&b.1)));
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        list.iter().map(|(_, p)| ctx.profile(p)).collect()
    }
}

#[uniffi::export]
impl HopNode {
    /// `feed`'s friends (mutual follows), most recent first for mine. Empty
    /// when this phone cannot know them (see `friends_count`).
    pub fn friends(&self, feed: String) -> Result<Vec<ProfileView>, HopError> {
        let pk = parse_feed(&feed)?;
        let Some(keys) = self.friends_keys(&pk)? else {
            return Ok(Vec::new());
        };
        let list = {
            let store = self.store();
            keys.into_iter()
                .map(|p| (store.follow_ts(&pk, &p).ok().flatten(), p))
                .collect()
        };
        self.profiles_newest_first(list)
    }

    /// How many friends `feed` has: known for me and for people I follow,
    /// `None` for anyone else.
    pub fn friends_count(&self, feed: String) -> Result<Option<u32>, HopError> {
        let pk = parse_feed(&feed)?;
        Ok(self.friends_keys(&pk)?.map(|k| k.len() as u32))
    }

    /// People who follow me and whom I do not follow (friend requests to
    /// me), newest first. Pubs and blocked feeds are left out.
    pub fn friend_requests(&self) -> Result<Vec<ProfileView>, HopError> {
        let pubs = self.pub_feeds()?;
        let list = {
            let store = self.store();
            let me = self.inner.me;
            let blocked = store.blocked_by_me()?;
            let mine: HashSet<PublicKey> = store.follows_of(&me)?.into_iter().collect();
            store
                .followers_of(&me)?
                .into_iter()
                .filter(|p| {
                    *p != me && !mine.contains(p) && !blocked.contains(p) && !pubs.contains(p)
                })
                .map(|p| (store.follow_ts(&p, &me).ok().flatten(), p))
                .collect()
        };
        self.profiles_newest_first(list)
    }

    /// People I follow who do not follow me back (my pending requests),
    /// newest first.
    pub fn friend_requests_sent(&self) -> Result<Vec<ProfileView>, HopError> {
        let pubs = self.pub_feeds()?;
        let list = {
            let store = self.store();
            let me = self.inner.me;
            let theirs: HashSet<PublicKey> = store.followers_of(&me)?.into_iter().collect();
            store
                .follows_of(&me)?
                .into_iter()
                .filter(|p| *p != me && !theirs.contains(p) && !pubs.contains(p))
                .map(|p| (store.follow_ts(&me, &p).ok().flatten(), p))
                .collect()
        };
        self.profiles_newest_first(list)
    }

    /// Posts and reposts by me and my friends, newest first (Home → Friends).
    // Friends here includes the people I have asked: I chose to follow them
    // and their feed is on this phone, so their posts show while the request
    // waits (often for their phone to come online). People who asked me, pubs
    // and blocked feeds are left out. (The doc line above is kept as it was:
    // uniffi checksums include it, so changing it would break a native
    // library built from a branch without this change.)
    pub fn friends_timeline(
        &self,
        limit: u32,
        before_ts: Option<i64>,
    ) -> Result<Vec<PostView>, HopError> {
        let me = self.inner.me;
        let pubs = self.pub_feeds()?;
        let mut authors = vec![me];
        {
            let store = self.store();
            let blocked = store.blocked_by_me()?;
            authors.extend(
                store
                    .follows_of(&me)?
                    .into_iter()
                    .filter(|p| *p != me && !blocked.contains(p) && !pubs.contains(p)),
            );
        }
        let mut store = self.store();
        let items = store.timeline(&authors, true, limit, before_ts)?;
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut out = Vec::with_capacity(items.len());
        for it in items {
            if let Some(row) = store.post(&it.post)?
                && ctx.visible(&row)
            {
                let mut view = ctx.post(&row, it.reposted_by.as_ref().map(|r| (r, it.sort_ts)))?;
                view.sort_ts = it.sort_ts;
                out.push(view);
            }
        }
        Ok(out)
    }

    /// Nudges a friend: a nudge in our private chat. Friends only, once an
    /// hour per friend, or as a reply in a nudge war (see `nudge_with`).
    /// Returns the time it was sent (Unix ms).
    pub fn nudge(&self, feed: String) -> Result<i64, HopError> {
        Ok(self.nudge_message(&feed, now_ms())?.0)
    }

    /// When I last nudged `feed` (Unix ms), if ever.
    pub fn last_nudge_sent(&self, feed: String) -> Result<Option<i64>, HopError> {
        let pk = parse_feed(&feed)?;
        Ok(self.store().last_nudge(&pk, &self.inner.me)?)
    }

    /// Shortest time between two nudges to one friend, in milliseconds.
    pub fn nudge_interval_ms(&self) -> i64 {
        NUDGE_EVERY_MS
    }

    /// chat lane (#99): the newest `limit` nudges in my private chat with `feed`, oldest first.
    /// Unlike `chat_messages` it marks nothing read, so the nudge pop-up, the notification and
    /// the profile's wait can work from the same nudges the chat shows.
    pub fn nudges_with(&self, feed: String, limit: u32) -> Result<Vec<NudgeView>, HopError> {
        let pk = parse_feed(&feed)?;
        let me = self.inner.me;
        let mut out: Vec<NudgeView> = self
            .store()
            .chat_timeline(&ChatKey::Direct(pk))?
            .into_iter()
            .filter(|i| i.nudge && !i.removed)
            .map(|i| {
                let record = i.apps.iter().find(|a| a.author == i.author);
                NudgeView {
                    from_me: i.author == me,
                    ts: i.ts,
                    record_kind: record.map(|a| a.kind),
                    record_data: record.map(|a| a.data.clone()).unwrap_or_default(),
                }
            })
            .collect();
        out.sort_by_key(|n| n.ts);
        Ok(out.split_off(out.len().saturating_sub(limit as usize)))
    }
}

/// chat lane (#99): one nudge in a private chat.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NudgeView {
    pub from_me: bool,
    /// When its author sent it (their clock, Unix ms).
    pub ts: i64,
    /// Its author's first record on it, if any: the app keeps the nudge's kind there.
    pub record_kind: Option<u8>,
    pub record_data: Vec<u8>,
}

pub(crate) fn parse_feed_id(s: &str) -> Result<PublicKey, HopError> {
    parse_feed(s)
}

impl HopNode {
    /// Sends a nudge to a friend if the rules allow it (hourly, or a reply in a nudge war; see
    /// `chat_apps::nudge_allowed`). Returns when it was sent and its id.
    pub(crate) fn nudge_message(
        &self,
        feed: &str,
        now: i64,
    ) -> Result<(i64, hop_proto::MsgId), HopError> {
        let pk = parse_feed(feed)?;
        if pk == self.inner.me {
            return Err(HopError::invalid("you cannot nudge yourself"));
        }
        if !self.my_friends()?.contains(&pk) {
            return Err(HopError::invalid("you can only nudge friends"));
        }
        let (mine, theirs) = {
            let store = self.store();
            (
                store.last_nudge(&pk, &self.inner.me)?,
                store.last_nudge(&pk, &pk)?,
            )
        };
        crate::chat_apps::nudge_allowed(now, mine, theirs, NUDGE_EVERY_MS)
            .map_err(HopError::invalid)?;
        let msg = self.send_chat_body(&ChatKey::Direct(pk), ChatBody::Nudge)?;
        Ok((msg.ts, msg.id))
    }
}
