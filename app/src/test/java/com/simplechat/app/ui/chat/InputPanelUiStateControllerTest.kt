package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::input_panel_ui_state` (registry 38). */
class InputPanelUiStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"legendExpanded":false,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native input-panel tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndExpansionTogglesAreIndependent() {
        requireNative()
        val controller = InputPanelUiStateController()
        try {
            assertFalse(
                controller.legendExpanded || controller.compactionMenuOpen ||
                    controller.promptPreviewExpanded || controller.exportMenuOpen,
            )
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                InputPanelUiStateJson.encodeToString(InputPanelUiStateDto.serializer(), controller.state),
            )
            assertEquals(
                InputPanelUiStateDto(),
                InputPanelUiStateJson.decodeFromString(InputPanelUiStateDto.serializer(), DEFAULT_JSON),
            )

            controller.toggleLegend()
            assertTrue(controller.legendExpanded)
            assertFalse(controller.promptPreviewExpanded)
            assertEquals(
                """{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":false}""",
                controller.saveJson(),
            )
            controller.togglePromptPreview()
            assertTrue(controller.legendExpanded && controller.promptPreviewExpanded)
            controller.toggleLegend()
            assertFalse(controller.legendExpanded)
            assertTrue(controller.promptPreviewExpanded)
            controller.togglePromptPreview()
            assertFalse(controller.promptPreviewExpanded)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            // Explicit setters are idempotent and do not disturb sibling flags.
            controller.setLegendExpanded(true)
            controller.togglePromptPreview()
            val before = controller.state
            assertEquals(before, controller.setLegendExpanded(true))
            controller.setPromptPreviewExpanded(false)
            assertTrue(controller.legendExpanded)
            assertFalse(controller.promptPreviewExpanded)
        } finally {
            controller.close()
        }
    }

    @Test
    fun compactionAndExportMenusOpenDismissSelectAndClosed() {
        requireNative()
        val controller = InputPanelUiStateController()
        try {
            controller.setCompactionMenuOpen(true)
            assertTrue(controller.compactionMenuOpen)
            assertFalse(controller.exportMenuOpen)
            assertEquals(controller.state, controller.setCompactionMenuOpen(true))
            controller.setCompactionMenuOpen(false)
            assertFalse(controller.compactionMenuOpen)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.setExportMenuOpen(true)
            assertTrue(controller.exportMenuOpen)
            controller.setCompactionMenuOpen(true)
            assertTrue(controller.compactionMenuOpen && controller.exportMenuOpen)
            controller.setCompactionMenuOpen(false)
            assertFalse(controller.compactionMenuOpen)
            assertTrue(controller.exportMenuOpen)
            controller.setExportMenuOpen(false)
            assertFalse(controller.exportMenuOpen)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.toggleLegend()
            controller.setExportMenuOpen(true)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.toggleLegend())
            assertNull(controller.setLegendExpanded(true))
            assertNull(controller.setCompactionMenuOpen(true))
            assertNull(controller.togglePromptPreview())
            assertNull(controller.setPromptPreviewExpanded(true))
            assertNull(controller.setExportMenuOpen(true))
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = InputPanelUiStateController()
        try {
            controller.toggleLegend()
            controller.setExportMenuOpen(true)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"setLegendExpanded"}"""))
            assertNull(controller.dispatch("""{"type":"setLegendExpanded","value":1}"""))
            assertNull(controller.dispatch("""{"type":"setCompactionMenuOpen","value":"yes"}"""))
            assertNull(controller.dispatch("""{"type":"setPromptPreviewExpanded"}"""))
            assertNull(controller.dispatch("""{"type":"setExportMenuOpen","value":null}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"setCompactionMenuOpen","value":true,"future":1}""")
            assertTrue(controller.compactionMenuOpen)
            assertTrue(controller.legendExpanded && controller.exportMenuOpen)
        } finally {
            controller.close()
        }

        val restored = InputPanelUiStateController(
            """{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":true,"exportMenuOpen":true,"future":1}""",
        )
        try {
            assertTrue(restored.legendExpanded && restored.promptPreviewExpanded && restored.exportMenuOpen)
            assertFalse(restored.compactionMenuOpen)
            assertEquals(
                """{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":true,"exportMenuOpen":true}""",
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
            """{"legendExpanded":"yes"}""",
            """{"compactionMenuOpen":1}""",
            """{"promptPreviewExpanded":null}""",
            """{"exportMenuOpen":0}""",
        )) {
            val fallback = InputPanelUiStateController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = InputPanelUiStateController()
        saved.toggleLegend()
        saved.setExportMenuOpen(true)
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(InputPanelUiStateController.saver.restore(encoded))
        try {
            assertTrue(roundTrip.legendExpanded && roundTrip.exportMenuOpen)
            assertFalse(roundTrip.compactionMenuOpen || roundTrip.promptPreviewExpanded)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(InputPanelUiStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = InputPanelUiStateController()
        val b = InputPanelUiStateController()
        try {
            a.toggleLegend()
            b.setExportMenuOpen(true)
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.exportMenuOpen)
            assertFalse(b.legendExpanded)
            assertNull(a.toggleLegend())
        } finally {
            a.close()
            b.close()
        }
    }
}
