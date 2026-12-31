# iOS 移植计划：Android 功能 → Rust FFI → Swift 宿主

> **快照**：2026-12-31 19:20 CST，工作区 HEAD `1b63cef` + P1-6/P2-1/P1-2 残余迁移改动（P1-5/P2-4/P2-5/P2-7/P2-10 + P1-4/P2-2/P2-3/P2-8/P2-9 已在 `1b63cef`；整会话 Markdown/DeepSeek 导出、分享图文本、压缩失败分类本批迁入；绑定于 19:14 重新生成，工作区尚未提交）。
> **绑定基线**：`bindings/swift/ChatCoreFFI.swift`（2026-12-31 19:14 重新生成，当前未手改；集成前以 `bash scripts/gen-bindings.sh --check` 为准）。
> **实测口径**：`259` 个顶层函数 + `10` 个有状态对象（`39` 个实例方法）= `298` 个可调用导出；另有 `35` 个数据 record、`11` 个普通 enum、`5` 个错误 enum（`CatalogError` / `DeepSeekError` / `RuntimeException` / `SettingsError` / `TextLayoutError`）。Kotlin `SHARED_RULE_PENDING` 当前为 `0`（冻结基线 0/0；双实现探针 0 告警且 8/8 clear），**实时数量以 `python scripts/check_shared_rule_ownership.py` 为准**。
>
> **维护约定**：Rust FFI 变化后先在 Mac/CI 执行 `bash scripts/gen-bindings.sh` 重生成绑定，再更新本文的 `ios-ffi-inventory` / `ios-ffi-objects` / `ios-ffi-types` 清单与三处 `ios-ffi-summary`，最后跑 `python scripts/check_ios_smoke_contract.py`。**绑定生成物是唯一 API 权威**；本文清单与 smoke 只是它的可校验快照。
>
> 当前校验（本次产出时）：

```text
IOS_SMOKE_CONTRACT_PASS
binding: top-level=259 objects=10 object-methods=39 records=35 enums=16 error-enums=5
```

<!-- ios-ffi-refs: ModelCatalog, ModelInfo, RemoteModelMetadata, ModelCapabilityOverride, CatalogError, DeepSeekError, RuntimeException, SettingsError, ConversationCheckpoint, ModelMetadata, SettingsPlan, SettingsCore, ConversationRuntime, DeepSeekSessionScanner, DeepSeekShareScanner, DeepSeekMessageReader, CompactionBatch, CrossChatMemory, SpeechPcmGate, SpeechPcmWriter, DeepSeekSessionScanner.feed, DeepSeekSessionScanner.finish, DeepSeekShareScanner.feed, DeepSeekShareScanner.finish, DeepSeekMessageReader.feed, DeepSeekMessageReader.finish, SettingsCore.decode, SettingsCore.plan, ConversationRuntime.beginTurn, ConversationRuntime.pushStream, CompactionBatch.call, CompactionBatch.free, CrossChatMemory.call, CrossChatMemory.free, SpeechPcmGate.write, SpeechPcmWriter.feed -->

## 1. 结论与边界

1. **iOS 只写外壳与平台能力，不重写业务规则。** 共享规则都在 Rust `chat-core` / `chat-runtime`，经 `chat-core-ffi` 的 UniFFI 导出给 Swift；UI、DB、网络、文件、Keychain、音视频、分享、通知、本地化由 Swift 负责。Android 的 Kotlin 规则实现即使还在（PENDING），也**不能**作为 iOS 复用来源。
2. **P0 全部迁移件在 Rust/FFI 中齐备**：P0-1（上下文统计口径）、P0-2（自有备份/归档）、P0-3（DeepSeek 导入/分享）、P0-4（Chatbox V3/V2）、P0-5（提示词/请求装配）、P0-6（Anthropic 流事件 + 工具契约）、P0-7（模型能力目录）均有对应 FFI 导出（§3、[IOS.md](IOS.md) §6.1）。P0-1 的输入收集/自动压缩编排、P0-2 的 ZIP/字节 IO 按设计留宿主，不是漏迁。
3. **iOS 尚未在 Mac 编译/验收。** 当前仓库只有 SwiftUI 样例源码、XCFramework 脚本与 Swift 绑定；本计划与 `scripts/check_ios_smoke_contract.py` 是 Windows 上可做的静态契约检查，不能替代 Xcode 编译与模拟器/真机验收。
4. **iOS 首个版本可以直接依赖的共享面**：设置/连接路由、模型目录、提示词与请求装配、回合工具策略/URL（P1-1）、错误分类/预算/压缩失败分类/费用（P1-2 + P2-6）、Anthropic/OpenAI 流事件解析、上下文统计与压缩计划、ConversationRuntime、自有备份/导入冲突计划（P1-3）/DeepSeek/Chatbox 导入、整会话 Markdown/DeepSeek 导出（P1-6）、分享图文本计划（P2-1）、复制/分叉/回收站、分享 Markdown/纯文本、WebDAV 路径与同步计划、语音与 PCM 对象。**当前 PENDING 为 0**，剩余风险集中在 §6 的协议边界（G4/G5 已代码修复但真实 key 未实测、Swift 需实现同一契约）与宿主边界（§4）。
5. **不要**在 Swift 里重写 P1/P2 规则：规则层已全部进 Rust（PENDING 0）。iOS 只做 DTO 解码、UI、网络、IO、平台能力；若发现某条行为缺 FFI，先补 Rust 导出与绑定/契约，不要在 Swift 复制实现。

## 2. 当前 UniFFI 导出盘点

### 2.1 计数口径

- **顶层函数 = 259**：Swift 生成文件中 `public func <name>(`，排除 62 个生成辅助（`FfiConverterType*_lift` 等）不计入。`public func` 声明总数 321。
- **有状态对象 = 10**：`open class`（均带 `*Protocol`）；**实例方法 = 39**（`open func`，含 `free()`；不含 Swift 自动合成的 `deinit` / `uniffiCloneHandle` / `NoHandle`）。构造入口 11 个：8 个 `convenience init`（新增 `TextChunksSession(maxChars:)`）+ 1 个 `withLimits` 静态工厂 + 2 个顶层工厂（`compactionBatchNew` / `crossChatMemoryNew`，已计入 259）。
- **record = 35**：`public struct` 去掉 `FfiConverter...`；**enum = 16**：11 个普通 enum + 5 个 `Swift.Error` enum（`CatalogError`、`DeepSeekError`、`RuntimeException`、`SettingsError`、`TextLayoutError`）。
- 只读对账（**Round 11 新增 `toolContractPlan` 后重新生成绑定**）：`crates/chat-core-ffi/src/*.rs` 的 `#[uniffi::export]` 顶层 `pub fn` 为 259 个，与 Swift 顶层函数 259/259 对应；10 个 `#[derive(uniffi::Object)]` 与 10 个 `open class` 对应。该对账为一次性人工脚本核对；入库的 `check_ios_smoke_contract.py` 只解析 Swift 绑定。
- **P1 + P2 + 并行 + 收尾 + Round 11 均已合并进绑定**：相对 P1 批次 230 导出，P2 小规则批次 +8；并行批次 +10（`chat*Response`/`chatShareGroupAvailable`、`messageIndex*`、`presetCatalogDefaults`、`textChunks`/`speechTextChunks` + 对象 `TextChunksSession` + record `TextChunksAdvance`/`PresetCatalogDefaults`/`PresetCatalogEntry`/`PresetRetiredFingerprints` + 错误 enum `TextLayoutError`）；收尾批次 +10（3 个 Markdown 导出、4 个 DeepSeek v3 导出、2 个分享图计划、1 个压缩失败分类）；Round 11 +1（`toolContractPlan`：G8/G12 工具契约与记忆门控共享计划）。当前 **259** 顶层导出、**35** record、10 对象/39 方法、16 enum（含 5 个 `Swift.Error`）。清单、三处 `ios-ffi-summary` 与校验脚本均已同步。

### 2.2 有状态对象、构造与生命周期

| 对象 | 构造入口（Swift） | 实例方法 | 内部状态 | 生命周期与释放 | 错误 |
| --- | --- | --- | --- | --- | --- |
| `SettingsCore` | `SettingsCore(restoreStoredJson:)` | `decode(payloadJson:)`、`plan(command:)`、`publishStoredSettings(settingsJson:)`、`resetStoredSettings()`、`snapshot()`、`storedSnapshot()` | 解码后的 `StoredSettings` 快照 + chat 域 stored-settings root；一个 Rust `Mutex` 保护 | 应用/设置作用域持有；`restoreStoredJson` 传上次 `storedSnapshot()`；`decode` 先读原始 DataStore 偏好，再 `plan` 生成 typed patches，宿主 apply 后 `publishStoredSettings`。无显式 close，`deinit` 释放 | `SettingsError`（`decode`/`plan`/`publish`/`storedSnapshot`）；`snapshot()` 返回 `String?` |
| `ConversationRuntime` | `ConversationRuntime()`；`ConversationRuntime.withLimits(maxEvents:maxBytes:)` | 16 个：`activeConversation()`、`createConversation`、`openConversation`、`appendMessage`、`beginTurn`、`pushStream`、`appendTurnBlocks`、`resetTurn`、`cancelTurn`、`finishTurn`、`checkpoint`、`load`、`messages`、`pollEvents`、`latestCursor`、`pendingEventCount` | 会话/消息/事件环形队列/当前进行中回合；整状态一个 `Mutex`；事件队列默认 2000 条 / 1MB | 每个 app 进程一个实例（或按窗口一个）长期持有；启动时 `load(checkpoint:)` 或 `create/open`；切会话用 `openConversation`；后台落库用 `checkpoint`；`cancelTurn` 非阻塞，随后由宿主 `finishTurn(.cancelled)` 提交部分回复；无显式 close，`deinit` 释放 | `RuntimeException`（`InvalidState`/`NotFound`/`StaleSequence`/`SequenceGap`/`InvalidInput` 等）；`pollEvents` 用 `RuntimeEvent.resync` 处理游标过期/跨 runtime |
| `DeepSeekSessionScanner` | `DeepSeekSessionScanner()` | `feed(chunk:)`、`finish()` | 增量 JSON 事件扫描器（Pass 1）；`Mutex<Option<SessionScanner>>` | 流式读 DeepSeek 导出 session JSON：按 16–64KB 块 `feed`（UTF-16 代理对不能拆块），最后 `finish()` 返回 scan JSON 并**消费状态**；之后 `feed/finish` 抛 `Parse("already finished")`。`finish` 后立即丢弃对象即可；无显式 close | `DeepSeekError.Parse` |
| `DeepSeekShareScanner` | `DeepSeekShareScanner()` | `feed(chunk:)`、`finish(shareId:fallbackTitle:now:)` | 单遍分享 payload 扫描器；`Mutex<Option<ShareScanner>>` | `feed` 分享接口响应体分块；`finish` 传 `shareId`、宿主本地化兜底标题、宿主毫秒时间，返回 `{title,messages,attachments,excerpt,plan}`；`finish` 消费状态；映射 `ShareUnavailable` / `ShareNoText` / `Parse` 到本地化文案 | `DeepSeekError`（`ShareUnavailable` / `ShareNoText` / `Parse`） |
| `DeepSeekMessageReader` | `DeepSeekMessageReader(mode:planJson:sessionId:)` | `feed(chunk:)`、`finish()` | 增量消息读取器（Pass 2）；`mode` 为 `"EXPORT"` 或 `"SHARE"`，`planJson` 来自 `deepseekPlanSession` 或分享 `finish` 的 `plan` | 构造本身不抛错；非法 mode/plan 在首次 `feed`/`finish` 以 `Parse` 失败。逐块 `feed` 返回**本块完成的消息 drafts JSON 数组**（无则 `[]`），宿主须立即落库；`finish()` 只做 EOF 校验并释放 reader，不返回 drafts；之后调用报 `already finished`。`sessionId` 用原始 id（`"s1"` 或 `"share-abc"`） | `DeepSeekError.Parse` |
| `CompactionBatch` | 顶层 `compactionBatchNew(requestJson:)`（无效输入→`nil`） | `call(requestJson:)`、`free()` | 压缩批处理会话（checkpoint/窗口/system/budget）；`call` 依次执行 `snapshot`、`beginLevel`、`nextRequest`、`accept`、`pushSegment`、`finishChunks`、`fail`、`finishLevel` 等 op | 一个压缩流程一个对象；**流程结束或失败必须 `free()`**（返回是否释放了活会话）；`free` 后 `call` 返回 `nil`，`free` 再次调用为 `false`；`deinit` 兜底释放 | 无抛出；无效 JSON/未知 op/已释放 → `nil` |
| `CrossChatMemory` | 顶层 `crossChatMemoryNew(requestJson:)`（无效→`nil`） | `call(requestJson:)`、`free()` | 跨对话记忆检索会话（`{"query":...,"limit":...}`）；`call` 的 op 为 `plan` / `add` / `finish` | 同上：搜索流程结束 `free()`；未先 `plan` 的 `call` 或 `free` 后 `call` 返回 `nil`；`deinit` 兜底 | 无抛出；无效→`nil` |
| `SpeechPcmWriter` | `SpeechPcmWriter()` | `feed(buffer:length:)`、`commit(bytes:)`、`bytesWritten()` | PCM 写入状态：帧对齐、跳过 WAV 头、字节计数 | 一个 TTS 流一个对象；`feed` 返回可交给 `AudioTrack` 的完整偶数字节帧（`length < 0` 视作 0，超长 clamp）；`commit(bytes:)` 记录实际已写字节（负数视作 0）；`bytesWritten()` 为累计已提交字节（不含 carry/WAV 头）；无显式 close | 无抛出；越界/负长度按上述 clamp 语义 |
| `SpeechPcmGate` | `SpeechPcmGate(preRollBytes:)` | `write(buffer:offset:length:)`、`finish()`、`isStarted()` | PCM 播放门控/预卷缓冲状态（`preRollBytes < 0` 视作 0） | 一个播放流一个对象；`write` 返回 `PcmGateActions {write, start}`（`write` 为可写字节、`start` 表示随后应启动播放），末尾 `finish()` 刷新未达预卷门槛的短流；`isStarted()` 查是否已开始播放；无显式 close，对象释放即释放 | 无抛出；负 offset/length 视作 0，末尾 clamp |
| `TextChunksSession` | `TextChunksSession(maxChars:)`（`maxChars < 2` 抛 `TextLayoutError.InvalidMaxChars`） | `advance(text:)` | 流式文本分块缓存：`source`、已封口块、`sealed_start`、`reported`（`Mutex` 保护） | 一个流式文本视图一个对象；每帧 `advance` 传完整文本，返回 `TextChunksAdvance {reset, newlySealed, tail}`；非前缀替换会 `reset=true` 并重建缓存；无显式 close，`deinit` 释放（不要用 `uniffiCloneHandle`/`noHandle`） | 构造函数抛 `TextLayoutError`；`advance` 无抛出 |

**通用规则**

- 绑定对象均为 `@unchecked Sendable` 的 `open class`，Rust 内部按需用 `Mutex`；**同一对象的调用必须保持逻辑顺序**（尤其 scanner/reader 的 `feed` 顺序、`CompactionBatch.call` 的状态机顺序）。重活放后台队列/`Task.detached`，不要在 SwiftUI `body`/主线程同步调用。
- 除了明确暴露的 `free()`，释放都由 Swift ARC（`deinit`）触发；**不要**用 `uniffiCloneHandle` / `init(noHandle:)`（生成绑定内部使用，`noHandle` 对象传给 FFI 会崩）。
- 顶层 `throws` 共 6 个：`parseModelListing`（`CatalogError`）、`agentSessionEncode` / `agentSessionPlan` / `webSearchStatePlan`（`SettingsError`）、`textChunks` / `speechTextChunks`（`TextLayoutError`）；其余顶层函数用 `Optional` 表示拒绝（`nil`）或返回带 `errorKind`/`Error` 的结果 JSON；对象入口的错误类型见上表（`SettingsError` / `RuntimeException` / `DeepSeekError` / `TextLayoutError`；`TextChunksSession(maxChars:)` 构造也抛 `TextLayoutError`）。Swift 侧不得把 `nil` 当空对象继续用。

### 2.3 顶层函数全量清单（259，按领域）

**纯函数、无状态、不触网/不读写文件**：除上表 10 个对象的 39 个方法外，259 个顶层函数全部属于此类；绝大多数输入/输出是 JSON string + `Optional`，输入 JSON 坏、类型不符或未知 op 返回 `nil`。少数不是 JSON plan 的纯计算也在清单中（如 `tokenWeight`、`resolveModelInfo`、`dav*`、`voiceIsConfigured`、`apiKey*`、`resolveThinkingExpanded`/`thinking*`、`pricingCost`），仍是无状态纯函数。

```ios-ffi-inventory
# 1. 模型目录与能力解析（17）
parseModelListing — 解析 provider `/models` listing（`data`/`models` 数组/网关 map）→ ModelCatalog；失败抛 CatalogError
clampOutputTokens — 将请求输出 token 预算钳制到模型上限；非正请求→nil
claudeAdaptiveModel — 由模型 id 推导 Claude adaptive-thinking 规格
compatibleBaseline — 仅由模型 id 推导 Gemini/Claude/GPT/legacy 基线能力
defaultContextWindow — 未知模型的保守上下文窗口（128000）
disabledReasoningEffort — thinking 关闭时发送的 effort（显式 off 档优先，否则最低必填）
knownModels — provider 内置能力表（DEEPSEEK / OPENCODE_GO / CUSTOM）
mergeModels — 远端模型 id 与内置表合并
minimumRequiredEffort — thinking 开启时不得低于的最低 effort
modernClaudeBaseline — 现代 Claude 基线能力（4.5 / 4 / 3.7 家族）
modernGptBaseline — 现代 GPT 基线能力（限制 / effort / completion field）
pickerModels — 选择器列表：远端 id 去重优先，再补内置
providerDefaultBaseUrl — provider 默认 base URL
providerDefaultModel — provider 默认模型 id
providerModelListNeedsAuth — `/models` 是否需要鉴权
resolveModelInfo — 单模型能力解析（manual override > remote metadata > 内置/基线 > 默认）
resolveReasoningEffort — 请求 effort 匹配最近可用档位
# 2. 设置、连接与请求路由（42）
agentSearchRouteResolve — 搜索路由（native / bridge 等，由 base/model/style/imageTool/independent 决定）
agentSessionEncode — agent-session 契约规范编码（schemaVersion=1；补 createdAt）；抛 SettingsError
agentSessionParse — 解析持久化 agent-session 契约；补 createdAt
agentSessionPlan — 生成冻结工具契约 JSON（请求带 nowMillis）；抛 SettingsError
anthropicMessagesUrl — Anthropic messages 端点
apiKeyFirstIllegalCode — 首个不能进 HTTP header 的码点；干净→nil
apiKeyIsHeaderSafe — API key 是否可安全放入 header
apiKeyNormalize — API key 规范化
apiStyleResolve — 解析 wire 协议（ANTHROPIC / OPENAI / OPENAI_RESPONSES）
chatCompletionsUrl — Chat Completions 端点
claudeVersionFor — Claude 请求头版本（不适用→nil）
effectiveModelId — 请求实际使用的 model id
imageConnectionBase — 生图连接 base 解析结果（ok/url/error）
imagePreviewAspectRatio — 生图预览宽高比；不可得→nil
isOfficialDeepseekEndpoint — 是否官方 DeepSeek 端点
isOfficialOpenaiEndpoint — 是否官方 OpenAI 端点
modelListingPlan — `/models` 请求计划 JSON（url / headers / …）
modelsUrl — `/models` 端点
nativeImageAdapter — 原生生图 adapter 选择
normalizedGeminiModel — Gemini 模型 id 归一
normalizedOpenAiModel — OpenAI 模型 id 归一
officialChatRoot — 官方 chat root（非官方→nil）
officialFlash — 是否官方 Flash（端点 + 模型）
openAiVersionedBase — OpenAI 版本化 base
resolveThinkingExpanded — 解析 thinking 展开态（override > 策略）
responsesUrl — Responses 端点（不可用→nil）
searchApiConfigured — 搜索 API 配置是否可用
serviceApiEndpoint — 搜索/服务端点拼接（不可用→nil）
settingsModelIdsDecode — 换行分隔模型 id → [String]
settingsModelIdsEncode — [String] → 换行分隔（去重、上限 500）
settingsUniqueProfileName — 新建配置默认名去重（trim、首个空位编号，P1-5）
shouldAnimateThinkingExpand — thinking 展开动画判定
supportsAnthropicPromptCaching — 端点是否支持 Anthropic prompt caching
supportsOpenAiSearchTool — 端点/模型/风格是否支持 OpenAI 搜索工具
thinkingEffectiveAfter — 生效的 after 展开策略名
thinkingEffectiveDuring — 生效的 during 展开策略名
thinkingExpandedByDefault — thinking 默认展开判定
thinkingFromLegacyAutoCollapse — 旧 autoCollapse → ThinkingPolicy
toolContractPlan — G8/G12 工具契约共享计划：记忆契约分类（legacy/允许/冻结/损坏）、真实准入、开关 UI 状态与原因、预取注入、修复入口与重建安装判定（camelCase JSON）
usesAutomaticOpenAiSearch — 是否自动 OpenAI 搜索
usesGeminiInteractions — 是否使用 Gemini Interactions
webSearchStatePlan — 搜索状态计划（automatic/supports/liveSwitch/effective/canToggle）；抛 SettingsError
# 3. 提示词、消息、时间线与标题（34）
anthropicContentPlan — Anthropic content-block 构造计划
anthropicRequestPlan — 完整 Anthropic 请求装配计划
anthropicSamplingPlan — Anthropic sampling 预算计划
anthropicTurnsPlan — Anthropic turns 清洗/分组计划
attachmentTokenSummary — 附件 token 估算（未知二进制按尺寸，不猜）
conversationCreatePlan — 新建会话 title/systemPrompt 归一（空白标题用宿主本地化默认，P2-10）
generatedImageHeadContext — 生成图引用的 head-context 说明
generatedImageRecentId — 回溯最新生成图消息（显式引用 6 条，否则 1 条）
imageIntentPlan — 生图意图分类与工具暴露
latestReminderFormat — 组装 `date,weekday,region,platform,language` reminder
latestReminderNormalizeRegion — 归一自由文本 region（防逗号注入）
messageEditableReasoning — 编辑弹窗 thinking 初值；不可编辑→nil
messageInheritedThinking — 取原 assistant 回复的继承 thinking blocks
messageInheritedThinkingForEdit — “编辑并继续”的继承 thinking（尊重已编辑 reasoning）
messageIsSendableOutgoing — 出站消息是否有可发送内容
messageMarkInheritedThinking — 追加 inherited-thinking 后缀（只一次）
messageRewriteTimelineReasoning — 用编辑后的 reasoning 重写 timeline
messageRewriteTimelineText — 用编辑后的 text 重写 timeline answer 文本块
messageShouldAttachVisualFollowUp — 仅最新无图 user 消息附加 visual follow-up
promptInstructionsPlan — 每轮 OpenAI/Responses app instructions 与插入位置
promptPlan — 提示词与请求装配（system 块/Anthropic system/消息过滤/记忆注入/尾注/G4 reasoning 计划）。G10：输入 `memoryHistory:[{messageId,text}]` 回放历史 user 的已注入记忆（字节稳定），最新 user 用当前 `memoryText`；输出 `memoryPrefixes:[{messageId,prefix}]`（旧 `memoryMessageId/memoryPrefix` 保留兼容）
replyTimelinePlan — 回复 blocks → timeline steps / answer markdown / sources
requestOrderingPlan — active-path 发送顺序与压缩适用
timeContextBuildNote — 按 host 提供的 pieces 组装完整时间尾注
timeContextDateInstruction — 日期指令
timeContextIsTrustworthy — 时间戳可信（非 0 且不超过 now+5min）
timeContextSpanLabel — 相对时间标签（负值→nil）
titleCleanGenerated — 清理模型生成标题；无可用内容→nil
titleDerived — 首条 user 消息推导兜底标题
titleIsAuto — 是否本地化自动标题
titlePlan — 本地/内联标题生成计划（action: skip / mark / generate）
toolContextPlan — 下一轮工具声明/指令 token 统计
toolPolicyPlan — 共享工具政策 op 集合（camelCase JSON，不新增 FFI 导出）：`runtimeState`（运行时工具门控）、`liveToolHistoryTokens`（轮内工具历史估算）、`toolTurnBudget`（G14：`allowTools`/`remainingTokens`/`reserveTokens`/`resultCharBudget`/`maxToolCallsThisRound`/`turnResultCharBudget`/`compactToolHistory`/`keepRecentToolResults`/`oldToolResultCharLimit`）、`imageAdmission`（G11：`allowExplicit`/`allowAutoTool`/`allowNativeDirect`/`contractAllowed`/`routeAvailable`/`reason`）。字段公式与 iOS 应用方式见 TOOLS-CONTEXT §10.9–10.11
userContentJson — 用户消息 content JSON（文本 + 附件）
# 4. 工具契约与流式事件解析（9）
anthropicStreamDecodePayload — Anthropic SSE `data` payload → events / done / ignore JSON
anthropicStreamErrorMessage — 非 2xx Anthropic 响应可读错误（error.message 或截断 300）
decodePayload — OpenAI 兼容 SSE `data` payload → tagged events；`[DONE]` → finished
toolDefinitionsPlan — 共享工具契约表（wire names / instructions / web tool defs / client names）
toolRuntimeInstruction — 每轮运行时工具状态说明
toolWebTools — 按 search/fetch 开关选择独立 web 工具定义（固定顺序）
turnToolPolicyPlan — 整轮工具路由/准入/可读 URL 组合计划（P1-1）
publicUrl — 公网 URL 规范化/过滤（P1-1）
webCandidateUrls — 从问题文本提取可读 URL（最多 6）
# 5. 上下文统计与 token 估算（5）
contextStatsDerive — 由 base 字段重算 ContextStats 派生字段
contextStatsPlan — 由 host 收集的权重/计数计算完整 ContextStats JSON
contextSystemPresetPlan — 启用预设拼接 + 系统提示合成（presets → prompt → ban-English）
tokenEstimateFromWeight — 12 分制权重 → 整 token（0 保持 0，非零至少 1，四舍五入）
tokenWeight — 文本 → 权重
# 6. 对话运行时、状态切片与消息树（23）
chatAgentSessionDispatch — agent-session 状态事件分发
chatAgentSessionRestore — 恢复 agent-session 快照与 invalid/reason
chatCompactionDispatch — compaction 状态事件
chatCompactionRestore — 恢复 compaction 快照
chatContextStatsDispatch — context-stats 状态事件（未知 segment kind 拒绝）
chatContextStatsRestore — 恢复 context-stats 快照
chatConversationSettingsDispatch — conversation-settings 状态事件
chatConversationSettingsRestore — 恢复 conversation-settings 快照
chatFavoritesDispatch — favorites 状态事件
chatFavoritesRestore — 恢复 favorites 快照（忽略派生字段）
chatFlagsDispatch — memory flags 状态事件
chatFlagsRestore — 恢复 memory flags 快照
chatModelsDispatch — 模型目录状态事件
chatModelsRestore — 恢复模型目录快照
chatPresetsDispatch — 预设列表状态事件
chatPresetsRestore — 恢复预设列表快照
chatTransientDispatch — 瞬态事件（usage / pending search switch）
chatTransientRestore — 恢复瞬态快照
messageTreeQuery — 消息树查询（ancestry / sibling / descendant / deletionPlan 等）
renderRanges — Markdown 块边界（UTF-16 code unit 区间对）
treeIndices — 紧凑索引查询（active path / deletion ids）
messageIndexEntriesPlan — 消息索引条目/预览/收藏挂角计划（P2-2）
messageIndexOutlinePlan — 右侧大纲章节派生（隐藏标题断段/星标，P2-2）
# 7. 上下文压缩（9）
compactionBatchNew — 创建 CompactionBatch 会话对象；无效→nil
compactionFingerprint — 压缩内容指纹（SHA-256，段边界参与 hash）
compactionPlan — 压缩计划（candidates / cutIndex / summaryReduced / classify 等）
contextCompactDefaultThresholdPercent — 默认阈值百分比（按 32k reserve）
contextCompactRecentTokenBudget — 保留最近轮次的摘要预算
contextCompactReserveTokens — 阈值补量（≥1）
contextCompactThresholdPercent — 解析持久化设置 → 生效百分比
contextCompactThresholdTokensForPercent — 显式百分比 → token 阈值
contextCompactThresholdTokensForSetting — 设置值 → token 阈值
# 8. 自有备份与归档（16）
ownBackupArchivePlan — 归档写计划（manifest + ZIP entries）
ownBackupArchiveReadPlan — manifest 路由（backupEntry: backup.json / user.json / null）
ownBackupAttachmentPlan — 附件 inline vs store 决策
ownBackupDocumentName — `NNNN-<sanitized title>.md` 文档名
ownBackupExportConversationClose — 单会话流式尾 `]}`
ownBackupExportConversationOpen — 单会话流式前缀（header + `,"messages":[`）
ownBackupExportMessagePlan — 单消息流式计划（parts / attachmentIndex）
ownBackupExportOpen — 整份备份流式开头
ownBackupExportTail — conversations 后的 presets / favoriteFolders / favorites 与 `}`
ownBackupFileJson — 整份备份 JSON 规范化（pretty / compact）
ownBackupFilePlan — 整份备份文件解析 + gate
ownBackupHeaderPlan — 顶层 header 计划（gate / counts / presets / …）
ownBackupMessagePlan — 单消息规范化/校验
ownBackupRestorableCompactions — 可恢复压缩摘要过滤
ownBackupSessionHeaderPlan — 单会话 header 计划（默认值补全）
planSessionImport — 备份导入冲突/合并计划（MERGE/REPLACE_SAME/RENAME/SYNC_APPLY，P1-3）
# 9. Chatbox 导入（10）
chatboxImageKeys — 会话中图片 storage key（首次出现顺序）
chatboxIndexResources — manifest 资源索引（storageKey → path/mime）
chatboxParseCopilots — copilots → 预设 JSON 行
chatboxParseSession — 旧 Chatbox 会话 JSON → 导入计划
chatboxPlanArchive — Chatbox ZIP 布局计划（V3/V2 路由、entry 分类）
chatboxPlanSession — V2 → V3 形状会话映射计划（id/树/时间/标题）
chatboxResolveResources — 资源 path → 实际 ZIP entry 名
chatboxV3IndexResources — V3 resources.jsonl → resourceId 索引
chatboxV3ParseCopilots — V3 copilots.json → 预设 JSON 行
chatboxV3ParseSession — V3 sessions/*.jsonl → 导入计划
# 10. DeepSeek 导出与分享导入（8）
deepseekArchivePlan — DeepSeek ZIP 路由（manifest / index / entries）
deepseekBranchOf — 由分支消息 JSON 计算当前分支 id 列表
deepseekPlanSession — 由扫描 JSON 规划会话（header / kept / 树）
deepseekExportIndexPlan — DeepSeek v3 session-index 条目计划（`{entry:"chat_session_index.json", content}`）
deepseekExportManifestPlan — DeepSeek v3 manifest 条目计划（`export_format_version: 3`）
deepseekExportMessagePlan — DeepSeek v3 单消息计划（`messageJson` + `images` 流式附件）
deepseekExportSessionPlan — DeepSeek v3 会话计划（`headerPrefix`/`messagesOpen`/节点/`entryClose`/`indexEntry`）
deepseekShareId — 提取 `https://chat.deepseek.com/share/<id>` 的 id
# 11. 复制/分叉、回收站、收藏、预设与跨对话记忆（18）
backupFreshCompactionRefs — 复制压缩引用重映射 `<newId>#<oldId>`
backupFreshMessageRefs — 复制消息/父/版本组引用重映射
backupUniqueCopyTitle — 首选未占用副本标题
conversationDuplicatePlan — 整会话复制计划（丢弃回收站、重挂父子/版本/压缩边界、唯一标题）
conversationForkPlan — 分叉计划（标题 + 新父链）
crossChatMemoryNew — 创建跨对话记忆检索会话对象；无效→nil
crossChatMemoryPlan — 无状态检索请求分词（`{"op":"tokenize",...}`）
favoriteDecodeNames — 收藏夹附件名 JSON 解码（坏输入→[]）
favoriteEncodeNames — 附件名数组 → 规范 JSON（无效→nil）
favoriteNormalizeName — 收藏夹名 trim / 空白 / 20 UTF-16 上限校验
favoritePreview — 文本折叠空白并截到 280 UTF-16 预览
messageTrashPlanChange — 回收站恢复/永久清理计划
messageTrashPlanDelete — 回收站范围展开 + 压缩失效
presetCatalogDefaults — 内置预设目录/退役清单/默认指纹（P2-8）
presetReconcileFingerprint — 预设 `name\ncontent` SHA-256 指纹
presetReconcilePlan — 内置预设 upsert / 退役删除计划
repositoryDraftForStorage — 草稿入库截断（不拆代理对；空→删除）
repositoryTitleForStorage — 标题入库 trim；空白→nil
# 12. 分享与整会话导出（8）
exportMarkdownFooter — Markdown 文稿固定尾 `"\n---\n"`
exportMarkdownHeaderPlan — Markdown 文稿头部（`# 标题` + model/meta/scope 行）
exportMarkdownMessagePlan — Markdown 单消息块（角色行/正文/附件占位与围栏文本）
shareFileName — 标题清洗成导出文件名（无 `.md`）
shareMarkdown — 分享导出请求 → 完整 Markdown 文档
sharePlainText — 分享导出请求 → 剪贴板纯文本
shareRenderPlan — 分享图文本计划（reasoning 分组或 UTF-16 有界分块）
shareSectionUsesMarkdown — 分享段是否使用 Markdown（`!reasoning && (!user || excerpt)`）
# 13. WebDAV 同步（8）
davJoinPath — 拼接 WebDAV 路径段
davNormalizeEtag — 归一 ETag（去 W/ 与引号、小写；空→nil）
davNormalizePath — 去 scheme/host、折叠/裁剪斜杠
davParseHttpDate — RFC1123 HTTP 日期 → epoch ms（不可解析→nil）
davParseMultistatus — WebDAV multistatus XML → 条目 JSON（坏 XML→nil）
davRelativePath — PROPFIND href → 相对 base 路径（不在 base 下→nil）
davShardFileName — conversationId → SHA-256 + `.json`
syncPlan — 三向同步计划 `{actions, conflicts}`（坏 JSON→nil）
# 14. 语音 / TTS（15）
speechDrainBudgetMs — 剩余帧最大 drain 等待 ms（24kHz + 1s）
speechPendingPlaybackFrames — 写头与播放头间待播帧（不为负）
speechPrepareForSpeech — 去 Markdown 脚手架，便于朗读
voiceAdapterLabel — 设置页显示协议名
voiceCatalog — adapter 内置音色表 JSON
voiceDashScopeAudioUrl — 从响应体取 `output.audio.url`
voiceDescribe — 系统 TTS 音色过滤/排序/消歧 JSON
voiceFailureReason — 非 2xx TTS 可读失败原因
voiceIsConfigured — 本地 TTS 就绪判定（不联网/不解密）
voiceLabelOf — 显示名优先级：用户标签 > 内置标签 > id
voiceMergeBuiltIns — 合并缺失内置音色到自定义列表/标签表
voiceQwenPreset — Qwen DashScope 快速预设 JSON
voiceSecureUrl — `http://` 音频 URL 升级 `https://`
voiceSpeechEndpoint — TTS 端点（配置 base 或 chat base）
voiceSpeechPayload — 完整 TTS 请求体 JSON
# 15. 图片生成（8）
apiImageDetect — 按文件头嗅探图片格式
apiImageExceedsDimensionLimit — 尺寸/像素超限判定（边 >4096 或 >30M 像素）
apiImageLegalMediaType — 合法图片 MIME 归一（不支持→image/jpeg）
apiImageMediaTypeOf — 内容嗅探优先的 MIME 决策
imageHttpError — 生图错误 JSON → 消息；无→nil（调用方按 HTTP 状态兜底）
imageModelListingPlan — 生图 adapter 的模型列表端点与鉴权
imageRequestPlan — 生图请求计划（端点/鉴权/body 模板/token 替换）
imageResponse — 生图响应解析（选图/base64 解码/MIME 归一）

# 16. 错误分类、请求预算与计费（16）
netAbbreviateProviderMessage — 压缩冗长的服务商错误文本
netCanRetryWithoutAttachmentsAndTools — 4xx/关键词判定：是否可去掉附件/工具重试
netComposeProviderErrorText — 组合服务商错误标题/详情
netCompactionFailurePlan — 压缩摘要请求失败分类计划（`INPUT_LIMIT`/`TRANSIENT`/`PERMANENT` + 输入上限）
netHttpErrorPlan — HTTP 状态 → 错误计划（大请求/常规）
netHttpStatusCategory — HTTP 状态 → 分类
netIsCleartextRefusal — 是否明文 HTTP 被系统拒绝
netIsEmptyMessagesRejection — 是否空消息拒绝
netIsRawNetworkError — 是否原始网络错误
netProviderHint — 从服务商错误文本识别厂商提示
netServerErrorPlan — 5xx/服务商错误 → 计划
pricingCost — 按缓存命中/未命中/输出单价计算费用
requestBudgetContentTokens — 消息 content → 预算 token 估算
requestBudgetEstimate — OpenAI 请求 payload → 输入 token 估算
requestBudgetEstimateAnthropic — Anthropic 请求 payload → 输入 token 估算
requestBudgetVerdict — 请求预算校验（输入 + 输出上限 + 窗口）

# 17. 续写 / 自动朗读 / 搜索一致性（6）
autoReadReplyIndex — 当前会话已完成 assistant 回复的自动朗读匹配下标（P2-7）
continuePolicyCanContinue — 末条回复是否允许续写（P2-4）
searchClaimsIsOff — 回答是否声称联网搜索被关闭（P2-5）
searchDeniesCapability — 回答是否明确否认具备联网/搜索能力（P2-5）
searchHasSuccessfulWebSearch — 是否至少有一个非失败且非空的搜索块（P2-5）
searchIsWithheldAnswer — 是否为本地“联网矛盾提示”拦截记录（P2-5）

# 18. 消息展示与多选删除（5）
chatDeletionMessageIdsResponse — 多选删除展开（选 prompt 连组，选 reply 只删自己；P1-4）
chatMessageListEntriesResponse — 消息列表主行/分支脚注派生（P1-4）
chatShareGroupAvailable — 单组可用性（无流式成员且有正文/附件；P1-4）
chatShareGroupsResponse — 分享分组（prompt + 紧随单条 answer；P1-4）
chatSingleMessageGroupsResponse — 多选删除模式每消息独立成组（P1-4）

# 19. 文本 / TTS 分块（2）
speechTextChunks — TTS 朗读分块（硬切、不拆代理对；P2-3）
textChunks — 长文本分块（优先换行、硬切、代理对安全；P2-3）
```

汇总：`17 + 42 + 34 + 9 + 5 + 23 + 9 + 16 + 10 + 8 + 18 + 8 + 8 + 15 + 8 + 16 + 6 + 5 + 2 = 259`。

### 2.4 有状态对象方法清单（10 对象 / 39 方法，不含构造）

```ios-ffi-objects
CompactionBatch: call, free
ConversationRuntime: activeConversation, appendMessage, appendTurnBlocks, beginTurn, cancelTurn, checkpoint, createConversation, finishTurn, latestCursor, load, messages, openConversation, pendingEventCount, pollEvents, pushStream, resetTurn
CrossChatMemory: call, free
DeepSeekMessageReader: feed, finish
DeepSeekSessionScanner: feed, finish
DeepSeekShareScanner: feed, finish
SettingsCore: decode, plan, publishStoredSettings, resetStoredSettings, snapshot, storedSnapshot
SpeechPcmGate: finish, isStarted, write
SpeechPcmWriter: bytesWritten, commit, feed
TextChunksSession: advance
```

### 2.5 类型清单（35 record / 11 普通 enum / 5 错误 enum）

```ios-ffi-types
# records (35)
AttachmentTokenInput
AttachmentTokenSummary
ClaudeAdaptiveModel
ConversationCheckpoint
ConversationInfo
EventBatch
ImageConnectionResult
MessageSnapshot
MessageWindow
ModelCapabilityOverride
ModelCatalog
ModelInfo
ModelMetadata
NewMessage
PathMessageRef
PcmGateActions
PresetCatalogDefaults
PresetCatalogEntry
PresetRetiredFingerprints
PushAck
RemoteModelMetadata
SettingsPatch
SettingsPlan
TextChunksAdvance
ThinkingPolicy
TimeContextNotePieces
TurnCheckpoint
TurnInfo
TurnRequest
TurnSeed
TurnStarted
TurnSummary
TurnToolPolicyPlan
TurnUsage
WebSearchStatePlan
# enums (11)
ImageOutcome
MessageDelta
MessageRole
MessageStatus
RuntimeEvent
SettingsCommand
SettingsOutcome
StateSlice
StreamDelta
TurnOutcome
TurnPhase
# errors (5)
CatalogError
DeepSeekError
RuntimeException
SettingsError
TextLayoutError
```

`ModelCatalog` / `ModelInfo` / `ModelMetadata` 与 `RemoteModelMetadata` / `ModelCapabilityOverride` 的区别：前两者是 `parseModelListing` 与 `resolveModelInfo` 的输出/输入；`RemoteModelMetadata`、`ModelCapabilityOverride` 是宿主持有的远端元数据/手动覆盖 map 值类型，调用 `resolveModelInfo`、`pickerModels` 时由 Swift 构造。`MessageRole` / `TurnOutcome` / `StreamDelta` / `SettingsCommand` 是 `ConversationRuntime` 与 `SettingsCore.plan` 的 typed 入参。

## 3. Android 功能 → Rust API → Swift 平台职责

> 表中“Swift 平台职责”只列**必须由宿主完成**的能力；纯计算、JSON 解析、规则判定应调用左列 FFI，不在 Swift 重写。P1/P2 编号的迁移对照见 §5.2（当前 PENDING 0）。

### 3.1 对话核心

| Android 功能 | Rust/Swift API（关键导出） | Swift 平台职责 | 当前 Kotlin 残留 / iOS 处理 |
| --- | --- | --- | --- |
| 启动、引导、设置读写、API Key/Profile | `SettingsCore`（`decode`/`plan`/`publishStoredSettings`/`resetStoredSettings`/`snapshot`/`storedSnapshot`）、`settingsModelIdsEncode`/`Decode`、`apiKeyNormalize`/`IsHeaderSafe`/`FirstIllegalCode`、`apiStyleResolve`、`reasoning*` 系列、`agentSessionPlan/Encode/Parse`、`webSearchStatePlan` | Keychain 存 key/同步密码；`UserDefaults`/文件存非敏感设置；DataStore→JSON 读取；apply `SettingsPatch`；Keychain 首次写入/迁移；SwiftUI 设置页与本地化 | P1-5 默认命名已迁（`settingsUniqueProfileName`）；P1-1 整轮策略、P1-2 错误/预算、P2-6 费用已迁（`turnToolPolicyPlan`/`net*`/`requestBudget*`/`pricingCost`）；设置默认字段与 profile 读写骨架已走 `SettingsCore` |
| API 连接、端点/协议/搜索/生图配置 | `apiStyleResolve`、`providerDefaultBaseUrl`/`Model`、`modelsUrl`、`modelListingPlan`、`chatCompletionsUrl`、`anthropicMessagesUrl`、`responsesUrl`、`openAiVersionedBase`、`officialChatRoot`、`isOfficial*`、`officialFlash`、`effectiveModelId`、`normalized*`、`searchApiConfigured`、`serviceApiEndpoint`、`supportsAnthropicPromptCaching`、`supportsOpenAiSearchTool`、`usesAutomaticOpenAiSearch`、`usesGeminiInteractions`、`imageConnectionBase`、`imagePreviewAspectRatio`、`nativeImageAdapter`、`claudeVersionFor`、`turnToolPolicyPlan` | `URLSession` 发 `/models`；按 `modelListingPlan` 填 headers；key 只放内存/Keychain；连接测试、超时、TLS 配置；设置页状态 | 错误分类/重试已可走 `netHttpStatusCategory`/`netCanRetryWithoutAttachmentsAndTools`/`netHttpErrorPlan`/`netServerErrorPlan`（P1-2 主体）；整轮策略走 `turnToolPolicyPlan`（P1-1）；搜索一致性已迁（`searchClaimsIsOff`/`searchDeniesCapability`/`searchHasSuccessfulWebSearch`/`searchIsWithheldAnswer`，P2-5）；端点/协议规则本身已共享 |
| 模型目录、选择器、能力解析 | `parseModelListing`、`knownModels`、`mergeModels`、`pickerModels`、`resolveModelInfo`、`compatibleBaseline`、`modernClaudeBaseline`、`modernGptBaseline`、`claudeAdaptiveModel`、`defaultContextWindow`、`providerModelListNeedsAuth`、`clampOutputTokens`、`resolveReasoningEffort`、`minimumRequiredEffort`、`disabledReasoningEffort` | 拉取 `/models`（`URLSession`）、缓存 `contextWindows`/`metadata`、保存用户手动 `overrides`；把 `ModelInfo` 映射到 SwiftUI 模型；`CatalogError` 展示 | P0-7 已迁；不复制内置表。`net/Provider.kt` 仍有 `adjustableTopP` / `ReasoningWire.offLevels` / `DEEPSEEK_FLASH/PRO` 常量残留（见 §5.3） |
| 会话列表、新建、重命名、标题生成、自动标题 | `ConversationRuntime.createConversation`/`openConversation`/`activeConversation`/`checkpoint`/`load`、`titlePlan`、`titleCleanGenerated`、`titleDerived`、`titleIsAuto`、`chatConversationSettings*`、`chatFavorites*`、`chatFlags*`、`chatModels*`、`chatPresets*`、`chatTransient*`、`messageTreeQuery`、`treeIndices` | SQLite/GRDB/CoreData/SwiftData 持久化会话与消息；列表分组/置顶/搜索；本地化默认标题；UUID 生成；时间戳；导航与状态栏 | P2-10 新建会话归一已走 `conversationCreatePlan`；P2-2 消息索引/大纲已走 `messageIndex*`；P1-4 分享分组/多选删除已走 `chat*Response`；导入冲突已可走 `planSessionImport`（P1-3）；标题生成/清理/自动判定本身已走 Rust |
| 发送消息、请求装配、历史投影 | `promptPlan`、`promptInstructionsPlan`、`anthropicContentPlan`、`anthropicRequestPlan`、`anthropicSamplingPlan`、`anthropicTurnsPlan`、`requestOrderingPlan`、`replyTimelinePlan`、`turnToolPolicyPlan`、`toolPolicyPlan`、`toolContextPlan`、`attachmentTokenSummary`、`userContentJson`、`messageIsSendableOutgoing`、`timeContext*`、`latestReminder*`、`message*` 时间线 helpers、`generatedImage*`、`imageIntentPlan` | 读 DB/附件组装入参；宿主时钟/时区/语言；HTTP SSE 连接；取消/重试；流式 `URLSession` 字节→chunk；UI 滚动/折叠；本地 Markdown 渲染；图片/视频/文件读取 | 整轮工具策略走 `turnToolPolicyPlan`（P1-1）；错误/预算/降级走 `net*`/`requestBudget*`（P1-2）；P2-4 续写准入走 `continuePolicyCanContinue`；P1-4 列表条目与分享分组、P2-3 文本/TTS 分块、P2-2 索引/大纲均已走 FFI；P2-1 分享图文本也已有 `shareRenderPlan` |
| 流式回复、停止、重试、切分支 | `ConversationRuntime.beginTurn`/`pushStream`/`appendTurnBlocks`/`resetTurn`/`cancelTurn`/`finishTurn`/`pollEvents`/`latestCursor`/`pendingEventCount`/`messages`、`decodePayload`、`anthropicStreamDecodePayload`、`anthropicStreamErrorMessage`、`StreamDelta`/`MessageDelta`/`RuntimeEvent` | `URLSession.bytes`/SSE 分帧（`data:` 前缀、事件边界、`[DONE]`）；把结果喂给 `pushStream`；按 `pollEvents` 游标驱动 UI；把 `checkpoint` 写 DB；前后台切换、后台任务、断网恢复、蜂鸣/通知 | G4/G5 已代码修复（§6；Swift 需实现同一协议契约，真实 key 未实测）；错误分类/重试/预算已可走 `net*`/`requestBudget*`（P1-2 主体）；续写判定走 `continuePolicyCanContinue`（P2-4 已迁） |
| 上下文统计、阈值、自动压缩 UI | `contextStatsPlan`、`contextStatsDerive`、`contextSystemPresetPlan`、`tokenWeight`、`tokenEstimateFromWeight`、`contextCompact*`（6 个）、`compactionPlan`、`compactionBatchNew` + `CompactionBatch`、`compactionFingerprint` | 消息扫描与权重缓存；收集附件/工具/记忆/usage 输入；本地化标签/颜色/展开动画（`shouldAnimateThinkingExpand` 等）；自动压缩触发编排与请求；`CompactionBatch` 生命周期；阈值设置项 | P0-1 输入收集/编排留宿主（设计边界）；P2-9 压缩档位目标长度已迁（`compactionPlan` 的 `outputTarget`/`detailLevels`/`candidateTokenTotal`）；P1-2 压缩失败分类走 `netCompactionFailurePlan`（`INPUT_LIMIT`/`TRANSIENT`/`PERMANENT` + `inputLimit`）；费用走 `pricingCost`（P2-6）。统计/阈值公式/压缩计划已共享 |
| 工具循环、联网搜索、跨对话记忆、生图意图 | `toolDefinitionsPlan`、`toolRuntimeInstruction`、`toolWebTools`、`turnToolPolicyPlan`、`publicUrl`、`webCandidateUrls`、`toolPolicyPlan`、`agentSearchRouteResolve`、`agentSessionPlan/Encode/Parse`、`toolContractPlan`、`webSearchStatePlan`、`imageIntentPlan`、`generatedImageHeadContext`/`RecentId`、`imageRequestPlan`/`imageResponse`/`imageModelListingPlan`/`imageHttpError`、`nativeImageAdapter`、`CrossChatMemory`、`crossChatMemoryPlan`、`promptPlan`（G4 reasoning plan） | 实际 HTTP（搜索 API/网页抓取/生图 API）；SSE/流式解析外框；工具调用 UI 状态与权限；读取网页/URL 合法性最终校验；多媒体落盘；Token 注入 host 侧入参 | P1-1 整轮策略与 URL 已可走 `turnToolPolicyPlan`/`publicUrl`/`webCandidateUrls`；错误分类走 `net*`（P1-2 主体）；搜索一致性走 `search*`（P2-5 已迁）；**G2 已代码修复（Rust `anthropic_request`，system 稳定 + 工具说明尾部化）**；**G4 已代码修复并在 Rust `promptPlan` 共享**；**G8/G12 已迁入 Rust `toolContractPlan`**；**G3 原 intent 逐轮暴露已消除（Round 14 审计；剩余非 intent 逐轮变化与真实 key A/B 未完成）**；**G14 已部分修复（轮内预算 + 单次结果字符预算进 `toolPolicyPlan`，轮内压缩未做）**；**G11 已代码修复（Round 16，`imageAdmission` 统一门控显式/重试/原生直连）**；G5 已代码修复（Kotlin 网络层，§6） |
| 状态快照/恢复（agent session、favorites、flags、transient、compaction、models、presets） | `chatAgentSessionDispatch`/`Restore`、`chatFavorites*`、`chatFlags*`、`chatTransient*`、`chatCompaction*`、`chatModels*`、`chatPresets*`、`ConversationRuntime.checkpoint`/`load`、`agentSessionEncode`/`Parse`/`Plan`、`toolContractPlan` | DB/UserDefaults 存 JSON 串；启动恢复；schema 版本与损坏修复；会话切换时释放旧 runtime 状态；UI 状态镜像 | P0-5/G1 的 legacy/损坏快照策略见 `TOOLS-CONTEXT.md`；**G12 修复入口/重建安装与 G8 记忆门控已走 `toolContractPlan`**；P2-10 建会话默认值已迁；P1-4 分享/删除分组已迁 |

### 3.2 数据、导入导出与分享

| Android 功能 | Rust/Swift API（关键导出） | Swift 平台职责 | 当前 Kotlin 残留 / iOS 处理 |
| --- | --- | --- | --- |
| 自有备份导出（`.simplechat-backup` JSON / `.simplechat-archive` ZIP） | `ownBackupExportOpen`、`ownBackupExportConversationOpen`、`ownBackupExportMessagePlan`、`ownBackupExportConversationClose`、`ownBackupExportTail`、`ownBackupFileJson`、`ownBackupArchivePlan`、`ownBackupDocumentName`、`ownBackupAttachmentPlan` | 流式写文件、ZIP（`Archive`/`ZIPFoundation` 或宿主实现）、图片字节读取/Base64、临时目录与清理、进度回调；UI 文件导出/分享；安全作用域资源 | P0-2 已迁规则；P1-3 导入冲突已可走 `planSessionImport`（仅导出侧不涉及）；P1-6 整会话 Markdown/DeepSeek 导出已迁（`exportMarkdown*` / `deepseekExport*`；`ownBackupFileJson` 只做备份规范化）；P2-9 压缩档位影响摘要文本 |
| 自有备份导入/恢复（兼容 Android 旧版本） | `ownBackupHeaderPlan`、`ownBackupFilePlan`、`ownBackupSessionHeaderPlan`、`ownBackupMessagePlan`、`ownBackupAttachmentPlan`、`ownBackupArchiveReadPlan`、`ownBackupRestorableCompactions`、`backupUniqueCopyTitle`、`backupFreshMessageRefs`、`backupFreshCompactionRefs`、`ownBackupFileJson`、`planSessionImport` | 解 ZIP/读字节；写附件文件、生成 UUID/时间；DB 事务与回滚；版本门错误本地化；文件选择器、iCloud/文件 App 导入；进度/取消 | P1-3 冲突/合并计划已迁：`planSessionImport` 返回 JSON 计划字符串（MERGE / REPLACE_SAME / RENAME / SYNC_APPLY、ID 重映射、标题唯一化），Swift 解析后执行 DB 事务/保护收藏草稿；`ownBackupRestorableCompactions` 提供 restorable；P1-6 Markdown 导出 |
| Chatbox V2 / V3 备份导入 | `chatboxPlanArchive`、`chatboxPlanSession`、`chatboxV3ParseSession`、`chatboxV3IndexResources`、`chatboxV3ParseCopilots`、`chatboxParseCopilots`、`chatboxParseSession`、`chatboxResolveResources`、`chatboxImageKeys`、`chatboxIndexResources` | 解 ZIP、读 `resources.jsonl`/`manifest`/`sessions`；图片字节落盘；React/HTML 等未知 entry 忽略；DB 写入；错误汇总/本地化；`now` 用宿主毫秒 | P0-4 已迁；导入冲突由 `planSessionImport` 决定（P1-3 已迁）；`ExternalBackupRealFileTest` 依赖真实 fixture；iOS 无现成设备用例，需用仓库 fixture 建清单 |
| DeepSeek 官方导出 ZIP 导入 + 分享链接 + 兼容导出 | `deepseekArchivePlan`、`DeepSeekSessionScanner`、`deepseekPlanSession`、`deepseekBranchOf`、`deepseekShareId`、`DeepSeekShareScanner`、`DeepSeekMessageReader`、`deepseekExportSessionPlan`/`ExportMessagePlan`/`ExportIndexPlan`/`ExportManifestPlan` | 解 ZIP/读 session JSON；64KB 块读取（不拆 UTF-16 代理对）；`feed`/`finish` 顺序；`reader.feed` 每批 drafts 立即写 DB/附件；图片流式落盘；分享 HTTP 拉取（`URLSession`）；`now`/fallbackTitle 宿主提供；本地化分享错误；导出时按 `deepseekExportSessionPlan` 节点流式写 ZIP entries | P0-3 已迁；P1-6 DeepSeek 兼容**导出**已迁（4 个 `deepseekExport*` 计划；ZIP/图片字节写由宿主）；导入冲突走 `planSessionImport`（P1-3）；G4/G5 已代码修复、真实 key 未实测，见 §6 |
| 复制对话 / 分叉 / 分支 | `conversationDuplicatePlan`、`conversationForkPlan`、`backupFreshMessageRefs`、`backupFreshCompactionRefs`、`backupUniqueCopyTitle`、`messageTreeQuery`、`treeIndices`、`ConversationRuntime` | DB 事务写新会话/消息；附件文件复制/引用计数；UUID 生成；复制进度；列表刷新/导航；壁纸/草稿/收藏按产品策略处理 | P0 复制规则已迁（`conversationDuplicatePlan`）；剩余策略是 DB/文件副作用；P1-4 分享/删除分组、P2-2 索引/大纲已可走 FFI |
| 回收站、多选删除 | `messageTrashPlanChange`、`messageTrashPlanDelete`、`treeIndices` | SwiftUI 选择态/确认弹窗/撤销；DB 事务删除；清理附件/压缩引用；导航更新 | P1-4 多选删除/分享分组已迁（`chatDeletionMessageIdsResponse`/`chatShareGroupsResponse`/`chatSingleMessageGroupsResponse`）；删除范围扩展与压缩失效已共享 |
| 收藏、草稿、预设目录、内置预设 | `favoriteDecodeNames`/`EncodeNames`、`favoriteNormalizeName`、`favoritePreview`、`repositoryDraftForStorage`、`repositoryTitleForStorage`、`presetCatalogDefaults`、`presetReconcileFingerprint`、`presetReconcilePlan` | 收藏/草稿 DB 读写；文本字段 UI；预设列表 UI/本地化；导入备份时的预设合并 | P2-8 已迁：`presetCatalogDefaults` 提供 4 内置/6 退役/6 条默认指纹（3 个 `cot-*` × 中英 2，旧文档的 9 已更正）；`presetReconcilePlan` 省略目录参数时用 Rust 默认；其余已共享 |
| 分享（复制文本 / Markdown / 文件 / 分享图 / 整会话导出） | `shareFileName`、`shareMarkdown`、`sharePlainText`、`shareRenderPlan`、`shareSectionUsesMarkdown`、`chatShareGroupsResponse`/`chatDeletionMessageIdsResponse`、`exportMarkdownHeaderPlan`/`MessagePlan`/`Footer`、`deepseekExport*` | `UIActivityViewController` / `ShareLink`、`UIPasteboard`、写临时 `.md` 文件并清理；`UICollectionView`/SwiftUI 选消息；图片渲染（CoreGraphics/ImageRenderer）、相册保存；分享扩展权限；整会话导出文件/DeepSeek ZIP 组装 | P1-4 分享分组/多选删除已迁；P1-6 整会话 Markdown/DeepSeek 导出已迁（`exportMarkdown*`/`deepseekExport*`）；P2-1 分享图文本/分块已迁（`shareRenderPlan`/`shareSectionUsesMarkdown`），Canvas/CoreGraphics 渲染仍留宿主。iOS 需按 Android fixture 对拍输出 |
| WebDAV / 同步 | `davJoinPath`、`davNormalizePath`、`davNormalizeEtag`、`davParseHttpDate`、`davParseMultistatus`、`davRelativePath`、`davShardFileName`、`syncPlan` | `URLSession` WebDAV PROPFIND/PUT/GET/DELETE/MKCOL；Basic Auth/Keychain 同步密码；TLS 校验；并发与重试、冲突 UI、后台同步；本地 DB 应用 actions | 同步传输与冲突 UI 是宿主职责；错误分类/重试走 `net*`（P1-2 主体）；P2-8 预设目录已迁；G4/G5 已代码修复，不直接影响同步 |

### 3.3 语音、图片与长尾

| Android 功能 | Rust/Swift API（关键导出） | Swift 平台职责 | 当前 Kotlin 残留 / iOS 处理 |
| --- | --- | --- | --- |
| TTS 配置/朗读/播放队列/自动朗读 | `voiceAdapterLabel`、`voiceCatalog`、`voiceDashScopeAudioUrl`、`voiceDescribe`、`voiceFailureReason`、`voiceIsConfigured`、`voiceLabelOf`、`voiceMergeBuiltIns`、`voiceQwenPreset`、`voiceSecureUrl`、`voiceSpeechEndpoint`、`voiceSpeechPayload`、`speechDrainBudgetMs`、`speechPendingPlaybackFrames`、`speechPrepareForSpeech`、`SpeechPcmGate`、`SpeechPcmWriter` | `AVAudioSession` 配置/权限；`AVAudioPlayer`/`AVAudioEngine` 或 `AVSpeechSynthesizer`；TTS HTTP（`URLSession`）；PCM 文件/缓冲；后台播放/锁屏控制；朗读 UI；音色列表 | 自动朗读资格走 `autoReadReplyIndex`（P2-7 已迁；播放生命周期留宿主）；P2-3 文本/TTS 分块已迁（`textChunks`/`speechTextChunks`/`TextChunksSession`）；其余语音规则/对象已共享 |
| 图片生成（独立/自动/原生 adapter）与图片附件 | `imageRequestPlan`、`imageResponse`、`imageModelListingPlan`、`imageHttpError`、`apiImageDetect`、`apiImageExceedsDimensionLimit`、`apiImageLegalMediaType`、`apiImageMediaTypeOf`、`generatedImageHeadContext`、`generatedImageRecentId`、`imageIntentPlan`、`imageConnectionBase`、`imagePreviewAspectRatio`、`nativeImageAdapter`、`turnToolPolicyPlan` | `URLSession` 下载/上传；`UIImage`/`CGImage` 解码与缩略图；`PhotosPicker`/相册保存（`PHPhotoLibrary`）；临时文件与缓存；权限；图片预览；MIME/尺寸按 Rust 判定 | P1-1 生图路由组合已可走 `turnToolPolicyPlan`/`nativeImageAdapter`；P2-1 分享图文本/分块已迁（`shareRenderPlan`/`shareSectionUsesMarkdown`）；附件 token 估算已共享（`attachmentTokenSummary`） |
| 费用估算/Pricing | `pricingCost`（P2-6 已迁） | 货币符号/小数位格式化、金额展示留平台；计算规则用 `pricingCost` | P2-6 已迁：缓存命中/未命中/输出单价与钳制由 Rust 计算；iOS 只做格式化和展示 |
| 消息索引/大纲、滚动定位 | `messageTreeQuery`、`treeIndices`、`renderRanges`、`messageIndexEntriesPlan`、`messageIndexOutlinePlan` | SwiftUI `ScrollViewReader`、滚动锚点、搜索高亮、章节 UI；本地化 label 宿主传入 | P2-2 索引/大纲已迁；P2-3 分块已迁；iOS 的列表派生可作 UI 状态，但不要冒充共享规则 |
| 整会话导出、分享图文本（原 P1-6 / P2-1 缺口，已补齐） | `exportMarkdownHeaderPlan`、`exportMarkdownMessagePlan`、`exportMarkdownFooter`、`deepseekExportSessionPlan`/`ExportMessagePlan`/`ExportIndexPlan`/`ExportManifestPlan`、`shareRenderPlan`、`shareSectionUsesMarkdown` | 写文件/ZIP/图片字节；`ImageRenderer`/CoreGraphics 按 `shareRenderPlan` 渲染；本地化 labels 传给 `exportMarkdown*`；长按键/菜单/停止/续写 UI、网络、播放生命周期、设置表单 | P1-6 / P2-1 已迁；P1-4/P2-2/P2-3/P2-4/P2-5/P2-6/P2-7/P1-5/P2-8/P2-9/P2-10 均已可复用 FFI。iOS 需用 Android golden/fixture 对拍导出文本与分享图分页 |

## 4. 宿主边界清单（Swift 必须提供）

- **时间**：所有 `nowMillis`/`now`/`exportedAt`/`nowMs` 由 Swift 提供（UTC epoch ms）；Rust 不做时钟。显示用的本地化日期/时区格式在 Swift。
- **UUID/ID**：新消息/会话/附件/复制的随机 id 由宿主生成并通过 JSON 传入；Rust 只做重映射（如 `backupFresh*`、`*Plan`）。
- **网络**：`/models`、Chat/Responses/Anthropic 请求、SSE、WebDAV、TTS、生图、DeepSeek 分享拉取、搜索 API、网页抓取全部在 Swift（`URLSession`/`AsyncSequence`）；Rust 只产出 URL/headers/body 计划或解析事件。
- **存储**：SQLite/GRDB/CoreData/SwiftData 或文件、Keychain、`UserDefaults`、临时目录、iCloud/文件 App 导入导出；Rust 不碰 DB/文件。
- **本地化与文案**：错误提示、角色名、默认标题、分享导出角色名、TTS 失败提示、权限说明、章节标题；Rust 多数只收本地化后的标签或返回结构化数据，不返回最终文案。参见 `P2-10`（已迁；宿主传本地化默认标题）、`P1-6` 的宿主参数要求。
- **图片/音视频编解码**：JPEG/PNG/HEIC/WebP 读取、缩略图、base64 与字节 IO、相册/相机权限、音频会话/播放。
- **系统 UI**：SwiftUI/UIKit 视图、导航、手势、键盘/输入、安全区、Dynamic Type、深色模式、分享面板、通知、后台任务、剪贴板。
- **线程**：UniFFI 是同步调用；网络/文件/大量 JSON 解析放后台队列。`ConversationRuntime` 等对象保持单一逻辑调用顺序；`Task.detached` 不要把同一对象并发 `feed` 乱序。
- **错误映射**：`CatalogError` / `DeepSeekError` / `RuntimeException` / `SettingsError` 映射到 Swift 错误与本地化文案；Optional `nil` 不要静默吞掉，按“请求被拒/数据无效”处理。

## 5. Kotlin 规则迁移状态：PENDING 0（P1/P2 已全部落地）

### 5.1 实时快照（2026-12-31 19:20 CST）

```text
$ python scripts/check_shared_rule_ownership.py
manifest: 360 production .kt files under audit roots (data, net, ui/chat, ui/history, ui/settings)
owners: RUST_WRAPPER=85, KEEP_PLATFORM=187, UI_STATE=88, SHARED_RULE_PENDING=0
RUST_WRAPPER: 84 files verified (com.simplechat.core reference + 82 Rust module(s) exist under crates/ + 234 FFI name(s) exist in bindings/kotlin/com/simplechat/core/chat_core_ffi.kt)
relocation review: 65 file(s) carry a 'formerly/原 Rust' marker -> 65 justified as UI_STATE/KEEP_PLATFORM (rule-relocation), 0 tracked as SHARED_RULE_PENDING
pending baseline: 0 / 0 (frozen allowlist 0 path(s); shrink-only)
double implementation: 0 warning(s); 8 exact probe(s) armed
SHARED_RULE_OWNERSHIP_CHECKS_PASSED
```

- **迁移轨迹（32 → 0）**：任务下发时 `SHARED_RULE_PENDING=32` → 31（`P2-10 ConversationTitle.kt` 删 `AUTO_TITLES`）→ 24（P1 批次 `0166d61`：P1-1/P1-2 主体/P1-3/P2-6）→ 19（P2 小规则批次：P1-5/P2-4/P2-5/P2-7/P2-10）→ 5（并行批次 `1b63cef`：P1-4/P2-2/P2-3/P2-8/P2-9）→ **0（本批 P1-6 / P2-1 / P1-2 残余）**。8 个双实现探针 **8/8 clear**；`docs/SHARED-RULE-OWNERSHIP.md` 由 lead 同步为当前快照（360 文件 / RUST_WRAPPER 84 / KEEP 187 / UI_STATE 89 / PENDING 0）。
- **本批新增共享面**（Swift 绑定 19:14 重生成）：`exportMarkdownFooter` / `exportMarkdownHeaderPlan` / `exportMarkdownMessagePlan`（整会话 Markdown 导出）；`deepseekExportIndexPlan` / `deepseekExportManifestPlan` / `deepseekExportMessagePlan` / `deepseekExportSessionPlan`（DeepSeek v3 导出）；`shareRenderPlan` / `shareSectionUsesMarkdown`（分享图文本/分块）；`netCompactionFailurePlan`（压缩摘要失败分类：`INPUT_LIMIT`/`TRANSIENT`/`PERMANENT` + `inputLimit`）。
- **结论**：P0/P1/P2 规则层已全部进 Rust/FFI；历史 PENDING 项（P1-1…P1-6、P2-1…P2-10）现在都有对应导出，**不再有“等 Kotlin 规则迁移”的 iOS 阻断项**。仍属宿主职责的只有 §4 的 UI/网络/存储/平台能力与 P0-1 输入收集/编排、P0-2 IO 等设计边界。
- 迁移历史与逐项对照仍可查 [SHARED-RULES.md](SHARED-RULES.md)、`git log -- scripts/shared-rule-ownership.tsv`；若脚本输出与本文不一致，以实时脚本为准。

### 5.2 P1/P2 迁移对照（全部已迁，无剩余 PENDING 文件）

精确签名见 §2.3；下表只列每项的关键 FFI。

| 编号 | 状态 | 关键 FFI（Swift） |
| --- | --- | --- |
| P1-1 | 已迁 | `turnToolPolicyPlan`、`publicUrl`、`webCandidateUrls`、`toolPolicyPlan`、`agentSearchRouteResolve`、`imageIntentPlan` |
| P1-2 | 已迁 | `netHttpStatusCategory`、`netCanRetryWithoutAttachmentsAndTools`、`netHttpErrorPlan`、`netServerErrorPlan`、`netCompactionFailurePlan`、`requestBudgetEstimate`/`EstimateAnthropic`/`ContentTokens`/`Verdict`、`pricingCost` |
| P1-3 | 已迁 | `planSessionImport`、`backupUniqueCopyTitle`、`backupFreshMessageRefs`/`CompactionRefs`、`ownBackupRestorableCompactions` |
| P1-4 | 已迁 | `chatShareGroupsResponse`、`chatDeletionMessageIdsResponse`、`chatMessageListEntriesResponse`、`chatSingleMessageGroupsResponse`、`chatShareGroupAvailable` |
| P1-5 | 已迁 | `settingsUniqueProfileName` |
| P1-6 | 已迁 | `exportMarkdownHeaderPlan`、`exportMarkdownMessagePlan`、`exportMarkdownFooter`、`deepseekExportIndexPlan`/`ManifestPlan`/`MessagePlan`/`SessionPlan`、`ownBackup*` |
| P2-1 | 已迁 | `shareRenderPlan`、`shareSectionUsesMarkdown`（Canvas/CoreGraphics 渲染仍留宿主） |
| P2-2 | 已迁 | `messageIndexEntriesPlan`、`messageIndexOutlinePlan`、`messageTreeQuery` |
| P2-3 | 已迁 | `textChunks`、`speechTextChunks`、`TextChunksSession`（`advance`） |
| P2-4 | 已迁 | `continuePolicyCanContinue` |
| P2-5 | 已迁 | `searchClaimsIsOff`、`searchDeniesCapability`、`searchHasSuccessfulWebSearch`、`searchIsWithheldAnswer` |
| P2-6 | 已迁 | `pricingCost`（格式化留宿主） |
| P2-7 | 已迁 | `autoReadReplyIndex`（播放生命周期留宿主） |
| P2-8 | 已迁 | `presetCatalogDefaults`、`presetReconcilePlan`、`presetReconcileFingerprint` |
| P2-9 | 已迁 | `compactionPlan`（`outputTarget` / `detailLevels` / `candidateTokenTotal` 等 op）、`compactionBatchNew`、`contextCompact*`、`compactionFingerprint` |
| P2-10 | 已迁 | `conversationCreatePlan`、`titlePlan`、`titleDerived`、`titleCleanGenerated`、`titleIsAuto` |

### 5.3 非 PENDING 但仍需注意的残留/边界

- **`net/Provider.kt` 残留**（`RUST_WRAPPER`，见 `SHARED-RULE-OWNERSHIP.md`）：`adjustableTopP`、`ReasoningWire.offLevels`（仅 UI 支持判断）、`DEEPSEEK_FLASH`/`DEEPSEEK_PRO` 常量仍在 Kotlin，未进 `model_registry` FFI。iOS 不要照抄这些常量；按 `ModelInfo` / `resolveReasoningEffort` 的返回行动；如果产品需要 `adjustableTopP`，等 Rust 迁移后再接。
- **P0-1 残留边界**：输入收集（消息扫描/权重缓存、图像/模型切换/时间注记、usage 聚合）、自动压缩触发编排、`TokenEstimate.format` 与费用展示由宿主负责；统计/阈值/压缩计划/分组由 Rust 负责。
- **P0-2 残留边界**：ZIP/字节/Base64/文件 IO、进度回调、临时文件；导入冲突策略（`planSessionImport`）与整会话 Markdown/DeepSeek 导出（`exportMarkdown*`/`deepseekExport*`）已迁，宿主只执行计划与文件写入。
- **“规则全部迁移”不等于“iOS 功能全可用”**：G4/G5 已有代码修复与单测（§6，真实 key 未实测），剩余工作主要是把协议契约在 Swift 侧实现并在 Mac 上完成外壳/网络/存储/导入导出与验收；按 §7 逐阶段验收，不阻塞首个可聊天/可恢复的版本。

## 6. 协议边界（G2/G4/G5/G8/G12 已代码修复；真实 key 未实测）

以下为 `docs/TOOLS-CONTEXT.md` 的现行结论（2026-12-31 Round 11）；G4 已迁入 Rust `promptPlan`，G8/G12 已迁入 Rust `toolContractPlan`（均 Swift 直接复用），G5 仍在 Kotlin 网络层（Swift 需按 §10.6 契约实现）。协议修复**均尚未用真实 API key 实测**；iOS 工具循环实现必须继承这些边界，不能假装已验证。

| 缺口 | 当前状态与影响 | iOS 处理建议 |
| --- | --- | --- |
| **G4**（已修，**Rust 共享层**；真实 key 未实测）OpenAI Chat Completions + `tools` + thinking | Rust `prompt_assembly::plan` 已实现：历史 assistant 回放非 inherited 思考块（或持久化 reasoning）；任一实际发送的 assistant 缺失可回放 reasoning 时输出 `toolsDisabled` + `missingReasoningIds`，宿主禁用全部工具并显示 banner；非 thinking/无工具/Responses/Anthropic 不发该字段。按 `promptPlan` 的 `apiStyle`/`thinkingEnabled`/`toolsWouldBeOffered` 输入工作；Kotlin 规则文件已删除。细节见 `TOOLS-CONTEXT.md` §10.6 | iOS 直接调用现有 **`promptPlan`** 并传入 assistant `reasoning`/`timeline` 与 `apiStyle`/`thinkingEnabled`/`toolsWouldBeOffered`，然后执行返回的 `replayReasoning`/`toolsDisabled`/`reasoningByMessageId`——**无需在 Swift 重写提取/守卫规则**。真实端点是否 400 仍需 Mac/真实 key 验收；统计口径见 `CONTEXT-STATS.md` |
| **G5**（已修，代码/单测；真实 key 未实测）Anthropic 同轮工具续写 content | Kotlin `agentLoop` 现已保留流式 thinking(+signature)、text、客户端 tool_use 的原始顺序；`AnthropicAgentAdapter` 发送完整 assistant content 后再发配对 user `tool_result`。服务端 web 工具块不回放 | iOS 做 Anthropic 客户端工具循环时，按 `TOOLS-CONTEXT.md` §10.6 保留完整 thinking/text/tool_use 顺序；契约可照搬。仍需真实 key 验证，不宜先宣称已解决 |
| **G2**（已修，代码/单测；真实 key 未实测）Anthropic 工具说明曾拼进 `system` | Rust `anthropic_request` 现在：system 只含配置/默认提示词，跨轮字节稳定；搜索/生图说明由实际发送的 tools 推导并追加到尾部 user 消息（初始请求与 follow-up 同理），工具撤回后说明消失。OpenAI 原本已尾部化 | iOS 直接使用 `anthropicRequestPlan`/`promptPlan` 输出；不要再把工具说明拼回 system，也不要自行重建尾部 note（否则两端缓存/行为漂移）。真实 key 缓存命中收益待 Mac/真机 A/B 实测（TOOLS-CONTEXT §10.7） |
| **G3**（高 → 部分已修，Round 14 审计）原「图片工具按单轮意图暴露、Flash 图片轮切搜索路由」 | 当前 HEAD：`image_tool_enabled` 与 `search_route` 不依赖 intent；Flash 文本轮/生图轮都声明 `generate_image` 且同为 `FLASH_BRIDGE`（`tool_policy.rs:366-386`、`search_route.rs:65-92`、`turn_policy_tests.rs:682-687`）。剩余逐轮变化：URL/联网开关/`textOnly`/G14 预算/工具次数/G4 缺 reasoning/prefix-omit | iOS 按 `toolPolicyPlan` 结果发，不自行按生图意图增删工具；工具表仍会随上述非 intent 条件变化，观测 `cacheHitRatio` 而非承诺命中率；Gemini native 生图轮走直连、不发聊天请求 |
| **G8**（已修，**Rust 共享层**）跨对话记忆三重门控与 UI 不一致 | Rust `toolContract` 统一输出：契约分类（legacy/允许/冻结/损坏）、真实准入（契约 ∧ 全局 ∧ 会话 ∧ limit>0）、开关 UI 的 `checked`/`toggleEnabled`/原因、预取注入计划（发送时重新门控）。Kotlin `ToolContractUx.kt` 只剩类型与 JSON 适配；旧行为“全局关时不显示、拨动无效”已由 Rust 规则纠正 | iOS 直接调用 **`toolContractPlan`**：请求带 `snapshotAllowsMemory`（无快照为 null）/`invalid`/`globalEnabled`/`conversationEnabled`/`limit` 等，按返回的 `memoryContract`/`memoryAllowed`/`memoryUi`/`injectionPlan` 渲染与检索；不要在 Swift 重写门控或菜单可见性。详见 `TOOLS-CONTEXT.md` §10.8 |
| **G10**（中 → 部分已修，Round 20）记忆注入只改最新一条 user 且不落库 | 原机制：下一轮重建历史时 `u_n` 恢复原文，上一轮交换落在缓存前缀外。**修复**：Rust `promptPlan` 接受 `memoryHistory:[{messageId,text}]`，历史 user 回放保存的记忆前缀（字节稳定），最新 user 用当前 `memoryText`，输出 `memoryPrefixes`；Android 用私有 SharedPreferences 侧存（不进备份/Room），重装丢失回退旧行为 | iOS 保存 `(conversationId,messageId)→memoryText`（自己的存储），每次请求传 `memoryHistory` 并按 `memoryPrefixes` 给历史 user 贴前缀；最新 user 用当前 memoryText；不要改写落库消息/备份。未验：真实长对话 `prompt_cache_hit_tokens` A/B、时间注记逐轮变化、侧存清理 |
| **G14**（部分已修，Round 12/15）轮内工具历史/预算 | 压缩只在发送前基于消息估算；无轮内压缩。Round 12 共享 **`toolPolicyPlan` op `toolTurnBudget`**：每轮传入 `windowTokens`/`usedTokens`/`liveToolHistoryTokens`，返回 `allowTools`（10% window 安全预留，下限 1024；未知窗口保持 allow）。**Round 15 同一 op 增加 `resultCharBudget`**（未知窗口 12000；否则 `clamp((remaining − reserve) × 3, 2000, 12000)` 字符），宿主据此截断每次工具结果（Android 独立搜索/抓取与 Flash 读链已接；Flash 读链另有 4000 上限）；**Round 17 增加 `maxToolCallsThisRound`**（未知 4；工具撤回 0；否则按 resultCharBudget 1/2/3/4 档），宿主与策略上限取小限制本轮执行数；**Round 19 增加 `turnResultCharBudget`**（`resultCharBudget×2` 钳 4k–24k；未知 `null`），宿主按结果长度扣减整轮累计字符预算，耗尽后停止后续工具调用；**Round 23 增加 `compactToolHistory`/`keepRecentToolResults`/`oldToolResultCharLimit`**（live > max(remaining/2,2048) 时把更早工具结果截为 excerpt+marker，保留最近 2 条与配对 id/顺序）。Kotlin `agentLoop` 接 `turnBudget` 回调并在 `allowTools=false` 时记 transcript `context_budget` | iOS 每轮调用同一 op：`allowTools=false` 时撤回全部工具；把 `resultCharBudget` 用于每次工具结果（搜索/抓取/读链）；用 `maxToolCallsThisRound` 限制本轮工具调用数，用 `turnResultCharBudget` 控制整轮累计结果字符数，并在 `compactToolHistory=true` 时压缩更早工具结果（保留最近 2 条、只改结果文本）。未修部分：模型化轮内摘要、真实长网页 + 大历史与真实 key 缓存验收；`3 chars/token` 是近似保护 |
| G6 / G9 / G13 / G15 | 已修/按决策处理/部分已修（历史只投影正文、联网 live 开关、legacy 交叉、文案陈旧）；细节见 `TOOLS-CONTEXT.md` §10 | 可直接按现行 FFI/文档实现；不要恢复旧行为 |
| **G12**（已修，**Rust 共享层** + 宿主）损坏快照无修复出口 | Rust `toolContractPlan` 输出 `repair.visible`/`rebuildEnabled` 与 `installRebuilt`：仅损坏契约显示修复入口；切换会话或重建中禁用；写库失败/已切走不装内存，写库成功且仍在目标会话才替换；legacy 不显示修复入口。Kotlin 已接“重建工具契约”按钮与 `rebuildAgentSessionImpl` | iOS 按 `toolContractPlan` 的 `repair` 显示/禁用“重建契约”按钮，重建后同样只在 `installRebuilt=true` 时替换内存快照，并继续用 `agentSessionPlan` 生成新契约；legacy 首次打开是否补契约仍按产品决策，不要显示损坏提示 |
| G1 / G11 | G11 **已代码修复（Round 16，共享 `imageAdmission`；真机/真实 key 未验）**；G1 部分已修 | 生图准入现由 `toolPolicyPlan` op `imageAdmission` 统一输出 `allowExplicit`/`allowAutoTool`/`allowNativeDirect`（契约 ∧ 路由）；`native_gemini_turn` 已加 `image_generation_allowed` 条件，不再直连绕过。显式/重试/原生直连三处都需按同一结果门控；legacy 无快照允许，已冻结快照需新开对话启用。冻结契约与 live 路由边界仍走 `agentSessionPlan` |

## 7. iOS 验收清单与执行顺序

> 原则：先静态契约 → 再 smoke → 再外壳/存储 → 网络/流式 → 导入导出/压缩 → 工具循环/分享/设置 → 最后 22 套对等设备验收。每阶段有可复现证据才进入下一阶段；真实 key 协议验证（G4/G5 已代码修复，Swift 需实现同一契约）与宿主平台能力在验收单上单独标红，不要用“Android 已通过”替代 iOS 实跑。

### 阶段 0：任何机器（含 Windows）可做

- [ ] `python scripts/check_ios_smoke_contract.py` → `IOS_SMOKE_CONTRACT_PASS`；记录 binding 计数 `259/10/39/35/16/5`。
- [ ] `python scripts/check_shared_rule_ownership.py --strict-duplicates` → `SHARED_RULE_OWNERSHIP_CHECKS_PASSED`，记录 PENDING 实时数量（当前 0/0）与双实现告警（当前 0）。
- [ ] 只读对账：`bindings/swift/ChatCoreFFI.swift` 顶层函数/对象与 `crates/chat-core-ffi/src` 的 `#[uniffi::export]` 一致（当前 259/259、10/10；若新增 FFI，先 `gen-bindings` 再更新清单/脚本）。
- [ ] 文档一致性：三处 `ios-ffi-summary`、`ios-ffi-inventory`、`ios-ffi-objects`、`ios-ffi-types` 与绑定一致；`docs/IOS.md`、`ios/SwiftUISmoke/README.md` 无旧数量（207/276/69 等）残留。

### 阶段 1：Mac 环境 + 绑定 + XCFramework + smoke

- [ ] Xcode、`rustup` target（真机 + arm64 模拟器）就绪；`bash scripts/gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`。
- [ ] `bash scripts/build-ios-xcframework.sh` → `build/ios/ChatCoreFFI.xcframework`（两 slice）+ `build/ios/swift/ChatCoreFFI.swift` 与 `bindings/swift/ChatCoreFFI.swift` 一致。
- [ ] 新建 SwiftUI app target：XCFramework **Do Not Embed**；`ChatCoreFFI.swift` 加入 Compile Sources；`ChatCoreSmokeView.swift` 加入 target；根视图展示。
- [ ] 点击 **Run core smoke**，界面输出 `SWIFT_UNIFFI_SMOKE_PASS` 且逐行匹配：
  - `ids=[zeta, alpha]`、`zetaContext=65536`、`metadata=[alpha, zeta]`
  - `contextStats=window:128000,used:1164,total:1074,threshold:96000`
  - `model=deepseek-flash,DeepSeek V4.1 Flash,window:1000000,vision:true,thinking:true`
  - `shareId=Example_123`
  - `tools=[simplechat_independent_search, simplechat_independent_fetch, generate_image]`
- [ ] 记录 Xcode/macOS/模拟器或真机型号、命令、输出截图到 `docs/IOS.md`。**未完成本阶段前，后续阶段都不算开始。**

### 阶段 2：外壳、存储、Keychain、设置、模型目录

- [ ] SwiftUI 外壳（Root/会话列表/聊天/设置/收藏/历史/引导）；`NavigationStack`、抽屉/分栏、深色/动态字体、键盘避让。
- [ ] 存储选型与 schema（会话/消息/收藏/草稿/附件/预设/状态快照）；SQLite/GRDB 或 SwiftData，含迁移与损坏恢复出口。
- [ ] Keychain（API keys、同步密码）、`UserDefaults`/文件（非敏感设置）；`SettingsCore(restoreStoredJson:)` 启动恢复；`SettingsCore.decode`→`plan`→apply patches→`publishStoredSettings` 闭环；`SettingsError` 本地化。
- [ ] 模型目录：`parseModelListing` + `resolveModelInfo`/`pickerModels`/`knownModels`；`ModelInfo` UI 映射；`CatalogError` 处理；`Provider.kt` 残留常量不复制。
- [ ] 会话：`ConversationRuntime` 创建/打开/列表；`titleDerived` 兜底；标题生成 `titlePlan`；`checkpoint`/`load` 持久化恢复。
- [ ] 通过示例：新建会话、发一条本地/回显消息、重启 app 后列表与消息恢复（`dataIntegrity` 的 iOS 等价物）。

### 阶段 3：网络、请求装配、流式、工具循环（核心聊天）

- [ ] `URLSession` + SSE 分帧；`decodePayload`（OpenAI）/`anthropicStreamDecodePayload`（Anthropic）接入；`anthropicStreamErrorMessage`；`[DONE]`/`message_stop` 处理。
- [ ] `promptPlan`/`promptInstructionsPlan`/`anthropic*Plan`/`requestOrderingPlan`/`replyTimelinePlan` 接入；`toolPolicyPlan`/`toolContextPlan` 接入；`timeContext*`/`latestReminder*` 由宿主时钟/语言/时区提供入参。
- [ ] `ConversationRuntime.beginTurn`→`pushStream`→`finishTurn`/`cancelTurn`/`resetTurn`；`pollEvents` 游标；断网/停止/重试/策略拒绝。
- [ ] 工具循环：`toolDefinitionsPlan`、`toolRuntimeInstruction`、`toolWebTools`、`agentSearchRouteResolve`、`webSearchStatePlan`、`imageIntentPlan`；宿主执行真实 HTTP；**G4/G5 已代码修复，Swift 按 §6 与 TOOLS-CONTEXT §10.6 实现同一契约并真实 key 验收**。
- [ ] 通过示例：本地 HTTP loopback（类似 `r6-rustFlow`）跑通 reasoning/emoji/Markdown/usage、停止、重试、切分支、重开 DB。

### 阶段 4：上下文统计与压缩

- [ ] `contextStatsPlan`/`contextStatsDerive`/`tokenWeight`/`tokenEstimateFromWeight`/`contextSystemPresetPlan`；SwiftUI 统计面板、分组、百分比/告警色；与 Android `CONTEXT-STATS` 契约对拍。
- [ ] `contextCompact*` 阈值设置；`compactionPlan`；`compactionBatchNew`→`CompactionBatch.call` 流程→`free()`；`compactionFingerprint`；`checkpoint` 中压缩状态恢复。
- [ ] 通过示例：接近阈值时自动压缩并重试（`r6-compaction` 的 iOS 等价物）；P2-9 目标长度档位已迁；P1-2 压缩响应失败分类已迁（`netCompactionFailurePlan`），记录 iOS 映射结果。

### 阶段 5：导入导出、备份、DeepSeek、Chatbox

- [ ] 自有备份导出→导入 round-trip；备份文件可被 Android 导入（用仓库 fixture/跨端文件人工验证）；流式大附件导出内存受控；`ownBackup*` 全部接入；ZIP/字节/附件由 Swift 完成。
- [ ] DeepSeek 导出 ZIP 导入 + 分享链接：`DeepSeekSessionScanner`/`DeepSeekShareScanner`/`DeepSeekMessageReader` 的 `feed`/`finish` 生命周期；64KB 块；drafts 即时落库；`deepseekShareId`；本地化 ShareUnavailable/ShareNoText；图片字节落盘。
- [ ] Chatbox V2/V3：`chatboxPlanArchive`/`chatboxV3*`/`chatbox*`；真实 ZIP fixture 导入；图片资源映射；未知 entry 处理。
- [ ] 导入冲突/合并走 `planSessionImport`（P1-3 已迁；返回 JSON 字符串，Swift 解析后执行 DB 事务与草稿/收藏保护）；整会话 Markdown/DeepSeek 导出（P1-6）仍标为阻断项，迁移前不承诺与 Android 相同导出格式。
- [ ] 通过示例：`BackupCompatibilityRegression` 的 iOS 等价物；Android→iOS、iOS→Android 各一轮。

### 阶段 6：复制/分叉/回收站/收藏/预设/分享/同步/语音

- [ ] `conversationDuplicatePlan`、`conversationForkPlan`、`backupFresh*`、`messageTreeQuery`/`treeIndices` 接入；DB 事务与附件引用。
- [ ] 回收站：`messageTrashPlanChange`/`Delete`；多选删除/分享分组走 `chatDeletionMessageIdsResponse`/`chatShareGroupsResponse`/`chatSingleMessageGroupsResponse`（P1-4 已迁）。
- [ ] 收藏/草稿：`favorite*`、`repositoryDraftForStorage`、`repositoryTitleForStorage`；预设：`presetCatalogDefaults` + `presetReconcile*`（P2-8 已迁；4 内置/6 退役/6 指纹）；不复制 Kotlin 目录表。
- [ ] 分享：`shareFileName`/`shareMarkdown`/`sharePlainText` + `UIActivityViewController`/`ShareLink`/`UIPasteboard`；P1-4 已迁；`P1-6`/`P2-1` 标红；分享图先不做或实验。
- [ ] WebDAV：`dav*` + `syncPlan`；PROPFIND/PUT/GET/DELETE；冲突 UI；同步密码 Keychain。
- [ ] 语音：`voice*`/`speech*` + `SpeechPcmGate`/`SpeechPcmWriter`；`AVAudioSession`/播放队列；P2-3 分块走 `textChunks`/`speechTextChunks`/`TextChunksSession`；自动朗读资格走 `autoReadReplyIndex`（P2-7 已迁），播放生命周期宿主实现。
- [ ] 图片：`imageRequestPlan`/`imageResponse`/`imageModelListingPlan`/`imageHttpError`/`apiImage*`；生图路由/准入走 `turnToolPolicyPlan`（P1-1 已迁）；PhotosPicker、相册保存、图片缓存。
- [ ] 费用走 `pricingCost`（P2-6）、续写走 `continuePolicyCanContinue`（P2-4）、默认命名走 `settingsUniqueProfileName`（P1-5）、搜索一致性走 `search*`（P2-5）、消息索引/大纲走 `messageIndex*`（P2-2）、压缩档位走 `compactionPlan` 新 op（P2-9）；宿主只做格式化/UI/网络；P1-6/P2-1 仍标红；不重写 Swift 规则。

### 阶段 7：22 套设备回归的 iOS 对等验收

Android 侧最新全量证据：`artifacts/r11-*.log`（22 个唯一套件 / 22 个文件；共 140 条 `PASS`，每份末尾 `ALL DEVICE REGRESSIONS PASSED`；记录时间 2026-12-31 23:37–23:47，Round 11 最终构建，API29 模拟器 heapgrowthlimit 调至 256MB 后执行；22 套一次通过）。Round 12–13（G14 工具预算、侧滑整页等比缩放/侧边栏去压暗/START 整块底幕/投影连续）只跑定向套件 `navigation` 22 + `composer` 7 + `appearanceMatrix` 5 = **34 PASS**（`artifacts/r12-navigation.log`、`r12-composer.log`、`r12-appearanceMatrix.log`）；全量 JVM 241 suites / 2699 tests（`artifacts/r26-jvm-full.log`）、Rust 887 passed（`artifacts/r23-rust-full.log`；Round 12 时为 2691/885）；Round 15 定向 `tool_policy` 19 项与 `TurnToolPolicyTest`；Round 16/17/19/23/26 重跑或定向验证 G11/G14/G10（Round 23/26 全量 JVM 2699 / Rust 887）；Round 21/25 用最新 APK 定向设备回归（31 / 26 PASS，`artifacts/r21-*.log` / `r25-*.log`），未跑设备全量。iOS 必须逐项做对等验收并记录（不是复用 Android 结果）：

| # | Android `final` 套件 | 覆盖 | iOS 对等验收（建议） |
| --- | --- | --- | --- |
| 1 | `agentSwitches` | 联网/模型/思考 live 切换与工具请求矩阵 | 运行时切换后下一轮请求与 `turnToolPolicyPlan` 输出一致（P1-1 已迁）；G3 剩余非 intent 逐轮变化（URL/开关/预算）标红 |
| 2 | `appearanceMatrix` | 外观矩阵下布局/IME/工具选择保留、流式中切布局 | 深/浅色、Dynamic Type、横竖屏下流式不中断、输入不丢 |
| 3 | `codeFold` | 代码围栏流式折叠与停止后保持 | Markdown 代码块折叠/展开在流式与完成后一致 |
| 4 | `compaction` | OPENAI/ANTHROPIC 超窗自动压缩并重试；重启后 checkpoint 恢复 | `contextStatsPlan`→`compactionPlan`→重试；压缩后历史与 checkpoint 恢复正确 |
| 5 | `composer` | 输入框上扩/回缩、图片模式、编辑提示词、全屏图片手势 | SwiftUI 多行输入、键盘避让、焦点恢复、图片模式与图片查看器 |
| 6 | `dataIntegrity` | agentSession 持久化、迁移、备份与附件恢复 | 重启/迁移/备份恢复后会话、附件、状态一致 |
| 7 | `historyScroll` | 400 行历史滚动性能（p95 记录） | 400 行历史 + 图片/Markdown 滚动不卡顿；记录帧时间 |
| 8 | `historyShell` | 窄屏外壳、手势不误触侧栏 | compact 宽度下手势/抽屉/导航不冲突 |
| 9 | `markdownCard` | 围栏/缩进块渲染一致 | Markdown 块渲染、卡片/表格/代码样式 |
| 10 | `math` | 行内分数/方框/超长回退/引用列表 | 数学公式渲染或明确降级策略（iOS 可先 WebView/原生方案） |
| 11 | `nativeShare` | 分享图原生渲染：气泡主题/隐藏品牌/数学与表格/长图分页/取消释放 | `ImageRenderer`/CoreGraphics 分享图与 PNG 分页；文本项/分块/公式-代理对保护走 P2-1 的 `shareRenderPlan`/`shareSectionUsesMarkdown` |
| 12 | `navigation` | 搜索、历史、设置、导航路径 | `NavigationStack` 路径、返回手势、搜索高亮 |
| 13 | `onboardingUi` | 引导向导、跳过/选色/记忆开关、写设置 | 引导流程 + Keychain/UserDefaults + `SettingsCore` 落盘 |
| 14 | `pathScroll` | 多版本路径滚动锚点、计数/箭头固定 | 版本路径滚动锚点、计数/切换按钮固定 |
| 15 | `rustFlow` | HTTP loopback → Rust SSE → UI/Room：reasoning/emoji/Markdown/usage、停止/重试/分支/DB | URLSession SSE + `ConversationRuntime` + DB 的等价闭环 |
| 16 | `search` | 搜索高亮/推理搜索/分支/搜索一致性 | 搜索高亮与自动淡出、搜索工具循环、结果注入、分支历史；P2-5 已迁，走 `search*` FFI |
| 17 | `selection` | 双击选词、跨段选择、流式锚点稳定 | 原生文本选择/长按菜单/跨 Markdown/表格选择；选区与滚动锚点稳定 |
| 18 | `services` | 工具配置、加密、重启、profile 切换/复制、语音配置 | Keychain 持久化、`SettingsCore`、profile 切换、语音配置 |
| 19 | `share` | 分享分组/多选、复制/Markdown/图片、推理隐藏、PNG 分页、多选删除 | `shareMarkdown`/`sharePlainText` + 选择态；分享分组/多选走 `chat*Response` FFI（P1-4 已迁）；P2-1 分享图文本规则已迁（`shareRenderPlan`/`shareSectionUsesMarkdown`），渲染仍由宿主实现 |
| 20 | `streamConcurrency` | 重复“继续”只发一次请求、保留原回复 | Swift actor/任务去重、幂等续写 |
| 21 | `ui20` | 外观不再暴露 Simple/Liquid 样式选择；编辑器预设/模式切换/主题提交 | 外观设置无旧样式入口；主题/模式选择与提交一致 |
| 22 | `uniffi` | Kotlin 绑定→单 `.so`：ID/窗口/元数据/typed errors/生产适配 | iOS 对等物：`check_ios_smoke_contract.py` + `ChatCoreSmokeView` + `CatalogError`/`SettingsError` 处理 |

### 阶段 8：收尾与记录

- [ ] 回填 `docs/IOS.md`：Xcode/macOS/Swift 版本、设备/模拟器、构建与 smoke 命令、22 套结果表（PASS/FAIL/阻断 + 证据路径/截图）。
- [ ] 对未通过的 P1/P2/G 项登记负责人/阻塞原因和计划；不得把“Android 通过”写成 iOS 通过。
- [ ] 重新生成绑定并复跑 `python scripts/check_ios_smoke_contract.py`、`bash scripts/gen-bindings.sh --check`，确保提交时文档/绑定/smoke 同步。

## 8. 风险与开放问题

1. **尚未编译/运行 Swift**：当前环境是 Windows，没有 `swiftc`；Smoke 只做了静态契约与代码审查，Xcode 首跑仍可能暴露 Swift 类型/API 细节问题（`JSONSerialization` 桥接、Swift 6 严格并发、`@unchecked Sendable` 警告、`precondition` 命中时无诊断输出）或链接问题。阶段 1 是明确闸门。
2. **绑定漂移与并行开发**：若先生成绑定后改 Rust、或反之以手改绑定，都会让契约检查失真。必须坚持 `gen-bindings.sh` 重生成 + 契约脚本；`docs/SHARED-RULE-OWNERSHIP.md` 已同步为当前快照（360 文件 / RUST_WRAPPER 84 / KEEP 187 / UI_STATE 89 / PENDING 0），仍以脚本实时输出为准。
3. **归属基线已收紧到 0**：2026-12-31 19:25 快照为 `PENDING 0 / baseline 0`。如果新增共享规则却先落在 Kotlin，必须先迁 Rust/FFI 再登记归属；基线只允许保持 0，不能重新放松。
4. **G4/G5 已代码修复但仍需真实 key 验收**：G4 已进 Rust `promptPlan`（Swift 直接复用，含历史 reasoning_content 回放与缺失禁工具守卫）；G5 的 Anthropic 同轮完整 content 组装仍在 Kotlin 网络层，Swift 需按 TOOLS-CONTEXT §10.6 实现同一契约。第三方网关/官方 OpenAI 兼容通道的 400 可能只在真实 key 下暴露，验收时逐项记录。
5. **JSON plan 契约无版本号**：`*Plan` 多为 JSON string，字段名/默认值/顺序是隐式契约；Swift 适配层需要集中 DTO 解码与 golden 测试（用 Rust 单测里的 fixture）。任何 Rust 侧字段变化会直接破坏 iOS；建议后续给关键 plan 加 schema version 或 typed UniFFI record（现有 `SettingsCore`/`ModelInfo` 是正面例子）。
6. **`Optional` 语义与错误模型**：`nil` 可能表示“解析失败/不支持/已释放/空结果”，不同函数含义不同；Swift 必须逐函数处理（见清单注释和 Rust 单测），不能统一当空。`throws` 只覆盖 4 个顶层函数和 4 个对象；其余失败是 `nil` 或结果内 `Error`。
7. **线程/生命周期**：scanner/reader 的 `feed` 顺序、`finish` 消费状态、`CompactionBatch`/`CrossChatMemory` 必须 `free()`；Swift 任务取消/后台挂起可能导致对象长持或调用乱序。建议每个对象配一个串行队列/actor 包装，并在 UI 层封装生命周期。
8. **UTF-16 / 代理对 / 分块**：Rust 规则按 UTF-16 code unit 计长度；Swift `String` 与 `NSString` 的边界要小心（`take(70)`、20/280/262144 UTF-16 上限、64KB 块不拆代理对）。图片/JSON 的 `Data` 读取由宿主负责，块边界/大小要与 Rust 预期一致。
9. **Keychain/安全**：Android SecretBox/Keystore 的密文无法直接迁到 iOS Keychain；导出不含 key 的备份；iOS 备份/恢复后 Keychain 项可能需要重新输入。同步密码、Search API key、Image API key 分开管理，避免“复制配置即复制 key”的假设。
10. **导入格式兼容**：自有备份 v2、DeepSeek ZIP、Chatbox V2/V3 都要求 iOS 用真实 Android 导出的 fixture 做双向测试（仓库已有 `BackupCompatibilityRegression` 等 JVM 证据，但没有 iOS 设备用例）；冲突策略已可走 `planSessionImport`（P1-3），仍需在 iOS 侧实现计划执行与 DB 事务保护。
11. **本地化/默认标题/导出文案**：默认标题、角色名、Markdown 导出布局（P1-6）、分享图（P2-1）依赖本地化字符串；Swift 侧需要自己的 `Localizable.strings`，不能复用 Android `strings.xml`。
12. **设备/性能/平台差异**：Android 22 套 `final` 是 Android 设备证据；iOS 的键盘/安全区/手势/分享面板/相册权限/后台音频/文件选择器行为不同，需按 §7 的 22 行逐项做对等测试，尤其是历史滚动性能、流式并发、后台恢复。
13. **无 `.xcodeproj` 入库**：仓库不提交 Xcode 工程；团队需自建并固定 Build Settings/Swift 版本/最低 iOS 版本，并把工程配置记录到 `docs/IOS.md`。

## 9. 命令与相关文件

```bash
# 任意系统（Python 3.8+，零依赖；Windows 用 python）
python scripts/check_ios_smoke_contract.py
# 预期：IOS_SMOKE_CONTRACT_PASS + binding/inventory/types/refs/smoke 摘要

# Kotlin 归属/PENDING 实时状态
python scripts/check_shared_rule_ownership.py
python scripts/check_shared_rule_ownership.py --verbose

# macOS：绑定漂移 + XCFramework + Swift smoke（详见 docs/IOS.md）
bash scripts/gen-bindings.sh --check     # BINDINGS_UP_TO_DATE
bash scripts/build-ios-xcframework.sh
```

- [docs/IOS.md](IOS.md) — iOS 开发/集成/排障与 22 套设备回归清单
- [ios/SwiftUISmoke/README.md](../ios/SwiftUISmoke/README.md)、[ios/SwiftUISmoke/ChatCoreSmokeView.swift](../ios/SwiftUISmoke/ChatCoreSmokeView.swift)
- [bindings/swift/ChatCoreFFI.swift](../bindings/swift/ChatCoreFFI.swift) — 生成 Swift 绑定（只读权威）
- [scripts/check_ios_smoke_contract.py](../scripts/check_ios_smoke_contract.py)、[scripts/shared-rule-ownership.tsv](../scripts/shared-rule-ownership.tsv)
- [docs/SHARED-RULES.md](SHARED-RULES.md) — P0/P1/P2 迁移定义与状态；[docs/SHARED-RULE-OWNERSHIP.md](SHARED-RULE-OWNERSHIP.md) — 归属规则（快照可能滞后，以脚本实时输出为准）
- [docs/TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) — G1–G15 缺口与 live 控制边界；[docs/CONTEXT-STATS.md](CONTEXT-STATS.md) — P0-1 契约；[docs/OWN-BACKUP.md](OWN-BACKUP.md)、[docs/DEEPSEEK-IMPORT.md](DEEPSEEK-IMPORT.md)、[docs/CHATBOX-BACKUP.md](CHATBOX-BACKUP.md) — 导入导出契约；[docs/MODEL-CATALOG.md](MODEL-CATALOG.md) — P0-7 契约

<!-- ios-ffi-summary: top-level=259 objects=10 object-methods=39 records=35 enums=16 error-enums=5 -->
