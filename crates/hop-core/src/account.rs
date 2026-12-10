//! account: deleting my account from this phone.
//!
//! Hop has no server to delete an account from. What a phone can do is
//! withdraw everything it published with more signed messages (the same ones
//! the app uses one at a time: `Delete`, `Unlike`, `Unfollow`, an empty
//! `Profile`), give connected peers and pubs a moment to take them, and then
//! forget the identity. Copies on phones or pubs that never sync again keep
//! what they already have.

use std::time::{Duration, Instant};

use hop_proto::{AvatarField, Content, mnemonic};

use crate::node::{BLOBS_DIR, DB_FILE, HopNode, IDENTITY_FILE};
use crate::types::HopError;

/// Longest `delete_account` waits for peers to take the withdrawals.
const MAX_WAIT_SECS: u32 = 30;
/// How often it checks while waiting.
const POLL: Duration = Duration::from_millis(200);

/// What `delete_account` did.
#[derive(Clone, Debug, Default, PartialEq, Eq, uniffi::Record)]
pub struct AccountDeletion {
    /// Posts (with replies and quotes) and reposts deleted.
    pub posts_deleted: u32,
    /// Likes taken back.
    pub likes_removed: u32,
    /// People unfollowed (friends and everyone else I followed).
    pub unfollowed: u32,
    /// Connected peers (friends' phones, pubs) that were sent everything
    /// before the wait ran out. 0 when offline.
    pub peers_reached: u32,
    /// The identity, database and images are gone from this phone.
    pub wiped: bool,
}

impl HopNode {
    /// Waits until every connected peer that replicates my feed has been
    /// sent all of it, or until `deadline`. Returns how many have.
    fn wait_pushed(&self, deadline: Instant) -> u32 {
        let me = self.public_key();
        loop {
            let head = self.head_seq(&me);
            let listing = self.peers_listing(&me);
            let reached = listing.iter().filter(|(_, s)| *s >= head).count() as u32;
            let all = !listing.is_empty() && reached as usize == listing.len();
            if all || Instant::now() >= deadline {
                return reached;
            }
            std::thread::sleep(POLL);
        }
    }

    /// Removes this node's identity key, database and image store.
    fn wipe_files(&self) -> Result<(), HopError> {
        let dir = &self.inner.dir;
        // The key first: once it is gone the account cannot act again here.
        for name in [
            IDENTITY_FILE.to_string(),
            DB_FILE.to_string(),
            format!("{DB_FILE}-wal"),
            format!("{DB_FILE}-shm"),
            format!("{DB_FILE}-journal"),
        ] {
            match std::fs::remove_file(dir.join(name)) {
                Ok(()) => {}
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
                Err(e) => return Err(e.into()),
            }
        }
        match std::fs::remove_dir_all(dir.join(BLOBS_DIR)) {
            Ok(()) => Ok(()),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
            Err(e) => Err(e.into()),
        }
    }
}

#[uniffi::export]
impl HopNode {
    /// Kotlin: `checkMnemonic`. True if `words` are this identity's 24
    /// backup words (case and spacing don't matter).
    pub fn check_mnemonic(&self, words: String) -> bool {
        mnemonic::from_mnemonic(&words)
            .is_ok_and(|id| id.seed().as_ref() == self.inner.identity.seed().as_ref())
    }

    /// Kotlin: `deleteAccount`. Deletes my account from this phone, after
    /// checking `words` against this identity: deletes every post and
    /// repost of mine, takes back my likes, publishes an empty profile (no
    /// name, bio or photo), unfollows everyone, waits up to `wait_secs`
    /// (at most 30) for connected peers and pubs to be sent all of it, stops
    /// the node and removes the identity, database and images. The node is
    /// unusable afterwards; the app drops it and starts over.
    pub fn delete_account(
        &self,
        words: String,
        wait_secs: u32,
    ) -> Result<AccountDeletion, HopError> {
        if !self.check_mnemonic(words) {
            return Err(HopError::invalid(
                "those aren't the backup words of this account",
            ));
        }
        if self.inner.opts.is_pub {
            return Err(HopError::invalid("a pub can't delete its account"));
        }
        let wait = Duration::from_secs(wait_secs.min(MAX_WAIT_SECS) as u64);
        let started = Instant::now();
        let activity = self.store().my_activity()?;
        let mut out = AccountDeletion::default();

        // Withdraw the content first, while friends are still in my
        // replication set and connected.
        for target in activity.posts.iter().chain(activity.reposts.iter()) {
            self.publish(Content::Delete { target: *target })?;
            out.posts_deleted += 1;
        }
        for target in &activity.likes {
            self.publish(Content::Unlike { target: *target })?;
            out.likes_removed += 1;
        }
        self.publish(Content::Profile {
            display_name: None,
            bio: None,
            is_pub: false,
            avatar: Some(AvatarField::Clear),
        })?;
        // Half the time for these, the rest after unfollowing (which may
        // let my side drop connections to people I no longer follow).
        self.wait_pushed(started + wait / 2);

        for feed in &activity.following {
            self.publish(Content::Unfollow { feed: *feed })?;
            out.unfollowed += 1;
        }
        out.peers_reached = self.wait_pushed(started + wait);

        self.stop();
        self.wipe_files()?;
        out.wiped = true;
        tracing::info!(
            "account deleted: {} posts, {} likes, {} unfollowed, {} peers reached",
            out.posts_deleted,
            out.likes_removed,
            out.unfollowed,
            out.peers_reached
        );
        Ok(out)
    }
}
