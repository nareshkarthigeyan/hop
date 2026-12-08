# Security policy

Hop's privacy and integrity rest on a few pieces of cryptography and on the
signed release chain. If you find a way to break them, please tell us
privately first.

## Reporting a vulnerability

Use GitHub's private reporting: open the repository's **Security** tab and
choose **Report a vulnerability**
([direct link](https://github.com/nareshkarthigeyan/hop/security/advisories/new)).
The report is visible only to the maintainer until an advisory is published.

Please do **not** open a public issue, pull request or discussion for a
security problem, and do not post proofs of concept publicly before a fix is
released.

A useful report says:

- what is affected (component, file or message type) and which version or commit
- what an attacker can do, and what they need first (a position in the follow
  graph, a pub, a network position, physical access to a phone)
- steps or a test that reproduces it; a failing Rust test or a `hop` CLI
  script is ideal

You should get an acknowledgement within a week. We will work on a fix with
you, agree on a disclosure date, and credit you in the advisory and the
release notes unless you would rather not be named.

## Scope

In scope:

- **Cryptography and identity**: ed25519 identities, the 24-word backup,
  key derivation, anything that lets one key act as another.
- **Message signing and feeds**: forging, reordering or editing a signed
  message; canonical-encoding or id collisions; fork handling; anything that
  makes a node accept a message it should refuse, or panic on one.
- **Private messages and group chats**: reading a DM or group message you are
  not a recipient of, learning a DM's recipient from the feed, keeping access
  to a group after removal, forging a group event.
- **The sync, blob and call protocols** (`hop/sync/1`, `hop/blob/1`,
  `hop/call/1`): crashes, unbounded memory or disk use, leaking feeds outside
  the receiver's replication set.
- **The in-app updater**: installing an APK that is not signed with the Hop
  release key, bypassing the `SHA256SUMS` check, downgrades.
- **Pubs** (`hop-pub`) and the pub installers (`install-pub.sh`,
  `install-pub.ps1`): remote crashes or resource exhaustion, reading private
  content, a pub merging its members' networks, installer download or
  checksum bypasses, privilege problems in the services they set up.

Out of scope:

- How Hop is designed to work (see "Limits" in the README): counts are local
  views, a deleted post's signed entry stays in its feed, posts are public to
  everyone who replicates your feed, and the peers you connect to see your
  network address.
- Availability of iroh's public relays or of GitHub.
- Attacks that need an unlocked phone with Hop open, or root on it.
- Denial of service by sheer volume from many machines.

## Supported versions

Only the **latest release** receives security fixes. The app updates itself
from GitHub Releases, and `install-pub.sh` / `install-pub.ps1` install the
latest release when run again.

| Version | Supported |
|---|---|
| latest release | yes |
| anything older | no |
