# 导出文稿 / DeepSeek 兼容导出（P1-6）

> 状态：规则已迁入 Rust（`p13_content::export_formats`），Kotlin 只保留 DB/文件/ZIP IO、附件读字节、本地化资源读取与 DTO 薄适配。Rust/FFI 单测已通过；按分工未运行 `gen-bindings.sh` / Gradle / 设备（由 lead 统一生成绑定后编译验收）。
>
> 相关：`docs/SHARED-RULES.md` §3 P1-6；`crates/chat-runtime/src/p13_content/export_formats.rs`（+ `export_formats_tests.rs`）；`crates/chat-core-ffi/src/export_formats.rs`；`app/src/main/java/com/simplechat/app/data/ChatRepositoryParts/ChatRepositoryExport.kt`；`app/src/main/java/com/simplechat/app/data/archive/DeepSeekArchive.kt`；测试 `ExportFormatsTest.kt`、`DeepSeekArchiveTest.kt`、`BackupCompatibilityRegression.kt`。

## 1. 结论与边界

| 层 | 负责 |
| --- | --- |
| Rust `p13_content::export_formats` | **Markdown**：`markdown_header` / `markdown_message` / `markdown_footer`（`# 标题`、meta/scope 行、`---` 分隔、角色名、`trim` 内容、附件占位/代码块、行尾与空行布局、本地化模板占位符替换、Kotlin 空白语义）。**DeepSeek v3**：`deepseek_session_plan`（session id / `number` 树编号 / 兼容桥 / `current_message_id` / 会话头与索引条目）、`deepseek_message_plan`（状态映射、`fragments`、`matchesAnswer`、FILE 条目、`imageName`、file id、路径、大小、ISO 时间、图片引用）、`deepseek_manifest_plan` / `deepseek_index_plan` |
| FFI `crates/chat-core-ffi/src/export_formats.rs` | 7 个无状态导出（§2）；`lib.rs` 仅加 `pub mod export_formats;` |
| Kotlin `ChatRepositoryExport.kt` | Markdown 只做：读会话/可见路径、`SimpleDateFormat("yyyy-MM-dd HH:mm")` 生成导出时间、读 `export_*` 原始资源模板、逐条 `readMessageForExport(id).toUi()` 调 FFI 并 `writer.append`，最后追加 footer 并 `flush`。原有文件写入/归档 ZIP/备份导出逻辑不变 |
| Kotlin `DeepSeekArchive.kt` | ZIP/IO 编排：`ZipOutputStream`（manifest → 每会话 → index → 图片）、`readMessage` 逐条读消息、`onMessage` 进度回调、`attachmentSource`/`storedImageSize` 回调、内联 base64 解码/落盘文件流式拷贝（64KB）、内联图片按 messageId 回读一次消息。`Session` / `writeTo` 公开签名不变 |
| Rust `chatbox_backup::uuid_v3_name` | 复用既有 MD5 + UUID v3（`UUID.nameUUIDFromBytes`）实现；`pub(crate)` 暴露给本模块 |
| 依赖 | `chat-runtime/Cargo.toml` 新增 `icu_normalizer = { version = "2", default-features = false, features = ["compiled_data"] }`（用于 `imageName` 的 NFC；该 crate 已通过 `url → idna → idna_adapter` 在 `Cargo.lock` 中，不新增第三方包，`Cargo.lock` 仅给 chat-runtime 加一条依赖边） |

**未改**：`ChatArchive`（P0-2 已用 `ownBackupArchivePlan` / `ownBackupDocumentName` / `ownBackupFileJson`）、`BackupStream`、`ChatRepositoryExport.kt` 中的备份/归档/同步分片导出、`ExportFiles.kt`、`DeepSeekHistory*` 导入、DB/schema 与资源字符串。

## 2. FFI 导出（`crates/chat-core-ffi/src/export_formats.rs`）

| Rust / Kotlin | 请求 | 响应 |
| --- | --- | --- |
| `export_markdown_header_plan` / `exportMarkdownHeaderPlan(requestJson: String): String?` | `{title, model, messageCount, exportedAt, labels:{unknownModel, metaTemplate, scopeNote, roleMe, roleAi, imageTemplate, attachmentTemplate}}` | 头部文本 `# 标题\n\n> 模型 · meta\n> scope\n` |
| `export_markdown_message_plan` / `exportMarkdownMessagePlan(requestJson: String): String?` | `{role, content, attachments:[{kind, name, width, height, data}], labels}` | 单条消息块文本（`\n---\n\n**角色**\n\n` + 内容/附件） |
| `export_markdown_footer` / `exportMarkdownFooter(): String` | — | `\n---\n` |
| `deepseek_export_manifest_plan` / `deepseekExportManifestPlan(): String` | — | `{"entry":"manifest.json","content":"{\"export_format_version\":3}"}` |
| `deepseek_export_session_plan` / `deepseekExportSessionPlan(requestJson: String): String?` | `{id, title, pinned, createdAt, updatedAt, tree:[{id, parentId, role, active, createdAt}]}` | `{sessionId, entry, headerPrefix, messagesOpen, entryClose, indexEntry, current, messageCount, nodes:[{number, parent, original, bridgeMessage}]}` |
| `deepseek_export_message_plan` / `deepseekExportMessagePlan(requestJson: String): String?` | `{sessionId, number, parent, message:{id, role, content, reasoning?, thinkingMs?, status?, errorMessage?, stopReason?, createdAt, timeline?, attachments?}}` | `{messageJson, images:[{path, messageId, attachmentIndex, stored}]}` |
| `deepseek_export_index_plan` / `deepseekExportIndexPlan(requestJson: String): String?` | `{entries:[indexEntry...]}` | `{"entry":"chat_session_index.json","content":"[...]"}` |

畸形 JSON / 缺必填字段 / 错类型 / 非法树（重复 id、缺失父节点、环）→ `None`；Kotlin 端 `error("Invalid message tree")` / `error("Invalid DeepSeek export ...")`。Markdown 请求的 `attachments`、DeepSeek 的 `timeline` / `attachments` / `tree` 可省（默认空）。`timeline` 使用落库的 `ReplyBlock` 多态 JSON（`type`: `text`/`thinking`/`tool_use`/`search_result`/`fetch_result`，camelCase；`apiProfileJson` 序列化直接产出）。未知字段各层忽略。

## 3. 规则细节（与旧 Kotlin 逐项一致）

### A. Markdown（旧 `writeConversationMarkdown`）

- 头部：`# {title}\n\n> {model} · {meta}\n> {scope}\n`；`model` 为空/全空白时用 `labels.unknownModel`（Kotlin `isBlank`），非空原样（不 trim）。
- 消息块：`\n---\n\n**{roleLabel}**\n\n`；`role == "USER"` 精确匹配用 `roleMe`，其余用 `roleAi`。
- 正文：`isNotBlank`（Kotlin 空白语义）才写 `content.trim()` + `\n`；空白正文仍保留角色行与空行（与旧 `appendLine()` 相同，块间会出现连续换行）。
- 附件（每个占位前先来一个空行）：
  - `kind == "IMAGE"`：`> ` + `imageTemplate`（`%1$s`=name、`%2$d`=width、`%3$d`=height）+ `\n`；不内嵌图片数据。
  - 其他：`**` + `attachmentTemplate`（`%1$s`=name）+ `**\n\n```\n` + `data.trimEnd()` + `\n```\n`。
- 尾部：`\n---\n`。
- 模板替换：位置占位 `%N$s/%N$d/%N$@`（可带 `l`/`h` 修饰）、顺序 `%s/%d`、`%%` 字面百分号；未知/缺参占位原样保留；单遍替换（参数里的 `%2$s` 不再展开）。时间字符串（`yyyy-MM-dd HH:mm`，本地时区/locale）由宿主传；资源模板由宿主传原文，值插入由 Rust 统一（中英文现有模板逐字节等价）。
- 空白语义：Kotlin `Char.isWhitespace()` = Java `isWhitespace || isSpaceChar`：含 U+001C..U+001F、NBSP 等 Zs，**不含** U+0085；与 Rust `char::is_whitespace` 的差异已在 `is_kotlin_whitespace` 中校正。`trim`/`trimEnd`/`isBlank` 共用该谓词。

### B. DeepSeek 兼容导出（旧 `DeepSeekArchive.writeTo`）

ZIP 条目顺序：`manifest.json` → 每会话 `chat_sessions/<sessionId>.json` → `chat_session_index.json` → 图片文件。

- **session id**：`UUID.nameUUIDFromBytes(header.id.toByteArray())`（UTF-8 → MD5 → UUID v3 bits → 小写带连字符）；文件 id：`UUID.nameUUIDFromBytes("${message.id}:${attachmentIndex}")`。
- **树编号**（`number_tree`，等价旧 `number`）：按输入顺序做父先子遍历（子节点按输入顺序；栈实现保持顺序）；同角色（当前消息 role == 编号父节点 role）或 `parent == null && role == "assistant"` 时先插一个兼容桥节点（role 翻转：`user`→`assistant`，其他→`user`；`createdAt` = 当前消息 createdAt；`original = null`）；随后是真实节点。重复 id / 父未先出现 / 不在树中的孤儿 / 环 → `None`（旧 `check("Invalid message tree")`）。
- **桥节点消息 JSON**：`id = 桥编号`、`parent_id = 桥父编号`、role 翻转（`user`→`USER`，其余 `ASSISTANT`）、`status = FINISHED`、`thinking_enabled/search_enabled = false`、`accumulated_token_usage = 0`、`inserted_at = iso(createdAt)`、`fragments` = 桥为 user 时 `[{"type":"REQUEST","content":""}]`，否则 `[{"type":"RESPONSE","content":""}]`。宿主不读库、不触发 `onMessage`。
- **current_message_id**：从虚拟根 `""` 沿 `active` 子节点（子列表首个 active）一路向下；无匹配 → `ids[activeId]` 缺省回退最后节点编号；空树 `0`。
- **会话头前缀**：`{"id":sessionId,"title":titleOrNull,"pinned":bool,"current_message_id":current,"inserted_at":iso(createdAt),"updated_at":iso(updatedAt)`（无右花括号）；`title` 为 Kotlin `isBlank` → `null`，否则原样。
- **索引条目**：`{"id":...,"title":...,"pinned":...,"inserted_at":...,"updated_at":...,"message_count":nodes.size}`；`chat_session_index.json` = `[条目,...]`（空归档 `[]`）。宿主写入：`headerPrefix + messagesOpen + 消息.joinToString(",") + entryClose`，其中 `messagesOpen = ",\"messages\":["`、`entryClose = "]}"`；消息按节点顺序（桥/真实一一对应），`position > 0` 前置逗号。
- **消息 JSON**：键顺序 `id, parent_id, role, status, thinking_enabled, search_enabled, accumulated_token_usage(0), inserted_at, fragments`；`role`：`user`→`USER`，其余 `ASSISTANT`。
  - 状态：`user`→`FINISHED`；否则 `stopReason` 依次 `refusal`→`CONTENT_FILTER`、`timeout`→`TIMEOUT`、`context_length_exceeded`→`CONTEXT_LENGTH_EXCEEDED`；`status == ERROR`→`FAILED`；`status == STOPPED || stopReason == max_tokens`→`INCOMPLETE`；`status == STREAMING`→`WIP`；否则 `FINISHED`。
  - `thinking_enabled = reasoning 非空非空白 || timeline 含 Thinking`；`search_enabled = timeline 含 SearchResult`。
  - fragments 顺序：`FILE`（有图片附件时，位于最前）→ `REQUEST`（user 的 content）或 assistant 序列 → `TEMPLATE_RESPONSE`（`errorMessage` 非空白，最后）。
  - assistant：`orderedText = matchesAnswer` = `content 非空 && timeline 非空 && 所有 Text 块 text 顺序拼接 == content`；为真时按 timeline 顺序为每个**非空** Text 块输出 `RESPONSE`；`reasoning` 非空白时先输出 `THINK {content, elapsed_secs: thinkingMs/1000.0 或 null}`；随后按 timeline 顺序处理 ToolUse / SearchResult / FetchResult：
    - `ToolUse` 进入 `calls[id]`（供后续 result 配对 `remove(toolUseId)`）；
    - `SearchResult`：`kind ∈ {image_search, deep_image_search}` → `TOOL_IMAGE_SEARCH`（无 `queries`，结果 URL 键为 `source_page_url`，不输出 `site_icon`）；否则 `TOOL_SEARCH {queries: call?.queries ?? [], status, results}`；`status = failed ? FAILED : FINISHED`；结果 `{url 或 source_page_url, title: orEmpty, snippet: orEmpty, published_at: date(pageAge), site_name: orNull, [site_icon 仅搜索且非空]}`；`date`：合法 RFC3339 → UTC 规范 `Instant.toString()` 风格（`+08:00` 归一到 `Z`、毫秒 3 位/无小数省略），非法/null → `null`；
    - `FetchResult`：signature 非空白且 `!failed` → `READ_LINK {results:[{signature, [url 非空白], [title 非 null]}]}`；否则按配对 call 的 `action`：`open_page` → `TOOL_OPEN {status, url: block.url 非空白否则 call.url（仍空则 null）, title, published_at, [snippet 非 null], [site_name 非 null]}`；`find_in_page` → `TOOL_FIND {status, [pattern 非空]}`；无 call/其他 action → 不输出；
    - `Thinking` 不直接输出（只影响 `thinking_enabled`）。
  - `orderedText` 为假时在 tool 结果之后输出 `RESPONSE {content}`（即使 content 为空）；`TEMPLATE_RESPONSE` 在其后。
- **FILE 条目**（仅 `kind == "IMAGE"`，按附件顺序）：`{id, file_name(原名), file_size, token_usage:null, inserted_at: iso(message.createdAt), export_path, is_image:true, width, height}`；`path = chat_sessions/<sessionId>_files/<fileId>_<imageName(name)>`；`size = 落盘 ? storedImageSize(attachment)（宿主传，Long?） : inlineSize(base64 data)`；`inlineSize = max(0, len*3/4 - padding)`（`==`→2、`=`→1，len 按 UTF-16 单元）；`hasOriginal = size != 0`（`null != 0` 为真，`Some(0)` 为假）；`export_path = hasOriginal ? path : null`，`file_size = size ?: 0`；`width/height` 仅 `> 0` 时输出数字，否则 `null`。
- **图片引用**：仅 `hasOriginal` 的图片附件产出 `{path, messageId, attachmentIndex, stored}`；`stored = path 非空白`（Kotlin `isStored`）。宿主按 messageId 首次出现顺序分组（等价旧 `images.groupBy { it.messageId }`）；若该组含内联引用则回读一次消息，落盘引用用当时保留的 Attachment；然后按引用顺序写图片条目：落盘 `attachmentSource` 流式拷贝（64KB），内联 base64 解码流式拷贝（64KB）。
- **imageName**：取前 160 个 UTF-16 单元 → 去掉末尾未配对高代理 → `/ \ : * ? " < > |` 与 ISO 控制字符替换为 `_` → 去首尾 `.` 与空格 → Kotlin `isBlank` 则 `"image"` → **NFC**（`icu_normalizer`）。
- **ISO 时间**：`Instant.ofEpochMilli(value).toString()` 风格（UTC、`Z`、毫秒 3 位 / 整秒无小数 / 负值同样归一到 UTC）；`inserted_at/updated_at` 由 `createdAt/updatedAt` 毫秒生成。`thinkingMs/1000.0` 用最短浮点输出（如 `2.5`、`1.0`、`0.1`）；仅在 `thinkingMs ≥ 10^10`（≈115 天，旧 Kotlin 会转科学计数）时与 Java `Double.toString` 有极端差异，实际不可达。

## 4. Kotlin 改动

- `ChatRepositoryExport.kt`：
  - 删除旧 `writeConversationMarkdown` 的布局/角色名/附件占位/裁剪代码；新实现只读时间/资源/消息并 `append` Rust 返回的块，末尾 `flush`。
  - 新增 `ExportMarkdownLabels` DTO 与 `exportMarkdownLabels()`（读 7 个 `export_*` 原始资源）、`markdownHeader` / `markdownMessage` / `markdownFooter` 薄适配（`apiProfileJson` 编解码 + FFI 调用）。`exportMarkdownImpl` / `exportArchiveImpl` / `exportConversationMarkdownImpl` 与备份/归档/同步分片逻辑未改。
- `DeepSeekArchive.kt`：删除旧 `number` / `matchesAnswer` / `inlineSize` / `imageName` / `iso` / `date` / `message` / 内部 Node 类型；`writeTo` 签名与 `Session` 不变，内部改为调 `deepseekExport*Plan` 并执行 ZIP/回调编排；新增私有 DTO（session/tree/node/entry/message/attachment/imageRef/index）与 `BackupMessage.toExportDto(storedImageSize)`。
- 未改 `ChatArchive` / `ExportFiles` / `MessageShare*` / `DeepSeekHistory*` / 资源 / DB。

## 5. 测试与验证

**Rust**（`export_formats_tests.rs`，18 项）：

- Markdown：模板替换（中英资源、重排位置、`%@`/`%ld`、`%%`、顺序、越界、单遍不重展开）；头部（中英、空白模型回退、非空模型不 trim）；整篇逐字节 golden（用户+正文裁剪+文本附件代码块、助手空白正文+图片占位、footer）；空白消息/非 USER 角色/空文本附件/0 宽高；Kotlin 空白语义（U+001C..U+001F、NBSP、U+0085、`trim`/`trimEnd`/`isBlank`）；JSON facade 请求校验。
- DeepSeek：**旧 Kotlin 输出 golden 对拍**（用仓库 `build/test-fixtures/deepseek-compatible.zip` 的历史输出：session 文件 1785 字节、index、manifest 逐字节相等；文件 id/路径/大小一致）；同角色/助手根桥节点与 current（含无 active 链回退、空树）；空白标题/非法树；状态矩阵；`matchesAnswer` 有序/回退/空内容/空 Text/无 timeline/错误消息；tool 全分支（搜索/图搜/open/find/read_link、失败、site_icon 仅搜索、日期归一/非法、pattern 空、call 缺失、配对移除）；`imageName`（非法字符、控制字符、点/空格裁剪、空白回退、NFC 组合字符/韩文、160 UTF-16 截断与高代理、尾部非法字符）；FILE 条目（内联 base64 大小、空、落盘 size 正常/未知/0、空白 path 视为内联、非图片跳过、宽高 0、多图顺序）；facade 畸形/错类型；ISO 时间；`inlineSize`；JSON 转义与 `writeJsonElement` 一致。
- 历史 golden 来自修复前 JVM 运行留下的 `android-app/build/test-fixtures/deepseek-compatible.zip`（与 `app/build/...` 内容一致）：条目名与字节均已对拍。

**FFI**（`crates/chat-core-ffi/src/export_formats.rs`，2 项）：Markdown header/message/footer 精确文本与坏请求 `None`；DeepSeek manifest/index/session plan（sessionId、entry、nodes、indexEntry）、message plan 精确 JSON、非法树/坏请求 `None`。

**Kotlin / JVM**（未在本轮运行；lead 生成绑定后执行）：

- 新增 `ExportFormatsTest.kt`：Markdown 整篇布局（中英、空白模型、空白正文、文本/图片附件、0 宽高、U+001C/U+0085 空白边界）；DeepSeek FFI manifest/index/桥节点 session plan/message plan 契约。
- `DeepSeekArchiveTest.kt`（未改，3 项）：仍写真实 ZIP 并回读（round-trip、分支/图片/引用/工具时间线、桥节点角色序列），现在经 FFI 路径；其 ZIP 内 JSON 与 golden 一致由 Rust golden 测试保证。
- 设备：`BackupCompatibilityRegression`（`exportDeepSeekArchive` + 重新导入、`exportArchive`）、`DeviceRegression`（导出/往返）、导出 UI 回归；Markdown 导出（`exportMarkdown`）无既有 JVM 单测，靠 `ExportFormatsTest` + 手工/截图回归。

**已跑验证**：

- `cargo test --offline -p chat-runtime --lib export_formats` → **18 passed**
- `cargo test --offline -p chat-core-ffi --lib export_formats` → **2 passed**
- `cargo test --offline --workspace` → **873 passed**（core 138、core-ffi 89 + 8 集成、runtime 638；0 failed）
- `python scripts/check_shared_rule_ownership.py` → 待 lead 收尾时确认（P1-6 两文件此时仍 PENDING；详见 §6）
- 未运行：`gen-bindings.sh` / Gradle / 模拟器（按分工由 lead 统一）。

## 6. 给 lead 的绑定 / TSV / 编译项

1. **重新生成绑定**：新增 7 个顶层导出（Kotlin/Swift 同名）：`exportMarkdownHeaderPlan`、`exportMarkdownMessagePlan`、`exportMarkdownFooter`、`deepseekExportManifestPlan`、`deepseekExportSessionPlan`、`deepseekExportMessagePlan`、`deepseekExportIndexPlan`。生成前 `ChatRepositoryExport.kt` / `DeepSeekArchive.kt` / `ExportFormatsTest.kt` 引用的 `com.simplechat.core.export*`、`deepseekExport*` 不存在 → Kotlin 无法编译（预期）。
2. **`Cargo.toml` / `Cargo.lock`**：`chat-runtime/Cargo.toml` 新增 `icu_normalizer = { version = "2", default-features = false, features = ["compiled_data"] }`（`Cargo.lock` 仅给 chat-runtime 依赖列表加一条边，无新增 crate/版本；`icu_normalizer 2.4.0` 已因 `url → idna` 在锁文件中，离线可编译）。`chatbox_backup.rs` 仅把 `uuid_v3_name` 改为 `pub(crate)`。
3. **TSV 重分类**（PENDING 2 文件降基线）：
   - `ChatRepositoryExport.kt` → `RUST_WRAPPER`：`chat_runtime::p13_content::export_formats | exportMarkdownHeaderPlan, exportMarkdownMessagePlan, exportMarkdownFooter`（文件同时含备份/归档薄适配 `ownBackupFileJson` 与 DB 读取；可追加 `chat_runtime::p13_content::own_backup | ownBackupFileJson`）。
   - `DeepSeekArchive.kt` → `RUST_WRAPPER`：`chat_runtime::p13_content::export_formats | deepseekExportManifestPlan, deepseekExportSessionPlan, deepseekExportMessagePlan, deepseekExportIndexPlan`。
   - 两文件均 import `com.simplechat.core.*`，满足守卫；无 `formerly/原 Rust` 标记。
4. **编译 / 测试**：`gen-bindings.sh` → `compileDebugKotlin` / `compileDebugAndroidTestKotlin` → `testDebugUnitTest --tests "com.simplechat.app.data.ExportFormatsTest" --tests "com.simplechat.app.data.archive.DeepSeekArchiveTest"` → 设备 `BackupCompatibilityRegression` / `DeviceRegression` / Markdown 导出回归。
5. 共享 docs（SHARED-RULES P1-6 状态、ARCHITECTURE、OWNERSHIP 清单）未改，留给 lead；本文件为设计与证据。

## 7. 行为差异 / 残余风险

- **输出逐字节一致**：DeepSeek 用旧 Kotlin 实际输出 golden 对拍（session/index/manifest/文件名/大小）；Markdown 布局/空白/模板替换按旧代码逐行移植并 golden 锁定。仅以下边角：
  1. `negative/超大 epoch`：Java `Instant` 范围大于 chrono，超出 chrono 可表示范围（约 ±26 万年）的毫秒时间会输出空串（实际数据不可达）。
  2. `thinkingMs ≥ 10^10`（≈115 天）时 `elapsed_secs` 的 Java `Double.toString` 科学计数与 serde_json 最短十进制不同（实际不可达）。
  3. JSON 字符串中的孤立代理项（非法 Unicode）：Kotlin 原样写（UTF-8 替换为 `?`），Rust 侧无法表示（`serde_json` 拒绝孤立代理项转义 → 请求 `None`）；DB 正常文本不会出现。
  4. `Instant.parse` 接受的极少数非 RFC3339 变体（如无冒号偏移）Rust `parse_from_rfc3339` 可能更严格 → `date()` 输出 `null`；当前来源（搜索/阅读链接服务端时间）均为标准 RFC3339。
  5. Markdown 模板格式化支持常见 printf 位置/顺序占位与 `%%`；不支持的格式修饰（如 `%,d`、宽度对齐）会原样保留 —— 现有中英资源不用这些。
- **DeepSeek `ISO` 与 `Instant` 规范格式**已由 golden 锁定；`date()` 归一化用同一 `Instant.toString` 风格（chrono `SecondsFormat::AutoSi`）。
- **NFC 依赖**：`image_name` 用 `icu_normalizer`（经 `url/idna` 已在图中，无新包）；与 Java `Normalizer.Form.NFC` 对 Unicode 标准数据一致（ICU4X 2.4 数据版本可能与 JDK 版本在最新新增字符上有极小差异；日常文件名无影响）。
- **内存/流式**：Markdown 逐消息调用（header 一次 + 每消息一次 + footer 一次），DeepSeek 逐消息计划 + 图片回读一次；不会在 Rust 侧持有整条会话/整包。DeepSeek 每消息一次 FFI + `BackupMessage` DTO 序列化（含 timeline 与内联 base64 元数据，图片 base64 也随请求过一次——与旧 Kotlin 读消息后写文件相比多一次 JSON 编解码；大树仍按消息流式，未整包进 Rust）。
- **DeepSeek 每消息 FFI 传输**：`attachments.data`（内联图片 base64）随消息请求跨桥一次（Rust 仅用长度算 `inlineSize`，不写回）；这是保持 `messageJson` 在 Rust 生成且避免回传大 base64 的折中。
- **错误文案**：旧 `check("Invalid message tree")` 保持同文案；消息计划/索引失败为 `IllegalStateException("Invalid DeepSeek export ...")`（正常数据不会触发）。
- **未改导入侧**：`DeepSeekHistory` 读回仍由 P0-3 Rust 解析；`DeepSeekArchiveTest` round-trip 覆盖。
