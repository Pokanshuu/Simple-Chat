package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin service-form workflow
 * state machine and controller (formerly Rust `chat_ui::service_form_state`).
 *
 * Ported one-for-one from the former Rust tests
 * (`default_and_test_lifecycle`,
 * `model_picker_manual_and_key_dialog_transitions_are_exclusive`,
 * `back_save_progress_error_and_attempt_counter`,
 * `reset_and_close_clear_all_workflow_state`,
 * `malformed_events_are_rejected_without_mutating_state`,
 * `restore_cleans_conflicts_blanks_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (wire defaults, test lifecycle, dialog
 * transitions, Back error/attempt counter, closed flag, Saver, independent
 * controllers). Strict decoding (`"true"`/`1`/`null`/wrong shapes) is asserted
 * explicitly because restore/event parsing no longer goes through serde.
 */
class ServiceFormStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}"""
        const val TESTING_JSON =
            """{"testing":true,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}"""
        const val MANUAL_JSON =
            """{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":true,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}"""
    }

    private fun ServiceFormStateDto.applyJson(json: String): ServiceFormStateDto? =
        parseServiceFormEvent(json)?.let { apply(it) }

    private fun ServiceFormStateDto.toJson(): String =
        ServiceFormStateJson.encodeToString(ServiceFormStateDto.serializer(), this)

    private fun restore(json: String): ServiceFormStateDto? = decodeServiceFormState(json)

    private fun applyChecked(state: ServiceFormStateDto, json: String): ServiceFormStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports (6) ──────────────────────────────────────────────────

    @Test
    fun defaultAndTestLifecycle() {
        val state = ServiceFormStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())

        val testing = applyChecked(state, """{"type":"beginTest"}""")
        assertEquals(TESTING_JSON, testing.toJson())
        assertTrue(testing.testing)
        assertNull(testing.testStatus)
        assertEquals(0, testing.errorAttempt)
        assertFalse(testing.backInProgress)

        val ok = applyChecked(
            testing,
            """{"type":"finishTest","status":{"message":"Connected · 3 models","failed":false}}""",
        )
        assertEquals(ServiceTestStatusDto("Connected · 3 models", failed = false), ok.testStatus)
        assertFalse(ok.testing)
        assertEquals(
            """{"testing":false,"testStatus":{"message":"Connected · 3 models","failed":false},"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}""",
            ok.toJson(),
        )

        val failed = applyChecked(
            testing,
            """{"type":"finishTest","status":{"message":"HTTP 401","failed":true}}""",
        )
        assertEquals(true, failed.testStatus?.failed)
        assertEquals("HTTP 401", failed.testStatus?.message)
        assertFalse(failed.testing)

        // Finish without status (cancellation) only clears testing; begin clears stale status.
        val cancelled = applyChecked(ok, """{"type":"beginTest"}""")
        assertTrue(cancelled.testing)
        assertNull(cancelled.testStatus)
        val finishedPlain = applyChecked(cancelled, """{"type":"finishTest"}""")
        assertFalse(finishedPlain.testing)
        assertNull(finishedPlain.testStatus)
        // Explicit null status is the same cancellation shape.
        assertEquals(finishedPlain, applyChecked(cancelled, """{"type":"finishTest","status":null}"""))

        // A blank finish status keeps the previous status (old finally only cleared testing).
        val keepOnBlank = applyChecked(ok, """{"type":"finishTest","status":{"message":"   ","failed":true}}""")
        assertEquals(ok.testStatus, keepOnBlank.testStatus)

        // Input change clears the old status; a blank status on a fresh test clears it.
        val cleared = applyChecked(ok, """{"type":"clearTestStatus"}""")
        assertNull(cleared.testStatus)
        val blank = applyChecked(
            testing,
            """{"type":"finishTest","status":{"message":"   ","failed":true}}""",
        )
        assertNull(blank.testStatus)
        assertFalse(blank.testing)
    }

    @Test
    fun modelPickerManualAndKeyDialogTransitionsAreExclusive() {
        val state = ServiceFormStateDto()
        val picking = applyChecked(state, """{"type":"openModelPicker"}""")
        assertTrue(picking.pickingModel && !picking.editingModel && !picking.editingKey)

        val manual = applyChecked(picking, """{"type":"openManualModel"}""")
        assertTrue(manual.editingModel && !manual.pickingModel && !manual.editingKey)
        assertEquals(MANUAL_JSON, manual.toJson())

        // Dismiss manual input returns to the picker.
        val backToPicker = applyChecked(manual, """{"type":"closeManualModelToPicker"}""")
        assertTrue(backToPicker.pickingModel && !backToPicker.editingModel && !backToPicker.editingKey)
        // Closing the picker leaves all dialogs closed.
        val closed = applyChecked(backToPicker, """{"type":"closeModelPicker"}""")
        assertFalse(closed.pickingModel || closed.editingModel || closed.editingKey)
        assertEquals(state, closed)
        // Confirming manual input closes it without reopening the picker.
        val confirmed = applyChecked(manual, """{"type":"finishManualModel"}""")
        assertFalse(confirmed.editingModel || confirmed.pickingModel || confirmed.editingKey)

        // Key editor closes the model dialogs; closing it clears the key target.
        val key = applyChecked(manual, """{"type":"openKeyEditor"}""")
        assertTrue(key.editingKey && !key.editingModel && !key.pickingModel)
        assertFalse(applyChecked(key, """{"type":"closeKeyEditor"}""").editingKey)
        // Opening model picker while the key editor is open closes the key editor.
        val keyThenModel = applyChecked(key, """{"type":"openModelPicker"}""")
        assertTrue(keyThenModel.pickingModel && !keyThenModel.editingKey && !keyThenModel.editingModel)
        // Opening the key editor while manual model is open closes manual model.
        val manualThenKey = applyChecked(manual, """{"type":"openKeyEditor"}""")
        assertTrue(manualThenKey.editingKey && !manualThenKey.editingModel && !manualThenKey.pickingModel)
        // Opening manual model while key editor is open closes the key editor.
        val keyThenManual = applyChecked(key, """{"type":"openManualModel"}""")
        assertTrue(keyThenManual.editingModel && !keyThenManual.editingKey && !keyThenManual.pickingModel)
    }

    @Test
    fun backSaveProgressErrorAndAttemptCounter() {
        val state = ServiceFormStateDto()
        val backing = applyChecked(state, """{"type":"beginBack"}""")
        assertTrue(backing.backInProgress)
        assertNull(backing.error)
        assertEquals(0, backing.errorAttempt)

        val failed = applyChecked(backing, """{"type":"failBack","message":"No API key"}""")
        assertFalse(failed.backInProgress)
        assertEquals("No API key", failed.error)
        assertEquals(1, failed.errorAttempt)

        // A second failure with the same message still advances the attempt counter.
        val backing2 = applyChecked(failed, """{"type":"beginBack"}""")
        assertEquals("No API key", backing2.error)
        assertTrue(backing2.backInProgress)
        val failed2 = applyChecked(backing2, """{"type":"failBack","message":"No API key"}""")
        assertEquals(2, failed2.errorAttempt)
        assertFalse(failed2.backInProgress)

        // Cancel only clears the in-progress flag and keeps error/attempt.
        val backing3 = applyChecked(failed2, """{"type":"beginBack"}""")
        val cancelled = applyChecked(backing3, """{"type":"cancelBack"}""")
        assertFalse(cancelled.backInProgress)
        assertEquals("No API key", cancelled.error)
        assertEquals(2, cancelled.errorAttempt)

        // clearError clears message but not the attempt counter.
        val cleared = applyChecked(cancelled, """{"type":"clearError"}""")
        assertNull(cleared.error)
        assertEquals(2, cleared.errorAttempt)

        // Blank failure clears the message but still counts the attempt.
        val blank = applyChecked(backing, """{"type":"failBack","message":"  "}""")
        assertNull(blank.error)
        assertEquals(1, blank.errorAttempt)
        assertFalse(blank.backInProgress)

        // Repeated beginBack is idempotent; unrelated events keep backInProgress.
        assertEquals(backing, applyChecked(backing, """{"type":"beginBack"}"""))
        val withStatus = applyChecked(backing, """{"type":"beginTest"}""")
        assertTrue(withStatus.backInProgress && withStatus.testing)
        val withDialog = applyChecked(backing, """{"type":"openKeyEditor"}""")
        assertTrue(withDialog.backInProgress && withDialog.editingKey)
        // A successful Back save keeps backInProgress until the page finishes;
        // nothing in the state machine clears it on success.
        assertTrue(applyChecked(backing, """{"type":"clearError"}""").backInProgress)
    }

    @Test
    fun resetAndCloseClearAllWorkflowState() {
        val dirty = applyChecked(
            applyChecked(
                applyChecked(
                    applyChecked(
                        applyChecked(ServiceFormStateDto(), """{"type":"beginTest"}"""),
                        """{"type":"openKeyEditor"}""",
                    ),
                    """{"type":"beginBack"}""",
                ),
                """{"type":"failBack","message":"boom"}""",
            ),
            """{"type":"finishTest","status":{"message":"connected","failed":false}}""",
        )
        assertEquals(1, dirty.errorAttempt)
        assertFalse(dirty.backInProgress)
        assertFalse(dirty.testing)
        assertEquals("connected", dirty.testStatus?.message)
        assertTrue(dirty.editingKey)

        for (kind in listOf("reset", "close")) {
            val cleared = applyChecked(dirty, """{"type":"$kind"}""")
            assertEquals(ServiceFormStateDto(), cleared)
            assertEquals(DEFAULT_JSON, cleared.toJson())
            assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = applyChecked(ServiceFormStateDto(), """{"type":"openManualModel"}""")
        val expected = state.copy()
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"finishTest","status":7}""",
            """{"type":"finishTest","status":{"message":7,"failed":false}}""",
            """{"type":"finishTest","status":{"message":"x","failed":"no"}}""",
            """{"type":"finishTest","status":{"message":"x"}}""",
            """{"type":"finishTest","status":{"failed":false}}""",
            """{"type":"finishTest","status":{}}""",
            """{"type":"finishTest","status":[]}""",
            """{"type":"finishTest","status":"ok"}""",
            """{"type":"failBack"}""",
            """{"type":"failBack","message":7}""",
            """{"type":"failBack","message":null}""",
            """{"type":"failBack","message":false}""",
            """{"type":"beginTest","extra":1} trailing""",
            """{"type":"openModelPicker"} trailing""",
            "[]",
            "null",
            "0",
            """["finishTest"]""",
            "",
            "not json",
            "{",
        )) {
            assertNull("bad event must be rejected: $bad", state.applyJson(bad))
            assertEquals("rejected event mutated state: $bad", expected, state)
        }
        // Unknown fields on valid events are ignored; events still apply.
        val failed = applyChecked(state, """{"type":"failBack","message":"bad","future":1}""")
        assertEquals("bad", failed.error)
        assertEquals(1, failed.errorAttempt)
        assertTrue(failed.editingModel)
        assertFalse(failed.backInProgress)
        val withUnknown = applyChecked(state, """{"type":"beginTest","status":{"message":"no","failed":true}}""")
        assertTrue(withUnknown.testing)
        assertNull(withUnknown.testStatus)
    }

    @Test
    fun restoreCleansConflictsBlanksAndRejectsBadShapes() {
        for (blank in listOf("  ", "{}", DEFAULT_JSON, "\t\n")) {
            assertEquals(ServiceFormStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            "0",
            "true",
            """"testing"""",
            """{"testing":"yes"}""",
            """{"testing":1}""",
            """{"testing":null}""",
            """{"pickingModel":1}""",
            """{"editingModel":"true"}""",
            """{"editingKey":"yes"}""",
            """{"editingKey":null}""",
            """{"error":7}""",
            """{"error":[]}""",
            """{"errorAttempt":-1}""",
            """{"errorAttempt":"1"}""",
            """{"errorAttempt":1.5}""",
            """{"errorAttempt":true}""",
            """{"errorAttempt":2147483648}""",
            """{"backInProgress":"yes"}""",
            """{"backInProgress":1}""",
            """{"backInProgress":null}""",
            """{"testStatus":7}""",
            """{"testStatus":"ok"}""",
            """{"testStatus":[]}""",
            """{"testStatus":{}}""",
            """{"testStatus":{"message":"x"}}""",
            """{"testStatus":{"failed":false}}""",
            """{"testStatus":{"message":"x","failed":"no"}}""",
            """{"testStatus":{"message":7,"failed":false}}""",
            """{"testing":false} trailing""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }

        // Conflicting dialogs: editingModel > pickingModel > editingKey.
        val conflict = checkNotNull(restore(
            """{"pickingModel":true,"editingModel":true,"editingKey":true,"errorAttempt":2,"future":1}""",
        ))
        assertTrue(conflict.editingModel)
        assertFalse(conflict.pickingModel || conflict.editingKey)
        assertEquals(2, conflict.errorAttempt)
        assertTrue(conflict.invariantsHold())
        assertEquals(MANUAL_JSON.replace("\"errorAttempt\":0", "\"errorAttempt\":2"), conflict.toJson())

        val conflict2 = checkNotNull(restore(
            """{"pickingModel":true,"editingModel":false,"editingKey":true}""",
        ))
        assertTrue(conflict2.pickingModel)
        assertFalse(conflict2.editingKey)

        // Testing + finished status conflict: status kept, testing cleared.
        val conflict3 = checkNotNull(restore(
            """{"testing":true,"testStatus":{"message":"ok","failed":false}}""",
        ))
        assertFalse(conflict3.testing)
        assertEquals("ok", conflict3.testStatus?.message)

        // Blanks clean; attempt counter preserved.
        val cleaned = checkNotNull(restore(
            """{"testing":false,"error":"   ","errorAttempt":3,"testStatus":{"message":"  ","failed":true}}""",
        ))
        assertNull(cleaned.error)
        assertNull(cleaned.testStatus)
        assertEquals(3, cleaned.errorAttempt)
        assertTrue(cleaned.invariantsHold())

        val status = checkNotNull(restore(
            """{"testing":false,"testStatus":{"message":"Failed","failed":true}}""",
        ))
        assertEquals(ServiceTestStatusDto("Failed", failed = true), status.testStatus)
        assertEquals(true, status.testStatus?.failed)

        // Explicit nulls on optional fields are fine; defaults missing fields.
        assertEquals(ServiceFormStateDto(), restore("""{"testing":false,"testStatus":null,"error":null}"""))
        assertEquals(0, checkNotNull(restore("""{"errorAttempt":0}""")).errorAttempt)
    }

    // ── Controller contract + lifecycle (former JNI-backed tests) ────────────

    @Test
    fun controllerDefaultsAndTestLifecycle() {
        val controller = ServiceFormStateController()
        try {
            assertFalse(controller.testing || controller.pickingModel || controller.editingModel || controller.editingKey)
            assertFalse(controller.backInProgress)
            assertNull(controller.testStatus)
            assertNull(controller.error)
            assertEquals(0, controller.errorAttempt)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                ServiceFormStateJson.encodeToString(ServiceFormStateDto.serializer(), controller.state),
            )
            assertEquals(
                ServiceFormStateDto(),
                ServiceFormStateJson.decodeFromString(ServiceFormStateDto.serializer(), DEFAULT_JSON),
            )

            controller.beginTest()
            assertTrue(controller.testing)
            assertNull(controller.testStatus)
            assertTrue(controller.saveJson().contains(""""testing":true"""))
            controller.finishTest(ServiceTestStatusDto("Connected · 3 models", failed = false))
            assertFalse(controller.testing)
            assertEquals(ServiceTestStatusDto("Connected · 3 models", false), controller.testStatus)
            assertTrue(
                controller.saveJson().contains(
                    """"testStatus":{"message":"Connected · 3 models","failed":false}""",
                ),
            )
            controller.beginTest()
            assertNull(controller.testStatus)
            controller.finishTest(ServiceTestStatusDto("HTTP 401", failed = true))
            assertEquals(true, controller.testStatus?.failed)
            assertEquals("HTTP 401", controller.testStatus?.message)

            // Input changes clear old status; cancellation only clears testing.
            controller.clearTestStatus()
            assertNull(controller.testStatus)
            controller.beginTest()
            controller.finishTest(null)
            assertFalse(controller.testing)
            assertNull(controller.testStatus)
            // Blank status message normalizes to null.
            controller.finishTest(ServiceTestStatusDto("   ", failed = true))
            assertNull(controller.testStatus)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerDialogTransitionsAreExclusive() {
        val controller = ServiceFormStateController()
        try {
            controller.openModelPicker()
            assertTrue(controller.pickingModel)
            assertFalse(controller.editingModel || controller.editingKey)
            controller.openManualModel()
            assertTrue(controller.editingModel)
            assertFalse(controller.pickingModel || controller.editingKey)
            controller.closeManualModelToPicker()
            assertTrue(controller.pickingModel)
            assertFalse(controller.editingModel)
            controller.closeModelPicker()
            assertFalse(controller.pickingModel || controller.editingModel || controller.editingKey)

            controller.openManualModel()
            controller.finishManualModel()
            assertFalse(controller.editingModel)
            assertFalse(controller.pickingModel)

            controller.openKeyEditor()
            assertTrue(controller.editingKey)
            assertFalse(controller.pickingModel || controller.editingModel)
            controller.openModelPicker()
            assertTrue(controller.pickingModel)
            assertFalse(controller.editingKey)
            controller.openManualModel()
            controller.openKeyEditor()
            assertTrue(controller.editingKey)
            assertFalse(controller.editingModel)
            controller.closeKeyEditor()
            assertFalse(controller.editingKey)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerBackSaveErrorAndAttemptCounter() {
        val controller = ServiceFormStateController()
        try {
            controller.beginBack()
            assertTrue(controller.backInProgress)
            controller.failBack("No API key")
            assertFalse(controller.backInProgress)
            assertEquals("No API key", controller.error)
            assertEquals(1, controller.errorAttempt)

            controller.beginBack()
            controller.failBack("No API key")
            assertEquals(2, controller.errorAttempt)
            assertFalse(controller.backInProgress)

            controller.beginBack()
            controller.cancelBack()
            assertFalse(controller.backInProgress)
            assertEquals("No API key", controller.error)
            assertEquals(2, controller.errorAttempt)

            controller.clearError()
            assertNull(controller.error)
            assertEquals(2, controller.errorAttempt)
            // Blank failure clears the message but still counts the attempt.
            controller.beginBack()
            controller.failBack("   ")
            assertNull(controller.error)
            assertEquals(3, controller.errorAttempt)
            // Unrelated events keep backInProgress.
            controller.beginBack()
            controller.beginTest()
            assertTrue(controller.backInProgress && controller.testing)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerResetAndClosedControllerAreIdempotent() {
        val controller = ServiceFormStateController()
        try {
            controller.beginTest()
            controller.openKeyEditor()
            controller.beginBack()
            controller.failBack("boom")
            controller.finishTest(ServiceTestStatusDto("connected", failed = false))
            assertEquals(1, controller.errorAttempt)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginTest())
            assertNull(controller.finishTest(ServiceTestStatusDto("late", true)))
            assertNull(controller.clearTestStatus())
            assertNull(controller.openModelPicker())
            assertNull(controller.closeModelPicker())
            assertNull(controller.openManualModel())
            assertNull(controller.closeManualModelToPicker())
            assertNull(controller.finishManualModel())
            assertNull(controller.openKeyEditor())
            assertNull(controller.closeKeyEditor())
            assertNull(controller.beginBack())
            assertNull(controller.failBack("late"))
            assertNull(controller.cancelBack())
            assertNull(controller.clearError())
            assertNull(controller.reset())
            assertNull(controller.dispatch("""{"type":"beginTest"}"""))
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerInvalidEventsRestoreSaverAndIndependentControllers() {
        val controller = ServiceFormStateController()
        try {
            controller.openManualModel()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","status":7}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","status":{"message":7,"failed":false}}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","status":{"message":"x","failed":"no"}}"""))
            assertNull(controller.dispatch("""{"type":"failBack"}"""))
            assertNull(controller.dispatch("""{"type":"failBack","message":7}"""))
            assertNull(controller.dispatch("""{"type":"failBack","message":null}"""))
            assertNull(controller.dispatch("""{"type":"beginTest"} trailing"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"failBack","message":"bad","future":1}""")
            assertEquals("bad", controller.error)
            assertEquals(1, controller.errorAttempt)
            assertTrue(controller.editingModel)
        } finally {
            controller.close()
        }

        val conflict = ServiceFormStateController(
            """{"pickingModel":true,"editingModel":true,"editingKey":true,"error":"   ","errorAttempt":3,"future":1}""",
        )
        try {
            assertTrue(conflict.editingModel)
            assertFalse(conflict.pickingModel || conflict.editingKey)
            assertNull(conflict.error)
            assertEquals(3, conflict.errorAttempt)
            assertEquals(
                """{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":true,"editingKey":false,"error":null,"errorAttempt":3,"backInProgress":false}""",
                conflict.saveJson(),
            )
        } finally {
            conflict.close()
        }
        val cleaned = ServiceFormStateController(
            """{"testing":true,"testStatus":{"message":"   ","failed":false},"error":"  ","errorAttempt":2}""",
        )
        try {
            assertNull(cleaned.testStatus)
            assertNull(cleaned.error)
            assertTrue(cleaned.testing)
            assertEquals(2, cleaned.errorAttempt)
        } finally {
            cleaned.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"testing":"yes"}""",
            """{"pickingModel":1}""",
            """{"errorAttempt":-1}""",
            """{"errorAttempt":"1"}""",
            """{"backInProgress":"yes"}""",
            """{"testStatus":{"message":"x","failed":"no"}}""",
            """{"testing":null}""",
            """{"error":7}""",
            """{"errorAttempt":1.5}""",
            """{"testStatus":[]}""",
            """{"testing":false} trailing""",
        )) {
            val fallback = ServiceFormStateController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
                assertEquals(ServiceFormStateDto(), fallback.state)
            } finally {
                fallback.close()
            }
        }

        val saved = ServiceFormStateController()
        saved.beginBack()
        saved.failBack("failed")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(ServiceFormStateController.saver.restore(encoded))
        try {
            assertEquals("failed", roundTrip.error)
            assertEquals(1, roundTrip.errorAttempt)
            assertFalse(roundTrip.backInProgress)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ServiceFormStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ServiceFormStateController()
        val b = ServiceFormStateController()
        try {
            a.openModelPicker()
            b.failBack("b error")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b error", b.error)
            assertNull(a.openModelPicker())
            // A late save on a closed controller yields the cleared default, never resurrects state.
            assertEquals(DEFAULT_JSON, a.saveJson())
        } finally {
            a.close()
            b.close()
        }
    }
}
