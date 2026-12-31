# 模型能力目录与推导（P0-7，已迁入 Rust）

- 状态：Rust + FFI + 全表 golden 完成并通过；Kotlin 薄适配与 JVM FFI 契约测试已写完，等待 lead 统一 Gradle 编译/JVM 测试。
- 任务：`task-21`（P0-7）。设计依据见 [SHARED-RULES.md](SHARED-RULES.md) §P0-7。
- 边界：本页只记录 P0-7 的设计、验证与剩余项；其它任务（P0-5 提示词、P0-6 上下文/工具、备份/UX）见各自文档。

## 1. 单一来源与边界

模型能力目录与推导规则只在 Rust；Kotlin/Swift 只保留平台实体与类型映射：

| 层 | 位置 | 职责 |
| --- | --- | --- |
| 纯规则 | `crates/chat-core/src/model_registry.rs` | 内置表、`find/resolve_model_info`、`picker_models`、`merge_models`、Gemini/Claude/GPT/legacy 基线、effort/clamp、`ClaudeAdaptiveModel`、`ProviderKind` 默认 base/model/auth |
| 归一化（共享） | 同上（`normalized_gemini_model` / `normalized_open_ai_model`） | 原 `chat-runtime::image_route` / `search_route` 的函数移到 `chat-core`，runtime 侧 `pub use chat_core::model_registry::...` 保持旧路径/旧测试 |
| UniFFI 适配 | `crates/chat-core-ffi/src/model_registry.rs` | 新文件；只做 record/map 转换与导出，不含规则。`lib.rs` 仅增加 `pub mod model_registry;` |
| Kotlin 平台实体 | `app/src/main/java/com/simplechat/app/net/Provider.kt` | 保留 `ProviderKind` 枚举、`ReasoningWire`、`ModelInfo` 数据类、`ModelCatalog` 薄适配、`ProviderConfig`、URL/通道/请求头等平台职责 |
| Kotlin 现代基线适配 | `app/src/main/java/com/simplechat/app/net/ModernModelCatalog.kt` | 保留 `ClaudeAdaptiveModel` 平台视图与 `claudeAdaptiveModel` 薄适配；Claude/GPT 基线规则不再在 Kotlin |
| 远端 listing | `net/RemoteModelCatalog.kt` | 不变：`parseModelListing` 仍由既有 Rust `chat-core::model_catalog` 解析（P0-7 之前已在 Rust） |

依赖：`chat-core` 新增 `regex.workspace = true`（供归一化与日期快照正则）；`chat-core-ffi` 依赖集合未变，仍通过边界脚本。

## 2. 规则（与迁移前 Kotlin 逐条对齐）

### 2.1 内置表

- `known_models(DEEPSEEK)`：2 行（`deepseek-flash`、`deepseek-v4-pro`），全为 `supports_thinking=true`，仅 flash 支持识图，窗口 1,000,000。
- `known_models(OPENCODE_GO)`：32 行（DeepSeek/Kimi/GLM/MiMo/Qwen/Grok/MiniMax/HY/LongCat），能力与窗口按旧表逐行迁移。
- `known_models(CUSTOM)`：空。
- 合计 **34 行**；跨表唯一 id **32 个**（两张表重叠 `deepseek-flash`、`deepseek-v4-pro`）。
- `all_known`：DeepSeek 表在前、OpenCode Go 在后，**先到先得**（不用后写覆盖的 map 语义）。
- `ProviderKind` 默认值（原 `ProviderKind` 构造参数）：
  - `DEEPSEEK`: base `https://api.deepseek.com`，model `deepseek-flash`，models 需鉴权；
  - `OPENCODE_GO`: base `https://opencode.ai/zen/go/v1`，model `deepseek-v4-flash`，models 无需鉴权；
  - `CUSTOM`: base/model 为空，models 需鉴权。

### 2.2 `resolve_model_info`（旧 `ModelCatalog.find`）

输入：`provider_kind`、`model_id`、`context_windows`、`metadata`、`overrides`（map 键均为**精确、区分大小写**的原始 `model_id`）。

顺序：

1. `normalized = model_id.lowercase()`；`canonical = normalized.removePrefix("deepseek/")`。
2. baseline = 当前服务商表 → `all_known[canonical]` → `compatible_baseline(normalized)`。
3. 字段合并优先级：
   - `supportsVision`: manual.vision > remote.supportsVision > baseline > false
   - `supportsThinking`: manual.thinking > remote.supportsThinking > baseline > false
   - `contextWindow`: manual(>0) > contextWindows[id](>0) > baseline > 128,000
   - `maxOutputTokens`: remote > baseline（manual 无此字段）
   - `displayName`: remote.name > baseline.displayName > modelId
   - `reasoningWire`: manual > remote > baseline > `EFFORT`
   - `effortLevels`: remote，但如果 `manual.thinking == true && remote.supportsThinking == false` 则丢弃 remote levels 回退 baseline；否则 baseline
   - `completionTokenField`: `baseline.completionTokenField == true && wire == EFFORT`
4. 未知模型：id 原名、显示名即 id、vision/thinking=false、128,000、无 maxOutput/effortLevels、wire=`EFFORT`、completion=false。

### 2.3 基线与 effort / clamp

- Gemini 基线：`normalized_gemini_model` 后命中各 `geminiEfforts` 或 1M 集合 → vision+thinking、1,048,576、maxOutput 65,536、wire `EFFORT`；各型号 effort 档位与旧表一致（含 `gemini-3.8-flash-high`、`gemini-4-hydrogen`、`gemini-3-pro` 等分支）。
- Claude：`claude_adaptive_model`（adaptive 型号 → context/output/efforts/`acceptsTemperature`/`explicitDisplay`/`canDisableThinking`）；`modern_claude_baseline` 还覆盖 4.5/4/3.7 家族（200,000；haiku-4-5/opus-4-1/opus-4 为 32,000，其余 64,000）。
- GPT：`modern_gpt_baseline` 的 context/output/efforts/completionTokenField 逐项迁移；`chat-latest` 与 `gpt-5-search-api` 特例保留。
- legacy：`deepseek-chat`、`deepseek-reasoner`/`deepseek-r1`、`deepseek-v4.1-flash`、`gpt-4o*`、`gpt-4.1*`、`o3`/`o4-mini`；`compatible_baseline` 的 legacy 日期裁剪仅去 `-YYYY-MM-DD`（与旧实现一致，区别于 `normalized_open_ai_model` 的可选连字符）。
- `resolve_reasoning_effort`：请求为空 → null；无档位 → 原样返回；有档位 → 保留已选（且非 off）；否则在已启用档位中按 `minimal,low,medium,high,xhigh,max,ultra` 找最近（并列取**advertised 列表靠前**者）；都不可比 → 第一个启用档位。
- `minimum_required_effort`：非 thinking 或 wire≠EFFORT → null；Gemini 3*/4-*/2.5-pro 或 modern GPT 才可能非 null；档位含 off → null；无档位且 mandatory Gemini → `low`；**保留旧实现细节**：从 GPT 基线补出档位但 `effortLevels` 为空时，`resolve("minimal")` 走“无档位原样返回”分支（结果 `minimal`）。
- `disabled_reasoning_effort`：显式档位里第一个 off 档（`none`/`off`/`disabled`）优先，否则 `minimum_required_effort`。
- `clamp_output_tokens`：请求 ≤0 或 null → null；否则 `min(requested, maxOutput)`；maxOutput 未设则请求原样（含 maxOutput≤0 的旧边界行为，golden 已锁定）。

### 2.4 picker / merge

- `picker_models`：远端 id 先 `trim`、丢空、按服务端顺序去重，再追加当前服务商内置 id（去重），逐个 `find`；`CUSTOM` 且远端为空 → 空列表。
- `merge_models`：远端列表为空 → 当前服务商内置表；否则逐项 `find`（**不 trim、不去重**，与旧 `merge` 一致）。

## 3. FFI 导出

Rust 签名见 `crates/chat-core-ffi/src/model_registry.rs`；UniFFI 自动转为 Kotlin camelCase（已在 `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` 生成）与 Swift：

Record（`com.simplechat.core`）：

- `ModelInfo(id, displayName, supportsVision, supportsThinking, contextWindow, maxOutputTokens?, effortLevels?, reasoningWire, completionTokenField)`
- `RemoteModelMetadata(name?, supportsVision?, supportsThinking?, effortLevels?, reasoningWire?, maxOutputTokens?)`
- `ModelCapabilityOverride(vision?, thinking?, contextWindow?, reasoningWire?)`
- `ClaudeAdaptiveModel(contextWindow, outputTokens, efforts, acceptsTemperature, explicitDisplay, canDisableThinking)`

函数（Kotlin 名）：

- `defaultContextWindow(): Int`
- `providerDefaultBaseUrl(providerKind): String`、`providerDefaultModel(providerKind): String`、`providerModelListNeedsAuth(providerKind): Boolean`
- `knownModels(providerKind): List<ModelInfo>`
- `resolveModelInfo(providerKind, modelId, contextWindows, metadata, overrides): ModelInfo`
- `mergeModels(providerKind, remoteIds): List<ModelInfo>`
- `pickerModels(providerKind, remoteIds, contextWindows, metadata, overrides): List<ModelInfo>`
- `clampOutputTokens(requested, maxOutputTokens): Int?`
- `resolveReasoningEffort(requested, effortLevels): String?`
- `minimumRequiredEffort(modelId, supportsThinking, reasoningWire, effortLevels): String?`
- `disabledReasoningEffort(modelId, supportsThinking, reasoningWire, effortLevels): String?`
- `compatibleBaseline(modelId): ModelInfo?`、`modernClaudeBaseline(modelId): ModelInfo?`、`modernGptBaseline(modelId): ModelInfo?`
- `claudeAdaptiveModel(modelId): ClaudeAdaptiveModel?`

Wire 在 FFI 边界用字符串（`DEEPSEEK`/`EFFORT`/`REASONING_OBJECT`/`ENABLE_THINKING`）；Kotlin `ReasoningWire.valueOf` / `.name` 映射。Swift 绑定已包含同名函数/结构（`bindings/swift/ChatCoreFFI.swift`），iOS 可直接调用。

## 4. 全表 golden 对拍

- 文件：`crates/chat-core/src/model_registry_golden.json`（778,155 字符 / 约 760 KB，已入库）。
- 来源：把迁移前 `net/Provider.kt`（`ProviderKind` 以外纯规则：`ReasoningWire`、`ModelInfo`、`ModelCatalog`）与 `net/ModernModelCatalog.kt` 逐字复制为独立 Kotlin 文件，用 Gradle 缓存中的 `kotlin-compiler-embeddable 2.4.10` + `kotlin-stdlib 2.4.10` 编译并实际执行旧规则导出；**不是手写期望值**。两个已由 Rust 拥有的归一化函数在 harness 中按 `image_route`/`search_route` 原语义提供（并保持 Rust 原单测）。
- 覆盖（比较项 **2,650** + 内置表 **34 行**）：

| 分组 | 数量 | 覆盖 |
| --- | ---: | --- |
| `knownModels` | 34 行（2+32） | 全部内置行字段逐一比较 |
| `find` | 252 | 32 个已知 id × 3 种 provider；全部基线/legacy/未知/大小写/`deepseek/` 前缀；remote metadata、manual override、contextWindows 优先级；`effortLevels` 回退条件；空/非法/大小写键；远程 maxOutput 等 |
| `picker` | 16 | 空远端（3 种 provider）、trim/空串去重、远端顺序、内置追加、metadata/override |
| `merge` | 9 | 空远端回退、未知模型、不 trim、provider 表优先级 |
| `compatibleBaseline` | 123 | 全 Gemini/Claude/GPT/legacy/未知/混合大小写/`openai/` 前缀 |
| `claudeAdaptive` | 28 | adaptive 全集、日期快照、`anthropic/`、点号、大小写、非 adaptive |
| `clamp` | 60 | null/负/0/边界/maxOutput 0/负/未设 |
| `resolveEffort` | 894 | 19 组档位 × 16 种请求（含 off/未知/大小写/空）+ 真实模型 × 10 请求 |
| `minimumEffort` | 634 | 全部已知+基线模型；Gemini/GPT/未知探针 × 档位；wire/thinking 组合 |
| `disabledEffort` | 634 | 同上输入，含显式 off 档与 minimum 回退 |

- 结果：`cargo test --offline -p chat-core model_registry` **7 passed**（含 5 个 golden 分组断言 + 2 个独立契约断言），0 failed。

## 5. Kotlin 适配

### 5.1 `Provider.kt`

- `ProviderKind`：枚举只保留 `nameRes` + UI 显示的 `displayName`；`defaultBaseUrl`/`defaultModel`/`modelListNeedsAuth` 改为属性委托 `providerDefaultBaseUrl/providerDefaultModel/providerModelListNeedsAuth`（无本地默认表）。
- `ReasoningWire`：保留枚举（`@Serializable` 与序列化契约）；`offLevels` 仅作 UI 兼容常量保留，规则方法不再读取它（见 §7）。
- `ModelInfo`：字段/默认值不变；`clampOutputTokens`、`disabledReasoningEffort`、`minimumRequiredEffort`、`resolveReasoningEffort` 全部委托 FFI；`DEFAULT_CONTEXT_WINDOW` 改为 getter 属性，委托 `defaultContextWindow()`（源码兼容表达式用法；已确认仓库内无 const/注解上下文使用）。
- `ModelCatalog`：`knownModels/find/merge/pickerModels` 仅做 map↔FFI record 映射（`toModelInfo` / `toFfiModelMetadata` / `toFfiOverride`），无内置表、无合并分支、无 fallback。
- 其余（`ProviderConfig`、`headersFor`、`ApiStyle`、URL 辅助、`effectiveModelId` 等）不动。

### 5.2 `ModernModelCatalog.kt`

- 删除 `standardEffort`…`modernGptBaseline` 整张表与匹配分支。
- 保留 `ClaudeAdaptiveModel` 平台数据类与 `claudeAdaptiveModel` 薄映射；`modernClaudeBaseline`/`modernGptBaseline` 仅委托 FFI；`normalizedOpenAiModel` / `usesAutomaticOpenAiSearch` / `supportsOpenAiSearchTool` 沿用既有 FFI 委托。

### 5.3 测试

- 既有 JVM 模型测试不改断言，作为 FFI 契约继续运行：`ProviderTest`（20）、`ModernModelCatalogTest`（5）、`RemoteModelCatalogTest`（7），以及 `AgentWireStateTest`/`ChatRequestEncodingTest`/`DeepSeekCompatibilityTest`/`RequestShapeCacheTest`/`StreamingRequestTest` 等通过 `ModelCatalog.find` 间接受测。
- 新增 `app/src/test/java/com/simplechat/app/net/ModelRegistryFfiTest.kt`（6 个测试）：直接调用生成绑定，覆盖 `ProviderKind` 默认值、34 内置行与 adapter 无漂移、manual > remote > baseline、未知模型保守默认、空远端/picker/merge、clamp/effort/disabled/minimum、Gemini/Claude/GPT/legacy 基线与 `claudeAdaptiveModel`。
- 说明：`ResponsesApiTest` 直接构造 `ModelInfo("gateway-alias", ...)` 会用默认 `contextWindow` 触发 `defaultContextWindow()` FFI；Gradle 的 `hostBridge` 已为单测注入 host 库，无需改动该测试。

## 6. 验证记录

已运行（本任务，未运行 Gradle / gen-bindings / 设备）：

- `cargo test --offline -p chat-core` → **99 passed, 0 failed**（其中 `model_registry` 7 个）。
- `cargo test --offline -p chat-core-ffi` → **70 unit + 8 integration passed, 0 failed**（其中 `model_registry` 4 个）。
- `cargo test --offline -p chat-runtime` → **440 passed, 0 failed**（含 `image_route` 5、`search_route` 4，验证归一化函数迁到 `chat-core` 后旧路径/旧测试保持）。
- `python scripts/check_core_boundaries.py` → `CORE_BOUNDARY_CHECKS_PASSED`（3 个 core src 目录无 IO/时钟/随机；依赖图无网络/JNI/异步运行时）。
- 额外轻量验证（不替代 Gradle）：用 `kotlin-compiler-embeddable 2.4.10` + 最小 Android/序列化/RemoteModelMetadata 桩 对 `bindings/kotlin/.../chat_core_ffi.kt`、`Provider.kt`、`ModernModelCatalog.kt`、`ModelRegistryFfiTest.kt` 做类型检查（0 error）；并用 `cargo build --offline -p chat-core-ffi` 的 `target/debug/chat_core_ffi.dll` 运行 `ModelRegistryFfiTest`（JUnitCore）→ **OK (6 tests)**。桩只用于类型检查，不改变仓库文件。
- 绑定由 lead/context-stats-rust 统一生成（06:13:46，含全部 model_registry 导出与 Swift 绑定）；本任务未运行 `scripts/gen-bindings.sh`。

待 lead 统一编译/运行（本任务未执行）：

- Gradle Kotlin 编译与 JVM 单测（含既有 `ProviderTest`/`ModernModelCatalogTest`/`RemoteModelCatalogTest` 与新增 `ModelRegistryFfiTest`）。
- 设备/回归（`androidTest` 里的 `AgentSwitchRegression`、`UniffiBindingRegression` 等）。

## 7. 剩余与风险

1. **`ReasoningWire.offLevels` 仍有一份 Kotlin 常量**：`ChatViewModel.kt:350` 与 `InputPanelsParts1.kt:127`（不在本任务可改范围）仍在做 `it in ReasoningWire.offLevels` 支持判定。规则函数已全部不读它；后续可将这两处判定迁到 Rust（或新增 FFI 常量导出再让 Kotlin 读取）后删除该集合。当前与 Rust `ReasoningWire::OFF_LEVELS` 值一致，golden 已锁定 Rust 侧。
2. **`adjustableTopP`**（`if (model == DEEPSEEK_PRO) !thinking else thinking`）仍在 `Provider.kt`，属请求参数选择而非本任务列出的目录/推导项，未迁移；若要 iOS 严格一致，可另开小项收入 Rust。
3. **`ProviderKind.headersFor`**（OpenCode `x-opencode-session`）与 `ProviderConfig`/`ApiStyle`/URL 规则仍按原分层保留；不在 P0-7 范围。
4. **`ModelCatalog.find` 每次调用构造两个小 map 并跨 FFI**：当前用于设置页/请求装配，规模小；若未来进入高频路径，可加批量 API 或缓存，但不应在 Kotlin 重新引入规则。
5. **`ReasoningWire.valueOf`**：Rust 只输出四个枚举名；若未来新增 wire 需同步 Kotlin 枚举与解析（Swift 侧是字符串，无此约束）。
6. **`DEFAULT_CONTEXT_WINDOW` 由 `const val` 改为 getter**：表达式用法兼容；若未来有注解参数/`const` 上下文需要，可改回常量并由 golden/单测保证与 Rust 一致。
7. **golden harness 未入库**：fixture 的 `source` 字段与本文记录生成方式；旧 Kotlin 规则可从 git 历史恢复复跑。若后续需要持续再生成，建议把独立 harness 放到 `scripts/` 并在表更新时复跑。
8. **表更新流程**：新增/修改内置模型只需改 `crates/chat-core/src/model_registry.rs`（及需要时 `model_registry_golden.json`）；Kotlin/Swift 无表可改。若改 golden，请同时更新本文计数。

## 8. 改动文件清单（P0-7）

Rust：
- 新增 `crates/chat-core/src/model_registry.rs`、`crates/chat-core/src/model_registry_golden.json`
- 新增 `crates/chat-core-ffi/src/model_registry.rs`
- 修改 `crates/chat-core/src/lib.rs`（+`pub mod model_registry;`）、`crates/chat-core/Cargo.toml`（+`regex.workspace = true`，`Cargo.lock` 的 `chat-core` 依赖项随之加 `regex`）、`crates/chat-core-ffi/src/lib.rs`（+`pub mod model_registry;`）
- 修改 `crates/chat-runtime/src/image_route.rs`、`crates/chat-runtime/src/search_route.rs`（归一化函数改为 `pub use chat_core::model_registry::...`）

Kotlin：
- 修改 `app/src/main/java/com/simplechat/app/net/Provider.kt`、`app/src/main/java/com/simplechat/app/net/ModernModelCatalog.kt`
- 新增 `app/src/test/java/com/simplechat/app/net/ModelRegistryFfiTest.kt`

文档/生成物：
- 新增 `docs/MODEL-CATALOG.md`
- 生成绑定由 lead 统一产出（`bindings/kotlin/...`、`bindings/swift/...` 已含新导出，本任务未手改）。
