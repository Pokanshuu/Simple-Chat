# 自有备份（`simplechat-backup` v2 / `simplechat-archive` v1）规则迁入 Rust

状态：**代码完成，cargo 已通过；JVM/Gradle 编译与设备回归待 lead 统一执行**（P0-2，2026-12-31）。
本文件记录 Rust/Kotlin 边界、FFI 契约、兼容 fixture、与旧实现的字节差异、验证与剩余风险。
共享状态汇总见 `docs/SHARED-RULES.md`（由 lead 更新），本文件不修改共享文档。

## 1. 范围与结论

自有备份的**格式规则**现在只有一份，在 Rust `chat-runtime::p13_content::own_backup`，经
`chat-core-ffi::own_backup` 的 15 个 JSON-plan 导出给 Android/iOS 共用：

- 格式/版本门与旧错误文案；顶层字段缺省；presets / favoriteFolders / favorites 的字段与默认值；
- 会话、消息、attachment 的字段顺序、必填校验与默认值；
- 图片内联 vs 落盘决策（`store` / `inline`）与附件 `data`/`path` 语义；
- 导出 JSON 的框架、会话头、消息/附件字段布局与流式附件切分；
- `simplechat-archive` 的 manifest 字节布局、条目顺序、文稿命名与 manifest 路由；
- `Backup.kt::restorable`（压缩摘要边界/长度/空白过滤）。

Kotlin 只留下：`JsonStream` 流式扫描、临时文件、ZIP/字节读写、Base64 编解码与图片字节、
UUID/落盘、进度/失败回调、`Backup*` 数据模型装配、本地化文案。**没有规则 fallback 或第二套实现**
（`Backup*`/`Attachment` 仍是 `@Serializable` 数据模型，但生产路径的 wire 解码/编码全部走 Rust plan；
Kotlin 序列化只用于把模型装进 FFI 请求、以及解 Rust 规范化后的输出）。

不在本次范围（按优先级留在原处）：Markdown 正文 `writeConversationMarkdown`（P1-6）、
`ImportMode`/`prepareConversation` 冲突策略（P1-3）、`AttachmentFiles` 图片扩展名与
`withOffloadedImages`（平台落盘/DB 行限制）、导出文件的 SAF 展示名（本地化时间）。

## 2. FFI 导出（`crates/chat-core-ffi/src/own_backup.rs`）

生成绑定：`bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` 中 `ownBackup*`（2026-12-31 06:13:46
生成的那版已包含全部 15 个；此后只改了 `file_plan` 的**行为**，没有改签名/文档，无需重新生成）。
全部同步、纯函数、JSON in/out；`Option<String>` → Kotlin `String?`。

| Rust 导出 | Kotlin | 入参 → 出参 |
| --- | --- | --- |
| `own_backup_header_plan` | `ownBackupHeaderPlan(requestJson)` | 顶层 header（可含 `conversations` 仅计数，或流式 header + `conversationCount`）→ `{gate, format, version, exportedAt, conversationCount, presets, favoriteFolders, favorites}` |
| `own_backup_file_plan` | `ownBackupFilePlan(rawJson)` | 整份 `backup.json` → `{gate, file}`；gate 失败 `file:null`，形态坏 `None` |
| `own_backup_session_header_plan` | `ownBackupSessionHeaderPlan(sessionJson)` | 单会话 header（忽略 `messages`）→ 规范化会话头 JSON（无 `messages`） |
| `own_backup_attachment_plan` | `ownBackupAttachmentPlan(requestJson)` | `{attachment(占位 data:""), dataPresent, dataNonEmpty, canStoreImages}` → `{action:"store"\|"inline", attachment}` |
| `own_backup_message_plan` | `ownBackupMessagePlan(messageJson)` | 单条消息 → 规范化消息 JSON |
| `own_backup_restorable_compactions` | `ownBackupRestorableCompactions(compactionsJson, messageIdsJson)` | 两个 JSON 数组 → 保留下来的压缩摘要 JSON 数组 |
| `own_backup_archive_read_plan` | `ownBackupArchiveReadPlan(manifestJson)` | manifest 原文 → `{kind:"own"\|"legacy-deepseek"\|"foreign"\|"invalid", backupEntry:"backup.json"\|"user.json"\|null}` |
| `own_backup_archive_plan` | `ownBackupArchivePlan(requestJson)` | `{exportedAt, conversationCount, messageCount, presetCount, documentFileNames}` → `{manifest, entries}` |
| `own_backup_document_name` | `ownBackupDocumentName(index, title)` | 1-based 序号 + 标题 → `NNNN-标题.md` |
| `own_backup_export_open` | `ownBackupExportOpen(exportedAt)` | 流式导出前缀 `{"format":"simplechat-backup","version":2,"exportedAt":N,"conversations":[` |
| `own_backup_export_conversation_open` | `ownBackupExportConversationOpen(headerJson)` | 会话头（规范化、去 `messages`）+ `,"messages":[` |
| `own_backup_export_message_plan` | `ownBackupExportMessagePlan(messageJson, canStreamAttachments)` | 消息 → `{parts:[{text:"…"}\|{stream:附件下标}]}` |
| `own_backup_export_conversation_close` | `ownBackupExportConversationClose()` | `]}` |
| `own_backup_export_tail` | `ownBackupExportTail(requestJson)` | `{presets, favoriteFolders, favorites}` → `],"presets":[…],"favoriteFolders":[…],"favorites":[…]} ` |
| `own_backup_file_json` | `ownBackupFileJson(requestJson, pretty)` | 整份备份模型 JSON → canonical 导出（pretty = 4 空格可读布局） |

`gate` 结构：`{ok, errorKind:"format"|"version"|null, errorMessage}`；失败文案与旧
`OwnBackupStream.open` 逐字一致：

- `Unrecognized backup format`
- `Unsupported backup version N (expected 2)`（非整数/越界/`null` 视为 `-1`；缺省 `version` 视为 2；
  数字字符串按 Kotlin `toIntOrNull` 语义接受，如 `"2"`）

## 3. 规则细节（与旧 Kotlin 的对应）

### 3.1 导入

- **流式 header**（`OwnBackupStream.open`）：host 流式扫顶层，`conversations` 只计数，其余字段
  原样拼成 header JSON 交给 `ownBackupHeaderPlan`；版本缺省 2、`format` 必填（旧 `open` 同样要求）。
  presets/favoriteFolders/favorites 缺省 `[]`，字段缺省补全（preset `sortOrder=0/updatedAt=0`；
  folder `sortOrder=0`；favorite `messageId/note=null`、`attachments/attachmentNames/folderIds=[]`、
  `imageCount=0`；attachment 全字段默认）。`null` 数组 / 非数组 / 未知 attachment kind 均失败（旧解码同样失败）。
- **非 ZIP 路由探测**（`OwnBackupStream.isOwnFormat`）：流式扫完整个顶层（其余字段 skip），把 `format`
  交给 Rust gate；非 JSON / 坏 JSON / 截断 / 读失败一律 `false`（不抛），调用方转外部备份分支。
  代价是自有单文件 JSON 导入前多一遍顶层扫描（旧 `format()` 找到即停，截断文件会进自有流报解析错；
  现在按"坏 JSON → 非自有"处理）。
- **整文件**（`ExternalBackup.parse` 单文件、`ChatArchive.readBackupJson`、`importBackup`）：
  `ownBackupFilePlan`。`format`/`version` **缺省**时按当前常量处理（旧 `BackupFile` 默认值；
  旧 DeepSeek `user.json` 扩展用默认 `Json`（不写默认值）导出只有 `{"exportedAt":1}`，必须仍能读），
  显式不匹配走 gate；`exportedAt` 必填；`conversations`/`presets`/favorites 缺省 `[]`。
  gate 失败返回 `file:null`（v1 报版本错误），形态坏返回 `None`。
- **会话头**（`OwnBackupStream.openSession` 第一遍）：仅取非 `messages` 字段交给
  `ownBackupSessionHeaderPlan`；`id/title/mode/createdAt/updatedAt` 必填，`provider="DEEPSEEK"`、
  `model=""`、`systemPrompt=null`、`pinned=false`、`pinnedAt=null`、`enabledPresetIds=[]`、
  `compactions=[]`、`memoryEnabled=true`、`agentSession=null`。`compactions` 每项 5 字段全必填。
  会话头坏 → `onFailure(ImportFailure(null, "conversation-N", UNREADABLE, …))`，后续会话继续（旧行为）。
- **消息**（第二遍逐条）：非 `attachments` 字段按**原始 JSON 片段**交给 `ownBackupMessagePlan`（避免
  先解码再重编码的多余副本）；`id/role/content/createdAt` 必填，`parentId=""`、`variantIndex=0`、
  `active=true`、`status="DONE"`、`reasoning/errorMessage/model/thinkingMs/ttftMs/tps/stopReason/versionGroup=null`、
  `imageGeneration=false`、`isDeletedNode=false`、`attachments/timeline=[]`。`timeline` 原样透传
  （`ReplyBlock` 属协议负载 schema，不是备份规则；只校验是数组）。
- **附件**（逐个）：`data` 流进临时文件（大小/惰性判断），元数据（`data` 占位 `""`）+
  `dataPresent/dataNonEmpty/canStoreImages` 交给 `ownBackupAttachmentPlan`：
  - `store` ⇔ `kind == IMAGE` ∧ `data` 字段存在且解码文本非空 ∧ 宿主提供 `storeImageStream`；
    host 把 base64 流解码后落盘，`createdImages += path`（立即登记，后续失败由 `session.discard()` 清理），
    最终 `data=""`、`path=新文件名`；
  - `inline`：host 把解码后的 `data` 文本填回（空串 / 文本附件原文 / base64），`path` 保持原值；
  - `data` 字段缺失 → `None`（旧必填解码失败）。
  - `path` 已是旧文件名且 `data` 为空 → 原样保留，不落盘（旧 `isStored` 不校验路径合法性，由
    `AttachmentFiles.attachmentFile` 读取时再校验）。
- **压缩摘要**：`Backup.kt::restorable` → `ownBackupRestorableCompactions`：`summary` 非空白
  （Kotlin `Char.isWhitespace` 语义：含 U+001C..001F，不含 U+0085）、UTF-16 长度 ≤ 262144、
  `throughMessageId ∈ 已导入消息 id`。

### 3.2 导出

- `writeBackupStream`（`exportBackup(file)`、`exportArchive` 的 `backup.json`、同步分片）：
  Rust 产出**全部 JSON 文本**——`export_open` + 每会话 `export_conversation_open` + 逐条
  `export_message_plan` + `export_conversation_close` + `export_tail`。会话头顺序 =
  `BackupConversation` 声明顺序去掉 `messages`（`compactions` 在 `memoryEnabled` 前），`messages` 在最后
  （旧流式写出就是这样）；消息/附件顺序 = 模型声明顺序；字符串转义与旧 `writeJsonString` 一致
  （`\" \\ \b \f \n \r \t`、其余 <U+0020 用 `\u00xx` 小写；`/`、DEL、非 ASCII 原样）。
- 已落盘图片（`path` 非空白）且 `attachmentSource != null` → 元数据 `path:null` + `data` 位置切出
  `stream` part，host 用标准 Base64（无换行，旧的 `Base64.getEncoder().wrap`）流式写入；
  其余附件（内联图片/文本/无 source 的落盘附件）整对象内联，`path` 保留。
- 内存整份导出（`exportBackup()`、`exportConversation()`、`ChatArchive.write` 的 `backup.json`）：
  `ownBackupFileJson(request, pretty=true)`，4 空格、`": "`、空容器 `[]`/`{}` 的 Kotlin `prettyPrint`
  风格，字段顺序 = `BackupFile` 声明顺序（`messages` 在 `compactions` 前）。
- `exportArchive`：`ownBackupArchivePlan` 给出 manifest 原文与条目名（`manifest.json`、`backup.json`、
  `markdown/<名>`）；host 按 plan 顺序写 ZIP 并流式写每个会话的 Markdown 正文。
- **不需要 `attachmentSource` 的导出**（`ChatArchive.write` 的测试路径）所有附件内联。

### 3.3 归档 / manifest / 文稿命名

- manifest（紧凑、键顺序固定）：
  `{"format":"simplechat-archive","version":1,"exportedAt":N,"conversations":N,"messages":N,"presets":N,"documents":N,"app":"SimpleChat"}`。
- ZIP 条目顺序：`manifest.json`、`backup.json`、`markdown/<doc>`…；`documents` = 文稿数。
- 文稿文件名：`trim()`（Kotlin 空白语义）→ 非法字符 `/ \ : * ? " < > |` 与 ISO 控制字符 → `_` →
  去首尾 `.` 和空格 → 取前 60 个 UTF-16 单元 → 空/全 `_` 兜底 `conversation` → 序号补零到 4 位
  （`-1` → `00-1`，`10000` 不截断）。
- manifest 路由（`archiveReadPlan`，旧 `ChatArchive.readBackupJson` + `ChatRepositoryImport` 合并）：
  解析失败/非对象 → `invalid`；legacy 扩展（**数字** `export_format_version == 3`、**数字**
  `simplechat_extension_version == 1`、字符串 `simplechat_backup == "user.json"`）优先 →
  `user.json`；`format == "simplechat-archive"` → `backup.json`；否则 `foreign`。
  `3.0` / `"3"` / `"1"` / 其他值不算 legacy（对应旧 `toString()` / `jsonPrimitive.content` 语义）。

## 4. 兼容 fixture 与测试

Rust 单测（`crates/chat-runtime/src/p13_content/own_backup.rs`，17 项）：

- gate：`format`/`version`/缺省/数字字符串/越界/浮点/null、旧错误文案、count 与流式 header、presets/favorites 默认值、坏数组/坏 kind；
- 整文件：旧备份缺省、v1/format gate、缺 `exportedAt`、类型错、全字段 round-trip、Kotlin 声明顺序；
- 会话头/消息/附件：必填校验、默认值、`store`/`inline` 判定（图片/文本/空 data/无 store/已有 path/缺 data）；
- 归档：manifest 精确字节、entries、路由（own/legacy/foreign/invalid、legacy 优先级、3.0/"3" 反例）；
- 文稿命名：旧 `ChatArchiveTest` 全部向量 + 非法字符/控制字符/空白/60 单元/代理对截断/全 `_`/负数与 5 位序号；
- `restorable`：空白（含 NBSP/全角空格）、UTF-16 长度（emoji 反例）、边界、坏入参；
- 导出：`BackupStreamTest` 样例的**旧 Kotlin 布局 golden**（会话头/空会话/消息/尾部逐字）、
  转义（控制字符/`/`/DEL/emoji）、流式附件元数据与 `path:null`、无 source 全内联、manifest/file_json pretty 与 compact。

FFI 契约（`crates/chat-core-ffi/src/own_backup.rs`，2 项）：导出→整文件 plan→流式 import plan 闭环、
gate/archive/documentName 表面。

JVM 测试（本次新增/改造，**待 lead 编译**）：

- `OwnBackupStreamTest`（4→8）：保留 rollback/全字段流式/收藏/版本门；新增 gate 文案与 `isOwnFormat`、
  旧备份缺省、内联/落盘决策（图片落盘、文本内联、已有 path、无 store）、坏会话头 `UNREADABLE` 后续继续、
  缺 `data` 附件失败；
- `BackupTest`：旧 Kotlin 序列化 → `ExternalBackup.parse`（Rust）对拍；旧备份缺 attachments/compactions
  等经生产解码路径；导出 marker/嵌套结构经 `ownBackupFileJson`；
- `BackupFavoritesTest`：收藏/收藏夹经 Rust 整文件 plan round-trip；旧备份缺 favorites 缺省；
- `BackupStreamTest`（+1）：落盘图片导出为 base64 内联 + 文本内联 → `ExternalBackup.parse` 回读；
- `ChatArchiveTest`（+5）：manifest 精确字节、文稿条目名/顺序、archive 内 backup 版本门、legacy 扩展优先 `user.json`；
- `ExternalBackupTest`（+3）：整文件 gate（版本/缺省/形态坏）、自有 ZIP 路由、legacy `user.json` 与
  `format=simplechat-archive` 路由；
- 保留不动的兼容回归：`DeepSeekArchiveTest`（legacy 扩展 `user.json`，用默认 `Json` 写成
  `{"exportedAt":1}` 无 `format`/`version` —— 由整文件缺省兼容保住）、`BackupCompatibilityRegression`
  （androidTest，自有 ZIP/DeepSeek 往返）、`DeviceRegression`（>15MB 单条消息 + NUL/emoji 往返）、
  `DataIntegrityRegression`（单会话导出）、`RealArchiveStress`。

## 5. 与旧实现的字节差异（有意、语义等价）

1. **流式导出尾段 presets/favoriteFolders/favorites 由 pretty 改 compact**：旧 `writeBackupStream`
   用 `backupJson.encodeToString`（`prettyPrint=true`）逐个写这些数组，其余部分 compact；现在整份
   文档 compact。仅空白差异，字段/键顺序/值不变，旧/新读取器都能读。
   - 影响：同一版本重复导出字节仍稳定（同步分片内容哈希稳定）；升级后首次同步时，**含预设/收藏的**
     会话分片哈希会变一次 → 一次性重传（`planSync` 按哈希差异上传，不丢数据）。
   - 旧 Kotlin 解码出的**模型**与旧字节解码结果逐项相等（`BackupStreamTest` / `OwnBackupStreamTest` 锁定）。
2. **manifest / `backup.json` / 会话头 / 消息 / 附件 / 文稿名**：与旧输出逐字一致（golden 锁定；
   pretty 导出为 4 空格布局）。
3. `documentName` 在 60 UTF-16 单元截断刚好切到代理对时输出 `?`，等价于旧 Kotlin 字符串（孤立高代理）
   经 ZIP UTF-8 编码后的实际字节。
4. `timeline` 经 Rust `Value` 透传后对象键顺序按字典序（旧为 Kotlin 声明顺序）；Kotlin 按名解码，值不变。
   极端 `tps` 浮点（如 `1e10f`）的文本表示可能与旧 `Float.toString` 不同（JSON 数值相同）；`42.5` 等常规值一致。
5. 错误类型/文案：流式 gate 文案保持旧英文；坏会话头由 `SerializationException` 变为
   `IllegalStateException("Invalid own backup session")`；`ExternalBackup.parse` 单文件自有形态坏改为
   `AppTextException(err_unrecognised_file)`；`importBackup` 的 gate 失败改为旧 gate 文案。
6. 行为收紧：自有 **单文件** v1 备份原先会按 v2 默认值静默导入，现在统一报
   `Unsupported backup version 1 (expected 2)`；`format=simplechat-archive` 且带
   `export_format_version` 的包现在按自有归档处理（与 `readBackupJson` 统一）；archive 内 `backup.json`
   显式为 v1 现在 `readBackupJson` 返回 null（主文件导入路径仍报版本文案）。
7. `importBackupImpl`（未在 UI 调用）也走 `ownBackupFilePlan`，不再有第二套 format 检查。

## 6. 验证记录

已执行（本代理，未运行 Gradle/绑定生成/设备）：

- `cargo test --offline -p chat-runtime --lib own_backup` → **17 passed**
- `cargo test --offline -p chat-runtime --lib` → **440 passed**
- `cargo test --offline -p chat-core-ffi own_backup` → **2 passed**
- `python scripts/check_core_boundaries.py` → `CORE_BOUNDARY_CHECKS_PASSED`
- 绑定：`bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` 含 15 个 `ownBackup*`（lead 于 06:13:46 生成）。
  生成后 Rust 仅调整 `file_plan` 缺省兼容与测试、FFI 文件未再改 → 无需重生成；**native 库需随 Gradle 重建**。

lead 首轮集成（2026-12-31）：全量 JVM **230 suites / 2561 tests**，除 `OwnBackupStreamTest` 2 项外全部通过；
Kotlin 主编译成功。两项失败均为测试/适配边界，已修（未再跑 Gradle）：

1. `isOwnFormat` 遇到非 JSON 时 `JsonStream.beginObject()` 抛 `IllegalArgumentException` → 现整段探测
   `try/catch` 返回 `false`，并扫完顶层以拒绝截断/坏 JSON（新增 `not json` / `format:oops` / 截断 / 空串用例）；
2. 无 `storeImageStream` 的第二轮流式测试原先期望跳过缺 `data` 的附件——旧 `Attachment.data` 必填，
   旧实现在这里同样解码失败（不跳过），因此实现保持"坏消息报错、已产出消息保留"，修正测试期望
   （`runCatching` 断言失败 + 保留第一条消息），并顺手把 line 109 的 `System.getProperty("java.io.tmpdir")`
   改为 `Files.createTempDirectory`（去掉 nullable 类型 warning）。

待 lead 重跑（定向/全量 JVM）：

```bash
# Rust 全量
cargo test --offline -p chat-runtime --lib && cargo test --offline -p chat-core-ffi
# 绑定一致性
bash scripts/gen-bindings.sh --check
# JVM（定向）
./gradlew :android-app:testDebugUnitTest --tests "com.simplechat.app.data.*"
# 编译
./gradlew :android-app:compileDebugKotlin :android-app:compileDebugAndroidTestKotlin
```

设备/模拟器回归（重要）：`BackupCompatibilityRegression`、`DeviceRegression`（>15MB 单条消息 + NUL/emoji）、
`DataIntegrityRegression`、`RealArchiveStress`、`RealArchiveStress` 的 ZIP 导出/再导入。

## 7. 剩余边界与风险

- **单消息内存倍数**：流式导入/导出仍是"一次一条消息"，但每条消息经 Kotlin 原始片段/模型 ↔ 请求/计划 JSON
  往返，峰值约 3–5× 单条消息文本（旧路径约 1–2×）。整包/整会话不进内存的设计保持不变；超大单条消息
  （`DeviceRegression` 的 >15MB 场景、低内存设备）需实测。若 lead 发现内存回归，可把消息导出改成
  "Rust 只出字段布局、宿主直接流写"（会牺牲一部分 schema 单源），或按附件把 data 拆出。
- **同步分片一次性重传**：见 §5.1（仅含预设/收藏的会话）。
- **Markdown 正文** `writeConversationMarkdown`（P1-6）未迁；归档文稿正文规则仍只在 Kotlin。
- **ImportMode / prepareConversation** 冲突策略（P1-3）未迁；`uniqueCopyTitle`/fresh ids 已在 Rust（`backup_import`）。
- **平台落盘**：`AttachmentFiles.extensionOf`（png/webp/gif/else jpg）、`withOffloadedImages`（DB 写入前
  把内联图片外置）、`attachmentFile` 路径安全仍留宿主（Android 的 CursorWindow 约束是平台原因）；
  `own_backup_file_plan` 的内存路径保持附件内联，由 `withOffloadedImages` 在落库前外置。
- **宿主 IO 常量**：`BackupFile.FORMAT/VERSION`、`ChatArchive.FORMAT/VERSION/MANIFEST/BACKUP/MARKDOWN_DIR`
  仍以 Kotlin 常量保留（`ExportFiles.stageArchive` 等按名取 ZIP 条目）；Rust plan 返回的 entries 与
  manifest 是权威，测试（`ChatArchiveTest` 精确 manifest/entries）锁定两边一致。`LEGACY_DEEPSEEK_BACKUP`
  已无生产引用（仅常量保留）。
- **`ExternalBackup.peekFormat`** 仍按载体返回（ZIP → `chatbox-backup`），属宿主探测；不参与自有格式判定。
- **`restorable` 每会话一次 FFI 编码/解码**：压缩摘要数量小，可接受；`Backup.kt` 仍保留
  `MaxCompactionSummaryChars` 常量给编辑/压缩流程用（Rust 侧有同值常量，测试锁定）。
- **未逐一验证**：`BackupStreamTest` 的 8000 条大流式导出在 JVM 上的耗时（FFI 逐消息 2 次调用）；
  若测试变慢可评估批量 plan（本次未做）。
- **`timeline` 透传**：不校验 `ReplyBlock` 结构；非法 timeline 在 Kotlin 解 `BackupMessage` 时才失败
  （此时附件尚未落盘，无孤儿文件；旧实现先落盘后解码，会由 `discard` 清理，结果一致）。

## 8. 改动文件

Rust：

- `crates/chat-runtime/src/p13_content/own_backup.rs`（新增，实现 + 17 单测）
- `crates/chat-runtime/src/p13_content/mod.rs`（+`pub mod own_backup;`）
- `crates/chat-core-ffi/src/own_backup.rs`（新增，15 导出 + 2 契约测试）
- `crates/chat-core-ffi/src/lib.rs`（+`pub mod own_backup;`）

Kotlin（生产）：

- `data/import/OwnBackupStream.kt`、`data/BackupStream.kt`、`data/archive/ChatArchive.kt`、`data/import/ExternalBackup.kt`
- `data/ChatRepositoryParts/ChatRepositoryImport.kt`（legacy/own/foreign 路由、非 ZIP format 探测、`importBackupImpl`；
  lead 授权）
- `data/Backup.kt`（`restorable`；lead 授权）
- `data/ChatRepositoryParts/ChatRepositoryExport.kt`、`ChatRepositoryEditing.kt`（pretty 整份导出 1 行；lead 授权）

测试：

- `data/import/OwnBackupStreamTest.kt`、`data/BackupTest.kt`、`data/BackupFavoritesTest.kt`、`data/BackupStreamTest.kt`、
  `data/archive/ChatArchiveTest.kt`、`data/import/ExternalBackupTest.kt`
