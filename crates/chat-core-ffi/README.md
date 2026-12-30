# chat-core-ffi

UniFFI 0.33 shared business core for Simple Chat 2.0.0-r.

## Contract

- `crate-type = ["lib", "staticlib", "cdylib"]`; Swift consumes the static
  library through an XCFramework and generated Swift bindings. Android ships
  the `cdylib` as the single `libchat_core_ffi.so`; generated Kotlin bindings
  load `chat_core_ffi` via JNA (JNA's own `libjnidispatch.so` is bundled by
  the JNA AAR).
- Only coarse, synchronous business APIs are exported. UI, navigation, state
  machines, permissions, lifecycle, networking, filesystem and platform SDKs
  stay in the Kotlin/Swift adapters.
- The API covers the shared business core: model-listing parsing, settings
  planning, routing/agent-session rules, the runtime state machines, speech /
  PCM rules, archive / image / favorite helpers, share export and the
  context-compaction / WebDAV rules. Callers switch threads on mobile.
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
- **Storage / network / UI**: filesystem snapshots, HTTP, Compose/SwiftUI and
  platform SDKs stay in the Kotlin/Swift adapters and must not be added here.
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

The `chat-core-ffi` release build emits `chat_core_ffi.lib` (staticlib), an
rlib and `chat_core_ffi.dll` (cdylib); `scripts/gen-bindings.sh` runs
`uniffi-bindgen` against the staticlib in library mode. Android cross-builds
the same crate's cdylib to `libchat_core_ffi.so` for `arm64-v8a` and `x86_64`.
