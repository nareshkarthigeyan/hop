# Hop protocol notes

Precise wire formats and rules implemented by `hop-proto`, `hop-store` and
`hop-net`. `ARCHITECTURE.md` is the contract; this file is the detail.

## Encodings

- **base32**: RFC 4648 alphabet, lowercase, no padding. Decoders accept either case.
- **Feed id**: `@` + base32(32-byte ed25519 public key). The same key is the
  iroh `EndpointId`, so a feed id is dialable. Parsers also accept 64-char hex.
- **Message id**: `%` + base32(blake3(raw message bytes)).
- **postcard**: all structs/enums below are postcard 1.x; field and variant
  order is part of the format and never changes within a version.

## Messages

```
Unsigned = { version: u8 (=1), author: [u8;32], seq: u64, prev: Option<[u8;32]>,
             ts: i64, content: Content }
raw      = postcard(Unsigned) ‖ sig[64]
sig      = ed25519_sign(b"hop/msg/1" ‖ postcard(Unsigned))     (verify_strict)
id       = blake3(raw)
```

`Content` variant indices: 0 Post{text, reply_to, root, quote}, 1 Like{target},
2 Unlike, 3 Repost, 4 Delete, 5 Follow{feed}, 6 Unfollow, 7 Block, 8 Unblock,
9 Profile{display_name, bio, is_pub}, 10 Dm{envelope}, 11 Invite{nonce[16]}.
This wire enum is **frozen** (it is exactly 0.1's). 0.2 content (posts with
images, profiles with photos, group messages) travels inside variant 10; see
"0.2 extension content" below.

Decoding rejects (never panics): raw > 16 KiB, trailing bytes, unknown
version, `seq == 0`, `prev` present iff `seq > 1` violated, any limit below,
**non-canonical encodings** (the decoder re-encodes and requires identical
bytes, so ids are unique), bad or malleable signatures, weak keys.

Limits: post text in **this wire variant** ≤ 500 chars (frozen: see "Long
posts" below), non-empty unless quoting, no control characters except
`\n`/`\t`; `root` requires `reply_to`; display name ≤ 50 chars single line;
bio ≤ 300 chars; DM envelope ≤ 12 KiB (plaintext ≤ 2000 chars).

## Ingest (store)

Per message, inside a transaction (batches use one savepoint per message):

1. Decode + verify as above.
2. If the author's feed is **forked**: an exact duplicate is accepted as a
   no-op, anything else is refused (`Forked`). Replication stops past the fork.
3. `seq <= head`: same id → duplicate (no-op); different id → **fork
   detected**: both messages recorded in `forks`, feed frozen at that seq.
4. `seq > head + 1` → `Gap` (sender resends in order; receiver re-Hellos).
5. `prev != id(head)` → `PrevMismatch`.
6. Append; index content; create notifications for me.

Timeline sort key is `min(ts, received_at)`, so future-dated messages cannot
pin themselves to the top. `Delete` only affects posts/reposts of the same
author; the raw message stays (chains must remain verifiable) but text is
dropped from indexes and views.

## Hops and replication set

- hop 0 = me; hop 1 = latest Follow/Unfollow per (me, feed) is Follow;
  hop 2 = followed by a hop-1 feed. Latest by `seq` wins.
- Feeds I block are excluded everywhere (and their data is deleted).
- **Pubs**: follow edges of any feed whose latest `Profile` has
  `is_pub = true` are ignored for hop 2. A pub follows every member, so without
  this every member would be two hops from every other.
- Replication set = {me} ∪ hop 1 ∪ configured pubs ∪ DM correspondents ∪ hop 2,
  minus blocked, in that priority order, capped at 20 000 feeds.
- **DM correspondents**: feeds that sent me a DM I could decrypt (learned
  through ingest or a `DmNotify` hint). Needed because the recipient of a DM
  must replicate the sender's feed to read it, and the sender may be 2 hops
  from the recipient only in one direction.
- Feeds that leave the set are pruned (my DMs and notifications are kept).

## Private messages

```
envelope = 0x01 ‖ eph_pub[32] ‖ slot_a[48] ‖ slot_b[48] ‖ nonce[12] ‖ body
slot     = ChaCha20-Poly1305(wrap_key, nonce = 0^12, content_key[32])
wrap_key = HKDF-SHA256(salt = eph_pub ‖ X(party), ikm = X25519(eph, X(party)),
                       info = "hop/dm/1/wrap")
body     = ChaCha20-Poly1305(content_key, nonce, postcard({from, to, text}),
                             aad = envelope[0 .. 129])      // version, eph, both slots
```

`X(k)` is the X25519 key derived from an ed25519 key (Montgomery form of the
public key; clamped SHA-512 scalar of the seed). One slot is for the recipient
and one for the sender, in random order. Readers trial-decrypt both slots.
Acceptance requires `from == author of the containing message` (prevents
replaying someone else's envelope in another feed) and `to == me` unless I am
the author. The recipient never appears in clear.

## Invites

`hop1.` + base32(postcard(`{ inviter: [u8;32], addr: { relay_url:
Option<String>, direct: Vec<SocketAddr> }, nonce: [u8;16], flags: u8 }`)).
`flags & 1` = the inviter is a pub. Codes are ≤ 2048 chars, ≤ 16 direct
addresses, relay URL ≤ 256 bytes. The inviter records `Invite{nonce}` in its
own feed; any recorded nonce is valid (invites are multi-use).

Accepting: the acceptor follows the inviter (or, for a pub invite, adds it as a
pub and does not follow it), stores `(inviter, nonce)` as pending, dials the
inviter and sends `AcceptInvite{nonce}` — immediately if connected, otherwise
on the next connection. The inviter checks the nonce, follows the acceptor
(the connection authenticates the acceptor's key), records an
`InviteAccepted` notification and replies `InviteAccepted{nonce}`; the
acceptor then clears the pending entry. The acceptor of a person's invite
also publishes `Joined{inviter, nonce}` (see "Joined by invite").

## Sync protocol `hop/sync/1`

One QUIC connection per peer pair, one bi-stream opened by the dialer.
Frames: `u32 big-endian length ‖ postcard(Frame)`, length ≤ 1 MiB.

```
Frame = 0 Hello { version: u16 (=1), heads: Vec<([u8;32], u64)>, flags: u32 }  // flags&1 = pub
      | 1 Messages(Vec<raw>)          // ≤ 256 messages, ~≤ 512 KiB
      | 2 Done { round: u32 }
      | 3 Push(raw)
      | 4 AcceptInvite { nonce }
      | 5 InviteAccepted { nonce }
      | 6 DmNotify(raw)
      | 7 Seen { seq }                // 0.4, only to peers with Hello flags & 2
      | 8 SeenGroup { group: [u8;16], seq }  // 0.6, only to peers with Hello flags & 4
      | 9 Typing { group: Option<[u8;16]> }  // 0.7, only to peers with Hello flags & 8
      | 10 InviteDeclined { nonce, reason: u8 }  // #130, only to a peer that knocked with a Jam link
```

Both sides run the same symmetric state machine with **independent reader and
writer tasks** (a slow peer can never deadlock us):

1. Each side sends `Hello` listing its whole replication set with its head
   seq per feed (0 if it holds nothing yet).
2. On a peer's `Hello`, a side replaces its view of what the peer wants and
   sends, for every listed feed where it has more, the missing messages in
   seq order (batched across feeds), then `Done{round}`. Only feeds the peer
   **listed** are ever sent — a node is never offered feeds outside its own
   set, which is what makes "zero leakage" hold on the wire, not just on disk.
3. Received messages for feeds outside the receiver's set are dropped
   unindexed. After ingest, if the follow graph changed, the receiver
   recomputes its set and sends a new `Hello` (to every peer); this repeats
   to a fixpoint. Up to 8 ingest-triggered re-Hellos per 10 s per connection
   go out immediately; past that they are coalesced and sent at most every
   500 ms.
4. The connection stays open. New messages — published locally or ingested
   from any other connection — are pushed (`Push`, or `Messages` for several)
   to every connected peer whose last `Hello` listed that feed. This gives
   multi-hop live propagation (C → B → A) without flooding.
5. Every `catchup_every` (30 s; 3 s in tests) each side re-sends anything a
   peer still lacks, repairing pushes dropped by full queues. A `Gap`
   rejection makes the receiver re-Hello so the sender learns its real heads.

`Done` lets the receiver observe the end of a round; a restored node uses it
to know its own feed has been fetched (see Restore).

`DmNotify(raw)`: after a `Hello` shows the peer does not replicate us and we
have DMs for it (or right after sending one), we send our latest DM message.
The peer verifies it (signature, author = connection key, decryptable by it,
addressed to it, author not blocked) and adds the author as a correspondent.
0.6: also group introductions passed on by another member (author ≠
connection key, `GroupMsg` only; see "Group chats").

### Peer management

- A feed in my set is **covered** if some connected peer listed it in its
  Hello (or is its author). Dial candidates, in priority order: explicitly
  requested (DM just sent, invites, follows), pubs, pending inviters, DM
  recipients, then everything that cannot reach me through any connected
  peer (uncovered hop 1, my known followers when no connected peer
  replicates *my* feed, other uncovered feeds), then covered hop 1,
  correspondents, hop 2 (shuffled). Within each of these last groups, peers
  never connected come first, then those whose last connection ended
  longest ago, so rotation gives every candidate a turn.
- At most `max_outbound` live outbound connections (8; 4 in light mode), plus
  up to 2 extra for explicit requests; `max_inbound` inbound (32 clients, 512
  pubs; excess refused at handshake).
- Rotation: when at capacity with candidates waiting, every `rotate_every`
  (120 s) — or every 4 ticks (8 s) when an uncovered feed is waiting or we are
  over the limit — one outbound non-pub connection is closed and put in
  back-off: the one whose loss uncovers the fewest feeds, oldest first.
- Exponential back-off per peer after failed dials: 2 s · 2ⁿ, capped at
  10 min, ±25 % jitter; reset on success.
- Duplicate connections (both sides dialed at once) are resolved
  deterministically: the one initiated by the smaller key wins on both sides.
- Inbound connections from blocked feeds are refused.
- Timeouts: dial 15 s, stream/handshake 20 s, every frame write 30 s (a peer
  that stops reading is disconnected); QUIC keep-alives detect dead peers.

### Discovery

Production: n0 DNS/pkarr publishing + resolution and n0 public relays
(hole-punching, relay fallback), plus local-network discovery (mDNS-style
swarm discovery) for LAN. Addresses from invites and pub configs are added to
an in-memory address book and persisted. Tests and `hop sim` disable relays
and DNS and share one in-memory address book across nodes on 127.0.0.1.

## Restore

`HopNode.restore` writes the identity and marks the store `restore_pending`
if the local feed is empty. While pending, publishing is refused (otherwise a
fresh `seq = 1` would fork the user's existing feed). The flag clears when a
peer that replicates our feed (its `Hello` lists us) finishes a round (`Done`)
— by then our own messages have been ingested — or after 120 s online with
peers (a brand-new account has nothing to fetch). Followers dial us by our
unchanged node id, so restore normally completes within seconds.

## 0.2 extension content

0.1 nodes reject a message whose content enum index they do not know, and a
rejected message breaks the author's chain for them. So 0.2 adds **no** wire
variants. Rich content rides in the `Dm` variant:

```
Dm.envelope = 0x02 ‖ postcard(Ext)          // EXT_TAG = 0x02; DM envelopes start 0x01
Ext = 0 Post { text, reply_to, root, quote, images: Vec<ImageMeta> }
    | 1 Profile { display_name, bio, is_pub, avatar: Option<AvatarField> }
    | 2 Group { envelope }                  // group envelope, below
    | 3 PubDirectory { pubs: Vec<PublicKey> } // ≤ 64, no duplicates; published by pubs
ImageMeta   = { hash: [u8;32] (blake3 of the full bytes), size: u32, width: u16,
                height: u16, mime: u8 (0 webp, 1 jpeg, 2 png), preview: Vec<u8> }
AvatarField = 0 Set(Vec<u8>) | 1 Clear      // absent = unchanged
```

A 0.2 decoder maps `Dm{0x02 ‖ x}` to rich content **only if** `x` decodes as
`Ext` with no trailing bytes, re-encodes to exactly `x` (canonical), and
passes every limit; otherwise it stays an opaque `Dm` (and is not readable as
a DM either, since it is not a valid DM envelope). Because the outer encoding
is unchanged, a 0.1 and a 0.2 node accept exactly the same set of raw
messages, compute the same ids, and relay each other's feeds; 0.1 simply
shows nothing for 0.2 content. `Message::create` refuses a `Dm` whose
envelope would itself parse as an extension, so content always round-trips.
`crates/hop-proto/tests/compat_v01.rs` embeds the frozen 0.1 decoder verbatim
and checks this both ways (plus fuzzing with mutated and arbitrary payloads).
Unknown future `Ext` variants likewise stay opaque on 0.2.

### Long posts (karma tiers)

The 0.1 `Post` variant's 500-char limit is **frozen**: raising it would make
new posts invalid for every node already out there, and a rejected message
breaks the author's chain for that reader. So a post longer than 500
characters goes out as `Ext::Post` instead, exactly as a post with images
already does, and `to_wire` picks the carrier:

| Post | Wire | What an older node does |
|---|---|---|
| ≤ 500 chars, no images | `Post` (variant 0) | reads it as a post, as always |
| > 500 chars, or any image | `Dm{0x02 ‖ Ext::Post}` | keeps it as an opaque `Dm` |

An older node (0.1 through 0.9) **accepts, stores and relays** a long post:
`Message::decode` checks only the frozen wire rules, which for a `Dm` are the
envelope's size. It then tries `from_ext`, decodes the `Ext::Post`, applies
its own 500-char limit, and gets nothing back — `from_ext` returns an
`Option`, not an error — so the message stays the opaque `Dm` it already
accepted. **No rejection, no crash, no broken chain**: the only loss is that
such a node does not render it as a post.

How long a post may be is a **karma tier** rule, not a wire rule
(`hop_store::karma::Tier::post_limit`): Bronze 500, Silver 750, Gold 1,000,
Platinum 1,500, Diamond 2,000. A node enforces the tier **only on what it
publishes itself**. On the receiving side it enforces one global limit,
`MAX_POST_CHARS_EXT` = 2,000 chars, and nothing about the author's tier:
karma is computed from the messages a phone happens to hold, so it is a
partial view of anyone far away, and a reader who had less of the author's
feed would compute a lower tier, reject a post the author was entitled to
write, and stall that feed. The global limit keeps the whole message within
the 16 KiB cap and the envelope within 12 KiB.

Content kinds in the store: rich posts are indexed as posts (kind 0),
profiles as profiles (9), group messages as `GroupMsg` (12). A one-time
migration re-indexes extension messages ingested before the node understood
them.

Limits: ≤ 4 images per post (text may then be empty); image ≤ 200 KiB,
preview ≤ 1200 bytes, width/height 1..=4096; profile photo ≤ 4096 bytes; the
mime must match the WebP/JPEG/PNG magic of the photo (and, at post time, of
the image). The whole message stays ≤ 16 KiB. A `Profile` without `avatar`
keeps the previous photo; `Clear` removes it; photos are only taken from a
profile newer (by seq) than the one that set the current photo.

## Group chats

```
envelope = 0x01 ‖ eph_pub[32] ‖ n[1] ‖ slot[48]·n ‖ nonce[12] ‖ body
slot     = ChaCha20-Poly1305(wrap_key(party), nonce = 0^12, content_key[32])
wrap_key = HKDF-SHA256(salt = eph_pub ‖ X(party), ikm = X25519(eph, X(party)),
                       info = "hop/group/1/wrap")
body     = ChaCha20-Poly1305(content_key, nonce, postcard(GroupPlain),
                             aad = envelope[0 .. 34 + 48·n])
GroupPlain = { from: [u8;32], group_id: [u8;16], epoch: u32, body: GroupBody }
GroupBody  = 0 Text(String) | 1 Create { name, salt: [u8;16], members: Vec<feed> }
           | 2 AddMembers(Vec<feed>) | 3 RemoveMembers(Vec<feed>)
           | 4 Rename(String) | 5 Leave
           // 0.6 (appended; never reorder)
           | 6 Promote(Vec<feed>) | 7 Demote(Vec<feed>) | 8 TransferOwnership(feed)
           | 9 SetDescription(String) | 10 SetPhoto(Option<ChatMedia>)
           | 11 SetSettings(GroupSettings) | 12 Welcome(GroupSnapshot)
           // 13 ..= 49 are kept unused and never decode
           // 0.8 group links and public groups (#68, #97)
           | 50 InviteLink(token) | 51 RevokeInviteLink([u8;16])
           | 52 JoinRequest(token) | 53 SetPublic(bool)
GroupSettings = { members_can_add: bool, members_can_edit: bool, admins_only_send: bool }
GroupSnapshot = { founder: feed, salt: [u8;16], name, members: Vec<feed>, owner: feed,
                  admins: Vec<feed>, description, photo: Option<ChatMedia>,
                  settings: GroupSettings, epoch: u32 }
group_id   = blake3("hop/group/1/id" ‖ admin ‖ salt)[..16]   // salt random
```

- One fresh content key per message, wrapped for every current member and
  the sender. Slots are shuffled and padded with random slots to the next of
  2/4/8/16/32 (≤ 32 members), so neither members nor exact size are visible.
  Readers trial-decrypt. `from` must equal the containing message's author.
- Membership is a pure function of the group's messages, replayed in
  `(ts, author, seq)` order: `Create` must come first and its author is the
  founder (`group_id` must match the founder and salt, so nobody can forge a
  `Create` for someone else's group). Invalid events are ignored.
- 0.5 rules: only the founder, while a member, may add, remove or rename;
  any member may `Leave`.
- 0.6 roles (a superset; with no 0.6 bodies a group replays exactly as on
  0.5). The **owner** starts as the founder; **admins** are members the
  owner promoted, ordered by promotion. Owner or admin = "admin" below.
  - `AddMembers`: admins, or every member if `members_can_add`.
  - `RemoveMembers`: admins; only the owner removes admins; nobody removes
    the owner (entries that are not allowed are skipped, the rest apply).
  - `Rename`, `SetDescription` (≤ 300 chars, `""` clears), `SetPhoto`:
    admins, or every member if `members_can_edit`.
  - `Promote`: owner only, members only. `Demote`: the owner demotes any
    admin; an admin may demote only themselves.
  - `TransferOwnership(m)`: owner only, `m` a member; the old owner becomes
    the longest-serving admin.
  - `SetSettings`: admins only.
  - `Leave` (or removal) also drops admin rights. When the owner leaves, the
    longest-serving admin becomes owner; with no admins, the earliest-joined
    remaining member.
  - Announcement mode (`admins_only_send`): `Text` and version-2 chat
    *messages* count only from admins; reactions, edits and unsends from any
    member still count.
  - `SetPhoto` carries a `ChatMedia` (kind 0, image): the photo is an
    encrypted chat-media blob of the blob protocol, its key only inside the
    sealed message, so only members can read it (pubs and other peers see
    an opaque blob). Members fetch and pin it once replay makes it the
    group's photo; `preview` (≤ 1200 bytes) is a thumbnail shown meanwhile.
- **Welcome** (0.6): someone added later cannot open the founding `Create`
  or anything sealed before they joined. So the adder first publishes
  `Welcome(snapshot)` — the group as the adder sees it before the addition,
  sealed for the new members only — and then `AddMembers` (sealed for
  everyone, as in 0.5). Valid only if `group_id(founder, salt)` matches, the
  sender, the owner and every admin are in `members`, and the usual limits
  hold. In replay a `Welcome` is used only by a reader who has no state yet
  or is not a member at that point (it was removed or left and is being
  added back): the state is replaced by the snapshot, and replay continues
  (the `AddMembers` that follows makes them a member). Everyone else ignores
  it, and it is never shown in a timeline. Members added by a 0.5 phone get
  no `Welcome` and, as on 0.5, cannot see the group.
- **Older apps.** 0.5 and older decode `GroupPlain` with the 0.5 enum; a 0.6
  body is an unknown variant, so `open` returns nothing and the message is
  kept as valid but unreadable `GroupMsg` content: stored, relayed, the
  chain continues, the group and the connection are unaffected, and nothing
  is shown (`compat_chat.rs` pins this against the frozen decoder). They
  keep applying the 0.5 rules to the 0.5 bodies: only the founder is admin
  to them, so adds, removals and renames by other admins (and texts from
  people only such an admin added) are ignored on 0.5 phones, and
  announcement mode is not enforced there. The 0.6 app says so in group
  info ("Members need Hop 0.6 to see admin changes") whenever `uses_06`.
- The `RemoveMembers` message is still wrapped for the removed members (so
  they learn it); nothing after it is. Text from non-members is ignored.
- Delivery: every member adds all members of its groups to its replication
  set (priority with DM correspondents). The sender also pushes the message
  with the existing `DmNotify` frame to members who do not replicate it; the
  receiver accepts a `DmNotify` whose content is a group message it can open,
  and starts replicating its author.
- 0.6 delivery to people just added (the fix for "added but can't see it"):
  - **Introductions by any member.** On a new connection, a node sends the
    peer, for every group both are in, the message that made the peer a
    member (the founder's `Create` or the latest `AddMembers` naming it) if
    the peer's `Hello` does not list its author, at most 8 per connection.
    The receiver accepts a forwarded `DmNotify` (author ≠ connection peer)
    only for `GroupMsg` content it can open, from an author it has not
    blocked, and starts replicating the author, where the rest of the group
    is. So a member added while the adder is offline hears of the group
    from whichever member reaches it first. 0.5 nodes drop forwarded hints
    (they require author = peer).
  - **Keep reaching.** Members of my groups whose acknowledged head of my
    feed (`feed_acks`) is below my latest group message there (from the last
    7 days) are dial candidates right after DM recipients, whatever covers
    their feed, with back-off capped at 2 min, until they hold it.
  - Limitation: if the new member and every member who could introduce
    them are never online at the same time, they hear of the group only
    once one is. Pubs cannot help: they cannot open group messages and so
    cannot tell who was added.
- Name ≤ 64 chars, text ≤ 2000 chars, member lists ≤ 32.

## 0.4 chat bodies

Replies, reactions, edits, unsends, photos, voice notes and shared posts. They
ride in the existing `Dm` and `GroupMsg` contents; only the envelope's version
byte changes, so the wire `Content` enum is untouched:

```
DM envelope    version 3 (VERSION_CHAT): same layout as version 1,
               body = postcard(ChatPlain { from, to, body: ChatBody })
group envelope version 2 (VERSION_CHAT): same layout as version 1,
               body = postcard(GroupChatPlain { from, group_id, epoch, body: ChatBody })
ChatBody   = 0 Message(ChatMessage) | 1 Reaction { target: MsgId, emoji: String }
           | 2 Edit { target: MsgId, text: String } | 3 Unsend { target: MsgId }
           | 4 Nudge                                     (0.6; private chats only)
ChatMessage = { text, reply_to: Option<MsgId>, media: Vec<ChatMedia> (≤ 4),
                shared_post: Option<raw signed Post message> }
ChatMedia  = { kind: u8 (0 image, 1 voice; others kept, shown as unsupported),
               hash: blake3(ciphertext), size: u32 (≤ 200 KiB), key: [u8;32],
               mime: u8, width: u16, height: u16, duration_ms: u32, preview: bytes }
media blob = ChaCha20-Poly1305(key, nonce = 0^12, plain, aad = "hop/chat-media/1")
```

- The version byte is in the AEAD associated data, so a version-3 body can
  never be read as text or the reverse. Plain text with nothing else is still
  sent as version 1 (0.3 apps read it); everything else is version 3 / 2.
- 0.3.x apps and pubs: `open` returns nothing for an unknown version, so the
  message is stored as unreadable but valid content (`Dm`/`GroupMsg` ≤ 12 KiB)
  and the chain continues. Nothing is shown, nothing breaks.
  `crates/hop-proto/tests/compat_chat.rs` pins this against frozen 0.3 code.
- Each attachment is a blob of the existing blob protocol, encrypted under a
  fresh random key that only travels inside the sealed chat message. Pubs do
  not see the hash, so receivers fetch from the sender (or any peer that has
  it) and pin it. Voice notes: AAC in MP4, recorded ≤ 60 s, accepted ≤ 15 min.
- Resolution: edits and unsends count only from the target's author; the
  newest edit by feed seq wins and an unsend is final. One reaction per person
  per message: the newest by that person's seq, `""` removes it. Annotations
  on unknown targets are ignored. In groups a chat body counts only if its
  author is a member at that point of the membership replay.
- Unsend is a request: apps that understand it hide the message; copies on
  0.3 apps, and anything already seen, remain.
- A shared post is the whole signed message, so the receiver verifies the
  author. It is "in network" when its author is me or within 2 hops.

### Friends and nudges (0.6)

Friends are not a new wire type: a friend is a mutual follow (both latest
`Follow` states are `following = true`). "Add friend" publishes a `Follow`; a
request is someone who follows me whom I don't follow back; "Accept" follows
back; "Decline" only hides the request on that phone (kept in app prefs and
dropped once they unfollow, so a later refollow asks again). Invites still
follow both ways, so people who meet by invite are friends straight away.
Pubs are never friends or requests.

- **Strangers.** A `Follow` travels in the follower's feed, and a phone only
  replicates feeds within two hops of it (plus correspondents). So a request
  from someone with no friend in common is not seen until the recipient
  replicates the sender's feed. A private message does that (`DmNotify` makes
  the sender a correspondent), so the app suggests sending one.
  `hop-core/tests/friends.rs` (`a_message_carries_a_request_to_a_stranger`)
  pins this.
- **Nudge** is `ChatBody::Nudge` (variant 4, a unit variant: the body is the
  single byte `0x04`) in a version-3 DM envelope. It is indexed as a chat item
  with no text, already read; edits/reactions on it are ignored and group
  chats drop it. The UI allows one nudge per friend per hour, and the
  receiver alerts at most once per friend per hour.
- 0.4/0.5 apps fail to decode the unknown variant, so `open_any` returns
  nothing and the message is skipped quietly (no "unsupported" row); 0.3 apps
  ignore version 3 as before. `compat_chat.rs` pins both. A reindex pass
  (`reindexed_chat_nudge`) indexes nudges that 0.5 stored before upgrading.

### Delivery ticks and read receipts

No log entry is written per received message. Ticks are inferred from
replication: a peer's `Hello` heads, what it sent us, and what we pushed to it
say how far it holds my feed. A push counts only once the peer's QUIC stack has
acknowledged a packet sent after it (0.9.1; before, a push to a dead link, a
phone gone into airplane mode whose connection had not timed out yet, counted at
once and showed *delivered*). The app samples this every 2 s for connected peers and keeps
the highest value per peer (`feed_acks`). My message at seq `s` is *sent*
when any peer holds `s`, *delivered* when the recipient (every current member,
in a group) holds `s`. Approximations: a recipient that got the message
through a relay but never connected to me directly shows *sent* until we
meet; "every member" uses today's member list.

Read receipts are an ephemeral frame, never stored in a feed:

```
Frame = … | 7 Seen { seq: u64 }     // "I have read your messages up to seq of your feed"
Hello.flags & 2 = HELLO_FLAG_RECEIPTS  // "I understand Seen"
```

0.3.x ignores unknown Hello flag bits but would drop the connection on an
unknown frame, so `Seen` is only sent to peers whose Hello set the flag, and
waits in memory for the next connection otherwise. Receipts are on by default
(from 0.4.1; 0.4.0 had them off) and mutual (off: none sent, none shown).
`Seen` covers private chats only.

Group read receipts (0.6) use their own frame, scoped to one group, so that
reading a group never marks private messages read (0.4/0.5 apps read `Seen`
as "private chat read up to seq") and the other way round:

```
Frame = … | 8 SeenGroup { group: [u8;16], seq: u64 }  // "I have read your messages in this group up to seq of your feed"
Hello.flags & 4 = HELLO_FLAG_GROUP_RECEIPTS            // "I understand SeenGroup"
```

When I open a group with unread messages, I send one `SeenGroup` to each
author of those messages, with the seq of their newest message in that group.
Same rules as `Seen`: only to peers whose Hello set flag 4 (0.4/0.5 nodes
would drop the connection on frame 8), held in memory until the next
connection (newest seq per author and group, at most 4096 pending), never
stored in a feed, and only with read receipts on. A receiver accepts it only
from a current member of a group it is in, caps it at its own head and keeps
the highest value per (group, member) (`group_seen`, local). My group message
at seq `s` is *read by* M when M's `SeenGroup` for that group is ≥ `s`, and
*seen* when every current member has read it. Delivery stays as above
(`feed_acks`, any receipt implying delivery). Peers on 0.4/0.5 never send
`SeenGroup`, so in a group with an older member the message stops at
*delivered* (message info lists who has read it).

Message info times: when a recipient's delivered position, private `Seen` or
`SeenGroup` first rises, the app logs `(peer, kind, group, seq, time)`
(`receipt_log`, local, kept for people I chat with only). The time a message
at `s` reached M is the earliest logged time at a seq ≥ `s`; messages sent
before 0.6 have no times.

### Typing indicator (0.7)

"Typing…" is an ephemeral frame, like `Seen`, never stored in a feed:

```
Frame = … | 9 Typing { group: Option<[u8;16]> }   // None: "I'm typing to you" (our private chat);
                                                   // Some(g): "I'm typing in group g"
Hello.flags & 8 = HELLO_FLAG_TYPING                // "I understand Typing"
```

- Sent only to peers whose Hello set flag 8 (0.4 to 0.6 nodes would drop the
  connection on frame 9, so they never receive it), and only over a
  connection that is already up: it is never queued and never a reason to
  dial. A private chat sends it to the other person; a group to each current
  member (the sender must be one) except people I blocked.
- The app sends one at most every 3 s while the text field changes, and none
  with its "Send typing indicator" setting off (it then also shows none). A
  receiver shows "typing…" (a group: "Name is typing…") until 6 s pass
  without another, or that person's message arrives.
- A receiver passes on at most one `Typing` per connection per second, drops
  it from blocked peers, and for a group only from a current member of a
  group it is in itself.
- `compat_chat.rs` (`typing_is_gated_for_06`) pins that 0.6 decodes the new
  Hello and every 0.6 frame unchanged, and cannot decode `Typing`.

## Blob transfer `hop/blob/1`

Separate ALPN (a 0.1 peer never sees it). One bi-stream per request:

```
request  = u32be len ‖ postcard(BlobRequest)      // ≤ 128 bytes
BlobRequest  = 0 Get { hash: [u8;32] }
response = u32be len ‖ postcard(BlobResponse) [‖ size raw bytes]
BlobResponse = 0 Found { size: u32 } | 1 NotFound | 2 Busy
```

- Servers serve any blob they hold (own or cached), verify it against its
  hash before sending, ≤ 4 concurrent requests per connection and 16 inbound
  blob connections; blocked feeds are refused at the handshake.
- Clients bound `size` by the expected size from the post (≤ 200 KiB), time
  out each request after 20 s, verify blake3 before storing, and try
  candidates in order: the image's authors if connected, every connected sync
  peer, then the authors by dialing (≤ 6 peers per round, 4 downloads in
  parallel). Unserved hashes retry when a hinted peer connects and with back-off (2, 4, 8, 16, 32 s), up to
  6 rounds.
- Fetch policy (core): images in posts of hop 0..1 authors download
  automatically; hop 2 only on `fetch_image`, or automatically when
  `auto_download_network` is on and the client reported an unmetered
  network. Pubs download every image of the feeds they replicate.
- Storage: `data_dir/blobs/own/<hex>` (my images, pinned, never evicted) and
  `data_dir/blobs/cache/<hex>` (others', LRU by last access, evicted down to
  the byte limit, default 200 MB; pubs: `--image-cache-mb`, default 2 GB).

## Calls `hop/call/1`

One QUIC connection per call on its own ALPN (direct when hole-punched,
otherwise relayed). The callee refuses (closes with "refused") unless the
caller is in its replication set and not blocked; the caller only calls feeds
in its own replication set. One live call per node; an offer during a call
gets `Busy`.

Since 0.4 a one-to-one Offer (no session tag) also needs **mutual follows**:
the callee follows the caller and the caller follows the callee, as the
callee's store sees it. Otherwise the callee never rings and closes the
connection with application code 6, reason `"not following"`; a 0.4 caller
ends the call `"not following"`, older callers see a closed connection and
end it `"refused"` as before. Group-call legs are exempt (group membership is
their check). Nothing on the wire changes; code 6 is new (3 is `"refused"`,
5 `"busy"`).

```
signal stream (bi, caller opens): u32be len ‖ postcard(Signal), ≤ 4096 bytes
Signal = 0 Offer { call_id: [u8;16], video, codecs: Vec<String> } | 1 Ringing
       | 2 Accept { video } | 3 Decline | 4 Busy | 5 End { reason: Hangup|Timeout|Error }
       | 6 MediaState { muted, camera_on } | 7 Ping { t_us } | 8 Pong { t_us }
       | 9 KeyframeRequest
       | 10 Report { audio_received, audio_expected, jitter_us, video_frames,
                     video_lost, recv_bytes, interval_ms }
audio datagram = 0xA1 ‖ seq: u32be ‖ opus packet          (20 ms, 48 kHz mono)
video stream   = one uni stream per frame:
                 0xB1 ‖ seq: u32be ‖ flags (1 = keyframe) ‖ ts_us: i64be ‖ len: u32be ‖ frame
                 (len ≤ 1 MiB)
```

- Group calls are a mesh of ordinary calls, one per pair of people, tied
  together by a session: the Offer's `codecs` carries `s:<24 lowercase hex>`
  (older builds ignore the unknown codec name and treat it as a 1:1 call).
  The session is the first 8 bytes of the group id followed by 4 random bytes,
  so members find the group from it and every call has its own session.
  A node accepts several live calls only if they share one session, and only
  legs with current members of that group (both ends members, at most 4
  members); a tagged offer from anyone else, or for a group the callee does
  not know, is refused ("refused") without ringing. One leg per person per
  session; at most 8 calls held at once.
- Ringing lasts 45 s (`no answer` for the caller, `missed` for the callee).
  Both sides become Active on the first Ping/Pong after Accept; no signal for
  15 s ends the call (`connection lost`). Pings every 2 s give the RTT.
- Audio: Opus (libopus 1.3.1 via `unsafe-libopus`, pure Rust, cross-compiles
  without cmake) (VOIP mode) at 24 kbps (16 kbps above 10 % loss), in-band FEC
  on, expected-loss setting from the peer's reports. The receiver's adaptive
  jitter buffer (target = clamp(max(3·jitter + 10 ms, 97th-percentile
  arrival delay over the last 5 s + 20 ms), 40 ms, 300 ms), with jitter the
  RFC 3550 estimate; deepened toward the target a frame at a time; one tick of
  waiting for a late packet when it runs dry; latency trimmed when > target + 80 ms; wrap-aware sequence
  numbers; ≤ 64 packets held) plays each 20 ms slot as the packet, FEC from
  the next packet, or concealment (≤ 5 in a row, then rebuffer). Concealment
  output is sanitised: never non-finite, never louder than the last real
  frame, fading; a loss-recovery frame with a run of 12 or more full-scale
  samples (a decoder burst) is replaced by a short fade. A delivery thread
  hands 960-sample frames to the app every 20 ms (audio on its own thread,
  apart from video), so a slow app never stalls the network.
- Video: H.264 access units from the app, one uni stream each, stream
  priority by sequence (newer first). At most 6 frames in flight; beyond that
  (or after a drop) deltas are dropped until the next keyframe, and the
  sender's own encoder is asked for one. A keyframe resets every older frame
  still in flight. The receiver delivers in order, waits ≤ 150 ms for a gap,
  then skips to the next keyframe and sends `KeyframeRequest` (≤ 1 per
  500 ms).
- Each side sends a `Report` every second; the sender's rate controller turns
  the reported loss (and the path's bandwidth estimate) into a video bitrate
  hint for the app's encoder: start 600 kbps, ×1.05 per clean second, ×0.85
  above 2 % loss, ×0.70 above 10 %, capped at 80 % of the bandwidth estimate,
  clamped to 300–1200 kbps; a hint is emitted when it moves ≥ 10 %.

### Group-call presence `hop/callq/1` (0.4)

Lets a member who is not in a group call (declined, missed, or came online
late) find out that one is running, and who is in it, so they can join.

```
asker opens a bi stream, one question per connection:
  SessionQuery  = u32be len ‖ postcard { group: [u8; 8] }              (first 8 bytes of the group id)
  SessionAnswer = u32be len ‖ postcard { session: Option<String>, video: bool,
                                         participants: Vec<[u8; 32]> } (≤ 8)
  each frame ≤ 512 bytes, canonical (re-encodes to the same bytes); the responder closes
```

- The responder answers only an asker in its replication set, not blocked, and
  a current member of the group (the same check as a call leg); everyone else
  hears `session: None`. At most 16 questions are answered at once; each
  connection gets 6 s.
- `participants`: the responder if it placed or picked up any leg, everyone on
  a leg that is Connecting or Active, and anyone ringing it.
- The asker asks every other member at once, keeps answers whose session names
  the group, drops participants who aren't members, and picks the session most
  members report. To join it dials each participant with the session tag; a
  member already in the call picks up such a leg automatically (0.3 builds do
  too), one who turned the call down declines it silently.
- Builds older than 0.4 don't serve the ALPN: the dial fails and they simply
  give no answer. Nothing else on the wire changes.

## Pubs: invites, joins and the directory

- **Pub invite.** `Invite { inviter, addr, nonce, flags: FLAG_PUB }` where
  `nonce = blake3::derive_key("hop/pub-invite-nonce/1", seed)[..16]` and, when
  the pub uses DNS discovery, `addr` is empty: the pub is found by its key
  (pkarr/DNS discovery, then direct or relayed QUIC). The code is therefore
  identical on every machine that holds the pub's `identity.key`.
- **Joining.** A client adds the pub, then sends `AcceptInvite { nonce }` on
  its first Hello with it (and right away if already connected). An open pub
  (the default; `hop-pub --invite-only` turns it off) accepts any nonce, so a
  pub can be joined by node id alone (clients send a zero nonce). Accepting
  publishes `Follow { member }`. Pubs accept at most 30 new members a minute
  and `--max-members` in total.
- **Pinned connections.** Clients never count pub connections against their
  outbound limit, never rotate them out, and redial them with a back-off
  capped at 30 s.
- **Directory.** A pub publishes `PubDirectory { pubs }` (extension variant 3)
  whenever the set of pubs among its members changes: feeds it follows whose
  latest profile has `is_pub = true`. A client reads the latest directory of
  each pub it is configured with, keeps only feeds that pub still follows,
  probes them (one QUIC handshake on the sync ALPN), and joins up to 2 of the
  healthiest (uptime seen, then handshake time), with at most 4 pubs in total.
  Automatic pubs that fail 6 dials in a row or send 3 invalid messages are
  dropped and avoided; the choice is re-evaluated daily.
- **One machine per identity.** Two processes with one pub key publish
  different messages at the same seq: every peer then sees a fork and freezes
  the pub's feed. The store records the fork; `hop-pub` logs an error and no
  longer publishes. A pub started with an existing key but an empty database
  first restores its own feed from its members (invite accepts are held back
  until then), so moving a pub needs only `identity.key`.


## 0.4 polls

A poll is **two messages** from its author, then votes from anyone:

1. An ordinary post (`Content` variant 0, unchanged since 0.1) whose text is a
   readable version of the poll, so every version of Hop shows it:
   `question ‖ "\n\n" ‖ "1. option\n" … ‖ "\nPoll: vote in Hop 0.4 or later"`
   (at most 449 characters with the limits below).
2. Right after it, extension variant 4:

```
Ext = …
    | 4 Poll     { post: [u8;32] /* id of the post above */, question: String,
                   options: Vec<String>, closes_at: i64 /* unix ms */ }
    | 5 PollVote { poll: [u8;32] /* the post's id */, choice: u8 }
```

Limits: question 1..=200 chars (no control characters except `\n`/`\t`);
2..=4 options of 1..=50 chars each, single line; `closes_at > 0`; `choice < 4`.
The app offers durations of 5 minutes to 7 days.

Ingest (0.4): a `Poll` makes a post a poll only if the post is held and has
the same author (the first such `Poll` wins). Every `PollVote` is stored. The
count for a voter is their **highest-seq** vote with `ts <= closes_at` and a
choice within the poll's options; votes from feeds I block are not counted.
Counts are a local view, like likes. Votes are public feed messages.

**Older versions.** 0.1 sees both extension messages as `Dm` envelopes it cannot
open; 0.2 and 0.3 fail to decode `Ext` variants 4 and 5 and keep them as the same
opaque `Dm`. In every version that content is accepted, stored, relayed and
not shown, and the author's chain continues past it, so old phones and old
pubs keep replicating the whole feed. What they show is the plain post from
step 1. `compat_v01.rs` checks this against the frozen 0.1 decoder and a
frozen copy of the 0.3 `Ext` enum; the store re-indexes polls that an older
version stored before the upgrade (`reindexed_ext_v4`).

## Photo posts

A photo is an ordinary post with 1 to 4 images, plus a marker right after it
from the same author (extension variant 7):

```
Ext = …
    | 7 Photo { post: [u8;32] /* id of the author's post above */, quiet: bool }
```

A `quiet` photo goes on the author's profile but readers leave it out of
home timelines (the Android app still shows it when Home is filtered to
photos). Older versions show it like any post with images.

The marker only says "present this as a photo". It does not change the
post, and a post with images but no marker is a text post with pictures
attached. Ingest: the marker applies only if the post is held and has the
same author. Older versions keep the marker as opaque content (like the
other extensions) and show the post as any post with images; after an upgrade
the store indexes the markers it kept (`reindexed_ext_v6`).

## Moving pictures (GIFs, 0.7)

No wire change. A GIF (from the gallery, or a chat's keyboard) is sent as an
**animated WebP** under the existing `MIME_WEBP`, in a post image or a chat
attachment alike, within the same limits (≤ 200 KB, ≤ 4096 px; the app aims
for a long edge of 480 px or less, at most 15 frames a second and 150
frames). GIF itself is never sent: 0.6 phones reject an unknown image mime,
and a GIF fails `sniff_image`. An animated WebP passes both checks, so 0.6
phones accept it and show its first frame; 0.7 phones on Android 9+ play it
(`AnimatedImageDrawable`), older Android shows the first frame. The Android
app builds the file itself (each frame a still WebP from `Bitmap.compress`,
put together as `VP8X` + `ANIM` + one `ANMF` per frame); no GIF service is
involved. An animated WebP that already fits is sent as it is; one that
cannot be made small enough is sent as a still.

## Photo albums

A person's photos can be sorted into named albums, shown as tabs on their
profile. The label lives on each photo, as an extension message from the
photo's author (variant 8):

```
Ext = …
    | 8 Album { post: [u8;32] /* the author's photo */, album: String /* "" = none */ }
```

Limits: 0..=30 characters, one line, no control characters, and already
trimmed (no leading or trailing space), so equal names compare equal. A photo
is in at most one album. Ingest: the label applies only if the post is held
and has **the same author**; the author's **highest-seq** message for the post
wins (`album_seq`). An album exists while some live, un-archived photo of the
author carries its name; an album has no message of its own, so creating,
renaming (relabelling its photos) and deleting (clearing them) are all
`Album` messages on photos. Readers list at most 12 albums per author, the one
with the newest photo first, and an author's phone refuses a 13th.

**Older versions** keep `Album` as opaque content, like the other extensions,
and show the photos as ordinary posts with images; after an upgrade the store
indexes the labels it kept (`reindexed_ext_v7`).

## Default album

The album others see first on the author's profile. Extension variant 9:

```
Ext = …
    | 9 DefaultAlbum { album: String /* "" = all photos */ }
```

Same limits as an album name. The author's **highest-seq** `DefaultAlbum`
wins (`default_albums.seq`); another feed's message sets only its own. An
album that no longer exists (renamed away, deleted, emptied) falls back to
all photos; renaming the default album through the app moves the default
with it. Older versions keep it as opaque content; after an upgrade the
store indexes the messages it kept (`reindexed_ext_v8`).

## Media grid layout

How the author's media grid is laid out when someone else opens their
profile. Extension variant 10:

```
Ext = …
    | 10 Grid { style: u8 }
```

`style` is an app-defined code: 0 portrait (3 columns, 3:4), 1 square
(3 columns), 2 large (2 columns, 4:5), 3 original (3 columns, each photo's own
shape). Any value is accepted and stored; a reader that doesn't know a code
uses its own default. The author's **highest-seq** `Grid` wins
(`profile_grids.seq`); another feed's message sets only its own. The app
publishes it only when the author changes the layout (or once, when a layout
chosen before this version differs from the default). Older versions keep it
as opaque content; after an upgrade the store indexes the messages it kept
(`reindexed_ext_v9`).

## Joined by invite

The signed record that someone joined through a person's invite. Extension
variant 11:

```
Ext = …
    | 11 Joined { inviter: [u8;32], nonce: [u8;16] }
```

Published by the acceptor of a person's invite (never a pub invite), in the
same step as its `Follow` of the inviter, and only if its feed has no
`Joined` yet. The `AcceptInvite` frame proves nothing to third parties (it is
not signed into any feed); the inviter's own `Invite { nonce }` plus this
message do, so any phone holding both feeds can check it. Readers count only
the author's **lowest-seq** `Joined`, ignore one naming the author itself,
and ignore one whose nonce the inviter never published. It is used only by
karma ("invited a friend": +15 for each such person who is also a friend, at
most 3 a UTC day). Older versions keep it as opaque content; after an upgrade
the store indexes the messages it kept (`reindexed_ext_joined`).

## Profile records (extension variants 50 to 59)

Profile content added by the profile work rides the extension envelope with
**explicit indices** 50 to 59, kept apart from the positional `Ext` enum (so
other additions can keep appending 12, 13, … without clashing):

```
envelope = EXT_TAG(0x02) ‖ varint(index) ‖ postcard(body)
```

That is byte for byte what postcard writes for an `Ext` variant at `index`.
Versions that know `Ext` 0 to 11 cannot decode index 50 and up, so they keep
the message as an opaque `Dm`: valid, stored, relayed, chain intact, shown
nowhere. A record whose body breaks its limits is read as an opaque `Dm` too.
`crates/hop-proto/tests/compat_profile.rs` pins this against a frozen copy of
0.8's `Ext`, and `compat_v01.rs` checks 0.1 accepts every record with the same
id.

### Profile links (#106)

```
50 ProfileLinks { links: Vec<{ url: String, title: String }> }
```

- At most 10 links; no URL twice. `url` is 1 to 512 bytes with no spaces or
  control characters, and its scheme (any case) is `https`, `http` (with a
  host after `//`), `mailto` or `upi`. Anything else (`javascript:`, `data:`,
  `file:`, `intent:`, …) makes the list invalid. `title` is at most 40
  characters, one line, no surrounding spaces; empty means the app shows the
  site's own label.
- The author's **highest-seq** list wins (`profile_links.seq`); an empty list
  clears it. Public like the rest of the profile. Apps bundle the site icons:
  showing links fetches nothing, so nobody learns who looked at whom.
- Older versions keep it as opaque content; after an upgrade the store indexes
  the messages it kept (`reindexed_ext_profile_links`).

### Friend keys and birthdays (#101)

```
51 FriendKeys { envelope: bytes }          // 1 ..= 12272 bytes
52 Birthday   { epoch: u32, sealed: bytes } // 1 ..= 12272 bytes
```

**Friend keys** (`hop_proto::friend_keys`). An author keeps numbered epoch
keys (32 random bytes each) and grants them to their friends (mutual follows,
without blocked feeds and pubs). A grant is the group-chat envelope layout,
version 1, with HKDF info `hop/friend-keys/1/wrap` (so it never opens as a
group message, nor a group message as a grant); its body is
`postcard(FriendKeyGrant { from, to: [pk], keys: [{ epoch, key }] })`, at
most 31 recipients besides the author (always a recipient) and 1 to 128 keys.
A reader opens a grant only if `from` is the feed it is in. The author's own
grants tell it who holds each epoch, which survives a restore.

- Before sealing a new record, the author starts a new epoch if anyone who
  holds the current one is no longer a friend; the new key goes to current
  friends only.
- When friends change (and on start), each friend gets every epoch they
  lack, so a new friend can read records sealed before.
- A key once held can't be taken back.

**Birthday.** `sealed = nonce[12] ‖ ChaCha20-Poly1305(epoch key, nonce,
postcard(BirthdayPlain { date: Option<{ day: u8, month: u8 }> }), aad =
"hop/birthday/1" ‖ author ‖ epoch_be)`. Only a real day of the year
(29 February included) opens; the year is never sent. A sealed `None` stops
sharing it. The author's **highest-seq** record wins; one whose key a phone
lacks waits sealed and opens when a grant brings it (`birthdays.opened`).
Apps show a birthday only for current friends.

Older versions keep both as opaque content; after an upgrade the store
indexes the messages it kept (`reindexed_ext_birthdays`).

### Private profiles (#76)

```
53 ProfilePrivacy { private: bool }
54 PrivatePhoto   { epoch: u32, sealed: bytes } // 1 ..= 12272 bytes
```

`ProfilePrivacy` is public: the author's **highest-seq** one wins, none means
public. While it is private, the author's app shares media posts as
`PrivatePhoto` instead of `Post` + `Photo`; text posts stay public.

`sealed = nonce[12] ‖ ChaCha20-Poly1305(friend epoch key, nonce,
postcard(PrivatePhotoPlain { text, images: [ChatMedia], quiet }), aad =
"hop/private-photo/1" ‖ author ‖ epoch_be)`, under the same friend keys as
birthdays. Each image is an encrypted blob exactly like a chat attachment
(`ChatMedia`, kind image only, 1 to 4 of them, caption at most 500
characters): its random key is only inside the sealed body, so pubs and
friends of friends replicate the post and serve the blob, but open neither.
Images are therefore at most 200 KiB − 16 bytes before encryption.

A phone that holds the key indexes the photo as an ordinary photo post
(`posts.private = 1`, the blob keys in `post_images.key`) and decrypts the
image when the app reads it. One without the key keeps it in `sealed_posts`
and opens it when a grant brings the key (a new friend gets older epochs, so
they see earlier private photos); the author's `Delete`, `Archive` and
`Album` messages for it are applied then. Going public again seals nothing
new and unseals nothing. Older versions keep both as opaque content
(`reindexed_ext_private` after an upgrade).

### Group invite links (#68)

```
code      = "hopg1." ‖ base32_lower(token)        // shared as https://hop.nareshkarthigeyan.com/g#<code>
token     = postcard(GroupLink) ‖ sig[64]
sig       = ed25519_sign(admin, "hop/group-link/1" ‖ postcard(GroupLink))
GroupLink = { group: [u8;16], id: [u8;16], admin: feed, admins: Vec<feed> (≤ 4, admin first),
              name, members: u16, created_ms: i64, expires_ms: i64 (0 never),
              max_uses: u32 (0 unlimited), approval: bool, relay_url: Option<String> }
```

A link grants nothing by itself. An admin posts `InviteLink(token)` in the
group (it replaces the earlier link; `RevokeInviteLink(id)` turns it off).
Someone who opens the link sends `JoinRequest(token)` in a group message
sealed only for the admins the link names, and dials them directly. An
admin's phone checks the token against the group's current link (same id,
not revoked, not expired, uses left): with `approval` off it answers at once
with the ordinary `Welcome` + `AddMembers`; with it on, an admin taps Let in.
Links carry no IP addresses; `relay_url` is a dialing hint only.

Group bodies are decoded canonically: an over-long varint or trailing bytes
are refused, so one body has exactly one encoding.

### Public groups (#97)

```
55 PublicGroup { group: [u8;16], link: Option<bytes> }  // a signed GroupLink token
```

Groups are private unless an admin sends `SetPublic(true)`. That admin's app
then publishes `PublicGroup` with the group's current open link (and again
whenever the link changes); `link: None` unlists it. The link must verify and
be for `group`. Readers keep the newest listing per (author, group) and show
a group when some listing still carries a valid, unexpired link and the lister
is not blocked. Since listings are ordinary feed messages, they reach the
lister's friends and friends of friends and nobody further. Older versions
keep `PublicGroup` as opaque content (`reindexed_ext_public_groups`) and skip
group messages with the new bodies, which they cannot decode.

## Photo archive

Hides one of the author's own posts everywhere that understands it, and
brings it back. Extension variant 6:

```
Ext = …
    | 6 Archive { post: [u8;32] /* id of the author's post */, archived: bool }
```

No limits beyond the fixed size. Ingest: the message applies only if the post
is held and has **the same author**; for each post the author's
**highest-seq** `Archive` wins (`archive_seq` is stored beside the post, so
replays and re-indexing cannot go backwards). Where a post is archived,
timelines (and reposts of it), a profile's posts, search, likes lists and the
author's post count leave it out. It is not deleted: the signed post stays in
the feed (chains must remain verifiable), is still resolved by id (a thread
link, a quote, a reply to it), and is listed in the author's own archive.
This is a request to well-behaved readers, not a guarantee: a phone that
ignores it, or one that predates it, still shows the post.

**Older versions.** Like polls, the message is accepted, stored, relayed and
not shown by every earlier version (0.1 as an opaque `Dm`, 0.2 to 0.4 as an
`Ext` they cannot decode), so feeds keep replicating; the post simply stays
visible there. When such a phone upgrades, the store indexes the archive
messages it kept (`reindexed_ext_v5`). `compat_v01.rs` covers both messages.

## Jam `hop/jam/1`

Watching and listening to YouTube together, with a chat. A Jam is
fleeting: only its invite (and, at the end, an "ended" marker) is written to a
feed; the room, its queue, player state and chat live in memory on the phones
in it.

**Chat bodies** (appended to `ChatBody` after 0.6's `Nudge` = 4):

```
ChatBody = … | 5 JamInvite { room: [u8;16], host: [u8;32], title: String (1..=64 chars, one line),
                             token: [u8;16] }
             | 6 JamEnded { room: [u8;16] }
```

- The invite goes to a private chat or a group like any chat body (every
  member of a group gets it). The token is the capability to join; it only
  travels inside end-to-end encrypted chat messages.
- `JamEnded` is posted to the invite's chat by whoever hosts the room when it
  ends; any participant's counts (the host may have changed). Cards for that
  room then say "Ended".
- 0.4 to 0.6 apps fail to decode the unknown variant, so `open_chat` returns
  nothing and the message is stored as valid, unreadable content; the chain
  continues. `crates/hop-proto/tests/compat_jam.rs` pins this against frozen
  0.5 and 0.6 `ChatBody`s, and `compat_v01.rs` covers the outer message.

**Transport.** Star topology: one host, every member keeps one QUIC
connection to it on ALPN `hop/jam/1` with one bi-stream of frames
`u32be len ‖ postcard(Frame)`, each ≤ 256 KiB, canonical (re-encodes to the
same bytes) and validated:

```
Frame = 0 Join { room, token }            // member → host, first frame
      | 1 Welcome { room, title, host, members: Vec<[u8;32]>, state: JamState, chat: Vec<ChatLine> (≤ 40) }
      | 2 Redirect { host }               // "I am in that room but not its host"
      | 3 Refused { reason: 0 NoRoom | 1 BadToken | 2 Full }
      | 4 State(JamState)                 // host → all, after every change
      | 5 Command(Command)                // member → host
      | 6 Chat(ChatLine)                  // member → host (id, from, ts ignored); host → all
      | 7 Presence { members }            // host → all, join order, host first
      | 8 Leave                           // member: leaving. host: leaving, hand over
      | 9 End                             // host: over for everyone
      | 10 Ping { t_ms } | 11 Pong { t_ms, host_ms }
JamState = { queue: Vec<Track> (≤ 200), current: Option<u32>, playing: bool,
             position_ms: u64, at_ms: i64 /* host clock */, rev: u64, next_id: u32 }
Track    = { id: u32, video: 11 chars [A-Za-z0-9_-], title (≤ 100 chars), artist (≤ 60),
             duration_ms: u32 (0 unknown), added_by: [u8;32] }
Command  = 0 Add { tracks: Vec<NewTrack> (1..=200), next: bool } | 1 Remove { item }
         | 2 Move { item, to } | 3 Select { item } | 4 Play | 5 Pause | 6 Seek { position_ms }
         | 7 Next | 8 Prev | 9 Ended { item }
ChatLine = { id: u64, from: [u8;32], text (1..=300 chars), ts: i64 }
```

- The host is authoritative: it applies commands in arrival order to its
  `JamState` (`hop_proto::jam::JamState::apply`, pure and property-tested) and
  sends the new state, `rev + 1`, to everyone including the sender. Members
  ignore states that are not newer. Tracks are named by id, so a command still
  means the same thing after someone else reordered the queue. `Ended { item }`
  counts only while `item` is current, so every player reporting the same end
  advances once. Adding to an idle room starts it; `Prev` within 3 s of a
  track's start goes back a track, later it restarts the track.
- Timeline, not a stream: the position is `position_ms` at `at_ms` on the
  host's clock, advancing in real time while playing. Members ping every 2 s;
  offset = `host_ms − (t_ms + rtt/2)` from the sample with the shortest RTT of
  the last 8. Players seek when they drift more than 1.5 s from the timeline.
- Joining: only holders of the token, at most 16 people (host included),
  blocked peers refused at the handshake. A joiner dials the invite's host
  first, then the chat's other members at once (≤ 12): a member who is in the
  room but not hosting answers `Redirect`; up to 2 redirects are followed.
- Liveness: no frame from the host for 10 s (members ping every 2 s), or from
  a member for 15 s, drops the link. Each link queues ≤ 64 frames (0.7: 128);
  one that falls behind is dropped. Every read, write and handshake has a timeout.
- Hand-off: when the host sends `Leave` (or, after 3 retries 1.5 s apart,
  can't be reached), the first remaining member in join order hosts from then
  on with the state everyone holds; the others reconnect to it (up to 15 s per
  candidate, skipping one that does not answer). A host that leaves with
  nobody else in the room, or chooses "End for everyone", sends `End`.
- Older builds don't serve the ALPN; joining one simply fails.

**`hop/jam/2` (0.7): who controls the player.** Frames are strict postcard,
so a 0.6 phone can't skip a frame it doesn't know (it drops the link). 0.7
phones serve both ALPNs and dial with `hop/jam/2` offered first and
`hop/jam/1` second; 0.6 phones only speak `hop/jam/1`. Every `hop/jam/1`
frame encodes the same on both (pinned by `compat_jam.rs` against a frozen
0.6 `Frame`). One frame is added, sent only on `hop/jam/2` links:

```
Frame   = … | 12 Control(Control)          // host → member, after Welcome and on every change
Control = { mode: 0 Everyone | 1 HostOnly | 2 Chosen, allowed: Vec<[u8;32]> (≤ 16, no repeats) }
```

- The host always controls. Without control (`HostOnly`, or `Chosen` and not
  in `allowed`) a member's `Play`, `Pause`, `Seek`, `Next`, `Prev`, `Select`,
  `Move`, `Add { next: true }` and `Remove` of someone else's (or the playing)
  track are ignored by the host, which answers with its `State`. Appending,
  removing one's own track that isn't playing, and `Ended` stay open to all
  (`Control::permits`). `allowed` is kept while the mode is not `Chosen`.
- Default `Everyone` is how 0.6 rooms work. A member of a 0.6 host (a
  `hop/jam/1` link) assumes it. A 0.6 member of a 0.7 host gets no `Control`,
  so its buttons stay on, but the host still ignores commands it may not send.
- Make host: the host moves the chosen member to just after itself in the
  member list (`Presence`), sends `Leave`, and rejoins the new host as a
  member. Everyone, 0.6 phones included, follows the usual hand-off to the
  first remaining member. The new host keeps the `Control` it last received.

**Long queues (0.7).** A 0.6 phone accepts at most 200 tracks in a
`JamState` and 256 KiB per frame, and drops the link on anything else; a
5,000-track `State` would be ~0.6 MiB (up to ~3.7 MiB with long titles), and
resending it on every play or pause would be wasteful anyway. So:

```
Command  = … | 10 Clear                                  // hop/jam/2 only
Frame    = … | 13 Applied { cmd: Command, by: [u8;32], at_ms: i64, rev: u64 }  // host → member
             | 14 Resync                                 // member → host
             | 15 Sync(SyncHead)                         // host → member
             | 16 Tracks { rev: u64, tracks: Vec<Track> (1..=200) }            // host → member
SyncHead = { current: Option<u32>, playing: bool, position_ms: u64, at_ms: i64,
             rev: u64, next_id: u32, total: u32 (≤ 5000) }
```

- A 0.7 host keeps up to **5,000 tracks** (`MAX_QUEUE_V2`). Not unlimited:
  every phone in the room holds the whole queue in memory and the app lists
  it, and a joiner downloads it (≤ 26 frames). 5,000 songs is about two weeks
  of music, more than any playlist people paste. `Add` still carries 1..=200
  tracks; the app sends a long import as several `Add`s.
- `hop/jam/1` links (0.6 phones) get, in `Welcome` and in `State` after every
  change, a **window**: the same state with at most 200 tracks, starting 10
  before the current one (or at the start), never past the end
  (`JamState::window`). A `Move { to }` from such a member is an index in its
  window; the host adds the window's start. A 0.6 member sees and can act on
  only that slice; what it appends goes to the end of the whole queue.
- `hop/jam/2` links (0.7) get, after every change, `Applied` instead of
  `State`: the command as the host applied it (a window `Move` already
  shifted), who sent it, the host time it used, and the new `rev`. A member at
  `rev − 1` replays it with the same `JamState::apply` and lands on the same
  state; a member that is not (it missed something) sends `Resync`, ignores
  `Applied` until the whole state arrives, then continues.
- The whole state (joining, `Resync`, a refused command) goes to a
  `hop/jam/2` member as one `State` if it has ≤ 200 tracks, else as `Sync`
  then `Tracks` with the same `rev`, in queue order, 200 per frame, until
  `total` tracks have come; the host writes them back to back. A joiner gets
  the `Welcome` (with the window), `Control`, then the parts.
- `Clear` removes every track except the current one, which keeps playing;
  it needs control (`Control::permits`). A 0.6 host can't read it, so a 0.7
  member of a 0.6 host is told the host's app is too old instead of sending it.
- Hand-off: a host leaving a queue of more than 200 tracks first moves a 0.7
  member ahead of any 0.6 one in the member list (`Presence`) so the whole
  queue survives. If a 0.6 phone does become host (it was the only one left,
  or the host vanished without `Leave`), the room continues with its window.
- `compat_jam.rs` checks that a window of a full 5,000-track state decodes
  as a frozen 0.6 `State` within 0.6's limits, and that the new frames and
  `Clear` don't.

## Jam without an owner phone `hop/jam/3` (0.9)

From 0.9 a room has no phone that owns it (#90). Every change is a signed
event; every member holds the room's log and folds it with the same rule, so
all phones arrive at one room. Host and control stay as roles, and every
phone checks them on every event.

```
Event     = { body: EventBody, sig: [u8; 64] }        // ed25519 by body.author over
                                                       // "hop/jam-event/1" ‖ postcard(body)
EventBody = { room: [u8; 16], author: [u8; 32], lamport: u64, ts: i64, action: Action }
Action    = 0 Open { title, kind: RoomKind, control }  // the room's first event
          | 1 Seed { tracks, head: Option<SeedHead> }  // opener only: a 0.8 queue carried on
          | 2 Join { proof: [u8; 32] }     // blake3 keyed(join_key(room, token), author)
          | 3 Leave
          | 4 Gone { who }                 // `who` has been silent for ≥ 20 s
          | 5 Cmd(Command)                 // the 0.7 Command enum (Add, Next, Seek, …)
          | 6 Control(Control)             // host only
          | 7 MakeHost { to }              // host only; `to` must be present
          | 8 End                          // host only; final
          | 9 Bridged { who, act }         // a 0.9 phone acting for a 0.8 member
RoomKind  = 0 Chat | 1 Personal { friends_can_join }
```

- **Order.** Events are sorted by `(lamport, ts, author, event id)`; the event
  id is blake3 of the encoded event. Each phone sets `lamport` one above the
  highest it has seen. Folding the sorted log from an empty room gives the
  room; an event that arrives out of order makes the phone fold again. The
  log is a set (deduplicated by id), so order of arrival and duplicates make no
  difference (`jam_room/tests.rs`, property test with 300 fixed-seed cases).
- **Membership.** An `Open` by the founder (the invite's host) beats any
  other; a phone that carries on a 0.8 room opens it with `Open` and `Seed`s. `Join` counts only with the right proof
  (so only invite holders join), and nothing from someone who has not joined
  counts. Track ids come from the adding event's id, so concurrent adds name
  the same tracks everywhere.
- **Host.** The designated host (the opener, or whoever `MakeHost` named) is
  host while present. When it is not, the earliest-joined present member is,
  computed by every phone from the same log: there is no promotion race and no
  split. `Leave` by the designated host passes the role on for good; `Gone`
  only stands in until the host's next event (it joins again on reconnect).
  A `Gone` is sent by the members still hearing others, staggered by join rank
  (20 s + 3 s × rank) so normally one phone says it.
- **Control.** `Cmd` counts only if `Control::permits(author, cmd)` holds at
  that point in the log (with the host as host); `Control`, `MakeHost` and
  `End` only from the host. An unauthorised event is valid and signed but
  changes nothing on any phone; the app does not send it in the first place.
- **Position.** The player's position is the last play/seek anchor:
  `position_ms + (now − at_ms)` while playing, with `at_ms` the event's `ts`
  on the room clock (the host's clock, learnt with `Ping`/`Pong`).
- **Size.** An encoded event is at most 10 KiB; long `Add`s and shuffles go
  out as several events.

- **Modes (#129, #130).** Shuffle, Keep it going and Private are set on the
  room, the same on every phone, by a `Cmd(Shuffle { order })` that carries
  ids no track has (track ids stay below 2^30), one per mode, after the order
  (if any): `u32::MAX − 5 + n` with n = 0 Private off, 1 Private on, 2 Shuffle
  off, 3 Shuffle on, 4 Keep it going off, 5 Keep it going on. They count only
  from someone with control, like any command. 0.9.0 and 0.9.1 phones apply
  `Shuffle` by skipping ids no track has, so their queue comes out the same;
  phones that know only Shuffle and Keep it going skip Private the same way.
- **Private (#130).** A private room is left off friends' Live now and
  Discover (a phone that hasn't been in it drops it once a relay record says
  so), its chat cards posted before it went private lose Join (one posted
  after is an invite made while private), and a member admits a `Hello` only from
  someone the log says has been in the room, or whom this member's own phone
  invited while it was private (`Refused(Private)` otherwise; a 0.8 joiner is
  told `NoRoom`). People already in stay. Older members don't know the mode
  and still admit anyone with the token.

**Links.** Members keep a full mesh of `hop/jam/3` connections (≤ 32 people),
one bi-stream of length-prefixed postcard `Frame3`s:

```
Frame3 = 0 Hello { room, proof, have: Vec<u64> }   // first frame of the dialer
       | 1 Hi { have: Vec<u64>, chat }             // answer
       | 2 Refused(Refusal3)                       // 0 NoRoom | 1 BadToken | 2 Full | 3 Ended
                                                   // | 4 Private (#130)
       | 3 Events(Vec<Event>)                      // whatever the other side lacks; new events
       | 4 Chat(SignedChat)                        // room chat, never stored
       | 5 Ping { t_ms } | 6 Pong { t_ms, room_ms } | 7 Bye
```

`have` lists the first 8 bytes of the event ids a phone holds; each side then
sends what the other lacks. New events are flooded to every link once.
Joining asks the invite's host, the chat's members and the members the relay
says are present, at once; the first `Hi` wins. A joiner is told "ended" only
by an `End` event, a `Refused(Ended)`, or when every member the log says is
present (or, with no log, the invite's host) answers it is not in the room;
a phone that does not answer never ends a Jam (#83).

**Relay through feeds.** Each phone posts its own new events to its feed,
batched every 1.5 s, as `Content::JamRelay` (ContentKind 80):

```
JamRelay  = { tag: [u8; 16], sealed: Vec<u8> }    // ext index 80
key       = blake3 derive_key("hop/jam/relay-key/1", room ‖ token)
tag       = blake3 derive_key("hop/jam/relay-tag/1", room ‖ token)[..16]
sealed    = nonce(12) ‖ ChaCha20-Poly1305(key, aad "hop/jam-relay/1" ‖ tag,
                                         postcard(Vec<encoded Event>))
```

Pubs store and pass these on like any record without reading them; members
read them by tag when joining (last 24 hours, ≤ 600 records per author) and
take new ones while in the room. So a late joiner or rejoiner gets the room
from any member or from the pub. `JamRelay` is never shown in a timeline.

**Personal Jams (#92).** A Jam not tied to a chat (`RoomKind::Personal`) is
announced to the opener's friends as `Content::JamLive` (ContentKind 81):

```
JamLive  = { sealed: Vec<u8> }                       // ext index 81
sealed   = 1 ‖ eph_pub(32) ‖ n(1) ‖ slot[48]·n ‖ nonce(12)
           ‖ ChaCha20-Poly1305(content_key, nonce, postcard(LiveBody), aad = header)
LiveBody = { room, host, title, started_ms, relay_key, relay_tag,
             token: Option<[u8; 16]> }               // None: friends can't join
```

The envelope is the group-chat layout with its own HKDF info
("hop/jam-live/1/wrap"), sealed to at most 31 friends and the author per record
(more friends: more records). A reader opens the newest announcement of each
friend (last 12 hours), folds the room's `JamRelay` records from the host's,
its own and its friends' feeds (a *viewer* log when there is no token: roles
and signatures are checked, joins taken as they come), and shows the Jam
unless it has ended or nothing happened in it for 20 minutes. The newest
announcement's own timestamp counts as something happening: from 0.9.1 the
host posts the same announcement again every 8 minutes while it is in the
room, so a quiet Jam (no song yet, paused, one long video) stays on. Only
friends can open it, so only friends of the host can join. "Show my Jams to
friends" off: nothing is posted.

**Jam links (#130).** Someone in a Jam can share it as a link:

```
code    = "hopj1." ‖ base32_lower(token)     // shared as https://hop.nareshkarthigeyan.com/j#<code>
token   = postcard(JamLink) ‖ sig[64]        // ≤ 600 bytes, code ≤ 1024 chars
sig     = ed25519_sign(from, "hop/jam-link/1" ‖ postcard(JamLink))
JamLink = { from: [u8;32], room: [u8;16], id: [u8;16], title (≤ 64 chars),
            name (≤ 50 chars, the sharer's name), relay_url: Option<String> }
```

The link carries no room token and no IP address (`relay_url` is the
sharer's home relay, a dialing hint; a URL whose host is an IP address is
refused). It grants nothing by itself: the phone that opens it follows nobody
yet, stores `(from, id)` as a pending accept and sends `AcceptInvite { nonce:
id }` to `from`. `id` is not one of `from`'s recorded invites, so `from`'s
phone looks it up in its own links (the last 16 it made, kept on the phone):
it lets the opener in only if `id` is its newest link for that room, it is in
the room now, the room is not private, and it may still share it (it has
control, or the room is a personal Jam that lets friends join). Then it
follows the opener and replies `InviteAccepted { nonce }` as for an invite,
and sends the room's invite card (ChatBody `JamInvite`) in their private chat;
the opener follows back and joins with that card. Otherwise it replies
`InviteDeclined { nonce, reason }` (1 ended, 2 the link no longer works, 3
private; unknown codes read as 2) and the opener drops the pending accept.
A nonce that is not a link gets no answer, as before. So a link stops working
when the Jam ends, when its sharer makes a new one, leaves the room, loses
control, or the room goes private (for good: once it is public again, sharing
makes a new link). Phones without Jam links never send a link's
id, so they never see `InviteDeclined`.

**Old phones (0.8 and 0.6).** A 0.9 phone serves `hop/jam/2` and `hop/jam/1`
too, and dials `hop/jam/3` first:

- A 0.8 phone that joins a 0.9 room through a 0.9 member is *bridged*: the
  member sends it the room as a 0.8 host would (with itself as host) and
  turns its commands into `Bridged` events, checked against the 0.8 phone's
  own rights. What degrades: the 0.8 phone sees its bridge as the host; if
  the bridge leaves, the 0.8 phone looks for another member the 0.8 way (any
  0.9 member bridges it), a few seconds without sync; "Make host" to a 0.8
  phone is refused; its chat lines reach only the bridge's links.
- A 0.9 phone joining a room a 0.8 phone hosts joins it as a 0.8 member. When
  the 0.8 host goes, a 0.9 successor carries the room on as a 0.9 room (a
  `Seed` event with the 0.8 state and control); until then the room behaves
  like 0.8 (a split is still possible while a 0.8 phone hosts).
- 0.8 apps skip `JamRelay`, `JamLive` and `SongOfDay` records (unknown
  extension) and show nothing for them.

The log keeps at most 20,000 events; a room that reaches it stops taking
new ones (about a day of busy Jam).

## Forwarded messages (0.7)

```
ChatBody = … | 7 Forwarded { target: MsgId }
```

- A forward is an ordinary new message from me (plain text in the 0.3 format,
  anything else as `Message`, reusing the photo's or voice message's blob hash
  and key), followed by `Forwarded { target }` naming it. Only a label from the
  message's own author counts, and never on events, nudges or Jam invites.
- 0.4 to 0.6 apps skip the label (unknown variant, as for Jam) and show the
  message without it. `crates/hop-proto/tests/compat_forward.rs` pins this.

## App records (chat lane)

```
ChatBody = … | 30..=49 App { target: MsgId, data: bytes ≤ 4096 }   // the variant number is the kind
```

- Variants 0-7 keep their positional numbers; app records take the numbers 30-49, so features
  built side by side never collide. The encoding is `varint(kind) ‖ target (32) ‖
  varint(len) ‖ data`. `ChatBody` is (de)serialized by hand for this; `compat_lane_chat.rs`
  checks that every 0.8 body still encodes to the same bytes and that 0.8 skips a record
  quietly (unknown variant).
- Kinds 30-39 are **card** kinds: a card record from the target message's own author turns
  that message into a card (the first one by seq names the kind). The message is plain text
  (0.3 format) written for apps without the card ("Ana started a game of tic-tac-toe" /
  "Update Hop to play"); newer apps show only its first line in the inbox and in quotes.
  Kinds 40-49 are moves and edits on a card, or a nudge's kind on a nudge.
- In use: 30 shared list, 31 countdown, 32 game, 33 live canvas, 34 view once, 35 playlist; 40 nudge kind, 41 list edit,
  42 countdown edit, 43 game move, 44 canvas strokes. `data` is the app's JSON; the core only
  checks the kind and size. Every phone checks records against the feature's rules when it
  draws them (a move that breaks the game's rules is ignored), so editing one app can't cheat.
- Records attach to their target on each phone (never to group events); unsending the target
  drops them.
- **Games** (card 32, moves 43): the card is `{"g": "ttt"|"c4"|"words"|"trivia"|"chess", ...}`
  (`day` for Hop Words, `seed` for trivia, `cw` creator-plays-white and `tc` ms per move, 0 or
  one day, for chess). Hop Words and trivia also have the content-2 ids `words2` and `trivia2`:
  see Content version below. Grid moves are `{"at": cell or column}`, Hop Words `{"w": guess}`,
  trivia `{"q": i, "a": j}` (first answer counts), chess `{"m": "e2e4", "ply": n}` plus
  `{"draw": "offer"|"accept"|"decline"}`, `{"resign": true}` and `{"claim": "time"}`. The
  starter takes the first side; the first other mover takes the second. Moves may carry
  `next` (whose turn it becomes) for the "your move" notification; it is never trusted for
  the rules. Chess follows full FIDE rules; threefold repetition and the 50-move rule end the
  game as a draw automatically.
  Since 0.9.1 any game also takes `{"leave": true}`: a grid player (or, while the second side
  is open, anyone but the starter) ends the game with no winner; in Hop Words and trivia it ends
  only the author's round; a seated chess player resigns, and while a chess seat is open anyone
  unseated ends the game with no winner. `{"ping": true, "next": feed or "*"}` asks someone (or
  anyone, `*`) to play; it is not a move. Apps before 0.9.1 ignore both when playing the moves.
  **Play order (0.9.1).** The core lists a card's records by (author's clock, author, seq).
  Clocks on two phones disagree, so that order can put my reply before the move it answers
  (0.9.0 then dropped the reply as out of turn, on every phone). From 0.9.1 every record the app
  sends carries `"mid"` (16 random hex chars) and, for tic-tac-toe, Connect Four and chess,
  `"ply"` (moves played when it was made; chess moves always had it). Apps play: each author's
  records in feed-seq order; a second record with the same author and `mid` is ignored; a
  record whose `ply` is ahead of the game waits until the game reaches it; a move whose `ply`
  has passed is dropped. Records without `ply` (0.9.0) play where their time puts them, as
  before. Older apps ignore both fields.
  **One game per chat (0.9.1).** Cards are taken oldest first (card time, then id). A card is a
  duplicate of an earlier one of the same game (Hop Words: the same `day`) that was going and
  not stale when the later card was started, provided nobody but the later card's creator has
  played in it. Duplicates show as a note opening the earlier game; Hop Words duplicates' guesses
  count in the earlier card. Stale: nothing played for 3 days (chess 7; Hop Words never).
  Abandoning a stale game is the usual `leave` (or `resign`) record. Nothing on the wire changes.
  **Content version (0.10).** A game card's `"g"` carries the version of the bundled content it
  was made from. Content 1 is `ttt`, `c4`, `words`, `trivia` and `chess`, all unchanged. Content
  2 is `words2` and `trivia2`: only Hop Words and trivia have content, so the other three games
  are always content 1 and their cards are byte-identical to before. A content-2 card also
  carries `"v": 2`, the same `"v"` convention the playlist card and the file offer already use.
  `"v"` is not authoritative: apps take the content version from the wire id, and a card whose
  `"v"` disagrees with its id is unreadable. The version is in the id because apps before this
  release read card fields with `optLong` and `optString` and silently ignore an unknown `"v"`.
  A version field on its own would leave them computing the five questions from their old
  40-question bank and the day's word from their old 652-word list: different questions and a
  different word in the same game. An unknown `"g"` is the only thing an old app rejects, and
  when it does it shows the card's fallback text, "Update Hop to play", by the card-kind rule
  above. Move, ping and leave records are unchanged and keep the base id (`"g":"words"`,
  `"g":"trivia"`), because content never affects a move. An older app can therefore still raise a
  "your move" notification for a content-2 card it cannot open, and shows the card's text when
  the user taps it. Content sets are frozen: a change to a bundled content file means a new
  content version and a new wire id, never an edit in place, and a test pins each file's SHA-256
  (the convention docs/AVATAR_SPEC.md already uses). Hop Words' `EPOCH` and puzzle number are
  shared, so "Hop Words #N" means the same day for everyone, but the word for that day comes from
  the card's content version. There is no date cutover: a new app makes content-2 cards from the
  moment it ships, an older app cannot compute the content-2 word at all, and a date gate would
  not make a mixed chat agree, only add a rule. In a mixed chat the older app shows "Update Hop
  to play" and can still start a content-1 card, which new apps go on playing exactly as before.
  Content-1 and content-2 cards for the same day are deliberately never the same game, because
  their answers differ. Hop Words content 2 also checks guesses against the 11,423-word valid
  list, so a guess that is not a word is refused by the keyboard and never sent. Content 1 keeps
  accepting any five a-z letters, so an existing game replays identically on old and new apps.
- **Live canvas** (card 33, strokes 44): strokes stream as `{"id", "i" piece index, "c" ARGB,
  "w" width in 1/10000 of the canvas, "p": [x, y, ...] in 0..10000, "e" eraser}`; pieces of one
  stroke repeat their joining point. `{"undo": id}` takes back the author's stroke; `{"clear":
  true}` from the card's author wipes everything before it.
- **View once** (card 34, opened 45, captured 46): the card's data is binary, `key(32) ‖
  blake3(ciphertext)(32) ‖ ciphertext size (u32 LE) ‖ details JSON {"t": "photo", "w", "h"}`. The
  ciphertext is a chat-media blob (same cipher and AAD as attachments). Stores keep the record
  with the key zeroed; the app gets it once from the arrival event. `45` and `46` carry `{}`.
  Older apps show the card's text and never learn the key. See docs/SECURITY.md.
- **Playlist** (card 35, since 0.10, #125): `{"v": 1, "t": name, "n": song count, "s": [[videoId,
  title, artist, seconds], ...], "src": YouTube playlist id or absent}`. `s` holds as many songs as
  fit in 4096 bytes, in order; `n` is the playlist's full size. A phone saving
  an incomplete card with `src` reads the whole playlist from YouTube itself. There are no records
  on it. The message text is "Ana shared a playlist: Road trip · 24 videos" and a link that opens
  the songs on YouTube (`music.youtube.com/playlist?list=` or `watch_videos?video_ids=`), so older
  apps show something usable.
- **Money lane kinds (60-79)**: a second block with exactly the same rules: 60-69 are cards,
  70-79 records. 59 and 80+ stay unknown. Apps that only know 30-49 skip these quietly. In use:
  60 expense, 61 settle-up payment, 70 expense or payment edit/delete, 71 my UPI ID (see
  "Bill splitting"); 62 file offer, 72 file answer (see "Direct file transfer").
- **Nudge wars**: besides the hourly nudge, replying to the other person's newest nudge is
  allowed while it is under 10 minutes old, at most every 5 seconds.

## Direct file transfer `hop/file/1` (0.8, #94)

Files go from one friend's phone to the other's and **never to a pub**. Only the offer and the
answers travel as chat records (sealed like any private message); the bytes travel on their own
ALPN, end-to-end encrypted by QUIC, directly or through an iroh relay that only forwards packets.

- **Offer** (card, kind 62, by the sender, private chats with friends only): JSON
  `{"v":1,"id","n" name,"s" size,"m" mime,"k" chunk size,"h" manifest hash,"r" BLAKE3 of the
  file,"hh" BLAKE3 of the head}` (hashes hex). Chunks are 1 MiB, doubled for huge files so there
  are at most 65,536 (largest file 1 TiB). Fallback text: "📎 <me> wants to send you <name>
  (<size>)" then "Update Hop to receive files".
- **Answers** (records, kind 72, on the offer card): `{"a":"accept"|"decline"|"done"|"cancel"}`.
  The receiver answers; either side may cancel. "decline", "done" and "cancel" are final.
- **Transfer**: the receiver dials the sender on `hop/file/1`; one bi-stream per request,
  postcard frames `FileRequest { offer id, part }` → `FileResponse::{Ok{len}, Refused,
  Unavailable, Busy}` then `len` bytes. Parts: `Manifest` (32-byte BLAKE3 of every chunk, checked
  against `h`), `Chunk(i)` (checked against its manifest entry), `Head` (first ≤4 KiB, checked
  against `hh`; the receiver reads it *before* accepting to detect the real type from magic
  bytes). The finished file is checked against `r`.
- **Who is served**: only the offer's recipient (the QUIC peer key); everyone else, a pub
  included, gets `Refused`.
- **Resume**: both sides keep `<data>/files/{in,out}/<id>.json` (+ the manifest). Verified
  chunks are kept across drops and restarts; the app hands the file back after a restart and
  the download goes on from the first missing chunk.
- **Compression** (0.8.1): after the manifest the receiver asks for `Caps` (one byte; bit 1 =
  zstd). A sender with it is then asked for `ChunkZ(i)`: a flag byte (`0` raw, `1` one zstd
  frame) and the bytes. The sender compresses (zstd level 3, per chunk, so pause and resume
  stay on chunk boundaries) only files worth it, decided once at offer time: never for packed
  formats (jpeg/png/webp/heic/gif, video, lossy audio, flac, zip and zip-based documents, apk,
  pdf, gz/xz/zst/7z/rar, by name, type or magic bytes); always for text, json, xml, svg, sql,
  tar, bmp/tiff and wav; for anything else only when a 256 KB sample shrinks by at least 10%.
  A chunk that wouldn't shrink goes raw. Hashes and sizes stay those of the original bytes:
  the receiver decompresses with the chunk's length as a hard cap (a bomb is refused and the
  transfer stops) and checks the result as before. An older sender can't read `Caps` and
  drops the stream; the receiver then asks for plain `Chunk(i)`.
- Older apps show the fallback text and never answer.

## Leaving and deleting a group (0.7)

Leaving or being removed keeps the group's history on the phone, read-only;
the exit (left, or removed by whom) comes from the accepted membership events.
Deleting the chat (only once out of it) removes its events, messages, receipts
and notifications locally and records a tombstone (`deleted_chats`, migration
14: convo id and the newest timestamp it covered). Records for that group with
a timestamp at or before the tombstone are not stored again when peers resend
them; a later re-add (newer `Welcome`) brings the group back, empty. Nothing is
sent to the network.

## Multi-device (#126)

Design and rationale: `MULTI_DEVICE.md`. Formats (`hop_proto::devices`, `hop_proto::device_link`):

```
Ext = …
    | 60 Devices { list: { version: u8 (=1), sync_key, devices: [{ key, added_ms, kind }] (≤ 4),
                           revoked: [{ key, last_seq, at_ms }] (≤ 64), caps: u32 } }
    | 61 DeviceSync { envelope }          // group layout v1, info "hop/devsync/1/wrap"
    | 62 Handover { version (=1), to, at_ms }
    | 63 HandoverCancelled { to }
SyncPlain = { account, writer, items: Vec<postcard(SyncItem)> }   // unknown items skipped
DM envelope version 4 = 0x04 ‖ eph ‖ n ‖ slot·n ‖ nonce ‖ body,  info "hop/dm/2/wrap",
                        body = postcard(ChatPlain)                 // sealed to devices too
Hello.flags & 16 = HELLO_FLAG_DEVICES
ALPN hop/link/1: LinkFrame (Hello, Waiting, Denied, Welcome, History, HistoryDone, Ack,
                 HandoverOffer, HandoverSeed, Ready, Have, Go, Abort, Offer, Me)
link code    "hopd1." ‖ base32(postcard({ account, code_id[8], secret[16], relay_url, expires_ms }))
                       // the main device shows it; the new device dials and proves with Hello
link request "hopr1." ‖ base32(postcard({ device, secret[16], relay_url, expires_ms }))
                       // the new device shows it; the main device dials and proves with Offer,
                       // which the new device checks against the dialer's own node key, then
                       // answers Me{name, kind}. Uppercased for the QR (alphanumeric mode).
offer    = keyed_blake3(key = derive_key("hop/link/1/offer", secret), device ‖ account)
rconfirm = u32_le(derive_key("hop/link/1/rconfirm", secret ‖ device ‖ account)[..4]) % 1_000_000
```

0.9.1 keeps ext 60-69 as opaque `Dm` content and skips DM version 4
(`tests/compat_devices.rs`).
