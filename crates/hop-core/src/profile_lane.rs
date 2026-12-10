//! profile: link lists (#106), friend keys and birthdays (#101).
//!
//! The records live in `hop_proto::profile_ext` (extension variants 50 to
//! 59); this is their `HopNode` API.
//!
//! Friend keys (`hop_proto::friend_keys`): what only my friends may read is
//! sealed under my current epoch key, which my friends hold.
//! - Before sealing anything new: if anyone who holds my current epoch is no
//!   longer my friend (unfollowed, unfollowed me, blocked), a new epoch starts
//!   and goes to my current friends only.
//! - Whenever my friends change (and on start): every friend who lacks one of
//!   my epochs is granted it, so new friends can read older records too.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::Mutex;

use hop_proto::friend_keys::{
    self, Birthday, BirthdayPlain, EpochKey, FriendKeyGrant, MAX_GRANT_KEYS, MAX_GRANT_RECIPIENTS,
};
use hop_proto::profile_ext::{self, ProfileLink};
use hop_proto::{Content, ContentKind, PublicKey};

use crate::node::{HopNode, lock};
use crate::types::{HopError, HopEvent};

/// One key pass at a time (two would grant the same keys twice).
static FRIEND_KEYS: Mutex<()> = Mutex::new(());

/// Kinds after which my friends may have changed.
pub(crate) fn affects_friends(kind: ContentKind) -> bool {
    matches!(
        kind,
        ContentKind::Follow | ContentKind::Unfollow | ContentKind::Block | ContentKind::Unblock
    )
}

/// A day of the year (#101): never the year.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct BirthdayView {
    pub day: u8,
    pub month: u8,
}

/// A friend's birthday, for reminders.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FriendBirthdayView {
    pub feed: String,
    pub day: u8,
    pub month: u8,
}

impl HopNode {
    /// Publishes `keys` to `to` (and me), in as many grants as the limits
    /// need. With nobody else to tell, one grant for me alone records them.
    fn publish_grants(&self, to: &[PublicKey], keys: &[EpochKey]) -> Result<(), HopError> {
        let me = self.inner.me;
        let groups: Vec<&[PublicKey]> = if to.is_empty() {
            vec![&[]]
        } else {
            to.chunks(MAX_GRANT_RECIPIENTS).collect()
        };
        for people in groups {
            for ks in keys.chunks(MAX_GRANT_KEYS) {
                let grant = FriendKeyGrant {
                    from: me,
                    to: people.to_vec(),
                    keys: ks.to_vec(),
                };
                let envelope = friend_keys::seal_grant(&self.inner.identity, &grant)?;
                self.publish(Content::FriendKeys { envelope })?;
            }
        }
        Ok(())
    }

    /// Grants every friend the epochs they don't hold yet. Call with
    /// `FRIEND_KEYS` held.
    fn grant_missing(&self, friends: &[PublicKey]) -> Result<(), HopError> {
        let (epochs, holders) = {
            let store = self.store();
            let epochs = store.my_friend_epochs()?;
            let mut holders = HashMap::new();
            for (e, _) in &epochs {
                holders.insert(*e, store.friend_key_holders(*e)?);
            }
            (epochs, holders)
        };
        if epochs.is_empty() {
            return Ok(());
        }
        // People who lack the same epochs share grants.
        let mut need: BTreeMap<Vec<u32>, Vec<PublicKey>> = BTreeMap::new();
        let mut sorted = friends.to_vec();
        sorted.sort();
        for f in sorted {
            let missing: Vec<u32> = epochs
                .iter()
                .filter(|(e, _)| !holders.get(e).is_some_and(|h| h.contains(&f)))
                .map(|(e, _)| *e)
                .collect();
            if !missing.is_empty() {
                need.entry(missing).or_default().push(f);
            }
        }
        for (missing, people) in need {
            let keys: Vec<EpochKey> = epochs
                .iter()
                .filter(|(e, _)| missing.contains(e))
                .map(|(epoch, key)| EpochKey {
                    epoch: *epoch,
                    key: *key,
                })
                .collect();
            self.publish_grants(&people, &keys)?;
        }
        Ok(())
    }

    /// The epoch (and key) to seal something new with: a new one if someone
    /// who holds the current epoch is no longer a friend (or there is none
    /// yet). Also grants friends whatever older epochs they lack.
    pub(crate) fn friend_epoch(&self) -> Result<(u32, [u8; 32]), HopError> {
        let _g = lock(&FRIEND_KEYS);
        let me = self.inner.me;
        let friends = self.my_friends()?;
        let friend_set: HashSet<PublicKey> = friends.iter().copied().collect();
        let epochs = self.store().my_friend_epochs()?;
        let current = match epochs.last() {
            Some((e, k)) => {
                let holders = self.store().friend_key_holders(*e)?;
                let stale = holders.iter().any(|p| *p != me && !friend_set.contains(p));
                (!stale).then_some((*e, *k))
            }
            None => None,
        };
        let current = match current {
            Some(c) => c,
            None => {
                let epoch = match epochs.last() {
                    Some((e, _)) => e
                        .checked_add(1)
                        .ok_or_else(|| HopError::invalid("no friend keys left"))?,
                    None => 1,
                };
                let key = friend_keys::new_epoch_key();
                let mut to = friends.clone();
                to.sort();
                self.publish_grants(&to, &[EpochKey { epoch, key }])?;
                (epoch, key)
            }
        };
        self.grant_missing(&friends)?;
        Ok(current)
    }

    /// Grants my friends the keys they lack (new friends get every older
    /// epoch). Does nothing until I have sealed something, or while
    /// restoring. Errors are logged: this runs in the background.
    pub(crate) fn sync_friend_keys(&self) {
        if self.is_restoring() {
            return;
        }
        match self.store().my_friend_epochs() {
            Ok(e) if !e.is_empty() => {}
            _ => return,
        }
        let _g = lock(&FRIEND_KEYS);
        let r = self.my_friends().and_then(|f| self.grant_missing(&f));
        if let Err(e) = r {
            tracing::warn!("friend keys: {e}");
        }
    }

    /// `sync_friend_keys` off the caller's thread.
    pub(crate) fn sync_friend_keys_soon(&self) {
        let node = HopNode {
            inner: self.inner.clone(),
        };
        self.inner
            .handle
            .spawn_blocking(move || node.sync_friend_keys());
    }
}

fn parse_feed(s: &str) -> Result<PublicKey, HopError> {
    PublicKey::parse(s.trim()).map_err(|_| HopError::invalid(format!("not a feed id: {s}")))
}

/// One link on a profile. An empty `title` means the app shows the site's own
/// label (from the address).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ProfileLinkView {
    pub url: String,
    pub title: String,
}

impl From<ProfileLink> for ProfileLinkView {
    fn from(l: ProfileLink) -> Self {
        ProfileLinkView {
            url: l.url,
            title: l.title,
        }
    }
}

#[uniffi::export]
impl HopNode {
    /// Publishes my link list (#106): at most 10 links, each `https`, `http`,
    /// `mailto` or `upi`, at most 512 bytes, with an optional title of at most
    /// 40 characters. Titles are trimmed. An empty list clears it. Publishes
    /// only when the list changes. Public: anyone who holds my feed sees it.
    pub fn set_profile_links(&self, links: Vec<ProfileLinkView>) -> Result<(), HopError> {
        let links: Vec<ProfileLink> = links
            .into_iter()
            .map(|l| ProfileLink {
                url: l.url.trim().to_string(),
                title: l.title.trim().to_string(),
            })
            .collect();
        profile_ext::validate_links(&links)?;
        if self.store().profile_links(&self.inner.me)? != links {
            self.publish(Content::ProfileLinks { links })?;
        }
        Ok(())
    }

    /// Shares my birthday (day and month) with my friends, or stops sharing
    /// it (`None`). Sealed so only my friends (mutual follows) can read it:
    /// never public, never friends of friends. Publishes only on change.
    pub fn set_birthday(&self, date: Option<BirthdayView>) -> Result<(), HopError> {
        let date = date.map(|d| Birthday {
            day: d.day,
            month: d.month,
        });
        if let Some(d) = date {
            d.validate()?;
        }
        let me = self.inner.me;
        {
            let store = self.store();
            if store.birthday(&me)? == date && (date.is_some() || !store.my_birthday_published()?) {
                return Ok(());
            }
        }
        let (epoch, key) = self.friend_epoch()?;
        let sealed = friend_keys::seal_birthday(&me, epoch, &key, &BirthdayPlain { date })?;
        self.publish(Content::Birthday { epoch, sealed })?;
        self.emit(vec![HopEvent::ProfilesChanged {
            feeds: vec![me.to_feed_id()],
        }]);
        Ok(())
    }

    /// `feed`'s birthday: mine, or a current friend's who shares it.
    pub fn birthday(&self, feed: String) -> Result<Option<BirthdayView>, HopError> {
        let pk = parse_feed(&feed)?;
        if pk != self.inner.me && !self.my_friends()?.contains(&pk) {
            return Ok(None);
        }
        Ok(self.store().birthday(&pk)?.map(|d| BirthdayView {
            day: d.day,
            month: d.month,
        }))
    }

    /// My current friends' birthdays, for reminders.
    pub fn friend_birthdays(&self) -> Result<Vec<FriendBirthdayView>, HopError> {
        let friends: HashSet<PublicKey> = self.my_friends()?.into_iter().collect();
        Ok(self
            .store()
            .birthdays()?
            .into_iter()
            .filter(|(pk, _)| friends.contains(pk))
            .map(|(pk, d)| FriendBirthdayView {
                feed: pk.to_feed_id(),
                day: d.day,
                month: d.month,
            })
            .collect())
    }

    /// `feed`'s latest link list, in their order (empty if none).
    pub fn profile_links(&self, feed: String) -> Result<Vec<ProfileLinkView>, HopError> {
        let pk = parse_feed(&feed)?;
        Ok(self
            .store()
            .profile_links(&pk)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
}
