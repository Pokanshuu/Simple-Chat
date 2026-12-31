# Chatbox 新版备份（V3）适配说明

本文记录 SimpleChat 导入 Chatbox 备份的格式证据、映射规则、未覆盖字段与验证方式。  
结论：**Chatbox 当前默认导出已从 V2 ZIP 改为 V3 ZIP（`formatVersion: 3`、`layout: "rows"`）**，不是单个 JSON；本仓库新增 V3 解析，同时保留 V2、自有备份、DeepSeek 备份的既有路径。

## 1. 上游来源

- 仓库：[ChatBoxAI/ChatBox](https://github.com/ChatBoxAI/ChatBox)
- 调研时 `main`：`ca9f5083f3afb19fc09641c5935fc18e9392c0d7`（`chore: release v1.25.3`，2026-12-30）
- 调研日期：2026-12-31
- 获取方式：`git clone --depth 1 --filter=blob:none --sparse https://github.com/ChatBoxAI/ChatBox artifacts/tmp/chatbox-upstream`，再 `git sparse-checkout add` 对应目录。上游源码只用于核对格式，不进入本仓库提交（`artifacts/tmp` 为本地临时目录）。
- 上游公开说明：[docs/technical/data-backup.md](https://github.com/ChatBoxAI/ChatBox/blob/ca9f5083f3afb19fc09641c5935fc18e9392c0d7/docs/technical/data-backup.md)（写明“默认导出 V3；V2/V1 位于旧版本导出区域”，以及 V3 的归档结构、容量和恢复语义）。

主要证据文件（均在上面的 commit 下）：

| 文件 | 用途 |
| --- | --- |
| `packages/chatbox-core/src/backup-v3/types.ts` | `BackupManifest`、行记录类型、资源/警告记录、容量预算 |
| `packages/chatbox-core/src/backup-v3/layout.ts` | ZIP 路径规则、`sessions/<id>.jsonl`、`resources/NNNNNN.ext`、配置 JSON 投影 |
| `packages/chatbox-core/src/backup-v3/schema.ts` | manifest / session / thread / message / resource 的严格 schema |
| `packages/chatbox-core/src/backup-v3/archive.ts` | V3 导出与导入的实际读写顺序、附件先落盘再写会话的提交语义 |
| `packages/chatbox-core/src/backup-v3/records.ts` | 记录顺序、ID 去重、引用校验 |
| `packages/chatbox-core/src/backup-import/index.ts` | 按文件内容识别 V1 JSON / V2 ZIP / V3 ZIP 的入口 |
| `packages/chatbox-core/src/backup-export/index.ts` | 当前导出入口（默认 V3，可显式 V2/V1） |
| `src/shared/types/session.ts` | `MessageSchema`、`MessageContentPartSchema`、`SessionHeaderSchema`、`SessionThreadSchema` |
| `packages/chatbox-core/src/domain/settings/settings-schema.ts` | `SessionSettingsSchema`（`provider`、`modelId` 等） |
| `packages/chatbox-core/src/resources/index.ts` | 消息/会话头/配置引用的资源 key 收集规则 |
| `packages/chatbox-core/src/testing/fixtures/published-backups/README.md` | 上游官方 V1/V2 脱敏夹具说明（V2 仍受支持） |

上游当前提供的是 **V1 JSON、V2 ZIP、V3 ZIP** 三种导出；`inspectBackup` 依据文件内容（是否 ZIP、manifest 的 `formatVersion`）识别，而不是扩展名。

## 2. V3 ZIP 结构（当前默认）

经典 ZIP（非 ZIP64），目录项为：

```text
manifest.json
settings.json                # 可选：仅在导出时选中 settings
copilots.json                # 可选：仅在选中 copilots
session-settings.json        # 可选：共享配置 KV（会话设置/文件夹/记忆等）
sessions/<URL 编码的会话 id>.jsonl
resources.jsonl              # 资源索引，每行一条 resource 记录
resources/000000.png         # 按索引中的 MIME 取后缀，附件原始字节
...
warnings.jsonl               # 可选
complete.json
```

### 2.1 manifest

```json
{
  "format": "chatbox-backup",
  "formatVersion": 3,
  "layout": "rows",
  "archiveId": "…",
  "createdAt": "2026-12-30T12:00:00.000Z",
  "producer": "Chatbox …",
  "selection": { "sessions": true, "settings": true, "copilots": true, "credentials": false }
}
```

`formatVersion` 与 `layout` 都是严格枚举（3 / `"rows"`）。上游对 manifest 字段有严格校验；本仓库导入器对未识别字段更宽容，避免小版本扩展导致整包失败。

### 2.2 会话 JSONL（`layout: rows`）

每个 `sessions/<id>.jsonl` 保存**完整行**，每行一个 JSON 对象，普通行记录是：

- 会话头：`{"type":"session","session":{…},"meta":{"sortOrder":0,"createdAt":900}}`
  - `session`：`id`、`type`（chat/picture/guide）、`name`、`folderId`、`picUrl`、`starred`、`hidden`、`archivedAt`、`copilotId`、`assistantAvatarKey`、`assistantName`、`backgroundImage`、`settings`、`activeThreadId` 等。
- 线程：`{"type":"thread","thread":{"sessionId","threadId","threadOrder","name","createdAt","rootMessageId","compactionPoints","sessionPromptContextSnapshot"}}`
  - `threadOrder: -1` 通常是当前线程；当前线程以会话头的 `activeThreadId` 为准。
- 消息：`{"type":"message","message":{…}}`
  - 行字段：`sessionId`、`threadId`、`messageId`、`parentMessageId`、`activeChildId`、`siblingOrder`、`kind`（`message`/`summary`）、`createdAt`、`updatedAt`、`branchId`，以及可选的 fork 字段。
  - 正文在 `message` 子对象里，遵循 `MessageSchema`：`id`、`role`（system/user/assistant/tool）、`contentParts`、`files`、`links`、`modelId`、`model`、`aiProvider`、`aiProviderName`、`timestamp` 等。
  - `contentParts` 常见类型：`text`（`text`）、`reasoning`（`text`）、`image`（`storageKey`，远程图可能只有 `url`）、`tool-call`、`info` 等。**正文与思考不保证写在顶层 `content` / `reasoningContent`**（后者已标记 deprecated）。
  - 附件/引用图片的 `storageKey` 与 `resources.jsonl` 的 `resourceId` 对应。

示例（节选，完整最小样本见第 6 节）：

```json
{"type":"session","session":{"id":"s1","name":"灯塔与雾","activeThreadId":"s1-t1","settings":{"provider":"deepseek","modelId":"deepseek-chat"}},"meta":{"sortOrder":0,"createdAt":900}}
{"type":"thread","thread":{"sessionId":"s1","threadId":"s1-t1","threadOrder":-1,"name":null,"createdAt":900,"rootMessageId":"m0","compactionPoints":[]}}
{"type":"message","message":{"sessionId":"s1","threadId":"s1-t1","messageId":"m2","parentMessageId":"m1","activeChildId":"m3","siblingOrder":0,"kind":"message","createdAt":2000,"updatedAt":2000,"branchId":null,"message":{"id":"m2","role":"assistant","contentParts":[{"type":"reasoning","text":"先确定意象"},{"type":"text","text":"海雾漫上灯塔。"}]}}}
```

### 2.3 资源与配置

- `resources.jsonl` 每行：`{"type":"resource","resourceId":"picture:…","path":"resources/000000.png","mimeType":"image/png","contentType":"binary","size":68}`。
  - `resourceId` 就是 attachment 的 `storageKey`。V3 **没有** V2 的 `originalStorageKeys` 映射，也没有 `manifest.resources` 数组。
- `settings.json`：设置对象。
- `copilots.json`：Copilot 数组（V2 在 `manifest.data.copilots`）。
- `session-settings.json`：共享 KV，键包括 `chat-session-settings`、`picture-session-settings`、`session-folders`、`agent-soul`、`agent-memories`、`copilot-memories`、`copilot-memory-owners`、`copilot-memory-state-tokens`、`token-usage`。
- `complete.json`：`archiveId` 与计数/字节参考值；上游文档明确说明行数、字节数等**仅供参考**，编辑备份后不必同步。本仓库不使用它做正确性判断。
- `warnings.jsonl`：可选的导出/可移植性警告，非业务数据。

## 3. 旧格式（V2）与新格式（V3）对照

| 维度 | V2（Chatbox 1.23.x，本仓库原有支持） | V3（当前默认） |
| --- | --- | --- |
| 容器 | ZIP | ZIP（经典 ZIP，不支持 ZIP64） |
| manifest | `formatVersion: 2`，带 `sessions`、`resources`、`data` 等 | `formatVersion: 3`、`layout: "rows"`，只有选择范围等元数据 |
| 会话位置 | `sessions/<安全路径>/session.json` | `sessions/<URL 编码 id>.jsonl` |
| 会话内容 | 一个完整 JSON：`messages`、`threads`、`messageForksHash`… | 行记录：`session` / `thread` / `message` 逐行保存 |
| 当前线程 | `session.messages` | 按 `activeThreadId` 选线程，再按 `rootMessageId` + `activeChildId` 走当前分支 |
| 分支 | session 内 `messageForksHash` / 消息 fork 字段 | 每个消息行的 `parentMessageId`、`activeChildId`、`siblingOrder`、`branchId` + 历史 thread 行 |
| 图片/附件 | `manifest.resources[]`，经 `originalStorageKeys` 找回 `storageKey` | `message` 的 `contentParts[type=image].storageKey` / `files[].storageKey`；`resources.jsonl` 给 `resourceId → path/mimeType` |
| 附件字节 | `resources/…`（每个会话目录下） | 扁平 `resources/000000.ext` |
| Copilot | `manifest.data.copilots` | 独立 `copilots.json` |
| 设置/记忆 | manifest 引用的 `settings.json` 等（旧导入器未映射） | 独立 `settings.json` / `session-settings.json`（本导入器未映射） |
| 单文件 JSON | 旧版本可能存在解开的单文件形态；本仓库保留 `sessions` 数组的兼容分支 | 官方只发 ZIP；仅有 manifest 的单文件会明确报错 |

上游 V1（`configVersion: 15` 的 JSON 键值对象，含 `chat-sessions-list`、`session:<id>`）在本次改动前就不在本仓库支持范围内；本次没有把它作为“新版”加入。V2 及已有单文件分支保持原行为。

## 4. SimpleChat 的映射规则

入口：`ExternalBackup` 读 `manifest.json` 后调用 Rust `chatboxPlanArchive`（输入 manifest + 非目录 ZIP 条目名）。`mode` 由 `layout == "rows"` 或 `formatVersion >= 3` 决定（`"v3"` / `"v2"`），`supported` 要求 `formatVersion == 3 && layout == "rows"`；V3 走 `ChatboxV3.parse`，其余走 V2 映射。**P0-4 后所有格式/布局/资源/映射规则都在 Rust，Kotlin 只做 ZIP/图片 IO、本地化兜底标题、`Backup*` 模型组装与错误文案**；Android 与 iOS 共用同一组 UniFFI 函数（`failures` 的 UNREADABLE/EMPTY 归类仍是宿主导入报告模型，见 §4.3）。源码：

- `crates/chat-runtime/src/p13_content/chatbox_archive.rs`（P0-4：manifest 路由/版本与 layout 标签、ZIP 条目归类、V3 会话入口与百分号解码 hint、资源路径解析）
- `crates/chat-runtime/src/p13_content/chatbox_backup_v3.rs`（线程树、分支、system、正文/思考、图片 key、标题、`createdAt`/`updatedAt`/`pinnedAt`、Copilot 规则）
- `crates/chat-runtime/src/p13_content/chatbox_backup.rs`（V2 字段；P0-4：`plan_session` 映射树、MD5/name-UUID、时间/标题兜底、缺失图片计数）
- `crates/chat-runtime/src/p13_content/chatbox_backup_v3_tests.rs`、`chatbox_backup_tests.rs`（Rust 单测；archive 的测试在 `chatbox_archive.rs` 内）
- `crates/chat-core-ffi/src/p13_content.rs`（V2 旧 3 导出 + V3 3 导出 + P0-4 的 `chatboxPlanArchive` / `chatboxPlanSession` / `chatboxResolveResources`）
- `bindings/kotlin/…/chat_core_ffi.kt`、`bindings/swift/ChatCoreFFI.swift`（由脚本生成，勿手改）
- `app/src/main/java/com/simplechat/app/data/import/ChatboxV3.kt`（ZIP/JSONL/图片 IO、`ChatboxArchivePlan` 解码、`BackupConversation` 组装）
- `app/src/main/java/com/simplechat/app/data/import/ExternalBackupParsing.kt`（V2 映射计划解码、资源解析调用、附件与 `Backup*` 模型映射）
- `app/src/main/java/com/simplechat/app/data/import/ExternalBackup.kt`（来源识别、自有归档/DeepSeek 分支、错误文案、V2/V3 路由接线）
- 文案：`app/src/main/res/values/strings_chatbox_import.xml`、`values-en/strings_chatbox_import.xml`

UniFFI 导出（Kotlin 名称去掉下划线并转小驼峰；Swift 同名）：

| Rust 导出 | Kotlin / Swift | 输入 → 输出 |
| --- | --- | --- |
| `chatbox_plan_archive` | `chatboxPlanArchive` | `{manifest, entries:[非目录条目名]}` → `{format, mode:"v3"\|"v2", supported, formatVersion, formatVersionLabel, layout, layoutLabel, sessions:[{entry,hintId}], v2Sessions:[...], entries:{manifest,resources,copilots,settings,sessionSettings,complete,warnings}, resourceEntries, unknownEntries}` |
| `chatbox_plan_session` | `chatboxPlanSession` | V2 会话 JSON + `availableImageKeys` JSON 数组 + `now` → V3 同构映射树（`id`/`parentId`/`variantIndex`/`active`/`role`/`content`/`reasoning`/`imageKeys`/`createdAt` + 会话 `name`/`title`/`createdAt`/`updatedAt`/`missingImageCount`）；非法会话/非对象根/非法 available 列表返回 `None` |
| `chatbox_resolve_resources` | `chatboxResolveResources` | `{entries:[...], resources:[{id,path}]}` → `{resolved:{id:{entry,matchedBy}}}`；`matchedBy` ∈ `exact` / `normalized` / `suffix` / `caseInsensitive` / `normalizedCaseInsensitive` / `suffixCaseInsensitive` 或 null |
| `chatbox_v3_index_resources` | `chatboxV3IndexResources` | `resources.jsonl` 文本 → `resourceId -> {path, mime}` JSON（非法行跳过，重复 key 保留第一条） |
| `chatbox_v3_parse_session` | `chatboxV3ParseSession` | 会话 JSONL + 资源索引 JSON + 文件名兜底 id（由 `chatboxPlanArchive` 解码）+ `now` → 会话/消息 plan JSON（`createdAt` 已按 meta→最早消息兜底、`pinnedAt` 已按 starred→updatedAt 计算）；非法 JSONL 或缺少 session 头返回 `None` |
| `chatbox_v3_parse_copilots` | `chatboxV3ParseCopilots` | `copilots.json` → 预设 JSON（复用 V2 规则，非法输入返回 `[]`） |
| `chatbox_parse_session`（旧，保留兼容） | `chatboxParseSession` | V2 旧扁平 plan（原始可空 `id`、`index`、`timestamp`）——签名/语义不变，供旧调用与规则单测；Kotlin 生产路径已改用 `chatboxPlanSession` |

`chatboxPlanArchive` 的条目归类：根级 `manifest.json` / `settings.json` / `copilots.json` / `session-settings.json` / `resources.jsonl` / `complete.json` / `warnings.jsonl`；`resources/` 前缀为非目录二进制资源；V3 会话为 `sessions/<单段>.jsonl`（禁止子目录），`hintId` = 文件名去掉前缀/后缀后按 URL 百分号解码（非法 `%` 整条按 null；`+` 保持字面量；非法 UTF-8 按 U+FFFD 替换；解码后为空 → null）；V2 会话为 `sessions/**/*.json`；目录条目（以 `/` 结尾）与其它文件分别归入忽略/`unknownEntries`。`mode`/`supported`/两个 label 与旧 Kotlin `ChatboxV3.matches` 和 version/layout gate 完全同义（`err_chatbox_backup_unsupported` 参数即 `formatVersionLabel` / `layoutLabel`，缺失为 `"?"`）。

### 4.1 已映射

| V3 来源 | 落到的模型 | 说明 |
| --- | --- | --- |
| `session.id` / `name` | `BackupConversation.id` / `title` | `id` 缺失/空白时用 `sessions/<文件名>` 百分号解码后的 hint（Rust `chatboxPlanArchive`）；`name` 去空白后为空时 `plan.title=null`，宿主取本地化兜底标题（`ImportNaming.conversationFallbackTitle`） |
| `session.settings.provider` | `provider` | 转大写；缺失时用首条 assistant 的 `aiProvider`；再缺省 `DEEPSEEK`（与 V2 一致） |
| `session.settings.modelId` | `model` | 缺失时用首条 assistant 的 `modelId`/`model` |
| `session.starred` | `pinned` / `pinnedAt` | `starred=true` 时 `pinned=true`、Rust 给出 `pinnedAt=updatedAt`（V2 不映射该字段，V3 增加） |
| `session` 的 `meta.createdAt` | `createdAt` | Rust 解析：`meta.createdAt` 优先，缺失时取保留消息最早 `createdAt`；`updatedAt` 取消息最大 `createdAt` 与 meta 的较大值 |
| `role=system` 消息 | `systemPrompt` | 多段按出现顺序用 `\n\n` 拼接；不进入消息流（与 V2 一致） |
| `role=user/assistant` 消息 | `BackupMessage` | `contentParts[type=text]` 以 `\n\n` 拼接；`role=tool` 不导入 |
| `contentParts[type=reasoning]` | `reasoning` | 多段 `\n\n` 拼接；兼容旧数据里的 `reasoningContent` 兜底 |
| 消息行的 `messageId` / `parentMessageId` / `siblingOrder` | `id` / `parentId` / `variantIndex` | 同父兄弟按 `(siblingOrder, 原始行序)` 编号；`id` 全局去重，保留第一条 |
| `activeThreadId` + `activeChildId` | `active` | 当前线程从 `rootMessageId` 沿 `activeChildId` 走；`activeChildId` 缺失/无效时退回该父节点下最后一条子消息（与 DeepSeek 的“默认最新子消息”一致） |
| 历史线程 | 同一会话的根级变体 | 当前线程优先排在根级第 0 个；其他线程的主根作为根级变体，其选中路径也标记 `active`。切到根级变体即可看到对应线程 |
| 图片 `storageKey`（`contentParts[type=image]`，以及 `files[]` 中可判定为图片的项） | `Attachments` | 按 `resources.jsonl` 找 ZIP 内文件，按内容校正 MIME，沿用原有 `buildImageAttachment`（落盘或内联） |
| `copilots.json` | `BackupPreset` | 复用 Rust 的 V2 Copilot→预设规则（`chatbox-<id>`、`prompt`/`description`、`sortOrder`） |
| `kind=summary` 且有正文的消息 | 普通 assistant 消息 | 不单独还原为压缩摘要；`compactionPoints` 忽略 |

补充：

- **断链修复**：system / tool / `kind=summary` 的空正文 / 空 assistant 占位等不导入的节点被移除后，子消息挂到最近的保留祖先（没有则成为根），避免出现“父消息不存在”的断链。
- **空消息**：role 为 user/assistant 且正文、思考、`imageKeys` 都为空的消息不导入。
- **纯图片消息**：只要消息里有图片 key 就保留；`resources.jsonl` 缺失或资源条目缺失时，图片计入 `droppedImages`，正文仍导入（与旧导入器“图片丢失计数、正文保留”的语义一致）。
- **V3 会话内的多线程**：SimpleChat 没有 thread 实体，因此合并为同一会话的根级变体；这是有损映射（线程名、`threadOrder`、线程级压缩点不保留），但消息和分支不丢。
- **单文件 / 版本错误**：
  - 只有 `manifest.json`（或解开的单文件）会得到“Chatbox V3 备份需要导入完整 ZIP 压缩包”；
  - `formatVersion != 3`（且 >=3）或 `layout != "rows"` 会得到“不支持的 Chatbox 备份（formatVersion=…，layout=…）”；
  - ZIP 里没有任何可用会话得到既有“这份备份里没有可导入的会话”。

#### 4.1.1 V2 消息树映射（P0-4 迁入 Rust）

V2（以及解开的单文件 V2）不再由 Kotlin `ExternalBackupParsing.buildConversation`/`fallbackSessionId` 拼装，统一走 Rust `chatbox_backup::plan_session`（FFI `chatboxPlanSession`）：

- **保留消息**：Rust 先按旧 V2 规则取 user/assistant 候选（正文、思考、`contentParts[type=image]` 至少一项非空）；再按宿主传入的 `availableImageKeys`（宿主实际解析成功的图片 key，全局集合，与旧 `imageOf` 一致）过滤——纯图片消息至少一张图可用才保留（与旧 Kotlin“先解析附件再丢空消息”一致）。候选消息中每个不可用的图片引用（按引用次数）计入 `missingImageCount`，宿主累加到 `Parsed.droppedImages`（即使该纯图消息最终被丢弃也照旧计数）。
- **id 兜底**：会话 `id` 缺失/空白 → `UUID.nameUUIDFromBytes(rawMessages.toString())`（MD5 + UUID v3 bits）。`rawMessages` 复刻旧 Kotlin `root["messages"].asObjectList().toString()`：仅对象元素、**`List.toString()` 以 `", "`（逗号+空格）分隔元素**、保留输入 key 顺序、数字保持原始字面量（如 `1.50` / `1e3`）、字符串按 kotlinx 规则转义（非 ASCII 原样、控制字符 `\u00xx` 小写）。消息 `id` 缺失/空白 → `UUID.nameUUIDFromBytes("$sessionId#$index")`，`index` 为对象消息在原始 `messages` 数组中的序号（含被过滤的 system/tool/空消息）。显式非空 id 原样保留。
- **树**：按保留消息顺序线性挂链（首条 `parentId=""`，之后每条挂前一条），`variantIndex=0`、`active=true`（与旧 V2 行为一致；V2 的分支不还原）。
- **时间**：`createdAt/updatedAt` 为保留消息时间戳的最小/最大值；时间解析沿用 V2 规则（`timestamp` 优先于 `createdAt`，支持数字/数字字符串/ISO-8601，缺失或坏值回退 `now`）。被图片过滤丢弃的消息不计入时间。
- **标题**：`title` 为去空白后非空的原始 `name`（不 trim 原串）；空白/缺失 → `title=null`，宿主取本地化兜底标题；`name` 原样保留供 EMPTY 失败行显示。
- **EMPTY 失败行**：保留消息为空时计划仍返回（`messages: []`、`missingImageCount` 照常），宿主记 `ImportFailure(title=name, reference=解析后的 id)`。若源 `id` 缺失，旧实现的 `reference` 为 null，现在统一为解析后的兜底 id（与 V3 一致）。
- **旧导出**：`chatboxParseSession` 保留旧扁平形状（可空原始 `id`、`index`、`timestamp`）与语义不变，仅用于兼容与旧规则单测；Kotlin 生产路径不再使用。

### 4.2 明确忽略的 V3 字段

以下字段不进入数据库（其中已能展示的会在导入结果页用 `warn_chatbox_v3_limited` 汇总提示）：

- **设置与凭据**：`settings.json` 全部内容；`selection.credentials`；`token-usage`。
- **记忆 / Soul / 文件夹**：`session-settings.json` 的 `agent-soul`、`agent-memories`、`copilot-memories`、`copilot-memory-owners`、`copilot-memory-state-tokens`、`session-folders`；会话的 `folderId`、`memoryEnabled`（保持默认 `true`）。
- **会话级预设关联**：`session.copilotId` 不写成 `enabledPresetIds`（预设本身会导入，但不会自动挂到会话）。
- **会话外观/类型**：`session.type`、`picUrl`、`backgroundImage`、`assistantAvatarKey`、`assistantName`、`hidden`、`archivedAt`。
- **消息扩展**：`tool-call` / `info` / `agent-mode-suggestion` 等内容块；工具调用、usage、finishReason、feedback、错误信息、token 估算、生成中状态等。消息状态统一为 `DONE`。
- **非图片附件**：`files[]` 里的文档（PDF、txt 等）不导入；`links[]`、`compactedLinks`、`compactedFiles` 不导入。
- **远程图片**：只有 `url` 没有 `storageKey` 的 image 块不下载、不导入。
- **摘要/压缩点**：`thread.compactionPoints` 不还原为 `BackupCompaction`；`kind=summary` 的消息本身按普通 assistant 消息保留。
- **线程元数据**：线程名、`threadOrder`、`compactionPoints`、`sessionPromptContextSnapshot`。
- **校验/参考字段**：`complete.json` 的计数与字节数、`warnings.jsonl`、`archiveId` 校验、`createdAt`（manifest）等。
- **会话 `settings` 的其余项**：`temperature`、`topP`、`maxTokens`、`webBrowsing`、`autoCompaction`、`providerOptions` 等既不落库也不还原到模型请求。

### 4.3 行为与限制

- 会话内容整体读入内存后再交给既有导入器（与现有 V2 路径相同）；V3 虽然后端支持大归档，本导入器仍受 JVM 堆限制，超大备份不保证能一次导入。资源按实际引用读取，未引用的资源不解压。
- 不校验 ZIP 内路径的规范化与 `archiveId`/`complete.json` 一致性；不执行 `warnings.jsonl`。文件条目只按名字读取，不落盘解压，避免 Zip Slip。
- **P0-4 后的导出变化**：新增 `chatboxPlanArchive`、`chatboxPlanSession`、`chatboxResolveResources`；`chatboxV3ParseSession` 签名不变，但输出的 `createdAt` 已兜底到最早消息、新增 `pinnedAt`（`title` 仍为 null 表示宿主本地化兜底）；旧 `chatboxParseSession`/`chatboxParseCopilots`/`chatboxIndexResources`/`chatboxImageKeys` 形状与语义保持不变（`chatboxParseSession` 只用于兼容/旧规则测试，Kotlin 生产路径改用 `chatboxPlanSession`）。
- **V2/V3 路由与入口**：`ChatboxV3.matches`、`isSessionEntry`、`sessionIdFromEntry` 与 `ExternalBackup` 里对 `sessions/**.json`/`sessions/*.jsonl` 的扫描已删除，全部由 `chatboxPlanArchive` 输出；V3 版本/layout 错误参数也来自该计划。
- **资源路径解析**（`chatboxResolveResources`，V2/V3 共用）：先按索引/清单里的原始 `path` **精确匹配**（保持旧行为）；只有精确找不到时才依次尝试：归一化（`file:` scheme 大小写不敏感、`localhost`/任意 authority 处理、百分号解码、`\`→`/`、重复 `/` 折叠、去前导 `/` 与 `./`）→ 归一化后的最长 `/` 边界后缀（支持 `file:///abs/path/resources/000000.png` 这类本地绝对路径）→ 原串 ASCII 大小写不敏感 → 归一化后 ASCII 大小写不敏感 → 大小写不敏感后缀。非法 `%`（非两位十六进制或截断）保留字面量，非法 UTF-8 以 U+FFFD 替换，`+` 不转空格；不解释 `..`、query 或 fragment。解析不到仍按旧行为丢图并计入 `droppedImages`。
- **V2 映射**：消息过滤/父子链/`variantIndex`/`active`/UUID 兜底/时间/标题兜底/缺失图片计数均在 Rust（§4.1.1）；Kotlin `ExternalBackupParsing` 只做计划解码、附件映射与 `Backup*` 模型组装，不再有 `buildConversation`/`fallbackSessionId` 规则。
- **仍留宿主的组装规则**：`ImportFailure` 的 `UNREADABLE`/`EMPTY` 归类、`expected`/`droppedImages` 汇总、`BackupFile`/`BackupConversation` 组装、图片字节→`Attachment`（MIME 校正/落盘/命名）、本地化兜底标题与错误文案；单文件 V2 的 `root["sessions"]` 数组提取也在 `ExternalBackup`（只做 JSON 取值并要求每个元素是对象，之后仍交给 `chatboxPlanSession`）。
- **兼容注意**：① 同一 ZIP 里出现重名会话条目时，新实现仍按条目名逐条处理，但每次都用 `ZipFile.getEntry(name)` 取条目（Java 对重名只返回其中一个；旧实现逐个遍历 `entries()` 可读到不同字节）；正常导出包无重名，不受影响。② V2 会话无可用消息且源 `id` 缺失时，失败行 `reference` 由旧 null 改为解析后的兜底 id（与 V3 一致）。③ V2/V3 `title == null` 时宿主取本地化兜底，旧实现里 `name` 空白才会走兜底，语义相同。④ 旧 V2 规则中“纯图消息图片全丢失则丢弃，但缺失图片仍计数”由 Rust 的 `availableImageKeys` 过滤 + `missingImageCount` 保持。
- 没有改动设置/历史/聊天 UI；只有数据导入层与新增文案文件。

## 5. iOS 复用

目标：**Chatbox V2/V3 的格式知识只存在 Rust 一处**，iOS 与 Android 共用，不在 Swift 里重写布局/入口/资源/线程树/分支/正文与 V2 映射规则。

`bindings/swift/ChatCoreFFI.swift`、`ChatCoreFFIFFI.h`、`ChatCoreFFIFFI.modulemap` 已由 `bash scripts/gen-bindings.sh` 重新生成，包含：

```swift
public func chatboxPlanArchive(requestJson: String) -> String?
public func chatboxResolveResources(requestJson: String) -> String?
public func chatboxPlanSession(
    sessionJson: String,
    availableImageKeysJson: String,
    now: Int64
) -> String?
public func chatboxV3IndexResources(resourcesJsonl: String) -> String
public func chatboxV3ParseSession(sessionJsonl: String, resourceIndexJson: String, hintId: String, now: Int64) -> String?
public func chatboxV3ParseCopilots(copilotsJson: String, now: Int64) -> String
// 旧兼容：V2 扁平 plan（生产路径不再使用）
public func chatboxParseSession(sessionJson: String, now: Int64) -> String?
```

Swift 侧需要自己做的（平台 IO/存储/本地化，不含格式规则）：

1. 用平台 ZIP 库读中央目录，把**非目录条目名按 ZIP 顺序**交给 `chatboxPlanArchive`（`{manifest:<manifest.json 对象>, entries:[...]}`）；用返回的 `mode`/`supported`/两个 label 做 V3/V2 路由与“不支持的 Chatbox 备份（formatVersion=…，layout=…）”错误；`sessions[].entry`/`hintId`、`v2Sessions`、`entries.resources`/`entries.copilots` 都从这里取，不要在 Swift 里拼 `sessions/` 路径或解码 `%XX`。
2. V3：读 `entries.resources`（`resources.jsonl`）→ `chatboxV3IndexResources`；读 `entries.copilots` → `chatboxV3ParseCopilots`；对 `sessions[]` 逐条读 `entry` 文本并调用 `chatboxV3ParseSession(sessionJsonl:resourceIndexJson:hintId:now:)`（`hintId` 直接用计划里的值，`null` 传空串）。返回 `null` 记 UNREADABLE，`messages` 为空记 EMPTY。
3. V2：对 `v2Sessions` 逐条读文本；用 `chatboxImageKeys` 收集全包 `needed` 图片 key；用 manifest 的 `chatboxIndexResources` 建 `key -> {path,mime}`；把 `entries` 与需要的 `{id,path}` 交给 `chatboxResolveResources` 得到实际 ZIP 条目名；读字节、按内容校正 MIME、落盘/内联。
4. 资源读取统一用 `chatboxResolveResources` 的结果：`resolved[key].entry` 才是 ZIP 条目名（可能是 `file:` URL、百分号路径、后缀或大小写修正后的结果）；`entry == null` 即旧行为里的“图丢了”，按宿主规则丢图计数。V3 的 `resources.jsonl` 索引与 V2 的 manifest 索引都走同一个解析函数。
5. V2 映射：把本包实际解析成功的图片 key 集合作为 `availableImageKeys` 传给 `chatboxPlanSession(sessionJson:availableImageKeysJson:now:)`，直接使用返回的 `messages[].id/parentId/variantIndex/active/createdAt` 与 `id`/`name`/`title`/`createdAt`/`updatedAt`/`missingImageCount`；不要重算 UUID、父子链、时间或图片过滤。`title == null` 用平台本地化兜底标题；`name` 原样用于 EMPTY 失败行；`missingImageCount` 累加到 `droppedImages`。
6. V3 的 `messages[].imageKeys` 就是附件 `storageKey`；读对应资源字节后落平台附件存储（iOS 的图片落盘/附件表与 `ImportFailure` 文案由 iOS 侧实现）。V2/V3 的 `title == null` 都表示“使用平台本地化兜底标题”；非空时原样使用（V2 不 trim 原 `name`）。
7. `ImportFailure`（`UNREADABLE`/`EMPTY`）、`expected`、`droppedImages` 汇总与 `BackupFile` 组装仍由平台完成；调用顺序与 Android `ChatboxV3.kt` / `ExternalBackupParsing.kt` 一一对应。

若以后改规则，应改对应 Rust 模块并重新生成绑定，Android/iOS 同时受益。

**本轮未做**：没有修改 `ios/` 的 Swift 业务/存储代码，也没有在 macOS/iOS 上做端到端导入测试；Swift 侧只保证生成的绑定包含新函数且 `gen-bindings.sh --check` 通过，未在 Xcode 实际编译。Chatbox 之外仍有后续迁移项：SimpleChat 自有备份流式解析（`OwnBackupStream.kt`）、DeepSeek 历史/分享映射（`DeepSeekHistory*.kt` 等）、`ImportSession` 落库编排（各平台）。Chatbox 侧剩余的平台职责仅：单文件 V2 的 `root["sessions"]` 数组提取、`ImportFailure` 归类/计数汇总、资源索引/预设 DTO 解码与模型映射；无格式/映射规则 fallback（标题仅按约定在 `plan.title == null` 时取本地化文案）。

## 6. 测试与验证

### 6.1 新增样本

`android-app/src/test/resources/chatbox-v3/minimal/`（合成数据，无隐私）：

- 1 个会话、2 个线程（当前 + 历史）、9 条消息行（7 条可导入 + 1 条 system + 1 条空 assistant）；
- 当前线程含 `m2`/`m2b` 兄弟分支，`m2 → m3 → m4` 为选中路径；
- 1 张 68 字节 1×1 PNG（`resources/000000.png`），1 个不存在的图片引用 `picture:missing`；
- `copilots.json` 1 个 Copilot；`settings.json` / `session-settings.json` 带不会被映射的字段，用来确认忽略不报错；
- `resources.jsonl`、`complete.json`、`manifest.json` 与官方 V3 形状一致。

该目录是解包后的原始 entry；单测在内存中把它打成 ZIP，同时验证 ZIP 入口（`ExternalBackup.parse(file, …)`）。

### 6.2 Rust 与 JVM 单测

`app/src/test/java/com/simplechat/app/data/import/ChatboxV3BackupTest.kt`：

1. V3 fixture 解析为一条会话，标题/模型/provider/置顶/时间/系统提示词正确；
2. 分支、线程合并、`activeChildId`、system/空消息过滤、父子链与 `variantIndex`；
3. 正文、思考、`model`、图片附件、缺失图片计数；
4. Copilot → 预设、V3 警告；
5. 文件入口（走 `ZipFile`）；
6. V2 ZIP 仍走旧解析；
7. `resources.jsonl` 缺失时正文仍导入、图片计入丢失；
8. `message.files` 中的图片识别，以及 `provider`/`model` 从 assistant 消息兜底；
9. 不支持的 `formatVersion` / `layout` 报错；
10. 只有 manifest 的 JSON、没有会话的 ZIP 报错。
11. P0-4：`sessions/<URL 编码>` 文件名百分号解码兜底会话 id、空白 `name`→本地化兜底标题、无 meta→最早消息时间；
12. P0-4：非法百分号编码文件名 → hint=null；无头 id 时记 UNREADABLE 且 `reference=null`，同级有效会话照常导入；
13. P0-4：资源路径为 `file:///...%2F...`（file URL + 百分号 + 嵌套）时仍能解析到 ZIP 条目并落盘（仅真正缺失的 `picture:missing` 计入丢失）；
14. P0-4：V2 映射树（空 name 标题兜底、纯图缺图消息丢弃并计数、保留消息重新挂链、时间只聚合保留消息、V2 `file://` 资源解析）。

`ChatboxBackupRulesTest` 另增 1 项 P0-4 FFI 契约（`chatboxPlanArchive` 路由/label/hint、`chatboxResolveResources` 精确+file URL+百分号+缺失、`chatboxPlanSession` 标题 null/时间/UUID 字段形状）。

Rust（V3 纯规则 7 个用例 + V2 映射/兜底 5 个用例 + archive 布局/资源 7 个用例；fixture 与本仓库 JVM fixture 共用同一份文件）：

```powershell
cargo test -p chat-runtime chatbox_backup_v3 --lib
cargo test -p chat-runtime chatbox_backup --lib
cargo test -p chat-runtime chatbox_archive --lib
cargo test -p chat-core-ffi chatbox --lib
```

JVM（ZIP 读取、FFI 接线、附件落盘、模型组装与错误路径）：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:testDebugUnitTest `
  --tests "com.simplechat.app.data.import.ChatboxV3BackupTest" `
  --tests "com.simplechat.app.data.import.ExternalBackupTest" `
  --tests "com.simplechat.app.data.import.ExternalBackupRealFileTest" `
  --tests "com.simplechat.app.data.import.ChatboxBackupRulesTest" `
  --tests "com.simplechat.app.data.import.OwnBackupStreamTest" `
  --tests "com.simplechat.app.data.BackupTest" `
  --tests "com.simplechat.app.data.BackupStreamTest" `
  --tests "com.simplechat.app.data.BackupFavoritesTest" `
  --tests "com.simplechat.app.data.ImportModeTest" `
  --tests "com.simplechat.app.data.ImportReportTest" `
  --tests "com.simplechat.app.data.archive.ChatArchiveTest" `
  --tests "com.simplechat.app.data.archive.DeepSeekArchiveTest" `
  --tests "com.simplechat.app.data.import.DeepSeekHistoryTest" `
  --tests "com.simplechat.app.data.import.DeepSeekShareTest" `
  --console=plain
```

编译检查：

```powershell
.\gradlew.bat :android-app:compileDebugKotlin :android-app:compileDebugAndroidTestKotlin --console=plain
```

实测结果（2026-12-31，P0-4 收尾后 + lead 统一验证）：

- Rust：`cargo test --offline -p chat-runtime --lib chatbox` → **28 passed**（`chatbox_backup_v3` 7 + `chatbox_backup` 14 + `chatbox_archive` 7）；`cargo test --offline -p chat-core-ffi --lib chatbox` → **2 passed**（既有 Chatbox 规则 + 新增 P0-4 FFI 契约）。全量回归：`cargo test --offline -p chat-runtime --lib` → **400 passed**，`cargo test --offline -p chat-core-ffi --lib` → **63 passed**（均 0 failed）。
- Bindings：`bash scripts/gen-bindings.sh` 重新生成；`bash scripts/gen-bindings.sh --check` → **`BINDINGS_UP_TO_DATE`**。相对 P0-4 前快照为纯增量（kotlin +88 / swift +67 / header +33，0 删除），仅新增 `chatboxPlanArchive`、`chatboxPlanSession`、`chatboxResolveResources`；`conversation_duplicate_plan`、`contextStatsPlan` 等既有/并行导出保持完整。
- Kotlin（lead 验证）：全量 `:android-app:testDebugUnitTest` → **225 suites / 2516 tests，0 failures**（13 skipped）；`ChatboxV3BackupTest` 12 → 16 项、`ChatboxBackupRulesTest` 5 → 6 项通过；`:android-app:compileDebugKotlin` / `compileDebugAndroidTestKotlin` 通过。首跑发现 V2 兜底会话 UUID 不一致：旧 Kotlin `root["messages"].asObjectList().toString()` 是 `List<JsonObject>.toString()`，元素间为 `", "`（逗号+空格），Rust 初次按紧凑 `,` 复刻导致 `013f1ce6…` 变成 `4b734416…`；已在 Rust 改为 `", "` 并同步 Rust/JVM 期望，V2 旧未带 id 会话的兜底 ID 与历史保持一致。
- 设备：重建 APK 后 `services` 设备回归（含 `BackupCompatibilityRegression`：DeepSeek v3 ZIP / 原生 ZIP 恢复）通过；P0-6 后 22 套设备回归全部通过。无专门针对 Chatbox 导入的设备用例；`ExternalBackupRealFileTest` 10 项因本机无 `测试文件/chatbox-backup*.zip` 按 `assumeTrue` 跳过。
- 上一轮（task-13，P0-4 前）记录的历史结果：`ChatboxV3BackupTest` 12、`ChatboxBackupRulesTest` 5、`ExternalBackupTest` 13、`OwnBackupStreamTest` 4、`BackupTest` 11、`BackupStreamTest` 4、`BackupFavoritesTest` 2、`ImportModeTest` 9、`ImportReportTest` 1、`ChatArchiveTest` 12、`DeepSeekArchiveTest` 3、`DeepSeekHistoryTest` 18、`DeepSeekShareTest` 3 全绿；`ExternalBackupRealFileTest` 10 项因本机无 `测试文件/chatbox-backup*.zip` 按 `assumeTrue` 跳过。本轮应重跑同一组。
- 未改 `ios/` 工程；仅生成 Swift 绑定，未做 iOS 端到端测试；未操作设备/模拟器。

> 若并行 Gradle 构建互相清理 `build/` 导致 `ksp*` / `classes.jar` 报错，等其它任务写完后重跑同一命令即可；这不是导入逻辑失败。

### 6.3 手动复现

1. 在 Chatbox（v1.25.x）中导出“数据备份”，默认得到 V3 `.zip`；也可在旧版本导出区选择 V2 与之对比。
2. 把 ZIP 放到不透明路径下，通过 SimpleChat 设置页导入，确认会话标题、当前分支、历史线程根级变体、思考与图片。
3. 也可只解压出 `manifest.json` 尝试导入，应看到“需要导入完整 ZIP”的提示；把 manifest 的 `formatVersion` 改成 4 应看到“不支持的 Chatbox 备份（formatVersion=4，layout=rows）”。

## 7. 上游格式核对命令

```powershell
git clone --depth 1 --filter=blob:none --sparse https://github.com/ChatBoxAI/ChatBox artifacts/tmp/chatbox-upstream
git -C artifacts/tmp/chatbox-upstream rev-parse HEAD
git -C artifacts/tmp/chatbox-upstream sparse-checkout set `
  packages/chatbox-core/src/backup-v3 `
  packages/chatbox-core/src/backup-import `
  packages/chatbox-core/src/backup-export `
  packages/chatbox-core/src/backup-host `
  packages/chatbox-core/src/testing/fixtures/published-backups `
  packages/chatbox-core/src/session/session-tree `
  packages/chatbox-core/src/resources `
  packages/chatbox-core/src/domain/settings `
  src/shared `
  docs/technical
```

重点阅读：`docs/technical/data-backup.md`、`packages/chatbox-core/src/backup-v3/{types,schema,layout,archive,records}.ts`、`packages/chatbox-core/src/backup-import/index.ts`、`src/shared/types/session.ts`。

## 8. 未覆盖与风险

- **不是完整恢复**：V3 的配置/记忆/凭据/非图片附件/压缩点不导入；用户若期望“换机完整还原”，当前只还原会话与图片、消息分支。
- **线程语义有损**：多个线程合并成根级变体，原线程名和顺序不保留；若同一会话线程间有同名消息 id，后出现的被丢弃（上游本身也按全局 id 去重）。
- **内存**：整包所有会话会同时进入 `BackupFile`，超大会话/大量会话可能 OOM；沿用现有 V2 导入的同一限制，尚未改为按会话流式写入。
- **`kind=summary`**：按普通消息显示可能和原 Chatbox 的折叠摘要体验不同；不会导致上下文压缩生效。
- **`message.files` 图片识别是启发式**（`fileType` / `parserType` / 资源 MIME / 文件名后缀）；非图片文件一律忽略。
- **V1 JSON**：官方 V1 导出（`chat-sessions-list`、`session:<id>`）仍不支持；如需支持应另立任务，避免与本次 V3 变更混在一起。
- **上游格式演进**：若未来 `formatVersion` 升至 4 或 `layout` 不再是 `rows`，本导入器会明确报“不支持的 Chatbox 备份”，不会静默导入出空会话；需要按新 schema 再适配。
- **上游证据基于 main 快照**：`ca9f5083` 为本次调研时的版本；若之后上游改动，需重新核对 `backup-v3/*` 并更新本文。
- **标题兜底契约**：V2/V3 plan 的 `title == null` 表示“宿主取本地化兜底标题”，不是空标题；`name`（V2）保留原始值供 EMPTY 失败行展示。iOS 必须按同一约定处理，不能把 null 当空串写库。
- **资源解析是容错扩展、精确优先**：精确 `path` 命中总是第一优先（旧行为不变）；只有精确找不到才走归一化/后缀/大小写回退。后缀取最长 `/` 边界匹配，若归档里同时存在多个同名后缀资源，取最长者（同长取 ZIP 顺序靠前者）；`file:` 的任意 authority 会被当作路径一段保留（仅 `localhost` 被剥离），非 `file:` scheme 不做 URL 解析；非法 `%` 保留字面量、非法 UTF-8 替换为 U+FFFD；大小写仅 ASCII 不敏感；不解析 `..`/query/fragment。这些是防御性规则，不对应上游强制格式。
- **V2 兜底 UUID 精确复刻 Kotlin**：`rawMessages.toString()` 是 `List<JsonObject>.toString()`：元素用 `", "` 连接，key 顺序、数字原始字面量（`1.50`/`1e3`）、字符串转义（控制字符小写 `\u00xx`、非 ASCII 原样）都影响 MD5 结果；已用固定向量与 `ChatboxBackupRulesTest` 的 Kotlin 期望对拍（首跑曾因漏掉空格被 Kotlin 测试抓出，已修）。极端 JSON（孤立代理项转义、超长数字、`-0` 等）未与 kotlinx 逐项对拍，属于低概率边缘。
- **V2 失败行 reference**：无可用消息且源 id 缺失时，新实现给解析后的兜底 UUID（旧为 null）；仅为导入报告展示差异，不影响会话/消息数据。
- **重复 ZIP 条目**：同名会话条目现在按计划给出的名字读取一次（旧实现逐个遍历）；正常导出包不产生重名条目。资源索引重复 key 仍保留第一条（`chatboxV3IndexResources` 旧规则），manifest 资源重复 key 仍保留最后一条（V2 旧规则）。
- **平台可用图片集合**：V2 的 `availableImageKeys` 必须来自“宿主最终能产出 Attachment 的 key”的全局集合（ZIP 路径即成功加载的 `images.keys`；单文件 JSON 为空集），否则纯图消息保留/丢弃与 `missingImageCount` 会与旧口径不符。
- **验证后仍留的缺口**：`ExternalBackupRealFileTest` 依赖本机真实备份（按 assume 跳过）；无专测 Chatbox ZIP 导入的设备用例（仅 JVM 16+6 项与 BackupCompatibility 设备回归）；iOS 未运行。
