//! Chain validation and indexing of a single message. Runs inside a transaction.

use hop_proto::{
    AvatarField, Content, Hash, Identity, Message, MsgId, PublicKey, dm, group, names, now_ms,
};
use rusqlite::{Connection, OptionalExtension, params};

use crate::{Ingested, NotifKind, Reject, Result, StoreError, col_hash, col_pk};

pub(crate) fn head_tx(
    conn: &Connection,
    feed: &PublicKey,
) -> Result<Option<(u64, Hash, Option<u64>)>> {
    Ok(conn
        .query_row(
            "SELECT head_seq, head_id, forked_at FROM feeds WHERE feed = ?1",
            [&feed.0[..]],
            |r| {
                Ok((
                    r.get::<_, i64>(0)? as u64,
                    col_hash(r, 1)?,
                    r.get::<_, Option<i64>>(2)?.map(|v| v as u64),
                ))
            },
        )
        .optional()?)
}

/// An outcome with nothing happened yet.
pub(crate) fn blank(
    author: PublicKey,
    seq: u64,
    id: MsgId,
    kind: hop_proto::ContentKind,
) -> Ingested {
    Ingested {
        author,
        seq,
        id,
        kind,
        new: false,
        graph_changed: false,
        notified: false,
        dm_with: None,
        images: Vec::new(),
        profile_changed: false,
        group: None,
        group_joined: false,
        join_request: false,
        chat_media: Vec::new(),
        nudged: None,
        jam_invite: false,
        chat_apps: Vec::new(),
        devices_changed: None,
        sync_items: false,
    }
}

/// A private or group message opened for my account: with my own key (account key, or a
/// linked device's key on a slot sealed to it), or from the plaintext my main device
/// forwarded (multi-device, #126).
pub(crate) enum Private {
    Dm(dm::Opened),
    Group(group::OpenedGroup),
}

pub(crate) fn open_private(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    msg: &Message,
) -> Result<Option<Private>> {
    let author = msg.author;
    Ok(match &msg.content {
        Content::Dm { envelope } => match dm::open_any_as(me, &my_pk, &author, envelope) {
            Some(o) => Some(Private::Dm(o)),
            None => crate::devices::proxy_plain(tx, msg)?
                .and_then(|(v, p)| dm::open_plain(&my_pk, &author, v, &p))
                .map(Private::Dm),
        },
        Content::GroupMsg { envelope } => match group::open_any(me, &author, envelope) {
            Some(o) => Some(Private::Group(o)),
            None => crate::devices::proxy_plain(tx, msg)?
                .and_then(|(v, p)| group::open_plain(&author, v, &p))
                .map(Private::Group),
        },
        _ => None,
    })
}

pub(crate) fn record_fork(conn: &Connection, msg: &Message) -> Result<()> {
    let existing = existing_id_at(conn, &msg.author.0, msg.seq)?;
    conn.execute(
        "INSERT OR IGNORE INTO forks (author, seq, existing_id, conflicting, detected_at)
         VALUES (?1, ?2, ?3, ?4, ?5)",
        params![
            &msg.author.0[..],
            msg.seq as i64,
            existing.unwrap_or_default(),
            &msg.raw,
            now_ms()
        ],
    )?;
    conn.execute(
        "UPDATE feeds SET forked_at = MIN(COALESCE(forked_at, ?2), ?2) WHERE feed = ?1",
        params![&msg.author.0[..], msg.seq as i64],
    )?;
    tracing::warn!(author = ?msg.author, seq = msg.seq, "fork detected; feed frozen");
    Ok(())
}

pub(crate) fn add_notif(
    conn: &Connection,
    kind: NotifKind,
    actor: &PublicKey,
    post: Option<&MsgId>,
    ts: i64,
) -> Result<bool> {
    let post: &[u8] = post.map(|p| &p.0[..]).unwrap_or(&[]);
    Ok(conn.execute(
        "INSERT OR IGNORE INTO notifications (kind, actor, post, ts, read)
         VALUES (?1, ?2, ?3, ?4, 0)",
        params![kind as u8 as i64, &actor.0[..], post, ts],
    )? > 0)
}

pub(crate) fn post_author(conn: &Connection, id: &MsgId) -> Result<Option<PublicKey>> {
    Ok(conn
        .query_row("SELECT author FROM posts WHERE id = ?1", [&id.0[..]], |r| {
            col_pk(r, 0)
        })
        .optional()?)
}

fn existing_id_at(conn: &Connection, author: &[u8], seq: u64) -> Result<Option<Vec<u8>>> {
    Ok(conn
        .query_row(
            "SELECT id FROM messages WHERE author = ?1 AND seq = ?2",
            params![author, seq.min(i64::MAX as u64) as i64],
            |r| r.get(0),
        )
        .optional()?)
}

/// The other version of `author`'s message at `seq`, kept when the fork was found.
fn conflicting_at(conn: &Connection, author: &[u8], seq: u64) -> Result<Option<Message>> {
    let raw: Option<Vec<u8>> = conn
        .query_row(
            "SELECT conflicting FROM forks WHERE author = ?1 AND seq = ?2",
            params![author, seq as i64],
            |r| r.get(0),
        )
        .optional()?;
    Ok(raw.and_then(|r| Message::decode(&r).ok()))
}

fn opt_bytes(h: &Option<Hash>) -> Option<&[u8]> {
    h.as_ref().map(|h| &h.0[..])
}

/// Validates the chain position of `msg` and applies it.
pub(crate) fn apply(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    my_handle: &str,
    msg: &Message,
) -> Result<Ingested> {
    let author = msg.author;
    let a = &author.0[..];
    let mut out = blank(author, msg.seq, msg.id, msg.content.kind());
    if msg.seq > i64::MAX as u64 {
        return Err(StoreError::Invalid(hop_proto::ProtoError::Invalid(
            "seq out of range".into(),
        )));
    }

    let mut head = head_tx(tx, &author)?;
    if let Some((head_seq, head_id, Some(fork_seq))) = head {
        // Exact duplicates are still recognised.
        if existing_id_at(tx, a, msg.seq)?.as_deref() == Some(&msg.id.0[..]) {
            return Ok(out);
        }
        // Someone else's key ran on two installations. When the author goes on from one of the
        // two versions, that one is the feed: the next message after mine unfreezes it, and the
        // next after the other version swaps that one in. My own feed is fixed by refetching it.
        if author == my_pk || msg.seq != head_seq + 1 && msg.seq != fork_seq + 1 {
            return Err(StoreError::Rejected(Reject::Forked(fork_seq)));
        }
        if msg.seq == head_seq + 1 && msg.prev == Some(head_id) {
            tx.execute("DELETE FROM forks WHERE author = ?1", [a])?;
            tx.execute("UPDATE feeds SET forked_at = NULL WHERE feed = ?1", [a])?;
            tracing::info!(
                ?author,
                seq = fork_seq,
                "fork resolved: the author kept the version held here"
            );
        } else {
            let other = conflicting_at(tx, a, fork_seq)?;
            let Some(other) = other.filter(|o| msg.seq == fork_seq + 1 && msg.prev == Some(o.id))
            else {
                return Err(StoreError::Rejected(Reject::Forked(fork_seq)));
            };
            crate::truncate_feed(tx, &author, fork_seq)?;
            apply(tx, me, my_pk, my_handle, &other)?;
            tracing::info!(
                ?author,
                seq = fork_seq,
                "fork resolved: the author kept the other version"
            );
        }
        head = head_tx(tx, &author)?;
    }
    let (head_seq, head_id) = match head {
        Some((s, h, _)) => (s, Some(h)),
        None => (0, None),
    };
    if msg.seq <= head_seq {
        return match existing_id_at(tx, a, msg.seq)? {
            Some(e) if e == msg.id.0 => Ok(out),
            Some(_) => Err(StoreError::Rejected(Reject::ForkDetected(msg.seq))),
            None => Err(StoreError::Rejected(Reject::Gap {
                have: head_seq,
                got: msg.seq,
            })),
        };
    }
    if msg.seq != head_seq + 1 {
        return Err(StoreError::Rejected(Reject::Gap {
            have: head_seq,
            got: msg.seq,
        }));
    }
    if msg.prev != head_id {
        return Err(StoreError::Rejected(Reject::PrevMismatch));
    }

    let now = now_ms();
    // Future-dated messages cannot pin themselves to the top of timelines.
    let sort_ts = msg.ts.min(now);
    let seq = msg.seq as i64;
    tx.execute(
        "INSERT INTO messages (id, author, seq, ts, kind, raw, received_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
        params![
            &msg.id.0[..],
            a,
            seq,
            msg.ts,
            msg.content.kind() as u8 as i64,
            &msg.raw,
            now
        ],
    )?;
    if head.is_none() {
        tx.execute(
            "INSERT INTO feeds (feed, head_seq, head_id, forked_at, handle, gen_name)
             VALUES (?1, ?2, ?3, NULL, ?4, ?5)",
            params![
                a,
                seq,
                &msg.id.0[..],
                names::handle(&author),
                names::generated_name(&author)
            ],
        )?;
    } else {
        tx.execute(
            "UPDATE feeds SET head_seq = ?2, head_id = ?3 WHERE feed = ?1",
            params![a, seq, &msg.id.0[..]],
        )?;
    }
    out.new = true;
    index_content(tx, me, my_pk, my_handle, msg, sort_ts, &mut out)?;
    Ok(out)
}

/// Indexes the content of an appended message (also used to re-index
/// messages stored before this version understood their content).
pub(crate) fn index_content(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    my_handle: &str,
    msg: &Message,
    sort_ts: i64,
    out: &mut Ingested,
) -> Result<()> {
    let author = msg.author;
    let a = &author.0[..];
    let seq = msg.seq as i64;
    let from_other = author != my_pk;
    crate::karma::record(tx, msg)?; // karma: first follows, name, photo, invites

    match &msg.content {
        Content::Post {
            text,
            reply_to,
            root,
            quote,
            images,
        } => {
            for (i, img) in images.iter().enumerate() {
                tx.execute(
                    "INSERT OR IGNORE INTO post_images
                        (post, idx, hash, size, width, height, mime, preview)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                    params![
                        &msg.id.0[..],
                        i as i64,
                        &img.hash[..],
                        img.size as i64,
                        img.width as i64,
                        img.height as i64,
                        img.mime as i64,
                        &img.preview
                    ],
                )?;
                out.images.push((img.hash, img.size));
            }
            tx.execute(
                "INSERT OR IGNORE INTO posts
                    (id, author, seq, ts, sort_ts, text, reply_to, root, quote, deleted)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, 0)",
                params![
                    &msg.id.0[..],
                    a,
                    seq,
                    msg.ts,
                    sort_ts,
                    text,
                    opt_bytes(reply_to),
                    opt_bytes(root),
                    opt_bytes(quote)
                ],
            )?;
            if from_other {
                let mut replied = false;
                if let Some(r) = reply_to
                    && post_author(tx, r)? == Some(my_pk)
                {
                    out.notified |=
                        add_notif(tx, NotifKind::Reply, &author, Some(&msg.id), sort_ts)?;
                    replied = true;
                }
                if let Some(q) = quote
                    && post_author(tx, q)? == Some(my_pk)
                {
                    out.notified |=
                        add_notif(tx, NotifKind::Quote, &author, Some(&msg.id), sort_ts)?;
                }
                if !replied && mentions(text, my_handle) {
                    out.notified |=
                        add_notif(tx, NotifKind::Mention, &author, Some(&msg.id), sort_ts)?;
                }
            }
        }
        Content::Like { target } | Content::Unlike { target } => {
            let active = matches!(msg.content, Content::Like { .. });
            tx.execute(
                "INSERT INTO likes (author, target, seq, ts, active) VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(author, target) DO UPDATE SET seq = excluded.seq, ts = excluded.ts,
                    active = excluded.active WHERE excluded.seq > likes.seq",
                params![a, &target.0[..], seq, sort_ts, active as i64],
            )?;
            if active && from_other && post_author(tx, target)? == Some(my_pk) {
                out.notified |= add_notif(tx, NotifKind::Like, &author, Some(target), sort_ts)?;
            }
        }
        Content::Repost { target } => {
            tx.execute(
                "INSERT OR IGNORE INTO reposts (id, author, target, seq, sort_ts, active)
                 VALUES (?1, ?2, ?3, ?4, ?5, 1)",
                params![&msg.id.0[..], a, &target.0[..], seq, sort_ts],
            )?;
            if from_other && post_author(tx, target)? == Some(my_pk) {
                out.notified |= add_notif(tx, NotifKind::Repost, &author, Some(target), sort_ts)?;
            }
        }
        Content::Delete { target } => {
            // Only the author may delete their own post or repost.
            tx.execute(
                "UPDATE posts SET deleted = 1, text = NULL WHERE id = ?1 AND author = ?2",
                params![&target.0[..], a],
            )?;
            tx.execute(
                "UPDATE reposts SET active = 0 WHERE id = ?1 AND author = ?2",
                params![&target.0[..], a],
            )?;
        }
        Content::Follow { feed } | Content::Unfollow { feed } => {
            let state = matches!(msg.content, Content::Follow { .. });
            tx.execute(
                "INSERT INTO follows (author, feed, seq, state) VALUES (?1, ?2, ?3, ?4)
                 ON CONFLICT(author, feed) DO UPDATE SET seq = excluded.seq, state = excluded.state
                 WHERE excluded.seq > follows.seq",
                params![a, &feed.0[..], seq, state as i64],
            )?;
            out.graph_changed = true;
            if state && from_other && *feed == my_pk {
                out.notified |= add_notif(tx, NotifKind::Follow, &author, None, sort_ts)?;
            }
        }
        Content::Block { feed } | Content::Unblock { feed } => {
            let state = matches!(msg.content, Content::Block { .. });
            tx.execute(
                "INSERT INTO blocks (author, feed, seq, state) VALUES (?1, ?2, ?3, ?4)
                 ON CONFLICT(author, feed) DO UPDATE SET seq = excluded.seq, state = excluded.state
                 WHERE excluded.seq > blocks.seq",
                params![a, &feed.0[..], seq, state as i64],
            )?;
            out.graph_changed = !from_other;
        }
        Content::Profile {
            display_name,
            bio,
            is_pub,
            avatar,
        } => {
            let prev_pub: Option<i64> = tx
                .query_row("SELECT is_pub FROM profiles WHERE feed = ?1", [a], |r| {
                    r.get(0)
                })
                .optional()?;
            tx.execute(
                "INSERT INTO profiles (feed, seq, display_name, bio, is_pub)
                 VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(feed) DO UPDATE SET seq = excluded.seq,
                    display_name = excluded.display_name, bio = excluded.bio,
                    is_pub = excluded.is_pub WHERE excluded.seq > profiles.seq",
                params![a, seq, display_name, bio, *is_pub as i64],
            )?;
            match avatar {
                Some(AvatarField::Set(bytes)) => {
                    tx.execute(
                        "UPDATE profiles SET avatar = ?2, avatar_seq = ?3
                         WHERE feed = ?1 AND avatar_seq < ?3",
                        params![a, bytes, seq],
                    )?;
                }
                Some(AvatarField::Clear) => {
                    tx.execute(
                        "UPDATE profiles SET avatar = NULL, avatar_seq = ?2
                         WHERE feed = ?1 AND avatar_seq < ?2",
                        params![a, seq],
                    )?;
                }
                None => {}
            }
            out.profile_changed = true;
            out.graph_changed = prev_pub.unwrap_or(0) != *is_pub as i64;
        }
        Content::Dm { .. } | Content::GroupMsg { .. } => {
            index_private(tx, me, my_pk, msg, sort_ts, out)?;
        }
        Content::Invite { nonce } => {
            if !from_other {
                tx.execute(
                    "INSERT OR IGNORE INTO invites (nonce, created) VALUES (?1, ?2)",
                    params![&nonce[..], msg.ts],
                )?;
            }
        }
        // Read on demand (`Store::pub_directory`).
        Content::PubDirectory { .. } => {}
        // account: read by karma from `karma_firsts` (`karma::record`).
        Content::Joined { .. } => {}
        // profile: extension variants 50 to 59.
        Content::ProfileLinks { .. }
        | Content::FriendKeys { .. }
        | Content::Birthday { .. }
        | Content::ProfilePrivacy { .. }
        | Content::PrivatePhoto { .. }
        | Content::PublicGroup { .. } => {
            crate::profile_lane::index(tx, me, my_pk, msg, sort_ts, out)?
        }
        // jam: read on demand by kind and author (`Store::messages_of_kind`).
        Content::JamRelay { .. } | Content::JamLive { .. } | Content::SongOfDay { .. } => {}
        // devices (#126): read on demand by kind and author, like jam records.
        Content::Devices { list } => {
            crate::devices::index_list(tx, msg, list, out)?;
            if author == my_pk {
                crate::devices::process_sync(tx, me, my_pk, my_device(tx, me, my_pk)?, out)?;
            }
        }
        Content::DeviceSync { .. } => {
            let mine: Option<PublicKey> = tx
                .query_row(
                    "SELECT account FROM device_keys WHERE device = ?1",
                    [a],
                    |r| col_pk(r, 0),
                )
                .optional()?;
            if mine == Some(my_pk) {
                crate::devices::process_sync(tx, me, my_pk, my_device(tx, me, my_pk)?, out)?;
            }
        }
        // multi-device (#126): read on demand (`Store::messages_of_kind`).
        Content::Handover { .. } | Content::HandoverCancelled { .. } => {}
        // feed: 0.4 polls.
        Content::Poll { .. } | Content::PollVote { .. } => crate::polls::index(tx, msg)?,
        // feed: photo posts. Only the post's own author can mark it.
        Content::Photo { post, quiet } => {
            tx.execute(
                "UPDATE posts SET photo = 1, quiet = ?3 WHERE id = ?1 AND author = ?2",
                params![&post.0[..], a, *quiet as i64],
            )?;
        }
        // feed: photo albums. Only the post's own author can label it, and the
        // author's latest message (highest seq) decides.
        Content::PhotoAlbum { post, album } => {
            tx.execute(
                "UPDATE posts SET album = ?1, album_seq = ?2
                 WHERE id = ?3 AND author = ?4 AND album_seq < ?2",
                params![album, seq, &post.0[..], a],
            )?;
        }
        // feed: the album others see first. The author's latest one wins.
        Content::ProfileAlbum { album } => {
            tx.execute(
                "INSERT INTO default_albums (feed, seq, album) VALUES (?1, ?2, ?3)
                 ON CONFLICT(feed) DO UPDATE SET seq = excluded.seq, album = excluded.album
                 WHERE excluded.seq > default_albums.seq",
                params![a, seq, album],
            )?;
        }
        // feed: the media grid layout others see. The author's latest one wins.
        Content::ProfileGrid { style } => {
            tx.execute(
                "INSERT INTO profile_grids (feed, seq, style) VALUES (?1, ?2, ?3)
                 ON CONFLICT(feed) DO UPDATE SET seq = excluded.seq, style = excluded.style
                 WHERE excluded.seq > profile_grids.seq",
                params![a, seq, *style as i64],
            )?;
        }
        // feed: photo archive. Only the post's own author can hide it, and the
        // author's latest message (highest seq) decides.
        Content::Archive { post, archived } => {
            tx.execute(
                "UPDATE posts SET archived = ?1, archive_seq = ?2
                 WHERE id = ?3 AND author = ?4 AND archive_seq < ?2",
                params![*archived as i64, seq, &post.0[..], a],
            )?;
        }
    }
    Ok(())
}

/// Own device feed: a linked store opens with its device key, which is its device feed. A
/// main store's sync feed is set by the node (`Store::set_device_feed`); while unknown here,
/// own records are opened and applied like any other, which is harmless.
fn my_device(_tx: &Connection, me: &Identity, my_pk: PublicKey) -> Result<Option<PublicKey>> {
    let k = me.public();
    Ok((k != my_pk).then_some(k))
}

/// Indexes a private or group message readable by my account (multi-device: also when my
/// main device forwarded its plaintext). Idempotent.
pub(crate) fn index_private(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    msg: &Message,
    sort_ts: i64,
    out: &mut Ingested,
) -> Result<()> {
    let author = msg.author;
    let a = &author.0[..];
    let from_other = author != my_pk;
    let now = now_ms();
    match open_private(tx, me, my_pk, msg)? {
        Some(Private::Dm(dm::Opened::Chat(_)))
        | Some(Private::Group(group::OpenedGroup::Chat(_))) => {
            index_chat(tx, me, my_pk, msg, sort_ts, out)?;
        }
        Some(Private::Dm(dm::Opened::Text(opened))) => {
            let from_me = !from_other;
            let peer = if from_me { opened.to } else { opened.from };
            tx.execute(
                "INSERT OR IGNORE INTO dms (id, author, peer, from_me, text, ts, sort_ts, read)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                params![
                    &msg.id.0[..],
                    a,
                    &peer.0[..],
                    from_me as i64,
                    opened.text,
                    msg.ts,
                    sort_ts,
                    from_me as i64
                ],
            )?;
            out.dm_with = Some(peer);
            if from_other {
                out.graph_changed |= tx.execute(
                    "INSERT OR IGNORE INTO correspondents (feed, added) VALUES (?1, ?2)",
                    params![a, now],
                )? > 0;
            }
            crate::devices::reapply_read_mark(tx, &hop_proto::devices::Convo::Dm(peer))?;
        }
        Some(Private::Group(group::OpenedGroup::V1(plain))) => {
            crate::groups::record_event(tx, my_pk, msg, sort_ts, &plain, out)?;
            crate::devices::reapply_read_mark(
                tx,
                &hop_proto::devices::Convo::Group(plain.group_id),
            )?;
        }
        None => {}
    }
    Ok(())
}

/// chat: indexes a 0.4 chat envelope (DM version 3 or group version 2).
/// Returns false if `msg` holds none readable by me.
pub(crate) fn index_chat(
    tx: &Connection,
    me: &Identity,
    my_pk: PublicKey,
    msg: &Message,
    sort_ts: i64,
    out: &mut Ingested,
) -> Result<bool> {
    let author = msg.author;
    match open_private(tx, me, my_pk, msg)? {
        Some(Private::Dm(dm::Opened::Chat(c))) => {
            let peer = if author == my_pk { c.to } else { c.from };
            crate::chat::record(
                tx,
                my_pk,
                msg,
                sort_ts,
                crate::chat::ChatKey::Direct(peer),
                &c.body,
                out,
            )?;
            out.dm_with = Some(peer);
            if author != my_pk {
                out.graph_changed |= tx.execute(
                    "INSERT OR IGNORE INTO correspondents (feed, added) VALUES (?1, ?2)",
                    params![&author.0[..], now_ms()],
                )? > 0;
            }
            crate::devices::reapply_read_mark(tx, &hop_proto::devices::Convo::Dm(peer))?;
            Ok(true)
        }
        Some(Private::Group(group::OpenedGroup::Chat(p))) => {
            crate::chat::record(
                tx,
                my_pk,
                msg,
                sort_ts,
                crate::chat::ChatKey::Group(p.group_id),
                &p.body,
                out,
            )?;
            out.group = Some(p.group_id);
            crate::devices::reapply_read_mark(tx, &hop_proto::devices::Convo::Group(p.group_id))?;
            Ok(true)
        }
        _ => Ok(false),
    }
}

/// True if `text` mentions `@handle` as a whole token.
pub(crate) fn mentions(text: &str, handle: &str) -> bool {
    let needle = format!("@{handle}");
    let mut start = 0;
    while let Some(pos) = text[start..].find(&needle) {
        let end = start + pos + needle.len();
        let next = text[end..].chars().next();
        if next.is_none_or(|c| !(c.is_alphanumeric() || c == '_')) {
            return true;
        }
        start = end;
    }
    false
}
