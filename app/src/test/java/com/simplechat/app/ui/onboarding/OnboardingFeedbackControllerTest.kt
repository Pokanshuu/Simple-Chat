package com.simplechat.app.ui.onboarding

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin onboarding feedback
 * state machine and controller (formerly Rust `chat_ui::onboarding_feedback`).
 *
 * Ported one-for-one from the former Rust tests
 * (`default_and_begin_finish_success_wire`,
 * `finish_with_error_sets_message_after_busy_clears`,
 * `fail_local_and_clear_error_leave_busy_untouched`,
 * `cancel_clears_busy_but_keeps_error`,
 * `reset_and_close_clear_everything_idempotently`,
 * `malformed_events_are_rejected_without_mutating_state`,
 * `restore_cleans_blank_messages_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (begin/finish wire, retry clearing the message,
 * failLocal not touching busy, cancel keeping the error, reset/close, Saver,
 * independent controllers).
 */
class OnboardingFeedbackControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"busy":false,"error":null}"""
    }

    private fun OnboardingFeedbackStateDto.applyJson(json: String): OnboardingFeedbackStateDto? =
        parseOnboardingFeedbackEvent(json)?.let { apply(it) }

    private fun OnboardingFeedbackStateDto.toJson(): String =
        OnboardingFeedbackJson.encodeToString(OnboardingFeedbackStateDto.serializer(), this)

    private fun restore(json: String): OnboardingFeedbackStateDto? = decodeOnboardingFeedbackState(json)

    private fun applyChecked(state: OnboardingFeedbackStateDto, json: String): OnboardingFeedbackStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports (7) ──────────────────────────────────────────────────

    @Test
    fun defaultAndBeginFinishSuccessWire() {
        val state = OnboardingFeedbackStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())

        val busy = applyChecked(state, """{"type":"begin"}""")
        assertEquals("""{"busy":true,"error":null}""", busy.toJson())
        assertTrue(busy.busy)
        val finished = applyChecked(busy, """{"type":"finish","error":null}""")
        assertEquals(DEFAULT_JSON, finished.toJson())
        assertFalse(finished.busy)
        assertNull(finished.error)
        // Finish without any error field keeps the existing null message.
        val finishedAgain = applyChecked(busy, """{"type":"finish"}""")
        assertEquals(DEFAULT_JSON, finishedAgain.toJson())
        assertEquals(finished, finishedAgain)
    }

    @Test
    fun finishWithErrorSetsMessageAfterBusyClears() {
        val busy = applyChecked(OnboardingFeedbackStateDto(), """{"type":"begin"}""")
        val rejected = applyChecked(busy, """{"type":"finish","error":"Key was rejected"}""")
        assertEquals("""{"busy":false,"error":"Key was rejected"}""", rejected.toJson())
        assertFalse(rejected.busy)
        assertEquals("Key was rejected", rejected.error)
        // A later attempt clears the previous message through begin.
        val retry = applyChecked(rejected, """{"type":"begin"}""")
        assertEquals("""{"busy":true,"error":null}""", retry.toJson())
        // Finish without an error keeps whatever error was already there.
        val kept = applyChecked(
            applyChecked(OnboardingFeedbackStateDto(), """{"type":"failLocal","message":"format"}"""),
            """{"type":"finish"}""",
        )
        assertEquals("""{"busy":false,"error":"format"}""", kept.toJson())
        // Blank finish error does not overwrite an existing message.
        val blankOnExisting = applyChecked(
            applyChecked(OnboardingFeedbackStateDto(), """{"type":"failLocal","message":"format"}"""),
            """{"type":"finish","error":"   "}""",
        )
        assertEquals("format", blankOnExisting.error)
        // Blank finish error from a clean busy state leaves the message null.
        val blank = applyChecked(busy, """{"type":"finish","error":"   "}""")
        assertEquals(DEFAULT_JSON, blank.toJson())
        // Finish with an error also clears busy from an idle state.
        val idleError = applyChecked(OnboardingFeedbackStateDto(), """{"type":"finish","error":"boom"}""")
        assertFalse(idleError.busy)
        assertEquals("boom", idleError.error)
    }

    @Test
    fun failLocalAndClearErrorLeaveBusyUntouched() {
        val idle = OnboardingFeedbackStateDto()
        val invalid = applyChecked(idle, """{"type":"failLocal","message":"invalid key format"}""")
        assertEquals("""{"busy":false,"error":"invalid key format"}""", invalid.toJson())
        assertFalse(invalid.busy)
        val cleared = applyChecked(invalid, """{"type":"clearError"}""")
        assertEquals(DEFAULT_JSON, cleared.toJson())
        assertEquals(cleared, applyChecked(cleared, """{"type":"clearError"}"""))
        // failLocal while busy keeps busy=true.
        val busy = applyChecked(idle, """{"type":"begin"}""")
        val busyError = applyChecked(busy, """{"type":"failLocal","message":"read failed"}""")
        assertTrue(busyError.busy)
        assertEquals("read failed", busyError.error)
        // Blank failLocal clears the message but leaves busy as-is.
        val blank = applyChecked(busyError, """{"type":"failLocal","message":"  "}""")
        assertTrue(blank.busy)
        assertNull(blank.error)
        // A non-blank failLocal message is kept verbatim (surrounding spaces included).
        val padded = applyChecked(idle, """{"type":"failLocal","message":"  oops  "}""")
        assertEquals("  oops  ", padded.error)
    }

    @Test
    fun cancelClearsBusyButKeepsError() {
        val busyError = applyChecked(
            applyChecked(OnboardingFeedbackStateDto(), """{"type":"begin"}"""),
            """{"type":"failLocal","message":"import failed"}""",
        )
        val cancelled = applyChecked(busyError, """{"type":"cancel"}""")
        assertFalse(cancelled.busy)
        assertEquals("import failed", cancelled.error)
        assertEquals("""{"busy":false,"error":"import failed"}""", cancelled.toJson())
        val idleCancel = applyChecked(OnboardingFeedbackStateDto(), """{"type":"cancel"}""")
        assertEquals(DEFAULT_JSON, idleCancel.toJson())
        // Cancel only affects busy: error (including null) is kept.
        val busyOnly = applyChecked(OnboardingFeedbackStateDto(), """{"type":"begin"}""")
        assertEquals(DEFAULT_JSON, applyChecked(busyOnly, """{"type":"cancel"}""").toJson())
    }

    @Test
    fun resetAndCloseClearEverythingIdempotently() {
        val dirty = applyChecked(
            applyChecked(OnboardingFeedbackStateDto(), """{"type":"begin"}"""),
            """{"type":"failLocal","message":"boom"}""",
        )
        assertTrue(dirty.busy)
        assertEquals("boom", dirty.error)
        for (kind in listOf("reset", "close")) {
            val cleared = applyChecked(dirty, """{"type":"$kind"}""")
            assertEquals(OnboardingFeedbackStateDto(), cleared)
            assertEquals(DEFAULT_JSON, cleared.toJson())
            assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = applyChecked(OnboardingFeedbackStateDto(), """{"type":"begin"}""")
        val expected = state.copy()
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"finish","error":7}""",
            """{"type":"finish","error":false}""",
            """{"type":"finish","error":[]}""",
            """{"type":"finish","error":{}}""",
            """{"type":"failLocal"}""",
            """{"type":"failLocal","message":7}""",
            """{"type":"failLocal","message":null}""",
            """{"type":"failLocal","message":false}""",
            """{"type":"begin"} trailing""",
            """{"type":"cancel","future":1} trailing""",
            "[]",
            "null",
            "0",
            "",
            "not json",
            "{",
        )) {
            assertNull("bad event must be rejected: $bad", state.applyJson(bad))
            assertEquals("rejected event mutated state: $bad", expected, state)
        }
        // Unknown fields on valid events are ignored; events still apply.
        val finished = applyChecked(state, """{"type":"finish","error":"rejected","future":1}""")
        assertFalse(finished.busy)
        assertEquals("rejected", finished.error)
        val began = applyChecked(finished, """{"type":"begin","future":1}""")
        assertTrue(began.busy)
        assertNull(began.error)
    }

    @Test
    fun restoreCleansBlankMessagesAndRejectsBadShapes() {
        for (blank in listOf("  ", "{}", DEFAULT_JSON, "\t\n")) {
            assertEquals(OnboardingFeedbackStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            "0",
            "true",
            """"busy"""",
            """{"busy":"yes"}""",
            """{"busy":1}""",
            """{"busy":null}""",
            """{"busy":"true"}""",
            """{"error":7}""",
            """{"error":[]}""",
            """{"error":false}""",
            """{"error":{}}""",
            """{"busy":false} trailing""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        val cleaned = checkNotNull(restore("""{"busy":true,"error":"   ","future":1}"""))
        assertTrue(cleaned.busy)
        assertNull(cleaned.error)
        assertTrue(cleaned.invariantsHold())
        assertEquals("""{"busy":true,"error":null}""", cleaned.toJson())

        val restored = checkNotNull(restore("""{"busy":false,"error":"Key rejected"}"""))
        assertEquals("""{"busy":false,"error":"Key rejected"}""", restored.toJson())
        // Explicit null error and missing busy default cleanly.
        assertEquals(DEFAULT_JSON, checkNotNull(restore("""{"busy":false,"error":null}""")).toJson())
        assertEquals("""{"busy":true,"error":null}""", checkNotNull(restore("""{"busy":true}""")).toJson())
    }

    // ── Controller contract + lifecycle (former JNI-backed tests) ────────────

    @Test
    fun controllerDefaultAndBeginFinishSuccessWire() {
        val controller = OnboardingFeedbackController()
        try {
            assertFalse(controller.busy)
            assertNull(controller.error)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                OnboardingFeedbackJson.encodeToString(OnboardingFeedbackStateDto.serializer(), controller.state),
            )
            assertEquals(
                OnboardingFeedbackStateDto(),
                OnboardingFeedbackJson.decodeFromString(OnboardingFeedbackStateDto.serializer(), DEFAULT_JSON),
            )

            controller.begin()
            assertTrue(controller.busy)
            assertNull(controller.error)
            assertEquals("""{"busy":true,"error":null}""", controller.saveJson())
            controller.finish()
            assertFalse(controller.busy)
            assertNull(controller.error)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            // Finish without an error argument keeps the existing null message.
            assertEquals(controller.state, controller.finish(null))
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerFinishWithErrorAndRetryClearsMessage() {
        val controller = OnboardingFeedbackController()
        try {
            controller.begin()
            controller.finish("Key was rejected")
            assertFalse(controller.busy)
            assertEquals("Key was rejected", controller.error)
            assertEquals("""{"busy":false,"error":"Key was rejected"}""", controller.saveJson())
            // A later attempt clears the previous message through begin.
            controller.begin()
            assertTrue(controller.busy)
            assertNull(controller.error)
            assertEquals("""{"busy":true,"error":null}""", controller.saveJson())
            // Blank finish error does not overwrite an existing message.
            controller.finish("   ")
            assertFalse(controller.busy)
            assertNull(controller.error)
            controller.begin()
            controller.failLocal("format issue")
            controller.finish()
            assertEquals("""{"busy":false,"error":"format issue"}""", controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerFailLocalAndClearErrorLeaveBusyUntouched() {
        val controller = OnboardingFeedbackController()
        try {
            controller.failLocal("invalid key format")
            assertFalse(controller.busy)
            assertEquals("invalid key format", controller.error)
            controller.clearError()
            assertNull(controller.error)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.clearError())

            controller.begin()
            controller.failLocal("read failed")
            assertTrue(controller.busy)
            assertEquals("read failed", controller.error)
            controller.failLocal("  ")
            assertTrue(controller.busy)
            assertNull(controller.error)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerCancelClearsBusyButKeepsErrorAndResetClearsAll() {
        val controller = OnboardingFeedbackController()
        try {
            controller.begin()
            controller.failLocal("import failed")
            controller.cancel()
            assertFalse(controller.busy)
            assertEquals("import failed", controller.error)
            assertEquals("""{"busy":false,"error":"import failed"}""", controller.saveJson())
            controller.cancel()
            assertEquals("""{"busy":false,"error":"import failed"}""", controller.saveJson())

            for (kind in listOf("reset")) {
                controller.reset()
                assertFalse(controller.busy)
                assertNull(controller.error)
                assertEquals(DEFAULT_JSON, controller.saveJson())
            }
            controller.begin()
            controller.failLocal("boom")
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.begin())
            assertNull(controller.finish("late"))
            assertNull(controller.failLocal("late"))
            assertNull(controller.clearError())
            assertNull(controller.cancel())
            assertNull(controller.reset())
            assertNull(controller.dispatch("""{"type":"begin"}"""))
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerInvalidEventsRestoreSaverAndIndependentControllers() {
        val controller = OnboardingFeedbackController()
        try {
            controller.begin()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"finish","error":7}"""))
            assertNull(controller.dispatch("""{"type":"finish","error":false}"""))
            assertNull(controller.dispatch("""{"type":"failLocal"}"""))
            assertNull(controller.dispatch("""{"type":"failLocal","message":7}"""))
            assertNull(controller.dispatch("""{"type":"failLocal","message":null}"""))
            assertNull(controller.dispatch("""{"type":"begin"} trailing"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"finish","error":"rejected","future":1}""")
            assertFalse(controller.busy)
            assertEquals("rejected", controller.error)
            controller.dispatch("""{"type":"begin","future":1}""")
            assertTrue(controller.busy)
            assertNull(controller.error)
        } finally {
            controller.close()
        }

        val restored = OnboardingFeedbackController("""{"busy":true,"error":"   ","future":1}""")
        try {
            assertTrue(restored.busy)
            assertNull(restored.error)
            assertEquals("""{"busy":true,"error":null}""", restored.saveJson())
        } finally {
            restored.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"busy":"yes"}""",
            """{"error":7}""",
            """{"busy":null}""",
            """{"error":false}""",
            """{"busy":true} trailing""",
        )) {
            val fallback = OnboardingFeedbackController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
                assertEquals(OnboardingFeedbackStateDto(), fallback.state)
            } finally {
                fallback.close()
            }
        }

        val saved = OnboardingFeedbackController()
        saved.begin()
        saved.finish("rejected")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(OnboardingFeedbackController.saver.restore(encoded))
        try {
            assertFalse(roundTrip.busy)
            assertEquals("rejected", roundTrip.error)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(OnboardingFeedbackController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = OnboardingFeedbackController()
        val b = OnboardingFeedbackController()
        try {
            a.begin()
            b.failLocal("b error")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b error", b.error)
            assertNull(a.begin())
            assertEquals(DEFAULT_JSON, a.saveJson())
        } finally {
            a.close()
            b.close()
        }
    }
}
