# Simple Chat R（2.0.0-r）

Rust 共享核心 + 原生前端：Android 使用 Kotlin + Compose，iOS 使用 SwiftUI + UniFFI 生成的 Swift 绑定。

- Android 已通过构建、全量 JVM（242 suites / 2703 tests，0 failed / 13 skipped，当前以 [ARCHITECTURE.md](docs/ARCHITECTURE.md) §6 为准）与 API29 设备回归：Round 11 最终构建全量 22 套 / 140 PASS（`artifacts/r11-*.log`）；Round 12–13 侧滑/投影/底幕改动按用户要求只跑定向套件 `navigation` 22 + `composer` 7 + `appearanceMatrix` 5 = 34 PASS（`artifacts/r12-*.log`）。iOS 资产（259 顶层导出 / 35 record / 10 对象、文档、Swift 冒烟样例 8 个顶层函数覆盖 G11/G14/G17/G8/G12/G10、契约脚本）已就绪但**尚未在 Mac 编译/验收**，继续开发请直接看 [docs/IOS.md](docs/IOS.md) 与 [docs/IOS-PORT-PLAN.md](docs/IOS-PORT-PLAN.md)。**G4 历史 reasoning 回放/缺失守卫在 Rust `promptPlan`（Round 9）**、**G8/G12 记忆门控/契约修复计划在 Rust `toolContractPlan`（Round 11）**、**G14 轮内工具预算 + 单次结果字符预算在 Rust `toolPolicyPlan` op `toolTurnBudget`（Round 12/15）；G11 生图准入在 `toolPolicyPlan` op `imageAdmission`（Round 16，显式/重试/原生直连均受契约门控）；G3 原「图片工具按 intent 逐轮暴露/Flash 切路由」已消除（Round 14 审计）**，Swift 直接复用；**G10 记忆按消息回放已进 Rust `promptPlan`（Round 20；`memoryHistory`/`memoryPrefixes`）**；G2 Anthropic 工具说明尾部化在 Rust 共享层；G5 Anthropic 同轮完整 content 仍在 Kotlin 网络层、Swift 需实现同一契约。Round 12–14 侧滑最终口径：整页等比缩小 + 上下等高（`gap = max(状态栏, 导航栏)`、`revealFitScale = (H − 2·gap)/H`、`translationY = 0`；内容一起变小、不裁剪、无 5%H 带；`artifacts/r14-reveal-equal.png`）、侧边栏全程不压暗（删除 `RevealShade`）、START 整块抽屉表面（底色+壁纸+底栏渐变）铺满全屏修掉左抽屉底部色差、投影从拖动第一帧随进度 0→12dp 连续出现；Round 15 扩展 `toolTurnBudget` 返回 `resultCharBudget`，Kotlin 独立搜索/抓取与 Flash 读链按剩余窗口截断单次结果；Round 17 增加 `maxToolCallsThisRound` 按剩余预算限制本轮工具调用数；Round 19 增加 `turnResultCharBudget` 整轮累计结果字符预算（4k–24k，耗尽后停止后续调用；轮内摘要仍未做；全量 Rust 886 / JVM 2693 通过）；Round 20 修复 G10：`promptPlan` 支持 `memoryHistory` 回放历史 user 的已注入记忆并输出 `memoryPrefixes`，Android 用私有 SharedPreferences 侧存（前缀跨轮稳定；侧存不进备份），全量 Rust 887 / JVM 2694 通过；Round 23 为 G14 补确定性轮内历史压缩（`compactToolHistory`，更早工具结果截为 excerpt+marker、保留最近 2 条与配对 id；模型化摘要仍未做）；Round 26 将 G10 侧存抽成可测试后端并加 3 个 JVM 测试，全量 Rust 887 / JVM 241 suites·2699 tests 通过；Round 16 修复 G11：`imageAdmission` 统一门控显式生图/重试/自动工具/原生 Gemini 直连，契约不允许时不再绕过（Rust 886 / JVM 2692 全量通过）。Round 11 的经典输入框 28dp 同心圆角 + 12dp 等宽边距、上下文统一按窗口占比与旧摘要排版保持不变。**真实 API key 未实测**（[TOOLS-CONTEXT.md](docs/TOOLS-CONTEXT.md) §10.6–10.11）。
- **Round 32–33（2027-01-01，真机反馈修复 + 底部按钮亚克力）**：左侧抽屉改为**静态全屏玻璃底幕**——壁纸源 + 与抽屉相同的 Haze/亚克力 tint + 底栏渐变只画一次在静态层，underlay 只保留透明内容；任意壁纸/深浅主题下系统栏带与抽屉同表面、不再露出原始壁纸，Haze 不再跟随移动层每帧重算。API34 模拟器实测（深色+黄色壁纸+78% 亚克力）：旧版开左抽屉帧耗时 p50 73–89ms、卡顿帧 30–33/33–38；修复版 p50 34–42ms、卡顿帧 1–8/62–69（`artifacts/r32-gfx-ab.txt`；`r32-old-yellow-drawer.png` vs `r32-yellow-dark-3btn-drawer.png`）；浅/深主题×红/蓝/绿/黄壁纸无接缝（`r32-*-drawer.png`、`r33-blue-light-footer-acrylic.png`）。「界面 → 高级选项」的悬浮控件表新增「侧边栏底部按钮」行：设置/收藏/新对话三个按钮的不透明度、亚克力、主题色与其它控件共用 `ControlEffects`（`InterfaceControl.SIDEBAR_FOOTER`），默认继承全局、可逐项取消（`artifacts/r33-advanced-expanded.png`、`r33-footer-opacity-off-crop.png`、`r33-footer-acrylic-off-crop.png`）。JVM 全量 **241 suites / 2699 tests，0 failed / 13 skipped**（`artifacts/r33-jvm-full.log`）；Rust 本轮未改（沿用 887，`artifacts/r23-rust-full.log`）。
- **Round 34（2027-01-01，贴边/回弹/滚动条/模糊性能）**：侧滑改**贴边模型**（`RevealParallax = 1`，抽屉/大纲与页面同速，页面抽屉侧边缘全程贴住抽屉边缘）；普通松手/关闭用临界阻尼**不再回弹**，只有手动拖过 0/1 才保留 ζ=.76 回弹（手动越界动画阈值降到 1e-4）。滚动条拖动坐标统一到消息视口（手势移到 backdrop Box，`ChatScrollBar` 自量视口；命中带限制在 track 内），列表跳转等手指停顿 600ms 或松手才执行、逐行触觉移除；`StickyThinkingHeader` 惰性读首条可见消息、行菜单状态按行 `derivedStateOf`、按下位置改非快照。模糊性能：弹窗菜单改**静态亚克力**（不再把 `RootScreen` 当跨窗口 Haze 源），删除每面玻璃每帧数千个 4px 噪点 `drawRect`，剩余 Haze 用 `HazePerformanceMode.Performance`，前景遮罩/rim 放独立 `graphicsLayer`；侧栏底部三按钮改为薄层透出静态底板模糊并启用内容淡出蒙版。证据：`artifacts/r34-attached-middrag.png`、`r34-gfx-menu.txt` vs `r42-gfx-menu.txt`、`r40-gfx-drag-steady.txt`（按住拖动稳定段 0 janky / 105 帧）、`r41-pattern-footer-crop.png`、`r43-dark-footer-crop.png`；全量 JVM **241 suites / 2699 tests**（`artifacts/r43-jvm-full.log`）；Rust 未改（沿用 887）。
- **Round 35（2027-01-01，对齐 main 的满血模糊 + 冷启动过渡）**：按用户「看 main」要求把模糊配方对齐 main：模糊半径由亚克力强度在 **4–24dp 线性插值**、`noiseFactor = 0`（不再有 Haze 噪点 / 每帧 4px 噪点循环）、`needsLiveSurface` 增加「面板不透明度 < 100%」条件。恢复**弹窗菜单实时模糊**与**侧边栏底部三按钮实时模糊**：底栏按钮以「底板 + 列表行」为 Haze 源，只在抽屉可见（START）时建立源/效果，无实时模糊能力时退回 ≥94% 不透明底色；弹窗 Haze 源重新挂回 `MenuBackdropHost`。START 全屏玻璃底幕只在可见时组合（对齐 main 的 `drawerVisible` 门控），关闭后不再保留隐藏的 Haze 源。**冷启动**：系统 Splash 保持到设置到位、RootScreen 开始组合、壁纸预加载完成且首屏已绘制，再用 320ms 交叉淡出到完整界面+壁纸；设置异常时 2.2s 超时兜底。验证：菜单实时模糊 13–16 janky / 107–115 帧、p95 34–61ms（`artifacts/r46-gfx-menu.txt`；旧版 19–27/98–105、p95 73–133ms）；抽屉开合 8–18 janky/99–111、p95 44–69ms（`r46-gfx-drawer.txt`），按住拖动稳定段 2 janky/108、p50 34ms、p99 48ms（`r46-gfx-drag-steady.txt`）；冷启动逐帧 `r46-cold.mp4` / `r46-cold-contact.jpg`；底部按钮与菜单 `r46-footer-haze-crop.png` / `r46-menu-haze.png`。全量 JVM **241 suites / 2699 tests**（`r46-jvm-full.log`）；Rust 未改（887）。
- **Round 36（2027-01-01，水波纹对齐 main + 底栏真实文字模糊 + 侧栏静态底板 + API 配置页去装饰）**：① **水波纹**：main 构建关闭 Rust 桥接时实际走平台 `clickable` 默认 Material 波纹；本分支默认强制自绘 `SimpleRipple` 造成差异。`simpleRowClick`/`AppButtons` 默认改回平台波纹（`sample = LocalRippleSampler.current`，默认 null），删除默认 `nativeAppRippleSampler`；菜单/行/按钮显示 Material 波纹（`artifacts/r48-ripple-platform.jpg`）。② **底栏三按钮**：查明「采样壁纸吃不到文字、采样列表又因源背景透明而盖不住下方清晰文字」后，最终使用「抽屉底板 + 未遮罩列表行」作为 Haze 源：底板在 underlay 内按整窗 wallpaper 映射不透明绘制并垫在源内部；手机窄抽屉取消提前淡出，行保持清晰直到真正滚到按钮下面才被模糊，列表视口在按钮下缘截止（不进导航栏）；按钮薄底与面板不透明度互补（78%→22%），Haze 用 `Performance` 模式、仅 START 可见时挂载（`r53-footer-full-crop.png`、`r53-drawer.png`、`r53-bottomright-crop.png`）。③ **侧栏底板**：背后是静态壁纸，窄抽屉改用 `WallpaperImage` 预模糊档位静态绘制（`staticSidebarWallpaperBlur`：16–76、保留用户更高模糊），不再为壁纸跑整屏实时 Haze；手机 Haze 只剩底栏按钮（底板+列表）与弹窗（内容）。④ **API 配置页**：去掉「1 · / 2 · / 3 ·」装饰编号，改为与设置首页一致的普通分组标题；「测试连接并获取模型列表」从卡片内大胶囊按钮改为卡片里的普通动作行，测试结果作为行副标题（失败红字），与「选择模型 / 模型能力与参数」同一节奏（`r49-apipage2.png`、`r49-apitest-crop.png`）。验证（API34，浅色/深色 + 30 会话 + 彩色图案壁纸）：抽屉开合 6–10 janky / 97–99 帧、p50 36–38ms、p95 61–65ms（`r53-gfx-drawer.txt`）；按住稳定拖动 1–3 janky / 118–119 帧、p50 32–34ms、p95 38–42ms、p99 38–48ms（`r53-gfx-drag.txt`）；全量 JVM **242 suites / 2703 tests**（`r53-jvm-full.log`）；Rust 未改（887）。
- 架构、边界与验证证据见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)；文件规模见 [docs/FILE-SIZE.md](docs/FILE-SIZE.md)。专题文档：iOS 移植 [docs/IOS-PORT-PLAN.md](docs/IOS-PORT-PLAN.md)、共享规则归属 [docs/SHARED-RULES.md](docs/SHARED-RULES.md) / [docs/SHARED-RULE-OWNERSHIP.md](docs/SHARED-RULE-OWNERSHIP.md)（PENDING 0，360 文件 / RUST_WRAPPER 85，8/8 探针 clear）、输入框与加号面板 [docs/COMPOSER.md](docs/COMPOSER.md)、错误/预算策略 [docs/ERROR-POLICY.md](docs/ERROR-POLICY.md)、回合工具策略 [docs/TURN-POLICY.md](docs/TURN-POLICY.md)、导入冲突 [docs/IMPORT-CONFLICT.md](docs/IMPORT-CONFLICT.md)、消息展示 [docs/CHAT-PRESENTATION.md](docs/CHAT-PRESENTATION.md)、消息索引 [docs/MESSAGE-INDEX.md](docs/MESSAGE-INDEX.md)、文本分块 [docs/TEXT-CHUNKS.md](docs/TEXT-CHUNKS.md)、预设/压缩档位 [docs/PRESETS-COMPACTION.md](docs/PRESETS-COMPACTION.md)、导出格式 [docs/EXPORT-FORMATS.md](docs/EXPORT-FORMATS.md)、分享图 [docs/SHARE-RENDER.md](docs/SHARE-RENDER.md)、标题生成 [docs/TITLE-GENERATION.md](docs/TITLE-GENERATION.md)、平板设置与导航栏 [docs/TABLET-SETTINGS.md](docs/TABLET-SETTINGS.md)、设置信息架构 [docs/SETTINGS-IA.md](docs/SETTINGS-IA.md)、API 配置动线 [docs/API-CONFIG-FLOW.md](docs/API-CONFIG-FLOW.md)、上下文统计口径 [docs/CONTEXT-STATS.md](docs/CONTEXT-STATS.md)、工具开关与上下文稳定性 [docs/TOOLS-CONTEXT.md](docs/TOOLS-CONTEXT.md)、高频控制实时生效 [docs/LIVE-CONTROLS.md](docs/LIVE-CONTROLS.md)、自有备份 [docs/OWN-BACKUP.md](docs/OWN-BACKUP.md)、模型目录 [docs/MODEL-CATALOG.md](docs/MODEL-CATALOG.md)、DeepSeek 导入 [docs/DEEPSEEK-IMPORT.md](docs/DEEPSEEK-IMPORT.md)、工具契约 UX [docs/TOOLS-CONTRACT-UX.md](docs/TOOLS-CONTRACT-UX.md)、复制对话 [docs/DUPLICATE-CONVERSATION.md](docs/DUPLICATE-CONVERSATION.md)、Chatbox 导入 [docs/CHATBOX-BACKUP.md](docs/CHATBOX-BACKUP.md)、侧滑动效 [docs/REVEAL-MOTION.md](docs/REVEAL-MOTION.md)。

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
| `scripts/` | 绑定生成、XCFramework 构建、核心边界/UI/共享规则归属/iOS 契约检查、图标导入 |
| `artwork/` | 图标 SVG 源与 Lucide 许可 |
| `docs/` | 架构、iOS 移植计划、文件规模，以及错误/预算、回合策略、导入冲突、标题生成、平板设置/导航栏、设置/API/上下文/工具/共享规则归属/备份/导入/复制对话/侧滑动效等专题文档 |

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
- 共享规则归属（PENDING 0，8/8 探针 clear，0 双实现告警）：`python scripts/check_shared_rule_ownership.py --strict-duplicates`；自测 `python scripts/tests/test_check_shared_rule_ownership.py`
- iOS 静态契约：`python scripts/check_ios_smoke_contract.py`（无需 Mac）
- iOS：安装 Xcode 与 Apple targets 后见 [docs/IOS.md](docs/IOS.md)

## 架构约束

- Rust 只做共享核心/运行时；UI、导航、权限、生命周期、Room/DataStore、OkHttp、Keystore、TTS/通知等留在平台层。
- 不新增手写 JNI / C 头文件；跨端只走 UniFFI 生成的绑定。
- 核心源码禁止时钟/文件/环境/网络/线程/随机 API（由 `scripts/check_core_boundaries.py` 守卫）。
- 不引入 Simple_UI/Liquid 或 Rust UI 方案（Plico/egui/slint/objc2 等）。
