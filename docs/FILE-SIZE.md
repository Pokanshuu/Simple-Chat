# 文件行数台账（>500 行）

- 更新：2026-12-31（Round 12–20：G14 轮内工具预算进 Rust `toolPolicyPlan`；侧滑整页等比缩小 + START 整块底幕 + 侧边栏去压暗 + 连续投影；`RootScreen` 抽 `rememberHistoryRevealLayers`、`RevealScaffold`/`ChatScreen` 清理与接线后重测）。
- 口径：`app/src/main/java` 的 `.kt`；per-file 行数 = 文件总行数，全局行数 = 非空行。UniFFI 生成绑定不计入手写 500 行门槛。
- 实测：Kotlin main **483 文件 / 96,782 行（非空）**；**10 个文件 >500 行（其中 2 个 >1000 行）**。

| 行数 | 文件 |
| ---: | --- |
| 2324 | `app/src/main/java/com/simplechat/app/ui/chat/ChatScreen.kt` |
| 1367 | `app/src/main/java/com/simplechat/app/ui/chat/RevealScaffold.kt` |
| 941 | `app/src/main/java/com/simplechat/app/ui/RootScreen.kt` |
| 799 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt` |
| 672 | `app/src/main/java/com/simplechat/app/ui/chat/InputBar.kt` |
| 653 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsRequest.kt` |
| 640 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsStreamAttempt.kt` |
| 594 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts1.kt` |
| 576 | `app/src/main/java/com/simplechat/app/ui/history/HistoryDrawer.kt` |
| 572 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts8.kt` |

- `ChatScreen.kt`、`RevealScaffold.kt` 两个 >1000 行文件；`RevealScaffold.kt` 因平板大纲覆盖层、整页 fit-scale/系统栏对齐、底幕入口、阻尼/越界回弹等手势改造超过 1000 行。
- Round 9 把 G4 reasoning 提取/守卫迁入 Rust `prompt_assembly::plan` 并删除 Kotlin `OpenAiReplay.kt`（88 行）；Round 10 侧滑遮罩改为主题相关并用于平板 END 覆盖层；Round 11 加深至 40% 并取消垂直缩小/上下带、删除 `softScrollEdges`（`InputPanels.kt` 447 行，退出 >500 列表）、`ChatScreen.kt` 删除 `revealBandBackdrop`；Round 12–13 侧滑最终为整页等比缩小到系统栏之间（`RevealScaffold` 1,367 行：新增 `revealFitScale`/`revealSymmetricInsetPx`/`revealPageShadowPx`/`startBackdrop`、删除 `RevealShade`、`revealCenterOffsetYPx` 与临时 `RevealPageCardShape`，Round 14 改上下等高对称间隙），`RootScreen.kt` 因抽出 `rememberHistoryRevealLayers`（underlay + 整屏抽屉底幕共享）由 876 增至 941 行，`ChatScreen.kt` 增加 `historyBackdrop` 透传由 2,315 增至 2,324 行，`ChatViewModelPartsStreamAttempt.kt` 因 G14 `turnBudget`/单次结果预算接线由 602 增至 630 行；Round 16 G11：`ChatViewModel.kt` 增加 `explicitImageAdmission` 由 787 增至 799 行，`ChatScreen.kt` 生图入口/提交加契约门控由 2,324 增至 2,329 行，`ChatViewModelPartsStreamAttempt.kt` 保持 630 行；Round 17–19 G14 预算字段/累计扣减使 `WebToolLoopParts1.kt`/`AgentHarness.kt`/`TurnToolPolicy.kt` 小幅增行（均未进 >500 列表），JVM 测试 240 suites / 2694 tests（Round 20 G10 用例）；Round 15 在 `tool_policy.rs`（`resultCharBudget`）、`SearchAugmentation.kt`/`AgentHarness.kt`/`WebToolLoopParts1.kt`/`TurnToolPolicy.kt` 增加 G14 结果预算（行数小幅增加，均未进 >500 列表）；`InputBar.kt` 保持 672 行（Round 11 经典输入框 28dp 同心圆角/12dp 等宽内边距）。`ToolContractUx.kt` 285 行（RUST_WRAPPER，仅类型与 JSON 适配）；`RevealGeometryTest`（41 项，Round 14 更新为对称等高断言）等测试不计入 main 统计。
- `chat-ui`、`android-bridge`、`NativeCore` 已删除；不再有对应行数项。

## 生成绑定（UniFFI，不计入门槛）

| 文件 | 行数 |
| --- | ---: |
| `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` | 16,675 |
| `bindings/swift/ChatCoreFFI.swift` | 12,332 |
| `bindings/swift/ChatCoreFFIFFI.h` | 3,998 |

当前绑定：259 顶层导出 / 10 对象（39 方法）/ 35 record / 16 enum（含 5 错误 enum）；`BINDINGS_UP_TO_DATE`。

## Rust 侧（参考，不设 500 行硬门槛）

`crates/` 共 **191 个 `.rs` 文件 / 67,744 行（非空）**：

| crate | `.rs` 文件 | 非空行 | 测试（`cargo test --offline`） |
| --- | ---: | ---: | ---: |
| `chat-core` | 9 | 8,244 | 138 |
| `chat-runtime` | 150 | 49,130 | 651 |
| `chat-core-ffi` | 30 | 10,364 | 98（90 单测 + 8 集成） |
| `uniffi-bindgen` | 2 | 6 | 0 |
| **合计** | **191** | **67,744** | **887** |

- Rust 新增/扩展（Round 11）：`chat-runtime::tool_contract`（G8/G12 共享计划，10 单测）+ `chat-core-ffi::tool_contract`（`toolContractPlan`，1 单测）；Round 12：`chat-runtime::tool_policy` 增 `toolTurnBudget`（G14 轮内工具预算，复用 `toolPolicyPlan` op，不新增 FFI 导出；`tool_policy` 19 单测）；Round 15 同一 op 增加 `resultCharBudget`（单次工具结果字符预算，19 项；定向 19 passed）；Round 16 新增 `imageAdmission`（G11 生图准入，+1 测试 → `tool_policy` 20 项）并更新 Gemini frozen 断言；Round 17 同一 `toolTurnBudget` 增加 `maxToolCallsThisRound`；Round 19 增加 `turnResultCharBudget`（均未新增测试函数，仍 20 项）；Round 20 为 `prompt_assembly` 新增记忆回放测试（+1 → 13 项）与 `memoryHistory`/`memoryPrefixes` 规则；全工作区 **887 passed**（`artifacts/r20-rust-full.log`）。runtime 649→650；全工作区 **886 passed**（core 138、runtime 650、core-ffi 98，`artifacts/r16-rust-full.log`）。
- 更早批次：P1 批次 `error_rules`/`request_budget`/`pricing`、`tool_policy::turn_tool_policy_plan`、`p13_content::import_policy`；P2 小规则批次 `continue_policy`/`search_consistency`/`auto_read`、`settings_profiles::unique_profile_name`、`conversation_title::create_plan`；并行批次 `chat_presentation`、`message_index`、`text_layout`、`preset_reconcile`/`preset_catalog`、`compaction_plan` 新 op；收尾批次 `p13_content::export_formats`（18 单测）、`p13_content::share_render`（13 单测）、`error_rules` 压缩失败分类（+5 单测）。
- `chat-core-ffi` 的旧 `p13_content.rs`（1818 行）已按域拆为 8 个 `*_ffi.rs` 模块（最大 `content_ffi.rs` 397 行），53 个旧导出逐一保留；收尾批次再新增 `export_formats.rs`、`share_render.rs`；详见 [ARCHITECTURE.md](ARCHITECTURE.md) §2。
- 已删除未接入的旧 crate：`chat-net`、`chat-storage`、`chat-markdown`（所需纯规则已复制进 `chat-runtime`）。根 workspace 同时移除未使用的 `anyhow`/`tokio`/`reqwest`/`futures-util`/`jni` 依赖，`Cargo.lock` 删除 852 行。
- 架构与边界见 [ARCHITECTURE.md](ARCHITECTURE.md)；iOS 开发见 [IOS.md](IOS.md) 与 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md)；共享规则归属见 [SHARED-RULE-OWNERSHIP.md](SHARED-RULE-OWNERSHIP.md)。
