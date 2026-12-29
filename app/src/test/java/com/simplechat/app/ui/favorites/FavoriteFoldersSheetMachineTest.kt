package com.simplechat.app.ui.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM port of the former Rust `favorite_folders_sheet` suite (all 9 tests):
 * deduplicated first-seen `checked`, create/rename/delete targets, `nameError`,
 * the closing latch and strict restore.
 */
class FavoriteFoldersSheetMachineTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"checked":[],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}"""
    }

    private fun event(eventJson: String): FavoriteFoldersSheetEvent =
        checkNotNull(FavoriteFoldersSheetMachine.parseEvent(eventJson)) { "valid event: $eventJson" }

    private fun apply(
        state: FavoriteFoldersSheetStateDto,
        eventJson: String,
    ): FavoriteFoldersSheetStateDto =
        FavoriteFoldersSheetMachine.apply(state, event(eventJson)).also {
            assertTrue("invariant broken by $eventJson: $it", FavoriteFoldersSheetMachine.invariantsHold(it))
        }

    private fun json(state: FavoriteFoldersSheetStateDto): String =
        FavoriteFoldersSheetJson.encodeToString(FavoriteFoldersSheetStateDto.serializer(), state)

    @Test
    fun default_wire_and_seed_json_round_trip() {
        val state = FavoriteFoldersSheetStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(FavoriteFoldersSheetMachine.invariantsHold(state))

        val seeded = FavoriteFoldersSheetMachine.restore("""{"checked":["a","b"]}""")
        assertEquals(listOf("a", "b"), seeded.checked)
        assertFalse(seeded.creating || seeded.closing || seeded.nameError)
        assertNull(seeded.renameTargetId)
        assertTrue(FavoriteFoldersSheetMachine.invariantsHold(seeded))
        assertEquals(
            """{"checked":["a","b"],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}""",
            json(seeded),
        )
    }

    @Test
    fun set_checked_dedups_preserves_order_and_drops_blank_ids() {
        val state = FavoriteFoldersSheetStateDto()
        val seeded = apply(
            state,
            """{"type":"setChecked","ids":["b","a","b","  ","","c","a"]}""",
        )
        assertEquals(listOf("b", "a", "c"), seeded.checked)
        assertTrue(FavoriteFoldersSheetMachine.invariantsHold(seeded))
        val cleared = apply(seeded, """{"type":"setChecked","ids":[]}""")
        assertTrue(cleared.checked.isEmpty())
    }

    @Test
    fun toggle_adds_removes_and_ignores_blank_ids() {
        val state = apply(FavoriteFoldersSheetStateDto(), """{"type":"setChecked","ids":["a"]}""")
        val added = apply(state, """{"type":"toggle","id":"b"}""")
        assertEquals(listOf("a", "b"), added.checked)
        val removed = apply(added, """{"type":"toggle","id":"a"}""")
        assertEquals(listOf("b"), removed.checked)
        assertEquals(removed, apply(removed, """{"type":"toggle","id":"  "}"""))
        assertEquals(removed, apply(removed, """{"type":"toggle"}"""))
        val emptyId = apply(removed, """{"type":"toggle","id":""}""")
        assertEquals(removed, emptyId)
    }

    @Test
    fun create_rename_delete_targets_open_close_and_ignore_blanks() {
        val state = FavoriteFoldersSheetStateDto()
        val creating = apply(state, """{"type":"openCreate"}""")
        assertTrue(creating.creating)
        assertEquals(creating, apply(creating, """{"type":"openCreate"}"""))
        assertFalse(apply(creating, """{"type":"closeCreate"}""").creating)

        val renaming = apply(state, """{"type":"openRename","folderId":"f1"}""")
        assertEquals("f1", renaming.renameTargetId)
        val renamedNext = apply(renaming, """{"type":"openRename","folderId":"f2"}""")
        assertEquals("f2", renamedNext.renameTargetId)
        assertEquals(renamedNext, apply(renamedNext, """{"type":"openRename","folderId":"  "}"""))
        assertNull(apply(renamedNext, """{"type":"closeRename"}""").renameTargetId)

        val deleting = apply(renamedNext, """{"type":"openDelete","folderId":"f3"}""")
        assertEquals("f3", deleting.deleteTargetId)
        assertEquals("f2", deleting.renameTargetId)
        assertEquals(deleting, apply(deleting, """{"type":"openDelete","folderId":""}"""))
        val closed = apply(deleting, """{"type":"closeDelete"}""")
        assertNull(closed.deleteTargetId)
        assertEquals("f2", closed.renameTargetId)
    }

    @Test
    fun name_error_is_independent_and_cleared_only_by_explicit_false_or_reset() {
        val state = apply(FavoriteFoldersSheetStateDto(), """{"type":"openCreate"}""")
        val failed = apply(state, """{"type":"setNameError","value":true}""")
        assertTrue(failed.nameError && failed.creating)
        val fixed = apply(failed, """{"type":"setNameError","value":false}""")
        assertFalse(fixed.nameError)
        assertTrue(fixed.creating)
    }

    @Test
    fun closing_latch_guards_opens_and_toggles_but_clears_and_closes_still_work() {
        val state = apply(FavoriteFoldersSheetStateDto(), """{"type":"setChecked","ids":["a"]}""")
        val closing = apply(state, """{"type":"beginClosing"}""")
        assertTrue(closing.closing)
        assertEquals(closing, apply(closing, """{"type":"beginClosing"}"""))

        // Opens/toggles are ignored once closing started.
        assertEquals(closing, apply(closing, """{"type":"openCreate"}"""))
        assertEquals(closing, apply(closing, """{"type":"openRename","folderId":"f1"}"""))
        assertEquals(closing, apply(closing, """{"type":"openDelete","folderId":"f1"}"""))
        assertEquals(closing, apply(closing, """{"type":"toggle","id":"b"}"""))
        assertEquals(listOf("z"), apply(closing, """{"type":"setChecked","ids":["z"]}""").checked)

        // Close events still clear an already-open target.
        val open = apply(state, """{"type":"openRename","folderId":"f1"}""")
        val openClosing = apply(open, """{"type":"beginClosing"}""")
        assertNull(apply(openClosing, """{"type":"closeRename"}""").renameTargetId)
    }

    @Test
    fun reset_and_close_forget_everything_idempotently() {
        var full = apply(FavoriteFoldersSheetStateDto(), """{"type":"setChecked","ids":["a","b"]}""")
        full = apply(full, """{"type":"openCreate"}""")
        full = apply(full, """{"type":"openRename","folderId":"f1"}""")
        full = apply(full, """{"type":"openDelete","folderId":"f2"}""")
        full = apply(full, """{"type":"setNameError","value":true}""")
        for (kind in listOf("reset", "close")) {
            val cleared = apply(full, """{"type":"$kind"}""")
            assertEquals(FavoriteFoldersSheetStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformed_events_are_rejected_without_mutating_state() {
        val state = apply(FavoriteFoldersSheetStateDto(), """{"type":"setChecked","ids":["a"]}""")
        val snapshot = state
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"setChecked","ids":"a"}""",
            """{"type":"setChecked","ids":["a",7]}""",
            """{"type":"setNameError","value":"yes"}""",
            """{"type":"openRename","folderId":7}""",
            """{"type":"toggle","id":null}""",
            """{"type":"setChecked","ids":null}""",
            """[]""",
        )) {
            assertNull("should reject $bad", FavoriteFoldersSheetMachine.parseEvent(bad))
            assertEquals("rejected event must not change state", snapshot, state)
        }
        // Missing optional ids are blank no-ops; unknown fields ignored.
        assertEquals(
            state,
            FavoriteFoldersSheetMachine.apply(state, event("""{"type":"openRename"}""")),
        )
        assertEquals(
            state,
            FavoriteFoldersSheetMachine.apply(state, event("""{"type":"openDelete"}""")),
        )
        assertEquals(
            state,
            FavoriteFoldersSheetMachine.apply(state, event("""{"type":"toggle"}""")),
        )
        val next = FavoriteFoldersSheetMachine.apply(
            state,
            event("""{"type":"openCreate","future":1}"""),
        )
        assertTrue(next.creating)
        assertEquals(listOf("a"), next.checked)
    }

    @Test
    fun restore_normalizes_checked_and_targets_and_rejects_bad_shapes() {
        assertEquals(FavoriteFoldersSheetStateDto(), FavoriteFoldersSheetMachine.restore("  "))
        for (bad in listOf(
            "[]",
            "{bad",
            """{"checked":"a"}""",
            """{"checked":[1]}""",
            """{"creating":1}""",
            """{"renameTargetId":5}""",
            """{"checked":null}""",
            """{"nameError":null}""",
        )) {
            assertEquals("bad restore $bad", FavoriteFoldersSheetStateDto(), FavoriteFoldersSheetMachine.restore(bad))
        }

        val restored = FavoriteFoldersSheetMachine.restore(
            """{"checked":["a"," ","a","b"],"creating":true,"renameTargetId":"  ","deleteTargetId":"f2","nameError":true,"closing":true,"future":1}""",
        )
        assertEquals(listOf("a", "b"), restored.checked)
        assertTrue(restored.creating && restored.nameError && restored.closing)
        assertNull(restored.renameTargetId)
        assertEquals("f2", restored.deleteTargetId)
        assertTrue(FavoriteFoldersSheetMachine.invariantsHold(restored))
    }
}
