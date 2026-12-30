package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and lifecycle tests for the Kotlin settings feedback /
 * deep-link state machine and controller (formerly Rust
 * `chat_ui::settings_feedback_state`, registry 36).
 *
 * Ported from the former Rust tests
 * (`default_and_loading_words_error_lifecycle`,
 * `speech_error_set_clear_blank_and_independent`,
 * `deep_link_marker_transitions_and_is_independent`,
 * `malformed_events_and_reset_close_are_safe`,
 * `restore_cleans_blanks_and_rejects_bad_shapes`) plus the former JNI-backed
 * controller tests (initial deep-link seeding, restore precedence, closed flag,
 * Saver, independent controllers).
 */
class SettingsFeedbackStateControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"loadingWordsError":null,"speechError":null,"deepLinkKey":"root"}"""
    }

    private fun SettingsFeedbackStateDto.applyJson(json: String): SettingsFeedbackStateDto? =
        parseSettingsFeedbackEvent(json)?.let { apply(it) }

    private fun SettingsFeedbackStateDto.toJson(): String =
        SettingsFeedbackStateJson.encodeToString(SettingsFeedbackStateDto.serializer(), this)

    private fun restore(json: String): SettingsFeedbackStateDto? = decodeSettingsFeedbackState(json)

    private fun applyChecked(state: SettingsFeedbackStateDto, json: String): SettingsFeedbackStateDto {
        val next = requireNotNull(state.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Rust test ports ──────────────────────────────────────────────────────

    @Test
    fun defaultAndLoadingWordsErrorLifecycle() {
        val state = SettingsFeedbackStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertEquals(SETTINGS_DEEP_LINK_ROOT, state.deepLinkKey)
        assertTrue(state.invariantsHold())

        val failed = applyChecked(
            state,
            """{"type":"failLoadingWords","message":"Disk full"}""",
        )
        assertEquals(
            """{"loadingWordsError":"Disk full","speechError":null,"deepLinkKey":"root"}""",
            failed.toJson(),
        )
        val replaced = applyChecked(
            failed,
            """{"type":"failLoadingWords","message":"Read failed"}""",
        )
        assertEquals("Read failed", replaced.loadingWordsError)
        val cleared = applyChecked(replaced, """{"type":"clearLoadingWordsError"}""")
        assertEquals(state, cleared)
        assertEquals(cleared, applyChecked(cleared, """{"type":"clearLoadingWordsError"}"""))
        // Blank failure message clears instead of storing empty text.
        val blank = applyChecked(failed, """{"type":"failLoadingWords","message":"   "}""")
        assertNull(blank.loadingWordsError)
        // Repeated success-clear is harmless and does not touch other fields.
        val withSpeech = applyChecked(
            failed,
            """{"type":"showSpeechError","message":"TTS unavailable"}""",
        )
        val clearedWords = applyChecked(withSpeech, """{"type":"clearLoadingWordsError"}""")
        assertNull(clearedWords.loadingWordsError)
        assertEquals("TTS unavailable", clearedWords.speechError)
    }

    @Test
    fun speechErrorSetClearBlankAndIndependent() {
        val state = SettingsFeedbackStateDto()
        val failed = applyChecked(state, """{"type":"showSpeechError","message":"No TTS engine"}""")
        assertEquals(
            """{"loadingWordsError":null,"speechError":"No TTS engine","deepLinkKey":"root"}""",
            failed.toJson(),
        )
        // Playback/selection/preview/stop/disable all send clearSpeechError.
        val playing = applyChecked(failed, """{"type":"clearSpeechError"}""")
        assertEquals(state, playing)
        assertEquals(playing, applyChecked(playing, """{"type":"clearSpeechError"}"""))
        // A later error replaces the previous text; blank clears.
        val second = applyChecked(failed, """{"type":"showSpeechError","message":"Synthesis failed"}""")
        assertEquals("Synthesis failed", second.speechError)
        val blank = applyChecked(failed, """{"type":"showSpeechError","message":"  "}""")
        assertNull(blank.speechError)
        // Loading-words error and deep-link marker are untouched by speech events.
        val withWords = applyChecked(
            applyChecked(state, """{"type":"failLoadingWords","message":"Load failed"}"""),
            """{"type":"rememberDeepLink","key":"image_api"}""",
        )
        val speech = applyChecked(withWords, """{"type":"showSpeechError","message":"TTS unavailable"}""")
        assertEquals("Load failed", speech.loadingWordsError)
        assertEquals(SETTINGS_DEEP_LINK_IMAGE_API, speech.deepLinkKey)
        val cleared = applyChecked(speech, """{"type":"clearSpeechError"}""")
        assertEquals("Load failed", cleared.loadingWordsError)
        assertEquals(SETTINGS_DEEP_LINK_IMAGE_API, cleared.deepLinkKey)
    }

    @Test
    fun deepLinkMarkerTransitionsAndIsIndependent() {
        val state = SettingsFeedbackStateDto()
        for ((wire, expected) in listOf(
            "image_api" to SETTINGS_DEEP_LINK_IMAGE_API,
            "api_profiles" to SETTINGS_DEEP_LINK_API_PROFILES,
            "root" to SETTINGS_DEEP_LINK_ROOT,
            "image_api" to SETTINGS_DEEP_LINK_IMAGE_API,
        )) {
            val next = applyChecked(state, """{"type":"rememberDeepLink","key":"$wire"}""")
            assertEquals(expected, next.deepLinkKey)
            assertNull(next.speechError)
            assertNull(next.loadingWordsError)
        }
        val image = applyChecked(state, """{"type":"rememberDeepLink","key":"image_api"}""")
        val profiles = applyChecked(image, """{"type":"rememberDeepLink","key":"api_profiles"}""")
        assertEquals(SETTINGS_DEEP_LINK_API_PROFILES, profiles.deepLinkKey)
        // Re-remembering the same key is idempotent.
        assertEquals(
            profiles,
            applyChecked(profiles, """{"type":"rememberDeepLink","key":"api_profiles"}"""),
        )
        // Other feedback events leave the marker alone.
        val error = applyChecked(profiles, """{"type":"failLoadingWords","message":"boom"}""")
        assertEquals(SETTINGS_DEEP_LINK_API_PROFILES, error.deepLinkKey)
    }

    @Test
    fun malformedEventsAndResetCloseAreSafe() {
        val dirty = applyChecked(
            applyChecked(
                applyChecked(
                    SettingsFeedbackStateDto(),
                    """{"type":"failLoadingWords","message":"boom"}""",
                ),
                """{"type":"showSpeechError","message":"tts"}""",
            ),
            """{"type":"rememberDeepLink","key":"api_profiles"}""",
        )
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"failLoadingWords"}""",
            """{"type":"failLoadingWords","message":7}""",
            """{"type":"failLoadingWords","message":null}""",
            """{"type":"showSpeechError"}""",
            """{"type":"showSpeechError","message":false}""",
            """{"type":"rememberDeepLink"}""",
            """{"type":"rememberDeepLink","key":"settings"}""",
            """{"type":"rememberDeepLink","key":true}""",
            "[]",
            "null",
            "",
            "not json",
        )) {
            assertNull("bad event must be rejected: $bad", dirty.applyJson(bad))
            assertEquals("rejected event must not mutate the receiver", dirty, dirty.normalized())
        }
        // Unknown fields on valid events are ignored; events still apply.
        val shown = applyChecked(
            dirty,
            """{"type":"showSpeechError","message":"new","future":1}""",
        )
        assertEquals("new", shown.speechError)
        assertEquals(SETTINGS_DEEP_LINK_API_PROFILES, shown.deepLinkKey)
        val remembered = applyChecked(
            shown,
            """{"type":"rememberDeepLink","key":"root","future":1}""",
        )
        assertEquals(SETTINGS_DEEP_LINK_ROOT, remembered.deepLinkKey)
        assertEquals("boom", remembered.loadingWordsError)
        for (kind in listOf("reset", "close")) {
            val cleared = applyChecked(dirty, """{"type":"$kind"}""")
            assertEquals(SettingsFeedbackStateDto(), cleared)
            assertEquals(DEFAULT_JSON, cleared.toJson())
            assertEquals(cleared, applyChecked(cleared, """{"type":"$kind"}"""))
        }
    }

    @Test
    fun restoreCleansBlanksAndRejectsBadShapes() {
        for (blank in listOf("  ", "\t\n", "{}", DEFAULT_JSON)) {
            assertEquals(SettingsFeedbackStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            """{"loadingWordsError":7}""",
            """{"speechError":false}""",
            """{"deepLinkKey":"settings"}""",
            """{"deepLinkKey":true}""",
            """{"deepLinkKey":null}""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        val cleaned = restore(
            """{"loadingWordsError":"  ","speechError":"   ","deepLinkKey":"image_api","future":1}""",
        )
        assertNull(cleaned?.loadingWordsError)
        assertNull(cleaned?.speechError)
        assertEquals(SETTINGS_DEEP_LINK_IMAGE_API, cleaned?.deepLinkKey)
        val restored = restore(
            """{"loadingWordsError":"Load failed","speechError":"TTS unavailable","deepLinkKey":"api_profiles"}""",
        )
        assertEquals(
            """{"loadingWordsError":"Load failed","speechError":"TTS unavailable","deepLinkKey":"api_profiles"}""",
            restored?.toJson(),
        )
        assertTrue(restored?.invariantsHold() == true)
    }

    // ── Deep-link first-frame behaviour ──────────────────────────────────────

    @Test
    fun freshControllerSeedsEntryDeepLinkKeySoFirstFrameNeverNavigates() {
        for ((initial, expected) in listOf(
            "root" to "root",
            "image_api" to "image_api",
            "api_profiles" to "api_profiles",
            "settings" to "root",
            "" to "root",
        )) {
            val controller = SettingsFeedbackStateController(initialDeepLinkKey = initial)
            try {
                // The seeded marker already equals the normalized entry key, so
                // `SettingsScreen`'s LaunchedEffect sees equal keys on its first
                // composition and does not navigate/reset the page.
                assertEquals(expected, controller.deepLinkKey)
                assertEquals(expected, deepLinkKeyWire(initial))
                assertEquals(
                    """{"loadingWordsError":null,"speechError":null,"deepLinkKey":"$expected"}""",
                    controller.saveJson(),
                )
            } finally {
                controller.close()
            }
        }

        // Simulate the consumer's only-on-change effect: the first composition
        // with the seeded key must not navigate, a later key change must.
        val controller = SettingsFeedbackStateController(initialDeepLinkKey = "image_api")
        try {
            var entryKey = "image_api"
            var navigations = 0
            fun onEntryKeyChanged(newKey: String) {
                entryKey = newKey
                if (entryKey != controller.deepLinkKey) {
                    navigations++
                    controller.rememberDeepLink(entryKey)
                }
            }
            onEntryKeyChanged("image_api") // first composition
            assertEquals(0, navigations)
            onEntryKeyChanged("api_profiles") // later deep-link change
            assertEquals(1, navigations)
            assertEquals("api_profiles", controller.deepLinkKey)
            onEntryKeyChanged("api_profiles") // unchanged recomposition
            assertEquals(1, navigations)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoredDeepLinkMarkerWinsOverInitialKeyAndClosedControllerIsIdempotent() {
        val restored = SettingsFeedbackStateController(
            initialDeepLinkKey = "image_api",
            restoreJson = """{"loadingWordsError":"old","speechError":"tts","deepLinkKey":"api_profiles"}""",
        )
        try {
            // Restored deep-link marker wins over initialDeepLinkKey, so the
            // recreated Activity does not reset its restored page on frame one.
            assertEquals("api_profiles", restored.deepLinkKey)
            assertEquals("old", restored.loadingWordsError)
            assertEquals("tts", restored.speechError)
        } finally {
            restored.close()
        }
        val initialIgnoredOnCorruptRestore = SettingsFeedbackStateController(
            initialDeepLinkKey = "image_api",
            restoreJson = "not json",
        )
        try {
            // A non-null restoreJson is authoritative even when corrupt: it falls
            // back to defaults and the entry flag is not applied on top.
            assertEquals(DEFAULT_JSON, initialIgnoredOnCorruptRestore.saveJson())
        } finally {
            initialIgnoredOnCorruptRestore.close()
        }

        val controller = SettingsFeedbackStateController()
        try {
            controller.rememberDeepLink("image_api")
            controller.rememberDeepLink("api_profiles")
            assertEquals("api_profiles", controller.deepLinkKey)
            assertEquals(controller.state, controller.rememberDeepLink("api_profiles"))
            controller.rememberDeepLink("root")
            assertEquals("root", controller.deepLinkKey)
            // The typed API coerces unknown legacy keys to root (wire dispatch
            // itself rejects them, covered above).
            controller.rememberDeepLink("settings")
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

    // ── Controller lifecycle (former JNI-backed tests) ───────────────────────

    @Test
    fun defaultControllerLifecycleAndWire() {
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
            controller.failLoadingWords("   ")
            assertNull(controller.loadingWordsError)
            controller.failLoadingWords("boom")
            controller.showSpeechError("TTS unavailable")
            controller.clearLoadingWordsError()
            assertNull(controller.loadingWordsError)
            assertEquals("TTS unavailable", controller.speechError)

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
            controller.showSpeechError("   ")
            assertNull(controller.speechError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsControllerRestoreSaverAndIndependentControllers() {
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
            assertNull(controller.dispatch("null"))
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
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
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
            // A recreated controller restores the saved marker, not its default.
            assertEquals(encoded, roundTrip.saveJson())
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
