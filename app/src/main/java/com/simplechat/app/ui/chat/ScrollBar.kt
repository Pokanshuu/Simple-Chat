package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore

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

/** 滚动条视觉/交互状态。 */
internal class ChatScrollBarState {
    var mode: ScrollBarMode by mutableStateOf(ScrollBarMode.HIDDEN)

    /**
     * 滚动"代次"：每次 `isScrollInProgress` 翻成真时 +1。
     *
     * 用来**重启淡出计时**而不必把 Ready 打回 Thin —— 否则每次重新快速滑动，
     * 滚动条都会先缩成细条再变粗，看起来像闪一下（用户反馈的"再次滑动就消失"）。
     */
    var scrollEpoch by mutableIntStateOf(0)

    /** 拖动中的目标位置（0..1，相对可用行程）；null = 用布局推导的位置。 */
    var dragUnit: Float? by mutableStateOf(null)

    /** 胶囊文本；null 表示不显示。 */
    var previewText: String? by mutableStateOf(null)

    /** 拖动期间冻结的几何，避免列表滚动导致滑块在手指下跳。 */
    var dragTrack: Float = 0f
    var dragThumbHeight: Float = 0f
    var dragTravel: Float = 0f

    /**
     * 上一次请求定位到的行。
     *
     * 拖动事件是 90–120Hz 的，但"跨到下一行"一秒钟只有几次；
     * 不判重的话每一帧都会请求一次列表重排，拖动就会发涩。
     */
    var dragRow: Int = -1

    /**
     * 滑块长度用的「可见比例」（0..1），**滚动期间冻结**。
     *
     * 以前是「可见条目跨度 / 总条目数」逐帧算、再 10% 低通：条目高度差异很大
     * （长回复一条占满屏、短消息三条才占满）时，跨度会 ±1 条地跳，长度就跟着
     * 一缩一伸（用户反馈的"滚起来反复变短"）。现在比例优先来自
     * [contentEstimator] 估的「内容总像素高」——条目进出视口不会改变它——
     * 并且**一次滚动里长度完全不动**，停下或内容真的变长时才平滑跟上。
     * 只在绘制期读写，不触发重组。
     *
     * 位置另用连续像素进度映射，不能套这个长度冻结逻辑，否则消息交界处会看起来跳。
     */
    private var displayedFraction: Float? = null

    /** 已测量条目的平均高度估计（滑块长度用；换会话时清空）。 */
    val contentEstimator = ScrollBarContentEstimator()

    /** 绘制期推进：滚动中冻结，停手 / 内容在长时向真实比例靠拢。 */
    fun lengthFraction(rawFraction: Float, scrolling: Boolean, contentGrowing: Boolean): Float {
        val next = scrollBarSteppedFraction(displayedFraction, rawFraction, scrolling, contentGrowing)
        displayedFraction = next
        return next
    }

    /** 命中测试只读：拿绘制期定下来的那一份，不推进平滑。 */
    fun lockedFraction(rawFraction: Float): Float =
        displayedFraction ?: rawFraction.coerceIn(0f, 1f)

    val positionTracker = ScrollBarPositionTracker()

    fun lockedPosition(rawPosition: Float): Float = positionTracker.positionFraction ?: rawPosition.coerceIn(0f, 1f)

    fun resetContentEstimates() {
        contentEstimator.reset()
        positionTracker.reset()
        displayedFraction = null
    }


    /** 最近一次布局尺寸（命中测试用；由手势修饰符维护）。 */
    var layoutWidthPx: Float = 0f
    var layoutHeightPx: Float = 0f

    /** 底部浮层（输入栏等）占掉的高度：滑块与胶囊要停在这条线以上，否则会被盖住。 */
    var bottomInsetPx: Int = 0

    val interactive: Boolean get() = mode == ScrollBarMode.READY || mode == ScrollBarMode.DRAGGING

    fun endDrag() {
        dragUnit = null
        previewText = null
        dragRow = -1
        if (mode == ScrollBarMode.DRAGGING) mode = ScrollBarMode.READY
    }
}

internal enum class ScrollBarMode { HIDDEN, THIN, READY, DRAGGING, FADING }

internal enum class ScrollBarHit { NONE, THUMB, TRACK }

/** 滑块几何（像素）；绘制与命中测试共用一份。 */
internal data class ScrollBarGeometry(
    val unit: Float,
    val thumbTop: Float,
    val thumbHeight: Float,
    val travel: Float,
    val track: Float,
)

private val ScrollBarThinWidth = 3.dp
private val ScrollBarReadyWidth = 6.dp
private val ScrollBarReadyMinThumb = 48.dp
private val ScrollBarHitWidth = 32.dp
private val ScrollBarEndMargin = 3.dp
private val ScrollBarThinSlop = 12.dp

private const val ScrollBarReadyDelayMs = 150L
private const val ScrollBarThinFadeMs = 700L
private const val ScrollBarReadyFadeMs = 900L
private const val ScrollBarFadeAnimMs = 200L

/** 停手 / 内容变化后，滑块长度向真实比例靠拢的速度（每帧约 5 帧到位）。 */
private const val ScrollBarFractionFollow = 0.2f


/** 比例≈1 说明内容还不到一屏，这个值没有意义，不参与冻结。 */
private const val ScrollBarFullFraction = 0.995f

/** 最多记住多少条已测量高度；超了清空重来，不为一条滚动条一直攒内存。 */
private const val ScrollBarExtentSamples = 4096

/**
 * 胶囊右缘与轨道右缘的距离（px 由调用处换算）。
 *
 * 至少让开整条 [ScrollBarHitWidth]（32dp 命中带）+ 两侧各一个 [Space.Gap]：
 * 手指按在条上时，拇指宽度会把条左侧的区域盖住 —— 胶囊贴着条放，等于一按就看不见。
 */
private val ScrollBarCapsuleClearance = ScrollBarHitWidth + Space.Gap * 2f

/**
 * 绘制层：细条 / 粗条 / 拖动中的胶囊。
 *
 * @param state 手势与绘制共用的状态（由调用方 remember）。
 * @param listState 列表状态。
 */
@Composable
internal fun ChatScrollBar(
    state: ChatScrollBarState,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    /** 输入栏等浮层占用的底部高度（px）：轨道与胶囊不能进到这块区域，否则会被盖住。 */
    bottomInsetPx: Int = 0,
    /** 换会话 / 清空列表时变化：丢弃上一段内容的长度估计，避免索引复用导致长度错乱。 */
    contentKey: Any? = null,
) {
    state.bottomInsetPx = bottomInsetPx
    LaunchedEffect(contentKey) { state.resetContentEstimates() }
    val colors = LocalChatColors.current
    val density = LocalDensity.current

    /*
     * 滚动时永远只用细条：粗细不跟速度走，避免正常阅读时突然变粗。
     * 只有**按住细条**（长按）才变粗进入可拖状态（见 scrollBarDrag）。
     */
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collectLatest { scrolling ->
            if (!scrolling) return@collectLatest
            state.scrollEpoch++
            if (state.mode == ScrollBarMode.DRAGGING) return@collectLatest
            state.mode = ScrollBarMode.THIN
        }
    }
    /*
     * 停手后才开始淡出：Ready 给 900ms 窗口（够用户抓），Thin 700ms。
     *
     * ⚠️ 必须先等 `isScrollInProgress` 变成 false 再计时 —— 惯性滑动可以持续好几秒，
     * 早先一进入 Ready 就开始倒计时，长 fling 还没停条就淡没了（用户反馈的
     * "再次快速滑动，滚动条直接消失"）。
     */
    LaunchedEffect(state.mode, state.scrollEpoch) {
        val wait = when (state.mode) {
            ScrollBarMode.READY -> ScrollBarReadyFadeMs
            ScrollBarMode.THIN -> ScrollBarThinFadeMs
            else -> null
        } ?: return@LaunchedEffect
        // 还在滚就一直留着；新的滚动会让 scrollEpoch 变化、重启本 effect。
        if (listState.isScrollInProgress) {
            snapshotFlow { listState.isScrollInProgress }.first { !it }
        }
        delay(wait)
        // 双保险：这期间又滚起来了，交给下一次 effect。
        if (listState.isScrollInProgress) return@LaunchedEffect
        val current = state.mode
        if (current != ScrollBarMode.READY && current != ScrollBarMode.THIN) return@LaunchedEffect
        state.mode = ScrollBarMode.FADING
        delay(ScrollBarFadeAnimMs)
        if (state.mode == ScrollBarMode.FADING) state.mode = ScrollBarMode.HIDDEN
    }

    val mode = state.mode
    val alpha by animateFloatAsState(
        targetValue = when (mode) {
            ScrollBarMode.HIDDEN, ScrollBarMode.FADING -> 0f
            ScrollBarMode.READY, ScrollBarMode.DRAGGING -> 0.55f
            ScrollBarMode.THIN -> 0.38f
        },
        animationSpec = tween(160, easing = MotionEasing),
        label = "scrollBarAlpha",
    )
    val width by animateDpAsState(
        targetValue = if (mode == ScrollBarMode.READY || mode == ScrollBarMode.DRAGGING) {
            ScrollBarReadyWidth
        } else {
            ScrollBarThinWidth
        },
        animationSpec = tween(ScrollBarReadyDelayMs.toInt(), easing = MotionEasing),
        label = "scrollBarWidth",
    )
    /*
     * 最小滑块高度**不随模式变化**：以前 THIN 用 28dp、READY 用 48dp，
     * 滚动持续 150ms 变粗的那一帧滑块高度会突然从 84px 跳到 144px，
     * 看起来就是"一卡"。现在两种模式同一个最小高度，只有宽度/透明度在动。
     */
    val minThumbPx = with(density) { ScrollBarReadyMinThumb.toPx() }
    val endMarginPx = with(density) { ScrollBarEndMargin.toPx() }

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(
            // 一整屏宽的绘制层：滚动条贴右缘，胶囊也从右缘往左排。
            // 所有滚动状态只在绘制期读 → 不重组、不测量。
            modifier = Modifier.fillMaxSize().graphicsLayer(),
        ) {
            val a = alpha
            if (a <= 0.01f) return@Canvas
            val barWidth = width.toPx()
            val dragUnit = state.dragUnit
            if (dragUnit != null) {
                /*
                 * 拖动中：几何是按下时冻结的那一份，**不再读 layoutInfo**。
                 * 列表每跨一行都会让布局信息失效；每帧重算一遍可见项跨度纯属白烧，
                 * 而且算出来的值本来也不该用（滑块要跟手，不跟布局）。
                 */
                val thumbHeight = state.dragThumbHeight.takeIf { it > 0f } ?: minThumbPx
                val track = state.dragTrack.takeIf { it > 0f } ?: size.height
                val travel = (track - thumbHeight).coerceAtLeast(0f)
                drawRoundRect(
                    color = colors.processText,
                    topLeft = Offset(
                        size.width - barWidth - endMarginPx,
                        scrollBarThumbTopForUnit(dragUnit, travel),
                    ),
                    size = Size(barWidth, thumbHeight),
                    cornerRadius = CornerRadius(barWidth / 2f),
                    alpha = a,
                )
                return@Canvas
            }
            val effectiveTrack = (size.height - state.bottomInsetPx).coerceAtLeast(1f)
            val isScrollInProgress = listState.isScrollInProgress
            val geometry = scrollBarGeometry(
                listState = listState,
                track = effectiveTrack,
                minThumb = minThumbPx,
                estimator = state.contentEstimator,
                positionTracker = state.positionTracker,
                fractionProvider = { raw, growing ->
                    state.lengthFraction(
                        rawFraction = raw,
                        scrolling = isScrollInProgress,
                        contentGrowing = growing,
                    )
                },
            )
            drawRoundRect(
                color = colors.processText,
                topLeft = Offset(size.width - barWidth - endMarginPx, geometry.thumbTop),
                size = Size(barWidth, geometry.thumbHeight),
                cornerRadius = CornerRadius(barWidth / 2f),
                alpha = a,
            )
        }

        if (mode == ScrollBarMode.DRAGGING) {
            state.previewText?.let { text ->
                ScrollBarPreviewCapsule(
                    text = text,
                    state = state,
                    // 让开整条命中带：胶囊的右缘落在滚动条左侧，手指按在条上不会盖住它
                    endMargin = with(density) { ScrollBarEndMargin + ScrollBarCapsuleClearance },
                )
            }
        }
    }
}

/**
 * 跟手胶囊：垂直位置由 `graphicsLayer` 平移（绘制期读状态），
 * 文本只在目标行变化时更新，不参与逐帧重组。
 *
 * 用 `inverseSurface` / `inverseOnSurface`（系统 tooltip 那对配色）而不是卡片色：
 * 浅色主题下卡片色是白的，压在白色页面上等于隐形。
 */
@Composable
private fun ScrollBarPreviewCapsule(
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

/** 拖动位置 → 目标行下标（行级定位，MVP 不细分行内偏移）。 */
internal fun scrollBarRowForUnit(unit: Float, totalRows: Int): Int =
    when {
        totalRows <= 0 || !unit.isFinite() -> 0
        NativeCore.enabled -> NativeCore.previewRow(unit, totalRows)
        else -> (unit.coerceIn(0f, 1f) * (totalRows - 1)).roundToInt().coerceIn(0, totalRows - 1)
    }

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
): Float {
    if (NativeCore.enabled) return NativeCore.thumbFraction(previous ?: Float.NaN, rawFraction, scrolling, contentGrowing)
    val raw = rawFraction.coerceIn(0f, 1f)
    return when {
        previous == null || !previous.isFinite() -> raw
        previous >= ScrollBarFullFraction -> raw
        scrolling && !contentGrowing -> previous
        else -> (previous + (raw - previous) * ScrollBarFractionFollow).coerceIn(0f, 1f)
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
    val top = geometry.thumbTop
    val bottom = geometry.thumbTop + geometry.thumbHeight
    if (interactive) {
        return if (y >= top && y <= bottom) ScrollBarHit.THUMB else ScrollBarHit.TRACK
    }
    val center = (top + bottom) / 2f
    return if (abs(y - center) <= geometry.thumbHeight / 2f + thinSlop) ScrollBarHit.THUMB else ScrollBarHit.NONE
}

// ── 手势 ─────────────────────────────────────────────────

/**
 * 拖动 / 点轨道。挂在**父节点**上（与 `messageIndexDrag` 同一层，且放在它前面）：
 * 带 `pointerInput` 的兄弟浮层会挡住列表的命中路径（docs/07 §34.7），挂父节点则
 * 列表、输入栏都是后代，谁也不挡。
 */
@Composable
internal fun Modifier.scrollBarDrag(
    state: ChatScrollBarState,
    listState: LazyListState,
    rowsProvider: () -> List<MessageListEntry>,
    previewProvider: (MessageListEntry) -> String,
    onDetach: () -> Unit,
    onResume: () -> Unit,
    /** 拖到最末一行时用来触发"贴底"（`scrollToItem` 是挂起函数，手势作用域不能直接调）。 */
    scope: CoroutineScope,
    /** 拖动跨过一条消息时的刻度反馈（清脆小震动）。 */
    onDetent: () -> Unit = {},
    /** 在细条上按住变粗时的闷声确认震动。 */
    onHold: () -> Unit = {},
    /** 读取放在手势检测内（调用方可传 lambda），避免外层大页面因手势开关状态重组。 */
    enabled: () -> Boolean = { true },
    /** 会话 / 路径 / 行结构变化：取消进行中的拖动并改用最新行集合。 */
    contentKey: Any? = null,
): Modifier {
    val currentRowsProvider = rememberUpdatedState(rowsProvider)
    val currentPreviewProvider = rememberUpdatedState(previewProvider)
    val currentOnDetach = rememberUpdatedState(onDetach)
    val currentOnResume = rememberUpdatedState(onResume)
    val currentOnDetent = rememberUpdatedState(onDetent)
    val currentOnHold = rememberUpdatedState(onHold)
    val currentScope = rememberUpdatedState(scope)
    val currentEnabled = rememberUpdatedState(enabled)

    return this
        .onSizeChanged {
            state.layoutWidthPx = it.width.toFloat()
            state.layoutHeightPx = it.height.toFloat()
        }
        .pointerInput(state, listState, contentKey) {
        val hitWidthPx = ScrollBarHitWidth.toPx()
        val thinSlopPx = ScrollBarThinSlop.toPx()
        val minThumbPx = ScrollBarReadyMinThumb.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!currentEnabled.value()) return@awaitEachGesture
            if (state.layoutHeightPx <= 0f) return@awaitEachGesture
            val geometry = scrollBarGeometry(
                listState = listState,
                track = (state.layoutHeightPx - state.bottomInsetPx).coerceAtLeast(1f),
                minThumb = minThumbPx,
                estimator = state.contentEstimator,
                // 命中只读已采集估值，不更新采样表 / 位置 tracker。
                positionTracker = null,
                fractionProvider = { raw, _ -> state.lockedFraction(raw) },
                updateEstimator = false,
            )
            val hit = scrollBarHitTest(
                x = down.position.x,
                y = down.position.y,
                layoutWidth = state.layoutWidthPx,
                geometry = geometry,
                interactive = state.interactive,
                hitWidth = hitWidthPx,
                thinSlop = thinSlopPx,
            )
            val inBand = down.position.x >= state.layoutWidthPx - hitWidthPx
            if (hit == ScrollBarHit.NONE && !inBand) return@awaitEachGesture
            val downTime = down.uptimeMillis
            var claimed = false
            var completed = false
            val trackTap = hit == ScrollBarHit.TRACK
            try {
            /*
             * 细条上**按住**：只有这一种方式会变粗。
             * 命中带（右侧 32dp）内任意位置都可长按；长按在父节点 Initial 遍里消费，
             * 避免底下消息行同时弹长按菜单，触发时给一次闷声震动。
             * 没按够时间就移动 → 让列表照常滚动（没有消费过任何事件）。
             */
            if (!state.interactive) {
                val held = awaitLongPressOrCancellation(down.id)
                if (held != null) {
                    held.consume()
                    claimed = true
                    state.mode = ScrollBarMode.DRAGGING
                    currentOnHold.value()
                    currentOnDetach.value()
                } else if (hit == ScrollBarHit.NONE) {
                    return@awaitEachGesture
                }
            }
            // 冻结几何：拖动期间列表在滚，滑块高度会变，不冻的话它会从手指下溜走。
            state.dragTrack = geometry.track
            state.dragThumbHeight = geometry.thumbHeight
            state.dragTravel = geometry.travel
            // 滑块内外都按"当前滑块顶部"对齐，按下不跳。
            val anchor = down.position.y - geometry.thumbTop
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUpIgnoreConsumed()) {
                    if (!claimed && trackTap) {
                        // 点轨道跳转：消费 UP，避免同时点到底下的消息。
                        change.consume()
                        currentOnDetach.value()
                        claimed = true
                        val unit = scrollBarTrackTap(down.position.y, geometry)
                        applyScrollBarTarget(
                            state = state,
                            listState = listState,
                            unit = unit,
                            rowsProvider = currentRowsProvider.value,
                            previewProvider = currentPreviewProvider.value,
                            scope = currentScope.value,
                            onDetent = currentOnDetent.value,
                        )
                    }
                    break
                }
                if (!claimed) {
                    if (change.uptimeMillis - downTime >= viewConfiguration.longPressTimeoutMillis) {
                        break // 长按让位给消息菜单
                    }
                    // 用**相对按下的累计位移**判 slop：逐事件位移在慢速拖动时很小，
                    // 用 delta 会永远判不到超过 slop。
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (kotlin.math.hypot(dx, dy) > viewConfiguration.touchSlop) {
                        if (abs(dx) > abs(dy)) break // 横向让位（系统返回等）
                        claimed = true
                        state.mode = ScrollBarMode.DRAGGING
                        change.consume()
                        currentOnDetach.value()
                    }
                }
                if (claimed) {
                    change.consume()
                    val raw = (change.position.y - anchor) / geometry.travel.coerceAtLeast(1f)
                    applyScrollBarTarget(
                        state = state,
                        listState = listState,
                        unit = scrollBarDampedUnit(raw),
                        rowsProvider = currentRowsProvider.value,
                        previewProvider = currentPreviewProvider.value,
                        scope = currentScope.value,
                        onDetent = currentOnDetent.value,
                    )
                }
            }
            completed = true
            } finally {
                // 路径 / 行结构变化会取消 pointerInput：取消时也必须清掉胶囊和拖动态。
                state.endDrag()
                if (completed && claimed) currentOnResume.value()
            }
        }
        }
}

/** 拖动/点轨道 → 写状态 + O(1) 定位 + 更新胶囊文本（行变化才更新）。 */
private fun applyScrollBarTarget(
    state: ChatScrollBarState,
    listState: LazyListState,
    unit: Float,
    rowsProvider: () -> List<MessageListEntry>,
    previewProvider: (MessageListEntry) -> String,
    scope: CoroutineScope,
    onDetent: () -> Unit = {},
) {
    val clamped = unit.coerceIn(0f, 1f)
    state.dragUnit = clamped
    val rows = rowsProvider()
    if (rows.isEmpty()) return
    val row = scrollBarRowForUnit(clamped, rows.size)
    // 同一个行内继续移动：滑块照常跟手，但**不再请求列表重排** ——
    // 拖动事件 90–120Hz，跨行一秒只有几次，不判重就会每帧要求一次重排。
    if (row == state.dragRow) return
    state.dragRow = row
    state.previewText = rows.getOrNull(row)?.let(previewProvider)
    // 跨过一条消息：给一次"刻度"式的清脆小震动（与滑块吸附同一档）。
    onDetent()
    when {
        /*
         * 最后一条按「底对齐」落地，而不是顶对齐。
         *
         * 顶对齐只是把最后一条摆到视口顶部：它下面还有"读完它"的那一屏，
         * 拖到端点也永远差一截 —— 用户反馈的"拖不回最底部"就是这么来的。
         * `scrollToBottom` 本身就是 O(1)：跳到最后一条，再补最后那一点。
         * 它是挂起函数，而手势作用域（`awaitEachGesture`）不允许直接调用，
         * 所以丢给外部 scope 跑 —— 拖动本身不等它，滑块继续跟手。
         */
        row == rows.lastIndex -> scope.launch { listState.scrollToBottom() }
        /*
         * 其余行用 `requestScrollToItem`：它把落点排进**下一次测量**，不挂协程、
         * 不抢滚动 mutex、也不会取消/重建上一段惯性滑动 —— 比每帧
         * `scrollToItem`（suspending，新事件会取消旧调用）跟手得多。
         */
        row in 0 until listState.layoutInfo.totalItemsCount ->
            listState.requestScrollToItem(row, 0)
    }
}
