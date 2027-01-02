# SimpleChat Android → iOS 界面参考总索引

> 分支：`2.0.0-r`（发布版本 `1.3.0-beta.1`；盘点时 HEAD `53860ff0`，工作区另有未提交的 `MainActivity.kt` / `RevealScaffold.kt` / `RevealGeometryTest.kt` 改动；本次只读代码，未改 app 源码）。构建事实：Gradle 模块 `:android-app`（`android-app/build.gradle.kts`，源码目录映射到 `app/src/main/{java,res,assets}`），`applicationId = com.simplechat.app`，`versionName = 1.3.0-beta.1`、`versionCode = 83`；盘点与截图时构建为 `2.0.0-r` (200) / 包名 `com.simplechat.rust`。下文“源码路径”均相对 `app/src/main/java/com/simplechat/app/`。
>
> **并发变更提示**：盘点期间其他代理仍在修改工作区（非本子代理改动）。本套文档在成稿前已按最新工作区核对，行为相关的差异包括：① `SettingsPage.MEMORY` 的 parent 由 `ROOT` 改为 `CHAT`（手机/单栏/双栏返回统一回「对话体验」）；② API 配置页折叠行文案由「高级设置」改为「高级选项」/`Advanced options`，并补了无障碍展开/折叠状态（`已展开`/`已折叠`，`settings_disclosure_expanded/collapsed`，同样用于主题编辑器的“高级选项”折叠行）；③ 长按菜单 hover：**仅 AI 回复**在内容+间距+操作栏盖 `onSurface` 8% 全宽**直角**矩形（补齐 16dp 列表内边距、贴两侧；无圆角）；**用户气泡不铺整行**，只在自身气泡形状内做按压/hover 深浅过渡（120ms 透明度渐变）；聊天消息不使用 Material 水波纹（性能考虑），自身 ripple 关闭（单层）；④ Reveal 松手判定：打开/关闭均为 `.18`（18%）阈值，速度 ≥400dp/s 按方向判定，并把松手速度带入 `k=260` 临界阻尼落位弹簧（普通松手不回弹）；⑤ 冷启动 Splash 不再等待设置/壁纸（首帧即退出，320ms 淡出）；设置 store 的 native 初始化改为懒加载。若后续再有改动，以交付时的源码为准并按 14 文档“差异记录”更新。
>
> **截图已拍（2027-01-02）**：主代理在 `emulator-5554`（Pixel_8_Pro AVD，Android 14）实际拍摄 **159 张 PNG / 100 个界面单元**；逐模块覆盖、缺项与原因、与文档不一致的实际观察见 [screenshots/COVERAGE.md](screenshots/COVERAGE.md)，分模块勾选见 [14-screenshots-checklist.md](14-screenshots-checklist.md)。缺失项集中在需真实 API/TTS/外网/预置消息数据、动效中间帧与系统选择器；未伪造截图。
> 适用对象：正在做 iOS（SwiftUI）复刻的实现者与负责统一截图的主代理。
> 盘点方式：只读 `app/src/main/java/com/simplechat/app/**`、`app/src/main/res/values*/strings*.xml`、`app/src/main/res/values*/themes*.xml` 与既有设计文档；**未使用 adb、模拟器或真机**。所有“代码确认”均指源码可验证，不代表已在设备上看过像素。

## 0. 怎么用这套文档

1. 先读本文件（范围、证据标记、路由/响应式/开关总表），再读 [01-design-system.md](01-design-system.md) 统一设计 token 与通用控件。
2. 按模块读 `02`–`12`：每个界面条目包含 **建议截图文件名 / 入口 / 布局 / 控件与状态 / iOS 注意点 / 确认状态**。
3. 实现与验收时用 [13-dialogs-and-menus-reference.md](13-dialogs-and-menus-reference.md) 核对全部弹窗、菜单、底部面板是否齐全。
4. 主代理统一拍摄截图时使用 [14-screenshots-checklist.md](14-screenshots-checklist.md) 与 [screenshots/manifest.csv](screenshots/manifest.csv)；命名规范见 [screenshots/README.md](screenshots/README.md)。

### 证据标记（全文统一）

| 标记 | 含义 |
|---|---|
| `[C]` | **代码确认**：路由、结构、文案、状态、交互条件、颜色 token 均能在所列源码中核对。 |
| `[V]` | **待截图确认**：实际像素、间距体感、颜色观感、截断/换行、阴影/模糊/壁纸叠加、系统控件外观等需真机截图确认。 |
| `[?]` | 代码存在分支/数据依赖，但默认构建或常规数据下不易出现，需特定 seed、flag 或产品决策才能确认。 |
| **不可达** | 代码存在但当前构建被 feature flag 隐藏/无入口，不能也不应为它拍默认截图。 |

> 说明：本套文档中 `[C]` 是默认状态。凡条目末尾“待截图确认”只能由真机截图回答的问题，均为 `[V]`；代码里明确存在但需要构造数据/网络的异常态，均标注 `[?]`。**“已覆盖”指代码级覆盖，不等于“已视觉验收”。**

## 1. 平台与构建事实（影响 iOS 复刻的前提）

| 项 | Android 事实 | iOS 对应建议 |
|---|---|---|
| 语言/UI | Kotlin + Jetpack Compose（Material3 + 自研 Simple 控件），单 Activity；`ui/**` 全部不可直接复用（见 `docs/IOS.md` §7） | SwiftUI 重写；共享规则走 Rust FFI（`docs/IOS.md` / `docs/IOS-PORT-PLAN.md`） |
| 顶层路由 | `Route { CHAT, FAVORITES, SETTINGS, IMAGE_SETTINGS, API_SETTINGS }`（`ui/RootScreen.kt`）；`ShellRoute` 同义（`ui/shell/ShellStateDto.kt`） | Chat 为根；Favorites / Settings 及两个深链入口用全屏覆盖或 `NavigationStack` 推入；方案见 §4 |
| 历史抽屉 | 手机窄屏：`RevealScaffold` START 侧滑揭示（整页缩放，宽 78%）；宽屏/横屏（`WideChatMinWidthDp=720` 且横屏或宽≥1000dp）改为左侧常驻 256dp 侧栏；平板竖屏仍用抽屉 | 手机：自定义拖拽抽屉或 `Drawer`；平板/横屏：`NavigationSplitView` 或左右分栏 |
| 搜索 | **不是独立路由**：抽屉/侧栏自身的一种状态（`searchMode`），抽屉从 78% 展开到全宽；宽屏在侧栏里显示 | 可在同一面板内 `if searchMode` 切换内容，避免二次推入造成“方向相反”的动画 |
| 对话大纲 | 右侧 40% 宽面板；窗口 <600dp 走 END 侧滑（前景缩放）；≥600dp 走覆盖层（聊天页不动、仅 scrim） | 手机用自定义拖拽；iPad 用 overlay + scrim |
| 设置 | 手机全屏逐级；窗口宽 ≥600 且最短边 ≥480 用居中悬浮面板（600–839 单栏，≥840 双栏）；`SettingsPage` 24 项 | iPhone：`NavigationStack` 推入；iPad：自定义居中浮层或 `sheet` + 内部左右分栏 |
| 收藏 | 全屏覆盖页（`FavoritesScreen`），从抽屉底栏 ★ 进入 | 全屏 `fullScreenCover` / 推入；iPad 沿用同一全屏页（宽度策略待截图确认） |
| 首次引导 | `onboardingComplete=false` 时根页面直接是 `OnboardingScreen`（6 步向导），完成后进入聊天 | 首启 `if !onboardingComplete { OnboardingView }`；不放进 NavigationStack 以免返回键逃出 |
| 系统栏/键盘 | 聊天页 `statusBarsPadding` 在顶栏、`imePadding` 在输入栏；设置页 `safeDrawing` + `imePadding` | 用 `safeAreaInset`（底部输入栏）与键盘安全区；聊天内容随键盘避让，输入栏始终贴键盘上方 |

### 1.1 当前 Feature Flag 与不可达界面

| Flag / 状态 | 当前值 | 后果 |
|---|---|---|
| `ReadAloudEnabled`（`ui/common/FeatureFlags.kt`） | `true` | 朗读/自动朗读入口可见 |
| `CloudSyncEnabled` | **`false`** | `DATA` 页的「云同步」分组与 `SYNC` 页**默认不可达**；`SyncPage.kt`、`SettingsPage.SYNC` 代码仍存在。iOS 复刻建议先保留实现位，不在首版暴露入口；截图清单中 `SYNC` 标为**不可达/不拍**（详见 10 文档） |
| `ConversationMode` | 保留但界面撤下 | 空态/设置里都没有「创作/扮演」切换，不要新增 |
| 增强记忆 / 索引 | 仅有「尚未开放」文案，无入口 | 不实现 UI |
| 视觉风格（Simple / Liquid 双风格） | 已收敛为 Simple 单一路径 | 外观页只有主题/主题色/输入框风格/图标风格/字体与壁纸，没有 UI 风格切换 |
| 云同步、工具 API 之外的实验项 | — | 以 02–12 文档的页面表为准 |

## 2. 界面盘点总表（按路由/载体）

### 2.1 页面级（Route / SettingsPage / 向导步）

| 类别 | 数量 | 明细 |
|---|---|---|
| 顶层路由 | 5 | `CHAT`、`FAVORITES`、`SETTINGS`、`IMAGE_SETTINGS`（→ 设置 `IMAGE_API`）、`API_SETTINGS`（→ 设置 `API_PROFILES`） |
| 首次引导页 | 6 | `WELCOME`、`KEY`、`MODEL`、`BACKUP`、`THEME`、`FEATURES` |
| 设置页面（`SettingsPage` 枚举） | **24** | `ROOT`、`DATA`、`API_PROFILES`、`API_PROFILE`、`SEARCH_API`、`FILES_API`、`IMAGE_API`、`PRESETS`、`MEMORY`、`APPEARANCE`、`CHAT`、`AUTO_COMPACT`、`COT_STYLE`、`THINKING`、`SEARCH_SETTINGS`、`LOADING_WORDS`、`VOICE`、`VOICE_API`、`TRASH`、`SYNC`*、`USAGE`、`ABOUT`、`LICENSES`、`DIAGNOSTICS`（`*` 当前 flag 关闭，不可达） |
| 全屏覆盖页 | 1 | 收藏（`FavoritesScreen`） |
| 抽屉内嵌页 | 1 | 会话搜索（`ConversationSearchPage`，作为抽屉/侧栏状态） |
| 覆盖编辑器 | 2 | 自定义主题编辑器（`CustomThemeEditor`，设置 overlay）、会话壁纸编辑器（`ConversationWallpaperEditor`，聊天内 overlay） |
| 输入面板页 | 7 个 panel state + 简洁根页 | `ATTACH`、`THINKING`、`STATS`、`SETTINGS`、`IMAGE_MODELS`、`IMAGE_RATIOS`；经典/简洁两种外壳；简洁另有「加号根页」 |
| 右侧面板 | 1 | 对话大纲（`ChatMessageIndexPanel`，手机 END 侧滑 / 平板覆盖层） |
| 设置对话框（`SettingsDialog`） | **17 个类型**（见 13 文档） | 服务商、Base URL、模型、手动模型、模型能力、单个能力、API Key、配置名称、删除配置、清空历史、分享链接、分享预览、导入方式、协议、地区、预设编辑、删除预设 |
| 设置 overlay | 2 | 主题编辑器、图标重启确认 |
| 更新对话框 | 3 | 检查中/已最新/失败合并为一个“检查更新”对话框；有新版本；下载中 |
| 其他独立对话框 | 20+ | 历史重命名/删除/批量删除、消息删除 3 选、多选删除、分享图选项、分享图预览、摘录进度、AI 编辑、附件查看/裁剪、来源弹层、收藏夹面板、收藏备注/删除/批量删除/新建夹/重命名夹/删除夹、加载词新增/编辑/删除、语音音色录入、授权/许可、项目许可、字体库、移除字体、更新检查/下载…（全量见 13） |

### 2.2 设置页面父子关系（返回目标，`SettingsScreen.kt` `SettingsPage.parent`）

```
ROOT
├─ DATA
│  ├─ TRASH
│  └─ SYNC*            （flag 关闭，当前无入口）
├─ API_PROFILES
│  ├─ API_PROFILE
│  ├─ SEARCH_API
│  ├─ FILES_API
│  └─ IMAGE_API
├─ PRESETS
├─ APPEARANCE
├─ CHAT
│  ├─ THINKING
│  ├─ COT_STYLE
│  ├─ AUTO_COMPACT
│  ├─ LOADING_WORDS
│  ├─ SEARCH_SETTINGS
│  └─ MEMORY
├─ VOICE
│  └─ VOICE_API
├─ USAGE
└─ ABOUT
   ├─ LICENSES
   └─ DIAGNOSTICS
```

### 2.3 响应式断点（复刻时集中成一处）

| 场景 | 判定 | 表现 |
|---|---|---|
| 设置浮层 | `settingsLayoutMode(width,height,smallest)`：宽 <600 或最短边 <480 → `COMPACT`；600–839 → `FLOATING_SINGLE`；≥840 → `FLOATING_TWO` | 见 08 文档；双栏默认右栏 `USAGE`，单栏默认 `ROOT`；每次打开重置；深链 `IMAGE_API`/`API_PROFILES` 优先 |
| 宽屏聊天常驻侧栏 | `width ≥ 720` 且（横屏 或 `width ≥ 1000`） | 左侧 256dp 常驻侧栏 + 右侧聊天；起始侧栏可见；顶栏 ☰ 变成侧栏开关；聊天内容列上限 720dp、左右各 10dp 内边距 |
| 右侧大纲覆盖层 | `width ≥ 600` | 是：覆盖层（聊天页不动）；否：Reveal 侧滑（前景缩小） |
| 平板分隔 | ≥600dp 时 Row 应用左右安全区 inset，聊天内容居中限制 720dp | 与 iOS 的 `horizontalSizeClass` 不完全等价，需用窗口宽度判断 |
| 抽屉 | 手机宽 78%；搜索态撑到 100%；平板竖屏仍抽屉；宽屏常驻侧栏 256dp | 详见 05 |

## 3. 模块与文档导航

| 文档 | 模块 | 建议截图前缀 | 覆盖内容 |
|---|---|---|---|
| [01-design-system.md](01-design-system.md) | 基础 | — | 栅格/形状/颜色/字体/通用控件/动效/触觉/无障碍 |
| [02-launch-onboarding.md](02-launch-onboarding.md) | 启动与首次引导 | `00-xx` | 冷启动 Splash、冷启揭示、6 步向导、导入方式弹窗、导入中/完成/失败 |
| [03-chat-main.md](03-chat-main.md) | 主聊天 | `01-xx` | 顶栏、空态、消息列表、流式/等待、思考/时间线、错误、生图、折叠、搜索高亮、Banner、滚动条/回到底部、加载 |
| [04-composer-and-panels.md](04-composer-and-panels.md) | 输入栏与输入面板 | `02-xx` | 经典/简洁两种输入栏、编辑态、图片模式、语音、输入框选区菜单、加号面板与三个子页、生图模型/画幅页 |
| [05-history-search-outline.md](05-history-search-outline.md) | 抽屉/搜索/大纲/宽屏侧栏 | `03-xx` | 历史抽屉各态、行菜单、重命名/删除确认、搜索页各态、宽屏侧栏、右侧大纲手机/平板、空态 |
| [06-message-actions-share-export.md](06-message-actions-share-export.md) | 消息操作、分享导出、编辑、查看 | `04-xx` | 长按菜单、操作栏、版本切换、分享多选、删除多选、分享图选项/预览、摘录、AI 编辑、删除三选、图片查看/裁剪、来源弹层、收藏夹面板 |
| [07-favorites.md](07-favorites.md) | 收藏 | `05-xx` | 收藏页各态、筛选菜单、分组、多选、行菜单、收藏夹面板（选择/管理）、各确认框、图片查看 |
| [08-settings-core-chat-voice.md](08-settings-core-chat-voice.md) | 设置：外壳/首页/外观/对话/语音/预设 | `06-xx` | 手机/平板设置外壳、首页 9 行、外观、对话体验及子页、加载词、语音与朗读、第三方声音 API、预设 |
| [09-settings-api.md](09-settings-api.md) | 设置：API 配置 | `07-xx` | 配置列表、编辑页、全部 API 对话框、独立工具 API（搜索/文件/生图） |
| [10-settings-data-trash-usage.md](10-settings-data-trash-usage.md) | 设置：数据/回收站/用量/诊断 | `08-xx` | 数据管理、导出导入、DeepSeek 分享导入、清空历史、回收站两 tab、用量与余额、诊断、隐藏的云同步 |
| [11-settings-about-licenses-update.md](11-settings-about-licenses-update.md) | 设置：关于/许可/更新 | `09-xx` | 关于、项目许可、开源许可/详情、更新检查/新版本/下载中、内联通知 |
| [12-theme-and-wallpaper-editor.md](12-theme-and-wallpaper-editor.md) | 主题/壁纸编辑器 | `10-xx` | 自定义主题编辑器四 tab、裁切、调节、文字四子页、字体选择/库/色板、界面面板与高级矩阵、会话壁纸编辑器 |
| [13-dialogs-and-menus-reference.md](13-dialogs-and-menus-reference.md) | 弹窗/菜单总表 | — | 所有 Dialog / Bottom Sheet / Popup Menu / Toast / Banner 的归属、触发、按钮、关闭方式的逐一对照 |
| [14-screenshots-checklist.md](14-screenshots-checklist.md) | 截图执行清单 | — | 拍摄环境、数据准备、分组步骤、P0/P1/P2 优先级、每张截图要确认的点 |
| [screenshots/README.md](screenshots/README.md) | 截图目录 | — | 目录、命名规范、文件格式、交付方式 |
| [screenshots/manifest.csv](screenshots/manifest.csv) | 截图清单（机器可读） | — | 全部建议截图的文件名/模块/标题/入口/状态/优先级 |

## 4. iOS 落地的结构建议（对应代码事实，不改变行为）

| Android 结构 | 建议 iOS 结构 | 关键原因 |
|---|---|---|
| `ShellController` + `SettingsNavController` 纯 Kotlin 状态机 | Swift `@Observable` 的 `AppShellModel` + `SettingsNavigationModel`；路由状态用值类型枚举 | 状态可序列化恢复（Android `rememberSaveable` + JSON）；iOS 用 `@SceneStorage`/Codable 快照等价 |
| `RootScreen` 常驻三层（Chat、Settings、Favorites）+ 动画位移 | `ZStack`：Chat 常驻；Settings/Favorites 按 `route` 淡入/滑入（`matchedGeometryEffect` 不必要）；Chat 加 `offset` 视差 | 避免重建 Chat 导致流式断、草稿/滚动位置丢失；打开设置时聊天仍保活 |
| `RevealScaffold` 手势（START/END） | 自定义 `DragGesture` + 缩放/圆角/阴影的 `GeometryEffect`；或简化成 `Drawer`/`.sheet`（需产品接受动效差异） | 行为细节在 `docs/REVEAL-MOTION.md`；至少保留“拖动跟手、打开需 ≥25% 抽屉宽 / 已打开反向拉离 ≥18% / 速度 ≥400dp/s 按方向判定、点遮罩/返回关闭” |
| `SettingsPageHost` 单一 `when(page)` | 一个 `SettingsPageView` 的 `switch` + 子视图；导航路径 `[SettingsPage]` | 手机 push/pop 与平板高亮/返回都从同一份 parent/ancestor 规则推导；不要写两套页面代码 |
| 自定义 `AppMenu`（Popup） | iOS 用 `.contextMenu`（长按）或自绘锚定 popover；单击下拉用 `Menu`/自定义 popover | Android 菜单是 208dp 宽、46dp 行高、圆角 18、长按从指尖位置弹出、下方放不下翻上方；iOS 原生菜单样式不同，若追求一致需自绘 |
| 自定义 Dialog（卡片 24dp 圆角、20dp 内边距、文字动作） | 自绘居中卡片或 `.alert`；列表选择需可滚动（最高 420dp） | Android 大量“选择即关闭”的单选弹窗，`.confirmationDialog` 可近似但样式/滚动不同；文档中每个对话框都列了按钮与关闭行为 |
| Compose `Dialog` 默认宽度 | iOS 自绘卡片建议上限 360pt | `[V]` Android 实际视觉宽度待截图；两行文字/长列表弹窗需要在窄屏适配 |
| 长按菜单 `combinedClickable` | `.contextMenu` 或自定义 overlay；消息正文需同时支持“长按菜单 / 双击/长按选文本 / 单击 peek / 编辑点击” | 这四类手势在同一消息上互斥/复用，要按 03/06/12 文档的状态规则处理 |
| `imePadding` / `WindowInsets` | `safeAreaInset` + 键盘监听；输入栏贴键盘；面板随键盘上移 | 输入面板展开时若键盘也弹出，Android 上点文本框会收面板；iOS 需同样在 focus 时收起面板 |
| 系统 TTS/ASR、分享、文件选择、相册 | `AVSpeechSynthesizer` / `SFSpeechRecognizer`（或服务商 ASR）；`UIActivityViewController`；`UIDocumentPicker`；`PhotosPicker` | 界面文案和状态要保留；OS 选择器本身不要求与 Android 一致 |
| 图标 | Android 用 Lucide 矢量（`AppIcons` / `res/drawable/ic_lucide_*`，线性、约 18–24dp、2px 描边） | iOS 用 SF Symbols 近似时，要保持图标语义与“线性”观感；本套文档给出每个按钮的 Lucide 名称或语义 |

## 5. 文案与本地化

- 中文文案在 `app/src/main/res/values/strings*.xml`，英文在 `values-en/strings*.xml`；本套文档引用的是**中文原文**（引号内即界面应显示的文字）。
- 本套文档的所有文案都可以在源码中直接搜到；复刻时建议给 iOS 用相同语义的 key，而不是复制 Android 资源结构。
- 文案含 `%1$s`、`%1$d` 等占位符与换行 `\n`；iOS 端 `String(format:)` 时注意顺序（部分语言会调整）。
- 复数：收藏夹条目数使用 `plurals.favorites_folder_items`（中/英均按数量取词）；来源数量用 `plurals.search_sources`；iOS 用 `String(localized:)` 的 plural 或按数量分支。
- 长文案/超长标题：需要保持单行 `maxLines=1, Ellipsis` 或按文档标注的 2 行；英文通常更长，**英文截图是必须的溢出检查**。
- `[V]` 中文换行与标点挤压在 iOS 上会不同，截图清单中专门列了英文/深色变体。

## 6. 覆盖与待确认清单（摘要）

| 项 | 状态 |
|---|---|
| 文档产出 | 本目录 **16 份 Markdown**（00–14 + `screenshots/README.md`，约 47 万字节）+ `screenshots/manifest.csv`（531 行）；模块文档 02–12 共 **137 个 `Sxx-yy` 主条目**（`S00-01`…`S10-10`；另有 `S07-03a`–`S07-03d` 4 个子条目，编号共 141 个），可按截图文件名前缀反查 |
| 路由/页面枚举 | 5 路由、6 引导步、24 设置页、7 输入面板态、2 编辑器、2 设置 overlay、3 更新对话框，全部有代码位置与说明 |
| 普通对话框/面板/菜单 | 见 13 文档逐项编号；无遗漏（含 loading words、voice entry、font library 等非 SettingsDialog 类型） |
| 当前构建不可达 | `SYNC` 页面、数据页云同步分组（flag）；`ConversationMode` 切换 UI、增强记忆 UI、旧双视觉风格（已删除/未暴露） |
| 仅代码确认、必须截图后才能签收的视觉项 | 全屏设置滑入/视差、平板设置面板几何与 scrim、Reveal 手势中间帧、毛玻璃/壁纸叠加、对话框实际宽度与暗色对比、输入面板高度上限、颜色观感、字体/动态字号、英文与深色下的溢出、长列表性能、系统选择器/键盘形态 |
| 建议截图数 | **531 张** = P0 必拍 **192** + P1 建议 **217** + P2 可选 **122**；见 [14-screenshots-checklist.md](14-screenshots-checklist.md) 与 `screenshots/manifest.csv`（按模块统计/过滤方法/前置数据见 14） |
| 待截图确认 | 跨模块汇总见 14 文档 §5；各模块文档末尾均有“待截图确认清单”；`[?]` 项需构造数据/真实网络或产品决策（如 iOS 更新与图标风格策略、回收站确认按钮颜色、`已选 N 条` 语义等） |

## 7. 源码地图（查找依据）

| 关注点 | 主要文件（`app/src/main/java/com/simplechat/app/` 下） |
|---|---|
| 顶层外壳/路由/覆盖层 | `ui/RootScreen.kt`、`ui/RootScreenParts1.kt`、`ui/RootPageLayersController.kt`、`ui/HistoryOverlayController.kt`、`ui/shell/*`、`ui/chat/RevealScaffold.kt` |
| 聊天主体 | `ui/chat/ChatScreen.kt`、`ChatScreenParts1–3.kt`、`TopBar.kt`、`EmptyState.kt`、`MessageList.kt`、`MessageListParts1–4.kt`、`ProcessPanel.kt`、`ThinkingHeader.kt`、`StickyThinkingHeader.kt`、`TimelinePanel.kt`、`ReplyTimelineView.kt`、`SourceSheet.kt` |
| 输入栏/面板 | `ui/chat/InputBar.kt`、`InputBarParts1.kt`、`PromptComposer.kt`、`InputPanels.kt`、`InputPanelsParts1–4.kt`、`GptToolPanel.kt`、`VoiceComposer.kt`、`VoiceInput.kt`、`Attachments.kt`、`AttachmentsParts1–2.kt`、`MessageEditDialog.kt` |
| 分享/导出/编辑 | `ui/chat/MessageShareTools.kt`、`MessageShareControls.kt`、`MessageShare*.kt`、`ShareExport.kt`、`ShareComposeRenderer.kt`、`ShareImageStyle.kt` |
| 抽屉/搜索/大纲 | `ui/history/HistoryDrawer.kt`、`HistoryDrawerParts1.kt`、`ConversationSearchPage.kt`、`ui/RootSearchContent.kt`、`ui/chat/ChatScreenParts3.kt`（`ChatMessageIndexPanel`）、`ui/chat/MessageIndex.kt`、`MessageOutline.kt` |
| 收藏 | `ui/favorites/*` |
| 设置 | `ui/settings/SettingsScreen.kt`、`SettingsScreenParts1–16.kt`、`SettingsScreenPageBody.kt`、`SettingsScreenDialogs.kt`、`SettingsTabletPanel.kt`、`SettingsLayout.kt`、`ServiceApiDialog.kt`、`SettingsRecycleBin.kt`、`SettingsTrashPages.kt`、`SyncPage.kt`、`SettingsUsageDiagnostics.kt`、`SettingsVoiceApiPage.kt`、`CustomThemeEditor.kt`、`WallpaperEditorParts1–2.kt`、`ThemeTextEditor.kt`、`TypefacePicker.kt`、`FontLibraryDialog.kt`、`UpdateDialogs.kt`、`Licenses.kt`、`SettingsScreenParts9.kt`（预设编辑） |
| 引导 | `ui/onboarding/*` |
| 通用控件/弹窗 | `ui/common/Dialogs.kt`、`SimpleOverlays.kt`、`Controls.kt`、`ControlsParts1.kt`、`AppControls.kt`、`AppButtons.kt`、`AppMenu.kt`、`Selection.kt`、`AppGeometry.kt`、`Motion.kt`、`Icon*.kt` |
| 主题/色板 | `ui/theme/*`（`Theme.kt`、`Color.kt`、`Type.kt`、`tokens/*`、`Wallpaper*.kt`、`FloatingGlass.kt`、`SystemBars.kt`） |
| 既有设计文档（建议一并读） | `docs/REVEAL-MOTION.md`（侧滑/大纲动效）、`docs/COMPOSER.md`（输入框两风格与加号面板）、`docs/CONTEXT-STATS.md`（上下文统计口径）、`docs/API-CONFIG-FLOW.md`（API 编辑动线）、`docs/SETTINGS-IA.md`、`docs/TABLET-SETTINGS.md`、`docs/EXPORT-FORMATS.md`、`docs/CHAT-PRESENTATION.md`、`docs/IOS.md`、`docs/IOS-PORT-PLAN.md` |

## 8. 维护约定

- 本目录只描述**界面与交互**；规则细节（请求装配、压缩算法、导入解析、分享图文本规则等）以 `docs/` 下各专题与 Rust/FFI 契约为准，不在此重复。
- 若实现中改动文案/新增界面，请同步：本目录对应模块文档 → `screenshots/manifest.csv` → `14-screenshots-checklist.md` 的统计与待确认清单。
- 截图到位后，把条目的 `[V]` 项改为“已确认 + 截图文件名”，并在 `14-screenshots-checklist.md` 勾选；**不要删除本文档中的 `[C]` 代码依据**，它是后续回归的基准。
