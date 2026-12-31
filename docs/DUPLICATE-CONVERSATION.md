# 复制对话（Duplicate chat）

> 用户原话：“新增一个小功能，复制一个对话窗口，入口放在聊天列表，长按某个对话，在长按菜单中显示为‘复制对话’，复制后显示为‘对话名+（副本）’，并且包含所有原有内容（包括压缩摘要、压缩状态等）（已删除的在回收站的不包含在内）”。

## 1. 入口与调用链

- **入口**：聊天列表（侧拉抽屉）长按会话 → 菜单第一项 **复制对话**（`HistoryDrawerParts1.kt` 的 `ConversationRow`；菜单顺序：复制对话、重命名、置顶/取消置顶、多选、分隔线、删除）。搜索页的会话行不提供该菜单项（`ConversationRow.onDuplicate` 为可空默认 `null`）。
- **调用链**：
  `HistoryDrawerContent(onDuplicate)` → `RootScreen.kt` 传 `onDuplicate = { historyViewModel.duplicate(it.id) }` → `HistoryViewModel.duplicate(id)` → `ChatRepository.duplicateConversation(id): Result<String>` → `ChatRepositoryParts/ChatRepositoryDuplicate.kt` 的 `duplicateConversationImpl` → `data/ConversationDuplicatePlanner.kt`（**FFI 适配器**）→ Rust `conversation_duplicate::plan`（**全部共享规则**，`crates/chat-runtime/src/p13_content/conversation_duplicate.rs`）。
- **成功后**：新会话由 Room `Flow` 自动出现在列表；`createdAt = updatedAt = now`、`pinned = false`，因此排在 **Today 顶部**（置顶分组仍在最上面）。不自动打开新会话，也不弹提示。
- **失败时**：不改列表、不留半截数据、不崩溃；`ChatRepository` 记 `Log.w("SimpleChat/Duplicate", ...)`，`HistoryViewModel` 也记一条（带 id 上下文）。返回的 `Result.failure` 携带原因（见 §10）。目前**没有**用户可见的错误提示/Toast（见 §11 限制）。
- **文案 key**（`values/strings.xml` / `values-en/strings.xml`）：
  - `action_duplicate_conversation` = `复制对话` / `Duplicate chat`
  - `conversation_copy_suffix` = `（副本）` / `" (Copy)"`（英文用引号包裹以保留前导空格）
  - `conversation_copy_suffix_n` = `（副本 %1$d）` / `" (Copy %1$d)"`（同名冲突时的编号后缀；中英文均为本功能新增）

## 2. 语义总览

副本是**复制那一刻**源会话的一份独立快照；源会话的所有行一个字节都不改。副本的会话行、消息行、压缩摘要行、预设挂载行都是新记录（新 id）；附件文件与全局预设是共享实体（处理方式见 §6、§7）。之后对任一方改标题、发消息、删消息、再压缩、改设预设、改壁纸，都不会影响另一方。

复制在**一个 Room 事务**内完成（`db.withTransaction`）；消息用 `@Insert(ABORT)` 批量写入，任何异常整体回滚。

## 3. 包含 / 不包含

### 3.1 包含

| 数据 | 处理 |
| --- | --- |
| `conversations` 全部列 | `mode` / `provider` / `model` / `systemPrompt` / `memoryEnabled` / `agentSession` 原样复制；`wallpaperOverride` 复制并改写到新壁纸文件（§7）；`id` 新 UUID；`title` 按 §4 规则；`createdAt` / `updatedAt` = now；`pinned = false`、`pinnedAt = null`、`deletedAt = null`。用 `copy(...)` 实现，以后新增的列默认也会被带上。 |
| `messages`（未删除的） | 排除 `trashedAt != null` 或 `isDeletedNode = true` 的行；**其余全部行**（所有分支、所有版本、active 与非 active）都复制。除身份/树位置/回收站标记外**所有列原样保留**：`role`、`content`、`attachments`、`reasoning`、`status`、`errorMessage`、`model`、`excluded`、`thinkingMs`、`ttftMs`、`tps`、`tokens_in`、`tokens_out`、`tokens_cache_hit`、`timeline`、`stopReason`、`imageGeneration`、`imageRequest`、`createdAt`（保留原始写入时间，与 fork 一致）、`versionGroup`（重映射，§5.4）。`id` 换新 UUID；`parentId` / `variantIndex` / `active` 重算（§5）；`trashedAt = null`、`trashOperationId = null`、`isDeletedNode = false`。 |
| `compactions` | 边界 `throughMessageId` 仍被保留的摘要：新 id、`conversationId` 换新、`throughMessageId` 映射到新消息 id，`summary` / `createdAt` / `updatedAt` 原样保留。边界被排除（回收站 / 墓碑）或不存在的摘要：**整条丢弃**（§6）。 |
| `conversation_presets` | 该会话的**全部**挂载行原样复制（新 `conversationId`），保留 `sortOrder`（拼接顺序）与 `enabled`（停用但保留的挂载也带上）。预设本体是全局资产，不复制、不修改。 |
| `attachment_refs` | 为副本消息里出现的落盘附件 `path` 登记新会话的引用行（去重）。内联附件没有 `path`，不登记。 |
| 壁纸文件 | 存在时复制主图 + 重裁原图（`source_*`）+ 裁剪参数（`crop_*`）为**新文件名**，副本的 `wallpaperOverride` 指向新文件（§7）。 |

### 3.2 不包含

| 数据 | 原因 |
| --- | --- |
| `drafts` | 未发送的临时输入；草稿按会话 id 保存且含“新对话”的待用标题，不属于已保存内容。副本的输入框为空。 |
| `favorites` / `favorite_memberships` / `favorite_media` | 用户没有要求复制收藏；收藏是独立于会话的副本，`messageId` 指向源消息。副本消息是新 id，自然没有收藏标记；源会话的收藏不变。 |
| 压缩检查点（`filesDir/compaction/*.json`，进行中的自动压缩临时状态） | 以会话 id 为 key 的可丢弃中间态，且带消息指纹；副本不会接着源会话未完成的压缩跑。已落库的摘要/状态（`compactions` 行）已复制。 |
| 其他内存态 | 正在流式的文本、滚动位置、选中/多选/搜索状态、未提交的编辑框等都不复制；副本从数据库快照重新打开。 |
| 全局设置 / 预设本体 / 壁纸全局设置 | 不属于单个会话；预设仅复制“挂载关系”。 |
| 回收站中的会话 | `deletedAt != null` 的源会话直接拒绝复制（§10），不会从回收站复制出副本。 |
| 被删的消息（`trashedAt != null` / `isDeletedNode = true`） | 用户明确要求“已删除的在回收站的不包含在内”。它们本身不进副本；它们的**未删除后代**要保留（§6）。 |

## 4. 标题与改名规则

1. **首次复制严格** `原标题 + conversation_copy_suffix`：中文 `原标题（副本）`，英文 `原标题 (Copy)`（带前导空格）。不会返回原标题本身，也不剥掉标题里已有的后缀。
2. **占用集合**：事务内读取 `conversations.allTitles()`——**全库所有会话**（含回收站里等待清理的）。因此副本名在全库唯一，不会因为回收站里还有一条同名而撞名。
3. **撞名**：按 `原标题 + conversation_copy_suffix_n(n)` 依次尝试 `n = 2, 3, 4, ...`，取**第一个没被占用**的；结果确定（不依赖集合遍历顺序）。
4. **复制一条副本**：源标题本身已带后缀，所以再复制会叠上去；若叠出来的名字也撞了，再在同标题后编号。
5. **空标题**：`标题 = ""` 时得到 `（副本）` / ` (Copy)`（仍严格遵守“原标题 + 后缀”）。
6. **自动标题**：副本名不属于 `AUTO_TITLES`（`新对话` / `New chat`），所以副本里发第一条消息**不会**触发“用首条消息重新推导标题”，也不会被 AI 标题覆盖；它保留 `原名（副本）`。
7. 标题只在 `conversations` 里唯一性判重，不影响其他表。

| 源标题 | 已占用 | 结果（中） | 结果（英） |
| --- | --- | --- | --- |
| `周末计划` | — | `周末计划（副本）` | `Weekend (Copy)` |
| `周末计划` | `周末计划（副本）` | `周末计划（副本 2）` | `Weekend (Copy 2)` |
| `周末计划` | `（副本）`、`（副本 2）`、`（副本 3）` | `周末计划（副本 4）` | `Weekend (Copy 4)` |
| `周末计划（副本）` | `周末计划（副本）` | `周末计划（副本）（副本）` | `Weekend (Copy) (Copy)` |
| `周末计划（副本）` | 再加 `…（副本）（副本）` | `周末计划（副本）（副本 2）` | `Weekend (Copy) (Copy 2)` |

规则实现：Rust `conversation_duplicate` 的 `unique_duplicate_title(title, taken_titles, suffix, suffix_n)`（后缀模板的数字格式化也在 Rust）；Rust 单测 `title_*` / `copying_a_copy_*` / `english_copy_title_*` 钉住，JVM 侧 `ConversationDuplicatePlannerTest` 通过真实 FFI 再验一遍。Kotlin 只负责从资源取 `conversation_copy_suffix` / `conversation_copy_suffix_n` 模板并传入。

## 5. ID 重映射与树结构

新 id 形态沿用项目现成风格：会话 / 消息 / 压缩摘要 / 壁纸文件都用 `UUID.randomUUID()`（与 `createConversation`、`addSibling`、`addActiveVariant` 一致）。

### 5.1 消息 id / 父链

- 每条保留消息分配一个新 UUID（`sourceToNewId`）。
- `parentId`：取**最近的仍保留祖先**的新 id；没有（原父链全是隐藏节点 / 缺父 / 成环）则为根哨兵 `""`。
- 不会出现指向被排除消息或旧 id 的 `parentId`；`insertImported` 用 `ABORT` 防覆盖。

### 5.2 `variantIndex`

同一新父亲下的保留孩子，按**原树确定性先序遍历**（兄弟按 `variantIndex`、`id`；缺父亲的行按根的孩子处理，成环 / 不可达行按 `(createdAt, id)` 追加）排序，然后从 `0` 连续编号。理由：

- 来自多个被删兄弟的孩子被提升到同一祖先时，原来的 `variantIndex` 会相撞；重排后满足唯一索引 `(conversationId, parentId, variantIndex)`。
- 保留原分支的相对顺序；删除留下的空号被压紧（界面按位置显示 `‹ n/m ›`，不依赖空号）。

### 5.3 `active`

规则（每个新父亲下至多一个 active 孩子）：

1. **当前显示路径优先**：规划器内部用 Rust `chat_core::message_tree::active_path_for_projection` 对源骨架算出“打开时真正显示的那条路径”（与宿主 `loadActivePathImpl` 同一规则，可含中间的隐藏桥节点；不需要宿主另算再传入）。保留节点中，这条路径上的节点按原顺序接任 active；路径上被删的桥消失后，它下面**第一个保留节点**（即路径上的下一个保留节点）接任。
2. **不在当前路径上的分支**：保留各自原来的“选中版本”。若某分支原先选中的是被删的桥节点，则按同一投影规则（active 且可见 → active 且有可见后代 → 可见兜底）落到它下面第一个保留后代上；否则保持原来的 active 孩子（通常唯一）。
3. 兜底：源会话 active 的只有被删节点、没有可见后代时，投影规则会回退到第一个可见兄弟（与原会话显示一致），副本把它设为 active。
4. 某新父亲下没有任何“被选中”的节点可接任（原孩子全是被删节点且都不在 active 桥上），但仍有未删除的孩子：取第一个保留孩子为 active。打开副本时投影的可见兜底本来也会落到它身上，显式设成 active 只是让两者一致、且以后再添加兄弟时不会漂移（示例：`a1` 下只有一个未选中的墓碑 `tomb`，`tomb` 下有未删除的 `u2`；副本里 `u2` 提升到 `a1` 下并成为 active）。

例：`u1 → a1 → u2(已删, active) → a2`，另有 `a1 → a1old`。源显示路径为 `u1, a1, [u2], a2`；副本为 `u1(active) → a1(active) → a2(active)`（`a2` 跨过 `u2` 挂到 `a1`），`a1old` 保留、inactive。

### 5.4 `versionGroup`

`versionGroup` 是“同一组生成版本”的组键（历史上父链被移动后仍能按组删除），通常是某个消息 id，也可能是历史导入的空串或任意旧键。副本里：

- `null` → `null`；空串 → 空串（“无跨父分组”的历史约定，`versionIds` 会退回按 `parentId` 分组）。
- 指向**保留消息** → 换成该消息的新 id。
- 指向**被排除的消息** → 换成该消息最近保留祖先的新 id（没有保留祖先时发一个新组键）。这样不留下指向已不存在消息的组键；原本同组的保留消息仍同组，且它们已被提升到同一新父亲下。
- 认不出来的旧组键 → 本次复制内发一个新组键（同旧键的消息共享同一个新键），不泄漏旧 id。

### 5.5 压缩摘要

- `compactions.id` 新 UUID；`conversationId` 新会话 id；`throughMessageId` 指向新消息 id；`summary` / `createdAt` / `updatedAt` 不变。
- 结果：副本打开后 `validCompaction(path, compaction)` 能命中（单测用 Rust 请求排序的真实规则验证）；`selectCompaction` 在副本 active 路径上的行为与源一致（边界在 active 路径上的摘要照常生效，旧分支的摘要仍保留但不会被选中）。

### 5.6 附件与壁纸引用

- `Attachment.path` **不变**（落盘图片共享同一文件），不是悬空路径；副本额外登记 `attachment_refs(path, newConversationId)`。见 §6。
- `wallpaperOverride` 的 JSON 里 `fileName` 改成新复制的文件名。见 §7。

### 5.7 Rust 规划契约（共享规则 / FFI）

共享规则全部在 `crates/chat-runtime/src/p13_content/conversation_duplicate.rs`（Rust 单测同文件），经 `chat-core-ffi` 导出：

```rust
#[uniffi::export]
pub fn conversation_duplicate_plan(request_json: String) -> Option<String>
```

Kotlin 生成绑定 `conversationDuplicatePlan(requestJson: String): String?`（`bindings/kotlin/com/simplechat/core/chat_core_ffi.kt`）；Swift 走同一 Rust 函数（`bindings/swift/ChatCoreFFI.swift`）。Kotlin `ConversationDuplicatePlanner.plan(...)` 与（未来的）Swift 适配器都只是 JSON 往返 + 映射实体。

请求（camelCase）：

```json
{
  "rows": [{"id", "parentId", "variantIndex", "active", "versionGroup", "trashedAt", "isDeletedNode", "createdAt"}],
  "compactions": [{"id", "throughMessageId"}],
  "title": "原标题",
  "takenTitles": ["原标题", "..."],
  "copySuffix": "（副本）",
  "copySuffixN": "（副本 %1$d）",
  "newMessageIds": ["uuid", "..."],
  "newCompactionIds": ["uuid", "..."],
  "newGroupKeys": ["uuid", "..."]
}
```

响应（camelCase）：`{title, messages:[{sourceId,id,parentId,variantIndex,active,versionGroup}], compactions:[{sourceId,id,throughMessageId}], droppedMessageIds:[...], droppedCompactionIds:[...]}`。

分工边界：

- **Rust（共享，Kotlin/Swift 同一份）**：标题唯一性与编号、后缀模板数字渲染、回收站/墓碑过滤、跨隐藏桥提升、父链 / `variantIndex` / `active` 投影 / `versionGroup` 重映射、成环/孤儿防御、压缩边界重映射与丢弃、输入与 id 池校验（id 冲突/重复/池耗尽 → `None`）。**无时钟、无随机、无文件、无 IO**。
- **Kotlin（平台层）**：读 Room（会话行 / 消息骨架 / 摘要 / 预设挂载 / 附件引用）、生成 UUID 池（`UUID.randomUUID()`）、从资源取本地化后缀模板、调 FFI、写 Room 单事务、复制壁纸文件与失败清理、附件引用保活、日志、`Result`。
- 为什么没有把 `now` 传进 Rust：规划结果不依赖时间（新会话 `createdAt/updatedAt = now`、`pinned/deletedAt` 由 Kotlin 写会话行时设置），传时钟会破坏 Rust 核心“无时钟”约束；`MessageEntity.createdAt` 原样保留。
- 新 id 由宿主池传入而不是 Rust 生成：与 `conversation_fork` 的 `newMessageIds` 同一模式，保持 Rust 核心无随机逻辑，并让单测可注入确定性 id。

## 6. 已删除消息 / 回收站的处理

本应用删消息是**软删除**：`trashedAt` / `trashOperationId` 标记（可恢复）或清成墓碑 `isDeletedNode = 1`（彻底删除），**不重写父链**。所以一条被删消息下面可能还挂着用户看得见的消息（隐藏桥）。

复制时：

- 源会话 `deletedAt != null` → 整个操作失败（`Result.failure`），不复制回收站里的会话。
- 消息 `trashedAt != null` 或 `isDeletedNode = true` → 该行不进副本。
- 该行下面**未删除的后代照常保留**，跨过被删祖先挂到**最近的保留祖先**（没有则根）；`variantIndex` 按 §5.2 重排，`active` 按 §5.3 让“路径上第一个保留后代”接任。
- 结果差异（有意为之）：源会话里被删桥节点的占位行 / 它的版本切换 footer / 被删的旧版本不再出现在副本；从它提升上来的孩子成为其保留祖先的直接变体，仍可在 `‹ n/m ›` 里切换。**所有未删除的分支与版本都还在**。
- 边界消息被排除的压缩摘要整条丢弃，避免留下永远不会生效、或指向不存在消息的 `throughMessageId`（与导入的 `BackupCompaction.restorable` 规则一致：宁可回到全量上下文，也不留无效摘要）。
- 若被删消息没有任何未删除后代：没有东西需要提升，按投影规则落到可见兜底 / 停止。
- 坏数据防御：父 id 缺失的消息挂到根；保留消息之间的父链若有环，按源行顺序把环上先遇到的那条断到根；隐藏节点之间的环在“最近保留祖先”回溯时按无祖先处理。单测覆盖孤儿与环。

## 7. 附件与壁纸

### 7.1 附件存储模型（查证结果）

- `messages.attachments` 是一列 JSON 数组（`Attachment`）：
  - **落盘图片**（新导入 / 生成图）：`path = filesDir/attachments/<uuid>.<ext>`，`data = ""`；文件字节在磁盘上。
  - **内联图片**（老数据 / 用户粘贴）：`path = null`，`data` 是 base64。
  - **文本附件**：内联在 `data`；没有 `path`。
  - **远程引用**（`fileId` / `fileEndpoint` / `fileAccount`）：不落本地字节，账号绑定；原样保留。
- `attachment_refs(path, conversationId)` 只登记落盘图片的“哪个会话用了哪些文件”，用于删会话时决定能不能删文件（见 `AttachmentRefEntity` 注释、`ChatRepositoryFavorites.kt` 的 `deleteConversationsImpl`、`ChatRepositoryEditing.kt` 的 `changeMessageTrashImpl`）。

### 7.2 副本怎么做

- `attachments` JSON **整列原样复制**：
  - 内联图片 base64 / 文本附件 → 随新消息行复制一份（自包含，不依赖文件；代价是数据库里多一份字节）。
  - 落盘图片 → `path` 仍指向**同一个文件**，**不复制字节**（与本应用 fork 的共享模型一致：v9 迁移注释“附件可被多个会话引用（分叉后删除原会话不能丢图）”）。
- 副本为复制消息里的 `path` 登记 `attachment_refs(path, newId)`。删除源会话或副本时，`deleteConversationsImpl` 先删自己会话的 ref 行，再检查 `attachmentRefs.containsPath(path)`、`favoriteMedia.references(path)`、`messages.referencesAttachment(path)`；另一方还引用着就不会删文件。之后在只剩一方时再删，文件才会真正删除。
- 改附件 / 改消息时同样按“引用表 + 消息列”判活（`removeIfUnused` 等），共享文件不会被单方操作误删。
- 源文件本来就缺失时，副本也一样缺失（`path` 原样保留，界面按“原件缺失”处理，不崩）；复制不会凭空造出字节。
- 远程图片引用原样带过去，绑定同一账号配置；换账号/换服务商后不可用的既有行为不变。

### 7.3 壁纸

`wallpaperOverride` 指向 `filesDir/wallpaper/` 下的**会话专属**文件；删会话（`deleteConversationsImpl` 对每个 override 调 `WallpaperFiles.deleteWallpaper`）、改裁（保存新图后删旧图）都会按旧文件名删文件。若副本共用文件名，删/改任一方会弄丢另一方的壁纸，因此：

- 源文件存在时：把主图 `wallpaper_<uuid>.jpg`、重裁原图 `source_<name>`、裁剪参数 `crop_<name>.txt` 复制为 `wallpaper_<newUuid>.jpg` / `source_wallpaper_<newUuid>.jpg` / `crop_wallpaper_<newUuid>.jpg.txt`，并把副本 override 的 `fileName` 改为新名（`WallpaperFiles.duplicateWallpaper`）。
- 源文件全部缺失 / 文件名非法 / override 无法解码：保留原 override 字符串（与源会话的缺失状态一致，不新建文件）。之后编辑副本壁纸会生成新文件名并只删自己的旧名，不会影响源。
- 全局壁纸（override 为 null）不属会话内容：副本仍为 null，继续跟随全局。

## 8. 列表位置与统计口径

- 新会话 `createdAt = updatedAt = now`、`pinned = false` → 排在 Today 顶部（置顶会话仍在最上面）。置顶分组展开/收起、Today 分组由现有 `HistoryGrouping` 自动处理。
- 消息保留原始 `createdAt`（“这些话是什么时候写的”不失真，同 fork）；会话时间戳是复制时刻。
- **全局用量**（设置 → 用量与余额）按所有 `role='assistant' AND tokens_in IS NOT NULL` 的消息求和。副本的用量列原样保留，所以会被再计一次——与 fork / 导入历史的行为一致（它们是真实发生过的请求记录）。这是有意保留“所有原有内容”的代价，不是单独为复制引入的口径。
- 搜索：副本消息可被搜索命中（新会话、新消息 id）；标题也进搜索。

## 9. 原子性、文件与性能

- **事务**：读源会话 / 消息骨架 / 压缩 / 预设、复制壁纸文件、写会话行、批量插消息、写压缩 / 预设挂载 / 附件引用全部在同一个 `db.withTransaction` 里。消息用 `insertImported`（`ABORT`）按 32 条一批；任何失败整体回滚。
- **壁纸文件**：在事务内、写会话行前复制；若事务失败或协程被取消，`releaseUncommittedWallpapers` 在 `NonCancellable` 里先确认新会话行**确实没落库**再删新文件（极小概率“提交瞬间被取消”时不会误删已提交副本的壁纸）。
- **附件**：不新建文件，所以无需清理；新登记行随事务回滚消失。
- **读**：`getLightFor` 一次读全部骨架；`loadMessagesByIds` 按 400 个 id 分块读**保留消息**正文，遇 `SQLiteBlobTooBigException` 自动走 `readMessageForExport` 的字节切片兜底（与打开会话 / 导出相同）；被排除的消息不读正文。
- **写**：新 UUID 冲突概率可忽略，`ABORT` 兜底；`conversation_presets` 一次性 `upsertAll`；压缩摘要逐条 `upsert`（条数很少）。
- **并发**：Room 的事务串行执行；标题占用集合在事务内读取，两次并发复制不会拿到同一个副本名。单次复制期间持有数据库写事务，大对话会持续一段时间（无进度条）。
- **内存**：一次性在内存里保留源会话的保留消息正文 + 副本实体，量级 ≈ 会话大小。超大（如几百 MB 内联附件的历史）对话复制可能内存吃紧；本实现的导入链路有流式写入，而复制暂未流式化（见 §11）。

## 10. 失败路径

`duplicateConversation` 永不向调用方抛异常（`CancellationException` 会清理后原样重抛，交给结构化并发），返回 `Result<String>`：

| 情况 | 结果 |
| --- | --- |
| 源会话不存在（已被彻底删除 / id 错误） | `Result.failure(DuplicateConversationException("Source conversation not found: ..."))`，无写入 |
| 源会话在回收站（`deletedAt != null`，含刚被并发移入回收站） | `Result.failure(DuplicateConversationException("Source conversation is in trash: ..."))`，无写入 |
| 骨架读到的保留消息正文缺失 / 新 id 冲突 / 标题候选耗尽 / 磁盘写满 / Room 异常 | 事务回滚；`Result.failure(<原异常>)`；日志 `SimpleChat/Duplicate` |
| 壁纸复制失败 | 异常上抛，事务回滚；已复制的新壁纸文件被清理；`Result.failure` |
| 协程被取消 | 回滚 + 清理未提交壁纸 + 重新抛出 `CancellationException`（`HistoryViewModel` 随 `viewModelScope` 取消，不当作失败日志） |

失败时列表不变、源会话不变；没有半截副本。

## 11. 已知限制 / 未覆盖

1. **没有用户可见的失败提示**：目前只写日志（与用户“复制”预期不符时用户只会看到列表没变化）。若需要 Toast/Snackbar，应在后续接入 `HistoryViewModel` 的一次性事件通道。
2. **没有进度与取消入口**：大对话复制是一次性事务，期间无进度反馈；只能随 ViewModel 作用域取消。
3. **非流式**：保留消息全部读入内存后再写；极大对话（尤其大量内联 base64 的老数据）有内存风险，未做流式分批读写（导入链路有流式，复制没有）。
4. **`status = STREAMING` 的消息原样复制**：源里若有上次中断遗留的流式行，副本也先带着该状态；打开副本时会由既有 `resolveDanglingStreams` 判为 `STOPPED`（与打开源会话一致）。不修改源行。
5. **复制副本会叠后缀**：`X（副本）（副本）`，按“原标题 + 后缀”的严格规则实现；不会自动识别并改写为 `X（副本 2）`。
6. **被删桥节点的占位/其变体入口不保留**：副本里只剩其未删除后代（被提升）。这是“已删除内容不包含”的直接结果。
7. **收藏、草稿、压缩检查点不复制**（§3.2）；全局用量会重复计入副本的 token（§8）。
8. **大壁纸 / 附件共享**：落盘图片是共享文件（不是独立副本）；若用户手动清理 `filesDir/attachments/` 或在系统层面清数据，两个会话会同时缺图。壁纸是独立文件（复制），附件是共享文件（引用保活）——两者策略不同是有意的（附件有 `attachment_refs` 机制，壁纸没有引用表）。
9. **`versionGroup` 是组键不是外键**：指向被排除消息的键会归并到最近保留祖先的新 id；未知旧键发新键。极端手工数据里若不同逻辑组共享同一个旧键，副本里仍共享新键（与源语义一致）。
10. **规则在 Rust、IO 在宿主**（架构说明，不是遗留项）：共享规则（标题/过滤/父链/active/versionGroup/压缩边界）在 `crates/chat-runtime/src/p13_content/conversation_duplicate.rs`，经 UniFFI 导出；Kotlin/Swift 只做 JSON 适配与平台 IO。新增 / 修改规则时改 Rust 并重新生成 bindings（`scripts/gen-bindings.sh`），不要在 Kotlin 里加第二份实现；Kotlin 适配器没有规则 fallback，Rust 返回 `None` 即失败。
11. **`agentSession` 原样复制**：副本沿用源会话冻结的工具契约（provider/model/apiStyle/已启用工具集合/创建时间）。这是“所有原有内容”的一部分；若产品希望副本按“新建会话”重新冻结工具，需要另行定义（当前未做）。
12. **未在本代理内做的验证**：不操作真机/模拟器。Room 事务写入、附件文件保活删除、壁纸复制/清理、实际长按菜单与列表刷新由 lead 的全量测试与模拟器验收覆盖（见 §12 建议用例）。

## 12. 验证

### 12.1 自动化（本代理已加）

**Rust 单测 — 共享规则本体**（`crates/chat-runtime/src/p13_content/conversation_duplicate.rs` 内 `mod tests`，17 条）：

- 标题：首次复制严格 `原标题+后缀`（原标题空 / 未被占用也不返回原标题）；中文 / 英文（前导空格）；撞名编号、跳号、取最小空位；回收站同名占位；复制副本叠后缀；空标题。
- 过滤与父链：`trashedAt` / `isDeletedNode` 被排除；未删除分支 / 版本全部保留；跨被删桥挂到最近保留祖先；同一祖先下多个隐藏兄弟的孩子提升后 `variantIndex` 连续不撞；孤儿挂根；保留消息成环确定断开；`droppedMessageIds`。
- active：用 Rust `active_path_for_projection` 的显示路径接管；被删 active 桥无可见后代时回退第一个可见兄弟；有可见后代时由第一个保留后代接任；非当前路径分支保留自身选中版本；被删桥下的保留孩子兜底为 active；每个新父亲至多一个 active。
- `versionGroup`：保留消息 id → 新 id；空串保持；被排除消息 → 最近保留祖先的新 id；无保留祖先 / 未知键 → 新组键且同组仍同组；无悬空旧 id。
- 压缩摘要：保留边界 → 新 id + 新 `throughMessageId`；被排除 / 缺失边界 → 丢弃并进 `droppedCompactionIds`；用真实 `crate::request_ordering`（`validCompaction`）验证副本 active 路径能命中新边界、旧边界不命中；旧分支摘要保留但不被选中；全删会话复制为空会话。
- 输入校验：坏 JSON、行 id 为空/重复、新消息 id 池不足/重复/与源 id 冲突、组键池不足 → `None`（不产生半截计划）。

**Rust FFI 导出测试**（`crates/chat-core-ffi/src/p13_content.rs` 的 `conversation_duplicate_plan_wires_json_and_null_semantics`，1 条）：真实导出函数的 JSON 往返、字段映射与 `None` 语义。

**JVM 契约 / 适配测试**（`app/src/test/java/com/simplechat/app/data/ConversationDuplicatePlannerTest.kt`，19 条，经 UniFFI 真实调用 Rust）：

- 上面的标题 / 过滤 / 父链 / active / versionGroup / 压缩摘要场景再用真实 `conversationDuplicatePlan` 走一遍（保证 Kotlin 请求 JSON、UUID 池顺序、响应映射与 Rust 规则一致）；含 `validCompaction` 命中用例。
- 平台映射：`ConversationEntity.duplicateFor` 保留全部元数据列并重置 id / 标题 / 时间戳 / 置顶 / 回收站 / 壁纸；`MessageEntity.duplicateFor` 保留全部内容与用量列、清回收站标识；`duplicateAttachmentRefPaths` 只登记落盘路径并去重（内联图片 / 文本 / 坏 JSON 不登记）。

```powershell
cargo test -p chat-runtime conversation_duplicate
cargo test -p chat-core-ffi conversation_duplicate

$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:compileDebugKotlin
.\gradlew.bat :android-app:testDebugUnitTest --tests "com.simplechat.app.data.ConversationDuplicatePlannerTest"

# 绑定（Windows 上需 Git Bash；WSL 的 bash 里没有 cargo）
& 'C:\Program Files\Git\bin\bash.exe' scripts/gen-bindings.sh --check
```

### 12.2 设备 / 模拟器建议验收（lead）

1. 长按一个含分支、reasoning/timeline、图片附件、压缩摘要的会话 → 复制对话：菜单第一项出现；列表 Today 顶部出现 `原标题（副本）`；不打开新会话。
2. 打开副本：消息、分支切换（`‹ n/m ›`）、图片、思考、时间线、用量、压缩边界线 / 摘要、自动压缩状态（上下文面板）与源一致；再发消息走副本自己的压缩状态。
3. 再复制一次：`原标题（副本 2）`；复制副本：`原标题（副本）（副本）`。
4. 删除一条消息后再复制：副本不含该消息；其未删除的后代仍在；压缩摘要若盖住被删消息则不出现（退回全量上下文）。
5. 把源会话移入回收站 / 彻底删除：副本仍完整；图片仍能显示（`attachment_refs` 保活）；副本的壁纸仍在（独立文件）。
6. 给源会话设置壁纸后复制：副本有同样壁纸；改副本壁纸 / 删除副本后源壁纸不变，反之亦然。
7. 源会话在回收站时（理论上列表不可见；可用并发/旧菜单触发）复制：列表不新增、不崩、日志有 `SimpleChat/Duplicate`。
8. 副本的收藏为空、输入框草稿为空；源会话收藏 / 草稿不变。

### 12.3 本代理实际执行结果

- Rust：`cargo test -p chat-runtime conversation_duplicate` → **17 passed, 0 failed**；`cargo test -p chat-core-ffi conversation_duplicate` → **1 passed, 0 failed**（另有 0-test 汇总行由其它过滤产生）；整个 `chat-core-ffi` 测试集 **61 + 8 passed, 0 failed**。
- JVM（Kotlin 适配器经 FFI）：`.\gradlew.bat :android-app:testDebugUnitTest --tests "com.simplechat.app.data.ConversationDuplicatePlannerTest" --tests "com.simplechat.app.ui.history.*"` → `BUILD SUCCESSFUL`；`TEST-com.simplechat.app.data.ConversationDuplicatePlannerTest.xml`：**19 tests, 0 failures, 0 errors, 0 skipped**；history 5 个 suite（DrawerFooterTint 4 / HistoryGrouping 27 / HistorySearchController 69 / PinnedGroupControls 4 / SearchSnippet 10）同轮全绿，确认 drawer-ui 的菜单/接线与 ViewModel 集成无回归。
- `.\gradlew.bat :android-app:compileDebugKotlin` 与 `:android-app:compileDebugAndroidTestKotlin` → `BUILD SUCCESSFUL`。
- 绑定：Git Bash 下 `scripts/gen-bindings.sh` 重新生成 → `scripts/gen-bindings.sh --check` → **`BINDINGS_UP_TO_DATE`**。`bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` 含 `conversationDuplicatePlan`，`ChatCoreFFI.swift` / `ChatCoreFFIFFI.h` 同步；diff 为纯增量（kotlin +99 / swift +71 / header +44，0 行删除），同时包含并行 chatbox-import 的 3 个导出。
- 并行开发期间遇到的其他代理文件编译错误 / Gradle 并发缓存冲突均为瞬时，与本功能无关；以上为最终状态（以 lead 复跑为准）。
- 未运行真机 / 模拟器 / Room 设备测试（按分工）；`DataIntegrityRegression` 等设备回归由 lead 全量执行。
- 独立复跑（chatbox-import 在同一最终工作树 / 绑定上验证并回报）：`cargo test -p chat-runtime --lib` **363 passed**（含本功能 17 条）、`cargo test -p chat-core-ffi --lib` **61 passed**、`gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`、`compileDebugKotlin` + `compileDebugAndroidTestKotlin` 成功；其 ChatboxV3 / 旧备份导入回归全绿。

## 13. 代码位置

| 文件 | 内容 |
| --- | --- |
| `crates/chat-runtime/src/p13_content/conversation_duplicate.rs` | **共享规则本体**：过滤 / 提升 / 父链 / variantIndex / active 投影 / versionGroup / 压缩边界 / 标题唯一性 + 17 条 Rust 单测。 |
| `crates/chat-runtime/src/p13_content/mod.rs` | `pub mod conversation_duplicate;`。 |
| `crates/chat-core-ffi/src/p13_content.rs` | UniFFI 导出 `conversation_duplicate_plan(request_json: String) -> Option<String>` + FFI 测试。 |
| `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt`、`bindings/swift/ChatCoreFFI.swift`、`bindings/swift/ChatCoreFFIFFI.h` | 重新生成的绑定，含 `conversationDuplicatePlan(requestJson: String): String?`（Kotlin / Swift 同名）与并行 chatbox-import 的导出。 |
| `app/src/main/java/com/simplechat/app/data/ConversationDuplicatePlanner.kt` | **FFI 适配器**（请求 JSON / UUID 池 / 响应映射）、`ConversationEntity.duplicateFor`、`MessageEntity.duplicateFor`、`duplicateAttachmentRefPaths`；无规则 fallback。 |
| `app/src/main/java/com/simplechat/app/data/ChatRepositoryParts/ChatRepositoryDuplicate.kt` | `duplicateConversationImpl`：单事务读取、复制、写入、壁纸文件复制与失败清理、日志。 |
| `app/src/main/java/com/simplechat/app/data/ChatRepository.kt` | 公开入口 `duplicateConversation(id): Result<String>`。 |
| `app/src/main/java/com/simplechat/app/data/WallpaperFiles.kt` | `duplicateWallpaper(context, name)`：复制主图 / 重裁原图 / 裁剪参数为新文件名。 |
| `app/src/main/java/com/simplechat/app/ui/history/HistoryViewModel.kt` | `duplicate(id)`：`viewModelScope.launch` + 失败日志。 |
| `app/src/main/java/com/simplechat/app/ui/RootScreen.kt` | `HistoryDrawerContent(onDuplicate = { historyViewModel.duplicate(it.id) })`。 |
| `app/src/main/res/values/strings.xml`、`values-en/strings.xml` | `action_duplicate_conversation`、`conversation_copy_suffix`、`conversation_copy_suffix_n`。 |
| `app/src/test/java/com/simplechat/app/data/ConversationDuplicatePlannerTest.kt` | JVM 契约 / 接线测试（真实 FFI + 实体映射 + 附件路径 + validCompaction）。 |
| `HistoryDrawer.kt` / `HistoryDrawerParts1.kt`（drawer-ui） | 长按菜单第一项“复制对话”、`onDuplicate` 参数逐层传递、图标与菜单顺序。 |

未改 schema / 迁移 / DAO：本功能只读现有表与列，不需要数据库版本升级。FFI 新增 1 个导出并已重新生成 Kotlin/Swift 绑定。
