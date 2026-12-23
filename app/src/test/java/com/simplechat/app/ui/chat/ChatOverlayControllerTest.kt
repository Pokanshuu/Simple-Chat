package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for Rust chat dialog targets
 * (`chat_ui::chat_overlays`, the 16th independent stateful UI registry).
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

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native chat overlay tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndStateDtoMatchRustWireShape() {
        val empty = ChatOverlayStateDto()
        assertEquals(DEFAULT_JSON, ChatOverlayJson.encodeToString(ChatOverlayStateDto.serializer(), empty))
        assertEquals(empty, ChatOverlayJson.decodeFromString(ChatOverlayStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatOverlayJson.decodeFromString(ChatOverlayStateDto.serializer(), "{}"))

        val full = ChatOverlayStateDto("m1", "m2", "m3", true)
        assertEquals(FULL_JSON, ChatOverlayJson.encodeToString(ChatOverlayStateDto.serializer(), full))
        assertEquals(full, ChatOverlayJson.decodeFromString(ChatOverlayStateDto.serializer(), FULL_JSON))

        // Forward-compatible: unknown fields ignored, missing fields default.
        val future = ChatOverlayJson.decodeFromString(
            ChatOverlayStateDto.serializer(),
            """{"future":1,"deleteMessageId":"m9","pendingDeleteGroups":true}""",
        )
        assertEquals(ChatOverlayStateDto(deleteMessageId = "m9", pendingDeleteGroups = true), future)
    }

    @Test
    fun targetsOpenIndependentlyAndHideOnlyClearsItsOwnSlot() {
        requireNative()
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
    fun blankIdsAreIgnoredAndValidIdsAreKeptVerbatim() {
        requireNative()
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
            assertEquals("""{"deleteMessageId":"m1","aiEditMessageId":null,"favoriteSheetMessageId":" m3 ","pendingDeleteGroups":false}""", controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun clearAndResetForgetEveryTargetAndAreIdempotent() {
        requireNative()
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
    fun invalidEventsAreRejectedWithoutChangingState() {
        requireNative()
        val controller = ChatOverlayController()
        try {
            controller.showDelete("m1")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"showDelete","messageId":7}"""))
            assertNull(controller.dispatch("""{"type":"showAiEdit","messageId":["m2"]}"""))
            assertNull(controller.dispatch("""{"type":"showFavoriteSheet","messageId":true}"""))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)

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
        requireNative()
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

        val corrupt = ChatOverlayController("{not json")
        try {
            assertEquals(ChatOverlayStateDto(), corrupt.state)
        } finally {
            corrupt.close()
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
        requireNative()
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

            assertEquals("b1", b.aiEditMessageId)
            b.showFavoriteSheet("b2")
            assertEquals("b2", b.favoriteSheetMessageId)
        } finally {
            a.close()
            b.close()
        }
    }
}
