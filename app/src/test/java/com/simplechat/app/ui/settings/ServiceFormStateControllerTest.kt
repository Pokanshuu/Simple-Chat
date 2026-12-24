package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::service_form_state` (registry 34). */
class ServiceFormStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native service-form tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndTestLifecycle() {
        requireNative()
        val controller = ServiceFormStateController()
        try {
            assertFalse(controller.testing || controller.pickingModel || controller.editingModel || controller.editingKey)
            assertFalse(controller.backInProgress)
            assertNull(controller.testStatus)
            assertNull(controller.error)
            assertEquals(0, controller.errorAttempt)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                ServiceFormStateJson.encodeToString(ServiceFormStateDto.serializer(), controller.state),
            )
            assertEquals(
                ServiceFormStateDto(),
                ServiceFormStateJson.decodeFromString(ServiceFormStateDto.serializer(), DEFAULT_JSON),
            )

            controller.beginTest()
            assertTrue(controller.testing)
            assertNull(controller.testStatus)
            assertTrue(controller.saveJson().contains(""""testing":true"""))
            controller.finishTest(ServiceTestStatusDto("Connected · 3 models", failed = false))
            assertFalse(controller.testing)
            assertEquals(ServiceTestStatusDto("Connected · 3 models", false), controller.testStatus)
            assertTrue(
                controller.saveJson().contains(
                    """"testStatus":{"message":"Connected · 3 models","failed":false}""",
                ),
            )
            controller.beginTest()
            assertNull(controller.testStatus)
            controller.finishTest(ServiceTestStatusDto("HTTP 401", failed = true))
            assertEquals(true, controller.testStatus?.failed)
            assertEquals("HTTP 401", controller.testStatus?.message)

            // Input changes clear old status; cancellation only clears testing.
            controller.clearTestStatus()
            assertNull(controller.testStatus)
            controller.beginTest()
            controller.finishTest(null)
            assertFalse(controller.testing)
            assertNull(controller.testStatus)
            // Blank status message normalizes to null.
            controller.finishTest(ServiceTestStatusDto("   ", failed = true))
            assertNull(controller.testStatus)
        } finally {
            controller.close()
        }
    }

    @Test
    fun modelAndKeyDialogTransitionsAreExclusive() {
        requireNative()
        val controller = ServiceFormStateController()
        try {
            controller.openModelPicker()
            assertTrue(controller.pickingModel)
            assertFalse(controller.editingModel || controller.editingKey)
            controller.openManualModel()
            assertTrue(controller.editingModel)
            assertFalse(controller.pickingModel || controller.editingKey)
            controller.closeManualModelToPicker()
            assertTrue(controller.pickingModel)
            assertFalse(controller.editingModel)
            controller.closeModelPicker()
            assertFalse(controller.pickingModel || controller.editingModel || controller.editingKey)

            controller.openManualModel()
            controller.finishManualModel()
            assertFalse(controller.editingModel)
            assertFalse(controller.pickingModel)

            controller.openKeyEditor()
            assertTrue(controller.editingKey)
            assertFalse(controller.pickingModel || controller.editingModel)
            controller.openModelPicker()
            assertTrue(controller.pickingModel)
            assertFalse(controller.editingKey)
            controller.openManualModel()
            controller.openKeyEditor()
            assertTrue(controller.editingKey)
            assertFalse(controller.editingModel)
            controller.closeKeyEditor()
            assertFalse(controller.editingKey)
        } finally {
            controller.close()
        }
    }

    @Test
    fun backSaveErrorAndAttemptCounter() {
        requireNative()
        val controller = ServiceFormStateController()
        try {
            controller.beginBack()
            assertTrue(controller.backInProgress)
            controller.failBack("No API key")
            assertFalse(controller.backInProgress)
            assertEquals("No API key", controller.error)
            assertEquals(1, controller.errorAttempt)

            controller.beginBack()
            controller.failBack("No API key")
            assertEquals(2, controller.errorAttempt)
            assertFalse(controller.backInProgress)

            controller.beginBack()
            controller.cancelBack()
            assertFalse(controller.backInProgress)
            assertEquals("No API key", controller.error)
            assertEquals(2, controller.errorAttempt)

            controller.clearError()
            assertNull(controller.error)
            assertEquals(2, controller.errorAttempt)
            // Blank failure clears the message but still counts the attempt.
            controller.beginBack()
            controller.failBack("   ")
            assertNull(controller.error)
            assertEquals(3, controller.errorAttempt)
            // Unrelated events keep backInProgress.
            controller.beginBack()
            controller.beginTest()
            assertTrue(controller.backInProgress && controller.testing)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndClosedControllerAreIdempotent() {
        requireNative()
        val controller = ServiceFormStateController()
        try {
            controller.beginTest()
            controller.openKeyEditor()
            controller.beginBack()
            controller.failBack("boom")
            controller.finishTest(ServiceTestStatusDto("connected", failed = false))
            assertEquals(1, controller.errorAttempt)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginTest())
            assertNull(controller.finishTest(ServiceTestStatusDto("late", true)))
            assertNull(controller.clearTestStatus())
            assertNull(controller.openModelPicker())
            assertNull(controller.closeModelPicker())
            assertNull(controller.openManualModel())
            assertNull(controller.closeManualModelToPicker())
            assertNull(controller.finishManualModel())
            assertNull(controller.openKeyEditor())
            assertNull(controller.closeKeyEditor())
            assertNull(controller.beginBack())
            assertNull(controller.failBack("late"))
            assertNull(controller.cancelBack())
            assertNull(controller.clearError())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = ServiceFormStateController()
        try {
            controller.openManualModel()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","status":7}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","status":{"message":7,"failed":false}}"""))
            assertNull(controller.dispatch("""{"type":"finishTest","status":{"message":"x","failed":"no"}}"""))
            assertNull(controller.dispatch("""{"type":"failBack"}"""))
            assertNull(controller.dispatch("""{"type":"failBack","message":7}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"failBack","message":"bad","future":1}""")
            assertEquals("bad", controller.error)
            assertEquals(1, controller.errorAttempt)
            assertTrue(controller.editingModel)
        } finally {
            controller.close()
        }

        val conflict = ServiceFormStateController(
            """{"pickingModel":true,"editingModel":true,"editingKey":true,"error":"   ","errorAttempt":3,"future":1}""",
        )
        try {
            assertTrue(conflict.editingModel)
            assertFalse(conflict.pickingModel || conflict.editingKey)
            assertNull(conflict.error)
            assertEquals(3, conflict.errorAttempt)
            assertEquals(
                """{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":true,"editingKey":false,"error":null,"errorAttempt":3,"backInProgress":false}""",
                conflict.saveJson(),
            )
        } finally {
            conflict.close()
        }
        val cleaned = ServiceFormStateController(
            """{"testing":true,"testStatus":{"message":"   ","failed":false},"error":"  ","errorAttempt":2}""",
        )
        try {
            assertNull(cleaned.testStatus)
            assertNull(cleaned.error)
            assertTrue(cleaned.testing)
            assertEquals(2, cleaned.errorAttempt)
        } finally {
            cleaned.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"testing":"yes"}""",
            """{"pickingModel":1}""",
            """{"errorAttempt":-1}""",
            """{"errorAttempt":"1"}""",
            """{"backInProgress":"yes"}""",
            """{"testStatus":{"message":"x","failed":"no"}}""",
        )) {
            val fallback = ServiceFormStateController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = ServiceFormStateController()
        saved.beginBack()
        saved.failBack("failed")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(ServiceFormStateController.saver.restore(encoded))
        try {
            assertEquals("failed", roundTrip.error)
            assertEquals(1, roundTrip.errorAttempt)
            assertFalse(roundTrip.backInProgress)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ServiceFormStateController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ServiceFormStateController()
        val b = ServiceFormStateController()
        try {
            a.openModelPicker()
            b.failBack("b error")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("b error", b.error)
            assertNull(a.openModelPicker())
        } finally {
            a.close()
            b.close()
        }
    }
}
