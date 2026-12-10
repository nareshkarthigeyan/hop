//! profile: link lists (#106).
//!
//! The records live in `hop_proto::profile_ext` (extension variants 50 to
//! 59); this is their `HopNode` API.

use hop_proto::profile_ext::{self, ProfileLink};
use hop_proto::{Content, PublicKey};

use crate::node::HopNode;
use crate::types::HopError;

fn parse_feed(s: &str) -> Result<PublicKey, HopError> {
    PublicKey::parse(s.trim()).map_err(|_| HopError::invalid(format!("not a feed id: {s}")))
}

/// One link on a profile. An empty `title` means the app shows the site's own
/// label (from the address).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ProfileLinkView {
    pub url: String,
    pub title: String,
}

impl From<ProfileLink> for ProfileLinkView {
    fn from(l: ProfileLink) -> Self {
        ProfileLinkView {
            url: l.url,
            title: l.title,
        }
    }
}

#[uniffi::export]
impl HopNode {
    /// Publishes my link list (#106): at most 10 links, each `https`, `http`,
    /// `mailto` or `upi`, at most 512 bytes, with an optional title of at most
    /// 40 characters. Titles are trimmed. An empty list clears it. Publishes
    /// only when the list changes. Public: anyone who holds my feed sees it.
    pub fn set_profile_links(&self, links: Vec<ProfileLinkView>) -> Result<(), HopError> {
        let links: Vec<ProfileLink> = links
            .into_iter()
            .map(|l| ProfileLink {
                url: l.url.trim().to_string(),
                title: l.title.trim().to_string(),
            })
            .collect();
        profile_ext::validate_links(&links)?;
        if self.store().profile_links(&self.inner.me)? != links {
            self.publish(Content::ProfileLinks { links })?;
        }
        Ok(())
    }

    /// `feed`'s latest link list, in their order (empty if none).
    pub fn profile_links(&self, feed: String) -> Result<Vec<ProfileLinkView>, HopError> {
        let pk = parse_feed(&feed)?;
        Ok(self
            .store()
            .profile_links(&pk)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
}
