//! Photo posts and the photo archive (feed).
//!
//! Archiving publishes an `Archive` extension message from the post's own
//! author. Phones that understand it stop showing the post in profiles,
//! timelines, search and likes; the post itself stays in the feed (chains must
//! stay verifiable) and can be restored by a later message. Versions before
//! this one store and relay the message without reading it, so they keep
//! showing the post.

use hop_proto::{Content, Hash, PublicKey};

use crate::node::HopNode;
use crate::types::*;
use crate::views::Ctx;

fn parse_feed(s: &str) -> Result<PublicKey, HopError> {
    PublicKey::parse(s).map_err(|_| HopError::invalid("not a feed id"))
}

fn parse_msg(s: &str) -> Result<Hash, HopError> {
    Hash::parse(s.trim()).map_err(|_| HopError::invalid("not a message id"))
}

impl HopNode {
    fn set_archived(&self, id: &str, archived: bool) -> Result<(), HopError> {
        let target = parse_msg(id)?;
        let (row, now) = {
            let store = self.store();
            (store.post(&target)?, store.post_archived(&target)?)
        };
        match row {
            Some(r) if r.author == self.inner.me && !r.deleted => {
                if now != archived {
                    self.publish(Content::Archive {
                        post: target,
                        archived,
                    })?;
                }
                Ok(())
            }
            _ => Err(HopError::invalid("you can only archive your own posts")),
        }
    }
}

/// Most albums a person can have: more than this is clutter, and every album is a label on a photo.
const MAX_ALBUMS: usize = 12;

impl HopNode {
    fn label_photo(&self, id: &str, album: &str) -> Result<(), HopError> {
        let target = parse_msg(id)?;
        let row = self.store().post(&target)?;
        // Any of my media: shared as a photo, or a post with pictures (#40).
        let has_media = self.store().post_has_media(&target)?;
        match row {
            Some(r) if r.author == self.inner.me && !r.deleted && has_media => {
                if self.store().post_album(&target)? != album {
                    self.publish(Content::PhotoAlbum {
                        post: target,
                        album: album.to_string(),
                    })?;
                }
                Ok(())
            }
            _ => Err(HopError::invalid(
                "you can only put your own media in albums",
            )),
        }
    }
}

#[uniffi::export]
impl HopNode {
    /// Puts my photo `id` in the album `album` (created by its first photo), or
    /// takes it out of its album when `album` is `None` or blank.
    pub fn set_photo_album(&self, id: String, album: Option<String>) -> Result<(), HopError> {
        let name = album.unwrap_or_default().trim().to_string();
        if !name.is_empty() {
            let mine = self.inner.me;
            let existing = self.store().photo_albums(&mine, 200)?;
            if existing.len() >= MAX_ALBUMS && !existing.iter().any(|(n, _)| *n == name) {
                return Err(HopError::invalid("at most 12 albums"));
            }
        }
        self.label_photo(&id, &name)
    }

    /// Renames my album `from` to `to`, relabelling each of its photos. An
    /// album that already has that name takes them in.
    pub fn rename_photo_album(&self, from: String, to: String) -> Result<(), HopError> {
        let (from, to) = (from.trim().to_string(), to.trim().to_string());
        if to.is_empty() {
            return Err(HopError::invalid("an album needs a name"));
        }
        let was_default =
            self.store().default_album(&self.inner.me)?.as_deref() == Some(from.as_str());
        let ids = self.store().album_post_ids(&self.inner.me, &from)?;
        for id in ids {
            self.label_photo(&id.to_msg_id(), &to)?;
        }
        // The album others see first follows its new name.
        if was_default {
            self.set_default_album(Some(to))?;
        }
        Ok(())
    }

    /// Deletes my album `name`: its photos stay on my profile, outside any album.
    pub fn delete_photo_album(&self, name: String) -> Result<(), HopError> {
        let ids = self.store().album_post_ids(&self.inner.me, name.trim())?;
        for id in ids {
            self.label_photo(&id.to_msg_id(), "")?;
        }
        Ok(())
    }

    /// Chooses the album others see first on my profile; `None` or blank
    /// means all photos. Publishes only when it changes.
    pub fn set_default_album(&self, album: Option<String>) -> Result<(), HopError> {
        let name = album.unwrap_or_default().trim().to_string();
        let mine = self.inner.me;
        if !name.is_empty()
            && !self
                .store()
                .photo_albums(&mine, 200)?
                .iter()
                .any(|(n, _)| *n == name)
        {
            return Err(HopError::invalid("no album by that name"));
        }
        if self.store().default_album(&mine)?.unwrap_or_default() != name {
            self.publish(Content::ProfileAlbum { album: name })?;
        }
        Ok(())
    }

    /// The album `feed` chose for others to see first, if it still exists.
    pub fn default_album(&self, feed: String) -> Result<Option<String>, HopError> {
        let pk = parse_feed(&feed)?;
        Ok(self.store().default_album(&pk)?)
    }

    /// Chooses how my media grid is laid out when others open my profile (an
    /// app-defined code: 0 portrait, 1 square, 2 large, 3 original).
    /// Publishes only when it changes.
    pub fn set_profile_grid(&self, style: u8) -> Result<(), HopError> {
        if self.store().profile_grid(&self.inner.me)? != Some(style) {
            self.publish(Content::ProfileGrid { style })?;
        }
        Ok(())
    }

    /// The media grid layout `feed` chose for others, if they published one.
    pub fn profile_grid(&self, feed: String) -> Result<Option<u8>, HopError> {
        let pk = parse_feed(&feed)?;
        Ok(self.store().profile_grid(&pk)?)
    }

    /// `feed`'s albums, the one with the newest photo first.
    pub fn photo_albums(&self, feed: String) -> Result<Vec<AlbumView>, HopError> {
        let pk = parse_feed(&feed)?;
        Ok(self
            .store()
            .photo_albums(&pk, MAX_ALBUMS as u32)?
            .into_iter()
            .map(|(name, count)| AlbumView { name, count })
            .collect())
    }

    /// `feed`'s photos in `album`, newest first.
    pub fn album_photos(
        &self,
        feed: String,
        album: String,
        limit: u32,
        before_ts: Option<i64>,
    ) -> Result<Vec<PostView>, HopError> {
        let pk = parse_feed(&feed)?;
        let store = self.store();
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.posts(&store.album_posts(&pk, album.trim(), limit, before_ts)?)
    }

    /// Shares 1 to 4 photos with a caption. It is an ordinary post with images
    /// (every version shows it) followed by a `Photo` marker that tells newer
    /// versions to present it as a photo card and list it under Photos.
    /// With `quiet`, it goes on my profile but not into followers' home
    /// timelines (they still see it on my profile, or with a photos filter).
    pub fn post_photo(
        &self,
        text: String,
        images: Vec<ImageInput>,
        quiet: bool,
    ) -> Result<PostView, HopError> {
        if images.is_empty() {
            return Err(HopError::invalid("a photo post needs at least one photo"));
        }
        // profile: a private profile's media is sealed to friends (#76).
        if self.store().profile_private(&self.inner.me)? {
            return self.post_private_photo(text, images, quiet);
        }
        let post = self.post_with_images(text, None, None, images)?;
        self.publish(Content::Photo {
            post: parse_msg(&post.id)?,
            quiet,
        })?;
        let store = self.store();
        let blobs = self.blobs();
        let row = store
            .post(&parse_msg(&post.id)?)?
            .ok_or(HopError::NotFound)?;
        Ctx::new(&store, &blobs)?.post(&row, None)
    }

    /// Hides my post `id` from my profile, timelines and search, on every
    /// phone that understands archiving. `unarchive_post` brings it back.
    pub fn archive_post(&self, id: String) -> Result<(), HopError> {
        self.set_archived(&id, true)
    }

    pub fn unarchive_post(&self, id: String) -> Result<(), HopError> {
        self.set_archived(&id, false)
    }

    /// My archived top-level posts, newest first.
    pub fn archived_posts(
        &self,
        limit: u32,
        before_ts: Option<i64>,
    ) -> Result<Vec<PostView>, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        Ctx::new(&store, &blobs)?.posts(&store.archived_posts(&self.inner.me, limit, before_ts)?)
    }
}
