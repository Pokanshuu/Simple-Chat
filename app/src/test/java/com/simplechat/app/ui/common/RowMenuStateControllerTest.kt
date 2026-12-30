package com.simplechat.app.ui.common

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behaviour tests for the Kotlin page-level row-menu state machine and
 * controller (formerly Rust `chat_ui::row_menu_state`, registry 39).
 *
 * Ported one-for-one from the four former Rust tests (default/open/replace/
 * close/isOpen, verbatim whitespace keys, malformed events + reset/close,
 * restore normalization and bad shapes) plus the three former JNI-backed
 * controller tests (DTO wire shape, Saver round-trip, invalid events,
 * independent controllers and the closed-controller contract). Everything is
 * plain JUnit: no native library, no `Assume` gates.
 */
class RowMenuStateControllerTest {
    private companion object {
        // Byte-for-byte shape locked by the former Rust `row_menu_state` default.
        const val DEFAULT_JSON = """{"openTarget":null}"""
    }

    private fun state(json: String): RowMenuStateDto =
        decodeRowMenuState(json) ?: error("expected valid state json: $json")

    private fun save(state: RowMenuStateDto): String =
        RowMenuStateJson.encodeToString(RowMenuStateDto.serializer(), state)

    private fun event(json: String): RowMenuEvent =
        parseRowMenuEvent(json) ?: error("expected valid event json: $json")

    private fun apply(state: RowMenuStateDto, event: RowMenuEvent): RowMenuStateDto {
        val next = state.apply(event)
        assertTrue("broken invariants: $next", next.invariantsHold())
        return next
    }

    /** Applies one wire-shape event to [state] and checks the invariants. */
    private fun on(state: RowMenuStateDto, eventJson: String): RowMenuStateDto =
        apply(state, event(eventJson))

    // ── Pure state machine: former Rust `row_menu_state` tests ───────────────

    @Test
    fun stateMachineDefaultOpenReplaceCloseAndIsOpen() {
        val default = RowMenuStateDto()
        assertEquals(DEFAULT_JSON, save(default))
        assertFalse(default.isOpen("favorite:1"))

        val favorite = on(default, """{"type":"open","target":"favorite:1"}""")
        assertEquals("""{"openTarget":"favorite:1"}""", save(favorite))
        assertTrue(favorite.isOpen("favorite:1"))
        assertFalse(favorite.isOpen("favorite:2"))
        assertFalse(favorite.isOpen(""))
        assertFalse(favorite.isOpen("   "))

        // Opening another row replaces the previous target (one menu page-wide).
        val folder = on(favorite, """{"type":"open","target":"folder:f1"}""")
        assertEquals("folder:f1", folder.openTarget)
        assertFalse(folder.isOpen("favorite:1"))
        assertTrue(folder.isOpen("folder:f1"))
        // Reopening the same target is idempotent.
        assertEquals(folder, on(folder, """{"type":"open","target":"folder:f1"}"""))

        val closed = on(folder, """{"type":"close"}""")
        assertEquals(DEFAULT_JSON, save(closed))
        assertEquals(closed, on(closed, """{"type":"close"}"""))
        // Blank target opens nothing.
        for (blank in listOf("", "   ", "\t")) {
            val cleared = on(folder, RowMenuEvent.Open(blank).toJson())
            assertEquals(default, cleared)
        }
    }

    @Test
    fun stateMachineKeysAndWhitespaceTargetsArePreservedVerbatim() {
        val default = RowMenuStateDto()
        val history = on(default, """{"type":"open","target":"history:conv-abc"}""")
        assertTrue(history.isOpen("history:conv-abc"))
        // Non-blank targets are stored verbatim (no trimming) so key equality is exact.
        val padded = on(default, """{"type":"open","target":" favorite:1 "}""")
        assertEquals(" favorite:1 ", padded.openTarget)
        assertFalse(padded.isOpen("favorite:1"))
        assertTrue(padded.isOpen(" favorite:1 "))
    }

    @Test
    fun stateMachineRejectsMalformedEventsAndResetCloseAreSafe() {
        val dirty = on(RowMenuStateDto(), """{"type":"open","target":"favorite:9"}""")
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"open"}""",
            """{"type":"open","target":7}""",
            """{"type":"open","target":null}""",
            "[]",
            "null",
            "",
            "not json",
        )) {
            assertNull("should reject $bad", parseRowMenuEvent(bad))
        }
        // Unknown fields on valid events are ignored; events still apply.
        val opened = on(dirty, """{"type":"open","target":"folder:2","future":1}""")
        assertTrue(opened.isOpen("folder:2"))
        val closed = on(opened, """{"type":"close","future":1}""")
        assertFalse(closed.isOpen("folder:2"))
        for (kind in listOf("reset", "close")) {
            val cleared = on(dirty, """{"type":"$kind"}""")
            assertEquals(RowMenuStateDto(), cleared)
            assertEquals(DEFAULT_JSON, save(cleared))
            assertEquals(cleared, on(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun stateMachineRestoreCleansBlanksAndRejectsBadShapes() {
        assertEquals(RowMenuStateDto(), state("  "))
        assertEquals(RowMenuStateDto(), state(""))
        assertEquals(RowMenuStateDto(), state("{}"))
        assertEquals(RowMenuStateDto(), state(DEFAULT_JSON))
        for (bad in listOf(
            "[]",
            "not json",
            "null",
            """{"openTarget":7}""",
            """{"openTarget":false}""",
            """{"openTarget":[]}""",
        )) {
            assertNull("should reject $bad", decodeRowMenuState(bad))
        }
        val cleaned = state("""{"openTarget":"   ","future":1}""")
        assertNull(cleaned.openTarget)
        assertEquals(DEFAULT_JSON, save(cleaned))
        val restored = state("""{"openTarget":"folder:abc","future":1}""")
        assertTrue(restored.isOpen("folder:abc"))
        assertEquals("""{"openTarget":"folder:abc"}""", save(restored))
        assertTrue(restored.invariantsHold())
    }

    @Test
    fun eventJsonShapesAreLockedToTheFormerWireDialect() {
        val cases = listOf(
            RowMenuEvent.Open("folder:f1") to """{"type":"open","target":"folder:f1"}""",
            RowMenuEvent.Close to """{"type":"close"}""",
            RowMenuEvent.Reset to """{"type":"reset"}""",
        )
        for ((value, json) in cases) {
            assertEquals(json, value.toJson())
            assertEquals(value, event(json))
        }
    }

    // ── Controller behaviour: former JNI-backed tests, now pure JVM ──────────

    @Test
    fun defaultOpenReplaceCloseAndIsOpen() {
        RowMenuStateController().use { controller ->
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
        }
    }

    @Test
    fun keysAreStoredVerbatimAndRestoreCleansBlanks() {
        RowMenuStateController().use { controller ->
            controller.open("history:conv-abc")
            assertTrue(controller.isOpen("history:conv-abc"))
            controller.open(" favorite:1 ")
            assertEquals(" favorite:1 ", controller.openTarget)
            assertFalse(controller.isOpen("favorite:1"))
            assertTrue(controller.isOpen(" favorite:1 "))
        }
        RowMenuStateController("""{"openTarget":"   ","future":1}""").use { cleaned ->
            assertNull(cleaned.openTarget)
            assertEquals(DEFAULT_JSON, cleaned.saveJson())
        }
        RowMenuStateController("""{"openTarget":"folder:abc","future":1}""").use { restored ->
            assertTrue(restored.isOpen("folder:abc"))
            assertEquals("""{"openTarget":"folder:abc"}""", restored.saveJson())
        }
    }

    @Test
    fun invalidEventsSaverIndependentControllersAndClosedController() {
        RowMenuStateController().use { controller ->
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
            RowMenuStateController(bad).use { fallback ->
                assertEquals(DEFAULT_JSON, fallback.saveJson())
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
