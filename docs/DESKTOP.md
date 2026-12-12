# Hop for desktop (macOS, Windows, Linux)

Status: **phase 1 done** (issue #127): the module split, the shared screens on the desktop with
the real core, the desktop frame, headless screenshots. **Phase 2 in progress**: voice calls,
files, voice recording, tray and notifications, keyboard shortcuts, pasted/dropped pictures,
Jam (KCEF player), themes, "this computer" wording and multi-device (main or linked) are in,
on top of Hop 0.9.1 (see "Phase 2"). The plan below is kept
as written; "Phase 1: what was built" says where the result differs.

The desktop app is the Android app's Compose UI running on the JVM with Compose Multiplatform
(JetBrains Compose for Desktop). Every screen, sheet and card is written once and ships on the
phone and the computer together. The Rust core is the same `hop-core`, loaded through the same
uniffi Kotlin bindings (`uniffi.hop`, JNA), built as a `cdylib` for each desktop system.

This replaces the Tauri app of PR #18. Swaroop's work there is carried over where it applies (see
"Credits and what comes from #18").

## Module layout

The Gradle build stays in `android/` (one wrapper, one version catalog):

```
android/
  settings.gradle.kts        include(":app", ":shared", ":desktop")
  shared/                    Kotlin Multiplatform library: androidLibrary + jvm("desktop")
    src/commonMain/kotlin/   social.hop.ui.*, social.hop.data.*, jam/money/games logic, theme,
                             mascot, uniffi bindings (uniffi/hop/hop.kt), RustBackend
    src/commonMain/composeResources/   Inter fonts, sounds (ogg), hop mark (later step)
    src/androidMain/kotlin/  Android actuals: image codec, pickers, WebView players, voice notes,
                             DataStore files under Context.filesDir, haptics, clipboard, share sheet
    src/desktopMain/kotlin/  Desktop actuals: Skia image codec, AWT FileDialog, javax.sound,
                             KCEF/web player, tray notifications, data dir
    src/commonTest, androidUnitTest, desktopTest
  app/                       Android shell only: MainActivity, HopApp, AndroidManifest, services
                             (HopService, notifications, workers), CallManager/AudioEngine/CameraX,
                             JamPlaybackService, NowPlayingSource, update installer, share targets,
                             WatchActivity/ViewOnceActivity, launcher res, BuildConfig flavours
  desktop/                   Compose for Desktop app: main(), window + nav rail frame, tray,
                             desktop node lifecycle, packaging (dmg / msi / deb) via the
                             org.jetbrains.compose plugin
```

Versions: Compose Multiplatform **1.8.2** (it resolves to androidx Compose 1.8.x, which is what the
app's BOM 2025.06.01 already uses, so `compileSdk` stays 35), JetBrains lifecycle 2.9.x (KMP
`ViewModel`, `viewModelScope`, `collectAsStateWithLifecycle`), JetBrains navigation-compose 2.9.0
(KMP), androidx DataStore 1.1.7 (already KMP), the `com.android.kotlin.multiplatform.library`
plugin from AGP 9.5.3, Kotlin 2.5.0. Moving to newer Compose later means raising `compileSdk`
first; that is a separate decision.

### What is already proven (spike, not committed)

On this branch's base (rel/0.9.1), with the current Gradle 9.9.3 / AGP 9.5.3 / Kotlin 2.5.0:

- `:shared` with `android {}` + `jvm("desktop")` compiles; `commonMain` can use JDK classes,
  `org.json` and JNA (all targets are JVM, so the shared source set sees the JDK), and the KMP
  `ViewModel` / `collectAsStateWithLifecycle`.
- `:app` depending on `:shared` still compiles; dependency resolution keeps androidx Compose 1.8.3
  and material3 1.3.2 (unchanged).
- `:desktop` (Kotlin/JVM + Compose for Desktop 1.8.2 + the `org.jetbrains.compose` Gradle plugin,
  which configures cleanly on Gradle 9.9) calls the **real** core through the unchanged
  `uniffi/hop/hop.kt` and a macOS `libhop_core.dylib` (`cargo build -p hop-core`), and renders a
  composable **headless** to PNG with `ImageComposeScene` (no window). Headless rendering needs a
  `LocalLifecycleOwner` and `kotlinx-coroutines-swing` (Main dispatcher); both go in the test
  harness.

## Android-only APIs and the plan for each

Of the 329 Kotlin files in `social.hop`, 192 (about 37.8k lines) import nothing Android-specific
and can move to `commonMain` as they are. 137 files (about 37.3k lines, including the Android-only
services) touch an Android API. Below, by API: where it is used, the seam in `commonMain`, and the
desktop side. "Phase 1" means needed for the first desktop screens; "phase 2" means Jam, games,
money, files, calls.

| Android API | Used in | Seam (commonMain) | Desktop |
|---|---|---|---|
| `Context` (71 imports; `AppContainer(context: Context?)`) | data stores, links, sounds, AccountWiper, Fx, Birthdays, DefaultPubs | `HopPlatform` interface passed to `AppContainer` instead of `Context?`: `dataDir`, `cacheDir`, `appInfo`, factories below. Android impl wraps `Context`. `AppContainer` already accepts `null` for tests, so the seam exists. | data under `~/Library/Application Support/Hop`, `%APPDATA%\Hop`, `$XDG_DATA_HOME/hop`; `HOP_DESKTOP_DATA` overrides (from #18) |
| `BuildConfig` (19 uses, 8 files) | HopRoot, Settings, ContinueJam, ReleaseSource | `AppInfo(versionName, store, updater, demoAvailable, joinDefaultPubs)` in `HopPlatform`, filled from BuildConfig in `:app` | from the desktop build (`packageVersion`) |
| `R.font`, `R.drawable.hop_mark/hop_wordmark`, `R.raw.*` | Type.kt, Basics.kt, HopSounds, CallSounds | Compose resources (`Res.font.inter_*`, `Res.readBytes("files/…")`); the two vector drawables become `ImageVector`s in Kotlin | same resources |
| DataStore `preferencesDataStore(name)` (Prefs, Friends, ChatPrefs, SeenStore, Starter, FeedLocal) | settings, friends cache, seen replies | `PreferenceDataStoreFactory.createWithPath { dataDir/"datastore/<name>.preferences_pb" }`: the **same file** Android already uses, so no migration | same code, desktop data dir |
| `SharedPreferences` (HopSounds, UpdateManager) | sound picks, update checks | stays in `:app` (Android-only features) or moves to DataStore later | sounds: DataStore |
| `ViewModel`, `viewModelScope`, `collectAsStateWithLifecycle`, `LifecycleResumeEffect` (≈120 uses) | every screen | JetBrains lifecycle KMP artifacts: **no source change** | provided by the window; headless tests provide a `LifecycleOwner` |
| Navigation (`Nav.kt`, `HopRoot`), `android.net.Uri` for deep links | routing | JetBrains navigation-compose KMP; a small `HopLink.parse(String)` instead of `Uri` | same; desktop frame swaps bottom bar for a nav rail |
| `androidx.activity.compose.BackHandler` (15 files) | sheets, viewers, Jam | `androidx.compose.ui.backhandler.BackHandler` (CMP ui-backhandler; on Android it delegates to the activity): an import change only | Escape key |
| `rememberLauncherForActivityResult` (photo picker, permissions, files, ringtones) | ImageSources, Onboarding, Settings, FilesUi, VoiceMic, Invite, calls | `expect` composables: `rememberImagePicker(max)`, `rememberFilePicker()`, `rememberPermission(Mic/Camera/Notifications)` returning results as bytes + mime / granted | AWT `FileDialog`/`JFileChooser`; permissions always granted (macOS prompts itself for the mic) |
| `Bitmap`, `BitmapFactory`, `ImageDecoder`, `LruCache` (ImageStore, ImageCodec, Avatar, DoodleUi, AnimatedImage, crop screens) | every image | `ImageBitmap` everywhere in common; `expect fun decodeImage(bytes, maxSide)`, `encodeJpeg/Webp`, GIF frames; a common LRU map | Skia (`Image.makeFromEncoded`, `Codec` for GIF frames, `EncodedImageFormat`) |
| Clipboard (`ClipboardManager`), open URL (`Intent.ACTION_VIEW`), share (`ACTION_SEND`, `FileProvider`), toasts | Wiring.kt, LinkCard, ProfileLinks, Splits (UPI), PostShare | `LocalClipboardManager` and `LocalUriHandler` are already common; `HopPlatform.share(text/file)`; UPI deep links hidden off Android | AWT `Desktop.browse`, clipboard; share = copy link |
| Haptics (`View.performHapticFeedback`, `Vibrator`) | util/Haptics, Playful | `LocalHapticFeedback` (common) | no-op |
| `FLAG_SECURE` (ScreenshotGuard, view once, words) | view once, backup words | `expect fun Modifier.secure()` / `SecureWindow` | no-op at first (macOS window sharing type later) |
| `AudioTrack` synth (Playful sounds), `MediaPlayer` (HopSounds, ogg) | UI sounds | `HopSoundPlayer` interface | javax.sound (`SourceDataLine`); ogg via a small Java Vorbis decoder or WAV copies |
| `MediaRecorder` AAC/MP4 + `MediaPlayer` (VoiceNotes) | voice notes | `VoiceNotes` interface (record/play/levels) | **phase 1: playback only**. AAC decode: Rust (`symphonia`, MPL-2.0) in hop-media, or JavaFX Media. Recording (phase 2): Ogg Opus, which Android already plays |
| `WebView` + JS bridge (InlineYouTube, YouTubeWebView, JamPlayer, BrowserScreen) | YouTube in posts, Jam, in-app browser | `expect @Composable fun YouTubePlayer(state, …)` behind the existing player state; browser = `LocalUriHandler` on desktop | **phase 2**: KCEF (compose-webview-multiplatform; downloads Chromium once, ~100 MB) or JCEF. Phase 1: a card with "Open in browser" |
| CameraX (in-app camera, QR scan), zxing-android-embedded | compose camera, invites | `HopPlatform.camera` optional (`null` on desktop hides the buttons); QR **generation** uses zxing-core, which is pure Java → common | hidden; invites are links |
| Credentials (WordsVault) | backup words to password manager | `WordsVault` interface | copy words / "Save as file…" |
| `ConnectivityManager` (NetworkMeter) | metered data rules | `NetworkMeter` interface | always unmetered |
| `MediaCodec` H.264, `TextureView`, `Surface`, CameraX (calls) | video calls | stays in `:app`; call UI reads an interface | **phase 2**: voice via javax.sound PCM (the core takes `Vec<i16>`); video later (openh264 in Rust or JavaCV) |
| Notifications, foreground `HopService`, `WorkManager`, alarms, `NotificationListenerService`, PiP, `Presentation` | service/, jam/ services, NowPlayingSource, reminders | stay in `:app`. Common code only emits events (`HopNotifier` interface) | Compose `Tray` + `TrayState.sendNotification`; the node keeps running while the window is closed (tray icon), which replaces the foreground service. Now-playing and PiP: not on desktop |
| In-app updater (APK installer) | update/ | stays in `:app`; common `UpdateUi` reads `AppInfo.updater` | link to the releases page |
| `org.json` (24 files) | games, money, lists, jam | unchanged: the `org.json:json` jar on the desktop classpath (Android has it built in) | jar |

## uniffi on the JVM

`hop.kt` is plain JNA (`Native.register`, JNA's `Cleaner`) and already runs on the JVM
unchanged (proven in the spike). It moves to `shared/src/commonMain/kotlin/uniffi/hop/` and
`scripts/build-android.sh` writes it there. `RustBackend` (today `app/src/rust` + `src/rust02`)
moves to `commonMain`; only `HopAndroid.init` (the JNI `installContext` for DNS) stays in
`androidMain`. The `rust01` / `rustStub` source-set switching in `app/build.gradle.kts` dates from
0.1/0.2 bindings and goes away once the bindings live in `:shared` (they are checked in).

Native library per system: `libhop_core.dylib` (universal, macOS), `hop_core.dll`,
`libhop_core.so`, built by a new `scripts/build-desktop-core.sh` (and the CI matrix) and packaged
into the app's resources under JNA's layout (`darwin-aarch64/`, `win32-x86-64/`, …), or next to
the launcher with `jna.library.path`. The desktop node is opened with the same
`NodeConfig` the phone uses.

## Migration strategy (the Android app builds and its tests pass after every commit)

Rules: file moves are **pure `git mv` commits** (no content change, same package names, so
Kotlin needs no edits), separate from content edits. Content edits are small and land before the
move of the file they touch, so git's rename detection pairs the moved file with its original at
near 100% similarity, and its directory-rename detection carries files that other branches add to
a moved directory into the new place.

1. **Scaffolding** (content only): `:shared` (empty) and `:desktop` modules, catalog entries,
   `:app` depends on `:shared`. CI builds `:desktop`. Green.
2. **Move to `androidMain` first** (pure move): `git mv` `ui/`, `data/` (incl. fake, model, feed),
   `links/`, `media/`, `jam/` (logic, not the services), `sound/`, `util/`, the uniffi bindings and
   `RustBackend` from `app/src/main/java/social/hop/…` to `shared/src/androidMain/kotlin/social/hop/…`.
   `androidMain` sees every Android API, so this compiles as it is apart from three cross-module
   seams, fixed in the commit just before the move: `R.*` (fonts, two drawables, raw sounds:
   resources move to `shared/src/androidMain/res`, and the ~18 files importing `social.hop.R`
   change that one import), `BuildConfig` (8 files read `AppInfo` instead), and `internal`
   declarations used from `:app`'s services and tests (314 `internal` declarations: tests that
   exercise them move with the code to `shared/src/androidUnitTest` in a pure-move commit; the few
   used by `:app` main become public). The Roborazzi screenshot tests stay in `:app` and keep
   their baselines.
3. **Seams, one feature area per commit** (content edits inside `androidMain`): `HopPlatform`
   instead of `Context`, DataStore by path, `ImageBitmap` + codec, pickers, BackHandler import,
   `Uri` parsing, fonts/drawables to Compose resources, sounds/voice/web players behind interfaces.
   Each is Android-only behaviour-preserving; screenshots verify nothing moved.
4. **`androidMain` → `commonMain`** (pure moves): each file whose Android imports are gone moves.
   What stays in `androidMain` is the actuals.
5. **Desktop actuals and the desktop app**: `desktopMain` implementations, `:desktop` `main()` with
   the desktop frame (nav rail instead of bottom tabs; content column ≈600 dp like the phone;
   Messages as two panes on wide windows), the desktop node lifecycle and Swaroop's sign-out.
6. **Desktop screenshots**: `desktopTest` renders every screen headless with `ImageComposeScene`
   and the `FakeBackend`, in light and dark, next to the Roborazzi Android shots.

### The branches in flight

- **feat/jam-library** (`jam/`, `ui/jam`, `ui/components`, tests): touches files that step 2 moves.
  Git follows the renames; its *new* files in `jam/` and `ui/jam/` follow by directory-rename
  detection. Best order: merge it before step 2, or rebase it after step 2 with
  `git rebase -X find-renames` (default rename detection is usually enough).
- **feat/themes** (`ui/theme` and colours in ~40 UI files): the widest. Steps 2 and 4 are pure
  moves and merge cleanly with it; step 3's content edits touch imports and platform calls, not
  colours, so conflicts are limited to import blocks. Preferably land themes before step 3.
- **fix091/reconnect** (`crates/hop-net`, `hop-core`, `service/`, `media/NetworkMeter`, the
  bindings `hop.kt`): `service/` stays in `:app` (no move). `hop.kt` moves in step 2: if reconnect
  regenerates the bindings, regenerate them again after the merge (`scripts/build-android.sh`)
  rather than merging the generated file by hand.

Recommended sequence: land feat/jam-library and fix091/reconnect first if they are close, then
steps 1–2 in one sitting (minutes of conflict window), then themes, then steps 3–6.

## Phase 1: what was built

- **Modules**: `:shared` (KMP, `androidMain` / `commonMain` / `desktopMain`), `:app` (Android
  shell), `:desktop`. Steps 3a–3c went as one pure-move commit (`androidMain` → `commonMain`,
  272 files) followed by the seams and the edits, rather than per feature area: the moved files'
  content edits are imports and platform calls only.
- **Seams** (`expect`/`actual`): `PlatformContext` (Android `Context`; desktop `DesktopContext`
  over a data folder), key-value settings and DataStore by path, `Bitmap`/`ImageCodec` (Skia on the
  desktop), image pickers (AWT `FileDialog`), permissions, `CallManager` and call starters,
  reminders, voice-note playback (`afplay`/`ffplay`), the backup-words vault, fonts and the Hop
  mark from `res/` on the classpath, screenshot blocking, and small hooks in `platform/AppHooks.kt`.
- **Running it**: `cargo build -p hop-core --release`, then from `android/`:
  `./gradlew :desktop:run` (JNA loads `libhop_core` from `$CARGO_TARGET_DIR/release`, else
  `../target/release`). `HOP_DESKTOP_DATA=/some/dir` keeps a second account apart.
- **Frame**: `HopRoot(frame = RootFrame.Desktop)`: the tabs in a rail (badges, your avatar,
  Settings at the bottom), screens in a centred 600 dp column (chats 760 dp), a chat beside the
  chat list from 980 dp. New post stays the screens' own button, as on the phone.
- **Account**: `DeviceAccount` (`Role.Main` today, `Role.Linked` reserved for #126: a desktop
  account can be the main device, or a device linked to a phone's account). Settings → Account
  → This computer shows the same-account warning and Sign out.
- **Placeholders** ("on your phone" cards or toasts until phase 2): Jam, calls (buttons say
  "Calls aren't on the computer yet"), file transfers (offer cards readable), voice recording
  (playback works), pasting pictures into a chat, sound settings, the share screen, the in-app
  browser (links open in the system browser). Games, money cards, lists, countdowns, view once,
  polls, doodles are the shared code and work as on the phone.
- **Tests** (`./gradlew :desktop:test`): data folder and sign-out, the mascot avatar
  known-answer tests (the app's own test files, run on the desktop unchanged), the real core
  through JNA (create, post, read back, restore from the 24 words), and
  `-Phop.shotsRun=true -Phop.shots=<dir>` renders every phase-1 screen headless, light and dark,
  on the demo backend plus a fresh account on the real core.

## Phase 2

Done (desktop-only code in `desktopMain` and `:desktop`, so the 0.9.1 merge stays small):

1. **Calls, voice only**: `CallManager.desktop.kt` runs the phone's call logic (friends rule,
   group calls and joining one in progress, history) with `DesktopAudio`: `javax.sound` mic and
   speaker in the core's 20 ms frames of 48 kHz mono, mixed per person (`LegMixer`). A tone ringer
   rings and rings back. Video calls are answered and placed as voice and the call screen says
   "Video isn't on the computer yet". Video needs an H.264 encoder/decoder and a camera: later
   (openh264 in Rust, or JavaCV).
2. **Files**: `FileTransfers.desktop.kt` and the phone's cards, accept sheet and Files screen
   (`FilesUi.desktop.kt`, a copy of the phone's with AWT dialogs and files on disk; keep the two in
   step). Files go to the core by path (`fileOfferPath`, `fileAcceptPath`, `fileReopenPath` in
   `HopBackend`; the core gained `file_reopen_path`), so Windows works like macOS and Linux;
   Android keeps the fd calls. Downloads go
   to `~/Downloads/Hop` (or a chosen folder) as `.part` until complete. Files dropped on an open
   friend chat are offered to them; pictures dropped on a group go as photos.
3. **Voice recording**: a click on the mic records into the phone's locked mode (Delete / Send);
   `javax.sound` at 22.05 kHz mono, encoded to the phone's AAC-in-MP4 at 24 kbit/s by `afconvert`
   (macOS) or `ffmpeg`. Without an encoder it says to record on the phone.
4. **Tray and notifications**: closing the window keeps Hop in the tray (menu bar on macOS),
   node running; Quit stops it. `DesktopEvents` is the desktop's `HopNotifier`: messages,
   replies, mentions, quotes, nudges, join requests and Jam invites as system notifications while
   the window isn't in front (or that chat isn't open), muted chats silent; it also runs the
   notifier's background work (view-once keys and receipts, nudge kinds).
5. **Keyboard**: Enter sends, Shift+Enter new line; Esc back (never past the first screen);
   Cmd/Ctrl+K search, N new post, comma Settings, 1-5 the tabs. Cmd/Ctrl+V with a picture (or
   picture files) on the clipboard sends it.
6. **Copy**: `DeviceWords` ("this phone" / "this computer") across the shared screens, for
   sentences about this device ("if you lose this computer", "kept on this computer"). Sentences
   about the network ("friends' phones carry it") keep "phones". Desktop-only hints that really
   mean the phone ("Open it on your phone for now") stay.
7. **Jam**: the Jam screen, full player and full screen are in `commonMain`. The player's shared
   logic (keeping to the room's timeline, holding back, the page and its JS reports) is
   `JamPlayerCore`; `expect class JamPlayer` lays the picture over a slot (`claim`/`release`), and
   `JamPlayback`, `JamVolume`, system bars, rotation, IME and picture-in-picture are expects.
   Android's player is the same WebView on `JamPlayerCore`. The desktop player is Chromium via
   KCEF (`dev.datlag:kcef`, JOGL excluded): downloaded on first Jam use (not bundled) into the
   system cache folder (`DeviceAccount.sharedCacheDir()`, shared by accounts), with progress on the
   video and an "Open in browser" button (at the room's place in the song) while it downloads or
   if it can't be set up. The Chromium view is a native component in the window's layered pane
   at the slot's position; the Jam's overlays (lyrics, reactions) aren't drawn over it yet.
   Volume is the player's own.
   KCEF can only start Chromium in a process that did not just unpack it, so the first Jam
   finishes the setup by **restarting Hop itself** (`DesktopJamEngine.relaunch`, the relaunch
   sign-out already uses) instead of telling the user to. A marker file next to the install means
   that happens at most once per install, so a failing install cannot put Hop in a restart loop
   and the real error is reported instead of "restart Hop". "Installed" means KCEF's own
   `install.lock`, which it writes last: a download that stopped half way leaves a non-empty
   folder that is not a player. `HOP_JAM_ENGINE_DIR` moves the engine cache, which is how a
   first-time setup is tried again from nothing (`HOP_DESKTOP_DATA` deliberately does not reach
   it: the download belongs to the computer, not to an account).
8. **Themes**: all 0.9.1 palettes work on the desktop (Settings → Appearance; shots below).

Next:

9. **Multi-device (#126)**: merged from `feat/multi-device`. The computer can be a **main
   device** (create or restore here, for people without an Android phone; Settings → Devices
   shows a QR code and a code to copy for the other device) or a **linked device** (onboarding →
   "I already use Hop on another device" → consent → paste the code → compare the 6 digits).
   `DeviceAccount.role` comes from the core (`isLinkedDevice`). The session timer counts window
   focus as use; "Until Hop closes" sessions are erased at Quit (`DesktopApp.quit`: the core
   drops the keys, then the data folder is wiped). A `Wiped` event (signed out from the main
   device, session over) marks the data folder and relaunches; the next start empties it and
   shows onboarding. Becoming the main device (handover) relaunches too. A linked computer
   shows no backup words or Delete account, and signs out from Settings → Devices. The old
   "one device at a time" warning is gone; a short note says not to restore the same backup
   words on two devices. `scripts/e2e/desktop_link.py` runs a live link between the desktop
   app (headless, the `LiveLinkTest`) and an Android emulator through a throwaway pub.
10. Video calls (H.264 + camera), Jam overlays over the Chromium view, games and money checks.

## Desktop specifics

- **Frame**: `NavigationRail` (Home, Discover, Messages, Notifications, Profile, Jam, Settings) on
  the left; the phone's screens in a centred column; Messages list + chat side by side above
  ~900 dp; keyboard: Enter sends, Shift+Enter new line, Esc = back.
- **The rail carries the brand**: it is painted with the theme's `bar` colour and draws its
  contents through `HopColors.onBarColors()`, the same palette top bars use, so every palette
  (light, dark and the fixed-mode ones) gets text and icons at 4.5:1 without a colour of its own.
  The selected tab uses `HopColors.railSelected()`, which deepens the bar *away* from `onBar`:
  lightening it the way `raised` does would drop white-on-Windows-blue from 4.5:1 to 3.5:1.
  `PaletteContrastTest` checks both, for every palette and mode.
- **No top bar where it would only repeat the rail**: Home's bar (centred mark, Jam, feed filter)
  and Notifications' title-only bar are phone chrome on a computer. The mark is already in the
  rail, Jam moved into the rail's actions, and the feed filter is a slim row over the feed.
  Messages and a profile keep their bars: those carry actions, not just a name.
- **Account**: one account per computer, as its main device or linked to another device's
  account (#126, above). Restoring the same backup words on two devices is still unsupported
  (the key is also the network address); linking is the way to use both.
- **Background**: closing the window keeps Hop in the tray (messages and notifications keep
  arriving); Quit stops the node.
- **Packaging**: `org.jetbrains.compose` `nativeDistributions` builds `.dmg` (macOS), `.msi`
  (Windows) and `.deb` (Linux) with a bundled runtime; a `desktop.yml` workflow on the three
  runners builds the core for each and attaches the installers, like `pub-build.yml`.

## Credits and what comes from #18

PR #18 (Swaroop, `feat/desktop-windows`) built the first desktop app on Tauri and is kept on the
`feat/desktop` branch. Carried over to this app, credited to him in the commits: the sign-out
flow (removes only Hop's own files, account key last, finishes on the next start if a file is
held) and its tests; `HOP_DESKTOP_DATA`; the installer CI workflow structure (three systems,
`workflow_call` with a version, artifacts named `hop-desktop-<version>-<system>`); the macOS
microphone usage description; the same-account warning; the core's optional `serde` feature is
not needed here (Kotlin uses the uniffi records directly).
