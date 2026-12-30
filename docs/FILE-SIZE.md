# 文件行数台账（>500 行）

- 更新：2026-12-30 最终清理（删除旧 crate/旧工具/旧文档后）。
- 口径：`app/src/main/java` 的 `.kt`；per-file 行数 `(Get-Content).Count`，全局行数 `Measure-Object -Line`（非空行）。UniFFI 生成绑定不计入手写 500 行门槛。
- 实测：Kotlin main **473 文件 / 92,156 行（非空）**；**5 个文件 >500 行（其中 1 个 >1000 行）**。

| 行数 | 文件 |
| ---: | --- |
| 2237 | `app/src/main/java/com/simplechat/app/ui/chat/ChatScreen.kt` |
| 752 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt` |
| 628 | `app/src/main/java/com/simplechat/app/ui/RootScreen.kt` |
| 564 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsStreamAttempt.kt` |
| 546 | `app/src/main/java/com/simplechat/app/ui/chat/InputBar.kt` |

- `ChatScreen.kt` 是唯一 >1000 行文件；后续可选择继续提取大 composable（不阻塞收尾/iOS）。其余已拆分文件均 ≤500。
- `chat-ui`、`android-bridge`、`NativeCore` 已删除；不再有对应行数项。

## 生成绑定（UniFFI，不计入门槛）

| 文件 | 行数 |
| --- | ---: |
| `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` | 11,769 |
| `bindings/swift/ChatCoreFFI.swift` | 8,711 |
| `bindings/swift/ChatCoreFFIFFI.h` | 2,719 |

## Rust 侧（参考，不设 500 行硬门槛）

`crates/` 共 **127 个 `.rs` 文件 / 35,249 行（非空）**：

| crate | `.rs` 文件 | 非空行 | 测试（`cargo test --offline`） |
| --- | ---: | ---: | ---: |
| `chat-core` | 5 | 4,286 | 92 |
| `chat-runtime` | 110 | 24,924 | 340 |
| `chat-core-ffi` | 10 | 6,033 | 68（60 单测 + 8 集成） |
| `uniffi-bindgen` | 2 | 6 | 0 |
| **合计** | **127** | **35,249** | **500** |

- 已删除未接入的旧 crate：`chat-net`、`chat-storage`、`chat-markdown`（所需纯规则已复制进 `chat-runtime`）。根 workspace 同时移除未使用的 `anyhow`/`tokio`/`reqwest`/`futures-util`/`jni` 依赖，`Cargo.lock` 删除 852 行。
- 架构与边界见 [ARCHITECTURE.md](ARCHITECTURE.md)；iOS 开发见 [IOS.md](IOS.md)。
