#!/usr/bin/env bash
# Lists the commits on main since a release tag, one line each, for
# scripts/next-version.sh and scripts/release-notes.sh:
#
#   LABELS<TAB>SUBJECT<TAB>BREAKING<TAB>PR<TAB>AUTHOR
#
#   scripts/release-commits.sh PREV_TAG [REF]     (REF defaults to HEAD)
#
# Main is squash-merged, so each first-parent commit is one pull request; its
# labels, number and author come from the GitHub API (gh, GH_TOKEN). A commit
# with no pull request (should not happen on main) gets empty fields.
set -euo pipefail

PREV="${1:?usage: release-commits.sh PREV_TAG [REF]}"
REF="${2:-HEAD}"
REPO="${GITHUB_REPOSITORY:-$(gh repo view --json nameWithOwner -q .nameWithOwner)}"

git rev-parse --verify --quiet "$PREV^{commit}" >/dev/null || { echo "no such tag: $PREV" >&2; exit 1; }

git log --first-parent --reverse --format=%H "$PREV..$REF" | while read -r sha; do
  subject="$(git log -1 --format=%s "$sha" | tr '\t' ' ')"
  breaking=0
  if grep -qE '^BREAKING[ -]CHANGE:' <<<"$(git log -1 --format=%B "$sha")"; then breaking=1; fi
  pr="$(gh api "repos/$REPO/commits/$sha/pulls" \
    -q '[.[] | select(.merged_at != null)][0] // {} | [(.labels // [] | map(.name) | join(",")), (.number // "" | tostring), (.user.login // "")] | @tsv' 2>/dev/null || true)"
  # Split by hand: read would drop an empty LABELS field.
  labels="${pr%%$'\t'*}"
  rest="${pr#*$'\t'}"; number="${rest%%$'\t'*}"; author="${rest#*$'\t'}"
  [[ -n "$pr" ]] || { labels=""; number=""; author=""; }
  printf '%s\t%s\t%s\t%s\t%s\n' "$labels" "$subject" "$breaking" "$number" "$author"
done
