#!/usr/bin/env bash
# Decides the next release from the pull requests merged since the last tag.
#
#   scripts/next-version.sh LATEST_TAG [FILE]
#
# LATEST_TAG is the newest vX.Y.Z tag (v0.2.1). FILE (default stdin) has one
# line per squash-merged commit since that tag:
#
#   LABELS<TAB>SUBJECT<TAB>BREAKING
#
# LABELS: the PR's labels, comma-separated (may be empty).
# SUBJECT: the commit subject, which is the PR title plus " (#N)".
# BREAKING: 1 if the commit message has a "BREAKING CHANGE:" footer, else 0.
# Further tab-separated fields are ignored (scripts/release-commits.sh adds
# the PR number and author for the release notes).
#
# Prints "BUMP VERSION", e.g. "minor 0.3.0", or "none 0.2.1" when nothing
# releases. Per commit:
#   label release:skip                          -> none (held back)
#   label release:major / :minor / :patch       -> that bump
#   otherwise, from the Conventional Commit type of the subject:
#     "!" after the type, or a BREAKING footer  -> major (minor before 1.0.0)
#     feat                                      -> minor
#     fix, perf, revert (and "Revert ...")      -> patch
#     anything else (docs, chore, ci, ...)      -> none
# The release takes the largest bump of all commits, so a merge that is
# skipped or whose release failed still ships with the next one.
set -euo pipefail

LATEST="${1:?usage: next-version.sh LATEST_TAG [FILE]}"
INPUT="${2:-/dev/stdin}"

[[ "$LATEST" =~ ^v?([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] || { echo "not a vX.Y.Z tag: $LATEST" >&2; exit 2; }
MAJOR=${BASH_REMATCH[1]} MINOR=${BASH_REMATCH[2]} PATCH=${BASH_REMATCH[3]}

rank() { case "$1" in major) echo 3 ;; minor) echo 2 ;; patch) echo 1 ;; *) echo 0 ;; esac; }

# The bump one commit asks for.
bump_of() {
  local labels=",$1," subject="$2" breaking="$3"
  case "$labels" in
    *,release:skip,*) echo none; return ;;
    *,release:major,*) echo major; return ;;
    *,release:minor,*) echo minor; return ;;
    *,release:patch,*) echo patch; return ;;
  esac
  local re='^([a-z]+)(\([^)]*\))?(!)?: '
  if [[ "$subject" =~ $re ]]; then
    local type="${BASH_REMATCH[1]}" bang="${BASH_REMATCH[3]}"
    if [[ -n "$bang" || "$breaking" == 1 ]]; then
      if (( MAJOR >= 1 )); then echo major; else echo minor; fi
      return
    fi
    case "$type" in
      feat) echo minor ;;
      fix | perf | revert) echo patch ;;
      *) echo none ;;
    esac
  elif [[ "$subject" == Revert\ * ]]; then
    echo patch
  else
    echo none
  fi
}

best=none
# Fields are split by hand: read would merge an empty LABELS field away,
# because a tab in IFS counts as whitespace.
while IFS= read -r line || [[ -n "$line" ]]; do
  [[ "$line" == *$'\t'* ]] || continue
  labels="${line%%$'\t'*}"
  rest="${line#*$'\t'}"
  subject="${rest%%$'\t'*}"
  breaking=0
  if [[ "$rest" == *$'\t'* ]]; then
    rest="${rest#*$'\t'}"
    breaking="${rest%%$'\t'*}"
  fi
  b="$(bump_of "$labels" "$subject" "$breaking")"
  if (( $(rank "$b") > $(rank "$best") )); then best="$b"; fi
done < "$INPUT"

case "$best" in
  major) MAJOR=$((MAJOR + 1)) MINOR=0 PATCH=0 ;;
  minor) MINOR=$((MINOR + 1)) PATCH=0 ;;
  patch) PATCH=$((PATCH + 1)) ;;
esac
if (( MINOR > 99 || PATCH > 99 )); then
  echo "$MAJOR.$MINOR.$PATCH: minor and patch must stay below 100 (versionCode = MAJOR*10000+MINOR*100+PATCH)" >&2
  exit 1
fi
echo "$best $MAJOR.$MINOR.$PATCH"
