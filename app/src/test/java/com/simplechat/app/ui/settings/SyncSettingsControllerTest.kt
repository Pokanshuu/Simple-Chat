package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin sync-settings sheet
 * state machine and controller (formerly Rust `chat_ui::sync_settings`).
 *
 * Ported one-for-one from the former Rust tests
 * (`default_and_each_editing_field_wire`,
 * `editing_fields_replace_each_other_and_clear_confirmation`,
 * `clear_confirmation_is_exclusive_with_field_editing`,
 * `reset_and_close_clear_both_targets_idempotently`,
 * `malformed_events_are_rejected_without_mutating_state`,
 * `restore_normalizes_conflicts_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (each field wire id, replacement, exclusivity,
 * closed flag, Saver, independent controllers).
 */
class SyncSettingsControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"editing":null,"confirmClear":false}"""
    }

    private fun SyncSettingsStateDto.applyJson(json: String): SyncSettingsStateDto? =
        parseSyncSettingsEvent(json)?.let { apply(it) }

    private fun SyncSettingsStateDto.toJson(): String =
        SyncSettingsJson.encodeToString(SyncSettingsStateDto.serializer(), this)

    private fun restore(json: String): SyncSettingsStateDto? = decodeSyncSettingsState(json)

    private fun applyChecked(state: SyncSettingsStateDto, json: String): SyncSettingsStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports (6) ──────────────────────────────────────────────────

    @Test
    fun defaultAndEachEditingFieldWire() {
        val state = SyncSettingsStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())

        for ((field, json, wire) in listOf(
            Triple(SyncField.Server, """{"editing":"server","confirmClear":false}""", """{"type":"editField","field":"server"}"""),
            Triple(SyncField.Username, """{"editing":"username","confirmClear":false}""", """{"type":"editField","field":"username"}"""),
            Triple(SyncField.Password, """{"editing":"password","confirmClear":false}""", """{"type":"editField","field":"password"}"""),
            Triple(SyncField.Root, """{"editing":"root","confirmClear":false}""", """{"type":"editField","field":"root"}"""),
        )) {
            val opened = applyChecked(state, wire)
            assertEquals(json, opened.toJson())
            assertEquals(field, SyncField.fromWire(opened.editing))
            assertEquals(opened, restore(json))
            val closed = applyChecked(opened, """{"type":"closeField"}""")
            assertEquals(DEFAULT_JSON, closed.toJson())
            assertEquals(state, closed)
        }
    }

    @Test
    fun editingFieldsReplaceEachOtherAndClearConfirmation() {
        val server = applyChecked(SyncSettingsStateDto(), """{"type":"editField","field":"server"}""")
        val password = applyChecked(server, """{"type":"editField","field":"password"}""")
        assertEquals(SyncField.Password, SyncField.fromWire(password.editing))
        assertFalse(password.confirmClear)
        assertEquals("""{"editing":"password","confirmClear":false}""", password.toJson())
        val cleared = applyChecked(password, """{"type":"closeField"}""")
        assertNull(cleared.editing)
        // Repeated close is a no-op.
        assertEquals(cleared, applyChecked(cleared, """{"type":"closeField"}"""))
        assertEquals(DEFAULT_JSON, cleared.toJson())
    }

    @Test
    fun clearConfirmationIsExclusiveWithFieldEditing() {
        val editing = applyChecked(SyncSettingsStateDto(), """{"type":"editField","field":"username"}""")
        val confirm = applyChecked(editing, """{"type":"requestClear"}""")
        assertEquals("""{"editing":null,"confirmClear":true}""", confirm.toJson())
        assertTrue(confirm.confirmClear)
        assertNull(confirm.editing)
        // Requesting clear again is idempotent; dismiss clears it.
        assertEquals(confirm, applyChecked(confirm, """{"type":"requestClear"}"""))
        val dismissed = applyChecked(confirm, """{"type":"dismissClear"}""")
        assertEquals(DEFAULT_JSON, dismissed.toJson())
        assertEquals(dismissed, applyChecked(dismissed, """{"type":"dismissClear"}"""))

        // Editing while confirmation is open closes the confirmation.
        val editWhileConfirm = applyChecked(confirm, """{"type":"editField","field":"root"}""")
        assertEquals("""{"editing":"root","confirmClear":false}""", editWhileConfirm.toJson())
        // Closing the field leaves confirmClear false.
        assertEquals(SyncSettingsStateDto(), applyChecked(editWhileConfirm, """{"type":"closeField"}"""))
    }

    @Test
    fun resetAndCloseClearBothTargetsIdempotently() {
        val confirm = applyChecked(SyncSettingsStateDto(), """{"type":"requestClear"}""")
        for (kind in listOf("reset", "close")) {
            val cleared = applyChecked(confirm, """{"type":"$kind"}""")
            assertEquals(SyncSettingsStateDto(), cleared)
            assertEquals(DEFAULT_JSON, cleared.toJson())
            assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
        }
        val editing = applyChecked(SyncSettingsStateDto(), """{"type":"editField","field":"password"}""")
        for (kind in listOf("reset", "close")) {
            assertEquals(DEFAULT_JSON, applyChecked(editing, """{"type":"$kind"}""").toJson())
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = applyChecked(SyncSettingsStateDto(), """{"type":"editField","field":"server"}""")
        val expected = state.copy()
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"editField"}""",
            """{"type":"editField","field":"token"}""",
            """{"type":"editField","field":7}""",
            """{"type":"editField","field":null}""",
            """{"type":"editField","field":"Server"}""",
            """{"type":"editField","field":"server "}""",
            """{"type":"editField","field":false}""",
            """{"type":"closeField"} trailing""",
            """{"type":"requestClear","field":1} trailing""",
            "[]",
            "null",
            "",
            "not json",
            "{",
        )) {
            assertNull("bad event must be rejected: $bad", state.applyJson(bad))
            assertEquals("rejected event mutated state: $bad", expected, state)
        }
        // Unknown fields on valid events are ignored; unit events still apply.
        // (Unit events still ignore extra fields; closeField applies its normal effect.)
        assertEquals(
            DEFAULT_JSON,
            applyChecked(state, """{"type":"closeField","field":true}""").toJson(),
        )
        val closed = applyChecked(state, """{"type":"closeField","future":1}""")
        assertEquals(DEFAULT_JSON, closed.toJson())
        val reopened = applyChecked(closed, """{"type":"editField","field":"password","future":1}""")
        assertEquals(SyncField.Password, SyncField.fromWire(reopened.editing))
        // An idle no-op event returns the unchanged snapshot.
        assertEquals(
            state,
            applyChecked(state, """{"type":"dismissClear","future":1}"""),
        )
    }

    @Test
    fun restoreNormalizesConflictsAndRejectsBadShapes() {
        for (blank in listOf("  ", "{}", DEFAULT_JSON, "\t\n")) {
            assertEquals(SyncSettingsStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            "0",
            "true",
            """"editing"""",
            """{"editing":"token"}""",
            """{"editing":"Server"}""",
            """{"editing":7}""",
            """{"editing":false}""",
            """{"editing":[]}""",
            """{"editing":{}}""",
            """{"confirmClear":"yes"}""",
            """{"confirmClear":1}""",
            """{"confirmClear":null}""",
            """{"confirmClear":"true"}""",
            """{"editing":"root"} trailing""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        // Conflicting snapshot: clear-confirmation wins, field editor dropped.
        val conflict = checkNotNull(restore(
            """{"editing":"password","confirmClear":true,"future":1}""",
        ))
        assertEquals("""{"editing":null,"confirmClear":true}""", conflict.toJson())
        assertTrue(conflict.invariantsHold())
        val editing = checkNotNull(restore("""{"editing":"root","confirmClear":false}"""))
        assertEquals(SyncField.Root, SyncField.fromWire(editing.editing))
        assertFalse(editing.confirmClear)
        // Explicit null editing is legal; missing confirmClear defaults false.
        val explicitNull = checkNotNull(restore("""{"editing":null}"""))
        assertEquals(DEFAULT_JSON, explicitNull.toJson())
        val missingConfirm = checkNotNull(restore("""{"editing":"server"}"""))
        assertEquals("""{"editing":"server","confirmClear":false}""", missingConfirm.toJson())
    }

    // ── Controller contract + lifecycle (former JNI-backed tests) ────────────

    @Test
    fun controllerDefaultAndFieldEditorsMatchWire() {
        val controller = SyncSettingsController()
        try {
            assertNull(controller.editing)
            assertFalse(controller.confirmClear)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(DEFAULT_JSON, SyncSettingsJson.encodeToString(SyncSettingsStateDto.serializer(), controller.state))

            for (field in SyncField.entries) {
                controller.editField(field)
                assertEquals(field, controller.editing)
                assertFalse(controller.confirmClear)
                assertEquals(
                    """{"editing":"${field.wire}","confirmClear":false}""",
                    controller.saveJson(),
                )
            }
            controller.closeField()
            assertNull(controller.editing)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.closeField()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerEditingFieldsReplaceEachOther() {
        val controller = SyncSettingsController()
        try {
            controller.editField(SyncField.Server)
            controller.editField(SyncField.Root)
            assertEquals(SyncField.Root, controller.editing)
            assertEquals("""{"editing":"root","confirmClear":false}""", controller.saveJson())
            controller.closeField()
            assertNull(controller.editing)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerClearConfirmationIsExclusiveWithFieldEditing() {
        val controller = SyncSettingsController()
        try {
            controller.editField(SyncField.Username)
            controller.requestClear()
            assertNull(controller.editing)
            assertTrue(controller.confirmClear)
            assertEquals("""{"editing":null,"confirmClear":true}""", controller.saveJson())
            // Requesting clear again is idempotent.
            assertEquals(controller.state, controller.requestClear())
            controller.dismissClear()
            assertFalse(controller.confirmClear)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.dismissClear())

            // Editing while confirm is open closes the confirmation.
            controller.requestClear()
            controller.editField(SyncField.Password)
            assertEquals(SyncField.Password, controller.editing)
            assertFalse(controller.confirmClear)
            controller.closeField()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerResetAndClosedControllerAreIdempotent() {
        val controller = SyncSettingsController()
        try {
            controller.requestClear()
            controller.reset()
            assertNull(controller.editing)
            assertFalse(controller.confirmClear)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.reset()
            controller.editField(SyncField.Password)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.editing)
            assertNull(controller.editField(SyncField.Server))
            assertNull(controller.closeField())
            assertNull(controller.requestClear())
            assertNull(controller.dismissClear())
            assertNull(controller.reset())
            assertNull(controller.dispatch("""{"type":"requestClear"}"""))
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerInvalidEventsRestoreSaverAndIndependentControllers() {
        val controller = SyncSettingsController()
        try {
            controller.editField(SyncField.Server)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"editField"}"""))
            assertNull(controller.dispatch("""{"type":"editField","field":"token"}"""))
            assertNull(controller.dispatch("""{"type":"editField","field":7}"""))
            assertNull(controller.dispatch("""{"type":"editField","field":null}"""))
            assertNull(controller.dispatch("""{"type":"requestClear"} trailing"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; an idle no-op keeps state.
            assertEquals(before, controller.dispatch("""{"type":"dismissClear","future":1}"""))
            // closeField still applies its normal effect with an extra field present.
            controller.dispatch("""{"type":"closeField","future":1}""")
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }

        val restored = SyncSettingsController(
            """{"editing":"root","confirmClear":false,"future":1}""",
        )
        try {
            assertEquals(SyncField.Root, restored.editing)
            assertFalse(restored.confirmClear)
            assertEquals("""{"editing":"root","confirmClear":false}""", restored.saveJson())
        } finally {
            restored.close()
        }
        // Conflicting snapshot keeps only the clear-confirmation target.
        val conflict = SyncSettingsController("""{"editing":"password","confirmClear":true}""")
        try {
            assertNull(conflict.editing)
            assertTrue(conflict.confirmClear)
            assertEquals("""{"editing":null,"confirmClear":true}""", conflict.saveJson())
        } finally {
            conflict.close()
        }
        for (bad in listOf(
            "",
            "[]",
            "{not json",
            """{"editing":"token"}""",
            """{"confirmClear":1}""",
            """{"editing":7}""",
            """{"confirmClear":"yes"}""",
            """{"editing":"root"} trailing""",
        )) {
            val fallback = SyncSettingsController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
                assertEquals(SyncSettingsStateDto(), fallback.state)
            } finally {
                fallback.close()
            }
        }

        val saved = SyncSettingsController()
        saved.editField(SyncField.Password)
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SyncSettingsController.saver.restore(encoded))
        try {
            assertEquals(SyncField.Password, roundTrip.editing)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SyncSettingsController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SyncSettingsController()
        val b = SyncSettingsController()
        try {
            a.editField(SyncField.Server)
            b.requestClear()
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.confirmClear)
            assertNull(a.editField(SyncField.Root))
            assertEquals(DEFAULT_JSON, a.saveJson())
        } finally {
            a.close()
            b.close()
        }
    }
}
