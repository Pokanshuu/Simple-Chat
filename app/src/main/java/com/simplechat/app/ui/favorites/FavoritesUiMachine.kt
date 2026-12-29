package com.simplechat.app.ui.favorites

/**
 * One favorites-page intent, ported one-for-one from the former Rust
 * `chat_ui::favorites_ui::FavoritesUiEvent`.
 */
internal sealed interface FavoritesUiEvent {
    /** Search box changed to [value]; always bumps the generation, even for the same raw value. */
    data class UpdateQuery(val value: String) : FavoritesUiEvent

    /** Folder chip changed; `null` selects "all favorites". Never bumps the generation. */
    data class SelectFolder(val id: String?) : FavoritesUiEvent

    /** A folder was deleted: drop a matching filter and bump the generation. */
    data class FolderDeleted(val id: String) : FavoritesUiEvent

    /** Re-run the current query without changing it or the filter; always bumps the generation. */
    data object RefreshSearch : FavoritesUiEvent

    /** Settings flow arrived: adopt both fields (each field falls back to its own default). */
    data class HydratePreferences(
        val groupModeId: String,
        val sortModeId: String,
    ) : FavoritesUiEvent

    /** User picked a grouping mode; invalid ids are ignored. */
    data class SetGroupMode(val id: String) : FavoritesUiEvent

    /** User picked a sort order; invalid ids are ignored. */
    data class SetSortMode(val id: String) : FavoritesUiEvent

    /** Group header tapped: a present non-blank key is removed, an absent one appended. */
    data class ToggleGroupCollapsed(val key: String) : FavoritesUiEvent

    /** Expand every group (empty `collapsedGroupKeys`). */
    data object ClearCollapsedGroups : FavoritesUiEvent
}

/**
 * Pure favorites-page state machine (formerly `chat_ui::favorites_ui`).
 *
 * Owns only the six UI state fields of [FavoritesUiStateDto]. Room payloads,
 * search side effects, `SettingsStore` persistence and the settings-flow echo
 * merge stay in `FavoritesViewModel`. Every transition is total: the current
 * snapshot is normalized first, the event is applied, and the result is
 * normalized again, so every returned state satisfies [invariantsHold].
 */
internal object FavoritesUiMachine {
    const val DEFAULT_GROUP_MODE_ID: String = "CONVERSATION"
    const val DEFAULT_SORT_MODE_ID: String = "NEWEST"

    /** Every accepted grouping-mode id, mirroring `FavoriteGroupMode.id`. */
    val GROUP_MODE_IDS: List<String> = listOf("CONVERSATION", "FOLDER")

    /** Every accepted sorting id, mirroring `FavoriteSort.id`. */
    val SORT_MODE_IDS: List<String> = listOf("NEWEST", "OLDEST", "MESSAGE_NEWEST", "MESSAGE_OLDEST")

    fun isGroupModeId(id: String): Boolean = id in GROUP_MODE_IDS

    fun isSortModeId(id: String): Boolean = id in SORT_MODE_IDS

    fun defaultState(): FavoritesUiStateDto = FavoritesUiStateDto()

    /**
     * Repairs every invariant deterministically:
     * - a blank `folderFilter` becomes `null`; non-blank ids stay verbatim;
     * - a blank/unknown/wrong-case group or sort id becomes that field's default;
     * - `collapsedGroupKeys` drops blank keys and later duplicates, keeping the
     *   first occurrence of every non-blank key in order;
     * - the raw query is never rewritten.
     */
    fun normalized(state: FavoritesUiStateDto): FavoritesUiStateDto {
        val filter = state.folderFilter?.takeIf { !it.isBlank() }
        val groupModeId = if (isGroupModeId(state.groupModeId)) state.groupModeId else DEFAULT_GROUP_MODE_ID
        val sortModeId = if (isSortModeId(state.sortModeId)) state.sortModeId else DEFAULT_SORT_MODE_ID
        val collapsed = state.collapsedGroupKeys.filter { it.isNotBlank() }.distinct()
        return state.copy(
            folderFilter = filter,
            searchGeneration = state.searchGeneration.coerceAtLeast(0L),
            groupModeId = groupModeId,
            sortModeId = sortModeId,
            collapsedGroupKeys = collapsed,
        )
    }

    /** Saturating generation bump (the Kotlin DTO clamps the former `u64` range at `Long.MAX_VALUE`). */
    private fun bump(generation: Long): Long =
        if (generation == Long.MAX_VALUE) Long.MAX_VALUE else generation + 1L

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: FavoritesUiStateDto, event: FavoritesUiEvent): FavoritesUiStateDto {
        val next = normalized(current)
        val result = when (event) {
            is FavoritesUiEvent.UpdateQuery -> next.copy(
                query = event.value,
                searchGeneration = bump(next.searchGeneration),
            )

            is FavoritesUiEvent.SelectFolder -> next.copy(folderFilter = event.id)

            is FavoritesUiEvent.FolderDeleted -> next.copy(
                folderFilter = if (next.folderFilter == event.id) null else next.folderFilter,
                searchGeneration = bump(next.searchGeneration),
            )

            FavoritesUiEvent.RefreshSearch -> next.copy(searchGeneration = bump(next.searchGeneration))

            is FavoritesUiEvent.HydratePreferences -> next.copy(
                groupModeId = event.groupModeId,
                sortModeId = event.sortModeId,
            )

            is FavoritesUiEvent.SetGroupMode -> if (isGroupModeId(event.id)) {
                next.copy(groupModeId = event.id)
            } else {
                next
            }

            is FavoritesUiEvent.SetSortMode -> if (isSortModeId(event.id)) {
                next.copy(sortModeId = event.id)
            } else {
                next
            }

            is FavoritesUiEvent.ToggleGroupCollapsed -> {
                if (event.key.isBlank()) {
                    next
                } else {
                    val keys = next.collapsedGroupKeys
                    val index = keys.indexOf(event.key)
                    if (index >= 0) {
                        next.copy(collapsedGroupKeys = keys.toMutableList().also { it.removeAt(index) })
                    } else {
                        next.copy(collapsedGroupKeys = keys + event.key)
                    }
                }
            }

            FavoritesUiEvent.ClearCollapsedGroups -> next.copy(collapsedGroupKeys = emptyList())
        }
        return normalized(result)
    }

    /** Parses one documented wire event (`{"type":"..."}`); malformed events return `null`. */
    fun parseEvent(eventJson: String): FavoritesUiEvent? = try {
        val obj = parseFavoritesJsonObject(eventJson)
        when (val type = obj.requiredString("type")) {
            "updateQuery" -> FavoritesUiEvent.UpdateQuery(obj.requiredString("value"))
            "selectFolder" -> FavoritesUiEvent.SelectFolder(obj.optionalStringOrNull("id"))
            "folderDeleted" -> FavoritesUiEvent.FolderDeleted(obj.requiredString("id"))
            "refreshSearch" -> FavoritesUiEvent.RefreshSearch
            "hydratePreferences" -> FavoritesUiEvent.HydratePreferences(
                groupModeId = obj.optionalStringDefaultEmpty("groupModeId"),
                sortModeId = obj.optionalStringDefaultEmpty("sortModeId"),
            )

            "setGroupMode" -> FavoritesUiEvent.SetGroupMode(obj.requiredString("id"))
            "setSortMode" -> FavoritesUiEvent.SetSortMode(obj.requiredString("id"))
            "toggleGroupCollapsed" -> FavoritesUiEvent.ToggleGroupCollapsed(obj.requiredString("key"))
            "clearCollapsedGroups" -> FavoritesUiEvent.ClearCollapsedGroups
            else -> throw FavoritesWireException("unknown favorites event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses and repairs a saved snapshot. Null, blank, malformed/non-object
     * JSON and wrong field types fall back to the defaults (the former bridge
     * swallowed restore errors the same way); unknown fields are ignored.
     */
    fun restore(savedJson: String?): FavoritesUiStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseFavoritesJsonObject(savedJson)
            normalized(
                FavoritesUiStateDto(
                    query = obj.optionalStringDefaultEmpty("query"),
                    folderFilter = obj.optionalStringOrNull("folderFilter"),
                    searchGeneration = obj.optionalUnsignedGeneration("searchGeneration", 0L),
                    groupModeId = obj.optionalStringDefaultEmpty("groupModeId"),
                    sortModeId = obj.optionalStringDefaultEmpty("sortModeId"),
                    collapsedGroupKeys = obj.optionalStringArray("collapsedGroupKeys"),
                ),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Checks every invariant documented on the state snapshot. */
    fun invariantsHold(state: FavoritesUiStateDto): Boolean {
        val filter = state.folderFilter
        val filterShape = filter == null || !filter.isBlank()
        val collapsedShape = state.collapsedGroupKeys.all { !it.isBlank() } &&
            state.collapsedGroupKeys.distinct().size == state.collapsedGroupKeys.size
        return filterShape &&
            isGroupModeId(state.groupModeId) &&
            isSortModeId(state.sortModeId) &&
            state.searchGeneration >= 0L &&
            collapsedShape
    }
}
