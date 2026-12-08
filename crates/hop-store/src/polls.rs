//! 0.4 polls (feed). A poll is an ordinary post (its text lists the question
//! and options, so older versions show it) plus a `Poll` message from the same
//! author that adds the options and closing time. Votes are `PollVote`
//! messages in the voters' own feeds; a voter's latest vote cast before the
//! poll closes counts.

use std::collections::HashMap;

use hop_proto::{Content, Message, MsgId, PublicKey};
use rusqlite::{Connection, OptionalExtension, params};

use crate::{Result, Store, col_hash, col_pk};

/// A poll attached to a post.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PollRow {
    pub post: MsgId,
    pub author: PublicKey,
    pub question: String,
    pub options: Vec<String>,
    /// Unix ms.
    pub closes_at: i64,
}

/// One vote message.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PollVoteRow {
    pub voter: PublicKey,
    /// Seq of the vote in the voter's feed: the higher one is the later vote.
    pub seq: u64,
    /// The vote's claimed time (unix ms), compared with the closing time.
    pub ts: i64,
    pub choice: u8,
}

/// Each voter's vote that counts: their latest (highest seq) vote cast at or
/// before `closes_at` whose choice is one of the `options` options.
pub fn current_votes(
    options: usize,
    closes_at: i64,
    votes: &[PollVoteRow],
) -> HashMap<PublicKey, u8> {
    let mut latest: HashMap<PublicKey, (u64, u8)> = HashMap::new();
    for v in votes {
        if v.ts > closes_at || v.choice as usize >= options {
            continue;
        }
        let e = latest.entry(v.voter).or_insert((v.seq, v.choice));
        if v.seq >= e.0 {
            *e = (v.seq, v.choice);
        }
    }
    latest.into_iter().map(|(k, (_, c))| (k, c)).collect()
}

/// Votes per option.
pub fn tally(options: usize, closes_at: i64, votes: &[PollVoteRow]) -> Vec<u32> {
    let mut counts = vec![0u32; options];
    for c in current_votes(options, closes_at, votes).into_values() {
        if let Some(n) = counts.get_mut(c as usize) {
            *n += 1;
        }
    }
    counts
}

/// Indexes a `Poll` or `PollVote` message. Runs inside the ingest transaction.
pub(crate) fn index(tx: &Connection, msg: &Message) -> Result<()> {
    match &msg.content {
        Content::Poll {
            post,
            question,
            options,
            closes_at,
        } => {
            // Only the anchor post's author can make it a poll, and only once.
            if crate::ingest::post_author(tx, post)? == Some(msg.author) {
                tx.execute(
                    "INSERT OR IGNORE INTO polls (post, author, question, options, closes_at)
                     VALUES (?1, ?2, ?3, ?4, ?5)",
                    params![
                        &post.0[..],
                        &msg.author.0[..],
                        question,
                        options.join("\n"),
                        closes_at
                    ],
                )?;
            }
        }
        Content::PollVote { poll, choice } => {
            tx.execute(
                "INSERT OR IGNORE INTO poll_votes (id, voter, poll, seq, ts, choice)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                params![
                    &msg.id.0[..],
                    &msg.author.0[..],
                    &poll.0[..],
                    msg.seq as i64,
                    msg.ts,
                    *choice as i64
                ],
            )?;
        }
        _ => {}
    }
    Ok(())
}

impl Store {
    /// The poll on post `post`, if it is one.
    pub fn poll(&self, post: &MsgId) -> Result<Option<PollRow>> {
        let mut st = self.conn.prepare_cached(
            "SELECT post, author, question, options, closes_at FROM polls WHERE post = ?1",
        )?;
        Ok(st
            .query_row([&post.0[..]], |r| {
                let options: String = r.get(3)?;
                Ok(PollRow {
                    post: col_hash(r, 0)?,
                    author: col_pk(r, 1)?,
                    question: r.get(2)?,
                    options: options.split('\n').map(str::to_string).collect(),
                    closes_at: r.get(4)?,
                })
            })
            .optional()?)
    }

    /// Every vote message for the poll on `post` that this node holds.
    pub fn poll_votes(&self, post: &MsgId) -> Result<Vec<PollVoteRow>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT voter, seq, ts, choice FROM poll_votes WHERE poll = ?1")?;
        let rows = st.query_map([&post.0[..]], |r| {
            Ok(PollVoteRow {
                voter: col_pk(r, 0)?,
                seq: r.get::<_, i64>(1)? as u64,
                ts: r.get(2)?,
                choice: r.get::<_, i64>(3)?.clamp(0, u8::MAX as i64) as u8,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pk(i: u8) -> PublicKey {
        PublicKey([i; 32])
    }

    fn vote(voter: u8, seq: u64, ts: i64, choice: u8) -> PollVoteRow {
        PollVoteRow {
            voter: pk(voter),
            seq,
            ts,
            choice,
        }
    }

    #[test]
    fn latest_vote_wins() {
        let votes = [
            vote(1, 5, 100, 0),
            vote(1, 9, 200, 1), // changed their mind
            vote(2, 3, 100, 1),
            vote(3, 4, 100, 0),
        ];
        assert_eq!(tally(2, 1_000, &votes), vec![1, 2]);
        // Order of arrival does not matter, only seq.
        let mut rev = votes.to_vec();
        rev.reverse();
        assert_eq!(tally(2, 1_000, &rev), vec![1, 2]);
        assert_eq!(current_votes(2, 1_000, &votes)[&pk(1)], 1);
    }

    #[test]
    fn votes_after_the_close_do_not_count() {
        let votes = [
            vote(1, 1, 100, 0),
            vote(1, 2, 600, 1), // after the close: the earlier vote stands
            vote(2, 1, 501, 1), // only voted late
            vote(3, 1, 500, 1), // exactly at the close counts
        ];
        assert_eq!(tally(2, 500, &votes), vec![1, 1]);
        assert_eq!(current_votes(2, 500, &votes).get(&pk(2)), None);
    }

    #[test]
    fn out_of_range_choices_are_ignored() {
        let votes = [vote(1, 1, 1, 0), vote(1, 2, 2, 3), vote(2, 1, 1, 2)];
        assert_eq!(tally(2, 10, &votes), vec![1, 0]);
        assert_eq!(tally(3, 10, &votes), vec![1, 0, 1]);
    }
}
