//! The 0.2 API: profile photos, images, reply context, grouped
//! notifications and group chats.

use std::collections::{HashMap, HashSet};
use std::sync::atomic::Ordering;

use hop_proto::group::{self, GroupBody, GroupId, GroupPlain, MAX_GROUP_MEMBERS};
use hop_proto::message::{
    MAX_AVATAR_BYTES, MAX_IMAGE_BYTES, MAX_IMAGES, MAX_PREVIEW_BYTES, mime_from_name, sniff_image,
};
use hop_proto::{AvatarField, Content, Hash, ImageMeta, PublicKey, keys::random_bytes, names};
use hop_store::{GroupEvent, GroupExit, GroupState};

use crate::node::{HopNode, META_AUTO_NETWORK, META_IMAGE_LIMIT};
use crate::types::*;
use crate::views::{Ctx, hex};

const DAY_MS: i64 = 24 * 60 * 60 * 1000;

fn parse_hash(s: &str) -> Result<[u8; 32], HopError> {
    hop_store::blobs::from_hex(s.trim()).ok_or_else(|| HopError::invalid("not an image hash"))
}

pub(crate) fn parse_group(s: &str) -> Result<GroupId, HopError> {
    let s = s.trim();
    if s.len() != 32 || !s.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(HopError::invalid("not a group id"));
    }
    let mut out = [0u8; 16];
    for (i, c) in s.as_bytes().chunks(2).enumerate() {
        let c = std::str::from_utf8(c).map_err(|_| HopError::invalid("not a group id"))?;
        out[i] = u8::from_str_radix(c, 16).map_err(|_| HopError::invalid("not a group id"))?;
    }
    Ok(out)
}

pub(crate) fn parse_feed(s: &str) -> Result<PublicKey, HopError> {
    PublicKey::parse(s).map_err(|_| HopError::invalid(format!("not a feed id: {s}")))
}

fn kind_groupable(k: NotificationKind) -> bool {
    matches!(
        k,
        NotificationKind::Like | NotificationKind::Repost | NotificationKind::Follow
    )
}

impl HopNode {
    fn group_view(&self, ctx: &Ctx, gid: &GroupId, s: &GroupState) -> Result<GroupView, HopError> {
        // 0.4: the resolved timeline (edits, unsends, attachments).
        let preview = self.preview_of(ctx, &hop_store::ChatKey::Group(*gid))?;
        let (last_text, last_ts) = (preview.last_text, preview.last_ts);
        let me = &self.inner.me;
        let my_role = if !s.is_member(me) {
            GroupRole::None
        } else if s.owner == *me {
            GroupRole::Owner
        } else if s.is_admin(me) {
            GroupRole::Admin
        } else {
            GroupRole::Member
        };
        let added_by = match ctx.store.group_added_by(gid, me)? {
            Some(by) if by != *me => Some(ctx.profile(&by)?),
            _ => None,
        };
        let (exit, removed_by) = match ctx.store.group_exit(gid)? {
            None => (None, None),
            Some(GroupExit::Left) => (Some(GroupExitKind::Left), None),
            Some(GroupExit::Removed { by }) => {
                (Some(GroupExitKind::Removed), Some(ctx.profile(&by)?))
            }
            Some(GroupExit::Out) => (Some(GroupExitKind::Out), None),
        };
        Ok(GroupView {
            id: hex(gid),
            name: s.name.clone(),
            members: s
                .members
                .iter()
                .map(|m| ctx.profile(m))
                .collect::<Result<_, _>>()?,
            admin: s.owner.to_feed_id(),
            last_text,
            last_ts,
            unread: preview.unread,
            i_am_member: s.is_member(me),
            admins: s.admins.iter().map(|a| a.to_feed_id()).collect(),
            my_role,
            description: s.description.clone(),
            photo: s.photo.as_ref().map(|p| GroupPhotoView {
                hash: hex(&p.hash),
                preview: p.preview.clone(),
                width: p.width,
                height: p.height,
            }),
            settings: GroupSettingsView {
                members_can_add: s.settings.members_can_add,
                members_can_edit: s.settings.members_can_edit,
                admins_only_send: s.settings.admins_only_send,
            },
            can_send: s.can_send(me),
            can_add: s.can_add(me),
            can_edit: s.can_edit(me),
            uses_06: s.uses_06,
            added_by,
            exit,
            removed_by,
        })
    }

    /// Text for a group event: the message itself, or "Maya added Kenji".
    fn describe(&self, ctx: &Ctx, e: &GroupEvent, _s: &GroupState) -> Result<String, HopError> {
        crate::chat::describe_event(ctx, &e.author, &e.body)
    }

    /// Adds `new` (not members yet) to a group I may add to. 0.6: first the
    /// group as I see it, for the new members only (they cannot open the
    /// founding Create), then the 0.5 AddMembers for all. Also how a join
    /// request through an invite link is approved (0.8).
    pub(crate) fn add_to_group(
        &self,
        gid: GroupId,
        s: &GroupState,
        new: Vec<PublicKey>,
    ) -> Result<(), HopError> {
        if new.is_empty() {
            return Ok(());
        }
        if s.members.len() + new.len() > MAX_GROUP_MEMBERS {
            return Err(HopError::invalid("a group has at most 32 members"));
        }
        self.send_group(
            gid,
            s.epoch,
            GroupBody::Welcome(Box::new(s.snapshot())),
            &new,
        )?;
        let mut to = s.members.clone();
        to.extend(new.iter().copied());
        self.send_group(gid, s.epoch, GroupBody::AddMembers(new), &to)?;
        Ok(())
    }

    /// Feeds I may add to a group: within my replication set, not blocked.
    fn check_members(&self, members: &[String]) -> Result<Vec<PublicKey>, HopError> {
        let store = self.store();
        let hops = store.hops()?;
        let corr: HashSet<PublicKey> = store.correspondents()?.into_iter().collect();
        let mut out = Vec::new();
        for m in members {
            let pk = parse_feed(m)?;
            if pk == self.inner.me || out.contains(&pk) {
                continue;
            }
            if store.is_blocked(&pk)? {
                return Err(HopError::invalid("you blocked one of these people"));
            }
            if hops.get(&pk).is_none() && !corr.contains(&pk) {
                return Err(HopError::invalid(
                    "group members must be within 2 hops of you",
                ));
            }
            out.push(pk);
        }
        Ok(out)
    }

    /// Seals and publishes a group message for `recipients` (I am added),
    /// then hands it to members who do not replicate me.
    pub(crate) fn send_group(
        &self,
        gid: GroupId,
        epoch: u32,
        body: GroupBody,
        recipients: &[PublicKey],
    ) -> Result<hop_proto::Message, HopError> {
        if self.is_linked() {
            // multi-device (#126): the main device sends it.
            let ids = self.device_request(vec![hop_proto::devices::Op::SendGroup {
                group: gid,
                body: hop_proto::devices::GroupOp::Event {
                    body,
                    epoch,
                    to: recipients.to_vec(),
                },
            }])?;
            return Ok(self.pending_message(
                Content::Dm {
                    envelope: Vec::new(),
                },
                ids[0],
            ));
        }
        let mut to = vec![self.inner.me];
        to.extend(recipients.iter().copied().filter(|p| *p != self.inner.me));
        let plain = GroupPlain {
            from: self.inner.me,
            group_id: gid,
            epoch,
            body,
        };
        let envelope = group::seal(&self.inner.identity, &to, &plain)?;
        let msg = self.publish(Content::GroupMsg { envelope })?;
        let raw = msg.raw.clone();
        self.with_net(|net| {
            net.refresh();
            net.group_sent(&to, raw);
        });
        self.emit(vec![HopEvent::GroupsChanged {
            group_id: hex(&gid),
        }]);
        Ok(msg)
    }

    pub(crate) fn my_group(&self, group_id: &str) -> Result<(GroupId, GroupState), HopError> {
        let gid = parse_group(group_id)?;
        let s = self.store().group_state(&gid)?.ok_or(HopError::NotFound)?;
        Ok((gid, s))
    }

    /// The group, if I am in it and `allowed` says I may do this.
    fn my_group_for(
        &self,
        group_id: &str,
        allowed: impl Fn(&GroupState, &PublicKey) -> bool,
        refusal: &str,
    ) -> Result<(GroupId, GroupState), HopError> {
        let (gid, s) = self.my_group(group_id)?;
        if !s.is_member(&self.inner.me) {
            return Err(HopError::invalid("you are not a member of this group"));
        }
        if !allowed(&s, &self.inner.me) {
            return Err(HopError::invalid(refusal));
        }
        Ok((gid, s))
    }

    /// Feed ids that are current members of `s` (besides me), deduplicated.
    fn members_of(&self, s: &GroupState, list: &[String]) -> Result<Vec<PublicKey>, HopError> {
        let mut out = Vec::new();
        for m in list {
            let pk = parse_feed(m)?;
            if pk != self.inner.me && s.is_member(&pk) && !out.contains(&pk) {
                out.push(pk);
            }
        }
        Ok(out)
    }

    fn group_view_by_id(&self, gid: &GroupId) -> Result<GroupView, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let s = store.group_state(gid)?.ok_or(HopError::NotFound)?;
        self.group_view(&ctx, gid, &s)
    }
}

#[uniffi::export]
impl HopNode {
    // ------------------------------------------------------------- profile photo

    /// Sets (or with `None` clears) my profile photo: a square WebP (or
    /// JPEG/PNG) of at most 4096 bytes.
    pub fn set_avatar(&self, image: Option<Vec<u8>>) -> Result<(), HopError> {
        let avatar = match image {
            Some(b) => {
                if b.is_empty() || b.len() > MAX_AVATAR_BYTES {
                    return Err(HopError::invalid(
                        "profile photo must be at most 4096 bytes",
                    ));
                }
                if sniff_image(&b).is_none() {
                    return Err(HopError::invalid("profile photo must be WebP, JPEG or PNG"));
                }
                AvatarField::Set(b)
            }
            None => AvatarField::Clear,
        };
        let row = self.store().profile(&self.inner.me)?;
        self.publish(Content::Profile {
            display_name: row.display_name,
            bio: row.bio,
            is_pub: self.inner.opts.is_pub,
            avatar: Some(avatar),
        })?;
        self.emit(vec![HopEvent::ProfilesChanged {
            feeds: vec![self.inner.me.to_feed_id()],
        }]);
        Ok(())
    }

    // ------------------------------------------------------------- images

    /// Posts with up to 4 images (text may be empty when images are attached).
    pub fn post_with_images(
        &self,
        text: String,
        reply_to: Option<String>,
        quote: Option<String>,
        images: Vec<ImageInput>,
    ) -> Result<PostView, HopError> {
        if images.len() > MAX_IMAGES {
            return Err(HopError::invalid("at most 4 images per post"));
        }
        let mut metas = Vec::with_capacity(images.len());
        for img in &images {
            if img.data.is_empty() || img.data.len() > MAX_IMAGE_BYTES as usize {
                return Err(HopError::invalid("images must be at most 200 KiB"));
            }
            if img.preview.len() > MAX_PREVIEW_BYTES {
                return Err(HopError::invalid(
                    "image previews must be at most 1200 bytes",
                ));
            }
            let mime = mime_from_name(&img.mime)
                .ok_or_else(|| HopError::invalid("images must be WebP, JPEG or PNG"))?;
            if sniff_image(&img.data) != Some(mime) {
                return Err(HopError::invalid("image bytes do not match their type"));
            }
            metas.push(ImageMeta {
                hash: *blake3::hash(&img.data).as_bytes(),
                size: img.data.len() as u32,
                width: img.width,
                height: img.height,
                mime,
                preview: img.preview.clone(),
            });
        }
        let reply_to = reply_to
            .as_deref()
            .map(|s| Hash::parse(s).map_err(|_| HopError::invalid("not a message id")))
            .transpose()?;
        let quote = quote
            .as_deref()
            .map(|s| Hash::parse(s).map_err(|_| HopError::invalid("not a message id")))
            .transpose()?;
        let root = match reply_to {
            Some(parent) => Some(
                self.store()
                    .post(&parent)?
                    .and_then(|p| p.root)
                    .unwrap_or(parent),
            ),
            None => None,
        };
        let content = Content::Post {
            text: text.trim().to_string(),
            reply_to,
            root,
            quote,
            images: metas,
        };
        content.validate()?;
        // Store (pin) the blobs first: the post must never point at nothing.
        {
            let mut blobs = self.blobs();
            for img in &images {
                blobs.put_own(&img.data)?;
            }
        }
        let msg = self.publish(content)?;
        let store = self.store();
        let blobs = self.blobs();
        let row = crate::devices::post_row(&store, &msg)?; // multi-device: may be pending
        let mut view = Ctx::new(&store, &blobs)?.post(&row, None)?;
        // multi-device (#126): a pending post's images come from its content.
        if let (0, Content::Post { images, .. }) = (msg.seq, &msg.content) {
            view.images = images
                .iter()
                .map(|m| crate::types::ImageView {
                    hash: crate::views::hex(&m.hash),
                    width: m.width,
                    height: m.height,
                    preview: m.preview.clone(),
                    available: blobs.has(&m.hash),
                })
                .collect();
        }
        Ok(view)
    }

    /// The full image if held locally (never touches the network).
    pub fn image(&self, hash: String) -> Option<Vec<u8>> {
        let h = parse_hash(&hash).ok()?;
        let bytes = self.blobs().get(&h)?;
        // profile: a private photo's image is stored encrypted (#76).
        match self.store().image_key(&h).ok().flatten() {
            Some(k) => hop_proto::chat::open_media(&bytes, &k, &h),
            None => Some(bytes),
        }
    }

    /// Downloads an image from whoever has it; `ImageReady` follows.
    pub fn fetch_image(&self, hash: String) -> Result<(), HopError> {
        let h = parse_hash(&hash)?;
        if self.blobs().has(&h) {
            self.emit(vec![HopEvent::ImageReady { hash: hex(&h) }]);
            return Ok(());
        }
        let (size, hints) = {
            let store = self.store();
            (
                store.image_size(&h)?.unwrap_or(MAX_IMAGE_BYTES),
                store.image_authors(&h)?,
            )
        };
        self.with_net(|net| net.fetch_blob(h, size, hints))
            .ok_or_else(|| HopError::Network {
                msg: "not started".into(),
            })
    }

    /// Byte limit of the cache of other people's images (default 200 MB).
    /// My own images are never evicted and do not count.
    pub fn set_image_cache_limit(&self, bytes: u64) -> Result<(), HopError> {
        self.blobs().set_limit(bytes);
        self.store()
            .meta_set(META_IMAGE_LIMIT, &bytes.to_be_bytes())?;
        Ok(())
    }

    /// The client reports whether the current network is metered.
    pub fn set_network_metered(&self, metered: bool) {
        let was = self.inner.metered.swap(metered, Ordering::Relaxed);
        if was && !metered && self.inner.auto_download_network.load(Ordering::Relaxed) {
            self.requeue_images();
        }
    }

    /// Also auto-download hop-2 ("network") images on unmetered networks.
    pub fn set_auto_download_network(&self, on: bool) -> Result<(), HopError> {
        self.inner
            .auto_download_network
            .store(on, Ordering::Relaxed);
        self.store()
            .meta_set(META_AUTO_NETWORK, if on { b"1" } else { b"0" })?;
        if on && !self.inner.metered.load(Ordering::Relaxed) {
            self.requeue_images();
        }
        Ok(())
    }

    pub fn storage_usage(&self) -> Result<StorageUsage, HopError> {
        let feeds_bytes = self.store().db_bytes()?;
        let u = self.blobs().usage();
        Ok(StorageUsage {
            feeds_bytes,
            images_bytes: u.own_bytes + u.cache_bytes,
            own_images_bytes: u.own_bytes,
            limit_bytes: u.limit_bytes,
        })
    }

    // ------------------------------------------------------------- replies

    /// Direct replies to `id` held locally: count, up to 3 recent authors, last time.
    pub fn reply_summary(&self, id: String) -> Result<ReplySummary, HopError> {
        let target = Hash::parse(&id).map_err(|_| HopError::invalid("not a message id"))?;
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let rows: Vec<_> = store
            .reply_authors(&target, 10_000)?
            .into_iter()
            .filter(|(a, _)| !ctx.blocked.contains(a))
            .collect();
        let mut recent = Vec::new();
        for (a, _) in &rows {
            if recent.len() == 3 {
                break;
            }
            if !recent.contains(a) {
                recent.push(*a);
            }
        }
        Ok(ReplySummary {
            count: rows.len() as u32,
            recent_authors: recent
                .iter()
                .map(|a| ctx.profile(a))
                .collect::<Result<_, _>>()?,
            last_ts: rows.first().map(|r| r.1).unwrap_or(0),
        })
    }

    // ------------------------------------------------------------- notifications

    /// Notifications folded for display: Like/Repost/Follow on the same
    /// target within 24 h become one group; everything else stands alone.
    pub fn notifications_grouped(&self, limit: u32) -> Result<Vec<NotificationGroup>, HopError> {
        let limit = limit.min(500) as usize;
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        struct G {
            newest_id: i64,
            kind: NotificationKind,
            post: Option<Hash>,
            actors: Vec<PublicKey>,
            ts: i64,
            oldest_ts: i64,
            read: bool,
        }
        let mut groups: Vec<G> = Vec::new();
        // (kind, target) → index of the open group for that key.
        let mut open: HashMap<(u8, Option<Hash>), usize> = HashMap::new();
        for n in store.notifications(2000)? {
            if ctx.blocked.contains(&n.actor) {
                continue;
            }
            let mut kind: NotificationKind = n.kind.into();
            if kind == NotificationKind::Follow {
                kind = crate::friends::follow_kind(&store, &n.actor, n.ts);
            }
            if kind_groupable(kind) {
                let key = (n.kind as u8, n.post);
                if let Some(&gi) = open.get(&key) {
                    let g = &mut groups[gi];
                    if g.ts - n.ts <= DAY_MS {
                        if !g.actors.contains(&n.actor) {
                            g.actors.push(n.actor);
                        }
                        g.read &= n.read;
                        g.oldest_ts = n.ts;
                        continue;
                    }
                }
                if groups.len() >= limit {
                    break;
                }
                open.insert(key, groups.len());
            } else if groups.len() >= limit {
                break;
            }
            groups.push(G {
                newest_id: n.id,
                kind,
                post: n.post,
                actors: vec![n.actor],
                ts: n.ts,
                oldest_ts: n.ts,
                read: n.read,
            });
        }
        let mut out = Vec::with_capacity(groups.len());
        for g in groups {
            let _ = g.oldest_ts;
            let post = match g.post {
                Some(p) => match store.post(&p)? {
                    Some(row) => Some(ctx.post(&row, None)?),
                    None => None,
                },
                None => None,
            };
            out.push(NotificationGroup {
                id: g.newest_id.to_string(),
                kind: g.kind,
                priority: g.kind.priority(),
                actors: g
                    .actors
                    .iter()
                    .take(5)
                    .map(|a| ctx.profile(a))
                    .collect::<Result<_, _>>()?,
                actor_count: g.actors.len() as u32,
                post,
                ts: g.ts,
                read: g.read,
            });
        }
        Ok(out)
    }

    // ------------------------------------------------------------- groups

    /// Creates a group with me as admin. Members (≤ 31 besides me) must be
    /// within my replication set and not blocked.
    pub fn create_group(&self, name: String, members: Vec<String>) -> Result<GroupView, HopError> {
        let members = self.check_members(&members)?;
        if members.len() >= MAX_GROUP_MEMBERS {
            return Err(HopError::invalid("a group has at most 32 members"));
        }
        let mut salt = [0u8; 16];
        random_bytes(&mut salt);
        let gid = group::group_id(&self.inner.me, &salt);
        self.send_group(
            gid,
            0,
            GroupBody::Create {
                name: name.trim().to_string(),
                salt,
                members: members.clone(),
            },
            &members,
        )?;
        if self.is_linked() {
            // multi-device (#126): the main device creates it; wait a little for it.
            let deadline = std::time::Instant::now() + std::time::Duration::from_secs(10);
            while std::time::Instant::now() < deadline {
                if self.store().group_state(&gid)?.is_some() {
                    return self.group_view_by_id(&gid);
                }
                std::thread::sleep(std::time::Duration::from_millis(100));
            }
            return Err(HopError::invalid(
                "your main device will create the group when it is online",
            ));
        }
        self.group_view_by_id(&gid)
    }

    pub fn group_add(&self, group_id: String, members: Vec<String>) -> Result<(), HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            GroupState::can_add,
            "only admins can add members to this group",
        )?;
        let new: Vec<PublicKey> = self
            .check_members(&members)?
            .into_iter()
            .filter(|m| !s.members.contains(m))
            .collect();
        if new.is_empty() {
            return Ok(());
        }
        self.add_to_group(gid, &s, new)
    }

    /// Removes members. They get this message (so they know) but nothing after it.
    pub fn group_remove(&self, group_id: String, members: Vec<String>) -> Result<(), HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            GroupState::is_admin,
            "only admins can remove members",
        )?;
        let gone = self.members_of(&s, &members)?;
        if gone.iter().any(|g| !s.can_remove(&self.inner.me, g)) {
            return Err(HopError::invalid(
                "only the owner can remove admins, and nobody can remove the owner",
            ));
        }
        if gone.is_empty() {
            return Ok(());
        }
        self.send_group(gid, s.epoch, GroupBody::RemoveMembers(gone), &s.members)?;
        Ok(())
    }

    pub fn group_rename(&self, group_id: String, name: String) -> Result<(), HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            GroupState::can_edit,
            "only admins can edit this group",
        )?;
        self.send_group(
            gid,
            s.epoch,
            GroupBody::Rename(name.trim().to_string()),
            &s.members,
        )?;
        Ok(())
    }

    /// Leaves: the others stop sending to me. The chat and its history stay
    /// on this phone, read-only (`GroupView::exit`), until
    /// `delete_group_chat`.
    pub fn leave_group(&self, group_id: String) -> Result<(), HopError> {
        let (gid, s) = self.my_group(&group_id)?;
        if !s.members.contains(&self.inner.me) {
            return Ok(());
        }
        self.send_group(gid, s.epoch, GroupBody::Leave, &s.members)?;
        Ok(())
    }

    /// 0.7: deletes a group I am no longer in (left or removed) from this
    /// phone: its messages, events and notifications. Fails while I am a
    /// member (leave first). It stays deleted unless someone adds me back.
    pub fn delete_group_chat(&self, group_id: String) -> Result<(), HopError> {
        let gid = parse_group(&group_id)?;
        if self
            .store()
            .group_state(&gid)?
            .is_some_and(|s| s.is_member(&self.inner.me))
        {
            return Err(HopError::invalid("leave the group before deleting it"));
        }
        self.store().delete_group_chat(&gid)?;
        self.emit(vec![HopEvent::GroupsChanged {
            group_id: hex(&gid),
        }]);
        Ok(())
    }

    // ------------------------------------------------------------- 0.6 roles and info

    /// Owner only: makes members admins.
    pub fn group_promote(&self, group_id: String, members: Vec<String>) -> Result<(), HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            |s, me| s.owner == *me,
            "only the owner can make admins",
        )?;
        let list: Vec<PublicKey> = self
            .members_of(&s, &members)?
            .into_iter()
            .filter(|m| !s.admins.contains(m))
            .collect();
        if list.is_empty() {
            return Ok(());
        }
        self.send_group(gid, s.epoch, GroupBody::Promote(list), &s.members)?;
        Ok(())
    }

    /// The owner demotes admins; an admin may step down (demote themselves).
    pub fn group_demote(&self, group_id: String, members: Vec<String>) -> Result<(), HopError> {
        let (gid, s) =
            self.my_group_for(&group_id, GroupState::is_admin, "only admins can do that")?;
        let me = self.inner.me;
        let mut list = Vec::new();
        for m in &members {
            let pk = parse_feed(m)?;
            if s.admins.contains(&pk) && !list.contains(&pk) {
                if s.owner != me && pk != me {
                    return Err(HopError::invalid("only the owner can remove other admins"));
                }
                list.push(pk);
            }
        }
        if list.is_empty() {
            return Ok(());
        }
        self.send_group(gid, s.epoch, GroupBody::Demote(list), &s.members)?;
        Ok(())
    }

    /// Owner only: makes another member the owner. I stay an admin.
    pub fn group_transfer_ownership(&self, group_id: String, to: String) -> Result<(), HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            |s, me| s.owner == *me,
            "only the owner can hand the group over",
        )?;
        let to = parse_feed(&to)?;
        if to == self.inner.me || !s.is_member(&to) {
            return Err(HopError::invalid("the new owner must be another member"));
        }
        self.send_group(gid, s.epoch, GroupBody::TransferOwnership(to), &s.members)?;
        Ok(())
    }

    /// Sets the description (empty clears it), up to 300 characters.
    pub fn group_set_description(
        &self,
        group_id: String,
        description: String,
    ) -> Result<(), HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            GroupState::can_edit,
            "only admins can edit this group",
        )?;
        let d = description.trim().to_string();
        if d == s.description {
            return Ok(());
        }
        self.send_group(gid, s.epoch, GroupBody::SetDescription(d), &s.members)?;
        Ok(())
    }

    /// Sets (or with `None` removes) the group photo: a square image (WebP,
    /// JPEG or PNG, at most ~200 KiB) with a tiny `preview`. It is encrypted
    /// like a chat photo, so only members can see it.
    pub fn group_set_photo(
        &self,
        group_id: String,
        photo: Option<crate::chat::ChatMediaInput>,
    ) -> Result<(), HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            GroupState::can_edit,
            "only admins can edit this group",
        )?;
        let media = match photo {
            Some(p) => {
                if p.kind != hop_proto::chat::MEDIA_IMAGE {
                    return Err(HopError::invalid("a group photo must be an image"));
                }
                Some(self.seal_attachment(&p)?)
            }
            None if s.photo.is_none() => return Ok(()),
            None => None,
        };
        self.send_group(gid, s.epoch, GroupBody::SetPhoto(media), &s.members)?;
        Ok(())
    }

    /// Admins only: who may add members and edit the group, and announcement
    /// mode (only admins send).
    pub fn group_set_settings(
        &self,
        group_id: String,
        settings: GroupSettingsView,
    ) -> Result<(), HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            GroupState::is_admin,
            "only admins can change the settings",
        )?;
        let new = group::GroupSettings {
            members_can_add: settings.members_can_add,
            members_can_edit: settings.members_can_edit,
            admins_only_send: settings.admins_only_send,
        };
        if new == s.settings {
            return Ok(());
        }
        self.send_group(gid, s.epoch, GroupBody::SetSettings(new), &s.members)?;
        Ok(())
    }

    /// My groups (current and former), most recently active first.
    pub fn groups(&self) -> Result<Vec<GroupView>, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut out = Vec::new();
        for gid in store.group_ids()? {
            if let Some(s) = store.group_state(&gid)? {
                out.push(self.group_view(&ctx, &gid, &s)?);
            }
        }
        out.sort_by_key(|g| std::cmp::Reverse(g.last_ts.unwrap_or(0)));
        Ok(out)
    }

    /// The last `limit` messages and events of a group, oldest first; marks them read.
    pub fn group_messages(
        &self,
        group_id: String,
        limit: u32,
    ) -> Result<Vec<GroupMessageView>, HopError> {
        let gid = parse_group(&group_id)?;
        let mut store = self.store();
        let s = store.group_state(&gid)?.ok_or(HopError::NotFound)?;
        let events = store.group_timeline(&gid, limit.min(1000))?;
        if events.iter().any(|e| !e.read) {
            store.mark_group_read(&gid)?;
        }
        // chat: also clear 0.4 chat items, so notification "mark read" covers them.
        store.mark_chat_read(&hop_store::ChatKey::Group(gid))?;
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut out = Vec::with_capacity(events.len());
        for e in &events {
            if ctx.blocked.contains(&e.author) {
                continue;
            }
            let (text, event) = match &e.body {
                GroupBody::Text(t) => (Some(t.clone()), None),
                _ => (None, Some(self.describe(&ctx, e, &s)?)),
            };
            out.push(GroupMessageView {
                id: e.id.to_msg_id(),
                author: ctx.profile(&e.author)?,
                from_me: e.author == self.inner.me,
                text,
                event,
                ts: e.ts,
            });
        }
        Ok(out)
    }

    pub fn send_group_message(
        &self,
        group_id: String,
        text: String,
    ) -> Result<GroupMessageView, HopError> {
        let (gid, s) = self.my_group_for(
            &group_id,
            GroupState::can_send,
            "only admins can send messages",
        )?;
        let text = text.trim().to_string();
        let msg = self.send_group(gid, s.epoch, GroupBody::Text(text.clone()), &s.members)?;
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        Ok(GroupMessageView {
            id: msg.id.to_msg_id(),
            author: ctx.profile(&self.inner.me)?,
            from_me: true,
            text: Some(text),
            event: None,
            ts: msg.ts,
        })
    }
}

impl HopNode {
    /// Display name for logs and the CLI.
    pub fn name_of(&self, feed: &PublicKey) -> String {
        self.store()
            .profile(feed)
            .ok()
            .and_then(|p| p.display_name)
            .unwrap_or_else(|| names::generated_name(feed))
    }

    /// Blob transfer counters (evals).
    pub fn blob_stats(&self) -> Option<hop_net::BlobStatsSnapshot> {
        self.with_net(|n| n.blob_stats())
    }
}
