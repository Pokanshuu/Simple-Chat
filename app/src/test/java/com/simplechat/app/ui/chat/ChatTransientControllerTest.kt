package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + lifecycle for chat transient targets/feedback (formerly
 * Rust `chat_ui::chat_transients`, registry 32). Ports all 5 former Rust tests
 * plus the former JNI-backed controller tests (Saver, restore, closed flag,
 * independent controllers, strict events).
 */
class ChatTransientControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":false}"""
        const val PICKING_JSON =
            """{"referencePickerOwner":"conv-1","exportHint":null,"wallpaperEditorOpen":false}"""
        const val HINT_JSON =
            """{"referencePickerOwner":null,"exportHint":"Export complete","wallpaperEditorOpen":false}"""
        const val WALLPAPER_JSON =
            """{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":true}"""
    }

    private fun json(state: ChatTransientsStateDto): String =
        ChatTransientsJson.encodeToString(ChatTransientsStateDto.serializer(), state)

    private fun apply(state: ChatTransientsStateDto, eventJson: String): ChatTransientsStateDto {
        val event = checkNotNull(ChatTransientsMachine.parseEvent(eventJson)) { "valid event: $eventJson" }
        return ChatTransientsMachine.apply(state, event).also {
            assertTrue("invariants broken by $eventJson: $it", ChatTransientsMachine.invariantsHold(it))
        }
    }

    // ── Rust port: chat_transients.rs (5 tests) ──────────────────────────────

    @Test
    fun defaultAndReferencePickerOwnerLifecycle() {
        val state = ChatTransientsStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(ChatTransientsMachine.invariantsHold(state))

        val picking = apply(state, """{"type":"beginReferencePick","owner":"conv-1"}""")
        assertEquals(PICKING_JSON, json(picking))
        assertEquals("conv-1", picking.referencePickerOwner)
        // Beginning another pick replaces the owner.
        val replaced = apply(picking, """{"type":"beginReferencePick","owner":"conv-2"}""")
        assertEquals("conv-2", replaced.referencePickerOwner)
        val finished = apply(replaced, """{"type":"finishReferencePick"}""")
        assertEquals(DEFAULT_JSON, json(finished))
        assertEquals(finished, apply(finished, """{"type":"finishReferencePick"}"""))
        // Blank owner clears; no stale owner remains.
        val blank = apply(picking, """{"type":"beginReferencePick","owner":"   "}""")
        assertEquals(DEFAULT_JSON, json(blank))
    }

    @Test
    fun exportHintSetReplaceClearAndBlank() {
        val state = ChatTransientsStateDto()
        val done = apply(state, """{"type":"showExportHint","message":"Export complete"}""")
        assertEquals(HINT_JSON, json(done))
        val replaced = apply(done, """{"type":"showExportHint","message":"Export failed: no space"}""")
        assertEquals("Export failed: no space", replaced.exportHint)
        val cleared = apply(replaced, """{"type":"clearExportHint"}""")
        assertEquals(DEFAULT_JSON, json(cleared))
        assertEquals(cleared, apply(cleared, """{"type":"clearExportHint"}"""))
        // Blank message clears instead of storing empty text.
        val blank = apply(done, """{"type":"showExportHint","message":"  "}""")
        assertNull(blank.exportHint)
        // Starting another export clears the hint; other fields untouched.
        val pickingDone = apply(
            apply(state, """{"type":"beginReferencePick","owner":"c1"}"""),
            """{"type":"showExportHint","message":"Export complete"}""",
        )
        val restartExport = apply(pickingDone, """{"type":"clearExportHint"}""")
        assertEquals("c1", restartExport.referencePickerOwner)
        assertNull(restartExport.exportHint)
    }

    @Test
    fun wallpaperEditorVisibilityIsIndependentAndIdempotent() {
        val opened = apply(ChatTransientsStateDto(), """{"type":"openWallpaperEditor"}""")
        assertEquals(WALLPAPER_JSON, json(opened))
        // Other events leave wallpaper visibility alone.
        val withHint = apply(opened, """{"type":"showExportHint","message":"ok"}""")
        assertTrue(withHint.wallpaperEditorOpen)
        val withPick = apply(withHint, """{"type":"beginReferencePick","owner":"c1"}""")
        assertTrue(withPick.wallpaperEditorOpen)
        val closed = apply(withPick, """{"type":"closeWallpaperEditor"}""")
        assertFalse(closed.wallpaperEditorOpen)
        assertEquals("c1", closed.referencePickerOwner)
        assertEquals("ok", closed.exportHint)
        assertEquals(closed, apply(closed, """{"type":"closeWallpaperEditor"}"""))
        assertEquals(opened, apply(opened, """{"type":"openWallpaperEditor"}"""))
    }

    @Test
    fun malformedEventsAndResetCloseAreSafe() {
        var state = apply(ChatTransientsStateDto(), """{"type":"openWallpaperEditor"}""")
        state = apply(state, """{"type":"beginReferencePick","owner":"c1"}""")
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"beginReferencePick"}""",
            """{"type":"beginReferencePick","owner":7}""",
            """{"type":"beginReferencePick","owner":null}""",
            """{"type":"showExportHint"}""",
            """{"type":"showExportHint","message":false}""",
            """[]""",
            """null""",
        )) {
            assertNull("should reject $bad", ChatTransientsMachine.parseEvent(bad))
        }
        // Unknown fields on valid events are ignored; events still apply.
        val hinted = apply(state, """{"type":"showExportHint","message":"done","future":1}""")
        assertEquals("done", hinted.exportHint)
        val finished = apply(hinted, """{"type":"finishReferencePick","future":1}""")
        assertNull(finished.referencePickerOwner)
        assertTrue(finished.wallpaperEditorOpen)

        var dirty = apply(finished, """{"type":"beginReferencePick","owner":"c2"}""")
        dirty = apply(dirty, """{"type":"showExportHint","message":"err"}""")
        for (kind in listOf("reset", "close")) {
            val cleared = apply(dirty, """{"type":"$kind"}""")
            assertEquals(ChatTransientsStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun restoreCleansBlanksAndRejectsBadShapes() {
        assertEquals(ChatTransientsStateDto(), ChatTransientsMachine.restore("  "))
        assertEquals(ChatTransientsStateDto(), ChatTransientsMachine.restore("{}"))
        assertEquals(ChatTransientsStateDto(), ChatTransientsMachine.restore(DEFAULT_JSON))
        for (bad in listOf(
            "[]",
            "not json",
            """{"referencePickerOwner":7}""",
            """{"exportHint":false}""",
            """{"wallpaperEditorOpen":"yes"}""",
            """{"wallpaperEditorOpen":1}""",
            """{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":null}""",
        )) {
            assertEquals("bad restore $bad", ChatTransientsStateDto(), ChatTransientsMachine.restore(bad))
        }
        val cleaned = ChatTransientsMachine.restore(
            """{"referencePickerOwner":"  ","exportHint":"  ","wallpaperEditorOpen":true,"future":1}""",
        )
        assertEquals(WALLPAPER_JSON, json(cleaned))
        val restored = ChatTransientsMachine.restore(
            """{"referencePickerOwner":"c9","exportHint":"Export complete","wallpaperEditorOpen":false}""",
        )
        assertEquals("c9", restored.referencePickerOwner)
        assertEquals("Export complete", restored.exportHint)
        assertFalse(restored.wallpaperEditorOpen)
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun controllerDefaultAndReferencePickerOwnerLifecycle() {
        val controller = ChatTransientController()
        try {
            assertNull(controller.referencePickerOwner)
            assertNull(controller.exportHint)
            assertFalse(controller.wallpaperEditorOpen)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(DEFAULT_JSON, json(controller.state))

            controller.beginReferencePick("conv-1")
            assertEquals("conv-1", controller.referencePickerOwner)
            assertEquals(PICKING_JSON, controller.saveJson())
            controller.beginReferencePick("conv-2")
            assertEquals("conv-2", controller.referencePickerOwner)
            controller.finishReferencePick()
            assertNull(controller.referencePickerOwner)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.finishReferencePick())
            controller.beginReferencePick("   ")
            assertNull(controller.referencePickerOwner)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerExportHintSetReplaceClearAndBlank() {
        val controller = ChatTransientController()
        try {
            controller.showExportHint("Export complete")
            assertEquals("Export complete", controller.exportHint)
            assertEquals(HINT_JSON, controller.saveJson())
            controller.showExportHint("Export failed: no space")
            assertEquals("Export failed: no space", controller.exportHint)
            controller.clearExportHint()
            assertNull(controller.exportHint)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.clearExportHint())
            // Blank message clears instead of storing empty text.
            controller.showExportHint("   ")
            assertNull(controller.exportHint)
            controller.showExportHint("Export complete")
            controller.beginReferencePick("c1")
            assertEquals("c1", controller.referencePickerOwner)
            assertEquals("Export complete", controller.exportHint)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerWallpaperEditorVisibilityIsIndependentAndIdempotent() {
        val controller = ChatTransientController()
        try {
            controller.openWallpaperEditor()
            assertTrue(controller.wallpaperEditorOpen)
            assertEquals(WALLPAPER_JSON, controller.saveJson())
            assertEquals(controller.state, controller.openWallpaperEditor())
            controller.showExportHint("ok")
            controller.beginReferencePick("c1")
            assertTrue(controller.wallpaperEditorOpen)
            controller.closeWallpaperEditor()
            assertFalse(controller.wallpaperEditorOpen)
            assertEquals("c1", controller.referencePickerOwner)
            assertEquals("ok", controller.exportHint)
            assertEquals(controller.state, controller.closeWallpaperEditor())
            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.openWallpaperEditor())
            assertNull(controller.closeWallpaperEditor())
            assertNull(controller.beginReferencePick("late"))
            assertNull(controller.finishReferencePick())
            assertNull(controller.showExportHint("late"))
            assertNull(controller.clearExportHint())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
            // closed flag is set via dispatch too / remains closed.
            assertNull(controller.dispatch("""{"type":"openWallpaperEditor"}"""))
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerInvalidEventsRestoreSaverAndIndependentControllers() {
        val controller = ChatTransientController()
        try {
            controller.openWallpaperEditor()
            controller.beginReferencePick("c1")
            val before = controller.state
            for (bad in listOf(
                "not json",
                "",
                "[]",
                "null",
                """{"type":"unknown"}""",
                """{"type":"beginReferencePick"}""",
                """{"type":"beginReferencePick","owner":7}""",
                """{"type":"beginReferencePick","owner":null}""",
                """{"type":"showExportHint"}""",
                """{"type":"showExportHint","message":false}""",
            )) {
                assertNull("should reject <$bad>", controller.dispatch(bad))
                assertEquals(before, controller.state)
            }
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"showExportHint","message":"done","future":1}""")
            assertEquals("done", controller.exportHint)
            controller.dispatch("""{"type":"finishReferencePick","future":1}""")
            assertNull(controller.referencePickerOwner)
            assertTrue(controller.wallpaperEditorOpen)

            controller.beginReferencePick("c2")
            controller.showExportHint("keep me")
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())
        } finally {
            controller.close()
        }

        val restored = ChatTransientController(
            """{"referencePickerOwner":"c9","exportHint":"Export complete","wallpaperEditorOpen":true,"future":1}""",
        )
        try {
            assertEquals("c9", restored.referencePickerOwner)
            assertEquals("Export complete", restored.exportHint)
            assertTrue(restored.wallpaperEditorOpen)
        } finally {
            restored.close()
        }
        val cleaned = ChatTransientController(
            """{"referencePickerOwner":"  ","exportHint":"  ","wallpaperEditorOpen":true}""",
        )
        try {
            assertNull(cleaned.referencePickerOwner)
            assertNull(cleaned.exportHint)
            assertTrue(cleaned.wallpaperEditorOpen)
        } finally {
            cleaned.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"referencePickerOwner":7}""",
            """{"exportHint":false}""",
            """{"wallpaperEditorOpen":"yes"}""",
            """{"wallpaperEditorOpen":1}""",
        )) {
            val fallback = ChatTransientController(bad)
            try {
                assertEquals("bad restore <$bad>", DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = ChatTransientController()
        saved.beginReferencePick("conv-7")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(ChatTransientController.saver.restore(encoded))
        try {
            assertEquals("conv-7", roundTrip.referencePickerOwner)
            assertFalse(roundTrip.wallpaperEditorOpen)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatTransientController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ChatTransientController()
        val b = ChatTransientController()
        try {
            a.openWallpaperEditor()
            b.showExportHint("b hint")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b hint", b.exportHint)
            assertNull(a.openWallpaperEditor())
        } finally {
            a.close()
            b.close()
        }
    }
}
