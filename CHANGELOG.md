# Changelog

From 0.2.2 on, Hop releases automatically when a pull request with a
`feat:`, `fix:`, `perf:` or `revert:` title (or a `release:*` label) is
merged, and the notes are generated from the merged PR titles: see
[GitHub Releases](https://github.com/nareshkarthigeyan/hop/releases) for
0.2.1 and every later version, and CONTRIBUTING.md, "How a PR becomes a release",
for the rules. This file keeps the hand-written notes of the earlier releases.

## 0.2.0 - 2026-12-08

Hop 0.2 adds images, profile photos, group chats, voice and video calls, and pubs that anyone can run.

### Install or update

- **New:** download `hop-0.2.0.apk` on an Android phone (Android 8+) and open it.
- **From 0.1:** install `hop-0.2.0.apk` over it; your account and posts are kept. From 0.2 on, Hop updates itself: it shows an update card, checks the download's checksum and signing key, then installs.

### New

- **Images in posts:** up to 4 per post, with an instant blurred preview. Images from people you follow download automatically; friends-of-friends' images load on tap. Storage cap in Settings → Storage.
- **Profile photos:** crop, compressed to about 2 KB. Name, bio and photo changes show up everywhere for others.
- **Replies fold into their post:** new replies show under the post, then fold into "Maya and 2 others replied".
- **New posts appear live** at the top of Home, or behind a "New posts" pill when you've scrolled.
- **Notifications in order of importance:** replies, mentions and quotes as full cards; likes and reposts grouped; All / Mentions filter.
- **Group chats:** up to 32 people, end-to-end encrypted.
- **Voice and video calls:** one to one, over Hop's own connection. Mute, speaker, camera, flip, picture-in-picture.
- **Community guidelines** during onboarding.
- **Pubs, zero setup:** the app joins the default pub automatically and picks up to 2 more healthy pubs on its own. Anyone can run one.

### Run a pub

Mac / Linux / Raspberry Pi:

```sh
curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh | sh
```

Windows (PowerShell):

```powershell
irm https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.ps1 | iex
```

Builds for every platform are attached. Guide: [docs/RUN_A_PUB.md](https://github.com/nareshkarthigeyan/hop/blob/main/docs/RUN_A_PUB.md).

### Tested

Two-phone end-to-end on this exact APK: invites, live posts, images, offline delivery through a pub, reply folding, notifications, groups, voice and video calls (including decline, busy and missed), airplane-mode recovery, 2-hop visibility, blocking, and the in-app updater (including refusing a wrongly signed update). Results: [docs/E2E.md](https://github.com/nareshkarthigeyan/hop/blob/main/docs/E2E.md).

### Known limits

- Calls are tested between emulators only, not yet between real phones on mobile networks.
- The Windows pub installer has not been run on Windows yet.
- Posts are public to your 2-hop network and to pubs. Messages and groups are end-to-end encrypted.

## 0.1.0 - 2026-12-08

The first release of Hop: a social network with no servers.

### Install

Download `hop-0.1.0.apk` on an Android phone (Android 8+), open it, and allow installing from your browser when asked. Tap **Create identity**, then send your invite code to a friend.

### In this release

- Posts, replies, quotes, likes, reposts
- Following and Network (friends of friends) timelines
- Profiles with generated names and pictures, follow lists, people discovery, search
- End-to-end encrypted direct messages
- Invites by code, link or QR
- Background sync with three modes
- `hop-pub`, an optional always-on node, and the `hop` CLI (macOS arm64 build attached; see docs/DEPLOY_PUB.md for Linux and Docker)

### Tested

A full two-phone scenario passes on this exact APK, with the phones talking only through public relays: invite, follow, live posts, likes, replies, notifications, DMs both ways, renames, restart, airplane mode, 2-hop visibility, pub delivery and blocking. See docs/E2E.md.

### Known limits

Offline delivery needs the other phone or a shared pub to be online. Some phone makers' battery savers may pause background sync; exempt Hop in Settings. Back up your 24 words.
