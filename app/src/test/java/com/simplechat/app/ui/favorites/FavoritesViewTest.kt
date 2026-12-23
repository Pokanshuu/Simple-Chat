package com.simplechat.app.ui.favorites

import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import com.simplechat.app.data.NativeCore
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Contract + equivalence tests for the Rust-owned favorites-page view
 * derivation (`chat_ui::favorites_view::favorites_view`): visible set
 * (search results → folder filter → sort), conversation / folder grouping,
 * the unfiled fallback and the entity mapping back to `FavoriteEntity`.
 *
 * The DTO/wire and decode tests run everywhere. Derivation tests exercise the
 * real `android-bridge` JNI function `NativeCore.favoritesView` and therefore
 * require `NativeCore.enabled` (`:android-app` always builds with
 * `RUST_ENABLED=true`); a module without the native library skips them via
 * JUnit assumptions. The Rust side is unit-tested exhaustively in
 * `crates/chat-ui/src/favorites_view.rs`; these tests lock the Kotlin
 * boundary, the camelCase wire shape and a representative matrix of the old
 * `FavoritesScreen` `visible` / `groups` behaviour through real JNI.
 */
class FavoritesViewTest {

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; favorites view tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun favorite(
        id: String,
        conversationId: String = "c-$id",
        conversationTitle: String = "会话 $id",
        createdAt: Long = 100,
        messageCreatedAt: Long = 1_000,
        content: String = "内容 $id",
    ) = FavoriteEntity(
        id = id,
        messageId = "m-$id",
        conversationId = conversationId,
        conversationTitle = conversationTitle,
        role = "user",
        content = content,
        preview = content,
        messageCreatedAt = messageCreatedAt,
        createdAt = createdAt,
    )

    private fun folder(id: String, name: String = "夹 $id") = FavoriteFolderEntity(
        id = id,
        name = name,
        sortOrder = 0,
        createdAt = 1,
        updatedAt = 1,
    )

    private fun membership(favoriteId: String, folderId: String) = FavoriteMembershipEntity(
        favoriteId = favoriteId,
        folderId = folderId,
        addedAt = 1,
    )

    /** Runs the real JNI derivation with the same inputs `FavoritesScreen` passes. */
    private fun derive(
        favorites: List<FavoriteEntity>,
        searchResults: List<FavoriteEntity>? = null,
        folders: List<FavoriteFolderEntity> = emptyList(),
        memberships: List<FavoriteMembershipEntity> = emptyList(),
        folderFilter: String? = null,
        groupMode: FavoriteGroupMode = FavoriteGroupMode.CONVERSATION,
        sortMode: FavoriteSort = FavoriteSort.NEWEST,
        unfiledTitle: String = "未分类",
    ): FavoritesViewResult {
        requireNative()
        return favoritesView(
            favorites = favorites,
            searchResults = searchResults,
            folders = folders,
            memberships = memberships,
            folderFilter = folderFilter,
            groupMode = groupMode,
            sortMode = sortMode,
            unfiledTitle = unfiledTitle,
        )
    }

    private fun FavoritesViewResult.group(key: String): FavoriteGroup =
        groups.firstOrNull { it.key == key } ?: error("missing group $key in ${groups.map { it.key }}")

    private fun FavoritesViewResult.itemIds(key: String): List<String> = group(key).items.map { it.id }

    // ── DTO / wire contract (pure Kotlin, no native library) ─────────────────

    @Test
    fun requestJsonMatchesTheRustCamelCaseContract() {
        val alpha = favorite(
            "a",
            conversationId = "c1",
            conversationTitle = "Alpha",
            createdAt = 100,
            messageCreatedAt = 1_000,
        )
        val request = favoritesViewRequest(
            favorites = listOf(alpha),
            searchResults = listOf(alpha),
            folders = listOf(folder("f1", "Work")),
            memberships = listOf(membership("a", "f1")),
            folderFilter = "f1",
            groupMode = FavoriteGroupMode.FOLDER,
            sortMode = FavoriteSort.OLDEST,
            unfiledTitle = "未分类",
        )
        // Field order and camelCase names mirror Rust `FavoritesViewRequest`.
        assertEquals(
            """{"favorites":[{"favoriteId":"a","conversationId":"c1","conversationTitle":"Alpha","createdAt":100,"messageCreatedAt":1000}],"searchResultIds":["a"],"folders":[{"id":"f1","name":"Work"}],"memberships":[{"favoriteId":"a","folderId":"f1"}],"folderFilter":"f1","groupModeId":"FOLDER","sortModeId":"OLDEST","unfiledTitle":"未分类"}""",
            FavoritesViewJson.encodeToString(FavoritesViewRequestDto.serializer(), request),
        )

        // No active search / no folder filter: both nullable fields are sent as
        // explicit nulls (never omitted), matching the Rust `Option` fields.
        val unfiltered = favoritesViewRequest(
            favorites = emptyList(),
            searchResults = null,
            folders = emptyList(),
            memberships = emptyList(),
            folderFilter = null,
            groupMode = FavoriteGroupMode.CONVERSATION,
            sortMode = FavoriteSort.NEWEST,
            unfiledTitle = "",
        )
        assertEquals(
            """{"favorites":[],"searchResultIds":null,"folders":[],"memberships":[],"folderFilter":null,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":""}""",
            FavoritesViewJson.encodeToString(FavoritesViewRequestDto.serializer(), unfiltered),
        )
    }

    @Test
    fun responseDtoDecodesCamelCaseGroupsAndVisibleIds() {
        val dto = FavoritesViewJson.decodeFromString(
            FavoritesViewResponseDto.serializer(),
            """{"groups":[{"key":"c1","title":"Alpha","folderId":null,"itemIds":["a"]},{"key":"f1","title":"Work","folderId":"f1","itemIds":[]}],"visibleIds":["a"],"futureField":true}""",
        )
        assertEquals(2, dto.groups.size)
        assertEquals("c1", dto.groups[0].key)
        assertEquals("Alpha", dto.groups[0].title)
        assertNull(dto.groups[0].folderId)
        assertEquals(listOf("a"), dto.groups[0].itemIds)
        assertEquals("f1", dto.groups[1].key)
        assertEquals("f1", dto.groups[1].folderId)
        assertTrue(dto.groups[1].itemIds.isEmpty())
        assertEquals(listOf("a"), dto.visibleIds)

        // `folderId` has a default so a hand-written / future response that
        // omits it decodes as null instead of failing the whole view.
        val missingFolderId = FavoritesViewJson.decodeFromString(
            FavoritesViewResponseDto.serializer(),
            """{"groups":[{"key":"c1","title":"T","itemIds":[]}],"visibleIds":[]}""",
        )
        assertNull(missingFolderId.groups.single().folderId)
    }

    @Test
    fun decodeMapsGroupItemIdsToEntitiesAndIgnoresMissingOnes() {
        val a = favorite("a", content = "content a")
        val b = favorite("b", content = "content b")
        val result = decodeFavoritesViewResponse(
            """{"groups":[{"key":"f1","title":"Work","folderId":"f1","itemIds":["a","ghost","b"]},{"key":"__unfiled__","title":"未分类","folderId":null,"itemIds":["missing"]},{"key":"empty","title":"Empty","folderId":"empty","itemIds":[]}],"visibleIds":["a","ghost","b"]}""",
            mapOf("a" to a, "b" to b),
        )
        assertEquals(listOf("f1", "__unfiled__", "empty"), result.groups.map { it.key })
        assertEquals(listOf("Work", "未分类", "Empty"), result.groups.map { it.title })
        assertEquals(listOf("f1", null, "empty"), result.groups.map { it.folderId })

        // Known ids map back to the exact `FavoriteEntity` objects, in order;
        // the missing id is ignored but the group shell is kept.
        assertEquals(listOf(a, b), result.groups[0].items)
        assertSame(a, result.groups[0].items[0])
        assertSame(b, result.groups[0].items[1])
        assertTrue("an entity-less unfiled group becomes an empty group", result.groups[1].items.isEmpty())
        assertTrue(result.groups[2].items.isEmpty())

        // `visibleIds` drops ids with no entity but keeps the non-empty
        // distinction: [a, b] still keeps the page out of its empty state.
        assertEquals(listOf("a", "b"), result.visibleIds)
    }

    @Test
    fun decodeFailsSafeToEmptyForNullAndUnreadableResponses() {
        val entities = mapOf("a" to favorite("a"))
        for (bad in listOf<String?>(
            null,
            "",
            "not json",
            "{}",
            "[]",
            """{"groups":"nope","visibleIds":[]}""",
            """{"groups":[],"visibleIds":"nope"}""",
        )) {
            val result = decodeFavoritesViewResponse(bad, entities)
            assertTrue("bad response $bad must yield no groups", result.groups.isEmpty())
            assertTrue("bad response $bad must yield no visible ids", result.visibleIds.isEmpty())
        }
    }

    // ── CONVERSATION mode through real JNI ───────────────────────────────────

    @Test
    fun conversationModeSortsVisibleAndGroupsRowsThroughRealJni() {
        val favorites = listOf(
            favorite("a", conversationId = "c1", conversationTitle = "Old c1 title", createdAt = 100, messageCreatedAt = 1_000, content = "content-a"),
            favorite("b", conversationId = "c2", conversationTitle = "Two", createdAt = 400, messageCreatedAt = 4_000),
            favorite("c", conversationId = "c1", conversationTitle = "One changed", createdAt = 300, messageCreatedAt = 3_000),
            favorite("d", conversationId = "c2", conversationTitle = "Two changed", createdAt = 200, messageCreatedAt = 2_000),
        )

        val newest = derive(favorites, groupMode = FavoriteGroupMode.CONVERSATION, sortMode = FavoriteSort.NEWEST)
        // NEWEST visible: b(c2), c(c1), d(c2), a(c1); groups follow first
        // appearance in the sorted visible list: c2 then c1.
        assertEquals(listOf("b", "c", "d", "a"), newest.visibleIds)
        assertEquals(listOf("c2", "c1"), newest.groups.map { it.key })
        assertEquals(listOf("Two", "One changed"), newest.groups.map { it.title })
        assertTrue(newest.groups.all { it.folderId == null })
        assertEquals(listOf("b", "d"), newest.itemIds("c2"))
        assertEquals(listOf("c", "a"), newest.itemIds("c1"))
        // The mapped rows are the real FavoriteEntity objects from the pool,
        // with every field intact — only ids crossed the JNI boundary.
        assertSame(favorites[1], newest.group("c2").items[0])
        assertEquals("content-a", newest.group("c1").items[1].content)
        assertEquals(1_000L, newest.group("c1").items[1].messageCreatedAt)

        val oldest = derive(favorites, groupMode = FavoriteGroupMode.CONVERSATION, sortMode = FavoriteSort.OLDEST)
        assertEquals(listOf("a", "d", "c", "b"), oldest.visibleIds)
        assertEquals(listOf("c1", "c2"), oldest.groups.map { it.key })
        assertEquals(listOf("Old c1 title", "Two changed"), oldest.groups.map { it.title })
        assertEquals(listOf("a", "c"), oldest.itemIds("c1"))
        assertEquals(listOf("d", "b"), oldest.itemIds("c2"))
    }

    @Test
    fun conversationTitlesUseFirstSortedItemAndBlankFallsBackToEmpty() {
        val favorites = listOf(
            favorite("x", conversationId = "c1", conversationTitle = "  Spaced  ", createdAt = 300),
            favorite("y", conversationId = "c1", conversationTitle = "Other title", createdAt = 100),
            favorite("z", conversationId = "c2", conversationTitle = "   ", createdAt = 200),
            favorite("w", conversationId = "c2", conversationTitle = "Not used", createdAt = 50),
            favorite("n", conversationId = "c3", conversationTitle = "\u00A0", createdAt = 150),
        )
        val result = derive(favorites, groupMode = FavoriteGroupMode.CONVERSATION, sortMode = FavoriteSort.NEWEST)
        assertEquals(listOf("x", "z", "n", "y", "w"), result.visibleIds)
        assertEquals(listOf("c1", "c2", "c3"), result.groups.map { it.key })
        // Non-blank first title is kept verbatim (not trimmed); blank first
        // title falls back to ""; a later real title never rescues the group.
        assertEquals(listOf("  Spaced  ", "", ""), result.groups.map { it.title })
        assertEquals(listOf("z", "w"), result.itemIds("c2"))
    }

    // ── FOLDER mode through real JNI ─────────────────────────────────────────

    @Test
    fun folderModeListsEveryFolderInOrderKeepsEmptyGroupsAndAppendsUnfiledLast() {
        val favorites = listOf(
            favorite("a", createdAt = 400, messageCreatedAt = 4_000),
            favorite("b", createdAt = 300, messageCreatedAt = 3_000),
            favorite("c", createdAt = 200, messageCreatedAt = 2_000),
            favorite("d", createdAt = 100, messageCreatedAt = 1_000),
        )
        val folders = listOf(folder("f2", "Second"), folder("f3", "Empty"), folder("f1", "First"))
        val memberships = listOf(
            membership("a", "f1"),
            membership("a", "f1"), // duplicate membership row
            membership("b", "f2"),
            membership("b", "f1"),
            membership("d", "ghost"), // points at a folder that no longer exists
            membership("missing-favorite", "f1"), // membership for an unknown favorite
        )

        val result = derive(
            favorites,
            folders = folders,
            memberships = memberships,
            groupMode = FavoriteGroupMode.FOLDER,
            sortMode = FavoriteSort.NEWEST,
            unfiledTitle = "未分类",
        )
        assertEquals(listOf("a", "b", "c", "d"), result.visibleIds)
        // Folders in request order; empty folder kept; unfiled appended last.
        assertEquals(listOf("f2", "f3", "f1", "__unfiled__"), result.groups.map { it.key })
        assertEquals(listOf("Second", "Empty", "First", "未分类"), result.groups.map { it.title })
        assertEquals(listOf("f2", "f3", "f1", null), result.groups.map { it.folderId })
        assertEquals(listOf("b"), result.itemIds("f2"))
        assertTrue(result.group("f3").items.isEmpty())
        assertEquals(listOf("a", "b"), result.itemIds("f1")) // a once despite duplicate membership
        assertEquals(listOf("c", "d"), result.itemIds("__unfiled__")) // c: none; d: only missing folder
        // Real entities mapped back, in the folder's visible order.
        assertEquals(listOf(favorites[0], favorites[1]), result.group("f1").items)
    }

    @Test
    fun folderModeItemsFollowTheSortAndMultiFolderFavoritesAppearOncePerFolder() {
        val favorites = listOf(
            favorite("a", createdAt = 100, messageCreatedAt = 1_000),
            favorite("b", createdAt = 400, messageCreatedAt = 4_000),
            favorite("c", createdAt = 300, messageCreatedAt = 3_000),
        )
        val folders = listOf(folder("f1", "F1"), folder("f2", "F2"))
        val memberships = listOf(
            membership("a", "f1"),
            membership("c", "f1"),
            membership("b", "f1"),
            membership("b", "f1"),
            membership("b", "f2"),
            membership("a", "f2"),
        )

        val newest = derive(favorites, folders = folders, memberships = memberships, groupMode = FavoriteGroupMode.FOLDER, sortMode = FavoriteSort.NEWEST)
        assertEquals(listOf("b", "c", "a"), newest.visibleIds)
        assertEquals(listOf("f1", "f2"), newest.groups.map { it.key })
        // Items follow sorted visible order, not membership order.
        assertEquals(listOf("b", "c", "a"), newest.itemIds("f1"))
        // b and a each belong to both folders: present in each, once per folder.
        assertEquals(listOf("b", "a"), newest.itemIds("f2"))

        val oldest = derive(favorites, folders = folders, memberships = memberships, groupMode = FavoriteGroupMode.FOLDER, sortMode = FavoriteSort.OLDEST)
        assertEquals(listOf("a", "c", "b"), oldest.visibleIds)
        assertEquals(listOf("a", "c", "b"), oldest.itemIds("f1"))
        assertEquals(listOf("a", "b"), oldest.itemIds("f2"))
        // Everything is filed in an existing folder → no unfiled group.
        assertTrue(oldest.groups.none { it.key == "__unfiled__" })
    }

    @Test
    fun folderFilterRestrictsToTheSelectedFolderAndSuppressesUnfiled() {
        val favorites = listOf(
            favorite("a", createdAt = 400),
            favorite("b", createdAt = 300),
            favorite("c", createdAt = 200),
            favorite("d", createdAt = 100),
        )
        val folders = listOf(folder("f2", "Second"), folder("f3", "Empty"), folder("f1", "First"))
        val memberships = listOf(
            membership("a", "f1"),
            membership("b", "f2"),
            membership("b", "f1"),
            membership("d", "ghost"),
        )

        val f1 = derive(favorites, folders = folders, memberships = memberships, folderFilter = "f1", groupMode = FavoriteGroupMode.FOLDER)
        assertEquals(listOf("a", "b"), f1.visibleIds)
        assertEquals(listOf("f1"), f1.groups.map { it.key })
        assertEquals("First", f1.group("f1").title)
        assertEquals(listOf("f1"), f1.groups.map { it.folderId })
        assertEquals(listOf("a", "b"), f1.itemIds("f1"))
        assertTrue("unfiled never appears under a filter", f1.groups.none { it.key == "__unfiled__" })

        val f2 = derive(favorites, folders = folders, memberships = memberships, folderFilter = "f2", groupMode = FavoriteGroupMode.FOLDER)
        assertEquals(listOf("b"), f2.visibleIds)
        assertEquals(listOf("f2"), f2.groups.map { it.key })
        assertEquals(listOf("b"), f2.itemIds("f2"))

        // Existing but empty folder: the folder group is kept, visible is empty
        // (the page then shows its folder-empty state via `visibleIds`).
        val f3 = derive(favorites, folders = folders, memberships = memberships, folderFilter = "f3", groupMode = FavoriteGroupMode.FOLDER)
        assertTrue(f3.visibleIds.isEmpty())
        assertEquals(listOf("f3"), f3.groups.map { it.key })
        assertTrue(f3.group("f3").items.isEmpty())

        // Unfiltered: unfiled is non-empty (c: no membership, d: only missing
        // folder) and is suppressed in every filtered result above.
        val all = derive(favorites, folders = folders, memberships = memberships, groupMode = FavoriteGroupMode.FOLDER)
        assertEquals(listOf("c", "d"), all.itemIds("__unfiled__"))
        assertTrue(all.groups.any { it.key == "__unfiled__" })
    }

    @Test
    fun missingFolderFilterKeepsVisibleIdsNonEmptyWhileFolderGroupsAreEmpty() {
        val favorites = listOf(
            favorite("a", conversationId = "c1", conversationTitle = "A", createdAt = 300),
            favorite("b", conversationId = "c2", conversationTitle = "B", createdAt = 200),
        )
        val folders = listOf(folder("f1", "First"))
        val memberships = listOf(membership("a", "ghost"), membership("b", "f1"))

        val folderMode = derive(
            favorites,
            folders = folders,
            memberships = memberships,
            folderFilter = "ghost",
            groupMode = FavoriteGroupMode.FOLDER,
        )
        // This is the boundary the old `visible.isEmpty()` empty-state check
        // preserved: the literal membership id keeps `a` visible, while no
        // folder group can be built and unfiled is suppressed under a filter.
        // `visibleIds` non-empty with empty `groups` keeps the old blank list.
        assertEquals(listOf("a"), folderMode.visibleIds)
        assertTrue(folderMode.groups.isEmpty())

        // The same request under CONVERSATION mode groups the visible item.
        val conversationMode = derive(
            favorites,
            folders = folders,
            memberships = memberships,
            folderFilter = "ghost",
            groupMode = FavoriteGroupMode.CONVERSATION,
        )
        assertEquals(listOf("a"), conversationMode.visibleIds)
        assertEquals(listOf("c1"), conversationMode.groups.map { it.key })
        assertEquals("A", conversationMode.group("c1").title)
        assertEquals(listOf("a"), conversationMode.itemIds("c1"))

        // No membership carries the missing filter → nothing visible either.
        val nothing = derive(
            favorites,
            folders = folders,
            memberships = memberships,
            folderFilter = "ghost-2",
            groupMode = FavoriteGroupMode.FOLDER,
        )
        assertTrue(nothing.visibleIds.isEmpty())
        assertTrue(nothing.groups.isEmpty())
    }

    @Test
    fun folderModeWithNoFoldersPutsEverythingInUnfiledAndPassesTheTitleVerbatim() {
        val favorites = listOf(favorite("a", createdAt = 200), favorite("b", createdAt = 100))
        val result = derive(
            favorites,
            folderFilter = null,
            groupMode = FavoriteGroupMode.FOLDER,
            unfiledTitle = "  Uncategorised  ",
        )
        assertEquals(listOf("a", "b"), result.visibleIds)
        assertEquals(listOf("__unfiled__"), result.groups.map { it.key })
        assertEquals("  Uncategorised  ", result.groups.single().title)
        assertNull(result.groups.single().folderId)
        assertEquals(listOf("a", "b"), result.groups.single().items.map { it.id })

        // With a filter there is no unfiled fallback and no folder matches.
        val filtered = derive(
            favorites,
            folderFilter = "missing",
            groupMode = FavoriteGroupMode.FOLDER,
            unfiledTitle = "Unused",
        )
        assertTrue(filtered.visibleIds.isEmpty())
        assertTrue(filtered.groups.isEmpty())
    }

    // ── Search results through real JNI ──────────────────────────────────────

    @Test
    fun searchResultsRestrictTheVisibleSetAndAreStillSortedByTheActiveSort() {
        val a = favorite("a", conversationId = "c1", conversationTitle = "Alpha", createdAt = 100, messageCreatedAt = 3_000, content = "fresh a")
        val b = favorite("b", conversationId = "c2", conversationTitle = "Bravo", createdAt = 200, messageCreatedAt = 1_000)
        val c = favorite("c", conversationId = "c3", conversationTitle = "Charlie", createdAt = 200, messageCreatedAt = 2_000)
        val favorites = listOf(a, b, c)
        // While a search is active the rendered entity pool is the search
        // payload (the old `vm.results ?: favorites`): give the "a" search row
        // a different content to prove mapped rows come from that pool. A result
        // id absent from favorites is ignored by Rust.
        val searchedA = a.copy(content = "search-row a", preview = "search-row a")
        val ghostResult = favorite("ghost", content = "not a favorite")
        val search = listOf(c, searchedA, ghostResult)

        val newest = derive(favorites, searchResults = search, sortMode = FavoriteSort.NEWEST)
        assertEquals(listOf("c", "a"), newest.visibleIds) // b is not a hit; ghost is ignored
        assertEquals(listOf("c3", "c1"), newest.groups.map { it.key })
        assertEquals("search-row a", newest.group("c1").items.single().content)
        assertEquals(listOf("c", "a"), newest.groups.flatMap { group -> group.items.map { it.id } })

        // Result order (c before a) does not decide: the visible set is sorted.
        assertEquals(listOf("a", "c"), derive(favorites, searchResults = search, sortMode = FavoriteSort.MESSAGE_NEWEST).visibleIds)
        assertEquals(listOf("a", "c"), derive(favorites, searchResults = search, sortMode = FavoriteSort.OLDEST).visibleIds)
        assertEquals(listOf("c", "a"), derive(favorites, searchResults = search, sortMode = FavoriteSort.MESSAGE_OLDEST).visibleIds)

        // An empty search-result payload means "no hits" (distinct from null).
        val emptyHits = derive(favorites, searchResults = emptyList())
        assertTrue(emptyHits.visibleIds.isEmpty())
        assertTrue(emptyHits.groups.isEmpty())

        // No search payload: every favorite is visible, sorted.
        val noSearch = derive(favorites, searchResults = null, sortMode = FavoriteSort.NEWEST)
        assertEquals(listOf("c", "b", "a"), noSearch.visibleIds)
        assertEquals(listOf("c3", "c2", "c1"), noSearch.groups.map { it.key })
    }

    @Test
    fun searchResultsComposeWithFolderFilterAndUnfiledFallback() {
        val a = favorite("a", createdAt = 400)
        val b = favorite("b", createdAt = 300)
        val c = favorite("c", createdAt = 200)
        val d = favorite("d", createdAt = 100) // unfiled: no memberships
        val favorites = listOf(a, b, c, d)
        val folders = listOf(folder("f1", "F1"), folder("f2", "F2"))
        val memberships = listOf(membership("a", "f1"), membership("b", "f1"), membership("c", "f2"))

        // Search [c, d, b, a] ∩ f1 = {b, a}, sorted NEWEST → a, b.
        val filtered = derive(
            favorites,
            searchResults = listOf(c, d, b, a),
            folders = folders,
            memberships = memberships,
            folderFilter = "f1",
            groupMode = FavoriteGroupMode.FOLDER,
        )
        assertEquals(listOf("a", "b"), filtered.visibleIds)
        assertEquals(listOf("f1"), filtered.groups.map { it.key })
        assertEquals(listOf("a", "b"), filtered.itemIds("f1"))

        // Search [c] (filed in f2), no filter: f1 is kept as an empty folder
        // group and no unfiled group appears because nothing visible is unfiled.
        val filedHit = derive(
            favorites,
            searchResults = listOf(c),
            folders = folders,
            memberships = memberships,
            groupMode = FavoriteGroupMode.FOLDER,
        )
        assertEquals(listOf("c"), filedHit.visibleIds)
        assertEquals(listOf("f1", "f2"), filedHit.groups.map { it.key })
        assertTrue(filedHit.group("f1").items.isEmpty())
        assertEquals(listOf("c"), filedHit.itemIds("f2"))

        // Search [d] (unfiled): empty folder groups stay before the trailing
        // unfiled group, which holds just the hit.
        val unfiledHit = derive(
            favorites,
            searchResults = listOf(d),
            folders = folders,
            memberships = memberships,
            groupMode = FavoriteGroupMode.FOLDER,
        )
        assertEquals(listOf("d"), unfiledHit.visibleIds)
        assertEquals(listOf("f1", "f2", "__unfiled__"), unfiledHit.groups.map { it.key })
        assertTrue(unfiledHit.group("f1").items.isEmpty())
        assertTrue(unfiledHit.group("f2").items.isEmpty())
        assertEquals(listOf("d"), unfiledHit.itemIds("__unfiled__"))

        // Search results that miss the selected folder: visible empty, that
        // existing folder's empty group stays, no unfiled.
        val miss = derive(
            favorites,
            searchResults = listOf(c, d),
            folders = folders,
            memberships = memberships,
            folderFilter = "f1",
            groupMode = FavoriteGroupMode.FOLDER,
        )
        assertTrue(miss.visibleIds.isEmpty())
        assertEquals(listOf("f1"), miss.groups.map { it.key })
        assertTrue(miss.group("f1").items.isEmpty())
    }

    // ── Enum ids ↔ Rust accepted ids, raw JNI failure contract ───────────────

    @Test
    fun everyGroupModeAndSortIdIsAcceptedByRustWithTheExpectedDerivation() {
        val favorites = listOf(
            favorite("a", conversationId = "c-a", conversationTitle = "Alpha", createdAt = 100, messageCreatedAt = 3_000),
            favorite("b", conversationId = "c-b", conversationTitle = "Bravo", createdAt = 200, messageCreatedAt = 1_000),
            favorite("c", conversationId = "c-c", conversationTitle = "Charlie", createdAt = 200, messageCreatedAt = 2_000),
        )
        val folders = listOf(folder("f1", "Work"))
        val memberships = listOf(membership("a", "f1"), membership("b", "f1"), membership("c", "f1"))
        val sortOrders = mapOf(
            FavoriteSort.NEWEST to listOf("c", "b", "a"),
            FavoriteSort.OLDEST to listOf("a", "b", "c"),
            FavoriteSort.MESSAGE_NEWEST to listOf("a", "c", "b"),
            FavoriteSort.MESSAGE_OLDEST to listOf("b", "c", "a"),
        )
        // The map above must cover every Kotlin enum entry: each `.id` goes
        // through the real JNI request and must be recognized by Rust (an
        // unknown id would fall back to NEWEST and fail the OLDEST assertion).
        assertEquals(FavoriteSort.entries.toSet(), sortOrders.keys)

        for ((sort, expected) in sortOrders) {
            val conversation = derive(favorites, folders = folders, memberships = memberships, groupMode = FavoriteGroupMode.CONVERSATION, sortMode = sort)
            assertEquals("visibleIds for $sort", expected, conversation.visibleIds)
            assertEquals("conversation group order for $sort", expected.map { "c-$it" }, conversation.groups.map { it.key })
            assertEquals("displayed order for $sort", expected, conversation.groups.flatMap { group -> group.items.map { it.id } })
            assertTrue(conversation.groups.all { it.folderId == null })

            val byFolder = derive(favorites, folders = folders, memberships = memberships, groupMode = FavoriteGroupMode.FOLDER, sortMode = sort)
            assertEquals("visibleIds for $sort", expected, byFolder.visibleIds)
            assertEquals(listOf("f1"), byFolder.groups.map { it.key })
            assertEquals("folder items for $sort", expected, byFolder.itemIds("f1"))
            assertTrue(byFolder.groups.all { it.folderId == "f1" })
        }

        // Every grouping enum id is accepted as well: CONVERSATION groups by
        // conversation, FOLDER by folder (no fallback in either direction).
        assertEquals(listOf("c-c", "c-b", "c-a"), derive(favorites, folders = folders, memberships = memberships, groupMode = FavoriteGroupMode.CONVERSATION).groups.map { it.key })
        assertEquals(listOf("f1"), derive(favorites, folders = folders, memberships = memberships, groupMode = FavoriteGroupMode.FOLDER).groups.map { it.key })
    }

    @Test
    fun rawJniRejectsInvalidRequestsWithNullAndAcceptsOmittedOptionalFields() {
        requireNative()
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            """{"favorites":[]}""",
            """{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST"}""",
        )) {
            assertNull("bad request $bad must yield null", NativeCore.favoritesView(bad))
        }

        // Both Option fields omitted: Rust treats them as no search / no filter.
        val minimal = """{"favorites":[{"favoriteId":"a","conversationId":"c-a","conversationTitle":"Alpha","createdAt":100,"messageCreatedAt":1000}],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"OLDEST","unfiledTitle":"未分类"}"""
        val json = NativeCore.favoritesView(minimal)
        assertNotNull(json)
        val dto = FavoritesViewJson.decodeFromString(FavoritesViewResponseDto.serializer(), json!!)
        assertEquals(listOf("c-a"), dto.groups.map { it.key })
        assertEquals("Alpha", dto.groups.single().title)
        assertNull(dto.groups.single().folderId)
        assertEquals(listOf("a"), dto.visibleIds)
    }
}
