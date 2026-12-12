#!/usr/bin/env bash
# Downloads and unpacks SCOWL, the word lists gen-words.py reads.
#
#   scripts/gamecontent/fetch-scowl.sh RAWDIR
#
# RAWDIR must be empty or absent and outside the repo: the archive is
# untrusted data, so it is never committed. Leaves RAWDIR/scowl-<version>/
# with the distribution's final/ word lists, misc/ taboo lists and Copyright.
#
# SCOWL (Spell Checker Oriented Word Lists) by Kevin Atkinson,
# http://wordlist.aspell.net/. Release 2020.12.07 is the last SCOWL v1
# release: the project has since become the English Speller Database, whose
# own page says "an official release of the database itself will not be
# created until things stabilize", so v1 is the newest versioned tarball and
# the only one with the documented final/ layout. Licence: a BSD-style
# permission notice in the archive's Copyright file; gen-words.py copies the
# text that has to ship into out/words-ATTRIBUTION.txt.
set -euo pipefail

VERSION=2020.12.07
URL="https://downloads.sourceforge.net/wordlist/scowl-${VERSION}.tar.gz"
SHA256=5587667caa20c4891390c2d42dbb4d5c4c3f41bee77af1457ece3ba23fb859cc

RAWDIR="${1:?usage: fetch-scowl.sh RAWDIR}"
mkdir -p "$RAWDIR"
cd "$RAWDIR"
[ -e "scowl-${VERSION}" ] && { echo "$RAWDIR/scowl-${VERSION} exists; use an empty directory" >&2; exit 1; }

TAR="scowl-${VERSION}.tar.gz"
[ -f "$TAR" ] || curl -fsSL -o "$TAR" "$URL"

if command -v sha256sum >/dev/null 2>&1; then
  got="$(sha256sum "$TAR" | cut -d' ' -f1)"
else
  got="$(shasum -a 256 "$TAR" | cut -d' ' -f1)"
fi
[ "$got" = "$SHA256" ] || { echo "$TAR sha256 $got, expected $SHA256" >&2; exit 1; }

tar xzf "$TAR"
[ -d "scowl-${VERSION}/final" ] || { echo "no final/ in the archive; the layout changed" >&2; exit 1; }
echo "$RAWDIR/scowl-${VERSION}"
