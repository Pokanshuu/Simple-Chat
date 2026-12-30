package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for the per-message thinking
 * override state machine (formerly Rust `chat_ui::thinking_overrides`, the
 * 12th independent stateful UI registry).
 *
 * Ports all 9 former Rust tests (including the 1000-entry app limit and the
 * custom-limit restore/eviction cases) plus the original controller tests.
 */
class ThinkingOverridesControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"overrides":[]}"""
        const val POPULATED_JSON =
            """{"overrides":[{"messageId":"m1","expanded":true},{"messageId":"m2","expanded":false}]}"""
    }

    private fun json(state: ThinkingOverridesStateDto): String =
        ThinkingOverridesJson.encodeToString(ThinkingOverridesStateDto.serializer(), state)

    private fun event(json: String): ThinkingOverridesEvent =
        checkNotNull(parseThinkingOverridesEvent(json)) { "valid event json: $json" }

    private fun apply(
        state: ThinkingOverridesStateDto,
        eventJson: String,
        limit: Int = ThinkingOverridesDefaultLimit,
    ): ThinkingOverridesStateDto {
        val next = state.apply(event(eventJson), limit)
        assertTrue("invariant broken by $eventJson: $next", next.invariantsHold(limit))
        return next
    }

    private fun set(
        state: ThinkingOverridesStateDto,
        id: String,
        expanded: Boolean,
        limit: Int = ThinkingOverridesDefaultLimit,
    ): ThinkingOverridesStateDto =
        apply(state, """{"type":"setExpanded","messageId":"$id","expanded":$expanded}""", limit)

    private fun ids(state: ThinkingOverridesStateDto): List<Pair<String, Boolean>> =
        state.overrides.map { it.messageId to it.expanded }

    // ── Rust port: thinking_overrides.rs (9 tests) ───────────────────────────

    @Test
    fun defaultWireShapeAndRestore() {
        val state = ThinkingOverridesStateDto()
        assertEquals(1000, ThinkingOverridesDefaultLimit)
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(state.invariantsHold())
        assertEquals(state, decodeThinkingOverridesState(DEFAULT_JSON))
        assertEquals(state, decodeThinkingOverridesState("  "))
        assertEquals(state, decodeThinkingOverridesState("{}"))
        // The limit is not part of the wire; restore always uses the fixed limit.
        assertEquals(
            state,
            decodeThinkingOverridesState("""{"overrides":[],"limit":3}"""),
        )
        assertNull(decodeThinkingOverridesState("[]"))
        assertNull(decodeThinkingOverridesState("null"))
        assertNull(decodeThinkingOverridesState("""{"overrides":"x"}"""))
        assertNull(decodeThinkingOverridesState("""{"overrides":null}"""))
        assertNull(decodeThinkingOverridesState("""{"overrides":[null]}"""))
        assertNull(decodeThinkingOverridesState("""{"overrides":["m1"]}"""))
        assertNull(decodeThinkingOverridesState("""{"overrides":[{"expanded":"true"}]}"""))
    }

    @Test
    fun newIdsAppendAndExistingIdsUpdateInPlace() {
        val state = ThinkingOverridesStateDto()
        val m1 = set(state, "m1", true)
        val m2 = set(m1, "m2", false)
        val m3 = set(m2, "m3", true)
        assertEquals(listOf("m1" to true, "m2" to false, "m3" to true), ids(m3))
        // Updating m1 changes its value but keeps its original position (Kotlin LinkedHashMap `+`).
        val updated = set(m3, "m1", false)
        assertEquals(listOf("m1" to false, "m2" to false, "m3" to true), ids(updated))
        assertEquals(false, updated.getOverride("m1"))
        assertEquals(false, updated.getOverride("m2"))
        assertNull(updated.getOverride("missing"))
        assertEquals(
            """{"overrides":[{"messageId":"m1","expanded":true},{"messageId":"m2","expanded":false},{"messageId":"m3","expanded":true}]}""",
            json(m3),
        )
    }

    @Test
    fun blankMessageIdsAreIgnored() {
        val state = set(ThinkingOverridesStateDto(), "m1", true)
        for (blank in listOf("", "   ", "\\t")) {
            assertEquals(state, set(state, blank, false))
            val cleared = apply(state, """{"type":"clear","messageId":"$blank"}""")
            assertEquals(state, cleared)
        }
    }

    @Test
    fun newIdAtCapacityEvictsOldestButUpdatingExistingNeverEvicts() {
        var state = ThinkingOverridesStateDto()
        for (id in listOf("a", "b", "c")) state = set(state, id, true, limit = 3)
        assertEquals(listOf("a" to true, "b" to true, "c" to true), ids(state))
        // Updating an existing entry while full keeps all entries and positions.
        state = set(state, "a", false, limit = 3)
        assertEquals(listOf("a" to false, "b" to true, "c" to true), ids(state))
        // A new id evicts the oldest (a), then appends at the tail.
        state = set(state, "d", true, limit = 3)
        assertEquals(listOf("b" to true, "c" to true, "d" to true), ids(state))
        // Repeated new writes keep sliding the window.
        state = set(state, "e", false, limit = 3)
        assertEquals(listOf("c" to true, "d" to true, "e" to false), ids(state))
        assertTrue(state.invariantsHold(limit = 3))
    }

    @Test
    fun clearRemovesOnlyTheMatchingIdAndIsIdempotent() {
        val state = set(set(set(ThinkingOverridesStateDto(), "m1", true), "m2", false), "m3", true)
        val cleared = apply(state, """{"type":"clear","messageId":"m2"}""")
        assertEquals(listOf("m1" to true, "m3" to true), ids(cleared))
        assertNull(cleared.getOverride("m2"))
        assertEquals(cleared, apply(cleared, """{"type":"clear","messageId":"m2"}"""))
        assertEquals(cleared, apply(cleared, """{"type":"clear","messageId":"missing"}"""))
    }

    @Test
    fun closeResetsAllOverridesAndIsIdempotent() {
        val state = set(set(ThinkingOverridesStateDto(), "m1", true), "m2", false)
        val closed = apply(state, """{"type":"close"}""")
        assertEquals(ThinkingOverridesStateDto(), closed)
        assertEquals(DEFAULT_JSON, json(closed))
        assertEquals(closed, apply(closed, """{"type":"close"}"""))
    }

    @Test
    fun restoreNormalizesDuplicatesBlankIdsAndOverCapacity() {
        val restored = checkNotNull(
            decodeThinkingOverridesState(
                """
                {
                    "overrides":[
                        {"messageId":"  ","expanded":true},
                        {"messageId":"m1","expanded":true},
                        {"messageId":"m2","expanded":true},
                        {"messageId":"m1","expanded":false},
                        {"messageId":"m3","expanded":true}
                    ],
                    "future":1
                }
                """.trimIndent(),
                limit = 2,
            ),
        )
        // Duplicate m1 merged at its first position with the last value; blank dropped;
        // then trimmed to the newest two entries (m2, m3) since m1 was oldest.
        assertEquals(listOf("m2" to true, "m3" to true), ids(restored))
        assertTrue(restored.invariantsHold(limit = 2))
        // Missing fields default to blank/false and are dropped.
        val partial = checkNotNull(decodeThinkingOverridesState("""{"overrides":[{"expanded":true}]}"""))
        assertTrue(partial.overrides.isEmpty())
        // Duplicate-free in-place order kept for m1 before m2.
        val kept = checkNotNull(
            decodeThinkingOverridesState(
                """{"overrides":[{"messageId":"m1","expanded":true},{"messageId":"m2","expanded":true},{"messageId":"m1","expanded":false}]}""",
            ),
        )
        assertEquals(listOf("m1" to false, "m2" to true), ids(kept))
    }

    @Test
    fun malformedEventsAreRejectedAndLeaveStateUntouched() {
        val state = set(ThinkingOverridesStateDto(), "m1", true)
        for (bad in listOf(
            "",
            "not json",
            "{}",
            """{"type":"unknown"}""",
            """{"type":"setExpanded","expanded":true}""",
            """{"type":"setExpanded","messageId":"m1"}""",
            """{"type":"setExpanded","messageId":"m1","expanded":1}""",
            """{"type":"setExpanded","messageId":"m1","expanded":"true"}""",
            """{"type":"setExpanded","messageId":7,"expanded":true}""",
            """{"type":"setExpanded","messageId":null,"expanded":true}""",
            """{"type":"clear","messageId":7}""",
            """{"type":"clear"}""",
            """{"type":"clear","messageId":null}""",
            """[]""",
        )) {
            assertNull("should reject $bad", parseThinkingOverridesEvent(bad))
        }
        val next = apply(state, """{"type":"setExpanded","messageId":"m2","expanded":false,"future":1}""")
        assertEquals(listOf("m1" to true, "m2" to false), ids(next))
    }

    @Test
    fun fixedAppLimitIsThousandAndEvictsOldestNewWrite() {
        var state = ThinkingOverridesStateDto()
        for (index in 0 until ThinkingOverridesDefaultLimit) {
            state = set(state, "m$index", true)
        }
        assertEquals(1000, state.overrides.size)
        // Existing id at full capacity updates in place without eviction.
        state = set(state, "m0", false)
        assertEquals(false, state.getOverride("m0"))
        assertEquals(1000, state.overrides.size)
        // One more new id evicts m0; m1 becomes the oldest kept.
        state = set(state, "m1000", true)
        assertEquals(1000, state.overrides.size)
        assertNull(state.getOverride("m0"))
        assertEquals("m1", state.overrides.first().messageId)
        assertEquals("m1000", state.overrides.last().messageId)
        assertTrue(state.invariantsHold())
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun defaultAndPopulatedDtoMatchWireShape() {
        val empty = ThinkingOverridesStateDto()
        assertEquals(DEFAULT_JSON, ThinkingOverridesJson.encodeToString(ThinkingOverridesStateDto.serializer(), empty))
        assertEquals(empty, ThinkingOverridesJson.decodeFromString(ThinkingOverridesStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ThinkingOverridesJson.decodeFromString(ThinkingOverridesStateDto.serializer(), "{}"))

        val populated = ThinkingOverridesStateDto(
            overrides = listOf(
                ThinkingOverrideDto("m1", true),
                ThinkingOverrideDto("m2", false),
            ),
        )
        assertEquals(POPULATED_JSON, ThinkingOverridesJson.encodeToString(ThinkingOverridesStateDto.serializer(), populated))
        assertEquals(populated, ThinkingOverridesJson.decodeFromString(ThinkingOverridesStateDto.serializer(), POPULATED_JSON))
        // Forward-compatible: unknown fields ignored, missing nested fields default.
        val future = ThinkingOverridesJson.decodeFromString(
            ThinkingOverridesStateDto.serializer(),
            """{"future":1,"overrides":[{"messageId":"m1","expanded":true,"later":2}]}""",
        )
        assertEquals(listOf(ThinkingOverrideDto("m1", true)), future.overrides)
    }

    @Test
    fun setAppendsUpdatesInPlaceAndClearRemovesOnlyOneId() {
        val controller = ThinkingOverridesController()
        try {
            assertEquals(emptyMap<String, Boolean>(), controller.overrides)
            controller.setExpanded("m1", true)
            controller.setExpanded("m2", false)
            controller.setExpanded("m3", true)
            assertEquals(listOf("m1", "m2", "m3"), controller.overrides.keys.toList())
            assertEquals(true, controller.overrides["m1"])

            // Updating an existing id keeps its original insertion position.
            controller.setExpanded("m1", false)
            assertEquals(listOf("m1", "m2", "m3"), controller.overrides.keys.toList())
            assertEquals(false, controller.overrides["m1"])

            controller.clear("m2")
            assertEquals(listOf("m1", "m3"), controller.overrides.keys.toList())
            controller.clear("missing")
            assertEquals(listOf("m1", "m3"), controller.overrides.keys.toList())
            // Blank ids are ignored and never stored.
            controller.setExpanded("  ", true)
            assertEquals(listOf("m1", "m3"), controller.overrides.keys.toList())
        } finally {
            controller.close()
        }
        assertTrue(controller.closed)
        assertEquals(emptyMap<String, Boolean>(), controller.overrides)
        assertNull(controller.setExpanded("m1", true))
    }

    @Test
    fun capacityEvictsOldestOnlyWhenAddingNewIdAndUpdatingExistingNeverEvicts() {
        val controller = ThinkingOverridesController()
        try {
            for (index in 0 until 1000) controller.setExpanded("m$index", true)
            assertEquals(1000, controller.state.overrides.size)
            // Updating existing m0 while full does not evict anything.
            controller.setExpanded("m0", false)
            assertEquals(1000, controller.state.overrides.size)
            assertEquals(false, controller.overrides["m0"])
            // New id evicts m0 (oldest); m1 becomes oldest and m1000 newest.
            controller.setExpanded("m1000", true)
            assertEquals(1000, controller.state.overrides.size)
            assertNull(controller.overrides["m0"])
            assertEquals("m1", controller.state.overrides.first().messageId)
            assertEquals("m1000", controller.state.overrides.last().messageId)
            assertTrue(controller.overrides.containsKey("m1"))
            assertTrue(controller.overrides.containsKey("m1000"))
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        val controller = ThinkingOverridesController()
        try {
            controller.setExpanded("m1", true)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"setExpanded","messageId":"m2"}"""))
            assertNull(controller.dispatch("""{"type":"setExpanded","messageId":"m2","expanded":1}"""))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertEquals(before, controller.state)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetCloseRestoreAndSaverRoundTrip() {
        val saved = ThinkingOverridesController(POPULATED_JSON)
        val encoded = saved.saveJson()
        assertEquals(POPULATED_JSON, encoded)
        val restored = checkNotNull(ThinkingOverridesController.saver.restore(encoded))
        try {
            assertEquals(listOf("m1", "m2"), restored.overrides.keys.toList())
            assertEquals(true, restored.overrides["m1"])
            assertEquals(false, restored.overrides["m2"])
            restored.reset()
            assertEquals(emptyMap<String, Boolean>(), restored.overrides)
            assertEquals(DEFAULT_JSON, restored.saveJson())
        } finally {
            restored.close()
        }

        val corrupt = ThinkingOverridesController("{not json")
        try {
            assertEquals(emptyMap<String, Boolean>(), corrupt.overrides)
        } finally {
            corrupt.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ThinkingOverridesController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosingOneDoesNotAffectAnother() {
        val a = ThinkingOverridesController()
        val b = ThinkingOverridesController()
        try {
            a.setExpanded("m1", true)
            b.setExpanded("m2", false)
            assertEquals(setOf("m1"), a.overrides.keys)
            assertEquals(setOf("m2"), b.overrides.keys)
            assertEquals(false, b.overrides["m2"])
            assertFalse(a.overrides.containsKey("m2"))
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals(false, b.overrides["m2"])
            b.setExpanded("m3", true)
            assertEquals(listOf("m2", "m3"), b.overrides.keys.toList())
        } finally {
            a.close()
            b.close()
        }
    }
}
