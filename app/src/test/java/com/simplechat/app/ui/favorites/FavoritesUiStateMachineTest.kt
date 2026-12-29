package com.simplechat.app.ui.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM port of the former Rust `favorites_ui` suite
 * (all 39 tests) plus pure checks of the wire/state contract.
 *
 * Rust test names are kept as Kotlin test names so the translation can be
 * audited one-for-one. `state(json)` mirrors `FavoritesUiState::restore`,
 * `json(state)` mirrors `to_json`, `event(json)` mirrors serde event parsing
 * and `apply`/`on` check [FavoritesUiMachine.invariantsHold] after every
 * transition. The only intentional mapping difference is the `u64` saturation
 * bound: the Kotlin DTO uses `Long`, so `u64::MAX` restores as `Long.MAX_VALUE`
 * and keeps saturating there (see `generation_saturates_instead_of_wrapping`).
 */
class FavoritesUiStateMachineTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"""
        const val U64_MAX: Long = Long.MAX_VALUE
    }

    private fun state(json: String): FavoritesUiStateDto =
        FavoritesUiMachine.restore(json).also { assertTrue(FavoritesUiMachine.invariantsHold(it)) }

    private fun json(state: FavoritesUiStateDto): String =
        FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), state)

    private fun event(json: String): FavoritesUiEvent =
        checkNotNull(FavoritesUiMachine.parseEvent(json)) { "valid event json: $json" }

    private fun apply(state: FavoritesUiStateDto, event: FavoritesUiEvent): FavoritesUiStateDto {
        val next = FavoritesUiMachine.apply(state, event)
        assertTrue("invariant broken by $event: $next", FavoritesUiMachine.invariantsHold(next))
        return next
    }

    private fun on(state: FavoritesUiStateDto, eventJson: String): FavoritesUiStateDto =
        apply(state, event(eventJson))

    private fun query(value: String) = FavoritesUiEvent.UpdateQuery(value)
    private fun folder(id: String?) = FavoritesUiEvent.SelectFolder(id)
    private fun deleted(id: String) = FavoritesUiEvent.FolderDeleted(id)
    private fun refresh() = FavoritesUiEvent.RefreshSearch
    private fun hydrate(groupMode: String, sortMode: String) =
        FavoritesUiEvent.HydratePreferences(groupMode, sortMode)

    private fun setGroup(id: String) = FavoritesUiEvent.SetGroupMode(id)
    private fun setSort(id: String) = FavoritesUiEvent.SetSortMode(id)
    private fun toggleGroup(key: String) = FavoritesUiEvent.ToggleGroupCollapsed(key)
    private fun clearGroups() = FavoritesUiEvent.ClearCollapsedGroups

    private fun prefs(groupMode: String, sortMode: String) =
        FavoritesUiStateDto(groupModeId = groupMode, sortModeId = sortMode)

    // ── Wire shape ───────────────────────────────────────────────────────────

    @Test
    fun default_state_json_is_locked() {
        val default = FavoritesUiStateDto()
        assertEquals(default, state(DEFAULT_JSON))
        assertEquals(DEFAULT_JSON, json(default))
        assertEquals("", default.query)
        assertNull(default.folderFilter)
        assertEquals(0L, default.searchGeneration)
        assertEquals("CONVERSATION", default.groupModeId)
        assertEquals("NEWEST", default.sortModeId)
        assertEquals(FavoritesUiMachine.DEFAULT_GROUP_MODE_ID, default.groupModeId)
        assertEquals(FavoritesUiMachine.DEFAULT_SORT_MODE_ID, default.sortModeId)
        assertTrue(default.collapsedGroupKeys.isEmpty())
        assertTrue(FavoritesUiMachine.invariantsHold(default))
    }

    @Test
    fun state_json_is_locked_and_camel_case() {
        val searching = apply(FavoritesUiStateDto(), query("needle"))
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(searching),
        )
        assertEquals(searching, state(json(searching)))

        val filtered = apply(searching, folder("f1"))
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(filtered),
        )
        assertEquals(filtered, state(json(filtered)))

        val refreshed = apply(filtered, refresh())
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(refreshed),
        )

        val deletedState = apply(refreshed, deleted("f1"))
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(deletedState),
        )
        assertEquals(deletedState, state(json(deletedState)))
    }

    @Test
    fun event_json_shapes_are_locked() {
        val cases = listOf(
            query("needle") to """{"type":"updateQuery","value":"needle"}""",
            folder("f1") to """{"type":"selectFolder","id":"f1"}""",
            folder(null) to """{"type":"selectFolder","id":null}""",
            deleted("f1") to """{"type":"folderDeleted","id":"f1"}""",
            refresh() to """{"type":"refreshSearch"}""",
            hydrate("FOLDER", "MESSAGE_OLDEST") to
                """{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST"}""",
            setGroup("FOLDER") to """{"type":"setGroupMode","id":"FOLDER"}""",
            setSort("OLDEST") to """{"type":"setSortMode","id":"OLDEST"}""",
            toggleGroup("CONVERSATION:c1") to
                """{"type":"toggleGroupCollapsed","key":"CONVERSATION:c1"}""",
            clearGroups() to """{"type":"clearCollapsedGroups"}""",
        )
        for ((value, eventJson) in cases) {
            assertEquals("parsed $eventJson", value, event(eventJson))
        }

        // `id` is optional on selectFolder; omitting it means "all favorites".
        assertEquals(folder(null), event("""{"type":"selectFolder"}"""))

        // Both preference ids are optional on hydratePreferences; an omitted
        // id deserializes as "" and the transition falls back to its default.
        assertEquals(hydrate("", ""), event("""{"type":"hydratePreferences"}"""))
        assertEquals(
            hydrate("FOLDER", ""),
            event("""{"type":"hydratePreferences","groupModeId":"FOLDER"}"""),
        )
        assertEquals(
            hydrate("", "OLDEST"),
            event("""{"type":"hydratePreferences","sortModeId":"OLDEST"}"""),
        )
    }

    // ── updateQuery ──────────────────────────────────────────────────────────

    @Test
    fun update_query_preserves_the_raw_value_and_bumps_generation() {
        val next = apply(FavoritesUiStateDto(), query("  needle  "))
        assertEquals("  needle  ", next.query)
        assertNull(next.folderFilter)
        assertEquals(1L, next.searchGeneration)
        assertTrue(FavoritesUiMachine.invariantsHold(next))

        // Whitespace-only differs from the empty string and is stored raw too.
        val spaces = apply(FavoritesUiStateDto(), query("   "))
        assertEquals("   ", spaces.query)
        assertEquals(1L, spaces.searchGeneration)
    }

    @Test
    fun update_query_with_the_same_value_still_bumps_generation() {
        // Unlike history search, the old favorites `updateQuery` always ran
        // `refreshSearch()`; the same raw value is therefore a real retry.
        val first = apply(FavoritesUiStateDto(), query("needle"))
        assertEquals(1L, first.searchGeneration)

        val same = apply(first, query("needle"))
        assertEquals("needle", same.query)
        assertEquals(2L, same.searchGeneration)
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(same),
        )

        val again = apply(same, query("needle"))
        assertEquals(3L, again.searchGeneration)

        // Even the empty string re-submitted against the default state.
        val blank = apply(FavoritesUiStateDto(), query(""))
        assertEquals("", blank.query)
        assertEquals(1L, blank.searchGeneration)
    }

    @Test
    fun update_query_never_touches_the_folder_filter() {
        val filtered = apply(
            apply(FavoritesUiStateDto(), folder("f1")),
            query("needle"),
        )
        assertEquals("f1", filtered.folderFilter)
        assertEquals(1L, filtered.searchGeneration)

        val other = apply(filtered, query("other"))
        assertEquals("f1", other.folderFilter)
        assertEquals(2L, other.searchGeneration)
    }

    // ── selectFolder ─────────────────────────────────────────────────────────

    @Test
    fun select_folder_sets_the_filter_without_bumping_generation() {
        val searching = apply(FavoritesUiStateDto(), query("needle"))
        val f1 = apply(searching, folder("f1"))
        assertEquals("f1", f1.folderFilter)
        assertEquals("needle", f1.query)
        assertEquals("selectFolder never re-queried", 1L, f1.searchGeneration)

        val f2 = apply(f1, folder("f2"))
        assertEquals("f2", f2.folderFilter)
        assertEquals(1L, f2.searchGeneration)

        val all = apply(f2, folder(null))
        assertNull(all.folderFilter)
        assertEquals(1L, all.searchGeneration)
        assertEquals("needle", all.query)
    }

    @Test
    fun select_folder_blank_normalizes_to_none() {
        val filtered = apply(FavoritesUiStateDto(), folder("f1"))
        for (blank in listOf("", "   ", "\t\n")) {
            val cleared = apply(filtered, folder(blank))
            assertNull("blank filter ${blank.length} chars", cleared.folderFilter)
            assertEquals(filtered.searchGeneration, cleared.searchGeneration)
            assertTrue(FavoritesUiMachine.invariantsHold(cleared))
        }

        // Same normalization on the raw wire shape.
        val cleared = on(filtered, """{"type":"selectFolder","id":"   "}""")
        assertNull(cleared.folderFilter)

        // Only blank ids are repaired; a non-blank id is kept verbatim and is
        // not trimmed, so it still matches the stored folder id exactly.
        val padded = apply(filtered, folder(" f1 "))
        assertEquals(" f1 ", padded.folderFilter)
        assertTrue(FavoritesUiMachine.invariantsHold(padded))
    }

    @Test
    fun select_folder_accepts_explicit_null_and_omitted_id() {
        val filtered = apply(FavoritesUiStateDto(), folder("f1"))
        assertNull(on(filtered, """{"type":"selectFolder","id":null}""").folderFilter)
        assertNull(on(filtered, """{"type":"selectFolder"}""").folderFilter)
        // Both forms leave the generation alone.
        assertEquals(
            filtered.searchGeneration,
            on(filtered, """{"type":"selectFolder","id":null}""").searchGeneration,
        )
        assertEquals(
            filtered.searchGeneration,
            on(filtered, """{"type":"selectFolder"}""").searchGeneration,
        )
    }

    @Test
    fun selecting_the_same_folder_is_a_no_op() {
        val filtered = apply(FavoritesUiStateDto(), folder("f1"))
        assertEquals(filtered, apply(filtered, folder("f1")))

        val default = FavoritesUiStateDto()
        assertEquals(default, apply(default, folder(null)))
        // A blank id normalizes to None, so it is a no-op against "all" too.
        assertEquals(default, apply(default, folder("   ")))
    }

    // ── folderDeleted ────────────────────────────────────────────────────────

    @Test
    fun folder_deleted_clears_the_matching_filter_and_bumps_generation() {
        var current = apply(FavoritesUiStateDto(), query("needle"))
        current = apply(current, folder("f1"))
        val deletedState = apply(current, deleted("f1"))
        assertNull(deletedState.folderFilter)
        assertEquals("needle", deletedState.query)
        assertEquals(2L, deletedState.searchGeneration)
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(deletedState),
        )

        // The ViewModel follows with `refreshSearch`, bumping once more; the
        // replacement search runs for that last generation.
        val refreshed = apply(deletedState, refresh())
        assertNull(refreshed.folderFilter)
        assertEquals("needle", refreshed.query)
        assertEquals(3L, refreshed.searchGeneration)
    }

    @Test
    fun folder_deleted_keeps_another_filter_but_still_bumps_generation() {
        var current = apply(FavoritesUiStateDto(), query("needle"))
        current = apply(current, folder("f2"))
        val other = apply(current, deleted("f1"))
        assertEquals("f2", other.folderFilter)
        assertEquals("needle", other.query)
        assertEquals(2L, other.searchGeneration)

        val matching = apply(other, deleted("f2"))
        assertNull(matching.folderFilter)
        assertEquals(3L, matching.searchGeneration)
    }

    @Test
    fun folder_deleted_without_a_filter_still_bumps_generation() {
        val next = apply(FavoritesUiStateDto(), deleted("f1"))
        assertNull(next.folderFilter)
        assertEquals("", next.query)
        assertEquals(1L, next.searchGeneration)
        assertEquals(
            """{"query":"","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(next),
        )
    }

    @Test
    fun folder_deleted_matches_the_filter_id_verbatim() {
        // A filter for "F1" is not the deleted folder "f1".
        val upper = apply(FavoritesUiStateDto(), folder("F1"))
        val lowerDeleted = apply(upper, deleted("f1"))
        assertEquals("F1", lowerDeleted.folderFilter)
        assertEquals(1L, lowerDeleted.searchGeneration)

        val paddedDeleted = apply(lowerDeleted, deleted(" F1 "))
        assertEquals("F1", paddedDeleted.folderFilter)
        assertEquals(2L, paddedDeleted.searchGeneration)

        val matching = apply(paddedDeleted, deleted("F1"))
        assertNull(matching.folderFilter)
        assertEquals(3L, matching.searchGeneration)

        // Non-blank filters are kept verbatim, so the exact same text clears it.
        val padded = apply(FavoritesUiStateDto(), folder(" f1 "))
        val other = apply(padded, deleted("f1"))
        assertEquals(" f1 ", other.folderFilter)
        val same = apply(padded, deleted(" f1 "))
        assertNull(same.folderFilter)
    }

    @Test
    fun folder_deleted_preserves_the_raw_query() {
        var current = apply(FavoritesUiStateDto(), query("  needle  "))
        current = apply(current, folder("f1"))
        val next = apply(current, deleted("f1"))
        assertEquals("  needle  ", next.query)
        assertNull(next.folderFilter)
        assertEquals(2L, next.searchGeneration)
    }

    // ── refreshSearch ────────────────────────────────────────────────────────

    @Test
    fun refresh_bumps_generation_and_keeps_query_and_filter() {
        var current = apply(FavoritesUiStateDto(), query("needle"))
        current = apply(current, folder("f1"))
        assertEquals(1L, current.searchGeneration)

        val firstRefresh = apply(current, refresh())
        assertEquals("needle", firstRefresh.query)
        assertEquals("f1", firstRefresh.folderFilter)
        assertEquals(2L, firstRefresh.searchGeneration)

        val secondRefresh = apply(firstRefresh, refresh())
        assertEquals("needle", secondRefresh.query)
        assertEquals("f1", secondRefresh.folderFilter)
        assertEquals(3L, secondRefresh.searchGeneration)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(secondRefresh),
        )
    }

    @Test
    fun refresh_on_a_blank_query_still_bumps_generation() {
        val first = apply(FavoritesUiStateDto(), refresh())
        assertEquals("", first.query)
        assertNull(first.folderFilter)
        assertEquals(1L, first.searchGeneration)

        val second = apply(first, refresh())
        assertEquals(2L, second.searchGeneration)

        // Whitespace-only is blank for the ViewModel but still raw and has a
        // filter that a refresh must preserve.
        var spaced = apply(second, query("   "))
        spaced = apply(spaced, folder("f1"))
        val refreshed = apply(spaced, refresh())
        assertEquals("   ", refreshed.query)
        assertEquals("f1", refreshed.folderFilter)
        assertEquals(4L, refreshed.searchGeneration)
    }

    // ── generation accounting ────────────────────────────────────────────────

    @Test
    fun generation_is_monotonic_across_update_select_delete_and_refresh() {
        var current = FavoritesUiStateDto()
        assertEquals(0L, current.searchGeneration)

        // selectFolder never consumes a generation, even when it changes the
        // filter or clears it.
        current = apply(current, folder("f1"))
        assertEquals(0L, current.searchGeneration)
        current = apply(current, folder("f1"))
        assertEquals(0L, current.searchGeneration)

        current = apply(current, query("a")) // 1
        assertEquals(1L, current.searchGeneration)
        current = apply(current, folder("f2"))
        assertEquals(1L, current.searchGeneration)
        current = apply(current, query("a")) // same value still bumps: 2
        assertEquals(2L, current.searchGeneration)
        current = apply(current, refresh()) // 3
        assertEquals(3L, current.searchGeneration)
        current = apply(current, deleted("f2")) // 4 (also clears the filter)
        assertEquals(4L, current.searchGeneration)
        assertNull(current.folderFilter)
        current = apply(current, query("")) // 5
        assertEquals(5L, current.searchGeneration)
        current = apply(current, refresh()) // 6 (blank refresh still bumps)
        assertEquals(6L, current.searchGeneration)
        current = apply(current, deleted("missing")) // 7
        assertEquals(7L, current.searchGeneration)
        current = apply(current, folder(null))
        assertEquals(7L, current.searchGeneration)
        current = apply(current, query("b")) // 8
        assertEquals(8L, current.searchGeneration)
        assertTrue(FavoritesUiMachine.invariantsHold(current))
        assertEquals(
            """{"query":"b","folderFilter":null,"searchGeneration":8,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(current),
        )
    }

    @Test
    fun every_invalidating_event_yields_a_fresh_generation_while_select_folder_does_not() {
        // Simulates the Kotlin guard: a request token `(query, generation)` is
        // only current while the snapshot still carries that generation.
        var current = apply(FavoritesUiStateDto(), query("first"))
        val first = current.searchGeneration

        // New query: the first request is stale.
        current = apply(current, query("second"))
        val second = current.searchGeneration
        assertNotEquals(first, second)

        // Selecting a folder keeps an in-flight request for "second" valid.
        val selected = apply(current, folder("f1"))
        assertEquals(second, selected.searchGeneration)
        current = selected

        // A refresh of the same query invalidates the earlier request.
        current = apply(current, refresh())
        val third = current.searchGeneration
        assertNotEquals(second, third)

        // A folder deletion invalidates the refresh request before the
        // follow-up refresh even runs.
        current = apply(current, deleted("f1"))
        val fourth = current.searchGeneration
        assertNotEquals(third, fourth)

        // The follow-up refresh that the ViewModel launches gets yet another
        // generation; only its answer may be committed.
        current = apply(current, refresh())
        val fifth = current.searchGeneration
        assertNotEquals(fourth, fifth)
        assertEquals("second", current.query)
        assertNull(current.folderFilter)
    }

    @Test
    fun generation_saturates_instead_of_wrapping() {
        val max = state(
            """{"query":"needle","folderFilter":"f1","searchGeneration":18446744073709551615,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
        )
        // The former Rust range is u64; the Kotlin Long DTO clamps u64 values
        // above Long.MAX_VALUE to Long.MAX_VALUE so saturation still holds.
        assertEquals(U64_MAX, max.searchGeneration)

        val refreshed = apply(max, refresh())
        assertEquals(U64_MAX, refreshed.searchGeneration)
        assertTrue(FavoritesUiMachine.invariantsHold(refreshed))

        val retyped = apply(max, query("needle"))
        assertEquals(U64_MAX, retyped.searchGeneration)

        val deletedState = apply(max, deleted("f1"))
        assertEquals(U64_MAX, deletedState.searchGeneration)
        assertNull(deletedState.folderFilter)
    }

    // ── preferences: hydratePreferences / setGroupMode / setSortMode ─────────

    @Test
    fun preference_ids_and_defaults_are_locked() {
        assertEquals(listOf("CONVERSATION", "FOLDER"), FavoritesUiMachine.GROUP_MODE_IDS)
        assertEquals(
            listOf("NEWEST", "OLDEST", "MESSAGE_NEWEST", "MESSAGE_OLDEST"),
            FavoritesUiMachine.SORT_MODE_IDS,
        )
        assertEquals("CONVERSATION", FavoritesUiMachine.DEFAULT_GROUP_MODE_ID)
        assertEquals("NEWEST", FavoritesUiMachine.DEFAULT_SORT_MODE_ID)
        for (id in FavoritesUiMachine.GROUP_MODE_IDS) {
            assertTrue("group id $id", FavoritesUiMachine.isGroupModeId(id))
        }
        for (id in FavoritesUiMachine.SORT_MODE_IDS) {
            assertTrue("sort id $id", FavoritesUiMachine.isSortModeId(id))
        }
        for (invalid in listOf(
            "", " ", "FOLDER ", " FOLDER", "folder", "Folder", "UNKNOWN", "MESSAGE_NEWEST",
        )) {
            assertFalse("group id $invalid", FavoritesUiMachine.isGroupModeId(invalid))
        }
        for (invalid in listOf(
            "", " ", "NEWEST ", " NEWEST", "newest", "MESSAGE_NEW", "RELEVANCE", "FOLDER",
        )) {
            assertFalse("sort id $invalid", FavoritesUiMachine.isSortModeId(invalid))
        }
    }

    @Test
    fun set_group_mode_applies_only_valid_ids_and_never_touches_search_state() {
        var current = apply(FavoritesUiStateDto(), query("needle"))
        current = apply(current, folder("f1"))
        current = apply(current, refresh())
        val before = current
        assertEquals(2L, before.searchGeneration)

        val folderMode = apply(current, setGroup("FOLDER"))
        assertEquals("FOLDER", folderMode.groupModeId)
        assertEquals("NEWEST", folderMode.sortModeId)
        assertEquals("needle", folderMode.query)
        assertEquals("f1", folderMode.folderFilter)
        assertEquals(2L, folderMode.searchGeneration)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"FOLDER","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(folderMode),
        )

        // Choosing the active mode again is a true no-op; the other preference
        // field is untouched.
        assertEquals(folderMode, apply(folderMode, setGroup("FOLDER")))

        // Every invalid id is ignored (state unchanged), never coerced.
        for (invalid in listOf(
            "", "   ", "folder", "Folder", " FOLDER", "FOLDER ", "UNKNOWN", "MESSAGE_NEWEST",
            "CONVERSATION ",
        )) {
            assertEquals("invalid group id $invalid", folderMode, apply(folderMode, setGroup(invalid)))
        }

        // Back to the default mode explicitly; sort and search state stay put.
        val conversation = apply(folderMode, setGroup("CONVERSATION"))
        assertEquals("CONVERSATION", conversation.groupModeId)
        assertEquals("NEWEST", conversation.sortModeId)
        assertEquals("needle", conversation.query)
        assertEquals("f1", conversation.folderFilter)
        assertEquals(2L, conversation.searchGeneration)
        assertEquals(before.copy(groupModeId = "CONVERSATION"), conversation)
    }

    @Test
    fun set_sort_mode_round_trips_every_valid_id_and_ignores_invalid_ones() {
        var current = apply(prefs("FOLDER", "NEWEST"), query("needle"))
        current = apply(current, folder("f1"))
        current = apply(current, refresh())
        val generation = current.searchGeneration
        assertEquals(2L, generation)

        for (id in FavoritesUiMachine.SORT_MODE_IDS) {
            val next = apply(current, setSort(id))
            assertEquals(id, next.sortModeId)
            assertEquals("sort must not touch group", "FOLDER", next.groupModeId)
            assertEquals("needle", next.query)
            assertEquals("f1", next.folderFilter)
            assertEquals(generation, next.searchGeneration)
            assertEquals(next, state(json(next)))
            // Re-selecting the active sort is a true no-op.
            assertEquals(next, apply(next, setSort(id)))
        }

        val oldest = apply(current, setSort("OLDEST"))
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"FOLDER","sortModeId":"OLDEST","collapsedGroupKeys":[]}""",
            json(oldest),
        )

        for (invalid in listOf(
            "", "   ", "newest", "oldest", "Newest", " NEWEST", "NEWEST ", "MESSAGE_NEW",
            "MESSAGE_NEWEST_", "UNKNOWN", "CONVERSATION",
        )) {
            assertEquals("invalid sort id $invalid", oldest, apply(oldest, setSort(invalid)))
        }
    }

    @Test
    fun hydrate_preferences_adopts_both_settings_fields_without_bumping_generation() {
        var current = apply(FavoritesUiStateDto(), query("needle"))
        current = apply(current, folder("f1"))
        current = apply(current, refresh()) // generation 2
        // Optimistic local choices made before the settings flow arrives.
        current = apply(current, setGroup("FOLDER"))
        current = apply(current, setSort("MESSAGE_OLDEST"))
        assertEquals(2L, current.searchGeneration)

        // The stored settings are authoritative: both fields are adopted, even
        // when that overrides the optimistic choices.
        val hydrated = apply(current, hydrate("CONVERSATION", "OLDEST"))
        assertEquals("CONVERSATION", hydrated.groupModeId)
        assertEquals("OLDEST", hydrated.sortModeId)
        assertEquals("needle", hydrated.query)
        assertEquals("f1", hydrated.folderFilter)
        assertEquals("hydrate never bumps the generation", 2L, hydrated.searchGeneration)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"OLDEST","collapsedGroupKeys":[]}""",
            json(hydrated),
        )

        // Hydrating the values already stored is a true no-op (echo-loop guard).
        assertEquals(hydrated, apply(hydrated, hydrate("CONVERSATION", "OLDEST")))
        assertEquals(hydrated, state(json(hydrated)))

        // Hydrating a different valid pair replaces both fields.
        val next = apply(hydrated, hydrate("FOLDER", "MESSAGE_NEWEST"))
        assertEquals("FOLDER", next.groupModeId)
        assertEquals("MESSAGE_NEWEST", next.sortModeId)
        assertEquals(2L, next.searchGeneration)
        assertEquals("needle", next.query)
        assertEquals("f1", next.folderFilter)
    }

    @Test
    fun hydrate_preferences_falls_back_to_default_per_field_for_invalid_ids() {
        val start = prefs("FOLDER", "MESSAGE_OLDEST")

        // A garbage id resets only its own field to the default; the other
        // field is still adopted from the settings payload.
        val badGroup = apply(start, hydrate("bogus", "OLDEST"))
        assertEquals("CONVERSATION", badGroup.groupModeId)
        assertEquals("OLDEST", badGroup.sortModeId)

        val badSort = apply(start, hydrate("FOLDER", "bogus"))
        assertEquals("FOLDER", badSort.groupModeId)
        assertEquals("NEWEST", badSort.sortModeId)

        // Blank, padded and wrong-case ids are all invalid.
        for (invalid in listOf(
            "", "   ", "folder", " FOLDER", "FOLDER ", "CONVERSATION_", "MESSAGE_NEWEST",
        )) {
            val next = apply(start, hydrate(invalid, "MESSAGE_NEWEST"))
            assertEquals(
                "group id $invalid must fall back to default",
                "CONVERSATION",
                next.groupModeId,
            )
            assertEquals("sort id from the same hydrate", "MESSAGE_NEWEST", next.sortModeId)
        }
        for (invalid in listOf(
            "", "   ", "newest", " NEWEST", "NEWEST ", "MESSAGE_NEW", "FOLDER",
        )) {
            val next = apply(start, hydrate("FOLDER", invalid))
            assertEquals("group id from the same hydrate", "FOLDER", next.groupModeId)
            assertEquals("sort id $invalid must fall back to default", "NEWEST", next.sortModeId)
        }

        // The same fallback happens on the raw wire shape, including omitted
        // fields: every field is independent.
        val cleared = on(
            start,
            """{"type":"hydratePreferences","groupModeId":"bogus","sortModeId":"bogus"}""",
        )
        assertEquals(FavoritesUiStateDto(), cleared)
        assertEquals(
            prefs("FOLDER", "NEWEST"),
            on(start, """{"type":"hydratePreferences","groupModeId":"FOLDER"}"""),
        )
        assertEquals(
            prefs("CONVERSATION", "OLDEST"),
            on(start, """{"type":"hydratePreferences","sortModeId":"OLDEST"}"""),
        )
        assertEquals(
            FavoritesUiStateDto(),
            on(start, """{"type":"hydratePreferences"}"""),
        )
    }

    @Test
    fun preference_events_never_bump_generation_and_keep_an_in_flight_request_valid() {
        // Mirrors the Kotlin commit guard: a request token `(query, generation)`
        // stays valid while the snapshot still carries that exact pair.
        var current = apply(FavoritesUiStateDto(), query("needle"))
        val request = current.query to current.searchGeneration
        assertEquals(1L, request.second)

        for (event in listOf(
            setGroup("FOLDER"),
            setSort("MESSAGE_OLDEST"),
            hydrate("CONVERSATION", "NEWEST"),
            hydrate("FOLDER", "OLDEST"),
            setGroup("UNKNOWN"), // ignored
            setSort("UNKNOWN"), // ignored
            setGroup("CONVERSATION"),
            setSort("NEWEST"),
        )) {
            current = apply(current, event)
            assertEquals("generation changed by $event", 1L, current.searchGeneration)
            assertEquals("needle", current.query)
            assertEquals("in-flight request token invalidated by $event", request, current.query to current.searchGeneration)
        }

        // Search events, in turn, never change the displayed preferences.
        var withPrefs = apply(FavoritesUiStateDto(), setGroup("FOLDER"))
        withPrefs = apply(withPrefs, setSort("MESSAGE_OLDEST"))
        for (event in listOf(
            query("needle"),
            folder("f1"),
            refresh(),
            deleted("f1"),
            query(""),
        )) {
            withPrefs = apply(withPrefs, event)
            assertEquals("after $event", "FOLDER", withPrefs.groupModeId)
            assertEquals("after $event", "MESSAGE_OLDEST", withPrefs.sortModeId)
        }
        assertEquals(4L, withPrefs.searchGeneration)
        assertEquals(
            """{"query":"","folderFilter":null,"searchGeneration":4,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
            json(withPrefs),
        )
    }

    // ── collapsed groups: toggleGroupCollapsed / clearCollapsedGroups ────────

    @Test
    fun toggle_group_collapsed_appends_and_removes_keys_in_order() {
        // Every group starts expanded: the collapsed list is empty by default.
        var current = FavoritesUiStateDto()
        assertTrue(current.collapsedGroupKeys.isEmpty())

        // First tap collapses a group: its composite key is appended.
        current = apply(current, toggleGroup("CONVERSATION:c1"))
        assertEquals(listOf("CONVERSATION:c1"), current.collapsedGroupKeys)
        assertEquals(
            """{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["CONVERSATION:c1"]}""",
            json(current),
        )
        assertEquals(current, state(json(current)))

        // A second key is appended after the first (first-collapse order).
        current = apply(current, toggleGroup("FOLDER:f1"))
        assertEquals(
            listOf("CONVERSATION:c1", "FOLDER:f1"),
            current.collapsedGroupKeys,
        )

        // Tapping the first key again expands it: remove it, keep the order of
        // the remaining keys.
        val expandedFirst = apply(current, toggleGroup("CONVERSATION:c1"))
        assertEquals(listOf("FOLDER:f1"), expandedFirst.collapsedGroupKeys)
        assertFalse(expandedFirst.collapsedGroupKeys.contains("CONVERSATION:c1"))
        // Re-collapsing appends it after the keys that are still collapsed.
        val reCollapsed = apply(expandedFirst, toggleGroup("CONVERSATION:c1"))
        assertEquals(
            listOf("FOLDER:f1", "CONVERSATION:c1"),
            reCollapsed.collapsedGroupKeys,
        )

        // Toggling every key off again returns to the default JSON.
        var expandedAll = current
        expandedAll = apply(expandedAll, toggleGroup("CONVERSATION:c1"))
        expandedAll = apply(expandedAll, toggleGroup("FOLDER:f1"))
        assertTrue(expandedAll.collapsedGroupKeys.isEmpty())
        assertEquals(FavoritesUiStateDto(), expandedAll)
        assertEquals(DEFAULT_JSON, json(expandedAll))
    }

    @Test
    fun toggle_group_collapsed_ignores_blank_keys_and_keeps_non_blank_keys_verbatim() {
        val start = apply(prefs("FOLDER", "OLDEST"), toggleGroup("FOLDER:f1"))
        val beforeJson = json(start)

        // Empty / whitespace-only keys are ignored entirely (same state, same
        // JSON, no duplicate, no generation change).
        for (blank in listOf("", " ", "   ", "\t\n", " \t ")) {
            val after = apply(start, toggleGroup(blank))
            assertEquals("blank key ${blank.length} chars must be ignored", start, after)
            assertEquals(beforeJson, json(after))
        }

        // Non-blank keys are opaque and kept verbatim (not trimmed): " f1 " and
        // "FOLDER:f1" are different keys, and only the exact same key toggles.
        val padded = apply(start, toggleGroup(" FOLDER:f1 "))
        assertEquals(
            listOf("FOLDER:f1", " FOLDER:f1 "),
            padded.collapsedGroupKeys,
        )
        assertEquals(
            listOf(" FOLDER:f1 "),
            apply(padded, toggleGroup("FOLDER:f1")).collapsedGroupKeys,
        )
        assertEquals(
            listOf("FOLDER:f1"),
            apply(padded, toggleGroup(" FOLDER:f1 ")).collapsedGroupKeys,
        )
        // A key without the mode prefix is a distinct key too.
        val unprefixed = apply(start, toggleGroup("f1"))
        assertEquals(listOf("FOLDER:f1", "f1"), unprefixed.collapsedGroupKeys)
        // The same key under another grouping mode is also distinct (the page
        // keys by "${groupMode.id}:${group.key}"); grouping mode changes do
        // not rewrite existing keys.
        val otherMode = apply(start, toggleGroup("CONVERSATION:f1"))
        assertEquals(
            listOf("FOLDER:f1", "CONVERSATION:f1"),
            otherMode.collapsedGroupKeys,
        )
    }

    @Test
    fun clear_collapsed_groups_only_empties_the_collapsed_keys() {
        var current = apply(FavoritesUiStateDto(), query("needle"))
        current = apply(current, folder("f1"))
        current = apply(current, refresh()) // generation 2
        current = apply(current, setGroup("FOLDER"))
        current = apply(current, setSort("MESSAGE_OLDEST"))
        current = apply(current, toggleGroup("FOLDER:f1"))
        current = apply(current, toggleGroup("FOLDER:__unfiled__"))
        assertEquals(2, current.collapsedGroupKeys.size)

        val cleared = apply(current, clearGroups())
        assertTrue(cleared.collapsedGroupKeys.isEmpty())
        assertTrue(FavoritesUiMachine.invariantsHold(cleared))
        // Everything else is untouched: search, preferences, generation.
        assertEquals("needle", cleared.query)
        assertEquals("f1", cleared.folderFilter)
        assertEquals(2L, cleared.searchGeneration)
        assertEquals("FOLDER", cleared.groupModeId)
        assertEquals("MESSAGE_OLDEST", cleared.sortModeId)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
            json(cleared),
        )

        // Clearing an already-empty list is a true no-op.
        assertEquals(cleared, apply(cleared, clearGroups()))
        assertEquals(FavoritesUiStateDto(), apply(FavoritesUiStateDto(), clearGroups()))
    }

    @Test
    fun group_collapse_events_are_orthogonal_to_search_and_preferences() {
        // Mirrors the Kotlin commit guard: collapsing a group while a search is
        // in flight keeps the `(query, generation)` token valid.
        var current = apply(FavoritesUiStateDto(), query("needle"))
        val request = current.query to current.searchGeneration
        assertEquals(1L, request.second)

        for (event in listOf(
            toggleGroup("CONVERSATION:c1"),
            toggleGroup("FOLDER:f1"),
            toggleGroup("   "), // ignored
            clearGroups(),
            toggleGroup("CONVERSATION:c1"),
        )) {
            current = apply(current, event)
            assertEquals("generation changed by $event", 1L, current.searchGeneration)
            assertEquals("needle", current.query)
            assertEquals("in-flight request token invalidated by $event", request, current.query to current.searchGeneration)
        }
        assertEquals(listOf("CONVERSATION:c1"), current.collapsedGroupKeys)
        // Collapse events never touch the folder filter or preferences either.
        assertNull(current.folderFilter)
        assertEquals("CONVERSATION", current.groupModeId)
        assertEquals("NEWEST", current.sortModeId)

        // Search events and preference events, in turn, never change the
        // collapsed keys (the old `remember` map survived all of them too).
        var withCollapsed = apply(FavoritesUiStateDto(), setGroup("FOLDER"))
        withCollapsed = apply(withCollapsed, setSort("MESSAGE_OLDEST"))
        withCollapsed = apply(withCollapsed, toggleGroup("FOLDER:f1"))
        withCollapsed = apply(withCollapsed, toggleGroup("CONVERSATION:c1"))
        for (event in listOf(
            query("needle"),
            folder("f1"),
            refresh(),
            deleted("f1"),
            query(""),
            setGroup("CONVERSATION"),
            setSort("OLDEST"),
            hydrate("CONVERSATION", "NEWEST"),
        )) {
            withCollapsed = apply(withCollapsed, event)
            assertEquals(
                "collapsed keys changed by $event",
                listOf("FOLDER:f1", "CONVERSATION:c1"),
                withCollapsed.collapsedGroupKeys,
            )
        }
        assertEquals(4L, withCollapsed.searchGeneration)
        assertEquals(
            """{"query":"","folderFilter":null,"searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1"]}""",
            json(withCollapsed),
        )
    }

    // ── restore ──────────────────────────────────────────────────────────────

    @Test
    fun restore_round_trips_a_filtered_snapshot() {
        var current = apply(FavoritesUiStateDto(), query("needle"))
        current = apply(current, folder("f1"))
        current = apply(current, refresh())
        val encoded = json(current)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            encoded,
        )

        val restored = state(encoded)
        assertEquals(current, restored)
        assertTrue(FavoritesUiMachine.invariantsHold(restored))
        // A restored snapshot is still a live state machine; its generation
        // keeps increasing and the restored filter is still active.
        val refreshed = apply(restored, refresh())
        assertEquals(3L, refreshed.searchGeneration)
        assertEquals("f1", refreshed.folderFilter)
        val deletedState = apply(refreshed, deleted("f1"))
        assertEquals(4L, deletedState.searchGeneration)
        assertNull(deletedState.folderFilter)
    }

    @Test
    fun restore_rejects_malformed_or_wrong_shaped_json() {
        for (bad in listOf(
            "not json",
            "{",
            "[]",
            "null",
            "true",
            "\"needle\"",
            "100",
            """{"query":1}""",
            """{"query":null}""",
            """{"folderFilter":1}""",
            """{"folderFilter":[]}""",
            """{"folderFilter":{}}""",
            """{"searchGeneration":"1"}""",
            """{"searchGeneration":-1}""",
            """{"searchGeneration":1.5}""",
            """{"searchGeneration":null}""",
            """{"groupModeId":1}""",
            """{"groupModeId":null}""",
            """{"groupModeId":[]}""",
            """{"groupModeId":{}}""",
            """{"sortModeId":1}""",
            """{"sortModeId":null}""",
            """{"sortModeId":false}""",
            """{"sortModeId":[]}""",
            """{"collapsedGroupKeys":null}""",
            """{"collapsedGroupKeys":"FOLDER:f1"}""",
            """{"collapsedGroupKeys":1}""",
            """{"collapsedGroupKeys":{}}""",
            """{"collapsedGroupKeys":[1]}""",
            """{"collapsedGroupKeys":["ok",null]}""",
            """{"collapsedGroupKeys":[["nested"]]}""",
            """{"collapsedGroupKeys":[{}]}""",
        )) {
            // The former restore returned Err and the bridge started from
            // defaults; the pure restore folds that recovery into one call.
            assertEquals("expected restore to reject $bad", FavoritesUiStateDto(), FavoritesUiMachine.restore(bad))
        }
    }

    @Test
    fun restore_treats_blank_strings_as_default() {
        assertEquals(FavoritesUiStateDto(), state(""))
        assertEquals(FavoritesUiStateDto(), state("   "))
        assertEquals(FavoritesUiStateDto(), state("\n\t "))
    }

    @Test
    fun restore_repairs_blank_filters_and_takes_defaults_for_missing_fields() {
        // Unknown fields are ignored, missing fields take their defaults.
        val partial = state("""{"query":"needle","futureField":{"nested":true}}""")
        assertEquals(FavoritesUiStateDto(query = "needle"), partial)

        // Empty and whitespace-only folder filters normalize to None but keep
        // the query and generation.
        for (blank in listOf("", "   ", "\\t")) {
            val repaired = state(
                """{"query":"needle","folderFilter":"$blank","searchGeneration":9,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            )
            assertNull("blank filter ${blank.length} chars", repaired.folderFilter)
            assertEquals("needle", repaired.query)
            assertEquals(9L, repaired.searchGeneration)
            assertTrue(FavoritesUiMachine.invariantsHold(repaired))
        }

        // A raw blank query is preserved as typed; generation is kept.
        val blankQuery = state(
            """{"query":"   ","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
        )
        assertEquals("   ", blankQuery.query)
        assertEquals(2L, blankQuery.searchGeneration)

        // A non-blank filter is kept verbatim (not trimmed) and survives.
        val padded = state(
            """{"folderFilter":" f1 ","searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
        )
        assertEquals(" f1 ", padded.folderFilter)
        assertEquals("", padded.query)
        assertEquals(4L, padded.searchGeneration)
        assertTrue(FavoritesUiMachine.invariantsHold(padded))

        // A fully consistent snapshot survives untouched.
        val active = state(
            """{"query":"needle","folderFilter":"f1","searchGeneration":12,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
        )
        assertEquals("needle", active.query)
        assertEquals("f1", active.folderFilter)
        assertEquals(12L, active.searchGeneration)
        assertTrue(FavoritesUiMachine.invariantsHold(active))
    }

    @Test
    fun restore_normalizes_preferences_and_fills_defaults_for_legacy_snapshots() {
        // A snapshot saved before groupModeId/sortModeId existed restores with
        // the default preferences and keeps query/filter/generation.
        val legacy = state("""{"query":"needle","folderFilter":"f1","searchGeneration":7}""")
        assertEquals(
            FavoritesUiStateDto(
                query = "needle",
                folderFilter = "f1",
                searchGeneration = 7,
            ),
            legacy,
        )
        assertEquals("CONVERSATION", legacy.groupModeId)
        assertEquals("NEWEST", legacy.sortModeId)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(legacy),
        )
        assertEquals(legacy, state(json(legacy)))

        // Valid ids survive restore verbatim and round-trip.
        val stored = state(
            """{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
        )
        assertEquals("FOLDER", stored.groupModeId)
        assertEquals("MESSAGE_OLDEST", stored.sortModeId)
        assertEquals("needle", stored.query)
        assertEquals("f1", stored.folderFilter)
        assertEquals(7L, stored.searchGeneration)
        assertEquals(stored, state(json(stored)))

        // Junk/blank/wrong-case ids are repaired per field to the defaults,
        // not rejected and not coerced to another valid value.
        for ((raw, expectGroup, expectSort) in listOf(
            Triple("""{"groupModeId":"bogus","sortModeId":"OLDEST"}""", "CONVERSATION", "OLDEST"),
            Triple("""{"groupModeId":"FOLDER","sortModeId":"bogus"}""", "FOLDER", "NEWEST"),
            Triple("""{"groupModeId":"","sortModeId":""}""", "CONVERSATION", "NEWEST"),
            Triple("""{"groupModeId":"   ","sortModeId":"   "}""", "CONVERSATION", "NEWEST"),
            Triple("""{"groupModeId":"folder","sortModeId":"newest"}""", "CONVERSATION", "NEWEST"),
            Triple(
                """{"groupModeId":" FOLDER","sortModeId":"MESSAGE_NEWEST "}""",
                "CONVERSATION",
                "NEWEST",
            ),
            Triple(
                """{"groupModeId":"CONVERSATION","sortModeId":"MESSAGE_NEWEST"}""",
                "CONVERSATION",
                "MESSAGE_NEWEST",
            ),
        )) {
            val repaired = state(raw)
            assertEquals("group id for $raw", expectGroup, repaired.groupModeId)
            assertEquals("sort id for $raw", expectSort, repaired.sortModeId)
            assertTrue("invariants for $raw", FavoritesUiMachine.invariantsHold(repaired))
            assertEquals(repaired, state(json(repaired)))
        }

        // A restored snapshot is still live: preference events keep working and
        // a search event still bumps the generation without touching prefs.
        var live = stored
        live = apply(live, setGroup("CONVERSATION"))
        assertEquals("CONVERSATION", live.groupModeId)
        assertEquals("MESSAGE_OLDEST", live.sortModeId)
        assertEquals(7L, live.searchGeneration)
        live = apply(live, refresh())
        assertEquals(8L, live.searchGeneration)
        assertEquals("CONVERSATION", live.groupModeId)
        assertEquals("MESSAGE_OLDEST", live.sortModeId)
    }

    @Test
    fun restore_deduplicates_collapsed_keys_and_drops_blank_ones() {
        // Duplicates keep their first occurrence; blank entries are dropped;
        // order is the first-collapse order of the surviving keys.
        val restored = state(
            """{"query":"needle","folderFilter":"f1","searchGeneration":6,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1","FOLDER:f1","","   ","FOLDER:__unfiled__","CONVERSATION:c1","\t"]}""",
        )
        assertEquals(
            listOf("FOLDER:f1", "CONVERSATION:c1", "FOLDER:__unfiled__"),
            restored.collapsedGroupKeys,
        )
        assertTrue(FavoritesUiMachine.invariantsHold(restored))
        assertEquals("needle", restored.query)
        assertEquals("f1", restored.folderFilter)
        assertEquals(6L, restored.searchGeneration)
        assertEquals("FOLDER", restored.groupModeId)
        assertEquals("MESSAGE_OLDEST", restored.sortModeId)
        // The canonical JSON is deduped and round-trips unchanged.
        val encoded = json(restored)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":6,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1","FOLDER:__unfiled__"]}""",
            encoded,
        )
        assertEquals(restored, state(encoded))

        // Non-blank keys are kept verbatim (not trimmed), so a padded key is a
        // different collapsed group and survives as-is.
        val padded = state("""{"collapsedGroupKeys":[" FOLDER:f1 ","FOLDER:f1"," FOLDER:f1 "]}""")
        assertEquals(
            listOf(" FOLDER:f1 ", "FOLDER:f1"),
            padded.collapsedGroupKeys,
        )

        // All-blank lists normalize to the empty default.
        for (raw in listOf(
            """{"collapsedGroupKeys":[]}""",
            """{"collapsedGroupKeys":["","   ","\t"]}""",
        )) {
            val cleaned = state(raw)
            assertTrue("for $raw", cleaned.collapsedGroupKeys.isEmpty())
            assertEquals("for $raw", FavoritesUiStateDto(), cleaned)
        }

        // A restored snapshot is live: toggling works from the deduped order.
        var live = restored
        live = apply(live, toggleGroup("CONVERSATION:c1"))
        assertEquals(
            listOf("FOLDER:f1", "FOLDER:__unfiled__"),
            live.collapsedGroupKeys,
        )
        live = apply(live, toggleGroup("CONVERSATION:c1"))
        assertEquals(
            listOf("FOLDER:f1", "FOLDER:__unfiled__", "CONVERSATION:c1"),
            live.collapsedGroupKeys,
        )
    }

    @Test
    fun restore_fills_default_collapsed_keys_for_legacy_snapshots() {
        // Snapshot saved before collapsedGroupKeys existed (with preferences):
        // every group is expanded and nothing else changes.
        val legacyWithPrefs = state(
            """{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST"}""",
        )
        assertTrue(legacyWithPrefs.collapsedGroupKeys.isEmpty())
        assertEquals("needle", legacyWithPrefs.query)
        assertEquals("f1", legacyWithPrefs.folderFilter)
        assertEquals(7L, legacyWithPrefs.searchGeneration)
        assertEquals("FOLDER", legacyWithPrefs.groupModeId)
        assertEquals("MESSAGE_OLDEST", legacyWithPrefs.sortModeId)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
            json(legacyWithPrefs),
        )
        assertEquals(legacyWithPrefs, state(json(legacyWithPrefs)))

        // Even older snapshot without the preference fields as well.
        val oldest = state("""{"query":"needle","folderFilter":"f1","searchGeneration":7}""")
        assertTrue(oldest.collapsedGroupKeys.isEmpty())
        assertEquals("CONVERSATION", oldest.groupModeId)
        assertEquals("NEWEST", oldest.sortModeId)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(oldest),
        )
        assertEquals(oldest, state(json(oldest)))
    }

    // ── JSON events ──────────────────────────────────────────────────────────

    @Test
    fun apply_json_accepts_the_documented_wire_events() {
        var current = FavoritesUiStateDto()
        current = on(current, """{"type":"updateQuery","value":"needle"}""")
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(current),
        )

        current = on(current, """{"type":"selectFolder","id":"f1"}""")
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(current),
        )

        current = on(current, """{"type":"refreshSearch"}""")
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(current),
        )

        current = on(current, """{"type":"folderDeleted","id":"f1"}""")
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(current),
        )

        current = on(current, """{"type":"selectFolder","id":"f2"}""")
        current = on(current, """{"type":"selectFolder"}""")
        assertNull(current.folderFilter)
        assertEquals(3L, current.searchGeneration)

        current = on(current, """{"type":"setGroupMode","id":"FOLDER"}""")
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"FOLDER","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            json(current),
        )
        current = on(current, """{"type":"setSortMode","id":"MESSAGE_OLDEST"}""")
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
            json(current),
        )
        current = on(
            current,
            """{"type":"hydratePreferences","groupModeId":"CONVERSATION","sortModeId":"OLDEST"}""",
        )
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"OLDEST","collapsedGroupKeys":[]}""",
            json(current),
        )
        // An ignored invalid set and an invalid hydrate fallback still go
        // through the parser successfully (they are valid events).
        current = on(current, """{"type":"setGroupMode","id":"UNKNOWN"}""")
        assertEquals("CONVERSATION", current.groupModeId)
        current = on(
            current,
            """{"type":"hydratePreferences","groupModeId":"UNKNOWN","sortModeId":"UNKNOWN"}""",
        )
        assertEquals("CONVERSATION", current.groupModeId)
        assertEquals("NEWEST", current.sortModeId)
        assertEquals(3L, current.searchGeneration)

        // Collapse events go through the parser with the same semantics as
        // typed apply: toggle adds/removes one exact key, clear empties the
        // list, and neither bumps the search generation.
        current = on(current, """{"type":"toggleGroupCollapsed","key":"FOLDER:f1"}""")
        assertEquals(listOf("FOLDER:f1"), current.collapsedGroupKeys)
        assertEquals(3L, current.searchGeneration)
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["FOLDER:f1"]}""",
            json(current),
        )
        current = on(current, """{"type":"toggleGroupCollapsed","key":"   "}""")
        assertEquals(listOf("FOLDER:f1"), current.collapsedGroupKeys)
        current = on(current, """{"type":"toggleGroupCollapsed","key":"FOLDER:f1"}""")
        assertTrue(current.collapsedGroupKeys.isEmpty())
        current = on(current, """{"type":"toggleGroupCollapsed","key":"FOLDER:f2"}""")
        current = on(current, """{"type":"clearCollapsedGroups"}""")
        assertTrue(current.collapsedGroupKeys.isEmpty())
        assertEquals(3L, current.searchGeneration)
        assertEquals("needle", current.query)
        assertEquals("CONVERSATION", current.groupModeId)
        assertEquals("NEWEST", current.sortModeId)
    }

    @Test
    fun apply_json_rejects_malformed_events() {
        val current = apply(
            apply(FavoritesUiStateDto(), query("needle")),
            folder("f1"),
        )
        val snapshot = current
        for (bad in listOf(
            "",
            "not json",
            "{}",
            "[]",
            "null",
            """{"type":"explode"}""",
            """{"type":"update_query","value":"x"}""",
            """{"type":"updateQuery"}""",
            """{"type":"updateQuery","value":1}""",
            """{"type":"updateQuery","value":null}""",
            """{"type":"updateQuery","value":["x"]}""",
            """{"type":"selectFolder","id":1}""",
            """{"type":"selectFolder","id":[]}""",
            """{"type":"folderDeleted"}""",
            """{"type":"folderDeleted","id":1}""",
            """{"type":"folderDeleted","id":null}""",
            """{"type":"refresh_search"}""",
            """{"type":"hydrate_preferences","groupModeId":"FOLDER","sortModeId":"NEWEST"}""",
            """{"type":"hydratePreferences","groupModeId":1,"sortModeId":"NEWEST"}""",
            """{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":null}""",
            """{"type":"hydratePreferences","groupModeId":[],"sortModeId":"NEWEST"}""",
            """{"type":"setGroupMode"}""",
            """{"type":"setGroupMode","id":1}""",
            """{"type":"setGroupMode","id":null}""",
            """{"type":"setGroupMode","id":[]}""",
            """{"type":"setSortMode"}""",
            """{"type":"setSortMode","id":null}""",
            """{"type":"setSortMode","id":[]}""",
            """{"type":"set_sort_mode","id":"OLDEST"}""",
            """{"type":"toggle_group_collapsed","key":"FOLDER:f1"}""",
            """{"type":"toggleGroupCollapsed"}""",
            """{"type":"toggleGroupCollapsed","key":1}""",
            """{"type":"toggleGroupCollapsed","key":null}""",
            """{"type":"toggleGroupCollapsed","key":["FOLDER:f1"]}""",
            """{"type":"toggleGroupCollapsed","key":{}}""",
            """{"type":"clear_collapsed_groups"}""",
        )) {
            assertNull("bad event: $bad", FavoritesUiMachine.parseEvent(bad))
            // Parsing fails before any transition, so the state is untouched.
            assertEquals(current, snapshot)
        }
    }

    @Test
    fun wire_events_ignore_unknown_fields_and_accept_omitted_optional_fields() {
        val filtered = apply(FavoritesUiStateDto(), folder("f1"))
        assertNotNull(FavoritesUiMachine.parseEvent("""{"type":"refreshSearch","future":1}"""))
        assertNotNull(
            FavoritesUiMachine.parseEvent("""{"type":"selectFolder","id":"f1","future":1}"""),
        )
        assertEquals(
            filtered,
            on(filtered, """{"type":"selectFolder","id":"f1","future":1}"""),
        )
        val groupFoldered = on(filtered, """{"type":"setGroupMode","id":"FOLDER","future":1}""")
        assertEquals("FOLDER", groupFoldered.groupModeId)
        assertEquals("f1", groupFoldered.folderFilter)
        assertEquals(
            filtered,
            on(groupFoldered, """{"type":"setGroupMode","id":"CONVERSATION","future":1}"""),
        )
    }
}
