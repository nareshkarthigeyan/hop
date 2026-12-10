//! Jam extension content (jam lane): extension variants 80 to 99.
//!
//! Like every 0.2 extension these ride a `Dm` envelope, with explicit indices:
//! `EXT_TAG ‖ varint(index) ‖ postcard(body)`. That is byte for byte what
//! postcard writes for an `Ext` variant at that index, so a version that one
//! day lists them in `Ext` reads the same bytes; keeping them out of the
//! positional `Ext` enum leaves the indices below 80 to other work.
//!
//! Versions that know fewer `Ext` variants fail to decode index 80 and up, so
//! the message stays an opaque `Dm`: valid, stored, relayed, chain intact, and
//! shown nowhere. Pubs store and serve them like any message.
//!
//! | index | content | |
//! |---|---|---|
//! | 80 | [`crate::Content::JamRelay`] | a Jam's events, sealed with the room key (#90) |
//! | 81 | [`crate::Content::JamLive`] | "I'm in a Jam", sealed to friends (#92) |
//! | 82 | [`crate::Content::SongOfDay`] | the song pinned to my profile (#111) |

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::jam::{MAX_ARTIST_CHARS, MAX_TRACK_TITLE_CHARS, video_id_ok};
use crate::message::{EXT_TAG, MAX_ENVELOPE_BYTES, bad_chars};

/// `Content::JamRelay`.
pub const EXT_JAM_RELAY: u32 = 80;
/// `Content::JamLive`.
pub const EXT_JAM_LIVE: u32 = 81;
/// `Content::SongOfDay`.
pub const EXT_SONG_OF_DAY: u32 = 82;
/// The indices this module owns.
pub const EXT_RANGE: std::ops::RangeInclusive<u32> = 80..=99;

/// The song someone pinned to their profile (#111). Public, like the profile.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SongOfDay {
    /// 11-character YouTube video id.
    pub video: String,
    pub title: String,
    pub artist: String,
    /// 0 when unknown.
    pub duration_ms: u32,
    /// When it was pinned (unix ms).
    pub set_ms: i64,
    /// When it stops showing (the author's next midnight); `None`: kept until changed.
    pub until_ms: Option<i64>,
}

impl SongOfDay {
    pub fn validate(&self) -> Result<(), ProtoError> {
        let ok =
            |t: &str, max: usize| t.chars().count() <= max && !bad_chars(t) && !t.contains('\n');
        if !video_id_ok(&self.video)
            || !ok(&self.title, MAX_TRACK_TITLE_CHARS)
            || self.title.trim().is_empty()
            || !ok(&self.artist, MAX_ARTIST_CHARS)
            || self.until_ms.is_some_and(|u| u <= self.set_ms)
        {
            return Err(ProtoError::Invalid("bad song of the day".into()));
        }
        Ok(())
    }

    /// Showing at `now_ms`.
    pub fn showing(&self, now_ms: i64) -> bool {
        self.until_ms.is_none_or(|u| now_ms < u)
    }
}

#[derive(Serialize, Deserialize)]
pub(crate) struct RelayBody {
    pub tag: [u8; 16],
    pub sealed: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct LiveBody {
    pub sealed: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
pub(crate) struct SongBody {
    pub song: Option<SongOfDay>,
}

fn varint(mut v: u32, out: &mut Vec<u8>) {
    loop {
        let b = (v & 0x7f) as u8;
        v >>= 7;
        if v == 0 {
            out.push(b);
            return;
        }
        out.push(b | 0x80);
    }
}

/// `EXT_TAG ‖ varint(index) ‖ postcard(body)`, within the envelope limit.
pub(crate) fn envelope<T: Serialize>(index: u32, body: &T) -> Result<Vec<u8>, ProtoError> {
    let mut out = vec![EXT_TAG];
    varint(index, &mut out);
    out.extend(postcard::to_allocvec(body).map_err(|e| ProtoError::Encoding(e.to_string()))?);
    if out.len() > MAX_ENVELOPE_BYTES {
        return Err(ProtoError::TooLarge);
    }
    Ok(out)
}

/// The index and body of an extension payload (after `EXT_TAG`), if the index
/// is one of ours.
pub(crate) fn split(body: &[u8]) -> Option<(u32, &[u8])> {
    let mut v: u32 = 0;
    for (i, b) in body.iter().enumerate().take(5) {
        v |= ((b & 0x7f) as u32) << (7 * i);
        if b & 0x80 == 0 {
            return EXT_RANGE.contains(&v).then(|| (v, &body[i + 1..]));
        }
    }
    None
}

/// A whole body: no trailing bytes.
pub(crate) fn body<'a, T: Deserialize<'a>>(bytes: &'a [u8]) -> Option<T> {
    let (v, rest) = postcard::take_from_bytes(bytes).ok()?;
    rest.is_empty().then_some(v)
}

/// Sealed payloads: present and within the envelope limit.
pub(crate) fn validate_sealed(sealed: &[u8]) -> Result<(), ProtoError> {
    if sealed.len() < 12 + 16 || sealed.len() > MAX_ENVELOPE_BYTES {
        return Err(ProtoError::Invalid("bad sealed jam record".into()));
    }
    Ok(())
}
