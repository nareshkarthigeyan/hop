#!/usr/bin/env bash
# Builds the Google Play app bundle (docs/PLAY_STORE.md):
#   1. hop-core for Android (arm64-v8a + x86_64) + Kotlin bindings (build-android.sh)
#   2. ./gradlew :app:bundlePlayRelease: a release build without the in-app updater,
#      its install permission or its receiver (Play installs the updates)
#   3. checks the bundle: both cores, 16 KB-aligned native libraries, no
#      REQUEST_INSTALL_PACKAGES, and the signature; prints the path and SHA-256
#
# Signing uses the same keystore.properties as scripts/build-release.sh, kept
# OUTSIDE the repo (default: /Users/nareshkarthigeyan/hop-setup/keystore.properties):
#   HOP_KEYSTORE_PROPERTIES=/path/to/keystore.properties scripts/build-play.sh
# Without it the bundle is built unsigned and this script says so. Play Console
# only accepts a bundle signed with the upload key registered there.
#
# HOP_VERSION=X.Y.Z sets the version as in build-release.sh. SKIP_CORE=1 reuses
# the core already in android/app/src/main/jniLibs. Uploading is done by hand.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [[ "${SKIP_CORE:-0}" != "1" ]]; then
  "$ROOT/scripts/build-android.sh"
fi

VERSION_ARGS=()
if [[ -n "${HOP_VERSION:-}" ]]; then
  [[ "$HOP_VERSION" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] || { echo "HOP_VERSION=$HOP_VERSION is not X.Y.Z" >&2; exit 1; }
  CODE=$(( BASH_REMATCH[1] * 10000 + BASH_REMATCH[2] * 100 + BASH_REMATCH[3] ))
  VERSION_ARGS=("-Phop.versionName=$HOP_VERSION" "-Phop.versionCode=$CODE")
  echo "==> version $HOP_VERSION (code $CODE)"
fi

echo "==> building the Play bundle"
(cd "$ROOT/android" && ./gradlew --console=plain ${VERSION_ARGS[@]+"${VERSION_ARGS[@]}"} :app:bundlePlayRelease)

AAB="$ROOT/android/app/build/outputs/bundle/playRelease/app-playRelease.aab"
[[ -f "$AAB" ]] || { echo "no bundle at $AAB" >&2; exit 1; }

echo "==> checking $AAB"
ENTRIES="$(unzip -Z1 "$AAB")"
for abi in arm64-v8a x86_64; do
  grep -qx "base/lib/$abi/libhop_core.so" <<< "$ENTRIES" || { echo "the bundle has no $abi core" >&2; exit 1; }
done

# 16 KB page sizes: every LOAD segment of every native library aligned to >= 0x4000.
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
READELF="$(find "${ANDROID_NDK_HOME:-$SDK/ndk}" -name llvm-readelf 2>/dev/null | sort | tail -n1 || true)"
if [[ -n "$READELF" ]]; then
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  unzip -q "$AAB" 'base/lib/*' -d "$tmp"
  for so in "$tmp"/base/lib/*/*.so; do
    while read -r align; do
      (( align >= 0x4000 )) || { echo "$(basename "$so") ($(basename "$(dirname "$so")")) is not 16 KB aligned ($align)" >&2; exit 1; }
    done < <("$READELF" -lW "$so" | awk '/LOAD/ { print $NF }')
  done
  echo "    native libraries: 16 KB aligned"
else
  echo "WARNING: llvm-readelf not found (set ANDROID_NDK_HOME); 16 KB alignment not checked." >&2
fi

MANIFEST="$ROOT/android/app/build/intermediates/merged_manifests/playRelease/processPlayReleaseManifest/AndroidManifest.xml"
if [[ -f "$MANIFEST" ]]; then
  if grep -qE 'REQUEST_INSTALL_PACKAGES|QUERY_ALL_PACKAGES' "$MANIFEST"; then
    echo "the Play manifest asks for REQUEST_INSTALL_PACKAGES or QUERY_ALL_PACKAGES" >&2; exit 1
  fi
  echo "    manifest: no install or package-query permissions"
  grep -o 'targetSdkVersion="[0-9]*"' "$MANIFEST" | sed 's/^/    /'
fi

SIG="$(jarsigner -verify -verbose -certs "$AAB" 2>/dev/null || true)"
if grep -q "jar verified" <<< "$SIG" && grep -q "CN=" <<< "$SIG"; then
  echo "    signed:"
  keytool -printcert -jarfile "$AAB" | grep -E "Owner:|SHA256:" | sed 's/^/      /' || true
else
  echo "WARNING: unsigned bundle (no keystore.properties at ${HOP_KEYSTORE_PROPERTIES:-default path}). Play Console won't accept it." >&2
fi

echo
echo "AAB:     $AAB"
echo "SHA-256: $(shasum -a 256 "$AAB" | cut -d' ' -f1)"
echo "Size:    $(du -h "$AAB" | cut -f1)"
