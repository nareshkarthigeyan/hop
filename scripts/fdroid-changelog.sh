#!/usr/bin/env bash
# Writes the F-Droid "What's new" text for a release into fastlane metadata.
#
#   scripts/fdroid-changelog.sh X.Y.Z notes.txt
#
# F-Droid builds one APK per ABI with version code 10 * code + digit
# (arm64-v8a 1, x86_64 2; code = MAJOR*10000 + MINOR*100 + PATCH, see
# fdroid/social.hop.yml), and shows changelogs/<that code>.txt, so the text is
# written once per ABI. F-Droid reads it from the tagged commit, so add it in a
# pull request merged before (or as) the release; versions without one show
# changelogs/default.txt. At most 500 characters.
set -euo pipefail

[[ $# -eq 2 ]] || { echo "usage: $0 X.Y.Z notes.txt" >&2; exit 2; }
version="$1" notes="$2"
[[ "$version" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] || { echo "version '$version' is not X.Y.Z" >&2; exit 1; }
code=$(( BASH_REMATCH[1] * 10000 + BASH_REMATCH[2] * 100 + BASH_REMATCH[3] ))
len="$(wc -m < "$notes" | tr -d ' ')"
(( len <= 500 )) || { echo "$notes has $len characters; F-Droid allows 500" >&2; exit 1; }

dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/fastlane/metadata/android/en-US/changelogs"
mkdir -p "$dir"
for digit in 1 2; do
  cp "$notes" "$dir/$(( code * 10 + digit )).txt"
  echo "$dir/$(( code * 10 + digit )).txt"
done
