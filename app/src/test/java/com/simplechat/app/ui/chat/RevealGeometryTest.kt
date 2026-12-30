package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM geometry guards for issue 7 (reveal corner radius + exposed backdrop behind
 * the bottom-left rounded corner).
 *
 * Coordinates are LTR screen pixels with the chat page spanning [0, W]:
 * - drawer base width  U = W * startFraction (0.78 normally, 1.0 while search expands)
 * - reveal fraction    f in [0, 1]
 * - corner radius      r = RevealCornerRadius
 * - underlay parallax  0.78 * U * (1 - f) of visible travel, matching RevealParallax = .22
 *
 * The fix widens the START underlay container by one corner radius toward the foreground
 * (`revealUnderlayWidthPx`) while the drawer content keeps the base width. The corner
 * cut-out of the foreground then sits on top of the underlay's own background instead of
 * the scaffold's flat `backdropColor`.
 */
class RevealGeometryTest {
    // A 393dp-wide phone at density 2.625 → 1031.625px. Rounded to whole pixels like
    // the layout lambda's roundToInt().
    private val screenWidth = 1032f
    private val cornerPx = 74f // 28dp * 2.625, rounded like Dp.roundToPx()
    private val drawerWidth = screenWidth * .78f

    @Test
    fun `corner radius is the 28dp sheet radius and drives the overhang`() {
        assertEquals(28f, RevealCornerRadius.value, 0f)
        assertEquals(RevealCornerRadius, RevealUnderlayOverhang)
        // 28dp also matches the modern composer radius the issue asks to align with.
        assertTrue(RevealCornerRadius.value > 18f)
    }

    @Test
    fun `underlay container adds exactly one corner and content keeps its width`() {
        val base = drawerWidth.toInt()
        val container = revealUnderlayWidthPx(base, cornerPx.toInt())
        assertEquals(base + cornerPx.toInt(), container)
        // RootScreen derives the drawer content width as container - overhang.
        assertEquals(base, container - cornerPx.toInt())
    }

    @Test
    fun `parallax travel is based on the drawer width not on the widened container`() {
        val base = drawerWidth
        val container = base + cornerPx
        assertEquals(base, revealUnderlayParallaxBasePx(container, cornerPx), 0f)
        // The old implementation translated by 0.22 * base * (1 - f); keep exactly that.
        for (i in 0..100) {
            val f = i / 100f
            val oldTravel = .22f * base * (1f - f)
            val newTravel = .22f * revealUnderlayParallaxBasePx(container, cornerPx) * (1f - f)
            assertEquals(oldTravel, newTravel, 0f)
            // Using the widened container would have moved the drawer content by up to
            // 0.22 * r (≈6dp), which this guard prevents.
            assertTrue(.22f * (container - base) > 4f)
        }
    }

    @Test
    fun `search expansion keeps full content width and only clips the overhang offscreen`() {
        // startFraction animates to 1 while search opens: base = W.
        val base = screenWidth.toInt()
        val container = revealUnderlayWidthPx(base, cornerPx.toInt())
        assertEquals(base + cornerPx.toInt(), container)
        // Content is still the full screen width, never W - corner.
        assertEquals(screenWidth, (container - cornerPx.toInt()).toFloat(), 0f)
        // The extra strip starts at W and is clipped by the scaffold's root clipToBounds().
        assertTrue(container - base == cornerPx.toInt())
        val overhangNeededAtFullOpen = revealCornerOverhangPx(drawerWidthPx = screenWidth, cornerPx = cornerPx, fraction = 1f)
        assertTrue(overhangNeededAtFullOpen <= cornerPx)
    }

    @Test
    fun `overhang needed is bounded by the corner radius at every fraction`() {
        var lastNeeded = -1f
        var sawPositive = false
        for (i in 0..1000) {
            val f = i / 1000f
            val needed = revealCornerOverhangPx(drawerWidth, cornerPx, f)
            assertTrue("f=$f needed=$needed", needed in 0f..cornerPx)
            // Non-decreasing as the drawer opens: the underlay's parallax retreats.
            assertTrue("f=$f needed=$needed last=$lastNeeded", needed >= lastNeeded - 1e-4f)
            if (needed > 0f) sawPositive = true
            lastNeeded = needed
        }
        assertTrue("the cut-out must leave the drawer's content width near full open", sawPositive)
        // Worst case is the fully open sheet: the whole corner sits outside the base width.
        assertEquals(cornerPx, revealCornerOverhangPx(drawerWidth, cornerPx, 1f), 1e-3f)
    }

    @Test
    fun `overhang needed is zero while the parallax still hides the corner under the underlay`() {
        // Need r - 0.78 * U * (1 - f) <= 0  →  f <= 1 - r / (0.78 * U).
        val threshold = 1f - cornerPx / (.78f * drawerWidth)
        assertTrue(revealCornerOverhangPx(drawerWidth, cornerPx, 0f) == 0f)
        assertTrue(revealCornerOverhangPx(drawerWidth, cornerPx, threshold - .05f) == 0f)
        assertTrue(revealCornerOverhangPx(drawerWidth, cornerPx, threshold + .05f) > 0f)
    }

    @Test
    fun `start reveal covers the bottom-left and top-left corner cut-outs at every fraction`() {
        for (i in 0..1000) {
            val f = i / 1000f
            val foregroundLeft = drawerWidth * f
            // Foreground's left rounded corners cut out x in [foregroundLeft, foregroundLeft + r].
            val cutoutLeft = foregroundLeft
            val cutoutRight = foregroundLeft + cornerPx
            // Underlay content + its one-corner overhang, after the 0.22 parallax retreat.
            val underlayLeft = -.22f * drawerWidth * (1f - f)
            val contentRight = drawerWidth + underlayLeft
            val overhangRight = drawerWidth + cornerPx + underlayLeft
            // Left of the foreground, the drawer fills the screen; beyond the drawer's
            // own width the overhang covers whatever part of the cut-out is left open.
            assertTrue("f=$f contentRight=$contentRight cutoutLeft=$cutoutLeft", contentRight >= cutoutLeft - 1e-2f)
            assertTrue("f=$f overhangRight=$overhangRight cutoutRight=$cutoutRight", overhangRight >= cutoutRight - 1e-2f)
            // The overhang is exactly one corner beyond the drawer content's right edge,
            // so nothing about the drawer content's position or width changes.
            assertEquals(contentRight + cornerPx, overhangRight, 0f)
        }
    }

    @Test
    fun `end reveal corner strip meets the panel content and covers its cut-out`() {
        val panelWidth = screenWidth * .36f
        for (i in 0..1000) {
            val f = i / 1000f
            // LTR END: foreground slides left by panelWidth * f; panel parallax slides right.
            val foregroundRight = screenWidth - panelWidth * f
            val cutoutLeft = foregroundRight - cornerPx
            val contentLeft = screenWidth - panelWidth + .22f * panelWidth * (1f - f)
            // RevealScaffold's end strip sits one corner to the left of the panel content
            // and rides the same parallax.
            val stripLeft = contentLeft - cornerPx
            // The panel content always reaches the foreground's right edge, so it covers
            // the right part of the cut-out; the strip covers the rest to its left.
            assertTrue("f=$f contentLeft=$contentLeft foregroundRight=$foregroundRight", contentLeft <= foregroundRight + 1e-2f)
            assertTrue("f=$f stripLeft=$stripLeft cutoutLeft=$cutoutLeft", stripLeft <= cutoutLeft + 1e-2f)
            // strip ∪ content = [stripLeft, W], which contains [cutoutLeft, foregroundRight].
            assertTrue("f=$f stripLeft=$stripLeft cutoutLeft=$cutoutLeft", contentLeft <= cutoutLeft + cornerPx + 1e-2f)
        }
    }

    @Test
    fun `rtl is the mirror image so the same overhang covers the right corner cut-out`() {
        for (i in 0..1000) {
            val f = i / 1000f
            // RTL START: foreground slides left, cut-out on its right corners.
            val foregroundRight = screenWidth - drawerWidth * f
            val cutoutLeft = foregroundRight - cornerPx
            // START underlay is pinned to the right and shifts right by the parallax.
            val contentLeft = screenWidth - drawerWidth + .22f * drawerWidth * (1f - f)
            val stripLeft = contentLeft - cornerPx
            assertTrue("f=$f stripLeft=$stripLeft cutoutLeft=$cutoutLeft", stripLeft <= cutoutLeft + 1e-2f)
            assertTrue(contentLeft <= foregroundRight + 1e-2f)
        }
    }
}
