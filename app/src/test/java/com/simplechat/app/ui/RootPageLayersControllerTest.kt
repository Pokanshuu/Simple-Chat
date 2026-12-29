package com.simplechat.app.ui

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.ui.shell.ShellRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behaviour tests for the Kotlin root page-layer state machine and
 * its controller (formerly Rust `chat_ui::page_layers`, registry 25).
 *
 * Ported from the former Rust `page_layers` tests (default/initial routes,
 * opening/switching/closing overlays, warm-up guard, reset/close, restore
 * normalization and bad shapes) plus the former JNI-backed controller tests
 * (DTO wire shape, Saver round-trip, independent controllers). The JSON event
 * protocol tests (`unknown` type / missing route / wrong route type) are no
 * longer applicable because events are typed Kotlin values.
 */
class RootPageLayersControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"overlayShowing":false,"overlayIsFavorites":false,"settingsMounted":false,"favoritesMounted":false}"""
        const val SETTINGS_JSON =
            """{"overlayShowing":true,"overlayIsFavorites":false,"settingsMounted":true,"favoritesMounted":false}"""
        const val FAVORITES_JSON =
            """{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":true}"""
        const val HIDDEN_SETTINGS_JSON =
            """{"overlayShowing":false,"overlayIsFavorites":false,"settingsMounted":true,"favoritesMounted":false}"""
    }

    private fun apply(state: PageLayersStateDto, event: PageLayersEvent): PageLayersStateDto {
        val next = state.apply(event)
        assertTrue("invariant broken by $event: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    private fun allEvents(): List<PageLayersEvent> = listOf(
        PageLayersEvent.Initialize(ShellRoute.Chat),
        PageLayersEvent.Initialize(ShellRoute.Favorites),
        PageLayersEvent.Initialize(ShellRoute.Settings),
        PageLayersEvent.Initialize(ShellRoute.ImageSettings),
        PageLayersEvent.Initialize(ShellRoute.ApiSettings),
        PageLayersEvent.OpenOverlay(ShellRoute.Chat),
        PageLayersEvent.OpenOverlay(ShellRoute.Favorites),
        PageLayersEvent.OpenOverlay(ShellRoute.Settings),
        PageLayersEvent.OpenOverlay(ShellRoute.ImageSettings),
        PageLayersEvent.OpenOverlay(ShellRoute.ApiSettings),
        PageLayersEvent.CloseOverlay,
        PageLayersEvent.WarmSettings,
        PageLayersEvent.WarmFavorites,
        PageLayersEvent.Reset,
        PageLayersEvent.Close,
    )

    @Test
    fun defaultDtoAndStartupRoutesMatchRustWire() {
        assertEquals(DEFAULT_JSON, PageLayersJson.encodeToString(PageLayersStateDto.serializer(), PageLayersStateDto()))
        assertEquals(
            PageLayersStateDto(),
            PageLayersJson.decodeFromString(PageLayersStateDto.serializer(), DEFAULT_JSON),
        )

        val controller = RootPageLayersController()
        assertEquals(DEFAULT_JSON, controller.saveJson())
        assertFalse(
            controller.overlayShowing || controller.overlayIsFavorites ||
                controller.settingsMounted || controller.favoritesMounted,
        )

        controller.initialize(ShellRoute.Settings)
        assertEquals(SETTINGS_JSON, controller.saveJson())
        assertTrue(controller.overlayShowing && !controller.overlayIsFavorites && controller.settingsMounted)
        assertFalse(controller.favoritesMounted)

        for (route in listOf(ShellRoute.ImageSettings, ShellRoute.ApiSettings)) {
            val state = apply(PageLayersStateDto(), PageLayersEvent.Initialize(route))
            assertEquals(SETTINGS_JSON, state.toJson())
            assertTrue(state.overlayShowing && !state.overlayIsFavorites && state.settingsMounted)
            assertFalse(state.favoritesMounted)
        }

        controller.initialize(ShellRoute.Favorites)
        assertEquals(FAVORITES_JSON, controller.saveJson())
        controller.initialize(ShellRoute.Chat)
        assertEquals(DEFAULT_JSON, controller.saveJson())

        // Every route is handled; the DTO defaults and field order stay locked.
        assertEquals(ShellRoute.entries.size, 5)
        val default = PageLayersStateDto()
        assertTrue(default.invariantsHold())
    }

    @Test
    fun openingSwitchingAndClosingOverlaysKeepMountFlags() {
        val controller = RootPageLayersController()
        controller.openOverlay(ShellRoute.Settings)
        assertTrue(controller.overlayShowing && !controller.overlayIsFavorites)
        assertTrue(controller.settingsMounted && !controller.favoritesMounted)

        controller.openOverlay(ShellRoute.Favorites)
        assertTrue(controller.overlayShowing && controller.overlayIsFavorites)
        assertTrue(controller.settingsMounted && controller.favoritesMounted)

        // Chat is not an overlay: state unchanged.
        val before = controller.state
        assertEquals(before, controller.openOverlay(ShellRoute.Chat))

        controller.closeOverlay()
        assertFalse(controller.overlayShowing)
        // Closing only clears showing; last kind and mounts stay.
        assertTrue(controller.overlayIsFavorites && controller.favoritesMounted && controller.settingsMounted)
        assertEquals(
            """{"overlayShowing":false,"overlayIsFavorites":true,"settingsMounted":true,"favoritesMounted":true}""",
            controller.saveJson(),
        )
        assertEquals("closing again is a no-op", controller.state, controller.closeOverlay())

        controller.openOverlay(ShellRoute.ApiSettings)
        assertTrue(controller.overlayShowing && !controller.overlayIsFavorites)
        assertEquals(
            """{"overlayShowing":true,"overlayIsFavorites":false,"settingsMounted":true,"favoritesMounted":true}""",
            controller.saveJson(),
        )

        // Opening image settings from a hidden favorites state keeps the last kind updated.
        val reopened = apply(
            PageLayersStateDto(overlayIsFavorites = true, favoritesMounted = true),
            PageLayersEvent.OpenOverlay(ShellRoute.ImageSettings),
        )
        assertTrue(reopened.overlayShowing && !reopened.overlayIsFavorites)
        assertTrue(reopened.settingsMounted && reopened.favoritesMounted)
    }

    @Test
    fun warmUpMountsSettingsThenFavoritesWithShowingGuard() {
        val controller = RootPageLayersController()
        controller.warmSettings()
        assertTrue(controller.settingsMounted)
        assertFalse(controller.favoritesMounted)
        controller.warmFavorites()
        assertTrue(controller.settingsMounted && controller.favoritesMounted)

        controller.reset()
        // During a Favorites overlay, warmSettings must not mount settings.
        controller.openOverlay(ShellRoute.Favorites)
        controller.warmSettings()
        assertFalse(controller.settingsMounted)
        assertTrue(controller.favoritesMounted)
        // warmFavorites is always allowed while an overlay shows.
        val base = PageLayersStateDto(overlayShowing = true, overlayIsFavorites = false, settingsMounted = true)
        val warmed = apply(base, PageLayersEvent.WarmFavorites)
        assertTrue(warmed.settingsMounted && warmed.favoritesMounted)
        // Opening Settings marks it mounted and switches the kind.
        controller.openOverlay(ShellRoute.Settings)
        assertTrue(controller.settingsMounted && !controller.overlayIsFavorites)
    }

    @Test
    fun warmUpFromChatStateAndResetAndCloseClearAllFlags() {
        val base = PageLayersStateDto()
        // Reset from a non-default state clears everything.
        val fresh = apply(PageLayersStateDto(overlayShowing = true, overlayIsFavorites = true, favoritesMounted = true), PageLayersEvent.Reset)
        assertEquals(base, fresh)

        val warmed = apply(base, PageLayersEvent.WarmSettings)
        assertTrue(warmed.settingsMounted && !warmed.favoritesMounted)
        val both = apply(warmed, PageLayersEvent.WarmFavorites)
        assertTrue(both.settingsMounted && both.favoritesMounted)

        // Reset/close clear all four flags idempotently.
        for (kind in listOf(PageLayersEvent.Reset, PageLayersEvent.Close)) {
            val cleared = apply(both, kind)
            assertEquals(base, cleared)
            assertEquals(cleared, apply(cleared, kind))
        }
    }

    @Test
    fun resetClearsFlagsAndKeepsControllerUsable() {
        val controller = RootPageLayersController()
        controller.openOverlay(ShellRoute.Favorites)
        controller.reset()
        assertEquals(DEFAULT_JSON, controller.saveJson())
        controller.reset()
        assertEquals(DEFAULT_JSON, controller.saveJson())
        assertFalse(controller.overlayShowing || controller.settingsMounted || controller.favoritesMounted)

        // The controller stays usable after reset.
        controller.warmSettings()
        assertTrue(controller.settingsMounted)
        controller.dispatch(PageLayersEvent.Close)
        assertEquals(DEFAULT_JSON, controller.saveJson())
    }

    @Test
    fun applyNormalizesInconsistentInputsAndPreservesHiddenState() {
        // Showing a Favorites overlay without its mount flag is repaired on the next event.
        val staleFavorites = PageLayersStateDto(overlayShowing = true, overlayIsFavorites = true)
        assertFalse("inconsistent raw state", staleFavorites.invariantsHold())
        val closed = apply(staleFavorites, PageLayersEvent.CloseOverlay)
        assertTrue(closed.favoritesMounted && !closed.settingsMounted && !closed.overlayShowing)
        assertTrue(closed.overlayIsFavorites)

        // Opening chat is a no-op on a valid state, but still normalizes a stale one first.
        val valid = PageLayersStateDto(overlayShowing = true, overlayIsFavorites = true, settingsMounted = true, favoritesMounted = true)
        assertEquals(valid, apply(valid, PageLayersEvent.OpenOverlay(ShellRoute.Chat)))
        val staleSettings = PageLayersStateDto(overlayShowing = true, overlayIsFavorites = false, favoritesMounted = true)
        assertFalse(staleSettings.invariantsHold())
        val repaired = apply(staleSettings, PageLayersEvent.OpenOverlay(ShellRoute.Chat))
        assertTrue(repaired.overlayShowing && !repaired.overlayIsFavorites)
        assertTrue(repaired.settingsMounted && repaired.favoritesMounted)

        // Hidden state preserves the last overlay kind and the independent mount flags.
        val hidden = PageLayersStateDto(overlayShowing = false, overlayIsFavorites = true, settingsMounted = true)
        assertEquals(hidden, apply(hidden, PageLayersEvent.CloseOverlay))
        val warmed = apply(hidden, PageLayersEvent.WarmFavorites)
        assertTrue(warmed.favoritesMounted && warmed.settingsMounted && !warmed.overlayShowing)
        assertTrue(warmed.overlayIsFavorites)

        // Reset/Close always land on the default snapshot regardless of raw flags.
        for (raw in listOf(staleFavorites, staleSettings, hidden, valid)) {
            assertEquals(PageLayersStateDto(), apply(raw, PageLayersEvent.Reset))
            assertEquals(PageLayersStateDto(), apply(raw, PageLayersEvent.Close))
        }
    }

    @Test
    fun everyEventFromEveryRawStateHoldsInvariants() {
        val flags = listOf(false, true)
        for (showing in flags) for (isFavorites in flags) for (settingsMounted in flags) for (favoritesMounted in flags) {
            val raw = PageLayersStateDto(showing, isFavorites, settingsMounted, favoritesMounted)
            for (event in allEvents()) {
                val next = apply(raw, event)
                assertEquals("idempotent normalization for $raw / $event", next, next.normalized())
            }
        }
        // Invariant predicate itself rejects every raw state with a showing but unmounted layer.
        assertTrue(PageLayersStateDto(overlayShowing = true, overlayIsFavorites = false, settingsMounted = true).invariantsHold())
        assertTrue(PageLayersStateDto(overlayShowing = true, overlayIsFavorites = true, favoritesMounted = true).invariantsHold())
        assertFalse(PageLayersStateDto(overlayShowing = true, overlayIsFavorites = true).invariantsHold())
        assertFalse(PageLayersStateDto(overlayShowing = true, overlayIsFavorites = false).invariantsHold())
        // Showing an overlay via OpenOverlay mounts its layer from any raw state.
        for (route in listOf(ShellRoute.Favorites, ShellRoute.Settings, ShellRoute.ImageSettings, ShellRoute.ApiSettings)) {
            val next = apply(PageLayersStateDto(), PageLayersEvent.OpenOverlay(route))
            assertTrue(next.overlayShowing)
            assertTrue(if (next.overlayIsFavorites) next.favoritesMounted else next.settingsMounted)
        }
    }

    @Test
    fun restoreNormalizesMountGuaranteesAndRejectsBadShapes() {
        for (blank in listOf("  ", "\t\n", "{}", DEFAULT_JSON)) {
            val restored = RootPageLayersController(restoreJson = blank)
            assertEquals("fallback for $blank", PageLayersStateDto(), restored.state)
            assertEquals(DEFAULT_JSON, restored.saveJson())
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            """{"overlayShowing":"yes"}""",
            """{"favoritesMounted":1}""",
            """{"overlayShowing":1}""",
            """{"overlayIsFavorites":{"value":true}}""",
        )) {
            val fallback = RootPageLayersController(restoreJson = bad)
            assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
            assertTrue(fallback.state.invariantsHold())
        }
        // Note: `[]`, wrong types and non-object JSON fall back to defaults here;
        // the former Rust `restore` returned an error and the bridge did the same.

        // Showing an overlay while missing its mount flag: restore guarantees the mount flag.
        val favorites = RootPageLayersController(
            restoreJson = """{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":false,"future":1}""",
        )
        assertTrue(favorites.overlayShowing && favorites.overlayIsFavorites && favorites.favoritesMounted)
        assertFalse(favorites.settingsMounted)
        assertTrue(favorites.initialize(ShellRoute.Settings).settingsMounted)

        val settings = RootPageLayersController(
            restoreJson = """{"overlayShowing":true,"overlayIsFavorites":false,"settingsMounted":false,"favoritesMounted":true}""",
        )
        assertTrue(settings.settingsMounted && settings.favoritesMounted && !settings.overlayIsFavorites)

        // Hidden state preserves the last overlay kind and mounts as-is.
        assertEquals(PageLayersStateDto(settingsMounted = true), apply(PageLayersStateDto(), PageLayersEvent.WarmSettings))
        val hiddenRestored = RootPageLayersController(
            restoreJson = """{"overlayShowing":false,"overlayIsFavorites":true,"settingsMounted":true,"favoritesMounted":false}""",
        )
        assertEquals(
            """{"overlayShowing":false,"overlayIsFavorites":true,"settingsMounted":true,"favoritesMounted":false}""",
            hiddenRestored.saveJson(),
        )
        assertTrue(hiddenRestored.state.invariantsHold())
    }

    @Test
    fun saverRoundTripsAndRestoresCorruptInput() {
        val saved = RootPageLayersController(initialRoute = ShellRoute.ApiSettings)
        val encoded = saved.saveJson()
        assertEquals(SETTINGS_JSON, encoded)

        // Companion Saver, companion restore and primary constructor all round-trip.
        val fromSaver = checkNotNull(RootPageLayersController.saver.restore(encoded))
        assertTrue(fromSaver.overlayShowing && fromSaver.settingsMounted)
        assertFalse(fromSaver.overlayIsFavorites)
        assertEquals(encoded, fromSaver.saveJson())

        val fromRestore = RootPageLayersController.restore(encoded)
        assertEquals(encoded, fromRestore.saveJson())
        val fromCtor = RootPageLayersController(restoreJson = encoded)
        assertEquals(encoded, fromCtor.saveJson())

        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        val savedAgain = with(RootPageLayersController.saver) { with(scope) { save(saved) } }
        assertEquals(encoded, savedAgain)

        // A restored controller is a fresh, independent state machine.
        fromRestore.closeOverlay()
        assertEquals(HIDDEN_SETTINGS_JSON, fromRestore.saveJson())
        assertEquals(encoded, RootPageLayersController.restore(encoded).saveJson())
        assertEquals(encoded, saved.saveJson())

        // Corrupt, blank and missing saved input all restore to defaults.
        for (bad in listOf("", "  ", "[]", "{not json", """{"overlayShowing":"yes"}""")) {
            val fallback = checkNotNull(RootPageLayersController.saver.restore(bad))
            assertNotNull(fallback)
            assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
            assertEquals("fallback for $bad", PageLayersStateDto(), fallback.state)
        }
        assertEquals(DEFAULT_JSON, RootPageLayersController.restore(null).saveJson())

        // Re-creating from a saved default is equivalent to a fresh controller.
        val fresh = RootPageLayersController(restoreJson = DEFAULT_JSON)
        assertFalse(fresh.overlayShowing || fresh.settingsMounted || fresh.favoritesMounted)
        fresh.initialize(ShellRoute.Favorites)
        assertEquals(FAVORITES_JSON, fresh.saveJson())
    }

    @Test
    fun controllersOwnIndependentState() {
        val a = RootPageLayersController(initialRoute = ShellRoute.Settings)
        val b = RootPageLayersController()
        b.openOverlay(ShellRoute.Favorites)
        assertEquals(SETTINGS_JSON, a.saveJson())
        assertEquals(FAVORITES_JSON, b.saveJson())
        assertTrue(b.overlayIsFavorites && b.favoritesMounted)
        assertFalse(a.overlayIsFavorites || a.favoritesMounted)

        // Mutating one controller must not leak into the other.
        a.closeOverlay()
        assertFalse(a.overlayShowing)
        assertEquals(HIDDEN_SETTINGS_JSON, a.saveJson())
        assertTrue(b.overlayShowing && b.overlayIsFavorites)
        b.reset()
        assertEquals(DEFAULT_JSON, b.saveJson())
        assertEquals(HIDDEN_SETTINGS_JSON, a.saveJson())

        // A previously closed/cleared controller keeps accepting events.
        b.warmSettings()
        assertEquals(HIDDEN_SETTINGS_JSON, b.saveJson())
        a.initialize(ShellRoute.Favorites)
        assertEquals(FAVORITES_JSON, a.saveJson())
    }

    /** Serializes this snapshot with the saved-state JSON dialect. */
    private fun PageLayersStateDto.toJson(): String =
        PageLayersJson.encodeToString(PageLayersStateDto.serializer(), this)
}
