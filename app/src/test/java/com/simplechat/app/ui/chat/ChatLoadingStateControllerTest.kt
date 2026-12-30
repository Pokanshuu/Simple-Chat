package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM state-machine + controller tests for the chat loading-word indicator
 * (formerly Rust `chat_ui::chat_loading_state`). The state machine had no Kotlin
 * test before this migration: all 3 former Rust tests are ported, and all 4
 * events, blank/orphan cleanup, reset/close, strict JSON events and strict
 * restore shapes are covered.
 */
class ChatLoadingStateControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"loadingMessageId":null,"loadingPhrase":null}"""
        const val SHOWN_JSON = """{"loadingMessageId":"m1","loadingPhrase":"思考中"}"""
    }

    private fun json(state: ChatLoadingStateDto): String =
        ChatLoadingJson.encodeToString(ChatLoadingStateDto.serializer(), state)

    private fun apply(state: ChatLoadingStateDto, eventJson: String): ChatLoadingStateDto {
        val event = checkNotNull(ChatLoadingMachine.parseEvent(eventJson)) { "valid event: $eventJson" }
        return ChatLoadingMachine.apply(state, event).also {
            assertTrue("invariants broken by $eventJson: $it", ChatLoadingMachine.invariantsHold(it))
        }
    }

    // ── Rust port: chat_loading_state.rs (3 tests) ───────────────────────────

    @Test
    fun defaultWireShapeIsStable() {
        val state = ChatLoadingStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(ChatLoadingMachine.invariantsHold(state))
        assertEquals(
            state,
            ChatLoadingJson.decodeFromString(ChatLoadingStateDto.serializer(), DEFAULT_JSON),
        )
    }

    @Test
    fun showAndClearPairAndBlankClearsBoth() {
        val shown = apply(
            ChatLoadingStateDto(),
            """{"type":"showLoading","messageId":"m1","phrase":"思考中"}""",
        )
        assertEquals("m1", shown.loadingMessageId)
        assertEquals("思考中", shown.loadingPhrase)
        assertEquals(SHOWN_JSON, json(shown))

        val blankPhrase = apply(shown, """{"type":"showLoading","messageId":"m1","phrase":"  "}""")
        assertNull(blankPhrase.loadingMessageId)
        assertNull(blankPhrase.loadingPhrase)

        val blankId = apply(shown, """{"type":"showLoading","messageId":"","phrase":"思考中"}""")
        assertNull(blankId.loadingMessageId)
        assertNull(blankId.loadingPhrase)

        val cleared = apply(shown, """{"type":"clearLoading"}""")
        assertNull(cleared.loadingMessageId)
        assertNull(cleared.loadingPhrase)
        assertEquals(DEFAULT_JSON, json(cleared))
    }

    @Test
    fun clearAndRestoreCleansOrphans() {
        val cleared = apply(
            apply(
                ChatLoadingStateDto(),
                """{"type":"showLoading","messageId":"m1","phrase":"x"}""",
            ),
            """{"type":"clearLoading"}""",
        )
        assertEquals(ChatLoadingStateDto(), cleared)
        val restored = ChatLoadingMachine.restore(
            """{"loadingMessageId":"m1","loadingPhrase":" ","extra":1}""",
        )
        assertNull(restored.loadingMessageId)
        assertNull(restored.loadingPhrase)
        assertEquals(ChatLoadingStateDto(), ChatLoadingMachine.restore("[]"))
        // Orphan id without phrase / phrase without id both clean to defaults.
        assertEquals(
            ChatLoadingStateDto(),
            ChatLoadingMachine.restore("""{"loadingMessageId":"m1"}"""),
        )
        assertEquals(
            ChatLoadingStateDto(),
            ChatLoadingMachine.restore("""{"loadingPhrase":"x"}"""),
        )
    }

    // ── Full state-machine coverage (all 4 events) ───────────────────────────

    @Test
    fun showReplacesPreviousPairAndKeepsNonBlankStringsVerbatim() {
        val first = apply(
            ChatLoadingStateDto(),
            """{"type":"showLoading","messageId":"m1","phrase":"first"}""",
        )
        val second = apply(first, """{"type":"showLoading","messageId":"m2","phrase":"second"}""")
        assertEquals("m2", second.loadingMessageId)
        assertEquals("second", second.loadingPhrase)

        // Only a blank check normalizes; non-blank ids/phrases are kept verbatim.
        val verbatim = apply(
            ChatLoadingStateDto(),
            """{"type":"showLoading","messageId":" m1 ","phrase":" 思考中 "}""",
        )
        assertEquals(" m1 ", verbatim.loadingMessageId)
        assertEquals(" 思考中 ", verbatim.loadingPhrase)
    }

    @Test
    fun resetAndCloseClearThePairIdempotently() {
        val shown = apply(
            ChatLoadingStateDto(),
            """{"type":"showLoading","messageId":"m1","phrase":"思考中"}""",
        )
        for (kind in listOf("reset", "close")) {
            val cleared = apply(shown, """{"type":"$kind"}""")
            assertEquals(ChatLoadingStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = apply(
            ChatLoadingStateDto(),
            """{"type":"showLoading","messageId":"m1","phrase":"keep"}""",
        )
        for (bad in listOf(
            """{"type":"showLoading"}""",
            """{"type":"showLoading","messageId":"m1"}""",
            """{"type":"showLoading","phrase":"x"}""",
            """{"type":"showLoading","messageId":7,"phrase":"x"}""",
            """{"type":"showLoading","messageId":"m1","phrase":7}""",
            """{"type":"showLoading","messageId":null,"phrase":"x"}""",
            """{"type":"showLoading","messageId":"m1","phrase":false}""",
            """{"type":"showLoading","messageId":["m1"],"phrase":"x"}""",
            """{"type":"unknown"}""",
            """{"type":7}""",
            """{"messageId":"m1"}""",
            """[]""",
            """null""",
            """"showLoading"""",
            """{"type":"showLoading","messageId":"m1","phrase":"unclosed}""",
        )) {
            assertNull("should reject $bad", ChatLoadingMachine.parseEvent(bad))
        }
        // Unknown fields on valid events are ignored.
        val next = apply(
            state,
            """{"type":"showLoading","messageId":"m2","phrase":"next","future":1}""",
        )
        assertEquals("m2", next.loadingMessageId)
        assertEquals("next", next.loadingPhrase)
        assertEquals(
            ChatLoadingStateDto(),
            apply(state, """{"type":"clearLoading","future":1}"""),
        )
        assertEquals(ChatLoadingStateDto(), apply(state, """{"type":"reset","future":1}"""))
        assertEquals(ChatLoadingStateDto(), apply(state, """{"type":"close","future":1}"""))
    }

    // ── Strict restore + controller lifecycle ────────────────────────────────

    @Test
    fun restoreRejectsStringNumbersBooleansAndWrongFieldTypes() {
        for (bad in listOf(
            "[]",
            "not json",
            "null",
            """{"loadingMessageId":5}""",
            """{"loadingMessageId":true}""",
            """{"loadingPhrase":7}""",
            """{"loadingPhrase":false}""",
            """{"loadingPhrase":[]}""",
            """{"loadingMessageId":{},"loadingPhrase":"x"}""",
        )) {
            assertEquals("bad restore $bad", ChatLoadingStateDto(), ChatLoadingMachine.restore(bad))
        }
        assertEquals(
            ChatLoadingStateDto("m1", "思考中"),
            ChatLoadingMachine.restore(
                """{"loadingMessageId":"m1","loadingPhrase":"思考中","future":1}""",
            ),
        )
        // Partial restore: both halves absent -> defaults; both blanks -> defaults.
        assertEquals(
            ChatLoadingStateDto(),
            ChatLoadingMachine.restore("""{"loadingMessageId":"  ","loadingPhrase":"x"}"""),
        )
        assertEquals(
            ChatLoadingStateDto(),
            ChatLoadingMachine.restore("""{"loadingMessageId":null,"loadingPhrase":null}"""),
        )
    }

    @Test
    fun controllerMethodsExposeLoadingPairAndLifecycle() {
        val controller = ChatLoadingStateController()
        try {
            assertFalse(controller.closed)
            assertNull(controller.loadingMessageId)
            assertNull(controller.loadingPhrase)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(ChatLoadingStateDto(), controller.snapshot())

            controller.showLoading("m1", "思考中")
            assertEquals("m1", controller.loadingMessageId)
            assertEquals("思考中", controller.loadingPhrase)
            assertEquals(SHOWN_JSON, controller.saveJson())
            assertEquals(controller.state, controller.snapshot())

            controller.showLoading("m1", "  ")
            assertNull(controller.loadingMessageId)
            assertNull(controller.loadingPhrase)
            controller.showLoading("", "思考中")
            assertNull(controller.loadingMessageId)
            assertNull(controller.loadingPhrase)

            controller.showLoading("m2", "第二段")
            controller.clearLoading()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.showLoading("m2", "第二段")
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            // dispatch works through the controller and rejects malformed events.
            assertEquals("m3", controller.dispatch("""{"type":"showLoading","messageId":"m3","phrase":"p"}""")?.loadingMessageId)
            assertNull(controller.dispatch("""{"type":"showLoading","messageId":"m3","phrase":7}"""))
            assertEquals("m3", controller.loadingMessageId)
            assertEquals(ChatLoadingStateDto(), controller.dispatch("""{"type":"clearLoading"}"""))
            assertEquals(ChatLoadingStateDto(), controller.dispatch("""{"type":"reset"}"""))
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerRestoreCloseAndIndependence() {
        val restored = ChatLoadingStateController(
            """{"loadingMessageId":"m1","loadingPhrase":"思考中","future":1}""",
        )
        try {
            assertEquals("m1", restored.loadingMessageId)
            assertEquals("思考中", restored.loadingPhrase)
            assertEquals(SHOWN_JSON, restored.saveJson())
        } finally {
            restored.close()
        }
        val orphan = ChatLoadingStateController("""{"loadingMessageId":"m1","loadingPhrase":" "}""")
        try {
            assertNull(orphan.loadingMessageId)
            assertNull(orphan.loadingPhrase)
            assertEquals(DEFAULT_JSON, orphan.saveJson())
        } finally {
            orphan.close()
        }
        for (bad in listOf("{not json", "[]", """{"loadingMessageId":5}""", """{"loadingPhrase":false}""")) {
            val corrupt = ChatLoadingStateController(bad)
            try {
                assertEquals("bad restore <$bad>", DEFAULT_JSON, corrupt.saveJson())
            } finally {
                corrupt.close()
            }
        }

        val a = ChatLoadingStateController()
        val b = ChatLoadingStateController()
        try {
            a.showLoading("a1", "A")
            b.showLoading("b1", "B")
            assertEquals("a1", a.loadingMessageId)
            assertEquals("b1", b.loadingMessageId)

            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals(DEFAULT_JSON, a.saveJson())
            assertEquals(ChatLoadingStateDto(), a.state)
            assertNull(a.snapshot())
            assertNull(a.dispatch("""{"type":"showLoading","messageId":"late","phrase":"x"}"""))
            a.showLoading("late", "x") // no-op after close
            assertNull(a.loadingMessageId)
            assertEquals("b1", b.loadingMessageId)
            assertEquals("B", b.loadingPhrase)
        } finally {
            a.close()
            b.close()
        }
    }
}
