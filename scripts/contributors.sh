#!/usr/bin/env bash
# Writes the people who built Hop to android/app/src/main/assets/contributors.json,
# shown in Settings -> About & support -> Credits. Run: scripts/contributors.sh
#
# Each person's GitHub picture (96 px) is bundled next to it as
# assets/contributors/<login>, so the app shows it without fetching anything
# at runtime. A picture that fails to download is skipped (the app falls back
# to a generated avatar); pictures of people no longer listed are removed.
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
    gh api "repos/$REPO/contributors" --paginate --jq '.[] | {login, type, contributions, avatar_url}'
  else
    local page=1 body
    while :; do
      body="$(get "repos/$REPO/contributors?per_page=100&page=$page")"
      [[ "$(jq 'length' <<< "$body")" -gt 0 ]] || break
      jq -c '.[] | {login, type, contributions, avatar_url}' <<< "$body"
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

# Pictures, bundled at build time (never fetched by the app).
AVATARS="$(dirname "$OUT")/contributors"
mkdir -p "$AVATARS"
logins="$(jq -r '.[].login' "$OUT")"
for f in "$AVATARS"/*; do
  [[ -e "$f" ]] || continue
  grep -qxF "$(basename "$f")" <<< "$logins" || rm -f "$f"
done
got=0
while IFS= read -r login; do
  [[ "$login" =~ ^[A-Za-z0-9-]{1,39}$ ]] || continue
  url="$(jq -r --arg l "$login" 'select(.login == $l) | .avatar_url // empty' "$tmp.lines" | head -n 1)"
  [[ "$url" == https://avatars.githubusercontent.com/* ]] || continue
  [[ "$url" == *\?* ]] && url="$url&s=96" || url="$url?s=96"
  pic="$(mktemp)"
  if curl -fsSL --max-time 20 --max-filesize 65536 "$url" -o "$pic" \
    && [[ -s "$pic" ]] && [[ "$(wc -c < "$pic")" -le 65536 ]] \
    && magic="$(head -c 4 "$pic" | od -An -tx1 | tr -d ' \n')" \
    && [[ "$magic" == 89504e47 || "$magic" == ffd8ff* || "$magic" == 47494638 || "$magic" == 52494646 ]]; then
    mv "$pic" "$AVATARS/$login"
    got=$((got + 1))
  else
    rm -f "$pic"
    echo "contributors.sh: no picture for $login (the app shows a generated avatar)" >&2
  fi
done <<< "$logins"
echo "contributors.sh: $got pictures -> $AVATARS"
