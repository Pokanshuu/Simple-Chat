# 文件行数台账（>500 行）

- 更新：2026-12-31（P1 共享规则迁移 + 搬运后重测）。
- 口径：`app/src/main/java` 的 `.kt`；per-file 行数 = 文件总行数，全局行数 = 非空行。UniFFI 生成绑定不计入手写 500 行门槛。
- 实测：Kotlin main **483 文件 / 96,123 行（非空）**；**10 个文件 >500 行（其中 2 个 >1000 行）**。

| 行数 | 文件 |
| ---: | --- |
| 2314 | `app/src/main/java/com/simplechat/app/ui/chat/ChatScreen.kt` |
| 1143 | `app/src/main/java/com/simplechat/app/ui/chat/RevealScaffold.kt` |
| 876 | `app/src/main/java/com/simplechat/app/ui/RootScreen.kt` |
| 787 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt` |
| 623 | `app/src/main/java/com/simplechat/app/ui/chat/InputBar.kt` |
| 594 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts1.kt` |
| 577 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsStreamAttempt.kt` |
| 576 | `app/src/main/java/com/simplechat/app/ui/history/HistoryDrawer.kt` |
| 572 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts8.kt` |
| 570 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsRequest.kt` |

- `ChatScreen.kt`、`RevealScaffold.kt` 两个 >1000 行文件；`RevealScaffold.kt` 因平板大纲覆盖层、缩放/阻尼/回弹等手势改造超过 1000 行。
- 本轮新增/变化：`HistoryDrawer.kt`、`ChatViewModelPartsRequest.kt` 进入 >500 行；`ChatViewModelPartsStreamAttempt.kt` 因 P1-2 错误/预算委托缩到 577 行；`SettingsScreenParts8.kt` 由 572 行维持；后续可选择继续拆分（不阻塞功能/iOS）。
- `chat-ui`、`android-bridge`、`NativeCore` 已删除；不再有对应行数项。

## 生成绑定（UniFFI，不计入门槛）

| 文件 | 行数 |
| --- | ---: |
| `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` | 15,267 |
| `bindings/swift/ChatCoreFFI.swift` | 11,207 |
| `bindings/swift/ChatCoreFFIFFI.h` | 3,644 |

当前绑定：230 顶层导出 / 9 对象（38 方法）/ 31 record / 15 enum（含 4 错误 enum）；`BINDINGS_UP_TO_DATE`。

## Rust 侧（参考，不设 500 行硬门槛）

`crates/` 共 **165 个 `.rs` 文件 / 57,236 行（非空）**：

| crate | `.rs` 文件 | 非空行 | 测试（`cargo test --offline`） |
| --- | ---: | ---: | ---: |
| `chat-core` | 9 | 7,711 | 133 |
| `chat-runtime` | 138 | 40,612 | 488 |
| `chat-core-ffi` | 16 | 8,907 | 86（78 单测 + 8 集成） |
| `uniffi-bindgen` | 2 | 6 | 0 |
| **合计** | **165** | **57,236** | **707** |

- 本轮 Rust 新增/扩展：`chat-core` 的 `error_rules`/`request_budget`/`pricing`（P1-2/P2-6）；`chat-runtime` 的 `tool_policy::turn_tool_policy_plan`（P1-1）与 `p13_content::import_policy`（P1-3）；FFI 新增 `turn_policy.rs`/`net_policy.rs`/`import_policy.rs` 三个独立模块（`lib.rs` 仅加 `pub mod`）。全工作区 **707 passed**。
- 已删除未接入的旧 crate：`chat-net`、`chat-storage`、`chat-markdown`（所需纯规则已复制进 `chat-runtime`）。根 workspace 同时移除未使用的 `anyhow`/`tokio`/`reqwest`/`futures-util`/`jni` 依赖，`Cargo.lock` 删除 852 行。
- 架构与边界见 [ARCHITECTURE.md](ARCHITECTURE.md)；iOS 开发见 [IOS.md](IOS.md) 与 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md)；共享规则归属见 [SHARED-RULE-OWNERSHIP.md](SHARED-RULE-OWNERSHIP.md)。
