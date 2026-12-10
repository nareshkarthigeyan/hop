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
message friends, chat in groups, call each other and listen to music together.
What's different is that **there is no company in the middle**. Your account is a
key on your phone, everything you post is signed with it, and it travels phone to
phone through your friends.

You see your friends, and their friends. That is the whole network: **two hops**.

## Contents

- [Why Hop](#why-hop)
- [Features](#features)
  - [Home and posts](#home-and-posts)
  - [Messages and groups](#messages-and-groups)
  - [Jam: listen and watch together](#jam-listen-and-watch-together)
  - [Friends, profiles and karma](#friends-profiles-and-karma)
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

- **End-to-end encrypted DMs and group chats,** with photos, voice messages and replies.
- **Link previews** and tappable links.
- **Reactions:** long-press for the reaction bar, or double-tap for a heart.
- **Read receipts,** including *Seen by* in groups, plus unread counts on every chat and tab.
- **Groups:** several admins, a group photo and description, and settings for
  who can add people, edit the group or send messages.
- **Voice and video calls,** one to one or in groups of up to four, phone to phone.
- **Nudge** a friend from their profile. They can nudge you back from the notification.

### Jam: listen and watch together

<table>
  <tr>
    <td width="33%"><img alt="A Jam playing a video in sync" src="docs/images/screens/jam.png"></td>
    <td width="33%"><img alt="A group chat with a Jam invite" src="docs/images/screens/group.png"></td>
    <td width="33%">

Start a **Jam** from any DM or group and everyone gets an invite.

- Paste **YouTube, YouTube Music, Spotify or Apple Music** links. Hop finds
  every song on YouTube, on your phone.
- **Play, pause, skip, reorder and remove** together. Every phone stays within
  a second and a half of the host.
- **Video or music mode,** and a mini-player while you use the rest of the app.
- A **live chat** beside the player. Nothing is kept unless you choose
  *Save chat* when you leave.
- If the host leaves, the Jam carries on with someone else hosting.

</td>
  </tr>
</table>

Jam runs on its own peer-to-peer protocol (`hop/jam/1`), with up to 16 people per room and nothing stored anywhere.

### Friends, profiles and karma

<table>
  <tr>
    <td width="33%"><img alt="The karma breakdown" src="docs/images/screens/karma.png"></td>
    <td width="67%">

- **Friends instead of followers.** Send a request, and once they accept you're
  friends. Home shows your friends; the Network tab shows their friends.
- **Karma.** Posting, replying, liking, making friends and getting likes,
  replies and reposts earns karma, shown as a pill next to every name.
  - Tiers: **Bronze**, **Silver** (100), **Gold** (500), **Platinum** (2,000), **Diamond** (10,000).
  - Daily limits on each kind of action and a cap of 60 points per post keep it fair.
  - **It needs no server.** Every phone works out karma from the public, signed
    messages it already holds, so two phones with the same posts always agree.
- **Profiles** with a photo or a geometric avatar drawn from your key, a bio,
  your friends and your reach.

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

Open a friend's invite link and Hop takes it from there: pick a name and a photo,
and you're friends before you reach Home. Without an invite, show your code or scan
a friend's. A short checklist on Home covers the rest, including saving the 24
backup words that are the only way to move your account to a new phone.

### Light and dark

<table>
  <tr>
    <td width="25%"><img alt="Home in dark mode" src="docs/images/screens/home-dark.png"></td>
    <td width="25%"><img alt="A chat in dark mode" src="docs/images/screens/chat-dark.png"></td>
    <td width="50%">

Hop follows your system theme, or you can pick one in Settings.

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
  (`@quietfern.k3x9`) and geometric avatar come from the public key, so they look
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
  Jam: the phone sends only the playing song's title and artist (no account, no
  ID), so Deezer sees the song and the phone's IP address.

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
