package com.simplechat.app.ui.shell

import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust shell state
 * machine.
 *
 * The DTO/wire tests run everywhere. The controller tests exercise the real
 * `android-bridge` JNI library and therefore only run where NativeCore is
 * enabled (the `:android-app` module); the legacy `:app` module (RUST_ENABLED =
 * false) skips them via JUnit assumptions.
 */
class ShellControllerTest {
    private companion object {
        // Byte-for-byte shape locked in `crates/chat-ui/src/shell.rs`
        // (`default_state_json_is_locked`). Field order, camelCase names, the
        // explicit null and the two `true` defaults must all match Rust.
        const val DEFAULT_JSON =
            """{"route":"chat","settingsEntry":"root","searchMode":false,"readingSearchResult":false,"selectedSearchResultKey":null,"searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"""

        const val SEARCH_JSON =
            """{"route":"chat","settingsEntry":"root","searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false,"pinnedGroupExpanded":false,"openingSearchResult":false}"""

        const val SETTINGS_JSON =
            """{"route":"image_settings","settingsEntry":"image_api","searchMode":false,"readingSearchResult":false,"selectedSearchResultKey":null,"searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"""
    }

    private fun requireNative() {
        assumeTrue("NativeCore.enabled=false in this module; native shell tests need RUST_ENABLED=true", NativeCore.enabled)
    }

    // ── DTO ↔ Rust wire contract (pure Kotlin, no native library) ────────────

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
        val dto = ShellStateDto()
        assertEquals(ShellRoute.Chat, dto.route)
        assertEquals(ShellSettingsEntry.Root, dto.settingsEntry)
        assertFalse(dto.searchMode)
        assertFalse(dto.readingSearchResult)
        assertNull(dto.selectedSearchResultKey)
        assertFalse(dto.searchWasDocked)
        assertTrue("wide sidebar defaults to visible like RootScreen", dto.wideSidebarVisible)
        assertTrue("pinned group defaults to expanded like RootScreen", dto.pinnedGroupExpanded)

        assertEquals(DEFAULT_JSON, ShellStateJson.encodeToString(ShellStateDto.serializer(), dto))
        assertEquals(dto, ShellStateJson.decodeFromString(ShellStateDto.serializer(), DEFAULT_JSON))
    }

    @Test
    fun wireNamesMatchRustSerdeNames() {
        assertEquals(
            listOf("chat", "favorites", "settings", "image_settings", "api_settings"),
            ShellRoute.entries.map { it.wire },
        )
        for (route in ShellRoute.entries) {
            assertEquals("\"${route.wire}\"", ShellStateJson.encodeToString(ShellRoute.serializer(), route))
        }
        assertEquals(
            listOf("root", "image_api", "api_profiles"),
            ShellSettingsEntry.entries.map { it.wire },
        )
        for (entry in ShellSettingsEntry.entries) {
            assertEquals("\"${entry.wire}\"", ShellStateJson.encodeToString(ShellSettingsEntry.serializer(), entry))
        }
    }

    @Test
    fun dtoDecodesRustSearchSnapshotExactly() {
        val state = ShellStateJson.decodeFromString(ShellStateDto.serializer(), SEARCH_JSON)
        assertEquals(ShellRoute.Chat, state.route)
        assertEquals(ShellSettingsEntry.Root, state.settingsEntry)
        assertTrue(state.searchMode)
        assertTrue(state.readingSearchResult)
        assertEquals("m-1", state.selectedSearchResultKey)
        assertTrue(state.searchWasDocked)
        assertFalse(state.wideSidebarVisible)
        assertFalse(state.pinnedGroupExpanded)
        assertEquals(SEARCH_JSON, ShellStateJson.encodeToString(ShellStateDto.serializer(), state))
    }

    @Test
    fun dtoDecodesSettingsSnapshotAndUnknownFutureFields() {
        val state = ShellStateJson.decodeFromString(ShellStateDto.serializer(), SETTINGS_JSON)
        assertEquals(ShellRoute.ImageSettings, state.route)
        assertEquals(ShellSettingsEntry.ImageApi, state.settingsEntry)
        assertEquals(SETTINGS_JSON, ShellStateJson.encodeToString(ShellStateDto.serializer(), state))

        // A newer Rust may add fields; an older Kotlin layer must still read it.
        val future = SETTINGS_JSON.replaceFirst("{", """{"futureField":{"nested":true},""")
        val decoded = ShellStateJson.decodeFromString(ShellStateDto.serializer(), future)
        assertEquals(state, decoded)
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun freshControllerStartsFromRustDefaultAndNativesSnapshotMatchesDto() {
        requireNative()
        ShellController().use { shell ->
            assertEquals(ShellStateDto(), shell.state)
            assertEquals(DEFAULT_JSON, shell.saveJson())
            assertFalse(shell.closed)
        }
    }

    @Test
    fun searchLifecycleMatchesRootScreenSemantics() {
        requireNative()
        ShellController().use { shell ->
            // onSearchClick(docked = true): searchMode=true, reading=false,
            // selected=null, searchWasDocked=true; the sidebar is untouched.
            val opened = shell.openSearch(docked = true)
            assertNotNull(opened)
            assertTrue(shell.state.searchMode)
            assertFalse(shell.state.readingSearchResult)
            assertNull(shell.state.selectedSearchResultKey)
            assertTrue(shell.state.searchWasDocked)
            assertTrue(shell.state.wideSidebarVisible)
            assertTrue(
                shell.saveJson().contains(
                    """"searchMode":true,"readingSearchResult":false,"selectedSearchResultKey":null,"searchWasDocked":true""",
                ),
            )

            // Selecting a result highlights it and enters reading mode.
            shell.selectSearchResult("m-1")
            assertTrue(shell.state.searchMode)
            assertTrue(shell.state.readingSearchResult)
            assertEquals("m-1", shell.state.selectedSearchResultKey)

            // Typing a new query clears the highlight and leaves reading mode,
            // but stays in search with the docked marker intact.
            shell.clearSelectedSearchResult()
            assertTrue(shell.state.searchMode)
            assertFalse(shell.state.readingSearchResult)
            assertNull(shell.state.selectedSearchResultKey)
            assertTrue(shell.state.searchWasDocked)

            // The user hid the wide sidebar; a docked search that exits restores it.
            shell.setWideSidebarVisible(false)
            assertFalse(shell.state.wideSidebarVisible)
            shell.selectSearchResult("m-2")
            shell.exitSearch()
            assertFalse(shell.state.searchMode)
            assertFalse(shell.state.readingSearchResult)
            assertNull(shell.state.selectedSearchResultKey)
            assertFalse(shell.state.searchWasDocked)
            assertTrue("docked search restores the sidebar on exit", shell.state.wideSidebarVisible)
        }
    }

    @Test
    fun nonDockedSearchDoesNotRestoreHiddenWideSidebar() {
        requireNative()
        ShellController().use { shell ->
            shell.openSearch(docked = false)
            assertTrue(shell.state.searchMode)
            assertFalse(shell.state.searchWasDocked)
            shell.setWideSidebarVisible(false)
            shell.exitSearch()
            assertFalse(shell.state.searchMode)
            assertFalse("a non-docked search must not reveal the wide sidebar", shell.state.wideSidebarVisible)
        }
    }

    @Test
    fun leavingChatExitsSearchAndRestoresDockedSidebar() {
        requireNative()
        ShellController().use { shell ->
            shell.openSearch(docked = true)
            shell.selectSearchResult("m-9")
            shell.setWideSidebarVisible(false)
            assertTrue(shell.state.searchMode && shell.state.searchWasDocked)

            // Opening settings while searching clears search (RootScreen cannot
            // reach this visually from the search panel, but restored/back paths
            // must not leave search residue on another page).
            shell.openSettings(ShellSettingsEntry.ImageApi)
            assertEquals(ShellRoute.ImageSettings, shell.state.route)
            assertEquals(ShellSettingsEntry.ImageApi, shell.state.settingsEntry)
            assertFalse(shell.state.searchMode)
            assertFalse(shell.state.readingSearchResult)
            assertNull(shell.state.selectedSearchResultKey)
            assertFalse(shell.state.searchWasDocked)
            assertTrue(shell.state.wideSidebarVisible)

            // And back to chat stays clean.
            shell.backToChat()
            assertEquals(ShellRoute.Chat, shell.state.route)
            assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)
            assertFalse(shell.state.searchMode)
        }
    }

    @Test
    fun routeEventsDriveRouteAndSettingsEntryTogether() {
        requireNative()
        ShellController().use { shell ->
            shell.navigate(ShellRoute.Favorites)
            assertEquals(ShellRoute.Favorites, shell.state.route)
            assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)

            shell.openSettings()
            assertEquals(ShellRoute.Settings, shell.state.route)
            assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)

            shell.openSettings(ShellSettingsEntry.ImageApi)
            assertEquals(ShellRoute.ImageSettings, shell.state.route)
            assertEquals(ShellSettingsEntry.ImageApi, shell.state.settingsEntry)

            shell.openSettings(ShellSettingsEntry.ApiProfiles)
            assertEquals(ShellRoute.ApiSettings, shell.state.route)
            assertEquals(ShellSettingsEntry.ApiProfiles, shell.state.settingsEntry)

            // `navigate` derives the same entry from the route.
            shell.navigate(ShellRoute.ImageSettings)
            assertEquals(ShellSettingsEntry.ImageApi, shell.state.settingsEntry)
            shell.navigate(ShellRoute.ApiSettings)
            assertEquals(ShellSettingsEntry.ApiProfiles, shell.state.settingsEntry)
            shell.navigate(ShellRoute.Settings)
            assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)

            shell.backToChat()
            assertEquals(ShellRoute.Chat, shell.state.route)
            assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)

            shell.openFavorites()
            assertEquals(ShellRoute.Favorites, shell.state.route)
            shell.backToChat()
            assertEquals(ShellRoute.Chat, shell.state.route)
        }
    }

    @Test
    fun readingAndDockedSettersMatchRustSemantics() {
        requireNative()
        ShellController().use { shell ->
            // setReadingSearchResult(true) enters search on chat and marks reading.
            shell.setReadingSearchResult(true)
            assertEquals(ShellRoute.Chat, shell.state.route)
            assertTrue(shell.state.searchMode)
            assertTrue(shell.state.readingSearchResult)
            assertNull(shell.state.selectedSearchResultKey)

            // Selecting then clearing reading drops the key with the flag.
            shell.selectSearchResult("m-3")
            shell.setReadingSearchResult(false)
            assertTrue(shell.state.searchMode)
            assertFalse(shell.state.readingSearchResult)
            assertNull(shell.state.selectedSearchResultKey)

            // A standalone docked marker implies search mode and is honored on exit.
            shell.exitSearch()
            shell.setWideSidebarVisible(false)
            shell.setSearchWasDocked(true)
            assertTrue(shell.state.searchMode)
            assertTrue(shell.state.searchWasDocked)
            assertEquals(ShellRoute.Chat, shell.state.route)
            shell.exitSearch()
            assertTrue(shell.state.wideSidebarVisible)
            assertFalse(shell.state.searchWasDocked)

            // false only clears the marker.
            shell.openSearch(docked = true)
            shell.setWideSidebarVisible(false)
            shell.setSearchWasDocked(false)
            assertTrue(shell.state.searchMode)
            assertFalse(shell.state.searchWasDocked)
            shell.exitSearch()
            assertFalse(shell.state.wideSidebarVisible)
        }
    }

    @Test
    fun selectingFromAnotherRouteLandsInChatSearch() {
        requireNative()
        ShellController().use { shell ->
            shell.openSettings(ShellSettingsEntry.ImageApi)
            assertNotEquals(ShellRoute.Chat, shell.state.route)
            shell.selectSearchResult("m-5")
            assertEquals(ShellRoute.Chat, shell.state.route)
            assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)
            assertTrue(shell.state.searchMode)
            assertTrue(shell.state.readingSearchResult)
            assertEquals("m-5", shell.state.selectedSearchResultKey)
            assertFalse(shell.state.searchWasDocked)
        }
    }

    @Test
    fun sidebarAndPinnedPreferencesToggleIndependently() {
        requireNative()
        ShellController().use { shell ->
            assertTrue(shell.state.wideSidebarVisible)
            assertTrue(shell.state.pinnedGroupExpanded)

            shell.toggleWideSidebar()
            assertFalse(shell.state.wideSidebarVisible)
            assertTrue(shell.state.pinnedGroupExpanded)
            shell.toggleWideSidebar()
            assertTrue(shell.state.wideSidebarVisible)

            shell.togglePinnedGroup()
            assertFalse(shell.state.pinnedGroupExpanded)
            assertTrue(shell.state.wideSidebarVisible)
            shell.setWideSidebarVisible(false)
            assertFalse(shell.state.wideSidebarVisible)
            assertFalse(shell.state.pinnedGroupExpanded)
            shell.setWideSidebarVisible(true)
            shell.togglePinnedGroup()
            assertTrue(shell.state.pinnedGroupExpanded)
            assertTrue(shell.state.wideSidebarVisible)

            // Pinned preference survives route changes and search exit.
            shell.togglePinnedGroup()
            shell.openSearch(docked = false)
            assertFalse(shell.state.pinnedGroupExpanded)
            shell.exitSearch()
            assertFalse(shell.state.pinnedGroupExpanded)
            shell.openFavorites()
            assertFalse(shell.state.pinnedGroupExpanded)
            shell.backToChat()
            assertFalse(shell.state.pinnedGroupExpanded)
        }
    }

    @Test
    fun rawDispatchAcceptsRustWireEventsAndRejectsInvalidOnes() {
        requireNative()
        ShellController().use { shell ->
            val opened = shell.dispatch("""{"type":"openSearch","docked":true}""")
            assertNotNull(opened)
            assertTrue(shell.state.searchMode)
            assertTrue(shell.state.searchWasDocked)

            val navigated = shell.dispatch("""{"type":"navigate","route":"settings"}""")
            assertEquals(ShellRoute.Settings, navigated?.route)
            assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)
            assertFalse("leaving chat exits search", shell.state.searchMode)

            val before = shell.state
            val beforeJson = shell.saveJson()
            for (bad in listOf(
                "", "not json", "{}", "[]",
                """{"type":"explode"}""",
                """{"type":"openSearch"}""", // missing `docked`
                """{"type":"openSearch","docked":"yes"}""",
                """{"type":"navigate","route":"nowhere"}""",
                """{"type":"navigate","route":"imageSettings"}""", // wrong dialect
                """{"type":"setWideSidebarVisible","value":1}""",
            )) {
                assertNull("event must be rejected: $bad", shell.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, shell.state)
                assertEquals("rejected event must not change native state: $bad", beforeJson, shell.saveJson())
            }
        }
    }

    @Test
    fun restoreRoundTripsThroughSaveJsonAndConstructor() {
        requireNative()
        val saved = ShellController().use { original ->
            original.openSettings(ShellSettingsEntry.ApiProfiles)
            original.togglePinnedGroup()
            original.setWideSidebarVisible(false)
            val json = original.saveJson()
            assertTrue(json.contains(""""route":"api_settings","settingsEntry":"api_profiles""""))
            json
        }

        // Companion factory.
        ShellController.restore(saved).use { restored ->
            assertEquals(ShellRoute.ApiSettings, restored.state.route)
            assertEquals(ShellSettingsEntry.ApiProfiles, restored.state.settingsEntry)
            assertTrue(restored.state.pinnedGroupExpanded.not())
            assertFalse(restored.state.wideSidebarVisible)
            assertEquals(saved, restored.saveJson())
        }
        // Primary constructor.
        ShellController(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
        }
        // Restoring from the saved JSON is a fresh, independent state machine.
        ShellController.restore(saved).use { restored ->
            restored.backToChat()
            assertEquals(ShellRoute.Chat, restored.state.route)
            assertEquals(saved, ShellController.restore(saved).use { it.saveJson() })
        }
    }

    @Test
    fun corruptOrMissingRestoreFallsBackToRustDefaults() {
        requireNative()
        for (bad in listOf(
            null,
            "",
            "   ",
            "not json",
            "{",
            "[]",
            "null",
            """{"route":"nowhere"}""",
            """{"searchMode":"yes"}""",
        )) {
            ShellController.restore(bad).use { shell ->
                assertNotNull("restore must always produce a usable controller: $bad", shell)
                assertEquals(ShellStateDto(), shell.state)
                assertEquals(DEFAULT_JSON, shell.saveJson())
            }
        }
    }

    @Test
    fun inconsistentRestoreIsNormalizedByRust() {
        requireNative()
        // Search residue on a settings route is cleared; because that search
        // had been docked with the wide sidebar hidden, repair restores it.
        val residue =
            """{"route":"settings","searchMode":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false}"""
        ShellController.restore(residue).use { shell ->
            assertEquals(ShellRoute.Settings, shell.state.route)
            assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)
            assertFalse(shell.state.searchMode)
            assertFalse(shell.state.readingSearchResult)
            assertNull(shell.state.selectedSearchResultKey)
            assertFalse(shell.state.searchWasDocked)
            assertTrue("docked residue restores the sidebar while normalizing", shell.state.wideSidebarVisible)
            assertTrue(shell.state.pinnedGroupExpanded)
        }

        // A selected key while reading is false is repaired into reading mode;
        // missing fields fall back to defaults, including wideSidebarVisible=true.
        val selectedOnly = """{"searchMode":true,"selectedSearchResultKey":"m-1"}"""
        ShellController.restore(selectedOnly).use { shell ->
            assertEquals(ShellRoute.Chat, shell.state.route)
            assertTrue(shell.state.searchMode)
            assertTrue(shell.state.readingSearchResult)
            assertEquals("m-1", shell.state.selectedSearchResultKey)
            assertTrue(shell.state.wideSidebarVisible)
            assertTrue(shell.state.pinnedGroupExpanded)
        }

        // A snapshot missing new fields still restores older values.
        val partial = """{"route":"favorites","wideSidebarVisible":false}"""
        ShellController.restore(partial).use { shell ->
            assertEquals(ShellRoute.Favorites, shell.state.route)
            assertFalse(shell.state.wideSidebarVisible)
            assertTrue(shell.state.pinnedGroupExpanded)
        }
    }

    @Test
    fun closeIsIdempotentAndRejectsLaterDispatchesWithoutLosingLastState() {
        requireNative()
        val shell = ShellController()
        shell.openSearch(docked = false)
        shell.selectSearchResult("m-7")
        val before = shell.state
        val beforeJson = shell.saveJson()

        shell.close()
        assertTrue(shell.closed)
        assertNull("dispatch after close must be rejected", shell.dispatch("""{"type":"exitSearch"}"""))
        assertNull("semantic calls after close must be rejected", shell.exitSearch())
        assertEquals("state stays readable after close", before, shell.state)
        assertEquals("saveJson after close re-encodes the last state", beforeJson, shell.saveJson())
        assertEquals(before, ShellStateJson.decodeFromString(ShellStateDto.serializer(), shell.saveJson()))

        shell.close() // repeated close is safe
        shell.close()
        assertTrue(shell.closed)
        assertNull(shell.togglePinnedGroup())
        assertEquals(before, shell.state)
    }

    @Test
    fun controllersOwnIndependentNativeHandles() {
        requireNative()
        ShellController().use { first ->
            ShellController().use { second ->
                first.openSettings(ShellSettingsEntry.ImageApi)
                assertEquals(ShellRoute.ImageSettings, first.state.route)
                assertEquals(ShellRoute.Chat, second.state.route)
                second.togglePinnedGroup()
                first.toggleWideSidebar()
                assertTrue(second.state.pinnedGroupExpanded.not())
                assertTrue(first.state.pinnedGroupExpanded)
                assertFalse(first.state.wideSidebarVisible)
                assertTrue(second.state.wideSidebarVisible)

                // Closing one must not invalidate the other's handle.
                first.close()
                second.togglePinnedGroup()
                assertTrue(second.state.pinnedGroupExpanded)
                assertEquals(ShellRoute.Chat, second.state.route)
            }
        }
    }

    @Test
    fun openingSearchResultGuardFollowsSelectedReadingLifecycle() {
        requireNative()
        val shell = ShellController()
        try {
            // Not reading a selected hit: begin is normalized away.
            shell.beginOpenSearchResult()
            assertFalse(shell.state.openingSearchResult)

            shell.openSearch(docked = true)
            shell.selectSearchResult("m-1")
            shell.beginOpenSearchResult()
            assertTrue(shell.state.openingSearchResult)
            assertTrue(shell.state.readingSearchResult)
            // Idempotent begin; finish clears only the guard.
            shell.beginOpenSearchResult()
            assertTrue(shell.state.openingSearchResult)
            shell.finishOpenSearchResult()
            assertFalse(shell.state.openingSearchResult)
            assertEquals("m-1", shell.state.selectedSearchResultKey)
            assertTrue(shell.state.readingSearchResult)

            // Query change / exit search clear the in-flight guard too.
            shell.beginOpenSearchResult()
            shell.clearSelectedSearchResult()
            assertFalse(shell.state.openingSearchResult)
            shell.setReadingSearchResult(true)
            shell.selectSearchResult("m-2")
            shell.beginOpenSearchResult()
            assertTrue(shell.state.openingSearchResult)
            shell.exitSearch()
            assertFalse(shell.state.openingSearchResult)
            assertFalse(shell.state.searchMode)
        } finally {
            shell.close()
        }
    }
}
