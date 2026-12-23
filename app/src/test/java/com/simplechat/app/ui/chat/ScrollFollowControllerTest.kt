package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust chat scroll
 * follow-intent (`chat_ui::scroll_follow`, the 18th independent UI registry).
 */
class ScrollFollowControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"detached":false}"""
        const val DETACHED_JSON = """{"detached":true}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native scroll follow tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndStateDtoMatchRustWireShape() {
        val following = ScrollFollowStateDto()
        assertEquals(DEFAULT_JSON, ScrollFollowJson.encodeToString(ScrollFollowStateDto.serializer(), following))
        assertEquals(following, ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), DEFAULT_JSON))
        assertEquals(following, ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), "{}"))

        val detached = ScrollFollowStateDto(detached = true)
        assertEquals(DETACHED_JSON, ScrollFollowJson.encodeToString(ScrollFollowStateDto.serializer(), detached))
        assertEquals(detached, ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), DETACHED_JSON))
        assertEquals(detached, ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), """{"detached":true,"future":1}"""))
    }

    @Test
    fun detachAndFollowToggleAndAreIdempotent() {
        requireNative()
        val controller = ScrollFollowController()
        try {
            assertFalse(controller.detached)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.detach()
            assertTrue(controller.detached)
            assertEquals(DETACHED_JSON, controller.saveJson())
            val still = controller.state
            assertEquals(still, controller.detach())
            assertTrue(controller.detached)

            controller.follow()
            assertFalse(controller.detached)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            val following = controller.state
            assertEquals(following, controller.follow())
            assertFalse(controller.detached)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetClearsDetachedAndIsIdempotent() {
        requireNative()
        val controller = ScrollFollowController()
        try {
            controller.detach()
            assertTrue(controller.detached)
            controller.reset()
            assertFalse(controller.detached)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.detach()
            assertTrue(controller.detached)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        requireNative()
        val controller = ScrollFollowController()
        try {
            controller.detach()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"set"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            assertTrue(controller.detached)

            // Unknown fields on a valid event are ignored.
            assertFalse(controller.dispatch("""{"type":"follow","detached":true,"future":1}""")?.detached ?: true)
            assertTrue(controller.dispatch("""{"type":"detach","future":1}""")?.detached ?: false)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripsAfterClose() {
        requireNative()
        val restoredDetached = ScrollFollowController("""{"detached":true,"future":1}""")
        try {
            assertTrue(restoredDetached.detached)
            assertEquals(DETACHED_JSON, restoredDetached.saveJson())
        } finally {
            restoredDetached.close()
        }
        val restoredDefault = ScrollFollowController("  ")
        try {
            assertFalse(restoredDefault.detached)
        } finally {
            restoredDefault.close()
        }
        val corrupt = ScrollFollowController("{not json")
        try {
            assertFalse(corrupt.detached)
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = ScrollFollowController()
        saved.detach()
        val encoded = saved.saveJson()
        assertEquals(DETACHED_JSON, encoded)
        val restored = checkNotNull(ScrollFollowController.saver.restore(encoded))
        try {
            assertTrue(restored.detached)
        } finally {
            restored.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ScrollFollowController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        requireNative()
        val listA = ScrollFollowController()
        val listB = ScrollFollowController()
        try {
            listA.detach()
            assertTrue(listA.detached)
            assertFalse(listB.detached)

            listA.close()
            assertTrue(listA.closed)
            assertFalse(listB.closed)
            assertFalse(listA.detached)
            assertNull(listA.detach())
            assertNull(listA.follow())
            assertNull(listA.reset())

            listB.detach()
            assertTrue(listB.detached)
        } finally {
            listA.close()
            listB.close()
        }
    }
}
