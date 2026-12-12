//! `HopNode`: the facade the Android app (via uniffi) and the CLI/pub use.
//!
//! The node owns its tokio runtime; every exported method is blocking from
//! the caller's point of view (call it from `Dispatchers.IO` on Android).

mod account; // account: delete account
#[cfg(target_os = "android")]
mod android;
mod archive; // feed
mod calls;
mod chat;
mod chat_apps; // chat lane: app records (nudge kinds, lists, games, doodles)
mod devices; // multi-device (#126)
mod files; // money lane (#94): direct file transfer between friends
mod friends; // 0.6 friends and nudges
mod group_links; // groups (0.8): invite links
mod health; // growth
mod jam; // jam
mod jam_links; // jam: links to a Jam (#130)
mod jam_live; // jam: personal Jams (#92)
mod karma;
mod link; // reconnect (#124): network changes, link health, in-process restart
mod logging;
mod node;
mod polls; // feed
mod profile_lane; // profile
mod public_groups; // profile (#97)
mod pubs;
mod types;
mod v02;
mod view_once; // chat lane (#121): view-once photos and videos
mod views;

pub use account::AccountDeletion; // account
pub use chat::{
    ChatItemView, ChatMediaInput, ChatMediaView, ChatPreview, ChatReactionView, ChatReceiptView,
    ChatReceipts, ChatReplyView, ChatSendInput, ChatTick, PREVIEW_ATTACHMENT, PREVIEW_EVENT,
    PREVIEW_PHOTO, PREVIEW_POST, PREVIEW_REMOVED, PREVIEW_TEXT, PREVIEW_VOICE, SharedPostView,
};
pub use chat_apps::{ChatAppView, WAR_REPLY_GAP_MS, WAR_WINDOW_MS};
pub use devices::{
    DeviceView, LinkPreview, LinkRequestView, LinkWatcher, PendingRequestView, SessionView,
    link_cancel, link_prepare, link_request_code,
}; // multi-device (#126)
pub use files::FileTransferView;
pub use friends::{NUDGE_EVERY_MS, NudgeView};
pub use group_links::{
    GroupInviteLinkView, GroupJoinRequestView, GroupJoinState, GroupLinkPreview,
    PendingGroupJoinView,
};
pub use jam::{
    JamChatLine, JamCommand, JamControlMode, JamInviteView, JamTrackInput, JamTrackView, JamView,
}; // jam
pub use jam_links::JamLinkPreview; // jam (#130)
pub use jam_live::FriendJamView; // jam (#92)
pub use node::{HopNode, InviteInfo, NodeOptions, has_identity, parse_invite};
pub use profile_lane::{BirthdayView, FriendBirthdayView, ProfileLinkView}; // profile
pub use public_groups::{PopularPostView, PublicGroupView}; // profile (#97)
#[cfg(not(target_os = "android"))]
pub use pubs::default_pubs_cached;
pub use pubs::{
    BAKED_PUBS_JSON, DefaultPub, PUBS_JSON_URL, PubInfo, baked_default_pubs, parse_pubs_json,
};
pub use types::*;

pub use health::{NetworkHealth, PubHealth}; // growth
pub use karma::{KarmaBrief, KarmaKind, KarmaLine, KarmaTier, KarmaView};
pub use link::LinkHealth; // reconnect (#124)

pub use hop_net::{self, NetConfig, RelayChoice, StatsSnapshot};
pub use hop_proto;
pub use hop_store;

/// Hop's release version. CI sets `HOP_VERSION` from the release tag (the
/// workspace version in Cargo.toml is not bumped for releases); local builds
/// fall back to the crate version.
pub const VERSION: &str = match option_env!("HOP_VERSION") {
    Some(v) => v,
    None => env!("CARGO_PKG_VERSION"),
};

uniffi::setup_scaffolding!("hop");
