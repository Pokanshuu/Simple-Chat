package com.simplechat.app.ui.favorites

import android.util.Log
import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import com.simplechat.app.data.NativeCore
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Kotlin boundary of the favorites-page view derivation owned by Rust
 * (`chat_ui::favorites_view`): the visible favorites set (search results →
 * folder filter → sort) and the display groups (by conversation, or by folder
 * plus the unfiled fallback).
 *
 * `FavoritesScreen` used to derive both inside two Compose `remember` blocks,
 * with the sort helper in `data/Favorites.kt` and a private `FavoriteGroup`
 * data class. That pure derivation now lives in Rust and is reached through
 * the **stateless** JNI function `NativeCore.favoritesView(requestJson)`: there
 * is no handle, no registry and no retained state (the nine stateful UI
 * registries are unchanged), so the call is safe from any thread and safe to
 * call concurrently. Kotlin still owns the Room data payload
 * (`List<FavoriteEntity>`, folders, memberships), builds the request and maps
 * the returned ids back to entities for rendering.
 *
 * The page-level state that feeds the derivation (`vm.folderFilter`,
 * `vm.groupMode`, `vm.sortMode`) continues to live in Rust
 * `chat_ui::favorites_ui::FavoritesUiState`; nothing here keeps a second copy
 * of it.
 *
 * ### Wire contract
 *
 * JSON is camelCase, locked on both sides by tests:
 * - request: `favorites[{favoriteId, conversationId, conversationTitle,
 *   createdAt, messageCreatedAt}]`, `searchResultIds` (`null` = no active
 *   search; an array, possibly empty, = ids of `vm.results` in result order),
 *   `folders[{id, name}]`, `memberships[{favoriteId, folderId}]`,
 *   `folderFilter`, `groupModeId`, `sortModeId`, `unfiledTitle`;
 * - response: `groups[{key, title, folderId, itemIds}]`, `visibleIds`.
 *
 * `folderId` is explicit `null` for conversation and unfiled groups. See
 * `crates/chat-ui/src/favorites_view.rs` for every equivalence rule; in
 * particular: folder mode keeps empty folder groups, the `__unfiled__` group
 * only appears when `folderFilter == null`, duplicate memberships never
 * duplicate an item, memberships pointing at missing folders do not file the
 * favorite, and the unfiled title is passed through verbatim.
 *
 * ### Entity mapping
 *
 * Rust returns ids only. Group `itemIds` are mapped through the entity pool
 * the old screen rendered: `vm.results` while a search result payload is
 * present (the old `vm.results ?: favorites`), otherwise `favorites`. Ids with
 * no entity are ignored. `visibleIds` mirrors the old `visible` list and is
 * used only for the page's empty-state decision; in the dangling-folder-filter
 * case `groups` can be empty while `visibleIds` is not, and the old page
 * rendered a blank list rather than its empty-state placeholder.
 *
 * ### Failure policy
 *
 * The app always ships Rust (`BuildConfig.RUST_ENABLED = true`); there is no
 * second Kotlin implementation of the derivation. If the native library is
 * disabled, the call throws, or Rust answers `null` / unreadable JSON, the
 * helper logs (best effort) and returns an empty result so the page shows its
 * empty state instead of crashing. Invalid requests are rejected by Rust with
 * `null`; the request built here is always well-formed.
 */
internal val FavoritesViewJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** One favorites row reduced to the fields the Rust derivation reads. */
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
 * Request to `NativeCore.favoritesView`. Property order matches the Rust
 * `FavoritesViewRequest` declaration so the encoded JSON is byte-stable and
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

/** One group as returned by Rust; `itemIds` are sorted visible favorite ids. */
@Serializable
internal data class FavoritesViewGroupDto(
    val key: String,
    val title: String,
    val folderId: String? = null,
    val itemIds: List<String>,
)

/** Response of `NativeCore.favoritesView`; order matches the Rust struct. */
@Serializable
internal data class FavoritesViewResponseDto(
    val groups: List<FavoritesViewGroupDto>,
    val visibleIds: List<String>,
)

/**
 * One rendered favorites group: Rust's `key` / `title` / `folderId` plus the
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

/** The fail-safe empty result used when the native derivation is unavailable. */
private fun emptyFavoritesViewResult(): FavoritesViewResult =
    FavoritesViewResult(groups = emptyList(), visibleIds = emptyList())

/**
 * Builds the Rust request from the exact inputs the old `remember` blocks read:
 * all favorites, the search-result payload (`null` = no search), folders,
 * memberships, the folder filter and the two mode ids. Pure; no native call.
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
 * Decodes one Rust `FavoritesViewResponse` and maps the returned ids to
 * [entitiesById]; ids without an entity are ignored (group shells stay, an
 * empty mapped group is kept like Rust's empty folder group). A `null` or
 * unreadable response logs (best effort) and yields an empty result rather
 * than throwing: a broken native answer must not crash the favorites page.
 */
internal fun decodeFavoritesViewResponse(
    responseJson: String?,
    entitiesById: Map<String, FavoriteEntity>,
): FavoritesViewResult {
    if (responseJson == null) {
        reportFavoritesViewFailure("Rust favoritesView returned null; showing an empty favorites view")
        return emptyFavoritesViewResult()
    }
    val response = try {
        FavoritesViewJson.decodeFromString(FavoritesViewResponseDto.serializer(), responseJson)
    } catch (failure: Throwable) {
        reportFavoritesViewFailure("Rust favoritesView returned an unreadable response", failure)
        return emptyFavoritesViewResult()
    }
    val groups = response.groups.map { group ->
        FavoriteGroup(
            key = group.key,
            title = group.title,
            items = group.itemIds.mapNotNull(entitiesById::get),
            folderId = group.folderId,
        )
    }
    // The old empty state tested `visible.isEmpty()` on entities; only ids that
    // resolve to a renderable entity may keep the page out of that state.
    val visibleIds = response.visibleIds.filter(entitiesById::containsKey)
    return FavoritesViewResult(groups = groups, visibleIds = visibleIds)
}

/**
 * Derives the favorites-page view through the stateless Rust JNI function
 * `NativeCore.favoritesView`.
 *
 * The native call is a pure request → response round trip with no handle and
 * no shared state (see [FavoritesViewJson] the wire contract). On any failure
 * — Rust disabled, JNI exception, `null` response or unreadable response — a
 * best-effort log is written and an empty result is returned; there is no
 * Kotlin fallback derivation, because Rust is the single product
 * implementation.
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
    if (!NativeCore.enabled) {
        reportFavoritesViewFailure(
            "NativeCore.enabled=false (RUST_ENABLED=false); the favorites view is derived in Rust only",
        )
        return emptyFavoritesViewResult()
    }
    // Old rendering pool: `vm.results ?: favorites`. Every id Rust can emit is
    // present here — search-mode ids come from `searchResults`, and the Rust
    // side only returns ids that exist in `favorites`.
    val entitiesById = (searchResults ?: favorites).associateBy { it.id }
    val requestJson = try {
        FavoritesViewJson.encodeToString(
            FavoritesViewRequestDto.serializer(),
            favoritesViewRequest(
                favorites = favorites,
                searchResults = searchResults,
                folders = folders,
                memberships = memberships,
                folderFilter = folderFilter,
                groupMode = groupMode,
                sortMode = sortMode,
                unfiledTitle = unfiledTitle,
            ),
        )
    } catch (failure: Throwable) {
        reportFavoritesViewFailure("Could not encode the favorites view request", failure)
        return emptyFavoritesViewResult()
    }
    val responseJson = try {
        NativeCore.favoritesView(requestJson)
    } catch (failure: Throwable) {
        reportFavoritesViewFailure("NativeCore.favoritesView failed", failure)
        return emptyFavoritesViewResult()
    }
    return decodeFavoritesViewResponse(responseJson, entitiesById)
}

private const val FAVORITES_VIEW_LOG_TAG = "FavoritesView"

/**
 * Best-effort diagnostics. `android.util.Log` is a stubbed Android API under
 * the plain JVM unit tests (calling it throws unless `isReturnDefaultValues`
 * is set), so the log call is wrapped: a diagnostic failure must never turn
 * the fail-safe empty result into a crash.
 */
private fun reportFavoritesViewFailure(message: String, failure: Throwable? = null) {
    runCatching {
        if (failure == null) {
            Log.e(FAVORITES_VIEW_LOG_TAG, message)
        } else {
            Log.e(FAVORITES_VIEW_LOG_TAG, message, failure)
        }
    }
}
