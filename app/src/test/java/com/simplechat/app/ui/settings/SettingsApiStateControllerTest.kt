package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin settings API
 * feedback state machine and controller (formerly Rust
 * `chat_ui::settings_api_state`, registry 28).
 *
 * Ported from the former Rust tests (`default_and_begin_test_wire`,
 * `finish_test_success_sets_result_and_clears_testing`,
 * `finish_test_failure_sets_profile_error_without_result`,
 * `fail_profile_and_clear_events_behave_like_old_assignments`,
 * `saving_service_flag_is_independent_and_reset_clears_everything`,
 * `malformed_events_are_rejected_without_mutating_state`,
 * `restore_cleans_blank_messages_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (finish success/failure flow, closed flag, Saver,
 * independent controllers).
 */
class SettingsApiStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"testing":false,"testResult":null,"profileError":null,"savingService":false}"""
    }

    private fun SettingsApiStateDto.applyJson(json: String): SettingsApiStateDto? =
        parseSettingsApiEvent(json)?.let { apply(it) }

    private fun SettingsApiStateDto.toJson(): String =
        SettingsApiStateJson.encodeToString(SettingsApiStateDto.serializer(), this)

    private fun restore(json: String): SettingsApiStateDto? = decodeSettingsApiState(json)

    private fun applyChecked(state: SettingsApiStateDto, json: String): SettingsApiStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports ──────────────────────────────────────────────────────

    @Test
    fun defaultAndBeginTestWire() {
        val state = SettingsApiStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())

        val testing = applyChecked(state, """{"type":"beginTest"}""")
        assertEquals(
            """{"testing":true,"testResult":null,"profileError":null,"savingService":false}""",
            testing.toJson(),
        )
        assertTrue(testing.testing)
        // Repeated begin keeps the in-flight flag and drops any stale test result,
        // but keeps a pre-existing profile error like the old handler.
        val withError = applyChecked(state, """{"type":"failProfile","message":"bad key"}""")
        val restarted = applyChecked(withError, """{"type":"beginTest"}""")
        assertTrue(restarted.testing)
        assertNull(restarted.testResult)
        assertEquals("bad key", restarted.profileError)
    }

    @Test
    fun finishTestSuccessSetsResultAndClearsTesting() {
        val testing = applyChecked(SettingsApiStateDto(), """{"type":"beginTest"}""")
        val finished = applyChecked(
            testing,
            """{"type":"finishTest","result":"Connected · 12 models","error":null}""",
        )
        assertEquals(
            """{"testing":false,"testResult":"Connected · 12 models","profileError":null,"savingService":false}""",
            finished.toJson(),
        )
        // A second finish without result keeps the previous result (old finally
        // only cleared `testing`).
        val noop = applyChecked(finished, """{"type":"finishTest"}""")
        assertEquals(finished, noop)
        // A later begin clears the stale result again.
        val again = applyChecked(finished, """{"type":"beginTest"}""")
        assertTrue(again.testing)
        assertNull(again.testResult)
        // Explicit null result/error are treated like omitted fields.
        val explicitNull = applyChecked(
            finished,
            """{"type":"finishTest","result":null,"error":null}""",
        )
        assertEquals(finished, explicitNull)
    }

    @Test
    fun finishTestFailureSetsProfileErrorWithoutResult() {
        val testing = applyChecked(SettingsApiStateDto(), """{"type":"beginTest"}""")
        val failed = applyChecked(testing, """{"type":"finishTest","error":"HTTP 401"}""")
        assertEquals(
            """{"testing":false,"testResult":null,"profileError":"HTTP 401","savingService":false}""",
            failed.toJson(),
        )
        assertFalse(failed.testing)
        assertNull(failed.testResult)
        assertEquals("HTTP 401", failed.profileError)
        // Error and result can both arrive (independent assignments before finally).
        val both = applyChecked(
            testing,
            """{"type":"finishTest","result":"ok","error":"note"}""",
        )
        assertEquals("ok", both.testResult)
        assertEquals("note", both.profileError)
        assertFalse(both.testing)
        // A blank result/error leaves the respective existing value untouched.
        val blankUpdate = applyChecked(both, """{"type":"finishTest","result":"   ","error":"  "}""")
        assertEquals("ok", blankUpdate.testResult)
        assertEquals("note", blankUpdate.profileError)
    }

    @Test
    fun failProfileAndClearEventsBehaveLikeOldAssignments() {
        val state = applyChecked(
            SettingsApiStateDto(),
            """{"type":"failProfile","message":"save failed"}""",
        )
        assertEquals(
            """{"testing":false,"testResult":null,"profileError":"save failed","savingService":false}""",
            state.toJson(),
        )
        // beginTest keeps profileError; clearing only the test result leaves it.
        val testing = applyChecked(state, """{"type":"beginTest"}""")
        val finished = applyChecked(testing, """{"type":"finishTest","result":"ok"}""")
        assertEquals("save failed", finished.profileError)
        assertEquals("ok", finished.testResult)

        val onlyResultCleared = applyChecked(finished, """{"type":"clearTestResult"}""")
        assertNull(onlyResultCleared.testResult)
        assertEquals("save failed", onlyResultCleared.profileError)
        val onlyErrorCleared = applyChecked(finished, """{"type":"clearProfileError"}""")
        assertNull(onlyErrorCleared.profileError)
        assertEquals("ok", onlyErrorCleared.testResult)

        val cleared = applyChecked(finished, """{"type":"clearFeedback"}""")
        assertNull(cleared.testResult)
        assertNull(cleared.profileError)
        assertFalse(cleared.testing || cleared.savingService)
        // Blank failProfile clears the message instead of storing empty text.
        val blank = applyChecked(state, """{"type":"failProfile","message":"   "}""")
        assertNull(blank.profileError)
    }

    @Test
    fun savingServiceFlagIsIndependentAndResetClearsEverything() {
        val saving = applyChecked(SettingsApiStateDto(), """{"type":"setSaving","value":true}""")
        assertTrue(saving.savingService)
        assertFalse(saving.testing)
        val withFeedback = applyChecked(
            applyChecked(saving, """{"type":"beginTest"}"""),
            """{"type":"finishTest","result":"ok"}""",
        )
        assertTrue(withFeedback.savingService && !withFeedback.testing)
        assertEquals("ok", withFeedback.testResult)

        val stopped = applyChecked(withFeedback, """{"type":"setSaving","value":false}""")
        assertFalse(stopped.savingService)
        assertEquals("ok", stopped.testResult)

        for (kind in listOf("reset", "close")) {
            val cleared = applyChecked(withFeedback, """{"type":"$kind"}""")
            assertEquals(SettingsApiStateDto(), cleared)
            assertEquals(DEFAULT_JSON, cleared.toJson())
            assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = applyChecked(
            applyChecked(SettingsApiStateDto(), """{"type":"setSaving","value":true}"""),
            """{"type":"beginTest"}""",
        )
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"finishTest","result":7}""",
            """{"type":"finishTest","error":false}""",
            """{"type":"finishTest","result":null,"error":7}""",
            """{"type":"failProfile"}""",
            """{"type":"failProfile","message":7}""",
            """{"type":"failProfile","message":null}""",
            """{"type":"setSaving"}""",
            """{"type":"setSaving","value":"yes"}""",
            """{"type":"setSaving","value":1}""",
            """{"type":"setSaving","value":null}""",
            "[]",
            "null",
            "",
            "not json",
        )) {
            assertNull("bad event must be rejected: $bad", state.applyJson(bad))
        }
        assertEquals("rejected events must not mutate state", true, state.testing)
        assertEquals(true, state.savingService)
        // Unknown fields on valid events are ignored; finishTest still clears testing.
        val finished = applyChecked(
            state,
            """{"type":"finishTest","result":"ok","future":1}""",
        )
        assertFalse(finished.testing)
        assertTrue(finished.savingService)
        assertEquals("ok", finished.testResult)
        val stillSaving = applyChecked(
            finished,
            """{"type":"setSaving","value":false,"future":1}""",
        )
        assertFalse(stillSaving.savingService)
    }

    @Test
    fun restoreCleansBlankMessagesAndRejectsBadShapes() {
        for (blank in listOf("  ", "\t\n", "{}", DEFAULT_JSON)) {
            assertEquals(SettingsApiStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            """{"testing":"yes"}""",
            """{"testResult":7}""",
            """{"profileError":[]}""",
            """{"savingService":1}""",
            """{"testing":null}""",
            """{"savingService":"true"}""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        val normalized = checkNotNull(restore(
            """{"testing":true,"testResult":"   ","profileError":"  oops  ","savingService":true,"future":1}""",
        ))
        assertTrue(normalized.testing && normalized.savingService)
        assertNull(normalized.testResult)
        assertEquals("  oops  ", normalized.profileError)
        assertTrue(normalized.invariantsHold())

        val restored = restore(
            """{"testing":false,"testResult":"ok","profileError":"warn","savingService":false}""",
        )
        assertEquals("ok", restored?.testResult)
        assertEquals("warn", restored?.profileError)
    }

    // ── Controller lifecycle (former JNI-backed tests) ───────────────────────

    @Test
    fun finishTestSuccessAndFailureFlowThroughController() {
        val controller = SettingsApiStateController()
        try {
            controller.beginTest()
            controller.finishTest(result = "Connected · 12 models")
            assertFalse(controller.testing)
            assertEquals("Connected · 12 models", controller.testResult)
            assertNull(controller.profileError)
            assertEquals(
                """{"testing":false,"testResult":"Connected · 12 models","profileError":null,"savingService":false}""",
                controller.saveJson(),
            )
            // Finish without result keeps the previous result (old finally only cleared testing).
            val before = controller.state
            assertEquals(before, controller.finishTest())

            // Next test clears stale result; failure sets profile error, no result.
            controller.beginTest()
            assertTrue(controller.testing)
            assertNull(controller.testResult)
            controller.finishTest(error = "HTTP 401")
            assertFalse(controller.testing)
            assertNull(controller.testResult)
            assertEquals("HTTP 401", controller.profileError)
            assertEquals(
                """{"testing":false,"testResult":null,"profileError":"HTTP 401","savingService":false}""",
                controller.saveJson(),
            )
            // Result and error may both arrive (independent assignments before finally).
            controller.beginTest()
            controller.finishTest(result = "ok", error = "note")
            assertEquals("ok", controller.testResult)
            assertEquals("note", controller.profileError)
            assertFalse(controller.testing)
        } finally {
            controller.close()
        }
    }

    @Test
    fun failProfileAndClearEventsThroughController() {
        val controller = SettingsApiStateController()
        try {
            controller.failProfile("save failed")
            assertEquals("save failed", controller.profileError)
            // beginTest keeps profileError, finish success keeps it as well.
            controller.beginTest()
            assertEquals("save failed", controller.profileError)
            controller.finishTest(result = "ok")
            assertEquals("save failed", controller.profileError)
            assertEquals("ok", controller.testResult)

            controller.clearTestResult()
            assertNull(controller.testResult)
            assertEquals("save failed", controller.profileError)
            controller.clearProfileError()
            assertNull(controller.profileError)

            controller.failProfile("save failed")
            controller.clearFeedback()
            assertNull(controller.profileError)
            assertNull(controller.testResult)
            assertFalse(controller.testing || controller.savingService)
            // Blank error clears the message instead of storing empty text.
            controller.failProfile("   ")
            assertNull(controller.profileError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun savingFlagIsIndependentAndClosedControllerIsIdempotent() {
        val controller = SettingsApiStateController()
        try {
            controller.setSaving(true)
            assertTrue(controller.savingService)
            assertFalse(controller.testing)
            controller.beginTest()
            controller.finishTest(result = "ok")
            assertEquals("ok", controller.testResult)
            assertTrue(controller.savingService)
            controller.setSaving(false)
            assertFalse(controller.savingService)
            assertEquals("ok", controller.testResult)

            controller.setSaving(true)
            controller.reset()
            assertFalse(controller.savingService || controller.testing)
            assertNull(controller.testResult)
            assertNull(controller.profileError)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginTest())
            assertNull(controller.finishTest(result = "late"))
            assertNull(controller.failProfile("late"))
            assertNull(controller.clearProfileError())
            assertNull(controller.clearTestResult())
            assertNull(controller.clearFeedback())
            assertNull(controller.setSaving(true))
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsControllerRestoreSaverAndIndependentControllers() {
        val controller = SettingsApiStateController()
        try {
            controller.setSaving(true)
            controller.beginTest()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","result":7}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","error":false}"""))
            assertNull(controller.dispatch("""{"type":"failProfile"}"""))
            assertNull(controller.dispatch("""{"type":"setSaving"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; finish still clears testing.
            assertEquals(
                before,
                controller.dispatch("""{"type":"setSaving","value":true,"future":1}"""),
            )
            controller.dispatch("""{"type":"finishTest","result":"ok","future":1}""")
            assertFalse(controller.testing)
            assertEquals("ok", controller.testResult)
            assertTrue(controller.savingService)
        } finally {
            controller.close()
        }

        val restored = SettingsApiStateController(
            """{"testing":true,"testResult":"  ","profileError":"boom","savingService":true,"future":1}""",
        )
        try {
            assertTrue(restored.testing && restored.savingService)
            assertNull(restored.testResult)
            assertEquals("boom", restored.profileError)
            restored.finishTest(result = "ok")
            assertEquals("ok", restored.testResult)
            assertEquals("boom", restored.profileError)
        } finally {
            restored.close()
        }
        for (bad in listOf(
            "",
            "[]",
            "{not json",
            """{"testing":"yes"}""",
            """{"testResult":7}""",
            """{"savingService":1}""",
        )) {
            val fallback = SettingsApiStateController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = SettingsApiStateController()
        saved.setSaving(true)
        saved.beginTest()
        saved.finishTest(result = "ok")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SettingsApiStateController.saver.restore(encoded))
        try {
            assertEquals("ok", roundTrip.testResult)
            assertTrue(roundTrip.savingService)
            assertFalse(roundTrip.testing)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsApiStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SettingsApiStateController()
        val b = SettingsApiStateController()
        try {
            a.beginTest()
            b.failProfile("b error")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b error", b.profileError)
            assertNull(a.beginTest())
        } finally {
            a.close()
            b.close()
        }
    }
}
