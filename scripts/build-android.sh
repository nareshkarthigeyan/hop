#!/usr/bin/env bash
# Builds hop-core for Android (arm64-v8a, x86_64) into android/app/src/main/jniLibs
# and generates Kotlin bindings (package uniffi.hop) into android/shared/src/commonMain/kotlin
# (shared by the Android and desktop apps, docs/DESKTOP.md).
# HOP_ABIS="arm64-v8a" builds only the ABIs listed (F-Droid builds one per APK).
#
# Requirements: rustup targets aarch64-linux-android + x86_64-linux-android,
# cargo-ndk, and ANDROID_NDK_HOME (or ANDROID_NDK_ROOT) pointing at an NDK.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# Override with ANDROID_APP_MAIN=/path/to/app/src/main.
APP="${ANDROID_APP_MAIN:-$ROOT/android/app/src/main}"
JNI="$APP/jniLibs"
# Override with HOP_BINDINGS_DIR=/path/to/kotlin.
JAVA="${HOP_BINDINGS_DIR:-$ROOT/android/shared/src/commonMain/kotlin}"
PROFILE="${PROFILE:-release}"
read -r -a ABIS <<<"${HOP_ABIS:-arm64-v8a x86_64}"
TARGETS=()
for abi in "${ABIS[@]}"; do
  case "$abi" in
    arm64-v8a|x86_64) TARGETS+=(-t "$abi") ;;
    *) echo "unsupported ABI '$abi' in HOP_ABIS (arm64-v8a, x86_64)" >&2; exit 1 ;;
  esac
done

if [[ -z "${ANDROID_NDK_HOME:-}" && -n "${ANDROID_NDK_ROOT:-}" ]]; then
  export ANDROID_NDK_HOME="$ANDROID_NDK_ROOT"
fi
: "${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to your Android NDK}"
command -v cargo-ndk >/dev/null || { echo "cargo-ndk not found: cargo install cargo-ndk" >&2; exit 1; }

mkdir -p "$JNI" "$JAVA"

echo "==> building hop-core for Android ($PROFILE)"
if [[ "$PROFILE" == "release" ]]; then
  cargo ndk "${TARGETS[@]}" -o "$JNI" build --release -p hop-core
else
  cargo ndk "${TARGETS[@]}" -o "$JNI" build -p hop-core
fi

# iroh declares a cdylib crate type, so cargo-ndk also copies libiroh*.so;
# the app only loads libhop_core.so (everything is linked into it).
find "$JNI" -name '*.so' ! -name 'libhop_core.so' -delete

# Bindings are generated from a host build of the same crate (metadata is
# target-independent), so this works on any host.
echo "==> generating Kotlin bindings"
cargo build -p hop-core
TARGET_DIR="${CARGO_TARGET_DIR:-$ROOT/target}"
case "$(uname -s)" in
  Darwin) HOSTLIB="$TARGET_DIR/debug/libhop_core.dylib" ;;
  *)      HOSTLIB="$TARGET_DIR/debug/libhop_core.so" ;;
esac
cargo run -q --bin uniffi-bindgen -- generate \
  --library "$HOSTLIB" --language kotlin --out-dir "$JAVA" --no-format

echo "==> done"
ls -la "$JNI"/*/libhop_core.so
find "$JAVA/uniffi" -name '*.kt'
