# Google Play

How to build, sign and describe the Google Play edition of Hop. Nothing here
uploads anything: the upload and every Play Console form are done by hand.

## The Play build

`playRelease` is a build type next to `release` (GitHub) in
`android/app/build.gradle.kts`. It is `release` with three differences:

- `BuildConfig.UPDATER = false` and `BuildConfig.STORE = "play"`: the app never
  checks GitHub Releases, Settings says "Updates come from Google Play", and R8
  removes the download, checksum and install code (`UpdateManager.check` and
  `update` return at once when the updater is off, so `Installer` and the
  GitHub release source are dropped; check `mapping.txt`).
- `src/playRelease/AndroidManifest.xml` removes `REQUEST_INSTALL_PACKAGES` and
  the updater's `InstallResultReceiver`, as F-Droid builds do. It also removes
  the Jam's background-play service (`JamPlaybackService`, type `mediaPlayback`)
  and `FOREGROUND_SERVICE_MEDIA_PLAYBACK`: on Play a Jam doesn't play in the
  background (see "Builds and editions").
- It is built as an Android App Bundle (`.aab`) holding both ABIs; Play splits
  it per device.

The GitHub APKs (`assembleRelease`, `scripts/build-release.sh`) and the F-Droid
builds (`-Phop.fdroid=true`, `fdroid/social.hop.yml`) are unchanged.

## Builds and editions

There are three builds of the same app. The GitHub release and the F-Droid
build carry the full feature set; the Play build a reduced one. Every
difference in the app's code goes through `social.hop.Edition`
(`android/app/src/main/java/social/hop/Edition.kt`), which reads
`BuildConfig.STORE` and `BuildConfig.UPDATER`; `EditionTest` pins this table.

| Feature | GitHub | F-Droid | Play | Reason |
|---|---|---|---|---|
| In-app updates (`Edition.updater`) | On | Off | Off | F-Droid and Play install updates themselves; Play forbids apps that update themselves, so `REQUEST_INSTALL_PACKAGES` and the install receiver are removed from the manifest too. |
| Jam keeps playing in the background (`Edition.jamBackgroundPlay`) | On | On | Off | YouTube's embedded-player terms don't allow playing a video nobody can see. On Play a Jam pauses on the phone when Hop is hidden and picture-in-picture is the way to keep watching; the `mediaPlayback` service and its permission are removed from the Play manifest. Audio mode never opens picture-in-picture (there's nothing to watch): elsewhere it plays on behind the media notification, on Play it pauses on the phone when Hop is left. |
| "Updates come from …" in Settings (`Edition.updatesFrom`) | Update checker | F-Droid | Google Play | Follows the updater. |

## Building and signing

On the maintainer's Mac:

```sh
source ~/hop-setup/env.sh
HOP_VERSION=0.6.0 scripts/build-play.sh
```

The script builds the core (`SKIP_CORE=1` reuses `jniLibs`), runs
`./gradlew :app:bundlePlayRelease`, then checks the bundle: both cores present,
every native library 16 KB aligned, no `REQUEST_INSTALL_PACKAGES` or
`QUERY_ALL_PACKAGES`, the target SDK, and the signer. It prints the path
(`android/app/build/outputs/bundle/playRelease/app-playRelease.aab`) and SHA-256.

Signing reads the same `keystore.properties` as the GitHub release, kept outside
the repo: `~/hop-setup/keystore.properties` by default (it names the keystore in
`~/hop-setup`), or `HOP_KEYSTORE_PROPERTIES=/path/to/keystore.properties`.
Never copy the keystore or its passwords into the repo. Without the file the
bundle is built unsigned, which Play Console rejects.

### Play App Signing

Play re-signs what it delivers. Decide once, when creating the app:

- **Use the existing Hop key as the app signing key** ("Use a different key" →
  export it with Play's PEPK tool, run locally against the keystore in
  `~/hop-setup`). Play-installed Hop then has the same signer as the GitHub APKs,
  so people can move between the two without reinstalling (versionCode still
  has to go up). Then register an upload key: either the same key or a new one
  kept next to it in `~/hop-setup`.
- **Let Google generate the app signing key.** Simpler, but a Play install and a
  GitHub install can't update each other: moving between them means
  uninstalling, which erases the account unless the backup words are kept.

Either way the bundle you upload is signed with the **upload key**.

### Version codes

Play needs a higher versionCode for every upload. `HOP_VERSION=X.Y.Z` gives
`X*10000 + Y*100 + Z`, the same as the GitHub APK of that version, which is fine
(they are different distribution channels). A Play-only rebuild of the same
version needs `-Phop.versionCode=` with a higher number.

## Play requirements checked

| Requirement | Status |
|---|---|
| Target API level | **Not met for new apps.** Since 31 August 2026 new apps and updates must target Android 16 (API 36); the app targets 35 (`compileSdk`/`targetSdk` 35, AndroidX pinned to API 35, see `gradle/libs.versions.toml`). Moving to 36 is its own change for every build: install the API 36 platform, unpin AndroidX, review the Android 16 behaviour changes (predictive back, large-screen orientation and resizability, JobScheduler quotas, edge-to-edge) and rerun the e2e suites. Play rejects the upload until then (an extension to 1 November 2026 has passed). |
| 16 KB page sizes | Met. `libhop_core.so` is linked with 16 KB `LOAD` alignment (Rust's Android targets with NDK 27.2 use `max-page-size=16384`), and so are the AndroidX, CameraX and JNA libraries in the bundle. `build-play.sh` checks every one. AGP stores them uncompressed and aligned in the bundle. |
| No `QUERY_ALL_PACKAGES` | Met (checked by the script). |
| No self-updating | Met: no `REQUEST_INSTALL_PACKAGES`, no update download code. |
| Foreground service types | Declared: `HopService` `specialUse` (peer-to-peer replication, with a `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` explanation); `CallService` `microphone\|camera\|specialUse`. Both need the Play Console declaration (below). |
| Privacy policy | https://hop.nareshkarthigeyan.com/privacy, also linked in Settings → About & support. |
| Account deletion | In app: Settings → Account → Delete account (deletes posts and likes, clears the profile, unfollows everyone, erases the key and data on the phone). Web: https://hop.nareshkarthigeyan.com/privacy#retention. |

## Play Console declarations

- **App access**: no login. Onboarding creates a key on the phone; reviewers can
  tap through it. Mention that the app is peer-to-peer and shows little until
  it has friends (an invite code to a test account helps the reviewer).
- **Ads**: no ads.
- **Foreground service permissions**:
  - `FOREGROUND_SERVICE_SPECIAL_USE`: "Hop has no servers. While the person has
    chosen Always on or Full relay, the phone keeps live peer-to-peer
    connections to friends' phones to send and receive their signed posts and
    messages." Plus a short video of turning it on in Settings → Network & data
    and the persistent notification.
  - `FOREGROUND_SERVICE_MICROPHONE` / `FOREGROUND_SERVICE_CAMERA`: voice and
    video calls continuing with the screen off. Video of a call.
- **Full-screen intent** (`USE_FULL_SCREEN_INTENT`): Hop is a calling app;
  incoming calls ring full screen. Choose "Calling".
- **`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`**: only asked when the person turns
  on Always on, which keeps peer connections open; Hop has no push server
  (no Firebase), so without it messages and calls can't arrive. Be ready to
  justify it; if Play refuses, the fallback is to drop the direct request and
  only link to the battery settings screen.
- **Content rating**: social and communication; users interact and share
  content; no moderation by the developer beyond blocking and muting on the
  phone. Answer the questionnaire accordingly.
- **Target audience**: 13+ (or 18+). Not for children.
- **News app**: no.

## Data safety form

Based on what the app does, not on what it could do. "Collected" in Play's
terms means sent off the phone to the developer or a service acting for them.
Hop sends data to other people's phones (which Play treats as the user's own
choice, not collection or sharing) and to pubs. **The default pub in
`pubs.json` is run by the developer**, so what it stores counts as collected.
Pubs people add themselves are third parties the user chose.

**Does the app collect or share any of the required user data types?** Yes.

**Is all of the user data collected by the app encrypted in transit?** Yes
(QUIC with TLS 1.3 to every peer, pub and relay; HTTPS for pubs.json, link
previews and, in the GitHub build only, update checks).

**Do you provide a way for users to request that their data is deleted?** Yes:
in the app (Settings → Account → Delete account) and at
https://hop.nareshkarthigeyan.com/privacy#retention.

Data types (purpose for all: **App functionality**; none used for ads,
analytics, personalisation or fraud prevention; none shared with third parties
by the developer):

| Data type | Collected | Optional | Why |
|---|---|---|---|
| Personal info → Name | Yes | Yes | The display name in the public profile, replicated to friends and stored by the default pub. |
| Personal info → User IDs | Yes | No | The public key / @handle that identifies the account. |
| Photos and videos → Photos | Yes | Yes | Profile photo and pictures in posts; pubs cache them so friends can fetch them. |
| App activity → Other user-generated content | Yes | Yes | Posts, replies, polls. |
| App activity → Other actions | Yes | Yes | Likes, reposts, follows (public, signed messages in the feed). |
| Messages → Other in-app messages | No | | Private and group messages, voice notes and chat photos are end-to-end encrypted; pubs and relays store or pass only ciphertext. Play doesn't require end-to-end encrypted data to be declared, but say so in the description. |
| Audio → Voice or sound recordings | No | | Calls are peer-to-peer and not recorded; voice notes are end-to-end encrypted (as above). |
| Location, contacts, calendar, financial info, health, web browsing, device or other IDs, crash logs, diagnostics, app info and performance | No | | Hop has no analytics, crash reporting or advertising SDKs, and never reads contacts or location. |

**Shared**: none. Relays (iroh's public relays) and pubs see IP addresses and
encrypted traffic to pass it on; they act as service providers for delivery,
which Play doesn't count as sharing. Link previews and YouTube embeds are
fetched by the phone directly from the linked site when the person has them on
(Settings → Privacy & safety), so that site sees the phone's IP address; the
developer receives nothing. While the person is in a Jam, the phone looks up the
playing song's tempo (for the head-bob animation) on Deezer's public API,
sending only the song's title and artist; Deezer sees those and the phone's IP
address, and the developer receives nothing. Song suggestions in a Jam ("Because
<song>", Up next's Suggested and Keep it going), search completions and playlist
imports are fetched by the phone from YouTube and YouTube Music directly, the
same way playback is: YouTube sees the video id or words asked about and the
phone's IP address; there is no Hop server or API key in between. The music
library (saved songs, playlists, Recently played) stays on the phone.

**Exchange rates**: for bill splits in more than one currency, Hop asks
frankfurter.app (the European Central Bank's daily reference rates) for rates;
only currency codes are sent ("from=INR"), never amounts, names or anything
about the person. The phone caches them and works offline. It can be turned off
in Settings → Privacy & safety → Exchange rates; then a cross-currency payment
asks for the rate by hand.

**Ephemeral processing**: calls (audio and video frames) are relayed only when
a direct connection can't be made, and never stored.

Check the answers again whenever a release adds a network service, an SDK or a
new kind of data, and keep the privacy policy in step.

## Store listing

- Short description and screenshots: `fastlane/metadata/android/en-US/` (shared
  with F-Droid) and `brand/screenshots/`.
- Contact email and website: https://hop.nareshkarthigeyan.com.
- Say in the description that Hop has no servers, that messages are end-to-end
  encrypted, and that deleting the account can't recall copies already on
  other people's phones.
