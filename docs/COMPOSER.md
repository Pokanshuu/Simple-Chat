# 输入框：经典 / 简洁风格与加号面板

> 状态：2026-12-31 Round 11 已按用户最新反馈修正（经典输入框等宽内边距与圆角同心；上下文摘要恢复旧排版）；Round 14 侧滑最终为**整页等比缩小 + 上下等高间隙**（`revealFitScale` = `(H − 2·max(status, nav))/H`，`translationY = 0`），并完成 **侧边栏去压暗**、**START 整块抽屉底幕铺满全屏**（修左抽屉底部色差）与**投影从拖动第一帧连续出现**（0→12dp）；Round 32–33 起 START 底幕改为**静态全屏玻璃板**（壁纸源 + Haze/亚克力 tint + 底栏渐变一次绘制，underlay 透明；不再随移动层重算 Haze，任意壁纸/深浅主题下系统栏带与抽屉同表面），「界面 → 高级选项」新增「侧边栏底部按钮」控件行（不透明度/亚克力/主题色与其他悬浮控件一致，Round 37 起按 main 的浮层配方：按钮以「不透明抽屉底板 + 未遮罩列表行」为 Haze 源做实时模糊（底板垫在源内部才能盖住下方清晰列表；手机窄抽屉不提前淡出、行保持清晰直到滚到按钮下面，列表视口在按钮下缘截止；源仅抽屉可见时挂载、默认 Haze 质量；无实时模糊退回 ≥94% 不透明底色）；底色/表面用 colors.card 与用户面板不透明度，补 1dp outline 描边与 shadow.floating（单层投影按用户要求保留））；Round 34 起侧滑为**贴边模型**：抽屉/大纲与页面同速平移，页面贴抽屉的边全程贴住抽屉内缘（无 0.22 视差重叠），普通松手临界阻尼不回弹、仅手动越界保留回弹，前景遮罩/rim 拆到独立 graphicsLayer 子层以减轻拖动重录。Round 35 按 main 对齐模糊：半径由亚克力强度 4–24dp 插值、Haze 无噪点/默认质量；恢复弹窗与底栏按钮实时模糊（底栏以底板+列表行做源、仅抽屉可见时建源）；START 全屏底幕只在可见时组合；冷启动 Splash 就绪后 320ms 交叉淡出。Round 36：水波纹默认改走平台 Material 波纹（对齐 main，自绘采样器仅显式注入）；侧栏底板改为 `WallpaperImage` 预模糊静态位图、不再对壁纸跑整屏 Haze；底栏按钮改为「底板+未遮罩列表行」的不透明 Haze 源、取消提前淡出；Round 37 浮层对齐 main（card 底色、标准不透明度、1dp 描边、默认 Haze 质量、按控件选阴影档），投影保留单层；API 配置页去掉 1/2/3 装饰编号，测试连接改为卡片内动作行（结果作行副标题）。 Round 39 输入栏光学基线与编辑态：经典文字墨迹左约 15.4dp/顶约 14.2dp（底部几何仍 12dp）；编辑态“修改输入”与正文同列、关闭键墨迹右边距约 17dp、经典标题/关闭键顶距 12→7dp；侧滑打开阈值 25→18%、落位弹簧刚度 400→260（详见 REVEAL-MOTION.md）。Round 40 简洁用户消息编辑态直接复用经典卡片版式（16dp 外距、12/12dp 内边距、标题/关闭/正文/底栏同经典），仅左下角保留纯加号并替代星标；普通简洁态不变。
> 代码：`InputBar.kt`、`InputBarParts1.kt`、`InputPanels.kt`、`GptToolPanel.kt`、`RevealScaffold.kt`。
> 相关：侧滑动效见 [REVEAL-MOTION.md](REVEAL-MOTION.md)；共享规则仍只走 Rust FFI，本页是纯 UI 状态/布局，不进 Rust。

## 1. 用户需求原话

- 输入框风格：`simple` 更名为「经典」，`gpt` 更名为「简洁」。
- 简洁风格下，输入框的加号要和输入框外框的圆角同圆心。
- 经典输入框的左右上下内边距要等宽，圆角与内部圆按钮同心（Round 11 用户反馈：「注意左右上下边距没有等宽，圆角没有同心」「这就是经典输入框啊」）。
- 优化简洁输入框的功能面板布局：去掉顶部横条；去掉「添加」「工具」小标题；工具的三个入口改成列表菜单，顺序仍是 **对话设置 → 思考与模型 → 上下文信息**；进入后的返回键要符合设计规范（不要又靠下又靠右）。
- 最新反馈（2026-12-31 19:22）：
  1. 「对话界面的下沉是居中缩小不是下移」；
  2. 「你这个关闭符号都没居中」；
  3. 「下方三个应当是列表！！！！！！」

## 2. 现行布局（简洁 / CHATGPT）

输入栏：

```
[ + / ✕ ]  输入文字…                         [ ↑/■ ]
```

空态是 52dp 高的胶囊（圆角 28dp 被高度裁成 26dp），动作行就是内容本身；有文字/附件/编辑/展开时动作行在卡片底部，卡片高度由编辑器撑开（≥94dp 时 28dp 圆角不再被裁）。只有 `+`（或展开后的 `✕`）与发送键，不再把设置/思考/上下文挤在输入栏上。

经典输入框（SIMPLE，Round 11 修正）：

- 外框圆角与简洁共用 **28dp**；卡片内容四边内边距统一为 **12dp**（`SimpleMetrics = 12/12/26/160/32/12`，原为左右 16 / 上下 12）。
- 工具栏圆按钮 32dp（半径 16dp）放在内边距 12dp 处 → 圆心距卡片边 `12 + 16 = 28dp`，正好等于外框圆角半径；左下设置齿轮、右下发送圆钮均与外框 28dp 圆角**同心**，左右/上下边距等宽。
- **Round 39 文字光学补偿**：12dp 是卡片内容的几何内边距，不是文字墨迹必须相等的目标。经典输入区文字层整体做光学偏移：墨迹左边约 **15.4dp**、顶部约 **14.2dp**（`PromptComposer` 的 `opticalX = -3.7dp`、`opticalY = 4.5dp`，只移动编辑器层，`fieldWidth` 同步让出右边，底部 32dp 圆钮/胶囊与 28dp 圆角几何完全不动）；占位与已输入文字同位置。简洁风格保持自身 8dp 内容 + 8dp 编辑区缩进，不做这项偏移。
- 经典外框仍用 16dp 屏幕边距（`InputBar` 的 `inset`）；改变的是卡片内边距与圆角，不是屏幕侧边距。

加号面板与其它输入面板共用 `InputPanel` 同一个浮层容器（同一圆角、投影、展开动画、点击外部关闭）：

1. **直接动作**：拍照 / 相册 / 文件（可生图时加「生成图片」）。3 列（4 个动作时 4 列）等高图标在上、文字在下的块。
2. **工具列表**：**无边框、无底色分组、无分隔线**的三行纵向列表，直接排在面板表面（不是横向胶囊按钮，也不是带底色的圆角卡片）：
   - 每行 48dp：左图标 20dp → 8dp/10dp 间距 → 标签 → 弹性空隙 → 右箭头（ChevronRight 18dp）。
   - 行间没有分隔线；列表没有外框、描边、整体底色或任何行间线。
   - 顺序固定：`对话设置`、`思考与模型`、`上下文信息`。

三个子页共用 `ConcisePanelHeader`：

- 顶部留白 6dp + 48dp 头部行；左侧 48dp 热区里是 32dp 圆形 tonal 底 + 22dp ChevronLeft，圆面左缘与正文左缘对齐；
- 标题在返回钮右侧 8dp，`titleMedium`，单行省略；
- 内容区独立滚动，头部固定；长页（上下文）高度上限 `max(360dp, min(520dp, 62% 屏高))`。

### 2.1 编辑态（Round 39 复核）

进入编辑（`editingLabel != null`）时，标题行与正文共用同一套光学列：

- **Round 40 起，简洁用户消息编辑态直接复用经典版式**（`InputBar` 的 `conciseEdit = gpt && editingLabel != null`）：屏幕外距 16dp、内容内边距 12/12dp、标题/关闭键/正文/底栏全部使用经典几何；`PromptComposer` 也切到 `ComposerStyle.SIMPLE`，文字走同一套光学偏移。不再有“简洁编辑 8dp 内容 + 8dp 输入区 + 4dp 顶距 + 去 10dp”这套单独参数。
- **标题/关闭键**：经典标题从内容左 12dp 右移 4dp 到约 16dp 列；关闭键 end padding 9dp（墨迹右距约 **17dp**），顶距 12→**7dp**；简洁编辑复用同一值，所以两种风格的标题墨迹顶约 14dp、关闭键顶约 15dp。
- **正文**：两种编辑态正文墨迹左边约 15.4dp、顶约 43dp（经典光学偏移）；标题与正文、关闭键与右缘的关系一致。
- **简洁左下角**：使用纯加号 `AttachToolbarButton(compact = true, gpt = true)`，32dp 行高/32dp 点击区，替代经典编辑态的星标思考入口；点击打开附件/工具面板（`r70-concise-edit.png`、`r70-jvm.log`）。
- **普通简洁态不变**：10dp 外距、8×4dp 内容内边距、44dp 加号（−2/−2 与圆角同心）、36dp 发送。
- 仍然没有灰底标题带；标题/关闭键直接浮在卡片玻璃上。

## 3. 加号 / 关闭符号与圆角同圆心

`InputBar` 在 `padding` 之外用 `onSizeChanged` 量到**整张卡片高度** `H`（px），换算成 dp 后调用：

```kotlin
internal fun gptPlusCornerShiftForHeight(
    cardHeightDp: Float,
    inset: Int = 8,
    vertical: Int = 4,
    hitSize: Int = 44,
    cornerRadius: Int = 28,
): Pair<Float, Float> {
    val r = minOf(cornerRadius.toFloat(), cardHeightDp / 2f) // 实际绘制圆角半径
    return (r - (inset + hitSize / 2f)) to ((vertical + hitSize / 2f) - r)
}
```

原因：动作栏永远贴卡片底部，按钮原始圆心距左 `inset + 22`、距底 `vertical + 22`；卡片圆角圆心距左/底都是实际半径 `r`。所以平移量就是两者之差，**与过渡状态无关**。旧实现只在 52dp（空态）与 ≥94dp（叠起）两个静止点之间按 `attachStacked` 弹簧线性插值；弹簧中间帧（例如 66dp）实际半径已是 28dp，但按钮仍按旧插值走，会偏出角圆心 1–2dp。新实现直接读实测高度，任何中间帧都同心。

静止点自检（与单测一致）：

| 卡片高度 | 实际半径 r | 位移 (dx, dy) | 结果 |
| --- | ---: | --- | --- |
| 52dp（空态/面板展开） | 26dp | (-4, 0) | 圆心 (26, 26) |
| 66dp（过渡帧） | 28dp | (-2, -2) | 圆心 (28, 38) = 距底 28 |
| ≥94dp（叠起） | 28dp | (-2, -2) | 圆心 (28, H−28) |

实测（1080×2160，density 440，最终无边框/无分隔线构建）：简洁面板展开时输入框左缘 `x=44`、上缘 `y=1114`，✕ 暗像素包围盒 `100..131 × 1170..1201`，圆心 `(115.5, 1185.5)`；卡片实际圆角圆心 `(44+71.5, 1114+71.5) = (115.5, 1185.5)`。误差 0。工具行区域（`y=1600..1900`）在 `x=100/540/900` 采样均为纯白 `(255,255,255)`，确认没有底色卡片、边框或行间分隔线。截图 `artifacts/r6b-concise-panel.png` / `artifacts/r6b-concise-close.png`。

## 4. 测试与设备证据

- JVM `GptPlusCornerShiftTest`：空态 / 叠起 / 弹簧超调 / 旧插值边界，以及新 `measuredHeightShift_staysConcentricAtEveryTransitionHeight`（52..400dp 每个高度都落在实际角圆心；含 66dp 过渡帧）。
- JVM `RevealGeometryTest`（41 项）：整页 fit-scale 与系统栏对齐、无侧边栏压暗（`RevealShade` 已删）、投影随进度连续（`revealPageShadowPx`）、40% 页内遮罩、默认 fitScale=1 旧几何（见 §5）。本轮定向 `RevealGeometryTest` 全绿。
- 设备 `appearanceMatrix`：简洁面板的 7 个入口都可点，并新增**三行工具入口必须纵向排列、左缘对齐**的断言（旧横向胶囊布局会直接失败）。
- 设备回归：Round 11 最终构建全量 **22 套 / 140 PASS**（`artifacts/r11-*.log`，23:37–23:47）。Round 12–13 侧滑/投影/底幕改动按用户要求只跑定向套件：`navigation` 22 PASS、`composer` 7 PASS、`appearanceMatrix` 5 PASS（`artifacts/r12-navigation.log`、`r12-composer.log`、`r12-appearanceMatrix.log`，每份末尾 `ALL DEVICE REGRESSIONS PASSED`）；Round 21（含 G10/G11）定向 `agentSwitches` 18 + `composer` 7 + `dataIntegrity` 1 + `appearanceMatrix` 5 = 31 PASS（`artifacts/r21-*.log`）；Round 25（含 G14 压缩 + G10 清理）定向 `agentSwitches` 18 + `composer` 7 + `dataIntegrity` 1 = 26 PASS（`artifacts/r25-*.log`）；`androidTest` APK 已随 `ChatScreen.historyBackdrop` 参数重建安装。
- 源码文件行数：`GptToolPanel.kt` 209 行（`InputBar.kt` 672、`RevealScaffold.kt` 1,277、`InputPanels.kt` 447，均小于各自现有规模基线）。
- 上下文统计面板（Round 11 最终口径）：所有明细行（会话内容/配置/预留与可用）统一按**窗口**算百分比（System 72 → `<0.1%`），不再标 `占已用`；摘要恢复旧排版（标题+右对齐百分比 → 进度条 → tokens + 展开箭头）。用户指出的「圆角裁切」实际是摘要行自身 14dp `clip(panelItemShape())` + clickable hover/ripple 状态层：保留 clip，上下内边距由 3dp 调为 `top = 3dp / bottom = 8dp`，进度条两端避开底弧且顶部不显松；Round 10 的 `softScrollEdges` 淡出已撤回。见 [CONTEXT-STATS.md](CONTEXT-STATS.md) §4。

## 5. 与侧滑「整页等比缩小」的衔接

2026-12-31 Round 12–13 最终口径下，侧滑打开左历史/手机右侧大纲时前景聊天页是**整页等比缩小 + 平移**（官方客户端模型：底层抽屉整块底色，上层聊天页整体缩小/平移）；Round 34 起为**贴边模型**（`RevealParallax = 1`：抽屉/大纲与页面同速，页面贴抽屉的边全程贴住抽屉内缘，不再出现页面压住抽屉、半开时边缘脱开的情况）：

- `RevealScaleReduction = 0f` 仅作纯函数默认回退；生产 `cardFitScale = revealFitScale(H, statusBar, navBar) = (H − 2·max(status, nav))/H`（约 0.91–0.95，按设备系统栏），`scale = 1 − (1 − cardFitScale)·p`（整页含内容等比缩小）、`translationY = 0`（`revealSymmetricInsetPx`）、`originY = 0.5`、前景 `alpha = 1`、页内主题遮罩 `scrimAlpha = 0.40·p`（**浅色/白天白色，深色/黑夜黑色**，按页面亮度选择）；
- 全开时 `pageTop = max(status, nav)`、`pageBottom = H − max(status, nav)`，圆角落在状态栏/导航栏边界；**没有裁剪**（不是原尺寸裁上下）、没有 5%H 带；`ChatScreen.historyBackdrop`（`RootScreen.rememberHistoryRevealLayers` 提供）经 `RevealScaffold.startBackdrop`（Round 32 起为 `@Composable`）把**静态全屏抽屉玻璃板**（Round 36 起为 `WallpaperImage` 预模糊静态壁纸 + 静态亚克力 tint + 底栏渐变一次绘制；不再对壁纸跑整屏实时 Haze）铺满全屏，underlay 列表内容透明、并额外按整窗映射画一份同坐标底板垫入底栏按钮的 Haze 源（仅用于按钮模糊，外观与底幕一致；列表视口在按钮下缘截止）；系统栏后/页面底部与抽屉是同一表面、Haze 不随移动层重算，修复彩色壁纸露亮条与左抽屉卡顿（`artifacts/r32-old-yellow-drawer.png` vs `r32-yellow-dark-3btn-drawer.png`、`r32-gfx-ab.txt`）；
- 侧边栏本身不叠压暗罩（Round 13 删除 `RevealShade = .30f` 及 underlay/END 补片上的 `drawWithContent` 黑罩）：抽屉/大纲拖动、落位、全开全程保持原亮度；普通松手/关闭不再回弹（临界阻尼），仅手动拖过 0/1 的越界释放保留欠阻尼回弹；
- 前景页投影随进度连续增长：`revealPageShadowPx(fraction, 12dp)`，从第一帧拖动就出现、全开/越界为 12dp，不再在 `fraction > .995` 突然弹出；
- `ChatScreen` 不传 `bandBackdrop`（`bandBackdrop`/`revealPageBandRects` 仅作为 Round 7–10 的可选 API 与旧几何测试保留）；
- 全宽搜索抽屉（`startFraction = 1`）的 START 容器比屏幕宽 28dp；`RevealUnderlay` 只向父级上报屏幕内宽度（`revealUnderlayReportedWidthPx`），修复 Compose 居中超宽子项造成的整页左移 14dp + 右侧露底 14dp（Round 10）。见 [REVEAL-MOTION.md](REVEAL-MOTION.md) §6.2。
- 详见 [REVEAL-MOTION.md](REVEAL-MOTION.md)；最终截图 `artifacts/r14-reveal-equal.png`（Round 14 左侧全开：整页缩小、上下等高间隙、底幕整宽同色、无侧边栏压暗）、`artifacts/r12-reveal-mid2.png`（半开：侧边栏不压暗、投影已出现）、`artifacts/r12-reveal-end.png`（右侧对照）。`r12-reveal-fixed2.png` 为 Round 13 版；`r12-reveal-inset.png`（原尺寸裁剪）与 `r11-reveal-fullheight.png`（全高贴边）为历史；Round 32–33 新证据 `artifacts/r32-yellow-dark-3btn-drawer.png`、`r32-blue-light-footer-acrylic.png`、`r33-yellow-dark-footer-acrylic.png`（底部按钮亚克力）与 `artifacts/r33-advanced-expanded.png`（高级选项新增行）；Round 34 新证据 `artifacts/r34-attached-middrag.png`（半开时页面左缘贴着抽屉右缘）、`r34-attached-open.png`、`r41-pattern-drawer.png` / `r41-pattern-footer-crop.png`（底部按钮薄层透出底板模糊）。

## 6. iOS 对齐提示

- 这是 UI 布局/动效，不进 Rust；SwiftUI 按同一规格（52dp 胶囊 / 28dp 圆角 / 44dp 命中 / 3+1 动作块 / 48dp 列表行 / 返回头部 / 经典 12dp 等宽内边距与同心圆角 / 侧滑整页等比缩小到系统栏之间 + 贴边平移（无 0.22 视差、页面/抽屉边缘全程相接） + 侧边栏不压暗 + 投影连续 + 静态全屏抽屉玻璃底幕 / 底部三按钮的「侧边栏底部按钮」不透明度·亚克力·主题色行，按钮以「不透明底板+未遮罩列表行」为源实时模糊（仅可见时挂载、默认 Haze 质量；无模糊时 ≥94% 不透明兜底；手机窄抽屉不提前淡出、列表在按钮下缘截止）；侧栏底板改为预模糊静态位图，不再跑实时 Haze；Round 37 按 main 用 colors.card 底色/表面、1dp outline 描边、shadow.floating / panel，单层投影保留）实现即可。
- 简洁面板的工具顺序、子页标题与本地化 key 已由现有字符串锁定（`input_settings` / `input_tool_thinking` / `input_tool_context`）；iOS 不要新增第二套文案 key。
- 侧滑动效参数（整页 `fitScale = (H − 2·max(status, nav))/H`，上下等高对称间隙 / `translationY = 0` / alpha 恒 1 / 页内 40% 主题遮罩（浅色白、深色黑） / 侧边栏无压暗 / START 静态全屏抽屉玻璃底幕（同一表面、Haze 不随移动层重算）/ 底部按钮行可独立控制不透明度·亚克力·主题色（默认继承全局；按钮以「不透明底板+未遮罩列表行」为源实时模糊（仅抽屉可见时挂载、默认 Haze 质量；无模糊时 ≥94% 不透明兜底；手机窄抽屉不提前淡出、列表在按钮下缘截止）；侧栏底板改为预模糊静态位图；Round 37 按 main 用 colors.card 底色/表面、1dp outline 描边、shadow.floating / panel，单层投影保留）/ 投影 0→12dp 连续 / 侧滑跟手：横向起手阈值 0.55×touchSlop、抓到后总位移 1:1（不扣 slop），START 底幕与底栏 Haze 预热常驻、首帧不临时组合 / 普通松手临界阻尼不回弹，仅手动越界回弹用 ζ=.76、k=260（阈值 1e-4）/ 越界 .08）是当前验收基线；iOS 若要改必须两端一起改并更新 [REVEAL-MOTION.md](REVEAL-MOTION.md)。
