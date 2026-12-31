# 消息索引 / 大纲规则（P2-2）

> 状态：2026-12-31 已落地（task-31）。规则从 `ui/chat/MessageIndexModel.kt` / `MessageOutline.kt` 迁入 Rust `chat-runtime::p13_content::message_index`；Kotlin 只留 UI/本地化/JSON 薄适配。
> 相关：[SHARED-RULES.md](SHARED-RULES.md) §3 P2-2（本任务不改该文档，由 lead 汇总）。

## 1. 迁移边界

| 层 | 职责 |
| --- | --- |
| Rust `crates/chat-runtime/src/p13_content/message_index.rs`（+ `message_index_tests.rs`） | 全部派生规则：只认精确 `"USER"`；`deletedNavigation` 过滤/隐藏标题断段；收藏挂角（仅对当前可见章节、隐藏行不挂角、隐藏 USER 标题同时结束前段）；预览正文 `take(240)` UTF-16 → Kotlin 精确空白集 trim → lossy UTF-16（截断在代理对中间为 U+FFFD）；纯附件占位（单图/单文件/数量）；本地化模板 `{count}` / `{name}` 字面非递归替换；输出条目保序、保原 index、重复 id 各自成条；收藏 id 仅作集合成员。 |
| FFI `crates/chat-core-ffi/src/message_index.rs` | `messageIndexEntriesPlan(requestJson: String): String?`：请求 JSON → `{entries:[{id,index,preview,favorited}]}`；`messageIndexOutlinePlan(rowsJson: String): String?`：`[{heading,hidden,starred}]` → `[{index,starred}]`。根对象/数组形状、必填字段与类型严格校验；未知字段忽略；畸形返回 null。 |
| Kotlin `MessageIndexModel.kt` | 仅：`MessageIndexLabels` 本地化取词（含模板哨兵探测 `{count}`/`{name}`）；`UiMessage → MessageIndexMessageDto` 投影；`MessageIndexEntriesRequestDto` wire 编码；调 `messageIndexEntriesPlan`；严格响应解码与按 index 的映射/不变量校验（`mapMessageIndexEntries*`）；`buildMessageIndexSnapshot` 在主线程取快照、后台调 FFI；`currentSection` 二分定位（展示用索引数学）。**无派生 fallback / 第二套规则**。 |
| Kotlin `MessageOutline.kt` | `OutlineRow`/`OutlineSection` `@Serializable` 数据类 + `outlineSections(rows)` 调 `messageIndexOutlinePlan` 的薄包装。 |
| Kotlin `MessageIndex.kt`（UI） | 不变（Compose 面板/滚动/高亮）；仍调用 `buildMessageIndexSnapshot`。 |

严格请求/响应 JSON 校验函数 `decodeMessageIndexEntriesRequest` / `decodeMessageIndexEntriesResponse` 仍留在 Kotlin（纯 JSON 适配/契约测试，无派生规则）；`MessageIndexJson`（encodeDefaults/explicitNulls/ignoreUnknownKeys）保持原 wire 字段顺序与格式。Rust FFI 侧同样按类型严格反序列化（缺失/错误类型/引号数字/布尔/非对象根均拒绝），两条入口行为一致。

## 2. 关键规则（Rust 单测锁定）

1. **章节**：`role == "USER"`（区分大小写；`"user"`/`"SYSTEM"`/空串均按非章节处理）。
2. **隐藏行**：`deletedNavigation=true` 的 USER 行是**隐藏标题**：结束当前章节（`active=false`），自身不成为跳转目标；隐藏的非标题行不挂角；收藏隐藏标题既不列出也不标记前段。
3. **收藏归属**：可见标题自身被收藏 → 该章节 `starred=true`；其后的非隐藏、被收藏的非标题行把当前可见章节标星；隐藏标题后的星标不会挂到前面的章节；位于两个 USER 之间的收藏属于前一个 USER；标题前/隐藏段后的收藏不归属；未匹配任何消息的 favorite id 忽略；favorite 顺序/重复不影响。
4. **预览**：`content.encode_utf16().take(240)` → 按 Kotlin `trim()` 精确空白集（`0009–000D, 001C–001F, 0020, 00A0, 1680, 2000–200A, 2028, 2029, 202F, 205F, 3000`；**不含** `0085/180E/200B/2060/FEFF`）裁两端 → lossy UTF-16；非空即用。空正文：0 附件 → `labels.empty`；1 个图片附件 → `labels.image`；1 个非图片 → `labels.file` 替换所有 `{name}`；≥2 个 → `labels.attachments` 替换所有 `{count}` 为十进制附件数（图片/文件混合按总数）。替换是字面、非递归（附件名中的 `{count}`/`{name}` 原样保留）；模板可无占位符。
5. **顺序与索引**：条目按消息索引严格递增；重复消息 id 各自成条（按 index 映射，不按 id 合并）；收藏按 id 集合匹配（重复 id 均被标星）。
6. **大纲**：`outlineSections(rows)` 即上述标题/隐藏/星标投影；`messageIndexEntriesResponse` 内部复用同一 `outline_sections`，`favorited` 即段落星标。

## 3. 验证

- Rust：`cargo test --offline -p chat-runtime --lib message_index` → **36 passed**：预览 1–12（含 240 UTF-16 边界、代理对截断 U+FFFD、**U+0000..U+FFFF 全量 Kotlin 空白集扫描**、模板/非递归占位符）、章节/收藏 13–28（含 4096 组合 oracle、重复 id、20,000 条长会话 index 保持）、大纲单元（尾随星标/隐藏标题断段）、wire 严格校验与精确响应字节、`outline` wire 契约。
- FFI：`cargo test --offline -p chat-core-ffi --lib message_index` → **1 passed**（`messageIndexEntriesPlan` / `messageIndexOutlinePlan` 往返、精确响应、畸形输入 null）。
- 全工作区：`cargo test --offline --workspace` → **826 passed**（core 133、core-ffi 82 单测 + 8 集成、runtime 603；含并行任务改动）。
- Kotlin/JVM：`MessageIndexEntriesTest` 改为经 FFI 的契约测试（`messageIndexPreviewBody`/`messageIndexPreview` 规则实现与对应直接单测删除；**全量 U+0000..U+FFFF 空白扫描与 4096 组合 oracle 移入 Rust**，Kotlin 保留每类空白/边界采样 + 模板/非递归/240/代理对/重复 id 等核心向量；标签探测、严格请求拒绝、响应映射校验、快照并发与 failure wrapping 保持）；`MessageIndexModelTest`、`OutlineInteractionTest` 保持并经 FFI 运行；`MessageIndexEntriesTest.requestJsonMatchesTheFormerCamelCaseContract` 等 wire 断言保持。
- 已由 lead 完成：绑定已重生成（`messageIndexEntriesPlan`/`messageIndexOutlinePlan`），`MessageIndexModel.kt`/`MessageOutline.kt` 已改 `RUST_WRAPPER`，`docs/SHARED-RULES.md`/`ARCHITECTURE.md` 已同步，Gradle 编译/JVM/设备回归已运行。

## 4. 行为差异 / 风险

1. **全量空白扫描**：Kotlin 测试原对 U+0000..U+FFFF 每个标量调一次 preview；现在该循环在 Rust 单测中全量执行，Kotlin 测试只采样边界类（避免 6 万次 FFI 调用拖慢 JVM）。规则等价由 Rust 全量循环锁定。
2. **FFI 往返**：每次 `buildMessageIndexEntries` / `outlineSections` 多一次 JSON 编码 + FFI + 严格解码；长会话 20k 条已在 Rust/Kotlin 测试覆盖，开销为单次 O(消息数) JSON，原 Kotlin 也是 O(消息数) 分配；UI 侧本就在 `Dispatchers.Default` 调用。若未来成为热点可改 typed UniFFI Record。
3. **错误路径**：`messageIndexEntriesResponse` 现在在 FFI 返回 null / 响应解码失败时抛 `IllegalStateException`（原为纯函数不会失败）；`buildMessageIndexEntries` 对标签取词失败仍包装为 `could not encode the request JSON`（保持旧测试契约）。映射不变量（index 范围/id 一致/USER/非 deleted/严格递增）仍由 Kotlin `mapMessageIndexEntries` 校验，FFI 正常输出必满足。
4. **严格请求校验双份**：Kotlin `decodeMessageIndexEntriesRequest`（供外部/契约测试）与 Rust serde 严格解析各一份，均为 JSON 类型校验、非派生规则；字段/类型集合同步由两边测试覆盖。
5. **占位符常量**：`{count}` / `{name}` 在 Kotlin（标签模板探测）与 Rust（替换）各有一份字面常量，属于 wire 契约；如需完全单源可后续暴露常量/由 Rust 定义。
6. **`outlineSections`**：保留为 FFI 薄包装以维持现有测试与可能的调用点；如果 lead 希望彻底删除该 Kotlin 函数，可将 `OutlineInteractionTest` 的纯大纲用例改为只测 `buildMessageIndexEntries`（Rust 单测已覆盖 `outline_sections`）。
7. 未改 docs/SHARED-RULES、ARCHITECTURE、TSV、bindings（按约束）；未运行 gen-bindings/Gradle/模拟器；未 commit。
