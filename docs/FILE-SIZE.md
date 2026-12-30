# 文件行数台账（>500 行）

- 更新：2026-12-31（界面交互/设置/输入面板/上下文统计改造后）。
- 口径：`app/src/main/java` 的 `.kt`；per-file 行数 `(Get-Content).Count`，全局行数 `Measure-Object -Line`（非空行）。UniFFI 生成绑定不计入手写 500 行门槛。
- 实测：Kotlin main **474 文件 / 93,116 行（非空）**；**6 个文件 >500 行（其中 1 个 >1000 行）**。

| 行数 | 文件 |
| ---: | --- |
| 2236 | `app/src/main/java/com/simplechat/app/ui/chat/ChatScreen.kt` |
| 778 | `app/src/main/java/com/simplechat/app/ui/RootScreen.kt` |
| 752 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt` |
| 623 | `app/src/main/java/com/simplechat/app/ui/chat/InputBar.kt` |
| 572 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts8.kt` |
| 564 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsStreamAttempt.kt` |

- `ChatScreen.kt` 是唯一 >1000 行文件。本轮新增：`ContextOverview.kt`（163 行）、`InputPanels.kt` 重写（含面板切页动画）、`SettingsScreenParts8.kt` 重写 `ApiPage`。`InputBar.kt`（623）、`SettingsScreenParts8.kt`（572）本轮超过 500 行；后续可选择继续拆分（不阻塞功能/iOS）。
- `chat-ui`、`android-bridge`、`NativeCore` 已删除；不再有对应行数项。

## 生成绑定（UniFFI，不计入门槛）

| 文件 | 行数 |
| --- | ---: |
| `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` | 11,769 |
| `bindings/swift/ChatCoreFFI.swift` | 8,711 |
| `bindings/swift/ChatCoreFFIFFI.h` | 2,719 |

## Rust 侧（参考，不设 500 行硬门槛）

`crates/` 共 **127 个 `.rs` 文件 / 35,255 行（非空）**：

| crate | `.rs` 文件 | 非空行 | 测试（`cargo test --offline`） |
| --- | ---: | ---: | ---: |
| `chat-core` | 5 | 4,286 | 92 |
| `chat-runtime` | 110 | 24,931 | 340 |
| `chat-core-ffi` | 10 | 6,032 | 68（60 单测 + 8 集成） |
| `uniffi-bindgen` | 2 | 6 | 0 |
| **合计** | **127** | **35,255** | **500** |

- 本轮 Rust 改动仅 `chat_context_stats_state.rs`：新增 `Presets` / `ToolDeclarations` / `ToolHistory` 三个枚举值（保留 `ToolCalls` 兼容旧快照），校验上下文统计的新分类。
- 已删除未接入的旧 crate：`chat-net`、`chat-storage`、`chat-markdown`（所需纯规则已复制进 `chat-runtime`）。根 workspace 同时移除未使用的 `anyhow`/`tokio`/`reqwest`/`futures-util`/`jni` 依赖，`Cargo.lock` 删除 852 行。
- 架构与边界见 [ARCHITECTURE.md](ARCHITECTURE.md)；iOS 开发见 [IOS.md](IOS.md)；设置/API/上下文/工具研究见同目录其他文档。
