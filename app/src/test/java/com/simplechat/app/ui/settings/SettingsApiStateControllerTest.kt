package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::settings_api_state` (registry 28). */
class SettingsApiStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"testing":false,"testResult":null,"profileError":null,"savingService":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native API-state tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndBeginTestWire() {
        requireNative()
        val controller = SettingsApiStateController()
        try {
            assertFalse(controller.testing || controller.savingService)
            assertNull(controller.testResult)
            assertNull(controller.profileError)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(DEFAULT_JSON, SettingsApiStateJson.encodeToString(SettingsApiStateDto.serializer(), controller.state))
            assertEquals(
                SettingsApiStateDto(),
                SettingsApiStateJson.decodeFromString(SettingsApiStateDto.serializer(), DEFAULT_JSON),
            )

            controller.beginTest()
            assertTrue(controller.testing)
            assertFalse(controller.savingService)
            assertEquals(
                """{"testing":true,"testResult":null,"profileError":null,"savingService":false}""",
                controller.saveJson(),
            )
        } finally {
            controller.close()
        }
    }

    @Test
    fun finishTestSuccessAndFailureWire() {
        requireNative()
        val controller = SettingsApiStateController()
        try {
            controller.beginTest()
            controller.finishTest(result = "Connected · 12 models")
            assertFalse(controller.testing)
            assertEquals("Connected · 12 models", controller.testResult)
            assertNull(controller.profileError)
            assertEquals(
                """{"testing":false,"testResult":"Connected · 12 models","profileError":null,"savingService":false}""",
                controller.saveJson(),
            )
            // Finish without result keeps the previous result (old finally only cleared testing).
            val before = controller.state
            assertEquals(before, controller.finishTest())

            // Next test clears stale result; failure sets profile error, no result.
            controller.beginTest()
            assertTrue(controller.testing)
            assertNull(controller.testResult)
            controller.finishTest(error = "HTTP 401")
            assertFalse(controller.testing)
            assertNull(controller.testResult)
            assertEquals("HTTP 401", controller.profileError)
            assertEquals(
                """{"testing":false,"testResult":null,"profileError":"HTTP 401","savingService":false}""",
                controller.saveJson(),
            )
            // Result and error may both arrive (independent assignments before finally).
            controller.beginTest()
            controller.finishTest(result = "ok", error = "note")
            assertEquals("ok", controller.testResult)
            assertEquals("note", controller.profileError)
            assertFalse(controller.testing)
        } finally {
            controller.close()
        }
    }

    @Test
    fun failProfileAndClearEventsMatchOldAssignments() {
        requireNative()
        val controller = SettingsApiStateController()
        try {
            controller.failProfile("save failed")
            assertEquals("save failed", controller.profileError)
            // beginTest keeps profileError, finish success keeps it as well.
            controller.beginTest()
            assertEquals("save failed", controller.profileError)
            controller.finishTest(result = "ok")
            assertEquals("save failed", controller.profileError)
            assertEquals("ok", controller.testResult)

            controller.clearTestResult()
            assertNull(controller.testResult)
            assertEquals("save failed", controller.profileError)
            controller.clearProfileError()
            assertNull(controller.profileError)

            controller.failProfile("save failed")
            controller.clearFeedback()
            assertNull(controller.profileError)
            assertNull(controller.testResult)
            assertFalse(controller.testing || controller.savingService)
            // Blank error clears the message instead of storing empty text.
            controller.failProfile("   ")
            assertNull(controller.profileError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun savingFlagIsIndependentAndClosedControllerIsIdempotent() {
        requireNative()
        val controller = SettingsApiStateController()
        try {
            controller.setSaving(true)
            assertTrue(controller.savingService)
            assertFalse(controller.testing)
            controller.beginTest()
            controller.finishTest(result = "ok")
            assertEquals("ok", controller.testResult)
            assertTrue(controller.savingService)
            controller.setSaving(false)
            assertFalse(controller.savingService)
            assertEquals("ok", controller.testResult)

            controller.setSaving(true)
            controller.reset()
            assertFalse(controller.savingService || controller.testing)
            assertNull(controller.testResult)
            assertNull(controller.profileError)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginTest())
            assertNull(controller.finishTest(result = "late"))
            assertNull(controller.failProfile("late"))
            assertNull(controller.clearProfileError())
            assertNull(controller.clearTestResult())
            assertNull(controller.clearFeedback())
            assertNull(controller.setSaving(true))
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = SettingsApiStateController()
        try {
            controller.setSaving(true)
            controller.beginTest()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","result":7}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","error":false}"""))
            assertNull(controller.dispatch("""{"type":"failProfile"}"""))
            assertNull(controller.dispatch("""{"type":"setSaving"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; finish still clears testing.
            assertEquals(before, controller.dispatch("""{"type":"setSaving","value":true,"future":1}"""))
            controller.dispatch("""{"type":"finishTest","result":"ok","future":1}""")
            assertFalse(controller.testing)
            assertEquals("ok", controller.testResult)
            assertTrue(controller.savingService)
        } finally {
            controller.close()
        }

        val restored = SettingsApiStateController(
            """{"testing":true,"testResult":"  ","profileError":"boom","savingService":true,"future":1}""",
        )
        try {
            assertTrue(restored.testing && restored.savingService)
            assertNull(restored.testResult)
            assertEquals("boom", restored.profileError)
            restored.finishTest(result = "ok")
            assertEquals("ok", restored.testResult)
            assertEquals("boom", restored.profileError)
        } finally {
            restored.close()
        }
        for (bad in listOf(
            "",
            "[]",
            "{not json",
            """{"testing":"yes"}""",
            """{"testResult":7}""",
            """{"savingService":1}""",
        )) {
            val fallback = SettingsApiStateController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = SettingsApiStateController()
        saved.setSaving(true)
        saved.beginTest()
        saved.finishTest(result = "ok")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SettingsApiStateController.saver.restore(encoded))
        try {
            assertEquals("ok", roundTrip.testResult)
            assertTrue(roundTrip.savingService)
            assertFalse(roundTrip.testing)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsApiStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SettingsApiStateController()
        val b = SettingsApiStateController()
        try {
            a.beginTest()
            b.failProfile("b error")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b error", b.profileError)
            assertNull(a.beginTest())
        } finally {
            a.close()
            b.close()
        }
    }
}
