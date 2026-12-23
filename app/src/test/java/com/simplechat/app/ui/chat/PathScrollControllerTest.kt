package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for one-shot path-scroll
 * anchoring (`chat_ui::path_scroll`, the 14th independent stateful UI registry).
 */
class PathScrollControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"pending":null,"request":null}"""
        const val PENDING_JSON =
            """{"pending":[{"key":"branch-footer:root","offset":120},{"key":"m1-new","offset":40},{"key":"m0","offset":-100},{"key":"m2","offset":200}],"request":null}"""
        const val REQUEST_JSON =
            """{"pending":null,"request":{"rowKey":"branch-footer:root","scrollOffset":-120}}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native path scroll tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndSnapshotDtoMatchRustWireShape() {
        val empty = PathScrollStateDto()
        assertEquals(DEFAULT_JSON, PathScrollJson.encodeToString(PathScrollStateDto.serializer(), empty))
        assertEquals(empty, PathScrollJson.decodeFromString(PathScrollStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, PathScrollJson.decodeFromString(PathScrollStateDto.serializer(), "{}"))

        val pending = PathScrollStateDto(
            pending = listOf(
                PathRowAnchorDto("branch-footer:root", 120),
                PathRowAnchorDto("m1-new", 40),
                PathRowAnchorDto("m0", -100),
                PathRowAnchorDto("m2", 200),
            ),
        )
        assertEquals(PENDING_JSON, PathScrollJson.encodeToString(PathScrollStateDto.serializer(), pending))
        assertEquals(pending, PathScrollJson.decodeFromString(PathScrollStateDto.serializer(), PENDING_JSON))

        val request = PathScrollStateDto(request = PathScrollRequestDto("branch-footer:root", -120))
        assertEquals(REQUEST_JSON, PathScrollJson.encodeToString(PathScrollStateDto.serializer(), request))
        // Forward-compatible: unknown fields ignored, missing nested fields default.
        val future = PathScrollJson.decodeFromString(
            PathScrollStateDto.serializer(),
            """{"future":1,"request":{"rowKey":"m9","scrollOffset":-9}}""",
        )
        assertEquals(PathScrollRequestDto("m9", -9), future.request)
        assertNull(future.pending)
    }

    @Test
    fun replacementPriorityAndSignedResolve() {
        requireNative()
        val controller = PathScrollController()
        try {
            assertNull(controller.pending)
            assertNull(controller.request)

            val queued = controller.queueReplacement(
                messageId = "m1",
                branchKey = "branch-footer:root",
                replacementId = "m1-new",
                visibleRows = listOf(
                    PathRowAnchorDto("m0", -100),
                    PathRowAnchorDto("m1", 40),
                    PathRowAnchorDto("branch-footer:root", 120),
                    PathRowAnchorDto("m2", 200),
                ),
            )
            assertEquals(PENDING_JSON, PathScrollJson.encodeToString(PathScrollStateDto.serializer(), checkNotNull(queued)))
            assertEquals(listOf("branch-footer:root", "m1-new", "m0", "m2"), controller.pending?.map { it.key })
            assertEquals(listOf(120, 40, -100, 200), controller.pending?.map { it.offset })
            assertNull(controller.request)

            // Footer row wins when it exists after the rebuild; scroll offset is negated.
            val resolved = checkNotNull(controller.resolve(listOf("m0", "m1-new", "branch-footer:root", "m2")))
            assertEquals(REQUEST_JSON, PathScrollJson.encodeToString(PathScrollStateDto.serializer(), resolved))
            assertEquals(PathScrollRequestDto("branch-footer:root", -120), controller.request)
            assertNull(controller.pending)

            // One-shot: resolving again never replays the request.
            val again = checkNotNull(controller.resolve(listOf("branch-footer:root")))
            assertEquals(DEFAULT_JSON, PathScrollJson.encodeToString(PathScrollStateDto.serializer(), again))
            assertNull(controller.request)
        } finally {
            controller.close()
        }
    }

    @Test
    fun replacementFallsBackToMappedMessageThenOtherRowsAndBlanksAreIgnored() {
        requireNative()
        val controller = PathScrollController()
        try {
            val queued = checkNotNull(
                controller.queueReplacement(
                    messageId = "m1",
                    branchKey = "footer:root",
                    replacementId = "m1-b",
                    visibleRows = listOf(
                        PathRowAnchorDto("", 5),
                        PathRowAnchorDto("m0", -30),
                        PathRowAnchorDto("m1", 55),
                        PathRowAnchorDto("m1", 999),
                        PathRowAnchorDto("m2", 160),
                    ),
                ),
            )
            assertEquals(listOf("m1-b", "m0", "m2"), queued.pending?.map { it.key })
            assertEquals(listOf(55, -30, 160), queued.pending?.map { it.offset })

            // No footer row survived: the mapped replacement row is next.
            controller.resolve(listOf("m0", "m1-b", "m2"))
            assertEquals(PathScrollRequestDto("m1-b", -55), controller.request)

            // Re-queue and resolve without either footer or replacement: next row anchors.
            controller.queueReplacement("m1", "footer:root", "m1-b", listOf(PathRowAnchorDto("m0", -30), PathRowAnchorDto("m2", 160)))
            controller.resolve(listOf("m0", "m2"))
            assertEquals(PathScrollRequestDto("m0", 30), controller.request)

            // No surviving candidate: pending is consumed and nothing resolves.
            controller.queueVisible(listOf(PathRowAnchorDto("a", 10), PathRowAnchorDto("b", 20)))
            val missing = checkNotNull(controller.resolve(listOf("c")))
            assertNull(missing.pending)
            assertNull(missing.request)
            assertNull(controller.request)
        } finally {
            controller.close()
        }
    }

    @Test
    fun deletionAnchorsFirstSurvivingVisibleRowAndQueueClearsPriorRequest() {
        requireNative()
        val controller = PathScrollController()
        try {
            controller.queueReplacement("m1", "footer:root", "m1-new", listOf(PathRowAnchorDto("m1-new", 40)))
            controller.resolve(listOf("m1-new"))
            assertNotNull(controller.request)

            val queued = checkNotNull(
                controller.queueVisible(
                    listOf(
                        PathRowAnchorDto("m0", -50),
                        PathRowAnchorDto("m0", 20),
                        PathRowAnchorDto(" ", 35),
                        PathRowAnchorDto("m2", 80),
                        PathRowAnchorDto("m3", 150),
                    ),
                ),
            )
            assertNull("Queueing a new path anchor clears the old request", queued.request)
            assertEquals(listOf("m0", "m2", "m3"), queued.pending?.map { it.key })
            assertEquals(listOf(-50, 80, 150), queued.pending?.map { it.offset })

            // m0 was deleted; the first still-visible row (m2) anchors at its old offset.
            val resolved = checkNotNull(controller.resolve(listOf("m2", "m3")))
            assertEquals(PathScrollRequestDto("m2", -80), resolved.request)
            assertNull(resolved.pending)
            assertEquals(-80, checkNotNull(controller.request).scrollOffset)

            val cleared = checkNotNull(controller.clear())
            assertEquals(DEFAULT_JSON, PathScrollJson.encodeToString(PathScrollStateDto.serializer(), cleared))
            assertNull(controller.pending)
            assertNull(controller.request)
            // Clearing an already-idle controller is idempotent.
            assertEquals(DEFAULT_JSON, controller.clear()?.let { PathScrollJson.encodeToString(PathScrollStateDto.serializer(), it) })
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        requireNative()
        val controller = PathScrollController()
        try {
            controller.queueVisible(listOf(PathRowAnchorDto("m1", 40)))
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"resolve","rowKeys":"m1"}"""))
            assertNull(controller.dispatch("""{"type":"queueVisible","visibleRows":[{"key":"m1","offset":"40"}]}"""))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripAfterClose() {
        requireNative()
        val normalized = PathScrollController(
            """{"pending":[{"key":"","offset":1},{"key":"m","offset":-7},{"key":"m","offset":9}],"request":{"rowKey":"old","scrollOffset":5}}""",
        )
        try {
            assertEquals(listOf(PathRowAnchorDto("m", -7)), normalized.pending)
            assertNull("Pending wins over a stale request on restore", normalized.request)
            normalized.resolve(listOf("m"))
            assertEquals(PathScrollRequestDto("m", 7), normalized.request)
            assertEquals("""{"pending":null,"request":{"rowKey":"m","scrollOffset":7}}""", normalized.saveJson())
        } finally {
            normalized.close()
        }

        val corrupt = PathScrollController("{not json")
        try {
            assertNull(corrupt.pending)
            assertNull(corrupt.request)
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = PathScrollController(
            """{"pending":null,"request":{"rowKey":"m","scrollOffset":-9}}""",
        )
        val encoded = saved.saveJson()
        val restored = checkNotNull(PathScrollController.saver.restore(encoded))
        try {
            assertEquals(PathScrollRequestDto("m", -9), restored.request)
            assertNull(restored.pending)
        } finally {
            restored.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(PathScrollController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        requireNative()
        val a = PathScrollController()
        val b = PathScrollController()
        try {
            a.queueVisible(listOf(PathRowAnchorDto("a1", 10)))
            b.queueVisible(listOf(PathRowAnchorDto("b1", -20)))
            a.resolve(listOf("a1"))
            assertEquals("a1", a.request?.rowKey)
            assertEquals(-10, a.request?.scrollOffset)
            assertNull("Resolving controller a must not touch b's pending candidates", b.request)
            assertEquals("b1", b.pending?.first()?.key)

            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertNull(a.pending)
            assertNull(a.queueVisible(listOf(PathRowAnchorDto("late", 1))))
            assertNull(a.resolve(listOf("late")))

            b.resolve(listOf("b1"))
            assertEquals(PathScrollRequestDto("b1", 20), b.request)
            b.queueVisible(listOf(PathRowAnchorDto("b2", 30)))
            b.resolve(listOf("b2"))
            assertEquals(PathScrollRequestDto("b2", -30), b.request)
        } finally {
            a.close()
            b.close()
        }
    }
}
