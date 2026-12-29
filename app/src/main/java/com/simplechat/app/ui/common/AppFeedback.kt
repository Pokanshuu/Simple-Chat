package com.simplechat.app.ui.common

import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.hypot

/*
 * 本地按压反馈（B1 回迁，Simple 路径）。
 *
 * 对应 Simple_UI PressFeedback.kt / SimpleDialogs.kt 的 Simple 分支：
 * - 采样器是本地 Kotlin [sampleRipple]（P3-1c 从 chat-ui::ripple 原样回迁），
 *   默认即启用，不依赖 ThemeParts1 的旧 LocalRippleSampler provider；
 * - styledIndication 的 `sample == null` 语义保持原样：回落到 LocalIndication
 *   （平台波纹），所以旧调用点换 import 后观感不变；
 * - simpleRowClick 显式走本地采样器（旧实现经旧 LocalRippleSampler 拿到同一个
 *   nativeRippleSampler），因此行/按钮的波纹与迁移前逐帧一致。
 */

/**
 * Optional host-provided frame sampler. Writes x, y, radius and alpha into
 * [out]; returns 0 when finished, 1 when held still or 2 to request a frame.
 */
fun interface RippleSampler {
    fun sample(width: Float, height: Float, x: Float, y: Float, ageMs: Float, releaseMs: Float, out: FloatArray): Int
}

/**
 * 本地采样器入口。默认 null：`simpleRowClick` 直接使用 [nativeAppRippleSampler]，
 * 与旧 `ThemeParts1` 注入的 `nativeRippleSampler` 采样同一套 Simple 波纹公式。
 */
val LocalRippleSampler = compositionLocalOf<RippleSampler?> { null }

/** 与旧 SimpleFeedback.nativeRippleSampler 等价的本地实例（B1 起本地控件默认使用）。 */
internal val nativeAppRippleSampler = RippleSampler(::sampleRipple)

private const val RippleExpandMs = 260f
private const val RippleAttackMs = 75f
private const val RippleFadeMs = 150f
private const val RippleAlpha = 0.10f

/**
 * Simple 按压波纹采样（chat-ui::ripple 的 `RippleSpec::SIMPLE.sample` 逐行回迁）。
 *
 * 尺寸/年龄非法或已淡出返回 0；按住期间返回 1（已到最大扩散）或 2（继续请求帧）；
 * 松手后只要还在淡出就始终返回 2。`x/y` 非有限时落在中心；越界落点夹到宿主边界内。
 * `releaseMs < 0` 表示仍按住，否则是按下到松手的年龄。
 */
internal fun sampleRipple(
    width: Float,
    height: Float,
    x: Float,
    y: Float,
    ageMs: Float,
    releaseMs: Float,
    out: FloatArray,
): Int {
    if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f || !ageMs.isFinite()) {
        return 0
    }
    val age = ageMs.coerceAtLeast(0f)
    val expand = RippleExpandMs.coerceAtLeast(1f)
    val attack = RippleAttackMs.coerceAtLeast(1f)
    val opacity: Float
    val requestFrame: Boolean
    if (releaseMs < 0f) {
        opacity = (age / attack).coerceAtMost(1f)
        requestFrame = age < maxOf(expand, attack)
    } else {
        val fade = RippleFadeMs.coerceAtLeast(1f)
        // Rust f32::max ignores a NaN argument; keep that semantic explicitly.
        val releaseBound = if (releaseMs.isNaN()) expand else maxOf(releaseMs, expand)
        val since = (age - releaseBound).coerceAtLeast(0f)
        if (since >= fade) return 0
        opacity = 1f - since / fade
        requestFrame = true
    }
    val centerX = if (x.isFinite()) x.coerceIn(0f, width) else width * 0.5f
    val centerY = if (y.isFinite()) y.coerceIn(0f, height) else height * 0.5f
    val farX = maxOf(centerX, width - centerX)
    val farY = maxOf(centerY, height - centerY)
    val remaining = 1f - (age / expand).coerceAtMost(1f)
    val fraction = 1f - remaining * remaining * remaining
    val initial = minOf(width, height) * 0.15f
    val radius = initial + (hypot(farX, farY) - initial) * fraction
    val alpha = RippleAlpha.coerceIn(0f, 1f) * opacity
    out[0] = centerX
    out[1] = centerY
    out[2] = radius
    out[3] = alpha
    return if (requestFrame) 2 else 1
}

/**
 * Use the inherited Compose indication when no sampler is supplied.
 * The application's click modifier still owns accessibility, scroll
 * cancellation, long presses and activation.
 */
@Composable
fun styledIndication(ink: Color, sample: RippleSampler? = null): Indication? =
    if (sample == null) LocalIndication.current else SimpleRipple(ink, sample)

@Composable
fun Modifier.styledClickable(
    ink: Color,
    enabled: Boolean = true,
    sample: RippleSampler? = null,
    /**
     * Kept for source compatibility with Simple_UI call sites; the Simple path
     * ignores it (there is no Liquid neutral mask any more).
     */
    @Suppress("UNUSED_PARAMETER") neutralFeedback: Boolean = false,
    onClick: () -> Unit,
): Modifier = clickable(
    enabled = enabled,
    interactionSource = null,
    indication = styledIndication(ink, sample),
    onClick = onClick,
)

/**
 * Selectable counterpart of [styledClickable]: Foundation's `selectable` with
 * `selected` + [Role] semantics (the Simple path never used a custom sampler
 * here, so the platform ripple is unchanged).
 */
@Composable
fun Modifier.styledSelectable(
    ink: Color,
    selected: Boolean,
    enabled: Boolean = true,
    role: Role? = Role.RadioButton,
    onClick: () -> Unit,
): Modifier = selectable(
    selected = selected,
    enabled = enabled,
    role = role,
    onClick = onClick,
)

/**
 * Toggleable counterpart of [styledClickable]: Foundation's `toggleable` with
 * the platform ripple, exactly as the Simple path did before.
 */
@Composable
fun Modifier.styledToggleable(
    ink: Color,
    checked: Boolean,
    enabled: Boolean = true,
    role: Role? = Role.Switch,
    onCheckedChange: (Boolean) -> Unit,
): Modifier = toggleable(
    value = checked,
    enabled = enabled,
    role = role,
    onValueChange = onCheckedChange,
)

/**
 * Shared row/button press wiring for the Simple path: the local native frame
 * sampler (or a host-provided [LocalRippleSampler] override).
 */
@Composable
fun Modifier.simpleRowClick(ink: Color, onClick: () -> Unit, enabled: Boolean = true): Modifier =
    styledClickable(
        ink = ink,
        enabled = enabled,
        sample = LocalRippleSampler.current ?: nativeAppRippleSampler,
        onClick = onClick,
    )

private data class SimpleRipple(val ink: Color, val sample: RippleSampler) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): androidx.compose.ui.node.DelegatableNode =
        FeedbackNode(interactionSource, ink, sample)
}

/**
 * Native-sampled ripple indication, ported verbatim from Simple_UI's Simple
 * path (PressFeedback.kt). Draw invalidations only; a held wave at full extent
 * sleeps until release.
 */
private class FeedbackNode(private val source: InteractionSource, private val ink: Color, private val sample: RippleSampler) :
    Modifier.Node(), DrawModifierNode {
    private var press: PressInteraction.Press? = null
    private var hover: HoverInteraction.Enter? = null
    private var focus: FocusInteraction.Focus? = null
    private var releaseMs = -1f
    private var ageMs = 0f
    private var clock: Job? = null
    private var collector: Job? = null
    private val circle = FloatArray(4)
    private val scale get() = coroutineScope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f

    override fun onAttach() {
        collector = coroutineScope.launch {
            source.interactions.collect { event ->
                when (event) {
                    is PressInteraction.Press -> {
                        stopWave()
                        press = event
                        releaseMs = -1f
                        ageMs = 0f
                    }
                    is PressInteraction.Release -> if (event.press === press) releaseMs = ageMs
                    is PressInteraction.Cancel -> if (event.press === press) stopWave()
                    is HoverInteraction.Enter -> hover = event
                    is HoverInteraction.Exit -> if (hover === event.enter) hover = null
                    is FocusInteraction.Focus -> focus = event
                    is FocusInteraction.Unfocus -> if (focus === event.focus) focus = null
                }
                invalidateDraw()
            }
        }
    }

    private fun stopWave() {
        press = null
        clock?.cancel()
        clock = null
    }

    override fun onDetach() {
        collector?.cancel()
        collector = null
        onReset()
    }

    override fun onReset() {
        stopWave()
        hover = null
        focus = null
    }

    private fun tick() {
        if (clock?.isActive == true) return
        clock = coroutineScope.launch {
            var previous = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    val speed = scale
                    if (speed > 0f) ageMs += (now - previous) / (1_000_000f * speed)
                    previous = now
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val active = press
        if (active == null) {
            if (focus != null || hover != null) drawRect(ink, alpha = if (focus != null) .10f else .08f)
        } else if (scale <= 0f) {
            clock?.cancel()
            clock = null
            if (releaseMs < 0f) drawRect(ink, alpha = .10f) else stopWave()
        } else {
            val point = if (active.pressPosition.isSpecified) active.pressPosition else center
            val phase = sample.sample(size.width, size.height, point.x, point.y, ageMs, releaseMs, circle)
            if (phase != 0) drawCircle(ink, circle[2], Offset(circle[0], circle[1]), alpha = circle[3])
            when (phase) {
                0 -> stopWave()
                1 -> { clock?.cancel(); clock = null }
                else -> tick()
            }
        }
        drawContent()
    }
}
