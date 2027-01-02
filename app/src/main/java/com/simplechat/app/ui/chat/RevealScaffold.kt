package com.simplechat.app.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.theme.floatingGlassBackground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atanh
import kotlin.math.roundToInt
import kotlin.math.tanh

/*
 * B4 回迁：Simple_UI `RevealScaffold.kt` 的 **Simple 路径**（不搬 Liquid 光学）。
 *
 * 保留的历史资产（不要简化掉）：
 * - 前景页整页缩放/平移 + 圆角裁剪 + 从拖动第一帧随进度增长的 12dp 投影 / 1dp 轮廓线；
 * - 16dp 边缘让位（不抢 Android 系统返回手势）、每帧 consume、400dp fling 阈值、
 *   对称 `.18` 开合阈值、拖到一半松手取消时回到原状态；
 * - 两层 underlay 预热：首帧后再等两帧挂载，避免首次打开时 100–200ms 的组合卡顿；
 * - 前景被覆盖时 `clearAndSetSemantics {}` 清空整棵 a11y 子树，关闭层带 closeLabel；
 * - underlay 隐藏时 `hideFromAccessibility()` 并移出指针视口（只做变换、不重测）。
 *
 * 已删除 Liquid-only：OpticalFrame / LocalOpticalFrame、Offscreen 纹理缓存键、
 * LiquidShape 圆角。Simple 路径的圆角为 [RevealCornerRadius]（28dp，与简洁输入框
 * 一致），合成策略保持默认 Auto。
 *
 * 圆角缺口：前景被 [RevealCornerRadius] 裁掉后，缺口落在侧栏正常宽度之外；若那里
 * 只有 scaffold 的 backdropColor，就会露出与侧栏不连续的底色/纯色（问题 7）。因此
 * START underlay 的容器向屏幕中间多量出一个 [RevealUnderlayOverhang]，`start` 槽位
 * 自己把背景（壁纸/玻璃/底栏渐变）画满这 28dp、内容仍按抽屉原宽度布局；END 槽位的
 * 底部板由 [RevealEndCornerBackdrop] 复刻。见 [revealCornerOverhangPx] 的几何证明。
 *
 * 手势动效（用户第 3 项 + Round 12 官方客户端口径）：
 * - 前景「整页等比缩小 + 半透明遮罩」：p = clamp(fraction, 0, 1)；
 *   scaleX = scaleY = 1 − (1 − fitScale)·p，其中
 *   fitScale = (H − 2·max(statusBar, navigationBar)) / H（见 [revealFitScale]）。
 *   整页**含内容一起缩小**，不是把原尺寸页面裁掉上下；
 *   前景 alpha 恒为 1；改为在聊天页内叠加半透明遮罩
 *   （浅色主题白色、深色主题黑色——按页面亮度选择），
 *   scrimAlpha = [RevealForegroundScrimStrength]·p（0 → 0.40，由 fraction 逐帧
 *   驱动、越界钳制），只盖前景页、不盖抽屉/underlay；
 *   缩放原点的 X 取「贴着侧栏的那条边」（START 物理起点 / END 物理终点，RTL 镜像，
 *   见 [revealForegroundOriginX]），Y 取**页面中心**（0.5）；**不做 translationY**：
 *   上下间距对称取 `max(statusBar, navigationBar)`，全开时 pageTop = max(status, nav)、
 *   pageBottom = H − max(status, nav)，上下等高（Round 14 用户反馈「上下等高」）。
 *   圆角落在系统栏边界，上下露出的区域显示整块抽屉背景（含状态栏/导航栏后面），
 *   没有 5%H 带、也不裁剪内容。收起后回到 100%、alpha 1、零位移。
 *   遮罩画在前景页内部（内容与壁纸之上、hairline 之下），不影响 underlay 抽屉、
 *   系统导航/状态栏图标与输入法窗口。
 * - 越界阻尼：fraction 在 [0,1] 内等于手指行程；越过 0/1 时按
 *   overshoot = [RevealOverscrollLimit] · tanh([RevealOverscrollResistance] · excess /
 *   [RevealOverscrollLimit]) 压缩，初始只跟手约 30%，最多越界 8%（[revealRubberBand]）。
 *   RevealState 保存未受阻尼的 dragFraction，反向拖动立即回卷、无粘滞。
 * - 落位（Round 34）：普通松手（fraction 在 [0,1] 内）用临界阻尼 spring
 *   （[RevealSettleDamping] = 1）落位，**关闭/打开都不再回弹**；只有手动拖过
 *   0/1 的越界松手才用欠阻尼 spring（[RevealOverscrollReboundDamping]）保留
 *   可见的回弹。动画结束后 fraction/ dragFraction 精确写成 0 或 1，不会泄漏到
 *   下一次手势。开合判定仍由 [revealReleaseOpen] 保留原规则（对称 .18 阈值、
 *   400dp fling、取消手势回到起始状态）。
 * - 整页缩小后页面上下缩到系统栏边界之间（露出的是系统栏区域，后面是抽屉背景），
 *   越界拖开时还会在页面与抽屉之间露缝。补片（underlay 的 28dp 圆角背景延伸）只应
 *   透过圆角缺口可见；[revealPoseGeometry] / [revealStripMaskRects] 按同一 fitScale
 *   与系统栏偏移，算出补片落在页面包围盒之外的条带（上下系统栏区、越界侧缝）并用根
 *   背景色遮掉，避免壁纸/玻璃漏出窄条。`bandBackdrop` 是 Round 7–10 的兼容参数
 *   （当前生产不传）；传入时按同一几何在页面 x 范围内把上下条带重画成聊天页背景。
 *
 * 右侧「对话大纲」（MessageIndex）的默认宽度为 [RevealEndFraction]（0.40）；左侧历史
 * 抽屉仍由 `startFraction` 决定（通常 0.78，搜索展开到 1）。
 *
 * 平板/宽屏覆盖层（用户平板响应式要求）：窗口宽度 ≥ [RevealOverlayEndMinWidthDp]（600dp）
 * 时，END「对话大纲」不再做 Reveal 变换，而是**覆盖层**：聊天页保持原位（scale 1 / alpha 1 /
 * 无位移 / 无圆角裁剪、hairline 与投影），大纲面板从物理终点侧滑入盖在聊天页之上，左侧
 * 一条 scrim 只覆盖本 scaffold（= 聊天区；宽屏布局下就是聊天 pane，不盖左侧常驻侧栏及其
 * 壁纸）。面板内侧（朝向聊天的一边）28dp 圆角、单层 12dp 投影、1dp rim，风格与前景 sheet
 * 一致；手势/弹簧/橡皮筋/fling/.18 阈值/返回键/选中条目关闭全部复用同一个 [RevealState]。
 * 手机窄屏（窗口 < 600dp）的 END 仍走上面的 Reveal 动效；START 在任何宽度都走 Reveal
 * （宽屏常驻侧栏由 RootScreen 负责，本文件不参与）。
 */

/** Reveal an underlay at logical start or end; a captured gesture owns one side until release. */
enum class RevealSide { START, END }

/**
 * 聊天页在揭示手势中的圆角半径（此前 18dp，问题 7 反馈偏小）。
 *
 * 28dp 与简洁输入框的圆角一致；shape、hairline 与缺口补片的延伸量共用这一个值。
 */
internal val RevealCornerRadius = 28.dp

/**
 * 侧栏 underlay 在朝向前景的一侧额外绘制的背景宽度。
 *
 * 取最大可能值（= 圆角半径）：拖动中视差会让 underlay 的后退量小于缺口所需，最坏
 * 情况是打开完成（fraction = 1）时整段圆角都在侧栏原宽度之外。多出的部分始终被
 * 前景盖住或落在屏幕外，不会改变侧栏内容的布局宽度。
 */
internal val RevealUnderlayOverhang = RevealCornerRadius

/**
 * underlay 容器宽度 = 抽屉内容宽度 + 补片宽度。
 *
 * 容器可能比屏幕宽（搜索页把 startFraction 动画到 1 时）；scaffold 根节点
 * `clipToBounds()` 负责裁掉屏幕外的补片，内容仍保持全宽。
 */
internal fun revealUnderlayWidthPx(baseWidthPx: Int, overhangPx: Int): Int = baseWidthPx + overhangPx

/**
 * On-screen width reported by the START underlay slot. A full-width search
 * drawer's container is `screen + overhang`; Compose centres an oversized Box
 * child even when aligned CenterStart, which used to shift the whole search
 * page left by half the overhang (losing the left inset and exposing a strip of
 * backdrop on the right). Report only the parent's width so the slot stays
 * pinned to x=0; the inner content is still measured wider and the overhang
 * simply falls outside the scaffold's clip.
 */
internal fun revealUnderlayReportedWidthPx(slotWidthPx: Int, parentMaxWidthPx: Int): Int =
    slotWidthPx.coerceAtMost(parentMaxWidthPx).coerceAtLeast(0)

/**
 * 平移行程按抽屉自身宽度算：容器多出的补片不参与平移。Round 34 起
 * [RevealParallax] = 1，underlay 与前景同速（见下），页面边缘始终贴着抽屉边缘。
 */
internal fun revealUnderlayParallaxBasePx(containerWidthPx: Float, overhangPx: Float): Float =
    (containerWidthPx - overhangPx).coerceAtLeast(0f)

/**
 * 在揭示进度 [fraction] 时，侧栏原宽度之外还差多少背景才能填满前景的圆角缺口。
 *
 * 几何（LTR，START）：抽屉宽 W、圆角 r、underlay 与前景同速（[RevealParallax]
 * = 1，Round 34 贴边模型）。前景左缘 = W·f，侧栏内容右缘 = W − W·(1−f) = W·f，
 * 两者始终相接；页面圆角缺口区域由紧贴该边缘的 28dp 补片/静态底幕覆盖。
 * 保留该函数作为几何上界检查（当前实现下 needed 恒为 r，夹在 [0, r]）。
 */
internal fun revealCornerOverhangPx(drawerWidthPx: Float, cornerPx: Float, fraction: Float): Float {
    val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val needed = cornerPx - (1f - RevealParallax) * drawerWidthPx * (1f - f)
    return needed.coerceIn(0f, cornerPx)
}

/** Default width fraction of the right-hand conversation outline ("对话大纲", message index).
 *  Raised from .36 to .40 so the outline reads wider; the left history drawer is unaffected. */
internal const val RevealEndFraction = .40f

/**
 * Legacy fixed scale reduction. Kept for the pure geometry defaults/tests, but
 * **0**: the production reveal does not use a hard-coded shrink. Instead the
 * whole chat page is uniformly scaled so the top and bottom gaps are **equal**:
 * [revealFitScale] = (H − 2·max(statusBar, navigationBar)) / H. The page stays
 * vertically centred (originY = 0.5, no translationY), so pageTop = max(status,
 * nav) and pageBottom = H − max(status, nav) — 上下等高 (user request, Round 14).
 * Content shrinks with the page; no 5%H bands, no clipping. The drawer-side
 * 28dp rounded corners, 40% scrim, damping and overscroll stay unchanged.
 */
internal const val RevealScaleReduction = 0f

/**
 * Maximum overlay scrim opacity over the chat page at a fully revealed drawer: 40%.
 * Replaces the old foreground opacity change (alpha used to drop to 0.80). The chat
 * page keeps alpha = 1; the scrim opacity is a pure function of the reveal fraction,
 * so it tracks the drag/spring 1:1 and saturates on overscroll. **Colour is theme
 * aware**: white in a light theme, black in a dark theme (selected from `pageColor`
 * luminance), so the exposed bands blend into the page instead of turning grey.
 * Only the foreground page is covered (the underlay drawer, system bars and IME stay
 * untouched).
 */
internal const val RevealForegroundScrimStrength = .40f

/**
 * Vertical transform origin: the page's **centre** (0.5). The page shrinks around
 * its centre and is not shifted vertically: the symmetric gap is
 * max(statusBar, navigationBar), so top and bottom margins are equal.
 */
internal const val RevealForegroundOriginY = .5f

/**
 * Ordinary release settle: critically damped (ζ = 1) so closing/opening lands
 * without an overshoot bounce (user request: no close rebound).
 */
internal const val RevealSettleDamping = 1f

/**
 * Only a release that starts outside [0,1] — i.e. the user manually dragged
 * past an end — uses the under-damped ζ ≈ 0.76 spring so the rubber band
 * visibly rebounds. In-range releases never bounce.
 */
internal const val RevealOverscrollReboundDamping = .76f
internal const val RevealSettleStiffness = 260f

/**
 * Opening from closed: drag at least 18% of the drawer width to commit open.
 * Symmetric with [RevealCloseThreshold] so opening/closing do not have different
 * "critical points" (a 25% open threshold made short drags feel sluggish and then
 * snap open; a 260f settle spring keeps the post-release curve from rushing).
 */
internal const val RevealOpenThreshold = .18f

/**
 * Closing from open: the decision is based on how far the finger has pulled the
 * drawer away from fully open, not on the absolute fraction. A small 18% pull (or
 * a light flick over the lowered fling threshold) commits closed — previously the
 * absolute `.25` threshold required dragging ~75% of the way before it would close,
 * so reversing a tiny amount felt like it always snapped back.
 */
internal const val RevealCloseThreshold = .18f

/** Fling speed that decides direction regardless of distance (400dp/s, like main). */
internal val RevealFlingThreshold = 400.dp

/**
 * Rubber-band shape past either end: initial resistance (share of finger travel that
 * moves the page) and the absolute overshoot cap, in drawer widths.
 */
internal const val RevealOverscrollResistance = .30f
internal const val RevealOverscrollLimit = .08f

/**
 * Progress in [0,1] that drives scale/sink. Overscroll (fraction < 0 or > 1) saturates
 * here, so the page never grows past 100% at the closed end, never shrinks below
 * `fitScale` at the open end, and the transform is continuous across 0 and 1.
 */
internal fun revealTransformProgress(fraction: Float): Float =
    if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f

/**
 * Symmetric top/bottom gap of the revealed page: the larger of the status and
 * navigation bars. Using the larger bar on both sides keeps the page clear of
 * both system bars and makes the two margins **equal** (user request: 上下等高);
 * on devices where the navigation bar is much taller than the status bar the
 * top gap grows to match the bottom one instead of the page being off-centre.
 */
internal fun revealSymmetricInsetPx(statusBarPx: Float, navigationBarPx: Float): Float =
    maxOf(statusBarPx.coerceAtLeast(0f), navigationBarPx.coerceAtLeast(0f))

/**
 * Uniform scale that leaves equal top/bottom gaps of
 * [revealSymmetricInsetPx] = max(statusBar, navigationBar):
 * `(H − 2·inset) / H`. This makes the reveal a real shrink (content included)
 * instead of clipping the full-size page, and the page stays vertically centred.
 */
internal fun revealFitScale(screenHeightPx: Float, statusBarPx: Float, navigationBarPx: Float): Float {
    if (!screenHeightPx.isFinite() || screenHeightPx <= 0f) return 1f
    val inset = revealSymmetricInsetPx(statusBarPx, navigationBarPx)
    return ((screenHeightPx - 2f * inset) / screenHeightPx).coerceIn(0f, 1f)
}

/**
 * Foreground scale: 1 at rest → [fitScale] when fully open. Defaults to the
 * legacy fixed shrink (1 − [RevealScaleReduction]); the app passes the
 * system-bar fit scale computed by [revealFitScale].
 */
internal fun revealForegroundScale(
    fraction: Float,
    fitScale: Float = 1f - RevealScaleReduction,
): Float {
    val target = if (fitScale.isFinite()) fitScale.coerceIn(0f, 1f) else 1f - RevealScaleReduction
    return 1f - (1f - target) * revealTransformProgress(fraction)
}

/**
 * Foreground alpha: always 1. The current requirement is a **scrim overlay** instead
 * of changing the page's opacity, so this stays 1 at every fraction and is kept as a
 * named helper for callers/tests that assert the no-opacity-change rule.
 */
internal fun revealForegroundAlpha(@Suppress("UNUSED_PARAMETER") fraction: Float): Float = 1f

/**
 * Overlay scrim alpha: 0 at rest → [RevealForegroundScrimStrength] (0.40) when fully
 * open. Pure function of the same clamped progress as the scale, so it is frame-locked
 * to drag/spring and clamps on overscroll. The colour is white for light page colours
 * and black for dark page colours (see `RevealScaffold`).
 */
internal fun revealForegroundScrimAlpha(fraction: Float): Float =
    RevealForegroundScrimStrength * revealTransformProgress(fraction)

/**
 * Colour of the page scrim: a white veil on light pages (day theme) and a black
 * veil on dark pages (night theme). Keeping the scrim the same hue as the page
 * keeps the top/bottom bands of the centred shrink visually seamless instead of
 * turning them into grey bars. Both the phone reveal path and the tablet END
 * overlay use this colour.
 */
internal fun revealScrimColor(pageLight: Boolean): Color =
    if (pageLight) Color.White else Color.Black

/**
 * Horizontal transform origin of the foreground (fraction of page width) for [side].
 *
 * The edge next to the drawer is pinned so the shrinking page never detaches from the
 * drawer and never exposes the corner-backdrop strip along the seam:
 * START → physical start edge (left in LTR, right in RTL); END → physical end edge.
 */
internal fun revealForegroundOriginX(side: RevealSide, ltr: Boolean): Float = when (side) {
    RevealSide.START -> if (ltr) 0f else 1f
    RevealSide.END -> if (ltr) 1f else 0f
}

/**
 * Rubber-band map from raw drag travel (in drawer widths) to the visual reveal fraction.
 *
 * Inside [0,1] it is the identity. Beyond either end the excess is compressed by
 *
 *     overshoot = limit · tanh(resistance · excess / limit)
 *
 * so a small overdrag initially follows [RevealOverscrollResistance] (30%) of the
 * finger, then saturates asymptotically below [RevealOverscrollLimit] (8%) — the page
 * never travels more than one drawer width plus that cap. Continuous and monotonic;
 * at 0 and 1 the slope drops from 1 to [RevealOverscrollResistance] (no jump in value).
 */
internal fun revealRubberBand(rawFraction: Float): Float {
    if (!rawFraction.isFinite()) return 0f
    return when {
        rawFraction < 0f -> -revealOverscroll(-rawFraction)
        rawFraction > 1f -> 1f + revealOverscroll(rawFraction - 1f)
        else -> rawFraction
    }
}

/**
 * Inverse of [revealRubberBand]: the unresisted drag position that would show [fraction].
 *
 * RevealState keeps its drag base in these "finger" units while a spring settles, so
 * grabbing a rebounding page continues from the frame on screen instead of jumping back
 * into the rubber band (e.g. release at raw 1.5 shows 1.077; a new grab starts from
 * raw 1.5, not from 1.077 re-mapped through the band). Exact for every overshoot below
 * the [RevealOverscrollLimit] asymptote; the saturated tail is clamped to a finite
 * position just short of the limit (its exact raw travel is no longer recoverable, and
 * no longer needed once the spring is running).
 */
internal fun revealRubberBandInverse(fraction: Float): Float {
    if (!fraction.isFinite()) return 0f
    return when {
        fraction < 0f -> -revealOverscrollInverse(-fraction)
        fraction > 1f -> 1f + revealOverscrollInverse(fraction - 1f)
        else -> fraction
    }
}

private fun revealOverscroll(excess: Float): Float =
    (RevealOverscrollLimit * tanh(RevealOverscrollResistance * excess / RevealOverscrollLimit))
        .coerceIn(0f, RevealOverscrollLimit)

private fun revealOverscrollInverse(overshoot: Float): Float {
    // atanh is unbounded at the limit; clamp just below it so the drag base stays finite.
    val capped = overshoot.coerceIn(0f, RevealOverscrollLimit * .9999f)
    return RevealOverscrollLimit / RevealOverscrollResistance * atanh(capped / RevealOverscrollLimit)
}

/**
 * Release decision, preserving the pre-motion rules exactly:
 * - a cancelled gesture (`!released`) returns to the state it started from;
 * - a fling of at least [flingThresholdPx] opens/closes by its direction;
 * - otherwise the drag distance decides: opening needs [RevealOpenThreshold] of
 *   the drawer width; closing only needs [RevealCloseThreshold] pulled away from
 *   fully open (so a small reverse drag commits closed, and overdrag past 1/0
 *   still opens/closes).
 */
internal fun revealReleaseOpen(
    fraction: Float,
    velocityPxPerSec: Float,
    flingThresholdPx: Float,
    released: Boolean,
    initialOpen: Boolean,
): Boolean {
    if (!released) return initialOpen
    if (abs(velocityPxPerSec) >= flingThresholdPx) return velocityPxPerSec > 0f
    return if (initialOpen) {
        // A tiny epsilon so an exact 18% pull (fraction .82) reliably closes
        // despite Float rounding of 1f - .82f.
        !((1f - revealTransformProgress(fraction)) >= RevealCloseThreshold - 1e-5f)
    } else {
        revealTransformProgress(fraction) >= RevealOpenThreshold
    }
}

/**
 * Screen-space pose (px) of the foreground page and the active side's corner-backdrop
 * strip for one reveal frame. Pure so tests can verify the strip is only exposed at
 * the page's rounded corners under the shrink/sink transform.
 *
 * Foreground: slide by ±drawerWidth·fraction, then scale uniformly about the
 * drawer-adjacent edge and the **vertical centre** (no translationY). With the
 * production fit scale the top/bottom gaps are equal: max(statusBar, navBar).
 * With the default `fitScale = 1` (legacy/tests) the page stays full height.
 * Strip: the one-corner overhang of the underlay, which travels 1:1 with the page
 * (Round 34 attached-edge model).
 */
internal data class RevealPoseGeometry(
    val pageLeft: Float,
    val pageRight: Float,
    val pageTop: Float,
    val pageBottom: Float,
    val stripLeft: Float,
    val stripRight: Float,
)

internal fun revealPoseGeometry(
    side: RevealSide,
    fraction: Float,
    screenWidth: Float,
    screenHeight: Float,
    drawerWidthPx: Float,
    cornerPx: Float,
    ltr: Boolean,
    parallax: Float = RevealParallax,
    fitScale: Float = 1f - RevealScaleReduction,
): RevealPoseGeometry {
    val f = if (fraction.isFinite()) fraction else 0f
    val scale = revealForegroundScale(f, fitScale)
    val travel = drawerWidthPx * f
    val scaledWidth = scale * screenWidth
    val pageLeft = when (side) {
        RevealSide.START -> if (ltr) travel else screenWidth - travel - scaledWidth
        RevealSide.END -> if (ltr) screenWidth - travel - scaledWidth else travel
    }
    // Centred shrink about originY = .5; no vertical translation, so top and
    // bottom gaps are equal (symmetric inset folded into fitScale).
    val verticalInset = screenHeight * (1f - scale) * .5f
    val retreat = parallax * drawerWidthPx * (1f - f)
    val stripLeft = when (side) {
        RevealSide.START -> if (ltr) drawerWidthPx - retreat else screenWidth - drawerWidthPx - cornerPx + retreat
        RevealSide.END -> if (ltr) screenWidth - drawerWidthPx - cornerPx + retreat else drawerWidthPx - retreat
    }
    return RevealPoseGeometry(
        pageLeft = pageLeft,
        pageRight = pageLeft + scaledWidth,
        pageTop = verticalInset,
        pageBottom = screenHeight - verticalInset,
        stripLeft = stripLeft,
        stripRight = stripLeft + cornerPx,
    )
}

/**
 * Parts of the corner-backdrop strip that lie outside the foreground's bounding box:
 * the top and bottom bands created by the centered shrink, and (on overdrag past fully
 * open) the seam between the drawer and the page. RevealScaffold paints exactly these
 * rectangles with the root backdrop colour, so the strip's wallpaper/glass only shows
 * through the rounded corner cut-outs, which stay inside the page box.
 */
internal fun revealStripMaskRects(pose: RevealPoseGeometry, screenHeight: Float): List<Rect> {
    if (pose.stripRight <= pose.stripLeft) return emptyList()
    val top = pose.pageTop.coerceIn(0f, screenHeight)
    val bottom = pose.pageBottom.coerceIn(0f, screenHeight)
    val rects = ArrayList<Rect>(4)
    if (top > 0f) rects += Rect(pose.stripLeft, 0f, pose.stripRight, top)
    if (bottom < screenHeight) rects += Rect(pose.stripLeft, bottom, pose.stripRight, screenHeight)
    if (bottom > top) {
        val leftEnd = minOf(pose.stripRight, pose.pageLeft)
        if (leftEnd > pose.stripLeft) rects += Rect(pose.stripLeft, top, leftEnd, bottom)
        val rightStart = maxOf(pose.stripLeft, pose.pageRight)
        if (pose.stripRight > rightStart) rects += Rect(rightStart, top, pose.stripRight, bottom)
    }
    return rects
}

/**
 * The top/bottom bands between the centered/scaled page and the screen edges, limited
 * to the page's horizontal span. `bandBackdrop` fills these with the chat page's own
 * background/wallpaper so a centered shrink never exposes the sidebar/root colour at
 * the bottom (or top) of the screen. Empty when the page fills the full height or is
 * horizontally off-screen; side seams are intentionally excluded (they keep the
 * overlay/backdrop colour used to hide the corner strip).
 */
internal fun revealPageBandRects(
    pose: RevealPoseGeometry,
    screenWidth: Float,
    screenHeight: Float,
): List<Rect> {
    val left = maxOf(0f, pose.pageLeft)
    val right = minOf(screenWidth, pose.pageRight)
    if (right <= left) return emptyList()
    val top = pose.pageTop.coerceIn(0f, screenHeight)
    val bottom = pose.pageBottom.coerceIn(0f, screenHeight)
    val rects = ArrayList<Rect>(2)
    if (top > 0f) rects += Rect(left, 0f, right, top)
    if (bottom < screenHeight) rects += Rect(left, bottom, right, screenHeight)
    return rects
}

// ── tablet / wide-screen END overlay ────────────────────────────────────────────────

/**
 * Window width (dp) from which the right-hand conversation outline is presented as an
 * overlay above a stationary chat page instead of a reveal that shrinks/dims/slides the
 * page. 600dp matches the responsive breakpoint RootScreen uses for safe-drawing insets
 * and the reading-column cap (and Material's medium width class).
 */
internal const val RevealOverlayEndMinWidthDp = 600

/**
 * Pure layout decision for the END outline: true on tablets / wide windows (≥ 600dp),
 * false on phones (where END uses the same fit-scale whole-page shrink + theme scrim
 * + side slide as START).
 * ChatScreen passes `LocalConfiguration.current.screenWidthDp` (window width), so in the
 * wide layout — where ChatScreen occupies only the chat pane next to the persistent left
 * sidebar — the decision is still made from the window, exactly like RootScreen's
 * `wideChatLayout` / inset breakpoints.
 */
internal fun revealEndOverlayForWindowWidth(windowWidthDp: Int): Boolean =
    windowWidthDp >= RevealOverlayEndMinWidthDp

/** Scrim strength (alpha) of the END overlay at fully open; same 34% used by the
 *  Settings/Favorites page overlays. The colour follows the theme via
 *  [revealScrimColor] (white on light pages, black on dark pages). Multiplied by the
 *  clamped reveal progress. */
internal const val RevealEndOverlayScrimStrength = .34f

/** Scrim opacity for a reveal fraction: 0 closed → [RevealEndOverlayScrimStrength] at
 *  fully open, clamped on overscroll (never darkens further past 1, never fades in below 0). */
internal fun revealEndOverlayScrimAlpha(fraction: Float): Float =
    RevealEndOverlayScrimStrength * revealTransformProgress(fraction)

/** Corner radius of the overlay outline's leading (chat-facing) edge = sheet corner (28dp). */
internal val RevealEndOverlayCornerRadius = RevealCornerRadius

/** Single-layer elevation shadow of the overlay outline panel. */
internal val RevealEndOverlayShadow = 12.dp

/**
 * Foreground page shadow at full reveal. The elevation grows linearly with the
 * reveal progress ([revealPageShadowPx]) so the sheet carries a shadow from the
 * first dragged frame instead of popping one in at fraction > .995 (user report:
 * "投影是最后突然出现的，不是一开始就有的").
 */
internal val RevealPageShadow = 12.dp

/** Page shadow (px) for [fraction]: 0 at rest → [fullPx] at fully open, clamped on overscroll. */
internal fun revealPageShadowPx(fraction: Float, fullPx: Float): Float {
    if (!fullPx.isFinite() || fullPx <= 0f) return 0f
    return fullPx * revealTransformProgress(fraction)
}

/**
 * Paint order inside the scaffold. The stationary chat page, START underlay and phone END
 * underlays all stay at the default z = 0; the overlay scrim and the outline panel are
 * composed after the foreground and carry these explicit z values, so the panel is always
 * above the scrim, which is always above the chat page it covers.
 */
internal const val RevealEndOverlayScrimZ = 1f
internal const val RevealEndOverlayPanelZ = 2f

/**
 * Whether a reveal transforms the chat page for [side] in the current presentation.
 * END in overlay mode is stationary: scale 1, alpha 1, no translation, no rounded clip,
 * no hairline/shadow. START always transforms; phone END always transforms.
 */
internal fun revealTransformsPage(side: RevealSide?, endOverlay: Boolean): Boolean =
    side != null && !(endOverlay && side == RevealSide.END)

/** Effective page motion for one frame; identity (`scale=1, alpha=1, fraction=0`) when
 *  the page must stay put (END overlay or no active reveal). */
internal data class RevealPageMotion(
    val transforms: Boolean,
    val fraction: Float,
    val scale: Float,
    val alpha: Float,
    /** Black scrim opacity painted over the chat page; 0 in overlay/identity mode. */
    val scrimAlpha: Float = 0f,
)

internal fun revealPageMotion(
    side: RevealSide?,
    fraction: Float,
    endOverlay: Boolean,
    fitScale: Float = 1f - RevealScaleReduction,
): RevealPageMotion {
    val transforms = revealTransformsPage(side, endOverlay)
    val active = if (transforms) fraction else 0f
    return RevealPageMotion(
        transforms = transforms,
        fraction = active,
        scale = revealForegroundScale(active, fitScale),
        alpha = revealForegroundAlpha(active),
        scrimAlpha = revealForegroundScrimAlpha(active),
    )
}

/**
 * Foreground translationX (px) for one frame: exactly 0 when the page must stay put
 * (END overlay, no reveal), otherwise the existing travel: START → +pane·startFraction·
 * fraction (towards the physical end), END → −pane·endFraction·fraction, mirrored in RTL.
 * Uses the raw fraction so overscroll/rubber-band still moves the page by its overshoot.
 */
internal fun revealPageTranslationXPx(
    side: RevealSide?,
    fraction: Float,
    endOverlay: Boolean,
    paneWidthPx: Float,
    startFraction: Float,
    endFraction: Float,
    ltr: Boolean,
): Float {
    if (!revealTransformsPage(side, endOverlay)) return 0f
    val f = if (fraction.isFinite()) fraction else 0f
    val dir = if (ltr) 1f else -1f
    return when (side) {
        RevealSide.START -> paneWidthPx * startFraction.coerceIn(0f, 1f) * f * dir
        RevealSide.END -> -paneWidthPx * endFraction.coerceIn(0f, 1f) * f * dir
        null -> 0f
    }
}

/**
 * Screen geometry (px) of the tablet END overlay inside the chat pane [0, paneWidth]:
 * - resting panel: `panelWidth = paneWidth · endFraction`, flush with the physical end
 *   edge (LTR [W − pw, W], RTL [0, pw]);
 * - slide: clamped progress p → translation ±(1 − p)·pw from rest. At p = 0 the panel is
 *   completely outside the pane; at p ≥ 1 it is flush, so overscroll never opens a gap
 *   at the screen edge (the rubber band still exists in RevealState; the overlay visual
 *   saturates like the scale/alpha do);
 * - scrim: spans exactly the chat pane ([0, paneWidth]). In the wide layout the persistent
 *   left sidebar + its wallpaper live outside this scaffold (RootWideSidebarContent), so
 *   the scrim can never cover them; on tablets in the narrow layout the pane is the
 *   window and there is no persistent sidebar to protect.
 */
internal data class RevealEndOverlayGeometry(
    val paneLeft: Float,
    val paneRight: Float,
    val panelWidth: Float,
    val restingLeft: Float,
    val panelLeft: Float,
    val panelRight: Float,
    val scrimLeft: Float,
    val scrimRight: Float,
)

internal fun revealEndOverlayGeometry(
    fraction: Float,
    paneWidthPx: Float,
    endFraction: Float = RevealEndFraction,
    ltr: Boolean = true,
): RevealEndOverlayGeometry {
    val p = revealTransformProgress(fraction)
    val ef = if (endFraction.isFinite()) endFraction.coerceIn(0f, 1f) else RevealEndFraction
    val panelWidth = paneWidthPx * ef
    val slide = (1f - p) * panelWidth
    val restingLeft = if (ltr) paneWidthPx - panelWidth else 0f
    val panelLeft = restingLeft + if (ltr) slide else -slide
    return RevealEndOverlayGeometry(
        paneLeft = 0f,
        paneRight = paneWidthPx,
        panelWidth = panelWidth,
        restingLeft = restingLeft,
        panelLeft = panelLeft,
        panelRight = panelLeft + panelWidth,
        scrimLeft = 0f,
        scrimRight = paneWidthPx,
    )
}

@Stable
class RevealState internal constructor(private val scope: CoroutineScope) {
    var side by mutableStateOf<RevealSide?>(null)
        private set
    /** Visual reveal position in drawer widths. Inside [0,1] during a drag; an
     *  under-damped settle spring may briefly overshoot past 0/1 ("超界回弹"). */
    var fraction by mutableFloatStateOf(0f)
        private set
    var target by mutableStateOf<RevealSide?>(null)
        private set
    private var motion: Job? = null
    /**
     * Unresisted drag position in drawer widths. During a drag [fraction] is
     * [revealRubberBand] of this value, so reversing direction after overdragging
     * unwinds the rubber band immediately instead of memorising the resisted value.
     * While a settle spring runs it is [revealRubberBandInverse] of [fraction], so a
     * new grab continues from the rebounding frame. Not snapshot state: only the
     * gesture and [drag] read it.
     */
    private var rawFraction = 0f
    val active get() = side != null
    /** Base for the next drag delta: unresisted while overdragged, visual otherwise. */
    internal val dragFraction: Float get() = rawFraction

    fun open(side: RevealSide) {
        if (this.side != null && this.side != side) return
        settle(side, true)
    }

    fun close() { side?.let { settle(it, false) } }

    /** Drop the current reveal without animating; used when another page covers
     * the chat instead of waiting for a drawer-close spring to finish unseen. */
    fun reset() {
        motion?.cancel()
        motion = null
        side = null
        target = null
        fraction = 0f
        rawFraction = 0f
    }

    /** [value] is the unresisted drag position in drawer widths; the state applies
     *  the rubber band itself and keeps the raw value for the next delta. */
    internal fun drag(side: RevealSide, value: Float) {
        motion?.cancel()
        this.side = side
        rawFraction = if (value.isFinite()) value else fraction
        fraction = revealRubberBand(rawFraction)
    }

    internal fun settle(side: RevealSide, open: Boolean, initialVelocity: Float = 0f) {
        motion?.cancel()
        this.side = side
        target = if (open) side else null
        val end = if (open) 1f else 0f
        // A release inside [0,1] must not bounce; only a manual overscroll
        // release keeps the under-damped rebound.
        val manuallyOverscrolled = fraction < 0f || fraction > 1f
        val damping = if (manuallyOverscrolled) RevealOverscrollReboundDamping else RevealSettleDamping
        // The manual-overscroll excursion is only ≤8% of a drawer width, so its
        // first rebound peak is usually smaller than Compose's default 0.01
        // visibility threshold. Without a smaller threshold Animatable would
        // snap at that peak and the manual bounce would silently disappear.
        val spec = spring(
            dampingRatio = damping,
            stiffness = RevealSettleStiffness,
            visibilityThreshold = if (manuallyOverscrolled) 1e-4f else null,
        )
        // A grab during the spring continues from what is on screen.
        rawFraction = revealRubberBandInverse(fraction)
        motion = scope.launch {
            Animatable(fraction).animateTo(end, spec, initialVelocity = initialVelocity) {
                // Deliberately not coerced: a manual overscroll release with ζ < 1
                // rebounds past the target before landing exactly on 0/1.
                fraction = value
                rawFraction = revealRubberBandInverse(value)
            }
            // Land exactly on 0/1; never leak an overshoot or a stale drag base.
            fraction = end
            rawFraction = end
            if (!open) this@RevealState.side = null
        }
    }
}

@Composable
fun rememberRevealState(): RevealState {
    val scope = rememberCoroutineScope()
    return remember(scope) { RevealState(scope) }
}

/** Fixed underlay, translated foreground. Layout and draft state stay mounted.
 * Both underlays are pre-composed offscreen after the first frames; they stay
 * hidden from accessibility until selected. */
@Composable
fun RevealScaffold(
    state: RevealState,
    pageColor: Color,
    closeLabel: String,
    modifier: Modifier = Modifier,
    /** Read only from measure/draw/gesture lambdas so changing the reveal width
     * (for example expanding search) never restarts the chat page composition. */
    startFraction: () -> Float = { .78f },
    /** Width of the right-hand conversation outline ("对话大纲"); raised from .36 to .40. */
    endFraction: Float = RevealEndFraction,
    /**
     * Tablet / wide-screen presentation of the END outline (see
     * [revealEndOverlayForWindowWidth]): true keeps the chat page completely stationary
     * (scale 1, alpha 1, no translation, no rounded clip) and slides the outline panel in
     * as a higher overlay with a scrim limited to this scaffold's chat area. False keeps
     * the phone reveal motion (fit scale between system bars, alpha 1, theme scrim).
     * START is never affected by this flag.
     */
    endOverlay: Boolean = false,
    canStart: Boolean = true,
    canEnd: Boolean = true,
    canDrag: () -> Boolean = { true },
    yieldAt: (Offset) -> Boolean = { false },
    onDragCaptured: () -> Unit = {},
    start: (@Composable () -> Unit)? = null,
    end: (@Composable () -> Unit)? = null,
    /**
     * Full-screen static layer shown behind the START reveal's underlay and page.
     * The host passes the drawer's own plate (wallpaper source + the same
     * glass/tint + footer fade) so the system-bar bands and overscroll gaps show
     * the same surface as the drawer for any wallpaper/theme. Like main's
     * `drawerVisible` gate it is composed only while [RevealState.side] is START
     * (Round 35): while the drawer is closed no hidden wallpaper/Haze source stays
     * mounted. Null keeps the scaffold's plain backdrop.
     */
    startBackdrop: (@Composable () -> Unit)? = null,
    /**
     * Colour revealed behind the foreground's rounded corners and any underlay
     * gap. Sidebars pass their own subtle surface tone: the page stays clipped
     * to the reveal shape even when fully expanded, so this colour is what keeps
     * the corner outline visible instead of vanishing into the page colour.
     */
    backdropColor: Color = pageColor,
    /**
     * Optional painter for the top/bottom bands left by the centered shrink. The host
     * passes the same page background/wallpaper used inside the chat page; RevealScaffold
     * clips it to [revealPageBandRects] above the strip mask and below the foreground.
     * When null, the bands keep [backdropColor].
     */
    bandBackdrop: (DrawScope.(Rect) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val sign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    var prepared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Give the foreground its first frame before preparing the underlays.
        // Simple pre-composes the underlay: it mounts the full history drawer,
        // so composing it only when the reveal starts put 100-200ms first-open
        // frames into the gesture.
        withFrameNanos { }
        withFrameNanos { }
        prepared = true
    }
    val corner = RevealCornerRadius
    val revealShape = remember { RoundedCornerShape(corner) }
    // Pixels the underlay container adds toward the foreground for its corner backdrop.
    val overhangPx = with(LocalDensity.current) { RevealUnderlayOverhang.roundToPx().toFloat() }
    // System bars stay visible around the revealed card (official-client look):
    // the chat page is inset by the real status/navigation bar heights while the
    // drawer background continues behind them.
    val density = LocalDensity.current
    val statusBarInsetPx = WindowInsets.statusBars.getTop(density).toFloat()
    val navigationBarInsetPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    // The foreground sheet is the only element that owns the corner: a soft
    // drop shadow plus a hairline rim follows its rounded contour over the
    // square sidebar, so the corner stays readable on both light and dark
    // surfaces instead of dissolving into a low-contrast background.
    val lightPage = pageColor.luminance() > .5f
    // Theme-aware reveal scrim: white veil in light mode, black veil in dark mode.
    val scrimColor = revealScrimColor(lightPage)
    val sheetRim = if (lightPage) Color.Black.copy(alpha = .10f)
    else Color.White.copy(alpha = .12f)
    // The chat sheet should lift off the sidebar with a wide, faint shadow
    // rather than a tight dark seam: a larger elevation spreads the platform
    // ambient/spot blur, while lower-alpha shadow colors keep it lighter.
    val sheetAmbient = Color.Black.copy(alpha = .15f)
    val sheetSpot = Color.Black.copy(alpha = .35f)
    val startFractionNow = rememberUpdatedState(startFraction)
    val endFractionNow = rememberUpdatedState(endFraction)
    val canStartNow = rememberUpdatedState(canStart)
    val startPresent by rememberUpdatedState(start != null)
    val endPresent by rememberUpdatedState(end != null)
    fun startPart(): Float = startFractionNow.value().let { if (it.isFinite()) it.coerceIn(0f, 1f) else .78f }
    fun endPart(): Float = endFractionNow.value.let { if (it.isFinite()) it.coerceIn(0f, 1f) else RevealEndFraction }
    val enabled by rememberUpdatedState(canDrag)
    val blocked by rememberUpdatedState(yieldAt)
    val captured by rememberUpdatedState(onDragCaptured)
    // Read through rememberUpdatedState so the gesture lambda (keyed on state/sign) sees
    // the current presentation if the window crosses the tablet breakpoint.
    val endOverlayNow by rememberUpdatedState(endOverlay)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().background(backdropColor)
        .onGloballyPositioned { coordinates = it }
        .pointerInput(state, sign) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                // When the tablet outline overlay is already open, the chat's input bar is
                // underneath the scrim — a drag on the panel (including over the composer
                // area) must be able to slide the outline closed, so yieldAt must not
                // veto that close gesture. Opening gestures (overlay closed) and every
                // START / phone END gesture keep the original yieldAt protection.
                val overlayEndOpen = endOverlayNow && state.side == RevealSide.END
                if (!enabled() || (!overlayEndOpen && blocked(coordinates?.localToRoot(down.position) ?: down.position))) return@awaitEachGesture
                // Avoid competing with Android's mandatory edge back gesture.
                val edge = 16.dp.toPx()
                if (down.position.x < edge || down.position.x > size.width - edge) return@awaitEachGesture
                    val initialSide = state.side
                    val initialOpen = state.target != null
                    val startPartNow = startPart()
                    // A full-width search drawer is still "closed" while reading a
                    // result (target == null): its start fraction is 1 so the
                    // panel fills the screen on reveal. The old `< .99f` guard
                    // also blocked swiping back to that search page. Only the
                    // already-open target must not be dragged from its start side.
                    val startAllowed = canStartNow.value && startPresent && (startPartNow < .99f || !initialOpen)
                    val endAllowed = canEnd && endPresent
                val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                var picked: RevealSide? = null
                var x = 0f
                var y = 0f
                var released = false
                var width = 0f
                var direction = 1f
                val slop = viewConfiguration.touchSlop
                /*
                 * 横向起手阈值比系统 touchSlop 低（约 55%），抓到方向后直接用
                 * 「按住点以来的总位移」换算 fraction（不再扣掉 slop）。这样手指
                 * 划过几 dp 抽屉就开始跟手，位置也与手指对齐，而不是永远落后半个 slop。
                 * 纵向仍用完整 slop 优先判给列表滚动。
                 */
                val horizontalSlop = slop * 0.55f
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed || event.changes.count { it.pressed } > 1) break
                        if (change.changedToUpIgnoreConsumed()) {
                            velocity.addPosition(change.uptimeMillis, change.position)
                            released = true
                            break
                        }
                        val delta = change.positionChange()
                        velocity.addPosition(change.uptimeMillis, change.position)
                        x += delta.x * sign
                        y += delta.y
                        if (picked == null) {
                            if (abs(y) > slop && abs(y) >= abs(x)) break
                            if (abs(x) <= horizontalSlop || abs(x) <= abs(y) * 1.15f) continue
                            val choice = initialSide ?: if (x > 0f) RevealSide.START else RevealSide.END
                            if (choice == RevealSide.START && !startAllowed || choice == RevealSide.END && !endAllowed) break
                            width = size.width * if (choice == RevealSide.START) startPartNow else endPart()
                            if (width < 1f) break
                            direction = if (choice == RevealSide.START) 1f else -1f
                            picked = choice
                            captured()
                            // Deltas accumulate on the unresisted drag position; the state
                            // applies the rubber band, so overdrag unwinds without hysteresis.
                            state.drag(choice, state.dragFraction + x * direction / width)
                        } else {
                            state.drag(picked, state.dragFraction + delta.x * sign * direction / width)
                        }
                        change.consume()
                    }
                } finally {
                    picked?.let {
                        val speed = if (released) velocity.calculateVelocity().x * sign * direction else 0f
                        val fling = RevealFlingThreshold.toPx()
                        val open = revealReleaseOpen(
                            fraction = state.fraction,
                            velocityPxPerSec = speed,
                            flingThresholdPx = fling,
                            released = released,
                            initialOpen = initialOpen,
                        )
                        // Hand the release velocity to the settle spring (only in
                        // the direction it is already heading) so a flick continues
                        // naturally instead of stalling at the release point.
                        val alignedSpeed = when {
                            open && speed > 0f -> speed
                            !open && speed < 0f -> speed
                            else -> 0f
                        }
                        state.settle(it, open, initialVelocity = alignedSpeed / width)
                    }
                }
            }
        },
    ) {
        /*
         * The START backdrop is static pre-blurred wallpaper (no Haze), so after
         * `prepared` we keep it composed and only gate its draw on `side == START`.
         * Composing it for the first time when the finger starts dragging added a
         * first-frame hitch (felt as "不跟手"); draw gating keeps the opening
         * gesture 1:1 without paying for it while the chat page is visible.
         */
        if (startBackdrop != null && (prepared || state.side == RevealSide.START)) {
            val backdropContent = startBackdrop
            Box(Modifier.matchParentSize().drawWithContent {
                if (state.side == RevealSide.START) drawContent()
            }) { backdropContent() }
        }
        val endWidth = maxWidth * endPart()
        val paneWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
        // Uniform whole-page shrink that fits between the status and navigation
        // bars (official client). The content scales with the card — no clipping.
        val cardFitScale = revealFitScale(
            screenHeightPx = with(LocalDensity.current) { maxHeight.toPx() },
            statusBarPx = statusBarInsetPx,
            navigationBarPx = navigationBarInsetPx,
        )
        // Tablet overlay: END is drawn above the foreground (see the overlay block after the
        // foreground), so none of the phone-reveal END pieces (corner strip, underlay, mask)
        // belong to this frame's content. START and phone END keep them.
        val overlayEndActive = endOverlay && state.side == RevealSide.END
        if (start != null && canStart && (prepared || state.side == RevealSide.START)) {
            RevealUnderlay(state, RevealSide.START, sign,
                Modifier.align(Alignment.CenterStart).fillMaxHeight().layout { measurable, constraints ->
                    val base = (constraints.maxWidth * startPart()).roundToInt().coerceIn(0, constraints.maxWidth)
                    // One extra corner radius toward the foreground; the start slot lays its
                    // drawer content out at `base` and paints its own background into the strip.
                    val width = revealUnderlayWidthPx(base, RevealUnderlayOverhang.roundToPx())
                    // A full-width search drawer is wider than the screen by the corner
                    // overhang. Compose centres an oversized Box child even with
                    // CenterStart, which shifted the whole search page left by half the
                    // overhang (left inset lost, right backdrop strip exposed). Report
                    // only the on-screen width so the slot stays pinned to the start edge;
                    // the inner content is still measured at `width` so the page keeps its
                    // full width and the overhang simply extends off-screen.
                    val reportedWidth = revealUnderlayReportedWidthPx(width, constraints.maxWidth)
                    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                    layout(reportedWidth, placeable.height) { placeable.placeRelative(0, 0) }
                }, start, overhangPx)
        }
        if (!endOverlay && end != null && canEnd && (prepared || state.side == RevealSide.END)) {
            // The end panel keeps its normal layout width; this strip only fills the
            // foreground's corner cut-out with the same plate the panel draws.
            RevealEndCornerBackdrop(
                state = state,
                sideSign = -sign,
                panelWidth = endWidth,
                pageColor = pageColor,
                backdropColor = backdropColor,
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                    .padding(end = endWidth).width(RevealUnderlayOverhang),
            )
        }
        if (!endOverlay && end != null && canEnd && (prepared || state.side == RevealSide.END)) {
            RevealUnderlay(state, RevealSide.END, -sign,
                Modifier.align(Alignment.CenterEnd).width(endWidth).fillMaxHeight(), end)
        }
        /*
         * 圆角补片只应透过前景的圆角缺口可见。整页等比缩小后页面包围盒缩到系统栏
         * 边界之间；越界拖开抽屉时还会在页面与抽屉之间露缝。补片若出现在页面包围盒
         * 之外，会像侧栏壁纸/玻璃多出一条窄带。这里把这些条带用根背景色盖回去：
         * 页面包围盒内部（圆角缺口所在的区域）不动，补片照常透出。START 传入
         * startBackdrop 时，整块抽屉表面已铺满全屏（含系统栏区与底栏渐变），补片与
         * 底幕是同一表面，因此跳过遮盖（否则会在系统栏区留下根背景色的灰带）。
         * 下面只在绘制阶段读 fraction/side，拖动/回弹不会让 scaffold 重组。
         */
        /*
         * 常驻组合、只在绘制阶段读 side/fraction：否则第一次拖动改 side 时会在
         * 组合阶段重组 scaffold，起手慢半拍。START 有 startBackdrop 时跳过遮盖。
         */
        Box(Modifier.matchParentSize().drawBehind {
            val side = state.side ?: return@drawBehind
            if (endOverlayNow && side == RevealSide.END) return@drawBehind
            // With the shared START drawer surface painted behind the page
            // (startBackdrop), the 28dp corner patch is the same drawer
            // surface as that backdrop — including the footer fade. Masking
            // it with the root backdrop colour would put a grey seam back
            // into the system-bar band, so only the END path keeps the mask.
            if (startBackdrop != null && side == RevealSide.START) return@drawBehind
            val drawerWidthPx = (size.width * if (side == RevealSide.START) startPart() else endPart())
                .roundToInt().toFloat()
            val pose = revealPoseGeometry(
                side = side,
                fraction = state.fraction,
                screenWidth = size.width,
                screenHeight = size.height,
                drawerWidthPx = drawerWidthPx,
                cornerPx = RevealUnderlayOverhang.roundToPx().toFloat(),
                ltr = sign > 0f,
                fitScale = cardFitScale,
            )
            for (rect in revealStripMaskRects(pose, size.height)) {
                drawRect(backdropColor, Offset(rect.left, rect.top), Size(rect.width, rect.height))
            }
        })
        /*
         * Compatibility band painter from Round 7–10 (when the page shrank by 10% and
         * left 5%H bands). The final reveal fits the whole page between the system
         * bars and the drawer surface covers the bands via startBackdrop, so the app
         * no longer passes bandBackdrop. Kept as optional API / legacy geometry tests.
         */
        if (bandBackdrop != null && state.side != null && !overlayEndActive) {
            val paintBands = bandBackdrop
            Box(Modifier.matchParentSize().drawBehind {
                val side = state.side ?: return@drawBehind
                val drawerWidthPx = (size.width * if (side == RevealSide.START) startPart() else endPart())
                    .roundToInt().toFloat()
                val pose = revealPoseGeometry(
                    side = side,
                    fraction = state.fraction,
                    screenWidth = size.width,
                    screenHeight = size.height,
                    drawerWidthPx = drawerWidthPx,
                    cornerPx = RevealUnderlayOverhang.roundToPx().toFloat(),
                    ltr = sign > 0f,
                    fitScale = cardFitScale,
                )
                val bandScrim = revealForegroundScrimAlpha(state.fraction)
                for (rect in revealPageBandRects(pose, size.width, size.height)) {
                    paintBands(rect)
                    // Same theme-aware scrim as the foreground page so the bands
                    // (page wallpaper/colour extension) match the page exactly.
                    if (bandScrim > 0f) {
                        drawRect(
                            color = scrimColor.copy(alpha = bandScrim),
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width, rect.height),
                        )
                    }
                }
            })
        }
        Box(Modifier.fillMaxSize().graphicsLayer {
            val side = state.side
            // Pure page motion: identity when END is presented as a tablet overlay (or when
            // no reveal is active) — the chat page must not scale, dim, shift, round off or
            // lose its hairline/shadow in that mode. START and phone END keep the reveal
            // motion (whole-page fit scale + system-bar centre offset, alpha 1, theme
            // scrim, drawer-adjacent pivot).
            // Keeping this pure function shared with the tests also means a lingering
            // fraction can never leave the closed page shrunk/sunk/offset.
            val motion = revealPageMotion(side, state.fraction, endOverlay, fitScale = cardFitScale)
            val fraction = motion.fraction
            transformOrigin = TransformOrigin(
                if (motion.transforms && side != null) revealForegroundOriginX(side, ltr = sign > 0f) else .5f,
                if (motion.transforms) RevealForegroundOriginY else .5f,
            )
            scaleX = motion.scale
            scaleY = motion.scale
            // The page itself never changes opacity: the reveal dims the chat page with
            // a black scrim drawn inside the clipped layer (see drawWithContent below).
            alpha = motion.alpha
            // 0 for the stationary END overlay; otherwise the existing ±travel, using the
            // raw fraction so rubber-band overscroll still moves the page.
            translationX = revealPageTranslationXPx(
                side = side,
                fraction = state.fraction,
                endOverlay = endOverlay,
                paneWidthPx = size.width,
                startFraction = startPart(),
                endFraction = endPart(),
                ltr = sign > 0f,
            )
            // Whole-page shrink about originY=.5; no vertical translation so the
            // top and bottom gaps stay equal (symmetric max(status, nav) inset).
            translationY = 0f
            if (motion.transforms && fraction > 0f) {
                // Retain the foreground outline during the drag rather than tessellating it every frame.
                shape = revealShape
                clip = true
                // Shadow is present from the first dragged frame and grows with
                // progress (0 → 12dp); it must never pop in only at the end.
                shadowElevation = revealPageShadowPx(fraction, RevealPageShadow.toPx())
                ambientShadowColor = sheetAmbient
                spotShadowColor = sheetSpot
            } else {
                clip = false
                shadowElevation = 0f
            }
        }.background(pageColor)) {
            // Keep the `active` read out of RevealScaffold's own composition scope.
            // On drag start only these two small children recompose, not the
            // scaffold (and its gesture/measure lambdas).
            RevealForegroundPage(state, content)
            /*
             * Scrim + hairline live in their own graphics layer inside the page
             * layer. Previously they were drawn by the page layer's
             * `drawWithContent`, which invalidated the whole page display list
             * every drag frame (the expensive part of the reveal). Now only this
             * thin overlay layer is re-recorded while the chat page and its
             * cacheable content stay untouched; the parent layer only updates
             * scale/translation/shadow properties.
             */
            RevealForegroundOverlay(
                state, endOverlay, cardFitScale, scrimColor, sheetRim, corner,
                modifier = Modifier.matchParentSize(),
            )
            RevealDismissLayer(state, closeLabel, endOverlay)
        }
        /*
         * 平板/宽屏 END 覆盖层：聊天页保持不动，大纲面板从物理终点侧滑入盖在最上层。
         * 层级（自下而上）：START/手机 END 的 underlay（z=0，此时 inactive）→ 聊天页前景
         * （恒等，z=0）→ scrim（z=[RevealEndOverlayScrimZ]）→ 大纲面板
         * （z=[RevealEndOverlayPanelZ]）。scrim 是 scaffold 的 matchParentSize，只盖聊天区；
         * 宽屏布局的左侧常驻侧栏/壁纸在本 scaffold 之外，因此不会被遮。面板在预热完成后
         * 即挂载但离屏/alpha 0/清空语义；只有 END 揭示时才在屏幕里。
         */
        if (endOverlay && canEnd) {
            val endContent = end
            if (endContent != null) {
                if (overlayEndActive) {
                    RevealEndOverlayScrim(
                        state = state,
                        closeLabel = closeLabel,
                        scrimColor = scrimColor,
                        modifier = Modifier.matchParentSize().zIndex(RevealEndOverlayScrimZ),
                    )
                }
                if (prepared || state.side == RevealSide.END) {
                    RevealEndOverlayPanel(
                        state = state,
                        endFraction = endPart(),
                        paneWidthPx = paneWidthPx,
                        ltr = sign > 0f,
                        rimColor = sheetRim,
                        ambientColor = sheetAmbient,
                        spotColor = sheetSpot,
                        modifier = Modifier.align(Alignment.CenterEnd).width(endWidth).fillMaxHeight()
                            .zIndex(RevealEndOverlayPanelZ),
                        content = endContent,
                    )
                }
            }
        }
    }
}

@Composable
private fun RevealForegroundOverlay(
    state: RevealState,
    endOverlay: Boolean,
    fitScale: Float,
    scrimColor: Color,
    rimColor: Color,
    corner: Dp,
    modifier: Modifier = Modifier,
) {
    Box(modifier.graphicsLayer {}.drawBehind {
        val motion = revealPageMotion(state.side, state.fraction, endOverlay, fitScale = fitScale)
        if (motion.transforms && motion.fraction > 0f) {
            // Theme-aware scrim overlay instead of reducing foreground alpha. Inside
            // the clipped sheet, so it follows the scaled/rounded page and never
            // covers the drawer.
            if (motion.scrimAlpha > 0f) {
                drawRect(scrimColor.copy(alpha = motion.scrimAlpha))
            }
            // Drawn inside the clipped sheet so only the inner hairline shows.
            drawRoundRect(
                color = rimColor,
                topLeft = Offset.Zero,
                size = Size(size.width, size.height),
                cornerRadius = CornerRadius(corner.toPx()),
                style = Stroke(1.dp.toPx()),
            )
        }
    })
}

@Composable
private fun RevealForegroundPage(
    state: RevealState,
    content: @Composable () -> Unit,
) {
    val active = state.active
    Box(Modifier.fillMaxSize().then(
        if (active) {
            // `hideFromAccessibility()` alone can leave unmerged
            // descendants in the Android a11y tree; clear the whole
            // foreground subtree while an underlay covers it so search
            // rows and TalkBack cannot hit background chat content.
            Modifier.clearAndSetSemantics { }
        } else {
            Modifier
        },
    )) {
        content()
    }
}

@Composable
private fun RevealDismissLayer(state: RevealState, closeLabel: String, endOverlay: Boolean) {
    val active = state.active
    if (!active) return
    // In tablet overlay mode the END side owns a dedicated scrim/dismiss layer that is
    // painted above the stationary chat page; stand down here so there is exactly one
    // close target and no duplicate closeLabel node in the accessibility tree.
    if (endOverlay && state.side == RevealSide.END) return
    Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClickLabel = closeLabel, onClick = state::close)
        .semantics { contentDescription = closeLabel })
}

/**
 * Scrim + tap-to-close layer for the tablet END overlay. It is a full-size child of the
 * scaffold root, so it covers exactly the chat area (the chat pane in the wide layout) and
 * never the persistent left sidebar / wallpaper that live outside this scaffold. Opacity
 * follows the same reveal fraction as the panel slide; the colour is the theme-aware
 * page scrim (white in light mode, black in dark mode); a tap anywhere on the chat closes
 * the outline, and this layer carries the single closeLabel semantics node for END overlay.
 */
@Composable
private fun RevealEndOverlayScrim(
    state: RevealState,
    closeLabel: String,
    scrimColor: Color,
    modifier: Modifier,
) {
    Box(
        modifier
            .drawBehind {
                val alpha = revealEndOverlayScrimAlpha(state.fraction)
                if (alpha > 0f) drawRect(scrimColor.copy(alpha = alpha))
            }
            .clickable(interactionSource = null, indication = null, onClickLabel = closeLabel, onClick = state::close)
            .semantics { contentDescription = closeLabel },
    )
}

/**
 * Tablet END overlay panel: the `end` content slides in from the physical end edge on top
 * of the stationary chat page. One graphics layer carries the single 12dp shadow, the
 * rounded leading edge (28dp top/bottom) and the clip; a 1dp rim follows that leading edge
 * (drawn by shifting an outline past the trailing edge so the rounded corners sit on the
 * chat-facing side in both LTR and RTL). The hidden state keeps the content pre-composed
 * offscreen with its semantics cleared; a background tap sink stops taps on empty panel
 * area from reaching the scrim below.
 */
@Composable
private fun RevealEndOverlayPanel(
    state: RevealState,
    endFraction: Float,
    paneWidthPx: Float,
    ltr: Boolean,
    rimColor: Color,
    ambientColor: Color,
    spotColor: Color,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val showing = state.side == RevealSide.END
    val panelShape = remember {
        RoundedCornerShape(topStart = RevealEndOverlayCornerRadius, bottomStart = RevealEndOverlayCornerRadius)
    }
    Box(
        modifier
            .then(if (showing) Modifier else Modifier.clearAndSetSemantics { })
            .graphicsLayer {
                val fraction = if (state.side == RevealSide.END) state.fraction else 0f
                val geometry = revealEndOverlayGeometry(fraction, paneWidthPx, endFraction, ltr)
                // Translation relative to the laid-out resting position (aligned CenterEnd).
                translationX = geometry.panelLeft - geometry.restingLeft
                alpha = if (state.side == RevealSide.END) 1f else 0f
                shape = panelShape
                clip = true
                shadowElevation = if (state.side == RevealSide.END) RevealEndOverlayShadow.toPx() else 0f
                ambientShadowColor = ambientColor
                spotShadowColor = spotColor
            }
            .drawWithContent {
                drawContent()
                if (state.side == RevealSide.END) {
                    // 1dp rim on the rounded leading edge only. Shift the outline past the
                    // trailing (screen-edge) side so both rounded corners land on the
                    // chat-facing edge: LTR outline = [0, w + r], RTL = [-r, w]; the off-panel
                    // part is clipped by the layer's rounded shape.
                    val r = RevealEndOverlayCornerRadius.toPx()
                    drawRoundRect(
                        color = rimColor,
                        topLeft = Offset(if (ltr) 0f else -r, 0f),
                        size = Size(size.width + r, size.height),
                        cornerRadius = CornerRadius(r),
                        style = Stroke(1.dp.toPx()),
                    )
                }
            },
    ) {
        // Swallow taps on non-interactive panel area so they never reach the scrim below
        // (which would close the outline). Rows/buttons/list scrolling are drawn above and
        // win the hit test first; this leaf only picks up what they leave unconsumed.
        Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { } })
        content()
    }
}

/*
 * Page and drawer share the same travel (no parallax): the chat page's drawer-side
 * edge stays attached to the drawer's inner edge for every fraction. The old
 * 0.22 parallax let the page overlap the drawer during the drag; user request:
 * "侧栏打开的时候，对话界面的最左边就接在侧边栏的最右边…右边同理".
 * The same value drives both START (left edge) and END (right edge).
 * No shade is drawn above the underlay: the sidebar keeps its own colours while
 * sliding (user request — it must not darken/brighten as the reveal progresses).
 */
private const val RevealParallax = 1f

/**
 * Fills the strip behind the foreground's rounded corner on the END side.
 *
 * The END underlay keeps its normal layout width (the message index panel is not
 * resized), so the corner cut-out sits just inside the page's adjacent edge. This
 * strip mirrors the panel's own plate — page colour plus the same sidebar glass,
 * with no blur source — and travels 1:1 with the panel (no dimming shade), so the
 * corner reveals the panel surface instead of the scaffold backdrop even when the
 * panel is translucent.
 * (At the default opaque panel opacity both are the sidebar colour already, so this
 * is a no-op visually; it matters once opacity/acrylic is lowered.)
 *
 * Keep in sync with `ChatMessageIndexPanel` in ChatScreenParts3.kt.
 */
@Composable
private fun RevealEndCornerBackdrop(
    state: RevealState,
    sideSign: Float,
    panelWidth: Dp,
    pageColor: Color,
    backdropColor: Color,
    modifier: Modifier,
) {
    Box(modifier.graphicsLayer {
        val showing = state.side == RevealSide.END
        translationX = -sideSign * if (showing) {
            panelWidth.toPx() * RevealParallax * (1f - state.fraction)
        } else {
            // Offscreen while hidden; alpha is zero as well so it can never be seen.
            (panelWidth.toPx() + size.width) * 2f
        }
        alpha = if (showing) 1f else 0f
    }.background(pageColor)
        .floatingGlassBackground(backdropColor, InterfaceControl.MESSAGE_INDEX, source = null))
}

@Composable
private fun RevealUnderlay(
    state: RevealState, side: RevealSide, sideSign: Float, modifier: Modifier, content: @Composable () -> Unit,
    /** Extra background width at the end of the container; travel is based on the
     *  drawer's own width and stays 1:1 with the page (START carries the overhang). */
    parallaxInsetPx: Float = 0f,
) {
    val visible = state.side == side
    Box(modifier.then(if (visible) Modifier else Modifier.semantics { hideFromAccessibility() })) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val showing = state.side == side
            // An invisible prepared branch must be outside the pointer viewport as
            // well as the accessibility tree. Transform only, never remeasure it.
            val baseWidth = revealUnderlayParallaxBasePx(size.width, parallaxInsetPx)
            translationX = -sideSign * if (showing) baseWidth * RevealParallax * (1f - state.fraction) else size.width * 2f
            alpha = if (showing) 1f else 0f
        }) {
            content()
        }
    }
}
