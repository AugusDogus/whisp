#!/usr/bin/env bash
# Builds whisp-core for iOS (device + simulator), generates the Swift bindings,
# and lays out the local Swift package at packages/whisp-core/apple:
#   apple/WhispCoreFFI.xcframework        static libraries + C header/module map
#   apple/Sources/WhispCore/WhispCore.swift generated Swift API
# Both are build outputs (gitignored). apps/ios depends on apple/ by path.
set -euo pipefail

crate="$(cd "$(dirname "$0")/.." && pwd)"
apple="$crate/apple"
work="$crate/build/apple"
# Never change the global xcode-select; pick the Xcode that has the iOS 26 SDK.
export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode-26.3.0.app/Contents/Developer}"
export IPHONEOS_DEPLOYMENT_TARGET="${IPHONEOS_DEPLOYMENT_TARGET:-26.0}"
device_target=aarch64-apple-ios
simulator_targets=(aarch64-apple-ios-sim x86_64-apple-ios)

if [[ ! -d "$DEVELOPER_DIR" ]]; then
  echo "error: DEVELOPER_DIR=$DEVELOPER_DIR does not exist. Install Xcode 26.3 or set DEVELOPER_DIR to an Xcode with the iOS 26 SDK." >&2
  exit 1
fi

cd "$crate"
for target in "$device_target" "${simulator_targets[@]}"; do
  echo "==> cargo build --release --target $target"
  cargo build --locked --release --lib --target "$target"
done

echo "==> Generating Swift bindings"
rm -rf "$work"
mkdir -p "$work/swift" "$work/headers/WhispCoreFFI" "$work/ios-simulator"
cargo run --locked --features bindgen --bin uniffi-bindgen -- generate \
  --library "target/$device_target/release/libwhisp_core.dylib" \
  --crate whisp_core \
  --language swift \
  --out-dir "$work/swift" \
  --no-format

# The header lives in a module-named subdirectory so it cannot collide with
# another XCFramework's module.modulemap in the app's header search paths.
cp "$work/swift/WhispCoreFFI.h" "$work/headers/WhispCoreFFI/WhispCoreFFI.h"
cat >"$work/headers/WhispCoreFFI/module.modulemap" <<'MODULEMAP'
module WhispCoreFFI {
    header "WhispCoreFFI.h"
    export *
}
MODULEMAP

echo "==> Creating WhispCoreFFI.xcframework"
simulator_libraries=()
for target in "${simulator_targets[@]}"; do
  simulator_libraries+=("target/$target/release/libwhisp_core.a")
done
xcrun lipo -create "${simulator_libraries[@]}" -output "$work/ios-simulator/libwhisp_core.a"
rm -rf "$apple/WhispCoreFFI.xcframework"
xcrun xcodebuild -create-xcframework \
  -library "target/$device_target/release/libwhisp_core.a" -headers "$work/headers" \
  -library "$work/ios-simulator/libwhisp_core.a" -headers "$work/headers" \
  -output "$apple/WhispCoreFFI.xcframework"

mkdir -p "$apple/Sources/WhispCore"
cp "$work/swift/WhispCore.swift" "$apple/Sources/WhispCore/WhispCore.swift"
echo "==> Swift package ready at $apple (product WhispCore)"
