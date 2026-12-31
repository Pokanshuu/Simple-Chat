# 文本 / TTS 分块（P2-3）

> 状态：Rust 规则、FFI 与单测已完成（2026-12-31）；Kotlin 薄适配与 JVM 测试已改好。**已由 lead 集成**：绑定已重生成（`textChunks`/`speechTextChunks`/`TextChunksSession`/`TextChunksAdvance`/`TextLayoutError`），Gradle/JVM/设备回归已运行，PENDING 19→5。

## 1. 结论与归属

P2-3 把长文本排版分块、TTS 朗读分块与流式增量分块缓存从 Kotlin 迁回 Rust；**`messagePage` 长消息分页窗口按约定留在宿主 UI**。

| 能力 | Rust（唯一来源） | FFI（`crates/chat-core-ffi/src/text_layout.rs`） | Kotlin |
| --- | --- | --- | --- |
| 单块切分（优先换行/硬切/代理对） | `text_layout::next_chunk` | 不直接导出（由下面两项使用） | — |
| 长文本分块 | `text_layout::text_chunks` | `text_chunks` → `textChunks` | `ui/chat/TextChunks.kt::textChunks`（FFI 薄适配 + 默认 2000） |
| TTS 分块 | `text_layout::speech_chunks` | `speech_text_chunks` → `speechTextChunks` | `ui/chat/SpeechChunks.kt::speechTextChunks`（FFI 薄适配；旧 `speechChunks` 符号已退役） |
| 增量分块缓存（流式） | `text_layout::ChunksSession`（`new`/`advance`） | 对象 `TextChunksSession`（`new(maxChars)`/`advance(text)`），记录 `TextChunksAdvance` | `TextChunks.kt::ChunksSession`（记录映射）→ `StreamingTextChunks`（展示列表/关闭） |
| 非法上限错误 | `text_layout::TextLayoutError::InvalidMaxChars` | `TextLayoutError` → `TextLayoutException` | 映射为 `IllegalArgumentException("maxChars must be >= 2")` |
| 长消息分页窗口 | **不进 Rust**（UI 展示派生） | — | `ui/chat/TextLayoutCore.kt::messagePage` + `MessagePage.kt`（`KEEP_PLATFORM`，`rule-relocation`） |

**留在宿主（非共享规则）**

- `messagePage` / `MESSAGE_PAGE_CHARS` / `LARGE_MESSAGE_CHARS` / `MessagePage`：分页是滚动与展示派生，两端 UI 可不同；`MessagePageTest` 原样保留。
- `TEXT_CHUNK_MAX_CHARS = 2000`：Compose 单个 `Text` 高度/命中约束的展示默认值；分块算法只消费调用方传入的 `maxChars`（由 Rust 校验 `>= 2`）。
- `StreamingTextChunks` 的展示列表 `sealed` 与 `closed` 生命周期；`close()` 释放原生对象。
- Compose 渲染（`ProcessText.kt`）、TTS 引擎调用（`SpeechOutput.kt`）不变。

## 2. 规则（Rust `chat_runtime::text_layout`）

所有偏移按 **UTF-16 code unit**（Kotlin `Char` 下标）计数。Rust `&str` → `encode_utf16()` 后按单元运算，再按合法边界切回 `String`；合法 Unicode 输入下与旧 Kotlin 逐单元等价，且硬切点不落在高/低代理位之间。

### 2.1 `nextChunk(text, start, maxChars)`

旧 Kotlin `TextLayoutCore.nextChunk` 的逐行移植：

1. `start >= len` → `("", len)`。
2. `limit = min(start + maxChars, len)`；`limit >= len` → 返回 `text[start..len]`，`next = len`。
3. 在 `[start, limit)` 内**从 `limit - 1` 向前**找最后一个 `'\n'`。
4. 找到且 `newline > start`：
   - 从 `newline` 向左走完连续 `'\n'` 得到 `runStart`；
   - 返回 `text[start..runStart]`，`next = runStart + 1`（**只消费第一个换行**，其余换行留在下一块开头，空行因此保留）。
   - 注意 `runStart == start` 时会返回**空块**且 `next = start + 1`；`text_chunks` 跳过空块但继续推进游标，会话同样推进。
5. 否则硬切：`end = limit`；若 `end > start + 1 && isLow(text[end]) && isHigh(text[end - 1])` 则 `end -= 1`（不拆代理对）。返回 `text[start..end]`，`next = end`。
6. `newline == start` 不算换行切点（旧 `newline > start` 条件），直接走硬切。

### 2.2 `text_chunks(text, maxChars)`

- `maxChars < 2` → `InvalidMaxChars`（**先校验**，空串也报错）。
- 从 `start = 0` 循环：`next_chunk`；非空块入列；`next >= len || next <= start` 时停止；否则 `start = next`。
- 空文本 → `[]`。
- 非末尾块不以换行结尾（换行由下一块 `Text` 的块边界承担）；块内可含换行（如窗口恰好到达文本末尾时保留其余内容）。

### 2.3 `speech_chunks(text, maxChars)`

- `maxChars < 2` → `InvalidMaxChars`；空文本 → `[]`。
- 简单硬切（**不优先换行**）：`end = min(start + maxChars, len)`；若 `end < len && isLow(text[end]) && isHigh(text[end - 1])` 则 `end -= 1`；输出 `text[start..end]`；`start = end`。
- 保留每个字符与代理对；每块 UTF-16 长度 `<= maxChars`，回退后可能短 1 个单元。

### 2.4 `ChunksSession`

状态与旧 Kotlin 完全一致（在 Rust 内部持有）：

- `max_chars`；`source`（上次完整文本）；`sealed_chunks`（已封口块）；`sealed_start`（未封口尾巴的 UTF-16 起点）；`reported`（已上报的封口块数）。
- `new(maxChars)`：`< 2` → `InvalidMaxChars`；初值 `source=""`、空列表、0、0。
- `advance(text)`：
  1. `reset = !text.starts_with(source)`；若 `reset` 清空 `sealed_chunks`、`sealed_start = 0`、`reported = 0`；
  2. `source = text`；
  3. `while sealed_start + max_chars < len`：`next_chunk(text, sealed_start, max_chars)`；非空块入 `sealed_chunks`；`next <= sealed_start` 时跳出；`sealed_start = next`；
  4. `newly_sealed = sealed_chunks[reported..]`（无新增则空）；`reported = sealed_chunks.len()`；
  5. `tail = ""`（`sealed_start >= len`）否则 `text[sealed_start..len]`；
  6. 返回 `{reset, newly_sealed, tail}`。
- 不变量：任意前缀的增量结果（累计 `newly_sealed` + `tail`）逐块等于 `text_chunks(prefix, maxChars)`；只追加时封口块不变、不重复上报；非前缀替换（含变短、或被空串替换）触发 `reset = true` 并从空缓存重建。
- 空串从全新会话开始：`"".starts_with("")` → `reset = false`，`newly_sealed = []`，`tail = ""`；若此前 `source` 非空，则空串是替换 → `reset = true`。

## 3. 旧边界怪癖（有意保留，勿擅自“修”）

旧 Kotlin（以及更早的 Rust）算法有几处可观察的边界行为。块边界决定 `Text` 节点拆分与 TTS 分句，属于跨端可观察结果；本次逐行移植并单测锁定，**未改变**。若未来确认要修，需两端一起改并补 golden：

| 输入 | `maxChars` | 旧/新输出 | 说明 |
| --- | --- | --- | --- |
| `"abc\nxyz"` | 4 | `["abc", "xyz"]` | 换行落在窗口末位 `limit - 1`，被优先切点消费 |
| `"abcd\nxyz"` | 4 | `["abcd", "\nxyz"]` | 换行在 `limit`（窗口外），硬切落在其前；换行留在下一块开头（旧行为：另起 `Text` 时可能多一空行） |
| `"\nabc"` | 3 | `["\nab", "c"]` | 换行恰在 `start`，不算优先切点，硬切落在 `\n` 后的行中 |
| `"a\n\n\nb"` | 3 | `["a", "\n\nb"]` | `runStart=1`、`next=2`；窗口覆盖到末尾，其余换行保留在下一块 |
| `"a\n\n\nb"` | 2 | `["a", "\nb"]` | 长换行 run：第二步产生空块并只消费一个换行；剩余换行数随窗口大小变化（旧行为） |
| `"\n" * 10` | 3 | `["\n\n\n"]` | 全换行输入：连续空块被跳过、游标推进，最终只剩末尾余量（旧行为） |

正常文案（不以换行为块起点、行宽不恰好卡在窗口边界）不受这些怪癖影响；现有 `TextChunksTest` 的“行结构不变”向量全部通过。

## 4. FFI 导出与 Kotlin 适配

`crates/chat-core-ffi/src/text_layout.rs`（`lib.rs` 仅新增 `pub mod text_layout;` 一行）。新增 2 个顶层函数、1 个对象（构造器 + `advance` 方法）、1 个记录、1 个错误枚举；**无其他类型**。`bindings/` 已由 lead 重生成。

| Rust（`#[uniffi::export]`） | 生成的 Kotlin（`com.simplechat.core`） |
| --- | --- |
| `text_chunks(text: String, max_chars: i32) -> Result<Vec<String>, TextLayoutError>` | `@Throws(TextLayoutException::class) fun textChunks(text: String, maxChars: Int): List<String>` |
| `speech_text_chunks(text: String, max_chars: i32) -> Result<Vec<String>, TextLayoutError>` | `@Throws(TextLayoutException::class) fun speechTextChunks(text: String, maxChars: Int): List<String>` |
| `TextChunksSession::new(max_chars: i32) -> Result<Arc<Self>, TextLayoutError>` | `TextChunksSession(maxChars: Int)`（构造器抛 `TextLayoutException`，`AutoCloseable`） |
| `TextChunksSession::advance(&self, text: String) -> TextChunksAdvance` | `fun advance(text: String): TextChunksAdvance` |
| `struct TextChunksAdvance { reset: bool, newly_sealed: Vec<String>, tail: String }` | `data class TextChunksAdvance(var reset: Boolean, var newlySealed: List<String>, var tail: String)` |
| `enum TextLayoutError { InvalidMaxChars }` | `sealed class TextLayoutException { class InvalidMaxChars : TextLayoutException() }` |

Kotlin 适配（均无第二套规则/回退）：

- `TextChunks.kt`
  - `textChunks(text, maxChars = TEXT_CHUNK_MAX_CHARS)`：`try { nativeTextChunks(text, maxChars) } catch (_: TextLayoutException) { throw IllegalArgumentException("maxChars must be >= 2") }`。
  - `ChunksSession(maxChars)`（从 `TextLayoutCore` 移入本文件）：构造时创建 `TextChunksSession(maxChars)`（捕获 `TextLayoutException` → `IllegalArgumentException`）；`advance(text)` 调用原生对象并把 `TextChunksAdvance` 映射为 `Advance(reset, newlySealed, tail)`；`close()` 关闭原生对象。
  - `StreamingTextChunks`：保留 `sealed` 展示列表与 `closed` 标志（`chunksOf` 的 `check(!closed)` 与旧错误消息 `"StreamingTextChunks is closed"` 不变）；`close()` 幂等并释放原生会话。
  - `TEXT_CHUNK_MAX_CHARS = 2000` 保留为平台默认值。
- `SpeechChunks.kt`：`speechTextChunks(text, maxChars)` → `nativeSpeechTextChunks`，同样把 `TextLayoutException` 映射为 `IllegalArgumentException`；旧 `assertThrows(IllegalArgumentException)` 语义不变。**命名**：旧 Kotlin 符号 `speechChunks` 已退役；为了避免与共享规则守卫的 `speechChunks` 精确探针冲突（其 Kotlin 侧正则 `\bspeechChunks\b` 会匹配任何对 FFI `speechChunks` 的 import/调用），FFI 导出取名 `speech_text_chunks`（生成 Kotlin `speechTextChunks`），Rust 规则函数仍是 `text_layout::speech_chunks`。调用点仅改符号：`SpeechOutput.kt:315` 与 `AutoReadAloudTest.kt`（2 处）→ `speechTextChunks(...)`，行为不变。
- `TextLayoutCore.kt`：删除 `nextChunk`/`textChunks`/`speechChunks`/`ChunksSession`，只保留 `messagePage`（算法逐字不变）；`MessagePage.kt` 未改，继续 `TextLayoutCore.messagePage(...)`。
- 调用点（`ProcessText.kt`、`SpeechOutput.kt`、`MessageListParts2.kt`、`MessageListParts3.kt`、`LargeMessageBody.kt` 等）签名不变，未改。

## 5. 测试

Rust（`cargo test --offline`，2026-12-31）：

- `crates/chat-runtime/src/text_layout.rs` 内联 **15** 项：
- 旧 `TextChunksTest` 全部向量（字符不丢、行结构、边界换行、硬切/换行切、代理对、空白行、现实长文块数、TTS 极限与 `maxChars` 校验）；
  - `maxChars` 边界：恰好 2000/2001/4000/4001、最小 2、`a😀b`/`😀a`/`a\nb`、超大上限；
  - `nextChunk` 边界表（`start` 越界、换行在 `limit-1`/`limit`/`start`、换行 run、空块游标、代理对）；
  - 旧边界怪癖（§3）逐项锁定；
  - `ChunksSession`：每 13 个 UTF-16 单元取前缀与一次性 `text_chunks` 逐块对拍、封口前缀保留、同文重复 advance 不重报、变短/替换 reset、reset 后再增长、硬切与代理对、空串/首步。
- `crates/chat-core-ffi/src/text_layout.rs` 内联 **3** 项：FFI 顶层函数契约（旧向量、TTS 自动朗读向量、非法上限 `0/1/-1/i32::MIN`）、对象 `TextChunksSession` 前缀对拍与构造错误、封口/reset 矩阵。
- 计数（本次收尾时的点测，其他代理仍在并发加测试）：`text_layout` 专项 `chat-runtime` **15 passed**、`chat-core-ffi` **3 passed**；全量 `chat-runtime` **604 passed**、`chat-core-ffi` **85 passed** + 8 集成、`chat-core` 133；全工作区 **830 passed, 0 failed**。`python scripts/check_core_boundaries.py` → `CORE_BOUNDARY_CHECKS_PASSED`；`python scripts/check_shared_rule_ownership.py` → `SHARED_RULE_OWNERSHIP_CHECKS_PASSED` 且 `double implementation: 0 warning(s)`（TSV 已由 lead 重分类，PENDING 19→5）。

Kotlin 测试（保留原断言语义 + 新增 FFI 契约）：

- `TextChunksTest`（原 15 项保留；新增 3 项）：直接调 `textChunks`/`speechTextChunks` FFI 断言旧向量与边界、旧怪癖、非法上限的 `TextLayoutException` 与薄适配 `IllegalArgumentException` 映射；原 `speechChunks(...)` 调用改为包装 `speechTextChunks(...)`，断言向量不变。
- `StreamingTextChunksTest`（原 9 项保留；新增 2 项）：直接驱动 `TextChunksSession`（前缀对拍、首步/替换 reset、非法构造错误）；封口前缀保留与替换重建。
- `MessagePageTest`、`SpeechTextTest`、`SpeechDrainTest` 未改；`AutoReadAloudTest` 仅把 2 处 `speechChunks(...)` 调用改为 `speechTextChunks(...)`（经薄适配走 FFI），断言不变。

**已做的额外编译检查（非 Gradle）**：把 `TextChunks.kt`、`SpeechChunks.kt`、`TextLayoutCore.kt`、`MessagePage.kt` 及 `TextChunksTest.kt`、`StreamingTextChunksTest.kt`、`MessagePageTest.kt` 拷到临时目录，用 Gradle 缓存里的 `kotlin-compiler-embeddable 2.4.10` 针对按 §4 预期签名编写的 `com.simplechat.core` 桩（`TextChunksSession`/`TextChunksAdvance`/`TextLayoutException`/`textChunks`/`speechTextChunks`）编译，`kotlinc` 退出码 0、生成 16 个 class。真实绑定生成后仍需 Gradle 编译确认。

**未执行（按分工交 lead）**

- `bash scripts/gen-bindings.sh` / `--check`：新增 2 个顶层函数、1 个对象、1 个记录、1 个错误枚举；Kotlin/Swift 绑定待更新（Kotlin 新 import 在此之前无法解析）。
- Gradle：`:android-app:compileDebugKotlin`、`compileDebugAndroidTestKotlin`、`testDebugUnitTest --tests "com.simplechat.app.ui.chat.TextChunksTest" --tests "com.simplechat.app.ui.chat.StreamingTextChunksTest" --tests "com.simplechat.app.ui.chat.MessagePageTest" --tests "com.simplechat.app.ui.chat.AutoReadAloudTest"`（以及全量回归）。
- 设备/模拟器。

## 6. TSV / 文档待办（lead）

本任务未改 `scripts/shared-rule-ownership.tsv`、`scripts/check_shared_rule_ownership.py`、`docs/SHARED-RULES.md`、`docs/ARCHITECTURE.md`。建议：

| path | owner | rust_module_or_ffi | reason（摘要） |
| --- | --- | --- | --- |
| `ui/chat/SpeechChunks.kt` | `RUST_WRAPPER` | `chat_runtime::text_layout \| speechTextChunks` | RUST 规则薄适配：TTS 分块（硬切、不拆代理对、`maxChars` 校验）由 Rust 决定；Kotlin 只映射 `InvalidMaxChars` → `IllegalArgumentException`；旧 `speechChunks` helper 已删除/改名，无 fallback；test: TextChunksTest, AutoReadAloudTest |
| `ui/chat/TextChunks.kt` | `RUST_WRAPPER` | `chat_runtime::text_layout \| textChunks, TextChunksSession.advance` | RUST 规则薄适配：长文本分块/增量会话（封口、tail、reset、UTF-16 边界）由 Rust 决定；Kotlin 只保留默认 2000、展示列表、关闭状态与异常映射；无 fallback；test: TextChunksTest, StreamingTextChunksTest |
| `ui/chat/TextLayoutCore.kt` | `KEEP_PLATFORM` | `-` | `ui-state: 仅保留长消息分页窗口 messagePage（8,000 单元一页、不拆代理对、跨页搜索命中整段）；分块规则已迁 Rust text_layout；rule-relocation: 原 Rust chat_ui::text_layout 的分页展示派生按 P2-3 留平台（两端 UI 可不同）；test: MessagePageTest` |

- 三行原为 `SHARED_RULE_PENDING`（P2-3）；改完后 `PENDING_BASELINE` 删除 `SpeechChunks.kt`、`TextChunks.kt`、`TextLayoutCore.kt` 三项，`PENDING_BUDGET` 相应 −3（`python scripts/check_shared_rule_ownership.py --update-baseline`；`TextLayoutCore.kt` 以 KEEP_PLATFORM 保留行，不再在 PENDING 集合中）。
- `TextLayoutCore.kt` 注释含 “former Rust”，按守卫规则必须 `KEEP_PLATFORM` + reason 含 `rule-relocation`（上表已给）。`TextChunks.kt`/`SpeechChunks.kt` 已不含 relocation 标记（RUST_WRAPPER 不允许）。
- 旧 `speechChunks` 重复实现探针（`\bpub\s+fn\s+speech_chunks\b` in Rust × `\bspeechChunks\b` in Kotlin）：Rust 仍命中 `text_layout::speech_chunks`，Kotlin 生产代码已无 `\bspeechChunks\b`（FFI 名为 `speechTextChunks`、包装为 `speechTextChunks`、调用点 `speechTextChunks`、无 `speechChunks` 字面 import），因此应变为 `clear (Rust owns it; no Kotlin leftover)`；若仍报警，检查是否漏了某个 `speechChunks` 引用或探针未排除 `com.simplechat.core` import。
- `MessagePage.kt` 行无需改（仍 `KEEP_PLATFORM` + `rule-relocation`，refs `-`）。
- `docs/SHARED-RULES.md` §2.1/§3 P2-3、`docs/ARCHITECTURE.md` 的分块归属可同步为：分块在 `chat_runtime::text_layout`，`messagePage` 留平台。

## 7. 风险与残余

- **未在真实绑定上编译**：Kotlin 代码按 §4 预期签名编写，并用桩编译通过；若生成器对“可失败构造器/错误枚举/对象方法”的命名或 `@Throws` 与预期有差异，只需按实际绑定微调 import/构造调用（位置参数、无命名参数依赖）。
- **未配对代理项**：旧 Kotlin 字符串可含孤立代理位并在分块中保留；经 UniFFI `String` 传参会转成合法 UTF-8（孤立代理位通常被替换为 U+FFFD）。正常聊天/思考/朗读文本不含孤立代理位；成对 emoji 逐项一致。
- **流式全量文本跨 FFI**：`advance(text)` 每帧仍需把当前完整文本从 Kotlin 传给 Rust（UniFFI 字符串拷贝，旧实现也每帧传完整 `String` 并在 Kotlin `startsWith`/`substring`）；Rust 侧为对齐 UTF-16 下标每帧 `encode_utf16` 一次，增量收益仍在“只重切未封口尾 + 不重新上报封口块”。若后续成为热点，可改增量 feed/复用缓冲（需同步改接口与两端测试）。
- **默认上限 2000 留在 Kotlin**：Compose `Text` 的显示约束，iOS 可使用不同默认值；分块语义只依赖传入的 `maxChars`。
- **旧边界怪癖（§3）被保留**：如产品确认要修（例如让硬切落在换行前、或让 `newline == start` 生效），会改变块边界与空行行为，需两端一起决策并更新 golden；本次不擅自改变。
- **`messagePage` 留平台**：本次未迁；iOS 需按相同算法（8,000 单元/页、边界回退代理对、跨页命中整段）实现并复用 `MessagePageTest` 向量；已在 `MessagePageTest` 保留。
- **并发编辑**：`crates/chat-runtime/src/lib.rs` 与 `crates/chat-core-ffi/src/lib.rs` 同时被其他代理追加模块；本轮分别只加 `pub mod text_layout;` 一行（已确认与 `auto_read`/`search_consistency`/`preset_catalog`/`chat_presentation` 等共存）。
