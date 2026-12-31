package com.simplechat.app.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/*
 * B1 回迁的“外围小轮子”：B2–B4 只需把 import 从旧库换成
 * com.simplechat.app.ui.common 即可。
 * - SimpleCheckbox：B2 壁纸透明度勾选 / B4 分享勾选；
 * - fadeTopContent：B3 历史/搜索顶部渐隐；
 * - dismissKeyboardOnTouch / rememberPressPosition / rememberPressWindowPosition：
 *   B3/B4 的键盘收起与长按落点；
 * - blockPointerFallthrough：遮罩 + 卡片为兄弟节点时防止点空白穿透。
 */

/**
 * 共享复选框（B1 回迁 Simple_UI `SimpleCheckbox.kt` 的 Simple 路径）。
 *
 * 20dp 圆角方框 + 手绘勾，外面 40dp 触达区。[onCheckedChange] 为 null 时只画
 * 视觉，由外层行自己持有 `Role.Checkbox` 的 toggleable 语义（分享行即如此）。
 * 波纹沿用 Simple 路径的 `styledIndication(palette.onSurface)`（平台波纹）。
 */
@Composable
fun SimpleCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    palette: SimpleControlPalette,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    boxColor: Color = palette.primary,
    checkColor: Color = Color.White,
    size: Dp = 40.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val fill = if (enabled) boxColor else palette.divider
    val border = when {
        !enabled -> palette.divider
        checked -> boxColor
        else -> palette.outline
    }
    val mark = if (enabled) checkColor else palette.placeholder
    Box(
        modifier = modifier
            .size(size)
            .then(
                if (onCheckedChange != null) {
                    Modifier.toggleable(
                        value = checked,
                        enabled = enabled,
                        role = Role.Checkbox,
                        interactionSource = interaction,
                        indication = styledIndication(palette.onSurface),
                        onValueChange = onCheckedChange,
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(20.dp)) {
            val corner = CornerRadius(3.dp.toPx())
            if (checked) {
                drawRoundRect(color = fill, cornerRadius = corner)
                val w = this.size.width
                val h = this.size.height
                val tick = Path().apply {
                    moveTo(w * 0.22f, h * 0.52f)
                    lineTo(w * 0.42f, h * 0.72f)
                    lineTo(w * 0.80f, h * 0.30f)
                }
                drawPath(
                    path = tick,
                    color = mark,
                    style = Stroke(
                        width = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            } else {
                drawRoundRect(
                    color = border,
                    cornerRadius = corner,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }
    }
}

/**
 * Fade only pixels already inside this clipped list viewport. No background
 * paint, blur, or extra hit region. The coverage is zero at the scroll origin.
 * (Ported from Simple_UI OpacityEdge.kt.)
 */
fun Modifier.fadeTopContent(height: Dp, coverage: () -> Float): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        val extent = height.toPx().coerceIn(0f, size.height)
        val mask = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), endY = extent.coerceAtLeast(1f))
        onDrawWithContent {
            drawContent()
            val amount = coverage().coerceIn(0f, 1f)
            if (extent > 0f && amount > .001f) {
                drawRect(mask, size = Size(size.width, extent), alpha = amount, blendMode = BlendMode.DstOut)
            }
        }
    }

/**
 * Dismiss keyboard and focus when this region is touched **without consuming
 * events**. Attach to non-input areas (message viewport, top bar); never to
 * the composer itself, where touching the text field would hide the keyboard.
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
 * Record the most recent press position **relative to the current node**
 * (px), without consuming events. `combinedClickable.onLongClick` does not
 * provide coordinates, so long-press menus listen here first: the anchor
 * coordinate system used to pop the menu at the finger.
 *
 * @return `first` reads the current point, `second` must be attached to the target node
 */
@Composable
fun rememberPressPosition(): Pair<() -> IntOffset, Modifier> {
    /*
     * Deliberately NOT snapshot state: writing it on pointer-down would
     * recompose the whole message row before the long-press menu even opens.
     * The row already recomposes when its menuOpen flips (derived row-menu
     * state), and reads this holder then to anchor the popup at the finger.
     */
    val position = remember { PressPositionHolder() }

    val listener = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                if (change.pressed && !change.previousPressed) {
                    position.offset = IntOffset(
                        x = change.position.x.roundToInt(),
                        y = change.position.y.roundToInt(),
                    )
                }
            }
        }
    }

    return ({ position.offset }) to listener
}

private class PressPositionHolder {
    var offset: IntOffset = IntOffset.Zero
}

/**
 * Record the most recent press position in **window coordinates** (px),
 * without consuming events. Complements [rememberPressPosition]: that one is
 * relative to the current node (menu anchor coordinate system), while this
 * one is the absolute point where injected touches / synthesized long presses
 * (text selection) must land in window coordinates.
 *
 * @return `first` reads the current point (null before any press), `second`
 * must be attached to the target node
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
 * Keeps pointer hits on the card (and its interactive descendants) without
 * consuming events or adding click semantics. Needed when a scrim and a card
 * are siblings (centred / bottom overlays) so tapping blank card space cannot
 * fall through to the scrim.
 */
fun Modifier.blockPointerFallthrough(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent()
    }
}
