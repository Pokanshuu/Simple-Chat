package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for the conversation-switch
 * transition state machine (formerly Rust `chat_ui::conversation_transition`,
 * registry 23).
 *
 * Ports all 8 former Rust tests plus the original controller tests.
 */
class ConversationTransitionControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"switching":false,"loading":false,"showLoading":false,"previousConversationId":null}"""
        const val FULL_JSON =
            """{"switching":true,"loading":true,"showLoading":true,"previousConversationId":"c1"}"""
    }

    private fun json(state: ConversationTransitionStateDto): String =
        ConversationTransitionJson.encodeToString(ConversationTransitionStateDto.serializer(), state)

    private fun event(json: String): ConversationTransitionEvent =
        checkNotNull(parseConversationTransitionEvent(json)) { "valid event json: $json" }

    private fun apply(state: ConversationTransitionStateDto, eventJson: String): ConversationTransitionStateDto {
        val next = state.apply(event(eventJson))
        assertTrue("invariant broken by $eventJson: $next", next.invariantsHold())
        return next
    }

    private fun state(json: String): ConversationTransitionStateDto =
        checkNotNull(decodeConversationTransitionState(json)) { "valid state json: $json" }

    // ── Rust port: conversation_transition.rs (8 tests) ──────────────────────

    @Test
    fun defaultWireAndFirstSwitchHasNoSpinnerEligibility() {
        val state = ConversationTransitionStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(state.invariantsHold())

        // Initial effect with null id: only records previous=null, switching stays false.
        val initialNull = apply(state, """{"type":"beginConversationChange"}""")
        assertEquals(state, initialNull)

        // First non-null id (previous was null): switching but not loading.
        val first = apply(state, """{"type":"beginConversationChange","conversationId":"c1"}""")
        assertTrue(first.switching && !first.loading && !first.showLoading)
        assertEquals("c1", first.previousConversationId)
        assertEquals(
            """{"switching":true,"loading":false,"showLoading":false,"previousConversationId":"c1"}""",
            json(first),
        )
        assertTrue(first.invariantsHold())
    }

    @Test
    fun switchFromAnotherConversationSetsLoadingAndDelayedSpinner() {
        val state = apply(
            apply(ConversationTransitionStateDto(), """{"type":"beginConversationChange","conversationId":"c1"}"""),
            """{"type":"finishConversationChange"}""",
        )
        assertEquals("c1", state.previousConversationId)
        assertFalse(state.switching || state.loading)

        val switching = apply(state, """{"type":"beginConversationChange","conversationId":"c2"}""")
        assertTrue(switching.switching && switching.loading && !switching.showLoading)
        assertEquals("c2", switching.previousConversationId)
        val spinner = apply(switching, """{"type":"showSpinner"}""")
        assertTrue(spinner.showLoading && spinner.loading && spinner.switching)
        val hidden = apply(spinner, """{"type":"hideSpinner"}""")
        assertFalse(hidden.showLoading)
        assertTrue(hidden.loading)
        val finished = apply(spinner, """{"type":"finishConversationChange"}""")
        assertFalse(finished.switching || finished.loading || finished.showLoading)
        assertEquals("c2", finished.previousConversationId)
        assertTrue(finished.invariantsHold())
    }

    @Test
    fun showSpinnerIsIgnoredUnlessLoadingAndFinishClearsEverything() {
        val first = apply(
            ConversationTransitionStateDto(),
            """{"type":"beginConversationChange","conversationId":"c1"}""",
        )
        // First switch from null previous is not loading -> spinner request ignored.
        assertEquals(first, apply(first, """{"type":"showSpinner"}"""))
        val finished = apply(first, """{"type":"finishConversationChange"}""")
        assertFalse(finished.switching || finished.loading || finished.showLoading)
        // Repeated finish is idempotent.
        assertEquals(finished, apply(finished, """{"type":"finishConversationChange"}"""))
    }

    @Test
    fun nullConversationClearsSwitchingLoadingAndPrevious() {
        val loading = apply(
            apply(
                apply(
                    ConversationTransitionStateDto(),
                    """{"type":"beginConversationChange","conversationId":"c1"}""",
                ),
                """{"type":"finishConversationChange"}""",
            ),
            """{"type":"beginConversationChange","conversationId":"c2"}""",
        )
        assertTrue(loading.switching && loading.loading)
        val nulled = apply(loading, """{"type":"beginConversationChange","conversationId":null}""")
        assertFalse(nulled.switching || nulled.loading || nulled.showLoading)
        assertNull(nulled.previousConversationId)
        assertTrue(nulled.invariantsHold())
        // A later non-null id starts from previous=null: no spinner eligibility.
        val later = apply(nulled, """{"type":"beginConversationChange","conversationId":"c3"}""")
        assertTrue(later.switching && !later.loading && !later.showLoading)
        assertEquals("c3", later.previousConversationId)
    }

    @Test
    fun blankConversationIdIsTreatedAsNull() {
        val state = apply(
            ConversationTransitionStateDto(),
            """{"type":"beginConversationChange","conversationId":" c1 "}""",
        )
        assertEquals(" c1 ", state.previousConversationId)
        val blank = apply(state, """{"type":"beginConversationChange","conversationId":"   "}""")
        assertNull(blank.previousConversationId)
        assertFalse(blank.switching)
    }

    @Test
    fun resetAndCloseClearPreviousAndAllFlagsIdempotently() {
        val busy = apply(
            apply(
                apply(
                    apply(
                        ConversationTransitionStateDto(),
                        """{"type":"beginConversationChange","conversationId":"c1"}""",
                    ),
                    """{"type":"finishConversationChange"}""",
                ),
                """{"type":"beginConversationChange","conversationId":"c2"}""",
            ),
            """{"type":"showSpinner"}""",
        )
        for (kind in listOf("reset", "close")) {
            val cleared = apply(busy, """{"type":"$kind"}""")
            assertEquals(ConversationTransitionStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = apply(
            ConversationTransitionStateDto(),
            """{"type":"beginConversationChange","conversationId":"c1"}""",
        )
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"beginConversationChange","conversationId":7}""",
            """{"type":"beginConversationChange","conversationId":true}""",
            """{"type":"beginConversationChange","conversationId":["c1"]}""",
            """[]""",
            """null""",
            """{"type":7}""",
            """{"type":"showSpinner","value":"yes",""",
            "",
            "not json",
        )) {
            assertNull("should reject $bad", parseConversationTransitionEvent(bad))
        }
        // Unit variant with unknown fields is accepted and ignores them.
        val accepted = parseConversationTransitionEvent("""{"type":"showSpinner","value":"yes"}""")
        assertEquals(ConversationTransitionEvent.ShowSpinner, accepted)
        assertEquals(state, state.apply(checkNotNull(accepted)))
        // Missing conversationId defaults null; unknown fields on valid events ignored.
        assertFalse(apply(state, """{"type":"finishConversationChange","future":1}""").switching)
        val missingId = apply(state, """{"type":"beginConversationChange"}""")
        assertNull(missingId.previousConversationId)
        assertFalse(missingId.switching)
    }

    @Test
    fun restoreCleansImpossibleCombinationsAndRejectsBadShapes() {
        assertEquals(ConversationTransitionStateDto(), decodeConversationTransitionState("  "))
        assertEquals(ConversationTransitionStateDto(), decodeConversationTransitionState("{}"))
        assertNull(decodeConversationTransitionState("[]"))
        assertNull(decodeConversationTransitionState("{bad"))
        assertNull(decodeConversationTransitionState("""{"switching":"yes"}"""))
        assertNull(decodeConversationTransitionState("""{"previousConversationId":5}"""))
        assertNull(decodeConversationTransitionState("""{"loading":1}"""))
        assertNull(decodeConversationTransitionState("""{"showLoading":null}"""))
        assertNull(decodeConversationTransitionState("""{"switching":true,"loading":"false"}"""))

        val broken = state(
            """{"switching":false,"loading":true,"showLoading":true,"previousConversationId":"  "}""",
        )
        assertFalse(broken.loading || broken.showLoading || broken.switching)
        assertNull(broken.previousConversationId)
        assertTrue(broken.invariantsHold())

        val loadingWithoutSpinner = state(
            """{"switching":true,"loading":true,"showLoading":false,"previousConversationId":"c1","future":1}""",
        )
        assertTrue(loadingWithoutSpinner.switching && loadingWithoutSpinner.loading)
        assertFalse(loadingWithoutSpinner.showLoading)
        assertTrue(loadingWithoutSpinner.invariantsHold())

        val spinner = state(
            """{"switching":true,"loading":true,"showLoading":true,"previousConversationId":"c2"}""",
        )
        assertTrue(spinner.showLoading && spinner.invariantsHold())
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun defaultAndStateDtoMatchWireShape() {
        val empty = ConversationTransitionStateDto()
        assertEquals(DEFAULT_JSON, ConversationTransitionJson.encodeToString(ConversationTransitionStateDto.serializer(), empty))
        assertEquals(empty, ConversationTransitionJson.decodeFromString(ConversationTransitionStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ConversationTransitionJson.decodeFromString(ConversationTransitionStateDto.serializer(), "{}"))

        val full = ConversationTransitionStateDto(true, true, true, "c1")
        val encoded = ConversationTransitionJson.encodeToString(ConversationTransitionStateDto.serializer(), full)
        assertEquals(FULL_JSON, encoded)
        assertEquals(full, ConversationTransitionJson.decodeFromString(ConversationTransitionStateDto.serializer(), encoded))
    }

    @Test
    fun firstConversationSwitchDoesNotEligiblyLoadButLaterSwitchDoes() {
        val controller = ConversationTransitionController()
        try {
            // Initial effect with null id: no switch, previous stays null.
            controller.beginConversationChange(null)
            assertFalse(controller.switching)
            assertFalse(controller.loading)
            assertNull(controller.previousConversationId)

            // First non-null id: previous was null -> switching only.
            controller.beginConversationChange("c1")
            assertTrue(controller.switching)
            assertFalse(controller.loading)
            assertFalse(controller.showLoading)
            assertEquals("c1", controller.previousConversationId)
            assertNull(controller.showSpinner()?.takeIf { it.showLoading })

            controller.finishConversationChange()
            assertFalse(controller.switching || controller.loading || controller.showLoading)
            assertEquals("c1", controller.previousConversationId)

            // Switch from another conversation: loading eligible, spinner after delay.
            controller.beginConversationChange("c2")
            assertTrue(controller.switching && controller.loading)
            assertFalse(controller.showLoading)
            controller.showSpinner()
            assertTrue(controller.showLoading)
            assertEquals("c2", controller.previousConversationId)

            controller.hideSpinner()
            assertFalse(controller.showLoading)
            assertTrue(controller.loading)
            controller.finishConversationChange()
            assertFalse(controller.switching || controller.loading || controller.showLoading)
            assertEquals("c2", controller.previousConversationId)
        } finally {
            controller.close()
        }
    }

    @Test
    fun showSpinnerIsIgnoredUnlessLoadingAndFinishIsIdempotent() {
        val controller = ConversationTransitionController()
        try {
            controller.beginConversationChange("c1")
            val before = controller.state
            assertEquals(before, controller.showSpinner())
            assertFalse(controller.showLoading)
            controller.finishConversationChange()
            assertEquals("c1", controller.previousConversationId)
            controller.finishConversationChange()
            assertFalse(controller.switching || controller.loading || controller.showLoading)

            controller.beginConversationChange("c2")
            controller.showSpinner()
            assertTrue(controller.showLoading)
            controller.finishConversationChange()
            assertFalse(controller.showLoading)
        } finally {
            controller.close()
        }
    }

    @Test
    fun nullConversationClearsTransitionAndResetsEligibility() {
        val controller = ConversationTransitionController()
        try {
            controller.beginConversationChange("c1")
            controller.finishConversationChange()
            controller.beginConversationChange("c2")
            controller.showSpinner()
            assertTrue(controller.loading && controller.showLoading)

            controller.beginConversationChange(null)
            assertFalse(controller.switching || controller.loading || controller.showLoading)
            assertNull(controller.previousConversationId)

            controller.beginConversationChange("c3")
            assertTrue(controller.switching)
            assertFalse(controller.loading)
            assertEquals("c3", controller.previousConversationId)
        } finally {
            controller.close()
        }
    }

    @Test
    fun blankConversationIdIsTreatedAsNullAndIdsAreKeptVerbatim() {
        val controller = ConversationTransitionController()
        try {
            controller.beginConversationChange(" c1 ")
            assertEquals(" c1 ", controller.previousConversationId)
            controller.beginConversationChange("   ")
            assertNull(controller.previousConversationId)
            assertFalse(controller.switching)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndClosedControllerBehaviour() {
        val controller = ConversationTransitionController()
        try {
            controller.beginConversationChange("c1")
            controller.finishConversationChange()
            controller.beginConversationChange("c2")
            controller.showSpinner()
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginConversationChange("late"))
            assertNull(controller.showSpinner())
            assertNull(controller.finishConversationChange())
            assertNull(controller.reset())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        val controller = ConversationTransitionController()
        try {
            controller.beginConversationChange("c1")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"beginConversationChange","conversationId":7}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Uneventful valid no-op with unknown fields still preserves state.
            assertEquals(before, controller.dispatch("""{"type":"hideSpinner","future":1}"""))
            controller.beginConversationChange("c2")
            // Unknown fields on valid events are ignored.
            val cleared = controller.dispatch("""{"type":"finishConversationChange","future":1}""")
            assertFalse(cleared?.switching ?: true)
            assertEquals("c2", cleared?.previousConversationId)
        } finally {
            controller.close()
        }

        val restored = ConversationTransitionController(
            """{"switching":true,"loading":true,"showLoading":false,"previousConversationId":"c1","future":1}""",
        )
        try {
            assertTrue(restored.switching && restored.loading)
            assertFalse(restored.showLoading)
            assertEquals("c1", restored.previousConversationId)
            restored.showSpinner()
            assertTrue(restored.showLoading)
        } finally {
            restored.close()
        }
        val impossible = ConversationTransitionController(
            """{"switching":false,"loading":true,"showLoading":true,"previousConversationId":"  "}""",
        )
        try {
            assertEquals(DEFAULT_JSON, impossible.saveJson())
        } finally {
            impossible.close()
        }
        val corrupt = ConversationTransitionController("{not json")
        try {
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = ConversationTransitionController()
        saved.beginConversationChange("c7")
        saved.finishConversationChange()
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(ConversationTransitionController.saver.restore(encoded))
        try {
            assertEquals("c7", roundTrip.previousConversationId)
            assertFalse(roundTrip.switching)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ConversationTransitionController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ConversationTransitionController()
        val b = ConversationTransitionController()
        try {
            a.beginConversationChange("a")
            b.beginConversationChange("b")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b", b.previousConversationId)
            assertTrue(b.switching)
            assertNull(a.beginConversationChange("late"))
        } finally {
            a.close()
            b.close()
        }
    }
}
