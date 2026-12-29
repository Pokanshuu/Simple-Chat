package com.simplechat.app.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Compose-facing holder for the shell navigation/search/dock state.
 *
 * This used to be a thin wrapper around the Rust `chat_ui::shell` state machine
 * and a JNI handle. The state machine now lives in Kotlin ([ShellEvent],
 * [apply], [normalized]) and the controller is a plain state holder: it keeps
 * one immutable [ShellStateDto] snapshot in a Compose `mutableStateOf`, applies
 * each semantic call through the pure state machine and publishes the result.
 * Nothing here retains an Android `Context`, `ViewModel`, `Activity` or native
 * handle, and the controller is no longer [java.io.Closeable].
 *
 * ### Reading state
 * `state` is a Compose `mutableStateOf` snapshot; read `state.route`,
 * `state.searchMode`, `state.wideSidebarVisible`, ... inside composition like
 * any other Compose state.
 *
 * ### Side effects the state machine cannot perform
 * The snapshot is only navigation/search/dock state. Two RootScreen actions
 * also touch the history view model and must stay at the call site:
 *  - leaving search clears the query: call `historyViewModel.updateQuery("")`
 *    wherever the UI calls its local `exitSearch()`;
 *  - closing the drawer / leaving selection calls `historyViewModel.exitSelection()`,
 *    and opening a search hit still calls `chatViewModel.openConversation(...)`.
 *
 * ### Lifecycle
 * Create with `remember { ShellController() }` (or a `rememberSaveable` Saver
 * that saves [saveJson] and restores via [restore]). There is nothing to
 * release: the controller is ordinary in-memory state and is simply dropped
 * with its composition. Corrupt or incompatible restore JSON is *not* an error:
 * the controller starts from the defaults so a stale saved state never blocks
 * startup.
 */
class ShellController(restoreJson: String? = null) {
    /** Latest immutable snapshot. */
    var state: ShellStateDto by mutableStateOf(restoreState(restoreJson))
        private set

    /** Applies one typed event and publishes the resulting snapshot. */
    internal fun dispatch(event: ShellEvent): ShellStateDto {
        val next = state.apply(event)
        state = next
        return next
    }

    /**
     * Snapshot to persist (for example in `rememberSaveable`). Encodes the
     * current [state] with the camelCase wire dialect documented in
     * [ShellStateDto]; round-trips through [restore].
     */
    fun saveJson(): String = ShellStateJson.encodeToString(ShellStateDto.serializer(), state)

    // ── Route events ─────────────────────────────────────────────────────────

    /** Jump to a route; leaving chat exits search. */
    fun navigate(route: ShellRoute): ShellStateDto =
        dispatch(ShellEvent.Navigate(route))

    /**
     * Open settings at [entry] (`null` = root). [ShellSettingsEntry.ImageApi]/
     * [ShellSettingsEntry.ApiProfiles] select their dedicated route.
     */
    fun openSettings(entry: ShellSettingsEntry? = null): ShellStateDto =
        dispatch(ShellEvent.OpenSettings(entry))

    /** Switch to favorites; leaving chat exits search. */
    fun openFavorites(): ShellStateDto = dispatch(ShellEvent.OpenFavorites)

    /** Back to the chat route from any page. */
    fun backToChat(): ShellStateDto = dispatch(ShellEvent.BackToChat)

    // ── Search events ────────────────────────────────────────────────────────

    /**
     * Enter search on chat, clear any reading flag/selected key and remember
     * whether it was opened from the docked wide sidebar.
     */
    fun openSearch(docked: Boolean = false): ShellStateDto =
        dispatch(ShellEvent.OpenSearch(docked))

    /**
     * Leave search, clear reading/selection, and restore the wide sidebar only
     * if the finished search was docked. Call `historyViewModel.updateQuery("")`
     * next to this call.
     */
    fun exitSearch(): ShellStateDto = dispatch(ShellEvent.ExitSearch)

    /**
     * Highlight [key] and enter reading mode. Enters search on the chat route
     * when needed.
     */
    fun selectSearchResult(key: String): ShellStateDto =
        dispatch(ShellEvent.SelectSearchResult(key))

    /**
     * The query changed, so drop the highlight and leave reading mode while
     * staying in search.
     */
    fun clearSelectedSearchResult(): ShellStateDto =
        dispatch(ShellEvent.ClearSelectedSearchResult)

    /**
     * `true` enters search on chat and marks a result as being read; `false`
     * also clears the selected key so no stale highlight survives.
     */
    fun setReadingSearchResult(value: Boolean): ShellStateDto =
        dispatch(ShellEvent.SetReadingSearchResult(value))

    /**
     * `true` implies search mode on chat; `false` only clears the marker.
     */
    fun setSearchWasDocked(value: Boolean): ShellStateDto =
        dispatch(ShellEvent.SetSearchWasDocked(value))

    /**
     * Mark an in-flight search-result open (call after [selectSearchResult]);
     * the guard is ignored unless a selected hit is being read, and is cleared
     * when search/reading ends.
     */
    fun beginOpenSearchResult(): ShellStateDto =
        dispatch(ShellEvent.BeginOpenSearchResult)

    /** Clear the in-flight open guard. */
    fun finishOpenSearchResult(): ShellStateDto =
        dispatch(ShellEvent.FinishOpenSearchResult)

    // ── Preferences ──────────────────────────────────────────────────────────

    fun setWideSidebarVisible(value: Boolean): ShellStateDto =
        dispatch(ShellEvent.SetWideSidebarVisible(value))

    /** The wide chat hamburger. */
    fun toggleWideSidebar(): ShellStateDto = dispatch(ShellEvent.ToggleWideSidebar)

    /** Collapse/expand the pinned group. */
    fun togglePinnedGroup(): ShellStateDto = dispatch(ShellEvent.TogglePinnedGroup)

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the defaults instead of failing.
         */
        fun restore(savedJson: String?): ShellController = ShellController(savedJson)

        private fun restoreState(savedJson: String?): ShellStateDto =
            decodeShellState(savedJson ?: "") ?: ShellStateDto()
    }
}
