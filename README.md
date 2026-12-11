<picture>
  <source media="(prefers-color-scheme: dark)" srcset="brand/readme-hero-dark.png">
  <img alt="Hop" src="brand/readme-hero-light.png">
</picture>

<h1 align="center">Hop</h1>

<p align="center">
  <strong>A social network with no servers.</strong><br>
  Posts, photos, messages, calls and Jams that travel phone to phone, through your friends.
</p>

<p align="center">
  <a href="https://github.com/nareshkarthigeyan/hop/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/nareshkarthigeyan/hop?label=release&color=FF5B2E"></a>
  <a href="https://github.com/nareshkarthigeyan/hop/actions/workflows/main.yml"><img alt="Build" src="https://github.com/nareshkarthigeyan/hop/actions/workflows/main.yml/badge.svg?branch=main"></a>
  <a href="https://github.com/nareshkarthigeyan/hop/actions/workflows/instrumented.yml"><img alt="Instrumented tests" src="https://github.com/nareshkarthigeyan/hop/actions/workflows/instrumented.yml/badge.svg?branch=main"></a>
  <a href="LICENSE"><img alt="License: GPL-3.0" src="https://img.shields.io/badge/license-GPL--3.0-blue"></a>
  <img alt="Android 8+" src="https://img.shields.io/badge/Android-8%2B-3DDC84?logo=android&logoColor=white">
  <img alt="Rust core" src="https://img.shields.io/badge/core-Rust-B7410E?logo=rust&logoColor=white">
</p>

<p align="center">
  <a href="https://github.com/nareshkarthigeyan/hop/releases/latest"><strong>Download for Android</strong></a> ·
  <a href="#features">Features</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#run-a-pub">Run a pub</a> ·
  <a href="CONTRIBUTING.md">Contribute</a>
</p>

<p align="center">
  <img alt="Hop on Android: Home, a chat, a Jam and a profile" src="docs/images/showcase.png" width="100%">
</p>

---

Hop works like any microblog: you write short posts, share photos, reply, like,
message friends, chat in groups, call each other and watch or listen together.
What's different is that **there is no company in the middle**. Your account is a
key on your phone, everything you post is signed with it, and it travels phone to
phone through your friends.

You see your friends, and their friends. That is the whole network: **two hops**.

## Contents

- [Why Hop](#why-hop)
- [Features](#features)
  - [Home and posts](#home-and-posts)
  - [Messages and groups](#messages-and-groups)
  - [Games, doodles and nudges](#games-doodles-and-nudges)
  - [Splitting bills](#splitting-bills)
  - [Sending files](#sending-files)
  - [Jam: listen and watch together](#jam-listen-and-watch-together)
  - [Friends, profiles and karma](#friends-profiles-and-karma)
  - [Around you](#around-you)
  - [Getting started in a minute](#getting-started-in-a-minute)
  - [Light and dark](#light-and-dark)
- [Install](#install)
- [How it works](#how-it-works)
- [Privacy and security](#privacy-and-security)
- [Run a pub](#run-a-pub)
- [Build from source](#build-from-source)
- [Repository layout](#repository-layout)
- [Documentation](#documentation)
- [Limits](#limits)
- [Contributing](#contributing)
- [License](#license)

## Why Hop

| | |
|---|---|
| **No servers, no sign-up** | Your account is an ed25519 key made on your phone. There's no email, no phone number and no account to ban. |
| **Nobody can fake you** | Every post, like and message is signed and hash-chained into your own feed. Anyone can carry it, but nobody can edit, reorder or forge it. |
| **Private by design** | Messages and groups are end-to-end encrypted. The friends' phones that carry them can't read them. |
| **No ads, no algorithm** | Home shows your friends, newest first. Network shows their friends. |
| **Works on real networks** | Phones connect directly over QUIC with NAT hole-punching, with relays and optional always-on *pubs* as a fallback. |
| **Open source** | A Rust core and a Kotlin and Jetpack Compose app, under GPL-3.0. |

## Features

### Home and posts

<table>
  <tr>
    <td width="33%"><img alt="Home feed" src="docs/images/screens/home.png"></td>
    <td width="33%"><img alt="Writing a post with photos" src="docs/images/screens/compose.png"></td>
    <td width="33%"><img alt="A profile" src="docs/images/screens/profile.png"></td>
  </tr>
</table>

- **Posts and media.** Write a post, or switch the composer to **Media** to share
  photos: up to four per post, cropped and reordered before you share.
- **Threads, replies, reposts and quotes.** Keep typing past the limit and Hop
  starts the next post of the thread for you.
- **Double-tap to like** any post. YouTube links play right in the feed.
- **Home filters:** Everything, Posts or Media, with *Friends* and *Network* tabs.
- **A Media tab on every profile,** with albums and four grid styles.
- **Share anywhere.** Send a post to a chat, or share it with its pictures to
  other apps, along with an invite to Hop.

### Messages and groups

<table>
  <tr>
    <td width="33%"><img alt="Chat list with unread counts" src="docs/images/screens/inbox.png"></td>
    <td width="33%"><img alt="A conversation with a link preview" src="docs/images/screens/chat.png"></td>
    <td width="33%"><img alt="Reacting to a message" src="docs/images/screens/reactions.png"></td>
  </tr>
</table>

<table>
  <tr>
    <td width="33%"><img alt="Holding the mic to record a voice note" src="brand/screenshots/v09/voice-note.png"></td>
    <td width="33%"><img alt="A view-once photo" src="brand/screenshots/v09/viewonce.png"></td>
    <td width="33%"><img alt="A shared list and a countdown pinned in a group" src="brand/screenshots/v09/lists-countdown.png"></td>
  </tr>
</table>

- **End-to-end encrypted DMs and group chats,** with photos, replies and a typing indicator.
- **Voice notes.** Hold the big mic to record, let go to send.
- **View-once photos** open a single time. The key is destroyed when they're
  opened, and screenshots are blocked while they're on screen.
- **Link previews** and tappable links.
- **Reactions:** long-press for the reaction bar, or double-tap for a heart.
- **Read receipts,** including *Seen by* in groups, plus unread counts on every chat and tab.
- **Reminders.** Long-press a message to be reminded about it later.
- **Chat info** collects every photo, document and link shared in the chat.
- **Groups:** public or private, with invite links and join requests, several
  admins, a group photo and description, and settings for who can add people,
  edit the group or send messages.
- **Shared lists and countdowns** pinned at the top of a group, for the
  shopping, the trip or the exam everyone's waiting for.
- **Voice and video calls,** one to one or in groups of up to four, phone to phone.

### Games, doodles and nudges

<table>
  <tr>
    <td width="25%"><img alt="A game of chess in a chat" src="brand/screenshots/v09/games-chess.png"></td>
    <td width="25%"><img alt="Hop Words, the daily word game" src="brand/screenshots/v09/games-words.png"></td>
    <td width="25%"><img alt="Drawing a doodle on a photo" src="brand/screenshots/v09/doodle.png"></td>
    <td width="25%"><img alt="A nudge shaking the screen" src="brand/screenshots/v09/nudge.png"></td>
  </tr>
</table>

- **Games in any chat:** tic-tac-toe, Connect Four, chess with the full rules,
  trivia, and **Hop Words**, a daily word game. Both phones check every move,
  so nobody can cheat.
- **Doodles.** Draw on a photo or a blank page and send it, or draw together
  live.
- **Nudges.** Poke, wave, hug, high five, slap with a fish, or wake someone up.
  Their screen shakes, and nudging back and forth keeps a nudge war streak going.

### Splitting bills

<table>
  <tr>
    <td width="33%"><img alt="The Splits tab" src="brand/screenshots/v09/splits-tab.png"></td>
    <td width="33%"><img alt="Settling up a split" src="brand/screenshots/v09/splits-settle.png"></td>
    <td width="33%">

Split a bill in any DM or group, equally, by exact amounts, by percent or by shares.

- The **Splits** tab shows who owes whom, and *Simplify debts* cuts it down to
  the fewest payments.
- **Settle up** when you've paid. For rupees, *Pay with UPI* opens your UPI app
  with the amount filled in. Hop itself never moves money.
- Any currency, with optional conversion at the European Central Bank's daily rates.
- Your **Money** page is private. Splits never show on your profile.

</td>
  </tr>
</table>

### Sending files

<table>
  <tr>
    <td width="33%"><img alt="Accepting a file" src="brand/screenshots/v09/files-accept.png"></td>
    <td width="33%"><img alt="A file on its way" src="brand/screenshots/v09/files-progress.png"></td>
    <td width="33%">

Send any file, of any size, straight from your phone to your friend's. When the
two phones can't reach each other directly it goes through an encrypted relay.
Pubs never hold it.

- Your friend accepts or declines first. Hop checks what the file really is
  and reminds them to open files only from people they trust.
- Pause and pick up later. Files that shrink well are compressed on the way.

</td>
  </tr>
</table>

### Jam: listen and watch together

<table>
  <tr>
    <td width="33%"><img alt="The Jam player with up next and chat" src="brand/screenshots/v09/jam-split.png"></td>
    <td width="33%"><img alt="The full player, with everyone's heads bobbing to what's playing" src="brand/screenshots/v09/jam-heads.png"></td>
    <td width="33%">

Start a **Jam** from any DM or group and everyone gets an invite.

- Paste **YouTube, YouTube Music, Spotify or Apple Music** links. Hop finds
  each one on YouTube, on your phone.
- **Play, pause, skip, reorder and remove** together. Every phone stays within
  a second and a half of the host.
- The player sits on top, with up next and the **live chat** below. Swipe down
  for the full player, where everyone in the Jam bobs their head to the tempo.
- Switch between video and audio, shuffle, set the volume, or keep a
  mini-player going while you use the rest of the app.
- Nothing from the chat is kept unless you choose *Save chat* when you leave.
- A Jam stays one room when people come and go, the host included, and the
  host's settings for who can control playback stay as they were.
- **Personal Jams.** Start one on your own and your friends can see it and join.

</td>
  </tr>
</table>

<p><img alt="A friend's Jam you can join" src="brand/screenshots/v09/friend-jam.png" width="33%"></p>

Jam runs on its own peer-to-peer protocol (`hop/jam/1`), with up to 16 people per room and nothing stored anywhere.

### Friends, profiles and karma

<table>
  <tr>
    <td width="33%"><img alt="The karma breakdown" src="docs/images/screens/karma.png"></td>
    <td width="33%"><img alt="Links on a profile" src="brand/screenshots/v09/profile-links.png"></td>
  </tr>
</table>

- **Friends instead of followers.** Send a request, and once they accept you're
  friends. Home shows your friends; the Network tab shows their friends.
- **Karma.** Posting, replying, liking, making friends and getting likes,
  replies and reposts earns karma, shown as a pill next to every name.
  - Tiers: **Bronze**, **Silver** (100), **Gold** (500), **Platinum** (2,000), **Diamond** (10,000).
  - Daily limits on each kind of action and a cap of 60 points per post keep it fair.
  - **It needs no server.** Every phone works out karma from the public, signed
    messages it already holds, so two phones with the same posts always agree.
- **Profiles** with a photo, a bio, your friends and your reach. Without a
  photo you get a mascot drawn from your key, and no two are alike.
- **Edit profile** holds everything in one place, including up to 10 links
  (GitHub, LinkedIn, YouTube, Letterboxd, your site).
- **Birthdays,** public or for friends only. Your friends get a reminder the
  day before and on the day.
- **Private media.** Photos only your friends can see.
- **How far away someone is.** The hop pill on a profile opens your people
  graph with the path between you highlighted.
- Every profile has a link: `hop.nareshkarthigeyan.com/@handle`.

### Around you

<table>
  <tr>
    <td width="33%"><img alt="Around you on Discover" src="brand/screenshots/v09/discover.png"></td>
    <td width="33%"><img alt="A group invite" src="brand/screenshots/v09/group-invite.png"></td>
    <td width="33%">

**Around you** on Discover shows what's happening near you in the network:
live Jams and calls you can join, public groups, people you may know and the
friends you share, photos from your network, and your graph. You can start a
Jam from there too.

</td>
  </tr>
</table>

### Getting started in a minute

<table>
  <tr>
    <td width="25%"><img alt="Welcome, with an invite" src="docs/images/screens/welcome.png"></td>
    <td width="25%"><img alt="Pick a name and a photo" src="docs/images/screens/profile-setup.png"></td>
    <td width="25%"><img alt="You and a friend are now friends" src="docs/images/screens/friends-now.png"></td>
    <td width="25%"><img alt="The getting started checklist" src="docs/images/screens/checklist.png"></td>
  </tr>
</table>

<p><img alt="Onboarding with the two Hop friends" src="brand/screenshots/v09/onboarding.png" width="25%"></p>

Open a friend's invite link and Hop takes it from there: pick a name and a photo,
and you're friends before you reach Home. Without an invite, show your code or scan
a friend's. A short checklist on Home covers the rest, including saving the 24
backup words that are the only way to move your account to a new phone.

Before you start, Hop asks you to agree to a few things in plain words. You're
responsible for what you post, and you'll use Hop decently. Deleting something
can't be guaranteed once it's on other phones. Lose your backup words and you
lose the account. Hop comes with no warranty.

### Light and dark

<table>
  <tr>
    <td width="25%"><img alt="Home in dark mode" src="docs/images/screens/home-dark.png"></td>
    <td width="25%"><img alt="A chat in dark mode" src="docs/images/screens/chat-dark.png"></td>
    <td width="50%">

Hop follows your system theme, or you can pick one in Settings. If your phone
is set to reduce motion, Hop keeps its animations still.

</td>
  </tr>
</table>

## Install

1. Download **`hop-<version>.apk`** from the [latest release](https://github.com/nareshkarthigeyan/hop/releases/latest)
   on an Android phone (Android 8 or newer). For emulators and x86 Chromebooks, use
   `x86_64-hop-<version>.apk`.
2. Open it, and allow installing from your browser or files app when Android asks.
3. Open a friend's invite link, or tap **Get started** and invite someone from Home.

Hop checks GitHub for new releases and offers to update itself. It installs an
update only if the APK matches the release's `SHA256SUMS` and is signed with the
same key as the Hop you already have.

Releases are automatic: every merged feature or fix ships as a new version
(see [CONTRIBUTING.md](CONTRIBUTING.md#how-a-pr-becomes-a-release)). What changed is on the
[releases page](https://github.com/nareshkarthigeyan/hop/releases) and in the [changelog](CHANGELOG.md).

## How it works

```mermaid
flowchart LR
    subgraph you[Your phone]
      A((You))
    end
    subgraph f[Friends: 1 hop]
      B((Maya))
      C((Theo))
    end
    subgraph ff[Their friends: 2 hops]
      D((Sam))
      E((Ana))
    end
    P[(Pub, optional)]
    A <-- QUIC over iroh --> B
    A <--> C
    B <--> D
    C <--> E
    A -.-> P
    B -.-> P
```

- **Identity.** Each account is an ed25519 key pair made on the phone. Your handle
  (`@quietfern.k3x9`) and mascot avatar come from the public key, so they look
  the same everywhere. You can add a name, a photo and a bio.
- **Feeds.** Everything you do (post, like, befriend, message) is appended to your
  own log. Each entry is signed and holds the hash of the one before, so a feed
  can't be forged, reordered or edited by anyone who carries it.
- **Two hops.** Your phone stores the feeds of everyone within two hops of you and
  nobody else. When it meets a peer, the two exchange whatever the other is missing
  for the feeds they both care about.
- **Transport.** Phones connect directly over QUIC through [iroh](https://iroh.computer),
  with NAT hole-punching and public relays as a fallback. A node's address is its
  public key, so there's nothing to register.
- **Photos.** A post carries a small blurred preview; the full image travels
  separately and is fetched automatically from friends, and from friends of
  friends when you tap. A storage limit in Settings bounds the cache; your own
  images are never evicted.
- **Background sync.** A foreground service keeps your phone a full relay while
  it charges on Wi-Fi, syncs lightly the rest of the time, or stays on if you choose.
- **Pubs.** Optional always-on nodes that hold and forward feeds and images, so
  posts arrive while their author's phone is off. The app joins the default pubs
  in [`pubs.json`](pubs.json), finds up to two more on its own, and you can add any
  pub by its invite code.

The wire format and every compatibility rule are in [docs/PROTOCOL.md](docs/PROTOCOL.md);
the design is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Privacy and security

- **Direct messages** are sealed with X25519 and ChaCha20-Poly1305. The recipient
  isn't visible on the feed; readers trial-decrypt.
- **Group chats** (up to 32 people) are encrypted end to end. Someone removed
  from a group can't read what comes after.
- **Calls** run phone to phone over the same encrypted connections (Opus audio,
  H.264 video), relayed only when a direct path isn't possible.
- **Pubs can't read your messages or forge your posts,** and they don't connect
  their members to each other's networks.
- **Updates are verified** against `SHA256SUMS` and the signing certificate before
  they install.
- **Jam's head-bob tempo** is looked up on Deezer's public API while you're in a
  Jam: the phone sends only the playing video's title and artist (no account, no
  ID), so Deezer sees that title and the phone's IP address.
- **Exchange rates** for splits in more than one currency come from
  frankfurter.app (the European Central Bank's daily rates). Hop sends only
  currency codes, and you can turn this off in Settings.
- **Files** go phone to phone, or through an encrypted relay that can't read
  them. Pubs never hold them.

Found a vulnerability? Please report it privately, as described in [SECURITY.md](SECURITY.md).

## Run a pub

A pub keeps your community's posts moving while phones are asleep. Run one on any
always-on Mac, Linux machine or Raspberry Pi:

```sh
curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh | sh
```

On Windows, in PowerShell run as administrator:

```powershell
irm https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.ps1 | iex
```

The installer downloads the latest release, checks it against `SHA256SUMS`, and sets
the pub up as a service. A new pub joins the default pubs so phones can find it on
their own, and it prints an invite code to paste in **Settings → Network & data → Pubs**.
Docker, flags, logs and updates: [docs/RUN_A_PUB.md](docs/RUN_A_PUB.md) ·
Raspberry Pi: [docs/RASPBERRY_PI.md](docs/RASPBERRY_PI.md).

## Build from source

**Requirements:** Rust (through rustup) with the `aarch64-linux-android` and
`x86_64-linux-android` targets, `cargo-ndk`, JDK 17, and the Android SDK with NDK 27.

```sh
scripts/build-release.sh          # Rust core → Kotlin bindings → APK
scripts/build-play.sh             # the Google Play bundle (.aab, no updater): docs/PLAY_STORE.md
cargo test --workspace            # core tests
cargo run -p hop-cli -- sim       # a multi-node simulation on your machine
```

For a quicker loop while working on the app:

```sh
HOP_ABIS=arm64-v8a scripts/build-android.sh     # core and bindings for one ABI
cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

## Repository layout

| Path | Contents |
|---|---|
| [`crates/hop-proto`](crates/hop-proto) | Message format, signing, names, DM envelopes, invites |
| [`crates/hop-store`](crates/hop-store) | SQLite storage, validation, the hop graph, views, karma |
| [`crates/hop-net`](crates/hop-net) | iroh endpoint; sync, image, call and Jam protocols |
| [`crates/hop-media`](crates/hop-media) | Opus audio, jitter buffer and rate control for calls |
| [`crates/hop-core`](crates/hop-core) | `HopNode`, the API exported to Kotlin with uniffi |
| [`crates/hop-cli`](crates/hop-cli) | The `hop` command-line client and simulator |
| [`crates/hop-pub`](crates/hop-pub) | The pub server |
| [`android/`](android) | The app, in Kotlin and Jetpack Compose |
| [`site/`](site) | The invite website |
| [`brand/`](brand) | Logo, icon, colour and type tokens |
| [`scripts/`](scripts) | Build, packaging, pub installers, end-to-end drivers |
| [`pubs.json`](pubs.json) | The default pubs |

## Documentation

| Document | What's in it |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | How the core, network and app fit together |
| [Protocol](docs/PROTOCOL.md) | Wire format, message kinds and compatibility rules |
| [Run a pub](docs/RUN_A_PUB.md) | Installing, configuring and updating a pub |
| [Evaluations](docs/EVALS.md) | Propagation and performance measurements from `hop sim` |
| [End-to-end tests](docs/E2E.md) | The suite that drives the release APK on two emulators |
| [Brand](brand/BRAND.md) | The mark, colours and type |
| [Agent guide](AGENTS.md) | The full guide to the code, tests and protocol rules |

## Limits

Hop is young software, and some things work differently without a server:

- Like and reply counts reflect the feeds your phone holds.
- Deleting a post hides it everywhere, but the signed entry stays in your feed.
- One identity lives on one phone at a time; your 24 backup words move it.
- Friend requests reach people you share a friend with. For anyone else, send an invite link.

## Contributing

Bug reports, fixes and ideas are welcome.

- Start with [CONTRIBUTING.md](CONTRIBUTING.md). PR titles follow Conventional
  Commits and decide the next version.
- [AGENTS.md](AGENTS.md) is the full guide to the code, the tests and the protocol
  rules that keep every version of Hop compatible with the others.
- Everyone taking part follows the [Code of Conduct](CODE_OF_CONDUCT.md).
- Need help? See [SUPPORT.md](SUPPORT.md).

## License

Hop is free software under the [GNU General Public License v3.0 or later](LICENSE).
Anyone may use, change and share it, and anyone who ships a changed version must
publish its source under the same license. Versions 0.7.0 and 0.8.0 were released
under the Apache License 2.0, and versions up to 0.6.0 under the MIT License; see
[NOTICE](NOTICE).
