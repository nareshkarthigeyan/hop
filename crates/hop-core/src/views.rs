//! Building UI views from store rows.

use std::collections::HashSet;

use hop_proto::{MsgId, PublicKey, names};
use hop_store::{BlobStore, Hops, PostRow, Store};

use crate::HopError;
use crate::types::{ImageView, PollView, PostView, ProfileView, QuotedPost};

pub(crate) fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

/// Snapshot of graph facts needed to render views consistently.
pub(crate) struct Ctx<'a> {
    pub store: &'a Store,
    pub blobs: &'a BlobStore,
    pub me: PublicKey,
    pub hops: Hops,
    pub blocked: HashSet<PublicKey>,
    pub my_follows: HashSet<PublicKey>,
    pub my_followers: HashSet<PublicKey>,
}

impl<'a> Ctx<'a> {
    pub fn new(store: &'a Store, blobs: &'a BlobStore) -> Result<Self, HopError> {
        let me = store.me();
        Ok(Ctx {
            store,
            blobs,
            me,
            hops: store.hops()?,
            blocked: store.blocked_by_me()?,
            my_follows: store.follows_of(&me)?.into_iter().collect(),
            my_followers: store.followers_of(&me)?.into_iter().collect(),
        })
    }

    /// The person behind a network key: a linked device's key shows its account (a Jam knows
    /// people by the key each device connects with).
    pub fn person(&self, pk: &PublicKey) -> Result<ProfileView, HopError> {
        self.profile(&self.store.resolve_peer(pk)?)
    }

    pub fn profile(&self, pk: &PublicKey) -> Result<ProfileView, HopError> {
        let row = self.store.profile(pk)?;
        Ok(ProfileView {
            feed: pk.to_feed_id(),
            handle: names::handle(pk),
            generated_name: names::generated_name(pk),
            display_name: row.display_name,
            bio: row.bio,
            avatar_seed: names::avatar_seed(pk).to_vec(),
            hop: self.hops.get(pk),
            following_count: row.following_count,
            followers_count: row.followers_count,
            posts_count: row.posts_count,
            photos_count: row.photos_count,
            is_me: *pk == self.me,
            i_follow: self.my_follows.contains(pk),
            follows_me: self.my_followers.contains(pk),
            blocked: self.blocked.contains(pk),
            avatar_image: row.avatar,
        })
    }

    pub fn visible(&self, row: &PostRow) -> bool {
        !self.blocked.contains(&row.author)
    }

    pub fn post(
        &self,
        row: &PostRow,
        reposted_by: Option<(&PublicKey, i64)>,
    ) -> Result<PostView, HopError> {
        let stats = self.store.post_stats(&row.id)?;
        let (reply_to, reply_to_handle) = match &row.reply_to {
            Some(parent) => {
                let handle = self.store.post(parent)?.map(|p| names::handle(&p.author));
                (Some(parent.to_msg_id()), handle)
            }
            None => (None, None),
        };
        let quote = match &row.quote {
            Some(q) => self.quoted(q)?,
            None => None,
        };
        let parent = match &row.reply_to {
            Some(p) => self.quoted(p)?,
            None => None,
        };
        let images = self.images(row)?;
        Ok(PostView {
            id: row.id.to_msg_id(),
            author: self.profile(&row.author)?,
            text: if row.deleted { None } else { row.text.clone() },
            ts: row.ts,
            reply_to,
            reply_to_handle,
            quote,
            reply_count: stats.reply_count,
            like_count: stats.like_count,
            repost_count: stats.repost_count,
            liked_by_me: stats.liked_by_me,
            reposted_by_me: stats.reposted_by_me,
            reposted_by: match reposted_by {
                Some((r, _)) => Some(self.profile(r)?),
                None => None,
            },
            repost_ts: reposted_by.map(|(_, ts)| ts),
            sort_ts: match reposted_by {
                Some((_, ts)) => ts,
                None => row.sort_ts,
            },
            images,
            parent,
            root: row.root.or(row.reply_to).map(|r| r.to_msg_id()),
            poll: if row.deleted {
                None
            } else {
                self.poll(&row.id)? // feed
            },
            is_photo: !row.deleted && self.store.post_is_photo(&row.id)?,
            is_quiet: !row.deleted && self.store.post_is_quiet(&row.id)?,
            album: Some(self.store.post_album(&row.id)?).filter(|a| !a.is_empty()),
        })
    }

    // feed: the poll on a post, counted without blocked voters.
    pub fn poll(&self, post: &MsgId) -> Result<Option<PollView>, HopError> {
        let Some(p) = self.store.poll(post)? else {
            return Ok(None);
        };
        let votes: Vec<_> = self
            .store
            .poll_votes(post)?
            .into_iter()
            .filter(|v| !self.blocked.contains(&v.voter))
            .collect();
        let current = hop_store::polls::current_votes(p.options.len(), p.closes_at, &votes);
        let counts = hop_store::polls::tally(p.options.len(), p.closes_at, &votes);
        Ok(Some(PollView {
            question: p.question,
            total_votes: counts.iter().sum(),
            counts,
            options: p.options,
            closes_at: p.closes_at,
            ended: hop_proto::now_ms() > p.closes_at,
            my_vote: current.get(&self.me).copied(),
        }))
    }

    /// A post's images (none once deleted), with whether each blob is here yet.
    fn images(&self, row: &PostRow) -> Result<Vec<ImageView>, HopError> {
        if row.deleted {
            return Ok(Vec::new());
        }
        Ok(self
            .store
            .post_images(&row.id)?
            .into_iter()
            .map(|m| ImageView {
                hash: hex(&m.hash),
                width: m.width,
                height: m.height,
                available: self.blobs.has(&m.hash),
                preview: m.preview,
            })
            .collect())
    }

    fn quoted(&self, id: &MsgId) -> Result<Option<QuotedPost>, HopError> {
        let Some(q) = self.store.post(id)? else {
            return Ok(None);
        };
        if !self.visible(&q) {
            return Ok(None);
        }
        Ok(Some(QuotedPost {
            id: q.id.to_msg_id(),
            author: self.profile(&q.author)?,
            text: if q.deleted { None } else { q.text.clone() },
            ts: q.ts,
            images: self.images(&q)?,
        }))
    }

    pub fn posts(&self, rows: &[PostRow]) -> Result<Vec<PostView>, HopError> {
        rows.iter()
            .filter(|r| self.visible(r))
            .map(|r| self.post(r, None))
            .collect()
    }
}
