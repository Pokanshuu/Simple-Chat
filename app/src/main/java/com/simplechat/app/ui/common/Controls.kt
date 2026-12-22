package com.simplechat.app.ui.common

import dev.simpleui.android.CornerGeometry

import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.LiquidGrid
import dev.simpleui.android.SimpleGrid
import dev.simpleui.android.UiGrid
import dev.simpleui.android.SimpleMenuMotion
import dev.simpleui.android.LiquidMenuMotion
import dev.simpleui.android.liquidMenuContent
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.controlPress
import dev.simpleui.android.styledIconAction
import dev.simpleui.android.controlThumb
import dev.simpleui.android.whiteControlThumb
import dev.simpleui.android.recordControlScene
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import androidx.compose.animation.core.spring
import com.simplechat.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.menuGlassBackground
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.data.NativeCore
import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.withFrameNanos

// ══════════════════════════════════════════════════════════
//  布局刻度
// ══════════════════════════════════════════════════════════

/**
 * 全局间距刻度。
 *
 * 只有一个目的：**别让 12 / 14 / 16 混着用**。此前抽屉里搜索框内缩 16dp、
 * 会话行内缩 8dp，两个色块左右对不齐，一眼就能看出来。
 */
object Space {
    /** 屏幕左右安全内边距。所有页面的一级内容都从这里开始。 */
    val Screen = SimpleGrid.screen

    /** 卡片 / 浮层 / 面板的内部内边距。 */
    val Card = SimpleGrid.card

    /** 行内元素之间（图标与文字、相邻按钮）。 */
    val Inline = SimpleGrid.inline

    /** 组内元素的纵向间距。 */
    val Gap = SimpleGrid.gap

    /** 分组之间的纵向间距。 */
    val Section = SimpleGrid.section

    /**
     * 单行条目的统一行高：抽屉会话行、设置里的每一行、菜单项**同一个数**。
     *
     * 抽屉原来 46dp、菜单 46dp、设置行 50/54dp 各写各的，同一块屏幕上三种节奏。
     * 对齐 DeepSeek 官方栅格：参考截图行距约 100px（≈2.19px/dp）→ 46dp，
     * 即「图标 + 22dp 文字 + 上下各 12dp」。抽屉、设置、菜单仍共用这一个数。
     */
    val Row = SimpleGrid.row

    /** 单行条目的上下内边距。与 [Row] 配对使用。 */
    val RowPadY = SimpleGrid.rowPadY

    /** 抽屉、设置和菜单的行首图标尺寸。 */
    val Icon = SimpleGrid.icon

    /** 行首图标与文字的间距。 */
    val IconGap = SimpleGrid.iconGap
}

// ══════════════════════════════════════════════════════════
//  圆角规格：只有四档
// ══════════════════════════════════════════════════════════

/** 胶囊形（全圆角）。**所有**输入框、搜索框、带文字 / 带箭头的按钮一律用它。 */
val PillShape = RoundedCornerShape(percent = 50)

/**
 * 胶囊形搜索 / 输入条的**粗细**（内边距的纵向值）。
 *
 * 抽屉的搜索框与全屏搜索页的搜索框共用 —— 之前一处 10dp、一处 12dp，
 * 两条并排看明显一个粗一个细。**以搜索页那条为准**，横向内边距各留各的
 * （抽屉要与分组标题对齐，见 `HistoryDrawer.DrawerTextInset`）。
 */
val FieldThickness = 12.dp

/** 列表行、小卡片。 */
val SoftShape
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.softShape

/** 大卡片与浮层菜单。 */
val MenuShape
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.menuShape

/** 多行容器（输入栏、输入面板）。 */
val ContainerShape
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.containerShape

/** 消息气泡：靠近发出侧的一角收紧，给内容一个方向感。 */
val BubbleShapeOut
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.bubbleOut
val BubbleShapeIn
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.bubbleIn

// ══════════════════════════════════════════════════════════
//  滑块
// ══════════════════════════════════════════════════════════

/**
 * 自定义滑块。
 *
 * 与 Material3 `Slider` 的区别（都是实测反馈出来的）：
 * - 指示器是**正圆**，按下时**放大**（触感反馈）；
 * - **点击轨道可直接跳转**，而不是只能拖动 —— Material 的 Slider 在
 *   离散档位下点轨道只走一格，甚至没反应；
 * - 刻度线画在轨道上下两侧，一眼能看出有几档。
 *
 * @param intervals 档位间隔数；0 表示连续无刻度。每个端点和刻度均可选。
 */
@Composable
fun AppSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    intervals: Int = 0,
    enabled: Boolean = true,
    /** 手势结束时回调一次。用于"拖动时只预览、松手才落盘"。 */
    onValueChangeFinished: (() -> Unit)? = null,
    /**
     * 每个刻度的文案。传了就画在轨道下方，**中心与刻度严格对齐**。
     *
     * 不要在调用方用 `Row + weight(1f)` 自己排 —— 那样标签中心在
     * `(i+0.5)/n`，而刻度在 `i/n`，天然错半个格。
     */
    tickLabels: List<String>? = null,
    /** 高亮第几个刻度文案。 */
    selectedTick: Int = -1,
    /** Optional magnetic stop on an otherwise continuous slider. */
    detent: Float? = null,
    /** Multiple magnetic stops, expressed in the same value range. */
    detents: List<Float> = emptyList(),
    /** Positions for [tickLabels]; defaults to evenly spaced positions. */
    tickPositions: List<Float>? = null,
) {
    val colors = LocalChatColors.current
    val glassPress = rememberLiquidControlPress()
    val glassTrack = rememberBackdropSource(glassPress != null && rememberLiveBlurAvailable())
    val parentScene = LocalBackdropSource.current?.scene
    val density = LocalDensity.current

    var pressed by remember { mutableStateOf(false) }
    var steppedDrag by remember { mutableStateOf<Float?>(null) }
    var width by remember { mutableStateOf(0f) }
    // pointerInput 的 block 只在 key 变化时重建，直接闭包捕获会拿到旧 lambda
    val changeCallback by rememberUpdatedState(onValueChange)
    val finishedCallback by rememberUpdatedState(onValueChangeFinished)

    val thumbIdle = with(density) { 9.dp.toPx() }
    val thumbActive = with(density) { 13.dp.toPx() }
    val trackThin = with(density) { (if (glassPress != null) 2.dp else 3.dp).toPx() }
    val trackThick = with(density) { (if (glassPress != null) 2.dp else 5.dp).toPx() }
    val tickHeight = with(density) { 7.dp.toPx() }
    val edge = with(density) { 16.dp.toPx() }

    val activeColor = MaterialTheme.colorScheme.primary
    val idleColor = colors.outline
    val thumbFill = colors.card
    val tickColor = colors.placeholder

    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    fun steppedValue(f: Float): Float = valueRange.start +
        (f * intervals).roundToInt().toFloat() / intervals * span
    val opticalPosition = if (glassPress != null) {
        animateFloatAsState(steppedDrag ?: fraction, spring(1f, 1764f), label = "liquidSliderPosition")
    } else null

    val detentValues = (detents + listOfNotNull(detent)).filter { it in valueRange }.distinct().sorted()
    val detentFractions = detentValues.map { (it - valueRange.start) / span }
    val haptics = LocalHapticFeedback.current

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .controlPress(glassPress)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(valueRange), valueRange, (intervals - 1).coerceAtLeast(0))
                    if (!enabled) disabled() else setProgress { requested ->
                        val next = requested.coerceIn(valueRange)
                        onValueChange(if (intervals > 0) steppedValue((next - valueRange.start) / span) else next)
                        onValueChangeFinished?.invoke()
                        true
                    }
                }
                .onSizeChanged { width = it.width.toFloat() }
                .pointerInput(enabled, valueRange, width, edge, intervals, detentFractions, haptics) {
                    if (!enabled || width <= 0f) return@pointerInput
                    val usable = (width - edge * 2f).coerceAtLeast(1f)
                    awaitEachGesture {
                        var snappedTo: Float? = null
                        var lastStep: Int? = null
                        fun emitAt(x: Float) {
                            val f = ((x - edge) / usable).coerceIn(0f, 1f)
                            if (intervals > 0) {
                                val grid = f * intervals
                                val lower = grid.toInt()
                                val local = grid - lower
                                // Keep the lens moving between thresholds, but
                                // reduce its movement near each magnetic stop.
                                steppedDrag = (lower + local * local * (3f - 2f * local)) / intervals
                                val step = grid.roundToInt()
                                if (lastStep != null && lastStep != step) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastStep = step
                                changeCallback(if (NativeCore.enabled) {
                                    NativeCore.sliderValue(valueRange.start, valueRange.endInclusive, span / intervals, x, edge, edge + usable)
                                } else steppedValue(f))
                                return
                            }
                            val snapRadius = if (snappedTo != null) 11.dp.toPx() else 7.dp.toPx()
                            val nearest = detentFractions.minByOrNull { abs(f - it) }
                            val nextSnapped = nearest != null && f > 0f && f < 1f && abs(f - nearest) * usable <= snapRadius
                            if (nextSnapped && snappedTo == null) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            snappedTo = nearest?.takeIf { nextSnapped }
                            changeCallback(valueRange.start + (snappedTo ?: f) * span)
                        }
                        val down = awaitFirstDown()
                        pressed = true
                        try {
                            emitAt(down.position.x)
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                emitAt(change.position.x)
                                change.consume()
                            }
                        } finally {
                            pressed = false
                            steppedDrag = null
                            finishedCallback?.invoke()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(44.dp).then(
                glassTrack?.scene?.let { Modifier.recordControlScene(it, parentScene) } ?: Modifier,
            )) {
            val cy = size.height / 2f
            val startX = edge
            val endX = size.width - edge
            val radius = if (pressed) thumbActive else thumbIdle
            val thumbX = startX + (endX - startX) * (opticalPosition?.value ?: fraction)
            val lineWidth = if (pressed) trackThick else trackThin

            // 刻度：先画，被轨道覆盖中段，两端露出来当"齿"
            if (intervals > 0) {
                repeat(intervals + 1) { index ->
                    val tx = startX + (endX - startX) * (index.toFloat() / intervals)
                    drawLine(
                        color = tickColor,
                        start = Offset(tx, cy - tickHeight / 2f),
                        end = Offset(tx, cy + tickHeight / 2f),
                        strokeWidth = trackThin,
                        cap = StrokeCap.Round,
                    )
                }
            }

            drawLine(
                color = idleColor,
                start = Offset(startX, cy),
                end = Offset(endX, cy),
                strokeWidth = lineWidth,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = if (enabled) activeColor else idleColor,
                start = Offset(startX, cy),
                end = Offset(thumbX, cy),
                strokeWidth = lineWidth,
                cap = StrokeCap.Round,
            )

            detentFractions.forEach { fraction ->
                val x = startX + (endX - startX) * fraction
                drawCircle(tickColor, radius = 2.dp.toPx(), center = Offset(x, cy + 7.dp.toPx()))
            }
            if (glassPress == null) {
                drawCircle(color = thumbFill, radius = radius, center = Offset(thumbX, cy))
                drawCircle(color = if (enabled) activeColor else idleColor, radius = radius,
                    center = Offset(thumbX, cy), style = Stroke(width = 1.5.dp.toPx()))
            }
            }
            if (glassPress != null && opticalPosition != null) {
                Box(Modifier.align(Alignment.CenterStart)
                    .offset { IntOffset((edge + (width - edge * 2f) * opticalPosition.value - thumbIdle).roundToInt(), 0) }
                    .size(18.dp)
                    .whiteControlThumb(glassTrack?.scene ?: parentScene, glassPress, shadow = true))
            }
        }

        if (tickLabels != null) {
            Spacer(Modifier.height(6.dp))
            SliderTickLabels(
                labels = tickLabels,
                positions = tickPositions,
                selectedIndex = selectedTick,
                edgePx = edge,
                selectedColor = activeColor,
                normalColor = tickColor,
            )
        }
    }
}

/**
 * 刻度文案：逐个按**刻度的实际横坐标**居中，而不是用 `Row + weight` 平分。
 *
 * 后者的标签中心在 `(i+0.5)/n`，刻度在 `i/n` —— 会稳定错开半格，
 * 看上去就是"high / max 没对上刻度"。
 */
@Composable
private fun SliderTickLabels(
    labels: List<String>,
    positions: List<Float>? = null,
    selectedIndex: Int,
    edgePx: Float,
    selectedColor: Color,
    normalColor: Color,
) {
    var totalWidth by remember { mutableIntStateOf(0) }
    val labelWidths = remember { mutableStateMapOf<Int, Int>() }
    val lastIndex = (labels.size - 1).coerceAtLeast(1)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(18.dp)
            .onSizeChanged { totalWidth = it.width },
    ) {
        labels.forEachIndexed { index, text ->
            val labelWidth = labelWidths[index] ?: 0
            val position = positions?.getOrNull(index)?.coerceIn(0f, 1f) ?: index.toFloat() / lastIndex
            val tickX = edgePx + (totalWidth - edgePx * 2f) * position

            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = if (index == selectedIndex) selectedColor else normalColor,
                maxLines = 1,
                modifier = Modifier
                    // 让文案的中心落在刻度上
                    .offset { IntOffset((tickX - labelWidth / 2f).roundToInt(), 0) }
                    .onSizeChanged { labelWidths[index] = it.width },
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
//  进度环
// ══════════════════════════════════════════════════════════

/**
 * 环形进度。用于「上下文占用」这类**常驻**的少量信息。
 *
 * 比线性进度条省横向空间：一个环 + 4 个字符就能说清"1M 里用了 12k"，
 * 而输入栏第二行本来就很挤。
 */
@Composable
fun ProgressRing(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
    trackColor: Color = Color.Unspecified,
    size: Dp = 18.dp,
    strokeWidth: Dp = 2.dp,
) {
    val colors = LocalChatColors.current
    val resolvedTrack = if (trackColor == Color.Unspecified) colors.outline else trackColor
    val sweep = (progress.coerceIn(0f, 1f)) * 360f

    Canvas(modifier = modifier.size(size)) {
        val stroke = strokeWidth.toPx()
        val inset = stroke / 2f
        // 显式走 DrawScope.size —— 外层还有个同名参数 size: Dp，直接写会歧义
        val arcSize = Size(this.size.width - stroke, this.size.height - stroke)

        drawArc(
            color = resolvedTrack,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        if (sweep > 0f) {
            drawArc(
                color = color,
                // 从 12 点方向顺时针
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
//  开关
// ══════════════════════════════════════════════════════════

/**
 * 紧凑胶囊开关 —— **全应用唯一的开关**。
 *
 * 不用 Material3 `Switch`：它默认 52×32dp，在设置列表和输入面板里比行标题还抢眼，
 * 而且深色下描边偏粗、滑块带一圈投影。这里 38×22dp，轨道胶囊形、滑块正圆 ——
 * 与「图标按钮是圆、带字按钮是胶囊」的规则保持一致。
 *
 * ⚠️ 想改开关大小**只改这里**。此前设置页和输入面板各写了一个 M3 `Switch`，
 * 于是同一个列表里出现了两种大小（52dp 与 40dp），一眼就看出不齐。
 *
 * 用 `toggleable` 而不是 `clickable`：读屏才会念"开关，已选中"，而不是"按钮"。
 */
@Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalChatColors.current
    val glassPress = rememberLiquidControlPress()
    val glassTrack = rememberBackdropSource(glassPress != null && rememberLiveBlurAvailable())
    val parentScene = LocalBackdropSource.current?.scene
    val density = LocalDensity.current
    val trackWidth = 38.dp
    val trackHeight = 22.dp
    val thumbSize = 16.dp
    val padding = 3.dp

    val travel = trackWidth - thumbSize - padding * 2
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val change by rememberUpdatedState(onCheckedChange)
    var drag by remember { mutableStateOf<Float?>(null) }
    val fraction by animateFloatAsState(
        targetValue = drag ?: if (checked) 1f else 0f,
        animationSpec = if (glassPress != null) spring(1f, 1764f) else if (drag != null) snap() else tween(SwitchThumbMs, easing = MotionEasing),
        label = "switchThumb",
    )
    val thumbOffset = padding + travel * fraction
    val trackColor = if (!enabled) colors.divider else androidx.compose.ui.graphics.lerp(
        colors.outline, MaterialTheme.colorScheme.primary, fraction,
    )

    Box(
        modifier = modifier
            .size(trackWidth, trackHeight)
            .controlPress(glassPress)
            .then(if (glassPress == null) Modifier.clip(PillShape).background(trackColor) else Modifier)
            .pointerInput(enabled, checked, rtl) {
                if (!enabled) return@pointerInput
                val span = travel.toPx() * (if (rtl) -1 else 1)
                awaitEachGesture {
                    // Leave taps to toggleable and vertical swipes to the parent scroller.
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val origin = fraction
                    var selected = origin >= 0.5f
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                            if (!pointer.pressed) {
                                if (drag != null && !pointer.isConsumed && selected != checked) change(selected)
                                break
                            }
                            if (pointer.isConsumed) break
                            val delta = pointer.position - down.position
                            if (drag == null) {
                                if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) >= abs(delta.x)) break
                                if (abs(delta.x) <= viewConfiguration.touchSlop) continue
                            }
                            pointer.consume()
                            val distance = delta.x / span
                            val next = if (NativeCore.enabled) NativeCore.switchPosition(origin, distance)
                                else (origin + distance).coerceIn(0f, 1f)
                            drag = next
                            if ((next >= 0.5f) != selected) {
                                selected = !selected
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    } finally {
                        drag = null
                    }
                }
            }
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = null,
                indication = dev.simpleui.android.styledIndication(MaterialTheme.colorScheme.onSurface),
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (glassPress != null) Box(Modifier.matchParentSize()
            .then(glassTrack?.scene?.let { Modifier.recordControlScene(it, parentScene) } ?: Modifier)
            .background(trackColor, PillShape))
        Box(Modifier.offset { IntOffset(with(density) { thumbOffset.roundToPx() }, 0) }
            .size(thumbSize).then(if (glassPress != null)
                if (enabled) Modifier.whiteControlThumb(glassTrack?.scene ?: parentScene, glassPress)
                else Modifier.controlThumb(colors.placeholder, glassTrack?.scene ?: parentScene, glassPress)
            else Modifier.clip(CircleShape).background(if (enabled) Color.White else colors.placeholder)))
    }
}

/** 滑块滑动时长。够看出"滑过去"，又不至于点完还等它。 */
private const val SwitchThumbMs = 160

// ══════════════════════════════════════════════════════════
//  按钮：只有两种形状
// ══════════════════════════════════════════════════════════

/** Compact visible circle within a 48dp pointer/touch area. Shared by page headers. */
@Composable
fun PageHeaderAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    val liquid = dev.simpleui.android.LocalVisualStyle.current == com.simplechat.app.ui.theme.UiStylePreset.LIQUID
    Box(modifier.size(UiGrid.touchTarget), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(if (liquid) LiquidGrid.headerSurface else 32.dp)
                .then(if (liquid) Modifier.styledIconAction(colors.card.copy(alpha = LiquidGrid.headerTintAlpha), LocalBackdropSource.current?.scene, onClick = onClick)
                    else Modifier.clip(CircleShape).background(colors.fieldBackground).clickable(onClick = onClick)),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.fillMaxSize().then(if (liquid) Modifier.testTag("liquid-header-action-surface") else Modifier),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(LiquidGrid.headerIcon))
            }
        }
    }
}

/**
 * **纯图标按钮 = 圆形。**
 *
 * 全应用只有这一种圆形按钮实现。此前的毛病是圆形 / 胶囊 / 圆角矩形混用，
 * 界面上同一行里三种形状并存，很乱。
 */
@Composable
fun IconCircleButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp = 18.dp,
    enabled: Boolean = true,
    /** 非空则铺一层底色。 */
    background: Color? = null,
    tint: Color? = null,
    /** 描边。与「图标 + 箭头」的胶囊入口保持同一套视觉语言。 */
    outlined: Boolean = false,
    outlineColor: Color? = null,
    /** 形状。默认圆形；配合更宽的 [width] 传 `PillShape` 就是胶囊。 */
    shape: Shape = CircleShape,
    /** 宽。默认与 [size] 相同（正方形/圆）；胶囊形要显式给一个更宽的值。 */
    width: Dp = size,
    animateIcon: Boolean = false,
    /** 长按动作；非空时与单击共存（收藏按钮用它选收藏夹）。 */
    onLongClick: (() -> Unit)? = null,
    /** 长按动作的无障碍描述。 */
    onLongClickLabel: String? = null,
) {
    val colors = LocalChatColors.current
    val glassPress = rememberLiquidControlPress()
    // Same idle-solid rule as CapsuleButton: mount the liquid lens only while
    // actually pressed; idle icons stay lightweight solid/transparent hits.
    val glassActive = glassPress?.pressed == true
    val scene = LocalBackdropSource.current?.scene
    val resolvedTint = tint ?: when {
        !enabled -> colors.placeholder
        else -> MaterialTheme.colorScheme.onSurface
    }
    // Keep the interaction node stable while the pressed state swaps the
    // surface implementation: installing it before the glass branch prevents
    // the touch-up from being lost when recomposition adds the lens.
    val clickModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = null,
            indication = dev.simpleui.android.styledIndication(
                resolvedTint, nativeRippleSampler.takeIf { NativeCore.enabled },
            ),
            enabled = enabled, onClick = onClick,
            onLongClick = onLongClick, onLongClickLabel = onLongClickLabel,
        )
    } else {
        Modifier.simpleRowClick(resolvedTint, onClick, enabled)
    }
    Box(
        modifier = modifier
            .width(width)
            .height(size)
            .then(
                if (glassPress != null) {
                    Modifier.controlPress(glassPress)
                        .then(clickModifier)
                        .then(if (glassActive) Modifier.controlThumb(background ?: Color.Transparent, scene, glassPress)
                            else Modifier.clip(shape).then(if (background != null) Modifier.background(background) else Modifier))
                } else {
                    Modifier.clip(shape)
                        .then(if (background != null) Modifier.background(background) else Modifier)
                        .then(
                            if (outlined) {
                                Modifier.border(
                                    width = 1.dp,
                                    color = outlineColor ?: colors.outline,
                                    shape = shape,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .then(clickModifier)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (animateIcon) {
            Crossfade(
                targetState = icon,
                modifier = Modifier.size(iconSize).semantics {
                    if (contentDescription != null) this.contentDescription = contentDescription
                },
                animationSpec = tween(160),
                label = "icon",
            ) { current -> Icon(current, null, tint = resolvedTint, modifier = Modifier.size(iconSize)) }
        } else {
            Icon(icon, contentDescription, tint = resolvedTint, modifier = Modifier.size(iconSize))
        }
    }
}

@Composable
internal fun CopyIconButton(size: Dp, iconSize: Dp, tint: Color, description: String, onCopy: () -> Unit) {
    var feedback by remember { mutableIntStateOf(0) }
    LaunchedEffect(feedback) {
        if (feedback != 0) {
            delay(1500)
            feedback = 0
        }
    }
    val copied = feedback != 0
    IconCircleButton(
        icon = if (copied) AppIcons.Check else AppIcons.Copy,
        contentDescription = if (copied) stringResource(R.string.md_copied) else description,
        onClick = {
            onCopy()
            feedback++
        },
        size = size,
        iconSize = iconSize,
        tint = if (copied) MaterialTheme.colorScheme.primary else tint,
        animateIcon = true,
    )
}

/**
 * **带文字的按钮 = 胶囊。**
 *
 * 用于「深度思考」「创作模式」这类标签，以及各处确认按钮。
 */
@Composable
fun CapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    /** true = 描边（默认）；false = 无边框的裸胶囊。 */
    outlined: Boolean = true,
) {
    val colors = LocalChatColors.current
    val glassPress = rememberLiquidControlPress()
    // Idle capsules are ordinary solid pills. The transient lens/render path
    // is only mounted while pressed; leaving two liquidSurface nodes mounted
    // in a scrolling folder row made a Favorites page transition draw ~12ms
    // extra per frame on the API34 emulator even though nothing was pressed.
    val glassActive = glassPress?.pressed == true
    val contentColor = when {
        !enabled -> colors.placeholder
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }

    val borderColor = if (selected) MaterialTheme.colorScheme.primary else colors.outline

    Row(
        modifier = modifier
            .then(
                if (glassPress != null) {
                    Modifier.controlPress(glassPress)
                        .simpleRowClick(contentColor, onClick, enabled)
                        .then(if (glassActive) Modifier.controlThumb(
                            if (selected) colors.capsuleSelected else Color.Transparent,
                            LocalBackdropSource.current?.scene, glassPress)
                            else Modifier.clip(PillShape).background(if (selected) colors.capsuleSelected else Color.Transparent))
                } else {
                    Modifier.clip(PillShape)
                        .background(if (selected) colors.capsuleSelected else Color.Transparent)
                        .then(
                            if (outlined) {
                                Modifier.border(
                                    width = 1.dp,
                                    color = if (enabled) borderColor else colors.divider,
                                    shape = PillShape,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .simpleRowClick(contentColor, onClick, enabled)
                },
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (trailingIcon != null) Modifier.weight(1f, fill = false) else Modifier,
        )
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
//  长按菜单
// ══════════════════════════════════════════════════════════

/** 菜单宽度。**固定值** —— 宽度随内容浮动会让同一组件在每处长不一样。 */
val MenuWidth = SimpleGrid.menuWidth

/** 菜单项固定行高。46dp：离 48dp 的触控下限只差一点，视觉上又不至于太松散。 */
private val MenuItemHeight = Space.Row

/** 菜单与锚点的间隙。 */
private val MenuGap = SimpleGrid.menuAnchorGap

/**
 * 为阴影预留的绘制空间。
 *
 * `Popup` 的窗口尺寸就是内容尺寸，阴影画在内容之外的部分会被直接裁掉 ——
 * 表现是浮层边缘"阴影断了"。预留一圈后阴影才能自然扩散。
 * 36dp = 16dp 档在最大面积系数下的外延（约 34dp）+ 一点余量。
 */
private val MenuShadowBleed = 36.dp

/**
 * 菜单定位。两条规则，按触发方式区分：
 *
 * - **点击控件触发**（外观、模型列表…）：贴在锚点下方，且**右边缘对齐锚点右边缘**。
 *   左对齐会让菜单从控件左侧"长出来"，和控件右对齐的布局（数值 + 箭头）对不上。
 * - **长按触发**：**跟手** —— 从手指落点弹出，而不是从控件左边缘。
 *
 * 横向越界钳回窗口内，下方放不下则翻到上方。
 */
private class AppMenuPositionProvider(
    private val gapPx: Int,
    /** 浮层内为阴影预留的空白（上下左右各一份，px）。 */
    private val bleedPx: Int,
    /** 长按落点（相对锚点，px）。非空即"跟手"模式。 */
    private val touchPoint: IntOffset?,
    /** 右对齐锚点右边缘。 */
    private val alignEnd: Boolean,
    private val cornerOrigin: Boolean,
    /** 回报菜单最终落在落点的**哪一侧**（true = 被翻到了上方），用于选缩放支点。 */
    private val onSide: (above: Boolean) -> Unit = {},
    /** 回报相对 Popup 内容（含 bleed）的归一化缩放支点；fallback 时传 null。 */
    private val onPivot: (x: Float?, y: Float?) -> Unit = { _, _ -> },
) : PopupPositionProvider {

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        // popupContentSize 含 bleed，先还原出**卡片本身**的尺寸
        val cardWidth = popupContentSize.width - bleedPx * 2
        val cardHeight = popupContentSize.height - bleedPx * 2
        onPivot(null, null)
        val pointX = anchorBounds.left + (touchPoint?.x ?: 0)
        val pointOpensLeft = cornerOrigin && touchPoint != null &&
            pointX + cardWidth * 1.08f + bleedPx > windowSize.width && pointX > windowSize.width / 2
        val alignment = when {
            cornerOrigin && touchPoint != null -> if (pointOpensLeft) 2 else 0
            touchPoint != null -> 1
            alignEnd -> 2
            else -> 0
        }

        if (NativeCore.enabled) {
            val anchorX = if (touchPoint != null) anchorBounds.left + touchPoint.x else anchorBounds.left
            val anchorY = if (touchPoint != null) anchorBounds.top + touchPoint.y else anchorBounds.top
            val anchorWidth = if (touchPoint != null) 0 else anchorBounds.width
            val anchorHeight = if (touchPoint != null) 0 else anchorBounds.height
            val layout = NativeCore.popupLayout(
                anchorX.toFloat(), anchorY.toFloat(), anchorWidth.toFloat(), anchorHeight.toFloat(),
                windowSize.width.toFloat(), windowSize.height.toFloat(),
                cardWidth.toFloat(), cardHeight.toFloat(), 0,
                alignment,
                gapPx.toFloat(), bleedPx.toFloat(),
            )
            if (layout != null && layout.size >= 6) {
                val above = layout[4] > 0f
                onSide(above)
                // Rust returns the card rect in window coordinates. Compose positions
                // the whole Popup, which also contains the shadow bleed around the card.
                val popupWidth = popupContentSize.width.toFloat().coerceAtLeast(1f)
                val popupHeight = popupContentSize.height.toFloat().coerceAtLeast(1f)
                val pivot = if (cornerOrigin && touchPoint != null) {
                    if (pointOpensLeft) 1f else 0f
                } else layout[2]
                val pivotX = (bleedPx + pivot * cardWidth) / popupWidth
                val pivotY = (bleedPx + layout[3] * cardHeight) / popupHeight
                onPivot(pivotX.coerceIn(0f, 1f), pivotY.coerceIn(0f, 1f))
                return IntOffset(
                    (layout[0] - bleedPx).roundToInt(),
                    (layout[1] - bleedPx).roundToInt(),
                )
            }
        }

        // 让卡片连同阴影一起留在窗口内
        val minX = bleedPx
        val maxX = (windowSize.width - cardWidth - bleedPx).coerceAtLeast(minX)
        val minY = bleedPx
        val maxY = (windowSize.height - cardHeight - bleedPx).coerceAtLeast(minY)

        // A Liquid context menu keeps its opening corner at the press point.
        val desiredX = when {
            touchPoint != null && cornerOrigin -> pointX - (if (pointOpensLeft) cardWidth else 0)
            touchPoint != null -> pointX - cardWidth / 2
            alignEnd -> anchorBounds.right - cardWidth
            else -> anchorBounds.left
        }
        val cardX = desiredX.coerceIn(minX, maxX)

        // ── 纵向：优先在下方 ────────────────────────────────
        val belowY = when {
            touchPoint != null -> anchorBounds.top + touchPoint.y + gapPx
            else -> anchorBounds.bottom + gapPx
        }
        val cardY = if (belowY <= maxY) {
            belowY
        } else {
            // 翻到上方：长按模式下以落点为准，否则以锚点顶部为准
            val aboveY = when {
                touchPoint != null -> anchorBounds.top + touchPoint.y - cardHeight - gapPx
                else -> anchorBounds.top - cardHeight - gapPx
            }
            aboveY
        }
        // 根据菜单在锚点的上方还是下方选择缩放支点。
        onSide(cardY != belowY)
        val clampedY = cardY.coerceIn(minY, maxY)
        if (cornerOrigin && touchPoint != null) {
            onPivot(
                (bleedPx + if (pointOpensLeft) cardWidth.toFloat() else 0f) / popupContentSize.width,
                (bleedPx + if (cardY != belowY) cardHeight.toFloat() else 0f) / popupContentSize.height,
            )
        }

        return IntOffset(cardX - bleedPx, clampedY - bleedPx)
    }
}

/**
 * 触摸本区域时收起输入法与焦点，**不消费事件**。
 *
 * 用 `PointerEventPass.Initial` 读一眼就走：被点的控件（消息气泡、按钮）
 * 照常收到事件。若改用 `clickable`，会把落在这一层上的点击**吃掉**，
 * 气泡就点不动了。
 *
 * 挂在消息区、顶栏这类"非输入"区域上；**不要**挂在输入栏自身，
 * 否则点输入框反而会把键盘收掉。
 */
@Composable
fun Modifier.dismissKeyboardOnTouch(clearFocus: () -> Boolean = { true }): Modifier {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val shouldClearFocus by rememberUpdatedState(clearFocus)

    return this.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                if (change.pressed && !change.previousPressed) {
                    // A text selection also owns focus. Clearing it on DOWN destroys the
                    // range before we can distinguish a tap from a scroll.
                    if (shouldClearFocus()) focusManager.clearFocus()
                    keyboard?.hide()
                }
            }
        }
    }
}

/**
 * 记录最近一次按下的落点（相对当前节点，px），**不消费事件**。
 *
 * `combinedClickable` 的 `onLongClick` 不提供坐标，所以只能自己旁听一次
 * 按下事件 —— 用 `PointerEventPass.Initial` 在 Main 之前读一眼就走，
 * 不 `consume()`，点击、水波纹、长按都照常工作。
 *
 * @return `first` 取当前落点，`second` 是必须挂到目标节点上的 Modifier
 */
@Composable
fun rememberPressPosition(): Pair<() -> IntOffset, Modifier> {
    val position = remember { mutableStateOf(IntOffset.Zero) }

    val listener = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                if (change.pressed && !change.previousPressed) {
                    position.value = IntOffset(
                        x = change.position.x.roundToInt(),
                        y = change.position.y.roundToInt(),
                    )
                }
            }
        }
    }

    return ({ position.value }) to listener
}

/**
 * 记录最近一次按下的**窗口坐标**（px），**不消费事件**。
 *
 * 与 [rememberPressPosition] 的分工：
 * - 那个给的是"相对当前节点"的坐标 —— 菜单要跟手弹出，用的是锚点坐标系；
 * - 这里给的是**绝对位置**：「选择文本」要在这同一个点上合成一次长按，
 *   而注入触摸事件用的是窗口坐标系。
 *
 * 用 `PointerEventPass.Initial` 在 Main 之前读一眼就走，不 `consume()`，
 * 因此点击、水波纹、长按、选区都照常工作。
 *
 * @return `first` 取当前落点（还没按过时为 null），`second` 是必须挂到目标节点上的 Modifier
 */
@Composable
fun rememberPressWindowPosition(): Pair<() -> IntOffset?, Modifier> {
    val coordinates = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val position = remember { mutableStateOf<IntOffset?>(null) }

    val listener = Modifier
        .onGloballyPositioned { coordinates.value = it }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull() ?: continue
                    if (change.pressed && !change.previousPressed) {
                        val node = coordinates.value
                        position.value = if (node != null && node.isAttached) {
                            val inWindow = node.localToWindow(change.position)
                            IntOffset(inWindow.x.roundToInt(), inWindow.y.roundToInt())
                        } else {
                            null
                        }
                    }
                }
            }
        }

    return ({ position.value }) to listener
}

/**
 * 圆角卡片菜单 —— **全应用唯一的菜单实现**。
 *
 * 刻意不用 Material3 的 `DropdownMenu`：
 * - 它内部会注入 `MenuDefaults.VerticalPadding`（8dp），我们改不掉，
 *   于是菜单顶部/底部总有一道多余的空白；
 * - 行高固定 48dp、宽度随内容浮动，抽屉和对话页两处就会长得不一样。
 *
 * 自绘 `Popup` 后这三件事都由我们说了算，抽屉与对话页的菜单因此能完全同形。
 *
 * `focusable = true` 换来了「点外部关闭」与「返回键关闭」——
 * 这两件事必须自己接回来，否则菜单会关不掉。
 *
 * Liquid 下由菜单表面统一处理按下滑动：选中遮罩按实际条目边界移动，
 * 松手时才提交；Simple 与单独使用的 [AppMenuItem] 保留原有 clickable。
 *
 * ### 为什么需要一个 `mounted`
 *
 * `Popup` 是**独立窗口**，原先的 `if (!expanded) return` 会让它在一帧内消失，
 * 根本没有做退出动画的余地。这里多留一拍：`expanded` 变 false 后先把退出动画
 * 播完，再把 Popup 摘掉。
 */
@Composable
fun AppMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = MenuWidth,
    /** 长按触发时传落点（px，相对锚点）→ 菜单跟手弹出。 */
    touchPoint: IntOffset? = null,
    /** 点击控件触发时默认右对齐锚点右边缘。 */
    alignEnd: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val liquid = com.simplechat.app.ui.theme.LocalUiStyle.current == com.simplechat.app.ui.theme.UiStylePreset.LIQUID
    val menuShape = MenuShape
    val density = LocalDensity.current
    val gapPx = with(density) { (if (liquid) LiquidGrid.menuAnchorGap else MenuGap).roundToPx() }
    val bleedPx = with(density) { MenuShadowBleed.roundToPx() }
    // One parent-owned selection gesture for the whole Liquid popup.
    val menuInteraction = remember { LiquidMenuState() }

    /*
     * 支点的 y 要跟着"菜单落在落点上方还是下方"走 —— 位置提供者才知道，
     * 所以用一个普通容器接它回报的值。
     *
     * 刻意**不用** Compose 状态：`graphicsLayer` 的 lambda 每帧都会重跑
     * （`progress.value` 在变），届时自然会读到最新值；而写成状态会在
     * layout 期间触发重组，得不偿失。
     */
    val aboveAnchor = remember { booleanArrayOf(false) }
    val nativePivot = remember { floatArrayOf(Float.NaN, Float.NaN) }

    val positionProvider = remember(gapPx, bleedPx, touchPoint, alignEnd, liquid, aboveAnchor, nativePivot) {
        AppMenuPositionProvider(
            gapPx, bleedPx, touchPoint, alignEnd, cornerOrigin = liquid,
            onSide = { above -> aboveAnchor[0] = above },
            onPivot = { x, y ->
                nativePivot[0] = x ?: Float.NaN
                nativePivot[1] = y ?: Float.NaN
            },
        )
    }

    var mounted by remember { mutableStateOf(expanded) }
    val progress = remember { Animatable(0f) }
    // Animatable clears its internal velocity on cancellation. Capture the last
    // frame so reversing this LaunchedEffect does not arrest the Liquid spring.
    val velocity = remember(liquid) { FloatArray(1) }
    /*
     * 整组按压反馈：按压/拖动时只由下面外层唯一的 graphicsLayer 变换整张菜单
     * （玻璃壳 + 文字 + 图标 + 选中遮罩）。menuInteraction.pressing 是快照状态，
     * 这里用 snapshotFlow 驱动 0→1 的轻量弹簧，再在 graphicsLayer 的 lambda 里
     * 读取，避免拖动每帧重组菜单行。松手/取消时 reset() 把 pressing 置回 false，
     * 弹簧回 0，外层变换随之复位；开启/关闭仍沿用 progress 的既有弹簧。
     * 玻璃壳本身在 Liquid 下不再单独按压形变（SurfaceRole.MENU 非 interactive）。
     */
    val press = remember { Animatable(0f) }
    val pressSpec = remember { spring<Float>(dampingRatio = .84f, stiffness = 720f) }
    LaunchedEffect(menuInteraction, liquid) {
        if (!liquid) {
            press.snapTo(0f)
            return@LaunchedEffect
        }
        snapshotFlow { menuInteraction.pressing }.collectLatest { down ->
            press.animateTo(if (down) 1f else 0f, pressSpec)
        }
    }

    LaunchedEffect(expanded, liquid) {
        if (expanded) {
            val attaching = !mounted || progress.value == 0f
            mounted = true
            /*
             * ⚠️ 等两帧再起动画。`Popup` 是**新建一个窗口**，从 `mounted = true`
             * 到它真正上屏要一两帧；不等的话 140ms 的动画已经跑掉一截，
             * 看起来就"没有从手指处放大"这一步，只剩淡入。
             */
            if (attaching || !liquid) {
                withFrameNanos { }
                withFrameNanos { }
            }
            if (liquid) {
                progress.animateTo(1f, LiquidMenuMotion.opening, initialVelocity = velocity[0]) {
                    velocity[0] = this.velocity
                }
                velocity[0] = 0f
            } else progress.animateTo(1f, SimpleMenuMotion.transition)
        } else {
            menuInteraction.reset()
            if (liquid) {
                progress.animateTo(0f, LiquidMenuMotion.closing, initialVelocity = velocity[0]) {
                    velocity[0] = this.velocity
                }
                velocity[0] = 0f
            } else progress.animateTo(0f, SimpleMenuMotion.transition)
            mounted = false
        }
    }
    LaunchedEffect(liquid) { if (!liquid) menuInteraction.reset() }

    if (!mounted) return

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        GlassForeground(InterfaceControl.MENU) {
            val colors = LocalChatColors.current
            val surface = floatingPanelSurface(InterfaceControl.MENU)
            // 所有弹出菜单共用一档，和输入栏同宽而柔的投影；面积差异交给面积系数。
            val shadow = AppTheme.tokens.shadow.panel
            CompositionLocalProvider(LocalLiquidMenuState provides menuInteraction.takeIf { liquid }) {
                Column(
                    modifier = modifier
                        // 淡入时 graphicsLayer 会按自身尺寸合成，所以阴影留白也要包含在该图层内。
                        .graphicsLayer {
                            val phase = progress.value
                            if (liquid) {
                                val openX = LiquidMenuMotion.scale(phase, (size.width - 2f * bleedPx).coerceAtLeast(1f) / density.density)
                                val openY = LiquidMenuMotion.scale(phase, (size.height - 2f * bleedPx).coerceAtLeast(1f) / density.density)
                                // 按压与拖拽共用同一个外层图层、同一个支点和同一个压力值：
                                // 整张菜单一起放大 3.5% 并小幅跟随指针，壳/内容/遮罩绝不各变一套。
                                val pressure = press.value
                                val groupScale = LiquidMenuMotion.pressScale(pressure)
                                scaleX = openX * groupScale
                                scaleY = openY * groupScale
                                val follow = LiquidMenuMotion.pressFollow(menuInteraction.drag, pressure, density.density)
                                translationX = follow.x
                                translationY = follow.y
                                alpha = (phase * 3f).coerceIn(0f, 1f)
                            } else {
                                scaleX = SimpleMenuMotion.scale(phase)
                                scaleY = scaleX
                                alpha = phase
                            }

                            // 图层包含两侧留白，缩放支点仍以菜单卡片的边缘和中心为准。
                            val insetX = bleedPx / size.width.coerceAtLeast(1f)
                            val insetY = bleedPx / size.height.coerceAtLeast(1f)
                            val pivotX = nativePivot[0].takeUnless { it.isNaN() }
                                ?: if (touchPoint != null) 0.5f else 1f - insetX
                            val pivotY = nativePivot[1].takeUnless { it.isNaN() }
                                ?: if (aboveAnchor[0]) 1f - insetY else insetY
                            transformOrigin = TransformOrigin(
                                pivotX,
                                pivotY,
                            )
                        }
                        .padding(MenuShadowBleed)
                        .width(if (liquid && width == MenuWidth) LiquidGrid.menuWidth else width)
                        .then(if (liquid) Modifier.semantics { testTagsAsResourceId = true }.testTag("liquid-menu-surface") else Modifier)
                        .surfaceShadow(
                            shape = menuShape,
                            spec = shadow,
                            opacity = surface.alpha,
                        )
                        // Liquid 的半透明动态玻璃不叠固定 clip；只有 Simple 或实色回退才裁切。
                        .restingSurfaceClip(menuShape, surface)
                        .menuGlassBackground(colors.menuBackground)
                        .then(if (liquid) Modifier else Modifier.border(1.dp, colors.outline, menuShape)),
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .then(if (liquid) Modifier.liquidMenuContent { progress.value } else Modifier)
                            .then(if (liquid) Modifier.liquidMenuInteraction(menuInteraction, neutralSelectionFill()) else Modifier)
                            .padding(vertical = if (liquid) LiquidGrid.menuInset else SimpleGrid.menuInset - SimpleGrid.menuItemGap),
                        content = content,
                    )
                }
            }
        }
    }
}

/**
 * 菜单项：图标 + 文字，固定 [MenuItemHeight] 行高。
 *
 * Liquid 下由外层 [AppMenu] 统一接管按压拖动选中，条目只画内容；不再给
 * 单行加液态玻璃或形变。脱离 AppMenu 单独使用时仍保留普通点击。
 */
@Composable
fun AppMenuItem(
    label: String,
    icon: ImageVector? = null,
    destructive: Boolean = false,
    /** 单选菜单里的选中态：右侧显示品牌色勾。 */
    selected: Boolean = false,
    enabled: Boolean = true,
    /**
     * 单选菜单组（外观下拉等）：每项都按 [Role.RadioButton] + `selected`
     * 暴露给 TalkBack，读出“已选中 / 未选中、单选按钮”。普通动作菜单保持
     * 默认 [Role.Button]，也不会被读成“未选中”。
     */
    singleChoice: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val liquidMenu = LocalLiquidMenuState.current
    val contentColor = when {
        !enabled -> colors.placeholder
        destructive -> colors.danger
        else -> MaterialTheme.colorScheme.onSurface
    }
    val itemRole = if (singleChoice) Role.RadioButton else Role.Button
    // Only announce `selected` for real single-choice items: `selected = true`,
    // or any item in a group that declared singleChoice. Ordinary
    // action menus must not start saying "not selected".
    val itemSelected: Boolean? = if (selected || singleChoice) selected else null
    // Not named `selected`/`role`: inside `semantics {}` those names belong to
    // the SemanticsPropertyReceiver, so a local with the same name would shadow
    // the property and make the assignment fail.
    val selectedState: Boolean? = itemSelected
    val itemInteraction = Modifier.liquidMenuItemInteraction(liquidMenu, enabled, onClick, itemRole, itemSelected)

    val itemInset = if (liquidMenu != null) LiquidGrid.menuInset else SimpleGrid.menuInset
    val itemShape = RoundedCornerShape(CornerGeometry.insetRadius(AppTheme.tokens.shapes.menu, itemInset))
    Box(modifier = Modifier.padding(horizontal = itemInset, vertical = if (liquidMenu != null) 0.dp else SimpleGrid.menuItemGap)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(MenuItemHeight)
                .then(if (liquidMenu != null) Modifier.testTag("liquid-menu-item") else Modifier)
                .clip(itemShape)
                .then(itemInteraction)
                .then(if (liquidMenu == null) Modifier.simpleRowClick(contentColor, onClick, enabled) else Modifier)
                .then(
                    if (liquidMenu == null && (selectedState != null || singleChoice)) {
                        Modifier.semantics {
                            if (selectedState != null) this.selected = selectedState
                            if (singleChoice) this.role = Role.RadioButton
                        }
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = if (liquidMenu != null) LiquidGrid.menuItemInset else SimpleGrid.menuItemInset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (liquidMenu != null) LiquidGrid.menuItemGap else SimpleGrid.iconGap),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // fill = true：文字吃掉剩余空间，勾才会被顶到最右边
                modifier = Modifier.weight(1f),
            )
            AppMenuCheck(selected = selected, enabled = enabled)
        }
    }
}

/**
 * 菜单分组分隔线。
 *
 * 用法固定：**接在危险操作之前**。这样「有没有版本」「有几个版本」
 * 这类数据差异不会改变菜单的结构。
 */
@Composable
fun AppMenuDivider() {
    val colors = LocalChatColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .height(1.dp)
            .background(colors.divider),
    )
}

/** 菜单里的选中勾（用于外观 / 模型等单选菜单）。 */
@Composable
fun AppMenuCheck(selected: Boolean, enabled: Boolean = true) {
    Box(modifier = Modifier.size(19.dp), contentAlignment = Alignment.Center) {
        Icon(
            imageVector = AppIcons.Check,
            contentDescription = null,
            tint = when {
                !enabled -> LocalChatColors.current.placeholder
                selected -> MaterialTheme.colorScheme.primary
                else -> Color.Transparent
            },
            modifier = Modifier.size(17.dp),
        )
    }
}
