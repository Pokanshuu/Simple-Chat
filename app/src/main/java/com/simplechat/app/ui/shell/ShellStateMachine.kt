package com.simplechat.app.ui.shell

/**
 * Pure Kotlin shell state machine: navigation, search and dock state.
 *
 * This is a behaviour-for-behaviour port of the former Rust module
 * `chat_ui::shell` (deleted in P3-1a). It has no Android, Compose or JNI
 * dependency; [ShellController] is the Compose-facing holder that publishes
 * [ShellStateDto] snapshots.
 *
 * Invariants (enforced by [normalized], checked after every event):
 * 1. [ShellStateDto.settingsEntry] is always derived from [ShellStateDto.route].
 * 2. Search state only exists on the chat route: a non-chat route has
 *    `searchMode == false`, no reading flag, no selected key and no docked marker.
 * 3. A selected search result is always being read:
 *    `selectedSearchResultKey != null => readingSearchResult`.
 * 4. Reading a result or a docked search only happens inside search mode:
 *    `(readingSearchResult || searchWasDocked) => searchMode`.
 * 5. The in-flight open guard is only valid while reading a selected hit:
 *    `openingSearchResult => (searchMode && readingSearchResult)`.
 *
 * [apply] is pure: it normalizes the input, applies the event and normalizes
 * the result, so even a hand-edited state cannot escape the invariants.
 * Leaving the chat route clears search with the same semantics as
 * [ShellEvent.ExitSearch], including restoring the wide sidebar when the
 * finished search had been docked.
 */

/** One shell intent. Mirrors the 15 events of the former Rust `ShellEvent`. */
internal sealed interface ShellEvent {
    /** Jump to a route. Leaving chat exits search (see [apply]). */
    data class Navigate(val route: ShellRoute) : ShellEvent

    /**
     * Open settings at [entry] (null = root). [ShellSettingsEntry.ImageApi] and
     * [ShellSettingsEntry.ApiProfiles] select their dedicated routes.
     */
    data class OpenSettings(val entry: ShellSettingsEntry? = null) : ShellEvent

    data object OpenFavorites : ShellEvent

    data object BackToChat : ShellEvent

    /**
     * Enter search from the drawer. [docked] records whether it was opened from
     * the wide, docked sidebar; the value is replayed on exit.
     */
    data class OpenSearch(val docked: Boolean) : ShellEvent

    /**
     * Leave search: clear mode/reading/selection and restore the wide sidebar
     * only when the finished search was docked.
     */
    data object ExitSearch : ShellEvent

    /**
     * Highlight a result and enter reading mode. Enters search on chat when
     * called from a non-search state.
     */
    data class SelectSearchResult(val key: String) : ShellEvent

    /**
     * Query changed: drop the selection highlight and leave reading mode while
     * staying in search.
     */
    data object ClearSelectedSearchResult : ShellEvent

    /**
     * Set the reading flag. `true` enters search on chat; `false` also clears
     * the selected key so no stale highlight survives.
     */
    data class SetReadingSearchResult(val value: Boolean) : ShellEvent

    /** Set the docked-search marker. `true` implies search mode on chat. */
    data class SetSearchWasDocked(val value: Boolean) : ShellEvent

    data class SetWideSidebarVisible(val value: Boolean) : ShellEvent

    data object ToggleWideSidebar : ShellEvent

    data object TogglePinnedGroup : ShellEvent

    /** Mark an in-flight search-result open (after selecting the result). */
    data object BeginOpenSearchResult : ShellEvent

    /** Clear the in-flight search-result open guard. */
    data object FinishOpenSearchResult : ShellEvent
}

/** The settings entry this route opens (always [ShellSettingsEntry.Root] outside settings). */
internal fun ShellRoute.settingsEntry(): ShellSettingsEntry = when (this) {
    ShellRoute.ImageSettings -> ShellSettingsEntry.ImageApi
    ShellRoute.ApiSettings -> ShellSettingsEntry.ApiProfiles
    ShellRoute.Chat, ShellRoute.Favorites, ShellRoute.Settings -> ShellSettingsEntry.Root
}

/** The route that hosts this settings entry. */
internal fun ShellSettingsEntry.route(): ShellRoute = when (this) {
    ShellSettingsEntry.Root -> ShellRoute.Settings
    ShellSettingsEntry.ImageApi -> ShellRoute.ImageSettings
    ShellSettingsEntry.ApiProfiles -> ShellRoute.ApiSettings
}

/**
 * Decodes a saved snapshot and repairs it to satisfy the invariants.
 *
 * A blank string restores [ShellStateDto]'s defaults; malformed JSON, a
 * non-object shape or an unknown enum value returns `null` so the caller can
 * decide how to recover ([ShellController] starts from defaults). Unknown
 * fields are ignored and missing fields take their default.
 */
internal fun decodeShellState(savedJson: String): ShellStateDto? {
    if (savedJson.isBlank()) return ShellStateDto()
    return try {
        ShellStateJson.decodeFromString(ShellStateDto.serializer(), savedJson).normalized()
    } catch (_: Exception) {
        null
    }
}

/** Checks every invariant documented at the top of this file. */
internal fun ShellStateDto.invariantsHold(): Boolean {
    val entryAligned = settingsEntry == route.settingsEntry()
    val searchOnlyOnChat = route == ShellRoute.Chat ||
        !(searchMode || readingSearchResult || selectedSearchResultKey != null || searchWasDocked)
    val selectedIsRead = selectedSearchResultKey == null || readingSearchResult
    val searchContext = (!readingSearchResult && !searchWasDocked) || searchMode
    val openingIsReading = !openingSearchResult || (searchMode && readingSearchResult)
    return entryAligned && searchOnlyOnChat && selectedIsRead && searchContext && openingIsReading
}

/**
 * Pure transition: returns the state after [event] without mutating this
 * snapshot. The input and the result are normalized.
 */
internal fun ShellStateDto.apply(event: ShellEvent): ShellStateDto {
    val next = normalized()
    val applied = when (event) {
        is ShellEvent.Navigate -> next.navigateTo(event.route)
        is ShellEvent.OpenSettings -> next.navigateTo((event.entry ?: ShellSettingsEntry.Root).route())
        ShellEvent.OpenFavorites -> next.navigateTo(ShellRoute.Favorites)
        ShellEvent.BackToChat -> next.navigateTo(ShellRoute.Chat)
        is ShellEvent.OpenSearch -> next.copy(
            route = ShellRoute.Chat,
            settingsEntry = ShellSettingsEntry.Root,
            searchMode = true,
            readingSearchResult = false,
            selectedSearchResultKey = null,
            searchWasDocked = event.docked,
        )
        ShellEvent.ExitSearch -> next.exitSearch()
        is ShellEvent.SelectSearchResult -> next.copy(
            route = ShellRoute.Chat,
            settingsEntry = ShellSettingsEntry.Root,
            searchMode = true,
            selectedSearchResultKey = event.key,
            readingSearchResult = true,
        )
        ShellEvent.ClearSelectedSearchResult -> next.copy(
            readingSearchResult = false,
            selectedSearchResultKey = null,
        )
        is ShellEvent.SetReadingSearchResult -> if (event.value) {
            next.copy(
                route = ShellRoute.Chat,
                settingsEntry = ShellSettingsEntry.Root,
                searchMode = true,
                readingSearchResult = true,
            )
        } else {
            next.copy(readingSearchResult = false, selectedSearchResultKey = null)
        }
        is ShellEvent.SetSearchWasDocked -> {
            val base = if (event.value) {
                next.copy(
                    route = ShellRoute.Chat,
                    settingsEntry = ShellSettingsEntry.Root,
                    searchMode = true,
                )
            } else {
                next
            }
            base.copy(searchWasDocked = event.value)
        }
        is ShellEvent.SetWideSidebarVisible -> next.copy(wideSidebarVisible = event.value)
        ShellEvent.ToggleWideSidebar -> next.copy(wideSidebarVisible = !next.wideSidebarVisible)
        ShellEvent.TogglePinnedGroup -> next.copy(pinnedGroupExpanded = !next.pinnedGroupExpanded)
        ShellEvent.BeginOpenSearchResult -> next.copy(openingSearchResult = true)
        ShellEvent.FinishOpenSearchResult -> next.copy(openingSearchResult = false)
    }
    return applied.normalized()
}

/**
 * Route change helper. Leaving chat exits search with [exitSearch] semantics so
 * no search residue survives on settings/favorites.
 */
private fun ShellStateDto.navigateTo(route: ShellRoute): ShellStateDto {
    val base = if (route != ShellRoute.Chat) exitSearch() else this
    return base.copy(route = route, settingsEntry = route.settingsEntry())
}

/**
 * The `ExitSearch` transition, including the docked-sidebar restore: a docked
 * search brings the wide sidebar back, a non-docked one leaves the user's
 * visibility preference exactly as set.
 */
private fun ShellStateDto.exitSearch(): ShellStateDto = copy(
    searchMode = false,
    readingSearchResult = false,
    selectedSearchResultKey = null,
    openingSearchResult = false,
    searchWasDocked = false,
    wideSidebarVisible = if (searchWasDocked) true else wideSidebarVisible,
)

/**
 * Repairs every invariant deterministically:
 * - `settingsEntry` follows `route`;
 * - a non-chat route clears search like `ExitSearch`;
 * - outside search mode the remaining search fields are cleared;
 * - while searching, a selected key always implies reading mode;
 * - the open guard survives only while searching and reading.
 */
internal fun ShellStateDto.normalized(): ShellStateDto {
    var next = copy(settingsEntry = route.settingsEntry())
    if (next.route != ShellRoute.Chat) return next.exitSearch()
    next = if (!next.searchMode) {
        next.copy(
            readingSearchResult = false,
            selectedSearchResultKey = null,
            searchWasDocked = false,
        )
    } else if (next.selectedSearchResultKey != null) {
        next.copy(readingSearchResult = true)
    } else {
        next
    }
    if (!next.searchMode || !next.readingSearchResult) {
        next = next.copy(openingSearchResult = false)
    }
    return next
}
