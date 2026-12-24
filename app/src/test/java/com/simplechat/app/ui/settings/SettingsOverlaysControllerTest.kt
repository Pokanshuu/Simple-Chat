package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::settings_overlays` (registry 27). */
class SettingsOverlaysControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"themeEditorOpen":false,"iconRestartOpen":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native overlay tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndThemeEditorWire() {
        requireNative()
        val controller = SettingsOverlaysController()
        try {
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(DEFAULT_JSON, SettingsOverlaysJson.encodeToString(SettingsOverlaysStateDto.serializer(), controller.state))
            assertEquals(
                SettingsOverlaysStateDto(),
                SettingsOverlaysJson.decodeFromString(SettingsOverlaysStateDto.serializer(), DEFAULT_JSON),
            )
            assertFalse(controller.themeEditorOpen || controller.iconRestartOpen)

            controller.openThemeEditor()
            assertTrue(controller.themeEditorOpen)
            assertFalse(controller.iconRestartOpen)
            assertEquals("""{"themeEditorOpen":true,"iconRestartOpen":false}""", controller.saveJson())
            // Repeated open is idempotent.
            assertEquals(controller.state, controller.openThemeEditor())
            controller.closeThemeEditor()
            assertFalse(controller.themeEditorOpen || controller.iconRestartOpen)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.closeThemeEditor())
        } finally {
            controller.close()
        }
    }

    @Test
    fun iconRestartConfirmationWireAndClose() {
        requireNative()
        val controller = SettingsOverlaysController()
        try {
            controller.openIconRestart()
            assertTrue(controller.iconRestartOpen)
            assertFalse(controller.themeEditorOpen)
            assertEquals("""{"themeEditorOpen":false,"iconRestartOpen":true}""", controller.saveJson())
            controller.closeIconRestart()
            assertFalse(controller.iconRestartOpen || controller.themeEditorOpen)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.closeIconRestart())
        } finally {
            controller.close()
        }
    }

    @Test
    fun openingOneOverlayClosesTheOther() {
        requireNative()
        val controller = SettingsOverlaysController()
        try {
            controller.openThemeEditor()
            controller.openIconRestart()
            assertEquals("""{"themeEditorOpen":false,"iconRestartOpen":true}""", controller.saveJson())
            assertFalse(controller.themeEditorOpen)
            assertTrue(controller.iconRestartOpen)
            controller.openThemeEditor()
            assertEquals("""{"themeEditorOpen":true,"iconRestartOpen":false}""", controller.saveJson())
            controller.closeThemeEditor()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndClosedControllerAreIdempotent() {
        requireNative()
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
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = SettingsOverlaysController()
        try {
            controller.openThemeEditor()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertNull(controller.dispatch("null"))
            assertEquals(before, controller.state)
            // Unit events with unknown fields are ignored but still apply.
            controller.dispatch("""{"type":"closeThemeEditor","future":1}""")
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }

        val restored = SettingsOverlaysController(
            """{"themeEditorOpen":true,"iconRestartOpen":true,"future":1}""",
        )
        try {
            // Conflicting snapshot keeps the custom theme editor only.
            assertTrue(restored.themeEditorOpen)
            assertFalse(restored.iconRestartOpen)
            assertEquals("""{"themeEditorOpen":true,"iconRestartOpen":false}""", restored.saveJson())
        } finally {
            restored.close()
        }
        for (bad in listOf("", "  ", "[]", "{not json", """{"themeEditorOpen":"yes"}""")) {
            val fallback = SettingsOverlaysController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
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
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsOverlaysController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SettingsOverlaysController()
        val b = SettingsOverlaysController()
        try {
            a.openThemeEditor()
            b.openIconRestart()
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.iconRestartOpen)
            assertNull(a.openIconRestart())
        } finally {
            a.close()
            b.close()
        }
    }
}
