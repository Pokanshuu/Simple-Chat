package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for the chat image viewer /
 * pending-crop target state machine (formerly Rust `chat_ui::chat_viewer`,
 * registry 22).
 *
 * Ports all 7 former Rust tests plus the original controller tests.
 */
class ChatViewerControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"viewer":null,"cropIndex":null}"""
        const val MESSAGE_JSON =
            """{"viewer":{"source":"message","messageId":"m1","imageOrdinal":2,"imageIndex":null,"allowCrop":false},"cropIndex":null}"""
        const val PENDING_JSON =
            """{"viewer":{"source":"pending","messageId":null,"imageOrdinal":null,"imageIndex":1,"allowCrop":true},"cropIndex":null}"""
    }

    private fun json(state: ChatViewerStateDto): String =
        ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), state)

    private fun event(json: String): ChatViewerEvent =
        checkNotNull(parseChatViewerEvent(json)) { "valid event json: $json" }

    private fun apply(state: ChatViewerStateDto, eventJson: String): ChatViewerStateDto {
        val next = state.apply(event(eventJson))
        assertTrue("invariant broken by $eventJson: $next", next.invariantsHold())
        return next
    }

    private fun state(json: String): ChatViewerStateDto =
        checkNotNull(decodeChatViewerState(json)) { "valid state json: $json" }

    // ── Rust port: chat_viewer.rs (7 tests) ──────────────────────────────────

    @Test
    fun defaultAndTargetWireShapesRoundTrip() {
        val state = ChatViewerStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(state.invariantsHold())

        val message = apply(state, """{"type":"openMessage","messageId":"m1","imageOrdinal":2}""")
        assertEquals(MESSAGE_JSON, json(message))
        val pending = apply(state, """{"type":"openPending","imageIndex":1,"allowCrop":true}""")
        assertEquals(PENDING_JSON, json(pending))
        // allowCrop defaults false when omitted.
        val noCrop = apply(state, """{"type":"openPending","imageIndex":3}""")
        assertFalse(noCrop.viewer!!.allowCrop)
        assertEquals(3, noCrop.viewer!!.imageIndex)
    }

    @Test
    fun openReplacesViewerAndBlankMessageIdIsIgnored() {
        val state = ChatViewerStateDto()
        val message = apply(state, """{"type":"openMessage","messageId":"m1","imageOrdinal":0}""")
        assertEquals(
            message,
            apply(message, """{"type":"openMessage","messageId":"  ","imageOrdinal":1}"""),
        )
        val pending = apply(message, """{"type":"openPending","imageIndex":2,"allowCrop":true}""")
        assertEquals("pending", pending.viewer!!.source)
        assertEquals(2, pending.viewer!!.imageIndex)
        val back = apply(pending, """{"type":"openMessage","messageId":"m9","imageOrdinal":1}""")
        assertEquals("m9", back.viewer!!.messageId)
        assertEquals(1, back.viewer!!.imageOrdinal)
    }

    @Test
    fun dismissClearsOnlyViewerAndCloseEventsAreIdempotent() {
        val pending = apply(
            ChatViewerStateDto(),
            """{"type":"openPending","imageIndex":1,"allowCrop":true}""",
        )
        val dismissed = apply(pending, """{"type":"dismissViewer"}""")
        assertEquals(ChatViewerStateDto(), dismissed)
        assertEquals(dismissed, apply(dismissed, """{"type":"dismissViewer"}"""))
        for (kind in listOf("reset", "close")) {
            assertEquals(ChatViewerStateDto(), apply(pending, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun beginCropMovesOnlyCroppablePendingTargets() {
        val state = ChatViewerStateDto()
        // Message viewer cannot crop.
        val message = apply(state, """{"type":"openMessage","messageId":"m1","imageOrdinal":0}""")
        assertEquals(message, apply(message, """{"type":"beginCrop"}"""))
        // Pending references (allowCrop=false) cannot crop.
        val references = apply(state, """{"type":"openPending","imageIndex":2}""")
        assertEquals(references, apply(references, """{"type":"beginCrop"}"""))
        // Plain pending target moves to cropIndex and clears viewer.
        val pending = apply(state, """{"type":"openPending","imageIndex":4,"allowCrop":true}""")
        val cropping = apply(pending, """{"type":"beginCrop"}""")
        assertNull(cropping.viewer)
        assertEquals(4, cropping.cropIndex)
        assertEquals("""{"viewer":null,"cropIndex":4}""", json(cropping))
        // Idempotent beginCrop and finishCrop clearing.
        assertEquals(cropping, apply(cropping, """{"type":"beginCrop"}"""))
        val finished = apply(cropping, """{"type":"finishCrop"}""")
        assertEquals(ChatViewerStateDto(), finished)
        assertEquals(finished, apply(finished, """{"type":"finishCrop"}"""))
    }

    @Test
    fun openingAViewerClearsStaleCropTarget() {
        val cropping = apply(
            apply(ChatViewerStateDto(), """{"type":"openPending","imageIndex":1,"allowCrop":true}"""),
            """{"type":"beginCrop"}""",
        )
        val reopened = apply(cropping, """{"type":"openPending","imageIndex":2,"allowCrop":false}""")
        assertNull(reopened.cropIndex)
        assertEquals(2, reopened.viewer!!.imageIndex)
        val fromCrop = apply(cropping, """{"type":"openMessage","messageId":"m2","imageOrdinal":0}""")
        assertNull(fromCrop.cropIndex)
        assertEquals("m2", fromCrop.viewer!!.messageId)
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = apply(
            ChatViewerStateDto(),
            """{"type":"openPending","imageIndex":1,"allowCrop":true}""",
        )
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"openMessage","messageId":"m1"}""",
            """{"type":"openMessage","messageId":"m1","imageOrdinal":"1"}""",
            """{"type":"openMessage","messageId":"m1","imageOrdinal":-1}""",
            """{"type":"openMessage","messageId":"m1","imageOrdinal":1.0}""",
            """{"type":"openMessage","messageId":7,"imageOrdinal":1}""",
            """{"type":"openPending","imageIndex":"1"}""",
            """{"type":"openPending","imageIndex":1,"allowCrop":"yes"}""",
            """{"type":"openPending","imageIndex":1,"allowCrop":1}""",
            """{"type":"openPending","imageIndex":1,"allowCrop":null}""",
            """[]""",
            """null""",
            "",
            "not json",
        )) {
            assertNull("should reject $bad", parseChatViewerEvent(bad))
        }
        // Unknown fields on valid events are ignored.
        // Missing messageId defaults to blank, which is a safe no-op.
        assertEquals(state, apply(state, """{"type":"openMessage","imageOrdinal":1}"""))
        val next = apply(
            state,
            """{"type":"openMessage","messageId":"m1","imageOrdinal":0,"future":1}""",
        )
        assertEquals("m1", next.viewer!!.messageId)
        assertNull(next.cropIndex)
    }

    @Test
    fun restoreNormalizesTargetsAndConflictsAndRejectsBadShapes() {
        assertEquals(ChatViewerStateDto(), decodeChatViewerState("  "))
        assertEquals(ChatViewerStateDto(), decodeChatViewerState("{}"))
        assertNull(decodeChatViewerState("[]"))
        assertNull(decodeChatViewerState("{bad"))
        assertNull(decodeChatViewerState("""{"cropIndex":"1"}"""))
        assertNull(decodeChatViewerState("""{"cropIndex":-1}"""))
        assertNull(decodeChatViewerState("""{"cropIndex":1.5}"""))
        assertNull(decodeChatViewerState("""{"viewer":{"source":"nope"}}"""))
        assertNull(decodeChatViewerState("""{"viewer":{"source":"message","messageId":"m","imageOrdinal":-1}}"""))
        assertNull(decodeChatViewerState("""{"viewer":7}"""))
        assertNull(decodeChatViewerState("""{"viewer":{"source":"message","messageId":7,"imageOrdinal":0}}"""))
        assertNull(decodeChatViewerState("""{"viewer":{"source":7}}"""))

        // Blank message id / missing ordinal -> target dropped.
        assertEquals(MESSAGE_JSON, json(state(MESSAGE_JSON)))
        assertEquals("m1", state(MESSAGE_JSON).viewer!!.messageId)
        val blank = state("""{"viewer":{"source":"message","messageId":"  ","imageOrdinal":0}}""")
        assertNull(blank.viewer)
        val noOrdinal = state("""{"viewer":{"source":"message","messageId":"m1"}}""")
        assertNull(noOrdinal.viewer)
        val noIndex = state("""{"viewer":{"source":"pending","allowCrop":true}}""")
        assertNull(noIndex.viewer)
        val noIndexOk = state("""{"cropIndex":3}""")
        assertEquals(3, noIndexOk.cropIndex)

        // Irrelevant fields are normalized away; viewer wins over crop.
        val message = state(
            """{"viewer":{"source":"message","messageId":"m1","imageOrdinal":1,"imageIndex":9,"allowCrop":true},"cropIndex":4}""",
        )
        assertNull(message.viewer!!.imageIndex)
        assertFalse(message.viewer!!.allowCrop)
        assertNull(message.cropIndex)
        assertTrue(message.invariantsHold())

        val pending = state(
            """{"viewer":{"source":"pending","messageId":"x","imageOrdinal":2,"imageIndex":1,"allowCrop":true}}""",
        )
        val p = pending.viewer!!
        assertNull(p.messageId)
        assertNull(p.imageOrdinal)
        assertEquals(1, p.imageIndex)
        assertTrue(p.allowCrop)
        assertTrue(pending.invariantsHold())
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun defaultAndTargetStateDtoMatchWireShape() {
        val empty = ChatViewerStateDto()
        assertEquals(DEFAULT_JSON, ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), empty))
        assertEquals(empty, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), "{}"))

        val message = ChatViewerStateDto(ChatViewerTargetDto("message", messageId = "m1", imageOrdinal = 2))
        assertEquals(MESSAGE_JSON, ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), message))
        assertEquals(message, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), MESSAGE_JSON))

        val pending = ChatViewerStateDto(ChatViewerTargetDto("pending", imageIndex = 1, allowCrop = true))
        assertEquals(PENDING_JSON, ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), pending))
        assertEquals(pending, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), PENDING_JSON))

        val cropping = ChatViewerStateDto(cropIndex = 4)
        assertEquals(
            """{"viewer":null,"cropIndex":4}""",
            ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), cropping),
        )
        assertEquals(
            cropping,
            ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), """{"viewer":null,"cropIndex":4}"""),
        )
    }

    @Test
    fun openMessageAndPendingReplaceEachOtherAndBlankMessageIsIgnored() {
        val controller = ChatViewerController()
        try {
            controller.openMessage("m1", 2)
            assertEquals(MESSAGE_JSON, controller.saveJson())
            assertEquals("message", controller.viewer?.source)
            assertEquals("m1", controller.viewer?.messageId)
            assertEquals(2, controller.viewer?.imageOrdinal)
            assertNull(controller.viewer?.imageIndex)
            assertFalse(controller.viewer?.allowCrop ?: true)

            val before = controller.state
            assertEquals(before, controller.openMessage("   ", 0))
            assertEquals(MESSAGE_JSON, controller.saveJson())

            controller.openPending(1, allowCrop = true)
            assertEquals(PENDING_JSON, controller.saveJson())
            assertEquals("pending", controller.viewer?.source)
            assertEquals(1, controller.viewer?.imageIndex)
            assertTrue(controller.viewer?.allowCrop ?: false)
            assertNull(controller.viewer?.messageId)
            assertNull(controller.viewer?.imageOrdinal)

            controller.openPending(0, allowCrop = false)
            assertFalse(controller.viewer?.allowCrop ?: true)
            controller.openMessage("m9", 0)
            assertEquals("m9", controller.viewer?.messageId)
            assertEquals(0, controller.viewer?.imageOrdinal)
        } finally {
            controller.close()
        }
    }

    @Test
    fun dismissClearsOnlyViewerAndResetClearsEverything() {
        val controller = ChatViewerController()
        try {
            controller.openPending(1, allowCrop = true)
            controller.dismissViewer()
            assertNull(controller.viewer)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.dismissViewer()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.openPending(2, allowCrop = true)
            controller.beginCrop()
            assertEquals("""{"viewer":null,"cropIndex":2}""", controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.cropIndex)
            assertNull(controller.viewer)
        } finally {
            controller.close()
        }
    }

    @Test
    fun beginCropMovesOnlyCroppablePendingTargetsAndFinishClears() {
        val controller = ChatViewerController()
        try {
            // Message viewer cannot crop.
            controller.openMessage("m1", 2)
            val message = controller.state
            assertEquals(message, controller.beginCrop())
            assertEquals(MESSAGE_JSON, controller.saveJson())

            // Image-reference pending viewer (allowCrop=false) cannot crop.
            controller.openPending(2, allowCrop = false)
            val references = controller.state
            assertEquals(references, controller.beginCrop())
            assertEquals(2, controller.viewer?.imageIndex)

            // Plain pending viewer moves to cropIndex and clears viewer.
            controller.openPending(4, allowCrop = true)
            controller.beginCrop()
            assertNull(controller.viewer)
            assertEquals(4, controller.cropIndex)
            assertEquals("""{"viewer":null,"cropIndex":4}""", controller.saveJson())
            val cropping = controller.state
            assertEquals(cropping, controller.beginCrop())

            controller.finishCrop()
            assertNull(controller.cropIndex)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.finishCrop()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun openingAViewerClearsStaleCropIndex() {
        val controller = ChatViewerController()
        try {
            controller.openPending(1, allowCrop = true)
            controller.beginCrop()
            assertEquals(1, controller.cropIndex)
            controller.openPending(2, allowCrop = false)
            assertNull(controller.cropIndex)
            assertEquals(2, controller.viewer?.imageIndex)

            controller.openPending(3, allowCrop = true)
            controller.beginCrop()
            controller.openMessage("m2", 0)
            assertNull(controller.cropIndex)
            assertEquals("m2", controller.viewer?.messageId)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreAndSaverBehaveSafely() {
        val controller = ChatViewerController()
        try {
            controller.openPending(1, allowCrop = true)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"openMessage","messageId":"m1"}"""))
            assertNull(controller.dispatch("""{"type":"openPending","imageIndex":"1"}"""))
            assertNull(controller.dispatch("""{"type":"openPending","imageIndex":1,"allowCrop":"yes"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Missing messageId defaults blank -> valid no-op, state unchanged.
            assertEquals(before, controller.dispatch("""{"type":"openMessage","imageOrdinal":1}"""))
            // Unknown fields on valid events are ignored.
            assertTrue(
                controller.dispatch("""{"type":"openMessage","messageId":"m2","imageOrdinal":0,"future":1}""")
                    ?.viewer?.messageId == "m2",
            )
        } finally {
            controller.close()
        }

        val normalized = ChatViewerController(
            """{"viewer":{"source":"message","messageId":"m1","imageOrdinal":1,"imageIndex":9,"allowCrop":true},"cropIndex":4,"future":1}""",
        )
        try {
            val viewer = checkNotNull(normalized.viewer)
            assertEquals("m1", viewer.messageId)
            assertEquals(1, viewer.imageOrdinal)
            assertNull(viewer.imageIndex)
            assertFalse(viewer.allowCrop)
            assertNull(normalized.cropIndex)
        } finally {
            normalized.close()
        }
        val dropped = ChatViewerController("""{"viewer":{"source":"message","messageId":"  ","imageOrdinal":0},"cropIndex":3}""")
        try {
            assertNull(dropped.viewer)
            assertEquals(3, dropped.cropIndex)
        } finally {
            dropped.close()
        }
        val corrupt = ChatViewerController("{not json")
        try {
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = ChatViewerController()
        saved.openMessage("m5", 1)
        val encoded = saved.saveJson()
        val restored = checkNotNull(ChatViewerController.saver.restore(encoded))
        try {
            assertEquals("m5", restored.viewer?.messageId)
            assertEquals(1, restored.viewer?.imageOrdinal)
        } finally {
            restored.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatViewerController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ChatViewerController()
        val b = ChatViewerController()
        try {
            a.openMessage("a", 0)
            b.openPending(1, allowCrop = true)
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertNull(a.viewer)
            assertEquals(1, b.viewer?.imageIndex)
            assertNull(a.openMessage("late", 0))
            assertNull(a.beginCrop())
            assertNull(a.finishCrop())
            assertNull(a.reset())
        } finally {
            a.close()
            b.close()
        }
    }
}
