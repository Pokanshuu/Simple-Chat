package com.simplechat.app.ui.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM port of the former Rust `favorites_overlays`
 * suite (all 7 tests): 7 independent overlay targets, 16 events, the single
 * sheet invariant, blank-id ignores, reset/close and strict restore.
 */
class FavoriteOverlaysMachineTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"""
    }

    private fun event(eventJson: String): FavoriteOverlayEvent =
        checkNotNull(FavoriteOverlaysMachine.parseEvent(eventJson)) { "valid event: $eventJson" }

    private fun apply(state: FavoriteOverlaysStateDto, eventJson: String): FavoriteOverlaysStateDto =
        FavoriteOverlaysMachine.apply(state, event(eventJson)).also {
            assertTrue("invariant broken by $eventJson: $it", FavoriteOverlaysMachine.invariantsHold(it))
        }

    private fun json(state: FavoriteOverlaysStateDto): String =
        FavoriteOverlaysJson.encodeToString(FavoriteOverlaysStateDto.serializer(), state)

    @Test
    fun default_wire_and_sheet_variants_round_trip() {
        val state = FavoriteOverlaysStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(FavoriteOverlaysMachine.invariantsHold(state))

        val manage = apply(state, """{"type":"openSheet","kind":"manage"}""")
        assertEquals(
            """{"sheet":{"kind":"manage","favoriteId":null},"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}""",
            json(manage),
        )
        val batch = apply(manage, """{"type":"openSheet","kind":"batch","favoriteId":"ignored"}""")
        assertEquals(json(manage).replace("manage", "batch"), json(batch))
        val single = apply(batch, """{"type":"openSheet","kind":"single","favoriteId":"f1"}""")
        assertEquals(
            """{"sheet":{"kind":"single","favoriteId":"f1"},"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}""",
            json(single),
        )
        assertEquals(
            FavoriteOverlaysStateDto(),
            apply(single, """{"type":"closeSheet"}"""),
        )
    }

    @Test
    fun single_sheet_requires_non_blank_id_and_keeps_previous_on_blank() {
        val manage = apply(FavoriteOverlaysStateDto(), """{"type":"openSheet","kind":"manage"}""")
        for (blank in listOf<String?>(null, "", "   ")) {
            val eventJson = if (blank == null) {
                """{"type":"openSheet","kind":"single"}"""
            } else {
                """{"type":"openSheet","kind":"single","favoriteId":"$blank"}"""
            }
            assertEquals(manage, apply(manage, eventJson))
        }
        val single = apply(manage, """{"type":"openSheet","kind":"single","favoriteId":" f1 "}""")
        assertEquals(" f1 ", single.sheet?.favoriteId)
        // Single with blank id does not replace an existing single.
        assertEquals(
            single,
            apply(single, """{"type":"openSheet","kind":"single","favoriteId":"  "}"""),
        )
    }

    @Test
    fun target_ids_open_replace_close_and_ignore_blank() {
        val state = FavoriteOverlaysStateDto()
        val note = apply(state, """{"type":"openNote","favoriteId":"f1"}""")
        assertEquals("f1", note.noteTargetId)
        val note2 = apply(note, """{"type":"openNote","favoriteId":"f2"}""")
        assertEquals("f2", note2.noteTargetId)
        assertEquals(note2, apply(note2, """{"type":"openNote","favoriteId":"  "}"""))
        assertNull(apply(note2, """{"type":"closeNote"}""").noteTargetId)

        val delete = apply(note2, """{"type":"openDelete","favoriteId":"f3"}""")
        assertEquals("f3", delete.deleteTargetId)
        assertEquals("f2", delete.noteTargetId)
        assertEquals(delete, apply(delete, """{"type":"openDelete","favoriteId":""}"""))

        val viewer = apply(delete, """{"type":"openViewer","favoriteId":"f4"}""")
        assertEquals("f4", viewer.viewerFavoriteId)
        assertEquals(viewer, apply(viewer, """{"type":"openViewer"}"""))
        val closed = apply(viewer, """{"type":"closeViewer"}""")
        assertNull(closed.viewerFavoriteId)
        assertEquals("f3", closed.deleteTargetId)
        assertEquals("f2", closed.noteTargetId)
    }

    @Test
    fun boolean_overlays_toggle_independently_and_idempotently() {
        val state = FavoriteOverlaysStateDto()
        val menu = apply(state, """{"type":"openFilterMenu"}""")
        assertTrue(menu.filterMenuOpen)
        assertEquals(menu, apply(menu, """{"type":"openFilterMenu"}"""))
        val folder = apply(menu, """{"type":"openCreateFolder"}""")
        assertTrue(folder.filterMenuOpen && folder.creatingFolder)
        val batch = apply(folder, """{"type":"openBatchDelete"}""")
        assertTrue(batch.filterMenuOpen && batch.creatingFolder && batch.batchDeleteOpen)
        val closed = apply(batch, """{"type":"closeFilterMenu"}""")
        assertFalse(closed.filterMenuOpen)
        assertTrue(closed.creatingFolder && closed.batchDeleteOpen)
        val closed2 = apply(closed, """{"type":"closeCreateFolder"}""")
        assertFalse(closed2.creatingFolder)
        assertTrue(closed2.batchDeleteOpen)
        val closed3 = apply(closed2, """{"type":"closeBatchDelete"}""")
        assertEquals(state, closed3)
    }

    @Test
    fun reset_and_close_forget_every_overlay_idempotently() {
        var full = apply(FavoriteOverlaysStateDto(), """{"type":"openSheet","kind":"single","favoriteId":"f1"}""")
        full = apply(full, """{"type":"openFilterMenu"}""")
        full = apply(full, """{"type":"openCreateFolder"}""")
        full = apply(full, """{"type":"openNote","favoriteId":"f2"}""")
        full = apply(full, """{"type":"openDelete","favoriteId":"f3"}""")
        full = apply(full, """{"type":"openViewer","favoriteId":"f4"}""")
        full = apply(full, """{"type":"openBatchDelete"}""")
        for (kind in listOf("reset", "close")) {
            val cleared = apply(full, """{"type":"$kind"}""")
            assertEquals(FavoriteOverlaysStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformed_events_are_rejected_without_mutating_state() {
        val state = apply(FavoriteOverlaysStateDto(), """{"type":"openNote","favoriteId":"f1"}""")
        val snapshot = state
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"openSheet"}""",
            """{"type":"openSheet","kind":"nope"}""",
            """{"type":"openNote","favoriteId":7}""",
            """{"type":"openViewer","favoriteId":["f"]}""",
            """{"type":"openNote","favoriteId":null}""",
            """[]""",
        )) {
            assertNull("should reject $bad", FavoriteOverlaysMachine.parseEvent(bad))
            // Parsing fails before any transition; the caller's immutable
            // snapshot is still the same object/value.
            assertEquals("rejected event must not change state", snapshot, state)
        }
        // Missing optional ids default safely.
        val missing = FavoriteOverlaysMachine.parseEvent("""{"type":"openSheet","kind":"manage"}""")
        assertNotNull(missing)
        val applied = FavoriteOverlaysMachine.apply(state, missing!!)
        assertEquals(FavoriteSheetKinds.MANAGE, applied.sheet?.kind)
        assertEquals("f1", applied.noteTargetId)
        // Missing note id is a valid blank no-op.
        assertEquals(
            state,
            FavoriteOverlaysMachine.apply(state, event("""{"type":"openNote"}""")),
        )
        // Unknown fields on valid events are ignored.
        val next = FavoriteOverlaysMachine.apply(
            state,
            event("""{"type":"openBatchDelete","future":1}"""),
        )
        assertTrue(next.batchDeleteOpen)
    }

    @Test
    fun restore_normalizes_blank_ids_and_rejects_bad_shapes() {
        assertEquals(
            FavoriteOverlaysStateDto(),
            FavoriteOverlaysMachine.restore("  "),
        )
        assertEquals(
            FavoriteOverlaysStateDto(),
            FavoriteOverlaysMachine.restore("{}"),
        )
        for (bad in listOf(
            "[]",
            "{bad",
            """{"viewerFavoriteId":5}""",
            """{"sheet":{"kind":"nope","favoriteId":null}}""",
            """{"filterMenuOpen":"yes"}""",
        )) {
            assertEquals("bad restore $bad", FavoriteOverlaysStateDto(), FavoriteOverlaysMachine.restore(bad))
        }

        val blankSingle = FavoriteOverlaysMachine.restore(
            """{"sheet":{"kind":"single","favoriteId":"  "},"noteTargetId":" ","deleteTargetId":"","viewerFavoriteId":"f4","future":1}""",
        )
        assertNull(blankSingle.sheet)
        assertNull(blankSingle.noteTargetId)
        assertNull(blankSingle.deleteTargetId)
        assertEquals("f4", blankSingle.viewerFavoriteId)
        assertTrue(FavoriteOverlaysMachine.invariantsHold(blankSingle))

        val normalized = FavoriteOverlaysMachine.restore(
            """{"sheet":{"kind":"manage","favoriteId":"f1"},"batchDeleteOpen":true}""",
        )
        assertNotNull(normalized.sheet)
        assertNull(normalized.sheet?.favoriteId)
        assertTrue(normalized.batchDeleteOpen)
        assertTrue(FavoriteOverlaysMachine.invariantsHold(normalized))
    }
}
