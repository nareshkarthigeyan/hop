//! Records, enums and errors exported over uniffi. Names are binding (see
//! docs/ARCHITECTURE.md).

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error, thiserror::Error)]
pub enum HopError {
    #[error("invalid: {msg}")]
    Invalid { msg: String },
    #[error("not found")]
    NotFound,
    #[error("network: {msg}")]
    Network { msg: String },
    #[error("storage: {msg}")]
    Storage { msg: String },
    #[error("crypto: {msg}")]
    Crypto { msg: String },
}

impl HopError {
    pub fn invalid(m: impl Into<String>) -> Self {
        HopError::Invalid { msg: m.into() }
    }
}

impl From<hop_store::StoreError> for HopError {
    fn from(e: hop_store::StoreError) -> Self {
        match e {
            hop_store::StoreError::Invalid(p) => p.into(),
            hop_store::StoreError::NotFound => HopError::NotFound,
            hop_store::StoreError::Rejected(hop_store::Reject::Forked(_)) => HopError::invalid(
                "your account is also in use on another device, so posts from here reach no one; \
                 get your feed back from friends in Settings",
            ),
            other => HopError::Storage {
                msg: other.to_string(),
            },
        }
    }
}

impl From<hop_proto::ProtoError> for HopError {
    fn from(e: hop_proto::ProtoError) -> Self {
        match e {
            hop_proto::ProtoError::Crypto(m) => HopError::Crypto { msg: m },
            hop_proto::ProtoError::BadSignature | hop_proto::ProtoError::BadKey => {
                HopError::Crypto { msg: e.to_string() }
            }
            other => HopError::Invalid {
                msg: other.to_string(),
            },
        }
    }
}

impl From<std::io::Error> for HopError {
    fn from(e: std::io::Error) -> Self {
        HopError::Storage { msg: e.to_string() }
    }
}

/// `pubs`: invite codes of pub servers to use as sync peers/caches.
/// `relay_mode`: "full relay" (charging + Wi-Fi): more connections, serves more.
#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct NodeConfig {
    pub pubs: Vec<String>,
    pub relay_mode: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ProfileView {
    pub feed: String,
    pub handle: String,
    pub generated_name: String,
    pub display_name: Option<String>,
    pub bio: Option<String>,
    pub avatar_seed: Vec<u8>,
    pub hop: Option<u8>,
    pub following_count: u32,
    pub followers_count: u32,
    pub posts_count: u32,
    /// How many of `posts_count` are photos (`PostView.is_photo`). // feed
    pub photos_count: u32,
    pub is_me: bool,
    pub i_follow: bool,
    pub follows_me: bool,
    pub blocked: bool,
    /// Latest profile photo (WebP/JPEG/PNG, ≤ 4 KiB); `None` = use the
    /// generated avatar.
    pub avatar_image: Option<Vec<u8>>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct QuotedPost {
    pub id: String,
    pub author: ProfileView,
    pub text: Option<String>,
    pub ts: i64,
    /// The quoted post's images (0..4), so a quote shows them too.
    pub images: Vec<ImageView>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PostView {
    pub id: String,
    pub author: ProfileView,
    /// `None` if deleted.
    pub text: Option<String>,
    pub ts: i64,
    pub reply_to: Option<String>,
    pub reply_to_handle: Option<String>,
    pub quote: Option<QuotedPost>,
    pub reply_count: u32,
    pub like_count: u32,
    pub repost_count: u32,
    pub liked_by_me: bool,
    pub reposted_by_me: bool,
    /// Set when shown as a repost in a timeline.
    pub reposted_by: Option<ProfileView>,
    /// When `reposted_by` reposted it (only set together with `reposted_by`).
    pub repost_ts: Option<i64>,
    /// Paging cursor of the list this view came from: pass the smallest
    /// `sort_ts` of a page as `before_ts` to get the next page. Timelines and
    /// `posts_by`/`replies_by` sort by `min(ts, received_at)` (or the repost's),
    /// `likes_by` by the time of the like.
    pub sort_ts: i64,
    /// Attached images (0..4).
    pub images: Vec<ImageView>,
    /// For replies: the parent post, if held locally and visible.
    pub parent: Option<QuotedPost>,
    /// For replies: id of the thread's root post.
    pub root: Option<String>,
    /// Set when the post is a poll (0.4). Its `question` replaces `text`,
    /// which holds the plain-text version older apps show. // feed
    pub poll: Option<PollView>,
    /// Shared as a photo (the photo flow), not a text post with pictures
    /// attached. Photos are shown as photo cards. // feed
    pub is_photo: bool,
    /// A photo shared quietly: on the author's profile, left out of home
    /// timelines unless the reader asked for photos. // feed
    pub is_quiet: bool,
    /// The album the author put this photo in, if any. // feed
    pub album: Option<String>,
}

/// One of a person's photo albums. // feed
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct AlbumView {
    pub name: String,
    pub count: u32,
}

/// An image attached to a post. `hash` is the lowercase hex blake3 of the
/// full image; `available` means `image(hash)` returns it right now.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ImageView {
    pub hash: String,
    pub width: u16,
    pub height: u16,
    pub preview: Vec<u8>,
    pub available: bool,
}

/// An image to attach to a new post. `data`: WebP (or JPEG/PNG), long edge
/// ≤ 1280 px, ≤ 200 KiB. `preview`: ≤ 32 px long edge, ≤ 1200 bytes.
/// `mime`: "image/webp", "image/jpeg" or "image/png".
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ImageInput {
    pub data: Vec<u8>,
    pub preview: Vec<u8>,
    pub width: u16,
    pub height: u16,
    pub mime: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct StorageUsage {
    /// The feed database on disk.
    pub feeds_bytes: u64,
    /// All image blobs (mine and cached).
    pub images_bytes: u64,
    /// My own images (pinned, never evicted).
    pub own_images_bytes: u64,
    /// Cache limit for other people's images.
    pub limit_bytes: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReplySummary {
    /// Direct replies held locally (not deleted, not blocked).
    pub count: u32,
    /// Authors of the most recent replies, newest first, distinct, ≤ 3.
    pub recent_authors: Vec<ProfileView>,
    /// Time of the newest reply (0 if none).
    pub last_ts: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ThreadView {
    pub ancestors: Vec<PostView>,
    pub post: PostView,
    pub replies: Vec<PostView>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SearchResults {
    pub people: Vec<ProfileView>,
    pub posts: Vec<PostView>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum NotificationKind {
    Like,
    Reply,
    Repost,
    Mention,
    Follow,
    Quote,
    InviteAccepted,
    /// Someone added me to a group chat.
    GroupMessage,
    /// 0.6: a Follow from someone I already followed: they accepted my
    /// friend request (a plain `Follow` reads as a friend request to me).
    FriendAccepted,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum NotificationPriority {
    /// Reply, mention, quote.
    High,
    /// Follow, invite accepted, added to a group.
    Medium,
    /// Like, repost.
    Low,
}

impl NotificationKind {
    pub fn priority(self) -> NotificationPriority {
        match self {
            NotificationKind::Reply | NotificationKind::Mention | NotificationKind::Quote => {
                NotificationPriority::High
            }
            NotificationKind::Follow
            | NotificationKind::FriendAccepted
            | NotificationKind::InviteAccepted
            | NotificationKind::GroupMessage => NotificationPriority::Medium,
            NotificationKind::Like | NotificationKind::Repost => NotificationPriority::Low,
        }
    }
}

impl From<hop_store::NotifKind> for NotificationKind {
    fn from(k: hop_store::NotifKind) -> Self {
        use hop_store::NotifKind as K;
        match k {
            K::Like => NotificationKind::Like,
            K::Reply => NotificationKind::Reply,
            K::Repost => NotificationKind::Repost,
            K::Mention => NotificationKind::Mention,
            K::Follow => NotificationKind::Follow,
            K::Quote => NotificationKind::Quote,
            K::InviteAccepted => NotificationKind::InviteAccepted,
            K::GroupMessage => NotificationKind::GroupMessage,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NotificationView {
    pub id: String,
    pub kind: NotificationKind,
    pub actor: ProfileView,
    pub post: Option<PostView>,
    pub ts: i64,
    pub read: bool,
    pub priority: NotificationPriority,
}

/// Like/Repost/Follow notifications on the same target within 24 h, folded
/// into one row ("Maya and 4 others liked your post"). High-priority kinds
/// are never grouped (one group per notification).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NotificationGroup {
    /// Stable id: the id of the group's newest notification.
    pub id: String,
    pub kind: NotificationKind,
    pub priority: NotificationPriority,
    /// Most recent first, ≤ 5.
    pub actors: Vec<ProfileView>,
    /// Distinct actors in the group.
    pub actor_count: u32,
    pub post: Option<PostView>,
    /// Time of the newest notification in the group.
    pub ts: i64,
    /// True when every notification in the group is read.
    pub read: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupView {
    /// 32 lowercase hex chars.
    pub id: String,
    pub name: String,
    /// Current members (admin first).
    pub members: Vec<ProfileView>,
    /// Feed id of the owner (the founder until ownership moves). Kept under
    /// its 0.3 name.
    pub admin: String,
    pub last_text: Option<String>,
    pub last_ts: Option<i64>,
    pub unread: u32,
    pub i_am_member: bool,
    /// 0.6: feed ids of the admins besides the owner, longest-serving first.
    pub admins: Vec<String>,
    /// 0.6: my role ("none" once I left or was removed).
    pub my_role: GroupRole,
    /// 0.6: empty when unset.
    pub description: String,
    /// 0.6: the group photo, if set.
    pub photo: Option<GroupPhotoView>,
    pub settings: GroupSettingsView,
    /// What I may do now.
    pub can_send: bool,
    pub can_add: bool,
    pub can_edit: bool,
    /// Roles, info or settings only Hop 0.6 understands are in use: members
    /// on older apps see this group differently (only the founder as admin).
    pub uses_06: bool,
    /// Who added me (the author of the message that made me a member).
    pub added_by: Option<ProfileView>,
    /// 0.7: why I am out of the group (`None` while I am a member). The
    /// chat and its history stay until `delete_group_chat`.
    pub exit: Option<GroupExitKind>,
    /// 0.7: the admin who removed me (`exit` is `Removed`).
    pub removed_by: Option<ProfileView>,
}

/// 0.7: how I came to be out of a group.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GroupExitKind {
    /// I left.
    Left,
    /// An admin removed me.
    Removed,
    /// Not in it, as far as this phone knows (never added).
    Out,
}

/// 0.6: my place in a group.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GroupRole {
    Owner,
    Admin,
    Member,
    /// Not a member (left or removed).
    None,
}

/// 0.6: a group photo. The full image is an encrypted chat attachment:
/// read it with `chat_media(hash)` and fetch it with `fetch_chat_media(hash)`
/// (`ImageReady { hash }` follows). `preview` is a tiny inline image that is
/// always there.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupPhotoView {
    pub hash: String,
    pub preview: Vec<u8>,
    pub width: u16,
    pub height: u16,
}

/// 0.6: group settings. The defaults are a 0.5 group.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, uniffi::Record)]
pub struct GroupSettingsView {
    /// Everyone may add members (otherwise admins only).
    pub members_can_add: bool,
    /// Everyone may change the name, photo and description.
    pub members_can_edit: bool,
    /// Announcement mode: only admins may send messages.
    pub admins_only_send: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupMessageView {
    pub id: String,
    pub author: ProfileView,
    pub from_me: bool,
    /// Set for chat messages.
    pub text: Option<String>,
    /// Set for membership events, e.g. "Maya added Kenji".
    pub event: Option<String>,
    pub ts: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum CallState {
    Outgoing,
    Ringing,
    Incoming,
    Connecting,
    Active,
    /// `reason`: "hangup", "ended", "declined", "busy", "no answer", "missed",
    /// "unreachable", "refused", "connection lost".
    Ended {
        reason: String,
    },
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CallStats {
    pub rtt_ms: u32,
    /// Audio packets lost (after the last second), percent.
    pub loss_pct: f32,
    pub jitter_ms: f32,
    /// Receive rates over the last second.
    pub audio_kbps: u32,
    pub video_kbps: u32,
    /// True when the media path is direct (hole-punched), false via a relay.
    pub direct: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ConversationView {
    pub peer: ProfileView,
    pub last_text: String,
    pub last_ts: i64,
    pub unread: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatMessageView {
    pub id: String,
    pub from_me: bool,
    pub text: String,
    pub ts: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NodeStatus {
    pub online: bool,
    pub peers: u32,
    pub feeds: u32,
    pub messages: u64,
    pub node_id: String,
    pub relay_url: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum HopEvent {
    TimelineChanged,
    NotificationsChanged,
    /// A private chat changed. An empty `with_feed` means any chat may have
    /// (events were missed): reload whatever chat is open.
    MessagesChanged {
        with_feed: String,
    },
    StatusChanged,
    /// Newer profiles (name, bio or photo) of these feeds were ingested.
    ProfilesChanged {
        feeds: Vec<String>,
    },
    /// The image is now available through `image(hash)`.
    ImageReady {
        hash: String,
    },
    /// A group (or its chat) changed. An empty `group_id` means any group
    /// may have (events were missed).
    GroupsChanged {
        group_id: String,
    },
    /// 0.6: a friend nudged me (`ts`: when they sent it, Unix ms). Emitted
    /// once per nudge as it arrives; the app applies its own quiet period.
    Nudged {
        from_feed: String,
        ts: i64,
    },
    CallState {
        call_id: String,
        peer: String,
        state: CallState,
        video: bool,
        remote_muted: bool,
        remote_camera_on: bool,
        /// The group call this call is one leg of (24 hex characters), if any.
        session: Option<String>,
    },
    /// My karma total changed (new activity of mine, or someone acted on
    /// my posts). `karma(me)` has the details.
    KarmaChanged {
        total: u64,
        previous: u64,
        tier: crate::karma::KarmaTier,
        previous_tier: crate::karma::KarmaTier,
    },
    /// jam: the Jam I am in changed (queue, player, people, host).
    JamChanged {
        jam: crate::jam::JamView,
    },
    /// jam: someone said something in the Jam's chat.
    JamChat {
        line: crate::jam::JamChatLine,
    },
    /// jam: someone changed the Jam: "Maya skipped to Song" (who did what).
    JamAction {
        action: crate::jam::JamAction,
    },
    /// jam: I am no longer in the Jam. `reason`: "left", "ended" (for everyone), "lost"
    /// (nobody could be reached) or "gone" (the network dropped the room under me and it
    /// could not be carried on).
    JamEnded {
        room: String,
        chat: String,
        reason: String,
    },
    /// jam (#92): a friend's personal Jam started, changed or ended: read
    /// `friends_jams` again.
    FriendsJamsChanged,
    /// jam: someone invited me to a Jam (ring like a call: "Aria started a Jam").
    JamInvited {
        chat: String,
        message_id: String,
        from: ProfileView,
        title: String,
    },
    /// chat: `from_feed` is typing in `chat` (their feed id for our private
    /// chat, or a group id). Ephemeral: arrives every few seconds while they
    /// type; treat it as over about 6 s after the last one.
    Typing {
        chat: String,
        from_feed: String,
    },
    /// chat lane: an app record from someone else arrived in `chat` (a move, a list edit, a
    /// nudge's kind): `target` is the message it is about.
    ChatApp {
        chat: String,
        from_feed: String,
        kind: u8,
        target: String,
        data: Vec<u8>,
    },
    /// groups (0.8): someone asked to join a group I am an admin of through
    /// its invite link and waits for approval (`group_join_requests`).
    GroupJoinRequested {
        group_id: String,
        group_name: String,
        from: ProfileView,
    },
    /// money lane (#94): a file transfer changed (progress, state); see `file_transfers`.
    FileTransfer {
        id: String,
    },
    /// multi-device (#126), main: a new device asks to link; show the digits and approve
    /// (`link_approve`) or decline (`link_deny`).
    DeviceLinkRequest {
        device: String,
        name: String,
        kind: u8,
        confirm_code: String,
    },
    /// multi-device (#126): my devices or their sessions changed (`devices`).
    DevicesChanged,
    /// multi-device (#126), linked: pending requests changed (`pending_requests`).
    DeviceRequestsChanged,
    /// multi-device (#126): moving the main role (`handover_*`). "restart" means this device
    /// is the main device now: open the node again.
    HandoverState {
        state: String,
    },
    /// multi-device (#126), linked: this device signed out and erased itself; go back to
    /// the welcome screen.
    Wiped {
        reason: String,
    },
}

#[uniffi::export(callback_interface)]
pub trait HopListener: Send + Sync {
    fn on_event(&self, event: HopEvent);
}

/// Receives call media. Called from a dedicated thread per call.
#[uniffi::export(callback_interface)]
pub trait CallMediaListener: Send + Sync {
    /// 960 samples (20 ms, 48 kHz mono) of decoded audio, every 20 ms.
    fn on_audio(&self, call_id: String, pcm: Vec<i16>);
    /// One encoded H.264 access unit from the peer, in order.
    fn on_video(&self, call_id: String, frame: Vec<u8>, keyframe: bool, ts_us: i64);
    /// Suggested video encoder bitrate (300–1200 kbps).
    fn on_bitrate_hint(&self, call_id: String, kbps: u32);
    /// Produce a keyframe as soon as possible (peer lost sync, or frames
    /// were dropped under congestion).
    fn on_keyframe_request(&self, call_id: String);
}

// feed: 0.4 polls.

/// A poll on a post. Counts include every vote this phone holds (votes are
/// public feed messages); each voter's latest vote before `closes_at` counts.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PollView {
    pub question: String,
    /// 2 to 4 options.
    pub options: Vec<String>,
    /// Votes per option, in option order.
    pub counts: Vec<u32>,
    pub total_votes: u32,
    /// Unix ms.
    pub closes_at: i64,
    pub ended: bool,
    /// The option I voted for, if any.
    pub my_vote: Option<u8>,
}

// calls: a group call that is running, as other members report it (0.4).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LiveGroupCall {
    /// The call's session (24 hex); dial members with `call_start_session` to join.
    pub session: String,
    pub video: bool,
    /// Feed ids of the members in the call (never mine).
    pub participants: Vec<String>,
}
