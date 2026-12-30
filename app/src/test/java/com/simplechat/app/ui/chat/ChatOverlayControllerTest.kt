package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for the chat dialog targets
 * (formerly Rust `chat_ui::chat_overlays`). Ports all 7 former Rust tests plus
 * the former JNI-backed controller tests (lifecycle, strict events, restore,
 * Saver, closed flag, independent controllers).
 */
class ChatOverlayControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"deleteMessageId":null,"aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":false}"""
        const val DELETE_JSON =
            """{"deleteMessageId":"m1","aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":false}"""
        const val EDIT_JSON =
            """{"deleteMessageId":"m1","aiEditMessageId":"m2","favoriteSheetMessageId":null,"pendingDeleteGroups":false}"""
        const val FULL_JSON =
            """{"deleteMessageId":"m1","aiEditMessageId":"m2","favoriteSheetMessageId":"m3","pendingDeleteGroups":true}"""
    }

    private fun json(state: ChatOverlayStateDto): String =
        ChatOverlayJson.encodeToString(ChatOverlayStateDto.serializer(), state)

    private fun apply(state: ChatOverlayStateDto, eventJson: String): ChatOverlayStateDto {
        val event = checkNotNull(ChatOverlaysMachine.parseEvent(eventJson)) { "valid event: $eventJson" }
        return ChatOverlaysMachine.apply(state, event)
    }

    private fun dispatchOk(controller: ChatOverlayController, eventJson: String): ChatOverlayStateDto =
        checkNotNull(controller.dispatch(eventJson)) { "valid event rejected: $eventJson" }

    // ── Rust port: chat_overlays.rs (7 tests) ────────────────────────────────

    @Test
    fun defaultWireShapeAndEachTargetRoundTrip() {
        val state = ChatOverlayStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(ChatOverlaysMachine.invariantsHold(state))

        val deleting = apply(state, """{"type":"showDelete","messageId":"m1"}""")
        assertEquals(DELETE_JSON, json(deleting))
        assertTrue(ChatOverlaysMachine.invariantsHold(deleting))
        val editing = apply(state, """{"type":"showAiEdit","messageId":"m2"}""")
        assertEquals("m2", editing.aiEditMessageId)
        val favoriting = apply(state, """{"type":"showFavoriteSheet","messageId":"m3"}""")
        assertEquals("m3", favoriting.favoriteSheetMessageId)
        val batch = apply(state, """{"type":"showPendingDeleteGroups"}""")
        assertTrue(batch.pendingDeleteGroups)
        assertEquals(
            """{"deleteMessageId":null,"aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":true}""",
            json(batch),
        )
    }

    @Test
    fun hideEventsClearOnlyTheirOwnTarget() {
        var state = ChatOverlayStateDto()
        state = apply(state, """{"type":"showDelete","messageId":"m1"}""")
        state = apply(state, """{"type":"showAiEdit","messageId":"m2"}""")
        state = apply(state, """{"type":"showFavoriteSheet","messageId":"m3"}""")
        state = apply(state, """{"type":"showPendingDeleteGroups"}""")

        val noDelete = apply(state, """{"type":"hideDelete"}""")
        assertNull(noDelete.deleteMessageId)
        assertEquals("m2", noDelete.aiEditMessageId)
        assertEquals("m3", noDelete.favoriteSheetMessageId)
        assertTrue(noDelete.pendingDeleteGroups)

        val noEdit = apply(noDelete, """{"type":"hideAiEdit"}""")
        assertNull(noEdit.aiEditMessageId)
        assertEquals("m3", noEdit.favoriteSheetMessageId)
        val noFavorite = apply(noEdit, """{"type":"hideFavoriteSheet"}""")
        assertNull(noFavorite.favoriteSheetMessageId)
        assertTrue(noFavorite.pendingDeleteGroups)
        val noBatch = apply(noFavorite, """{"type":"hidePendingDeleteGroups"}""")
        assertEquals(ChatOverlayStateDto(), noBatch)
        // Hiding an already-absent target is idempotent.
        assertEquals(noBatch, apply(noBatch, """{"type":"hideDelete"}"""))
    }

    @Test
    fun blankIdsAreIgnoredAndDoNotReplaceExistingTargets() {
        val state = apply(ChatOverlayStateDto(), """{"type":"showDelete","messageId":"m1"}""")
        assertEquals(state, apply(state, """{"type":"showDelete","messageId":"   "}"""))
        assertNull(apply(state, """{"type":"showAiEdit","messageId":""}""").aiEditMessageId)
        assertNull(apply(state, """{"type":"showFavoriteSheet","messageId":"\t"}""").favoriteSheetMessageId)
        // Missing id fields are valid blank no-ops.
        assertEquals(state, apply(state, """{"type":"showDelete"}"""))
        assertNull(apply(state, """{"type":"showAiEdit"}""").aiEditMessageId)
        // Non-blank ids are kept verbatim (not trimmed).
        val verbatim = apply(state, """{"type":"showFavoriteSheet","messageId":" m3 "}""")
        assertEquals(" m3 ", verbatim.favoriteSheetMessageId)
    }

    @Test
    fun clearAndCloseForgetEveryTargetAndAreIdempotent() {
        var full = ChatOverlayStateDto()
        full = apply(full, """{"type":"showDelete","messageId":"m1"}""")
        full = apply(full, """{"type":"showAiEdit","messageId":"m2"}""")
        full = apply(full, """{"type":"showFavoriteSheet","messageId":"m3"}""")
        full = apply(full, """{"type":"showPendingDeleteGroups"}""")

        val cleared = apply(full, """{"type":"clear"}""")
        assertEquals(ChatOverlayStateDto(), cleared)
        assertEquals(cleared, apply(cleared, """{"type":"clear"}"""))
        val closed = apply(full, """{"type":"close"}""")
        assertEquals(ChatOverlayStateDto(), closed)
        assertEquals(DEFAULT_JSON, json(closed))
        assertTrue(ChatOverlaysMachine.invariantsHold(closed))
    }

    @Test
    fun reShowReplacesSameTargetIdAndOtherFieldsStayUntouched() {
        val state = apply(ChatOverlayStateDto(), """{"type":"showPendingDeleteGroups"}""")
        val first = apply(state, """{"type":"showDelete","messageId":"m1"}""")
        val second = apply(first, """{"type":"showDelete","messageId":"m2"}""")
        assertEquals("m2", second.deleteMessageId)
        assertTrue(second.pendingDeleteGroups)
        val third = apply(second, """{"type":"showAiEdit","messageId":"m3"}""")
        assertEquals("m2", third.deleteMessageId)
        assertEquals("m3", third.aiEditMessageId)
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = apply(ChatOverlayStateDto(), """{"type":"showDelete","messageId":"m1"}""")
        for (bad in listOf(
            """{"type":"showDelete","messageId":7}""",
            """{"type":"showAiEdit","messageId":["m2"]}""",
            """{"type":"showFavoriteSheet","messageId":true}""",
            """{"type":"showDelete","messageId":null}""",
            """{"type":"unknown"}""",
            """[]""",
            """null""",
            """{"type":7}""",
            """{"messageId":"m1"}""",
        )) {
            assertNull("should reject $bad", ChatOverlaysMachine.parseEvent(bad))
        }
        // Unknown fields on valid events are ignored.
        val next = checkNotNull(ChatOverlaysMachine.parseEvent("""{"type":"showPendingDeleteGroups","future":1}"""))
        val applied = ChatOverlaysMachine.apply(state, next)
        assertEquals("m1", applied.deleteMessageId)
        assertTrue(applied.pendingDeleteGroups)
    }

    @Test
    fun restoreNormalizesBlankIdsAndKeepsValidFields() {
        assertEquals(ChatOverlayStateDto(), ChatOverlaysMachine.restore("  "))
        assertEquals(ChatOverlayStateDto(), ChatOverlaysMachine.restore("[]"))
        assertEquals(ChatOverlayStateDto(), ChatOverlaysMachine.restore("{bad"))
        assertEquals(ChatOverlayStateDto(), ChatOverlaysMachine.restore("""{"pendingDeleteGroups":"yes"}"""))
        assertEquals(ChatOverlayStateDto(), ChatOverlaysMachine.restore("""{"deleteMessageId":5}"""))
        assertEquals(ChatOverlayStateDto(), ChatOverlaysMachine.restore("""{"deleteMessageId":null,"pendingDeleteGroups":null}"""))

        val restored = ChatOverlaysMachine.restore(
            """{"deleteMessageId":"  ","aiEditMessageId":"m2","favoriteSheetMessageId":"m3","pendingDeleteGroups":true,"future":true}""",
        )
        assertNull(restored.deleteMessageId)
        assertEquals("m2", restored.aiEditMessageId)
        assertEquals("m3", restored.favoriteSheetMessageId)
        assertTrue(restored.pendingDeleteGroups)
        assertTrue(ChatOverlaysMachine.invariantsHold(restored))
        assertEquals(
            ChatOverlayStateDto(),
            ChatOverlaysMachine.restore("""{"pendingDeleteGroups":false}"""),
        )
    }

    // ── Old controller tests (lifecycle, wire, Saver, closed) ───────────────

    @Test
    fun defaultAndStateDtoMatchFormerWireShape() {
        val empty = ChatOverlayStateDto()
        assertEquals(DEFAULT_JSON, json(empty))
        assertEquals(empty, ChatOverlayJson.decodeFromString(ChatOverlayStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatOverlayJson.decodeFromString(ChatOverlayStateDto.serializer(), "{}"))

        val full = ChatOverlayStateDto("m1", "m2", "m3", true)
        assertEquals(FULL_JSON, json(full))
        assertEquals(full, ChatOverlayJson.decodeFromString(ChatOverlayStateDto.serializer(), FULL_JSON))

        // Forward-compatible DTO decode: unknown fields ignored, missing fields default.
        val future = ChatOverlayJson.decodeFromString(
            ChatOverlayStateDto.serializer(),
            """{"future":1,"deleteMessageId":"m9","pendingDeleteGroups":true}""",
        )
        assertEquals(ChatOverlayStateDto(deleteMessageId = "m9", pendingDeleteGroups = true), future)
    }

    @Test
    fun targetsOpenIndependentlyAndHideOnlyClearsItsOwnSlot() {
        val controller = ChatOverlayController()
        try {
            assertEquals(ChatOverlayStateDto(), controller.state)
            assertNull(controller.deleteMessageId)
            assertNull(controller.aiEditMessageId)
            assertNull(controller.favoriteSheetMessageId)
            assertFalse(controller.pendingDeleteGroups)

            controller.showDelete("m1")
            assertEquals(DELETE_JSON, controller.saveJson())
            assertEquals("m1", controller.deleteMessageId)

            controller.showAiEdit("m2")
            assertEquals(EDIT_JSON, controller.saveJson())
            assertEquals("m2", controller.aiEditMessageId)

            controller.showFavoriteSheet("m3")
            controller.showPendingDeleteGroups()
            assertEquals(FULL_JSON, controller.saveJson())
            assertEquals("m3", controller.favoriteSheetMessageId)
            assertTrue(controller.pendingDeleteGroups)

            controller.hideDelete()
            assertNull(controller.deleteMessageId)
            assertEquals("m2", controller.aiEditMessageId)
            assertEquals("m3", controller.favoriteSheetMessageId)
            assertTrue(controller.pendingDeleteGroups)

            controller.hideAiEdit()
            controller.hideFavoriteSheet()
            controller.hidePendingDeleteGroups()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            // Idempotent hides.
            controller.hideDelete()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun blankIdsAreIgnoredAndValidIdsAreKeptVerbatimThroughController() {
        val controller = ChatOverlayController()
        try {
            assertEquals(ChatOverlayStateDto(), controller.showDelete("   "))
            assertEquals(ChatOverlayStateDto(), controller.state)
            controller.showDelete("m1")
            val before = controller.state
            assertEquals(before, controller.showDelete(""))
            assertEquals(before, controller.showDelete("\t\n"))
            assertEquals(before, controller.showAiEdit("  "))
            assertEquals(before, controller.showFavoriteSheet(""))

            controller.showFavoriteSheet(" m3 ")
            assertEquals(" m3 ", controller.favoriteSheetMessageId)
            assertEquals(
                """{"deleteMessageId":"m1","aiEditMessageId":null,"favoriteSheetMessageId":" m3 ","pendingDeleteGroups":false}""",
                controller.saveJson(),
            )
        } finally {
            controller.close()
        }
    }

    @Test
    fun clearAndResetForgetEveryTargetAndAreIdempotentThroughController() {
        val controller = ChatOverlayController()
        fun fill() {
            controller.showDelete("m1")
            controller.showAiEdit("m2")
            controller.showFavoriteSheet("m3")
            controller.showPendingDeleteGroups()
        }
        try {
            fill()
            assertEquals(FULL_JSON, controller.saveJson())
            controller.clear()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.deleteMessageId)
            assertNull(controller.aiEditMessageId)
            assertNull(controller.favoriteSheetMessageId)
            assertFalse(controller.pendingDeleteGroups)
            controller.clear()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            fill()
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.showAiEdit("m9")
            assertEquals("m9", controller.aiEditMessageId)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingStateThroughController() {
        val controller = ChatOverlayController()
        try {
            controller.showDelete("m1")
            val before = controller.state
            for (bad in listOf(
                "not json",
                "",
                "null",
                "[]",
                """{"type":"showDelete","messageId":7}""",
                """{"type":"showAiEdit","messageId":["m2"]}""",
                """{"type":"showFavoriteSheet","messageId":true}""",
                """{"type":"showDelete","messageId":null}""",
                """{"type":"showDelete","messageId":"m2""",
                """{"type":"unknown"}""",
                """{"type":7}""",
                """{"messageId":"m2"}""",
            )) {
                assertNull("should reject <$bad>", controller.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, controller.state)
            }

            // Missing optional id is a valid no-op; unknown fields ignored.
            assertEquals(before, controller.dispatch("""{"type":"showDelete"}"""))
            val next = controller.dispatch("""{"type":"showPendingDeleteGroups","future":1}""")
            assertEquals("m1", next?.deleteMessageId)
            assertTrue(controller.pendingDeleteGroups)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripsAfterClose() {
        val normalized = ChatOverlayController(
            """{"deleteMessageId":"  ","aiEditMessageId":"m2","favoriteSheetMessageId":"m3","pendingDeleteGroups":true,"future":true}""",
        )
        try {
            assertNull(normalized.deleteMessageId)
            assertEquals("m2", normalized.aiEditMessageId)
            assertEquals("m3", normalized.favoriteSheetMessageId)
            assertTrue(normalized.pendingDeleteGroups)
            assertEquals(
                """{"deleteMessageId":null,"aiEditMessageId":"m2","favoriteSheetMessageId":"m3","pendingDeleteGroups":true}""",
                normalized.saveJson(),
            )
        } finally {
            normalized.close()
        }

        for (bad in listOf("{not json", "[]", """{"pendingDeleteGroups":"true"}""", """{"deleteMessageId":5}""")) {
            val corrupt = ChatOverlayController(bad)
            try {
                assertEquals("bad restore <$bad>", DEFAULT_JSON, corrupt.saveJson())
            } finally {
                corrupt.close()
            }
        }

        val saved = ChatOverlayController(EDIT_JSON)
        val encoded = saved.saveJson()
        assertEquals(EDIT_JSON, encoded)
        val restored = checkNotNull(ChatOverlayController.saver.restore(encoded))
        try {
            assertEquals("m1", restored.deleteMessageId)
            assertEquals("m2", restored.aiEditMessageId)
        } finally {
            restored.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatOverlayController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        val a = ChatOverlayController()
        val b = ChatOverlayController()
        try {
            a.showDelete("a1")
            b.showAiEdit("b1")
            assertEquals("a1", a.deleteMessageId)
            assertEquals("b1", b.aiEditMessageId)
            assertNull(a.aiEditMessageId)
            assertNull(b.deleteMessageId)

            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals(ChatOverlayStateDto(), a.state)
            assertNull(a.showDelete("late"))
            assertNull(a.showAiEdit("late"))
            assertNull(a.showPendingDeleteGroups())
            assertNull(a.clear())
            assertNull(a.dispatch("""{"type":"showDelete","messageId":"late"}"""))

            assertEquals("b1", b.aiEditMessageId)
            b.showFavoriteSheet("b2")
            assertEquals("b2", b.favoriteSheetMessageId)
        } finally {
            a.close()
            b.close()
        }
    }
}
