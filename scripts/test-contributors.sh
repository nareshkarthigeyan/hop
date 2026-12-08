#!/usr/bin/env bash
# Tests the bot and AI filters of scripts/contributors.sh on a fixture (no network).
# Run: scripts/test-contributors.sh
set -euo pipefail
C="$(dirname "${BASH_SOURCE[0]}")/contributors.sh"

got="$("$C" --filter <<'EOF'
{"login":"alice","type":"User","name":"Alice Liddell","contributions":3}
{"login":"bob","type":"User","name":"","contributions":40}
{"login":"dependabot[bot]","type":"Bot","contributions":90}
{"login":"github-actions","type":"User","contributions":12}
{"login":"renovate","type":"User","contributions":5}
{"login":"some-helper[bot]","type":"User","contributions":2}
{"login":"ci-runner","type":"Bot","contributions":7}
{"login":"claude","type":"User","name":"Claude","contributions":50}
{"login":"helper-7","type":"User","name":"Anthropic Claude","contributions":8}
{"login":"ClaudeBot","type":"User","contributions":4}
{"login":"carol","type":"User","name":"Carol","contributions":3}
EOF
)"

want='[{"login":"bob","name":"bob","contributions":40},{"login":"alice","name":"Alice Liddell","contributions":3},{"login":"carol","name":"Carol","contributions":3}]'

if [[ "$(jq -c . <<< "$got")" != "$want" ]]; then
  echo "FAIL contributors filter"
  echo " want: $want"
  echo "  got: $(jq -c . <<< "$got")"
  exit 1
fi
echo "contributors filter: ok"
