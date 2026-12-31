# 架构与边界（2.0.0-r）

> 更新：2026-12-31（P0-1 上下文统计 / P0-4 Chatbox 收尾 / P0-5 提示词与请求装配 / P0-6 Anthropic 流与工具契约迁入 Rust 后；含并行 own_backup / model_registry 模块）。旧迁移台账、W1–W9 计划、Simple_UI/Liquid 方案等历史文档已删除；需要追溯可看 git 历史。
>
> 专题文档：[SETTINGS-IA.md](SETTINGS-IA.md)（设置信息架构）、[API-CONFIG-FLOW.md](API-CONFIG-FLOW.md)（API 配置动线）、[CONTEXT-STATS.md](CONTEXT-STATS.md)（上下文统计口径）、[TOOLS-CONTEXT.md](TOOLS-CONTEXT.md)（工具开关与上下文稳定性研究）、[IOS.md](IOS.md)（iOS 开发）。

## 1. 总览

```
┌──────────── Android（Kotlin + Compose）────────────┐   ┌──── iOS（SwiftUI，待验收）────┐
│ Compose UI / 页面 / 导航 / 输入 / 动效              │   │ SwiftUI 视图 / 导航 / 输入     │
│ Room · DataStore · Keystore · OkHttp/SSE · TTS      │   │ Keychain · PhotosPicker · 通知  │
│ 平台适配与生命周期                                  │   │ 音频 · 分享                    │
└───────────────▲──────────────────────┬─────────────┘   └──────────────▲─────────┬──────┘
                │ UniFFI Kotlin 绑定    │ 生成绑定                         │ UniFFI Swift 绑定
                │ （JNA，libchat_core_ffi.so）                           │ （静态 XCFramework）
        ┌───────┴────────────────────────▼───────────────────────────────▼────────────┐
        │                          chat-core-ffi（UniFFI 唯一出口）                    │
        │  Record / Error / 对象句柄 / 268 个绑定函数（205 顶层 + 63 对象方法）          │
        └───────────────────────────────┬─────────────────────────────────────────────┘
                          ┌─────────────┴─────────────┐
                          │      chat-runtime         │  host 驱动的状态机 + 协议/领域规则
                          │ （会话/消息/设置/请求/流式/ │  （时间/事件/输入由平台注入）
                          │  压缩/备份/同步/工具等）    │
                          └─────────────┬─────────────┘
                          ┌─────────────┴─────────────┐
                          │        chat-core          │  领域类型 / 消息树 / token 估算 / 模型目录解析
                          │   纯核心，无平台依赖        │
                          └───────────────────────────┘
```

Rust **只做共享核心与 host 驱动运行时**；UI、导航、权限、生命周期、数据库、网络传输、密钥库、TTS/通知等全部留在平台层（Kotlin/Swift）。

## 2. Rust crates（实测：139 个 `.rs` / 46,294 非空行）

| crate | 文件 | 非空行 | 测试 | 职责与约束 |
| --- | ---: | ---: | ---: | --- |
| `chat-core` | 6 | 5,513 | 99 | 纯业务核心：领域类型、`message_tree`、token 估算、`model_catalog` 解析、`model_registry`（内置模型表/推导/合并，P0-7）等；无时间/IO/网络/线程/随机 |
| `chat-runtime` | 120 | 33,486 | 440 | host 驱动状态机与协议/领域规则：设置/路由、会话/消息运行时、流式投影与 SSE 负载解析、提示词与请求装配（`prompt_assembly`，P0-5）、工具定义/上下文（P0-6）、压缩、备份/同步（含 `own_backup`）、图片/语音规则等；时间/事件/输入由适配层传入 |
| `chat-core-ffi` | 11 | 7,289 | 78（70 单测 + 8 集成） | 唯一 UniFFI 出口；`crate-type = ["lib","staticlib","cdylib"]`；Record/Error/对象句柄 + 268 个绑定函数（205 顶层 + 63 对象方法） |
| `uniffi-bindgen` | 2 | 6 | 0 | 绑定生成辅助二进制（`uniffi-bindgen` / `uniffi-bindgen-swift`） |

依赖关系：`chat-core-ffi → chat-core + chat-runtime + thiserror + uniffi`；`chat-runtime → chat-core`。`chat-core-ffi` 的依赖图由 `scripts/check_core_boundaries.py` 检查，禁止网络/JNI/异步运行时 crate。

已删除的旧 crate：`chat-ui`（原 UI/状态混合层）、`android-bridge`（手写 JNI）、`chat-markdown`/`chat-net`/`chat-storage`（未被引用的独立旧 crate；所需纯规则已复制进 `chat-runtime`）。**JNI 清零，无 hand-written JNI。**

## 3. 平台层边界

| 层 | 留在平台实现 | 说明 |
| --- | --- | --- |
| Android UI | Compose + MaterialTheme；`app/src/main/java/com/simplechat/app/ui/**` | 页面、导航、输入、菜单、动效、绘制、无障碍；**没有** Simple_UI/Liquid 依赖 |
| Android 数据 | Room/SQLite、DataStore、文件/SAF、Keystore | `data`、`db`、`service` 等；会话/设置的长期状态由 Rust runtime 持有，平台负责持久化与安全存储 |
| Android 网络 | OkHttp/SSE | 提示词/系统块/记忆/尾部注记与每轮指令顺序、请求计划、工具定义/指令、OpenAI 与 Anthropic 流**负载**解析在 Rust；SSE 行/帧、HTTP 传输、重试与取消/线程切换、采样参数与 DTO 组装在 Kotlin |
| Android 系统 | TTS/AudioTrack、通知/前台服务、分享、权限、剪贴板、时区/语言 | 平台回调与生命周期 |
| iOS（待验收） | SwiftUI、Keychain、PhotosPicker、通知、音频、分享 | 通过生成的 Swift 绑定调用同一 Rust API；参考 `ios/SwiftUISmoke/` 与 [IOS.md](IOS.md) |

## 4. 已迁入 Rust 的规则（概要）

- 模型发现响应解析（`parse_model_listing`，含 data/models/gateway map、上下文/输出窗口、vision/thinking/effort/wire）。
- 设置核心/路由/profile/连接/外观/主题/排版/行为/同步配置校验与编码。
- 会话/消息运行时：发送→流式→取消→持久化→重开恢复，消息树/版本/删除/分叉/回收站规划。
- 请求装配：Anthropic/Responses/OpenAI 请求计划、Anthropic 历史投影（历史只发最终正文；prefix/follow-up 保留工具块）、上下文压缩（候选/切点/分类/摘要/批次状态机）、工具策略/上下文 token、回复时间线、跨对话记忆、标题/提醒/时间上下文。
- 提示词与请求装配（P0-5）：`chat_runtime::prompt_assembly` 统一 system/preset 拆分与 `BAN_ENGLISH_THINKING_PROMPT`、Anthropic 单串 system（保留旧 `appendLine` 换行布局）、OpenAI/Responses 系统块顺序（research → modelSwitch → system → recap）、可发送消息过滤与跨对话记忆（仅最新 user 目标/前缀）、尾部注记分支（仅官方 DeepSeek 的 Anthropic 走 `dateFromReminder`），以及每轮 app 指令顺序与最新 user 前插入位置；本地化模板/时间文本、附件读回与 DTO/采样/工具选择仍留平台。
- 流负载解析：OpenAI `p13_content::decode_payload` 与 Anthropic `p13_content::anthropic_stream`（`message_start/delta`、内容块增量、tool_use/搜索/读链/citations/usage/error；P0-6）；SSE 行/帧与 HTTP 仍由平台负责。
- 工具契约（P0-6）：`chat_runtime::tool_definitions` 统一 wire 名称、英文工具指令、图片/独立联网工具 schema、`clientToolNames` 与运行时工具状态说明；`anthropic_request`/`tool_context` 直接读取，Kotlin `ToolDefinitions.kt` 只缓存 FFI 表供 OpenAI/Responses DTO 与既有调用使用。
- 上下文统计（P0-1）与 Chatbox V2/V3 导入（P0-4）：见 [CONTEXT-STATS.md](CONTEXT-STATS.md) 与 [CHATBOX-BACKUP.md](CHATBOX-BACKUP.md)。
- 其他：备份/导入字段映射与计划、WebDAV 同步计划/XML/路径/日期、图片请求/响应/路由、语音配置/请求/响应诊断/内置目录/系统音色筛选、生成图引用/附件 token、分享/选中文本、PCM/语音分块等。

## 5. FFI 与构建产物

- **Android**：`libchat_core_ffi.so`（唯一 Rust 原生库，`arm64-v8a` + `x86_64`），由 `crates/chat-core-ffi` 的 `cdylib` 交叉编译；JNA 的 `libjnidispatch.so` 随 JNA AAR 打包。APK 通过 `ndk.abiFilters` 仅保留这两个 ABI。
- **iOS**：`chat-core-ffi` 的 `staticlib` → `arm64-apple-ios`（真机）+ `arm64-apple-ios-sim`（模拟器）→ `XCFramework`；Swift 绑定由 `uniffi-bindgen-swift` 生成。详见 [IOS.md](IOS.md)。
- **生成绑定（入库，不手改）**：`bindings/kotlin/com/simplechat/core/chat_core_ffi.kt`（13,400 行）、`bindings/swift/ChatCoreFFI.swift`（10,004 行）+ `ChatCoreFFIFFI.h`（3,260 行）+ modulemap。`bash scripts/gen-bindings.sh --check` 校验漂移。
- **线程模型**：UniFFI API 同步；移动端调用方切后台线程（Kotlin 现有 `Dispatchers.IO`；iOS 使用后台 Task/队列，勿在主线程做重计算）。
- **错误**：Rust 错误用 `uniffi::Error` 枚举跨语言暴露（如 `CatalogError.InvalidListing` / `MissingCollection`）；UI 文案由平台层本地化。

## 6. 验证（2026-12-31 P0-5/P0-6 后实测；Kotlin/JVM 与设备回归由 lead 统一执行）

```powershell
# 工作目录：仓库根
cargo test --offline
cargo build --locked --release -p chat-core-ffi
python scripts/check_core_boundaries.py
python scripts/check_native_ui_guards.py
bash scripts/gen-bindings.sh --check
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:assembleDebug :android-app:assembleDebugAndroidTest --console=plain
.\gradlew.bat :android-app:testDebugUnitTest --no-build-cache --console=plain
```

| 项 | 结果 |
| --- | --- |
| Rust 全工作区 | **617 单元/集成测试全部通过**（core 99、runtime 440、core-ffi 78=70 单测+8 集成；含 `prompt_assembly` 10、`anthropic_stream` 11、`tool_definitions` 4、`own_backup`/`model_registry` 新模块）；`cargo build --locked --release -p chat-core-ffi` 通过（产出 staticlib/cdylib） |
| 核心边界 | `CORE_BOUNDARY_CHECKS_PASSED`（核心源码无时钟/IO/env/网络/线程/随机；正常依赖图 90 包，无网络/JNI/异步运行时） |
| UI/旧路径守卫 | `NATIVE_UI_GUARDS_PASSED`（0 手写 JNI、无 `NativeCore`/`android_bridge`、无 Simple_UI/Liquid、单一 `libchat_core_ffi.so`） |
| 绑定漂移 | `BINDINGS_UP_TO_DATE`（相对 P0-5 生成前快照新增 33 个导出、0 删除：P0-5 `promptPlan`/`promptInstructionsPlan`、P0-6 `anthropicStreamDecodePayload`/`anthropicStreamErrorMessage`/`toolDefinitionsPlan`/`toolRuntimeInstruction`/`toolWebTools`、P0-7 `resolveModelInfo`/`knownModels`/`pickerModels` 等、`ownBackup*` 15 项；共 205 顶层函数） |
| Android 编译 / APK | lead 统一编译与集成 APK 构建通过（P0-5 阶段，含并行代理改动） |
| JVM 全量 | **230 suites / 2561 tests，0 failed / 0 errors / 13 skipped**（lead 统一执行；含新 `PromptAssemblyPlanTest`、更新后的 `BanEnglishThinkingTest`/`ContextUsageTest`、`ContextUsageTest` 16 项、`AnthropicStreamParserTest` 25、`AnthropicRequestBuilderTest` 49） |
| 设备回归 | lead 集成 APK **22 套设备回归全部通过**（P0-5 阶段，含并行代理改动） |
| iOS | **未验收**（本机 Windows；由用户在公司 Mac 继续） |

## 7. 已知限制 / 技术债

- **iOS 未验收**：SwiftUI 样例、XCFramework 脚本、Swift 绑定已就绪但未在 Mac 编译/运行；按 [IOS.md](IOS.md) 继续。
- **大文件**：`ChatScreen.kt` 2,237 行（唯一 >1000 行）；`ChatViewModel.kt` 752、`RootScreen.kt` 628、`ChatViewModelPartsStreamAttempt.kt` 564、`InputBar.kt` 546 仍 >500（见 [FILE-SIZE.md](FILE-SIZE.md)）。
- **API 粒度**：`chat-core-ffi` 268 个绑定函数（205 顶层 + 63 对象方法）中仍有 JSON 字符串 `*_plan` 形态的过渡接口；后续可合并为 typed 粗粒度业务 API（不阻塞 iOS 接入）。
- **核心内少量 UI/主题规则**：`thinking_display::should_animate_thinking_expand`（动画/像素阈值）与 `settings_theme` 的壁纸 blur/opacity 钳制仍在 runtime/core；`chat-runtime` 保留 host 驱动状态机（符合当前“规则/长期状态在 Rust”边界）。
- **真机未跑**：API29 已覆盖 21 套；真机八套与性能/视觉基线、iOS 真机/模拟器均未验证。
- **工具链**：`rust-toolchain.toml` 固定 `nightly-2026-12-02`；跨机器（含 Mac）需先安装该 toolchain 与对应 target。
- **无共享 UI 库**：已完全移除 Simple_UI/Liquid 与 `:simple-ui-android` module；Android/iOS 各自原生 UI。
