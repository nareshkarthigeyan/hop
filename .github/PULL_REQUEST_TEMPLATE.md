## What and why

<!-- What does this change, and why? Link the issue it fixes (Fixes #123). -->

## How it was tested

<!-- Commands you ran and what they showed. See AGENTS.md, "Testing". -->

- [ ] `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace` (Rust changes)
- [ ] `./gradlew testDebugUnitTest` (Android changes)
- [ ] Instrumented or two-emulator e2e tests, if the change touches a flow they cover (say which)

## Checklist

- [ ] Small and focused: one change, no unrelated reformatting or generated files
- [ ] Docs updated where behaviour changed (`docs/ARCHITECTURE.md` is the API contract; `docs/PROTOCOL.md` for wire details)
- [ ] **Protocol / storage**: no change to the canonical encoding or signing of existing messages; new content uses the extension envelope; `compat_v01` passes; `hop sim` run and results noted (or: not a protocol change)
- [ ] **UI**: screenshots in light and dark attached; follows `brand/BRAND.md`; works with reduced motion and with `FakeBackend` (or: no UI change)
- [ ] No secrets, keystores, identity keys or personal data in the diff
- [ ] No AI attribution in commits or text (see AGENTS.md, "Git")
