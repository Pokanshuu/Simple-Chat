package com.simplechat.app.ui.favorites

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import com.simplechat.app.data.NativeCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable favorites-page UI snapshot owned and produced by Rust
 * (`chat_ui::favorites_ui::FavoritesUiState`).
 *
 * Property order and defaults are aligned with the Rust struct: encoding the
 * default DTO is byte-identical to the native default snapshot (locked by
 * `FavoritesUiControllerTest` and `favorites_ui.rs`). All fields are read-only;
 * the only way to change them is dispatching an event through
 * [FavoritesUiController], which returns a fresh native snapshot.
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
 *   state (a missing key meant expanded), so this is an ordered, duplicate-free
 *   list of collapsed composite keys (`"${groupModeId}:${groupKey}"`) — not a
 *   boolean map. Default `[]` = every group expanded.
 *
 * The results payload (`List<FavoriteEntity>?`) deliberately stays in Kotlin:
 * Rust only knows the query, the filter, how many searches were started and
 * the two preference ids shown by the page, plus the collapsed group keys.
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
 * JSON dialect shared with Rust. `encodeDefaults` and `explicitNulls` keep
 * default fields (including `"folderFilter":null`) on the wire so the Kotlin
 * default encodes exactly like the Rust default; `ignoreUnknownKeys` lets an
 * older Kotlin layer read snapshots after Rust adds fields.
 */
internal val FavoritesUiJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust favorites-page UI state
 * (`chat_ui::favorites_ui::FavoritesUiState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event, and publishes the
 * snapshot Rust returns. `query`, `folderFilter`, `searchGeneration`,
 * `groupModeId`, `sortModeId` and `collapsedGroupKeys` live only in Rust;
 * nothing here retains a second Kotlin state machine, an Android `Context`,
 * `ViewModel` or `Activity`.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so reading it inside
 * composition subscribes the composable to Rust snapshot changes.
 * [stateFlow] is the same snapshot as a `StateFlow`, updated **synchronously**
 * by [dispatch] (and once from the initial native snapshot in `init`). Both
 * change only after a successful dispatch; a closed controller or a rejected
 * event leaves them untouched. `FavoritesViewModel` exposes `query`,
 * `folderFilter`, `groupMode` and `sortMode` getters over [state] so
 * `FavoritesScreen` keeps its existing `vm.*` reads (and recomposes when the
 * snapshot changes).
 *
 * ### Side effects Rust cannot perform
 * Rust owns only the search/filter state. Calling
 * `ChatRepository.searchFavorites`, cancelling the previous coroutine, keeping
 * the `results` payload and deciding whether a database answer may replace it
 * stay in `FavoritesViewModel`. Persisting `groupMode` / `sortMode` to
 * `SettingsStore` and feeding the settings flow back into
 * [hydratePreferences] stay in the ViewModel too; Rust never touches
 * settings. `ensureDefault` and every folder/favorite mutation stay in Kotlin
 * as well.
 *
 * ### Preferences
 * `setGroupMode` / `setSortMode` are optimistic local choices: a valid id is
 * applied immediately (and never touches the query, folder filter or search
 * generation). A blank or unknown id is ignored by Rust, not coerced.
 * [hydratePreferences] adopts the stored settings pair — each field falls
 * back to its own default (`CONVERSATION` / `NEWEST`) when the id is missing,
 * blank or unknown — and is how the settings flow stays authoritative after
 * the initial load, after an own-write echo and after an external settings
 * change. Hydrating the values already stored is a no-op, and hydrating never
 * writes settings back, so there is no echo loop.
 *
 * ### Collapsed groups
 * Groups are keyed by `"${groupMode.id}:${group.key}"` (for example
 * `"CONVERSATION:c1"`, `"FOLDER:f1"` or `"FOLDER:__unfiled__"`), exactly like
 * the old `remember` map. `toggleGroupCollapsed(key)` appends a non-blank key
 * that is not collapsed yet (collapses it) and removes a non-blank key that is
 * already in the list (expands it); blank keys are ignored by Rust, and
 * non-blank keys are kept verbatim. [isGroupCollapsed] is a pure read over the
 * snapshot (`false` = expanded = the default). Neither toggling nor
 * [clearCollapsedGroups] touches the query, folder filter, preferences or
 * search generation, so collapsing a group never invalidates an in-flight
 * search. Keys survive search/filter/preference changes and restore, like the
 * old map did inside one composition.
 *
 * ### Generations
 * `updateQuery` bumps [FavoritesUiStateDto.searchGeneration] **every** time,
 * even for a value equal to the stored query (the old `updateQuery` always
 * called `refreshSearch`). `refreshSearch` always bumps it as well, even on a
 * blank query. `folderDeleted` bumps it and then the ViewModel's follow-up
 * `refreshSearch` bumps it again. `selectFolder` never bumps it: selecting a
 * folder only filters the already-loaded list, exactly like the old
 * `selectFolder(id) { folderFilter = id }`.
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
 * controller never affects another favorites, history-search, selection,
 * share-selection, shell or composer controller. [saveJson] and [restore] are
 * available for callers that want to survive recreation; the favorites page
 * does not persist this snapshot today (the old `query` / `folderFilter` were
 * not saved either). `groupModeId` / `sortModeId` are persisted separately in
 * `SettingsStore` by the ViewModel and re-hydrated from the settings flow on
 * every start, so a controller restored from default does not lose them.
 * `collapsedGroupKeys` are not persisted anywhere: like the old `remember`
 * map they start expanded again after the ViewModel is gone, but they now
 * survive leaving and re-entering the favorites page (and rotation) for as
 * long as the ViewModel lives.
 *
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * construction throws a clear [IllegalStateException] instead of silently
 * keeping a second Kotlin state machine in sync. Corrupt or incompatible
 * restore JSON is *not* an error: Rust starts from `Default` so a stale saved
 * state never blocks startup.
 */
class FavoritesUiController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: FavoritesUiStateDto by mutableStateOf(FavoritesUiStateDto())
        private set

    private val _stateFlow = MutableStateFlow(FavoritesUiStateDto())

    /** The same snapshot as [state], for `Flow`/`StateFlow` consumers. */
    val stateFlow: StateFlow<FavoritesUiStateDto> = _stateFlow.asStateFlow()

    init {
        check(NativeCore.enabled) {
            "FavoritesUiController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The favorites-page UI state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.favoritesUiNew(restoreJson)
        check(created != 0L) {
            "NativeCore.favoritesUiNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.favoritesUiSnapshot(created)
                ?: error("NativeCore.favoritesUiSnapshot returned null for a fresh handle")
            publish(FavoritesUiJson.decodeFromString(FavoritesUiStateDto.serializer(), snapshot))
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after favoritesUiNew.
            NativeCore.favoritesUiFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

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

    /** Raw grouping-mode id from the Rust snapshot. */
    val groupModeId: String get() = state.groupModeId

    /** Raw sort-order id from the Rust snapshot. */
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

    /**
     * Applies one JSON event (`{"type":"..."}`, see
     * `chat_ui::favorites_ui::FavoritesUiEvent`) and publishes the resulting
     * snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): FavoritesUiStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.favoritesUiDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = FavoritesUiJson.decodeFromString(FavoritesUiStateDto.serializer(), snapshot)
                publish(next)
                next
            }
        }
    }

    /**
     * Snapshot to persist (for example in `rememberSaveable`). Uses the
     * authoritative Rust snapshot while open; after [close] it re-encodes the
     * last published [state] so a save during disposal is still valid.
     */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.favoritesUiSnapshot(current) else null
        snapshot ?: FavoritesUiJson.encodeToString(FavoritesUiStateDto.serializer(), state)
    }

    /** Releases the native handle. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            previous
        }
        if (current != 0L) {
            NativeCore.favoritesUiFree(current)
        }
    }

    // ── Favorites-page events ────────────────────────────────────────────────

    /**
     * `{"type":"updateQuery","value":"..."}`: the search box changed. Stores
     * the raw value verbatim and **always** bumps the generation — including
     * for a value equal to the stored query, because the old `updateQuery`
     * always cancelled the in-flight job and called `refreshSearch()`. The
     * folder filter is untouched. The caller starts exactly one database
     * search for the returned generation (it must not also call [refresh], or
     * one keystroke would consume two generations).
     */
    fun updateQuery(value: String): FavoritesUiStateDto? =
        dispatch(favoritesUiEvent("updateQuery") { put("value", value) })

    /**
     * `{"type":"selectFolder","id":...}`: the folder chip changed; `null`
     * selects "all favorites". A blank id normalizes to `null` in Rust;
     * non-blank ids are kept verbatim. Does **not** bump the generation and
     * does not re-query: the old `selectFolder` only changed the local filter,
     * so an in-flight search for the same query stays valid.
     */
    fun selectFolder(id: String?): FavoritesUiStateDto? =
        dispatch(favoritesUiEvent("selectFolder") { put("id", id?.let(::JsonPrimitive) ?: JsonNull) })

    /**
     * `{"type":"folderDeleted","id":"..."}`: a folder was removed. Clears the
     * filter only when it points at `id` (another filter is kept), preserves
     * the query, and always bumps the generation so requests started before
     * the deletion are stale. The caller still dispatches [refresh] to run the
     * replacement search for the current query.
     */
    fun folderDeleted(id: String): FavoritesUiStateDto? =
        dispatch(favoritesUiEvent("folderDeleted") { put("id", id) })

    /**
     * `{"type":"refreshSearch"}`: re-run the current query (after a favorite,
     * folder or note mutation). Keeps `query` and `folderFilter` verbatim,
     * always bumps the generation — even on a blank query — and returns the
     * snapshot whose generation must be captured for the new search.
     */
    fun refresh(): FavoritesUiStateDto? = dispatch(favoritesUiEvent("refreshSearch"))

    /**
     * `{"type":"hydratePreferences","groupModeId":"...","sortModeId":"..."}`:
     * the settings flow arrived (initial read, own-write echo or an external
     * settings change). Both fields are adopted; Rust falls back to the default
     * of a field whose id is blank or unknown. Never touches `query` /
     * `folderFilter` and never bumps [searchGeneration]. Hydrating the values
     * already stored leaves the snapshot equal and dispatches no write-back.
     */
    fun hydratePreferences(
        groupMode: FavoriteGroupMode,
        sortMode: FavoriteSort,
    ): FavoritesUiStateDto? =
        dispatch(favoritesUiEvent("hydratePreferences") {
            put("groupModeId", groupMode.id)
            put("sortModeId", sortMode.id)
        })

    /**
     * `{"type":"setGroupMode","id":"..."}`: optimistic local grouping choice.
     * The enum only carries valid ids, so this always applies; the caller
     * persists it to `SettingsStore` afterwards. Does not touch the sort order,
     * query, folder filter or search generation.
     */
    fun setGroupMode(mode: FavoriteGroupMode): FavoritesUiStateDto? =
        dispatch(favoritesUiEvent("setGroupMode") { put("id", mode.id) })

    /**
     * `{"type":"setSortMode","id":"..."}`: optimistic local sort choice. The
     * enum only carries valid ids, so this always applies; the caller persists
     * it to `SettingsStore` afterwards. Does not touch the grouping mode,
     * query, folder filter or search generation.
     */
    fun setSortMode(sort: FavoriteSort): FavoritesUiStateDto? =
        dispatch(favoritesUiEvent("setSortMode") { put("id", sort.id) })

    /**
     * `{"type":"toggleGroupCollapsed","key":"..."}`: the group header was
     * tapped. A non-blank key already collapsed is removed (expanded); a
     * non-blank key not yet collapsed is appended (collapsed), keeping
     * first-collapse order. Blank keys are ignored by Rust (same snapshot
     * returned, no error). Never bumps [searchGeneration] and never touches
     * the query, folder filter or preferences.
     */
    fun toggleGroupCollapsed(key: String): FavoritesUiStateDto? =
        dispatch(favoritesUiEvent("toggleGroupCollapsed") { put("key", key) })

    /**
     * `{"type":"clearCollapsedGroups"}`: expand every group. Only empties
     * `collapsedGroupKeys`; never bumps [searchGeneration]. The page does not
     * call this (the old map was never cleared on filter/group/search changes
     * either), it is a reset hook for callers.
     */
    fun clearCollapsedGroups(): FavoritesUiStateDto? =
        dispatch(favoritesUiEvent("clearCollapsedGroups"))

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the Rust defaults instead of failing.
         */
        fun restore(savedJson: String?): FavoritesUiController = FavoritesUiController(savedJson)
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `FavoritesUiEvent` expects. `buildJsonObject` is used
 * instead of serializing a Kotlin event class so the wire names are visible at
 * each call site and cannot drift through serializer defaults.
 */
private fun favoritesUiEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()
