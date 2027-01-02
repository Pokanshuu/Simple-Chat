# 侧滑揭示手势动效（RevealScaffold）

对应用户需求：

- 第 3 项：「对话界面滑动的时候，加个缩小的下沉效果（缩小到 90% 差不多了），并加入一定的阻尼和超界回弹，并略微增大对话大纲的宽度」。
- 追加 ①：「对话界面下沉的同时，降低上面所有内容的不透明度到 80%，过渡跟手」。
- 追加 ②：「对话界面的下沉是居中缩小不是下移」——最终口径：**居中缩小**（`originY = 0.5`，上下各收 5%H，`translationY = 0`）。此前曾为解决导航栏截断把纵向锚点试成底部贴底（`originY = 1.0`），但那是把「下沉」做成了单向下移，用户明确否定，现行实现改回居中缩小。
- 追加 ③（2026-12-31 Round 7）：「侧滑时不再进行不透明变化，改为叠加半透明遮罩」——前景 `alpha` 恒为 1；改为在聊天页内叠加半透明遮罩（0 → 40%，跟手、越界钳制）。**Round 10 按用户反馈修正颜色：浅色/白天为白色遮罩，深色/黑夜为黑色遮罩**；**Round 11 按「遮罩不够明显」把最大强度从 20% 提到 40%**（按页面亮度选色，见 §2）。
- 追加 ④（2026-12-31 Round 7）：「居中缩小，底部又露馅了，能不能改的时候改完整」——Round 7 曾让 `ChatScreen` 传入 `bandBackdrop`，把上下 5%H 的带重绘成聊天页自己的背景/壁纸；**Round 11 最终弃用该做法**（见 ⑦）。
- 追加 ⑤（2026-12-31 Round 10）：用户问「上下多出来的是什么？」并指出「白天模式下应当是白色遮罩，黑夜是黑遮罩」。遮罩颜色改为浅色页用白色、深色页用黑色；**当前只覆盖前景页内，上下带不叠 page scrim，直接露出抽屉表面**（Round 11 起）。
- 追加 ⑥（2026-12-31 Round 10）：用户反馈搜索页「左边缺了一块右边多出来了一块」。全宽搜索时 underlay 容器比屏幕宽 28dp，Compose 把超宽子项居中，导致整页左移 14dp、右侧露出 14dp 底层背景。现在 slot 只上报屏幕内宽度，页面固定在 x=0、内容保持全宽，补片落在屏幕外；见 §6.2。
- 追加 ⑦（2026-12-31 Round 11–12）：「上下多出来的真的修不好了吗，就没有更优雅的解决办法吗，请你跳出盒子思考」「上下都露馅」「就不能整体一点吗」，随后贴出官方客户端截图「睁大你的狗眼」。先后试过：取消垂直缩小全高贴边（Round 11）→ 原尺寸在系统栏内缩裁剪（Round 12 中途，用户指出「你是直接裁切」）→ **最终：整页等比缩小到系统栏之间**。`RevealScaleReduction = 0f` 仅作纯函数默认回退；生产由 `revealFitScale(H, statusBar, navBar) = (H − 2·max(status, nav))/H`（约 0.95）把聊天页**整页含内容一起等比缩小**，再按系统栏对齐（**Round 14 最终改为** `gap = revealSymmetricInsetPx = max(status, nav)`、无 translationY，`pageTop = gap`、`pageBottom = H − gap`，上下等高），圆角落在系统栏边界；状态栏/导航栏后面继续显示整块抽屉背景；没有 5%H 带、没有裁剪。保留抽屉侧 28dp 圆角、40% 主题页内遮罩、阴影/1dp rim、阻尼与越界回弹。`ChatScreen` 不传 `bandBackdrop`；`revealPageBandRects`/`revealStripMaskRects` 按同一 fitScale + 系统栏偏移几何处理系统栏区与越界缝的补片。`r11-reveal-fullheight.png`、`r12-reveal-inset.png` 均为被否定的中间版。见 §6.1。
- 追加 ⑧（2026-12-31 Round 13）：「取消滑动中，侧边栏的半透明遮罩变化，不再压暗」——删除 `RevealShade = .30f` 及 `RevealUnderlay` / `RevealEndCornerBackdrop` 里的 `drawWithContent` 黑罩：抽屉/大纲在拖动、回弹、全开过程中保持自身原亮度（不再有 `.30·(1 − fraction)` 的压暗）。前景页的 40% 主题遮罩（追加③）保留不动。
- 追加 ⑨（2026-12-31 Round 14）：「改一下，为啥不能上下等高」——上下间距改为**对称等高**：`gap = revealSymmetricInsetPx(statusBar, navigationBar) = max(statusBar, navigationBar)`，`fitScale = (H − 2·gap)/H`；页面仍以 `originY = 0.5` 居中，**`translationY = 0`**（不再用 `(status−nav)/2` 偏移）。全开时 `pageTop = gap`、`pageBottom = H − gap`；3 键导航（底部 132px > 顶部 64px）时顶部也让出 132px，上下相等。截图 `artifacts/r14-reveal-equal.png`。
- 追加 ⑩（2027-01-01 Round 32–33，真机反馈）：「滑动打开对话列表非常非常卡，而且露出了下面的壁纸；左滑打开对话大纲反而不卡也不露」——根因是 START 底幕只画原始壁纸（与抽屉的玻璃 tint 不同表面），且 Haze 实时模糊放在随视差移动的 underlay 里。现在 `RootScreen.rememberHistoryRevealLayers` 把**整块抽屉表面**做成静态全屏 `backdrop`：① 壁纸源（`recordBackdrop(source)`）② 与抽屉相同的 `floatingGlassBackground(SIDEBAR)` 玻璃/tint ③ 手机窄屏底栏渐变（只补抽屉右缘之外）；`RevealScaffold.startBackdrop` 改为 `@Composable`，画在 underlay 与页面后（只在 START 绘制，读 phase 不重组）。underlay 只保留透明抽屉内容，不再画底幕/补片/Haze；Haze 只在静态底幕计算一次。任意壁纸/深浅主题下系统栏带与抽屉一致。实测：API34 模拟器旧版在深色+黄色壁纸+78% 亚克力下开抽屉 p50 73–89ms / 卡顿帧 30–33 of 33–38，新版 p50 34–42ms / 卡顿帧 1–8 of 62–69；浅/深主题×红/蓝/绿/黄无露壁纸（`artifacts/r32-gfx-ab.txt`、`r32-old-yellow-drawer.png` vs `r32-yellow-dark-3btn-drawer.png`）。同日「界面 → 高级选项」新增「侧边栏底部按钮」控件行（三列与其他悬浮控件一致）。
- 追加 ⑪（2027-01-01 Round 34）：用户要求「侧栏打开的时候，对话界面的最左边就接在侧边栏的最右边…右边同理」与「关闭回弹效果，只保留手动的超界回弹」，并反馈滚动条/模糊卡顿。**贴边模型**：`RevealParallax = 1f`，underlay 与前景同速（不再保留 0.22 视差）；START 抽屉内容右缘 = 页面左缘（`W·f`），END 面板左缘 = 页面右缘（`W − E·f`），拖动全程无重叠、松手即自然贴合；`RevealGeometryTest` 新增逐 fraction/方向断言。**落位**：普通松手（fraction 在 [0,1]）改用临界阻尼 ζ=1，关闭/打开都不再回弹；只有手动越界（fraction<0 或 >1）才用 ζ=.76，并单独把 `visibilityThreshold` 降到 1e-4（否则 ≤8% 的越界反弹峰值小于默认 0.01，会被提前吸附）。**性能**：前景的遮罩+hairline 移到独立 `graphicsLayer` 子层（`RevealForegroundOverlay`），页面 layer 不再每帧因 `drawWithContent` 失效而重录整页；主文件 1,367→1,420 行。证据：中点截图 `artifacts/r34-attached-middrag.png`（页面左缘贴着抽屉右缘，无重叠）、全开 `r34-attached-open.png`；`RevealGeometryTest` 41 项通过。
- 追加 ⑫（2027-01-01 Round 35）：用户反馈「为啥模糊效果这么卡，你看 main 上同样是满血模糊一点都不卡」「长按菜单咋没模糊了」「侧边栏下的按钮也没模糊还把底下文字透出来了」「冷启动时界面和壁纸突然出现、没有过渡」。**对齐 main 的模糊配方**：废弃固定 18dp + Haze 噪点 + 每面 4px 噪点循环 + `HazePerformanceMode.Performance` 的折中；改为半径 `lerp(4, 24, strength)dp`、`noiseFactor(0f)`、默认质量、`needsLiveSurface` 要求面板不透明度 <100%。**恢复实时模糊**：弹窗菜单重新以内容树为 Haze 源（无实时模糊设备才退回 ≥97% 静态可读底色）；底栏三按钮以「底板 + 列表行」为 Haze 源做实时模糊（`LocalDrawerFooterBlurActive` 仅在 `reveal.side == START` 时建源；无实时模糊退回 ≥94% 不透明底色），保留内容淡出蒙版避免露字。**START 底幕门控**：`startBackdrop` 只在 `state.side == START` 时组合（对齐 main 的 `drawerVisible`），关闭后不保留隐藏的全屏 wallpaper source / Haze effect。**冷启动**：`MainActivity` 用系统 Splash 的 `setKeepOnScreenCondition` 等设置到达、RootScreen 开始组合、壁纸缓存完成、首屏画完，再用 `setOnExitAnimationListener` 320ms 交叉淡出 Splash，界面与壁纸一起出现；返回/旋转/语言 recreate 不重复。验证：`artifacts/r46-cold.mp4` / `r46-cold-contact.jpg`（逐帧）、`r46-gfx-menu.txt`（菜单 live Haze 13–16 janky/107–115、p95 34–61ms；旧版 19–27/98–105、p95 73–133ms）、`r46-gfx-drawer.txt`、`r46-gfx-drag-steady.txt`（按住拖动 2 janky/108、p50 34ms、p99 48ms）、`r46-footer-haze-crop.png`（按钮不再露字）、`r46-menu-haze.png`；全量 JVM 241/2699（`r46-jvm-full.log`）。
- 追加 ⑬（2027-01-01 Round 36）：用户反馈「我们的水波纹看起来是自绘的，尤其是弹出菜单」「按钮直接采样壁纸的 Haze 源，就吃不到文字的模糊了」「侧边栏的背景不用实时模糊吧」「滑动看侧边栏依旧卡顿」「文字提前消失了按钮还能吃到 backdrop」「侧边栏右下角缺一块」「API 配置界面 1/2/3 是啥、为什么按钮套在卡片里」。① **水波纹**：main 构建关闭 Rust 桥接，实际走平台 `clickable` 默认 `LocalIndication`；本分支默认自绘 `SimpleRipple` 造成差异。`simpleRowClick`/`AppButtons` 默认改回平台波纹（`sample = LocalRippleSampler.current`，默认 null），删除默认 `nativeAppRippleSampler`；弹出菜单现在是 Material 圆角块波纹（`artifacts/r48-ripple-platform.jpg`）。② **底栏按钮真·文字模糊**：之前只采样壁纸吃不到文字；改成列表源后又因源背景透明，Haze 的模糊图层盖不住下方清晰列表，看起来像没模糊。最终源 =「抽屉底板 + 未遮罩列表行」：`RootScreen` underlay 按整窗 wallpaper 映射（`LocalWindowInfo.containerSize` + `drawSidebarWallpaper(frameSize=…)`）在源内部不透明地再画一份底板（与静态底幕同坐标，右下角无缝）；屏幕行不再提前淡出，行保持完整清晰直到真正滚到按钮下面才被模糊，列表视口在按钮下缘截止。按钮薄底 `footerGlassTintAlpha`（78%→22%，夹 .14–.45）避免双层着色；底栏 Haze 用 `Performance` 模式、仅 START 可见时挂载。③ **侧栏底板**：背后是静态壁纸，窄抽屉改用 `WallpaperImage.levels` 的预模糊位图（`staticSidebarWallpaperBlur` 按亚克力强度 16–76，并保留用户更高模糊）+ 静态 tint；不再为壁纸跑整屏实时 Haze。手机 Haze 只剩弹窗（内容）与底栏按钮（底板+列表）两处。④ **API 配置页**：去掉 `1 · / 2 · / 3 ·` 编号（中英文），测试连接改为卡片内普通动作行、结果作行副标题（失败红字），不再嵌大胶囊按钮。验证：`r53-drawer.png` / `r53-footer-full-crop.png`（行 14–17 清晰、行 18 在按钮内被模糊、按钮外仍清晰；右下角 `r53-bottomright-crop.png` 无缺块/接缝）、`r48-ripple-platform.jpg`、`r49-apipage2.png` / `r49-apitest-crop.png`；`r53-gfx-drawer.txt`（开合 6–10 janky/97–99、p50 36–38、p95 61–65）、`r53-gfx-drag.txt`（稳定拖动 1–3/118–119、p50 32–34、p95 38–42）；全量 JVM 242/2703（`r53-jvm-full.log`）。
- 追加 ⑭（2027-01-01 Round 37）：用户要求「再对照 main 的思路看看浮层的模糊、边框、阴影、底色」并明确「我们不需要双层投影，其他的要还原 main 的思路」。逐项对照后：**保持单层投影**（不回 main 的宽影+贴边接触层）；其余对齐 main——`floatingPanelSurface` 回到 `colors.card`（菜单 `menuBackground`、用户气泡 `userBubble`），删除 `sidebarBackground`；底栏按钮底色从 `card` 取（去掉深色 7% 提亮和 22% 薄底），表面不透明度用用户设置（`floatingSurface`），Haze 改回默认质量（去掉底栏 `Performance`）；胶囊/圆钮加 `1dp colors.outline` 描边、阴影用 `shadow.floating`，多选条用 `shadow.panel`，顺序为 `surfaceShadow → clip → glass → border → content`；输入面板边框恢复完整 outline（原 0.8），输入栏描边 0.80→0.60。菜单 `menuGlassBackground` 的无源兜底去掉 97% 下限，改回 main 的 surface 原 alpha。**侧滑跟手**：横向起手阈值改为 0.55×touchSlop（纵向仍完整 slop 优先让给列表滚动），抓到方向后直接用按住点以来的总位移换算 fraction（不再扣 slop），手指与抽屉位移 1:1；START 静态底幕预热后常驻、只在绘制阶段按 `side==START` 绘制（不再第一帧临时组合），底栏 Haze 源/效果随预热抽屉常驻（移除 `LocalDrawerFooterBlurActive` 首帧门控），圆角遮盖层常驻、绘制阶段读 side。慢拖中段 `r56-mid1.png`/`r56-mid2.png`、右滑大纲 `r56-end-mid.png`。保留本分支的「抽屉底板+未遮罩列表行」Haze 源、静态预模糊底幕与列表按钮下缘截止。验证：`r54-drawer.png` / `r54-footer-crop.png` / `r54-pill-zoom.png` / `r54-dark-footer-crop.png`（描边、单层投影、card 底色、模糊）、`r54-menu.png` / `r54-panel.png`（菜单与输入面板链路）；`r54-gfx-drawer.txt` 开合 5–8 janky/105–107、p50 31–36、p95 34–48，`r54-gfx-drag.txt` 稳定拖动 0–1/119、p50 29–30、p95 32–34；全量 JVM 241/2698（`r54-jvm-full.log`）。
- 追加 ⑮（2027-01-02 Round 38）：用户反馈「关闭侧滑需要拖很多，小幅拖动或轻甩就应该关闭」。`RevealCloseThreshold = .18f`（打开→关闭按从全开的回拉量判断，拉回 18% 即关；关闭→打开仍用 `.25`），`RevealFlingThreshold = 400.dp`（旧 800dp，对齐 main），松手速度仅在方向与目标一致时作为 `initialVelocity` 传入落位弹簧，轻甩更跟手、自然收尾。模拟器验证：打开后回拉 80px 仍保持打开（`r60-close-small.png`），回拉 200px 已关闭（`r60-close-moderate.png`）；`RevealGeometryTest` 更新并通过。同轮另修启动黑屏与冷启动（见 README Round 38）。
- 追加 ⑯（2027-01-02 Round 39）：用户反馈“侧边栏滑动打开有点拖沓，动画曲线是过了临界点之后就快速打开，反之也是”。真实拖动轨迹确认拖动阶段页面/抽屉 1:1 跟手（无滞后）；突变来自 25% 打开阈值 + 400 刚度的落位弹簧。调整：`RevealOpenThreshold = .18f`（与关闭 `.18` 对称），`RevealSettleStiffness = 260f`（仍 ζ=1 临界阻尼、普通松手不回弹；手动越界回弹仍 ζ=.76），松手速度只在方向与目标一致时作为 `initialVelocity` 传给弹簧，曲线更长、起速更缓；`.18` 边界时间判定同步更新。模拟器轨迹 `trace-drag-0..6.png` / `trace-up-0..6.png`（拖动位移 30..520px 时 pageLeft 30..520px）；`RevealGeometryTest` 更新并通过。
- 平板响应式补充（task-26）：「注意平板下的壁纸是能延伸到侧边栏的，右侧边栏（对话大纲）变为聊天界面不动，在上一级盖上来」。→ 平板/宽屏（窗口 ≥600dp）的 END 大纲改为**覆盖层**，聊天页恒等不动；手机窄屏保留下面的 Reveal 动效。详见 §12。

对应代码与测试：

- `app/src/main/java/com/simplechat/app/ui/chat/RevealScaffold.kt`
- `app/src/test/java/com/simplechat/app/ui/chat/RevealGeometryTest.kt`（40 项纯 JVM 测试）
- 协作背景：问题 7 的 28dp 圆角与 `RevealCornerRadius` / `RevealUnderlayOverhang` 几何保持不变；Round 32 起 START 的圆角补给由静态全屏底幕统一承担（underlay 不再自画补片），END 仍由 `RevealEndCornerBackdrop` 负责。

## 0. 口径变化：从底部贴底回到居中缩小

> **Round 14 最终口径（当前实现，覆盖下文历史）**：用户要求「上下等高」，最终采用**整页等比缩小 + 对称间隙**：`gap = revealSymmetricInsetPx(statusBar, navigationBar) = max(status, nav)`，`fitScale = revealFitScale(H, statusBar, nav) = (H − 2·gap)/H`，`scale = 1 − (1 − fitScale)·p`，`translationY = 0`，`originY = 0.5`；全开时 `pageTop = gap`、`pageBottom = H − gap`，内容随页面一起变小，上下等高、系统栏后是铺满全屏的抽屉背景。没有 5%H 带、没有裁剪、没有 `RevealPageCardShape`。侧边栏（underlay）不再叠压暗罩（`RevealShade` 已删除）。下文 §0/§2/§6.1 中关于「90% 居中缩小、上下各 5%H、bandBackdrop 补带、系统栏内缩裁剪、不对称 status/nav 偏移」的描述是历史；纯几何函数默认 `fitScale = 1` 以兼容旧测试，生产传 `cardFitScale`。

第一版「下沉」把纵向缩放原点放在页面中心（`originY = 0.5`），上下各收 5%H。当时为了排查页面底边（输入栏/底栏卡片与底部圆角）离开屏幕底后与透明导航栏区域产生的视觉截断，曾把锚点改为底部贴底：

- 底边与底角从导航栏区域上移，导航栏里出现一条不应有的灰带/截断感（用户红圈处）；
- 底部卡片的圆角/阴影在导航栏附近与页面底边错位，看起来被切掉。

底部贴底期间全开时：

- 页面底边精确等于 `H`，只有顶部下移 `pageTop = (1 − scale)·H = 10%H`（852dp 屏约 85dp）；
- 这实际上把「下沉」变成了单向下移，且中部内容也跟着下移 5%H；
- 用户最终口径是「**居中缩小，不是下移**」——Round 7–10 因此改回 `RevealForegroundOriginY = 0.5`，上下各收 5%H；**Round 11 取消垂直缩小改为全高贴边，Round 12 最终改为整页等比缩小到系统栏之间**（`fitScale ≈ 0.95`，`translationY = 0（上下对称间隙）`，`originY = 0.5`）。

现行居中缩小下：

- 整页以 `originY = 0.5` 为中心等比缩小，**没有 `translationY`**；上下间距对称取 `max(statusBar, navigationBar)`（Round 14 用户反馈「上下等高」），文字、输入栏与底部卡片都随页面等比缩小，而不是整页向下挪；
- Round 12 最终：全开时页面上下边精确落在状态栏下沿/导航栏上沿，露出的上/下条带就是系统栏区域（后面是整块抽屉背景）；`revealStripMaskRects` 按同一 fitScale/系统栏偏移遮补片，越界时同时处理侧缝（§6.1）；
- 如果底边低于 `H` 的位置仍看到与导航栏的截断/错位，问题不在缩放：请检查 `RootScreen`/`ChatScreen` 的导航栏 scrim、`SystemBars` 或输入栏底部 padding（`SystemBars` 已透明）。

## 1. 状态与进度

`RevealState` 持有：

| 字段 | 含义 |
| --- | --- |
| `side: RevealSide?` | 当前揭示方向；`null` 表示完全关闭 |
| `target: RevealSide?` | 弹簧的目标方向；关闭过程中仍保留 `side`，动画结束才清 `side` |
| `fraction` | **视觉**揭示进度（抽屉宽度的倍数）。拖动时在 `[0,1]` 内等于手指行程，越界时被橡皮筋压缩；回弹期间允许小幅越过 0/1（Round 34 起仅手动越界释放会这样，普通松手临界阻尼不回弹） |
| `rawFraction`（私有，经 `dragFraction` 暴露） | **未受阻尼**的拖动位置。拖动时 `fraction = revealRubberBand(rawFraction)`；弹簧期间 `rawFraction = revealRubberBandInverse(fraction)` |

关闭/全开后不泄漏状态：

- 弹簧动画结束（`Animatable.animateTo` 返回）后显式执行 `fraction = end; rawFraction = end`，`end ∈ {0f, 1f}` 精确相等；关闭时再 `side = null`。
- `reset()`（被设置/收藏页覆盖时）同时清零 `fraction`、`rawFraction`、`side`、`target` 并取消动画。
- `RevealScaffold` 的前景变换还加了保险：`side == null` 时按 `0f` 计算（`transformOrigin=(.5,.5)`、scale 1、alpha 1、translation 0），即使有残留 fraction 也不会停在缩小/半透明状态。

## 2. 前景「整页等比缩小 + 遮罩」（Reveal 路径：START 与手机 END）

在 `RevealScaffold` 的前景 `graphicsLayer` 上：

> 本节（以及 §6 的补片几何）描述的是 **Reveal 路径**：START（所有宽度）与**手机窄屏**（窗口 < 600dp）的 END。平板/宽屏的 END 大纲改为覆盖层——聊天页恒等不动（scale 1 / alpha 1 / 无位移 / 无圆角裁剪）、大纲从右侧盖上来——见 §12。

```
p            = clamp(fraction, 0, 1)                       // revealTransformProgress
fitScale     = (H − 2·max(statusBar, navBar)) / H   // revealFitScale（上下对称）
scaleX       = scaleY = 1 − (1 − fitScale) · p          // 1.00 → fitScale
alpha        = 1.0                                         // 不再改变前景不透明度
scrimAlpha   = 0.40 · p                                    // 0 → 0.40（页内；浅色白 / 深色黑）
translationY = 0             // revealSymmetricInsetPx：缩后页面落在系统栏之间
translationX = START:  W · startFraction · fraction · sign  // 原逻辑不变（用原始 fraction，越界也有位移）
               END:   −W · endFraction   · fraction · sign
transformOrigin = (originX, 0.5)                           // 纵向居中
```

- **Round 14 最终（当前）**：`scaleX = scaleY = 1 − (1 − fitScale)·p`，整页**含内容**等比缩小；`fitScale = (H − 2·max(status, nav))/H`，页面保持垂直居中且 `translationY = 0`：全开时 `pageTop = pageBottomGap = max(status, nav)`（上下等高），圆角落在等高边界；上下区域后面是整块抽屉背景。**历史**：Round 7–10 的 90% 居中缩小 + 5%H 带、Round 11 的全高贴边、Round 12 中途的「系统栏内缩裁剪」、Round 12–13 的 `(status−nav)` 不对称偏移均已弃用（§6.1）。
- **横向原点钉在贴着抽屉的那条边**（`revealForegroundOriginX`）：START → 物理起点（LTR 左 / RTL 右），END → 物理终点（LTR 右 / RTL 左）。页面缩小后贴抽屉的那条边仍在抽屉/大纲边缘上，不会产生 `0.05W≈20dp` 的缝，问题 7 的 28dp 圆角补片继续无缝填角（`revealCornerOverhangPx` 的覆盖证明仍成立；圆角随页面缩为 `fitScale·28dp ≈ 26.6dp`，28dp 补片仍更宽裕）。
- **半透明遮罩跟手、颜色随主题（仅前景页）**：前景 `alpha` 恒为 1；`scrimAlpha = 0.40·p` 是 `fraction` 的纯函数，与缩放共用同一个 `p`：拖动逐帧跟手、松手跟同一条回弹 spring，无独立动画/延迟；越界被 `p` 钳制在 `[0, 0.40]`。遮罩颜色由 `revealScrimColor(pageLight)` 决定：**浅色页（`pageColor.luminance() > .5f`）用 `Color.White`，深色页用 `Color.Black`**。它在前景 layer 的 `drawWithContent` 内、内容/壁纸之上、hairline 之下绘制，被同一 `clip` 裁成圆角——只覆盖聊天页，**不盖抽屉/underlay、系统栏或输入法**。**侧边栏自身不叠任何遮罩/压暗**：Round 13 删除 `RevealShade`（原为 `.30·(1 − fraction)` 黑罩），抽屉/大纲滑入与回弹全程保持自身原亮度。
- 缩放**不改变内容布局**：`content` 仍以全尺寸测量，只是 `graphicsLayer` 的 scale/translation 变化；圆角裁剪（`shape`/`clip`）、1dp hairline、12dp 阴影都跟随同一 layer。**投影从拖动的第一帧起就存在**：`shadowElevation = revealPageShadowPx(fraction, 12dp)` 随进度 0→12dp 连续增长（Round 13 修复「最后突然出现」；旧实现只 fraction > .995 才给 12dp）。遮罩在内容之上、rim 之下，所以圆角仍由 rim 勾出。
- **START 静态全屏玻璃底幕（Round 32 起，当前；Round 36 改静态预模糊）**：`RootScreen.rememberHistoryRevealLayers` 的 `backdrop` 是 `@Composable`：Round 36 起用 `WallpaperImage.levels` 预模糊位图（`staticSidebarWallpaperBlur` 按亚克力强度 16..76、保留用户更高模糊；Round 37 起按整窗宽度适配、铺满全屏（抽屉内为同一张图的左侧裁片，不再按 78% 抽屉宽锚定导致右侧只剩底色））+ 静态亚克力 tint（`floatingGlassBackground(..., source = null)`，不再为壁纸跑整屏实时 Haze），手机窄屏只补抽屉右缘之外的底栏渐变。underlay 的 `backdrop` 再按**整窗尺寸**（`LocalWindowInfo.containerSize`）画一份同坐标底板垫在列表下面、一起进入底栏按钮的 Haze 源（源必须不透明，模糊结果才能盖住按钮下方清晰列表）；底板铺满整高、只把列表视口在按钮下缘裁掉，右下角与全屏底幕无缝。`RevealScaffold.startBackdrop` 是 `@Composable`，静态放在 underlay 与页面后面（Round 35 起只在 `side == START` 时组合，不随 fraction 重组）。underlay 保留 `GlassForeground(SIDEBAR)` + 抽屉内容；Haze 只在底栏按钮与其源内部计算，拖动时不再随整块静态壁纸重算。`startBackdrop` 非空时仍跳过 START 的 `revealStripMaskRects` 根色遮盖。见追加⑩、追加⑬、`artifacts/r32-old-yellow-drawer.png` / `r32-yellow-dark-3btn-drawer.png`、`r53-bottomright-crop.png`。
- 关闭（`side == null` 或 `fraction == 0`）回到 100% / alpha 1 / 遮罩 0 / 零位移。

备注：如果以后希望横轴也「完全居中」（`originX = .5`），只需把 `revealForegroundOriginX` 改为返回 `.5f`；届时页面与抽屉之间会出现 `0.05W` 的接缝（由 `revealStripMaskRects` 的遮罩保证接缝显示根背景），圆角缺口也不再贴着抽屉，需同时调整问题 7 的补片语义。当前实现是「横向贴边 + 纵向居中」。

性能提示：前景遮罩是一次 `drawRect`，不再让整个前景 layer 走 `alpha < 1` 的离屏透明度合成；但仍保留原有 `graphicsLayer` 做整页缩放、平移与圆角裁剪。侧边栏已无 `RevealShade` 黑罩绘制。若真机 reveal 性能有回退，优先用 Perfetto 对比「缩放+平移+裁剪+drawRect 遮罩」与额外离屏合成的帧耗时（见 §11）。 Round 36 起静态底幕不再跑 Haze；手机窄布局只有底栏按钮的 Haze（源=抽屉底板+未遮罩列表行、默认质量、仅 START 可见时挂载）与弹出菜单的 Haze；窄抽屉不再提前淡出，列表视口在按钮下缘截止。Round 37 最终 API34 实测开合 5–8 janky/105–107、p50 31–36ms、p95 34–48ms；稳定拖动 0–1 janky/119、p50 29–30ms、p95 32–34ms（`artifacts/r54-gfx-drawer.txt` / `r54-gfx-drag.txt`）。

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
- 越界时前景的 `translationX`/补片视差仍用原始 `fraction`（0.079 的位移会真实多滑出约 24dp，再被遮罩整理成干净的根背景）；scrim 与缩放被 `p` 钳制不超过 40% / 不低于 fitScale。

`revealRubberBandInverse` 是上述映射的逆函数：`raw = (limit / resistance) · atanh(overshoot / limit)`，在极限附近夹到 `0.9999 · limit` 保证有限。它用于弹簧期间维护 `rawFraction`：回弹中再抓住页面时，第一段拖动从当前屏幕帧继续，不会跳变（测试覆盖：`raw = 1.7` 释放 → 回弹中途 `dragFraction` 反算回同一个 `fraction`）。

## 4. 松手判定

`revealReleaseOpen(fraction, velocityPxPerSec, flingThresholdPx, released, initialOpen)`（Round 38 调整关闭判定）：

1. 未收到 up（手势被取消）：回到起始状态 `initialOpen`；
2. 速度绝对值 ≥ **400dp/s**（`RevealFlingThreshold = 400.dp`，对齐 main）的 fling：按方向开/关；
3. 否则按方向分别判断（`revealTransformProgress(fraction)` 饱和到 `[0,1]`）：
   - 关闭 → 打开：`fraction ≥ .18` 才开（`RevealOpenThreshold = .18f`，Round 39 与关闭阈值对称）；
   - 打开 → 关闭：按「从全开拉回了多少」判断，`(1 − fraction) ≥ .18` 即关（`RevealCloseThreshold = .18f`；含 `1e-5` 浮点容差），拖到 `fraction ≤ .82` 就关。

因此小幅回拉（约 18% 抽屉宽）或轻甩（≥400dp/s）即可关闭，不再像旧版必须从 `fraction=1` 拖过全局 `.25` 才关。松手速度与目标方向一致时会作为 `initialVelocity` 交给 `settle()` 弹簧（见 §5），轻甩不会在松手点停住。`16dp` 边缘让位、`1.15×` 斜向阈值、横向起手阈值 `0.55×touchSlop`（Round 37；抓到方向后用按住点以来的总位移换算，不再扣 slop）、每帧 `consume()`、`yieldAt`（输入栏/滚动条区域不抢手势）、`canDrag`、`canStart/canEnd`、`onDragCaptured` 均未改。

## 5. 落位弹簧（Round 34：普通松手不回弹，仅手动越界回弹）

`settle(side, open, initialVelocity = 0f)`（Round 39：`RevealSettleStiffness = 260f`）：

```
manuallyOverscrolled = fraction < 0f || fraction > 1f
damping = if (manuallyOverscrolled) 0.76f else 1f
spec = spring(dampingRatio = damping, stiffness = 260f,
              visibilityThreshold = if (manuallyOverscrolled) 1e-4f else null)
Animatable(fraction).animateTo(
    targetValue = if (open) 1f else 0f,
    animationSpec = spec,
    initialVelocity = initialVelocity,   // 仅与目标方向一致的松手速度（fraction/秒）
) {
    fraction = value                 // 不 clamp：手动越界释放仍允许越过目标再回来
    rawFraction = revealRubberBandInverse(value)
}
fraction = end; rawFraction = end    // 精确落位
if (!open) side = null
```

- **普通松手（fraction ∈ [0,1]）**：ζ = 1 临界阻尼（k=260，曲线比旧 k=400 更缓），打开/关闭都**无过冲、无回弹**；关闭时不再越过 0 再弹回（用户 Round 34 明确要求「关闭回弹效果，只保留手动的超界回弹」）。从 0.3 松手打开 → 单调落到 1.0；从 0.7 松手关闭 → 单调落到 0.0 并清 `side`（`min(samples) ≥ 0`）。
- **手动越界松手（fraction < 0 或 > 1）**：保留欠阻尼 ζ = 0.76（0.72–0.82 区间）/ k = 400，回弹可见（k=260）。由于越界最多 8%，回弹峰值常小于 Compose 默认的 0.01 visibilityThreshold，会在峰值提前吸附而「看不见回弹」；因此只对这次手动越界动画把阈值降到 `1e-4`。从越界 1.6（视觉约 1.079）松手 → 回到 1 附近并轻微越过再落 1；从拉过 0（约 −0.057）松手关闭 → 越过 0 到正侧再落 0，随后清 `side`。
- 关闭/全开后 `fraction` 与 `dragFraction` 都精确等于 0/1（JVM 测试用假 `MonotonicFrameClock` 驱动真实 `Animatable` 验证）；阈值、fling、取消手势回到起始不变。
- 缩放与前景遮罩只读 `fraction`，与落位动画同帧变化；全开时 `scale=fitScale`（`(H − 2·max(status, nav))/H`，整页缩到上下等高的系统栏边界内）、`translationY=0`、`alpha=1`、`scrim=0.40`；关闭时 `scale=1`、`alpha=1`、`scrim=0`、`side=null`。
- **拖动/落位性能**：Round 34 起，前景的 40% 遮罩与 1dp hairline 从页面 layer 的 `drawWithContent` 移入独立 `graphicsLayer` 子层（`RevealForegroundOverlay`）；拖动时只有这个小 overlay 子层重新录制，页面内容 layer 只更新 scale/translation/shadow 属性，不再每帧整页重录/重栅格化。拖动中 `state.fraction` 只在 layer/draw 阶段读取，不触发组合重组。

## 6. 圆角补片遮罩（Reveal 路径：START 与手机 END，整页等比缩小下的几何）

**Round 32 当前**：START 的 28dp 圆角补给与系统栏带由静态全屏抽屉底幕统一提供（见追加⑩、§2）；underlay 仍按 `base + 28dp overhang` 布局，但背景透明，不再自己画补片/壁纸/玻璃；`startBackdrop != null` 时 `RevealScaffold` 跳过 START 的 strip mask，圆角缺口透出的是同一块底幕。END（手机窄屏）仍由 `RevealEndCornerBackdrop` 复刻消息索引面板底板，并由 `revealStripMaskRects` 遮住包围盒外的部分。下文关于补片的描述保留为历史/END 路径。补片原本只在「前景圆角缺口」里可见。Round 12 最终整页等比缩小后，页面包围盒在系统栏边界内收（上下各让出系统栏），越界拖开时页面与抽屉之间也会露缝——若不处理，补片（壁纸/玻璃/底栏渐变）会在系统栏区和缝隙冒出窄条。`revealStripMaskRects` 用与前景相同的 `fitScale`/系统栏偏移几何把这些区域刷成根背景；补片在圆角缺口处照常可见。

> 本节只适用于 Reveal 路径（START 与手机 END）。平板/宽屏 END 是覆盖层：没有 underlay 补片、没有 `RevealEndCornerBackdrop`、也没有补片遮罩；scrim/面板的几何见 §12。

`revealPoseGeometry` 计算当前帧的纯几何（px）：

| 量 | 公式（LTR START；其余镜像/平移） |
| --- | --- |
| 页面横向 | `pageLeft = U·f`（贴边缩放，`U = 抽屉宽`）；`pageRight = pageLeft + s·W`，`s = 1 − (1 − fitScale)·p` |
| 页面纵向 | `pageTop = (1 − s)·H/2`、`pageBottom = H − (1 − s)·H/2`；生产 fitScale 取 `(H − 2·max(status, nav))/H`，全开时 `pageTop = pageBottomGap = max(status, nav)`（上下等高）；默认 `fitScale=1` 的旧测试退化为 `pageTop=0`、`pageBottom=H` |
| 补片横向 | Round 34 起 `stripLeft = U − U·(1 − f) = U·f = pageLeft`（underlay 与页面同速，补片紧贴页面贴抽屉侧边缘）；`stripRight = stripLeft + 28dp`。历史 0.22 视差已移除 |

`revealStripMaskRects` 返回「补片 ∖ 页面包围盒」的矩形（当前最多 4 个：顶部系统栏区、底部系统栏区、越界拖开时的左/右接缝）。`RevealScaffold` 在 underlay 与前景之间用一个 `matchParentSize` 的 `drawBehind` 先把这些矩形刷成 `backdropColor`（根背景色）：

- 页面包围盒内部（含四个圆角缺口所在区域）不动 → 补片继续透过圆角缺口显示，问题 7 的连续性保留；
- 页面外（顶部/底部带、越界缝隙）→ 先盖成干净的根背景，不会出现 28dp 宽的壁纸/渐变尾巴；
- Round 12 最终：页面包围盒在系统栏边界内收，顶部/底部系统栏区由该遮罩刷成 `backdropColor`，所以系统栏后只看到整块抽屉背景，不会出现 28dp 宽的补片尾巴；
- 计算在绘制阶段读 `state.fraction`，拖动/回弹只触发重绘，不重组。

### 6.1 整页等比缩小到系统栏之间（Round 12 最终）

整页缩小时顶部/底部会露出系统栏高度。Round 7–10 曾用 90% 居中缩小 + 5%H 带，先后尝试「用页面背景/壁纸填带」「用抽屉表面填带」，用户仍反馈像多出来/露馅；Round 11 改为全高贴边，用户指出不是官方效果；Round 12 中途改为原尺寸在系统栏内缩（裁剪），用户指出「你是直接裁切」。**最终 Round 12：整页等比缩小到系统栏之间，内容一起变小**：

- `RevealScaleReduction = 0f` 仅作纯函数默认回退；生产 `cardFitScale = revealFitScale(maxHeightPx, statusBarInsetPx, navigationBarInsetPx) = (H − 2·max(status, nav))/H`。`graphicsLayer`：`scaleX = scaleY = 1 − (1 − cardFitScale)·p`（整页含内容等比缩小），**`translationY = 0`**（上下对称，页面垂直居中），`originY = 0.5`；全开时 `pageTop = pageBottomGap = max(statusBar, navigationBar)`（上下等高），圆角落在等高边界；抽屉背景（`backdropColor`）铺满全屏（含状态栏/导航栏后面）。
- `ChatScreen` 不传 `bandBackdrop`；`bandBackdrop` 参数、`revealPageBandRects` 与带内 scrim 仅作为 Round 7–10 的可选 API/历史测试保留，生产路径为空。
- 聊天页整页缩到系统栏之间；抽屉侧（START 左边 / 手机 END 右边）保留 28dp 圆角 + 投影 + 1dp rim；页内叠 **40% 主题遮罩**（浅色白/深色黑）；**侧边栏自身没有遮罩/压暗**（Round 13 删除 `RevealShade`）；系统栏区域显示整块抽屉背景。
- 平板/宽屏 END 仍为覆盖层（§12），与 START 的整页缩放 Reveal 无关。
- 证据：`artifacts/r12-reveal-fixed2.png`（全开抽屉：整页等比缩小到系统栏之间、底部/顶部系统栏区域整宽同色、侧边栏无压暗）；`artifacts/r12-reveal-mid2.png`（拖到一半：侧边栏亮度不变、页面左/下缘投影已出现）；`artifacts/r12-reveal-end.png`（右侧大纲对照，底部无接缝）。`artifacts/r12-reveal-scaled.png` 为修侧边栏压暗/底幕/投影连续性之前的版本；`r12-reveal-inset.png`（原尺寸裁剪版）、`r11-reveal-fullheight.png`（全高贴边中间版）仅作历史；`r11-reveal-drawer.png`、`r10-reveal-*.png`、`r7-reveal-scrim.png` 为更早历史。

边界：

- `f = 1`（当前）：`pageTop = max(status, nav)`、`pageBottom = H − max(status, nav)`；生产 START 有 `startBackdrop` 时 strip mask 跳过（补片/底幕同面）；无底幕时 mask 把上/下系统栏区里补片的部分刷成 `backdropColor`。页面包围盒内的抽屉侧圆角缺口仍由补片填充；没有 5%H 带。
- 搜索页 `startFraction = 1`（全宽搜索抽屉）：`U = W`，容器 `W + 28dp` 仅多出屏幕外部分（根 `clipToBounds` 裁掉），内容仍全宽；Round 10 修正超宽子项被居中的问题后，页面固定从 x=0 开始，补片完全在屏幕外，见 §6.2。`f` 在 (0,1) 拖回搜索页时补片随视差移动，遮罩保证它只在圆角缺口/页面内显示。
- `f < 0`（关到最左还继续拉）：页面整体左移，右侧露根背景；系统栏区与越界侧缝按同一几何处理，补片不会在页面外露条。
- `f > 1`（开到最右还继续拉）：页面右移，与抽屉出现 `0.78·U·(f−1)` 的缝（最大约 19dp）；遮罩把补片在这条缝里的部分刷成根背景，圆角内仍保留补片（与上一帧连续）；侧边栏保持原亮度（不再压暗）。
- END / RTL：用同一 `revealPoseGeometry`（`side`、`ltr` 区分；生产传 `fitScale` 与系统栏偏移）；测试对 4 种组合 × 11 个 fraction 采样验证「遮罩 == 补片在页面包围盒外的部分」，默认 fitScale=1 时 `pageTop == H − pageBottom`（垂直居中）对所有 f 成立。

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
- **前景内容**：平移 + 整页缩放 + 纵向偏移都在 `graphicsLayer`，Compose 的命中测试与 `boundsInRoot` 会应用 layer 变换；Round 12 整页缩到系统栏之间（fitScale≈0.95），输入栏、消息滚动与按钮的视觉/命中一致。
- **关闭层**：`RevealDismissLayer` 是前景的子节点，随整页一起缩放/平移（不改 alpha）；点击页面可见部分仍关闭抽屉；抽屉区域仍可交互。Round 12 最终页面上下让出系统栏区（系统栏带显示抽屉底幕），有顶/底带但仍不属于关闭层。这是「不把关闭层挪到 underlay 下方」的取舍——避免点搜索页空白处误关抽屉、避免改变旧行为。
- **平板 END 覆盖层**（§12）：前景的 `RevealDismissLayer` 在 END 覆盖层激活时退出（由覆盖层自己的 scrim 负责关闭），所以 a11y 里始终只有一个 `closeLabel` 节点；scrim 是 `matchParentSize()` 的 scaffold 子节点，只覆盖聊天 pane；面板自身有一个背景点击吸收层（`detectTapGestures {}`），点面板空白处不会穿透到 scrim 误关，条目点击/列表滚动仍由上层内容优先命中。覆盖层打开时 `yieldAt` 不再否决关闭拖拽（聊天输入栏在 scrim 之下，拖面板/任意处右滑都能收回大纲）；关闭状态下的打开手势仍受 `yieldAt` 保护。`LaunchedEffect(endOutlineOverlay)` 在旋转/分屏跨过 600dp 断点时先 `reveal.close()`，避免半途从 Reveal 表现跳成覆盖层。
- **a11y**：`RevealForegroundPage` 在揭示时 `clearAndSetSemantics {}`，underlay 隐藏时 `hideFromAccessibility()`；补片/遮罩没有语义节点；`closeLabel` 仍在关闭层。代码未新增/删除可访问性语义。
- **性能**：没有新增每帧重组——`fraction` 只在 `graphicsLayer`、补片遮罩 `drawBehind`、（可选）`bandBackdrop` 的 `drawBehind` 与前景 `drawWithContent` 读取（draw/layer 阶段）；`side` 的读取沿用原来的挂载条件。动画由 `Animatable` 的 spring 驱动，与旧版同一条路径；补片遮罩最多 4 个 `drawRect`，可选 `bandBackdrop` 最多 2 个 `drawRect` + 壁纸绘制（当前未使用），前景遮罩 1 个 `drawRect`；不再改前景 alpha，避免整层离屏透明度合成。
- **覆盖层性能**：面板在 `prepared` 后预热挂载（离屏、alpha 0、清空语义），首次打开不冷组合；滑动/回弹只改 `graphicsLayer.translationX` 与 scrim 的 `drawBehind` alpha，不重组聊天页；聊天页在覆盖层打开期间完全没有 scale/alpha/clip/translation——没有离屏合成，也没有体积重绘。面板只有一个带投影/圆角裁剪的 layer。

## 9. 边界情况清单

| 场景 | 行为 |
| --- | --- |
| 拖动 0 → 1 | 线性平移 + 整页等比缩到 fitScale + 纵向偏移到系统栏之间 + 页内遮罩 0→0.40（p 线性）；投影随进度 0→12dp 从第一帧就在；侧边栏全程不压暗；圆角补片随视差移动并继续填角 |
| 松手开（≥.25 或 fling 正向） | 欠阻尼弹簧冲过 1.0 约 2.5% 位移后精确落 1；scale/scrim 在越界期间钳在 0.9/0.40；越界只体现在平移/遮罩接缝 |
| 松手关（<.25 或 fling 反向） | 弹簧到 0，可能短暂 <0（页面略向左/右弹），精确落 0 并清 `side`；scrim 精确回 0、页面 alpha 恒 1 |
| 越界开（>1） | 视觉 fraction 上限 1.08；反向拖立即回卷；松手弹回 1 |
| 越界关（<0） | 视觉 fraction 下限 −0.08；松手弹回 0；期间缩放/透明度保持 100%/1.0 |
| 回弹中再抓 | `dragFraction = inverse(fraction)`，首帧拖动连续、无跳变；旧弹簧被取消 |
| 手势取消 | `revealReleaseOpen(!released)` 返回 `initialOpen`，从当前（可能越界）位置弹回起始态 |
| 搜索展开 / 从搜索结果左缘滑回搜索页 | `startFraction=1`：`base=W`、内容全宽；容器多出的 28dp 被根裁掉；补片不进入可见区；遮罩在拖回过程中按包围盒规则处理 |
| 右侧消息索引（END）— 手机窄屏（窗口 <600dp） | Reveal 路径：默认 `.40`；尾部补片/遮罩；聊天页整页等比缩到系统栏之间 + 40% 主题页内遮罩（浅色白/深色黑）+ 投影连续；面板布局宽度 = `0.40·W` |
| 右侧消息索引（END）— 平板/宽屏（窗口 ≥600dp） | **覆盖层**（§12）：聊天页恒等（scale 1 / alpha 1 / translation 0 / 无圆角裁剪与投影）；面板宽 `0.40·聊天pane`，从物理终点侧滑入，单层 12dp 投影 + 28dp 内侧圆角 + 1dp rim；scrim 只覆盖聊天 pane（0→34% 跟手）；拖拽/点击 scrim/返回/选条目关闭；越界时面板与 scrim 钳在两端 |
| RTL | 平移、缩放原点 X、补片左右、遮罩几何全部镜像（测试覆盖 4 种 side × ltr 组合） |
| 宽屏（≥600dp） | 常驻左侧栏不由 `RevealScaffold` 负责（RootScreen `RootWideSidebarContent` + 共享壁纸，未改）；START 不走 reveal（`historyUnderlay = null`）；START 在竖屏平板（RootScreen 仍按窄屏布局）保持原 Reveal 动效；END 走覆盖层 |
| 输入栏/面板/键盘打开时揭示 | `yieldAt` 未改；输入栏仍在页面内随页面缩放（居中缩小）；`navigationBarsPadding()/imePadding()` 未改 |
| 多选底栏/换主题/旋转/动态字号 | 不影响 `fraction` 状态；`selectionMode` 仅影响 `RootScreen` 补片渐变高度（未改） |

## 10. 测试

`app/src/test/java/com/simplechat/app/ui/chat/RevealGeometryTest.kt`（41 项，全部纯 JVM，无 Robolectric/设备）：

- 问题 7 回归：28dp 圆角/补片宽度、容器 = base+corner、视差基宽、搜索全宽、overhang 上下界。
- 变换：`revealForegroundScale`（默认 fitScale=1 时 0→1；传 fitScale 时 0→fitScale；越界钳制、连续单调）；`revealFitScale` / `revealSymmetricInsetPx`（对称/不对称系统栏：全开 pageTop=pageBottomGap=max(status, nav)；约 95%/92.5%）；`revealForegroundAlpha` 恒 1；`revealForegroundScrimAlpha`（0→0、.25→.10、.5→.20、.75→.30、1→.40；越界钳在 [0,.40]；连续单调、1:1 跟 fraction、NaN/Inf 安全）；`RevealForegroundOriginY = 0.5`；`revealForegroundOriginX` 的 4 种 side/RTL 组合；`revealPageShadowPx`（0→0、拖动首帧即 >0、.5→6dp、1/越界→12dp、NaN 安全）。
- 几何：`revealPoseGeometry` 默认 `fitScale=1` 时保持旧全高断言（START/END/RTL 4 组合 × 11 个 fraction：垂直对称、圆角缺口覆盖、遮罩 = 补片在页面包围盒外的部分、f=1 有两条等高遮罩带）；生产传 `fitScale` + 系统栏偏移后 `pageTop = (1−s)·H/2 + offset`、`pageBottom = H − (1−s)·H/2 + offset`，全开对齐系统栏（`fit scale and centre offset ...` 用例）。
- 大纲宽度：`.40`、比 `.36` 宽 `0.04W`、END 几何使用新宽度、START 抽屉宽度不变。
- 橡皮筋：区间内恒等、越界初始 ~30%、上限 8%、连续单调、逆函数往返（含饱和尾部 round-trip）、`dragFraction` 无粘滞。
- 释放规则：打开 `.25` 阈值、关闭 `.18` 回拉阈值（`.82` fraction）、fling（≥400dp/s 按方向）、取消手势回到起始、越界 release。
- 落位弹簧：普通释放 ζ=1（无过冲）；手动越界释放 ζ ∈ [0.72, 0.82]、k=400、理论超调 1%–5%，并断言阈值降到 1e-4。
- `RevealState`（真实 `Animatable` + 假 `MonotonicFrameClock`）：普通开/关释放无过冲并精确落 1/0（scrim 随之单调到 0.40 / 0；关闭后清 `side/target`）；手动越界打开会轻微越过 1 再落 1、手动越界关闭会越过 0 再落 0；取消手势回到起始；`reset()` 清 `fraction/dragFraction`；回弹中再抓连续且旧动画不再推进。
- **平板 END 覆盖层（8 项）**：`END becomes an overlay from 600dp window width and phones keep the reveal`（599→false、600→true 边界）；`tablet END keeps the chat page completely stationary at every fraction`（END + endOverlay 在 -0.075..1.075 每档 × LTR/RTL：`transforms=false`、scale=1、alpha=1、fraction=0、translationX=0；null side 同样恒等）；`phone END still uses the reveal motion and tablet START keeps it too`（手机 END 仍 1−.1f / 1−.2f / −W·.4·f；START 在两种 endOverlay 下仍缩放/透明/位移；`revealTransformsPage` 矩阵）；`tablet END panel slides in from the end edge and rests flush at fully open`（面板宽 = pane·.40、LTR rest [W−pw,W] / closed [W,W+pw]、RTL 镜像、.5 半程、越界钳在两端、0..1 单调且始终贴边、不同 pane 宽度与奇数宽度）；`END overlay scrim covers only the chat pane and fades with the drag`（scrim=[0,pane] 恒定、0→.17→.34、越界钳制、单调、不覆盖 pane 之外）；`END overlay is layered above the chat page with rounded leading corners and one shadow`（`ScrimZ>0`、`PanelZ>ScrimZ`、28dp 圆角、12dp 单层投影、仅平板 END 恒等）；`tablet END drag drags the panel out, and closing by drag or back lands exactly closed`（拖到 .5 面板半程、松手弹到 1 并贴边、拖回 .2 松手 < .25 关闭、`close()`/返回路径滑出并精确落 0、全程聊天页恒等）；`tablet END overdrag follows the rubber band in state while panel and scrim clamp at the edges`（>1 / <0 越界 state 仍在 ±8% 内、面板/scrim 钳在两端、松手精确回 1/0、聊天页恒等）。

运行：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:compileDebugKotlin
.\gradlew.bat :android-app:testDebugUnitTest --tests "com.simplechat.app.ui.chat.RevealGeometryTest"
```

设备验收：Round 11 最终构建于 2026-12-31 23:37–23:47 跑过全量 **22 套 / 140 PASS**（`artifacts/r11-*.log`，一次通过；Round 10 的 `agentSwitches` 5s 超时记录保留在 `artifacts/r10-agentSwitches-flake.log`）。Round 12/13 的侧滑改动（整页等比缩小、侧边栏去压暗、START 整块底幕、投影连续）**只跑定向设备套件**（见 `artifacts/r12-nav-*.log` / `artifacts/r12-composer.log` 等；本轮按用户要求不再反复跑全量 22 套）。截图证据：`r12-reveal-fixed2.png`（浅色全开：聊天页整页缩小到系统栏之间、底部系统栏整宽同色、无侧边栏压暗）、`r12-reveal-mid2.png`（半开：侧边栏亮度不变、投影已出现）、`r12-reveal-end.png`（右侧对照）；`r12-reveal-scaled.png`、`r12-reveal-inset.png`、`r11-reveal-fullheight.png` 为历史版本；`nav-results.png`（修复前）与 `nav-results-fixed.png`（修复后）记录搜索页横向对齐。`RevealGeometryTest` 41 项全绿（Round 14 只跑该定向套件 + 模拟器截图 `r14-reveal-equal.png`，按用户要求未反复跑全量；上次全量 JVM 2691 / Rust 885 见 ARCHITECTURE）。
Round 32–33 验证：API34 模拟器（`Pixel_8_Pro`，Android 14，3 键导航）覆盖浅色红/蓝与深色蓝/绿/黄壁纸 + Haze 78% 亚克力，检查系统栏带/底栏区与抽屉同表面、无露壁纸；A/B 帧耗时见 `artifacts/r32-gfx-ab.txt` / `r33-gfx-footer.txt`；截图 `artifacts/r32-old-yellow-drawer.png`（修复前右缘露黄条）对照 `r32-yellow-dark-3btn-drawer.png`、`r33-blue-light-footer-acrylic.png`；High-level 回归：底部按钮行勾选/取消不透明度与亚克力、重启持久化（`r33-advanced-expanded.png` 等）。全量 JVM **241 suites / 2699 tests，0 failed / 13 skipped**（`artifacts/r33-jvm-full.log`）；按用户要求本轮未再跑 API29 设备全量套件。
Round 34 验证（API34 模拟器 `Pixel_8_Pro`，3 键导航；预置 20 条长消息会话 + 彩色图案壁纸）：
- 贴边布局：`artifacts/r34-attached-middrag.png`（半开时页面左缘与抽屉右缘重合、无页面压住抽屉）、`r34-attached-open.png`；`RevealGeometryTest` 41 项通过（新增逐 fraction 的相邻边贴边断言 + 无弹跳/仅手动回弹断言）。
- 滚动条：拖动坐标统一到消息视口（手势从外层 Layout 移到 backdrop Box，`ChatScrollBar` 量自己的 viewport 高度），滑块不再钻到输入栏下；连续按住拖动期间的稳定段 `0 janky / 105 frames`、p50 28ms、p99 34ms（`artifacts/r40-gfx-drag-steady.txt`）；完整拖动+松手含列表落位时 5–9 个 janky 帧/153–170（`r40-gfx-scrollbar.txt`），正常列表滑动为 1–6/185（`r37-gfx-normal-scroll.txt`）。（Round 34 曾把列表跳转改成「停顿 600ms 或松手才重排」并移除逐行触觉；Round 38 用户复核后**已恢复 main 行为**：跨行立即 `requestScrollToItem`，末行 `scrollToBottom`，拖动中内容跟手；跨行恢复 `TextHandleMove` 轻触觉；命中带 32dp→44dp、thin slop 12dp→20dp；手指落在命中带内时消息行抑制 hover/按压。）
- 全局模糊/菜单：删掉每面玻璃每帧数千个 4px 噪点 `drawRect`；（Round 34 当时临时把弹窗改静态亚克力、剩余 Haze 用 Performance 降采样；Round 35 已恢复实时模糊并改回 main 的默认质量 + noise 0，见追加 ⑫）；菜单长按 A/B（同机同数据）：旧版 19–27 janky/98–105 帧、p95 73–133ms，静态菜单后 11–14/88–89、p95 44–81ms（`artifacts/r34-gfx-menu.txt` vs `r42-gfx-menu.txt`）；用户气泡/输入栏/抽屉底板仍保留实时模糊。
- 全量 JVM 241 suites / 2699 tests，0 failed / 13 skipped（`artifacts/r43-jvm-full.log`）；按用户要求未跑设备全量套件。

Round 35 验证（API34 模拟器 `Pixel_8_Pro`，3 键导航；20 条会话 + 16 条历史会话 + 彩色图案壁纸）：
- 菜单恢复实时模糊（主分支风格半径/无噪点/默认质量）：13–16 janky / 107–115 帧、p95 34–61ms（`artifacts/r46-gfx-menu.txt`），对比旧版 19–27/98–105、p95 73–133ms；截图 `r46-menu-haze.png` 可见菜单后景为模糊色块、无清晰文字。
- 底栏按钮实时模糊：以「底板 + 列表行」为 Haze 源、仅 START 可见时建源；`r46-footer-haze-crop.png` 可见按钮玻璃质感、无文字透出；20 条会话/图案壁纸下滚动列表被模糊采样。
- 抽屉拖动：开合 8–18 janky / 99–111 帧、p95 44–69ms（`r46-gfx-drawer.txt`）；按住稳定拖动 2 janky / 108 帧、p50 34ms、p99 48ms（`r46-gfx-drag-steady.txt`）。
- 冷启动：录屏逐帧 `artifacts/r46-cold.mp4` + `r46-cold-contact.jpg` 显示 Splash 一直保持到设置/壁纸/首屏就绪，再用 320ms 交叉淡出到界面与壁纸（不再先闪默认页面或后跳壁纸）；返回/旋转不重复。
- 全量 JVM 241 suites / 2699 tests，0 failed / 13 skipped（`artifacts/r46-jvm-full.log`）。

Round 36 验证（API34 模拟器 `Pixel_8_Pro`，3 键导航；浅色主题 / 深色主题，30 条会话 + 彩色图案壁纸）：
- 水波纹：`r47-ripple.mp4` 抽帧 `r48-ripple-platform.jpg`，菜单项按下为整行圆角块 Material 波纹（不再是自绘圆）；默认 `sample = LocalRippleSampler.current`（null → 平台）。
- 底栏文字模糊（最终）：`r53-drawer.png` / `r53-footer-full-crop.png`——行 14–17 清晰完整，行 18 到按钮下方才被模糊（按钮内模糊、按钮外右侧仍清晰），没有提前淡出；`r53-bottomright-crop.png` 显示右下角底板连续、无缺块/接缝。
- 侧栏底板：`r53-drawer.png` 为预模糊静态底板 + 静态 tint（无整屏实时 Haze）；`r53-gfx-drawer.txt` 开合 6–10 janky/97–99、p50 36–38ms、p95 61–65ms；`r53-gfx-drag.txt` 稳定拖动 1–3 janky/118–119、p50 32–34ms、p95 38–42ms、p99 38–48ms。
- API 配置页：`r49-apipage2.png`（无 1/2/3 编号、测试连接为一条动作行）、`r49-apitest-crop.png`（失败结果作为该行副标题红字）。
- 全量 JVM **242 suites / 2703 tests，0 failed / 13 skipped**（`artifacts/r53-jvm-full.log`；新增 `SidebarStaticBackdropTest` 3 项、`FloatingGlassRecipeTest` +1 项）；Rust 未改（887）。

Round 37 验证（API34 `Pixel_8_Pro`，3 键导航；浅色与深色主题，30 条会话 + 图案壁纸）：
- 浮层对齐 main：`r54-drawer.png` / `r54-footer-crop.png` / `r54-pill-zoom.png`（浅色：按钮 card 底色 + 1dp outline + shadow.floating + 默认质量 Haze）、`r54-dark-footer-crop.png`（深色：去掉 7% 提亮，描边与单层投影可见）、`r54-menu.png`（菜单）、`r54-panel.png`（输入面板完整 outline 边框）。
- 本分支保留项：底栏「不透明抽屉底板 + 未遮罩列表行」Haze 源、静态预模糊底幕、列表视口在按钮下缘截止（不提前淡出）。
- 性能（默认 Haze 质量 + 跟手优化）：开合 4 janky/113–114、p50 32–34ms、p95 38–44ms、p99 40–48ms（`artifacts/r56-gfx-drawer.txt`；改前 `r54-gfx-drawer.txt` 为 5–8 janky、p99 150–200ms）；稳定拖动 0–1 janky/119、p50 27–28ms、p95 31–32ms（`artifacts/r56-gfx-drag.txt`）。
- 跟手：`r56-mid1.png` / `r56-mid2.png`（3s 慢拖中段，左抽屉分别半开约 150px / 475px，页面贴手指位移）、`r56-end-mid.png`（左滑打开右侧大纲并停在中间）。
- 全量 JVM **241 suites / 2698 tests，0 failed / 13 skipped**（`artifacts/r56-jvm-full.log`；对齐 main 删除 `DrawerFooterTintTest` 4 项与 `FloatingGlassRecipeTest` 薄底 1 项）；Rust 未改（887）。
- 壁纸铺满全屏：模拟器换回火车壁纸验证，整窗适配后右侧底幕/系统栏带与抽屉为同一张壁纸的连续裁片（`r55-drawer-train.png` 深色、`r55-light-train.png` 浅色、`r55-light-train-right-bottom.png` 右下角裁片）。

并行代理改主代码时若遇 `compileDebugKotlin` 失败，先确认错误是否来自其他人的文件；等其稳定后重跑即可（不要 clean）。

## 11. 已知限制 / 后续

1. **横向贴边**：当前缩放原点 X 不是页面中心（见 §2 备注）。若产品希望两轴完全居中，改 `revealForegroundOriginX` 为 `.5f` 并复核问题 7 的圆角补片观感/遮罩。
2. **顶/底带**：Round 12 最终整页缩到系统栏之间（`fitScale`），露出的上/下系统栏带由 `startBackdrop` 铺成抽屉底幕；无需 `bandBackdrop`（Round 7–10 遗留 API 保留但生产不传）。
3. **关闭层**：Round 12 最终页面上下让出系统栏带，关闭层随整页缩放/平移；若想「点外部关闭」，需要把关闭层移到 underlay 下方并接受搜索页空白处也会关闭的副作用，属于行为变更，未做。
4. **遮罩成本、透明度与颜色**：前景 alpha 恒 1，不再触发整层透明度离屏合成；改为页内 1 次 `drawRect` 主题遮罩（0→40%；浅色页白色、深色页黑色）。若需要更弱/更强，只改 `RevealForegroundScrimStrength`（当前 `.40f`）；颜色选择在 `revealScrimColor(pageLight)`，不要写死黑色。
   - 另：页面左缘 28dp 与抽屉补片（`RevealUnderlayOverhang`）重叠；前景现在 alpha 恒 1，页面左缘是不透明的，不会再透出补片的 40% 颜色。补片是问题 7 圆角连续性的实现细节，只在圆角缺口处可见；若将来仍看到左缘淡带，需要让 RootScreen 只在圆角缺口处绘制补片（超出本任务文件范围）。
5. **END 补片**仍复刻 `ChatMessageIndexPanel` 的底板（`pageColor + floatingGlassBackground(backdropColor, MESSAGE_INDEX, source=null)`）；若替换 end 槽位内容/改面板底板需同步。
6. **补片宽度固定 28dp**（= 圆角半径）；圆角随页面缩为 25.2dp，尚有 2.8dp 余量；若以后圆角/缩放比例改动，`RevealUnderlayOverhang` 与 `revealCornerOverhangPx` 的覆盖证明仍成立（取圆角最大值）。
7. **a11y 焦点**：缩放/裁剪/页内遮罩只作用于绘制层，不会改变语义树；揭示时前景整棵子树被 `clearAndSetSemantics {}`，与旧版一致。
8. **手势中断的极端情况**：若在 fling 速度极大时释放，`Animatable` 弹簧从当前 fraction 以初速 0 起步（与原实现一致，不继承手势速度），回弹视觉可能比惯性略慢；保持既有行为，未引入 Velocity 到 spring 的传递。
9. **导航栏**：Round 12 最终页面底边落在导航栏上沿，导航栏区域显示抽屉底幕（START 由 `startBackdrop` 整宽铺满，无竖向色差）；若在导航栏区域仍看到截断/错位，先检查导航栏 scrim / 输入栏底部 padding / SystemBars，本次未改那些文件。
10. **平板 END 覆盖层的宽度**：与手机一致取聊天 pane 的 40%（未加最小/最大宽度）。在超大平板（例如聊天 pane 全宽 1600dp）上会是 640dp 宽；若产品觉得过宽，可在 `revealEndOverlayGeometry` 里加 `coerceIn(min, max)`，同时把根手势的 END 行程（`width = size.width * endPart()`）改成同一个宽度，避免手指行程与面板位移不一致（测试需同步）。
11. **平板 END 覆盖层的越界**：`p` 被钳制，面板在 fraction ≥ 1 时贴边、≤ 0 时完全离屏，所以越界的橡皮筋只在 `RevealState.fraction`/`dragFraction` 里存在，视觉上不产生「再拉出一点」的位移（避免屏幕右缘露出缝）；松手后弹簧仍精确落 0/1。手机 END/START 的越界视觉不变。
12. **平板覆盖层的 scrim 只到聊天 pane 边界**：宽屏布局下 RootScreen 的 `Row` 还有水平安全区 padding（`windowInsetsPadding(safeDrawing.only(Horizontal))`），聊天 pane 右缘可能不等于物理屏幕右缘（刘海/挖孔横屏）；scrim 与面板以 pane 为边界，安全区条带保持原样（RootScreen 的布局行为，未改）。
13. **旋转/分屏跨过 600dp 断点**：`ChatScreen` 的 `LaunchedEffect(endOutlineOverlay)` 会在断点变化时先 `reveal.close()`（若当时正打开 END），避免页面在 Reveal 变换与覆盖层恒等之间瞬间跳变；START 的跨断点关闭仍由 RootScreen 负责。

## 12. 平板/宽屏：END 对话大纲覆盖层（task-26）

用户平板响应式要求：「注意平板下的壁纸是能延伸到侧边栏的，右侧边栏（对话大纲）变为聊天界面不动，在上一级盖上来」。

### 12.1 判定

- `RevealOverlayEndMinWidthDp = 600`；`revealEndOverlayForWindowWidth(windowWidthDp) = windowWidthDp >= 600`。
- `ChatScreen` 用 `LocalConfiguration.current.screenWidthDp`（**窗口**宽度，与 RootScreen 的 `wideChatLayout`/安全区/阅读列断点同源）计算 `endOutlineOverlay`，作为 `endOverlay` 传给 `RevealScaffold`。用窗口宽度而不是聊天 pane 宽度：宽屏布局下左侧常驻侧栏出现/收起（256dp）不会改变判定。不需要 RootScreen 传参。
- 结果：窗口 < 600dp（手机/窄窗）→ END 走 Reveal（整页 fitScale≈0.95、alpha 1 + .40 页内主题遮罩、系统栏对齐、位移/补片、投影连续；同 §2–§6）；窗口 ≥ 600dp → END 走覆盖层（本节）。**START 永远不受该开关影响**：宽屏布局下它由 RootScreen 的常驻侧栏负责，竖屏平板若 RootScreen 按窄屏布局则仍走 Reveal 动效。

### 12.2 聊天页：恒等不动

`RevealScaffold` 的前景 layer 现在通过纯函数 `revealPageMotion(side, fraction, endOverlay)` / `revealPageTranslationXPx(...)` 取运动：

- `revealTransformsPage(side, endOverlay) = side != null && !(endOverlay && side == END)`；
- 平板 END：`transforms = false` → 有效 fraction 0 → `scaleX = scaleY = 1`、`alpha = 1`、`translationX = 0`、`translationY = 0`、`transformOrigin` 无效、`shape/clip` 关闭（不切圆角）、hairline 不画、shadowElevation 0。聊天页的内容、壁纸、输入栏、hit 区域与原位完全一致——**在 scrim/面板下面完全没动**。
- 手机 END / 任意 START：`transforms = true`，与 §2 完全相同（缩放 1−(1−fitScale)·p、alpha 恒 1、scrim .40·p 且浅色白/深色黑、纵向偏移对齐系统栏、抽屉/大纲边贴边、位移用原始 fraction、圆角裁剪/hairline/投影随进度连续）。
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
- 打开：右侧向左滑动（沿用根手势：16dp 边缘让位、1.15× 斜向阈值、横向起手 0.55×touchSlop、`yieldAt` 输入栏/横向滚动区保护、`canDrag`）→ 同一个 `RevealState` 的 fraction / 橡皮筋 / `.25` 打开阈值 / 400dp/s fling；面板随手指滑入、scrim 随手指变暗；普通松手用临界阻尼（ζ=1，无回弹）落到 1；手动拖过 1 再松手才保留欠阻尼回弹（ζ=.76）。面板边缘始终贴着页面边缘。
- 拖动关闭：在面板（任何位置，包括覆盖在聊天输入栏上的区域——覆盖层打开时 `yieldAt` 不再否决）或 scrim 上向右拖 → fraction 1→0，面板滑出、scrim 变淡；松手时回拉 ≥18%（fraction ≤ .82）或反向 fling（≥400dp/s）→ 弹簧落 0 并清 `side/target`，否则弹回 1。手机/START 的 `yieldAt` 行为不变。
- 点击 scrim / 点聊天区域 → `state::close()`；系统返回 → `RevealEndBackHandler`（`target == END` → `reveal.close()`）；选中条目 → `ChatMessageIndexPanel` 的 `onClose`（→ `reveal.close()`）后按行 key 滚动聊天列表并 `onScrolledAwayFromBottom` —— 全部沿用原有回调与语义；关闭动画滑出后 `side == null`，scrim 卸载、面板离屏隐藏、聊天页一直是恒等状态，无恢复跳变。
- 打开时前景聊天页的 a11y 子树继续被 `RevealForegroundPage` 的 `clearAndSetSemantics {}` 清掉；面板/条目/scrim 语义正常。`onDragCaptured`（开合拖拽起手）仍会收起输入面板/键盘。
- 左侧常驻侧栏在宽屏下不被 scrim 遮挡、保持可点：若用户在「对话大纲」打开期间从左侧栏切换/新建了会话，`ChatScreen` 的 `LaunchedEffect(vm.currentConversationId)` 会 `reveal.close()` 收起覆盖层（避免大纲盖着新会话停在上一级）；手机 END 打开时侧栏不可达、点大纲条目只滚动当前会话，不会触发。
- 打开 `.25` / 关闭回拉 `.18` 阈值、400dp/s fling、16dp 边缘、每帧 `consume()`、取消手势回起始、`reset()`、`open()`/`close()` 语义（Round 38 阈值与速度交接见 §4/§5）。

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
#   ④ 拖动面板任意位置向右可跟手滑出并关闭（松手 <18% 或反向 fling 关；≥18% 弹回）；
#   ⑤ 点聊天区域（scrim）关闭；系统返回键关闭；点大纲条目 → 面板滑出 + 聊天列表滚到对应消息；
#   ⑥ 竖屏 800dp：无左侧常驻侧栏；START 抽屉仍为原 Reveal（缩放/透明/居中缩小）不回归。

# 3) 恢复并确认：
adb -s emulator-5554 shell wm size reset
adb -s emulator-5554 shell wm density reset
adb -s emulator-5554 shell wm size      # 应显示 Physical size / Override size 已清空
adb -s emulator-5554 shell wm density   # 应显示 Physical density / Override density 已清空
```

手机窄屏回归：同一 APK 在默认尺寸（<600dp）下 END 仍是 alpha 1 + 40% 页内主题遮罩（浅色白/深色黑）/ 整页等比缩到系统栏之间的 Reveal 动效（面板在聊天页下面、聊天页圆角 + 补片、无侧边栏压暗、投影连续）；START 抽屉、搜索全宽、右侧补片/圆角、宽屏常驻侧栏/共享壁纸都不变。
