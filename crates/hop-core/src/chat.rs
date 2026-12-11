//! The 0.4 chat API: one timeline for private chats and groups with replies,
//! reactions, edits, unsends, photos, voice notes, shared posts, delivery
//! ticks and optional read receipts.
//!
//! A chat id is the peer's feed id (`@…`) for a private chat, or the group
//! id (32 hex chars). Plain text still goes out in the 0.3 format (see
//! `send_message`), so 0.3 apps keep reading it; everything else uses the
//! versioned chat bodies of `hop_proto::chat`, which 0.3 apps skip.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;

use hop_proto::chat::{
    self, AUDIO_AAC_MP4, ChatBody, ChatMedia, ChatMessage, MAX_CHAT_MEDIA, MAX_MEDIA_PLAIN_BYTES,
    MEDIA_IMAGE, MEDIA_VOICE, VOICE_SEND_MAX_MS,
};
use hop_proto::group::{self, GroupBody, GroupChatPlain};
use hop_proto::message::{MAX_PREVIEW_BYTES, mime_from_name, mime_name, sniff_image};
use hop_proto::{Content, Hash, MsgId, ProtoError, PublicKey, dm};
use hop_store::{Ack, ChatKey, ResolvedItem, Tick};

use crate::node::{HopNode, Inner, lock};
use crate::types::{HopError, HopEvent, ProfileView};
use crate::views::{Ctx, hex};

/// Read receipts setting (meta key; "1" = on). Off by default.
const META_READ_RECEIPTS: &str = "chat_read_receipts";
/// How often what peers hold of my feed is sampled for delivery ticks.
const ACK_EVERY: Duration = Duration::from_secs(2);
/// Chat attachments re-queued after a start.
const REQUEUE_MEDIA: u32 = 200;
/// Slack on the voice-note limit (recorders overshoot by a few ms).
const VOICE_SLACK_MS: u32 = 1000;

// ------------------------------------------------------------------ records

/// Delivery state of one of my messages.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ChatTick {
    /// Only on this phone so far.
    Pending,
    /// A pub (or another peer) has it.
    Sent,
    /// The recipient's phone has it (every member's, in a group).
    Delivered,
    /// The recipient opened the chat (every member, in a group; read
    /// receipts on).
    Seen,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatMediaView {
    /// Blob hash (64 hex chars); pass to `chat_media` / `fetch_chat_media`.
    pub hash: String,
    /// 0 image, 1 voice note, anything else: from a later version.
    pub kind: u8,
    /// "image/webp", "image/jpeg", "image/png" or "audio/mp4".
    pub mime: String,
    pub width: u16,
    pub height: u16,
    pub duration_ms: u32,
    pub size: u32,
    /// Image: tiny preview. Voice: waveform amplitudes (0..255).
    pub preview: Vec<u8>,
    /// The encrypted blob is on this phone.
    pub available: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatMediaInput {
    /// 0 image, 1 voice note.
    pub kind: u8,
    /// The plain bytes (encrypted here). At most ~200 KiB.
    pub data: Vec<u8>,
    /// "image/webp", "image/jpeg", "image/png" or "audio/mp4".
    pub mime: String,
    pub width: u16,
    pub height: u16,
    pub duration_ms: u32,
    pub preview: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatReactionView {
    pub emoji: String,
    pub author: ProfileView,
}

/// What a reply points at.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatReplyView {
    pub id: String,
    /// `None` when the original is not on this phone.
    pub author: Option<ProfileView>,
    /// A one-line summary ("Photo", "Voice message", the text…).
    pub text: Option<String>,
    pub removed: bool,
}

/// A post sent in a chat.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SharedPostView {
    pub id: String,
    pub author: ProfileView,
    pub text: String,
    pub ts: i64,
    pub image_count: u32,
    /// The author is me, someone I follow, or within 2 hops. When false the
    /// card says "From outside your network" and offers no reply or like.
    pub in_network: bool,
    /// The post is in my store, so `thread(id)` works.
    pub held: bool,
}

/// One row of a chat timeline. Calls (later) are a separate kind of row in
/// the app; this is a message or a group event.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatItemView {
    pub id: String,
    pub author: ProfileView,
    pub from_me: bool,
    pub ts: i64,
    /// Current text; `None` for events and removed messages.
    pub text: Option<String>,
    /// Group membership event ("Maya added Kenji").
    pub event: Option<String>,
    pub reply: Option<ChatReplyView>,
    pub media: Vec<ChatMediaView>,
    pub shared_post: Option<SharedPostView>,
    pub edited: bool,
    /// Unsent by its author: show "Message removed".
    pub removed: bool,
    /// One per person (their latest), oldest first.
    pub reactions: Vec<ChatReactionView>,
    /// My messages only.
    pub tick: Option<ChatTick>,
    /// My group messages only: how many members have read it (0 with read
    /// receipts off, and in private chats).
    pub seen_by: u32,
    /// 0.6: a nudge (no text): show "Aria nudged you" / "You nudged Aria".
    pub nudge: bool,
    /// jam: an invitation to listen or watch together.
    pub jam: Option<crate::jam::JamInviteView>,
    /// 0.7: a forwarded copy: show a small "Forwarded" label.
    pub forwarded: bool,
    /// chat lane: the message is a card of this kind (30-39); `text` is then the line for
    /// older apps, and `apps` holds the card's records.
    pub app_card: Option<u8>,
    /// chat lane: app records on this item (card data, moves, edits, a nudge's kind), in
    /// (ts, author, seq) order.
    pub apps: Vec<crate::chat_apps::ChatAppView>,
}

/// 0.7: the outcome of forwarding to one chat.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatForwardResult {
    pub chat: String,
    /// `None` when it was sent.
    pub error: Option<String>,
}

/// Most chats one forward goes to.
pub const MAX_FORWARD_TARGETS: usize = 20;

/// One recipient of my message, for message info.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatReceiptView {
    pub person: ProfileView,
    /// When this phone learnt it reached their phone (ms), if recorded.
    pub delivered_at: Option<i64>,
    /// When this phone learnt they read it (ms), if recorded.
    pub seen_at: Option<i64>,
}

/// Who has my message: `seen` read it, `delivered` hold it but have not read
/// it (or turned read receipts off), `waiting` do not have it yet. With my
/// read receipts off nobody is listed as `seen` (receipts are mutual).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatReceipts {
    pub tick: ChatTick,
    /// When I sent it (ms).
    pub sent_at: i64,
    pub seen: Vec<ChatReceiptView>,
    pub delivered: Vec<ChatReceiptView>,
    pub waiting: Vec<ChatReceiptView>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatSendInput {
    pub text: String,
    pub reply_to: Option<String>,
    pub media: Vec<ChatMediaInput>,
    /// A post id to embed (the whole signed post goes along).
    pub shared_post_id: Option<String>,
}

/// Inbox line of a chat (private or group).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatPreview {
    pub chat: String,
    pub last_text: Option<String>,
    pub last_ts: Option<i64>,
    pub unread: u32,
    /// Tick of the last message when it is mine.
    pub last_tick: Option<ChatTick>,
    /// 0.6: what the last message is, so the inbox can draw it (see
    /// `PREVIEW_*`): text, photo, voice note, shared post, group event,
    /// removed, or an attachment from a later version.
    pub last_kind: u8,
    /// 0.6: the last message is mine.
    pub last_from_me: bool,
    /// 0.6: short name of the last message's author ("You" for me).
    pub last_author: Option<String>,
    /// 0.6: photos in the last message.
    pub last_media_count: u32,
    /// 0.6: length of a last voice note (ms).
    pub last_duration_ms: u32,
    /// 0.6: short name of the author of a last shared post.
    pub last_post_author: Option<String>,
}

/// `ChatPreview::last_kind` values.
pub const PREVIEW_TEXT: u8 = 0;
pub const PREVIEW_PHOTO: u8 = 1;
pub const PREVIEW_VOICE: u8 = 2;
pub const PREVIEW_POST: u8 = 3;
pub const PREVIEW_EVENT: u8 = 4;
pub const PREVIEW_REMOVED: u8 = 5;
pub const PREVIEW_ATTACHMENT: u8 = 6;

/// What a timeline item is, for the inbox line.
fn preview_kind(item: &ResolvedItem) -> u8 {
    if item.removed {
        return PREVIEW_REMOVED;
    }
    // A nudge reads like an event ("You sent a nudge"), without a "You:" in front.
    if item.event.is_some() || item.nudge {
        return PREVIEW_EVENT;
    }
    let has_text = item.text.as_deref().is_some_and(|t| !t.trim().is_empty());
    if has_text {
        return PREVIEW_TEXT;
    }
    match item.media.first() {
        Some(m) if m.kind == MEDIA_IMAGE => PREVIEW_PHOTO,
        Some(m) if m.kind == MEDIA_VOICE => PREVIEW_VOICE,
        Some(_) => PREVIEW_ATTACHMENT,
        None if item.shared_post.is_some() => PREVIEW_POST,
        None => PREVIEW_TEXT,
    }
}

// ------------------------------------------------------------------ helpers

pub(crate) fn parse_chat(s: &str) -> Result<ChatKey, HopError> {
    let s = s.trim();
    if s.len() == 32 && s.bytes().all(|b| b.is_ascii_hexdigit()) {
        let mut g = [0u8; 16];
        for (i, c) in s.as_bytes().chunks(2).enumerate() {
            let c = std::str::from_utf8(c).map_err(|_| HopError::invalid("not a chat id"))?;
            g[i] = u8::from_str_radix(c, 16).map_err(|_| HopError::invalid("not a chat id"))?;
        }
        return Ok(ChatKey::Group(g));
    }
    PublicKey::parse(s)
        .map(ChatKey::Direct)
        .map_err(|_| HopError::invalid("not a chat id"))
}

pub(crate) fn chat_id(key: &ChatKey) -> String {
    match key {
        ChatKey::Direct(p) => p.to_feed_id(),
        ChatKey::Group(g) => hex(g),
    }
}

pub(crate) fn parse_msg_id(s: &str) -> Result<MsgId, HopError> {
    parse_msg(s)
}

fn parse_msg(s: &str) -> Result<MsgId, HopError> {
    Hash::parse(s.trim()).map_err(|_| HopError::invalid("not a message id"))
}

fn parse_hash(s: &str) -> Result<[u8; 32], HopError> {
    hop_store::blobs::from_hex(s.trim()).ok_or_else(|| HopError::invalid("not a media hash"))
}

fn media_mime(m: &ChatMedia) -> String {
    match m.kind {
        MEDIA_IMAGE => mime_name(m.mime).to_string(),
        MEDIA_VOICE => "audio/mp4".to_string(),
        _ => "application/octet-stream".to_string(),
    }
}

fn to_tick(t: Tick) -> ChatTick {
    match t {
        Tick::Pending => ChatTick::Pending,
        Tick::Sent => ChatTick::Sent,
        Tick::Delivered => ChatTick::Delivered,
        Tick::Seen => ChatTick::Seen,
    }
}

fn short_name(p: &ProfileView) -> String {
    if p.is_me {
        return "You".into();
    }
    p.display_name
        .clone()
        .unwrap_or_else(|| p.generated_name.clone())
}

/// Text for a group membership event, e.g. "Maya added Kenji".
pub(crate) fn describe_event(
    ctx: &Ctx,
    author: &PublicKey,
    body: &GroupBody,
) -> Result<String, HopError> {
    let who = short_name(&ctx.profile(author)?);
    let names = |list: &[PublicKey]| -> Result<String, HopError> {
        let v: Vec<String> = list
            .iter()
            // Mid-sentence: "Maya added you", not "added You".
            .map(|p| {
                ctx.profile(p).map(|v| {
                    if v.is_me {
                        "you".into()
                    } else {
                        short_name(&v)
                    }
                })
            })
            .collect::<Result<_, _>>()?;
        Ok(v.join(", "))
    };
    Ok(match body {
        GroupBody::Text(t) => t.clone(),
        GroupBody::Create { name, .. } => {
            format!("{who} created the group \u{201c}{name}\u{201d}")
        }
        GroupBody::AddMembers(l) => format!("{who} added {}", names(l)?),
        GroupBody::RemoveMembers(l) => format!("{who} removed {}", names(l)?),
        GroupBody::Rename(n) => format!("{who} renamed the group to \u{201c}{n}\u{201d}"),
        GroupBody::Leave => format!("{who} left"),
        // 0.6 roles, info and settings.
        GroupBody::Promote(l) => {
            let s = if l.len() == 1 { "an admin" } else { "admins" };
            format!("{who} made {} {s}", names(l)?)
        }
        GroupBody::Demote(l) if l.len() == 1 && l[0] == *author => {
            format!("{who} is no longer an admin")
        }
        GroupBody::Demote(l) => format!("{who} removed {} as admin", names(l)?),
        GroupBody::TransferOwnership(to) => {
            format!("{who} made {} the owner", names(std::slice::from_ref(to))?)
        }
        GroupBody::SetDescription(d) if d.is_empty() => format!("{who} removed the description"),
        GroupBody::SetDescription(_) => format!("{who} changed the description"),
        GroupBody::SetPhoto(Some(_)) => format!("{who} changed the group photo"),
        GroupBody::SetPhoto(None) => format!("{who} removed the group photo"),
        GroupBody::SetSettings(s) if s.admins_only_send => {
            format!("{who} changed the settings: only admins can send messages")
        }
        GroupBody::SetSettings(_) => format!("{who} changed the group settings"),
        // Never in a timeline (replay uses it as a starting point).
        GroupBody::Welcome(w) => format!("{who} shared \u{201c}{}\u{201d}", w.name),
        // 0.8 invite links: never in a timeline either (they change no membership).
        GroupBody::InviteLink(_) => format!("{who} made a new invite link"),
        GroupBody::RevokeInviteLink(_) => format!("{who} turned off the invite link"),
        GroupBody::JoinRequest(_) => format!("{who} asked to join"),
        GroupBody::SetPublic(true) => format!("{who} made the group public"),
        GroupBody::SetPublic(false) => format!("{who} made the group private"),
        _ => String::new(), // profile (#68): kept indexes never decode
    })
}

/// One-line summary of an item (inbox and reply quotes).
pub(crate) fn summary(ctx: &Ctx, item: &ResolvedItem) -> Result<String, HopError> {
    if item.removed {
        return Ok("Message removed".into());
    }
    if let Some(e) = &item.event {
        return describe_event(ctx, &item.author, e);
    }
    if item.nudge {
        let who = ctx.profile(&item.author)?;
        return Ok(if who.is_me {
            "You sent a nudge".into()
        } else {
            format!("{} nudged you", short_name(&who))
        });
    }
    if let Some(j) = &item.jam {
        return Ok(format!("Started a Jam: {}", j.title));
    }
    let text = item.text.clone().unwrap_or_default();
    // chat lane: a card reads as its first line (the rest is for older apps).
    if item.app_card.is_some() {
        return Ok(crate::chat_apps::card_title(&text).to_string());
    }
    if !text.trim().is_empty() {
        return Ok(text);
    }
    if let Some(m) = item.media.first() {
        return Ok(match m.kind {
            MEDIA_IMAGE if item.media.len() > 1 => format!("{} photos", item.media.len()),
            MEDIA_IMAGE => "Photo".into(),
            MEDIA_VOICE => "Voice message".into(),
            _ => "Attachment".into(),
        });
    }
    if item.shared_post.is_some() {
        return Ok("Shared a post".into());
    }
    Ok(text)
}

/// 0.7: what forwarding `item` sends: its current text, attachments (the
/// same encrypted blobs and keys) and shared post, without the reply.
/// Events, nudges, Jam invites and removed messages are refused.
pub(crate) fn forwardable(item: &ResolvedItem) -> Result<ChatMessage, HopError> {
    if item.removed {
        return Err(HopError::invalid("a removed message cannot be forwarded"));
    }
    if item.event.is_some() || item.nudge || item.jam.is_some() {
        return Err(HopError::invalid("only messages can be forwarded"));
    }
    let text = item.text.as_deref().unwrap_or_default().trim().to_string();
    if text.is_empty() && item.media.is_empty() && item.shared_post.is_none() {
        return Err(HopError::invalid("nothing to forward"));
    }
    Ok(ChatMessage {
        text,
        reply_to: None,
        media: item.media.clone(),
        shared_post: item.shared_post.clone(),
    })
}

/// On unless turned off: "0" is off. 0.4.0 kept "1" for on and no value for
/// off, so from 0.4.1 everyone without a "0" (all 0.4.0 phones) has it on.
fn receipts_on(store: &hop_store::Store) -> bool {
    store.meta_get(META_READ_RECEIPTS).ok().flatten().as_deref() != Some(b"0")
}

/// How far each member has read my messages in a group (`None` for a
/// private chat).
fn group_seen_of(
    store: &hop_store::Store,
    key: &ChatKey,
) -> Result<Option<HashMap<PublicKey, u64>>, HopError> {
    Ok(match key {
        ChatKey::Direct(_) => None,
        ChatKey::Group(g) => Some(store.group_seen(g)?),
    })
}

/// Who my messages in `key` are for (ticks).
fn chat_recipients(
    store: &hop_store::Store,
    me: &PublicKey,
    key: &ChatKey,
) -> Result<Vec<PublicKey>, HopError> {
    Ok(match key {
        ChatKey::Direct(p) => vec![*p],
        ChatKey::Group(g) => store
            .group_state(g)?
            .map(|s| s.members.into_iter().filter(|m| m != me).collect())
            .unwrap_or_default(),
    })
}

impl HopNode {
    pub(crate) fn read_receipts_on(&self) -> bool {
        receipts_on(&self.store())
    }

    fn tick_of(
        &self,
        item: &ResolvedItem,
        recipients: &[PublicKey],
        acks: &HashMap<PublicKey, Ack>,
        group_seen: Option<&HashMap<PublicKey, u64>>,
        receipts: bool,
    ) -> Option<ChatTick> {
        if item.author != self.inner.me || item.event.is_some() {
            return None;
        }
        let t = hop_store::tick(item.seq, recipients, acks, group_seen);
        // Read receipts are mutual: with mine off I do not see theirs.
        Some(to_tick(if t == Tick::Seen && !receipts {
            Tick::Delivered
        } else {
            t
        }))
    }

    /// chat lane: the tick of my app record at `seq` (a game move), the same way a message at
    /// that seq gets its tick, and which recipients' phones hold it.
    fn record_delivery(
        &self,
        seq: u64,
        recipients: &[PublicKey],
        acks: &HashMap<PublicKey, Ack>,
        group_seen: Option<&HashMap<PublicKey, u64>>,
        receipts: bool,
    ) -> (Option<ChatTick>, Vec<String>) {
        let t = hop_store::tick(seq, recipients, acks, group_seen);
        let t = if t == Tick::Seen && !receipts {
            Tick::Delivered
        } else {
            t
        };
        let holds = |p: &PublicKey| {
            let a = acks.get(p).copied().unwrap_or_default();
            let g = group_seen.and_then(|g| g.get(p).copied()).unwrap_or(0);
            a.seq >= seq || a.seen >= seq || g >= seq
        };
        let delivered = recipients
            .iter()
            .filter(|p| holds(p))
            .map(|p| p.to_feed_id())
            .collect();
        (Some(to_tick(t)), delivered)
    }

    fn shared_post_view(&self, ctx: &Ctx, raw: &[u8]) -> Option<SharedPostView> {
        let msg = chat::shared_post(raw).ok()?;
        let Content::Post { text, images, .. } = &msg.content else {
            return None;
        };
        let blocked = ctx.blocked.contains(&msg.author);
        let in_network = !blocked && (msg.author == ctx.me || ctx.hops.get(&msg.author).is_some());
        let held = ctx.store.post(&msg.id).ok().flatten().is_some();
        Some(SharedPostView {
            id: msg.id.to_msg_id(),
            author: ctx.profile(&msg.author).ok()?,
            text: text.clone(),
            ts: msg.ts,
            image_count: images.len() as u32,
            in_network,
            held,
        })
    }

    fn item_views(
        &self,
        ctx: &Ctx,
        key: &ChatKey,
        items: &[ResolvedItem],
        from: usize,
    ) -> Result<Vec<ChatItemView>, HopError> {
        let recipients = chat_recipients(ctx.store, &self.inner.me, key)?;
        let acks = ctx.store.acks()?;
        let receipts = receipts_on(ctx.store);
        let group_seen = group_seen_of(ctx.store, key)?;
        let hidden = self.chat_hidden(ctx);
        let by_id: HashMap<MsgId, &ResolvedItem> = items.iter().map(|i| (i.id, i)).collect();
        let mut out = Vec::with_capacity(items.len() - from);
        for item in &items[from..] {
            if hidden.contains(&item.author) {
                continue;
            }
            let reply = match &item.reply_to {
                Some(r) => Some(match by_id.get(r) {
                    Some(t) => ChatReplyView {
                        id: r.to_msg_id(),
                        author: Some(ctx.profile(&t.author)?),
                        text: Some(summary(ctx, t)?),
                        removed: t.removed,
                    },
                    None => ChatReplyView {
                        id: r.to_msg_id(),
                        author: None,
                        text: None,
                        removed: false,
                    },
                }),
                None => None,
            };
            let media = item
                .media
                .iter()
                .map(|m| ChatMediaView {
                    hash: hex(&m.hash),
                    kind: m.kind,
                    mime: media_mime(m),
                    width: m.width,
                    height: m.height,
                    duration_ms: m.duration_ms,
                    size: m.size,
                    preview: m.preview.clone(),
                    available: ctx.blobs.has(&m.hash),
                })
                .collect();
            let mut reactions = Vec::with_capacity(item.reactions.len());
            for (who, emoji) in &item.reactions {
                if !hidden.contains(who) {
                    reactions.push(ChatReactionView {
                        emoji: emoji.clone(),
                        author: ctx.profile(who)?,
                    });
                }
            }
            out.push(ChatItemView {
                id: item.id.to_msg_id(),
                author: ctx.profile(&item.author)?,
                from_me: item.author == self.inner.me,
                ts: item.ts,
                text: item.text.clone(),
                event: match &item.event {
                    Some(e) => Some(describe_event(ctx, &item.author, e)?),
                    None => None,
                },
                reply,
                media,
                shared_post: item
                    .shared_post
                    .as_deref()
                    .and_then(|raw| self.shared_post_view(ctx, raw)),
                edited: item.edited,
                removed: item.removed,
                reactions,
                tick: self.tick_of(item, &recipients, &acks, group_seen.as_ref(), receipts),
                seen_by: match &group_seen {
                    Some(g) if receipts && item.author == self.inner.me && item.event.is_none() => {
                        recipients
                            .iter()
                            .filter(|r| g.get(*r).is_some_and(|s| *s >= item.seq))
                            .count() as u32
                    }
                    _ => 0,
                },
                nudge: item.nudge,
                jam: match &item.jam {
                    Some(j) => Some(self.jam_invite_view(ctx, j, item.jam_ended)?),
                    None => None,
                },
                forwarded: item.forwarded,
                app_card: item.app_card,
                apps: item
                    .apps
                    .iter()
                    .filter(|a| !hidden.contains(&a.author))
                    .map(|a| {
                        let mine = a.author == self.inner.me;
                        let (tick, delivered_to) = if mine {
                            self.record_delivery(
                                a.seq,
                                &recipients,
                                &acks,
                                group_seen.as_ref(),
                                receipts,
                            )
                        } else {
                            (None, Vec::new())
                        };
                        crate::chat_apps::ChatAppView {
                            author_feed: a.author.to_feed_id(),
                            from_me: mine,
                            ts: a.ts,
                            seq: a.seq,
                            kind: a.kind,
                            data: a.data.clone(),
                            tick,
                            delivered_to,
                            recipients: if mine { recipients.len() as u32 } else { 0 },
                        }
                    })
                    .collect(),
            });
        }
        Ok(out)
    }

    /// Whose chat items are left out: my blocks plus the app's hidden list.
    pub(crate) fn chat_hidden(&self, ctx: &Ctx) -> HashSet<PublicKey> {
        let mut out = ctx.blocked.clone();
        out.extend(lock(&self.inner.chat_hidden).iter().copied());
        out
    }

    /// The items of a chat the thread shows (oldest first), in the order the
    /// thread shows them. The inbox line is the last of these, so the two
    /// can never disagree about what the newest message is.
    pub(crate) fn visible_items<'a>(
        &self,
        hidden: &HashSet<PublicKey>,
        items: &'a [ResolvedItem],
    ) -> Vec<&'a ResolvedItem> {
        items
            .iter()
            .filter(|i| !hidden.contains(&i.author))
            .collect()
    }

    /// True for a group I am out of (left, removed, or never a member as
    /// far as this phone knows). Such a group never counts as unread: a
    /// restore replays its history with every row unread, and there is
    /// nothing to answer there anyway.
    fn out_of_group(store: &hop_store::Store, key: &ChatKey) -> Result<bool, HopError> {
        Ok(match key {
            ChatKey::Group(g) => store.group_exit(g)?.is_some(),
            ChatKey::Direct(_) => false,
        })
    }

    /// Unread messages from others among a chat's visible items.
    fn unread_in(&self, visible: &[&ResolvedItem]) -> u32 {
        visible
            .iter()
            .filter(|i| !i.read && i.author != self.inner.me && i.event.is_none() && !i.removed)
            .count() as u32
    }

    /// Inbox line for a chat, from its resolved timeline.
    pub(crate) fn preview_of(&self, ctx: &Ctx, key: &ChatKey) -> Result<ChatPreview, HopError> {
        let items = ctx.store.chat_timeline(key)?;
        let hidden = self.chat_hidden(ctx);
        let visible = self.visible_items(&hidden, &items);
        let unread = if Self::out_of_group(ctx.store, key)? {
            0
        } else {
            self.unread_in(&visible)
        };
        let mut out = ChatPreview {
            chat: chat_id(key),
            last_text: None,
            last_ts: None,
            unread,
            last_tick: None,
            last_kind: PREVIEW_TEXT,
            last_from_me: false,
            last_author: None,
            last_media_count: 0,
            last_duration_ms: 0,
            last_post_author: None,
        };
        if let Some(i) = visible.last() {
            out.last_kind = preview_kind(i);
            out.last_from_me = i.author == self.inner.me;
            out.last_author = Some(short_name(&ctx.profile(&i.author)?));
            out.last_media_count = i.media.len() as u32;
            out.last_duration_ms = i
                .media
                .iter()
                .find(|m| m.kind == MEDIA_VOICE)
                .map_or(0, |m| m.duration_ms);
            out.last_post_author = i
                .shared_post
                .as_deref()
                .and_then(|raw| chat::shared_post(raw).ok())
                .and_then(|m| ctx.profile(&m.author).ok())
                .map(|p| short_name(&p));
        }
        let (last_text, last_ts, last_tick) = match visible.last() {
            Some(i) => {
                let recipients = chat_recipients(ctx.store, &self.inner.me, key)?;
                let acks = ctx.store.acks()?;
                let group_seen = group_seen_of(ctx.store, key)?;
                (
                    Some(summary(ctx, i)?),
                    Some(i.sort_ts),
                    self.tick_of(
                        i,
                        &recipients,
                        &acks,
                        group_seen.as_ref(),
                        receipts_on(ctx.store),
                    ),
                )
            }
            None => (None, None, None),
        };
        out.last_text = last_text;
        out.last_ts = last_ts;
        out.last_tick = last_tick;
        Ok(out)
    }

    /// Seals and publishes a chat body to a private chat or a group.
    pub(crate) fn send_chat_body(
        &self,
        key: &ChatKey,
        body: ChatBody,
    ) -> Result<hop_proto::Message, HopError> {
        body.validate()?;
        if self.is_linked() {
            // multi-device (#126): the main device seals and publishes it.
            if let ChatKey::Direct(to) = key {
                self.check_can_message(to)?;
            }
            return self.request_chat(key, body);
        }
        let too_large = |e: ProtoError| match e {
            ProtoError::TooLarge => HopError::invalid("that is too large to send in a chat"),
            e => e.into(),
        };
        match key {
            ChatKey::Direct(to) => {
                self.check_can_message(to)?;
                // multi-device (#126): v4 with slots for every device, when the recipient
                // reads it (has a device list); my devices get other messages forwarded.
                let devices = {
                    let store = self.store();
                    if store.has_device_list(to)? {
                        let mut d = store.linked_devices_of(to)?;
                        d.extend(store.linked_devices_of(&self.inner.me)?);
                        Some(d)
                    } else {
                        None
                    }
                };
                let envelope = match devices {
                    Some(d) => dm::seal_chat_multi(&self.inner.identity, to, &d, &body),
                    None => dm::seal_chat(&self.inner.identity, to, &body),
                }
                .map_err(too_large)?;
                let msg = self.publish(Content::Dm { envelope })?;
                self.with_net(|net| net.dm_sent(*to, msg.raw.clone()));
                self.emit(vec![HopEvent::MessagesChanged {
                    with_feed: to.to_feed_id(),
                }]);
                Ok(msg)
            }
            ChatKey::Group(gid) => {
                let s = self.store().group_state(gid)?.ok_or(HopError::NotFound)?;
                if !s.members.contains(&self.inner.me) {
                    return Err(HopError::invalid("you are not a member of this group"));
                }
                // 0.6 announcement mode: reactions, edits and unsends still go.
                if matches!(body, ChatBody::Message(_)) && !s.can_send(&self.inner.me) {
                    return Err(HopError::invalid("only admins can send messages"));
                }
                // multi-device (#126): members, then device slots within the cap.
                let to = {
                    let store = self.store();
                    hop_proto::devices::group_parties(&self.inner.me, &s.members, &|a| {
                        store.linked_devices_of(a).unwrap_or_default()
                    })
                };
                let plain = GroupChatPlain {
                    from: self.inner.me,
                    group_id: *gid,
                    epoch: s.epoch,
                    body,
                };
                let envelope =
                    group::seal_chat(&self.inner.identity, &to, &plain).map_err(too_large)?;
                let msg = self.publish(Content::GroupMsg { envelope })?;
                let raw = msg.raw.clone();
                self.with_net(|net| {
                    net.refresh();
                    net.group_sent(&to, raw);
                });
                self.emit(vec![HopEvent::GroupsChanged { group_id: hex(gid) }]);
                Ok(msg)
            }
        }
    }

    /// Sends a forwarded copy to `key`, then its "Forwarded" label. Plain
    /// text goes out in the 0.3 format like any plain message, so every app
    /// reads it; apps before 0.7 skip only the label.
    fn send_forward(&self, key: &ChatKey, m: &ChatMessage) -> Result<(), HopError> {
        let id = if m.media.is_empty() && m.shared_post.is_none() {
            let v = match key {
                ChatKey::Direct(to) => self.send_message(to.to_feed_id(), m.text.clone())?.id,
                ChatKey::Group(g) => self.send_group_message(hex(g), m.text.clone())?.id,
            };
            parse_msg(&v)?
        } else {
            self.send_chat_body(key, ChatBody::Message(m.clone()))?.id
        };
        self.send_chat_body(key, ChatBody::Forwarded { target: id })?;
        Ok(())
    }

    fn check_can_message(&self, to: &PublicKey) -> Result<(), HopError> {
        if *to == self.inner.me {
            return Err(HopError::invalid("you cannot message yourself"));
        }
        let store = self.store();
        if store.is_blocked(to)? {
            return Err(HopError::invalid("you blocked this person"));
        }
        let in_hops = store.hops()?.get(to).is_some();
        if !in_hops && !store.correspondents()?.contains(to) {
            return Err(HopError::invalid(
                "you can message people within 2 hops of you",
            ));
        }
        Ok(())
    }

    /// The resolved item `id` in `key`.
    pub(crate) fn chat_item(&self, key: &ChatKey, id: &MsgId) -> Result<ResolvedItem, HopError> {
        self.store()
            .chat_timeline(key)?
            .into_iter()
            .find(|i| i.id == *id)
            .ok_or(HopError::NotFound)
    }

    pub(crate) fn one_view(&self, key: &ChatKey, id: &MsgId) -> Result<ChatItemView, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let items = store.chat_timeline(key)?;
        let i = items
            .iter()
            .position(|x| x.id == *id)
            .ok_or(HopError::NotFound)?;
        let mut v = self.item_views(&ctx, key, &items[..=i], i)?;
        v.pop().ok_or(HopError::NotFound)
    }

    pub(crate) fn seal_attachment(&self, m: &ChatMediaInput) -> Result<ChatMedia, HopError> {
        if m.data.is_empty() || m.data.len() > MAX_MEDIA_PLAIN_BYTES {
            return Err(HopError::invalid("attachments must be at most 200 KiB"));
        }
        if m.preview.len() > MAX_PREVIEW_BYTES {
            return Err(HopError::invalid("attachment preview too large"));
        }
        let (mime, width, height, duration_ms) = match m.kind {
            MEDIA_IMAGE => {
                let mime = mime_from_name(&m.mime)
                    .ok_or_else(|| HopError::invalid("photos must be WebP, JPEG or PNG"))?;
                if sniff_image(&m.data) != Some(mime) {
                    return Err(HopError::invalid("image bytes do not match their type"));
                }
                (mime, m.width, m.height, 0)
            }
            MEDIA_VOICE => {
                if m.duration_ms == 0 || m.duration_ms > VOICE_SEND_MAX_MS + VOICE_SLACK_MS {
                    return Err(HopError::invalid(
                        "voice messages can be up to a minute long",
                    ));
                }
                if m.preview.len() > 64 {
                    return Err(HopError::invalid("voice waveform too large"));
                }
                (AUDIO_AAC_MP4, 0, 0, m.duration_ms.min(VOICE_SEND_MAX_MS))
            }
            _ => return Err(HopError::invalid("unknown attachment kind")),
        };
        let sealed = chat::seal_media(&m.data)?;
        self.blobs().put_own(&sealed.ciphertext)?;
        Ok(ChatMedia {
            kind: m.kind,
            hash: sealed.hash,
            size: sealed.ciphertext.len() as u32,
            key: sealed.key,
            mime,
            width,
            height,
            duration_ms,
            preview: m.preview.clone(),
        })
    }

    // -------------------------------------------------------------- network glue

    /// New chat attachments from others: always fetched (from the sender,
    /// or whoever has them; pubs cannot see which blobs a chat uses).
    pub(crate) fn fetch_chat_media_list(&self, list: Vec<(PublicKey, [u8; 32], u32)>) {
        let wanted: Vec<_> = {
            let blobs = self.blobs();
            list.into_iter().filter(|(_, h, _)| !blobs.has(h)).collect()
        };
        if wanted.is_empty() {
            return;
        }
        self.with_net(|net| {
            for (author, h, size) in wanted {
                net.fetch_blob(h, size, vec![author]);
            }
        });
    }

    /// After a start: re-queue chat attachments not held yet.
    pub(crate) fn requeue_chat_media(&self) {
        let list = self
            .store()
            .recent_chat_media(REQUEUE_MEDIA)
            .unwrap_or_default();
        self.fetch_chat_media_list(list.into_iter().map(|(h, s, a)| (a, h, s)).collect());
    }

    /// A blob arrived: pin it if it is a chat attachment (the cache must not
    /// evict a conversation's photos and voice notes).
    pub(crate) fn chat_blob_ready(&self, hash: &[u8; 32]) {
        if self.store().is_chat_media(hash).unwrap_or(false) {
            self.blobs().pin(hash);
        }
    }

    /// A group read receipt arrived.
    pub(crate) fn chat_seen_group(
        &self,
        peer: PublicKey,
        group: [u8; 16],
        seq: u64,
    ) -> Option<HopEvent> {
        if !self.store().record_group_seen(&peer, &group, seq).ok()? {
            return None;
        }
        Some(HopEvent::GroupsChanged {
            group_id: hex(&group),
        })
    }

    /// Someone is typing to me or in a group (hop-net checked blocks and
    /// membership). People hidden from chats are left out.
    pub(crate) fn chat_typing_event(
        &self,
        peer: PublicKey,
        group: Option<[u8; 16]>,
    ) -> Option<HopEvent> {
        if lock(&self.inner.chat_hidden).contains(&peer) {
            return None;
        }
        let chat = match group {
            Some(g) => hex(&g),
            None => peer.to_feed_id(),
        };
        Some(HopEvent::Typing {
            chat,
            from_feed: peer.to_feed_id(),
        })
    }

    /// A read receipt arrived.
    pub(crate) fn chat_seen(&self, peer: PublicKey, seq: u64) -> Option<HopEvent> {
        self.store().record_seen(&peer, seq).ok().flatten()?;
        Some(HopEvent::MessagesChanged {
            with_feed: peer.to_feed_id(),
        })
    }

    /// Samples what connected peers hold of my feed and emits changes for
    /// chats whose ticks moved.
    fn sample_acks(&self) -> Vec<HopEvent> {
        let held = self
            .with_net(|net| net.peers_listing(&self.inner.me))
            .unwrap_or_default();
        let mut store = self.store();
        let Ok(changed) = store.record_acks(&held) else {
            return Vec::new();
        };
        if changed.is_empty() {
            return Vec::new();
        }
        let from = changed.iter().map(|c| c.1).min().unwrap_or(0);
        let to = changed.iter().map(|c| c.2).max().unwrap_or(0);
        let keys = store.my_chats_between(from, to).unwrap_or_default();
        keys.into_iter()
            .map(|k| match k {
                ChatKey::Direct(p) => HopEvent::MessagesChanged {
                    with_feed: p.to_feed_id(),
                },
                ChatKey::Group(g) => HopEvent::GroupsChanged { group_id: hex(&g) },
            })
            .collect()
    }

    /// Starts the delivery-tick sampler (lives as long as the node).
    pub(crate) fn spawn_ack_task(inner: &Arc<Inner>) {
        let weak = Arc::downgrade(inner);
        inner.handle.spawn(async move {
            let mut every = tokio::time::interval(ACK_EVERY);
            every.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
            loop {
                every.tick().await;
                let Some(inner) = weak.upgrade() else {
                    return;
                };
                if lock(&inner.net).is_none() || inner.opts.is_pub {
                    continue;
                }
                let node = HopNode { inner };
                let events = tokio::task::block_in_place(|| node.sample_acks());
                if !events.is_empty() {
                    node.emit(events);
                }
            }
        });
    }
}

#[uniffi::export]
impl HopNode {
    /// The last `limit` items of a chat (oldest first), resolved: edits,
    /// unsends and reactions applied. Marks the chat read and, with read
    /// receipts on, tells the other person (private chats only).
    pub fn chat_messages(&self, chat: String, limit: u32) -> Result<Vec<ChatItemView>, HopError> {
        let key = parse_chat(&chat)?;
        let limit = limit.clamp(1, 2000) as usize;
        let (items, had_unread, group_receipts) = {
            let mut store = self.store();
            let items = store.chat_timeline(&key)?;
            let had_unread = items.iter().any(|i| !i.read && i.author != self.inner.me);
            // Group read receipts: one per author whose messages were unread,
            // up to the newest of theirs in this group.
            let mut group_receipts: HashMap<PublicKey, u64> = HashMap::new();
            if let ChatKey::Group(_) = &key {
                let unread_authors: std::collections::HashSet<PublicKey> = items
                    .iter()
                    .filter(|i| !i.read && i.author != self.inner.me && i.event.is_none())
                    .map(|i| i.author)
                    .collect();
                for i in &items {
                    if unread_authors.contains(&i.author) {
                        let e = group_receipts.entry(i.author).or_insert(0);
                        *e = (*e).max(i.seq);
                    }
                }
            }
            // Rows the timeline does not show (a message sealed to me after
            // I left, say) are marked read too, so a chat never stays
            // flagged once opened.
            if had_unread || store.has_unread_rows(&key)? {
                match &key {
                    ChatKey::Direct(p) => store.mark_dms_read(p)?,
                    ChatKey::Group(g) => store.mark_group_read(g)?,
                }
                store.mark_chat_read(&key)?;
            }
            (items, had_unread, group_receipts)
        };
        if had_unread {
            self.sync_read_chat(&key); // multi-device (#126)
        }
        if had_unread && self.read_receipts_on() {
            match &key {
                ChatKey::Direct(peer) => {
                    let seq = self.store().latest_seq_from(peer)?;
                    if seq > 0 {
                        self.with_net(|net| net.send_seen(*peer, seq));
                    }
                }
                ChatKey::Group(g) => {
                    self.with_net(|net| {
                        for (author, seq) in &group_receipts {
                            net.send_seen_group(*author, *g, *seq);
                        }
                    });
                }
            }
        }
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let from = items.len().saturating_sub(limit);
        self.item_views(&ctx, &key, &items, from)
    }

    /// Sends a message. Plain text with nothing else goes out in the 0.3
    /// format (every app reads it); replies, attachments and shared posts
    /// use a 0.4 chat body (0.3 apps skip it).
    pub fn chat_send(&self, chat: String, input: ChatSendInput) -> Result<ChatItemView, HopError> {
        let key = parse_chat(&chat)?;
        let text = input.text.trim().to_string();
        if input.media.len() > MAX_CHAT_MEDIA {
            return Err(HopError::invalid("at most 4 attachments per message"));
        }
        let shared_post = match &input.shared_post_id {
            Some(id) => {
                let id = parse_msg(id)?;
                let msg = self.store().message(&id)?.ok_or(HopError::NotFound)?;
                if !matches!(msg.content, Content::Post { .. }) {
                    return Err(HopError::invalid("only posts can be sent in a chat"));
                }
                Some(msg.raw)
            }
            None => None,
        };
        let reply_to = input.reply_to.as_deref().map(parse_msg).transpose()?;
        if text.is_empty() && input.media.is_empty() && shared_post.is_none() {
            return Err(HopError::invalid("nothing to send"));
        }
        let id = if reply_to.is_none() && input.media.is_empty() && shared_post.is_none() {
            // 0.3-compatible plain text.
            match key {
                ChatKey::Direct(to) => {
                    let v = self.send_message(to.to_feed_id(), text)?;
                    parse_msg(&v.id)?
                }
                ChatKey::Group(g) => {
                    let v = self.send_group_message(hex(&g), text)?;
                    parse_msg(&v.id)?
                }
            }
        } else {
            let mut media = Vec::with_capacity(input.media.len());
            for m in &input.media {
                media.push(self.seal_attachment(m)?);
            }
            let body = ChatBody::Message(ChatMessage {
                text,
                reply_to,
                media,
                shared_post,
            });
            self.send_chat_body(&key, body)?.id
        };
        if self.is_linked() {
            // multi-device (#126): not published yet; the main device does it.
            return pending_item_view(self, &id, input.text.trim());
        }
        self.one_view(&key, &id)
    }
    /// Reacts to a message; `emoji` "" removes my reaction. One per person:
    /// my newest reaction replaces the previous one.
    pub fn chat_react(
        &self,
        chat: String,
        message_id: String,
        emoji: String,
    ) -> Result<(), HopError> {
        let key = parse_chat(&chat)?;
        let target = parse_msg(&message_id)?;
        let item = self.chat_item(&key, &target)?;
        if item.event.is_some() || item.removed {
            return Err(HopError::invalid("you cannot react to that"));
        }
        let emoji = emoji.trim().to_string();
        self.send_chat_body(&key, ChatBody::Reaction { target, emoji })?;
        Ok(())
    }

    /// Replaces the text of my message.
    pub fn chat_edit(
        &self,
        chat: String,
        message_id: String,
        text: String,
    ) -> Result<(), HopError> {
        let key = parse_chat(&chat)?;
        let target = parse_msg(&message_id)?;
        let item = self.chat_item(&key, &target)?;
        if item.author != self.inner.me || item.event.is_some() || item.removed {
            return Err(HopError::invalid("you can only edit your own messages"));
        }
        let text = text.trim().to_string();
        if text.is_empty() && item.media.is_empty() && item.shared_post.is_none() {
            return Err(HopError::invalid("a message cannot be empty"));
        }
        self.send_chat_body(&key, ChatBody::Edit { target, text })?;
        Ok(())
    }

    /// Marks my message removed. Apps that understand it hide it; a copy
    /// someone already saw, or an older app, may keep it.
    pub fn chat_unsend(&self, chat: String, message_id: String) -> Result<(), HopError> {
        let key = parse_chat(&chat)?;
        let target = parse_msg(&message_id)?;
        let item = self.chat_item(&key, &target)?;
        if item.author != self.inner.me || item.event.is_some() {
            return Err(HopError::invalid("you can only unsend your own messages"));
        }
        if item.removed {
            return Ok(());
        }
        self.send_chat_body(&key, ChatBody::Unsend { target })?;
        Ok(())
    }

    /// 0.7: forwards a message to other chats (private or group): its text,
    /// photos, voice note or shared post go out as a new message from me,
    /// labelled "Forwarded". Events, nudges, Jam invites and removed
    /// messages cannot be forwarded, nor attachments not downloaded yet.
    /// One result per target, in order; an error is per target, so one chat
    /// refusing does not stop the others.
    pub fn chat_forward(
        &self,
        chat: String,
        message_id: String,
        to: Vec<String>,
    ) -> Result<Vec<ChatForwardResult>, HopError> {
        let key = parse_chat(&chat)?;
        let target = parse_msg(&message_id)?;
        let item = self.chat_item(&key, &target)?;
        let message = forwardable(&item)?;
        {
            let mut blobs = self.blobs();
            for m in &message.media {
                if !blobs.has(&m.hash) {
                    return Err(HopError::invalid(
                        "download the photo or voice message before forwarding it",
                    ));
                }
                // I serve it now, so it must not be evicted.
                blobs.pin(&m.hash);
            }
        }
        let mut chats: Vec<String> = Vec::new();
        for c in to {
            let c = c.trim().to_string();
            if !c.is_empty() && !chats.contains(&c) {
                chats.push(c);
            }
        }
        if chats.is_empty() {
            return Err(HopError::invalid("pick a chat to forward to"));
        }
        if chats.len() > MAX_FORWARD_TARGETS {
            return Err(HopError::invalid(format!(
                "forward to at most {MAX_FORWARD_TARGETS} chats at once"
            )));
        }
        let mut out = Vec::with_capacity(chats.len());
        for c in chats {
            let error = parse_chat(&c)
                .and_then(|k| self.send_forward(&k, &message))
                .err()
                .map(|e| e.to_string());
            out.push(ChatForwardResult { chat: c, error });
        }
        Ok(out)
    }

    /// 0.7: people whose messages, reactions and chats are left out of every
    /// chat view (the thread, the inbox line, unread counts), on top of the
    /// people I blocked. The app passes its local block list; memory only.
    pub fn set_chat_hidden(&self, feeds: Vec<String>) {
        let set: HashSet<PublicKey> = feeds
            .iter()
            .filter_map(|f| PublicKey::parse(f.trim()).ok())
            .collect();
        *lock(&self.inner.chat_hidden) = set;
    }

    /// Decrypted attachment bytes if the blob is on this phone.
    pub fn chat_media(&self, hash: String) -> Option<Vec<u8>> {
        let h = parse_hash(&hash).ok()?;
        let (key, _, _) = self.store().chat_media(&h).ok()??;
        let ct = self.blobs().get(&h)?;
        chat::open_media(&ct, &key, &h)
    }

    /// Downloads an attachment; `ImageReady { hash }` follows.
    pub fn fetch_chat_media(&self, hash: String) -> Result<(), HopError> {
        let h = parse_hash(&hash)?;
        if self.blobs().has(&h) {
            self.emit(vec![HopEvent::ImageReady { hash: hex(&h) }]);
            return Ok(());
        }
        let (_, size, author) = self.store().chat_media(&h)?.ok_or(HopError::NotFound)?;
        self.with_net(|net| net.fetch_blob(h, size, vec![author]))
            .ok_or_else(|| HopError::Network {
                msg: "not started".into(),
            })
    }

    /// Inbox lines for every chat (private and group), newest first.
    pub fn chat_previews(&self) -> Result<Vec<ChatPreview>, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let hidden = self.chat_hidden(&ctx);
        let mut keys: Vec<ChatKey> = store
            .direct_chat_peers()?
            .into_iter()
            .filter(|p| !hidden.contains(p))
            .map(ChatKey::Direct)
            .collect();
        keys.extend(store.group_ids()?.into_iter().map(ChatKey::Group));
        let mut out = Vec::with_capacity(keys.len());
        for k in keys {
            out.push(self.preview_of(&ctx, &k)?);
        }
        out.sort_by_key(|p| std::cmp::Reverse(p.last_ts.unwrap_or(0)));
        Ok(out)
    }

    /// Unread messages across every private chat and group (0.3 and 0.4
    /// rows), the sum of `chat_previews` unread counts, without resolving
    /// chats that have nothing unread. `exclude`: chat ids to leave out
    /// (muted chats; muting lives in the app).
    pub fn chat_unread_total(&self, exclude: Vec<String>) -> Result<u32, HopError> {
        let skip: Vec<ChatKey> = exclude.iter().filter_map(|c| parse_chat(c).ok()).collect();
        let store = self.store();
        let mut blocked = store.blocked_by_me()?;
        blocked.extend(lock(&self.inner.chat_hidden).iter().copied());
        let mut total = 0u32;
        for key in store.chats_with_unread()? {
            if skip.contains(&key) {
                continue;
            }
            if let ChatKey::Direct(p) = &key
                && blocked.contains(p)
            {
                continue;
            }
            if Self::out_of_group(&store, &key)? {
                continue;
            }
            let items = store.chat_timeline(&key)?;
            let visible: Vec<&ResolvedItem> = items
                .iter()
                .filter(|i| !blocked.contains(&i.author))
                .collect();
            total = total.saturating_add(self.unread_in(&visible));
        }
        Ok(total)
    }

    /// Message info for one of my messages: who has it and who read it,
    /// with times when this phone recorded them.
    pub fn chat_item_receipts(
        &self,
        chat: String,
        item_id: String,
    ) -> Result<ChatReceipts, HopError> {
        let key = parse_chat(&chat)?;
        let id = parse_msg(&item_id)?;
        let item = self.chat_item(&key, &id)?;
        if item.author != self.inner.me || item.event.is_some() {
            return Err(HopError::invalid("message info is for your own messages"));
        }
        let store = self.store();
        let blobs = self.blobs();
        let ctx = Ctx::new(&store, &blobs)?;
        let recipients = chat_recipients(&store, &self.inner.me, &key)?;
        let acks = store.acks()?;
        let group_seen = group_seen_of(&store, &key)?;
        let receipts = receipts_on(&store);
        let tick = self
            .tick_of(&item, &recipients, &acks, group_seen.as_ref(), receipts)
            .unwrap_or(ChatTick::Pending);
        let mut out = ChatReceipts {
            tick,
            sent_at: item.ts,
            seen: Vec::new(),
            delivered: Vec::new(),
            waiting: Vec::new(),
        };
        for p in &recipients {
            if ctx.blocked.contains(p) {
                continue;
            }
            let r = store.receipt(&key, p, item.seq)?;
            let seen = r.seen && receipts;
            let view = ChatReceiptView {
                person: ctx.profile(p)?,
                delivered_at: r.delivered_at,
                seen_at: if seen { r.seen_at } else { None },
            };
            if seen {
                out.seen.push(view);
            } else if r.delivered {
                out.delivered.push(view);
            } else {
                out.waiting.push(view);
            }
        }
        // Most recent first within each list.
        out.seen
            .sort_by_key(|v| std::cmp::Reverse(v.seen_at.unwrap_or(0)));
        out.delivered
            .sort_by_key(|v| std::cmp::Reverse(v.delivered_at.unwrap_or(0)));
        Ok(out)
    }

    /// 0.7: tells the people in a chat that I am typing, over live
    /// connections only (nothing is stored or queued; people not connected
    /// or on older versions simply don't see it). The app calls this at most
    /// every few seconds while I type, and only with the typing setting on.
    /// Returns how many people it went to.
    pub fn chat_typing(&self, chat: String) -> Result<u32, HopError> {
        let key = parse_chat(&chat)?;
        let me = self.inner.me;
        let to: Vec<PublicKey> = {
            let store = self.store();
            match &key {
                ChatKey::Direct(p) => {
                    if store.is_blocked(p)? {
                        return Ok(0);
                    }
                    vec![*p]
                }
                ChatKey::Group(g) => match store.group_state(g)? {
                    Some(s) if s.is_member(&me) => {
                        let blocked = store.blocked_by_me()?;
                        s.members
                            .into_iter()
                            .filter(|m| *m != me && !blocked.contains(m))
                            .collect()
                    }
                    _ => return Ok(0),
                },
            }
        };
        let group = match key {
            ChatKey::Group(g) => Some(g),
            ChatKey::Direct(_) => None,
        };
        Ok(self
            .with_net(|net| to.iter().filter(|p| net.send_typing(**p, group)).count() as u32)
            .unwrap_or(0))
    }

    /// Read receipts ("Seen"): on by default. Mutual: with them off I send
    /// none and see none.
    pub fn set_read_receipts(&self, on: bool) -> Result<(), HopError> {
        self.store()
            .meta_set(META_READ_RECEIPTS, if on { b"1" } else { b"0" })?;
        Ok(())
    }

    pub fn read_receipts(&self) -> bool {
        self.read_receipts_on()
    }

    /// Longest voice message this version records, in milliseconds.
    pub fn voice_note_max_ms(&self) -> u32 {
        VOICE_SEND_MAX_MS
    }

    /// Largest attachment (plain bytes) a chat message can carry.
    pub fn chat_media_max_bytes(&self) -> u32 {
        MAX_MEDIA_PLAIN_BYTES as u32
    }
}

/// multi-device (#126): a stand-in for my message while the main device publishes it.
fn pending_item_view(node: &HopNode, id: &MsgId, text: &str) -> Result<ChatItemView, HopError> {
    Ok(ChatItemView {
        id: id.to_msg_id(),
        author: node.me()?,
        from_me: true,
        ts: hop_proto::now_ms(),
        text: Some(text.to_string()),
        event: None,
        reply: None,
        media: Vec::new(),
        shared_post: None,
        edited: false,
        removed: false,
        reactions: Vec::new(),
        tick: Some(ChatTick::Pending),
        seen_by: 0,
        nudge: false,
        jam: None,
        forwarded: false,
        app_card: None,
        apps: Vec::new(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preview_kinds() {
        let item = |text: Option<&str>, media: Vec<ChatMedia>, post: bool| ResolvedItem {
            id: Hash([1; 32]),
            author: hop_proto::Identity::generate().public(),
            seq: 1,
            ts: 0,
            sort_ts: 0,
            read: true,
            text: text.map(str::to_string),
            event: None,
            reply_to: None,
            media,
            shared_post: post.then(Vec::new),
            edited: false,
            removed: false,
            reactions: vec![],
            nudge: false,
            jam: None,
            jam_ended: false,
            forwarded: false,
            app_card: None,
            apps: vec![],
        };
        let media = |kind| ChatMedia {
            kind,
            hash: [0; 32],
            size: 1,
            key: [0; 32],
            mime: 0,
            width: 0,
            height: 0,
            duration_ms: 1200,
            preview: vec![],
        };
        assert_eq!(preview_kind(&item(Some("hi"), vec![], false)), PREVIEW_TEXT);
        assert_eq!(
            preview_kind(&item(Some(""), vec![media(MEDIA_IMAGE)], false)),
            PREVIEW_PHOTO
        );
        assert_eq!(
            preview_kind(&item(Some(" "), vec![media(MEDIA_VOICE)], false)),
            PREVIEW_VOICE
        );
        assert_eq!(
            preview_kind(&item(Some("caption"), vec![media(MEDIA_IMAGE)], false)),
            PREVIEW_TEXT
        );
        assert_eq!(preview_kind(&item(Some(""), vec![], true)), PREVIEW_POST);
        assert_eq!(
            preview_kind(&item(Some(""), vec![media(9)], false)),
            PREVIEW_ATTACHMENT
        );
        let mut gone = item(Some("x"), vec![], false);
        gone.removed = true;
        assert_eq!(preview_kind(&gone), PREVIEW_REMOVED);
    }

    #[test]
    fn chat_ids_round_trip() {
        let g: hop_proto::group::GroupId = [0xab; 16];
        let k = ChatKey::Group(g);
        assert_eq!(parse_chat(&chat_id(&k)).unwrap(), k);
        let p = hop_proto::Identity::generate().public();
        let k = ChatKey::Direct(p);
        assert_eq!(parse_chat(&chat_id(&k)).unwrap(), k);
        assert!(parse_chat("nope").is_err());
    }
}
