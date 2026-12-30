package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin settings backup
 * feedback state machine and controller (formerly Rust
 * `chat_ui::settings_backup_state`).
 *
 * Ported one-for-one from the former Rust tests
 * (`default_and_import_reading_lifecycle`,
 * `export_prepare_save_and_finish_transitions`,
 * `message_set_clear_source_flows_and_blank_normalization`,
 * `flags_are_independent_and_reset_close_clear_everything`,
 * `malformed_events_are_rejected_without_mutating_state`,
 * `restore_cleans_blank_messages_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (import/export lifecycles, source message flows,
 * flags independence, closed flag, Saver, independent controllers).
 */
class SettingsBackupStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"message":null,"importReading":false,"archiveSaving":false}"""
    }

    private fun SettingsBackupStateDto.applyJson(json: String): SettingsBackupStateDto? =
        parseSettingsBackupEvent(json)?.let { apply(it) }

    private fun SettingsBackupStateDto.toJson(): String =
        SettingsBackupStateJson.encodeToString(SettingsBackupStateDto.serializer(), this)

    private fun restore(json: String): SettingsBackupStateDto? = decodeSettingsBackupState(json)

    private fun applyChecked(state: SettingsBackupStateDto, json: String): SettingsBackupStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports (6) ──────────────────────────────────────────────────

    @Test
    fun defaultAndImportReadingLifecycle() {
        val state = SettingsBackupStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())

        val reading = applyChecked(state, """{"type":"beginImport"}""")
        assertEquals(
            """{"message":null,"importReading":true,"archiveSaving":false}""",
            reading.toJson(),
        )
        assertTrue(reading.importReading && !reading.archiveSaving)
        assertNull(reading.message)

        // Success: finish without error keeps message null and clears reading.
        val ok = applyChecked(reading, """{"type":"finishImport"}""")
        assertEquals(DEFAULT_JSON, ok.toJson())
        assertEquals(ok, applyChecked(reading, """{"type":"finishImport","error":null}"""))

        // Failure: finish with error sets message atomically with reading=false.
        val failed = applyChecked(reading, """{"type":"finishImport","error":"Import failed: bad zip"}""")
        assertEquals(
            """{"message":"Import failed: bad zip","importReading":false,"archiveSaving":false}""",
            failed.toJson(),
        )
        // Begin clears a previous message.
        val retry = applyChecked(failed, """{"type":"beginImport"}""")
        assertEquals("""{"message":null,"importReading":true,"archiveSaving":false}""", retry.toJson())
        assertNull(retry.message)

        // Finish while a message exists and no error is passed keeps that message.
        val kept = applyChecked(
            applyChecked(state, """{"type":"setMessage","message":"keep me"}"""),
            """{"type":"finishImport"}""",
        )
        assertEquals("keep me", kept.message)
        assertFalse(kept.importReading)
        // A blank error also keeps the existing message.
        val blankError = applyChecked(
            applyChecked(failed, """{"type":"setMessage","message":"prior"}"""),
            """{"type":"finishImport","error":"   "}""",
        )
        assertEquals("prior", blankError.message)
    }

    @Test
    fun exportPrepareSaveAndFinishTransitions() {
        // Prepare clears message and archiveSaving, but does not mark saving yet.
        val dirty = applyChecked(
            applyChecked(SettingsBackupStateDto(), """{"type":"setMessage","message":"old"}"""),
            """{"type":"startArchiveSave"}""",
        )
        assertTrue(dirty.archiveSaving)
        assertEquals("old", dirty.message)
        val prepared = applyChecked(dirty, """{"type":"beginExportPrepare"}""")
        assertEquals(
            """{"message":null,"importReading":false,"archiveSaving":false}""",
            prepared.toJson(),
        )

        // Saving starts when the copy coroutine runs, keeps null message.
        val saving = applyChecked(prepared, """{"type":"startArchiveSave"}""")
        assertEquals(
            """{"message":null,"importReading":false,"archiveSaving":true}""",
            saving.toJson(),
        )
        // Success sets message; finish clears saving but keeps message.
        val successMessage = applyChecked(saving, """{"type":"setMessage","message":"Export complete"}""")
        assertTrue(successMessage.archiveSaving)
        val done = applyChecked(successMessage, """{"type":"finishArchiveSave"}""")
        assertEquals(
            """{"message":"Export complete","importReading":false,"archiveSaving":false}""",
            done.toJson(),
        )
        // Failure keeps message error, finish clears saving only.
        val failed = applyChecked(
            applyChecked(saving, """{"type":"setMessage","message":"Export failed: no space"}"""),
            """{"type":"finishArchiveSave"}""",
        )
        assertEquals("Export failed: no space", failed.message)
        assertFalse(failed.archiveSaving)
        // finish without start is safe/no-op on the flag.
        assertEquals(done, applyChecked(done, """{"type":"finishArchiveSave"}"""))
    }

    @Test
    fun messageSetClearSourceFlowsAndBlankNormalization() {
        val state = SettingsBackupStateDto()
        // ImportMode flow only sets messages while progress drives busy UI.
        val working = applyChecked(state, """{"type":"setMessage","message":"Importing…"}""")
        assertEquals("Importing…", working.message)
        val summary = applyChecked(working, """{"type":"setMessage","message":"Imported 12 conversations"}""")
        assertEquals("Imported 12 conversations", summary.message)
        val cleared = applyChecked(summary, """{"type":"clearMessage"}""")
        assertEquals(DEFAULT_JSON, cleared.toJson())
        assertEquals(cleared, applyChecked(cleared, """{"type":"clearMessage"}"""))
        // Blank setMessage clears the message instead of storing empty text.
        val blank = applyChecked(summary, """{"type":"setMessage","message":"   "}""")
        assertNull(blank.message)
        // Whitespace inside a non-blank message is kept verbatim.
        val padded = applyChecked(state, """{"type":"setMessage","message":"  ok  "}""")
        assertEquals("  ok  ", padded.message)
    }

    @Test
    fun flagsAreIndependentAndResetCloseClearEverything() {
        val both = applyChecked(
            applyChecked(SettingsBackupStateDto(), """{"type":"beginImport"}"""),
            """{"type":"startArchiveSave"}""",
        )
        assertTrue(both.importReading && both.archiveSaving)
        val readingDone = applyChecked(both, """{"type":"finishImport"}""")
        assertFalse(readingDone.importReading)
        assertTrue(readingDone.archiveSaving)
        val savingDone = applyChecked(readingDone, """{"type":"finishArchiveSave"}""")
        assertFalse(savingDone.archiveSaving)

        val dirty = applyChecked(
            applyChecked(savingDone, """{"type":"beginImport"}"""),
            """{"type":"setMessage","message":"boom"}""",
        )
        for (kind in listOf("reset", "close")) {
            val cleared = applyChecked(dirty, """{"type":"$kind"}""")
            assertEquals(SettingsBackupStateDto(), cleared)
            assertEquals(DEFAULT_JSON, cleared.toJson())
            assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = applyChecked(SettingsBackupStateDto(), """{"type":"beginImport"}""")
        val expected = state.copy()
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"finishImport","error":7}""",
            """{"type":"finishImport","error":false}""",
            """{"type":"finishImport","error":[]}""",
            """{"type":"setMessage"}""",
            """{"type":"setMessage","message":7}""",
            """{"type":"setMessage","message":false}""",
            """{"type":"setMessage","message":null}""",
            """{"type":"setMessage","message":[]}""",
            """{"type":"beginImport"} trailing""",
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
        val failed = applyChecked(state, """{"type":"finishImport","error":"bad","future":1}""")
        assertFalse(failed.importReading)
        assertEquals("bad", failed.message)
        val started = applyChecked(failed, """{"type":"startArchiveSave","future":1}""")
        assertTrue(started.archiveSaving)
        // Unit events with unknown fields still apply normally.
        val restarted = applyChecked(started, """{"type":"beginExportPrepare","future":1}""")
        assertFalse(restarted.archiveSaving)
        assertNull(restarted.message)
    }

    @Test
    fun restoreCleansBlankMessagesAndRejectsBadShapes() {
        for (blank in listOf("  ", "{}", DEFAULT_JSON, "\t\n")) {
            assertEquals(SettingsBackupStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            "0",
            "true",
            """"message"""",
            """{"message":7}""",
            """{"message":false}""",
            """{"message":[]}""",
            """{"message":{}}""",
            """{"importReading":"yes"}""",
            """{"importReading":1}""",
            """{"importReading":null}""",
            """{"archiveSaving":1}""",
            """{"archiveSaving":"true"}""",
            """{"archiveSaving":null}""",
            """{"message":"x"} trailing""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        val cleaned = checkNotNull(restore(
            """{"message":"   ","importReading":true,"archiveSaving":true,"future":1}""",
        ))
        assertEquals(
            """{"message":null,"importReading":true,"archiveSaving":true}""",
            cleaned.toJson(),
        )
        val restored = checkNotNull(restore(
            """{"message":"Export complete","importReading":false,"archiveSaving":false}""",
        ))
        assertEquals("Export complete", restored.message)
        // Missing fields default; explicit null message is fine.
        assertEquals(DEFAULT_JSON, checkNotNull(restore("""{"message":null}""")).toJson())
        assertEquals("Importing…", checkNotNull(restore("""{"message":"Importing…"}""")).message)
        assertEquals(
            """{"message":null,"importReading":true,"archiveSaving":false}""",
            checkNotNull(restore("""{"importReading":true}""")).toJson(),
        )
    }

    // ── Controller contract + lifecycle (former JNI-backed tests) ────────────

    @Test
    fun controllerDefaultAndImportReadingLifecycle() {
        val controller = SettingsBackupStateController()
        try {
            assertNull(controller.message)
            assertFalse(controller.importReading || controller.archiveSaving)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                SettingsBackupStateJson.encodeToString(SettingsBackupStateDto.serializer(), controller.state),
            )
            assertEquals(
                SettingsBackupStateDto(),
                SettingsBackupStateJson.decodeFromString(SettingsBackupStateDto.serializer(), DEFAULT_JSON),
            )

            controller.beginImport()
            assertTrue(controller.importReading)
            assertFalse(controller.archiveSaving)
            assertNull(controller.message)
            assertEquals(
                """{"message":null,"importReading":true,"archiveSaving":false}""",
                controller.saveJson(),
            )
            controller.finishImport()
            assertFalse(controller.importReading)
            assertNull(controller.message)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.beginImport()
            controller.finishImport("Import failed: bad zip")
            assertFalse(controller.importReading)
            assertEquals("Import failed: bad zip", controller.message)
            assertEquals(
                """{"message":"Import failed: bad zip","importReading":false,"archiveSaving":false}""",
                controller.saveJson(),
            )
            // Beginning a new import clears the previous message.
            controller.beginImport()
            assertNull(controller.message)
            assertTrue(controller.importReading)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerExportPrepareSaveAndFinishTransitions() {
        val controller = SettingsBackupStateController()
        try {
            controller.setMessage("old")
            controller.startArchiveSave()
            assertTrue(controller.archiveSaving)
            assertEquals("old", controller.message)

            controller.beginExportPrepare()
            assertFalse(controller.archiveSaving)
            assertNull(controller.message)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.startArchiveSave()
            assertTrue(controller.archiveSaving)
            controller.setMessage("Export complete")
            assertTrue(controller.archiveSaving)
            controller.finishArchiveSave()
            assertFalse(controller.archiveSaving)
            assertEquals("Export complete", controller.message)
            assertEquals(
                """{"message":"Export complete","importReading":false,"archiveSaving":false}""",
                controller.saveJson(),
            )
            // Failure message survives finishArchiveSave.
            controller.setMessage("Export failed: no space")
            controller.startArchiveSave()
            controller.finishArchiveSave()
            assertEquals("Export failed: no space", controller.message)
            assertFalse(controller.archiveSaving)
            assertEquals(controller.state, controller.finishArchiveSave())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerMessageSetClearAndSourceFlows() {
        val controller = SettingsBackupStateController()
        try {
            controller.setMessage("Importing…")
            assertEquals("Importing…", controller.message)
            controller.setMessage("Imported 12 conversations")
            assertEquals("Imported 12 conversations", controller.message)
            controller.clearMessage()
            assertNull(controller.message)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.clearMessage())
            // Blank setMessage clears instead of storing empty text.
            controller.setMessage("   ")
            assertNull(controller.message)
            controller.setMessage("Export complete")
            assertEquals("Export complete", controller.message)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerFlagsIndependentAndResetClosedIdempotent() {
        val controller = SettingsBackupStateController()
        try {
            controller.beginImport()
            controller.startArchiveSave()
            assertTrue(controller.importReading && controller.archiveSaving)
            controller.finishImport()
            assertFalse(controller.importReading)
            assertTrue(controller.archiveSaving)
            controller.finishArchiveSave()
            assertFalse(controller.archiveSaving)

            controller.beginImport()
            controller.setMessage("boom")
            controller.reset()
            assertFalse(controller.importReading || controller.archiveSaving)
            assertNull(controller.message)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginImport())
            assertNull(controller.finishImport("late"))
            assertNull(controller.beginExportPrepare())
            assertNull(controller.startArchiveSave())
            assertNull(controller.finishArchiveSave())
            assertNull(controller.setMessage("late"))
            assertNull(controller.clearMessage())
            assertNull(controller.reset())
            assertNull(controller.dispatch("""{"type":"setMessage","message":"late"}"""))
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerInvalidEventsRestoreSaverAndIndependentControllers() {
        val controller = SettingsBackupStateController()
        try {
            controller.beginImport()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"finishImport","error":7}"""))
            assertNull(controller.dispatch("""{"type":"finishImport","error":false}"""))
            assertNull(controller.dispatch("""{"type":"setMessage"}"""))
            assertNull(controller.dispatch("""{"type":"setMessage","message":7}"""))
            assertNull(controller.dispatch("""{"type":"setMessage","message":false}"""))
            assertNull(controller.dispatch("""{"type":"setMessage","message":null}"""))
            assertNull(controller.dispatch("""{"type":"beginImport"} trailing"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"finishImport","error":"bad","future":1}""")
            assertFalse(controller.importReading)
            assertEquals("bad", controller.message)
            controller.dispatch("""{"type":"startArchiveSave","future":1}""")
            assertTrue(controller.archiveSaving)
        } finally {
            controller.close()
        }

        val restored = SettingsBackupStateController(
            """{"message":"Export complete","importReading":false,"archiveSaving":false,"future":1}""",
        )
        try {
            assertEquals("Export complete", restored.message)
            assertFalse(restored.importReading || restored.archiveSaving)
            assertEquals(
                """{"message":"Export complete","importReading":false,"archiveSaving":false}""",
                restored.saveJson(),
            )
        } finally {
            restored.close()
        }
        val cleaned = SettingsBackupStateController(
            """{"message":"   ","importReading":true,"archiveSaving":true}""",
        )
        try {
            assertNull(cleaned.message)
            assertTrue(cleaned.importReading && cleaned.archiveSaving)
        } finally {
            cleaned.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"message":7}""",
            """{"importReading":"yes"}""",
            """{"archiveSaving":1}""",
            """{"message":false}""",
            """{"importReading":null}""",
            """{"archiveSaving":"true"}""",
            """{"message":null} trailing""",
        )) {
            val fallback = SettingsBackupStateController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
                assertEquals(SettingsBackupStateDto(), fallback.state)
            } finally {
                fallback.close()
            }
        }

        val saved = SettingsBackupStateController()
        saved.beginImport()
        saved.finishImport("failed")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SettingsBackupStateController.saver.restore(encoded))
        try {
            assertFalse(roundTrip.importReading)
            assertEquals("failed", roundTrip.message)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsBackupStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SettingsBackupStateController()
        val b = SettingsBackupStateController()
        try {
            a.beginImport()
            b.setMessage("b message")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b message", b.message)
            assertNull(a.beginImport())
            assertEquals(DEFAULT_JSON, a.saveJson())
        } finally {
            a.close()
            b.close()
        }
    }
}
