# 01 设计系统与通用控件（iOS 复刻基线）

> 所有数值来自 Android 源码（`ui/common/*`、`ui/theme/*`、`ui/settings/SettingsScreenParts*.kt`）。标 `[C]` 的为代码常量/条件可直接核对；标 `[V]` 的为观感/适配需截图确认。iOS 端建议把本文件内容落成 `DesignTokens.swift`（间距、圆角、字体、色板、动效时长）与一组 SwiftUI 基础控件，再拼页面。

## 1. 栅格、间距与尺寸

### 1.1 间距（`ui/common/AppGeometry.kt` 的 `UiGrid` / `SimpleGrid`，`Space` 为其别名）

| Token | 值 | 典型用途 |
|---|---|---|
| `Space.Screen` | 16dp | 页面左右安全边距、设置分组标签左侧、抽屉行左右、输入面板内容左右 |
| `Space.Card` | 16dp | 卡片/弹窗/面板内部边距、胶囊内边距 |
| `Space.Inline` | 12dp | 行内图标与文字、相邻按钮、文本输入胶囊左右 |
| `Space.Gap` | 8dp | 组内元素纵向间距、标签与卡片之间、设置行上下 `RowPadY` |
| `Space.Section` | 24dp | 大分组之间、设置分组标签上边距 |
| `Space.Icon` | 18dp | 设置行/抽屉行/收藏行图标 |
| `Space.IconGap` | 12dp | 图标与标题间距 |
| `Space.Row` / `SimpleGrid.row` | 46dp | 抽屉会话行、设置每一行、菜单项、收藏夹面板行、大纲行、搜索行最小高度 |
| 触控目标 | 48dp | 所有纯图标按钮（`UiGrid.touchTarget`）；部分按钮视觉 30–36dp，但热区至少 48dp |
| 输入框横向内边距 | 12–14dp | 设置输入胶囊 12dp、搜索框 14dp |
| `FieldThickness` | 12dp | 搜索框/输入胶囊的上下内边距（决定高度） |
| 聊天内容列上限 | 720dp（宽屏/平板） | `ChatScreen` 的 `contentMaxPx`，左右额外 10dp 内边距 |
| 设置内容列上限 | 640dp（手机/单栏浮层）；双栏右栏 560dp | `SettingsScreenPageBody` / `SettingsLayout` |
| 抽屉手机宽 | 屏宽 78% | `DrawerWidthFraction=0.78`；搜索时撑到 100% |
| 宽屏常驻侧栏 | 256dp | `WideSidebarWidth` |
| 右侧大纲宽 | 聊天 pane 的 40% | `RevealEndFraction=0.40` |
| 输入面板高度 | 默认上限 360dp；统计页 `max(360, min(520, 屏高×62%))` | `InputPanelMaxHeight`；面板顶间距 10dp（`PanelTopGap`） |
| 对话框列表最大高 | 420dp（`ChoiceDialog` 的 `LazyColumn`） | 超出滚动 |
| 菜单宽度 | 208dp（默认）；导出菜单 300dp；文字颜色面板 320dp | `SimpleGrid.menuWidth` / `AppMenu(width=…)` |
| 菜单项高度 | 46dp；菜单内边距 4dp 上下、项间距 1dp、左右 10dp | `SimpleGrid.menu*` |
| 收藏缩略图 | 64×64dp（有图才显示），`+N` 角标 | 收藏行 |
| 消息操作栏 | 按钮 30×30dp，图标 16dp，间距 2dp | `ActionButtonSize` / `ActionIconSize` / `ActionGap` |
| 消息间距 | 消息段之间 12dp；消息条目之间 18dp（首条 0） | `MessageGap` |
| 用户气泡 | 最大宽度 82%；内边距 14dp×11dp；圆角 18dp（外/内尾角 6dp）；正文最多折叠 10 行；右下渐隐半径 140dp；折叠按钮 40×22dp | `UserBubble` |
| 顶栏 | 高 ≥48dp + 状态栏；左右 8dp；图标 22dp、热区 48dp；标题 `titleSmall` 单行省略；按钮间距 2dp | `ChatTopBar` |
| 设置顶栏 | 高 56dp + 状态栏；返回 48dp 热区/32dp 圆面/20dp 图标，左边距 10dp；标题居中 `titleMedium`、左右 64dp 保护 | `SettingsTopBar` |
| 收藏/页面顶栏 | 高 56dp；返回/筛选同 48/32/20 规格；标题居中 `titleMedium` | `FavoritesHeader` |

### 1.2 圆角（`SimpleShape` / `ThemeTokens`，`ui/common/AppGeometry.kt`、`theme/tokens/ThemeTokens.kt`）

| Token | 值 | 用途 |
|---|---|---|
| `PillShape` | 50% | 胶囊按钮、搜索框、输入胶囊、发送圆钮（圆形） |
| `SoftShape` | 14dp | 列表行选中底、菜单项、面板内条目、工具块、设置下拉项 |
| `MenuShape` | 18dp | 设置卡片、下拉菜单、预设输入框、模型选项 |
| `ContainerShape` | 24dp | 对话框卡片、底部面板、输入面板、设置浮层面板 |
| `BubbleShapeOut` / `BubbleShapeIn` | 18/18/6/18（尾角 6） | 用户/助手气泡（尾角分别右下/左下） |
| 输入栏外框 | 28dp | 经典与简洁共用；`Appearance` 圆角随高度被裁（52dp 高时实际 26dp） |
| 图片/卡片 | 图片附件圆角随 `SoftShape`；收藏缩略图 `SoftShape` | — |

### 1.3 阴影与描边

- 浮层影子统一 `surfaceShadow(shape, spec)`：先画影子再裁切；大面板用 `shadow.panel`，菜单/输入栏用同一族；设置浮层面板用 `shadow.raised`；抽屉底栏小按钮 `shadow.floating`，多选整条卡片 `shadow.panel`。iOS 用 `.shadow` 时注意“先阴影后裁剪”（SwiftUI 中把 shadow 放在 clip 之后会只剩内阴影，需用 `.background(shape.shadow)` 或双层视图）。`[C]` 结构 / `[V]` 实际扩散值
- 描边：可交互浮层（输入栏、输入面板、菜单、抽屉底栏按钮、浮层设置面板）统一 1dp `colors.outline`；输入栏描边额外乘 0.6 alpha（`InputSurfaceBorderAlpha=0.60`）。`[C]`
- 遮罩：全屏覆盖页（设置/收藏）在手机为 34% 黑（`overlayScrimAlpha=0.34`，实际叠在平移的聊天页上）；平板设置浮层浅色 42% / 深色 55% 黑（`settingsFloatingScrimAlpha`）；大纲平板覆盖层最大 34%；底部面板/来源弹层用 `colors.scrim`（浅色黑 45%，深色黑 62%）。`[C]`

## 2. 颜色

### 2.1 主题色（`theme/Theme.kt` / `theme/Color.kt`）

固定 7 个强调色，顺序即外观页与引导页色块顺序（`AccentColor.entries`）：

| 名称 | key | 浅色 | 深色 |
|---|---|---|---|
| 蓝色（默认） | `BLUE` | `#4D6BFE` | `#6B84FF` |
| 绿色 | `GREEN` | `#12A150` | `#3DBF74` |
| 红色 | `RED` | `#B01E28` | `#E05C63` |
| 粉色 | `PINK` | `#E35183` | `#FF77A9` |
| 紫色 | `PURPLE` | `#7C4DFF` | `#9E7BFF` |
| 棕色 | `BROWN` | `#9A6B4F` | `#B98A6B` |
| 灰色 | `GRAY` | `#6B7280` | `#9AA1AC` |

- 选中环/选中勾/主按钮/激活图标/链接/当前会话标题/高亮关键词 = 当前主题色；`MaterialTheme.colorScheme.primary` 即主题色。
- 主题色切换即时生效（无重启）；图标风格切换会弹“需要重新打开应用”确认框（见 08）。
- 主题模式：`SYSTEM`（跟随系统）/`LIGHT`/`DARK`，默认跟随系统（`ThemeMode`）。`[C]`
- 用户可自定义文字色（`typography` 中 user/assistant 分类）与壁纸/亚克力（12 文档），会覆盖/叠加深浅主题色。`[C]`

### 2.2 语义色板（`ChatColors`，`ui/theme/Theme.kt` + `Color.kt`）

| Token | 浅色 | 深色 | 说明 |
|---|---|---|---|
| `pageBackground` | `#FFFFFF` | `#0F0F10` | 聊天/收藏页面底 |
| `settingsBackground` | `#F5F6F8` | `#151517` | 设置页、浮层面板底 |
| `card` | `#FFFFFF` | `#1A1A1C` | 卡片、设置行容器、弹窗卡片、底部栏 |
| `fieldBackground` | 主文字 5% 黑 | 主文字 10% 白 | 输入胶囊、搜索框、圆形按钮底、选中行浅底 |
| `capsuleSelected` | `#E8EDFF` | `#243056` | 激活的思考/上下文胶囊、选中项底色（随主题色应有 tint 效果；代码里为固定值）`[C]` |
| `outline` | 主文字 9% | 主文字 15% | 描边 |
| `divider` | 主文字 6% | 主文字 11% | 分隔线 |
| `placeholder` | 主文字 38% | 主文字 45% | 占位/次级/禁用文字、次要图标 |
| `processText` | 主文字 58% | 主文字 66% | 思考过程/元信息/次级正文、收藏摘要 |
| `onSurface`（M3） | `#1A1A1A` 级 | `#E8E8EA` 级 | 主要文字 |
| `onSurfaceVariant`（M3） | — | — | 辅助文字、分组标签 |
| `danger` | `#F5222D` | `#FF5A5F` | 错误、破坏性操作、危险图标 |
| `warning` | `#D98A1F` | `#E8A33D` | 上下文“接近阈值”、壁纸缺失提示 |
| `userBubble` / `onUserBubble` | `#DCE6FF` / `#1A1A1A` | `#2A3556` / `#E8E8EA` | 用户气泡底与前景（玻璃/主题色变化时会做对比度修正 `glassContrastForeground`）`[C]` |
| `menuBackground` | `#FFFFFF` | `#2B2C30` | 弹出菜单面 |
| `markdownCodeBlock` | 主文字 2.5% | 5.5% | 代码块底 |
| `markdownInlineCode` | 8% | 13% | 行内代码底、来源编号角标底 |
| `markdownQuoteBar` | 34% | 54% | 引用竖条 |
| `markdownRule` | `#1A000000` | `#1FFFFFFF` | 分隔线 |
| `scrim` | 黑 45% | 黑 62% | 底部面板遮罩 |
| 白字（主按钮/危险按钮） | `#FFFFFF` | `#FFFFFF` | 选中主题色、危险红上的文字 |
| 错误/危险按钮底 | `danger` | `danger` | 确认框的主按钮（`destructive=true`） |

> iOS 端建议用 Asset Catalog 定义 Color Set（带 Any/Dark Appearance）或 `Color(uiColor:)` 动态色；不要把上表浅/深写成两套硬编码分支散落各处。`[V]` 实际取色以截图为最终校准。

### 2.3 颜色使用规则（贯穿所有页面）

- **红色只给不可逆/错误/删除**：删除消息弹窗（3 选，destructive）、收藏删除/批量删除（destructive）、回收站彻底删除（destructive）、清空回收站、删除全部历史、删除收藏夹、退出同步；**移到回收站**（历史删除、消息删除入口、消息多选删除）的 `destructive=false`，确认按钮用主题色而非红色（“可恢复不用危险红”）。`[C]`
- 聊天中错误文案用 `danger`；可重试/选择模型/跳过附件与工具用胶囊按钮（见 03）。
- “当前/选中/开启”：主题色文字/勾/底；禁用：`placeholder`；次要说明：`placeholder` 或 `processText`。
- 删除/危险图标在操作栏中为 `danger`；普通操作图标为 `processText`。
- 输入栏语音态：底色切到主题色（按住中）/`danger`（上滑取消中），文字与图标变白。`[C]`

## 3. 字体与排版（`ui/theme/Type.kt`，基线×0.925）

| M3 名称 | 基准 size/lineHeight（sp） | 缩放后约（sp） | 字重 | 典型用途 |
|---|---|---|---|---|
| `bodyLarge` | 17.3 / 30.3 | ≈16.0 / 28.0 | Normal | 聊天正文、消息 Markdown、用户气泡、模型/预设行正文 |
| `bodyMedium` | 15 / 24 | ≈13.9 / 22.2 | Normal | 输入框、普通按钮/行文字、菜单项、来源标题 |
| `bodySmall` | 13 / 20 | ≈12.0 / 18.5 | Normal | 消息错误、摘要、提示小字 |
| `titleLarge` | 22 / 30 | ≈20.4 / 27.8 | Bold | 空态问候、引导页大标题 |
| `titleMedium` | 17 / 24 | ≈15.7 / 22.2 | SemiBold | 顶栏标题、弹窗标题、引导标题 |
| `titleSmall` | 15 / 22 | ≈13.9 / 20.4 | Medium | 设置行标题、按钮、抽屉分组/操作栏文字、模型名、输入面板标题 |
| `labelMedium` | 13 / 18 | ≈12.0 / 16.7 | Normal | 小节标签、要点说明、选中计数、胶囊按钮文字 |
| `labelSmall` | 12 / 16 | ≈11.1 / 14.8 | Normal | 最小提示、时间、计数、角标 |

- **全局字号**：设置里 `字体大小`（0.85/0.925/1.0/1.10/1.20/1.30，对应 小/较小/标准/较大/大/特大）与 `跟随系统` 共同作用于聊天正文、思考内容与全部界面文字（`font_scale_hint`）；可在文字子页对 `我的发言 / 回复文字 / 界面文字` 单独开关字号覆盖。字号变化即时生效（`[C]`；在 iOS 上建议映射到 Dynamic Type 或自定义 `fontScale` 环境值，二选一并保证全局一致）。`[V]` 各档实际观感与截断。
- **字体**：默认系统字体；`文字 → 我的发言 / 回复文字 / 界面文字` 可分别绑定导入的 TTF/OTF 字体；每类有“字体选择行（字体名 + 预览行 ‘字体预览 · The quick brown fox 0123’）”。无衬线中文与英文使用同一套系统字体；公式/代码为等宽（`FontFamily.Monospace`，代码 13.8/23sp、行内代码 14.9/22sp）。`[C]`
- **Markdown 标题**：H1 25.5/35 Bold、H2 23.4/33 Bold、H3 21.25/31 Bold、H4–H6 17/29 SemiBold（缩放前基准）。代码块/表格/引用/列表/公式/Mermaid 由 `ui/markdown/*` 渲染；iOS 可用自研 Markdown 渲染或 `WKWebView`，但需保留：表格横向滚动、代码块头部与复制按钮、折叠、行内/块公式、Mermaid 图、引用条、任务列表样式（`[C]` 结构见 `docs/ARCHITECTURE.md` / 源码；`[V]` 视觉）。
- 用户消息气泡文字可选择调用“主题色或自定义色”；助手正文同理（`theme_text_use_accent` / `theme_text_custom_color`）。见 12 文档。

## 4. 通用控件规格

### 4.1 按钮

| 控件 | 结构/尺寸 | 状态与颜色 | 备注 |
|---|---|---|---|
| `IconCircleButton` | 圆形，默认 36dp（图标 18dp）；常用 30/32/34/36/40/44/48dp；图标 14–24dp；`background` 可为 null；`outlined` 可加 1dp 描边；支持 `onLongClick` | 图标 `onSurface` 或指定 tint；禁用 `placeholder`；有底时用 `fieldBackground` / `capsuleSelected` / 主题色；按下有波纹/按压反馈 | 全应用唯一纯图标按钮形状（圆）；iOS 用 `Button` + `Image` + `.contentShape(Circle())`，保持 ≥44pt 热区 |
| `PageHeaderAction` | 48dp 热区 + 32dp 圆面（`fieldBackground`）+ 20dp 图标 | 圆面 `fieldBackground`，图标 `onSurface` | 设置/收藏/搜索顶栏返回 |
| `CapsuleButton` | 高 32dp 左右、可带 leading/trailing 图标（14–16dp）、`selected` 时 `capsuleSelected` 底 + 主题色文字；默认描边/浅底 | 文字 `labelMedium`/`titleSmall`；默认 `onSurface`；selected 主题色；disabled `placeholder` | 思考/上下文/加号/配置 API/压缩/编辑/删除/配图等胶囊动作 |
| `SimpleCapsuleAction`（弹窗/底栏） | 最小高 48dp；水平 18dp、垂直 13dp 左右；`container` 可为 `primary` / `danger` / null（透明） | 文字 `labelLarge`/`titleSmall`；主色底白字；透明底 `onSurface` | 弹窗主/次动作、分享图选项、删除多选底栏 |
| `SimpleDialogTextAction` | 文字按钮，热区 ≥48dp，左右 16dp 左右内边距 | 主色 / `processText`（取消）/ `danger` / 禁用 `placeholder` | 对话框底部文字按钮；预设编辑、文本动作 |
| 分享底栏动作 | 圆形 52dp 主题色 15% 底 + 24dp 图标 + 下方 `labelSmall` 文案；禁用 5% 底/30% 图标/40% 文字 | 激活主题色；禁用淡化 | 生成图片 / 导出 MD / 复制文本 / 更多分享 |
| 主按钮（引导页） | 全宽、最小高 48dp、胶囊；`tonal=true` 时浅底（`capsuleSelected`）+ 主题色文字；loading 显示 18dp LoadingIndicator + 文案 | 主色底白字；禁用 `fieldBackground` 底 + `placeholder` 字；加载中文案（如“正在验证…”） | 引导页底部主按钮 |
| 次按钮（引导页） | 文字按钮，最小高 48dp，主题色/禁用 `placeholder` | “稍后输入，配置其他 API” | 仅在 KEY 页 |

### 4.2 开关、滑块、选择

- **AppSwitch**（`SimpleSwitch`）：轨道 38×22dp，滑块 16dp，内边距 3dp；关=轨道 `outline`、开=向主题色插值；禁用轨道 `divider`；可拖拽，跨过 0.5 时触觉反馈；点击整行/开关切换。`[C]`
- **AppSlider**：自定义滑块（正圆指示器、按压放大、可点击跳档；支持 `tickLabels`、`detents`、`tickPositions`、`selectedTick`；可选 `onValueChangeFinished` 写库）。用于：思考档位、字体大小、自动压缩阈值、温度/top_p、主题效果滑条、导入进度（线性条不同）。`[V]` 具体轨道高度/滑块直径观感。
- **SettingsChoiceRow / SettingsSwitchRow / SettingsValueRow / SettingsNavRow**：行高 ≥46dp；左边距 16dp、上下 12dp；可选 18dp 图标 + 标题（`titleSmall`、`onSurface`）；右侧值（`bodyMedium`、`placeholder`、单行省略）与 16dp `chevron`（`placeholder`）；开关行在右端放 38×22dp AppSwitch。选中行：右侧主题色对勾；开关行不显示对勾。`[C]`
- **SettingsDropdownRow**：值行 + 尾部上/下 chevron（展开时上）；点开锚定下拉菜单，选项带图标/标签，单选带勾；选中即写库并关闭；选中项再点不重复写。`[C]`
- **SegmentedSwitch**：分段胶囊（用于回收站两个 tab、部分分段）；紧凑模式。`[V]` 具体外观。
- **复选/单选图标**：`CircleCheck`（主题色，选中）/ `Circle`（`placeholder`，未选），18–20dp；`SimpleCheckbox` 用于分享图选项、界面高级矩阵与部分选择器（`[V]` 勾选方块外观）。
- **Chip**：收藏夹筛选胶囊行（CapsuleButton selected 主题色淡底）；文字标签 `labelMedium`。
- **ProgressRing**：上下文占用环（15dp，2dp 描边，主题色/警告/危险随占用）；输入栏回到底部按钮外圈生成中动画环；线性进度条用于导入/导出/分享/更新。
- **LoadingIndicator**：旋转弧线（自定义 Canvas，默认约 18–28dp、2–3dp 描边，颜色参数）；Simple Cat 模式下等待占位用猫图标动画。`[C]`
- **EmptyPlaceholder（统一空态）**：40dp 线性图标（`placeholder` 色，无圆形/圆角底）+ 12dp 间距 + 单行 `bodySmall`（`placeholder`、居中、最多一句）+ 左右 32dp；组件自身垂直居中，父容器需有界高。用于：抽屉“暂无会话”、搜索无结果、收藏空/空夹/无匹配、回收站两会话/消息空、来源空、大纲“暂无消息”等（各页图标与文案见对应模块）。`[C]`

### 4.3 弹出菜单 `AppMenu`

- 宽度默认 208dp；`Column`，上下内边距 3dp；菜单项高 46dp、左右内边距 10dp（容器外还有 4dp 内边距）、图标 18dp、图标与文字间距 12dp；文字 `bodyMedium`，单行省略；右侧选中勾 17dp（`SimpleMenuCheck`，19dp 盒）。
- 外观：`MenuShape`（18dp）圆角、1dp `outline` 描边、`menuBackground` 底（可叠亚克力/玻璃）、阴影外扩 36dp 留白（`MenuShadowBleed`）。
- 定位：**长按**菜单以手指落点为水平中心、落点下方 8dp；放不下自动翻到上方；左右越界钳回窗口。**点击**菜单默认右对齐锚点右边缘（`alignEnd=true`），下方 8dp，放不下翻上方；可按调用点改 `alignEnd=false`（左对齐）与自定义宽度。
- 动效：出现/消失约 140ms 的缩放+淡入（锚点为菜单角/落点/上方时底部角）；`[C]` 时长/缩放来自 `SimpleMenuMotion`，`[V]` 观感。
- 交互：点外部/返回关闭；项按下有水波纹；危险项文字、图标为 `danger`；分隔线固定插在危险操作前；选中项右侧主题色勾；`singleChoice=true` 时无障碍角色为单选。`[C]`
- iOS：`.contextMenu` 最接近长按场景，但宽度/行高/分隔/危险色不可控；要求像素级一致时自绘 overlay（带 `UIImpactFeedbackGenerator` 轻反馈 + 背景 `UIBlurEffect`/自定义玻璃）。点击型下拉可用自绘 `popover` 或 `Menu`（样式差异记为 `[V]` 已知偏差）。

### 4.4 对话框与底部面板（通用骨架）

- **文本输入对话框**（`AppTextInputDialog`：历史重命名、收藏夹新建/重命名、备注；`TextInputDialog`：设置里多数输入）：卡片四角 24dp、`card` 底、内边距 20dp；标题 `titleMedium`；输入胶囊（圆角 50%、`fieldBackground`、水平 12–16dp、垂直 12–13dp、`bodyMedium`）；底部右对齐“取消 / 保存”文字按钮（取消 `processText`，保存主题色）。`Error!` 局部校验失败时**不关窗**，在按钮上方显示 `danger` 的 `labelMedium` 红字；用户一改动就清掉错误。`AppTextInputDialog` 自动聚焦并弹键盘；`TextInputDialog` 的单行/多行由 `secret` 决定（secret 多行以支持粘贴长 Key 并掩码；其余单行）；`AppTextInputDialog` 恒单行。`[C]` 行为 / `[V]` 弹窗实际宽度。
- **确认对话框**（`AppConfirmDialog`）：卡片 24dp 圆角、`card` 底、水平 20dp、上下 22dp；标题 `titleMedium` 居中；说明 `labelMedium`、`placeholder`、居中（可含 `\n`）；下方**纵向堆叠**的胶囊动作，顺序：主确认（`destructive` → `danger` 底白字；否则主题色底白字）→ 可选次级动作（`danger` 文字）→ 可选第三动作（`danger` 文字）→ 取消（`onSurface` 文字，`showCancel=false` 时没有）。可含 3 个动作（消息删除）；iOS 建议自绘卡片以保证三选布局与颜色，而不是 `.alert`（`.alert` 最多两按钮且样式不同）。`[C]` 结构 / `[V]` 宽度与高度。
- **单选列表对话框**（`ChoiceDialog`）：标题 + 可滚动选项（每行 ≥46dp、20dp 左右、图标/文案 + 选中勾；单选无勾时为空）；点选项立即回调并关闭（多数调用点随即关窗）；空列表显示 `emptyHint`；可带一条主题色额外动作（如“手动填写模型”）。**没有取消按钮**，点外部/返回取消。`[C]`
- **菜单选择型（AppMenu）**：外观下拉、模型选择、思考压缩档位、导出类型等用弹出菜单，不占对话框。
- **底部面板**（`FavoriteFoldersSheet`、`SourceSheet`）：`Dialog` 全屏透明，底部对齐；卡片上圆角 24dp（顶部），`card` 底，最大高 70% 屏高；顶部遮罩可点关闭；卡片吞掉点击；`navigationBarsPadding`。标题行 + 可选 `+`/`×` 圆形按钮；内容可滚动；底部操作行。`[C]`
- **全屏对话框/编辑器**：AI 编辑（底部对齐大卡片，最大宽全屏，顶部安全区，卡片可滚动）；分享图预览（全屏 `background` 底、`systemBarsPadding`）；图片查看器（全屏黑/页面底、`HorizontalPager`）；裁剪器（全屏黑）；图片选项（居中卡片）；摘录进度（居中卡片）。
- **Toast / Snackbar**：Android 用系统 `Toast`（短时）提示：已收藏/已取消收藏/已导出到所选位置/导出失败/已复制所选问答/已复制诊断/已保存/字体导入失败/目录错误/原消息已删除/已导入 N 条消息等。iOS 用轻量自定义 toast 或 `UIAccessibility` 公告；不要用 `UIAlertController` 打断。`[C]` 触发点见各模块。
- **过渡**：设置子页从右滑入/返回（300ms，`MotionDurationMs`）；抽屉/面板/折叠 220ms；输入面板展开 300ms、收起 220ms、切页 120ms 淡出 + 60ms 延迟 200ms 淡入 + 260ms 高度过渡；引导页左右滑 260ms；菜单约 140ms；设置手机整层从右滑入 + 聊天页 10% 视差；平板设置/大纲只淡入 + 背景压暗。`[C]`

### 4.5 图标清单（`ui/common/IconGroup*.kt` 的 `AppIcons` 与 `res/drawable/ic_lucide_*`）

复刻时按下表语义映射（全部线性 Lucide 风格；iOS 可用 SF Symbols 对应或内嵌相同 SVG）：

| 名称 | 语义 | 出现处 |
|---|---|---|
| Menu / PanelLeft | ☰ 历史 | 聊天顶栏 |
| MessageSquarePlus / MessageSquare | 新建对话 / 会话 / 空态 / 会话分组 | 顶栏、抽屉底栏、收藏分组、空态（经典） |
| Volume / VolumeOff / Stop | 自动朗读开/关；朗读停止 | 顶栏、消息操作栏 |
| Volume / Mic | 语音与朗读 | 设置首页 |
| Sparkles | 思考/思维链/魔法星 | 输入栏思考胶囊、思考标题、设置行、加号面板、消息长按（无） |
| Settings（齿轮） | 对话设置 / 设置 / 管理字体 | 输入栏经典工具条、抽屉底栏、加号面板、设置标题 |
| PlusCircle / Plus / CirclePlus | 新建配置 / 新增加载词 / 添加字体 / 加号（简洁）、⊕（经典） | 输入栏、设置、收藏夹、加号面板 |
| ArrowUp | 发送 | 输入栏 |
| Stop | 停止生成 / 停止朗读 / 停止试听 | 输入栏、消息操作栏、语音行 |
| Image / ImageEdit | 相册/壁纸/图片；生图 | 附件面板、文字页、设置壁纸、收藏缩略图 |
| Camera | 拍照 | 附件面板 |
| FileText | 文件 / JSON / 来源 | 附件面板、导出菜单、设置行 |
| Copy | 复制 / 复制对话 | 消息操作栏、长按菜单、抽屉行菜单、分享底栏 |
| TextSelect | 选择文本 | 消息长按菜单 |
| Star / StarFilled | 收藏 / 已收藏 | 消息操作栏、长按菜单、抽屉底栏、收藏页、收藏夹、大纲行 |
| FolderStar / FolderPlus / Folder | 收藏夹 / 新建收藏夹 / 同步目录 | 收藏页、收藏夹面板、设置 |
| Share | 分享 | 消息长按菜单、分享底栏（“更多分享”用 More） |
| More | 更多 | 分享底栏、回收站行操作、壁纸选项 |
| Refresh | 重新生成 / 重试 / 刷新 / 复位 / 重新压缩 | 消息操作栏、错误按钮、模型刷新、余额刷新、壁纸复位 |
| Play | 继续生成 / 试听 / 朗读 | 消息操作栏、音色行 |
| Edit | 编辑 / 编辑备注 / 新建夹？ | 消息操作栏、长按菜单、预设、收藏、API 配置编辑 |
| Trash | 删除 / 回收站 / 清空 | 操作栏、菜单、设置数据、回收站 |
| ChevronLeft/Right/Up/Down | 返回/下一层、展开/收起、下拉 | 顶栏、菜单、折叠、抽屉置顶折叠 |
| Close | 关闭 / 取消 / 清空输入 / 移除 | 弹窗、面板、搜索框清空、编辑取消 |
| Check / CircleCheck / Circle | 保存 / 选中 / 未选 | 各选择器、消息、收藏夹 |
| ListChecks | 多选管理 / 多选并删除 | 抽屉置顶标题、长按菜单、收藏行菜单 |
| Pin / PinOff | 置顶 / 取消置顶 | 抽屉行菜单、多选底栏 |
| Search | 搜索 | 抽屉搜索框、搜索页、收藏搜索、设置搜索 |
| Brain | 跨对话记忆 | 设置首页/对话体验/记忆页、加号面板（实际用 Info/Sparkles） |
| Clock | 时间感知 | 对话体验 |
| Feather | 思维链风格 / MD 导出 | 对话体验、导出菜单 |
| Collapse | 自动压缩 / 压缩上下文 | 对话体验、压缩按钮 |
| Contrast | 外观/主题 | 设置首页 |
| Monitor / Sun / Moon | 跟随系统 / 浅色 / 深色；预览明暗切换 | 外观页、主题编辑器 |
| Globe | 语言 / 联网搜索 / 云同步 / 同步服务器 | 设置、思考面板、同步页 |
| Sliders | 对话体验 | 设置首页 |
| Prompt | 预设 | 设置首页 |
| Server | API 配置 | 设置首页 |
| Database | 数据 / JSON 备份 | 设置首页、导出菜单 |
| Wallet | 账户余额 | 设置首页/用量页/余额行 |
| Info | 关于 / 上下文信息 | 设置首页/关于/诊断/加号面板 |
| ExternalLink | 打开充值/外链 | 用量页、来源等 |
| Download | 导出/保存图片/下载 | 分享底栏、导出菜单、更新 |
| Upload / Import | 导入 / 上传 | 引导备份、数据页 |
| Link | 链接导入 | 数据页 |
| Filter / Sort | 筛选/排序 | 收藏页顶栏 |
| Palette | 使用主题色 | 加载词页 |
| Mic | 长按说话 | 语音设置 |
| FontSize | 字体 | 字体选择行 |
| FlipHorizontal | 水平翻转 | 壁纸裁切 |
| CollapseComposer / ExpandComposer | 展开/收起输入框 | 输入栏编辑器右上角 |
| SimpleCat / ClassicMessageSquare | 图标风格：Simple Cat / 经典 | 空态、外观页图标风格、分享图品牌 |
| Users / Bookmark / BookmarkCheck / EyeOff / BellOff / ArrowDown / ArrowUp / Bubble / PanelLeft | 预留/个别位置 | 以出现处为准 |

## 5. 动效与触觉

| 场景 | Android 行为（`[C]`） | iOS 建议 |
|---|---|---|
| 顶栏双击 | 两次轻点顶栏 → 列表滚到顶部（非程序动画，`scrollToItem(0)`） | 同手势 + `.scrollTo(0)`；同时承担“回顶”无障碍动作 |
| 点顶栏 | 收键盘、清焦点（文本选择中除外） | 同 |
| 长按消息 | 触觉反馈后弹菜单；**AI 回复**在内容+间距+操作栏上叠 `onSurface` 8% 全宽**直角** hover 矩形（`MessageHoverAlpha=.08`，120ms 淡入；横向补齐 16dp contentPadding 贴两侧；无圆角）；**用户气泡**不做整行蒙版，只在整个气泡形状内做按压/hover 深浅过渡（120ms 透明度渐变）；消息气泡不再使用 Material ripple，也无自身 ripple 叠层 | `UIImpactFeedbackGenerator(.medium)` 或 `.rigid`；AI 回复菜单打开时整行矩形高亮；用户气泡只有气泡内高亮，不起整行高亮 |
| 长按新建对话/按住滚动条/按住说话 | `HapticFeedbackType.LongPress`（沉） | `UIImpactFeedbackGenerator(style: .medium)` |
| 拖动滚动条跨过一条消息 | `HapticFeedbackType.TextHandleMove`（轻） | `UISelectionFeedbackGenerator().selectionChanged()` |
| 上滑取消语音 | `TextHandleMove` 轻刻度 | `UISelectionFeedbackGenerator().selectionChanged()` |
| 跨过开关阈值 | `TextHandleMove` | `UISelectionFeedbackGenerator` |
| 页面/面板转场 | 300ms / 220ms / 140ms 等见 §4.4 | 用 `.animation(.easeInOut(duration:))` 对齐；iPad 设置/大纲无位移，仅淡入 + scrim；手机侧滑+视差 |
| 折叠/展开思考、长气泡 | 220ms 尺寸动画；超长正文展开不做逐帧尺寸动画 | 可用 `.animation(.easeInOut(duration: 0.22), value:)`；超长内容直接切换 |
| 回到底部按钮 | 离开底部时出现；生成中带环；点按恢复跟随 | 同；用 `.overlay(alignment: .bottomTrailing)` 于消息区（在输入栏上方） |
| 流式文本 | 正文实时 Markdown、按块增量；平滑揭示（`SmoothReveal`）逐字；等待指示省略号每秒 1 点 + 旋转弧 | 流式追加建议节流到 20–30Hz/按块刷新，避免每 token 重排；保留“加载词 + 省略号”等待态 |
| 搜索命中 | 结果点击 → 切会话/滚到消息 → 高亮匹配文本；淡入 180ms、保持约 1.8s、淡出 900ms 后消失；不显示额外搜索条 | 同（淡出后不要清掉高亮状态导致布局跳动；用绘制层/属性叠加） |

## 6. 无障碍与系统适配（最低要求）

- 所有纯图标按钮必须有 `contentDescription`（Android 端已在语义里给出，文案见各模块“控件文案”）；iOS 对应 `accessibilityLabel`。开关/复选/单选需暴露选中状态；菜单项单选需暴露选中；分组标题为 heading；置顶组有 `stateDescription`（已展开/已折叠）、搜索置顶、预测等状态。
- 可展开/折叠的“高级选项”行（API 配置、主题编辑器的文字/界面页）通过 `stateDescription` 暴露 `已展开` / `已折叠`（`settings_disclosure_expanded/collapsed`）；iOS 用 `accessibilityValue` 或 `accessibilityHint` 表达。
- 错误/状态行使用 `liveRegion = Polite`（如引导页错误、验证中）；iOS 用 `UIAccessibility.post(notification: .announcement)` 或 `accessibilityLiveRegion`。
- 点击热区不小于 44–48pt；Android 图标按钮 48dp、弹窗文字按钮 48dp、列表行 46dp。
- 文本支持系统字号（见 §3）；深色/浅色/跟随系统即时切换，无重启（图标风格除外）。
- 横屏/小窗：输入栏、面板、设置浮层都按可用高度收缩；iOS 需在分屏/Slide Over/横屏下验证。
- RTL：Android 侧滑、角标、抽屉等大多使用逻辑方向（`LocalLayoutDirection`）；首版 iOS 可只做 LTR，但不要把方向写死到几何里。

## 7. 本模块待截图确认清单

- `[V]` 全部颜色在真实壁纸/亚克力开启/关闭下的观感（尤其 `pageBackground` 与壁纸叠加、`capsuleSelected` 在 7 种主题色下的协调度；代码里 `capsuleSelected` 是固定浅蓝/深蓝，不随主题色变化，这与“主题色”并排时可能观感不同——**需 7 色分别截图**确认是否接受）。
- `[V]` 字体缩放 6 档、跟随系统开/关下的按钮/行高/截断；英文长文案在 46dp 行高内是否截断。
- `[V]` 对话框在手机与平板上的实际宽度（Android Compose `Dialog` 默认平台宽度）；三按钮删除对话框高度与底部安全区。
- `[V]` 菜单/底部面板/输入面板的阴影、模糊/玻璃效果与 1dp 描边在浅/深色的可见度；菜单阴影 36dp 留白是否造成边缘空隙。
- `[V]` 输入面板在横屏/小屏的高度上限、统计页 62% 屏高与内部滚动。
- `[V]` 动效中间帧（抽屉/大纲拖拽、设置平板 scrim、页面转场）需录屏抽帧，静态截图不足以验收。
