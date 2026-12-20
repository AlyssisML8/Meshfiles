#!/usr/bin/env bash
# Builds libmeshfiles_core.so for Android and regenerates the UniFFI Kotlin bindings.
#
# Prerequisites (one time):
#   1. Rust via https://rustup.rs
#   2. cargo install cargo-ndk
#   3. Android NDK (Android Studio > SDK Manager > SDK Tools > "NDK (Side by side)")
#      and ANDROID_NDK_HOME (or ANDROID_SDK_ROOT) set.
#
# Usage:  scripts/build-rust-android.sh [--all-abis]
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$ROOT_DIR/rust-core"
JNI_OUT="$ROOT_DIR/app/src/main/jniLibs"
BINDINGS_OUT="$ROOT_DIR/app/src/main/java"
MIN_API=24   # must match minSdk in app/build.gradle.kts

command -v cargo >/dev/null 2>&1 || { echo "ERROR: cargo not found. Install Rust via https://rustup.rs" >&2; exit 1; }
command -v cargo-ndk >/dev/null 2>&1 || { echo "ERROR: cargo-ndk not found. Run: cargo install cargo-ndk" >&2; exit 1; }
command -v rustup >/dev/null 2>&1 || { echo "ERROR: rustup not found (needed to add Android targets)." >&2; exit 1; }

if [[ -z "${ANDROID_NDK_HOME:-}" && -n "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}" ]]; then
  SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME}}"
  LATEST_NDK="$(ls -1d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)"
  [[ -n "$LATEST_NDK" ]] && export ANDROID_NDK_HOME="$LATEST_NDK"
fi
[[ -n "${ANDROID_NDK_HOME:-}" ]] || { echo "ERROR: ANDROID_NDK_HOME is not set and no NDK found under the SDK." >&2; exit 1; }
echo "Using NDK: $ANDROID_NDK_HOME"

# arm64-v8a covers practically every phone from the last ~8 years.
ABIS=("arm64-v8a")
if [[ "${1:-}" == "--all-abis" ]]; then
  ABIS=("arm64-v8a" "armeabi-v7a" "x86_64")
fi

NDK_ARGS=()
for abi in "${ABIS[@]}"; do
  NDK_ARGS+=("-t" "$abi")
  case "$abi" in
    arm64-v8a)   rustup target add aarch64-linux-android >/dev/null ;;
    armeabi-v7a) rustup target add armv7-linux-androideabi >/dev/null ;;
    x86_64)      rustup target add x86_64-linux-android >/dev/null ;;
  esac
done

mkdir -p "$JNI_OUT"
echo "Building meshfiles-core for: ${ABIS[*]}"
( cd "$RUST_DIR" && cargo ndk "${NDK_ARGS[@]}" --platform "$MIN_API" -o "$JNI_OUT" build --release -p meshfiles-core )

# Generate Kotlin bindings from the freshly built (unstripped) library using the
# workspace's own uniffi-bindgen so the version always matches the Rust crate.
PRIMARY_SO="$JNI_OUT/${ABIS[0]}/libmeshfiles_core.so"
( cd "$RUST_DIR" && cargo run --release -q -p uniffi-bindgen -- \
    generate --library "$PRIMARY_SO" --language kotlin --no-format --out-dir "$BINDINGS_OUT" )

echo "Done."
echo "  Native libs : $JNI_OUT"
echo "  Kotlin glue : $BINDINGS_OUT/uniffi/meshfiles_core/meshfiles_core.kt"
