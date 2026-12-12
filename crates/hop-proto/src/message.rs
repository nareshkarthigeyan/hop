//! Signed, hash-chained feed messages and their canonical encoding.
//!
//! Wire form (`raw`) = `postcard(Unsigned) ‖ sig[64]`, where
//! `Unsigned = { version: u8 = 1, author, seq, prev, ts, content }`.
//! The signature covers `b"hop/msg/1" ‖ postcard(Unsigned)`.
//! `id = blake3(raw)`.

use serde::{Deserialize, Serialize};

use crate::ProtoError;
use crate::keys::{Hash, Identity, MsgId, PublicKey, Signature};

pub const MESSAGE_VERSION: u8 = 1;
pub const MAX_MESSAGE_SIZE: usize = 16 * 1024;
/// The longest post a 0.1 node accepts as plain wire content. Frozen: raising
/// it would make new posts invalid for every node already out there, and a
/// rejected message breaks the author's chain for that reader.
pub const MAX_POST_CHARS: usize = 500;
/// The longest post of all, carried in an extension envelope (karma tiers let
/// an author write up to their own limit, at most this). A node that does not
/// know this limit leaves the message an opaque `Dm`: it keeps and relays it,
/// so the chain holds and only the rendering is lost.
pub const MAX_POST_CHARS_EXT: usize = 2000;
pub const MAX_DM_CHARS: usize = 2000;
pub const MAX_DISPLAY_NAME_CHARS: usize = 50;
pub const MAX_BIO_CHARS: usize = 300;
/// Upper bound on an encrypted DM envelope.
pub const MAX_ENVELOPE_BYTES: usize = 12 * 1024;
const SIG_DOMAIN: &[u8] = b"hop/msg/1";

/// Maximum images per post.
pub const MAX_IMAGES: usize = 4;
/// Maximum size of a full image blob.
pub const MAX_IMAGE_BYTES: u32 = 200 * 1024;
/// Maximum size of an inline image preview.
pub const MAX_PREVIEW_BYTES: usize = 1200;
/// Maximum image dimension (either side).
pub const MAX_IMAGE_DIM: u16 = 4096;
/// Maximum size of an inline profile photo.
pub const MAX_AVATAR_BYTES: usize = 4096;
/// First byte of a `Dm` envelope that carries 0.2+ content (see [`Content`]).
pub const EXT_TAG: u8 = 0x02;

/// Image MIME types (`ImageMeta.mime`).
pub const MIME_WEBP: u8 = 0;
pub const MIME_JPEG: u8 = 1;
pub const MIME_PNG: u8 = 2;

pub fn mime_name(m: u8) -> &'static str {
    match m {
        MIME_JPEG => "image/jpeg",
        MIME_PNG => "image/png",
        _ => "image/webp",
    }
}

pub fn mime_from_name(s: &str) -> Option<u8> {
    match s.trim().to_ascii_lowercase().as_str() {
        "image/webp" | "webp" => Some(MIME_WEBP),
        "image/jpeg" | "image/jpg" | "jpeg" | "jpg" => Some(MIME_JPEG),
        "image/png" | "png" => Some(MIME_PNG),
        _ => None,
    }
}

/// Detects WebP, JPEG or PNG by magic bytes.
pub fn sniff_image(bytes: &[u8]) -> Option<u8> {
    if bytes.len() >= 12 && &bytes[..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        Some(MIME_WEBP)
    } else if bytes.len() >= 3 && bytes[..3] == [0xFF, 0xD8, 0xFF] {
        Some(MIME_JPEG)
    } else if bytes.len() >= 8 && bytes[..8] == [0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A] {
        Some(MIME_PNG)
    } else {
        None
    }
}

/// An image attached to a post. The full bytes are a content-addressed blob
/// outside the feed (fetched over `hop/blob/1`); the preview is inline.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ImageMeta {
    /// blake3 of the full image bytes.
    pub hash: [u8; 32],
    pub size: u32,
    pub width: u16,
    pub height: u16,
    /// [`MIME_WEBP`], [`MIME_JPEG`] or [`MIME_PNG`].
    pub mime: u8,
    /// Tiny preview (≤ 32 px long edge, ≤ 1200 bytes).
    pub preview: Vec<u8>,
}

impl ImageMeta {
    pub fn validate(&self) -> Result<(), ProtoError> {
        if self.size == 0 || self.size > MAX_IMAGE_BYTES {
            return Err(ProtoError::Invalid("bad image size".into()));
        }
        if self.width == 0
            || self.height == 0
            || self.width > MAX_IMAGE_DIM
            || self.height > MAX_IMAGE_DIM
        {
            return Err(ProtoError::Invalid("bad image dimensions".into()));
        }
        if self.mime > MIME_PNG {
            return Err(ProtoError::Invalid("bad image type".into()));
        }
        if self.preview.len() > MAX_PREVIEW_BYTES {
            return Err(ProtoError::Invalid("image preview too large".into()));
        }
        Ok(())
    }
}

/// A profile photo change. Absent (`None` in [`Content::Profile`]) = unchanged.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum AvatarField {
    Set(Vec<u8>),
    Clear,
}

/// Message content as the application sees it.
///
/// On the wire, content uses the frozen 0.1 enum ([`WireContent`]) so 0.1
/// nodes keep verifying, storing and relaying every 0.2 message. Content
/// that 0.1 cannot express (a post with images, a profile with a photo, a
/// group message) travels inside the 0.1 `Dm` variant as an *extension
/// envelope*: `EXT_TAG ‖ postcard(Ext)`. 0.1 nodes cannot open it (it is not
/// a DM envelope), so they store and relay it without showing it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Content {
    Post {
        text: String,
        reply_to: Option<MsgId>,
        root: Option<MsgId>,
        quote: Option<MsgId>,
        images: Vec<ImageMeta>,
    },
    Like {
        target: MsgId,
    },
    Unlike {
        target: MsgId,
    },
    Repost {
        target: MsgId,
    },
    Delete {
        target: MsgId,
    },
    Follow {
        feed: PublicKey,
    },
    Unfollow {
        feed: PublicKey,
    },
    Block {
        feed: PublicKey,
    },
    Unblock {
        feed: PublicKey,
    },
    /// `is_pub` marks an always-on pub server; clients ignore its follow edges
    /// when computing hop distances. `avatar: None` leaves the photo unchanged.
    Profile {
        display_name: Option<String>,
        bio: Option<String>,
        is_pub: bool,
        avatar: Option<AvatarField>,
    },
    /// A DM envelope, or an extension envelope this version does not
    /// understand (stored and relayed, never shown).
    Dm {
        envelope: Vec<u8>,
    },
    Invite {
        nonce: [u8; 16],
    },
    /// An encrypted group-chat message (see `group`).
    GroupMsg {
        envelope: Vec<u8>,
    },
    /// Published by a pub: the pubs among its members (feeds it follows
    /// whose profile says `is_pub`). Phones use it to find extra pubs.
    PubDirectory {
        pubs: Vec<PublicKey>,
    },
    // feed: 0.4 polls (extension variants 4 and 5).
    /// Makes the author's earlier plain post `post` a poll. That post's text
    /// lists the question and options, so older versions show a readable
    /// post; this message adds what they cannot express.
    Poll {
        post: MsgId,
        question: String,
        options: Vec<String>,
        /// Unix ms after which votes no longer count.
        closes_at: i64,
    },
    /// A vote in the poll on post `poll`: option index `choice`. A voter's
    /// latest vote (highest seq) cast before the poll closes counts.
    PollVote {
        poll: MsgId,
        choice: u8,
    },
    // feed: photo archive (extension variant 6).
    /// Hides (`archived = true`) or restores the author's own post `post`.
    /// Only its author's message counts, and the latest one (highest seq)
    /// wins. Readers that understand it drop an archived post from profiles,
    /// timelines, search and likes; the post and its replies stay on the
    /// network, and versions before this one keep showing it.
    Archive {
        post: MsgId,
        archived: bool,
    },
    // feed: photo posts (extension variant 7).
    /// Marks the author's earlier post `post`, which carries images, as a
    /// photo: shared with the photo flow rather than a text post that has
    /// pictures attached. The post itself is an ordinary post that every
    /// version shows; this only tells readers that understand it how to
    /// present it. Only its author's message counts. A `quiet` photo goes on
    /// the author's profile but not into followers' home timelines.
    Photo {
        post: MsgId,
        quiet: bool,
    },
    // feed: photo albums (extension variant 8).
    /// Puts the author's photo `post` in the album called `album`, or takes
    /// it out of any album when `album` is empty. The author's latest message
    /// for the post (highest seq) wins. An album exists while some of the
    /// author's photos carry its name; renaming one relabels its photos.
    PhotoAlbum {
        post: MsgId,
        album: String,
    },
    // feed: the album others see first (extension variant 9).
    /// The album that opens first when someone else looks at the author's
    /// photos; empty means all photos. The author's latest one (highest seq)
    /// wins. An album that no longer exists falls back to all photos.
    ProfileAlbum {
        album: String,
    },
    // feed: the photo grid layout others see (extension variant 10).
    /// How the author's media grid is laid out when others look at their
    /// profile. `style` is an app-defined code (0 portrait, 1 square, 2 large,
    /// 3 original); readers that don't know a code use their own default. The
    /// author's latest one (highest seq) wins.
    ProfileGrid {
        style: u8,
    },
    // account: joined by invite (extension variant 11).
    /// Published by someone who accepted a person's (not a pub's) invite:
    /// `inviter`'s invite with `nonce` brought them in. The inviter's own
    /// `Invite { nonce }` and this message together are the signed proof
    /// that the invite was used, which karma's "invited a friend" rule reads.
    /// Only the author's first one (lowest seq) counts.
    Joined {
        inviter: PublicKey,
        nonce: [u8; 16],
    },
    // profile: extension variants 50 to 59 (see `crate::profile_ext`).
    /// The author's link list (#106), shown on their profile: at most 10
    /// links, web, mail or UPI only. The author's latest one (highest seq)
    /// wins; an empty list clears it. Public, like the rest of the profile.
    ProfileLinks {
        links: Vec<crate::profile_ext::ProfileLink>,
    },
    /// The author's epoch keys for some of their friends (#101; see
    /// `crate::friend_keys`): sealed so only the recipients and the author
    /// can open it. Opaque to everyone else.
    FriendKeys {
        envelope: Vec<u8>,
    },
    /// The author's birthday, day and month only (#101), sealed under their
    /// friend key `epoch` (`crate::friend_keys::seal_birthday`). The author's
    /// latest one wins; a sealed `None` stops sharing it.
    Birthday {
        epoch: u32,
        sealed: Vec<u8>,
    },
    /// Whether the author's profile is private (#76): their media posts are
    /// then `PrivatePhoto`s only their friends can open. The author's latest
    /// one wins; none means public. Public itself, so anyone can tell.
    ProfilePrivacy {
        private: bool,
    },
    /// A media post sealed to the author's friends (#76) under their friend
    /// key `epoch` (`crate::friend_keys::seal_photo`); the images are
    /// encrypted blobs whose keys are inside. Opaque to everyone else.
    PrivatePhoto {
        epoch: u32,
        sealed: Vec<u8>,
    },
    /// A group the author (an admin) lists for people around them (#97): its
    /// signed invite link (`crate::group_link`), so friends and friends of
    /// friends can find it and ask to join. `None` takes it off the list.
    /// The author's latest one per group wins.
    PublicGroup {
        group: crate::group::GroupId,
        link: Option<Vec<u8>>,
    },
    // jam: extension variants 80 to 99 (see `crate::jam_ext`).
    /// A Jam's signed events, sealed with the room key
    /// (`crate::jam_room::seal_relay`), so pubs carry them like group
    /// messages. `tag` names the room for those who hold its key.
    JamRelay {
        tag: [u8; 16],
        sealed: Vec<u8>,
    },
    /// "I'm in a Jam", sealed to (some of) the author's friends
    /// (`crate::jam_room::seal_live`).
    JamLive {
        sealed: Vec<u8>,
    },
    /// The song pinned to the author's profile; `None` takes it down. The
    /// author's latest one (highest seq) wins.
    SongOfDay {
        song: Option<crate::jam_ext::SongOfDay>,
    },
    // devices: extension variants 60 to 69 (see `crate::devices`).
    /// The account's linked devices (#126), published by the main device in the account
    /// feed. The highest-seq one wins.
    Devices {
        list: crate::devices::DeviceList,
    },
    /// Own-device sync records, sealed to the account's devices; written in device feeds.
    DeviceSync {
        envelope: Vec<u8>,
    },
    /// The last record a main device writes before the main role moves to device `to`.
    Handover {
        to: PublicKey,
        at_ms: i64,
    },
    /// A handover to `to` that didn't happen; the main device writes on.
    HandoverCancelled {
        to: PublicKey,
    },
}

/// Most pubs a `PubDirectory` lists.
pub const MAX_DIRECTORY_PUBS: usize = 64;

/// The 0.1 content enum, frozen: this is what is encoded and signed.
/// Variant order is part of the wire format: never reorder, never add.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) enum WireContent {
    Post {
        text: String,
        reply_to: Option<MsgId>,
        root: Option<MsgId>,
        quote: Option<MsgId>,
    },
    Like {
        target: MsgId,
    },
    Unlike {
        target: MsgId,
    },
    Repost {
        target: MsgId,
    },
    Delete {
        target: MsgId,
    },
    Follow {
        feed: PublicKey,
    },
    Unfollow {
        feed: PublicKey,
    },
    Block {
        feed: PublicKey,
    },
    Unblock {
        feed: PublicKey,
    },
    Profile {
        display_name: Option<String>,
        bio: Option<String>,
        is_pub: bool,
    },
    Dm {
        envelope: Vec<u8>,
    },
    Invite {
        nonce: [u8; 16],
    },
}

/// 0.2 extension content, carried in a `Dm` envelope after [`EXT_TAG`].
/// Variant order is part of the wire format. Unknown variants (from later
/// versions) leave the message as an opaque `Dm`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
enum Ext {
    Post {
        text: String,
        reply_to: Option<MsgId>,
        root: Option<MsgId>,
        quote: Option<MsgId>,
        images: Vec<ImageMeta>,
    },
    Profile {
        display_name: Option<String>,
        bio: Option<String>,
        is_pub: bool,
        avatar: Option<AvatarField>,
    },
    Group {
        envelope: Vec<u8>,
    },
    PubDirectory {
        pubs: Vec<PublicKey>,
    },
    // feed: 0.4 polls.
    Poll {
        post: MsgId,
        question: String,
        options: Vec<String>,
        closes_at: i64,
    },
    PollVote {
        poll: MsgId,
        choice: u8,
    },
    // feed: photo archive.
    Archive {
        post: MsgId,
        archived: bool,
    },
    // feed: photo posts.
    Photo {
        post: MsgId,
        quiet: bool,
    },
    // feed: photo albums.
    Album {
        post: MsgId,
        album: String,
    },
    // feed: the album others see first.
    DefaultAlbum {
        album: String,
    },
    // feed: the photo grid layout others see.
    Grid {
        style: u8,
    },
    // account: joined by invite.
    Joined {
        inviter: PublicKey,
        nonce: [u8; 16],
    },
}

/// Stable small integer for indexing (`messages.kind` column).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum ContentKind {
    Post = 0,
    Like = 1,
    Unlike = 2,
    Repost = 3,
    Delete = 4,
    Follow = 5,
    Unfollow = 6,
    Block = 7,
    Unblock = 8,
    Profile = 9,
    Dm = 10,
    Invite = 11,
    GroupMsg = 12,
    PubDirectory = 13,
    Poll = 14,         // feed
    PollVote = 15,     // feed
    Archive = 16,      // feed
    Photo = 17,        // feed
    PhotoAlbum = 18,   // feed
    ProfileAlbum = 19, // feed
    ProfileGrid = 20,  // feed
    Joined = 21,       // account
    // profile: 50 to 59 (`crate::profile_ext`).
    ProfileLinks = 50,
    FriendKeys = 51,
    Birthday = 52,
    ProfilePrivacy = 53,
    PrivatePhoto = 54,
    PublicGroup = 55,
    // jam: 80 to 99 (`crate::jam_ext`).
    JamRelay = 80,
    JamLive = 81,
    SongOfDay = 82,
    // devices: 60 to 69 (`crate::devices`).
    Devices = 60,
    DeviceSync = 61,
    Handover = 62,
    HandoverCancelled = 63,
}

// feed: poll limits.
/// Fewest and most options in a poll.
pub const MIN_POLL_OPTIONS: usize = 2;
pub const MAX_POLL_OPTIONS: usize = 4;
/// Longest poll question and option, in characters.
pub const MAX_POLL_QUESTION_CHARS: usize = 200;
pub const MAX_POLL_OPTION_CHARS: usize = 50;

fn chars(s: &str) -> usize {
    s.chars().count()
}

/// NUL and other C0 controls except newline and tab, and the BOM.
pub(crate) fn bad_chars(s: &str) -> bool {
    s.chars()
        .any(|c| (c.is_control() && c != '\n' && c != '\t') || c == '\u{FEFF}')
}

fn ext_envelope(ext: &Ext) -> Result<Vec<u8>, ProtoError> {
    let mut out = vec![EXT_TAG];
    out.extend(postcard::to_allocvec(ext).map_err(|e| ProtoError::Encoding(e.to_string()))?);
    if out.len() > MAX_ENVELOPE_BYTES {
        return Err(ProtoError::TooLarge);
    }
    Ok(out)
}

impl WireContent {
    /// The 0.1 content rules (exactly what a 0.1 node accepts).
    pub(crate) fn validate(&self) -> Result<(), ProtoError> {
        match self {
            WireContent::Post {
                text,
                reply_to,
                root,
                quote,
            } => {
                if chars(text) > MAX_POST_CHARS {
                    return Err(ProtoError::Invalid("post too long".into()));
                }
                if text.trim().is_empty() && quote.is_none() {
                    return Err(ProtoError::Invalid("empty post".into()));
                }
                if bad_chars(text) {
                    return Err(ProtoError::Invalid("control characters in post".into()));
                }
                if root.is_some() && reply_to.is_none() {
                    return Err(ProtoError::Invalid("root without reply_to".into()));
                }
                Ok(())
            }
            WireContent::Profile {
                display_name, bio, ..
            } => validate_profile_text(display_name, bio),
            WireContent::Dm { envelope } => {
                if envelope.len() > MAX_ENVELOPE_BYTES || envelope.is_empty() {
                    return Err(ProtoError::Invalid("bad envelope size".into()));
                }
                Ok(())
            }
            _ => Ok(()),
        }
    }
}

fn validate_profile_text(
    display_name: &Option<String>,
    bio: &Option<String>,
) -> Result<(), ProtoError> {
    if let Some(n) = display_name
        && (chars(n) > MAX_DISPLAY_NAME_CHARS || n.contains('\n') || bad_chars(n))
    {
        return Err(ProtoError::Invalid("bad display name".into()));
    }
    if let Some(b) = bio
        && (chars(b) > MAX_BIO_CHARS || bad_chars(b))
    {
        return Err(ProtoError::Invalid("bad bio".into()));
    }
    Ok(())
}

/// Longest album name, in characters.
pub const MAX_ALBUM_CHARS: usize = 30;

// feed: album names are short, single-line and already trimmed, so equal names compare equal.
fn validate_album(album: &str) -> Result<(), ProtoError> {
    if chars(album) > MAX_ALBUM_CHARS
        || album.contains('\n')
        || bad_chars(album)
        || album != album.trim()
    {
        return Err(ProtoError::Invalid("bad album name".into()));
    }
    Ok(())
}

// feed: poll validation.
fn validate_poll(question: &str, options: &[String], closes_at: i64) -> Result<(), ProtoError> {
    let q = question.trim();
    if q.is_empty() || chars(question) > MAX_POLL_QUESTION_CHARS || bad_chars(question) {
        return Err(ProtoError::Invalid("bad poll question".into()));
    }
    if options.len() < MIN_POLL_OPTIONS || options.len() > MAX_POLL_OPTIONS {
        return Err(ProtoError::Invalid("a poll has 2 to 4 options".into()));
    }
    for o in options {
        if o.trim().is_empty()
            || chars(o) > MAX_POLL_OPTION_CHARS
            || o.contains('\n')
            || bad_chars(o)
        {
            return Err(ProtoError::Invalid("bad poll option".into()));
        }
    }
    if closes_at <= 0 {
        return Err(ProtoError::Invalid("bad poll end time".into()));
    }
    Ok(())
}

impl Content {
    /// A text post without images.
    pub fn post(
        text: impl Into<String>,
        reply_to: Option<MsgId>,
        root: Option<MsgId>,
        quote: Option<MsgId>,
    ) -> Content {
        Content::Post {
            text: text.into(),
            reply_to,
            root,
            quote,
            images: Vec::new(),
        }
    }

    /// The content alone, as its canonical wire encoding (used where content travels
    /// unsigned, e.g. a linked device's request to its main device).
    pub fn to_bytes(&self) -> Result<Vec<u8>, ProtoError> {
        self.validate()?;
        let wire = self.to_wire()?;
        wire.validate()?;
        if Content::from_wire(wire.clone()) != *self {
            return Err(ProtoError::Invalid("content does not round-trip".into()));
        }
        postcard::to_allocvec(&wire).map_err(|e| ProtoError::Encoding(e.to_string()))
    }

    /// Reads [`Content::to_bytes`]: whole, canonical and within limits, or `None`.
    pub fn from_bytes(bytes: &[u8]) -> Option<Content> {
        let (wire, rest): (WireContent, &[u8]) = postcard::take_from_bytes(bytes).ok()?;
        if !rest.is_empty() || postcard::to_allocvec(&wire).ok().as_deref() != Some(bytes) {
            return None;
        }
        wire.validate().ok()?;
        let c = Content::from_wire(wire);
        c.validate().ok()?;
        Some(c)
    }

    pub fn kind(&self) -> ContentKind {
        match self {
            Content::Post { .. } => ContentKind::Post,
            Content::Like { .. } => ContentKind::Like,
            Content::Unlike { .. } => ContentKind::Unlike,
            Content::Repost { .. } => ContentKind::Repost,
            Content::Delete { .. } => ContentKind::Delete,
            Content::Follow { .. } => ContentKind::Follow,
            Content::Unfollow { .. } => ContentKind::Unfollow,
            Content::Block { .. } => ContentKind::Block,
            Content::Unblock { .. } => ContentKind::Unblock,
            Content::Profile { .. } => ContentKind::Profile,
            Content::Dm { .. } => ContentKind::Dm,
            Content::Invite { .. } => ContentKind::Invite,
            Content::GroupMsg { .. } => ContentKind::GroupMsg,
            Content::PubDirectory { .. } => ContentKind::PubDirectory,
            Content::Poll { .. } => ContentKind::Poll,
            Content::PollVote { .. } => ContentKind::PollVote,
            Content::Archive { .. } => ContentKind::Archive,
            Content::Photo { .. } => ContentKind::Photo,
            Content::PhotoAlbum { .. } => ContentKind::PhotoAlbum,
            Content::ProfileAlbum { .. } => ContentKind::ProfileAlbum,
            Content::ProfileGrid { .. } => ContentKind::ProfileGrid,
            Content::Joined { .. } => ContentKind::Joined,
            Content::ProfileLinks { .. } => ContentKind::ProfileLinks,
            Content::FriendKeys { .. } => ContentKind::FriendKeys,
            Content::Birthday { .. } => ContentKind::Birthday,
            Content::ProfilePrivacy { .. } => ContentKind::ProfilePrivacy,
            Content::PrivatePhoto { .. } => ContentKind::PrivatePhoto,
            Content::PublicGroup { .. } => ContentKind::PublicGroup,
            Content::JamRelay { .. } => ContentKind::JamRelay,
            Content::JamLive { .. } => ContentKind::JamLive,
            Content::SongOfDay { .. } => ContentKind::SongOfDay,
            Content::Devices { .. } => ContentKind::Devices,
            Content::DeviceSync { .. } => ContentKind::DeviceSync,
            Content::Handover { .. } => ContentKind::Handover,
            Content::HandoverCancelled { .. } => ContentKind::HandoverCancelled,
        }
    }

    /// Checks content-level limits. Called on publish, and on ingest for
    /// content decoded from an extension envelope.
    pub fn validate(&self) -> Result<(), ProtoError> {
        match self {
            Content::Post {
                text,
                reply_to,
                root,
                quote,
                images,
            } => {
                // The content limit is the long one: anything over the 0.1
                // limit rides the extension envelope (see `to_wire`).
                if chars(text) > MAX_POST_CHARS_EXT {
                    return Err(ProtoError::Invalid("post too long".into()));
                }
                if text.trim().is_empty() && quote.is_none() && images.is_empty() {
                    return Err(ProtoError::Invalid("empty post".into()));
                }
                if bad_chars(text) {
                    return Err(ProtoError::Invalid("control characters in post".into()));
                }
                if root.is_some() && reply_to.is_none() {
                    return Err(ProtoError::Invalid("root without reply_to".into()));
                }
                if images.len() > MAX_IMAGES {
                    return Err(ProtoError::Invalid("too many images".into()));
                }
                for i in images {
                    i.validate()?;
                }
                Ok(())
            }
            Content::Profile {
                display_name,
                bio,
                avatar,
                ..
            } => {
                validate_profile_text(display_name, bio)?;
                if let Some(AvatarField::Set(bytes)) = avatar
                    && (bytes.is_empty()
                        || bytes.len() > MAX_AVATAR_BYTES
                        || sniff_image(bytes).is_none())
                {
                    return Err(ProtoError::Invalid(
                        "profile photo must be a WebP, JPEG or PNG of at most 4096 bytes".into(),
                    ));
                }
                Ok(())
            }
            Content::PubDirectory { pubs } => {
                if pubs.len() > MAX_DIRECTORY_PUBS {
                    return Err(ProtoError::Invalid("pub directory too long".into()));
                }
                let mut seen = std::collections::HashSet::new();
                if !pubs.iter().all(|p| seen.insert(*p)) {
                    return Err(ProtoError::Invalid("duplicate pub in directory".into()));
                }
                Ok(())
            }
            Content::Dm { envelope } | Content::GroupMsg { envelope } => {
                if envelope.len() > MAX_ENVELOPE_BYTES || envelope.is_empty() {
                    return Err(ProtoError::Invalid("bad envelope size".into()));
                }
                Ok(())
            }
            Content::Poll {
                question,
                options,
                closes_at,
                ..
            } => validate_poll(question, options, *closes_at),
            Content::PollVote { choice, .. } => {
                if *choice as usize >= MAX_POLL_OPTIONS {
                    return Err(ProtoError::Invalid("bad poll choice".into()));
                }
                Ok(())
            }
            Content::PhotoAlbum { album, .. } => validate_album(album),
            Content::ProfileAlbum { album } => validate_album(album),
            Content::ProfileLinks { links } => crate::profile_ext::validate_links(links),
            Content::FriendKeys { envelope } => crate::profile_ext::validate_sealed(envelope),
            Content::Birthday { sealed, .. } => crate::profile_ext::validate_sealed(sealed),
            Content::PrivatePhoto { sealed, .. } => crate::profile_ext::validate_sealed(sealed),
            Content::PublicGroup { group, link } => {
                crate::profile_ext::validate_public_group(group, link.as_deref())
            }
            Content::JamRelay { sealed, .. } | Content::JamLive { sealed } => {
                crate::jam_ext::validate_sealed(sealed)
            }
            Content::SongOfDay { song: Some(s) } => s.validate(),
            Content::Devices { list } => list.validate(),
            Content::DeviceSync { envelope } => crate::devices::validate_sync(envelope),
            Content::Handover { to, .. } | Content::HandoverCancelled { to } => {
                crate::keys::x25519_public(to).map(|_| ())
            }
            _ => Ok(()),
        }
    }

    /// Maps to the frozen 0.1 wire enum (extension envelope where needed).
    pub(crate) fn to_wire(&self) -> Result<WireContent, ProtoError> {
        Ok(match self.clone() {
            Content::Post {
                text,
                reply_to,
                root,
                quote,
                images,
            } => {
                // A plain, short post stays plain wire content, which every
                // node back to 0.1 reads. Images, or a post longer than 0.1
                // accepts, ride the extension envelope instead.
                if images.is_empty() && chars(&text) <= MAX_POST_CHARS {
                    WireContent::Post {
                        text,
                        reply_to,
                        root,
                        quote,
                    }
                } else {
                    WireContent::Dm {
                        envelope: ext_envelope(&Ext::Post {
                            text,
                            reply_to,
                            root,
                            quote,
                            images,
                        })?,
                    }
                }
            }
            Content::Like { target } => WireContent::Like { target },
            Content::Unlike { target } => WireContent::Unlike { target },
            Content::Repost { target } => WireContent::Repost { target },
            Content::Delete { target } => WireContent::Delete { target },
            Content::Follow { feed } => WireContent::Follow { feed },
            Content::Unfollow { feed } => WireContent::Unfollow { feed },
            Content::Block { feed } => WireContent::Block { feed },
            Content::Unblock { feed } => WireContent::Unblock { feed },
            Content::Profile {
                display_name,
                bio,
                is_pub,
                avatar,
            } => match avatar {
                None => WireContent::Profile {
                    display_name,
                    bio,
                    is_pub,
                },
                Some(a) => WireContent::Dm {
                    envelope: ext_envelope(&Ext::Profile {
                        display_name,
                        bio,
                        is_pub,
                        avatar: Some(a),
                    })?,
                },
            },
            Content::Dm { envelope } => WireContent::Dm { envelope },
            Content::Invite { nonce } => WireContent::Invite { nonce },
            Content::GroupMsg { envelope } => WireContent::Dm {
                envelope: ext_envelope(&Ext::Group { envelope })?,
            },
            Content::PubDirectory { pubs } => WireContent::Dm {
                envelope: ext_envelope(&Ext::PubDirectory { pubs })?,
            },
            Content::Poll {
                post,
                question,
                options,
                closes_at,
            } => WireContent::Dm {
                envelope: ext_envelope(&Ext::Poll {
                    post,
                    question,
                    options,
                    closes_at,
                })?,
            },
            Content::PollVote { poll, choice } => WireContent::Dm {
                envelope: ext_envelope(&Ext::PollVote { poll, choice })?,
            },
            Content::Archive { post, archived } => WireContent::Dm {
                envelope: ext_envelope(&Ext::Archive { post, archived })?,
            },
            Content::Photo { post, quiet } => WireContent::Dm {
                envelope: ext_envelope(&Ext::Photo { post, quiet })?,
            },
            Content::PhotoAlbum { post, album } => WireContent::Dm {
                envelope: ext_envelope(&Ext::Album { post, album })?,
            },
            Content::ProfileAlbum { album } => WireContent::Dm {
                envelope: ext_envelope(&Ext::DefaultAlbum { album })?,
            },
            Content::ProfileGrid { style } => WireContent::Dm {
                envelope: ext_envelope(&Ext::Grid { style })?,
            },
            Content::Joined { inviter, nonce } => WireContent::Dm {
                envelope: ext_envelope(&Ext::Joined { inviter, nonce })?,
            },
            Content::ProfileLinks { links } => WireContent::Dm {
                envelope: crate::profile_ext::envelope(
                    crate::profile_ext::EXT_PROFILE_LINKS,
                    &crate::profile_ext::LinksBody { links },
                )?,
            },
            Content::FriendKeys { envelope } => WireContent::Dm {
                envelope: crate::profile_ext::envelope(
                    crate::profile_ext::EXT_FRIEND_KEYS,
                    &crate::profile_ext::FriendKeysBody { envelope },
                )?,
            },
            Content::Birthday { epoch, sealed } => WireContent::Dm {
                envelope: crate::profile_ext::envelope(
                    crate::profile_ext::EXT_BIRTHDAY,
                    &crate::profile_ext::BirthdayBody { epoch, sealed },
                )?,
            },
            Content::ProfilePrivacy { private } => WireContent::Dm {
                envelope: crate::profile_ext::envelope(
                    crate::profile_ext::EXT_PROFILE_PRIVACY,
                    &crate::profile_ext::PrivacyBody { private },
                )?,
            },
            Content::PrivatePhoto { epoch, sealed } => WireContent::Dm {
                envelope: crate::profile_ext::envelope(
                    crate::profile_ext::EXT_PRIVATE_PHOTO,
                    &crate::profile_ext::BirthdayBody { epoch, sealed },
                )?,
            },
            Content::PublicGroup { group, link } => WireContent::Dm {
                envelope: crate::profile_ext::envelope(
                    crate::profile_ext::EXT_PUBLIC_GROUP,
                    &crate::profile_ext::PublicGroupBody { group, link },
                )?,
            },
            Content::JamRelay { tag, sealed } => WireContent::Dm {
                envelope: crate::jam_ext::envelope(
                    crate::jam_ext::EXT_JAM_RELAY,
                    &crate::jam_ext::RelayBody { tag, sealed },
                )?,
            },
            Content::JamLive { sealed } => WireContent::Dm {
                envelope: crate::jam_ext::envelope(
                    crate::jam_ext::EXT_JAM_LIVE,
                    &crate::jam_ext::LiveBody { sealed },
                )?,
            },
            Content::SongOfDay { song } => WireContent::Dm {
                envelope: crate::jam_ext::envelope(
                    crate::jam_ext::EXT_SONG_OF_DAY,
                    &crate::jam_ext::SongBody { song },
                )?,
            },
            Content::Devices { list } => WireContent::Dm {
                envelope: crate::devices::envelope(
                    crate::devices::EXT_DEVICES,
                    &crate::devices::DevicesBody { list },
                )?,
            },
            Content::DeviceSync { envelope } => WireContent::Dm {
                envelope: crate::devices::envelope(
                    crate::devices::EXT_DEVICE_SYNC,
                    &crate::devices::SyncBody { envelope },
                )?,
            },
            Content::Handover { to, at_ms } => WireContent::Dm {
                envelope: crate::devices::envelope(
                    crate::devices::EXT_HANDOVER,
                    &crate::devices::HandoverBody {
                        version: crate::devices::DEVICES_VERSION,
                        to,
                        at_ms,
                    },
                )?,
            },
            Content::HandoverCancelled { to } => WireContent::Dm {
                envelope: crate::devices::envelope(
                    crate::devices::EXT_HANDOVER_CANCELLED,
                    &crate::devices::CancelBody { to },
                )?,
            },
        })
    }

    /// Interprets wire content. Never fails: anything 0.1 accepts maps to
    /// some `Content`, so 0.1 and 0.2 nodes accept exactly the same messages
    /// (a difference would stall replication of a feed on one side).
    pub(crate) fn from_wire(w: WireContent) -> Content {
        match w {
            WireContent::Post {
                text,
                reply_to,
                root,
                quote,
            } => Content::Post {
                text,
                reply_to,
                root,
                quote,
                images: Vec::new(),
            },
            WireContent::Like { target } => Content::Like { target },
            WireContent::Unlike { target } => Content::Unlike { target },
            WireContent::Repost { target } => Content::Repost { target },
            WireContent::Delete { target } => Content::Delete { target },
            WireContent::Follow { feed } => Content::Follow { feed },
            WireContent::Unfollow { feed } => Content::Unfollow { feed },
            WireContent::Block { feed } => Content::Block { feed },
            WireContent::Unblock { feed } => Content::Unblock { feed },
            WireContent::Profile {
                display_name,
                bio,
                is_pub,
            } => Content::Profile {
                display_name,
                bio,
                is_pub,
                avatar: None,
            },
            WireContent::Dm { envelope } => match Self::from_ext(&envelope) {
                Some(c) => c,
                None => Content::Dm { envelope },
            },
            WireContent::Invite { nonce } => Content::Invite { nonce },
        }
    }

    /// Rich content from an extension envelope, only if it is well formed,
    /// within limits and canonical (re-encodes to the same bytes).
    pub(crate) fn from_ext(envelope: &[u8]) -> Option<Content> {
        let (&tag, body) = envelope.split_first()?;
        if tag != EXT_TAG {
            return None;
        }
        // profile: explicit indices 50 to 59.
        if let Some((index, rest)) = crate::profile_ext::split(body) {
            let c = match index {
                crate::profile_ext::EXT_PROFILE_LINKS => {
                    let b: crate::profile_ext::LinksBody = crate::profile_ext::body(rest)?;
                    Content::ProfileLinks { links: b.links }
                }
                crate::profile_ext::EXT_FRIEND_KEYS => {
                    let b: crate::profile_ext::FriendKeysBody = crate::profile_ext::body(rest)?;
                    Content::FriendKeys {
                        envelope: b.envelope,
                    }
                }
                crate::profile_ext::EXT_BIRTHDAY => {
                    let b: crate::profile_ext::BirthdayBody = crate::profile_ext::body(rest)?;
                    Content::Birthday {
                        epoch: b.epoch,
                        sealed: b.sealed,
                    }
                }
                crate::profile_ext::EXT_PROFILE_PRIVACY => {
                    let b: crate::profile_ext::PrivacyBody = crate::profile_ext::body(rest)?;
                    Content::ProfilePrivacy { private: b.private }
                }
                crate::profile_ext::EXT_PRIVATE_PHOTO => {
                    // Same shape as a birthday: an epoch and a sealed body.
                    let b: crate::profile_ext::BirthdayBody = crate::profile_ext::body(rest)?;
                    Content::PrivatePhoto {
                        epoch: b.epoch,
                        sealed: b.sealed,
                    }
                }
                crate::profile_ext::EXT_PUBLIC_GROUP => {
                    let b: crate::profile_ext::PublicGroupBody = crate::profile_ext::body(rest)?;
                    Content::PublicGroup {
                        group: b.group,
                        link: b.link,
                    }
                }
                _ => return None,
            };
            c.validate().ok()?;
            return match c.to_wire() {
                Ok(WireContent::Dm { envelope: e }) if e == envelope => Some(c),
                _ => None,
            };
        }
        // devices: explicit indices 60 to 69.
        if let Some((index, rest)) = crate::devices::split(body) {
            let c = match index {
                crate::devices::EXT_DEVICES => {
                    let b: crate::devices::DevicesBody = crate::devices::body(rest)?;
                    Content::Devices { list: b.list }
                }
                crate::devices::EXT_DEVICE_SYNC => {
                    let b: crate::devices::SyncBody = crate::devices::body(rest)?;
                    Content::DeviceSync {
                        envelope: b.envelope,
                    }
                }
                crate::devices::EXT_HANDOVER => {
                    let b: crate::devices::HandoverBody = crate::devices::body(rest)?;
                    if b.version != crate::devices::DEVICES_VERSION {
                        return None;
                    }
                    Content::Handover {
                        to: b.to,
                        at_ms: b.at_ms,
                    }
                }
                crate::devices::EXT_HANDOVER_CANCELLED => {
                    let b: crate::devices::CancelBody = crate::devices::body(rest)?;
                    Content::HandoverCancelled { to: b.to }
                }
                _ => return None,
            };
            c.validate().ok()?;
            return match c.to_wire() {
                Ok(WireContent::Dm { envelope: e }) if e == envelope => Some(c),
                _ => None,
            };
        }
        // jam: explicit indices 80 to 99.
        if let Some((index, rest)) = crate::jam_ext::split(body) {
            let c = match index {
                crate::jam_ext::EXT_JAM_RELAY => {
                    let b: crate::jam_ext::RelayBody = crate::jam_ext::body(rest)?;
                    Content::JamRelay {
                        tag: b.tag,
                        sealed: b.sealed,
                    }
                }
                crate::jam_ext::EXT_JAM_LIVE => {
                    let b: crate::jam_ext::LiveBody = crate::jam_ext::body(rest)?;
                    Content::JamLive { sealed: b.sealed }
                }
                crate::jam_ext::EXT_SONG_OF_DAY => {
                    let b: crate::jam_ext::SongBody = crate::jam_ext::body(rest)?;
                    Content::SongOfDay { song: b.song }
                }
                _ => return None,
            };
            c.validate().ok()?;
            return match c.to_wire() {
                Ok(WireContent::Dm { envelope: e }) if e == envelope => Some(c),
                _ => None,
            };
        }
        let (ext, rest): (Ext, &[u8]) = postcard::take_from_bytes(body).ok()?;
        if !rest.is_empty() {
            return None;
        }
        let c = match ext {
            Ext::Post {
                text,
                reply_to,
                root,
                quote,
                images,
            } => Content::Post {
                text,
                reply_to,
                root,
                quote,
                images,
            },
            Ext::Profile {
                display_name,
                bio,
                is_pub,
                avatar,
            } => Content::Profile {
                display_name,
                bio,
                is_pub,
                avatar,
            },
            Ext::Group { envelope } => Content::GroupMsg { envelope },
            Ext::PubDirectory { pubs } => Content::PubDirectory { pubs },
            Ext::Poll {
                post,
                question,
                options,
                closes_at,
            } => Content::Poll {
                post,
                question,
                options,
                closes_at,
            },
            Ext::PollVote { poll, choice } => Content::PollVote { poll, choice },
            Ext::Archive { post, archived } => Content::Archive { post, archived },
            Ext::Photo { post, quiet } => Content::Photo { post, quiet },
            Ext::Album { post, album } => Content::PhotoAlbum { post, album },
            Ext::DefaultAlbum { album } => Content::ProfileAlbum { album },
            Ext::Grid { style } => Content::ProfileGrid { style },
            Ext::Joined { inviter, nonce } => Content::Joined { inviter, nonce },
        };
        c.validate().ok()?;
        match c.to_wire() {
            Ok(WireContent::Dm { envelope: e }) if e == envelope => Some(c),
            _ => None,
        }
    }
}

#[derive(Serialize)]
struct UnsignedRef<'a> {
    version: u8,
    author: &'a PublicKey,
    seq: u64,
    prev: &'a Option<Hash>,
    ts: i64,
    content: &'a WireContent,
}

#[derive(Deserialize)]
struct WireOwned {
    version: u8,
    author: PublicKey,
    seq: u64,
    prev: Option<Hash>,
    ts: i64,
    content: WireContent,
    sig: Signature,
}

/// A decoded message whose signature, encoding and limits have been checked.
/// Chain validity (seq/prev) is checked by the store against the feed head.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Message {
    pub author: PublicKey,
    pub seq: u64,
    pub prev: Option<Hash>,
    pub ts: i64,
    pub content: Content,
    pub sig: Signature,
    /// Canonical wire bytes.
    pub raw: Vec<u8>,
    /// blake3(raw).
    pub id: MsgId,
}

fn unsigned_bytes(
    author: &PublicKey,
    seq: u64,
    prev: &Option<Hash>,
    ts: i64,
    content: &WireContent,
) -> Result<Vec<u8>, ProtoError> {
    postcard::to_allocvec(&UnsignedRef {
        version: MESSAGE_VERSION,
        author,
        seq,
        prev,
        ts,
        content,
    })
    .map_err(|e| ProtoError::Encoding(e.to_string()))
}

fn signing_input(unsigned: &[u8]) -> Vec<u8> {
    let mut v = Vec::with_capacity(SIG_DOMAIN.len() + unsigned.len());
    v.extend_from_slice(SIG_DOMAIN);
    v.extend_from_slice(unsigned);
    v
}

impl Message {
    /// Builds and signs a message. `prev` must be the id of message `seq - 1`.
    pub fn create(
        identity: &Identity,
        seq: u64,
        prev: Option<Hash>,
        ts: i64,
        content: Content,
    ) -> Result<Message, ProtoError> {
        if seq == 0 || (seq == 1) != prev.is_none() {
            return Err(ProtoError::Invalid("seq/prev mismatch".into()));
        }
        content.validate()?;
        let wire = content.to_wire()?;
        wire.validate()?;
        // The content must survive the wire mapping unchanged (e.g. a `Dm`
        // envelope that looks like an extension envelope is refused).
        if Content::from_wire(wire.clone()) != content {
            return Err(ProtoError::Invalid("content does not round-trip".into()));
        }
        let author = identity.public();
        let unsigned = unsigned_bytes(&author, seq, &prev, ts, &wire)?;
        let sig = identity.sign(&signing_input(&unsigned));
        let mut raw = unsigned;
        raw.extend_from_slice(&sig.0);
        if raw.len() > MAX_MESSAGE_SIZE {
            return Err(ProtoError::TooLarge);
        }
        let id = Hash::of(&raw);
        Ok(Message {
            author,
            seq,
            prev,
            ts,
            content,
            sig,
            raw,
            id,
        })
    }

    /// Decodes and fully verifies wire bytes. Never panics on any input.
    pub fn decode(raw: &[u8]) -> Result<Message, ProtoError> {
        if raw.len() > MAX_MESSAGE_SIZE {
            return Err(ProtoError::TooLarge);
        }
        if raw.len() < 64 + 1 + 32 {
            return Err(ProtoError::Encoding("message too short".into()));
        }
        let (w, rest): (WireOwned, &[u8]) =
            postcard::take_from_bytes(raw).map_err(|e| ProtoError::Encoding(e.to_string()))?;
        if !rest.is_empty() {
            return Err(ProtoError::Encoding("trailing bytes".into()));
        }
        if w.version != MESSAGE_VERSION {
            return Err(ProtoError::UnsupportedVersion(w.version));
        }
        if w.seq == 0 || (w.seq == 1) != w.prev.is_none() {
            return Err(ProtoError::Invalid("seq/prev mismatch".into()));
        }
        w.content.validate()?;
        // Canonicity: re-encoding must reproduce the exact bytes, so ids are unique.
        let unsigned = unsigned_bytes(&w.author, w.seq, &w.prev, w.ts, &w.content)?;
        if unsigned.len() + 64 != raw.len() || unsigned[..] != raw[..unsigned.len()] {
            return Err(ProtoError::Encoding("non-canonical encoding".into()));
        }
        w.author.verify(&signing_input(&unsigned), &w.sig)?;
        Ok(Message {
            author: w.author,
            seq: w.seq,
            prev: w.prev,
            ts: w.ts,
            content: Content::from_wire(w.content),
            sig: w.sig,
            raw: raw.to_vec(),
            id: Hash::of(raw),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    fn post(text: &str) -> Content {
        Content::post(text, None, None, None)
    }

    #[test]
    fn roundtrip() {
        let id = Identity::generate();
        let m1 = Message::create(&id, 1, None, 1000, post("hello")).unwrap();
        let d = Message::decode(&m1.raw).unwrap();
        assert_eq!(d, m1);
        let m2 =
            Message::create(&id, 2, Some(m1.id), 1001, Content::Like { target: m1.id }).unwrap();
        assert_eq!(Message::decode(&m2.raw).unwrap(), m2);
    }

    #[test]
    fn all_variants_roundtrip() {
        let id = Identity::generate();
        let other = Identity::generate().public();
        let h = Hash::of(b"x");
        let contents = vec![
            post("p"),
            Content::post("r", Some(h), Some(h), Some(h)),
            Content::Like { target: h },
            Content::Unlike { target: h },
            Content::Repost { target: h },
            Content::Delete { target: h },
            Content::Follow { feed: other },
            Content::Unfollow { feed: other },
            Content::Block { feed: other },
            Content::Unblock { feed: other },
            Content::Profile {
                display_name: Some("Ann".into()),
                bio: None,
                is_pub: false,
                avatar: None,
            },
            Content::Dm {
                envelope: vec![1, 2, 3],
            },
            Content::Invite { nonce: [7; 16] },
        ];
        let mut prev = None;
        for (i, c) in contents.into_iter().enumerate() {
            let m = Message::create(&id, i as u64 + 1, prev, 5, c).unwrap();
            assert_eq!(Message::decode(&m.raw).unwrap(), m);
            prev = Some(m.id);
        }
    }

    #[test]
    fn tamper_detected() {
        let id = Identity::generate();
        let m = Message::create(&id, 1, None, 1000, post("hello world")).unwrap();
        for i in 0..m.raw.len() {
            let mut t = m.raw.clone();
            t[i] ^= 0x01;
            assert!(Message::decode(&t).is_err(), "tamper at byte {i} accepted");
        }
        let mut t = m.raw.clone();
        t.push(0);
        assert!(Message::decode(&t).is_err());
        assert!(Message::decode(&m.raw[..m.raw.len() - 1]).is_err());
    }

    #[test]
    fn signature_by_other_key_rejected() {
        let a = Identity::generate();
        let b = Identity::generate();
        let m = Message::create(&a, 1, None, 1, post("x")).unwrap();
        // Replace author bytes with b's key: signature no longer valid.
        let mut t = m.raw.clone();
        t[1..33].copy_from_slice(b.public().as_bytes());
        assert!(matches!(Message::decode(&t), Err(ProtoError::BadSignature)));
    }

    #[test]
    fn limits() {
        let id = Identity::generate();
        // karma: past 500 a post rides the extension envelope, so it is made, not refused;
        // MAX_POST_CHARS_EXT is where every node stops, whatever the author's tier.
        assert!(Message::create(&id, 1, None, 1, post(&"a".repeat(501))).is_ok());
        assert!(Message::create(&id, 1, None, 1, post(&"é".repeat(MAX_POST_CHARS_EXT))).is_ok());
        assert!(
            Message::create(&id, 1, None, 1, post(&"a".repeat(MAX_POST_CHARS_EXT + 1))).is_err()
        );
        assert!(Message::create(&id, 1, None, 1, post(&"é".repeat(500))).is_ok());
        assert!(Message::create(&id, 1, None, 1, post("   ")).is_err());
        assert!(Message::create(&id, 1, None, 1, post("a\0b")).is_err());
        assert!(Message::create(&id, 2, None, 1, post("a")).is_err());
        assert!(Message::create(&id, 1, Some(Hash::of(b"")), 1, post("a")).is_err());
        assert!(Message::create(&id, 0, None, 1, post("a")).is_err());
        let big = Content::Dm {
            envelope: vec![0; MAX_ENVELOPE_BYTES + 1],
        };
        assert!(Message::create(&id, 1, None, 1, big).is_err());
        assert!(Message::decode(&vec![0u8; MAX_MESSAGE_SIZE + 1]).is_err());
    }

    fn img(size: u32) -> ImageMeta {
        ImageMeta {
            hash: [1; 32],
            size,
            width: 640,
            height: 480,
            mime: MIME_WEBP,
            preview: vec![0; 100],
        }
    }

    fn with_images(images: Vec<ImageMeta>) -> Content {
        Content::Post {
            text: "pics".into(),
            reply_to: None,
            root: None,
            quote: None,
            images,
        }
    }

    #[test]
    fn image_and_avatar_limits() {
        let id = Identity::generate();
        let ok = |c: Content| Message::create(&id, 1, None, 1, c).is_ok();
        assert!(ok(with_images(vec![img(1); 4])));
        assert!(!ok(with_images(vec![img(1); 5])));
        assert!(!ok(with_images(vec![img(0)])));
        assert!(!ok(with_images(vec![img(MAX_IMAGE_BYTES + 1)])));
        let mut big_preview = img(10);
        big_preview.preview = vec![0; MAX_PREVIEW_BYTES + 1];
        assert!(!ok(with_images(vec![big_preview])));
        let mut zero_w = img(10);
        zero_w.width = 0;
        assert!(!ok(with_images(vec![zero_w])));
        let mut bad_mime = img(10);
        bad_mime.mime = 3;
        assert!(!ok(with_images(vec![bad_mime])));
        let mut image_only = with_images(vec![img(5)]);
        if let Content::Post { text, .. } = &mut image_only {
            text.clear();
        }
        assert!(ok(image_only));
        let avatar = |bytes: Vec<u8>| Content::Profile {
            display_name: None,
            bio: None,
            is_pub: false,
            avatar: Some(AvatarField::Set(bytes)),
        };
        let png = |n: usize| {
            let mut v = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
            v.resize(n, 0);
            v
        };
        assert!(ok(avatar(png(MAX_AVATAR_BYTES))));
        assert!(!ok(avatar(png(MAX_AVATAR_BYTES + 1))));
        assert!(!ok(avatar(vec![0u8; 100])));
        assert!(ok(avatar(vec![0xFF, 0xD8, 0xFF, 0xE0])));
        assert_eq!(sniff_image(b"RIFF1234WEBPVP8 "), Some(MIME_WEBP));
        assert_eq!(mime_from_name("image/jpeg"), Some(MIME_JPEG));
        assert_eq!(mime_name(MIME_PNG), "image/png");
    }

    #[test]
    fn plain_content_keeps_the_01_encoding() {
        // No images / no avatar change: byte-identical to what 0.1 produced.
        let id = Identity::generate();
        let m = Message::create(&id, 1, None, 1, post("hi")).unwrap();
        assert_eq!(m.raw[1 + 32 + 1 + 1 + 1], 0, "variant 0 = Post");
        let p = Message::create(
            &id,
            1,
            None,
            1,
            Content::Profile {
                display_name: Some("a".into()),
                bio: None,
                is_pub: false,
                avatar: None,
            },
        )
        .unwrap();
        assert_eq!(
            Message::decode(&p.raw).unwrap().content.kind(),
            ContentKind::Profile
        );
        let g = Message::create(
            &id,
            1,
            None,
            1,
            Content::GroupMsg {
                envelope: vec![1, 2, 3],
            },
        )
        .unwrap();
        assert_eq!(
            Message::decode(&g.raw).unwrap().content,
            Content::GroupMsg {
                envelope: vec![1, 2, 3]
            }
        );
        let dir = Content::PubDirectory {
            pubs: vec![PublicKey([1; 32]), PublicKey([2; 32])],
        };
        let d = Message::create(&id, 1, None, 1, dir.clone()).unwrap();
        let back = Message::decode(&d.raw).unwrap();
        assert_eq!(back.content, dir);
        assert_eq!(back.content.kind(), ContentKind::PubDirectory);
        assert!(
            Message::create(
                &id,
                1,
                None,
                1,
                Content::PubDirectory {
                    pubs: vec![PublicKey([1; 32]), PublicKey([1; 32])]
                }
            )
            .is_err()
        );
    }

    // feed: polls.
    fn poll(options: &[&str], closes_at: i64) -> Content {
        Content::Poll {
            post: Hash::of(b"anchor"),
            question: "Lunch?".into(),
            options: options.iter().map(|o| o.to_string()).collect(),
            closes_at,
        }
    }

    #[test]
    fn polls_roundtrip_as_extensions() {
        let id = Identity::generate();
        let contents = [
            poll(&["Ramen", "Tacos"], 1_000),
            poll(&["a", "b", "c", "d"], i64::MAX),
            Content::PollVote {
                poll: Hash::of(b"anchor"),
                choice: 3,
            },
        ];
        for c in contents {
            let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
            // Carried in the frozen Dm variant (index 10) as an extension.
            assert!(
                matches!(c.to_wire().unwrap(), WireContent::Dm { ref envelope } if envelope[0] == EXT_TAG)
            );
            assert_eq!(Message::decode(&m.raw).unwrap().content, c);
        }
    }

    #[test]
    fn poll_limits() {
        let id = Identity::generate();
        let ok = |c: Content| Message::create(&id, 1, None, 1, c).is_ok();
        assert!(!ok(poll(&["only one"], 1)));
        assert!(!ok(poll(&["a", "b", "c", "d", "e"], 1)));
        assert!(!ok(poll(&["a", " "], 1)));
        assert!(!ok(poll(&["a", "two\nlines"], 1)));
        assert!(!ok(poll(&["a", &"x".repeat(MAX_POLL_OPTION_CHARS + 1)], 1)));
        assert!(ok(poll(&["a", &"é".repeat(MAX_POLL_OPTION_CHARS)], 1)));
        assert!(!ok(poll(&["a", "b"], 0)));
        let mut long_q = poll(&["a", "b"], 1);
        if let Content::Poll { question, .. } = &mut long_q {
            *question = "q".repeat(MAX_POLL_QUESTION_CHARS + 1);
        }
        assert!(!ok(long_q));
        let vote = |choice| Content::PollVote {
            poll: Hash::of(b"p"),
            choice,
        };
        assert!(ok(vote(0)));
        assert!(!ok(vote(MAX_POLL_OPTIONS as u8)));
    }

    // feed: photo albums.
    #[test]
    fn album_labels_roundtrip_and_are_validated() {
        let id = Identity::generate();
        let album = |a: &str| Content::PhotoAlbum {
            post: Hash::of(b"p"),
            album: a.into(),
        };
        let ok = |c: Content| Message::create(&id, 1, None, 1, c).is_ok();
        for good in [
            "Photography",
            "",
            "é".repeat(MAX_ALBUM_CHARS).as_str(),
            "a b",
            // The Android app's internal name for an album without a name: an invisible separator first.
            "\u{2063}Album 12",
        ] {
            let c = album(good);
            let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
            assert_eq!(Message::decode(&m.raw).unwrap().content, c);
            assert_eq!(m.content.kind(), ContentKind::PhotoAlbum);
        }
        assert!(!ok(album(&"x".repeat(MAX_ALBUM_CHARS + 1))));
        assert!(!ok(album("two\nlines")));
        assert!(!ok(album(" padded")));
        assert!(!ok(album("padded ")));
        assert!(!ok(album("nul\0")));
    }

    // feed: the album others see first.
    #[test]
    fn default_album_roundtrips_as_an_extension_and_is_validated() {
        let id = Identity::generate();
        for name in ["Travel", ""] {
            let c = Content::ProfileAlbum { album: name.into() };
            let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
            assert!(
                matches!(c.to_wire().unwrap(), WireContent::Dm { ref envelope } if envelope[0] == EXT_TAG)
            );
            assert_eq!(Message::decode(&m.raw).unwrap().content, c);
            assert_eq!(m.content.kind(), ContentKind::ProfileAlbum);
        }
        let bad = Content::ProfileAlbum {
            album: " padded".into(),
        };
        assert!(Message::create(&id, 1, None, 1, bad).is_err());
    }

    // feed: the photo grid layout others see.
    proptest::proptest! {
        #[test]
        fn profile_grid_roundtrips_as_an_extension(style in proptest::prelude::any::<u8>()) {
            let id = Identity::generate();
            let c = Content::ProfileGrid { style };
            let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
            let is_ext = matches!(c.to_wire().unwrap(), WireContent::Dm { ref envelope } if envelope[0] == EXT_TAG);
            proptest::prop_assert!(is_ext);
            proptest::prop_assert_eq!(Message::decode(&m.raw).unwrap().content, c);
            proptest::prop_assert_eq!(m.content.kind(), ContentKind::ProfileGrid);
        }
    }

    // account: joined by invite.
    proptest::proptest! {
        #[test]
        fn joined_roundtrips_as_an_extension(
            inviter in proptest::prelude::any::<[u8; 32]>(),
            nonce in proptest::prelude::any::<[u8; 16]>(),
        ) {
            let id = Identity::generate();
            let c = Content::Joined { inviter: PublicKey(inviter), nonce };
            let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
            let is_ext = matches!(c.to_wire().unwrap(), WireContent::Dm { ref envelope } if envelope[0] == EXT_TAG);
            proptest::prop_assert!(is_ext);
            proptest::prop_assert_eq!(Message::decode(&m.raw).unwrap().content, c);
            proptest::prop_assert_eq!(m.content.kind(), ContentKind::Joined);
        }
    }

    // feed: photo posts.
    #[test]
    fn photo_marker_roundtrips_as_an_extension() {
        let id = Identity::generate();
        let c = Content::Photo {
            post: Hash::of(b"p"),
            quiet: true,
        };
        let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
        assert!(
            matches!(c.to_wire().unwrap(), WireContent::Dm { ref envelope } if envelope[0] == EXT_TAG)
        );
        assert_eq!(Message::decode(&m.raw).unwrap().content, c);
        assert_eq!(m.content.kind(), ContentKind::Photo);
    }

    // feed: photo archive.
    #[test]
    fn archive_roundtrips_as_an_extension() {
        let id = Identity::generate();
        for archived in [true, false] {
            let c = Content::Archive {
                post: Hash::of(b"p"),
                archived,
            };
            let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
            assert!(
                matches!(c.to_wire().unwrap(), WireContent::Dm { ref envelope } if envelope[0] == EXT_TAG)
            );
            assert_eq!(Message::decode(&m.raw).unwrap().content, c);
            assert_eq!(m.content.kind(), ContentKind::Archive);
        }
    }

    proptest! {
        #![proptest_config(ProptestConfig::with_cases(2000))]
        #[test]
        fn archive_mutations_never_decode_to_something_else(
            archived in any::<bool>(),
            flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..6),
        ) {
            let id = Identity::generate();
            let c = Content::Archive { post: Hash::of(b"p"), archived };
            let m = Message::create(&id, 1, None, 7, c).unwrap();
            let mut raw = m.raw.clone();
            for (pos, val) in flips {
                let p = pos % raw.len();
                raw[p] ^= val | 1;
            }
            if let Ok(d) = Message::decode(&raw) {
                // Anything that still decodes must re-encode to exactly these bytes.
                prop_assert_eq!(d.raw, raw);
            }
        }

        #[test]
        fn decode_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..2048)) {
            let _ = Message::decode(&bytes);
        }

        #[test]
        fn decode_mutations_never_panic(
            text in "[a-zA-Z0-9][a-zA-Z0-9 ]{0,199}",
            flips in proptest::collection::vec((any::<usize>(), any::<u8>()), 1..8),
        ) {
            let id = Identity::generate();
            let m = Message::create(&id, 1, None, 42, post(&text)).unwrap();
            let mut raw = m.raw.clone();
            for (pos, val) in flips {
                let p = pos % raw.len();
                raw[p] = val;
            }
            if let Ok(d) = Message::decode(&raw) {
                // Only an identical message may decode.
                prop_assert_eq!(d.raw, m.raw);
            }
        }

        #[test]
        fn ext_decode_never_panics(bytes in proptest::collection::vec(any::<u8>(), 0..3000)) {
            let mut env = vec![EXT_TAG];
            env.extend(bytes);
            let _ = Content::from_wire(WireContent::Dm { envelope: env });
        }

        #[test]
        fn image_meta_roundtrip(
            n in 0usize..=4, size in 1u32..=MAX_IMAGE_BYTES, w in 1u16..=MAX_IMAGE_DIM,
            h in 1u16..=MAX_IMAGE_DIM, mime in 0u8..=2,
            preview in proptest::collection::vec(any::<u8>(), 0..=MAX_PREVIEW_BYTES),
        ) {
            let id = Identity::generate();
            let images = vec![ImageMeta { hash: [9; 32], size, width: w, height: h, mime, preview }; n];
            let c = Content::Post { text: "x".into(), reply_to: None, root: None, quote: None, images };
            let m = Message::create(&id, 1, None, 1, c.clone()).unwrap();
            prop_assert_eq!(Message::decode(&m.raw).unwrap().content, c);
        }

        #[test]
        fn roundtrip_any_text(text in "\\PC{1,500}", ts in any::<i64>(), seq in 1u64..u64::MAX) {
            let id = Identity::generate();
            let prev = if seq == 1 { None } else { Some(Hash::of(b"p")) };
            if let Ok(m) = Message::create(&id, seq, prev, ts, post(&text)) {
                prop_assert_eq!(Message::decode(&m.raw).unwrap(), m);
            }
        }
    }
}
