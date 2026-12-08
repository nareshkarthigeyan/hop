<picture>
  <source media="(prefers-color-scheme: dark)" srcset="brand/readme-hero-dark.png">
  <img alt="hop" src="brand/readme-hero-light.png">
</picture>

# Hop

[![Main](https://github.com/nareshkarthigeyan/hop/actions/workflows/main.yml/badge.svg?branch=main)](https://github.com/nareshkarthigeyan/hop/actions/workflows/main.yml)
[![Instrumented tests](https://github.com/nareshkarthigeyan/hop/actions/workflows/instrumented.yml/badge.svg?branch=main)](https://github.com/nareshkarthigeyan/hop/actions/workflows/instrumented.yml)
[![Latest release](https://img.shields.io/github/v/release/nareshkarthigeyan/hop)](https://github.com/nareshkarthigeyan/hop/releases/latest)

A social network with no servers. You write short posts, share photos, reply,
like, repost, message friends, chat in groups and call each other, as you
would on any microblog. There is no company in the middle: your account is a
key on your phone, your posts are signed by it, and they travel phone to phone
through the people who follow you.

You see the people you follow, and the people they follow. That is the whole
network: two hops.

## Install

1. Download `hop-<version>.apk` from the [latest release](../../releases/latest)
   onto an Android phone (Android 8 or newer).
2. Open it and allow installing from your browser or files app when Android asks.
3. Tap **Create identity**. Hop generates your key, a name and a picture.
4. Open **Invite**, and send the code (or show the QR) to a friend who has
   installed Hop. When they accept it, you follow each other.

Write down your 24 recovery words from **Settings → Backup**. They are the only
way to move your account to another phone.

Hop checks GitHub for new releases and offers to update itself. It installs an
update only if the APK matches the release's `SHA256SUMS` and is signed with the
same key as the Hop you have.

Want to test what's next? The [`nightly`](../../releases/tag/nightly) prerelease
is rebuilt from `main` after every merge. It is unstable and debug-signed, so it
can't update (or be updated by) a release install, and the app never offers it.

## How it works

- **Identity.** Each account is an ed25519 key pair generated on the phone. The
  name, handle (`@quietfern.k3x9`) and geometric picture are derived from the
  public key, so they look the same on every phone. You can set a display name
  and bio.
- **Feeds.** Everything you do (post, like, follow, message) is appended to your
  own log. Each entry is signed and contains the hash of the previous one, so a
  feed cannot be forged, reordered or edited by anyone who carries it.
- **Two hops.** Your phone stores the feeds of everyone within two hops of you
  and nobody else. When it meets a peer, they exchange whatever the other is
  missing for the feeds they both care about.
- **Transport.** Phones connect directly over QUIC via [iroh](https://iroh.computer),
  with NAT hole-punching and public relays as a fallback. A node's network
  address is its public key, so there is nothing to register.
- **Photos.** Up to four images per post, and a profile photo. A post carries a
  small blurred preview; the full image travels separately and is fetched
  automatically from people you follow, and from friends of friends when you
  tap (or on Wi-Fi, if you turn that on). A storage limit in Settings bounds
  the image cache; your own images are never evicted.
- **Private messages.** Encrypted end to end (X25519, ChaCha20-Poly1305). The
  recipient is not visible on the feed; readers trial-decrypt.
- **Group chats.** Up to 32 people, encrypted end to end. The person who
  creates a group can add, remove and rename; someone removed can't read what
  comes after.
- **Calls.** One-to-one voice and video calls, phone to phone over the same
  connections (Opus audio, H.264 video), relayed when a direct path isn't
  possible.
- **Background sync.** A foreground service keeps your phone a full relay while
  it is charging on Wi-Fi, syncs lightly the rest of the time, or stays on if you
  choose.
- **Pubs.** Optional always-on nodes that hold and forward feeds and images so
  posts arrive while their author's phone is off. A pub cannot read messages or
  forge posts, and it does not connect its members to each other's networks.
  The app joins the default pubs listed in [`pubs.json`](pubs.json), picks up
  to two more from their directories on its own, and you can add any pub by
  its invite code.

Details: [Architecture](docs/ARCHITECTURE.md) · [Protocol](docs/PROTOCOL.md) ·
[Evaluations](docs/EVALS.md) · [End-to-end tests](docs/E2E.md) · [Brand](brand/BRAND.md)

## Run a pub

On any always-on Mac, Linux machine or Raspberry Pi:

```sh
curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh | sh
```

On Windows, in PowerShell run as administrator:

```powershell
irm https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.ps1 | iex
```

The installer downloads the latest release, checks it against `SHA256SUMS`, and
sets the pub up as a service. A new pub joins the default pubs, so phones can
find it on their own; it also prints an invite code to paste in **Settings →
Pubs**. Docker, flags, logs and updates: [docs/RUN_A_PUB.md](docs/RUN_A_PUB.md).

## Build from source

Requirements: Rust (via rustup) with the `aarch64-linux-android` and
`x86_64-linux-android` targets, `cargo-ndk`, JDK 17, and the Android SDK with
NDK 27.

```sh
scripts/build-release.sh          # Rust core → Kotlin bindings → APK
cargo test --workspace            # core tests
cargo run -p hop-cli -- sim       # multi-node simulation
```

## Repository

| Path | Contents |
|---|---|
| `crates/hop-proto` | message format, signing, names, DM envelopes, invites |
| `crates/hop-store` | SQLite storage, validation, hop graph, views |
| `crates/hop-net` | iroh endpoint; sync, image and call protocols |
| `crates/hop-media` | Opus audio, jitter buffer, rate control for calls |
| `crates/hop-core` | `HopNode`, the API exported to Kotlin with uniffi |
| `crates/hop-cli` | `hop` command line client and simulator |
| `crates/hop-pub` | the pub server |
| `android/` | the app, Kotlin and Jetpack Compose |
| `brand/` | logo, icon, colour and type tokens |
| `scripts/` | build, packaging, pub installers, end-to-end drivers |
| `pubs.json` | the default pubs |

## Limits

Hop is early software. Counts of likes and replies reflect the feeds your phone
holds. Deleting a post hides it everywhere, but the signed entry stays in your
feed. One identity lives on one phone at a time.

## Contributing

Bug reports, fixes and ideas are welcome. Start with
[CONTRIBUTING.md](CONTRIBUTING.md); [AGENTS.md](AGENTS.md) is the full guide
to the code, the tests and the protocol rules that keep every version of Hop
compatible. Everyone taking part follows the [Code of Conduct](CODE_OF_CONDUCT.md).
Report security problems privately, as described in [SECURITY.md](SECURITY.md).

## License

MIT
