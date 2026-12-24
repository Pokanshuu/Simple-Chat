package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.FontSlot
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::theme_editor_state` (registry 35). */
class ThemeEditorStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"dark":false,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native theme-editor tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultInitialDarkAndPreviewSync() {
        requireNative()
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
    fun tabsAndTextPanesSelectIndependentlyThroughAllVariants() {
        requireNative()
        val controller = ThemeEditorStateController()
        try {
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
    }

    @Test
    fun fontImportSlotManagerAndClosedControllerAreIdempotent() {
        requireNative()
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
    fun initialTabSetsConversationWallpaperEntryTabButRestoreWins() {
        requireNative()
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
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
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
        val initialDarkIgnoredOnRestore = ThemeEditorStateController(
            initialDark = true,
            restoreJson = """{"dark":false,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}""",
        )
        try {
            assertFalse(initialDarkIgnoredOnRestore.dark)
        } finally {
            initialDarkIgnoredOnRestore.close()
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
                assertEquals(DEFAULT_JSON, fallback.saveJson())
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
