package com.simplechat.app.ui.history

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable history-search page snapshot owned and produced by Rust
 * (`chat_ui::history_search::HistorySearchState`).
 *
 * Property order and defaults are aligned with the Rust struct: encoding the
 * default DTO is byte-identical to the native default snapshot (locked by
 * `HistorySearchControllerTest` and `history_search.rs`). All fields are
 * read-only; the only way to change them is dispatching an event through
 * [HistorySearchController], which returns a fresh native snapshot.
 *
 * Field mapping to the state `HistoryViewModel` used to own locally:
 * - [query] ↔ the old `SearchPage.query` / `query` getter (raw, untrimmed)
 * - [limit] ↔ the old `searchLimit` (`100`, then `+100` per load-more)
 * - [isLoading] / [hasMore] / [failed] ↔ the matching `SearchPage` flags
 * - [generation] ↔ no Kotlin counterpart; the token that makes results from a
 *   superseded query / load-more / options re-search stale
 *
 * The hits payload (`List<ConversationSearchHit>`) deliberately stays in
 * Kotlin: Rust only knows how many rows were fetched and whether there were
 * more than `limit`.
 */
@Serializable
data class HistorySearchStateDto(
    val query: String = "",
    val limit: Int = 100,
    val isLoading: Boolean = false,
    val hasMore: Boolean = false,
    val failed: Boolean = false,
    val generation: Long = 0L,
)

/**
 * JSON dialect shared with Rust. `encodeDefaults` keeps default fields on the
 * wire (so the Kotlin default encodes exactly like the Rust default);
 * `ignoreUnknownKeys` lets an older Kotlin layer read snapshots after Rust adds
 * fields.
 */
internal val HistorySearchJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust history-search page lifecycle
 * (`chat_ui::history_search::HistorySearchState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event, and publishes the
 * snapshot Rust returns. The page size, loading/error flags and the staleness
 * rules live only in Rust; nothing here retains a second Kotlin state machine,
 * an Android `Context`, `ViewModel` or `Activity`.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so reading it inside
 * composition subscribes the composable to Rust snapshot changes.
 * [stateFlow] is the same snapshot as a `StateFlow`, updated **synchronously**
 * by [dispatch] (and once from the initial native snapshot in `init`) for
 * non-composable consumers such as `HistoryViewModel`'s page projection.
 * Both change only after a successful dispatch; a closed controller or a
 * rejected event leaves them untouched.
 *
 * ### Side effects Rust cannot perform
 * Rust owns only the page lifecycle. Reading the current search options from
 * `SettingsStore`, the 180 ms debounce, cancelling the previous coroutine,
 * calling `ChatRepository.searchConversations`, keeping the hits payload and
 * deciding whether a stale generation may touch those hits stay in
 * `HistoryViewModel`.
 *
 * ### Generations
 * `updateQuery`, `loadMore` and `restart` each bump [HistorySearchStateDto.generation].
 * Kotlin captures the generation of the snapshot it launches a request for and
 * submits the database outcome with [results] / [failed]. Rust only applies an
 * outcome whose generation is still current; for a stale outcome it returns
 * the **unchanged** current snapshot (not `null`), so Kotlin compares
 * `snapshot.generation` with the captured one and skips its hits commit.
 *
 * ### Lifecycle
 * `HistoryViewModel` creates one and closes it in `onCleared` together with its
 * selection controller. [close] is idempotent and safe to call from any thread;
 * a closed controller rejects further dispatches (`null`) and keeps returning
 * its last [state] / [saveJson] so a late commit cannot crash or resurrect
 * state. Closing one controller never affects another search, selection or
 * share-selection controller. [saveJson] and [restore] are available for
 * callers that want to survive recreation; the search page itself does not
 * persist today (the old `searchLimit`/`query` were not saved either).
 *
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * construction throws a clear [IllegalStateException] instead of silently
 * keeping a second Kotlin state machine in sync. Corrupt or incompatible restore
 * JSON is *not* an error: Rust starts from `Default` so a stale saved state
 * never blocks startup.
 */
class HistorySearchController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: HistorySearchStateDto by mutableStateOf(HistorySearchStateDto())
        private set

    private val _stateFlow = MutableStateFlow(HistorySearchStateDto())

    /** The same snapshot as [state], for `Flow`/`StateFlow` consumers. */
    val stateFlow: StateFlow<HistorySearchStateDto> = _stateFlow.asStateFlow()

    init {
        check(NativeCore.enabled) {
            "HistorySearchController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The history search lifecycle lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.historySearchNew(restoreJson)
        check(created != 0L) {
            "NativeCore.historySearchNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.historySearchSnapshot(created)
                ?: error("NativeCore.historySearchSnapshot returned null for a fresh handle")
            publish(HistorySearchJson.decodeFromString(HistorySearchStateDto.serializer(), snapshot))
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after historySearchNew.
            NativeCore.historySearchFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Raw search-box value (untrimmed); blank means "no search". */
    val query: String get() = state.query

    /** Current page size (`100`, `200`, ...); owned by Rust. */
    val limit: Int get() = state.limit

    /** `true` while a request for the current generation is in flight. */
    val isLoading: Boolean get() = state.isLoading

    /** `true` when the last accepted page had more rows than `limit`. */
    val hasMore: Boolean get() = state.hasMore

    /** `true` when the last attempt failed. */
    val failed: Boolean get() = state.failed

    /** Monotonic token of the current attempt; submit it with `results`/`failed`. */
    val generation: Long get() = state.generation

    private fun publish(next: HistorySearchStateDto) {
        state = next
        _stateFlow.value = next
    }

    /**
     * Applies one JSON event (`{"type":"..."}`, see
     * `chat_ui::history_search::HistorySearchEvent`) and publishes the resulting
     * snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged. A well-formed but ignored
     *   event (stale generation, `loadMore` without `hasMore`, ...) returns the
     *   unchanged snapshot.
     */
    fun dispatch(eventJson: String): HistorySearchStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.historySearchDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = HistorySearchJson.decodeFromString(HistorySearchStateDto.serializer(), snapshot)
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
        val snapshot = if (current != 0L) NativeCore.historySearchSnapshot(current) else null
        snapshot ?: HistorySearchJson.encodeToString(HistorySearchStateDto.serializer(), state)
    }

    /** Releases the native handle. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            previous
        }
        if (current != 0L) {
            NativeCore.historySearchFree(current)
        }
    }

    // ── History-search events ────────────────────────────────────────────────

    /**
     * `{"type":"updateQuery","value":"..."}`: the search box changed. A value
     * equal to [state]`?.query` is a no-op; any other value replaces the query
     * verbatim, resets the page size to 100, clears `hasMore`/`failed`, bumps
     * the generation and sets `isLoading` to whether the value has non-blank
     * content. Blank values produce the idle empty page. The caller still has
     * to launch the database search for the returned generation.
     */
    fun updateQuery(value: String): HistorySearchStateDto? =
        dispatch(historySearchEvent("updateQuery") { put("value", value) })

    /**
     * `{"type":"loadMore"}`: ask for the next page. Ignored unless the query is
     * non-blank, `hasMore` is set and the page is idle; otherwise `limit` grows
     * by 100, `isLoading` becomes `true`, a previous failure is cleared and the
     * generation is bumped. The caller launches the search for the new limit
     * and generation.
     */
    fun loadMore(): HistorySearchStateDto? = dispatch(historySearchEvent("loadMore"))

    /**
     * `{"type":"results","generation":N,"received":M}`: the database answered
     * with [received] rows fetched for the `limit + 1` lookahead. Only accepted
     * when [generation] is the current generation and the query is non-blank;
     * then `isLoading = false`, `failed = false` and `hasMore = received > limit`.
     * Stale generations are ignored and come back as the unchanged snapshot.
     */
    fun results(generation: Long, received: Int): HistorySearchStateDto? =
        dispatch(historySearchEvent("results") {
            put("generation", generation)
            put("received", received)
        })

    /**
     * `{"type":"failed","generation":N,"keepHits":...}`: the database read for
     * [generation] failed. Only accepted when [generation] is current and the
     * query is non-blank; then `isLoading = false` and `failed = true`.
     * [keepHits] says whether Kotlin is keeping the already-shown hits: `true`
     * (a failed load-more) preserves `hasMore` so the page can be retried;
     * `false` (the default, a plain failed page) clears it.
     */
    fun failed(generation: Long, keepHits: Boolean = false): HistorySearchStateDto? =
        dispatch(historySearchEvent("failed") {
            put("generation", generation)
            put("keepHits", keepHits)
        })

    /**
     * `{"type":"restart","keepHits":...}`: re-run the same query (search options
     * changed, or retry a failed search). Keeps `query` and the current `limit`,
     * bumps the generation and sets `isLoading = true`. [keepHits]` = false`
     * (the default, used when options change) clears `hasMore`/`failed` like
     * the old `SearchPage(query, isLoading = true)`, and the caller drops the
     * hits; `true` (a retry that keeps the page) preserves `hasMore` and only
     * clears `failed`. A blank query has nothing to run and normalizes to the
     * idle blank page.
     */
    fun restart(keepHits: Boolean = false): HistorySearchStateDto? =
        dispatch(historySearchEvent("restart") { put("keepHits", keepHits) })

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the Rust defaults instead of failing.
         */
        fun restore(savedJson: String?): HistorySearchController = HistorySearchController(savedJson)
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `HistorySearchEvent` expects. `buildJsonObject` is used
 * instead of serializing a Kotlin event class so the wire names are visible at
 * each call site and cannot drift through serializer defaults.
 */
private fun historySearchEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()
