package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and controller behaviour for the composer edit-session
 * state machine (formerly Rust `chat_ui::composer_edit::ComposerEditState`,
 * the 11th independent stateful UI registry).
 *
 * Ports all 12 former Rust tests one-for-one and keeps the original controller
 * tests (DTO wire shape, lifecycle, restore, Saver, independent registries).
 */
class ComposerEditControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"active":null,"drafts":{}}"""
        const val ACTIVE_JSON =
            """{"active":{"messageId":"m1","previousDraft":"old draft","text":"edited body"},"drafts":{}}"""
        const val POPULATED_JSON =
            """{"active":null,"drafts":{"conv-a":{"messageId":"m1","previousDraft":"old","text":"saved edit"},""" +
                """"":{"messageId":"m2","previousDraft":"","text":"new chat edit"}}}"""
    }

    private fun json(state: ComposerEditStateDto): String =
        ComposerEditJson.encodeToString(ComposerEditStateDto.serializer(), state)

    private fun event(json: String): ComposerEditEvent =
        checkNotNull(parseComposerEditEvent(json)) { "valid event json: $json" }

    private fun apply(state: ComposerEditStateDto, eventJson: String): ComposerEditStateDto {
        val next = state.apply(event(eventJson))
        assertTrue("invariant broken by $eventJson: $next", next.invariantsHold())
        return next
    }

    private fun applyEvent(state: ComposerEditStateDto, event: ComposerEditEvent): ComposerEditStateDto {
        val next = state.apply(event)
        assertTrue("invariant broken by $event: $next", next.invariantsHold())
        return next
    }

    private fun session(id: String, previous: String, text: String) =
        EditSessionDto(messageId = id, previousDraft = previous, text = text)

    private fun state(active: EditSessionDto? = null, drafts: Map<String, EditSessionDto> = emptyMap()) =
        ComposerEditStateDto(active = active, drafts = drafts)

    private fun draftsOf(vararg pairs: Pair<String, EditSessionDto>): Map<String, EditSessionDto> =
        linkedMapOf(*pairs)

    // ── Rust port: composer_edit.rs (12 tests) ───────────────────────────────

    @Test
    fun defaultWireShapeAndRestore() {
        val state = ComposerEditStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(state.invariantsHold())
        assertEquals(state, decodeComposerEditState(DEFAULT_JSON))
        assertEquals(state, decodeComposerEditState("  "))
        assertEquals(state, decodeComposerEditState("{}"))
        // Wrong JSON shape is rejected instead of silently pretending default.
        assertNull(decodeComposerEditState("[]"))
        assertNull(decodeComposerEditState("null"))
        assertNull(decodeComposerEditState("""{"active":"x"}"""))
    }

    @Test
    fun beginRemembersCurrentInputOnlyWhenNoEditIsActive() {
        val idle = ComposerEditStateDto()
        val started = apply(
            idle,
            """{"type":"begin","messageId":"m1","text":"edited","currentInput":"my draft"}""",
        )
        assertEquals(session("m1", "my draft", "edited"), started.active)
        assertTrue(started.drafts.isEmpty())
        assertEquals(
            """{"active":{"messageId":"m1","previousDraft":"my draft","text":"edited"},"drafts":{}}""",
            json(started),
        )

        // Retargeting without cancelling keeps the original pre-edit draft
        // (old code only assigned inputBeforeEdit when editingMessage == null).
        val retargeted = apply(
            started,
            """{"type":"begin","messageId":"m2","text":"other","currentInput":"ignored"}""",
        )
        assertEquals(session("m2", "my draft", "other"), retargeted.active)
    }

    @Test
    fun beginWithBlankMessageIdIsIgnored() {
        val started = apply(
            ComposerEditStateDto(),
            """{"type":"begin","messageId":"m1","text":"edited","currentInput":"draft"}""",
        )
        for (blank in listOf("", "   ", "\\t")) {
            val next = apply(
                started,
                """{"type":"begin","messageId":"$blank","text":"x","currentInput":"y"}""",
            )
            assertEquals(started, next)
        }
    }

    @Test
    fun beginDefaultsMissingTextFieldsAndKeepsIdsVerbatim() {
        val started = apply(ComposerEditStateDto(), """{"type":"begin","messageId":"  m 1  "}""")
        assertEquals(session("  m 1  ", "", ""), started.active)
    }

    @Test
    fun cancelClearsOnlyTheActiveEdit() {
        val parked = state(
            active = session("m1", "before", "edit text"),
            drafts = draftsOf("conv-b" to session("m2", "old", "saved")),
        )
        val cancelled = apply(parked, """{"type":"cancel"}""")
        assertNull(cancelled.active)
        assertEquals(parked.drafts, cancelled.drafts)
        assertEquals(cancelled, applyEvent(cancelled, ComposerEditEvent.Cancel))
    }

    @Test
    fun parkSavesActiveTextAndClearsActive() {
        val editing = state(active = session("m1", "before", "stale"))
        val parked = apply(editing, """{"type":"park","key":"conv-a","text":"typed while editing"}""")
        assertNull(parked.active)
        assertEquals(session("m1", "before", "typed while editing"), parked.drafts["conv-a"])

        // Parking again while no edit is active removes any stale draft.
        val cleared = apply(parked, """{"type":"park","key":"conv-a","text":"ignored"}""")
        assertNull(cleared.active)
        assertTrue(cleared.drafts.isEmpty())
    }

    @Test
    fun parkEmptyKeySupportsUnsavedNewConversation() {
        val editing = state(active = session("m1", "before", "text"))
        val parked = apply(editing, """{"type":"park","key":"","text":"new text"}""")
        assertEquals(session("m1", "before", "new text"), parked.drafts[""])
        assertEquals(
            """{"active":null,"drafts":{"":{"messageId":"m1","previousDraft":"before","text":"new text"}}}""",
            json(parked),
        )
    }

    @Test
    fun resumeMovesSavedDraftBackToActiveAndIsRemovedFromDrafts() {
        val parked = state(
            drafts = draftsOf(
                "conv-a" to session("m1", "before-a", "edit-a"),
                "conv-b" to session("m2", "before-b", "edit-b"),
            ),
        )
        val resumed = apply(parked, """{"type":"resume","key":"conv-a"}""")
        assertEquals(session("m1", "before-a", "edit-a"), resumed.active)
        assertEquals(1, resumed.drafts.size)
        assertEquals(session("m2", "before-b", "edit-b"), resumed.drafts["conv-b"])

        // Resuming a key without a saved draft clears the active edit.
        val none = apply(resumed, """{"type":"resume","key":"conv-c"}""")
        assertNull(none.active)
        assertEquals(resumed.drafts, none.drafts)
    }

    @Test
    fun switchRoundTripKeepsEachConversationsEditingTextAndPreviousDraft() {
        // Edit A, switch to B (no edit), switch back to A, then cancel A.
        val state = ComposerEditStateDto()
            .let { apply(it, """{"type":"begin","messageId":"mA","text":"A edited","currentInput":"A draft"}""") }
            .let { apply(it, """{"type":"park","key":"conv-a","text":"A edited more"}""") }
            .let { apply(it, """{"type":"resume","key":"conv-b"}""") }
        assertNull(state.active)
        val stateB = apply(state, """{"type":"park","key":"conv-b","text":"B draft"}""")
        assertEquals(session("mA", "A draft", "A edited more"), stateB.drafts["conv-a"])
        assertFalse(stateB.drafts.containsKey("conv-b"))
        val resumed = apply(stateB, """{"type":"resume","key":"conv-a"}""")
        val active = checkNotNull(resumed.active)
        assertEquals("A edited more", active.text)
        assertEquals("A draft", active.previousDraft)
        val cancelled = applyEvent(resumed, ComposerEditEvent.Cancel)
        assertNull(cancelled.active)
    }

    @Test
    fun closeResetsEverythingAndIsIdempotent() {
        val state = state(
            active = session("m1", "before", "text"),
            drafts = draftsOf("conv" to session("m2", "p", "t")),
        )
        val closed = apply(state, """{"type":"close"}""")
        assertEquals(ComposerEditStateDto(), closed)
        assertEquals(closed, applyEvent(closed, ComposerEditEvent.Close))
    }

    @Test
    fun restoreNormalizesBlankMessageIdsButKeepsTextAndKeysVerbatim() {
        val restored = checkNotNull(
            decodeComposerEditState(
                """
                {
                    "active":{"messageId":"  ","previousDraft":"p","text":"t"},
                    "drafts":{
                        "conv-a":{"messageId":"m1","previousDraft":"  keep  ","text":"  typed  "},
                        "conv-b":{"messageId":"   ","previousDraft":"x","text":"y"}
                    },
                    "futureField":123
                }
                """.trimIndent(),
            ),
        )
        assertNull(restored.active)
        assertEquals(1, restored.drafts.size)
        assertEquals(session("m1", "  keep  ", "  typed  "), restored.drafts["conv-a"])
        assertTrue(restored.invariantsHold())
        // Missing fields inside a draft default to empty and drop the blank session.
        val partial = checkNotNull(decodeComposerEditState("""{"drafts":{"conv":{"messageId":"m1"}}}"""))
        assertEquals(session("m1", "", ""), partial.drafts["conv"])
    }

    @Test
    fun malformedEventsAreRejectedAndLeaveStateUntouched() {
        val state = state(
            active = session("m1", "before", "text"),
            drafts = draftsOf("conv" to session("m2", "p", "t")),
        )
        for (bad in listOf(
            "",
            "not json",
            "{}",
            """{"type":"unknown"}""",
            """{"type":"begin","text":"missing id"}""",
            """{"type":"park","key":123}""",
            """{"type":"resume","key":null}""",
            """{"type":"begin","messageId":"m1","text":7}""",
        )) {
            assertNull("should reject $bad", parseComposerEditEvent(bad))
        }
        // A valid event parses from the same snapshot.
        val next = applyEvent(state, event("""{"type":"cancel"}"""))
        assertNull(next.active)
        assertEquals(state.drafts, next.drafts)
    }

    // ── Additional strictness / wire-order tests ─────────────────────────────

    @Test
    fun draftMapSerializesInSortedKeyOrderLikeTheFormerBTreeMap() {
        val restored = checkNotNull(
            decodeComposerEditState(
                """{"active":null,"drafts":{"conv-a":{"messageId":"m1","text":"a"},"":{"messageId":"m2","text":"b"}}}""",
            ),
        )
        assertEquals("", restored.drafts.keys.first())
        assertEquals(
            """{"active":null,"drafts":{"":{"messageId":"m2","previousDraft":"","text":"b"},"conv-a":{"messageId":"m1","previousDraft":"","text":"a"}}}""",
            json(restored),
        )
    }

    @Test
    fun restoreRejectsNullWrongTypesAndNonObjectDraftsOrActive() {
        for (bad in listOf(
            "[]",
            "true",
            "7",
            "\"x\"",
            """{"active":7}""",
            """{"active":[]}""",
            """{"active":{"messageId":7}}""",
            """{"active":{"previousDraft":null}}""",
            """{"active":{"text":true}}""",
            """{"drafts":null}""",
            """{"drafts":[]}""",
            """{"drafts":{"conv":null}}""",
            """{"drafts":{"conv":7}}""",
            """{"drafts":{"conv":{"messageId":7}}}""",
            """{"drafts":{"conv":{"text":null}}}""",
        )) {
            assertNull("should reject $bad", decodeComposerEditState(bad))
        }
    }

    // ── Old controller tests (DTO wire, lifecycle, restore, Saver) ───────────

    @Test
    fun defaultDtoMatchesRustDefaultsByteForByte() {
        val dto = ComposerEditStateDto()
        assertNull(dto.active)
        assertTrue(dto.drafts.isEmpty())
        assertEquals(DEFAULT_JSON, ComposerEditJson.encodeToString(ComposerEditStateDto.serializer(), dto))
        assertEquals(dto, ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), DEFAULT_JSON))
        assertEquals(dto, ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), "{}"))
    }

    @Test
    fun populatedDtoMatchesRustFieldOrderAndCamelCase() {
        val active = EditSessionDto(messageId = "m1", previousDraft = "old draft", text = "edited body")
        val dto = ComposerEditStateDto(active = active)
        assertEquals(ACTIVE_JSON, ComposerEditJson.encodeToString(ComposerEditStateDto.serializer(), dto))
        assertEquals(dto, ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), ACTIVE_JSON))

        val parked = ComposerEditStateDto(
            drafts = linkedMapOf(
                "conv-a" to EditSessionDto("m1", "old", "saved edit"),
                "" to EditSessionDto("m2", "", "new chat edit"),
            ),
        )
        assertEquals(POPULATED_JSON, ComposerEditJson.encodeToString(ComposerEditStateDto.serializer(), parked))
        assertEquals(parked, ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), POPULATED_JSON))
        // Forward-compatible: unknown fields are ignored, missing nested fields default.
        val future = """{"future":1,"active":{"messageId":"m1","extra":true},"drafts":{}}"""
        val decoded = ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), future)
        assertEquals(EditSessionDto(messageId = "m1"), decoded.active)
    }

    @Test
    fun beginRetargetParkResumeCancelLifecycle() {
        val controller = ComposerEditController()
        try {
            assertEquals(ComposerEditStateDto(), controller.state)

            // begin records currentInput as previousDraft; retarget keeps it.
            controller.begin("m1", "edited body", "old draft")
            assertEquals(EditSessionDto("m1", "old draft", "edited body"), controller.active)
            controller.begin("m2", "other", "ignored")
            assertEquals(EditSessionDto("m2", "old draft", "other"), controller.active)
            assertEquals(
                ComposerEditStateDto(active = EditSessionDto("m2", "old draft", "other")),
                controller.state,
            )

            // park stores the typed text under the previous conversation key.
            controller.park("conv-a", "typed more")
            assertNull(controller.active)
            assertEquals(EditSessionDto("m2", "old draft", "typed more"), controller.drafts["conv-a"])

            // resume brings it back (and removes it from drafts); text restores the composer.
            controller.resume("conv-a")
            assertEquals(EditSessionDto("m2", "old draft", "typed more"), controller.active)
            assertFalse(controller.drafts.containsKey("conv-a"))
            assertEquals("typed more", controller.state.active?.text)

            // cancel clears only the active session.
            controller.park("", "unsaved new conversation edit")
            controller.resume("")
            val previous = controller.state.active?.previousDraft
            assertEquals("old draft", previous)
            controller.cancel()
            assertNull(controller.active)
            assertTrue(controller.drafts.isEmpty())
        } finally {
            controller.close()
        }
        assertTrue(controller.closed)
        assertEquals(ComposerEditStateDto(), controller.state)
        assertNull(controller.begin("m1", "x", "y"))
        assertNull(
            controller.saveJson().let {
                ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), it).active
            },
        )
    }

    @Test
    fun startEditingWithoutPriorDraftRestoresEmptyInput() {
        val controller = ComposerEditController()
        try {
            controller.begin("m1", "message body", "")
            assertEquals("", controller.active?.previousDraft)
            controller.cancel()
            assertNull(controller.active)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        val controller = ComposerEditController()
        try {
            controller.begin("m1", "edited", "draft")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"begin","text":7}"""))
            assertEquals(before, controller.state)
            // Blank message ids are ignored by the state machine, not stored as a broken session.
            assertEquals(before, controller.begin("  ", "x", "y"))
            assertEquals(before, controller.state)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreAndSaverRoundTripAndCorruptRestoreFallsBackToDefaults() {
        val saved = ComposerEditController(ACTIVE_JSON)
        val encoded = saved.saveJson()
        assertEquals(ACTIVE_JSON, encoded)
        // Saver consumes the snapshot and restores a live controller.
        val restored = checkNotNull(ComposerEditController.saver.restore(encoded))
        try {
            assertEquals(EditSessionDto("m1", "old draft", "edited body"), restored.active)
        } finally {
            restored.close()
            saved.close()
        }
        val corrupt = ComposerEditController("{not json")
        try {
            assertEquals(ComposerEditStateDto(), corrupt.state)
        } finally {
            corrupt.close()
        }
        // Saver save after close still produces valid JSON (default snapshot).
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ComposerEditController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentRegistries() {
        val a = ComposerEditController()
        val b = ComposerEditController()
        try {
            a.begin("m1", "a text", "a draft")
            assertNotNull(a.active)
            assertNull(b.active)
            b.begin("m2", "b text", "b draft")
            assertEquals("m1", a.active?.messageId)
            assertEquals("m2", b.active?.messageId)
            a.close()
            assertEquals("m2", b.active?.messageId)
            b.close()
        } finally {
            a.close()
            b.close()
        }
    }
}
