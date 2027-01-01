# 08 设置：外壳、首页、外观、对话、语音与预设（模块 06，截图前缀 `06-`）

> 源码：`ui/settings/SettingsScreen.kt`、`SettingsScreenParts1–16.kt`、`SettingsScreenPageBody.kt`、`SettingsTabletPanel.kt`、`SettingsTabletNavigation.kt`、`SettingsLayout.kt`、`SettingsNav*.kt`、`SettingsOverlays*.kt`、`SettingsScreenDialogs.kt`、`ui/RootScreen.kt`。
> 结构/层级见 `docs/SETTINGS-IA.md` 与 `docs/TABLET-SETTINGS.md`；本文件补充逐界面细节与 iOS 注意点。API 见 09；数据/回收站/用量/诊断见 10；关于/许可/更新见 11；主题编辑器见 12。

## 0. 设置外壳（手机 vs 平板浮层）

### 0.1 手机/窄屏（COMPACT：宽 <600dp 或最短边 <480dp）

- **入口**：抽屉底栏 ⚙；或聊天输入面板“配置 API/配置生图 API”深链。`Route.SETTINGS`（斜杠）覆盖聊天层：整页 `settingsBackground`，从右侧滑入（300ms），聊天页同时左移 10% 屏宽视差；关闭反向。`[C]`
- **打开行为**：手机重开设置**保留上次页面**；只有深链 key 变化时跳到对应页；语言切换导致 Activity 重建时保留页面；Android 返回键：ROOT 页关闭设置回聊天，其它页 `nav.back()` 回父页；导入/导出进行中吞掉返回。`[C]`
- **顶栏**：`SettingsTopBar`：`statusBarsPadding` + 高 56dp；左侧 `PageHeaderAction`（48 热区/32 圆面/20 图标，左距 10dp；返回）；标题居中（`titleMedium`、`onSurface`、单行省略，左右各 64dp 保护）；无右侧按钮。`[C]`
- **内容**：`SettingsPageHost` 的 `AnimatedContent`：子页从右进/返回原路退（300ms）；每页独立滚动状态（`SaveableStateProvider` 保存）；内容列上限 640dp 居中，左右 16dp；页面背景 `settingsBackground`。`[C]`
- **分组**：小节标签 `SettingsSectionLabel`（左 4dp、上 24dp、下 8dp；`labelMedium`、`onSurfaceVariant`）；卡片 `SettingsCard`（`card` 底、`MenuShape` 18dp、无上下内边距；iOS 用 RoundedRectangle 18 + `.background(card)`）。`[C]`
- **行**：见 01 §4.2。一级带图标；二级页内行不带图标（除少数页面例外）。`[C]`
- **返回/关闭**：`BackHandler` 规则见上；服务页（搜索/文件/生图 API）离开时自动保存（失败留在页内显示错误）；导入/导出进行中顶栏返回与关闭按钮无效。`[C]`

### 0.2 平板/宽屏（FLOATING_SINGLE / FLOATING_TWO）

- 条件与几何（`SettingsLayout.kt`）：宽 ≥600 且最短边 ≥480；600–839 → 单栏；≥840 → 双栏。面板宽 = min(可用宽 − 2×max(24, 14%宽), 640/840)；高 = min(可用高 − 2×max(24, 8%高), 880)；左栏 208dp（面板宽 ≥760）否则 188dp；右栏内容上限单栏 640/双栏 560dp。`[C]`
- 呈现：整屏 scrim 压暗聊天层（浅色 42% 黑 / 深色 55% 黑）；面板居中，`containerShape` 24dp、`settingsBackground` 底、1dp 描边、`shadow.raised`、`testTag=settings-floating-panel`；背景壁纸连续可见；聊天页**不位移**；设置层只淡入淡出（300ms）+ 压暗。`[C]`
- 顶栏（面板内）：`SettingsPanelTopBar`：高 48dp；左返回（`PageHeaderAction`，仅当 `SettingsPanelNav.BACK`；单栏：目录 ROOT 不显示、其余页都显示；双栏：一级入口不显示、子页显示回父页、深链页保留返回以关闭浮层）；标题居中 `titleMedium`；右关闭 `IconCircleButton(Close, settings_close)`（每页常显）。点面板外 scrim 关闭；面板内空白吞点击。`[C]`
- 左栏（双栏）：`card` 底、右缘 1px `outline`；顶部 48dp 高“设置”标题（`titleMedium`、左 20dp）；可滚动；分组标签同根页（新增/无“关于”标签：单入口“关于”组用细分隔线 + 间距代替标签）；条目：图标 18dp + 标签 `titleSmall`，高 46dp、圆角 14dp、左右 10dp；选中 `fieldBackground` 底 + 主题色图标/文字；测试 tag `settings-nav-<wire>`；在“外观”下紧跟语言行（Globe + 语言 + 右侧当前值 `labelSmall`/`placeholder`；`settings-nav-language`；点开语言菜单）。覆盖入口：连接与数据（数据、API 配置、账户余额/用量统计）、对话（对话体验、语音与朗读、预设）、外观与显示（外观、语言）、关于。`[C]`
- 导航：每次打开浮层重置：单栏 → ROOT；双栏 → USAGE；深链（`startAtImageApi`→IMAGE_API、`startAtApiProfiles`→API_PROFILES）优先；本次打开内切页保留；关闭/重新打开重置；单栏返回：一级页→ROOT，ROOT/关闭/scrim→关闭；双栏返回：子页→父页，一级页/关闭/scrim→关闭（`MEMORY` 的 parent 即 `CHAT`，手机/单栏/双栏统一按 CHAT 子页处理）。左栏高亮 = 当前页所属一级入口（`TRASH→DATA`、`API_PROFILE→API_PROFILES`、CHAT 子页→CHAT、`VOICE_API→VOICE`、`LICENSES/DIAGNOSTICS→ABOUT`；USAGE 独立）。宽 600–719 平板竖屏等非宽屏聊天布局下，打开设置仍是浮层，背景是聊天+抽屉层。`[C]`
- 手机/单栏/双栏共用同一 `SettingsPageHost`，无第二套页面逻辑。`[C]`
- 软键盘：面板随可用区域收缩/上移（`imePadding`）；手机全屏同理。`[C]`

**iOS 注意**：iPhone 用 `NavigationStack` 或自绘全屏层；设置要“滑入 + 聊天视差”可用自定义 `ZStack` + `offset`；若用 `NavigationStack` 推入会失去聊天视差，需产品接受（或自绘）。iPad 用居中浮层（`overlay` + scrim + 自定义居中面板），不要用系统 `Form` 的 `NavigationSplitView` 默认样式；双栏左栏是可高亮的一级入口列表（不是所有子页）；顶栏返回/关闭语义（单/双栏、深链、一级/子页）要严格实现，否则 iPad 上“返回”会错。`[V]` 面板几何在 600/840/1024/1280dp 与横竖屏的实际表现、scrim 与壁纸叠加；`[?]` 浮层顶栏在超矮窗口的高度/滚动。

---

## S06-01 设置首页（ROOT）

**截图**：`06-01-settings-root.png`（主：手机、官方端点、余额已加载、有预设/多配置）；变体：`06-01-settings-root-no-key.png`（P1：账户余额行显示 `未配置 API Key`）、`06-01-settings-root-balance-failed.png`（P2：`查询失败`）、`06-01-settings-root-nonofficial.png`（P1：非官方端点 → 行变 `用量统计`、无余额值；标题/版本同）、`06-01-settings-root-dark.png`（P1 深色）、`06-01-settings-root-en.png`（P1 英文）。
**入口**：抽屉底栏 ⚙；深链返回等。`[C]`
**布局**：4 组 9 行（SETTINGS-IA）：
1) 分组 `连接与数据`：
   - `数据`（Database 图标），右侧值 `导入 · 导出 · 回收站`（`settings_data_summary_trash`）→ DATA。
   - `API 配置`（Server 图标），右侧值 = 当前配置名（`apiProfiles.firstOrNull{id==active}?.name`；可能为 null 不显示）→ API_PROFILES。
   - `账户余额`（官方端点：Wallet 图标；值随状态：`查询中…` / `¥12.34`（符号：CNY/RMB→¥、USD→$、EUR→€、JPY→JP¥） / `未配置 API Key` / `查询失败`；右侧 `ChevronRight`）→ USAGE。**非官方端点**：改为普通行 `用量统计`（FileText 图标，值 null）→ USAGE。`[C]`
2) 分组 `对话`：`对话体验`（Sliders，值 null → CHAT）；`语音与朗读`（Volume；值 `已开启 · <音色名或 系统默认>` 或 `已关闭` → VOICE）；`预设`（Prompt；值 `N 条` 或 `空` → PRESETS）。`[C]`
3) 分组 `外观与显示`：`外观`（Contrast；值 `跟随系统/浅色/深色 · <主题色名>` → APPEARANCE）；`语言`（Globe；值 `跟随系统/简体中文/English`；行内菜单，不导航）。`[C]`
4) 分组 `关于`：`关于 SimpleChat`（Info；值 `v<versionName>` → ABOUT）。`[C]`
**状态/行为**：进入即异步查余额（官方端点 + 有 Key）：LaunchedEffect(baseUrl, apiKey)；失败不弹窗，行内 `查询失败`；Loading 显示 `查询中…`；点余额行进 USAGE（在用量页可刷新/充值）。语言菜单：`跟随系统` / `简体中文` / `English`，当前项带勾；选择后写设置并**整页重建**（应用内语言切换），菜单关闭；语言切换会重建 Activity，设置页停留页/滚动保持。`[C]`
**iOS 注意**：余额查询只在官方端点 + 有 Key 时发起，不要阻塞页面渲染；金额符号映射保留；语言切换 iOS 建议用本地化 Bundle 或重启根视图；若即时切语言会丢失导航状态，需保存当前设置页（Android 保留）。分组顺序/行顺序不可改（数据 → API → 余额/用量）；不要在根页加开关或“清空历史”。`[V]` 行布局、余额值、语言菜单、长英文/长配置名截断。
**确认状态**：`[C]`；`[V]`。

---

## S06-02 语言菜单

**截图**：`06-02-settings-language-menu.png`（P1：根页点“语言”弹出 `跟随系统 / 简体中文 / English`，当前带勾）；变体：`06-02-settings-language-menu-en.png`（P2）。
**入口**：根页“语言”行；平板双栏左栏语言行（`settings-nav-language`）。`[C]`
**布局/行为**：`SettingsLanguageMenu` → 弹出菜单（点击型，右对齐锚点）；三项单选，选中右侧主题色勾；点选后关菜单并 `onLanguageChange`；点外部取消。`[C]`
**iOS 注意**：菜单宽 208pt、行高 46pt；语言切换的整页重建在 iOS 上建议保存并恢复当前设置页/滚动位置（至少设置页不要跳回聊天）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S06-03 平板设置：单栏浮层（600–839dp）

**截图**：`06-03-settings-tablet-single-root.png`（P1：600–839dp 居中面板，首屏 ROOT 目录；顶栏无返回/有“关闭”）；变体：`06-03-settings-tablet-single-subpage.png`（P1：进入外观等一级页后顶栏出现返回+关闭，面板仍居中）、`06-03-settings-tablet-single-child.png`（P2：进入二级页，返回回一级、关闭直接关）。
**入口**：宽 600–839、最短边 ≥480 时从聊天打开设置。`[C]`
**布局/行为**：居中面板（宽/高几何见 §0.2）；面板内首屏 `ROOT`（同 S06-01 内容，但不显示“设置”页顶栏？——浮层顶栏标题为本页标题：ROOT 时显示“设置”；无返回；右侧关闭）。进入一级页（如外观）：顶栏标题“外观”，左侧返回（→ROOT），右侧关闭；进入二级页：返回→父页；关闭始终关浮层。点面板外 scrim 关闭；返回手势：一级页→ROOT、ROOT→关闭（`settingsBackPlan`）。`[C]`
**iOS 注意**：iPad 竖屏（如 768×1024）落在单栏；不要在此宽度直接用双栏。面板最大 640×880，margin 14%/8%（≥24）；圆角 24。`[V]` 600/768/834 宽度下的面板比例、键盘。
**确认状态**：`[C]`；`[V]`。

---

## S06-04 平板设置：双栏浮层（≥840dp）

**截图**：`06-04-settings-tablet-two-usage.png`（主：双栏；左栏含分组/图标/语言行；右栏默认 `用量统计`/`账户余额` 内容；右栏顶部仅“关闭”）；变体：`06-04-settings-tablet-two-appearance.png`（P1：左栏选中“外观”，右栏显示外观，顶栏标题“外观”、无返回）、`06-04-settings-tablet-two-subpage.png`（P1：API 配置→某配置编辑：左栏高亮 API 配置，顶栏有返回→API 配置、关闭）、`06-04-settings-tablet-two-deeplink.png`（P2：深链进 IMAGE_API/API_PROFILES，顶栏有返回以关闭浮层）、`06-04-settings-tablet-two-dark.png`（P1）。
**入口**：宽 ≥840、最短边 ≥480 时打开设置（默认页 USAGE，标题为 `账户余额` 官方 / `用量统计` 非官方）。`[C]`
**布局/行为**：左栏 188/208dp + 1px 分隔线 + 右栏（内容列上限 560dp 居中）；左栏列表见 §0.2；点左栏任一入口 → 右栏切到该一级页、高亮；有子页的入口（如 API 配置）进入编辑页时左栏仍高亮父级；顶栏标题 = 当前页名（编辑配置页时为配置名）；用户名/底部无额外内容；语言行内菜单；点 scrim/关闭 → 关浮层；点左栏另一个入口时若当前是服务编辑页（搜索/文件/生图 API）会**先保存再跳转**（保存中禁用，失败留在原页/不跳）；返回：子页→父页；一级页/ROOT→关浮层。`[C]`
**iOS 注意**：双栏右栏内容列 560pt 上限 + 左栏 188/208pt 的 840/760 阈值；浮层外宽高上限（840×880）；左栏“外观”下插语言行（不是独立分组标签）；左栏“关于”组前用分隔线而非标签；“关闭”按钮在双栏每一页都显示（子页同时有返回 + 关闭）。iOS 若用 `NavigationSplitView` 要注意其侧栏宽度/选中样式与顶栏不同，建议自绘双栏。`[V]` 全部；`[?]` 840dp 临界宽度下的面板与左栏宽度。
**确认状态**：`[C]`；`[V]`。

---

## S06-05 设置打开/关闭动效与手机视差

**截图**：`06-05-settings-phone-mid-slide.png`（P2：手机设置从右侧滑入中帧，聊天页左移）；`06-05-settings-tablet-scrim-mid.png`（P2：平板设置淡入 + scrim 变暗中帧）。
**行为**：手机：设置层 `translationX = 宽度×(1−progress)`（从右滑入），聊天层 `offset = −宽度×0.10×progress`（向左视差），遮罩 34% 黑叠在两页之间；关闭反向 300ms；收藏页同。平板：整层只 `alpha=progress`（设置层本身透明、面板居中），整屏 scrim 按浅色 0.42/深色 0.55 × progress；聊天/侧栏不位移。`[C]`
**iOS 注意**：不要在 iOS 上对全屏根页面做跨页面 `matchedGeometryEffect`；用 `ZStack` + `.offset(x:)`/`.opacity` + `.animation(.easeInOut(duration: 0.3))`。`[V]` 中间帧与跟手（Android 打开是动画不是跟手）。`[C]` 结构 / `[V]` 观感。
**确认状态**：`[C]`；`[V]`。

---

## S06-06 外观页（APPEARANCE）

**截图**：`06-06-appearance.png`（主：手机；主题三选、主题色 7 色块、界面两个下拉、字体与壁纸入口）；变体：`06-06-appearance-dark-selected.png`（P1：深色 + 非蓝主题色选中）、`06-06-appearance-input-style-menu.png`（P1：输入框风格下拉：经典/简洁，当前带勾）、`06-06-appearance-icon-style-menu.png`（P1：图标风格下拉：经典图标/Simple Cat，带图标与勾）、`06-06-appearance-icon-restart.png`（P1：选完图标风格后的 `需要重新打开应用` 确认框，仅“关闭”按钮）、`06-06-appearance-en.png`（P1 英文）、`06-06-appearance-tablet.png`（P1 平板浮层内）。
**入口**：ROOT → 外观；或外观摘要行。顶部标题 `外观`。`[C]`
**布局（自上而下，4 节）**
1) 标签 `主题`；卡片内三行单选（`SettingsChoiceRow`：图标 + 文案 + 选中右侧主题色勾）：`跟随系统`（Monitor）/ `浅色`（Sun）/ `深色`（Moon）；点击即写主题模式（无重启）；行间 `RowDivider`。`[C]`
2) 标签 `主题色`；卡片内一行 7 个色块（左右 16dp、上下 12dp，SpaceBetween）：`AccentSwatch`：外层 48dp 区域（含选中环：2dp `onSurface` 圆形描边）、内层 38dp 实心圆（当前明暗的强调色；选中时白勾 18dp）；点选即写强调色。顺序：蓝、绿、红、粉、紫、棕、灰。`[C]`
3) 标签 `界面`；卡片内两个下拉行（`SettingsDropdownRow`）：`输入框风格`（Edit 图标；值 `经典`/`简洁`；下拉两项，单选带勾）；`图标风格`（当前图标：Simple Cat 或 ClassicMessageSquare；值 `Simple Cat`/`经典图标`；下拉两项带各自图标与勾；选择即保存并弹出“需要重新打开应用”对话框——**重启提示为确认框**：标题 `需要重新打开应用`；说明 `图标风格已保存。如果桌面图标还没刷新，请关闭并重新打开应用。`；仅一个按钮 `关闭`（没有取消），`showCancel=false`；确定/关闭都关窗；不真正杀进程。`[C]`
4) 标签 `字体与壁纸`；卡片一行 `主题、字体与壁纸`（Image 图标，ChevronRight，无值）→ 打开自定义主题编辑器（12 文档，全屏 overlay）。`[C]`
**状态**：主题/主题色切换即时保存；输入框风格即时保存（影响聊天输入栏与面板）；图标风格影响空态/耳机？——图标风格只切换空态图标、加载猫图标、分享图品牌等（`LocalUseSimpleCatIcon`）；桌面启动图标是 Android 别名/启动器刷新，iOS 对应“App 图标切换”需谨慎（iOS 不允许运行时改图标除非用 alternate icons；此设置原意是桌面图标，Android 上以重启提示说明）。`[C]`
**iOS 注意**：iOS 没有“重建桌面图标”的概念但可做 alternate app icons；首版可保留设置并在 iOS 上改“空态/加载/分享图品牌”并保留提示，或按产品决定隐藏“图标风格”。主题色 7 色必须一致；`capsuleSelected` 固定浅蓝并不随主题色变——需在 7 色下确认观感（01 文档 §7）。`[V]` 全部视觉与下拉菜单。
**确认状态**：`[C]`；`[V]`。

---

## S06-07 对话体验页（CHAT）

**截图**：`06-07-chat-experience.png`（主：三节：回复与思考 4 行 / 搜索与记忆 2 行 / 上下文 1 开关）；变体：`06-07-chat-experience-dark.png`（P1）、`06-07-chat-experience-en.png`（P1）。
**入口**：ROOT → 对话体验；标题 `对话体验`。`[C]`
**布局/状态**
1) 标签 `回复与思考`；卡片 4 行（均带图标 + 值/箭头）：
   - `思考过程`（Sparkles；值：`展开` 当 `thinkingDisplay.effectiveAfter()==EXPAND` 否则 `折叠`；→ THINKING）。
   - `思维链风格`（Feather；值 null → COT_STYLE）。
   - `自动压缩`（Collapse；值短摘要 `X% · N`，如 `96.8% · 968k`；→ AUTO_COMPACT）。
   - `加载词`（Edit；值 `默认`（无自定义）或 `自定义 · N 条`；→ LOADING_WORDS）。
2) 标签 `搜索与记忆`；卡片 2 行：`搜索设置`（Search；值 null → SEARCH_SETTINGS）；`跨对话记忆`（Brain；值 `已开启`/`已关闭` → MEMORY）。
3) 标签 `上下文`；卡片 1 行开关：`时间感知`（Clock；AppSwitch；即写）。
**iOS 注意**：本页只做导航与一个开关；不要把“长按说话/朗读”放回来（已在语音页）；值文案与状态映射（思考折叠/展开看的是 `after`，不是总开关）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S06-08 思考过程页（THINKING）

**截图**：`06-08-thinking-off.png`（P1：只有“显示思考过程”关闭）；变体：`06-08-thinking-on.png`（P1：打开后出现“生成中”两行 + “生成结束”两行）、`06-08-thinking-on-partial.png`（P2：选中“显示部分”与“自动折叠”）。
**入口**：对话体验 → 思考过程；标题 `思考过程`。`[C]`
**布局/状态**：卡片一行开关 `显示思考过程`（无图标；AppSwitch；默认关）。关：下方无内容。开：标签 `生成中` + 卡片两行单选：`全部展开`（FULL）/ `显示部分（最后约 4 行）`（PARTIAL）；标签 `生成结束` + 卡片两行：`保持展开`（EXPAND）/ `自动折叠`（COLLAPSE）；当前选中行右侧主题色勾；点选即写。默认（首次打开开关后）：FULL + EXPAND。`[C]`
**iOS 注意**：开关关闭时隐藏子项（保留已存 during/after）；分组顺序与文案；这段控件也被首次引导 FEATURES 页复用（同一 `ThinkingDisplayControls`）——保持同一实现。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S06-09 思维链风格页（COT_STYLE）

**截图**：`06-09-cot-style.png`（P1：一行开关 `禁止英文思考`）。
**入口**：对话体验 → 思维链风格；标题 `思维链风格`。`[C]`
**布局/状态**：单卡片单开关：`禁止英文思考`（Sparkles 图标；AppSwitch；默认关闭；即写）。`[C]`
**iOS 注意**：只有这一项（旧版说明/更多项已移除）；开关触发请求提示词/参数变化，但本页无额外说明。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S06-10 自动压缩阈值页（AUTO_COMPACT）

**截图**：`06-10-auto-compact.png`（P1：标题行“自动压缩阈值” + 右值 `X% · N 时触发`；卡片内滑块带刻度“经济/平衡/默认”）；变体：`06-10-auto-compact-min.png`（P2 拖到最左：经济 25%）、`06-10-auto-compact-default.png`（P1 默认档）、`06-10-auto-compact-small-window.png`（P2：窗口 ≤ 某个值时可能只有 经济/默认 两档，无“平衡”）。
**入口**：对话体验 → 自动压缩；标题 `自动压缩`（`settings_auto_compact`？页面标题映射为 `settings_auto_compact` = “自动压缩阈值”）。`[C]`
**布局/行为**
- 顶部行（左右 4dp、下 12dp）：左 `自动压缩阈值`（`titleSmall`）；右 `%1$s%% · %2$s 时触发`（`labelMedium`、主题色、右对齐，如 `96.8% · 968k 时触发`）。`[C]`
- 卡片内（左右 16dp、上下 8dp）：`AppSlider`：范围 [最小档, 默认档]；刻度点：`25%`=经济、`50%`=平衡（仅当默认档 >50%）、默认档=默认；标签 `经济/平衡/默认` 显示在刻度下（选中刻度的标签位置/主色由 AppSlider 处理 `[V]`）；拖动只改本地预览（顶部值实时变），松手写入（若贴默认档则存哨兵 100，否则存整数百分比；不能晚于默认档）；默认档 = `(窗口 − 32k)/窗口`，下限 25%；窗口来自当前模型（`autoCompactModelWindow`）的上下文窗口。`[C]`
- 无其它控件/说明。`[C]`
**iOS 注意**：离散刻度滑块 + 刻度标签 + 拖动实时值、松手保存是核心；窗口来自当前模型上下文（非硬编码）；默认档由 `(窗口−32k)/窗口` 算，iOS 调 FFI 的 `contextCompactDefaultThresholdPercent`（或等价）而非自己算；刻度标签位置（经济/平衡/默认）要按比例摆放（Selected tick）。`[V]` 视觉/刻度位置；`[?]` 小窗口（如 32k/64k）下默认档与最小档相等时的滑块行为。
**确认状态**：`[C]`；`[V]`；小窗口 `[?]`。

---

## S06-11 搜索设置页（SEARCH_SETTINGS）

**截图**：`06-11-search-settings.png`（P1：两行开关 `搜索非当前分支`、`搜索深度思考内容`，默认状态按代码 `[C]`/截图 `[V]`）。
**入口**：对话体验 → 搜索设置；标题 `搜索设置`。`[C]`
**布局/状态**：单卡片两行开关：`搜索非当前分支`（无图标；`searchInactiveBranches`）；`搜索深度思考内容`（无图标；`searchReasoning`）；即写。`[C]`
**iOS 注意**：仅两项；搜索相关规则（搜索哪些分支/思考）走 FFI `search*`，开关值要同步给共享规则。`[V]` 默认值/视觉。
**确认状态**：`[C]`；`[V]`。

---

## S06-12 跨对话记忆页（MEMORY）

**截图**：`06-12-memory-off.png`（P1：顶部说明 + 卡片一行开关关闭）；变体：`06-12-memory-on.png`（P1：开启后出现 `参考会话数` 行）、`06-12-memory-limit-menu.png`（P2：1–10 个的菜单，当前带勾）、`06-12-memory-dark.png`（P1）。
**入口**：对话体验 → 跨对话记忆；标题 `记忆`（`settings_group_memory`）。**返回统一回「对话体验」**（`SettingsPage.MEMORY` 的 `parent` 已是 `CHAT`，手机/单栏/双栏一致；早先“手机回 ROOT”的差异已随并发修改消除）。在平板双栏左栏高亮 `对话体验`。`[C]`
**布局/状态**
- 顶部说明（左 8dp、上下 12dp）：`开启后，会从其他对话检索相关片段，并随当前问题发送给当前模型。`（`bodySmall`、`placeholder`）。`[C]`
- 卡片：`跨对话记忆`（Brain 图标；AppSwitch；默认关）；关闭开关会收起“参考会话数”菜单；开启后分隔线 + 行 `参考会话数`（ListChecks；值 `N 个`；点击弹菜单 1–10，当前带勾；即写）。`[C]`
- 关闭时只显示第一行（无参考会话数）。`[C]`
**iOS 注意**：返回目标随手机/平板不同（Android 现状）；“参考会话数”只影响跨会话记忆检索条数，不改界面其它处；该页无“增强记忆”入口（未开放，不要加）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S06-13 加载词页（LOADING_WORDS）

**截图**：`06-13-loading-words-empty.png`（P1：说明“未添加自定义加载词…”；卡片：使用主题色开关 + 新增加载词）；变体：`06-13-loading-words-list.png`（P1：有若干自定义词，每行词 + 编辑/删除圆钮）、`06-13-loading-words-add-dialog.png`（P1：`新增加载词` 输入框 + 占位 `例如：正在整理思路`）、`06-13-loading-words-edit-dialog.png`（P2：`编辑加载词` 预填）、`06-13-loading-words-validation.png`（P2：空 → `请输入加载词`；重复 → `这条加载词已存在`）、`06-13-loading-words-delete-confirm.png`（P1：`删除「…」？`）、`06-13-loading-words-dark.png`（P1）。
**入口**：对话体验 → 加载词；标题 `加载词`。`[C]`
**布局/状态**
- 顶部说明：无自定义词 → `未添加自定义加载词，等待回复时会从 8 条默认文案中随机选择。`；有词 → `等待回复时每轮随机显示一条自定义加载词。`（`bodySmall`、`placeholder`，左右 8dp、上下 12dp）。`[C]`
- 卡片：`使用主题色`（Palette 图标；开关；默认？`loadingWordsUseThemeColor` 默认 true `[C]`；即写）；分隔线；`新增加载词`（PlusCircle 图标；值 null；点击打开输入对话框）；每个词一行（分隔线内缩 16dp；高 ≥46dp、左右 16dp/4dp）：词文本 `titleSmall` + 右端 48dp 圆钮 `Edit`（18dp，`contentDescription=编辑「词」`）与 48dp 圆钮 `Trash`（`danger`，`contentDescription=删除「词」`）。`[C]`
- 错误（保存失败等）：卡片下方红字 `bodySmall`（`loadingWordsError`）。`[C]`
- 新增/编辑对话框 `TextInputDialog`：标题 `新增加载词`/`编辑加载词`；占位 `例如：正在整理思路`；校验：规范化后为空 → `请输入加载词`；与已有词重复（且不是原词） → `这条加载词已存在`；失败不关窗、红字在按钮上方；保存时规范化（trim/压缩空白等 `normalizeLoadingWord`）；未改变（同名）则只关窗。`[C]`
- 删除确认 `AppConfirmDialog(destructive=true)`：标题 `删除「词」？`；无说明；`删除`（红）/取消。`[C]`
**iOS 注意**：等待占位“加载词”与 03/S01-04 联动：无自定义词用 8 条默认；`使用主题色` 决定等待文案用主题色还是 `processText`；加载词编辑是单行；校验失败不关窗。`[V]` 视觉/长词换行/英文。
**确认状态**：`[C]`；`[V]`。

---

## S06-14 语音与朗读页（VOICE）

**截图**：`06-14-voice-off.png`（主：输入节开关 + 朗读节开关 + 第三方声音 API 行；关闭时不显示音色）；变体：`06-14-voice-on-system.png`（P1：开启后显示“朗读音色”卡：系统默认 + 系统音色若干）、`06-14-voice-on-official.png`（P1：有 DeepSeek 官方音色分组时）、`06-14-voice-on-thirdparty.png`（P1：已配置第三方声音，出现第三方声音分组）、`06-14-voice-previewing.png`（P2：某行试听中图标变 Stop + 底部“正在试听…再点一次可停止”）、`06-14-voice-empty-engine.png`（P2/`[?]`：无系统引擎 → 提示 `未找到系统语音引擎，请先安装 TTS 引擎。`）、`06-14-voice-error.png`（P2：`speechError` 红/灰提示）、`06-14-voice-dark.png`（P1）。
**入口**：ROOT → 语音与朗读；标题 `语音与朗读`。`[C]`
**布局/状态**（`VoicePage`）
1) 标签 `输入`；卡片：`长按输入框说话`（Mic 图标；AppSwitch；`holdToTalk`；即写）。（该开关原先在对话行为页，已迁此。）
2) 标签 `朗读`；卡片两行：`启用朗读`（无图标；AppSwitch；`readAloudEnabled`；关闭时停止当前朗读；即写）+ 分隔线 + `第三方声音 API`（无图标；值 `已启用`/`未启用`（`thirdPartyVoices` 非空即已启用）；→ VOICE_API）。
3) 仅当启用朗读时继续：
   - 标签 `朗读音色`；卡片：`系统默认`（选中=`selectedName.isBlank()`；无试听按钮）+ 系统音色行（`voices` 列表；`label` 名称 + 右侧 28dp 试听圆钮（`Play`；试听中该行 `previewingVoice` 匹配 → `Stop`，`contentDescription=试听/停止`）+ 选中时右侧 20dp `Check` 主题色）。点行=选择并保存+自动试听（`onSelect` 会调 preview）；点试听钮=只试听/停止（不改变选中）。`[C]`
   - 可选分组 `DeepSeek 官方音色`（`officialVoices` 非空时）：行同系统音色（仅名称/试听/选中）；内置 `Stella（女声 · DeepSeek 官方）`、`Tide（男声 · DeepSeek 官方）`。
   - 可选分组 `第三方声音`（`thirdPartyVoices` 非空时）：行同系统音色（`label` 为 `名字 · 说明` 展示；选中值/落库用 id）。
   - 底部状态提示（`labelMedium`? `bodySmall`、`placeholder`，左 4dp、上 12dp；仅一条，优先级）：`error`（如 `tts_official_failed`/`tts_failed`/`settings_voice_empty_short`…）> `voices == null`（读取中：`正在读取系统音色…`）> 三类音色都为空（`未找到系统语音引擎，请先安装 TTS 引擎。`）> `previewing`（`正在试听…再点一次可停止`）。
   - 音色读取超时 4s；超时后按空/错误处理（`TtsVoiceLoadTimeoutMs`）。
**行为**：选音色即保存 `ttsVoiceName`/`ttsVoiceLabel`（label 只存第一段，避免首页摘要被截断）；选择后自动试听一句 `你好，这是一段试听，用来挑选朗读音色。`；切换失败/成功会有错误提示；关闭“启用朗读”停止播放并隐藏音色区；切换朗读开关后若重新打开，音色列表重新读取；离开页面停止试听？`[C]` 见 `SettingsScreenActions.kt`（通常停止）。`[C]` 结构。
**iOS 注意**：iOS 无系统 TTS 音色 ID 的相同语义——可用 `AVSpeechSynthesisVoice` 列表（语言 zh-CN/zh-TW/en 等过滤、按质量排序）；官方音色/第三方音色需走各自 API 合成播放（DeepSeek TTS / OpenAI Audio Speech 等）；文本分块走 `speechTextChunks`/`TextChunksSession`（FFI），播放生命周期用 `AVAudioEngine`/`AVAudioPlayer`。试听按钮为行尾 28pt 圆；选中勾 20pt；读取中/空引擎/错误/试听中四类提示要保留（iOS 文案里的“系统语音引擎/Android”类措辞需按平台改写）。`[V]` 全部视觉、官方/第三方音色名、长列表。
**确认状态**：`[C]`；`[V]`；`[?]` 无引擎/读取超时。

---

## S06-15 第三方声音 API 页（VOICE_API）

**截图**：`06-15-voice-api-disabled.png`（P1：仅“启用第三方声音”开关，关）；变体：`06-15-voice-api-enabled.png`（P1：开启后：连接（千问预设行/协议/Base URL/模型）、鉴权（复用聊天 Key/API Key）、音色（补齐内置音色（N 个）/添加自定义音色/音色行/说明））、`06-15-voice-api-adapter-menu.png`（P2：协议选择菜单）、`06-15-voice-api-add-voice.png`（P1：`添加自定义音色` 对话框：音色 id + 显示名称（可选））、`06-15-voice-api-key-dialog.png`（P2）、`06-15-voice-api-model-dialog.png`（P2）、`06-15-voice-api-baseurl-dialog.png`（P2）、`06-15-voice-api-dark.png`（P2）。
**入口**：语音与朗读 → 第三方声音 API；标题 `第三方声音 API`（`tts_third_party_api`）。变更即时保存（无需保存按钮）。`[C]`
**布局/状态**（`SettingsVoiceApiPage.kt`）
1) 卡片：`启用第三方声音`（AppSwitch；`enabled`）；关闭时仅这一张卡，下面不显示（`[C]`）。
2) 开启后：
   - 标签 `连接`；卡片：`填入千问 MaaS 预设`（动作行，提示 `端点、模型、协议与常用音色一次填好；Key 仍需复用或手填`；点击写入预设值）；`协议`（值：OpenAI 兼容 `/v1/audio/speech` / DashScope（`tts_third_party_adapter`）；→ 选择菜单 `[V]` 具体选项标签）；`Base URL`（值=配置或 `跟随系统`）；`模型`（值=配置模型）。
   - 标签 `鉴权`；卡片：`复用聊天 API Key`（AppSwitch）；未复用时：`API Key`（动作行；值=已保存/未配置；→ 密码输入对话框。是否显示提示 `service_key_missing` 视是否已配置 Key）。
   - 标签 `音色`；卡片：`补齐内置音色（N 个）`（动作行；提示 `按当前协议一键加齐，不用记音色 id`；N=当前协议缺少的内置音色数）；`添加自定义音色`（动作行；提示 `去服务商控制台复制 id（自定义 / 克隆音色的 id 也填这里）`）；已有音色行：`显示名` + `id`（两行文字；右侧“移除”文字按钮 `fonts_remove`）；下方说明 `选中的音色会出现在「朗读」页，点行尾按钮即可试听。千问 MaaS 走 DashScope 协议，其余服务商走 OpenAI 兼容的 /v1/audio/speech。`（`labelSmall`、`placeholder`）。`[C]`
3) 对话框：`VoiceEntryDialog`（标题 `添加自定义音色`；两个胶囊输入：音色 id（占位 `音色 id`）+ 显示名称（可选）（占位 `好认的名字，比如「我的声音」`）；提示 `去服务商控制台复制 id（自定义 / 克隆音色的 id 也填这里）`；底部 `取消`/`保存`；id 为空时不保存/禁用 `[C]` 需看实现）；协议选择菜单；Base URL/模型/Key 用 `TextInputDialog`（Key 为密码；Base URL 占位/模型占位等）；失败/错误可能在页内红线/Toast。`[C]`
**iOS 注意**：这是第三方 TTS 的完整配置页（OpenAI 兼容/DashScope），不要只做“开关”。协议选择决定默认 Base URL/模型/内置音色；预设一键填入；Key 复用或独立（Keychain）；音色列表展示 `显示名 + id`，可移除；保存为即时或离页保存（代码即时 `save`）；iOS 还需考虑第三方 TTS API 的请求体协议与流式播放（走 Rust/网络，见 `docs/IOS.md` 阶段 6 语音）。`[V]` 全部视觉与具体协议标签；`[?]` 各协议实际请求/错误提示。
**确认状态**：`[C]` 结构；`[V]` 具体文案/视觉；`[?]` 真实服务。

---

## S06-16 预设页（PRESETS）与预设编辑

**截图**：`06-16-presets-empty.png`（P1：`还没有预设` 空卡）；变体：`06-16-presets-list.png`（P1：内置/自定义预设行：名称 + 内容 2 行 + 右侧删除圆钮；底部/顶部“新建预设”行? 见下）、`06-16-preset-editor-new.png`（P1：`新建预设`：名称输入 + 正文多行 + 取消/保存（保存禁用态））、`06-16-preset-editor-edit.png`（P2：`编辑预设` 预填；保存可用）、`06-16-preset-delete-confirm.png`（P1：`删除预设「名」？` + `已挂载该预设的会话会自动取消挂载，对话内容不受影响。` + 删除（红）/取消）、`06-16-presets-dark.png`（P1）。
**入口**：ROOT → 预设；标题 `预设`。`[C]`
**布局/状态**（`SettingsScreenParts8.kt` / `Parts9.kt`）
- 标签 `提示词库`（`settings_group_presets`）。
- 空：一张卡片内居中 `还没有预设`（`labelMedium`、`placeholder`，上下 28dp）。
- 非空：卡片内每行 `PresetRow`（点击整行=编辑）：左列名称（`titleSmall`、单行省略）+ 内容摘要（`labelSmall`、最多 2 行省略）；右端 34dp 圆钮 `Trash`（16dp，`processText` 色，`contentDescription=删除预设`）；行间分隔线内缩 16dp；行内边距左右 16/8、上下 12dp。
- **新建入口**：列表/空卡之后 12dp 的**独立卡片**内一行动作 `新建预设`（无图标），副标题 `可在对话设置里按需勾选`（`preset_new_hint`）；点击打开预设编辑器（新建）。再下方 16dp 一行小字 `按勾选顺序拼在会话补充提示词之前。`（`preset_order_hint`，`labelSmall`、`placeholder`、左右 4dp）。`[C]`
- 预设编辑器 `PresetEditorDialog`：居中卡片 24dp、`card` 底、20dp 内边距；标题 `新建预设`/`编辑预设`（`titleMedium`）；14dp；名称输入框（圆角 18 `MenuShape`、`fieldBackground`、左右 14dp/上下 12dp、单行；占位 `名称，例如「第三人称叙事」`；自动聚焦）；10dp；正文多行输入（同底、最小高 120dp/最大 300dp；占位 `提示词正文。写清楚要模型遵守什么、避免什么。`）；18dp；右下 `取消`（`TextAction`）与 `保存`（主题色；`name.isNotBlank() && content.isNotBlank()` 才启用；保存时 trim 后写入）；点外部/返回关闭不保存；新预设排末尾、编辑保持原序。`[C]`
- 删除确认：`AppConfirmDialog(destructive=true)`：标题 `删除预设「名」？`；说明 `已挂载该预设的会话会自动取消挂载，对话内容不受影响。`；`删除`（红）/取消。`[C]`
**iOS 注意**：预设是“可命名提示词”，无角色卡结构化字段；编辑器名称单行 + 正文多行；保存条件为两者非空；删除只影响挂载不删消息；内置预设（DeepSeek 客户端提示词、小说/诗/散文等）也是普通行，可编辑/删除（首次播种来自 `seedPresets`，`[C]`）。`[V]` 视觉、内置预设名称/内容长度（较长）。
**确认状态**：`[C]`；`[V]`。

---

## 模块 06 待截图确认清单

- `[V]` 设置外壳：手机滑入+聊天视差；平板单栏/双栏在 600/768/840/1024/1280dp 的面板宽高、左栏宽度、右栏内容列宽、scrim 深浅；浮层顶栏返回/关闭出现规则；点 scrim 关闭；键盘弹出；深链打开与返回。
- `[V]` 首页：4 组 9 行、各值（余额四态、配置名、语音摘要、预设数、外观摘要、语言、版本）；语言菜单与切换后的页面保留；英文/深色。
- `[V]` 外观：主题三选、7 色选中环（尤其深色下 onSurface 环与白勾）、两个下拉菜单、图标重启确认（仅“关闭”按钮）、7 色下 `capsuleSelected` 的观感；`[?]` iOS 是否保留“图标风格”。
- `[V]` 对话体验/思考/COT/搜索设置：开关与单选视觉、默认值、返回目标。
- `[V]` 自动压缩：滑块刻度（经济/平衡/默认）位置与值文案；`[?]` 小窗口/默认档=最小档时。
- `[V]` 记忆：开/关布局、1–10 菜单、返回目标（手机/平板差异）；英文长句。
- `[V]` 加载词：空/有词、行内编辑删除、四类对话框与校验红字、失败提示。
- `[V]` 语音与朗读：关/开、系统/官方/第三方分组、试听中、空引擎/读取中超时/错误提示；`[?]` 真机是否有官方音色/第三方音色；长音色名。
- `[V]` 第三方声音 API：开关、各字段、预设填入、协议菜单、音色添加/移除、Key/模型/URL 对话框、错误。
- `[V]` 预设：空/列表/编辑器（新建与编辑、空禁用）、删除确认、内置预设长文本。
