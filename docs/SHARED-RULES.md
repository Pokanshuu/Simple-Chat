# 共享规则归属审计（Kotlin → Rust）

> 问题来源：Chatbox V3 解析器最初写在 Kotlin，iOS（SwiftUI + Rust 核心）无法复用，随后下沉到 Rust。本文做同一类问题的全仓审计。
>
> **审计快照**：HEAD `2efc289` + 工作区未提交改动，2026-12-31 04:10–04:25（CST）；行数按非空行统计（`Measure-Object -Line`），用于量级比较。审计期间 task-8（复制对话）与 task-13（Chatbox V3）正在并行下沉 Rust，已落到工作区并被本文按“已迁”记录，不重复算作违规。范围：`app/src/main/java/com/simplechat/app/**`，对照 `crates/chat-runtime`、`chat-core`、`chat-core-ffi` 与生成的 `bindings/kotlin/.../chat_core_ffi.kt`（本轮新导出已重新生成）。

> **状态更新（2026-12-31，P0-1 第一阶段已落地）**：上下文统计口径/派生/系统-预设拆分已迁入 Rust：`crates/chat-runtime/src/p13_content/context_stats.rs`（`from_weight`、`system_preset_plan`、`plan`、`derive`，21 条单测）→ `chat-core-ffi` 新增 `context_stats_plan` / `context_stats_derive` / `context_system_preset_plan` / `token_estimate_from_weight`（绑定已重生成，`--check` 通过）。Kotlin `ContextUsage.kt` / `ChatViewModelPartsContextStats.kt` / `ChatModels.kt` / `ContextUsageUi.kt` / `ChatContextStatsStateController.kt` / `TokenEstimate.kt` 只保留输入收集与薄适配（无规则 fallback）；请求构造与统计共用同一 system/preset 拆分导出。`ContextUsageTest` 16 项改为 FFI 契约测试；Rust/JVM 全绿。**剩余边界**（消息权重收集、时间/提示词本地化文本、自动压缩触发编排、压缩估算 `+8`、费用；禁英文提示词常量与 `system_preset_plan` 本体已随 P0-5 迁入 `prompt_assembly`）见 [CONTEXT-STATS.md](CONTEXT-STATS.md) §7 与本文 §3 P0-1。

> **状态更新（2026-12-31，P0-4 已落地）**：Chatbox V3 的 ZIP 布局/入口匹配/文件名百分号解码、资源 `file:` URL/百分号/大小写/分隔符解析，以及 V2 消息树/UUID/时间/标题兜底已迁入 Rust：新增 `p13_content::chatbox_archive`（`plan_archive`/`resolve_resources`，7 单测），扩展 `chatbox_backup_v3`（`createdAt` 兜底 + `pinnedAt`）与 `chatbox_backup`（`plan_session` 映射树 + MD5/name-UUID + 缺失图片计数），FFI 新增 `chatbox_plan_archive` / `chatbox_plan_session` / `chatbox_resolve_resources`（旧 `chatbox_parse_session` 保留兼容；绑定已重生成，`--check` 通过）。Kotlin `ChatboxV3.kt` / `ExternalBackupParsing.kt` / `ExternalBackup.kt` 只做 ZIP/图片 IO、计划解码、本地化兜底标题、`ImportFailure` 汇总与 `Backup*` 组装；`ExternalBackupParsing.buildConversation`/`fallbackSessionId` 与 `ChatboxV3.matches`/`isSessionEntry`/`sessionIdFromEntry` 已删除。**剩余**：`ImportFailure` 归类/计数汇总、单文件 V2 `sessions` 数组提取、图片字节→Attachment、本地化标题/文案；Kotlin 新增测试与 Gradle 编译未在本轮运行（由 lead 统一跑）。详见 [CHATBOX-BACKUP.md](CHATBOX-BACKUP.md) §4.1.1/§4.3/§8 与本文 §3 P0-4。

> **状态更新（2026-12-31，P0-6 已落地）**：Anthropic 流事件负载迁入 `p13_content::anthropic_stream`（`decode_payload`/`error_message`，11 单测；FFI `anthropicStreamDecodePayload`/`anthropicStreamErrorMessage`）；工具声明/英文指令/wire 名称/运行时工具状态说明迁入 `chat_runtime::tool_definitions`（`plan`/`web_tools`/`runtime_instruction`，4 单测，含旧 Kotlin 字符串 SHA-256 逐字 golden 与 schema key 顺序锁定；FFI `toolDefinitionsPlan`/`toolWebTools`/`toolRuntimeInstruction`）。`anthropic_request`/`tool_context` 直接读同一张表，Kotlin 不再向 Rust 传英文文本或工具定义；`ChatApi`/`WebToolLoop`/`SearchAugmentation`/`AgentHarness` 只保留 FFI 适配 getter；`AnthropicStreamParser` 只做 SSE 行/`data:` 前缀/trim 与事件 JSON→`StreamEvent` 映射。`AnthropicRequestBuilder` 只删了文本入参，**历史投影未改**（历史仍只发最终正文；prefix/follow_up 保留工具块；`history_projection_sends_only_final_text...` / `prefix_keeps_current_turn_thinking...` 测试通过）。**剩余**：SSE 行/帧/HTTP 编排与重试、OpenAI/Responses 请求 DTO 组装、`AgentHarness` 工具循环/执行/预算、本地化文案等平台职责。验证：Rust 全工作区 **579 tests**；JVM 全量 **226 suites / 2519 tests**（0 failures，13 skipped；含 `AnthropicStreamParserTest` 25、`ImageToolCallTest` 5、`ToolDefinitionsPlanTest` 3、`AnthropicRequestBuilderTest` 49）；`compileDebugKotlin`/`compileDebugAndroidTestKotlin` 通过；`gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`。详见 [ARCHITECTURE.md](ARCHITECTURE.md) §3/§4/§6 与本文 §3 P0-6。

> **状态更新（2026-12-31，P0-5 已落地）**：提示词与请求装配规则迁入 `chat_runtime::prompt_assembly`：`BAN_ENGLISH_THINKING_PROMPT` 常量（134 字，SHA-256 `a96027d3…`，旧 Kotlin 文本已删）、`system_preset_plan`（从 `context_stats` 移入；不再接收宿主 `banEnglishPrompt`，输出 `banEnglishPrompt`）、`plan`（Anthropic 单串 system 保留旧 `appendLine` 换行布局；OpenAI/Responses 的 research/modelSwitch/system/recap 系统块顺序；可发送消息过滤、仅最新 user 的记忆注入目标/前缀；尾部注记日期/星期/提醒来源分支）、`openai_instructions_plan`（每轮指令固定顺序、空串裁剪、插入最新 user 之前的 `insertIndex`）。FFI 新增 `prompt_plan` / `prompt_instructions_plan`；旧 `context_system_preset_plan` 转调新模块并增加 `banEnglishPrompt` 输出（旧 `banEnglishPrompt` 入参被忽略）。Kotlin `ChatModels` 只委托 system 计划、无 BAN 文本副本；`ChatViewModelPartsRequest` 的 Anthropic system/时间注记/记忆与 OpenAI 系统块/消息过滤/记忆改由 `buildPromptPlan` 输出驱动；`ChatApi.streamChat` 的每轮指令与插入位置改由 `buildOpenAiInstructionsPlan` 驱动；`ContextUsage.kt` 的系统计划适配增加 `banEnglishPrompt` 字段。**未改** `AnthropicRequestBuilder` 历史投影语义、`ChatViewModelPartsStreamAttempt.kt`（OpenAI 尾部注记仍走默认日期/星期）与 P0-6 工具定义边界。**剩余边界**：本地化模板与时间文本、附件读回/用户消息整理（`prepareOutgoingUser` 等）、标题请求生成、OpenAI/Responses 请求 DTO/采样参数/工具选择、SSE/HTTP。详见本文 §3 P0-5 与 [ARCHITECTURE.md](ARCHITECTURE.md)。

> **状态更新（2026-12-31，P0-3 已落地）**：DeepSeek 官方导出导入 + 分享快照解析规则迁入 `chat_runtime::p13_content::deepseek_archive`（目录模块 `json/plan/scan/message/share/archive` + 分块 tests，19 单测）：自研增量 JSON 事件解析器（宿主 64KB 块 feed、普通字符串零拷贝、跳过字段不分配、跨块转义/代理对）、导出两遍流式（`SessionScanner` / `MessageReader`）、分享预览 `ShareScanner` + 分享导入复用 `MessageReader(SHARE)`、树修复/BFS/变体/active/标题/时间/置顶、片段→时间线/引用/状态→BackupMessage 草稿、分享链接/标题/excerpt 回退、ZIP 版本门/索引两形状/排序/缺失对账。FFI 新文件 `deepseek_archive.rs`（lib.rs 仅加一行）：对象 `DeepSeekSessionScanner`/`DeepSeekShareScanner`/`DeepSeekMessageReader`、函数 `deepseekPlanSession`/`deepseekBranchOf`/`deepseekArchivePlan`/`deepseekShareId`、错误 `DeepSeekError→DeepSeekException`。Kotlin `DeepSeekHistory*`/`DeepSeekMessageReader`/`DeepSeekShare` 改为薄适配（`JsonStream` 不再用于 DeepSeek；`ExternalBackup`/`ChatRepositoryImport` 入口不动）；ZIP/文件/HTTP/图片流式落盘/本地化留平台。**性能**：峰值 = 64KB 块 + 当前单条消息 + 完成批 + 宿主当前附件，与会话/归档大小无关；100MB 图片仍流式落盘；80MB 首遍字段只保留 64 字符。详见本文 §3 P0-3、[DEEPSEEK-IMPORT.md](DEEPSEEK-IMPORT.md) 与 [ARCHITECTURE.md](ARCHITECTURE.md)。

## 0. 核心结论

1. **Chatbox V3（P0-4 后规则全部进 Rust）**：`p13_content::chatbox_archive`（布局/入口/资源解析，P0-4 新增）+ `p13_content::chatbox_backup_v3`（线程树/分支/正文/时间/置顶）；FFI `chatboxPlanArchive` / `chatboxV3ParseSession` / `chatboxV3IndexResources` / `chatboxV3ParseCopilots` / `chatboxResolveResources`。`ChatboxV3.kt` 只做 ZIP/JSONL/图片 IO 与 `Backup*` 组装，**不再有布局 gate / `isSessionEntry` / `sessionIdFromEntry` / 时间标题兜底规则**。V2 映射也改为 `chatboxPlanSession`（V3 同构树 + UUID/时间/标题/缺失图片计数），`ExternalBackupParsing.buildConversation`/`fallbackSessionId` 已删。iOS 侧只剩读取 ZIP/图片字节、本地化标题与模型映射（见 [CHATBOX-BACKUP.md](CHATBOX-BACKUP.md) §5）。
2. **复制对话在审计期间已进 Rust**：`p13_content::conversation_duplicate`（1165 行，FFI `conversationDuplicatePlan`），`ConversationDuplicatePlanner.kt` 只剩 227 行 JSON 适配、无 Kotlin fallback；原先它自己重抄了 Rust `active_path_for_projection` 的选子规则，这个重复实现已消除。
3. **上下文统计（P0-1，审计后已落地第一阶段）**：审计时 `computeContextStatsImpl`（约 180 行）、`usedContextSegments`、`ContextStats` 的 ratio/warning/free/segments 派生全在 Kotlin。现已迁入 `p13_content::context_stats`（`plan`/`derive`/`from_weight`；`system_preset_plan` 已随 P0-5 移入 `prompt_assembly`）+ FFI；Kotlin 只收集原始权重/计数并做薄适配，`ContextUsageTest` 以 16 项 FFI 契约锁定。**剩余**：消息/时间/提示词本地化文本与 usage/avg 聚合的输入收集、自动压缩触发编排、压缩估算 `+8`、费用（P2-6）——见 §3 P0-1 与 [CONTEXT-STATS.md](CONTEXT-STATS.md) §7。
4. **其余导入/备份格式仍大面积只在 Kotlin**：自有备份归档（`OwnBackupStream/BackupStream/ChatArchive` 的格式/组装部分；`p13_content::own_backup` 已承担格式规则，Kotlin 余 IO/装配）、DeepSeek 兼容**导出 writer**（`DeepSeekArchive.kt`，P1-6）、导入冲突策略（`prepareConversation`）。DeepSeek 官方导出**导入**与分享快照已随 P0-3 迁入 Rust（`deepseek_archive`），Chatbox V2 消息树映射已随 P0-4 收尾进 Rust。iOS 要互读自有备份导出 writer 与冲突策略仍需补齐 → P1-6/P1-3。
5. **提示词装配、工具契约与 Anthropic 流负载已进 Rust（P0-5/P0-6）**：`composedSystemPrompt`、BAN 英文提示词、Anthropic/OpenAI 系统块顺序、摘要/记忆/尾部注记布局与每轮指令顺序/插入位置已在 `chat_runtime::prompt_assembly`；工具声明/英文指令/wire 名称/运行时说明在 `tool_definitions`，Anthropic 流负载解析在 `p13_content::anthropic_stream`（与 OpenAI `decode_payload` 对称）；**剩余在平台**：本地化模板与时间文本、附件读回/用户消息整理、标题请求生成、OpenAI/Responses 请求 DTO/采样/工具选择、SSE 行/帧/HTTP。
6. **模型能力目录（内置表 + 推导）只在 Kotlin**：`ModelCatalog`/`ModelInfo`/`ModernModelCatalog` 决定上下文窗口、vision/thinking、effort、maxOutput，直接影响统计/压缩/工具；远端 listing 解析在 Rust，但内置表与合并规则不在 → P0-7。
7. **“去 Rust UI”把一批原 Rust 纯规则搬回了 Kotlin**：分享分组/多选删除（`ChatPresentation*`）、分享图文本计划、消息索引/大纲、TTS/文本分块、历史分组、ComposerPolicy、HistorySearchState。UI 状态机回 Compose 是合理的，但其中**行为规则**（分组/删除、分块、索引派生）需要显式分类，不能默认“UI 的东西都留 Kotlin”。
8. **不要过度迁移**：Room/DataStore/文件/Keystore、OkHttp/SSE 帧、TTS/Audio、Compose/SwiftUI 布局与动画、系统分享、资源本地化、图编解码必须留平台；设置/同步/消息树/分叉/压缩/分享导出/请求排序/时间/标题/收藏的规则已在 Rust，Kotlin 只是薄适配。
9. **文档漂移**：`docs/ARCHITECTURE.md` §3 “请求/流解析规则在 Rust”、§4 “分享/选中文本、PCM/语音分块”等表述大于现状（Anthropic 流解析、语音分块、分享渲染计划实际在 Kotlin）。迁移完成后必须同步该文档。

## 1. 判定原则与边界

**先问一句：如果 iOS 要与 Android 行为一致，Swift 是否必须把这套逻辑重写一遍？**
- 是 → `MIGRATE`（共享规则在 Kotlin）；规则应在 `chat-core`/`chat-runtime`，经 UniFFI 暴露，平台只做 IO/UI/本地化。
- 否，平台各自实现且允许差异 → `KEEP-PLATFORM`。
- 规则已在 Rust，Kotlin 仅取参数、调 FFI、映射回实体/UI 模型 → `ALREADY-RUST`（允许少量映射；不要求零 Kotlin）。
- 展示/交互派生，两端可接受不同实现 → `灰色`，必须写明理由；不能把“UI 用”当默认挡箭牌。

**四个可用判据**（同时满足越靠前越应迁移）：
1. **数据契约**：读写文件、备份、请求/响应字节、提示词文本——两端不一致会丢数据或改变模型行为。
2. **行为规则**：过滤/排序/去重/命名/合并/删除/估算/预算/准入——两端不一致会让同一操作得到不同结果。
3. **可测试的纯函数**：输入输出可序列化（JSON plan、字符串、字节）→ 直接进 Rust + Rust 单测。
4. **重复实现**：Android 内部已经出现“真实请求一份 + 统计/预览再抄一份”的条件表达式（如 `resolveTurnToolPolicy`、`usedContextSegments`）→ 必须收敛为 Rust 单一来源。

**反例（不应迁移）**：Compose/SwiftUI 布局与动画、手势/滚动物理、键盘/IME 与焦点、Room/DataStore/File/Keychain、OkHttp/SSE 帧与取消、TTS/AudioTrack、系统分享/通知、资源字符串、图片/文档解码。Rust 核心当前由 `scripts/check_core_boundaries.py` 强制无 IO/时钟/环境/随机，因此时间戳、UUID、本地化文案、文件字节一律由宿主传入。

**审计期间发现的“回迁”清单**（原 Rust `chat_ui::*` → 纯 Kotlin，注释自称 formerly/原 Rust；不是全部都要回迁，但需要明确归类）：

| Kotlin 现状 | 原 Rust | 处置 |
| --- | --- | --- |
| `ui/chat/ChatPresentation*.kt` 的 `chatShareGroups` / `chatDeletionMessageIds` | `chat_ui::chat_presentation` | 行为规则，P1-4 回 Rust；`messageListEntries` 属 UI 派生可留 |
| `ui/chat/ShareRenderPlan.kt` / `ShareRenderBlocks.kt` | `chat_ui::share_render` | 文本分组/分块属输出内容，P2-1 |
| `ui/chat/MessageIndexModel.kt` / `MessageOutline.kt` | `chat_ui::message_index` / `outline` | 索引条目与章节派生，P2-2 |
| `ui/chat/TextLayoutCore.kt` + `SpeechChunks.kt` | `chat_ui::text_layout` | 分块规则 P2-3；`messagePage` 分页可留 |
| `ui/chat/ComposerPolicy.kt` | `chat_ui::composer` | 灰色：IME/focus/语音驱动的按钮可见性，默认留平台 |
| `ui/history/HistoryGrouping.kt` | `chat_ui::history_groups` | 灰色：展示分组，默认留平台（若要求双端一致再回 Rust） |
| `ui/history/HistorySearchState.kt` / `HistorySearchController.kt` | `chat_ui::history_search` | UI 分页状态机，留平台 |
| `ui/chat/ChatLoadingMachine` 等状态机/`ChatJsonSupport.kt` | `chat_ui` 各状态注册表 | UI 状态/测试辅助，留平台 |

## 2. Kotlin → Rust 归属总表

### 2.1 ALREADY-RUST（规则在 Rust；Kotlin 只是适配）

| Kotlin 文件（行数） | 现有 Rust / UniFFI | 留在 Kotlin 的部分 |
| --- | --- | --- |
| `db/MessageTree.kt`(120)、`NativeTree.kt`(193)、`MessageTrashPlanner.kt`(99)、`ConversationForkPlanner.kt`(78) | `chat-core::message_tree`；`p13_content::{message_tree_query,message_trash,conversation_fork}`；FFI `messageTreeQuery`/`messageTrashPlan*`/`conversationForkPlan`/`treeIndices` | 实体骨架/类型映射 |
| `data/ConversationDuplicatePlanner.kt`(227)、`ChatRepositoryDuplicate.kt`(136)（本轮迁） | `p13_content::conversation_duplicate`；FFI `conversationDuplicatePlan` | Room 事务、壁纸文件复制、附件引用行（无 fallback） |
| `data/import/ChatboxV3.kt`(264)（P0-4 后） | `p13_content::chatbox_archive`（布局/入口/资源解析）+ `chatbox_backup_v3`；FFI `chatboxPlanArchive/chatboxResolveResources/chatboxV3ParseSession/IndexResources/ParseCopilots` | ZIP/JSONL/图片 IO、计划 DTO 解码、`Backup*` 组装、本地化兜底标题、`ImportFailure` 归类（见 P0-4） |
| `data/import/ExternalBackupParsing.kt`(268)（P0-4 后） | `chatbox_backup::plan_session`（V2 映射树/UUID/时间/标题）+ `chatbox_archive::resolve_resources`；FFI `chatboxPlanSession/chatboxResolveResources/chatboxParseCopilots/chatboxIndexResources/chatboxImageKeys` | 计划解码、附件映射、`Backup*` 组装、缺失图片计数汇总；图片字节→Attachment（无映射规则 fallback） |
| `data/import/ExternalBackup.kt` | 路由/错误分支来自 `chatboxPlanArchive` | 自有归档识别、manifest 读取/格式错误文案、单文件 V2 `sessions` 提取、DeepSeek 分支 |
| `data/import/DeepSeekHistory*.kt`、`DeepSeekMessageReader.kt`、`DeepSeekShare.kt`（P0-3 后） | `p13_content::deepseek_archive`（`json/plan/scan/message/share/archive`）；FFI `DeepSeekSessionScanner`/`DeepSeekShareScanner`/`DeepSeekMessageReader` + `deepseekPlanSession`/`deepseekBranchOf`/`deepseekArchivePlan`/`deepseekShareId` | ZIP/文件/HTTP/取消/进度、64KB 块切分（代理对不跨块）、图片字节流式落盘、DTO 解码、本地化错误文案、`ImportSession`/`BackupMessage` 组装（见 [DEEPSEEK-IMPORT.md](DEEPSEEK-IMPORT.md)） |
| `ui/chat/RequestOrdering.kt`(116) | `request_ordering`；FFI `requestOrderingPlan` | UiMessage↔JSON、id 回映射 |
| `ui/chat/RequestContent.kt`(147)、`ui/chat/MessageEditing.kt`(104) | `user_content`、`attachment_tokens`、`message_editing`、`generated_image_reference`；FFI `userContentJson`/`attachmentTokenSummary`/`message*` | 对象映射、live tool history 拼 JSON |
| `ui/chat/AnthropicRequestBuilder*.kt`(147+172)（P0-6 后） | `anthropic_request`/`anthropic_content`/`anthropic_turns`/`anthropic_sampling` + `tool_definitions`；FFI `anthropic*Plan` | 入参 DTO（历史投影/装配/工具选择/工具文本都在 Rust）；不再传工具文本/定义 |
| `ui/chat/RequestOverheadEstimate.kt`、`ui/chat/TurnToolPolicy.kt`（P0-6 后） | `tool_context`/`tool_policy` + `tool_definitions`；FFI `toolContextPlan`/`toolPolicyPlan`/`toolRuntimeInstruction` | 收集 policy/路由/消息输入、DTO 映射；不再传工具定义/说明 |
| `net/anthropic/AnthropicStreamParser.kt`(P0-6 后) | `p13_content::anthropic_stream`；FFI `anthropicStreamDecodePayload`/`anthropicStreamErrorMessage` | SSE 行/`data:` 前缀/trim 与事件 JSON→`StreamEvent` 映射、HTTP 重试（`AnthropicApi`） |
| `net/ChatApi.kt`（工具定义/指令段）、`net/WebToolLoop.kt`（定义/指令段）、`net/SearchAugmentation.kt`（wire names）、`net/AgentHarness.kt`（运行说明/注册名）(P0-6 后) | `tool_definitions`；FFI `toolDefinitionsPlan`/`toolWebTools`/`toolRuntimeInstruction` | 请求 DTO 组装、工具循环/执行/预算、Agent 状态机、HTTP；`ToolDefinitions.kt` 只缓存 FFI 表 |
| `ui/chat/ChatModels.kt`（system/preset/BAN）、`ui/chat/ChatViewModelPartsRequest.kt`（系统块/摘要/记忆/尾部注记分支）、`net/ChatApi.kt`（每轮指令顺序/插入位置）、`ui/chat/ContextUsage.kt`（system 计划适配，P0-5 后） | `prompt_assembly`（`system_preset_plan`/`plan`/`openai_instructions_plan`）+ `tool_definitions`；FFI `contextSystemPresetPlan`/`promptPlan`/`promptInstructionsPlan` | 本地化模板（recap intro、model switch、head context、时间注记文本）、附件读回/用户消息整理、标题请求生成；BAN 文本无 Kotlin 副本 |
| `ui/chat/ContextCompaction.kt`(326)、`data/CompactionCheckpoint.kt`(71) | `p13_content::compaction_plan`、`p13_sync::context_compaction_thresholds`；FFI `compactionPlan`/`contextCompact*`/`compactionFingerprint` | 阈值包装、prompt 资源、网络批处理、`hasCompactableHistory` 组合 |
| `data/TimeContext.kt`(116)、`data/LatestReminder.kt`(99) | `time_context`、`latest_reminder`；FFI `timeContext*`/`latestReminder*` | 时区/本地化片段、时钟 |
| `data/ConversationTitle.kt`(154)、`data/AgentSession.kt`(148)、`data/Favorites.kt`(84) | `conversation_title(_plan)`、`agent_session(_plan)`、`p13_content::favorite_content`；对应 FFI | 资源文案、映射 |
| `data/Backup.kt`(357，部分) | `p13_content::backup_import`；FFI `backupUniqueCopyTitle`/`backupFresh*` | 模型、`restorable`/`ImportMode`（P1-3） |
| `data/ChatRepositoryParts/ChatRepositoryShared.kt`(141，部分) | `p13_content::preset_reconcile`；FFI `presetReconcilePlan/Fingerprint`；`repositoryDraftForStorage/repositoryTitleForStorage` | 内置预设目录/退役指纹（P2-8）、Room 门面 |
| `data/SettingsStore*.kt`（120+313+281+85+346+170） | `settings_decode/plan/routing/profiles/theme/behavior/connection...`；FFI `SettingsCore`、`planSettings`、`settingsModelIds*` | DataStore、SecretBox、资源、补丁 apply、profile 命名（P1-5） |
| `net/Provider.kt` 的端点/路由函数（部分） | `settings_routing`/`endpoint_rules`/`api_endpoint_rules`；FFI `apiStyleResolve`/`isOfficial*`/`effectiveModelId`/`chatCompletionsUrl` 等 | **模型能力目录/推导仍 Kotlin（P0-7）** |
| `net/RemoteModelCatalog.kt`(56) | `chat-core::model_catalog`；FFI `parseModelListing` | 字段映射 |
| `net/WebDavXml.kt`(67)、`data/sync/SyncModels.kt`(247，部分) | `p13_sync::webdav_rules/sync_plan`；FFI `dav*`/`syncPlan` | DAV HTTP、本地 checkpoint/存储、协调重试 |
| `net/ImageGenerationApi.kt`(313，部分)、`data/ApiImage.kt`(202) | `api_image`、`image_request`/`image_response`/`image_listing`；FFI `imageRequestPlan`/`imageResponse`/`imageModelListingPlan`/`apiImage*` | HTTP/重试、转码、缓存 |
| `net/AgentHarness.kt`(322，部分)、`net/ImageGenerationIntent.kt`(62) | `image_intent`/`search_route`/`web_search_state`/`agent_session_plan`；FFI `imageIntentPlan`/`agentSearchRouteResolve`/`webSearchStatePlan` | 网络编排、工具注册表、工具文本（P0-6） |
| `ui/chat/TurnToolPolicy.kt` 的 `runtimeState`（该文件唯一的 Rust 委派） | `tool_policy`；FFI `toolPolicyPlan` | 整轮策略组合仍在 Kotlin（P1-1）；`SearchConsistency.kt` 单独见 P2-5 |
| `ui/chat/Chat*StateController.kt`（9 个，`p13_states` 后端） | `p13_states::chat_*`；FFI `chat*Restore/Dispatch` | Compose snapshot 持有 |
| `ui/chat/SpeechOutputParts/SpeechOutputPcm.kt`(112)、`SpeechVoices.kt`、`data/Voice*` 部分 | `p13_voice`；FFI `speechPrepareForSpeech`/`speech*`/`voice*`/`voiceCatalog` 等 | AudioTrack/TTS 播放、HTTP |
| `ui/chat/ShareExport.kt`(400) | `chat-core::share_export`；FFI `shareMarkdown`/`sharePlainText`/`shareFileName` | DTO、UTF-16 边界适配（平台边界，保留） |
| `data/TokenEstimate.kt`(51) | `p13_content::token_weight` + `context_stats::from_weight`；FFI `tokenWeight` / `tokenEstimateFromWeight` | `format` 展示格式（平台） |
| `ui/chat/ContextUsage.kt`、`ChatViewModelPartsContextStats.kt`、`ChatModels.kt`（`ContextStats` 派生；`composedSystemPrompt`/`enabledPresetContents` 已随 P0-5 改走 `prompt_assembly`）、`ContextUsageUi.kt`（`usedForGroup`）、`ChatContextStatsStateController.kt`（P0-1） | `p13_content::context_stats` + `prompt_assembly`；FFI `contextStatsPlan` / `contextStatsDerive` / `contextSystemPresetPlan` | 消息权重缓存、本地化文本、usage/avg 聚合、自动压缩触发编排、UI 颜色/文案（见 [CONTEXT-STATS.md](CONTEXT-STATS.md)） |

### 2.2 MIGRATE（共享规则仍在 Kotlin，详见 §3）

P0：上下文统计口径（P0-1，第一阶段已迁入 Rust，剩余边界见 §3）；自有备份/归档格式（P0-2）；~~DeepSeek 导出/分享（P0-3）~~（已迁入 Rust，见 §3）；~~Chatbox V3 布局+V2 映射（P0-4）~~（已迁入 Rust，见 §3）；~~提示词/请求装配（P0-5）~~（已迁入 Rust，见 §3）；~~Anthropic 流解析 + 工具声明/指令（P0-6）~~（已迁入 Rust，见 §3）；模型能力目录（P0-7）。
P1：工具/请求路由组合（P1-1）；错误分类/重试 + 预算（P1-2）；导入冲突策略（P1-3）；分享分组/多选删除（P1-4）；设置默认命名（P1-5）；导出文稿/DeepSeek 导出（P1-6）。
P2：分享图文本计划、消息索引/大纲、文本/TTS 分块、ContinuePolicy、SearchConsistency、Pricing、AutoReadAloud、内置预设目录、压缩输出目标预算、新建会话默认标题（P2-1…10）。

### 2.3 灰色（必须说明归属理由）

| 文件（行数） | 判定 | 理由 |
| --- | --- | --- |
| `ui/history/HistoryGrouping.kt`(393) | 默认 KEEP，可回 Rust | 纯展示分组（pinned→PINNED，固定 24h 桶：<1d/<2d/<7d/其余），非本地日历；两端展示允许不同。若要严格一致或改本地日历，Rust 纯函数成本 S。 |
| `ui/history/HistorySearchState.kt`(359)+`HistorySearchController.kt`(239) | KEEP | 查询/分页/代际状态机，属 UI 交互；hits 与 DB 读在平台。 |
| 历史搜索 SQL：`ChatDao.kt:69-102`、`ChatRepositoryConversations.kt:50-74` | KEEP（需契约测试） | LIKE ESCAPE `!`、ASCII 大小写不敏感、标题+正文、inactive/reasoning 开关、100/页均是“匹配语义”；DB 查询平台实现，iOS 必须用相同 fixture 验收，避免 LIKE 转义/大小写差异。 |
| `ui/chat/ComposerPolicy.kt`(63) | KEEP（可回 Rust） | 由 IME/焦点/录音/行数决定按钮可见性与主按钮；平台交互策略，iOS 仍需按自身输入法实现；成本 S，若出现行为不一致再收拢。 |
| `ui/chat/ContextUsageTracker.kt`(114) | KEEP | 流式回合/记忆注入的 Compose snapshot 生命周期状态，不是统计口径；口径见 P0-1。 |
| `ui/chat/ChatPresentation*` 的 `messageListEntries`、`TextLayoutCore.messagePage`、`SearchSnippet.kt`(47) | KEEP | 行/分页/摘要片段的展示派生；与数据正确性无关。 |
| `data/import/ImageSize.kt`(90)、`DocxText.kt`(42)、`data/import/JsonStream.kt`(272) | KEEP（JsonStream 见 P0-2/3 备注） | 图片尺寸嗅探、docx 纯文本、通用流式 JSON 词法：属解码/IO 工具。格式规则（字段/树/命名）迁移后，这些工具留在平台可接受；iOS 可用 ImageIO/自研。 |

### 2.4 KEEP-PLATFORM（明确不迁，防止“全仓进 Rust”）

- **Compose/SwiftUI/交互**：`ChatScreen*`、`Input*`、`MessageList*`、`RevealScaffold`、`Scroll*`、`Selection*`、`MessageShare*`、`SettingsScreen*` 的布局/动画/手势/可访问性，以及所有 `*Machine`/`*Controller` UI 状态机（含 `Chat*StateController` 的 Compose snapshot）。两端 UI 不同，不要求像素/动画一致。
- **Room/SQLite/DataStore/文件/Keystore**：`db/AppDatabase.kt`、`ChatDao*`、`FavoriteDao`、`SettingsStore` 的 `applyPatch`、`AttachmentFiles`、`WallpaperFiles`、`SecretBox`、`SyncStore`、`ExportFiles`、`MessageExport.restoreExportMessage`（BLOB 分块重组）、`ChatArchive` 的 ZIP 读写。
- **网络传输**：`SseClient`、`SseLineParser` 的行/帧切分、`StreamingRequestBody`、`ChatApi`/`ResponsesApi` DTO 序列化、`WebDavClient`、`DeepSeekShare.download`、`ImageGenerationApi` 的 HTTP/重试、`AgentHarness`/`WebToolLoop` 的编排与超时/退避；SSE 行解析不是规则，但**负载语义**是（P0-6）。
- **系统能力**：TTS/AudioTrack（`SpeechOutput*`、`DeepSeekTts`、`VoiceTtsClient`、`VoiceInput`）、`ShareComposeRenderer`/`MessageShareImages`/`MessageShareFiles`、通知/前台服务、剪贴板、权限、`CustomFont`、`LocaleHelper`。
- **平台格式化/资源**：strings 资源与 `Res`、`TokenEstimate.format`、`Pricing.format`、日期/时区本地化片段（`TimeContext` 的日期/星期/时刻）、`ImageSize`/`AttachmentImport` 的图片解码压缩/EXIF/PDF。

## 3. 违规清单（MIGRATE，按优先级）

> 约定：**难度** S（<半天）/ M（1–2 天）/ L（>2 天，含流式/大格式/多协议）；每项迁完必须删除 Kotlin 实现与重复测试，只留 FFI 适配与平台测试。Rust 侧无 IO/时钟/随机，时间、UUID、本地化模板、文件字节由宿主传。

### P0（iOS 核心体验 / 新功能 / 数据契约）

**P0-1 上下文统计口径与自动压缩判定（≈350 行 Kotlin 规则）——第一阶段已落地（2026-12-31）**
- **状态**：已迁入 `crates/chat-runtime/src/p13_content/context_stats.rs`（`from_weight` / `plan` / `derive`，19 单测；`system_preset_plan` 已随 P0-5 移入 `prompt_assembly`，对应 2 单测一并迁移）；`chat-core-ffi` 新增 `context_stats_plan`、`context_stats_derive`、`context_system_preset_plan`、`token_estimate_from_weight`，绑定重生成且 `--check` 通过。`ContextUsage.kt`、`ChatViewModelPartsContextStats.kt`、`ChatModels.kt`、`ContextUsageUi.kt`、`ChatContextStatsStateController.kt`、`TokenEstimate.kt` 只做输入收集/FFI 薄适配（无规则 fallback）；快照 `chat_context_stats_state` 仍只存 base 字段，恢复后 `context_stats_derive` 重算一次并缓存。`ContextUsageTest` 16 项改为 FFI 契约测试（原 12 项语义全部保留 + 新增 plan/derive/快照/缓存/null 契约）；Rust `-p chat-runtime` 384、`-p chat-core-ffi` 62、全量 JVM 225 suites / 2507 tests（0 failures，13 skipped）全绿；`compileDebugKotlin` / `compileDebugAndroidTestKotlin` 通过；未操作设备。
- **仍在 Kotlin（剩余边界）**：① 输入收集（消息扫描与权重缓存、`orderedOutgoingMessages`、图像/模型切换/时间注记与本地化文本、usage/avg/thinking 聚合、工具/附件既有 Rust 估算的入参整理）；② 文本权重 `TokenEstimate.weight` → `tokenWeight` FFI 后把原始权重交给 Rust；③ 自动压缩触发编排（arming/compacting/switching/会话代数/`hasCompactableHistory` 组合，行为未改；`hasCompactableHistory` 依赖 Rust `compactionPlan` + `contextCompactRecentTokenBudget`）；④ `ChatViewModelPartsCompaction.kt:111` 的候选消息 `+8`（P2-9 压缩预算，与 stats 同值但仍是第二处字面量）；⑤ 费用 `usageCost`（P2-6）与 `TokenEstimate.format`。`BAN_ENGLISH_THINKING_PROMPT` 与 `system_preset_plan` 已随 P0-5 迁入 `prompt_assembly`，不再留 Kotlin。详见 [CONTEXT-STATS.md](CONTEXT-STATS.md) §7。
- **原审计证据（历史）**：`ui/chat/ChatViewModelPartsContextStats.kt:96-279` `computeContextStatsImpl`、`ContextUsage.kt:84-109` `usedContextSegments`、`ChatModels.kt:240-313` 派生、`data/TokenEstimate.kt:29-35` 取整；`p13_states::chat_context_stats_state` 仅存快照。
- **方案（已执行）**：`p13_content::context_stats` `plan`（原始权重/计数 → 完整 ContextStats JSON）、`derive`（base → 派生，供快照恢复与直接构造缓存）、`system_preset_plan`（请求/预览/统计共用的预设拆分与系统拼装）；FFI 4 个导出。行为与原 Kotlin 逐项一致：百分比截断、`+8`/消息、预留不进 used、分组按 token 降序/同值展示顺序、cache-hit 0 命中为 null。
- **测试**：Rust context_stats 19 项（工具/预留/阈值/usage/分组/derive/0 边界/null 语义；预设拆分 2 项随 P0-5 迁至 `prompt_assembly`）+ FFI 1 项 + JVM `ContextUsageTest` 16 项 + 回归 `BanEnglishThinkingTest`/`TokenEstimateTest`/`ContextCompactionTest`/`RequestOverheadEstimateTest`/`CompactionCostTest`/`RequestContentTest`/`ConversationDuplicatePlannerTest`；`gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`；`check_core_boundaries.py` 通过。

**P0-2 自有备份 JSON / ZIP 归档格式（导入 + 导出）**
- 证据：`data/import/OwnBackupStream.kt:142-197`（`format`/`version` 门、顶层字段、presets/favoriteFolders/favorites）、`:61-134`（会话/消息/attachment 映射，图片 data 落盘决策）；`data/BackupStream.kt:14-58`（导出 JSON 的字段布局与流式写出）；`data/archive/ChatArchive.kt:101-162`（manifest、`backup.json`、文稿命名）；`data/import/ExternalBackup.kt:179-186` `readOwnArchive`、`:138-166` 单文件路由；`data/Backup.kt:286-360`（`restorable` 286-287、`ImportMode` 294-320、`uniqueCopyTitle/withFreshIds` 部分已 Rust）。Rust 目前只有 `backup_import` 的标题/引用重映射，无自有备份 schema。
- 为什么 iOS：自有备份是跨端迁移/恢复通道；iOS 必须读 Android 的 JSON/ZIP 并能写出 Android 能读的备份，字段、版本门、缺省值、附件 data/path、归档 manifest 必须逐字节语义一致。Swift 重写 = 必然漂移。
- 方案：`p13_content::own_backup`。导入：`parse_session_plan(session_json) -> Plan`（header + messages + attachments 描述：是否图片/是否落盘/文件名规则；宿主负责字节与 UUID），`parse_backup_header(json) -> {format, version, sessionCount, presets...}`；导出：Rust 提供 `backup_document_plan` 或逐会话 JSON 片段，宿主流式写 IO。FFI：`ownBackupSessionPlan`、`ownBackupManifest` 等 JSON plan。
- 难度 **L**；风险：旧备份兼容（未知字段/缺省）、pretty-print 与字段顺序、图片内联/落盘双形态、流式内存。测试：保留现有 `BackupCompatibilityRegression` fixture；新增 Android↔Rust 双向 golden、版本门、超大附件流式、空会话/坏 JSON 失败分类。

**P0-3 DeepSeek 官方导出包导入 + 分享快照解析 —— 已落地（2026-12-31）**
- **状态**：新增 `crates/chat-runtime/src/p13_content/deepseek_archive/`（`mod.rs` + `json.rs` / `plan.rs` / `scan.rs` / `message.rs` / `share.rs` / `archive.rs` + `tests/json_tests.rs`、`tests/rules_tests.rs`，19 单测）：
  - `json.rs`：增量 JSON 事件解析器（64KB 块 feed；普通字符串 `&str` 零拷贝、跳过字段不分配；跨块转义/`\uXXXX`/代理对；保留旧 `JsonStream` 的尾逗号与原始控制字符宽松行为）。
  - `plan.rs`：树修复（断链/环只断阻止到根的边，保留孤儿/环分支）、全树 BFS（父先子、兄弟 id 升序）、variantIndex、active 分支、标题回退（24 UTF-16 单元、32 候选头上限）、pinnedAt=updatedAt、秒/RFC3339 时间、branch_of。
  - `scan.rs`：`SessionScanner`（导出第一遍：header 6 标量 + 轻量骨架 + REQUEST 开头 ≤64 UTF-16 单元）与 `ShareScanner`（分享预览：code/biz_code/标题/轻量消息/files 计数 → 标题/excerpt/tree plan 一次产出）。
  - `message.rs`：`MessageReader`（EXPORT/SHARE）逐消息解析片段（REQUEST/RESPONSE/TEMPLATE_RESPONSE 拼接、THINK 耗时、FILE 图片 ref、TOOL_SEARCH/IMAGE_SEARCH/OPEN/FIND/READ_LINK、时间线延迟初始化、`[reference:N]` 清理与 Citation、状态/停止原因/时间映射）→ BackupMessage 草稿（图片 ref 交宿主解析）；`DeepSeekError` 风格 `MessageError{Parse,ShareUnavailable}`。
  - `share.rs`：`share_id_from_link`（`url` crate 复刻 OkHttp：仅 https chat.deepseek.com:443、无凭据、percent-decoded path、`/share/<id>`、`[A-Za-z0-9_-]{1,128}`）；标题/excerpt/first prompt 规则。
  - `archive.rs`：`archive_plan_json`（manifest 版本门/损坏缺失兜底、会话条目谓词、索引数组/`sessions` 两形状、损坏索引 verified=false、排序/缺失对账/expected；保留 `detect` 与 `open` 对“合法但缺版本字段 manifest”的不对称旧行为）。
- **FFI**：新文件 `crates/chat-core-ffi/src/deepseek_archive.rs`（`lib.rs` 仅加 `pub mod deepseek_archive;`）：对象 `DeepSeekSessionScanner`（feed/finish）、`DeepSeekShareScanner`（feed/finish(shareId,fallbackTitle,now)）、`DeepSeekMessageReader`（new(mode,planJson,sessionId)/feed/finish）；函数 `deepseekPlanSession`、`deepseekBranchOf`、`deepseekArchivePlan`、`deepseekShareId`；错误 `DeepSeekError{Parse,ShareUnavailable,ShareNoText}` → Kotlin `DeepSeekException`。绑定已重生成，`--check` → `BINDINGS_UP_TO_DATE`。
- **Kotlin 边界（薄适配）**：`DeepSeekHistoryScan.kt`（scanner FFI + 64KB 块）、`DeepSeekHistoryPlan.kt`（plan FFI 解码）、`DeepSeekMessageReader.kt`（reader FFI 批量草稿 + suspend 回调）、`DeepSeekHistoryMessage.kt`（`DeepSeek*Dto` + draft→BackupMessage/Attachment 组装）、`DeepSeekHistoryIo.kt`（`readBounded`/`readDeepSeekChunks`/图片上限；不拆 UTF-16 代理对）、`DeepSeekHistoryOpen.kt`（ZIP 条目/manifest/索引文本 → `deepseekArchivePlan`，状态码→现有本地化异常/null，组装流）、`DeepSeekHistory.kt`（两遍流式驱动/进度/取消/图片 `readImage` 流式落盘不变；`SessionScan/SessionPlan/LightMessage/ImageRef` 薄模型；`branchOf` FFI）、`DeepSeekShare.kt`（HTTP 下载/size/状态码文案、`idFromLink`→FFI、预览 scanner→现有文案、ShareStream→reader）。旧 `planDeepSeekSession`/`deepSeekBranchOf`/`scanDeepSeekSession`/`readDeepSeekMessage`/`toDeepSeekBackupMessage`/`readLight`/`walk`/`readIndex` 规则实现与 `ParsedMessage` 已删除。`JsonStream.kt` 仍供 OwnBackup 等使用，DeepSeek 不再使用。
- **性能/内存**：以 Rust 增量事件流替代旧 Kotlin `JsonStream` + Kotlin 规则层；第一遍不物化正文（80MB 级 REQUEST 只留 64 字符），第二遍消息闭合即输出草稿、按块背压写库，图片保持 100MB 流式落盘；峰值 = 64KB 块 + 当前单条消息 + 完成批 + 宿主当前附件，与归档/会话大小无关；草稿 JSON 仍多一次正文转义/解码（残余，见 DEEPSEEK-IMPORT §3/§7）。
- **验证**：`cargo test --offline -p chat-runtime --lib deepseek_archive` → **19 passed**；`-p chat-core-ffi --lib deepseek_archive` → **1 passed**；全工作区 **637 passed**（core 99、runtime 459、core-ffi 71 单测 + 8 集成）。`gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`（相对基线 `cb5a55d`：顶层函数 +4、+3 个 UniFFI 对象/6 方法、`DeepSeekException`）。Kotlin 测试改为 FFI/流式草稿断言（`DeepSeekHistoryTest`/`DeepSeekMemoryTest`/`DeepSeekShareTest`；`DeepSeekArchiveTest` 闭环保持）。lead 统一验证：`:android-app:compileDebugKotlin` / `compileDebugAndroidTestKotlin` 成功；全量 JVM **233 suites / 2613 tests，0 failures / 13 skipped**（DeepSeek/Backup 定向测试 + 全量均全绿）；设备回归由 lead 按计划收尾。证据：`artifacts/p03-deepseek-verify/`。
- **残余风险**：Rust 增量解析器为新核心代码（已做逐字符切块/转义/代理对/大字段测试，未接 fuzz/GB 级基准）；UTF-16 截断遇孤立代理对时 Rust 丢弃不完整字符（非法 JSON/输出边界）；索引整段文本交 Rust（O(index) 内存，对账固有）；分享导入第二遍也校验 code/biz_code；草稿 JSON 复制可后续改 typed Record；`DeepSeekArchive.kt` 导出 writer 仍 Kotlin（P1-6）；`scripts/shared-rule-ownership.tsv` 的 DeepSeek 行需重分类（文件保留为薄适配，避免 stale-row）。
- **原审计证据（历史）**：`data/import/DeepSeekHistoryPlan.kt:9-129` `planDeepSeekSession`（断链/环修复、全树 BFS、同父 variantIndex、active 选择、24 字标题兜底、`pinnedAt=updatedAt`、时间兜底）+ `deepSeekBranchOf`；`DeepSeekHistoryScan.kt:24-88`；`DeepSeekMessageReader.kt:9-180`（content/reasoning/status/timeline/citations/web sources 映射）；`DeepSeekHistory.kt:320-338`（`planSession`/`toBackupMessage`）；`DeepSeekHistoryOpen.kt:19-129`（版本/索引/会话入口识别）；`DeepSeekShare.kt:34-41` `idFromLink`、`:88-113` 标题回退、`:116-178` 分享信封解析。Rust 原无 DeepSeek 归档模块。

**P0-4 Chatbox 导入收尾：V3 ZIP 布局规则 + V2 消息树映射 —— 已落地（2026-12-31）**
- **状态**：新增 `p13_content::chatbox_archive`（`plan_archive` 路由/版本-layout 标签/条目归类/V3 会话入口与百分号解码 hint；`resolve_resources` 精确优先 + `file:` URL/百分号/分隔符/后缀/ASCII 大小写容错；7 单测）。`chatbox_backup_v3::parse_session` 输出 resolved `createdAt` + `pinnedAt`（`title=null` 仍表示宿主本地化兜底）。`chatbox_backup::plan_session` 输出 V3 同构 V2 映射树（UUID 兜底 = 内置 MD5 + UUID v3 bits，复刻 Kotlin `List<JsonObject>.toString()` 的 `", "` 元素分隔、key 顺序/数字字面量/转义；线性父子链、`variantIndex=0`、`active=true`、min/max 时间、标题可空契约、`missingImageCount`）。FFI 新增 `chatbox_plan_archive`、`chatbox_plan_session`、`chatbox_resolve_resources`；旧 `chatbox_parse_session` 形状/语义保留兼容（Kotlin 生产路径已切换）。Kotlin：`ChatboxV3.matches`/`isSessionEntry`/`sessionIdFromEntry`、`ExternalBackupParsing.buildConversation`/`fallbackSessionId`/`parseSessionPlan` 已删；`ExternalBackup` 扫描 `sessions/*` 与 V3 版本/layout 报错改由 `chatboxPlanArchive` 驱动；资源读取统一走 `chatboxResolveResources`。
- **仍在 Kotlin（剩余边界）**：ZIP/JSONL/图片字节 IO；图片字节→`Attachment`（MIME 校正/落盘/base64/命名）；`ImportFailure` 的 `UNREADABLE`/`EMPTY` 归类、`expected`/`droppedImages` 汇总与 `BackupFile` 组装；单文件 V2 的 `root["sessions"]` 数组提取；本地化兜底标题与错误文案（`ImportNaming`/`Res.strings`）；资源索引/Copilot/计划 DTO 的 JSON 解码。**V2 EMPTY 失败行**在源 id 缺失时 `reference` 由旧 null 改为解析后的兜底 id（与 V3 一致，仅报告展示差异）。**重复 ZIP 同名会话条目**现在按名字只读一个（旧逐个遍历；正常包无重名）。
- **验证**：`cargo test --offline -p chat-runtime --lib chatbox` → **28 passed**（v3 7 + V2 14 + archive 7）；全量 `chat-runtime` **400 passed**、`chat-core-ffi` **63 passed**（含新 FFI 契约）；`gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`（相对 P0-4 前快照 kotlin +88 / swift +67 / header +33，仅 3 个新导出）。`ChatboxV3BackupTest` 12→16、`ChatboxBackupRulesTest` 5→6 已更新但**本轮按分工未跑 Gradle/JVM**（lead 统一跑）；未操作设备。
- **原审计证据（历史）**：`ChatboxV3.kt:41-60` `matches`/version+layout gate；`:153-155` `isSessionEntry`；`:158-177` `sessionIdFromEntry`；`:62-66,135-151` 资源/Copilot 文件；`:181-223` `buildConversation`；`ExternalBackupParsing.kt:166-228` V2 `buildConversation`；`ExternalBackup.kt:268-305` ZIP 路由。

**P0-5 提示词与请求装配（composedSystemPrompt、系统块顺序、摘要/记忆/尾部注记） —— 已落地（2026-12-31）**
- **状态**：新增 `chat-runtime::prompt_assembly`（`prompt_assembly.rs` + `prompt_assembly_tests.rs`，10 单测）。
  - `BAN_ENGLISH_THINKING_PROMPT`：134 字常量，逐字搬自旧 `ChatModels.kt`；测试以旧文本 SHA-256 `a96027d358ae1da07487015519259a7de76755c662d0768977956523384b65d1` + 首尾片段锁定。Kotlin `ChatModels` 已删除该常量，无文本副本。
  - `system_preset_plan`：从 `p13_content::context_stats` 迁入（`context_stats.rs` 只保留统计口径/派生）；启用预设计算/裁剪/`"\n\n"` 拼接不变；**不再读取 `banEnglishPrompt`**（旧字段静默忽略），输出增加 `banEnglishPrompt`。`ChatModels.enabledPresetContents`/`composedSystemPrompt` 仍经 `ContextUsage.systemPresetPlan` → FFI `contextSystemPresetPlan`，与统计/预览同一来源。
  - `plan`：请求 `{protocol:"ANTHROPIC"|"OPENAI"|"OPENAI_RESPONSES", presets, enabledPresetIds, systemPrompt, banEnglishThinking, headContext, modelSwitchContext?, recapIntro, summary?, research, officialDeepSeek, memoryText, messages:[{id,role,content,sendable,hasAttachments}]}`；输出 `{presetContents, presetPromptText, composedSystemPrompt, banEnglishPrompt, systemBlocks:[{role,kind,text}], anthropicSystem, messages:[{id,role,text,hasAttachments}], hasUser, memoryMessageId, memoryPrefix, tailNote:{includeDate,includeWeekday,dateFromReminder}}`。`anthropicSystem` 精确复刻旧 Kotlin `buildString`：`append(composed)`；非空 `headContext`/非 null `modelSwitchContext` 各自为 `"\n"+text+"\n"`（`appendLine().appendLine(x)`）；非空摘要前若串非空加 `"\n\n"`，再接 `recapIntro + summary`（无分隔、不 trim）——因此头/切换块后与摘要间会出现旧版同样的换行数（含 3 连换行），由 10 组 case 锁定。`systemBlocks` 只对非空 `research`/非空 composed/非空摘要输出，`modelSwitchContext` 非 null 即输出（即使 `""`）；文本保持原样（不 trim），`recap = recapIntro + summary`。`messages` 过滤 `sendable=false`；记忆目标 = 输入消息中最后一条 user（**先于 sendable 过滤**确定），仅当 `memoryText` 非空白且目标可发送时加 `memoryText + "\n\n"` 前缀；`hasAttachments` 仅 user 消息保留。`tailNote` 仅 `protocol=ANTHROPIC && officialDeepSeek` 为 `(includeDate=false, includeWeekday=false, dateFromReminder=true)`，其余协议/端点一律 `(true,true,false)`。畸形 JSON/非对象/未知协议/字段类型错误 → `None`。
  - `openai_instructions_plan`：每轮 app 指令固定顺序：独立联网（`independentWeb`）或已完成（`webToolCompleted`）→ `imageToolCompleted` → 非空 `agentStateInstruction` → `generateImageTool` → 服务端/自动搜索 → 非空 `turnContextNote`；文本取自 `tool_definitions`；`insertIndex` = 最新 user 下标（无 user 则 `roles.len()`）。空/空白状态与注记省略。
- **FFI**：`crates/chat-core-ffi/src/p13_content.rs` 新增 `prompt_plan`、`prompt_instructions_plan`；`context_system_preset_plan` 保留名但转调 `prompt_assembly::system_preset_plan` 并输出 `banEnglishPrompt`（旧 `banEnglishPrompt` 入参忽略）。绑定待统一重生成后验证（见验证行）。
- **Kotlin 边界**（薄适配，无规则 fallback/双实现）：`ChatModels.kt` 删 BAN 常量；`ContextUsage.kt` 的 `systemPresetPlan` 不再传 BAN 文本、`SystemPresetPlan` 读出 `banEnglishPrompt`；`ChatViewModelPartsRequest.kt` 新增 `PromptPlanRequest`/`PromptPlan` 等 DTO 与 `buildPromptPlan`：
  - Anthropic：`systemPrompt = plan.anthropicSystem`；`turnTailNoteImpl(today, includeDate/includeWeekday/dateFromReminder)` 用 `plan.tailNote`；记忆用 `plan.memoryMessageId` + `plan.memoryPrefix`（仅空白规则/目标由 Rust 决定，Kotlin 只贴前缀）；`latestReminder`/标题请求/附件整理保持原逻辑。
  - OpenAI：`research`（幂等原样）、`modelSwitchContext`、`recapIntro`、`summary`、`memoryText`、全部待发消息（含 `sendable`/`hasAttachments`）交给 `plan`；`plan.systemBlocks` → system 消息，`plan.messages` → `OutMessageDto`（user 且 `hasAttachments` 时按消息顺序取原 `sendable.attachments` 走 `userContent`）；`!plan.hasUser` 抛 `error_no_sendable_messages`。`protocol` 固定 `OPENAI`（`OPENAI`/`OPENAI_RESPONSES` 的 system 块与消息语义一致，且此函数不消费 `tailNote`）。
  - `ChatApi.streamChat`：`appInstructions` 构造与 `instructionAt` 改由 `buildOpenAiInstructionsPlan`（`roles`、独立联网/阶段/生图/搜索/自动搜索/agentState/turnContextNote 标志）驱动；`requestMessages = take(insertIndex) + instructions + drop(insertIndex)`。OpenAI 与 Responses 两条路由共用。OpenAI 的 `turnContextNote` 仍由 `ChatViewModelPartsStreamAttempt` 用默认日期/星期/turnTimeFacts 渲染，未改该文件；Anthropic 的官方 DeepSeek 分支已进 Rust。
  - 未改 `AnthropicRequestBuilder.kt`（继续把 system 字符串交给 Rust 请求计划；历史投影保持 P0-6 语义）与 `ChatViewModelPartsStreamAttempt.kt`。
- **仍在 Kotlin（剩余边界）**：本地化模板文本（`prompt_recap_intro`、`model_switch_context`、head context、reflection/提醒文案）、时间格式化与标题系统提示 `titleSystemPrompt`；`backfillAttachmentSizesImpl`/`prepareOutgoingUserImpl`/`withVisualFollowUp`/`preserveTurnWhenAttachmentsSkippedImpl` 与 `userContent` 的附件读回/编码；标题请求的网络执行（按当前模型/协议发请求、收集流、清理与落库，护栏/素材/生成判定已在 Rust `conversation_title_plan`，见 [TITLE-GENERATION.md](TITLE-GENERATION.md)）；OpenAI/Responses 请求 DTO、采样参数条件化、工具选择/自动搜索 OPTIONS；`buildResponsesRequest` 的 input 映射；agent 循环/工具执行。
- **验证**：Rust `cargo test --offline --workspace` 全绿 **617 passed**（core 99、runtime 440、core-ffi 70 单测 + 8 集成）；`prompt_assembly` 10、`context_stats` 19、`anthropic_request` 9（历史投影/prefix 测试通过）、`tool_definitions` 4。`bash scripts/gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`（本次生成相对 P0-5 前快照 +33 导出、0 删除：own_backup 15、model_registry 16、P0-5 `promptPlan`/`promptInstructionsPlan` 2；Kotlin 绑定 205 顶层函数）。`check_core_boundaries`/`check_native_ui_guards` 通过；`check_shared_rule_ownership.py` → `SHARED_RULE_OWNERSHIP_CHECKS_PASSED`。lead 统一验证：全量 JVM **230 suites / 2561 tests，0 failures / 0 errors / 13 skipped**（含 `PromptAssemblyPlanTest`、`BanEnglishThinkingTest`、`ContextUsageTest`）；集成 APK **22 套设备回归全部通过**。证据：`artifacts/p05-prompt-verify/`。
- **原审计证据（历史）**：`ui/chat/ChatModels.kt:140-162` `enabledPresetContents`/`composedSystemPrompt`/`BAN_ENGLISH_THINKING_PROMPT`；`ui/chat/ChatViewModelPartsRequest.kt:101-110`（Anthropic system：composed + headContext + modelSwitch + recap intro + summary）、`:116-120`（时间注记分叉）、`:150-164` 与 `:329-397`（OpenAI：research/modelSwitch/system/recap、memory 只拼最后一条 user、reasons）；`AnthropicRequestBuilder.kt` 已把 system 字符串交给 Rust 请求计划。`ContextUsage` 用同一函数计 token，`RequestOverheadEstimate` 再依赖其结构。

**P0-6 Anthropic 流事件解析 + 工具声明/指令/名称契约 —— 已落地（2026-12-31）**
- **状态**：(a) `p13_content::anthropic_stream`：`decode_payload(data, accept_image_tool)` 输出 `{result:"events"|"done"|"ignore", events:[...]}`（`block_start`/`text_delta`/`thinking_delta`/`signature_delta`/`citation_delta`/`block_stop`/`tool_call_delta`/`title`/`stopped`/`usage`/`error`），`error_message(raw)` 提取非 2xx 文案（300 UTF-16 截断）；11 单测覆盖 Kotlin `AnthropicStreamParserTest` 的全部形态 + `acceptImageTool`。FFI `anthropicStreamDecodePayload`/`anthropicStreamErrorMessage`。`AnthropicStreamParser.kt` 只剩 SSE 行/`data:`/trim 与事件 JSON→`StreamEvent` 映射；`AnthropicApi` 的 HTTP/重试不变。(b) `chat_runtime::tool_definitions`：wire names（`simplechat_independent_*`/`independent_web_search`/`generate_image`/`deepseek_*`）、7 段英文指令、图片工具 schema、两个独立 web 工具定义、`clientToolNames`、`web_tools(enabled,fetch,search)` 筛选、`runtime_instruction(...)`；4 单测含旧 Kotlin 常量 SHA-256 逐字 golden（`WEB_TARGET…` `7aeca0e7…` 等）与 schema key 顺序锁定（`type,properties,required,additionalProperties`；`operation,prompt`；`prompt,operation`）。FFI `toolDefinitionsPlan`/`toolWebTools`/`toolRuntimeInstruction`。`anthropic_request` 与 `tool_context` 直接读 Rust 表；`ChatApi`/`WebToolLoop`/`SearchAugmentation`/`AgentHarness` 的常量/定义/运行说明删除，改由 `ToolDefinitions.kt` 缓存 FFI 表；`AnthropicRequestBuilder`/`RequestOverheadEstimate`/`WebToolLoop` 不再向 Rust 传英文文本/定义。
- **历史投影未改**：`anthropic_request.rs` 只改了工具/指令来源（`build_tools`/`with_tool_system`/`follow_up` 的 tools/notes）；`plan` 的历史循环仍固定 `assistant_message(message, false, false)`（历史只发最终正文），只有 `prefix` 按 `keep_thinking`/`deep_seek_blocks`（含模型匹配）保留工具块；`follow_up` 仍按 `offer`/`native_*`/`image_*`/`text_only` 过滤当前轮工具。`anthropic_content.rs`/`anthropic_turns.rs` 未改。`history_projection_sends_only_final_text_without_thinking_or_tool_blocks` 与 `prefix_keeps_current_turn_thinking_and_signed_read_link_blocks` 均通过。
- **仍在 Kotlin（剩余边界）**：SSE 行/帧切分、HTTP 传输/重试/取消（`AnthropicApi`/`SseClient`）；OpenAI/Responses 请求 DTO 组装（`ChatApi.streamChat` 用 FFI 表的名称/定义/指令填 DTO）；`WebToolHistory`/`WebToolLoop` 的 agent 循环、预算、工具执行与状态机；`AgentHarness` 注册表/执行器/Transcript；`AgentRuntimeState`/`ToolContextEstimate` 等宿主模型；目录/资源本地化文案；`ImageToolCall`/`ToolCallDelta` 消费。
- **验证**：Rust `cargo test --offline` 全工作区 **579 passed**（core 92、runtime 415、core-ffi 72=64 单测+8 集成）；新增/相关：`anthropic_stream` 11、`tool_definitions` 4、`tool_context` 3、`anthropic_request` 9、FFI `tool_definitions_and_anthropic_stream_wire_contracts` 1。JVM 全量 **226 suites / 2519 tests, 0 failures, 13 skipped**；定向 `net.*` + `AnthropicRequestBuilderTest`/`RequestOverheadEstimateTest`/`TurnToolPolicyTest`/`RequestContentTest` **361 tests** 全绿（`AnthropicStreamParserTest` 25、`ImageToolCallTest` 5、`AnthropicRequestBuilderTest` 49）；新增 `ToolDefinitionsPlanTest` 3。`compileDebugKotlin`/`compileDebugAndroidTestKotlin` 通过；`gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`（相对 P0-6 前快照仅新增 5 个导出）。`check_core_boundaries`/`check_native_ui_guards` 通过。
- **残余风险**：① 旧 `AnthropicRequestBuilder`/`WebToolLoop` 的 Rust 入参字段被移除；若外部 Swift/旧绑定仍传这些字段，serde 忽略（不会报错），但也不会再生效——需按新契约调用。② 工具 schema 的 JSON key 顺序由 Rust struct 字段顺序锁定；OpenAI/Responses 请求体字段顺序与旧 Kotlin 一致（`ToolDefinitionsPlanTest` + 全量请求测试验证），但未保存「改前/改后完整 HTTP 字节」逐字节快照；字符串/描述/SHA-256 与旧常量逐字一致，schema 内容与顺序有 golden。③ 图片工具 `content_block_start.input` 非空时在 `acceptImageTool=true` 下序列化为 compact JSON；key 顺序由 serde（排序）决定，与旧 `JsonObject.toString()` 的输入顺序可能不同（实际协议该字段为空 `{}`，既有 5 项 `ImageToolCallTest` 通过）。④ 流解析无状态（逐 payload 解码，与旧 Kotlin 相同），`tool_use` 参数增量拼接仍由宿主 `ImageToolCall` 完成（`tool_call_delta` 片段原样转发）；⑤ 未操作设备；APK/设备回归由 lead 收尾重跑。

**P0-7 模型能力目录与推导（内置表、effort、窗口、合并优先级）**
- 证据：`net/Provider.kt:13-100`（`ProviderKind` 默认 base/model；`ModelInfo.clampOutputTokens`、`resolveReasoningEffort`、`minimumRequiredEffort`、`disabledReasoningEffort`、`DEFAULT_CONTEXT_WINDOW`）、`:103-301`（DeepSeek/OpenCode Go 内置表、`allKnown` 先到先得、`find` 的 manual>remote>baseline、`compatibleBaseline` 的 Gemini/GPT/Claude 规则、`pickerModels` 顺序/去重）；`net/ModernModelCatalog.kt:1-88`（`claudeAdaptiveModel`、`modernClaudeBaseline`、`modernGptBaseline` 各版本 context/output/efforts）；Rust `chat-core::model_catalog` 只解析**远端 listing**，`settings_routing` 只处理少量 model id。
- 为什么 iOS：能力表决定上下文窗口（P0-1 统计/压缩阈值）、vision/thinking/effort（UI 与请求参数）、maxOutput（预算/截断）。Swift 必须抄整张表与合并顺序才能行为一致，抄错一处就是“同一模型两端上下文条/压缩点不同”。
- 方案：`chat-core::model_catalog` 增内置表与 `resolve_model_info(request_json)`（providerKind、modelId、远端 contextWindows/metadata、manual overrides）→ ModelInfo；`clamp_output_tokens`、`resolve_reasoning_effort`、`minimum_required_effort`、`picker_merge`；数据以 Rust 常量/内嵌 JSON 维护；FFI `resolveModelInfo` 等。
- 难度 **M**；风险：表大、版本更新频繁；Gemini/GPT/Claude 规则分支多；测试：对拍现有 `ModelCatalog.find/pickerModels/resolveReasoningEffort` 全表（导出 golden），覆盖 `deepseek/` 前缀、日期后缀、manual override 优先、未知模型保守默认、空远端列表。

### P1（设置/命名/备份/协议组合，影响一致性但非“阻塞 iOS 首个版本”）

**P1-1 工具/请求路由组合 `resolveTurnToolPolicy` + `publicPage`/`readablePageUrls`**
- 证据：`ui/chat/TurnToolPolicy.kt:116-174`（provider 默认 base、nativeAdapter、imageRouteAvailable、nativeGeminiTurn、automaticSearch、imageToolEnabled、searchRoute、officialFlash、hasUrl、`readablePageUrls` 最多 6 个）；`net/SearchAugmentation.kt:27-35` `publicPage`（仅 http/https、无凭据、host 规则、禁用 .local/.internal/.onion、去 fragment、≤2048）。Rust 只覆盖子步骤（`tool_policy::runtimeState`、`search_route`、`image_route`、`image_intent`、`native_image_adapter`）。**难度 M**。
- 为什么 iOS：这一轮是否自动搜索/暴露生图/读取哪些链接是对话核心决策；组合条件与 URL 识别在 Kotlin，Swift 重写会与 Android 分叉（同一 URL/同模型不同工具行为）。
- 方案：`tool_policy` 增 `turn_policy_plan`，一次输出上述字段 + `readablePageUrls`（Rust `url` 已可用）；FFI `turnToolPolicyPlan`；宿主只送设置快照/intent。风险：IDN/punycode、末尾标点裁剪与 OkHttp 的细微差异；测试：URL 反例集 + 路由矩阵（style×provider×model×图片 API×搜索 API×intent×URL）。

**P1-2 错误分类/重试降级与请求预算校验**
- 证据：`net/NetworkErrors.kt:38-137`（异常/HTTP 状态→类别；`canRetryWithoutAttachmentsAndTools` 的 4xx/关键词表）、`:139-280`（120+ 关键词）、`:282-383`（合并、缩写、原始错误识别）；`net/RequestBudget.kt:13-44`（估算权重：每条 +8、toolCalls、reasoning、图片 1024；`validateRequestBudget` 的默认输出 `min(4096, window/8, maxOutput)`）。`ChatViewModelPartsStreamAttempt.kt:94-98` 用它决定降级重试。**难度 S/M**。
- 为什么 iOS：同一 4xx/上游文案应触发同样的“去附件/去工具再试”与同类提示；预算校验决定是否发送/如何报超长。iOS 不能靠猜关键词。Exception→kind 映射（UnknownHost/SSL/cleartext）留宿主。
- 方案：`chat-runtime::errors`（`classify_failure`、`retry_without_optional_parts`）+ `request_budget::validate`（返回 typed verdict + 数字；资源文案/资源 ID 映射留宿主）；FFI 枚举/JSON。风险：关键词表迁移需整体搬测试；资源 ID 与 Rust 解耦。测试：表驱动状态码/关键词/重试矩阵，预算边界（0/负/缺失/超大）。

**P1-3 导入冲突/合并策略（ImportMode + prepareConversation + restorable）**
- 证据：`data/ChatRepositoryParts/ChatRepositoryImportSessions.kt:286-370` `prepareConversation`（MERGE 按 id 跳过；REPLACE_SAME 按 id 或标题删旧；RENAME 撞名→`uniqueCopyTitle`+`withFreshIds`+`remapId`；SYNC_APPLY 按 id 原地替换并保留草稿/收藏；`protectedIds` 与 `titles` 维护）、`:373-407` 删除附属记录；`data/Backup.kt:286-322` `restorable`（摘要非空/长度上限/边界消息存在）。**难度 S/M**。
- 为什么 iOS：同一备份在两端导入的“跳过/覆盖/改名/同步合并”结果必须一致，否则双端会话集合、收藏/草稿/附件引用不同。
- 方案：`p13_content::backup_import` 增 `plan_session_import(mode, source{id,title}, existingIds, existingTitles, protectedIds, takenTitles) -> Action`（Skip/Replace{deleteId}/Rename{newId,title}/SyncApply）与 `restorable_compactions`；宿主执行 DB 删除/写入并保护草稿/收藏。风险：与现有 Room 级联/排序/日志强耦合，需先定 Action 边界；测试：四种 mode 矩阵、重复源 id、保护 id、回收站同名、空/空白标题。

**P1-4 分享分组与多选删除语义（原 Rust 回迁）**
- 证据：`ui/chat/ChatPresentation.kt` + `Parts1-4`（共 613 行；`chatShareGroups`/`messageShareGroupsResponse`、`deletionMessageIdsResponse`、`chatMessageListEntries`）；`MessageShare.kt:50,68` 公开入口；`Parts3.kt:21-84` 分组/删除算法；`Parts1.kt:19-48` 映射与校验。**难度 S**。
- 为什么 iOS：哪些消息成组决定“分享一条用户提问是否连带回答”；多选删除“删用户消息连带其回答、删回答只删自己”是已修 bug 的行为契约，iOS 需要相同结果，否则用户丢数据方式不同。
- 方案：`p13_content::chat_presentation` 只放 `share_groups`、`deletion_message_ids`（+ `message_list_entries` 可顺带，但可留 UI）；FFI 返回 ids，宿主映射对象；`messageListEntries` 若纯 UI 可留 Kotlin 并在 manifest 标注。风险：原 Kotlin 适配层有严格校验/测试，迁移保留契约测试；测试：孤儿 assistant、流式/空白/附件、选中用户/助手/混合、deletedNavigation。

**P1-5 设置默认命名（SettingsProfileNames）与新建配置**
- 证据：`ui/settings/SettingsProfileNames.kt:12-19` `uniqueProfileName`（trim、只补第一个空位、`"$stem $index"`、从 2 起）；调用点 `SettingsScreenParts1.kt:242-247`（新建直达编辑页，`newProfileDefaultName` + 现有名称）；`SettingsProfileNamesTest.kt` 在 Kotlin；profile 落库/复制/注册表在 Rust `settings_profiles.rs`（名称不强制唯一）。**难度 S**。
- 为什么 iOS：“新建配置”的默认名去重规则需要双端一致（列表可辨、后续按名查找/迁移）；默认字段已走 `SettingsCore`，命名是唯一缺口。
- 方案：`settings_profiles.rs` 增 `unique_profile_name(base, existing)`（或 `SettingsCommand` 新 op）经 UniFFI 暴露；宿主传本地化 base；不要擅自改大小写/Unicode 规则。测试：现有向量搬 Rust（空、空白、已有 `X 2`、仅第一个空位）。

**P1-6 导出文稿 / DeepSeek 兼容导出格式**
- 证据：`data/ChatRepositoryParts/ChatRepositoryExport.kt:55-61`（Markdown 导出入口）、`:276-335` `writeConversationMarkdown`（`# 标题`、meta/scope 行、`---`、角色名、附件占位、`yyyy-MM-dd HH:mm` 本地化）；`data/archive/DeepSeekArchive.kt:18-219`（`number` 树编号、`matchesAnswer`、`imageName`、`message` 字段、ISO 时间、`entry` 写入）；`ChatArchive` manifest/文稿命名（P0-2）。**难度 M**。
- 为什么 iOS：导出是可被下游工具/再次导入消费的格式；双端编号、字段、占位与时间不同会产生不同文件。iOS 无法只靠 UI 重写规避。
- 方案：`p13_content::export_formats`：`conversation_markdown(plan)`（宿主传已格式化时间、本地化 header/标签/角色/占位模板）与 `deepseek_export_plan(sessions_meta, messages) -> files/JSON`（宿主写 ZIP/读图字节）。风险：本地化/时区/时间格式边界；与导入规则对称性。测试：golden Markdown、DeepSeek JSON、树编号（分支/删除/附件）、空会话、导出→导入 round-trip。

### P2（长尾；不阻塞 iOS 首版，按“顺手迁”处理）

1. **P2-1 分享图文本计划/分块** — `ui/chat/ShareRenderPlan.kt`(252，原 Rust `share_render`) + `ShareRenderBlocks.kt`(119)：`shareImageTextItems`、`boundedShareChunks`（保护公式/range/代理对）。影响分享图内容完整性；`p13_content::share_render`，FFI JSON。**S/M**；Canvas 渲染留平台。测试：长文本、公式/代理对边界、reasoning 隐藏、与旧输出对拍。
2. **P2-2 消息索引/大纲** — `ui/chat/MessageIndexModel.kt`(422) + `MessageOutline.kt`(41)（原 Rust）：只列 USER、`take(240)`、纯附件占位、favorite 挂角、`deletedNavigation` 过滤、`outlineSections` 隐藏 heading 断段。`p13_content::message_index`；本地化 label 由宿主传。**S/M**。测试：重复 id、deleted 桥、附件/空、章节星标。
3. **P2-3 文本/TTS 分块** — `ui/chat/TextLayoutCore.kt`(165) + `SpeechChunks.kt`(7)（原 Rust `text_layout`）：UTF-16 边界、不拆代理对、优先换行、`speechChunks`。TTS 分块进 `p13_voice::speech_text`；`textChunks`/`ChunksSession` 可一并；`messagePage` 留 UI。**S**。测试：代理对、换行 run、`maxChars` 边界、增量缓存 reset。
4. **P2-4 ContinuePolicy** — `ui/chat/ContinuePolicy.kt`(41)：续写准入（最后一条/ASSISTANT/非流式/timeline 非空/无 ToolUse/SearchResult/FetchResult；STOPPED 或 DONE+max_tokens）。`chat-runtime::continue_policy`，FFI bool。**S**。测试：六条否决各一例、stopReason 不看 refusal。
5. **P2-5 SearchConsistency** — `net/SearchConsistency.kt`(21)：`claimsSearchIsOff`/`deniesSearchCapability` 中英 regex、`hasSuccessfulWebSearch`。`web_search_state` 模块，FFI。**S**；测试：正/反语料（避免误判“搜索没找到”）。
6. **P2-6 Pricing** — `data/Pricing.kt`(32)：`cost` 的缓存命中/未命中/输出单价与钳制；`Pricing.format` 留平台。`chat-core::pricing` 或 settings 常量；FFI。**S**；测试：null 缓存、负值钳制、0/极小金额格式（格式留宿主）。
7. **P2-7 AutoReadAloud 判定** — `ui/chat/AutoReadAloud.kt:12-17` `autoReadReply`（enabled/available/同会话/ASSISTANT/DONE/非空）。小规则，可进 `p13_voice`。**S**；生命周期/播放留平台。
8. **P2-8 内置预设目录/退役清单/默认指纹** — `ChatRepositoryParts/ChatRepositoryShared.kt:38-100`（4 个内置 id、6 个退役 id、9 个默认 sha256）。文本本地化留资源；id/退役表/指纹进 Rust `presets`，与 `preset_reconcile_plan` 同侧。iOS 免抄指纹。**S**；测试：用户改过不覆盖、删除不复活、旧默认值清理。
9. **P2-9 压缩输出目标预算** — `ui/chat/ContextCompaction.kt:179-188` `CompactionDetailLevel` 的 `targetDivisor`/`targetMaxChars`（CONCISE 5/600、BALANCED 3/1200、DETAILED 2/2000），实际公式在 `ui/chat/ChatViewModelPartsCompaction.kt:176`：`(maxTokens / detail.targetDivisor).coerceIn(32, targetMaxChars)`；Rust `compaction_plan` 目前不消费这组数值（提示词资源留平台）。应连同数值一起进 Rust，否则 iOS 的摘要长度预算不同。**S**；测试：三档目标长度、`maxTokens` 极小/极大、下界 32。
10. **P2-10 新建会话默认标题归一与自动标题常量** — `data/ChatRepositoryParts/ChatRepositoryConversations.kt:78-109` `createConversationImpl`（`title.trim()`、空白→本地化默认标题、`systemPrompt` trim/blank→null）；`data/ConversationTitle.kt:35` 的 `AUTO_TITLES = {"新对话","New chat"}` 已无生产引用，却与 Rust `conversation_title::is_auto_title` 重复定义，应删除。`chat-runtime::conversation_title` 增 `conversation_create_plan`（默认标题/自动标题集合/空白归一），宿主只传本地化默认名。**S**；测试：空白/仅空格、默认标题随语言、中英切换后旧默认标题仍可被 AI 标题覆盖。

## 4. 近期新代码专项

- **Chatbox V3/V2（task-13 落地主体；P0-4 收尾，2026-12-31）**：Rust `chatbox_archive.rs`（732 行，布局/入口/资源解析）+ `chatbox_backup_v3.rs`（715 行，线程树/时间/置顶）+ `chatbox_backup.rs`（875 行，V2 字段 + `plan_session` 映射树 + MD5/name-UUID）+ 测试共 682 行；FFI `chatboxPlanArchive` / `chatboxV3ParseSession` / `chatboxV3IndexResources` / `chatboxV3ParseCopilots` / `chatboxResolveResources` / `chatboxPlanSession`，旧 `chatboxParseSession` 兼容保留。Kotlin `ChatboxV3.kt`（264 行，仅 IO/DTO/装配）与 `ExternalBackupParsing.kt`（268 行，计划解码/附件映射/模型组装）已无布局、入口解码、资源解析或 V2 树/UUID/时间/标题规则。结论：**V3 与 V2 的格式/映射规则已共享**；剩余平台职责（图片落盘、本地化标题/文案、`ImportFailure` 归类汇总、单文件 `sessions` 提取、`ImportSession` 落库）见 [CHATBOX-BACKUP.md](CHATBOX-BACKUP.md) §4.3/§5。Kotlin 新增测试与 Gradle 编译待 lead 统一运行。
- **复制对话（task-8，审计中落地）**：Rust `p13_content/conversation_duplicate.rs`（1165 行）+ FFI `conversationDuplicatePlan`；`ConversationDuplicatePlanner.kt` 227 行适配、`ChatRepositoryDuplicate.kt` 136 行 Room/文件/事务。**原先 Kotlin 里 `pick()` 重抄 Rust 选子规则已消除**；标题唯一性/编号/后缀格式化、压缩摘要丢弃、父子重挂、versionGroup 重映射都在 Rust。剩余策略（壁纸独立复制、附件共享引用计数、草稿/收藏不复制）是文件/DB 平台职责，但需在 docs/DUPLICATE-CONVERSATION.md 写成跨端契约并各端测试；不要把这些再写成 Kotlin 纯规则。
- **DeepSeek 导入/分享（P0-3，2026-12-31）**：`p13_content/deepseek_archive/` 目录模块（增量 JSON 事件解析 + 两遍流式扫描/消息读取 + 单遍分享预览 + 树/索引/分享链接规则，19 单测）；FFI 新 `deepseek_archive.rs`（3 个 UniFFI 流式对象 + 4 个纯函数 + `DeepSeekError`）。旧 Kotlin 规则实现删除，`DeepSeekHistory*`/`DeepSeekShare` 只剩 ZIP/文件/HTTP/块切分/图片流式落盘/DTO 与本地化适配；`ExternalBackup`/`ChatRepositoryImport` 入口未改。峰值内存与归档大小无关（64KB 块 + 单消息 + 完成批），详情见 [DEEPSEEK-IMPORT.md](DEEPSEEK-IMPORT.md)。
- **ContextUsage / ContextStats（task-7 新增；P0-1 已迁，2026-12-31）**：原 `computeContextStatsImpl` + `ContextStats` 派生 + `usedContextSegments` 已进 `p13_content::context_stats`（FFI `contextStatsPlan` / `contextStatsDerive` / `tokenEstimateFromWeight`）；“预设独立分类/工具拆分/思考不计入”口径、分组排序与 cache-hit 规则现在只有 Rust 一份，iOS 复用同一 JSON 契约（见 `docs/CONTEXT-STATS.md` §5）。`ContextUsageUi.kt` 颜色/标签留平台；system/preset 拆分（`contextSystemPresetPlan`，本体已随 P0-5 移入 `prompt_assembly`）与请求构造共用。剩余输入收集/触发编排见 §3 P0-1。
- **PromptAssembly / 请求装配（P0-5，2026-12-31）**：`chat-runtime::prompt_assembly.rs` + `prompt_assembly_tests.rs`（10 单测）统一 system/preset 拆分与 `BAN_ENGLISH_THINKING_PROMPT`（旧 Kotlin 文本 SHA-256 golden）、Anthropic 单串 system（精确保留旧 `appendLine` 换行布局）、OpenAI/Responses 系统块顺序、消息可发送过滤与跨对话记忆目标/前缀、尾部注记分支，以及每轮 app 指令顺序与最新 user 前插入位置；FFI 新增 `promptPlan` / `promptInstructionsPlan`，`contextSystemPresetPlan` 转调新模块并输出 `banEnglishPrompt`。Kotlin `ChatModels`/`ContextUsage`/`ChatViewModelPartsRequest`/`ChatApi` 只做 DTO 适配与本地化/IO；`AnthropicRequestBuilder` 历史投影、P0-6 工具定义与 `ChatViewModelPartsStreamAttempt` 未动。剩余平台职责见 §3 P0-5。
- **SettingsProfileNames（本轮新文件，未迁）**：18 行纯函数，P1-5。新增“新建配置直达编辑页”后它成为用户可见规则，不能只靠 Kotlin 单测。新建配置的默认字段（provider/base/model/协议）走 Rust `settings_profiles`，命名规则也应同侧。
- **新建配置默认命名**（`SettingsScreenParts1.kt:242-247`）：`api_profile_default_name` 资源 + `uniqueProfileName`；与 P1-5 同一项；另确保复制当前配置路径复用同一命名函数（不新增第二套后缀规则）。

## 5. 防回归机制建议（可执行、低误报）

1. **文件级归属清单（主守卫）**：新增 `scripts/shared-rule-ownership.tsv`（或 `docs/rules-ownership.json`），覆盖审计根：`data/**`、`net/**`、`ui/chat` 的纯逻辑文件、`ui/history`、`ui/settings`。每行 `path | owner(RUST_WRAPPER/KEEP_PLATFORM/UI_STATE/SHARED_RULE_PENDING) | rust_module_or_ffi | reason/test`。新增 `scripts/check_shared_rule_ownership.py`（沿用现有 `check_*.py` 风格，零依赖）：
   - 根下出现未登记 `.kt` → **失败**（新文件必须先定性，不存在“忘了分类”）；
   - `RUST_WRAPPER` 必须引用 `com.simplechat.core`（或所属 wrapper 目录有引用）且 `rust_module` 在 `crates/` 存在、FFI 名出现在 `bindings/kotlin/.../chat_core_ffi.kt`；
   - `SHARED_RULE_PENDING` 仅允许列在迁移清单且数量设基线（如 `PENDING_BUDGET = 当前条数`，只减不增），防止“先写 Kotlin 以后再说”；
   - `KEEP_PLATFORM` 的原因限定枚举（ui-state / compose-layout / room-io / net-transport / tts-audio / platform-format / localization / image-codec）；不靠函数体正则猜语义。
2. **“同规则两份实现”检查**：对已迁移清单（P0/P1 每个 Rust 模块）加一条生成式检查：若 Rust 已导出某 `*Plan/*Rules` 且 Kotlin 生产代码仍出现同名旧 helper/等价常量（如 `BAN_ENGLISH_THINKING_PROMPT`、`chatShareGroups`、已迁模块遗留的 `speechChunks` 副本）→ 报错或 PR 警告。**不做泛化“含 if/for 即规则”的正则**：纯 UI 数学、IO 分支误报极高。
3. **回迁审查**：在 CI/检查脚本中对 diff 新增 `formerly Rust|原 Rust|former Rust|from the former Rust` 的 Kotlin 文件输出**警告并列出**；要求 PR 标注 `rule-relocation`，并在归属清单把该文件改成 `UI_STATE`/`KEEP_PLATFORM` 且写明理由（如 ComposerPolicy、HistoryGrouping）。没有理由的回迁不得合并。
4. **迁移完成定义（DoD）**：Rust 模块 + FFI + 生成绑定（`bash scripts/gen-bindings.sh`，`--check` 通过）+ Rust 单测（含旧 Kotlin 向量的 golden）+ Kotlin/Swift 只留适配与平台测试；**删除 Kotlin 实现与重复单测**；更新 `docs/ARCHITECTURE.md` §4/§6 与本文件状态；不得保留“Kotlin fallback”。任何 `*Plan` 返回 null 的语义要由测试锁定。
5. **共享样本**：把导入/备份/分享/提示词样本放 `test_data/`（脱敏），Rust 测试与 Android/iOS 契约测试引用同一批 fixture；iOS 侧用生成的 Swift 绑定跑同输入，比较 JSON/字节。当前验证以 Android/JVM 为主（`ios/SwiftUISmoke` 未在 Mac 验收），最可行的是先把“输入→Rust plan JSON”的 golden 固定，iOS 上线前再对拍。
6. **审核清单（PR 5 问）**：① Swift 是否要重写这段才能行为一致？② 是否能在已有 `chat-core-ffi` 找替代？③ 若新增/移动规则，Kotlin 旧实现和旧测试是否已删？④ 本地化/时间/UUID/文件字节是否留在宿主？⑤ 归属清单与 ARCHITECTURE/本文件是否同步？
7. **接线**：仓库当前无 `.github`；把新脚本加入 `docs/ARCHITECTURE.md` §6 的验证命令与发布前检查（`python scripts/check_shared_rule_ownership.py`），与 `check_core_boundaries.py`/`check_native_ui_guards.py`/`gen-bindings.sh --check` 并列；有机会接 CI/pre-push 时直接调用。

## 6. 未发现/边界确认

- 未发现“拼音排序/自定义 Collator”实现：排序在 SQL 与展示顺序中；无需迁移。
- `TimeContext`、`ConversationTitle`、`LatestReminder`、`TokenEstimate.weight/fromWeight`：规则均已在 Rust（`fromWeight` 于 P0-1 迁入 `context_stats::from_weight`，FFI `tokenEstimateFromWeight`）；Kotlin 的时间/本地化片段与 `format` 展示格式属平台；不要误报整文件。
- `SettingsStore*` 的 profile 注册表、连接/外观/行为/主题/账本校验已由 `SettingsCore`/`settings_*` 接管；仅 `uniqueProfileName` 与内置预设目录是缺口。
- `data/import/ImportSession.kt`、`JsonStream.kt`、`ImageSize.kt`、`DocxText.kt` 是流式 IO/解码工具；**格式规则**迁走后可留平台。DeepSeek（P0-3）已进一步把增量 JSON 事件解析放进 Rust，通过 UniFFI 流式对象按 64KB 块喂入（`DeepSeekSessionScanner`/`DeepSeekShareScanner`/`DeepSeekMessageReader`）；`JsonStream.kt` 仍服务 OwnBackup 等宿主流式读取；若未来把自有备份/DeepSeek 导出 writer 也整体流式进 Rust，可复用同一对象模式（成本 L+）。

---

**建议执行顺序（审计时；P0-1 第一阶段、P0-3、P0-4、P0-5、P0-6 已完成）**：~~先做 P0-1~~（上下文统计已迁，剩余边界见 §3）→ ~~P0-5~~（提示词与请求装配，iOS 对话核心，已迁）→ P0-2/P0-3（备份/导入格式；P0-3 已迁）→ P0-7（模型表）；~~P0-3~~ / ~~P0-4~~ / ~~P0-5~~ / ~~P0-6~~ 已收尾；P1 可与 P0 并行（P1-5 最先，S）；P2 按触碰文件时顺手迁。每项独立 PR，遵守 §5 的 DoD 与归属清单。
