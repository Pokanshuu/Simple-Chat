package com.simplechat.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract for the responsive settings tiers and floating-panel
 * geometry (`SettingsLayout.kt`). No Android/Compose runtime is involved.
 *
 * The user's rules locked here:
 * - <600dp phone: existing full-screen settings (COMPACT);
 * - 600–839dp: single-column floating panel (no squeezed two-column layout);
 * - >=840dp with enough height: two-column floating panel;
 * - short windows (landscape phones / short split-screen) stay COMPACT;
 * - panel margins / caps keep the panel inside the safe area.
 */
class SettingsLayoutTest {
    private fun mode(width: Int, height: Int, smallest: Int = minOf(width, height)) =
        settingsLayoutMode(width, height, smallest)

    // ── Breakpoints ──────────────────────────────────────────────────────────

    @Test
    fun compactBelow600dpWidth() {
        assertEquals(SettingsLayoutMode.COMPACT, mode(320, 800))
        assertEquals(SettingsLayoutMode.COMPACT, mode(360, 720))
        assertEquals(SettingsLayoutMode.COMPACT, mode(599, 900))
        assertEquals(SettingsLayoutMode.COMPACT, mode(599, 1280))
    }

    @Test
    fun medium600To839IsSingleColumnFloating() {
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(600, 900))
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(600, 1280))
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(700, 800)) // foldable unfolded
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(720, 1280)) // 900px tablet portrait
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(800, 1280)) // 1600x2560 @320 portrait tablet
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(839, 1280))
    }

    @Test
    fun expandedAt840AndAboveIsTwoColumnFloating() {
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(840, 900))
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(840, 1280))
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(1100, 800)) // 2200x1600 @320 landscape tablet
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(1280, 800))
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(1440, 900))
    }

    @Test
    fun exactBoundaryValues() {
        assertEquals(SettingsLayoutMode.COMPACT, mode(599, 480))
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(600, 480))
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(839, 480))
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(840, 480))
        // Height/short-side boundary: 479dp short side stays full-screen, 480dp becomes floating.
        assertEquals(SettingsLayoutMode.COMPACT, mode(840, 479))
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(840, 480))
        assertEquals(SettingsLayoutMode.COMPACT, mode(600, 479))
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(600, 480))
        assertEquals(SettingsLayoutMode.COMPACT, mode(1100, 479))
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(1100, 480))
    }

    @Test
    fun shortWindowsStayCompactEvenWhenWide() {
        // Landscape phones (e.g. 720x360dp, 915x412dp) keep the existing full-screen settings.
        assertEquals(SettingsLayoutMode.COMPACT, mode(720, 360))
        assertEquals(SettingsLayoutMode.COMPACT, mode(915, 412))
        // A wide but very short split-screen window.
        assertEquals(SettingsLayoutMode.COMPACT, mode(1100, 400))
        // A short foldable/split window that is still 600+ wide.
        assertEquals(SettingsLayoutMode.COMPACT, mode(700, 450))
        // 480dp is enough for the floating panel, 479dp is not.
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(700, 480))
        assertEquals(SettingsLayoutMode.COMPACT, mode(700, 479))
    }

    @Test
    fun smallestWidthGuardsAgainstImeHeightShrink() {
        // While the IME is open the window height may shrink; smallestScreenWidthDp
        // (the short side of the device window) keeps a tablet in its floating tier.
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(800, 500, smallest = 800))
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(1100, 450, smallest = 800))
        // ...while a genuinely short split window whose smallest width is short stays COMPACT.
        assertEquals(SettingsLayoutMode.COMPACT, mode(700, 400, smallest = 400))
        assertEquals(SettingsLayoutMode.COMPACT, mode(1100, 400, smallest = 400))
    }

    @Test
    fun splitScreenAndFoldablePostures() {
        // Foldable cover screen.
        assertEquals(SettingsLayoutMode.COMPACT, mode(390, 840))
        // Foldable unfolded portrait / landscape.
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(700, 900))
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(900, 700))
        // Tablet split screen: half-width portrait pane.
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, mode(600, 1100))
        // Tablet split screen: wide landscape pane.
        assertEquals(SettingsLayoutMode.FLOATING_TWO, mode(1000, 700))
        // Phone split screen: narrow pane.
        assertEquals(SettingsLayoutMode.COMPACT, mode(360, 600))
        // Phone split screen: very short pane.
        assertEquals(SettingsLayoutMode.COMPACT, mode(700, 360))
    }

    // ── Panel geometry ───────────────────────────────────────────────────────

    @Test
    fun dimensionsAreNotMutatedByTier() {
        val single = settingsPanelMetrics(800f, 1280f, SettingsLayoutMode.FLOATING_SINGLE)
        assertEquals(SettingsLayoutMode.FLOATING_SINGLE, single.mode)
        assertFalse(single.twoColumn)
        assertFalse(single.sidebarVisible)

        val two = settingsPanelMetrics(1100f, 800f, SettingsLayoutMode.FLOATING_TWO)
        assertEquals(SettingsLayoutMode.FLOATING_TWO, two.mode)
        assertTrue(two.twoColumn)
        assertTrue(two.sidebarVisible)
    }

    @Test
    fun portraitTablet800x1280UsesCenteredSingleColumnPanel() {
        val m = settingsPanelMetrics(800f, 1280f, SettingsLayoutMode.FLOATING_SINGLE)
        assertEquals(112f, m.horizontalMarginDp, 0.001f) // 14% per side
        assertEquals(576f, m.panelWidthDp, 0.001f) // 800 - 224, below the 640 single cap
        assertEquals(102.4f, m.verticalMarginDp, 0.001f) // 8% per side
        assertEquals(880f, m.panelHeightDp, 0.001f) // 1280 - 204.8 capped at 880
        assertEquals(188f, m.sidebarWidthDp, 0.001f)
        assertEquals(640f, m.contentMaxWidthDp, 0.001f)
    }

    @Test
    fun landscapeTablet1100x800UsesTwoColumnPanel() {
        val m = settingsPanelMetrics(1100f, 800f, SettingsLayoutMode.FLOATING_TWO)
        assertEquals(154f, m.horizontalMarginDp, 0.001f) // 14% per side
        assertEquals(792f, m.panelWidthDp, 0.001f) // 1100 - 308
        assertEquals(64f, m.verticalMarginDp, 0.001f)
        assertEquals(672f, m.panelHeightDp, 0.001f)
        assertEquals(208f, m.sidebarWidthDp, 0.001f)
        assertEquals(560f, m.contentMaxWidthDp, 0.001f) // narrower than the right pane
        // Right pane = panel - sidebar (584dp at 1100dp window); the content column is
        // capped at 560dp and centered inside it (the user: "右边栏完全可以窄一点").
        assertEquals(584f, m.panelWidthDp - m.sidebarWidthDp, 0.001f)
        assertTrue(m.contentMaxWidthDp < m.panelWidthDp - m.sidebarWidthDp)
        // The whole panel stays a compact dialog: ~72% of the window, not ~80-87%.
        assertTrue(m.panelWidthDp / 1100f in 0.70f..0.74f)
    }

    @Test
    fun largeTabletCapsPanelWidthAndHeight() {
        val m = settingsPanelMetrics(1440f, 1200f, SettingsLayoutMode.FLOATING_TWO)
        assertEquals(201.6f, m.horizontalMarginDp, 0.001f)
        assertEquals(840f, m.panelWidthDp, 0.001f) // capped at 840
        assertEquals(96f, m.verticalMarginDp, 0.001f)
        assertEquals(880f, m.panelHeightDp, 0.001f) // capped
        assertEquals(208f, m.sidebarWidthDp, 0.001f)
        assertEquals(560f, m.contentMaxWidthDp, 0.001f)
    }

    @Test
    fun narrowFloatingPanelUsesCompactSidebar() {
        // 840dp window -> 604.8dp panel (< 760) -> 188dp sidebar; right pane must still
        // hold a readable content column (>= 400dp; cards ~353dp, wider than phone cards).
        val m = settingsPanelMetrics(840f, 900f, SettingsLayoutMode.FLOATING_TWO)
        assertEquals(604.8f, m.panelWidthDp, 0.001f)
        assertEquals(188f, m.sidebarWidthDp, 0.001f)
        assertTrue("right pane should stay >= 400dp", m.panelWidthDp - m.sidebarWidthDp >= 400f)
        // Sidebar widens once the panel itself reaches 760dp: 0.72 * 1055 = 759.6 -> 188,
        // 0.72 * 1056 = 760.32 -> 208.
        val justBelow = settingsPanelMetrics(1055f, 900f, SettingsLayoutMode.FLOATING_TWO)
        assertEquals(759.6f, justBelow.panelWidthDp, 0.01f)
        assertEquals(188f, justBelow.sidebarWidthDp, 0.001f)
        val wide = settingsPanelMetrics(1056f, 900f, SettingsLayoutMode.FLOATING_TWO)
        assertEquals(760.32f, wide.panelWidthDp, 0.01f)
        assertEquals(208f, wide.sidebarWidthDp, 0.001f)
    }

    @Test
    fun minimumPanelSizeFor600AndShortWindows() {
        val narrow = settingsPanelMetrics(600f, 900f, SettingsLayoutMode.FLOATING_SINGLE)
        assertEquals(84f, narrow.horizontalMarginDp, 0.001f)
        assertEquals(432f, narrow.panelWidthDp, 0.001f)
        assertEquals(72f, narrow.verticalMarginDp, 0.001f)
        assertEquals(756f, narrow.panelHeightDp, 0.001f)

        val short = settingsPanelMetrics(840f, 480f, SettingsLayoutMode.FLOATING_TWO)
        assertEquals(117.6f, short.horizontalMarginDp, 0.001f)
        assertEquals(604.8f, short.panelWidthDp, 0.001f)
        assertEquals(38.4f, short.verticalMarginDp, 0.001f)
        assertEquals(403.2f, short.panelHeightDp, 0.001f)

        // Degenerate constraints never produce negative sizes.
        val tiny = settingsPanelMetrics(300f, 300f, SettingsLayoutMode.FLOATING_SINGLE)
        assertEquals(42f, tiny.horizontalMarginDp, 0.001f)
        assertEquals(216f, tiny.panelWidthDp, 0.001f)
        assertEquals(24f, tiny.verticalMarginDp, 0.001f)
        assertEquals(252f, tiny.panelHeightDp, 0.001f)
        val zero = settingsPanelMetrics(0f, 0f, SettingsLayoutMode.FLOATING_SINGLE)
        assertEquals(0f, zero.panelWidthDp, 0.001f)
        assertEquals(0f, zero.panelHeightDp, 0.001f)
    }

    @Test
    fun geometryInvariantsHoldAcrossViewportGrid() {
        for (mode in listOf(SettingsLayoutMode.FLOATING_SINGLE, SettingsLayoutMode.FLOATING_TWO)) {
            for (w in 600..1600 step 37) {
                for (h in 480..1600 step 53) {
                    val m = settingsPanelMetrics(w.toFloat(), h.toFloat(), mode)
                    val widthCap = if (mode == SettingsLayoutMode.FLOATING_TWO) 840f else 640f
                    val contentCap = if (mode == SettingsLayoutMode.FLOATING_TWO) 560f else 640f
                    val label = "$mode ${w}x$h -> $m"
                    assertTrue(label, m.horizontalMarginDp >= 24f)
                    assertTrue(label, m.verticalMarginDp >= 24f)
                    assertTrue(label, m.panelWidthDp >= 0f && m.panelWidthDp <= w)
                    assertTrue(label, m.panelHeightDp >= 0f && m.panelHeightDp <= h)
                    assertTrue(label, m.panelWidthDp <= widthCap + 0.001f)
                    assertTrue(label, m.panelHeightDp <= 880f + 0.001f)
                    assertTrue(label, m.sidebarWidthDp == 188f || m.sidebarWidthDp == 208f)
                    assertTrue(label, kotlin.math.abs(contentCap - m.contentMaxWidthDp) < 0.001f)
                    // Margins are never larger than the panel itself when there is room.
                    if (w >= 600) assertTrue(label, m.panelWidthDp > 0f)
                    if (h >= 480) assertTrue(label, m.panelHeightDp > 0f)
                    // The panel is centered: left margin + panel + right margin == available.
                    val used = m.panelWidthDp + 2f * m.horizontalMarginDp
                    assertTrue(label, used <= w + 0.001f)
                }
            }
        }
    }

    @Test
    fun scrimAlphasStayInReadableRange() {
        val light = settingsFloatingScrimAlpha(dark = false)
        val dark = settingsFloatingScrimAlpha(dark = true)
        assertEquals(0.42f, light, 0.0001f)
        assertEquals(0.55f, dark, 0.0001f)
        // Stronger than the legacy full-screen scrim (0.34) so the floating panel reads
        // as a dialog, but still low enough that the wallpaper stays visible behind it.
        assertTrue(light > 0.34f && light <= 0.65f)
        assertTrue(dark >= light && dark <= 0.65f)
    }
}
