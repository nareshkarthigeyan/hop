//! Jam links (#130): `hopj1.<base32(token)>`, shared as
//! `https://hop.nareshkarthigeyan.com/j#hopj1.…`.
//!
//! ```text
//! token   = postcard(JamLink) ‖ sig[64]
//! sig     = ed25519_sign(from, b"hop/jam-link/1" ‖ postcard(JamLink))
//! JamLink = { from: [u8;32], room: [u8;16], id: [u8;16], title: String (≤ 64 chars),
//!             name: String (≤ 50 chars), relay_url: Option<String> }
//! ```
//!
//! Someone in a Jam makes a link and signs it. It names the room, who shared
//! it (`from`, dialable by node id; `relay_url` is their home relay, a hint
//! only, never an IP address) and a random `id`. It carries no room token:
//! the link grants nothing by itself. The phone that opens it asks `from`'s
//! phone with `id` (an invite accept, `Frame::AcceptInvite { nonce: id }`),
//! and `from`'s phone checks, then and there, that `id` is still its current
//! link for a room it is in, that the room is public, and that it may still
//! share it. Only then does it befriend the asker and send the room's invite
//! card. So a link stops working when the Jam ends, when its sharer makes a
//! new one, leaves, loses control or the room goes private.
//!
//! `title` and `name` are for the screens that show the link before joining
//! (and for the web page, which reads them from the fragment: after base32,
//! 64 bytes of `from ‖ room ‖ id`, then `title` and `name` as postcard strings,
//! a varint length and UTF-8).

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::jam::{RoomId, room_title_ok};
use crate::keys::{Identity, PublicKey, Signature, base32_decode, base32_encode};
use crate::message::{MAX_DISPLAY_NAME_CHARS, bad_chars};

pub const JAM_LINK_PREFIX: &str = "hopj1.";
const MAX_CODE_LEN: usize = 1024;
const MAX_URL: usize = 256;
/// Largest signed token, in bytes.
pub const MAX_TOKEN_BYTES: usize = 600;
const SIG_CONTEXT: &[u8] = b"hop/jam-link/1";

/// Names one link of one sharer; it is the invite nonce the opener sends back.
pub type LinkId = [u8; 16];

/// Why a sharer's phone turned a link down (`Frame::InviteDeclined`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LinkRefusal {
    /// The Jam is over.
    Ended,
    /// The link was replaced, or its sharer left the Jam or may no longer share it.
    Closed,
    /// The Jam is private now.
    Private,
}

impl LinkRefusal {
    pub fn code(self) -> u8 {
        match self {
            LinkRefusal::Ended => 1,
            LinkRefusal::Closed => 2,
            LinkRefusal::Private => 3,
        }
    }

    /// Unknown codes (from a later version) read as `Closed`.
    pub fn of(code: u8) -> LinkRefusal {
        match code {
            1 => LinkRefusal::Ended,
            3 => LinkRefusal::Private,
            _ => LinkRefusal::Closed,
        }
    }
}

/// What a Jam link says. Signed by `from`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct JamLink {
    /// Who shared it: the phone that lets the opener in.
    pub from: PublicKey,
    pub room: RoomId,
    /// Random per link; a new link of the same sharer replaces it.
    pub id: LinkId,
    /// The Jam's title when the link was made.
    pub title: String,
    /// `from`'s display name when the link was made (the opener may not know them yet).
    pub name: String,
    /// `from`'s home relay (a reaching hint, never an IP address).
    pub relay_url: Option<String>,
}

/// The host of a URL (`scheme://host[:port]/…`), without brackets.
fn url_host(url: &str) -> Option<&str> {
    let rest = url.split_once("://")?.1;
    let authority = rest.split(['/', '?', '#']).next()?;
    let authority = authority.rsplit_once('@').map_or(authority, |(_, h)| h);
    if let Some(v6) = authority.strip_prefix('[') {
        return v6.split_once(']').map(|(h, _)| h);
    }
    Some(authority.split(':').next().unwrap_or(authority))
}

/// True if `url` is a relay URL a link may carry: short, printable, and not
/// naming its host by IP address.
pub fn relay_url_ok(url: &str) -> bool {
    !url.is_empty()
        && url.len() <= MAX_URL
        && !bad_chars(url)
        && url_host(url).is_some_and(|h| !h.is_empty() && h.parse::<std::net::IpAddr>().is_err())
}

impl JamLink {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        if !room_title_ok(&self.title) {
            return bad("bad Jam title in link");
        }
        let n = self.name.chars().count();
        if n == 0
            || n > MAX_DISPLAY_NAME_CHARS
            || self.name.contains('\n')
            || self.name.trim().is_empty()
            || bad_chars(&self.name)
        {
            return bad("bad name in link");
        }
        if let Some(u) = &self.relay_url
            && !relay_url_ok(u)
        {
            return bad("bad relay in link");
        }
        Ok(())
    }

    fn signing_bytes(body: &[u8]) -> Vec<u8> {
        let mut m = Vec::with_capacity(SIG_CONTEXT.len() + body.len());
        m.extend_from_slice(SIG_CONTEXT);
        m.extend_from_slice(body);
        m
    }

    /// Signs the link into its token. `me` must be `from`.
    pub fn sign(&self, me: &Identity) -> Result<Vec<u8>, ProtoError> {
        if me.public() != self.from {
            return Err(ProtoError::Invalid(
                "a Jam link is signed by its sharer".into(),
            ));
        }
        self.validate()?;
        let mut out =
            postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        let sig = me.sign(&Self::signing_bytes(&out));
        out.extend_from_slice(&sig.0);
        if out.len() > MAX_TOKEN_BYTES {
            return Err(ProtoError::TooLarge);
        }
        Ok(out)
    }

    /// Checks a token: limits, canonical encoding, signature by `from`. Never panics.
    pub fn verify(token: &[u8]) -> Result<JamLink, ProtoError> {
        if token.len() > MAX_TOKEN_BYTES || token.len() < 64 {
            return Err(ProtoError::Invalid("bad Jam link".into()));
        }
        let (body, sig) = token.split_at(token.len() - 64);
        let (link, rest): (JamLink, &[u8]) =
            postcard::take_from_bytes(body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !rest.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes in Jam link".into()));
        }
        // Canonical only, so one link has one token.
        if postcard::to_allocvec(&link).ok().as_deref() != Some(body) {
            return Err(ProtoError::Encoding("non-canonical Jam link".into()));
        }
        link.validate()?;
        let mut s = [0u8; 64];
        s.copy_from_slice(sig);
        link.from
            .verify(&Self::signing_bytes(body), &Signature(s))?;
        Ok(link)
    }

    /// The shareable code for a signed token.
    pub fn code(token: &[u8]) -> String {
        format!("{JAM_LINK_PREFIX}{}", base32_encode(token))
    }

    /// Parses a code (surrounding whitespace allowed, either case) into the verified link.
    pub fn decode(code: &str) -> Result<JamLink, ProtoError> {
        let code = code.trim();
        if code.len() > MAX_CODE_LEN {
            return Err(ProtoError::Invalid("Jam link too long".into()));
        }
        let body = code
            .strip_prefix(JAM_LINK_PREFIX)
            .or_else(|| code.strip_prefix("HOPJ1."))
            .ok_or_else(|| {
                ProtoError::Invalid("that isn't a Hop Jam link. Jam links start with hopj1.".into())
            })?;
        let damaged = || {
            ProtoError::Invalid(
                "this Jam link is incomplete or damaged. Copy the whole link and try again".into(),
            )
        };
        let token = base32_decode(body).map_err(|_| damaged())?;
        JamLink::verify(&token).map_err(|_| damaged())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    fn link(me: &Identity) -> JamLink {
        JamLink {
            from: me.public(),
            room: [7; 16],
            id: [3; 16],
            title: "Friday night".into(),
            name: "Maya".into(),
            relay_url: Some("https://euw1-1.relay.iroh.network./".into()),
        }
    }

    #[test]
    fn signed_round_trip() {
        let a = Identity::generate();
        let l = link(&a);
        let code = JamLink::code(&l.sign(&a).unwrap());
        assert!(code.starts_with("hopj1."));
        assert!(code.len() < 500, "{}", code.len());
        assert_eq!(JamLink::decode(&format!(" {code}\n")).unwrap(), l);
        // Upper case (some QR scanners) works too.
        assert_eq!(JamLink::decode(&code.to_uppercase()).unwrap(), l);
    }

    #[test]
    fn the_page_reads_title_and_name_after_64_bytes() {
        let a = Identity::generate();
        let token = link(&a).sign(&a).unwrap();
        assert_eq!(&token[..32], &a.public().0);
        assert_eq!(token[64] as usize, "Friday night".len());
        assert_eq!(&token[65..77], b"Friday night");
        assert_eq!(token[77] as usize, 4);
        assert_eq!(&token[78..82], b"Maya");
    }

    #[test]
    fn tampering_is_refused() {
        let a = Identity::generate();
        let token = link(&a).sign(&a).unwrap();
        for i in [0, 20, 40, 64, 70, token.len() - 70, token.len() - 1] {
            let mut t = token.clone();
            t[i] ^= 1;
            assert!(JamLink::verify(&t).is_err(), "byte {i}");
        }
        // Another title, signed by someone else, still in the sharer's name.
        let b = Identity::generate();
        let mut l = link(&a);
        l.title = "Something else".into();
        let body = postcard::to_allocvec(&l).unwrap();
        let mut forged = body.clone();
        forged.extend_from_slice(&b.sign(&JamLink::signing_bytes(&body)).0);
        assert!(JamLink::verify(&forged).is_err());
        assert!(link(&a).sign(&b).is_err(), "only the sharer signs");
    }

    #[test]
    fn never_carries_an_ip_address() {
        let a = Identity::generate();
        for bad in [
            "http://10.0.2.2:3340/",
            "https://192.0.2.1/",
            "https://[2001:db8::1]:443/",
            "http://user@127.0.0.1/",
            "https://[::1]/",
        ] {
            let mut l = link(&a);
            l.relay_url = Some(bad.into());
            assert!(l.sign(&a).is_err(), "{bad}");
            assert!(!relay_url_ok(bad), "{bad}");
        }
        assert!(relay_url_ok("https://relay.example:8443/"));
        assert!(relay_url_ok("https://euw1-1.relay.iroh.network./"));
        // The struct has no address field: the token holds no socket address.
        let token = link(&a).sign(&a).unwrap();
        for ip in [[192u8, 0, 2, 1], [10, 0, 2, 2], [127, 0, 0, 1]] {
            assert!(!token.windows(4).any(|w| w == ip));
        }
    }

    #[test]
    fn limits_and_other_codes() {
        let a = Identity::generate();
        let mut l = link(&a);
        l.title = "x".repeat(65);
        assert!(l.sign(&a).is_err());
        let mut l = link(&a);
        l.name = String::new();
        assert!(l.sign(&a).is_err());
        let mut l = link(&a);
        l.name = "a\nb".into();
        assert!(l.sign(&a).is_err());
        let mut l = link(&a);
        l.relay_url = Some(format!("https://{}/", "h".repeat(300)));
        assert!(l.sign(&a).is_err());
        let invite = crate::Invite {
            inviter: a.public(),
            addr: Default::default(),
            nonce: [1; 16],
            flags: 0,
        }
        .encode();
        assert!(JamLink::decode(&invite).is_err());
        let code = JamLink::code(&link(&a).sign(&a).unwrap());
        let cut = JamLink::decode(&code[..code.len() - 5])
            .unwrap_err()
            .to_string();
        assert!(cut.contains("incomplete or damaged"), "{cut}");
    }

    proptest! {
        #![proptest_config(ProptestConfig::with_cases(1000))]
        #[test]
        fn decode_never_panics(s in "\\PC{0,300}") {
            let _ = JamLink::decode(&s);
            let _ = JamLink::decode(&format!("hopj1.{s}"));
        }

        #[test]
        fn verify_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..700)) {
            let _ = JamLink::verify(&bytes);
        }

        #[test]
        fn mutated_tokens_never_verify_differently(flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..4)) {
            let a = Identity::generate();
            let l = link(&a);
            let token = l.sign(&a).unwrap();
            let mut t = token.clone();
            for (p, v) in flips {
                let i = p % t.len();
                t[i] = v;
            }
            if let Ok(back) = JamLink::verify(&t) {
                prop_assert_eq!(&t, &token);
                prop_assert_eq!(back, l);
            }
        }

        #[test]
        fn round_trips(title in "[a-zA-Z0-9 ]{1,64}", name in "[a-zA-Z]{1,50}", room in any::<[u8; 16]>(), id in any::<[u8; 16]>()) {
            prop_assume!(!title.trim().is_empty());
            let a = Identity::generate();
            let l = JamLink { from: a.public(), room, id, title, name, relay_url: None };
            let code = JamLink::code(&l.sign(&a).unwrap());
            prop_assert_eq!(JamLink::decode(&code).unwrap(), l);
        }
    }
}
