package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::wallpaper_edit_state` (registry 37). */
class WallpaperEditStateControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"removed":false,"saving":false,"imageAction":0}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native wallpaper-edit tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultPickRemoveAndActionCounter() {
        requireNative()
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
        requireNative()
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
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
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
                assertEquals(DEFAULT_JSON, fallback.saveJson())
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
