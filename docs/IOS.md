# iOS 开发与集成指南（SwiftUI + UniFFI）

> 状态：iOS **尚未编译、未在模拟器/真机验收**（此前在 Windows 完成脚本、绑定与 SwiftUI 样例源码）。  
> 目标：在 Mac 上用 SwiftUI 调同一套 Rust 核心（`chat-core-ffi`），不重写业务规则、不手写 C 头文件/JNI。  
> 冒烟样例： [ios/SwiftUISmoke/README.md](../ios/SwiftUISmoke/README.md)、[ChatCoreSmokeView.swift](../ios/SwiftUISmoke/ChatCoreSmokeView.swift)。

## 1. 前置（macOS）

- Xcode（含 `xcodebuild`、Swift 工具链）
- Rust 工具链：`nightly-2026-12-02`（由 `rust-toolchain.toml` 固定）
- Python 3（`scripts/gen-bindings.sh` 用它规范化生成绑定）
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

## 2. 生成/核对绑定

Swift 与 Kotlin 绑定均已入库（`bindings/swift/`、`bindings/kotlin/`），请勿手改。

```bash
bash scripts/gen-bindings.sh --check   # 漂移检查，应输出 BINDINGS_UP_TO_DATE
# 如确有 Rust API 变更，先重新生成再提交：
bash scripts/gen-bindings.sh
```

- 生成物：`bindings/swift/ChatCoreFFI.swift`、`ChatCoreFFIFFI.h`、`ChatCoreFFIFFI.modulemap`
- 生成器：`cargo run -p uniffi-bindgen -- generate --library <staticlib> --language swift`
- 绑定是 UniFFI 0.33 proc-macro/library 模式；不要添加 UDL 或手写 C 桥接层。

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

## 4. Xcode 接入（最小 SwiftUI）

1. 新建或打开现有 SwiftUI app target（本仓库**不提交** `.xcodeproj`）。
2. 将 `build/ios/ChatCoreFFI.xcframework` 拖入 target 的 **Frameworks, Libraries, and Embedded Content**；
   静态 XCFramework 选择 **Do Not Embed**。
3. 将 `build/ios/swift/ChatCoreFFI.swift`（或 `bindings/swift/ChatCoreFFI.swift`）加入 **Compile Sources**，
   不要放进 Copy Bundle Resources。
4. 将 `ios/SwiftUISmoke/ChatCoreSmokeView.swift` 加入 target，并在 app 根部视图展示
   `ChatCoreSmokeView()`（例如替换 `ContentView` 的 body）。
5. 选择 arm64 模拟器或真机 Run，点击 **Parse model listing**。

预期：

- 编译通过，无缺失符号；`import ChatCoreFFIFFI`（生成 Swift 文件内）可解析。
- 界面显示 `SWIFT_UNIFFI_SMOKE_PASS`，并包含：
  - `ids=[zeta, alpha]`
  - `zetaContext=65536`
  - `metadata=[alpha, zeta]`

Swift API 形态（生成绑定）：

```swift
let catalog = try parseModelListing(raw: listingJson)   // -> ModelCatalog
catalog.ids                                            // [String]
catalog.contextWindows["zeta"]                         // Int32?
catalog.metadata.first { $0.id == "zeta" }             // ModelMetadata
// CatalogError.InvalidListing / CatalogError.MissingCollection
```

## 5. 继续开发时的边界

- **SwiftUI/UIKit 留平台**：视图、导航、输入、手势、动画、主题、颜色、控件。
- **平台系统能力留 Swift**：Keychain、PhotosPicker/相册、文件/分享、通知、音频、权限、生命周期。
- **共享规则/长期状态走 Rust**：通过生成的 Swift 绑定调用 `chat-core-ffi`；不要重新用 Swift 实现同一规则。
- **线程**：UniFFI 导出均为同步调用；在 iOS 上用后台 `Task.detached` / 队列执行重计算，不要在 `body`/主线程阻塞。
- **时间/IO/随机**：核心不含这些；由 Swift 适配层提供时间/事件/输入或存储结果。
- **参考实现**：Android 的 Compose 页面与平台适配（`app/src/main/java/...`）可作为功能与交互参考；Android 生成绑定是 `bindings/kotlin/...`，Swift 是同一套 UniFFI 契约的另一语言输出。
- **不要**：手写 C 头文件/JNI、引入 Rust UI 方案（egui/slint/objc2/Plico）、恢复 Simple_UI/Liquid。

## 6. 建议的 iOS 落地顺序

1. 先跑通本文第 4 节 smoke（确认 XCFramework + 绑定 + 静态链接）。
2. 建 SwiftUI 外壳（Root/会话列表/聊天/设置/收藏/历史/引导），状态用 SwiftUI/`@Observable` 等原生方式；调用 Rust 的领域命令/查询/状态观察。
3. 接入平台适配：Keychain（API Key/同步密码）、PhotosPicker/相册、文件分享、通知、TTS/音频、权限、剪贴板、时区/语言。
4. 对照 Android 的 21 套设备回归场景逐项补 iOS 验收（搜索高亮、压缩/上下文统计、导入导出/备份、同步、图片生成等）。
5. 回填 iOS 验收记录（Xcode 版本、设备、截图/输出）到本文件与 README。

## 7. 排障

| 现象 | 处理 |
| --- | --- |
| `missing required tool: xcodebuild` | 安装完整 Xcode 并在终端执行 `sudo xcode-select -s /Applications/Xcode.app` |
| `missing Rust target aarch64-apple-ios(-sim)` | `rustup target add aarch64-apple-ios aarch64-apple-ios-sim` |
| `no such module 'ChatCoreFFIFFI'` | 确认已加入 `ChatCoreFFI.xcframework` 且 target 链接它；检查 Framework Search Paths；不要只拖 `.a` 文件 |
| 链接缺符号 | XCFramework 必须设为 **Do Not Embed**（静态库）；Clean Build Folder 后重试；确认选中的 slice 与运行架构一致 |
| 绑定漂移 | `bash scripts/gen-bindings.sh` 重新生成；`--check` 必须为 `BINDINGS_UP_TO_DATE` |
| 旧绑定导致 API 不存在 | 先 `bash scripts/gen-bindings.sh`；重新拷贝 `build/ios/swift/ChatCoreFFI.swift` 到 Xcode target |
| 模拟器架构不匹配 | 当前脚本只产 arm64 模拟器；Intel Mac 需增加 `x86_64-apple-ios` slice |
| 运行时崩溃在 FFI | 检查是否误删静态库/重复链接；确认 Swift 调用未跨线程并发写同一句柄（按绑定 API 文档使用） |

## 8. 相关文件

- [crates/chat-core-ffi/README.md](../crates/chat-core-ffi/README.md) — FFI crate 契约与构建
- [bindings/swift/ChatCoreFFI.swift](../bindings/swift/ChatCoreFFI.swift) — 生成 Swift API（只读）
- [scripts/build-ios-xcframework.sh](../scripts/build-ios-xcframework.sh)、[scripts/gen-bindings.sh](../scripts/gen-bindings.sh)
- [ios/SwiftUISmoke/README.md](../ios/SwiftUISmoke/README.md) — 冒烟样例步骤
- [ARCHITECTURE.md](ARCHITECTURE.md) — 整体边界、所有权与验证
