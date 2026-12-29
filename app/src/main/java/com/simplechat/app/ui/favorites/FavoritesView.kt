package com.simplechat.app.ui.favorites

import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Favorites-page view derivation: the visible favorites set (search results →
 * folder filter → sort) and the display groups (by conversation, or by folder
 * plus the unfiled fallback).
 *
 * `FavoritesScreen` used to derive both inside two Compose `remember` blocks,
 * with the sort helper in `data/Favorites.kt` and a private `FavoriteGroup`
 * data class. That pure derivation now lives in Kotlin
 * ([FavoritesViewMachine]) and is called directly by [favoritesView]; there is
 * no JNI, no handle and no retained state, so the call is safe from any thread
 * and safe to call concurrently. Kotlin still owns the Room data payload
 * (`List<FavoriteEntity>`, folders, memberships), builds the request and maps
 * the returned ids back to entities for rendering.
 *
 * The page-level state that feeds the derivation (`vm.folderFilter`,
 * `vm.groupMode`, `vm.sortMode`) lives in [FavoritesUiController]; nothing here
 * keeps a second copy of it.
 *
 * ### Wire contract (kept for saved/imported requests and regression tests)
 *
 * JSON is camelCase, locked on both sides by tests:
 * - request: `favorites[{favoriteId, conversationId, conversationTitle,
 *   createdAt, messageCreatedAt}]`, `searchResultIds` (`null` = no active
 *   search; an array, possibly empty, = ids of `vm.results` in result order),
 *   `folders[{id, name}]`, `memberships[{favoriteId, folderId}]`,
 *   `folderFilter`, `groupModeId`, `sortModeId`, `unfiledTitle`;
 * - response: `groups[{key, title, folderId, itemIds}]`, `visibleIds`.
 *
 * `folderId` is explicit `null` for conversation and unfiled groups. In
 * particular: folder mode keeps empty folder groups, the `__unfiled__` group
 * only appears when `folderFilter == null`, duplicate memberships never
 * duplicate an item, memberships pointing at missing folders do not file the
 * favorite, and the unfiled title is passed through verbatim.
 *
 * ### Entity mapping
 *
 * The derivation returns ids only. Group `itemIds` are mapped through the
 * entity pool the old screen rendered: `vm.results` while a search result
 * payload is present (the old `vm.results ?: favorites`), otherwise
 * `favorites`. Ids with no entity are ignored. `visibleIds` mirrors the old
 * `visible` list and is used only for the page's empty-state decision; in the
 * dangling-folder-filter case `groups` can be empty while `visibleIds` is not,
 * and the old page rendered a blank list rather than its empty-state
 * placeholder.
 */
internal val FavoritesViewJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** One favorites row reduced to the fields the derivation reads. */
@Serializable
internal data class FavoritesViewFavoriteDto(
    val favoriteId: String,
    val conversationId: String,
    val conversationTitle: String,
    val createdAt: Long,
    val messageCreatedAt: Long,
)

/** One favorites folder reduced to id and display name. */
@Serializable
internal data class FavoritesViewFolderDto(
    val id: String,
    val name: String,
)

/** One favorite↔folder membership row. */
@Serializable
internal data class FavoritesViewMembershipDto(
    val favoriteId: String,
    val folderId: String,
)

/**
 * Request of the view derivation. Property order matches the former Rust
 * `FavoritesViewRequest` declaration so the encoded JSON stays byte-stable and
 * locked by tests. `searchResultIds` and `folderFilter` are the only optional
 * fields; every other field is always sent.
 */
@Serializable
internal data class FavoritesViewRequestDto(
    val favorites: List<FavoritesViewFavoriteDto>,
    val searchResultIds: List<String>? = null,
    val folders: List<FavoritesViewFolderDto>,
    val memberships: List<FavoritesViewMembershipDto>,
    val folderFilter: String? = null,
    val groupModeId: String,
    val sortModeId: String,
    val unfiledTitle: String,
)

/** One group produced by the derivation; `itemIds` are sorted visible ids. */
@Serializable
internal data class FavoritesViewGroupDto(
    val key: String,
    val title: String,
    val folderId: String? = null,
    val itemIds: List<String>,
)

/** Response of the derivation; order matches the former Rust struct. */
@Serializable
internal data class FavoritesViewResponseDto(
    val groups: List<FavoritesViewGroupDto>,
    val visibleIds: List<String>,
)

/**
 * One rendered favorites group: the `key` / `title` / `folderId` plus the
 * `FavoriteEntity` rows mapped from `itemIds`. This is the old private
 * `FavoriteGroup` moved out of `FavoritesScreen`; the screen renders it
 * unchanged (sticky header, collapse key `"${groupMode.id}:${key}"`, row list).
 */
internal data class FavoriteGroup(
    val key: String,
    val title: String,
    val items: List<FavoriteEntity>,
    val folderId: String? = null,
)

/**
 * Result of one derivation: display groups plus the sorted visible ids (the
 * old `visible` list). The screen only needs [visibleIds] for its empty-state
 * check; a non-empty [visibleIds] with empty [groups] is the old blank-list
 * case of a folder filter naming a folder that no longer exists.
 */
internal data class FavoritesViewResult(
    val groups: List<FavoriteGroup>,
    val visibleIds: List<String>,
)

/** The fail-safe empty result used when a decoded response is missing/unreadable. */
private fun emptyFavoritesViewResult(): FavoritesViewResult =
    FavoritesViewResult(groups = emptyList(), visibleIds = emptyList())

/**
 * Builds the view request from the exact inputs the old `remember` blocks read:
 * all favorites, the search-result payload (`null` = no search), folders,
 * memberships, the folder filter and the two mode ids. Pure; no side effects.
 */
internal fun favoritesViewRequest(
    favorites: List<FavoriteEntity>,
    searchResults: List<FavoriteEntity>?,
    folders: List<FavoriteFolderEntity>,
    memberships: List<FavoriteMembershipEntity>,
    folderFilter: String?,
    groupMode: FavoriteGroupMode,
    sortMode: FavoriteSort,
    unfiledTitle: String,
): FavoritesViewRequestDto = FavoritesViewRequestDto(
    favorites = favorites.map { favorite ->
        FavoritesViewFavoriteDto(
            favoriteId = favorite.id,
            conversationId = favorite.conversationId,
            conversationTitle = favorite.conversationTitle,
            createdAt = favorite.createdAt,
            messageCreatedAt = favorite.messageCreatedAt,
        )
    },
    searchResultIds = searchResults?.map { it.id },
    folders = folders.map { folder -> FavoritesViewFolderDto(id = folder.id, name = folder.name) },
    memberships = memberships.map { membership ->
        FavoritesViewMembershipDto(
            favoriteId = membership.favoriteId,
            folderId = membership.folderId,
        )
    },
    folderFilter = folderFilter,
    groupModeId = groupMode.id,
    sortModeId = sortMode.id,
    unfiledTitle = unfiledTitle,
)

/**
 * Maps a decoded response to [entitiesById]: group `itemIds` become entity
 * rows (ids without an entity are ignored, group shells stay), and
 * `visibleIds` drops ids with no entity so the page's empty-state check keeps
 * its old `visible.isEmpty()` semantics.
 */
private fun mapFavoritesViewResponse(
    response: FavoritesViewResponseDto,
    entitiesById: Map<String, FavoriteEntity>,
): FavoritesViewResult {
    val groups = response.groups.map { group ->
        FavoriteGroup(
            key = group.key,
            title = group.title,
            items = group.itemIds.mapNotNull(entitiesById::get),
            folderId = group.folderId,
        )
    }
    val visibleIds = response.visibleIds.filter(entitiesById::containsKey)
    return FavoritesViewResult(groups = groups, visibleIds = visibleIds)
}

/**
 * Decodes one response JSON and maps the returned ids to [entitiesById]. A
 * `null` or unreadable response yields an empty result rather than throwing: a
 * broken persisted response must not crash the favorites page.
 */
internal fun decodeFavoritesViewResponse(
    responseJson: String?,
    entitiesById: Map<String, FavoriteEntity>,
): FavoritesViewResult {
    val response = FavoritesViewMachine.decodeResponse(responseJson) ?: return emptyFavoritesViewResult()
    return mapFavoritesViewResponse(response, entitiesById)
}

/**
 * Derives the favorites-page view in pure Kotlin.
 *
 * `favoritesView` builds the request from the exact inputs `FavoritesScreen`
 * passes, runs [FavoritesViewMachine.derive] (sort before grouping) and maps
 * the resulting ids back to the real `FavoriteEntity` objects from
 * `searchResults ?: favorites`.
 */
internal fun favoritesView(
    favorites: List<FavoriteEntity>,
    searchResults: List<FavoriteEntity>?,
    folders: List<FavoriteFolderEntity>,
    memberships: List<FavoriteMembershipEntity>,
    folderFilter: String?,
    groupMode: FavoriteGroupMode,
    sortMode: FavoriteSort,
    unfiledTitle: String,
): FavoritesViewResult {
    // Old rendering pool: `vm.results ?: favorites`. Every id the derivation
    // can emit is present here — search-mode ids come from `searchResults`, and
    // the derivation only emits ids that exist in `favorites`.
    val request = favoritesViewRequest(
        favorites = favorites,
        searchResults = searchResults,
        folders = folders,
        memberships = memberships,
        folderFilter = folderFilter,
        groupMode = groupMode,
        sortMode = sortMode,
        unfiledTitle = unfiledTitle,
    )
    val entitiesById = (searchResults ?: favorites).associateBy { it.id }
    return mapFavoritesViewResponse(FavoritesViewMachine.derive(request), entitiesById)
}
