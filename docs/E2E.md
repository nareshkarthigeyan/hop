# End-to-end testing

This page covers what the end-to-end suite runs, how to run it, and the latest results. Every run uses the **signed release APK** (R8-minified, real Rust core, no demo mode) on two emulators. They talk to each other the way two real phones would: through iroh's public relays and discovery. The suite never adds a LAN shortcut or an `adb forward`.

## Setup

| | |
|---|---|
| Phones | AVDs `hop1` (`emulator-5554`) and `hop2` (`emulator-5556`), Android 15, arm64 images (the same `.so` that real phones load), run headless |
| APK | `android/app/build/outputs/apk/release/app-release.apk`, versionName 0.1.0 (1), arm64-v8a + x86_64 |
| Driver | `scripts/e2e/two_phones.py` (scenario) and `scripts/e2e/hopui.py` (adb, uiautomator and screenshot helpers). The UI is driven by Compose test tags, exposed as resource ids. |
| Mock peers | `target/debug/hop run --control` (CLI nodes C and D, driven over stdin) and `target/debug/hop-pub` |

```sh
source ~/hop-setup/env.sh
scripts/build-release.sh                      # builds the core and the APK, verifies the signature, prints path + SHA-256
emulator -avd hop1 -port 5554 -no-window -no-audio -no-snapshot &
emulator -avd hop2 -port 5556 -no-window -no-audio -no-snapshot &
cargo build -p hop-cli -p hop-pub
python3 -u scripts/e2e/two_phones.py --peers --shots brand/screenshots/e2e
```

Every step prints `PASS`/`FAIL` with its timing. When a step fails, the script saves `fail-A.png`/`fail-B.png` and both logcats to `$HOP_E2E_SHOTS` (default `/tmp/hop-e2e/shots`). Every CLI and pub process it starts is killed on exit.

## Screenshots without an emulator

For UI work you rarely need a phone. [Roborazzi](https://github.com/takahirom/roborazzi) (Apache-2.0) renders any composable on the JVM through Robolectric, with real fonts and Hop's theme, in seconds:

```sh
cd android
./gradlew --max-workers=3 :app:recordRoborazziDebug                                   # every shot
./gradlew --max-workers=3 :app:recordRoborazziDebug --tests 'social.hop.screenshots.ShowcaseTest'   # one class
open app/screenshots/                                                                   # the PNGs (git-ignored)
```

The tests live in `android/app/src/test/java/social/hop/screenshots/`. Each extends `ScreenshotTest`, which runs on a 1080 x 2400 px, 420 dpi phone with a plain `Application` (the core, `HopApp` and the services never start), and gives you:

- `shot(name, dark = false, frame = Frame.Phone) { ... }`: one PNG, `screenshots/<name>.png`.
- `shots(name, frame) { ... }`: `<name>-light.png` and `<name>-dark.png`.
- Frames: `Frame.Phone` (exactly 1080 x 2400 on the theme background), `Frame.Component` (wraps the content with a 16 dp margin) and `Frame.Pixels(px, background)` (an exact square, for icons).

Motion is off (`reducedMotion = true`), so every shot is deterministic. To add a screen, pass it fake data, not a ViewModel:

```kotlin
class InboxShots : ScreenshotTest() {
    @Test
    fun empty() = shots("inbox-empty") {
        InboxContent(threads = emptyList(), onOpen = {})
    }

    @Test
    fun threeThreads() = shots("inbox-three") {
        InboxContent(threads = listOf(fakeThread("Ana"), fakeThread("Bo"), fakeThread("Cy")), onOpen = {})
    }
}
```

`ShowcaseTest.kt` is the minimal example. Screenshot tests only run for a Roborazzi task (or with `-Phop.screenshots=true`), so `:app:testDebugUnitTest` stays as fast as before. The first run downloads Robolectric's Android 15 jar (about 200 MB) once.

## Results: release APK, 2026-12-08 (final run, all green)

| # | Step | Result | Step time | Propagation |
|---|---|---|---|---|
| 1 | Install the release APK on both emulators | PASS | 2.1 s | |
| 2 | A onboards and creates an invite (277-char `hop1.` code) | PASS | 23.5 s | |
| 3 | B onboards **with airplane mode on**, pastes the code, sees the offline banner, then goes online | PASS | 48.4 s | |
| 4 | Both see each other in Following/Followers | PASS | 31.4 s | |
| 5 | A posts; B's Home shows it live | PASS | 20.4 s | arrived in 2.1 s |
| 6 | B likes and replies | PASS | 17.0 s | |
| 7 | A gets the like and reply notifications and sees the reply in the thread | PASS | 18.4 s | 18.4 s |
| 8 | DMs both ways | PASS | 43.7 s | A→B 7.1 s, B→A 3.1 s |
| 9 | Profile post/follower/following counts are right on both sides | PASS | 34.2 s | |
| 10 | B edits their display name; A sees the new name | PASS | 22.2 s | 7.0 s |
| 11 | Force-stop A, B posts meanwhile, relaunch A: data persists and sync resumes | PASS | 24.8 s | resynced 9.0 s after relaunch |
| 12 | Airplane mode on B: offline banner, post queued, delivered on recovery | PASS | 26.8 s | 8.2 s after reconnect |
| 13 | CLI peers: C (followed by B) shows on A's Network tab; D (3 hops from A) never does | PASS | 78.0 s | C on A after 9.9 s; D absent on A, present on B |
| 14 | Pub: C posts while B is stopped and A is offline, then C quits; A gets the post from `hop-pub` | PASS | 84.8 s | 27.5 s after A came back |
| 15 | A blocks C: C's posts disappear and new ones stop arriving | PASS | 72.4 s | |
| | **Total** | **15/15** | **548 s** | |

Earlier full runs of steps 1–12 passed with similar numbers: live post 2.1–2.6 s, DMs 2–7 s, rename 6.5–9 s, restart resync 7.7–20.6 s, airplane recovery 8–17 s. The variance is mostly how long the relay takes to re-establish after a restart or a network change.

Screenshots from the final run: `brand/screenshots/e2e/01-…16-*.png`.

## Other suites (same day)

| Suite | Result |
|---|---|
| `cargo test --workspace` | all pass (2 min 22 s) |
| `cargo clippy --workspace --all-targets -- -D warnings` | clean |
| Android unit tests (`testDebugUnitTest`) | 43/43 |
| Instrumented (`connectedDebugAndroidTest`) on hop1 and hop2 | 4/4 on each. `HopFlowTest` (2, UI on `FakeBackend`); `RustBackendNetworkTest` (2, two real Rust nodes in one process: invite, follow, post, like, reply, DMs, profile edit, paging; restart persistence) |

## Bugs the e2e found and fixed

| Bug | Fix | Regression test |
|---|---|---|
| Release build crashed right after onboarding: `NoSuchMethodException: WorkDatabase_Impl.<init>` (R8 stripped Room/WorkManager constructors) | Keep rules in `proguard-rules.pro` for Room, WorkManager, JNA and `uniffi.hop.**` | e2e step 2+ on the minified APK |
| iroh on Android could not read system DNS (`ndk_context not initialized`), so relay and discovery lookups failed | JNI `HopAndroid.installContext` → `install_android_jni_context`, called before the node opens | e2e (all networked steps); logcat shows `android context installed` |
| `create_invite` panicked with "there is no reactor running" while waiting for a relay address | Sleep is now created inside the runtime (`my_addr_settled`) | `hop-core/tests/api.rs::create_invite_while_relay_is_unreachable_does_not_panic` |
| A truncated or damaged invite showed `encoding error: bad base32…` | Human errors: "this invite code is incomplete or damaged…" and "that isn't a Hop invite…" | `hop-proto` `truncated_code_gets_a_human_error`; `InviteCodesTest` |
| The offline banner never appeared (the node still reported a relay URL and peers after the network was gone) | The banner reads the OS network state (`ConnectivityManager`) | e2e steps 3 and 12 |
| Paging cursor skipped or duplicated reposts and likes (cursor was `ts`, but lists sort by repost or like time) | `PostView.sort_ts` / `repost_ts`; the app pages on `sortTs` | `timeline_paging_with_sort_ts_visits_every_post_once`, `likes_by_pages_by_like_time` |

Harness-only issues (not app bugs):
- `adb input text` drops characters in long strings. The driver now types in chunks, reads the field back and retries.
- A stale `hop-pub` from an aborted run held UDP 7788. The driver now kills every child process on exit and shows the pub's error.

## 0.2 (release APK 0.2.0, 2026-12-08)

Driver: `scripts/e2e/v02.py` (reuses `two_phones.py`/`hopui.py`). Phones: AVDs `e2eA` (`emulator-5560`) and `e2eB` (`emulator-5562`), Android 15, headless, emulated cameras. Peers: CLI nodes C ("Cora Cli") and D ("Dino Cli") over `hop run --control`, and a throwaway `hop-pub` on port 7790 that the driver adds through **Settings → Network & data → Pubs**. The baked default pub is offline here; it neither slowed nor broke any step. The final full run (run6) used build r9, which has every fix below.

```sh
python3 -u scripts/e2e/v02.py --apk <signed release apk> --workdir /tmp/hop-e2e-v02 --shots brand/screenshots/e2e-v02 --keep-going
python3 -u scripts/e2e/v02.py --only update --update-dir <dir with hop-0.2.0-updatetest.apk, hop-0.2.1-test.apk, hop-0.2.1-test-wrongkey.apk>
```

| # | Step | Result | Timings |
|---|---|---|---|
| 1 | Install; A onboards with the 3 guideline pages and makes an invite; B accepts it; they follow each other | PASS | 37 s / 45 s / 25 s |
| 2 | A sets a profile photo; B sees it on A's post and profile | PASS | on B 2.0 s after save |
| 3a | A posts text and 2 images; B gets them live | PASS | post 2.1 s, both full images +1.9 s |
| 3a2 | Blurred preview: a two-hop author (CLI C) posts an image; B sees the blurred preview and "Tap to load", taps, gets the full image | PASS | on B's Network 9.4 s; full image 11.1 s after the tap |
| 3b | Image viewer opens; double tap zooms | PASS | |
| 3c | Offline delivery via the pub (B offline, A posts 2 images, A goes offline, B comes back) | FAIL (harness) | The post did reach B through the pub (the screenshot shows it), but the driver could not see the pub's counters: hop-pub logs to stdout, which the driver threw away, and 3c reused 3a's photos, so no new blobs. Both are fixed in the driver, but the step was not run again. |
| 4 | B replies; on A the reply shows expanded, then folds after about 6 s | PASS in run4 and run5 (reply 2.0 s, folded 4.2–4.3 s after it appeared); FAIL in run6 | In run6 the failed 3c left B in airplane mode. The driver now always restores the network. |
| 5 | Notifications: Reply and Mention cards, grouped likes from CLI nodes | PASS | 12.4 s; "Cora and Dino liked your post" |
| 6 | Group of A, B and CLI C: messages every way, rename, remove C; C can't read later messages | PASS | A→B 21 s, B→A 8 s, C→A+B 3.9 s, rename 2.0 s, after removal 8.0 s; C member=false |
| 7 | Voice: full-screen incoming on B, active ≥ 20 s, mute propagates, speaker toggle, end | PASS | incoming 2.4 s, active 5.0 s after accept, ran 0:29, mute 2.2 s, unmute 2.0 s, end 2.2 s |
| 8a | Video: frames both ways, flip camera, camera off/on, PiP, end | PASS | incoming 2.9 s, remote video 6.3 s after accept, camera off 2.1 s / on 2.9 s, PiP on both |
| 8b | Decline, busy (B in a call with C), missed | PASS | each shown 2.0 s after the action |
| 9 | In-app update: card, download, SHA-256 check, signer check, installer prompt; a wrongly signed APK is refused | NOT RUN on the final build | The `updateTest` build type, fake feed and APKs (0.2.1-test, versionCode 3, same key; and a copy signed `CN=Not Hop`) are ready. The step itself was not run in the time box. `UpdateFeedTest` checks that the release build has no feed override, so it uses GitHub. |
| 10 | 0.1 regression (run6) | DMs PASS (A→B 6.6 s, B→A 2.1 s); rename PASS (15.5 s); restart PASS (resynced 8.0 s); 2-hop CLI peers PASS (C on A's Network 9.3 s, D never); pub PASS (13.7 s after A came back); block PASS; **live post FAIL, airplane recovery FAIL** | Both failures are the same symptom: a new post was not seen on the other phone's Home within 90 s and 180 s. On B's Home, an older thread with replies sat above newer posts, so the post was probably below the fold (0.2 activity ordering) rather than undelivered; DMs and 2-hop delivery worked at the same time. Not investigated (time box). Like/reply/notification depend on the live post and failed with it; they passed in run4. |

### Rerun on the live-feed fix (run7, 2026-12-08)

Release APK built from 39efad6 (same app and core as the final commit), SHA-256 `2caa221ea132cde641d786d59a027845416b6384f5e090ee5b920d3869763f80`, versionName 0.2.0, versionCode 2. Phases onboarding, avatar, images, folding and regression ran from a fresh install: 20/20 PASS. Only the reruns of earlier failures are listed here.

| # | Step | Result | Timings |
|---|---|---|---|
| live feed | Someone else's new post on B's Home (39efad6) | PASS | at the top: shown as the first post 4.1 s after A sent it, no pill; scrolled down: "New posts" pill 2.1 s after send, the post stays off screen until the pill is tapped, then the list goes to the top with it first and the pill goes away |
| 3c | Offline delivery via the pub (B offline, A posts 2 fresh images, A offline, B back) | PASS | pub held the post and both blobs when the composer closed; B got the post 8.8 s and both full images 2.0 s after coming back, with A offline |
| 4 | Reply folding | PASS | reply on A 2.1 s after send; folded 4.3 s after it appeared ("Hushed replied") |
| 10 | Live post, like and reply, notifications, airplane recovery | PASS | live post on B's Home 2.2 s; like + reply 15.7 s; A sees both notifications and the reply 19.2 s; airplane: offline banner, queued post on A 11.1 s after reconnect. DMs, rename, restart, 2-hop, pub and block passed again |
| 9 | In-app update (`updateTest` 0.2.0 → 0.2.1-test, versionCode 3, local feed) | PASS | wrongly signed APK (`CN=Not Hop`, checksum matching) refused: "This update isn't signed by the same key as your Hop. Nothing was installed.", version unchanged; real APK: SHA-256 checked against SHA256SUMS, signer checked, system installer prompt 72.8 s after Update, installed versionName 0.2.1-test / versionCode 3, app opens |

Release build updater wiring (checked in code): `BuildConfig.UPDATE_FEED_URL` is empty outside `updateTest` (the release APK contains no `10.0.2.2`), so it uses `GitHubReleaseSource` on `https://api.github.com/repos/nareshkarthigeyan/hop/releases/latest`; it picks the first non-draft, non-prerelease asset named `hop-*.apk` (e.g. `hop-0.2.0.apk`) and `SHA256SUMS`, and `Checksums.parse` reads `<sha256>  <filename>` lines as written by `scripts/make-sums.sh`.

Driver: the 3c step was decorated wrongly in the uncommitted fix (the step wrapper sat on the helper), now fixed; the fake feed's port is `HOP_E2E_UPDATE_PORT` and must match the `updateTest` build (`-Phop.updateFeed`).

Suites on the final commit: `cargo test --workspace` 130 passed; `cargo clippy --workspace --all-targets -- -D warnings` clean; `testDebugUnitTest` 101 passed.

Call quality (run6, emulators on one Mac, direct path):

| | Voice A | Voice B | Video A | Video B |
|---|---|---|---|---|
| Path | direct | direct | direct | direct |
| RTT | 1 ms | 1 ms | 16 ms | 13 ms |
| Loss | 0 % | 0 % | 0 % | 0 % |
| Jitter | 5.6 ms | 5.7 ms | | |
| Audio frames sent / received / played / concealed | 1463 / 1711 / 1707 / 2 | 1711 / 1463 / 1458 / 8 | | |
| Video kbps; frames delivered; dropped at send; keyframe requests | | | 151; 1205; 0; 1 | 162; 1114; 0; 3 |
| App (`HopCall`): mic/rx frames, underruns, GC per 5 s | 1508/1509, 1 underrun, 2 GCs (44 ms) | 1508/1510, 1 underrun, 2 GCs (40 ms) | | |

GC pressure from `List<Short>` audio is negligible: 2 collections per 5 s, 25–45 ms in total. A `ByteArray` variant isn't needed.

Screenshots: `brand/screenshots/e2e-v02/`.

### Other suites (final commit)

| Suite | Result |
|---|---|
| `cargo test --workspace` | pass |
| `cargo clippy --workspace --all-targets -- -D warnings` | clean |
| Android unit tests (`testDebugUnitTest`) | pass |
| Instrumented (`connectedDebugAndroidTest`) on e2eA and e2eB | 27/27 on each (second run). The first run had two flakes: `CallNotificationsTest` once on e2eA, and a Compose `SlotTable` crash during activity teardown in `V02FlowTest.receiveAndAnswerACall` on e2eB. Neither reproduced. |

### Bugs found and fixed

| Bug | Fix | Regression test |
|---|---|---|
| Blank avatar in a profile header opened from a post (duplicate shared-element key) | Shared-element keys are scoped by back-stack entry | e2e step 2 |
| Both phones crashed when a post with images had a reply in the feed (`BoxWithConstraints` under `IntrinsicSize.Min`) | `PostImages` lays out with a `heightFromWidth` modifier instead of SubcomposeLayout | `V02FlowTest.replyUnderAPostWithImagesDoesNotCrashTheFeed` |
| Incoming calls never rang full screen on a locked or sleeping phone: `setSilent(true)` put the notification in a silent group, so SystemUI suppressed the full-screen intent | Removed `setSilent`; added `setOnlyAlertOnce` | `CallNotificationsTest` |
| A call arriving while a chat composer had focus left the keyboard over Accept/Decline, so the call couldn't be answered | The call screen clears focus and hides the IME | `CallKeyboardTest` |
| App crashed (`ForegroundServiceDidNotStartInTimeException`) when a call ended before its foreground service started, e.g. a busy reply | `onStartCommand` always calls `startForeground` first; `stop()` defers to a start that is still in flight | `CallServiceTest` (reproduces the crash on the old code) |
| Group header said "1 people" | "1 person" | |

Diagnostics added: periodic `call stats` and final `call totals` lines in the core log; `HopCall` audio counters (frames, underruns, drops, GC) in logcat. CLI `hop run --control` gained `call`, `answer`, `hangup` (with `callstate` lines) and `postimg`.

## 0.6 groups (manual, on two emulators and a CLI peer)

Not scripted yet. A, B: phones on 0.6; C: `target/debug/hop run --control`
(commands `groups`, `gcreate`, `gadd`, `gpromote`, `gdemote`, `gowner`,
`gdesc`, `gsettings GROUP add,edit,announce`, `gsend`, `gmsgs`).

1. Added later, adder offline (the 0.5 bug): A follows B and C; C follows B.
   A creates a group with C only, then adds B while B's app is stopped
   (`adb shell am force-stop social.hop`), sends a message, and A goes
   offline (airplane mode). Start B: the group appears in Messages within
   seconds (C introduces it), with the message, a system notification
   "A added you to <group>", and "A added you to a group" in Notifications.
2. Roles: on A promote B (member sheet → Make admin). B sees the Admin
   badge, can rename, set the description and photo, add people; the
   "Members need Hop 0.6 to see admin changes" note shows in group info.
3. Photo: B picks and crops a photo; it shows in Messages, the chat top
   bar, group info and the share-to-chat sheet on A and on B.
4. Announcement mode: A turns on "Only admins can send messages"; a plain
   member's composer becomes "Only admins can send messages" (they can
   still react); `gsend` from C fails if C is a member.
5. Leave as owner: A → Leave group → pick an heir → "Hand over and leave";
   the heir shows as Owner on every phone.

## 0.9.1 games (`scripts/e2e/games.py`, debug APK, headless pair, throwaway pub)

`python3 scripts/e2e/games.py --apk … --a SERIAL --b SERIAL --shots DIR --pub-bin target/debug/hop-pub`
(`--only kill,restart,offline,back_online,race,stale`; `--only skew` on phones already set up with
`--reuse "NAME_A,NAME_B"`). 2026-12-11, emulator-5562/5564:

| Phase | Result | Detail |
|---|---|---|
| kill | PASS | A plays, backs out and is force-stopped at once; after A relaunches, B has the move in 17 s |
| restart | PASS | B answers; both apps restarted; cells 4 and 0 on both |
| offline | PASS | B in airplane mode: A's move "Move sent", turn "Waiting for B to get your move" |
| back_online | PASS | "Move delivered" 11 s after B came back, then "B's turn"; B has the move |
| race | PASS | both start Connect Four at once: both show one "Started twice" note and open the same game (converged in 40 s); starting it again opens that game |
| stale | PASS | `setprop debug.hop.games_days_ahead 4`: opening the game asks "This game has gone quiet"; Continue opens it; from the picker, Abandon leaves it and starts a new one; B sees the left game and the new one, no note |
| skew | PASS | B's clock 2 min ahead (B's move stamped 120 s after A received it); A answers at once; the answer stays on both phones after reopening (0.9.0 dropped it) |

The offline phase first failed: the move showed Delivered while B was in airplane mode. The writer
counted anything written to the connection as held, and a dead link takes writes until it times
out. Fixed in hop-net: a write counts once the peer's QUIC stack acknowledges a later packet.

## 0.9.2 multi-device: a computer and a phone, both ways round (`scripts/e2e/desktop_link.py`)

The desktop app linked to a phone's account, over iroh's public relays and discovery. The
computer is the `:desktop` `LiveLinkTest` (DesktopApp and the real core, no window); the phone is
an emulator driven through its test tags. Both directions run in turn against one phone and one
throwaway pub, as twenty named steps, and each ends with the phone signing the computer out:

1. **The phone shows a code** (Devices → Link a device → Show a code) and the computer is given
   it: `hopd1.…`, 165 characters.
2. **The computer shows a code** (`hopr1.…`, 94 characters) and waits to be dialed; the phone
   scans it (Link a device → Scan a code). This is the direction a computer takes, and the one
   the QR exists for.

```sh
source ~/hop-setup/env.sh
export CARGO_TARGET_DIR=…                 # :desktop:test loads libhop_core from $CARGO_TARGET_DIR/release
cd android && ./gradlew :app:assembleDebug && cd ..
cargo build -p hop-pub
# The computer side needs libhop_core there whatever profile it was built with, or every step
# of it fails with "The Hop core library isn't installed for this device":
cp "$CARGO_TARGET_DIR"/debug/libhop_core.dylib "$CARGO_TARGET_DIR"/release/   # or build --release
python3 -u scripts/e2e/desktop_link.py --apk android/app/build/outputs/apk/debug/app-debug.apk \
    --phone emulator-5570 --pub "$CARGO_TARGET_DIR/debug/hop-pub" --shots DIR
```

2026-12-12, AVD `atdA` (`emulator-5570`, Android ATD arm64, headless), debug APK and
debug-profile core on both sides, throwaway pub on 7791: **20/20 PASS**, 335 s of step time.
Rerun after the wait to be scanned became one cancellable call, with the computer passing the
`waitMs` the screen passes (the code's remaining life, so about ten minutes) instead of a
five-minute wait of its own. The first 20/20, on a wait taken in sixty-second turns, is below.

| Step | Given a code | Scanning a code |
|---|---|---|
| The computer starts headless | PASS | PASS |
| The code crosses | PASS 26.7 s (phone mints, 165 chars) | PASS 3.7 s + 41.0 s (computer mints 94 chars; phone reads it) |
| Both screens show the same digits; the phone approves | PASS 6.8 s (870200) | PASS 7.3 s (914780) |
| The computer opens as the same account | PASS (`@freshheron.k3wc`) | PASS (same account) |
| A post from the computer is published by the phone | PASS 27.7 s | PASS 28.1 s |
| A post from the phone reaches the computer | PASS 13.7 s (0.7 s on the computer) | PASS 14.0 s (0.7 s) |
| Signing the computer out from the phone wipes it | PASS 32.8 s | PASS 32.9 s |
| The desktop test exits 0 | PASS | PASS |

Before the directions: the pub (5.8 s), the install (3.0 s) and the phone's account and pub join
(90.6 s).

What the run showed:

- The reversed handshake works over the real network on the first dial, from a single wait. The
  request code carries no relay URL by design, so the phone has only discovery to find the
  computer's listening endpoint: the computer showed its code at 17:09:06.7 and `on_dialed`
  fired at 17:09:50.3, **43.5 s later**, which is how long the phone's own UI took. One endpoint
  stayed bound across all of it.
- That 43.5 s is the number the turn loop was risking. A sixty-second turn put the dial 16 s
  inside the first turn here; a phone that is picked up rather than driven, or any step slower
  than this emulator's, lands on a boundary, and a dial that arrives while the endpoint is being
  rebound fails with "can't reach that device". This run does not reproduce that failure — it
  shows the path that no longer has the window.
- The account is not in the request code. The computer learns it from the QUIC identity of
  whoever dialed, and the test asserts that this is the account it ends up on.
- A linked device stays signed in until signed out, so no step hangs on a session timer.
- 94 characters against 165 is what the direction saves anyone who has to type instead of scan.

The first run of the suite, 2026-12-12 on the same AVD with the computer waiting in turns:
**20/20 PASS**, 359 s of step time; the code crossed in 29.1 s and 3.7 s + 44.7 s, the digits
matched in 6.4 s (743301) and 5.2 s (296704), the computer opened as `@cheerfulcinder.hilm`,
posts crossed in 28.3 s / 31.1 s and 0.7 s / 1.2 s, and signing out wiped it in 33.0 s / 31.6 s.
Its scan landed 45 s after the code was shown, inside the first turn, which is why the suite
passed with the defect in it.

### Phone to phone (`scripts/e2e/multi_device.py`)

The same forward direction between two phones, which is what the desktop suite's first direction
mirrors. AVDs `atdA` (`emulator-5570`, main) and `atdB` (`emulator-5572`, the new device), debug
APK, no pub:

```sh
emulator -avd atdB -port 5572 -no-window -no-audio -no-snapshot &
python3 -u scripts/e2e/multi_device.py --apk android/app/build/outputs/apk/debug/app-debug.apk \
    --main emulator-5570 --linked emulator-5572 --shots DIR
```

2026-12-12: **10/10 PASS**, 301 s. Install 19.9 s; main onboards 62.7 s; main shows a code
27.9 s; the new device takes it and shows digits 54.5 s (236 652); main sees the same digits and
approves 50.6 s; the new device opens as the account 15.2 s; a post from main reaches it in
2.1 s; a post from it is published by main in 2.2 s; main lists it 21.8 s; signing out erases it
in 2.2 s.

### Bugs found and fixed

All three are in the drivers, from the screens the scan direction added. Nothing in the protocol
or the app failed in either run.

| Bug | Fix | Regression test |
|---|---|---|
| `desktop_link.py` tapped "Link a device" and waited for the code. With the choice of direction in between, it waited on a screen that shows no code | Tap `link-show-code` first | the forward direction of this suite |
| `multi_device.py` did the same on the main device, which the live run found only by running it: `FAIL main shows a link code: waited 60s for link-code` | Tap `link-show-code` first | `multi_device.py`, step "main shows a link code" |
| `multi_device.py` typed the main device's code into the new device's screen, which now shows a code of its own first | Tap `link-paste-instead` first | `multi_device.py`, step "linked enters the code and shows digits" |

### Not covered by this suite

- The camera. On a phone "Scan a code" opens it at once, and an ATD emulator has none, so the
  driver closes the scanner and types into the paste field on that same screen. `LinkQrScanTest`
  pins what the QR costs to resolve (49 × 49 modules against 69 × 69 for a `hopd1.` code) by
  rendering and decoding it, but nothing here or there points a real camera at a real screen.
- Screenshots, on this AVD. `adb exec-out screencap` on the ATD image returns a black frame, so
  every PNG the driver saved in this run, including the one it would save on a failure, is blank
  (eight files, one checksum). The assertions read `uiautomator dump`, which works, so the result
  stands; but a failure here has to be read from that dump and from logcat, not from a picture.
- The shipping UI waits to be dialed in 60-second turns, rebinding its endpoint each turn
  (`LinkThisViewModel.showCode`). The live test takes a single 300-second turn, so a scan that
  lands just after a turn boundary, on an endpoint that is being rebound, is not exercised.
- A release-profile core on the computer: `:desktop:test` reads `jna.library.path` from
  `$CARGO_TARGET_DIR/release`, and this run pointed that at the debug `libhop_core.dylib` to match
  the debug APK on the phone.

## Not covered by the emulators

The two emulators share one Mac and one uplink, so this suite proves the relay path works but not NAT traversal between different carriers. See the risk list in the hand-off notes. In short:
- relay availability
- hole-punching on CGNAT and mobile networks
- Doze and OEM battery killers on real devices
- the share text carries the plain code rather than a link, because chat apps won't linkify `hop://`; the app finds the code on the clipboard or in shared text
- clock skew between phones
