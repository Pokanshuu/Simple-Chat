# 侧滑揭示手势动效（RevealScaffold）

对应用户需求：

- 第 3 项：「对话界面滑动的时候，加个缩小的下沉效果（缩小到 90% 差不多了），并加入一定的阻尼和超界回弹，并略微增大对话大纲的宽度」。
- 追加 ①：「对话界面下沉的同时，降低上面所有内容的不透明度到 80%，过渡跟手」。
- 追加 ②：「对话界面的下沉是居中缩小不是下移」——最终口径：**居中缩小**（`originY = 0.5`，上下各收 5%H，`translationY = 0`）。此前曾为解决导航栏截断把纵向锚点试成底部贴底（`originY = 1.0`），但那是把「下沉」做成了单向下移，用户明确否定，现行实现改回居中缩小。
- 平板响应式补充（task-26）：「注意平板下的壁纸是能延伸到侧边栏的，右侧边栏（对话大纲）变为聊天界面不动，在上一级盖上来」。→ 平板/宽屏（窗口 ≥600dp）的 END 大纲改为**覆盖层**，聊天页恒等不动；手机窄屏保留下面的 Reveal 动效。详见 §12。

对应代码与测试：

- `app/src/main/java/com/simplechat/app/ui/chat/RevealScaffold.kt`
- `app/src/test/java/com/simplechat/app/ui/chat/RevealGeometryTest.kt`（37 项纯 JVM 测试）
- 协作背景：问题 7 的 28dp 圆角 + 圆角背景补片（`RevealCornerRadius` / `RevealUnderlayOverhang`，见 `RootScreen.kt` 的 `historyUnderlay` 与 `RevealScaffold` 的 `RevealEndCornerBackdrop`）保持不变。

## 0. 口径变化：从底部贴底回到居中缩小

第一版「下沉」把纵向缩放原点放在页面中心（`originY = 0.5`），上下各收 5%H。当时为了排查页面底边（输入栏/底栏卡片与底部圆角）离开屏幕底后与透明导航栏区域产生的视觉截断，曾把锚点改为底部贴底：

- 底边与底角从导航栏区域上移，导航栏里出现一条不应有的灰带/截断感（用户红圈处）；
- 底部卡片的圆角/阴影在导航栏附近与页面底边错位，看起来被切掉。

底部贴底期间全开时：

- 页面底边精确等于 `H`，只有顶部下移 `pageTop = (1 − scale)·H = 10%H`（852dp 屏约 85dp）；
- 这实际上把「下沉」变成了单向下移，且中部内容也跟着下移 5%H；
- 用户最终口径是「**居中缩小，不是下移**」——因此现行实现改回 `RevealForegroundOriginY = 0.5`，上下各收 5%H（852dp 屏上下各约 42.6dp），`translationY` 仍为 0。

现行居中缩小下：

- 页面垂直中心保持在 `H/2`，文字、输入栏与底部卡片都随中心等比缩小，而不是整页往下挪；
- 顶部与底部各出现 5%H 的根背景带，两条带都由 `revealStripMaskRects` 遮罩（见 §6）；
- 如果底边低于 `H` 的位置仍看到与导航栏的截断/错位，问题不在缩放：请检查 `RootScreen`/`ChatScreen` 的导航栏 scrim、`SystemBars` 或输入栏底部 padding（`SystemBars` 已透明）。

## 1. 状态与进度

`RevealState` 持有：

| 字段 | 含义 |
| --- | --- |
| `side: RevealSide?` | 当前揭示方向；`null` 表示完全关闭 |
| `target: RevealSide?` | 弹簧的目标方向；关闭过程中仍保留 `side`，动画结束才清 `side` |
| `fraction` | **视觉**揭示进度（抽屉宽度的倍数）。拖动时在 `[0,1]` 内等于手指行程，越界时被橡皮筋压缩；回弹期间允许小幅越过 0/1 |
| `rawFraction`（私有，经 `dragFraction` 暴露） | **未受阻尼**的拖动位置。拖动时 `fraction = revealRubberBand(rawFraction)`；弹簧期间 `rawFraction = revealRubberBandInverse(fraction)` |

关闭/全开后不泄漏状态：

- 弹簧动画结束（`Animatable.animateTo` 返回）后显式执行 `fraction = end; rawFraction = end`，`end ∈ {0f, 1f}` 精确相等；关闭时再 `side = null`。
- `reset()`（被设置/收藏页覆盖时）同时清零 `fraction`、`rawFraction`、`side`、`target` 并取消动画。
- `RevealScaffold` 的前景变换还加了保险：`side == null` 时按 `0f` 计算（`transformOrigin=(.5,.5)`、scale 1、alpha 1、translation 0），即使有残留 fraction 也不会停在缩小/半透明状态。

## 2. 前景「缩小 + 下沉 + 降透明」（Reveal 路径：START 与手机 END）

在 `RevealScaffold` 的前景 `graphicsLayer` 上：

> 本节（以及 §6 的补片几何）描述的是 **Reveal 路径**：START（所有宽度）与**手机窄屏**（窗口 < 600dp）的 END。平板/宽屏的 END 大纲改为覆盖层——聊天页恒等不动（scale 1 / alpha 1 / 无位移 / 无圆角裁剪）、大纲从右侧盖上来——见 §12。

```
p            = clamp(fraction, 0, 1)                       // revealTransformProgress
scaleX       = scaleY = 1 − 0.10 · p                       // 1.00 → 0.90
alpha        = 1 − 0.20 · p                                // 1.00 → 0.80
translationY = 0                                           // 没有向下平移
translationX = START:  W · startFraction · fraction · sign  // 原逻辑不变（用原始 fraction，越界也有位移）
               END:   −W · endFraction   · fraction · sign
transformOrigin = (originX, 0.5)                           // 纵向居中
```

- **下沉 = 居中的纵向缩小**：缩放原点 Y = `0.5`（页面中心），所以全开时页面中心仍在 `H/2`，上下各收 `5%H`（852dp 屏上下各约 42.6dp）。**没有 `translationY`，不是整页下移。**
- **横向原点钉在贴着抽屉的那条边**（`revealForegroundOriginX`）：START → 物理起点（LTR 左 / RTL 右），END → 物理终点（LTR 右 / RTL 左）。页面缩小后贴抽屉的那条边仍在抽屉/大纲边缘上，不会产生 `0.05W≈20dp` 的缝，问题 7 的 28dp 圆角补片继续无缝填角（`revealCornerOverhangPx` 的覆盖证明仍成立；圆角随页面缩为 `0.9·28dp = 25.2dp`，28dp 补片更宽裕）。
- **透明度跟手**：`alpha = 1 − 0.20·p`，是 `fraction` 的纯函数，与缩放共用同一个 `p`：拖动时逐帧跟手、松手后跟着同一条回弹 spring 走，没有独立的淡入淡出动画/延迟；越界被 `p` 钳制，所以始终在 `[0.80, 1.00]`。作用对象是**整个前景 layer**（聊天内容 + 壁纸 + hairline + 阴影 + 关闭层），由 `graphicsLayer { alpha = … }` 统一合成，因此内部所有东西一致降透明；drawer/大纲 underlay 是兄弟节点、系统状态栏/导航栏图标在 scaffold 之外、输入法在独立窗口——都不受影响。
- 缩放**不改变内容布局**：`content` 仍以全尺寸测量，只是 `graphicsLayer` 的 scale/translation/alpha 变化；圆角裁剪（`shape`/`clip`）、1dp hairline、12dp 阴影（`fraction > .995` 时）都跟随同一 layer（并随 layer alpha 一起淡出）。
- 关闭（`side == null` 或 `fraction == 0`）回到 100% / alpha 1 / 零位移。

备注：如果以后希望横轴也「完全居中」（`originX = .5`），只需把 `revealForegroundOriginX` 改为返回 `.5f`；届时页面与抽屉之间会出现 `0.05W` 的接缝（由 `revealStripMaskRects` 的遮罩保证接缝显示根背景），圆角缺口也不再贴着抽屉，需同时调整问题 7 的补片语义。当前实现是「横向贴边 + 纵向居中」。

性能提示：`alpha < 1` 可能需要前景 layer 走离屏合成（Android RenderNode 的透明度）。这是需求要求的整体淡出；若真机 reveal 性能回退明显，可先对比开启/关闭 alpha 的帧耗时，再决定是否用其他方式（例如仅降低内容层 alpha）折中；当前实现按「整个聊天页 layer 一起降到 80%」实现。

## 3. 越界橡皮筋（阻尼）

`RevealState.drag(side, value)` 接收的是**未受阻尼的拖动位置**（由 `state.dragFraction + delta / drawerWidth` 累加），状态内部再映射：

```
raw ∈ [0,1]     : fraction = raw
raw > 1         : fraction = 1 + 0.08 · tanh(0.30 · (raw − 1) / 0.08)
raw < 0         : fraction = −(0.08 · tanh(0.30 · (−raw) / 0.08))
```

- 阻力 0.30（`RevealOverscrollResistance`）：刚越界时页面只跟手约 30%。
- 上限 0.08（`RevealOverscrollLimit`）：越界位移渐近饱和于 ±8% 抽屉宽度，永不越过；`revealOverscroll` 再 `coerceIn(0, limit)` 抵御浮点舍入。
- 连续、单调；在 0/1 处值连续，斜率从 1 降到 0.30。
- **无粘滞**：反向拖动时因为累加在 `rawFraction` 上，橡皮筋立即回卷（若用被压缩后的 `fraction` 累加，回拖会先「吃掉」虚拟的越界量，表现为卡住）。示例（抽屉宽 306dp）：`raw = 1.6 → fraction ≈ 1.079`；回拖到 `raw = 0.95 → fraction = 0.95`。
- 越界时前景的 `translationX`/补片视差仍用原始 `fraction`（0.079 的位移会真实多滑出约 24dp，再被遮罩整理成干净的根背景）；scale 与 alpha 被 `p` 钳制：不放大过 100%、不缩过 90%、不淡过 80%。

`revealRubberBandInverse` 是上述映射的逆函数：`raw = (limit / resistance) · atanh(overshoot / limit)`，在极限附近夹到 `0.9999 · limit` 保证有限。它用于弹簧期间维护 `rawFraction`：回弹中再抓住页面时，第一段拖动从当前屏幕帧继续，不会跳变（测试覆盖：`raw = 1.7` 释放 → 回弹中途 `dragFraction` 反算回同一个 `fraction`）。

## 4. 松手判定

`revealReleaseOpen(fraction, velocityPxPerSec, flingThresholdPx, released, initialOpen)` 与原实现逐条一致：

1. 未收到 up（手势被取消）：回到起始状态 `initialOpen`；
2. 速度绝对值 ≥ 800dp 的 fling：按方向开/关；
3. 否则 `fraction ≥ .25` 开、否则关（`RevealOpenThreshold = .25f`，对越界值饱和后判断：`>1` 开、`<0` 关）。

`16dp` 边缘让位、`1.15×` 斜向阈值、每帧 `consume()`、`yieldAt`（输入栏/滚动条区域不抢手势）、`canDrag`、`canStart/canEnd`、`onDragCaptured` 均未改。

## 5. 回弹弹簧

`settle(side, open)`：

```
Animatable(fraction).animateTo(
    targetValue = if (open) 1f else 0f,
    animationSpec = spring(dampingRatio = 0.76f, stiffness = 400f),
) {
    fraction = value                 // 故意不 clamp：ζ<1 允许越过 0/1 再回来
    rawFraction = revealRubberBandInverse(value)
}
fraction = end; rawFraction = end    // 精确落位
if (!open) side = null
```

- ζ = 0.76（0.72–0.82），k = 400（不变）；单位阶跃首峰值超调约 2.5%（`exp(−πζ/√(1−ζ²))`）。
- 从拖到 0.3 松手 → 冲过 1.0（峰值约 1.018）→ 落回 1.0；从越界 1.6（视觉约 1.079）松手 → 直接弹回 1.0；从 0.7 松手关闭 → 越到 0 以下（约 −0.018）→ 落回 0.0 并清 `side`。
- 关闭/全开后 `fraction` 与 `dragFraction` 都精确等于 0/1（JVM 测试用假 `MonotonicFrameClock` 驱动真实 `Animatable` 验证）。
- 缩放/透明度都只读 `fraction`，因此回弹时两者与弹簧同帧变化；全开时 `scale=0.9`、`alpha=0.8`、上下各留 5%H；关闭时 `scale=1`、`alpha=1`、上下无留白、`side=null`。

## 6. 圆角补片遮罩（Reveal 路径：START 与手机 END，居中缩小下的几何）

问题 7 让 START underlay 容器多出 28dp、由 `RootScreen.historyUnderlay` 在补片里画与抽屉相同的玻璃 + 底栏渐变 + 壁纸延续；END 侧由 `RevealEndCornerBackdrop` 复刻消息索引面板底板。补片原本只在「前景圆角缺口」里可见；现在前景居中缩小后，顶部和底部都会露出根背景，越界拖开时页面与抽屉之间也会露缝——若不处理，补片（壁纸/玻璃/底栏渐变）会在这些位置冒出窄条。

> 本节只适用于 Reveal 路径（START 与手机 END）。平板/宽屏 END 是覆盖层：没有 underlay 补片、没有 `RevealEndCornerBackdrop`、也没有补片遮罩；scrim/面板的几何见 §12。

`revealPoseGeometry` 计算当前帧的纯几何（px）：

| 量 | 公式（LTR START；其余镜像/平移） |
| --- | --- |
| 页面横向 | `pageLeft = U·f`（贴边缩放，`U = 抽屉宽`）；`pageRight = pageLeft + s·W`，`s = 1 − 0.10·p` |
| 页面纵向 | `pageTop = (1 − s)·H / 2`（0 → 5%H）；`pageBottom = H − (1 − s)·H / 2`（→ 95%H）；**上下间距对称** |
| 补片横向 | `stripLeft = U − 0.22·U·(1 − f)`（随 underlay 视差）；`stripRight = stripLeft + 28dp` |

`revealStripMaskRects` 返回「补片 ∖ 页面包围盒」的矩形（当前最多 4 个：顶部留白、底部留白、越界拖开时的左/右接缝）。`RevealScaffold` 在 underlay 与前景之间用一个 `matchParentSize` 的 `drawBehind` 把这些矩形刷成 `backdropColor`（根背景色）：

- 页面包围盒内部（含四个圆角缺口所在区域）不动 → 补片继续透过圆角缺口显示，问题 7 的连续性保留；
- 页面外（顶部/底部留白、越界缝隙）→ 干净的根背景（`sidebarBackground` 等），不会出现 28dp 宽的壁纸/渐变尾巴；
- **底部也有 5%H 留白带**：页面底边在 `H − 5%H`，底部两个圆角缺口在页面底边上方 25.2dp 内，仍由补片（与抽屉底栏渐变一致）填充；留白带之外的补片由遮罩刷成根背景；
- 计算在绘制阶段读 `state.fraction`，拖动/回弹只触发重绘，不重组。

边界：

- `f = 1`：顶部与底部各 `5%H` 的留白被遮罩（两条等高的带）；顶部圆角缺口在 `[pageTop, pageTop + 25.2dp]`、底部圆角缺口在 `[pageBottom − 25.2dp, pageBottom]`，都在页面包围盒内 → 不被遮罩，补片照常填充。
- 搜索页 `startFraction = 1`（全宽搜索抽屉）：`U = W`，容器 `W + 28dp` 仅多出屏幕外部分（根 `clipToBounds` 裁掉），内容仍全宽；此时补片在屏幕外，遮罩里外都无影响。`f` 在 (0,1) 拖回搜索页时补片随视差移动，遮罩保证它只在圆角缺口/页面内显示。
- `f < 0`（关到最左还继续拉）：页面整体左移，右侧露根背景；顶/底留白带仍在；补片仍在页面包围盒内，遮罩规则不变。
- `f > 1`（开到最右还继续拉）：页面右移，与抽屉出现 `0.78·U·(f−1)` 的缝（最大约 19dp）；遮罩把补片在这条缝里的部分刷成根背景，圆角内仍保留补片（与上一帧连续）；顶部带仍遮罩。
- END / RTL：用同一 `revealPoseGeometry`（`side`、`ltr` 区分）；测试对 4 种组合 × 11 个 fraction 采样验证「遮罩 == 补片在页面包围盒外的部分」，并断言 `pageTop == H − pageBottom`（垂直居中）对所有 f 成立。

## 7. 右侧「对话大纲」宽度

- `endFraction` 默认值 `.36 → .40`（`RevealEndFraction = .40f`）；`endPart()` 的非有限值兜底也改为 `.40f`。`ChatScreen` 的 `RevealScaffold` 调用没有显式传 `endFraction`（全仓 grep 确认只有默认调用），因此「对话大纲」宽度 = `0.40·W`，比原来多 `0.04·W`（393dp 屏约 15.7dp）。
- 左侧历史抽屉仍由 `startFraction` 决定（通常 `.78`，搜索展开 `1`），不受影响。
- 面板布局、圆角补片（`RevealEndCornerBackdrop` 用 `endWidth` 定位，宽 28dp）与 message index 内容一起按 `endWidth` 伸缩；`RevealGeometryTest` 的 END 覆盖/补片断言同步用 `RevealEndFraction`。
- 平板覆盖层同样使用 `endWidth = 聊天 pane 宽 × 0.40` 作为面板宽度（`revealEndOverlayGeometry`），不额外设最小/最大宽度：800dp 竖屏平板 → 320dp，1280dp 横屏（聊天 pane ≈ 1024dp，左侧常驻侧栏 256dp）→ 约 410dp；聊天 pane 全宽 1280dp → 512dp。手势的 END 行程（`size.width × endPart()`）与面板滑入距离一致。
- 如果以后要换宽度，只改 `RevealEndFraction`（或在调用点显式传 `endFraction`）。

## 8. 命中、无障碍与性能

- **根手势**：`pointerInput` 仍挂在未变换的根 `BoxWithConstraints` 上，16dp 边缘、fling、阈值坐标都在根坐标系，不受前景缩放影响。
- **前景内容**：缩放/平移到 `graphicsLayer`，Compose 的命中测试与 `boundsInRoot` 会应用 layer 变换；输入栏、消息滚动、按钮的视觉与命中一致。居中缩小后输入栏随页面整体缩到 90%，其视觉与点击热区仍一致。
- **关闭层**：`RevealDismissLayer` 是前景的子节点，随页面一起缩放/移动并随 layer alpha 降到 80%（无可见内容），点击页面可见部分仍关闭抽屉；抽屉区域仍可交互。顶部/底部各 `5%H` 露出的根背景带不在关闭层内，点那里不会关闭抽屉（仍可用根手势拖回，或点页面/抽屉内空白处）。这是「不把关闭层挪到 underlay 下方」的取舍——避免点搜索页空白处误关抽屉、避免改变旧行为。
- **平板 END 覆盖层**（§12）：前景的 `RevealDismissLayer` 在 END 覆盖层激活时退出（由覆盖层自己的 scrim 负责关闭），所以 a11y 里始终只有一个 `closeLabel` 节点；scrim 是 `matchParentSize()` 的 scaffold 子节点，只覆盖聊天 pane；面板自身有一个背景点击吸收层（`detectTapGestures {}`），点面板空白处不会穿透到 scrim 误关，条目点击/列表滚动仍由上层内容优先命中。覆盖层打开时 `yieldAt` 不再否决关闭拖拽（聊天输入栏在 scrim 之下，拖面板/任意处右滑都能收回大纲）；关闭状态下的打开手势仍受 `yieldAt` 保护。`LaunchedEffect(endOutlineOverlay)` 在旋转/分屏跨过 600dp 断点时先 `reveal.close()`，避免半途从 Reveal 表现跳成覆盖层。
- **a11y**：`RevealForegroundPage` 在揭示时 `clearAndSetSemantics {}`，underlay 隐藏时 `hideFromAccessibility()`；补片/遮罩没有语义节点；`closeLabel` 仍在关闭层。代码未新增/删除可访问性语义。
- **性能**：没有新增每帧重组——`fraction` 只在前景 `graphicsLayer`、遮罩 `drawBehind` 与 underlay 的 layer/draw 读取（draw/layer 阶段）；`side` 的读取沿用原来的挂载条件。动画由 `Animatable` 的 spring 驱动，与旧版同一条路径；遮罩是最多 3 个 `drawRect`。前景 `alpha < 1` 可能引入离屏合成，见 §2 性能提示。
- **覆盖层性能**：面板在 `prepared` 后预热挂载（离屏、alpha 0、清空语义），首次打开不冷组合；滑动/回弹只改 `graphicsLayer.translationX` 与 scrim 的 `drawBehind` alpha，不重组聊天页；聊天页在覆盖层打开期间完全没有 scale/alpha/clip/translation——没有离屏合成，也没有体积重绘。面板只有一个带投影/圆角裁剪的 layer。

## 9. 边界情况清单

| 场景 | 行为 |
| --- | --- |
| 拖动 0 → 1 | 线性平移 + 线性缩放 + 线性降透明（p 线性）；以页面中心为锚，顶边 0→5%H、底边 0→5%H（上下对称）；alpha 1→0.8；圆角补片随视差移动并继续填角 |
| 松手开（≥.25 或 fling 正向） | 欠阻尼弹簧冲过 1.0 约 2.5% 位移后精确落 1；scale/alpha 在越界期间钳在 0.9/0.8；越界只体现在平移/遮罩接缝 |
| 松手关（<.25 或 fling 反向） | 弹簧到 0，可能短暂 <0（页面略向左/右弹），精确落 0 并清 `side`；alpha 精确回 1 |
| 越界开（>1） | 视觉 fraction 上限 1.08；反向拖立即回卷；松手弹回 1 |
| 越界关（<0） | 视觉 fraction 下限 −0.08；松手弹回 0；期间缩放/透明度保持 100%/1.0 |
| 回弹中再抓 | `dragFraction = inverse(fraction)`，首帧拖动连续、无跳变；旧弹簧被取消 |
| 手势取消 | `revealReleaseOpen(!released)` 返回 `initialOpen`，从当前（可能越界）位置弹回起始态 |
| 搜索展开 / 从搜索结果左缘滑回搜索页 | `startFraction=1`：`base=W`、内容全宽；容器多出的 28dp 被根裁掉；补片不进入可见区；遮罩在拖回过程中按包围盒规则处理 |
| 右侧消息索引（END）— 手机窄屏（窗口 <600dp） | Reveal 路径：默认 `.40`；尾部补片/遮罩、顶/底对称留白；聊天页 90%/80% 居中缩小；面板布局宽度 = `0.40·W` |
| 右侧消息索引（END）— 平板/宽屏（窗口 ≥600dp） | **覆盖层**（§12）：聊天页恒等（scale 1 / alpha 1 / translation 0 / 无圆角裁剪与投影）；面板宽 `0.40·聊天pane`，从物理终点侧滑入，单层 12dp 投影 + 28dp 内侧圆角 + 1dp rim；scrim 只覆盖聊天 pane（0→34% 跟手）；拖拽/点击 scrim/返回/选条目关闭；越界时面板与 scrim 钳在两端 |
| RTL | 平移、缩放原点 X、补片左右、遮罩几何全部镜像（测试覆盖 4 种 side × ltr 组合） |
| 宽屏（≥600dp） | 常驻左侧栏不由 `RevealScaffold` 负责（RootScreen `RootWideSidebarContent` + 共享壁纸，未改）；START 不走 reveal（`historyUnderlay = null`）；START 在竖屏平板（RootScreen 仍按窄屏布局）保持原 Reveal 动效；END 走覆盖层 |
| 输入栏/面板/键盘打开时揭示 | `yieldAt` 未改；输入栏仍在页面内随页面缩放（居中缩小）；`navigationBarsPadding()/imePadding()` 未改 |
| 多选底栏/换主题/旋转/动态字号 | 不影响 `fraction` 状态；`selectionMode` 仅影响 `RootScreen` 补片渐变高度（未改） |

## 10. 测试

`app/src/test/java/com/simplechat/app/ui/chat/RevealGeometryTest.kt`（37 项，全部纯 JVM，无 Robolectric/设备）：

- 问题 7 回归：28dp 圆角/补片宽度、容器 = base+corner、视差基宽、搜索全宽、overhang 上下界。
- 变换：`revealForegroundScale`（0→1、1→0.90、.5→.95、越界钳制、连续单调）；`revealForegroundAlpha`（0→1、.25→.95、.5→.90、.75→.85、1→0.80；越界钳在 [0.8,1]；连续单调、1:1 跟 fraction、NaN/Inf 安全）；`RevealForegroundOriginY = 0.5`（居中）；`revealForegroundOriginX` 的 4 种 side/RTL 组合。
- 几何：`revealPoseGeometry` 在 START/END/RTL 全开时贴边（横向）、`pageTop = 5%H`、`pageBottom = 95%H`、补片位置；`top and bottom gaps stay symmetric at every fraction and side`（4 组合 × 11 个 fraction：上下间距相等、页面中心恒为 H/2、高度 = s·H、越界不破坏对称）；START/END/RTL 圆角缺口在 0..1 每 0.001 的覆盖（按缩放后圆角 0.9r）；遮罩 = 补片在页面包围盒外的部分（4 组合 × 11 个 fraction × 网格采样）；`f=1` 有顶/底两条各 5%H 的等高遮罩带、上下圆角缺口均不被遮。
- 大纲宽度：`.40`、比 `.36` 宽 `0.04W`、END 几何使用新宽度、START 抽屉宽度不变。
- 橡皮筋：区间内恒等、越界初始 ~30%、上限 8%、连续单调、逆函数往返（含饱和尾部 round-trip）、`dragFraction` 无粘滞。
- 释放规则：`.25` 阈值、fling（≥800dp 按方向）、取消手势回到起始、越界 release。
- 弹簧：ζ ∈ [0.72, 0.82]、k=400、理论超调 1%–5%。
- `RevealState`（真实 `Animatable` + 假 `MonotonicFrameClock`）：开弹簧越过 1 后精确落 1，且 alpha 随之从 0.94 单调到 0.80（越界期间保持 0.80）；越界开 alpha 立即 0.80 并弹回 1；关弹簧回弹到 <0 后精确落 0 并清 `side/target`，alpha 单调回 1.00；取消手势回到起始；`reset()` 清 `fraction/dragFraction`；回弹中再抓连续且旧动画不再推进。
- **平板 END 覆盖层（8 项）**：`END becomes an overlay from 600dp window width and phones keep the reveal`（599→false、600→true 边界）；`tablet END keeps the chat page completely stationary at every fraction`（END + endOverlay 在 -0.075..1.075 每档 × LTR/RTL：`transforms=false`、scale=1、alpha=1、fraction=0、translationX=0；null side 同样恒等）；`phone END still uses the reveal motion and tablet START keeps it too`（手机 END 仍 1−.1f / 1−.2f / −W·.4·f；START 在两种 endOverlay 下仍缩放/透明/位移；`revealTransformsPage` 矩阵）；`tablet END panel slides in from the end edge and rests flush at fully open`（面板宽 = pane·.40、LTR rest [W−pw,W] / closed [W,W+pw]、RTL 镜像、.5 半程、越界钳在两端、0..1 单调且始终贴边、不同 pane 宽度与奇数宽度）；`END overlay scrim covers only the chat pane and fades with the drag`（scrim=[0,pane] 恒定、0→.17→.34、越界钳制、单调、不覆盖 pane 之外）；`END overlay is layered above the chat page with rounded leading corners and one shadow`（`ScrimZ>0`、`PanelZ>ScrimZ`、28dp 圆角、12dp 单层投影、仅平板 END 恒等）；`tablet END drag drags the panel out, and closing by drag or back lands exactly closed`（拖到 .5 面板半程、松手弹到 1 并贴边、拖回 .2 松手 < .25 关闭、`close()`/返回路径滑出并精确落 0、全程聊天页恒等）；`tablet END overdrag follows the rubber band in state while panel and scrim clamp at the edges`（>1 / <0 越界 state 仍在 ±8% 内、面板/scrim 钳在两端、松手精确回 1/0、聊天页恒等）。

运行：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:compileDebugKotlin
.\gradlew.bat :android-app:testDebugUnitTest --tests "com.simplechat.app.ui.chat.RevealGeometryTest"
```

并行代理改主代码时若遇 `compileDebugKotlin` 失败，先确认错误是否来自其他人的文件；等其稳定后重跑即可（不要 clean）。

## 11. 已知限制 / 后续

1. **横向贴边**：当前缩放原点 X 不是页面中心（见 §2 备注）。若产品希望两轴完全居中，改 `revealForegroundOriginX` 为 `.5f` 并复核问题 7 的圆角补片观感/遮罩。
2. **顶/底留白**：居中缩小 90% 天然在顶部与底部各留 5%H 根背景（不是「空」的未绘制区域——是 scaffold 的 `backdropColor`，遮罩也刷同色）。聊天壁纸画在前景内容里、随页面一起缩小，所以两条留白是侧栏底色（浅色 `#F5F6F8` / 深色 `#151517`）而不是壁纸；遮罩保证不会在这里透出抽屉的壁纸/玻璃/底栏渐变窄条。若产品希望留白显示聊天壁纸，需要让 ChatScreen 把壁纸也画到 scaffold 根背景（超出本任务文件范围）。
3. **关闭层不覆盖顶/底留白**：点击顶部或底部 5%H 露出的根背景不会关闭抽屉（见 §8）。若想「点外部关闭」，需要把关闭层移到 underlay 下方并接受搜索页空白处也会关闭的副作用，属于行为变更，未做。
4. **前景 alpha 的合成成本**：整个前景 layer alpha < 1 可能触发离屏合成，见 §2 性能提示；这是「上面所有内容一起降到 80%」的直接实现。
   - 另：页面左缘 28dp 与抽屉补片（`RevealUnderlayOverhang`）重叠；80% 不透明时这部分会透出 20% 的补片颜色。默认不透明面板下补片玻璃色 = 根背景色（`sidebarBackground`），无可见差别；只在「半透明面板 + 壁纸」时可能看到页面左缘一条很淡的 28dp 过渡/底栏渐变（20% 权重）。补片是问题 7 圆角连续性的实现细节，若将来要消除这条淡带，需要让 RootScreen 只在圆角缺口处绘制补片（超出本任务文件范围）。
5. **END 补片**仍复刻 `ChatMessageIndexPanel` 的底板（`pageColor + floatingGlassBackground(backdropColor, MESSAGE_INDEX, source=null)`）；若替换 end 槽位内容/改面板底板需同步。
6. **补片宽度固定 28dp**（= 圆角半径）；圆角随页面缩为 25.2dp，尚有 2.8dp 余量；若以后圆角/缩放比例改动，`RevealUnderlayOverhang` 与 `revealCornerOverhangPx` 的覆盖证明仍成立（取圆角最大值）。
7. **a11y 焦点**：缩放/alpha 只作用于 `graphicsLayer`，不会改变语义树；揭示时前景整棵子树被 `clearAndSetSemantics {}`，与旧版一致。
8. **手势中断的极端情况**：若在 fling 速度极大时释放，`Animatable` 弹簧从当前 fraction 以初速 0 起步（与原实现一致，不继承手势速度），回弹视觉可能比惯性略慢；保持既有行为，未引入 Velocity 到 spring 的传递。
9. **导航栏**：居中缩小后页面底边在 `=H − 5%H`，底部有 5%H 的根背景留白；若在导航栏区域看到截断/错位，先检查导航栏 scrim / 输入栏底部 padding / SystemBars，本次未改那些文件。
10. **平板 END 覆盖层的宽度**：与手机一致取聊天 pane 的 40%（未加最小/最大宽度）。在超大平板（例如聊天 pane 全宽 1600dp）上会是 640dp 宽；若产品觉得过宽，可在 `revealEndOverlayGeometry` 里加 `coerceIn(min, max)`，同时把根手势的 END 行程（`width = size.width * endPart()`）改成同一个宽度，避免手指行程与面板位移不一致（测试需同步）。
11. **平板 END 覆盖层的越界**：`p` 被钳制，面板在 fraction ≥ 1 时贴边、≤ 0 时完全离屏，所以越界的橡皮筋只在 `RevealState.fraction`/`dragFraction` 里存在，视觉上不产生「再拉出一点」的位移（避免屏幕右缘露出缝）；松手后弹簧仍精确落 0/1。手机 END/START 的越界视觉不变。
12. **平板覆盖层的 scrim 只到聊天 pane 边界**：宽屏布局下 RootScreen 的 `Row` 还有水平安全区 padding（`windowInsetsPadding(safeDrawing.only(Horizontal))`），聊天 pane 右缘可能不等于物理屏幕右缘（刘海/挖孔横屏）；scrim 与面板以 pane 为边界，安全区条带保持原样（RootScreen 的布局行为，未改）。
13. **旋转/分屏跨过 600dp 断点**：`ChatScreen` 的 `LaunchedEffect(endOutlineOverlay)` 会在断点变化时先 `reveal.close()`（若当时正打开 END），避免页面在 Reveal 变换与覆盖层恒等之间瞬间跳变；START 的跨断点关闭仍由 RootScreen 负责。

## 12. 平板/宽屏：END 对话大纲覆盖层（task-26）

用户平板响应式要求：「注意平板下的壁纸是能延伸到侧边栏的，右侧边栏（对话大纲）变为聊天界面不动，在上一级盖上来」。

### 12.1 判定

- `RevealOverlayEndMinWidthDp = 600`；`revealEndOverlayForWindowWidth(windowWidthDp) = windowWidthDp >= 600`。
- `ChatScreen` 用 `LocalConfiguration.current.screenWidthDp`（**窗口**宽度，与 RootScreen 的 `wideChatLayout`/安全区/阅读列断点同源）计算 `endOutlineOverlay`，作为 `endOverlay` 传给 `RevealScaffold`。用窗口宽度而不是聊天 pane 宽度：宽屏布局下左侧常驻侧栏出现/收起（256dp）不会改变判定。不需要 RootScreen 传参。
- 结果：窗口 < 600dp（手机/窄窗）→ END 走 Reveal（scale .90、alpha .80、居中缩小、位移、圆角补片等，全部同 §2–§6）；窗口 ≥ 600dp → END 走覆盖层（本节）。**START 永远不受该开关影响**：宽屏布局下它由 RootScreen 的常驻侧栏负责，竖屏平板若 RootScreen 按窄屏布局则仍走原 Reveal 动效。

### 12.2 聊天页：恒等不动

`RevealScaffold` 的前景 layer 现在通过纯函数 `revealPageMotion(side, fraction, endOverlay)` / `revealPageTranslationXPx(...)` 取运动：

- `revealTransformsPage(side, endOverlay) = side != null && !(endOverlay && side == END)`；
- 平板 END：`transforms = false` → 有效 fraction 0 → `scaleX = scaleY = 1`、`alpha = 1`、`translationX = 0`、`translationY = 0`、`transformOrigin` 无效、`shape/clip` 关闭（不切圆角）、hairline 不画、shadowElevation 0。聊天页的内容、壁纸、输入栏、hit 区域与原位完全一致——**在 scrim/面板下面完全没动**。
- 手机 END / 任意 START：`transforms = true`，与 §2 完全相同（缩放 1−.10·p、alpha 1−.20·p、居中缩小、抽屉/大纲边贴边、位移用原始 fraction、圆角裁剪/hairline/投影）。
- 恒等也覆盖边界：`side == null` 或残留 fraction 时按 0 处理；平板 END 的越界（fraction<0 或 >1）也不改变页面。

### 12.3 面板几何

`revealEndOverlayGeometry(fraction, paneWidthPx, endFraction = .40, ltr)`（本 scaffold = 聊天 pane，`W = paneWidthPx`）：

```
p          = clamp(fraction, 0, 1)
panelWidth = W · .40
slide      = (1 − p) · panelWidth
LTR: restLeft = W − panelWidth;  panelLeft = restLeft + slide   // closed: panelLeft = W
RTL: restLeft = 0;               panelLeft = restLeft − slide   // closed: panelRight = 0
panelRight = panelLeft + panelWidth
```

- 全开 `p = 1`：面板 `[W − panelWidth, W]`（LTR）/ `[0, panelWidth]`（RTL），紧贴 pane 的物理终点边；手机端同一 `endFraction` 宽度规则在平板上复用：聊天 pane 800dp→320dp、1280dp→512dp，都按 40% 缩放（测试覆盖 800dp 竖屏 320dp、1280dp pane 512dp 及奇数宽度）。
- 关闭 `p = 0`：面板整块在 pane 外（LTR `[W, W+pw]`、RTL `[−pw, 0]`），根 `clipToBounds()` 裁掉，不会滑到屏幕外还盖住别的东西；alpha 0。
- 滑动/回弹：`translationX = panelLeft − restLeft = ±slide`，每帧只改这一个 layer 的平移；回弹/关闭时反向滑出。
- 越界：`p` 钳制 → 面板在两端停住（贴边/离屏），不会在屏幕边缘拉出缝（见 §11-11）。
- 面板宽度 = `endWidth = 聊天 pane 宽 × .40`，与根手势的 END 行程 `size.width × endPart()` 相同；`endOverlay` 下仍尊重 `canEnd`/`end != null`。

### 12.4 面板样式（玻璃/圆角/单层投影）

`RevealEndOverlayPanel` 在 `end` 内容（`ChatMessageIndexPanel`）外层加**一个** `graphicsLayer`：

- `shape = RoundedCornerShape(topStart = 28dp, bottomStart = 28dp)` + `clip = true`：朝向聊天的一侧（LTR 左缘 / RTL 右缘，`start` 随布局方向镜像）28dp 圆角，另一侧贴屏幕右边/左边直角；面板保持全高（内容仍由 `ChatMessageIndexPanel` 画 `pageBackground` + `floatingGlassBackground(MESSAGE_INDEX)`，`statusBarsPadding/navigationBarsPadding` 不变）。
- `shadowElevation = 12dp`（`RevealEndOverlayShadow`）+ `ambientShadowColor = .15` 黑 / `spotShadowColor = .35` 黑（与前景 sheet 同一组颜色）——**单层**投影；`clip = true` 保证阴影只在面板外轮廓外。
- 1dp rim（`sheetRim`，随 pageColor 亮度取黑 .10 / 白 .12）只画在圆角内侧边：`drawRoundRect` 的 outline 向贴屏幕边的一侧多画一个半径（LTR `[0, w+r]`、RTL `[−r, w]`），多出的圆角被 layer 形状裁掉，于是左右两端的圆角/描边落在聊天一侧，屏幕边一侧不出现多余描边。
- 隐藏状态（预热完成但未打开）：`translationX` 整块离屏、`alpha = 0`、`clearAndSetSemantics {}`、shadowElevation 0；不参与命中/语义，但内容已组合好，首次打开不冷启动。
- 面板内背景点击吸收：`Box(matchParentSize().pointerInput { detectTapGestures { } })` 垫在内容下面（最后一个子项之前），点面板空白/空态文案不会穿透到 scrim 误关；条目点击/列表滚动仍优先命中。

### 12.5 scrim 与遮罩范围

- `RevealEndOverlayScrim` 仅当 `side == END` 时挂载，是 scaffold 根 `BoxWithConstraints` 的 `matchParentSize()` 子节点：覆盖范围恒为聊天 pane `[0, W] × [0, H]`（`revealEndOverlayGeometry.scrimLeft/Right = 0 / paneWidth`），位于前景之上、面板之下（`zIndex = RevealEndOverlayScrimZ = 1`；面板 `RevealEndOverlayPanelZ = 2`；前景/underlay 默认 z=0）。
- 宽屏布局下，左侧常驻侧栏 + 它的壁纸切片是 `RootWideSidebarContent`，位于 ChatScreen/RevealScaffold 之外的 Row 兄弟节点：scrim/面板都被 `clipToBounds()` 关在聊天 pane 内，**不会盖到左侧侧栏和它的壁纸**；共享壁纸在聊天 pane 内的那一段会被 scrim 正常压暗（它就是「聊天区域」），两段壁纸在 pane 边界仍然画面连续（RootScreen 既有 `rowWidth/leftSafeInset` 共享适配逻辑未改）。
- 遮罩颜色 `Color.Black`，强度 `RevealEndOverlayScrimStrength = .34`（与 RootScreen 设置/收藏页 overlay 的 `.34f` 一致）：`alpha = .34 · p`，0 → 17% → 34%，跟手逐帧（`drawBehind` 只读 fraction），越界钳制在 [0, .34]。没有独立淡入动画。
- 点击 scrim（= 点聊天区域任意非面板处）→ `state.close()`；scrim 带 `onClickLabel = contentDescription = closeLabel`，是 END 覆盖层唯一的关闭语义节点（前景的 `RevealDismissLayer` 在 `endOverlay && side == END` 时退出）。

### 12.6 层级、手势与关闭路径

- 绘制顺序（自下而上）：START underlay（z=0，此时 inactive/离屏）→ 隐藏的 END 手机 underlay 不参与（overlay 下不组合）→ 补片遮罩不参与（overlay END 时跳过）→ 聊天页前景（z=0，恒等）→ scrim（z=1）→ 大纲面板（z=2）。没有 root backdrop 侧条、没有底部留白问题——聊天页从未离开原位，面板/遮罩都在它上面。
- 打开：右侧向左滑动（沿用根手势：16dp 边缘让位、1.15× 斜向阈值、`yieldAt` 输入栏/横向滚动区保护、`canDrag`）→ 同一个 `RevealState` 的 fraction / 橡皮筋 / `.25` 阈值 / 800dp fling；面板随手指滑入、scrim 随手指变暗；松手弹簧（ζ=.76, k=400）回弹并精确落 1。
- 拖动关闭：在面板（任何位置，包括覆盖在聊天输入栏上的区域——覆盖层打开时 `yieldAt` 不再否决）或 scrim 上向右拖 → fraction 1→0，面板滑出、scrim 变淡；松手低于 `.25` 或反向 fling → 弹簧落 0 并清 `side/target`。手机/START 的 `yieldAt` 行为不变。
- 点击 scrim / 点聊天区域 → `state::close()`；系统返回 → `RevealEndBackHandler`（`target == END` → `reveal.close()`）；选中条目 → `ChatMessageIndexPanel` 的 `onClose`（→ `reveal.close()`）后按行 key 滚动聊天列表并 `onScrolledAwayFromBottom` —— 全部沿用原有回调与语义；关闭动画滑出后 `side == null`，scrim 卸载、面板离屏隐藏、聊天页一直是恒等状态，无恢复跳变。
- 打开时前景聊天页的 a11y 子树继续被 `RevealForegroundPage` 的 `clearAndSetSemantics {}` 清掉；面板/条目/scrim 语义正常。`onDragCaptured`（开合拖拽起手）仍会收起输入面板/键盘。
- 左侧常驻侧栏在宽屏下不被 scrim 遮挡、保持可点：若用户在「对话大纲」打开期间从左侧栏切换/新建了会话，`ChatScreen` 的 `LaunchedEffect(vm.currentConversationId)` 会 `reveal.close()` 收起覆盖层（避免大纲盖着新会话停在上一级）；手机 END 打开时侧栏不可达、点大纲条目只滚动当前会话，不会触发。
- `.25` 阈值、800dp fling、16dp 边缘、每帧 `consume()`、取消手势回起始、`reset()`、`open()`/`close()` 语义全部未改。

### 12.7 断点切换

`ChatScreen` 里 `LaunchedEffect(endOutlineOverlay) { if (reveal.side == RevealSide.END) reveal.close() }`：旋转/分屏/折叠屏跨过 600dp 时，若大纲正打开或正在开合，先走 `close()` 弹簧收起，避免同一帧从 Reveal 变换（页面被缩放/平移/变暗）跳成覆盖层（页面恒等）。START 的跨宽屏切换仍由 RootScreen 的 `LaunchedEffect(wideChatLayout)` 处理。

### 12.8 设备验收步骤（lead 用模拟器，`wm size/density`）

```powershell
# 1) 竖屏平板（≈800dp 宽；RootScreen 仍按窄屏布局：START 走 Reveal，无左侧常驻侧栏；
#    END 走覆盖层、覆盖整个聊天区）
adb -s emulator-5554 shell wm size 1600x2560
adb -s emulator-5554 shell wm density 320

# 2) 切换到横屏宽屏（≈1280dp 宽；RootScreen 进入 wideChatLayout：左侧 256dp 常驻侧栏 +
#    与聊天 pane 连续的一张共享壁纸；若侧栏未显示，点顶栏左侧菜单按钮展开）
adb -s emulator-5554 shell wm size 2560x1600

# 打开聊天（建议先设置一张壁纸）→ 从聊天区右半部分向左滑打开「对话大纲」
#   （注意：最右 16dp 是系统返回手势让位区；覆盖在输入栏上的起手仍受 yieldAt 保护；
#    聊天区中部/右侧的空白或消息区域向左滑即可）。打开后截图，逐项检查：
#   ① 聊天页内容位置/大小/亮度与滑动前完全一致（scale=1、alpha=1、不位移、无圆角裁剪/投影）；
#   ② 大纲面板自右侧滑入，内侧（朝聊天一侧）28dp 圆角 + 单层 12dp 投影 + 1dp rim + 玻璃底；
#   ③ 横屏：左侧常驻侧栏与它的壁纸不被 scrim 覆盖；scrim 只压暗聊天 pane，壁纸在 pane 边界连续；
#      scrim 外（左侧栏）仍可点：点另一个会话应会把覆盖层收起并切过去；
#   ④ 拖动面板任意位置向右可跟手滑出并关闭（松手 <25% 或反向 fling 关；≥25% 弹回）；
#   ⑤ 点聊天区域（scrim）关闭；系统返回键关闭；点大纲条目 → 面板滑出 + 聊天列表滚到对应消息；
#   ⑥ 竖屏 800dp：无左侧常驻侧栏；START 抽屉仍为原 Reveal（缩放/透明/居中缩小）不回归。

# 3) 恢复并确认：
adb -s emulator-5554 shell wm size reset
adb -s emulator-5554 shell wm density reset
adb -s emulator-5554 shell wm size      # 应显示 Physical size / Override size 已清空
adb -s emulator-5554 shell wm density   # 应显示 Physical density / Override density 已清空
```

手机窄屏回归：同一 APK 在默认尺寸（<600dp）下 END 仍是 90% 缩放 / 80% alpha / 居中缩小的 Reveal 动效（面板在聊天页下面、聊天页圆角 + 补片）；START 抽屉、搜索全宽、右侧补片/圆角、宽屏常驻侧栏/共享壁纸都不变。
