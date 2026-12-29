package com.simplechat.app.ui.favorites

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM port of the former Rust `favorites_view`
 * suite (all 28 tests).
 *
 * Rust test names are kept as Kotlin test names so the translation can be
 * audited one-for-one. Requests are built as [FavoritesViewRequestDto] values
 * (mirroring Rust's `request(...)` helper) and run through the pure
 * [FavoritesViewMachine.derive]; the wire-shape tests lock the camelCase JSON
 * through [FavoritesViewJson] / [FavoritesViewMachine.parseRequest] /
 * [FavoritesViewMachine.encodeResponse].
 */
class FavoritesViewMachineTest {
    private fun fav(
        id: String,
        conversation: String,
        title: String,
        createdAt: Long,
        messageAt: Long,
    ) = FavoritesViewFavoriteDto(
        favoriteId = id,
        conversationId = conversation,
        conversationTitle = title,
        createdAt = createdAt,
        messageCreatedAt = messageAt,
    )

    private fun folder(id: String, name: String) = FavoritesViewFolderDto(id = id, name = name)

    private fun member(favoriteId: String, folderId: String) =
        FavoritesViewMembershipDto(favoriteId = favoriteId, folderId = folderId)

    private fun request(
        favorites: List<FavoritesViewFavoriteDto>,
        searchResultIds: List<String>? = null,
        folders: List<FavoritesViewFolderDto> = emptyList(),
        memberships: List<FavoritesViewMembershipDto> = emptyList(),
        folderFilter: String? = null,
        groupModeId: String = "CONVERSATION",
        sortModeId: String = "NEWEST",
        unfiledTitle: String = "未分类",
    ) = FavoritesViewRequestDto(
        favorites = favorites,
        searchResultIds = searchResultIds,
        folders = folders,
        memberships = memberships,
        folderFilter = folderFilter,
        groupModeId = groupModeId,
        sortModeId = sortModeId,
        unfiledTitle = unfiledTitle,
    )

    private fun conversation(
        favorites: List<FavoritesViewFavoriteDto>,
        sortModeId: String,
        searchResultIds: List<String>? = null,
    ) = request(
        favorites = favorites,
        searchResultIds = searchResultIds,
        sortModeId = sortModeId,
    )

    private fun folderRequest(
        favorites: List<FavoritesViewFavoriteDto>,
        folders: List<FavoritesViewFolderDto>,
        memberships: List<FavoritesViewMembershipDto>,
        folderFilter: String?,
        sortModeId: String,
    ) = request(
        favorites = favorites,
        folders = folders,
        memberships = memberships,
        folderFilter = folderFilter,
        groupModeId = "FOLDER",
        sortModeId = sortModeId,
    )

    private fun visible(response: FavoritesViewResponseDto): List<String> = response.visibleIds

    private fun keys(response: FavoritesViewResponseDto): List<String> = response.groups.map { it.key }

    private fun group(response: FavoritesViewResponseDto, key: String): FavoritesViewGroupDto =
        response.groups.firstOrNull { it.key == key }
            ?: error("missing group $key in ${keys(response)}")

    private fun items(response: FavoritesViewResponseDto, key: String): List<String> =
        group(response, key).itemIds

    /**
     * Four sort orders on three favorites (a, b, c):
     * a: createdAt 100, messageAt 3000; b: 200, 1000; c: 200, 2000.
     * NEWEST = [c, b, a], OLDEST = [a, b, c], MESSAGE_NEWEST = [a, c, b],
     * MESSAGE_OLDEST = [b, c, a]. Each lives in its own conversation.
     */
    private fun fourWayFavorites(): List<FavoritesViewFavoriteDto> = listOf(
        fav("a", "ca", "Alpha", 100, 3_000),
        fav("b", "cb", "Bravo", 200, 1_000),
        fav("c", "cc", "Charlie", 200, 2_000),
    )

    // ── Wire shape ───────────────────────────────────────────────────────────

    @Test
    fun request_and_response_wire_shapes_are_locked_camel_case() {
        val wireRequest = FavoritesViewRequestDto(
            favorites = listOf(fav("a", "c1", "Alpha", 100, 1_000)),
            searchResultIds = listOf("a", "ghost"),
            folders = listOf(folder("f1", "Folder 1")),
            memberships = listOf(member("a", "f1")),
            folderFilter = "f1",
            groupModeId = "FOLDER",
            sortModeId = "OLDEST",
            unfiledTitle = "未分类",
        )
        val requestJson = FavoritesViewJson.encodeToString(
            FavoritesViewRequestDto.serializer(),
            wireRequest,
        )
        assertEquals(
            """{"favorites":[{"favoriteId":"a","conversationId":"c1","conversationTitle":"Alpha","createdAt":100,"messageCreatedAt":1000}],"searchResultIds":["a","ghost"],"folders":[{"id":"f1","name":"Folder 1"}],"memberships":[{"favoriteId":"a","folderId":"f1"}],"folderFilter":"f1","groupModeId":"FOLDER","sortModeId":"OLDEST","unfiledTitle":"未分类"}""",
            requestJson,
        )
        assertEquals(wireRequest, FavoritesViewMachine.parseRequest(requestJson))

        val response = FavoritesViewMachine.derive(wireRequest)
        val responseJson = FavoritesViewMachine.encodeResponse(response)
        // `folderId` is always present (null for non-folder groups); `itemIds`
        // and `visibleIds` follow the declaration order.
        assertEquals(
            """{"groups":[{"key":"f1","title":"Folder 1","folderId":"f1","itemIds":["a"]}],"visibleIds":["a"]}""",
            responseJson,
        )
        assertEquals(response, FavoritesViewMachine.decodeResponse(responseJson))

        // An unfiled group serializes `"folderId":null` explicitly too.
        val unfiled = FavoritesViewMachine.derive(
            request(
                favorites = listOf(fav("a", "c1", "Alpha", 100, 1_000)),
                folders = listOf(folder("f1", "Folder 1")),
                groupModeId = "FOLDER",
                sortModeId = "NEWEST",
            ),
        )
        assertEquals(
            """{"groups":[{"key":"f1","title":"Folder 1","folderId":"f1","itemIds":[]},{"key":"__unfiled__","title":"未分类","folderId":null,"itemIds":["a"]}],"visibleIds":["a"]}""",
            FavoritesViewMachine.encodeResponse(unfiled),
        )
    }

    @Test
    fun optional_fields_may_be_omitted_and_unknown_fields_are_ignored() {
        // Only the two Option fields are optional; omit both and add a field
        // from a future version. Unknown fields are ignored.
        val parsed = checkNotNull(
            FavoritesViewMachine.parseRequest(
                """{"favorites":[{"favoriteId":"a","conversationId":"c1","conversationTitle":"Alpha","createdAt":1,"messageCreatedAt":2}],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U","futureField":{"x":1}}""",
            ),
        )
        assertNull(parsed.searchResultIds)
        assertNull(parsed.folderFilter)
        val derived = FavoritesViewMachine.derive(parsed)
        assertEquals(listOf("a"), visible(derived))
        assertEquals(listOf("c1"), keys(derived))
        assertEquals("Alpha", group(derived, "c1").title)

        // Explicit nulls decode to the same None values.
        val explicit = checkNotNull(
            FavoritesViewMachine.parseRequest(
                """{"favorites":[],"searchResultIds":null,"folders":[],"memberships":[],"folderFilter":null,"groupModeId":"FOLDER","sortModeId":"OLDEST","unfiledTitle":""}""",
            ),
        )
        assertNull(explicit.searchResultIds)
        assertNull(explicit.folderFilter)
    }

    @Test
    fun malformed_requests_are_rejected_by_serde() {
        // Missing required fields (everything except the two Options).
        val base = Json.parseToJsonElement(
            """{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}""",
        ) as JsonObject
        for (missing in listOf(
            "favorites",
            "folders",
            "memberships",
            "groupModeId",
            "sortModeId",
            "unfiledTitle",
        )) {
            val json = JsonObject(base - missing).toString()
            assertNull("missing $missing must be rejected: $json", FavoritesViewMachine.parseRequest(json))
        }

        // Wrong shapes / wrong field types.
        for (bad in listOf(
            "null",
            "[]",
            "not json",
            """{"favorites":{},"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}""",
            """{"favorites":[],"folders":[],"memberships":[],"groupModeId":1,"sortModeId":"NEWEST","unfiledTitle":"U"}""",
            """{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U","searchResultIds":"a"}""",
            """{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U","folderFilter":3}""",
            """{"favorites":[{"favoriteId":"a"}],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}""",
            """{"favorites":[{"favoriteId":"a","conversationId":"c1","conversationTitle":"T","createdAt":"1","messageCreatedAt":2}],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}""",
            """{"favorites":[{"favoriteId":"a","conversationId":"c1","conversationTitle":"T","createdAt":1,"messageCreatedAt":1.5}],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}""",
        )) {
            assertNull("bad request must be rejected: $bad", FavoritesViewMachine.parseRequest(bad))
        }
    }

    // ── Sorting: every mode, secondary key, id tie-break, stability ──────────

    @Test
    fun every_sort_mode_id_is_recognized_with_the_expected_order() {
        val favorites = fourWayFavorites()
        val expected = listOf(
            "NEWEST" to listOf("c", "b", "a"),
            "OLDEST" to listOf("a", "b", "c"),
            "MESSAGE_NEWEST" to listOf("a", "c", "b"),
            "MESSAGE_OLDEST" to listOf("b", "c", "a"),
        )
        for ((sortModeId, order) in expected) {
            val response = FavoritesViewMachine.derive(conversation(favorites, sortModeId))
            assertEquals("sort $sortModeId", order, visible(response))
            // Conversation groups appear in first-appearance order of the
            // sorted visible list and each holds its sorted items.
            assertEquals("sort $sortModeId", order.map { "c$it" }, keys(response))
            for (id in order) {
                assertEquals("sort $sortModeId", listOf(id), items(response, "c$id"))
            }
        }
    }

    @Test
    fun favorite_time_is_the_primary_key_and_message_time_breaks_its_ties() {
        // x and y share createdAt; x has the newer original message.
        val x = fav("x", "cx", "X", 500, 900)
        val y = fav("y", "cy", "Y", 500, 300)
        // p and q share messageCreatedAt; q has the newer favorite time.
        val p = fav("p", "cp", "P", 50, 700)
        val q = fav("q", "cq", "Q", 60, 700)
        val all = listOf(x, y, p, q)

        // NEWEST: [x, y, q, p].
        assertEquals(
            listOf("x", "y", "q", "p"),
            visible(FavoritesViewMachine.derive(conversation(all, "NEWEST"))),
        )
        // OLDEST: [p, q, y, x].
        assertEquals(
            listOf("p", "q", "y", "x"),
            visible(FavoritesViewMachine.derive(conversation(all, "OLDEST"))),
        )
        // MESSAGE_NEWEST: [x, q, p, y].
        assertEquals(
            listOf("x", "q", "p", "y"),
            visible(FavoritesViewMachine.derive(conversation(all, "MESSAGE_NEWEST"))),
        )
        // MESSAGE_OLDEST: [y, p, q, x].
        assertEquals(
            listOf("y", "p", "q", "x"),
            visible(FavoritesViewMachine.derive(conversation(all, "MESSAGE_OLDEST"))),
        )

        // The old FavoriteSortTest fixture: same favorited time, x has the
        // newer message. NEWEST puts x first; OLDEST puts y first.
        val sameTime = listOf(fav("x", "cx", "X", 500, 900), fav("y", "cy", "Y", 500, 300))
        assertEquals(
            listOf("x", "y"),
            visible(FavoritesViewMachine.derive(conversation(sameTime, "NEWEST"))),
        )
        assertEquals(
            listOf("y", "x"),
            visible(FavoritesViewMachine.derive(conversation(sameTime, "OLDEST"))),
        )
    }

    @Test
    fun id_is_the_final_tie_breaker_with_the_mode_direction() {
        // All times equal: NEWEST / MESSAGE_NEWEST order ids descending,
        // OLDEST / MESSAGE_OLDEST ascending, independent of input order.
        val forward = listOf(
            fav("a", "ca", "A", 1, 1),
            fav("b", "cb", "B", 1, 1),
            fav("c", "cc", "C", 1, 1),
        )
        val reversed = forward.reversed()
        for (items in listOf(forward, reversed)) {
            for ((sortModeId, expected) in listOf(
                "NEWEST" to listOf("c", "b", "a"),
                "OLDEST" to listOf("a", "b", "c"),
                "MESSAGE_NEWEST" to listOf("c", "b", "a"),
                "MESSAGE_OLDEST" to listOf("a", "b", "c"),
            )) {
                assertEquals(
                    "sort $sortModeId",
                    expected,
                    visible(FavoritesViewMachine.derive(conversation(items, sortModeId))),
                )
            }
        }

        // The old FavoriteSortTest `tied` fixture: both times equal and the
        // input order reversed does not change the output.
        val tied = listOf(fav("b", "cb", "B", 1, 1), fav("a", "ca", "A", 1, 1))
        val first = FavoritesViewMachine.derive(conversation(tied, "NEWEST"))
        val second = FavoritesViewMachine.derive(conversation(tied.reversed(), "NEWEST"))
        assertEquals(listOf("b", "a"), visible(first))
        assertEquals(visible(first), visible(second))
    }

    @Test
    fun id_tie_break_uses_utf16_code_unit_order_like_kotlin() {
        // U+E000 is a single UTF-16 unit 0xE000; U+1F600 is the surrogate pair
        // D83D DE00. Kotlin compares strings by UTF-16 unit, so U+E000 > 😀.
        val e000 = "\uE000"
        val emoji = "\uD83D\uDE00"
        val items = listOf(
            fav(e000, "ce", "BMP", 1, 1),
            fav(emoji, "cf", "Astral", 1, 1),
        )
        // Descending id: U+E000 first for NEWEST / MESSAGE_NEWEST.
        assertEquals(
            listOf(e000, emoji),
            visible(FavoritesViewMachine.derive(conversation(items, "NEWEST"))),
        )
        assertEquals(
            listOf(e000, emoji),
            visible(FavoritesViewMachine.derive(conversation(items, "MESSAGE_NEWEST"))),
        )
        // Ascending id: the surrogate pair sorts first for OLDEST / MESSAGE_OLDEST.
        assertEquals(
            listOf(emoji, e000),
            visible(FavoritesViewMachine.derive(conversation(items, "OLDEST"))),
        )
        assertEquals(
            listOf(emoji, e000),
            visible(FavoritesViewMachine.derive(conversation(items, "MESSAGE_OLDEST"))),
        )
    }

    @Test
    fun timestamps_are_compared_as_signed_integers() {
        val negatives = listOf(
            fav("newer", "c1", "Newer", -10, Long.MAX_VALUE),
            fav("oldest", "c2", "Oldest", Long.MIN_VALUE, Long.MIN_VALUE),
            fav("zero", "c3", "Zero", 0, -1),
        )
        assertEquals(
            listOf("zero", "newer", "oldest"),
            visible(FavoritesViewMachine.derive(conversation(negatives, "NEWEST"))),
        )
        assertEquals(
            listOf("oldest", "newer", "zero"),
            visible(FavoritesViewMachine.derive(conversation(negatives, "OLDEST"))),
        )
        assertEquals(
            listOf("newer", "zero", "oldest"),
            visible(FavoritesViewMachine.derive(conversation(negatives, "MESSAGE_NEWEST"))),
        )
        assertEquals(
            listOf("oldest", "zero", "newer"),
            visible(FavoritesViewMachine.derive(conversation(negatives, "MESSAGE_OLDEST"))),
        )
    }

    @Test
    fun full_key_ties_are_stable_and_duplicate_favorite_rows_are_kept() {
        // Duplicate favourite ids cannot come from Room (primary key), but the
        // old `sortedWith` was stable and kept both rows. The derivation does
        // the same: identical keys keep input order and both rows stay.
        val first = fav("dup", "c1", "First title", 10, 20)
        val second = fav("dup", "c1", "Second title", 10, 20)
        val forward = FavoritesViewMachine.derive(conversation(listOf(first, second), "NEWEST"))
        val backward = FavoritesViewMachine.derive(conversation(listOf(second, first), "NEWEST"))
        assertEquals(listOf("dup", "dup"), visible(forward))
        assertEquals(listOf("dup", "dup"), visible(backward))
        // One group, both rows, title from whichever row sorted first.
        assertEquals(listOf("c1"), keys(forward))
        assertEquals(listOf("dup", "dup"), items(forward, "c1"))
        assertEquals("First title", group(forward, "c1").title)
        assertEquals("Second title", group(backward, "c1").title)
    }

    // ── CONVERSATION groups ──────────────────────────────────────────────────

    @Test
    fun conversation_groups_follow_sorted_visible_order_and_first_appearance() {
        // a: c1 old; b: c2 newest; c: c1 newest; d: c2 older.
        val favorites = listOf(
            fav("a", "c1", "Old c1 title", 100, 1_000),
            fav("b", "c2", "Two", 400, 4_000),
            fav("c", "c1", "One changed", 300, 3_000),
            fav("d", "c2", "Two changed", 200, 2_000),
        )
        val response = FavoritesViewMachine.derive(conversation(favorites, "NEWEST"))
        // NEWEST visible: b(c2), c(c1), d(c2), a(c1).
        assertEquals(listOf("b", "c", "d", "a"), visible(response))
        // First appearance in the sorted list: c2 then c1.
        assertEquals(listOf("c2", "c1"), keys(response))
        assertEquals(listOf("b", "d"), items(response, "c2"))
        assertEquals(listOf("c", "a"), items(response, "c1"))
        assertEquals("Two", group(response, "c2").title)
        assertEquals("One changed", group(response, "c1").title)
        // Conversation groups never carry a folderId.
        assertTrue(response.groups.all { it.folderId == null })
        assertNull(group(response, "c2").folderId)
    }

    @Test
    fun conversation_group_title_comes_from_the_first_sorted_item_with_blank_fallback() {
        val favorites = listOf(
            // c1: the newest item has a non-blank title with padding — kept verbatim.
            fav("x", "c1", "  Spaced  ", 300, 3_000),
            fav("y", "c1", "Other title", 100, 1_000),
            // c2: the newest item's title is blank → "", even though the older
            // item has a real title.
            fav("z", "c2", "   ", 200, 2_000),
            fav("w", "c2", "Not used", 50, 500),
            // c3: a non-breaking space is blank for Kotlin `isNotBlank`, too.
            fav("n", "c3", "\u00A0", 150, 1_500),
        )
        val response = FavoritesViewMachine.derive(conversation(favorites, "NEWEST"))
        assertEquals(listOf("x", "z", "n", "y", "w"), visible(response))
        assertEquals(listOf("c1", "c2", "c3"), keys(response))
        assertEquals("  Spaced  ", group(response, "c1").title)
        assertEquals("", group(response, "c2").title)
        assertEquals("", group(response, "c3").title)
        // Item order and membership are unaffected by the title fallback.
        assertEquals(listOf("z", "w"), items(response, "c2"))
        // A conversation whose title is already empty stays "".
        val emptyTitle = FavoritesViewMachine.derive(
            conversation(listOf(fav("e", "c4", "", 1, 1)), "NEWEST"),
        )
        assertEquals("", group(emptyTitle, "c4").title)
        // Non-ASCII conversation ids and titles pass through unchanged.
        val unicode = FavoritesViewMachine.derive(
            conversation(listOf(fav("u", "会话-🎉", " 标题 🎉 ", 1, 1)), "NEWEST"),
        )
        assertEquals(listOf("会话-🎉"), keys(unicode))
        assertEquals(" 标题 🎉 ", group(unicode, "会话-🎉").title)
    }

    @Test
    fun conversation_title_blank_test_matches_kotlin_whitespace_for_control_characters() {
        // Kotlin's `isBlank` = `Character.isWhitespace || Character.isSpaceChar`:
        // U+0085 (NEXT LINE) is NOT whitespace for Kotlin, while U+001C..U+001F
        // are. The title fallback must follow Kotlin, not a trim().
        val favorites = listOf(
            fav("nel", "c1", "\u0085", 200, 2_000),
            fav("fs", "c2", "\u001C", 100, 1_000),
            fav("fs-space", "c3", "\u001C  ", 50, 500),
        )
        val response = FavoritesViewMachine.derive(conversation(favorites, "NEWEST"))
        assertEquals(
            "NEXT LINE is not blank for Kotlin isNotBlank",
            "\u0085",
            group(response, "c1").title,
        )
        assertEquals("U+001C is blank for Kotlin", "", group(response, "c2").title)
        assertEquals("U+001C plus spaces is blank for Kotlin", "", group(response, "c3").title)
    }

    // ── FOLDER groups ────────────────────────────────────────────────────────

    @Test
    fun folder_mode_lists_every_folder_in_order_including_empty_ones_and_unfiled_last() {
        val favorites = listOf(
            fav("a", "c1", "A", 400, 4_000),
            fav("b", "c2", "B", 300, 3_000),
            fav("c", "c3", "C", 200, 2_000),
            fav("d", "c4", "D", 100, 1_000),
        )
        val folders = listOf(
            folder("f2", "Second"),
            folder("f3", "Empty"),
            folder("f1", "First"),
        )
        val memberships = listOf(
            member("a", "f1"),
            member("b", "f2"),
            member("b", "f1"),
            // c has no memberships at all.
            // d only belongs to a folder that no longer exists.
            member("d", "ghost"),
            // Membership rows for unknown favorites are harmless.
            member("missing-favorite", "f1"),
        )
        val response = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, null, "NEWEST"),
        )
        assertEquals(listOf("a", "b", "c", "d"), visible(response))
        // Folders in request order, the empty folder kept, unfiled last.
        assertEquals(listOf("f2", "f3", "f1", "__unfiled__"), keys(response))
        assertEquals(listOf("b"), items(response, "f2"))
        assertEquals(emptyList<String>(), items(response, "f3"))
        assertEquals(listOf("a", "b"), items(response, "f1"))
        assertEquals(listOf("c", "d"), items(response, "__unfiled__"))

        // Titles: folder names verbatim; unfiled title from the request.
        assertEquals("Second", group(response, "f2").title)
        assertEquals("Empty", group(response, "f3").title)
        assertEquals("First", group(response, "f1").title)
        assertEquals("未分类", group(response, "__unfiled__").title)

        // folderId: Some(folder id) for folder groups, None for unfiled.
        assertEquals("f2", group(response, "f2").folderId)
        assertEquals("f3", group(response, "f3").folderId)
        assertEquals("f1", group(response, "f1").folderId)
        assertNull(group(response, "__unfiled__").folderId)
    }

    @Test
    fun folder_group_items_follow_sorted_visible_order_not_folders_or_membership_order() {
        // Visible NEWEST order is b(400), c(300), a(100); folder f1 contains
        // a (membership listed first) and b, listed here as [a, b] in
        // membership order — the group must still read [b, a].
        val favorites = listOf(
            fav("a", "c1", "A", 100, 1_000),
            fav("b", "c2", "B", 400, 4_000),
            fav("c", "c3", "C", 300, 3_000),
        )
        val folders = listOf(folder("f1", "F1"), folder("f2", "F2"))
        val memberships = listOf(
            member("a", "f1"),
            member("c", "f1"),
            member("b", "f1"),
            member("b", "f2"),
            member("a", "f2"),
        )
        val newest = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, null, "NEWEST"),
        )
        assertEquals(listOf("b", "c", "a"), visible(newest))
        assertEquals(listOf("b", "c", "a"), items(newest, "f1"))
        assertEquals(listOf("b", "a"), items(newest, "f2"))
        // No unfiled group here: every visible favorite is filed.
        assertEquals(listOf("f1", "f2"), keys(newest))

        // The same membership data under OLDEST reverses the item order.
        val oldest = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, null, "OLDEST"),
        )
        assertEquals(listOf("a", "c", "b"), visible(oldest))
        assertEquals(listOf("a", "c", "b"), items(oldest, "f1"))
        assertEquals(listOf("a", "b"), items(oldest, "f2"))
    }

    @Test
    fun a_favorite_in_several_folders_appears_in_each_once_even_with_duplicate_memberships() {
        val favorites = listOf(
            fav("a", "c1", "A", 300, 3_000),
            fav("b", "c2", "B", 200, 2_000),
        )
        val folders = listOf(folder("f1", "F1"), folder("f2", "F2"))
        val memberships = listOf(
            member("a", "f1"),
            member("a", "f1"), // duplicate membership row
            member("a", "f2"),
            member("a", "f1"), // and again
            member("b", "f1"),
            member("b", "f1"),
        )
        val response = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, null, "NEWEST"),
        )
        assertEquals(listOf("a", "b"), visible(response))
        assertEquals(listOf("a", "b"), items(response, "f1"))
        assertEquals(listOf("a"), items(response, "f2"))
        // Everything is filed in an existing folder → no unfiled group.
        assertEquals(listOf("f1", "f2"), keys(response))
    }

    @Test
    fun folder_filter_keeps_only_that_folder_and_never_appends_unfiled() {
        val favorites = listOf(
            fav("a", "c1", "A", 400, 4_000),
            fav("b", "c2", "B", 300, 3_000),
            fav("c", "c3", "C", 200, 2_000),
            fav("d", "c4", "D", 100, 1_000),
        )
        val folders = listOf(
            folder("f2", "Second"),
            folder("f3", "Empty"),
            folder("f1", "First"),
        )
        val memberships = listOf(
            member("a", "f1"),
            member("b", "f2"),
            member("b", "f1"),
            member("d", "ghost"),
        )
        fun make(filter: String) = folderRequest(favorites, folders, memberships, filter, "NEWEST")

        val f1 = FavoritesViewMachine.derive(make("f1"))
        assertEquals(listOf("a", "b"), visible(f1))
        assertEquals(listOf("f1"), keys(f1))
        assertEquals(listOf("a", "b"), items(f1, "f1"))
        assertEquals("f1", group(f1, "f1").folderId)

        val f2 = FavoritesViewMachine.derive(make("f2"))
        assertEquals(listOf("b"), visible(f2))
        assertEquals(listOf("f2"), keys(f2))
        assertEquals(listOf("b"), items(f2, "f2"))

        // An existing but empty folder still appears as an empty group; the
        // visible set is empty (the old page showed its folder-empty state).
        val f3 = FavoritesViewMachine.derive(make("f3"))
        assertEquals(emptyList<String>(), visible(f3))
        assertEquals(listOf("f3"), keys(f3))
        assertEquals(emptyList<String>(), items(f3, "f3"))

        // Selecting an existing folder excludes every unfiled favorite (c has
        // no memberships; d only belongs to a missing folder) even though the
        // unfiled fallback is non-empty in the unfiltered view.
        val unfiltered = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, null, "NEWEST"),
        )
        assertEquals(listOf("c", "d"), items(unfiltered, "__unfiled__"))
        assertFalse("__unfiled__" in keys(f1))
        assertFalse("__unfiled__" in keys(f2))
        assertFalse("__unfiled__" in keys(f3))
    }

    @Test
    fun missing_folder_filter_keeps_matching_memberships_but_emits_no_folder_groups() {
        // The filter names a folder absent from `folders`, but memberships with
        // that literal id still exist (imported / hand-edited database).
        val favorites = listOf(
            fav("a", "c1", "A", 300, 3_000),
            fav("b", "c2", "B", 200, 2_000),
        )
        val folders = listOf(folder("f1", "First"))
        val memberships = listOf(member("a", "ghost"), member("b", "f1"))

        val folderMode = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, "ghost", "NEWEST"),
        )
        // visible filter matches the literal membership id, so a stays visible,
        // but no folder group can be built and unfiled is suppressed under a
        // filter: groups is empty while visibleIds is not.
        assertEquals(listOf("a"), visible(folderMode))
        assertEquals(emptyList<String>(), keys(folderMode))

        // The same request in CONVERSATION mode still groups the visible item.
        val conversationMode = FavoritesViewMachine.derive(
            request(
                favorites = favorites,
                folders = folders,
                memberships = memberships,
                folderFilter = "ghost",
                groupModeId = "CONVERSATION",
                sortModeId = "NEWEST",
            ),
        )
        assertEquals(listOf("a"), visible(conversationMode))
        assertEquals(listOf("c1"), keys(conversationMode))
        assertEquals(listOf("a"), items(conversationMode, "c1"))
        assertEquals("A", group(conversationMode, "c1").title)

        // If no membership carries the missing id either, nothing is visible
        // and the old page showed its folder-empty state.
        val nothing = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, "ghost-2", "NEWEST"),
        )
        assertEquals(emptyList<String>(), visible(nothing))
        assertEquals(emptyList<String>(), keys(nothing))
    }

    @Test
    fun folder_filter_is_matched_verbatim_without_trimming_or_blank_normalization() {
        // `FavoritesUiState` normalizes blank filters to None before they reach
        // this request; the pure derivation itself compares the id literally,
        // exactly like the old `it.folderId == filter`.
        val favorites = listOf(
            fav("a", "ca", "A", 300, 3_000),
            fav("b", "cb", "B", 200, 2_000),
            fav("c", "cc", "C", 100, 1_000),
        )
        val folders = listOf(
            folder("f1", "F1"),
            folder(" f1 ", "Padded"),
            folder("", "Blank id"),
        )
        val memberships = listOf(member("a", "f1"), member("b", " f1 "), member("c", ""))

        val spaced = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, " f1 ", "NEWEST"),
        )
        assertEquals(listOf("b"), visible(spaced))
        assertEquals(listOf(" f1 "), keys(spaced))
        assertEquals(listOf("b"), items(spaced, " f1 "))

        val upper = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, "F1", "NEWEST"),
        )
        assertEquals(emptyList<String>(), visible(upper))
        assertEquals(emptyList<String>(), keys(upper))

        // A literal empty-string filter would match only memberships stored
        // with an empty folder id (never sent by the normalized UI state).
        val blank = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, "", "NEWEST"),
        )
        assertEquals(listOf("c"), visible(blank))
        assertEquals(listOf(""), keys(blank))
        assertEquals(listOf("c"), items(blank, ""))
    }

    @Test
    fun folder_mode_with_no_folders_puts_every_visible_favorite_in_unfiled() {
        val favorites = listOf(
            fav("a", "c1", "A", 200, 2_000),
            fav("b", "c2", "B", 100, 1_000),
        )
        val unfiltered = FavoritesViewMachine.derive(
            folderRequest(favorites, emptyList(), listOf(member("a", "ghost")), null, "NEWEST"),
        )
        assertEquals(listOf("a", "b"), visible(unfiltered))
        assertEquals(listOf("__unfiled__"), keys(unfiltered))
        assertEquals(listOf("a", "b"), items(unfiltered, "__unfiled__"))
        assertEquals("未分类", group(unfiltered, "__unfiled__").title)
        assertNull(group(unfiltered, "__unfiled__").folderId)

        // With a filter there are no folder groups and no unfiled fallback.
        val filtered = FavoritesViewMachine.derive(
            folderRequest(favorites, emptyList(), listOf(member("a", "ghost")), "ghost", "NEWEST"),
        )
        assertEquals(listOf("a"), visible(filtered))
        assertEquals(emptyList<String>(), keys(filtered))

        // No favorites at all → no unfiled group either.
        val empty = FavoritesViewMachine.derive(
            folderRequest(emptyList(), emptyList(), emptyList(), null, "NEWEST"),
        )
        assertEquals(emptyList<String>(), keys(empty))
        assertEquals(emptyList<String>(), visible(empty))
    }

    @Test
    fun duplicate_folder_entries_still_produce_one_group_per_entry_and_titles_are_verbatim() {
        // The old `.map` over `folders` produced a group for every entry, even
        // with a repeated id; titles were `folder.name` without a blank
        // fallback (the UI applies its own `ifBlank` when rendering).
        val favorites = listOf(fav("a", "c1", "A", 1, 1))
        val folders = listOf(
            folder("f1", "First name"),
            folder("f1", "Second name"),
            folder("blank", "   "),
        )
        val memberships = listOf(member("a", "f1"))
        val response = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, null, "NEWEST"),
        )
        assertEquals(listOf("f1", "f1", "blank"), keys(response))
        assertEquals(3, response.groups.size)
        assertEquals("First name", response.groups[0].title)
        assertEquals("f1", response.groups[0].folderId)
        assertEquals(listOf("a"), items(response, "f1"))
        assertEquals("Second name", response.groups[1].title)
        assertEquals("f1", response.groups[1].folderId)
        assertEquals(listOf("a"), response.groups[1].itemIds)
        assertEquals("   ", response.groups[2].title)
        assertEquals(emptyList<String>(), response.groups[2].itemIds)
        // `a` is filed in f1, so it is not unfiled even though "blank" is empty.
        assertFalse("__unfiled__" in keys(response))
    }

    @Test
    fun unfiled_title_is_passed_through_verbatim_and_only_rendered_when_unfiled_is_non_empty() {
        val favorites = listOf(fav("a", "c1", "A", 1, 1))
        val withUnfiled = request(
            favorites = favorites,
            folders = listOf(folder("f1", "F1")),
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
            unfiledTitle = "  Uncategorised  ",
        )
        val response = FavoritesViewMachine.derive(withUnfiled)
        assertEquals(listOf("f1", "__unfiled__"), keys(response))
        assertEquals("  Uncategorised  ", group(response, "__unfiled__").title)

        // An empty title is kept as "" (the UI decides what to display).
        val emptyTitle = request(
            favorites = favorites,
            folders = listOf(folder("f1", "F1")),
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
            unfiledTitle = "",
        )
        assertEquals("", group(FavoritesViewMachine.derive(emptyTitle), "__unfiled__").title)

        // No unfiled items → the unfiled title is never rendered as a group.
        val noUnfiled = request(
            favorites = favorites,
            folders = listOf(folder("f1", "F1")),
            memberships = listOf(member("a", "f1")),
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
            unfiledTitle = "Unused title",
        )
        assertEquals(listOf("f1"), keys(FavoritesViewMachine.derive(noUnfiled)))
        // CONVERSATION mode ignores the unfiled title entirely.
        val conversationMode = request(
            favorites = listOf(fav("a", "c1", "A", 1, 1)),
            folders = listOf(folder("f1", "F1")),
            groupModeId = "CONVERSATION",
            sortModeId = "NEWEST",
            unfiledTitle = "Unused title",
        )
        val conversationResponse = FavoritesViewMachine.derive(conversationMode)
        assertEquals(listOf("c1"), keys(conversationResponse))
        assertFalse("__unfiled__" in keys(conversationResponse))
    }

    // ── Search results ───────────────────────────────────────────────────────

    @Test
    fun search_results_restrict_and_order_the_visible_set_before_sorting() {
        val favorites = fourWayFavorites()
        // Results order [a, c, ghost]: ghost is ignored; the surviving a and c
        // are still sorted by the active sort, never by result order.
        val search = listOf("a", "c", "ghost")
        val newest = FavoritesViewMachine.derive(conversation(favorites, "NEWEST", search))
        assertEquals(listOf("c", "a"), visible(newest))
        assertEquals(listOf("cc", "ca"), keys(newest))

        val oldest = FavoritesViewMachine.derive(conversation(favorites, "OLDEST", search))
        assertEquals(listOf("a", "c"), visible(oldest))
        assertEquals(listOf("ca", "cc"), keys(oldest))

        // Result order alone does not decide: MESSAGE_NEWEST puts a(3000)
        // before c(2000), MESSAGE_OLDEST the other way around.
        assertEquals(
            listOf("a", "c"),
            visible(FavoritesViewMachine.derive(conversation(favorites, "MESSAGE_NEWEST", listOf("c", "a")))),
        )
        assertEquals(
            listOf("c", "a"),
            visible(FavoritesViewMachine.derive(conversation(favorites, "MESSAGE_OLDEST", listOf("c", "a")))),
        )

        // A result id that is not a favorite is simply skipped.
        val allMissing = FavoritesViewMachine.derive(
            conversation(favorites, "NEWEST", listOf("ghost-1", "ghost-2")),
        )
        assertEquals(emptyList<String>(), visible(allMissing))
        assertEquals(emptyList<String>(), keys(allMissing))

        // `Some([])` means "search returned nothing", distinct from `None`.
        val emptyResults = FavoritesViewMachine.derive(
            conversation(favorites, "NEWEST", emptyList()),
        )
        assertEquals(emptyList<String>(), visible(emptyResults))
        assertEquals(emptyList<String>(), keys(emptyResults))

        // `None` means "no search": every favorite is visible, sorted.
        val all = FavoritesViewMachine.derive(conversation(favorites, "NEWEST", null))
        assertEquals(listOf("c", "b", "a"), visible(all))
        assertEquals(listOf("cc", "cb", "ca"), keys(all))
    }

    @Test
    fun duplicate_search_result_ids_keep_the_duplicate_in_result_order() {
        // The old `vm.results` list was used as-is: if it somehow contained the
        // same favorite twice, the visible list and groups had it twice. The
        // id-based request preserves that by keeping every resolvable result id.
        val favorites = listOf(
            fav("a", "c1", "A", 100, 1_000),
            fav("b", "c2", "B", 200, 2_000),
        )
        val response = FavoritesViewMachine.derive(
            conversation(favorites, "NEWEST", listOf("a", "a", "b")),
        )
        assertEquals(listOf("b", "a", "a"), visible(response))
        assertEquals(listOf("c2", "c1"), keys(response))
        assertEquals(listOf("a", "a"), items(response, "c1"))
    }

    @Test
    fun search_results_combine_with_the_folder_filter_and_unfiled_fallback() {
        val favorites = listOf(
            fav("a", "c1", "A", 400, 4_000),
            fav("b", "c2", "B", 300, 3_000),
            fav("c", "c3", "C", 200, 2_000),
            fav("d", "c4", "D", 100, 1_000),
        )
        val folders = listOf(folder("f1", "F1"), folder("f2", "F2"))
        val memberships = listOf(
            member("a", "f1"),
            member("b", "f1"),
            member("c", "f2"),
            // d is unfiled.
        )

        // Search results [c, d, b, a] ∩ folder f1 = {b, a}; sorted NEWEST → a, b.
        val filtered = request(
            favorites = favorites,
            searchResultIds = listOf("c", "d", "b", "a"),
            folders = folders,
            memberships = memberships,
            folderFilter = "f1",
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
        )
        val response = FavoritesViewMachine.derive(filtered)
        assertEquals(listOf("a", "b"), visible(response))
        assertEquals(listOf("f1"), keys(response))
        assertEquals(listOf("a", "b"), items(response, "f1"))

        // Search results [c] (filed in f2) with no folder filter: only f2 holds
        // c; f1 is still kept as an empty folder group and there is no unfiled
        // group because nothing visible is unfiled.
        val unfiledSearch = request(
            favorites = favorites,
            searchResultIds = listOf("c"),
            folders = folders,
            memberships = memberships,
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
        )
        val unfiledSearchResponse = FavoritesViewMachine.derive(unfiledSearch)
        assertEquals(listOf("c"), visible(unfiledSearchResponse))
        assertEquals(listOf("f1", "f2"), keys(unfiledSearchResponse))
        assertEquals(emptyList<String>(), items(unfiledSearchResponse, "f1"))
        assertEquals(listOf("c"), items(unfiledSearchResponse, "f2"))

        // Search results [d] (unfiled) → only the unfiled group is non-empty;
        // empty folder groups are still present before it.
        val onlyUnfiled = request(
            favorites = favorites,
            searchResultIds = listOf("d"),
            folders = folders,
            memberships = memberships,
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
        )
        val onlyUnfiledResponse = FavoritesViewMachine.derive(onlyUnfiled)
        assertEquals(listOf("d"), visible(onlyUnfiledResponse))
        assertEquals(listOf("f1", "f2", "__unfiled__"), keys(onlyUnfiledResponse))
        assertEquals(listOf("d"), items(onlyUnfiledResponse, "__unfiled__"))

        // Search results that miss the selected folder: visible is empty, the
        // existing folder group stays as an empty group, no unfiled.
        val noMatch = request(
            favorites = favorites,
            searchResultIds = listOf("c", "d"),
            folders = folders,
            memberships = memberships,
            folderFilter = "f1",
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
        )
        val noMatchResponse = FavoritesViewMachine.derive(noMatch)
        assertEquals(emptyList<String>(), visible(noMatchResponse))
        assertEquals(listOf("f1"), keys(noMatchResponse))
        assertEquals(emptyList<String>(), items(noMatchResponse, "f1"))
    }

    // ── Mode / sort id handling ──────────────────────────────────────────────

    @Test
    fun unknown_group_and_sort_ids_fall_back_to_the_kotlin_from_id_defaults() {
        val favorites = listOf(
            fav("a", "c1", "A", 100, 3_000),
            fav("b", "c2", "B", 200, 1_000),
        )
        val folders = listOf(folder("f1", "F1"))
        val memberships = listOf(member("a", "f1"), member("b", "f1"))

        // Every invalid group id is treated as CONVERSATION (group keys are
        // conversation ids, folderId is null), never as FOLDER and never an error.
        for (groupId in listOf(
            "", "   ", "folder", "Folder", "FOLDER ", " FOLDER", "UNKNOWN", "NEWEST",
        )) {
            val response = FavoritesViewMachine.derive(
                request(
                    favorites = favorites,
                    folders = folders,
                    memberships = memberships,
                    groupModeId = groupId,
                    sortModeId = "NEWEST",
                ),
            )
            assertEquals("group id $groupId", listOf("c2", "c1"), keys(response))
            assertTrue(response.groups.all { it.folderId == null })
            assertEquals("group id $groupId", listOf("b", "a"), visible(response))
        }

        // Every invalid sort id is treated as NEWEST: b (newer createdAt) first.
        for (sortId in listOf(
            "", "   ", "newest", "Oldest", "NEWEST ", " NEWEST", "MESSAGE_NEW", "RELEVANCE", "FOLDER",
        )) {
            val response = FavoritesViewMachine.derive(
                request(
                    favorites = favorites,
                    folders = folders,
                    memberships = memberships,
                    groupModeId = "CONVERSATION",
                    sortModeId = sortId,
                ),
            )
            assertEquals("sort id $sortId", listOf("b", "a"), visible(response))
        }

        // Both valid ids are still honoured.
        val bothValid = FavoritesViewMachine.derive(
            request(
                favorites = favorites,
                folders = folders,
                memberships = memberships,
                groupModeId = "FOLDER",
                sortModeId = "OLDEST",
            ),
        )
        assertEquals(listOf("f1"), keys(bothValid))
        assertEquals(listOf("a", "b"), items(bothValid, "f1"))
        assertEquals(listOf("a", "b"), visible(bothValid))
    }

    // ── Empty / boundary inputs ──────────────────────────────────────────────

    @Test
    fun empty_inputs_yield_no_groups_and_no_visible_ids_in_both_modes() {
        for (groupModeId in listOf("CONVERSATION", "FOLDER")) {
            for (searchResultIds in listOf<List<String>?>(null, emptyList(), listOf("ghost"))) {
                val response = FavoritesViewMachine.derive(
                    request(
                        favorites = emptyList(),
                        searchResultIds = searchResultIds,
                        folders = listOf(folder("f1", "Empty folder")),
                        groupModeId = groupModeId,
                        sortModeId = "NEWEST",
                    ),
                )
                // FOLDER mode with a folder still yields the folder's empty
                // group; CONVERSATION mode yields nothing.
                if (groupModeId == "FOLDER") {
                    assertEquals(listOf("f1"), keys(response))
                    assertEquals(emptyList<String>(), items(response, "f1"))
                } else {
                    assertEquals(emptyList<String>(), keys(response))
                }
                assertEquals(emptyList<String>(), visible(response))
            }
        }
    }

    @Test
    fun every_folder_is_empty_when_only_memberships_of_unknown_favorites_exist() {
        val favorites = listOf(fav("a", "c1", "A", 1, 1))
        val folders = listOf(folder("f1", "F1"), folder("f2", "F2"))
        // These memberships name a favorite that is not in `favorites`; they
        // must not file `a` anywhere.
        val memberships = listOf(member("ghost", "f1"), member("ghost", "f2"))
        val response = FavoritesViewMachine.derive(
            folderRequest(favorites, folders, memberships, null, "NEWEST"),
        )
        assertEquals(listOf("f1", "f2", "__unfiled__"), keys(response))
        assertEquals(emptyList<String>(), items(response, "f1"))
        assertEquals(emptyList<String>(), items(response, "f2"))
        assertEquals(listOf("a"), items(response, "__unfiled__"))
    }

    @Test
    fun mixed_larger_scenario_keeps_sort_group_and_filter_consistent() {
        // End-to-end-ish fixture mixing search results, a missing result id,
        // duplicate memberships, a dangling membership, an empty folder and an
        // unfiled favorite under folder mode.
        val favorites = listOf(
            fav("a", "c1", "Alpha", 100, 5_000),
            fav("b", "c2", "", 300, 2_000),
            fav("c", "c1", "Alpha", 200, 4_000),
            fav("d", "c3", "Delta", 400, 1_000),
            fav("e", "c4", "Echo", 250, 3_000),
        )
        val folders = listOf(
            folder("f1", "Work"),
            folder("f2", "Empty"),
            folder("f3", "Home"),
        )
        val memberships = listOf(
            member("a", "f1"),
            member("a", "f1"),
            member("a", "f3"),
            member("c", "f1"),
            member("c", "ghost"),
            member("d", "f3"),
            // b and e have no memberships at all.
        )
        // Search results are [e, ghost, d, a, c] (b is not a hit).
        val search = listOf("e", "ghost", "d", "a", "c")

        // NEWEST among hits: d(400), e(250), c(200), a(100).
        val all = request(
            favorites = favorites,
            searchResultIds = search,
            folders = folders,
            memberships = memberships,
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
        )
        val response = FavoritesViewMachine.derive(all)
        assertEquals(listOf("d", "e", "c", "a"), visible(response))
        assertEquals(listOf("f1", "f2", "f3", "__unfiled__"), keys(response))
        assertEquals(listOf("c", "a"), items(response, "f1"))
        assertEquals(emptyList<String>(), items(response, "f2"))
        assertEquals(listOf("d", "a"), items(response, "f3"))
        assertEquals(listOf("e"), items(response, "__unfiled__"))

        // Same search in CONVERSATION mode, MESSAGE_NEWEST: a(5000), c(4000),
        // e(3000), d(1000). c1's first (sorted) item is a → title "Alpha";
        // c4 (e) → "Echo"; c3 (d) → "Delta".
        val conversationResponse = FavoritesViewMachine.derive(
            request(
                favorites = favorites,
                searchResultIds = search,
                folders = folders,
                memberships = memberships,
                groupModeId = "CONVERSATION",
                sortModeId = "MESSAGE_NEWEST",
            ),
        )
        assertEquals(listOf("a", "c", "e", "d"), visible(conversationResponse))
        assertEquals(listOf("c1", "c4", "c3"), keys(conversationResponse))
        assertEquals(listOf("a", "c"), items(conversationResponse, "c1"))
        assertEquals(listOf("e"), items(conversationResponse, "c4"))
        assertEquals(listOf("d"), items(conversationResponse, "c3"))
        assertEquals("Alpha", group(conversationResponse, "c1").title)

        // And with a folder filter f3: only d (f3) and a (f3) remain visible,
        // sorted NEWEST → d, a; only f3's group is listed; no unfiled.
        val filtered = request(
            favorites = favorites,
            searchResultIds = search,
            folders = folders,
            memberships = memberships,
            folderFilter = "f3",
            groupModeId = "FOLDER",
            sortModeId = "NEWEST",
        )
        val response2 = FavoritesViewMachine.derive(filtered)
        assertEquals(listOf("d", "a"), visible(response2))
        assertEquals(listOf("f3"), keys(response2))
        assertEquals(listOf("d", "a"), items(response2, "f3"))
    }
}
