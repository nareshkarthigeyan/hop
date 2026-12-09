#!/usr/bin/env bash
# Writes the Markdown notes for a release from scripts/release-commits.sh
# output, grouped by the Conventional Commit type of each PR title.
#
#   scripts/release-notes.sh VERSION PREV_TAG [FILE]      (FILE defaults to stdin)
#
# Groups: Breaking changes ("!" or a BREAKING CHANGE footer), New (feat),
# Fixed (fix, revert), Faster (perf), Documentation (docs), and Other changes
# (refactor, build, ci, chore, test, style, anything else). Titles of type
# "release" are left out. The installation footer matches what the release
# assets are called.
set -euo pipefail

VERSION="${1:?usage: release-notes.sh VERSION PREV_TAG [FILE]}"
PREV="${2:?usage: release-notes.sh VERSION PREV_TAG [FILE]}"
INPUT="${3:-/dev/stdin}"
REPO="${GITHUB_REPOSITORY:-nareshkarthigeyan/hop}"

declare -a breaking=() added=() fixed=() faster=() docs=() other=()
re='^([a-z]+)(\([^)]*\))?(!)?: (.*)$'

while IFS= read -r line || [[ -n "$line" ]]; do
  [[ "$line" == *$'\t'* ]] || continue
  IFS=$'\x1f' read -r _labels subject brk pr author <<<"${line//$'\t'/$'\x1f'}"
  [[ -n "$subject" ]] || continue
  # "title (#12)": the PR link is added below, from the PR number.
  subject="${subject% (#[0-9]*)}"
  type="" scope="" bang="" text="$subject"
  if [[ "$subject" =~ $re ]]; then
    type="${BASH_REMATCH[1]}" scope="${BASH_REMATCH[2]}" bang="${BASH_REMATCH[3]}" text="${BASH_REMATCH[4]}"
  fi
  [[ "$type" == release ]] && continue
  scope="${scope#(}"; scope="${scope%)}"
  item="- ${scope:+**$scope:** }$text"
  [[ -n "${pr:-}" ]] && item+=" (#$pr)"
  [[ -n "${author:-}" ]] && item+=" @$author"
  if [[ -n "$bang" || "${brk:-0}" == 1 ]]; then
    breaking+=("$item")
  else
    case "$type" in
      feat) added+=("$item") ;;
      fix | revert) fixed+=("$item") ;;
      perf) faster+=("$item") ;;
      docs) docs+=("$item") ;;
      *) other+=("$item") ;;
    esac
  fi
done < "$INPUT"

section() {
  local title="$1"; shift
  [[ $# -gt 0 ]] || return 0
  printf '### %s\n\n' "$title"
  printf '%s\n' "$@"
  printf '\n'
}

section "Breaking changes" ${breaking[@]+"${breaking[@]}"}
section "New" ${added[@]+"${added[@]}"}
section "Fixed" ${fixed[@]+"${fixed[@]}"}
section "Faster" ${faster[@]+"${faster[@]}"}
section "Documentation" ${docs[@]+"${docs[@]}"}
section "Other changes" ${other[@]+"${other[@]}"}

cat <<EOF
### Install or update

- **Android (8+):** download \`hop-$VERSION.apk\` and open it, or update from the app's update card. Hop checks the download against \`SHA256SUMS\` and the signing key before installing. \`x86_64-hop-$VERSION.apk\` is for x86_64 devices (emulators, some Chromebooks).
- **Pub:** \`curl -fsSL https://raw.githubusercontent.com/$REPO/main/scripts/install-pub.sh | sh\`, or download the \`hop-pub-$VERSION-<os>-<arch>\` archive for your system.

**Full list of changes:** https://github.com/$REPO/compare/$PREV...v$VERSION
EOF
