//! 0.4 polls (feed).
//!
//! A poll is published as two messages: an ordinary post whose text lists the
//! question and options (every version of Hop shows it), then a `Poll`
//! extension message naming that post. Votes are `PollVote` extension
//! messages. Versions before 0.4 store and relay the extension messages
//! without reading them, so they keep replicating the whole feed.

use hop_proto::message::{
    MAX_POLL_OPTION_CHARS, MAX_POLL_OPTIONS, MAX_POLL_QUESTION_CHARS, MIN_POLL_OPTIONS,
};
use hop_proto::{Content, Hash, now_ms};

use crate::node::HopNode;
use crate::types::*;
use crate::views::Ctx;

/// Shortest and longest time a poll stays open.
pub const MIN_POLL_SECS: u32 = 5 * 60;
pub const MAX_POLL_SECS: u32 = 7 * 24 * 60 * 60;

/// The text of a poll's post: what versions before 0.4 show.
pub fn poll_fallback_text(question: &str, options: &[String]) -> String {
    let mut s = format!("{}\n\n", question.trim());
    for (i, o) in options.iter().enumerate() {
        s.push_str(&format!("{}. {}\n", i + 1, o.trim()));
    }
    s.push_str("\nPoll: vote in Hop 0.4 or later");
    s
}

fn parse_msg(s: &str) -> Result<Hash, HopError> {
    Hash::parse(s.trim()).map_err(|_| HopError::invalid("not a message id"))
}

#[uniffi::export]
impl HopNode {
    /// Posts a poll with 2 to 4 options that stays open for `duration_secs`
    /// (5 minutes to 7 days). Votes are public, like likes.
    pub fn post_poll(
        &self,
        question: String,
        options: Vec<String>,
        duration_secs: u32,
    ) -> Result<PostView, HopError> {
        if !(MIN_POLL_SECS..=MAX_POLL_SECS).contains(&duration_secs) {
            return Err(HopError::invalid(
                "a poll stays open from 5 minutes to 7 days",
            ));
        }
        let question = question.trim().to_string();
        let options: Vec<String> = options.iter().map(|o| o.trim().to_string()).collect();
        if question.chars().count() > MAX_POLL_QUESTION_CHARS {
            return Err(HopError::invalid("the question is too long"));
        }
        if options.len() < MIN_POLL_OPTIONS || options.len() > MAX_POLL_OPTIONS {
            return Err(HopError::invalid("a poll has 2 to 4 options"));
        }
        if options
            .iter()
            .any(|o| o.is_empty() || o.chars().count() > MAX_POLL_OPTION_CHARS)
        {
            return Err(HopError::invalid("each option needs 1 to 50 characters"));
        }
        let closes_at = now_ms().saturating_add(duration_secs as i64 * 1000);
        // Check the poll before publishing its post, so a bad poll leaves
        // nothing behind.
        let probe = Content::Poll {
            post: Hash::of(b"probe"),
            question: question.clone(),
            options: options.clone(),
            closes_at,
        };
        probe.validate()?;
        let anchor = Content::post(poll_fallback_text(&question, &options), None, None, None);
        anchor.validate()?;
        let post = self.publish(anchor)?;
        self.publish(Content::Poll {
            post: post.id,
            question,
            options,
            closes_at,
        })?;
        self.post_view(&post.id)
    }

    /// Votes for option `choice` (0-based) in the poll on post `post_id`.
    /// Voting again changes the vote; votes after the poll ends are refused.
    pub fn vote_poll(&self, post_id: String, choice: u8) -> Result<PostView, HopError> {
        let post = parse_msg(&post_id)?;
        let poll = {
            let store = self.store();
            let blobs = self.blobs();
            Ctx::new(&store, &blobs)?.poll(&post)?
        }
        .ok_or(HopError::NotFound)?;
        if poll.ended {
            return Err(HopError::invalid("this poll has ended"));
        }
        if choice as usize >= poll.options.len() {
            return Err(HopError::invalid("no such option"));
        }
        if poll.my_vote != Some(choice) {
            self.publish(Content::PollVote { poll: post, choice })?;
        }
        self.post_view(&post)
    }
}

impl HopNode {
    fn post_view(&self, id: &Hash) -> Result<PostView, HopError> {
        let store = self.store();
        let blobs = self.blobs();
        let row = store.post(id)?.ok_or(HopError::NotFound)?;
        Ctx::new(&store, &blobs)?.post(&row, None)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fallback_text_fits_in_a_post() {
        let options: Vec<String> = (0..MAX_POLL_OPTIONS)
            .map(|_| "é".repeat(MAX_POLL_OPTION_CHARS))
            .collect();
        let text = poll_fallback_text(&"q".repeat(MAX_POLL_QUESTION_CHARS), &options);
        assert!(text.chars().count() <= hop_proto::message::MAX_POST_CHARS);
        let short = poll_fallback_text("Lunch?", &["Ramen".into(), "Tacos".into()]);
        assert_eq!(
            short,
            "Lunch?\n\n1. Ramen\n2. Tacos\n\nPoll: vote in Hop 0.4 or later"
        );
    }
}
