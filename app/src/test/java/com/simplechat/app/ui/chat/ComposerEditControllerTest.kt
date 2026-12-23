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
 * Cross-language contract and controller behaviour for the Rust composer
 * edit-session state machine (`chat_ui::composer_edit::ComposerEditState`, the
 * 11th independent stateful UI registry).
 *
 * DTO/wire tests run everywhere; controller/lifecycle tests exercise the real
 * `android-bridge` JNI library and are skipped only where NativeCore is
 * disabled via JUnit assumptions.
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

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native composer-edit tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    // ── DTO ↔ Rust wire contract (pure Kotlin) ───────────────────────────────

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

    // ── Native controller behaviour ──────────────────────────────────────────

    @Test
    fun beginRetargetParkResumeCancelLifecycle() {
        requireNative()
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
        assertNull(controller.saveJson().let { ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), it).active })
    }

    @Test
    fun startEditingWithoutPriorDraftRestoresEmptyInput() {
        requireNative()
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
        requireNative()
        val controller = ComposerEditController()
        try {
            controller.begin("m1", "edited", "draft")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"begin","text":7}"""))
            assertEquals(before, controller.state)
            // Blank message ids are ignored by Rust, not stored as a broken session.
            assertEquals(before, controller.begin("  ", "x", "y"))
            assertEquals(before, controller.state)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreAndSaverRoundTripAndCorruptRestoreFallsBackToDefaults() {
        requireNative()
        val saved = ComposerEditController(ACTIVE_JSON)
        val encoded = saved.saveJson()
        assertEquals(ACTIVE_JSON, encoded)
        // Saver consumes the Rust snapshot and restores a live controller.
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
        requireNative()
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
