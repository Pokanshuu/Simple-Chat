package com.simplechat.app.ui.favorites

import androidx.compose.runtime.mutableStateOf
import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import com.simplechat.app.data.NativeCore
import com.simplechat.app.db.FavoriteEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust favorites-page
 * UI state (`chat_ui::favorites_ui::FavoritesUiState`: search/filter/generation,
 * the grouping and sorting preference ids, and the collapsed group keys), and
 * the compatibility commit protocol the `FavoritesViewModel` uses to keep its
 * Kotlin `results` payload.
 *
 * The DTO/wire tests run everywhere. The controller and commit-protocol tests
 * exercise the real `android-bridge` JNI library and therefore only run where
 * NativeCore is enabled (the `:android-app` module); a module with
 * `RUST_ENABLED=false` skips them via JUnit assumptions.
 *
 * `FavoritesViewModel` itself needs Android's `Main` dispatcher and a
 * Room-backed `ChatRepository`, neither of which is available in this plain
 * JUnit setup. Its production helpers shared with the view model are still
 * covered directly:
 * - `beginFavoritesSearch` / `commitFavoritesResults` are driven through the
 *   same sequences the page uses: new query, same-value retry, blank query,
 *   refresh, folder deletion and select-folder;
 * - `favoritesPreferencesToHydrate` (settings-flow echo merge) is a pure
 *   function and is locked without Android, including the pending-write guard
 *   that keeps a stale echo from flashing the optimistic grouping/sort back.
 */
class FavoritesUiControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in `crates/chat-ui/src/favorites_ui.rs`
        // (`default_state_json_is_locked` / `state_json_is_locked_and_camel_case`).
        const val DEFAULT_JSON =
            """{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"""
        const val SEARCHING_JSON =
            """{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"""
        const val FILTERED_JSON =
            """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"""
        const val REFRESHED_JSON =
            """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native favorites-UI tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun favorite(id: String): FavoriteEntity = FavoriteEntity(
        id = id,
        messageId = "msg-$id",
        conversationId = "conv-$id",
        conversationTitle = "Title $id",
        role = "user",
        content = "content $id",
        preview = "preview $id",
        messageCreatedAt = 1_000L,
        createdAt = 2_000L,
    )

    // ── DTO ↔ Rust wire contract (pure Kotlin, no native library) ────────────

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
        val dto = FavoritesUiStateDto()
        assertEquals("", dto.query)
        assertNull(dto.folderFilter)
        assertEquals(0L, dto.searchGeneration)
        assertEquals(FavoriteGroupMode.CONVERSATION.id, dto.groupModeId)
        assertEquals(FavoriteSort.NEWEST.id, dto.sortModeId)
        assertEquals("CONVERSATION", dto.groupModeId)
        assertEquals("NEWEST", dto.sortModeId)
        assertEquals(emptyList<String>(), dto.collapsedGroupKeys)

        assertEquals(DEFAULT_JSON, FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), dto))
        assertEquals(dto, FavoritesUiJson.decodeFromString(FavoritesUiStateDto.serializer(), DEFAULT_JSON))
    }

    @Test
    fun dtoDecodesAFilteredSnapshotUnknownFutureFieldsAndNullFilter() {
        val filtered = FavoritesUiJson.decodeFromString(
            FavoritesUiStateDto.serializer(),
            """{"futureField":{"nested":true},"query":"needle","folderFilter":"f1","searchGeneration":4,"later":[1,2]}""",
        )
        assertEquals("needle", filtered.query)
        assertEquals("f1", filtered.folderFilter)
        assertEquals(4L, filtered.searchGeneration)
        assertEquals("CONVERSATION", filtered.groupModeId)
        assertEquals("NEWEST", filtered.sortModeId)
        assertEquals(emptyList<String>(), filtered.collapsedGroupKeys)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), filtered),
        )

        // A null filter is a real value and must stay on the wire even beside
        // non-default fields; the default DTO encodes it too.
        val unfiltered = FavoritesUiStateDto(query = "needle", folderFilter = null, searchGeneration = 4)
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), unfiltered),
        )
        assertEquals(
            unfiltered,
            FavoritesUiJson.decodeFromString(
                FavoritesUiStateDto.serializer(),
                """{"query":"needle","folderFilter":null,"searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            ),
        )
    }

    @Test
    fun dtoReadsLegacySnapshotsWithDefaultsAndStaysWireFaithfulForUnknownIds() {
        // A snapshot saved before groupModeId/sortModeId existed decodes with
        // the DTO defaults (the enum defaults) and re-encodes with both fields.
        val legacy = FavoritesUiJson.decodeFromString(
            FavoritesUiStateDto.serializer(),
            """{"query":"needle","folderFilter":"f1","searchGeneration":5}""",
        )
        assertEquals("CONVERSATION", legacy.groupModeId)
        assertEquals("NEWEST", legacy.sortModeId)
        assertEquals(emptyList<String>(), legacy.collapsedGroupKeys)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":5,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
            FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), legacy),
        )

        // The DTO is wire-faithful: it does not coerce ids while decoding
        // (Rust normalizes on restore/dispatch). The tolerant enum readers are
        // `FavoriteGroupMode.fromId` / `FavoriteSort.fromId`, which fall back to
        // the enum defaults for anything that is not an exact valid id.
        val foreign = FavoritesUiJson.decodeFromString(
            FavoritesUiStateDto.serializer(),
            """{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"future","sortModeId":"future","collapsedGroupKeys":[]}""",
        )
        assertEquals("future", foreign.groupModeId)
        assertEquals("future", foreign.sortModeId)
        assertEquals(FavoriteGroupMode.CONVERSATION, FavoriteGroupMode.fromId(foreign.groupModeId))
        assertEquals(FavoriteSort.NEWEST, FavoriteSort.fromId(foreign.sortModeId))

        // A newer snapshot with preferences but without collapsedGroupKeys
        // (saved before collapse state moved to Rust) keeps its preferences and
        // starts with every group expanded.
        val beforeCollapse = FavoritesUiJson.decodeFromString(
            FavoritesUiStateDto.serializer(),
            """{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST"}""",
        )
        assertEquals("FOLDER", beforeCollapse.groupModeId)
        assertEquals("MESSAGE_OLDEST", beforeCollapse.sortModeId)
        assertEquals(emptyList<String>(), beforeCollapse.collapsedGroupKeys)
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
            FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), beforeCollapse),
        )
    }

    @Test
    fun dtoRoundTripsCollapsedGroupKeysInOrder() {
        val collapsed = FavoritesUiStateDto(
            query = "needle",
            collapsedGroupKeys = listOf("CONVERSATION:c1", "FOLDER:f1", "FOLDER:__unfiled__"),
        )
        val encoded = FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), collapsed)
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["CONVERSATION:c1","FOLDER:f1","FOLDER:__unfiled__"]}""",
            encoded,
        )
        assertEquals(
            collapsed,
            FavoritesUiJson.decodeFromString(FavoritesUiStateDto.serializer(), encoded),
        )
        // A collapsed list that arrives beside unknown future fields still
        // decodes, and missing preference fields keep their enum defaults.
        val legacy = FavoritesUiJson.decodeFromString(
            FavoritesUiStateDto.serializer(),
            """{"query":"needle","collapsedGroupKeys":["FOLDER:f1"],"futureField":[1,2]}""",
        )
        assertEquals(listOf("FOLDER:f1"), legacy.collapsedGroupKeys)
        assertEquals("CONVERSATION", legacy.groupModeId)
        assertEquals("NEWEST", legacy.sortModeId)
    }

    @Test
    fun favoriteEnumsExposeTheIdsLockedByTheRustStateMachine() {
        // Locked against `GROUP_MODE_IDS` / `SORT_MODE_IDS` and the defaults in
        // `crates/chat-ui/src/favorites_ui.rs`. Adding an enum entry without the
        // Rust list makes the native cross-check test fail.
        assertEquals(listOf("CONVERSATION", "FOLDER"), FavoriteGroupMode.entries.map { it.id })
        assertEquals(
            listOf("NEWEST", "OLDEST", "MESSAGE_NEWEST", "MESSAGE_OLDEST"),
            FavoriteSort.entries.map { it.id },
        )
        assertEquals(FavoriteGroupMode.entries.size, FavoriteGroupMode.entries.map { it.id }.toSet().size)
        assertEquals(FavoriteSort.entries.size, FavoriteSort.entries.map { it.id }.toSet().size)

        // fromId accepts only exact ids; blank, padded, wrong-case and unknown
        // values fall back to that enum's default.
        for (raw in listOf(null, "", " ", "conversation", " conversation", "CONVERSATION ", "future")) {
            assertEquals(FavoriteGroupMode.CONVERSATION, FavoriteGroupMode.fromId(raw))
        }
        for (raw in listOf(null, "", " ", "newest", " NEWEST", "NEWEST ", "MESSAGE_NEW", "future")) {
            assertEquals(FavoriteSort.NEWEST, FavoriteSort.fromId(raw))
        }
        for (mode in FavoriteGroupMode.entries) {
            assertEquals(mode, FavoriteGroupMode.fromId(mode.id))
        }
        for (sort in FavoriteSort.entries) {
            assertEquals(sort, FavoriteSort.fromId(sort.id))
        }
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun freshControllerStartsFromRustDefaultAndNativeSnapshotMatchesDto() {
        requireNative()
        FavoritesUiController().use { ui ->
            assertEquals(FavoritesUiStateDto(), ui.state)
            assertEquals(FavoritesUiStateDto(), ui.stateFlow.value)
            assertEquals("", ui.query)
            assertNull(ui.folderFilter)
            assertEquals(0L, ui.searchGeneration)
            assertEquals(FavoriteGroupMode.CONVERSATION, ui.groupMode)
            assertEquals(FavoriteSort.NEWEST, ui.sortMode)
            assertEquals("CONVERSATION", ui.groupModeId)
            assertEquals("NEWEST", ui.sortModeId)
            assertEquals(emptyList<String>(), ui.collapsedGroupKeys)
            assertFalse(ui.isGroupCollapsed("CONVERSATION:c1"))
            assertFalse(ui.isGroupCollapsed(""))
            assertEquals(DEFAULT_JSON, ui.saveJson())
            assertFalse(ui.closed)
        }
    }

    @Test
    fun updateQueryStoresRawValueAndBumpsGenerationEveryTime() {
        requireNative()
        FavoritesUiController().use { ui ->
            val first = ui.updateQuery("needle")
            assertNotNull(first)
            assertEquals(SEARCHING_JSON, ui.saveJson())
            assertEquals("needle", first?.query)
            assertNull(first?.folderFilter)
            assertEquals(1L, first?.searchGeneration)
            assertEquals(first, ui.state)
            assertEquals(first, ui.stateFlow.value)

            // Unlike history search, the same raw value is a real refresh: the
            // old updateQuery always ran refreshSearch(), so the generation
            // advances (and the ViewModel would run the query again).
            val same = ui.updateQuery("needle")
            assertEquals("needle", same?.query)
            assertEquals(2L, same?.searchGeneration)
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // The raw value is preserved verbatim: padding is a distinct query.
            val spaced = ui.updateQuery("  needle  ")
            assertEquals("  needle  ", spaced?.query)
            assertEquals(3L, spaced?.searchGeneration)
            assertEquals(
                """{"query":"  needle  ","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertEquals(spaced, ui.stateFlow.value)

            // Whitespace-only is stored raw (Kotlin decides blankness).
            val spaces = ui.updateQuery("   ")
            assertEquals("   ", spaces?.query)
            assertEquals(4L, spaces?.searchGeneration)
            assertEquals(
                """{"query":"   ","folderFilter":null,"searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // Clearing the box is another updateQuery, not a close.
            val cleared = ui.updateQuery("")
            assertEquals("", cleared?.query)
            assertEquals(5L, cleared?.searchGeneration)
            assertEquals(
                """{"query":"","folderFilter":null,"searchGeneration":5,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertFalse(ui.closed)
        }
    }

    @Test
    fun updateQueryPreservesFolderFilterAndSelectFolderPreservesGeneration() {
        requireNative()
        FavoritesUiController().use { ui ->
            assertEquals(0L, ui.searchGeneration)

            val filteredFirst = ui.selectFolder("f1")
            assertEquals("f1", filteredFirst?.folderFilter)
            assertEquals("", filteredFirst?.query)
            assertEquals(
                "selectFolder must not bump the generation",
                0L,
                filteredFirst!!.searchGeneration,
            )

            val searching = ui.updateQuery("needle")
            assertEquals("f1", searching?.folderFilter)
            assertEquals("needle", searching?.query)
            assertEquals(1L, searching?.searchGeneration)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            val refreshed = ui.refresh()
            assertEquals("needle", refreshed?.query)
            assertEquals("f1", refreshed?.folderFilter)
            assertEquals(2L, refreshed?.searchGeneration)

            val other = ui.updateQuery("other")
            assertEquals("other", other?.query)
            assertEquals("f1", other?.folderFilter)
            assertEquals(3L, other?.searchGeneration)

            // Selecting the already-active folder is a true no-op.
            val same = ui.selectFolder("f1")
            assertEquals(other, same)
            assertEquals(3L, ui.searchGeneration)

            val f2 = ui.selectFolder("f2")
            assertEquals("f2", f2?.folderFilter)
            assertEquals("other", f2?.query)
            assertEquals(3L, f2?.searchGeneration)

            val all = ui.selectFolder(null)
            assertNull(all?.folderFilter)
            assertEquals("other", all?.query)
            assertEquals(3L, all?.searchGeneration)
            assertEquals(
                """{"query":"other","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
        }
    }

    @Test
    fun selectFolderNormalizesBlankIdsAndKeepsNonBlankIdsVerbatim() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")

            // A non-blank id is kept verbatim (not trimmed), so it still
            // compares equal to the stored folder id exactly.
            val padded = ui.selectFolder(" f1 ")
            assertEquals(" f1 ", padded?.folderFilter)
            assertEquals(1L, padded?.searchGeneration)
            assertEquals(
                """{"query":"needle","folderFilter":" f1 ","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // Empty and whitespace-only ids normalize to "all favorites".
            for (blank in listOf("", "   ", "\t\n")) {
                ui.selectFolder("f1")
                assertEquals("f1", ui.folderFilter)
                val cleared = ui.selectFolder(blank)
                assertNull("blank filter ${blank.length} chars", cleared?.folderFilter)
                assertEquals("needle", cleared?.query)
                assertEquals(1L, cleared?.searchGeneration)
                assertNull(ui.folderFilter)
                assertEquals(1L, ui.searchGeneration)
            }

            // The raw wire event applies the same normalization.
            ui.selectFolder("f9")
            assertNull(ui.dispatch("""{"type":"selectFolder","id":"   "}""")?.folderFilter)
            assertEquals(1L, ui.searchGeneration)

            // Explicit null and an omitted id both mean "all favorites".
            ui.selectFolder("f9")
            assertNull(ui.dispatch("""{"type":"selectFolder","id":null}""")?.folderFilter)
            ui.selectFolder("f9")
            assertNull(ui.dispatch("""{"type":"selectFolder"}""")?.folderFilter)
            assertEquals(1L, ui.searchGeneration)
            assertEquals(SEARCHING_JSON, ui.saveJson())
        }
    }

    @Test
    fun folderDeletedClearsMatchingFilterAndBumpsGeneration() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f1")
            assertEquals(FILTERED_JSON, ui.saveJson())

            val deleted = ui.folderDeleted("f1")
            assertNull(deleted?.folderFilter)
            assertEquals("needle", deleted?.query)
            assertEquals(2L, deleted?.searchGeneration)
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertEquals(deleted, ui.stateFlow.value)

            // The ViewModel follows with refreshSearch: one more generation,
            // query/filter kept, and this is the request that may commit.
            val refreshed = ui.refresh()
            assertNull(refreshed?.folderFilter)
            assertEquals("needle", refreshed?.query)
            assertEquals(3L, refreshed?.searchGeneration)
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
        }
    }

    @Test
    fun folderDeletedKeepsOtherFilterAndStillBumpsGeneration() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f2")

            // Deleting an unrelated folder keeps the active filter but still
            // invalidates in-flight searches.
            val other = ui.folderDeleted("f1")
            assertEquals("f2", other?.folderFilter)
            assertEquals("needle", other?.query)
            assertEquals(2L, other?.searchGeneration)

            val matching = ui.folderDeleted("f2")
            assertNull(matching?.folderFilter)
            assertEquals(3L, matching?.searchGeneration)

            // No filter at all: the generation still advances (the old code
            // called refreshSearch after every folder deletion).
            val none = ui.folderDeleted("f1")
            assertNull(none?.folderFilter)
            assertEquals(4L, none?.searchGeneration)

            // Works for a blank query too.
            ui.updateQuery("")
            ui.selectFolder("f3")
            val cleared = ui.folderDeleted("f3")
            assertNull(cleared?.folderFilter)
            assertEquals("", cleared?.query)
            assertEquals(6L, cleared?.searchGeneration)
        }
    }

    @Test
    fun folderDeletedMatchesIdsVerbatimAndPreservesRawQuery() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("  needle  ")
            ui.selectFolder("F1")

            // Exact, case-sensitive comparison: "f1" and " F1 " do not clear "F1".
            val lower = ui.folderDeleted("f1")
            assertEquals("F1", lower?.folderFilter)
            assertEquals("  needle  ", lower?.query)
            assertEquals(2L, lower?.searchGeneration)

            val padded = ui.folderDeleted(" F1 ")
            assertEquals("F1", padded?.folderFilter)
            assertEquals(3L, padded?.searchGeneration)

            val matching = ui.folderDeleted("F1")
            assertNull(matching?.folderFilter)
            assertEquals("  needle  ", matching?.query)
            assertEquals(4L, matching?.searchGeneration)

            // A non-blank filter with padding is kept verbatim, so only the
            // exact same text clears it.
            ui.selectFolder(" f1 ")
            val notTrimmed = ui.folderDeleted("f1")
            assertEquals(" f1 ", notTrimmed?.folderFilter)
            assertEquals(5L, notTrimmed?.searchGeneration)
            val exact = ui.folderDeleted(" f1 ")
            assertNull(exact?.folderFilter)
            assertEquals(6L, exact?.searchGeneration)
        }
    }

    @Test
    fun refreshBumpsGenerationAndKeepsQueryAndFilter() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f1")

            val first = ui.refresh()
            assertEquals("needle", first?.query)
            assertEquals("f1", first?.folderFilter)
            assertEquals(2L, first?.searchGeneration)
            assertEquals(REFRESHED_JSON, ui.saveJson())

            val second = ui.refresh()
            assertEquals("needle", second?.query)
            assertEquals("f1", second?.folderFilter)
            assertEquals(3L, second?.searchGeneration)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertEquals(second, ui.state)
            assertEquals(second, ui.stateFlow.value)
        }
    }

    @Test
    fun refreshOnBlankQueryStillBumpsGeneration() {
        requireNative()
        FavoritesUiController().use { ui ->
            val first = ui.refresh()
            assertEquals("", first?.query)
            assertNull(first?.folderFilter)
            assertEquals(1L, first?.searchGeneration)
            assertEquals(
                """{"query":"","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            val second = ui.refresh()
            assertEquals("", second?.query)
            assertEquals(2L, second?.searchGeneration)

            // Whitespace-only is blank for the ViewModel, raw for Rust, and the
            // filter is preserved by a refresh.
            ui.updateQuery("   ")
            ui.selectFolder("f1")
            val refreshed = ui.refresh()
            assertEquals("   ", refreshed?.query)
            assertEquals("f1", refreshed?.folderFilter)
            assertEquals(4L, refreshed?.searchGeneration)
            assertEquals(
                """{"query":"   ","folderFilter":"f1","searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
        }
    }

    @Test
    fun generationIsMonotonicAcrossUpdateSelectDeleteAndRefresh() {
        requireNative()
        FavoritesUiController().use { ui ->
            assertEquals(0L, ui.searchGeneration)
            ui.selectFolder("f1")
            assertEquals(0L, ui.searchGeneration)
            ui.selectFolder("f1")
            assertEquals(0L, ui.searchGeneration)

            ui.updateQuery("a")
            assertEquals(1L, ui.searchGeneration)
            ui.selectFolder("f2")
            assertEquals(1L, ui.searchGeneration)
            ui.updateQuery("a") // same value still bumps
            assertEquals(2L, ui.searchGeneration)
            ui.refresh()
            assertEquals(3L, ui.searchGeneration)
            ui.folderDeleted("f2") // also clears the filter
            assertEquals(4L, ui.searchGeneration)
            assertNull(ui.folderFilter)
            ui.updateQuery("")
            assertEquals(5L, ui.searchGeneration)
            ui.refresh() // blank refresh still bumps
            assertEquals(6L, ui.searchGeneration)
            ui.folderDeleted("missing")
            assertEquals(7L, ui.searchGeneration)
            ui.selectFolder(null)
            assertEquals(7L, ui.searchGeneration)
            ui.updateQuery("b")
            assertEquals(8L, ui.searchGeneration)

            assertEquals(
                """{"query":"b","folderFilter":null,"searchGeneration":8,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
        }
    }

    @Test
    fun rawDispatchAcceptsRustWireEventsAndRejectsInvalidOnes() {
        requireNative()
        FavoritesUiController().use { ui ->
            // The exact event shapes locked in `favorites_ui.rs`.
            assertNotNull(ui.dispatch("""{"type":"updateQuery","value":"needle"}"""))
            assertEquals(SEARCHING_JSON, ui.saveJson())
            assertNotNull(ui.dispatch("""{"type":"selectFolder","id":"f1"}"""))
            assertEquals(FILTERED_JSON, ui.saveJson())
            assertNotNull(ui.dispatch("""{"type":"refreshSearch"}"""))
            assertEquals(REFRESHED_JSON, ui.saveJson())
            assertNotNull(ui.dispatch("""{"type":"folderDeleted","id":"f1"}"""))
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertNotNull(ui.dispatch("""{"type":"selectFolder","id":"f2"}"""))
            val before = ui.state
            val beforeJson = ui.saveJson()
            assertEquals(
                """{"query":"needle","folderFilter":"f2","searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                beforeJson,
            )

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
                """{"type":"toggleGroupCollapsed","key":[]}""",
                """{"type":"toggleGroupCollapsed","key":{}}""",
                """{"type":"clear_collapsed_groups"}""",
            )) {
                assertNull("event must be rejected: $bad", ui.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, ui.state)
                assertEquals("rejected event must not change native state: $bad", beforeJson, ui.saveJson())
                assertEquals("rejected event must not change stateFlow: $bad", before, ui.stateFlow.value)
            }
        }
    }

    @Test
    fun restoreRoundTripsThroughSaveJsonAndConstructor() {
        requireNative()
        val saved = FavoritesUiController().use { original ->
            original.updateQuery("needle") // 1
            original.selectFolder("f1")
            original.refresh() // 2
            original.updateQuery("needle") // 3 (same value still bumps)
            val json = original.saveJson()
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                json,
            )
            json
        }

        // Companion factory: a restored controller is a live state machine.
        FavoritesUiController.restore(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
            assertEquals("needle", restored.query)
            assertEquals("f1", restored.folderFilter)
            assertEquals(3L, restored.searchGeneration)
            assertEquals(restored.state, restored.stateFlow.value)

            val refreshed = restored.refresh()
            assertEquals(4L, refreshed?.searchGeneration)
            assertEquals("f1", refreshed?.folderFilter)
            val deleted = restored.folderDeleted("f1")
            assertNull(deleted?.folderFilter)
            assertEquals("needle", deleted?.query)
            assertEquals(5L, deleted?.searchGeneration)
        }

        // Primary constructor.
        FavoritesUiController(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
            assertEquals("f1", restored.folderFilter)
        }

        // Restoring from the saved JSON is a fresh, independent state machine:
        // advancing the restored one leaves the source snapshot untouched.
        FavoritesUiController.restore(saved).use { restored ->
            restored.refresh()
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                restored.saveJson(),
            )
            FavoritesUiController.restore(saved).use { untouched ->
                assertEquals(saved, untouched.saveJson())
                assertEquals("f1", untouched.folderFilter)
                assertEquals(3L, untouched.searchGeneration)
            }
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
            "true",
            """{"query":1}""",
            """{"query":null}""",
            """{"folderFilter":1}""",
            """{"folderFilter":[]}""",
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
            FavoritesUiController.restore(bad).use { ui ->
                assertNotNull("restore must always produce a usable controller: $bad", ui)
                assertEquals(FavoritesUiStateDto(), ui.state)
                assertEquals(FavoritesUiStateDto(), ui.stateFlow.value)
                assertEquals(DEFAULT_JSON, ui.saveJson())
                assertFalse(ui.closed)
            }
        }
    }

    @Test
    fun inconsistentRestoreIsNormalizedByRust() {
        requireNative()
        // A blank folder filter becomes "all favorites"; query and generation
        // are kept, and the restored controller keeps advancing from there.
        FavoritesUiController.restore(
            """{"query":"needle","folderFilter":"   ","searchGeneration":9,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
        ).use { ui ->
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":9,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertNull(ui.folderFilter)
            assertEquals("needle", ui.query)
            assertEquals(9L, ui.searchGeneration)
            val refreshed = ui.refresh()
            assertEquals(10L, refreshed?.searchGeneration)
            assertEquals("needle", refreshed?.query)
        }

        FavoritesUiController.restore(
            """{"folderFilter":"","searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
        ).use { ui ->
            assertEquals(
                """{"query":"","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
        }

        // A raw blank query and a non-blank padded filter are preserved
        // verbatim (only blank filters are repaired).
        FavoritesUiController.restore(
            """{"query":"   ","folderFilter":" f1 ","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
        ).use { ui ->
            assertEquals(
                """{"query":"   ","folderFilter":" f1 ","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertEquals("   ", ui.query)
            assertEquals(" f1 ", ui.folderFilter)
        }

        // Missing fields take defaults; unknown fields are ignored.
        FavoritesUiController.restore(
            """{"query":"needle","futureField":{"nested":true}}""",
        ).use { ui ->
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertEquals("needle", ui.query)
            assertEquals(0L, ui.searchGeneration)
        }

        // A consistent snapshot survives untouched.
        val consistent = """{"query":"needle","folderFilter":"f1","searchGeneration":12,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"""
        FavoritesUiController.restore(consistent).use { ui ->
            assertEquals(consistent, ui.saveJson())
            assertEquals("needle", ui.query)
            assertEquals("f1", ui.folderFilter)
            assertEquals(12L, ui.searchGeneration)
        }
    }

    @Test
    fun closeIsIdempotentAndRejectsLaterDispatchesWithoutLosingLastState() {
        requireNative()
        val ui = FavoritesUiController()
        ui.updateQuery("needle")
        ui.selectFolder("f1")
        ui.refresh()
        val before = ui.state
        val beforeJson = ui.saveJson()
        assertEquals(REFRESHED_JSON, beforeJson)
        assertEquals(2L, ui.searchGeneration)

        val kept = listOf(favorite("kept"))
        val results = mutableStateOf<List<FavoriteEntity>?>(kept)
        val request = beginFavoritesSearch(before, results)
        assertNotNull(request)

        ui.close()
        assertTrue(ui.closed)
        assertNull("dispatch after close must be rejected", ui.dispatch("""{"type":"refreshSearch"}"""))
        assertNull("semantic calls after close must be rejected", ui.updateQuery("x"))
        assertNull(ui.selectFolder("f2"))
        assertNull(ui.folderDeleted("f1"))
        assertNull(ui.refresh())
        assertNull("preference calls after close must be rejected", ui.setGroupMode(FavoriteGroupMode.FOLDER))
        assertNull(ui.setSortMode(FavoriteSort.OLDEST))
        assertNull(ui.hydratePreferences(FavoriteGroupMode.FOLDER, FavoriteSort.OLDEST))
        assertNull("collapse calls after close must be rejected", ui.toggleGroupCollapsed("FOLDER:f1"))
        assertNull(ui.clearCollapsedGroups())

        // The last published snapshot stays readable and saveable.
        assertEquals(before, ui.state)
        assertEquals(before, ui.stateFlow.value)
        assertEquals(beforeJson, ui.saveJson())
        assertEquals("needle", ui.query)
        assertEquals("f1", ui.folderFilter)
        assertEquals(2L, ui.searchGeneration)
        assertEquals(FavoriteGroupMode.CONVERSATION, ui.groupMode)
        assertEquals(FavoriteSort.NEWEST, ui.sortMode)
        assertEquals(emptyList<String>(), ui.collapsedGroupKeys)
        assertFalse(ui.isGroupCollapsed("FOLDER:f1"))

        // A late database answer into a closed controller leaves the payload
        // alone even though its captured generation/query still match.
        ui.commitFavoritesResults(results, request!!, listOf(favorite("late")))
        assertEquals(kept, results.value)
        assertEquals(before, ui.state)

        ui.close() // repeated close is safe
        ui.close()
        assertTrue(ui.closed)
        assertNull(ui.refresh())
        assertEquals(before, ui.state)
        assertEquals(REFRESHED_JSON, ui.saveJson())
    }

    @Test
    fun controllersOwnIndependentNativeHandles() {
        requireNative()
        FavoritesUiController().use { first ->
            FavoritesUiController().use { second ->
                first.updateQuery("alpha")
                second.selectFolder("fb")
                second.updateQuery("beta")
                assertEquals("alpha", first.query)
                assertNull(first.folderFilter)
                assertEquals(1L, first.searchGeneration)
                assertEquals("beta", second.query)
                assertEquals("fb", second.folderFilter)
                assertEquals(1L, second.searchGeneration)
                assertEquals(
                    """{"query":"alpha","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                    first.saveJson(),
                )
                assertEquals(
                    """{"query":"beta","folderFilter":"fb","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                    second.saveJson(),
                )

                first.refresh()
                assertEquals(2L, first.searchGeneration)
                assertEquals(1L, second.searchGeneration)
                assertEquals("beta", second.query)

                // Closing one must not invalidate the other's handle or state.
                first.close()
                assertTrue(first.closed)
                assertFalse(second.closed)
                assertNull(first.refresh())
                assertEquals(1L, second.searchGeneration)
                val next = second.refresh()
                assertEquals(2L, next?.searchGeneration)
                assertEquals("beta", next?.query)
                assertEquals("fb", next?.folderFilter)
                assertEquals(next, second.stateFlow.value)
            }
        }
    }

    @Test
    fun stateFlowStaysInSyncWithComposeStateAndSurvivesRejectedEvents() {
        requireNative()
        FavoritesUiController().use { ui ->
            fun assertSynced() {
                assertEquals(ui.state, ui.stateFlow.value)
                assertEquals(
                    ui.state,
                    FavoritesUiJson.decodeFromString(FavoritesUiStateDto.serializer(), ui.saveJson()),
                )
            }

            assertSynced()
            ui.updateQuery("a")
            assertSynced()
            ui.selectFolder("f")
            assertSynced()
            ui.selectFolder("")
            assertSynced()
            ui.refresh()
            assertSynced()
            ui.folderDeleted("f")
            assertSynced()
            ui.folderDeleted("other")
            assertSynced()
            ui.updateQuery("")
            assertSynced()
            ui.selectFolder("f9")
            assertSynced()
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            assertSynced()
            ui.setSortMode(FavoriteSort.MESSAGE_OLDEST)
            assertSynced()
            ui.hydratePreferences(FavoriteGroupMode.CONVERSATION, FavoriteSort.OLDEST)
            assertSynced()
            assertEquals(FavoriteGroupMode.CONVERSATION, ui.groupMode)
            assertEquals(FavoriteSort.OLDEST, ui.sortMode)
            ui.toggleGroupCollapsed("CONVERSATION:c1")
            assertSynced()
            ui.toggleGroupCollapsed("FOLDER:f1")
            assertSynced()
            ui.toggleGroupCollapsed("CONVERSATION:c1")
            assertSynced()
            assertEquals(listOf("FOLDER:f1"), ui.collapsedGroupKeys)
            assertTrue(ui.isGroupCollapsed("FOLDER:f1"))
            assertFalse(ui.isGroupCollapsed("CONVERSATION:c1"))
            ui.clearCollapsedGroups()
            assertSynced()
            assertTrue(ui.collapsedGroupKeys.isEmpty())

            // Rejected events leave Compose state, the flow and native state alone.
            val before = ui.state
            assertNull(ui.dispatch("not json"))
            assertSynced()
            assertEquals(before, ui.state)
            assertNull(ui.dispatch("""{"type":"explode"}"""))
            assertSynced()
            assertEquals(before, ui.state)
        }
    }

    // ── Results commit protocol (production helpers shared with the VM) ──────

    @Test
    fun staleAnswerCannotOverwriteANewerQuery() {
        requireNative()
        FavoritesUiController().use { ui ->
            val results = mutableStateOf<List<FavoriteEntity>?>(null)
            val first = beginFavoritesSearch(ui.updateQuery("first")!!, results)!!
            assertEquals("first", first.query)
            assertEquals(1L, first.generation)
            assertEquals(
                """{"query":"first","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // A new query arrives before the first answer: it gets its own
            // generation and keeps the old (still empty) payload for now.
            val second = beginFavoritesSearch(ui.updateQuery("second")!!, results)!!
            assertEquals("second", second.query)
            assertEquals(2L, second.generation)
            assertNull(results.value)
            assertEquals(
                """{"query":"second","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // The first (stale) answer arrives late: it must not replace results.
            ui.commitFavoritesResults(results, first, listOf(favorite("old")))
            assertNull(results.value)

            // The current answer commits.
            val fresh = listOf(favorite("new-1"), favorite("new-2"))
            ui.commitFavoritesResults(results, second, fresh)
            assertEquals(fresh, results.value)

            // An even later stale answer for the old query is ignored too.
            ui.commitFavoritesResults(results, first, listOf(favorite("old-late")))
            assertEquals(fresh, results.value)
        }
    }

    @Test
    fun newNonBlankQueryKeepsOldResultsUntilItsOwnAnswerArrives() {
        requireNative()
        FavoritesUiController().use { ui ->
            val old = listOf(favorite("old"))
            val results = mutableStateOf<List<FavoriteEntity>?>(old)

            // Old behaviour: typing a non-blank query did not clear results;
            // FavoritesScreen keeps showing vm.results until the new answer.
            val first = beginFavoritesSearch(ui.updateQuery("a")!!, results)!!
            assertEquals(old, results.value)
            ui.commitFavoritesResults(results, first, listOf(favorite("a")))
            assertEquals(listOf(favorite("a")), results.value)

            // A refresh of the same query also keeps the shown results until
            // its answer arrives, and invalidates the earlier request.
            val refreshed = beginFavoritesSearch(ui.refresh()!!, results)!!
            assertEquals("a", refreshed.query)
            assertEquals(2L, refreshed.generation)
            assertEquals(listOf(favorite("a")), results.value)

            ui.commitFavoritesResults(results, first, listOf(favorite("stale")))
            assertEquals(listOf(favorite("a")), results.value)

            val next = listOf(favorite("a2"))
            ui.commitFavoritesResults(results, refreshed, next)
            assertEquals(next, results.value)
        }
    }

    @Test
    fun blankQueryClearsResultsImmediatelyAndLateAnswersCannotRestoreThem() {
        requireNative()
        FavoritesUiController().use { ui ->
            val shown = listOf(favorite("shown"))
            val results = mutableStateOf<List<FavoriteEntity>?>(shown)

            val request = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!
            assertEquals(shown, results.value) // non-blank keeps the old snapshot

            // Clearing the box (even whitespace-only) is blank: results are
            // cleared synchronously and no database request is launched.
            val blank = ui.updateQuery("  ")!!
            assertEquals("  ", blank.query)
            assertEquals(2L, blank.searchGeneration)
            assertNull(beginFavoritesSearch(blank, results))
            assertNull(results.value)

            // A late answer for the old query must not resurrect them.
            ui.commitFavoritesResults(results, request, listOf(favorite("late")))
            assertNull(results.value)

            // refreshSearch on a blank query bumps the generation, launches no
            // request and keeps results cleared.
            val refreshed = ui.refresh()!!
            assertEquals("  ", refreshed.query)
            assertEquals(3L, refreshed.searchGeneration)
            assertNull(beginFavoritesSearch(refreshed, results))
            assertNull(results.value)

            // Same with an active folder filter: refresh preserves the filter
            // and still does not query while the text is blank.
            ui.selectFolder("f1")
            val refreshedFiltered = ui.refresh()!!
            assertEquals("f1", refreshedFiltered.folderFilter)
            assertEquals(4L, refreshedFiltered.searchGeneration)
            assertNull(beginFavoritesSearch(refreshedFiltered, results))
            assertNull(results.value)

            // A new non-blank query starts a fresh request that can commit again.
            val next = beginFavoritesSearch(ui.updateQuery("x")!!, results)!!
            assertEquals(5L, next.generation)
            ui.commitFavoritesResults(results, next, listOf(favorite("x")))
            assertEquals(listOf(favorite("x")), results.value)
        }
    }

    @Test
    fun refreshInvalidatesTheEarlierAnswerForTheSameQuery() {
        requireNative()
        FavoritesUiController().use { ui ->
            val results = mutableStateOf<List<FavoriteEntity>?>(null)
            val first = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!
            val second = beginFavoritesSearch(ui.refresh()!!, results)!!

            // Same query text, different generation: the earlier answer is stale.
            assertEquals("needle", first.query)
            assertEquals("needle", second.query)
            assertEquals(1L, first.generation)
            assertEquals(2L, second.generation)

            // It cannot commit into an empty payload before the new answer.
            ui.commitFavoritesResults(results, first, listOf(favorite("older")))
            assertNull(results.value)

            val shown = listOf(favorite("shown"))
            ui.commitFavoritesResults(results, second, shown)
            assertEquals(shown, results.value)

            // Nor after the newer answer rendered.
            ui.commitFavoritesResults(results, first, listOf(favorite("older-late")))
            assertEquals(shown, results.value)
        }
    }

    @Test
    fun folderDeletedThenRefreshOnlyTheLatestGenerationCommits() {
        requireNative()
        FavoritesUiController().use { ui ->
            val old = listOf(favorite("old"))
            val results = mutableStateOf<List<FavoriteEntity>?>(old)
            val beforeDelete = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!
            ui.selectFolder("f1")
            assertEquals(beforeDelete.generation, ui.searchGeneration)

            // Deleting the filtered folder clears the filter and bumps the
            // generation: the pre-deletion search is stale from now on.
            val deleted = ui.folderDeleted("f1")!!
            assertNull(deleted.folderFilter)
            assertEquals(2L, deleted.searchGeneration)
            ui.commitFavoritesResults(results, beforeDelete, listOf(favorite("old-late")))
            assertEquals(old, results.value)

            // The ViewModel's follow-up refresh bumps once more; only its
            // request may commit the replacement results.
            val refreshed = ui.refresh()!!
            assertNull(refreshed.folderFilter)
            assertEquals("needle", refreshed.query)
            assertEquals(3L, refreshed.searchGeneration)
            val request = beginFavoritesSearch(refreshed, results)!!
            assertEquals(old, results.value) // non-blank refresh keeps shown results

            ui.commitFavoritesResults(results, beforeDelete, listOf(favorite("old-late")))
            assertEquals(old, results.value)

            val fresh = listOf(favorite("new"))
            ui.commitFavoritesResults(results, request, fresh)
            assertEquals(fresh, results.value)

            // Deleting an unrelated folder keeps the active filter but still
            // invalidates an in-flight search.
            ui.selectFolder("f2")
            val inFlight = beginFavoritesSearch(ui.refresh()!!, results)!!
            assertEquals(4L, inFlight.generation)
            val otherDeleted = ui.folderDeleted("f9")!!
            assertEquals("f2", otherDeleted.folderFilter)
            assertEquals("needle", otherDeleted.query)
            assertEquals(5L, otherDeleted.searchGeneration)
            ui.commitFavoritesResults(results, inFlight, listOf(favorite("stale")))
            assertEquals(fresh, results.value)
        }
    }

    @Test
    fun selectFolderDoesNotInvalidateAnInFlightSearch() {
        requireNative()
        FavoritesUiController().use { ui ->
            val results = mutableStateOf<List<FavoriteEntity>?>(null)
            val request = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!

            // Changing the folder chip filters the already-loaded list locally:
            // it neither bumps the generation nor re-queries.
            val filtered = ui.selectFolder("f1")!!
            assertEquals("f1", filtered.folderFilter)
            assertEquals(request.generation, filtered.searchGeneration)

            val rows = listOf(favorite("a"), favorite("b"))
            ui.commitFavoritesResults(results, request, rows)
            assertEquals(rows, results.value)

            // Selecting another folder or clearing it keeps the generation too.
            assertEquals(request.generation, ui.selectFolder("f2")!!.searchGeneration)
            assertEquals(request.generation, ui.selectFolder(null)!!.searchGeneration)

            // A blank id normalizes to null and does not invalidate either.
            ui.selectFolder("f1")
            val blankFilter = ui.selectFolder("   ")!!
            assertNull(blankFilter.folderFilter)
            assertEquals(request.generation, blankFilter.searchGeneration)
            assertNull(ui.folderFilter)
        }
    }

    @Test
    fun sameValueUpdateQueryInvalidatesTheEarlierAnswer() {
        requireNative()
        FavoritesUiController().use { ui ->
            val results = mutableStateOf<List<FavoriteEntity>?>(null)
            val first = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!
            // Same text again: the old updateQuery always refreshed, so this is
            // a new generation and the first answer becomes stale.
            val second = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!
            assertEquals("needle", first.query)
            assertEquals("needle", second.query)
            assertEquals(1L, first.generation)
            assertEquals(2L, second.generation)
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            ui.commitFavoritesResults(results, first, listOf(favorite("stale")))
            assertNull(results.value)
            val fresh = listOf(favorite("fresh"))
            ui.commitFavoritesResults(results, second, fresh)
            assertEquals(fresh, results.value)
        }
    }

    @Test
    fun lateAnswerAfterCloseIsIgnored() {
        requireNative()
        val ui = FavoritesUiController()
        val old = listOf(favorite("old"))
        val results = mutableStateOf<List<FavoriteEntity>?>(old)
        val request = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!
        assertEquals(old, results.value)

        ui.close()
        // Even a query that matches the captured token cannot commit after close.
        ui.commitFavoritesResults(results, request, listOf(favorite("late")))
        assertEquals(old, results.value)
        assertTrue(ui.closed)
        assertEquals(SEARCHING_JSON, ui.saveJson())
    }

    // ── Preferences: groupModeId / sortModeId in the Rust snapshot ───────────

    @Test
    fun setGroupModeRoundTripsEveryEnumIdWithoutTouchingSearchState() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f1")
            assertEquals(FILTERED_JSON, ui.saveJson())

            for (mode in FavoriteGroupMode.entries) {
                val next = ui.setGroupMode(mode)
                assertNotNull("setGroupMode($mode) must be accepted", next)
                assertEquals(mode.id, next?.groupModeId)
                assertEquals(mode, ui.groupMode)
                assertEquals(mode.id, ui.groupModeId)
                assertEquals("group must not touch sort", "NEWEST", next?.sortModeId)
                assertEquals(FavoriteSort.NEWEST, ui.sortMode)
                assertEquals("needle", next?.query)
                assertEquals("f1", next?.folderFilter)
                assertEquals("group choice never re-queries", 1L, next?.searchGeneration)
                assertEquals(next, ui.state)
                assertEquals(next, ui.stateFlow.value)
                assertEquals(
                    """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"${mode.id}","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                    ui.saveJson(),
                )
                // Re-selecting the active mode is a snapshotted no-op.
                assertEquals(next, ui.setGroupMode(mode))
            }

            // Back to the default: the locked default-shaped JSON returns.
            ui.setGroupMode(FavoriteGroupMode.CONVERSATION)
            assertEquals(FILTERED_JSON, ui.saveJson())
            assertEquals(1L, ui.searchGeneration)
        }
    }

    @Test
    fun setSortModeRoundTripsEveryEnumIdWithoutTouchingSearchState() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f1")
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            val before =
                """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"NEWEST","collapsedGroupKeys":[]}"""
            assertEquals(before, ui.saveJson())

            for (sort in FavoriteSort.entries) {
                val next = ui.setSortMode(sort)
                assertNotNull("setSortMode($sort) must be accepted", next)
                assertEquals(sort.id, next?.sortModeId)
                assertEquals(sort, ui.sortMode)
                assertEquals(sort.id, ui.sortModeId)
                assertEquals("sort must not touch group", "FOLDER", next?.groupModeId)
                assertEquals(FavoriteGroupMode.FOLDER, ui.groupMode)
                assertEquals("needle", next?.query)
                assertEquals("f1", next?.folderFilter)
                assertEquals("sort choice never re-queries", 1L, next?.searchGeneration)
                assertEquals(next, ui.state)
                assertEquals(next, ui.stateFlow.value)
                assertEquals(
                    """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"${sort.id}","collapsedGroupKeys":[]}""",
                    ui.saveJson(),
                )
                // Re-selecting the active sort is a snapshotted no-op.
                assertEquals(next, ui.setSortMode(sort))
            }

            // NEWEST is the default sort; restoring it keeps FOLDER.
            ui.setSortMode(FavoriteSort.NEWEST)
            assertEquals(before, ui.saveJson())
            assertEquals(1L, ui.searchGeneration)
        }
    }

    @Test
    fun groupAndSortModesAreIndependentFields() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            ui.setSortMode(FavoriteSort.MESSAGE_OLDEST)
            assertEquals(
                """{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // Changing one field never resets the other.
            ui.setGroupMode(FavoriteGroupMode.CONVERSATION)
            assertEquals(FavoriteSort.MESSAGE_OLDEST, ui.sortMode)
            ui.setSortMode(FavoriteSort.OLDEST)
            assertEquals(FavoriteGroupMode.CONVERSATION, ui.groupMode)
            assertEquals(
                """{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"OLDEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            // Neither choice creates a search generation.
            assertEquals(0L, ui.searchGeneration)
        }
    }

    @Test
    fun hydratePreferencesAdoptsSettingsAndOverridesOptimisticChoices() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f1")
            ui.setGroupMode(FavoriteGroupMode.FOLDER) // optimistic
            ui.setSortMode(FavoriteSort.MESSAGE_OLDEST) // optimistic
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // Stored settings arrive: they win over the optimistic choice, but
            // never touch query/folderFilter/generation.
            val hydrated = ui.hydratePreferences(FavoriteGroupMode.CONVERSATION, FavoriteSort.OLDEST)
            assertNotNull(hydrated)
            assertEquals("CONVERSATION", hydrated?.groupModeId)
            assertEquals("OLDEST", hydrated?.sortModeId)
            assertEquals(FavoriteGroupMode.CONVERSATION, ui.groupMode)
            assertEquals(FavoriteSort.OLDEST, ui.sortMode)
            assertEquals("needle", hydrated?.query)
            assertEquals("f1", hydrated?.folderFilter)
            assertEquals(1L, hydrated?.searchGeneration)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"OLDEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // Hydrating the values already stored is a true no-op (same state,
            // same generation, nothing written back).
            val again = ui.hydratePreferences(FavoriteGroupMode.CONVERSATION, FavoriteSort.OLDEST)
            assertEquals(hydrated, again)
            assertEquals(hydrated, ui.state)
            assertEquals(hydrated, ui.stateFlow.value)
            assertEquals(1L, ui.searchGeneration)

            // A later settings change is adopted too; the same value stays a no-op.
            val next = ui.hydratePreferences(FavoriteGroupMode.FOLDER, FavoriteSort.NEWEST)
            assertEquals("FOLDER", next?.groupModeId)
            assertEquals("NEWEST", next?.sortModeId)
            assertEquals(1L, next?.searchGeneration)
            assertEquals(next, ui.hydratePreferences(FavoriteGroupMode.FOLDER, FavoriteSort.NEWEST))
        }
    }

    @Test
    fun hydratePreferencesFallsBackPerFieldForUnknownBlankAndOmittedIds() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f1")
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            ui.setSortMode(FavoriteSort.MESSAGE_OLDEST)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )

            // An invalid group id resets only the group field to its default.
            val badGroup = ui.dispatch(
                """{"type":"hydratePreferences","groupModeId":"bogus","sortModeId":"OLDEST"}""",
            )
            assertNotNull(badGroup)
            assertEquals("CONVERSATION", badGroup?.groupModeId)
            assertEquals("OLDEST", badGroup?.sortModeId)
            assertEquals(1L, badGroup?.searchGeneration)
            assertEquals("needle", badGroup?.query)
            assertEquals("f1", badGroup?.folderFilter)

            // An invalid sort id resets only the sort field to its default.
            val badSort = ui.dispatch(
                """{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":"bogus"}""",
            )
            assertNotNull(badSort)
            assertEquals("FOLDER", badSort?.groupModeId)
            assertEquals("NEWEST", badSort?.sortModeId)

            // Blank / padded / wrong-case ids are invalid too and fall back per
            // field; a valid id in the other field is still adopted.
            for (invalid in listOf("", "   ", "folder", " FOLDER", "FOLDER ", "MESSAGE_NEWEST")) {
                val event =
                    """{"type":"hydratePreferences","groupModeId":"$invalid","sortModeId":"MESSAGE_NEWEST"}"""
                val next = ui.dispatch(event)
                assertNotNull("hydrate must accept a string group id: $invalid", next)
                assertEquals("CONVERSATION", next?.groupModeId)
                assertEquals("MESSAGE_NEWEST", next?.sortModeId)
                assertEquals(1L, next?.searchGeneration)
            }
            for (invalid in listOf("", "   ", "newest", " NEWEST", "NEWEST ", "MESSAGE_NEW", "FOLDER")) {
                val event =
                    """{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":"$invalid"}"""
                val next = ui.dispatch(event)
                assertNotNull("hydrate must accept a string sort id: $invalid", next)
                assertEquals("FOLDER", next?.groupModeId)
                assertEquals("NEWEST", next?.sortModeId)
                assertEquals(1L, next?.searchGeneration)
            }

            // Omitted fields count as blank → default for that field only.
            val groupOnly = ui.dispatch("""{"type":"hydratePreferences","groupModeId":"FOLDER"}""")
            assertNotNull(groupOnly)
            assertEquals("FOLDER", groupOnly?.groupModeId)
            assertEquals("NEWEST", groupOnly?.sortModeId)
            val sortOnly = ui.dispatch("""{"type":"hydratePreferences","sortModeId":"OLDEST"}""")
            assertNotNull(sortOnly)
            assertEquals("CONVERSATION", sortOnly?.groupModeId)
            assertEquals("OLDEST", sortOnly?.sortModeId)
            val nothing = ui.dispatch("""{"type":"hydratePreferences"}""")
            assertNotNull(nothing)
            assertEquals("CONVERSATION", nothing?.groupModeId)
            assertEquals("NEWEST", nothing?.sortModeId)
            assertEquals(1L, nothing?.searchGeneration)
            assertEquals("needle", nothing?.query)
            assertEquals("f1", nothing?.folderFilter)
            assertEquals(nothing, ui.state)
            assertEquals(nothing, ui.stateFlow.value)
            assertEquals(1L, ui.searchGeneration)
        }
    }

    @Test
    fun invalidSetModeIdsAreIgnoredWhileMalformedEventsAreRejected() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            ui.setSortMode(FavoriteSort.OLDEST)
            val before = ui.state
            val beforeJson = ui.saveJson()
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"OLDEST","collapsedGroupKeys":[]}""",
                beforeJson,
            )

            // A well-formed set with an unknown/blank/padded/wrong-case id is
            // ignored by Rust: the unchanged snapshot is returned (not null).
            for (badId in listOf("", " ", "folder", "Folder", " FOLDER", "FOLDER ", "UNKNOWN", "MESSAGE_OLDEST")) {
                val event = """{"type":"setGroupMode","id":"$badId"}"""
                assertEquals("ignored group id must not be coerced: $badId", before, ui.dispatch(event))
                assertEquals(before, ui.state)
                assertEquals(beforeJson, ui.saveJson())
            }
            for (badId in listOf("", " ", "oldest", "Oldest", " NEWEST", "NEWEST ", "MESSAGE_NEW", "UNKNOWN", "FOLDER")) {
                val event = """{"type":"setSortMode","id":"$badId"}"""
                assertEquals("ignored sort id must not be coerced: $badId", before, ui.dispatch(event))
                assertEquals(before, ui.state)
                assertEquals(beforeJson, ui.saveJson())
            }

            // A malformed event (missing/wrong-typed id, wrong type name) is
            // rejected outright: null, state/flow/native snapshot unchanged.
            for (bad in listOf(
                """{"type":"setGroupMode"}""",
                """{"type":"setGroupMode","id":null}""",
                """{"type":"setGroupMode","id":1}""",
                """{"type":"setGroupMode","id":[]}""",
                """{"type":"setSortMode"}""",
                """{"type":"setSortMode","id":null}""",
                """{"type":"setSortMode","id":1}""",
                """{"type":"set_sort_mode","id":"OLDEST"}""",
                """{"type":"hydratePreferences","groupModeId":1,"sortModeId":"OLDEST"}""",
                """{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":null}""",
                """{"type":"hydratePreferences","groupModeId":[],"sortModeId":"OLDEST"}""",
                """{"type":"hydrate_preferences","groupModeId":"FOLDER","sortModeId":"OLDEST"}""",
            )) {
                assertNull("malformed event must be rejected: $bad", ui.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, ui.state)
                assertEquals("rejected event must not change stateFlow: $bad", before, ui.stateFlow.value)
                assertEquals("rejected event must not change native state: $bad", beforeJson, ui.saveJson())
            }
            assertEquals(FavoriteGroupMode.FOLDER, ui.groupMode)
            assertEquals(FavoriteSort.OLDEST, ui.sortMode)
            assertEquals(1L, ui.searchGeneration)
        }
    }

    @Test
    fun preferenceChangesNeverInvalidateAnInFlightSearch() {
        requireNative()
        FavoritesUiController().use { ui ->
            val results = mutableStateOf<List<FavoriteEntity>?>(null)
            val request = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!
            assertEquals(1L, request.generation)

            // Choosing grouping/sort or hydrating settings while the search is
            // in flight must not bump the generation or change the query, so
            // the answer that was already requested can still commit.
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            ui.setSortMode(FavoriteSort.MESSAGE_OLDEST)
            ui.hydratePreferences(FavoriteGroupMode.FOLDER, FavoriteSort.MESSAGE_OLDEST)
            ui.hydratePreferences(FavoriteGroupMode.CONVERSATION, FavoriteSort.NEWEST)
            assertEquals(1L, ui.searchGeneration)
            assertEquals("needle", ui.query)

            val rows = listOf(favorite("a"), favorite("b"))
            ui.commitFavoritesResults(results, request, rows)
            assertEquals(rows, results.value)

            // A refresh still invalidates the older request, and preference
            // changes keep preserving the new generation.
            val refreshed = ui.refresh()!!
            assertEquals(2L, refreshed.searchGeneration)
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            ui.setSortMode(FavoriteSort.OLDEST)
            assertEquals(2L, ui.searchGeneration)
            ui.commitFavoritesResults(results, request, listOf(favorite("stale")))
            assertEquals(rows, results.value)
            ui.commitFavoritesResults(
                results,
                beginFavoritesSearch(refreshed, results)!!,
                listOf(favorite("fresh")),
            )
            assertEquals(listOf(favorite("fresh")), results.value)
        }
    }

    @Test
    fun restorePreservesPreferencesAndFillsDefaultsForLegacySnapshots() {
        requireNative()
        // A legacy snapshot (before groupModeId/sortModeId existed) restores
        // with the defaults and keeps query/filter/generation.
        FavoritesUiController.restore(
            """{"query":"needle","folderFilter":"f1","searchGeneration":5}""",
        ).use { ui ->
            assertEquals(FavoriteGroupMode.CONVERSATION, ui.groupMode)
            assertEquals(FavoriteSort.NEWEST, ui.sortMode)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":5,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            assertEquals("needle", ui.query)
            assertEquals("f1", ui.folderFilter)
            assertEquals(5L, ui.searchGeneration)
        }

        // Valid ids survive restore verbatim and keep working as a live state.
        val saved =
            """{"query":"needle","folderFilter":"f1","searchGeneration":5,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"""
        FavoritesUiController.restore(saved).use { ui ->
            assertEquals(saved, ui.saveJson())
            assertEquals(FavoriteGroupMode.FOLDER, ui.groupMode)
            assertEquals(FavoriteSort.MESSAGE_OLDEST, ui.sortMode)
            assertEquals("FOLDER", ui.groupModeId)
            assertEquals("MESSAGE_OLDEST", ui.sortModeId)
            assertEquals("needle", ui.query)
            assertEquals("f1", ui.folderFilter)
            assertEquals(5L, ui.searchGeneration)

            // Preference events stay live on a restored snapshot and still do
            // not bump the restored generation.
            val flipped = ui.setGroupMode(FavoriteGroupMode.CONVERSATION)
            assertEquals("CONVERSATION", flipped?.groupModeId)
            assertEquals("MESSAGE_OLDEST", flipped?.sortModeId)
            assertEquals(5L, flipped?.searchGeneration)
            val sorted = ui.setSortMode(FavoriteSort.NEWEST)
            assertEquals("NEWEST", sorted?.sortModeId)
            assertEquals(5L, sorted?.searchGeneration)
            assertEquals(6L, ui.refresh()?.searchGeneration)
        }

        // Unknown / blank / wrong-case ids are normalized per field to the
        // defaults on restore, keeping everything else.
        for ((raw, expectedGroup, expectedSort) in listOf(
            Triple(
                """{"query":"needle","folderFilter":"f1","searchGeneration":9,"groupModeId":"bogus","sortModeId":"OLDEST","collapsedGroupKeys":[]}""",
                "CONVERSATION",
                "OLDEST",
            ),
            Triple(
                """{"query":"needle","folderFilter":"f1","searchGeneration":9,"groupModeId":"FOLDER","sortModeId":"bogus","collapsedGroupKeys":[]}""",
                "FOLDER",
                "NEWEST",
            ),
            Triple(
                """{"query":"needle","folderFilter":"f1","searchGeneration":9,"groupModeId":"","sortModeId":"","collapsedGroupKeys":[]}""",
                "CONVERSATION",
                "NEWEST",
            ),
            Triple(
                """{"query":"needle","folderFilter":"f1","searchGeneration":9,"groupModeId":"folder","sortModeId":"newest","collapsedGroupKeys":[]}""",
                "CONVERSATION",
                "NEWEST",
            ),
            Triple(
                """{"query":"needle","folderFilter":"f1","searchGeneration":9,"groupModeId":" FOLDER","sortModeId":"MESSAGE_NEWEST ","collapsedGroupKeys":[]}""",
                "CONVERSATION",
                "NEWEST",
            ),
            Triple(
                """{"query":"needle","folderFilter":"f1","searchGeneration":9,"groupModeId":"FOLDER","sortModeId":"MESSAGE_NEWEST","collapsedGroupKeys":[]}""",
                "FOLDER",
                "MESSAGE_NEWEST",
            ),
        )) {
            FavoritesUiController.restore(raw).use { ui ->
                assertEquals("group for $raw", expectedGroup, ui.groupModeId)
                assertEquals("sort for $raw", expectedSort, ui.sortModeId)
                assertEquals(expectedGroup, ui.groupMode.id)
                assertEquals(expectedSort, ui.sortMode.id)
                assertEquals("needle", ui.query)
                assertEquals("f1", ui.folderFilter)
                assertEquals(9L, ui.searchGeneration)
                assertEquals(
                    """{"query":"needle","folderFilter":"f1","searchGeneration":9,"groupModeId":"$expectedGroup","sortModeId":"$expectedSort","collapsedGroupKeys":[]}""",
                    ui.saveJson(),
                )
            }
        }
    }

    @Test
    fun saveJsonRoundTripsPreferencesThroughRestore() {
        requireNative()
        val saved = FavoritesUiController().use { original ->
            original.setGroupMode(FavoriteGroupMode.FOLDER)
            original.setSortMode(FavoriteSort.MESSAGE_NEWEST)
            original.updateQuery("needle")
            val json = original.saveJson()
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"MESSAGE_NEWEST","collapsedGroupKeys":[]}""",
                json,
            )
            json
        }
        FavoritesUiController.restore(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
            assertEquals(FavoriteGroupMode.FOLDER, restored.groupMode)
            assertEquals(FavoriteSort.MESSAGE_NEWEST, restored.sortMode)
            // The restored controller is independent: changing it leaves the
            // saved snapshot untouched.
            restored.setGroupMode(FavoriteGroupMode.CONVERSATION)
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"MESSAGE_NEWEST","collapsedGroupKeys":[]}""",
                restored.saveJson(),
            )
            FavoritesUiController.restore(saved).use { untouched ->
                assertEquals(saved, untouched.saveJson())
                assertEquals(FavoriteGroupMode.FOLDER, untouched.groupMode)
                assertEquals(FavoriteSort.MESSAGE_NEWEST, untouched.sortMode)
            }
        }
    }

    @Test
    fun everyFavoriteGroupModeAndSortIdIsAcceptedByRustWithTheKotlinDefaults() {
        requireNative()
        // Kotlin enum sizes are locked here so adding an enum entry forces a
        // review of the Rust id list in `favorites_ui.rs`.
        assertEquals(2, FavoriteGroupMode.entries.size)
        assertEquals(4, FavoriteSort.entries.size)
        FavoritesUiController().use { ui ->
            // Kotlin enum defaults, Kotlin DTO defaults and the native snapshot
            // all agree.
            assertEquals(FavoriteGroupMode.CONVERSATION, FavoriteGroupMode.fromId(null))
            assertEquals(FavoriteSort.NEWEST, FavoriteSort.fromId(null))
            assertEquals(FavoriteGroupMode.CONVERSATION.id, ui.state.groupModeId)
            assertEquals(FavoriteSort.NEWEST.id, ui.state.sortModeId)
            assertEquals(FavoriteGroupMode.CONVERSATION.id, FavoritesUiStateDto().groupModeId)
            assertEquals(FavoriteSort.NEWEST.id, FavoritesUiStateDto().sortModeId)

            // Every enum id is accepted by Rust and read back through the
            // tolerant getters. If Rust's valid-id list ever drifts, a
            // non-default id would be ignored and this fails.
            for (mode in FavoriteGroupMode.entries) {
                ui.setGroupMode(mode)
                assertEquals(mode, ui.groupMode)
                assertEquals(mode.id, ui.state.groupModeId)
            }
            for (sort in FavoriteSort.entries) {
                ui.setSortMode(sort)
                assertEquals(sort, ui.sortMode)
                assertEquals(sort.id, ui.state.sortModeId)
            }
            // Every enum pair also survives a settings hydrate round-trip.
            for (mode in FavoriteGroupMode.entries) {
                for (sort in FavoriteSort.entries) {
                    val next = ui.hydratePreferences(mode, sort)
                    assertEquals(mode.id, next?.groupModeId)
                    assertEquals(sort.id, next?.sortModeId)
                    assertEquals(mode, ui.groupMode)
                    assertEquals(sort, ui.sortMode)
                }
            }
            assertEquals(0L, ui.searchGeneration)
        }
    }

    // ── Collapsed groups: collapsedGroupKeys in the Rust snapshot ────────────

    @Test
    fun toggleGroupCollapsedAppendsAndRemovesKeysInInsertionOrder() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f1")
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            ui.setSortMode(FavoriteSort.MESSAGE_OLDEST)
            val before = ui.state
            val beforeJson = ui.saveJson()
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
                beforeJson,
            )
            // Every group starts expanded; unknown keys are simply not collapsed.
            assertTrue(ui.collapsedGroupKeys.isEmpty())
            assertFalse(ui.isGroupCollapsed("FOLDER:f1"))
            assertFalse(ui.isGroupCollapsed(""))

            // First tap on a group header collapses it: its composite key is appended.
            val first = ui.toggleGroupCollapsed("FOLDER:f1")
            assertNotNull(first)
            assertEquals(listOf("FOLDER:f1"), first?.collapsedGroupKeys)
            assertEquals(listOf("FOLDER:f1"), ui.collapsedGroupKeys)
            assertTrue(ui.isGroupCollapsed("FOLDER:f1"))
            assertFalse(ui.isGroupCollapsed("FOLDER:f2"))
            assertEquals(first, ui.state)
            assertEquals(first, ui.stateFlow.value)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":["FOLDER:f1"]}""",
                ui.saveJson(),
            )

            // A second group is appended after the first (first-collapse order).
            val second = ui.toggleGroupCollapsed("FOLDER:__unfiled__")
            assertEquals(listOf("FOLDER:f1", "FOLDER:__unfiled__"), second?.collapsedGroupKeys)

            // Tapping the first header again expands it: only that key is removed.
            val reopened = ui.toggleGroupCollapsed("FOLDER:f1")
            assertEquals(listOf("FOLDER:__unfiled__"), reopened?.collapsedGroupKeys)
            assertFalse(ui.isGroupCollapsed("FOLDER:f1"))
            assertTrue(ui.isGroupCollapsed("FOLDER:__unfiled__"))

            // Re-collapsing appends after the key that is still collapsed.
            val reCollapsed = ui.toggleGroupCollapsed("FOLDER:f1")
            assertEquals(
                listOf("FOLDER:__unfiled__", "FOLDER:f1"),
                reCollapsed?.collapsedGroupKeys,
            )

            // The same key under the other grouping mode is a distinct entry
            // (the page key is "${groupMode.id}:${group.key}").
            val otherMode = ui.toggleGroupCollapsed("CONVERSATION:f1")
            assertEquals(
                listOf("FOLDER:__unfiled__", "FOLDER:f1", "CONVERSATION:f1"),
                otherMode?.collapsedGroupKeys,
            )

            // Toggling everything off returns to the pre-toggle snapshot: the
            // query, filter, preferences and generation were never touched.
            ui.toggleGroupCollapsed("FOLDER:__unfiled__")
            ui.toggleGroupCollapsed("FOLDER:f1")
            ui.toggleGroupCollapsed("CONVERSATION:f1")
            assertTrue(ui.collapsedGroupKeys.isEmpty())
            assertEquals(before, ui.state)
            assertEquals(beforeJson, ui.saveJson())
            assertEquals(1L, ui.searchGeneration)
        }
    }

    @Test
    fun toggleGroupCollapsedIgnoresBlankKeysAndKeepsPaddedKeysVerbatim() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.toggleGroupCollapsed("FOLDER:f1")
            val before = ui.state
            val beforeJson = ui.saveJson()

            // Blank keys are ignored by Rust: the unchanged snapshot is returned
            // (not null, not an error, no duplicate, no generation bump).
            for (blank in listOf("", " ", "   ", "\t", "\n", " \t\n ")) {
                assertEquals(
                    "blank key (${blank.length} chars) must be ignored",
                    before,
                    ui.toggleGroupCollapsed(blank),
                )
                assertEquals(before, ui.state)
                assertEquals(beforeJson, ui.saveJson())
                assertEquals(1L, ui.searchGeneration)
                assertFalse(ui.isGroupCollapsed(blank))
            }
            assertEquals(listOf("FOLDER:f1"), ui.collapsedGroupKeys)

            // Non-blank keys are opaque and kept verbatim (not trimmed): padded
            // and unprefixed keys are distinct entries, only the exact key toggles.
            val padded = ui.toggleGroupCollapsed(" FOLDER:f1 ")
            assertEquals(listOf("FOLDER:f1", " FOLDER:f1 "), padded?.collapsedGroupKeys)
            assertTrue(ui.isGroupCollapsed(" FOLDER:f1 "))
            assertTrue(ui.isGroupCollapsed("FOLDER:f1"))

            val unprefixed = ui.toggleGroupCollapsed("f1")
            assertEquals(
                listOf("FOLDER:f1", " FOLDER:f1 ", "f1"),
                unprefixed?.collapsedGroupKeys,
            )

            // Toggling "FOLDER:f1" removes only the exact entry; the padded and
            // unprefixed keys stay collapsed.
            val reopened = ui.toggleGroupCollapsed("FOLDER:f1")
            assertEquals(listOf(" FOLDER:f1 ", "f1"), reopened?.collapsedGroupKeys)
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[" FOLDER:f1 ","f1"]}""",
                ui.saveJson(),
            )
        }
    }

    @Test
    fun clearCollapsedGroupsOnlyEmptiesCollapsedKeys() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.updateQuery("needle")
            ui.selectFolder("f1")
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            ui.setSortMode(FavoriteSort.MESSAGE_OLDEST)
            ui.toggleGroupCollapsed("FOLDER:f1")
            ui.toggleGroupCollapsed("FOLDER:__unfiled__")
            val beforeClear = ui.state
            assertNotNull(ui.clearCollapsedGroups())
            assertTrue(ui.collapsedGroupKeys.isEmpty())
            assertFalse(ui.isGroupCollapsed("FOLDER:f1"))
            assertFalse(ui.isGroupCollapsed("FOLDER:__unfiled__"))
            // Only the collapsed keys changed; search, prefs and generation stay.
            assertEquals(beforeClear.copy(collapsedGroupKeys = emptyList()), ui.state)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
            // Clearing again is a no-op (same snapshot, same generation).
            val cleared = ui.state
            assertEquals(cleared, ui.clearCollapsedGroups())
            assertEquals(1L, ui.searchGeneration)
            // The same key can be collapsed again after a clear.
            assertEquals(
                listOf("FOLDER:f1"),
                ui.toggleGroupCollapsed("FOLDER:f1")?.collapsedGroupKeys,
            )
        }
    }

    @Test
    fun collapseChangesNeverInvalidateAnInFlightSearchAndSurviveOtherEvents() {
        requireNative()
        FavoritesUiController().use { ui ->
            val results = mutableStateOf<List<FavoriteEntity>?>(null)
            val request = beginFavoritesSearch(ui.updateQuery("needle")!!, results)!!
            assertEquals(1L, request.generation)

            // Collapsing / expanding while the search is in flight keeps the
            // (query, generation) token valid: the answer can still commit.
            ui.toggleGroupCollapsed("CONVERSATION:c1")
            ui.toggleGroupCollapsed("FOLDER:f1")
            ui.toggleGroupCollapsed("CONVERSATION:c1")
            assertEquals(1L, ui.searchGeneration)
            assertEquals("needle", ui.query)
            val rows = listOf(favorite("a"))
            ui.commitFavoritesResults(results, request, rows)
            assertEquals(rows, results.value)

            // Search, filter and preference events keep the collapsed keys and
            // their order.
            val rows2 = listOf(favorite("b"))
            val refreshed = ui.refresh()!!
            assertEquals(2L, refreshed.searchGeneration)
            assertEquals(listOf("FOLDER:f1"), refreshed.collapsedGroupKeys)
            ui.selectFolder("f1")
            ui.setGroupMode(FavoriteGroupMode.FOLDER)
            ui.setSortMode(FavoriteSort.MESSAGE_OLDEST)
            ui.hydratePreferences(FavoriteGroupMode.CONVERSATION, FavoriteSort.NEWEST)
            assertEquals(listOf("FOLDER:f1"), ui.collapsedGroupKeys)
            assertEquals(2L, ui.searchGeneration)
            // The refresh answer commits; the earlier request is stale.
            ui.commitFavoritesResults(results, request, listOf(favorite("stale")))
            assertEquals(rows, results.value)
            ui.commitFavoritesResults(results, beginFavoritesSearch(refreshed, results)!!, rows2)
            assertEquals(rows2, results.value)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["FOLDER:f1"]}""",
                ui.saveJson(),
            )

            // A folder deletion still bumps the generation but keeps the keys;
            // collapse changes keep the new generation.
            ui.folderDeleted("f1")
            assertEquals(3L, ui.searchGeneration)
            ui.toggleGroupCollapsed("CONVERSATION:c1")
            assertEquals(3L, ui.searchGeneration)
            assertEquals(listOf("FOLDER:f1", "CONVERSATION:c1"), ui.collapsedGroupKeys)
        }
    }

    @Test
    fun restoreDeduplicatesCollapsedKeysDropsBlanksAndFillsLegacyDefaults() {
        requireNative()
        // Duplicates keep their first occurrence, blanks are dropped, order is
        // first-collapse order; every other field is kept.
        FavoritesUiController.restore(
            """{"query":"needle","folderFilter":"f1","searchGeneration":6,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1","FOLDER:f1","","   ","FOLDER:__unfiled__","CONVERSATION:c1","\t"]}""",
        ).use { ui ->
            assertEquals(
                listOf("FOLDER:f1", "CONVERSATION:c1", "FOLDER:__unfiled__"),
                ui.collapsedGroupKeys,
            )
            assertTrue(ui.isGroupCollapsed("FOLDER:f1"))
            assertTrue(ui.isGroupCollapsed("CONVERSATION:c1"))
            assertTrue(ui.isGroupCollapsed("FOLDER:__unfiled__"))
            assertFalse(ui.isGroupCollapsed(""))
            assertFalse(ui.isGroupCollapsed("   "))
            assertEquals("needle", ui.query)
            assertEquals("f1", ui.folderFilter)
            assertEquals(6L, ui.searchGeneration)
            assertEquals(FavoriteGroupMode.FOLDER, ui.groupMode)
            assertEquals(FavoriteSort.MESSAGE_OLDEST, ui.sortMode)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":6,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1","FOLDER:__unfiled__"]}""",
                ui.saveJson(),
            )
            // The restored state is live: toggling works from the deduped order.
            assertEquals(
                listOf("FOLDER:f1", "FOLDER:__unfiled__"),
                ui.toggleGroupCollapsed("CONVERSATION:c1")?.collapsedGroupKeys,
            )
        }

        // A legacy snapshot saved before collapsedGroupKeys existed (with
        // preferences) restores with everything expanded and keeps the rest.
        FavoritesUiController.restore(
            """{"query":"needle","folderFilter":"f1","searchGeneration":5,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST"}""",
        ).use { ui ->
            assertTrue(ui.collapsedGroupKeys.isEmpty())
            assertFalse(ui.isGroupCollapsed("FOLDER:f1"))
            assertEquals("FOLDER", ui.groupModeId)
            assertEquals("MESSAGE_OLDEST", ui.sortModeId)
            assertEquals("needle", ui.query)
            assertEquals("f1", ui.folderFilter)
            assertEquals(5L, ui.searchGeneration)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":5,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
        }

        // The oldest snapshot (no preferences either) gets defaults for both.
        FavoritesUiController.restore(
            """{"query":"needle","folderFilter":"f1","searchGeneration":4}""",
        ).use { ui ->
            assertTrue(ui.collapsedGroupKeys.isEmpty())
            assertEquals("CONVERSATION", ui.groupModeId)
            assertEquals("NEWEST", ui.sortModeId)
            assertEquals(
                """{"query":"needle","folderFilter":"f1","searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
        }

        // Padded non-blank keys are kept verbatim (not trimmed) and survive a
        // save/restore round-trip.
        FavoritesUiController().use { original ->
            original.toggleGroupCollapsed(" FOLDER:f1 ")
            original.toggleGroupCollapsed("FOLDER:f1")
            val saved = original.saveJson()
            assertEquals(
                """{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[" FOLDER:f1 ","FOLDER:f1"]}""",
                saved,
            )
            FavoritesUiController.restore(saved).use { restored ->
                assertEquals(saved, restored.saveJson())
                assertEquals(listOf(" FOLDER:f1 ", "FOLDER:f1"), restored.collapsedGroupKeys)
                assertTrue(restored.isGroupCollapsed(" FOLDER:f1 "))
                assertFalse(restored.isGroupCollapsed("FOLDER:f1 "))
                assertTrue(restored.isGroupCollapsed("FOLDER:f1"))
            }
        }
        // An all-blank restored list normalizes to [].
        FavoritesUiController.restore(
            """{"query":"needle","collapsedGroupKeys":["","   ","\t"]}""",
        ).use { ui ->
            assertTrue(ui.collapsedGroupKeys.isEmpty())
            assertEquals("needle", ui.query)
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}""",
                ui.saveJson(),
            )
        }
    }

    @Test
    fun malformedCollapseEventsAreRejectedWithoutChangingState() {
        requireNative()
        FavoritesUiController().use { ui ->
            ui.toggleGroupCollapsed("FOLDER:f1")
            val before = ui.state
            val beforeJson = ui.saveJson()
            assertEquals(0L, ui.searchGeneration)

            // Wrong event name / missing or wrong-typed key: rejected (null),
            // leaving Compose state, the flow and the native snapshot untouched.
            for (bad in listOf(
                """{"type":"toggleGroupCollapsed"}""",
                """{"type":"toggleGroupCollapsed","key":1}""",
                """{"type":"toggleGroupCollapsed","key":null}""",
                """{"type":"toggleGroupCollapsed","key":[]}""",
                """{"type":"toggleGroupCollapsed","key":{}}""",
                """{"type":"toggle_group_collapsed","key":"FOLDER:f1"}""",
                """{"type":"clear_collapsed_groups"}""",
            )) {
                assertNull("malformed collapse event must be rejected: $bad", ui.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, ui.state)
                assertEquals("rejected event must not change stateFlow: $bad", before, ui.stateFlow.value)
                assertEquals("rejected event must not change native state: $bad", beforeJson, ui.saveJson())
            }
            assertEquals(listOf("FOLDER:f1"), ui.collapsedGroupKeys)
            assertEquals(0L, ui.searchGeneration)
        }
    }

    // ── Settings-flow echo merge (pure, shared with FavoritesViewModel) ──────

    @Test
    fun settingsEmissionHydratesOnlyWhenItDiffersFromTheRustSnapshot() {
        // Nothing stored differs from the current snapshot: no event dispatched.
        assertNull(
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.CONVERSATION,
                emittedSortMode = FavoriteSort.NEWEST,
                currentGroupMode = FavoriteGroupMode.CONVERSATION,
                currentSortMode = FavoriteSort.NEWEST,
                groupWritePending = false,
                sortWritePending = false,
            ),
        )
        // Initial read / external edit: the stored pair is adopted.
        assertEquals(
            FavoriteGroupMode.FOLDER to FavoriteSort.MESSAGE_OLDEST,
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.FOLDER,
                emittedSortMode = FavoriteSort.MESSAGE_OLDEST,
                currentGroupMode = FavoriteGroupMode.CONVERSATION,
                currentSortMode = FavoriteSort.NEWEST,
                groupWritePending = false,
                sortWritePending = false,
            ),
        )
        // Only one field differs: hydrate both (the equal field is a Rust no-op).
        assertEquals(
            FavoriteGroupMode.CONVERSATION to FavoriteSort.OLDEST,
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.CONVERSATION,
                emittedSortMode = FavoriteSort.OLDEST,
                currentGroupMode = FavoriteGroupMode.CONVERSATION,
                currentSortMode = FavoriteSort.NEWEST,
                groupWritePending = false,
                sortWritePending = false,
            ),
        )
    }

    @Test
    fun settingsEchoCannotFlashBackAFieldWithAPendingLocalWrite() {
        // Rapid group toggle: the user is already on CONVERSATION while the
        // flow echos the older FOLDER write. The optimistic group stays, and
        // the unchanged sort produces no event at all.
        assertNull(
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.FOLDER,
                emittedSortMode = FavoriteSort.NEWEST,
                currentGroupMode = FavoriteGroupMode.CONVERSATION,
                currentSortMode = FavoriteSort.NEWEST,
                groupWritePending = true,
                sortWritePending = false,
            ),
        )
        // Same case, but the sort really changed in settings: only the sort is
        // adopted while the pending group field keeps its optimistic value.
        assertEquals(
            FavoriteGroupMode.CONVERSATION to FavoriteSort.OLDEST,
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.FOLDER,
                emittedSortMode = FavoriteSort.OLDEST,
                currentGroupMode = FavoriteGroupMode.CONVERSATION,
                currentSortMode = FavoriteSort.NEWEST,
                groupWritePending = true,
                sortWritePending = false,
            ),
        )
        // Symmetric: a pending sort write blocks a stale sort echo, while a
        // non-pending group field still adopts the stored value.
        assertEquals(
            FavoriteGroupMode.FOLDER to FavoriteSort.MESSAGE_NEWEST,
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.FOLDER,
                emittedSortMode = FavoriteSort.NEWEST,
                currentGroupMode = FavoriteGroupMode.CONVERSATION,
                currentSortMode = FavoriteSort.MESSAGE_NEWEST,
                groupWritePending = false,
                sortWritePending = true,
            ),
        )
        // Both fields pending: nothing can overwrite the optimistic pair.
        assertNull(
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.CONVERSATION,
                emittedSortMode = FavoriteSort.NEWEST,
                currentGroupMode = FavoriteGroupMode.FOLDER,
                currentSortMode = FavoriteSort.OLDEST,
                groupWritePending = true,
                sortWritePending = true,
            ),
        )
    }

    @Test
    fun settingsEchoConvergesOnceTheLocalWriteSettles() {
        // Write completed (pending == false): the stored value is authoritative
        // again and the snapshot converges to it.
        assertEquals(
            FavoriteGroupMode.FOLDER to FavoriteSort.NEWEST,
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.FOLDER,
                emittedSortMode = FavoriteSort.NEWEST,
                currentGroupMode = FavoriteGroupMode.CONVERSATION,
                currentSortMode = FavoriteSort.NEWEST,
                groupWritePending = false,
                sortWritePending = false,
            ),
        )
        // And an own-write echo that already matches changes nothing.
        assertNull(
            favoritesPreferencesToHydrate(
                emittedGroupMode = FavoriteGroupMode.FOLDER,
                emittedSortMode = FavoriteSort.OLDEST,
                currentGroupMode = FavoriteGroupMode.FOLDER,
                currentSortMode = FavoriteSort.OLDEST,
                groupWritePending = false,
                sortWritePending = false,
            ),
        )
    }
}
