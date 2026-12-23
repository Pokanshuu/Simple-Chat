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
 * Cross-language contract + controller behaviour for the Rust per-message
 * thinking override state (`chat_ui::thinking_overrides`, the 12th independent
 * stateful UI registry).
 */
class ThinkingOverridesControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"overrides":[]}"""
        const val POPULATED_JSON =
            """{"overrides":[{"messageId":"m1","expanded":true},{"messageId":"m2","expanded":false}]}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native thinking override tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndPopulatedDtoMatchRustWireShape() {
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
        requireNative()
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
            // Blank ids are ignored by Rust and never stored.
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
