#!/usr/bin/env bash
# Builds hop-pub and the hop CLI for every supported OS and packages them as
# release archives, then writes SHA256SUMS over everything in OUTDIR.
#
#   scripts/build-pub-all.sh VERSION OUTDIR [TARGET...]
#
# TARGET is any of: linux-x86_64 linux-arm64 linux-armv7 macos-arm64
# macos-x86_64 windows-x86_64 (default: all of them).
#
# Output, per target:
#   hop-pub-VERSION-<os>-<arch>.tar.gz   (Linux, macOS)
#   hop-pub-VERSION-windows-x86_64.zip   (Windows)
# each holding a folder hop-pub-VERSION-<os>-<arch>/ with the two binaries,
# the OS's service helper, the installer and README.md.
#
# Needs: rustup, zig + cargo-zigbuild (Linux and Windows targets), and a Mac
# with Xcode command line tools for the macOS targets. On the maintainer's
# Mac: source ~/hop-setup/env.sh first.
set -euo pipefail

VERSION="${1:?usage: build-pub-all.sh VERSION OUTDIR [TARGET...]}"
OUTDIR="${2:?usage: build-pub-all.sh VERSION OUTDIR [TARGET...]}"
shift 2
VERSION="${VERSION#v}"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
mkdir -p "$OUTDIR"
OUTDIR="$(cd "$OUTDIR" && pwd)"

# The binaries report this version (hop_core::VERSION reads HOP_VERSION at
# build time) unless HOP_VERSION is already set.
if [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  export HOP_VERSION="${HOP_VERSION:-$VERSION}"
fi

ALL=(linux-x86_64 linux-arm64 linux-armv7 macos-arm64 macos-x86_64 windows-x86_64)
TARGETS=("$@")
[[ ${#TARGETS[@]} -gt 0 ]] || TARGETS=("${ALL[@]}")

triple() {
  case "$1" in
    linux-x86_64)   echo x86_64-unknown-linux-musl ;;
    linux-arm64)    echo aarch64-unknown-linux-musl ;;
    linux-armv7)    echo armv7-unknown-linux-musleabihf ;;
    macos-arm64)    echo aarch64-apple-darwin ;;
    macos-x86_64)   echo x86_64-apple-darwin ;;
    windows-x86_64) echo x86_64-pc-windows-gnu ;;
    *) echo "unknown target: $1" >&2; return 1 ;;
  esac
}

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT

build_one() {
  local name="$1" triple exe="" builder
  triple="$(triple "$name")"
  rustup target add "$triple" >/dev/null 2>&1 || true
  case "$name" in
    macos-*)
      if [[ "$(uname -s)" == Darwin ]]; then builder=(cargo build); else builder=(cargo zigbuild); fi ;;
    *) builder=(cargo zigbuild) ;;
  esac
  [[ "$name" == windows-* ]] && exe=".exe"

  echo "==> $name ($triple)"
  "${builder[@]}" --release --locked -p hop-pub -p hop-cli --target "$triple"

  local pkg="hop-pub-$VERSION-$name"
  local dir="$STAGE/$pkg"
  rm -rf "$dir"; mkdir -p "$dir"
  cp "target/$triple/release/hop-pub$exe" "target/$triple/release/hop$exe" "$dir/"
  cp docs/RUN_A_PUB.md "$dir/README.md"
  case "$name" in
    linux-*)
      cp scripts/install-pub.sh deploy/hop-pub.service "$dir/"
      chmod 0755 "$dir/install-pub.sh" "$dir/hop-pub" "$dir/hop" ;;
    macos-*)
      cp scripts/install-pub.sh deploy/social.hop.pub.plist "$dir/"
      chmod 0755 "$dir/install-pub.sh" "$dir/hop-pub" "$dir/hop" ;;
    windows-*)
      cp scripts/install-pub.ps1 "$dir/"
      # Windows users read README.md in Notepad: give it CRLF line endings.
      sed 's/$/\r/' docs/RUN_A_PUB.md > "$dir/README.md" ;;
  esac

  if [[ "$name" == windows-* ]]; then
    rm -f "$OUTDIR/$pkg.zip"
    (cd "$STAGE" && zip -qr -X "$OUTDIR/$pkg.zip" "$pkg")
    echo "    $OUTDIR/$pkg.zip"
  else
    # Deterministic-ish tarball: no macOS extended attributes, numeric owner.
    COPYFILE_DISABLE=1 tar -C "$STAGE" -czf "$OUTDIR/$pkg.tar.gz" "$pkg"
    echo "    $OUTDIR/$pkg.tar.gz"
  fi
}

for t in "${TARGETS[@]}"; do build_one "$t"; done

"$ROOT/scripts/make-sums.sh" "$OUTDIR"
echo
ls -l "$OUTDIR"
