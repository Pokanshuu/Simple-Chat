# 输入框：经典 / 简洁风格与加号面板

> 状态：2026-12-31 Round 11 已按用户最新反馈修正（经典输入框等宽内边距与圆角同心；上下文摘要恢复旧排版；遮罩加深至 40%）。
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
- 工具栏圆按钮 32dp（半径 16dp）放在内边距 12dp 处 → 圆心距卡片边 `12 + 16 = 28dp`，正好等于外框圆角半径；左下设置齿轮、右下发送圆钮均与外框 28dp 圆角**同心**，左右/上下边距等宽。文字占位也随内边距从 16dp 收到 12dp（与原顶部 12dp 对齐）。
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
- JVM `RevealGeometryTest`：全高滑出 / 40% 遮罩（见 §5）。
- 设备 `appearanceMatrix`：简洁面板的 7 个入口都可点，并新增**三行工具入口必须纵向排列、左缘对齐**的断言（旧横向胶囊布局会直接失败）。
- 设备回归（最新构建 `r11`，23:37–23:47；含 Round 11 全高滑出/40% 主题遮罩、经典输入框 28dp 同心圆角 + 12dp 等宽内边距、上下文旧摘要排版 + 窗口占比、搜索页横向对齐、G8/G12 `toolContractPlan`）：全量 **22 套 / 140 PASS**（其中 `composer` 7、`appearanceMatrix` 5、`ui20` 5、`navigation` 22、`historyShell` 8、`pathScroll` 1、`share` 7），每份日志末尾均为 `ALL DEVICE REGRESSIONS PASSED`，日志 `artifacts/r11-*.log`。上一轮 UI 定向套件见 `artifacts/r6b-*.log`。
- 源码文件行数：`GptToolPanel.kt` 209 行（`InputBar.kt` 672、`RevealScaffold.kt` 1,277、`InputPanels.kt` 447，均小于各自现有规模基线）。
- 上下文统计面板（Round 11 最终口径）：所有明细行（会话内容/配置/预留与可用）统一按**窗口**算百分比（System 72 → `<0.1%`），不再标 `占已用`；摘要恢复旧排版（标题+右对齐百分比 → 进度条 → tokens + 展开箭头）。用户指出的「圆角裁切」实际是摘要行自身 14dp `clip(panelItemShape())` + clickable hover/ripple 状态层：保留 clip，上下内边距由 3dp 调为 `top = 3dp / bottom = 8dp`，进度条两端避开底弧且顶部不显松；Round 10 的 `softScrollEdges` 淡出已撤回。见 [CONTEXT-STATS.md](CONTEXT-STATS.md) §4。

## 5. 与侧滑「全高滑出」的衔接

2026-12-31 Round 11 最终口径下，侧滑打开左历史/手机右侧大纲时前景聊天页是**全高滑出**（用户多次反馈居中缩小留下的上下带始终像多出来/露馅，最终取消垂直缩小）：

- `RevealScaleReduction = 0f` → `scale = 1`（全高，无上下 5%H 留白）、前景 `alpha = 1`、页内主题遮罩 `scrimAlpha = 0.40·p`（**浅色/白天白色，深色/黑夜黑色**，按页面亮度选择）、`translationY = 0`；
- `pageTop = 0`、`pageBottom = H`，上下贴屏幕边缘，**没有任何顶/底带**；抽屉侧 28dp 圆角、阴影/1dp rim、阻尼与越界回弹保留；
- `ChatScreen` 不再传 `bandBackdrop`（并删除 `revealBandBackdrop`）；`bandBackdrop`/`revealPageBandRects` 仅作为可选 API 与旧几何测试保留；
- 全宽搜索抽屉（`startFraction = 1`）的 START 容器比屏幕宽 28dp；`RevealUnderlay` 只向父级上报屏幕内宽度（`revealUnderlayReportedWidthPx`），修复 Compose 居中超宽子项造成的整页左移 14dp + 右侧露底 14dp（Round 10）。见 [REVEAL-MOTION.md](REVEAL-MOTION.md) §6.2。
- 详见 [REVEAL-MOTION.md](REVEAL-MOTION.md)；最终截图 `artifacts/r11-reveal-fullheight.png`（全开抽屉，聊天页全高、无上下带）。

## 6. iOS 对齐提示

- 这是 UI 布局/动效，不进 Rust；SwiftUI 按同一规格（52dp 胶囊 / 28dp 圆角 / 44dp 命中 / 3+1 动作块 / 48dp 列表行 / 返回头部 / 经典 12dp 等宽内边距与同心圆角 / 侧滑全高滑出）实现即可。
- 简洁面板的工具顺序、子页标题与本地化 key 已由现有字符串锁定（`input_settings` / `input_tool_thinking` / `input_tool_context`）；iOS 不要新增第二套文案 key。
- 侧滑动效参数（全高无缩放 / alpha 恒 1 / 页内 40% 主题遮罩（浅色白、深色黑） / 阻尼 .76 / 刚度 400 / 越界 .08 / 无上下带）是当前验收基线；iOS 若要改必须两端一起改并更新 [REVEAL-MOTION.md](REVEAL-MOTION.md)。
