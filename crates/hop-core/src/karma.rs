//! Karma (`hop_store::karma`): points for public, signed activity, computed
//! on this phone from the messages it holds. No wire format: every phone
//! applies the same rules to the same signed messages.

use hop_proto::{ContentKind, PublicKey, now_ms};
use hop_store::karma as k;

use crate::node::HopNode;
use crate::types::{HopError, HopEvent};

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum KarmaTier {
    Bronze,
    Silver,
    Gold,
    Platinum,
    Diamond,
}

impl From<k::Tier> for KarmaTier {
    fn from(t: k::Tier) -> Self {
        match t {
            k::Tier::Bronze => KarmaTier::Bronze,
            k::Tier::Silver => KarmaTier::Silver,
            k::Tier::Gold => KarmaTier::Gold,
            k::Tier::Platinum => KarmaTier::Platinum,
            k::Tier::Diamond => KarmaTier::Diamond,
        }
    }
}

/// What earned the points of one breakdown line.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum KarmaKind {
    TextPost,
    MediaPost,
    Reply,
    Like,
    /// A repost or a quote.
    Share,
    ActiveDay,
    Friend,
    ProfilePhoto,
    Name,
    LikeReceived,
    ReplyReceived,
    ShareReceived,
    /// Someone joined through my invite and is my friend.
    InvitedFriend,
}

impl From<k::KarmaKind> for KarmaKind {
    fn from(v: k::KarmaKind) -> Self {
        match v {
            k::KarmaKind::TextPost => KarmaKind::TextPost,
            k::KarmaKind::MediaPost => KarmaKind::MediaPost,
            k::KarmaKind::Reply => KarmaKind::Reply,
            k::KarmaKind::Like => KarmaKind::Like,
            k::KarmaKind::Share => KarmaKind::Share,
            k::KarmaKind::ActiveDay => KarmaKind::ActiveDay,
            k::KarmaKind::Friend => KarmaKind::Friend,
            k::KarmaKind::InvitedFriend => KarmaKind::InvitedFriend,
            k::KarmaKind::ProfilePhoto => KarmaKind::ProfilePhoto,
            k::KarmaKind::Name => KarmaKind::Name,
            k::KarmaKind::LikeReceived => KarmaKind::LikeReceived,
            k::KarmaKind::ReplyReceived => KarmaKind::ReplyReceived,
            k::KarmaKind::ShareReceived => KarmaKind::ShareReceived,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct KarmaLine {
    pub kind: KarmaKind,
    /// Actions that earned points.
    pub count: u32,
    pub points: u64,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct KarmaView {
    pub feed: String,
    pub total: u64,
    pub tier: KarmaTier,
    /// Kinds that earned something, doing first, then received.
    pub breakdown: Vec<KarmaLine>,
    pub received_total: u64,
    /// Earned by actions dated today (UTC).
    pub today_points: u64,
    pub next_tier: Option<KarmaTier>,
    /// 0 at the top tier.
    pub points_to_next: u64,
}

/// For lists: just the number and the tier.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct KarmaBrief {
    pub feed: String,
    pub total: u64,
    pub tier: KarmaTier,
}

fn view(feed: &PublicKey, v: k::Karma) -> KarmaView {
    KarmaView {
        feed: feed.to_feed_id(),
        total: v.total,
        tier: v.tier.into(),
        breakdown: v
            .breakdown
            .into_iter()
            .map(|(kind, count, points)| KarmaLine {
                kind: kind.into(),
                count,
                points,
            })
            .collect(),
        received_total: v.received_total,
        today_points: v.today_points,
        next_tier: v.next_tier.map(Into::into),
        points_to_next: v.points_to_next,
    }
}

/// Content that can change someone's karma.
pub(crate) fn affects_karma(kind: ContentKind) -> bool {
    matches!(
        kind,
        ContentKind::Post
            | ContentKind::Like
            | ContentKind::Unlike
            | ContentKind::Repost
            | ContentKind::Delete
            | ContentKind::Follow
            | ContentKind::Profile
            | ContentKind::Photo
            | ContentKind::Invite
            | ContentKind::Joined
    )
}

impl HopNode {
    /// `HopEvent::KarmaChanged` if my total moved since the last check.
    pub(crate) fn karma_event(&self) -> Option<HopEvent> {
        if self.inner.opts.is_pub {
            return None; // nobody looks at a pub's karma; skip the work
        }
        let (previous, total) = match self.store().my_karma_change() {
            Ok(change) => change?,
            Err(e) => {
                tracing::warn!("karma: {e}");
                return None;
            }
        };
        Some(HopEvent::KarmaChanged {
            total,
            previous,
            tier: k::Tier::for_total(total).into(),
            previous_tier: k::Tier::for_total(previous).into(),
        })
    }
}

#[uniffi::export]
impl HopNode {
    /// Kotlin: `karma`. Someone's karma as computed from what this phone
    /// holds (exact for me, partial for far-away feeds).
    pub fn karma(&self, feed: String) -> Result<KarmaView, HopError> {
        let pk = PublicKey::parse(&feed).map_err(|_| HopError::invalid("bad feed id"))?;
        let v = self.store().karma(&pk, now_ms())?;
        Ok(view(&pk, v))
    }

    /// Kotlin: `myPostLimit`. The longest post I may write right now, which
    /// grows with my karma tier (Bronze keeps the limit every node has always
    /// taken, Diamond writes the longest). The composer counts against this.
    pub fn my_post_limit(&self) -> Result<u32, HopError> {
        Ok(self.post_limit_of(&self.inner.me)? as u32)
    }

    /// Kotlin: `postLimitFor`. The same for someone else, from the karma this
    /// phone can see. Used to show a post the way its author wrote it.
    pub fn post_limit_for(&self, feed: String) -> Result<u32, HopError> {
        let pk = PublicKey::parse(&feed).map_err(|_| HopError::invalid("bad feed id"))?;
        Ok(self.post_limit_of(&pk)? as u32)
    }

    /// Kotlin: `karmaMany`. Totals and tiers for lists, in the given order,
    /// cached until new messages arrive. At most 500 feeds; ids that do not
    /// parse are skipped.
    pub fn karma_many(&self, feeds: Vec<String>) -> Result<Vec<KarmaBrief>, HopError> {
        let pks: Vec<PublicKey> = feeds
            .iter()
            .filter_map(|f| PublicKey::parse(f).ok())
            .take(k::MAX_BATCH)
            .collect();
        let totals = self.store().karma_totals(&pks)?;
        Ok(pks
            .iter()
            .zip(totals)
            .map(|(pk, total)| KarmaBrief {
                feed: pk.to_feed_id(),
                total,
                tier: k::Tier::for_total(total).into(),
            })
            .collect())
    }
}

impl HopNode {
    /// The longest post `feed` may write, from the karma this phone can see.
    ///
    /// Karma is a partial view of anyone far away, so this is never used to
    /// judge a message that arrives: a reader who has less of the author's
    /// feed would compute a lower tier and reject a post the author was
    /// entitled to write, breaking their chain. Receiving holds to the one
    /// global limit; the tier only governs what this phone writes.
    pub(crate) fn post_limit_of(&self, feed: &PublicKey) -> Result<usize, HopError> {
        let total = self.store().karma(feed, now_ms())?.total;
        Ok(k::Tier::for_total(total).post_limit())
    }
}
