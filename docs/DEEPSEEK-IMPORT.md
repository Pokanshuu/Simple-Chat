# DeepSeek 官方导出包导入 + 分享快照解析（P0-3）

> 状态：2026-12-31 已落地（task-27）。Rust 规则 + 增量 JSON 解析 + UniFFI 流式对象；Kotlin 只留 ZIP/文件/HTTP IO、字符块切分、附件字节落盘、本地化与 UI 编排。
> 范围：`deepseek_data-*.zip`（`export_format_version: 3`）导入、`chat.deepseek.com/share/<id>` 公开快照预览/导入。
> 相关：[SHARED-RULES.md](SHARED-RULES.md) §3 P0-3、[ARCHITECTURE.md](ARCHITECTURE.md)。

## 1. 为什么迁入 Rust

DeepSeek 导入和分享恢复是同一产品能力：树修复、变体、选中分支、标题/置顶/时间、消息片段合并、时间线/引用、分享链接识别，任何一处两端不同，同一份档案在两个平台上就会出现不同会话或不同回答。原实现集中在 `DeepSeekHistory*` / `DeepSeekMessageReader` / `DeepSeekShare`（约 1,300 行 Kotlin 规则），iOS 必须整段重写。现已全部进 `chat-runtime::p13_content::deepseek_archive`。

## 2. Rust 模块（`crates/chat-runtime/src/p13_content/deepseek_archive/`）

按职责拆小文件，避免单文件过大：

| 文件 | 职责 |
| --- | --- |
| `json.rs` | **增量 JSON 事件解析器**：按宿主 UTF-8 块 `feed`；普通字符串零拷贝切片，未知/超大字段不分配；转义、`\uXXXX`、UTF-16 代理对可跨块；支持旧 `JsonStream` 的宽松行为（尾逗号、字符串内原始控制字符、宽松字面量校验在 handler）。 |
| `plan.rs` | 会话树计划：断链/环修复（只断阻止到根的边，保留孤儿/环分支）、全树 BFS（父先于子、兄弟 id 升序）、同父 `variantIndex`、active 分支（当前路径优先，否则最大 id）、标题回退（header 非空 → 当前分支首个 USER 提问 trim 后 24 UTF-16 单元，最多 32 个候选头 → 宿主兜底标题）、`inserted_at`/`updated_at`/`pinned`/`pinnedAt`、`branch_of`。 |
| `scan_session.rs` / `scan_share.rs` | 导出第一遍 `SessionScanner`（header 6 标量 + 每条消息 id/parent/role + 首个 REQUEST 开头 ≤64 UTF-16 单元，其余流式丢弃）；分享预览 `ShareScanner`（`code`/`biz_code`/标题/轻量消息与 `files` 计数 → 一次产出标题与 tree plan）。 |
| `message/`（`mod/model/state/sink/draft`） | 导出第二遍 / 分享导入 `MessageReader`：逐消息解析 `fragments`（顺序无关字段、`REQUEST/RESPONSE/TEMPLATE_RESPONSE` 拼接、`THINK` 耗时、`FILE` 图片 ref、`TOOL_SEARCH/TOOL_IMAGE_SEARCH/TOOL_OPEN/TOOL_FIND/READ_LINK`）、时间线延迟初始化、README 引用正则清理、状态/停止原因、正文/思考/时间映射，直接输出 `BackupMessage` 草稿。按模型/状态机/字符串回填/草稿收尾拆分，最大逻辑文件 757 非空行。 |
| `share.rs` | `share_id_from_link`（`url` crate 精确复刻 OkHttp 语义：仅 `https://chat.deepseek.com/share/<id>`、默认 443、无凭据、path segment 百分号解码后 `[A-Za-z0-9_-]{1,128}`、尾斜杠/query/fragment 忽略）；标题/首行/excerpt/first prompt 规则；`ShareError`。 |
| `archive.rs` | ZIP 路由：`detect`/`open` 的 manifest 版本门与损坏/缺失兜底、会话条目谓词（`chat_sessions/*.json` 且不跨目录）、索引两种形状（数组 / `{"sessions":[...]}`）、索引损坏时 `verified=false` 继续、按索引排序（未入索引条目保持 ZIP 顺序）、缺失条目对账、`expected`。 |

### 关键语义（Rust 单测锁定）

- **时间线只在首个工具片段处初始化**：此前的 `THINK` 先入 `thinks`，初始化时按 `thinking* → response → template` 补进时间线；之后的 `RESPONSE/TEMPLATE/THINK` 实时追加。没有工具片段的 assistant 消息 `timeline` 为空（`reasoning` 仍保留，`THINK` 耗时累加）。
- **工具块**：`TOOL_SEARCH`→`web_search`、`TOOL_IMAGE_SEARCH`→`image_search`（`kind` 字段），`TOOL_OPEN`/`TOOL_FIND`→`deep_search` + `open_page`/`find_in_page`；`READ_LINK` 仅带 `signature` 的结果产出 `archive_read_link` 的 `ToolUse`（仅 url 非空）+ `FetchResult`（保留 signature）；`archive-{n}` 工具编号对所有工具类片段递增。
- **引用**：fragment 的 `references` 覆盖消息级引用表；消息结束时统一对所有 `Text` 块按最终引用表处理 `[reference:N]`：只取该序号首个 source 且有 URL 的生成 `Citation`，`citedText` 为标记前原文，所有标记从正文移除。USER 消息 timeline 恒为空。
- **状态/时间**：`FINISHED→DONE`；`INCOMPLETE/WIP→STOPPED`；`FAILED/TIMEOUT/CONTEXT_LENGTH_EXCEEDED→ERROR`；`CONTENT_FILTER→DONE` + `stopReason=refusal`；`TIMEOUT→timeout`；`CONTEXT_LENGTH_EXCEEDED→context_length_exceeded`。`inserted_at` 先按正秒数（含小数）再按 RFC 3339；消息缺时间回退 session `createdAt`；session 缺 `inserted_at` 用宿主 `now`，缺 `updated_at` 用 `insertedAt`；仅 pinned 时 `pinnedAt=updatedAt`。
- **标题/excerpt**：导出标题按 24 UTF-16 单元、仅前 32 个捕获头；分享预览标题：payload 非空且非 `Shared Conversation`（忽略大小写）→ 首个 USER 提问的首个非空行 → 宿主兜底标题；excerpt 为首个非空提问 trim 后 ≤160 UTF-16 单元；`messages` 为空 → `NoText`；`code`/`biz_code` 缺省不校验，出现且非整数 0（含 null/非数字）→ `Unavailable`。
- **ZIP 路由不对称（保留旧行为）**：manifest 合法但缺 `export_format_version` 时 `detect=false`、`open=not_deepseek`；manifest 不可读/非对象时才按目录形状回退（发现会话条目 → `detected=true`、`open=damaged`）。版本非整数/null → `unrecognised`；版本≠3 → `unsupported`。索引损坏/缺失只是 `indexVerified=false`，不阻断导入。
- **UTF-16 截断**：标题/excerpt/开头截断按 Kotlin `String.take` 的 UTF-16 单位；若截断点落在代理对中间，Rust 丢弃不完整字符（Kotlin 会产生孤立高代理，无法在合法 UTF-8/JSON 中表示）——仅影响极端 emoji/非 BMP 标题边界。

## 3. 性能与内存（相对旧 Kotlin 极限优化）

旧 Kotlin 已做到“两遍流式 + 单消息内存 + 图片流式落盘”。本次不是把整份 JSON/整条消息原文丢给 `serde_json`，而是把**流式解析也放进 Rust**：

1. 宿主每次只从 ZIP/文件读最多 64KB 字符块（`DeepSeekChunkReader`，不拆 UTF-16 代理对），通过 UniFFI 传入 `DeepSeekSessionScanner` / `DeepSeekShareScanner` / `DeepSeekMessageReader`。
2. Rust 事件解析器逐字符扫描，普通字符串直接以 `&str` 分片交给 handler；handler 不保留的字段（未知字段、第一遍的正文/思考、分享预览的正文）**不分配、不拼接**。`80MB` 级 REQUEST 内容在第一遍只保留前 64 个 UTF-16 单元（旧 `DeepSeekMemoryTest` 语义保留）。
3. 第一遍只保留 header 标量 + 轻量消息骨架；`plan` 仅处理骨架（O(消息数)），无正文。
4. 第二遍 `feed(chunk)` 在 Rust 内逐条完成解析 → 时间线/引用/映射，**消息闭合即产出** `BackupMessage` 草稿；`feed` 返回该块内完成的消息数组，Kotlin 逐条解析图片附件并 `sink` 写库，写完再喂下一块（天然背压）。
5. 峰值内存 = `64KB 块 + 当前单条消息正文/时间线 + 当前块内完成消息的草稿 + 宿主当前 Attachment`；与归档/会话总大小无关。图片仍按原路径流式落盘（`readImage` 的 100MB 流式测试保留），不整张读入。
6. 分享预览一次扫描即产出轻量消息 + 标题 + tree plan（旧实现先收集 `LightMessage` 再调计划）；分享导入复用同一 `MessageReader`（SHARE 模式）。
7. 残余复制：草稿以 JSON 过 FFI，消息正文会多一次 JSON 转义/解码；相比旧路径已消除整消息原文捕获、`JsonObject`/`serde_json::Value` 树与 Kotlin `JsonStream` 拷贝，峰值仍由单条消息决定。若后续要再压，可把草稿改 typed UniFFI Record（正文仍一次拷贝，省 JSON 转义/解析）。

限制/边界：`chat_session_index.json` 整段文本交 Rust 解析（元数据量级；排序/对账本身需 O(index) 内存，旧实现同样持有全部索引条目/JsonObject）；单条消息本身超大的极端场景仍与旧实现一样按消息大小占内存（外加草稿 JSON 副本）；manifest 保持 64KB 有界。

## 4. FFI（`crates/chat-core-ffi/src/deepseek_archive.rs` + `lib.rs` 仅加一行 `pub mod deepseek_archive;`）

对象（流式）：

- `DeepSeekSessionScanner()`：`feed(chunk)` / `finish() -> scanJson`。
- `DeepSeekShareScanner()`：`feed(chunk)` / `finish(shareId, fallbackTitle, now) -> previewJson`（`{title,messages,attachments,excerpt,plan}`）。
- `DeepSeekMessageReader(mode, planJson, sessionId)`：`mode = "EXPORT" | "SHARE"`；`feed(chunk) -> draftsJson`；`finish()`。

纯函数：

- `deepseekPlanSession(scanJson, sessionId, fallbackTitle, now) -> planJson?`（`{sessionId, header, kept:[{id,parentId}], variantIndex:[{id,variantIndex}], active, createdAt, repairs}`）。
- `deepseekBranchOf({messages:[{id,parentId}], currentId}) -> [ids]?`。
- `deepseekArchivePlan({manifestRaw?, indexRaw?, entries:[nonDirectoryNames]}) -> archivePlan?`（`{detected, open, version, expectedVersion, sessionEntries, expected, indexVerified, missing:[{id,title}], indexTitles}`）。
- `deepseekShareId(link) -> id?`。

错误：`DeepSeekError` → Kotlin `DeepSeekException`：`Parse(message)`（JSON/结构/计划错误）、`ShareUnavailable`（分享 code/biz_code 非 0 或预览扫描发现不可用）、`ShareNoText`（分享无消息）。宿主映射到现有 `R.string.deepseek_share_*` / `err_*` 文案；`Parse` 在导入中按会话/包失败处理。

绑定：由 `scripts/gen-bindings.sh` 生成（Kotlin + Swift），`--check` 通过。对象由 UniFFI Cleaner 管理生命周期；`finish()` 后再次调用返回 `Parse` 错误。

## 5. Kotlin 薄适配

| 文件 | 现在只做什么 |
| --- | --- |
| `DeepSeekHistory.kt` | ZIP 两遍驱动/进度/取消；第一遍调 `scanDeepSeekSession`（FFI）；第二遍 `readDeepSeekMessages`；图片按 `export_path` 流式读/落盘（`readImage` 原样保留）；`ImageRef`/`SessionScan/LightMessage/SessionPlan` 薄模型；`scanSession/planSession/branchOf/open/detect` 门面。 |
| `DeepSeekHistoryScan.kt` | `DeepSeekSessionScanner()` + `DeepSeekChunkReader` 64KB 块喂入 + scan JSON 解码。 |
| `DeepSeekHistoryPlan.kt` | `deepseekPlanSession` + plan JSON → `SessionPlan`（`kept` 保序、variant/active 映射）；非法树抛错。 |
| `DeepSeekMessageReader.kt` | `DeepSeekMessageReader(mode,...)` + 64KB 块喂入；逐批草稿解码并 suspend 回调。 |
| `DeepSeekHistoryMessage.kt` | `DeepSeek*Dto` 数据类 + `DeepSeekDraftDto.toBackupMessage(attachments)` 薄组装（无规则）。 |
| `DeepSeekHistoryOpen.kt` | 列 ZIP 条目、读 manifest（64KB 有界）/索引文本 → `deepseekArchivePlan`；按 `open` 状态码抛现有本地化异常 / 返回 null；组装 `DeepSeekStream`；`sessionIdOf`。 |
| `DeepSeekHistoryIo.kt` | `readBounded`（ZIP 有界读）、`DeepSeekChunkReader`（64KB、代理对不跨块）、图片上限常量。 |
| `DeepSeekShare.kt` | HTTP `contentRequest`/`download`/大小与状态码文案；`idFromLink` → FFI；`preview` 用 `DeepSeekShareScanner` 并映射 `ShareUnavailable/ShareNoText/Parse` 到现有文案；`ShareStream` 用 `readDeepSeekMessages("SHARE", ...)`。 |

未改：`ExternalBackup.kt` 的 DeepSeek 分支拒绝/路由注释、`ChatRepositoryImport.kt` 的 `DeepSeekHistory.open`/分享入口签名、`SettingsScreen*` 的链接/对话框调用点、`DeepSeekArchive.kt`（兼容导出 writer，P1-6 另项）。`JsonStream.kt` 仍被 OwnBackup/Chatbox 等使用，保留；DeepSeek 不再使用它。

`scripts/shared-rule-ownership.tsv` 中 DeepSeek 相关行仍为旧分类（文件名作为薄适配保留，避免 stale-row 检查失败）；需由 lead/guardrails 重新分类为 `RUST_WRAPPER`/`KEEP_PLATFORM` 并更新 `docs/SHARED-RULE-OWNERSHIP.md`。

## 6. 验证

- Rust：`cargo test --offline -p chat-runtime --lib deepseek_archive` → **19 passed**（`json` 6 + rules 13：扫描/计划/树修复/标题/时间/导出映射/时间线/状态/图片 ref/分享链接/预览/错误/归档路由）。`cargo test --offline -p chat-core-ffi --lib deepseek_archive` → **1 passed**（FFI 契约：链接、扫描→计划→逐块草稿、无效 plan、分享预览/拒绝、归档）。
- 全工作区：`cargo test --offline --workspace` → **637 passed**（core 99、runtime 459、core-ffi 71 单测 + 8 集成）。
- 绑定：`bash scripts/gen-bindings.sh` 后 `--check` → `BINDINGS_UP_TO_DATE`（新增 DeepSeek 对象/函数）。
- Kotlin/JVM：`DeepSeekHistoryTest`/`DeepSeekMemoryTest`/`DeepSeekShareTest`/`DeepSeekArchiveTest` 改为 FFI 契约/流式草稿断言（保留旧的树/变体/标题/时间/26MB 会话/80MB 首遍/100MB 图片/索引两形状/分享反例）；lead 统一验证：`:android-app:compileDebugKotlin` / `compileDebugAndroidTestKotlin` 成功，全量 JVM **233 suites / 2613 tests，0 failures / 13 skipped**（DeepSeek/Backup 定向与全量均全绿，见 ARCHITECTURE §6）。
- 设备：导出/导入/分享的设备回归由 lead 统一执行；`BackupCompatibilityRegression` 走 `DeepSeekArchive.writeTo` + `DeepSeekHistory.open` 闭环。

## 7. 残余风险 / 后续

1. **Rust 增量 JSON 解析器是新核心代码**：已用逐字符切分 fuzz 式测试（完整 fixture 逐字符 feed 与整段结果一致）、跨块转义/代理对、宽松尾逗号/控制字符、80MB 级忽略字符串测试；但未做正式 fuzz/属性测试与超大多 GB 文件基准。建议后续接入 cargo-fuzz/真实大包回归。
2. **UTF-16 截断边界**：见 §2（孤立代理对无法在 Rust String/JSON 中保留；与 Kotlin 仅在该极端数据上有差异）。
3. **分享导入第二遍也校验 `code`/`biz_code`**；若文件在预览与导入之间被改动，会按 `deepseek_share_unavailable` 失败。旧实现第二遍 `walk` 同样会因非 0 抛错。
4. **索引文本整段读入**（非流式）；超大索引（数十万会话）会占 O(index) 内存（对账本身需要）。如未来出现超大索引，可再提供 Rust 增量 index scanner。
5. **草稿 JSON 复制**：当前 FFI 仍用 JSON 字符串；typed Record 可作为后续优化（§3.7）。
6. **`DeepSeekArchive.kt`（导出 writer）** 仍在 Kotlin，属 P1-6；本次只保证 `DeepSeekArchiveTest`/`BackupCompatibilityRegression` 的“导出→导入”闭环不变。
7. **`scripts/shared-rule-ownership.tsv`/docs/SHARED-RULE-OWNERSHIP.md**：DeepSeek 行需重分类（未在本任务写范围；文件仍保留为薄适配，不影响检查器运行）。
8. 未 commit/push；未操作设备/模拟器；Kotlin 编译/JVM/设备结果由 lead 回填。
