package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for the chat transient status
 * (formerly Rust `chat_ui::chat_status`). Ports all 7 former Rust tests plus the
 * former JNI-backed controller tests. The Kotlin upload count is an `Int`, so
 * its saturation bound is `Int.MAX_VALUE` (the former Rust `u32` state never
 * stored a negative value and saturated at both ends).
 */
class ChatStatusControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"attachError":null,"speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}"""
        const val ATTACH_JSON =
            """{"attachError":"read failed","speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}"""
        const val FULL_JSON =
            """{"attachError":"read failed","speechError":"tts","fileUploads":2,"voiceCancelling":true,"voiceTapMode":true}"""
    }

    private fun json(state: ChatStatusStateDto): String =
        ChatStatusJson.encodeToString(ChatStatusStateDto.serializer(), state)

    private fun apply(state: ChatStatusStateDto, eventJson: String): ChatStatusStateDto {
        val event = checkNotNull(ChatStatusMachine.parseEvent(eventJson)) { "valid event: $eventJson" }
        return ChatStatusMachine.apply(state, event).also {
            assertTrue("invariants broken by $eventJson: $it", ChatStatusMachine.invariantsHold(it))
        }
    }

    // ── Rust port: chat_status.rs (7 tests) ──────────────────────────────────

    @Test
    fun defaultWireShapeAndErrorBannersRoundTrip() {
        val state = ChatStatusStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(ChatStatusMachine.invariantsHold(state))

        val attach = apply(state, """{"type":"setAttachError","message":"read failed"}""")
        assertEquals(ATTACH_JSON, json(attach))
        val both = apply(attach, """{"type":"setSpeechError","message":"tts failed"}""")
        assertEquals("read failed", both.attachError)
        assertEquals("tts failed", both.speechError)
        // Clearing one leaves the other untouched.
        val speechCleared = apply(both, """{"type":"setSpeechError","message":null}""")
        assertEquals("read failed", speechCleared.attachError)
        assertNull(speechCleared.speechError)
    }

    @Test
    fun blankOrMissingMessagesClearErrorsAndStringsAreVerbatim() {
        var state = ChatStatusStateDto()
        state = apply(state, """{"type":"setAttachError","message":"a"}""")
        state = apply(state, """{"type":"setSpeechError","message":"b"}""")
        assertNull(apply(state, """{"type":"setAttachError","message":"   "}""").attachError)
        assertNull(apply(state, """{"type":"setAttachError"}""").attachError)
        assertNull(apply(state, """{"type":"setSpeechError","message":""}""").speechError)
        val verbatim = apply(state, """{"type":"setAttachError","message":"  keep me  "}""")
        assertEquals("  keep me  ", verbatim.attachError)
        assertTrue(ChatStatusMachine.invariantsHold(verbatim))
    }

    @Test
    fun uploadCounterSaturatesAtBothEnds() {
        val state = ChatStatusStateDto()
        val one = apply(state, """{"type":"beginFileUpload"}""")
        assertEquals(1, one.fileUploads)
        val three = apply(apply(one, """{"type":"beginFileUpload"}"""), """{"type":"beginFileUpload"}""")
        assertEquals(3, three.fileUploads)
        val two = apply(three, """{"type":"endFileUpload"}""")
        assertEquals(2, two.fileUploads)
        // Stray end at zero does not underflow.
        val zero = apply(state, """{"type":"endFileUpload"}""")
        assertEquals(0, zero.fileUploads)
        assertEquals(state, zero)
        // Saturation at the Int bound of the Kotlin DTO.
        val max = ChatStatusStateDto(fileUploads = Int.MAX_VALUE)
        val stillMax = apply(max, """{"type":"beginFileUpload"}""")
        assertEquals(Int.MAX_VALUE, stillMax.fileUploads)
        val oneBelow = apply(stillMax, """{"type":"endFileUpload"}""")
        assertEquals(Int.MAX_VALUE - 1, oneBelow.fileUploads)
    }

    @Test
    fun voiceFlagsToggleIndependentlyAndResetTogether() {
        val state = ChatStatusStateDto()
        val cancelling = apply(state, """{"type":"setVoiceCancelling","value":true}""")
        assertTrue(cancelling.voiceCancelling)
        assertFalse(cancelling.voiceTapMode)
        val both = apply(cancelling, """{"type":"setVoiceTapMode","value":true}""")
        assertTrue(both.voiceCancelling && both.voiceTapMode)
        val onlyTap = apply(both, """{"type":"setVoiceCancelling","value":false}""")
        assertTrue(!onlyTap.voiceCancelling && onlyTap.voiceTapMode)
        val reset = apply(both, """{"type":"resetVoice"}""")
        assertFalse(reset.voiceCancelling)
        assertFalse(reset.voiceTapMode)
        // Reset voice leaves errors and uploads alone.
        var busy = apply(both, """{"type":"setAttachError","message":"e"}""")
        busy = apply(busy, """{"type":"beginFileUpload"}""")
        val clearedVoice = apply(busy, """{"type":"resetVoice"}""")
        assertEquals("e", clearedVoice.attachError)
        assertEquals(1, clearedVoice.fileUploads)
    }

    @Test
    fun clearAndCloseResetEverythingAndAreIdempotent() {
        var full = ChatStatusStateDto()
        full = apply(full, """{"type":"setAttachError","message":"a"}""")
        full = apply(full, """{"type":"setSpeechError","message":"b"}""")
        full = apply(full, """{"type":"beginFileUpload"}""")
        full = apply(full, """{"type":"setVoiceCancelling","value":true}""")
        full = apply(full, """{"type":"setVoiceTapMode","value":true}""")
        for (kind in listOf("clear", "close")) {
            val reset = apply(full, """{"type":"$kind"}""")
            assertEquals(ChatStatusStateDto(), reset)
            assertEquals(DEFAULT_JSON, json(reset))
            assertEquals(reset, apply(reset, """{"type":"$kind"}"""))
            assertTrue(ChatStatusMachine.invariantsHold(reset))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = apply(ChatStatusStateDto(), """{"type":"setAttachError","message":"a"}""")
        for (bad in listOf(
            """{"type":"setAttachError","message":7}""",
            """{"type":"setSpeechError","message":["x"]}""",
            """{"type":"setAttachError","message":true}""",
            """{"type":"setVoiceCancelling","value":"yes"}""",
            """{"type":"setVoiceTapMode","value":1}""",
            """{"type":"setVoiceCancelling"}""",
            """{"type":"unknown"}""",
            """[]""",
        )) {
            assertNull("should reject $bad", ChatStatusMachine.parseEvent(bad))
        }
        // Missing optional fields are safe: message absent clears; bool missing errors.
        val absentMessage = checkNotNull(ChatStatusMachine.parseEvent("""{"type":"setAttachError"}"""))
        assertNull(ChatStatusMachine.apply(state, absentMessage).attachError)
        assertNull(ChatStatusMachine.parseEvent("""{"type":"setVoiceCancelling"}"""))
        // Unknown fields on valid events are ignored.
        val next = checkNotNull(ChatStatusMachine.parseEvent("""{"type":"beginFileUpload","future":1}"""))
        val applied = ChatStatusMachine.apply(state, next)
        assertEquals("a", applied.attachError)
        assertEquals(1, applied.fileUploads)
    }

    @Test
    fun restoreNormalizesBlankErrorsAndDefaultsModalFields() {
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("  "))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("[]"))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("{bad"))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("""{"fileUploads":-1}"""))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("""{"attachError":5}"""))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("""{"voiceTapMode":"true"}"""))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("""{"fileUploads":"2"}"""))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("""{"fileUploads":true}"""))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("""{"fileUploads":4294967296}"""))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("""{"voiceCancelling":1}"""))
        assertEquals(ChatStatusStateDto(), ChatStatusMachine.restore("""{"voiceTapMode":null}"""))

        val restored = ChatStatusMachine.restore(
            """{"attachError":"  ","speechError":"tts","fileUploads":2,"voiceCancelling":true,"voiceTapMode":true,"future":1}""",
        )
        assertNull(restored.attachError)
        assertEquals("tts", restored.speechError)
        assertEquals(2, restored.fileUploads)
        assertTrue(restored.voiceCancelling && restored.voiceTapMode)
        assertTrue(ChatStatusMachine.invariantsHold(restored))

        val partial = ChatStatusMachine.restore("""{"fileUploads":3}""")
        assertEquals(3, partial.fileUploads)
        assertNull(partial.attachError)
        assertFalse(partial.voiceCancelling || partial.voiceTapMode)
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun defaultAndStateDtoMatchFormerWireShape() {
        val empty = ChatStatusStateDto()
        assertEquals(DEFAULT_JSON, json(empty))
        assertEquals(empty, ChatStatusJson.decodeFromString(ChatStatusStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatStatusJson.decodeFromString(ChatStatusStateDto.serializer(), "{}"))

        val full = ChatStatusStateDto("read failed", "tts", 2, true, true)
        assertEquals(FULL_JSON, json(full))
        assertEquals(full, ChatStatusJson.decodeFromString(ChatStatusStateDto.serializer(), FULL_JSON))

        val future = ChatStatusJson.decodeFromString(
            ChatStatusStateDto.serializer(),
            """{"future":1,"attachError":"e","fileUploads":4}""",
        )
        assertEquals(ChatStatusStateDto(attachError = "e", fileUploads = 4), future)
    }

    @Test
    fun errorBannersSetClearIndependentlyAndPassTextVerbatim() {
        val controller = ChatStatusController()
        try {
            controller.setAttachError("read failed")
            assertEquals(ATTACH_JSON, controller.saveJson())
            assertEquals("read failed", controller.attachError)
            assertNull(controller.speechError)

            controller.setSpeechError("tts")
            assertEquals("tts", controller.speechError)
            assertEquals("read failed", controller.attachError)

            // Blank / null clear only their own banner.
            controller.setSpeechError("   ")
            assertNull(controller.speechError)
            assertEquals("read failed", controller.attachError)
            controller.setAttachError(null)
            assertNull(controller.attachError)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            // Non-blank strings are kept verbatim (not trimmed).
            controller.setAttachError("  keep me  ")
            assertEquals("  keep me  ", controller.attachError)
            controller.setSpeechError("")
            assertNull(controller.speechError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun uploadCounterIncrementsDecrementsAndSaturatesAtZero() {
        val controller = ChatStatusController()
        try {
            assertEquals(0, controller.endFileUpload()?.fileUploads ?: -1)
            assertEquals(0, controller.fileUploads)
            controller.beginFileUpload()
            controller.beginFileUpload()
            assertEquals(2, controller.fileUploads)
            assertTrue(controller.saveJson().contains(""""fileUploads":2"""))
            controller.endFileUpload()
            assertEquals(1, controller.fileUploads)
            controller.endFileUpload()
            controller.endFileUpload()
            assertEquals(0, controller.fileUploads)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun voiceFlagsToggleIndependentlyAndResetTogetherWithoutTouchingOtherFields() {
        val controller = ChatStatusController()
        try {
            controller.setAttachError("e")
            controller.beginFileUpload()
            controller.setVoiceCancelling(true)
            assertTrue(controller.voiceCancelling)
            assertFalse(controller.voiceTapMode)

            controller.setVoiceTapMode(true)
            assertTrue(controller.voiceCancelling)
            assertTrue(controller.voiceTapMode)

            controller.setVoiceCancelling(false)
            assertFalse(controller.voiceCancelling)
            assertTrue(controller.voiceTapMode)

            controller.setVoiceCancelling(true)
            controller.resetVoice()
            assertFalse(controller.voiceCancelling)
            assertFalse(controller.voiceTapMode)
            // Errors and upload count survive a voice reset.
            assertEquals("e", controller.attachError)
            assertEquals(1, controller.fileUploads)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndCloseClearEverythingAndAreIdempotent() {
        val controller = ChatStatusController()
        fun fill() {
            controller.setAttachError("read failed")
            controller.setSpeechError("tts")
            controller.beginFileUpload()
            controller.beginFileUpload()
            controller.setVoiceCancelling(true)
            controller.setVoiceTapMode(true)
        }
        try {
            fill()
            assertEquals(FULL_JSON, controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.attachError)
            assertNull(controller.speechError)
            assertEquals(0, controller.fileUploads)
            assertFalse(controller.voiceCancelling)
            assertFalse(controller.voiceTapMode)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            fill()
            controller.close()
            assertTrue(controller.closed)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.setAttachError("late"))
            assertNull(controller.beginFileUpload())
            assertNull(controller.resetVoice())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingStateThroughController() {
        val controller = ChatStatusController()
        try {
            controller.setAttachError("a")
            controller.beginFileUpload()
            val before = controller.state
            for (bad in listOf(
                "not json",
                "",
                "[]",
                "null",
                """{"type":"setAttachError","message":7}""",
                """{"type":"setSpeechError","message":["x"]}""",
                """{"type":"setAttachError","message":true}""",
                """{"type":"setVoiceCancelling","value":"yes"}""",
                """{"type":"setVoiceTapMode","value":1}""",
                """{"type":"setVoiceCancelling"}""",
                """{"type":"unknown"}""",
            )) {
                assertNull("should reject <$bad>", controller.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, controller.state)
            }

            // Missing optional message clears; unknown fields on valid events are ignored.
            assertNull(controller.dispatch("""{"type":"setAttachError"}""")?.attachError)
            assertEquals(1, controller.fileUploads)
            val next = controller.dispatch("""{"type":"beginFileUpload","future":1}""")
            assertEquals(2, next?.fileUploads)
            assertNull(controller.attachError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripsAfterClose() {
        val normalized = ChatStatusController(
            """{"attachError":"  ","speechError":"tts","fileUploads":2,"voiceCancelling":true,"future":true}""",
        )
        try {
            assertNull(normalized.attachError)
            assertEquals("tts", normalized.speechError)
            assertEquals(2, normalized.fileUploads)
            assertTrue(normalized.voiceCancelling)
            assertFalse(normalized.voiceTapMode)
            assertEquals(
                """{"attachError":null,"speechError":"tts","fileUploads":2,"voiceCancelling":true,"voiceTapMode":false}""",
                normalized.saveJson(),
            )
        } finally {
            normalized.close()
        }

        for (bad in listOf("{not json", "[]", """{"attachError":5}""", """{"fileUploads":-1}""", """{"voiceTapMode":"true"}""")) {
            val corrupt = ChatStatusController(bad)
            try {
                assertEquals("bad restore <$bad>", DEFAULT_JSON, corrupt.saveJson())
            } finally {
                corrupt.close()
            }
        }

        val saved = ChatStatusController(ATTACH_JSON)
        val encoded = saved.saveJson()
        assertEquals(ATTACH_JSON, encoded)
        val restored = checkNotNull(ChatStatusController.saver.restore(encoded))
        try {
            assertEquals("read failed", restored.attachError)
        } finally {
            restored.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatStatusController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ChatStatusController()
        val b = ChatStatusController()
        try {
            a.setAttachError("a")
            b.setSpeechError("b")
            a.close()
            assertNull(a.attachError)
            assertFalse(b.closed)
            assertEquals("b", b.speechError)
        } finally {
            a.close()
            b.close()
        }
    }
}
