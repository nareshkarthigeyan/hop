# Hop — architecture & API contract

Hop is a Twitter-style social network with no central server. Every account is an
ed25519 key pair. Every account writes one signed, hash-chained, append-only log
("feed"). Phones replicate the feeds of everyone within **2 hops** of the follow
graph and sync directly with each other over iroh (QUIC, NAT hole-punching,
public relay fallback). A `hop-pub` server binary is an always-on peer anyone
can run; it is optional, never required.

This document is the contract between the Rust core and the Android app. Names
here are binding; change them only by editing this file in the same commit.

## Repository layout

```
Cargo.toml                 workspace
crates/hop-proto           message types, canonical encoding, signing, hashing, names,
                           group envelopes, blob and call frames
crates/hop-store           SQLite store + indexes (rusqlite, bundled), image blob store
crates/hop-net             iroh endpoint, sync protocol, peer management, blob transfer, calls
crates/hop-media           Opus (libopus via unsafe-libopus), jitter buffer, rate control
crates/hop-core            facade `HopNode` + uniffi exports (cdylib + lib)
crates/hop-cli             `hop` CLI for local multi-node testing
crates/hop-pub             always-on server peer (`hop-pub`), Dockerfile
android/                   Kotlin + Jetpack Compose app (package `social.hop`)
brand/                     logo, icon, colour & type tokens, README art
docs/                      this file, protocol notes, deploy guide
scripts/                   build-android.sh, e2e scripts
```

## Identity

- One ed25519 key per installation. The **same key is the iroh node key**, so a
  feed id is also a dialable network address (`NodeId`).
- Feed id string form: `@` + base32 (lowercase, no padding) of the 32-byte public key.
- Backup: 24-word BIP39 mnemonic of the 32-byte secret seed.
- Procedural identity (deterministic from the public key, computed in hop-proto):
  - `generated_name`: "Adjective Noun" from curated word lists (≥256 each), e.g. "Quiet Fern".
  - `handle`: lowercase adjective+noun + "." + first 4 base32 chars of the key, e.g. `quietfern.k3x9`.
  - The user may set a display name and bio via a `profile` message; the handle never changes.
- Procedural avatar: rendered by the client from `avatar_seed` = blake3("hop-avatar" ‖ pubkey).
  The Android `Avatar` composable is the single reference implementation.

## Messages

```
Message {
  author:  PublicKey (32 bytes)
  seq:     u64            // starts at 1
  prev:    Option<Hash>   // blake3 hash of previous message, None iff seq == 1
  ts:      i64            // unix millis, author's clock
  content: Content
  sig:     Signature      // ed25519 over canonical encoding of all fields above
}
id = blake3(canonical encoding including sig)   // string form "%" + base32
```

Canonical encoding: `postcard` of a versioned struct (field order fixed). Max
encoded message size 16 KiB. Post text max 500 chars. DM plaintext max 2000 chars.

```
Content =
  Post   { text, reply_to: Option<MsgId>, root: Option<MsgId>, quote: Option<MsgId> }
  Like   { target: MsgId }   Unlike { target: MsgId }
  Repost { target: MsgId }
  Delete { target: MsgId }   // author may delete own posts: clients drop text, keep a tombstone
  Follow { feed }  Unfollow { feed }  Block { feed }  Unblock { feed }
  Profile { display_name: Option<String>, bio: Option<String>, is_pub: bool }  // is_pub: see Pubs
  Dm     { envelope: Vec<u8> }   // see Private messages
  Invite { nonce: [u8;16] }      // records that an invite was issued
```

Validation on ingest: signature, `seq == last+1`, `prev == hash(last)`, size
limits. A fork (two valid messages with the same author+seq) marks the feed as
forked and stops replicating it past the fork point. Never panic on bad input.

## Private messages

- Sender and recipient X25519 keys are derived from their ed25519 keys.
- Envelope: random 32-byte content key; ChaCha20-Poly1305 over the plaintext
  `{to, text}`; the content key is wrapped twice (for recipient and for sender) with
  ephemeral-static X25519 + HKDF. The recipient is **not** visible in clear:
  readers trial-decrypt `Dm` envelopes in feeds they replicate.
- DMs are allowed to anyone within your replication set (hop ≤ 2). The UI offers
  "Message" on profiles of people within 2 hops.
- The plaintext is `{from, to, text}`; readers require `from` == the containing
  message's author. The header (version, ephemeral key, both key slots) is the AEAD
  associated data. Exact layout: `PROTOCOL.md`.
- Hop distance is not symmetric, so the recipient may not replicate the sender.
  The sender therefore also hands the DM message directly to the recipient
  (`DmNotify`, see Replication); the recipient verifies it and adds the sender to
  its **DM correspondents**, which are part of its replication set.

## Replication

- Hop distance computed from the latest Follow/Unfollow per (author, feed).
  hop 0 = me, hop 1 = I follow, hop 2 = they follow. Blocked feeds (by me) are
  never replicated, never shown.
- Replication set = me ∪ hop 1 ∪ configured pubs ∪ DM correspondents ∪ hop 2,
  minus blocked, in that priority order, capped at 20 000 feeds. Feeds that leave
  the set are pruned from storage.
- **Pubs and the hop graph.** A pub follows everyone who accepts its invite, so its
  follow edges would make every member hop 2 of every other member. To prevent
  that, a pub publishes `Profile { is_pub: true }`, and when computing hop 2 a node
  **ignores the Follow edges of every feed whose latest Profile has `is_pub = true`**
  (and the feeds of configured pubs). A pub's own feed is still replicated (via
  "configured pubs"), and the pub replicates members' feeds normally; it simply
  never contributes edges to clients' hop graphs. Clients accepting a pub invite
  (invite `flags & 1`) add the inviter as a configured pub instead of following it,
  so the pub is never hop 1 either.
- Sync protocol (ALPN `hop/sync/1`, length-prefixed postcard frames over a bi-stream):
  1. Both sides send `Hello { version, heads: Vec<(feed, seq)>, flags }` for their
     replication set (`flags & 1` = sender is a pub).
  2. Each side sends messages the other lacks, **only for feeds the other listed**
     in its Hello, in seq order, batched (`Messages`), then `Done { round }`. (The
     contract's "plus its own set so the other can learn new follows" is unnecessary:
     follows are learned from the hop-1 feeds the other already lists, and sending
     unlisted feeds would leak data outside the receiver's set.)
  3. After ingest, if the follow graph changed, each side recomputes its replication
     set and sends a new Hello, until fixpoint; at most 8 such rounds per 10 s per
     connection (the rest are coalesced into a periodic catch-up).
  4. Connection stays open; new messages — local, or ingested from another
     connection — are pushed live as `Push(msg)` to every peer whose Hello listed
     that feed, so posts propagate across hops without flooding.
  Extra frames: `AcceptInvite { nonce }` / `InviteAccepted { nonce }` (invite
  handshake), `InviteDeclined { nonce, reason }` (a Jam link turned down, #130)
  and `DmNotify(msg)` (see Private messages). Full state machine,
  limits and timeouts: `PROTOCOL.md`.
- Peers to dial: every feed in hops 1..2 (its key is its NodeId; resolved through
  iroh discovery), invite inviters, configured pubs, DM correspondents. Keep ≤ 8
  live outbound connections (4 when `NodeConfig.relay_mode` is false; inbound limit
  32 / 8), rotate the rest every 2 min. Exponential back-off with jitter on failure.
- Accepting an invite: the acceptor follows the inviter (or adds it as a pub), dials
  it and sends `AcceptInvite { nonce }`; the inviter checks the nonce against its own
  `Invite` messages and follows the acceptor (whose key the connection
  authenticates), then confirms with `InviteAccepted`. Pending acceptances are
  retried on every later connection.

## Invites

`hop1.<base32 payload>` where payload = postcard `{ inviter: PublicKey, addr:
NodeAddr (relay url + direct addrs), nonce, flags: u8 }` (`flags & 1` = inviter is a
pub). Invites are multi-use. Shown as text, QR code, and an
`https://hop.invalid/i#<payload>`-free plain string (no web dependency).

## HopNode API (uniffi, crate hop-core)

All methods are blocking from Kotlin's point of view (call from Dispatchers.IO);
internally the node owns a tokio runtime. Errors: `HopError { Invalid(msg), NotFound,
Network(msg), Storage(msg), Crypto(msg) }` — uniffi needs named fields, so the
payload field is called `msg` (Kotlin: `HopException.Invalid(msg: String)` etc.).
`set_listener` takes a uniffi callback interface (Kotlin: `object : HopListener`).
After `restore`, publishing (post, follow, …) fails with `Invalid` until the node has
fetched its own feed from a peer (or 120 s online), to avoid forking the feed.

```
fn has_identity(data_dir: String) -> bool       // top-level (uniffi has no static methods): uniffi.hop.hasIdentity(dir)
constructor HopNode.open(data_dir: String, config: NodeConfig) -> HopNode   // creates identity if absent
static      HopNode.restore(data_dir: String, mnemonic: String, config: NodeConfig) -> HopNode
fn start()                  // begin networking
fn stop()
fn set_listener(listener: Box<dyn HopListener>)
fn me() -> ProfileView
fn export_mnemonic() -> String
fn check_mnemonic(words: String) -> bool          // account: are these this identity's 24 words?
fn delete_account(words: String, wait_secs: u32) -> AccountDeletion { posts_deleted, likes_removed, unfollowed, peers_reached, wiped }
    // account: checks the words, deletes my posts and reposts, unlikes, publishes an empty
    // profile (no name, bio, photo), unfollows everyone, waits ≤ wait_secs (max 30) until
    // connected peers and pubs were sent my whole feed, stops, removes identity.key, hop.db
    // and blobs/. The node is unusable afterwards.

fn post(text: String, reply_to: Option<String>, quote: Option<String>) -> PostView
fn like(id: String)  fn unlike(id: String)  fn repost(id: String)  fn delete_post(id: String)
fn follow(feed: String)  fn unfollow(feed: String)  fn block(feed: String)  fn unblock(feed: String)
fn set_profile(display_name: Option<String>, bio: Option<String>)

fn home_timeline(limit: u32, before_ts: Option<i64>) -> Vec<PostView>     // hop 0..1, incl. reposts
fn network_timeline(limit: u32, before_ts: Option<i64>) -> Vec<PostView>  // hop 2 only
fn thread(id: String) -> ThreadView
fn profile(feed: String) -> ProfileView
fn posts_by(feed: String, limit: u32, before_ts: Option<i64>) -> Vec<PostView>
fn replies_by(feed: String, limit: u32, before_ts: Option<i64>) -> Vec<PostView>
fn likes_by(feed: String, limit: u32, before_ts: Option<i64>) -> Vec<PostView>
fn following(feed: String) -> Vec<ProfileView>
fn followers(feed: String) -> Vec<ProfileView>
fn suggestions(limit: u32) -> Vec<ProfileView>        // hop 2, not followed, ranked by mutuals
fn search(query: String) -> SearchResults
fn notifications(limit: u32) -> Vec<NotificationView>
fn mark_notifications_read()
fn conversations() -> Vec<ConversationView>
fn messages(with_feed: String, limit: u32) -> Vec<ChatMessageView>
fn send_message(to_feed: String, text: String) -> ChatMessageView
fn create_invite() -> String
fn accept_invite(code: String) -> ProfileView         // returns inviter
fn status() -> NodeStatus
```

Records:

```
NodeConfig { pubs: Vec<String> /* hop1. invite codes of pubs (as printed by hop-pub) */, relay_mode: bool /* true: full peer limits */ }
ProfileView { feed, handle, generated_name, display_name: Option, bio: Option,
              avatar_seed: Vec<u8> (32), hop: Option<u8>, following_count: u32,
              followers_count: u32, posts_count: u32, is_me, i_follow, follows_me,
              blocked }
PostView { id, author: ProfileView, text: Option<String> /* None if deleted */,
           ts, reply_to: Option<String>, reply_to_handle: Option<String>,
           quote: Option<PostView-lite: QuotedPost>, reply_count, like_count,
           repost_count, liked_by_me, reposted_by_me,
           reposted_by: Option<ProfileView> /* when shown as a repost in a timeline */,
           repost_ts: Option<i64> /* time of that repost */,
           sort_ts: i64 /* paging cursor: pass the page's smallest sort_ts as before_ts */ }
QuotedPost { id, author: ProfileView, text: Option<String>, ts }
ThreadView { ancestors: Vec<PostView>, post: PostView, replies: Vec<PostView> }
SearchResults { people: Vec<ProfileView>, posts: Vec<PostView> }
NotificationView { id, kind: NotificationKind { Like, Reply, Repost, Mention, Follow, Quote, InviteAccepted },
                   actor: ProfileView, post: Option<PostView>, ts, read: bool }
ConversationView { peer: ProfileView, last_text, last_ts, unread: u32 }
ChatMessageView { id, from_me: bool, text, ts }
NodeStatus { online: bool, peers: u32, feeds: u32, messages: u64, node_id: String /* = feed id */, relay_url: Option<String> }
callback HopListener { fn on_event(event: HopEvent) }
HopEvent = TimelineChanged | NotificationsChanged | MessagesChanged { with_feed } | StatusChanged
         | ProfilesChanged { feeds } | ImageReady { hash } | GroupsChanged { group_id } | CallState { … }   // 0.2, below
```

### 0.2 additions

0.1 calls are unchanged. New methods (Kotlin names in comments where uniffi
renames them; ids of images, groups and calls are lowercase hex strings):

```
// Profile photos
fn set_avatar(image: Option<Vec<u8>>)                 // setAvatar(ByteArray?) — ≤ 4096 bytes WebP/JPEG/PNG; null clears
ProfileView.avatar_image: Option<Vec<u8>>            // avatarImage: ByteArray? — latest photo

// Images
fn post_with_images(text, reply_to: Option<String>, quote: Option<String>, images: Vec<ImageInput>) -> PostView
ImageInput { data: Vec<u8>, preview: Vec<u8>, width: u16, height: u16, mime: String /* "image/webp" | "image/jpeg" | "image/png" */ }
fn image(hash: String) -> Option<Vec<u8>>             // local only, never blocks on the network
fn fetch_image(hash: String)                          // async; HopEvent.ImageReady on success
fn set_image_cache_limit(bytes: u64)                  // persisted; own images never evicted
fn set_network_metered(metered: bool)                 // not persisted; default metered = true
fn set_auto_download_network(on: bool)                // persisted; default off
fn storage_usage() -> StorageUsage { feeds_bytes, images_bytes /* own + cached */, own_images_bytes, limit_bytes }
PostView.images: Vec<ImageView { hash, width, height, preview: Vec<u8>, available: bool }>

// Reply context
PostView.parent: Option<QuotedPost>                   // the replied-to post, if held
PostView.root: Option<String>                         // thread root id (= reply_to for direct replies)
fn reply_summary(id: String) -> ReplySummary { count: u32, recent_authors: Vec<ProfileView> /* ≤ 3, newest first, distinct */, last_ts: i64 }

// Notifications
NotificationKind gains GroupMessage                   // "added you to a group"; post = None
NotificationView.priority: NotificationPriority { High /* Reply, Mention, Quote */, Medium /* Follow, InviteAccepted, GroupMessage */, Low /* Like, Repost */ }
fn notifications_grouped(limit: u32) -> Vec<NotificationGroup>
NotificationGroup { id /* newest member's id */, kind, priority, actors: Vec<ProfileView> /* newest first, ≤ 5 */, actor_count: u32, post: Option<PostView>, ts /* newest */, read /* all read */ }

// Group chats
fn create_group(name: String, members: Vec<String>) -> GroupView   // members within my 2 hops (or correspondents), not blocked; ≤ 31 + me
fn group_add(group_id, members: Vec<String>)  fn group_remove(group_id, members: Vec<String>)   // admins (0.6; see below)
fn group_rename(group_id, name)  /* admins */  fn leave_group(group_id)   // the owner leaving hands the group on (PROTOCOL.md); the chat stays, read-only
fn delete_group_chat(group_id)                         // 0.7: only once out of it; removes it from this phone for good (late copies are not stored again)
fn groups() -> Vec<GroupView>                          // current and former groups, most recent first
fn group_messages(group_id, limit: u32) -> Vec<GroupMessageView>   // oldest first; marks read
fn send_group_message(group_id, text) -> GroupMessageView
GroupView { id, name, members: Vec<ProfileView> /* join order */, admin: String /* feed id of the owner */, last_text: Option<String>, last_ts: Option<i64>, unread: u32, i_am_member: bool,
            // 0.6
            admins: Vec<String> /* besides the owner, longest-serving first */, my_role: GroupRole { Owner, Admin, Member, None },
            description: String, photo: Option<GroupPhotoView>, settings: GroupSettingsView,
            can_send: bool, can_add: bool, can_edit: bool, uses_06: bool /* roles/info/settings in use: 0.5 apps see it differently */,
            // 0.7: why I'm out of it ("You left" / "You were removed"), None while a member
            exit: Option<GroupExitKind { Left, Removed, Out }>, removed_by: Option<ProfileView>,
            added_by: Option<ProfileView> /* who added me */ }
// 0.6 roles, info and settings (each is a group message; see PROTOCOL.md "Group chats")
fn group_promote(group_id, members: Vec<String>)            // owner only
fn group_demote(group_id, members: Vec<String>)             // owner; an admin may demote only themselves
fn group_transfer_ownership(group_id, to: String)           // owner only; the old owner stays an admin
fn group_set_description(group_id, description: String)     // ≤ 300 chars, "" clears; admins (everyone if members_can_edit)
fn group_set_photo(group_id, photo: Option<ChatMediaInput>) // kind 0 (image); encrypted like a chat photo
fn group_set_settings(group_id, settings: GroupSettingsView) // admins only
GroupPhotoView { hash: String /* chat_media(hash) / fetch_chat_media(hash) */, preview: Vec<u8> /* tiny inline image */, width: u16, height: u16 }
GroupSettingsView { members_can_add: bool, members_can_edit: bool, admins_only_send: bool /* announcement mode */ }
// Permissions: group_add needs can_add, group_remove an admin (only the owner removes admins; nobody removes the owner),
// group_rename can_edit, send_group_message / chat_send of a message can_send (reactions, edits and unsends always go).
GroupMessageView { id, author: ProfileView, from_me, text: Option<String>, event: Option<String> /* "Maya added Kenji", "You created the group “x”", "Kenji left" */, ts }

// Calls (1:1)
fn call_start(feed: String, video: bool) -> String /* call_id */
fn call_accept(call_id: String, video: bool)  fn call_decline(call_id)  fn call_end(call_id)
fn call_set_muted(call_id, muted: bool)  fn call_set_camera(call_id, on: bool)
fn call_send_audio(call_id, pcm: Vec<i16>)            // callSendAudio(String, List<Short>) — 960 samples, 48 kHz mono
fn call_send_video(call_id, frame: Vec<u8>, keyframe: bool, ts_us: i64)   // one H.264 access unit (Annex B)
fn call_request_keyframe(call_id)
fn set_call_media_listener(listener: CallMediaListener)
callback CallMediaListener {
  fn on_audio(call_id: String, pcm: Vec<i16>)         // onAudio(String, List<Short>) — every 20 ms while Active
  fn on_video(call_id: String, frame: Vec<u8>, keyframe: bool, ts_us: i64)   // in order
  fn on_bitrate_hint(call_id: String, kbps: u32)      // 300–1200
  fn on_keyframe_request(call_id: String)             // produce a keyframe now (peer lost sync / frames dropped)
}
fn call_stats(call_id) -> CallStats { rtt_ms: u32, loss_pct: f32, jitter_ms: f32, audio_kbps: u32, video_kbps: u32 /* receive rates */, direct: bool }

// Group calls (a mesh of 1:1 calls sharing a session)
fn call_new_session(group_id: String) -> String    // 24 hex: first 8 bytes of the group id ‖ 4 random bytes; I must be a member
fn call_start_session(feed: String, video: bool, session: String) -> String /* call_id */
fn call_probe_group(group_id: String) -> Option<LiveGroupCall>   // 0.4: asks the other members (hop/callq/1, ≤ ~6 s)
  LiveGroupCall { session: String, video: bool, participants: Vec<String> /* feeds in the call, never mine */ }

HopEvent gains:
  ProfilesChanged { feeds: Vec<String> }
  ImageReady { hash: String }
  GroupsChanged { group_id: String }
  CallState { call_id, peer: String, state: CallState, video: bool, remote_muted: bool, remote_camera_on: bool, session: Option<String> /* group call */ }
CallState = Outgoing | Ringing | Incoming | Connecting | Active | Ended { reason: String }
  // Kotlin: sealed class CallState (Ended is a data class); the event is HopEvent.CallState with `state: uniffi.hop.CallState`
  // reasons: "hangup" (I ended), "ended" (peer ended), "declined", "busy", "no answer" (caller, 45 s),
  //          "missed" (callee: caller gave up or 45 s), "unreachable", "refused", "connection lost",
  //          "not following" (0.4, both sides: a 1:1 call between people who don't follow each other;
  //          the callee gets only this Ended event, never Incoming)
```

Calls: one live call per node (a second `call_start` fails; offers during a call
get Busy), except that the legs of one group call (same session) may be live
together. A group-call leg, outgoing or incoming, is only allowed with someone
who, like me, is a current member of the group the session names, in a group of
at most 4; anything else fails with `Invalid` or is refused without ringing. `call_start` fails with `Invalid` for feeds outside my replication set
or blocked; incoming calls from such feeds are refused without ringing. An incoming
one-to-one call (no session) also needs mutual follows (I follow the caller and the
caller follows me); otherwise it is refused without ringing and ends "not following"
on both sides (group-call legs are exempt: membership is the check). Media
flows once the state is `Active`; audio/video sent before is dropped. The media
listener is called from a dedicated thread per call.

Implementation notes and deviations from the original 0.2 draft:

- Wire compatibility: 0.2 content (posts with images, profiles with photos,
  group messages) is carried inside the 0.1 `Dm` content variant as an
  extension envelope, not as new content variants — 0.1 rejects unknown
  variants, which would break chains. See PROTOCOL.md "0.2 extension content".
- Group ids are 16 bytes derived from the admin key and a random salt
  (`blake3("hop/group/1/id" ‖ admin ‖ salt)[..16]`), so a `Create` cannot be
  forged for someone else's group.
- `CallMediaListener.on_keyframe_request` is an addition: the core asks the
  app's encoder for a keyframe (the peer's request, or after the sender
  dropped frames under congestion).
- `NotificationKind.GroupMessage` is emitted once per group, when someone adds
  me (creates the group with me in it, or adds me later); ongoing group
  messages are counted in `GroupView.unread`, like DMs.
- Pubs (`hop-pub`) fetch and serve every image of the feeds they replicate,
  with their own cache limit (`--image-cache-mb`, default 2048).

### Chat (0.4)

A chat id is the peer's feed id (`@…`) for a private chat or the group id (32
hex chars). Groups and private chats share one timeline API; the 0.3 calls
(`messages`, `send_message`, `group_messages`, …) still work.

```
fn chat_messages(chat: String, limit: u32) -> Vec<ChatItemView>   // oldest first, resolved; marks read (+ Seen)
fn chat_send(chat: String, input: ChatSendInput { text, reply_to, media: Vec<ChatMediaInput>, shared_post_id })
    -> ChatItemView                                                // plain text goes out in the 0.3 format
fn chat_react(chat, message_id, emoji)    // "" removes; one per person
fn chat_edit(chat, message_id, text)      fn chat_unsend(chat, message_id)
fn chat_media(hash) -> Option<Vec<u8>>    // decrypted, if on this phone
fn fetch_chat_media(hash)                 // ImageReady { hash } follows
fn chat_previews() -> Vec<ChatPreview { chat, last_text, last_ts, unread, last_tick,
                                       // 0.6, for the inbox line ("You: …", "Aria: 🎤 Voice message 0:12"):
                                       last_kind /* PREVIEW_TEXT 0 | PHOTO 1 | VOICE 2 | POST 3 | EVENT 4 | REMOVED 5 | ATTACHMENT 6 */,
                                       last_from_me, last_author /* short name, "You" */, last_media_count,
                                       last_duration_ms, last_post_author }>
fn chat_unread_total(exclude: Vec<String>) -> u32   // 0.6: sum of previews' unread, cheap (only chats
                                                    // with unread rows are resolved); exclude: muted chat ids
fn chat_item_receipts(chat: String, item_id: String) -> ChatReceipts   // 0.6, my messages only (message info)
fn set_read_receipts(on: bool)  fn read_receipts() -> bool       // default on (0.4.1+), mutual
fn chat_forward(chat, message_id, to: Vec<String>) -> Vec<ChatForwardResult { chat, error: Option<String> }>
    // 0.7: re-sends a message (text, photos, voice, shared post) as mine to ≤ 20 chats, labelled
    // "Forwarded"; refuses events, nudges, Jam invites and removed messages; media must be on this phone
fn set_chat_hidden(feeds: Vec<String>)   // 0.7: the app's local block list; every chat view (thread,
                                         // preview, unread, group last message) leaves them out alike. Memory only.
fn voice_note_max_ms() -> u32   fn chat_media_max_bytes() -> u32
fn chat_typing(chat: String) -> u32   // 0.7: "I'm typing" to the chat's connected people (ephemeral
                                      // `Typing` frame; returns how many it reached). The app calls it
                                      // at most every 3 s while typing, only with its typing setting on;
                                      // others get HopEvent::Typing { chat, from_feed } and let it lapse ~6 s

ChatItemView { id, author, from_me, ts, text?, event?, reply: Option<ChatReplyView>,
               media: Vec<ChatMediaView>, shared_post: Option<SharedPostView { …, in_network, held }>,
               edited, removed, reactions: Vec<ChatReactionView { emoji, author }>,
               tick: Option<ChatTick { Pending | Sent | Delivered | Seen }>,
               seen_by: u32 /* 0.6: my group messages, members who read it */,
               forwarded: bool /* 0.7 */,
               app_card: Option<u8> /* chat lane: a card of this kind (30-39) */,
               apps: Vec<ChatAppView { author_feed, from_me, ts, seq, kind, data,
                                       tick: Option<ChatTick>, delivered_to: Vec<String>, recipients: u32 }> /* its app records */ }
    // 0.9.1: my records (game moves) carry a tick like a message at the same seq, the
    // recipients whose phones hold them, and how many recipients there are (None/empty/0 for
    // others' records). Nothing on the wire changes.
fn chat_card_send(chat, kind: u8 /* 30-39, 60-69 */, text: String, data: Vec<u8>) -> ChatItemView
    // chat lane: plain text for older apps (0.3 format), then a card record naming it
fn chat_app_send(chat, target: String, kind: u8 /* 30-49, 60-79 */, data: Vec<u8>)   // a move, an edit
HopEvent::ChatApp { chat, from_feed, kind, target, data }   // a record from someone else arrived
ChatReceipts { tick, sent_at: i64, seen, delivered, waiting: Vec<ChatReceiptView> }
ChatReceiptView { person: ProfileView, delivered_at: Option<i64>, seen_at: Option<i64> }  // ms, if recorded
```

Group ticks (0.6): `Seen` once every current member has read the message
(`SeenGroup` receipts, PROTOCOL.md "Delivery ticks and read receipts");
`seen_by` counts the members who have. A private `Seen` never counts for a
group and a `SeenGroup` never for a private chat. `chat_messages` on a group
sends `SeenGroup` to the authors of the unread messages.

Unread (0.7): a group I am out of (left, removed) counts 0 in `chat_previews`,
`GroupView.unread` and `chat_unread_total`, however its rows are flagged (a
restore replays its history unread). `chat_messages` marks every unread row
of the chat read, including ones its timeline does not show.

Ticks change without a new message: `MessagesChanged` / `GroupsChanged` fire
when a peer's acknowledged position of my feed moves. An empty `with_feed` /
`group_id` means "any chat may have changed" (0.7: sent when the event pump
falls behind and drops events), so open threads reload too. See PROTOCOL.md
"0.4 chat bodies". Records live in `hop-core/src/chat.rs` (not `types.rs`).

### Friends and nudges (0.6)

A friend is a mutual follow; see PROTOCOL.md "Friends and nudges".

```
fn friends(feed) -> Vec<Profile>             // mutual follows of feed (empty when unknown)
fn friends_count(feed) -> Option<u32>        // None unless feed is me or within 1 hop
fn friend_requests() -> Vec<Profile>         // follow me, I don't follow back (no pubs), newest first
fn friend_requests_sent() -> Vec<Profile>    // I follow, they don't follow back
fn friends_timeline(limit, before_ts) -> Vec<Post>   // Home "Friends": me, friends, requests I sent
fn nudge(feed) -> i64                        // friends only, once an hour (or a nudge-war reply); returns ts
fn nudge_with(feed, kind: u8 /* 40-49 */, data) -> i64   // chat lane: a nudge plus a record with its kind
fn last_nudge_sent(feed) -> Option<i64>      fn nudge_interval_ms() -> i64
fn nudges_with(feed, limit) -> Vec<NudgeView>   // #99: our newest nudges, oldest first; marks nothing read

HopEvent::Nudged { from_feed, ts }           // a new nudge from a friend
NotificationKind::FriendAccepted             // a Follow from someone I had already followed
ChatItemView.nudge: bool                     // a nudge row (no text)
```

Android: `data/Friends.kt` holds `FriendRules` (state: None / Requested /
Incoming / Friends; labels Add friend / Requested / Accept / Friends),
`NudgeRules` and `FriendPrefs` (DataStore `hop_friends`: declined feeds, last
nudge alert per friend). Lists: `ui/profile/FriendsScreen.kt` (route
`follows/{feed}/{friends|requests|sent}`). Nudge alerts:
`service/NudgeNotifications.kt`, "Nudge back" handled by `MessageActionReceiver`.

### Polls (0.4)

```
fn post_poll(question: String, options: Vec<String>, duration_secs: u32) -> PostView  // 2..=4 options, 5 min..=7 days
fn vote_poll(post_id: String, choice: u8) -> PostView                                // latest vote counts; refused once ended
PostView.poll: Option<PollView { question, options: Vec<String>, counts: Vec<u32>, total_votes: u32,
                                 closes_at: i64 /* unix ms */, ended: bool, my_vote: Option<u8> }>
```

A poll is a plain post (readable on every version) plus a `Poll` extension
message; votes are `PollVote` extension messages. When `poll` is set, show
`poll.question` instead of `text` (the plain-text version). See PROTOCOL.md
"0.4 polls" for the wire format and why older apps and pubs keep replicating.

### Jam (listen and watch together)

```
fn jam_start(chat: String, title: String) -> JamView        // opens a room (I am its first host), posts the invite
fn jam_join(chat: String, message_id: String) -> JamView    // from an invite in that chat; blocks ≤ ~30 s
fn jam_invite(chat: String)                                  // posts my room's invite to another chat
fn jam_command(command: JamCommand)                          // Add { tracks, play_next } | Remove { item } | Move { item, to }
                                                             // | Select { item } | Play | Pause | Seek { position_ms }
                                                             // | Next | Prev | Ended { item }
fn jam_chat(text: String)                                    // ≤ 300 chars, never stored
fn jam_leave(end_for_everyone: bool)                         // a host hands over unless ending
fn jam_set_control(mode: JamControlMode)                     // host: Everyone | HostOnly | Chosen
fn jam_grant_control(member: String, granted: bool)          // host: a feed id; counts in Chosen
fn jam_make_host(member: String)                             // host: hand the room over and stay
fn jam_current() -> Option<JamView>    fn jam_chat_log() -> Vec<JamChatLine>

JamView { room, chat, title, host: ProfileView, am_host, members: Vec<ProfileView>,
          queue: Vec<JamTrackView { id, video_id, title, artist, duration_ms, added_by }>,
          current: Option<u32>, playing, position_ms, at_ms /* this phone's clock */, rev, connected,
          control: JamControlMode, controllers: Vec<String> /* feed ids */, can_control /* me */,
          personal /* not tied to a chat (#92) */ }
JamChatLine { id, author: ProfileView, from_me, text, ts }
ChatItemView.jam: Option<JamInviteView { room, title, host: ProfileView, ended, joined }>
HopEvent::JamChanged { jam } | JamChat { line } | JamEnded { room, chat, reason: "left"|"ended"|"lost" }
        | JamInvited { chat, message_id, from, title }       // ring like a call
        | FriendsJamsChanged                                  // #92: read friends_jams again
fn jam_start_personal(title, friends_can_join: bool, show_to_friends: bool) -> JamView   // #92
fn friends_jams() -> Vec<FriendJamView { room, host, title, track, playing, listeners,
                                         can_join, joined, started_ms, active_ms }>
fn jam_join_friend(host_feed: String) -> JamView             // only a friend, only with can_join
// #130: links and private Jams
fn jam_share_link(fresh: bool) -> String     // "hopj1.…" for my room; the same until `fresh`
                                             // (the old one stops); public rooms only, and only
                                             // with control or in a Jam that lets friends join
fn jam_link_preview(code: String) -> JamLinkPreview { room, title, from: ProfileView, friends, joined }
fn jam_join_link(code: String) -> JamView    // asks the sharer's phone; befriends it; ≤ ~60 s
JamCommand::SetPrivate { on }                // a mode: who has control
JamView.is_private, JamView.can_share, JamInviteView.is_private /* private, and I haven't been in it */
```

Links (#130, `jam_links.rs`): a link names the room, its sharer and a random
id, signed by the sharer, and holds no room token, so it can be turned off:
opening one sends the id to the sharer's phone as an invite accept, and that
phone (`jam_link_knock`, on `NetEvent::InviteKnock`) checks its own list of
links (meta `jam.links`, the last 16 as `room ‖ id ‖ live/ended/closed`) against the room
it is in, then befriends the opener and sends the room's card to their
private chat, or declines with a reason. A private room (`Mode::Private`) is
hidden from `friends_jams` and chat cards for anyone who hasn't been in it,
and members refuse new people except those their own phone invited while it
was private (`Net::jam_allow`). A relay record of a room I'm not in clears
that room's cached card check, so cards change within seconds.

Discover reads `HopBackend.liveJams()` (`social.hop.jam.LiveJams`): friends'
joinable personal Jams plus the live Jam of each of my groups. A personal one
joins with `JamManager.join("", hostFeed)`; `startJam("", title)` starts one.

One room per phone. From 0.9 no phone owns a room (#90): every change is a
signed event (`hop_proto::jam_room`), every member keeps the room's events in
memory and folds them with the same rule, so all members hold the same room,
the same host (the designated one while present, else the earliest-joined
member still there) and the same control policy, which every phone enforces
on every event. `hop_net::jam_mesh` links the members to each other
(`hop/jam/3`), floods new events, marks silent members gone and bridges 0.8
phones; `hop_net::jam` is the 0.8 host/member engine, still used for rooms a
0.8 phone hosts. The core posts my own events to my feed sealed with the room
key (`Content::JamRelay`, read back by tag with `Store::messages_of_kind`), so
pubs carry them and a phone joining late or coming back gets the room from
any member or from feeds. The room's chat stays in memory only; the app may
save the chat transcript locally when the person asks. Rust-only for tests:
`jam_vanish` (drop out like a phone that dies). The expected position at time `now`
is `position_ms + (now − at_ms)` while `playing`. Wire format: PROTOCOL.md
"Jam". Rust-only for tests: `jam_join_with_token`.

On Android, `social.hop.jam` holds the app side: `JamManager` (one per app, in
`AppContainer`: the room, its chat, the open/minimized state, ringing and
"Save chat?"), `JamLinks`/`JamParsers`/`JamResolver` (pasted links to YouTube
videos, on the phone, through `SafeFetcher`; Spotify and Apple Music tracks
are matched with a YouTube search), `JamQueue` (the host's rules in Kotlin,
for demo mode and tests) and `JamLog` (saved chats, a JSON file in app
storage). `ui/jam` has the screen (with Zen mode: only the player, big),
the people sheet (control and "Make host"), the mini-player, the cards and the
player: one YouTube IFrame web view laid over the activity like the inline
player, over whichever surface shows it (`JamSlot`: mini-player thumbnail,
Jam screen, Zen, picture-in-picture), parked (sound only) in music mode,
which seeks when it drifts more than 1.5 s from the shared timeline. While the
app is not visible the player pauses on this phone only (YouTube's embed may
not play unseen); leaving the app while a Jam plays enters picture-in-picture
instead (`JamPip`; a call's picture-in-picture comes first). The player
opens split (player on top, Up next / Chat / People below) and folds into a
full player over a peek bar; that move and its slide to the mini-player
follow BitChord's motion (`JamSheetMotion`); shuffle is an edit to the shared
queue that can be turned back (`JamShuffle`). `JamTempo` looks up the playing
song's BPM on Deezer's public API (`search?q=`, then `track/{id}`), sending
only its title and artist, for the head-bob; only while in a Jam, once per
track. Jam needs no store migration and no Hello flag.

Suggestions and the Jam library (0.10, #125; after BitChord's radio and
autoplay, GPL-3.0): `JamRadio` asks YouTube's watch-next for a seed's radio
(`youtubei/v1/next`, `RDAMVM<id>` on music.youtube.com for songs, `RD<id>` plus
related videos on www.youtube.com for videos), on the phone that shows the
list, kept 30 minutes per seed; a failure or an unreadable answer hides the
section. Keep it going (`JamKeepGoing`, `JamAutoplay`) needs nothing new on the
wire: the switch is a Jam chat line starting with U+2063 (older apps show it as
chat; a line from someone without control is ignored), and the phone acting
for the room (`amHost`, which every phone agrees on, hostless Jams included)
adds three radio videos when one is left, while playing and someone is in it.
Those tracks' artist ends with U+2063, which draws the spark. `MusicLibrary`
keeps saved videos, playlists and the last 200 played in a JSON file in
app storage (`music_library.json`), like `JamLog`: hop-store isn't in any
backup (backup words rebuild from feeds), so a store table would add a
migration and nothing else. Imports read `browse VL<id>` and its continuations.
A playlist goes into a chat as card 35 (PROTOCOL.md, App records).

### Photo posts and the photo archive

```
fn post_photo(text: String, images: Vec<ImageInput>) -> PostView   // 1..=4 images; post + Photo marker
PostView.is_photo: bool      // shared with post_photo; false for a text post with images attached
ProfileView.photos_count: u32   // of posts_count, the photos; the app shows Photos and Posts (posts_count - photos_count) apart
PostView.album: Option<String>                                        // the album the author put a photo in
fn set_photo_album(id: String, album: Option<String>)                 // my own photo; None or blank = no album; ≤ 30 chars, ≤ 12 albums
fn rename_photo_album(from: String, to: String)                       // relabels its photos
fn delete_photo_album(name: String)                                   // photos stay, outside any album
fn photo_albums(feed: String) -> Vec<AlbumView { name, count }>       // newest photo's album first
fn album_photos(feed: String, album: String, limit: u32, before_ts: Option<i64>) -> Vec<PostView>
fn set_profile_grid(style: u8)                                        // how others see my media grid; publishes only on change
fn profile_grid(feed: String) -> Option<u8>                           // feed's choice; None = not published (use the default)
fn archive_post(id: String)                  // my own live post; hides it from profiles, timelines, search on phones that understand it
fn unarchive_post(id: String)                // brings it back
fn archived_posts(limit: u32, before_ts: Option<i64>) -> Vec<PostView>   // mine, newest first; the other lists never include them
```

`posts_by`, `replies_by`, `likes_by`, `home_timeline`, `network_timeline`,
`search` and `ProfileView.posts_count` leave archived posts out; `thread(id)`
still resolves one. Archiving is an `Archive` extension message, so it reaches
other phones by replication and older versions simply keep showing the post.
See PROTOCOL.md "Photo archive".

### Profile (profile lane)

```
fn set_profile_links(links: Vec<ProfileLinkView { url, title }>)      // ≤ 10; https/http/mailto/upi; title ≤ 40; [] clears; publishes only on change
fn profile_links(feed: String) -> Vec<ProfileLinkView>                // feed's latest list, in order
fn set_birthday(date: Option<BirthdayView { day, month }>)            // sealed to my friends; None stops sharing; publishes only on change
fn birthday(feed: String) -> Option<BirthdayView>                     // mine, or a current friend's who shares it
fn friend_birthdays() -> Vec<FriendBirthdayView { feed, day, month }> // current friends', for reminders
fn set_profile_private(private: bool)        // #76: photos shared from now on are sealed to my friends; publishes only on change
fn profile_private(feed: String) -> bool     // anyone can tell; only friends open the photos
fn sealed_photo_count(feed: String) -> u32   // their private photos here that I can't open
```

Groups by link and public groups (#68, #97; `group_links.rs`, `public_groups.rs`):

```text
fn create_group_invite_link(group_id, approval, expires_ms, max_uses) -> GroupInviteLinkView // admins; replaces the old link
fn group_invite_link(group_id) -> Option<GroupInviteLinkView>
fn revoke_group_invite_link(group_id)
fn group_link_preview(code) -> GroupLinkPreview          // name, size, who shared it, my state; verifies the signature
fn join_group_by_link(code) -> GroupJoinState            // Member (no approval, an admin's phone said yes) or Requested
fn cancel_group_join(group_id) / pending_group_joins()
fn group_join_requests(group_id) / approve_group_join(group_id, feed) / decline_group_join(group_id, feed)
fn set_group_public(group_id, public) / group_public(group_id) -> bool   // admins; lists the open link (makes one, with approval, if none)
fn public_groups(limit) -> Vec<PublicGroupView>          // listed by friends and friends of friends, newest first
fn popular_with_friends(limit, refresh: bool) -> Vec<PopularPostView>   // posts friends liked or reposted lately, best first:
                                                         // engagement weight halves each day, posts already shown step aside
                                                         // for a day, close scores rotate every 15 min, and when friends are
                                                         // quiet it widens to friends of friends at half weight.
                                                         // refresh = a deliberate pull-to-refresh: steps past what is on
                                                         // screen. A quiet reload returns the same list.
fn friends_online() -> Vec<ProfileView>                  // friends connected to this phone now
```

Events: `GroupJoinRequested { group_id, group_name, from }` reaches admins.

Friend keys (`profile_lane.rs`): `friend_epoch()` picks the epoch to seal
with (rotating when a holder is no longer a friend); `sync_friend_keys_soon()`
runs on start, after a restore, after `follow`, and when ingested follows,
unfollows or blocks may have changed my friends. The app keeps the year and
the reminder settings on the phone; reminders are local notifications.

Records: PROTOCOL.md "Profile records". The app recognises sites from the
address (GitHub, LinkedIn, …) with bundled icons, and opens links in its
in-app browser (http upgraded to https).

### Karma

```
fn karma(feed: String) -> KarmaView { feed, total: u64, tier: KarmaTier, breakdown: Vec<KarmaLine { kind: KarmaKind, count: u32, points: u64 }>,
                                      received_total: u64, today_points: u64, next_tier: Option<KarmaTier>, points_to_next: u64 }
fn karma_many(feeds: Vec<String>) -> Vec<KarmaBrief { feed, total, tier }>   // lists; ≤ 500, in order, bad ids skipped; cached until the store changes
fn my_post_limit() -> u32                 // longest post I may write, from my tier (the composer counts against it)
fn post_limit_for(feed: String) -> u32    // the same for someone else, from the karma this phone can see
KarmaTier = Bronze (0) | Silver (100) | Gold (500) | Platinum (2 000) | Diamond (10 000)
Post length by tier: Bronze 500 | Silver 750 | Gold 1 000 | Platinum 1 500 | Diamond 2 000. Enforced on publish only;
a receiver takes any post up to the one global limit (PROTOCOL.md, "Long posts").
KarmaKind = TextPost | MediaPost | Reply | Like | Share | ActiveDay | Friend | ProfilePhoto | Name
          | LikeReceived | ReplyReceived | ShareReceived | InvitedFriend
HopEvent gains KarmaChanged { total, previous, tier, previous_tier }   // my total moved (my action, or someone acted on my posts)
```

No wire format: every phone computes everyone's karma with the same rules from
the public signed messages it holds (`hop_store::karma`, rules in its module
docs), so my own number is exact and far feeds' are partial, like their like
counts. Doing (capped per UTC day of the message's own `ts`): text post +3 (5),
media post +4 (3), reply +2 (10), like +1 (20), repost or quote +1 (5; first
share of a post only), active day +2; new friend +10 once per pair ever (both
have followed each other at some point), name +5 and photo +5 once ever,
invited a friend +15 (3 a day) for each person whose first `Joined` names one
of my invites and who is my friend (PROTOCOL.md "Joined by invite").
Received on my live posts: like +2, reply +3, repost or quote +4, first of each
kind per person per post, at most 60 per post. Nothing for actions on one's own
posts; unlikes and deletes take points back. Migration 13 adds `karma_firsts`
(first follow of each feed, first name and photo per author; since the
invite rule also every `Invite` nonce and `Joined` claim, with no new
migration), filled on ingest and once from history (`karma_backfill_v2`), so
pre-karma activity counts.

### Pubs (0.2)

```
// Free functions (Kotlin: uniffi.hop.*)
fn parse_invite(code: String) -> InviteInfo { inviter: String, is_pub: bool }
fn parse_pubs_json(text: String) -> Vec<DefaultPub { name, invite, feed }>   // strict; errors on anything off
fn baked_default_pubs() -> Vec<DefaultPub>                                    // the repo's pubs.json at build time

// HopNode
fn join_pub(feed: String)          // open pubs: join by node id
fn remove_pub(feed: String)        // stop using it; never chosen automatically again
fn pubs_info() -> Vec<PubInfo { feed, name: Option<String>, auto: bool, connected: bool }>
fn pubs() -> Vec<String>
fn pub_directory() -> Vec<String>  // pubs listed by my configured pubs
fn set_auto_pubs(on: bool)  fn auto_pubs_enabled() -> bool   // default on, persisted
fn maintain_pubs_now()             // run directory/auto-pub maintenance now (tests)
fn own_fork() -> Option<u64>       // my feed forked: another machine runs my identity
```

Default pubs come from `pubs.json` at the repository root
(`{"version":1,"pubs":[{"name","invite"}]}`), baked into the core and
refreshed at most daily from GitHub (app: `DefaultPubs`, with ETag; CLI and
`hop-pub`: cached in the data dir, `HOP_PUBS_URL` overrides the URL). The app
joins every default pub when an identity is created and on each start adds
newly listed ones; a default the user removed stays removed. Settings → Network & data → Pubs
shows Default, Auto and Added-by-you pubs. `hop-pub` joins the default pubs
unless `--no-default-pubs`. See PROTOCOL.md "Pubs" for joins, pinning and the
directory.

### Network health (0.4)

```
// HopNode
fn network_health() -> NetworkHealth {
    online: bool, peers: u32,
    following: u32,              // hop 1
    friends_of_friends: u32,     // hop 2 (pub follow edges ignored, as everywhere)
    pubs: Vec<PubHealth { feed, name: Option<String>, auto: bool, connected: bool,
                          last_sync_ms: Option<i64>,  // last finished sync round with that pub
                          my_seq: u64 }>,             // highest seq of my feed the pub is known to hold
    latest_post_seq: Option<u64>, latest_post_ts: Option<i64>,  // my newest post or reply
    latest_post_pubs: u32,       // pubs holding it (live connection or last recorded sync)
}
```

Cheap enough to poll every few seconds: one hop-graph query, two indexed post
lookups and one meta row per pub. When a pub finishes answering a Hello
(`NetEvent::SyncDone`) the core records the time and the seq of my feed it
holds in `meta` (`pub_sync:<feed id>`, 16 bytes), rewriting an unchanged
record at most once a minute. The app shows it in Settings → Network & data → How reachable am I.

Counts (likes, replies, reposts) are computed from the feeds this node holds, so
they are local views, as in any decentralized network.

Paging: every list taking `before_ts` returns items newest first by its own key,
reported as `PostView.sort_ts` — `min(ts, received_at)` for posts, the repost's
for reposts, the like's time for `likes_by`. Pass the smallest `sort_ts` of a page
as the next `before_ts` (`ts` alone is wrong for reposts and future-dated posts).

### Multi-device accounts (#126)

Design, records and the `hop/link/1` wire format: `MULTI_DEVICE.md`. One device holds the
account key and writes the account feed (the *main* device); linked devices have their own
keys and ask the main device to publish for them. The linking API, which a code or a QR
carries between the two devices:

```
// top-level (a new device has no node yet)
fn link_prepare(data_dir: String, code: String) -> LinkPreview { account, confirm_code }
    // new device: the main device showed a "hopd1." code; makes the device key, returns the digits
fn link_request_code(data_dir: String) -> LinkRequestView { code /* "hopr1.…" */, qr, expires_ms }
    // new device: the code this device shows for the main device to scan. Idempotent for 10 minutes
fn link_cancel(data_dir: String)
    // new device: stops the link_awaiting on that directory, in about a second; nothing if none waits

// HopNode
static HopNode.link(data_dir, code, name, kind: u8, config) -> HopNode
    // new device: dials the main device and blocks until it approves. kind: 0 phone 1 tablet 2 desktop 3 web
static HopNode.link_awaiting(data_dir, name, kind: u8, wait_ms: i64, config,
                             watcher: Box<dyn LinkWatcher>) -> HopNode
    // new device: waits to be dialed by a main device that scanned link_request_code's code.
    // One call per code, for its whole life: the endpoint it binds lives as long as the call,
    // so a shorter wait repeated would rebind it under a device that is dialing. link_cancel
    // is how the caller gets out before wait_ms.
fn link_code() -> String                      // main: a "hopd1." code to show; needs the network running
fn link_scan(code: String)                    // main: dials the device whose "hopr1." code was scanned
fn link_approve(device: String, history: u8 /* 0 none, 1 last 3 months, 2 all */, session: SessionView)
fn link_deny(device: String)
fn is_linked_device() -> bool
fn devices() -> Vec<DeviceView>               // main device first
fn device_revoke(device: String)  fn device_rename(device: String, name: String)
fn device_session(device: String, session: SessionView)
fn session_left_ms() -> Option<i64>           // linked: until this device signs itself out
fn app_used()  fn app_closing() -> bool  fn sign_out_device()
fn pending_requests() -> Vec<PendingRequestView>  fn retry_request(id)  fn discard_request(id)
fn handover_start(device: String)             // main: move the main role to a linked device
fn handover_cancel()  fn handover_target() -> Option<String>
fn handover_pending() -> bool  fn handover_force_activate()
```

Both link directions raise the same `HopEvent::DeviceLinkRequest { device, name, kind,
confirm_code }`, so one approval sheet and `link_approve`/`link_deny` finish either.
`link_scan` returns as soon as the scanned device answers and that event is out; the approval
and the history stream run on from there. Records:

```
LinkRequestView { code: String /* "hopr1." + base32, lowercase */, qr: String /* uppercase, for a
                  QR encoder's alphanumeric mode */, expires_ms: i64 }
LinkPreview { account: String, confirm_code: String /* six digits, also on the main device's sheet */ }
DeviceView { device, name, kind: u8, is_main, this_device, added_ms,
             last_active_ms: Option<i64>, session: Option<SessionView>, ends_ms: Option<i64> }
SessionView { max_age_days: u32, idle_days: u32, sign_out_on_close: bool }   // 0 days = no limit
PendingRequestView { id, created_ms, failed: bool, reason: Option<String>, summary }
callback LinkWatcher { fn on_dialed(account: String, confirm_code: String) }
    // new device: a main device scanned this device's code; show the digits to compare
```

Logging: on Android the core sends `tracing` output to logcat under the tag `hop`
(`adb logcat -s hop`); elsewhere the host program installs its own subscriber.

## Android

- Kotlin, Jetpack Compose, Material 3 as a base only — the visual language is Hop's own.
- `social.hop.data.HopBackend` interface mirrors the API above with app-side models;
  `FakeBackend` (rich, deterministic demo data, used by previews and UI tests) and
  `RustBackend` (wraps the uniffi `HopNode`).
- `HopService`: foreground service (`specialUse`) runs the node. Modes: Full relay
  (charging + Wi-Fi), Light sync (WorkManager every 15 min), Always on (opt-in).
- minSdk 26, targetSdk 35, ABIs arm64-v8a + x86_64 (emulator).

### Settings (`ui/settings`)

The top-level screen is the profile (opens Account), a search box, and short groups of
categories; each category is its own screen at `settings/{section}`
(`SettingsRoutes.SECTION`). Technical details live only under Advanced, so the other
screens stay in plain language.

```
Settings
├── Account            profile (name, photo, @handle) · Edit profile · Backup words · Delete account
├── Privacy & safety   Read receipts · [Link previews] · Who can call you · Muted words · Blocked accounts
├── Notifications      Notifications permission (13+) · Incoming calls full screen (14+) · Muted chats
├── Appearance         Theme (System / Light / Dark) · Colours (palette)
├── Network & data     Sync mode · Run in the background · Pubs (list, add, community pubs)
│                      · How reachable am I · Storage
├── Bookmarks, Drafts  open their lists directly
├── About & support    Version and updates · How Hop works · Credits (contributors) · Support (issues)
│                      · Privacy policy · Website · Source code · Licence · Host a pub
└── Advanced           This node (status, peers, feeds, messages, relay) · Node id · Developer (debug builds)
```

- Every row is built from `SettingsComponents.kt` (`SettingsHeader`, `SettingsNavRow`,
  `SettingsSwitchRow`, `SettingsChoiceRow`, `SettingsActionRow`, `SettingsValueRow`,
  `SettingsDestructiveRow`, `SettingsFootnote`, `SettingsWarningCard`): one padding, one
  type scale, hairlines between groups.
- `SettingsIndex` lists the categories and every row with search keywords; the search box
  filters it (`SettingsIndexTest`). A new row gets an index entry in the same change.
- The backup words sit behind a warning card, are masked and blurred until tapped, and the
  screen is `FLAG_SECURE` while they are shown.
- Credits come from `assets/contributors.json`, written by `scripts/contributors.sh` (bots
  and AI assistants removed) and refreshed by the release job before each build, with each
  person's GitHub picture bundled as `assets/contributors/<login>` (96 px). Nothing is
  fetched at runtime; without a bundled picture (F-Droid, a fresh checkout) the row shows
  the generated avatar.
- **Delete account** (Account): explains what happens, asks for the 24 backup words
  (typed, or from the password manager) and a typed "Delete", then calls
  `delete_account`, clears the app's own files and settings and restarts into onboarding
  (`AccountDeletion` state machine in `ui/settings/DeleteAccount.kt`).
