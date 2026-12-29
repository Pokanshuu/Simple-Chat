#!/usr/bin/env bash
# Build the iOS static-library XCFramework (arm64 device + arm64 simulator).
#
# macOS only. Prerequisites:
#   rustup target add aarch64-apple-ios aarch64-apple-ios-sim
#   Xcode command-line tools (xcodebuild)
#
# Output:
#   build/ios/ChatCoreFFI.xcframework  - Rust static library + C header/modulemap
#   build/ios/swift/ChatCoreFFI.swift  - generated Swift wrapper to add to the app
#   bindings/swift/                    - canonical generated Swift files
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [[ "$(uname -s)" != "Darwin" ]]; then
  echo "build-ios-xcframework.sh requires macOS + Xcode (current host: $(uname -s))" >&2
  exit 1
fi

for tool in cargo rustup xcodebuild bash; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "missing required tool: $tool" >&2
    exit 1
  fi
done

DEVICE_TARGET="aarch64-apple-ios"
SIM_TARGET="aarch64-apple-ios-sim"
INSTALLED_TARGETS="$(rustup target list --installed)"
for target in "$DEVICE_TARGET" "$SIM_TARGET"; do
  if ! grep -qx "$target" <<<"$INSTALLED_TARGETS"; then
    echo "missing Rust target $target; run: rustup target add $target" >&2
    exit 1
  fi
done

# Keep the Swift API in sync before packaging the static library.
bash scripts/gen-bindings.sh

cargo build --locked --release -p chat-core-ffi --target "$DEVICE_TARGET"
cargo build --locked --release -p chat-core-ffi --target "$SIM_TARGET"

DEVICE_LIB="target/$DEVICE_TARGET/release/libchat_core_ffi.a"
SIM_LIB="target/$SIM_TARGET/release/libchat_core_ffi.a"
for lib in "$DEVICE_LIB" "$SIM_LIB"; do
  if [[ ! -f "$lib" ]]; then
    echo "missing static library: $lib" >&2
    exit 1
  fi
done

OUT_ROOT="build/ios"
rm -rf "$OUT_ROOT"
mkdir -p "$OUT_ROOT/headers/ios-arm64" "$OUT_ROOT/headers/ios-arm64-simulator" "$OUT_ROOT/swift"

# UniFFI generates a `framework module` map for XCFramework slices; the normal
# app-target bindings already use the non-framework modulemap generated above.
cargo run --quiet --locked -p uniffi-bindgen --bin uniffi-bindgen-swift -- \
  --headers --modulemap --xcframework \
  --module-name ChatCoreFFIFFI --modulemap-filename module.modulemap \
  "$DEVICE_LIB" "$OUT_ROOT/headers/ios-arm64"
cargo run --quiet --locked -p uniffi-bindgen --bin uniffi-bindgen-swift -- \
  --headers --modulemap --xcframework \
  --module-name ChatCoreFFIFFI --modulemap-filename module.modulemap \
  "$SIM_LIB" "$OUT_ROOT/headers/ios-arm64-simulator"

cp bindings/swift/ChatCoreFFI.swift "$OUT_ROOT/swift/ChatCoreFFI.swift"

xcodebuild -create-xcframework \
  -library "$DEVICE_LIB" -headers "$OUT_ROOT/headers/ios-arm64" \
  -library "$SIM_LIB" -headers "$OUT_ROOT/headers/ios-arm64-simulator" \
  -output "$OUT_ROOT/ChatCoreFFI.xcframework"

echo "XCFramework: $ROOT/$OUT_ROOT/ChatCoreFFI.xcframework"
echo "Swift wrapper: $ROOT/$OUT_ROOT/swift/ChatCoreFFI.swift"
echo "Add both to the Xcode target; do not embed the static XCFramework."
