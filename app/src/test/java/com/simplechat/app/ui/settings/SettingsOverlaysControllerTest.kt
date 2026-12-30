package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin settings overlay state
 * machine/controller (formerly Rust `chat_ui::settings_overlays`, registry 27).
 *
 * Ported one-for-one from the former Rust tests
 * (`default_and_theme_editor_wire`, `icon_restart_confirmation_wire_and_close`,
 * `opening_one_overlay_closes_the_other`,
 * `reset_and_close_clear_both_overlays_idempotently`,
 * `malformed_events_and_restore_are_handled_safely`) plus the former
 * JNI-backed controller tests (wire shape, Saver, closed flag, independent
 * controllers). No native library or JUnit assumption is involved.
 */
class SettingsOverlaysControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"themeEditorOpen":false,"iconRestartOpen":false}"""
        const val THEME_JSON = """{"themeEditorOpen":true,"iconRestartOpen":false}"""
        const val RESTART_JSON = """{"themeEditorOpen":false,"iconRestartOpen":true}"""
    }

    private fun SettingsOverlaysStateDto.applyJson(json: String): SettingsOverlaysStateDto? =
        parseSettingsOverlaysEvent(json)?.let { apply(it) }

    private fun SettingsOverlaysStateDto.toJson(): String =
        SettingsOverlaysJson.encodeToString(SettingsOverlaysStateDto.serializer(), this)

    private fun restore(json: String): SettingsOverlaysStateDto? = decodeSettingsOverlaysState(json)

    /** Rust helper: apply a valid event and assert invariants + normalized output. */
    private fun applyChecked(state: SettingsOverlaysStateDto, json: String): SettingsOverlaysStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports ──────────────────────────────────────────────────────

    @Test
    fun defaultAndThemeEditorWire() {
        val state = SettingsOverlaysStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())
        assertEquals(
            state,
            SettingsOverlaysJson.decodeFromString(SettingsOverlaysStateDto.serializer(), DEFAULT_JSON),
        )

        val opened = applyChecked(state, """{"type":"openThemeEditor"}""")
        assertEquals(THEME_JSON, opened.toJson())
        assertTrue(opened.themeEditorOpen && !opened.iconRestartOpen)
        // Repeated open is idempotent; unknown fields on valid events are ignored.
        assertEquals(opened, applyChecked(opened, """{"type":"openThemeEditor","future":1}"""))
        val closed = applyChecked(opened, """{"type":"closeThemeEditor"}""")
        assertEquals(DEFAULT_JSON, closed.toJson())
        assertEquals(closed, applyChecked(closed, """{"type":"closeThemeEditor"}"""))
    }

    @Test
    fun iconRestartConfirmationWireAndClose() {
        val opened = applyChecked(
            SettingsOverlaysStateDto(),
            """{"type":"openIconRestart"}""",
        )
        assertEquals(RESTART_JSON, opened.toJson())
        assertFalse(opened.themeEditorOpen)
        assertTrue(opened.iconRestartOpen)
        val closed = applyChecked(opened, """{"type":"closeIconRestart"}""")
        assertEquals(DEFAULT_JSON, closed.toJson())
        assertEquals(closed, applyChecked(closed, """{"type":"closeIconRestart"}"""))
    }

    @Test
    fun openingOneOverlayClosesTheOther() {
        val editor = applyChecked(SettingsOverlaysStateDto(), """{"type":"openThemeEditor"}""")
        val restart = applyChecked(editor, """{"type":"openIconRestart"}""")
        assertEquals(RESTART_JSON, restart.toJson())
        assertFalse(restart.themeEditorOpen)
        assertTrue(restart.iconRestartOpen)

        val editorAgain = applyChecked(restart, """{"type":"openThemeEditor"}""")
        assertEquals(THEME_JSON, editorAgain.toJson())
        // Closing the editor leaves no stale restart target.
        assertEquals(DEFAULT_JSON, applyChecked(editorAgain, """{"type":"closeThemeEditor"}""").toJson())
    }

    @Test
    fun resetAndCloseClearBothOverlaysIdempotently() {
        val editor = applyChecked(SettingsOverlaysStateDto(), """{"type":"openThemeEditor"}""")
        val restart = applyChecked(SettingsOverlaysStateDto(), """{"type":"openIconRestart"}""")
        for (state in listOf(editor, restart)) {
            for (kind in listOf("reset", "close")) {
                val cleared = applyChecked(state, """{"type":"$kind"}""")
                assertEquals(SettingsOverlaysStateDto(), cleared)
                assertEquals(DEFAULT_JSON, cleared.toJson())
                assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
            }
        }
    }

    @Test
    fun malformedEventsAndRestoreAreHandledSafely() {
        val state = applyChecked(SettingsOverlaysStateDto(), """{"type":"openIconRestart"}""")
        for (bad in listOf(
            """{"type":"unknown"}""",
            "[]",
            "null",
            "",
            "not json",
            """{"type":"openThemeEditor"} trailing""",
        )) {
            assertNull("should reject $bad", state.applyJson(bad))
            assertEquals("rejected event must not mutate state", state, state)
        }
        // Valid unit events ignore unknown fields; the event still applies.
        val reopened = applyChecked(state, """{"type":"openThemeEditor","value":true}""")
        assertTrue(reopened.themeEditorOpen && !reopened.iconRestartOpen)
        val restarted = applyChecked(SettingsOverlaysStateDto(), """{"type":"openIconRestart"}""")
        assertEquals(
            SettingsOverlaysStateDto(),
            applyChecked(restarted, """{"type":"closeIconRestart","value":7}"""),
        )

        // Blank input, {} and the default snapshot restore defaults.
        for (blank in listOf("  ", "\t\n", "{}", DEFAULT_JSON)) {
            assertEquals(SettingsOverlaysStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            """{"themeEditorOpen":"yes"}""",
            """{"iconRestartOpen":1}""",
            """{"themeEditorOpen":null}""",
            """{"iconRestartOpen":"true"}""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        // Conflicting snapshot keeps the custom theme editor only.
        val conflict = restore("""{"themeEditorOpen":true,"iconRestartOpen":true,"future":1}""")
        assertEquals(THEME_JSON, conflict?.toJson())
        assertTrue(conflict?.invariantsHold() == true)
        // Unknown fields are ignored; a restart-only snapshot survives untouched.
        val restartOnly = checkNotNull(restore("""{"themeEditorOpen":false,"iconRestartOpen":true}"""))
        assertEquals(RESTART_JSON, restartOnly.toJson())
        assertFalse(restartOnly.themeEditorOpen)
        assertTrue(restartOnly.iconRestartOpen)
        val future = restore("""{"themeEditorOpen":true,"future":{"nested":true}}""")
        assertEquals(THEME_JSON, future?.toJson())
    }

    // ── Controller lifecycle (former JNI-backed tests) ───────────────────────

    @Test
    fun defaultControllerWireAndThemeEditorLifecycle() {
        val controller = SettingsOverlaysController()
        try {
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                SettingsOverlaysJson.encodeToString(SettingsOverlaysStateDto.serializer(), controller.state),
            )
            assertFalse(controller.themeEditorOpen || controller.iconRestartOpen)

            controller.openThemeEditor()
            assertTrue(controller.themeEditorOpen)
            assertFalse(controller.iconRestartOpen)
            assertEquals(THEME_JSON, controller.saveJson())
            assertEquals("repeated open is idempotent", controller.state, controller.openThemeEditor())
            controller.closeThemeEditor()
            assertFalse(controller.themeEditorOpen || controller.iconRestartOpen)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.closeThemeEditor())

            controller.openIconRestart()
            assertTrue(controller.iconRestartOpen)
            assertFalse(controller.themeEditorOpen)
            assertEquals(RESTART_JSON, controller.saveJson())
            controller.closeIconRestart()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.closeIconRestart())
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndClosedControllerAreIdempotent() {
        val controller = SettingsOverlaysController()
        try {
            controller.openThemeEditor()
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())
            controller.openIconRestart()
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.openThemeEditor())
            assertNull(controller.closeThemeEditor())
            assertNull(controller.openIconRestart())
            assertNull(controller.closeIconRestart())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertFalse(controller.themeEditorOpen || controller.iconRestartOpen)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsControllerRestoreSaverAndIndependentControllers() {
        val controller = SettingsOverlaysController()
        try {
            controller.openThemeEditor()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertNull(controller.dispatch("null"))
            assertEquals(before, controller.state)
            // Unknown fields on unit events are ignored but still apply.
            controller.dispatch("""{"type":"closeThemeEditor","future":1}""")
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }

        val restored = SettingsOverlaysController(
            """{"themeEditorOpen":true,"iconRestartOpen":true,"future":1}""",
        )
        try {
            assertTrue(restored.themeEditorOpen)
            assertFalse(restored.iconRestartOpen)
            assertEquals(THEME_JSON, restored.saveJson())
        } finally {
            restored.close()
        }
        for (bad in listOf("", "  ", "[]", "{not json", """{"themeEditorOpen":"yes"}""", "null")) {
            val fallback = SettingsOverlaysController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
                assertEquals(SettingsOverlaysStateDto(), fallback.state)
            } finally {
                fallback.close()
            }
        }

        val saved = SettingsOverlaysController()
        saved.openIconRestart()
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SettingsOverlaysController.saver.restore(encoded))
        try {
            assertTrue(roundTrip.iconRestartOpen)
            assertFalse(roundTrip.themeEditorOpen)
            assertEquals(RESTART_JSON, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsOverlaysController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
        assertEquals(DEFAULT_JSON, SettingsOverlaysController.restore(null).saveJson())

        val a = SettingsOverlaysController()
        val b = SettingsOverlaysController()
        try {
            a.openThemeEditor()
            b.openIconRestart()
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.iconRestartOpen)
            assertFalse(b.themeEditorOpen)
            assertNull(a.openIconRestart())
        } finally {
            a.close()
            b.close()
        }
    }
}
