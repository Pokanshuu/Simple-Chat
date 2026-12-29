package com.simplechat.app.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behaviour tests for the Kotlin history-drawer modal target state
 * machine and its controller (formerly Rust `chat_ui::history_overlays`,
 * registry 15).
 *
 * Ported from the former Rust `history_overlays` tests (wire shapes, single
 * active overlay, replacement, blank ids, dismiss/close, restore
 * normalization and bad shapes) plus the former JNI-backed controller tests
 * (DTO JSON, typed getters, Saver round-trip, independent controllers). The
 * JSON event protocol tests (malformed event JSON / unknown `type`) are no
 * longer applicable because events are typed Kotlin values; their invalid
 * payload counterparts are covered through restore normalization below.
 */
class HistoryOverlayControllerTest {
    private companion object {
        /** Canonical default saved snapshot, byte-identical to the former Rust `to_json`. */
        const val DEFAULT_JSON = """{"active":null}"""

        /** Direct encoding of the empty DTO through [HistoryOverlayJson] (nulls omitted). */
        const val EMPTY_DTO_JSON = "{}"

        const val RENAME_JSON = """{"active":{"kind":"rename","conversationId":"c1"}}"""
        const val DELETE_JSON = """{"active":{"kind":"delete","conversationId":"c2"}}"""
        const val BATCH_JSON = """{"active":{"kind":"confirmBatchDelete"}}"""
    }

    private fun apply(state: HistoryOverlayStateDto, event: HistoryOverlayEvent): HistoryOverlayStateDto {
        val next = state.apply(event)
        assertTrue("invariant broken by $event: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    private fun rename(state: HistoryOverlayStateDto, id: String): HistoryOverlayStateDto =
        apply(state, HistoryOverlayEvent.Rename(id))

    private fun delete(state: HistoryOverlayStateDto, id: String): HistoryOverlayStateDto =
        apply(state, HistoryOverlayEvent.Delete(id))

    private fun confirm(state: HistoryOverlayStateDto): HistoryOverlayStateDto =
        apply(state, HistoryOverlayEvent.ConfirmBatchDelete)

    private fun dismiss(state: HistoryOverlayStateDto): HistoryOverlayStateDto =
        apply(state, HistoryOverlayEvent.Dismiss)

    private fun close(state: HistoryOverlayStateDto): HistoryOverlayStateDto =
        apply(state, HistoryOverlayEvent.Close)

    private fun allEvents(): List<HistoryOverlayEvent> = listOf(
        HistoryOverlayEvent.Rename(""),
        HistoryOverlayEvent.Rename("   "),
        HistoryOverlayEvent.Rename("c1"),
        HistoryOverlayEvent.Rename(" c1 "),
        HistoryOverlayEvent.Delete(""),
        HistoryOverlayEvent.Delete("c2"),
        HistoryOverlayEvent.ConfirmBatchDelete,
        HistoryOverlayEvent.Dismiss,
        HistoryOverlayEvent.Close,
    )

    @Test
    fun defaultAndOverlayDtoMatchRustWireShape() {
        val empty = HistoryOverlayStateDto()
        // The DTO encoder omits nulls, while restore accepts `{}` and the
        // canonical `{"active":null}` from the former Rust snapshot.
        assertEquals(EMPTY_DTO_JSON, HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), empty))
        assertEquals(empty, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), EMPTY_DTO_JSON))

        val rename = HistoryOverlayStateDto(HistoryOverlayDto("rename", "c1"))
        assertEquals(RENAME_JSON, HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), rename))
        assertEquals(rename, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), RENAME_JSON))

        val delete = HistoryOverlayStateDto(HistoryOverlayDto("delete", "c2"))
        assertEquals(DELETE_JSON, HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), delete))
        assertEquals(delete, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), DELETE_JSON))

        val batch = HistoryOverlayStateDto(HistoryOverlayDto("confirmBatchDelete"))
        assertEquals(BATCH_JSON, HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), batch))
        assertEquals(batch, HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), BATCH_JSON))

        // Forward-compatible: unknown fields ignored, missing id defaults to null.
        val future = HistoryOverlayJson.decodeFromString(
            HistoryOverlayStateDto.serializer(),
            """{"active":{"kind":"delete"},"future":1}""",
        )
        assertEquals(HistoryOverlayDto("delete"), future.active)

        // A fresh controller exposes the default snapshot (canonical Rust shape) and getters.
        val controller = HistoryOverlayController()
        assertEquals(DEFAULT_JSON, controller.saveJson())
        assertEquals(HistoryOverlayStateDto(), controller.state)
        assertNull(controller.active)
        assertNull(controller.renameConversationId)
        assertNull(controller.deleteConversationId)
        assertFalse(controller.confirmBatchDelete)

        // Open rename shape on the live controller.
        controller.openRename("c1")
        assertEquals(RENAME_JSON, controller.saveJson())
        assertEquals(HistoryOverlayDto("rename", "c1"), controller.active)
        controller.openDelete("c2")
        assertEquals(DELETE_JSON, controller.saveJson())
        controller.openBatchDelete()
        assertEquals(BATCH_JSON, controller.saveJson())
    }

    @Test
    fun openingOneDialogReplacesAnyOtherAndExposesTypedGetters() {
        val controller = HistoryOverlayController()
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
        assertNull(controller.renameConversationId)

        controller.openRename("c3")
        assertEquals(HistoryOverlayDto("rename", "c3"), controller.active)
        assertFalse(controller.confirmBatchDelete)
        assertNull(controller.deleteConversationId)

        // Only one overlay is ever active: every open replaces the previous one.
        val state = HistoryOverlayStateDto()
        val a = rename(state, "c1")
        val b = delete(a, "c2")
        assertEquals(HistoryOverlayDto("delete", "c2"), b.active)
        val c = confirm(b)
        assertEquals(HistoryOverlayDto("confirmBatchDelete"), c.active)
        val d = rename(c, "c3")
        assertEquals(HistoryOverlayDto("rename", "c3"), d.active)
    }

    @Test
    fun openingSameKindWithAnotherIdReplacesTarget() {
        val first = rename(HistoryOverlayStateDto(), "c1")
        val second = rename(first, "c2")
        assertEquals(HistoryOverlayDto("rename", "c2"), second.active)
        val del1 = delete(second, "c9")
        val del2 = delete(del1, "c10")
        assertEquals(HistoryOverlayDto("delete", "c10"), del2.active)

        // Also through the controller.
        val controller = HistoryOverlayController()
        controller.openRename("c1")
        controller.openRename("c2")
        assertEquals("c2", controller.renameConversationId)
        controller.openDelete("c9")
        controller.openDelete("c10")
        assertEquals("c10", controller.deleteConversationId)
    }

    @Test
    fun blankIdsAreIgnoredAndDoNotDismissTheActiveDialog() {
        val state = HistoryOverlayStateDto()
        assertEquals(state, rename(state, ""))
        assertEquals(state, rename(state, "   "))
        assertEquals(state, delete(state, "\t\n"))
        // Blank id does not dismiss or replace an already-open dialog.
        val open = delete(state, "c1")
        assertEquals(open, rename(open, "  "))
        assertEquals(open, delete(open, ""))
        // Typed event defaults mirror the former optional wire id: blank no-op.
        assertEquals(open, apply(open, HistoryOverlayEvent.Rename()))
        assertEquals(open, apply(open, HistoryOverlayEvent.Delete()))
        // Non-blank ids are kept verbatim (not trimmed).
        val verbatim = rename(state, " c1 ")
        assertEquals(HistoryOverlayDto("rename", " c1 "), verbatim.active)

        val controller = HistoryOverlayController()
        controller.openRename("c1")
        val before = controller.state
        assertEquals("blank id leaves state unchanged", before, controller.openRename("   "))
        assertEquals(before, controller.state)
        controller.openDelete("")
        assertEquals(HistoryOverlayDto("rename", "c1"), controller.active)

        controller.openDelete(" c2 ")
        assertEquals(HistoryOverlayDto("delete", " c2 "), controller.active)
        assertEquals("""{"active":{"kind":"delete","conversationId":" c2 "}}""", controller.saveJson())
    }

    @Test
    fun dismissAndResetCloseAnyOverlayAndAreIdempotent() {
        val state = HistoryOverlayStateDto()
        for (opened in listOf(rename(state, "c1"), delete(state, "c2"), confirm(state))) {
            assertNotNull(opened.active)
            assertEquals(state, dismiss(opened))
            assertEquals(state, dismiss(dismiss(opened)))
            assertEquals(state, close(opened))
            assertEquals(state, close(close(opened)))
        }
        assertEquals(state, dismiss(state))
        assertEquals(state, close(state))
        // Dismiss only closes; a next open works normally.
        assertEquals(HistoryOverlayDto("confirmBatchDelete"), confirm(dismiss(rename(state, "c1"))).active)
        assertEquals(HistoryOverlayDto("rename", "c2"), rename(close(rename(state, "c1")), "c2").active)

        val controller = HistoryOverlayController()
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
        // Reset and dismiss are interchangeable for clearing, but reset also
        // clears any future state; both leave the controller usable.
        controller.reset()
        controller.reset()
        assertNull(controller.active)
    }

    @Test
    fun closeResetsRegardlessOfActiveOverlayAndIsIdempotent() {
        val state = rename(confirm(delete(HistoryOverlayStateDto(), "c1")), "c2")
        val closed = close(state)
        assertEquals(HistoryOverlayStateDto(), closed)
        assertEquals(EMPTY_DTO_JSON, HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), closed))
        assertEquals(closed, close(closed))
        assertTrue(closed.invariantsHold())
        // The former controller `reset` (wire `close`) did the same thing.
        val controller = HistoryOverlayController()
        controller.openBatchDelete()
        controller.reset()
        assertEquals(DEFAULT_JSON, controller.saveJson())
        assertNull(controller.active)
        controller.openRename("c5")
        assertNotNull(controller.active)
    }

    @Test
    fun invalidRestoreShapesAndUnknownKindsFallBackToDefaults() {
        for (bad in listOf(
            "[]",
            "not json",
            "{bad",
            "null",
            "5",
            """{"active":5}""",
            """{"active":[]}""",
            """{"active":{"kind":"unknown"}}""",
            """{"active":{"kind":"rename","conversationId":7}}""",
            """{"active":{"kind":"delete","conversationId":["c1"]}}""",
            """{"active":{"kind":"rename"}}""",
        )) {
            val fallback = HistoryOverlayController(bad)
            assertNull("fallback for $bad", fallback.active)
            assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
            assertTrue(fallback.state.invariantsHold())
        }
        // Same through the companion restore / Saver entry points.
        for (bad in listOf("", "   ", "{not json", "[]")) {
            assertNull(HistoryOverlayController.restore(bad).active)
            assertEquals(DEFAULT_JSON, checkNotNull(HistoryOverlayController.saver.restore(bad)).saveJson())
        }
        assertNull(HistoryOverlayController.restore(null).active)
        assertEquals(DEFAULT_JSON, checkNotNull(HistoryOverlayController.saver.restore(DEFAULT_JSON)).saveJson())
    }

    @Test
    fun restoreNormalizesBlankIdsUnknownFieldsAndStrayBatchIds() {
        // Blank delete id normalizes to the default snapshot.
        val blank = HistoryOverlayController("""{"active":{"kind":"delete","conversationId":"  "}}""")
        assertNull(blank.active)
        assertEquals(DEFAULT_JSON, blank.saveJson())

        // Unknown fields on the snapshot and inside the overlay are ignored.
        val rename = HistoryOverlayController("""{"active":{"kind":"rename","conversationId":"c7","future":1},"future":true}""")
        assertEquals(HistoryOverlayDto("rename", "c7"), rename.active)
        assertEquals(RENAME_JSON.replace("c1", "c7"), rename.saveJson())

        // Non-blank ids are kept verbatim.
        val verbatim = HistoryOverlayController("""{"active":{"kind":"delete","conversationId":" c2 "}}""")
        assertEquals(HistoryOverlayDto("delete", " c2 "), verbatim.active)
        assertEquals("""{"active":{"kind":"delete","conversationId":" c2 "}}""", verbatim.saveJson())

        // Batch confirmation carries no target id; a stray id is dropped.
        val batch = HistoryOverlayController("""{"active":{"kind":"confirmBatchDelete"}}""")
        assertEquals(HistoryOverlayDto("confirmBatchDelete"), batch.active)
        assertEquals(BATCH_JSON, batch.saveJson())
        val batchWithId = HistoryOverlayController("""{"active":{"kind":"confirmBatchDelete","conversationId":"c1"}}""")
        assertEquals(HistoryOverlayDto("confirmBatchDelete"), batchWithId.active)
        assertEquals(BATCH_JSON, batchWithId.saveJson())

        // The legacy Rust default `{"active":null}` restores as the default.
        assertEquals(DEFAULT_JSON, HistoryOverlayController(DEFAULT_JSON).saveJson())
        assertEquals(DEFAULT_JSON, HistoryOverlayController(EMPTY_DTO_JSON).saveJson())

        // After restore, transitions behave like on a fresh state.
        rename.openDelete("c9")
        assertEquals(HistoryOverlayDto("delete", "c9"), rename.active)
        assertTrue(batch.confirmBatchDelete)
        batch.dismiss()
        assertNull(batch.active)
    }

    @Test
    fun restoreRoundTripsThroughSaveJsonAndSaver() {
        val saved = HistoryOverlayController("""{"active":{"kind":"rename","conversationId":"c7"}}""")
        val encoded = saved.saveJson()
        assertEquals(RENAME_JSON.replace("c1", "c7"), encoded)

        // Companion Saver, companion restore and primary constructor all round-trip.
        val fromSaver = checkNotNull(HistoryOverlayController.saver.restore(encoded))
        assertEquals(HistoryOverlayDto("rename", "c7"), fromSaver.active)
        assertFalse(fromSaver.confirmBatchDelete)
        assertEquals(encoded, fromSaver.saveJson())

        val fromRestore = HistoryOverlayController.restore(encoded)
        assertEquals(encoded, fromRestore.saveJson())
        val fromCtor = HistoryOverlayController(encoded)
        assertEquals(encoded, fromCtor.saveJson())

        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        val savedAgain = with(HistoryOverlayController.saver) { with(saverScope) { save(saved) } }
        assertEquals(encoded, savedAgain)

        // A restored controller is a fresh, independent state machine.
        fromRestore.dismiss()
        assertNull(fromRestore.active)
        assertEquals(encoded, HistoryOverlayController.restore(encoded).saveJson())
        assertEquals(encoded, saved.saveJson())
    }

    @Test
    fun everyEventFromEveryStateHoldsInvariantsAndNormalizes() {
        val states = listOf(
            HistoryOverlayStateDto(),
            HistoryOverlayStateDto(HistoryOverlayDto("rename", "c1")),
            HistoryOverlayStateDto(HistoryOverlayDto("delete", "c2")),
            HistoryOverlayStateDto(HistoryOverlayDto("confirmBatchDelete")),
            HistoryOverlayStateDto(HistoryOverlayDto("confirmBatchDelete", "stray")),
            HistoryOverlayStateDto(HistoryOverlayDto("rename", "  ")),
            HistoryOverlayStateDto(HistoryOverlayDto("delete")),
            HistoryOverlayStateDto(HistoryOverlayDto("unknown", "c1")),
        )
        for (raw in states) {
            val normalized = raw.normalized()
            assertTrue("normalized state must hold invariants: $raw -> $normalized", normalized.invariantsHold())
            assertEquals("normalization is idempotent", normalized, normalized.normalized())
            for (event in allEvents()) {
                val next = apply(raw, event)
                assertEquals("idempotent normalization for $raw / $event", next, next.normalized())
            }
            // Dismiss/Close always land on the default snapshot; opening always
            // produces a single valid target.
            assertEquals(HistoryOverlayStateDto(), apply(raw, HistoryOverlayEvent.Dismiss))
            assertEquals(HistoryOverlayStateDto(), apply(raw, HistoryOverlayEvent.Close))
            assertEquals(HistoryOverlayDto("confirmBatchDelete"), apply(raw, HistoryOverlayEvent.ConfirmBatchDelete).active)
            assertEquals(HistoryOverlayDto("rename", "c9"), apply(raw, HistoryOverlayEvent.Rename("c9")).active)
            assertEquals(HistoryOverlayDto("delete", "c9"), apply(raw, HistoryOverlayEvent.Delete("c9")).active)
        }

        // Blank-id events never disturb an existing valid target.
        val open = HistoryOverlayStateDto(HistoryOverlayDto("delete", "c2"))
        for (event in listOf(
            HistoryOverlayEvent.Rename(""),
            HistoryOverlayEvent.Rename("  "),
            HistoryOverlayEvent.Delete(""),
            HistoryOverlayEvent.Delete("\t\n"),
        )) {
            assertEquals(open, apply(open, event))
        }

        // Validity itself: rename/delete need a non-blank id, batch never does.
        assertTrue(HistoryOverlayDto("rename", "c1").isValid())
        assertTrue(HistoryOverlayDto("delete", "c1").isValid())
        assertTrue(HistoryOverlayDto("confirmBatchDelete").isValid())
        assertFalse(HistoryOverlayDto("rename", "  ").isValid())
        assertFalse(HistoryOverlayDto("delete").isValid())
        assertFalse(HistoryOverlayDto("unknown", "c1").isValid())
        assertFalse(HistoryOverlayDto().isValid())
    }

    @Test
    fun controllersOwnIndependentState() {
        val a = HistoryOverlayController()
        val b = HistoryOverlayController()
        a.openRename("a1")
        b.openDelete("b1")
        assertEquals("a1", a.renameConversationId)
        assertEquals("b1", b.deleteConversationId)
        assertNull(a.deleteConversationId)
        assertNull(b.renameConversationId)

        a.dismiss()
        assertNull(a.active)
        assertEquals("b1", b.deleteConversationId)
        b.openBatchDelete()
        assertTrue(b.confirmBatchDelete)
        assertNull(b.deleteConversationId)
        // Dismissed controllers keep accepting events (no closed handle anymore).
        a.openRename("late")
        assertEquals("late", a.renameConversationId)
        assertTrue(b.confirmBatchDelete)
        assertNull(b.deleteConversationId)
        assertNull(a.deleteConversationId)
    }
}
