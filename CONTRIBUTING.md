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

Every change, including the maintainer's, reaches `main` through a pull
request; `main` accepts no direct pushes and PRs are squash-merged.

1. **Branch** from `main`: `feat/<topic>`, `fix/<topic>`, `docs/<topic>`,
   `refactor/<topic>`, `ci/<topic>` or `chore/<topic>`.
2. **One focused change.** Keep unrelated reformatting and generated files
   out of it. Commit messages on your branch are up to you; they are squashed.
3. **Title it as a Conventional Commit**, because it becomes the commit on
   `main`, the line in the release notes, and **decides whether merging it
   releases** (see below): `type(scope): description`, with type one of
   `feat`, `fix`, `docs`, `refactor`, `perf`, `revert`, `style`, `test`,
   `build`, `ci`, `chore`, `release`, an optional lowercase scope, and `!`
   before the colon for breaking changes. For example `fix(net): redial
   pinned pubs after a relay change`. A check enforces it.
4. **Fill in the template**: what changed, why, how you tested it. Update the
   docs in the same PR when behaviour changes (`ARCHITECTURE.md` for the API,
   `PROTOCOL.md` for the wire format).
5. **Checks**: the required ones (Rust fmt/clippy/tests/sim, Android build
   and unit tests, scripts, `pubs.json`, PR title) must be green. Labels for
   the areas you touched are added automatically.
6. **Review**: CodeRabbit reviews automatically (once its GitHub App is
   installed on the repository; that is done by the owner), then the code
   owner, [@nareshkarthigeyan](https://github.com/nareshkarthigeyan)
   ([CODEOWNERS](.github/CODEOWNERS)), whose approval is required. Every
   review thread must be resolved before merging.
7. **Merge**: only the code owner merges, as a squash. Coding agents and
   scripts never merge pull requests.
8. No AI attribution in commits, PRs, code or docs (no `Co-Authored-By`
   trailers for AI tools, no "Generated with" lines). You are the author and
   you answer for the change.

## How a PR becomes a release

Every merge to `main` runs all checks again, and then **releases
automatically** if the PR asks for it: the version is the latest `vX.Y.Z`
tag plus a bump decided by the title.

| Title | On merge |
|---|---|
| `fix:`, `perf:`, `revert:` | patch release (0.2.1 → 0.2.2) |
| `feat:` | minor release (0.2.1 → 0.3.0) |
| `feat!:`, `fix!:`, … or a `BREAKING CHANGE:` footer | major release from 1.0 on; minor before 1.0 |
| `docs:`, `chore:`, `ci:`, `test:`, `style:`, `refactor:`, `build:` | no release; ships with the next one |

The maintainer can override it with a label before merging: `release:skip`
holds the PR back (it ships with the next release), and `release:patch`,
`release:minor` or `release:major` force that bump.

The release notes are the PR titles since the last release, grouped by type,
so write the title for someone reading them.

**Big features** must not ship half-done, because a `feat:` releases on
merge. Either merge the pieces behind a feature flag that is off (labelled
`release:skip`) and turn it on in a last `feat:` PR, or build the feature on
a long-lived `feat/<topic>` branch and merge it once with a `feat:` title.
Either way, the e2e suites run before the PR that ships it. Details in
AGENTS.md, "Releases".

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
