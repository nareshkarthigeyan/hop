//! groups (0.8): invite links to a group.
//!
//! An admin makes a signed link (`hopg1.…`, see `hop_proto::group_link`) and
//! shares it with the group as an `InviteLink` event, so every admin knows
//! the current link and can revoke it. Someone who opens the link sends a
//! `JoinRequest` group message sealed for the admins it names, and hands it
//! to them directly (they do not replicate the newcomer's feed). An admin
//! approves with the ordinary `Welcome` + `AddMembers`, so the newcomer gets
//! the group the normal way; when the link needs no approval, an admin's
//! phone does that by itself as soon as the request arrives. Joining makes
//! the newcomer a member, never anyone's friend.

use hop_proto::MsgId;
use hop_proto::group::{GroupBody, GroupId, MAX_GROUP_MEMBERS};
use hop_proto::group_link::{GroupLink, MAX_LINK_ADMINS};
use hop_proto::keys::random_bytes;
use hop_proto::{InviteAddr, PublicKey};
use hop_store::GroupState;

use crate::node::HopNode;
use crate::types::{HopError, HopEvent, ProfileView};
use crate::v02::{parse_feed, parse_group};
use crate::views::{Ctx, hex};

/// How long a request waits (and the admins stay dial candidates) before
/// this phone stops trying. Matches hop-net's `JOIN_REACH_WINDOW`.
const JOIN_WAIT_MS: i64 = 14 * 24 * 60 * 60 * 1000;

/// The group's current invite link, as an admin sees it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupInviteLinkView {
    /// `hopg1.…`; the app wraps it in a web link or a QR code.
    pub code: String,
    /// Each request waits for an admin (otherwise people join directly).
    pub approval: bool,
    /// Unix ms; 0 = never.
    pub expires_at: i64,
    /// 0 = no limit.
    pub max_uses: u32,
    /// People who joined through it so far.
    pub uses: u32,
    /// Still lets people in (not expired, not used up).
    pub open: bool,
    pub created_by: ProfileView,
    pub created_at: i64,
}

/// 0.8: where I stand with a group whose link I opened.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GroupJoinState {
    /// Not asked yet.
    None,
    /// Asked; waiting for an admin (or for an admin's phone to add me).
    Requested,
    /// I am in.
    Member,
}

/// What the join screen shows for a link, before joining.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupLinkPreview {
    pub group_id: String,
    /// The group's name and size when the link was made (I cannot see the
    /// group itself before joining).
    pub name: String,
    pub member_count: u32,
    pub approval: bool,
    /// The admin who made the link.
    pub admin: ProfileView,
    /// Unix ms; 0 = never.
    pub expires_at: i64,
    /// Past its expiry by this phone's clock.
    pub expired: bool,
    pub state: GroupJoinState,
}

/// A request to join a group I am an admin of.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupJoinRequestView {
    pub group_id: String,
    pub from: ProfileView,
    pub ts: i64,
}

/// A group I asked to join and am not in yet.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PendingGroupJoinView {
    pub group_id: String,
    pub name: String,
    pub approval: bool,
    pub requested_at: i64,
}

impl HopNode {
    /// A group I am an admin of.
    fn admin_group(&self, group_id: &str) -> Result<(GroupId, GroupState), HopError> {
        let gid = parse_group(group_id)?;
        let s = self.store().group_state(&gid)?.ok_or(HopError::NotFound)?;
        if !s.is_admin(&self.inner.me) {
            return Err(HopError::invalid("only admins can manage the invite link"));
        }
        Ok((gid, s))
    }

    fn link_view(&self, s: &GroupState) -> Result<Option<GroupInviteLinkView>, HopError> {
        let Some(l) = &s.link else {
            return Ok(None);
        };
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        Ok(Some(GroupInviteLinkView {
            code: GroupLink::code(&l.token),
            approval: l.link.approval,
            expires_at: l.link.expires_ms,
            max_uses: l.link.max_uses,
            uses: l.uses,
            open: l.open_at(hop_proto::now_ms()),
            created_by: ctx.profile(&l.link.admin)?,
            created_at: l.link.created_ms,
        }))
    }

    /// Requests that just arrived (`ids`) for a group I am an admin of: an
    /// open link that needs no approval lets them straight in; otherwise
    /// the app is told, to show a notification.
    pub(crate) fn on_join_requests(&self, gid: GroupId, ids: &[MsgId]) -> Vec<HopEvent> {
        let mut out = Vec::new();
        let Ok(Some(s)) = self.store().group_state(&gid) else {
            return out;
        };
        let Ok(waiting) = self.store().join_requests(&gid) else {
            return out;
        };
        let now = hop_proto::now_ms();
        let mut auto: Vec<PublicKey> = Vec::new();
        for r in waiting.iter().filter(|r| ids.contains(&r.id)) {
            let open = s.link.as_ref().is_some_and(|l| {
                l.link.id == r.link
                    && !l.link.approval
                    && !l.link.expired_at(now)
                    && (l.link.max_uses == 0
                        || l.uses as usize + auto.len() < l.link.max_uses as usize)
            });
            if open && s.members.len() + auto.len() < MAX_GROUP_MEMBERS {
                auto.push(r.from);
                continue;
            }
            let from = {
                let store = self.store();
                let blobs = self.blobs();
                match Ctx::new(&store, &blobs).and_then(|c| c.profile(&r.from)) {
                    Ok(p) => p,
                    Err(_) => continue,
                }
            };
            out.push(HopEvent::GroupJoinRequested {
                group_id: hex(&gid),
                group_name: s.name.clone(),
                from,
            });
        }
        if !auto.is_empty()
            && let Err(e) = self.add_to_group(gid, &s, auto)
        {
            tracing::warn!("adding people who joined by link: {e}");
        }
        out
    }
}

#[uniffi::export]
impl HopNode {
    /// 0.8: the group's current invite link. `None` if there is none, or I
    /// am not an admin.
    pub fn group_invite_link(
        &self,
        group_id: String,
    ) -> Result<Option<GroupInviteLinkView>, HopError> {
        let gid = parse_group(&group_id)?;
        let Some(s) = self.store().group_state(&gid)? else {
            return Err(HopError::NotFound);
        };
        if !s.is_admin(&self.inner.me) {
            return Ok(None);
        }
        self.link_view(&s)
    }

    /// 0.8: makes a new invite link (admins only). It replaces the current
    /// one, which stops working. `expires_at`: Unix ms, 0 = never.
    /// `max_uses`: 0 = no limit. `approval`: an admin approves each request.
    pub fn create_group_invite_link(
        &self,
        group_id: String,
        approval: bool,
        expires_at: i64,
        max_uses: u32,
    ) -> Result<GroupInviteLinkView, HopError> {
        let (gid, s) = self.admin_group(&group_id)?;
        let now = hop_proto::now_ms();
        if expires_at < 0 || (expires_at != 0 && expires_at <= now) {
            return Err(HopError::invalid("pick an expiry in the future"));
        }
        let me = self.inner.me;
        let mut admins = vec![me];
        for a in std::iter::once(&s.owner).chain(s.admins.iter()) {
            if admins.len() < MAX_LINK_ADMINS && !admins.contains(a) {
                admins.push(*a);
            }
        }
        // Relay only: the newcomer finds us by node id. Never IP addresses.
        let relay_url = self.my_addr_settled().relay_url;
        let mut id = [0u8; 16];
        random_bytes(&mut id);
        let link = GroupLink {
            group: gid,
            id,
            admin: me,
            admins,
            name: s.name.clone(),
            members: s.members.len().min(u16::MAX as usize) as u16,
            created_ms: now,
            expires_ms: expires_at,
            max_uses,
            approval,
            relay_url,
        };
        let token = link.sign(&self.inner.identity)?;
        self.send_group(gid, s.epoch, GroupBody::InviteLink(token), &s.members)?;
        // profile (#97): a public group lists its new link.
        self.relist_public_group(gid)?;
        let s = self.store().group_state(&gid)?.ok_or(HopError::NotFound)?;
        self.link_view(&s)?
            .ok_or_else(|| HopError::invalid("the link could not be made"))
    }

    /// 0.8: turns the group's invite link off (admins only). People already
    /// waiting stay in the requests list.
    pub fn revoke_group_invite_link(&self, group_id: String) -> Result<(), HopError> {
        let (gid, s) = self.admin_group(&group_id)?;
        let Some(l) = &s.link else {
            return Ok(());
        };
        self.send_group(
            gid,
            s.epoch,
            GroupBody::RevokeInviteLink(l.link.id),
            &s.members,
        )?;
        // profile (#97): with no link a public group can't be joined: off the list.
        self.relist_public_group(gid)?;
        Ok(())
    }

    /// 0.8: what a group link says, for the join screen. Fails on anything
    /// that is not a valid, signed group link.
    pub fn group_link_preview(&self, code: String) -> Result<GroupLinkPreview, HopError> {
        let (link, _) = GroupLink::decode(&code)?;
        let store = self.store();
        let member = store
            .group_state(&link.group)?
            .is_some_and(|s| s.is_member(&self.inner.me));
        let since = hop_proto::now_ms() - JOIN_WAIT_MS;
        let requested = store
            .pending_joins(since)?
            .iter()
            .any(|p| p.group == link.group);
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        Ok(GroupLinkPreview {
            group_id: hex(&link.group),
            name: link.name.clone(),
            member_count: link.members as u32,
            approval: link.approval,
            admin: ctx.profile(&link.admin)?,
            expires_at: link.expires_ms,
            expired: link.expired_at(hop_proto::now_ms()),
            state: if member {
                GroupJoinState::Member
            } else if requested {
                GroupJoinState::Requested
            } else {
                GroupJoinState::None
            },
        })
    }

    /// 0.8: asks to join the group a link is for: a `JoinRequest` sealed for
    /// the admins the link names, handed to them directly. Returns
    /// `Requested` (an admin, or an admin's phone, adds me later) or
    /// `Member` if I am in already.
    pub fn join_group_by_link(&self, code: String) -> Result<GroupJoinState, HopError> {
        let (link, token) = GroupLink::decode(&code)?;
        let me = self.inner.me;
        if self
            .store()
            .group_state(&link.group)?
            .is_some_and(|s| s.is_member(&me))
        {
            return Ok(GroupJoinState::Member);
        }
        if link.admins.contains(&me) {
            return Err(HopError::invalid("this is your own group's link"));
        }
        if link.expired_at(hop_proto::now_ms()) {
            return Err(HopError::invalid("this group link has expired"));
        }
        if self.store().is_blocked(&link.admin)? {
            return Err(HopError::invalid(
                "you blocked the person who made this link",
            ));
        }
        let admins: Vec<PublicKey> = link.admins.clone();
        // The admins' phones find mine by node id; the creating admin's relay
        // is a hint for reaching it (never IP addresses).
        if let Some(url) = &link.relay_url {
            let hint = InviteAddr {
                relay_url: Some(url.clone()),
                direct: Vec::new(),
            };
            self.with_net(|net| net.add_peer_addr(link.admin, &hint));
        }
        let msg = self.send_group(
            link.group,
            0,
            GroupBody::JoinRequest(token.clone()),
            &admins,
        )?;
        self.store()
            .add_pending_join(&link.group, &token, &msg.id, msg.ts)?;
        self.with_net(|net| {
            net.refresh();
            for a in &admins {
                net.dial_now(*a);
            }
        });
        Ok(GroupJoinState::Requested)
    }

    /// 0.8: stops waiting to join a group (this phone stops reaching its
    /// admins). An admin who already has the request may still add me.
    pub fn cancel_group_join(&self, group_id: String) -> Result<(), HopError> {
        let gid = parse_group(&group_id)?;
        self.store().remove_pending_join(&gid)?;
        Ok(())
    }

    /// 0.8: groups I asked to join and am not in yet, newest first.
    pub fn pending_group_joins(&self) -> Result<Vec<PendingGroupJoinView>, HopError> {
        let since = hop_proto::now_ms() - JOIN_WAIT_MS;
        Ok(self
            .store()
            .pending_joins(since)?
            .into_iter()
            .map(|p| PendingGroupJoinView {
                group_id: hex(&p.group),
                name: p.link.name,
                approval: p.link.approval,
                requested_at: p.at,
            })
            .collect())
    }

    /// 0.8: people waiting to join a group I am an admin of, oldest first
    /// (empty if I am not an admin).
    pub fn group_join_requests(
        &self,
        group_id: String,
    ) -> Result<Vec<GroupJoinRequestView>, HopError> {
        let gid = parse_group(&group_id)?;
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let mut out = Vec::new();
        for r in store.join_requests(&gid)? {
            out.push(GroupJoinRequestView {
                group_id: group_id.clone(),
                from: ctx.profile(&r.from)?,
                ts: r.ts,
            });
        }
        Ok(out)
    }

    /// 0.8: approves a join request (admins): adds the person the normal
    /// way, so they get the group like anyone added.
    pub fn approve_group_join(&self, group_id: String, feed: String) -> Result<(), HopError> {
        let (gid, s) = self.admin_group(&group_id)?;
        let who = parse_feed(&feed)?;
        if s.is_member(&who) {
            return Ok(());
        }
        if !self
            .store()
            .join_requests(&gid)?
            .iter()
            .any(|r| r.from == who)
        {
            return Err(HopError::NotFound);
        }
        self.add_to_group(gid, &s, vec![who])
    }

    /// 0.8: declines a join request (admins). Only hidden on this phone;
    /// nothing is sent. A new request from them shows again.
    pub fn decline_group_join(&self, group_id: String, feed: String) -> Result<(), HopError> {
        let (gid, _) = self.admin_group(&group_id)?;
        let who = parse_feed(&feed)?;
        let mut store = self.store();
        for r in store.join_requests(&gid)? {
            if r.from == who {
                store.decline_join_request(&gid, &r.id)?;
            }
        }
        drop(store);
        self.emit(vec![HopEvent::GroupsChanged { group_id }]);
        Ok(())
    }
}
