package com.simplechat.app.ui.onboarding

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::onboarding_feedback` (registry 30). */
class OnboardingFeedbackControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"busy":false,"error":null}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native onboarding feedback tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndBeginFinishSuccessWire() {
        requireNative()
        val controller = OnboardingFeedbackController()
        try {
            assertFalse(controller.busy)
            assertNull(controller.error)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                OnboardingFeedbackJson.encodeToString(OnboardingFeedbackStateDto.serializer(), controller.state),
            )
            assertEquals(
                OnboardingFeedbackStateDto(),
                OnboardingFeedbackJson.decodeFromString(OnboardingFeedbackStateDto.serializer(), DEFAULT_JSON),
            )

            controller.begin()
            assertTrue(controller.busy)
            assertNull(controller.error)
            assertEquals("""{"busy":true,"error":null}""", controller.saveJson())
            controller.finish()
            assertFalse(controller.busy)
            assertNull(controller.error)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            // Finish without an error argument keeps the existing null message.
            assertEquals(controller.state, controller.finish(null))
        } finally {
            controller.close()
        }
    }

    @Test
    fun finishWithErrorAndRetryClearsMessage() {
        requireNative()
        val controller = OnboardingFeedbackController()
        try {
            controller.begin()
            controller.finish("Key was rejected")
            assertFalse(controller.busy)
            assertEquals("Key was rejected", controller.error)
            assertEquals("""{"busy":false,"error":"Key was rejected"}""", controller.saveJson())
            // A later attempt clears the previous message through begin.
            controller.begin()
            assertTrue(controller.busy)
            assertNull(controller.error)
            assertEquals("""{"busy":true,"error":null}""", controller.saveJson())
            // Blank finish error does not overwrite an existing message.
            controller.finish("   ")
            assertFalse(controller.busy)
            assertNull(controller.error)
            controller.begin()
            controller.failLocal("format issue")
            controller.finish()
            assertEquals("""{"busy":false,"error":"format issue"}""", controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun failLocalAndClearErrorLeaveBusyUntouched() {
        requireNative()
        val controller = OnboardingFeedbackController()
        try {
            controller.failLocal("invalid key format")
            assertFalse(controller.busy)
            assertEquals("invalid key format", controller.error)
            controller.clearError()
            assertNull(controller.error)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.clearError())

            controller.begin()
            controller.failLocal("read failed")
            assertTrue(controller.busy)
            assertEquals("read failed", controller.error)
            controller.failLocal("  ")
            assertTrue(controller.busy)
            assertNull(controller.error)
        } finally {
            controller.close()
        }
    }

    @Test
    fun cancelClearsBusyButKeepsErrorAndResetClearsAll() {
        requireNative()
        val controller = OnboardingFeedbackController()
        try {
            controller.begin()
            controller.failLocal("import failed")
            controller.cancel()
            assertFalse(controller.busy)
            assertEquals("import failed", controller.error)
            assertEquals("""{"busy":false,"error":"import failed"}""", controller.saveJson())
            controller.cancel()
            assertEquals("""{"busy":false,"error":"import failed"}""", controller.saveJson())

            for (kind in listOf("reset")) {
                controller.reset()
                assertFalse(controller.busy)
                assertNull(controller.error)
                assertEquals(DEFAULT_JSON, controller.saveJson())
            }
            controller.begin()
            controller.failLocal("boom")
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.begin())
            assertNull(controller.finish("late"))
            assertNull(controller.failLocal("late"))
            assertNull(controller.clearError())
            assertNull(controller.cancel())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = OnboardingFeedbackController()
        try {
            controller.begin()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"finish","error":7}"""))
            assertNull(controller.dispatch("""{"type":"finish","error":false}"""))
            assertNull(controller.dispatch("""{"type":"failLocal"}"""))
            assertNull(controller.dispatch("""{"type":"failLocal","message":7}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"finish","error":"rejected","future":1}""")
            assertFalse(controller.busy)
            assertEquals("rejected", controller.error)
            controller.dispatch("""{"type":"begin","future":1}""")
            assertTrue(controller.busy)
            assertNull(controller.error)
        } finally {
            controller.close()
        }

        val restored = OnboardingFeedbackController("""{"busy":true,"error":"   ","future":1}""")
        try {
            assertTrue(restored.busy)
            assertNull(restored.error)
            assertEquals("""{"busy":true,"error":null}""", restored.saveJson())
        } finally {
            restored.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"busy":"yes"}""",
            """{"error":7}""",
        )) {
            val fallback = OnboardingFeedbackController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = OnboardingFeedbackController()
        saved.begin()
        saved.finish("rejected")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(OnboardingFeedbackController.saver.restore(encoded))
        try {
            assertFalse(roundTrip.busy)
            assertEquals("rejected", roundTrip.error)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(OnboardingFeedbackController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = OnboardingFeedbackController()
        val b = OnboardingFeedbackController()
        try {
            a.begin()
            b.failLocal("b error")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b error", b.error)
            assertNull(a.begin())
        } finally {
            a.close()
            b.close()
        }
    }
}
