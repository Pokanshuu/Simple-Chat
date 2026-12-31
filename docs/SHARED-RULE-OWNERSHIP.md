# 共享规则归属守卫（文件级清单 + 可执行检查）

> 对应 [SHARED-RULES.md](SHARED-RULES.md) §5「防回归机制建议」。实现三件套：
> [scripts/shared-rule-ownership.tsv](../scripts/shared-rule-ownership.tsv)（文件级归属清单）、
> [scripts/check_shared_rule_ownership.py](../scripts/check_shared_rule_ownership.py)（零依赖检查脚本）、
> [scripts/tests/test_check_shared_rule_ownership.py](../scripts/tests/test_check_shared_rule_ownership.py)（27 个回归测试）。
>
> **快照**：2026-12-31 20:40 CST 复核（P0 全部完成；P1/P2 收尾批次已使 PENDING 0）。Round 7 新增 `ui/chat/OpenAiReplay.kt`（G4 线协议适配）并登记为 `KEEP_PLATFORM(net-transport)`，文件总数 361；`p13_content.rs` 已按域拆成 8 个 FFI 模块，收尾批次新增 `export_formats`/`share_render` 两个 FFI 模块；双实现探针 0 告警且 8/8 clear；文件数与 PENDING 会随迁移变化，**最终以 `python scripts/check_shared_rule_ownership.py --verbose` 的输出为准**；交接事项见 §7.5 与 §9。
>
> 本守卫只读代码/绑定/清单，**不修改业务代码、不运行 Gradle/cargo/绑定生成/设备**。`docs/SHARED-RULES.md` 与 `docs/ARCHITECTURE.md` 的接线由 lead 汇总，本文件不改它们。

## 0. 一句话结论

```text
python scripts/check_shared_rule_ownership.py
# 通过 → 退出码 0，末行 SHARED_RULE_OWNERSHIP_CHECKS_PASSED
# 违规 → 退出码 1，stderr 逐条列出
```

当前快照：**361** 个审计根生产 `.kt` 全部登记——`RUST_WRAPPER=84`、`KEEP_PLATFORM=188`、`UI_STATE=89`、`SHARED_RULE_PENDING=0`（冻结预算 0/0）。**通过**，**0 条双实现告警**（`--strict-duplicates` 通过）和 8 个精确双实现探针（**8/8 clear**）；65 个含「原 Rust / formerly Rust」标记的文件全部归入 `UI_STATE`/`KEEP_PLATFORM` 并写明 `rule-relocation` 理由。**PENDING 清单已清空，基线只能保持 0。**

## 1. 解决什么问题

`docs/SHARED-RULES.md` 审计出的两类回退：

- **新文件忘了定性**：审计根下新增的 `.kt` 没人判断是「共享规则（应进 Rust）」还是「平台/UI」；或把共享规则塞进已有平台文件。
- **先写 Kotlin 以后再说**：`SHARED_RULE_PENDING` 越积越多；已迁规则在 Kotlin 留下第二份实现（如 `BAN_ENGLISH_THINKING_PROMPT`、`chatShareGroups`、`speechChunks`）；原 `chat_ui` 迁回 Kotlin 的 UI 状态不写理由。

本守卫是**文件级、结构校验、零依赖**的主守卫：不猜函数体语义、不做「含 if/for 即规则」的正则，只校验可机械验证的事实（登记完整、owner 合法、Rust 模块/FFI 真实存在、PENDING 冻结、回迁有理由、已迁符号无残留）。

## 2. 用法

### 2.1 命令

```bash
# 默认检查（只读，不扩基线）
python scripts/check_shared_rule_ownership.py

# 列出全部 PENDING 路径 + 每个双实现探针的状态（dormant / clear / DUPLICATE）
python scripts/check_shared_rule_ownership.py --verbose

# 把双实现告警升级为失败（当前 0 告警，已可直接接入 CI）
python scripts/check_shared_rule_ownership.py --strict-duplicates

# 仅缩不扩：把 PENDING_BASELINE / PENDING_BUDGET 收紧到当前 PENDING 集合
python scripts/check_shared_rule_ownership.py --update-baseline

# 守卫自身的回归测试（27 项，临时 fixture，零依赖）
python scripts/tests/test_check_shared_rule_ownership.py
# 或 python -m unittest discover -s scripts/tests -p "test_*.py"
```

**前置**：`RUST_WRAPPER` 的 FFI 校验读生成的 Kotlin 绑定，所以应在绑定最新时运行（`bash scripts/gen-bindings.sh` 生成或 `--check` 通过之后）。脚本本身不生成绑定，也不需要 Gradle/cargo。

**退出码**：`0` 通过（可有 `WARN`）；`1` 违规（stderr 以 `FAIL:` 开头逐条列出）。`--update-baseline` 也只缩不扩，遇到任何违规时拒绝改写。

### 2.2 输出示例（快照）

```text
manifest: 361 production .kt files under audit roots (data, net, ui/chat, ui/history, ui/settings)
owners: RUST_WRAPPER=84, KEEP_PLATFORM=188, UI_STATE=89, SHARED_RULE_PENDING=0
RUST_WRAPPER: 84 files verified (com.simplechat.core reference + 82 Rust module(s) exist under crates/ + 234 FFI name(s) exist in bindings/kotlin/com/simplechat/core/chat_core_ffi.kt)
relocation review: 65 file(s) carry a 'formerly/原 Rust' marker -> 65 justified as UI_STATE/KEEP_PLATFORM (rule-relocation), 0 tracked as SHARED_RULE_PENDING
pending baseline: 0 / 0 (frozen allowlist 0 path(s); shrink-only)
double implementation: 0 warning(s); 8 exact probe(s) armed
SHARED_RULE_OWNERSHIP_CHECKS_PASSED
```

违规示例（`FAIL:` 后逐条）：

```text
FAIL: shared-rule ownership check found 1 violation(s):
  - app/src/main/java/com/simplechat/app/data/NewThing.kt: ... unregistered production .kt file(s) ...
  - app/src/main/java/com/simplechat/app/data/Foo.kt: RUST_WRAPPER must reference com.simplechat.core ...
  - app/src/main/java/com/simplechat/app/data/Foo.kt: Rust module 'chat_runtime::x::y' not found under crates/ ...
  - app/src/main/java/com/simplechat/app/data/Foo.kt: FFI 'fooPlan' not found in generated Kotlin bindings ...
  - app/src/main/java/com/simplechat/app/data/Bar.kt: SHARED_RULE_PENDING count 6 exceeds PENDING_BUDGET = 5 ...
```

### 2.3 覆盖范围

- **审计根**（相对 `app/src/main/java/com/simplechat/app/`）：`data/**`、`net/**`、`ui/chat/**`、`ui/history/**`、`ui/settings/**`，当前共 **361** 个生产 `.kt`（按目录：data 82、net 37、ui/chat 169、ui/history 9、ui/settings 64；`ui/chat/OpenAiReplay.kt` 为 Round 7 新增的 G4 线协议适配文件，KEEP_PLATFORM(net-transport)）。
- 只统计 `app/src/main` 生产代码；`app/src/test`、`app/src/androidTest` 不在清单内（测试不是规则实现）。
- 不在范围：`db/**`、`ui/common/**`、`ui/favorites/**`、`ui/theme/**`、`ui/onboarding/**`、`ui/markdown/**`、`ui/RootScreen.kt` 等其他 root。它们不在 SHARED-RULES §5 的审计根里；`db/MessageTree`、`MessageTrashPlanner`、`ConversationForkPlanner`、`NativeTree` 已是 `chat-core-ffi` 的薄包装，若未来要扩范围，把 root 加入脚本的 `AUDIT_ROOTS` 并补登记即可。

## 3. 清单格式

`scripts/shared-rule-ownership.tsv` 是 UTF-8、TAB 分隔、4 列；`#` 开头为注释，空行忽略；行序按 path 排序。**path 是仓库相对 POSIX 路径**（`app/src/main/java/com/simplechat/app/.../X.kt`）。

| 列 | 含义 |
| --- | --- |
| `path` | 仓库相对路径，必须在审计根下、`.kt` 结尾、文件存在；重复/过期行失败 |
| `owner` | `RUST_WRAPPER` \| `KEEP_PLATFORM` \| `UI_STATE` \| `SHARED_RULE_PENDING` |
| `rust_module_or_ffi` | `RUST_WRAPPER` 必填且强制校验：`<module>[, <module>...] \| <FFI>[, <FFI>...]`；其他 owner 无 Rust 依赖时写 `-`（可填说明性内容，脚本不校验） |
| `reason/test` | 理由 + 测试；`KEEP_PLATFORM` 必须以枚举码开头；`SHARED_RULE_PENDING` 必须以迁移编号开头；回迁文件需含 `rule-relocation` |

`rust_module_or_ffi` 语法（仅 `RUST_WRAPPER` 强制）：

- 模块：Rust 模块全路径，如 `chat_runtime::p13_content::conversation_duplicate`、`chat_core::model_registry`、`chat_runtime::p13_states::chat_context_stats_state`。脚本按 `crates/<crate>/src/<路径>.rs` 或 `<路径>/mod.rs` 找文件（`chat_runtime`→`crates/chat-runtime`、`chat_core`→`crates/chat-core`、`chat_core_ffi`→`crates/chat-core-ffi`）。
- FFI：顶层生成函数名（如 `conversationDuplicatePlan`）或对象方法 `Type.method`（如 `SettingsCore.decode`、`SpeechPcmWriter.feed`、`ConversationRuntime.pollEvents`）。必须出现在 `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt`：顶层函数在生成文件中；`Type.method` 在 `public interface TypeInterface` 中。
- 绑定尚未重生成时，新 FFI 会报「not found」——这是有意的：**先 `gen-bindings.sh`，再登记/运行**。

示例行：

```tsv
# path	owner	rust_module_or_ffi	reason/test
app/src/main/java/com/simplechat/app/data/ConversationDuplicatePlanner.kt	RUST_WRAPPER	chat_runtime::p13_content::conversation_duplicate | conversationDuplicatePlan	RUST 规则薄适配：复制对话计划（标题唯一性/父子重挂/压缩边界）；仅 JSON/实体映射；无 Kotlin 规则 fallback；test: ConversationDuplicatePlannerTest
app/src/main/java/com/simplechat/app/ui/chat/ChatFavoritesStateController.kt	RUST_WRAPPER	chat_runtime::p13_states::chat_favorites_state | chatFavoritesRestore, chatFavoritesDispatch	RUST 规则薄适配：收藏快照/分组状态注册表 + Compose 持有；无 Kotlin 规则 fallback；test: 无直接单测（p13_states Rust 单测）
app/src/main/java/com/simplechat/app/net/SseClient.kt	KEEP_PLATFORM	-	net-transport: SSE 连接/重试/取消（OkHttp）；test: StreamingRequestTest
app/src/main/java/com/simplechat/app/ui/chat/ChatSearchMachine.kt	UI_STATE	-	UI 状态/编排：会话内搜索导航状态机；不承载共享业务规则；test: 无直接单测（UI 状态，随关联 Controller/界面回归）；rule-relocation: 原 Rust `chat_ui` UI 状态/展示回迁，留平台（非共享规则，两端 UI 可不同）
app/src/main/java/com/simplechat/app/ui/chat/ChatPresentation.kt	UI_STATE	-	UI 状态/DTO/JSON 严格解码与映射；分享分组/删除/列表派生已迁 Rust chat_presentation（P1-4）；test: ChatPresentationTest, MessageDeletionTest, MessageShareTest
```

## 4. Owner 定义与判定

### 4.1 四个 owner

| owner | 判定（一句话） | 本列约束 | 例子 |
| --- | --- | --- | --- |
| `RUST_WRAPPER` | 文件存在的目的是承接 **Rust 共享规则**：调 FFI + 类型/DTO/实体映射，规则无 Kotlin fallback | 必须引用 `com.simplechat.core`；必须给模块 + FFI 且校验通过；不得是 PENDING；不得带回迁标记 | `ConversationDuplicatePlanner`、`ChatboxV3`、`ExternalBackupParsing`、`Provider`、`ModernModelCatalog`、`OwnBackupStream`、`BackupStream`、`ChatArchive`、`ChatViewModelPartsRequest`、`ChatViewModelPartsContextStats`、`ReplyTimelineView`、`ShareExport`、`SpeechOutputPcm`、`RequestContent`、`ContextUsage`、9 个 `p13_states` 状态控制器 |
| `KEEP_PLATFORM` | 平台必须各自实现、**不要求跨端一致**的能力；原因只能是固定枚举 | 理由必须以枚举码开头：`<code>: ...` | Compose 布局、Room/DataStore/File/Keystore、OkHttp/SSE/WebDAV、TTS/AudioTrack、资源/本地化、图片编解码、系统分享/更新/诊断等（见 4.2） |
| `UI_STATE` | UI 状态机/控制器、Compose snapshot 持有、ViewModel 编排、UI 模型与 wire JSON；可调 FFI 但不承载未迁共享业务规则 | 无枚举限制；理由写清是 UI 状态/编排；若仍含共享规则 → 必须改 `SHARED_RULE_PENDING` | `Chat*Machine`、`Chat*Controller`（非 p13_states 的）、`ChatViewModel*` 编排、`ChatJsonSupport`、`ComposerUiMachine`、`SettingsNavController`、`HistorySearchController`、`ToolContractUx`、`ChatModels` |
| `SHARED_RULE_PENDING` | 文件仍含**未迁的共享规则**，等待迁移清单里的条目；是唯一的「欠账」出口，受冻结基线约束 | 理由必须以 `docs/SHARED-RULES.md` 中存在的迁移编号开头（`P0-2:` 等）；必须在 `PENDING_BASELINE` 中且总数 ≤ `PENDING_BUDGET` | **当前无（0）**。历史项 `CompactionResponse`(P1-2 残余)、`ChatRepositoryExport`/`DeepSeekArchive`(P1-6)、`ShareRenderBlocks`/`ShareRenderPlan`(P2-1) 均已在收尾批次迁完 |

### 4.2 `KEEP_PLATFORM` 原因枚举（8 个，不允许自造）

| 枚举 | 含义 | 典型文件 |
| --- | --- | --- |
| `ui-state` | 纯展示派生/UI 策略（非 Compose 布局、非状态机），明确留平台 | `HistoryGrouping`（§2.3 灰色默认 KEEP）、`ComposerPolicy`、`messageListEntries`（`MessageListEntry`）、`MessagePage`、`SearchSnippet`、`ScrollBarPreview`、`ShareImageStyle`、`UserMessageEditing`、`TypographySettings`、`MessageTextSelection` |
| `compose-layout` | Compose 布局/绘制/手势/动画/可访问性 | `ChatScreen*`、`InputBar*`、`InputPanels*`、`MessageList*`、`RevealScaffold`、`HistoryDrawer*`、`SettingsScreen*`、`SettingsScreenParts*` 等 90+ 个 `@Composable` 文件（`AutoReadAloud.kt` 含 `@Composable`，规则已迁 Rust，归 `KEEP_PLATFORM(compose-layout)`） |
| `room-io` | Room/SQLite/DataStore/文件/Keystore/字体/壁纸/归档 ZIP 读写/本地 checkpoint | `ChatRepository*`（除 pending 部分）、`SettingsStoreParts/SettingsStoreWrites|Profiles|ConfigWrites|Models`、`AttachmentFiles`、`SecretBox`、`WallpaperFiles`、`SyncStore`、`SyncCheckpoint`、`DeepSeekHistoryIo`、`Mappers` |
| `net-transport` | OkHttp/SSE 行帧/WebDAV/HTTP DTO/下载/余额 API/File API/同步协调 | `SseClient`、`SseLineParser`、`StreamingRequestBody`、`ChatApi`、`ResponsesApi`、`AnthropicApi`、`WebDavClient`、`ImageGenerationApi`、`AgentHarness`、`WebToolLoop*`、`SyncCoordinator` |
| `tts-audio` | TTS/AudioTrack/AudioRecord/ASR 语音能力 | `SpeechOutput*`（除 `SpeechOutputPcm` 是 RUST_WRAPPER）、`SpeechOutputAudio/Channels`、`VoiceTtsClient`、`VoicePcmRecording`、`DeepSeekTts`、`DeepSeekAsr` |
| `platform-format` | 平台格式化/平台胶水：DTO/序列化/系统分享/通知/更新安装/诊断/服务接线等（非共享规则） | `Diagnostics`、`CrashDiagnostics`、`BackgroundGeneration`、`ShareImageSettings`、`ImportReport`、`MessageShareFiles`、`ImageToolCall`、`ReplyBlock`、`UpdateChecker`、`UpdateInstaller`、`DocxText`、`JsonStream`、`ImportSession`、`AppText` 以外的资源胶水等 |
| `localization` | 资源字符串/取词/语言切换/本地化文案归一 | `AppText`、`LocaleHelper`、`Licenses`、`LoadingWords` |
| `image-codec` | 图片尺寸/编解码/压缩/EXIF/相册保存/分享图渲染 | `AttachmentImport`、`ImageSize`、`SaveOriginalImage`、`MessageShareImages`、`ImageAspectRatios` |

> 说明：`ui-state` 枚举与 `UI_STATE` owner 的分工——**状态机/控制器/ViewModel 编排**用 `UI_STATE` owner；**不是状态机的纯展示派生/UI 策略**用 `KEEP_PLATFORM` + `ui-state`（`HistoryGrouping`、`ComposerPolicy` 等）。两者都不承载未迁共享规则。

### 4.3 `RUST_WRAPPER` 判定细则

必须同时满足：

1. 文件确实引用 `com.simplechat.core`（import 或全限定名均可；只出现在 KDoc/注释里不算）。
2. 规则在 Rust：模块真实存在、列出的 FFI 真实存在于生成的 Kotlin 绑定。
3. **Kotlin 侧没有规则 fallback/第二份实现**。允许保留的只有平台边界：
   - 输入收集、DTO/JSON/实体映射、`UiMessage` 编解码；
   - IO/字节/文件/ZIP/图片落盘、HTTP/重试/取消、DataStore apply、Compose snapshot 持有、本地化文案/时间格式/时钟/UUID/资源 ID；
   - 平台测试与薄封装（如 `ContextUsage` 的权重收集、`ChatboxV3` 的 `Backup*` 装配、`ExternalBackup` 的 ZIP/IO/错误文案/单文件 `sessions` 提取、`SettingsStore` 的 DataStore flow、`CompactionCheckpoint` 的文件校验、`Provider` 的显示名/DTO）。
4. 若文件里还留有任何**未迁共享规则**（哪怕只有一处），不能用 `RUST_WRAPPER` 掩盖，应拆出规则到 Rust，或整体标 `SHARED_RULE_PENDING` 并在理由里写清残留。`ConversationTitle.kt` 的 `AUTO_TITLES` 残留已清；`ContextCompaction.kt` 的 `targetDivisor/targetMaxChars` 与 `+8` 已随 P2-9 迁入 `compaction_plan`，现为 `RUST_WRAPPER`；`ChatViewModelPartsCompaction.kt` 余下的是宿主预算/溢出恢复/keepRecentMessages 编排，标 `UI_STATE` 并在理由列注明。

**9 个 `p13_states` 状态控制器**（`ChatAgentSessionStateController`、`ChatCompactionStateController`、`ChatContextStatsStateController`、`ChatConversationSettingsStateController`、`ChatFavoritesStateController`、`ChatFlagsStateController`、`ChatModelsStateController`、`ChatPresetsStateController`、`ChatTransientStateController`）归 `RUST_WRAPPER`：状态注册/恢复/派发规则都在 `chat_runtime::p13_states::chat_*_state`，Kotlin 只持有 Compose snapshot 与 DTO。其余 `Chat*Machine`/`Chat*Controller`（原 `chat_ui` 迁回 Kotlin 的 UI 状态）归 `UI_STATE`。

### 4.4 `SHARED_RULE_PENDING` 与基线

- 只允许**迁移清单里真实存在**的编号（脚本每次从 `docs/SHARED-RULES.md` 读取 `P[012]-\d+` 校验）。**当前无 PENDING（0/0）**；基线已收紧为 `PENDING_BUDGET = 0`、`PENDING_BASELINE = {}`。
- 新增 PENDING 需要**同时**改脚本里的 `PENDING_BUDGET` 与 `PENDING_BASELINE`（且理由要有迁移编号）。默认运行与 `--update-baseline` 都**不会**扩充；在 PR 里提高基线必须由 lead 显式改常量并说明迁移编号/计划。
- `--update-baseline` 只在当前 PENDING 集合是旧基线子集（纯收缩）时改写两个常量，并立即重跑校验；若存在任何违规（含新增 PENDING、未登记文件、RUST_WRAPPER 错误）会拒绝改写。
- 迁移完成后：删除 Kotlin 规则与重复测试 → 把行改成 `RUST_WRAPPER`（或 `UI_STATE`/`KEEP_PLATFORM`）→ 运行 `--update-baseline` 收紧 → 双实现探针自动变为 `clear`（见 §5.5）。

### 4.5 本轮容易混淆的边界（均已定并写明理由）

| 文件/问题 | 归类 | 理由 |
| --- | --- | --- |
| `ui/chat/ToolContractUx.kt`（UX 新增） | `UI_STATE` | G8 记忆三重门控/G12 损坏快照修复的纯状态推导；快照「允许/冻结/fail-closed」语义来自 Rust `agentSessionPlan`/`AgentSessionSnapshot`，本文件是 UI 与请求侧共用的薄判定/文案原因。已定稿为 UI 状态，**不**作为新 PENDING 扩张基线（0/0）。 |
| `ui/chat/CompactionResponse.kt`（收尾批次后） | `RUST_WRAPPER` | 压缩摘要请求的失败分类/输入上限提取已迁入 `chat_core::error_rules`（FFI `netCompactionFailurePlan`：401/402/403/404→PERMANENT、context-length/413→INPUT_LIMIT、429/5xx/retryable→TRANSIENT + `inputLimit`）；Kotlin 只留 Flow 收集/结束原因映射/`maxChars`/`trim`/empty 与回调编排。原 P1-2 残余已清零。 |
| `net/Provider.kt`（P0-7 后） | `RUST_WRAPPER`，但**有已知残留** | 内置表/合并/effort/窗口/端点规则全部走 `chat_core::model_registry`（+ settings_routing/endpoint_rules/image_route）。残留：`ReasoningWire.offLevels`（仅 UI 支持判定，注释自述待删）、`DEEPSEEK_FLASH`/`DEEPSEEK_PRO` 常量（UI 与 `ChatApi` 的 flash/pro 判定使用）、`adjustableTopP`（`ChatApi` 里决定 DeepSeek 是否发送 `topP` 的 DTO 采样门控）。这些不属于本轮 P0-7 证据里点名的规则；见 §7.4 / §9，建议 lead 评估是否随 P1-1/P0-5 收尾迁入 Rust。 |
| `net/ChatApi.kt` | `KEEP_PLATFORM` + `net-transport` | OpenAI/Responses 请求 DTO 组装与流式传输留平台（P0-6 明确边界）；工具定义来自 Rust `tool_definitions`，P0-5 后 `promptInstructionsPlan`、`modelListingPlan` 走 Rust；`topP` 门控残留见上。 |
| `data/import/ExternalBackup.kt`（P0-2 后） | `RUST_WRAPPER` | 自有单文件/ZIP 门走 `ownBackupFilePlan`，Chatbox 路由委托 `ChatboxV3`/`ExternalBackupParsing`（`chatboxPlanArchive`/`chatboxPlanSession`）；仅留 ZIP/IO、错误文案、单文件 V2 `sessions` 数组提取（P0-4 明确留平台）。DeepSeek 归档由 `ChatRepository.importExternal`/`DeepSeekHistory.open` 接管，不在本文件。 |
| `data/ChatRepositoryParts/ChatRepositoryExport.kt` | `RUST_WRAPPER` | 整会话 Markdown 头部/消息块/页脚布局与角色/附件占位由 `export_formats` 生成（`exportMarkdownHeaderPlan`/`MessagePlan`/`Footer`）；备份整包 JSON 规范化走 `ownBackupFileJson`；Kotlin 只做 DB 读消息、时间本地化、资源模板与流式写文件。 |
| `data/archive/DeepSeekArchive.kt` | `RUST_WRAPPER` | DeepSeek v3 兼容导出 manifest/树编号/桥节点/消息 JSON/图片命名/索引由 `export_formats` 生成（4 个 `deepseekExport*`）；Kotlin 只做 DB 读取、ZIP/文件/图片流式 IO 与回调。 |
| `ui/chat/ShareRenderBlocks.kt` / `ShareRenderBridge.kt` | `KEEP_PLATFORM(compose-layout)` + `RUST_WRAPPER` | 分享图 Markdown/公式/表格块拆分与 Compose/Canvas 排版留平台；文本项/分块/公式-代理对保护/是否用 Markdown 由 `p13_content::share_render` 的 `shareRenderPlan`/`shareSectionUsesMarkdown` 决定（`ShareRenderBridge.kt` 为薄适配）；原 `ShareRenderPlan.kt` 已删除。 |
| `data/Backup.kt`（P1-3 后） | `RUST_WRAPPER` | 备份格式 DTO/实体映射保留；`restorable` 摘要过滤走 `ownBackupRestorableCompactions`，导入冲突/清理决策已迁 `import_policy::planSessionImport`（宿主执行 DB 事务/删除/写入）。 |
| `ui/chat/ChatModels.kt`（P0-5 后） | `UI_STATE` | 已无 `com.simplechat.core` 直接引用，也无 `BAN_ENGLISH_THINKING_PROMPT`/`composedSystemPrompt` 实现：`composedSystemPrompt`/`enabledPresetContents` 委托 `ContextUsage.systemPresetPlan`（`contextSystemPresetPlan` → `prompt_assembly::system_preset_plan`）；`ContextStats` 派生 getter 读 Rust `contextStatsDerivedFromBase`；仅 UI 模型/映射，`usageCost` 已走 `pricing::cost`（P2-6 已迁）。 |
| `data/SettingsStore.kt` / `SettingsStorePlans.kt` | `RUST_WRAPPER` | 设置 decode/plan 走 `SettingsCore.decode`/`SettingsCore.plan`；`SettingsStoreModels/Writes/Profiles/ConfigWrites` 是 DataStore 模型/键表/apply，归 `KEEP_PLATFORM(room-io)`。 |
| `ui/history/HistoryGrouping.kt`、`ui/chat/ComposerPolicy.kt`、`ui/chat/MessageListEntry.kt`、`ui/chat/MessagePage.kt` | `KEEP_PLATFORM(ui-state)` | SHARED-RULES §2.3/§2.1 明确「默认留平台/展示派生可留」，且不属于任何 PENDING 项；按 §5.3 回迁要求写了 `rule-relocation`。 |
| `ui/chat/MessageShareFiles.kt`、`ui/chat/CrossChatMemory.kt`、`ui/chat/MessageShareImages.kt` | `KEEP_PLATFORM`（`platform-format`/`room-io`/`image-codec`） | 没有直接 `com.simplechat.core` 引用（分享文件名经 `ShareExport.shareExportFileName`，记忆检索经 `CrossChatMemorySession` 包装，分享图是 Canvas/Bitmap），按 owner 定义不做 `RUST_WRAPPER`。 |

## 5. 校验规则（脚本实际做什么）

1. **覆盖**：`data/**`、`net/**`、`ui/chat/**`、`ui/history/**`、`ui/settings/**` 下每个 `.kt` 必须登记；登记但文件不存在（stale row）、重复、路径不在审计根、非 `.kt` → 失败。未登记文件按路径列在 stderr。
2. **Owner/枚举/迁移编号**：owner 必须四选一；`KEEP_PLATFORM` 理由必须以 8 个枚举码之一开头；`SHARED_RULE_PENDING` 理由必须以迁移编号开头且编号存在于 `docs/SHARED-RULES.md`；理由/`rust_module_or_ffi` 不能为空（无 Rust 用 `-`）。
3. **PENDING 冻结**：`PENDING` 计数 ≤ `PENDING_BUDGET`；每个 PENDING 路径必须已在 `PENDING_BASELINE`（**即使总数没超预算，换一个新 PENDING 也失败**）；基线里有但当前不再是 PENDING 的路径 → `WARN [baseline]` 提示运行 `--update-baseline`；PENDING 数 < 预算 → `WARN` 提示可收紧。`--update-baseline` 只做子集收缩并重写脚本内两个常量。
4. **`RUST_WRAPPER` 结构校验**：文件引用 `com.simplechat.core`；`rust_module_or_ffi` 恰有一个 `|`、模块/FFI 均非空；模块路径格式 `crate::a::b` 且对应 `.rs`/`mod.rs` 存在；FFI 为绑定中的顶层函数或 `Interface.method`；不满足 → 逐条失败。
5. **回迁审查**（§5.3 可执行版）：文件内容含 `formerly Rust`、`former Rust`、`from the former Rust` 或 `原 Rust`（大小写不敏感、扫描注释）时：
   - `UI_STATE` / `KEEP_PLATFORM`：理由列必须含 `rule-relocation`（写明为何留平台），否则失败；
   - `SHARED_RULE_PENDING`：允许（有迁移编号，属于待迁回项）；
   - `RUST_WRAPPER`：失败（一边说规则在 Rust 一边留着回迁代码，必须二选一）。
6. **双实现探针**（§5.2）：见 §5.5。**只有 Rust 生产源码与 Kotlin 生产源码同时命中才告警**；匹配前剥离注释（`//`、`/* */`）避免 KDoc 提及误报；测试文件（`*_tests.rs`/`tests.rs`）不算 Rust 拥有；Kotlin 范围是 `app/src/main/java/**`。默认 `WARN [dual-implementation]` 不失败；`--strict-duplicates` 升级为失败。

### 5.5 精确双实现探针（8 个）

| 探针（Kotlin 符号） | Rust 拥有证据（生产源码） | 当前状态 | 说明 |
| --- | --- | --- | --- |
| `BAN_ENGLISH_THINKING_PROMPT` | `crates/chat-runtime/src/prompt_assembly.rs` 的 `pub const BAN_ENGLISH_THINKING_PROMPT` | **clear**（Rust 拥有，Kotlin 已无） | P0-5；若 Kotlin 再出现该常量 → 告警 |
| `AUTO_TITLES` | `crates/chat-runtime/src/conversation_title.rs:68 pub fn is_auto_title` | **clear**（死常量已删，`ConversationTitle.kt` 已改 `RUST_WRAPPER`） | P2-10 的 Kotlin 残留已清；若再出现该常量 → 告警 |
| `chatShareGroups`/`messageShareGroupsResponse`/`chatDeletionMessageIds`/`deletionMessageIdsResponse` | `pub fn (chat_)?share_groups` / `deletion_message_ids` | **clear**（Rust 已接管；Kotlin 旧符号/派生已删） | P1-4 已迁；旧符号名保留在探针防回潮 |
| `speechChunks` | `pub fn speech_chunks` | **clear**（Kotlin 旧符号退役并改名 `speechTextChunks`） | P2-3 已迁；探针防回潮 |
| `uniqueProfileName` | `pub fn unique_profile_name` | **clear**（Kotlin 旧实现已删，wrapper 改名 `resolveUniqueProfileName`） | P1-5 已迁；探针防旧名回潮 |
| `publicPage` | `pub fn public_page` | **clear**（Rust `publicUrl` 已接管；Kotlin 生产源码无该 symbol） | P1-1 已迁（`SearchAugmentation.kt` 改 `KEEP_PLATFORM`，仅保留网络抓取执行） |
| `resolveTurnToolPolicy` | `pub fn resolve_turn_tool_policy` / `turn_tool_policy_plan` | **clear**（Kotlin 生产源码已无该旧 symbol） | P1-1 已迁（`TurnToolPolicy.kt` 改 `RUST_WRAPPER`） |
| `targetDivisor` / `targetMaxChars` | `target_divisor` / `target_max_chars` | **clear**（Kotlin 数值/公式已删，走 `compactionPlan` 新 op） | P2-9 已迁；探针防回潮 |

> 探针是**精确符号表**：迁移一项就在 `DUPLICATE_PROBES` 加一行（Rust 证据 + Kotlin 符号）。不做函数体启发式、不按行数/关键字猜。当前 8 个探针**全部 clear**（`BAN_ENGLISH_THINKING_PROMPT`、`AUTO_TITLES`、`chatShareGroups`、`speechChunks`、`uniqueProfileName`、`publicPage`、`resolveTurnToolPolicy`、`targetDivisor`），**0 条告警**；`--strict-duplicates` 已通过。

### 5.6 非目标（明确不做）

- 不证明 `RUST_WRAPPER` 内部「一行规则都没有」——结构校验 + 人工 review（残留须写进理由/§7.4）；不做 `if/for` 语义正则。
- 不做行级归属、不做 FFI 行为/ABI 正确性测试（用 Rust 单测 + JVM 契约测试 + `gen-bindings.sh --check`）。
- 不覆盖测试代码、不覆盖非审计根；不判断迁移优先级（由 SHARED-RULES §3 决定）。
- 不改绑定、不运行 Gradle/cargo/设备。

## 6. 如何登记 / 迁移（操作手册）

### 6.1 新增一个 `.kt` 文件

1. 先看它做什么：调用共享规则（或作为 Rust plan 的适配）→ `RUST_WRAPPER`；平台能力 → `KEEP_PLATFORM`；UI 状态/编排 → `UI_STATE`；仍含未迁共享规则 → `SHARED_RULE_PENDING`（需迁移编号 + lead 加基线）。
2. 在 TSV 加 4 列行（TAB 分隔，`#` 注释可写说明），跑脚本；未登记会直接列出路径。
3. `RUST_WRAPPER`：写清 `模块1, 模块2 | ffi1, ffi2`；新 FFI 先 `bash scripts/gen-bindings.sh` 再登记。
4. 若注释里有「原 Rust / formerly Rust」：`UI_STATE`/`KEEP_PLATFORM` 的理由加 `rule-relocation: <理由>`；`PENDING` 有迁移编号即可；`RUST_WRAPPER` 不可带标记。
5. 跑 `python scripts/check_shared_rule_ownership.py --verbose`；失败按 stderr 修。

### 6.2 把一个 PENDING 迁完（示例：本轮 P1-1/P1-2/P2-6）

1. 删除 Kotlin 规则实现/重复符号（本轮删除 `TurnToolPolicy.resolveTurnToolPolicy` 旧名、`SearchAugmentation.publicPage`、`NetworkErrors`/`RequestBudget`/`Pricing` 本地规则、`ConversationTitle.AUTO_TITLES` 死常量）；Kotlin 改成薄 FFI 适配或仅保留平台执行。
2. 把 TSV 行改成 `RUST_WRAPPER`（或 `KEEP_PLATFORM`/`UI_STATE`）：
   - `TurnToolPolicy.kt` → `RUST_WRAPPER`，`chat_runtime::tool_policy | turnToolPolicyPlan`；
   - `SearchAugmentation.kt` → `KEEP_PLATFORM(net-transport)`，仅 URL 规则走 `publicUrl`/`webCandidateUrls`；
   - `NetworkErrors.kt`/`RequestBudget.kt`/`Pricing.kt` → `RUST_WRAPPER`（`chat_core::error_rules`/`request_budget`/`pricing`）。
3. `python scripts/check_shared_rule_ownership.py --update-baseline` → 本轮 PENDING 31→24，预算同步；探针 `publicPage`/`resolveTurnToolPolicy` 转 clear、`AUTO_TITLES` 转 clear。
4. 若文件拆出残留到别的文件：新文件必须同时登记；残留文件继续 PENDING（编号不变/更新说明）。
5. 其他 PENDING 同理；P1-4 等一组文件整体迁完后一次降基线。

### 6.3 新 PENDING（欠账）怎么加

- 必须对应 `docs/SHARED-RULES.md` §3 里真实存在的迁移编号（P0-x/P1-x/P2-x），或先由 lead 在迁移清单加项。
- 由 lead 在同一 PR 显式改 `PENDING_BUDGET` 与 `PENDING_BASELINE`（加路径），并写理由；CI/默认运行不会扩。
- `--update-baseline` 永不增加；若新 PENDING 不在冻结名单，默认与 `--update-baseline` 都失败。

## 7. 当前基线（2026-12-31 19:25 CST 复核快照）

### 7.1 总量与分布

| 目录 | KEEP_PLATFORM | RUST_WRAPPER | UI_STATE | SHARED_RULE_PENDING | 合计 |
| --- | ---: | ---: | ---: | ---: | ---: |
| `data/**` | 46 | 36 | 0 | 0 | 82 |
| `net/**` | 26 | 11 | 0 | 0 | 37 |
| `ui/chat/**` | 74 | 36 | 59 | 0 | 169 |
| `ui/history/**` | 6 | 0 | 3 | 0 | 9 |
| `ui/settings/**` | 36 | 1 | 27 | 0 | 64 |
| **合计** | **188** | **84** | **89** | **0** | **361** |

- `RUST_WRAPPER` 校验：84 个文件、82 个不同 Rust 模块、234 个不同 FFI 名（顶层函数 + 对象方法）全部在 `crates/` 与生成绑定中找到。
- 回迁审查：65 个文件带标记 → 全部为 `UI_STATE`/`KEEP_PLATFORM` 并写了 `rule-relocation`；`SHARED_RULE_PENDING` 0 个。
- 双实现：**0 条告警**；8 个探针 **全部 clear**（`BAN_ENGLISH_THINKING_PROMPT`、`AUTO_TITLES`、`chatShareGroups`、`speechChunks`、`uniqueProfileName`、`publicPage`、`resolveTurnToolPolicy`、`targetDivisor`）。
- PENDING 预算：**0 / 0**，冻结名单 0 条；无「基线过期」告警（本批收尾把 P1-6/P2-1/P1-2 残余的 5 条收紧掉：5 → 0；上一批 19 → 5）。

### 7.2 PENDING 按迁移项（0）

无。`PENDING_BASELINE` 已清空，`PENDING_BUDGET = 0`。

> 已完成并移出 PENDING 的批次：
> - **P1 批次**：P1-1、P1-2 主体、P1-3、P2-6、`AUTO_TITLES` 残留（`ConversationTitle`）。
> - **P2 小规则批次**：P1-5（`SettingsProfileNames`）、P2-4（`ContinuePolicy`）、P2-5（`SearchConsistency`）、P2-7（`AutoReadAloud`，规则进 Rust、文件 `KEEP_PLATFORM`）、P2-10（`ChatRepositoryConversations`）。
> - **并行批次**：P1-4（`ChatPresentationParts1` → `RUST_WRAPPER`；`ChatPresentation`/Parts2-4/`MessageShare` → `UI_STATE`；`MessageListEntry` 仍 `KEEP_PLATFORM`）、P2-2（`MessageIndexModel`/`MessageOutline` → `RUST_WRAPPER`）、P2-3（`SpeechChunks`/`TextChunks` → `RUST_WRAPPER`；`TextLayoutCore` 仅留 `messagePage` → `KEEP_PLATFORM` + `rule-relocation`）、P2-8（`ChatRepositoryShared` → `RUST_WRAPPER`，实际 6 条默认指纹）、P2-9（`ContextCompaction` → `RUST_WRAPPER`；`ChatViewModelPartsCompaction` → `UI_STATE`，目标公式/`+8` 已迁，残留编排判定已在理由列注明）。P0-2/P0-3/P0-4/P0-5/P0-6/P0-7 此前已落地，P0 已无 PENDING。
> - **收尾批次**：P1-6（`ChatRepositoryExport`/`DeepSeekArchive` → `RUST_WRAPPER`，`p13_content::export_formats` + FFI `exportMarkdownHeaderPlan`/`exportMarkdownMessagePlan`/`exportMarkdownFooter`/`deepseekExportManifestPlan`/`SessionPlan`/`MessagePlan`/`IndexPlan`）、P2-1（`ShareRenderPlan` 删除；`ShareRenderBridge` → `RUST_WRAPPER`，`p13_content::share_render` + FFI `shareRenderPlan`/`shareSectionUsesMarkdown`；`ShareRenderBlocks` → `KEEP_PLATFORM(compose-layout)`）、P1-2 残余（`CompactionResponse` → `RUST_WRAPPER`，`chat_core::error_rules` + FFI `netCompactionFailurePlan`）。**PENDING 5 → 0。**
>
> 另：`p13_content.rs` 1818 行已按域拆为 8 个 FFI 模块（最大 397 行），53 个旧导出逐一保留；收尾批次再新增 `crates/chat-core-ffi/src/export_formats.rs`、`crates/chat-core-ffi/src/share_render.rs` 两个 FFI 模块，总顶层导出 **258**。

### 7.3 双实现告警（当前）

```text
double implementation: 0 warning(s); 8 exact probe(s) armed
```

- 本轮删除 `AUTO_TITLES`、`publicPage`、`resolveTurnToolPolicy`、`uniqueProfileName` 旧实现，重命名 `speechTextChunks`/`resolveUniqueProfileName` 包装后，8 个探针全部 clear；`--strict-duplicates` 已通过，可直接接入 CI。

### 7.4 已知残留 / 边界（不在 PENDING 基线内，iOS 不要照抄）

1. **`net/Provider.kt` 的 `adjustableTopP` / `ReasoningWire.offLevels` / `DEEPSEEK_FLASH`、`DEEPSEEK_PRO`**：P0-7 已把表/推导/合并迁入 `chat_core::model_registry`；这三项是残留：
   - `adjustableTopP(model, thinking)` 被 `net/ChatApi.kt:333` 用来决定 DeepSeek wire 是否发送 `topP`（OpenAI DTO 采样门控）；
   - `ReasoningWire.offLevels = {"none","off","disabled"}` 仅被 UI 支持判定（`InputPanelsParts1.kt:127`、`ChatViewModel.kt:350`）使用，注释自述待删；
   - `DEEPSEEK_FLASH/PRO` 常量被 `ChatApi`、`ContextStats`、`TurnToolPolicy`、`ChatScreen`、`Onboarding` 用于 flash/pro 专属行为判定。
   这些未出现在 §3 P0-7/P0-5 证据里，故本轮仍归 `RUST_WRAPPER` 并在理由中注明；若 lead 认为 `adjustableTopP`/`offLevels`/flash-pro 判定属共享规则，建议在 P1-1（工具/请求路由）或后续模型能力项一并迁入 `model_registry`，并把 `Provider.kt` 标 PENDING/更新后收回。
2. **`ChatViewModelPartsCompaction.kt`**：归 `UI_STATE`，宿主预算/溢出恢复/`keepRecentMessages` 编排判定仍留 Kotlin；目标公式与 `+8` 已随 P2-9 迁入 Rust。它属于宿主编排边界，不计入 PENDING；iOS 需要按相同职责自写编排，但不要复制已迁公式。
3. **`ui/chat/CompactionResponse.kt`**：收尾批次后已是 `RUST_WRAPPER`（`netCompactionFailurePlan`），原 P1-2 残余已清零；若后续在 Flow 编排中发现新的共享分类规则，按新迁移项处理（基线 0 不可自行扩大）。
4. **`ui/chat/ToolContractUx.kt`**：归 `UI_STATE`（见 §4.5），最终按 UI 状态定稿，不扩基线。
5. **`ChatApi.kt` 的 `topP`/`adjustableTopP`**：与 `Provider.kt` 上条一并评估；当前 `KEEP_PLATFORM(net-transport)`，P0-6/P0-5 的 DTO/指令边界仍成立。
6. **`ui/chat/OpenAiReplay.kt`（Round 7）**：G4 历史 `reasoning_content` 回放/缺失时禁工具提示的纯函数，归 `KEEP_PLATFORM(net-transport)`——它是 OpenAI Chat Completions **线协议适配**，与 Kotlin 网络层一起实现，不是共享业务规则；iOS Swift 网络层需按 [TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.6 实现同一契约。G5 的块组装在 `net/WebToolLoop*.kt`（同属平台网络层）。若后续决定把整套工具循环迁到 Rust，再把这两处规则一起收进去，并同步更新 iOS 契约。

### 7.5 P1 + P2 + 并行 + 收尾批次的交接（已由 lead 收尾）

| 任务 | 处理结果 | 复核要点 |
| --- | --- | --- |
| P1-1（task-30，`p1-tool-policy`） | `TurnToolPolicy.kt` → `RUST_WRAPPER`（`chat_runtime::tool_policy | turnToolPolicyPlan`）；`SearchAugmentation.kt` → `KEEP_PLATFORM(net-transport)`（URL 规则走 `publicUrl`/`webCandidateUrls`）；旧 `resolveTurnToolPolicy`/`publicPage` 已从生产源码清除 | 探针 `resolveTurnToolPolicy`/`publicPage` 均 clear；`TurnToolPolicyPlan.officialDeepseek` 字段名与绑定一致（Kotlin 适配在绑定生成后修正） |
| P1-2 + P2-6（task-29，`p1-net-rules`） | `NetworkErrors.kt`/`RequestBudget.kt`/`Pricing.kt` → `RUST_WRAPPER`；FFI `net_policy.rs` 新增 `net*`/`requestBudget*`/`pricingCost`；`SearchAugmentation` 不在本任务；`CompactionResponse.kt` 当批保留 P1-2 残余，已由收尾批次清零 | 错误/预算/价格规则无 Kotlin fallback；`CompactionResponse` 现为 `RUST_WRAPPER`（`netCompactionFailurePlan`，§7.2） |
| P1-3（task-31，`p1-import-conflict`） | `ChatRepositoryImportSessions.kt`/`Backup.kt` → `RUST_WRAPPER`；Rust `import_policy::planSessionImport` 输出 JSON 计划字符串，Kotlin 解码后执行 DB 事务/保护草稿收藏；旧 `uniqueCopyTitle`/`withFreshIds` 等已删 | `planSessionImport` FFI 返回 `String?`（JSON），非对象；wire 契约见 [IMPORT-CONFLICT.md](IMPORT-CONFLICT.md) |
| iOS 契约（task-32，`ios-readiness`；lead 收尾） | `docs/IOS-PORT-PLAN.md`、`docs/IOS.md`、`ios/SwiftUISmoke/*`、`scripts/check_ios_smoke_contract.py` 已对齐当前 **258 顶层导出 / 35 record / 10 对象（39 方法）/ 19 分组**；收尾批次新增 10 个导出并同步 inventory 与总结 | 运行 `python scripts/check_ios_smoke_contract.py` → `IOS_SMOKE_CONTRACT_PASS`（258/10/39/35/16/5）；Mac 真机/模拟器验收仍待用户 |
| 导航栏沉浸（task-33，`nav-immersion`） | 根因为 AndroidX `enableEdgeToEdge(auto)` 重新打开 `isNavigationBarContrastEnforced`；`SystemBars.kt` 改显式 `SystemBarStyle.light/dark(TRANSPARENT)` 并在配置/insets/ON_RESUME/焦点/路由变化时重施 | 已在 API29 设备实测通过（浅/深 × 有/无壁纸 × 平板设置单/双栏/聊天/手机；64 张 `nav33-*`）；见 [TABLET-SETTINGS.md](TABLET-SETTINGS.md) §10 |
| P1-5/P2-4/P2-5/P2-7/P2-10（lead 收尾） | `SettingsProfileNames`/`ChatRepositoryConversations`/`ContinuePolicy`/`SearchConsistency` → `RUST_WRAPPER`；`AutoReadAloud` → `KEEP_PLATFORM`（规则走 Rust `auto_read`）；Rust 新增 `continue_policy`/`search_consistency`/`auto_read` 及 `settings_profiles::unique_profile_name`、`conversation_title::create_plan`；FFI 新增 8 个导出 | 旧 `uniqueProfileName` 包装改名 `resolveUniqueProfileName`（探针 clear）；`SEARCH_CONTRADICTION_STOP_REASON` 仅保留持久化标识；见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §5.2 |
| P1-4（`p1-import-conflict`） | 6 个 PENDING 文件全部收口：`ChatPresentationParts1` → `RUST_WRAPPER`（5 个新导出）；`ChatPresentation`/Parts2-4/`MessageShare` → `UI_STATE`（DTO/严格解码/映射/选择态），`Parts2`/`MessageShare` 带 `rule-relocation`；新增 `chat_presentation` Rust 模块（44 单测）+ FFI（2 契约测试）；`messageDeletionGroups` 批量化（`ChatScreen` 1 行接线） | 探针 `chatShareGroups` clear；`ChatPresentationTest` 66 项 + MessageDeletion/MessageShare 经 FFI 通过；`ChatViewModel` 无改动 |
| P2-2（`context-stats-rust`） | `MessageIndexModel`/`MessageOutline` → `RUST_WRAPPER`；新增 `p13_content::message_index`（36 单测）+ FFI 2 个导出；Kotlin 只留 DTO/严格解码/映射校验/本地化 label | 占位符/空白集/240 截断/收藏挂角由 Rust 锁定；`MessageIndexEntriesTest`/`MessageIndexModelTest`/`OutlineInteractionTest` 通过 |
| P2-3（`p1-net-rules`） | `TextLayoutCore` 仅留 `messagePage` → `KEEP_PLATFORM(ui-state)` + `rule-relocation`；`TextChunks`/`SpeechChunks` → `RUST_WRAPPER`；新增 `text_layout` Rust 模块（15 单测）+ FFI（3 单测，含 `TextChunksSession` 对象/`TextChunksAdvance` record/`TextLayoutError`）；旧 `speechChunks` 改名 `speechTextChunks` | 探针 `speechChunks` clear；`TextChunksTest`/`StreamingTextChunksTest`/`AutoReadAloudTest` 通过；旧边界怪癖保留 |
| P2-8/P2-9（`p1-tool-policy`） | P2-8：`ChatRepositoryShared` → `RUST_WRAPPER`；新增 `preset_catalog.rs`（`presetCatalogDefaults` + 3 record），默认指纹实际为 **6 条**（3 个 `cot-*` × 中英 2，不是旧文档的 9）；P2-9：`ContextCompaction` → `RUST_WRAPPER`，`ChatViewModelPartsCompaction` → `UI_STATE`（目标公式/`+8` 已迁，残余编排判定写明）；`compactionPlan` 新增 `outputTarget`/`detailLevels`/`candidateTokenTotal`/`cutIndexWithTokenCosts` op | 探针 `targetDivisor/targetMaxChars` clear；`PresetReconcileTest` 10 项、`ContextCompactionTest`/`CompactionCostTest` 通过；文档 `PRESETS-COMPACTION.md` |
| `p13_content.rs` 拆分（lead） | 1818 行单文件 → 8 个 FFI 模块（`message_tree_ffi`/`compaction_ffi`/`cross_chat_memory_ffi`/`content_ffi`/`backup_meta_ffi`/`chatbox_ffi`/`tools_stream_ffi`/`image_ffi`，最大 397 行）；53 个旧导出逐一保留，测试按域拆分 | `chat-core-ffi` 单测 85 + 8 集成全绿；绑定重新生成后 API 仅新增本批导出 |
| P1-6（`p1-import-conflict`） | `ChatRepositoryExport`/`DeepSeekArchive` → `RUST_WRAPPER`；新增 `p13_content::export_formats`（18 单测）+ FFI `export_formats.rs`（7 导出）；`ChatRepositoryExport` 同时复用 `ownBackupFileJson`；`Documents` 标题/角色名/时间戳由宿主传入 | 新增依赖 `icu_normalizer`（已有锁文件传递依赖）；`ExportFormatsTest` + 原有 `DeepSeekArchiveTest` 通过；见 [EXPORT-FORMATS.md](EXPORT-FORMATS.md) |
| P2-1（`p1-tool-policy`） | 删除 `ShareRenderPlan.kt`；新增 `p13_content::share_render`（13 单测）+ FFI `share_render.rs`（2 导出）；`ShareRenderBridge` → `RUST_WRAPPER`；`ShareRenderBlocks` → `KEEP_PLATFORM(compose-layout)` | `ShareRenderBlocksTest` 改 FFI 契约通过；见 [SHARE-RENDER.md](SHARE-RENDER.md) |
| P1-2 残余（`p1-net-rules`） | `chat_core::error_rules` 新增压缩失败分类/上限提取；`net_policy.rs` 新增 `netCompactionFailurePlan`；`CompactionResponse.kt` → `RUST_WRAPPER`，删 Kotlin regex | `CompactionResponseTest` 保留 6 项语义 + 2 项 FFI 契约；见 [ERROR-POLICY.md](ERROR-POLICY.md) §2.7 |
| P0-2/P0-3/P0-4/P0-5/P0-6/P0-7 | 均已落地；P0 无 PENDING | 绑定已重生成（258 顶层/35 record/10 对象/16 enum）；`BINDINGS_UP_TO_DATE` |

**lead 最终验证序列建议**：

```bash
# 1) 绑定最新（RUST_WRAPPER 的 FFI 校验依赖它）
bash scripts/gen-bindings.sh --check        # 若并行新增 FFI 还没生成：先 bash scripts/gen-bindings.sh
# 2) 归属守卫 + 自测
python scripts/check_shared_rule_ownership.py --verbose
python scripts/tests/test_check_shared_rule_ownership.py
# 3) 若 PENDING 因迁移完成而减少（--verbose 出现 baseline 警告）
python scripts/check_shared_rule_ownership.py --update-baseline
# 4) 严格双实现门禁（当前 0 告警）
python scripts/check_shared_rule_ownership.py --strict-duplicates
```

## 8. 接线建议（CI / 发布前）

仓库当前没有 `.github`（与 SHARED-RULES §5.7 一致）。建议：

1. **加入统一验证命令**（由 lead 写入 `docs/ARCHITECTURE.md` §6 与发布前检查，本文件不改该文档）：
   ```bash
   bash scripts/gen-bindings.sh --check
   python scripts/check_core_boundaries.py
   python scripts/check_native_ui_guards.py
   python scripts/check_shared_rule_ownership.py --strict-duplicates
   python scripts/tests/test_check_shared_rule_ownership.py
   ```
   顺序：绑定检查/生成在归属检查之前；归属检查与 core/UI guards 并列，不依赖 Gradle/cargo/设备，可在任意机器跑。
2. **CI workflow（未来引入 `.github` 时）**：
   ```yaml
   - name: Shared-rule ownership guard
     run: python scripts/check_shared_rule_ownership.py --strict-duplicates
   - name: Ownership guard self-tests
     run: python scripts/tests/test_check_shared_rule_ownership.py
   ```
   当前基线已 0 告警，CI 直接使用 `--strict-duplicates`。
3. **pre-push / 本地钩子**（可选）：
   ```sh
   python scripts/check_shared_rule_ownership.py --strict-duplicates || exit 1
   ```
   注意：本地钩子若在未重生成绑定时运行可能因新 FFI 失败——先 `bash scripts/gen-bindings.sh`。
4. **只由迁移 PR 运行 `--update-baseline`**，绝不在 CI 中运行（CI 只能检查不能扩基线；`--update-baseline` 本身也只缩）。
5. **PR 审核**：沿用 SHARED-RULES §5.6 五问；本清单对应检查：①登记了吗 ②owner 对吗 ③RUST_WRAPPER 的模块/FFI 真实吗 ④回迁是否写 `rule-relocation` ⑤PENDING 是否有迁移编号且未增基线。触及 `PENDING_BASELINE`/`PENDING_BUDGET` 的 diff 需 lead 明确批准。
6. **迁移 PR 的完成定义**：删除 Kotlin 规则 + 重复单测 → 行改 `RUST_WRAPPER`（或 `UI_STATE`/`KEEP_PLATFORM`）→ `--update-baseline` → 双实现探针 clear（或按需在 `DUPLICATE_PROBES` 加新探针）→ 更新 `docs/SHARED-RULES.md` §3 状态（lead 汇总）。

## 9. 维护与限制

- **维护者**：PENDING 基线、owner 判定争议、`DUPLICATE_PROBES` 表由 lead 把关；任何迁移完成时同步清单/基线/探针。
- **零依赖**：仅 Python 3.11+ 标准库（`argparse`/`re`/`pathlib`/`subprocess` 等；现有 `check_core_boundaries.py` 已用 `tomllib`，仓库 Python 版本满足）；Windows/Linux 均可。脚本路径用 `Path(__file__).resolve().parent.parent` 定位仓库根。
- **绑定解析假设**：读 `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt`；顶层函数为 `` fun `name`( ``，对象方法在 `public interface XInterface { ... companion object }` 内。若未来 UniFFI 生成格式/命名改变，改 `parse_bindings()` 并在 fixture 测试里补用例。
- **注释剥离**：双实现探针匹配前移除 `//` 与 `/* */`（保留行号）以避免 KDoc 误报；极端情况（字符串字面量里含 `//` 或 Kotlin raw string 内有块注释）可能被截断而漏报，属低风险；探针是精确符号表，不依赖这一启发式做语义判断。
- **迁移编号来源**：`SHARED_RULE_PENDING` 校验依赖 `docs/SHARED-RULES.md` 中存在对应 `P[012]-\d+`；文档缺失会直接失败（提示补文档/编号）。新增迁移项需先写进 §3。
- **结构性而非语义性**：`RUST_WRAPPER` 只校验「引用 + 模块存在 + FFI 在绑定」；不能证明没有残留规则。残留必须靠理由列、双实现探针与人工 review 发现（如 `Provider.kt` 的 `adjustableTopP`/`ReasoningWire`/flash-pro 常量仍在，已在 §7.4 明示；`CompactionResponse.kt` 的 P1-2 残余则已在收尾批次清除）。
- **范围外**：`db/`、`ui/common`、`ui/favorites`、`ui/theme`、`ui/onboarding`、`ui/markdown`、`ui/RootScreen.kt` 等不在审计根；若扩范围，改 `AUDIT_ROOTS` 并补登记/基线。
- **重命名/移动**：同步改 TSV 的 `path`；若原为 PENDING，还需为旧路径/新路径处理基线（`--update-baseline` 只收缩，重命名属于换路径：先改 TSV 为新路径，PENDING 集合会含新路径 → 需 lead 显式改 `PENDING_BASELINE` 旧→新，或先临时把旧行保留？——**推荐**：重命名与迁移同 PR 时直接删除/改判并 `--update-baseline`；纯重命名由 lead 在基线里替换路径并重跑）。
- **与审计文档的关系**：SHARED-RULES §3 决定「该不该迁」，本守卫决定「现在归谁、有没有偷偷增加欠账/双实现/无理由回迁」。两者需同步更新（迁移完成时改 §3 状态 + 本清单 + 基线）。

---

**相关文件**：[SHARED-RULES.md](SHARED-RULES.md)（审计与迁移清单）、[ARCHITECTURE.md](ARCHITECTURE.md)（验证命令接线，由 lead 汇总）、[scripts/shared-rule-ownership.tsv](../scripts/shared-rule-ownership.tsv)、[scripts/check_shared_rule_ownership.py](../scripts/check_shared_rule_ownership.py)、[scripts/tests/test_check_shared_rule_ownership.py](../scripts/tests/test_check_shared_rule_ownership.py)。
