//! profile (#97): public groups.
//!
//! A group is private unless an admin makes it public. Public means listed:
//! the admin's feed carries a `PublicGroup` record with the group's signed
//! invite link (#68), so the people who hold that feed (friends, friends of
//! friends) can find the group in Discover and ask to join through the link,
//! exactly as if it had been shared with them. The group itself learns the
//! setting from a `SetPublic` group message, so every admin shows the same.
//!
//! When an admin makes a new link or turns it off, their phone lists the new
//! link or takes the group off the list. Per group the newest listing counts
//! (whoever made it). Private groups are never listed anywhere.

use hop_proto::Content;
use hop_proto::group::{GroupBody, GroupId};
use hop_proto::group_link::GroupLink;

use crate::group_links::GroupJoinState;
use crate::node::HopNode;
use crate::types::{HopError, ProfileView};
use crate::v02::parse_group;
use crate::views::{Ctx, hex};

/// How long a join request is remembered (see `group_links`).
const JOIN_WAIT_MS: i64 = 14 * 24 * 60 * 60 * 1000;

/// A public group someone around me listed.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PublicGroupView {
    pub group_id: String,
    pub name: String,
    /// Members when its link was made (the current count once I'm in).
    pub member_count: u32,
    /// An admin approves each request ("Request"); otherwise "Join".
    pub approval: bool,
    /// The admin who listed it.
    pub listed_by: ProfileView,
    pub listed_at: i64,
    pub state: GroupJoinState,
    /// The `hopg1.` code to join with (`join_group_by_link`).
    pub code: String,
}

impl HopNode {
    /// Lists `gid`'s current link in my feed, or takes it off the list when
    /// there is none. Only while the group is public.
    pub(crate) fn relist_public_group(&self, gid: GroupId) -> Result<(), HopError> {
        let Some(s) = self.store().group_state(&gid)? else {
            return Ok(());
        };
        let me = self.inner.me;
        if !s.is_admin(&me) {
            return Ok(());
        }
        let listed = self.store().my_public_group_listed(&me, &gid)?;
        let link = s
            .link
            .as_ref()
            .filter(|l| l.open_at(hop_proto::now_ms()))
            .map(|l| l.token.clone());
        if s.public && link.is_some() {
            self.publish(Content::PublicGroup { group: gid, link })?;
        } else if listed {
            self.publish(Content::PublicGroup {
                group: gid,
                link: None,
            })?;
        }
        Ok(())
    }
}

#[uniffi::export]
impl HopNode {
    /// profile (#97): whether the group is public (listed in Discover for the
    /// admins' friends and friends of friends).
    pub fn group_public(&self, group_id: String) -> Result<bool, HopError> {
        let gid = parse_group(&group_id)?;
        let s = self.store().group_state(&gid)?.ok_or(HopError::NotFound)?;
        Ok(s.public)
    }

    /// profile (#97): makes the group public or private (admins only). A
    /// public group needs an invite link: if it has none, one is made that
    /// asks an admin to approve each request. Making it private takes it off
    /// the list and keeps the link (people it was shared with can still ask).
    pub fn set_group_public(&self, group_id: String, public: bool) -> Result<(), HopError> {
        let gid = parse_group(&group_id)?;
        let s = self.store().group_state(&gid)?.ok_or(HopError::NotFound)?;
        if !s.is_admin(&self.inner.me) {
            return Err(HopError::invalid(
                "only admins can change who can find the group",
            ));
        }
        if s.public != public {
            self.send_group(gid, s.epoch, GroupBody::SetPublic(public), &s.members)?;
        }
        let open = s
            .link
            .as_ref()
            .is_some_and(|l| l.open_at(hop_proto::now_ms()));
        if public && !open {
            // Makes the link and, the group being public now, lists it.
            self.create_group_invite_link(group_id, true, 0, 0)?;
            return Ok(());
        }
        self.relist_public_group(gid)
    }

    /// profile (#97): public groups listed by people around me (friends and
    /// friends of friends), newest first. Groups whose link is past its
    /// expiry, or listed by someone I blocked, are left out.
    pub fn public_groups(&self, limit: u32) -> Result<Vec<PublicGroupView>, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let now = hop_proto::now_ms();
        let pending = store.pending_joins(now - JOIN_WAIT_MS)?;
        let mut out = Vec::new();
        for row in store.public_groups(limit)? {
            let Ok(link) = GroupLink::verify(&row.link) else {
                continue;
            };
            if link.group != row.group || link.expired_at(now) || store.is_blocked(&row.by)? {
                continue;
            }
            let state = store.group_state(&row.group)?;
            let member = state.as_ref().is_some_and(|s| s.is_member(&self.inner.me));
            let member_count = match &state {
                Some(s) if member => s.members.len() as u32,
                _ => link.members as u32,
            };
            out.push(PublicGroupView {
                group_id: hex(&row.group),
                name: if member {
                    state.map(|s| s.name).unwrap_or(link.name.clone())
                } else {
                    link.name.clone()
                },
                member_count,
                approval: link.approval,
                listed_by: ctx.profile(&row.by)?,
                listed_at: row.ts,
                state: if member {
                    GroupJoinState::Member
                } else if pending.iter().any(|p| p.group == row.group) {
                    GroupJoinState::Requested
                } else {
                    GroupJoinState::None
                },
                code: GroupLink::code(&row.link),
            });
        }
        Ok(out)
    }
}

/// profile (#97): a post friends liked or reposted lately, and who did.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PopularPostView {
    pub post: crate::types::PostView,
    pub liked_by: Vec<ProfileView>,
    pub reposted_by: Vec<ProfileView>,
}

#[uniffi::export]
impl HopNode {
    /// profile (#97): posts my friends liked or reposted lately, best first.
    /// Newer engagement weighs more, what I have already been shown weighs
    /// less, and posts that score about the same take turns. With my friends
    /// quiet, friends of friends join in at a lower weight. Not my own posts,
    /// not replies, nothing I liked or reposted myself; blocked people are left
    /// out, as likers and as authors.
    ///
    /// `refresh` says this is a deliberate pull-to-refresh rather than a quiet
    /// reload: it moves the list on instead of repeating it.
    pub fn popular_with_friends(
        &self,
        limit: u32,
        refresh: bool,
    ) -> Result<Vec<PopularPostView>, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let me = self.inner.me;
        let friends: Vec<_> = store
            .friends_of(&me)?
            .into_iter()
            .filter(|f| !ctx.blocked.contains(f))
            .collect();
        // Who to widen to when friends have been quiet.
        let wider: Vec<_> = store
            .hops()?
            .at(2)
            .into_iter()
            .filter(|f| !ctx.blocked.contains(f))
            .collect();
        let mut out = Vec::new();
        for hop_store::PopularRow {
            post: row,
            liked_by: liked,
            reposted_by: reposted,
        } in store.popular_with(
            &me,
            &friends,
            &wider,
            hop_proto::now_ms(),
            limit.min(50) as usize,
            refresh,
        )? {
            if !ctx.visible(&row) {
                continue;
            }
            out.push(PopularPostView {
                post: ctx.post(&row, None)?,
                liked_by: liked
                    .iter()
                    .map(|p| ctx.profile(p))
                    .collect::<Result<_, _>>()?,
                reposted_by: reposted
                    .iter()
                    .map(|p| ctx.profile(p))
                    .collect::<Result<_, _>>()?,
            });
        }
        Ok(out)
    }

    /// profile (#97): friends whose phones are connected to mine right now.
    pub fn friends_online(&self) -> Result<Vec<ProfileView>, HopError> {
        let connected: std::collections::HashSet<_> = self.connected_peers().into_iter().collect();
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        store
            .friends_of(&self.inner.me)?
            .into_iter()
            .filter(|f| connected.contains(f) && !ctx.blocked.contains(f))
            .map(|f| ctx.profile(&f))
            .collect()
    }
}
