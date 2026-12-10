# Hop on F-Droid

`social.hop.yml` is Hop's build recipe for
[fdroiddata](https://gitlab.com/fdroid/fdroiddata), the repository F-Droid
builds its apps from. The copy here is the one to submit; fdroiddata owns it
once it is merged, and its bot keeps it up to date from then on.

## What F-Droid builds

- From source, at the release tag `vX.Y.Z`, signed with F-Droid's own key
  (so it can't update over a GitHub install, or the other way round).
- Two APKs per version, one per ABI, each with only its own `libhop_core.so`:
  arm64-v8a with version code `10 * code + 1`, x86_64 with `10 * code + 2`,
  where `code = MAJOR*10000 + MINOR*100 + PATCH`. The Rust core is built in
  the recipe (rustup, cargo-ndk, `HOP_ABIS=<abi> scripts/build-android.sh`,
  which also regenerates the uniffi bindings).
- With `-Phop.fdroid=true`: no in-app updater (no update checks, no update
  card) and no `REQUEST_INSTALL_PACKAGES` permission.
- New versions are found through `version.txt`, an asset of every GitHub
  release from this change on
  (`releases/latest/download/version.txt`: `versionName=` and
  `versionCode=` lines). F-Droid can't compute the version code from the tag
  itself, and the tagged commit doesn't carry the version.
- Store text and screenshots come from `fastlane/metadata/android/en-US/`.
  `changelogs/default.txt` shows for versions without their own text; see
  `scripts/fdroid-changelog.sh`.

## Before submitting

1. Merge the pull request that added this directory.
2. Wait for the first release that contains it. Releases before it have no
   `hop.fdroid` switch and no `version.txt`, so F-Droid can't build them.
3. If that release isn't 0.4.0, change `versionName`, `versionCode`
   (`10 * code + 1` and `+ 2`), `commit` (`vX.Y.Z`), `CurrentVersion` and
   `CurrentVersionCode` (the `+ 2` one) in `social.hop.yml`, and rename the
   `changelogs/4001.txt` / `4002.txt` files (or run
   `scripts/fdroid-changelog.sh`).
4. Optional, but it is what reviewers do first: check it with fdroidserver
   in a clone of fdroiddata (`fdroid readmeta`, `fdroid lint social.hop`,
   `fdroid rewritemeta social.hop`, then `fdroid build -v -l social.hop`).

## Submitting

1. Fork https://gitlab.com/fdroid/fdroiddata on GitLab.
2. In the fork: create a branch `social.hop`, add this file as
   `metadata/social.hop.yml`, commit with the message
   `New app: social.hop (Hop)`, and push.
3. Open a merge request against `fdroid/fdroiddata` `master`, choose the
   **App inclusion** template, and fill it in (text below).
4. The merge request's CI runs lint and a full build of the recipe. Answer
   the reviewers there; the usual requests are small recipe changes.

### Merge request text

> **New app: Hop** (`social.hop`)
>
> Hop is a Twitter-style social network with no servers: every account is an
> ed25519 key on the phone, every account writes a signed, hash-chained feed,
> and phones replicate the feeds of everyone within two hops of the follow
> graph, peer to peer over iroh (QUIC). Private messages, group chats and
> calls are end-to-end encrypted.
>
> - Source: https://github.com/nareshkarthigeyan/hop (GPL-3.0-or-later). I am the author.
> - Build: Kotlin/Compose app plus a Rust core (`crates/hop-core`), built from
>   source in the recipe with rustup and cargo-ndk; uniffi Kotlin bindings are
>   regenerated during the build. One APK per ABI (arm64-v8a, x86_64) with
>   `VercodeOperation`.
> - No Google Play Services, Firebase, ML Kit or other proprietary
>   dependencies. Gradle dependencies are AndroidX, Compose, CameraX, ZXing
>   (`zxing-android-embedded`), kotlinx-coroutines and JNA (`jna@aar`, for
>   uniffi).
> - The in-app updater (GitHub Releases) is compiled out of this build with
>   `-Phop.fdroid=true`, which also drops `REQUEST_INSTALL_PACKAGES`.
> - Auto-update: `UpdateCheckMode: HTTP` reads `version.txt` from the latest
>   GitHub release, because the version code (`MAJOR*10000 + MINOR*100 +
>   PATCH`) can't be derived from the `vX.Y.Z` tag by a regex and the tagged
>   commit doesn't contain the version (CI can't push version bumps to the
>   protected `main`).
> - Network services: on first start the app joins the project's default
>   "pubs", always-on relay nodes listed in `pubs.json` in the repository and
>   refreshed from GitHub at most once a day. Pubs run `hop-pub`, which is
>   part of the same GPL-3.0-licensed repository and which anyone can host; users
>   can remove the default pubs, turn off automatic pubs, or add their own in
>   Settings, and the app still syncs directly between phones without any pub.
>   Connections also use iroh's public relays (n0), which run the open-source
>   `iroh-relay`. I don't think this is NonFreeNet, since all the server
>   software is free, but I'm happy to add it if you disagree.
> - Store metadata (description, screenshots, icon, changelogs) is in
>   `fastlane/metadata/android/en-US/`.

## Anti-features to expect

None are declared. A reviewer may ask for **NonFreeNet** because the app
joins the project's own pubs by default; the text above makes the case
against it (all server software is free and self-hostable, and pubs are
optional).

## Reproducible builds

Not set up: F-Droid signs with its own key. To ship the developer-signed
APK instead, F-Droid's build would have to be byte-identical to an APK the
project publishes. Three things stand in the way:

- **The APKs differ by design.** The GitHub APK is universal and keeps the
  updater; F-Droid's are per-ABI and built with `-Phop.fdroid=true`. The
  release workflow would have to also build, sign and publish
  `-Phop.fdroid=true -Phop.abi=<abi>` APKs, which the recipe would then
  name in `Binaries:`, with `AllowedAPKSigningKeys:
  1040ce006fbbbcd9d98ddbed2c9b4694489414db27ff0470b17b6a6357a6dd46`.
- **The Rust core embeds build paths today.** A plain release build of
  `libhop_core.so` contains hundreds of absolute paths (source tree and
  `~/.cargo`). With `--remap-path-prefix` for the tree, `~/.cargo` and
  `~/.rustup` in `RUSTFLAGS`, plus `-ffile-prefix-map` for the C parts
  (SQLite, ring), two arm64 builds of the same commit in different
  directories on one Mac came out byte-identical, with no host paths left.
  `build-android.sh` would need those flags, and rustc, cargo-ndk and the
  NDK would have to be pinned identically in CI and in the recipe.
- **Linux builds weren't compared.** The GitHub runner and F-Droid's
  Debian server were never checked against each other, and neither was the
  Gradle side (R8, baseline profiles).
