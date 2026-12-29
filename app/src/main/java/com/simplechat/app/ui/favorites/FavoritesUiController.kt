package com.simplechat.app.ui.favorites

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable favorites-page UI snapshot (formerly owned by Rust
 * `chat_ui::favorites_ui::FavoritesUiState`).
 *
 * Property order and defaults are preserved so encoding the default DTO stays
 * byte-identical to the former native default snapshot (locked by
 * `FavoritesUiControllerTest` and `FavoritesUiStateMachineTest`). All fields
 * are read-only; the only way to change them is dispatching an event through
 * [FavoritesUiController], which returns a fresh snapshot.
 *
 * Field mapping to the state `FavoritesViewModel` used to own locally:
 * - [query] ↔ the old `mutableStateOf("")` search-box value (raw, untrimmed)
 * - [folderFilter] ↔ the old `mutableStateOf<String?>(null)` folder filter
 *   (`null` = all favorites)
 * - [searchGeneration] ↔ no Kotlin counterpart; the token that makes results
 *   from a superseded query, a prior refresh or a pre-deletion search stale
 * - [groupModeId] ↔ the old `groupMode` `StateFlow` derived from
 *   `SettingsStore.favoritesGroupModeId` (`CONVERSATION` / `FOLDER`)
 * - [sortModeId] ↔ the old `sortMode` `StateFlow` derived from
 *   `SettingsStore.favoritesSortId` (`NEWEST` / `OLDEST` / `MESSAGE_NEWEST` /
 *   `MESSAGE_OLDEST`)
 * - [collapsedGroupKeys] ↔ the old `remember { mutableStateMapOf<String,
 *   Boolean>() }` inside `FavoritesScreen`: only collapsed groups carried
 *   state, so this is an ordered, duplicate-free list of collapsed composite
 *   keys (`"${groupModeId}:${groupKey}"`) — not a boolean map.
 *
 * The results payload (`List<FavoriteEntity>?`) deliberately stays in Kotlin:
 * [FavoritesUiMachine] only knows the query, the filter, how many searches were
 * started, the two preference ids shown by the page and the collapsed keys.
 * `SettingsStore` remains the persisted source of truth for the preferences;
 * the ViewModel hydrates them from the settings flow and writes settings on
 * change. Collapsed keys are deliberately *not* persisted (the old map was not
 * saveable either): they live as long as the ViewModel.
 */
@Serializable
data class FavoritesUiStateDto(
    val query: String = "",
    val folderFilter: String? = null,
    val searchGeneration: Long = 0L,
    val groupModeId: String = FavoriteGroupMode.CONVERSATION.id,
    val sortModeId: String = FavoriteSort.NEWEST.id,
    val collapsedGroupKeys: List<String> = emptyList(),
)

/**
 * JSON dialect for saved snapshots. `encodeDefaults` and `explicitNulls` keep
 * default fields (including `"folderFilter":null`) on the wire so the Kotlin
 * default encodes exactly like the former Rust default; `ignoreUnknownKeys`
 * lets an older Kotlin layer read snapshots after a field is added.
 */
internal val FavoritesUiJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the favorites-page UI state.
 *
 * The state machine lives in pure Kotlin ([FavoritesUiMachine]); this
 * controller is a thin Compose/Flow adapter. It owns no native handle and
 * never calls the native library. `query`, `folderFilter`, `searchGeneration`,
 * `groupModeId`, `sortModeId` and `collapsedGroupKeys` live only in [state];
 * nothing here retains a second state machine, an Android `Context`,
 * `ViewModel` or `Activity`.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so reading it inside
 * composition subscribes the composable to snapshot changes. [stateFlow] is the
 * same snapshot as a `StateFlow`, updated **synchronously** by every accepted
 * dispatch (and once from the restored snapshot in `init`). Both change only
 * after a successful dispatch; a closed controller or a rejected event leaves
 * them untouched. `FavoritesViewModel` exposes `query`, `folderFilter`,
 * `groupMode` and `sortMode` getters over [state] so `FavoritesScreen` keeps
 * its existing `vm.*` reads and recomposes when the snapshot changes.
 *
 * ### Side effects outside the state machine
 * Calling `ChatRepository.searchFavorites`, cancelling the previous coroutine,
 * keeping the `results` payload and deciding whether a database answer may
 * replace it stay in `FavoritesViewModel`. Persisting `groupMode` / `sortMode`
 * to `SettingsStore` and feeding the settings flow back into
 * [hydratePreferences] stay in the ViewModel too; the state machine never
 * touches settings. `ensureDefault` and every folder/favorite mutation stay in
 * Kotlin as well.
 *
 * ### Preferences
 * `setGroupMode` / `setSortMode` are optimistic local choices: a valid id is
 * applied immediately and never touches the query, folder filter or search
 * generation. A blank or unknown id is ignored, not coerced.
 * [hydratePreferences] adopts the stored settings pair — each field falls back
 * to its own default (`CONVERSATION` / `NEWEST`) when the id is missing, blank
 * or unknown — and is how the settings flow stays authoritative after the
 * initial load, after an own-write echo and after an external settings change.
 * Hydrating the values already stored is a no-op, and hydrating never writes
 * settings back, so there is no echo loop.
 *
 * ### Collapsed groups
 * Groups are keyed by `"${groupMode.id}:${group.key}"` (for example
 * `"CONVERSATION:c1"`, `"FOLDER:f1"` or `"FOLDER:__unfiled__"`), exactly like
 * the old `remember` map. [toggleGroupCollapsed] appends a non-blank key that
 * is not collapsed yet and removes one that is; blank keys are ignored and
 * non-blank keys are kept verbatim. [isGroupCollapsed] is a pure read over the
 * snapshot (`false` = expanded). Neither toggling nor [clearCollapsedGroups]
 * touches the query, folder filter, preferences or search generation, so
 * collapsing a group never invalidates an in-flight search.
 *
 * ### Generations
 * [updateQuery] bumps [FavoritesUiStateDto.searchGeneration] **every** time,
 * even for a value equal to the stored query (the old `updateQuery` always
 * called `refreshSearch`). [refresh] always bumps it as well, even on a blank
 * query. [folderDeleted] bumps it and then the ViewModel's follow-up refresh
 * bumps it again. [selectFolder] never bumps it: selecting a folder only
 * filters the already-loaded list. The former Rust `u64` saturates at its
 * maximum; the Kotlin `Long` DTO saturates at `Long.MAX_VALUE`, and restore
 * clamps larger persisted values to that bound.
 *
 * Kotlin captures `(query, searchGeneration)` from the snapshot it starts a
 * search for and submits the database answer through the production
 * `FavoritesViewModel` commit helpers; those only replace `results` while the
 * controller is open and still carries the same generation and query. A stale
 * answer is ignored without touching the currently shown results.
 *
 * ### Lifecycle
 * `FavoritesViewModel` creates one and closes it in `onCleared`. [close] is
 * idempotent and safe to call from any thread; a closed controller rejects
 * further dispatches (`null`) and keeps returning its last [state] /
 * [saveJson] so a late commit cannot crash or resurrect state. Closing one
 * controller never affects another favorites controller. [saveJson] and
 * [restore] are available for callers that want to survive recreation; the
 * favorites page does not persist this snapshot today. `groupModeId` /
 * `sortModeId` are persisted separately in `SettingsStore` by the ViewModel and
 * re-hydrated from the settings flow on every start. `collapsedGroupKeys` are
 * not persisted: like the old `remember` map they start expanded again after
 * the ViewModel is gone, but they survive leaving and re-entering the
 * favorites page (and rotation) for as long as the ViewModel lives.
 */
class FavoritesUiController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** True once [close] ran; never reset. */
    private var closedFlag: Boolean = false

    /** Latest snapshot produced by the pure state machine. */
    var state: FavoritesUiStateDto by mutableStateOf(FavoritesUiMachine.restore(restoreJson))
        private set

    private val _stateFlow = MutableStateFlow(state)

    /** The same snapshot as [state], for `Flow`/`StateFlow` consumers. */
    val stateFlow: StateFlow<FavoritesUiStateDto> = _stateFlow.asStateFlow()

    /** `true` once [close] has been called. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Raw search-box value (untrimmed); blank means "no search". */
    val query: String get() = state.query

    /** Active folder filter, or `null` for "all favorites". */
    val folderFilter: String? get() = state.folderFilter

    /** Monotonic token of the latest search attempt or invalidation. */
    val searchGeneration: Long get() = state.searchGeneration

    /** Grouping mode shown by the page (`CONVERSATION` / `FOLDER`). */
    val groupMode: FavoriteGroupMode get() = FavoriteGroupMode.fromId(state.groupModeId)

    /** Sort order shown by the page. */
    val sortMode: FavoriteSort get() = FavoriteSort.fromId(state.sortModeId)

    /** Raw grouping-mode id from the snapshot. */
    val groupModeId: String get() = state.groupModeId

    /** Raw sort-order id from the snapshot. */
    val sortModeId: String get() = state.sortModeId

    /** Collapsed group keys in first-collapse order (empty = all expanded). */
    val collapsedGroupKeys: List<String> get() = state.collapsedGroupKeys

    /**
     * Whether the group identified by the composite [key]
     * (`"${groupModeId}:${groupKey}"`) is collapsed. A key that was never
     * recorded is expanded: the default for every group.
     */
    fun isGroupCollapsed(key: String): Boolean = state.collapsedGroupKeys.contains(key)

    private fun publish(next: FavoritesUiStateDto) {
        state = next
        _stateFlow.value = next
    }

    private fun reduce(event: FavoritesUiEvent): FavoritesUiStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = FavoritesUiMachine.apply(state, event)
        publish(next)
        next
    }

    /**
     * Applies one JSON event (`{"type":"..."}`, the documented wire shape of
     * the former `FavoritesUiEvent`) and publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or the
     *   event JSON is malformed / has an unknown `type` / a missing or
     *   wrong-typed field. In that case [state] is unchanged. A well-formed
     *   event whose id is invalid (for example `setGroupMode` with a bogus id)
     *   is ignored and returns the unchanged snapshot, matching the former
     *   Rust semantics.
     */
    fun dispatch(eventJson: String): FavoritesUiStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val event = FavoritesUiMachine.parseEvent(eventJson) ?: return null
        val next = FavoritesUiMachine.apply(state, event)
        publish(next)
        next
    }

    /**
     * Snapshot to persist (for example in `rememberSaveable`). While open this
     * encodes the current state; after [close] it re-encodes the last published
     * [state] so a save during disposal is still valid.
     */
    fun saveJson(): String = synchronized(lock) {
        FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), state)
    }

    /** Releases the controller. Idempotent; subsequent dispatches return `null`; last state stays readable. */
    override fun close() {
        synchronized(lock) { closedFlag = true }
    }

    // ── Favorites-page events ────────────────────────────────────────────────

    /**
     * `updateQuery`: the search box changed. Stores the raw value verbatim and
     * **always** bumps the generation — including for a value equal to the
     * stored query, because the old `updateQuery` always cancelled the
     * in-flight job and called `refreshSearch()`. The folder filter is
     * untouched. The caller starts exactly one database search for the returned
     * generation (it must not also call [refresh], or one keystroke would
     * consume two generations).
     */
    fun updateQuery(value: String): FavoritesUiStateDto? =
        reduce(FavoritesUiEvent.UpdateQuery(value))

    /**
     * `selectFolder`: the folder chip changed; `null` selects "all favorites".
     * A blank id normalizes to `null`; non-blank ids are kept verbatim. Does
     * **not** bump the generation and does not re-query, so an in-flight search
     * for the same query stays valid.
     */
    fun selectFolder(id: String?): FavoritesUiStateDto? =
        reduce(FavoritesUiEvent.SelectFolder(id))

    /**
     * `folderDeleted`: a folder was removed. Clears the filter only when it
     * points at [id], preserves the query, and always bumps the generation so
     * requests started before the deletion are stale. The caller still
     * dispatches [refresh] to run the replacement search.
     */
    fun folderDeleted(id: String): FavoritesUiStateDto? =
        reduce(FavoritesUiEvent.FolderDeleted(id))

    /**
     * `refreshSearch`: re-run the current query (after a favorite, folder or
     * note mutation). Keeps `query` and `folderFilter` verbatim and always
     * bumps the generation — even on a blank query.
     */
    fun refresh(): FavoritesUiStateDto? = reduce(FavoritesUiEvent.RefreshSearch)

    /**
     * `hydratePreferences`: the settings flow arrived (initial read, own-write
     * echo or an external settings change). Both fields are adopted; a blank or
     * unknown id falls back to that field's default. Never touches `query` /
     * `folderFilter` and never bumps [searchGeneration]. Hydrating the values
     * already stored leaves the snapshot equal and dispatches no write-back.
     */
    fun hydratePreferences(
        groupMode: FavoriteGroupMode,
        sortMode: FavoriteSort,
    ): FavoritesUiStateDto? = reduce(
        FavoritesUiEvent.HydratePreferences(groupMode.id, sortMode.id),
    )

    /**
     * `setGroupMode`: optimistic local grouping choice. The enum only carries
     * valid ids, so this always applies; the caller persists it to
     * `SettingsStore` afterwards. Does not touch the sort order, query, folder
     * filter or search generation.
     */
    fun setGroupMode(mode: FavoriteGroupMode): FavoritesUiStateDto? =
        reduce(FavoritesUiEvent.SetGroupMode(mode.id))

    /**
     * `setSortMode`: optimistic local sort choice. The enum only carries valid
     * ids, so this always applies; the caller persists it to `SettingsStore`
     * afterwards. Does not touch the grouping mode, query, folder filter or
     * search generation.
     */
    fun setSortMode(sort: FavoriteSort): FavoritesUiStateDto? =
        reduce(FavoritesUiEvent.SetSortMode(sort.id))

    /**
     * `toggleGroupCollapsed`: the group header was tapped. A non-blank key
     * already collapsed is removed (expanded); a non-blank key not yet
     * collapsed is appended (collapsed), keeping first-collapse order. Blank
     * keys are ignored (same snapshot returned, no error). Never bumps
     * [searchGeneration] and never touches the query, folder filter or
     * preferences.
     */
    fun toggleGroupCollapsed(key: String): FavoritesUiStateDto? =
        reduce(FavoritesUiEvent.ToggleGroupCollapsed(key))

    /**
     * `clearCollapsedGroups`: expand every group. Only empties
     * `collapsedGroupKeys`; never bumps [searchGeneration]. The page does not
     * call this; it is a reset hook for callers.
     */
    fun clearCollapsedGroups(): FavoritesUiStateDto? =
        reduce(FavoritesUiEvent.ClearCollapsedGroups)

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the defaults instead of failing.
         */
        fun restore(savedJson: String?): FavoritesUiController = FavoritesUiController(savedJson)
    }
}
