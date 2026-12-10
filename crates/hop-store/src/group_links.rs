//! groups (0.8): invite links, on this phone. The group's current link and
//! its join requests come from replaying the group (`groups.rs`); this file
//! keeps what is local: the groups I asked to join, and requests I declined.

use hop_proto::group::GroupId;
use hop_proto::group_link::GroupLink;
use hop_proto::{MsgId, PublicKey};
use rusqlite::params;

use crate::groups::JoinRequest;
use crate::{Result, Store, col_hash};

/// A group I asked to join through a link, not in yet.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PendingJoin {
    pub group: GroupId,
    pub link: GroupLink,
    pub token: Vec<u8>,
    /// My `JoinRequest` message.
    pub request: MsgId,
    pub at: i64,
}

impl Store {
    /// Remembers that I asked to join `group` (replacing an earlier ask).
    pub fn add_pending_join(
        &mut self,
        group: &GroupId,
        token: &[u8],
        request: &MsgId,
        at: i64,
    ) -> Result<()> {
        self.conn.execute(
            "INSERT OR REPLACE INTO pending_group_joins (grp, token, request, at)
             VALUES (?1, ?2, ?3, ?4)",
            params![&group[..], token, &request.0[..], at],
        )?;
        Ok(())
    }

    /// Gives up waiting to join `group`.
    pub fn remove_pending_join(&mut self, group: &GroupId) -> Result<()> {
        self.conn.execute(
            "DELETE FROM pending_group_joins WHERE grp = ?1",
            [&group[..]],
        )?;
        Ok(())
    }

    /// Groups I asked to join since `since` (ms), newest first.
    pub fn pending_joins(&self, since: i64) -> Result<Vec<PendingJoin>> {
        let mut st = self.conn.prepare_cached(
            "SELECT grp, token, request, at FROM pending_group_joins WHERE at >= ?1
             ORDER BY at DESC",
        )?;
        let rows = st.query_map([since], |r| {
            Ok((
                r.get::<_, Vec<u8>>(0)?,
                r.get::<_, Vec<u8>>(1)?,
                col_hash(r, 2)?,
                r.get::<_, i64>(3)?,
            ))
        })?;
        let mut out = Vec::new();
        for row in rows {
            let (grp, token, request, at) = row?;
            let (Ok(group), Ok(link)) =
                (GroupId::try_from(grp.as_slice()), GroupLink::verify(&token))
            else {
                continue;
            };
            out.push(PendingJoin {
                group,
                link,
                token,
                request,
                at,
            });
        }
        Ok(out)
    }

    /// Admins to reach for my pending joins since `since` (dial candidates).
    pub fn pending_join_admins(&self, since: i64) -> Result<Vec<PublicKey>> {
        let mut out: Vec<PublicKey> = Vec::new();
        for p in self.pending_joins(since)? {
            for a in p.link.admins {
                if a != self.my_pk && !out.contains(&a) {
                    out.push(a);
                }
            }
        }
        Ok(out)
    }

    /// My join requests (raw messages) for groups whose link names `peer` as
    /// an admin, since `since`: handed to `peer` directly, since it does not
    /// replicate my feed.
    pub fn pending_join_hints_for(&self, peer: &PublicKey, since: i64) -> Result<Vec<Vec<u8>>> {
        let mut out = Vec::new();
        for p in self.pending_joins(since)? {
            if p.link.admins.contains(peer)
                && let Some(m) = self.message(&p.request)?
            {
                out.push(m.raw);
            }
        }
        Ok(out)
    }

    /// Join requests for `group` waiting for an admin, minus those I
    /// declined on this phone. Empty unless I am an admin.
    pub fn join_requests(&self, group: &GroupId) -> Result<Vec<JoinRequest>> {
        let Some(s) = self.group_state(group)? else {
            return Ok(Vec::new());
        };
        if !s.is_admin(&self.my_pk) {
            return Ok(Vec::new());
        }
        let mut st = self
            .conn
            .prepare_cached("SELECT 1 FROM declined_group_joins WHERE grp = ?1 AND request = ?2")?;
        let mut out = Vec::new();
        for r in s.join_requests {
            if !st.exists(params![&group[..], &r.id.0[..]])? && !self.is_blocked(&r.from)? {
                out.push(r);
            }
        }
        Ok(out)
    }

    /// Hides a join request on this phone. A new request from the same
    /// person (a new message) shows again.
    pub fn decline_join_request(&mut self, group: &GroupId, request: &MsgId) -> Result<()> {
        self.conn.execute(
            "INSERT OR IGNORE INTO declined_group_joins (grp, request) VALUES (?1, ?2)",
            params![&group[..], &request.0[..]],
        )?;
        Ok(())
    }
}
