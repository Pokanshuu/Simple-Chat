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
 * Cross-language contract + controller behaviour for Rust chat one-shot
 * signals (`chat_ui::chat_signals`, the 19th independent UI registry).
 */
class ChatSignalsControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"composerNudge":0,"hideKeyboardTick":0,"searchPlacementReset":0}"""
        const val NUDGE_JSON =
            """{"composerNudge":1,"hideKeyboardTick":0,"searchPlacementReset":0}"""
        const val ALL_ONE_JSON =
            """{"composerNudge":1,"hideKeyboardTick":1,"searchPlacementReset":1}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native chat signal tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndStateDtoMatchRustWireShape() {
        val empty = ChatSignalsStateDto()
        assertEquals(DEFAULT_JSON, ChatSignalsJson.encodeToString(ChatSignalsStateDto.serializer(), empty))
        assertEquals(empty, ChatSignalsJson.decodeFromString(ChatSignalsStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatSignalsJson.decodeFromString(ChatSignalsStateDto.serializer(), "{}"))

        val all = ChatSignalsStateDto(1, 1, 1)
        assertEquals(ALL_ONE_JSON, ChatSignalsJson.encodeToString(ChatSignalsStateDto.serializer(), all))
        assertEquals(all, ChatSignalsJson.decodeFromString(ChatSignalsStateDto.serializer(), ALL_ONE_JSON))
        assertEquals(
            ChatSignalsStateDto(composerNudge = 2),
            ChatSignalsJson.decodeFromString(
                ChatSignalsStateDto.serializer(),
                """{"composerNudge":2,"future":true}""",
            ),
        )
    }

    @Test
    fun eachSignalIncrementsOnlyItsCounter() {
        requireNative()
        val controller = ChatSignalsController()
        try {
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.nudgeComposer()?.takeIf { it.composerNudge != 1L })
            assertEquals(NUDGE_JSON, controller.saveJson())
            controller.nudgeComposer()
            assertEquals(2L, controller.composerNudge)
            assertEquals(0L, controller.hideKeyboardTick)
            assertEquals(0L, controller.searchPlacementReset)

            controller.hideKeyboard()
            assertEquals(2L, controller.composerNudge)
            assertEquals(1L, controller.hideKeyboardTick)
            controller.resetSearchPlacement()
            assertEquals(1L, controller.searchPlacementReset)
            assertEquals(2L, controller.composerNudge)
            assertEquals(1L, controller.hideKeyboardTick)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetZerosAllCountersAndIsIdempotent() {
        requireNative()
        val controller = ChatSignalsController()
        try {
            controller.nudgeComposer()
            controller.hideKeyboard()
            controller.resetSearchPlacement()
            assertEquals(ALL_ONE_JSON, controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(0L, controller.composerNudge)
            assertEquals(0L, controller.hideKeyboardTick)
            assertEquals(0L, controller.searchPlacementReset)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.nudgeComposer()
            assertEquals(1L, controller.composerNudge)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        requireNative()
        val controller = ChatSignalsController()
        try {
            controller.nudgeComposer()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"set"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            assertEquals(1L, controller.composerNudge)

            // Unknown fields on valid events are ignored.
            val next = controller.dispatch("""{"type":"hideKeyboard","future":1}""")
            assertEquals(1L, next?.composerNudge)
            assertEquals(1L, next?.hideKeyboardTick)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripsAfterClose() {
        requireNative()
        val restored = ChatSignalsController("""{"composerNudge":2,"searchPlacementReset":5,"future":1}""")
        try {
            assertEquals(2L, restored.composerNudge)
            assertEquals(0L, restored.hideKeyboardTick)
            assertEquals(5L, restored.searchPlacementReset)
            assertEquals(
                """{"composerNudge":2,"hideKeyboardTick":0,"searchPlacementReset":5}""",
                restored.saveJson(),
            )
        } finally {
            restored.close()
        }
        val corrupt = ChatSignalsController("{not json")
        try {
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = ChatSignalsController()
        saved.nudgeComposer()
        val encoded = saved.saveJson()
        assertEquals(NUDGE_JSON, encoded)
        val roundTrip = checkNotNull(ChatSignalsController.saver.restore(encoded))
        try {
            assertEquals(1L, roundTrip.composerNudge)
        } finally {
            roundTrip.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatSignalsController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun searchPlacementGenerationSurvivesOtherSignals() {
        requireNative()
        val controller = ChatSignalsController()
        try {
            controller.resetSearchPlacement()
            assertEquals(1L, controller.searchPlacementReset)
            controller.nudgeComposer()
            controller.hideKeyboard()
            assertEquals(1L, controller.searchPlacementReset)
            assertEquals(1L, controller.composerNudge)
            assertEquals(1L, controller.hideKeyboardTick)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        requireNative()
        val a = ChatSignalsController()
        val b = ChatSignalsController()
        try {
            a.nudgeComposer()
            b.hideKeyboard()
            assertEquals(1L, a.composerNudge)
            assertEquals(0L, a.hideKeyboardTick)
            assertEquals(0L, b.composerNudge)
            assertEquals(1L, b.hideKeyboardTick)

            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertNull(a.nudgeComposer())
            assertNull(a.hideKeyboard())
            assertNull(a.resetSearchPlacement())
            assertNull(a.reset())
            assertEquals(1L, b.hideKeyboardTick)
            b.resetSearchPlacement()
            assertEquals(1L, b.searchPlacementReset)
        } finally {
            a.close()
            b.close()
        }
    }
}
