package com.simplechat.app.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behaviour tests for the Kotlin shell state machine.
 *
 * Ported one-for-one from the former `chat_ui::shell` Rust tests (31 of the 34;
 * the three JSON-event wire tests `event_json_shapes_are_locked`,
 * `event_deserialization_is_strict_about_dialect` and
 * `apply_json_rejects_malformed_events_without_side_effects` were removed with
 * the JNI event protocol). The two extra Kotlin-only tests at the end lock the
 * normalized open guard across every raw combination and the route helpers.
 */
class ShellStateTest {
    private companion object {
        // Byte-for-byte shape locked by the former Rust
        // `default_state_json_is_locked` test: field order, camelCase names,
        // the explicit null and the two `true` defaults.
        const val DEFAULT_JSON =
            """{"route":"chat","settingsEntry":"root","searchMode":false,"readingSearchResult":false,"selectedSearchResultKey":null,"searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"""

        const val SEARCH_JSON =
            """{"route":"chat","settingsEntry":"root","searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false,"pinnedGroupExpanded":false,"openingSearchResult":false}"""

        const val SETTINGS_JSON =
            """{"route":"image_settings","settingsEntry":"image_api","searchMode":false,"readingSearchResult":false,"selectedSearchResultKey":null,"searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"""
    }

    private fun state(json: String): ShellStateDto =
        decodeShellState(json) ?: error("expected valid state json: $json")

    private fun save(state: ShellStateDto): String =
        ShellStateJson.encodeToString(ShellStateDto.serializer(), state)

    private fun apply(state: ShellStateDto, event: ShellEvent): ShellStateDto {
        val next = state.apply(event)
        assertTrue("invariant broken by $event: $next", next.invariantsHold())
        return next
    }

    private fun allEvents(): List<ShellEvent> = listOf(
        ShellEvent.Navigate(ShellRoute.Chat),
        ShellEvent.Navigate(ShellRoute.Favorites),
        ShellEvent.Navigate(ShellRoute.Settings),
        ShellEvent.Navigate(ShellRoute.ImageSettings),
        ShellEvent.Navigate(ShellRoute.ApiSettings),
        ShellEvent.OpenSettings(null),
        ShellEvent.OpenSettings(ShellSettingsEntry.Root),
        ShellEvent.OpenSettings(ShellSettingsEntry.ImageApi),
        ShellEvent.OpenSettings(ShellSettingsEntry.ApiProfiles),
        ShellEvent.OpenFavorites,
        ShellEvent.BackToChat,
        ShellEvent.OpenSearch(docked = false),
        ShellEvent.OpenSearch(docked = true),
        ShellEvent.ExitSearch,
        ShellEvent.SelectSearchResult("m-1"),
        ShellEvent.ClearSelectedSearchResult,
        ShellEvent.SetReadingSearchResult(true),
        ShellEvent.SetReadingSearchResult(false),
        ShellEvent.SetSearchWasDocked(true),
        ShellEvent.SetSearchWasDocked(false),
        ShellEvent.SetWideSidebarVisible(true),
        ShellEvent.SetWideSidebarVisible(false),
        ShellEvent.ToggleWideSidebar,
        ShellEvent.TogglePinnedGroup,
        ShellEvent.BeginOpenSearchResult,
        ShellEvent.FinishOpenSearchResult,
    )

    // ── Snapshot shape ───────────────────────────────────────────────────────

    @Test
    fun default_state_json_is_locked() {
        val default = ShellStateDto()
        assertEquals(DEFAULT_JSON, save(default))
        assertEquals(default, state(DEFAULT_JSON))
        assertEquals(ShellRoute.Chat, default.route)
        assertEquals(ShellSettingsEntry.Root, default.settingsEntry)
        // Compose defaults: the wide sidebar starts visible and pinned group open.
        assertTrue(default.wideSidebarVisible)
        assertTrue(default.pinnedGroupExpanded)
        assertFalse(default.searchMode)
        assertFalse(default.readingSearchResult)
        assertNull(default.selectedSearchResultKey)
        assertFalse(default.searchWasDocked)
        assertFalse(default.openingSearchResult)
        assertTrue(default.invariantsHold())
    }

    @Test
    fun full_state_json_is_camel_case_and_snake_case_enums() {
        // A valid fully-populated search state: search only lives on chat.
        val value = ShellStateDto()
            .apply(ShellEvent.OpenSearch(docked = true))
            .apply(ShellEvent.SelectSearchResult("m-1"))
            .apply(ShellEvent.SetWideSidebarVisible(false))
            .apply(ShellEvent.TogglePinnedGroup)
        val json = save(value)
        assertEquals(SEARCH_JSON, json)
        assertEquals(value, state(json))

        // Non-chat routes serialize snake_case names and their derived entry.
        val settings = ShellStateDto().apply(ShellEvent.OpenSettings(ShellSettingsEntry.ImageApi))
        assertEquals(SETTINGS_JSON, save(settings))
        assertEquals(settings, state(save(settings)))
    }

    // ── Route events ─────────────────────────────────────────────────────────

    @Test
    fun navigate_sets_route_and_aligned_settings_entry() {
        val base = ShellStateDto()
        val cases = listOf(
            Triple(ShellRoute.Chat, ShellRoute.Chat, ShellSettingsEntry.Root),
            Triple(ShellRoute.Favorites, ShellRoute.Favorites, ShellSettingsEntry.Root),
            Triple(ShellRoute.Settings, ShellRoute.Settings, ShellSettingsEntry.Root),
            Triple(ShellRoute.ImageSettings, ShellRoute.ImageSettings, ShellSettingsEntry.ImageApi),
            Triple(ShellRoute.ApiSettings, ShellRoute.ApiSettings, ShellSettingsEntry.ApiProfiles),
        )
        for ((target, route, entry) in cases) {
            val next = apply(base, ShellEvent.Navigate(target))
            assertEquals(route, next.route)
            assertEquals(entry, next.settingsEntry)
            // Navigation alone never touches sidebar / pinned preferences.
            assertTrue(next.wideSidebarVisible)
            assertTrue(next.pinnedGroupExpanded)
            assertFalse(next.searchMode)
        }
    }

    @Test
    fun navigate_back_to_chat_preserves_sidebar_and_pinned_state() {
        val base = state("""{"route":"favorites","wideSidebarVisible":false,"pinnedGroupExpanded":false}""")
        val next = apply(base, ShellEvent.Navigate(ShellRoute.Chat))
        assertEquals(ShellRoute.Chat, next.route)
        assertEquals(ShellSettingsEntry.Root, next.settingsEntry)
        assertFalse(next.wideSidebarVisible)
        assertFalse(next.pinnedGroupExpanded)
    }

    @Test
    fun leaving_chat_exits_search_and_restores_docked_sidebar() {
        // A docked search with the wide sidebar hidden must not leave the
        // sidebar hidden when the user jumps to settings/favorites.
        val docked = ShellStateDto()
            .apply(ShellEvent.SelectSearchResult("m-9"))
            .apply(ShellEvent.SetSearchWasDocked(true))
            .apply(ShellEvent.SetWideSidebarVisible(false))
        assertTrue(docked.searchMode && docked.readingSearchResult && docked.searchWasDocked)
        assertFalse(docked.wideSidebarVisible)

        val events = listOf(
            ShellEvent.Navigate(ShellRoute.Settings),
            ShellEvent.Navigate(ShellRoute.Favorites),
            ShellEvent.OpenFavorites,
            ShellEvent.OpenSettings(ShellSettingsEntry.ImageApi),
        )
        for (event in events) {
            val next = apply(docked, event)
            assertFalse("$event must leave chat", next.route == ShellRoute.Chat)
            assertFalse("$event: searchMode", next.searchMode)
            assertFalse("$event: readingSearchResult", next.readingSearchResult)
            assertNull("$event: selectedSearchResultKey", next.selectedSearchResultKey)
            assertFalse("$event: searchWasDocked", next.searchWasDocked)
            assertTrue("docked sidebar restored by $event", next.wideSidebarVisible)
            assertFalse("$event: openingSearchResult", next.openingSearchResult)
        }
    }

    @Test
    fun leaving_chat_exits_non_docked_search_without_restoring_sidebar() {
        // The user explicitly hid the wide sidebar; a non-docked (narrow)
        // search must not bring it back.
        val narrow = ShellStateDto()
            .apply(ShellEvent.OpenSearch(docked = false))
            .apply(ShellEvent.SetWideSidebarVisible(false))
        val next = apply(narrow, ShellEvent.OpenSettings(entry = null))
        assertEquals(ShellRoute.Settings, next.route)
        assertFalse(next.searchMode)
        assertFalse(next.searchWasDocked)
        assertFalse(next.wideSidebarVisible)
    }

    @Test
    fun open_settings_selects_route_and_entry() {
        val base = ShellStateDto()
        val root = apply(base, ShellEvent.OpenSettings(entry = null))
        assertEquals(ShellRoute.Settings, root.route)
        assertEquals(ShellSettingsEntry.Root, root.settingsEntry)

        val rootExplicit = apply(base, ShellEvent.OpenSettings(ShellSettingsEntry.Root))
        assertEquals(root, rootExplicit)

        val image = apply(base, ShellEvent.OpenSettings(ShellSettingsEntry.ImageApi))
        assertEquals(ShellRoute.ImageSettings, image.route)
        assertEquals(ShellSettingsEntry.ImageApi, image.settingsEntry)

        val api = apply(base, ShellEvent.OpenSettings(ShellSettingsEntry.ApiProfiles))
        assertEquals(ShellRoute.ApiSettings, api.route)
        assertEquals(ShellSettingsEntry.ApiProfiles, api.settingsEntry)
    }

    @Test
    fun open_favorites_and_back_to_chat() {
        val base = ShellStateDto()
        val favorites = apply(base, ShellEvent.OpenFavorites)
        assertEquals(ShellRoute.Favorites, favorites.route)
        assertEquals(ShellSettingsEntry.Root, favorites.settingsEntry)
        // Already there: idempotent, no preference bounce.
        assertEquals(favorites, apply(favorites, ShellEvent.OpenFavorites))

        val chat = apply(favorites, ShellEvent.BackToChat)
        assertEquals(ShellRoute.Chat, chat.route)
        assertEquals(ShellSettingsEntry.Root, chat.settingsEntry)

        // BackToChat also leaves any settings page.
        val settings = apply(base, ShellEvent.Navigate(ShellRoute.ApiSettings))
        val back = apply(settings, ShellEvent.BackToChat)
        assertEquals(ShellRoute.Chat, back.route)
        assertEquals(ShellSettingsEntry.Root, back.settingsEntry)
        assertTrue(back.invariantsHold())
    }

    @Test
    fun back_to_chat_on_chat_is_a_no_op_even_during_search() {
        val searching = ShellStateDto().apply(ShellEvent.OpenSearch(docked = true))
        val next = apply(searching, ShellEvent.BackToChat)
        assertEquals(searching, next)
        assertTrue(next.searchMode)
    }

    // ── Search events ────────────────────────────────────────────────────────

    @Test
    fun open_search_docked_sets_exact_flags() {
        val base = ShellStateDto()
        val docked = apply(base, ShellEvent.OpenSearch(docked = true))
        assertEquals(ShellRoute.Chat, docked.route)
        assertTrue(docked.searchMode)
        assertFalse(docked.readingSearchResult)
        assertNull(docked.selectedSearchResultKey)
        assertTrue(docked.searchWasDocked)
        // Opening search never changes sidebar visibility itself.
        assertTrue(docked.wideSidebarVisible)

        val narrow = apply(base, ShellEvent.OpenSearch(docked = false))
        assertTrue(narrow.searchMode)
        assertFalse(narrow.readingSearchResult)
        assertNull(narrow.selectedSearchResultKey)
        assertFalse(narrow.searchWasDocked)
    }

    @Test
    fun open_search_resets_previous_reading_and_docked_marker() {
        val reading = state(
            """{"searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true}""",
        )
        val next = apply(reading, ShellEvent.OpenSearch(docked = false))
        assertTrue(next.searchMode)
        assertFalse(next.readingSearchResult)
        assertNull(next.selectedSearchResultKey)
        assertFalse(next.searchWasDocked)
        assertTrue(next.wideSidebarVisible)
    }

    @Test
    fun open_search_from_another_route_lands_on_chat() {
        val settings = apply(ShellStateDto(), ShellEvent.OpenSettings(entry = null))
        val next = apply(settings, ShellEvent.OpenSearch(docked = false))
        assertEquals(ShellRoute.Chat, next.route)
        assertEquals(ShellSettingsEntry.Root, next.settingsEntry)
        assertTrue(next.searchMode)
        assertTrue(next.invariantsHold())
    }

    @Test
    fun select_search_result_sets_key_and_reading() {
        val base = ShellStateDto()
        val selected = apply(base, ShellEvent.SelectSearchResult("m-42"))
        assertEquals(ShellRoute.Chat, selected.route)
        assertTrue(selected.searchMode)
        assertTrue(selected.readingSearchResult)
        assertEquals("m-42", selected.selectedSearchResultKey)
        assertFalse(selected.searchWasDocked)

        // Replacing the selection keeps search mode and the docked marker.
        val docked = apply(
            apply(base, ShellEvent.OpenSearch(docked = true)),
            ShellEvent.SelectSearchResult("m-7"),
        )
        assertTrue(docked.searchWasDocked)
        assertTrue(docked.wideSidebarVisible)
        val replaced = apply(docked, ShellEvent.SelectSearchResult("m-8"))
        assertEquals("m-8", replaced.selectedSearchResultKey)
        assertTrue(replaced.readingSearchResult)
        assertTrue(replaced.searchWasDocked)
    }

    @Test
    fun select_search_result_from_other_route_enters_search_on_chat() {
        val favorites = apply(ShellStateDto(), ShellEvent.OpenFavorites)
        val next = apply(favorites, ShellEvent.SelectSearchResult("m-1"))
        assertEquals(ShellRoute.Chat, next.route)
        assertTrue(next.searchMode && next.readingSearchResult)
        assertEquals("m-1", next.selectedSearchResultKey)
    }

    @Test
    fun clear_selected_search_result_drops_highlight_and_reading_but_keeps_search() {
        val reading = ShellStateDto()
            .apply(ShellEvent.OpenSearch(docked = true))
            .apply(ShellEvent.SelectSearchResult("m-1"))
        val cleared = apply(reading, ShellEvent.ClearSelectedSearchResult)
        assertTrue(cleared.searchMode)
        assertFalse(cleared.readingSearchResult)
        assertNull(cleared.selectedSearchResultKey)
        // Typing a new query keeps the docked marker: exiting still restores.
        assertTrue(cleared.searchWasDocked)
        // Idempotent.
        assertEquals(cleared, apply(cleared, ShellEvent.ClearSelectedSearchResult))
    }

    @Test
    fun exit_search_restores_wide_sidebar_only_when_search_was_docked() {
        // Docked search with the sidebar hidden: exit restores it.
        val dockedHidden = ShellStateDto()
            .apply(ShellEvent.OpenSearch(docked = true))
            .apply(ShellEvent.SetWideSidebarVisible(false))
        assertFalse(dockedHidden.wideSidebarVisible)
        val exited = apply(dockedHidden, ShellEvent.ExitSearch)
        assertFalse(exited.searchMode)
        assertFalse(exited.readingSearchResult)
        assertNull(exited.selectedSearchResultKey)
        assertFalse(exited.searchWasDocked)
        assertTrue("docked sidebar must be restored", exited.wideSidebarVisible)
        assertEquals(ShellRoute.Chat, exited.route)

        // Non-docked search: visibility is left exactly as the user set it.
        val narrowHidden = ShellStateDto()
            .apply(ShellEvent.OpenSearch(docked = false))
            .apply(ShellEvent.SetWideSidebarVisible(false))
        val exitedNarrow = apply(narrowHidden, ShellEvent.ExitSearch)
        assertFalse("non-docked search must not reveal sidebar", exitedNarrow.wideSidebarVisible)
        assertFalse(exitedNarrow.searchMode)
        assertFalse(exitedNarrow.searchWasDocked)
    }

    @Test
    fun exit_search_clears_reading_selection_and_is_idempotent() {
        val reading = ShellStateDto()
            .apply(ShellEvent.OpenSearch(docked = true))
            .apply(ShellEvent.SelectSearchResult("m-1"))
        val once = apply(reading, ShellEvent.ExitSearch)
        assertFalse(once.searchMode)
        assertFalse(once.readingSearchResult)
        assertNull(once.selectedSearchResultKey)
        assertFalse(once.searchWasDocked)
        assertTrue(once.wideSidebarVisible)
        assertEquals(once, apply(once, ShellEvent.ExitSearch))

        // Exiting search outside search mode changes nothing.
        val base = ShellStateDto()
        assertEquals(base, apply(base, ShellEvent.ExitSearch))
    }

    @Test
    fun set_reading_search_result_true_enters_search_context() {
        val base = ShellStateDto().apply(ShellEvent.SetWideSidebarVisible(false))
        val next = apply(base, ShellEvent.SetReadingSearchResult(true))
        assertEquals(ShellRoute.Chat, next.route)
        assertTrue(next.searchMode)
        assertTrue(next.readingSearchResult)
        assertNull(next.selectedSearchResultKey)
        assertFalse(next.searchWasDocked)
        assertFalse(next.wideSidebarVisible)

        // A selected result: true just (re)asserts reading, key survives.
        val selected = ShellStateDto().apply(ShellEvent.SelectSearchResult("m-1"))
        val nextSelected = apply(selected, ShellEvent.SetReadingSearchResult(true))
        assertEquals("m-1", nextSelected.selectedSearchResultKey)
        assertTrue(nextSelected.readingSearchResult)
    }

    @Test
    fun set_reading_search_result_false_clears_selection_but_keeps_search_mode() {
        val reading = ShellStateDto()
            .apply(ShellEvent.OpenSearch(docked = true))
            .apply(ShellEvent.SelectSearchResult("m-1"))
        val next = apply(reading, ShellEvent.SetReadingSearchResult(false))
        assertTrue(next.searchMode)
        assertFalse(next.readingSearchResult)
        assertNull(next.selectedSearchResultKey)
        assertTrue(next.searchWasDocked)

        // Already false: no-op.
        val base = ShellStateDto()
        assertEquals(base, apply(base, ShellEvent.SetReadingSearchResult(false)))
    }

    @Test
    fun set_search_was_docked_true_implies_search_mode_on_chat() {
        val base = ShellStateDto().apply(ShellEvent.SetWideSidebarVisible(false))
        val next = apply(base, ShellEvent.SetSearchWasDocked(true))
        assertEquals(ShellRoute.Chat, next.route)
        assertTrue(next.searchMode)
        assertTrue(next.searchWasDocked)
        assertFalse(next.readingSearchResult)
        assertNull(next.selectedSearchResultKey)
        assertFalse(next.wideSidebarVisible)
        // The marker is honored by exit: the sidebar is restored.
        val exited = apply(next, ShellEvent.ExitSearch)
        assertTrue(exited.wideSidebarVisible)
        assertFalse(exited.searchWasDocked)
    }

    @Test
    fun set_search_was_docked_false_only_clears_the_marker() {
        val docked = ShellStateDto()
            .apply(ShellEvent.OpenSearch(docked = true))
            .apply(ShellEvent.SetWideSidebarVisible(false))
        val next = apply(docked, ShellEvent.SetSearchWasDocked(false))
        assertTrue(next.searchMode)
        assertFalse(next.searchWasDocked)
        assertFalse(next.wideSidebarVisible)
        // No marker means exit leaves the hidden sidebar hidden.
        val exited = apply(next, ShellEvent.ExitSearch)
        assertFalse(exited.wideSidebarVisible)
    }

    @Test
    fun set_search_was_docked_true_from_another_route_enters_search_on_chat() {
        val settings = apply(ShellStateDto(), ShellEvent.OpenSettings(entry = null))
        val next = apply(settings, ShellEvent.SetSearchWasDocked(true))
        assertEquals(ShellRoute.Chat, next.route)
        assertEquals(ShellSettingsEntry.Root, next.settingsEntry)
        assertTrue(next.searchMode && next.searchWasDocked)
    }

    // ── Preference toggles ───────────────────────────────────────────────────

    @Test
    fun wide_sidebar_visibility_is_explicit_and_toggleable() {
        val base = ShellStateDto()
        assertTrue(base.wideSidebarVisible)

        val hidden = apply(base, ShellEvent.SetWideSidebarVisible(false))
        assertFalse(hidden.wideSidebarVisible)
        assertTrue("unrelated preference untouched", hidden.pinnedGroupExpanded)

        val shown = apply(hidden, ShellEvent.SetWideSidebarVisible(true))
        assertTrue(shown.wideSidebarVisible)

        val toggled = apply(shown, ShellEvent.ToggleWideSidebar)
        assertFalse(toggled.wideSidebarVisible)
        val toggledBack = apply(toggled, ShellEvent.ToggleWideSidebar)
        assertTrue(toggledBack.wideSidebarVisible)

        // Toggling is independent from search flags in both directions.
        val searching = apply(base, ShellEvent.OpenSearch(docked = true))
        val toggledSearching = apply(searching, ShellEvent.ToggleWideSidebar)
        assertEquals(searching.searchMode, toggledSearching.searchMode)
        assertEquals(searching.searchWasDocked, toggledSearching.searchWasDocked)
        assertEquals(!searching.wideSidebarVisible, toggledSearching.wideSidebarVisible)
    }

    @Test
    fun pinned_group_toggle_flips_only_that_flag() {
        val base = ShellStateDto()
        assertTrue(base.pinnedGroupExpanded)
        val collapsed = apply(base, ShellEvent.TogglePinnedGroup)
        assertFalse(collapsed.pinnedGroupExpanded)
        assertTrue(collapsed.wideSidebarVisible)
        val expanded = apply(collapsed, ShellEvent.TogglePinnedGroup)
        assertTrue(expanded.pinnedGroupExpanded)
        assertEquals(base, expanded)

        // Search transitions and route changes must not reset the group state.
        val searching = apply(collapsed, ShellEvent.OpenSearch(docked = false))
        assertFalse(searching.pinnedGroupExpanded)
        val settings = apply(searching, ShellEvent.OpenSettings(entry = null))
        assertFalse(settings.pinnedGroupExpanded)
        val back = apply(settings, ShellEvent.BackToChat)
        assertFalse(back.pinnedGroupExpanded)
        assertEquals(collapsed, back)
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    @Test
    fun restore_fills_missing_fields_from_default() {
        assertEquals(ShellStateDto(), state(""))
        assertEquals(ShellStateDto(), state("  \n\t"))

        // Only `route` is supplied: everything else defaults, entry is derived.
        val settings = state("""{"route":"image_settings"}""")
        assertEquals(ShellRoute.ImageSettings, settings.route)
        assertEquals(ShellSettingsEntry.ImageApi, settings.settingsEntry)
        assertTrue(settings.wideSidebarVisible)
        assertTrue(settings.pinnedGroupExpanded)
        assertFalse(settings.searchMode)

        // Only `searchMode` is supplied: search on chat, other flags default.
        val search = state("""{"searchMode":true}""")
        assertEquals(ShellRoute.Chat, search.route)
        assertTrue(search.searchMode)
        assertFalse(search.readingSearchResult)
        assertNull(search.selectedSearchResultKey)

        val pinned = state("""{"wideSidebarVisible":false,"pinnedGroupExpanded":false}""")
        assertFalse(pinned.wideSidebarVisible)
        assertFalse(pinned.pinnedGroupExpanded)
        assertTrue(pinned.invariantsHold())
    }

    @Test
    fun restore_roundtrips_and_ignores_unknown_fields() {
        val original = ShellStateDto()
            .apply(ShellEvent.OpenSettings(ShellSettingsEntry.ApiProfiles))
            .apply(ShellEvent.TogglePinnedGroup)
        val json = save(original)
        assertEquals(original, state(json))
        val future = json.replaceFirst("{", """{"futureField":{"nested":true},""")
        assertEquals(original, state(future))
    }

    @Test
    fun restore_rejects_malformed_or_unknown_values() {
        for (bad in listOf(
            "not json",
            "{",
            "[]",
            "null",
            """{"route":"nowhere"}""",
            """{"settingsEntry":"bogus"}""",
            """{"searchMode":"yes"}""",
            """{"wideSidebarVisible":1}""",
            """{"selectedSearchResultKey":7}""",
        )) {
            assertNull("expected rejection for $bad", decodeShellState(bad))
        }
    }

    @Test
    fun restore_repairs_inconsistent_snapshots() {
        // settingsEntry does not match route: route wins.
        val fixedRoute = state("""{"route":"api_settings","settingsEntry":"image_api"}""")
        assertEquals(ShellSettingsEntry.ApiProfiles, fixedRoute.settingsEntry)
        val fixedChat = state("""{"route":"chat","settingsEntry":"api_profiles"}""")
        assertEquals(ShellSettingsEntry.Root, fixedChat.settingsEntry)

        // Search residue on a non-chat route is cleared; a docked search
        // restores the wide sidebar and a non-docked one does not.
        val fixedSettings = state(
            """{"route":"settings","searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false}""",
        )
        assertEquals(ShellRoute.Settings, fixedSettings.route)
        assertFalse(fixedSettings.searchMode || fixedSettings.readingSearchResult)
        assertNull(fixedSettings.selectedSearchResultKey)
        assertFalse(fixedSettings.searchWasDocked)
        assertTrue(fixedSettings.wideSidebarVisible)

        val fixedFavorites = state(
            """{"route":"favorites","searchMode":true,"searchWasDocked":false,"wideSidebarVisible":false}""",
        )
        assertFalse(fixedFavorites.searchMode)
        assertFalse(fixedFavorites.wideSidebarVisible)

        // A selected key while reading is false is repaired to "reading".
        val fixedReading = state("""{"searchMode":true,"selectedSearchResultKey":"m-1"}""")
        assertTrue(fixedReading.readingSearchResult)
        assertEquals("m-1", fixedReading.selectedSearchResultKey)
        assertTrue(fixedReading.invariantsHold())

        // Search fields without searchMode are cleared.
        val fixedNoSearch = state(
            """{"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false}""",
        )
        assertFalse(fixedNoSearch.searchMode || fixedNoSearch.readingSearchResult)
        assertNull(fixedNoSearch.selectedSearchResultKey)
        assertFalse(fixedNoSearch.searchWasDocked)
        assertFalse(fixedNoSearch.wideSidebarVisible)
    }

    @Test
    fun normalization_repairs_every_raw_combination() {
        val routes = ShellRoute.entries
        val entries = ShellSettingsEntry.entries
        val keys = listOf(null, "m-1", "")
        var checked = 0
        for (route in routes) {
            for (entry in entries) {
                for (searchMode in listOf(false, true)) {
                    for (reading in listOf(false, true)) {
                        for (key in keys) {
                            for (docked in listOf(false, true)) {
                                for (wide in listOf(false, true)) {
                                    for (pinned in listOf(false, true)) {
                                        val raw = ShellStateDto(
                                            route = route,
                                            settingsEntry = entry,
                                            searchMode = searchMode,
                                            readingSearchResult = reading,
                                            selectedSearchResultKey = key,
                                            searchWasDocked = docked,
                                            wideSidebarVisible = wide,
                                            pinnedGroupExpanded = pinned,
                                            openingSearchResult = false,
                                        )
                                        val fixed = raw.normalized()
                                        assertTrue(
                                            "normalized state breaks invariant: $raw -> $fixed",
                                            fixed.invariantsHold(),
                                        )
                                        // Normalization is idempotent and JSON-restorable.
                                        assertEquals(fixed, fixed.normalized())
                                        assertEquals(fixed, state(save(fixed)))
                                        // Pinned preference is never touched by repair.
                                        assertEquals(pinned, fixed.pinnedGroupExpanded)
                                        checked += 1
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(5 * 3 * 2 * 2 * 3 * 2 * 2 * 2, checked)
    }

    // ── State space and open guard ───────────────────────────────────────────

    @Test
    fun reachable_state_space_is_closed_under_every_event() {
        // Exhaustive closure: every state reachable from Default by any sequence
        // of events keeps all invariants, and every event from it is in the set.
        val events = allEvents()
        val seen = mutableListOf(ShellStateDto())
        var index = 0
        while (index < seen.size) {
            val current = seen[index]
            assertTrue("unreachable invariant: $current", current.invariantsHold())
            for (event in events) {
                val next = current.apply(event)
                assertTrue("$event broke invariants from $current: $next", next.invariantsHold())
                if (next !in seen) seen.add(next)
            }
            index += 1
        }
        // Sanity: the closure explores more than the four obvious toggles.
        assertTrue("state space suspiciously small: ${seen.size}", seen.size >= 40)
        // Every reachable state survives a save/restore round trip unchanged.
        for (state in seen) {
            assertEquals(state, state(save(state)))
        }
    }

    @Test
    fun opening_search_result_guard_lives_only_while_reading_selected_hit() {
        val base = ShellStateDto()
        // Not reading a result: begin is ignored by normalization.
        val early = apply(base, ShellEvent.BeginOpenSearchResult)
        assertFalse(early.openingSearchResult)

        val selected = apply(base, ShellEvent.SelectSearchResult("m-1"))
        val opening = apply(selected, ShellEvent.BeginOpenSearchResult)
        assertTrue(opening.openingSearchResult)
        assertTrue(save(opening).contains(""""openingSearchResult":true"""))
        // Idempotent begin, finish clears, finish is idempotent.
        assertEquals(opening, apply(opening, ShellEvent.BeginOpenSearchResult))
        val finished = apply(opening, ShellEvent.FinishOpenSearchResult)
        assertFalse(finished.openingSearchResult)
        assertEquals(selected, finished)
        assertEquals(finished, apply(finished, ShellEvent.FinishOpenSearchResult))

        // Query change / leaving reading / exit search clear the in-flight guard.
        val reopened = apply(opening, ShellEvent.BeginOpenSearchResult)
        assertFalse(apply(reopened, ShellEvent.ClearSelectedSearchResult).openingSearchResult)
        assertFalse(apply(reopened, ShellEvent.SetReadingSearchResult(false)).openingSearchResult)
        assertFalse(apply(reopened, ShellEvent.ExitSearch).openingSearchResult)
        assertFalse(apply(reopened, ShellEvent.Navigate(ShellRoute.Favorites)).openingSearchResult)

        // Restore clears a stale guard unless still reading the selected hit.
        val raw = """{"searchMode":true,"readingSearchResult":false,"openingSearchResult":true}"""
        assertFalse(state(raw).openingSearchResult)
        val valid =
            """{"searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"k","openingSearchResult":true}"""
        assertTrue(state(valid).openingSearchResult)
        // Unknown/missing fields default cleanly.
        assertFalse(state("{}").openingSearchResult)
    }

    @Test
    fun opening_guard_is_normalized_for_every_raw_combination() {
        var checked = 0
        for (route in ShellRoute.entries) {
            for (entry in ShellSettingsEntry.entries) {
                for (searchMode in listOf(false, true)) {
                    for (reading in listOf(false, true)) {
                        for (key in listOf(null, "m-1")) {
                            for (opening in listOf(false, true)) {
                                val raw = ShellStateDto(
                                    route = route,
                                    settingsEntry = entry,
                                    searchMode = searchMode,
                                    readingSearchResult = reading,
                                    selectedSearchResultKey = key,
                                    openingSearchResult = opening,
                                )
                                val fixed = raw.normalized()
                                assertTrue("invariant broken: $raw -> $fixed", fixed.invariantsHold())
                                // The guard never survives without search + reading.
                                if (fixed.openingSearchResult) {
                                    assertTrue(fixed.searchMode && fixed.readingSearchResult)
                                }
                                assertEquals(fixed, fixed.normalized())
                                assertEquals(fixed, state(save(fixed)))
                                checked += 1
                            }
                        }
                    }
                }
            }
        }
        assertEquals(5 * 3 * 2 * 2 * 2 * 2, checked)
    }

    @Test
    fun route_helpers_align_routes_and_settings_entries() {
        assertEquals(ShellSettingsEntry.Root, ShellRoute.Chat.settingsEntry())
        assertEquals(ShellSettingsEntry.Root, ShellRoute.Favorites.settingsEntry())
        assertEquals(ShellSettingsEntry.Root, ShellRoute.Settings.settingsEntry())
        assertEquals(ShellSettingsEntry.ImageApi, ShellRoute.ImageSettings.settingsEntry())
        assertEquals(ShellSettingsEntry.ApiProfiles, ShellRoute.ApiSettings.settingsEntry())

        assertEquals(ShellRoute.Settings, ShellSettingsEntry.Root.route())
        assertEquals(ShellRoute.ImageSettings, ShellSettingsEntry.ImageApi.route())
        assertEquals(ShellRoute.ApiSettings, ShellSettingsEntry.ApiProfiles.route())

        for (entry in ShellSettingsEntry.entries) {
            assertEquals(entry, entry.route().settingsEntry())
        }
    }
}
