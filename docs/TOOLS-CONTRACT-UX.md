# 工具契约 UX：G8 记忆门控一致性 + G12 损坏快照修复

> 2026-12-31（task-22，Kotlin-only；不改 Rust / FFI / 绑定、不改 `docs/TOOLS-CONTEXT.md` 等共享文档）。
> 对应审计 `docs/TOOLS-CONTEXT.md` §4.2 的 **G8**（跨对话记忆三重门控与 UI 不一致）与 **G12**（legacy / 损坏快照没有修复出口）。
> 现行工具语义以 `docs/LIVE-CONTROLS.md` 为准：**联网 live；图片 / 跨对话记忆仍按会话快照冻结**，本轮不改。

## 1. 一句话

- **G8**：跨对话记忆的准入与界面收敛为一组纯函数（`ui/chat/ToolContractUx.kt`）。对话设置里的“记忆对话”开关**显示值恒等于真实准入**（契约允许 ∧ 全局开 ∧ 会话开）；只有拨动它真能改变准入时才可操作，否则置灰并给一行短原因。请求侧（现取、预取、发送时复用预取）全部走同一判定。
- **G12**：损坏 / 不认识的快照仍 fail-closed，但不再“只写诊断日志”：工具/思考面板与对话设置记忆行显示状态，并提供 **“重建工具契约”** 动作——用当前模型/设置调用现有 Rust `agent_session_plan`（`AgentSessionSnapshot.freeze`）生成新快照、先落库再装入内存。legacy 明确为“无契约、不冻结、按允许处理、不显示损坏 / 不提供重建”。

## 2. 唯一真相：`ToolContractUx.kt`

| 纯函数 / 类型 | 作用 |
|---|---|
| `MemoryContract { LEGACY, ALLOWED, DENIED, INVALID }` + `memoryContractOf(snapshot, invalid)` | 从 `ChatViewModel.agentSession` 与 `agentSessionInvalid` 推导契约的记忆视角；`invalid` 优先于快照内容 |
| `MemoryContract.allowsMemory()` | 只有 `LEGACY` 与 `ALLOWED` 允许记忆（legacy 无契约 = 不冻结） |
| `crossChatMemoryAllowed(globalEnabled, conversationEnabled, contract, limit)` | 真实准入 = `contract.allowsMemory() ∧ globalEnabled ∧ conversationEnabled ∧ limit > 0`；界面 `checked`、请求现取、预取、发送时复用预取共用 |
| `conversationMemoryUiState(globalEnabled, conversationEnabled, contract, switching)` | 对话设置“记忆对话”一行的 `visible / checked / toggleEnabled / reason` |
| `memoryInjectionPlan(allowed, hasPrefetched)` | 一次请求尝试取记忆文本的来源：`SKIP / USE_PREFETCHED / RETRIEVE` |
| `toolContractRepairUiState(invalid, switching, rebuilding)` | 损坏契约的修复入口：`visible / rebuildEnabled` |
| `shouldInstallRebuiltContract(saved, targetConversationId, currentConversationId)` | 写库完成后的安装判定：失败不装（保持 fail-closed）；成功但已切走不装（不覆盖新会话内存）；仍停在目标会话才 `set` |

请求侧调用点（不再各自抄条件）：

- `ChatViewModelPartsStreamAttempt.kt`（`streamAttempt` 计算 `memoryText`）：先用当前门控算 `memoryAllowed`，再经 `memoryInjectionPlan` 决定 `SKIP / 复用预取 / 现取`。
- `ChatViewModelPartsAttachments.kt`（`crossChatMemoryForImpl`）：实际检索入口的同一道门（防御；并给 `MEM` 诊断日志补充 `global / conversation / contract / limit`）。
- `ChatViewModelPartsMessages.kt`（`scheduleMemoryPrefetchImpl`）：预取前同样检查门控，避免做注定不用的检索。
- `ChatViewModel.kt`（`conversationMemoryUi` / `setConversationMemoryEnabled`）：界面与写入守卫读同一状态；`toggleEnabled == false` 时 setter 直接忽略，不写入不会生效的偏好。

### 2.1 契约四态

| 状态 | 来源 | 记忆按契约是否允许 | 说明 |
|---|---|---|---|
| `LEGACY` | `snapshot == null && !invalid`（空 / 空白列） | 允许 | 旧会话 / 外部导入（`agentSession=null`）：没有冻结契约；图片与记忆按允许处理，联网 live。**不是损坏** |
| `ALLOWED` | 合法快照含 `cross_chat_memory` | 允许 | 还需要全局开关与会话开关同时打开才真正检索 |
| `DENIED` | 合法快照不含 `cross_chat_memory` | 不允许 | 创建（或重建）时全局记忆是关的；本对话永久冻结为否，需新开对话 |
| `INVALID` | 非空但解析失败 / `schemaVersion` 不认识 | 不允许 | fail-closed（控制器装空工具快照 + `invalid=true` + `reason`）；提供重建出口 |

> 加载目标会话期间 `openConversationImpl` 先 `failClosed`（`invalid=false`、空工具快照）：它落到 `DENIED`，但界面在 `switching=true` 时统一显示“关 / 置灰 / 无原因”，不把临时加载态或上一会话状态当成结论。

### 2.2 “记忆对话”开关的真值表

`checked` = 真实准入；`toggleEnabled` = 拨动它能否改变真实准入；`reason` = 置灰时的一行短原因（可用 / 加载中为 null）。快捷记忆：

| 契约 | 全局 | 会话 | checked | toggleEnabled | reason |
|---|---|---|---|---|---|
| 任意 | 任意 | 任意 | `false`（`switching=true` 时） | `false` | `null`（加载中不展示结论） |
| `LEGACY` / `ALLOWED` | 开 | 开 | `true` | `true` | — |
| `LEGACY` / `ALLOWED` | 开 | 关 | `false` | `true`（可在此打开） | — |
| `LEGACY` / `ALLOWED` | 关 | 开或关 | `false` | `false` | `GLOBAL_OFF`：“跨对话记忆已在设置中关闭” |
| `DENIED` | 开或关 | 开或关 | `false` | `false` | `CONTRACT_DENIED`：“本对话未启用跨对话记忆，需新开对话启用” |
| `INVALID` | 开或关 | 开或关 | `false` | `false` | `CONTRACT_INVALID`：“工具契约异常” + 重建按钮 |

要点：

- **全局关闭与会话关闭的显示一致**：两者都显示“关”（`checked=false`）。差别只在可操作性，且与真实准入一致——全局关闭时在本面板拨动会话开关改不了准入，所以置灰并提示去设置开；会话关闭时拨动就会生效，所以可操作。
- **不再有“可拨但无效”的假开关**：快照冻结为否 / 损坏时旧实现仍显示可拨的会话开关；现在置灰 + 一行原因。UI 改动前只在全局开时显示整段记忆设置（全局关 = 整段消失）；现在始终显示这一行，任何“关”都有明确归属与原因。
- **legacy 与“允许记忆”的合法快照行为完全相同**（同一 `checked / toggleEnabled / reason`，同一准入），且不显示损坏状态或重建按钮。
- **只有写库 + 请求都同意“开”时才显示开**：`checked` 由门控直接算出，不读会话偏好字段充当显示值（避免全局关 / 契约关时偏好字段为开却显示开）。

### 2.3 修复的一处预取绕过（G8 邻域）

旧代码在发送时对“已预取的记忆”只检查 `route.crossChatMemory ∧ 快照允许`，没有重新检查当前会话开关 / `limit`：停手预取后、发送前把会话开关关掉，旧预取仍会被拼进请求。现在发送时先算 `memoryAllowed`（四要素齐全），再由 `memoryInjectionPlan` 决定是否采用预取；预取命中但门控不通过 → `SKIP`。本轮内多次请求尝试仍复用第一次算出的 `memorySnapshot`（请求稳定，同旧语义）。

### 2.4 与上下文统计的关系

`ContextStats` 只统计**实际注入**的记忆（`ContextUsageTracker.recordInjectedMemory` 仅在文本非空时记录；门控不通过时传入空串，记录为空）。因此统计不需要第二套门控：界面显示“开” ⇔ 请求会注入 ⇔ 真正注入时才计入上下文；显示“关”时不会出现凭空的记忆 token。`ContextStats` 代码本轮未改。

## 3. G12：损坏契约的状态与“重建工具契约”

### 3.1 状态与出口

- 持久化列为非空但解析失败 / schema 不支持：`chat_agent_session_state` 产出 fail-closed 空工具快照 + `invalid=true` + `reason`；图片自动工具与记忆被拒，**联网仍 live、显式生图入口不受影响**（沿用 G11 现有边界）。
- **工具/思考面板**（`ChatThinkingPanelPage` → `ThinkingPanelContent`）顶部，仅当 `agentContractRepair.visible`（= `agentSessionInvalid && !switching`）时出现：
  - 小节标题“工具契约”；
  - 状态一行：“工具契约已损坏，生图与记忆不可用”；
  - 按钮“重建工具契约”（与 `rebuildEnabled` 同源；重建写库期间 / 切换会话期间置灰）。
- **对话设置面板 → 记忆行**：快照损坏时同样显示“关 + 工具契约异常 + 重建工具契约按钮”（同一个 VM 动作与同一个 repair 状态），保证用户在哪里发现异常，哪里就有出口。
- legacy、`ALLOWED`、`DENIED` 快照都**不显示**该状态与按钮：legacy 没有损坏；合法冻结为否是用户的创建时状态，不是错误（不允许通过“重建”悄悄把已冻结的记忆打开）。

### 3.2 重建语义（不新增第二套冻结规则）

动作：`ChatViewModel.rebuildAgentSession()` → `rebuildAgentSessionImpl()`（`ChatViewModelPartsConversation.kt`）：

1. 同步用 `buildAgentSessionSnapshotImpl()` 生成快照——与新建会话**同一个入口**：读当前 `stored.providerId / baseUrl / crossChatMemory / imageGenApi`、当前 `settings.model.id`、当前协议 `apiStyle.name`、当前手动联网开关，调用 Rust `agent_session_plan`（`AgentSessionSnapshot.freeze`）。图片 / 记忆按**此刻**设置冻结；`web_search` 位照旧只作历史记录、不参与门控；联网 live 语义不变。
2. `AgentSessionSnapshot.encode(snapshot)` 得到规范串（Rust `agent_session_encode`）。
3. 先落库：`repository.setConversationAgentSession(id, encoded)` → 新增的 `ConversationDao.setAgentSession`（`UPDATE conversations SET agentSession = :agentSession WHERE id = :id`，返回命中行数）。只改这一列，**不动**标题、消息、压缩、会话记忆开关、挂载预设。
4. 写库成功且当前仍是该会话 → `chatAgentSession.set(snapshot)`：Rust 状态机把 `set` 视为合法快照，`invalid=false`、`reason=null`，界面修复入口消失、记忆行按新契约恢复。
5. 写库失败（会话已删除 / IO 异常）：保持 fail-closed，记 `AGENT session_rebuild_failed` 诊断，不把快照只装进内存（避免“界面显示修好、重开又坏”）。若写库期间用户切到别的会话：旧会话在库里仍被修好，但不覆盖新会话的内存状态。
   这两条安装条件由纯函数 `shouldInstallRebuiltContract` 决定（见 `ToolContractUx.kt` 与单测）。
6. 防重入：`rebuildingAgentSession` 标记在写库期间为 true，按钮置灰；`switching` 期间也不接受重建。重建不弹确认框、不加额外成功提示（状态消失/开关恢复即反馈），符合“少说话”。

重建后的行为示例（当前全局记忆开、生图 API 关、官方 DeepSeek Anthropic、手动联网关）：`enabledToolIds = ["cross_chat_memory"]`；会话记忆开关若原本开着，记忆行立即变为“开且可操作”；若原本关着，则显示“关但可操作”（不能因为重建就把会话偏好改掉）。当前全局记忆关时重建：快照冻结为不含记忆（`DENIED`），记忆行显示“关 + 需新开对话启用”。

### 3.3 legacy 明确语义

| 方面 | legacy（列为空 / 空白） |
|---|---|
| 是否损坏 | 否（`invalid=false`、无 reason；控制器 `snapshot=null`） |
| 记忆 | 视为允许：真实准入 = 全局 ∧ 会话开关；记忆行与“允许记忆”的合法快照完全一致、可正常拨动 |
| 图片自动工具 | 视为允许（沿用 `agentSession?.allows(...) ?: true`） |
| 联网 | live（与所有会话一致） |
| UI | 不显示“工具契约”状态、不显示“重建工具契约”；记忆行不显示任何异常原因 |
| 迁移 | 本轮**不自动迁移 / 不自动冻结** legacy；不把“无契约”当成需要修复的损坏。若未来产品决定固化旧会话，可复用同一 `rebuildAgentSessionImpl` 动作，但需单独决策（会把当前图片/记忆状态冻结下来） |

## 4. 改动文件

**新增**

- `app/src/main/java/com/simplechat/app/ui/chat/ToolContractUx.kt`（纯状态：G8 门控 / UI / 注入计划 / G12 repair 状态）
- `app/src/test/java/com/simplechat/app/ui/chat/ToolContractUxTest.kt`（纯 JVM 状态矩阵）
- `app/src/test/java/com/simplechat/app/ui/chat/ToolContractRebuildTest.kt`（控制器 + `freeze/encode/parse` 的 JVM/FFI 契约）
- `docs/TOOLS-CONTRACT-UX.md`（本文）

**修改（Kotlin / 资源）**

- `ui/chat/ChatViewModel.kt`：`conversationMemoryUi`、`agentContractRepair`、`rebuildingAgentSession`、`rebuildAgentSession()`；`setConversationMemoryEnabled` 加 `toggleEnabled` 守卫；移除旧 `showConversationMemorySetting`。
- `ui/chat/ChatViewModelPartsConversation.kt`：`rebuildAgentSessionImpl()`；更新损坏快照注释。
- `ui/chat/ChatViewModelPartsStreamAttempt.kt`：`memoryText` 改走统一门控 + `memoryInjectionPlan`；去掉不再用的 `AgentSessionSnapshot` 导入。
- `ui/chat/ChatViewModelPartsAttachments.kt`：`crossChatMemoryForImpl` 改走 `crossChatMemoryAllowed`；`MEM` 日志补充门控信息。
- `ui/chat/ChatViewModelPartsMessages.kt`：`scheduleMemoryPrefetchImpl` 预取前走同一门控。
- `ui/chat/ChatScreen.kt`（仅 `InputPanelState.SETTINGS` 接线，约 2103–2136 行）：记忆行传 `checked / toggleEnabled / reason / repair`；不改底部渐隐等其他区域。
- `ui/chat/ChatScreenParts3.kt`：`ChatThinkingPanelPage` 传 `contractInvalid / contractRebuildEnabled / onRebuildContract`。
- `ui/chat/InputPanelsParts4.kt`：`ConversationSettingsPanelContent` 新增 `memoryUnavailableReason / memoryRepairEnabled / onRebuildContract`；记忆行显示有效态 + 一行原因 + 损坏时重建按钮。
- `ui/chat/InputPanelsParts1.kt`：`ThinkingPanelContent` 新增 `contractInvalid / contractRebuildEnabled / onRebuildContract`，顶部损坏状态块。
- `db/ChatDao.kt`：`ConversationDao.setAgentSession(id, agentSession): Int`。
- `data/ChatRepository.kt` + `data/ChatRepositoryParts/ChatRepositoryConversations.kt`：`setConversationAgentSession` 门面与实现。
- `res/values/strings.xml` + `res/values-en/strings.xml`：新增 6 个键（同序追加在文件末尾）。

**字符串（中 / 英，一一对应）**

| key | 中文 | English |
|---|---|---|
| `memory_unavailable_global_off` | 跨对话记忆已在设置中关闭 | Cross-chat memory is off in Settings |
| `memory_unavailable_contract_denied` | 本对话未启用跨对话记忆，需新开对话启用 | Cross-chat memory is off for this chat; start a new chat to use it |
| `tool_contract_invalid_short` | 工具契约异常 | Tool contract broken |
| `tool_contract_section` | 工具契约 | Tool contract |
| `tool_contract_invalid` | 工具契约已损坏，生图与记忆不可用 | Tool contract is broken; image generation and memory are unavailable |
| `tool_contract_rebuild` | 重建工具契约 | Rebuild tool contract |

**未改 / 边界**

- 未改 Rust、FFI、绑定、`net/*`、`RequestOverheadEstimate.kt`、`AnthropicRequestBuilder.kt`、`SearchConsistency.kt`、`RequestOrdering.kt`、`ContextCompaction.kt`、`ChatViewModelPartsStreamFinalize.kt`、`ContextUsage*.kt`、`ChatModels.kt`、`docs/TOOLS-CONTEXT.md` / `SHARED-RULES.md` / `ARCHITECTURE.md`，也未碰其他并行任务文件。
- `AgentSession.kt` 的编解码 / 冻结 / 解析契约未改，`AgentSessionTest`、`ChatPresentationTest` 等既有测试无需改动（仍应全部通过）。
- 未改 `androidTest`（设备测试由 lead 统一验收）。

## 5. 测试清单

### 5.1 `ToolContractUxTest`（纯 JVM，不依赖 native）

- `contractClassificationCoversLegacyValidAndCorrupt`：legacy / allowed / denied / invalid；`invalid` 优先；加载期 fail-closed 快照是 `DENIED` 而非 legacy / invalid。
- `legacyMemoryBehaviourIsIdenticalToAnAllowingContract`：legacy 与 allowed 在全局 × 会话 × `switching` 全组合下 UI 完全一致；legacy 不显示修复入口。
- `globalOffAndConversationOffBothShowOffButOnlyConversationOffIsOperable`：两者都 `checked=false`；全局关置灰 + `GLOBAL_OFF`，会话关可操作无原因；全开为开。
- `frozenOffContractBlocksMemoryInEveryGlobalAndConversationCombination`：`DENIED` 四组合全部 `checked=false / toggle=false / CONTRACT_DENIED`。
- `corruptContractFailsClosedWithRebuildReasonInEveryCombination`：`INVALID` 四组合全部 `checked=false / toggle=false / CONTRACT_INVALID`。
- `switchingDisablesTheRowWithoutShowingAClosedStateConclusion`：四种契约 × 全局 × 会话，加载中均 `checked=false / toggle=false / reason=null`。
- `checkedAlwaysEqualsRealAdmissionAndReasonsCoverEveryDisabledCase`：全组合不变式（`checked` = 真实准入；`toggleEnabled` 蕴含契约允许 ∧ 全局开 ∧ 非加载；有原因 ⇔ 不可操作且非加载）。
- `crossChatMemoryAllowedRequiresEveryGateAndPositiveLimit`：四重条件与 `limit` 边界。
- `prefetchedMemoryIsReGatedAtSendTime` / `globalOffOrFrozenOffContractAlsoRejectsAStalePrefetch`：预取命中但门控失败 → `SKIP`；只有全部门控通过才 `USE_PREFETCHED`。
- `repairUiShowsOnlyForCorruptContractAndDisablesWhileBusyOrSwitching`：修复入口仅损坏时可见；重建中/切换中不可点；legacy 不显示。
- `rebuiltContractIsInstalledOnlyAfterPersistenceAndOnlyForTheCurrentConversation`：写库失败不装；写库成功但已切走不装；仍停在目标会话才装。

### 5.2 `ToolContractRebuildTest`（JVM + 宿主 native 库，复用现有 FFI）

- `freshControllerIsLegacyNotCorrupt`：初始控制器是 legacy，不是损坏。
- `legacyLoadKeepsNoContractAndNoRepairEntry`：空 / 空白列 load 后 `snapshot=null / invalid=false`；记忆按全局 ∧ 会话（此处开）；无修复入口。
- `validFrozenOffSnapshotIsDeniedButNotCorrupt`：合法冻结为否 → `DENIED`，开关置灰 + `CONTRACT_DENIED`，无修复入口。
- `corruptSnapshotFailsClosedAndRebuildAdoptsCurrentSettings`：损坏快照 → 空工具 + invalid + `CONTRACT_INVALID` + 修复入口；重建（`freeze` 当前设置）→ `encode` → `parse` 回合法 → `set` 清 invalid/reason → 记忆行恢复真实准入、修复入口消失；会话开关仍关时“允许但未生效、可打开”。
- `rebuiltContractFreezesWhateverTheCurrentSettingsSay`：同一入口按当前设置得到不同工具集（记忆/图片冻结；联网位仅记录创建状态）。

### 5.3 验证状态

> 按 lead 协调要求，本轮**未运行 Gradle / 绑定生成 / 设备**（等待 P0-6 完成通知后由 lead 编译并反馈）。以上为待执行清单；编译/运行结果由 lead 验证后回填。
> lead 已确认本口径与额外文件范围（`ChatScreen.kt` 仅 `SETTINGS` 分支、`ChatDao.kt` / `ChatRepository*.kt`、`ChatViewModelPartsMessages.kt`、`ToolContractUx.kt` 及对应测试）；由 lead 统一生成绑定并编译，错误回传本任务修复。

- 待执行（lead 编译后）：
  - `:android-app:compileDebugKotlin`
  - `:android-app:testDebugUnitTest --tests "com.simplechat.app.ui.chat.ToolContractUxTest" --tests "com.simplechat.app.ui.chat.ToolContractRebuildTest"`
  - 相关回归：`AgentSessionTest`、`AgentSessionPlanTest`、`CrossChatMemoryTest`、`TurnToolPolicyTest`、`ChatNoticesControllerTest` 等
- 静态自查已完成：新字符串两份顺序一致且 XML 可解析；无残留 `showConversationMemorySetting` 引用；`ConversationSettingsPanelContent` 公开签名只暴露公开枚举 `MemoryUnavailableReason`（其余新增纯状态类型为 `internal`，经 `internal` VM 属性暴露）；`ChatScreen` 仅改 `SETTINGS` 分支接线。
- 未验证 / 风险：
  - 设备上的实际点击路径（打开损坏会话 → 思考面板/对话设置 → 重建 → 重开仍是合法快照）未在设备执行；重建的 DB 持久化（`setAgentSession`）只经静态检查，未跑 Room 设备测试。
  - `ChatViewModel.rebuildAgentSessionImpl` 的并发边界（写库期间切走/删除会话）靠代码路径保证，未做设备级并发测试。
  - UI 视觉（记忆行在全局关时的常显、损坏状态块高度）未截图验收；面板已有滚动容器，理论不溢出。

## 6. 相关文档

- `docs/TOOLS-CONTEXT.md` §4.2 G8 / G12、§6.4、§10（本轮不改该文件；G8/G12 的现行实现以本文为准）
- `docs/LIVE-CONTROLS.md`（联网 live；图片 / 记忆仍冻结）
- `docs/CONTEXT-STATS.md`（记忆 token 仅统计实际注入）
- `docs/SHARED-RULES.md`（本轮不新增共享规则；纯状态属于平台 UI 状态机 + 请求准入复用，规则源仍为 Rust `agent_session_plan`）
