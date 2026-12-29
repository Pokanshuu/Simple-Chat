package com.simplechat.app.ui.chat

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.theme.LocalChatColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 可拖拽的对话滚动条 + 跟随胶囊（docs/41 §51）。
 *
 * 与旧版细滚动条的区别：
 * - 滚动时先出现「细条」（Thin，3dp）；持续滚动 ≥150ms 变粗成「Ready」（6dp），
 *   这时整条 32dp 宽度都是命中带、可以按住拖动；
 * - 拖动中用 `requestScrollToItem` O(1) 定位（绝不 `scrollBy(超大值)`，见
 *   `ScrollToBottom.kt` 里那次 ANR 的说明）；只有**目标行变化**才发一次请求，
 *   同一个行内继续移动不重复定位 —— 这是拖动跟手不"发涩"的关键；
 * - 拖动时右侧跟一枚胶囊，显示目标消息首行的前 13 个码点；胶囊让开整条命中带，
 *   按在条上的手不会把它盖住。
 *
 * 状态一律在**绘制期**读：`dragUnit` / `mode` 变化只让这一层重画，
 * 拖动每帧不触发重组。
 *
 * ⚠️ 这一层必须铺满消息区（`fillMaxSize`），但**不挂任何 pointerInput**：
 * 手势在父节点的 [scrollBarDrag] 上，这里只负责画。铺满才能让胶囊有横向空间。
 */

/**
 * 跟手胶囊：垂直位置由 `graphicsLayer` 平移（绘制期读状态），
 * 文本只在目标行变化时更新，不参与逐帧重组。
 *
 * 用 `inverseSurface` / `inverseOnSurface`（系统 tooltip 那对配色）而不是卡片色：
 * 浅色主题下卡片色是白的，压在白色页面上等于隐形。
 */
@Composable
internal fun ScrollBarPreviewCapsule(
    text: String,
    state: ChatScrollBarState,
    endMargin: androidx.compose.ui.unit.Dp,
) {
    val colors = LocalChatColors.current
    val background = MaterialTheme.colorScheme.inverseSurface
    val foreground = MaterialTheme.colorScheme.inverseOnSurface
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = foreground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .padding(end = endMargin)
            .widthIn(max = 200.dp)
            .graphicsLayer {
                val track = (state.layoutHeightPx - state.bottomInsetPx).coerceAtLeast(1f)
                val thumbHeight = state.dragThumbHeight.takeIf { it > 0f } ?: 48.dp.toPx()
                val travel = (track - thumbHeight).coerceAtLeast(0f)
                val unit = state.dragUnit ?: 0f
                val thumbCenter = unit * travel + thumbHeight / 2f
                val maxTop = (track - size.height - 16.dp.toPx()).coerceAtLeast(0f)
                translationY = (thumbCenter - size.height / 2f).coerceIn(0f, maxTop)
                translationX = state.layoutWidthPx - size.width - endMargin.toPx()
            }
            .background(background, PillShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

// ── 纯函数（internal，JVM 可测）──────────────────────────

/** 滑块高度：可见比例 × 轨道，夹在 [minThumb] 与轨道之间。 */
internal fun scrollBarThumbHeight(track: Float, visibleFraction: Float, minThumb: Float): Float =
    (track * visibleFraction.coerceIn(0f, 1f)).coerceIn(minThumb.coerceAtMost(track), track)

/** 0..1 的拖动位置 → 滑块顶部像素。 */
internal fun scrollBarThumbTopForUnit(unit: Float, travel: Float): Float =
    travel.coerceAtLeast(0f) * unit.coerceIn(0f, 1f)

/** 滑块顶部像素 → 0..1 的拖动位置。 */
internal fun scrollBarUnitForThumbTop(thumbTop: Float, travel: Float): Float =
    if (travel <= 0f) 0f else (thumbTop / travel).coerceIn(0f, 1f)

/**
 * 0..1 拖动位置 → 目标行下标（chat-ui::message_list 的 `preview_target` 回迁）。
 * 行数非正或位置非有限时落到第 0 行；否则按 `round(unit * (totalRows - 1))` 夹到末行。
 */
internal fun previewRow(unit: Float, totalRows: Int): Int =
    if (totalRows <= 0 || !unit.isFinite()) {
        0
    } else {
        (unit.coerceIn(0f, 1f) * (totalRows - 1)).roundToInt().coerceIn(0, totalRows - 1)
    }

/** 拖动位置 → 目标行下标（行级定位，MVP 不细分行内偏移）。 */
internal fun scrollBarRowForUnit(unit: Float, totalRows: Int): Int =
    previewRow(unit, totalRows)

internal fun scrollBarTrackTap(y: Float, geometry: ScrollBarGeometry): Float =
    scrollBarUnitForThumbTop(y - geometry.thumbHeight / 2f, geometry.travel)

/**
 * 滑块长度比例：轨道高 / 可用内容高（内容高扣掉输入栏那段底部内边距）。
 *
 * 长内容 → 比例极小（超长上下文里会到 0.1% 以下），几何那边还会夹最小长度。
 */
internal fun scrollBarLengthFraction(track: Float, contentHeight: Float, afterContentPadding: Int): Float =
    (track / (contentHeight - afterContentPadding).coerceAtLeast(1f)).coerceIn(0f, 1f)

/**
 * 滑块长度比例的逐帧推进（纯函数，绘制期用）。
 *
 * - **滚动中且内容没变** → 原样返回：一次滚动里长度完全不动，这是"均匀"的关键；
 * - 内容在长（流式正文逐帧变高）/ 已经停手 → 每帧向真实比例挪 20%，约 5 帧归位。
 * - 比例已经到 1（内容还不到一屏）不冻结：这个值没有意义，别把滑块锁成满轨。
 */
internal fun scrollBarSteppedFraction(
    previous: Float?,
    rawFraction: Float,
    scrolling: Boolean,
    contentGrowing: Boolean,
): Float = thumbFraction(previous ?: Float.NaN, rawFraction, scrolling, contentGrowing)

/**
 * 滑块长度比例的逐帧推进公式（chat-ui::motion 的 `thumb_fraction` 回迁）。
 *
 * `previous` 非有限或已到满轨阈值 [ScrollBarFullFraction] 时直接用新比例；
 * 滚动中且内容未变长时冻结；其余情况每帧向真实比例靠近 [ScrollBarFractionFollow]。
 */
internal fun thumbFraction(
    previous: Float,
    raw: Float,
    scrolling: Boolean,
    growing: Boolean,
): Float {
    val rawClamped = raw.coerceIn(0f, 1f)
    return when {
        !previous.isFinite() || previous >= ScrollBarFullFraction -> rawClamped
        scrolling && !growing -> previous
        else -> (previous + (rawClamped - previous) * ScrollBarFractionFollow).coerceIn(0f, 1f)
    }
}

/** Normalize continuous content progress to the full 0..1 scrollbar range. */
internal fun scrollBarVisualPosition(
    start: Float,
    visibleSpan: Float,
    total: Int,
    canScrollBackward: Boolean,
    canScrollForward: Boolean,
): Float {
    if (total <= 0 || !canScrollBackward) return 0f
    if (!canScrollForward) return 1f
    return (start / (total - visibleSpan).coerceAtLeast(1f)).coerceIn(0f, 1f)
}

internal fun scrollBarContentProgressPx(
    startItem: Float,
    itemExtentPx: Float,
    contentHeightPx: Float,
    leadingPaddingPx: Float,
    viewportStartPx: Float,
    firstVisibleOffsetPx: Float,
    canScrollBackward: Boolean,
    canScrollForward: Boolean,
): Float {
    if (!canScrollBackward) return 0f
    if (!canScrollForward) return contentHeightPx.coerceAtLeast(0f)
    if (itemExtentPx <= 0f || contentHeightPx <= 0f) return 0f
    val leadingItemOffset = (viewportStartPx - firstVisibleOffsetPx).coerceAtLeast(0f)
    val withinFirstItem = (leadingItemOffset - leadingPaddingPx).coerceAtLeast(0f)
    val progress = startItem * itemExtentPx + withinFirstItem
    return progress.coerceIn(0f, contentHeightPx)
}

internal fun scrollBarContentPosition(progressPx: Float, contentHeightPx: Float): Float =
    if (contentHeightPx <= 0f) 0f else (progressPx / contentHeightPx).coerceIn(0f, 1f)

/**
 * Accumulates actual scroll displacement from a shared visible item. Adjacent message rows
 * have no shared height assumption: while at least one row remains visible across layouts,
 * its pixel offset gives the exact scroll delta, including at boundaries between differently
 * sized messages. Only the initial position needs a coarse proportional estimate.
 */
internal class ScrollBarPositionTracker {
    private var previousOffsets = emptyMap<Int, Int>()
    private var progressPx = 0f
    private var contentHeightPx = 0f
    private var initialized = false
    private var previousScrollRangePx = 0f

    val positionFraction: Float?
        get() = if (!initialized || previousScrollRangePx <= 0f) null else progressPx / previousScrollRangePx

    fun reset() {
        previousOffsets = emptyMap()
        progressPx = 0f
        contentHeightPx = 0f
        initialized = false
        previousScrollRangePx = 0f
    }

    fun update(
        items: List<LazyListItemInfo>,
        estimatedProgressPx: Float,
        contentHeightPx: Float,
        scrollRangePx: Float,
        canScrollBackward: Boolean,
        canScrollForward: Boolean,
    ): Float {
        if (items.isEmpty() || contentHeightPx <= 0f) return 0f
        if (initialized && this.contentHeightPx > 0f && this.contentHeightPx != contentHeightPx) {
            progressPx = if (previousScrollRangePx > 0f) {
                progressPx / previousScrollRangePx * scrollRangePx
            } else {
                estimatedProgressPx
            }
        }
        this.contentHeightPx = contentHeightPx
        previousScrollRangePx = scrollRangePx
        val offsets = items.associate { it.index to it.offset }
        when {
            !canScrollBackward -> {
                progressPx = 0f
                initialized = true
            }
            !canScrollForward -> {
                progressPx = scrollRangePx
                initialized = true
            }
            !initialized -> {
                progressPx = estimatedProgressPx.coerceIn(0f, scrollRangePx)
                initialized = true
            }
            else -> {
                val sharedIndex = offsets.keys.firstOrNull { it in previousOffsets }
                if (sharedIndex != null) {
                    progressPx += (previousOffsets.getValue(sharedIndex) - offsets.getValue(sharedIndex))
                } else {
                    // A fling may skip every formerly visible row in one layout. Fall back
                    // to the estimate only for that exceptional case, then resume exact deltas.
                    progressPx = estimatedProgressPx.coerceIn(0f, scrollRangePx)
                }
                progressPx = progressPx.coerceIn(0f, scrollRangePx)
            }
        }
        previousOffsets = offsets
        return (progressPx / scrollRangePx).coerceIn(0f, 1f)
    }
}

/**
 * 滑动越过两端时的橡皮筋：越界越多、实际位移越小；终点最多到 `overshoot` 的 40%。
 * 松手后由下一帧的布局位置自然复位。
 */
internal fun scrollBarDampedUnit(rawUnit: Float, overshoot: Float = 0.06f): Float = when {
    rawUnit < 0f -> -((-rawUnit) * overshoot / (overshoot + -rawUnit))
    rawUnit > 1f -> 1f + ((rawUnit - 1f) * overshoot / (overshoot + (rawUnit - 1f)))
    else -> rawUnit
}
