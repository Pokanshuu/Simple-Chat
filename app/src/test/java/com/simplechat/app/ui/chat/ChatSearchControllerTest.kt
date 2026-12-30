package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for chat in-conversation search
 * navigation (formerly Rust `chat_ui::chat_search`, the 13th independent
 * stateful UI registry).
 *
 * Ports all 10 former Rust tests (`chat_search.rs`) one-for-one plus all 7
 * former JNI-backed controller tests, now running on the plain JVM (pure
 * Kotlin state, no assumptions).
 */
class ChatSearchControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"target":null,"counter":0}"""
        const val TARGET_JSON =
            """{"target":{"messageId":"m1","query":"needle","request":1,"ready":false,"reasoningMatch":false},"counter":1}"""
        const val READY_JSON =
            """{"target":{"messageId":"m1","query":"needle","request":1,"ready":true,"reasoningMatch":false},"counter":1}"""
    }

    private fun json(state: ChatSearchStateDto): String =
        ChatSearchJson.encodeToString(ChatSearchStateDto.serializer(), state)

    private fun state(saved: String): ChatSearchStateDto = ChatSearchMachine.restoreStrict(saved)

    private fun event(eventJson: String): ChatSearchEvent =
        checkNotNull(ChatSearchMachine.parseEvent(eventJson)) { "valid event json: $eventJson" }

    private fun applyEvent(
        current: ChatSearchStateDto,
        action: ChatSearchEvent,
    ): ChatSearchStateDto {
        val next = ChatSearchMachine.apply(current, action)
        assertTrue("invariant broken by $action: $next", ChatSearchMachine.invariantsHold(next))
        return next
    }

    private fun applyJson(current: ChatSearchStateDto, eventJson: String): ChatSearchStateDto? =
        ChatSearchMachine.parseEvent(eventJson)?.let { applyEvent(current, it) }

    private fun request(
        current: ChatSearchStateDto,
        messageId: String?,
        query: String,
        reasoning: Boolean,
    ): ChatSearchStateDto {
        val eventJson = buildJsonObject {
            put("type", "request")
            put("messageId", messageId?.let(::JsonPrimitive) ?: JsonNull)
            put("query", query)
            put("reasoningMatch", reasoning)
        }.toString()
        return applyEvent(current, event(eventJson))
    }

    // ── Rust port: chat_search.rs (10 tests) ─────────────────────────────────

    @Test
    fun defaultWireShapeAndRestore() {
        val current = ChatSearchStateDto()
        assertEquals(DEFAULT_JSON, json(current))
        assertTrue(ChatSearchMachine.invariantsHold(current))
        assertEquals(current, state(DEFAULT_JSON))
        assertEquals(current, state("  "))
        assertEquals(current, state("{}"))
        assertThrows(ChatUiWireException::class.java) { state("[]") }
        assertThrows(ChatUiWireException::class.java) { state("null") }
        assertThrows(ChatUiWireException::class.java) { state("""{"counter":-1}""") }
        assertThrows(ChatUiWireException::class.java) { state("""{"target":"x"}""") }
    }

    @Test
    fun requestInstallsTargetWithMonotonicFreshTokenAndReadyFalse() {
        val initial = ChatSearchStateDto()
        val first = request(initial, "m1", "needle", false)
        assertEquals(SearchTargetDto("m1", "needle", 1, false, false), first.target)
        assertEquals(1L, first.counter)
        assertEquals(
            """{"target":{"messageId":"m1","query":"needle","request":1,"ready":false,"reasoningMatch":false},"counter":1}""",
            json(first),
        )

        // New request replaces target, increments token and resets ready.
        val ready = applyEvent(first, event("""{"type":"markReady","request":1}"""))
        assertEquals(SearchTargetDto("m1", "needle", 1, true, false), ready.target)
        val second = request(ready, "m2", "other", true)
        assertEquals(SearchTargetDto("m2", "other", 2, false, true), second.target)
        assertEquals(2L, second.counter)
    }

    @Test
    fun requestWithoutMessageIdClearsTargetButKeepsCounter() {
        val started = request(ChatSearchStateDto(), "m1", "q", false)
        val clearedStates = listOf(
            applyEvent(started, event("""{"type":"request","query":"q"}""")),
            applyEvent(started, event("""{"type":"request","messageId":null,"query":"q"}""")),
            applyEvent(started, event("""{"type":"request","messageId":"   ","query":"q"}""")),
        )
        for (cleared in clearedStates) {
            assertNull(cleared.target)
            assertEquals(1L, cleared.counter)
            assertTrue(ChatSearchMachine.invariantsHold(cleared))
        }
        // The next real request still gets a fresh token (2, never reuse 1).
        val cleared = applyEvent(started, event("""{"type":"request"}"""))
        val next = request(cleared, "m9", "q", false)
        assertEquals(2L, next.target?.request)
    }

    @Test
    fun requestDefaultsOptionalFieldsAndKeepsIdsVerbatim() {
        val current = applyEvent(
            ChatSearchStateDto(),
            event("""{"type":"request","messageId":"  m 1  "}"""),
        )
        assertEquals(SearchTargetDto("  m 1  ", "", 1, false, false), current.target)
    }

    @Test
    fun markReadyAppliesOnlyToTheMatchingRequestToken() {
        val started = request(ChatSearchStateDto(), "m1", "q", false)
        // Stale token (0 or 2) is a no-op and does not mark ready.
        for (stale in listOf(0L, 2L, 99L)) {
            val unchanged = applyEvent(started, event("""{"type":"markReady","request":$stale}"""))
            assertEquals(started, unchanged)
            assertEquals(SearchTargetDto("m1", "q", 1, false, false), unchanged.target)
        }
        val ready = applyEvent(started, event("""{"type":"markReady","request":1}"""))
        assertEquals(SearchTargetDto("m1", "q", 1, true, false), ready.target)
        // Repeating the same token is idempotent.
        assertEquals(ready, applyEvent(ready, event("""{"type":"markReady","request":1}""")))
        // markReady without any target is a no-op.
        assertEquals(
            ChatSearchStateDto(),
            applyEvent(ChatSearchStateDto(), event("""{"type":"markReady","request":1}""")),
        )
    }

    @Test
    fun dismissClearsTargetKeepsCounterAndNextRequestContinuesSequence() {
        val started = request(ChatSearchStateDto(), "m1", "q", false)
        val ready = applyEvent(started, event("""{"type":"markReady","request":1}"""))
        val dismissed = applyEvent(ready, event("""{"type":"dismiss"}"""))
        assertNull(dismissed.target)
        assertEquals(1L, dismissed.counter)
        assertEquals(dismissed, applyEvent(dismissed, event("""{"type":"dismiss"}""")))
        val next = request(dismissed, "m2", "q2", false)
        assertEquals(SearchTargetDto("m2", "q2", 2, false, false), next.target)
        assertEquals(2L, next.counter)
    }

    @Test
    fun closeResetsTargetAndCounterAndIsIdempotent() {
        val started = request(ChatSearchStateDto(), "m1", "q", false)
        val closed = applyEvent(started, ChatSearchEvent.Close)
        assertEquals(ChatSearchStateDto(), closed)
        assertEquals(DEFAULT_JSON, json(closed))
        assertEquals(closed, applyEvent(closed, ChatSearchEvent.Close))
        val next = request(closed, "m1", "q", false)
        assertEquals(1L, next.target?.request)
    }

    @Test
    fun restoreNormalizesBlankTargetAndClampsCounterToTargetRequest() {
        val restored = state(
            """{"target":{"messageId":"  ","query":"q","request":7,"ready":true,"reasoningMatch":true},"counter":9}""",
        )
        assertNull(restored.target)
        assertEquals(9L, restored.counter)

        val clamped = state(
            """{"target":{"messageId":"m1","query":" q ","request":7,"ready":true,"reasoningMatch":true},"counter":2}""",
        )
        assertEquals(7L, clamped.counter)
        assertEquals(SearchTargetDto("m1", " q ", 7, true, true), clamped.target)
        assertTrue(ChatSearchMachine.invariantsHold(clamped))
        val next = request(clamped, "m2", "q", false)
        assertEquals(8L, next.target?.request)

        // Missing fields default; a target without a message id is dropped.
        val partial = state("""{"target":{"query":"q"}}""")
        assertNull(partial.target)
        assertEquals(0L, partial.counter)
        // Unknown fields are ignored.
        val future = state("""{"future":1,"target":null,"counter":4}""")
        assertEquals(4L, future.counter)
    }

    @Test
    fun malformedEventsAreRejectedAndLeaveStateUntouched() {
        val current = request(ChatSearchStateDto(), "m1", "q", true)
        for (bad in listOf(
            "",
            "not json",
            "{}",
            """{"type":"unknown"}""",
            """{"type":"markReady"}""",
            """{"type":"markReady","request":"1"}""",
            """{"type":"markReady","request":-1}""",
            """{"type":"request","messageId":7}""",
            """{"type":"dismiss","extra":1""",
        )) {
            assertNull("should reject $bad", applyJson(current, bad))
        }
        val next = checkNotNull(applyJson(current, """{"type":"dismiss"}"""))
        assertNull(next.target)
        assertEquals(1L, next.counter)
    }

    @Test
    fun counterSaturatesInsteadOfWrappingToZero() {
        val saturated = ChatSearchStateDto(target = null, counter = Long.MAX_VALUE)
        val next = request(saturated, "m1", "q", false)
        assertEquals(Long.MAX_VALUE, next.counter)
        assertEquals(Long.MAX_VALUE, next.target?.request)
        assertTrue(ChatSearchMachine.invariantsHold(next))

        // The former u64 range clamps to Long.MAX_VALUE at restore; values past
        // u64::MAX are rejected (lenient restore starts from defaults).
        assertEquals(Long.MAX_VALUE, state("""{"counter":18446744073709551615}""").counter)
        assertThrows(ChatUiWireException::class.java) {
            state("""{"counter":18446744073709551616}""")
        }
        assertEquals(ChatSearchStateDto(), ChatSearchMachine.restore("""{"counter":18446744073709551616}"""))
        // Target request tokens clamp the same way on restore.
        val clamped = state("""{"target":{"messageId":"m","request":18446744073709551615},"counter":0}""")
        assertEquals(Long.MAX_VALUE, clamped.counter)
        assertEquals(Long.MAX_VALUE, clamped.target?.request)
    }

    // ── Strict JSON decoding (beyond the Rust suite) ─────────────────────────

    @Test
    fun strictJsonRejectsQuotedNumbersAndBooleansAndMissingTypes() {
        for (bad in listOf(
            """{"type":"markReady","request":1.0}""",
            """{"type":"markReady","request":true}""",
            """{"type":"request","messageId":"m","query":null}""",
            """{"type":"request","messageId":"m","query":5}""",
            """{"type":"request","messageId":"m","reasoningMatch":"true"}""",
            """{"type":"request","messageId":"m","reasoningMatch":1}""",
            """{"type":"request","messageId":"m","reasoningMatch":null}""",
            """{"type":"request","messageId":true,"query":"q"}""",
            """{"type":"request","messageId":false,"query":"q"}""",
            """{"type":"dismiss","extra":1""",
            """{"type":"dismiss","extra":}""",
        )) {
            assertNull("bad event accepted: $bad", ChatSearchMachine.parseEvent(bad))
        }
        // A quoted number is not a u64 token.
        assertNull(ChatSearchMachine.parseEvent("""{"type":"markReady","request":"1"}"""))
        for (bad in listOf(
            """{"counter":"1"}""",
            """{"counter":1.5}""",
            """{"counter":true}""",
            """{"counter":-1}""",
            """{"target":[]}""",
            """{"target":{"messageId":1}}""",
            """{"target":{"query":null}}""",
            """{"target":{"request":"7"}}""",
            """{"target":{"ready":"true"}}""",
            """{"target":{"reasoningMatch":1}}""",
            """{"target":[]}""",
        )) {
            assertThrows("bad snapshot accepted: $bad", ChatUiWireException::class.java) {
                ChatSearchMachine.restoreStrict(bad)
            }
        }
        // A target with `messageId:null` is a type error (not an absent target).
        assertThrows(ChatUiWireException::class.java) {
            ChatSearchMachine.restoreStrict("""{"target":{"messageId":null}}""")
        }
        // `{"target":null}` is valid; the quoted/boolean variants above are not.
        assertEquals(ChatSearchStateDto(), state("""{"target":null}"""))
    }

    // ── Former controller tests (7, now pure JVM) ────────────────────────────

    @Test
    fun defaultAndTargetDtoMatchWireShape() {
        val empty = ChatSearchStateDto()
        assertEquals(DEFAULT_JSON, json(empty))
        assertEquals(empty, ChatSearchJson.decodeFromString(ChatSearchStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatSearchJson.decodeFromString(ChatSearchStateDto.serializer(), "{}"))

        val target = ChatSearchStateDto(
            target = SearchTargetDto("m1", "needle", 1, false, false),
            counter = 1,
        )
        assertEquals(TARGET_JSON, json(target))
        assertEquals(target, ChatSearchJson.decodeFromString(ChatSearchStateDto.serializer(), TARGET_JSON))

        val ready = ChatSearchJson.decodeFromString(ChatSearchStateDto.serializer(), READY_JSON)
        assertEquals(true, ready.target?.ready)
        // Forward-compatible: unknown fields ignored, missing nested fields default.
        val future = ChatSearchJson.decodeFromString(
            ChatSearchStateDto.serializer(),
            """{"future":1,"target":{"messageId":"m1","request":3},"counter":3}""",
        )
        assertEquals(SearchTargetDto(messageId = "m1", request = 3), future.target)
    }

    @Test
    fun requestAllocatesMonotonicTokensAndMarkReadyOnlyMatchesCurrentToken() {
        val controller = ChatSearchController()
        try {
            assertNull(controller.target)
            assertEquals(0L, controller.counter)

            controller.request("m1", "needle", reasoningMatch = true)
            assertEquals(SearchTarget("m1", "needle", 1L, ready = false, reasoningMatch = true), controller.target)
            assertEquals(1L, controller.counter)

            // Stale or future tokens do not flip ready.
            controller.markReady(0)
            assertEquals(false, controller.target?.ready)
            controller.markReady(2)
            assertEquals(false, controller.target?.ready)
            // The current request token flips ready exactly once (idempotent).
            controller.markReady(1)
            assertEquals(true, controller.target?.ready)
            controller.markReady(1)
            assertEquals(true, controller.target?.ready)

            // A new request replaces the target, gets a fresh token and resets ready.
            controller.request("m2", "other", reasoningMatch = false)
            assertEquals(SearchTarget("m2", "other", 2L, ready = false, reasoningMatch = false), controller.target)
            assertEquals(2L, controller.counter)
            controller.markReady(1)
            assertEquals(false, controller.target?.ready)
            controller.markReady(2)
            assertEquals(true, controller.target?.ready)
        } finally {
            controller.close()
        }
    }

    @Test
    fun requestWithNullOrBlankIdClearsTargetButKeepsCounter() {
        val controller = ChatSearchController()
        try {
            controller.request("m1", "q", reasoningMatch = false)
            assertEquals(1L, controller.counter)

            controller.request(null, "q")
            assertNull(controller.target)
            assertEquals(1L, controller.counter)

            controller.request("m2", "q")
            assertEquals(2L, controller.target?.request)
            controller.request("   ", "q")
            assertNull(controller.target)
            assertEquals(2L, controller.counter)

            controller.request("m3", "q")
            assertEquals(3L, controller.target?.request)
            assertEquals(3L, controller.counter)
        } finally {
            controller.close()
        }
    }

    @Test
    fun dismissKeepsCounterAndNextRequestContinuesSequence() {
        val controller = ChatSearchController()
        try {
            controller.request("m1", "q")
            controller.markReady(1)
            controller.dismiss()
            assertNull(controller.target)
            assertEquals(1L, controller.counter)
            controller.dismiss()
            assertNull(controller.target)
            assertEquals(1L, controller.counter)

            controller.request("m2", "q2", reasoningMatch = true)
            assertEquals(SearchTarget("m2", "q2", 2L, ready = false, reasoningMatch = true), controller.target)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        val controller = ChatSearchController()
        try {
            controller.request("m1", "q", reasoningMatch = true)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"markReady"}"""))
            assertNull(controller.dispatch("""{"type":"markReady","request":"1"}"""))
            assertNull(controller.dispatch("""{"type":"request","messageId":7}"""))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertEquals(before, controller.state)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetCloseRestoreAndSaverRoundTrip() {
        val saved = ChatSearchController(READY_JSON)
        val encoded = saved.saveJson()
        assertEquals(READY_JSON, encoded)
        val restored = checkNotNull(ChatSearchController.saver.restore(encoded))
        try {
            assertEquals(SearchTarget("m1", "needle", 1L, ready = true, reasoningMatch = false), restored.target)
            restored.reset()
            assertNull(restored.target)
            assertEquals(0L, restored.counter)
            assertEquals(DEFAULT_JSON, restored.saveJson())
        } finally {
            restored.close()
        }

        val corrupt = ChatSearchController("{not json")
        try {
            assertNull(corrupt.target)
            assertEquals(0L, corrupt.counter)
        } finally {
            corrupt.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatSearchController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        val a = ChatSearchController()
        val b = ChatSearchController()
        try {
            a.request("m1", "a")
            b.request("m2", "b")
            assertEquals(1L, a.target?.request)
            assertEquals(1L, b.target?.request)
            assertEquals("m1", a.target?.messageId)
            assertEquals("m2", b.target?.messageId)
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertNull(a.target)
            assertNull(a.request("m3", "late"))
            assertEquals("m2", b.target?.messageId)
            b.request("m4", "b2")
            assertEquals(2L, b.target?.request)
        } finally {
            a.close()
            b.close()
        }
    }

    // ── Extra controller coverage ────────────────────────────────────────────

    @Test
    fun rawDispatchMatchesSemanticHelpersForEveryEvent() {
        ChatSearchController().use { controller ->
            assertEquals(
                ChatSearchStateDto(SearchTargetDto("m1", "needle", 1, false, false), 1),
                controller.dispatch("""{"type":"request","messageId":"m1","query":"needle"}"""),
            )
            assertEquals(
                ChatSearchStateDto(SearchTargetDto("m1", "needle", 1, true, false), 1),
                controller.dispatch("""{"type":"markReady","request":1}"""),
            )
            assertEquals(
                ChatSearchStateDto(null, 1),
                controller.dispatch("""{"type":"dismiss"}"""),
            )
            // Raw `request` with an omitted messageId clears the target; unknown
            // extra fields on valid events are ignored. The counter never rolls
            // back: the next real request gets token 3.
            controller.request("m2", "q")
            assertEquals(2L, controller.counter)
            assertEquals(
                ChatSearchStateDto(null, 2),
                controller.dispatch("""{"type":"request","messageId":null,"future":true}"""),
            )
            assertEquals(
                ChatSearchStateDto(SearchTargetDto("m2", "q", 3, false, false), 3),
                controller.dispatch("""{"type":"request","messageId":"m2","query":"q","future":1}"""),
            )
            assertEquals(DEFAULT_JSON, controller.reset()?.let { json(it) })
            assertFalse(controller.closed)
            // The controller stays usable after the raw `close` event.
            assertNotNull(controller.request("m3", "q3"))
            assertEquals(1L, controller.target?.request)
        }
    }
}
