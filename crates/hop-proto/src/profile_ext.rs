//! Profile extension content (profile lane): extension variants 50 to 59.
//!
//! These ride the 0.2 extension envelope like every other `Ext` variant, but
//! with explicit indices: `EXT_TAG ‖ varint(index) ‖ postcard(body)`. That is
//! byte for byte what postcard writes for an `Ext` variant at that index, so
//! a version that one day lists them in `Ext` reads the same bytes. Keeping
//! them out of the positional `Ext` enum leaves 12 to 49 free for other work.
//!
//! Versions that know only `Ext` 0 to 11 fail to decode index 50 and up, so
//! the message stays an opaque `Dm`: valid, stored, relayed, chain intact,
//! and shown nowhere.
//!
//! | index | content | |
//! |---|---|---|
//! | 50 | [`crate::Content::ProfileLinks`] | public link list (#106) |
//! | 51 | [`crate::Content::FriendKeys`] | epoch keys for friends (`crate::friend_keys`) |
//! | 52 | [`crate::Content::Birthday`] | birthday sealed to friends (#101) |
//! | 53 | [`crate::Content::ProfilePrivacy`] | public or private profile (#76) |
//! | 54 | [`crate::Content::PrivatePhoto`] | media post sealed to friends (#76) |
//! | 55 | [`crate::Content::PublicGroup`] | a group listed for people around (#97) |

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::message::bad_chars;

/// `Content::ProfileLinks`.
pub const EXT_PROFILE_LINKS: u32 = 50;
/// `Content::FriendKeys`.
pub const EXT_FRIEND_KEYS: u32 = 51;
/// `Content::Birthday`.
pub const EXT_BIRTHDAY: u32 = 52;
/// `Content::ProfilePrivacy`.
pub const EXT_PROFILE_PRIVACY: u32 = 53;
/// `Content::PrivatePhoto`.
pub const EXT_PRIVATE_PHOTO: u32 = 54;
/// `Content::PublicGroup`.
pub const EXT_PUBLIC_GROUP: u32 = 55;
/// The indices this module owns.
pub const EXT_RANGE: std::ops::RangeInclusive<u32> = 50..=59;

/// Most links on a profile.
pub const MAX_PROFILE_LINKS: usize = 10;
/// Longest link, in bytes.
pub const MAX_LINK_URL_BYTES: usize = 512;
/// Longest custom link title, in characters.
pub const MAX_LINK_TITLE_CHARS: usize = 40;
/// Schemes a profile link may use (lowercase). Anything else, `javascript:`
/// and `data:` included, makes the whole list invalid.
pub const LINK_SCHEMES: [&str; 4] = ["https", "http", "mailto", "upi"];

/// One link on a profile. An empty `title` means "use the site's own label".
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProfileLink {
    pub url: String,
    pub title: String,
}

impl ProfileLink {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        let u = &self.url;
        if u.is_empty() || u.len() > MAX_LINK_URL_BYTES {
            return bad("bad link length");
        }
        if u.chars().any(|c| c.is_whitespace() || c.is_control()) || u.contains('\u{FEFF}') {
            return bad("spaces or control characters in link");
        }
        let Some((scheme, rest)) = u.split_once(':') else {
            return bad("link without a scheme");
        };
        let scheme = scheme.to_ascii_lowercase();
        if !LINK_SCHEMES.contains(&scheme.as_str()) || rest.is_empty() {
            return bad("unsupported link scheme");
        }
        if matches!(scheme.as_str(), "https" | "http")
            && rest.strip_prefix("//").is_none_or(|h| h.is_empty())
        {
            return bad("web link without a host");
        }
        let t = &self.title;
        if t.chars().count() > MAX_LINK_TITLE_CHARS || t.contains('\n') || bad_chars(t) {
            return bad("bad link title");
        }
        if t.trim() != t {
            return bad("link title with surrounding spaces");
        }
        Ok(())
    }
}

/// Checks a whole link list: at most [`MAX_PROFILE_LINKS`], each valid, no
/// link twice.
pub fn validate_links(links: &[ProfileLink]) -> Result<(), ProtoError> {
    if links.len() > MAX_PROFILE_LINKS {
        return Err(ProtoError::Invalid("too many profile links".into()));
    }
    for (i, l) in links.iter().enumerate() {
        l.validate()?;
        if links[..i].iter().any(|o| o.url == l.url) {
            return Err(ProtoError::Invalid("the same link twice".into()));
        }
    }
    Ok(())
}

#[derive(Serialize, Deserialize)]
pub(crate) struct LinksBody {
    pub links: Vec<ProfileLink>,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct FriendKeysBody {
    pub envelope: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct BirthdayBody {
    pub epoch: u32,
    pub sealed: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct PrivacyBody {
    pub private: bool,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct PublicGroupBody {
    pub group: crate::group::GroupId,
    pub link: Option<Vec<u8>>,
}

/// A listed group's link must be a valid signed link to that group.
pub fn validate_public_group(
    group: &crate::group::GroupId,
    link: Option<&[u8]>,
) -> Result<(), ProtoError> {
    if let Some(token) = link {
        let l = crate::group_link::GroupLink::verify(token)?;
        if l.group != *group {
            return Err(ProtoError::Invalid(
                "a listed group's link is to another group".into(),
            ));
        }
    }
    Ok(())
}

/// A sealed payload's size: 1 byte up to what fits in a message.
pub fn validate_sealed(bytes: &[u8]) -> Result<(), ProtoError> {
    if bytes.is_empty() || bytes.len() > crate::message::MAX_ENVELOPE_BYTES - 16 {
        return Err(ProtoError::Invalid("bad sealed size".into()));
    }
    Ok(())
}

/// `EXT_TAG ‖ varint(index) ‖ postcard(body)`.
pub(crate) fn envelope<T: Serialize>(index: u32, body: &T) -> Result<Vec<u8>, ProtoError> {
    let mut out = vec![crate::message::EXT_TAG];
    out.extend(postcard::to_allocvec(&index).map_err(|e| ProtoError::Encoding(e.to_string()))?);
    out.extend(postcard::to_allocvec(body).map_err(|e| ProtoError::Encoding(e.to_string()))?);
    if out.len() > crate::message::MAX_ENVELOPE_BYTES {
        return Err(ProtoError::TooLarge);
    }
    Ok(out)
}

/// The extension envelope `content` travels in (the `Dm` envelope on the
/// wire), or `None` if it is plain 0.1 content. For compatibility tests.
pub fn wire_envelope(content: &crate::Content) -> Option<Vec<u8>> {
    match content.to_wire().ok()? {
        crate::message::WireContent::Dm { envelope }
            if envelope.first() == Some(&crate::message::EXT_TAG) =>
        {
            Some(envelope)
        }
        _ => None,
    }
}

/// The body of a whole envelope body (after `EXT_TAG`), with no bytes left.
pub(crate) fn body<T: for<'de> Deserialize<'de>>(bytes: &[u8]) -> Option<T> {
    let (v, rest): (T, &[u8]) = postcard::take_from_bytes(bytes).ok()?;
    rest.is_empty().then_some(v)
}

/// Splits an extension body (after `EXT_TAG`) into its index and the rest,
/// if the index is one of this module's.
pub(crate) fn split(body: &[u8]) -> Option<(u32, &[u8])> {
    let (index, rest): (u32, &[u8]) = postcard::take_from_bytes(body).ok()?;
    EXT_RANGE.contains(&index).then_some((index, rest))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Content, Identity, Message};
    use proptest::prelude::*;

    fn link(url: &str) -> ProfileLink {
        ProfileLink {
            url: url.into(),
            title: String::new(),
        }
    }

    #[test]
    fn links_allow_web_mail_and_upi_only() {
        for ok in [
            "https://github.com/naresh",
            "http://example.com",
            "HTTPS://Example.com/x?y=1#z",
            "mailto:maya@example.com",
            "upi:pay?pa=maya@okbank",
        ] {
            assert!(link(ok).validate().is_ok(), "{ok}");
        }
        for bad in [
            "",
            "javascript:alert(1)",
            "JavaScript:alert(1)",
            "data:text/html,hi",
            "file:///etc/passwd",
            "intent://x#Intent;end",
            "content://x",
            "https://",
            "https:",
            "http:/x",
            "github.com/naresh",
            "https://exa mple.com",
            "https://example.com/\n",
            "https://example.com/\u{0}",
            "mailto:",
        ] {
            assert!(link(bad).validate().is_err(), "{bad:?}");
        }
        assert!(
            link(&format!("https://e.com/{}", "a".repeat(600)))
                .validate()
                .is_err()
        );
    }

    #[test]
    fn titles_are_short_and_one_line() {
        let mut l = link("https://example.com");
        l.title = "My site".into();
        assert!(l.validate().is_ok());
        l.title = "x".repeat(MAX_LINK_TITLE_CHARS);
        assert!(l.validate().is_ok());
        l.title = "x".repeat(MAX_LINK_TITLE_CHARS + 1);
        assert!(l.validate().is_err());
        l.title = "two\nlines".into();
        assert!(l.validate().is_err());
        l.title = " padded".into();
        assert!(l.validate().is_err());
    }

    #[test]
    fn lists_are_bounded_and_have_no_repeats() {
        let ten: Vec<_> = (0..10)
            .map(|i| link(&format!("https://e.com/{i}")))
            .collect();
        assert!(validate_links(&ten).is_ok());
        let mut eleven = ten.clone();
        eleven.push(link("https://e.com/x"));
        assert!(validate_links(&eleven).is_err());
        assert!(validate_links(&[link("https://a.b"), link("https://a.b")]).is_err());
        assert!(validate_links(&[]).is_ok());
    }

    #[test]
    fn the_envelope_is_what_postcard_writes_for_variant_50() {
        #[derive(Serialize)]
        #[allow(dead_code)] // only the variant's index matters
        enum Fifty {
            V0,
            V1,
            V2,
            V3,
            V4,
            V5,
            V6,
            V7,
            V8,
            V9,
            V10,
            V11,
            V12,
            V13,
            V14,
            V15,
            V16,
            V17,
            V18,
            V19,
            V20,
            V21,
            V22,
            V23,
            V24,
            V25,
            V26,
            V27,
            V28,
            V29,
            V30,
            V31,
            V32,
            V33,
            V34,
            V35,
            V36,
            V37,
            V38,
            V39,
            V40,
            V41,
            V42,
            V43,
            V44,
            V45,
            V46,
            V47,
            V48,
            V49,
            Links { links: Vec<ProfileLink> },
        }
        let links = vec![link("https://github.com/maya")];
        let ours = envelope(
            EXT_PROFILE_LINKS,
            &LinksBody {
                links: links.clone(),
            },
        )
        .unwrap();
        let mut theirs = vec![crate::message::EXT_TAG];
        theirs.extend(postcard::to_allocvec(&Fifty::Links { links }).unwrap());
        assert_eq!(ours, theirs);
    }

    #[test]
    fn links_round_trip_in_a_message() {
        let id = Identity::generate();
        let c = Content::ProfileLinks {
            links: vec![
                ProfileLink {
                    url: "https://letterboxd.com/maya".into(),
                    title: "Films".into(),
                },
                link("mailto:maya@example.com"),
            ],
        };
        let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
        let d = Message::decode(&m.raw).unwrap();
        assert_eq!(d.content, c);
        assert_eq!(d.content.kind(), crate::ContentKind::ProfileLinks);
        // An empty list (clearing the links) is a message too.
        let clear = Message::create(
            &id,
            2,
            Some(m.id),
            2,
            Content::ProfileLinks { links: vec![] },
        );
        assert!(clear.is_ok());
        // Unsafe links are refused when publishing.
        let bad = Content::ProfileLinks {
            links: vec![link("javascript:alert(1)")],
        };
        assert!(Message::create(&id, 2, Some(m.id), 2, bad).is_err());
    }

    #[test]
    fn a_link_list_that_breaks_the_rules_reads_as_opaque() {
        // Signed by hand, as a buggy or hostile client could: the message is
        // still a valid feed entry, but nobody reads links from it.
        let id = Identity::generate();
        let env = envelope(
            EXT_PROFILE_LINKS,
            &LinksBody {
                links: vec![link("javascript:alert(1)")],
            },
        )
        .unwrap();
        let m = Message::create(
            &id,
            1,
            None,
            1,
            Content::Dm {
                envelope: env.clone(),
            },
        );
        // `create` refuses a Dm that looks like extension content it could
        // read; this one it can't read, so it stays an opaque Dm.
        let m = m.unwrap();
        assert_eq!(
            Message::decode(&m.raw).unwrap().content,
            Content::Dm { envelope: env }
        );
    }

    proptest! {
        #[test]
        fn link_decoding_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..300)) {
            let mut env = vec![crate::message::EXT_TAG, EXT_PROFILE_LINKS as u8];
            env.extend(bytes);
            let _ = Content::from_ext(&env);
        }

        #[test]
        fn valid_lists_round_trip(urls in proptest::collection::btree_set("[a-z]{1,12}", 0..=10), title in "[A-Za-z]{0,20}") {
            let links: Vec<ProfileLink> = urls.iter().map(|u| ProfileLink { url: format!("https://{u}.example"), title: title.clone() }).collect();
            let c = Content::ProfileLinks { links };
            let m = Message::create(&Identity::generate(), 1, None, 1, c.clone()).unwrap();
            prop_assert_eq!(Message::decode(&m.raw).unwrap().content, c);
        }
    }
}
