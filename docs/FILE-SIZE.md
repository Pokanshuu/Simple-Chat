# 文件行数台账（>500 行）

- 更新：2027-01-01（Round 32–35：START 底幕改静态全屏玻璃板；高级选项新增「侧边栏底部按钮」；Round 34 贴边重构、无回弹落位、滚动条/菜单/模糊性能优化、底部按钮薄层透出底板模糊；Round 35 对齐 main 模糊配方、恢复菜单/底栏实时模糊、START 底幕可见才组合、冷启动 Splash 交叉淡出；Round 36 水波纹平台化、底栏列表文字模糊（不透明底板+列表源、取消提前淡出、列表在按钮下缘截止）、侧栏底板改预模糊静态壁纸、API 配置页去编号/按钮改动作行；Round 37 浮层配方对齐 main（card 底色、标准不透明度、1dp outline 描边、默认 Haze 质量、按控件选阴影档；投影保留单层）；重测）。
- 口径：`app/src/main/java` 的 `.kt`；per-file 行数 = 文件总行数，全局行数 = 非空行。UniFFI 生成绑定不计入手写 500 行门槛。
- 实测：Kotlin main **483 文件 / 97,327 行（非空）**；**10 个文件 >500 行（其中 2 个 >1000 行）**。

| 行数 | 文件 |
| ---: | --- |
| 2345 | `app/src/main/java/com/simplechat/app/ui/chat/ChatScreen.kt` |
| 1438 | `app/src/main/java/com/simplechat/app/ui/chat/RevealScaffold.kt` |
| 968 | `app/src/main/java/com/simplechat/app/ui/RootScreen.kt` |
| 799 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt` |
| 672 | `app/src/main/java/com/simplechat/app/ui/chat/InputBar.kt` |
| 653 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsRequest.kt` |
| 647 | `app/src/main/java/com/simplechat/app/ui/history/HistoryDrawer.kt` |
| 640 | `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsStreamAttempt.kt` |
| 594 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts1.kt` |
| 561 | `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts8.kt` |

- `ChatScreen.kt`、`RevealScaffold.kt` 两个 >1000 行文件；`RevealScaffold.kt` 因平板大纲覆盖层、整页 fit-scale/系统栏对齐、底幕入口、阻尼/越界回弹等手势改造超过 1000 行。
- Round 9 把 G4 reasoning 提取/守卫迁入 Rust `prompt_assembly::plan` 并删除 Kotlin `OpenAiReplay.kt`（88 行）；Round 10 侧滑遮罩改为主题相关并用于平板 END 覆盖层；Round 11 加深至 40% 并取消垂直缩小/上下带、删除 `softScrollEdges`（`InputPanels.kt` 447 行，退出 >500 列表）、`ChatScreen.kt` 删除 `revealBandBackdrop`；Round 12–13 侧滑最终为整页等比缩小到系统栏之间（`RevealScaffold` 1,367 行：新增 `revealFitScale`/`revealSymmetricInsetPx`/`revealPageShadowPx`/`startBackdrop`、删除 `RevealShade`、`revealCenterOffsetYPx` 与临时 `RevealPageCardShape`，Round 14 改上下等高对称间隙），`RootScreen.kt` 因抽出 `rememberHistoryRevealLayers`（underlay + 整屏抽屉底幕共享）由 876 增至 941 行，`ChatScreen.kt` 增加 `historyBackdrop` 透传由 2,315 增至 2,324 行，`ChatViewModelPartsStreamAttempt.kt` 因 G14 `turnBudget`/单次结果预算接线由 602 增至 630 行；Round 16 G11：`ChatViewModel.kt` 增加 `explicitImageAdmission` 由 787 增至 799 行，`ChatScreen.kt` 生图入口/提交加契约门控（Round 28 起 `remember` 缓存 FFI 准入）由 2,324 增至 2335 行，`ChatViewModelPartsStreamAttempt.kt` 保持 630 行；Round 17–19 G14 预算字段/累计扣减使 `WebToolLoopParts1.kt`/`AgentHarness.kt`/`TurnToolPolicy.kt` 小幅增行（均未进 >500 列表），JVM 测试 241 suites / 2699 tests（Round 20 G10 用例、Round 23 两个压缩用例、Round 26 三个侧存用例；`ChatRepository.kt` 含可测试的 `MemoryReplayStore` 后端，+少量行）；Round 15 在 `tool_policy.rs`（`resultCharBudget`）、`SearchAugmentation.kt`/`AgentHarness.kt`/`WebToolLoopParts1.kt`/`TurnToolPolicy.kt` 增加 G14 结果预算（行数小幅增加，均未进 >500 列表）；`InputBar.kt` 保持 672 行（Round 11 经典输入框 28dp 同心圆角/12dp 等宽内边距）。`ToolContractUx.kt` 285 行（RUST_WRAPPER，仅类型与 JSON 适配）；`RevealGeometryTest`（41 项，Round 14 更新为对称等高断言）等测试不计入 main 统计。Round 34：贴边重构/无回弹落位/前景遮罩独立子层使 `RevealScaffold.kt` 1,367→1,420；手势迁到消息视口、滚动条合帧/惰性首行/按行菜单状态使 `ChatScreen.kt` 2,336→2,346、`RootScreen.kt` 918→920；底部按钮薄层与蒙版接口使 `HistoryDrawer.kt` 600→607；菜单静态化/噪点循环删除/降采样使 `FloatingGlass.kt` 294→331（未进 >500 列表）；无新增 >500 文件，Kotlin main 96,930→97,149 行。Round 32–33：`RootScreen.kt` 941→918（静态底幕替代旧 underlay 补片/玻璃绘制）、`ChatScreen.kt` 2335→2336（`historyBackdrop` 改 `@Composable`）、`HistoryDrawer.kt` 576→600（底栏三按钮接入 `floatingSurface`/`floatingGlassBackground`/`GlassForeground` 与注释）；无新增 >500 文件，Kotlin main 96,919→96,930 行。Round 35：对齐 main 模糊配方（`FloatingGlass.kt` 327 行、-4）、恢复底栏按钮 Haze 源并加可见门控使 `HistoryDrawer.kt` 607→635、`RootScreen.kt` 920→926、START 底幕可见才组合/注释使 `RevealScaffold.kt` 1,420→1,426、`MainActivity.kt` 255→348（冷启动 Splash、不在 >500 列表）；无新增 >500 文件，Kotlin main 97,149→97,272 行。Round 36：水波纹改平台默认（`AppFeedback.kt` 小改、`AppButtons.kt` 注释）、底栏改为「不透明底板+未遮罩列表行」Haze 源/取消提前淡出/列表按钮下缘截止、抽屉底幕改静态预模糊底板并新增源内底板使 `HistoryDrawer.kt` 635→700、`RootScreen.kt` 926→976（含 underlay 底板与 `drawSidebarWallpaper(frameSize=…)`）、`FloatingGlass.kt` 327→341、`Wallpaper.kt` 196 行（新增 `staticSidebarWallpaperBlur`，未进 >500 列表）；API 配置页去编号/测试按钮改动作行使 `SettingsScreenParts8.kt` 572→561（仍 >500）、`SettingsRows.kt` 367 行 / `SettingsScreenParts12.kt` 451 行（均未进 >500 列表）；新增测试 `SidebarStaticBackdropTest` 3 项；无新增 >500 文件，Kotlin main 97,272→97,406 行（483 文件）。Round 37：浮层对齐 main（card 底色/标准不透明度/描边/默认 Haze/阴影档，投影仍单层）使 `HistoryDrawer.kt` 700→656、`FloatingGlass.kt` 341→322、`Theme.kt` 475→465（移除 sidebarBackground）、`RootScreen.kt` 976→975、`ChatScreen.kt` 2346→2345、`InputPanels.kt` 445→442（边框简化）、`Controls.kt` 361 行；删除 `DrawerFooterTintTest.kt` 与 `FloatingGlassRecipeTest` 薄底 1 项；无新增 >500 文件，Kotlin main 97,406→97,330 行（483 文件）。Round 37 续（壁纸铺满 + 跟手）：整窗壁纸映射使 `RootScreen.kt` 975→968；跟手优化（低起手阈值、去 slop 扣减、底幕预热常驻/遮挡层常驻、移除底栏 Haze 可见门控）使 `RevealScaffold.kt` 1,426→1,438、`HistoryDrawer.kt` 656→647；Kotlin main 97,330→97,327 行（483 文件）。
- `chat-ui`、`android-bridge`、`NativeCore` 已删除；不再有对应行数项。

## 生成绑定（UniFFI，不计入门槛）

| 文件 | 行数 |
| --- | ---: |
| `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` | 16,675 |
| `bindings/swift/ChatCoreFFI.swift` | 12,332 |
| `bindings/swift/ChatCoreFFIFFI.h` | 3,998 |

当前绑定：259 顶层导出 / 10 对象（39 方法）/ 35 record / 16 enum（含 5 错误 enum）；`BINDINGS_UP_TO_DATE`。

## Rust 侧（参考，不设 500 行硬门槛）

`crates/` 共 **191 个 `.rs` 文件 / 67,779 行（非空）**：

| crate | `.rs` 文件 | 非空行 | 测试（`cargo test --offline`） |
| --- | ---: | ---: | ---: |
| `chat-core` | 9 | 8,244 | 138 |
| `chat-runtime` | 150 | 49,165 | 651 |
| `chat-core-ffi` | 30 | 10,364 | 98（90 单测 + 8 集成） |
| `uniffi-bindgen` | 2 | 6 | 0 |
| **合计** | **191** | **67,779** | **887** |

- Rust 新增/扩展（Round 11–23）：`chat-runtime::tool_contract`（G8/G12 共享计划，10 单测）+ `chat-core-ffi::tool_contract`（`toolContractPlan`，1 单测）；Round 12/15/17/19/23：`chat-runtime::tool_policy` 的 `toolTurnBudget` 依次增加 `resultCharBudget`、`maxToolCallsThisRound`、`turnResultCharBudget`、`compactToolHistory`/`keepRecentToolResults`/`oldToolResultCharLimit`（复用 `toolPolicyPlan` op，不新增 FFI 导出；`tool_policy` 20 项，含 G11 `imageAdmission` 1 项）；Round 20：`prompt_assembly` 增 `memoryHistory`/`memoryPrefixes` 与回放测试（+1 → 13 项）。全工作区 **887 passed**（core 138、runtime 651、core-ffi 98，`artifacts/r23-rust-full.log`）。
- 更早批次：P1 批次 `error_rules`/`request_budget`/`pricing`、`tool_policy::turn_tool_policy_plan`、`p13_content::import_policy`；P2 小规则批次 `continue_policy`/`search_consistency`/`auto_read`、`settings_profiles::unique_profile_name`、`conversation_title::create_plan`；并行批次 `chat_presentation`、`message_index`、`text_layout`、`preset_reconcile`/`preset_catalog`、`compaction_plan` 新 op；收尾批次 `p13_content::export_formats`（18 单测）、`p13_content::share_render`（13 单测）、`error_rules` 压缩失败分类（+5 单测）。
- `chat-core-ffi` 的旧 `p13_content.rs`（1818 行）已按域拆为 8 个 `*_ffi.rs` 模块（最大 `content_ffi.rs` 397 行），53 个旧导出逐一保留；收尾批次再新增 `export_formats.rs`、`share_render.rs`；详见 [ARCHITECTURE.md](ARCHITECTURE.md) §2。
- 已删除未接入的旧 crate：`chat-net`、`chat-storage`、`chat-markdown`（所需纯规则已复制进 `chat-runtime`）。根 workspace 同时移除未使用的 `anyhow`/`tokio`/`reqwest`/`futures-util`/`jni` 依赖，`Cargo.lock` 删除 852 行。
- 架构与边界见 [ARCHITECTURE.md](ARCHITECTURE.md)；iOS 开发见 [IOS.md](IOS.md) 与 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md)；共享规则归属见 [SHARED-RULE-OWNERSHIP.md](SHARED-RULE-OWNERSHIP.md)。
