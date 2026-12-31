# 上下文占用统计：分类、口径与界面

> 更新：2026-12-31（Round 11：所有明细占比统一按**窗口**算；摘要 hover 层圆角裁剪处补 8dp 底部内边距，进度条不再被削；撤回 Round 10 的混合基准标注与滚动淡出）。适用范围：Android 输入面板「上下文信息」（`ContextPanelContent`）及其 Rust 校验状态。相关：[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md)（工具/思考回放协议）、[ARCHITECTURE.md](ARCHITECTURE.md)（总体边界）、[SHARED-RULES.md](SHARED-RULES.md)（归属审计）。

## 1. 为什么参考图里有「思考」，我们这里没有

参考图（DSH 的上下文占用面板）把「思考」列为独立类别，是因为 **DSH 的上下文装配在部分协议/场景下确实会把思考内容放进模型输入**：带签名的 thinking 块、工具循环内的推理、以及导入历史按无签名 thinking 发送（见 [TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §3、§4）。因此 DSH 把它计入「已用上下文」是对它自己请求内容的统计。

本 App **当前** 的请求构造只发送 `message.content`（`reasoning` 只用于本地展示与「累计思考时长」），所以按现有行为，思考不会进入下一轮输入，上下文统计也就**没有**「思考」桶。界面上也不再放解释句——统计只列实际计入的类别。

> 协议注意：OpenAI 兼容 + `tools` + thinking 时，官方要求历史轮次回传 `reasoning_content`，否则可能 400（本仓库 G4）。Round 9 已把历史 reasoning 提取与缺失守卫迁入 Rust `prompt_assembly::plan`（Kotlin/Chat Completions 与 Swift 共用 `promptPlan`；缺失则本轮禁用工具并提示，见 TOOLS-CONTEXT §10.6）；目前**未在真实 key 下实测**，也尚未把「仅统计实际回传的思考」纳入统计口径。

## 2. 分类与分组

`ContextSegmentKind`（Kotlin 枚举在 `ContextUsage.kt`；Rust 镜像/快照校验在 `p13_states::chat_context_stats_state.rs`，统计输出复用同一枚举）：

| kind | 界面文案（中/英） | 计入什么 | 分组 |
| --- | --- | --- | --- |
| `SYSTEM_PROMPT` | 系统 / System | 自定义系统提示、内置默认系统提示、禁英文思考、生图/模型切换头注、时间/日期/元数据等逐轮动态上下文 | 配置与规则 |
| `PRESETS` | 预设 / Presets | 已启用预设的正文（按预设列表顺序，空内容跳过）。与真实请求共用 Rust `system_preset_plan` 拆分规则 | 配置与规则 |
| `TOOL_DECLARATIONS` | 工具声明 / Tool declarations | 每轮随请求发送的工具 schema、工具使用说明、运行时工具状态 | 配置与规则 |
| `COMPACTED_HISTORY` | 已压缩对话 / Compacted history | 压缩摘要（回顾提示语 + 摘要正文） | 会话内容 |
| `MESSAGES` | 消息 / Messages | 实际回传的用户/助手正文 + 每条消息固定开销（+8 token） | 会话内容 |
| `ATTACHMENTS` | 附件 / Attachments | 回传消息中的图片/文档 token 估算 | 会话内容 |
| `TOOL_HISTORY` | 工具调用 / Tool calls | 跨轮历史已不回放任何工具块（恒 0）；当前轮尚未落库的临时工具循环仍计入 | 会话内容 |
| `MEMORY` | 记忆 / Memory | 实际拼进最新 user 消息的跨对话记忆 | 会话内容 |
| `MEMORY_RESERVE` / `AUTO_COMPACT_RESERVE` / `FREE_SPACE` | 预留与可用 | 记忆预留、自动压缩预留、窗口剩余空间；**不计入已用** | — |

- 旧枚举 `TOOL_CALLS` 已拆为声明与调用历史两类；Rust 侧保留 `ToolCalls` 仅用于兼容旧快照恢复（`ToolDeclarations`/`ToolHistory` 为新增值）。
- 旧 `SYSTEM_PROMPT` 文案「系统提示词」已改为「系统」；预设不再并入系统，而是独立一类。
- `ContextSegmentGroup` 决定明细分组；`ContextStats.usedForGroup(group)` **按 token 降序返回（同值按固定展示顺序）**。排序与成员筛选由 Rust `context_stats` 计算（`groups.config` / `groups.session`），`ContextUsageUi.kt` 只做查表。
- Rust `context_stats` 输出为每个 segment 带 `used` 标志（`breakdown` 为已用项，`segments` 末尾追加预留/空闲）。Kotlin 的 `ContextSegment.isUsed` 直接使用 plan/derive 给出的标志；仅当代码直接构造 `ContextSegment(kind, tokens)`（快照 DTO 映射、设备回归）时，才走按枚举静态分类的默认值，该默认集合与 Rust 的 used 集合由契约测试锁定一致。

## 3. 口径

1. **已用上下文 `usedTokens`** = 上表 8 个已用类别的 token 之和（本地估算，非计费）。Rust `context_stats_plan` 在生成 `breakdown` 后重新求和，不接受宿主传入的 `usedTokens`。
2. **占用率** = `usedTokens / windowTokens`（`f32`，0..1 钳制；窗口 ≤ 0 时为 0）；**百分比** = `(ratio * 100).toInt()`（截断，不四舍五入）。二者都由 Rust 计算。
3. **分类百分比（Round 11 统一口径）** = 该类 / `windowTokens`。**所有行**（会话内容、配置与规则、预留与可用）都用与顶部占用率相同的窗口分母，不再混用「占已用 / 占窗口」。例如 1M 窗口下 System 72 token 显示 `<0.1%`，Auto-compact reserve 32k 显示 `3.2%`，Free space 968k 显示 `97%`；顶部 `<1%` 与各行可相加核对。纯展示除法留在 UI，`usedTokens`/`ratio`/`percent` 仍由 Rust 计算。
4. **系统 vs 预设**（全部在 Rust）：
   - `presetTokens = fromWeight(weight(启用预设文本按 "\n\n" 连接))`；
   - `systemOnly = max(fromWeight(weight(完整系统文本) + weight(头注) + weight(模型切换提示)) − presetTokens, 0)`；
   - `SYSTEM_PROMPT = systemOnly + runtimeTokens`（runtime = 非空时间/元数据注记的权重和取整）。
   启用预设内容/顺序/裁剪与最终系统提示词拼装由 `system_preset_plan` 一次给出；请求构造（`ChatViewModelPartsRequest.kt`）、提示词预览（`InputPanelsParts4.kt`）、压缩估算与统计都经 `ConversationSettings.composedSystemPrompt/enabledPresetContents` 调用同一导出，不再有第二份拆分规则。
5. **权重取整**（`TokenEstimate.fromWeight` → Rust `token_estimate_from_weight`）：`weight == 0 → 0`；否则 `round(weight / 12.0)`，最小值 1（与旧 Kotlin `roundToInt().coerceAtLeast(1)` 一致）。`TokenEstimate.weight` 仍由 Rust `token_weight` 计算。
6. **消息桶**：`MESSAGES = fromWeight(回传消息权重和) + 回传消息数 × 8`；`+8` 在 Rust。
7. **本地总内容**：`totalTokens = fromWeight(全部非流式消息权重和) + 本地保留附件估算`。
8. **压缩节省**：存在摘要且能在当前消息路径找到 `throughMessageId` 时，`compactedTokenSaving = fromWeight(被覆盖消息权重和) + 被覆盖附件估算 − fromWeight(回顾提示语 + 摘要权重)`；否则为 0。`COMPACTED_HISTORY = fromWeight(回顾提示语 + 摘要权重)`。
9. **缓存命中**：摘要优先用服务端回报的**最近一次** `cacheHitRatio`；还没有本轮数据时退回累计（仅当累计命中 token > 0，避免不报缓存的网关显示假 0%）。累计口径 = 全部有 usage 回复的 `cache_hit / prompt`，由 Rust 输出 `usageCacheHitRatio`（prompt 或 hit 为 0 时为 `null`，并钳制到 0..1）。「对话统计」里仍保留最近一次明细与累计用量。
10. **思考**：不计入；只保留「累计思考时长」这一时长统计，不折算 token。
11. **估算 vs 真实**：上下文分类是发送前本地估算（`TokenEstimate`）；「对话统计/本会话消耗/费用」来自服务端 usage，两者分开标注。
12. **预留**：自动压缩预留参与「可用空间」与预警阈值计算，但不进 `usedTokens`；进度条最右用不同灰度展示预留与空闲。
    - `autoCompactReserveTokens`：默认由窗口 + 持久化档位经 Rust `context_compaction_thresholds::recent_token_budget` 推导（25/50 字面百分比，100 为「保留 32k」哨兵）；`context_stats_plan` 也接受显式 `autoCompactReserveTokens` 覆盖（测试/特殊调用用）。阈值百分比换算函数 `autoCompactThresholdPercent` / `autoCompactThresholdTokensForSetting` / `autoCompactReserveTokens` 保持不变。
    - `autoCompactThresholdTokens = max(window − autoCompactReserve − memoryReserve, 0)`；`autoCompactRemainingTokens = max(threshold − used, 0)`；`freeTokens = max(window − used − autoCompactReserve − memoryReserve, 0)`。
    - `warningRatio`：无预留或窗口 ≤ 0 时用基准 0.6；否则 `(threshold / window).coerceIn(0.05, 0.95)`。`dangerRatio`：无预留时 0.9；否则 `(warning + (1 − warning) × 0.5).coerceIn(warning, 0.99)`。基准 0.6 / 0.9 由宿主作为 `baseWarningRatio` / `baseDangerRatio` 传入（对应 Kotlin `ContextWarningRatio` / `ContextDangerRatio`），Rust 默认值相同。
13. **分段 `segments`**（Rust）：`breakdown`（只含已用且 >0，固定请求顺序）→ `MEMORY_RESERVE`（>0）→ `AUTO_COMPACT_RESERVE`（>0）→ `FREE_SPACE`（>0）。`usedTokens` / `ratio` / `percent` 不包含预留与空闲。
14. **累计用量字段**：`usageReplies` / `usagePromptTokens` / `usageCompletionTokens` / `usageCacheHitTokens` 仍由 Kotlin 从消息列表汇总后传入；Rust 透传并派生 `usageCacheHitRatio`。费用 `usageCost` 仍由 Kotlin `Pricing` 计算（P2-6）。

## 4. 界面（按最新反馈收敛）

- **摘要（始终显示，点击展开/收起明细）**：一行显示「上下文占用 + 百分比」与「缓存命中小计」，下一行 `used / window tokens（估算）`，再下是分段占用条；接近阈值时显示一条短预警，压缩有效时显示已省 token。**没有环形图**，也不再放「思考不回传」说明句——靠数字与分类本身表达。
- **明细（默认折叠；展开后）**：沿用原来一行行的紧凑列表（圆点 + 类别 + tokens + 占比），不使用卡片块或行内条形图。顺序为：
  1. 会话内容（已压缩对话/消息/附件/工具调用/记忆，按 token 降序）
  2. 配置与规则（系统/预设/工具声明，按 token 降序）
  3. 预留与可用（自动压缩预留、可用空间等，弱化颜色）
- **下方**：原「对话统计」（本地内容合计、消息条数、平均首字延迟/速度、累计思考时长、最近一次缓存明细、本会话累计用量与估算费用）与「压缩」区块全部保留。
- 展开控件保留无障碍名 `context_legend_expand` / `context_legend_collapse`，设备回归仍可定位；`stats_context_usage` 标题保留。
- 面板高度：上下文统计页上限约为 `max(360dp, min(520dp, 屏高 × 62%))`（360×720dp 模拟器约 446dp），其余面板保持 360dp；内容超出仍由页内滚动承担。
- **摘要 hover/圆角与进度条（Round 11）**：用户指出「圆角把内容裁切了」实际是摘要块 `.clip(panelItemShape())`（14dp）连同 Compose `clickable` 的 hover/focus state layer 一起裁剪；hover 时灰色高亮块把它显形，底部 `SegmentedUsageBar` 两端和首行贴近弧线。不是面板 24dp 外框的问题。修复：保留 14dp clip 与点击/hover 反馈，摘要块上下内边距改为 `top = 3dp`（原值）、`bottom = 8dp`（原 3dp）；进度条两端避开 14dp 底弧，首行仍保持原来的紧凑。Round 10 的 `softScrollEdges` 淡出已撤回（用户明确不是边框裁切）。
- **窗口分母（Round 11）**：移除 Round 10 的 `占已用 / 占窗口` 分组标注与两条字符串；`ContextCompactGroup` 所有调用都传 `stats.windowTokens`。`ContextOverview.kt` 删除未使用的 `total`；`System 72` 显示 `<0.1%`。
- 证据：`artifacts/r11-context-panel3.png`（旧摘要排版：标题+右对齐百分比 → 进度条 → tokens+箭头；上下 3/8dp 间距，进度条两端完整；System `<0.1%`、reserve 3.2%、free 97%）。

## 5. Rust / Kotlin 边界与 FFI 契约

### 5.1 Rust 负责（`crates/chat-runtime/src/p13_content/context_stats.rs`）

| 导出（FFI 名 → Rust 函数） | 输入 | 输出 / 语义 |
| --- | --- | --- |
| `contextStatsPlan` → `plan` | 见 §5.2 的 camelCase JSON | 完整 `ContextStats` JSON（base + 派生）。非法 JSON、非对象根、字段类型错误 → `None`；缺省字段按 0/false，`autoCompactThresholdPercent` 默认 100，基准 warning/danger 默认 0.6/0.9 |
| `contextStatsDerive` → `derive` | base 字段：`usedTokens`、`windowTokens`、`usagePromptTokens`、`usageCacheHitTokens`、`breakdown`、`memoryReserveTokens`、`autoCompactReserveTokens`，可选 `baseWarningRatio`/`baseDangerRatio` | 派生字段：`ratio`、`percent`、`autoCompactThresholdTokens`、`autoCompactRemainingTokens`、`warningRatio`、`dangerRatio`、`freeTokens`、`segments`、`usageCacheHitRatio`、`groups`。与 `plan` 共用同一内部函数；`breakdown` 中非已用/非正项按旧 getter 语义忽略；未知 kind → `None` |
| `contextSystemPresetPlan` → `system_preset_plan` | `presets:[{id,content}]`、`enabledPresetIds`、`systemPrompt`、`banEnglishThinking`、`banEnglishPrompt` | `presetContents`、`presetPromptText`、`composedSystemPrompt`。`banEnglishThinking=true` 时 `banEnglishPrompt` 必须非空，否则 `None`（禁英文提示词文本仍由宿主拥有，见 §7） |
| `tokenEstimateFromWeight` → `from_weight` | `weight: i64`（twelfths） | 取整后的 token 数（非零至少 1） |

Rust 本次新增职责：`usedTokens` 对账、`breakdown` 组成/顺序/零值过滤、系统与预设拆分及扣减、权重取整、`+8`/消息、本地合计与压缩节省折算、自动压缩预留/阈值/余量、warning/danger、`freeTokens`、`segments`、`groups` 排序、`usageCacheHitRatio`。

### 5.2 `contextStatsPlan` 输入（全部由 Kotlin 收集）

| 字段 | 含义 |
| --- | --- |
| `windowTokens` | 模型上下文窗口 |
| `autoCompactThresholdPercent` | 持久化档位（25/50/100 哨兵/自定义）；缺省 100 |
| `autoCompactReserveTokens` | 可选显式预留覆盖；缺省用窗口 + 档位经共享阈值公式推导 |
| `memoryReserveTokens` | 记忆预留（当前恒 0） |
| `systemPromptWeight` | 完整系统文本（composed + headContext + modelSwitch）的原始权重（twelfths） |
| `presetWeight` | 启用预设文本（`presetPromptText`）的原始权重 |
| `summaryWeight` | 回顾提示语 + 摘要的原始权重；无压缩为 0 |
| `messageWeight` / `outgoingMessageCount` | 回传消息权重和 / 条数（Rust 加 `条数 × 8`） |
| `runtimeWeight` | 非空时间/元数据注记权重和 |
| `memoryWeight` | 实际注入记忆 + `"\n\n"` 的原始权重；未注入为 0 |
| `attachmentTokens` / `toolDeclarationTokens` / `toolHistoryTokens` | 既有 Rust 估算器（`attachment_token_summary` / `estimateToolContext` / `outgoingToolHistoryTokens` + live）给出的 token 数 |
| `totalContentWeight` / `localAttachmentTokens` | 全部非流式消息权重和 / 本地保留附件估算 |
| `compactedCoveredWeight` / `compactedCoveredAttachmentTokens` | 摘要覆盖消息的权重和 / 附件估算；无边界时省略或 `null` → 节省为 0 |
| `messageCount` / `avgTtftMs` / `avgTps` / `totalThinkingSeconds` / `hasCompaction` | 透传的本地元数据与聚合 |
| `usageReplies` / `usagePromptTokens` / `usageCompletionTokens` / `usageCacheHitTokens` | 服务端 usage 聚合（Kotlin 收集） |
| `unknownAttachmentCount` | 无法折算的远程二进制附件数 |
| `baseWarningRatio` / `baseDangerRatio` | 基准预警/危险比例（Kotlin 常量 0.6 / 0.9） |

输出为扁平 camelCase `ContextStats` JSON：17 个 base 字段（`usedTokens`、`windowTokens`、`messageCount`、`totalTokens`、`compactedTokenSaving`、`avgTtftMs`、`avgTps`、`totalThinkingSeconds`、`hasCompaction`、`usageReplies`、`usagePromptTokens`、`usageCompletionTokens`、`usageCacheHitTokens`、`breakdown`、`memoryReserveTokens`、`autoCompactReserveTokens`、`unknownAttachmentCount`）加 10 个派生字段（`ratio`、`percent`、`autoCompactThresholdTokens`、`autoCompactRemainingTokens`、`warningRatio`、`dangerRatio`、`freeTokens`、`segments`、`usageCacheHitRatio`、`groups`）。`breakdown` 项为 `{kind,tokens}`；`segments` 项为 `{kind,tokens,used}`；`groups` 为 `{config:[{kind,tokens}],session:[{kind,tokens}]}`。

### 5.3 Kotlin 负责（只收集输入 / 薄适配，无规则 fallback）

```
ChatViewModel (messages/settings/presets/compaction/route/usage/contextUsageTracker)
   └─ computeContextStatsImpl  (ChatViewModelPartsContextStats.kt, 防抖 250ms + Dispatchers.Default)
        ├─ systemPresetPlan(settings, presets) → Rust contextSystemPresetPlan
        │    presetContents / presetPromptText / composedSystemPrompt
        ├─ orderedOutgoingMessages / weights 缓存 (message.content only；原始 twelfths)
        ├─ attachmentTokenSummary / outgoingToolHistoryTokens / estimateToolContext（既有 Rust FFI）
        ├─ 原始权重和（system full+head+switch / preset / summary / message / runtime / memory）
        ├─ totalContentWeight / localAttachmentTokens / 压缩覆盖权重与附件
        ├─ usage 与 avg/thinking 聚合、headContext/modelSwitch/时间注记文案（本地化输入）
        └─ contextStatsPlan(输入 JSON) → 完整 ContextStats JSON → contextStatsFromPlanJson
   └─ ContextStats（base 字段 + 缓存的 statsDerived；getter 只读字段，无 FFI/无重算）
   └─ ChatContextStatsStateController.set → Rust chat_context_stats_dispatch（快照只存 base）
        └─ stats：contextStatsFromDto 映射 + contextStatsDerive 对每个快照重算一次并缓存
   └─ ContextPanelContent / ContextBreakdownDetails (InputPanelsParts2.kt / ContextOverview.kt)
        └─ usedForGroup → statsDerived.groups（Rust 已排序）
```

相关文件：
- `crates/chat-runtime/src/p13_content/context_stats.rs`：`from_weight`、`system_preset_plan`、`plan`、`derive` 与单测（`mod.rs` 注册）。
- `crates/chat-core-ffi/src/p13_content.rs`：4 个新导出：`contextStatsPlan`、`contextStatsDerive`、`contextSystemPresetPlan`、`tokenEstimateFromWeight`；生成物在 `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt`、`bindings/swift/ChatCoreFFI.swift` + `ChatCoreFFIFFI.h`。
- `app/src/main/java/com/simplechat/app/ui/chat/ContextUsage.kt`：枚举/分组/`ContextSegment`、`SystemPresetPlan` 适配、`contextStatsFromPlanJson`、`contextStatsFromDto`、`contextStatsDerivedFromBase`、工具历史/本地附件输入收集。
- `app/src/main/java/com/simplechat/app/ui/chat/ChatModels.kt`：`ConversationSettings.enabledPresetContents` / `composedSystemPrompt` 委托 Rust；`ContextStats`（base + `statsDerived`，getter 只读缓存字段；`usageCost` 仍在 Kotlin）。
- `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsContextStats.kt`：只收集输入、调用 `contextStatsPlan`；防抖/后台线程/自动压缩触发编排不变。
- `app/src/main/java/com/simplechat/app/ui/chat/ChatContextStatsStateController.kt`：快照仍只存 base 字段；`stats` 缓存模型，restore/dispatch 时 `context_stats_derive` 一次。
- `app/src/main/java/com/simplechat/app/ui/chat/ContextUsageUi.kt`：颜色、文案与 `usedForGroup` 查表（不再自行排序）。
- `app/src/main/java/com/simplechat/app/data/TokenEstimate.kt`：`fromWeight` 改调 `tokenEstimateFromWeight`；`weight` 仍走 `tokenWeight`。
- `app/src/test/java/com/simplechat/app/ui/chat/ContextUsageTest.kt`：16 项 FFI 契约测试。
- 新增文案：`app/src/main/res/values/strings_context_stats.xml`、`values-en/strings_context_stats.xml`；`context_segment_system_prompt` 改为「系统 / System」（本轮未改）。

## 6. 测试

- **Rust 单测**（`crates/chat-runtime/src/p13_content/context_stats.rs`，21 项）：`from_weight` 取整/0/下限；`system_preset_plan` 顺序/裁剪/空/ban 文本缺失/非法根；breakdown 顺序与零值过滤、system+runtime 折叠、preset 扣减不欠账；`+8`/消息与消息权重；`totalTokens` / `compactedTokenSaving` 边界；预留/空闲不污染 used；memory reserve 顺序与阈值；余量/空闲 0 边界；档位→预留/阈值（25/50/100/1M/16k/0/显式覆盖）；预警/危险下探与窗口 0 兜底；百分比截断；usage 透传与 cache-hit null/钳制；分组降序与同值展示顺序、预留不进组；`derive` 与 `plan` 派生字段逐项一致、过滤非 used/非正 breakdown、基准比例参数；零输入边界；非法请求稳定返回 `None`。
  - `cargo test --offline -p chat-runtime context_stats` → **24 passed**（21 条 context_stats + 3 条 `p13_states::chat_context_stats_state` 名称命中）。
  - `cargo test --offline -p chat-runtime --lib` → **384 passed, 0 failed**。
  - `cargo test --offline -p chat-core-ffi --lib` → **62 passed, 0 failed**（含 `context_stats_plan_derive_and_preset_split_wire_json_and_null_semantics`）。
  - `python scripts/check_core_boundaries.py` → `CORE_BOUNDARY_CHECKS_PASSED`（新模块只用 serde/std，无 IO/时钟）。
- **JVM 契约/回归**：
  - `ContextUsageTest` → **16 tests, 0 failures**（原 12 项语义全部保留并改为经真实 UniFFI 导出验证：used 顺序/跳过零类、runtime 折叠/记忆独立、8 类拆分与总数、预设拆分与请求共用规则、分组降序/预留隔离、预留/空闲不影响百分比、余量钳制、档位预留、预警/危险提前、工具历史只计回传、压缩候选边界、本地附件合计；新增：plan 派生与 `derive`/快照 DTO 一致、cache-hit null/钳制、controller 恢复后缓存派生模型、FFI 非法输入/取整）。
  - 相关套件同轮全绿：`BanEnglishThinkingTest` 3（composedSystemPrompt 走 Rust 后逐字一致）、`TokenEstimateTest` 7、`RequestOverheadEstimateTest` 4、`CompactionCostTest` 6、`ContextCompactionTest` 27、`RequestContentTest` 21、`ConversationDuplicatePlannerTest` 19；合计 **103 tests, 0 failures**。追加回归：`StreamingRequestTest` 5、`CompactionResponseTest` 6、`CrossChatMemoryTest` 13、`MessageEditingTest` 21、`RequestOrderingTest` 18、`RequestUsageTest` 5（**68 tests, 0 failures**）。
  - `.\gradlew.bat :android-app:compileDebugKotlin` → **BUILD SUCCESSFUL**。
  - `.\gradlew.bat :android-app:compileDebugAndroidTestKotlin` → **BUILD SUCCESSFUL**（设备回归构造 `ContextStats(0,0,0,0,0,null,null,null,false)` 的既有调用兼容；本轮未操作设备/模拟器，设备端未实跑）。
  - 全量 JVM 套件：`.\gradlew.bat :android-app:testDebugUnitTest` → **BUILD SUCCESSFUL**；225 个 suite / **2507 tests, 0 failures, 0 errors**（13 skipped 为既有跳过项）。
- **绑定**：`bash scripts/gen-bindings.sh` 重新生成；`bash scripts/gen-bindings.sh --check` → **`BINDINGS_UP_TO_DATE`**。相对生成前快照为纯增量（kotlin +114 / swift +86 / header +44，0 行删除），仅含 4 个新导出；`conversationDuplicatePlan` / Chatbox V3 等并行导出保持完整。
- **Rust 状态机**：`p13_states::chat_context_stats_state` 未改（快照 wire/旧 `TOOL_CALLS` 兼容不变），原有 2 项测试随 `-p chat-runtime context_stats` 命中通过。

## 7. 剩余边界与已知限制

**本轮明确未迁（仍留 Kotlin，且不属于本次“统计口径”迁移的假装已完成项）**：

1. **输入收集**：消息扫描/`MessageWeight` 缓存、`orderedOutgoingMessages`、`headContext` 的图像意图判断、`modelSwitchedFrom`、时间注记/地点/语言文案（`TimeContext`/`latestReminder`/`prompt_recap_intro` 等本地化资源）、usage 与 avg/thinking 聚合、`estimateToolContext` 入参整理均仍在 Kotlin；附件/工具/系统提示的 token 估算本身已由既有 Rust 模块计算。`contextStatsPlan` 接收的是这些收集结果（权重/计数/已有 token 数）。
2. **文本 token 估算**：消息正文、系统/预设/运行时/记忆文本的 `weight` 仍由 Kotlin 调 `tokenWeight` FFI 得到，再把权重交给 Rust 汇总取整；若未来要把整段 messages/settings 输入搬进 Rust，可在此 plan 之上扩展，当前未做。
3. **自动压缩触发编排**：`autoCompactBeforeStreamImpl` 里的 `autoCompactArmed`/`compacting`/`switching`/会话代数/Key 检查/`hasCompactableHistory` 组合仍在 Kotlin（`hasCompactableHistory` 本身依赖 Rust `compactionPlan` 与 `contextCompactRecentTokenBudget`；used/threshold 现在来自 Rust）。行为未改，也未把这段编排状态机迁走。
4. **压缩估算里的 `+8`**：`ChatViewModelPartsCompaction.kt:111` 的候选消息估算仍写 `+ 8`（属于压缩输出/预算规则，P2-9 范围），未与 `context_stats` 的 Rust 常量合并；口径相同但仍是两处字面量。
5. **禁英文提示词文本**：`BAN_ENGLISH_THINKING_PROMPT` 常量与本地化资源仍在 Kotlin；`system_preset_plan` 只负责拼装顺序，文本作为 `banEnglishPrompt` 由宿主传入（P0-5）。`system_preset_plan` 在 `banEnglishThinking=true` 而文本为空时返回 `None`，避免静默丢失禁令。
6. **费用**：`usageCost`（`Pricing.cost`）与 `TokenEstimate.format` 仍是 Kotlin（P2-6 / 平台格式化）。
7. **`memoryReserveTokens`**：Rust 支持并在 segments/threshold/free 中生效，但当前调用方恒传 0（尚无记忆预留机制）。
8. **`isUsed` 静态分类**：仅用于直接构造 `ContextSegment` 的场景（DTO 映射/设备回归）；Rust plan/derive 输出的 `used` 是权威值，二者由测试锁定一致。
9. **快照不存派生字段**：`chat_context_stats_state` 继续只持久化 base 字段（保持旧快照与 wire 兼容）；恢复/更新后通过 `contextStatsDerive` 重算一次并缓存在 controller。`ContextStats` 的 `statsDerived` 是 data class 一部分，同 base 字段必得同派生值；不要用 `copy()` 改 base 字段后再期望自动重算（当前无调用点）。
10. **未做真机/模拟器验收**：本轮只跑 Rust/JVM/编译与绑定；UI 像素与长会话滚动表现由 lead 统一验收。

其余历史限制：
- 不提供参考图的「随时间新增」柱状图：当前只保留最近一次服务端 usage + 累计；逐轮历史趋势需要额外持久化每轮 prompt/usage，暂未做。
- 分类是启发式 token 估算：工具声明/说明来自真实常量与 schema，但服务端实际 tokenizer 可能略有差异。
- 工具声明与调用历史现已分开；2026-12-31 后续历史投影改为只发最终正文（`docs/TOOLS-CONTEXT.md` §10.5），跨轮 `outgoingToolHistoryTokens` 恒为 0，当前轮临时工具循环单独计量。
- 预设按预设列表顺序拼接（与请求一致），不按用户勾选顺序重排。
- `messages` 的估算只含正文与固定开销，不含思考；本地「总内容」与「上下文已用」不是同一个概念（前者含被压缩/被排除的消息）。
- 若将来在 OpenAI 兼容 + tools + thinking 下补齐 `reasoning_content` 回放，应按实际回传的思考 token 单列统计并更新本文件；当前不计。
