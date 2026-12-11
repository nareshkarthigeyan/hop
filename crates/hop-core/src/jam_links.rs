//! jam (#130): links to a Jam, `https://hop.nareshkarthigeyan.com/j#hopj1.…`.
//!
//! The link (`hop_proto::jam_link`) names the room, who shared it and a
//! random id; it carries no room token and no IP address. Opening it asks
//! the sharer's phone: the opener sends the id as an invite accept
//! (`Frame::AcceptInvite`), and the sharer's phone ([`HopNode::jam_link_knock`])
//! looks at its links and the room it is in right then. If the id is its
//! newest link for that room, it is still in the room, the room is public and
//! it may still share it, it follows the opener and confirms (so the two are
//! friends once the opener follows back) and posts the room's invite card to
//! their private chat; the opener joins with that card like any other.
//! Otherwise it says why (`Frame::InviteDeclined`): the Jam ended, it is
//! private, or the link no longer works.
//!
//! A phone keeps its last [`MAX_LINKS`] links (room, id, state) in the store,
//! so it can answer after an app restart too. A room that goes private closes
//! its links for good: back to public, sharing makes a fresh one.

use std::time::{Duration, Instant};

use hop_net::NetEvent;
use hop_net::jam::JamSnapshot;
use hop_proto::chat::ChatBody;
use hop_proto::jam::RoomId;
use hop_proto::jam_link::{JamLink, LinkId, LinkRefusal, relay_url_ok};
use hop_proto::jam_room::RoomKind;
use hop_proto::keys::random_bytes;
use hop_proto::message::MAX_DISPLAY_NAME_CHARS;
use hop_proto::{Content, InviteAddr, PublicKey};
use hop_store::ChatKey;
use tokio::sync::broadcast::error::RecvError;

use crate::chat::chat_id;
use crate::jam::{JamView, clip};
use crate::node::{HopNode, lock};
use crate::types::{HopError, ProfileView};
use crate::views::{Ctx, hex};

/// Where my links are kept: `room ‖ id ‖ state`, oldest first.
const LINKS_META: &str = "jam.links";
const ENTRY: usize = 33;
/// Links remembered (a phone answers for these, the rest are unknown).
const MAX_LINKS: usize = 16;
/// How long the opener waits for the sharer's phone to answer.
const KNOCK_WAIT: Duration = Duration::from_secs(30);
/// And then for the invite card.
const CARD_WAIT: Duration = Duration::from_secs(30);
/// Cards looked at in our private chat for one from this knock.
const CARD_LOOK: usize = 20;

const UNREACHABLE: &str = "couldn't reach the person who shared this link. Try again in a moment";

/// What a Jam link says, checked on this phone, before joining.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct JamLinkPreview {
    /// 32 hex characters.
    pub room: String,
    pub title: String,
    /// Who shared it (with the name the link gives when this phone has none).
    pub from: ProfileView,
    /// We are friends already: joining doesn't add anyone.
    pub friends: bool,
    /// I am in this room now.
    pub joined: bool,
}

/// One of my links.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct LinkEntry {
    pub(crate) room: RoomId,
    pub(crate) id: LinkId,
    pub(crate) state: LinkState,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum LinkState {
    Live,
    /// The room ended while I was in it.
    Ended,
    /// The room went private while I was in it.
    Closed,
}

impl LinkState {
    fn byte(self) -> u8 {
        match self {
            LinkState::Live => 0,
            LinkState::Ended => 1,
            LinkState::Closed => 2,
        }
    }

    fn of(b: u8) -> LinkState {
        match b {
            0 => LinkState::Live,
            1 => LinkState::Ended,
            _ => LinkState::Closed,
        }
    }
}

/// What my phone does with a knock.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Knock {
    /// Not one of my links: say nothing.
    Unknown,
    LetIn,
    Refuse(LinkRefusal),
}

/// Where I stand in the room I'm in, for a knock.
pub(crate) struct Here {
    pub(crate) room: RoomId,
    pub(crate) private: bool,
    /// I may share it, private aside ([`can_share`]).
    pub(crate) may_share: bool,
}

/// #130: may I share a link to the room in `snap`? It must be public, and I
/// must control the player or it must be a personal Jam that lets friends join.
pub(crate) fn can_share(snap: &JamSnapshot, me: &PublicKey) -> bool {
    !snap.modes.private && may_share(snap, me)
}

fn may_share(snap: &JamSnapshot, me: &PublicKey) -> bool {
    snap.control.can_control(&me.0, &snap.host.0)
        || matches!(
            snap.kind,
            RoomKind::Personal {
                friends_can_join: true
            }
        )
}

/// The answer to a knock with `id`, from my `links` (oldest first), the room
/// I'm in, and whether I saw `room` end.
pub(crate) fn decide(
    links: &[LinkEntry],
    id: &LinkId,
    here: Option<&Here>,
    seen_end: impl Fn(&RoomId) -> bool,
) -> Knock {
    let Some(pos) = links.iter().position(|l| l.id == *id) else {
        return Knock::Unknown;
    };
    let l = links[pos];
    if l.state == LinkState::Ended || seen_end(&l.room) {
        return Knock::Refuse(LinkRefusal::Ended);
    }
    let Some(here) = here.filter(|h| h.room == l.room) else {
        // I left it (or it went on without me): I can't vouch for it.
        return Knock::Refuse(LinkRefusal::Closed);
    };
    if here.private {
        return Knock::Refuse(LinkRefusal::Private);
    }
    let newest = !links[pos + 1..].iter().any(|o| o.room == l.room);
    if l.state == LinkState::Closed || !newest || !here.may_share {
        return Knock::Refuse(LinkRefusal::Closed);
    }
    Knock::LetIn
}

fn parse_links(raw: &[u8]) -> Vec<LinkEntry> {
    raw.as_chunks::<ENTRY>()
        .0
        .iter()
        .map(|c| {
            let (room, rest) = c.split_first_chunk::<16>().expect("33 bytes");
            let (id, state) = rest.split_first_chunk::<16>().expect("17 bytes");
            LinkEntry {
                room: *room,
                id: *id,
                state: LinkState::of(state[0]),
            }
        })
        .collect()
}

fn refusal_text(r: LinkRefusal) -> &'static str {
    match r {
        LinkRefusal::Ended => "this Jam has ended",
        LinkRefusal::Private => hop_net::jam::JAM_PRIVATE,
        LinkRefusal::Closed => "this link doesn't work anymore. Ask for a new one",
    }
}

impl HopNode {
    fn links(&self) -> Vec<LinkEntry> {
        match self.store().meta_get(LINKS_META) {
            Ok(Some(raw)) => parse_links(&raw),
            _ => Vec::new(),
        }
    }

    fn save_links(&self, links: &[LinkEntry]) {
        let keep = &links[links.len().saturating_sub(MAX_LINKS)..];
        let mut raw = Vec::with_capacity(keep.len() * ENTRY);
        for l in keep {
            raw.extend_from_slice(&l.room);
            raw.extend_from_slice(&l.id);
            raw.push(l.state.byte());
        }
        if let Err(e) = self.store().meta_set(LINKS_META, &raw) {
            tracing::debug!("jam: could not keep the link: {e}");
        }
    }

    /// `room` ended while I was in it: its links say so from now on.
    pub(crate) fn links_ended(&self, room: RoomId) {
        self.set_links(room, LinkState::Ended);
    }

    /// `room` is private (I'm in it): its links stop for good.
    pub(crate) fn links_closed(&self, room: RoomId) {
        self.set_links(room, LinkState::Closed);
    }

    /// Moves `room`'s live links to `to` (an ended link stays ended).
    fn set_links(&self, room: RoomId, to: LinkState) {
        let mut links = self.links();
        let mut changed = false;
        for l in links.iter_mut().filter(|l| l.room == room) {
            if l.state != to && l.state != LinkState::Ended {
                l.state = to;
                changed = true;
            }
        }
        if changed {
            self.save_links(&links);
        }
    }

    /// Someone sent an invite nonce that isn't one of my invites (event pump):
    /// if it is one of my Jam links, let them in or say why not.
    pub(crate) fn jam_link_knock(&self, peer: PublicKey, nonce: [u8; 16]) {
        let links = self.links();
        if !links.iter().any(|l| l.id == nonce) {
            return;
        }
        let snap = self.with_net(|n| n.jam_snapshot()).flatten();
        let (current, ended) = {
            let jam = lock(&self.inner.jam);
            (jam.current.clone(), jam.ended.clone())
        };
        let me = self.inner.me;
        let here = snap
            .as_ref()
            .filter(|s| current.as_ref().is_some_and(|c| c.room == s.room))
            .map(|s| Here {
                room: s.room,
                private: s.modes.private,
                may_share: may_share(s, &me),
            });
        match decide(&links, &nonce, here.as_ref(), |r| ended.contains(r)) {
            Knock::Unknown => {}
            Knock::Refuse(r) => {
                tracing::info!("jam: turned a link down ({r:?})");
                self.with_net(|n| n.decline_invite(peer, nonce, r.code()));
            }
            Knock::LetIn => {
                if self.store().is_blocked(&peer).unwrap_or(true) {
                    return;
                }
                let Some(cur) = current else {
                    return;
                };
                // I follow them and confirm (their phone follows back), then the card.
                self.with_net(|n| n.confirm_invite(peer, nonce));
                let key = ChatKey::Direct(peer);
                if self.link_card(&key, &me, &cur.room).is_some() {
                    return;
                }
                if let Err(e) = self.send_chat_body(&key, ChatBody::JamInvite(cur.invite)) {
                    tracing::debug!("jam: could not send the card for a link: {e}");
                }
            }
        }
    }

    /// A card for `room` by `author` among the newest in `key`: its message id.
    fn link_card(&self, key: &ChatKey, author: &PublicKey, room: &RoomId) -> Option<String> {
        let items = self.store().chat_timeline(key).ok()?;
        items
            .iter()
            .rev()
            .take(CARD_LOOK)
            .find(|i| i.author == *author && i.jam.as_ref().is_some_and(|j| j.room == *room))
            .map(|i| i.id.to_msg_id())
    }

    fn decode_link(code: &str) -> Result<JamLink, HopError> {
        JamLink::decode(code).map_err(|e| match e {
            hop_proto::ProtoError::Invalid(m) => HopError::invalid(m),
            e => HopError::invalid(e.to_string()),
        })
    }
}

#[uniffi::export]
impl HopNode {
    /// #130: the link code (`hopj1.…`) to the Jam I am in. The same one each
    /// time, until `fresh` makes a new one and the old one stops working.
    /// The room must be public and I must be allowed to share it.
    pub fn jam_share_link(&self, fresh: bool) -> Result<String, HopError> {
        let snap = self
            .with_net(|n| n.jam_snapshot())
            .flatten()
            .ok_or_else(|| HopError::invalid("you are not in a Jam"))?;
        let me = self.inner.me;
        if snap.modes.private {
            return Err(HopError::invalid("make the Jam public to share a link"));
        }
        if !can_share(&snap, &me) {
            return Err(HopError::invalid(
                "only people who can control the Jam can share a link",
            ));
        }
        let mut links = self.links();
        let id = match links.iter().rev().find(|l| l.room == snap.room) {
            Some(l) if !fresh && l.state == LinkState::Live => l.id,
            _ => {
                let mut id = [0u8; 16];
                random_bytes(&mut id);
                links.push(LinkEntry {
                    room: snap.room,
                    id,
                    state: LinkState::Live,
                });
                self.save_links(&links);
                id
            }
        };
        let name = {
            let store = self.store();
            let blobs = self.blobs();
            let p = Ctx::new(&store, &blobs)?.profile(&me)?;
            let n = clip(
                p.display_name.as_deref().unwrap_or_default(),
                MAX_DISPLAY_NAME_CHARS,
            );
            if n.is_empty() { p.generated_name } else { n }
        };
        let relay_url = self
            .with_net(|n| n.my_addr().relay_url)
            .flatten()
            .filter(|u| relay_url_ok(u));
        let link = JamLink {
            from: me,
            room: snap.room,
            id,
            title: snap.title.clone(),
            name,
            relay_url,
        };
        Ok(JamLink::code(&link.sign(&self.inner.identity)?))
    }

    /// #130: what a Jam link says (checked here; nothing is sent).
    pub fn jam_link_preview(&self, code: String) -> Result<JamLinkPreview, HopError> {
        let link = Self::decode_link(&code)?;
        let friends = self.my_friends()?.contains(&link.from);
        let joined = lock(&self.inner.jam)
            .current
            .as_ref()
            .is_some_and(|c| c.room == link.room);
        let store = self.store();
        let blobs = self.blobs();
        let mut from = Ctx::new(&store, &blobs)?.profile(&link.from)?;
        if from.display_name.as_deref().is_none_or(str::is_empty) {
            from.display_name = Some(link.name.clone());
        }
        Ok(JamLinkPreview {
            room: hex(&link.room),
            title: link.title,
            from,
            friends,
            joined,
        })
    }

    /// #130: joins through a Jam link. Asks the phone of whoever shared it,
    /// which (if the link still works) follows me, confirms and sends the
    /// room's invite card to our private chat; I follow back (so we are
    /// friends) and join with the card. Blocks up to about a minute.
    pub fn jam_join_link(&self, code: String) -> Result<JamView, HopError> {
        let link = Self::decode_link(&code)?;
        let me = self.inner.me;
        let from = link.from;
        if let Some(snap) = self.with_net(|n| n.jam_snapshot()).flatten() {
            if snap.room == link.room {
                return self
                    .jam_current()?
                    .ok_or_else(|| HopError::invalid("the Jam closed"));
            }
            return Err(HopError::invalid("leave your Jam first"));
        }
        if from == me {
            return Err(HopError::invalid("this is your own Jam link"));
        }
        if self.store().is_blocked(&from)? {
            return Err(HopError::invalid("you blocked this person"));
        }
        let key = ChatKey::Direct(from);
        self.store().add_pending_accept(&from, &link.id)?;
        let forget = || {
            let _ = self.store().remove_pending_accept(&from, &link.id);
        };
        let rx = self.with_net(|net| {
            let rx = net.subscribe();
            net.add_peer_addr(
                from,
                &InviteAddr {
                    relay_url: link.relay_url.clone(),
                    direct: Vec::new(),
                },
            );
            net.refresh();
            net.accept_invite(from, link.id);
            rx
        });
        let Some(mut rx) = rx else {
            forget();
            return Err(HopError::Network {
                msg: "not started".into(),
            });
        };
        let start = Instant::now();
        let mut confirmed = false;
        let mut look = false;
        let card = loop {
            if look {
                look = false;
                if let Some(id) = self.link_card(&key, &from, &link.room) {
                    break id;
                }
            }
            let waited = start.elapsed();
            if (!confirmed && waited >= KNOCK_WAIT) || waited >= KNOCK_WAIT + CARD_WAIT {
                forget();
                return Err(HopError::invalid(UNREACHABLE));
            }
            let got = self.block_on(async {
                tokio::time::timeout(Duration::from_millis(500), rx.recv()).await
            });
            match got {
                Ok(Ok(NetEvent::InviteConfirmed { inviter })) if inviter == from => {
                    confirmed = true;
                    look = true;
                    self.follow_back(&from)?;
                }
                Ok(Ok(NetEvent::InviteDeclined {
                    inviter,
                    nonce,
                    reason,
                })) if inviter == from && nonce == link.id => {
                    return Err(HopError::invalid(refusal_text(LinkRefusal::of(reason))));
                }
                Ok(Ok(NetEvent::Ingested(items))) => {
                    look |= items.iter().any(|i| i.author == from);
                }
                // Missed events: look at the chat.
                Ok(Err(RecvError::Lagged(_))) | Err(_) => look |= confirmed,
                Ok(Err(RecvError::Closed)) => {
                    forget();
                    return Err(HopError::Network {
                        msg: "the network stopped".into(),
                    });
                }
                Ok(Ok(_)) => {}
            }
        };
        // Their card came: they let me in (a lost confirmation doesn't matter).
        forget();
        self.follow_back(&from)?;
        self.jam_join(chat_id(&key), card)
    }
}

impl HopNode {
    /// Follows `who` unless I do already (joining through their link makes us friends).
    fn follow_back(&self, who: &PublicKey) -> Result<(), HopError> {
        if !self.store().follows(&self.inner.me, who)? {
            self.publish(Content::Follow { feed: *who })?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(room: u8, id: u8) -> LinkEntry {
        LinkEntry {
            room: [room; 16],
            id: [id; 16],
            state: LinkState::Live,
        }
    }

    fn here(room: u8) -> Here {
        Here {
            room: [room; 16],
            private: false,
            may_share: true,
        }
    }

    #[test]
    fn a_knock_with_my_newest_link_of_the_room_i_am_in_gets_in() {
        let links = [entry(1, 10), entry(2, 20)];
        assert_eq!(
            decide(&links, &[20; 16], Some(&here(2)), |_| false),
            Knock::LetIn
        );
    }

    #[test]
    fn unknown_ids_get_no_answer() {
        let links = [entry(1, 10)];
        assert_eq!(
            decide(&links, &[99; 16], Some(&here(1)), |_| false),
            Knock::Unknown
        );
    }

    #[test]
    fn a_new_link_turns_the_old_one_off() {
        let links = [entry(1, 10), entry(1, 11)];
        assert_eq!(
            decide(&links, &[10; 16], Some(&here(1)), |_| false),
            Knock::Refuse(LinkRefusal::Closed)
        );
        assert_eq!(
            decide(&links, &[11; 16], Some(&here(1)), |_| false),
            Knock::LetIn
        );
    }

    #[test]
    fn an_ended_jam_says_so() {
        let mut links = [entry(1, 10)];
        assert_eq!(
            decide(&links, &[10; 16], None, |r| *r == [1; 16]),
            Knock::Refuse(LinkRefusal::Ended)
        );
        // Also after a restart, from what was kept.
        links[0].state = LinkState::Ended;
        assert_eq!(
            decide(&links, &[10; 16], None, |_| false),
            Knock::Refuse(LinkRefusal::Ended)
        );
    }

    #[test]
    fn private_left_or_no_longer_allowed_is_refused() {
        let links = [entry(1, 10)];
        let mut h = here(1);
        h.private = true;
        assert_eq!(
            decide(&links, &[10; 16], Some(&h), |_| false),
            Knock::Refuse(LinkRefusal::Private)
        );
        assert_eq!(
            decide(&links, &[10; 16], None, |_| false),
            Knock::Refuse(LinkRefusal::Closed)
        );
        assert_eq!(
            decide(&links, &[10; 16], Some(&here(2)), |_| false),
            Knock::Refuse(LinkRefusal::Closed)
        );
        let mut h = here(1);
        h.may_share = false;
        assert_eq!(
            decide(&links, &[10; 16], Some(&h), |_| false),
            Knock::Refuse(LinkRefusal::Closed)
        );
    }

    #[test]
    fn a_room_that_went_private_keeps_its_old_links_off() {
        let mut links = [entry(1, 10)];
        links[0].state = LinkState::Closed;
        let mut h = here(1);
        h.private = true;
        assert_eq!(
            decide(&links, &[10; 16], Some(&h), |_| false),
            Knock::Refuse(LinkRefusal::Private)
        );
        // Public again: still off (sharing makes a fresh one).
        assert_eq!(
            decide(&links, &[10; 16], Some(&here(1)), |_| false),
            Knock::Refuse(LinkRefusal::Closed)
        );
    }

    #[test]
    fn links_are_kept_as_bytes() {
        let mut e = entry(3, 4);
        e.state = LinkState::Closed;
        let mut raw = Vec::new();
        raw.extend_from_slice(&e.room);
        raw.extend_from_slice(&e.id);
        raw.push(2);
        raw.extend_from_slice(&[9; 5]); // a torn tail is dropped
        assert_eq!(parse_links(&raw), vec![e]);
    }
}
