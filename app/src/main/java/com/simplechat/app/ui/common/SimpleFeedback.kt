package com.simplechat.app.ui.common

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.scale
import com.simplechat.app.ui.theme.LocalUiStyle
import com.simplechat.app.ui.theme.UiStylePreset
import androidx.compose.ui.node.invalidateDraw
import com.simplechat.app.data.NativeCore
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** After clip + background, before padding. Clickable still owns hit testing,
 * scroll cancellation, keyboard activation and accessibility. */
@Composable
internal fun Modifier.simpleRowClick(ink: Color, onClick: () -> Unit, enabled: Boolean = true): Modifier {
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    return if (NativeCore.enabled) clickable(enabled = enabled, interactionSource = null,
        indication = SimpleFeedback(ink, liquid), onClick = onClick)
    else clickable(enabled = enabled, onClick = onClick)
}

internal data class SimpleFeedback(val ink: Color, val liquid: Boolean = false) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): androidx.compose.ui.node.DelegatableNode = FeedbackNode(interactionSource, ink, liquid)
}

private class FeedbackNode(private val source: InteractionSource, private val ink: Color, private val liquid: Boolean) :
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

    // Draw invalidations only. A held wave at full extent sleeps until release.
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
            val phase = NativeCore.rippleFrame(size.width, size.height, point.x, point.y, ageMs, releaseMs, circle)
            if (phase != 0 && liquid) {
                val amount = (circle[3] * 7f).coerceIn(0f, 1f)
                drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = .52f * amount),
                    ink.copy(alpha = .1f * amount), Color.Transparent), point, size.maxDimension.coerceAtLeast(1f)))
                scale(1f + amount * .09f, 1f + amount * .045f, center) { this@draw.drawContent() }
            } else if (phase != 0) drawCircle(ink, circle[2], Offset(circle[0], circle[1]), alpha = circle[3])
            when (phase) {
                0 -> stopWave()
                1 -> { clock?.cancel(); clock = null }
                else -> tick()
            }
            if (phase != 0 && liquid) return
        }
        drawContent()
    }
}
