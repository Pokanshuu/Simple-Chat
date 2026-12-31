package com.simplechat.app.ui.history

import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.common.FoldAnimMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM guards for the pinned-group header rework:
 * - the press/hover feedback is a short capsule (32-36dp) while the clickable
 *   touch row stays 48dp tall (HistoryShellRegression requires >= 44dp);
 * - the capsule state layer is invisible at rest and never lights up while the
 *   header is disabled (no pinned conversations);
 * - the expand/collapse animation uses the shared fold beat and finishes inside
 *   the 400ms UI-test settle, so a collapsed pinned row is really gone from
 *   accessibility before `AppearanceMatrixRegression` checks for its absence.
 */
class PinnedGroupControlsTest {
    @Test
    fun pinnedToggleFeedbackIsAShortCapsule() {
        assertTrue(
            "pill height should be in the 32-36dp band, was $PinnedTogglePillHeight",
            PinnedTogglePillHeight in 32.dp..36.dp,
        )
        assertEquals(34.dp, PinnedTogglePillHeight)
    }

    @Test
    fun pinnedToggleTouchRowStays48Dp() {
        // Visual feedback is shorter than the touch target; the target keeps the
        // shared 48dp row height so the header row never shrinks and the
        // regression's >= 44dp clickable-target assertion still holds.
        assertEquals(48.dp, PinnedToggleTouchHeight)
        assertTrue(PinnedTogglePillHeight < PinnedToggleTouchHeight)
        assertTrue(PinnedToggleTouchHeight >= 44.dp)
    }

    @Test
    fun pinnedToggleLayerOnlyShowsWhileInteractingAndEnabled() {
        // At rest the capsule is fully transparent.
        assertEquals(
            0f,
            pinnedToggleLayerAlpha(pressed = false, hovered = false, focused = false, enabled = true),
            0f,
        )
        // Press is the strongest state layer; hover and keyboard focus are lighter.
        assertEquals(
            PinnedTogglePressedAlpha,
            pinnedToggleLayerAlpha(pressed = true, hovered = false, focused = false, enabled = true),
            0f,
        )
        assertEquals(
            PinnedToggleHoverAlpha,
            pinnedToggleLayerAlpha(pressed = false, hovered = true, focused = false, enabled = true),
            0f,
        )
        assertEquals(
            PinnedToggleHoverAlpha,
            pinnedToggleLayerAlpha(pressed = false, hovered = false, focused = true, enabled = true),
            0f,
        )
        // Press wins when several states are active together.
        assertEquals(
            PinnedTogglePressedAlpha,
            pinnedToggleLayerAlpha(pressed = true, hovered = true, focused = true, enabled = true),
            0f,
        )
        assertTrue(PinnedTogglePressedAlpha > PinnedToggleHoverAlpha)
        assertTrue(PinnedToggleHoverAlpha > 0f)
        assertTrue(PinnedTogglePressedAlpha <= 0.2f)

        // Disabled (no pinned conversations): never draws feedback.
        for (pressed in listOf(false, true)) {
            for (hovered in listOf(false, true)) {
                for (focused in listOf(false, true)) {
                    assertEquals(
                        0f,
                        pinnedToggleLayerAlpha(pressed, hovered, focused, enabled = false),
                        0f,
                    )
                }
            }
        }
    }

    @Test
    fun pinnedGroupMotionUsesTheSharedFoldBeatAndFitsTheTestSettle() {
        // FoldAnimMs = 220ms: the app's shared collapse/expand beat. It must stay
        // shorter than the 400ms settle used by AppearanceMatrixRegression, and
        // shorter than the 300ms page transition it is a faster tier of.
        assertTrue("FoldAnimMs=$FoldAnimMs", FoldAnimMs in 180..260)
        assertTrue("FoldAnimMs=$FoldAnimMs", FoldAnimMs < 400)
    }
}
