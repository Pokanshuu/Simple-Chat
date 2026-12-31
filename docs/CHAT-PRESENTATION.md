# 聊天页纯派生：分享分组 / 多选删除 / 消息行（P1-4）

> 状态：三个纯派生 + 可用性规则已迁回 Rust（`p13_content::chat_presentation`），Kotlin 只保留 DTO / 请求 JSON 编码、FFI 薄适配、严格响应解码、契约校验与 `UiMessage` 映射。**已由 lead 集成**：绑定已重生成（5 个导出）、JVM `ChatPresentationTest` 66 项 + 全量通过；6 个 PENDING 文件已改判（`Parts1` RUST_WRAPPER，其余 UI_STATE/`MessageListEntry` KEEP_PLATFORM），基线 19→5。
>
> 相关：`docs/SHARED-RULES.md` §3 P1-4；`crates/chat-runtime/src/p13_content/chat_presentation.rs`；`crates/chat-core-ffi/src/chat_presentation.rs`；`app/src/main/java/com/simplechat/app/ui/chat/ChatPresentation*.kt`、`MessageShare.kt`、`MessageListEntry.kt`；测试 `ChatPresentationTest.kt`、`MessageDeletionTest.kt`、`MessageShareTest.kt`。

## 1. 结论与边界

这三段逻辑在 `376812c^` 曾是 Rust `chat_ui::chat_presentation`（40 个 Rust 单测 + JNI 无状态函数）；`376812c` 随 UI crate 退役搬回 Kotlin，形成 `ChatPresentationParts3.kt` 的 `chatShareGroupIndices` / `messageShareGroupsResponse` / `deletionMessageIdsResponse` / `messageListEntriesResponse` 与 `ChatPresentation.kt` 的 `CHAT_PRESENTATION_USER_ROLE`、`MessageShare.kt` 的 `legacyShareGroupAvailable`。本次把它们**原样迁回** Rust（历史实现与 40 个测试作为基线恢复，另加 JSON facade / 可用性 helper / 删除模式单消息组测试），Kotlin 收敛为薄适配。

| 层 | 负责 |
| --- | --- |
| Rust `p13_content::chat_presentation` | 唯一规则来源：`message_share_groups`、`deletion_message_ids`、`message_list_entries`、`single_message_groups`、`share_group_available`，以及 5 个 JSON facade（`*_response_json` / `share_group_available_from_json`）。纯函数，无 IO/时钟/随机/状态 |
| FFI `crates/chat-core-ffi/src/chat_presentation.rs` | 5 个无状态导出（见 §2）；`lib.rs` 仅加 `pub mod chat_presentation;` |
| Kotlin `ChatPresentationParts2.kt` | wire DTO + 纯请求构建：`ChatShareMessageDto` / `ChatListEntryMessageDto` / 请求/响应 DTO；把 `UiMessage` 投影为派生真正读取的字段（`hasContent = content.isNotBlank()`、`hasAttachments = attachments.isNotEmpty()`、`streaming`、`variantCount`、`deletedNavigation`）。正文、附件、角色对象不跨桥 |
| Kotlin `ChatPresentationParts1.kt` | 薄适配：构建 DTO → `ChatPresentationJson` 编码 camelCase JSON → 调 UniFFI → 把响应 JSON 交给 Parts4 严格解码/映射/校验。无 fallback，无第二套派生 |
| Kotlin `ChatPresentationParts3.kt` | 只保留**响应**的严格解码（serde 兼容：必填字段缺失/类型错误 → `null`；忽略未知字段）。请求解码已由 Rust 承担，旧 `decodeChat*Request` 已删 |
| Kotlin `ChatPresentationParts4.kt` | 响应契约校验 + 映射回原 `UiMessage` 实例（见 §4）；`null` 响应/解码失败/违约一律 `IllegalStateException`（消息带操作名） |
| Kotlin `ChatPresentation.kt` | 契约总览 KDoc + `ChatPresentationJson`（`encodeDefaults`、`explicitNulls`、`ignoreUnknownKeys`）；`CHAT_PRESENTATION_USER_ROLE` 已删（规则在 Rust） |
| Kotlin `MessageShare.kt` | 公开包装 `messageShareGroups` / `deletionMessageIds` → Parts1；`MessageShareGroup.available` 的直接构造默认值改为调用 Rust `chatShareGroupAvailable`（不再有 Kotlin `legacyShareGroupAvailable` 副本）；`messageDeletionGroups` 批量生成删除模式每组一消息；选择态 `MessageShareSelection`（UI 状态）不变 |
| Kotlin `MessageListEntry.kt` | 公开包装 `messageListEntries` → Parts1；`messageBranchKey` 保留为 UI 滚动锚点 key 与响应 key 校验（footer key 格式由 Rust 输出，两侧测试锁定） |
| Kotlin `ChatScreen.kt` | **1 行逻辑**（1183）：`deletionGroups` 改调 `messageDeletionGroups(visibleShareMessages)`（一次批量 FFI，替代逐条 `MessageShareGroup(it.id, listOf(it))` 的逐条可用性 FFI；避免流式 tick × 消息数的调用量）；另同步了 2 处"pure-Kotlin row derivation"过时注释 |

**未改**：`MessageShareControls*` / `MessageShareTools*` / `MessageShareFiles/Images` / `MessageShareSelectionController` / `ShareSelection*`（选择态 UI 状态与系统分享/图片渲染仍留平台）；`ShareRender*`（P2-1）；`MessageIndex/Outline`（P2-2）；`ChatScreen` 其余逻辑。

## 2. FFI 导出（`crates/chat-core-ffi/src/chat_presentation.rs`）

| 导出（Rust / Kotlin） | 请求 JSON | 响应 | 说明 |
| --- | --- | --- | --- |
| `chat_share_groups_response` / `chatShareGroupsResponse(requestJson: String): String?` | `{messages:[{id,role,streaming,hasContent,hasAttachments}]}` | `{groups:[{id,messageIds,available}]}` | A：分享/删除分组 |
| `chat_deletion_message_ids_response` / `chatDeletionMessageIdsResponse(requestJson: String): String?` | `{messages:[...同上...],selectedIds:[ids]}` | `{ids:[ids]}` | B：多选删除展开（与 A 共用分组） |
| `chat_message_list_entries_response` / `chatMessageListEntriesResponse(requestJson: String): String?` | `{messages:[{id,parentId,streaming,variantCount,deletedNavigation}],selecting}` | `{entries:[{key,messageId,messageIndex,lastOnPath,footer,separateActions}]}` | C：消息行 |
| `chat_single_message_groups_response` / `chatSingleMessageGroupsResponse(requestJson: String): String?` | `{messages:[...A 的 DTO...]}` | 同 A 的 wire，但每条消息各自一组（`id`/`messageIds` = 该消息 id） | 删除模式每组一消息；`available` = 单消息可用性 |
| `chat_share_group_available` / `chatShareGroupAvailable(requestJson: String): Boolean?` | `{messages:[...A 的 DTO...]}` | `Boolean`（非 JSON） | 直接构造 `MessageShareGroup` 时的默认 `available`（同一谓词、整组求值） |

**输入校验（Rust，serde）**：畸形 JSON、根非对象、缺必填字段、类型错误（`"false"`/`0` 当布尔、`"2"`/`2.5` 当 `variantCount`、`[1]`/`null` 当字符串数组等）→ `None`（Kotlin `null`）。未知字段在每一层忽略（前向兼容）。空消息列表是合法请求：`{"groups":[]}` / `{"ids":[]}` / `{"entries":[]}`。`chatShareGroupAvailable` 对空列表返回 `false`。`Invalid` 永远不会是 panic。

**旧 Kotlin 严格请求解码**（`decodeChatShareGroupsRequest` 等）已删除：请求 JSON 的严格校验现在由 Rust 承担（同一组畸形向量在 Rust 测试与 Kotlin FFI 契约测试中）。生产请求由强类型 DTO + `ChatPresentationJson` 生成，不会畸形。

## 3. wire 契约与规则（逐项与旧 Kotlin 一致）

### A. `chatShareGroupsResponse`

- 输入顺序即可见列表顺序。
- 分组：从前往后；首条必开新组；之后一条消息加入上一组 **当且仅当** 它不是用户消息（`role != "USER"`，精确字符串，小写 `"user"` / `"SYSTEM"` 都按非用户处理）且上一组最后一条消息的角色是 `"USER"`。所以只有"用户提问 + 紧随其后的第一条非用户回复"成组；连续助手回复、开头孤儿、被删提问后的助手回复各自成组。
- `id = 组首条消息 id`；`messageIds = 组内消息 id 按输入顺序`。
- `available = 组内无 streaming 成员 && 至少一条成员 hasContent || hasAttachments`（只看本组；流式成员只让本组不可用）。
- 空输入 → `{groups:[]}`。

### B. `chatDeletionMessageIdsResponse`

- `selectedIds` 是集合（顺序无关）；未知 id 忽略；重复 id 去重（按组遍历顺序 → 组内消息顺序首次出现位置）。
- 逐组：组内没有被选中的消息 → 跳过；组内任一被选中消息是用户消息（精确 `"USER"`）→ 展开整组；否则只输出被选中的消息本身。
- `streaming/hasContent/hasAttachments` 不参与展开（流式/空白消息被选中也会输出）。
- `selectedIds` 为空 → `{ids:[]}`；空消息列表 → `[]`。
- 重复消息 id：按 id 成员判断；如 `[USER dup, ASSISTANT dup2, USER dup, ASSISTANT dup3]` 选 `dup` → `["dup","dup2","dup3"]`；`[USER same, ASSISTANT same]` 选 `same` → `["same"]`。

### C. `chatMessageListEntriesResponse`

- `messageIndex` = 输入下标（`duplicate id` 也各占一行、各带原下标）；`messageId` 回显该消息 id。
- `lastOnPath = (index == messages.lastIndex)`，即使最后一条被省略或只发 footer。
- `hasFooter = !selecting && !streaming && variantCount > 1`（0/1/负数无 footer）。
- `deletedNavigation` 消息：不发主行；`hasFooter` 时只发 footer，否则什么都不发。
- 其他消息：先主行 `{key: id, footer:false, separateActions: hasFooter}`；`hasFooter` 时再发 footer `{key:"branch-footer:"+parentId（原样，不 trim/转义）, footer:true, separateActions:false}`，重复 `messageId`/`messageIndex`/`lastOnPath`。
- 空输入 → `{entries:[]}`。

### D. `chatSingleMessageGroupsResponse` / `chatShareGroupAvailable`

- 单消息组：每条消息一个组，`id`/`messageIds=[id]`，`available` 用同一条谓词按该消息求值。
- `chatShareGroupAvailable`：对给定成员列表整体求 `available`（`!streaming && (hasContent || hasAttachments)` 的"全无流式 && 任一可分享"形式）。删除模式批量组与直接构造默认值共用它，规则不会与 A 漂移。

## 4. Kotlin 宿主映射与校验（未变）

- 分享组：按 id 建 `id → UiMessage`（首次出现优先）映射；校验每组 `messageIds` 非空、组 `id == 首条消息 id`、所有 id 是输入消息、展平后恰好按顺序覆盖全部输入消息一次；不满足即 `IllegalStateException`。
- 删除展开：返回 id 必须是输入消息 id（否则 `IllegalStateException`）；结果为 `LinkedHashSet`，保留计划返回的组→消息顺序。
- 消息行：按 `messageIndex` 映射回 `messages[index]`（不按 id）；校验下标在范围内、`messageId` 与 `messages[index].id` 一致、`key` 符合规则（主行 `id`，footer `messageBranchKey(message)` = `"branch-footer:${parentId}"`）。
- 单消息组（删除模式）：按**下标**映射；校验组数 == 消息数、每组 `id`/`messageIds` 匹配该位置消息、`available` 取自计划（重复 id 各自保留原实例）；不满足即 `IllegalStateException`。
- `null` 响应 / 不可解码 / 违约 → `IllegalStateException`（带操作名：`messageShareGroups` / `deletionMessageIds` / `messageListEntries` / `singleMessageGroups`）。

`MessageShareGroup.available` 是构造时存下的值（不随 `messages` 变化重算）；`messageShareGroups` 返回值来自计划，直接构造走 `chatShareGroupAvailable`。

## 5. 行为差异与风险

**规则语义无变化**：40 个旧向量（A 12 / B 14 / C 14，含角色字符串边界、未知字段、畸形请求、wire 形状）原样恢复并通过；Kotlin 侧同一批向量改为走真实 FFI。历史实现与旧 Kotlin 逐行等价（分组循环、available 谓词、LinkedHashSet 顺序、footer key、lastOnPath 均已比对）。

实现层差异 / 注意点：

1. **请求严格解析从 Kotlin 移到 Rust**：`decodeChatShareGroupsRequest` / `decodeChatDeletionMessageIdsRequest` / `decodeChatMessageListEntriesRequest` 已删（旧代码只有测试调用）；生产构建强类型 DTO 后编码，畸形请求只可能来自其它调用方/测试，FFI 统一返回 `null`。同一批畸形向量在 Rust 测试 + Kotlin FFI 契约测试中双锁。
2. **直接构造 `MessageShareGroup` 的默认值改由 FFI 计算**：`legacyShareGroupAvailable` 删除（不再有 Kotlin 副本）；`MessageShareGroup(id, messages)` 默认调用 `chatShareGroupAvailable`。生产里仅摘录引用（quote）仍直接构造（一次调用）；删除模式改走批量 `messageDeletionGroups`（每可见列表一次 FFI），已避免"流式 tick × 消息数"次 FFI。若后续有其它逐条直接构造的热路径，建议同样改批量或显式传 `available`。
3. **`ChatScreen.kt` 单行逻辑改动**（1183）：`deletionGroups` 改调 `messageDeletionGroups(visibleShareMessages)`（另两处注释从"pure-Kotlin row derivation"改为"Rust-backed"）。若 lead 不接受触碰 ChatScreen，可回退该逻辑行到 `visibleShareMessages.map { MessageShareGroup(it.id, listOf(it)) }`——语义相同，但会变成每消息一次 FFI（流式期间每 chunk 重算），不推荐。
4. **`messageBranchKey` 留在 Kotlin**：`"branch-footer:" + parentId` 由 Rust 输出实际 key，Kotlin 保留该 helper 用于 UI 滚动锚点（`ChatScreen` `branchKey`）与响应 key 校验（`ChatPresentationParts4`）。这是唯一留在 Kotlin 的 wire 格式字符串；两侧测试锁定一致。若要求零重复，可后续把 `messageBranchKey` 也改为 FFI（会增加每 footer 行的调用/或批量返回 key）。
5. **`ChatPresentation*.kt` 仍未整体消失**：它们是宿主侧的 DTO / JSON 编解码 / 严格映射 / 契约校验层（任务允许保留的部分）；规则函数、`CHAT_PRESENTATION_USER_ROLE`、请求解码器、`legacyShareGroupAvailable` 均已删除。归属 TSV 建议见 §7。
6. **性能**：`messageListEntries` 与 `messageShareGroups` 现在各为每次 `remember` 一次 FFI（之前纯 Kotlin）。`messageDeletionGroups` 亦一次。流式期间 `renderedMessages` 变化触发 `messageRows` 重算 → 每 chunk 一次 FFI + JSON 编解码；消息行 JSON 规模与行数线性，较旧纯 Kotlin 有固定开销（估测每百行 < 1ms 量级，待设备验收确认）。无跨调用状态，不缓存。
7. **Compose 预览**：`ChatScreen` 路径上的 `messageListEntries` / `messageShareGroups` / `messageDeletionGroups` 现在需要已加载的原生库（与其它 Rust FFI 依赖一致）；纯 preview 若未加载 native lib 会失败（本仓库既有 FFI 调用同样如此）。

## 6. 测试与验证

**Rust（`crates/chat-runtime/src/p13_content/chat_presentation.rs`，44 个单测）**

- 恢复原 40 个向量：A（wire 形状/空输入/单轮成组/孤儿/连续助手/用户总开新组/混合顺序/可用性按组/可用性文本与附件/精确 USER 角色/未知字段/畸形请求 19 例）、B（wire/空选择空消息/选提问展开/仅选回复/同组去重跨组独立/连续助手/头部孤儿/组序非选择序/未知选择忽略/非 USER 未知角色/重复 id 去重/忽略流式空白/未知字段/畸形请求 18 例）、C（wire/空输入/单行/variant>1/footer 与 separateActions/0 与负数/selecting/流式只隐藏自己/`deletedNavigation` footer/省略或仅 footer 的 lastOnPath/父 id 原样含空与标点/重复 id 原 index/混合矩阵/未知字段/畸形请求 24 例）。
- 新增 4 个：JSON facades 精确响应（含空输入）、facades 对畸形/错类型返回 `None`（含未知字段容忍）、`share_group_available` 与派生组 `available` 一致、`single_message_groups` 每消息一组与 JSON。

**FFI（`crates/chat-core-ffi/src/chat_presentation.rs`，2 个契约测试）**：5 个导出的精确 wire 形状（share groups + orphan、deletion 展开、message rows 含 `deletedNavigation`/selecting、single-message groups、availability）与畸形/错类型 `None`。

**Kotlin / JVM（未在本轮运行；lead 生成绑定后执行）**

- `ChatPresentationTest.kt` 61 → **66 项**：原 40 条规则向量改为调用**真实 UniFFI 导出**（真实请求 JSON/响应 JSON 经 `ChatPresentationJson` 与严格解码）；原宿主边界测试保留（请求构建/编码、包装函数映射回原 `UiMessage` 实例、存储的 `available`、各类坏响应拒绝、无状态）；新增请求 JSON 精确契约、响应 JSON 精确契约、`chatShareGroupAvailable` 默认值、`messageDeletionGroups`（含重复 id 实例）、单消息组映射校验。
- `MessageDeletionTest.kt`（6 项）与 `MessageShareTest.kt`（14 项）不改：它们经公开包装走 FFI 路径，语义应与旧一致。
- 设备回归（lead 跑）：分享选择/多选删除/消息列表/流式相关回归（`MessageShare*`、`AppearanceMatrixRegression`、`HistoryShellRegression` 等 22 套）；重点手工/设备场景：长会话流式期间消息列表与分享面板响应、`deletedNavigation` 行 footer、连续助手回复成组、选提问连带删除、选回复只删回复、分享摘录引用。

**已跑验证（本任务）**

- `cargo test --offline -p chat-runtime --lib chat_presentation` → **44 passed**
- `cargo test --offline -p chat-core-ffi --lib chat_presentation` → **2 passed**；`cargo test --offline -p chat-core-ffi --lib` → **85 passed**（当前工作区含并行改动，编译/测试通过）
- `cargo test --offline --workspace` → **830 passed**（本批历史快照；chat-core 133、chat-core-ffi 85 + 8 集成、chat-runtime 604；0 failed）。**当前全量以 [ARCHITECTURE.md](ARCHITECTURE.md) §6 的 871 为准。**
- `python scripts/check_core_boundaries.py` → `CORE_BOUNDARY_CHECKS_PASSED`
- `python scripts/check_shared_rule_ownership.py --strict-duplicates` → `SHARED_RULE_OWNERSHIP_CHECKS_PASSED`（0 warning，8/8 探针 clear）；P1-4 的 6 个文件已由 lead 重分类（`ChatPresentationParts1` RUST_WRAPPER；`ChatPresentation`/Parts2-4/`MessageShare` UI_STATE；`MessageListEntry` KEEP_PLATFORM），PENDING 基线收紧至 5/5。
- lead 已运行：`gen-bindings.sh`（5 个新导出）、`compileDebugKotlin`、全量 JVM、API29 设备回归。

## 7. 给 lead 的绑定 / TSV / 编译项

1. **重新生成绑定**：新增 5 个顶层导出（Kotlin 名 `chatShareGroupsResponse`、`chatDeletionMessageIdsResponse`、`chatMessageListEntriesResponse`、`chatSingleMessageGroupsResponse`、`chatShareGroupAvailable`；Swift 同名）。Kotlin 生产代码在绑定生成前**无法编译**（`ChatPresentationParts1.kt` / `MessageShare.kt` / `ChatPresentationTest.kt` 引用这些导出）。
2. **TSV 重分类建议**（6 个 PENDING 文件降基线；`MessageListEntry.kt` 与 `ChatScreen.kt` 不在 P1-4 行内、无需改行）：
   - `ChatPresentationParts1.kt` → `RUST_WRAPPER`：`chat_runtime::p13_content::chat_presentation | chatShareGroupsResponse, chatDeletionMessageIdsResponse, chatMessageListEntriesResponse, chatSingleMessageGroupsResponse, chatShareGroupAvailable`；reason 写"RUST 规则薄适配：请求 DTO→JSON→UniFFI→严格解码/映射；无 Kotlin 规则 fallback；test: ChatPresentationTest"。
   - `ChatPresentation.kt` / `ChatPresentationParts2.kt` / `ChatPresentationParts3.kt` / `ChatPresentationParts4.kt`：不 import `com.simplechat.core`（DTO / 请求构建 / 严格响应解码 / 映射校验），不符合 `RUST_WRAPPER` 的"必须引用 com.simplechat.core"硬校验；建议 `UI_STATE`（host wire/映射层，规则在 Rust；reason 不含 `rule-relocation` 标记即可，或按守卫实际输出调整）、`-`、test 写 `ChatPresentationTest`。若希望归 `RUST_WRAPPER`，需要把 FFI 适配合并进这些文件之一（不建议仅为分类改结构）。
   - `MessageShare.kt`：公开包装 + `MessageShareSelection` UI 状态；不含 `com.simplechat.core` import → 建议 `UI_STATE`（含既有 `formerly Rust chat_ui::share_selection` 标记，需 `rule-relocation` 说明：选择态 UI 状态留平台；派生规则已走 Rust）。`ChatPresentationParts1` 若并入 FFI 调用后也可按守卫要求再调。
   - 降低 `PENDING_BUDGET`/`PENDING_BASELINE`（守卫 `--update-baseline` 会收窄，可能导致预算告警，由 lead 统一）。
3. **编译 / 测试**：`gen-bindings.sh` → `compileDebugKotlin` / `compileDebugAndroidTestKotlin` → `:android-app:testDebugUnitTest --tests "com.simplechat.app.ui.chat.ChatPresentationTest" --tests "...MessageDeletionTest" --tests "...MessageShareTest"` → 设备回归。
4. **`ChatScreen.kt` 1 行逻辑 + 2 处注释**：如与 lead 正在改的内容冲突，按 §5.3 回退方案处理或保留（推荐保留）。
5. **文档**：`docs/SHARED-RULES.md` P1-4 状态与 `docs/ARCHITECTURE.md` 的 chat_ui 旧描述未改（按分工留给 lead）；本文件为 P1-4 设计/证据。
