package com.simplechat.app.ui.favorites

import androidx.compose.runtime.mutableStateOf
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
 * UI state (`chat_ui::favorites_ui::FavoritesUiState`), and the compatibility
 * commit protocol the `FavoritesViewModel` uses to keep its Kotlin `results`
 * payload.
 *
 * The DTO/wire tests run everywhere. The controller and commit-protocol tests
 * exercise the real `android-bridge` JNI library and therefore only run where
 * NativeCore is enabled (the `:android-app` module); a module with
 * `RUST_ENABLED=false` skips them via JUnit assumptions.
 *
 * `FavoritesViewModel` itself needs Android's `Main` dispatcher and a
 * Room-backed `ChatRepository`, neither of which is available in this plain
 * JUnit setup. The last group therefore drives the production helpers shared
 * with the ViewModel (`beginFavoritesSearch` / `commitFavoritesResults`) through
 * the same sequences the page uses: new query, same-value retry, blank query,
 * refresh, folder deletion and select-folder.
 */
class FavoritesUiControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in `crates/chat-ui/src/favorites_ui.rs`
        // (`default_state_json_is_locked` / `state_json_is_locked_and_camel_case`).
        const val DEFAULT_JSON =
            """{"query":"","folderFilter":null,"searchGeneration":0}"""
        const val SEARCHING_JSON =
            """{"query":"needle","folderFilter":null,"searchGeneration":1}"""
        const val FILTERED_JSON =
            """{"query":"needle","folderFilter":"f1","searchGeneration":1}"""
        const val REFRESHED_JSON =
            """{"query":"needle","folderFilter":"f1","searchGeneration":2}"""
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
        assertEquals(
            """{"query":"needle","folderFilter":"f1","searchGeneration":4}""",
            FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), filtered),
        )

        // A null filter is a real value and must stay on the wire even beside
        // non-default fields; the default DTO encodes it too.
        val unfiltered = FavoritesUiStateDto(query = "needle", folderFilter = null, searchGeneration = 4)
        assertEquals(
            """{"query":"needle","folderFilter":null,"searchGeneration":4}""",
            FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), unfiltered),
        )
        assertEquals(
            unfiltered,
            FavoritesUiJson.decodeFromString(
                FavoritesUiStateDto.serializer(),
                """{"query":"needle","folderFilter":null,"searchGeneration":4}""",
            ),
        )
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
                """{"query":"needle","folderFilter":null,"searchGeneration":2}""",
                ui.saveJson(),
            )

            // The raw value is preserved verbatim: padding is a distinct query.
            val spaced = ui.updateQuery("  needle  ")
            assertEquals("  needle  ", spaced?.query)
            assertEquals(3L, spaced?.searchGeneration)
            assertEquals(
                """{"query":"  needle  ","folderFilter":null,"searchGeneration":3}""",
                ui.saveJson(),
            )
            assertEquals(spaced, ui.stateFlow.value)

            // Whitespace-only is stored raw (Kotlin decides blankness).
            val spaces = ui.updateQuery("   ")
            assertEquals("   ", spaces?.query)
            assertEquals(4L, spaces?.searchGeneration)
            assertEquals(
                """{"query":"   ","folderFilter":null,"searchGeneration":4}""",
                ui.saveJson(),
            )

            // Clearing the box is another updateQuery, not a close.
            val cleared = ui.updateQuery("")
            assertEquals("", cleared?.query)
            assertEquals(5L, cleared?.searchGeneration)
            assertEquals(
                """{"query":"","folderFilter":null,"searchGeneration":5}""",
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
                """{"query":"needle","folderFilter":"f1","searchGeneration":1}""",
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
                """{"query":"other","folderFilter":null,"searchGeneration":3}""",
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
                """{"query":"needle","folderFilter":" f1 ","searchGeneration":1}""",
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
                """{"query":"needle","folderFilter":null,"searchGeneration":2}""",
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
                """{"query":"needle","folderFilter":null,"searchGeneration":3}""",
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
                """{"query":"needle","folderFilter":"f1","searchGeneration":3}""",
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
                """{"query":"","folderFilter":null,"searchGeneration":1}""",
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
                """{"query":"   ","folderFilter":"f1","searchGeneration":4}""",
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
                """{"query":"b","folderFilter":null,"searchGeneration":8}""",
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
                """{"query":"needle","folderFilter":null,"searchGeneration":3}""",
                ui.saveJson(),
            )
            assertNotNull(ui.dispatch("""{"type":"selectFolder","id":"f2"}"""))
            val before = ui.state
            val beforeJson = ui.saveJson()
            assertEquals(
                """{"query":"needle","folderFilter":"f2","searchGeneration":3}""",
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
                """{"query":"needle","folderFilter":"f1","searchGeneration":3}""",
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
                """{"query":"needle","folderFilter":"f1","searchGeneration":4}""",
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
            """{"query":"needle","folderFilter":"   ","searchGeneration":9}""",
        ).use { ui ->
            assertEquals(
                """{"query":"needle","folderFilter":null,"searchGeneration":9}""",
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
            """{"folderFilter":"","searchGeneration":3}""",
        ).use { ui ->
            assertEquals(
                """{"query":"","folderFilter":null,"searchGeneration":3}""",
                ui.saveJson(),
            )
        }

        // A raw blank query and a non-blank padded filter are preserved
        // verbatim (only blank filters are repaired).
        FavoritesUiController.restore(
            """{"query":"   ","folderFilter":" f1 ","searchGeneration":2}""",
        ).use { ui ->
            assertEquals(
                """{"query":"   ","folderFilter":" f1 ","searchGeneration":2}""",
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
                """{"query":"needle","folderFilter":null,"searchGeneration":0}""",
                ui.saveJson(),
            )
            assertEquals("needle", ui.query)
            assertEquals(0L, ui.searchGeneration)
        }

        // A consistent snapshot survives untouched.
        val consistent = """{"query":"needle","folderFilter":"f1","searchGeneration":12}"""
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

        // The last published snapshot stays readable and saveable.
        assertEquals(before, ui.state)
        assertEquals(before, ui.stateFlow.value)
        assertEquals(beforeJson, ui.saveJson())
        assertEquals("needle", ui.query)
        assertEquals("f1", ui.folderFilter)
        assertEquals(2L, ui.searchGeneration)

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
                    """{"query":"alpha","folderFilter":null,"searchGeneration":1}""",
                    first.saveJson(),
                )
                assertEquals(
                    """{"query":"beta","folderFilter":"fb","searchGeneration":1}""",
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
                """{"query":"first","folderFilter":null,"searchGeneration":1}""",
                ui.saveJson(),
            )

            // A new query arrives before the first answer: it gets its own
            // generation and keeps the old (still empty) payload for now.
            val second = beginFavoritesSearch(ui.updateQuery("second")!!, results)!!
            assertEquals("second", second.query)
            assertEquals(2L, second.generation)
            assertNull(results.value)
            assertEquals(
                """{"query":"second","folderFilter":null,"searchGeneration":2}""",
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
                """{"query":"needle","folderFilter":null,"searchGeneration":2}""",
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
}
