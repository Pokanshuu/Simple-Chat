package com.simplechat.app.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DTO/saved-state contract and controller behaviour for the Kotlin shell state
 * holder.
 *
 * These are pure JVM tests: the state machine is Kotlin (`ShellStateMachine.kt`)
 * and the controller no longer owns a native handle, so nothing here needs a
 * native library, `RUST_ENABLED` or JUnit assumptions. The historical Rust
 * wire shapes are kept as literal JSON because saved Activity state must keep
 * restoring byte-for-byte.
 */
class ShellControllerTest {
    private companion object {
        // Byte-for-byte shape locked by the former Rust
        // `chat_ui::shell` default snapshot. Field order, camelCase names, the
        // explicit null and the two `true` defaults must all stay stable.
        const val DEFAULT_JSON =
            """{"route":"chat","settingsEntry":"root","searchMode":false,"readingSearchResult":false,"selectedSearchResultKey":null,"searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"""

        const val SEARCH_JSON =
            """{"route":"chat","settingsEntry":"root","searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false,"pinnedGroupExpanded":false,"openingSearchResult":false}"""

        const val SETTINGS_JSON =
            """{"route":"image_settings","settingsEntry":"image_api","searchMode":false,"readingSearchResult":false,"selectedSearchResultKey":null,"searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"""
    }

    // ── DTO ↔ saved-snapshot contract (pure Kotlin) ──────────────────────────

    @Test
    fun defaultDtoMatchesHistoricalDefaultsAndEncodesByteForByte() {
        val dto = ShellStateDto()
        assertEquals(ShellRoute.Chat, dto.route)
        assertEquals(ShellSettingsEntry.Root, dto.settingsEntry)
        assertFalse(dto.searchMode)
        assertFalse(dto.readingSearchResult)
        assertNull(dto.selectedSearchResultKey)
        assertFalse(dto.searchWasDocked)
        assertTrue("wide sidebar defaults to visible like RootScreen", dto.wideSidebarVisible)
        assertTrue("pinned group defaults to expanded like RootScreen", dto.pinnedGroupExpanded)
        assertFalse(dto.openingSearchResult)

        assertEquals(DEFAULT_JSON, ShellStateJson.encodeToString(ShellStateDto.serializer(), dto))
        assertEquals(DEFAULT_JSON, ShellController().saveJson())
        assertEquals(dto, ShellStateJson.decodeFromString(ShellStateDto.serializer(), DEFAULT_JSON))
    }

    @Test
    fun wireNamesMatchHistoricalSerdeNames() {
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
    fun dtoDecodesSearchSnapshotExactly() {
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

        // A newer build may add fields; an older layer must still read the snapshot.
        val future = SETTINGS_JSON.replaceFirst("{", """{"futureField":{"nested":true},""")
        val decoded = ShellStateJson.decodeFromString(ShellStateDto.serializer(), future)
        assertEquals(state, decoded)
    }

    // ── Controller + Kotlin state machine ────────────────────────────────────

    @Test
    fun freshControllerStartsFromDefaultAndSaveJsonMatchesDto() {
        val shell = ShellController()
        assertEquals(ShellStateDto(), shell.state)
        assertEquals(DEFAULT_JSON, shell.saveJson())
        assertTrue(shell.state.invariantsHold())
    }

    @Test
    fun searchLifecycleMatchesRootScreenSemantics() {
        val shell = ShellController()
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

    @Test
    fun nonDockedSearchDoesNotRestoreHiddenWideSidebar() {
        val shell = ShellController()
        shell.openSearch(docked = false)
        assertTrue(shell.state.searchMode)
        assertFalse(shell.state.searchWasDocked)
        shell.setWideSidebarVisible(false)
        shell.exitSearch()
        assertFalse(shell.state.searchMode)
        assertFalse("a non-docked search must not reveal the wide sidebar", shell.state.wideSidebarVisible)
    }

    @Test
    fun leavingChatExitsSearchAndRestoresDockedSidebar() {
        val shell = ShellController()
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
        assertTrue(shell.state.wideSidebarVisible)
    }

    @Test
    fun routeEventsDriveRouteAndSettingsEntryTogether() {
        val shell = ShellController()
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

    @Test
    fun readingAndDockedSettersMatchHistoricalSemantics() {
        val shell = ShellController()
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

    @Test
    fun selectingFromAnotherRouteLandsInChatSearch() {
        val shell = ShellController()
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

    @Test
    fun sidebarAndPinnedPreferencesToggleIndependently() {
        val shell = ShellController()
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

    @Test
    fun restoreRoundTripsThroughSaveJsonAndConstructor() {
        val original = ShellController()
        original.openSettings(ShellSettingsEntry.ApiProfiles)
        original.togglePinnedGroup()
        original.setWideSidebarVisible(false)
        val saved = original.saveJson()
        assertTrue(saved.contains(""""route":"api_settings","settingsEntry":"api_profiles""""))

        // Companion factory.
        val restored = ShellController.restore(saved)
        assertEquals(ShellRoute.ApiSettings, restored.state.route)
        assertEquals(ShellSettingsEntry.ApiProfiles, restored.state.settingsEntry)
        assertTrue(restored.state.pinnedGroupExpanded.not())
        assertFalse(restored.state.wideSidebarVisible)
        assertEquals(saved, restored.saveJson())

        // Primary constructor.
        val restoredCtor = ShellController(saved)
        assertEquals(saved, restoredCtor.saveJson())

        // Restoring from the saved JSON is a fresh, independent state machine.
        restored.backToChat()
        assertEquals(ShellRoute.Chat, restored.state.route)
        assertEquals(saved, ShellController.restore(saved).saveJson())
        assertEquals(saved, original.saveJson())
    }

    @Test
    fun corruptOrMissingRestoreFallsBackToDefaults() {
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
            val shell = ShellController.restore(bad)
            assertNotNull("restore must always produce a usable controller: $bad", shell)
            assertEquals("restore fallback for $bad", ShellStateDto(), shell.state)
            assertEquals("restore fallback for $bad", DEFAULT_JSON, shell.saveJson())
            assertTrue(shell.state.invariantsHold())
        }
    }

    @Test
    fun inconsistentRestoreIsNormalized() {
        // Search residue on a settings route is cleared; because that search
        // had been docked with the wide sidebar hidden, repair restores it.
        val residue =
            """{"route":"settings","searchMode":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false}"""
        val shell = ShellController.restore(residue)
        assertEquals(ShellRoute.Settings, shell.state.route)
        assertEquals(ShellSettingsEntry.Root, shell.state.settingsEntry)
        assertFalse(shell.state.searchMode)
        assertFalse(shell.state.readingSearchResult)
        assertNull(shell.state.selectedSearchResultKey)
        assertFalse(shell.state.searchWasDocked)
        assertTrue("docked residue restores the sidebar while normalizing", shell.state.wideSidebarVisible)
        assertTrue(shell.state.pinnedGroupExpanded)

        // A selected key while reading is false is repaired into reading mode;
        // missing fields fall back to defaults, including wideSidebarVisible=true.
        val selectedOnly = ShellController.restore("""{"searchMode":true,"selectedSearchResultKey":"m-1"}""")
        assertEquals(ShellRoute.Chat, selectedOnly.state.route)
        assertTrue(selectedOnly.state.searchMode)
        assertTrue(selectedOnly.state.readingSearchResult)
        assertEquals("m-1", selectedOnly.state.selectedSearchResultKey)
        assertTrue(selectedOnly.state.wideSidebarVisible)
        assertTrue(selectedOnly.state.pinnedGroupExpanded)

        // A snapshot missing new fields still restores older values.
        val partial = ShellController.restore("""{"route":"favorites","wideSidebarVisible":false}""")
        assertEquals(ShellRoute.Favorites, partial.state.route)
        assertFalse(partial.state.wideSidebarVisible)
        assertTrue(partial.state.pinnedGroupExpanded)

        // An in-flight guard without a selected reading hit is cleared on restore.
        val staleGuard = ShellController.restore(
            """{"searchMode":true,"readingSearchResult":false,"openingSearchResult":true}""",
        )
        assertFalse(staleGuard.state.openingSearchResult)
        assertTrue(staleGuard.state.invariantsHold())
    }

    @Test
    fun controllersOwnIndependentState() {
        val first = ShellController()
        val second = ShellController()
        first.openSettings(ShellSettingsEntry.ImageApi)
        assertEquals(ShellRoute.ImageSettings, first.state.route)
        assertEquals(ShellRoute.Chat, second.state.route)
        second.togglePinnedGroup()
        first.toggleWideSidebar()
        assertTrue(second.state.pinnedGroupExpanded.not())
        assertTrue(first.state.pinnedGroupExpanded)
        assertFalse(first.state.wideSidebarVisible)
        assertTrue(second.state.wideSidebarVisible)

        // Mutating one controller must not leak into the other.
        second.togglePinnedGroup()
        assertTrue(second.state.pinnedGroupExpanded)
        assertEquals(ShellRoute.Chat, second.state.route)
        assertEquals(ShellRoute.ImageSettings, first.state.route)
    }

    @Test
    fun openingSearchResultGuardFollowsSelectedReadingLifecycle() {
        val shell = ShellController()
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
    }

    @Test
    fun rootScreenSearchResultOpenSequenceMatchesCallSiteOrder() {
        // Docked: RootScreen selects, begins the guard, opens the conversation
        // and clears the guard in `finally`; search stays docked.
        val docked = ShellController()
        docked.openSearch(docked = true)
        docked.selectSearchResult("m-1")
        docked.beginOpenSearchResult()
        assertTrue(docked.state.openingSearchResult)
        assertTrue(docked.state.searchWasDocked)
        docked.finishOpenSearchResult()
        assertFalse(docked.state.openingSearchResult)
        assertTrue(docked.state.searchMode)
        assertTrue(docked.state.readingSearchResult)
        assertEquals("m-1", docked.state.selectedSearchResultKey)
        assertEquals(ShellRoute.Chat, docked.state.route)

        // Non-docked: the call site's `if (!searchWasDocked) exitSearch()` runs
        // after the conversation open finishes, so search closes again.
        val narrow = ShellController()
        narrow.openSearch(docked = false)
        narrow.selectSearchResult("m-2")
        narrow.beginOpenSearchResult()
        assertTrue(narrow.state.openingSearchResult)
        narrow.finishOpenSearchResult()
        assertFalse(narrow.state.searchWasDocked)
        narrow.exitSearch()
        assertFalse(narrow.state.searchMode)
        assertFalse(narrow.state.readingSearchResult)
        assertNull(narrow.state.selectedSearchResultKey)
        assertFalse(narrow.state.openingSearchResult)
    }
}
