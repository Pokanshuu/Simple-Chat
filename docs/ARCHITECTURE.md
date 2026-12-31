# 架构与边界（2.0.0-r）

> 更新：2026-12-31（PENDING 0：P1/P2 规则全部迁入 Rust，收尾批次 P1-6/P2-1/P1-2 残余已合并；`p13_content.rs` 按域拆分；侧滑最终为**整页等比缩小 + 上下等高**（`gap = revealSymmetricInsetPx = max(status, nav)`、`revealFitScale = (H − 2·gap)/H`、`translationY = 0`、`originY=0.5`；内容一起变小，不裁剪、无 5%H 带）+ 页内 40% 主题遮罩（浅色白/深色黑）+ START 整块抽屉表面底幕铺满全屏（修左抽屉底部色差）+ 侧边栏全程不压暗（删除 `RevealShade`）+ 前景投影随进度 0→12dp 连续出现；简洁加号面板为无边框无分隔线列表、关闭符号同心；经典输入框 28dp 同心圆角 + 12dp 等宽内边距；Round 7 修复 G4/G5；Round 8 修复 G2：Anthropic 工具说明移出 system、改走尾部 turn note；Round 9 将 G4 reasoning 提取/缺失守卫迁入 Rust `promptPlan`（删除 Kotlin `OpenAiReplay.kt`）；Round 10 修正侧滑主题遮罩并修复全宽搜索页被居中导致的左右错位；Round 11 将 G8/G12 工具契约规则迁入 Rust `toolContractPlan`、Round 12 将 G14 轮内工具预算闸门迁入 `toolPolicyPlan`（`toolTurnBudget`）；Round 13 完成侧滑去压暗/底幕/连续投影；Round 14 上下间距改为对称等高（`r14-reveal-equal.png`），并审计确认 G3 原 intent 逐轮暴露已消除（剩余 URL/开关/预算等非 intent 逐轮变化）；Round 15 扩展 G14 `toolTurnBudget` 输出 `resultCharBudget`（2k–12k 字符）并在 Kotlin 独立搜索/抓取与 Flash 读链接入，单次工具结果按剩余窗口动态截断；Round 26 把 G10 `MemoryReplayStore` 的存储抽成接口、JSON 改用 kotlinx.serialization，并新增 3 个 JVM 侧存测试（保存/覆盖/隔离、clear/clearAll、损坏/空白回退；全量 JVM 241 suites / 2699 tests）；Round 23 为 G14 补确定性轮内历史压缩（`compactToolHistory`：更早工具结果截为 excerpt+marker、保留最近 2 条与配对 id；`WebToolHistory.compactOldToolResults`；不重写 UI/落库历史；全量 Rust 887 / JVM 2696 通过）；Round 25 在 API29 定向设备回归 `agentSwitches` 18 + `composer` 7 + `dataIntegrity` 1 = 26 PASS（含 G14 压缩 + G10 清理的 APK，`artifacts/r25-*.log`），并补 `docs/IOS.md` §9.1 Mac/真实 key 交接清单；Round 21 在 API29 定向设备回归 `agentSwitches` 18 + `composer` 7 + `dataIntegrity` 1 + `appearanceMatrix` 5 = 31 PASS（含 G10/G11 的 APK，`artifacts/r21-*.log`）；Round 20 修复 G10：`promptPlan` 支持 `memoryHistory` 回放历史 user 的已注入记忆并输出 `memoryPrefixes`，Kotlin 以应用私有 SharedPreferences 侧存按消息回放（前缀跨轮稳定；侧存不进备份）；全量 Rust 887 / JVM 2694 通过；Round 19 为 G14 增加整轮累计结果字符预算 `turnResultCharBudget`（4000–24000；未知窗口无上限；`agentLoop` 按结果长度扣减，耗尽后停止后续调用；全量 Rust 886 / JVM 2693 通过）；Round 17 为 G14 `toolTurnBudget` 增加 `maxToolCallsThisRound`（按剩余预算限制本轮工具调用数 0–4；定向 Rust 20 / Kotlin G14+G5 用例通过）；Round 16 修复 G11：`toolPolicyPlan` 新增 `imageAdmission` 共享生图准入（显式/重试/自动/原生 Gemini 直连均受冻结 `image_generation` 契约门控，`native_gemini_turn` 增加契约条件）；iOS 契约对齐 259 导出；**Round 32–33** 修复真机彩色壁纸下左侧抽屉露底与拖动卡顿：START 底幕升级为**静态全屏玻璃板**（壁纸源 + Haze/亚克力 tint + 底栏渐变只画一次；underlay 仅透明内容；Haze 不再随移动层重算），任意壁纸/深浅主题下系统栏带与抽屉同表面；「界面 → 高级选项」新增「侧边栏底部按钮」行（`InterfaceControl.SIDEBAR_FOOTER`，不透明度/亚克力/主题色与其它悬浮控件同走 `ControlEffects`，设置/收藏/新对话三按钮接玻璃）；证据 `artifacts/r32-*`、`r33-*`）。旧迁移台账、W1–W9 计划、Simple_UI/Liquid 方案等历史文档已删除；需要追溯可看 git 历史。
>
> 专题文档：[IOS.md](IOS.md) / [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md)（iOS 移植）、[SHARED-RULES.md](SHARED-RULES.md) / [SHARED-RULE-OWNERSHIP.md](SHARED-RULE-OWNERSHIP.md)（共享规则与归属）、[COMPOSER.md](COMPOSER.md)（输入框与加号面板）、[REVEAL-MOTION.md](REVEAL-MOTION.md)（侧滑居中缩小）、[EXPORT-FORMATS.md](EXPORT-FORMATS.md)、[SHARE-RENDER.md](SHARE-RENDER.md)、[ERROR-POLICY.md](ERROR-POLICY.md)、[TURN-POLICY.md](TURN-POLICY.md)、[IMPORT-CONFLICT.md](IMPORT-CONFLICT.md)、[CONTEXT-STATS.md](CONTEXT-STATS.md)、[TITLE-GENERATION.md](TITLE-GENERATION.md)、[TABLET-SETTINGS.md](TABLET-SETTINGS.md)、[SETTINGS-IA.md](SETTINGS-IA.md)、[API-CONFIG-FLOW.md](API-CONFIG-FLOW.md)、[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md)；其余见 `docs/`。

## 1. 总览

```
┌──────────── Android（Kotlin + Compose）────────────┐   ┌──── iOS（SwiftUI，待验收）────┐
│ Compose UI / 页面 / 导航 / 输入 / 动效              │   │ SwiftUI 视图 / 导航 / 输入     │
│ Room · DataStore · Keystore · OkHttp/SSE · TTS      │   │ Keychain · PhotosPicker · 通知  │
│ 平台适配与生命周期                                  │   │ 音频 · 分享                    │
└───────────────▲──────────────────────┬─────────────┘   └──────────────▲─────────┬──────┘
                │ UniFFI Kotlin 绑定    │ 生成绑定                         │ UniFFI Swift 绑定
                │ （JNA，libchat_core_ffi.so）                           │ （静态 XCFramework）
        ┌───────┴────────────────────────▼───────────────────────────────▼────────────┐
        │                          chat-core-ffi（UniFFI 唯一出口）                    │
        │  Record / Error / 对象句柄 / 298 个绑定函数（259 顶层 + 39 对象方法）          │
        └───────────────────────────────┬─────────────────────────────────────────────┘
                          ┌─────────────┴─────────────┐
                          │      chat-runtime         │  host 驱动的状态机 + 协议/领域规则
                          │ （会话/消息/设置/请求/流式/ │  （时间/事件/输入由平台注入）
                          │  压缩/备份/同步/工具等）    │
                          └─────────────┬─────────────┘
                          ┌─────────────┴─────────────┐
                          │        chat-core          │  领域类型 / 消息树 / token 估算 / 模型目录解析
                          │   纯核心，无平台依赖        │
                          └───────────────────────────┘
```

Rust **只做共享核心与 host 驱动运行时**；UI、导航、权限、生命周期、数据库、网络传输、密钥库、TTS/通知等全部留在平台层（Kotlin/Swift）。

## 2. Rust crates（实测：191 个 `.rs` / 67,315 非空行）

| crate | 文件 | 非空行 | 测试 | 职责与约束 |
| --- | ---: | ---: | ---: | --- |
| `chat-core` | 9 | 8,244 | 138 | 纯业务核心：领域类型、`message_tree`、token 估算、`model_catalog` 解析、`model_registry`（内置模型表/推导/合并，P0-7）、`error_rules`（P1-2 + 收尾批次压缩失败分类/上限度提取）、`request_budget`（P1-2）、`pricing`（P2-6）等；无时间/IO/网络/线程/随机 |
| `chat-runtime` | 150 | 48,701 | 648 | host 驱动状态机与协议/领域规则：设置/路由与配置默认命名（P1-5）、会话/消息运行时与新建归一（P2-10）、流式投影与 SSE 负载解析、提示词与请求装配（`prompt_assembly`，P0-5；含 **G4 reasoning 回放/守卫**）、工具定义/上下文（P0-6）、**工具契约 G8/G12（`tool_contract`：记忆门控/开关 UI/预取注入/修复入口）**、回合工具策略/URL（P1-1）、续写/自动朗读/搜索一致性（`continue_policy`/`auto_read`/`search_consistency`，P2-4/P2-7/P2-5）、分享分组/多选删除/消息行（`chat_presentation`，P1-4）、消息索引/大纲（`message_index`，P2-2）、文本/TTS 分块（`text_layout`，P2-3）、预设目录/压缩目标档位（`preset_reconcile`/`compaction_plan`，P2-8/P2-9）、导入冲突计划（`import_policy`，P1-3）、DeepSeek 导入/分享流式解析与计划（`deepseek_archive`，P0-3）、**整会话 Markdown/DeepSeek v3 导出（`export_formats`，P1-6）**、**分享图文本计划/分块（`share_render`，P2-1）**、压缩、备份/同步（含 `own_backup`）、图片/语音规则、**Anthropic 工具说明尾部化（G2）**等；时间/事件/输入由适配层传入 |
| `chat-core-ffi` | 30 | 10,364 | 98（90 单测 + 8 集成） | 唯一 UniFFI 出口；`crate-type = ["lib","staticlib","cdylib"]`；Record/Error/对象句柄 + 298 个绑定函数（259 顶层 + 39 对象方法）；旧 `p13_content.rs` 已按域拆成 8 个 FFI 模块（最大 397 行），收尾批次新增 `export_formats.rs`、`share_render.rs`，Round 11 新增 `tool_contract.rs` |
| `uniffi-bindgen` | 2 | 6 | 0 | 绑定生成辅助二进制（`uniffi-bindgen` / `uniffi-bindgen-swift`） |

依赖关系：`chat-core-ffi → chat-core + chat-runtime + thiserror + uniffi`；`chat-runtime → chat-core`。`chat-core-ffi` 的依赖图由 `scripts/check_core_boundaries.py` 检查，禁止网络/JNI/异步运行时 crate。

已删除的旧 crate：`chat-ui`（原 UI/状态混合层）、`android-bridge`（手写 JNI）、`chat-markdown`/`chat-net`/`chat-storage`（未被引用的独立旧 crate；所需纯规则已复制进 `chat-runtime`）。**JNI 清零，无 hand-written JNI。**

## 3. 平台层边界

| 层 | 留在平台实现 | 说明 |
| --- | --- | --- |
| Android UI | Compose + MaterialTheme；`app/src/main/java/com/simplechat/app/ui/**` | 页面、导航、输入、菜单、动效、绘制、无障碍；**没有** Simple_UI/Liquid 依赖 |
| Android 数据 | Room/SQLite、DataStore、文件/SAF、Keystore | `data`、`db`、`service` 等；会话/设置的长期状态由 Rust runtime 持有，平台负责持久化与安全存储 |
| Android 网络 | OkHttp/SSE | 提示词/系统块/记忆/尾部注记与每轮指令顺序、请求计划、工具定义/指令、OpenAI 与 Anthropic 流**负载**解析在 Rust；SSE 行/帧、HTTP 传输、重试与取消/线程切换、采样参数与 DTO 组装在 Kotlin |
| Android 系统 | TTS/AudioTrack、通知/前台服务、分享、权限、剪贴板、时区/语言 | 平台回调与生命周期 |
| iOS（待验收） | SwiftUI、Keychain、PhotosPicker、通知、音频、分享 | 通过生成的 Swift 绑定调用同一 Rust API；参考 `ios/SwiftUISmoke/` 与 [IOS.md](IOS.md) |

## 4. 已迁入 Rust 的规则（概要）

- 模型发现响应解析（`parse_model_listing`，含 data/models/gateway map、上下文/输出窗口、vision/thinking/effort/wire）。
- 设置核心/路由/profile/连接/外观/主题/排版/行为/同步配置校验与编码。
- 会话/消息运行时：发送→流式→取消→持久化→重开恢复，消息树/版本/删除/分叉/回收站规划。
- 请求装配：Anthropic/Responses/OpenAI 请求计划、Anthropic 历史投影（历史只发最终正文；prefix/follow-up 保留工具块）、上下文压缩（候选/切点/分类/摘要/批次状态机）、工具策略/上下文 token、回复时间线、跨对话记忆、标题/提醒/时间上下文。
- 提示词与请求装配（P0-5）：`chat_runtime::prompt_assembly` 统一 system/preset 拆分与 `BAN_ENGLISH_THINKING_PROMPT`、Anthropic 单串 system（保留旧 `appendLine` 换行布局）、OpenAI/Responses 系统块顺序（research → modelSwitch → system → recap）、可发送消息过滤与跨对话记忆（仅最新 user 目标/前缀）、尾部注记分支（仅官方 DeepSeek 的 Anthropic 走 `dateFromReminder`），以及每轮 app 指令顺序与最新 user 前插入位置；本地化模板/时间文本、附件读回与 DTO/采样/工具选择仍留平台。
- 流负载解析：OpenAI `p13_content::decode_payload` 与 Anthropic `p13_content::anthropic_stream`（`message_start/delta`、内容块增量、tool_use/搜索/读链/citations/usage/error；P0-6）；SSE 行/帧与 HTTP 仍由平台负责。
- 工具契约（P0-6）：`chat_runtime::tool_definitions` 统一 wire 名称、英文工具指令、图片/独立联网工具 schema、`clientToolNames` 与运行时工具状态说明；`anthropic_request`/`tool_context` 直接读取，Kotlin `ToolDefinitions.kt` 只缓存 FFI 表供 OpenAI/Responses DTO 与既有调用使用。
- DeepSeek 导入/分享（P0-3）：`p13_content/deepseek_archive/`（`json` 增量 JSON 事件解析 + `plan` 树计划 + `scan` 两遍第一遍/分享预览 + `message` 第二遍草稿 + `share` 链接/标题 + `archive` ZIP 路由，19 单测）；FFI 以 64KB 块喂入三个流式对象（`DeepSeekSessionScanner`/`DeepSeekShareScanner`/`DeepSeekMessageReader`），宿主只做 ZIP/文件/HTTP IO、块切分、图片流式落盘与本地化；峰值内存与归档大小无关（见 [DEEPSEEK-IMPORT.md](DEEPSEEK-IMPORT.md)）。
- 上下文统计（P0-1）与 Chatbox V2/V3 导入（P0-4）：见 [CONTEXT-STATS.md](CONTEXT-STATS.md) 与 [CHATBOX-BACKUP.md](CHATBOX-BACKUP.md)。
- 回合工具策略与可读 URL（P1-1）：`chat_runtime::tool_policy::turn_tool_policy_plan` 一次组合 provider 默认 base、生图/自动搜索/读链路由与可见工具；`public_url`/`web_candidate_urls` 统一 URL 过滤/规范化；FFI `turnToolPolicyPlan`/`publicUrl`/`webCandidateUrls`，Kotlin 只送设置与 intent（见 [TURN-POLICY.md](TURN-POLICY.md)）。
- 错误/预算/计费（P1-2、P2-6）：`chat_core::error_rules`（HTTP 类别、关键词表、降级重试、错误合并/缩写/文案计划、压缩摘要失败分类/输入上限度提取）、`request_budget`（OpenAI/Anthropic 估算与预算 verdict）、`pricing`（缓存/输入/输出单价与钳制）；FFI 在 `net_policy.rs`（含收尾批次 `netCompactionFailurePlan`）；异常→资源映射、DTO 编码、格式化留平台（见 [ERROR-POLICY.md](ERROR-POLICY.md)）。
- 导入冲突/合并（P1-3）：`chat_runtime::p13_content::import_policy::plan_session_import` 输出会话级计划（MERGE/REPLACE_SAME/RENAME/SYNC_APPLY、保护 id、标题唯一化/编号、ID 重映射）；FFI `planSessionImport` 返回 JSON 字符串，Kotlin 只查 DB 事实并执行事务/删除/保护草稿收藏（见 [IMPORT-CONFLICT.md](IMPORT-CONFLICT.md)）。
- 并行批次（P1-4/P2-2/P2-3/P2-8/P2-9）：`chat_presentation`（5 个 `chat*Response`/`chatShareGroupAvailable` 导出）恢复分享分组/多选删除/消息行唯一实现；`message_index`（`messageIndexEntriesPlan`/`messageIndexOutlinePlan`）迁索引/大纲；`text_layout`（`textChunks`/`speechTextChunks`/`TextChunksSession`/`TextChunksAdvance`/`TextLayoutError`）迁文本与 TTS 分块，`messagePage` 留 UI；`preset_catalog.rs`（`presetCatalogDefaults` + 3 record；4 内置/6 退役/6 条默认指纹）迁预设目录；`compactionPlan` 增 `outputTarget`/`detailLevels`/`candidateTokenTotal`/`cutIndexWithTokenCosts` op 承接 P2-9 目标档位/候选 `+8`。详见 [CHAT-PRESENTATION.md](CHAT-PRESENTATION.md)、[MESSAGE-INDEX.md](MESSAGE-INDEX.md)、[TEXT-CHUNKS.md](TEXT-CHUNKS.md)、[PRESETS-COMPACTION.md](PRESETS-COMPACTION.md)。
- 收尾批次（P1-6/P2-1/P1-2 残余）：`p13_content::export_formats` 迁整会话 Markdown 头/消息块/页脚与 DeepSeek v3 manifest/树编号/桥节点/消息 JSON/图片命名/索引（7 导出）；`p13_content::share_render` 迁分享图文本选取、UTF-16 无损分块/公式与代理对保护/是否用 Markdown（2 导出）；`error_rules` 增压缩失败分类与输入上限提取（`netCompactionFailurePlan`）。Kotlin 只留 DB/文件/ZIP/图片 IO、Canvas 渲染、本地化与 DTO；详见 [EXPORT-FORMATS.md](EXPORT-FORMATS.md)、[SHARE-RENDER.md](SHARE-RENDER.md)、[ERROR-POLICY.md](ERROR-POLICY.md) §2.7。**PENDING 5 → 0。**
- 其他：备份/导入字段映射与计划、WebDAV 同步计划/XML/路径/日期、图片请求/响应/路由、语音配置/请求/响应诊断/内置目录/系统音色筛选、生成图引用/附件 token、分享/选中文本、PCM/语音分块等。

## 5. FFI 与构建产物

- **Android**：`libchat_core_ffi.so`（唯一 Rust 原生库，`arm64-v8a` + `x86_64`），由 `crates/chat-core-ffi` 的 `cdylib` 交叉编译；JNA 的 `libjnidispatch.so` 随 JNA AAR 打包。APK 通过 `ndk.abiFilters` 仅保留这两个 ABI。
- **iOS**：`chat-core-ffi` 的 `staticlib` → `arm64-apple-ios`（真机）+ `arm64-apple-ios-sim`（模拟器）→ `XCFramework`；Swift 绑定由 `uniffi-bindgen-swift` 生成。详见 [IOS.md](IOS.md)。
- **生成绑定（入库，不手改）**：`bindings/kotlin/com/simplechat/core/chat_core_ffi.kt`（16,675 行）、`bindings/swift/ChatCoreFFI.swift`（12,332 行）+ `ChatCoreFFIFFI.h`（3,998 行）+ modulemap。当前 **259 顶层导出 / 10 对象（39 方法）/ 35 record / 16 enum（含 5 错误 enum）**。`bash scripts/gen-bindings.sh --check` 校验漂移；`python scripts/check_ios_smoke_contract.py` 校验 iOS 文档/冒烟引用。
- **线程模型**：UniFFI API 同步；移动端调用方切后台线程（Kotlin 现有 `Dispatchers.IO`；iOS 使用后台 Task/队列，勿在主线程做重计算）。
- **错误**：Rust 错误用 `uniffi::Error` 枚举跨语言暴露（如 `CatalogError.InvalidListing` / `MissingCollection`）；UI 文案由平台层本地化。

## 6. 验证（2026-12-31 PENDING 0 收尾批次实测；Kotlin/JVM 与设备回归由 lead 统一执行）

```powershell
# 工作目录：仓库根
cargo test --offline
cargo build --locked --release -p chat-core-ffi
python scripts/check_core_boundaries.py
python scripts/check_native_ui_guards.py
python scripts/check_shared_rule_ownership.py --strict-duplicates
python scripts/check_ios_smoke_contract.py
bash scripts/gen-bindings.sh --check
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:assembleDebug :android-app:assembleDebugAndroidTest --console=plain
.\gradlew.bat :android-app:testDebugUnitTest --no-build-cache --console=plain
```

| 项 | 结果 |
| --- | --- |
| Rust 全工作区 | **887 单元/集成测试全部通过**（core 138、runtime 651、core-ffi 98=90 单测+8 集成；含 Round 11 `tool_contract` 10 项 + FFI 1 项、Round 12 `tool_policy::tool_turn_budget`、Round 15 `resultCharBudget`、Round 16 `image_admission`（G11）1 项、`chat_presentation` 44、`message_index` 36、`text_layout` 15、`preset_reconcile` 9、`compaction_plan` 13、`export_formats` 18、`share_render` 13、`error_rules` 20 等；`cargo test --offline --workspace` 全绿，`artifacts/r23-rust-full.log`；`cargo build --locked --release -p chat-core-ffi` 通过） |
| 核心边界 | `CORE_BOUNDARY_CHECKS_PASSED`（核心源码无时钟/IO/env/网络/线程/随机；正常依赖图 90 包，无网络/JNI/异步运行时） |
| UI/旧路径守卫 | `NATIVE_UI_GUARDS_PASSED`（0 手写 JNI、无 `NativeCore`/`android_bridge`、无 Simple_UI/Liquid、单一 `libchat_core_ffi.so`） |
| 绑定漂移 | `BINDINGS_UP_TO_DATE`（相对 `5b85d2a`：顶层函数 211→259，+48 导出；record 30→35；对象 9→10、方法 38→39、enum 15→16 含 5 错误 enum；收尾批次新增 `export_formats.rs`/`share_render.rs` 共 10 个导出，Round 11 新增 `toolContractPlan`） |
| 归属/IOS 契约 | `SHARED_RULE_OWNERSHIP_CHECKS_PASSED`（360 文件：RUST_WRAPPER 85 / KEEP_PLATFORM 187 / UI_STATE 88 / PENDING 0，冻结 0/0，0 双实现告警，8/8 探针 clear）；`IOS_SMOKE_CONTRACT_PASS`（259 顶层/19 分组、10 对象/39 方法、35 record，smoke 8 声明/8 required/8 binding calls（含 `toolPolicyPlan` G11/G14、`toolContractPlan` G8/G12、`promptPlan` G10）） |
| Android 编译 / APK | `:android-app:compileDebugKotlin`、`:android-app:compileDebugAndroidTestKotlin`、`:android-app:assembleDebug`、`:android-app:assembleDebugAndroidTest` 全部成功 |
| JVM 全量 | **241 suites / 2699 tests，0 failed / 0 errors / 13 skipped**（含 ChatPresentation 66 项、MessageIndex/Outline、TextChunks/StreamingTextChunks、PresetReconcile、ContextCompaction、Round 9 `OpenAiReplayTest` 5 项 FFI 契约 + Rust `prompt_assembly` 12 项、`AgentLoopResilienceTest` G5 完整 content 用例、`RevealGeometryTest` 41 项（整页 fit-scale/上下等高、无侧边栏压暗、投影连续、40% 主题遮罩、全宽搜索上报宽度）、Round 11 `ToolContractUxTest` 12 项 + `ToolContractRebuildTest` 7 项、Round 12 `TurnToolPolicyTest` G14 契约 + Round 16 G11 生图准入、Round 23 工具历史压缩、Round 26 `MemoryReplayStoreTest` 3 项等；收尾批次新增 `ExportFormatsTest` 及 10 个 FFI 契约测试）；Round 32–33 后再跑全量仍 **241 suites / 2699 tests、0 failed / 13 skipped**（`artifacts/r33-jvm-full.log`）；Rust 本轮未改，沿用 887（`artifacts/r23-rust-full.log`）） |
| 设备回归 | API29 模拟器（`SimpleChatShareRendering`）：Round 11 最终构建 **22 套全部通过、140 PASS**（`artifacts/r11-*.log`，23:37–23:47）。Round 12–13 侧滑/投影/底幕改动按用户要求**只跑定向套件**：`navigation` 22 PASS、`composer` 7 PASS、`appearanceMatrix` 5 PASS（`artifacts/r12-navigation.log`、`artifacts/r12-composer.log`、`artifacts/r12-appearanceMatrix.log`，共 34 PASS，每份末尾 `ALL DEVICE REGRESSIONS PASSED`）。**Round 21**（含 G10 记忆回放 + G11 生图准入的 APK）再跑定向：`agentSwitches` 18、`composer` 7、`dataIntegrity` 1、`appearanceMatrix` 5 = **31 PASS**（`artifacts/r21-*.log`，每份末尾 `ALL DEVICE REGRESSIONS PASSED`）；未跑设备全量。**Round 25**（含 G14 轮内压缩 + G10 侧存清理的 APK）定向：`agentSwitches` 18、`composer` 7、`dataIntegrity` 1 = **26 PASS**（`artifacts/r25-*.log`）；改 `ChatScreen` 参数后已重建并安装 `androidTest` APK（`artifacts/r12-androidtest-build.log`），避免新旧接口 `NoSuchMethodError`。说明：该 AVD 默认 ART heap growth limit 16MB，405k 字长文本/多套连续回归会 OOM（基线 `5b85d2a` 同样失败）；验收先 `adb root && adb shell setprop dalvik.vm.heapgrowthlimit 256m`，再 `adb shell stop && adb shell start` 重启 framework 使限制生效。Round 10 曾出现一次 `agentSwitches` 首跑 5s 超时（隔离重跑 18 PASS，`artifacts/r10-agentSwitches-flake.log`）；`RustFlowRegression` 关库竞态修复保留。**Round 32–33** 在 API34 模拟器（`Pixel_8_Pro`，Android 14，3 键导航）验证：深色+黄色壁纸+78% 亚克力下旧版左抽屉开/关帧耗时 p50 73–89ms、卡顿帧 72–94%（30–33/33–38 帧），修复版 p50 34–42ms、卡顿帧 1–13%；开启底部按钮亚克力后 p50 36–44ms、卡顿帧 4–10%（`artifacts/r32-gfx-ab.txt`、`r33-gfx-footer.txt`）；浅/深主题 × 红/蓝/绿/黄壁纸截图无接缝（`r32-*-drawer.png`、`r33-blue-light-footer-acrylic.png`）。按用户要求本轮未跑 Android 设备全量套件；JVM 全量通过。 |
| UI 反馈修正（Round 6–7、Round 10–14） | 侧滑最终为**整页等比缩小到系统栏之间 + 抽屉整块底幕**：Round 11 取消 90% 垂直缩小与上下 5%H 带（全高贴边）；Round 12 中途曾按官方截图做成原尺寸在系统栏内缩（裁剪，已否定）；**最终 Round 12–14**：`cardFitScale = revealFitScale(H, statusBars.top, navigationBars.bottom) ≈ 0.91–0.95`，`scale = 1 − (1−cardFitScale)·p`（整页含内容一起缩小），`translationY = 0`（上下对称间隙，页面垂直居中；Round 14 按用户「上下等高」改为 `gap = max(status, nav)`），`originY = 0.5`；全开时 `pageTop = max(status, nav)`、`pageBottom = H − max(status, nav)`，圆角落在系统栏边界。`RootScreen.rememberHistoryRevealLayers` 提供 `historyBackdrop` → `ChatScreen.historyBackdrop` → `RevealScaffold.startBackdrop`：把抽屉表面（`sidebarBackground` + 壁纸 + 底栏渐变）铺满整个聊天区，画在 underlay 与页面之后；START 时跳过 `revealStripMaskRects` 的根背景遮盖，修复左抽屉底部 x≈920 竖向色差（`artifacts/r12-reveal-fixed2.png`；Round 32 起该底幕升级为**静态全屏玻璃板**：壁纸源 + 与抽屉相同的 `floatingGlassBackground(SIDEBAR)` tint + 底栏渐变一次绘制，underlay 透明，Haze 不再随移动层每帧重算；任意壁纸/深浅主题下系统栏带与抽屉同表面，修复彩色壁纸露亮条与左抽屉卡顿，见 `artifacts/r32-old-yellow-drawer.png` / `r32-yellow-dark-3btn-drawer.png` / `r32-gfx-ab.txt`）。**侧边栏去压暗**：删除 `RevealShade=.30f` 及 `RevealUnderlay`/`RevealEndCornerBackdrop` 的 `drawWithContent` 黑罩，拖动/回弹全程保持原亮度（`r12-reveal-mid2.png`）。**投影连续**：`shadowElevation = revealPageShadowPx(fraction, RevealPageShadow)`（0→12dp），不再只在 `fraction > .995` 才出现（`RevealGeometryTest` 41 项）。保留抽屉侧 28dp 圆角、1dp rim、40% 主题页内遮罩（`RevealForegroundScrimStrength`；浅色白/深色黑，按 `pageColor.luminance()` 选择；平板 END 覆盖层 `.34`）、跟手/阻尼/越界回弹；**全宽搜索抽屉**只上报屏幕内宽度（`revealUnderlayReportedWidthPx`，修复整页左移 14dp / 右侧露底）；**上下文统计**统一按**窗口**占比、恢复旧摘要排版与 hover 裁剪下留白（`artifacts/r11-context-panel3.png`）；**经典输入框** 28dp 同心圆角 + 12dp 等宽内边距（`artifacts/r11-composer.png`）；简洁加号面板无边框/无底色/无分隔线纵向列表、关闭 ✕ 同心。截图：`artifacts/r14-reveal-equal.png`（Round 14 左全开，上下等高）、`r12-reveal-fixed2.png`（上一版）、`r12-reveal-mid2.png`（半开）、`r12-reveal-end.png`（右对照）；`r12-reveal-inset.png`/`r11-reveal-fullheight.png` 为历史 |
| 悬浮控件亚克力 / 底部按钮（Round 33） | 「界面 → 高级选项」矩阵扩为 8 行：新增「侧边栏底部按钮」（`InterfaceControl.SIDEBAR_FOOTER`，id `sidebar_footer`），行内保留**不透明度 / 亚克力 / 主题色**三列，与其他悬浮控件共用 `ControlEffects` 排除集与 `floatingSurface`/`floatingGlassBackground`/`GlassForeground` 路径；默认继承全局效果（空排除集），逐项取消即退回对应行为（取消不透明度→surface alpha 1→实色卡片；取消亚克力→`background(surface)`；全局主题色关闭时主题色列禁用）。`HistoryDrawer` 以 `footerTint` 为底色经 `floatingSurface` 应用不透明度+主题色，再叠亚克力；`needsLiveSurface(SIDEBAR, SIDEBAR_FOOTER)` 共同决定抽屉 Haze 源；图标经 `GlassForeground` 适配对比。不新增持久化字段/Rust 规则（id 走既有 `interface_*_excluded` 字符串集合）。验证：API34 勾/取消不透明度与亚克力、重启后保持、浅/深主题+彩色壁纸对比（`artifacts/r33-advanced-expanded.png`、`r33-footer-opacity-off-crop.png`、`r33-footer-acrylic-off-crop.png`、`r33-yellow-dark-footer-acrylic.png`、`r33-blue-light-footer-acrylic.png`）；全量 JVM 通过（`r33-jvm-full.log`）。 |
| 协议修复 G4/G5（Round 7；G4 Round 9 迁入 Rust） | **G4（Rust 共享层）**：`prompt_assembly::plan` 输出 `reasoningByMessageId`/`sendableAssistantIds`/`missingReasoningIds`/`toolsDisabled`/`replayReasoning`——OpenAI Chat Completions + thinking + tools 回放历史 `reasoning_content`（仅自有非 inherited 思考/持久化 reasoning）；任一实际发送 assistant 缺失 → 本轮禁用全部工具 + banner；非 thinking/无工具/Responses/Anthropic 不发该字段。iOS/Swift 通过现有 `promptPlan` 直接复用（Kotlin 原 `OpenAiReplay.kt` 已删除）。**G5**：Anthropic 同轮工具续写保留 `thinking(+signature) → text → client tool_use` 完整顺序，再发配对 `tool_result`；仍在 Kotlin 网络层（`WebToolLoop*.kt`），Swift 需实现同一契约。测试：Rust `prompt_assembly` 12 项（含 2 项 G4）、JVM `OpenAiReplayTest` 5 项 FFI 契约 + `AgentLoopResilienceTest` G5 1 项。**真实 API key 未实测**（[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.6） |
| 协议修复 G2（Round 8） | Rust `anthropic_request.rs`：工具说明移出 `system`，改由实际 tools 推导并追加到最后一条 user 消息尾部；初始 plan 与 follow-up 一致，工具撤回后说明消失；`system` 在搜索/生图工具开关变化时字节稳定（Rust `anthropic_request` 10 项通过，含 `g2_tool_instructions_move_to_tail_while_system_stays_byte_stable`）。iOS 直接复用 `anthropicRequestPlan`；真实 key 缓存命中收益待验（[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.7） |
| 工具契约 G8/G12（Round 11） | Rust `tool_contract::plan` + FFI `toolContractPlan`：契约分类（legacy/allowed/denied/invalid）、跨对话记忆真实准入（契约允许 ∧ 全局 ∧ 会话 ∧ limit>0）、记忆开关 UI（checked/toggleEnabled/reason）、预取注入计划、损坏契约修复入口与重建安装判定全部共享；Kotlin `ToolContractUx.kt` 归 `RUST_WRAPPER` 仅剩类型/JSON 适配；Swift 直接调同一导出。G12 legacy 仍保持“不冻结、不强制迁移”，损坏契约有修复出口。详见 [TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.8；归属 360 文件 / RUST_WRAPPER 85 / KEEP 187 / UI_STATE 88 / PENDING 0 |
| 轮内工具预算 G14（Round 12/15，部分） | Rust `tool_policy::plan` 的 `op="toolTurnBudget"`（复用现有 `toolPolicyPlan` 导出，不新增绑定）：输入 `windowTokens`/`usedTokens`/`liveToolHistoryTokens`；未知窗口（<=0）保持 allow 且 `resultCharBudget=12000`；否则 `reserve=max(window/10,1024)`、`remaining=max(window-used-live,0)`、`allowTools=remaining>reserve`、`resultCharBudget=clamp((remaining−reserve)×3, 2000, 12000)`、`maxToolCallsThisRound`（0 当工具撤回；否则按 resultCharBudget ≤2k/≤4k/≤8k/>8k 分档 1/2/3/4；未知窗口 4）、`turnResultCharBudget`（`resultCharBudget×2` 钳 4k–24k；未知窗口 null=无上限；Round 19）、`compactToolHistory`/`keepRecentToolResults`（2）/`oldToolResultCharLimit`（300–1200；Round 23：live > max(remaining/2,2048) 时压缩更早工具结果，保留最近 2 条与配对 id/顺序，transcript 记 `tool_history_compacted`）。Kotlin `agentLoop` 接 `turnBudget` 回调（`ToolTurnBudget(allowTools, resultCharBudget, maxToolCallsThisRound)`），本轮最多执行 `min(策略上限, maxToolCallsThisRound)` 个工具调用；整轮累计结果字符预算按 `outcome.message.length` 扣减，耗尽后后续调用不执行（不重写历史），拒绝时撤回全部工具并记 transcript `context_budget`；`resultCharBudget` 写入 `WebResearchSession.resultCharBudget`，`SearchAugmentation.execute` 用它替代固定 12000，`lookupThroughFlash` 截到 `min(4000, budget)`；`ChatViewModelPartsStreamAttempt` 传入 `contextStats.windowTokens/usedTokens` 与 `liveToolHistoryTokens(history)`。测试：Rust `tool_policy` 19 项（含 `resultCharBudget` 断言）、Kotlin `TurnToolPolicyTest`（同一 FFI 断言）；Round 15 仅定向跑这两项。仍不做模型化轮内摘要与真实 key 缓存 A/B（确定性历史压缩已做；压缩后 cache 观测已由既有 `tokens_cache_hit`/`usageCacheHitRatio` 通道提供）；`3 chars/token` 是近似保护（[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.9） |
| 记忆回放 G10（Round 20，部分） | Rust `prompt_assembly::plan` 新增 `memoryHistory:[{messageId,text}]` 与输出 `memoryPrefixes`：历史 user 回放保存的记忆前缀（字节稳定），最新 user 用当前 `memoryText`，空白忽略；旧 `memoryMessageId/memoryPrefix` 保留。Kotlin `MemoryReplayStore`（存储后端 `MemoryReplayStorage`，应用侧为私有 SharedPreferences `memory_replay_v1`，JSON 用 kotlinx.serialization；不进备份/导出/Room）保存每轮记忆，并在删除会话/全部会话/导入替换删除时同步清理；两种请求 builder 传 `memoryHistory`，Anthropic 路径按 `memoryPrefixes` 贴前缀，通用路径用 `promptPlan.messages`；`ContextStats.memoryWeight` 计入最新+回放。测试：Rust `prompt_assembly` 13 项（新增 `memory_history_replays_saved_prefixes_and_keeps_previous_turns_stable`）、Kotlin `PromptAssemblyPlanTest` G10 用例 + `MemoryReplayStoreTest` 3 项（Round 26）；全量 Rust 887 / JVM 241 suites·2699 tests 通过。未验：真实 key `prompt_cache_hit_tokens` A/B；侧存重装丢失回退旧行为（[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.11） |
| 生图契约 G11（Round 16，代码修复；真机/真实 key 未验） | Rust `tool_policy::plan` 新增 op `imageAdmission`（复用 `toolPolicyPlan`，不新增导出）：输入同 `TurnPolicyInput`，输出 `contractAllowed`/`routeAvailable`/`nativeAdapter`/`allowExplicit`（契约 ∧ 路由）/`allowAutoTool`/`allowNativeDirect`（契约 ∧ 原生 Gemini 路由 ∧ 无独立图片 API）/`reason`；`resolve_turn_tool_policy` 的 `native_gemini_turn` 增加 `image_generation_allowed`，契约拒绝时不再直连生图。Kotlin `TurnToolPolicy.imageAdmissionPlan` + `ChatViewModel.explicitImageAdmission`；`ChatScreen` 的 `showImageEntry`/`canSubmitImage` 与 `generateImageImpl`（含重试）均按 `allowExplicit` 拦截（契约拒绝文案 `image_generation_disabled_by_contract`）。测试：Rust `tool_policy` 20 项（含 `image_admission_gates_explicit_auto_and_native_direct_paths`）、Kotlin `TurnToolPolicyTest` G11 用例；全量 Rust 886 / JVM 2692 通过。iOS 调同一 op。未验：真机入口隐藏/banner/重试与真实 key（[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.10） |
| 导航栏沉浸 | `SystemBars` 改显式 `SystemBarStyle.light/dark(TRANSPARENT)` 并在路由/配置/insets/ON_RESUME/焦点变化重施；API29 三键/手势实测通过：浅/深 × 有/无壁纸 × 平板设置单/双栏/聊天/手机均无 `0xE6FFFFFF` 白带，顶栏全宽/壁纸延伸侧栏/右侧大纲覆盖层无回归（64 张 `artifacts/nav33-*.png`，详见 [TABLET-SETTINGS.md](TABLET-SETTINGS.md) §10） |
| iOS | 文档/绑定契约/Swift 冒烟样例已对齐；**未在 Mac 编译/验收**（本机 Windows；由用户在公司 Mac 继续） |

## 7. 已知限制 / 技术债

- **iOS 未验收**：SwiftUI 样例、XCFramework 脚本、Swift 绑定已就绪但未在 Mac 编译/运行；按 [IOS.md](IOS.md) 继续。
- **大文件**：`ChatScreen.kt` 2,314 行、`RevealScaffold.kt` 1,143 行（2 个 >1000 行）；`RootScreen.kt` 876、`ChatViewModel.kt` 787、`InputBar.kt` 623 等共 10 个 >500（见 [FILE-SIZE.md](FILE-SIZE.md)）。
- **API 粒度**：`chat-core-ffi` 298 个绑定函数（259 顶层 + 39 对象方法）中仍有 JSON 字符串 `*_plan`（如 `turnToolPolicyPlan`/`planSessionImport`/`exportMarkdown*Plan`）与 JSON 字符串编码的 typed record 入参；后续可合并为 typed 粗粒度业务 API（不阻塞 iOS 接入）。
- **核心内少量 UI/主题规则**：`thinking_display::should_animate_thinking_expand`（动画/像素阈值）与 `settings_theme` 的壁纸 blur/opacity 钳制仍在 runtime/core；`chat-runtime` 保留 host 驱动状态机（符合当前“规则/长期状态在 Rust”边界）。
- **真机未跑**：API29 模拟器已覆盖 22 套；真机测试/性能与视觉基线、iOS 真机/模拟器均未验证。
- **共享规则欠账：0**（`PENDING 0 / baseline 0`）。仍存在非 PENDING 的已知残留/边界：`net/Provider.kt` 的 `adjustableTopP`/`ReasoningWire.offLevels`/flash-pro 常量；`ChatViewModelPartsCompaction.kt` 的宿主预算/溢出恢复/keepRecentMessages 编排；详见 [SHARED-RULE-OWNERSHIP.md](SHARED-RULE-OWNERSHIP.md) §7.4。**G4 已进 Rust `promptPlan`（Swift 直接复用）、G5 已代码修复（Kotlin 网络层，Swift 需实现同一契约），均见 [TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.6；真实 key 未实测。真正剩余的 iOS 阻断是这些真实 API 验证与 Mac 上尚未进行的编译/验收**，不是 Kotlin 规则迁移。
- **工具链**：`rust-toolchain.toml` 固定 `nightly-2026-12-02`；跨机器（含 Mac）需先安装该 toolchain 与对应 target。
- **无共享 UI 库**：已完全移除 Simple_UI/Liquid 与 `:simple-ui-android` module；Android/iOS 各自原生 UI。
