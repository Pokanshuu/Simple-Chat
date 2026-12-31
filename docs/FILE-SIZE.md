# 文件行数台账（>500 行）

- 更新：2026-12-31（Round 11：G8/G12 迁入 Rust `toolContractPlan`、40% 遮罩、上下文摘要旧排版与 3/8dp 内边距、经典输入框 28dp 同心圆角 + 12dp 等宽内边距后重测）。
- 口径：`app/src/main/java` 的 `.kt`；per-file 行数 = 文件总行数，全局行数 = 非空行。UniFFI 生成绑定不计入手写 500 行门槛。
- 实测：Kotlin main **483 文件 / 96,295 行（非空）**；**10 个文件 >500 行（其中 2 个 >1000 行）**。

| 行数 | 文件 |
| ---: | --- |
| 2315 | `app/src/main/java/com/simplechat/app/ui/chat/ChatScreen.kt` |
| 1277 | `app/src/main/java/com/simplechat/app/ui/chat/RevealScaffold.kt` |
| 876 | `app/src/main/java/com/simplechat/app/ui/RootScreen.kt` |
| 787 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt` |
| 672 | `app/src/main/java/com/simplechat/app/ui/chat/InputBar.kt` |
| 617 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsRequest.kt` |
| 602 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsStreamAttempt.kt` |
| 594 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts1.kt` |
| 576 | `app/src/main/java/com/simplechat/app/ui/history/HistoryDrawer.kt` |
| 572 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts8.kt` |

- `ChatScreen.kt`、`RevealScaffold.kt` 两个 >1000 行文件；`RevealScaffold.kt` 因平板大纲覆盖层、缩放/阻尼/回弹等手势改造超过 1000 行。
- Round 9 把 G4 reasoning 提取/守卫迁入 Rust `prompt_assembly::plan` 并删除 Kotlin `OpenAiReplay.kt`（88 行）；`ChatViewModelPartsRequest.kt`（617）与 `ChatViewModelPartsStreamAttempt.kt`（602）承担 G4 的 timeline 组装/`toolsWouldBeOffered` 计算/guard 执行，仍在 >500 行列表；Round 10 侧滑遮罩改为主题相关并用于平板 END 覆盖层，Round 11 加深至 40% 并取消垂直缩小/上下带，`RevealScaffold.kt` 1,277 行；Round 11 删除 `softScrollEdges` 后 `InputPanels.kt` 回到 447 行（退出 >500 列表）；`ChatScreen.kt` 删除 `revealBandBackdrop` 后从 2,344 行降到 2,315 行；`InputBar.kt` 因经典输入框 28dp 圆角/12dp 等宽内边距与注释增至 672 行。`ToolContractUx.kt` 现在 285 行（RUST_WRAPPER，仅类型与 JSON 适配）；后续可选择继续拆分（不阻塞功能/iOS）。`RevealGeometryTest`（39 项）、`ToolContract*Test` 等测试不计入 main 统计。
- `chat-ui`、`android-bridge`、`NativeCore` 已删除；不再有对应行数项。

## 生成绑定（UniFFI，不计入门槛）

| 文件 | 行数 |
| --- | ---: |
| `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` | 16,675 |
| `bindings/swift/ChatCoreFFI.swift` | 12,332 |
| `bindings/swift/ChatCoreFFIFFI.h` | 3,998 |

当前绑定：259 顶层导出 / 10 对象（39 方法）/ 35 record / 16 enum（含 5 错误 enum）；`BINDINGS_UP_TO_DATE`。

## Rust 侧（参考，不设 500 行硬门槛）

`crates/` 共 **191 个 `.rs` 文件 / 67,315 行（非空）**：

| crate | `.rs` 文件 | 非空行 | 测试（`cargo test --offline`） |
| --- | ---: | ---: | ---: |
| `chat-core` | 9 | 8,244 | 138 |
| `chat-runtime` | 150 | 48,701 | 648 |
| `chat-core-ffi` | 30 | 10,364 | 98（90 单测 + 8 集成） |
| `uniffi-bindgen` | 2 | 6 | 0 |
| **合计** | **191** | **67,315** | **884** |

- Rust 新增/扩展（Round 11）：`chat-runtime::tool_contract`（G8/G12 共享计划，10 单测）+ `chat-core-ffi::tool_contract`（`toolContractPlan`，1 单测）；全工作区 **884 passed**（core 138、runtime 648、core-ffi 98）。
- 更早批次：P1 批次 `error_rules`/`request_budget`/`pricing`、`tool_policy::turn_tool_policy_plan`、`p13_content::import_policy`；P2 小规则批次 `continue_policy`/`search_consistency`/`auto_read`、`settings_profiles::unique_profile_name`、`conversation_title::create_plan`；并行批次 `chat_presentation`、`message_index`、`text_layout`、`preset_reconcile`/`preset_catalog`、`compaction_plan` 新 op；收尾批次 `p13_content::export_formats`（18 单测）、`p13_content::share_render`（13 单测）、`error_rules` 压缩失败分类（+5 单测）。
- `chat-core-ffi` 的旧 `p13_content.rs`（1818 行）已按域拆为 8 个 `*_ffi.rs` 模块（最大 `content_ffi.rs` 397 行），53 个旧导出逐一保留；收尾批次再新增 `export_formats.rs`、`share_render.rs`；详见 [ARCHITECTURE.md](ARCHITECTURE.md) §2。
- 已删除未接入的旧 crate：`chat-net`、`chat-storage`、`chat-markdown`（所需纯规则已复制进 `chat-runtime`）。根 workspace 同时移除未使用的 `anyhow`/`tokio`/`reqwest`/`futures-util`/`jni` 依赖，`Cargo.lock` 删除 852 行。
- 架构与边界见 [ARCHITECTURE.md](ARCHITECTURE.md)；iOS 开发见 [IOS.md](IOS.md) 与 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md)；共享规则归属见 [SHARED-RULE-OWNERSHIP.md](SHARED-RULE-OWNERSHIP.md)。
