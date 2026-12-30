# 上下文占用统计：分类、口径与界面

> 更新：2026-12-31。适用范围：Android 输入面板「上下文信息」（`ContextPanelContent`）及其 Rust 校验状态。相关：[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md)（工具/思考回放协议）、[ARCHITECTURE.md](ARCHITECTURE.md)（总体边界）。

## 1. 为什么参考图里有「思考」，我们这里没有

参考图（DSH 的上下文占用面板）把「思考」列为独立类别，是因为 **DSH 的上下文装配在部分协议/场景下确实会把思考内容放进模型输入**：带签名的 thinking 块、工具循环内的推理、以及导入历史按无签名 thinking 发送（见 [TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §3、§4）。因此 DSH 把它计入「已用上下文」是对它自己请求内容的统计。

本 App **当前** 的请求构造只发送 `message.content`（`reasoning` 只用于本地展示与「累计思考时长」），所以按现有行为，思考不会进入下一轮输入，上下文统计也就**没有**「思考」桶。界面上也不再放解释句——统计只列实际计入的类别。

> 协议注意：OpenAI 兼容 + `tools` + thinking 时，官方要求历史轮次回传 `reasoning_content`，否则可能 400（本仓库 G4，见 TOOLS-CONTEXT §4.2/§6）。目前本 App 走官方端点默认是 Anthropic 兼容通道；若将来修复 G4 并在该组合下回传思考，统计需要新增「仅统计实际回传的思考」的口径，而不能无条件计入。

## 2. 分类与分组

`ContextSegmentKind`（Kotlin，`ContextUsage.kt`；Rust 镜像在 `chat_context_stats_state.rs`）：

| kind | 界面文案（中/英） | 计入什么 | 分组 |
| --- | --- | --- | --- |
| `SYSTEM_PROMPT` | 系统 / System | 自定义系统提示、内置默认系统提示、禁英文思考、生图/模型切换头注、时间/日期/元数据等逐轮动态上下文 | 配置与规则 |
| `PRESETS` | 预设 / Presets | 已启用预设的正文（按预设列表顺序，空内容跳过）。与真实请求共用 `ConversationSettings.enabledPresetContents` 拆分规则 | 配置与规则 |
| `TOOL_DECLARATIONS` | 工具声明 / Tool declarations | 每轮随请求发送的工具 schema、工具使用说明、运行时工具状态 | 配置与规则 |
| `COMPACTED_HISTORY` | 已压缩对话 / Compacted history | 压缩摘要（回顾提示语 + 摘要正文） | 会话内容 |
| `MESSAGES` | 消息 / Messages | 实际回传的用户/助手正文 + 每条消息固定开销 | 会话内容 |
| `ATTACHMENTS` | 附件 / Attachments | 回传消息中的图片/文档 token 估算 | 会话内容 |
| `TOOL_HISTORY` | 工具调用 / Tool calls | 会回传的工具块（官方 Flash 带签名 `read_link` 历史）+ 当前轮临时工具循环 | 会话内容 |
| `MEMORY` | 记忆 / Memory | 实际拼进最新 user 消息的跨对话记忆 | 会话内容 |
| `MEMORY_RESERVE` / `AUTO_COMPACT_RESERVE` / `FREE_SPACE` | 预留与可用 | 记忆预留、自动压缩预留、窗口剩余空间；**不计入已用** | — |

- 旧枚举 `TOOL_CALLS` 已拆为声明与调用历史两类；Rust 侧保留 `ToolCalls` 仅用于兼容旧快照恢复（`ToolDeclarations`/`ToolHistory` 为新增值）。
- 旧 `SYSTEM_PROMPT` 文案「系统提示词」已改为「系统」；预设不再并入系统，而是独立一类。
- `ContextSegmentGroup` 决定明细分组；`ContextStats.usedForGroup(group)` 按 token 降序返回（同值按固定展示顺序）。

## 3. 口径

1. **已用上下文 `usedTokens`** = 上表 8 个已用类别的 token 之和（本地估算，非计费）。
2. **占用率** = `usedTokens / windowTokens`；环形/百分比不再使用，摘要里显示 `<1%` 以避免「用了 1.2k / 1M 却显示 0%」的误导。
3. **分类百分比** = 该类 / `usedTokens`（与参考图一致：5.7k / 25k = 23%），不是窗口占比；**预留与可用**行显示窗口占比。
4. **系统 vs 预设**：`systemOnly = 完整系统文本权重 + 头注 + 模型切换提示 − 预设文本权重`（不小于 0）；`presetTokens = 启用预设内容按 "\n\n" 连接后的权重`。两者之和等于旧口径的系统类总量，不重不漏；总数有单测锁定。
5. **缓存命中**：摘要优先用服务端回报的**最近一次** `cacheHitRatio`；还没有本轮数据时退回累计（仅当累计命中 token > 0，避免不报缓存的网关显示假 0%）。累计口径 = 全部有 usage 回复的 `cache_hit / prompt`。「对话统计」里仍保留最近一次明细与累计用量。
6. **思考**：不计入；只保留「累计思考时长」这一时长统计，不折算 token。
7. **估算 vs 真实**：上下文分类是发送前本地估算（`TokenEstimate`）；「对话统计/本会话消耗/费用」来自服务端 usage，两者分开标注。
8. **预留**：自动压缩预留参与「可用空间」与预警阈值计算，但不进 `usedTokens`；进度条最右用不同灰度展示预留与空闲。

## 4. 界面（按最新反馈收敛）

- **摘要（始终显示，点击展开/收起明细）**：一行显示「上下文占用 + 百分比」与「缓存命中小计」，下一行 `used / window tokens（估算）`，再下是分段占用条；接近阈值时显示一条短预警，压缩有效时显示已省 token。**没有环形图**，也不再放「思考不回传」说明句——靠数字与分类本身表达。
- **明细（默认折叠；展开后）**：沿用原来一行行的紧凑列表（圆点 + 类别 + tokens + 占比），不使用卡片块或行内条形图。顺序为：
  1. 会话内容（已压缩对话/消息/附件/工具调用/记忆，按 token 降序）
  2. 配置与规则（系统/预设/工具声明，按 token 降序）
  3. 预留与可用（自动压缩预留、可用空间等，弱化颜色）
- **下方**：原「对话统计」（本地内容合计、消息条数、平均首字延迟/速度、累计思考时长、最近一次缓存明细、本会话累计用量与估算费用）与「压缩」区块全部保留。
- 展开控件保留无障碍名 `context_legend_expand` / `context_legend_collapse`，设备回归仍可定位；`stats_context_usage` 标题保留。
- 面板高度：上下文统计页上限约为 `max(360dp, min(520dp, 屏高 × 62%))`（360×720dp 模拟器约 446dp），其余面板保持 360dp；内容超出仍由页内滚动承担。

## 5. 数据流与代码位置

```
ChatViewModel (messages/settings/presets/usage/presets route)
   └─ computeContextStatsImpl  (ChatViewModelPartsContextStats.kt, 防抖 250ms + 后台线程)
        ├─ orderedOutgoingMessages / weights (message.content only)
        ├─ enabledPresetContents(presets)  (ChatModels.kt，与请求共用)
        ├─ estimateToolContext → toolDeclarationTokens
        ├─ toolHistoryTokens + liveToolHistoryTokens → returnedToolHistoryTokens
        └─ usedContextSegments(...)  (ContextUsage.kt)
   └─ ContextStats → ChatContextStatsStateController.set
        └─ Rust chat_context_stats_dispatch (校验/保存，chat_context_stats_state.rs)
   └─ ContextPanelContent / ContextBreakdownDetails (InputPanelsParts2.kt / ContextOverview.kt)
```

相关文件：
- `app/src/main/java/com/simplechat/app/ui/chat/ContextUsage.kt`：枚举、分组、`usedContextSegments`、工具历史/附件估算。
- `ChatModels.kt`：`ContextStats`（含 `usageCacheHitRatio`）、`enabledPresetContents` / `composedSystemPrompt`。
- `ChatViewModelPartsContextStats.kt`：统计计算与自动压缩判定共用入口。
- `ContextUsageUi.kt` / `ContextOverview.kt`：颜色、标签、分组明细。
- `InputPanelsParts2.kt`：摘要、分段条、对话统计、压缩入口。
- `crates/chat-runtime/src/p13_states/chat_context_stats_state.rs`：Rust 枚举校验（新增 Presets / ToolDeclarations / ToolHistory；保留旧 ToolCalls）。
- `app/src/test/java/com/simplechat/app/ui/chat/ContextUsageTest.kt`：口径单测。
- 新增文案：`app/src/main/res/values/strings_context_stats.xml`、`values-en/strings_context_stats.xml`；`context_segment_system_prompt` 改为「系统 / System」。

## 6. 测试

- JVM：`ContextUsageTest` 12 项（原 9 + 新增：预设从系统拆分、分组/总数/排序、分组与预留隔离等）；全量 JVM 套件见最终收尾记录。
- Rust：`cargo test --offline -p chat-runtime p13_states::chat_context_stats_state` 3 项（含新 kind 的 dispatch 与旧快照兼容）。
- 模拟器实测（自有 AVD，随机种子数据含 2 个预设、3 轮对话与长 reasoning、长期待与分母）：摘要 `<1%`（1.2k / 1M）、缓存命中 76.12%、明细 会话：消息 617（52%）；配置：预设 281（24%）、工具声明 209（18%）、系统 85（7.1%）；预留 32k（3.2%）、可用 967k（97%）；长 reasoning 未进入统计。截图见 `artifacts/ui-zh-stats*.png`、`artifacts/ui-check3-stats*.png`（本地、不推送）。

## 7. 已知限制

- 不提供参考图的「随时间新增」柱状图：当前只保留最近一次服务端 usage + 累计；逐轮历史趋势需要额外持久化每轮 prompt/usage，暂未做。
- 分类是启发式 token 估算：工具声明/说明来自真实常量与 schema，但服务端实际 tokenizer 可能略有差异。
- 工具声明与调用历史现已分开；历史只计入会回传的部分（见 `outgoingToolHistoryTokens`），不会把服务端搜索过程算进去。
- 预设按预设列表顺序拼接（与请求一致），不按用户勾选顺序重排。
- `messages` 的估算只含正文与固定开销，不含思考；本地「总内容」与「上下文已用」不是同一个概念（前者含被压缩/被排除的消息）。
- 若将来在 OpenAI 兼容 + tools + thinking 下补齐 `reasoning_content` 回放，应按实际回传的思考 token 单列统计并更新本文件；当前不计。
