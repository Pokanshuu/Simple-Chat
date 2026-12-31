# 平板 / 宽屏响应式设置（悬浮面板）

> 对应需求：SimpleChat 响应式布局适配——平板/宽屏下设置页不是全屏覆盖，而是像 DSH 设置那样
> 变成居中悬浮面板（背景压暗、圆角浮层、左侧导航 + 右侧内容、关闭按钮）；打开设置时默认显示
> 用量统计 / 账户余额；用户补充「空间显示不下的时候就还是只显示第一级界面，总之响应式布局
> 就是看情况来」；并强调「平板下的壁纸要能延伸到侧边栏」——浮层/遮罩不要替换或遮断聊天页
> 与左侧常驻侧栏的连续壁纸。
>
> 实现范围：`ui/settings/SettingsLayout.kt`（纯断点/几何）、`SettingsTabletNavigation.kt`
> （纯导航/默认页/返回策略）、`SettingsTabletPanel.kt`（浮层外壳/左栏/顶栏）、
> `SettingsScreenParts1.kt`（浮层分支与状态接线）、`RootScreen.kt`（透明层/整层 scrim/fade）。
> 页面本身、对话框、导入导出、主题编辑器、语言切换、`SettingsNavController` 全部沿用原实现。

## 1. 结论

| 窗口 | 模式 | 呈现 | 首屏（普通入口） | 返回语义 |
|---|---|---|---|---|
| 宽 < 600dp，或最短边 < 480dp（横屏手机、极矮分屏） | `COMPACT` | **现状全屏逐级**（不改任何手机行为） | `ROOT` 设置首页（原行为） | 原逻辑：子页回 parent，`ROOT` 关闭；深链页关闭；普通重开保留上次页 |
| 600 ≤ 宽 < 840dp 且最短边 ≥ 480dp | `FLOATING_SINGLE` | 居中圆角浮层，**单栏**（不硬塞两列） | **`ROOT` 一级设置目录**（8 个页面入口 + 语言行，共 9 个入口） | 子页回父页；一级入口回 `ROOT` 目录；`ROOT`/关闭按钮/scrim 关闭浮层；深链页返回关闭 |
| 宽 ≥ 840dp 且最短边 ≥ 480dp | `FLOATING_TWO` | 居中圆角浮层，**左栏导航 + 右栏内容** | **`USAGE`**（官方端点「账户余额」，非官方「用量统计」） | 子页回父页（只回右栏）；一级入口 / `ROOT` / 关闭按钮 / scrim 关闭浮层；深链页返回关闭 |

要点：

- **手机竖屏/窄屏完全保持现状**（360dp 等）：`SettingsTopBar`、全屏逐级、`SettingsNavController`
  的 rememberSaveable、顶栏返回与 `RootScreen` 路由返回、普通重开保留上次页——全部不动。
- **每次普通打开重置默认页**：平板浮层在 `false → true` 的“打开帧”重置——单栏回 `ROOT`、
  双栏回 `USAGE`；关闭再开同样回到默认。本次打开内的切换被记住；Activity 重建（换语言等）
  靠 `rememberSaveable` 不重置。
- **深链优先**：`startAtImageApi → IMAGE_API`、`startAtApiProfiles → API_PROFILES`
  （两者同时为 true 时保持原顺序：图片 API 优先）；深链页返回仍关闭浮层回到聊天页。
- **全部入口可达**：单栏首屏 `ROOT` 复用 `RootPage`（4 组 9 行：数据 / API / 余额用量、
  对话体验 / 语音与朗读 / 预设、外观 / 语言行内菜单、关于）；双栏左栏覆盖同样 9 个入口，
  右栏进入所有现有子页（API 编辑与工具 API、数据/回收站/云同步、对话体验子页、语音/声音 API、
  外观/主题编辑器、预设、关于/许可/诊断）。

## 2. 断点与空间判定（纯函数）

`ui/settings/SettingsLayout.kt`：

```kotlin
settingsLayoutMode(widthDp: Int, heightDp: Int, smallestWidthDp: Int = min(widthDp, heightDp))
```

- `widthDp = Configuration.screenWidthDp`（窗口宽度，`RootScreen` 现有宽屏判定同源）。
- 最短边 = `min(widthDp, max(heightDp, smallestWidthDp))`；`smallestWidthDp` 默认取
  `min(widthDp, heightDp)`，应用实际传入 `Configuration.smallestScreenWidthDp`。
  - **IME 收缩不降级**：输入法弹出时 `screenHeightDp` 可能缩到 450 以下，但
    `smallestScreenWidthDp` 仍是设备/窗口短边（如 800）→ 用 `max(height, smallest)`
    还原未收缩的短边：800×500（smallest=800）仍是单栏、1100×450（smallest=800）仍是双栏。
  - **真实矮窗口仍回退**：矮分屏的 `smallestScreenWidthDp` 本身是 400 这类短边
    （700×400、1100×400 且 smallest=400 → `COMPACT`）；横屏手机 720×360（smallest=360）
    → `COMPACT`。
  - 不传第三参的普通二维调用（JVM 测试的 (width, height) 断言）退化为 `min(width, height)`，
    与断点表完全一致；`(700,479)=COMPACT`、`(700,480)=FLOATING_SINGLE` 保持。
- 分级：
  - 宽 < 600 → `COMPACT`；
  - 最短边 < 480 → `COMPACT`（宽 ≥ 600 也回退全屏：横屏手机 720×360、915×412，极矮分屏）；
  - 600 ≤ 宽 < 840 → `FLOATING_SINGLE`；
  - 宽 ≥ 840 → `FLOATING_TWO`。

锁定用例（`SettingsLayoutTest`）：

| 视口 (dp) | 结果 | 说明 |
|---|---|---|
| 320×800 / 360×720 / 599×900 | `COMPACT` | 手机、窄分屏 |
| 600×900 / 700×800 / 720×1280 | `FLOATING_SINGLE` | 分屏/折叠展开/竖屏平板 |
| 800×1280 | `FLOATING_SINGLE` | 1600×2560 @320 竖屏平板（首屏 ROOT 单栏） |
| 839×1280 | `FLOATING_SINGLE` | 单栏上限 |
| 840×900 / 840×1280 | `FLOATING_TWO` | 双栏下限 |
| 1100×800 | `FLOATING_TWO` | 2200×1600 @320 横屏平板（首屏 USAGE 双栏） |
| 1280×800 / 1440×900 | `FLOATING_TWO` | 大平板/桌面窗口 |
| 720×360 / 915×412 / 1100×400 | `COMPACT` | 横屏手机、极矮窗口（最短边 479 及以下） |
| 600×479 / 840×479 / 1100×479 | `COMPACT` | 短边 479 回退 |
| 600×480 / 840×480 / 1100×480 | 单栏 / 双栏 / 双栏 | 短边 480 进入浮层 |
| 600×1100 | `FLOATING_SINGLE` | 平板竖屏分屏 |
| 1000×700 | `FLOATING_TWO` | 平板横屏分屏 |
| 800×500（`smallestWidthDp=800`） | `FLOATING_SINGLE` | IME 高度收缩不降级 |
| 1100×450（`smallestWidthDp=800`） | `FLOATING_TWO` | IME 高度收缩不降级 |
| 700×400（`smallestWidthDp=400`） | `COMPACT` | 真实矮窗口仍回退 |
| 1100×400（`smallestWidthDp=400`） | `COMPACT` | 真实矮分屏仍回退 |

## 3. 面板几何

`settingsPanelMetrics(availableWidthDp, availableHeightDp, mode)`：

- 左右边距 = `max(24dp, 14% × 可用宽)`；上下边距 = `max(24dp, 8% × 可用高)`；
- 面板宽 = `min(可用宽 − 2×横向边距, 640dp 单栏 / 840dp 双栏)`；
- 面板高 = `min(可用高 − 2×纵向边距, 880dp)`；
- 左栏宽 = `208dp`（面板宽 ≥ 760dp）否则 `188dp`（840dp 窗口下面板 604.8dp，左栏 188dp，
  右栏约 417dp、卡片约 353dp，仍宽于手机卡片）；单栏不显示左栏；
- 右栏内容最大宽 = `640dp`（手机/单栏，沿用原设置页上限）/ `560dp`（双栏，在右栏居中）。

> **收窄调整（用户反馈）**：初版按 10% 边距、双栏上限 1040dp、内容上限 760dp 实现后，用户在
> 1100dp 横屏平板上反馈「太宽了，不协调，右边栏完全可以窄一点」——当时面板 880dp（80%）、
> 右栏内容 672dp（卡片约 608dp）。现将左右边距提到 14%、双栏面板上限降到 840dp、右栏内容
> 上限降到 560dp：1100dp 窗口下面板约 792dp（72%）、右栏约 584dp、内容列 560dp、卡片约
> 496dp；1440dp 窗口面板封顶 840dp（58%），更像居中的紧凑对话框。单栏（600–839dp）受 14%
> 边距影响也从 640dp 上界收窄到约 432–604dp（800dp 竖屏为 576dp），更接近手机设置比例。

“可用宽高”是经过 `WindowInsets.safeDrawing` + `imePadding()` 后、由 `BoxWithConstraints`
拿到的实际约束，所以以下情况面板都会自动收进安全区：横屏挖孔/导航栏、IME 弹出、分屏高度变化。

示例（无 insets/IME 的理想窗口，来自 `SettingsLayoutTest`）：

| 视口 | 模式 | 面板 (宽×高) | 横/纵边距 | 左栏 | 内容最大宽 |
|---|---|---|---|---|---|
| 800×1280 | 单栏 | 576×880 | 112 / 102.4 | — | 640 |
| 1100×800 | 双栏 | 792×672 | 154 / 64 | 208 | 560 |
| 1440×1200 | 双栏 | 840×880 | 201.6 / 96 | 208 | 560 |
| 600×900 | 单栏 | 432×756 | 84 / 72 | — | 640 |
| 840×480 | 双栏 | 604.8×403.2 | 117.6 / 38.4 | 188 | 560 |

所有尺寸均有网格不变量测试：边距 ≥ 24dp、面板不越出可用区域、不超过 640/840 宽与 880 高、
左栏只可能 188/208、内容上限只可能 640/560。另锁定了 1100dp 窗口面板占比 70–74%、
右栏内容列严格窄于右栏（`560 < 584`）、840dp 窗口右栏 ≥ 400dp、面板 760dp 处左栏 188↔208。

## 4. 浮层视觉、壁纸连续性与 insets

**RootScreen（`RootScreen.kt`）**

- 平板浮层模式下设置层**不再铺 `pageBackground` 全屏不透明底**（仅 `COMPACT` 保留），
  层本身透明，只有面板内部使用主题表面（`settingsBackground`、左栏 `colors.card`）。
- 聊天层**不做视差位移**（`chatParallaxShift = 0`），聊天页与宽屏常驻侧栏留在原位；
  整屏 scrim 位于聊天层之上、设置层之下，统一压暗**整个聊天层（含侧栏）**，壁纸在背后
  连续可见，不另铺侧栏底色、不截断、不替换。
- scrim 透明度纯函数 `settingsFloatingScrimAlpha(dark)`：浅色 `0.42`、深色 `0.55`
  （手机/收藏页仍为 `0.34`）；由 `overlayProgress` 驱动淡入淡出。
- 浮层出现/退出只做整层淡入淡出（`alpha = overlayProgress`），不再从屏幕外平移整层；
  手机全屏设置与收藏页仍走原“右侧滑入”过渡，Reveal/Chat/底部渐隐未改。
- `LocalSettingsOverlayActive` 由 RootScreen 用 `route` 是否属于设置路由提供（`settingsOpen`），
  而不是等关闭动画结束的 `overlayShowing`：关闭一开始就为 `false`，快速关闭再开也会被识别为
  一次新打开并重置默认页。

**面板（`SettingsTabletPanel.kt`）**

- 形状：主题 `AppTheme.tokens.shapes.containerShape`（24dp 圆角）；单层投影
  `Modifier.surfaceShadow(shape, AppTheme.tokens.shadow.raised)`（先 shadow 再 clip，
  投影不被面板圆角裁掉；不叠第二层）；1dp `colors.outline` 描边；面板底 `colors.settingsBackground`。
- 左栏：`colors.card` + 1dp `colors.outline` 竖分隔；与内容区同高。
- 顶栏：56dp；左返回（按模式/页面决定是否显示）、居中标题（`titleMedium`，省略号）、
  右关闭（`AppIcons.Close`，`contentDescription = 关闭设置 / Close settings`，48dp 触控热区）。
  浮层顶栏不再叠加 `statusBarsPadding`（面板已经让出安全区）。
- 面板位置：`BoxWithConstraints` 内 `windowInsetsPadding(WindowInsets.safeDrawing)` +
  `imePadding()`，再按 `settingsPanelMetrics` 居中；状态栏/导航栏/挖孔/IME 都不遮挡面板。
- 面板外整屏透明点击区：点 scrim 关闭（`pointerInput`，不额外暴露无障碍按钮）；
  面板自身 `pointerInput` 吃掉空白区点击，避免点击穿透误关闭。
- 浅/深色都走主题 token：浅色面板 `#F5F6F8` + 左栏白 `card`、深色面板 `#151517` + 左栏 `#1A1A1C`；
  选中项 `fieldBackground` + `primary` 文字/图标；未选中 `onSurface`；无硬编码颜色。

**宽屏侧栏 / 平板抽屉的底栏渐隐（`HistoryDrawer.kt`，壁纸连续的另一半）**

- 问题：`HistoryDrawerContent` 原来的底栏渐隐是 `colors.card` 的实色 `verticalGradient`
  （`Transparent → card@0.94`）。以前抽屉/侧栏是不透明表面，看不出来；壁纸延伸进侧栏后，
  底部就多出一条白色渐变带（用户截图：“怎么渐变都出来了”）。
- 方案（与 `ChatScreen` 有壁纸时底部渐隐同一套做法，**不再铺任何表面色渐变**）：
  `HistoryDrawerContent` 新增 `maskFooterContent: Boolean = false`；为 true 时
  - 不再画 `edge` 的 card 渐变；
  - 给 `historyBody()`（滚动列表/空态）包一层 `CompositingStrategy.Offscreen` +
    `BlendMode.DstIn` 的底部 alpha 蒙版：渐隐区仍为 `footerClearance + 28dp`，
    stops `0→1 / .35→.72 / .68→.32 / 1→0`，**只让行本身淡出**，露出背后的壁纸/玻璃；
  - 固定搜索框、底栏按钮（含投影）都在蒙版之外，不被淡出；
  - 手机窄抽屉默认 `false`，`edge` 渐变与布局完全保持原样。
- 触发条件（`RootScreen` 的 `drawer` lambda）：
  `maskFooterContent = docked || configuration.screenWidthDp >= 600`
  —— 宽屏常驻侧栏与平板竖屏抽屉；手机 <600dp 不变。
- `RootScreen` 的 reveal 补片（28dp overhang）同样只在 `<600dp` 铺 card 渐变；平板交给
  内容蒙版，避免补片在壁纸上留一条白带。`RootScreenParts1` 的宽屏侧栏壁纸 tint
  （`WideSidebarWallpaperTint = 0.12`，只在有壁纸时）不动。

## 5. 导航、默认页与返回语义

### 5.1 打开 / 重置（`settingsOpenTargetOnFrame`）

`SettingsScreen` 从 `LocalSettingsOverlayActive` 读 `overlayActive`，用 `rememberSaveable`
记录 `overlayWasActive`；`feedback.deepLinkKey` 已由既有 `SettingsFeedbackStateController`
saveable 保存。每次 `(overlayActive, deepLinkKey, layoutMode)` 变化时：

| 情形 | 结果 |
|---|---|
| 浮层 + 打开帧（`!lastActive && active`）+ 普通入口 | 单栏 → `ROOT`；双栏 → `USAGE` |
| 浮层 + 打开帧 + 深链 | 深链页（`IMAGE_API` / `API_PROFILES`） |
| 浮层 + 本次打开内重组 / Activity 重建（`lastActive=true`，key 未变） | 不导航，保留当前页 |
| 浮层 + 关闭帧（`active=false`，key 未变） | 不导航；仅把 `overlayWasActive` 置 false |
| 手机 `COMPACT` + 普通重开 | 不导航（保留上次页，原行为） |
| 任意模式 + 深链 key 变化且 `active` | 跳到深链页 |
| 手机 `COMPACT` + 深链 key 变化（即使已隐藏） | 立即重置隐藏页（原行为：退出深链后下次打开从 ROOT/新深链开始） |
| 浮层 + 深链 key 变化但已隐藏（关闭淡出中） | 只同步 key，不切页（避免淡出时闪别的页）；下次打开按默认/深链重置 |

`overlayActive` 用 `route` 判定（设置路由即 true），关闭动画开始即为 false，因此“快速关闭
再开”也会重置；Activity 重建时 `overlayWasActive`、`feedback.deepLinkKey` 与
`SettingsNavController` 一起从 saved state 恢复，首帧不会重置。

默认页纯函数：

```kotlin
settingsOpenPage(mode, startAtImageApi, startAtApiProfiles) =
  image -> IMAGE_API; api -> API_PROFILES; FLOATING_TWO -> USAGE; else -> ROOT
```

### 5.2 浮层内的导航

- **单栏（`FLOATING_SINGLE`）**：首屏 `ROOT`（`RootPage` 4 组 9 行 + 语言行内菜单）。
  点入口 `nav.open(page)` 在同一栏内显示；子页继续逐级进入。顶栏左侧：`ROOT` 不显示返回；
  其余页显示返回（一级入口回 `ROOT`，子页回父页，深链页关闭浮层）。关闭按钮始终在右上。
- **双栏（`FLOATING_TWO`）**：左栏常驻，分组与顺序与根页一致：
  连接与数据[数据、API 配置、账户余额/用量统计]、对话[对话体验、语音与朗读、预设]、
  外观与显示[外观、语言（行内菜单）]、关于[关于]。单入口的「关于」组不再重复显示分组标签
  「关于」，改用细分隔线把它与外观组隔开（前 3 组标签复用根页 `settings_group_*`）；
  入口行名仍是根页短标签（关于 / About）。点选调 `nav.open(page)`；当前页高亮其
  所属一级入口（`settingsRootAncestor`：如 `TRASH` → `DATA`、`API_PROFILE` → `API_PROFILES`、
  `CHAT` 子页 → `CHAT`、`VOICE_API` → `VOICE`、`LICENSES/DIAGNOSTICS` → `ABOUT`）。
  右栏复用 `SettingsPageHost`（`AnimatedContent`、`rememberSaveableStateHolder`、所有页面/子页）。
  右栏顶栏：子页显示返回（只回父页）；一级入口不显示返回（左栏即导航）；关闭按钮常显；
  深链页保留返回（关闭浮层）与关闭按钮。
- 语言：左栏/根页共用 `SettingsLanguageMenu` + `settingsLanguageLabel`
  （`SettingsTabletPanel.kt`），选项仍是跟随系统 / 中文 / English，回调仍是
  `scope.launch { store.setLanguage(option.name) }`；行为与根页行内菜单完全一致。
- `USAGE` 的入口名与浮层标题随端点语义：官方 `settings_balance`（账户余额 / Account balance），
  非官方 `settings_usage_only`（用量统计 / Usage stats）；手机 `COMPACT` 顶栏保持原
  「用量与余额 / 用量统计」映射，不改手机表现。

### 5.3 返回 / 关闭（`settingsBackPlan`）

共同规则：深链直接打开的 `IMAGE_API` / `API_PROFILES` 返回关闭浮层（保留现有
`previousPage` 深链早退）；`ROOT` 返回关闭浮层。

| 当前页 | COMPACT（原逻辑） | FLOATING_SINGLE | FLOATING_TWO |
|---|---|---|---|
| `ROOT` | 关闭 | 关闭 | 关闭 |
| 一级入口（USAGE/DATA/API_PROFILES/CHAT/VOICE/PRESETS/APPEARANCE/ABOUT） | `parent` = `ROOT` | 回 `ROOT` 目录 | 关闭浮层 |
| `TRASH` / `SYNC` | `DATA` | `DATA` | `DATA` |
| `API_PROFILE` / `SEARCH_API` / `FILES_API` / `IMAGE_API`（非深链） | `API_PROFILES` | `API_PROFILES` | `API_PROFILES` |
| `IMAGE_API`（`startAtImageApi` 深链） | 关闭 | 关闭 | 关闭 |
| `API_PROFILES`（`startAtApiProfiles` 深链） | 关闭 | 关闭 | 关闭 |
| `MEMORY` | `ROOT`（枚举 parent，手机历史行为） | **`CHAT`** | **`CHAT`** |
| `AUTO_COMPACT` / `COT_STYLE` / `THINKING` / `SEARCH_SETTINGS` / `LOADING_WORDS` | `CHAT` | `CHAT` | `CHAT` |
| `VOICE_API` | `VOICE` | `VOICE` | `VOICE` |
| `LICENSES` / `DIAGNOSTICS` | `ABOUT` | `ABOUT` | `ABOUT` |

- `SettingsPage` 枚举与 `parent` 表**未改**（`SettingsNavControllerTest` 的锁定表保持）。
  `MEMORY` 是唯一视觉父级差异：浮层里它从「对话体验」进入，所以返回 `CHAT`、左栏高亮 `CHAT`。
- 系统返回：`BackHandler(enabled = floatingLayout || page != ROOT)` → `requestBack()`；
  浮层所有页面（含 ROOT）由此处理；手机 ROOT 仍交给 `RootScreen` 路由返回。
  导入/导出/读取备份进行中由后注册的 `BackHandler` 吞掉返回（原逻辑）。
- 关闭按钮（右上 X）与点 scrim：`requestClose()` → 直接关闭浮层（手机顶栏返回不受影响）。
  服务页（搜索/文件/生图 API）在关闭或左栏跳转前先走原 `serviceBack` 保存：
  保存成功 → 关闭（或跳到左栏目标）；校验失败 → 留在表单显示错误；显式返回/系统返回
  则清掉“保存后关闭/跳栏”意图，按 `previousPage()` 落点。
- 关闭按钮在导入/导出/读取备份/服务页保存进行中不响应（与原顶栏返回的保护一致）。

## 6. 复用边界（没有第二套设置逻辑）

- `SettingsPageHost`（`SettingsScreenPageBody.kt`）是唯一页面接线：新增可选参数
  `contentMaxWidth: Dp = 640.dp`，并把内容列居中；手机仍传 640dp（Column 本身已水平居中，
  布局等价）。所有既有页面、`onOpen*`、`onSaved`、对话框回调原样使用。
- `SettingsScreenParts1.kt`：持有原状态（`nav`、`apiState`、`feedback`、`backupState`、`speech`、
  对话框、导出/导入 launcher、主题编辑/图标重启 overlay）；新增浮层分支与打开/返回/关闭
  几个函数，把 30+ 个参数通过同一个 `pageHost` lambda 传给全屏或浮层内容。
- `RootScreen.kt`：只增 `settingsMode/tabletSettings`、`settingsOpen`、浮层模式下的
  透明层/无位移/淡入/整层 scrim 与 `LocalSettingsOverlayActive`；手机设置、收藏、Reveal、
  Chat、底部渐隐代码未改。
- `SettingsScreenParts2.kt`：`RootPage` 的语言行改用共享 `settingsLanguageLabel` /
  `SettingsLanguageMenu`（行为不变，供左栏复用）。
- `SettingsScreen.kt` 的 `startAt*` 公共入口签名未改；`RootScreen` 的 `ChatRootContent`
  函数签名未改（`LocalSettingsOverlayActive` 是 CompositionLocal）。

## 7. 测试

### 7.1 JVM（新增）

- `app/src/test/java/com/simplechat/app/ui/settings/SettingsLayoutTest.kt`：
  - 600/840/480 边界、竖屏平板 800×1280、横屏平板 1100×800、折叠/分屏/横屏手机；
  - IME 场景（`smallestWidthDp` 防降级）、极矮窗口回退；
  - 800×1280 / 1100×800 / 1440×1200 / 600×900 / 840×480 / 300×300 的精确边距与面板尺寸；
  - 左栏 188↔208 切换（面板 760dp，1055/1056 边界）、内容上限 640/560、1100dp 面板占比 70–74%；
  - 网格不变量（600–1600 宽 × 480–1600 高两模式循环）；
  - scrim 0.42/0.55 与可读范围。
- `app/src/test/java/com/simplechat/app/ui/settings/SettingsTabletNavigationTest.kt`：
  - 各模式普通默认页（COMPACT/SINGLE → ROOT，TWO → USAGE）与深链优先（含两 flag 同时为 true）；
  - 每次浮层打开重置、手机普通重开保留、本次打开内保留、Activity 重建不重置、预热不导航；
  - 深链 key 在 active / 隐藏两种时机下的行为（手机隐藏立即重置，浮层等下次打开）；
  - `settingsBackPlan`：COMPACT 全枚举 parent 表、单栏一级回目录、双栏一级关闭、子页回父页、
    MEMORY、深链页关闭、全部枚举 × 深浅链 × 模式组合无空落点；
  - `settingsRootAncestor` 全枚举覆盖与各子页归属、左栏 8 入口顺序 + 语言行 = 9、
    前 3 组标签复用根页 + 「关于」组无标签（仅分隔线）、`settingsPanelNav` 单/双栏、
    `settingsUsageLabelRes` 端点语义。

### 7.2 设备 / 模拟器验收（lead 执行，已通过）

lead 在模拟器统一验收，结论：**平板悬浮设置通过**（单栏 ROOT / 双栏默认 USAGE / 收窄后的 792dp 面板与 560dp 内容列；浅色与深色）。相关截图（均在 `artifacts/`）：

- `tablet-settings-single.png` — 800×1280 竖屏平板：居中圆角浮层、首屏 **ROOT 一级目录**（全部入口 + 语言行）、顶栏关闭按钮、壁纸在背后压暗但连续可见。
- `tablet-settings-wide-narrow.png` — 1100×800 横屏平板（收窄后）：**默认 USAGE / Account balance**，左栏 208dp（9 入口，选中高亮，语言行内菜单，「关于」用分隔线）、面板 792dp、右栏内容列 560dp（卡片约 496dp）；背景聊天 + 宽屏侧栏被整层压暗、壁纸连续。
- `tablet-dark-settings.png` — 深色主题下的同一双栏收窄布局（面板 `#151517` / 左栏 `#1A1A1C` / 选中项 `primary`，无硬编码色）。
- `tablet-settings-wide.png`、`tablet-settings-appearance.png` — 收窄前初版与切到「外观」页的记录（保留作对比；最终比例以 `-narrow` 为准）。
- `tablet-wide-wall2.png`（宽屏壁纸延伸至侧栏）、`tablet-after-save.png`（保存壁纸后设置浮层压在壁纸上，背景仍见原页面）、`tablet-portrait-drawer2.png`（平板竖屏抽屉壁纸）——壁纸连续性/侧栏底色验收。
- `tablet-outline.png` — reveal-ui 的平板右侧大纲覆盖层（相关联动项，非本任务文件）。

原验收清单（均已完成）：

1. 安装最新 debug APK；记录原始 `wm size` / `wm density`。
2. 单栏：`adb shell wm size 1600x2560` + `adb shell wm density 320`（800×1280dp），
   浅色/深色各截：打开设置（ROOT 一级目录单栏浮层）、进入「用量统计/账户余额」、进入子页并返回、
   关闭。
3. 双栏：`adb shell wm size 2200x1600` + `adb shell wm density 320`（1100×800dp），
   浅色/深色各截：默认 USAGE、左栏切到外观/对话/数据、数据 → 回收站、子页返回、关闭、
   深链（图片 API / API 配置）进入与返回；带壁纸时确认背景壁纸连续（含左侧常驻侧栏）。
4. 手机回归：`adb shell wm size reset` + `adb shell wm density reset`（恢复 1080×2160 @480），
   跑既有窄屏设置回归并确认默认 ROOT、返回/重开行为不变。
5. 无论成功失败最后都 `wm size reset` / `wm density reset`。

### 7.3 结果

- `:android-app:compileDebugKotlin`：**BUILD SUCCESSFUL**（lead 整合编译通过；修复最短边规则后本人定向测试前的增量编译再次通过）。
- `:android-app:compileDebugAndroidTestKotlin`：**BUILD SUCCESSFUL**（lead 整合编译通过；androidTest 未引用新增内部函数，最终改动不影响其编译）。
- `:android-app:testDebugUnitTest --tests "com.simplechat.app.ui.settings.SettingsLayoutTest" --tests "com.simplechat.app.ui.settings.SettingsTabletNavigationTest"`：**BUILD SUCCESSFUL**，`SettingsLayoutTest` **15/15**、`SettingsTabletNavigationTest` **24/24** 全部通过（共 39 项，0 failures / 0 errors）。lead 全量 JVM 中此前唯一失败 `smallestWidthGuardsAgainstImeHeightShrink` 已按 `min(width, max(height, smallestWidthDp))` 规则修复并通过。
- 修复最短边规则 + 「关于」分组去重后重跑上述两项定向测试：**BUILD SUCCESSFUL**（仍是 15 + 24 全部通过；同轮 `compileDebugKotlin` 成功）。
- 按用户“面板/右栏太宽”反馈收窄几何（14% 边距 / 双栏上限 840dp / 内容上限 560dp）后重跑定向测试：**BUILD SUCCESSFUL**（15 + 24 全部通过，`compileDebugKotlin` 成功；需 lead 重新装包复核新比例截图）。
- 侧栏底栏渐隐改为内容 alpha 蒙版（`HistoryDrawer.kt` + `RootScreen.kt`）后重跑定向测试：**BUILD SUCCESSFUL**（15 + 24 全部通过，`compileDebugKotlin` 成功；壁纸+侧栏截图待 lead 复核）。
- 既有 settings 单测（`SettingsNavControllerTest` 等 15 类）：lead 全量 JVM 中除上述一项外全部通过；本轮未改 `SettingsNav*`/页面正文/对话框逻辑。
- 手机回归：**22 套设备回归通过**（lead 执行；`artifacts/final2-*.log` 含 `historyShell=narrow-simple-settings`、`services`、`navigation`、`appearanceMatrix`、`shellPerf` 等，日志均为 `ALL DEVICE REGRESSIONS PASSED`，无 FAIL/Exception）。窄屏走 `COMPACT` 原路径。
- 模拟器截图：**已验收通过**（见 §7.2；平板悬浮设置、收窄比例、单栏 ROOT、双栏 USAGE、浅/深色、壁纸连续性）。侧栏壁纸延伸与底栏内容 alpha 蒙版的配合由 lead 在 `RootScreen`/侧栏侧同轮补丁完成，最终以当前代码树为准。
- 收尾状态：task-25 完成；lead 说明后续如截图发现小问题会再唤醒处理。

## 8. 风险与已知边界

- **单栏默认页**：按 lead 最终确认的规格，单栏（600–839dp）首屏是 `ROOT` 目录，不是 USAGE；
  「默认选中用量统计/账户余额」在双栏（≥840dp）浮层与深链页生效，另有 `USAGE` 的端点语义标题
  （账户余额 / 用量统计）。若后续希望 800dp 竖屏平板一打开直接看余额/用量，只改
  `settingsOpenPage` 一行 + 对应测试/文档。
- **手机普通重开保留上次页**：这是既有行为（非本轮新增），为了不回归手机没有改；
  浮层模式每次打开重置。两种语义并存已在纯函数/测试里锁定。
- **旋转/展开时的当前页**：平板浮层打开时从双栏切到单栏（或反之）不会重置当前页，
  只换外壳：例如双栏在 `USAGE` 时旋转到单栏，会停在 `USAGE`（单栏里可返回 ROOT 目录）；
  手机切到浮层时若当前是 `ROOT`，双栏右栏会显示 `ROOT` 首页（左栏仍在）。
- **`MEMORY` 的视觉父级**：枚举 `parent=ROOT` 保留（锁定测试），浮层里按 CHAT 子页返回；
  手机仍是原 `ROOT`。若将来统一手机行为需另开任务并更新 `SettingsNavControllerTest`。
- **IME 与矮分屏的短边判定**：`settingsLayoutMode` 用 `min(width, max(height, smallestWidthDp))`
  区分「IME 临时压缩高度」与「窗口本身很矮」。这依赖 Android 在分屏/多窗口下把
  `smallestScreenWidthDp` 更新为窗口短边（现代版本如此）；若个别旧系统不更新，
  很矮的宽分屏会保持双栏/单栏浮层，但面板高度按 `imePadding`/实际约束收缩到可用区域并可滚动，
  不会越出屏幕——只是不会回退全屏。
- **服务页保存后跳转**：左栏跳转/关闭按钮遇服务页时先保存；保存校验失败会留在表单，
  原“保存后跳转/关闭”意图保留到下一次操作；显式返回会清除它。该路径依赖现有
  `serviceBack`/`onSaved`，未改 `ServiceApiDialog` 的校验逻辑。
- **语言切换重建**：依赖 `SettingsNavController`、`overlayWasActive`、`feedback.deepLinkKey`
  三者均 rememberSaveable；`pendingSidebarTarget`/`closeAfterSave` 是一次性交互状态，
  Activity 重建会清空（重建发生在保存中的概率极低）；`serviceBack` 重建后由服务页
  `DisposableEffect` 重新注册。
- **状态栏图标对比度**：浮层模式下系统栏背后是压暗后的聊天/壁纸（与聊天页一致，
  `ApplySystemBarAppearance` 未改）；面板本身已让出安全区，不会被系统栏遮挡。
- **底栏渐隐蒙版**：平板/宽屏下 `historyBody()` 多了一层 Offscreen 合成层，只在滚动内容
  这一层；行在底栏附近由不透明渐隐到透明，不再出现白带。`footerClearance` 变化（底栏
  测量/系统导航栏 inset/多选态）会触发重组重算蒙版高度。手机窄抽屉不启用（原渐变）。
  已由 lead 验收（侧栏壁纸 + 底栏蒙版 + 设置浮层同屏）；顶栏等其余收尾补丁以 lead 的
  `RootScreen` 侧改动为准。
- **深链在单栏里的“返回”**：保留现有深链语义——从图片 API / API 配置深链进入后按返回
  直接关闭浮层回到聊天页（不是回 ROOT 目录）；如需在浮层里逛别的设置，双栏用左栏，
  单栏可关闭后从普通入口打开（回 ROOT 目录）。
- **`ROOT` 在双栏右栏**：仅作为旋转/切换模式后的兼容显示（`RootPage` 仍可渲染，点行人仍可进入）；
  正常打开不会落到这个状态。单栏里 `ROOT` 是一级目录页面。
- **androidTest 未新增**：现有设备回归均在 360dp 窄屏跑（走 COMPACT），本轮新增的浮层行为
  由 JVM 纯函数测试 + lead 模拟器验收覆盖；是否加 tablet 专用设备测试见后续。

## 9. 改动文件

- `app/src/main/java/com/simplechat/app/ui/settings/SettingsLayout.kt`（新增）
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsTabletNavigation.kt`（新增）
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsTabletPanel.kt`（新增）
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts1.kt`
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenPageBody.kt`
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts2.kt`
- `app/src/main/java/com/simplechat/app/ui/RootScreen.kt`
- `app/src/main/java/com/simplechat/app/ui/history/HistoryDrawer.kt`（`maskFooterContent` 底栏内容蒙版；手机默认不变）
- `app/src/main/res/values/strings_tablet_settings.xml`（新增，`settings_close`）
- `app/src/main/res/values-en/strings_tablet_settings.xml`（新增，`settings_close`）
- `app/src/test/java/com/simplechat/app/ui/settings/SettingsLayoutTest.kt`（新增）
- `app/src/test/java/com/simplechat/app/ui/settings/SettingsTabletNavigationTest.kt`（新增）
- `docs/TABLET-SETTINGS.md`（本文）
- `docs/SETTINGS-IA.md`（新增 §10 平板/宽屏小节）
- 未改：`SettingsPage` 枚举与 `parent` 表、`SettingsNavController`/`SettingsNavStateMachine`、
  `SettingsScreenDialogs`、`ChatScreen`/`RevealScaffold`/底部渐隐、`ServiceApiDialog` 保存逻辑、
  `strings.xml` / `values-en/strings.xml`（新文案只进独立 `strings_tablet_settings.xml`）。
