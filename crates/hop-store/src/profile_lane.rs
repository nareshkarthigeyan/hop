//! profile: the profile records (extension variants 50 to 59): link lists
//! (#106), friend keys and birthdays (#101).
//!
//! Each record kind keeps its author's latest one (highest seq), like
//! `profile_grids`. Friend keys: grants sealed for me add the author's epoch
//! keys to `friend_keys`; my own grants also say who holds each of my epochs
//! (`friend_key_grants`). Order does not matter: a birthday whose key has not
//! arrived waits sealed in `birthdays` and opens when a grant brings the key.

use std::collections::HashSet;

use hop_proto::friend_keys::{self, Birthday};
use hop_proto::profile_ext::ProfileLink;
use hop_proto::{Content, Identity, Message, PublicKey};
use rusqlite::{Connection, OptionalExtension, params};

use crate::{Ingested, Result, Store, col_pk};

/// Indexes a profile record; anything else is ignored.
pub(crate) fn index(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    msg: &Message,
    out: &mut Ingested,
) -> Result<()> {
    let author = msg.author;
    let a = &author.0[..];
    let seq = msg.seq as i64;
    match &msg.content {
        Content::ProfileLinks { links } => {
            let blob = postcard::to_allocvec(links).map_err(|e| crate::sql_err(&e.to_string()))?;
            tx.execute(
                "INSERT INTO profile_links (feed, seq, links) VALUES (?1, ?2, ?3)
                 ON CONFLICT(feed) DO UPDATE SET seq = excluded.seq, links = excluded.links
                 WHERE excluded.seq > profile_links.seq",
                params![a, seq, blob],
            )?;
            out.profile_changed = true;
        }
        Content::FriendKeys { envelope } => {
            let Some(grant) = friend_keys::open_grant(me, &author, envelope) else {
                return Ok(());
            };
            for k in &grant.keys {
                tx.execute(
                    "INSERT OR IGNORE INTO friend_keys (owner, epoch, key) VALUES (?1, ?2, ?3)",
                    params![a, k.epoch as i64, &k.key[..]],
                )?;
                if author == my_pk {
                    for r in grant.to.iter().chain(std::iter::once(&my_pk)) {
                        tx.execute(
                            "INSERT OR IGNORE INTO friend_key_grants (epoch, recipient)
                             VALUES (?1, ?2)",
                            params![k.epoch as i64, &r.0[..]],
                        )?;
                    }
                }
            }
            if open_birthday(tx, &author)? {
                out.profile_changed = true;
            }
        }
        Content::Birthday { epoch, sealed } => {
            let n = tx.execute(
                "INSERT INTO birthdays (feed, seq, epoch, sealed, day, month, opened)
                 VALUES (?1, ?2, ?3, ?4, NULL, NULL, 0)
                 ON CONFLICT(feed) DO UPDATE SET seq = excluded.seq, epoch = excluded.epoch,
                    sealed = excluded.sealed, day = NULL, month = NULL, opened = 0
                 WHERE excluded.seq > birthdays.seq",
                params![a, seq, *epoch as i64, sealed],
            )?;
            if n > 0 {
                open_birthday(tx, &author)?;
                out.profile_changed = true;
            }
        }
        _ => {}
    }
    Ok(())
}

fn epoch_key(tx: &Connection, owner: &PublicKey, epoch: u32) -> Result<Option<[u8; 32]>> {
    let k: Option<Vec<u8>> = tx
        .query_row(
            "SELECT key FROM friend_keys WHERE owner = ?1 AND epoch = ?2",
            params![&owner.0[..], epoch as i64],
            |r| r.get(0),
        )
        .optional()?;
    Ok(k.and_then(|k| k.try_into().ok()))
}

/// Opens `owner`'s latest birthday record if it is still sealed and its key is
/// here. True if it opened.
fn open_birthday(tx: &Connection, owner: &PublicKey) -> Result<bool> {
    let row: Option<(i64, Vec<u8>)> = tx
        .query_row(
            "SELECT epoch, sealed FROM birthdays WHERE feed = ?1 AND opened = 0",
            [&owner.0[..]],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()?;
    let Some((epoch, sealed)) = row else {
        return Ok(false);
    };
    let epoch = epoch as u32;
    let Some(key) = epoch_key(tx, owner, epoch)? else {
        return Ok(false);
    };
    let Some(plain) = friend_keys::open_birthday(owner, epoch, &key, &sealed) else {
        return Ok(false);
    };
    let (day, month) = match plain.date {
        Some(d) => (Some(d.day as i64), Some(d.month as i64)),
        None => (None, None),
    };
    tx.execute(
        "UPDATE birthdays SET day = ?2, month = ?3, opened = 1 WHERE feed = ?1",
        params![&owner.0[..], day, month],
    )?;
    Ok(true)
}

/// Forgets everything indexed from `feed` (see `Store::prune_feed`).
pub(crate) fn prune(tx: &Connection, feed: &[u8]) -> Result<()> {
    tx.execute("DELETE FROM profile_links WHERE feed = ?1", [feed])?;
    tx.execute("DELETE FROM friend_keys WHERE owner = ?1", [feed])?;
    tx.execute("DELETE FROM birthdays WHERE feed = ?1", [feed])?;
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

    /// My friend-key epochs and their keys, oldest first.
    pub fn my_friend_epochs(&self) -> Result<Vec<(u32, [u8; 32])>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT epoch, key FROM friend_keys WHERE owner = ?1 ORDER BY epoch")?;
        let rows = st.query_map([&self.my_pk.0[..]], |r| {
            let k: Vec<u8> = r.get(1)?;
            Ok((
                r.get::<_, i64>(0)? as u32,
                k.try_into().map_err(|_| crate::bad_blob("key"))?,
            ))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Everyone my grants gave epoch `epoch` to (me included).
    pub fn friend_key_holders(&self, epoch: u32) -> Result<HashSet<PublicKey>> {
        let mut st = self
            .conn
            .prepare_cached("SELECT recipient FROM friend_key_grants WHERE epoch = ?1")?;
        let rows = st.query_map([epoch as i64], |r| col_pk(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// `feed`'s birthday, if they share it and this phone can open it.
    pub fn birthday(&self, feed: &PublicKey) -> Result<Option<Birthday>> {
        let row: Option<(Option<i64>, Option<i64>)> = self
            .conn
            .query_row(
                "SELECT day, month FROM birthdays WHERE feed = ?1 AND opened = 1",
                [&feed.0[..]],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        Ok(match row {
            Some((Some(day), Some(month))) => Some(Birthday {
                day: day as u8,
                month: month as u8,
            }),
            _ => None,
        })
    }

    /// Every birthday this phone can open, mine included.
    pub fn birthdays(&self) -> Result<Vec<(PublicKey, Birthday)>> {
        let mut st = self.conn.prepare_cached(
            "SELECT feed, day, month FROM birthdays
             WHERE opened = 1 AND day IS NOT NULL AND month IS NOT NULL",
        )?;
        let rows = st.query_map([], |r| {
            Ok((
                col_pk(r, 0)?,
                Birthday {
                    day: r.get::<_, i64>(1)? as u8,
                    month: r.get::<_, i64>(2)? as u8,
                },
            ))
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    /// Whether I have published a birthday record (shared or cleared).
    pub fn my_birthday_published(&self) -> Result<bool> {
        Ok(self
            .conn
            .query_row(
                "SELECT 1 FROM birthdays WHERE feed = ?1",
                [&self.my_pk.0[..]],
                |_| Ok(()),
            )
            .optional()?
            .is_some())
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

    fn grant(a: &Author, to: &[PublicKey], epoch: u32, key: [u8; 32]) -> Content {
        let g = friend_keys::FriendKeyGrant {
            from: a.pk(),
            to: to.to_vec(),
            keys: vec![friend_keys::EpochKey { epoch, key }],
        };
        Content::FriendKeys {
            envelope: friend_keys::seal_grant(&a.id, &g).unwrap(),
        }
    }

    fn bday(a: &Author, epoch: u32, key: [u8; 32], date: Option<(u8, u8)>) -> Content {
        let plain = friend_keys::BirthdayPlain {
            date: date.map(|(day, month)| Birthday { day, month }),
        };
        Content::Birthday {
            epoch,
            sealed: friend_keys::seal_birthday(&a.pk(), epoch, &key, &plain).unwrap(),
        }
    }

    #[test]
    fn a_birthday_opens_only_with_a_key_granted_to_me_in_any_order() {
        let me = Identity::generate();
        let my_pk = me.public();
        let mut s = Store::open_in_memory(me).unwrap();
        let mut maya = Author::new();
        let k1 = friend_keys::new_epoch_key();
        // The birthday arrives before the key: it waits, sealed.
        let b = maya.next(bday(&maya, 1, k1, Some((14, 3))));
        let g = maya.next(grant(&maya, &[my_pk], 1, k1));
        s.ingest(&b.raw).unwrap();
        assert_eq!(s.birthday(&maya.pk()).unwrap(), None);
        let out = s.ingest(&g.raw).unwrap();
        assert!(out.profile_changed);
        assert_eq!(
            s.birthday(&maya.pk()).unwrap(),
            Some(Birthday { day: 14, month: 3 })
        );
        assert_eq!(s.birthdays().unwrap().len(), 1);

        // A new epoch granted to someone else only: the next birthday stays
        // sealed here, and the old date is not shown in its place.
        let k2 = friend_keys::new_epoch_key();
        let other = Identity::generate().public();
        s.ingest(&maya.next(grant(&maya, &[other], 2, k2)).raw)
            .unwrap();
        s.ingest(&maya.next(bday(&maya, 2, k2, Some((15, 3)))).raw)
            .unwrap();
        assert_eq!(s.birthday(&maya.pk()).unwrap(), None);
        assert!(s.birthdays().unwrap().is_empty());
    }

    #[test]
    fn the_latest_birthday_wins_and_clearing_hides_it() {
        let me = Identity::generate();
        let my_pk = me.public();
        let mut s = Store::open_in_memory(me).unwrap();
        let mut maya = Author::new();
        let k = friend_keys::new_epoch_key();
        let g = maya.next(grant(&maya, &[my_pk], 1, k));
        let first = maya.next(bday(&maya, 1, k, Some((1, 1))));
        let second = maya.next(bday(&maya, 1, k, Some((29, 2))));
        let cleared = maya.next(bday(&maya, 1, k, None));
        for m in [&g, &first, &second] {
            s.ingest(&m.raw).unwrap();
        }
        assert_eq!(
            s.birthday(&maya.pk()).unwrap(),
            Some(Birthday { day: 29, month: 2 })
        );
        s.ingest(&cleared.raw).unwrap();
        assert_eq!(s.birthday(&maya.pk()).unwrap(), None);
        assert!(s.birthdays().unwrap().is_empty());
        s.prune_feed(&maya.pk()).unwrap();
        assert!(s.my_friend_epochs().unwrap().is_empty());
    }

    #[test]
    fn my_own_grants_record_who_holds_each_epoch() {
        let me = Identity::generate();
        let mut author = Author {
            id: me.clone(),
            seq: 0,
            prev: None,
        };
        let mut s = Store::open_in_memory(me).unwrap();
        let (b, c) = (Identity::generate().public(), Identity::generate().public());
        let k = friend_keys::new_epoch_key();
        let g = author.next(grant(&author, &[b, c], 1, k));
        s.ingest(&g.raw).unwrap();
        assert_eq!(s.my_friend_epochs().unwrap(), vec![(1, k)]);
        let holders = s.friend_key_holders(1).unwrap();
        assert!(holders.contains(&b) && holders.contains(&c) && holders.contains(&author.pk()));
        assert!(!s.my_birthday_published().unwrap());
        s.ingest(&author.next(bday(&author, 1, k, Some((3, 4)))).raw)
            .unwrap();
        assert!(s.my_birthday_published().unwrap());
        assert_eq!(
            s.birthday(&author.pk()).unwrap(),
            Some(Birthday { day: 3, month: 4 })
        );
    }

    #[test]
    fn someone_elses_grant_never_gives_me_keys() {
        let me = Identity::generate();
        let mut s = Store::open_in_memory(me).unwrap();
        let mut maya = Author::new();
        let k = friend_keys::new_epoch_key();
        let them = Identity::generate().public();
        s.ingest(&maya.next(grant(&maya, &[them], 1, k)).raw)
            .unwrap();
        s.ingest(&maya.next(bday(&maya, 1, k, Some((5, 6)))).raw)
            .unwrap();
        assert_eq!(s.birthday(&maya.pk()).unwrap(), None);
        assert!(s.my_friend_epochs().unwrap().is_empty());
    }
}
