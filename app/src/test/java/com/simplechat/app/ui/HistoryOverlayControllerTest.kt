package com.simplechat.app.ui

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
 * Cross-language contract + controller behaviour for the Rust history-drawer
 * modal target state (`chat_ui::history_overlays`, the 15th independent
 * stateful UI registry).
 */
class HistoryOverlayControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"active":null}"""
        const val RENAME_JSON = """{"active":{"kind":"rename","conversationId":"c1"}}"""
        const val DELETE_JSON = """{"active":{"kind":"delete","conversationId":"c2"}}"""
        const val BATCH_JSON = """{"active":{"kind":"confirmBatchDelete"}}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native history overlay tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndOverlayDtoMatchRustWireShape() {
        val empty = HistoryOverlayStateDto()
        // Kotlin omits nulls when serializing a fallback snapshot; Rust accepts
        // both `{}` and `{"active":null}` as defaults.
        assertEquals("{}", HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), empty))
        assertEquals(empty, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), "{}"))

        val rename = HistoryOverlayStateDto(HistoryOverlayDto("rename", "c1"))
        assertEquals(RENAME_JSON, HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), rename))
        assertEquals(rename, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), RENAME_JSON))

        val batch = HistoryOverlayStateDto(HistoryOverlayDto("confirmBatchDelete"))
        assertEquals(BATCH_JSON, HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), batch))
        assertEquals(batch, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), BATCH_JSON))

        // Forward-compatible: unknown fields ignored, missing id defaults to null.
        val future = HistoryOverlayJson.decodeFromString(
            HistoryOverlayStateDto.serializer(),
            """{"active":{"kind":"delete"},"future":1}""",
        )
        assertEquals(HistoryOverlayDto("delete"), future.active)
    }

    @Test
    fun openingOneDialogReplacesAnyOtherAndExposesTypedGetters() {
        requireNative()
        val controller = HistoryOverlayController()
        try {
            assertNull(controller.active)
            assertNull(controller.renameConversationId)
            assertNull(controller.deleteConversationId)
            assertFalse(controller.confirmBatchDelete)

            controller.openRename("c1")
            assertEquals(HistoryOverlayDto("rename", "c1"), controller.active)
            assertEquals("c1", controller.renameConversationId)
            assertNull(controller.deleteConversationId)
            assertFalse(controller.confirmBatchDelete)

            controller.openDelete("c2")
            assertEquals(DELETE_JSON, controller.saveJson())
            assertEquals("c2", controller.deleteConversationId)
            assertNull(controller.renameConversationId)

            controller.openBatchDelete()
            assertEquals(BATCH_JSON, controller.saveJson())
            assertTrue(controller.confirmBatchDelete)
            assertNull(controller.deleteConversationId)

            controller.openRename("c3")
            assertEquals(HistoryOverlayDto("rename", "c3"), controller.active)
            assertFalse(controller.confirmBatchDelete)
        } finally {
            controller.close()
        }
    }

    @Test
    fun blankIdsAreIgnoredAndDoNotDismissTheActiveDialog() {
        requireNative()
        val controller = HistoryOverlayController()
        try {
            controller.openRename("c1")
            val before = controller.state
            assertNull("Blank id is ignored by Rust; state unchanged", controller.openRename("   ").takeIf { it != before })
            assertEquals(before, controller.state)
            controller.openDelete("")
            assertEquals(HistoryOverlayDto("rename", "c1"), controller.active)

            controller.openDelete(" c2 ")
            assertEquals(HistoryOverlayDto("delete", " c2 "), controller.active)
            assertEquals("""{"active":{"kind":"delete","conversationId":" c2 "}}""", controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun dismissAndResetCloseAnyOverlayAndAreIdempotent() {
        requireNative()
        val controller = HistoryOverlayController()
        try {
            for (open in listOf<() -> Unit>(
                { controller.openRename("c1") },
                { controller.openDelete("c2") },
                { controller.openBatchDelete() },
            )) {
                open()
                assertNotNull(controller.active)
                controller.dismiss()
                assertNull(controller.active)
                assertEquals(DEFAULT_JSON, controller.saveJson())
                controller.dismiss()
                assertNull(controller.active)
            }
            controller.openBatchDelete()
            controller.reset()
            assertNull(controller.active)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.openRename("c5")
            assertNotNull(controller.active)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        requireNative()
        val controller = HistoryOverlayController()
        try {
            controller.openDelete("c1")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"rename","conversationId":7}"""))
            assertNull(controller.dispatch("""{"type":"delete","conversationId":["c1"]}"""))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Missing id is a valid no-op; unknown fields on valid events are ignored.
            assertEquals(before, controller.dispatch("""{"type":"rename"}"""))
            assertTrue(controller.dispatch("""{"type":"confirmBatchDelete","future":1}""")?.active?.kind == "confirmBatchDelete")
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripsAfterClose() {
        requireNative()
        val blank = HistoryOverlayController("""{"active":{"kind":"delete","conversationId":"  "}}""")
        try {
            assertNull(blank.active)
            assertEquals(DEFAULT_JSON, blank.saveJson())
        } finally {
            blank.close()
        }

        val corrupt = HistoryOverlayController("{not json")
        try {
            assertNull(corrupt.active)
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = HistoryOverlayController("""{"active":{"kind":"rename","conversationId":"c7"}}""")
        val encoded = saved.saveJson()
        assertEquals(RENAME_JSON.replace("c1", "c7"), encoded)
        val restored = checkNotNull(HistoryOverlayController.saver.restore(encoded))
        try {
            assertEquals(HistoryOverlayDto("rename", "c7"), restored.active)
            assertFalse(restored.confirmBatchDelete)
        } finally {
            restored.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(HistoryOverlayController.saver) { with(saverScope) { save(saved) } }
        assertEquals("{}", afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        requireNative()
        val a = HistoryOverlayController()
        val b = HistoryOverlayController()
        try {
            a.openRename("a1")
            b.openDelete("b1")
            assertEquals("a1", a.renameConversationId)
            assertEquals("b1", b.deleteConversationId)

            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertNull(a.active)
            assertNull(a.openRename("late"))
            assertNull(a.openDelete("late"))
            assertNull(a.openBatchDelete())
            assertNull(a.dismiss())

            assertEquals("b1", b.deleteConversationId)
            b.openBatchDelete()
            assertTrue(b.confirmBatchDelete)
        } finally {
            a.close()
            b.close()
        }
    }
}
