# 备份导入冲突 / 合并策略（P1-3）

> 状态：规则已迁入 Rust，Kotlin 改为薄适配（DB 事实收集 + 执行计划）。Rust/FFI 单测已通过；Kotlin 侧按分工**未运行** `gen-bindings.sh` / Gradle / 设备（由 lead 统一生成绑定后编译验证）。
>
> 相关：`docs/SHARED-RULES.md` §3 P1-3；`crates/chat-runtime/src/p13_content/import_policy.rs`；`crates/chat-core-ffi/src/import_policy.rs`；`app/src/main/java/com/simplechat/app/data/ChatRepositoryParts/ChatRepositoryImportSessions.kt`；`app/src/main/java/com/simplechat/app/data/Backup.kt`。

## 1. 结论与边界

旧 `ChatRepositoryImportSessions.prepareConversation` 把**纯决策**（四种 `ImportMode` 下跳过 / 删除旧行 / 改名换 id / 同步原地替换；标题唯一化与副本编号；ID 重映射；删除时草稿 / 收藏 / 附件引用 / 压缩检查点的清理取舍；`protectedIds` 保护本次已导入会话）和 **Room 查询 / 写库** 混在一起。现在：

| 层 | 负责 |
| --- | --- |
| Rust `p13_content::import_policy` | 会话级导入决策的全部规则：`plan_session_import(request_json) -> Option<String>`（纯函数，无 IO/时钟/随机/本地化） |
| FFI `crates/chat-core-ffi/src/import_policy.rs` | 唯一新导出 `plan_session_import` → Kotlin `planSessionImport(requestJson: String): String?`；`lib.rs` 仅加 `pub mod import_policy;` |
| Kotlin `prepareConversation`（宿主） | ① 查 DB 事实：`findExistingId(source.id)`、`REPLACE_SAME` 且 id 未撞时的 `findIdByTitle(title)`；② 生成 `UUID.randomUUID()`；③ 读取本地化副本后缀（`conversation_fork_suffix` / `conversation_fork_suffix_n`）；④ 调 `planSessionImport`；⑤ 按计划执行删除/清理、更新标题集合、写会话行；⑥ 流式消息按计划前缀换 id、压缩摘要按计划 remap |
| Kotlin `writeStreamedSession` / `writeCompactions` / `importSessions` | 事务边界、逐条消息写入与重复 id 检查、附件引用、压缩摘要 `restorable` 过滤、失败回滚 `titles`、`protectedIds` 累积 —— 原有职责与语义不变 |

**没有第二套规则 / fallback**：Kotlin 不再自己判断"撞不撞名、删哪条、叫什么副本名、新 id 怎么拼"；`uniqueCopyTitle` 与 `withFreshIds` 两个 Kotlin 包装已删除（原有语义由计划覆盖，见 §5）。旧 FFI `backupUniqueCopyTitle` / `backupFreshMessageRefs` / `backupFreshCompactionRefs` 仍保留在 `p13_content.rs`/`backup_import.rs`（兼容既有导出，生产导入路径不再调用）。

**restorable**：压缩摘要的"正文非空、≤ 262144 UTF-16 单元、边界消息已落地"规则早已在 Rust `own_backup::restorable_compactions`（FFI `ownBackupRestorableCompactions`）；`Backup.kt` 的 `List<BackupCompaction>.restorable(messageIds)` 只是 JSON 编解码薄包装，本次未改。`RENAME` 时摘要 id / `throughMessageId` 的重映射改由计划 `remap.compactions` 给出（内部仍调 `backup_import::fresh_compaction_refs` 同一规则）。

**未改**：DB schema、`ImportReport` / `ImportFailure`、`ImportMode` 枚举（UI / 同步编排仍需要它，传给 Rust 的是 `mode.name`）、`importSessions` 的失败隔离与审计、OwnBackup / DeepSeek / Chatbox / 分享导入入口与文件 IO、`deleteConversations` 等其他删除路径。

## 2. FFI 契约

导出：

```rust
// crates/chat-core-ffi/src/import_policy.rs
#[uniffi::export]
pub fn plan_session_import(request_json: String) -> Option<String>
```

Kotlin：`com.simplechat.core.planSessionImport(requestJson: String): String?`（绑定由 lead 统一重新生成）。

### 2.1 请求（JSON，camelCase）

| 字段 | 类型 | 来源 / 含义 |
| --- | --- | --- |
| `mode` | `MERGE` \| `REPLACE_SAME` \| `RENAME` \| `SYNC_APPLY` | Kotlin `ImportMode.name`；其他值 → `null` |
| `source.id` | string | 归档里的会话 id |
| `source.title` | string | 归档里的标题（原样，不 trim） |
| `source.compactions` | `[{id, throughMessageId}]`，可省（默认 `[]`） | 会话头里的压缩摘要引用；仅 `RENAME` 撞名时用于重映射 |
| `existingId` | string \| null | **DB 事实**：live `conversations.findExistingId(source.id)`（含回收站行） |
| `titleClashId` | string \| null | **DB 事实**：live `conversations.findIdByTitle(source.title)` 的结果（`createdAt` 最早的同名行，含回收站行）；只在 `REPLACE_SAME` 且 `existingId == null` 时查询并传入 |
| `protectedIds` | string[] | 本次导入已成功写入的会话 id（旧 `importedIds`）；受保护、不许删除 |
| `takenTitles` | string[] | **运行中的**标题占用集合：导入开始时的 `allTitles()` + 之前会话已占用的标题（旧 `titles`） |
| `newIdToken` | string | 宿主生成的 UUID 文本（Rust 无随机）；`RENAME` 撞名时新 id = `<source.id>~<newIdToken>` |
| `copySuffix` | string | 本地化副本后缀，如 `（副本）` / `(copy)` |
| `copySuffixN` | string | 带 `%1$d`（或 `%d`）的编号模板，如 `（副本 %1$d）` / `(copy %1$d)` |

> **与 SHARED-RULES 建议签名的差异**：建议稿写的是 `existingIds / existingTitles` 两个集合，但纯快照无法表达同一轮导入里"先删旧行、再按标题删掉本地行、再后来同 id 又出现"的时序（`REPLACE_SAME` 会在同一次导入内改变 DB）；而且"按标题删哪一条"是 `findIdByTitle` 的 SQL 结果（`ORDER BY createdAt ASC LIMIT 1`）。因此请求改为：宿主提供 **live DB 事实** `existingId` / `titleClashId` + 运行中的 `protectedIds` / `takenTitles`。判定优先级、保护判断、标题候选与编号、清理取舍仍全部在 Rust（对应旧代码逐一核对，见 §4）。`takenTitles` 只需传入当前集合；计划返回 `titlesAdded` 让宿主维护它。

### 2.2 响应（JSON，camelCase；所有字段恒在，非适用为 `null`）

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `action` | `SKIP` \| `INSERT` \| `REPLACE` \| `RENAME` \| `SYNC_APPLY` \| `REJECT` | 宿主该做什么 |
| `targetId` | string | 要写入的会话 id（`RENAME` 为 `<source.id>~<token>`；`SKIP`/`REJECT` 回显 `source.id`） |
| `title` | string | 要写入的标题（`RENAME` 为副本标题；其余回显 `source.title`） |
| `delete` | `null` \| `{id, draft, favorites, attachmentRefs, compactionCheckpoint}` | 先删哪条旧会话及附属清理（见 §3 矩阵） |
| `remap` | `null` \| `{prefix, compactions:[{id, throughMessageId}]}` | 仅 `RENAME` 撞名时非空；`prefix = "<targetId>#"`，`compactions` 已重映射 |
| `titlesAdded` | string[] | 宿主加到运行中 `takenTitles` 的标题：`[最终标题]`；`SKIP` / `REJECT` 为 `[]` |
| `code` | string \| null | 仅 `REJECT`：`DUPLICATE_SOURCE_ID` / `TITLE_EXHAUSTED` |
| `message` | string \| null | 仅 `REJECT`：旧异常文案（`Duplicate source conversation id: <id>` / `backupUniqueCopyTitle returned null`） |

`delete` 的清理值：

- `draft`：`clear`（`drafts.clearAll([id])`）\| `keep`
- `favorites`：`detach`（`favorites.detachConversations([id])`，`messageId → NULL`）\| `keep`
- `attachmentRefs`：`clear`（`attachmentRefs.clearAll([id])`）\| `keep`
- `compactionCheckpoint`：`delete`（`deleteCompactionCheckpoint(id)`）\| `keep`

宿主对 `delete` 的**执行顺序**：`conversations.delete(id)` → `draft` → `favorites` → `attachmentRefs` → `compactionCheckpoint`（消息 / 预设挂载 / 摘要由外键级联）。未知字符串直接 `error(...)`，不猜测、不静默保留。

**畸形输入**：非 JSON、缺必填字段（`mode` / `source.id` / `source.title` / `newIdToken` / `copySuffix` / `copySuffixN`）、类型错误、未知或小写 `mode` → `null`（宿主 `error("planSessionImport returned null")`，正常 DTO 编码不会触发）。`REJECT` 是合法计划，不是 `null`。

### 2.3 示例

`RENAME` 撞名（中文后缀；`takenTitles = ["标题", "标题（副本）"]`）：

```json
{
  "action": "RENAME",
  "targetId": "old~1720000000000-uuid",
  "title": "标题（副本 2）",
  "delete": null,
  "remap": {
    "prefix": "old~1720000000000-uuid#",
    "compactions": [
      { "id": "old~1720000000000-uuid#old-cmp", "throughMessageId": "old~1720000000000-uuid#old-a1" }
    ]
  },
  "titlesAdded": ["标题（副本 2）"],
  "code": null,
  "message": null
}
```

`SYNC_APPLY` 原地替换（`existingId = "c1"`）：

```json
{
  "action": "SYNC_APPLY",
  "targetId": "c1",
  "title": "标题",
  "delete": { "id": "c1", "draft": "keep", "favorites": "keep", "attachmentRefs": "clear", "compactionCheckpoint": "delete" },
  "remap": null,
  "titlesAdded": ["标题"],
  "code": null,
  "message": null
}
```

## 3. 决策矩阵

| mode | 输入条件 | `action` | `delete` / 清理 | `remap` | `titlesAdded` |
| --- | --- | --- | --- | --- | --- |
| `MERGE` | `existingId != null` | `SKIP` | 无 | `null` | `[]` |
| `MERGE` | `existingId == null`（标题撞不撞都不看） | `INSERT` | 无 | `null` | `[title]` |
| `REPLACE_SAME` | `source.id ∈ protectedIds`（先于任何 clash 判定） | `REJECT` / `DUPLICATE_SOURCE_ID` | 无 | `null` | `[]` |
| `REPLACE_SAME` | `clash = existingId ?: titleClashId` 存在且 `clash ∉ protectedIds` | `REPLACE` | `{id: clash, draft: clear, favorites: detach, attachmentRefs: keep, compactionCheckpoint: delete}` | `null` | `[title]` |
| `REPLACE_SAME` | 无 clash，或 clash 受保护（如本次刚导入的同名会话） | `INSERT` | 无 | `null` | `[title]` |
| `RENAME` | `title ∉ takenTitles && existingId == null` | `INSERT` | 无 | `null` | `[title]` |
| `RENAME` | `title ∈ takenTitles || existingId != null`，且存在空闲候选 | `RENAME` | 无（不删旧行） | `{prefix:"<newId>#", compactions:[重映射后的摘要引用]}` | `[newTitle]` |
| `RENAME` | 同上，但所有副本候选都被占（旧 `uniqueCopyTitle` 返回 null） | `REJECT` / `TITLE_EXHAUSTED` | 无 | `null` | `[]` |
| `SYNC_APPLY` | `existingId != null && existingId ∉ protectedIds` | `SYNC_APPLY` | `{id: existingId, draft: keep, favorites: keep, attachmentRefs: clear, compactionCheckpoint: delete}` | `null` | `[title]` |
| `SYNC_APPLY` | `existingId == null`，或 `existingId ∈ protectedIds`（同一轮重复源 id 不拒绝） | `INSERT` | 无 | `null` | `[title]` |

补充：

- `REPLACE_SAME` 的 `clash` 优先取 `existingId`（同 id），其次 `titleClashId`（同标题）；`titleClashId` 受保护只在"id 未撞、同名行受保护"时起作用：此时不删、直接插入（旧行为，可能出现同名并存）。
- `SYNC_APPLY` **完全不看** `titleClashId`：同名不同 id 的本地会话绝不删除。
- `RENAME` 的候选顺序与旧 Kotlin 完全一致：`title` → `title + copySuffix` → `title + format(copySuffixN, n)`（`n = 2..=takenTitles.size + 2`）。`format` 先替换 `%1$d` 再替换 `%d`（与 `conversation_fork` 相同）。**不剥离**已有副本后缀、不 trim、不折叠大小写。因此 `title = ""` 且 `""` 被占用时得到 `（副本）`；`title = "  "` 且 `"  "` 被占用时得到 `"  （副本）"`；英文模板直接拼接得到 `Plan(copy)`（无额外空格，与 `conversation_fork_suffix` 资源一致）。
- `REJECT` 时 `targetId` / `title` 回显源值，`delete` / `remap` 为 `null`，`titlesAdded` 为空；宿主在**删除与标题变更之前**抛出旧文案的 `IllegalStateException`，事务与 `titles` 由 `importSessions` 原有 catch 回滚。

## 4. 宿主执行与逐项对齐

`prepareConversation`（`ChatRepositoryImportSessions.kt`）：

1. `existingId = conversations.findExistingId(raw.id)`；
2. `titleClashId = if (mode == REPLACE_SAME && existingId == null) conversations.findIdByTitle(raw.title) else null`（保持旧查询短路：MERGE / RENAME / SYNC 不查标题）；
3. 组装请求：`mode.name`、`source{id,title,compactions}`、`protectedIds = importedIds`、`takenTitles = titles`、`newIdToken = UUID.randomUUID().toString()`、本地化 `conversation_fork_suffix` / `_n`；
4. `planSessionImport(apiProfileJson.encodeToString(request))`：
   - `SKIP` → 返回 `null`（`writeStreamedSession` 返回 `skipped = true, targetId = header.id`，审计 `ALREADY_PRESENT`）；
   - `REJECT` → `error(plan.message)`（`IllegalStateException`，进入原有失败隔离，`detail = "IllegalStateException: Duplicate source conversation id: <id>"`，与旧 `check(...)` 一致）；
   - 其他 → 继续；
5. `plan.delete` → `applyImportDelete`（DB 删除 + 按值清理，见 §2.2）；
6. `titles += plan.titlesAdded`；
7. `raw.applyImportPlan(plan.targetId, plan.title, plan.remap)`：只换 `id` / `title`，`RENAME` 时按 `remap.compactions` 重映射摘要 `id` / `throughMessageId`（`zip` 前检查数量一致；其他字段原样）；
8. `conversations.upsert(ConversationEntity(...))`（字段与旧代码相同）；
9. 返回 `PreparedConversation(conversation, remap?.prefix)`。

`writeStreamedSession`：`prepared.remapPrefix` 为 `null` 时消息原样；否则 `raw.withImportRemap(prefix)`：`id` / `parentId` / `versionGroup` 统一套 `<newId>#`，**空白保持空串**（根 `parentId` 不会变成 `newId#`）。写入后 `writeCompactions` 仍走 `restorable(existing)`（Rust `ownBackupRestorableCompactions`）过滤边界，`existing` 已是重映射后的消息 id 集合，所以 `RENAME` 后的摘要边界能命中。`importSessions` 把 `outcome.targetId` 加入 `importedIds`（下一次请求的 `protectedIds`），失败时把 `titles` 恢复到会话前快照，均未改。

与旧 Kotlin 逐项对照（旧 `ChatRepositoryImportSessions.kt` HEAD `5b85d2a`）：

| 旧行为 | 新位置 | 一致性 |
| --- | --- | --- |
| `MERGE`：`findExistingId(id) != null` → `return null`；不改标题 | Rust `ImportMode::Merge` → `SKIP` / `INSERT`，Kotlin 收到 `SKIP` 返回 `null` | 一致 |
| `REPLACE_SAME`：`clash = findExistingId(id) ?: findIdByTitle(title)`；`check(id !in protectedIds)`；clash 非保护才 `deleteConversationRecords` + `titles.remove(title)` | Rust 先 `protected(id)` → `REJECT`，再 `existingId ?: titleClashId`；`delete.draft=clear / favorites=detach / attachmentRefs=keep / checkpoint=delete`；`titlesAdded=[title]` | 一致（`titles.remove` 后紧跟 `+= title`，净效果为加回；见下） |
| `deleteConversationRecords`：`conversations.delete` → `drafts.clearAll` → `favorites.detachConversations` → `deleteCompactionCheckpoint`；**不清 `attachment_refs`** | `delete` 计划四标志；Kotlin `applyImportDelete` 同序执行 | 一致（保留旧的不对称：`REPLACE_SAME` 不清理 `attachment_refs`） |
| `RENAME`：`title in titles || findExistingId(id) != null` → `uniqueCopyTitle(...)` + `newId = "${id}~${UUID}"` + `withFreshIds(newId)` + `remapId = { old -> if (old.isBlank()) "" else "$newId#$old" }` | Rust `RENAME`：候选顺序/上限/精确撞名 + `newId = "{id}~{token}"` + `remap.prefix` + `fresh_compaction_refs`；Kotlin `applyImportPlan` + `withImportRemap` | 一致（消息重映射的空白判断在宿主 `withImportRemap`，前缀与压缩摘要重映射在 Rust） |
| `SYNC_APPLY`：`existing = findExistingId(id)`；`existing != null && existing !in protectedIds` → `conversations.delete` → `attachmentRefs.clearAll` → `deleteCompactionCheckpoint`；**草稿与收藏保留** | Rust `SYNC_APPLY`：`delete.draft=keep / favorites=keep / attachmentRefs=clear / checkpoint=delete` | 一致 |
| `titles`：初始 `allTitles()`；非 skip 会话 `+= 最终标题`；失败回滚到会话前快照 | 请求 `takenTitles = titles`；响应 `titlesAdded`；Kotlin `titles += plan.titlesAdded`；`importSessions` 原有回滚 | 一致（旧 `titles.remove(source.title)` 后立即 `+= source.title`，集合净变化为"加入最终标题"） |
| `protectedIds` = `importedIds`（成功写入的 `targetId`） | 请求原样传入；计划用它决定 `REJECT` / 不删受保护行；`importSessions` 原有累积 | 一致 |
| `findIdByTitle` / `findExistingId` / `allTitles` 不过滤 `deletedAt` | 宿主仍直接调用这些查询；计划不区分回收站 | 一致（回收站同名同样参与替换 / 改名 / 跳过） |
| 非 `RENAME` 不重映射消息 id；`RENAME` 不删旧行、不覆盖 | 计划 `remap` 仅 `RENAME` 非空；`RENAME` 的 `delete=null` | 一致 |
| `RENAME` 撞名时摘要 id / 边界随 `withFreshIds` 换新；摘要仍要过 `restorable` | `applyImportPlan` 用计划 `remap.compactions`；`writeCompactions` 不变 | 一致 |

**失败时序**：`REJECT` 在删除、`titles` 变更之前抛出（与旧 `check` 位置一致）；`applyImportDelete` / `upsert` 抛错时事务回滚，`importSessions` 的 catch 恢复 `titles` 并把会话记为失败 —— 与旧一致。`REPLACE_SAME` 删除旧行**之后**若写新行失败，旧行由事务回滚恢复（旧行为相同）。

## 5. 行为差异与残余

**无预期用户可见行为差异**；以下为实现层差异 / 保留的旧行为：

1. **RENAME 多一次查询**：旧代码在 `title in titles` 时短路不查 `findExistingId`；新代码先查 `existingId` 再交给 Rust（判定结果相同，仅标题撞名场景多一次 `SELECT id`）。
2. **UUID 生成时机**：旧代码只在 `RENAME` 撞名时 `UUID.randomUUID()`；新代码每个会话都生成 `newIdToken`（Rust 仅在 `RENAME` 撞名时消费）。值格式与 `newId` 拼法不变；消耗随机数次数不同，不影响输出。
3. **Kotlin 包装删除**：`Backup.kt` 的 `uniqueCopyTitle` 与 `BackupConversation.withFreshIds` 已删（仅被旧 `prepareConversation` 与 `ImportModeTest` 使用）。旧 FFI `backupUniqueCopyTitle` / `backupFreshMessageRefs` / `backupFreshCompactionRefs` 仍导出但生产不再调用；它们的 Rust 单测保留。`ImportModeTest` 改为直接断言 `planSessionImport` 与 `applyImportPlan` / `withImportRemap`。
4. **`REJECT` 的错误类/文案**：`DUPLICATE_SOURCE_ID` → `error("Duplicate source conversation id: <id>")`（`IllegalStateException`）；`TITLE_EXHAUSTED` → `error("backupUniqueCopyTitle returned null")`，与旧 `check(...)` / `uniqueCopyTitle` 的 `error(...)` 一致。`detail` 仍是 `IllegalStateException: ...`。
5. **`REPLACE_SAME` 不清 `attachment_refs`**：与旧 `deleteConversationRecords` 一致（`SYNC_APPLY` 才清）。本次未"顺手修"，避免改变既有清理范围；如需统一应另开任务并评估旧引用/文件清理。
6. **`withImportRemap` 的空白判断**：消息 id 的 `isBlank → ""` 判断在宿主（一行）；前缀 `<newId>#`、是否重映射、压缩摘要重映射均在 Rust，并由 Rust 测试锁定两者一致（`remap_prefix` 与 `fresh_*` 共用）。
7. **`takenTitles` 传入整份运行集合**：为保持语义直观，每个会话请求都带当前标题集合（旧实现内存里也是这个集合）；`RENAME` 候选只用它。大会话数下为 O(会话数 × 标题数) 的 JSON 编码，导入本身远大于此；未做进一步分页/增量（若成为热点可在不改变规则的前提下改传增量，但需同步改契约）。
8. **旧 FFI 导出未删**：`backupUniqueCopyTitle` 等仍在绑定中，仅兼容；`scripts/shared-rule-ownership.tsv` 中 `Backup.kt` / `ChatRepositoryImportSessions.kt` 的 `SHARED_RULE_PENDING` 行需 lead 汇总时重分类/降基线（本任务未改 `scripts/` 与共享 docs）。

## 6. 测试

**Rust**（`crates/chat-runtime/src/p13_content/import_policy.rs`，15 项）：

- MERGE：跳过已存在 id（含回收站语义）、重复源 id 跳过、标题撞名仍插入、titlesAdded 为空；
- REPLACE_SAME：无 clash 插入；按 id / 按标题删除；id 优先于标题（即使同名行受保护）；四种清理标志；保护同名行不删；保护源 id → `REJECT`（含无旧行也拒绝）；空 / 空白标题精确匹配；回收站同名；
- RENAME：无 clash 原样插入；标题撞名 → `<id>~<token>` + 副本标题 + `remap.prefix`；仅 id 撞 → 标题保持；保护 id 不影响改名；副本编号 2/4 与跳号；英文模板；同轮重复源 id 连续编号（original title free / taken 两种起始）；空 / 空白标题字面撞名；压缩摘要 id / 边界重映射 + 空白保持 + 与 `backup_import::remap_prefix` 一致；候选耗尽 → `REJECT/TITLE_EXHAUSTED`；
- SYNC_APPLY：按 id 原地替换（keep/keep/clear/delete）；同名不同 id 不删；受保护旧行不删；同轮重复源 id 不拒绝、不清理、`INSERT` 覆盖；
- 契约：完整 wire 字段、可选字段可省、`compactions` 默认空、畸形 JSON / 缺字段 / 类型错误 / 未知或小写 mode → `None`、`%1$d` 与 `%d` 模板。

**FFI**（`crates/chat-core-ffi/src/import_policy.rs`，2 项）：`plan_session_import` 的 SKIP / REPLACE（按标题）/ REJECT / RENAME + remap / SYNC_APPLY / 同名不删的完整 JSON 形状；TITLE_EXHAUSTED 与畸形输入 `None`。

**Kotlin / JVM**（未在本轮运行；lead 生成绑定后执行）：

- `app/src/test/java/com/simplechat/app/data/ImportModeTest.kt`（11 项，原 9 项语义改为 FFI 契约 + 新增英文模板 / 空白 id 重映射）：副本命名四种情况、标题/仅 id 撞名、`applyImportPlan` 只改标识字段、消息/父子引用与摘要边界重映射、空白 `parentId`/`versionGroup` 保持空、新旧 id 不相撞、策略枚举；
- `app/src/test/java/com/simplechat/app/data/ImportConflictPolicyTest.kt`（12 项，新增）：MERGE 矩阵与完整 wire 形状、REPLACE 按 id/标题/优先级/清理、保护与重复源 id `REJECT`、空/空白标题、回收站同名、RENAME 撞名与压缩重映射、空/空白标题、候选耗尽 `REJECT`、SYNC 原地替换/只按 id/重复源 id、畸形请求 `null`；
- 夹具 `ImportPlanFixtures.kt`：请求直接拼 JSON 字面量（不经生产 DTO），响应按 JSON 断言；
- 设备回归（lead 跑）：`BackupCompatibilityRegression`（备份往返/DeepSeek/Chatbox 导入）、`DataIntegrityRegression`（REPLACE_SAME 两条同名、MERGE 冲突失败、预设挂载）、`DeviceRegression`（OwnBackup/DeepSeek/分享导入）继续覆盖宿主 DB 执行路径。

**已跑验证**：

- `cargo test --offline -p chat-runtime --lib import_policy` → **15 passed**；
- `cargo test --offline -p chat-core-ffi --lib import_policy` → **2 passed**；
- `cargo test --offline --workspace` → **707 passed**（chat-core 133、chat-core-ffi 78 + 8 集成、chat-runtime 488；0 failed；含并行代理的当前工作区改动）；
- `python scripts/check_core_boundaries.py` → `CORE_BOUNDARY_CHECKS_PASSED`（3 个核心目录无 fs/env/net/thread/clock/random API）；
- 未运行：`scripts/gen-bindings.sh`、Gradle / JVM、模拟器/真机（按分工由 lead 统一生成绑定后编译与验收）。

**待编译/绑定项**：`planSessionImport` 需重新生成 `bindings/kotlin`（及 Swift）后 Kotlin 才能编译；`bindings/swift` 若由 iOS 任务核对，需包含 `planSessionImport`。Kotlin 侧改动文件：`ChatRepositoryImportSessions.kt`、`Backup.kt`（删除包装 + `restorable` 保留）、测试三个文件；未改 `ChatRepositoryImport.kt` 与 `ImportReport`。

## 7. 验收清单（lead）

1. `bash scripts/gen-bindings.sh`（生成 `planSessionImport`）→ `--check`；
2. `:android-app:compileDebugKotlin` / `:android-app:compileDebugAndroidTestKotlin`；
3. `:android-app:testDebugUnitTest --tests "com.simplechat.app.data.Import*"`（应 23 项）及全量 JVM；
4. 设备：`BackupCompatibilityRegression`、`DataIntegrityRegression`、`DeviceRegression`（导入部分）；重点手工场景：MERGE 重复导入不覆盖；REPLACE_SAME 同名覆盖（草稿清空、收藏断链、无残留消息）；RENAME 两次导入得到（副本）/（副本 2）且摘要仍生效；同步冲突 RENAME 保留原会话；SYNC_APPLY 原地替换后草稿与收藏仍在。
