# Contributing to Hop

Thanks for helping. This page is the short version; [AGENTS.md](AGENTS.md)
has the full guide (repository map, coding rules, every test suite, the
release process) and applies to people and coding agents alike.

By taking part you agree to the [Code of Conduct](CODE_OF_CONDUCT.md).
Security problems go to [private reporting](SECURITY.md), not to issues.

## Before you start

- For anything bigger than a small fix, open an issue first and say what you
  plan to do. Protocol changes and new features in particular need agreement
  before code.
- Read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). It is the contract
  between the Rust core and the app.

## Set up

You need:

- Rust stable via [rustup](https://rustup.rs), with the Android targets:
  `rustup target add aarch64-linux-android x86_64-linux-android`
- `cargo install cargo-ndk`
- JDK 17
- The Android SDK (API 35) with NDK 27.2.12479018; set `ANDROID_HOME` and
  `ANDROID_NDK_HOME`
- Python 3 for the end-to-end drivers; `shellcheck` if you touch scripts

The Rust workspace alone needs only Rust.

## Build

```sh
cargo build --workspace                 # core, CLI, pub
scripts/build-android.sh                # core for Android + Kotlin bindings (PROFILE=debug is faster)
cd android && ./gradlew assembleDebug   # debug APK (debug builds also offer a demo network)
```

Without your own keystore, `./gradlew assembleRelease` produces an unsigned
release APK. That is expected: only the maintainer signs releases.

## Test

```sh
cargo fmt --all --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cd android && ./gradlew testDebugUnitTest lintDebug
```

Also run what your change touches: `hop sim` for protocol and replication
changes, `connectedDebugAndroidTest` on an emulator for UI flows, the
two-emulator e2e drivers for end-to-end flows. AGENTS.md, "What to run
when", has the table and the exact commands. CI runs the commands above on
every pull request.

## Pull requests

- One focused change per pull request, on a branch from `main`. Keep
  unrelated reformatting and generated files out of it.
- Fill in the template: what changed, why, and how you tested it.
- Update the docs in the same pull request when behaviour changes
  (`ARCHITECTURE.md` for the API, `PROTOCOL.md` for the wire format).
- All CI checks must pass; the maintainer reviews every change
  ([CODEOWNERS](.github/CODEOWNERS)).
- Write commit messages in the style of the existing history: a short
  subject saying what the change does, a body saying why when it isn't
  obvious.
- No AI attribution in commits, PRs, code or docs (no `Co-Authored-By`
  trailers for AI tools, no "Generated with" lines). You are the author and
  you answer for the change.

## Protocol changes

Every installed Hop has to keep reading every feed, so changes to messages,
validation, replication or the sync, blob and call protocols follow a
process:

1. Open an issue describing the change, why it's needed, and how old and new
   nodes behave when they meet.
2. Follow the compatibility rules in AGENTS.md: the 0.1 content enum is
   frozen, new content uses the extension envelope, canonical encoding and
   signing never change, pub follows never count in the hop graph.
3. Add cases to `crates/hop-proto/tests/compat_v01.rs` (the frozen 0.1
   decoder must keep accepting everything), proptests for new decoders, and
   integration tests in `crates/hop-core/tests/`.
4. Run the `hop sim` seeds from docs/EVALS.md and include the results.
5. Update docs/PROTOCOL.md (and ARCHITECTURE.md) in the same pull request.

## UI changes

Hop's look is deliberate; read [brand/BRAND.md](brand/BRAND.md) first. In
short: paper and ink, one persimmon accent used sparingly, Inter, hairlines
instead of shadows, calm spring motion that respects reduced motion, no
glows, gradients or decorative emoji.

- Implement new backend features in `FakeBackend` too, so previews, tests
  and demo mode keep working.
- Attach **screenshots in light and dark** to the pull request
  (`scripts/v02-screenshots.sh` renders the main screens in both).
- Check the change with animations turned off (Developer options → animation
  scale off).
- Keep existing test tags; the UI tests and e2e drivers depend on them.

UI changes get a design review from the maintainer before merging; expect
comments on spacing, wording and motion as well as code.

## Default pubs

`pubs.json` lists the pubs every app joins. Changes to it are proposed by
issue first: a listed pub must be run long term by someone reachable, and it
must be running before it is listed.
