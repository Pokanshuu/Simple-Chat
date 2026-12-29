package com.simplechat.app.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 本地控件实现（B1 回迁 Simple_UI 的 Simple 路径）。
 *
 * 这里只保留 Simple 视觉与交互：实色/描边、圆形拇指、磁吸拖动、触感、
 * 语义与 Rust 回调；Liquid 的 glassPress/controlThumb/trackScene/光学插值均不移植。
 * App 层同名包装在 Controls.kt，公开 API 与旧版一致。
 */

// ══════════════════════════════════════════════════════════
//  滑块（SimpleSlider 的 Simple 路径）
// ══════════════════════════════════════════════════════════

/**
 * 自定义滑块：圆点拇指（按下 9→13dp）、点轨道直达、轨道 3→5dp、刻度线、
 * 对齐刻度文案、档位/磁吸停靠触感、`TextHandleMove` 反馈与 `setProgress` 读屏语义。
 *
 * @param intervals 档位间隔数；0 表示连续无刻度
 * @param tickLabels 画在轨道下方的刻度文案，中心与刻度严格对齐
 * @param detent 连续滑块上的可选磁吸点
 * @param detents 多个磁吸点（与 [valueRange] 同单位）
 * @param tickPositions 自定义刻度文案位置
 * @param thumbFill 静止拇指填充色（宿主卡片色）
 * @param stepValue Rust 档位解析：`(x, edge, usable, fraction, range, intervals) -> Float?`，
 *   返回 null 时回落到内置最近档位映射
 */
@Composable
fun SimpleSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    palette: SimpleControlPalette,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    intervals: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    tickLabels: List<String>? = null,
    selectedTick: Int = -1,
    detent: Float? = null,
    detents: List<Float> = emptyList(),
    tickPositions: List<Float>? = null,
    thumbFill: Color = Color.Unspecified,
    labelStyle: TextStyle = TextStyle.Default,
    stepValue: ((
        x: Float,
        edge: Float,
        usable: Float,
        fraction: Float,
        range: ClosedFloatingPointRange<Float>,
        intervals: Int,
    ) -> Float?)? = null,
) {
    val density = LocalDensity.current

    var pressed by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf(0f) }
    // pointerInput block 只在 key 变化时重建；捕获的 lambda 走 updated state。
    val changeCallback by rememberUpdatedState(onValueChange)
    val finishedCallback by rememberUpdatedState(onValueChangeFinished)
    val stepResolver by rememberUpdatedState(stepValue)

    val thumbIdle = with(density) { 9.dp.toPx() }
    val thumbActive = with(density) { 13.dp.toPx() }
    val trackThin = with(density) { 3.dp.toPx() }
    val trackThick = with(density) { 5.dp.toPx() }
    val tickHeight = with(density) { 7.dp.toPx() }
    val edge = with(density) { 16.dp.toPx() }

    val activeColor = palette.primary
    val idleColor = palette.outline
    val resolvedThumbFill = if (thumbFill == Color.Unspecified) palette.onSurface else thumbFill
    val tickColor = palette.placeholder

    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    fun steppedValue(f: Float): Float = valueRange.start +
        (f * intervals).roundToInt().toFloat() / intervals * span

    val detentValues = (detents + listOfNotNull(detent)).filter { it in valueRange }.distinct().sorted()
    val detentFractions = detentValues.map { (it - valueRange.start) / span }
    val haptics = LocalHapticFeedback.current

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        value.coerceIn(valueRange),
                        valueRange,
                        (intervals - 1).coerceAtLeast(0),
                    )
                    if (!enabled) {
                        disabled()
                    } else {
                        setProgress { requested ->
                            val next = requested.coerceIn(valueRange)
                            onValueChange(if (intervals > 0) steppedValue((next - valueRange.start) / span) else next)
                            onValueChangeFinished?.invoke()
                            true
                        }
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
                                val step = grid.roundToInt()
                                if (lastStep != null && lastStep != step) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastStep = step
                                val resolved = stepResolver?.invoke(x, edge, usable, f, valueRange, intervals)
                                changeCallback(resolved ?: steppedValue(f))
                                return
                            }
                            val snapRadius = if (snappedTo != null) 11.dp.toPx() else 7.dp.toPx()
                            val nearest = detentFractions.minByOrNull { abs(f - it) }
                            val nextSnapped = nearest != null && f > 0f && f < 1f &&
                                abs(f - nearest) * usable <= snapRadius
                            if (nextSnapped && snappedTo == null) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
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
                            finishedCallback?.invoke()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(44.dp)) {
                val cy = size.height / 2f
                val startX = edge
                val endX = size.width - edge
                val radius = if (pressed) thumbActive else thumbIdle
                val thumbX = startX + (endX - startX) * fraction
                val lineWidth = if (pressed) trackThick else trackThin

                // 刻度先画，轨道压住中段，两端露出来当"齿"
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

                detentFractions.forEach { detentFraction ->
                    val x = startX + (endX - startX) * detentFraction
                    drawCircle(tickColor, radius = 2.dp.toPx(), center = Offset(x, cy + 7.dp.toPx()))
                }
                drawCircle(color = resolvedThumbFill, radius = radius, center = Offset(thumbX, cy))
                drawCircle(
                    color = if (enabled) activeColor else idleColor,
                    radius = radius,
                    center = Offset(thumbX, cy),
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }
        }

        if (tickLabels != null) {
            Spacer(Modifier.height(6.dp))
            SimpleSliderTickLabels(
                labels = tickLabels,
                positions = tickPositions,
                selectedIndex = selectedTick,
                edgePx = edge,
                selectedColor = activeColor,
                normalColor = tickColor,
                labelStyle = labelStyle,
            )
        }
    }
}

/**
 * Tick labels centred on each tick's actual x coordinate (not split evenly by
 * `Row + weight`, which would put labels half a slot off the ticks).
 */
@Composable
private fun SimpleSliderTickLabels(
    labels: List<String>,
    positions: List<Float>? = null,
    selectedIndex: Int,
    edgePx: Float,
    selectedColor: Color,
    normalColor: Color,
    labelStyle: TextStyle,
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
        labels.forEachIndexed { index, label ->
            val labelWidth = labelWidths[index] ?: 0
            val position = positions?.getOrNull(index)?.coerceIn(0f, 1f) ?: index.toFloat() / lastIndex
            val tickX = edgePx + (totalWidth - edgePx * 2f) * position

            BasicText(
                text = label,
                style = labelStyle.copy(color = if (index == selectedIndex) selectedColor else normalColor),
                maxLines = 1,
                modifier = Modifier
                    // Centre the label on the tick.
                    .offset { IntOffset((tickX - labelWidth / 2f).roundToInt(), 0) }
                    .onSizeChanged { labelWidths[index] = it.width },
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
//  开关（SimpleSwitch 的 Simple 路径）
// ══════════════════════════════════════════════════════════

/** Thumb slide duration: long enough to read as sliding, short enough not to wait after a tap. */
private const val SimpleSwitchThumbDurationMs = 160

/**
 * 紧凑胶囊开关：38×22dp 轨道、16dp 圆点、3dp 内边距、可拖拽拇指（中点磁吸），
 * `Role.Switch` + `toggleable` 读屏语义、中点切换 `TextHandleMove` 触感。
 *
 * [dragPosition] 供 Rust 宿主把 `(origin, distance)` 映射成 0..1 的拇指位置；
 * 不传则线性跟随。
 */
@Composable
fun SimpleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    palette: SimpleControlPalette,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    dragPosition: ((origin: Float, distance: Float) -> Float)? = null,
) {
    val density = LocalDensity.current
    val trackWidth = 38.dp
    val trackHeight = 22.dp
    val thumbSize = 16.dp
    val padding = 3.dp
    val travel = trackWidth - thumbSize - padding * 2
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val change by rememberUpdatedState(onCheckedChange)
    val position = rememberUpdatedState(dragPosition)
    var drag by remember { mutableStateOf<Float?>(null) }
    val fraction by animateFloatAsState(
        targetValue = drag ?: if (checked) 1f else 0f,
        animationSpec = if (drag != null) {
            snap()
        } else {
            tween(SimpleSwitchThumbDurationMs, easing = UiMotion.standardEasing)
        },
        label = "switchThumb",
    )
    val thumbOffset = padding + travel * fraction
    val trackColor = if (!enabled) {
        palette.divider
    } else {
        lerp(palette.outline, palette.primary, fraction)
    }
    val pill = PillShape

    Box(
        modifier = modifier
            .size(trackWidth, trackHeight)
            .clip(pill)
            .background(trackColor)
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
                            val next = position.value?.invoke(origin, distance)
                                ?: (origin + distance).coerceIn(0f, 1f)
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
                indication = styledIndication(palette.onSurface),
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.offset { IntOffset(with(density) { thumbOffset.roundToPx() }, 0) }
                .size(thumbSize)
                .clip(CircleShape)
                .background(if (enabled) Color.White else palette.placeholder),
        )
    }
}

// ══════════════════════════════════════════════════════════
//  进度环（SimpleProgressRing 的 Simple 路径）
// ══════════════════════════════════════════════════════════

/**
 * 环形进度：可选中性轨道 + 从 12 点方向顺时针的弧，clamp 到 [0, 1]。
 * 颜色由宿主传入（App 包装负责从 tokens 解析默认轨道色）。
 */
@Composable
fun SimpleProgressRing(
    progress: Float,
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    strokeWidth: Dp = 2.dp,
) {
    val sweep = progress.coerceIn(0f, 1f) * 360f
    Canvas(modifier = modifier.size(size)) {
        val stroke = strokeWidth.toPx()
        val inset = stroke / 2f
        // Use DrawScope.size explicitly to avoid shadowing by the `size: Dp` parameter.
        val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
        drawArc(
            color = trackColor,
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
                // Clockwise from 12 o'clock.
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
