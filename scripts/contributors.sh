#!/usr/bin/env bash
# Writes the people who built Hop to android/app/src/main/assets/contributors.json,
# shown in Settings -> About & support -> Credits. Run: scripts/contributors.sh
#
# Uses `gh api` (GH_TOKEN, or a logged-in gh) when it can, otherwise the public
# API anonymously with curl. Bots and AI-assistant identities are never listed.
# On any failure the existing file is left untouched and the script exits 1.
#
#   scripts/contributors.sh [OUT]    fetch and write OUT (default: the asset above)
#   scripts/contributors.sh --filter reads JSON lines {login, type?, name?, contributions}
#                                    on stdin, prints the filtered, sorted JSON array
#                                    (no network; used by scripts/test-contributors.sh)
set -euo pipefail

REPO="nareshkarthigeyan/hop"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DEFAULT="$ROOT/android/app/src/main/assets/contributors.json"

# Bots, then AI assistants (by login or name), then most contributions first.
# shellcheck disable=SC2016 # a jq program: $l is jq's, not the shell's
FILTER='
  map(select(
      ((.type // "User") != "Bot")
      and ((.login | ascii_downcase) | test("\\[bot\\]$") | not)
      and ((.login | ascii_downcase) as $l | ["dependabot", "github-actions", "renovate", "renovate-bot"] | index($l) | not)
      and (([.login, (.name // "")] | map(ascii_downcase) | any(test("claude|anthropic"))) | not)
  ))
  | map({login, name: ((.name // "") | if . == "" then null else . end), contributions})
  | map(.name //= .login)
  | sort_by(-.contributions, (.login | ascii_downcase))
'

if [[ "${1:-}" == "--filter" ]]; then
  jq -s "$FILTER"
  exit 0
fi

OUT="${1:-$OUT_DEFAULT}"
command -v jq > /dev/null || { echo "contributors.sh: jq is required" >&2; exit 1; }

use_gh=false
if command -v gh > /dev/null && { [[ -n "${GH_TOKEN:-}" ]] || gh auth status > /dev/null 2>&1; }; then
  use_gh=true
fi

# get PATH: one API response body on stdout.
get() {
  if $use_gh; then
    gh api "$1"
  else
    curl -fsSL -H "Accept: application/vnd.github+json" "https://api.github.com/$1"
  fi
}

# Every contributor as one JSON line {login, type, contributions}.
list() {
  if $use_gh; then
    gh api "repos/$REPO/contributors" --paginate --jq '.[] | {login, type, contributions}'
  else
    local page=1 body
    while :; do
      body="$(get "repos/$REPO/contributors?per_page=100&page=$page")"
      [[ "$(jq 'length' <<< "$body")" -gt 0 ]] || break
      jq -c '.[] | {login, type, contributions}' <<< "$body"
      page=$((page + 1))
    done
  fi
}

tmp="$(mktemp)"
trap 'rm -f "$tmp" "$tmp.lines"' EXIT

list > "$tmp.lines"
# Drop bots before looking up names, so they cost no API calls.
jq -c "select((.type // \"User\") != \"Bot\" and ((.login | ascii_downcase) | test(\"\\\\[bot\\\\]$\") | not))" "$tmp.lines" |
  while IFS= read -r line; do
    login="$(jq -r '.login' <<< "$line")"
    name="$(get "users/$login" | jq -r '.name // ""')"
    jq -c --arg name "$name" '. + {name: $name}' <<< "$line"
  done | jq -s "$FILTER" > "$tmp"

jq -e 'type == "array"' "$tmp" > /dev/null
mkdir -p "$(dirname "$OUT")"
mv "$tmp" "$OUT"
echo "contributors.sh: $(jq length "$OUT") contributors -> $OUT"
