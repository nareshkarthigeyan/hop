//! account: what "Delete account" has to take back from my own feed.

use hop_proto::{MsgId, PublicKey};

use crate::{Result, Store, col_hash, col_pk};

/// My public activity that can still be withdrawn with a signed message.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct MyActivity {
    /// My posts (including replies and quotes) not yet deleted.
    pub posts: Vec<MsgId>,
    /// My active reposts (the repost message ids, deleted like posts).
    pub reposts: Vec<MsgId>,
    /// Posts I currently like.
    pub likes: Vec<MsgId>,
    /// Feeds I currently follow.
    pub following: Vec<PublicKey>,
}

impl Store {
    /// Everything of mine a deletion withdraws, oldest first.
    pub fn my_activity(&self) -> Result<MyActivity> {
        let me = &self.my_pk.0[..];
        let ids = |sql: &str| -> Result<Vec<MsgId>> {
            let mut st = self.conn.prepare(sql)?;
            let rows = st.query_map([me], |r| col_hash(r, 0))?;
            Ok(rows.collect::<rusqlite::Result<_>>()?)
        };
        let posts = ids("SELECT id FROM posts WHERE author = ?1 AND deleted = 0 ORDER BY seq")?;
        let reposts = ids("SELECT id FROM reposts WHERE author = ?1 AND active = 1 ORDER BY seq")?;
        let likes = ids("SELECT target FROM likes WHERE author = ?1 AND active = 1 ORDER BY seq")?;
        let following = {
            let mut st = self.conn.prepare(
                "SELECT feed FROM follows WHERE author = ?1 AND state = 1 AND feed != ?1
                 ORDER BY seq",
            )?;
            let rows = st.query_map([me], |r| col_pk(r, 0))?;
            rows.collect::<rusqlite::Result<_>>()?
        };
        Ok(MyActivity {
            posts,
            reposts,
            likes,
            following,
        })
    }
}
