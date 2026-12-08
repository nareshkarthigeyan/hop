#!/usr/bin/env bash
# Tests for scripts/next-version.sh. Run: scripts/test-next-version.sh
set -euo pipefail
NV="$(dirname "${BASH_SOURCE[0]}")/next-version.sh"
T=$'\t'
fails=0 n=0

# check NAME LATEST EXPECTED [LINE...]  (each LINE is LABELS<TAB>SUBJECT<TAB>BREAKING)
check() {
  local name="$1" latest="$2" want="$3" got
  shift 3
  n=$((n + 1))
  got="$(printf '%s\n' "$@" | "$NV" "$latest")"
  if [[ "$got" != "$want" ]]; then
    echo "FAIL $name: want '$want', got '$got'"
    fails=$((fails + 1))
  fi
}

# One commit, by Conventional Commit type.
check "fix"            v0.2.1 "patch 0.2.2" "${T}fix(net): retry dials (#12)${T}0"
check "perf"           v0.2.1 "patch 0.2.2" "${T}perf: faster sync (#12)${T}0"
check "revert type"    v0.2.1 "patch 0.2.2" "${T}revert: feat(ui): dark map (#12)${T}0"
check "GitHub revert"  v0.2.1 "patch 0.2.2" "${T}Revert \"feat(ui): dark map (#11)\" (#12)${T}0"
check "feat"           v0.2.1 "minor 0.3.0" "${T}feat(android): voice notes (#12)${T}0"
check "feat no scope"  v0.2.1 "minor 0.3.0" "${T}feat: voice notes (#12)${T}0"
for t in docs chore ci test style refactor build release; do
  check "$t is none"   v0.2.1 "none 0.2.1"  "${T}$t: something (#12)${T}0"
done
check "not conventional" v0.2.1 "none 0.2.1" "${T}Update README (#12)${T}0"
check "uppercase type"   v0.2.1 "none 0.2.1" "${T}Feat: thing (#12)${T}0"
check "no commits"       v0.2.1 "none 0.2.1"

# Breaking changes: minor before 1.0, major after.
check "bang pre-1.0"       v0.2.1 "minor 0.3.0" "${T}feat(proto)!: new envelope (#12)${T}0"
check "bang fix pre-1.0"   v0.2.1 "minor 0.3.0" "${T}fix!: drop v0.1 peers (#12)${T}0"
check "footer pre-1.0"     v0.2.1 "minor 0.3.0" "${T}fix: drop v0.1 peers (#12)${T}1"
check "bang post-1.0"      v1.4.2 "major 2.0.0" "${T}feat!: new envelope (#12)${T}0"
check "footer post-1.0"    v1.4.2 "major 2.0.0" "${T}refactor: new store (#12)${T}1"
check "docs bang post-1.0" v1.4.2 "major 2.0.0" "${T}docs!: protocol v3 (#12)${T}0"

# Labels win over the title.
check "skip feat"     v0.2.1 "none 0.2.1"  "release:skip${T}feat: half done (#12)${T}0"
check "skip breaking" v1.0.0 "none 1.0.0"  "release:skip${T}feat!: half done (#12)${T}1"
check "patch on docs" v0.2.1 "patch 0.2.2" "docs,release:patch${T}docs: fix install (#12)${T}0"
check "minor on fix"  v0.2.1 "minor 0.3.0" "core,release:minor${T}fix: big fix (#12)${T}0"
check "major pre-1.0" v0.9.3 "major 1.0.0" "release:major${T}chore: 1.0 (#12)${T}0"
check "other labels"  v0.2.1 "patch 0.2.2" "core,net${T}fix: x (#12)${T}0"
check "label prefix"  v0.2.1 "none 0.2.1"  "release:skipped-not-a-label${T}docs: x (#12)${T}0"

# Several commits: the largest bump wins; skipped ones add nothing.
check "max of many" v0.2.1 "minor 0.3.0" \
  "${T}fix: a (#10)${T}0" "${T}docs: b (#11)${T}0" "${T}feat: c (#12)${T}0" "${T}fix: d (#13)${T}0"
check "skip then fix" v0.2.1 "patch 0.2.2" \
  "release:skip${T}feat: hidden (#10)${T}0" "${T}fix: d (#13)${T}0"
check "only skipped" v0.2.1 "none 0.2.1" \
  "release:skip${T}feat: hidden (#10)${T}0" "${T}chore: tidy (#11)${T}0"

# Extra fields (PR number, author) are ignored.
check "extra fields" v0.2.1 "minor 0.3.0" "${T}feat: x (#12)${T}0${T}12${T}someone"
check "extra, breaking" v1.0.0 "major 2.0.0" "${T}fix: x (#12)${T}1${T}12${T}someone"

# Tags and limits.
check "tag without v" 0.2.1 "patch 0.2.2" "${T}fix: x${T}0"
check "patch carries" v0.2.98 "patch 0.2.99" "${T}fix: x${T}0"
n=$((n + 1))
if printf '%s\n' "${T}fix: x${T}0" | "$NV" v0.2.99 >/dev/null 2>&1; then
  echo "FAIL patch 100 must be refused"; fails=$((fails + 1))
fi
n=$((n + 1))
if "$NV" v0.2 </dev/null >/dev/null 2>&1; then
  echo "FAIL a bad tag must be refused"; fails=$((fails + 1))
fi

echo "$((n - fails))/$n passed"
[[ $fails -eq 0 ]]
