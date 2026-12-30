package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM state-machine + controller tests for the chat notice/banner state
 * (formerly Rust `chat_ui::chat_notices`). The state machine had no Kotlin test
 * before this migration: all 4 former Rust tests are ported, and every one of
 * the 11 events, blank normalization, `clearTransient` (excluding model hint),
 * reset/close, strict JSON events and strict restore shapes are covered.
 */
class ChatNoticesControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"banner":null,"imageSkipNotice":null,"retrySkipNotice":null,"modelHint":null}"""
    }

    private fun json(state: ChatNoticesStateDto): String =
        ChatNoticesJson.encodeToString(ChatNoticesStateDto.serializer(), state)

    private fun apply(state: ChatNoticesStateDto, eventJson: String): ChatNoticesStateDto {
        val event = checkNotNull(ChatNoticesMachine.parseEvent(eventJson)) { "valid event: $eventJson" }
        return ChatNoticesMachine.apply(state, event).also {
            assertTrue("invariants broken by $eventJson: $it", ChatNoticesMachine.invariantsHold(it))
        }
    }

    // ── Rust port: chat_notices.rs (4 tests) ─────────────────────────────────

    @Test
    fun defaultWireShapeIsStable() {
        val state = ChatNoticesStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(ChatNoticesMachine.invariantsHold(state))
        assertEquals(
            state,
            ChatNoticesJson.decodeFromString(ChatNoticesStateDto.serializer(), DEFAULT_JSON),
        )
    }

    @Test
    fun blankMessagesClearAndSetIsTrimmedOnlyForBlankCheck() {
        val state = ChatNoticesStateDto()
        val set = apply(state, """{"type":"setBanner","message":"  网络失败  "}""")
        assertEquals("  网络失败  ", set.banner)
        val cleared = apply(set, """{"type":"setBanner","message":"   "}""")
        assertNull(cleared.banner)
    }

    @Test
    fun transientClearKeepsModelHintAndClearsNotices() {
        val state = ChatNoticesStateDto(
            banner = "banner",
            imageSkipNotice = "image",
            retrySkipNotice = "retry",
            modelHint = "hint",
        )
        val next = apply(state, """{"type":"clearTransient"}""")
        assertNull(next.banner)
        assertNull(next.imageSkipNotice)
        assertNull(next.retrySkipNotice)
        assertEquals("hint", next.modelHint)
        // Repeated clearTransient is idempotent and still preserves the hint.
        val again = apply(next, """{"type":"clearTransient"}""")
        assertEquals(next, again)
        assertEquals("hint", again.modelHint)
    }

    @Test
    fun restoreCleansBlanksAndIgnoresUnknownFields() {
        val restored = ChatNoticesMachine.restore(
            """{"banner":"  ","imageSkipNotice":"x","retrySkipNotice":null,"modelHint":" ","extra":1}""",
        )
        assertNull(restored.banner)
        assertEquals("x", restored.imageSkipNotice)
        assertNull(restored.modelHint)
        assertEquals(ChatNoticesStateDto(), ChatNoticesMachine.restore(""))
        assertEquals(ChatNoticesStateDto(), ChatNoticesMachine.restore("[]"))
        assertEquals(ChatNoticesStateDto(), ChatNoticesMachine.restore("  "))
        assertEquals(ChatNoticesStateDto(), ChatNoticesMachine.restore("{}"))
    }

    // ── Full state-machine coverage (all 11 events) ──────────────────────────

    @Test
    fun everyNoticeSetIsIndependentVerbatimAndClearsOnlyItsOwnSlot() {
        var state = ChatNoticesStateDto()
        state = apply(state, """{"type":"setBanner","message":"  banner  "}""")
        state = apply(state, """{"type":"setImageSkipNotice","message":"image"}""")
        state = apply(state, """{"type":"setRetrySkipNotice","message":"retry"}""")
        state = apply(state, """{"type":"setModelHint","message":"hint"}""")
        assertEquals(
            """{"banner":"  banner  ","imageSkipNotice":"image","retrySkipNotice":"retry","modelHint":"hint"}""",
            json(state),
        )

        val noBanner = apply(state, """{"type":"clearBanner"}""")
        assertNull(noBanner.banner)
        assertEquals("image", noBanner.imageSkipNotice)
        assertEquals("retry", noBanner.retrySkipNotice)
        assertEquals("hint", noBanner.modelHint)

        val noImage = apply(noBanner, """{"type":"clearImageSkipNotice"}""")
        assertNull(noImage.imageSkipNotice)
        assertEquals("retry", noImage.retrySkipNotice)
        assertEquals("hint", noImage.modelHint)

        val noRetry = apply(noImage, """{"type":"clearRetrySkipNotice"}""")
        assertNull(noRetry.retrySkipNotice)
        assertEquals("hint", noRetry.modelHint)

        val noHint = apply(noRetry, """{"type":"clearModelHint"}""")
        assertNull(noHint.modelHint)
        assertEquals(DEFAULT_JSON, json(noHint))
        // Clearing already-absent notices is idempotent.
        assertEquals(noHint, apply(noHint, """{"type":"clearBanner"}"""))
        assertEquals(noHint, apply(noHint, """{"type":"clearImageSkipNotice"}"""))
        assertEquals(noHint, apply(noHint, """{"type":"clearRetrySkipNotice"}"""))
        assertEquals(noHint, apply(noHint, """{"type":"clearModelHint"}"""))
    }

    @Test
    fun blankMessageClearsEachNoticeIndependentlyAndReplacesExistingValue() {
        val base = ChatNoticesStateDto(
            banner = "b",
            imageSkipNotice = "i",
            retrySkipNotice = "r",
            modelHint = "m",
        )
        val blankBanner = apply(base, """{"type":"setBanner","message":" \t\n "}""")
        assertNull(blankBanner.banner)
        assertEquals("i", blankBanner.imageSkipNotice)
        val blankImage = apply(base, """{"type":"setImageSkipNotice","message":"  "}""")
        assertNull(blankImage.imageSkipNotice)
        assertEquals("b", blankImage.banner)
        val blankRetry = apply(base, """{"type":"setRetrySkipNotice","message":"\u3000"}""")
        assertNull(blankRetry.retrySkipNotice)
        assertEquals("m", blankRetry.modelHint)
        val blankHint = apply(base, """{"type":"setModelHint","message":" "}""")
        assertNull(blankHint.modelHint)
        assertEquals("b", blankHint.banner)

        val replaced = apply(base, """{"type":"setBanner","message":"next"}""")
        assertEquals("next", replaced.banner)
        assertEquals("i", replaced.imageSkipNotice)
        assertEquals("r", replaced.retrySkipNotice)
        assertEquals("m", replaced.modelHint)
    }

    @Test
    fun resetAndCloseEventsClearEveryNoticeIdempotently() {
        var full = ChatNoticesStateDto(
            banner = "b",
            imageSkipNotice = "i",
            retrySkipNotice = "r",
            modelHint = "m",
        )
        for (kind in listOf("reset", "close")) {
            val cleared = apply(full, """{"type":"$kind"}""")
            assertEquals(ChatNoticesStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
        full = ChatNoticesStateDto(banner = "b", modelHint = "m")
        for (kind in listOf("reset", "close")) {
            val cleared = apply(full, """{"type":"$kind"}""")
            assertNull(cleared.modelHint)
            assertNull(cleared.banner)
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = apply(
            ChatNoticesStateDto(),
            """{"type":"setBanner","message":"keep"}""",
        )
        for (bad in listOf(
            """{"type":"setBanner"}""",
            """{"type":"setBanner","message":null}""",
            """{"type":"setBanner","message":7}""",
            """{"type":"setBanner","message":true}""",
            """{"type":"setBanner","message":["x"]}""",
            """{"type":"setImageSkipNotice","message":null}""",
            """{"type":"setRetrySkipNotice","message":5}""",
            """{"type":"setModelHint","message":[]}""",
            """{"type":"unknown"}""",
            """{"type":7}""",
            """{"message":"x"}""",
            """[]""",
            """null""",
            """"setBanner"""",
            """{"type":"setBanner","message":"unclosed}""",
        )) {
            assertNull("should reject $bad", ChatNoticesMachine.parseEvent(bad))
        }
        // Missing required set fields are invalid; missing fields on clear/reset
        // events are fine and unknown fields are ignored.
        assertNull(ChatNoticesMachine.parseEvent("""{"type":"setBanner"}"""))
        val cleared = apply(state, """{"type":"clearTransient","future":1}""")
        assertNull(cleared.banner)
        assertEquals(ChatNoticesStateDto(), cleared)
        assertEquals(ChatNoticesStateDto(), apply(state, """{"type":"reset","future":1}"""))
        assertEquals(ChatNoticesStateDto(), apply(state, """{"type":"close","future":1}"""))
        // Unknown fields on a valid set event are ignored.
        val next = apply(state, """{"type":"setModelHint","message":"m","future":1}""")
        assertEquals("m", next.modelHint)
        assertEquals("keep", next.banner)
    }

    // ── Strict restore + controller lifecycle ────────────────────────────────

    @Test
    fun restoreRejectsStringNumbersBooleansAndWrongFieldTypes() {
        for (bad in listOf(
            "[]",
            "not json",
            "null",
            """{"banner":5}""",
            """{"banner":true}""",
            """{"imageSkipNotice":7}""",
            """{"retrySkipNotice":false}""",
            """{"modelHint":[]}""",
            """{"banner":{}}""",
        )) {
            assertEquals("bad restore $bad", ChatNoticesStateDto(), ChatNoticesMachine.restore(bad))
        }
        val restored = ChatNoticesMachine.restore(
            """{"banner":"b","imageSkipNotice":"i","retrySkipNotice":"r","modelHint":"m","future":1}""",
        )
        assertEquals(
            ChatNoticesStateDto("b", "i", "r", "m"),
            restored,
        )
        // Partial restore: missing fields default to absent; blank strings clean.
        assertEquals(
            ChatNoticesStateDto(imageSkipNotice = "i"),
            ChatNoticesMachine.restore("""{"imageSkipNotice":"i","banner":"  ","modelHint":null}"""),
        )
    }

    @Test
    fun controllerMethodsExposeNoticesAndLifecycle() {
        val controller = ChatNoticesController()
        try {
            assertFalse(controller.closed)
            assertNull(controller.banner)
            assertNull(controller.imageSkipNotice)
            assertNull(controller.retrySkipNotice)
            assertNull(controller.modelHint)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(ChatNoticesStateDto(), controller.snapshot())

            controller.setBanner("  banner  ")
            controller.setImageSkipNotice("image")
            controller.setRetrySkipNotice("retry")
            controller.setModelHint("hint")
            assertEquals("  banner  ", controller.banner)
            assertEquals("image", controller.imageSkipNotice)
            assertEquals("retry", controller.retrySkipNotice)
            assertEquals("hint", controller.modelHint)
            assertEquals(
                """{"banner":"  banner  ","imageSkipNotice":"image","retrySkipNotice":"retry","modelHint":"hint"}""",
                controller.saveJson(),
            )
            assertEquals(controller.state, controller.snapshot())

            // null and blank both clear the corresponding notice.
            controller.setBanner(null)
            controller.setImageSkipNotice("   ")
            assertNull(controller.banner)
            assertNull(controller.imageSkipNotice)
            assertEquals("retry", controller.retrySkipNotice)
            assertEquals("hint", controller.modelHint)

            controller.clearTransient()
            assertNull(controller.retrySkipNotice)
            assertEquals("hint", controller.modelHint)

            controller.reset()
            assertNull(controller.modelHint)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(ChatNoticesStateDto(), controller.snapshot())

            // dispatch works through the controller and rejects malformed events.
            assertEquals("x", controller.dispatch("""{"type":"setBanner","message":"x"}""")?.banner)
            assertNull(controller.dispatch("""{"type":"setBanner","message":7}"""))
            assertEquals("x", controller.banner)
            assertEquals("y", controller.dispatch("""{"type":"setModelHint","message":"y"}""")?.modelHint)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerRestoreCloseAndIndependence() {
        val restored = ChatNoticesController(
            """{"banner":"  ","imageSkipNotice":"i","modelHint":"m","future":1}""",
        )
        try {
            assertNull(restored.banner)
            assertEquals("i", restored.imageSkipNotice)
            assertEquals("m", restored.modelHint)
            assertEquals(
                """{"banner":null,"imageSkipNotice":"i","retrySkipNotice":null,"modelHint":"m"}""",
                restored.saveJson(),
            )
        } finally {
            restored.close()
        }
        for (bad in listOf("{not json", "[]", """{"banner":5}""", """{"modelHint":false}""")) {
            val corrupt = ChatNoticesController(bad)
            try {
                assertEquals("bad restore <$bad>", DEFAULT_JSON, corrupt.saveJson())
            } finally {
                corrupt.close()
            }
        }

        val a = ChatNoticesController()
        val b = ChatNoticesController()
        try {
            a.setBanner("a")
            b.setModelHint("b")
            assertEquals("a", a.banner)
            assertEquals("b", b.modelHint)
            assertNull(a.modelHint)
            assertNull(b.banner)

            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals(DEFAULT_JSON, a.saveJson())
            assertNull(a.snapshot())
            assertNull(a.dispatch("""{"type":"setBanner","message":"late"}"""))
            a.setBanner("late") // no-op after close
            assertNull(a.banner)
            assertEquals("b", b.modelHint)
        } finally {
            a.close()
            b.close()
        }
    }
}
