//! Sync protocol frames (ALPN `hop/sync/1`): `u32 BE length ‖ postcard(Frame)`.

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::keys::PublicKey;

pub const ALPN: &[u8] = b"hop/sync/1";
pub const PROTOCOL_VERSION: u16 = 1;
/// Max frame payload. A Hello with 20k feeds is ~800 KiB.
pub const MAX_FRAME: usize = 1024 * 1024;
/// Max feeds listed in one Hello.
pub const MAX_HELLO_FEEDS: usize = 20_000;
/// Max messages in one `Messages` frame.
pub const MAX_BATCH: usize = 256;
/// Soft cap on bytes of messages in one `Messages` frame.
pub const MAX_BATCH_BYTES: usize = 512 * 1024;

/// Hello flags. Every version ignores bits it does not know.
pub const HELLO_FLAG_PUB: u32 = 1;
/// 0.4+: this node understands [`Frame::Seen`]. Never send `Seen` to a peer
/// whose Hello lacks it: older nodes fail to decode unknown frames and drop
/// the connection.
pub const HELLO_FLAG_RECEIPTS: u32 = 2;
/// 0.6+: this node understands [`Frame::SeenGroup`]. Never send `SeenGroup`
/// to a peer whose Hello lacks it (same reason as above).
pub const HELLO_FLAG_GROUP_RECEIPTS: u32 = 4;
/// 0.7+: this node understands [`Frame::Typing`]. Never send `Typing` to a
/// peer whose Hello lacks it (same reason as above).
pub const HELLO_FLAG_TYPING: u32 = 8;
/// 0.10+ (#126): this node understands device lists, device feeds and device peers
/// (it maps a linked device's key to its account).
pub const HELLO_FLAG_DEVICES: u32 = 16;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Frame {
    /// "Here is my replication set and how far I have each feed."
    Hello {
        version: u16,
        heads: Vec<(PublicKey, u64)>,
        flags: u32,
    },
    /// Messages the other side lacks, in seq order per feed.
    Messages(Vec<Vec<u8>>),
    /// Sent after the batches that answer a `Hello`: the round is complete.
    Done { round: u32 },
    /// A single live message.
    Push(Vec<u8>),
    /// Acceptor of an invite proves it holds the nonce.
    AcceptInvite { nonce: [u8; 16] },
    /// Inviter confirms; both sides now follow each other (or the pub follows).
    InviteAccepted { nonce: [u8; 16] },
    /// A direct DM delivery hint: the sender's DM message, so a recipient who
    /// does not yet replicate the sender can verify it and start doing so.
    DmNotify(Vec<u8>),
    /// 0.4+, ephemeral read receipt: "I have seen your messages to me up to
    /// `seq` of your feed". Only sent to peers that set [`HELLO_FLAG_RECEIPTS`],
    /// only when the sender turned read receipts on, and never stored in a feed.
    Seen { seq: u64 },
    /// 0.6+, ephemeral group read receipt: "I have read your messages in
    /// group `group` up to `seq` of your feed". Scoped to one group so a
    /// group read never marks private messages (or another group) seen. Only
    /// sent to peers that set [`HELLO_FLAG_GROUP_RECEIPTS`], under the same
    /// read-receipts setting as `Seen`, and never stored in a feed.
    SeenGroup { group: [u8; 16], seq: u64 },
    /// 0.7+, ephemeral typing signal: "I am typing to you" (`group: None`,
    /// our private chat) or "in this group". Only sent to peers that set
    /// [`HELLO_FLAG_TYPING`], only over a live connection (never queued,
    /// never dialled for), at most every few seconds while typing, and never
    /// stored. Receivers let it lapse after a few seconds without another.
    Typing { group: Option<[u8; 16]> },
    /// #130: the inviter's answer to an `AcceptInvite` whose nonce is one of
    /// its Jam links that no longer lets anyone in (see `jam_link`):
    /// `reason` is a [`crate::jam_link::LinkRefusal`] code (unknown codes read
    /// as `Closed`). Only sent to a peer that sent such a nonce, which only
    /// phones that read Jam links can do, so no older phone receives it.
    InviteDeclined { nonce: [u8; 16], reason: u8 },
}

impl Frame {
    pub fn encode(&self) -> Result<Vec<u8>, ProtoError> {
        let body = postcard::to_allocvec(self).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if body.len() > MAX_FRAME {
            return Err(ProtoError::TooLarge);
        }
        let mut out = Vec::with_capacity(4 + body.len());
        out.extend_from_slice(&(body.len() as u32).to_be_bytes());
        out.extend_from_slice(&body);
        Ok(out)
    }

    /// Decodes a frame body (without the length prefix) and checks limits.
    pub fn decode(body: &[u8]) -> Result<Frame, ProtoError> {
        if body.len() > MAX_FRAME {
            return Err(ProtoError::TooLarge);
        }
        let (f, rest): (Frame, &[u8]) =
            postcard::take_from_bytes(body).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !rest.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes in frame".into()));
        }
        match &f {
            Frame::Hello { heads, .. } if heads.len() > MAX_HELLO_FEEDS => {
                return Err(ProtoError::Invalid("hello too large".into()));
            }
            Frame::Messages(m) if m.len() > MAX_BATCH => {
                return Err(ProtoError::Invalid("batch too large".into()));
            }
            _ => {}
        }
        Ok(f)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    #[test]
    fn roundtrip() {
        let f = Frame::Hello {
            version: 1,
            heads: vec![(PublicKey([1; 32]), 5)],
            flags: 0,
        };
        let enc = f.encode().unwrap();
        let len = u32::from_be_bytes(enc[..4].try_into().unwrap()) as usize;
        assert_eq!(len, enc.len() - 4);
        assert_eq!(Frame::decode(&enc[4..]).unwrap(), f);
        let m = Frame::Messages(vec![vec![1, 2], vec![3]]);
        assert_eq!(Frame::decode(&m.encode().unwrap()[4..]).unwrap(), m);
        let s = Frame::Seen { seq: 42 };
        assert_eq!(Frame::decode(&s.encode().unwrap()[4..]).unwrap(), s);
        let g = Frame::SeenGroup {
            group: [7; 16],
            seq: 9,
        };
        assert_eq!(Frame::decode(&g.encode().unwrap()[4..]).unwrap(), g);
        let d = Frame::InviteDeclined {
            nonce: [4; 16],
            reason: 3,
        };
        assert_eq!(Frame::decode(&d.encode().unwrap()[4..]).unwrap(), d);
        for t in [
            Frame::Typing { group: None },
            Frame::Typing {
                group: Some([3; 16]),
            },
        ] {
            assert_eq!(Frame::decode(&t.encode().unwrap()[4..]).unwrap(), t);
        }
    }

    #[test]
    fn oversize_rejected() {
        let f = Frame::Messages(vec![vec![0]; MAX_BATCH + 1]);
        let enc = f.encode().unwrap();
        assert!(Frame::decode(&enc[4..]).is_err());
        // A claimed-huge vector length must not allocate or panic.
        let evil = [1u8, 0xff, 0xff, 0xff, 0xff, 0x0f];
        assert!(Frame::decode(&evil).is_err());
    }

    proptest! {
        #![proptest_config(ProptestConfig::with_cases(3000))]
        #[test]
        fn decode_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..1024)) {
            let _ = Frame::decode(&bytes);
        }

        #[test]
        fn seen_group_round_trips(group in any::<[u8; 16]>(), seq in any::<u64>()) {
            let f = Frame::SeenGroup { group, seq };
            let enc = f.encode().unwrap();
            prop_assert_eq!(Frame::decode(&enc[4..]).unwrap(), f);
        }
    }
}
