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
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.theme.floatingGlassBackground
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
 * LiquidShape 圆角。Simple 路径的圆角为 [RevealCornerRadius]（28dp，与简洁输入框
 * 一致），合成策略保持默认 Auto。
 *
 * 圆角缺口：前景被 [RevealCornerRadius] 裁掉后，缺口落在侧栏正常宽度之外；若那里
 * 只有 scaffold 的 backdropColor，就会露出与侧栏不连续的底色/纯色（问题 7）。因此
 * START underlay 的容器向屏幕中间多量出一个 [RevealUnderlayOverhang]，`start` 槽位
 * 自己把背景（壁纸/玻璃/底栏渐变）画满这 28dp、内容仍按抽屉原宽度布局；END 槽位的
 * 底部板由 [RevealEndCornerBackdrop] 复刻。见 [revealCornerOverhangPx] 的几何证明。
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
 * 视差行程仍按抽屉自身宽度算：容器多出的补片不参与平移，否则拖动中侧栏内容会比
 * 修复前多退 [RevealParallax]·补片 的距离（约 4–6dp），改变既有手势观感。
 */
internal fun revealUnderlayParallaxBasePx(containerWidthPx: Float, overhangPx: Float): Float =
    (containerWidthPx - overhangPx).coerceAtLeast(0f)

/**
 * 在揭示进度 [fraction] 时，侧栏原宽度之外还差多少背景才能填满前景的圆角缺口。
 *
 * 几何（LTR，START）：抽屉宽 W、圆角 r、underlay 视差 [RevealParallax]。
 * - 前景左缘：W·f（前景平移量正好是一个抽屉宽）
 * - 前景左下圆角缺口：x ∈ [W·f, W·f + r]
 * - 侧栏内容右缘（含视差）：W − [RevealParallax]·W·(1−f)
 * 所以缺口超出侧栏内容的部分为 r − (1 − [RevealParallax])·W·(1−f)，夹在 [0, r]。
 * 最大值出现在 f = 1，恰为 r，即 [RevealUnderlayOverhang] 对任意 f 都足够；
 * RTL 与 END 只是镜像，距离不变。
 */
internal fun revealCornerOverhangPx(drawerWidthPx: Float, cornerPx: Float, fraction: Float): Float {
    val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val needed = cornerPx - (1f - RevealParallax) * drawerWidthPx * (1f - f)
    return needed.coerceIn(0f, cornerPx)
}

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
    val corner = RevealCornerRadius
    val revealShape = remember { RoundedCornerShape(corner) }
    // Pixels the underlay container adds toward the foreground for its corner backdrop.
    val overhangPx = with(LocalDensity.current) { RevealUnderlayOverhang.roundToPx().toFloat() }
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
                    val base = (constraints.maxWidth * startPart()).roundToInt().coerceIn(0, constraints.maxWidth)
                    // One extra corner radius toward the foreground; the start slot lays its
                    // drawer content out at `base` and paints its own background into the strip.
                    val width = revealUnderlayWidthPx(base, RevealUnderlayOverhang.roundToPx())
                    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                    layout(width, placeable.height) { placeable.placeRelative(0, 0) }
                }, start, overhangPx)
        }
        if (end != null && canEnd && (prepared || state.side == RevealSide.END)) {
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

/**
 * Fills the strip behind the foreground's rounded corner on the END side.
 *
 * The END underlay keeps its normal layout width (the message index panel is not
 * resized), so the corner cut-out sits just outside it. This strip mirrors the
 * panel's own plate — page colour plus the same sidebar glass, with no blur source —
 * and rides the end underlay's parallax and drag shade, so the corner reveals the
 * panel surface instead of the scaffold backdrop even when the panel is translucent.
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
    }.drawWithContent {
        drawContent()
        val shade = if (state.side == RevealSide.END) RevealShade * (1f - state.fraction) else 0f
        if (shade > 0f) drawRect(Color.Black.copy(alpha = shade))
    }.background(pageColor)
        .floatingGlassBackground(backdropColor, InterfaceControl.MESSAGE_INDEX, source = null))
}

@Composable
private fun RevealUnderlay(
    state: RevealState, side: RevealSide, sideSign: Float, modifier: Modifier, content: @Composable () -> Unit,
    /** Extra background width at the end of the container; parallax stays based on the
     *  drawer's own width so the reveal keeps its old travel (START carries the overhang). */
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
        }.drawWithContent {
            drawContent()
            val shade = if (state.side == side) RevealShade * (1f - state.fraction) else 0f
            if (shade > 0f) drawRect(Color.Black.copy(alpha = shade))
        }) {
            content()
        }
    }
}
