package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + lifecycle for Rust `chat_ui::settings_dialogs`
 * (registry 24). Profile/preset resolution and staged share assets stay in
 * Compose; this controller owns selection only.
 */
class SettingsDialogsControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"dialog":null}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native settings-dialog tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultWireAndSimpleTargetsMatchRust() {
        requireNative()
        val controller = SettingsDialogsController()
        try {
            assertNull(controller.dialog)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(DEFAULT_JSON, SettingsDialogsJson.encodeToString(SettingsDialogsStateDto.serializer(), controller.state))
            assertNull(SettingsDialogsJson.decodeFromString(SettingsDialogsStateDto.serializer(), DEFAULT_JSON).dialog)

            for ((kind, action) in listOf(
                "provider" to controller::showProvider,
                "baseUrl" to controller::showBaseUrl,
                "model" to controller::showModel,
                "modelManual" to controller::showModelManual,
                "modelCapabilities" to controller::showModelCapabilities,
                "apiKey" to controller::showApiKey,
                "deleteAll" to controller::showDeleteAll,
                "deepSeekShareLink" to controller::showDeepSeekShareLink,
                "importMode" to controller::showImportMode,
                "apiStyle" to controller::showApiStyle,
                "location" to controller::showLocation,
            )) {
                action()
                assertEquals(kind, controller.dialog?.kind)
                assertEquals("""{"dialog":{"kind":"$kind"}}""", controller.saveJson())
            }
            controller.dismiss()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun profileNameRenameCopyNewDeleteAndSwitchTargets() {
        requireNative()
        val controller = SettingsDialogsController()
        try {
            controller.showApiProfileName("p1")
            assertEquals("apiProfileName", controller.dialog?.kind)
            assertEquals("p1", controller.dialog?.profileId)
            assertFalse(controller.dialog?.copyCurrent ?: true)
            assertEquals(
                """{"dialog":{"kind":"apiProfileName","profileId":"p1","copyCurrent":false}}""",
                controller.saveJson(),
            )
            // Updating the dialog replaces the previous target.
            controller.showApiProfileName(null, copyCurrent = true)
            assertNull(controller.dialog?.profileId)
            assertTrue(controller.dialog?.copyCurrent == true)
            assertEquals(
                """{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}""",
                controller.saveJson(),
            )
            // Blank optional id normalizes to null in Rust.
            controller.showApiProfileName("   ", copyCurrent = false)
            assertNull(controller.dialog?.profileId)
            assertEquals("apiProfileName", controller.dialog?.kind)
            assertNotNull(controller.state)

            controller.showDeleteApiProfile("p2")
            assertEquals("deleteApiProfile", controller.dialog?.kind)
            assertEquals("p2", controller.dialog?.profileId)
            assertEquals("""{"dialog":{"kind":"deleteApiProfile","profileId":"p2"}}""", controller.saveJson())
            // Blank required id drops the target instead of showing a stale dialog.
            controller.showDeleteApiProfile("  ")
            assertNull(controller.dialog)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun capabilityPresetAndSharePreviewKeepFields() {
        requireNative()
        val controller = SettingsDialogsController()
        try {
            controller.showModelCapability("VISION")
            assertEquals("modelCapability", controller.dialog?.kind)
            assertEquals("VISION", controller.dialog?.field)
            assertEquals("""{"dialog":{"kind":"modelCapability","field":"VISION"}}""", controller.saveJson())

            controller.showPresetEditor(null)
            assertEquals("presetEditor", controller.dialog?.kind)
            assertNull(controller.dialog?.presetId)
            assertEquals("""{"dialog":{"kind":"presetEditor","presetId":null}}""", controller.saveJson())
            controller.showPresetEditor("pr1")
            assertEquals("pr1", controller.dialog?.presetId)

            controller.showDeletePreset("pr2")
            assertEquals("deletePreset", controller.dialog?.kind)
            assertEquals("pr2", controller.dialog?.presetId)
            controller.showDeletePreset(" ")
            assertNull(controller.dialog)

            controller.showDeepSeekSharePreview("/tmp/deepseek-share-1.json")
            assertEquals("deepSeekSharePreview", controller.dialog?.kind)
            assertEquals("/tmp/deepseek-share-1.json", controller.dialog?.filePath)
            assertEquals(
                """{"dialog":{"kind":"deepSeekSharePreview","filePath":"/tmp/deepseek-share-1.json"}}""",
                controller.saveJson(),
            )
            controller.showDeepSeekSharePreview("  ")
            assertNull(controller.dialog)
        } finally {
            controller.close()
        }
    }

    @Test
    fun dismissResetAndClosedControllerAreIdempotent() {
        requireNative()
        val controller = SettingsDialogsController()
        try {
            controller.showApiKey()
            controller.dismiss()
            assertNull(controller.dialog)
            controller.dismiss()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.showDeleteAll()
            controller.reset()
            assertNull(controller.dialog)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.dialog)
            assertNull(controller.showProvider())
            assertNull(controller.dismiss())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun malformedEventsRestoreAndSaverBehaveSafely() {
        requireNative()
        val controller = SettingsDialogsController()
        try {
            controller.showImportMode()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"open","dialog":{"kind":"nowhere"}}"""))
            assertNull(controller.dispatch("""{"type":"open","dialog":{"kind":"deletePreset"}}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            assertEquals("""{"dialog":{"kind":"importMode"}}""", controller.saveJson())
        } finally {
            controller.close()
        }

        val restored = SettingsDialogsController(
            """{"dialog":{"kind":"apiProfileName","profileId":"   ","copyCurrent":true},"future":1}""",
        )
        try {
            assertEquals("apiProfileName", restored.dialog?.kind)
            assertNull(restored.dialog?.profileId)
            assertEquals(true, restored.dialog?.copyCurrent)
            assertEquals(
                """{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}""",
                restored.saveJson(),
            )
        } finally {
            restored.close()
        }
        for (bad in listOf("", "[]", "{not json", """{"dialog":{"kind":"nowhere"}}""")) {
            val fallback = SettingsDialogsController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = SettingsDialogsController()
        saved.showDeletePreset("pr9")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SettingsDialogsController.saver.restore(encoded))
        try {
            assertEquals("deletePreset", roundTrip.dialog?.kind)
            assertEquals("pr9", roundTrip.dialog?.presetId)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsDialogsController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SettingsDialogsController()
        val b = SettingsDialogsController()
        try {
            a.showModel()
            b.showLocation()
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("location", b.dialog?.kind)
            assertNull(a.showProvider())
        } finally {
            a.close()
            b.close()
        }
    }
}
