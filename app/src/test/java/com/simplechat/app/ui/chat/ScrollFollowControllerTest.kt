package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for the chat scroll follow-intent
 * (formerly Rust `chat_ui::scroll_follow`, the 18th independent UI registry).
 * Ports all 6 former Rust tests plus the former JNI-backed controller tests.
 */
class ScrollFollowControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"detached":false}"""
        const val DETACHED_JSON = """{"detached":true}"""
    }

    private fun json(state: ScrollFollowStateDto): String =
        ScrollFollowJson.encodeToString(ScrollFollowStateDto.serializer(), state)

    private fun apply(state: ScrollFollowStateDto, eventJson: String): ScrollFollowStateDto {
        val event = checkNotNull(ScrollFollowMachine.parseEvent(eventJson)) { "valid event: $eventJson" }
        return ScrollFollowMachine.apply(state, event)
    }

    // ── Rust port: scroll_follow.rs (6 tests) ────────────────────────────────

    @Test
    fun defaultWireAndDetachFollowRoundTrip() {
        val state = ScrollFollowStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(ScrollFollowMachine.invariantsHold(state))

        val detached = apply(state, """{"type":"detach"}""")
        assertEquals(DETACHED_JSON, json(detached))
        assertTrue(detached.detached)

        val followed = apply(detached, """{"type":"follow"}""")
        assertEquals(DEFAULT_JSON, json(followed))
        assertFalse(followed.detached)
    }

    @Test
    fun detachAndFollowAreIdempotent() {
        val state = ScrollFollowStateDto()
        val once = apply(state, """{"type":"detach"}""")
        assertEquals(once, apply(once, """{"type":"detach"}"""))
        val followed = apply(once, """{"type":"follow"}""")
        assertEquals(followed, apply(followed, """{"type":"follow"}"""))
        assertEquals(state, followed)
    }

    @Test
    fun resetAndCloseAlwaysReturnDefaultsIdempotently() {
        val detached = apply(ScrollFollowStateDto(), """{"type":"detach"}""")
        for (kind in listOf("reset", "close")) {
            val reset = apply(detached, """{"type":"$kind"}""")
            assertEquals(ScrollFollowStateDto(), reset)
            assertEquals(DEFAULT_JSON, json(reset))
            assertEquals(reset, apply(reset, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val detached = apply(ScrollFollowStateDto(), """{"type":"detach"}""")
        for (bad in listOf(
            """{"type":"unknown"}""",
            """[]""",
            """{"type":"set"}""",
            """"detach"""",
            """null""",
            """{"type":7}""",
        )) {
            assertNull("should reject $bad", ScrollFollowMachine.parseEvent(bad))
        }
        // Unknown fields on valid events are ignored.
        val followed = apply(detached, """{"type":"follow","detached":true,"future":1}""")
        assertFalse(followed.detached)
   }

    @Test
    fun restoreDefaultsUnknownFieldsAndRejectsBadShapes() {
        assertEquals(ScrollFollowStateDto(), ScrollFollowMachine.restore("  "))
        assertEquals(ScrollFollowStateDto(), ScrollFollowMachine.restore("{}"))
        assertEquals(
            ScrollFollowStateDto(detached = true),
            ScrollFollowMachine.restore("""{"detached":true,"future":1}"""),
        )
        for (bad in listOf(
            "[]",
            "{bad",
            """{"detached":1}""",
            """{"detached":"true"}""",
            """{"detached":null}""",
            "null",
        )) {
            assertEquals("bad restore $bad", ScrollFollowStateDto(), ScrollFollowMachine.restore(bad))
        }
    }

    @Test
    fun intentSurvivesUnrelatedEventsAndResetsOnReset() {
        val state = ScrollFollowStateDto()
        var current = state
        repeat(3) {
            current = apply(current, """{"type":"follow"}""")
            assertEquals(state, current)
            current = apply(current, """{"type":"detach"}""")
            assertEquals(DETACHED_JSON, json(current))
        }
        current = apply(current, """{"type":"reset"}""")
        assertEquals(DEFAULT_JSON, json(current))
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun defaultAndStateDtoMatchFormerWireShape() {
        val following = ScrollFollowStateDto()
        assertEquals(DEFAULT_JSON, json(following))
        assertEquals(following, ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), DEFAULT_JSON))
        assertEquals(following, ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), "{}"))

        val detached = ScrollFollowStateDto(detached = true)
        assertEquals(DETACHED_JSON, json(detached))
        assertEquals(detached, ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), DETACHED_JSON))
        assertEquals(detached, ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), """{"detached":true,"future":1}"""))
    }

    @Test
    fun controllerDetachAndFollowToggleAndAreIdempotent() {
        val controller = ScrollFollowController()
        try {
            assertFalse(controller.detached)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.detach()
            assertTrue(controller.detached)
            assertEquals(DETACHED_JSON, controller.saveJson())
            val still = controller.state
            assertEquals(still, controller.detach())
            assertTrue(controller.detached)

            controller.follow()
            assertFalse(controller.detached)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            val following = controller.state
            assertEquals(following, controller.follow())
            assertFalse(controller.detached)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerResetClearsDetachedAndIsIdempotent() {
        val controller = ScrollFollowController()
        try {
            controller.detach()
            assertTrue(controller.detached)
            controller.reset()
            assertFalse(controller.detached)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.detach()
            assertTrue(controller.detached)
        } finally {
            controller.close()
        }
    }

    @Test
    fun controllerInvalidEventsAreRejectedWithoutChangingState() {
        val controller = ScrollFollowController()
        try {
            controller.detach()
            val before = controller.state
            for (bad in listOf(
                "not json",
                "",
                "[]",
                "null",
                """"detach"""",
                """{"type":"unknown"}""",
                """{"type":"set"}""",
                """{"type":7}""",
            )) {
                assertNull("should reject <$bad>", controller.dispatch(bad))
                assertEquals(before, controller.state)
                assertTrue(controller.detached)
            }

            // Unknown fields on a valid event are ignored.
            assertFalse(controller.dispatch("""{"type":"follow","detached":true,"future":1}""")?.detached ?: true)
            assertTrue(controller.dispatch("""{"type":"detach","future":1}""")?.detached ?: false)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripsAfterClose() {
        val restoredDetached = ScrollFollowController("""{"detached":true,"future":1}""")
        try {
            assertTrue(restoredDetached.detached)
            assertEquals(DETACHED_JSON, restoredDetached.saveJson())
        } finally {
            restoredDetached.close()
        }
        val restoredDefault = ScrollFollowController("  ")
        try {
            assertFalse(restoredDefault.detached)
        } finally {
            restoredDefault.close()
        }
        for (bad in listOf("{not json", "[]", """{"detached":1}""", """{"detached":"true"}""", """{"detached":null}""")) {
            val corrupt = ScrollFollowController(bad)
            try {
                assertFalse("bad restore <$bad>", corrupt.detached)
                assertEquals(DEFAULT_JSON, corrupt.saveJson())
            } finally {
                corrupt.close()
            }
        }

        val saved = ScrollFollowController()
        saved.detach()
        val encoded = saved.saveJson()
        assertEquals(DETACHED_JSON, encoded)
        val restored = checkNotNull(ScrollFollowController.saver.restore(encoded))
        try {
            assertTrue(restored.detached)
        } finally {
            restored.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ScrollFollowController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        val listA = ScrollFollowController()
        val listB = ScrollFollowController()
        try {
            listA.detach()
            assertTrue(listA.detached)
            assertFalse(listB.detached)

            listA.close()
            assertTrue(listA.closed)
            assertFalse(listB.closed)
            assertFalse(listA.detached)
            assertNull(listA.detach())
            assertNull(listA.follow())
            assertNull(listA.reset())
            assertNull(listA.dispatch("""{"type":"detach"}"""))

            listB.detach()
            assertTrue(listB.detached)
        } finally {
            listA.close()
            listB.close()
        }
    }
}
