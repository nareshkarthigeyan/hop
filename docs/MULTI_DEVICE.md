# Multi-device accounts (#126)

Status: **design approved (11 Dec); implemented in phases (section 13).** One Hop account on several devices at once: the Android
phone and the desktop app (#127), with pairing, own-device sync and revocation, and with 0.9.x
apps and pubs still working (no flag day).

This document is written against 0.9.1 (`rel/0.9.1`). Record formats follow the conventions of
`PROTOCOL.md` (postcard, canonical encodings, extension envelope).

## 1. The problem today

- One ed25519 key per installation is the account key, the feed key and the iroh node key
  (`hop-net/src/lib.rs`: `SecretKey::from_bytes(&identity.seed())`). A feed id is dialable.
- Two devices with the same key register the same `EndpointId` with the iroh relay and with
  pkarr. The relay keeps one connection per id, so the two devices knock each other off, and
  peers reach whichever registered last.
- Worse, a feed is a **single-writer hash chain**: `seq` starts at 1, each message names `prev`.
  If two devices publish with the same key, both write some `seq = n` with different content.
  Every peer that sees both records a fork (`forks` table, `feeds.forked_at`) and from then on
  refuses everything from that feed except exact duplicates (PROTOCOL.md "Ingest", step 2).
  0.9.x apps and pubs do the same. A forked feed is dead for good: the account can never
  post again in a way anyone accepts. `restore_pending` exists only to stop this from
  happening after a restore.

So "the same key on two devices" is not just a relay problem. Any design in which two devices
can write the same feed while they can't see each other will, sooner or later, destroy that
feed.

## 2. Decision summary

1. **Every device has its own key.** On a linked device this key is its iroh node key, so
   devices never collide on the relay. The device that created (or restored) the account is
   the **main device**; it keeps the account key as its node key, so 0.9.x apps and pubs reach
   it exactly as today.
2. **The account secret never leaves the main device.** Linked devices are certified by the
   account: the main device publishes a signed **device list** (`Devices`, extension 60) in the
   account feed. Revocation is a new list without the device.
3. **The account feed keeps exactly one writer, the main device.** Everything public and
   everything that is account state (posts, likes, follows, blocks, profile, polls, private
   messages, group events …) stays authored by the account key in the account feed, so every
   app, 0.9.x included, verifies and shows it with no change. A linked device that wants to
   publish sends a sealed **request** to the main device, which publishes it.
4. **Linked devices read directly.** New senders seal private and group messages to the
   recipient's devices as well as its account (extra key slots). Messages a device can't open
   itself (from 0.9.x senders, or groups too big for extra slots) are **forwarded** to it by
   the main device, already opened, over the own-device channel.
5. **Own-device sync** runs over **device feeds**: each device (the main device included)
   writes a small ordinary feed of records sealed to the account's other devices: requests,
   results, forwarded messages, read state, settings. They travel over the existing sync
   protocol and are stored and relayed by pubs, so devices that are never online at the same
   time still sync.
6. **Any device can be the main device.** Nothing assumes the main device is a phone: an
   account created or restored on the desktop app makes the desktop the main device, and a
   desktop-only user (an iPhone owner: there is no iOS app) has every feature with no phone at
   all. Pairing works from any main device to any new device.
7. **The main role can move** (section 9.3) with a signed handover that can't fork the feed:
   the old main device stops writing before the new one starts.
8. **Linked sessions expire** (section 9.4): the user picks how long a link lasts and how long it
   may sit unused; the main device revokes on its side and the linked device wipes itself on
   its own, even offline.
9. **Later, optional (phase 6):** device-signed chat messages, so a linked device can send while
   the main device is off. The formats below leave room for it; it is deliberately not in the
   first release (section 13).

### 2.1 Why not share the account secret with linked devices?

This is the obvious alternative: pair over an encrypted channel, copy the seed, done.

- **It does not solve writing.** Both devices would sign the account feed and fork it the
  first time they both post while apart (section 1). To avoid that, the devices would need a
  lock ("only the holder of the pen writes"), which needs both online to hand over: the same
  availability as this design, plus a fork hazard whenever the lock logic or a clock is wrong.
- **Revocation is impossible.** A device that once held the seed holds the account forever. A
  stolen laptop can impersonate the account, read every private message ever sealed to it and,
  by publishing one message at the current `seq`, fork and kill the account. The only remedy
  would be a new account. With certified device keys, revoking a stolen laptop works: new
  apps stop trusting it and stop sealing to it.
- **The read key is the write key.** Private messages are sealed to `X(account)`, the X25519
  form of the ed25519 key, and that X25519 secret is the clamped `SHA-512(seed)[..32]` scalar,
  which is exactly the ed25519 signing scalar. Ed25519 signatures can be made from the scalar
  alone (the nonce prefix can be anything). So there is no way to give a device "only the
  power to read messages sealed to the account". Whatever can open a 0.9.x message to me can
  also sign as me. That is why linked devices get 0.9.x messages forwarded instead.
- What it would buy: old apps verify everything a linked device writes. The chosen design
  gets the same result by having the main device write.

### 2.2 Why not device-signed content everywhere (now)?

The other alternative: every device signs its own feed, and readers treat a certified device
feed as the account.

- **Old apps can't verify it.** A 0.9.x app does not know the certificate. It never
  replicates the device feed, so it sees nothing the desktop wrote: no posts, and no private
  messages. A 0.9.x friend would simply never get my desktop replies.
- **It touches every rule that uses an author.** About 850 lines in hop-store, hop-core,
  hop-net and hop-proto use an author or `me()`: follow graph and hop distance,
  "latest by seq wins" (follows, profiles, likes, reactions, edits, votes, links, privacy,
  birthdays), one like or vote per author, edits and unsends only by the target's author,
  group membership replay, karma, friend keys, calls, files, jam. With two feeds per account,
  "latest by seq" no longer orders an account's actions, and every one of these needs a
  cross-feed rule.
- **Revocation needs a cut-off in every index.** Content a device signed before it was revoked
  stays valid; content after the cut-off must be dropped from every index, which means
  re-indexing.
- What it would buy: a linked device can write while the main device is off. That matters
  most for chat, so phase 6 adds device-signed **chat messages only**, where the author rules
  are few (section 13), once the base is in place.

### 2.3 What this costs

- **A linked device writes only when the main device is reachable.** Its request travels as
  soon as both are online (directly, or through a pub when the main device comes back). The
  Android app's default sync mode is Always on, so a main phone is usually reachable within
  seconds; a main desktop is reachable while the app (or its tray icon) is running. In Light
  sync mode, with the main device off or out of signal, a linked device's posts and messages
  wait ("Sending when your phone is online", or "… your computer …"). Reading never waits: new
  senders seal to linked devices directly and pubs hold everything.
- **Losing the main device is losing the account,** exactly as today. The backup words restore
  it on a new main device; a linked device can't stand in for it. A planned handover (section 9.3)
  moves the main role to another device while both are at hand.

The comparison, in one table:

| | Share the seed | Device-signed everything | **Chosen: one writer + certified devices** |
|---|---|---|---|
| Fork risk on the account feed | yes, on any concurrent write | none | none |
| Revoke a stolen device | impossible | yes | yes |
| 0.9.x apps see linked-device content | yes, if no fork | no | yes (published by the main device) |
| Linked device writes with main off | yes (fork risk) | yes | no; phase 6 adds chat |
| Linked device reads with main off | yes | yes | yes (new senders); 0.9.x senders wait |
| Feed format and author rules | unchanged | every author rule changes | unchanged |
| New wire/record formats | pairing only | many | device list, sync records, DM v4, link ALPN |

## 3. Identity model

```
account key   A    ed25519, the existing identity. Feed id, account id, @handle, avatar seed.
                   Only on the main device. Node key of the main device.
device key    Dᵢ   ed25519, one per linked device, generated on that device, never leaves it.
                   Node key of that device and key of its device feed.
main sync key S    ed25519, generated by the main device, key of the main device's device feed.
                   Not a node key (the main device's node key stays A).
```

- **Who signs what.**
  - `A` signs the account feed: all public content and account state, private and group
    messages, and the `Devices` list.
  - `Dᵢ` signs its own device feed: own-device sync records (requests, read state, settings).
    In phase 6 also chat messages.
  - `S` signs the main device's sync feed: results, forwarded messages, settings, device names.
- **Sealing.** A message to an account is sealed to `A` and to every linked `Dᵢ` (section 6).
  `S` never needs to open anything: whatever is sealed for the main device is sealed to `A`.
- An installation is either a **main** installation (holds `A`, as today) or a **linked**
  installation (holds `Dᵢ` and knows `A`'s public key). The store records which; a linked
  store's `me()` is still `A` (the account), so "is this mine" keeps working, and it also
  knows its own device key.
- At most **4 linked devices** per account (keeps group slots and sync fan-out small).
- **Main is a role, not a platform.** Android and desktop builds run the same core, both can be
  main or linked. "Always on" for a desktop main device means the app or its tray icon is
  running (the desktop app keeps the node alive in the tray when its window closes, unless the
  user quits). Where this document says "the phone" it means "the main device" unless it
  says otherwise.

## 4. Records

All new feed records use the extension envelope with explicit indices, like the profile lane
(PROTOCOL.md "Profile records"): `Dm.envelope = 0x02 ‖ varint(index) ‖ postcard(body)`. This
document reserves **60 to 69** (the "device lane"; 50-59 is the profile lane, 80-82 jam). 0.9.x
decodes `Ext` 0-11 plus 50-55 and 80-82, so it keeps these as opaque `Dm` content: valid,
stored, relayed, chain intact, shown nowhere. A compat test pins this against a frozen copy of
the 0.9.1 decoder (`compat_devices.rs`).

### 4.1 Device list (extension 60), in the account feed

```
60 Devices {
    version: u8,                    // 1
    sync_key: [u8; 32],             // S, the main device's sync feed
    devices: Vec<DeviceEntry>,      // linked devices, ≤ 4, no key twice, none equal to A or S
    revoked: Vec<Revoked>,          // ≤ 64, newest first; older entries may be dropped
    caps: u32,                      // account-level capabilities, see below
}
DeviceEntry = { key: [u8; 32], added_ms: i64, kind: u8 }   // kind: 0 phone, 1 tablet,
                                                           // 2 desktop, 3 web, others = 0
Revoked     = { key: [u8; 32], last_seq: u64, at_ms: i64 }
caps        bit 0: understands DM envelope v4 and device slots   (set by every 0.10 main device)
            bit 1: accepts device-signed chat (phase 6)           (reserved)
```

- Published only by the main device, in the account feed, so its order is the account feed's
  `seq`. The **highest-seq** `Devices` record wins. No record means "single device, 0.9-style".
- **Device names are not in the public record.** Followers can see how many devices I have and
  when they were added, not that one is "Naresh's MacBook". Names and platforms travel sealed
  (`SyncItem::Names`).
- `Revoked.last_seq`: the highest `seq` of that device's feed the main device accepted. Sync
  records past it are ignored by every device, even if a stolen device keeps writing.
- A key that is revoked can never be listed again (relinking a machine makes a new key).
- Readers verify: canonical, limits, `version == 1`, distinct keys, no weak keys, `sync_key ∉
  devices`. An invalid record is ignored as a whole (the previous one stays in force).

### 4.2 Device feeds

Each device writes one ordinary feed: `Dᵢ` for a linked device, `S` for the main device. They
are normal hop feeds (`Message`, `seq`, `prev`, fork rules), so nothing about storage,
replication or verification is new. Their content is only:

```
61 DeviceSync { envelope: Vec<u8> }        // 1 ..= 12272 bytes
```

`envelope` uses the group envelope layout, version 1, HKDF info `hop/devsync/1/wrap`, sealed to
`A` (for the main device) and every current, unrevoked `Dᵢ`, the writer included. Like friend
key grants, the distinct info means it never opens as a group message or the reverse. Body:

```
SyncPlain = { account: [u8; 32], writer: [u8; 32], items: Vec<SyncItem> }   // ≤ 64 items

SyncItem =
  0  Request   { id: [u8; 16], created_ms: i64, ops: Vec<Op> }          // linked → main
  1  Result    { id: [u8; 16], outcome: Outcome }                       // main → all
  2  Opened    { msg: [u8; 32], author: [u8; 32], seq: u64, plain: Vec<u8> }  // main → linked
  3  ReadUpTo  { convo: Convo, sort_ts: i64 }                           // any → all
  4  Setting   { key: String, value: Vec<u8>, ts: i64 }                 // any → all
  5  Names     { names: Vec<(key: [u8; 32], name: String, kind: u8)> }  // main → all
  6  FriendKeys{ author: [u8; 32], keys: Vec<EpochKey> }                // main → linked
  7  Wipe      { device: [u8; 32] }                                     // main → one device
  8  Pubs      { pubs: Vec<PubEntry> }                                  // main → linked
  9  Session   { device: [u8; 32], policy: SessionPolicy, set_ms: i64 }  // main → all (9.4)
  10 SignedOut { device: [u8; 32], at_ms: i64 }                         // linked → main (9.4)
  11 Handover  { to: [u8; 32], account_seq: u64 }                       // main → all (9.3)
  // 12 ..= 31 reserved; an unknown item is skipped, the rest of the record still applies

Convo  = 0 Dm([u8; 32]) | 1 Group([u8; 16]) | 2 Notifications
Op     = 0 Publish(Content)                       // public or account content, may hold placeholders
       | 1 SendDm   { to: [u8; 32], body: ChatBody }
       | 2 SendGroup{ group: [u8; 16], body: GroupBodyOrChat }
       | 3 SealedPost(PrivatePhotoPlain)          // main seals with its friend epoch key
       | 4 AcceptInvite(String)                   // an invite code, accepted by the main device
       | 5 Birthday(Option<BirthdayDate>)
Outcome = 0 Done(Vec<[u8; 32]>)                   // published message ids, in op order
        | 1 Failed { op: u8, reason: String }     // ≤ 200 chars; earlier ops stay published
```

- **Who is believed.** A device opens a record only if its writer is `S` or an unrevoked `Dᵢ`
  of its own account (by the current `Devices`), and only up to `last_seq` for revoked ones.
  `Opened`, `FriendKeys`, `Names`, `Wipe` and `Pubs` count only from `S`, the main device. The
  main device is the account; a linked device must not be able to plant plaintext under
  someone else's message id.
- **`Opened` is checked against the network.** The receiving device must hold (or fetch) the
  raw message `msg`; author and seq must match. It then indexes `plain` exactly as it would
  have indexed the opened envelope (chat item, group event, DM), with the same rules
  (`from == author`, membership replay). The plaintext is the inner postcard body
  (`ChatPlain`, `GroupChatPlain`, `GroupPlain` or the v1 `{from, to, text}`) with its envelope
  version as the first byte.
- **Placeholders.** A linked device can't know the id of something before the main device
  signs it, yet follow-up content refers to it: a poll's `Poll{post}`, a photo's
  `Photo{post}`, a reply to my own not-yet-published post, an edit of my pending chat message.
  The device uses a placeholder id `blake3("hop/pending/1" ‖ request id ‖ op index)` wherever
  a `MsgId` is needed. Before encoding each op, the main device replaces every placeholder it
  has published (this request or an earlier one, kept 30 days) with the real id. Only typed
  `MsgId` fields are rewritten (`reply_to`, `root`, `quote`, `target`, `post`, `poll`, and
  chat `reply_to`/`target`), never bytes inside opaque data. An op whose placeholder is still
  unknown fails with `Failed`.
- **Idempotence.** The main device records executed request ids (`device_requests`), so a
  request seen twice (through two pubs, after a restart) is executed once and its `Result`
  republished.
- **Timestamps.** The main device publishes with `ts = clamp(created_ms, now − 7 days, now)`, so
  a post written on the desktop at 10:02 and published at 10:20 sorts at 10:02 (the timeline
  key is `min(ts, received_at)` anyway). Requests older than 30 days fail (`Failed
  "expired"`).
- **Size and batching.** A record stays ≤ 16 KiB like every message. Read marks and settings
  are coalesced: at most one such record per device every 30 s, newest value per key/convo.
  Forwarded messages go in batches of whatever fits.

### 4.3 DM envelope v4 (n slots)

The private-message envelope has exactly two slots (recipient, sender). Version 4 uses the
group layout so it can carry device slots:

```
envelope = 0x04 ‖ eph_pub[32] ‖ n[1] ‖ slot[48]·n ‖ nonce[12] ‖ body      // n padded to 2/4/8/16/32
wrap_key = HKDF-SHA256(salt = eph_pub ‖ X(party), ikm = X25519(eph, X(party)),
                       info = "hop/dm/2/wrap")
body     = ChaCha20-Poly1305(content_key, nonce, postcard(ChatPlain { from, to, body }),
                             aad = envelope[0 .. 34 + 48·n])
parties  = { to, to's devices, from, from's devices }
```

- Used **only when the recipient account has a `Devices` record** (so it runs 0.10+). To an
  account without one, the main device sends v1/v3 exactly as today and forwards a copy
  (`Opened`) to its own linked devices.
- Opening rules are unchanged: `from` must equal the containing message's author (the account),
  `to` must be me (the account) unless I am the author. A linked device opens its slot with
  its device key; "me" is the account.
- 0.9.x: `open` returns nothing for an unknown version, so the message stays valid but
  unreadable `Dm` content (as for v3 on 0.3). It is never sent to them anyway.

### 4.4 Group messages: device slots, no format change

The group envelope already has up to 32 slots, padded to 2/4/8/16/32, and readers trial-decrypt
every slot. A 0.10 sender adds slots for devices with no new version:

1. every member account (required, as today), the sender included;
2. the sender's own linked devices;
3. other members' linked devices, ordered by (account, device key), while the total is ≤ 32.

0.9.x members ignore slots that aren't theirs. Devices that didn't fit get the message from
their own main device as `Opened` (section 6.2). A group of up to about 12 members with a few
devices each fits entirely; for groups of 17 to 32 parties the padding to 32 already happens
today, so the extra slots cost nothing.

### 4.5 Link codes and the link protocol `hop/link/1`

```
code     = "hopd1." ‖ base32(postcard(LinkCode))           // shown as text and as a QR code
LinkCode = { account: [u8; 32], code_id: [u8; 8], secret: [u8; 16],
             relay_url: Option<String>, expires_ms: i64 }
```

New ALPN `hop/link/1` (0.9.x never serves it; only the main device of the same account is
dialed). One bi-stream, frames `u32be len ‖ postcard(LinkFrame)`, ≤ 1 MiB, canonical:

```
LinkFrame =
  0 Hello    { version: u16 (=1), code_id: [u8; 8], proof: [u8; 32], name: String, kind: u8 }
  1 Waiting                                              // main → new: approval is on screen
  2 Denied   { reason: u8 }                              // 0 declined, 1 expired/used, 2 too many devices,
                                                         // 3 busy, 4 bad proof
  3 Welcome  { devices: Vec<u8>,                         // the signed raw Devices message naming it
               account_head: u64, pubs: Vec<PubEntry>, history: u8, // 0 none, 1 90 days, 2 all
               policy: SessionPolicy }                   // 9.4
  4 History  (Vec<HistoryItem>)                          // ≤ 256 per frame; same shape as SyncItem::Opened
  5 HistoryDone { items: u64 }
  6 Ack      { upto: u64 }                               // new → main, flow control
  // main-role handover (9.3), on a connection between the main device and one of its linked
  // devices, dialed by the main device; the linked device checks the peer key is the account
  7 HandoverOffer { handover: Vec<u8>, head: u64 }       // old main → target: the signed raw Handover
                                                         // message, which is the account feed's head
  8 HandoverSeed  { seed: [u8; 32] }                     // old main → target, only after Ready
  9 Ready                                                // target → old main: holds the account feed
                                                         // up to `head` and the Handover record
  10 Have                                                // target → old main: seed stored, inactive
  11 Go                                                  // old main → target: seed deleted here; write
  12 Abort { reason: u8 }                                // either way, before Go only
  // the reversed flow (4.7), where the new device shows the code and the main device dials
  13 Offer { version: u16 (=1), proof: [u8; 32] }         // main → new, its first frame
  14 Me    { name: String, kind: u8 }                     // new → main, for the approval sheet

proof   = keyed_blake3(key = derive_key("hop/link/1/proof", secret), account ‖ device ‖ code_id)
confirm = u32_le(derive_key("hop/link/1/confirm", secret ‖ account ‖ device)[..4]) % 1_000_000
```

QUIC already authenticates both ends: the new device knows it reached `A` (the node id in the
code), and the main device knows the new device's key. `proof` shows the new device holds the
code. `confirm` is a 6-digit number shown on both screens, so a leaked code (a photographed QR)
can't be used by someone racing the real device without the user noticing. A code is
single-use, expires after 10 minutes, and the main device accepts at most 3 link attempts per
code and one pending approval at a time.

### 4.6 Sync protocol additions

```
Hello.flags & 16 = HELLO_FLAG_DEVICES   // "I understand device lists, device feeds and device peers"
```

- Set by 0.10+. Never changes what 0.9.x receives: no new frames are sent to peers without it.
- Peers with the flag resolve a connection from `Dᵢ` to its account `A` (by `A`'s latest
  `Devices`), for presence, receipts (`Seen`, `SeenGroup`), typing, and (phase 6) chat.

### 4.7 Link request codes (the new device shows the code)

A code is 160-odd characters, so whichever device shows it needs the other one's camera. When
the new device is a computer, it has no camera, and 4.5's direction leaves the user typing the
code by hand. So the roles swap: the **new** device shows a request code and the **main**
device, the phone with the camera, scans it and dials.

```
request     = "hopr1." ‖ base32(postcard(LinkRequest))     // shown as text and as a QR code
LinkRequest = { device: [u8; 32], secret: [u8; 16], relay_url: Option<String>, expires_ms: i64 }
```

The key in a request is the new device's node id, not an account; it is a separate type from
`LinkCode` so that neither can be dialed where the other is meant. There is no `code_id`: a
device has one outstanding request and its own node id names it, so a replaced code is a
replaced secret and an old code's proof simply fails. `relay_url` is a dialing hint and is
empty in practice: a request is minted to be shown, before the device has bound the endpoint
that would know an address, and that endpoint is listening by the time anyone can scan the
code, so discovery resolves it. The dialing side honours a hint if a code carries one.

The QR payload is the same code uppercased, which is what keeps a QR encoder in alphanumeric
mode (5.5 bits a character) instead of byte mode (8). Both cases parse.

```
offer    = keyed_blake3(key = derive_key("hop/link/1/offer", secret), device ‖ account)
rconfirm = u32_le(derive_key("hop/link/1/rconfirm", secret ‖ device ‖ account)[..4]) % 1_000_000
```

Both derive from their own contexts, so a secret can never be replayed from one direction as
the other's. `Offer` carries no account: QUIC authenticates the dialer and the main device's
node key *is* the account, so the new device takes it from the connection and checks `offer`
against it. A name is not in the request code either: it would bloat the QR and leak the
device's name to anyone who photographs it, so it comes in `Me` over the authenticated
channel.

```
new device                                    main device
  shows hopr1.… and listens on hop/link/1
                                              scans it, dials the node id in it
                             ◄── Offer{proof} ──
  checks offer against conn.remote_id()
  shows the digits
                             ── Me{name,kind} ►
                                              raises the approval sheet with the same digits
                             ◄── Waiting ──────
                             ◄── Welcome ──────  on Link: publishes Devices, then history
                             ◄── History ──────
```

What is unchanged from 4.5, because everything from the approval on is the same code: a code
is single use and expires after 10 minutes, the 16-byte secret never crosses the network, the
6-digit number appears on both screens, there is at most one pending approval, and
`link_approve`/`link_deny` finish either direction.

A dialer that fails the `offer` check is answered `Denied{BAD_PROOF}` and the new device keeps
waiting for the one that can prove it, so somebody racing the real main device cannot end the
wait; `MAX_ATTEMPTS` (3) of those and the code is spent. (4.5 claims the same cap for the
forward direction, where nothing counts attempts: a wrong proof there is simply refused as
often as it is tried, within the code's 10 minutes.)

## 5. Finding an account's devices; presence

- **Addresses.** Every device publishes its own node id through the usual discovery (n0
  DNS/pkarr, relays, mDNS). Peers learn device ids from `A`'s `Devices` record, which they hold
  whenever they replicate `A`. Pubs and own devices also keep device addresses in the `addrs`
  table, as for any feed.
- **Who dials devices.** Own devices always: the account's devices treat each other like pubs
  (pinned, never rotated out, redial back-off capped at 30 s). Other 0.10 peers dial an
  account's devices only when they have something for it right now: a message just sent
  (push + `DmNotify`), a call (phase 6), a file offer. Everything else reaches devices through
  replication like any feed: any peer that has the data serves it.
- **Replication.** A device's replication set is the account's set computed exactly as on the
  main device (`me` = the account), plus the account's device feeds (`S` and every unrevoked
  `Dᵢ`). Other accounts' device feeds are replicated only by pubs (below) and, in phase 6, by
  chat partners. Since device feeds hold only sealed own-device records, nobody else needs
  them.
- **Pubs.**
  - A 0.10 pub replicates, for each member `A`, the feeds in `A`'s latest `Devices` (at most 5
    per member), so own-device sync is stored and forwarded even when no two devices are
    online together.
  - A 0.9.x pub doesn't read `Devices`. So a linked device joins the account's pubs itself
    (open pubs: `AcceptInvite` with a zero nonce, as clients do today; invite-only pubs: with
    the invite code the main device passes in `Welcome` or `SyncItem::Pubs`). The 0.9.x pub
    then follows and replicates that device's feed. The main device's sync feed `S` can't join
    a 0.9.x pub (`S` is not a node key), so main → linked records go through 0.10 pubs, or
    directly whenever both devices are online.
- **Presence.** "Online" means some device of the account is connected. `friends_online` and
  the chat header map every connected peer key through the `Devices` lists of the accounts in
  the replication set (`device → account` table) and show the account once. 0.9.x peers see only
  the main device, as today.

## 6. Delivery of private and group messages

### 6.1 Sending (from any device)

| Sender device | Recipient account has `Devices`? | What is published, by whom | Sender's other devices get it |
|---|---|---|---|
| main | no (0.9.x or single-device 0.10) | v1/v3 DM by `A`, as today | `Opened` from `S` |
| main | yes | v4 DM by `A`, slots for both accounts and all devices | from their own slot |
| linked | either | `Request{SendDm}` in `Dᵢ`; the main device then does one of the two rows above | as above, plus `Result` |
| main or linked | group | group message by `A` with device slots (4.4) | own devices first in slot order; `Opened` if they don't fit |

After publishing, the main device pushes the message to connected peers as today, sends
`DmNotify` to the recipient's main device (`A`, the only key 0.9.x knows) and, for a 0.10
recipient with devices, to each connected device of the recipient.

### 6.2 Receiving

- A linked device replicates exactly what the main device replicates, so it gets every
  private and group message from the network (directly from senders, friends, or pubs), with
  or without the main device online.
- It trial-decrypts with its device key. v4 DMs from 0.10 senders and group messages whose
  slots included it open directly.
- **Forwarding.** The main device forwards (`Opened`) every private or group message addressed
  to the account that its linked devices may not be able to open:
  - every v1/v3 DM (the sender had no idea about devices), sent or received;
  - every group message from an account without `caps & 1` (a 0.9.x sender);
  - every group message where the deterministic slot order (4.4), applied to the group as the
    main device sees it, leaves out one of its devices;
  - every message within 24 h after a device was added (the sender may have used an older
    `Devices` list).
  Forwarding when unsure is cheap (own devices and pubs only) and duplicates are harmless: a
  device indexes a message id once.
- 0.9.x senders keep working unchanged and reach the main device; linked devices see those
  messages once the main device has been online.

### 6.3 Receipts and typing

- A linked device's own receipts: it marks a chat read locally, publishes `ReadUpTo` for its
  other devices, and sends `Seen`/`SeenGroup` itself to connected peers with
  `HELLO_FLAG_DEVICES` (they resolve it to the account). The main device sends the receipts
  to 0.9.x peers when the `ReadUpTo` reaches it. Typing from a linked device goes only to
  peers with the flag.
- Delivery ticks keep their meaning (a message is in `A`'s feed at `seq`, delivered when the
  recipient holds that `seq`). A message a linked device has asked for shows **pending** (a
  clock) until its `Result` arrives.

## 7. Own-device sync: what follows the account

| Data | How it syncs |
|---|---|
| Posts, replies, likes, reposts, deletes, polls, votes, photos, albums, archive, grid | account feed (all devices replicate it) |
| Follows, blocks, profile, links, privacy, birthday, joined-by-invite | account feed |
| Private chats and groups (messages, reactions, edits, unsends, app records, group events) | account feed + device slots + `Opened` forwards |
| Friends' epoch keys (private photos, birthdays) | `FriendKeys` from the main device |
| Read state: each chat, each group, notifications | `ReadUpTo`, highest `sort_ts` wins |
| Synced settings (below) | `Setting`, newest `(ts, writer key)` wins |
| Device names and kinds | `Names` from the main device |
| Pub list | `Pubs` from the main device |
| Bookmarks | `Setting` key `bookmarks` (set of message ids) |

**Settings that follow the account:** read receipts on/off, typing indicator on/off, link
previews, who can call you, muted words, muted chats, pinned chats, chat wallpapers (per chat
and default), declined friend requests, declined group joins, bookmarks. **Settings that stay
per device:** theme and palette, notification settings, sync mode and background running,
storage and auto-download, sounds, emoji recents, drafts. Synced keys are a fixed list in the
core (`synced_settings` table); the app reads and writes them through the core instead of its
own DataStore, so both Android and desktop share one implementation.

## 8. Pairing

### 8.1 UX

Whichever device shows the code, the other one's camera reads it, so which device shows it
follows from which has a camera. **Settings → Devices → Link a device** on the main device
therefore offers both: **Scan a code** and *Show a code*.

**Scanning (the primary path for a computer).** A desktop has no camera, so it shows the code
and the phone reads it. Nothing is typed.

1. On the new device, onboarding's "I already use Hop on another device" shows a QR and the
   same code as selectable text with a copy button, and says "Open Hop on your phone →
   Settings → Devices → Link a device → Scan a code". Valid 10 minutes. It generates its
   device key and waits to be dialed. Pasting a code instead stays one tap away, which is the
   path below.
2. The main device scans it and dials, and both screens show the same six digits.
3. From there it is step 3 onwards of the path below: the same approval sheet, the same
   `Welcome`, the same history.

**Showing (phone to phone, or a new device that can paste).** When the new device has a camera
too, either order works, and this is the one that shipped first.

1. The main device shows a QR code and the same code as text, with "Open Hop on the other
   device and choose *I already use Hop*". Valid 10 minutes.
2. On the new device (desktop or Android; onboarding offers "I already use Hop on another
   device"): scan the QR (camera) or paste the code. It generates its device key, starts its
   node and dials the main device. Typical pairs: phone main → desktop; desktop main → Android
   phone (a desktop-only user adding a phone later); phone → tablet.
3. The main device shows a sheet: "Link *MacBook Air* (desktop)? Check it shows **472 091**."
   Choices: history **Last 3 months** (default) · Everything · Nothing; stay signed in, one of
   five, **Until I sign out** (default) · 30 days · 7 days · 1 day · **Until Hop closes**
   (9.4);
   and, when the new device is a phone and the main is a computer, **Make it the main device**
   (runs the handover of 9.3 right after linking). Buttons: Link / Don't link.
4. On Link: the main device publishes the new `Devices`, sends `Welcome`, then streams history.
   The new device shows progress ("Bringing over your chats… 1,240 of 3,100") and is usable as
   soon as `Welcome` arrives; chats fill in as history comes.
5. Settings → Devices lists: This phone (main) · MacBook Air, linked 11 Dec, last seen 2 min
   ago, signs out in 27 days · Session length · Make main · Revoke. On a linked device the
   screen shows the list read-only, its own time left, and "Sign out this device".

### 8.2 What happens on the new device

1. Generate `D`, start the node with `D` as node key (so it never knocks the main device off
   the relay), dial `A` on `hop/link/1`, send `Hello{proof, name, kind}`.
2. On `Welcome`: verify the `Devices` message (signed by `A`, names `D`), store it, record the
   installation as linked to `A`, store `pubs`, join them.
3. Normal sync starts: the account feed and everything in the account's replication set
   arrive from the main device and from pubs. The public side (timeline, profiles, my posts, follows)
   needs nothing else.
4. `History` frames: `HistoryItem{msg, author, seq, plain}` for every private and group message
   of the chosen period that the main device can open, oldest first, plus the current friend keys,
   read marks and synced settings. Indexed exactly like `Opened`. The stream resumes from the
   last `Ack` if it drops; anything missed later comes as ordinary `Opened` records.
5. From then on the device keeps itself current through sync as described above.

### 8.3 Cryptography, in short

- Transport: QUIC/TLS 1.3 between node keys `D` and `A` (iroh), so the channel is encrypted and
  both ends are authenticated by key.
- Code possession: `proof` (4.5). The 16-byte secret never crosses the network.
- Human check: the 6-digit `confirm` on both screens.
- Nothing secret about the account is sent: no seed, no `X(A)` secret, no `S` secret. History
  is plaintext the main device already holds, sent over the authenticated channel to a device the
  user just approved.

## 9. Revocation, lost devices, moving the main device

### 9.1 Revoke a linked device (from the main device)

1. The main device publishes a `Devices` record without `D`, adding `Revoked{D, last_seq, at_ms}`
   where `last_seq` is the highest seq of `D`'s feed it has.
2. It publishes `Wipe{D}` sealed only to `D` (and sends it directly if connected). A device
   that receives it signs out, deletes its keys and data, and returns to onboarding.
   Best effort: a thief can keep the device offline.
3. It starts a new epoch of its own friend keys (as when a friend is removed), so private
   photos and birthdays sealed from now on are unreadable to `D`.
4. Every 0.10 app that sees the new `Devices`:
   - stops sealing to `D`;
   - ignores `D`'s sync records past `last_seq` (own devices);
   - no longer maps `D` to the account (presence, receipts);
   - own devices refuse `D`'s connections.

**What revocation can't undo:** whatever `D` already holds (history, keys it was given). This
is the same as removing a friend from a group today.

### 9.2 Lost or stolen main device

The main device holds `A`. As today, the account is recovered from the 24 backup words, and a
thief holding the main device holds the account. With the words, restore onto a new device
(phone or computer), which becomes the main device:

- the new main device restores the account feed (`restore_pending`), learns `Devices` from it;
- it creates a **new** `S` and publishes a `Devices` with the new `sync_key`, keeping the linked
  devices (the old `S` may still be written by the old device, so it is abandoned, never reused);
- the linked devices follow the new `sync_key`.

The doc and the app say plainly: a stolen main device means a compromised account; the only
complete remedy is a new account. A stolen linked device is fully handled by revocation.

### 9.3 Moving the main role

For a planned switch: a desktop-only user who later gets an Android phone, a new phone, or a
user who wants the computer to be the main device. Both devices must be at hand and online.
The target must already be a linked device (Settings → Devices → *Make main* on the main
device; a new device is linked first, and the UI offers "Link and make it the main device" in
one flow).

The rule that keeps the feed safe: **at no moment may two devices be allowed to write the
account feed.** The old main device stops before the seed exists anywhere else in usable form,
and the target writes only after the old main device has destroyed its copy.

```
62 Handover { version: u8 (=1), to: [u8; 32], at_ms: i64 }   // account feed, signed by A
63 HandoverCancelled { to: [u8; 32] }                         // account feed, signed by A
```

1. **Freeze.** The user confirms on the main device (backup words or device unlock) and on the
   target (6-digit check, as for linking). The main device persists `handover = {to, state:
   freezing}`. From now on it publishes nothing and executes no requests (they wait in the
   device feeds, as when it is offline).
2. **Last record.** It publishes `Handover{to}` at the account feed's head `H` and its device
   feed gets `SyncItem::Handover{to, account_seq: H}` so the other linked devices know.
3. **Offer.** Over `hop/link/1` it sends `HandoverOffer{handover, head: H}`. The target syncs the
   account feed until it holds `H` and that message is the `Handover` naming it, then answers
   `Ready`.
4. **Seed.** The main device sends `HandoverSeed{seed}` over the QUIC channel. The target checks
   the seed derives `A`, stores it **inactive** (`installation.pending_main`), and answers
   `Have`. It does not write with it yet.
5. **Delete, then Go.** The main device deletes its seed (persisted, fsync), records `handover =
   {to, state: done}` and sends `Go`. It has now no key to write with.
6. **Activate.** On `Go` the target becomes main. Its first account-feed message, at `H + 1`, is
   a `Devices` record: a fresh `sync_key` `S'`, its old device key and old `S` in `revoked`
   (with their `last_seq`), the remaining linked devices, and the old main device if the user
   kept it (step 7). It restarts its node with `A` as node key.
7. **The old main device** generates a fresh device key and, if the user chose "Keep it as a
   linked device", is listed in that `Devices` record and continues as a linked device (it
   rejoins with a link code exchanged in the same connection); otherwise it wipes.

Failures, step by step:

| Interrupted | State | Resolution |
|---|---|---|
| before step 2 | old main never wrote `Handover` | it unfreezes; nothing happened |
| after 2, before `Have` | old main still holds the only usable seed; the target holds nothing, or an inactive seed it will never use without `Go` | old main may retry, or cancel by publishing `HandoverCancelled` at `H + 1` (safe: the target can't write without `Go`, and `Go` is never sent after a cancel). On a cancel the target deletes any inactive seed. |
| after `Have`, before `Go` arrives | old main deleted its seed (state `done`); target holds it inactive | the target keeps asking the old main device; any connection gets `Go` again (the state is persisted). |
| old main lost after deleting the seed, `Go` never arrived | only the target has the seed, inactive | the target offers "My old device is gone: use this device as main". That is the same decision as restoring backup words today (section 11, case 4) and gets the same warning. |
| old main lost before deleting the seed | as today | backup words on a new device |

An old main device that is restarted in state `freezing` or `done` never publishes: `freezing`
resumes the handover or offers to cancel it, `done` has no seed. A 0.9.x app just sees two
opaque records and keeps following `A`; it reaches whichever device now uses `A` as node key.

### 9.4 Session timers for linked devices

When linking, and later from Settings → Devices, the user chooses how long a linked device stays
signed in:

```
SessionPolicy = {
    max_age_ms: u64,      // 0 = until signed out; offered: 30 days, 7 days, 1 day
    idle_ms: u64,         // 0 = no idle limit; defaults to the same as max_age (min 1 day)
    on_close: bool,       // "Sign out when Hop closes" (shared computers)
}
```

**The default is no expiry**: `SessionPolicy::FOREVER`, which is `max_age_ms: 0`, `idle_ms: 0`
and `on_close: false`. A linked device is a device of the account, so it stays signed in until
somebody signs it out. The fixed lengths and `on_close` are there for a device the user does
not own alone, such as a shared or office computer. `SessionChoice.FOREVER` is the first entry
in `SessionChoice.OPTIONS` and the initial value of the approval sheet, so the user picks a
timer only on purpose.

The sheet offers the five policies in `SessionChoice.OPTIONS` as one exclusive choice, so it
cannot produce `on_close` together with a fixed length. The wire format and `device_session`
both accept that combination, so a later UI can offer it without a protocol change.

The policy is private: it travels sealed (`Welcome.policy`, `SyncItem::Session`), never in the
public `Devices` record. Changing it from the main device publishes a new `Session` for that
device; the newest `set_ms` wins. A linked device can shorten its own timer (its `Session`
record counts only if it is stricter); only the main device can lengthen it.

**Who enforces.** Both sides, independently, so neither depends on the other being online:

- **The linked device** wipes itself (keys, database, files; back to onboarding) when, by its
  own clock:
  - `now ≥ linked_at + max_age`, or
  - `now ≥ last_used + idle`, where `last_used` is the last time the user had the app in the
    foreground (persisted, never set by sync or background work), or
  - the app is closing and `on_close` is set.
  
  It checks on every start, every minute while running, and (Android) in its periodic worker.
  So it wipes even if it never comes online again. Before wiping, if it can, it publishes
  `SignedOut{device}` so the main device revokes it at once. With `on_close`, the device also
  marks a "session open" flag at start: if it finds the flag still set at the next start (a
  crash, power cut or forced quit), it wipes before showing anything.
- **The main device** revokes the device (a new `Devices` without it, section 9.1) when:
  - `now ≥ added_ms + max_age`, or
  - `now ≥ last_active + idle + 1 day`, where `last_active` is the latest of the device's
    last connection to an own device and the newest `ts` among its device-feed records (the
    day of grace avoids revoking a device that was used but couldn't reach the main device), or
  - it receives `SignedOut`.
  
  A main device that was offline when a timer ran out revokes when it next runs: it checks at
  start and every minute.
- **Offline cases.**
  - Linked device offline: it still wipes on time by its own clock. The main device revokes on
    its own timer, so the network stops sealing to the device.
  - Main device offline: the linked device wipes itself regardless. The public revocation
    waits until the main device runs again. Meanwhile other apps keep sealing to a device that
    has already erased its keys, which costs nothing.
  - Clock tampering on a stolen laptop can stop the local wipe. The main device's revocation
    doesn't depend on that clock, and it is what removes the device's access to new messages.
- **Time left.** Settings → Devices shows, per linked device, "Signs out in 6 days" or "Signs out
  after 3 days unused", whichever is sooner; "Signs out when Hop closes"; or "Stays signed in".
  The linked device shows its own in the same place and in a banner on the last day.
- **"Sign out" on a linked device** (Settings → Devices → Sign out this device) is the same as a
  timer running out: `SignedOut`, then wipe.

## 10. Compatibility and migration

### 10.1 0.9.x apps and pubs

| 0.9.x component | What it sees | Effect |
|---|---|---|
| App following a multi-device account | the account feed, as before; `Devices`/`DeviceSync` (ext 60/61) as opaque `Dm` content | sees every post, like, follow and message, including those written on the desktop (the main device published them). Device feeds never enter its set. |
| App messaging a multi-device account | seals v1/v3 to `A` | reaches the main device; linked devices get `Opened` |
| App getting messages from it | v1/v3 from `A` | unchanged |
| App in a group with it | extra slots it can't open | ignored; ≤ 32 slots always |
| App connected to by a linked device | an unknown peer key: `Hello`, sync, blobs work; it serves the device any feed it lists | as for any stranger (linked devices place no calls or file offers before phase 6) |
| App calling the account | dials `A` | the main device rings |
| 0.9.x pub | linked devices join it as members | it replicates their device feeds; counts them toward `--max-members` |

At worst a 0.9.x app reaches only the main device, and a desktop's writes reach it when the
main device has published them. Nothing breaks, and there is no flag day.

### 10.2 Existing accounts

- Nothing changes until the first link: no `Devices` record, no `S`, no new records. An
  account that never links a device looks exactly like 0.9.
- On the first link, the main device creates `S`, publishes `Devices` (caps bit 0), and
  starts writing its device feed.
- Store migration (one, idempotent):
  - `devices(account, key, role, added_ms, revoked_last_seq, devices_seq)`, the index of every
    replicated account's latest `Devices`, with a `device → account` lookup;
  - `installation(kind main|linked, account, device_secret)`; the seed stays where it is today;
  - `device_requests`, `pending_ids` (placeholder → real id), `proxy_opened` (message id,
    plaintext, origin `history|forward`), `synced_settings`, `read_marks`;
  - a reindex pass for ext 60/61 kept opaque before upgrading (`reindexed_ext_devices`).
- Android: synced settings move from `ChatPrefs`/`Prefs` DataStore into the core once, on first
  start of 0.10 (read the old values, write them as `Setting`, keep reading the DataStore as a
  fallback for one release).

### 10.3 Negotiation

- **Account level:** a `Devices` record with `caps` says what the account's apps understand.
  Used to pick DM v4 and device slots; phase 6 uses bit 1.
- **Connection level:** `HELLO_FLAG_DEVICES` gates device-peer resolution, receipts and typing
  from devices, and any future device frames.
- **Pairing:** its own ALPN; only own devices use it.
- **Records:** ext 60-69 are opaque to 0.9.x (compat test).

## 11. Edge cases

1. **Two devices post at the same moment.** No fork is possible: only the main device
   writes the account feed. The linked device's request is published right after the main
   device's post,
   with the desktop's `created_ms`. Each device feed has a single writer by construction.
2. **Sequence numbers.** Per feed, `seq` 1, 2, 3… with `prev`, as today; never shared between
   devices. Requests are executed in each device feed's `seq` order; across devices in the
   order the main device receives them.
3. **A copied device** (desktop data folder copied to a second computer, a VM snapshot
   restored): both copies write the same device feed and fork it; every peer freezes that
   feed. Own devices detect the fork (`forks` row for an own device feed), and the main device
   revokes that device and says "This computer was copied; link it again". The account feed is
   unaffected. Device keys live outside synced/backed-up folders (Android: `noBackupFilesDir`,
   `allowBackup=false` already; desktop: OS keychain).
4. **Backup words restored on a second device while the first is alive.** Same fork hazard as
   today on the account feed. Onboarding gets a clear choice: "I already use Hop on another
   device" (link: safe, the new default) vs "Restore with backup words" (warns: "Only if your
   old device is gone"). To switch main devices, use the handover (9.3).
5. **Main device offline for days.** Linked requests wait in the device feed (pubs keep them).
   They show "Waiting for your phone" (or "computer") with the age; after 30 days they fail. Reading continues.
6. **Request that no longer makes sense** (reply to a post deleted since, group I was removed
   from, unfollowed person): the op fails with a reason; the device shows it as failed and
   offers retry or discard.
7. **Edit or unsend of my own pending message:** placeholder ids (4.2). If the original fails,
   the edit fails.
8. **Blobs from a linked device** (photo post, voice note, group photo): before publishing the
   op, the main device fetches every referenced blob from the requesting device over
   `hop/blob/1` and pins it, so it can serve them like its own. Chat media are sealed blobs and
   need no change.
9. **`Devices` arrives after device-feed records:** the records wait unindexed (they're sealed
   to the devices anyway) and are applied once the record is known.
10. **Revoked device keeps writing:** records past `last_seq` are ignored, its connections to own
    devices are refused; to everyone else it is a stranger.
11. **Two devices change the same setting:** newest `(ts, writer)` wins. Read marks only move
    forward.
12. **Notifications on several devices:** each device notifies; a `ReadUpTo` from another device
    clears the notification. The main device stays the device that rings for calls until phase 6.
13. **Linking while restore is pending, or a pub:** refused (`Denied busy`; pubs can't link).
14. **Too many devices:** the 5th link attempt is refused (`Denied 2`), with "Revoke one first".
15. **Delete account from a linked device:** not offered; only the main device can (it holds the
    words). Deleting the account sends `Wipe` to every linked device first.
16. **Desktop-only account.** Created or restored on the desktop: the desktop is main, with every
    feature (calls, files, jam included) exactly as a phone main device. Closing the window
    keeps the node in the tray; quitting is like a phone in Light sync for its linked devices.
    Adding an Android phone later: link it, optionally *Make it the main device* (9.3).
17. **Session timer runs out mid-request:** pending requests of the wiped device are dropped
    on the device; ones the main device already received and that are within the device's
    `last_seq` still execute (the user asked for them while signed in).
18. **View-once photos:** the key is shown once per device; each device opens it independently
    (each counts as "opened"; the first `45` record ends it for the sender in a private
    chat). History transfer and forwards **never** include view-once keys (kind 34 stays
    zeroed).
19. **Invites:** creating one needs an `Invite{nonce}` in the account feed and the acceptor dials
    `A`, so on a linked device "Invite a friend" sends a request and shows the code once the
    main device has published the nonce. Accepting an invite code on a linked device is an
    `AcceptInvite(code)` op: the main device dials the inviter, so the inviter follows `A`,
    never `D`.
20. **Calls, files, jam, money** need a live identity both ends agree on. Until phase 6 a linked
    device doesn't offer them ("Calls ring on your main device"); incoming calls and file
    offers ring and run on the main device, as today.

## 12. Test plan

Rust, every phase, `cargo test --workspace`; clippy clean.

- **hop-proto unit and property tests**
  - `Devices`, `DeviceSync`, `SyncPlain`, `SyncItem`, `LinkCode`, `LinkFrame`: round trip,
    canonical, limits; never panic on arbitrary bytes.
  - DM v4: seal and open with 2 to 32 parties, wrong party, truncated input, version confusion
    with v1/v3 and with group envelopes.
  - Device-sync info string: never opens as a group message or friend grant, and the reverse.
  - Placeholder rewriting covers every `MsgId` field of every `Content`, `ChatBody` and
    `GroupBody` variant (one test that fails when a variant is added without deciding).
- **Compat tests** (`compat_devices.rs`, frozen 0.9.1 decoder copied in):
  - 0.9.1 accepts ext 60/61 messages with identical ids and treats them as opaque;
  - 0.9.1 `dm::open_any` returns nothing for v4;
  - 0.9.1 group `open` still opens a message carrying device slots (its own slot);
  - 0.9.1 `Frame::decode` accepts a Hello with flag 16.
- **hop-store tests**
  - `Devices` ingest: highest seq wins; invalid record ignored; revocation `last_seq` cut-off.
  - Linked store: `me()` is the account; it refuses to sign account-feed content; it opens v4
    and group slots with the device key; `Opened` is indexed identically to a direct open
    (same chat rows), only from `S`, and only when the raw message matches.
  - Read marks and settings merge; migration from a 0.9.1 database.
- **Integration tests** (`hop-core/tests/multi_device.rs`, in-process nodes on 127.0.0.1 with
  the shared address book, as in `friends.rs`). Cast: main `A`, linked `A'`, peer `B` (0.10),
  peer `C` running with a `legacy_09` test switch (no flag 16, no ext 60-69, no v4: behaves as
  0.9.1 on the wire), and a pub `P`.
  1. Link: code → `Hello` → approval → `Welcome`; `A` and `A'` stay connected to the network
     at the same time with different node ids (the original bug).
  2. Bad paths: wrong proof, expired code, reused code, 5th device, deny.
  3. History: chats and groups from before the link appear on `A'`, view-once keys excluded.
  4. `B` sends a DM to `A`: `A'` reads it with `A` stopped (v4 via `P`).
  5. `C` sends a DM: `A'` reads it only after `A` forwards it.
  6. `A'` posts, likes, follows, sends DMs to `B` and `C`, sends to a group with `C`: all appear
     in the account feed; `C` sees all of them; placeholder chains (poll, photo post, reply to
     pending post, edit of pending message) resolve.
  7. `A` offline: `A'` queues; `A` comes back through `P` only (never connected to `A'`
     directly) and executes; `Result` reaches `A'` through `P`.
  8. Read state and settings round-trip `A` ↔ `A'`.
  9. Presence: `B` shows `A` online when only `A'` is connected.
  10. Revoke `A'`: `B` stops sealing to it, `A'` gets `Wipe`, records after `last_seq` are
      ignored, a fresh friend-key epoch starts.
  11. Group of 32 members with devices: slot budget respected, overflow devices get `Opened`.
  12. Copied device: two nodes with the same device key → fork detected → revoked.
  13. Restore of `A` from words with `A'` linked: new `sync_key`, `A'` keeps working.
  15. Handover `A → A'`: `A'` becomes main, writes `H + 1`, node keys swap, `B` and `C` keep
      reaching the account; the old main continues as linked. Interrupt at every step (drop the
      connection, restart either node) and check: never two writers, no fork, cancel before
      `Have` works, `Go` is resent after a restart.
  16. Session timers (test clock): linked device wipes at `max_age`, at `idle`, at a restart
      with `on_close` after a crash; the main device revokes on its own timer while the linked
      device is offline, and at once on `SignedOut`; a main device offline at expiry revokes
      at its next start.
  17. Desktop-style main: a main node with no Android-specific settings links an Android-style
      node, then hands over to it.
  18. `hop sim` scenario with 20 nodes, a third of them multi-device, mixed with `legacy_09`
      nodes: no forks, convergence.
- **Android**
  - JVM/Compose tests with `FakeBackend`: Settings → Devices list, Link a device (QR + code,
    countdown), approval sheet (confirm digits, history choice), revoke confirmation,
    linked-device read-only state, onboarding "Link to my phone" (paste and scan), pending
    and failed states on posts and chat messages, `SettingsIndex` entries.
  - Manual e2e (`docs/E2E.md` gets a section): phone + emulator linked, then phone + desktop
    once #127 exists; airplane mode on the phone while chatting from the other device.

## 13. Phased implementation plan

Each phase ends with tests green and Android building and working as before (a single-device
account never notices).

| Phase | Scope | Main files |
|---|---|---|
| 1 | **Formats.** `devices.rs` in hop-proto: ext 60/61 records, `SyncPlain`/`SyncItem`/`Op`, placeholder rewrite, DM v4 (`dm.rs`), device slots in `group::seal` callers, `LinkCode`/`LinkFrame` (new ALPN const), `HELLO_FLAG_DEVICES`. Unit, property and compat tests. | `hop-proto/src/{devices,dm,group,wire}.rs`, `tests/compat_devices.rs` |
| 2 | **Store.** Installation kind (main/linked), `devices` index + `device → account`, opening with the device key, `proxy_opened` indexing path shared with direct opening, sync-record ingest (writer checks), settings and read marks, migration. | `hop-store/src/{account,ingest,chat,groups,schema}.rs`, new `devices.rs` |
| 3 | **Network and core, read side.** Node key = device key on linked installs; own devices pinned; device feeds in the replication set; pubs replicate members' device feeds; linked devices join pubs; flag 16 and device→account mapping for presence and receipts; senders add device slots and use v4; main device forwards `Opened`. Pairing over `hop/link/1` with history. Integration tests 1-5, 9, 11. | `hop-net/src/{lib,dialer,shared}.rs`, new `hop-net/src/link.rs`, `hop-core/src/{node,devices}.rs`, `hop-pub` |
| 4 | **Write side and sync.** `HopNode::publish` on a linked install becomes a request (same chokepoint, so every feature works); requests, results, placeholders, blobs fetched from the device; pending and failed states; read state and synced settings; revoke and wipe; friend-key forwarding and epoch rotation. Integration tests 6-8, 10, 12, 13. uniffi API (below). | `hop-core/src/{node,devices,chat,profile_lane}.rs` |
| 4b | **Session timers and main handover.** `SessionPolicy`, `Session`/`SignedOut`, local wipe and main-side revocation with a test clock; `Handover`/`HandoverCancelled`, the handover frames and the persisted state machine on both ends, node-key switch. Integration tests 15-17. | `hop-core/src/{devices,handover}.rs`, `hop-net/src/link.rs` |
| 5 | **Android.** Settings → Devices (time left, session length, make main, revoke), Link a device (QR + text code), approval sheet (history, session length, sign out on close), sign out this device; onboarding "I already use Hop on another device" (scan/paste) so an Android tablet or emulator can be a linked device; pending states in chat and composer; synced settings read from the core. Compose tests. | `ui/settings/Devices*.kt`, `ui/onboarding`, `data/HopBackend.kt`, `FakeBackend`, `SettingsIndex` |
| 6 | **Optional, separate approval.** Device-signed chat messages (send with the main device off: device-feed chat messages, readers accept `from == account_of(author)` while the device is certified and below its `last_seq`; recipients replicate chat partners' device feeds; only to accounts with `caps & 2`, else via request). Calls ringing every device. | |

The desktop app (#127) runs the same core: from phase 4 on it can be a linked installation, and
from the start it can be a main installation (an account created or restored on the desktop),
since nothing in the design is phone-specific. Android UI work stays in new files where
possible (`ui/settings/Devices*.kt`, `ui/onboarding/LinkDevice*.kt`) so it moves cleanly when
the Gradle project is split into `:shared/:app/:desktop`.

**uniffi API (phase 4), names binding once implemented (ARCHITECTURE.md gets them):**

```
HopNode.link_code() -> LinkCodeView { code, expires_ms }          // main only
HopNode.link_cancel()
event DeviceLinkRequest { device, name, kind, confirm }            // main: show the sheet
HopNode.link_approve(device, history: HistoryScope)  / link_deny(device)
HopNode.devices() -> Vec<DeviceView { key, name, kind, main, this_device, added_ms,
                                      last_seen_ms, revoked }>
HopNode.device_revoke(device)  / device_rename(device, name)
HopNode::link(data_dir, code, name, kind) -> HopNode               // new install, linked
event LinkProgress { state: Waiting|Approved|Denied|History{done,total}|Ready, confirm }
HopNode.installation() -> Installation { main: bool, account, device }
HopNode.device_session(device, SessionPolicy)                      // main: any device; linked: itself, stricter only
HopNode.sign_out_device()                                          // linked: SignedOut, then wipe
HopNode.session_left() -> SessionLeft { expires_ms, idle_expires_ms, on_close }
HopNode.app_used()                                                 // app in the foreground: resets idle
HopNode.handover_start(device) / handover_cancel()                 // main
event HandoverState { Freezing|Offered|SeedSent|Done|Cancelled|Failed{reason}, to }
HopNode.handover_force_activate()                                  // target, old main lost (warned)
HopNode.pending_requests() -> Vec<PendingView { id, created_ms, summary, failed }>
HopNode.retry_request(id) / discard_request(id)
event Wiped                                                         // linked: signed out
```

## 14. Decisions (owner, 11 Dec)

1. One writer (the main device) plus certified device keys, as above. Device-signed chat stays
   an optional phase 6.
2. History on linking: last 3 months by default; the user can pick everything (or nothing).
3. At most 4 linked devices.
4. The device count in the public `Devices` record is acceptable (names stay private).
5. Linked sessions expire by the user's choice, with an inactivity limit and "sign out when
   Hop closes" (9.4).
6. Desktop-only accounts are first class; the main role is not tied to a phone, and moving it
   (9.3) is part of the core plan.

## 15. As built (0.9.2): where the code differs from the plan

- **Either device may show the code** (4.7, 8.1). The plan had the main device show it and the
  new device dial. That leaves a computer, which has no camera, being typed 160-odd characters
  by hand, so the roles also swap: `link_request_code` mints the code a new device shows,
  `HopNode::link_awaiting` waits to be dialed, and `HopNode::link_scan` dials a scanned code
  from the main device. Only the first handshake is mirrored (`Offer`, `Me`); the approval,
  `Welcome` and history are one shared path both directions call, and `link_approve` /
  `link_deny` finish either.
- **A request code carries no address.** `LinkRequest.relay_url` exists and a dialer honours
  it, but nothing fills it in: the code is minted to be shown, before the new device has bound
  the endpoint that would know an address, and that endpoint is listening before anyone can
  scan the code, so discovery resolves it. (A `LinkCode` differs because the main device mints
  it from a network that is already running.)
- **`link_scan` returns as soon as the device answers `Me`**, with the approval sheet already
  raised; the approval and the history run on a task from there, because the user needs the
  sheet while it waits.
- **One wait per code, stopped by `link_cancel`.** `link_awaiting` binds the endpoint it
  listens on and closes it when it returns, so the endpoint's life is the call's life. The new
  device therefore waits once, for the whole life of the code it is showing, and looks for a
  dialer in one-second turns on that one endpoint: `link_accept` reports nobody dialing as an
  outcome rather than an error, so looking again costs nothing and rebinds nothing. Waiting in
  shorter calls instead (the screen did, in sixty-second turns) tears the endpoint down and
  binds it again between them, and a scan whose dial lands in that window fails with "can't
  reach that device" on the direction a computer has to take. `link_cancel(data_dir)` ends the
  wait within a turn, which is what "Paste a code instead" and leaving the screen need, since
  the wait holds the lock that opens a node until it comes back. It is keyed by data directory,
  not one flag for the process, so one test cannot stop another test's wait, and it is a free
  function that takes no lock the wait holds, because anything it blocked on would be the thing
  it is waiting for.
- **A linked device never expires unless the user asks** (9.4). The approval sheet starts on
  "Until I sign out" (`SessionPolicy::FOREVER`), so two devices of one account behave like one
  account. The one-day floor in 9.4 reads as if every session had an idle limit;
  `SessionPolicy::validate` applies it only to a nonzero `idle_ms`, so the default's `idle_ms:
  0` means no idle limit rather than one day.
- **Handover leaves the old main device signed out.** After `Go`, the old main device deletes
  its account key and erases itself instead of carrying on as a linked device; it can be linked
  again from the new main device. This keeps the handover a single, simple state machine (old
  main: frozen → `handover_done` → wiped; target: `activate_main` → restart →
  `finish_activation` publishes the list at H+1). Turning the old main into a linked device is
  a later improvement.
- **`GroupOp::Event` carries the recipients:** `Event { body, epoch, to }` (`to` at most
  `MAX_GROUP_MEMBERS` keys), so the main device seals a linked device's group message to the
  same members the linked device saw.
- **A linked device's "new group" waits** up to 10 s for the main device to create it and
  publish the group record; if the main device is away the request stays pending and the group
  appears when it runs.
- **Pending writes on linked devices** show at once as pending posts/messages (seq 0, the
  device's placeholder id) and are swapped for the real ones when the `Result` arrives. Failed
  requests are listed under Settings → Devices with Retry/Discard.
- **Still needs the main device online / not yet on linked devices:** private (friends-only)
  photo posts, group invite links, Jam hosting, friend-key grants, and calls. These return a
  clear "do this on your main device" error rather than doing anything partial.
