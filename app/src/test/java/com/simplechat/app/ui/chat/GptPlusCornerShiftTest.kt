package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.min

/**
 * Pure-JVM geometry checks for the concise composer's "+" corner alignment.
 *
 * These lock the derivation used by `InputBar` (and documented on
 * [gptPlusCornerShift]): the 44dp hit target's centre must coincide with the
 * centre of the corner arc the composer actually draws, at rest.
 */
class GptPlusCornerShiftTest {
    private val inset = 8
    private val vertical = 4
    private val row = 44
    private val hit = 44
    private val radius = 28

    private fun shift(stacked: Float) = gptPlusCornerShift(
        stacked = stacked,
        inset = inset,
        vertical = vertical,
        row = row,
        hitSize = hit,
        cornerRadius = radius,
    )

    /** Where the hit target's centre sits before the shift (dp, relative to the card). */
    private fun baseCentre(stacked: Float, cardHeight: Float): Pair<Float, Float> {
        val x = inset + hit / 2f
        // Empty: the action row is the whole content (top). Stacked: it sits at the bottom.
        val y = if (stacked == 0f) vertical + hit / 2f else cardHeight - vertical - hit / 2f
        return x to y
    }

    /**
     * Effective corner radius of a rounded rect of this height: Compose/Skia scales
     * overlapping radii down, so a 52dp-tall card with a 28dp radius actually draws
     * 26dp corners.
     */
    private fun effectiveRadius(cardHeight: Float): Float = min(radius.toFloat(), cardHeight / 2f)

    private fun assertClose(message: String, expected: Float, actual: Float) {
        assertEquals(message, expected, actual, 1e-3f)
    }

    @Test
    fun emptyComposer_plusCentreMatchesTheDrawnCornerCentre() {
        val cardHeight = 2f * vertical + row // 52dp
        val shift = shift(stacked = 0f)
        val base = baseCentre(0f, cardHeight)
        val target = (base.first + shift.first) to (base.second + shift.second)

        // The drawn corner radius is clamped to 26dp (not the nominal 28dp).
        val drawn = effectiveRadius(cardHeight)
        assertClose("empty card height", 52f, cardHeight)
        assertClose("drawn corner radius", 26f, drawn)
        assertClose("empty target x = corner centre x", drawn, target.first)
        assertClose("empty target y = corner centre y", drawn, target.second)
        assertEquals(0f, hypot(target.first - drawn, target.second - drawn), 1e-3f)

        // Baseline layout put it at (30, 26): 4dp right of the arc centre, centred vertically.
        assertClose("empty shift x", -4f, shift.first)
        assertClose("empty shift y", 0f, shift.second)
    }

    @Test
    fun stackedComposer_plusCentreMatchesTheBottomLeftCornerCentre() {
        val shift = shift(stacked = 1f)
        assertClose("stacked shift x", -2f, shift.first)
        assertClose("stacked shift y", -2f, shift.second)

        // Text, attachments and expanded states all produce different card heights.
        for (cardHeight in listOf(94f, 98f, 150f, 220f, 360f)) {
            val drawn = effectiveRadius(cardHeight)
            assertClose("stacked card ${cardHeight}dp must not clamp the radius", 28f, drawn)
            val base = baseCentre(1f, cardHeight)
            val target = (base.first + shift.first) to (base.second + shift.second)
            assertClose("stacked x for ${cardHeight}dp", drawn, target.first)
            assertClose("stacked y for ${cardHeight}dp", cardHeight - drawn, target.second)
            assertEquals(
                0f,
                hypot(target.first - drawn, target.second - (cardHeight - drawn)),
                1e-3f,
            )
        }
    }

    @Test
    fun shiftInterpolatesBetweenTheTwoRestStatesAndClamps() {
        assertClose("25% x", -3.5f, shift(0.25f).first)
        assertClose("25% y", -0.5f, shift(0.25f).second)
        assertClose("50% x", -3f, shift(0.5f).first)
        assertClose("50% y", -1f, shift(0.5f).second)
        assertClose("75% x", -2.5f, shift(0.75f).first)
        assertClose("75% y", -1.5f, shift(0.75f).second)
        // Spring overshoot (or a value slightly outside 0..1) must not move it past the targets.
        assertClose("underflow x", -4f, shift(-0.4f).first)
        assertClose("underflow y", 0f, shift(-0.4f).second)
        assertClose("overflow x", -2f, shift(1.4f).first)
        assertClose("overflow y", -2f, shift(1.4f).second)
    }

    @Test
    fun defaultArgumentsMatchTheConciseLayoutConstants() {
        val defaults = gptPlusCornerShift(stacked = 0f, inset = inset, vertical = vertical, row = row)
        val explicit = shift(0f)
        assertClose("default empty x", explicit.first, defaults.first)
        assertClose("default empty y", explicit.second, defaults.second)
        val stacked = gptPlusCornerShift(stacked = 1f, inset = inset, vertical = vertical, row = row)
        assertClose("default stacked x", -2f, stacked.first)
        assertClose("default stacked y", -2f, stacked.second)
    }

    @Test
    fun ifTheCardEverBecomes56dpTall_aConstantMinusTwoShiftSuffices() {
        // Documented alternative: padding the concise card vertically by 2dp per side
        // makes the card 2 * 28dp tall, so the 28dp corners are never clamped and both
        // rest states land on (28, 28) / (28, cardHeight - 28) with the same -2dp x shift.
        val tallVertical = 6
        val empty = gptPlusCornerShift(stacked = 0f, inset = inset, vertical = tallVertical, row = row)
        val stacked = gptPlusCornerShift(stacked = 1f, inset = inset, vertical = tallVertical, row = row)
        assertClose("tall empty x", -2f, empty.first)
        assertClose("tall empty y", 0f, empty.second)
        assertClose("tall stacked x", -2f, stacked.first)
        assertClose("tall stacked y", 0f, stacked.second)
        assertClose("tall card height", 56f, 2f * tallVertical + row)
        assertClose("tall card effective radius", 28f, effectiveRadius(56f))
    }

    @Test
    fun measuredHeightShift_staysConcentricAtEveryTransitionHeight() {
        // The composer card passes through intermediate heights while its spring runs.
        // The old stacked interpolation could be off by 1–2dp there; the measured
        // height formula must keep the hit centre exactly on the drawn arc centre for
        // every height (empty 52dp, animated 53..93dp, stacked ≥94dp and huge cards).
        for (cardHeight in 52..400) {
            val h = cardHeight.toFloat()
            val drawn = effectiveRadius(h)
            val shift = gptPlusCornerShiftForHeight(
                cardHeightDp = h,
                inset = inset,
                vertical = vertical,
                hitSize = hit,
                cornerRadius = radius,
            )
            // The action row is always bottom-aligned in the concise layout.
            val baseX = inset + hit / 2f
            val baseY = h - vertical - hit / 2f
            val targetX = baseX + shift.first
            val targetY = baseY + shift.second
            assertClose("card ${cardHeight}dp x", drawn, targetX)
            assertClose("card ${cardHeight}dp y", h - drawn, targetY)
            assertEquals("card ${cardHeight}dp off-corner", 0f, hypot(targetX - drawn, targetY - (h - drawn)), 1e-3f)
        }
        // At rest this agrees with the existing formula: empty 52dp → (-4, 0) and
        // stacked ≥94dp → (-2, -2).
        val empty = gptPlusCornerShiftForHeight(52f, inset, vertical)
        assertClose("empty x", -4f, empty.first)
        assertClose("empty y", 0f, empty.second)
        val stacked = gptPlusCornerShiftForHeight(150f, inset, vertical)
        assertClose("stacked x", -2f, stacked.first)
        assertClose("stacked y", -2f, stacked.second)
        // Mid-transition heights used to be the gap: at 66dp the actual radius is 28.
        val mid = gptPlusCornerShiftForHeight(66f, inset, vertical)
        assertClose("66dp x", -2f, mid.first)
        assertClose("66dp y", -2f, mid.second)
    }
}
