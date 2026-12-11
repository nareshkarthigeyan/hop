//! Linking a device and moving the main role (#126; `docs/MULTI_DEVICE.md` 4.5, 8, 9.3).
//!
//! ```text
//! code     = "hopd1." ‖ base32(postcard(LinkCode))
//! ALPN     = hop/link/1, one bi-stream, frames u32be len ‖ postcard(LinkFrame), ≤ 1 MiB
//! proof    = keyed_blake3(derive_key("hop/link/1/proof", secret), account ‖ device ‖ code_id)
//! confirm  = u32_le(derive_key("hop/link/1/confirm", secret ‖ account ‖ device)[..4]) % 10⁶
//! ```
//! QUIC authenticates both node keys; `proof` shows the new device holds the code (the secret
//! never crosses the network), and `confirm` is the 6-digit number both screens show.

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::devices::{MAX_DEVICE_NAME_CHARS, OpenedItem, PubEntry, SessionPolicy};
use crate::keys::{PublicKey, base32_decode, base32_encode, random_bytes};
use crate::message::bad_chars;

/// ALPN of the link protocol. 0.9.x doesn't serve it.
pub const ALPN: &[u8] = b"hop/link/1";
/// Version in `LinkFrame::Hello`.
pub const LINK_VERSION: u16 = 1;
/// Prefix of a link code.
pub const CODE_PREFIX: &str = "hopd1.";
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
}

impl LinkFrame {
    pub fn validate(&self) -> Result<(), ProtoError> {
        match self {
            LinkFrame::Hello { name, .. } => {
                if name.trim().is_empty()
                    || name.chars().count() > MAX_DEVICE_NAME_CHARS
                    || bad_chars(name)
                    || name.contains('\n')
                {
                    return Err(ProtoError::Invalid("bad device name".into()));
                }
                Ok(())
            }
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
        }
    }
}
