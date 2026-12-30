package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + lifecycle for the message-share workflow state machine
 * (formerly Rust `chat_ui::message_share_tools`, registry 33).
 *
 * Ports all 6 former Rust tests plus the original controller tests (busy/hint
 * lifecycle, preview flags, image options, restore/Saver, independent
 * controllers). Export concurrency is covered in [ShareExportRunnerTest].
 */
class MessageShareToolsControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"busy":false,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}"""
    }

    private fun json(state: MessageShareToolsStateDto): String =
        MessageShareToolsJson.encodeToString(MessageShareToolsStateDto.serializer(), state)

    private fun event(json: String): MessageShareToolsEvent =
        checkNotNull(parseMessageShareToolsEvent(json)) { "valid event json: $json" }

    private fun apply(state: MessageShareToolsStateDto, eventJson: String): MessageShareToolsStateDto {
        val next = state.apply(event(eventJson))
        assertTrue("broken invariants: $next", next.invariantsHold())
        return next
    }

    // ── Rust port: message_share_tools.rs (6 tests) ──────────────────────────

    @Test
    fun defaultAndExportBusyHintLifecycle() {
        val state = MessageShareToolsStateDto()
        assertEquals(DEFAULT_JSON, json(state))
        assertTrue(state.invariantsHold())

        val busy = apply(state, """{"type":"beginExport"}""")
        assertEquals(
            """{"busy":true,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}""",
            json(busy),
        )
        assertTrue(busy.busy)
        val saved = apply(busy, """{"type":"setHint","message":"Saved"}""")
        assertEquals("Saved", saved.hint)
        val done = apply(saved, """{"type":"finishExport"}""")
        assertEquals(
            """{"busy":false,"hint":"Saved","preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}""",
            json(done),
        )
        assertEquals(done, apply(done, """{"type":"finishExport"}"""))

        // Starting another export clears the previous hint.
        val retry = apply(done, """{"type":"beginExport"}""")
        assertTrue(retry.busy)
        assertNull(retry.hint)
        // Failure hint set before finish survives.
        val failed = apply(
            apply(retry, """{"type":"setHint","message":"Share failed: no space"}"""),
            """{"type":"finishExport"}""",
        )
        assertFalse(failed.busy)
        assertEquals("Share failed: no space", failed.hint)
        // Blank hint clears instead of storing empty text.
        val blank = apply(failed, """{"type":"setHint","message":"   "}""")
        assertNull(blank.hint)
    }

    @Test
    fun previewAndWallpaperFlagAreSetAtomicallyAndCloseKeepsOtherFields() {
        val withHint = apply(
            apply(MessageShareToolsStateDto(), """{"type":"beginExport"}"""),
            """{"type":"setHint","message":"Saved"}""",
        )
        val preview = apply(withHint, """{"type":"showPreview","generatedWallpaper":true}""")
        assertTrue(preview.preview && preview.generatedWallpaper)
        assertEquals("Saved", preview.hint)
        // Showing a preview without wallpaper clears the previous flag.
        val plain = apply(preview, """{"type":"showPreview","generatedWallpaper":false}""")
        assertTrue(plain.preview)
        assertFalse(plain.generatedWallpaper)
        // Repeated show is idempotent; close hides preview but keeps hint/flag.
        assertEquals(plain, apply(plain, """{"type":"showPreview","generatedWallpaper":false}"""))
        val closed = apply(preview, """{"type":"closePreview"}""")
        assertFalse(closed.preview)
        assertTrue(closed.generatedWallpaper)
        assertEquals("Saved", closed.hint)
        assertEquals(closed, apply(closed, """{"type":"closePreview"}"""))
    }

    @Test
    fun imageOptionsToggleIndependently() {
        val state = MessageShareToolsStateDto()
        val pages = apply(state, """{"type":"setImageMode","mode":"pages"}""")
        assertEquals("pages", pages.imageMode)
        val branded = apply(pages, """{"type":"setHideBranding","value":true}""")
        assertTrue(branded.hideBranding)
        assertEquals("pages", branded.imageMode)
        val personalized = apply(branded, """{"type":"setPersonalizedChoice","value":true}""")
        assertEquals(true, personalized.personalizedChoice)
        val off = apply(personalized, """{"type":"setPersonalizedChoice","value":false}""")
        assertEquals(false, off.personalizedChoice)
        val resetChoice = apply(off, """{"type":"setPersonalizedChoice","value":null}""")
        assertNull(resetChoice.personalizedChoice)
        val long = apply(resetChoice, """{"type":"setImageMode","mode":"long"}""")
        assertEquals("long", long.imageMode)
        // Unknown fields on valid events are ignored; events still apply.
        val hidden = apply(long, """{"type":"setHideBranding","value":false,"future":1}""")
        assertFalse(hidden.hideBranding)
    }

    @Test
    fun resetAndCloseClearEverythingIdempotently() {
        val dirty = apply(
            apply(
                apply(
                    apply(
                        apply(MessageShareToolsStateDto(), """{"type":"beginExport"}"""),
                        """{"type":"setHint","message":"Saved"}""",
                    ),
                    """{"type":"showPreview","generatedWallpaper":true}""",
                ),
                """{"type":"setImageMode","mode":"pages"}""",
            ),
            """{"type":"setHideBranding","value":true}""",
        ).let { apply(it, """{"type":"setPersonalizedChoice","value":false}""") }
        for (kind in listOf("reset", "close")) {
            val cleared = apply(dirty, """{"type":"$kind"}""")
            assertEquals(MessageShareToolsStateDto(), cleared)
            assertEquals(DEFAULT_JSON, json(cleared))
            assertEquals(cleared, apply(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val state = apply(MessageShareToolsStateDto(), """{"type":"beginExport"}""")
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"setHint"}""",
            """{"type":"setHint","message":7}""",
            """{"type":"setHint","message":null}""",
            """{"type":"showPreview"}""",
            """{"type":"showPreview","generatedWallpaper":"yes"}""",
            """{"type":"showPreview","generatedWallpaper":1}""",
            """{"type":"setImageMode"}""",
            """{"type":"setImageMode","mode":"grid"}""",
            """{"type":"setImageMode","mode":7}""",
            """{"type":"setHideBranding"}""",
            """{"type":"setHideBranding","value":"true"}""",
            """{"type":"setPersonalizedChoice","value":"yes"}""",
            """{"type":"setPersonalizedChoice","value":1}""",
            """{"type":"beginExport","future":1""",
            """[]""",
            """null""",
            "",
            "not json",
        )) {
            assertNull("should reject $bad", parseMessageShareToolsEvent(bad))
        }
        val hinted = apply(state, """{"type":"setHint","message":"Saved","future":1}""")
        assertEquals("Saved", hinted.hint)
        assertTrue(hinted.busy)
    }

    @Test
    fun restoreCleansAndRejectsBadShapes() {
        assertEquals(MessageShareToolsStateDto(), decodeMessageShareToolsState("  "))
        assertEquals(MessageShareToolsStateDto(), decodeMessageShareToolsState("{}"))
        assertEquals(MessageShareToolsStateDto(), decodeMessageShareToolsState(DEFAULT_JSON))
        for (bad in listOf(
            "[]",
            "not json",
            """{"busy":"yes"}""",
            """{"hint":7}""",
            """{"imageMode":"grid"}""",
            """{"personalizedChoice":"yes"}""",
            """{"preview":1}""",
            """{"busy":null}""",
            """{"generatedWallpaper":"true"}""",
            """{"hideBranding":null}""",
            """{"imageMode":null}""",
            """{"preview":false,"busy":false""",
        )) {
            assertNull("should reject $bad", decodeMessageShareToolsState(bad))
        }
        val cleaned = checkNotNull(
            decodeMessageShareToolsState(
                """{"busy":false,"hint":"   ","preview":true,"generatedWallpaper":false,"imageMode":"pages","hideBranding":true,"personalizedChoice":false,"future":1}""",
            ),
        )
        assertNull(cleaned.hint)
        assertEquals("pages", cleaned.imageMode)
        assertEquals(false, cleaned.personalizedChoice)
        assertTrue(cleaned.hideBranding && cleaned.preview)
        val restored = checkNotNull(
            decodeMessageShareToolsState(
                """{"busy":true,"hint":"Saved","preview":false,"generatedWallpaper":true,"imageMode":"long","hideBranding":false,"personalizedChoice":true}""",
            ),
        )
        assertTrue(restored.busy && restored.generatedWallpaper)
        assertEquals("Saved", restored.hint)
        assertEquals(true, restored.personalizedChoice)
        assertEquals(
            """{"busy":true,"hint":"Saved","preview":false,"generatedWallpaper":true,"imageMode":"long","hideBranding":false,"personalizedChoice":true}""",
            json(restored),
        )
    }

    // ── Old controller tests ─────────────────────────────────────────────────

    @Test
    fun defaultAndExportBusyHintLifecycleThroughController() {
        val controller = MessageShareToolsController()
        try {
            assertFalse(controller.busy || controller.preview || controller.generatedWallpaper || controller.hideBranding)
            assertNull(controller.hint)
            assertNull(controller.personalizedChoice)
            assertEquals(ShareImageMode.LONG, controller.imageMode)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                MessageShareToolsJson.encodeToString(MessageShareToolsStateDto.serializer(), controller.state),
            )
            assertEquals(
                MessageShareToolsStateDto(),
                MessageShareToolsJson.decodeFromString(MessageShareToolsStateDto.serializer(), DEFAULT_JSON),
            )

            controller.beginExport()
            assertTrue(controller.busy)
            assertNull(controller.hint)
            assertEquals(
                """{"busy":true,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}""",
                controller.saveJson(),
            )
            controller.setHint("Saved")
            assertEquals("Saved", controller.hint)
            assertTrue(controller.busy)
            controller.finishExport()
            assertFalse(controller.busy)
            assertEquals("Saved", controller.hint)
            assertEquals(
                """{"busy":false,"hint":"Saved","preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}""",
                controller.saveJson(),
            )
            // Starting another export clears the previous hint.
            controller.beginExport()
            assertTrue(controller.busy)
            assertNull(controller.hint)
            controller.setHint("Share failed: no space")
            controller.finishExport()
            assertEquals("Share failed: no space", controller.hint)
            assertFalse(controller.busy)
            // Blank hint clears instead of storing empty text.
            controller.setHint("   ")
            assertNull(controller.hint)
        } finally {
            controller.close()
        }
    }

    @Test
    fun previewAndWallpaperFlagAreAtomicAndCloseKeepsOtherFieldsThroughController() {
        val controller = MessageShareToolsController()
        try {
            controller.beginExport()
            controller.setHint("Saved")
            controller.showPreview(generatedWallpaper = true)
            assertTrue(controller.preview && controller.generatedWallpaper)
            assertEquals("Saved", controller.hint)
            // Showing a preview without wallpaper clears the previous flag.
            controller.showPreview(generatedWallpaper = false)
            assertTrue(controller.preview)
            assertFalse(controller.generatedWallpaper)
            // Repeated show is idempotent.
            assertEquals(controller.state, controller.showPreview(generatedWallpaper = false))
            controller.showPreview(generatedWallpaper = true)
            controller.closePreview()
            assertFalse(controller.preview)
            assertTrue(controller.generatedWallpaper)
            assertEquals("Saved", controller.hint)
            assertEquals(controller.state, controller.closePreview())
        } finally {
            controller.close()
        }
    }

    @Test
    fun imageOptionsToggleIndependentlyAndClosedControllerRejects() {
        val controller = MessageShareToolsController()
        try {
            controller.setImageMode(ShareImageMode.PAGES)
            assertEquals(ShareImageMode.PAGES, controller.imageMode)
            controller.setHideBranding(true)
            assertTrue(controller.hideBranding)
            assertEquals(ShareImageMode.PAGES, controller.imageMode)
            controller.setPersonalizedChoice(true)
            assertEquals(true, controller.personalizedChoice)
            controller.setPersonalizedChoice(false)
            assertEquals(false, controller.personalizedChoice)
            controller.setPersonalizedChoice(null)
            assertNull(controller.personalizedChoice)
            controller.setImageMode(ShareImageMode.LONG)
            assertEquals(ShareImageMode.LONG, controller.imageMode)
            // Unknown fields on valid events are ignored; events still apply.
            controller.setHideBranding(false)
            assertFalse(controller.hideBranding)

            controller.setImageMode(ShareImageMode.PAGES)
            controller.setHideBranding(true)
            controller.setPersonalizedChoice(false)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.beginExport())
            assertNull(controller.finishExport())
            assertNull(controller.setHint("late"))
            assertNull(controller.showPreview(true))
            assertNull(controller.closePreview())
            assertNull(controller.setImageMode(ShareImageMode.PAGES))
            assertNull(controller.setHideBranding(true))
            assertNull(controller.setPersonalizedChoice(true))
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        val controller = MessageShareToolsController()
        try {
            controller.beginExport()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"setHint"}"""))
            assertNull(controller.dispatch("""{"type":"setHint","message":7}"""))
            assertNull(controller.dispatch("""{"type":"showPreview"}"""))
            assertNull(controller.dispatch("""{"type":"showPreview","generatedWallpaper":"yes"}"""))
            assertNull(controller.dispatch("""{"type":"setImageMode"}"""))
            assertNull(controller.dispatch("""{"type":"setImageMode","mode":"grid"}"""))
            assertNull(controller.dispatch("""{"type":"setHideBranding"}"""))
            assertNull(controller.dispatch("""{"type":"setPersonalizedChoice","value":"yes"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; events still apply.
            controller.dispatch("""{"type":"setHint","message":"Saved","future":1}""")
            assertEquals("Saved", controller.hint)
            assertTrue(controller.busy)
        } finally {
            controller.close()
        }

        val restored = MessageShareToolsController(
            """{"busy":true,"hint":"Saved","preview":false,"generatedWallpaper":true,"imageMode":"pages","hideBranding":true,"personalizedChoice":true,"future":1}""",
        )
        try {
            assertTrue(restored.busy && restored.generatedWallpaper && restored.hideBranding)
            assertFalse(restored.preview)
            assertEquals("Saved", restored.hint)
            assertEquals(ShareImageMode.PAGES, restored.imageMode)
            assertEquals(true, restored.personalizedChoice)
        } finally {
            restored.close()
        }
        val cleaned = MessageShareToolsController(
            """{"busy":false,"hint":"   ","preview":true,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":false}""",
        )
        try {
            assertNull(cleaned.hint)
            assertTrue(cleaned.preview)
            assertEquals(false, cleaned.personalizedChoice)
        } finally {
            cleaned.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"busy":"yes"}""",
            """{"hint":7}""",
            """{"imageMode":"grid"}""",
            """{"personalizedChoice":"yes"}""",
            """{"preview":1}""",
        )) {
            val fallback = MessageShareToolsController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = MessageShareToolsController()
        saved.setImageMode(ShareImageMode.PAGES)
        saved.setHideBranding(true)
        saved.setPersonalizedChoice(false)
        saved.showPreview(generatedWallpaper = true)
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(MessageShareToolsController.saver.restore(encoded))
        try {
            assertEquals(ShareImageMode.PAGES, roundTrip.imageMode)
            assertTrue(roundTrip.hideBranding && roundTrip.preview && roundTrip.generatedWallpaper)
            assertEquals(false, roundTrip.personalizedChoice)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(MessageShareToolsController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = MessageShareToolsController()
        val b = MessageShareToolsController()
        try {
            a.beginExport()
            b.setHideBranding(true)
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.hideBranding)
            assertNull(a.beginExport())
        } finally {
            a.close()
            b.close()
        }
    }
}
