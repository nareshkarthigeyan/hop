//! Group invite links (0.8): `hopg1.<base32(token)>`.
//!
//! ```text
//! token = postcard(GroupLink) ‖ sig[64]
//! sig   = ed25519_sign(admin, b"hop/group-link/1" ‖ postcard(GroupLink))
//! GroupLink = { group: [u8;16], id: [u8;16], admin: feed, admins: Vec<feed> (≤ 4, admin first),
//!               name, members: u16, created_ms: i64, expires_ms: i64 (0 never),
//!               max_uses: u32 (0 unlimited), approval: bool, relay_url: Option<String> }
//! ```
//!
//! A link is made and signed by an admin of the group. It carries what the
//! person opening it needs before they are a member: the group's name and
//! size (as of when the link was made, for the join screen), and who to ask
//! (`admins`, dialable by node id; `relay_url` is the creating admin's home
//! relay, a hint only). It never carries IP addresses. The link itself
//! grants nothing: a join request is checked by an admin's phone against the
//! group's current link (see `GroupBody::InviteLink`), and only an admin's
//! ordinary `Welcome` + `AddMembers` makes someone a member.

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::group::{GroupId, MAX_GROUP_NAME_CHARS};
use crate::keys::{Identity, PublicKey, Signature, base32_decode, base32_encode};
use crate::message::bad_chars;

pub const GROUP_LINK_PREFIX: &str = "hopg1.";
/// Admins a link names to ask (the creating admin first).
pub const MAX_LINK_ADMINS: usize = 4;
const MAX_CODE_LEN: usize = 2048;
const MAX_URL: usize = 256;
/// Largest signed token, in bytes.
pub const MAX_TOKEN_BYTES: usize = 1200;
const SIG_CONTEXT: &[u8] = b"hop/group-link/1";

pub type LinkId = [u8; 16];

/// What an invite link to a group says. Signed by `admin`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct GroupLink {
    pub group: GroupId,
    /// Random per link: requests name it, revocations name it.
    pub id: LinkId,
    /// The admin who made (and signed) the link.
    pub admin: PublicKey,
    /// Admins to send a join request to, `admin` first.
    pub admins: Vec<PublicKey>,
    /// The group's name when the link was made.
    pub name: String,
    /// Members when the link was made.
    pub members: u16,
    pub created_ms: i64,
    /// Unix ms after which the link stops working; 0 = never.
    pub expires_ms: i64,
    /// People who may join through it; 0 = no limit.
    pub max_uses: u32,
    /// An admin approves each request; otherwise an admin's phone adds the
    /// person as soon as it receives the request.
    pub approval: bool,
    /// The creating admin's home relay (a reaching hint; never an IP list).
    pub relay_url: Option<String>,
}

impl GroupLink {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let bad = |m: &str| Err(ProtoError::Invalid(m.into()));
        let n = self.name.chars().count();
        if n == 0
            || n > MAX_GROUP_NAME_CHARS
            || self.name.contains('\n')
            || bad_chars(&self.name)
            || self.name.trim().is_empty()
        {
            return bad("bad group name in link");
        }
        if self.admins.is_empty()
            || self.admins.len() > MAX_LINK_ADMINS
            || self.admins[0] != self.admin
        {
            return bad("bad admin list in link");
        }
        for (i, a) in self.admins.iter().enumerate() {
            if self.admins[..i].contains(a) {
                return bad("bad admin list in link");
            }
        }
        if self.expires_ms < 0 || self.created_ms < 0 {
            return bad("bad link time");
        }
        if let Some(u) = &self.relay_url
            && (u.len() > MAX_URL || u.is_empty() || bad_chars(u))
        {
            return bad("bad relay in link");
        }
        Ok(())
    }

    /// True if the link has expired at `now_ms`.
    pub fn expired_at(&self, now_ms: i64) -> bool {
        self.expires_ms != 0 && now_ms >= self.expires_ms
    }

    fn signing_bytes(body: &[u8]) -> Vec<u8> {
        let mut m = Vec::with_capacity(SIG_CONTEXT.len() + body.len());
        m.extend_from_slice(SIG_CONTEXT);
        m.extend_from_slice(body);
        m
    }

    /// Signs the link: the token bytes carried in links, requests and the
    /// group's `InviteLink` event. `admin` must be the signer.
    pub fn sign(&self, admin: &Identity) -> Result<Vec<u8>, ProtoError> {
        if admin.public() != self.admin {
            return Err(ProtoError::Invalid("a link is signed by its admin".into()));
        }
        self.validate()?;
        let mut out =
            postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        let sig = admin.sign(&Self::signing_bytes(&out));
        out.extend_from_slice(&sig.0);
        if out.len() > MAX_TOKEN_BYTES {
            return Err(ProtoError::TooLarge);
        }
        Ok(out)
    }

    /// Checks a signed token: canonical encoding, limits, signature by
    /// `admin`. Never panics.
    pub fn verify(token: &[u8]) -> Result<GroupLink, ProtoError> {
        if token.len() > MAX_TOKEN_BYTES || token.len() < 64 {
            return Err(ProtoError::Invalid("bad link token".into()));
        }
        let (body, sig) = token.split_at(token.len() - 64);
        let (link, rest): (GroupLink, &[u8]) =
            postcard::take_from_bytes(body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !rest.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes in link".into()));
        }
        // Canonical only, so one link has one token.
        if postcard::to_allocvec(&link).ok().as_deref() != Some(body) {
            return Err(ProtoError::Encoding("non-canonical link".into()));
        }
        link.validate()?;
        let mut s = [0u8; 64];
        s.copy_from_slice(sig);
        link.admin
            .verify(&Self::signing_bytes(body), &Signature(s))?;
        Ok(link)
    }

    /// The shareable code for a signed token.
    pub fn code(token: &[u8]) -> String {
        format!("{GROUP_LINK_PREFIX}{}", base32_encode(token))
    }

    /// Parses a code (surrounding whitespace allowed) into the verified link
    /// and its token.
    pub fn decode(code: &str) -> Result<(GroupLink, Vec<u8>), ProtoError> {
        let code = code.trim();
        if code.len() > MAX_CODE_LEN {
            return Err(ProtoError::Invalid("group link too long".into()));
        }
        let body = code
            .strip_prefix(GROUP_LINK_PREFIX)
            .or_else(|| code.strip_prefix("HOPG1."))
            .ok_or_else(|| {
                ProtoError::Invalid(
                    "that isn't a Hop group link. Group links start with hopg1.".into(),
                )
            })?;
        let damaged = || {
            ProtoError::Invalid(
                "this group link is incomplete or damaged. Copy the whole link and try again"
                    .into(),
            )
        };
        let token = base32_decode(body).map_err(|_| damaged())?;
        let link = GroupLink::verify(&token).map_err(|_| damaged())?;
        Ok((link, token))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    fn link(admin: &Identity) -> GroupLink {
        GroupLink {
            group: [9; 16],
            id: [4; 16],
            admin: admin.public(),
            admins: vec![admin.public(), Identity::generate().public()],
            name: "Allotment".into(),
            members: 5,
            created_ms: 1_700_000_000_000,
            expires_ms: 0,
            max_uses: 10,
            approval: true,
            relay_url: Some("https://relay.example/".into()),
        }
    }

    #[test]
    fn signed_round_trip() {
        let a = Identity::generate();
        let l = link(&a);
        let token = l.sign(&a).unwrap();
        let code = GroupLink::code(&token);
        assert!(code.starts_with("hopg1."));
        assert!(code.len() < 1000, "{}", code.len());
        let (back, t2) = GroupLink::decode(&format!(" {code}\n")).unwrap();
        assert_eq!(back, l);
        assert_eq!(t2, token);
        // Upper case (some QR scanners) works too.
        assert_eq!(GroupLink::decode(&code.to_uppercase()).unwrap().0.id, l.id);
    }

    #[test]
    fn signer_must_be_the_admin() {
        let a = Identity::generate();
        let b = Identity::generate();
        assert!(link(&a).sign(&b).is_err());
        // A token re-signed by someone else is refused.
        let mut token = link(&a).sign(&a).unwrap();
        let n = token.len();
        let body = token[..n - 64].to_vec();
        let sig = b.sign(&GroupLink::signing_bytes(&body));
        token[n - 64..].copy_from_slice(&sig.0);
        assert!(GroupLink::verify(&token).is_err());
    }

    #[test]
    fn tampering_is_refused() {
        let a = Identity::generate();
        let token = link(&a).sign(&a).unwrap();
        for i in [0, 5, 20, token.len() - 70, token.len() - 1] {
            let mut t = token.clone();
            t[i] ^= 1;
            assert!(GroupLink::verify(&t).is_err(), "byte {i}");
        }
    }

    #[test]
    fn limits() {
        let a = Identity::generate();
        let mut l = link(&a);
        l.admins = vec![Identity::generate().public()];
        assert!(l.sign(&a).is_err(), "admin must come first");
        let mut l = link(&a);
        l.admins = (0..5)
            .map(|i| {
                if i == 0 {
                    a.public()
                } else {
                    Identity::generate().public()
                }
            })
            .collect();
        assert!(l.sign(&a).is_err(), "too many admins");
        let mut l = link(&a);
        l.name = "x".repeat(65);
        assert!(l.sign(&a).is_err());
        let mut l = link(&a);
        l.relay_url = Some("h".repeat(300));
        assert!(l.sign(&a).is_err());
        assert!(GroupLink::decode("hop1.abcdefghijklmnopqrstuvwxyz").is_err());
        let personal = crate::Invite {
            inviter: a.public(),
            addr: Default::default(),
            nonce: [1; 16],
            flags: 0,
        }
        .encode();
        assert!(GroupLink::decode(&personal).is_err());
    }

    #[test]
    fn expiry() {
        let a = Identity::generate();
        let mut l = link(&a);
        assert!(!l.expired_at(i64::MAX));
        l.expires_ms = 100;
        assert!(!l.expired_at(99));
        assert!(l.expired_at(100));
    }

    proptest! {
        #![proptest_config(ProptestConfig::with_cases(1000))]
        #[test]
        fn decode_never_panics(s in "\\PC{0,300}") {
            let _ = GroupLink::decode(&s);
            let _ = GroupLink::decode(&format!("hopg1.{s}"));
        }

        #[test]
        fn verify_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..1300)) {
            let _ = GroupLink::verify(&bytes);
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
            if let Ok(back) = GroupLink::verify(&t) {
                // Only an unchanged token verifies.
                prop_assert_eq!(&t, &token);
                prop_assert_eq!(back, l);
            }
        }
    }
}
