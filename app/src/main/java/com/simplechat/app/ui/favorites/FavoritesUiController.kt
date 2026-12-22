package com.simplechat.app.ui.favorites

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
 *
 * The results payload (`List<FavoriteEntity>?`) deliberately stays in Kotlin:
 * Rust only knows the query, the filter and how many searches were started.
 */
@Serializable
data class FavoritesUiStateDto(
    val query: String = "",
    val folderFilter: String? = null,
    val searchGeneration: Long = 0L,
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
 * snapshot Rust returns. `query`, `folderFilter` and `searchGeneration` live
 * only in Rust; nothing here retains a second Kotlin state machine, an Android
 * `Context`, `ViewModel` or `Activity`.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so reading it inside
 * composition subscribes the composable to Rust snapshot changes.
 * [stateFlow] is the same snapshot as a `StateFlow`, updated **synchronously**
 * by [dispatch] (and once from the initial native snapshot in `init`). Both
 * change only after a successful dispatch; a closed controller or a rejected
 * event leaves them untouched. `FavoritesViewModel` exposes `query` /
 * `folderFilter` getters over [state] so `FavoritesScreen` keeps its existing
 * `vm.query` / `vm.folderFilter` reads.
 *
 * ### Side effects Rust cannot perform
 * Rust owns only the search/filter state. Calling
 * `ChatRepository.searchFavorites`, cancelling the previous coroutine, keeping
 * the `results` payload and deciding whether a database answer may replace it
 * stay in `FavoritesViewModel`. `groupMode` / `sortMode` remain `StateFlow`s
 * derived from `SettingsStore`. `ensureDefault` and every folder/favorite
 * mutation stay in Kotlin too.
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
 * does not persist this state today (the old `query` / `folderFilter` were not
 * saved either).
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
                "(RUST_ENABLED=false). The favorites-page search state lives in Rust and is not duplicated in Kotlin."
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
