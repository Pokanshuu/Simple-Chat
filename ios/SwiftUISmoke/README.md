# SwiftUI smoke（待 Mac 验收）

最小 SwiftUI 端到端样例：Rust `chat-core-ffi` 静态库 → XCFramework → UniFFI 生成的 Swift 绑定 →
SwiftUI 展示 `parseModelListing` 的结果。

当前已完成“脚本 + 生成绑定 + SwiftUI 源码”；**XCFramework 构建和 Swift 编译/模拟器运行
必须在 macOS + Xcode 上完成，尚未验收**。完整 iOS 开发说明见 [docs/IOS.md](../../docs/IOS.md)。

## 前置

```sh
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
xcodebuild -version
```

## 构建

```sh
bash scripts/build-ios-xcframework.sh
```

产物：

- `build/ios/ChatCoreFFI.xcframework`（arm64 真机 + arm64 模拟器静态库、C 头、`module.modulemap`）
- `build/ios/swift/ChatCoreFFI.swift`（UniFFI 生成的 Swift 绑定）
- `bindings/swift/ChatCoreFFI.swift`（同一份规范输出）

## 接入 Xcode（新建或现有 SwiftUI app target）

1. 把 `build/ios/ChatCoreFFI.xcframework` 加入 target 的 **Frameworks, Libraries, and Embedded Content**；
   静态 XCFramework 选择 **Do Not Embed**。
2. 把 `build/ios/swift/ChatCoreFFI.swift` 加入 target 的 **Compile Sources**（不要放进 Copy Bundle Resources）。
3. 把 `ios/SwiftUISmoke/ChatCoreSmokeView.swift` 加入 target，并在 app 的根部视图中展示
   `ChatCoreSmokeView()`（例如替换 `ContentView` 的 body）。
4. 在 arm64 模拟器或真机 Run，点击 **Parse model listing**。

## 通过判据

- 编译无错误、无缺失符号（`ChatCoreFFIFFI` C 模块可被生成 Swift 文件导入）。
- 界面输出 `SWIFT_UNIFFI_SMOKE_PASS`，且显示：
  - `ids=[zeta, alpha]`
  - `zetaContext=65536`
  - `metadata=[alpha, zeta]`
- 错误枚举 `CatalogError.InvalidListing` / `CatalogError.MissingCollection` 为 UniFFI 生成类型。

把 Mac 上的实际命令、Xcode 版本、模拟器/真机型号与结果补入 [docs/IOS.md](../../docs/IOS.md) 后，
才可把该项标为通过。
