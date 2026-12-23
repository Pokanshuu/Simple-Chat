package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PathScrollAnchorTest {

    @Test
    fun `replacement prefers the action footer then maps the main row to the new id`() {
        val visible = listOf(
            PathRowAnchor("user", 0),
            PathRowAnchor("old-assistant", 96),
            PathRowAnchor("branch-footer:parent", 180),
            PathRowAnchor("next-message", 260),
        )

        val anchors = replacementPathAnchors(
            messageId = "old-assistant",
            branchKey = "branch-footer:parent",
            replacementId = "new-assistant",
            visibleRows = visible,
        )

        assertEquals(
            listOf("branch-footer:parent", "new-assistant", "user", "next-message"),
            anchors.map { it.key },
        )
        assertEquals(listOf(180, 96, 0, 260), anchors.map { it.itemOffset })
    }

    @Test
    fun `replacement without a visible footer maps the visible main row`() {
        val anchors = replacementPathAnchors(
            messageId = "old-assistant",
            branchKey = "branch-footer:parent",
            replacementId = "new-assistant",
            visibleRows = listOf(
                PathRowAnchor("user", -20),
                PathRowAnchor("old-assistant", 40),
            ),
        )

        assertEquals(
            listOf(
                PathRowAnchor("new-assistant", 40),
                PathRowAnchor("user", -20),
            ),
            anchors,
        )
    }

    @Test
    fun `deletion keeps all visible rows in order so the first survivor wins`() {
        val visible = listOf(
            PathRowAnchor("user", -16),
            PathRowAnchor("reply", 80),
            PathRowAnchor("branch-footer:reply", 150),
            PathRowAnchor("next", 220),
        )

        val anchors = deletionPathAnchors(visible)
        assertEquals(visible, anchors)
        assertEquals(
            PathScrollRequest("next", -220),
            resolvePathScroll(
                PathScrollState.Pending(anchors),
                listOf("next"),
            ),
        )
    }

    @Test
    fun `resolution takes the first candidate present and uses signed inverse offset`() {
        val pending = PathScrollState.Pending(
            listOf(
                PathRowAnchor("branch-footer:parent", 180),
                PathRowAnchor("new-assistant", 96),
                PathRowAnchor("user", -24),
            ),
        )

        assertEquals(
            PathScrollRequest("branch-footer:parent", -180),
            resolvePathScroll(pending, listOf("user", "new-assistant", "branch-footer:parent")),
        )
        assertEquals(
            PathScrollRequest("new-assistant", -96),
            resolvePathScroll(pending, listOf("user", "new-assistant")),
        )
        assertEquals(
            PathScrollRequest("user", 24),
            resolvePathScroll(pending, listOf("user")),
        )
    }

    @Test
    fun `idle state and missing candidates do not request a scroll`() {
        assertNull(resolvePathScroll(PathScrollState.Idle, listOf("user")))
        assertNull(resolvePathScroll(PathScrollState.Pending(emptyList()), listOf("user")))
        assertNull(
            resolvePathScroll(
                PathScrollState.Pending(listOf(PathRowAnchor("deleted", 80))),
                listOf("user", "next"),
            ),
        )
    }
}
