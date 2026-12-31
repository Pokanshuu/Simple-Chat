# Simple Chat R（2.0.0-r）

Rust 共享核心 + 原生前端：Android 使用 Kotlin + Compose，iOS 使用 SwiftUI + UniFFI 生成的 Swift 绑定。

- Android 已通过构建、全量 JVM 与 API29 设备回归；iOS 资产已就绪但**尚未编译/验收**，继续开发请直接看 [docs/IOS.md](docs/IOS.md)。
- 架构、边界与验证证据见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)；文件规模见 [docs/FILE-SIZE.md](docs/FILE-SIZE.md)。专题文档：设置信息架构 [docs/SETTINGS-IA.md](docs/SETTINGS-IA.md)、API 配置动线 [docs/API-CONFIG-FLOW.md](docs/API-CONFIG-FLOW.md)、上下文统计口径 [docs/CONTEXT-STATS.md](docs/CONTEXT-STATS.md)、工具开关与上下文稳定性 [docs/TOOLS-CONTEXT.md](docs/TOOLS-CONTEXT.md)、高频控制实时生效 [docs/LIVE-CONTROLS.md](docs/LIVE-CONTROLS.md)、共享规则归属审计 [docs/SHARED-RULES.md](docs/SHARED-RULES.md)、复制对话 [docs/DUPLICATE-CONVERSATION.md](docs/DUPLICATE-CONVERSATION.md)、Chatbox 导入 [docs/CHATBOX-BACKUP.md](docs/CHATBOX-BACKUP.md)、侧滑动效 [docs/REVEAL-MOTION.md](docs/REVEAL-MOTION.md)。

## 目录

| 路径 | 内容 |
| --- | --- |
| `crates/chat-core` | 纯业务核心：领域类型、消息树、token 估算、模型目录解析（无时间/IO/网络/平台依赖） |
| `crates/chat-runtime` | host 驱动的状态机与领域规则：会话/消息/设置/请求/流式/压缩/备份/同步等（时间/事件由平台注入） |
| `crates/chat-core-ffi` | 唯一 UniFFI 出口：`crate-type = ["lib","staticlib","cdylib"]`，生成 Swift/Kotlin 绑定 |
| `crates/uniffi-bindgen` | 绑定生成辅助二进制 |
| `bindings/kotlin` / `bindings/swift` | UniFFI 生成并入库的绑定（勿手改） |
| `app/`、`android-app/` | Android Kotlin + Compose 应用与 Gradle 工程 |
| `ios/` | SwiftUI 冒烟样例与接入说明 |
| `scripts/` | 绑定生成、XCFramework 构建、核心边界与 UI 守卫、图标导入 |
| `artwork/` | 图标 SVG 源与 Lucide 许可 |
| `docs/` | 架构、iOS 开发、文件规模，以及设置/API/上下文/工具/共享规则归属/复制对话/Chatbox 导入/侧滑动效等专题文档 |

## 快速开始（Android / Windows 或 macOS）

前置：JDK 17+、Android SDK、NDK `28.2.13676358`、Rust 工具链 `nightly-2026-12-02`（`rustup toolchain install nightly-2026-12-02 --profile minimal`）。

```powershell
# 工作目录：仓库根（本机 Windows 为 D:\Codes\Simple_Chat_R；macOS 为 clone 目录）
cargo test --offline
cargo build --locked --release -p chat-core-ffi

$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:assembleDebug :android-app:assembleDebugAndroidTest --console=plain
.\gradlew.bat :android-app:testDebugUnitTest --no-build-cache --console=plain
```

macOS/Linux 把 `$env:JAVA_HOME=...` 换成 `export JAVA_HOME=...`，把 `.\gradlew.bat` 换成 `./gradlew`。

- 绑定漂移检查：`bash scripts/gen-bindings.sh --check`（Git Bash / macOS）
- 核心纯度/边界：`python scripts/check_core_boundaries.py`、`python scripts/check_native_ui_guards.py`
- iOS：安装 Xcode 与 Apple targets 后见 [docs/IOS.md](docs/IOS.md)

## 架构约束

- Rust 只做共享核心/运行时；UI、导航、权限、生命周期、Room/DataStore、OkHttp、Keystore、TTS/通知等留在平台层。
- 不新增手写 JNI / C 头文件；跨端只走 UniFFI 生成的绑定。
- 核心源码禁止时钟/文件/环境/网络/线程/随机 API（由 `scripts/check_core_boundaries.py` 守卫）。
- 不引入 Simple_UI/Liquid 或 Rust UI 方案（Plico/egui/slint/objc2 等）。
