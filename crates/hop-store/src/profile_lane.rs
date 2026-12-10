//! profile: the profile records (extension variants 50 to 59): link lists
//! (#106).
//!
//! Each record kind keeps its author's latest one (highest seq), like
//! `profile_grids`.

use hop_proto::profile_ext::ProfileLink;
use hop_proto::{Content, Identity, Message, PublicKey};
use rusqlite::{Connection, OptionalExtension, params};

use crate::{Ingested, Result, Store};

/// Indexes a profile record; anything else is ignored.
pub(crate) fn index(
    tx: &Connection,
    _me: &Identity,
    _my_pk: PublicKey,
    msg: &Message,
    out: &mut Ingested,
) -> Result<()> {
    let a = &msg.author.0[..];
    let seq = msg.seq as i64;
    if let Content::ProfileLinks { links } = &msg.content {
        let blob = postcard::to_allocvec(links).map_err(|e| crate::sql_err(&e.to_string()))?;
        tx.execute(
            "INSERT INTO profile_links (feed, seq, links) VALUES (?1, ?2, ?3)
             ON CONFLICT(feed) DO UPDATE SET seq = excluded.seq, links = excluded.links
             WHERE excluded.seq > profile_links.seq",
            params![a, seq, blob],
        )?;
        out.profile_changed = true;
    }
    Ok(())
}

/// Forgets everything indexed from `feed` (see `Store::prune_feed`).
pub(crate) fn prune(tx: &Connection, feed: &[u8]) -> Result<()> {
    tx.execute("DELETE FROM profile_links WHERE feed = ?1", [feed])?;
    Ok(())
}

impl Store {
    /// `feed`'s latest link list (empty if they never published one, or
    /// cleared it).
    pub fn profile_links(&self, feed: &PublicKey) -> Result<Vec<ProfileLink>> {
        let blob: Option<Vec<u8>> = self
            .conn
            .query_row(
                "SELECT links FROM profile_links WHERE feed = ?1",
                [&feed.0[..]],
                |r| r.get(0),
            )
            .optional()?;
        // Written by `index` from a validated message; a blob that does not
        // decode (a damaged database) reads as no links rather than an error.
        Ok(blob
            .and_then(|b| postcard::from_bytes::<Vec<ProfileLink>>(&b).ok())
            .unwrap_or_default())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use hop_proto::Hash;

    /// A detached author that builds a valid chain outside any store.
    pub(crate) struct Author {
        id: Identity,
        seq: u64,
        prev: Option<Hash>,
    }

    impl Author {
        pub(crate) fn new() -> Self {
            Author {
                id: Identity::generate(),
                seq: 0,
                prev: None,
            }
        }
        pub(crate) fn pk(&self) -> PublicKey {
            self.id.public()
        }
        pub(crate) fn next(&mut self, c: Content) -> Message {
            self.seq += 1;
            let m =
                Message::create(&self.id, self.seq, self.prev, 1_000 + self.seq as i64, c).unwrap();
            self.prev = Some(m.id);
            m
        }
    }

    fn link(u: &str) -> ProfileLink {
        ProfileLink {
            url: u.into(),
            title: String::new(),
        }
    }

    #[test]
    fn the_latest_link_list_wins_and_clearing_it_works() {
        let me = Identity::generate();
        let mut s = Store::open_in_memory(me).unwrap();
        let mut a = Author::new();
        assert!(s.profile_links(&a.pk()).unwrap().is_empty());
        let first = a.next(Content::ProfileLinks {
            links: vec![link("https://github.com/a")],
        });
        let second = a.next(Content::ProfileLinks {
            links: vec![link("https://a.example"), link("mailto:a@example.com")],
        });
        s.ingest(&first.raw).unwrap();
        assert_eq!(s.profile_links(&a.pk()).unwrap().len(), 1);
        s.ingest(&second.raw).unwrap();
        let got = s.profile_links(&a.pk()).unwrap();
        assert_eq!(got.len(), 2, "{got:?}");
        let clear = a.next(Content::ProfileLinks { links: vec![] });
        s.ingest(&clear.raw).unwrap();
        assert!(s.profile_links(&a.pk()).unwrap().is_empty());
    }

    #[test]
    fn a_profile_without_links_has_none_and_pruning_forgets_them() {
        let me = Identity::generate();
        let mut s = Store::open_in_memory(me).unwrap();
        let mut a = Author::new();
        // An old-style profile message carries no links.
        s.ingest(
            &a.next(Content::Profile {
                display_name: Some("A".into()),
                bio: None,
                is_pub: false,
                avatar: None,
            })
            .raw,
        )
        .unwrap();
        assert!(s.profile_links(&a.pk()).unwrap().is_empty());
        s.ingest(
            &a.next(Content::ProfileLinks {
                links: vec![link("https://a.example")],
            })
            .raw,
        )
        .unwrap();
        assert_eq!(s.profile_links(&a.pk()).unwrap().len(), 1);
        s.prune_feed(&a.pk()).unwrap();
        assert!(s.profile_links(&a.pk()).unwrap().is_empty());
    }
}
