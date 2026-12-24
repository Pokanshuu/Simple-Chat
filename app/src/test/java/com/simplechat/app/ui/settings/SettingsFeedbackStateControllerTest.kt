package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::settings_feedback_state` (registry 36). */
class SettingsFeedbackStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"loadingWordsError":null,"speechError":null,"deepLinkKey":"root"}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native settings-feedback tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndLoadingWordsErrorLifecycle() {
        requireNative()
        val controller = SettingsFeedbackStateController()
        try {
            assertNull(controller.loadingWordsError)
            assertNull(controller.speechError)
            assertEquals("root", controller.deepLinkKey)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                SettingsFeedbackStateJson.encodeToString(SettingsFeedbackStateDto.serializer(), controller.state),
            )
            assertEquals(
                SettingsFeedbackStateDto(),
                SettingsFeedbackStateJson.decodeFromString(SettingsFeedbackStateDto.serializer(), DEFAULT_JSON),
            )

            controller.failLoadingWords("Disk full")
            assertEquals("Disk full", controller.loadingWordsError)
            assertTrue(controller.saveJson().contains(""""loadingWordsError":"Disk full""""))
            controller.failLoadingWords("Read failed")
            assertEquals("Read failed", controller.loadingWordsError)
            controller.clearLoadingWordsError()
            assertNull(controller.loadingWordsError)
            assertEquals(controller.state, controller.clearLoadingWordsError())
            // Blank failure clears instead of storing empty text.
            controller.failLoadingWords("   ")
            assertNull(controller.loadingWordsError)
            // Loading-words save success clears only the words error.
            controller.failLoadingWords("boom")
            controller.showSpeechError("TTS unavailable")
            controller.clearLoadingWordsError()
            assertNull(controller.loadingWordsError)
            assertEquals("TTS unavailable", controller.speechError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun speechErrorLifecycleAndIndependence() {
        requireNative()
        val controller = SettingsFeedbackStateController()
        try {
            controller.showSpeechError("No TTS engine")
            assertEquals("No TTS engine", controller.speechError)
            assertEquals(
                """{"loadingWordsError":null,"speechError":"No TTS engine","deepLinkKey":"root"}""",
                controller.saveJson(),
            )
            controller.clearSpeechError()
            assertNull(controller.speechError)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.clearSpeechError())
            controller.showSpeechError("Synthesis failed")
            assertEquals("Synthesis failed", controller.speechError)
            controller.showSpeechError("   ")
            assertNull(controller.speechError)

            controller.failLoadingWords("Load failed")
            controller.rememberDeepLink("image_api")
            controller.showSpeechError("TTS unavailable")
            controller.clearSpeechError()
            assertEquals("Load failed", controller.loadingWordsError)
            assertEquals("image_api", controller.deepLinkKey)
            assertNull(controller.speechError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun deepLinkInitializationRememberAndClosedController() {
        requireNative()
        for ((initial, expected) in listOf(
            "root" to "root",
            "image_api" to "image_api",
            "api_profiles" to "api_profiles",
            "settings" to "root",
            "" to "root",
        )) {
            val controller = SettingsFeedbackStateController(initialDeepLinkKey = initial)
            try {
                assertEquals(expected, controller.deepLinkKey)
                assertEquals(
                    """{"loadingWordsError":null,"speechError":null,"deepLinkKey":"$expected"}""",
                    controller.saveJson(),
                )
            } finally {
                controller.close()
            }
        }
        val restored = SettingsFeedbackStateController(
            initialDeepLinkKey = "root",
            restoreJson = """{"loadingWordsError":"old","speechError":"tts","deepLinkKey":"api_profiles"}""",
        )
        try {
            // Restored deep-link marker wins over initialDeepLinkKey (first composition must not navigate).
            assertEquals("api_profiles", restored.deepLinkKey)
            assertEquals("old", restored.loadingWordsError)
            assertEquals("tts", restored.speechError)
        } finally {
            restored.close()
        }
        val controller = SettingsFeedbackStateController()
        try {
            controller.rememberDeepLink("image_api")
            controller.rememberDeepLink("api_profiles")
            assertEquals("api_profiles", controller.deepLinkKey)
            assertEquals(controller.state, controller.rememberDeepLink("api_profiles"))
            controller.rememberDeepLink("root")
            assertEquals("root", controller.deepLinkKey)
            controller.failLoadingWords("boom")
            controller.showSpeechError("tts")
            controller.rememberDeepLink("image_api")
            controller.reset()
            assertEquals("root", controller.deepLinkKey)
            assertNull(controller.loadingWordsError)
            assertNull(controller.speechError)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.failLoadingWords("late"))
            assertNull(controller.clearLoadingWordsError())
            assertNull(controller.showSpeechError("late"))
            assertNull(controller.clearSpeechError())
            assertNull(controller.rememberDeepLink("image_api"))
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = SettingsFeedbackStateController()
        try {
            controller.failLoadingWords("boom")
            controller.showSpeechError("tts")
            controller.rememberDeepLink("image_api")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"failLoadingWords"}"""))
            assertNull(controller.dispatch("""{"type":"failLoadingWords","message":7}"""))
            assertNull(controller.dispatch("""{"type":"showSpeechError"}"""))
            assertNull(controller.dispatch("""{"type":"showSpeechError","message":false}"""))
            assertNull(controller.dispatch("""{"type":"rememberDeepLink"}"""))
            assertNull(controller.dispatch("""{"type":"rememberDeepLink","key":"settings"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"showSpeechError","message":"new","future":1}""")
            assertEquals("new", controller.speechError)
            assertEquals("image_api", controller.deepLinkKey)
        } finally {
            controller.close()
        }

        val restored = SettingsFeedbackStateController(
            restoreJson = """{"loadingWordsError":"Load failed","speechError":"TTS unavailable","deepLinkKey":"api_profiles","future":1}""",
        )
        try {
            assertEquals("Load failed", restored.loadingWordsError)
            assertEquals("TTS unavailable", restored.speechError)
            assertEquals("api_profiles", restored.deepLinkKey)
            assertEquals(
                """{"loadingWordsError":"Load failed","speechError":"TTS unavailable","deepLinkKey":"api_profiles"}""",
                restored.saveJson(),
            )
        } finally {
            restored.close()
        }
        val cleaned = SettingsFeedbackStateController(
            initialDeepLinkKey = "image_api",
            restoreJson = """{"loadingWordsError":"  ","speechError":"  ","deepLinkKey":"root"}""",
        )
        try {
            assertNull(cleaned.loadingWordsError)
            assertNull(cleaned.speechError)
            assertEquals("root", cleaned.deepLinkKey)
        } finally {
            cleaned.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"loadingWordsError":7}""",
            """{"speechError":false}""",
            """{"deepLinkKey":"settings"}""",
            """{"deepLinkKey":true}""",
        )) {
            val fallback = SettingsFeedbackStateController(restoreJson = bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = SettingsFeedbackStateController(initialDeepLinkKey = "image_api")
        saved.failLoadingWords("boom")
        saved.showSpeechError("tts")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SettingsFeedbackStateController.saver.restore(encoded))
        try {
            assertEquals("image_api", roundTrip.deepLinkKey)
            assertEquals("boom", roundTrip.loadingWordsError)
            assertEquals("tts", roundTrip.speechError)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsFeedbackStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SettingsFeedbackStateController()
        val b = SettingsFeedbackStateController()
        try {
            a.failLoadingWords("a error")
            b.rememberDeepLink("image_api")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("image_api", b.deepLinkKey)
            assertNull(a.failLoadingWords("late"))
        } finally {
            a.close()
            b.close()
        }
    }
}
