package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::message_share_tools` (registry 33). */
class MessageShareToolsControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"busy":false,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native share-tools tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndExportBusyHintLifecycle() {
        requireNative()
        val controller = MessageShareToolsController()
        try {
            assertFalse(controller.busy || controller.preview || controller.generatedWallpaper || controller.hideBranding)
            assertNull(controller.hint)
            assertNull(controller.personalizedChoice)
            assertEquals(ShareImageMode.LONG, controller.imageMode)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                MessageShareToolsJson.encodeToString(MessageShareToolsStateDto.serializer(), controller.state),
            )
            assertEquals(
                MessageShareToolsStateDto(),
                MessageShareToolsJson.decodeFromString(MessageShareToolsStateDto.serializer(), DEFAULT_JSON),
            )

            controller.beginExport()
            assertTrue(controller.busy)
            assertNull(controller.hint)
            assertEquals(
                """{"busy":true,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}""",
                controller.saveJson(),
            )
            controller.setHint("Saved")
            assertEquals("Saved", controller.hint)
            assertTrue(controller.busy)
            controller.finishExport()
            assertFalse(controller.busy)
            assertEquals("Saved", controller.hint)
            assertEquals(
                """{"busy":false,"hint":"Saved","preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}""",
                controller.saveJson(),
            )
            // Starting another export clears the previous hint.
            controller.beginExport()
            assertTrue(controller.busy)
            assertNull(controller.hint)
            controller.setHint("Share failed: no space")
            controller.finishExport()
            assertEquals("Share failed: no space", controller.hint)
            assertFalse(controller.busy)
            // Blank hint clears instead of storing empty text.
            controller.setHint("   ")
            assertNull(controller.hint)
        } finally {
            controller.close()
        }
    }

    @Test
    fun previewAndWallpaperFlagAreAtomicAndCloseKeepsOtherFields() {
        requireNative()
        val controller = MessageShareToolsController()
        try {
            controller.beginExport()
            controller.setHint("Saved")
            controller.showPreview(generatedWallpaper = true)
            assertTrue(controller.preview && controller.generatedWallpaper)
            assertEquals("Saved", controller.hint)
            // Showing a preview without wallpaper clears the previous flag.
            controller.showPreview(generatedWallpaper = false)
            assertTrue(controller.preview)
            assertFalse(controller.generatedWallpaper)
            // Repeated show is idempotent.
            assertEquals(controller.state, controller.showPreview(generatedWallpaper = false))
            controller.showPreview(generatedWallpaper = true)
            controller.closePreview()
            assertFalse(controller.preview)
            assertTrue(controller.generatedWallpaper)
            assertEquals("Saved", controller.hint)
            assertEquals(controller.state, controller.closePreview())
        } finally {
            controller.close()
        }
    }

    @Test
    fun imageOptionsToggleIndependentlyAndClosedControllerRejects() {
        requireNative()
        val controller = MessageShareToolsController()
        try {
            controller.setImageMode(ShareImageMode.PAGES)
            assertEquals(ShareImageMode.PAGES, controller.imageMode)
            controller.setHideBranding(true)
            assertTrue(controller.hideBranding)
            assertEquals(ShareImageMode.PAGES, controller.imageMode)
            controller.setPersonalizedChoice(true)
            assertEquals(true, controller.personalizedChoice)
            controller.setPersonalizedChoice(false)
            assertEquals(false, controller.personalizedChoice)
            controller.setPersonalizedChoice(null)
            assertNull(controller.personalizedChoice)
            controller.setImageMode(ShareImageMode.LONG)
            assertEquals(ShareImageMode.LONG, controller.imageMode)
            // Unknown fields on valid events are ignored; events still apply.
            controller.setHideBranding(false)
            assertFalse(controller.hideBranding)

            controller.setImageMode(ShareImageMode.PAGES)
            controller.setHideBranding(true)
            controller.setPersonalizedChoice(false)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginExport())
            assertNull(controller.finishExport())
            assertNull(controller.setHint("late"))
            assertNull(controller.showPreview(true))
            assertNull(controller.closePreview())
            assertNull(controller.setImageMode(ShareImageMode.PAGES))
            assertNull(controller.setHideBranding(true))
            assertNull(controller.setPersonalizedChoice(true))
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = MessageShareToolsController()
        try {
            controller.beginExport()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"setHint"}"""))
            assertNull(controller.dispatch("""{"type":"setHint","message":7}"""))
            assertNull(controller.dispatch("""{"type":"showPreview"}"""))
            assertNull(controller.dispatch("""{"type":"showPreview","generatedWallpaper":"yes"}"""))
            assertNull(controller.dispatch("""{"type":"setImageMode"}"""))
            assertNull(controller.dispatch("""{"type":"setImageMode","mode":"grid"}"""))
            assertNull(controller.dispatch("""{"type":"setHideBranding"}"""))
            assertNull(controller.dispatch("""{"type":"setPersonalizedChoice","value":"yes"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"setHint","message":"Saved","future":1}""")
            assertEquals("Saved", controller.hint)
            assertTrue(controller.busy)
        } finally {
            controller.close()
        }

        val restored = MessageShareToolsController(
            """{"busy":true,"hint":"Saved","preview":false,"generatedWallpaper":true,"imageMode":"pages","hideBranding":true,"personalizedChoice":true,"future":1}""",
        )
        try {
            assertTrue(restored.busy && restored.generatedWallpaper && restored.hideBranding)
            assertFalse(restored.preview)
            assertEquals("Saved", restored.hint)
            assertEquals(ShareImageMode.PAGES, restored.imageMode)
            assertEquals(true, restored.personalizedChoice)
        } finally {
            restored.close()
        }
        val cleaned = MessageShareToolsController(
            """{"busy":false,"hint":"   ","preview":true,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":false}""",
        )
        try {
            assertNull(cleaned.hint)
            assertTrue(cleaned.preview)
            assertEquals(false, cleaned.personalizedChoice)
        } finally {
            cleaned.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"busy":"yes"}""",
            """{"hint":7}""",
            """{"imageMode":"grid"}""",
            """{"personalizedChoice":"yes"}""",
            """{"preview":1}""",
        )) {
            val fallback = MessageShareToolsController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = MessageShareToolsController()
        saved.setImageMode(ShareImageMode.PAGES)
        saved.setHideBranding(true)
        saved.setPersonalizedChoice(false)
        saved.showPreview(generatedWallpaper = true)
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(MessageShareToolsController.saver.restore(encoded))
        try {
            assertEquals(ShareImageMode.PAGES, roundTrip.imageMode)
            assertTrue(roundTrip.hideBranding && roundTrip.preview && roundTrip.generatedWallpaper)
            assertEquals(false, roundTrip.personalizedChoice)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(MessageShareToolsController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = MessageShareToolsController()
        val b = MessageShareToolsController()
        try {
            a.beginExport()
            b.setHideBranding(true)
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.hideBranding)
            assertNull(a.beginExport())
        } finally {
            a.close()
            b.close()
        }
    }
}
