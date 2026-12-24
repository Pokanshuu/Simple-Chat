package com.simplechat.app.ui.common

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::row_menu_state` (registry 39). */
class RowMenuStateControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"openTarget":null}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native row-menu tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultOpenReplaceCloseAndIsOpen() {
        requireNative()
        val controller = RowMenuStateController()
        try {
            assertNull(controller.openTarget)
            assertFalse(controller.isOpen("favorite:1"))
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                RowMenuStateJson.encodeToString(RowMenuStateDto.serializer(), controller.state),
            )
            assertEquals(
                RowMenuStateDto(),
                RowMenuStateJson.decodeFromString(RowMenuStateDto.serializer(), DEFAULT_JSON),
            )

            controller.open("favorite:1")
            assertEquals("favorite:1", controller.openTarget)
            assertTrue(controller.isOpen("favorite:1"))
            assertFalse(controller.isOpen("favorite:2"))
            assertFalse(controller.isOpen(""))
            assertFalse(controller.isOpen("   "))
            assertEquals("""{"openTarget":"favorite:1"}""", controller.saveJson())

            // Opening another row replaces the previous target (one menu page-wide).
            controller.open("folder:f1")
            assertFalse(controller.isOpen("favorite:1"))
            assertTrue(controller.isOpen("folder:f1"))
            assertEquals("folder:f1", controller.openTarget)
            assertEquals(controller.state, controller.open("folder:f1"))

            controller.dismiss()
            assertNull(controller.openTarget)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.dismiss())
            // Blank targets open nothing.
            for (blank in listOf("", "   ", "\t")) {
                controller.open("favorite:1")
                controller.open(blank)
                assertNull(controller.openTarget)
                assertEquals(DEFAULT_JSON, controller.saveJson())
            }
        } finally {
            controller.close()
        }
    }

    @Test
    fun keysAreStoredVerbatimAndRestoreCleansBlanks() {
        requireNative()
        val controller = RowMenuStateController()
        try {
            controller.open("history:conv-abc")
            assertTrue(controller.isOpen("history:conv-abc"))
            controller.open(" favorite:1 ")
            assertEquals(" favorite:1 ", controller.openTarget)
            assertFalse(controller.isOpen("favorite:1"))
            assertTrue(controller.isOpen(" favorite:1 "))
        } finally {
            controller.close()
        }
        val cleaned = RowMenuStateController("""{"openTarget":"   ","future":1}""")
        try {
            assertNull(cleaned.openTarget)
            assertEquals(DEFAULT_JSON, cleaned.saveJson())
        } finally {
            cleaned.close()
        }
        val restored = RowMenuStateController("""{"openTarget":"folder:abc","future":1}""")
        try {
            assertTrue(restored.isOpen("folder:abc"))
            assertEquals("""{"openTarget":"folder:abc"}""", restored.saveJson())
        } finally {
            restored.close()
        }
    }

    @Test
    fun invalidEventsSaverIndependentHandlesAndClosedController() {
        requireNative()
        val controller = RowMenuStateController()
        try {
            controller.open("favorite:9")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"open"}"""))
            assertNull(controller.dispatch("""{"type":"open","target":7}"""))
            assertNull(controller.dispatch("""{"type":"open","target":null}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"open","target":"folder:2","future":1}""")
            assertTrue(controller.isOpen("folder:2"))
            controller.dispatch("""{"type":"close","future":1}""")
            assertNull(controller.openTarget)
            controller.open("favorite:3")
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())
        } finally {
            controller.close()
        }

        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"openTarget":7}""",
            """{"openTarget":false}""",
            """{"openTarget":[]}""",
        )) {
            val fallback = RowMenuStateController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = RowMenuStateController()
        saved.open("favorite:7")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(RowMenuStateController.saver.restore(encoded))
        try {
            assertTrue(roundTrip.isOpen("favorite:7"))
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(RowMenuStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = RowMenuStateController()
        val b = RowMenuStateController()
        try {
            a.open("favorite:a")
            b.open("favorite:b")
            assertTrue(a.isOpen("favorite:a"))
            assertTrue(b.isOpen("favorite:b"))
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertFalse(a.isOpen("favorite:a"))
            assertTrue(b.isOpen("favorite:b"))
            assertNull(a.open("favorite:late"))
            assertNull(a.dismiss())
            assertNull(a.reset())
            assertEquals(DEFAULT_JSON, a.saveJson())
        } finally {
            a.close()
            b.close()
        }
    }
}
