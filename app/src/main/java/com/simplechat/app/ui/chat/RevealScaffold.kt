package com.simplechat.app.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * B4 回迁：Simple_UI `RevealScaffold.kt` 的 **Simple 路径**（不搬 Liquid 光学）。
 *
 * 保留的历史资产（不要简化掉）：
 * - 前景页平移 + 圆角裁剪 + 静止时的 12dp 投影 / 拖动中的 1dp 轮廓线；
 * - 16dp 边缘让位（不抢 Android 系统返回手势）、每帧 consume、800dp fling 阈值、
 *   `.25` 开合阈值、拖到一半松手取消时回到原状态；
 * - 两层 underlay 预热：首帧后再等两帧挂载，避免首次打开时 100–200ms 的组合卡顿；
 * - 前景被覆盖时 `clearAndSetSemantics {}` 清空整棵 a11y 子树，关闭层带 closeLabel；
 * - underlay 隐藏时 `hideFromAccessibility()` 并移出指针视口（只做变换、不重测）。
 *
 * 已删除 Liquid-only：OpticalFrame / LocalOpticalFrame、Offscreen 纹理缓存键、
 * LiquidShape 圆角。Simple 路径的圆角恒为 18dp，合成策略保持默认 Auto。
 */

/** Reveal an underlay at logical start or end; a captured gesture owns one side until release. */
enum class RevealSide { START, END }

@Stable
class RevealState internal constructor(private val scope: CoroutineScope) {
    var side by mutableStateOf<RevealSide?>(null)
        private set
    var fraction by mutableFloatStateOf(0f)
        private set
    var target by mutableStateOf<RevealSide?>(null)
        private set
    private var motion: Job? = null
    val active get() = side != null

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
    }

    internal fun drag(side: RevealSide, value: Float) {
        motion?.cancel()
        this.side = side
        fraction = value.coerceIn(0f, 1f)
    }

    internal fun settle(side: RevealSide, open: Boolean) {
        motion?.cancel()
        this.side = side
        target = if (open) side else null
        motion = scope.launch {
            val end = if (open) 1f else 0f
            Animatable(fraction).animateTo(end, spring(dampingRatio = 1f, stiffness = 400f)) {
                fraction = value.coerceIn(0f, 1f)
            }
            fraction = end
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
    endFraction: Float = .36f,
    canStart: Boolean = true,
    canEnd: Boolean = true,
    canDrag: () -> Boolean = { true },
    yieldAt: (Offset) -> Boolean = { false },
    onDragCaptured: () -> Unit = {},
    start: (@Composable () -> Unit)? = null,
    end: (@Composable () -> Unit)? = null,
    /**
     * Colour revealed behind the foreground's rounded corners and any underlay
     * gap. Sidebars pass their own subtle surface tone: the page stays clipped
     * to the reveal shape even when fully expanded, so this colour is what keeps
     * the corner outline visible instead of vanishing into the page colour.
     */
    backdropColor: Color = pageColor,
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
    val corner = 18.dp
    val revealShape = remember { RoundedCornerShape(corner) }
    // The foreground sheet is the only element that owns the corner: a soft
    // drop shadow plus a hairline rim follows its rounded contour over the
    // square sidebar, so the corner stays readable on both light and dark
    // surfaces instead of dissolving into a low-contrast background.
    val sheetRim = if (pageColor.luminance() > .5f) Color.Black.copy(alpha = .10f)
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
    fun endPart(): Float = endFractionNow.value.let { if (it.isFinite()) it.coerceIn(0f, 1f) else .36f }
    val enabled by rememberUpdatedState(canDrag)
    val blocked by rememberUpdatedState(yieldAt)
    val captured by rememberUpdatedState(onDragCaptured)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().background(backdropColor)
        .onGloballyPositioned { coordinates = it }
        .pointerInput(state, sign) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (!enabled() || blocked(coordinates?.localToRoot(down.position) ?: down.position)) return@awaitEachGesture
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
                            if (abs(x) <= slop || abs(x) <= abs(y) * 1.15f) continue
                            val choice = initialSide ?: if (x > 0f) RevealSide.START else RevealSide.END
                            if (choice == RevealSide.START && !startAllowed || choice == RevealSide.END && !endAllowed) break
                            width = size.width * if (choice == RevealSide.START) startPartNow else endPart()
                            if (width < 1f) break
                            direction = if (choice == RevealSide.START) 1f else -1f
                            picked = choice
                            captured()
                            state.drag(choice, state.fraction + (x - if (x > 0f) slop else -slop) * direction / width)
                        } else {
                            state.drag(picked, state.fraction + delta.x * sign * direction / width)
                        }
                        change.consume()
                    }
                } finally {
                    picked?.let {
                        val speed = if (released) velocity.calculateVelocity().x * sign * direction else 0f
                        val fling = 800.dp.toPx()
                        val open = if (!released) initialOpen else if (abs(speed) >= fling) speed > 0f
                            else state.fraction >= .25f
                        state.settle(it, open)
                    }
                }
            }
        },
    ) {
        val endWidth = maxWidth * endPart()
        if (start != null && canStart && (prepared || state.side == RevealSide.START)) {
            RevealUnderlay(state, RevealSide.START, sign,
                Modifier.align(Alignment.CenterStart).fillMaxHeight().layout { measurable, constraints ->
                    val width = (constraints.maxWidth * startPart()).roundToInt().coerceIn(0, constraints.maxWidth)
                    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                    layout(width, placeable.height) { placeable.placeRelative(0, 0) }
                }, start)
        }
        if (end != null && canEnd && (prepared || state.side == RevealSide.END)) {
            RevealUnderlay(state, RevealSide.END, -sign,
                Modifier.align(Alignment.CenterEnd).width(endWidth).fillMaxHeight(), end)
        }
        Box(Modifier.fillMaxSize().graphicsLayer {
            val side = state.side
            val fraction = state.fraction
            translationX = when (side) {
                RevealSide.START -> size.width.toFloat() * startPart() * fraction * sign
                RevealSide.END -> -endWidth.toPx() * fraction * sign
                null -> 0f
            }
            if (side != null && fraction > 0f) {
                // Retain the foreground outline during the drag rather than tessellating it every frame.
                shape = revealShape
                clip = true
                // A/B on API29: full-screen shadow during the whole spring added
                // ~4-8ms to TOTAL p50/p90. Keep the cheap hairline rim while
                // moving and only lift the settled sheet, so the rounded corner
                // stays readable in both motion and rest without paying for a
                // full-screen shadow on every reveal frame.
                shadowElevation = if (fraction > .995f) 12.dp.toPx() else 0f
                ambientShadowColor = sheetAmbient
                spotShadowColor = sheetSpot
            } else {
                clip = false
                shadowElevation = 0f
            }
        }.background(pageColor).drawWithContent {
            drawContent()
            val side = state.side
            if (side != null && state.fraction > 0f) {
                // Drawn inside the clipped sheet so only the inner hairline shows.
                drawRoundRect(
                    color = sheetRim,
                    topLeft = Offset.Zero,
                    size = Size(size.width, size.height),
                    cornerRadius = CornerRadius(corner.toPx()),
                    style = Stroke(1.dp.toPx()),
                )
            }
        }) {
            // Keep the `active` read out of RevealScaffold's own composition scope.
            // On drag start only these two small children recompose, not the
            // scaffold (and its gesture/measure lambdas).
            RevealForegroundPage(state, content)
            RevealDismissLayer(state, closeLabel)
        }
    }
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
private fun RevealDismissLayer(state: RevealState, closeLabel: String) {
    if (!state.active) return
    Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClickLabel = closeLabel, onClick = state::close)
        .semantics { contentDescription = closeLabel })
}

// The foreground travels one drawer width. The underlay starts a little
// farther behind it and travels only a fraction of that distance. Shade stays
// above the underlay's rendered content.
private const val RevealParallax = .22f
private const val RevealShade = .30f

@Composable
private fun RevealUnderlay(
    state: RevealState, side: RevealSide, sideSign: Float, modifier: Modifier, content: @Composable () -> Unit,
) {
    val visible = state.side == side
    Box(modifier.then(if (visible) Modifier else Modifier.semantics { hideFromAccessibility() })) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val showing = state.side == side
            // An invisible prepared branch must be outside the pointer viewport as
            // well as the accessibility tree. Transform only, never remeasure it.
            translationX = -sideSign * if (showing) size.width * RevealParallax * (1f - state.fraction) else size.width * 2f
            alpha = if (showing) 1f else 0f
        }.drawWithContent {
            drawContent()
            val shade = if (state.side == side) RevealShade * (1f - state.fraction) else 0f
            if (shade > 0f) drawRect(Color.Black.copy(alpha = shade))
        }) {
            content()
        }
    }
}
