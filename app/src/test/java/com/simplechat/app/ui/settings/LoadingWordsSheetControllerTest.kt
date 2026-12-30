package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin loading-words sheet
 * state machine and controller (formerly Rust `chat_ui::loading_words_sheet`).
 *
 * Ported one-for-one from the former Rust tests
 * (`default_and_edit_targets_include_meaningful_empty_add_mode`,
 * `delete_target_requires_nonblank_word`,
 * `edit_and_delete_dialogs_are_mutually_exclusive`,
 * `reset_and_close_clear_both_targets_idempotently`,
 * `malformed_events_are_rejected_without_mutating_state`,
 * `restore_normalizes_conflicts_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (add mode `""`, delete target, blank delete drop,
 * whitespace edit normalization, closed flag, Saver, independent controllers).
 */
class LoadingWordsSheetControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"editingWord":null,"deletingWord":null}"""
    }

    private fun LoadingWordsSheetStateDto.applyJson(json: String): LoadingWordsSheetStateDto? =
        parseLoadingWordsSheetEvent(json)?.let { apply(it) }

    private fun LoadingWordsSheetStateDto.toJson(): String =
        LoadingWordsSheetJson.encodeToString(LoadingWordsSheetStateDto.serializer(), this)

    private fun restore(json: String): LoadingWordsSheetStateDto? = decodeLoadingWordsSheetState(json)

    private fun applyChecked(state: LoadingWordsSheetStateDto, json: String): LoadingWordsSheetStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports (6) ──────────────────────────────────────────────────

    @Test
    fun defaultAndEditTargetsIncludeMeaningfulEmptyAddMode() {
        val state = LoadingWordsSheetStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())

        val add = applyChecked(state, """{"type":"editWord","word":""}""")
        assertEquals("", add.editingWord)
        assertNull(add.deletingWord)
        assertEquals("""{"editingWord":"","deletingWord":null}""", add.toJson())
        assertEquals(add, restore(add.toJson()))

        val edit = applyChecked(state, """{"type":"editWord","word":"Loading"}""")
        assertEquals("""{"editingWord":"Loading","deletingWord":null}""", edit.toJson())
        assertEquals(edit, restore(edit.toJson()))
        // Word text is stored verbatim, surrounding spaces included.
        val padded = applyChecked(state, """{"type":"editWord","word":"  Loading  "}""")
        assertEquals("  Loading  ", padded.editingWord)
        assertEquals(padded, restore(padded.toJson()))

        // Re-targeting replaces the editor target; closing clears it.
        val retarget = applyChecked(edit, """{"type":"editWord","word":""}""")
        assertEquals("", retarget.editingWord)
        val closed = applyChecked(retarget, """{"type":"closeEdit"}""")
        assertEquals(DEFAULT_JSON, closed.toJson())
        assertEquals(closed, applyChecked(closed, """{"type":"closeEdit"}"""))
    }

    @Test
    fun deleteTargetRequiresNonblankWord() {
        val state = applyChecked(LoadingWordsSheetStateDto(), """{"type":"deleteWord","word":"Thinking"}""")
        assertEquals("""{"editingWord":null,"deletingWord":"Thinking"}""", state.toJson())
        assertNull(state.editingWord)
        assertEquals(state, restore(state.toJson()))
        val closed = applyChecked(state, """{"type":"closeDelete"}""")
        assertEquals(DEFAULT_JSON, closed.toJson())
        assertEquals(closed, applyChecked(closed, """{"type":"closeDelete"}"""))
        // Blank delete targets are dropped by normalization.
        val blank = applyChecked(state, """{"type":"deleteWord","word":"   "}""")
        assertEquals(DEFAULT_JSON, blank.toJson())
        assertNull(blank.editingWord)
        assertNull(blank.deletingWord)
        // An empty delete target is blank too and drops the target.
        assertEquals(DEFAULT_JSON, applyChecked(state, """{"type":"deleteWord","word":""}""").toJson())
        // A whitespace-only edit target normalizes to add mode, not a word.
        val blankEdit = applyChecked(state, """{"type":"editWord","word":"   "}""")
        assertEquals("""{"editingWord":"","deletingWord":null}""", blankEdit.toJson())
        // Non-blank delete target text is kept verbatim (spaces included).
        val padded = applyChecked(LoadingWordsSheetStateDto(), """{"type":"deleteWord","word":" Thinking "}""")
        assertEquals(" Thinking ", padded.deletingWord)
    }

    @Test
    fun editAndDeleteDialogsAreMutuallyExclusive() {
        val editing = applyChecked(LoadingWordsSheetStateDto(), """{"type":"editWord","word":"Loading"}""")
        val deleting = applyChecked(editing, """{"type":"deleteWord","word":"Loading"}""")
        assertEquals("""{"editingWord":null,"deletingWord":"Loading"}""", deleting.toJson())
        val editingAgain = applyChecked(deleting, """{"type":"editWord","word":""}""")
        assertEquals("""{"editingWord":"","deletingWord":null}""", editingAgain.toJson())
        // Closing the edit target leaves no stale delete target.
        assertEquals(DEFAULT_JSON, applyChecked(editingAgain, """{"type":"closeEdit"}""").toJson())
        // Closing delete while editing is a no-op.
        assertEquals(editingAgain, applyChecked(editingAgain, """{"type":"closeDelete"}"""))
        // Opening delete while editing closes the editor (even when delete is blank).
        assertEquals(DEFAULT_JSON, applyChecked(editing, """{"type":"deleteWord","word":"  "}""").toJson())
    }

    @Test
    fun resetAndCloseClearBothTargetsIdempotently() {
        for (state in listOf(
            applyChecked(LoadingWordsSheetStateDto(), """{"type":"editWord","word":""}"""),
            applyChecked(LoadingWordsSheetStateDto(), """{"type":"editWord","word":"Loading"}"""),
            applyChecked(LoadingWordsSheetStateDto(), """{"type":"deleteWord","word":"Loading"}"""),
        )) {
            for (kind in listOf("reset", "close")) {
                val cleared = applyChecked(state, """{"type":"$kind"}""")
                assertEquals(LoadingWordsSheetStateDto(), cleared)
                assertEquals(DEFAULT_JSON, cleared.toJson())
                assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
            }
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = applyChecked(LoadingWordsSheetStateDto(), """{"type":"editWord","word":"Loading"}""")
        val expected = state.copy()
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"editWord"}""",
            """{"type":"editWord","word":7}""",
            """{"type":"editWord","word":null}""",
            """{"type":"editWord","word":false}""",
            """{"type":"editWord","word":[]}""",
            """{"type":"deleteWord"}""",
            """{"type":"deleteWord","word":false}""",
            """{"type":"deleteWord","word":null}""",
            """{"type":"deleteWord","word":7}""",
            """{"type":"closeEdit"} trailing""",
            """{"type":"closeDelete","word":1} trailing""",
            "[]",
            "null",
            "",
            "not json",
            "{",
        )) {
            assertNull("bad event must be rejected: $bad", state.applyJson(bad))
            assertEquals("rejected event mutated state: $bad", expected, state)
        }
        // Unknown fields on valid events are ignored; events still apply.
        val closed = applyChecked(state, """{"type":"closeEdit","future":1}""")
        assertEquals(DEFAULT_JSON, closed.toJson())
        val reopened = applyChecked(closed, """{"type":"deleteWord","word":"Loading","future":1}""")
        assertEquals("Loading", reopened.deletingWord)
        val retargeted = applyChecked(state, """{"type":"editWord","word":"New","future":1}""")
        assertEquals("New", retargeted.editingWord)
        assertEquals(DEFAULT_JSON, applyChecked(state, """{"type":"closeEdit"}""").toJson())
    }

    @Test
    fun restoreNormalizesConflictsAndRejectsBadShapes() {
        for (blank in listOf("  ", "{}", DEFAULT_JSON, "\t\n")) {
            assertEquals(LoadingWordsSheetStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            "0",
            "true",
            """"editingWord"""",
            """{"editingWord":7}""",
            """{"editingWord":false}""",
            """{"editingWord":[]}""",
            """{"editingWord":{}}""",
            """{"deletingWord":false}""",
            """{"deletingWord":7}""",
            """{"deletingWord":[]}""",
            """{"deletingWord":{}}""",
            """{"editingWord":"Loading","deletingWord":"Thinking"} trailing""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        // Conflict keeps the edit target; delete target dropped.
        val conflict = checkNotNull(restore(
            """{"editingWord":"Loading","deletingWord":"Thinking","future":1}""",
        ))
        assertEquals("""{"editingWord":"Loading","deletingWord":null}""", conflict.toJson())
        assertTrue(conflict.invariantsHold())
        // Add-mode empty string survives restore; whitespace-only normalizes to it.
        for (raw in listOf(
            """{"editingWord":"","deletingWord":null}""",
            """{"editingWord":"   ","deletingWord":null}""",
            """{"editingWord":"\t\n"}""",
        )) {
            val add = checkNotNull(restore(raw))
            assertEquals("", add.editingWord)
            assertTrue(add.invariantsHold())
            assertEquals("""{"editingWord":"","deletingWord":null}""", add.toJson())
        }
        // Blank delete target drops to closed; nonblank preserved.
        val blankDelete = checkNotNull(restore("""{"editingWord":null,"deletingWord":"  "}"""))
        assertEquals(DEFAULT_JSON, blankDelete.toJson())
        val delete = checkNotNull(restore("""{"editingWord":null,"deletingWord":"Thinking"}"""))
        assertEquals("Thinking", delete.deletingWord)
        // Explicit nulls and missing fields default to closed.
        assertEquals(LoadingWordsSheetStateDto(), checkNotNull(restore("""{"editingWord":null,"deletingWord":null}""")))
        assertEquals(LoadingWordsSheetStateDto(), checkNotNull(restore("""{"editingWord":null}""")))
    }

    // ── Controller contract + lifecycle (former JNI-backed tests) ────────────

    @Test
    fun controllerDefaultAndEditTargetsPreserveMeaningfulEmptyAddMode() {
        val controller = LoadingWordsSheetController()
        try {
            assertNull(controller.editingWord)
            assertNull(controller.deletingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                LoadingWordsSheetJson.encodeToString(LoadingWordsSheetStateDto.serializer(), controller.state),
            )
            assertEquals(
                LoadingWordsSheetStateDto(),
                LoadingWordsSheetJson.decodeFromString(LoadingWordsSheetStateDto.serializer(), DEFAULT_JSON),
            )

            controller.editWord("")
            assertEquals("", controller.editingWord)
            assertNull(controller.deletingWord)
            assertEquals("""{"editingWord":"","deletingWord":null}""", controller.saveJson())
            controller.editWord("Loading")
            assertEquals("Loading", controller.editingWord)
            assertEquals("""{"editingWord":"Loading","deletingWord":null}""", controller.saveJson())
            controller.editWord("")
            assertEquals("", controller.editingWord)
            controller.closeEdit()
            assertNull(controller.editingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.closeEdit())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerDeleteTargetAndMutualExclusion() {
        val controller = LoadingWordsSheetController()
        try {
            controller.editWord("Loading")
            controller.deleteWord("Loading")
            assertNull(controller.editingWord)
            assertEquals("Loading", controller.deletingWord)
            assertEquals("""{"editingWord":null,"deletingWord":"Loading"}""", controller.saveJson())

            controller.editWord("")
            assertNull(controller.deletingWord)
            assertEquals("", controller.editingWord)
            // Close-delete while editing is a no-op.
            assertEquals(controller.state, controller.closeDelete())
            // A fresh delete target closes the editor again.
            controller.deleteWord("Thinking")
            assertNull(controller.editingWord)
            assertEquals("Thinking", controller.deletingWord)
            controller.closeDelete()
            assertNull(controller.deletingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerBlankDeleteWordDropsTargetAndWhitespaceEditBecomesAdd() {
        val controller = LoadingWordsSheetController()
        try {
            controller.editWord("Loading")
            controller.deleteWord("   ")
            assertNull(controller.editingWord)
            assertNull(controller.deletingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.editWord("   ")
            assertEquals("", controller.editingWord)
            assertEquals("""{"editingWord":"","deletingWord":null}""", controller.saveJson())
            // The whitespace-only word is stored as add mode, not as a word.
            assertEquals("", controller.state.editingWord)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerResetAndClosedControllerAreIdempotent() {
        val controller = LoadingWordsSheetController()
        try {
            controller.deleteWord("Loading")
            controller.reset()
            assertNull(controller.editingWord)
            assertNull(controller.deletingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())
            controller.editWord("Loading")
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.editWord("late"))
            assertNull(controller.deleteWord("late"))
            assertNull(controller.closeEdit())
            assertNull(controller.closeDelete())
            assertNull(controller.reset())
            assertNull(controller.dispatch("""{"type":"editWord","word":"late"}"""))
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerInvalidEventsRestoreSaverAndIndependentControllers() {
        val controller = LoadingWordsSheetController()
        try {
            controller.editWord("Loading")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"editWord"}"""))
            assertNull(controller.dispatch("""{"type":"editWord","word":7}"""))
            assertNull(controller.dispatch("""{"type":"deleteWord"}"""))
            assertNull(controller.dispatch("""{"type":"deleteWord","word":false}"""))
            assertNull(controller.dispatch("""{"type":"editWord","word":null}"""))
            assertNull(controller.dispatch("""{"type":"closeEdit"} trailing"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; closeEdit applies normally.
            controller.dispatch("""{"type":"closeEdit","future":1}""")
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }

        val restored = LoadingWordsSheetController(
            """{"editingWord":"Loading","deletingWord":"Thinking","future":1}""",
        )
        try {
            // Conflict keeps the edit target and drops the delete target.
            assertEquals("Loading", restored.editingWord)
            assertNull(restored.deletingWord)
            assertEquals("""{"editingWord":"Loading","deletingWord":null}""", restored.saveJson())
        } finally {
            restored.close()
        }
        val add = LoadingWordsSheetController("""{"editingWord":"  ","deletingWord":null}""")
        try {
            assertEquals("", add.editingWord)
        } finally {
            add.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"editingWord":7}""",
            """{"deletingWord":false}""",
            """{"editingWord":[]}""",
            """{"editingWord":null} trailing""",
        )) {
            val fallback = LoadingWordsSheetController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
                assertEquals(LoadingWordsSheetStateDto(), fallback.state)
            } finally {
                fallback.close()
            }
        }

        val saved = LoadingWordsSheetController()
        saved.deleteWord("Thinking")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(LoadingWordsSheetController.saver.restore(encoded))
        try {
            assertNull(roundTrip.editingWord)
            assertEquals("Thinking", roundTrip.deletingWord)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(LoadingWordsSheetController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = LoadingWordsSheetController()
        val b = LoadingWordsSheetController()
        try {
            a.editWord("")
            b.deleteWord("Thinking")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("Thinking", b.deletingWord)
            assertNull(a.editWord("late"))
            assertEquals(DEFAULT_JSON, a.saveJson())
        } finally {
            a.close()
            b.close()
        }
    }
}
