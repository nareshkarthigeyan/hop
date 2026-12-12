//! Linking a device and moving the main role (#126; `docs/MULTI_DEVICE.md` 4.5, 4.7, 8, 9.3).
//!
//! Either side may show the code. The main device shows a [`LinkCode`] and the new device
//! dials it, or the new device shows a [`LinkRequest`] and the main device scans and dials it
//! (the only path that needs no typing when the new device has no camera).
//!
//! ```text
//! code     = "hopd1." ‖ base32(postcard(LinkCode))      // main shows, new device dials
//! request  = "hopr1." ‖ base32(postcard(LinkRequest))   // new device shows, main dials
//! ALPN     = hop/link/1, one bi-stream, frames u32be len ‖ postcard(LinkFrame), ≤ 1 MiB
//! proof    = keyed_blake3(derive_key("hop/link/1/proof", secret), account ‖ device ‖ code_id)
//! confirm  = u32_le(derive_key("hop/link/1/confirm", secret ‖ account ‖ device)[..4]) % 10⁶
//! offer    = keyed_blake3(derive_key("hop/link/1/offer", secret), device ‖ account)
//! rconfirm = u32_le(derive_key("hop/link/1/rconfirm", secret ‖ device ‖ account)[..4]) % 10⁶
//! ```
//! QUIC authenticates both node keys; `proof` shows the new device holds the code and `offer`
//! shows the main device scanned the request (the secret never crosses the network either
//! way), and `confirm`/`rconfirm` is the 6-digit number both screens show. The two directions
//! derive from different contexts, so a secret can never be replayed across them.

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::devices::{MAX_DEVICE_NAME_CHARS, OpenedItem, PubEntry, SessionPolicy};
use crate::keys::{PublicKey, base32_decode, base32_encode, random_bytes};
use crate::message::bad_chars;

/// ALPN of the link protocol. 0.9.x doesn't serve it.
pub const ALPN: &[u8] = b"hop/link/1";
/// Version in `LinkFrame::Hello`.
pub const LINK_VERSION: u16 = 1;
/// Prefix of a link code (the main device shows it).
pub const CODE_PREFIX: &str = "hopd1.";
/// Prefix of a link request code (the new device shows it, the main device scans it).
pub const REQUEST_PREFIX: &str = "hopr1.";
/// Longest link code we read.
pub const MAX_CODE_CHARS: usize = 1024;
/// How long a code is valid.
pub const CODE_TTL_MS: i64 = 10 * 60 * 1000;
/// Largest frame.
pub const MAX_FRAME: usize = 1024 * 1024;
/// Most history items per frame.
pub const MAX_HISTORY_BATCH: usize = 256;
/// Most link attempts per code.
pub const MAX_ATTEMPTS: u8 = 3;

/// What a link code carries.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct LinkCode {
    /// The account, which is the main device's node id.
    pub account: PublicKey,
    pub code_id: [u8; 8],
    pub secret: [u8; 16],
    /// A dialing hint only.
    pub relay_url: Option<String>,
    pub expires_ms: i64,
}

impl LinkCode {
    /// A fresh code for `account`, valid for [`CODE_TTL_MS`] from `now_ms`.
    pub fn generate(account: PublicKey, relay_url: Option<String>, now_ms: i64) -> LinkCode {
        let mut code_id = [0u8; 8];
        random_bytes(&mut code_id);
        let mut secret = [0u8; 16];
        random_bytes(&mut secret);
        LinkCode {
            account,
            code_id,
            secret,
            relay_url,
            expires_ms: now_ms + CODE_TTL_MS,
        }
    }

    pub fn encode(&self) -> Result<String, ProtoError> {
        let bytes = postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        let s = format!("{CODE_PREFIX}{}", base32_encode(&bytes));
        if s.len() > MAX_CODE_CHARS {
            return Err(ProtoError::TooLarge);
        }
        Ok(s)
    }

    /// Reads a pasted or scanned code (surrounding spaces and either case accepted).
    pub fn parse(s: &str) -> Result<LinkCode, ProtoError> {
        let s = s.trim();
        if s.len() > MAX_CODE_CHARS {
            return Err(ProtoError::TooLarge);
        }
        let lower = s.to_ascii_lowercase();
        let rest = lower
            .strip_prefix(CODE_PREFIX)
            .ok_or_else(|| ProtoError::Invalid("not a link code".into()))?;
        let bytes = base32_decode(rest)?;
        let (c, tail): (LinkCode, &[u8]) =
            postcard::take_from_bytes(&bytes).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !tail.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes".into()));
        }
        if c.relay_url.as_ref().is_some_and(|u| u.len() > 256) {
            return Err(ProtoError::Invalid("relay url too long".into()));
        }
        crate::keys::x25519_public(&c.account)?;
        Ok(c)
    }

    pub fn expired(&self, now_ms: i64) -> bool {
        now_ms >= self.expires_ms
    }

    /// What the new device `device` sends to prove it holds the code.
    pub fn proof(&self, device: &PublicKey) -> [u8; 32] {
        let key = blake3::derive_key("hop/link/1/proof", &self.secret);
        let mut h = blake3::Hasher::new_keyed(&key);
        h.update(self.account.as_bytes());
        h.update(device.as_bytes());
        h.update(&self.code_id);
        *h.finalize().as_bytes()
    }

    /// Checks a proof in constant time.
    pub fn check_proof(&self, device: &PublicKey, proof: &[u8; 32]) -> bool {
        blake3::Hash::from(self.proof(device)) == blake3::Hash::from(*proof)
    }

    /// The 6-digit number both screens show for `device`.
    pub fn confirm(&self, device: &PublicKey) -> u32 {
        let mut material = Vec::with_capacity(16 + 64);
        material.extend_from_slice(&self.secret);
        material.extend_from_slice(self.account.as_bytes());
        material.extend_from_slice(device.as_bytes());
        let k = blake3::derive_key("hop/link/1/confirm", &material);
        u32::from_le_bytes([k[0], k[1], k[2], k[3]]) % 1_000_000
    }
}

/// What a link request code carries: the new device waits to be dialed on `hop/link/1`.
///
/// A separate type from [`LinkCode`], not a reused one with a renamed field: the key here is
/// the new device's node id, not an account, and nothing may let one be dialed where the other
/// is meant. There is no `code_id` either: a device holds one outstanding request at a time and
/// its own node id names it, so a replaced code is a replaced secret and an old code's
/// [`LinkRequest::offer_proof`] simply fails.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct LinkRequest {
    /// The new device's node id. QUIC authenticates it when the main device dials.
    pub device: PublicKey,
    pub secret: [u8; 16],
    /// A dialing hint only: it is what lets the main device reach a cold new device before
    /// its own address publish has propagated.
    pub relay_url: Option<String>,
    pub expires_ms: i64,
}

impl LinkRequest {
    /// A fresh request for `device`, valid for [`CODE_TTL_MS`] from `now_ms`.
    pub fn generate(device: PublicKey, relay_url: Option<String>, now_ms: i64) -> LinkRequest {
        let mut secret = [0u8; 16];
        random_bytes(&mut secret);
        LinkRequest {
            device,
            secret,
            relay_url,
            expires_ms: now_ms + CODE_TTL_MS,
        }
    }

    pub fn encode(&self) -> Result<String, ProtoError> {
        let bytes = postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        let s = format!("{REQUEST_PREFIX}{}", base32_encode(&bytes));
        if s.len() > MAX_CODE_CHARS {
            return Err(ProtoError::TooLarge);
        }
        Ok(s)
    }

    /// The same code in uppercase, so a QR encoder picks its alphanumeric mode (5.5 bits a
    /// character, not 8). [`LinkRequest::parse`] reads either case.
    pub fn qr_payload(&self) -> Result<String, ProtoError> {
        Ok(self.encode()?.to_ascii_uppercase())
    }

    /// Reads a pasted or scanned request code (surrounding spaces and either case accepted).
    pub fn parse(s: &str) -> Result<LinkRequest, ProtoError> {
        let s = s.trim();
        if s.len() > MAX_CODE_CHARS {
            return Err(ProtoError::TooLarge);
        }
        let lower = s.to_ascii_lowercase();
        let rest = lower
            .strip_prefix(REQUEST_PREFIX)
            .ok_or_else(|| ProtoError::Invalid("not a link request code".into()))?;
        let bytes = base32_decode(rest)?;
        let (r, tail): (LinkRequest, &[u8]) =
            postcard::take_from_bytes(&bytes).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !tail.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes".into()));
        }
        if r.relay_url.as_ref().is_some_and(|u| u.len() > 256) {
            return Err(ProtoError::Invalid("relay url too long".into()));
        }
        crate::keys::x25519_public(&r.device)?;
        Ok(r)
    }

    pub fn expired(&self, now_ms: i64) -> bool {
        now_ms >= self.expires_ms
    }

    /// What the main device of `account` sends to prove it scanned this code.
    pub fn offer_proof(&self, account: &PublicKey) -> [u8; 32] {
        let key = blake3::derive_key("hop/link/1/offer", &self.secret);
        let mut h = blake3::Hasher::new_keyed(&key);
        h.update(self.device.as_bytes());
        h.update(account.as_bytes());
        *h.finalize().as_bytes()
    }

    /// Checks an offer proof in constant time.
    pub fn check_offer(&self, account: &PublicKey, proof: &[u8; 32]) -> bool {
        blake3::Hash::from(self.offer_proof(account)) == blake3::Hash::from(*proof)
    }

    /// The 6-digit number both screens show for `account`.
    pub fn confirm(&self, account: &PublicKey) -> u32 {
        let mut material = Vec::with_capacity(16 + 64);
        material.extend_from_slice(&self.secret);
        material.extend_from_slice(self.device.as_bytes());
        material.extend_from_slice(account.as_bytes());
        let k = blake3::derive_key("hop/link/1/rconfirm", &material);
        u32::from_le_bytes([k[0], k[1], k[2], k[3]]) % 1_000_000
    }
}

/// Why a link was refused.
pub mod denied {
    pub const DECLINED: u8 = 0;
    pub const EXPIRED: u8 = 1;
    pub const TOO_MANY_DEVICES: u8 = 2;
    pub const BUSY: u8 = 3;
    pub const BAD_PROOF: u8 = 4;
}

/// How much chat history comes over.
pub mod history {
    pub const NONE: u8 = 0;
    pub const DAYS_90: u8 = 1;
    pub const ALL: u8 = 2;
}

/// One frame of `hop/link/1`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum LinkFrame {
    /// new → main.
    Hello {
        version: u16,
        code_id: [u8; 8],
        proof: [u8; 32],
        name: String,
        kind: u8,
    },
    /// main → new: the approval is on screen.
    Waiting,
    /// main → new.
    Denied { reason: u8 },
    /// main → new: linked.
    Welcome {
        /// The signed raw `Devices` message naming the new device.
        devices: Vec<u8>,
        account_head: u64,
        pubs: Vec<PubEntry>,
        history: u8,
        policy: SessionPolicy,
    },
    /// main → new: chat history, oldest first.
    History(Vec<OpenedItem>),
    /// main → new.
    HistoryDone { items: u64 },
    /// new → main: flow control.
    Ack { upto: u64 },
    /// old main → target: the signed raw `Handover` message, the account feed's head.
    HandoverOffer { handover: Vec<u8>, head: u64 },
    /// old main → target, only after `Ready`.
    HandoverSeed { seed: [u8; 32] },
    /// target → old main: holds the account feed up to `head`.
    Ready,
    /// target → old main: the seed is stored, inactive.
    Have,
    /// old main → target: the seed is deleted here; write.
    Go,
    /// either way, before `Go` only.
    Abort { reason: u8 },
    /// main → new: the first frame of the reversed flow, where the main device scanned the
    /// new device's request code. It carries no account: QUIC authenticates the dialer and
    /// the main device's node key *is* the account, so the new device takes it from the
    /// connection and checks `proof` against it.
    Offer { version: u16, proof: [u8; 32] },
    /// new → main: what the approval sheet shows, in the reversed flow. A name is not in the
    /// request code: it would bloat the QR and leak the device name to anyone who
    /// photographs it.
    Me { name: String, kind: u8 },
}

/// A device name as `Hello` and `Me` both carry it.
fn check_device_name(name: &str) -> Result<(), ProtoError> {
    if name.trim().is_empty()
        || name.chars().count() > MAX_DEVICE_NAME_CHARS
        || bad_chars(name)
        || name.contains('\n')
    {
        return Err(ProtoError::Invalid("bad device name".into()));
    }
    Ok(())
}

impl LinkFrame {
    pub fn validate(&self) -> Result<(), ProtoError> {
        match self {
            LinkFrame::Hello { name, .. } | LinkFrame::Me { name, .. } => check_device_name(name),
            LinkFrame::History(items) if items.len() > MAX_HISTORY_BATCH => {
                Err(ProtoError::Invalid("history batch too large".into()))
            }
            LinkFrame::Welcome { policy, pubs, .. } => {
                if pubs.len() > 16 {
                    return Err(ProtoError::Invalid("too many pubs".into()));
                }
                policy.validate()
            }
            _ => Ok(()),
        }
    }

    /// `u32be len ‖ postcard(frame)`.
    pub fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        self.validate()?;
        let body = postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if body.len() > MAX_FRAME {
            return Err(ProtoError::TooLarge);
        }
        let mut out = (body.len() as u32).to_be_bytes().to_vec();
        out.extend(body);
        Ok(out)
    }

    /// Decodes a frame body (after the length): whole, canonical, within limits.
    pub fn decode(body: &[u8]) -> Result<LinkFrame, ProtoError> {
        if body.len() > MAX_FRAME {
            return Err(ProtoError::TooLarge);
        }
        let (f, rest): (LinkFrame, &[u8]) =
            postcard::take_from_bytes(body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !rest.is_empty() || postcard::to_allocvec(&f).ok().as_deref() != Some(body) {
            return Err(ProtoError::Encoding("non-canonical frame".into()));
        }
        f.validate()?;
        Ok(f)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::Identity;
    use proptest::prelude::*;

    #[test]
    fn code_round_trips_and_checks() {
        let a = Identity::generate().public();
        let c = LinkCode::generate(a, Some("https://relay.example".into()), 1000);
        let s = c.encode().unwrap();
        assert!(s.starts_with(CODE_PREFIX));
        assert_eq!(LinkCode::parse(&s).unwrap(), c);
        assert_eq!(
            LinkCode::parse(&format!("  {}\n", s.to_uppercase())).unwrap(),
            c
        );
        assert!(LinkCode::parse("hop1.abc").is_err());
        assert!(LinkCode::parse(&format!("{s}aa")).is_err());
        assert!(!c.expired(1000));
        assert!(c.expired(1000 + CODE_TTL_MS));
    }

    #[test]
    fn proof_binds_device_and_secret() {
        let a = Identity::generate().public();
        let d = Identity::generate().public();
        let e = Identity::generate().public();
        let c = LinkCode::generate(a, None, 0);
        let p = c.proof(&d);
        assert!(c.check_proof(&d, &p));
        assert!(!c.check_proof(&e, &p), "another device");
        let other = LinkCode::generate(a, None, 0);
        assert!(!other.check_proof(&d, &p), "another code");
        assert!(c.confirm(&d) < 1_000_000);
        assert_eq!(c.confirm(&d), c.confirm(&d));
        assert_ne!(c.confirm(&d), other.confirm(&d));
    }

    #[test]
    fn frames_round_trip() {
        let frames = [
            LinkFrame::Hello {
                version: LINK_VERSION,
                code_id: [1; 8],
                proof: [2; 32],
                name: "MacBook Air".into(),
                kind: crate::devices::kind::DESKTOP,
            },
            LinkFrame::Waiting,
            LinkFrame::Denied {
                reason: denied::DECLINED,
            },
            LinkFrame::Welcome {
                devices: vec![1, 2, 3],
                account_head: 9,
                pubs: vec![],
                history: history::DAYS_90,
                policy: SessionPolicy::days(30),
            },
            LinkFrame::History(vec![]),
            LinkFrame::HistoryDone { items: 0 },
            LinkFrame::Ack { upto: 4 },
            LinkFrame::HandoverOffer {
                handover: vec![9],
                head: 10,
            },
            LinkFrame::HandoverSeed { seed: [5; 32] },
            LinkFrame::Ready,
            LinkFrame::Have,
            LinkFrame::Go,
            LinkFrame::Abort { reason: 0 },
            LinkFrame::Offer {
                version: LINK_VERSION,
                proof: [7; 32],
            },
            LinkFrame::Me {
                name: "Studio Display".into(),
                kind: crate::devices::kind::DESKTOP,
            },
        ];
        for f in frames {
            let bytes = f.encode().unwrap();
            assert_eq!(
                u32::from_be_bytes(bytes[..4].try_into().unwrap()) as usize,
                bytes.len() - 4
            );
            assert_eq!(LinkFrame::decode(&bytes[4..]).unwrap(), f);
        }
        let bad = LinkFrame::Hello {
            version: 1,
            code_id: [0; 8],
            proof: [0; 32],
            name: "a\nb".into(),
            kind: 0,
        };
        assert!(bad.encode().is_err());
        // `Me` carries a device name under the same rules as `Hello`.
        for name in ["a\nb", "", "   ", &"x".repeat(MAX_DEVICE_NAME_CHARS + 1)] {
            let bad = LinkFrame::Me {
                name: name.into(),
                kind: 0,
            };
            assert!(bad.encode().is_err(), "{name:?} is not a device name");
        }
    }

    // ------------------------------------------------- the reversed flow (new device shows)

    #[test]
    fn request_round_trips_and_checks() {
        let d = Identity::generate().public();
        let r = LinkRequest::generate(d, Some("https://relay.example".into()), 1000);
        let s = r.encode().unwrap();
        assert!(s.starts_with(REQUEST_PREFIX));
        assert_eq!(LinkRequest::parse(&s).unwrap(), r);
        assert_eq!(
            LinkRequest::parse(&format!("  {}\n", r.qr_payload().unwrap())).unwrap(),
            r
        );
        assert!(LinkRequest::parse(&format!("{s}aa")).is_err(), "trailing");
        // Neither code is readable as the other: nothing may be dialed where the other is meant.
        let code = LinkCode::generate(d, None, 1000).encode().unwrap();
        assert!(LinkRequest::parse(&code).is_err(), "a LinkCode is not one");
        assert!(LinkCode::parse(&s).is_err(), "a LinkRequest is not one");
        assert!(!r.expired(1000));
        assert!(r.expired(1000 + CODE_TTL_MS));
    }

    #[test]
    fn offer_proof_binds_account_device_and_secret() {
        let d = Identity::generate().public();
        let a = Identity::generate().public();
        let other_a = Identity::generate().public();
        let r = LinkRequest::generate(d, None, 0);
        let p = r.offer_proof(&a);
        assert!(r.check_offer(&a, &p));
        assert!(!r.check_offer(&other_a, &p), "another account");
        let replaced = LinkRequest::generate(d, None, 0);
        assert!(!replaced.check_offer(&a, &p), "another code");
        let other_d = LinkRequest {
            device: Identity::generate().public(),
            ..r.clone()
        };
        assert!(!other_d.check_offer(&a, &p), "another device");
        // The forward flow's proof of the same secret is not an offer proof, and the two
        // directions' digits differ: the derivations are domain-separated.
        let forward = LinkCode {
            account: a,
            code_id: [0; 8],
            secret: r.secret,
            relay_url: None,
            expires_ms: r.expires_ms,
        };
        assert!(!r.check_offer(&a, &forward.proof(&d)));
        assert_ne!(r.confirm(&a), forward.confirm(&d));
        assert!(r.confirm(&a) < 1_000_000);
        assert_eq!(r.confirm(&a), r.confirm(&a));
        assert_ne!(r.confirm(&a), r.confirm(&other_a));
        assert_ne!(r.confirm(&a), replaced.confirm(&a));
    }

    /// What the reversed code costs, in the shape that ships. A request code is minted before
    /// any endpoint exists, so its `relay_url` is always `None`: 94 characters. A link code is
    /// minted by a running main device, which always has a relay URL to put in it: 165. That
    /// is the comparison the app makes, and the one to quote.
    ///
    /// Give a request a relay URL too and it is 152 characters (91 bytes) against 165 (99),
    /// the 8 bytes of `code_id` a request does not need. Pinned here so the claim stays about
    /// the shipping shape: on equal terms the size is not the point, since 152 characters are
    /// no more typable than 165. The point is the direction. The code is shown by the device
    /// with the screen and read by the device with the camera, so it is scanned rather than
    /// carried, and `qr_payload` keeps it in a QR encoder's alphanumeric mode (5.5 bits a
    /// character) instead of its byte mode (8).
    #[test]
    fn a_request_code_is_smaller_than_a_link_code() {
        let key = Identity::generate().public();
        let relay = Some("https://euw1-1.relay.iroh.network./".to_string());
        let shipped = LinkRequest::generate(key, None, 1_765_000_000_000)
            .encode()
            .unwrap();
        let code = LinkCode::generate(key, relay.clone(), 1_765_000_000_000)
            .encode()
            .unwrap();
        assert_eq!(
            (shipped.len(), code.len()),
            (94, 165),
            "measured code lengths changed: {shipped} vs {code}"
        );
        let request = LinkRequest::generate(key, relay, 1_765_000_000_000)
            .encode()
            .unwrap();
        assert_eq!(
            request.len(),
            152,
            "measured length of a request with a relay URL changed: {request}"
        );
        assert_eq!(
            (
                base32_decode(&request[REQUEST_PREFIX.len()..])
                    .unwrap()
                    .len(),
                base32_decode(&code[CODE_PREFIX.len()..]).unwrap().len(),
            ),
            (91, 99),
            "measured payload sizes changed"
        );
        assert!(shipped.len() < request.len() && request.len() < code.len());
        let qr = LinkRequest::generate(key, None, 0).qr_payload().unwrap();
        assert!(
            qr.chars()
                .all(|c| c.is_ascii_uppercase() || c.is_ascii_digit() || c == '.'),
            "a QR encoder only picks alphanumeric mode for uppercase: {qr}"
        );
    }

    proptest! {
        #[test]
        fn decode_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..600)) {
            let _ = LinkFrame::decode(&bytes);
        }

        #[test]
        fn parse_never_panics(s in ".{0,300}") {
            let _ = LinkCode::parse(&s);
            let _ = LinkCode::parse(&format!("hopd1.{s}"));
            let _ = LinkRequest::parse(&s);
            let _ = LinkRequest::parse(&format!("hopr1.{s}"));
        }
    }
}
