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
import kotlinx.coroutines.Job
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
    /** Last row actually requested from the list (coalesced jump target). */
    var appliedRow: Int = -1
    /** Latest target row not yet applied by the per-frame coalescer. */
    var pendingRow: Int = -1
    /** Coalescer job; plain field (never read in composition). */
    var jumpJob: Job? = null
    /** Throttle for detent haptics so a fast drag cannot vibrate every event. */
    var lastDetentAt: Long = 0L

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


    /** 最近一次消息视口（绘制层）尺寸，由 [ChatScrollBar] 的 onSizeChanged 维护。 */
    var layoutWidthPx: Float = 0f
    var layoutHeightPx: Float = 0f

    /** 底部浮层（输入栏等）占掉的高度：滑块与胶囊要停在这条线以上，否则会被盖住。 */
    var bottomInsetPx: Int = 0

    val interactive: Boolean get() = mode == ScrollBarMode.READY || mode == ScrollBarMode.DRAGGING

    fun endDrag() {
        jumpJob?.cancel()
        jumpJob = null
        pendingRow = -1
        appliedRow = -1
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

internal val ScrollBarThinWidth = 3.dp
internal val ScrollBarReadyWidth = 6.dp
internal val ScrollBarReadyMinThumb = 48.dp
internal val ScrollBarHitWidth = 32.dp
internal val ScrollBarEndMargin = 3.dp
internal val ScrollBarThinSlop = 12.dp

internal const val ScrollBarReadyDelayMs = 150L
internal const val ScrollBarThinFadeMs = 700L
internal const val ScrollBarReadyFadeMs = 900L
internal const val ScrollBarFadeAnimMs = 200L

/** 停手 / 内容变化后，滑块长度向真实比例靠拢的速度（每帧约 5 帧到位）。 */
internal const val ScrollBarFractionFollow = 0.2f

/**
 * How long the finger must rest on a row before the heavy list is repositioned
 * while the thumb is still held. Continuous sliding only moves the thumb and
 * preview capsule (no per-row LazyList remeasure = no dropped frames); the list
 * catches up when the finger pauses for this long and again on release.
 * Measured per-jump frames on long Markdown rows were 100–150ms
 * (`artifacts/r36-gfx-scrollbar.txt`), so jumping during active sliding can
 * never be smooth.
 */
internal const val ScrollBarIdleCommitMs = 600L

/** Minimum interval between detent haptics while dragging across rows. */
internal const val ScrollBarDetentIntervalMs = 60L


/** 比例≈1 说明内容还不到一屏，这个值没有意义，不参与冻结。 */
internal const val ScrollBarFullFraction = 0.995f

/** 最多记住多少条已测量高度；超了清空重来，不为一条滚动条一直攒内存。 */
internal const val ScrollBarExtentSamples = 4096

/**
 * 胶囊右缘与轨道右缘的距离（px 由调用处换算）。
 *
 * 至少让开整条 [ScrollBarHitWidth]（32dp 命中带）+ 两侧各一个 [Space.Gap]：
 * 手指按在条上时，拇指宽度会把条左侧的区域盖住 —— 胶囊贴着条放，等于一按就看不见。
 */
internal val ScrollBarCapsuleClearance = ScrollBarHitWidth + Space.Gap * 2f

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

    Box(
        modifier = modifier.fillMaxSize().onSizeChanged {
            /*
             * Record the draw layer's own viewport size. The drag gesture now lives
             * on the same message-viewport Box (below the toolbar, behind the
             * composer), so pointer coordinates, hit-testing, frozen drag geometry
             * and this Canvas all share one coordinate space. The old Layout-level
             * gesture included the toolbar height, letting a held thumb travel under
             * the composer and shifting its grab point by the toolbar height.
             */
            state.layoutWidthPx = it.width.toFloat()
            state.layoutHeightPx = it.height.toFloat()
        },
    ) {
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
