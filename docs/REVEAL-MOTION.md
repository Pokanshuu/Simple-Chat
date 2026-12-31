# 侧滑揭示手势动效（RevealScaffold）

对应用户需求：

- 第 3 项：「对话界面滑动的时候，加个缩小的下沉效果（缩小到 90% 差不多了），并加入一定的阻尼和超界回弹，并略微增大对话大纲的宽度」。
- 追加 ①：「对话界面下沉的同时，降低上面所有内容的不透明度到 80%，过渡跟手」。
- 追加 ②：「对话界面的下沉是居中缩小不是下移」——最终口径：**居中缩小**（`originY = 0.5`，上下各收 5%H，`translationY = 0`）。此前曾为解决导航栏截断把纵向锚点试成底部贴底（`originY = 1.0`），但那是把「下沉」做成了单向下移，用户明确否定，现行实现改回居中缩小。
- 追加 ③（2026-12-31 Round 7）：「侧滑时不再进行不透明变化，改为叠加半透明遮罩」——前景 `alpha` 恒为 1；改为在聊天页内叠加半透明遮罩（0 → 20%，跟手、越界钳制）。**Round 10 按用户反馈修正颜色：浅色/白天为白色遮罩，深色/黑夜为黑色遮罩**（按页面亮度选色，见 §2）。
- 追加 ④（2026-12-31 Round 7）：「居中缩小，底部又露馅了，能不能改的时候改完整」——居中缩小后上下各 5%H 的带不再露侧栏/根底色；`ChatScreen` 传入 `bandBackdrop`，在页面横向范围内用**聊天页自己的背景/壁纸**重绘上下带（无壁纸时填 `pageColor`）。见 §6.1。
- 追加 ⑤（2026-12-31 Round 10）：用户问「上下多出来的是什么？」并指出「白天模式下应当是白色遮罩，黑夜是黑遮罩」。上下两条是居中缩小各收 5%H 的带（`bandBackdrop` 用页面背景/壁纸补的带）；之前遮罩一律黑色，浅色模式下把白页和带压成灰色，看起来像多出的灰条。现在遮罩随主题：浅色页用白色、深色页用黑色，上下带叠同色同强度的遮罩，浅色下与白页/白底融在一起，不再是灰条；深色下与深色页一致。
- 追加 ⑥（2026-12-31 Round 10）：用户反馈搜索页「左边缺了一块右边多出来了一块」。全宽搜索时 underlay 容器比屏幕宽 28dp，Compose 把超宽子项居中，导致整页左移 14dp、右侧露出 14dp 底层背景。现在 slot 只上报屏幕内宽度，页面固定在 x=0、内容保持全宽，补片落在屏幕外；见 §6.2。
- 平板响应式补充（task-26）：「注意平板下的壁纸是能延伸到侧边栏的，右侧边栏（对话大纲）变为聊天界面不动，在上一级盖上来」。→ 平板/宽屏（窗口 ≥600dp）的 END 大纲改为**覆盖层**，聊天页恒等不动；手机窄屏保留下面的 Reveal 动效。详见 §12。

对应代码与测试：

- `app/src/main/java/com/simplechat/app/ui/chat/RevealScaffold.kt`
- `app/src/test/java/com/simplechat/app/ui/chat/RevealGeometryTest.kt`（39 项纯 JVM 测试）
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
- 顶部与底部各出现 5%H 的带；`revealStripMaskRects` 先用根底色盖掉 underlay 补片，再由 `bandBackdrop` 在页面横向范围内重绘成聊天页背景/壁纸（§6.1），**不再露侧栏底色**；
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

## 2. 前景「居中缩小 + 遮罩」（Reveal 路径：START 与手机 END）

在 `RevealScaffold` 的前景 `graphicsLayer` 上：

> 本节（以及 §6 的补片几何）描述的是 **Reveal 路径**：START（所有宽度）与**手机窄屏**（窗口 < 600dp）的 END。平板/宽屏的 END 大纲改为覆盖层——聊天页恒等不动（scale 1 / alpha 1 / 无位移 / 无圆角裁剪）、大纲从右侧盖上来——见 §12。

```
p            = clamp(fraction, 0, 1)                       // revealTransformProgress
scaleX       = scaleY = 1 − 0.10 · p                       // 1.00 → 0.90
alpha        = 1.0                                         // 不再改变前景不透明度
scrimAlpha   = 0.20 · p                                    // 0 → 0.20（页内；浅色白 / 深色黑）
translationY = 0                                           // 没有向下平移
translationX = START:  W · startFraction · fraction · sign  // 原逻辑不变（用原始 fraction，越界也有位移）
               END:   −W · endFraction   · fraction · sign
transformOrigin = (originX, 0.5)                           // 纵向居中
```

- **下沉 = 居中的纵向缩小**：缩放原点 Y = `0.5`（页面中心），所以全开时页面中心仍在 `H/2`，上下各收 `5%H`（852dp 屏上下各约 42.6dp）。**没有 `translationY`，不是整页下移。**
- **横向原点钉在贴着抽屉的那条边**（`revealForegroundOriginX`）：START → 物理起点（LTR 左 / RTL 右），END → 物理终点（LTR 右 / RTL 左）。页面缩小后贴抽屉的那条边仍在抽屉/大纲边缘上，不会产生 `0.05W≈20dp` 的缝，问题 7 的 28dp 圆角补片继续无缝填角（`revealCornerOverhangPx` 的覆盖证明仍成立；圆角随页面缩为 `0.9·28dp = 25.2dp`，28dp 补片更宽裕）。
- **半透明遮罩跟手、颜色随主题**：前景 `alpha` 恒为 1；`scrimAlpha = 0.20·p` 是 `fraction` 的纯函数，与缩放共用同一个 `p`：拖动逐帧跟手、松手跟同一条回弹 spring，无独立动画/延迟；越界被 `p` 钳制在 `[0, 0.20]`。遮罩颜色由 `revealScrimColor(pageLight)` 决定：**浅色页（`pageColor.luminance() > .5f`）用 `Color.White`，深色页用 `Color.Black`**，即白天白色遮罩、黑夜黑色遮罩。它在前景 layer 的 `drawWithContent` 内、内容/壁纸之上、hairline 之下绘制，被同一 `clip` 裁成圆角——只覆盖聊天页，**不盖抽屉/underlay、系统栏或输入法**。浅色下页面被提亮/洗白，深色下被压暗。
- 缩放**不改变内容布局**：`content` 仍以全尺寸测量，只是 `graphicsLayer` 的 scale/translation 变化；圆角裁剪（`shape`/`clip`）、1dp hairline、12dp 阴影（`fraction > .995` 时）都跟随同一 layer。遮罩在内容之上、rim 之下，所以圆角仍由 rim 勾出。
- 关闭（`side == null` 或 `fraction == 0`）回到 100% / alpha 1 / 遮罩 0 / 零位移。

备注：如果以后希望横轴也「完全居中」（`originX = .5`），只需把 `revealForegroundOriginX` 改为返回 `.5f`；届时页面与抽屉之间会出现 `0.05W` 的接缝（由 `revealStripMaskRects` 的遮罩保证接缝显示根背景），圆角缺口也不再贴着抽屉，需同时调整问题 7 的补片语义。当前实现是「横向贴边 + 纵向居中」。

性能提示：遮罩是一次 `drawRect`，不再让整个前景 layer 走 `alpha < 1` 的离屏透明度合成，理论上比旧淡出路径更省；但仍保留原有 `graphicsLayer` 做缩放与圆角裁剪。若真机 reveal 性能有回退，优先用 Perfetto 对比「缩放+裁剪+drawRect 遮罩」与额外离屏合成的帧耗时（见 §11）。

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
- 越界时前景的 `translationX`/补片视差仍用原始 `fraction`（0.079 的位移会真实多滑出约 24dp，再被遮罩整理成干净的根背景）；scale 与 scrim 被 `p` 钳制：不放大过 100%、不缩过 90%、遮罩不超过 20%。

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
- 缩放与遮罩都只读 `fraction`，因此回弹时两者与弹簧同帧变化；全开时 `scale=0.9`、`alpha=1`、`scrim=0.20`、上下各留 5%H（带由 `bandBackdrop` 补成页面背景/壁纸）；关闭时 `scale=1`、`alpha=1`、`scrim=0`、上下无留白、`side=null`。

## 6. 圆角补片遮罩（Reveal 路径：START 与手机 END，居中缩小下的几何）

问题 7 让 START underlay 容器多出 28dp、由 `RootScreen.historyUnderlay` 在补片里画与抽屉相同的玻璃 + 底栏渐变 + 壁纸延续；END 侧由 `RevealEndCornerBackdrop` 复刻消息索引面板底板。补片原本只在「前景圆角缺口」里可见；现在前景居中缩小后，顶部和底部出现 5%H 的带，越界拖开时页面与抽屉之间也会露缝——若不处理，补片（壁纸/玻璃/底栏渐变）会在这些位置冒出窄条。遮罩先把带刷成根底色，随后 `bandBackdrop` 再把顶部/底部带重绘成聊天页自己的背景/壁纸（§6.1），因此底部不再露馅。

> 本节只适用于 Reveal 路径（START 与手机 END）。平板/宽屏 END 是覆盖层：没有 underlay 补片、没有 `RevealEndCornerBackdrop`、也没有补片遮罩；scrim/面板的几何见 §12。

`revealPoseGeometry` 计算当前帧的纯几何（px）：

| 量 | 公式（LTR START；其余镜像/平移） |
| --- | --- |
| 页面横向 | `pageLeft = U·f`（贴边缩放，`U = 抽屉宽`）；`pageRight = pageLeft + s·W`，`s = 1 − 0.10·p` |
| 页面纵向 | `pageTop = (1 − s)·H / 2`（0 → 5%H）；`pageBottom = H − (1 − s)·H / 2`（→ 95%H）；**上下间距对称** |
| 补片横向 | `stripLeft = U − 0.22·U·(1 − f)`（随 underlay 视差）；`stripRight = stripLeft + 28dp` |

`revealStripMaskRects` 返回「补片 ∖ 页面包围盒」的矩形（当前最多 4 个：顶部带、底部带、越界拖开时的左/右接缝）。`RevealScaffold` 在 underlay 与前景之间用一个 `matchParentSize` 的 `drawBehind` 先把这些矩形刷成 `backdropColor`（根背景色）：

- 页面包围盒内部（含四个圆角缺口所在区域）不动 → 补片继续透过圆角缺口显示，问题 7 的连续性保留；
- 页面外（顶部/底部带、越界缝隙）→ 先盖成干净的根背景，不会出现 28dp 宽的壁纸/渐变尾巴；
- **底部也有 5%H 带**：页面底边在 `H − 5%H`，底部两个圆角缺口在页面底边上方 25.2dp 内，仍由补片（与抽屉底栏渐变一致）填充；带之外的补片由遮罩刷成根背景；
- 计算在绘制阶段读 `state.fraction`，拖动/回弹只触发重绘，不重组。

### 6.1 上下带用聊天页背景/壁纸补齐（Round 7 修订）

只把带刷成根底色会让居中缩小在**底部（和顶部）露馅**——出现一条侧栏底色。现行实现再加一层：`ChatScreen` 把同一份页面背景/壁纸（`wallpaperBitmap`、`wallpaper`、`wallpaperFrameWidthPx/LeftPx`、`pageColor`）封装成 `bandBackdrop: DrawScope.(Rect) -> Unit` 传给 `RevealScaffold`：

- `revealPageBandRects(pose, screenWidth, screenHeight)` 计算当前帧的顶部/底部带，范围仅限**页面横向可见区间** `[clamp(pageLeft), clamp(pageRight)]`（不包含侧缝、不画出屏幕）；
- `RevealScaffold` 在补片遮罩**之后**、前景页**之前**挂一层 `matchParentSize().drawBehind`，只读 `state.fraction` 重绘这些带；`bandBackdrop(rect)` 内用 `clipRect(rect)` 裁到带内，再画 `pageColor` + 壁纸（无壁纸只画 `pageColor`）；
- 每条带在画完背景后，再叠与前景页相同的**主题遮罩**（颜色 `revealScrimColor`：浅色白/深色黑；强度 `revealForegroundScrimAlpha`），因此页内与上下带始终同色同强度：浅色模式下白页 + 白遮罩与白带融在一起，不再像多出来的灰条；深色模式下一起变暗，不会出现「页面变暗、底部带仍亮」的亮条；
- 壁纸按整窗适配的同一套 `drawWallpaper`/`wallpaperFrame*` 参数绘制，因此与聊天页/宽屏共享壁纸的坐标一致；放大/平移后的前景页本身仍是 90% 并带圆角与投影，上下带只是**同背景的延续**，不再露出侧栏底色；
- 未传 `bandBackdrop` 的调用方/测试仍保留旧的「带=backdropColor」行为；当前 App 的唯一生产调用在 `ChatScreen`。

边界：

- `f = 1`：顶部与底部各 `5%H` 的带先被遮罩，再由 `bandBackdrop` 填成聊天页背景/壁纸；顶部圆角缺口在 `[pageTop, pageTop + 25.2dp]`、底部圆角缺口在 `[pageBottom − 25.2dp, pageBottom]`，都在页面包围盒内 → 不被遮罩，补片照常填充。
- 搜索页 `startFraction = 1`（全宽搜索抽屉）：`U = W`，容器 `W + 28dp` 仅多出屏幕外部分（根 `clipToBounds` 裁掉），内容仍全宽；Round 10 修正超宽子项被居中的问题后，页面固定从 x=0 开始，补片完全在屏幕外，见 §6.2。`f` 在 (0,1) 拖回搜索页时补片随视差移动，遮罩保证它只在圆角缺口/页面内显示。
- `f < 0`（关到最左还继续拉）：页面整体左移，右侧露根背景；顶/底留白带仍在；补片仍在页面包围盒内，遮罩规则不变。
- `f > 1`（开到最右还继续拉）：页面右移，与抽屉出现 `0.78·U·(f−1)` 的缝（最大约 19dp）；遮罩把补片在这条缝里的部分刷成根背景，圆角内仍保留补片（与上一帧连续）；顶部带仍遮罩。
- END / RTL：用同一 `revealPoseGeometry`（`side`、`ltr` 区分）；测试对 4 种组合 × 11 个 fraction 采样验证「遮罩 == 补片在页面包围盒外的部分」，并断言 `pageTop == H − pageBottom`（垂直居中）对所有 f 成立。

### 6.2 全宽搜索页横向对齐（Round 10 修复）

**现象**：搜索页看起来「左边缺了一块、右边多出来一块」——整页左移约 14dp，左侧 16dp 内边距被裁掉（行标题几乎贴屏），右侧露出约 14dp 的底层背景条。修复前截图：`artifacts/nav-results.png`（1080×2160，右缘 x≈1042 起为底层色 `(21,21,23)`，页面底色 `(26,26,28)` 到 x≈1041 止）。

**根因**：搜索把 `startFraction` 动画到 1 后，START underlay 容器宽度 = `W + RevealUnderlayOverhang`（`1080 + 77 = 1157px`，大于屏幕 1080px）。Compose 的 `Box` 在子项宽度超过父级时仍会按“剩余空间”居中（即使写了 `Alignment.CenterStart`）：slot 被放在 `x = (1080 − 1157) / 2 = −38.5px`。`RootScreen` 里的 `contentWidth = maxWidth − overhang` 仍算出 W=1080px，但整个内容盒从 x≈−38px 开始，于是左侧被根 `clipToBounds` 裁掉约 38px、右侧 1042..1079 露出 backdrop。此时 reveal `fraction = 1`、视差为 0，所以不是手势/动画导致。

**修复**：`RevealUnderlay` 的 START `layout` 仍按 `width = base + overhang` 测量子树（保证 `RootScreen` 拿到 `contentWidth = base = W`），但**上报给父级的宽度**改为 `revealUnderlayReportedWidthPx(width, constraints.maxWidth) = min(width, parentMaxWidth)`。搜索全宽时 slot 上报 1080px 而不是 1157px，父 `Box` 无法再把它居中，slot 固定从 x=0 开始；多出的 28dp 仍在子树内，落在屏幕外，由根 `clipToBounds` 裁掉。普通 78% 抽屉的容器小于屏幕宽，上报值不变（`919px`），手势/视差/圆角补片行为不变。

**验证**：

- `RevealGeometryTest` 的 `search expansion keeps full content width and only clips the overhang offscreen` 增加上报宽度断言：全宽时 `reported = screenWidth`（1080），普通抽屉时 `reported = 容器宽`（919）。
- `navigation` 套件实测布局坐标：全宽搜索稳态 `contentBox pos=Offset(0.0, 0.0) size=1080`（修复前 `Offset(-38.0, 0.0)`），`bwc size=1157`；分步日志见临时诊断（已移除）。
- 修复后截图：`artifacts/nav-results-fixed.png`（1080×2160）；行标题从 28dp 起、日期右缘留 28dp，右缘整列均为页面底色 `(26,26,28)`，无底层条。

**说明**：该修复只影响 START 槽位在容器宽于父级时的布局上报；END 槽位宽度始终 ≤ 屏幕，不受影响。

## 7. 右侧「对话大纲」宽度

- `endFraction` 默认值 `.36 → .40`（`RevealEndFraction = .40f`）；`endPart()` 的非有限值兜底也改为 `.40f`。`ChatScreen` 的 `RevealScaffold` 调用没有显式传 `endFraction`（全仓 grep 确认只有默认调用），因此「对话大纲」宽度 = `0.40·W`，比原来多 `0.04·W`（393dp 屏约 15.7dp）。
- 左侧历史抽屉仍由 `startFraction` 决定（通常 `.78`，搜索展开 `1`），不受影响。
- 面板布局、圆角补片（`RevealEndCornerBackdrop` 用 `endWidth` 定位，宽 28dp）与 message index 内容一起按 `endWidth` 伸缩；`RevealGeometryTest` 的 END 覆盖/补片断言同步用 `RevealEndFraction`。
- 平板覆盖层同样使用 `endWidth = 聊天 pane 宽 × 0.40` 作为面板宽度（`revealEndOverlayGeometry`），不额外设最小/最大宽度：800dp 竖屏平板 → 320dp，1280dp 横屏（聊天 pane ≈ 1024dp，左侧常驻侧栏 256dp）→ 约 410dp；聊天 pane 全宽 1280dp → 512dp。手势的 END 行程（`size.width × endPart()`）与面板滑入距离一致。
- 如果以后要换宽度，只改 `RevealEndFraction`（或在调用点显式传 `endFraction`）。

## 8. 命中、无障碍与性能

- **根手势**：`pointerInput` 仍挂在未变换的根 `BoxWithConstraints` 上，16dp 边缘、fling、阈值坐标都在根坐标系，不受前景缩放影响。
- **前景内容**：缩放/平移到 `graphicsLayer`，Compose 的命中测试与 `boundsInRoot` 会应用 layer 变换；输入栏、消息滚动、按钮的视觉与命中一致。居中缩小后输入栏随页面整体缩到 90%，其视觉与点击热区仍一致。
- **关闭层**：`RevealDismissLayer` 是前景的子节点，随页面一起缩放/移动（已不改 alpha；无可见内容），点击页面可见部分仍关闭抽屉；抽屉区域仍可交互。顶部/底部各 `5%H` 的带（已由 `bandBackdrop` 补成页面背景）不在关闭层内，点那里不会关闭抽屉（仍可用根手势拖回，或点页面/抽屉内空白处）。这是「不把关闭层挪到 underlay 下方」的取舍——避免点搜索页空白处误关抽屉、避免改变旧行为。
- **平板 END 覆盖层**（§12）：前景的 `RevealDismissLayer` 在 END 覆盖层激活时退出（由覆盖层自己的 scrim 负责关闭），所以 a11y 里始终只有一个 `closeLabel` 节点；scrim 是 `matchParentSize()` 的 scaffold 子节点，只覆盖聊天 pane；面板自身有一个背景点击吸收层（`detectTapGestures {}`），点面板空白处不会穿透到 scrim 误关，条目点击/列表滚动仍由上层内容优先命中。覆盖层打开时 `yieldAt` 不再否决关闭拖拽（聊天输入栏在 scrim 之下，拖面板/任意处右滑都能收回大纲）；关闭状态下的打开手势仍受 `yieldAt` 保护。`LaunchedEffect(endOutlineOverlay)` 在旋转/分屏跨过 600dp 断点时先 `reveal.close()`，避免半途从 Reveal 表现跳成覆盖层。
- **a11y**：`RevealForegroundPage` 在揭示时 `clearAndSetSemantics {}`，underlay 隐藏时 `hideFromAccessibility()`；补片/遮罩没有语义节点；`closeLabel` 仍在关闭层。代码未新增/删除可访问性语义。
- **性能**：没有新增每帧重组——`fraction` 只在 `graphicsLayer`、补片遮罩 `drawBehind`、`bandBackdrop` 的 `drawBehind` 与前景 `drawWithContent` 读取（draw/layer 阶段）；`side` 的读取沿用原来的挂载条件。动画由 `Animatable` 的 spring 驱动，与旧版同一条路径；补片遮罩最多 4 个 `drawRect`，带背景最多 2 个 `drawRect` + 壁纸绘制，前景遮罩 1 个 `drawRect`；不再改前景 alpha，避免整层离屏透明度合成。
- **覆盖层性能**：面板在 `prepared` 后预热挂载（离屏、alpha 0、清空语义），首次打开不冷组合；滑动/回弹只改 `graphicsLayer.translationX` 与 scrim 的 `drawBehind` alpha，不重组聊天页；聊天页在覆盖层打开期间完全没有 scale/alpha/clip/translation——没有离屏合成，也没有体积重绘。面板只有一个带投影/圆角裁剪的 layer。

## 9. 边界情况清单

| 场景 | 行为 |
| --- | --- |
| 拖动 0 → 1 | 线性平移 + 线性缩放 + 线性加遮罩（p 线性）；以页面中心为锚，顶边 0→5%H、底边 0→5%H（上下对称，带由 `bandBackdrop` 补成页面背景/壁纸并叠同主题遮罩）；前景 alpha 恒 1、scrim 0→0.20（浅色白/深色黑）；圆角补片随视差移动并继续填角 |
| 松手开（≥.25 或 fling 正向） | 欠阻尼弹簧冲过 1.0 约 2.5% 位移后精确落 1；scale/scrim 在越界期间钳在 0.9/0.20；越界只体现在平移/遮罩接缝 |
| 松手关（<.25 或 fling 反向） | 弹簧到 0，可能短暂 <0（页面略向左/右弹），精确落 0 并清 `side`；scrim 精确回 0、页面 alpha 恒 1 |
| 越界开（>1） | 视觉 fraction 上限 1.08；反向拖立即回卷；松手弹回 1 |
| 越界关（<0） | 视觉 fraction 下限 −0.08；松手弹回 0；期间缩放/透明度保持 100%/1.0 |
| 回弹中再抓 | `dragFraction = inverse(fraction)`，首帧拖动连续、无跳变；旧弹簧被取消 |
| 手势取消 | `revealReleaseOpen(!released)` 返回 `initialOpen`，从当前（可能越界）位置弹回起始态 |
| 搜索展开 / 从搜索结果左缘滑回搜索页 | `startFraction=1`：`base=W`、内容全宽；容器多出的 28dp 被根裁掉；补片不进入可见区；遮罩在拖回过程中按包围盒规则处理 |
| 右侧消息索引（END）— 手机窄屏（窗口 <600dp） | Reveal 路径：默认 `.40`；尾部补片/遮罩、顶/底对称带（页面背景补齐）；聊天页 90% 居中缩小 + 20% 主题页内遮罩（浅色白/深色黑）；面板布局宽度 = `0.40·W` |
| 右侧消息索引（END）— 平板/宽屏（窗口 ≥600dp） | **覆盖层**（§12）：聊天页恒等（scale 1 / alpha 1 / translation 0 / 无圆角裁剪与投影）；面板宽 `0.40·聊天pane`，从物理终点侧滑入，单层 12dp 投影 + 28dp 内侧圆角 + 1dp rim；scrim 只覆盖聊天 pane（0→34% 跟手）；拖拽/点击 scrim/返回/选条目关闭；越界时面板与 scrim 钳在两端 |
| RTL | 平移、缩放原点 X、补片左右、遮罩几何全部镜像（测试覆盖 4 种 side × ltr 组合） |
| 宽屏（≥600dp） | 常驻左侧栏不由 `RevealScaffold` 负责（RootScreen `RootWideSidebarContent` + 共享壁纸，未改）；START 不走 reveal（`historyUnderlay = null`）；START 在竖屏平板（RootScreen 仍按窄屏布局）保持原 Reveal 动效；END 走覆盖层 |
| 输入栏/面板/键盘打开时揭示 | `yieldAt` 未改；输入栏仍在页面内随页面缩放（居中缩小）；`navigationBarsPadding()/imePadding()` 未改 |
| 多选底栏/换主题/旋转/动态字号 | 不影响 `fraction` 状态；`selectionMode` 仅影响 `RootScreen` 补片渐变高度（未改） |

## 10. 测试

`app/src/test/java/com/simplechat/app/ui/chat/RevealGeometryTest.kt`（39 项，全部纯 JVM，无 Robolectric/设备）：

- 问题 7 回归：28dp 圆角/补片宽度、容器 = base+corner、视差基宽、搜索全宽、overhang 上下界。
- 变换：`revealForegroundScale`（0→1、1→0.90、.5→.95、越界钳制、连续单调）；`revealForegroundAlpha` 恒 1（无 opacity 变化）；`revealForegroundScrimAlpha`（0→0、.25→.05、.5→.10、.75→.15、1→.20；越界钳在 [0,.20]；连续单调、1:1 跟 fraction、NaN/Inf 安全）；`RevealForegroundOriginY = 0.5`（居中）；`revealForegroundOriginX` 的 4 种 side/RTL 组合。
- 几何：`revealPoseGeometry` 在 START/END/RTL 全开时贴边（横向）、`pageTop = 5%H`、`pageBottom = 95%H`、补片位置；`top and bottom gaps stay symmetric at every fraction and side`（4 组合 × 11 个 fraction：上下间距相等、页面中心恒为 H/2、高度 = s·H、越界不破坏对称）；START/END/RTL 圆角缺口在 0..1 每 0.001 的覆盖（按缩放后圆角 0.9r）；遮罩 = 补片在页面包围盒外的部分（4 组合 × 11 个 fraction × 网格采样）；`f=1` 有顶/底两条各 5%H 的等高遮罩带、上下圆角缺口均不被遮。
- 大纲宽度：`.40`、比 `.36` 宽 `0.04W`、END 几何使用新宽度、START 抽屉宽度不变。
- 橡皮筋：区间内恒等、越界初始 ~30%、上限 8%、连续单调、逆函数往返（含饱和尾部 round-trip）、`dragFraction` 无粘滞。
- 释放规则：`.25` 阈值、fling（≥800dp 按方向）、取消手势回到起始、越界 release。
- 弹簧：ζ ∈ [0.72, 0.82]、k=400、理论超调 1%–5%。
- `RevealState`（真实 `Animatable` + 假 `MonotonicFrameClock`）：开弹簧越过 1 后精确落 1，且 scrim 随之从 0.06 单调到 0.20（越界期间保持 0.20，页面 alpha 恒 1）；越界开 scrim 立即 0.20 并弹回 1；关弹簧回弹到 <0 后精确落 0 并清 `side/target`，scrim 单调回 0；取消手势回到起始；`reset()` 清 `fraction/dragFraction`；回弹中再抓连续且旧动画不再推进。
- **平板 END 覆盖层（8 项）**：`END becomes an overlay from 600dp window width and phones keep the reveal`（599→false、600→true 边界）；`tablet END keeps the chat page completely stationary at every fraction`（END + endOverlay 在 -0.075..1.075 每档 × LTR/RTL：`transforms=false`、scale=1、alpha=1、fraction=0、translationX=0；null side 同样恒等）；`phone END still uses the reveal motion and tablet START keeps it too`（手机 END 仍 1−.1f / 1−.2f / −W·.4·f；START 在两种 endOverlay 下仍缩放/透明/位移；`revealTransformsPage` 矩阵）；`tablet END panel slides in from the end edge and rests flush at fully open`（面板宽 = pane·.40、LTR rest [W−pw,W] / closed [W,W+pw]、RTL 镜像、.5 半程、越界钳在两端、0..1 单调且始终贴边、不同 pane 宽度与奇数宽度）；`END overlay scrim covers only the chat pane and fades with the drag`（scrim=[0,pane] 恒定、0→.17→.34、越界钳制、单调、不覆盖 pane 之外）；`END overlay is layered above the chat page with rounded leading corners and one shadow`（`ScrimZ>0`、`PanelZ>ScrimZ`、28dp 圆角、12dp 单层投影、仅平板 END 恒等）；`tablet END drag drags the panel out, and closing by drag or back lands exactly closed`（拖到 .5 面板半程、松手弹到 1 并贴边、拖回 .2 松手 < .25 关闭、`close()`/返回路径滑出并精确落 0、全程聊天页恒等）；`tablet END overdrag follows the rubber band in state while panel and scrim clamp at the edges`（>1 / <0 越界 state 仍在 ±8% 内、面板/scrim 钳在两端、松手精确回 1/0、聊天页恒等）。

运行：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:compileDebugKotlin
.\gradlew.bat :android-app:testDebugUnitTest --tests "com.simplechat.app.ui.chat.RevealGeometryTest"
```

设备验收（Round 10，2026-12-31 22:26–22:35）：API29 22 套 / 140 PASS（`artifacts/r10-*.log`；`agentSwitches` 首跑 5s 超时，隔离重跑 18 PASS，首跑日志 `artifacts/r10-agentSwitches-flake.log`）。截图证据：`r7-reveal-scrim.png` 是旧口径（20% 黑色遮罩，页内与上下带均为 `(204,204,204)`）；`r10-reveal-light.png` 为浅色主题全开抽屉，页面/上下带保持白色（页内 `(255,255,255)`，抽屉 `(245,246,248)`），不再出现灰条；`r10-reveal-dark.png` 为深色主题黑色遮罩（页内 `(12,12,13)`、抽屉 `(21,21,23)`）；`nav-results.png`（修复前）与 `nav-results-fixed.png`（修复后，右缘无底层条）记录搜索页横向对齐；`r10-context-panel.png` / `r10-context-scrolled.png` 记录上下文面板占比基准与滚动边缘淡出。`RevealGeometryTest` 39 项全绿（含 `reveal scrim is white on light pages and black on dark pages` 与搜索 underlay 上报宽度断言）。

并行代理改主代码时若遇 `compileDebugKotlin` 失败，先确认错误是否来自其他人的文件；等其稳定后重跑即可（不要 clean）。

## 11. 已知限制 / 后续

1. **横向贴边**：当前缩放原点 X 不是页面中心（见 §2 备注）。若产品希望两轴完全居中，改 `revealForegroundOriginX` 为 `.5f` 并复核问题 7 的圆角补片观感/遮罩。
2. **顶/底带**：居中缩小 90% 天然在顶部与底部各留 5%H 的带。`ChatScreen` 现在通过 `bandBackdrop` 在页面横向范围内把两条带补成**聊天页自己的背景/壁纸**（无壁纸时填 `pageColor`），再叠**主题遮罩**（浅色白/深色黑），不再露侧栏底色，也不再变成灰条；未传 `bandBackdrop` 的调用方才会看到旧根底色。注意带内壁纸按未缩放坐标绘制，前景页内壁纸随 90% 缩放，二者在页边接缝处有正常的缩放差异（卡片边缘 + 投影仍可辨）。
3. **关闭层不覆盖顶/底带**：点击顶部或底部 5%H 的带（即使已由 `bandBackdrop` 补成页面背景）不会关闭抽屉（见 §8）。若想「点外部关闭」，需要把关闭层移到 underlay 下方并接受搜索页空白处也会关闭的副作用，属于行为变更，未做。
4. **遮罩成本、透明度与颜色**：前景 alpha 恒 1，不再触发整层透明度离屏合成；改为页内 1 次 `drawRect` 主题遮罩（0→20%；浅色页白色、深色页黑色）。若需要更弱/更强，只改 `RevealForegroundScrimStrength`（当前 `.20f`）；颜色选择在 `revealScrimColor(pageLight)`，不要写死黑色。
   - 另：页面左缘 28dp 与抽屉补片（`RevealUnderlayOverhang`）重叠；前景现在 alpha 恒 1，页面左缘是不透明的，不会再透出补片的 20% 颜色。补片是问题 7 圆角连续性的实现细节，只在圆角缺口处可见；若将来仍看到左缘淡带，需要让 RootScreen 只在圆角缺口处绘制补片（超出本任务文件范围）。
5. **END 补片**仍复刻 `ChatMessageIndexPanel` 的底板（`pageColor + floatingGlassBackground(backdropColor, MESSAGE_INDEX, source=null)`）；若替换 end 槽位内容/改面板底板需同步。
6. **补片宽度固定 28dp**（= 圆角半径）；圆角随页面缩为 25.2dp，尚有 2.8dp 余量；若以后圆角/缩放比例改动，`RevealUnderlayOverhang` 与 `revealCornerOverhangPx` 的覆盖证明仍成立（取圆角最大值）。
7. **a11y 焦点**：缩放/裁剪/页内遮罩只作用于绘制层，不会改变语义树；揭示时前景整棵子树被 `clearAndSetSemantics {}`，与旧版一致。
8. **手势中断的极端情况**：若在 fling 速度极大时释放，`Animatable` 弹簧从当前 fraction 以初速 0 起步（与原实现一致，不继承手势速度），回弹视觉可能比惯性略慢；保持既有行为，未引入 Velocity 到 spring 的传递。
9. **导航栏**：居中缩小后页面底边在 `H − 5%H`，底部 5%H 带由 `bandBackdrop` 补成聊天页背景/壁纸（不再露侧栏底色）；若在导航栏区域仍看到截断/错位，先检查导航栏 scrim / 输入栏底部 padding / SystemBars，本次未改那些文件。
10. **平板 END 覆盖层的宽度**：与手机一致取聊天 pane 的 40%（未加最小/最大宽度）。在超大平板（例如聊天 pane 全宽 1600dp）上会是 640dp 宽；若产品觉得过宽，可在 `revealEndOverlayGeometry` 里加 `coerceIn(min, max)`，同时把根手势的 END 行程（`width = size.width * endPart()`）改成同一个宽度，避免手指行程与面板位移不一致（测试需同步）。
11. **平板 END 覆盖层的越界**：`p` 被钳制，面板在 fraction ≥ 1 时贴边、≤ 0 时完全离屏，所以越界的橡皮筋只在 `RevealState.fraction`/`dragFraction` 里存在，视觉上不产生「再拉出一点」的位移（避免屏幕右缘露出缝）；松手后弹簧仍精确落 0/1。手机 END/START 的越界视觉不变。
12. **平板覆盖层的 scrim 只到聊天 pane 边界**：宽屏布局下 RootScreen 的 `Row` 还有水平安全区 padding（`windowInsetsPadding(safeDrawing.only(Horizontal))`），聊天 pane 右缘可能不等于物理屏幕右缘（刘海/挖孔横屏）；scrim 与面板以 pane 为边界，安全区条带保持原样（RootScreen 的布局行为，未改）。
13. **旋转/分屏跨过 600dp 断点**：`ChatScreen` 的 `LaunchedEffect(endOutlineOverlay)` 会在断点变化时先 `reveal.close()`（若当时正打开 END），避免页面在 Reveal 变换与覆盖层恒等之间瞬间跳变；START 的跨断点关闭仍由 RootScreen 负责。

## 12. 平板/宽屏：END 对话大纲覆盖层（task-26）

用户平板响应式要求：「注意平板下的壁纸是能延伸到侧边栏的，右侧边栏（对话大纲）变为聊天界面不动，在上一级盖上来」。

### 12.1 判定

- `RevealOverlayEndMinWidthDp = 600`；`revealEndOverlayForWindowWidth(windowWidthDp) = windowWidthDp >= 600`。
- `ChatScreen` 用 `LocalConfiguration.current.screenWidthDp`（**窗口**宽度，与 RootScreen 的 `wideChatLayout`/安全区/阅读列断点同源）计算 `endOutlineOverlay`，作为 `endOverlay` 传给 `RevealScaffold`。用窗口宽度而不是聊天 pane 宽度：宽屏布局下左侧常驻侧栏出现/收起（256dp）不会改变判定。不需要 RootScreen 传参。
- 结果：窗口 < 600dp（手机/窄窗）→ END 走 Reveal（scale .90、alpha 1 + .20 页内主题遮罩、居中缩小、位移、圆角补片、上下带页面背景等，全部同 §2–§6）；窗口 ≥ 600dp → END 走覆盖层（本节）。**START 永远不受该开关影响**：宽屏布局下它由 RootScreen 的常驻侧栏负责，竖屏平板若 RootScreen 按窄屏布局则仍走原 Reveal 动效。

### 12.2 聊天页：恒等不动

`RevealScaffold` 的前景 layer 现在通过纯函数 `revealPageMotion(side, fraction, endOverlay)` / `revealPageTranslationXPx(...)` 取运动：

- `revealTransformsPage(side, endOverlay) = side != null && !(endOverlay && side == END)`；
- 平板 END：`transforms = false` → 有效 fraction 0 → `scaleX = scaleY = 1`、`alpha = 1`、`translationX = 0`、`translationY = 0`、`transformOrigin` 无效、`shape/clip` 关闭（不切圆角）、hairline 不画、shadowElevation 0。聊天页的内容、壁纸、输入栏、hit 区域与原位完全一致——**在 scrim/面板下面完全没动**。
- 手机 END / 任意 START：`transforms = true`，与 §2 完全相同（缩放 1−.10·p、alpha 恒 1、scrim .20·p 且浅色白/深色黑、居中缩小、抽屉/大纲边贴边、位移用原始 fraction、圆角裁剪/hairline/投影、上下带页面背景）。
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
- 遮罩颜色同 `revealScrimColor(pageLight)`（**浅色白 / 深色黑**），强度 `RevealEndOverlayScrimStrength = .34`（与 RootScreen 设置/收藏页 overlay 的 `.34f` 一致）：`alpha = .34 · p`，0 → 17% → 34%，跟手逐帧（`drawBehind` 只读 fraction），越界钳制在 [0, .34]。没有独立淡入动画。平板 END 覆盖层在浅色下也用白色遮罩，与手机侧滑保持同一主题口径。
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

手机窄屏回归：同一 APK 在默认尺寸（<600dp）下 END 仍是 90% 缩放 / alpha 1 + 20% 页内主题遮罩（浅色白/深色黑）/ 居中缩短的 Reveal 动效（面板在聊天页下面、聊天页圆角 + 补片、上下带补页面背景）；START 抽屉、搜索全宽、右侧补片/圆角、宽屏常驻侧栏/共享壁纸都不变。
