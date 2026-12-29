package com.simplechat.app.ui.common

import kotlin.math.abs
import kotlin.math.floor

/*
 * 共享控件的纯物理/布局规则（P3-1c 从 chat-ui::controls 回迁，语义逐条对齐）。
 *
 * 这里只放可在 JVM 单测的纯函数：滑块取值、开关拖动位置、菜单弹窗布局。
 * Compose 侧仍负责手势、动效、绘制、触感与读屏语义。
 */

/**
 * 滑块位置 → 档位值（对应 Rust `SliderConfig::stepped(...).value_at`）。
 *
 * - 轨道位置先夹到 `[trackStart, trackEnd]` 并归一成 0..1；无效轨道/非有限位置按 0 处理。
 * - 值域先夹到 `[min, max]`；值域非法（非有限、max < min）时回退为 0..1。
 * - `step` 非有限或 <= 0 时视为连续滑块，只夹取不量化。
 * - 步进是**局部磁吸**而不是整轨量化：先找最近刻度（半值远离 0 取整），若与刻度距离
 *   不超过 `min(step, max-min) * 0.22` 则吸附到刻度；否则保留原值。
 * - 两个端点都算刻度，包括最后一段不足 `step` 的短区间。
 */
internal fun sliderValue(
    min: Float,
    max: Float,
    step: Float,
    position: Float,
    trackStart: Float,
    trackEnd: Float,
): Float {
    val lo: Float
    val hi: Float
    if (min.isFinite() && (max - min).isFinite() && max >= min) {
        lo = min
        hi = max
    } else {
        lo = 0f
        hi = 1f
    }
    val fraction = if (!(trackEnd - trackStart).isFinite() || trackEnd <= trackStart || !position.isFinite()) {
        0f
    } else {
        ((position - trackStart) / (trackEnd - trackStart)).coerceIn(0f, 1f)
    }
    val raw = lo + (hi - lo) * fraction.coerceIn(0f, 1f)
    val value = if (raw.isFinite()) raw.coerceIn(lo, hi) else lo
    if (!step.isFinite() || step <= 0f) return value

    // Rust f32::round rounds halves away from zero; roundToInt/round use ties-to-even.
    val scaled = (value - lo) / step
    val whole = floor(scaled)
    val tick = if (scaled - whole >= 0.5f) whole + 1f else whole
    val regular = (lo + tick * step).coerceIn(lo, hi)
    val snapped = if (hi - value < abs(regular - value)) hi else regular
    val threshold = minOf(step, hi - lo) * 0.22f
    return if (abs(snapped - value) <= threshold) snapped else value
}

/**
 * 开关拖动位置（对应 Rust `switchPosition` / `SwitchState` 单帧重建）。
 *
 * 每次都用拖动起点的拇指位置重建抓握偏移，不在上一帧位置上累加：
 * `origin` 先夹到 0..1，再叠加位移并夹回 0..1。因此越过端点后反向拖动仍保留
 * 原始抓握，不会瞬间跳回；`>= 0.5` 的开关阈值判断由调用方（SimpleSwitch）保留。
 */
internal fun switchPosition(origin: Float, distance: Float): Float {
    val start = origin.coerceIn(0f, 1f)
    return (start + distance).coerceIn(0f, 1f)
}

private const val POPUP_SIDE_BELOW = 0
private const val POPUP_SIDE_ABOVE = 1
private const val POPUP_SIDE_RIGHT = 2
private const val POPUP_SIDE_LEFT = 3

private const val POPUP_ALIGN_START = 0
private const val POPUP_ALIGN_CENTER = 1
private const val POPUP_ALIGN_END = 2

/**
 * 菜单/弹窗布局（对应 Rust `PopupConfig::layout`）。
 *
 * 输入：锚点 `(anchorX, anchorY, anchorWidth, anchorHeight)`、视口 `(0, 0, viewportWidth, viewportHeight)`
 * （与旧 JNI 一致，视口原点恒为 0）、弹窗尺寸、`side`（0 下 / 1 上 / 2 右 / 3 左）、
 * `align`（0 start / 1 center / 2 end）、`offset`（与锚点的间隙）与 `margin`（视口安全边距）。
 *
 * 返回 6 元数组 `[x, y, pivotX, pivotY, flipped, side]`，`pivot` 是弹窗内归一化缩放支点，
 * `flipped` 为 1 表示相对期望方向发生翻转，`side` 是最终方向码（同输入编码）；
 * 几何无效（非有限值、负锚点尺寸、非正视口/弹窗、安全区为空）返回 null。
 *
 * 语义：先按 `margin` 求安全区并夹取弹窗尺寸；仅当期望方向放不下
 * （`room < extent + offset`）且反方向空间更大时才翻转；十字轴溢出只做滑动夹取，
 * 不触发翻转；最后把卡片夹在安全区内并把支点夹到 0..1。
 */
internal fun popupLayout(
    anchorX: Float,
    anchorY: Float,
    anchorWidth: Float,
    anchorHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    popupWidth: Float,
    popupHeight: Float,
    side: Int,
    align: Int,
    offset: Float,
    margin: Float,
): FloatArray? {
    val viewportX = 0f
    val viewportY = 0f
    val anchorRight = anchorX + anchorWidth
    val anchorBottom = anchorY + anchorHeight
    val viewportRight = viewportX + viewportWidth
    val viewportBottom = viewportY + viewportHeight
    if (
        !anchorX.isFinite() || !anchorY.isFinite() ||
        !anchorWidth.isFinite() || !anchorHeight.isFinite() ||
        !viewportX.isFinite() || !viewportY.isFinite() ||
        !viewportWidth.isFinite() || !viewportHeight.isFinite() ||
        !popupWidth.isFinite() || !popupHeight.isFinite() ||
        !anchorRight.isFinite() || !anchorBottom.isFinite() ||
        !viewportRight.isFinite() || !viewportBottom.isFinite() ||
        !offset.isFinite() || !margin.isFinite() ||
        anchorWidth < 0f || anchorHeight < 0f ||
        viewportWidth <= 0f || viewportHeight <= 0f ||
        popupWidth <= 0f || popupHeight <= 0f
    ) {
        return null
    }

    val safeMargin = if (margin > 0f) margin else 0f
    val safeX = viewportX + safeMargin
    val safeY = viewportY + safeMargin
    val safeWidth = (viewportWidth - safeMargin * 2f).coerceAtLeast(0f)
    val safeHeight = (viewportHeight - safeMargin * 2f).coerceAtLeast(0f)
    if (safeWidth <= 0f || safeHeight <= 0f) return null
    val safeRight = safeX + safeWidth
    val safeBottom = safeY + safeHeight

    val width = minOf(popupWidth, safeWidth)
    val height = minOf(popupHeight, safeHeight)
    val preferred = when (side) {
        1 -> POPUP_SIDE_ABOVE
        2 -> POPUP_SIDE_RIGHT
        3 -> POPUP_SIDE_LEFT
        else -> POPUP_SIDE_BELOW
    }
    val alignCode = when (align) {
        1 -> POPUP_ALIGN_CENTER
        2 -> POPUP_ALIGN_END
        else -> POPUP_ALIGN_START
    }
    val opposite = when (preferred) {
        POPUP_SIDE_BELOW -> POPUP_SIDE_ABOVE
        POPUP_SIDE_ABOVE -> POPUP_SIDE_BELOW
        POPUP_SIDE_RIGHT -> POPUP_SIDE_LEFT
        else -> POPUP_SIDE_RIGHT
    }
    val extent = if (preferred == POPUP_SIDE_BELOW || preferred == POPUP_SIDE_ABOVE) height else width
    val room = availablePopupSpace(
        preferred, anchorX, anchorY, anchorRight, anchorBottom,
        safeX, safeY, safeRight, safeBottom,
    )
    val oppositeRoom = availablePopupSpace(
        opposite, anchorX, anchorY, anchorRight, anchorBottom,
        safeX, safeY, safeRight, safeBottom,
    )
    val placement = if (room < extent + offset && oppositeRoom > room) opposite else preferred

    val rawX: Float
    val rawY: Float
    when (placement) {
        POPUP_SIDE_BELOW -> {
            rawX = alignedPopupX(anchorX, anchorWidth, anchorRight, width, alignCode)
            rawY = anchorBottom + offset
        }
        POPUP_SIDE_ABOVE -> {
            rawX = alignedPopupX(anchorX, anchorWidth, anchorRight, width, alignCode)
            rawY = anchorY - offset - height
        }
        POPUP_SIDE_RIGHT -> {
            rawX = anchorRight + offset
            rawY = alignedPopupY(anchorY, anchorHeight, anchorBottom, height, alignCode)
        }
        else -> {
            rawX = anchorX - offset - width
            rawY = alignedPopupY(anchorY, anchorHeight, anchorBottom, height, alignCode)
        }
    }
    val minX = safeX
    val maxX = maxOf(safeRight - width, safeX)
    val rectX = rawX.coerceIn(minX, maxX)
    val minY = safeY
    val maxY = maxOf(safeBottom - height, safeY)
    val rectY = rawY.coerceIn(minY, maxY)

    val anchorPivotX = when (alignCode) {
        POPUP_ALIGN_CENTER -> anchorX + anchorWidth * 0.5f
        POPUP_ALIGN_END -> anchorRight
        else -> anchorX
    }
    val anchorPivotY = when (alignCode) {
        POPUP_ALIGN_CENTER -> anchorY + anchorHeight * 0.5f
        POPUP_ALIGN_END -> anchorBottom
        else -> anchorY
    }
    val pivotRawX: Float
    val pivotRawY: Float
    when (placement) {
        POPUP_SIDE_BELOW -> {
            pivotRawX = anchorPivotX
            pivotRawY = rectY
        }
        POPUP_SIDE_ABOVE -> {
            pivotRawX = anchorPivotX
            pivotRawY = rectY + height
        }
        POPUP_SIDE_RIGHT -> {
            pivotRawX = rectX
            pivotRawY = anchorPivotY
        }
        else -> {
            pivotRawX = rectX + width
            pivotRawY = anchorPivotY
        }
    }
    val pivotX = ((pivotRawX - rectX) / width).coerceIn(0f, 1f)
    val pivotY = ((pivotRawY - rectY) / height).coerceIn(0f, 1f)
    val flipped = placement != preferred
    return floatArrayOf(
        rectX,
        rectY,
        pivotX,
        pivotY,
        if (flipped) 1f else 0f,
        placement.toFloat(),
    )
}

private fun alignedPopupX(
    anchorX: Float,
    anchorWidth: Float,
    anchorRight: Float,
    width: Float,
    align: Int,
): Float = when (align) {
    POPUP_ALIGN_CENTER -> anchorX + anchorWidth * 0.5f - width * 0.5f
    POPUP_ALIGN_END -> anchorRight - width
    else -> anchorX
}

private fun alignedPopupY(
    anchorY: Float,
    anchorHeight: Float,
    anchorBottom: Float,
    height: Float,
    align: Int,
): Float = when (align) {
    POPUP_ALIGN_CENTER -> anchorY + anchorHeight * 0.5f - height * 0.5f
    POPUP_ALIGN_END -> anchorBottom - height
    else -> anchorY
}

private fun availablePopupSpace(
    side: Int,
    anchorX: Float,
    anchorY: Float,
    anchorRight: Float,
    anchorBottom: Float,
    safeX: Float,
    safeY: Float,
    safeRight: Float,
    safeBottom: Float,
): Float = when (side) {
    POPUP_SIDE_BELOW -> (safeBottom - anchorBottom).coerceAtLeast(0f)
    POPUP_SIDE_ABOVE -> (anchorY - safeY).coerceAtLeast(0f)
    POPUP_SIDE_RIGHT -> (safeRight - anchorRight).coerceAtLeast(0f)
    POPUP_SIDE_LEFT -> (anchorX - safeX).coerceAtLeast(0f)
    else -> 0f
}
