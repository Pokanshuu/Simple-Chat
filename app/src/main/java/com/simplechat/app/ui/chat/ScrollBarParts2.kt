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

/** 从列表布局推导滑块几何（与绘制共用同一套公式，保证所见即所拖）。 */
internal fun scrollBarGeometry(
    listState: LazyListState,
    track: Float,
    minThumb: Float,
    estimator: ScrollBarContentEstimator? = null,
    positionTracker: ScrollBarPositionTracker? = null,
    fractionProvider: ((raw: Float, contentGrowing: Boolean) -> Float)? = null,
    updateEstimator: Boolean = true,
): ScrollBarGeometry {
    val fullThumb = scrollBarThumbHeight(track, 1f, minThumb)
    val empty = ScrollBarGeometry(0f, 0f, fullThumb, 0f, track)
    val info = listState.layoutInfo
    val total = info.totalItemsCount
    val visible = info.visibleItemsInfo
    if (total <= 0 || visible.isEmpty() || track <= 0f) return empty
    val back = listState.canScrollBackward
    val forward = listState.canScrollForward
    if (!back && !forward) return empty
    val first = visible.first()
    val last = visible.last()
    val start = if (back) {
        scrollBarItemPosition(
            index = first.index,
            offset = first.offset,
            extent = first.size + if (first.index == total - 1) info.afterContentPadding else info.mainAxisItemSpacing,
            viewportEdge = info.viewportStartOffset,
            leadingPadding = if (first.index == 0) info.beforeContentPadding else 0,
        )
    } else {
        0f
    }
    val end = if (forward) {
        scrollBarItemPosition(
            index = last.index,
            offset = last.offset,
            extent = last.size + if (last.index == total - 1) info.afterContentPadding else info.mainAxisItemSpacing,
            viewportEdge = info.viewportEndOffset,
            leadingPadding = if (last.index == 0) info.beforeContentPadding else 0,
        )
    } else {
        total.toFloat()
    }
    val rawSpan = (end - start).coerceAtLeast(0f)
    /*
     * 长度比例优先用「轨道高 / 估计内容高」：它与滚动位置无关，长/短消息进出视口
     * 都不会让它跳（那条按条目跨度算的旧路只当作估计还没建起来时的兜底）。
     */
    val estimatedContentHeight = if (updateEstimator) estimator?.contentHeight(info) else estimator?.estimatedContentHeight(total, info)
    val rawFraction = if (estimatedContentHeight != null) {
        scrollBarLengthFraction(track, estimatedContentHeight, info.afterContentPadding)
    } else {
        (rawSpan / total).coerceIn(0f, 1f)
    }
    val fraction = (fractionProvider?.invoke(rawFraction, estimator?.contentGrowing == true) ?: rawFraction)
        .coerceIn(0f, 1f)
    val thumbHeight = scrollBarThumbHeight(track, fraction, minThumb)
    val travel = (track - thumbHeight).coerceAtLeast(0f)
    /*
     * Position must describe total content progress, not only the current visible item.
     * Convert measured item spans to pixels using the de-duplicated extent average. That
     * keeps mixed-height message boundaries from acting as large scrollbar tick marks.
     */
    val contentHeight = estimatedContentHeight ?: track / rawFraction.coerceAtLeast(0.0001f)
    val avgItem = estimator?.averageExtentPx ?: 0f
    val rawPosition = when {
        !back -> 0f
        !forward -> 1f
        avgItem > 0f && estimator?.isReadyForContinuousProgress == true -> {
            val progress = scrollBarContentProgressPx(
                startItem = start,
                itemExtentPx = avgItem,
                contentHeightPx = contentHeight,
                leadingPaddingPx = info.beforeContentPadding.toFloat(),
                viewportStartPx = info.viewportStartOffset.toFloat(),
                firstVisibleOffsetPx = first.offset.toFloat(),
                canScrollBackward = back,
                canScrollForward = forward,
            )
            scrollBarContentPosition(progress, contentHeight)
        }
        else -> scrollBarVisualPosition(start, rawSpan, total, back, forward)
    }
    val scrollRange = (contentHeight - info.viewportSize.height).coerceAtLeast(1f)
    val estimatedProgress = rawPosition * scrollRange
    val estimatedProgressPx = when {
        !back -> 0f
        !forward -> scrollRange
        else -> {
            val avgItem = estimator?.averageExtentPx ?: 0f
            if (avgItem > 0f && estimator?.isReadyForContinuousProgress == true) {
                scrollBarContentProgressPx(
                    startItem = start,
                    itemExtentPx = avgItem,
                    contentHeightPx = scrollRange,
                    leadingPaddingPx = info.beforeContentPadding.toFloat(),
                    viewportStartPx = info.viewportStartOffset.toFloat(),
                    firstVisibleOffsetPx = first.offset.toFloat(),
                    canScrollBackward = back,
                    canScrollForward = forward,
                )
            } else estimatedProgress
        }
    }
    val trackedPosition = positionTracker?.update(
        items = visible,
        estimatedProgressPx = estimatedProgressPx,
        contentHeightPx = contentHeight,
        scrollRangePx = scrollRange,
        canScrollBackward = back,
        canScrollForward = forward,
    ) ?: rawPosition
    val position = trackedPosition.coerceIn(0f, 1f)
    val top = scrollBarThumbTopForUnit(position, travel)
    return ScrollBarGeometry(
        unit = scrollBarUnitForThumbTop(top, travel),
        thumbTop = top,
        thumbHeight = thumbHeight,
        travel = travel,
        track = track,
    )
}

/**
 * 已测量条目的平均高度（px，含条目间距）；一条都没量到时返回 0。
 *
 * 用**去重后的真平均**（同一条只算一次）而不是时序 EMA：流式正文那条变长时，
 * 只按它 1/N 的权重修正总和，不会把"这一条有多高"误当成"平均一条有多高"。
 */
internal fun scrollBarMeasuredExtent(extentSum: Long, measuredCount: Int, spacing: Float): Float =
    if (measuredCount <= 0) 0f else extentSum.toFloat() / measuredCount + spacing

/**
 * 估计「内容总像素高」，用来算滑块长度（= 轨道高 / 内容高）。
 *
 * `LazyListState` 不暴露总高度，只能自己攒：记下每条被量到过的高度，取平均再乘条数。
 * 于是这个估计**与滚动位置无关** —— 条目进出视口不会改变它，只有新条目第一次
 * 被量到、或流式正文真的变长（同一条高度变了）时才小幅变化。
 * 只在绘制期调用，不触发重组。
 */
internal class ScrollBarContentEstimator {
    private val extents = HashMap<Int, Int>()
    private var extentSum = 0L
    private var averageExtentCache = 0f

    /** 最近一次采样里有没有"量过的条目高度变了"（流式正文在长）。 */
    var contentGrowing = false
        private set

    val averageExtentPx: Float
        get() = averageExtentCache

    val sampleCount: Int
        get() = extents.size

    val isReadyForContinuousProgress: Boolean
        get() = extents.size >= 4

    fun reset() {
        extents.clear()
        extentSum = 0L
        averageExtentCache = 0f
        contentGrowing = false
    }

    fun estimatedContentHeight(totalItems: Int, info: LazyListLayoutInfo): Float? {
        val average = scrollBarMeasuredExtent(extentSum, extents.size, info.mainAxisItemSpacing.toFloat())
        if (average <= 0f) return null
        return average * totalItems + info.beforeContentPadding + info.afterContentPadding
    }

    /** 内容总高（px，含条目间距与上下内边距）；还没量到任何条目时返回 null。 */
    fun contentHeight(info: LazyListLayoutInfo): Float? {
        contentGrowing = false
        val visible = info.visibleItemsInfo
        if (visible.isEmpty() || info.totalItemsCount <= 0) return null
        for (item in visible) {
            val previous = extents.put(item.index, item.size)
            when {
                previous == null -> extentSum += item.size
                previous != item.size -> {
                    contentGrowing = true
                    extentSum += item.size - previous
                }
            }
        }
        if (extents.size > ScrollBarExtentSamples) {
            extents.clear()
            extentSum = 0L
            return null
        }
        val average = scrollBarMeasuredExtent(extentSum, extents.size, info.mainAxisItemSpacing.toFloat())
        if (average <= 0f) return null
        averageExtentCache = average - info.mainAxisItemSpacing
        return average * info.totalItemsCount + info.beforeContentPadding + info.afterContentPadding
    }
}

/**
 * 命中测试。
 *
 * - `Ready` / `Dragging`：整条 32dp 命中带，滑块内是 [ScrollBarHit.THUMB]，
 *   其余是 [ScrollBarHit.TRACK]（点轨道直接跳）；
 * - `Thin`：只有滑块中心 ±（半高 + 12dp）算 THUMB，其余不拦截 ——
 *   保证"轻滑"时右缘的普通滚动/点击不被抢走。
 */
internal fun scrollBarHitTest(
    x: Float,
    y: Float,
    layoutWidth: Float,
    geometry: ScrollBarGeometry,
    interactive: Boolean,
    hitWidth: Float,
    thinSlop: Float,
): ScrollBarHit {
    if (layoutWidth <= 0f) return ScrollBarHit.NONE
    if (x < layoutWidth - hitWidth) return ScrollBarHit.NONE
    // The track ends at the composer top; points in the right band over the
    // header/composer/back-to-bottom button are not scrollbar targets.
    if (y < 0f || y > geometry.track) return ScrollBarHit.NONE
    val top = geometry.thumbTop
    val bottom = geometry.thumbTop + geometry.thumbHeight
    if (interactive) {
        return if (y >= top && y <= bottom) ScrollBarHit.THUMB else ScrollBarHit.TRACK
    }
    val center = (top + bottom) / 2f
    return if (abs(y - center) <= geometry.thumbHeight / 2f + thinSlop) ScrollBarHit.THUMB else ScrollBarHit.NONE
}
