package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.FontSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin theme-editor state
 * machine and controller (formerly Rust `chat_ui::theme_editor_state`,
 * registry 35).
 *
 * Ported from the former Rust tests (`default_and_dark_preview_sync`,
 * `tabs_and_text_panes_select_independently`,
 * `font_import_slot_and_manager_lifecycle`,
 * `malformed_events_and_reset_close_are_safe`,
 * `restore_defaults_blanks_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (initialDark/initialTab seeding, closed flag,
 * Saver, independent controllers).
 */
class ThemeEditorStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"dark":false,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}"""
    }

    private fun ThemeEditorStateDto.applyJson(json: String): ThemeEditorStateDto? =
        parseThemeEditorEvent(json)?.let { apply(it) }

    private fun ThemeEditorStateDto.toJson(): String =
        ThemeEditorStateJson.encodeToString(ThemeEditorStateDto.serializer(), this)

    private fun restore(json: String): ThemeEditorStateDto? = decodeThemeEditorState(json)

    private fun applyChecked(state: ThemeEditorStateDto, json: String): ThemeEditorStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports ──────────────────────────────────────────────────────

    @Test
    fun defaultAndDarkPreviewSync() {
        val state = ThemeEditorStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertEquals(EditTab.ADJUST, editTabFromWire(state.mainTab))
        assertEquals(TextPane.ASSISTANT, textPaneFromWire(state.textPane))
        assertTrue(state.invariantsHold())

        val dark = applyChecked(state, """{"type":"setDark","value":true}""")
        assertEquals(
            """{"dark":true,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}""",
            dark.toJson(),
        )
        // Re-syncing to the system theme overrides the preview toggle.
        val synced = applyChecked(dark, """{"type":"setDark","value":false}""")
        assertEquals(state, synced)
        // Repeated sync is idempotent; other fields are untouched.
        val withTab = applyChecked(dark, """{"type":"selectTab","tab":"text"}""")
        val syncedTab = applyChecked(withTab, """{"type":"setDark","value":false}""")
        assertEquals(EditTab.TEXT, editTabFromWire(syncedTab.mainTab))
        assertFalse(syncedTab.dark)
        // An initial dark preview seeds a fresh controller and can be re-synced.
        val initiallyDark = ThemeEditorStateController(initialDark = true)
        try {
            assertTrue(initiallyDark.dark)
            assertTrue(initiallyDark.saveJson().contains(""""dark":true"""))
            initiallyDark.setDark(false)
            assertFalse(initiallyDark.dark)
            assertEquals(DEFAULT_JSON, initiallyDark.saveJson())
        } finally {
            initiallyDark.close()
        }
    }

    @Test
    fun tabsAndTextPanesSelectIndependently() {
        val state = ThemeEditorStateDto()
        for ((wire, expected) in listOf(
            "adjust" to EditTab.ADJUST,
            "crop" to EditTab.CROP,
            "text" to EditTab.TEXT,
            "effects" to EditTab.EFFECTS,
            "text" to EditTab.TEXT,
        )) {
            val next = applyChecked(state, """{"type":"selectTab","tab":"$wire"}""")
            assertEquals(expected, editTabFromWire(next.mainTab))
            assertEquals(TextPane.ASSISTANT, textPaneFromWire(next.textPane))
        }
        val textTab = applyChecked(state, """{"type":"selectTab","tab":"text"}""")
        for ((wire, expected) in listOf(
            "size" to TextPane.SIZE,
            "user" to TextPane.USER,
            "assistant" to TextPane.ASSISTANT,
            "ui" to TextPane.UI,
            "assistant" to TextPane.ASSISTANT,
        )) {
            val next = applyChecked(textTab, """{"type":"selectTextPane","pane":"$wire"}""")
            assertEquals(expected, textPaneFromWire(next.textPane))
            assertEquals(EditTab.TEXT, editTabFromWire(next.mainTab))
            assertEquals(textTab.dark, next.dark)
        }
    }

    @Test
    fun fontImportSlotAndManagerLifecycle() {
        val state = ThemeEditorStateDto()
        for ((wire, expected) in listOf(
            "ui" to FontSlot.UI,
            "user" to FontSlot.USER,
            "assistant" to FontSlot.ASSISTANT,
        )) {
            val picked = applyChecked(state, """{"type":"beginFontImport","slot":"$wire"}""")
            assertEquals(wire, picked.importSlot)
            assertEquals(expected, fontSlotFromWire(picked.importSlot))
            val finished = applyChecked(picked, """{"type":"finishFontImport"}""")
            assertNull(finished.importSlot)
            assertEquals(EditTab.ADJUST, editTabFromWire(finished.mainTab))
            assertEquals(finished, applyChecked(finished, """{"type":"finishFontImport"}"""))
        }
        // A new import replaces the previous target; manager toggles independently.
        val first = applyChecked(state, """{"type":"beginFontImport","slot":"ui"}""")
        val second = applyChecked(first, """{"type":"beginFontImport","slot":"assistant"}""")
        assertEquals("assistant", second.importSlot)
        val managing = applyChecked(second, """{"type":"openFontManager"}""")
        assertTrue(managing.managing)
        assertEquals("assistant", managing.importSlot)
        assertEquals(managing, applyChecked(managing, """{"type":"openFontManager"}"""))
        val closed = applyChecked(managing, """{"type":"closeFontManager"}""")
        assertFalse(closed.managing)
        assertEquals("assistant", closed.importSlot)
        assertEquals(closed, applyChecked(closed, """{"type":"closeFontManager"}"""))
    }

    @Test
    fun malformedEventsAndResetCloseAreSafe() {
        val dirty = applyChecked(
            applyChecked(
                applyChecked(
                    ThemeEditorStateDto(),
                    """{"type":"setDark","value":true}""",
                ),
                """{"type":"selectTab","tab":"effects"}""",
            ),
            """{"type":"beginFontImport","slot":"user"}""",
        )
        val dirtyWithManager = applyChecked(dirty, """{"type":"openFontManager"}""")
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"setDark"}""",
            """{"type":"setDark","value":1}""",
            """{"type":"setDark","value":"true"}""",
            """{"type":"setDark","value":null}""",
            """{"type":"selectTab"}""",
            """{"type":"selectTab","tab":"grid"}""",
            """{"type":"selectTextPane","pane":"all"}""",
            """{"type":"beginFontImport"}""",
            """{"type":"beginFontImport","slot":"chat"}""",
            """{"type":"beginFontImport","slot":null}""",
            "[]",
            "null",
            "",
            "not json",
        )) {
            assertNull("bad event must be rejected: $bad", dirtyWithManager.applyJson(bad))
        }
        assertEquals(true, dirtyWithManager.dark)
        assertEquals(true, dirtyWithManager.managing)
        assertEquals("user", dirtyWithManager.importSlot)
        // Unknown fields on valid events are ignored; events still apply.
        val tab = applyChecked(
            dirtyWithManager,
            """{"type":"selectTab","tab":"text","future":1}""",
        )
        assertEquals(EditTab.TEXT, editTabFromWire(tab.mainTab))
        assertTrue(tab.dark && tab.managing)
        val finished = applyChecked(tab, """{"type":"finishFontImport","future":1}""")
        assertNull(finished.importSlot)
        for (kind in listOf("reset", "close")) {
            val cleared = applyChecked(dirtyWithManager, """{"type":"$kind"}""")
            assertEquals(ThemeEditorStateDto(), cleared)
            assertEquals(DEFAULT_JSON, cleared.toJson())
            assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun restoreDefaultsBlanksAndRejectsBadShapes() {
        for (blank in listOf("  ", "\t\n", "{}", DEFAULT_JSON)) {
            assertEquals(ThemeEditorStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            """{"dark":"yes"}""",
            """{"mainTab":"grid"}""",
            """{"textPane":"all"}""",
            """{"importSlot":"chat"}""",
            """{"importSlot":true}""",
            """{"managing":"yes"}""",
            """{"dark":null}""",
            """{"mainTab":null}""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        val restored = checkNotNull(restore(
            """{"dark":true,"mainTab":"text","textPane":"ui","importSlot":"assistant","managing":true,"future":1}""",
        ))
        assertTrue(restored.dark && restored.managing)
        assertEquals(EditTab.TEXT, editTabFromWire(restored.mainTab))
        assertEquals(TextPane.UI, textPaneFromWire(restored.textPane))
        assertEquals(FontSlot.ASSISTANT, fontSlotFromWire(restored.importSlot))
        assertEquals(
            """{"dark":true,"mainTab":"text","textPane":"ui","importSlot":"assistant","managing":true}""",
            restored.toJson(),
        )
    }

    // ── Controller lifecycle (former JNI-backed tests) ───────────────────────

    @Test
    fun defaultInitialDarkAndPreviewSyncThroughController() {
        val controller = ThemeEditorStateController()
        try {
            assertFalse(controller.dark || controller.managing)
            assertEquals(EditTab.ADJUST, controller.mainTab)
            assertEquals(TextPane.ASSISTANT, controller.textPane)
            assertNull(controller.importSlot)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                ThemeEditorStateJson.encodeToString(ThemeEditorStateDto.serializer(), controller.state),
            )
            assertEquals(
                ThemeEditorStateDto(),
                ThemeEditorStateJson.decodeFromString(ThemeEditorStateDto.serializer(), DEFAULT_JSON),
            )

            controller.setDark(true)
            assertTrue(controller.dark)
            assertTrue(controller.saveJson().contains(""""dark":true"""))
            // Re-syncing to the system theme overrides the preview toggle.
            controller.setDark(false)
            assertFalse(controller.dark)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.setDark(false))

            // All tabs/panes through the typed API.
            for (tab in listOf(EditTab.CROP, EditTab.ADJUST, EditTab.TEXT, EditTab.EFFECTS, EditTab.TEXT)) {
                controller.selectTab(tab)
                assertEquals(tab, controller.mainTab)
                assertEquals(TextPane.ASSISTANT, controller.textPane)
            }
            for (pane in listOf(TextPane.SIZE, TextPane.USER, TextPane.ASSISTANT, TextPane.UI, TextPane.ASSISTANT)) {
                controller.selectTextPane(pane)
                assertEquals(pane, controller.textPane)
                assertEquals(EditTab.TEXT, controller.mainTab)
            }
            controller.setDark(true)
            controller.selectTab(EditTab.EFFECTS)
            controller.selectTextPane(TextPane.UI)
            assertEquals(
                """{"dark":true,"mainTab":"effects","textPane":"ui","importSlot":null,"managing":false}""",
                controller.saveJson(),
            )
        } finally {
            controller.close()
        }
        val initiallyDark = ThemeEditorStateController(initialDark = true)
        try {
            assertTrue(initiallyDark.dark)
            assertTrue(initiallyDark.saveJson().contains(""""dark":true"""))
        } finally {
            initiallyDark.close()
        }
    }

    @Test
    fun initialTabSeedsOnlyFreshControllerAndRestoreWins() {
        val noWallpaper = ThemeEditorStateController(initialTab = EditTab.CROP)
        try {
            assertEquals(EditTab.CROP, noWallpaper.mainTab)
            assertEquals(
                """{"dark":false,"mainTab":"crop","textPane":"assistant","importSlot":null,"managing":false}""",
                noWallpaper.saveJson(),
            )
            noWallpaper.selectTab(EditTab.ADJUST)
            assertEquals(EditTab.ADJUST, noWallpaper.mainTab)
        } finally {
            noWallpaper.close()
        }
        val existing = ThemeEditorStateController(initialTab = EditTab.ADJUST)
        try {
            assertEquals(EditTab.ADJUST, existing.mainTab)
        } finally {
            existing.close()
        }
        val restored = ThemeEditorStateController(
            initialTab = EditTab.CROP,
            restoreJson = """{"dark":false,"mainTab":"effects","textPane":"assistant","importSlot":null,"managing":false}""",
        )
        try {
            assertEquals(EditTab.EFFECTS, restored.mainTab)
        } finally {
            restored.close()
        }
        val initialDarkIgnoredOnRestore = ThemeEditorStateController(
            initialDark = true,
            restoreJson = """{"dark":false,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}""",
        )
        try {
            assertFalse(initialDarkIgnoredOnRestore.dark)
        } finally {
            initialDarkIgnoredOnRestore.close()
        }
    }

    @Test
    fun fontImportSlotManagerAndClosedControllerAreIdempotent() {
        val controller = ThemeEditorStateController()
        try {
            for (slot in listOf(FontSlot.UI, FontSlot.USER, FontSlot.ASSISTANT)) {
                controller.beginFontImport(slot)
                assertEquals(slot, controller.importSlot)
                val wire = when (slot) {
                    FontSlot.UI -> "ui"
                    FontSlot.USER -> "user"
                    FontSlot.ASSISTANT -> "assistant"
                }
                assertTrue(controller.saveJson().contains(""""importSlot":"$wire""""))
                controller.finishFontImport()
                assertNull(controller.importSlot)
                assertEquals(controller.state, controller.finishFontImport())
            }
            // A new import replaces the previous target; manager toggles independently.
            controller.beginFontImport(FontSlot.UI)
            controller.beginFontImport(FontSlot.ASSISTANT)
            assertEquals(FontSlot.ASSISTANT, controller.importSlot)
            controller.openFontManager()
            assertTrue(controller.managing)
            assertEquals(FontSlot.ASSISTANT, controller.importSlot)
            assertEquals(controller.state, controller.openFontManager())
            controller.selectTab(EditTab.TEXT)
            controller.closeFontManager()
            assertFalse(controller.managing)
            assertEquals(EditTab.TEXT, controller.mainTab)
            assertEquals(FontSlot.ASSISTANT, controller.importSlot)
            assertEquals(controller.state, controller.closeFontManager())

            controller.openFontManager()
            controller.setDark(true)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.setDark(true))
            assertNull(controller.selectTab(EditTab.EFFECTS))
            assertNull(controller.selectTextPane(TextPane.UI))
            assertNull(controller.beginFontImport(FontSlot.USER))
            assertNull(controller.finishFontImport())
            assertNull(controller.openFontManager())
            assertNull(controller.closeFontManager())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsControllerRestoreSaverAndIndependentControllers() {
        val controller = ThemeEditorStateController()
        try {
            controller.setDark(true)
            controller.selectTab(EditTab.TEXT)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"setDark"}"""))
            assertNull(controller.dispatch("""{"type":"setDark","value":1}"""))
            assertNull(controller.dispatch("""{"type":"selectTab"}"""))
            assertNull(controller.dispatch("""{"type":"selectTab","tab":"grid"}"""))
            assertNull(controller.dispatch("""{"type":"selectTextPane","pane":"all"}"""))
            assertNull(controller.dispatch("""{"type":"beginFontImport"}"""))
            assertNull(controller.dispatch("""{"type":"beginFontImport","slot":"chat"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"selectTab","tab":"effects","future":1}""")
            assertEquals(EditTab.EFFECTS, controller.mainTab)
            assertTrue(controller.dark)
        } finally {
            controller.close()
        }

        val restored = ThemeEditorStateController(
            restoreJson = """{"dark":true,"mainTab":"text","textPane":"ui","importSlot":"assistant","managing":true,"future":1}""",
        )
        try {
            assertTrue(restored.dark && restored.managing)
            assertEquals(EditTab.TEXT, restored.mainTab)
            assertEquals(TextPane.UI, restored.textPane)
            assertEquals(FontSlot.ASSISTANT, restored.importSlot)
            assertEquals(
                """{"dark":true,"mainTab":"text","textPane":"ui","importSlot":"assistant","managing":true}""",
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
            """{"dark":"yes"}""",
            """{"mainTab":"grid"}""",
            """{"textPane":"all"}""",
            """{"importSlot":"chat"}""",
            """{"importSlot":true}""",
            """{"managing":"yes"}""",
        )) {
            val fallback = ThemeEditorStateController(restoreJson = bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = ThemeEditorStateController(initialDark = true)
        saved.selectTab(EditTab.TEXT)
        saved.selectTextPane(TextPane.UI)
        saved.beginFontImport(FontSlot.USER)
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(ThemeEditorStateController.saver.restore(encoded))
        try {
            assertTrue(roundTrip.dark)
            assertEquals(EditTab.TEXT, roundTrip.mainTab)
            assertEquals(TextPane.UI, roundTrip.textPane)
            assertEquals(FontSlot.USER, roundTrip.importSlot)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ThemeEditorStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ThemeEditorStateController()
        val b = ThemeEditorStateController()
        try {
            a.openFontManager()
            b.selectTab(EditTab.EFFECTS)
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals(EditTab.EFFECTS, b.mainTab)
            assertNull(a.openFontManager())
        } finally {
            a.close()
            b.close()
        }
    }
}
