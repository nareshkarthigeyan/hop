//! chat lane: app records in chats: nudge kinds and nudge wars, shared lists and countdowns,
//! games and doodles (see `hop_proto::chat`, "App records").
//!
//! The core carries the records: it seals and syncs them like any chat body, attaches them to
//! their target message on each phone (`hop_store::chat::resolve`) and tells the app when one
//! arrives. What a record means (a move, a ticked item) is the app's to decide and check, so a
//! phone can never be made to accept a move its own rules refuse.

use hop_proto::chat::{AppRecord, ChatBody, MAX_APP_DATA, is_app_kind, is_card_kind};
use hop_proto::now_ms;
use hop_store::ChatKey;

use crate::chat::{ChatItemView, chat_id, parse_chat};
use crate::node::HopNode;
use crate::types::HopError;
use crate::views::hex;

/// One app record on a chat item.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatAppView {
    pub author_feed: String,
    pub from_me: bool,
    /// When its author sent it (their clock, Unix ms).
    pub ts: i64,
    /// Its author's feed seq (orders one person's records).
    pub seq: u64,
    pub kind: u8,
    pub data: Vec<u8>,
    /// My records only: delivery state, worked out like a chat message's tick from what each
    /// recipient's phone has acknowledged of my feed (`None` for others' records).
    pub tick: Option<crate::chat::ChatTick>,
    /// My records only: the recipients whose phones hold it (feed ids; in a group, out of
    /// `recipients`).
    pub delivered_to: Vec<String>,
    /// My records only: how many people it is for (1 in a private chat, the other members in a
    /// group).
    pub recipients: u32,
}

/// The first line of a card's text: what newer apps show for it in the inbox and in quotes (the
/// rest of the text is written for older apps).
pub(crate) fn card_title(text: &str) -> &str {
    text.lines().next().unwrap_or("").trim()
}

fn check_kind(kind: u8, data: &[u8]) -> Result<(), HopError> {
    if !is_app_kind(kind) {
        return Err(HopError::invalid("unknown app record kind"));
    }
    if data.len() > MAX_APP_DATA {
        return Err(HopError::invalid("that is too large to send in a chat"));
    }
    Ok(())
}

#[uniffi::export]
impl HopNode {
    /// chat lane: starts a card in a chat: `text` (shown as is by apps that predate cards, its
    /// first line by newer ones in the inbox) followed by a card record of `kind` (30-39) with
    /// `data`. Plain text goes in the oldest format every app reads. Returns the card.
    pub fn chat_card_send(
        &self,
        chat: String,
        kind: u8,
        text: String,
        data: Vec<u8>,
    ) -> Result<ChatItemView, HopError> {
        if !is_card_kind(kind) {
            return Err(HopError::invalid("not a card kind"));
        }
        check_kind(kind, &data)?;
        let key = parse_chat(&chat)?;
        let text = text.trim().to_string();
        if text.is_empty() {
            return Err(HopError::invalid("a card needs a line of text"));
        }
        let id = match key {
            ChatKey::Direct(to) => self.send_message(to.to_feed_id(), text)?.id,
            ChatKey::Group(g) => self.send_group_message(hex(&g), text)?.id,
        };
        let target = crate::chat::parse_msg_id(&id)?;
        self.send_chat_body(&key, ChatBody::App(AppRecord { kind, target, data }))?;
        self.chat_item_view(&key, &target)
    }

    /// chat lane: sends an app record of `kind` (30-49) about message `target` in a chat (a move,
    /// an edit to a list, a nudge's kind). Delivered like any chat body.
    pub fn chat_app_send(
        &self,
        chat: String,
        target: String,
        kind: u8,
        data: Vec<u8>,
    ) -> Result<(), HopError> {
        check_kind(kind, &data)?;
        let key = parse_chat(&chat)?;
        let target = crate::chat::parse_msg_id(&target)?;
        // The target must be in this chat on this phone.
        self.chat_item(&key, &target)?;
        self.send_chat_body(&key, ChatBody::App(AppRecord { kind, target, data }))?;
        Ok(())
    }

    /// chat lane: nudges a friend with a kind (an app record of `kind` 40-49 and `data` right
    /// after the nudge; apps before it see a plain nudge). Besides the hourly nudge, a reply to
    /// their newest nudge is always allowed while it is under [`WAR_WINDOW_MS`] old, at most one
    /// every [`WAR_REPLY_GAP_MS`] (nudge wars). Returns when it was sent.
    pub fn nudge_with(&self, feed: String, kind: u8, data: Vec<u8>) -> Result<i64, HopError> {
        if is_card_kind(kind) || kind >= hop_proto::chat::MONEY_KIND_MIN {
            return Err(HopError::invalid("not a nudge record kind"));
        }
        check_kind(kind, &data)?;
        let (ts, id) = self.nudge_message(&feed, now_ms())?;
        let pk = crate::friends::parse_feed_id(&feed)?;
        self.send_chat_body(
            &ChatKey::Direct(pk),
            ChatBody::App(AppRecord {
                kind,
                target: id,
                data,
            }),
        )?;
        Ok(ts)
    }
}

/// chat lane: how long a nudge war waits for the next reply.
pub const WAR_WINDOW_MS: i64 = 10 * 60 * 1000;
/// chat lane: shortest gap between two of my replies in a nudge war.
pub const WAR_REPLY_GAP_MS: i64 = 5 * 1000;

/// May I nudge now? `mine`/`theirs`: when each of us last nudged in our chat.
pub(crate) fn nudge_allowed(
    now: i64,
    mine: Option<i64>,
    theirs: Option<i64>,
    every: i64,
) -> Result<(), String> {
    // A reply in a nudge war: their nudge is the newest and still fresh.
    let replying = theirs.is_some_and(|t| now - t <= WAR_WINDOW_MS && mine.is_none_or(|m| t > m));
    if replying {
        if let Some(m) = mine
            && now - m < WAR_REPLY_GAP_MS
        {
            return Err("easy, wait a few seconds".into());
        }
        return Ok(());
    }
    if let Some(m) = mine {
        let wait = m + every - now;
        if wait > 0 {
            let mins = (wait + 59_999) / 60_000;
            return Err(format!("you can nudge them again in {mins} min"));
        }
    }
    Ok(())
}

impl HopNode {
    pub(crate) fn chat_item_view(
        &self,
        key: &ChatKey,
        id: &hop_proto::MsgId,
    ) -> Result<ChatItemView, HopError> {
        self.one_view(key, id)
    }

    /// The event for a new record from someone else.
    pub(crate) fn chat_app_event(
        &self,
        author: &hop_proto::PublicKey,
        key: ChatKey,
        rec: &AppRecord,
    ) -> crate::types::HopEvent {
        crate::types::HopEvent::ChatApp {
            chat: chat_id(&key),
            from_feed: author.to_feed_id(),
            kind: rec.kind,
            target: rec.target.to_msg_id(),
            data: rec.data.clone(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOUR: i64 = 3_600_000;

    #[test]
    fn hourly_nudge_without_a_war() {
        assert!(nudge_allowed(10 * HOUR, None, None, HOUR).is_ok());
        assert!(nudge_allowed(10 * HOUR, Some(10 * HOUR - 10_000), None, HOUR).is_err());
        assert!(nudge_allowed(10 * HOUR, Some(9 * HOUR), None, HOUR).is_ok());
    }

    #[test]
    fn replying_to_their_fresh_nudge_is_always_allowed_but_not_too_fast() {
        let now = 10 * HOUR;
        // I nudged 20 s ago, they nudged back 10 s ago: I may reply at once.
        assert!(nudge_allowed(now, Some(now - 20_000), Some(now - 10_000), HOUR).is_ok());
        // ...but not within 5 s of my last.
        assert!(nudge_allowed(now, Some(now - 3_000), Some(now - 2_000), HOUR).is_err());
        // Their nudge is older than mine: not a reply, the hourly rule applies.
        assert!(nudge_allowed(now, Some(now - 10_000), Some(now - 20_000), HOUR).is_err());
        // Their nudge went stale: the hourly rule applies again.
        assert!(
            nudge_allowed(now, Some(now - 30 * 60_000), Some(now - 11 * 60_000), HOUR).is_err()
        );
        // First reply to their nudge, never having nudged.
        assert!(nudge_allowed(now, None, Some(now - 1_000), HOUR).is_ok());
    }

    #[test]
    fn card_titles() {
        assert_eq!(
            card_title("Maya started tic-tac-toe\nUpdate Hop to play"),
            "Maya started tic-tac-toe"
        );
        assert_eq!(card_title("one line"), "one line");
        assert_eq!(card_title(""), "");
    }
}
