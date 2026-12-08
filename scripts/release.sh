#!/usr/bin/env bash
# Cuts a Hop release through a pull request, then builds, signs, verifies and
# publishes it. Signing stays on this machine; main only changes by PR.
#
#   scripts/release.sh X.Y.Z [--dry-run] [--no-edit]
#
#   --dry-run   bump, CHANGELOG, build and verify in a temporary worktree,
#               then stop before opening the pull request: nothing is pushed,
#               merged, tagged or published. The assets stay in a temp folder.
#   --no-edit   don't open $EDITOR on the generated CHANGELOG entry.
#
# Steps; any failure stops the script, and nothing is published unless every
# check before it passed:
#   1. checks: on main, clean, up to date with origin, tag absent, X.Y.Z newer
#      than the latest v* tag, gh authenticated, keystore properties present
#      (HOP_KEYSTORE_PROPERTIES, default ~/hop-setup/keystore.properties)
#   2. branch release/vX.Y.Z from origin/main: Cargo.toml workspace version
#      (+ Cargo.lock), Android versionName and versionCode (previous + 1), and
#      a CHANGELOG.md entry drafted from the PRs merged since the last tag
#      (grouped by title type, with area labels), opened in $EDITOR;
#      one commit "release: vX.Y.Z"
#   3. push the branch, open the PR "release: vX.Y.Z" (label release), wait
#      for its checks, then wait for the maintainer to approve and
#      squash-merge it on GitHub. The script never merges anything itself.
#   4. build from the merge commit: scripts/build-release.sh (signed) ->
#      hop-X.Y.Z.apk, scripts/build-pub-all.sh X.Y.Z, scripts/make-sums.sh
#   5. verify: versionName/versionCode, signer certificate = previous
#      release's, the exact asset set, SHA256SUMS, the host's hop-pub --version
#   6. annotated tag vX.Y.Z on the merge commit, pushed
#   7. draft release with the CHANGELOG entry and all assets; download them
#      again and check them against SHA256SUMS; publish as latest
#
# Re-running continues where a failed or interrupted run stopped: an open
# release PR is waited for again (Ctrl-C while waiting is fine), a merged one
# is built, a pushed tag is reused, a draft release gets its assets replaced.
# A published release is never touched.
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
usage() { awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"; }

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
BRANCH="release/$TAG"
TITLE="release: $TAG"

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
for c in git gh jq unzip cargo perl; do command -v "$c" >/dev/null || die "$c not found"; done
gh auth status >/dev/null 2>&1 || die "gh is not authenticated (gh auth login)"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[[ -n "$SDK" ]] || die "ANDROID_HOME is not set (source ~/hop-setup/env.sh)"
BT="$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n1)"
[[ -x "$BT/aapt2" && -x "$BT/apksigner" ]] || die "aapt2/apksigner not found in $SDK/build-tools"

KEYPROPS="${HOP_KEYSTORE_PROPERTIES:-/Users/nareshkarthigeyan/hop-setup/keystore.properties}"
[[ -f "$KEYPROPS" ]] || die "keystore properties not found at $KEYPROPS (set HOP_KEYSTORE_PROPERTIES)"
export HOP_KEYSTORE_PROPERTIES="$KEYPROPS"

git fetch --quiet --tags origin || die "git fetch failed"
if [[ "$(gh release view "$TAG" --repo "$REPO" --json isDraft -q .isDraft 2>/dev/null || true)" == false ]]; then
  die "$TAG is already published: https://github.com/$REPO/releases/tag/$TAG"
fi

LAST_TAG="$(git tag -l 'v[0-9]*.[0-9]*.[0-9]*' | grep -vx "$TAG" | sed 's/^v//' | sort -V | tail -n1 || true)"
[[ -n "$LAST_TAG" ]] || die "no previous v* tag found"
LAST_TAG="v$LAST_TAG"
version_gt "$VERSION" "${LAST_TAG#v}" || die "$VERSION is not newer than the latest tag $LAST_TAG"
echo "    previous release: $LAST_TAG"

# Where did an earlier run stop? fresh | pr-open | merged
STAGE=fresh
PR=""
MERGE_SHA=""
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  MERGE_SHA="$(git rev-parse "$TAG^{commit}")"
  git merge-base --is-ancestor "$MERGE_SHA" origin/main || die "tag $TAG exists but is not on main"
  [[ "$(git log -1 --format=%s "$MERGE_SHA")" == "$TITLE"* ]] || die "tag $TAG exists on a commit that is not '$TITLE'"
  STAGE=merged
elif [[ $DRY == 0 ]]; then
  PRJSON="$(gh pr list --repo "$REPO" --head "$BRANCH" --state all --json number,state,mergeCommit --limit 1)"
  if [[ "$(jq length <<<"$PRJSON")" -gt 0 ]]; then
    PR="$(jq -r '.[0].number' <<<"$PRJSON")"
    case "$(jq -r '.[0].state' <<<"$PRJSON")" in
      OPEN) STAGE=pr-open ;;
      MERGED) STAGE=merged; MERGE_SHA="$(jq -r '.[0].mergeCommit.oid' <<<"$PRJSON")" ;;
      *) die "release PR #$PR was closed without merging; delete the branch $BRANCH and rerun" ;;
    esac
  fi
fi
[[ $STAGE == fresh ]] || warn "resuming: $STAGE${PR:+ (PR #$PR)}${MERGE_SHA:+ at ${MERGE_SHA::10}}"

if [[ $STAGE == fresh ]]; then
  problems=()
  [[ "$(git rev-parse --abbrev-ref HEAD)" == main ]] || problems+=("not on main (on $(git rev-parse --abbrev-ref HEAD))")
  [[ -z "$(git status --porcelain)" ]] || problems+=("the working tree has uncommitted changes")
  [[ "$(git rev-parse HEAD)" == "$(git rev-parse origin/main)" ]] || problems+=("HEAD is not origin/main (git pull first)")
  git ls-remote --exit-code --heads origin "$BRANCH" >/dev/null 2>&1 && problems+=("branch $BRANCH already exists on origin without a PR; delete it first")
  for p in ${problems[@]+"${problems[@]}"}; do
    if [[ $DRY == 1 ]]; then warn "$p (ignored in a dry run)"; else die "$p"; fi
  done
fi

TMP="$(mktemp -d "${TMPDIR:-/tmp}/hop-release.XXXXXX")"
WORKTREES=()
cleanup() {
  local w
  for w in ${WORKTREES[@]+"${WORKTREES[@]}"}; do
    git -C "$ROOT" worktree remove --force "$w" >/dev/null 2>&1 || true
  done
}
trap cleanup EXIT
worktree() { # DIR [OPTIONS...] COMMIT: a worktree that shares ./target with this checkout
  local dir="$1" ref="${!#}"; shift
  git worktree add --quiet "${@:1:$#-1}" "$dir" "$ref"
  WORKTREES+=("$dir")
  mkdir -p "$ROOT/target"
  ln -s "$ROOT/target" "$dir/target"
}

# ------------------------------------------------ 2. release branch (bump)
NOTES="$TMP/notes.md"
if [[ $STAGE == fresh ]]; then
  WORK="$TMP/bump"
  if [[ $DRY == 1 ]]; then
    worktree "$WORK" --detach HEAD
  else
    git show-ref --verify --quiet "refs/heads/$BRANCH" && die "local branch $BRANCH exists; delete it (git branch -D $BRANCH) and rerun"
    worktree "$WORK" -b "$BRANCH" origin/main
  fi
  GRADLE="$WORK/android/app/build.gradle.kts"
  PREV_CODE="$(sed -n 's/.*versionCode = .*?: \([0-9][0-9]*\).*/\1/p' "$GRADLE")"
  [[ "$PREV_CODE" =~ ^[0-9]+$ ]] || die "couldn't read versionCode from $GRADLE"
  NEW_CODE=$((PREV_CODE + 1))

  step "bumping to $VERSION (versionCode $PREV_CODE -> $NEW_CODE)"
  perl -0pi -e 's/(\[workspace\.package\]\nversion = ")[^"]+(")/${1}'"$VERSION"'${2}/' "$WORK/Cargo.toml"
  perl -pi -e 's/(versionCode = .*\?: )\d+/${1}'"$NEW_CODE"'/; s/(versionName = .*\?: ")[^"]+(")/${1}'"$VERSION"'${2}/' "$GRADLE"
  (cd "$WORK" && { cargo update --workspace --offline --quiet 2>/dev/null || cargo update --workspace --quiet; })
  grep -q "^version = \"$VERSION\"" "$WORK/Cargo.toml" || die "Cargo.toml bump failed"
  grep -q "?: $NEW_CODE\$" "$GRADLE" || die "versionCode bump failed"
  grep -q "?: \"$VERSION\"\$" "$GRADLE" || die "versionName bump failed"
  grep -q "version = \"$VERSION\"" <<<"$(grep -A1 '^name = "hop-core"' "$WORK/Cargo.lock")" || die "Cargo.lock bump failed"

  step "drafting the CHANGELOG entry"
  SINCE="$(git log -1 --format=%cI "$LAST_TAG")"
  PRS="$(gh pr list --repo "$REPO" --state merged --base main --limit 300 \
          --search "merged:>$SINCE" --json number,title,labels)" || die "gh pr list failed"
  ENTRY="$TMP/entry.md"
  {
    printf '## %s - %s\n\n' "$VERSION" "$(date -u +%Y-%m-%d)"
    if [[ "$(jq length <<<"$PRS")" -gt 0 ]]; then
      # Sections from the Conventional Commits type of each squash-merged
      # PR title; area labels (.github/labeler.yml) in brackets.
      jq -r '
        def areas: [.labels[].name | select(IN("core","net","android","pub","docs","ci","brand"))];
        def parsed: (.title | capture("^(?<type>[a-z]+)(\\((?<scope>[^)]*)\\))?(?<bang>!)?: (?<desc>.*)$")) // {type: "other", scope: null, bang: null, desc: .title};
        def section($p; $labels):
            if   ($labels | index("skip-changelog")) or $p.type == "release" then null
            elif ($labels | index("security"))   then "1 Security"
            elif $p.bang == "!"                  then "2 Breaking changes"
            elif $p.type == "feat"               then "3 Added"
            elif $p.type == "fix"                then "4 Fixed"
            elif $p.type == "perf"               then "5 Performance"
            elif $p.scope == "deps"              then "8 Dependencies"
            elif $p.type == "docs"               then "7 Documentation"
            else "6 Changed" end;
        map(. as $pr | ([.labels[].name]) as $labels | ($pr | parsed) as $p
            | {number, areas: ($pr | areas), desc: $p.desc, section: section($p; $labels)})
        | map(select(.section != null))
        | group_by(.section)[]
        | "### \(.[0].section | sub("^[0-9] "; ""))\n\n"
          + (sort_by(.number)
             | map("- \(.desc | (.[:1] | ascii_upcase) + .[1:]) (#\(.number)\(if (.areas | length) > 0 then "; " + (.areas | join(", ")) else "" end))")
             | join("\n")) + "\n"' <<<"$PRS"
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

  git -C "$WORK" add Cargo.toml Cargo.lock android/app/build.gradle.kts CHANGELOG.md
  git -C "$WORK" commit --quiet -m "$TITLE"
  echo "    committed '$TITLE'$([[ $DRY == 1 ]] && echo ' in a temporary worktree' || echo " on $BRANCH")"
fi

# ------------------------------------------------- 3. pull request (merge)
if [[ $DRY == 0 && $STAGE == fresh ]]; then
  step "opening the release pull request"
  git -C "$WORK" push --quiet -u origin "$BRANCH"
  gh label create release --repo "$REPO" --color FF5B2E --description "Release pull requests (scripts/release.sh)" >/dev/null 2>&1 || true
  {
    cat "$NOTES"
    printf '\n---\nOpened by scripts/release.sh %s. Approve and squash-merge it when the checks pass; the script is waiting, and then builds from the merge commit, tags and publishes %s.\n' "$VERSION" "$TAG"
  } > "$TMP/pr-body.md"
  URL="$(gh pr create --repo "$REPO" --base main --head "$BRANCH" --title "$TITLE" --body-file "$TMP/pr-body.md" --label release)"
  PR="${URL##*/}"
  echo "    $URL"
  STAGE=pr-open
fi

if [[ $STAGE == pr-open ]]; then
  cleanup; WORKTREES=()
  step "waiting for the checks on PR #$PR"
  for _ in $(seq 1 30); do
    [[ "$(gh pr checks "$PR" --repo "$REPO" --json name -q length 2>/dev/null || echo 0)" -gt 0 ]] && break
    sleep 10
  done
  gh pr checks "$PR" --repo "$REPO" --watch --fail-fast --interval 30 \
    || die "checks failed on PR #$PR; fix them on $BRANCH and rerun"
  # Never merged here: main needs the code owner's approval and merge.
  step "waiting for the maintainer to approve and squash-merge PR #$PR"
  echo "    https://github.com/$REPO/pull/$PR"
  echo "    (Ctrl-C is safe: rerun scripts/release.sh $VERSION to continue.)"
  while :; do
    state="$(gh pr view "$PR" --repo "$REPO" --json state -q .state 2>/dev/null || echo UNKNOWN)"
    case "$state" in
      MERGED) break ;;
      CLOSED) die "PR #$PR was closed without merging; nothing was tagged or published" ;;
    esac
    sleep 30
  done
  MERGE_SHA="$(gh pr view "$PR" --repo "$REPO" --json mergeCommit -q .mergeCommit.oid)"
  [[ -n "$MERGE_SHA" && "$MERGE_SHA" != null ]] || die "PR #$PR has no merge commit"
  echo "    merged as ${MERGE_SHA::10}"
  git fetch --quiet origin main
  STAGE=merged
fi

# ------------------------------------------------------------- 4. build
if [[ $STAGE == merged ]]; then
  git cat-file -e "$MERGE_SHA^{commit}" 2>/dev/null || git fetch --quiet origin main
  git merge-base --is-ancestor "$MERGE_SHA" origin/main || die "${MERGE_SHA::10} is not on origin/main"
  [[ "$(git log -1 --format=%s "$MERGE_SHA")" == "$TITLE"* ]] || die "${MERGE_SHA::10} is not the '$TITLE' commit"
  WORK="$TMP/build"
  worktree "$WORK" --detach "$MERGE_SHA"
  awk -v v="## $VERSION " 'index($0, v) == 1 {on = 1; next} on && /^## / {exit} on' "$WORK/CHANGELOG.md" > "$NOTES"
  [[ -s "$NOTES" ]] || die "CHANGELOG.md at ${MERGE_SHA::10} has no entry for $VERSION"
  OUT="$ROOT/dist/$TAG"
  echo "    building from the merge commit ${MERGE_SHA::10}"
else
  OUT="$TMP/dist/$TAG" # dry run: build the bump commit in the temporary worktree
fi
GRADLE="$WORK/android/app/build.gradle.kts"
NEW_CODE="$(sed -n 's/.*versionCode = .*?: \([0-9][0-9]*\).*/\1/p' "$GRADLE")"
grep -q "^version = \"$VERSION\"" "$WORK/Cargo.toml" || die "the commit to build is not version $VERSION"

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

# ---------------------------------------------------------------- 5. verify
step "verifying"
# Whole output first: `| head` would SIGPIPE aapt2 and fail under pipefail.
BADGING="$("$BT/aapt2" dump badging "$APK")"
BADGING="${BADGING%%$'\n'*}"
[[ "$BADGING" == *"name='social.hop'"* ]] || die "unexpected package: $BADGING"
[[ "$BADGING" == *"versionCode='$NEW_CODE'"* ]] || die "APK versionCode is not $NEW_CODE: $BADGING"
[[ "$BADGING" == *"versionName='$VERSION'"* ]] || die "APK versionName is not $VERSION: $BADGING"
echo "    APK: social.hop $VERSION ($NEW_CODE)"

cert_of() { "$BT/apksigner" verify --print-certs "$1" | awk -F': ' '/^Signer #1 certificate SHA-256 digest: / && !n++ { print $2 }'; }
CERT="$(cert_of "$APK")"
[[ -n "$CERT" ]] || die "the APK is not signed"
mkdir -p "$TMP/prev"
gh release download "$LAST_TAG" --repo "$REPO" --pattern 'hop-*.apk' --dir "$TMP/prev" \
  || die "couldn't download the $LAST_TAG APK to compare signing keys"
PREV_APKS=("$TMP"/prev/hop-*.apk)
PREV_APK="${PREV_APKS[0]}"
[[ -f "$PREV_APK" ]] || die "$LAST_TAG has no hop-*.apk asset"
PREV_CERT="$(cert_of "$PREV_APK")"
[[ "$CERT" == "$PREV_CERT" ]] || die "signing key differs from $LAST_TAG ($CERT vs $PREV_CERT): installed apps could not update"
echo "    signer: $CERT (same as $LAST_TAG)"

expected="$( { echo "hop-$VERSION.apk"; echo SHA256SUMS
  for t in "${PUB_TARGETS[@]}"; do
    if [[ $t == windows-* ]]; then echo "hop-pub-$VERSION-$t.zip"; else echo "hop-pub-$VERSION-$t.tar.gz"; fi
  done; } | LC_ALL=C sort)"
actual="$(cd "$OUT" && find . -maxdepth 1 -type f ! -name '.*' | sed 's|^\./||' | LC_ALL=C sort)"
[[ "$expected" == "$actual" ]] || die "unexpected release files in $OUT:"$'\n'"$actual"$'\n'"expected:"$'\n'"$expected"
[[ "$(wc -l < "$OUT/SHA256SUMS")" -eq 7 ]] || die "SHA256SUMS should list the 7 other files"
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

if [[ $DRY == 1 ]]; then
  step "dry run complete: nothing was pushed, merged, tagged or published"
  cp "$NOTES" "$TMP/dist/notes-$TAG.md"
  cp "$WORK/CHANGELOG.md" "$TMP/dist/CHANGELOG.md"
  git -C "$WORK" show --stat --format='%s' HEAD
  echo "Assets:  $OUT"
  ls -l "$OUT"
  echo "Notes:   $TMP/dist/notes-$TAG.md"
  echo "A real run would now:"
  echo "  push $BRANCH and open the PR '$TITLE' (label release)"
  echo "  gh pr checks --watch, then wait for you to approve and squash-merge it"
  echo "  build again from the merge commit and repeat these checks"
  echo "  git tag -a $TAG <merge commit> && git push origin $TAG"
  echo "  gh release create $TAG <assets> --draft --verify-tag --title 'Hop $VERSION' --notes-file notes"
  echo "  gh release download $TAG into a fresh folder and check SHA256SUMS"
  echo "  gh release edit $TAG --draft=false --latest"
  exit 0
fi

# ------------------------------------------------------------------- 6. tag
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  [[ "$(git rev-parse "$TAG^{commit}")" == "$MERGE_SHA" ]] || die "tag $TAG is not on ${MERGE_SHA::10}"
else
  step "tagging ${MERGE_SHA::10} as $TAG"
  git tag -a "$TAG" "$MERGE_SHA" -m "Hop $VERSION"
fi
git ls-remote --exit-code --tags origin "refs/tags/$TAG" >/dev/null 2>&1 || git push origin "refs/tags/$TAG"

# --------------------------------------------------------------- 7. publish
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
