# SwiftUI smoke（离线、待 Mac 验收）

最小 SwiftUI 端到端样例：Rust `chat-core-ffi` 静态库 → XCFramework → UniFFI 生成的 Swift 绑定 →
SwiftUI 一次点击跑 9 组**纯函数、无状态、不触网/不读写文件**的核心调用：

| # | 调用 | 验证内容 |
| --- | --- | --- |
| 1 | `parseModelListing` | 既有模型目录 smoke：`ModelCatalog` 的 ids / 上下文窗口 / metadata / 供应商字段；`CatalogError` |
| 2 | `contextStatsPlan` | 上下文统计 plan：权重/计数 → `ContextStats` JSON（window/used/total/threshold） |
| 3 | `resolveModelInfo` | 模型能力注册表解析：DEEPSEEK 内置 `deepseek-flash` 的 vision/thinking/window/wire |
| 4 | `deepseekShareId` | DeepSeek 分享链接 → id；`http` 链接被拒绝 |
| 5 | `toolDefinitionsPlan` | 共享工具契约：wire 名称 / client 工具集 / web 工具定义数量 |
| 6 | `toolPolicyPlan`（G11 `imageAdmission`） | 生图准入共享规则：原生 Gemini 路由 + 契约允许 → `allowExplicit`/`allowNativeDirect` 为 true；契约拒绝 → 两者 false 且 `reason=contract_denied` |
| 7 | `toolPolicyPlan`（G14/G17 `toolTurnBudget`） | 轮内预算：100k 窗口、85k used + 3k live → 剩余 12k、`allowTools=true`、`resultCharBudget=6000`、`maxToolCallsThisRound=3` |
| 8 | `toolContractPlan`（G8/G12） | 记忆契约：快照允许 + 全局/会话开启 + limit=5 + 有预取 → `memoryAllowed=true`、`memoryUi.checked=true`、`injectionPlan=USE_PREFETCHED` |
| 9 | `promptPlan`（G10 记忆回放） | 历史 user `u1` 回放保存的 `M1`、最新 `u2` 用当前 `M2`；`memoryMessageId=u2`、`memoryPrefix="M2\n\n"` |

当前绑定快照：`259` 个顶层函数 + `10` 个有状态对象（`39` 个实例方法）；本样例只使用其中 8 个顶层函数（9 组调用），不涉及对象的 `feed`/`finish`/`free` 生命周期。完整盘点和生命周期见 [docs/IOS-PORT-PLAN.md](../../docs/IOS-PORT-PLAN.md)，开发说明见 [docs/IOS.md](../../docs/IOS.md)。

<!-- ios-ffi-summary: top-level=259 objects=10 object-methods=39 records=35 enums=16 error-enums=5 -->
<!-- ios-ffi-refs: parseModelListing, contextStatsPlan, resolveModelInfo, deepseekShareId, toolDefinitionsPlan, toolPolicyPlan, toolContractPlan, promptPlan, ModelCatalog -->

当前状态：**脚本 + 生成绑定 + SwiftUI 源码已完成；Swift 编译、XCFramework 构建与模拟器/真机运行必须在 macOS + Xcode 上完成，尚未验收**。在 Windows/Linux 上可以先跑下面的静态契约检查。

## 1. 任意系统：静态契约检查（无需 Mac）

```sh
# 仓库根；Python 3.8+，零依赖
python scripts/check_ios_smoke_contract.py
```

通过时末尾输出（含逐项摘要）：

```text
IOS_SMOKE_CONTRACT_PASS
binding: top-level=259 objects=10 object-methods=39 records=35 enums=16 error-enums=5
...
```

脚本会解析 `bindings/swift/ChatCoreFFI.swift`，校验：

- 本页的 `ios-ffi-summary` 与绑定计数一致；
- `docs/IOS-PORT-PLAN.md` 的 `ios-ffi-inventory`（259 个顶层函数，按 19 个领域）、`ios-ffi-objects`（10 对象 / 39 方法）、`ios-ffi-types`（35 record / 11 普通 enum / 5 错误 enum）与绑定完全一致；
- 各文档 `ios-ffi-refs` 标记里的名称都是存在的 Swift UniFFI 导出/类型/对象方法；
- `ChatCoreSmokeView.swift` 的 `ios-smoke-contract` 标记列出的 8 个顶层函数都存在且确实被调用，没有未声明的绑定函数调用，并保留 `SWIFT_UNIFFI_SMOKE_PASS` 输出标记。

> 修改约定：新增/删除 smoke 调用时同步更新 Swift 文件里的 `// ios-smoke-contract: ...`；Rust FFI 变化后先 `bash scripts/gen-bindings.sh`，再更新 `docs/IOS-PORT-PLAN.md` 的清单/计数和本页的 `ios-ffi-summary`，最后复跑脚本。正式 API 权威永远是重新生成的 `bindings/swift/ChatCoreFFI.swift`。

## 2. macOS 前置与构建

```sh
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
xcodebuild -version

# 仓库根：先确认绑定没有漂移，再构建静态 XCFramework
bash scripts/gen-bindings.sh --check     # 应输出 BINDINGS_UP_TO_DATE
bash scripts/build-ios-xcframework.sh
```

产物：

- `build/ios/ChatCoreFFI.xcframework`（arm64 真机 + arm64 模拟器静态库、C 头、`module.modulemap`）
- `build/ios/swift/ChatCoreFFI.swift`（UniFFI 生成的 Swift 绑定；与 `bindings/swift/ChatCoreFFI.swift` 一致）
- `bindings/swift/ChatCoreFFI.swift`（同一份规范输出，只读）

## 3. 接入 Xcode（新建或现有 SwiftUI app target）

1. 把 `build/ios/ChatCoreFFI.xcframework` 加入 target 的 **Frameworks, Libraries, and Embedded Content**；
   静态 XCFramework 选择 **Do Not Embed**。
2. 把 `build/ios/swift/ChatCoreFFI.swift` 加入 target 的 **Compile Sources**（不要放进 Copy Bundle Resources）。
3. 把 `ios/SwiftUISmoke/ChatCoreSmokeView.swift` 加入 target，并在 app 的根部视图中展示
   `ChatCoreSmokeView()`（例如替换 `ContentView` 的 body）。
4. 在 arm64 模拟器或真机 Run，点击 **Run core smoke**。

## 4. 通过判据

- 编译无错误、无缺失符号（`ChatCoreFFIFFI` C 模块可被生成 Swift 文件导入）。
- 界面输出 `SWIFT_UNIFFI_SMOKE_PASS`，且以下各行**逐字匹配**（数字来自 Rust 单测 fixture，无网络/文件/时间依赖）：

```text
SWIFT_UNIFFI_SMOKE_PASS
ids=[zeta, alpha]
zetaContext=65536
metadata=[alpha, zeta]
contextStats=window:128000,used:1164,total:1074,threshold:96000
model=deepseek-flash,DeepSeek V4.1 Flash,window:1000000,vision:true,thinking:true
shareId=Example_123
tools=[simplechat_independent_search, simplechat_independent_fetch, generate_image]
g11=explicit:true,native:true,denied:false
g14=allow:true,remaining:12000,resultChars:6000,maxCalls:3
g12=memoryAllowed:true,checked:true,plan:USE_PREFETCHED
g10=messages:3,u1Replay:true,u2Current:true
```

- 无报错弹窗；`CatalogError.InvalidListing` / `CatalogError.MissingCollection` 为 UniFFI 生成类型，`import Foundation` 的 `JSONSerialization` 能解析 `contextStatsPlan` / `toolDefinitionsPlan` 的返回 JSON。
- 如果任一前置断言失败，Swift `precondition` 会在调试构建中停在该行（输出不会出现 `SWIFT_UNIFFI_SMOKE_PASS`）；`parseModelListing` 抛错时界面显示 `CatalogError: ...`。把 Xcode 断言行号、模拟器/真机型号与截图一起记录后再判定失败原因。
- `contextStatsPlan` / `toolDefinitionsPlan` 的 fixture 来自 Rust 契约测试；第 6–9 组 fixture 来自共享规则当前实现（`tool_policy::image_admission` / `tool_turn_budget`、`tool_contract::plan`、`prompt_assembly::plan` 的 G10 记忆回放，与 Kotlin `TurnToolPolicyTest` / `PromptAssemblyPlanTest` 及 Rust 测试同值）。如果 Rust 规则有意变更，先更新 Rust 测试与这些期望值，再更新本页与 smoke。

## 5. 已知限制（验收时注意）

- **未在 Mac 上编译运行**：源码只做了静态契约检查与人工 Swift 语法审查；Swift 6 严格并发/`@unchecked Sendable` 警告、Xcode 版本差异、`JSONSerialization` 数字桥接等仍需首跑确认。
- 当前脚本只产 **arm64 真机 + arm64 模拟器**；Intel Mac 模拟器需额外 `x86_64-apple-ios` slice。
- 样例不测试有状态对象（`DeepSeek*Scanner`/`MessageReader`/`ConversationRuntime`/`SettingsCore`/压缩批次/语音 PCM）与网络/IO；这些按 [docs/IOS-PORT-PLAN.md](../../docs/IOS-PORT-PLAN.md) 的阶段 2–7 验收。
- Rust/Kotlin 仍在并行迁移：若其他分支新增了 FFI 但未重新生成绑定，本样例仍以当前绑定为准；生成后请复跑静态契约脚本并更新期望值（如涉及）。

把 Mac 上的实际命令、Xcode 版本、模拟器/真机型号、输出截图与 22 套对等验收结果补入 [docs/IOS.md](../../docs/IOS.md) 后，才可把该项标为通过。
