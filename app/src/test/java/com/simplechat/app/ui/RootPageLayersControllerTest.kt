package com.simplechat.app.ui

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import com.simplechat.app.ui.shell.ShellRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::page_layers` (registry 25). */
class RootPageLayersControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"overlayShowing":false,"overlayIsFavorites":false,"settingsMounted":false,"favoritesMounted":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native page-layer tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultDtoAndStartupRoutesMatchRustWire() {
        requireNative()
        assertEquals(
            DEFAULT_JSON,
            PageLayersJson.encodeToString(PageLayersStateDto.serializer(), PageLayersStateDto()),
        )
        assertEquals(
            PageLayersStateDto(),
            PageLayersJson.decodeFromString(PageLayersStateDto.serializer(), DEFAULT_JSON),
        )
        val controller = RootPageLayersController()
        try {
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertFalse(controller.overlayShowing || controller.overlayIsFavorites || controller.settingsMounted || controller.favoritesMounted)

            controller.initialize(ShellRoute.Settings)
            assertEquals(
                """{"overlayShowing":true,"overlayIsFavorites":false,"settingsMounted":true,"favoritesMounted":false}""",
                controller.saveJson(),
            )
            controller.initialize(ShellRoute.ImageSettings)
            assertTrue(controller.overlayShowing && !controller.overlayIsFavorites && controller.settingsMounted)
            assertFalse(controller.favoritesMounted)
            controller.initialize(ShellRoute.ApiSettings)
            assertTrue(controller.overlayShowing && controller.settingsMounted)
            controller.initialize(ShellRoute.Favorites)
            assertEquals(
                """{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":true}""",
                controller.saveJson(),
            )
            controller.initialize(ShellRoute.Chat)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun openingSwitchingAndClosingOverlaysKeepMountFlags() {
        requireNative()
        val controller = RootPageLayersController()
        try {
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
            assertEquals(controller.state, controller.closeOverlay())

            controller.openOverlay(ShellRoute.ApiSettings)
            assertTrue(controller.overlayShowing && !controller.overlayIsFavorites)
        } finally {
            controller.close()
        }
    }

    @Test
    fun warmUpMountsSettingsThenFavoritesWithShowingGuard() {
        requireNative()
        val controller = RootPageLayersController()
        try {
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
            // warmFavorites is always allowed.
            controller.openOverlay(ShellRoute.Settings)
            assertTrue(controller.settingsMounted)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndClosedControllerBehaviour() {
        requireNative()
        val controller = RootPageLayersController()
        try {
            controller.openOverlay(ShellRoute.Favorites)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.initialize(ShellRoute.Settings))
            assertNull(controller.openOverlay(ShellRoute.Favorites))
            assertNull(controller.closeOverlay())
            assertNull(controller.warmSettings())
            assertNull(controller.warmFavorites())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertFalse(controller.overlayShowing || controller.settingsMounted || controller.favoritesMounted)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = RootPageLayersController()
        try {
            controller.openOverlay(ShellRoute.Favorites)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"openOverlay"}"""))
            assertNull(controller.dispatch("""{"type":"openOverlay","route":"nowhere"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored.
            assertEquals(before, controller.dispatch("""{"type":"warmFavorites","future":1}"""))
        } finally {
            controller.close()
        }

        val restored = RootPageLayersController(
            restoreJson = """{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":false,"future":1}""",
        )
        try {
            // Restore guarantees the mounted flag for the showing overlay.
            assertTrue(restored.overlayShowing && restored.overlayIsFavorites && restored.favoritesMounted)
            assertFalse(restored.settingsMounted)
            assertTrue(restored.initialize(ShellRoute.Settings).let { it?.settingsMounted == true })
        } finally {
            restored.close()
        }
        for (bad in listOf("", "  ", "[]", "{not json")) {
            val fallback = RootPageLayersController(restoreJson = bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = RootPageLayersController(initialRoute = ShellRoute.ApiSettings)
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(RootPageLayersController.saver.restore(encoded))
        try {
            assertTrue(roundTrip.overlayShowing && roundTrip.settingsMounted)
            assertFalse(roundTrip.overlayIsFavorites)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(RootPageLayersController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = RootPageLayersController(initialRoute = ShellRoute.Settings)
        val b = RootPageLayersController()
        try {
            b.openOverlay(ShellRoute.Favorites)
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertTrue(b.overlayIsFavorites && b.favoritesMounted)
            assertNull(a.openOverlay(ShellRoute.Favorites))
        } finally {
            a.close()
            b.close()
        }
    }
}
