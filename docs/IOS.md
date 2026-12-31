# iOS 开发与集成指南（SwiftUI + UniFFI）

> **状态（2026-12-31 19:50 CST）**：iOS **尚未在 Mac 编译、未在模拟器/真机验收**。本仓库在 Windows 上已完成脚本、Swift 绑定、SwiftUI 样例源码与零依赖静态契约校验；XCFramework 构建、Swift 编译、模拟器/真机运行必须在 macOS + Xcode 上完成。
> **当前 API 面**：`259` 个顶层函数 + `10` 个有状态对象（`39` 个实例方法）= `298` 个可调用导出；另有 `35` 个数据 record、`16` 个 enum（含 `5` 个错误 enum）。Swift 绑定 `bindings/swift/ChatCoreFFI.swift` 于 Round 11 新增 `toolContractPlan`（G8/G12 共享计划）后重新生成（只读，不手改）。
> **目标**：在 Mac 上用 SwiftUI 调同一套 Rust 核心（`chat-core-ffi`），不重写业务规则、不手写 C 头文件/JNI。
> **配套文档**：完整 API 盘点、对象生命周期、Kotlin PENDING 与验收顺序见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md)；冒烟样例见 [ios/SwiftUISmoke/README.md](../ios/SwiftUISmoke/README.md)、[ChatCoreSmokeView.swift](../ios/SwiftUISmoke/ChatCoreSmokeView.swift)。

<!-- ios-ffi-summary: top-level=259 objects=10 object-methods=39 records=35 enums=16 error-enums=5 -->
<!-- ios-ffi-refs: parseModelListing, contextStatsPlan, contextStatsDerive, contextSystemPresetPlan, tokenWeight, tokenEstimateFromWeight, resolveModelInfo, knownModels, pickerModels, deepseekShareId, toolDefinitionsPlan, SettingsCore, ConversationRuntime, DeepSeekSessionScanner, DeepSeekShareScanner, DeepSeekMessageReader, CompactionBatch, CrossChatMemory, SpeechPcmGate, SpeechPcmWriter, ModelCatalog, ModelInfo, CatalogError, DeepSeekError, RuntimeException, SettingsError, ConversationCheckpoint, SettingsPlan, ModelMetadata, SettingsCore.decode, SettingsCore.plan, SettingsCore.publishStoredSettings, ConversationRuntime.beginTurn, ConversationRuntime.pushStream, DeepSeekSessionScanner.feed, DeepSeekSessionScanner.finish, DeepSeekMessageReader.feed, CompactionBatch.call, CompactionBatch.free, toolPolicyPlan, toolContractPlan, promptPlan -->

## 1. 前置（macOS）

- Xcode（含 `xcodebuild`、Swift 工具链）
- Rust 工具链：`nightly-2026-12-02`（由 `rust-toolchain.toml` 固定）
- Python 3（`scripts/gen-bindings.sh` 用它规范化生成绑定；`scripts/check_ios_smoke_contract.py` 也只用标准库）
- Bash（系统自带即可）

```bash
# 工作目录：仓库根
rustup toolchain install nightly-2026-12-02 --profile minimal
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
rustc --version      # 应为 1.102.0-nightly (852931e6d 2026-12-01)
xcodebuild -version
python3 --version
```

> 脚本当前只产出 **arm64 真机 + arm64 模拟器** 两个 slice。若在 Intel Mac 上要跑模拟器，需额外 `rustup target add x86_64-apple-ios` 并在 `scripts/build-ios-xcframework.sh` 增加对应 library/headers/`xcodebuild` 参数。

## 2. 绑定核对与静态契约检查

Swift 与 Kotlin 绑定均已入库（`bindings/swift/`、`bindings/kotlin/`），**请勿手改**。当前 Swift 绑定实测：

- `259` 个顶层函数（`public func` 声明共 321，剔除 62 个 `FfiConverterType*_lift` / `uniffiEnsureChatCoreFfiInitialized` 等生成辅助）
- `10` 个 `open class` 对象 / `39` 个实例方法 / `11` 个构造入口（8 个 `convenience init`（新增 `TextChunksSession(maxChars:)`）、1 个 `withLimits` 静态工厂、2 个顶层工厂）
- `35` 个数据 record、`11` 个普通 enum、`5` 个错误 enum（`CatalogError`、`DeepSeekError`、`RuntimeException`、`SettingsError`、`TextLayoutError`）
- 只读对账（**Round 11 新增 `toolContractPlan` 后重新生成绑定**）：`crates/chat-core-ffi/src/*.rs` 的 `#[uniffi::export]` 顶层函数 259 个与 Swift 绑定 259/259 对应，`#[derive(uniffi::Object)]` 10 个与 `open class` 10/10 对应；P1 批次 19 个 + P2 小规则 8 个 + 并行批次 10 个 + 收尾批次 10 个 + Round 11 `toolContractPlan` 1 个导出，`TextChunksSession` 对象、4 个新 record、`TextLayoutError` 均已入库（`BINDINGS_UP_TO_DATE`；入库脚本只解析 Swift 绑定）。

### 2.1 任意系统（无需 Mac，零依赖）

```bash
# 仓库根；Windows 用 python
python scripts/check_ios_smoke_contract.py
```

通过时输出 `IOS_SMOKE_CONTRACT_PASS` 与摘要（当前应为）：

```text
IOS_SMOKE_CONTRACT_PASS
binding: top-level=259 objects=10 object-methods=39 records=35 enums=16 error-enums=5
binding: 321 public func declarations, 62 codegen helpers excluded
inventory: ...
```

脚本解析 `bindings/swift/ChatCoreFFI.swift`，校验：

1. `docs/IOS-PORT-PLAN.md` 的 `ios-ffi-inventory` 块完整列出全部 259 个顶层函数（按 19 个领域、每组带计数，无缺失/重复/多余）；
2. 同文档 `ios-ffi-objects` 块完整列出 10 个对象及其 39 个方法，`ios-ffi-types` 块完整列出 35 record / 11 普通 enum / 5 错误 enum；
3. 本文、`docs/IOS-PORT-PLAN.md`、`ios/SwiftUISmoke/README.md` 三处 `ios-ffi-summary` 的计数与绑定一致；
4. 各文档 `ios-ffi-refs` 标记里的顶层函数/对象/类型/`Object.method` 都存在于绑定，且在文档正文中被提到；
5. `ChatCoreSmokeView.swift` 的 `// ios-smoke-contract: ...` 标记里 8 个顶层函数（含 `toolPolicyPlan` 的 G11/G14–G17、`toolContractPlan` 的 G8/G12、`promptPlan` 的 G10 记忆回放）都存在、确实被调用，且不存在未声明的绑定函数调用；文件保留 `SWIFT_UNIFFI_SMOKE_PASS` 输出。

> 修改约定：任何 Rust FFI 变化 → 先重新生成绑定（§2.2）→ 更新 `docs/IOS-PORT-PLAN.md` 清单/计数与三处 `ios-ffi-summary` → 复跑本脚本。新增 smoke 调用同时更新 `// ios-smoke-contract: ...`。脚本失败时按 `FAIL:` 行修正，不要绕过。

### 2.2 绑定漂移检查/重新生成（macOS/Linux + Rust 工具链）

```bash
bash scripts/gen-bindings.sh --check   # 漂移检查，应输出 BINDINGS_UP_TO_DATE
# 如确有 Rust API 变更，先重新生成再提交：
bash scripts/gen-bindings.sh
```

- 生成物：`bindings/swift/ChatCoreFFI.swift`、`ChatCoreFFIFFI.h`、`ChatCoreFFIFFI.modulemap`
- 生成器：`cargo run -p uniffi-bindgen -- generate --library <staticlib> --language swift`
- 绑定是 UniFFI 0.33 proc-macro/library 模式；不要添加 UDL 或手写 C 桥接层。
- 其他代理可能正在改 Rust/Kotlin 而新增 FFI 尚未重新生成绑定；**以 `gen-bindings.sh` 重新生成后的 Swift 绑定为准**，不要基于未生成的源码手改 Swift 文件或本文清单。

## 3. 构建 XCFramework

```bash
# 工作目录：仓库根
bash scripts/build-ios-xcframework.sh
```

脚本会：

1. 调用 `scripts/gen-bindings.sh` 保持 Swift 绑定最新；
2. 为 `aarch64-apple-ios` 与 `aarch64-apple-ios-sim` 编译 `chat-core-ffi` release 静态库；
3. 生成两套 `framework module ChatCoreFFIFFI` 的 modulemap/头文件；
4. `xcodebuild -create-xcframework` 合并。

产物：

- `build/ios/ChatCoreFFI.xcframework`（静态库 + 头文件 + modulemap，两 slice）
- `build/ios/swift/ChatCoreFFI.swift`（生成 Swift 绑定；与 `bindings/swift/ChatCoreFFI.swift` 一致）

## 4. Xcode 接入与 smoke

1. 新建或打开现有 SwiftUI app target（本仓库**不提交** `.xcodeproj`）。
2. 将 `build/ios/ChatCoreFFI.xcframework` 拖入 target 的 **Frameworks, Libraries, and Embedded Content**；
   静态 XCFramework 选择 **Do Not Embed**。
3. 将 `build/ios/swift/ChatCoreFFI.swift`（或 `bindings/swift/ChatCoreFFI.swift`）加入 **Compile Sources**，
   不要放进 Copy Bundle Resources。
4. 将 `ios/SwiftUISmoke/ChatCoreSmokeView.swift` 加入 target，并在 app 根部视图展示
   `ChatCoreSmokeView()`（例如替换 `ContentView` 的 body）。
5. 选择 arm64 模拟器或真机 Run，点击 **Run core smoke**。

样例只调用 5 个**纯函数、无状态、不触网/不读写文件**的顶层函数：`parseModelListing`、`contextStatsPlan`、`resolveModelInfo`、`deepseekShareId`、`toolDefinitionsPlan`；不涉及有状态对象生命周期。预期界面输出：

```text
SWIFT_UNIFFI_SMOKE_PASS
ids=[zeta, alpha]
zetaContext=65536
metadata=[alpha, zeta]
contextStats=window:128000,used:1164,total:1074,threshold:96000
model=deepseek-flash,DeepSeek V4.1 Flash,window:1000000,vision:true,thinking:true
shareId=Example_123
tools=[simplechat_independent_search, simplechat_independent_fetch, generate_image]
```

- 编译通过、无缺失符号；`import ChatCoreFFIFFI`（生成 Swift 文件内）可解析。
- 任一 `precondition` 不满足会在调试构建停在对应行且不会输出 `SWIFT_UNIFFI_SMOKE_PASS`；`parseModelListing` 失败时界面显示 `CatalogError: ...`。fixture/期望值说明见 [ios/SwiftUISmoke/README.md](../ios/SwiftUISmoke/README.md) §4。
- Swift API 形态（生成绑定）：

```swift
let catalog = try parseModelListing(raw: listingJson)            // -> ModelCatalog, throws CatalogError
catalog.ids                                                      // [String]
catalog.contextWindows["zeta"]                                   // Int32?
catalog.metadata.first { $0.id == "zeta" }                       // ModelMetadata

let stats = contextStatsPlan(requestJson: statsJson)             // -> String? (JSON)
let model = resolveModelInfo(providerKind: "DEEPSEEK",
                             modelId: "deepseek-flash",
                             contextWindows: [:], metadata: [:], overrides: [:]) // -> ModelInfo
let shareId = deepseekShareId(link: "https://chat.deepseek.com/share/Example_123") // -> String?
let tools = toolDefinitionsPlan(requestJson: "{}")               // -> String?
```

## 5. 当前能力版图（API 领域 / 对象 / 类型）

完整 259 个函数名与 39 个对象方法见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §2.3–2.5；此处是模块级索引。

| 领域 | 顶层函数数 | 关键导出（示例） | 有状态对象 / 生命周期 |
| --- | --- | --- | --- |
| 模型目录与能力解析 | 17 | `parseModelListing`、`resolveModelInfo`、`knownModels`、`pickerModels`、`clampOutputTokens`、`resolveReasoningEffort` | 无（纯函数） |
| 设置、连接与请求路由 | 42 | `apiStyleResolve`、`settingsModelIdsEncode/Decode`、`settingsUniqueProfileName`、`modelListingPlan`、`webSearchStatePlan`、`agentSessionPlan/Encode/Parse`、`toolContractPlan`、`thinking*` | `SettingsCore`：`decode`/`plan`/`publishStoredSettings`/`resetStoredSettings`/`snapshot`/`storedSnapshot`；应用/设置作用域持有，`restoreStoredJson` 恢复 |
| 提示词、消息、时间线与标题 | 34 | `promptPlan`、`promptInstructionsPlan`、`anthropicRequestPlan`、`requestOrderingPlan`、`titlePlan`、`conversationCreatePlan`、`message*`、`timeContext*` | 无（纯函数） |
| 工具契约与流式事件解析 | 9 | `toolDefinitionsPlan`、`toolRuntimeInstruction`、`toolWebTools`、`turnToolPolicyPlan`、`publicUrl`、`webCandidateUrls`、`anthropicStreamDecodePayload`、`decodePayload` | 无（纯函数） |
| 上下文统计与 token 估算 | 5 | `contextStatsPlan`、`contextStatsDerive`、`contextSystemPresetPlan`、`tokenWeight`、`tokenEstimateFromWeight` | 无（纯函数） |
| 对话运行时、状态切片与消息树 | 23 | `chat*Dispatch/Restore`（18 个）、`messageTreeQuery`、`treeIndices`、`renderRanges`、`messageIndexEntriesPlan`、`messageIndexOutlinePlan` | `ConversationRuntime`：`beginTurn`/`pushStream`/`appendTurnBlocks`/`resetTurn`/`cancelTurn`/`finishTurn`/`checkpoint`/`load`/`pollEvents`/`messages` 等 16 方法；一个进程一个实例，`checkpoint` 落库，`load` 恢复 |
| 上下文压缩 | 9 | `compactionPlan`、`compactionBatchNew`、`compactionFingerprint`、`contextCompact*`（6 个） | `CompactionBatch`：由 `compactionBatchNew` 创建，`call` 跑 op，流程结束/失败必须 `free()`；`CrossChatMemory` 同型（在复制/记忆域） |
| 自有备份与归档 | 16 | `ownBackupExport*`、`ownBackupFileJson/Plan`、`ownBackupHeaderPlan`、`ownBackupMessagePlan`、`ownBackupArchivePlan/ReadPlan`、`planSessionImport` | 无（纯函数；ZIP/字节/Base64 由 Swift 完成；冲突计划返回 JSON 字符串） |
| Chatbox 导入 | 10 | `chatboxPlanArchive`、`chatboxV3ParseSession`、`chatboxV3IndexResources`、`chatboxResolveResources`、`chatboxPlanSession` | 无（纯函数） |
| DeepSeek 导出与分享导入 | 8 | `deepseekArchivePlan`、`deepseekPlanSession`、`deepseekBranchOf`、`deepseekShareId`、`deepseekExportManifestPlan`/`SessionPlan`/`MessagePlan`/`IndexPlan` | `DeepSeekSessionScanner`（Pass 1，`feed`→`finish` 得 scan JSON）、`DeepSeekShareScanner`（分享 `feed`→`finish`）、`DeepSeekMessageReader`（Pass 2，`feed` 逐批返回 drafts、`finish` 校验 EOF）；均消费状态、`deinit` 释放，无显式 close；导出计划为纯函数，ZIP/图片字节由宿主流式写 |
| 复制/分叉、回收站、收藏、预设与记忆 | 18 | `conversationDuplicatePlan`、`conversationForkPlan`、`messageTrashPlan*`、`favorite*`、`presetCatalogDefaults`、`presetReconcile*`、`crossChatMemoryPlan`、`backupFresh*` | `CrossChatMemory`：`crossChatMemoryNew` 创建，`call` 分词/检索，结束 `free()` |
| 分享导出 | 8 | `shareFileName`、`shareMarkdown`、`sharePlainText`、`shareRenderPlan`、`shareSectionUsesMarkdown`、`exportMarkdownHeaderPlan`、`exportMarkdownMessagePlan`、`exportMarkdownFooter` | 无（纯函数；Canvas/CoreGraphics 渲染、文件/分享 UI 留宿主） |
| WebDAV 同步 | 8 | `syncPlan`、`davParseMultistatus`、`davRelativePath`、`davNormalize*`、`davShardFileName` | 无（纯函数；HTTP 由 Swift 完成） |
| 语音 / TTS | 15 | `voice*`（10 个）、`speechPrepareForSpeech`、`speechDrainBudgetMs`、`speechPendingPlaybackFrames` | `SpeechPcmGate`（`write`/`finish`/`isStarted`）、`SpeechPcmWriter`（`feed`/`commit`/`bytesWritten`）；由播放/写入流程持有，释放由 ARC |
| 图片生成 | 8 | `imageRequestPlan`、`imageResponse`、`imageModelListingPlan`、`imageHttpError`、`apiImage*`（4 个） | 无（纯函数） |
| 错误、预算与计费 | 16 | `netHttpStatusCategory`、`netProviderHint`、`netComposeProviderErrorText`、`netHttpErrorPlan`、`netServerErrorPlan`、`netCompactionFailurePlan`、`requestBudgetEstimate`、`requestBudgetVerdict`、`pricingCost` 等（含 11 个 `net*` + 4 个 `requestBudget*`） | 无（纯函数；HTTP 传输/异常→资源映射、金额格式化留平台） |
| 续写 / 自动朗读 / 搜索一致性 | 6 | `continuePolicyCanContinue`、`autoReadReplyIndex`、`searchClaimsIsOff`、`searchDeniesCapability`、`searchHasSuccessfulWebSearch`、`searchIsWithheldAnswer` | 无（纯函数；续写/朗读/搜索守卫只做判定，播放/网络/UI 留宿主） |
| 消息展示与多选删除 | 5 | `chatShareGroupsResponse`、`chatDeletionMessageIdsResponse`、`chatMessageListEntriesResponse`、`chatSingleMessageGroupsResponse`、`chatShareGroupAvailable` | 无（纯函数；消息/选择态留宿主） |
| 文本 / TTS 分块 | 2 | `textChunks`、`speechTextChunks` | `TextChunksSession`（`new(maxChars)`/`advance`；非法上限抛 `TextLayoutException.InvalidMaxChars`；close/ARC 释放） |
| **合计** | **259** | 全量见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §2.3 | 10 对象 / 39 方法；生命周期见 §2.2 |

类型说明：`ModelCatalog` / `ModelInfo` 是模型目录解析结果；`ModelMetadata` 是 `parseModelListing` 的模型元数据；`RemoteModelMetadata` / `ModelCapabilityOverride` 是宿主传入 `resolveModelInfo`/`pickerModels` 的远端/手动覆盖；`ConversationCheckpoint`、`SettingsPlan` 分别是 `ConversationRuntime.checkpoint/load` 与 `SettingsCore.plan` 的 typed 结果；错误为 `CatalogError` / `DeepSeekError` / `RuntimeException` / `SettingsError`。完整类型清单见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §2.5。

**阶段边界**：核心无时钟/IO/随机/网络；Swift 负责全部网络（`URLSession`/SSE）、DB、文件/ZIP、Keychain、图片/音频编解码、UI 与本地化；时间戳、UUID、本地化标签、附件字节由 Swift 传入。同步 UniFFI 调用不要阻塞主线程；同一有状态对象的调用保持顺序（详见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §2.2）。

## 6. P0 迁移状态、设备回归与 Kotlin PENDING

### 6.1 P0 全部迁移状态（规则已进 Rust/FFI）

| P0 | 能力 | Rust / FFI 落点 | 状态与 iOS 说明 |
| --- | --- | --- | --- |
| P0-1 | 上下文统计口径、自动压缩判定、系统/预设拆分 | `chat-runtime::p13_content::context_stats` + `prompt_assembly`；`contextStatsPlan`、`contextStatsDerive`、`contextSystemPresetPlan`、`tokenWeight`、`tokenEstimateFromWeight` | **规则已迁**；输入收集（消息扫描/权重缓存、usage 聚合）、自动压缩触发编排与展示格式化留宿主（设计边界，见 [CONTEXT-STATS.md](CONTEXT-STATS.md)）。iOS 复用 JSON 契约，不重算 |
| P0-2 | 自有备份 `simplechat-backup` v2 / `simplechat-archive` v1 格式与归档 | `p13_content::own_backup`；`ownBackup*` 15 个顶层函数 | **代码/FFI 完成**（[OWN-BACKUP.md](OWN-BACKUP.md)）；ZIP/字节/Base64/图片落盘/进度由宿主。设备回归由 `r6-dataIntegrity`/`r6-services` 间接覆盖；无 iOS 验证 |
| P0-3 | DeepSeek 官方 ZIP 导入 + 分享快照解析（流式） | `p13_content::deepseek_archive`；`deepseekArchivePlan`/`deepseekPlanSession`/`deepseekBranchOf`/`deepseekShareId` + 3 个流式对象 | **已落地**（[DEEPSEEK-IMPORT.md](DEEPSEEK-IMPORT.md)）；ZIP/块读取/HTTP/落库由宿主；`r6-services` 含 DeepSeek v3 ZIP 恢复与原生 ZIP 回归 |
| P0-4 | Chatbox V3 ZIP 布局 + V2 消息树映射 | `p13_content::chatbox_archive` / `chatbox_backup_v3` / `chatbox_backup`；`chatbox*` 10 个顶层函数 | **已落地**（[CHATBOX-BACKUP.md](CHATBOX-BACKUP.md)）；ZIP/图片落盘/DB 写入由宿主。**无 Chatbox 专用设备用例**（JVM 16+6 项）；iOS 需真实 fixture 自测 |
| P0-5 | 提示词与请求装配（system 块、摘要/记忆/尾注） | `p13_content::prompt_assembly` + `anthropic_request` 等；`promptPlan`、`promptInstructionsPlan`、`anthropic*Plan`、`contextSystemPresetPlan` | **已落地**；宿主提供本地化/时间/消息输入；`r6-rustFlow`/`r6-search` 等覆盖 Android 侧 |
| P0-6 | Anthropic 流事件解析 + 工具声明/指令/名称契约 | `p13_content::anthropic_stream`、`tool_definitions`；`anthropicStreamDecodePayload`/`ErrorMessage`、`toolDefinitionsPlan`、`toolRuntimeInstruction`、`toolWebTools` | **已落地**；SSE 分帧/`data:` 前缀/HTTP 留宿主；G4/G5 已代码修复但真实 key 未实测，见 §6.4 与 [TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) |
| P0-7 | 模型能力目录与推导（内置表、effort、窗口、合并优先级） | `chat-core::model_registry`；`resolveModelInfo`、`knownModels`、`pickerModels`、`mergeModels`、`clampOutputTokens` 等 16 个 + `parseModelListing` | **已落地**（[MODEL-CATALOG.md](MODEL-CATALOG.md)）；`r6-uniffi` 验证 Kotlin 绑定的 IDs/窗口/元数据/typed errors；`Provider.kt` 仍有少量非规则常量残留（见 §6.3） |

> 结论：**P0/P1/P2 规则层都没有 PENDING 文件**（`SHARED_RULE_PENDING = 0`，见 §6.3）。P0-1/P0-2 的宿主输入收集/IO 编排是设计边界，不计入“未迁规则”。仍存的实际风险是 §6.4 的 G4/G5 真实 key 验证/协议边界与 Mac 上尚未开始的编译/验收，而不是“还有 Kotlin 规则没迁”。

### 6.2 Android 22 套设备回归（最新 `r11` 证据）

证据目录：`artifacts/r11-*.log`（2026-12-31 23:37–23:47，由 lead 在 Android API29 模拟器执行；Round 11 最终构建：侧滑全高滑出/无上下带 + 40% 主题遮罩（浅色白/深色黑）+ 经典输入框 28dp 同心圆角/12dp 等宽边距 + 上下文旧摘要排版与统一窗口占比 + 全宽搜索页横向对齐 + G8/G12 Rust `toolContractPlan` + G4 Rust promptPlan + G2/G5 协议修复 + 无边框无分隔线工具列表 + 关闭符号同心）。共 **22 个唯一套件**（22 个文件）、**140 条 `PASS`**，每份日志末尾 `ALL DEVICE REGRESSIONS PASSED`。**Round 12–13**（G14 轮内工具预算、侧滑整页等比缩到系统栏之间、侧边栏去压暗、START 整块底幕、投影连续）按用户要求只跑定向设备套件：`navigation` 22 PASS、`composer` 7 PASS、`appearanceMatrix` 5 PASS（`artifacts/r12-navigation.log`、`r12-composer.log`、`r12-appearanceMatrix.log`，共 **34 PASS**，每份末尾 `ALL DEVICE REGRESSIONS PASSED`）；全量 JVM **241 suites / 2699 tests，0 failed / 13 skipped**（`artifacts/r26-jvm-full.log`；Round 12 为 2691，`artifacts/r12-jvm-final.log`）；Rust **887 passed**（`artifacts/r23-rust-full.log`；Round 12 为 885，`artifacts/r12-rust-full.log`）。Round 16/19/20/23/26 重跑全量 Rust/JVM（G11 共享 `imageAdmission`、G14 轮内预算/累计预算/历史压缩、G10 记忆回放与侧存测试）；Round 21 用含 G10/G11 的 APK 定向跑设备套件 `agentSwitches` 18 + `composer` 7 + `dataIntegrity` 1 + `appearanceMatrix` 5 = **31 PASS**（`artifacts/r21-*.log`，每份末尾 `ALL DEVICE REGRESSIONS PASSED`），未跑设备全量。运行前将 AVD 的 `dalvik.vm.heapgrowthlimit` 从默认 16MB 提到 256MB（`adb root && adb shell setprop dalvik.vm.heapgrowthlimit 256m`，随后 `stop`/`start` 重启 framework 使限制生效）；16MB 下 405k 字长文本应力用例会 OOM（基线 `5b85d2a` 同样失败），应用侧 `TokenEstimate.weight`/`FileApiTextCache.fingerprint` 已改分块以降低峰值。`RustFlowRegression` 的关库竞态已在本轮修复（取消 ViewModel 后等待观察者退出再 `db.close()`）。

| # | 套件（`artifacts/r11-*.log`） | PASS 条数 | 覆盖摘要 |
| --- | --- | --- | --- |
| 1 | `agentSwitches` | 18 | 联网/模型/思考 live 切换与请求矩阵 |
| 2 | `appearanceMatrix` | 5 | 外观矩阵下布局/IME/工具选择与流式中切布局 |
| 3 | `codeFold` | 1 | 流式代码围栏折叠/保持 |
| 4 | `compaction` | 4 | OPENAI/ANTHROPIC 超窗自动压缩重试；重启后 checkpoint 恢复 |
| 5 | `composer` | 7 | 输入框上扩/回缩、图片模式、编辑提示词、全屏图片手势 |
| 6 | `dataIntegrity` | 1 | agentSession 持久化、v18→v19 迁移、备份与附件恢复 |
| 7 | `historyScroll` | 2 | 400 行历史滚动性能 |
| 8 | `historyShell` | 8 | 窄屏外壳/手势/侧栏 |
| 9 | `markdownCard` | 3 | 围栏/缩进块/卡片渲染 |
| 10 | `math` | 3 | 行内数学/回退/引用列表 |
| 11 | `nativeShare` | 9 | 分享图原生渲染：气泡主题/隐藏品牌/数学与表格/长图分页/取消释放 |
| 12 | `navigation` | 22 | 搜索/历史/设置/导航路径 |
| 13 | `onboardingUi` | 1 | 引导向导与设置写入 |
| 14 | `pathScroll` | 1 | 多版本路径滚动锚点 |
| 15 | `rustFlow` | 3 | HTTP loopback → Rust SSE → UI/Room：reasoning/emoji/Markdown/usage、停止/重试/分支/DB |
| 16 | `search` | 15 | 搜索高亮/推理搜索/分支/搜索一致性 |
| 17 | `selection` | 10 | 双击选词、跨段选择、流式锚点稳定 |
| 18 | `services` | 12 | 工具配置加密/重启/profile 切换/语音配置/DeepSeek 与原生 ZIP 恢复 |
| 19 | `share` | 7 | 分享分组/多选、复制/Markdown/图片、推理隐藏、PNG 分页、多选删除 |
| 20 | `streamConcurrency` | 2 | 重复“继续”只发一次请求并保留原回复 |
| 21 | `ui20` | 5 | 外观不再暴露 Simple/Liquid；编辑器预设/模式切换/主题提交 |
| 22 | `uniffi` | 1 | Kotlin 绑定 → 单 `libchat_core_ffi.so`：IDs/窗口/元数据/typed errors/生产适配 |

**这些是 Android 设备结果，不是 iOS 验收结果。** 本任务未运行 Gradle/模拟器/真机；iOS 的对等验收逐项表与执行顺序见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §7（阶段 7）。iOS 目前只完成了静态契约检查；smoke 与设备验收均未开始。

### 6.3 Kotlin PENDING：0（2026-12-31 19:50 CST，冻结基线 0/0）

```text
$ python scripts/check_shared_rule_ownership.py --strict-duplicates
manifest: 360 production .kt files under audit roots (data, net, ui/chat, ui/history, ui/settings)
owners: RUST_WRAPPER=85, KEEP_PLATFORM=187, UI_STATE=88, SHARED_RULE_PENDING=0
RUST_WRAPPER: 84 files verified (... 82 Rust module(s) ... 234 FFI name(s) exist in bindings/kotlin/...)
relocation review: 65 file(s) carry a 'formerly/原 Rust' marker -> 65 justified ... 0 tracked as SHARED_RULE_PENDING
pending baseline: 0 / 0 (frozen allowlist 0 path(s); shrink-only)
double implementation: 0 duplicate(s) treated as failures; 8 exact probe(s) armed
SHARED_RULE_OWNERSHIP_CHECKS_PASSED
```

- 迁移轨迹：P1 批次（P1-1/P1-2 主体/P1-3/P2-6 + `AUTO_TITLES`，31→24）、P2 小规则批次（P1-5/P2-4/P2-5/P2-7/P2-10，24→19）、并行批次（P1-4/P2-2/P2-3/P2-8/P2-9，19→5）、**收尾批次**（P1-6/P2-1/P1-2 残余，5→0）；8 个双实现探针 **8/8 clear**。`docs/SHARED-RULE-OWNERSHIP.md` 已同步为 360/84/187/89/0。
- 收尾批次新增共享面（Swift 绑定已重生成）：`exportMarkdownHeaderPlan`/`MessagePlan`/`Footer`、`deepseekExportManifestPlan`/`SessionPlan`/`MessagePlan`/`IndexPlan`、`shareRenderPlan`、`shareSectionUsesMarkdown`、`netCompactionFailurePlan`（共 10 个导出，无新对象/record/enum）。
- **对 iOS 的阻断面**：规则迁移已无阻断项；iOS 已可直接复用 Rust FFI 处理整会话 Markdown/DeepSeek 导出、分享图文本/分块、压缩失败分类。仍属宿主职责的是 §7 的 UI/网络/存储/平台能力，以及 §6.4 的 G4/G5 真实 key 验证与 Mac 验收。
- 非 PENDING 残留：`net/Provider.kt` 的 `adjustableTopP` / `ReasoningWire.offLevels` / `DEEPSEEK_FLASH`/`DEEPSEEK_PRO` 常量；`ChatViewModelPartsCompaction.kt` 的宿主预算/溢出恢复/keepRecentMessages 编排判定（`UI_STATE`，目标公式与 `+8` 已迁）；`docs/SHARED-RULE-OWNERSHIP.md` 均注明，iOS 不要照抄。`CompactionResponse` 的 P1-2 残余已在收尾批次迁入 `chat_core::error_rules`（`netCompactionFailurePlan`）。
- CLI：`python scripts/check_shared_rule_ownership.py --verbose` 当前无 PENDING 行，8 个探针状态全为 clear。

### 6.4 协议边界与缺口（G4/G5 已代码修复；真实 key 未实测，详见 [TOOLS-CONTEXT.md](TOOLS-CONTEXT.md) §10.6）

- **G4（已修，Rust 共享层；真实 key 未实测）**：OpenAI Chat Completions + `tools` + thinking 时，历史 assistant 现在回放非 inherited 思考块（或持久化 `reasoning`）为 `reasoning_content`；任一实际发送的 assistant 缺失可回放 reasoning 时，本轮禁用全部工具并显示 banner，下一轮重新评估。非 thinking/无工具/Responses/Anthropic 不发送该字段。**Round 9 起该规则在 Rust `prompt_assembly::plan`**：iOS 直接调用现有 `promptPlan`（传 `apiStyle`/`thinkingEnabled`/`toolsWouldBeOffered` 与 assistant `reasoning`/`timeline`），按返回的 `replayReasoning`/`toolsDisabled`/`reasoningByMessageId` 执行，无需 Swift 重写规则；默认官方 DeepSeek Anthropic 通道不受影响。
- **G5（已修，代码/单测；真实 key 未实测）**：Anthropic 同轮工具续写现在保留 thinking(+signature)、text、客户端 tool_use 的原始顺序，再发配对的 user `tool_result`；服务端 web 工具块不回放。**Swift 网络层需按 TOOLS-CONTEXT §10.6 实现同一契约**。
- **G2（已修，代码/单测；真实 key 未实测）**：Anthropic 工具说明已移出 `system`、按实际 tools 追加到尾部 user note（Rust 共享层，TOOLS-CONTEXT §10.7）；iOS 原样使用 `promptPlan`/`anthropicRequestPlan` 输出即可，system 在工具集变化时保持稳定。
- **G3（高 → 部分已修，Round 14 审计）**：原「图片工具按单轮意图暴露、Flash 图片轮切搜索路由」在当前代码已消除：`image_tool_enabled` 只随路由/配置（`tool_policy.rs:366-370`），Flash 文本轮与生图轮都声明 `generate_image` 且同为 `FLASH_BRIDGE`。iOS 按 `toolPolicyPlan` 输出工具表，不再自行按生图意图增删工具；但仍会因 URL/联网开关/`textOnly`/G14 预算/工具次数/G4 缺 reasoning/prefix-omit 等逐轮变化，需观测 `cacheHitRatio`，不承诺缓存命中稳定。Gemini native 生图意图轮走直连、不发聊天请求。
- **G11（中 → 已代码修复，Round 16；真机/真实 key 未验）**：原生 Gemini 直连生图、显式生图模式与重试现在都受冻结的 `image_generation` 契约门控。Rust `toolPolicyPlan` 新 op `imageAdmission`（不新增导出）返回 `allowExplicit`（契约 ∧ 路由）、`allowAutoTool`、`allowNativeDirect`、`contractAllowed`、`routeAvailable`、`reason`；同时 `native_gemini_turn` 增加 `image_generation_allowed` 条件，契约拒绝时不直连生图。Android 端隐藏生图入口/禁用提交并在 `generateImageImpl` 拦截（含重试），新文案 `image_generation_disabled_by_contract`。iOS 调同一 op：显式/重试看 `allowExplicit`，原生直连看 `allowNativeDirect`；legacy 无快照会话仍允许；已冻结会话需新开对话才能启用生图。
- **G8/G12（已修，Rust 共享层）**：跨对话记忆的契约分类/三重门控/开关 UI 状态与原因/预取注入计划，以及损坏契约的修复入口/重建安装判定，现在由 Rust `toolContractPlan` 统一输出（`ToolContractUx.kt` 仅剩类型与 JSON 适配）；iOS 直接调用同一导出，不复制 Kotlin 门控。快照本体仍由 `agentSessionPlan/Encode/Parse` 负责。
- **G10（中 → 部分已修，Round 20）**：历史 user 的已注入记忆现在按消息落盘并在后续请求中回放：Rust `promptPlan` 接收 `memoryHistory:[{messageId,text}]`，对历史 user 前缀保存的同一段记忆（字节稳定，上一轮交换留在缓存前缀内），最新 user 仍用当前 `memoryText`，输出 `memoryPrefixes` 供宿主按 messageId 贴前缀；旧 `memoryMessageId/memoryPrefix` 兼容保留。Android 用应用私有 SharedPreferences 侧存（不进备份/导出/Room）；重装/换机丢失后回退旧行为。iOS 需在宿主侧保存 `(conversationId,messageId)→memoryText` 并在每次请求传给 `promptPlan`、按 `memoryPrefixes` 贴前缀；真实长对话 `prompt_cache_hit_tokens` A/B 未做。
- **G10/G14（中/高）**：自动压缩不处理轮内工具历史（极端长网页可能超窗）。**G14 已部分修复（Round 12–23）**：Rust `toolPolicyPlan` 的 `op="toolTurnBudget"` 每轮按 `windowTokens`/`usedTokens`/`liveToolHistoryTokens` 返回 `allowTools`（10% 安全预留、下限 1024）、`resultCharBudget`（未知窗口 12000；否则 `clamp((remaining − reserve) × 3, 2000, 12000)` 字符）、`maxToolCallsThisRound`（0–4，按 resultCharBudget 分档）、`turnResultCharBudget`（整轮累计结果预算 4k–24k；未知窗口 `null`=无上限）与 `compactToolHistory`/`keepRecentToolResults`/`oldToolResultCharLimit`（live > max(remaining/2,2048) 时压缩更早工具结果，保留最近 2 条与配对 id；Round 23）。`allowTools=false` 时本轮后续不再声明任何工具；宿主用 `resultCharBudget` 截断每个工具结果（Android 独立搜索/抓取与 Flash 读链已接），用 `maxToolCallsThisRound` 限制本轮实际执行的工具调用数（与策略上限取小；Round 17），用 `turnResultCharBudget` 作为整轮累计结果字符预算（按已执行结果长度扣减，耗尽后停止后续工具调用；Round 19），`compactToolHistory=true` 时按同一规则截断更早工具结果（只改结果文本、保留 id/顺序与配对；Round 23）。iOS 每轮调用同一 op，按返回的**全部字段**执行；**模型化轮内摘要未做；确定性历史压缩已于 Round 23 补上；压缩后 cache 观测由既有 `tokens_cache_hit`/`usageCacheHitRatio` 通道提供；真实 key A/B 未做**。
- 已修/按决策处理：G2、G4、G5、G6、G8、G9、G11（代码，Round 16；真机/真实 key 未验）、G12、G13（部分）、G14（部分，轮内预算 + 单次结果字符预算 + 本轮调用数 + 整轮累计字符预算 + 确定性历史压缩）、G15；G10 部分已修（Round 20 记忆按消息回放；侧存不进备份、真实 key 缓存收益未验）；G3 部分已修（原 intent 逐轮暴露机制已消除，Round 14 审计；剩余非 intent 逐轮变化与真实 key A/B 未完成）；其余 G1 见 `TOOLS-CONTEXT.md`。**结论：iOS 首版仍建议默认官方 Anthropic 通道 + 保守工具开关；G4 已进共享 `promptPlan`、G8/G12 已进共享 `toolContractPlan`、G14 预算/压缩与 G11 生图准入已进共享 `toolPolicyPlan`、G10 记忆回放已进共享 `promptPlan`，G5 在 Kotlin 网络层给出了协议契约，但必须在真实 key 与 Swift 侧复测后才能宣称工具循环稳定。**

## 7. iOS 端不可直接复用的 Kotlin / Compose 清单

| 类别 | Android 资产（不可复用） | 原因 | iOS 替代/处理 |
| --- | --- | --- | --- |
| Kotlin UniFFI 绑定 | `bindings/kotlin/com/simplechat/core/chat_core_ffi.kt`、JNA、`libchat_core_ffi.so` | Kotlin/JVM/JNI 与 Swift/ObjC 运行时不同；`.so` 不能用于 iOS | 使用 `bindings/swift/ChatCoreFFI.swift` + `ChatCoreFFI.xcframework`（arm64 静态库） |
| Compose UI | `app/src/main/java/com/simplechat/app/ui/**` 的 `@Composable`（ChatScreen、InputBar、MessageList、SettingsScreen、HistoryDrawer、RevealScaffold 等）；`res/values/strings.xml`、主题、drawable | Compose/Android 资源/Android View 体系不能在 iOS 运行 | SwiftUI/UIKit 重写界面；`Localizable.strings`、Assets、Dynamic Type、安全区/键盘适配 |
| ViewModel/状态机 | `ChatViewModel*.kt`、`Chat*StateController`、Coroutines/StateFlow、`SavedStateHandle`、Android 生命周期 | 协程/Android 生命周期与 Swift 并发模型不同；共享规则已全部在 Rust，剩编排/UI 状态 | `@Observable`/`@State`/Observation + Swift Concurrency/actor；共享规则调 FFI；编排按 iOS 生命周期重写 |
| 持久化 | Room（`AppDatabase`、`*Dao`、`*Entity`、`Migrations`）、DataStore/SharedPreferences、`filesDir`/缓存路径、`BackupAgent` | Android Room/文件系统 API 不可用；SQL/Room 迁移逻辑绑定 Android | SQLite/GRDB、CoreData/SwiftData 或自管 SQLite；`UserDefaults`/文件/Keychain；schema 迁移与损坏恢复自建；数据迁移走自有备份/FFI plan |
| 网络传输 | OkHttp/Retrofit、OkHttp SSE/WebSocket、`WebDav*` 传输层 | OkHttp/JVM API 不可用；错误分类/预算/费用/压缩失败分类规则均已迁 Rust | `URLSession`/`AsyncSequence` SSE、`NWPathMonitor`；URL/headers/body 计划与端点规则、错误分类/重试判定/预算/费用/压缩失败分类用 Rust FFI |
| 安全/密钥 | `EncryptedSharedPreferences`、Android Keystore、`SecretBox`、`DataStore` 密文 | 密钥库与密文格式平台绑定，不能直接搬 | Keychain（`SecItem*`）+ CryptoKit；备份不导 key；恢复/换机需重新输入；不假设能解 Android 密文 |
| 系统能力 | `Intent`/`FileProvider`/`MediaStore`、系统分享、`WorkManager`、`NotificationManager`、`AlarmManager`、`AudioTrack`/`AudioRecord`/`MediaPlayer`/Android TTS、权限、`PhotoPicker` | Android 系统 API 不存在于 iOS | `UIActivityViewController`/`ShareLink`、`UIDocumentPicker`/安全作用域资源、`BackgroundTasks`、`UserNotifications`、`AVAudioSession`/`AVAudioEngine`/`AVSpeechSynthesizer`、`PhotosUI`/`PHPhotoLibrary`、`URLSession` 后台会话 |
| 渲染/图表/分享图 | Compose Canvas、Markdown/KaTeX/代码折叠渲染、Coil 图片加载、自定义字体、`ShareRender*`（P2-1） | Compose 绘制引擎不可用；分享图文案/分块规则已走 Rust `shareRenderPlan`/`shareSectionUsesMarkdown`（P2-1）；文本/TTS 分块走 Rust `textChunks`/`speechTextChunks`/`TextChunksSession`（P2-3） | SwiftUI + CoreGraphics/`ImageRenderer`、`WKWebView`/AttributedString 渲染、`UIImage`/ImageIO、`URLSession` 图片缓存；分享图渲染 / PNG 分页由宿主实现 |
| 测试/构建 | JUnit/Robolectric/JVM 测试、`androidTest`/Espresso、`r6-*.log` 设备回归、Gradle 任务、JNA loader | 运行在 JVM/Android 设备；本仓库 Windows 上也不具备运行条件 | XCTest/XCUITest、`xcodebuild test`、真机/模拟器；22 套回归的 iOS 对等清单见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §7 |
| 未迁 P1/P2 规则 | **无（PENDING 0）**；§6.3 的收尾批次已把 P1-6/P2-1/P1-2 残余全部迁入 Rust | — | 规则层无阻断；iOS 直接用 FFI，不复制 Kotlin 实现；残留边界见 §6.3 |
| Kotlin DTO/序列化 | `@Serializable` 的 `Backup*`/`Chatbox*`/`DeepSeek*` 数据模型、`kotlinx.serialization` 适配 | Kotlin 类不可在 Swift 复用 | Swift `Codable` DTO 映射 Rust plan/record 的 JSON；字段语义以 Rust 契约为准，不照抄 Kotlin 字段名 |

> 可复用的只有 **Rust 核心 + UniFFI 契约 + 文档中的行为契约**；Kotlin 侧只作为功能/交互参考（`app/src/main/java/...` 的页面与平台适配），不能直接链接或搬运规则实现。

## 8. 继续开发时的边界

- **SwiftUI/UIKit 留平台**：视图、导航、输入、手势、动画、主题、颜色、控件、可访问性。
- **平台系统能力留 Swift**：Keychain、PhotosPicker/相册、文件/分享、通知、音频、权限、生命周期、后台任务。
- **共享规则/长期状态走 Rust**：通过生成的 Swift 绑定调用 `chat-core-ffi`；不要重新用 Swift 实现同一规则，也不要把 PENDING Kotlin 规则抄成 Swift。
- **线程**：UniFFI 导出均为同步调用；在 iOS 上用后台 `Task.detached`/队列执行重计算与 IO，不要在 `body`/主线程阻塞。同一有状态对象保持调用顺序（见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §2.2）。
- **时间/IO/随机**：核心不含这些；由 Swift 适配层提供时间/事件/输入或存储结果；UUID/时间戳/本地化文案由宿主提供。
- **参考实现**：Android 的 Compose 页面与平台适配（`app/src/main/java/...`）可作为功能与交互参考；生成的 Kotlin 绑定是同一套 UniFFI 契约的另一语言输出（用于交叉核对，不直接调用）。
- **不要**：手写 C 头文件/JNI、引入 Rust UI 方案（egui/slint/objc2/Plico）、恢复 Simple_UI/Liquid、在 Swift 重写 PENDING 规则、把 Android 私有 `.so`/Room DB 搬进 iOS。

## 9. 建议的 iOS 落地顺序

完整清单/判据/22 套对等表见 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §7；摘要：

1. **阶段 0（任意系统）**：`python scripts/check_ios_smoke_contract.py` → `IOS_SMOKE_CONTRACT_PASS`；`python scripts/check_shared_rule_ownership.py`；确认绑定/文档/smoke 同步。
2. **阶段 1（Mac）**：`gen-bindings.sh --check` → XCFramework → 最小 SwiftUI target → 点击 **Run core smoke**，输出 `SWIFT_UNIFFI_SMOKE_PASS` 与 §4 全部行；记录 Xcode/设备/截图到本文件。
3. **阶段 2**：SwiftUI 外壳 + 存储/Keychain + 设置（`SettingsCore`）+ 模型目录（`parseModelListing`/`resolveModelInfo`）+ 会话（`ConversationRuntime`）。
4. **阶段 3**：`URLSession` SSE + `promptPlan`/`anthropic*Plan`/`promptInstructionsPlan` + `ConversationRuntime` 流式回合 + 工具循环（按 §6.4 实现 G4/G5 协议契约并真实 key 验收）。
5. **阶段 4**：上下文统计/自动压缩（`contextStatsPlan`/`compactionPlan`/`CompactionBatch`/`contextCompact*`）。
6. **阶段 5**：自有备份、DeepSeek 导入/分享、Chatbox V2/V3 导入（真实 Android fixture 双向验证）；导入冲突/整会话导出标红。
7. **阶段 6**：复制/分叉/回收站/收藏/预设/分享/WebDAV/语音/图片；PENDING 阻断项逐项标红。
8. **阶段 7**：22 套 Android 设备回归的 iOS 对等验收（[IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) §7 阶段 7），逐项记录 PASS/FAIL/阻断与证据。
9. **阶段 8**：回填本文件与 README，重新生成绑定并复跑静态契约脚本。

### 9.1 Mac 验收与真实 key 交接清单（Round 25 更新）

Windows 上可完成的共享规则/静态契约已收口（截至 Round 25）；下面三项只能在 Mac 或持有真实 API key 的环境完成，**未完成前不要宣称 iOS 工具循环稳定或缓存收益已验收**。

**A. 静态检查（Windows 已通过，Mac 复核）**

- `python scripts/check_ios_smoke_contract.py` → `IOS_SMOKE_CONTRACT_PASS`；当前摘要：`top-level=259 objects=10 object-methods=39 records=35 enums=16 error-enums=5`，`smoke: 8 declared, 8 required, 8 binding calls (0 undeclared)`。
- `bash scripts/gen-bindings.sh --check` → `BINDINGS_UP_TO_DATE`；`python scripts/check_shared_rule_ownership.py --strict-duplicates`、`python scripts/check_core_boundaries.py`、`python scripts/check_native_ui_guards.py` 全过。
- 本轮 Rust/JVM 全量：Rust **887 passed**（core 138 / runtime 651 / core-ffi 98）；JVM **241 suites / 2699 tests，0 failed / 13 skipped**。Android 定向设备：`r21` 31 PASS（agentSwitches 18 / composer 7 / dataIntegrity 1 / appearanceMatrix 5）；`r25` 26 PASS（agentSwitches 18 / composer 7 / dataIntegrity 1，`artifacts/r25-*.log`，含 G14 轮内压缩 + G10 侧存清理的 APK）。

**B. Mac 阶段 1（SwiftUI smoke）**

1. `rustup target add aarch64-apple-ios aarch64-apple-ios-sim`；`bash scripts/build-ios-xcframework.sh`；把 XCFramework 与生成的 `ChatCoreFFI.swift` 加入 target。
2. 把 `ios/SwiftUISmoke/ChatCoreSmokeView.swift` 加入 target 并展示。点击 **Run core smoke**，必须输出 `SWIFT_UNIFFI_SMOKE_PASS` 与 README §4 的全部行（含 `g11=explicit:true,native:true,denied:false`、`g14=allow:true,remaining:12000,resultChars:6000,maxCalls:3`、`g12=memoryAllowed:true,checked:true,plan:USE_PREFETCHED`、`g10=messages:3,u1Replay:true,u2Current:true`）。
3. 把 Xcode 版本、模拟器/真机型号、构建日志、输出截图回填本文件与 `ios/SwiftUISmoke/README.md` 状态；若 `precondition` 失败，对照 fixture 先查 Rust 规则是否变更，不要跳过断言。

**C. 真实 API key 协议/缓存验收（双端同测）**

| 项 | 真实验收动作 | 通过判据（记录真值） |
| --- | --- | --- |
| G2 | 官方 DeepSeek Anthropic 通道，开/关搜索/生图工具各发多轮 | 工具说明只在尾部 user note；`system` 字节稳定；记录每轮 `cacheHitTokens`/`promptTokens` |
| G4 | OpenAI Chat Completions + thinking + tools，构造缺 reasoning 与完整 reasoning 历史 | 完整时回放 `reasoning_content`；缺失时本轮禁工具并提示；不出现 400 |
| G5 | Anthropic 同轮多步工具（thinking+signature+text+tool_use+tool_result） | 服务端接受完整顺序，工具续写不丢思考/签名；不出现 400 |
| G3 | 官方 Flash 交替“文本轮/生图意图轮”，开着图片工具 | 两轮 `tools` / `searchRoute` 不因意图变化（同为 `FLASH_BRIDGE` 且声明 `generate_image`）；记录 `cacheHitRatio` |
| G10 | 长对话 + 开启跨对话记忆；抓取每轮实际发送的 `messages` | 历史 user 的 memory 前缀跨轮字节一致；新 user 只用当前记忆；记录相邻轮 `cacheHitTokens`/`usageCacheHitRatio`（A/B 对比关闭记忆或旧行为） |
| G11 | 契约含/不含 `image_generation` × 显式模式/重试/原生 Gemini 图片轮 | 契约不允许时入口隐藏、`generateImage` 拒绝并显示契约文案；原生直连不发图片请求；契约允许时三条路径正常 |
| G14 | 小窗口 + 多轮长网页/工具调用（或人为压小窗口）；观察 transcript | `allowTools` 在安全线撤回；`resultCharBudget`/`maxToolCallsThisRound`/`turnResultCharBudget` 生效；`tool_history_compacted` 出现且配对合法；无上下文超限 400；记录压缩前后 `usageCacheHitRatio` |
| G1 相关 | 会话中途切模型/协议后发送 | 图片入口按“契约 ∧ 实时路由”重新判定；记忆按冻结位；web 按 live；记录用户可见行为与缓存影响，不把它当权限绕过 |

**D. 明确仍未做（Round 25 状态）**

- 模型化轮内摘要（当前 G14 是**确定性**截断压缩：保留最近 2 条结果，更早结果截为 excerpt+marker；不调用模型生成摘要）。
- 真实 API key 的缓存/工具使用 A/B（G2/G3/G10/G14 缓存收益）。
- Mac 编译、Swift smoke 实跑、真机/模拟器 22 套对等验收。
- 单条消息删除不单独清 memory replay 侧存（随会话删除/全量清空/导入替换清理）；侧存不进出备份，重装后回退旧行为。

## 10. 排障

| 现象 | 处理 |
| --- | --- |
| `IOS_SMOKE_CONTRACT_FAIL`，提示 inventory/refs/summary 不符 | 先看 `FAIL:` 行：绑定漂移则 `bash scripts/gen-bindings.sh` 重生成，再同步 [IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) 清单/计数与三处 `ios-ffi-summary`；smoke 改动则更新 `// ios-smoke-contract: ...` |
| 文档里出现旧数量（207/276/69） | 以 `python scripts/check_ios_smoke_contract.py` 的绑定计数为准；更新文档/README 并复跑 |
| `missing required tool: xcodebuild` | 安装完整 Xcode 并在终端执行 `sudo xcode-select -s /Applications/Xcode.app` |
| `missing Rust target aarch64-apple-ios(-sim)` | `rustup target add aarch64-apple-ios aarch64-apple-ios-sim` |
| `no such module 'ChatCoreFFIFFI'` | 确认已加入 `ChatCoreFFI.xcframework` 且 target 链接它；检查 Framework Search Paths；不要只拖 `.a` 文件 |
| 链接缺符号 | XCFramework 必须设为 **Do Not Embed**（静态库）；Clean Build Folder 后重试；确认选中的 slice 与运行架构一致 |
| 绑定漂移 | `bash scripts/gen-bindings.sh` 重新生成；`--check` 必须为 `BINDINGS_UP_TO_DATE` |
| 旧绑定导致 API 不存在 | 先 `bash scripts/gen-bindings.sh`；重新拷贝 `build/ios/swift/ChatCoreFFI.swift` 到 Xcode target；同步文档清单 |
| 模拟器架构不匹配 | 当前脚本只产 arm64 模拟器；Intel Mac 需增加 `x86_64-apple-ios` slice |
| 运行时崩溃在 FFI | 检查是否误删静态库/重复链接；确认未跨线程并发写同一句柄；scanner/reader `finish` 后不再 `feed`；`CompactionBatch`/`CrossChatMemory` 已 `free()` 后不再 `call` |
| smoke 卡在某个 `precondition` | 对照 §4 输出与 [SwiftUISmoke README](../ios/SwiftUISmoke/README.md) §4 fixture；若 Rust 规则有意变更，先改 Rust 测试与 fixture，再更新 smoke/README；不要跳过断言 |
| `CatalogError: ...` | `parseModelListing` 输入不是合法的 `data`/`models`/网关 map；用 smoke 固定 fixture 或调试原始 JSON |
| Swift 6 并发警告/错误 | 生成绑定对象是 `@unchecked Sendable`；用 actor/串行队列包装有状态对象；不要手改生成绑定；必要时在 app target 记录 Swift 语言版本与警告 |
| `docs/SHARED-RULE-OWNERSHIP.md` 数字与脚本不一致 | 该文档快照可能滞后；以 `python scripts/check_shared_rule_ownership.py` 输出为准（当前 0/0、0 告警） |
| 绑定含新 Rust FFI 但 smoke/文档没有 | 先 `bash scripts/gen-bindings.sh`，再更新 `ios-ffi-inventory` / `ios-ffi-objects` / `ios-ffi-types` 与计数；脚本会强制三者完整匹配 |

## 11. 相关文件

- [docs/IOS-PORT-PLAN.md](IOS-PORT-PLAN.md) — iOS 移植计划、259 函数/10 对象全量盘点、对象生命周期、Android 功能映射、PENDING 0、G2/G4/G5/G8/G12、验收顺序与 22 套对等表
- [ios/SwiftUISmoke/README.md](../ios/SwiftUISmoke/README.md)、[ios/SwiftUISmoke/ChatCoreSmokeView.swift](../ios/SwiftUISmoke/ChatCoreSmokeView.swift)
- [bindings/swift/ChatCoreFFI.swift](../bindings/swift/ChatCoreFFI.swift) — 生成 Swift 绑定（只读权威）
- [scripts/check_ios_smoke_contract.py](../scripts/check_ios_smoke_contract.py)、[scripts/check_shared_rule_ownership.py](../scripts/check_shared_rule_ownership.py)、[scripts/shared-rule-ownership.tsv](../scripts/shared-rule-ownership.tsv)
- [crates/chat-core-ffi/README.md](../crates/chat-core-ffi/README.md) — FFI crate 契约与构建
- [scripts/build-ios-xcframework.sh](../scripts/build-ios-xcframework.sh)、[scripts/gen-bindings.sh](../scripts/gen-bindings.sh)
- [docs/ARCHITECTURE.md](ARCHITECTURE.md) — 整体边界与验证；[docs/SHARED-RULES.md](SHARED-RULES.md) — P0/P1/P2 定义；[docs/SHARED-RULE-OWNERSHIP.md](SHARED-RULE-OWNERSHIP.md) — 归属规则（快照滞后时以脚本为准）
- [docs/TOOLS-CONTEXT.md](TOOLS-CONTEXT.md)、[docs/CONTEXT-STATS.md](CONTEXT-STATS.md)、[docs/OWN-BACKUP.md](OWN-BACKUP.md)、[docs/DEEPSEEK-IMPORT.md](DEEPSEEK-IMPORT.md)、[docs/CHATBOX-BACKUP.md](CHATBOX-BACKUP.md)、[docs/MODEL-CATALOG.md](MODEL-CATALOG.md) — 各领域契约与缺口
