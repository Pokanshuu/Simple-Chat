# 分享图文本计划与分块（P2-1）

> 范围：`ui/chat/ShareRenderPlan.kt` 的 `shareImageTextItems` / `boundedShareChunks` /
> `shareRenderPlan` / 严格 JSON 解码，以及 `ShareRenderBlocks.kt` 的 `shareImageText` /
> `boundedShareChunks` / `shareSectionUsesMarkdown` 规则。迁移后规则单一来源是 Rust
> `chat_runtime::p13_content::share_render`；Kotlin 只保留 JSON/DTO 薄适配、Markdown 块布局、
> Canvas/CoreGraphics 渲染与资源文案。

## 1. 文件与归属

| 层 | 文件 | 职责 |
| --- | --- | --- |
| Rust 规则 | `crates/chat-runtime/src/p13_content/share_render.rs` | `image_text`（reasoning/text 分组）、`bounded_chunks`（UTF-16 分块）、`section_uses_markdown`、`plan`（严格 serde 解码 + JSON 响应） |
| Rust 测试 | `crates/chat-runtime/src/p13_content/share_render_tests.rs` | 13 项：旧 6 向量、严格解码、Kotlin 空白语义、range/代理对/超长文本/极大 limit、section 真值表 |
| FFI（新） | `crates/chat-core-ffi/src/share_render.rs` | `share_render_plan` / `share_section_uses_markdown`；`lib.rs` 仅加 `pub mod share_render;` |
| Kotlin 包装（新） | `ui/chat/ShareRenderBridge.kt` | **RUST_WRAPPER**：`ShareImageText` DTO、`shareImageText`、`boundedShareChunks`、`shareSectionUsesMarkdown` 薄包装；无规则/fallback |
| Kotlin 块布局 | `ui/chat/ShareRenderBlocks.kt` | **KEEP_PLATFORM（compose-layout）**：`ShareRenderBlock` + `shareRenderBlocks`（IntelliJ GFM/Markdown AST + 数学分段 → Text/Formula/Table 块，供 Canvas/Compose 渲染） |
| 删除 | `ui/chat/ShareRenderPlan.kt` | 纯 Kotlin 规则副本与请求类型/严格解码 helper 全部删除（`ChatUiJsonSupport.kt` 的通用 JSON helper 仍为其他 UI 状态机保留，本次未改） |
| Kotlin 测试 | `ui/chat/ShareRenderBlocksTest.kt` | 直接调用生成绑定 `shareRenderPlan`（FFI 契约）；旧 6 向量/严格解码/边界测试保留；新增 Kotlin 空白语义、range 越界、代理对 fallback 用例 |
| 未改调用点 | `MessageShareImages.kt`、`MessageShareTest.kt`、`NativeShareRenderRegression.kt` | 同包调用 `shareImageText` / `boundedShareChunks` / `shareRenderBlocks` / `shareSectionUsesMarkdown`，签名不变；样式/表/公式渲染逻辑不动 |

`ShareRenderBlocks.kt` 的 Markdown 块拆分依赖 `ui.markdown` 文档对象（`normalizedMarkdownDocument` /
`inlineMathDocument` / `tokenRanges`）与 IntelliJ Markdown 解析器，属于渲染前布局而非双端共享文本规则；
因此拆为上述两个文件，TSV 可分别标 `RUST_WRAPPER` 与 `KEEP_PLATFORM`。

## 2. FFI 契约（wire 不变）

```rust
#[uniffi::export]
pub fn share_render_plan(request_json: String) -> Option<String>;

#[uniffi::export]
pub fn share_section_uses_markdown(user: bool, excerpt: bool, reasoning: bool) -> bool;
```

生成后的 Kotlin/Swift 名称：`shareRenderPlan(requestJson: String): String?`、
`shareSectionUsesMarkdown(user, excerpt, reasoning): Boolean`。`share_render_plan` 的 JSON
请求/响应形状与旧 `shareRenderPlan` / Kotlin 移植版完全一致：

- `{"op":"imageText","content":...,"assistant":bool,"hideReasoning":bool,"reasoning":optional string,"timeline":[values]}` → `{"items":[{"text":...,"reasoning":bool}]}`
- `{"op":"boundedChunks","text":optional string,"limit":i64,"protected":[{"first":i64,"last":i64}]}` → `{"chunks":[string]}`
- 未知 op / 非法请求 → `null`（fail closed）。

严格解码与 Kotlin `ChatUiJsonSupport`（原 serde 口径）一致：缺失字段用默认值（`op`/`content` 空串、
`assistant`/`hideReasoning` false、`timeline`/`protected` 空、`text`/`reasoning` null、`limit` 缺省即失败）、
显式 `null`/引号数字/布尔当数字/小数/错误数组或对象形状均拒绝、未知字段忽略；
另外显式要求 **JSON 根必须是对象**（拒绝 serde 位置式 `["imageText",...]`，与 Kotlin 旧严格解码一致）。

## 3. 规则与兼容修正

### imageText
- `hideReasoning || !assistant` → 只输出 `content` body。
- 否则时间线存在 `type=="thinking"` 且 `thinking` 非空白的块 → 按顺序合并相邻 thinking/text；
  连续同组拼成一个 item（`First thoughtSecond thought`），空 text 不置 `hasAnswer`；
  tool/未知块丢弃且不输出 `signature` 等私有字段；末尾若无任何非空 text 则追加 `content` body。
- 时间线没有非空白 thinking → legacy `reasoning` 仅在非空白时作为 reasoning item 前置，再输出 body。
- 空白判断按 **Kotlin `String.trim()`**：等于 Java `Character.isWhitespace || isSpaceChar`
  （含 NBSP U+00A0、U+2007、U+202F、U+001C–U+001F；**不含** U+0085，与 Rust `char::is_whitespace` 不同）。
  `share_render.rs` 用显式 `kotlin_is_whitespace` 复刻，由对拍与单测锁定。

### boundedChunks
- 按 UTF-16 code unit（`encode_utf16`）分块，每块 ≤ `limit`；`limit` 缺失/<2 → fail closed。
- 窗口内最后一个 `\n` 若严格位于 `start + limit/2` 之后，优先切在换行后（含换行本身）。
- protected ranges（升序假设同旧实现）：跳过 `last < end` 的已过 range；若当前 range 与窗口重叠：
  - `first > start` → 在 `first` 前切（保护整个 range 完整落入下一块）；
  - 否则（range 已在窗口开始前开始）→ 切到 `last+1`，并夹到文本长度（Kotlin 移植版新增的防越界裁剪，Rust 保留）。
- 切点落在高代理+低代理之间（`end-1` 高、`end` 低）→ `end -= 1`，绝不拆代理对；若导致空块，
  回退窗口并按同一代理规则再检查一次（见下）。
- 空/缺失 `text` → `{"chunks":[]}`；极大 `limit` 不会溢出（`saturating_add` + `try_from`）。

### 与旧 Kotlin 的已知差异（仅 1 类病态输入，已锁定）
对拍 7,167 个请求（imageText 矩阵、chunk 矩阵、严格解码、随机 fuzz）：
- **7,102** 个请求与迁移前 Kotlin **语义完全一致**（2,795 个仅 JSON 对象 key 顺序不同，解析后相等）；
- **65** 个病态请求不同：`protected.last == Long.MAX_VALUE`（或乱序 range）触发旧 Kotlin
  `end <= start` 回退时，窗口恰好落在代理对中间；旧 Kotlin 回退后不再检查代理对，切出孤立代理
  （JSON 输出被替换为 `?`，丢字符）；Rust 在回退路径也执行代理保护，提前一位切分并保持无损。
  例：`text="a😀b", limit=2, protected=[{first:0,last:9223372036854775807}]` →
  Rust `["a","😀","b"]`；旧 Kotlin 输出含孤立高代理。这是有意的安全修正（Rust UTF-8 也不能表示孤立代理），
  其余 range/代理对边界全部一致。

### sectionUsesMarkdown
`!reasoning && (!user || excerpt)`，直接 FFI 返回 Bool；Kotlin 不再保留公式。

## 4. 验证

- `cargo test --offline -p chat-runtime --lib share_render` → **13 passed**（最终 core 上运行通过）。
- `cargo test -p chat-core-ffi --lib share_render` → **1 passed**（最终 core 上运行通过）。
- 对拍：旧 Kotlin `ShareRenderPlan.kt` + `ChatUiJsonSupport.kt` 原文件用 Kotlin 2.4.10 编译为独立 oracle，
  Rust `plan` 为另一侧；7,167 请求：7,102 语义一致、65 病态代理差异（见 §3）、0 崩溃/异常。
  证据：`artifacts/p21-share-render/`（`diff_summary.json`、`mismatches.json`、oracle/驱动源码）。
- Kotlin：`ShareRenderBridge.kt` + `ShareRenderBlocksTest.kt` 用本地 stub + 真实 Kotlin 2.4.10 编译
  `COMPILE_EXIT=0`（仅语法/签名；真实绑定由 lead 重生成）。
- 未运行 Gradle/模拟器/设备；`ShareRenderBlocks.kt` 类型由 lead 的 `compileDebugKotlin` 覆盖。

## 5. 待 lead

1. 重生成绑定：新增 `shareRenderPlan`、`shareSectionUsesMarkdown`（以及 `share_render` FFI 模块；
   无新 record/enum）。注意 Kotlin 旧 `ShareRenderPlan.kt` 已删除，绑定未生成前 `ShareRenderBridge.kt` 与
   `ShareRenderBlocksTest.kt` 的 `com.simplechat.core.*` import 会解析失败（预期）。
2. TSV / 基线：
   - 删除 `ShareRenderPlan.kt` 行与 `PENDING_BASELINE` 中该路径；
   - 新增 `ShareRenderBridge.kt` → `RUST_WRAPPER`，模块 `chat_runtime::p13_content::share_render`，
     FFI `shareRenderPlan, shareSectionUsesMarkdown`；
   - `ShareRenderBlocks.kt` → `KEEP_PLATFORM`，原因 `compose-layout: 分享图 Markdown/公式/表格块拆分（IntelliJ GFM AST + 数学分段）供 Canvas/Compose 渲染；文本/分块规则已由 Rust shareRenderPlan 提供；test: ShareRenderBlocksTest, MessageShareTest`；
   - PENDING 由 5 → 3（另两项由 P1-6/P1-2 代理处理）。
3. 编译/测试：`compileDebugKotlin`、`compileDebugAndroidTestKotlin`；定向
   `ShareRenderBlocksTest`、`MessageShareTest`；全量 JVM；如跑设备回归再跑 `NativeShareRenderRegression`。
4. 共享文档：`docs/SHARED-RULES.md` P2-1 标已落地（本任务只新增本文档，未改共享 docs/TSV/bindings）。
5. 并行注意：本任务期间 `crates/chat-runtime/Cargo.toml` 被 P1-6 代理加入 `icu_normalizer = "2"`，
   `cargo test` 解析时 `Cargo.lock` 已更新（含 utf16_iter/write16 下载）；且
   `p13_content/export_formats.rs` 的 `#[cfg(test)] mod tests;` 暂缺 `export_formats_tests.rs`，
   导致当前 `chat-runtime --lib` 全量测试暂时无法编译（非本任务文件）。本任务最终 share_render
   单测/FFI 单测在文件出现前已通过，FFI 单测在出现后仍可独立通过。
