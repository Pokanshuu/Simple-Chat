package com.simplechat.app.ui.chat

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/**
 * Pure-JVM guards for the reveal gesture (issue 7 + user requests 3, the follow-up
 * opacity / bottom-anchor changes, and the tablet END overlay of task-26).
 *
 * Coordinates are LTR screen pixels with the chat page spanning [0, W]:
 * - drawer base width  U = W * startFraction (0.78 normally, 1.0 while search expands)
 * - outline width      E = W * endFraction  (0.40; was 0.36)
 * - reveal fraction    f in [0, 1]; overdrag is rubber-banded to about [-0.08, 1.08]
 * - corner radius      r = RevealCornerRadius (28dp)
 * - underlay travel    (1 - f) * drawerWidth, 1:1 with the page (no parallax overlap);
 *                      the page's drawer-side edge stays attached to the drawer edge
 * - foreground scale   1 - 0.10 * clamp(f, 0, 1)  → 90% when fully open
 * - foreground alpha   always 1 (no opacity change)
 * - overlay scrim      0.40 * clamp(f, 0, 1)  → 40% theme scrim over the chat page
 *                      (white on light pages, black on dark pages)
 *
 * "Sink" is the visual effect of a centered shrink, not a downward translation: the scale
 * pivot is the page's vertical centre (origin Y = 0.5) and translationY stays 0, so the
 * page stays centred while top and bottom each retreat by 5% of the height (≈42.6dp on an
 * 852dp-tall screen). There is a symmetric top and bottom gap band, and no whole-page
 * downward shift. Horizontally the pose stays pinned to the drawer-adjacent edge (START:
 * physical start, END: physical end; mirrored in RTL), so the page stays attached to the
 * drawer and the rounded corners remain over the corner-backdrop strip.
 * `revealPoseGeometry` / `revealStripMaskRects` prove that strip only shows through the
 * rounded corners, is masked at both gap bands and the overdrag seam; `revealPageBandRects`
 * gives the bands that the host repaints with the chat page's own background/wallpaper.
 *
 * Tablet / wide windows (≥ 600dp, `revealEndOverlayForWindowWidth`): the END outline is an
 * overlay above a stationary chat page — `revealPageMotion(END, f, endOverlay = true)` is
 * identity (scale 1, alpha 1, translation 0, no clip/hairline/shadow). The panel slides in
 * from the physical end edge (`revealEndOverlayGeometry`: width = pane × .40, rest flush
 * with the pane edge, closed fully outside the pane), the scrim is confined to the chat
 * pane ([0, paneWidth]) and fades 0 → 34% with the clamped fraction, and the panel sits
 * above the scrim (`RevealEndOverlayPanelZ > RevealEndOverlayScrimZ > 0`). Phones
 * (< 600dp) keep the reveal motion for END; START always keeps it. The same RevealState
 * (rubber band, spring, .25/fling release, close(), reset) drives the overlay drag/close.
 */
class RevealGeometryTest {
    // A 393dp-wide phone at density 2.625 → 1031.625 x 2236.5px, rounded like the layout.
    private val screenWidth = 1032f
    private val screenHeight = 2236f
    private val cornerPx = 74f // 28dp * 2.625, rounded like Dp.roundToPx()
    private val drawerWidth = 1032f * .78f
    private val outlineWidth = 1032f * RevealEndFraction

    private fun assertNear(expected: Float, actual: Float, tolerance: Float = 1e-3f, message: String = "") {
        assertTrue("$message expected=$expected actual=$actual", abs(expected - actual) <= tolerance)
    }

    // ── issue 7: corner radius, underlay overhang, search width ─────────────────────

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
    fun `underlay travel is based on the drawer width and matches the page travel`() {
        val base = drawerWidth
        val container = base + cornerPx
        assertEquals(base, revealUnderlayParallaxBasePx(container, cornerPx), 0f)
        // The underlay now retreats the full base width (1:1 with the page), so the
        // chat page's edge stays attached to the drawer edge; the extra corner
        // overhang must not leak into the travel.
        for (i in 0..100) {
            val f = i / 100f
            val oldTravel = base * (1f - f)
            val newTravel = revealUnderlayParallaxBasePx(container, cornerPx) * (1f - f)
            assertEquals(oldTravel, newTravel, 0f)
            // Using the widened container would overshoot by a full corner width,
            // which this guard prevents.
            assertTrue(container - base > 4f)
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
        // The layout must report only the on-screen width: reporting the wider
        // container makes Compose centre the oversized child, shifting the whole
        // search page left by half the overhang (left inset lost, right backdrop strip).
        assertEquals(screenWidth.toInt(), revealUnderlayReportedWidthPx(container, screenWidth.toInt()))
        // A normal 78% drawer is narrower than the screen and keeps its width.
        val normalContainer = revealUnderlayWidthPx(drawerWidth.toInt(), cornerPx.toInt())
        assertEquals(normalContainer, revealUnderlayReportedWidthPx(normalContainer, screenWidth.toInt()))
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
    fun `page edge stays attached to the drawer edge at every fraction side and direction`() {
        for (side in RevealSide.values()) {
            for (ltr in listOf(true, false)) {
                val width = if (side == RevealSide.START) drawerWidth else outlineWidth
                for (i in 0..100) {
                    val f = i / 100f
                    val pose = revealPoseGeometry(side, f, screenWidth, screenHeight, width, cornerPx, ltr)
                    // The underlay uses RevealParallax = 1: its inner edge travels the
                    // same distance as the page's drawer-adjacent edge.
                    val retreat = width * (1f - f)
                    val drawerInnerEdge = when {
                        side == RevealSide.START && ltr -> width - retreat
                        side == RevealSide.START -> screenWidth - width + retreat
                        ltr -> screenWidth - width + retreat
                        else -> width - retreat
                    }
                    if (side == RevealSide.START && ltr || side == RevealSide.END && !ltr) {
                        assertEquals("side=$side ltr=$ltr f=$f page left", drawerInnerEdge, pose.pageLeft, 1e-2f)
                    } else {
                        assertEquals("side=$side ltr=$ltr f=$f page right", drawerInnerEdge, pose.pageRight, 1e-2f)
                    }
                    // The corner strip lives inside the page box right at that edge;
                    // it is only visible through the rounded cut-out.
                    assertTrue("side=$side ltr=$ltr f=$f strip inside page", pose.stripLeft >= pose.pageLeft - 1e-2f)
                    assertTrue("side=$side ltr=$ltr f=$f strip inside page", pose.stripRight <= pose.pageRight + 1e-2f)
                }
            }
        }
    }

    // ── centered shrink ("sink") + fade transform ───────────────────────────────────

    @Test
    fun `foreground keeps full height and returns to identity when closed`() {
        // Round 11 removed the vertical shrink and its 5%H bands: the page is a
        // full-height sheet that only slides sideways over the drawer.
        assertNear(0f, RevealScaleReduction, 0f)
        // The vertical origin is still the centre and there is no translationY.
        assertEquals(.5f, RevealForegroundOriginY, 0f)

        for (i in 0..1000) {
            assertEquals("f=${i / 1000f}", 1f, revealForegroundScale(i / 1000f), 0f)
        }
    }

    @Test
    fun `overscroll never changes the full-height page scale`() {
        for (f in listOf(-.08f, -2f, 1.08f, 3f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals("f=$f", 1f, revealForegroundScale(f), 0f)
        }
    }

    @Test
    fun `symmetric fit gives the scaled page equal top and bottom gaps`() {
        val h = 2400f
        // Symmetric bars: 60px top and bottom -> 95% uniform shrink, 60px gaps.
        val symmetric = revealFitScale(h, statusBarPx = 60f, navigationBarPx = 60f)
        assertEquals(.95f, symmetric, 1e-4f)
        assertEquals(60f, (h - h * symmetric) / 2f, 1e-3f)
        assertEquals(h - 60f, (h + h * symmetric) / 2f, 1e-3f)

        // Unequal bars (3-button nav, 60 vs 120): both gaps use the larger bar.
        // Top = 120 and bottom = 2400 - 120 = 2280 -> equal 120px margins.
        val inset = revealSymmetricInsetPx(60f, 120f)
        assertEquals(120f, inset, 0f)
        val asymmetric = revealFitScale(h, statusBarPx = 60f, navigationBarPx = 120f)
        assertEquals(.90f, asymmetric, 1e-4f)
        val topGap = (h - h * asymmetric) / 2f
        val bottomGap = h - (h + h * asymmetric) / 2f
        assertEquals(120f, topGap, 1e-3f)
        assertEquals(120f, bottomGap, 1e-3f)
        assertEquals("top and bottom margins must be equal", topGap, bottomGap, 1e-3f)

        // Production pose geometry keeps the symmetric gaps for an asymmetric device
        // (reference test uses fitScale computed from 60/120 bars).
        val pose = revealPoseGeometry(
            RevealSide.START, 1f, screenWidth = 1080f, screenHeight = h,
            drawerWidthPx = 842f, cornerPx = 77f, ltr = true, fitScale = asymmetric,
        )
        assertEquals(120f, pose.pageTop, 1e-2f)
        assertEquals(h - 120f, pose.pageBottom, 1e-2f)
        assertEquals(pose.pageTop, h - pose.pageBottom, 1e-2f)

        // At rest the page is identity; scale ramps with progress and clamps on overscroll.
        assertEquals(1f, revealForegroundScale(0f, asymmetric), 0f)
        assertEquals(asymmetric, revealForegroundScale(1f, asymmetric), 0f)
        assertEquals(asymmetric, revealForegroundScale(1.08f, asymmetric), 0f)
        // Unknown/zero height never produces a wild shrink; negative bars are ignored.
        assertEquals(1f, revealFitScale(0f, 60f, 120f), 0f)
        assertEquals(0f, revealSymmetricInsetPx(-10f, -20f), 0f)
    }

    @Test
    fun `page shadow grows from the first dragged frame instead of popping in at the end`() {
        val full = 33f // 12dp on the 2.75x test density
        // At rest and when clamped closed there is no shadow.
        assertEquals(0f, revealPageShadowPx(0f, full), 0f)
        assertEquals(0f, revealPageShadowPx(-.08f, full), 0f)
        assertEquals(0f, revealPageShadowPx(Float.NaN, full), 0f)
        // Present immediately once the reveal starts (the old code returned 0 until > .995).
        assertTrue(revealPageShadowPx(.01f, full) > 0f)
        assertTrue(revealPageShadowPx(.25f, full) > revealPageShadowPx(.1f, full))
        assertEquals(full * .5f, revealPageShadowPx(.5f, full), 1e-4f)
        // Fully open and overscroll clamp to the full 12dp elevation.
        assertEquals(full, revealPageShadowPx(1f, full), 0f)
        assertEquals(full, revealPageShadowPx(1.08f, full), 0f)
        assertEquals(0f, revealPageShadowPx(1f, 0f), 0f)
    }

    @Test
    fun `foreground alpha stays 1 and scrim overlay follows the reveal fraction to 40 percent`() {
        assertNear(.40f, RevealForegroundScrimStrength, 0f)
        // No opacity change on the page itself at any fraction.
        for (f in listOf(-2f, -.08f, 0f, .25f, .5f, .75f, 1f, 1.08f, 3f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals("f=$f page alpha", 1f, revealForegroundAlpha(f), 0f)
        }
        // Scrim overlay: 0 at rest → 40% fully open, on the same clamped progress as scale.
        assertEquals(0f, revealForegroundScrimAlpha(0f), 0f)
        assertEquals(.10f, revealForegroundScrimAlpha(.25f), 1e-6f)
        assertEquals(.20f, revealForegroundScrimAlpha(.5f), 1e-6f)
        assertEquals(.30f, revealForegroundScrimAlpha(.75f), 1e-6f)
        assertEquals(.40f, revealForegroundScrimAlpha(1f), 1e-6f)
        // Overscroll is clamped to [0, .40].
        assertEquals(.40f, revealForegroundScrimAlpha(1.08f), 0f)
        assertEquals(.40f, revealForegroundScrimAlpha(3f), 0f)
        assertEquals(0f, revealForegroundScrimAlpha(-.08f), 0f)
        assertEquals(0f, revealForegroundScrimAlpha(-2f), 0f)
        assertEquals(0f, revealForegroundScrimAlpha(Float.NaN), 0f)
        assertEquals(0f, revealForegroundScrimAlpha(Float.POSITIVE_INFINITY), 0f)

        // Continuous and monotonic: 1:1 with fraction inside [0,1].
        var previous = 0f
        for (i in 1..1000) {
            val f = i / 1000f
            val a = revealForegroundScrimAlpha(f)
            assertTrue("f=$f scrim=$a", a >= previous - 1e-7f && a >= 0f && a <= .40f + 1e-7f)
            assertEquals("f=$f scrim must equal 0.40*f", .40f * f, a, 1e-6f)
            assertTrue("f=$f step too large", a - previous <= .0004f + 1e-6f)
            previous = a
        }
    }

    @Test
    fun `reveal scrim is white on light pages and black on dark pages`() {
        // 白天白色遮罩、黑夜黑色遮罩：scrim colour follows the page/theme brightness.
        assertEquals(Color.White, revealScrimColor(pageLight = true))
        assertEquals(Color.Black, revealScrimColor(pageLight = false))
    }

    @Test
    fun `transform origin is centered vertically and pins the drawer-adjacent edge horizontally`() {
        // Centered anchor: the page shrinks symmetrically about its vertical centre.
        assertEquals(.5f, RevealForegroundOriginY, 0f)
        // START: physical start edge (left LTR, right RTL).
        assertEquals(0f, revealForegroundOriginX(RevealSide.START, ltr = true), 0f)
        assertEquals(1f, revealForegroundOriginX(RevealSide.START, ltr = false), 0f)
        // END: physical end edge (right LTR, left RTL).
        assertEquals(1f, revealForegroundOriginX(RevealSide.END, ltr = true), 0f)
        assertEquals(0f, revealForegroundOriginX(RevealSide.END, ltr = false), 0f)
    }

    @Test
    fun `pose at full reveal is full-height and attached on the drawer edge`() {
        val pose = revealPoseGeometry(
            side = RevealSide.START,
            fraction = 1f,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            drawerWidthPx = drawerWidth,
            cornerPx = cornerPx,
            ltr = true,
        )
        // START LTR: the page's left edge stays exactly at the drawer's right edge.
        assertEquals(drawerWidth, pose.pageLeft, 1e-3f)
        assertEquals(drawerWidth + screenWidth, pose.pageRight, 1e-2f)
        // Full height: no top/bottom bands and no vertical shift.
        assertEquals(0f, pose.pageTop, 1e-2f)
        assertEquals(screenHeight, pose.pageBottom, 1e-2f)
        assertEquals("page covers the full height", screenHeight, pose.pageBottom - pose.pageTop, 1e-2f)
        assertEquals(drawerWidth, pose.stripLeft, 1e-3f)
        assertEquals(drawerWidth + cornerPx, pose.stripRight, 1e-3f)
    }

    @Test
    fun `pose keeps the adjacent edge attached and the centered shrink for END and RTL`() {
        // END LTR: right edge stays at the panel's left edge (W - E); page slides left.
        val endLtr = revealPoseGeometry(RevealSide.END, 1f, screenWidth, screenHeight, outlineWidth, cornerPx, ltr = true)
        assertEquals(screenWidth - outlineWidth, endLtr.pageRight, 1e-2f)
        assertEquals(screenWidth - outlineWidth - screenWidth, endLtr.pageLeft, 1e-2f)
        assertEquals(screenWidth - outlineWidth - cornerPx, endLtr.stripLeft, 1e-2f)
        assertEquals(screenWidth - outlineWidth, endLtr.stripRight, 1e-2f)
        assertEquals(0f, endLtr.pageTop, 1e-2f)
        assertEquals(screenHeight, endLtr.pageBottom, 1e-2f)

        // START RTL: page slides left; right edge stays at W - U; strip sits to its left.
        val startRtl = revealPoseGeometry(RevealSide.START, 1f, screenWidth, screenHeight, drawerWidth, cornerPx, ltr = false)
        assertEquals(screenWidth - drawerWidth, startRtl.pageRight, 1e-2f)
        assertEquals(screenWidth - drawerWidth - screenWidth, startRtl.pageLeft, 1e-2f)
        assertEquals(screenWidth - drawerWidth - cornerPx, startRtl.stripLeft, 1e-2f)
        assertEquals(screenWidth - drawerWidth, startRtl.stripRight, 1e-2f)
        assertEquals(0f, startRtl.pageTop, 1e-2f)
        assertEquals(screenHeight, startRtl.pageBottom, 1e-2f)

        // END RTL: page slides right; left edge stays at E; strip sits to its right.
        val endRtl = revealPoseGeometry(RevealSide.END, 1f, screenWidth, screenHeight, outlineWidth, cornerPx, ltr = false)
        assertEquals(outlineWidth, endRtl.pageLeft, 1e-2f)
        assertEquals(outlineWidth + screenWidth, endRtl.pageRight, 1e-2f)
        assertEquals(outlineWidth, endRtl.stripLeft, 1e-2f)
        assertEquals(outlineWidth + cornerPx, endRtl.stripRight, 1e-2f)
        assertEquals(0f, endRtl.pageTop, 1e-2f)
        assertEquals(screenHeight, endRtl.pageBottom, 1e-2f)
    }

    @Test
    fun `top and bottom gaps stay symmetric at every fraction and side`() {
        val fractions = listOf(-.075f, 0f, .1f, .25f, .5f, .75f, .9f, .99f, 1f, 1.03f, 1.075f)
        for (side in RevealSide.values()) {
            for (ltr in listOf(true, false)) {
                val width = if (side == RevealSide.START) drawerWidth else outlineWidth
                for (f in fractions) {
                    val pose = revealPoseGeometry(side, f, screenWidth, screenHeight, width, cornerPx, ltr)
                    // Centered vertical anchor: the page shrinks symmetrically whether it is
                    // partially open, fully open, or overdragged in either direction.
                    val scale = revealForegroundScale(f)
                    val expectedInset = (1f - scale) * screenHeight * .5f
                    assertEquals("side=$side ltr=$ltr f=$f top", expectedInset, pose.pageTop, 1e-2f)
                    assertEquals("side=$side ltr=$ltr f=$f bottom", expectedInset, screenHeight - pose.pageBottom, 1e-2f)
                    assertEquals("side=$side ltr=$ltr f=$f vertical centre", screenHeight * .5f, (pose.pageTop + pose.pageBottom) * .5f, 1e-2f)
                    // The page height is exactly scale * H: it shrinks equally from both ends.
                    assertEquals(pose.pageBottom - pose.pageTop, revealForegroundScale(f) * screenHeight, 1e-2f)
                }
            }
        }
    }

    @Test
    fun `start reveal covers the scaled corner cut-outs at every fraction`() {
        for (i in 0..1000) {
            val f = i / 1000f
            val scale = revealForegroundScale(f)
            val foregroundLeft = drawerWidth * f // pinned adjacent edge, translation unchanged
            // The page's rounded corner scales with the page: cut-out width = s * r.
            val cutoutLeft = foregroundLeft
            val cutoutRight = foregroundLeft + scale * cornerPx
            // Underlay retreats 1:1 with the page, so its content ends exactly at the
            // page's drawer-side edge; only the one-corner overhang extends past it.
            val underlayLeft = -drawerWidth * (1f - f)
            val contentRight = drawerWidth + underlayLeft
            val overhangRight = drawerWidth + cornerPx + underlayLeft
            assertEquals("f=$f content must end at the attached page edge", foregroundLeft, contentRight, 1e-2f)
            assertTrue("f=$f contentRight=$contentRight cutoutLeft=$cutoutLeft", contentRight >= cutoutLeft - 1e-2f)
            assertTrue("f=$f overhangRight=$overhangRight cutoutRight=$cutoutRight", overhangRight >= cutoutRight - 1e-2f)
            // Overhang is exactly one corner beyond the content edge: content never changes.
            assertEquals(contentRight + cornerPx, overhangRight, 0f)
            // The pose helper agrees with the analytic adjacent edge and strip.
            val pose = revealPoseGeometry(RevealSide.START, f, screenWidth, screenHeight, drawerWidth, cornerPx, ltr = true)
            assertNear(foregroundLeft, pose.pageLeft, 1e-2f, "f=$f pageLeft")
            assertNear(overhangRight, pose.stripRight, 1e-2f, "f=$f stripRight")
        }
    }

    @Test
    fun `end reveal corner strip meets the panel content and covers its cut-out at 40 percent`() {
        val panelWidth = outlineWidth
        for (i in 0..1000) {
            val f = i / 1000f
            val scale = revealForegroundScale(f)
            // LTR END: foreground slides left by panelWidth * f; the panel retreats
            // 1:1 in the opposite direction, so its inner edge stays attached.
            val foregroundRight = screenWidth - panelWidth * f
            val cutoutLeft = foregroundRight - scale * cornerPx
            val contentLeft = screenWidth - panelWidth + panelWidth * (1f - f)
            assertEquals("f=$f panel content must meet the page edge", foregroundRight, contentLeft, 1e-2f)
            // RevealScaffold's end strip sits one corner to the left of the panel content
            // and travels with it.
            val stripLeft = contentLeft - cornerPx
            val stripRight = contentLeft
            // The page's cut-out is [cutoutLeft, foregroundRight]; panel content covers
            // [contentLeft, W], the strip covers [contentLeft - c, contentLeft].
            assertTrue("f=$f contentLeft=$contentLeft foregroundRight=$foregroundRight", contentLeft <= foregroundRight + 1e-2f)
            assertTrue("f=$f stripLeft=$stripLeft cutoutLeft=$cutoutLeft", stripLeft <= cutoutLeft + 1e-2f)
            assertEquals("strip ends where the panel content begins", contentLeft, stripRight, 1e-3f)
            assertTrue("f=$f contentLeft=$contentLeft cutoutLeft=$cutoutLeft", contentLeft <= cutoutLeft + scale * cornerPx + 1e-2f)
            // Pose helper agrees with the analytic strip and adjacent (right) edge.
            val pose = revealPoseGeometry(RevealSide.END, f, screenWidth, screenHeight, panelWidth, cornerPx, ltr = true)
            assertNear(stripLeft, pose.stripLeft, 1e-2f, "f=$f stripLeft")
            assertNear(foregroundRight, pose.pageRight, 1e-2f, "f=$f pageRight")
        }
    }

    @Test
    fun `rtl is the mirror image so the same overhang covers the right corner cut-out`() {
        for (i in 0..1000) {
            val f = i / 1000f
            val scale = revealForegroundScale(f)
            // RTL START: foreground slides left, cut-out on its right corners.
            val foregroundRight = screenWidth - drawerWidth * f
            val cutoutLeft = foregroundRight - scale * cornerPx
            // START underlay is pinned to the right and retreats 1:1 with the page.
            val contentLeft = screenWidth - drawerWidth + drawerWidth * (1f - f)
            assertEquals("f=$f drawer content must meet the page edge", foregroundRight, contentLeft, 1e-2f)
            val stripLeft = contentLeft - cornerPx
            assertTrue("f=$f stripLeft=$stripLeft cutoutLeft=$cutoutLeft", stripLeft <= cutoutLeft + 1e-2f)
            assertTrue(contentLeft <= foregroundRight + 1e-2f)
            // The pose helper mirrors the same geometry.
            val pose = revealPoseGeometry(RevealSide.START, f, screenWidth, screenHeight, drawerWidth, cornerPx, ltr = false)
            assertNear(foregroundRight, pose.pageRight, 1e-2f, "f=$f rtl pageRight")
            assertNear(stripLeft, pose.stripLeft, 1e-2f, "f=$f rtl stripLeft")
        }
    }

    // ── right outline width ─────────────────────────────────────────────────────────

    @Test
    fun `conversation outline defaults to 40 percent and is wider than the old 36 percent`() {
        assertNear(.40f, RevealEndFraction, 1e-6f)
        assertTrue("should be a slight widening, not a redesign", RevealEndFraction in .38f..0.42f)
        assertTrue(RevealEndFraction > .36f)
        val oldWidth = screenWidth * .36f
        val newWidth = screenWidth * RevealEndFraction
        assertNear(screenWidth * .04f, newWidth - oldWidth, 1e-3f)
        // START drawer width is untouched by the outline change.
        assertEquals(1032f * .78f, drawerWidth, 0f)
        // The default end width is what RevealScaffold's endPart() falls back to; the
        // outline content and the corner strip both use it (see the END coverage test).
        val pose = revealPoseGeometry(RevealSide.END, 1f, screenWidth, screenHeight, newWidth, cornerPx, ltr = true)
        assertNear(screenWidth - newWidth, pose.pageRight, 1e-2f)
        assertNear(newWidth, screenWidth - pose.stripRight, 1e-2f)
    }

    // ── rubber band, release rules, settle spring ───────────────────────────────────

    @Test
    fun `rubber band is identity inside the range and resists plus caps overdrag`() {
        for (f in listOf(0f, .1f, .25f, .5f, .78f, .99f, 1f)) {
            assertEquals("f=$f", f, revealRubberBand(f), 0f)
        }
        // Small excess follows ~30% of finger travel: 0.08*tanh(0.3*0.05/0.08) ≈ 0.0148.
        val small = revealRubberBand(1.05f) - 1f
        assertNear(.08f * kotlin.math.tanh(.3f * .05f / .08f), small, 1e-5f)
        assertTrue("first 0.05 overdrag should be a fraction of the finger travel", small in .012f..(.05f * .31f))
        // Negative side mirrors it.
        assertNear(-small, revealRubberBand(-.05f), 1e-5f)

        // Asymptote: never more than the 8% cap, never zero resistance.
        for (excess in listOf(.02f, .08f, .2f, .5f, 1f, 3f, 20f)) {
            val positive = revealRubberBand(1f + excess) - 1f
            val negative = -revealRubberBand(-excess)
            assertTrue("excess=$excess positive=$positive", positive > 0f && positive <= RevealOverscrollLimit + 1e-7f)
            assertNear(positive, negative, 1e-7f)
        }
        assertTrue(RevealOverscrollResistance in .25f..0.35f)
        assertTrue(RevealOverscrollLimit in .06f..0.10f)

        // Continuous at both rest points and monotonic everywhere.
        assertTrue(abs(revealRubberBand(1e-4f) - 1e-4f) < 1e-6f)
        assertTrue(abs(revealRubberBand(1f + 1e-4f) - 1f) < 1e-4f)
        var previous = -Float.MAX_VALUE
        var raw = -3f
        while (raw <= 4f) {
            val visual = revealRubberBand(raw)
            assertTrue("raw=$raw visual=$visual prev=$previous", visual >= previous - 1e-6f)
            assertTrue("raw=$raw", visual in -RevealOverscrollLimit..(1f + RevealOverscrollLimit))
            previous = visual
            raw += .001f
        }
    }

    @Test
    fun `rubber band inverse round-trips so a regrab continues from the frame on screen`() {
        // The inverse recovers raw travel exactly while the overshoot is below the
        // asymptote; beyond it the visual saturates and raw travel is intentionally lost.
        val raws = listOf(-1.3f, -1.2f, -1f, -.4f, -.05f, 0f, .3f, .78f, 1f, 1.0001f, 1.05f, 1.3f, 1.6f, 2f, 2.3f)
        for (raw in raws) {
            val visual = revealRubberBand(raw)
            assertNear(raw, revealRubberBandInverse(visual), abs(raw) * .01f + 1e-3f, "raw=$raw visual=$visual")
        }
        // Even a saturated overdrag still round-trips forward: the clamped inverse maps
        // back to the same visual fraction.
        for (raw in listOf(-6f, -2.5f, 2.5f, 6f)) {
            assertNear(revealRubberBand(raw), revealRubberBand(revealRubberBandInverse(revealRubberBand(raw))), 2e-4f, "raw=$raw")
        }
        // Forward round trip on the visual side: regrabbing an overscrolled frame maps
        // to a raw drag base whose rubber band lands on exactly the same fraction.
        for (f in listOf(0f, .5f, 1f, 1.001f, 1.02f, 1.05f, 1.079f, -.02f, -.079f)) {
            val raw = revealRubberBandInverse(f)
            assertTrue("f=$f raw=$raw", raw.isFinite())
            assertNear(f, revealRubberBand(raw), 2e-4f, "f=$f raw=$raw")
        }
        // The inverse of the 8% asymptote is large but finite (clamped).
        assertTrue(revealRubberBandInverse(1f + RevealOverscrollLimit).isFinite())
        assertEquals(0f, revealRubberBandInverse(Float.NaN), 0f)
    }

    @Test
    fun `release uses a quarter open threshold, an eager close threshold, fling override and cancel rule`() {
        val fling = 2100f
        // Opening from closed: .25 of the drawer width when the release is not a fling.
        assertFalse(revealReleaseOpen(.24f, 0f, fling, released = true, initialOpen = false))
        assertTrue(revealReleaseOpen(.25f, 0f, fling, released = true, initialOpen = false))
        // Closing from open: judge how far the finger pulled away from open.
        // A small 18% pull commits closed; a 16% nudge returns to open.
        assertFalse(revealReleaseOpen(.82f, 0f, fling, released = true, initialOpen = true))
        assertTrue(revealReleaseOpen(.84f, 0f, fling, released = true, initialOpen = true))
        assertFalse(revealReleaseOpen(.6f, 0f, fling, released = true, initialOpen = true))
        // Fling wins over the fraction and is decided by direction (>= threshold).
        assertTrue(revealReleaseOpen(.10f, fling, fling, released = true, initialOpen = false))
        assertTrue(revealReleaseOpen(.10f, fling * 2f, fling, released = true, initialOpen = false))
        assertFalse(revealReleaseOpen(.90f, -fling, fling, released = true, initialOpen = true))
        assertFalse(revealReleaseOpen(.10f, fling - 1f, fling, released = true, initialOpen = false))
        // Overscrolled releases follow the same threshold on the saturated value:
        // past fully open opens, pulled below closed closes.
        assertTrue(revealReleaseOpen(1.07f, 0f, fling, released = true, initialOpen = false))
        assertFalse(revealReleaseOpen(-.07f, 0f, fling, released = true, initialOpen = true))
        // A cancelled gesture returns to the state it started from, whatever the fraction.
        assertTrue(revealReleaseOpen(0f, 0f, fling, released = false, initialOpen = true))
        assertFalse(revealReleaseOpen(1f, 0f, fling, released = false, initialOpen = false))
        assertTrue(revealReleaseOpen(1.07f, -9999f, fling, released = false, initialOpen = true))
        assertEquals(.25f, RevealOpenThreshold, 0f)
        assertEquals(.18f, RevealCloseThreshold, 0f)
        // main-like 400dp/s fling threshold, not the old sluggish 800dp/s.
        assertEquals(400.dp, RevealFlingThreshold)
    }

    @Test
    fun `settle is critically damped unless the release was a manual overscroll`() {
        // Ordinary releases must land without any closing/opening rebound.
        assertTrue("ordinary settle must not overshoot", RevealSettleDamping >= 1f)
        // Only a release that starts outside [0,1] keeps the soft spring so the
        // manual rubber-band overscroll visibly rebounds.
        assertTrue("overscroll rebound must be in the requested 0.72-0.82 band", RevealOverscrollReboundDamping in .72f..0.82f)
        assertTrue(RevealOverscrollReboundDamping < 1f)
        assertEquals(400f, RevealSettleStiffness, 0f)
        // First overshoot of a unit step: exp(-pi*zeta/sqrt(1-zeta^2)).
        val zeta = RevealOverscrollReboundDamping
        val overshoot = (-Math.PI * zeta / kotlin.math.sqrt(1f - zeta * zeta)).toFloat().let { Math.E.toFloat().pow(it) }
        assertTrue("overshoot=$overshoot", overshoot in .01f..05f)
    }

    // ── corner strip mask: only the rounded cut-outs may show the strip ─────────────

    @Test
    fun `strip mask covers exactly the strip outside the page box`() {
        val fractions = listOf(-.075f, 0f, .05f, .25f, .5f, .75f, .9f, .99f, 1f, 1.03f, 1.075f)
        val eps = .75f
        for (side in RevealSide.values()) {
            for (ltr in listOf(true, false)) {
                val width = if (side == RevealSide.START) drawerWidth else outlineWidth
                for (f in fractions) {
                    val pose = revealPoseGeometry(side, f, screenWidth, screenHeight, width, cornerPx, ltr)
                    val rects = revealStripMaskRects(pose, screenHeight)
                    val label = "side=$side ltr=$ltr f=$f pose=$pose"
                    // No mask rectangle may intrude into the page's bounding box (that is
                    // where the rounded corners reveal the strip).
                    for (rect in rects) {
                        assertTrue("$label rect=$rect", rect.right > rect.left && rect.bottom > rect.top)
                        assertTrue("$label rect=$rect", rect.left >= pose.stripLeft - eps && rect.right <= pose.stripRight + eps)
                        assertTrue("$label rect=$rect", rect.top >= -eps && rect.bottom <= screenHeight + eps)
                        val overlapsPage = rect.left < pose.pageRight - eps && rect.right > pose.pageLeft + eps &&
                            rect.top < pose.pageBottom - eps && rect.bottom > pose.pageTop + eps
                        assertFalse("$label rect=$rect must stay outside page box", overlapsPage)
                    }
                    // Point sampling: every strip sample outside the page box is masked,
                    // every strip sample inside it is left for the corner cut-outs.
                    for (ix in 0..8) {
                        for (iy in 0..60) {
                            val x = pose.stripLeft + (pose.stripRight - pose.stripLeft) * ix / 8f
                            val y = screenHeight * iy / 60f
                            // Points sitting on the page boundary are legitimately both
                            // "inside" and "at the edge of a mask rect"; only test samples
                            // clearly on one side of it.
                            if (abs(x - pose.pageLeft) < 2f || abs(x - pose.pageRight) < 2f ||
                                abs(y - pose.pageTop) < 2f || abs(y - pose.pageBottom) < 2f
                            ) continue
                            val insidePage = x > pose.pageLeft && x < pose.pageRight &&
                                y > pose.pageTop && y < pose.pageBottom
                            val masked = rects.any { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom }
                            assertTrue("$label x=$x y=$y insidePage=$insidePage masked=$masked", masked != insidePage)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `at full reveal there are no top or bottom masks and all rounded corners stay unmasked`() {
        val pose = revealPoseGeometry(RevealSide.START, 1f, screenWidth, screenHeight, drawerWidth, cornerPx, ltr = true)
        val rects = revealStripMaskRects(pose, screenHeight)
        // Full-height page (Round 11): no vertical gap, so no strip mask bands.
        assertTrue("no vertical bands: $rects", rects.isEmpty())
        // All four rounded corners live inside [pageTop, pageBottom], so all four cut-outs
        // stay unmasked and the strip still fills them.
        val topCorner = pose.pageLeft + 2f to pose.pageTop + 2f
        val bottomCorner = pose.pageLeft + 2f to pose.pageBottom - 2f
        val topRightCorner = pose.pageRight - 2f to pose.pageTop + 2f
        val bottomRightCorner = pose.pageRight - 2f to pose.pageBottom - 2f
        for ((x, y) in listOf(topCorner, bottomCorner, topRightCorner, bottomRightCorner)) {
            assertFalse("corner ($x,$y) must not be masked", rects.any { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom })
        }
    }

    @Test
    fun `full-height reveal has no page band rects at any fraction side or direction`() {
        for (side in RevealSide.values()) {
            for (ltr in listOf(true, false)) {
                val width = if (side == RevealSide.START) drawerWidth else outlineWidth
                for (f in listOf(0f, .05f, .25f, .5f, .75f, .9f, .99f, 1f, 1.03f, 1.075f)) {
                    val pose = revealPoseGeometry(side, f, screenWidth, screenHeight, width, cornerPx, ltr)
                    val rects = revealPageBandRects(pose, screenWidth, screenHeight)
                    val label = "side=$side ltr=$ltr f=$f"
                    assertTrue("$label bands must be empty: $rects", rects.isEmpty())
                }
            }
        }
    }

    // ── RevealState: rubber band integration + spring convergence ───────────────────

    /** Deterministic Compose frame clock so `Animatable` can run in a plain JVM test. */
    private class FakeFrameClock : MonotonicFrameClock {
        private var frame = CompletableDeferred<Long>()

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(frame.await())

        fun advance(nanos: Long) {
            val current = frame
            frame = CompletableDeferred()
            current.complete(nanos)
        }
    }

    /** Drives [frames] 16ms frames and returns the visual fraction observed after each. */
    private suspend fun RevealState.settleSamples(clock: FakeFrameClock, frames: Int): List<Float> {
        val samples = ArrayList<Float>(frames)
        var time = 0L
        repeat(frames) {
            clock.advance(time)
            time += 16_000_000L
            yield()
            samples += fraction
        }
        return samples
    }

    @Test
    fun `drag overdrag is rubber-banded and unwinds without hysteresis`() = runBlocking {
        val clock = FakeFrameClock()
        val scope = CoroutineScope(coroutineContext + clock + Job())
        val state = RevealState(scope)

        state.drag(RevealSide.START, .4f)
        assertEquals(.4f, state.fraction, 0f)
        assertEquals(.4f, state.dragFraction, 0f)

        // Drag past fully open: the visual fraction saturates, the raw base keeps the
        // finger travel so the state does not memorise the resisted value.
        state.drag(RevealSide.START, 1.6f)
        val overdragged = state.fraction
        assertTrue("overdragged=$overdragged", overdragged > 1f && overdragged < 1f + RevealOverscrollLimit)
        assertEquals(1.6f, state.dragFraction, 0f)
        assertEquals(revealRubberBand(1.6f), overdragged, 0f)

        // Moving the finger back a little reduces the visual overshoot immediately
        // (a resisted-value state would have stayed stuck or jumped).
        state.drag(RevealSide.START, 1.4f)
        assertTrue(state.fraction < overdragged && state.fraction > 1f)
        assertEquals(revealRubberBand(1.4f), state.fraction, 0f)
        // Crossing back inside the range lands on the exact finger fraction.
        state.drag(RevealSide.START, .95f)
        assertEquals(.95f, state.fraction, 0f)

        // Closing side: pulling below 0 is resisted and capped, never past -8%.
        state.drag(RevealSide.END, -.2f)
        assertTrue(state.fraction < 0f && state.fraction > -RevealOverscrollLimit)
        state.drag(RevealSide.END, -.4f)
        assertTrue(state.fraction < 0f && state.fraction > -RevealOverscrollLimit)
        state.drag(RevealSide.END, .1f)
        assertEquals(.1f, state.fraction, 0f)
    }

    @Test
    fun `opening release settles to 1 without bouncing and leaves no fraction leak`() = runBlocking {
        val clock = FakeFrameClock()
        val state = RevealState(CoroutineScope(coroutineContext + clock + Job()))
        state.drag(RevealSide.START, .3f)
        state.settle(RevealSide.START, open = true)

        val samples = state.settleSamples(clock, 240)
        val peak = samples.max()
        // Ordinary release uses the critically damped spring: no bounce past 1.
        assertTrue("opening must not overshoot past 1, peak=$peak, samples=${samples.take(24)}", peak <= 1f + 1e-3f)
        assertTrue("opening must reach 1, peak=$peak", peak >= 1f - 1e-3f)
        assertTrue("opening approach must not bounce", samples.zipWithNext().all { (a, b) -> b >= a - 1e-4f })
        // Exact landing: not 0.999, not 1.0001.
        assertEquals(1f, state.fraction, 0f)
        assertEquals(1f, samples.last(), 0f)
        assertEquals(RevealSide.START, state.side)
        assertEquals(RevealSide.START, state.target)
        // The hidden drag base is reset with the settled value; a regrab starts at 1.0.
        assertEquals(1f, state.dragFraction, 0f)
        assertTrue(state.active)
        // Scrim tracks the same spring frame-for-frame: starts at 0.2*0.3 = 0.06,
        // only grows towards 0.40, saturates at 0.40 during the overshoot, ends at 0.40.
        // The page itself stays fully opaque throughout.
        assertTrue("page alpha must stay 1 through the spring", samples.all { revealForegroundAlpha(it) == 1f })
        val scrims = samples.map(::revealForegroundScrimAlpha)
        assertEquals("scrim must follow the starting fraction", .40f * .3f, scrims.first(), 1e-5f)
        assertTrue("scrim stays within [0, 0.4]: ${scrims.min()}..${scrims.max()}", scrims.all { it in 0f..(.40f + 1e-6f) })
        assertTrue("scrim must follow the opening spring without a separate animation", scrims.zipWithNext().all { (a, b) -> b >= a - 1e-6f })
        assertEquals(.40f, scrims.last(), 0f)
        assertEquals(.40f, revealForegroundScrimAlpha(state.fraction), 0f)
        // Further frames do not creep.
        val after = state.settleSamples(clock, 10)
        assertTrue(after.all { it == 1f })
    }

    @Test
    fun `releasing an overdragged open springs back to exactly 1`() = runBlocking {
        val clock = FakeFrameClock()
        val state = RevealState(CoroutineScope(coroutineContext + clock + Job()))
        state.drag(RevealSide.START, 1.7f)
        val released = state.fraction
        assertTrue("released=$released", released > 1f && released < 1f + RevealOverscrollLimit)
        // Scrim is clamped on overscroll: already 0.40 before the spring starts; page alpha 1.
        assertEquals(.40f, revealForegroundScrimAlpha(released), 0f)
        assertEquals(1f, revealForegroundAlpha(released), 0f)

        state.settle(RevealSide.START, open = true)
        val samples = state.settleSamples(clock, 240)
        // Manual overscroll keeps the under-damped rebound: it returns from beyond
        // 1, dips slightly below 1, then lands on 1; it never leaves the 8% band.
        assertTrue("must start from the overdragged frame", samples.first() <= released + 1e-5f)
        assertTrue(samples.all { it <= released + 1e-5f && it >= 1f - RevealOverscrollLimit })
        assertTrue("manual overscroll must rebound past 1, min=${samples.min()}", samples.min() < 1f - 1e-4f)
        assertEquals("must snap exactly to 1", 1f, state.fraction, 0f)
        assertEquals(1f, samples.last(), 0f)
        assertEquals(1f, state.dragFraction, 0f)
        assertEquals(RevealSide.START, state.target)
        assertEquals(.40f, revealForegroundScrimAlpha(state.fraction), 0f)
    }

    @Test
    fun `closing release lands on 0 without bouncing then clears the side`() = runBlocking {
        val clock = FakeFrameClock()
        val state = RevealState(CoroutineScope(coroutineContext + clock + Job()))
        state.drag(RevealSide.END, .7f)
        state.settle(RevealSide.END, open = false)

        val samples = state.settleSamples(clock, 240)
        val min = samples.min()
        // Ordinary release: no closing rebound past 0.
        assertTrue("closing must not rebound below 0, min=$min, samples=${samples.take(28)}", min >= -1e-4f)
        assertTrue("closing must approach 0 without stopping short", samples.max() <= .7f + 1e-4f)
        assertTrue("closing approach must not bounce", samples.zipWithNext().all { (a, b) -> b <= a + 1e-4f })
        // Exact landing and cleanup: no leaked fraction or side.
        assertEquals(0f, state.fraction, 0f)
        assertEquals(0f, samples.last(), 0f)
        assertEquals(0f, state.dragFraction, 0f)
        assertFalse(state.active)
        assertNull(state.side)
        assertNull(state.target)
        // Scrim follows the closing spring back to 0 (never outside [0, .20]); the page
        // itself stays alpha 1 and the scrim is 0 once closed and the side is cleared.
        val scrims = samples.map(::revealForegroundScrimAlpha)
        assertTrue("scrim stays within [0, 0.4]: ${scrims.min()}..${scrims.max()}", scrims.all { it in 0f..(.40f + 1e-6f) })
        assertTrue("scrim must follow the closing spring without a separate animation", scrims.zipWithNext().all { (a, b) -> b <= a + 1e-6f })
        assertEquals(0f, scrims.last(), 0f)
        assertEquals(0f, revealForegroundScrimAlpha(state.fraction), 0f)
        assertEquals(1f, revealForegroundAlpha(state.fraction), 0f)
        // After the side is cleared the visual transform reads fraction only through
        // the side-guard in RevealScaffold; state.fraction itself is exactly 0.
        assertEquals(0f, state.fraction, 0f)

        // Manual overscroll (pulled past the closed end) keeps the soft rebound:
        // releasing it bounces back through 0 and lands exactly.
        val manualClock = FakeFrameClock()
        val manual = RevealState(CoroutineScope(coroutineContext + manualClock + Job()))
        manual.drag(RevealSide.END, -.4f)
        val pulled = manual.fraction
        assertTrue("pulled=$pulled", pulled < 0f)
        manual.settle(RevealSide.END, open = false)
        val rebound = manual.settleSamples(manualClock, 240)
        assertTrue("manual overscroll rebound must move back toward 0", rebound.first() <= pulled + 1e-5f)
        assertTrue("manual overscroll must bounce past 0, max=${rebound.max()}", rebound.max() > 1e-4f)
        assertTrue(rebound.all { it in -RevealOverscrollLimit - 1e-3f..RevealOverscrollLimit + 1e-3f })
        assertEquals(0f, manual.fraction, 0f)
        assertFalse(manual.active)
    }

    @Test
    fun `cancelled drag settles back to the starting state and reset clears everything`() = runBlocking {
        val clock = FakeFrameClock()
        val state = RevealState(CoroutineScope(coroutineContext + clock + Job()))

        // Opened, then dragged closed past 0; the gesture is cancelled → returns to open.
        state.drag(RevealSide.START, 1f)
        state.settle(RevealSide.START, open = true)
        state.settleSamples(clock, 240)
        assertEquals(1f, state.fraction, 0f)
        state.drag(RevealSide.START, -.3f)
        assertTrue(state.fraction < 0f)
        val openCancelled = revealReleaseOpen(state.fraction, 0f, 2100f, released = false, initialOpen = true)
        assertTrue(openCancelled)
        state.settle(RevealSide.START, openCancelled)
        state.settleSamples(clock, 240)
        assertEquals(1f, state.fraction, 0f)
        assertEquals(RevealSide.START, state.side)

        // Forced reset (another page covers the chat) drops the side and both fractions.
        state.reset()
        assertFalse(state.active)
        assertNull(state.side)
        assertNull(state.target)
        assertEquals(0f, state.fraction, 0f)
        assertEquals(0f, state.dragFraction, 0f)

        // Dragging after reset starts from zero, not from a stale overscroll base.
        state.drag(RevealSide.END, .5f)
        assertEquals(.5f, state.fraction, 0f)
        assertEquals(.5f, state.dragFraction, 0f)
    }

    @Test
    fun `re-grabbing a rebounding settle continues from the frame on screen`() = runBlocking {
        val clock = FakeFrameClock()
        val state = RevealState(CoroutineScope(coroutineContext + clock + Job()))
        state.drag(RevealSide.START, 1.7f)
        state.settle(RevealSide.START, open = true)
        // Run only a few frames so the spring is still in flight (likely still > 1).
        val samples = state.settleSamples(clock, 6)
        val mid = state.fraction
        assertTrue("mid=$mid samples=$samples", mid > 1f)
        // New grab: the drag base is the inverse-band raw position of the frame on
        // screen, so a zero-distance drag reproduces the same visual fraction.
        assertEquals(revealRubberBand(state.dragFraction), mid, 1e-3f)
        state.drag(RevealSide.START, state.dragFraction)
        assertEquals(mid, state.fraction, 1e-3f)
        // And the motion job was cancelled by the drag: no spring frames resume it.
        val after = state.settleSamples(clock, 30)
        assertTrue(after.all { abs(it - mid) <= 1e-4f })
    }

    // ── tablet / wide-screen END overlay (task-26) ─────────────────────────────────

    @Test
    fun `END becomes an overlay from 600dp window width and phones keep the reveal`() {
        assertEquals(600, RevealOverlayEndMinWidthDp)
        // Phones and narrow windows: END keeps the .90/.80/centered-shrink reveal motion.
        for (w in listOf(320, 360, 393, 411, 480, 599)) {
            assertFalse("window=${w}dp should keep the phone reveal", revealEndOverlayForWindowWidth(w))
        }
        // Tablets / wide windows: END is an overlay above a stationary chat page.
        for (w in listOf(600, 601, 720, 800, 1024, 1280, 1600)) {
            assertTrue("window=${w}dp should use the END overlay", revealEndOverlayForWindowWidth(w))
        }
    }

    @Test
    fun `tablet END keeps the chat page completely stationary at every fraction`() {
        // The user requirement: on tablets the chat page does not move at all while the
        // right-hand outline slides in above it — no scale, no alpha drop, no translation,
        // no rounded clip/hairline/shadow (all of those belong to the phone reveal only).
        for (f in listOf(-.075f, 0f, .1f, .25f, .5f, .75f, .9f, .99f, 1f, 1.03f, 1.075f)) {
            for (ltr in listOf(true, false)) {
                val motion = revealPageMotion(RevealSide.END, f, endOverlay = true)
                assertFalse("f=$f must not transform the page", motion.transforms)
                assertEquals("f=$f", 0f, motion.fraction, 0f)
                assertEquals("f=$f scale must be 1", 1f, motion.scale, 0f)
                assertEquals("f=$f alpha must be 1", 1f, motion.alpha, 0f)
                assertEquals("f=$f scrim must be off", 0f, motion.scrimAlpha, 0f)
                // No horizontal travel in either direction, whatever the overscroll.
                assertEquals(
                    "ltr=$ltr f=$f translationX",
                    0f,
                    revealPageTranslationXPx(RevealSide.END, f, endOverlay = true, paneWidthPx = screenWidth, startFraction = .78f, endFraction = RevealEndFraction, ltr = ltr),
                    0f,
                )
            }
        }
        // No active side is identity as well (a lingering fraction can never move the page).
        val none = revealPageMotion(null, .6f, endOverlay = true)
        assertFalse(none.transforms)
        assertEquals(1f, none.scale, 0f)
        assertEquals(1f, none.alpha, 0f)
        assertEquals(0f, none.scrimAlpha, 0f)
        assertEquals(0f, revealPageTranslationXPx(null, .6f, true, screenWidth, .78f, RevealEndFraction, true), 0f)
    }

    @Test
    fun `phone END still uses the reveal motion and tablet START keeps it too`() {
        // Phone END (endOverlay = false): scale 1→.90, alpha stays 1, overlay scrim 0→.20,
        // page slides towards the start by endFraction × width. scale/scrim use the clamped
        // p = clamp(fraction, 0, 1) (so f = 1.05 is already at 90% / 40% scrim), while
        // translation uses the raw fraction so overscroll still travels past fully open.
        for (f in listOf(.25f, .5f, .75f, 1f, 1.05f)) {
            val p = revealTransformProgress(f)
            assertEquals("f=$f p", f.coerceIn(0f, 1f), p, 0f)
            val motion = revealPageMotion(RevealSide.END, f, endOverlay = false)
            assertTrue("phone END must still transform", motion.transforms)
            assertEquals("full-height page keeps scale 1", 1f, motion.scale, 0f)
            assertEquals("foreground alpha must stay 1", 1f, motion.alpha, 0f)
            assertEquals(.40f * p, motion.scrimAlpha, 1e-6f)
            assertEquals(
                "LTR phone END slides left",
                -screenWidth * RevealEndFraction * f,
                revealPageTranslationXPx(RevealSide.END, f, false, screenWidth, .78f, RevealEndFraction, ltr = true),
                1e-2f,
            )
            assertEquals(
                "RTL phone END slides right",
                screenWidth * RevealEndFraction * f,
                revealPageTranslationXPx(RevealSide.END, f, false, screenWidth, .78f, RevealEndFraction, ltr = false),
                1e-2f,
            )
        }
        // START (phone and tablet) is never affected by the endOverlay flag.
        for (endOverlay in listOf(true, false)) {
            for (f in listOf(.25f, .5f, 1f)) {
                val motion = revealPageMotion(RevealSide.START, f, endOverlay)
                assertTrue("START must transform (endOverlay=$endOverlay)", motion.transforms)
                assertEquals("full-height page keeps scale 1", 1f, motion.scale, 0f)
                assertEquals("foreground alpha must stay 1", 1f, motion.alpha, 0f)
                assertEquals(.40f * f, motion.scrimAlpha, 1e-6f)
                assertEquals(
                    screenWidth * .78f * f,
                    revealPageTranslationXPx(RevealSide.START, f, endOverlay, screenWidth, .78f, RevealEndFraction, ltr = true),
                    1e-2f,
                )
                assertEquals(
                    -screenWidth * .78f * f,
                    revealPageTranslationXPx(RevealSide.START, f, endOverlay, screenWidth, .78f, RevealEndFraction, ltr = false),
                    1e-2f,
                )
            }
        }
        // The transform matrix.
        assertTrue(revealTransformsPage(RevealSide.START, endOverlay = true))
        assertTrue(revealTransformsPage(RevealSide.START, endOverlay = false))
        assertTrue(revealTransformsPage(RevealSide.END, endOverlay = false))
        assertFalse(revealTransformsPage(RevealSide.END, endOverlay = true))
        assertFalse(revealTransformsPage(null, endOverlay = true))
        assertFalse(revealTransformsPage(null, endOverlay = false))
    }

    @Test
    fun `tablet END panel slides in from the end edge and rests flush at fully open`() {
        val pane = screenWidth
        val panel = pane * RevealEndFraction
        // LTR: rest = [W - panel, W]; closed = [W, W + panel] (entirely outside the pane).
        val restLtr = revealEndOverlayGeometry(1f, pane, RevealEndFraction, ltr = true)
        assertEquals(panel, restLtr.panelWidth, 1e-3f)
        assertEquals(pane - panel, restLtr.restingLeft, 1e-3f)
        assertEquals(pane - panel, restLtr.panelLeft, 1e-3f)
        assertEquals(pane, restLtr.panelRight, 1e-3f)
        val closedLtr = revealEndOverlayGeometry(0f, pane, RevealEndFraction, ltr = true)
        assertEquals(pane, closedLtr.panelLeft, 1e-3f)
        assertEquals(pane + panel, closedLtr.panelRight, 1e-3f)
        assertTrue("closed panel must be fully outside the pane", closedLtr.panelLeft >= closedLtr.paneRight - 1e-3f)
        val halfLtr = revealEndOverlayGeometry(.5f, pane, RevealEndFraction, ltr = true)
        assertEquals(pane - panel + panel * .5f, halfLtr.panelLeft, 1e-3f)
        assertEquals(pane + panel * .5f, halfLtr.panelRight, 1e-3f)

        // RTL mirrors: rest = [0, panel]; closed = [-panel, 0].
        val restRtl = revealEndOverlayGeometry(1f, pane, RevealEndFraction, ltr = false)
        assertEquals(0f, restRtl.restingLeft, 0f)
        assertEquals(0f, restRtl.panelLeft, 0f)
        assertEquals(panel, restRtl.panelRight, 1e-3f)
        val closedRtl = revealEndOverlayGeometry(0f, pane, RevealEndFraction, ltr = false)
        assertEquals(-panel, closedRtl.panelLeft, 1e-3f)
        assertEquals(0f, closedRtl.panelRight, 0f)
        assertEquals(-panel * .5f, revealEndOverlayGeometry(.5f, pane, RevealEndFraction, ltr = false).panelLeft, 1e-3f)

        // Overscroll is clamped in the overlay visual: past fully open the panel stays flush
        // with the edge (no gap opens at the screen edge); below closed it stays offscreen.
        val over = revealEndOverlayGeometry(1.075f, pane, RevealEndFraction, ltr = true)
        assertEquals(restLtr.panelLeft, over.panelLeft, 1e-3f)
        assertEquals(restLtr.panelRight, over.panelRight, 1e-3f)
        val under = revealEndOverlayGeometry(-.075f, pane, RevealEndFraction, ltr = true)
        assertEquals(closedLtr.panelLeft, under.panelLeft, 1e-3f)
        assertEquals(over.panelRight, revealEndOverlayGeometry(1.3f, pane, RevealEndFraction, ltr = true).panelRight, 1e-3f)

        // Monotonic slide across [0,1]: closed starts fully outside the pane, the panel's
        // trailing edge sits (1 − f)·panelWidth past the pane's end edge during the slide and
        // is flush only at fully open (f = 1). No gap ever opens between the panel and the edge.
        var previousLeft = Float.MAX_VALUE
        for (i in 0..1000) {
            val f = i / 1000f
            val g = revealEndOverlayGeometry(f, pane, RevealEndFraction, ltr = true)
            assertTrue("f=$f left=${g.panelLeft}", g.panelLeft <= previousLeft + 1e-3f)
            assertEquals("f=$f trailing edge", pane + (1f - f) * panel, g.panelRight, 1e-2f)
            assertTrue("f=$f must never leave a gap at the edge", g.panelRight >= pane - 1e-2f)
            assertEquals("f=$f left edge", pane - panel + (1f - f) * panel, g.panelLeft, 1e-2f)
            assertTrue(g.panelWidth in (panel - 1e-3f)..(panel + 1e-3f))
            previousLeft = g.panelLeft
        }

        // Width scales with the pane (same endFraction rule as phones): 1280dp chat pane →
        // 512dp / 1024px panel; 800dp portrait pane → 320dp / 640px panel (density 2).
        val wide = revealEndOverlayGeometry(1f, 1280f * 2f, RevealEndFraction, ltr = true)
        assertEquals(1280f * 2f * RevealEndFraction, wide.panelWidth, 1e-2f)
        assertEquals(1280f * 2f, wide.panelRight, 1e-2f)
        assertEquals(640f, revealEndOverlayGeometry(1f, 800f * 2f, RevealEndFraction, ltr = true).panelWidth, 1f)
        // Odd pane widths never produce a negative "resting" panel or one wider than the pane.
        for (w in listOf(100f, 333f, 1032f, 2049f, 2560f)) {
            val g = revealEndOverlayGeometry(1f, w, RevealEndFraction, ltr = true)
            assertTrue(g.panelLeft >= -1e-3f && g.panelRight <= w + 1e-3f && g.panelWidth <= w + 1e-3f)
        }
    }

    @Test
    fun `END overlay scrim covers only the chat pane and fades with the drag`() {
        val pane = screenWidth
        for (ltr in listOf(true, false)) {
            for (f in listOf(-.075f, 0f, .25f, .5f, .75f, 1f, 1.075f)) {
                val g = revealEndOverlayGeometry(f, pane, RevealEndFraction, ltr)
                // The scrim spans exactly the chat pane [0, pane]. The persistent left sidebar
                // and the shared wallpaper slice behind it live outside this scaffold
                // (RootWideSidebarContent), so nothing here can paint over them; on tablets in
                // the narrow layout the pane is the whole window and there is no sidebar.
                assertEquals(0f, g.scrimLeft, 0f)
                assertEquals(pane, g.scrimRight, 0f)
                assertEquals(0f, g.paneLeft, 0f)
                assertEquals(pane, g.paneRight, 0f)
                // At rest the panel is inside the pane, leaving [0, panelLeft] scrim-visible.
                if (f >= 1f) {
                    assertTrue(g.panelLeft >= g.paneLeft - 1e-3f)
                    assertTrue(g.panelRight <= g.paneRight + 1e-3f)
                }
            }
        }
        // Scrim opacity: 0 closed → 34% fully open, linear in the clamped fraction (frame-locked
        // to the same drag/spring as the panel slide — no separate fade animation).
        assertNear(.34f, RevealEndOverlayScrimStrength, 0f)
        assertEquals(0f, revealEndOverlayScrimAlpha(0f), 0f)
        assertEquals(.17f, revealEndOverlayScrimAlpha(.5f), 1e-6f)
        assertEquals(.34f, revealEndOverlayScrimAlpha(1f), 1e-6f)
        // Clamped on overscroll: never darker than 34%, never fades in below closed.
        assertEquals(.34f, revealEndOverlayScrimAlpha(1.075f), 0f)
        assertEquals(.34f, revealEndOverlayScrimAlpha(3f), 0f)
        assertEquals(0f, revealEndOverlayScrimAlpha(-.075f), 0f)
        assertEquals(0f, revealEndOverlayScrimAlpha(Float.NaN), 0f)
        var previous = 0f
        for (i in 0..1000) {
            val a = revealEndOverlayScrimAlpha(i / 1000f)
            assertTrue("f=${i / 1000f} alpha=$a", a >= previous - 1e-7f && a in 0f..(.34f + 1e-7f))
            previous = a
        }
    }

    @Test
    fun `END overlay is layered above the chat page with rounded leading corners and one shadow`() {
        // Paint order (bottom → top): chat page / hidden underlay (default z = 0) → scrim
        // (RevealEndOverlayScrimZ) → outline panel (RevealEndOverlayPanelZ). The panel is
        // composed after the foreground and carries a higher z, so the outline always covers
        // the stationary chat page and the scrim in turn covers it.
        assertTrue("scrim must sit above the chat page (z=0)", RevealEndOverlayScrimZ > 0f)
        assertTrue("panel must sit above the scrim", RevealEndOverlayPanelZ > RevealEndOverlayScrimZ)
        // Style language matches the sheet: 28dp leading corners, single 12dp shadow.
        assertEquals(RevealCornerRadius, RevealEndOverlayCornerRadius)
        assertEquals(28f, RevealEndOverlayCornerRadius.value, 0f)
        assertEquals(12f, RevealEndOverlayShadow.value, 0f)
        // Only tablet END is stationary; tablet START and phone END keep their transforms.
        assertFalse(revealTransformsPage(RevealSide.END, endOverlay = true))
        assertTrue(revealTransformsPage(RevealSide.START, endOverlay = true))
        assertTrue(revealTransformsPage(RevealSide.END, endOverlay = false))
    }

    @Test
    fun `tablet END drag drags the panel out, and closing by drag or back lands exactly closed`() = runBlocking {
        val clock = FakeFrameClock()
        val state = RevealState(CoroutineScope(coroutineContext + clock + Job()))
        val pane = 1280f * 2f // 2560px
        val panel = pane * RevealEndFraction
        // Drag open from the right edge: half-way the panel is half-way in, scrim at 17%,
        // chat page untouched.
        state.drag(RevealSide.END, .5f)
        assertEquals(.5f, state.fraction, 0f)
        var geometry = revealEndOverlayGeometry(state.fraction, pane, RevealEndFraction, ltr = true)
        assertNear(pane - panel + panel * .5f, geometry.panelLeft, 1e-2f, "half-open left")
        assertFalse(revealPageMotion(RevealSide.END, state.fraction, endOverlay = true).transforms)
        assertEquals(.17f, revealEndOverlayScrimAlpha(state.fraction), 1e-5f)

        // Release → spring open, exact 1; the panel is flush with the pane's end edge and
        // every settled/overshoot frame keeps the page identity.
        state.settle(RevealSide.END, open = true)
        val opening = state.settleSamples(clock, 240)
        assertTrue(opening.all { !revealPageMotion(RevealSide.END, it, endOverlay = true).transforms })
        assertEquals(1f, state.fraction, 0f)
        assertEquals(RevealSide.END, state.target)
        geometry = revealEndOverlayGeometry(state.fraction, pane, RevealEndFraction, ltr = true)
        assertEquals(pane, geometry.panelRight, 1e-2f)
        assertEquals(pane - panel, geometry.panelLeft, 1e-2f)
        assertEquals(.34f, revealEndOverlayScrimAlpha(state.fraction), 0f)

        // Drag the open panel back: grabbing (fraction 1) then pulling to .2 slides the panel
        // mostly out and fades the scrim to 6.8%; releasing below .25 closes it.
        state.drag(RevealSide.END, 1f)
        state.drag(RevealSide.END, .2f)
        assertEquals(.2f, state.fraction, 0f)
        geometry = revealEndOverlayGeometry(state.fraction, pane, RevealEndFraction, ltr = true)
        assertNear(pane - panel + panel * .8f, geometry.panelLeft, 1e-2f, "closing left")
        assertEquals(.34f * .2f, revealEndOverlayScrimAlpha(state.fraction), 1e-5f)
        val staysOpen = revealReleaseOpen(.2f, 0f, 2100f, released = true, initialOpen = true)
        assertFalse("released below the .25 threshold closes", staysOpen)
        state.settle(RevealSide.END, staysOpen)
        val closing = state.settleSamples(clock, 240)
        assertTrue(closing.all { !revealPageMotion(RevealSide.END, it, endOverlay = true).transforms })
        assertEquals(0f, state.fraction, 0f)
        assertEquals(0f, state.dragFraction, 0f)
        assertFalse(state.active)
        assertNull(state.side)
        assertNull(state.target)
        val off = revealEndOverlayGeometry(state.fraction, pane, RevealEndFraction, ltr = true)
        assertEquals(pane, off.panelLeft, 1e-2f)
        assertEquals(pane + panel, off.panelRight, 1e-2f)
        assertEquals(0f, revealEndOverlayScrimAlpha(state.fraction), 0f)

        // Back key / scrim tap both call state::close(); from a fully open spring it slides
        // the panel out and lands exactly closed with the page still untouched.
        state.open(RevealSide.END)
        state.settleSamples(clock, 240)
        assertEquals(1f, state.fraction, 0f)
        assertEquals(RevealSide.END, state.target)
        state.close()
        assertNull(state.target)
        val backClosing = state.settleSamples(clock, 240)
        assertTrue(backClosing.all { !revealPageMotion(RevealSide.END, it, endOverlay = true).transforms })
        assertEquals(0f, state.fraction, 0f)
        assertFalse(state.active)
        assertEquals(pane + panel, revealEndOverlayGeometry(state.fraction, pane, RevealEndFraction, ltr = true).panelRight, 1e-2f)
    }

    @Test
    fun `tablet END overdrag follows the rubber band in state while panel and scrim clamp at the edges`() = runBlocking {
        val clock = FakeFrameClock()
        val state = RevealState(CoroutineScope(coroutineContext + clock + Job()))
        val pane = 2560f
        val panel = pane * RevealEndFraction

        // Pull far past fully open: state rubber-bands to ≤ +8%, but the overlay visual stays
        // flush (the panel cannot reveal more than fully open; no gap appears at the edge).
        state.drag(RevealSide.END, 1.8f)
        val over = state.fraction
        assertTrue("over=$over", over > 1f && over < 1f + RevealOverscrollLimit)
        val atOver = revealEndOverlayGeometry(over, pane, RevealEndFraction, ltr = true)
        val atRest = revealEndOverlayGeometry(1f, pane, RevealEndFraction, ltr = true)
        assertEquals(atRest.panelLeft, atOver.panelLeft, 0f)
        assertEquals(atRest.panelRight, atOver.panelRight, 0f)
        assertEquals(.34f, revealEndOverlayScrimAlpha(over), 0f)
        assertFalse(revealPageMotion(RevealSide.END, over, endOverlay = true).transforms)

        // Release → opens; the spring lands exactly on 1 with the panel flush.
        assertTrue(revealReleaseOpen(over, 0f, 2100f, released = true, initialOpen = false))
        state.settle(RevealSide.END, open = true)
        val reopening = state.settleSamples(clock, 240)
        assertTrue(reopening.all { !revealPageMotion(RevealSide.END, it, endOverlay = true).transforms })
        assertEquals(1f, state.fraction, 0f)
        assertEquals(atRest.panelLeft, revealEndOverlayGeometry(state.fraction, pane, RevealEndFraction, ltr = true).panelLeft, 1e-2f)

        // Pull far past closed: state rubber-bands to ≥ -8%, panel stays fully offscreen and
        // the scrim stays at 0; release closes exactly to 0 with the page identity throughout.
        state.drag(RevealSide.END, -.4f)
        val under = state.fraction
        assertTrue("under=$under", under < 0f && under > -RevealOverscrollLimit)
        val atUnder = revealEndOverlayGeometry(under, pane, RevealEndFraction, ltr = true)
        val atClosed = revealEndOverlayGeometry(0f, pane, RevealEndFraction, ltr = true)
        assertEquals(atClosed.panelLeft, atUnder.panelLeft, 0f)
        assertEquals(atClosed.panelRight, atUnder.panelRight, 0f)
        assertEquals(0f, revealEndOverlayScrimAlpha(under), 0f)
        assertFalse(revealReleaseOpen(under, 0f, 2100f, released = true, initialOpen = true))
        state.settle(RevealSide.END, open = false)
        val underClosing = state.settleSamples(clock, 240)
        assertTrue(underClosing.all { !revealPageMotion(RevealSide.END, it, endOverlay = true).transforms })
        assertEquals(0f, state.fraction, 0f)
        assertFalse(state.active)
        assertEquals(pane + panel, revealEndOverlayGeometry(state.fraction, pane, RevealEndFraction, ltr = true).panelRight, 1e-2f)
    }
}
