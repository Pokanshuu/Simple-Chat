package com.simplechat.app.ui.favorites

/**
 * Pure favorites-page view derivation (formerly `chat_ui::favorites_view`).
 *
 * `visible` = (search results or all favorites) → folder filter → sort, then
 * grouped by conversation or by folder plus the conditional `__unfiled__`
 * fallback. Sorting happens **before** grouping, so group order and item order
 * both follow the active sort. No state, no Compose, no Android, no native
 * library: [derive] is a total pure function of its request.
 *
 * The `FavoritesViewRequestDto` / `FavoritesViewResponseDto` wire DTOs live in
 * `FavoritesView.kt`; this file keeps the strict request parser, the
 * derivation and the response codec that the old stateless JNI call used.
 */
internal object FavoritesViewMachine {
    /** Group key of the trailing "unfiled" group in `FOLDER` mode. */
    const val UNFILED_GROUP_KEY: String = "__unfiled__"

    private const val GROUP_FOLDER = "FOLDER"
    private const val SORT_OLDEST = "OLDEST"
    private const val SORT_MESSAGE_NEWEST = "MESSAGE_NEWEST"
    private const val SORT_MESSAGE_OLDEST = "MESSAGE_OLDEST"

    private fun isFolderMode(groupModeId: String): Boolean = groupModeId == GROUP_FOLDER

    /** Comparator matching the former three-key sort; stable via [sortedWith]. */
    private fun comparatorFor(sortModeId: String): Comparator<FavoritesViewFavoriteDto> = when (sortModeId) {
        SORT_OLDEST -> compareBy<FavoritesViewFavoriteDto> { it.createdAt }
            .thenBy { it.messageCreatedAt }
            .thenBy { it.favoriteId }

        SORT_MESSAGE_NEWEST -> compareByDescending<FavoritesViewFavoriteDto> { it.messageCreatedAt }
            .thenByDescending { it.createdAt }
            .thenByDescending { it.favoriteId }

        SORT_MESSAGE_OLDEST -> compareBy<FavoritesViewFavoriteDto> { it.messageCreatedAt }
            .thenBy { it.createdAt }
            .thenBy { it.favoriteId }

        // NEWEST and every unknown id fall back to the Kotlin `FavoriteSort.fromId` default.
        else -> compareByDescending<FavoritesViewFavoriteDto> { it.createdAt }
            .thenByDescending { it.messageCreatedAt }
            .thenByDescending { it.favoriteId }
    }

    /**
     * Derives the view from [request]. Total over every request value: unknown
     * group/sort ids fall back to the `fromId` defaults rather than failing.
     */
    fun derive(request: FavoritesViewRequestDto): FavoritesViewResponseDto {
        // Group memberships by favorite id. Duplicate rows stay duplicates, but
        // every caller only asks "any" / "none", so they cannot change output.
        val membershipsByFavorite: Map<String, List<String>> = request.memberships
            .groupBy({ it.favoriteId }, { it.folderId })

        fun hasMembership(favoriteId: String, folderId: String): Boolean =
            membershipsByFavorite[favoriteId].orEmpty().any { it == folderId }

        // 1. `(vm.results ?: favorites)` before the local folder filter.
        val baseVisible: List<FavoritesViewFavoriteDto> = when (val ids = request.searchResultIds) {
            null -> request.favorites
            else -> {
                // Keep the first row for a favorite id, then resolve result ids
                // in result order. Missing result ids are ignored; duplicate
                // result ids keep the duplicate, matching the old raw list.
                val byId = LinkedHashMap<String, FavoritesViewFavoriteDto>()
                for (favorite in request.favorites) {
                    byId.putIfAbsent(favorite.favoriteId, favorite)
                }
                ids.mapNotNull { byId[it] }
            }
        }

        // 2. Folder filter: literal `folderId == filter` membership match; a
        //    filter naming a missing folder still matches literal memberships.
        val filtered = when (val filter = request.folderFilter) {
            null -> baseVisible
            else -> baseVisible.filter { favorite -> hasMembership(favorite.favoriteId, filter) }
        }

        // 3. Sort the visible set before grouping.
        val visible = filtered.sortedWith(comparatorFor(request.sortModeId))
        val visibleIds = visible.map { it.favoriteId }

        // 4. Group the sorted visible set.
        val groups = if (isFolderMode(request.groupModeId)) {
            folderGroups(request, visible, membershipsByFavorite)
        } else {
            conversationGroups(visible)
        }

        return FavoritesViewResponseDto(groups = groups, visibleIds = visibleIds)
    }

    private fun conversationGroups(visible: List<FavoritesViewFavoriteDto>): List<FavoritesViewGroupDto> {
        val builders = LinkedHashMap<String, ConversationGroupBuilder>()
        for (favorite in visible) {
            val builder = builders.getOrPut(favorite.conversationId) {
                ConversationGroupBuilder(
                    key = favorite.conversationId,
                    // `takeIf { it.isNotBlank() } ?: ""`: non-blank title verbatim,
                    // blank title (Kotlin isBlank, incl. NBSP) falls back to "".
                    title = if (favorite.conversationTitle.isNotBlank()) favorite.conversationTitle else "",
                )
            }
            builder.itemIds += favorite.favoriteId
        }
        return builders.values.map { builder ->
            FavoritesViewGroupDto(
                key = builder.key,
                title = builder.title,
                folderId = null,
                itemIds = builder.itemIds,
            )
        }
    }

    private class ConversationGroupBuilder(val key: String, val title: String) {
        val itemIds: MutableList<String> = mutableListOf()
    }

    private fun folderGroups(
        request: FavoritesViewRequestDto,
        visible: List<FavoritesViewFavoriteDto>,
        membershipsByFavorite: Map<String, List<String>>,
    ): List<FavoritesViewGroupDto> {
        val filter = request.folderFilter
        val folderIds = request.folders.map { it.id }.toSet()
        val groups = mutableListOf<FavoritesViewGroupDto>()

        // Every folder entry in request order (one group per entry, empty ones
        // kept), narrowing to the active filter when set.
        for (folder in request.folders) {
            if (filter != null && folder.id != filter) continue
            val itemIds = visible
                .filter { favorite ->
                    membershipsByFavorite[favorite.favoriteId].orEmpty().any { it == folder.id }
                }
                .map { it.favoriteId }
            groups += FavoritesViewGroupDto(
                key = folder.id,
                title = folder.name,
                folderId = folder.id,
                itemIds = itemIds,
            )
        }

        // Unfiled fallback only without a filter and only when non-empty.
        if (filter == null) {
            val unfiled = visible
                .filter { favorite ->
                    membershipsByFavorite[favorite.favoriteId].orEmpty().none { it in folderIds }
                }
                .map { it.favoriteId }
            if (unfiled.isNotEmpty()) {
                groups += FavoritesViewGroupDto(
                    key = UNFILED_GROUP_KEY,
                    title = request.unfiledTitle,
                    folderId = null,
                    itemIds = unfiled,
                )
            }
        }
        return groups
    }

    /**
     * Parses a request JSON strictly like serde did: required fields and their
     * types are enforced (missing/wrong type → `null`), the two optional fields
     * may be omitted or `null`, and unknown fields are ignored.
     */
    fun parseRequest(requestJson: String): FavoritesViewRequestDto? = try {
        val obj = parseFavoritesJsonObject(requestJson)
        val favorites = obj.requiredObjectArray("favorites").map { item ->
            FavoritesViewFavoriteDto(
                favoriteId = item.requiredString("favoriteId"),
                conversationId = item.requiredString("conversationId"),
                conversationTitle = item.requiredString("conversationTitle"),
                createdAt = item.requiredLong("createdAt"),
                messageCreatedAt = item.requiredLong("messageCreatedAt"),
            )
        }
        val folders = obj.requiredObjectArray("folders").map { item ->
            FavoritesViewFolderDto(
                id = item.requiredString("id"),
                name = item.requiredString("name"),
            )
        }
        val memberships = obj.requiredObjectArray("memberships").map { item ->
            FavoritesViewMembershipDto(
                favoriteId = item.requiredString("favoriteId"),
                folderId = item.requiredString("folderId"),
            )
        }
        FavoritesViewRequestDto(
            favorites = favorites,
            searchResultIds = obj.optionalStringArrayOrNull("searchResultIds"),
            folders = folders,
            memberships = memberships,
            folderFilter = obj.optionalStringOrNull("folderFilter"),
            groupModeId = obj.requiredString("groupModeId"),
            sortModeId = obj.requiredString("sortModeId"),
            unfiledTitle = obj.requiredString("unfiledTitle"),
        )
    } catch (_: Exception) {
        null
    }

    /** Encodes a response with the locked camelCase shape (explicit `folderId:null`). */
    fun encodeResponse(response: FavoritesViewResponseDto): String =
        FavoritesViewJson.encodeToString(FavoritesViewResponseDto.serializer(), response)

    /** Decodes a response; null/unreadable JSON yields `null` (caller fails safe to empty). */
    fun decodeResponse(responseJson: String?): FavoritesViewResponseDto? {
        if (responseJson == null) return null
        return try {
            FavoritesViewJson.decodeFromString(FavoritesViewResponseDto.serializer(), responseJson)
        } catch (_: Throwable) {
            null
        }
    }

    /**
 * Pure request-JSON → response-JSON round trip replacing the old stateless
 * JNI call: malformed requests yield `null`, and a
     * valid request always yields a canonical response JSON.
     */
    fun respondToRequestJson(requestJson: String): String? =
        parseRequest(requestJson)?.let { request -> encodeResponse(derive(request)) }
}

/** The `__unfiled__` group key, kept as a top-level alias for callers/tests. */
internal const val FAVORITES_UNFILED_GROUP_KEY: String = FavoritesViewMachine.UNFILED_GROUP_KEY
