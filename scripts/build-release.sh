#!/usr/bin/env bash
# Builds a signed, minified release APK end to end:
#   1. hop-core for Android (arm64-v8a + x86_64) + Kotlin bindings (build-android.sh)
#   2. ./gradlew :app:assembleRelease (R8, resource shrinking, release signing)
#   3. verifies the APKs (one per ABI, each with only its own core; signature)
#      and prints their paths: app-arm64-v8a-release.apk is the one for phones
#
# Signing reads a keystore.properties file kept OUTSIDE the repo:
#   HOP_KEYSTORE_PROPERTIES=/path/to/keystore.properties scripts/build-release.sh
# (default: /Users/nareshkarthigeyan/hop-setup/keystore.properties). If it is
# missing, the APK is built unsigned and this script says so.
#
# HOP_VERSION=X.Y.Z (set by the release workflow from the next tag) is built
# into the core and passed to Gradle as -Phop.versionName=X.Y.Z
# -Phop.versionCode=MAJOR*10000+MINOR*100+PATCH; without it the fallback in
# android/app/build.gradle.kts applies.
#
# Environment: ANDROID_HOME (or ANDROID_SDK_ROOT), ANDROID_NDK_HOME, JAVA_HOME (JDK 17),
# rustup targets aarch64-linux-android + x86_64-linux-android, cargo-ndk.
# On the maintainer's Mac: source ~/hop-setup/env.sh first.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [[ "${SKIP_CORE:-0}" != "1" ]]; then
  "$ROOT/scripts/build-android.sh"
fi

for abi in arm64-v8a x86_64; do
  [[ -f "$ROOT/android/app/src/main/jniLibs/$abi/libhop_core.so" ]] || {
    echo "missing libhop_core.so for $abi; run scripts/build-android.sh" >&2; exit 1; }
done

VERSION_ARGS=()
if [[ -n "${HOP_VERSION:-}" ]]; then
  [[ "$HOP_VERSION" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] || { echo "HOP_VERSION=$HOP_VERSION is not X.Y.Z" >&2; exit 1; }
  CODE=$(( BASH_REMATCH[1] * 10000 + BASH_REMATCH[2] * 100 + BASH_REMATCH[3] ))
  VERSION_ARGS=("-Phop.versionName=$HOP_VERSION" "-Phop.versionCode=$CODE")
  echo "==> version $HOP_VERSION (code $CODE)"
fi

echo "==> assembling release APK"
(cd "$ROOT/android" && ./gradlew --console=plain ${VERSION_ARGS[@]+"${VERSION_ARGS[@]}"} -Phop.split=true :app:assembleRelease)

OUT="$ROOT/android/app/build/outputs/apk/release"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
APKSIGNER="$(find "$SDK/build-tools" -mindepth 2 -maxdepth 2 -name apksigner 2>/dev/null | sort -V | tail -n1 || true)"

for abi in arm64-v8a x86_64; do
  shopt -s nullglob
  APKS=("$OUT"/app-"$abi"-release*.apk)
  shopt -u nullglob
  APK="${APKS[0]:-}"
  [[ -f "$APK" ]] || { echo "no $abi APK produced in $OUT" >&2; exit 1; }

  echo "==> verifying $APK"
  LIBS="$(unzip -Z1 "$APK" 'lib/*' | grep 'libhop_core.so$')"
  [[ "$LIBS" == "lib/$abi/libhop_core.so" ]] || { echo "$APK should hold only the $abi core, has: $LIBS" >&2; exit 1; }

  if [[ "$APK" == *unsigned* ]]; then
    echo "WARNING: unsigned APK (no keystore.properties at ${HOP_KEYSTORE_PROPERTIES:-default path})." >&2
  elif [[ -n "$APKSIGNER" ]]; then
    "$APKSIGNER" verify --print-certs "$APK" | grep -E "Signer #1 certificate (DN|SHA-256)" || true
  fi

  echo
  echo "APK:     $APK"
  echo "SHA-256: $(shasum -a 256 "$APK" | cut -d' ' -f1)"
  echo "Size:    $(du -h "$APK" | cut -f1)"
  echo
done
