//! Schema migrations. Each entry is applied once, in order, inside a transaction,
//! and recorded in `schema_migrations`. Never edit an applied migration: append.

pub const MIGRATIONS: &[(i64, &str)] = &[
    (
        1,
        r#"
CREATE TABLE feeds (
    feed      BLOB PRIMARY KEY,
    head_seq  INTEGER NOT NULL,
    head_id   BLOB NOT NULL,
    forked_at INTEGER,
    handle    TEXT NOT NULL,
    gen_name  TEXT NOT NULL
) WITHOUT ROWID;

CREATE TABLE messages (
    id          BLOB PRIMARY KEY,
    author      BLOB NOT NULL,
    seq         INTEGER NOT NULL,
    ts          INTEGER NOT NULL,
    kind        INTEGER NOT NULL,
    raw         BLOB NOT NULL,
    received_at INTEGER NOT NULL,
    UNIQUE (author, seq)
);

CREATE TABLE forks (
    author      BLOB NOT NULL,
    seq         INTEGER NOT NULL,
    existing_id BLOB NOT NULL,
    conflicting BLOB NOT NULL,
    detected_at INTEGER NOT NULL,
    PRIMARY KEY (author, seq)
) WITHOUT ROWID;

CREATE TABLE posts (
    id       BLOB PRIMARY KEY,
    author   BLOB NOT NULL,
    seq      INTEGER NOT NULL,
    ts       INTEGER NOT NULL,
    sort_ts  INTEGER NOT NULL,
    text     TEXT,
    reply_to BLOB,
    root     BLOB,
    quote    BLOB,
    deleted  INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;
CREATE INDEX posts_author_ts ON posts (author, sort_ts);
CREATE INDEX posts_sort_ts   ON posts (sort_ts);
CREATE INDEX posts_reply_to  ON posts (reply_to) WHERE reply_to IS NOT NULL;
CREATE INDEX posts_quote     ON posts (quote) WHERE quote IS NOT NULL;

CREATE TABLE likes (
    author BLOB NOT NULL,
    target BLOB NOT NULL,
    seq    INTEGER NOT NULL,
    ts     INTEGER NOT NULL,
    active INTEGER NOT NULL,
    PRIMARY KEY (author, target)
) WITHOUT ROWID;
CREATE INDEX likes_target ON likes (target);
CREATE INDEX likes_author_ts ON likes (author, ts);

CREATE TABLE reposts (
    id      BLOB PRIMARY KEY,
    author  BLOB NOT NULL,
    target  BLOB NOT NULL,
    seq     INTEGER NOT NULL,
    sort_ts INTEGER NOT NULL,
    active  INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX reposts_target ON reposts (target);
CREATE INDEX reposts_author_ts ON reposts (author, sort_ts);

CREATE TABLE follows (
    author BLOB NOT NULL,
    feed   BLOB NOT NULL,
    seq    INTEGER NOT NULL,
    state  INTEGER NOT NULL,
    PRIMARY KEY (author, feed)
) WITHOUT ROWID;
CREATE INDEX follows_feed ON follows (feed, state);

CREATE TABLE blocks (
    author BLOB NOT NULL,
    feed   BLOB NOT NULL,
    seq    INTEGER NOT NULL,
    state  INTEGER NOT NULL,
    PRIMARY KEY (author, feed)
) WITHOUT ROWID;

CREATE TABLE profiles (
    feed         BLOB PRIMARY KEY,
    seq          INTEGER NOT NULL,
    display_name TEXT,
    bio          TEXT,
    is_pub       INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE dms (
    id      BLOB PRIMARY KEY,
    author  BLOB NOT NULL,
    peer    BLOB NOT NULL,
    from_me INTEGER NOT NULL,
    text    TEXT NOT NULL,
    ts      INTEGER NOT NULL,
    sort_ts INTEGER NOT NULL,
    read    INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX dms_peer_ts ON dms (peer, sort_ts);

CREATE TABLE notifications (
    id      INTEGER PRIMARY KEY AUTOINCREMENT,
    kind    INTEGER NOT NULL,
    actor   BLOB NOT NULL,
    post    BLOB NOT NULL,
    ts      INTEGER NOT NULL,
    read    INTEGER NOT NULL DEFAULT 0,
    UNIQUE (kind, actor, post)
);
CREATE INDEX notifications_ts ON notifications (ts);

CREATE TABLE invites (
    nonce   BLOB PRIMARY KEY,
    created INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE pubs (
    feed  BLOB PRIMARY KEY,
    addr  BLOB,
    added INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE pending_accepts (
    inviter BLOB NOT NULL,
    nonce   BLOB NOT NULL,
    added   INTEGER NOT NULL,
    PRIMARY KEY (inviter, nonce)
) WITHOUT ROWID;

CREATE TABLE correspondents (
    feed  BLOB PRIMARY KEY,
    added INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE addrs (
    feed    BLOB PRIMARY KEY,
    addr    BLOB NOT NULL,
    updated INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE meta (
    key   TEXT PRIMARY KEY,
    value BLOB NOT NULL
) WITHOUT ROWID;
"#,
    ),
    (
        2,
        r#"
ALTER TABLE profiles ADD COLUMN avatar BLOB;
ALTER TABLE profiles ADD COLUMN avatar_seq INTEGER NOT NULL DEFAULT 0;

CREATE TABLE post_images (
    post    BLOB NOT NULL,
    idx     INTEGER NOT NULL,
    hash    BLOB NOT NULL,
    size    INTEGER NOT NULL,
    width   INTEGER NOT NULL,
    height  INTEGER NOT NULL,
    mime    INTEGER NOT NULL,
    preview BLOB NOT NULL,
    PRIMARY KEY (post, idx)
) WITHOUT ROWID;
CREATE INDEX post_images_hash ON post_images (hash);

CREATE TABLE group_events (
    id       BLOB PRIMARY KEY,
    group_id BLOB NOT NULL,
    author   BLOB NOT NULL,
    seq      INTEGER NOT NULL,
    ts       INTEGER NOT NULL,
    sort_ts  INTEGER NOT NULL,
    body     BLOB NOT NULL,
    read     INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX group_events_gid ON group_events (group_id, ts);
"#,
    ),
    // feed: 0.4 polls.
    (
        3,
        r#"
CREATE TABLE polls (
    post      BLOB PRIMARY KEY,
    author    BLOB NOT NULL,
    question  TEXT NOT NULL,
    options   TEXT NOT NULL,
    closes_at INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE poll_votes (
    id     BLOB PRIMARY KEY,
    voter  BLOB NOT NULL,
    poll   BLOB NOT NULL,
    seq    INTEGER NOT NULL,
    ts     INTEGER NOT NULL,
    choice INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX poll_votes_poll ON poll_votes (poll);
"#,
    ),
    // chat: 0.4 chat.
    (
        4,
        r#"
-- 0.4 chat: replies, reactions, edits, unsends, media and shared posts
-- (DM envelope version 3 and group envelope version 2). `convo` is the
-- peer's 32-byte key for a private chat or the 16-byte group id.
CREATE TABLE chat_items (
    id      BLOB PRIMARY KEY,
    convo   BLOB NOT NULL,
    author  BLOB NOT NULL,
    seq     INTEGER NOT NULL,
    ts      INTEGER NOT NULL,
    sort_ts INTEGER NOT NULL,
    body    BLOB NOT NULL,
    read    INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX chat_items_convo ON chat_items (convo, sort_ts);
CREATE INDEX chat_items_author_seq ON chat_items (author, seq);

-- Keys of encrypted chat attachments (blobs are stored by hash).
CREATE TABLE chat_media (
    hash   BLOB PRIMARY KEY,
    key    BLOB NOT NULL,
    size   INTEGER NOT NULL,
    author BLOB NOT NULL
) WITHOUT ROWID;

-- What each peer is known to hold of my feed (`seq`, from its Hellos and
-- what we streamed to it) and has seen (`seen`, ephemeral read receipts).
-- Local only: delivery ticks are inferred, never written to a feed.
CREATE TABLE feed_acks (
    peer    BLOB PRIMARY KEY,
    seq     INTEGER NOT NULL DEFAULT 0,
    seen    INTEGER NOT NULL DEFAULT 0,
    updated INTEGER NOT NULL
) WITHOUT ROWID;
"#,
    ),
    // feed: photo archive. `archive_seq` is the seq of the author's latest
    // archive message for the post (0 = none), so the newest one wins.
    (
        5,
        r#"
ALTER TABLE posts ADD COLUMN archived INTEGER NOT NULL DEFAULT 0;
ALTER TABLE posts ADD COLUMN archive_seq INTEGER NOT NULL DEFAULT 0;
"#,
    ),
    // feed: photo posts. 1 once the author marked the post as a photo.
    (
        6,
        r#"
ALTER TABLE posts ADD COLUMN photo INTEGER NOT NULL DEFAULT 0;
"#,
    ),
    // feed: photo albums. `album_seq` is the seq of the author's latest album
    // message for the post (0 = none), so the newest one wins.
    (
        7,
        r#"
ALTER TABLE posts ADD COLUMN album TEXT NOT NULL DEFAULT '';
ALTER TABLE posts ADD COLUMN album_seq INTEGER NOT NULL DEFAULT 0;
"#,
    ),
    // feed: the album others see first on a profile ('' = all photos). `seq`
    // is the author's latest such message, so the newest one wins.
    (
        8,
        r#"
CREATE TABLE default_albums (
    feed  BLOB PRIMARY KEY,
    seq   INTEGER NOT NULL,
    album TEXT NOT NULL
) WITHOUT ROWID;
"#,
    ),
    // feed: quiet photos (on the profile, not in followers' home timelines).
    (
        9,
        r#"
ALTER TABLE posts ADD COLUMN quiet INTEGER NOT NULL DEFAULT 0;
"#,
    ),
    // Indexes for hot reads that scanned whole tables: the reposts half of
    // every timeline page, the unread count, profile and like counts, and
    // pruning a feed's polls. likes_target is a prefix of likes_target_active.
    (
        10,
        r#"
CREATE INDEX reposts_live_ts ON reposts (sort_ts) WHERE active = 1;
CREATE INDEX notifications_unread ON notifications (id) WHERE read = 0;
CREATE INDEX posts_author_live ON posts (author, deleted, archived, photo);
CREATE INDEX likes_target_active ON likes (target, active);
DROP INDEX likes_target;
CREATE INDEX polls_author ON polls (author);
CREATE INDEX poll_votes_voter ON poll_votes (voter);
"#,
    ),
    // feed: the media grid layout others see on a profile (an app-defined
    // code). `seq` is the author's latest such message, so the newest one wins.
    (
        11,
        r#"
CREATE TABLE profile_grids (
    feed  BLOB PRIMARY KEY,
    seq   INTEGER NOT NULL,
    style INTEGER NOT NULL
) WITHOUT ROWID;
"#,
    ),
    // chat: group read receipts and receipt times (message info). Local
    // only, like `feed_acks`. `group_seen`: how far each member has read my
    // messages in a group (ephemeral `SeenGroup` frames). `receipt_log`: when
    // each receipt first reached a seq of my feed (kind 0 delivered, 1 seen in
    // a private chat, 2 seen in group `grp`; `grp` is empty for 0 and 1).
    (
        12,
        r#"
CREATE TABLE group_seen (
    grp     BLOB NOT NULL,
    peer    BLOB NOT NULL,
    seq     INTEGER NOT NULL,
    updated INTEGER NOT NULL,
    PRIMARY KEY (grp, peer)
) WITHOUT ROWID;
CREATE TABLE receipt_log (
    peer BLOB NOT NULL,
    grp  BLOB NOT NULL,
    kind INTEGER NOT NULL,
    seq  INTEGER NOT NULL,
    at   INTEGER NOT NULL
);
CREATE INDEX receipt_log_peer ON receipt_log (peer, kind, grp, seq);
"#,
    ),
    // karma: the first follow of each feed, and the first name and photo,
    // per author (kind 1 follow, target = followed feed; 2 name, 3 photo,
    // target empty), so "once ever" rules survive unfollows and edits.
    // Filled on ingest and once from history (`karma_backfill_v1`).
    (
        13,
        r#"
CREATE TABLE karma_firsts (
    feed   BLOB NOT NULL,
    kind   INTEGER NOT NULL,
    target BLOB NOT NULL,
    seq    INTEGER NOT NULL,
    ts     INTEGER NOT NULL,
    PRIMARY KEY (feed, kind, target)
) WITHOUT ROWID;
"#,
    ),
    // chat: chats deleted on this phone ("Delete chat" after leaving a
    // group). Their rows are gone; a group message or chat body for `convo`
    // whose time is not after `at` is not stored again (a late copy, a
    // reindex), so the chat stays deleted until something newer arrives
    // (being added back).
    (
        14,
        r#"
CREATE TABLE deleted_chats (
    convo BLOB PRIMARY KEY,
    at    INTEGER NOT NULL
) WITHOUT ROWID;
"#,
    ),
    // profile: migrations 50 to 59 (numbers kept apart from the rest so
    // branches don't collide). `profile_links`: each author's latest link
    // list (#106), postcard-encoded, `seq` of the message it came from.
    (
        50,
        r#"
CREATE TABLE profile_links (
    feed  BLOB PRIMARY KEY,
    seq   INTEGER NOT NULL,
    links BLOB NOT NULL
) WITHOUT ROWID;
"#,
    ),
    // profile: friend keys and birthdays (#101). `friend_keys`: epoch keys
    // granted to me (and my own); `friend_key_grants`: who holds each of my
    // epochs; `birthdays`: each author's latest birthday record, opened
    // (`day`, `month`) once its key is here.
    (
        51,
        r#"
CREATE TABLE friend_keys (
    owner BLOB NOT NULL,
    epoch INTEGER NOT NULL,
    key   BLOB NOT NULL,
    PRIMARY KEY (owner, epoch)
) WITHOUT ROWID;
CREATE TABLE friend_key_grants (
    epoch     INTEGER NOT NULL,
    recipient BLOB NOT NULL,
    PRIMARY KEY (epoch, recipient)
) WITHOUT ROWID;
CREATE TABLE birthdays (
    feed   BLOB PRIMARY KEY,
    seq    INTEGER NOT NULL,
    epoch  INTEGER NOT NULL,
    sealed BLOB NOT NULL,
    day    INTEGER,
    month  INTEGER,
    opened INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;
"#,
    ),
    // profile: private profiles (#76). `profile_privacy`: each author's
    // latest setting. `sealed_posts`: every private photo held, opened or
    // still waiting for its friend key. An opened one is an ordinary photo
    // post with `posts.private = 1`; its images' blob keys are in
    // `post_images.key`.
    (
        52,
        r#"
CREATE TABLE profile_privacy (
    feed    BLOB PRIMARY KEY,
    seq     INTEGER NOT NULL,
    private INTEGER NOT NULL
) WITHOUT ROWID;
CREATE TABLE sealed_posts (
    id     BLOB PRIMARY KEY,
    author BLOB NOT NULL,
    epoch  INTEGER NOT NULL,
    opened INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX sealed_posts_waiting ON sealed_posts (author, epoch) WHERE opened = 0;
ALTER TABLE posts ADD COLUMN private INTEGER NOT NULL DEFAULT 0;
ALTER TABLE post_images ADD COLUMN key BLOB;
"#,
    ),
    // profile: group invite links (#68). `pending_group_joins`: groups I asked to
    // join through a link (the signed link and my request message), until I
    // am in or give up. `declined_group_joins`: requests an admin declined on
    // this phone (local, like declining a friend request).
    (
        53,
        r#"
CREATE TABLE pending_group_joins (
    grp     BLOB PRIMARY KEY,
    token   BLOB NOT NULL,
    request BLOB NOT NULL,
    at      INTEGER NOT NULL
) WITHOUT ROWID;
CREATE TABLE declined_group_joins (
    grp     BLOB NOT NULL,
    request BLOB NOT NULL,
    PRIMARY KEY (grp, request)
) WITHOUT ROWID;
"#,
    ),
    // profile: public groups (#97). Each author's latest listing per group:
    // the signed invite link, or NULL once they took it off the list.
    (
        54,
        r#"
CREATE TABLE public_groups (
    feed BLOB NOT NULL,
    grp  BLOB NOT NULL,
    seq  INTEGER NOT NULL,
    ts   INTEGER NOT NULL,
    link BLOB,
    PRIMARY KEY (feed, grp)
) WITHOUT ROWID;
"#,
    ),
    // multi-device (#126): device lists, own-device sync, read marks, synced settings,
    // requests and placeholders (`crate::devices`).
    (55, crate::devices::SCHEMA),
    // profile (#97): what "Popular with your friends" has already put in front of
    // me. `shows` counts the times it was shown, `bucket` the running order it
    // was last shown in, so a refresh moves on instead of dealing the same hand.
    (
        56,
        r#"
CREATE TABLE popular_seen (
    post   BLOB PRIMARY KEY,
    shows  INTEGER NOT NULL,
    bucket INTEGER NOT NULL,
    at     INTEGER NOT NULL
) WITHOUT ROWID;
"#,
    ),
];
