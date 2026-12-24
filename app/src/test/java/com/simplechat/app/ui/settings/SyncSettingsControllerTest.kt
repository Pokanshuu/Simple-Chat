package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::sync_settings` (registry 26). */
class SyncSettingsControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"editing":null,"confirmClear":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native sync-sheet tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndFieldEditorsMatchRustWire() {
        requireNative()
        val controller = SyncSettingsController()
        try {
            assertNull(controller.editing)
            assertFalse(controller.confirmClear)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(DEFAULT_JSON, SyncSettingsJson.encodeToString(SyncSettingsStateDto.serializer(), controller.state))

            for (field in SyncField.entries) {
                controller.editField(field)
                assertEquals(field, controller.editing)
                assertFalse(controller.confirmClear)
                assertEquals(
                    """{"editing":"${field.wire}","confirmClear":false}""",
                    controller.saveJson(),
                )
            }
            controller.closeField()
            assertNull(controller.editing)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.closeField()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun editingFieldsReplaceEachOther() {
        requireNative()
        val controller = SyncSettingsController()
        try {
            controller.editField(SyncField.Server)
            controller.editField(SyncField.Root)
            assertEquals(SyncField.Root, controller.editing)
            assertEquals("""{"editing":"root","confirmClear":false}""", controller.saveJson())
            controller.closeField()
            assertNull(controller.editing)
        } finally {
            controller.close()
        }
    }

    @Test
    fun clearConfirmationIsExclusiveWithFieldEditing() {
        requireNative()
        val controller = SyncSettingsController()
        try {
            controller.editField(SyncField.Username)
            controller.requestClear()
            assertNull(controller.editing)
            assertTrue(controller.confirmClear)
            assertEquals("""{"editing":null,"confirmClear":true}""", controller.saveJson())
            // Requesting clear again is idempotent.
            assertEquals(controller.state, controller.requestClear())
            controller.dismissClear()
            assertFalse(controller.confirmClear)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.dismissClear())

            // Editing while confirm is open closes the confirmation.
            controller.requestClear()
            controller.editField(SyncField.Password)
            assertEquals(SyncField.Password, controller.editing)
            assertFalse(controller.confirmClear)
            controller.closeField()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndClosedControllerAreIdempotent() {
        requireNative()
        val controller = SyncSettingsController()
        try {
            controller.requestClear()
            controller.reset()
            assertNull(controller.editing)
            assertFalse(controller.confirmClear)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.reset()
            controller.editField(SyncField.Password)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.editing)
            assertNull(controller.editField(SyncField.Server))
            assertNull(controller.closeField())
            assertNull(controller.requestClear())
            assertNull(controller.dismissClear())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = SyncSettingsController()
        try {
            controller.editField(SyncField.Server)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"editField"}"""))
            assertNull(controller.dispatch("""{"type":"editField","field":"token"}"""))
            assertNull(controller.dispatch("""{"type":"editField","field":7}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; an idle no-op keeps state.
            assertEquals(before, controller.dispatch("""{"type":"dismissClear","future":1}"""))
            // closeField still applies its normal effect with an extra field present.
            controller.dispatch("""{"type":"closeField","future":1}""")
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }

        val restored = SyncSettingsController(
            """{"editing":"root","confirmClear":false,"future":1}""",
        )
        try {
            assertEquals(SyncField.Root, restored.editing)
            assertFalse(restored.confirmClear)
            assertEquals("""{"editing":"root","confirmClear":false}""", restored.saveJson())
        } finally {
            restored.close()
        }
        // Conflicting snapshot keeps only the clear-confirmation target.
        val conflict = SyncSettingsController("""{"editing":"password","confirmClear":true}""")
        try {
            assertNull(conflict.editing)
            assertTrue(conflict.confirmClear)
            assertEquals("""{"editing":null,"confirmClear":true}""", conflict.saveJson())
        } finally {
            conflict.close()
        }
        for (bad in listOf("", "[]", "{not json", """{"editing":"token"}""", """{"confirmClear":1}""")) {
            val fallback = SyncSettingsController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = SyncSettingsController()
        saved.editField(SyncField.Password)
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SyncSettingsController.saver.restore(encoded))
        try {
            assertEquals(SyncField.Password, roundTrip.editing)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SyncSettingsController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SyncSettingsController()
        val b = SyncSettingsController()
        try {
            a.editField(SyncField.Server)
            b.requestClear()
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.confirmClear)
            assertNull(a.editField(SyncField.Root))
        } finally {
            a.close()
            b.close()
        }
    }
}
