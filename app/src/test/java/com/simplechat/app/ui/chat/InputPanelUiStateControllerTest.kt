package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + lifecycle for the input-panel visibility state machine
 * (formerly Rust `chat_ui::input_panel_ui_state`, registry 38).
 *
 * Ports all 4 former Rust tests plus the original controller tests.
 */
class InputPanelUiStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"legendExpanded":false,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":false}"""
    }

    private fun json(state: InputPanelUiStateDto): String =
        InputPanelUiStateJson.encodeToString(InputPanelUiStateDto.serializer(), state)

    private fun event(json: String): InputPanelUiStateEvent =
        checkNotNull(parseInputPanelUiStateEvent(json)) { "valid event json: $json" }

    private fun apply(state: InputPanelUiStateDto, eventJson: String): InputPanelUiStateDto =
        state.apply(event(eventJson))

    // ── Rust port: input_panel_ui_state.rs (4 tests) ─────────────────────────

    @Test
    fun defaultAndToggleExpansionsAreIndependent() {
        val state = InputPanelUiStateDto()
        assertEquals(DEFAULT_JSON, json(state))

        val legend = apply(state, """{"type":"toggleLegend"}""")
        assertEquals(
            """{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":false}""",
            json(legend),
        )
        assertTrue(legend.legendExpanded && !legend.promptPreviewExpanded)
        val preview = apply(legend, """{"type":"togglePromptPreview"}""")
        assertTrue(preview.legendExpanded && preview.promptPreviewExpanded)
        val collapsed = apply(preview, """{"type":"toggleLegend"}""")
        assertFalse(collapsed.legendExpanded)
        assertTrue(collapsed.promptPreviewExpanded)
        val bothClosed = apply(collapsed, """{"type":"togglePromptPreview"}""")
        assertEquals(state, bothClosed)
        // Explicit setters are idempotent and do not disturb sibling flags.
        val set = apply(preview, """{"type":"setLegendExpanded","value":true}""")
        assertEquals(preview, set)
        assertEquals(preview, apply(preview, """{"type":"setLegendExpanded","value":true}"""))
        val explicitClosed = apply(set, """{"type":"setPromptPreviewExpanded","value":false}""")
        assertEquals(legend, explicitClosed)
    }

    @Test
    fun compactionAndExportDropdownsOpenDismissSelect() {
        val state = InputPanelUiStateDto()
        val compactionOpen = apply(state, """{"type":"setCompactionMenuOpen","value":true}""")
        assertTrue(compactionOpen.compactionMenuOpen)
        // Dismissing only closes the menu.
        val dismissed = apply(compactionOpen, """{"type":"setCompactionMenuOpen","value":false}""")
        assertEquals(state, dismissed)
        // Selecting an item closes the menu (rule holds for each entry); state idempotent.
        val selected = apply(compactionOpen, """{"type":"setCompactionMenuOpen","value":false}""")
        assertFalse(selected.compactionMenuOpen)
        assertEquals(
            compactionOpen,
            apply(compactionOpen, """{"type":"setCompactionMenuOpen","value":true}"""),
        )

        val exportOpen = apply(state, """{"type":"setExportMenuOpen","value":true}""")
        assertTrue(exportOpen.exportMenuOpen)
        assertFalse(exportOpen.compactionMenuOpen)
        val exportDismissed = apply(exportOpen, """{"type":"setExportMenuOpen","value":false}""")
        assertEquals(state, exportDismissed)
        // Opening both independently.
        val both = apply(compactionOpen, """{"type":"setExportMenuOpen","value":true}""")
        assertTrue(both.compactionMenuOpen && both.exportMenuOpen)
        val compactionClosed = apply(both, """{"type":"setCompactionMenuOpen","value":false}""")
        assertFalse(compactionClosed.compactionMenuOpen)
        assertTrue(compactionClosed.exportMenuOpen)
    }

    @Test
    fun malformedEventsAndResetCloseAreSafe() {
        val dirty = apply(
            apply(InputPanelUiStateDto(), """{"type":"toggleLegend"}"""),
            """{"type":"setExportMenuOpen","value":true}""",
        ).let { apply(it, """{"type":"togglePromptPreview"}""") }
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"setLegendExpanded"}""",
            """{"type":"setLegendExpanded","value":1}""",
            """{"type":"setLegendExpanded","value":"true"}""",
            """{"type":"setCompactionMenuOpen","value":"yes"}""",
            """{"type":"setPromptPreviewExpanded"}""",
            """{"type":"setExportMenuOpen","value":null}""",
            """{"type":"setExportMenuOpen","value":0}""",
            """[]""",
            """null""",
            """{"type":7}""",
            """{"type":"setLegendExpanded","value":true""",
            "",
            "not json",
        )) {
            assertNull("should reject $bad", parseInputPanelUiStateEvent(bad))
        }
        // Unknown fields on valid events are ignored; events still apply.
        val closed = apply(dirty, """{"type":"setCompactionMenuOpen","value":true,"future":1}""")
        assertTrue(closed.compactionMenuOpen)
        assertTrue(closed.legendExpanded && closed.promptPreviewExpanded && closed.exportMenuOpen)
        for (kind in listOf("reset", "close")) {
            val cleared = apply(dirty, """{"type":"$kind"}""")
            assertEquals(InputPanelUiStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun restoreDefaultsBlanksAndRejectsBadShapes() {
        assertEquals(InputPanelUiStateDto(), decodeInputPanelUiState("  "))
        assertEquals(InputPanelUiStateDto(), decodeInputPanelUiState("{}"))
        assertEquals(InputPanelUiStateDto(), decodeInputPanelUiState(DEFAULT_JSON))
        for (bad in listOf(
            "[]",
            "not json",
            """{"legendExpanded":"yes"}""",
            """{"compactionMenuOpen":1}""",
            """{"promptPreviewExpanded":null}""",
            """{"exportMenuOpen":0}""",
            """{"legendExpanded":"true"}""",
            """{"compactionMenuOpen":false,"exportMenuOpen":"false"}""",
        )) {
            assertNull("should reject $bad", decodeInputPanelUiState(bad))
        }
        val restored = checkNotNull(
            decodeInputPanelUiState(
                """{"legendExpanded":true,"compactionMenuOpen":false,"exportMenuOpen":true,"future":1}""",
            ),
        )
        assertTrue(restored.legendExpanded && restored.exportMenuOpen)
        assertFalse(restored.compactionMenuOpen || restored.promptPreviewExpanded)
        assertEquals(
            """{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":true}""",
            json(restored),
        )
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun defaultAndExpansionTogglesAreIndependent() {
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
