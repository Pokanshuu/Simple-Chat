package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::settings_backup_state` (registry 31). */
class SettingsBackupStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"message":null,"importReading":false,"archiveSaving":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native backup-state tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndImportReadingLifecycle() {
        requireNative()
        val controller = SettingsBackupStateController()
        try {
            assertNull(controller.message)
            assertFalse(controller.importReading || controller.archiveSaving)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                SettingsBackupStateJson.encodeToString(SettingsBackupStateDto.serializer(), controller.state),
            )
            assertEquals(
                SettingsBackupStateDto(),
                SettingsBackupStateJson.decodeFromString(SettingsBackupStateDto.serializer(), DEFAULT_JSON),
            )

            controller.beginImport()
            assertTrue(controller.importReading)
            assertFalse(controller.archiveSaving)
            assertNull(controller.message)
            assertEquals(
                """{"message":null,"importReading":true,"archiveSaving":false}""",
                controller.saveJson(),
            )
            controller.finishImport()
            assertFalse(controller.importReading)
            assertNull(controller.message)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.beginImport()
            controller.finishImport("Import failed: bad zip")
            assertFalse(controller.importReading)
            assertEquals("Import failed: bad zip", controller.message)
            assertEquals(
                """{"message":"Import failed: bad zip","importReading":false,"archiveSaving":false}""",
                controller.saveJson(),
            )
            // Beginning a new import clears the previous message.
            controller.beginImport()
            assertNull(controller.message)
            assertTrue(controller.importReading)
        } finally {
            controller.close()
        }
    }

    @Test
    fun exportPrepareSaveAndFinishTransitions() {
        requireNative()
        val controller = SettingsBackupStateController()
        try {
            controller.setMessage("old")
            controller.startArchiveSave()
            assertTrue(controller.archiveSaving)
            assertEquals("old", controller.message)

            controller.beginExportPrepare()
            assertFalse(controller.archiveSaving)
            assertNull(controller.message)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.startArchiveSave()
            assertTrue(controller.archiveSaving)
            controller.setMessage("Export complete")
            assertTrue(controller.archiveSaving)
            controller.finishArchiveSave()
            assertFalse(controller.archiveSaving)
            assertEquals("Export complete", controller.message)
            assertEquals(
                """{"message":"Export complete","importReading":false,"archiveSaving":false}""",
                controller.saveJson(),
            )
            // Failure message survives finishArchiveSave.
            controller.setMessage("Export failed: no space")
            controller.startArchiveSave()
            controller.finishArchiveSave()
            assertEquals("Export failed: no space", controller.message)
            assertFalse(controller.archiveSaving)
            assertEquals(controller.state, controller.finishArchiveSave())
        } finally {
            controller.close()
        }
    }

    @Test
    fun messageSetClearAndSourceFlows() {
        requireNative()
        val controller = SettingsBackupStateController()
        try {
            controller.setMessage("Importing…")
            assertEquals("Importing…", controller.message)
            controller.setMessage("Imported 12 conversations")
            assertEquals("Imported 12 conversations", controller.message)
            controller.clearMessage()
            assertNull(controller.message)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.clearMessage())
            // Blank setMessage clears instead of storing empty text.
            controller.setMessage("   ")
            assertNull(controller.message)
            controller.setMessage("Export complete")
            assertEquals("Export complete", controller.message)
        } finally {
            controller.close()
        }
    }

    @Test
    fun flagsIndependentAndResetClosedIdempotent() {
        requireNative()
        val controller = SettingsBackupStateController()
        try {
            controller.beginImport()
            controller.startArchiveSave()
            assertTrue(controller.importReading && controller.archiveSaving)
            controller.finishImport()
            assertFalse(controller.importReading)
            assertTrue(controller.archiveSaving)
            controller.finishArchiveSave()
            assertFalse(controller.archiveSaving)

            controller.beginImport()
            controller.setMessage("boom")
            controller.reset()
            assertFalse(controller.importReading || controller.archiveSaving)
            assertNull(controller.message)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginImport())
            assertNull(controller.finishImport("late"))
            assertNull(controller.beginExportPrepare())
            assertNull(controller.startArchiveSave())
            assertNull(controller.finishArchiveSave())
            assertNull(controller.setMessage("late"))
            assertNull(controller.clearMessage())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = SettingsBackupStateController()
        try {
            controller.beginImport()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"finishImport","error":7}"""))
            assertNull(controller.dispatch("""{"type":"setMessage"}"""))
            assertNull(controller.dispatch("""{"type":"setMessage","message":7}"""))
            assertNull(controller.dispatch("""{"type":"setMessage","message":false}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"finishImport","error":"bad","future":1}""")
            assertFalse(controller.importReading)
            assertEquals("bad", controller.message)
            controller.dispatch("""{"type":"startArchiveSave","future":1}""")
            assertTrue(controller.archiveSaving)
        } finally {
            controller.close()
        }

        val restored = SettingsBackupStateController(
            """{"message":"Export complete","importReading":false,"archiveSaving":false,"future":1}""",
        )
        try {
            assertEquals("Export complete", restored.message)
            assertFalse(restored.importReading || restored.archiveSaving)
        } finally {
            restored.close()
        }
        val cleaned = SettingsBackupStateController(
            """{"message":"   ","importReading":true,"archiveSaving":true}""",
        )
        try {
            assertNull(cleaned.message)
            assertTrue(cleaned.importReading && cleaned.archiveSaving)
        } finally {
            cleaned.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"message":7}""",
            """{"importReading":"yes"}""",
            """{"archiveSaving":1}""",
        )) {
            val fallback = SettingsBackupStateController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = SettingsBackupStateController()
        saved.beginImport()
        saved.finishImport("failed")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SettingsBackupStateController.saver.restore(encoded))
        try {
            assertFalse(roundTrip.importReading)
            assertEquals("failed", roundTrip.message)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsBackupStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SettingsBackupStateController()
        val b = SettingsBackupStateController()
        try {
            a.beginImport()
            b.setMessage("b message")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b message", b.message)
            assertNull(a.beginImport())
        } finally {
            a.close()
            b.close()
        }
    }
}
