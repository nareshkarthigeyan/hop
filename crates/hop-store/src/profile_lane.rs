//! profile: the profile records (extension variants 50 to 59): link lists
//! (#106), friend keys and birthdays (#101).
//!
//! Each record kind keeps its author's latest one (highest seq), like
//! `profile_grids`. Friend keys: grants sealed for me add the author's epoch
//! keys to `friend_keys`; my own grants also say who holds each of my epochs
//! (`friend_key_grants`). Order does not matter: a birthday whose key has not
//! arrived waits sealed in `birthdays` and opens when a grant brings the key.
//!
//! Private profiles (#76): a private photo waits in `sealed_posts` until its
//! key is here, then is indexed as an ordinary photo post (`posts.private =
//! 1`, image keys in `post_images.key`). Its author's `Delete`, `Archive` and
//! `Album` messages for it, which found no post when they arrived, are
//! applied then.

use std::collections::HashSet;

use hop_proto::friend_keys::{self, Birthday};
use hop_proto::profile_ext::ProfileLink;
use hop_proto::{Content, ContentKind, Identity, Message, MsgId, PublicKey};
use rusqlite::{Connection, OptionalExtension, params};

use crate::{Ingested, Result, Store, col_pk};

/// Indexes a profile record; anything else is ignored.
pub(crate) fn index(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    msg: &Message,
    sort_ts: i64,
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
            for k in &grant.keys {
                open_waiting(tx, &author, k.epoch, out)?;
            }
        }
        Content::ProfilePrivacy { private } => {
            tx.execute(
                "INSERT INTO profile_privacy (feed, seq, private) VALUES (?1, ?2, ?3)
                 ON CONFLICT(feed) DO UPDATE SET seq = excluded.seq, private = excluded.private
                 WHERE excluded.seq > profile_privacy.seq",
                params![a, seq, *private as i64],
            )?;
            out.profile_changed = true;
        }
        Content::PublicGroup { group, link } => {
            tx.execute(
                "INSERT INTO public_groups (feed, grp, seq, ts, link) VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(feed, grp) DO UPDATE SET seq = excluded.seq, ts = excluded.ts,
                    link = excluded.link
                 WHERE excluded.seq > public_groups.seq",
                params![a, &group[..], seq, msg.ts, link],
            )?;
        }
        Content::PrivatePhoto { epoch, .. } => {
            tx.execute(
                "INSERT OR IGNORE INTO sealed_posts (id, author, epoch, opened)
                 VALUES (?1, ?2, ?3, 0)",
                params![&msg.id.0[..], a, *epoch as i64],
            )?;
            if let Some(key) = epoch_key(tx, &author, *epoch)? {
                open_post(tx, msg, &key, sort_ts, out)?;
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

/// multi-device (#126): epoch keys of `owner` that my main device passed on (a linked device
/// can't open grants sealed to the account). Opens what was waiting for them.
pub(crate) fn add_epoch_keys(
    tx: &Connection,
    owner: &PublicKey,
    keys: &[hop_proto::friend_keys::EpochKey],
    out: &mut Ingested,
) -> Result<()> {
    for k in keys {
        tx.execute(
            "INSERT OR IGNORE INTO friend_keys (owner, epoch, key) VALUES (?1, ?2, ?3)",
            params![&owner.0[..], k.epoch as i64, &k.key[..]],
        )?;
    }
    if open_birthday(tx, owner)? {
        out.profile_changed = true;
    }
    for k in keys {
        open_waiting(tx, owner, k.epoch, out)?;
    }
    Ok(())
}

/// Opens `owner`'s private photos of `epoch` that were waiting for its key.
fn open_waiting(tx: &Connection, owner: &PublicKey, epoch: u32, out: &mut Ingested) -> Result<()> {
    let Some(key) = epoch_key(tx, owner, epoch)? else {
        return Ok(());
    };
    let rows: Vec<(Vec<u8>, i64)> = {
        let mut st = tx.prepare_cached(
            "SELECT m.raw, m.received_at FROM sealed_posts s JOIN messages m ON m.id = s.id
             WHERE s.author = ?1 AND s.epoch = ?2 AND s.opened = 0 ORDER BY m.seq",
        )?;
        st.query_map(params![&owner.0[..], epoch as i64], |r| {
            Ok((r.get(0)?, r.get(1)?))
        })?
        .collect::<rusqlite::Result<_>>()?
    };
    for (raw, received_at) in rows {
        let Ok(msg) = Message::decode(&raw) else {
            continue;
        };
        if open_post(tx, &msg, &key, msg.ts.min(received_at), out)? {
            reapply_annotations(tx, &msg)?;
        }
    }
    Ok(())
}

/// Opens one private photo and indexes it as a photo post. True if it
/// opened; one that does not open with the key stays sealed.
fn open_post(
    tx: &Connection,
    msg: &Message,
    key: &[u8; 32],
    sort_ts: i64,
    out: &mut Ingested,
) -> Result<bool> {
    let Content::PrivatePhoto { epoch, sealed } = &msg.content else {
        return Ok(false);
    };
    let Some(plain) = friend_keys::open_photo(&msg.author, *epoch, key, sealed) else {
        return Ok(false);
    };
    let id = &msg.id.0[..];
    for (i, img) in plain.images.iter().enumerate() {
        tx.execute(
            "INSERT OR IGNORE INTO post_images
                (post, idx, hash, size, width, height, mime, preview, key)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
            params![
                id,
                i as i64,
                &img.hash[..],
                img.size as i64,
                img.width as i64,
                img.height as i64,
                img.mime as i64,
                &img.preview,
                &img.key[..]
            ],
        )?;
        out.images.push((img.hash, img.size));
    }
    tx.execute(
        "INSERT OR IGNORE INTO posts
            (id, author, seq, ts, sort_ts, text, deleted, photo, quiet, private)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, 0, 1, ?7, 1)",
        params![
            id,
            &msg.author.0[..],
            msg.seq as i64,
            msg.ts,
            sort_ts,
            plain.text,
            plain.quiet as i64
        ],
    )?;
    tx.execute("UPDATE sealed_posts SET opened = 1 WHERE id = ?1", [id])?;
    Ok(true)
}

/// The author's `Delete`, `Archive` and `Album` messages for a photo opened
/// late: they arrived when there was no post to apply to.
fn reapply_annotations(tx: &Connection, post: &Message) -> Result<()> {
    let rows: Vec<Vec<u8>> = {
        let mut st = tx.prepare_cached(
            "SELECT raw FROM messages WHERE author = ?1 AND seq > ?2
             AND kind IN (?3, ?4, ?5) ORDER BY seq",
        )?;
        st.query_map(
            params![
                &post.author.0[..],
                post.seq as i64,
                ContentKind::Delete as u8 as i64,
                ContentKind::Archive as u8 as i64,
                ContentKind::PhotoAlbum as u8 as i64
            ],
            |r| r.get(0),
        )?
        .collect::<rusqlite::Result<_>>()?
    };
    let id = &post.id.0[..];
    let a = &post.author.0[..];
    for raw in rows {
        let Ok(m) = Message::decode(&raw) else {
            continue;
        };
        let seq = m.seq as i64;
        match m.content {
            Content::Delete { target } if target == post.id => {
                tx.execute(
                    "UPDATE posts SET deleted = 1, text = NULL WHERE id = ?1 AND author = ?2",
                    params![id, a],
                )?;
            }
            Content::Archive { post: p, archived } if p == post.id => {
                tx.execute(
                    "UPDATE posts SET archived = ?1, archive_seq = ?2
                     WHERE id = ?3 AND author = ?4 AND archive_seq < ?2",
                    params![archived as i64, seq, id, a],
                )?;
            }
            Content::PhotoAlbum { post: p, album } if p == post.id => {
                tx.execute(
                    "UPDATE posts SET album = ?1, album_seq = ?2
                     WHERE id = ?3 AND author = ?4 AND album_seq < ?2",
                    params![album, seq, id, a],
                )?;
            }
            _ => {}
        }
    }
    Ok(())
}

/// Forgets everything indexed from `feed` (see `Store::prune_feed`).
pub(crate) fn prune(tx: &Connection, feed: &[u8]) -> Result<()> {
    tx.execute("DELETE FROM profile_links WHERE feed = ?1", [feed])?;
    tx.execute("DELETE FROM profile_privacy WHERE feed = ?1", [feed])?;
    tx.execute("DELETE FROM public_groups WHERE feed = ?1", [feed])?;
    tx.execute("DELETE FROM sealed_posts WHERE author = ?1", [feed])?;
    tx.execute("DELETE FROM friend_keys WHERE owner = ?1", [feed])?;
    tx.execute("DELETE FROM birthdays WHERE feed = ?1", [feed])?;
    Ok(())
}

/// A group someone around me lists (#97): the newest listing of it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PublicGroupRow {
    pub group: [u8; 16],
    /// Who listed it (an admin when they did).
    pub by: PublicKey,
    pub ts: i64,
    /// The signed invite link.
    pub link: Vec<u8>,
}

impl Store {
    /// Groups listed by the people whose feeds I hold (friends and friends
    /// of friends), newest first. Per group only the newest listing counts,
    /// whoever made it: when that one took the group off the list, it's
    /// off.
    pub fn public_groups(&self, limit: u32) -> Result<Vec<PublicGroupRow>> {
        let mut st = self.conn.prepare_cached(
            "SELECT grp, feed, ts, link FROM public_groups p
             WHERE NOT EXISTS (SELECT 1 FROM public_groups q WHERE q.grp = p.grp
                 AND (q.ts > p.ts OR (q.ts = p.ts AND q.feed > p.feed)))
               AND link IS NOT NULL
             ORDER BY ts DESC LIMIT ?1",
        )?;
        let rows = st.query_map([limit.min(200)], |r| {
            let g: Vec<u8> = r.get(0)?;
            let f: Vec<u8> = r.get(1)?;
            Ok((g, f, r.get::<_, i64>(2)?, r.get::<_, Vec<u8>>(3)?))
        })?;
        let mut out = Vec::new();
        for row in rows {
            let (g, f, ts, link) = row?;
            let (Ok(group), Ok(by)) = (
                <[u8; 16]>::try_from(g.as_slice()),
                <[u8; 32]>::try_from(f.as_slice()),
            ) else {
                continue;
            };
            out.push(PublicGroupRow {
                group,
                by: PublicKey(by),
                ts,
                link,
            });
        }
        Ok(out)
    }

    /// My own latest listing of `group`: whether I list it now.
    pub fn my_public_group_listed(&self, me: &PublicKey, group: &[u8; 16]) -> Result<bool> {
        Ok(self
            .conn
            .query_row(
                "SELECT link IS NOT NULL FROM public_groups WHERE feed = ?1 AND grp = ?2",
                params![&me.0[..], &group[..]],
                |r| r.get::<_, bool>(0),
            )
            .optional()?
            .unwrap_or(false))
    }

    /// Whether `feed`'s profile is private (#76; none: public).
    pub fn profile_private(&self, feed: &PublicKey) -> Result<bool> {
        Ok(self
            .conn
            .query_row(
                "SELECT private FROM profile_privacy WHERE feed = ?1",
                [&feed.0[..]],
                |r| r.get::<_, i64>(0),
            )
            .optional()?
            .unwrap_or(0)
            != 0)
    }

    /// The key of encrypted post image `hash` (a private photo's), if any.
    pub fn image_key(&self, hash: &[u8; 32]) -> Result<Option<[u8; 32]>> {
        let k: Option<Option<Vec<u8>>> = self
            .conn
            .query_row(
                "SELECT key FROM post_images WHERE hash = ?1 AND key IS NOT NULL LIMIT 1",
                [&hash[..]],
                |r| r.get(0),
            )
            .optional()?;
        Ok(k.flatten().and_then(|k| k.try_into().ok()))
    }

    /// Whether post `id` is a private photo (sealed to its author's friends).
    pub fn post_is_private(&self, id: &MsgId) -> Result<bool> {
        Ok(self
            .conn
            .query_row(
                "SELECT private FROM posts WHERE id = ?1",
                [&id.0[..]],
                |r| r.get::<_, i64>(0),
            )
            .optional()?
            .unwrap_or(0)
            != 0)
    }

    /// `feed`'s private photos held here that this phone can't open (no key
    /// for their epoch: I'm not their friend, or not yet).
    pub fn sealed_photo_count(&self, feed: &PublicKey) -> Result<u32> {
        Ok(self.conn.query_row(
            "SELECT COUNT(*) FROM sealed_posts WHERE author = ?1 AND opened = 0",
            [&feed.0[..]],
            |r| r.get::<_, i64>(0),
        )? as u32)
    }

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

    fn photo(a: &Author, epoch: u32, key: [u8; 32], text: &str) -> Content {
        let plain = friend_keys::PrivatePhotoPlain {
            text: text.into(),
            images: vec![hop_proto::chat::ChatMedia {
                kind: hop_proto::chat::MEDIA_IMAGE,
                hash: [9; 32],
                size: 40_000,
                key: [8; 32],
                mime: 0,
                width: 800,
                height: 600,
                duration_ms: 0,
                preview: vec![1, 2, 3],
            }],
            quiet: false,
        };
        Content::PrivatePhoto {
            epoch,
            sealed: friend_keys::seal_photo(&a.pk(), epoch, &key, &plain).unwrap(),
        }
    }

    fn post_row(s: &Store, id: &MsgId) -> Option<(String, bool, bool, bool)> {
        s.conn
            .query_row(
                "SELECT COALESCE(text, ''), deleted, photo, private FROM posts WHERE id = ?1",
                [&id.0[..]],
                |r| {
                    Ok((
                        r.get(0)?,
                        r.get::<_, i64>(1)? != 0,
                        r.get::<_, i64>(2)? != 0,
                        r.get::<_, i64>(3)? != 0,
                    ))
                },
            )
            .optional()
            .unwrap()
    }

    #[test]
    fn a_private_photo_opens_for_friends_only_and_late_keys_catch_up() {
        let me = Identity::generate();
        let my_pk = me.public();
        let mut s = Store::open_in_memory(me).unwrap();
        let mut maya = Author::new();
        let k1 = friend_keys::new_epoch_key();
        // Two photos before I hold the key; the second is deleted before the
        // key reaches me. Neither shows while sealed.
        let p1 = maya.next(photo(&maya, 1, k1, "lake"));
        let p2 = maya.next(photo(&maya, 1, k1, "oops"));
        let del = maya.next(Content::Delete { target: p2.id });
        for m in [&p1, &p2, &del] {
            s.ingest(&m.raw).unwrap();
        }
        assert_eq!(post_row(&s, &p1.id), None);
        assert_eq!(s.sealed_photo_count(&maya.pk()).unwrap(), 2);
        assert_eq!(s.image_key(&[9; 32]).unwrap(), None);
        // Maya grants me the key (I became her friend): both open, the
        // deleted one stays deleted.
        let out = s
            .ingest(&maya.next(grant(&maya, &[my_pk], 1, k1)).raw)
            .unwrap();
        assert!(out.images.iter().any(|(h, _)| *h == [9; 32]));
        assert_eq!(
            post_row(&s, &p1.id),
            Some(("lake".into(), false, true, true))
        );
        assert!(
            post_row(&s, &p2.id).unwrap().1,
            "the delete applies once it opens"
        );
        assert!(s.post_is_private(&p1.id).unwrap());
        assert_eq!(s.image_key(&[9; 32]).unwrap(), Some([8; 32]));
        assert_eq!(s.sealed_photo_count(&maya.pk()).unwrap(), 0);
        // A photo under an epoch I was never given stays sealed.
        let k2 = friend_keys::new_epoch_key();
        let other = Identity::generate().public();
        s.ingest(&maya.next(grant(&maya, &[other], 2, k2)).raw)
            .unwrap();
        let p3 = maya.next(photo(&maya, 2, k2, "after"));
        s.ingest(&p3.raw).unwrap();
        assert_eq!(post_row(&s, &p3.id), None);
        assert_eq!(s.sealed_photo_count(&maya.pk()).unwrap(), 1);
    }

    #[test]
    fn privacy_setting_latest_wins_and_pruning_forgets_it() {
        let me = Identity::generate();
        let mut s = Store::open_in_memory(me).unwrap();
        let mut maya = Author::new();
        assert!(!s.profile_private(&maya.pk()).unwrap());
        let on = maya.next(Content::ProfilePrivacy { private: true });
        let off = maya.next(Content::ProfilePrivacy { private: false });
        s.ingest(&on.raw).unwrap();
        assert!(s.profile_private(&maya.pk()).unwrap());
        s.ingest(&off.raw).unwrap();
        assert!(!s.profile_private(&maya.pk()).unwrap());
        s.ingest(&maya.next(Content::ProfilePrivacy { private: true }).raw)
            .unwrap();
        let k = friend_keys::new_epoch_key();
        s.ingest(&maya.next(photo(&maya, 1, k, "x")).raw).unwrap();
        s.prune_feed(&maya.pk()).unwrap();
        assert!(!s.profile_private(&maya.pk()).unwrap());
        assert_eq!(s.sealed_photo_count(&maya.pk()).unwrap(), 0);
    }
}
