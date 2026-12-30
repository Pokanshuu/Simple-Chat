package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin wallpaper-edit state
 * machine and controller (formerly Rust `chat_ui::wallpaper_edit_state`,
 * registry 37).
 *
 * Ported from the former Rust tests
 * (`default_pick_and_remove_increment_action_and_toggle_removed`,
 * `save_progress_is_independent_and_idempotent`,
 * `malformed_events_and_reset_close_are_safe`,
 * `restore_defaults_blanks_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (closed flag, Saver, independent controllers).
 */
class WallpaperEditStateControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"removed":false,"saving":false,"imageAction":0}"""
    }

    private fun WallpaperEditStateDto.applyJson(json: String): WallpaperEditStateDto? =
        parseWallpaperEditEvent(json)?.let { apply(it) }

    private fun WallpaperEditStateDto.toJson(): String =
        WallpaperEditStateJson.encodeToString(WallpaperEditStateDto.serializer(), this)

    private fun restore(json: String): WallpaperEditStateDto? = decodeWallpaperEditState(json)

    private fun applyChecked(state: WallpaperEditStateDto, json: String): WallpaperEditStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports ──────────────────────────────────────────────────────

    @Test
    fun defaultPickAndRemoveIncrementActionAndToggleRemoved() {
        val state = WallpaperEditStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())

        val picked = applyChecked(state, """{"type":"pickNewImage"}""")
        assertEquals("""{"removed":false,"saving":false,"imageAction":1}""", picked.toJson())
        // Removing clears a picked new image and bumps the crop reset key.
        val removed = applyChecked(picked, """{"type":"removeImage"}""")
        assertEquals("""{"removed":true,"saving":false,"imageAction":2}""", removed.toJson())
        // Removing again still bumps the action counter (old onRemove always ++).
        val removedAgain = applyChecked(removed, """{"type":"removeImage"}""")
        assertTrue(removedAgain.removed)
        assertEquals(3, removedAgain.imageAction)
        // Picking a replacement clears removed and bumps again.
        val replaced = applyChecked(removedAgain, """{"type":"pickNewImage"}""")
        assertFalse(replaced.removed)
        assertEquals(4, replaced.imageAction)
    }

    @Test
    fun saveProgressIsIndependentAndIdempotent() {
        val state = WallpaperEditStateDto()
        val saving = applyChecked(state, """{"type":"beginSave"}""")
        assertEquals("""{"removed":false,"saving":true,"imageAction":0}""", saving.toJson())
        assertEquals(saving, applyChecked(saving, """{"type":"beginSave"}"""))
        // Removing/picking while save is in flight does not clear saving.
        val removedDuringSave = applyChecked(saving, """{"type":"removeImage"}""")
        assertTrue(removedDuringSave.removed && removedDuringSave.saving)
        assertEquals(1, removedDuringSave.imageAction)
        val done = applyChecked(removedDuringSave, """{"type":"finishSave"}""")
        assertFalse(done.saving)
        assertTrue(done.removed)
        assertEquals(1, done.imageAction)
        assertEquals(done, applyChecked(done, """{"type":"finishSave"}"""))
    }

    @Test
    fun malformedEventsAndResetCloseAreSafe() {
        val dirty = applyChecked(
            applyChecked(WallpaperEditStateDto(), """{"type":"removeImage"}"""),
            """{"type":"beginSave"}""",
        )
        for (bad in listOf(
            """{"type":"unknown"}""",
            "[]",
            "null",
            "",
            "not json",
            """{"type":"finishSave"} trailing""",
        )) {
            assertNull("bad event must be rejected: $bad", dirty.applyJson(bad))
        }
        assertEquals(1, dirty.imageAction)
        assertTrue(dirty.removed && dirty.saving)
        // Unknown fields on valid events are ignored; events still apply.
        val finished = applyChecked(dirty, """{"type":"finishSave","future":1}""")
        assertFalse(finished.saving)
        assertTrue(finished.removed)
        assertEquals(1, finished.imageAction)
        for (kind in listOf("reset", "close")) {
            val cleared = applyChecked(dirty, """{"type":"$kind"}""")
            assertEquals(WallpaperEditStateDto(), cleared)
            assertEquals(DEFAULT_JSON, cleared.toJson())
            assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun restoreDefaultsBlanksAndRejectsBadShapes() {
        for (blank in listOf("  ", "\t\n", "{}", DEFAULT_JSON)) {
            assertEquals(WallpaperEditStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            """{"removed":"yes"}""",
            """{"saving":1}""",
            """{"imageAction":-1}""",
            """{"imageAction":"2"}""",
            """{"imageAction":1.5}""",
            """{"imageAction":4294967296}""",
            """{"removed":null}""",
            """{"saving":null}""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        val restored = checkNotNull(restore(
            """{"removed":true,"saving":true,"imageAction":7,"future":1}""",
        ))
        assertTrue(restored.removed && restored.saving)
        assertEquals(7, restored.imageAction)
        assertEquals(
            """{"removed":true,"saving":true,"imageAction":7}""",
            restored.toJson(),
        )
        assertTrue(restored.invariantsHold())
    }

    @Test
    fun imageActionSaturatesInsteadOfWrapping() {
        val nearMax = WallpaperEditStateDto(imageAction = Int.MAX_VALUE - 1)
        val atMax = applyChecked(nearMax, """{"type":"pickNewImage"}""")
        assertEquals(Int.MAX_VALUE, atMax.imageAction)
        val stillMax = applyChecked(atMax, """{"type":"removeImage"}""")
        assertEquals(Int.MAX_VALUE, stillMax.imageAction)
        assertTrue(stillMax.removed)
        // Negative raw counters (not reachable from decoded snapshots) normalize to 0.
        val negative = WallpaperEditStateDto(imageAction = -5).normalized()
        assertEquals(0, negative.imageAction)
    }

    // ── Controller lifecycle (former JNI-backed tests) ───────────────────────

    @Test
    fun defaultControllerPickRemoveAndActionCounter() {
        val controller = WallpaperEditStateController()
        try {
            assertFalse(controller.removed || controller.saving)
            assertEquals(0, controller.imageAction)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                WallpaperEditStateJson.encodeToString(WallpaperEditStateDto.serializer(), controller.state),
            )
            assertEquals(
                WallpaperEditStateDto(),
                WallpaperEditStateJson.decodeFromString(WallpaperEditStateDto.serializer(), DEFAULT_JSON),
            )

            controller.pickNewImage()
            assertFalse(controller.removed)
            assertEquals(1, controller.imageAction)
            assertTrue(controller.saveJson().contains(""""imageAction":1"""))
            controller.removeImage()
            assertTrue(controller.removed)
            assertEquals(2, controller.imageAction)
            // Removing again still bumps the crop reset key.
            controller.removeImage()
            assertTrue(controller.removed)
            assertEquals(3, controller.imageAction)
            // Picking a replacement clears removed and bumps again.
            controller.pickNewImage()
            assertFalse(controller.removed)
            assertEquals(4, controller.imageAction)
        } finally {
            controller.close()
        }
    }

    @Test
    fun saveProgressAndClosedControllerAreIdempotent() {
        val controller = WallpaperEditStateController()
        try {
            controller.beginSave()
            assertTrue(controller.saving)
            assertFalse(controller.removed)
            assertEquals(controller.state, controller.beginSave())
            // Removing/picking while saving does not clear saving.
            controller.removeImage()
            assertTrue(controller.saving && controller.removed)
            assertEquals(1, controller.imageAction)
            controller.finishSave()
            assertFalse(controller.saving)
            assertTrue(controller.removed)
            assertEquals(1, controller.imageAction)
            assertEquals(controller.state, controller.finishSave())

            controller.beginSave()
            controller.pickNewImage()
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.pickNewImage())
            assertNull(controller.removeImage())
            assertNull(controller.beginSave())
            assertNull(controller.finishSave())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsControllerRestoreSaverAndIndependentControllers() {
        val controller = WallpaperEditStateController()
        try {
            controller.removeImage()
            controller.beginSave()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertNull(controller.dispatch("null"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"finishSave","future":1}""")
            assertFalse(controller.saving)
            assertTrue(controller.removed)
            assertEquals(1, controller.imageAction)
        } finally {
            controller.close()
        }

        val restored = WallpaperEditStateController(
            """{"removed":true,"saving":true,"imageAction":7,"future":1}""",
        )
        try {
            assertTrue(restored.removed && restored.saving)
            assertEquals(7, restored.imageAction)
            assertEquals(
                """{"removed":true,"saving":true,"imageAction":7}""",
                restored.saveJson(),
            )
        } finally {
            restored.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"removed":"yes"}""",
            """{"saving":1}""",
            """{"imageAction":-1}""",
            """{"imageAction":"2"}""",
            """{"imageAction":1.5}""",
        )) {
            val fallback = WallpaperEditStateController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = WallpaperEditStateController()
        saved.removeImage()
        saved.beginSave()
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(WallpaperEditStateController.saver.restore(encoded))
        try {
            assertTrue(roundTrip.removed && roundTrip.saving)
            assertEquals(1, roundTrip.imageAction)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(WallpaperEditStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = WallpaperEditStateController()
        val b = WallpaperEditStateController()
        try {
            a.beginSave()
            b.removeImage()
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.removed)
            assertNull(a.beginSave())
        } finally {
            a.close()
            b.close()
        }
    }
}
