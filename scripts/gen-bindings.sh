#!/usr/bin/env bash
# Regenerate the checked-in UniFFI Kotlin and Swift bindings from the pure core.
#
# Usage:
#   bash scripts/gen-bindings.sh          # rewrite bindings/
#   bash scripts/gen-bindings.sh --check  # fail if checked-in bindings drift
#
# Requirements: bash, cargo, rustup toolchain from rust-toolchain.toml, Python 3.
# Run from any directory; the script changes to the repository root itself.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

MODE="${1:-write}"
if [[ "$MODE" != "write" && "$MODE" != "--check" ]]; then
  echo "usage: $0 [--check]" >&2
  exit 2
fi

PYTHON_BIN="${PYTHON_BIN:-}"
if [[ -z "$PYTHON_BIN" ]]; then
  if command -v python3 >/dev/null 2>&1; then
    PYTHON_BIN="python3"
  elif command -v python >/dev/null 2>&1; then
    PYTHON_BIN="python"
  else
    echo "python3/python is required to normalize generated bindings" >&2
    exit 1
  fi
fi

cargo build --locked --release -p chat-core-ffi

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    STATICLIB="${CHAT_CORE_FFI_STATICLIB:-target/release/chat_core_ffi.lib}"
    ;;
  *)
    STATICLIB="${CHAT_CORE_FFI_STATICLIB:-target/release/libchat_core_ffi.a}"
    ;;
esac
if [[ ! -f "$STATICLIB" ]]; then
  echo "static library not found: $STATICLIB" >&2
  exit 1
fi

if [[ "$MODE" == "--check" ]]; then
  OUT_ROOT="artifacts/uniffi-bindings-check-$$"
  cleanup() {
    rm -rf "$OUT_ROOT"
  }
  trap cleanup EXIT
else
  OUT_ROOT="bindings"
fi

rm -rf "$OUT_ROOT/kotlin" "$OUT_ROOT/swift"
mkdir -p "$OUT_ROOT/kotlin" "$OUT_ROOT/swift"

cargo run --quiet --locked -p uniffi-bindgen -- \
  generate --library "$STATICLIB" --language kotlin \
  --out-dir "$OUT_ROOT/kotlin" --no-format
cargo run --quiet --locked -p uniffi-bindgen -- \
  generate --library "$STATICLIB" --language swift \
  --out-dir "$OUT_ROOT/swift" --no-format

"$PYTHON_BIN" scripts/clean_generated_bindings.py "$OUT_ROOT/kotlin" "$OUT_ROOT/swift"

if [[ "$MODE" == "--check" ]]; then
  if ! diff -ru bindings/kotlin "$OUT_ROOT/kotlin" || ! diff -ru bindings/swift "$OUT_ROOT/swift"; then
    echo "Bindings differ from generated output. Run: bash scripts/gen-bindings.sh" >&2
    exit 1
  fi
  echo "BINDINGS_UP_TO_DATE"
else
  echo "Bindings regenerated in bindings/kotlin and bindings/swift"
fi
