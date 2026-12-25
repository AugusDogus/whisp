#!/usr/bin/env bash
# Builds whisp-core for Android (arm64-v8a, x86_64, armeabi-v7a), generates the
# Kotlin bindings, and fills the Gradle library module at packages/whisp-core/android:
#   android/src/main/jniLibs/<abi>/libwhisp_core.so
#   android/src/main/kotlin/whisp/chat/core/whisp_core.kt
# Both are build outputs (gitignored). apps/android includes android/ as :whisp-core.
# WHISP_CORE_TARGETS (comma-separated Rust targets) builds only those ABIs, for CI
# jobs that never load the others. The bindings are read from the first one.
set -euo pipefail

crate="$(cd "$(dirname "$0")/.." && pwd)"
module="$crate/android"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.1.12297006}"
min_sdk=29
IFS=, read -ra rust_targets <<<"${WHISP_CORE_TARGETS:-aarch64-linux-android,x86_64-linux-android,armv7-linux-androideabi}"

if [[ ! -d "$ANDROID_NDK_HOME" ]]; then
  echo "error: Android NDK not found at $ANDROID_NDK_HOME. Install NDK 27.1.12297006 or set ANDROID_NDK_HOME." >&2
  exit 1
fi
if ! cargo ndk --version >/dev/null 2>&1; then
  echo "error: cargo-ndk is missing. Install it with: cargo install cargo-ndk --version 4.1.2 --locked" >&2
  exit 1
fi

cd "$crate"
targets=()
for target in "${rust_targets[@]}"; do targets+=(-t "$target"); done
rm -rf "$module/src/main/jniLibs"
echo "==> cargo ndk build --release (${rust_targets[*]})"
# Keep a matching build ID in the stripped library and its crash symbols.
RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,--build-id=sha1" \
cargo ndk --platform "$min_sdk" "${targets[@]}" -o "$module/src/main/jniLibs" \
  build --locked --release --lib
# cargo-ndk copies every .so in the target dir, including the whisp_mls
# dependency's own cdylib. The app loads only libwhisp_core.so.
find "$module/src/main/jniLibs" -name '*.so' ! -name libwhisp_core.so -delete

echo "==> Generating Kotlin bindings"
rm -rf "$module/src/main/kotlin"
cargo run --locked --features bindgen --bin uniffi-bindgen -- generate \
  --library "target/${rust_targets[0]}/release/libwhisp_core.so" \
  --crate whisp_core \
  --language kotlin \
  --out-dir "$module/src/main/kotlin" \
  --no-format
echo "==> Gradle module ready at $module (namespace whisp.chat.core)"
