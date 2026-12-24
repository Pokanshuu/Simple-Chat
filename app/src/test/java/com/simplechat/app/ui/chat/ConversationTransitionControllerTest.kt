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
 * Cross-language contract + controller behaviour for the Rust
 * conversation-switch transition state (`chat_ui::conversation_transition`,
 * registry 23).
 */
class ConversationTransitionControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"switching":false,"loading":false,"showLoading":false,"previousConversationId":null}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native transition tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndStateDtoMatchRustWireShape() {
        val empty = ConversationTransitionStateDto()
        assertEquals(DEFAULT_JSON, ConversationTransitionJson.encodeToString(ConversationTransitionStateDto.serializer(), empty))
        assertEquals(empty, ConversationTransitionJson.decodeFromString(ConversationTransitionStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ConversationTransitionJson.decodeFromString(ConversationTransitionStateDto.serializer(), "{}"))

        val full = ConversationTransitionStateDto(true, true, true, "c1")
        val encoded = ConversationTransitionJson.encodeToString(ConversationTransitionStateDto.serializer(), full)
        assertEquals("""{"switching":true,"loading":true,"showLoading":true,"previousConversationId":"c1"}""", encoded)
        assertEquals(full, ConversationTransitionJson.decodeFromString(ConversationTransitionStateDto.serializer(), encoded))
    }

    @Test
    fun firstConversationSwitchDoesNotEligiblyLoadButLaterSwitchDoes() {
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
