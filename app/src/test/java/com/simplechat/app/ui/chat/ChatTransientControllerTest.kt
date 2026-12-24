package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::chat_transients` (registry 32). */
class ChatTransientControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native chat transient tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndReferencePickerOwnerLifecycle() {
        requireNative()
        val controller = ChatTransientController()
        try {
            assertNull(controller.referencePickerOwner)
            assertNull(controller.exportHint)
            assertFalse(controller.wallpaperEditorOpen)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                ChatTransientsJson.encodeToString(ChatTransientsStateDto.serializer(), controller.state),
            )
            assertEquals(
                ChatTransientsStateDto(),
                ChatTransientsJson.decodeFromString(ChatTransientsStateDto.serializer(), DEFAULT_JSON),
            )

            controller.beginReferencePick("conv-1")
            assertEquals("conv-1", controller.referencePickerOwner)
            assertEquals(
                """{"referencePickerOwner":"conv-1","exportHint":null,"wallpaperEditorOpen":false}""",
                controller.saveJson(),
            )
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
    fun exportHintSetReplaceClearAndBlank() {
        requireNative()
        val controller = ChatTransientController()
        try {
            controller.showExportHint("Export complete")
            assertEquals("Export complete", controller.exportHint)
            assertEquals(
                """{"referencePickerOwner":null,"exportHint":"Export complete","wallpaperEditorOpen":false}""",
                controller.saveJson(),
            )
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
            assertTrue(controller.exportHint == "Export complete")
        } finally {
            controller.close()
        }
    }

    @Test
    fun wallpaperEditorVisibilityIsIndependentAndIdempotent() {
        requireNative()
        val controller = ChatTransientController()
        try {
            controller.openWallpaperEditor()
            assertTrue(controller.wallpaperEditorOpen)
            assertEquals(
                """{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":true}""",
                controller.saveJson(),
            )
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
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = ChatTransientController()
        try {
            controller.openWallpaperEditor()
            controller.beginReferencePick("c1")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"beginReferencePick"}"""))
            assertNull(controller.dispatch("""{"type":"beginReferencePick","owner":7}"""))
            assertNull(controller.dispatch("""{"type":"showExportHint"}"""))
            assertNull(controller.dispatch("""{"type":"showExportHint","message":false}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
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
        )) {
            val fallback = ChatTransientController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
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
