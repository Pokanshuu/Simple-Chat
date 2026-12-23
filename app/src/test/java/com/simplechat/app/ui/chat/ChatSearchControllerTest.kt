package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust chat search
 * navigation state (`chat_ui::chat_search`, the 13th independent stateful UI
 * registry).
 */
class ChatSearchControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"target":null,"counter":0}"""
        const val TARGET_JSON =
            """{"target":{"messageId":"m1","query":"needle","request":1,"ready":false,"reasoningMatch":false},"counter":1}"""
        const val READY_JSON =
            """{"target":{"messageId":"m1","query":"needle","request":1,"ready":true,"reasoningMatch":false},"counter":1}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native chat search tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndTargetDtoMatchRustWireShape() {
        val empty = ChatSearchStateDto()
        assertEquals(DEFAULT_JSON, ChatSearchJson.encodeToString(ChatSearchStateDto.serializer(), empty))
        assertEquals(empty, ChatSearchJson.decodeFromString(ChatSearchStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatSearchJson.decodeFromString(ChatSearchStateDto.serializer(), "{}"))

        val target = ChatSearchStateDto(
            target = SearchTargetDto("m1", "needle", 1, false, false),
            counter = 1,
        )
        assertEquals(TARGET_JSON, ChatSearchJson.encodeToString(ChatSearchStateDto.serializer(), target))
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
}
