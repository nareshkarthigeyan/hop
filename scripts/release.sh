#!/usr/bin/env bash
# Cuts a Hop release: bumps the version, updates CHANGELOG.md, commits and
# tags, builds the signed APK and the pub archives, verifies everything, and
# publishes a GitHub release. Signing stays on this machine.
#
#   scripts/release.sh X.Y.Z [--dry-run] [--no-edit]
#
#   --dry-run   do everything except commit to this checkout, tag, push and
#               publish: the bump and build happen in a temporary worktree and
#               the assets land in a temporary folder, which is printed.
#   --no-edit   don't open $EDITOR on the generated CHANGELOG entry.
#
# Steps, in order; any failure stops the script before anything is published:
#   1. checks: on main, clean, up to date with origin, tag absent, X.Y.Z newer
#      than the latest v* tag, gh authenticated, keystore properties present
#      (HOP_KEYSTORE_PROPERTIES, default ~/hop-setup/keystore.properties)
#   2. bump: Cargo.toml workspace version (+ Cargo.lock), Android versionName
#      and versionCode (previous + 1)
#   3. CHANGELOG.md: an entry from the pull requests merged since the last tag,
#      grouped by label, opened in $EDITOR before it is committed
#   4. commit "Release vX.Y.Z" and an annotated tag vX.Y.Z
#   5. build: scripts/build-release.sh (signed) -> hop-X.Y.Z.apk,
#      scripts/build-pub-all.sh X.Y.Z, scripts/make-sums.sh
#   6. verify: versionName/versionCode, signer certificate = previous
#      release's, expected asset set, SHA256SUMS, the host's hop-pub --version
#   7. publish: push main and the tag, create a draft release with the
#      CHANGELOG entry and all assets, download the assets again and check them
#      against SHA256SUMS, then publish it as latest
#
# Re-running after a failure is safe: a tag on HEAD made by an earlier run of
# this script is reused, and an existing draft release gets its assets
# replaced. A published release is never touched.
#
# Environment: as for build-release.sh (ANDROID_HOME, ANDROID_NDK_HOME,
# JAVA_HOME, cargo-ndk) and build-pub-all.sh (zig + cargo-zigbuild). On the
# maintainer's Mac: source ~/hop-setup/env.sh first.
set -euo pipefail

REPO="nareshkarthigeyan/hop"
MARKER="<!-- next release: scripts/release.sh inserts new entries below this line -->"
PUB_TARGETS=(linux-x86_64 linux-arm64 linux-armv7 macos-arm64 macos-x86_64 windows-x86_64)

die() { printf '\nrelease: %s\n' "$*" >&2; exit 1; }
warn() { printf 'release: warning: %s\n' "$*" >&2; }
step() { printf '\n==> %s\n' "$*"; }
usage() { sed -n '2,36p' "$0" | sed 's/^# \{0,1\}//'; }

VERSION=""
DRY=0
EDIT=1
while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run) DRY=1 ;;
    --no-edit) EDIT=0 ;;
    -h|--help) usage; exit 0 ;;
    -*) die "unknown option $1 (try --help)" ;;
    *) [[ -z "$VERSION" ]] || die "one version only"; VERSION="${1#v}" ;;
  esac
  shift
done
[[ -n "$VERSION" ]] || { usage >&2; exit 2; }
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "version must be X.Y.Z, got '$VERSION'"
TAG="v$VERSION"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

sha256() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1
  else shasum -a 256 "$1" | cut -d' ' -f1; fi
}
check_sums() { # DIR: every line of DIR/SHA256SUMS matches its file
  local dir="$1" want name got n=0
  while read -r want name; do
    [[ -n "$want" ]] || continue
    [[ -f "$dir/$name" ]] || die "SHA256SUMS lists $name, which is missing from $dir"
    got="$(sha256 "$dir/$name")"
    [[ "$got" == "$want" ]] || die "checksum mismatch for $name in $dir"
    n=$((n + 1))
  done < "$dir/SHA256SUMS"
  echo "    $n checksums match ($dir)"
}
version_gt() { [[ "$1" != "$2" && "$(printf '%s\n%s\n' "$1" "$2" | sort -V | tail -n1)" == "$1" ]]; }

# ------------------------------------------------------------------ 1. checks
step "checking preconditions for $TAG$([[ $DRY == 1 ]] && echo ' (dry run)')"
for c in git gh jq unzip cargo; do command -v "$c" >/dev/null || die "$c not found"; done
gh auth status >/dev/null 2>&1 || die "gh is not authenticated (gh auth login)"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[[ -n "$SDK" ]] || die "ANDROID_HOME is not set (source ~/hop-setup/env.sh)"
BT="$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n1)"
[[ -x "$BT/aapt2" && -x "$BT/apksigner" ]] || die "aapt2/apksigner not found in $SDK/build-tools"

KEYPROPS="${HOP_KEYSTORE_PROPERTIES:-/Users/nareshkarthigeyan/hop-setup/keystore.properties}"
[[ -f "$KEYPROPS" ]] || die "keystore properties not found at $KEYPROPS (set HOP_KEYSTORE_PROPERTIES)"
export HOP_KEYSTORE_PROPERTIES="$KEYPROPS"

git fetch --quiet --tags origin || die "git fetch failed"
problems=()
[[ "$(git rev-parse --abbrev-ref HEAD)" == main ]] || problems+=("not on main (on $(git rev-parse --abbrev-ref HEAD))")
[[ -z "$(git status --porcelain)" ]] || problems+=("the working tree has uncommitted changes")
[[ "$(git rev-parse HEAD)" == "$(git rev-parse origin/main)" ]] || problems+=("HEAD is not origin/main (pull or push first)")
if [[ ${#problems[@]} -gt 0 ]]; then
  for p in "${problems[@]}"; do
    if [[ $DRY == 1 ]]; then warn "$p (ignored in a dry run)"; else die "$p"; fi
  done
fi

if [[ "$(gh release view "$TAG" --repo "$REPO" --json isDraft -q .isDraft 2>/dev/null || true)" == false ]]; then
  die "$TAG is already published: https://github.com/$REPO/releases/tag/$TAG"
fi

RESUME=0
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  # Only a tag on HEAD made by an earlier run of this script is reused.
  if [[ $DRY == 0 && "$(git rev-parse "$TAG^{commit}")" == "$(git rev-parse HEAD)" \
        && "$(git log -1 --format=%s HEAD)" == "Release $TAG" ]]; then
    RESUME=1
    warn "resuming: $TAG already points at HEAD (\"Release $TAG\"); skipping the bump"
  else
    die "tag $TAG already exists"
  fi
fi

LAST_TAG="$(git tag -l 'v[0-9]*.[0-9]*.[0-9]*' | grep -vx "$TAG" | sed 's/^v//' | sort -V | tail -n1)"
[[ -n "$LAST_TAG" ]] || die "no previous v* tag found"
LAST_TAG="v$LAST_TAG"
version_gt "$VERSION" "${LAST_TAG#v}" || die "$VERSION is not newer than the latest tag $LAST_TAG"
echo "    previous release: $LAST_TAG"

# ---------------------------------------------------------------- work tree
TMP="$(mktemp -d "${TMPDIR:-/tmp}/hop-release.XXXXXX")"
WORK="$ROOT"
OUT="$ROOT/dist/$TAG"
UNCOMMITTED=0
cleanup() {
  # A failure between the bump and the commit leaves this checkout as it was.
  if [[ $UNCOMMITTED == 1 ]]; then
    git -C "$ROOT" checkout --quiet -- Cargo.toml Cargo.lock android/app/build.gradle.kts CHANGELOG.md || true
  fi
  if [[ $DRY == 1 && -d "$TMP/hop" ]]; then
    git -C "$ROOT" worktree remove --force "$TMP/hop" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT
if [[ $DRY == 1 ]]; then
  WORK="$TMP/hop"
  OUT="$TMP/dist/$TAG"
  git worktree add --quiet --detach "$WORK" HEAD
  # Share the build cache with this checkout (the build scripts use ./target).
  mkdir -p "$ROOT/target"
  ln -s "$ROOT/target" "$WORK/target"
  echo "    dry run: working in $WORK"
fi
GRADLE="$WORK/android/app/build.gradle.kts"

# ----------------------------------------------------------- 2. version bump
PREV_CODE="$(sed -n 's/.*versionCode = .*?: \([0-9][0-9]*\).*/\1/p' "$GRADLE")"
[[ "$PREV_CODE" =~ ^[0-9]+$ ]] || die "couldn't read versionCode from $GRADLE"
if [[ $RESUME == 1 ]]; then
  NEW_CODE="$PREV_CODE"
else
  NEW_CODE=$((PREV_CODE + 1))
fi

if [[ $RESUME == 0 ]]; then
  step "bumping to $VERSION (versionCode $PREV_CODE -> $NEW_CODE)"
  [[ $DRY == 1 ]] || UNCOMMITTED=1
  perl -0pi -e 's/(\[workspace\.package\]\nversion = ")[^"]+(")/${1}'"$VERSION"'${2}/' "$WORK/Cargo.toml"
  perl -pi -e 's/(versionCode = .*\?: )\d+/${1}'"$NEW_CODE"'/; s/(versionName = .*\?: ")[^"]+(")/${1}'"$VERSION"'${2}/' "$GRADLE"
  (cd "$WORK" && { cargo update --workspace --offline --quiet 2>/dev/null || cargo update --workspace --quiet; })
  grep -q "^version = \"$VERSION\"" "$WORK/Cargo.toml" || die "Cargo.toml bump failed"
  grep -q "?: $NEW_CODE\$" "$GRADLE" || die "versionCode bump failed"
  grep -q "?: \"$VERSION\"\$" "$GRADLE" || die "versionName bump failed"
  grep -q "version = \"$VERSION\"" <<<"$(grep -A1 '^name = "hop-core"' "$WORK/Cargo.lock")" || die "Cargo.lock bump failed"
fi

# ------------------------------------------------------------- 3. changelog
NOTES="$TMP/notes.md"
if [[ $RESUME == 1 ]]; then
  awk -v v="## $VERSION " 'index($0, v) == 1 {on = 1; next} on && /^## / {exit} on' "$WORK/CHANGELOG.md" > "$NOTES"
else
  step "drafting the CHANGELOG entry"
  SINCE="$(git log -1 --format=%cI "$LAST_TAG")"
  PRS="$(gh pr list --repo "$REPO" --state merged --base main --limit 300 \
          --search "merged:>$SINCE" --json number,title,labels,url)" || die "gh pr list failed"
  ENTRY="$TMP/entry.md"
  {
    printf '## %s - %s\n\n' "$VERSION" "$(date -u +%Y-%m-%d)"
    if [[ "$(jq length <<<"$PRS")" -gt 0 ]]; then
      jq -r '
        def section: [.labels[].name] as $l
          | if   ($l | index("skip-changelog")) then "skip"
            elif ($l | index("security"))       then "1 Security"
            elif ($l | index("enhancement"))    then "2 Added"
            elif ($l | index("bug"))            then "3 Fixed"
            elif ($l | index("dependencies"))   then "5 Dependencies"
            elif ($l | index("documentation"))  then "6 Documentation"
            else "4 Changed" end;
        map(. + {section: section}) | map(select(.section != "skip"))
        | group_by(.section)[]
        | "### \(.[0].section | sub("^[0-9] "; ""))\n\n"
          + (sort_by(.number) | map("- \(.title) (#\(.number))") | join("\n")) + "\n"' <<<"$PRS"
    else
      echo "### Changed"
      echo
      echo "<!-- No pull requests were merged since $LAST_TAG; these are the commits. Rewrite them for people. -->"
      git log --no-merges --format='- %s' "$LAST_TAG..HEAD"
      echo
    fi
  } > "$ENTRY"
  if [[ $EDIT == 1 && -t 0 && -t 1 ]]; then
    "${VISUAL:-${EDITOR:-vi}}" "$ENTRY" || die "editor exited with an error"
  fi
  [[ "$(head -n1 "$ENTRY")" == "## $VERSION "* ]] || die "the entry must start with '## $VERSION - <date>'"
  [[ "$(sed 1d "$ENTRY" | grep -c '[^[:space:]]')" -gt 0 ]] || die "the CHANGELOG entry is empty"
  grep -qF "$MARKER" "$WORK/CHANGELOG.md" || die "CHANGELOG.md lacks the marker line"
  awk -v marker="$MARKER" -v entry="$ENTRY" '
    { print }
    $0 == marker { print ""; while ((getline line < entry) > 0) print line }
  ' "$WORK/CHANGELOG.md" > "$TMP/CHANGELOG.md"
  mv "$TMP/CHANGELOG.md" "$WORK/CHANGELOG.md"
  sed 1d "$ENTRY" > "$NOTES"
  echo "    entry:"; sed 's/^/    | /' "$ENTRY"

  # ------------------------------------------------------ 4. commit and tag
  step "committing Release $TAG"
  git -C "$WORK" add Cargo.toml Cargo.lock android/app/build.gradle.kts CHANGELOG.md
  git -C "$WORK" commit --quiet -m "Release $TAG"
  UNCOMMITTED=0
  if [[ $DRY == 0 ]]; then
    git tag -a "$TAG" -m "Hop $VERSION"
    echo "    tagged $TAG (not pushed yet)"
  else
    echo "    dry run: committed in the temporary worktree only, no tag"
  fi
fi

# ----------------------------------------------------------------- 5. build
step "building the signed APK"
"$WORK/scripts/build-release.sh"
APK_SRC="$WORK/android/app/build/outputs/apk/release/app-release.apk"
[[ -f "$APK_SRC" ]] || die "no signed APK at $APK_SRC (unsigned build? check $KEYPROPS)"
rm -rf "$OUT"
mkdir -p "$OUT"
APK="$OUT/hop-$VERSION.apk"
cp "$APK_SRC" "$APK"

step "building the pub archives"
"$WORK/scripts/build-pub-all.sh" "$VERSION" "$OUT"
"$WORK/scripts/make-sums.sh" "$OUT" >/dev/null

# ---------------------------------------------------------------- 6. verify
step "verifying"
BADGING="$("$BT/aapt2" dump badging "$APK" | head -n1)"
[[ "$BADGING" == *"name='social.hop'"* ]] || die "unexpected package: $BADGING"
[[ "$BADGING" == *"versionCode='$NEW_CODE'"* ]] || die "APK versionCode is not $NEW_CODE: $BADGING"
[[ "$BADGING" == *"versionName='$VERSION'"* ]] || die "APK versionName is not $VERSION: $BADGING"
echo "    APK: social.hop $VERSION ($NEW_CODE)"

cert_of() { "$BT/apksigner" verify --print-certs "$1" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -n1; }
CERT="$(cert_of "$APK")"
[[ -n "$CERT" ]] || die "the APK is not signed"
mkdir -p "$TMP/prev"
gh release download "$LAST_TAG" --repo "$REPO" --pattern 'hop-*.apk' --dir "$TMP/prev" \
  || die "couldn't download the $LAST_TAG APK to compare signing keys"
PREV_APK="$(find "$TMP/prev" -name 'hop-*.apk' | head -n1)"
PREV_CERT="$(cert_of "$PREV_APK")"
[[ "$CERT" == "$PREV_CERT" ]] || die "signing key differs from $LAST_TAG ($CERT vs $PREV_CERT): installed apps could not update"
echo "    signer: $CERT (same as $LAST_TAG)"

expected="$( { echo "hop-$VERSION.apk"; echo SHA256SUMS
  for t in "${PUB_TARGETS[@]}"; do
    if [[ $t == windows-* ]]; then echo "hop-pub-$VERSION-$t.zip"; else echo "hop-pub-$VERSION-$t.tar.gz"; fi
  done; } | LC_ALL=C sort)"
actual="$(cd "$OUT" && find . -maxdepth 1 -type f ! -name '.*' | sed 's|^\./||' | LC_ALL=C sort)"
[[ "$expected" == "$actual" ]] || die "unexpected release files in $OUT:"$'\n'"$actual"$'\n'"expected:"$'\n'"$expected"
[[ "$(wc -l < "$OUT/SHA256SUMS")" -eq 8 ]] || die "SHA256SUMS should list 8 files"
grep -Eqv '^[0-9a-f]{64}  [^ ]+$' "$OUT/SHA256SUMS" && die "SHA256SUMS has a malformed line"
check_sums "$OUT"

case "$(uname -s)-$(uname -m)" in
  Darwin-arm64) HOST=macos-arm64 ;; Darwin-x86_64) HOST=macos-x86_64 ;;
  Linux-x86_64) HOST=linux-x86_64 ;; Linux-aarch64) HOST=linux-arm64 ;; *) HOST="" ;;
esac
if [[ -n "$HOST" ]]; then
  tar -xzf "$OUT/hop-pub-$VERSION-$HOST.tar.gz" -C "$TMP"
  PUBV="$("$TMP/hop-pub-$VERSION-$HOST/hop-pub" --version)"
  [[ "$PUBV" == *"$VERSION"* ]] || die "hop-pub --version says '$PUBV', not $VERSION"
  echo "    hop-pub --version: $PUBV"
fi

# --------------------------------------------------------------- 7. publish
if [[ $DRY == 1 ]]; then
  step "dry run complete; nothing was pushed, tagged or published"
  cp "$NOTES" "$OUT/../notes-$TAG.md"
  cp "$WORK/CHANGELOG.md" "$OUT/../CHANGELOG.md"
  git -C "$WORK" diff HEAD~1 --stat
  echo
  echo "Assets:   $OUT"
  ls -l "$OUT"
  echo "Notes:    $OUT/../notes-$TAG.md"
  echo "Would run:"
  echo "  git push origin main && git push origin $TAG"
  echo "  gh release create $TAG $OUT/* --draft --verify-tag --title 'Hop $VERSION' --notes-file notes-$TAG.md"
  echo "  gh release download $TAG (into a fresh folder) and check SHA256SUMS"
  echo "  gh release edit $TAG --draft=false --latest"
  # Keep the assets; only the worktree is removed.
  exit 0
fi

step "pushing main and $TAG"
git push origin main
git push origin "$TAG"

step "creating the draft release"
if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then
  gh release upload "$TAG" "$OUT"/* --repo "$REPO" --clobber
  gh release edit "$TAG" --repo "$REPO" --draft=true --title "Hop $VERSION" --notes-file "$NOTES"
else
  gh release create "$TAG" "$OUT"/* --repo "$REPO" --draft --verify-tag \
    --title "Hop $VERSION" --notes-file "$NOTES"
fi

step "downloading the draft's assets to check them"
DL="$TMP/download"
mkdir -p "$DL"
gh release download "$TAG" --repo "$REPO" --dir "$DL" || die "couldn't download the draft's assets; the release stays a draft"
cmp -s "$DL/SHA256SUMS" "$OUT/SHA256SUMS" || die "the uploaded SHA256SUMS differs from the local one; the release stays a draft"
[[ "$(cd "$DL" && find . -maxdepth 1 -type f | sed 's|^\./||' | LC_ALL=C sort)" == "$expected" ]] \
  || die "the draft's assets are not exactly the expected set; the release stays a draft"
check_sums "$DL"

step "publishing $TAG as the latest release"
gh release edit "$TAG" --repo "$REPO" --draft=false --latest
LATEST="$(gh api "repos/$REPO/releases/latest" -q .tag_name)"
[[ "$LATEST" == "$TAG" ]] || die "published, but releases/latest is $LATEST, not $TAG: check the release page"
URL="$(gh release view "$TAG" --repo "$REPO" --json url -q .url)"
echo
echo "Released Hop $VERSION: $URL"
