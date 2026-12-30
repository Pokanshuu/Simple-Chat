package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for chat one-shot signals (formerly
 * Rust `chat_ui::chat_signals`, the 19th independent UI registry). Ports all 7
 * former Rust tests plus the former JNI-backed controller tests.
 *
 * `composerNudge` / `hideKeyboardTick` saturate at the former `u32::MAX` bound;
 * `searchPlacementReset` saturates at `Long.MAX_VALUE` (the former `u64` range
 * clamped to the Kotlin `Long` DTO).
 */
class ChatSignalsControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"composerNudge":0,"hideKeyboardTick":0,"searchPlacementReset":0}"""
        const val NUDGE_JSON =
            """{"composerNudge":1,"hideKeyboardTick":0,"searchPlacementReset":0}"""
        const val ALL_ONE_JSON =
            """{"composerNudge":1,"hideKeyboardTick":1,"searchPlacementReset":1}"""
        val U32_MAX = ChatSignalsMachine.U32_MAX
    }

    private fun json(state: ChatSignalsStateDto): String =
        ChatSignalsJson.encodeToString(ChatSignalsStateDto.serializer(), state)

    private fun apply(state: ChatSignalsStateDto, eventJson: String): ChatSignalsStateDto {
        val event = checkNotNull(ChatSignalsMachine.parseEvent(eventJson)) { "valid event: $eventJson" }
        return ChatSignalsMachine.apply(state, event).also {
            assertTrue("invariants broken by $eventJson: $it", ChatSignalsMachine.invariantsHold(it))
        }
    }

    // ── Rust port: chat_signals.rs (7 tests) ─────────────────────────────────

    @Test
    fun defaultWireAndEachIncrementRoundTrip() {
        val state = ChatSignalsStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(ChatSignalsMachine.invariantsHold(state))

        val nudged = apply(state, """{"type":"nudgeComposer"}""")
        assertEquals(NUDGE_JSON, json(nudged))
        val hid = apply(nudged, """{"type":"hideKeyboard"}""")
        assertEquals(
            """{"composerNudge":1,"hideKeyboardTick":1,"searchPlacementReset":0}""",
            json(hid),
        )
        val reset = apply(hid, """{"type":"resetSearchPlacement"}""")
        assertEquals(ALL_ONE_JSON, json(reset))
    }

    @Test
    fun countersIncrementIndependentlyAndBound() {
        val state = ChatSignalsStateDto()
        var current = state
        repeat(3) { current = apply(current, """{"type":"nudgeComposer"}""") }
        assertEquals(3L, current.composerNudge)
        assertEquals(0L, current.hideKeyboardTick)
        assertEquals(0L, current.searchPlacementReset)
        current = apply(current, """{"type":"hideKeyboard"}""")
        assertEquals(3L, current.composerNudge)
        assertEquals(1L, current.hideKeyboardTick)
    }

    @Test
    fun saturationNeverWraps() {
        val max = ChatSignalsStateDto(
            composerNudge = U32_MAX,
            hideKeyboardTick = U32_MAX,
            searchPlacementReset = Long.MAX_VALUE,
        )
        val next = apply(max, """{"type":"nudgeComposer"}""")
        assertEquals(U32_MAX, next.composerNudge)
        val next2 = apply(next, """{"type":"hideKeyboard"}""")
        assertEquals(U32_MAX, next2.hideKeyboardTick)
        val next3 = apply(next2, """{"type":"resetSearchPlacement"}""")
        assertEquals(Long.MAX_VALUE, next3.searchPlacementReset)
        assertEquals(max, next3)
    }

    @Test
    fun resetAndCloseZeroAllCountersAndAreIdempotent() {
        var busy = ChatSignalsStateDto()
        busy = apply(busy, """{"type":"nudgeComposer"}""")
        busy = apply(busy, """{"type":"hideKeyboard"}""")
        busy = apply(busy, """{"type":"resetSearchPlacement"}""")
        for (kind in listOf("reset", "close")) {
            val cleared = apply(busy, """{"type":"$kind"}""")
            assertEquals(ChatSignalsStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = apply(ChatSignalsStateDto(), """{"type":"nudgeComposer"}""")
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"set"}""",
            """[]""",
            """"nudgeComposer"""",
            """null""",
            """{"type":7}""",
        )) {
            assertNull("should reject $bad", ChatSignalsMachine.parseEvent(bad))
        }
        // Unknown fields on valid events are ignored.
        val next = apply(state, """{"type":"hideKeyboard","future":1}""")
        assertEquals(1L, next.composerNudge)
        assertEquals(1L, next.hideKeyboardTick)
    }

    @Test
    fun restoreHandlesMissingUnknownAndRejectsBadTypes() {
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("  "))
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("{}"))
        assertEquals(
            ChatSignalsStateDto(composerNudge = 2),
            ChatSignalsMachine.restore("""{"composerNudge":2,"future":true}"""),
        )
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("[]"))
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("{bad"))
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("""{"composerNudge":-1}"""))
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("""{"hideKeyboardTick":"1"}"""))
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("""{"searchPlacementReset":1.5}"""))
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("""{"composerNudge":true}"""))
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("""{"hideKeyboardTick":null}"""))
        // Former u32 range is enforced; u64 range clamps to Long.MAX_VALUE.
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("""{"composerNudge":4294967296}"""))
        assertEquals(ChatSignalsStateDto(), ChatSignalsMachine.restore("""{"searchPlacementReset":18446744073709551616}"""))
        assertEquals(
            ChatSignalsStateDto(searchPlacementReset = 4294967295L),
            ChatSignalsMachine.restore("""{"searchPlacementReset":4294967295}"""),
        )
        assertEquals(
            ChatSignalsStateDto(searchPlacementReset = Long.MAX_VALUE),
            ChatSignalsMachine.restore("""{"searchPlacementReset":18446744073709551615}"""),
        )
    }

    @Test
    fun searchPlacementGenerationSurvivesOtherSignals() {
        val state = ChatSignalsStateDto()
        val reset = apply(state, """{"type":"resetSearchPlacement"}""")
        val after = apply(apply(reset, """{"type":"nudgeComposer"}"""), """{"type":"hideKeyboard"}""")
        assertEquals(1L, after.searchPlacementReset)
        assertEquals(1L, after.composerNudge)
        assertEquals(1L, after.hideKeyboardTick)
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun defaultAndStateDtoMatchFormerWireShape() {
        val empty = ChatSignalsStateDto()
        assertEquals(DEFAULT_JSON, json(empty))
        assertEquals(empty, ChatSignalsJson.decodeFromString(ChatSignalsStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatSignalsJson.decodeFromString(ChatSignalsStateDto.serializer(), "{}"))

        val all = ChatSignalsStateDto(1, 1, 1)
        assertEquals(ALL_ONE_JSON, json(all))
        assertEquals(all, ChatSignalsJson.decodeFromString(ChatSignalsStateDto.serializer(), ALL_ONE_JSON))
        assertEquals(
            ChatSignalsStateDto(composerNudge = 2),
            ChatSignalsJson.decodeFromString(
                ChatSignalsStateDto.serializer(),
                """{"composerNudge":2,"future":true}""",
            ),
        )
    }

    @Test
    fun eachSignalIncrementsOnlyItsCounter() {
        val controller = ChatSignalsController()
        try {
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(1L, controller.nudgeComposer()?.composerNudge)
            assertEquals(NUDGE_JSON, controller.saveJson())
            controller.nudgeComposer()
            assertEquals(2L, controller.composerNudge)
            assertEquals(0L, controller.hideKeyboardTick)
            assertEquals(0L, controller.searchPlacementReset)

            controller.hideKeyboard()
            assertEquals(2L, controller.composerNudge)
            assertEquals(1L, controller.hideKeyboardTick)
            controller.resetSearchPlacement()
            assertEquals(1L, controller.searchPlacementReset)
            assertEquals(2L, controller.composerNudge)
            assertEquals(1L, controller.hideKeyboardTick)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerResetZerosAllCountersAndIsIdempotent() {
        val controller = ChatSignalsController()
        try {
            controller.nudgeComposer()
            controller.hideKeyboard()
            controller.resetSearchPlacement()
            assertEquals(ALL_ONE_JSON, controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(0L, controller.composerNudge)
            assertEquals(0L, controller.hideKeyboardTick)
            assertEquals(0L, controller.searchPlacementReset)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.nudgeComposer()
            assertEquals(1L, controller.composerNudge)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerInvalidEventsAreRejectedWithoutChangingState() {
        val controller = ChatSignalsController()
        try {
            controller.nudgeComposer()
            val before = controller.state
            for (bad in listOf(
                "not json",
                "",
                "[]",
                "null",
                """"nudgeComposer"""",
                """{"type":"unknown"}""",
                """{"type":"set"}""",
                """{"type":7}""",
            )) {
                assertNull("should reject <$bad>", controller.dispatch(bad))
                assertEquals(before, controller.state)
                assertEquals(1L, controller.composerNudge)
            }

            // Unknown fields on valid events are ignored.
            val next = controller.dispatch("""{"type":"hideKeyboard","future":1}""")
            assertEquals(1L, next?.composerNudge)
            assertEquals(1L, next?.hideKeyboardTick)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripsAfterClose() {
        val restored = ChatSignalsController("""{"composerNudge":2,"searchPlacementReset":5,"future":1}""")
        try {
            assertEquals(2L, restored.composerNudge)
            assertEquals(0L, restored.hideKeyboardTick)
            assertEquals(5L, restored.searchPlacementReset)
            assertEquals(
                """{"composerNudge":2,"hideKeyboardTick":0,"searchPlacementReset":5}""",
                restored.saveJson(),
            )
        } finally {
            restored.close()
        }
        for (bad in listOf("{not json", "[]", """{"composerNudge":-1}""", """{"hideKeyboardTick":"1"}""", """{"searchPlacementReset":1.5}""")) {
            val corrupt = ChatSignalsController(bad)
            try {
                assertEquals("bad restore <$bad>", DEFAULT_JSON, corrupt.saveJson())
            } finally {
                corrupt.close()
            }
        }

        val saved = ChatSignalsController()
        saved.nudgeComposer()
        val encoded = saved.saveJson()
        assertEquals(NUDGE_JSON, encoded)
        val roundTrip = checkNotNull(ChatSignalsController.saver.restore(encoded))
        try {
            assertEquals(1L, roundTrip.composerNudge)
        } finally {
            roundTrip.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatSignalsController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        val a = ChatSignalsController()
        val b = ChatSignalsController()
        try {
            a.nudgeComposer()
            b.hideKeyboard()
            assertEquals(1L, a.composerNudge)
            assertEquals(0L, a.hideKeyboardTick)
            assertEquals(0L, b.composerNudge)
            assertEquals(1L, b.hideKeyboardTick)

            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertNull(a.nudgeComposer())
            assertNull(a.hideKeyboard())
            assertNull(a.resetSearchPlacement())
            assertNull(a.reset())
            assertNull(a.dispatch("""{"type":"hideKeyboard"}"""))
            assertEquals(1L, b.hideKeyboardTick)
            b.resetSearchPlacement()
            assertEquals(1L, b.searchPlacementReset)
        } finally {
            a.close()
            b.close()
        }
    }
}
