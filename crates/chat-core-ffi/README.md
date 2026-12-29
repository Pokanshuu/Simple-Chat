# chat-core-ffi

UniFFI 0.33 shared business core for Simple Chat 2.0.0-r.

## Contract

- `crate-type = ["lib", "staticlib"]`; Swift consumes the static library through
  an XCFramework and generated Swift bindings. Android keeps `android-bridge`
  as the single `cdylib`/`.so` and exposes the UniFFI symbols from the same
  artifact; generated Kotlin bindings load it via JNA.
- Only coarse, synchronous business APIs are exported. UI, navigation, state
  machines, permissions, lifecycle, networking, filesystem and platform SDKs
  stay in the Kotlin/Swift adapters.
- The current API is `parse_model_listing(raw) -> Result<ModelCatalog, CatalogError>`.
  It parses `data`, `models` arrays or a gateway `models` map into ordered IDs,
  context windows and advertised metadata. Callers switch threads on mobile.
- Error variants are language-level types (`CatalogError.InvalidListing`,
  `CatalogError.MissingCollection` in Kotlin; `CatalogError.InvalidListing`,
  `CatalogError.MissingCollection` in Swift). UI copy/localization belongs to
  the adapter.

## Platform differences

- **Time / IO / randomness**: this slice uses none. `scripts/check_core_boundaries.py`
  fails if pure core sources reference `SystemTime`, `std::time`, `std::fs`,
  `std::env`, network, threads or RNG. Any future API that needs those inputs
  must accept them as parameters (or an injected port); the platform adapter
  owns the clock, filesystem, network and secure randomness.
- **Storage / network crates**: `chat-storage` and `chat-net` are not
  dependencies of this crate and must not be added here.
- **Legacy Kotlin semantics**: the parser lowercases effort levels with Unicode
  semantics and preserves provider map ordering via an ordered JSON tree. This
  slice does not use regex or UTF-16 length cuts. Any future rule that depends on
  Kotlin `compareTo`/UTF-16 slicing or Java regex boundaries must be documented
  and covered by a contract test at the adapter boundary rather than silently
  approximated.

## Build and checks

```sh
cargo test -p chat-core-ffi --offline
cargo build -p chat-core-ffi --release --offline
python scripts/check_core_boundaries.py
```

The `chat-core-ffi` release build emits `chat_core_ffi.lib` (staticlib) and an
rlib; `scripts/gen-bindings.sh` runs `uniffi-bindgen` against the staticlib in
library mode.
