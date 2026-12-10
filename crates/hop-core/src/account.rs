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

use crate::node::{BLOBS_DIR, DB_FILE, HopNode, IDENTITY_FILE, lock};
use crate::types::HopError;

/// Longest `delete_account` waits for peers to store the withdrawals.
const MAX_WAIT_SECS: u32 = 30;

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
    /// Makes sure connected peers that replicate my feed have stored all of
    /// it (`Net::drain`), waiting until `deadline`. Returns how many have.
    ///
    /// Not "sent": what the sync writer counts as sent has only been queued
    /// on the connection, and stopping the node closes connections, which
    /// drops anything still in flight. Wiping after that could leave a friend
    /// with none of the deletions.
    ///
    /// Takes the network out of the node first (as `stop` does) so nothing
    /// waits on its lock meanwhile, and shuts it down after.
    fn drain_peers(&self, deadline: Instant) -> u32 {
        let Some(net) = lock(&self.inner.net).take() else {
            return 0;
        };
        let left = deadline.saturating_duration_since(Instant::now());
        self.block_on(async move {
            let reached = net.drain(left).await;
            net.shutdown().await;
            reached
        })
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
        for feed in &activity.following {
            self.publish(Content::Unfollow { feed: *feed })?;
            out.unfollowed += 1;
        }
        // Everything is published: hand it all to connected peers and wait
        // until they have stored it, before the node and its files go.
        out.peers_reached = self.drain_peers(started + wait);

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
