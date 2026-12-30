package com.simplechat.app.ui.history

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable history-search page snapshot produced by the pure Kotlin state
 * machine in [HistorySearchState.kt] (formerly
 * `chat_ui::history_search::HistorySearchState`).
 *
 * Property order and defaults are aligned with the former Rust struct: encoding
 * the default DTO is byte-identical to the historical default snapshot (locked
 * by `HistorySearchControllerTest`), so saved state written by older builds
 * still restores. All fields are read-only; the only way to change them is
 * applying a [HistorySearchEvent] through [HistorySearchController], which
 * returns a fresh snapshot.
 *
 * Field mapping to the state `HistoryViewModel` used to own locally:
 * - [query] ↔ the old `SearchPage.query` / `query` getter (raw, untrimmed)
 * - [limit] ↔ the old `searchLimit` (`100`, then `+100` per load-more)
 * - [isLoading] / [hasMore] / [failed] ↔ the matching `SearchPage` flags
 * - [generation] ↔ no Kotlin counterpart; the token that makes results from a
 *   superseded query / load-more / options re-search stale
 *
 * The hits payload (`List<ConversationSearchHit>`) deliberately stays in
 * Kotlin: the state machine only knows how many rows were fetched and whether
 * there were more than `limit`.
 */
@Serializable
data class HistorySearchStateDto(
    val query: String = "",
    val limit: Int = HISTORY_SEARCH_PAGE_SIZE,
    val isLoading: Boolean = false,
    val hasMore: Boolean = false,
    val failed: Boolean = false,
    val generation: Long = 0L,
)

/**
 * JSON dialect of saved snapshots. `encodeDefaults` keeps default fields on the
 * wire (so the Kotlin default encodes exactly like the former Rust default);
 * `ignoreUnknownKeys` lets an older Kotlin layer read snapshots written after
 * new fields were added.
 */
internal val HistorySearchJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the history-search page lifecycle.
 *
 * This used to be a thin wrapper around the Rust `chat_ui::history_search`
 * state machine and a JNI handle. The state machine now lives in Kotlin
 * ([HistorySearchEvent], [apply], [normalized]); the controller keeps one
 * immutable [HistorySearchStateDto] snapshot in a Compose `mutableStateOf`,
 * turns each semantic method into a typed event and publishes the resulting
 * snapshot. Nothing here retains a second state machine, an Android `Context`,
 * `ViewModel`, `Activity` or native handle.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so reading it inside
 * composition subscribes the composable to snapshot changes. [stateFlow] is the
 * same snapshot as a `StateFlow`, updated **synchronously** by a successful
 * dispatch for non-composable consumers such as `HistoryViewModel`'s page
 * projection. Both change only after a successful dispatch; a closed controller
 * or a rejected event leaves them untouched.
 *
 * ### Side effects the state machine cannot perform
 * It owns only the page lifecycle. Reading the current search options from
 * `SettingsStore`, the 180 ms debounce, cancelling the previous coroutine,
 * calling `ChatRepository.searchConversations`, keeping the hits payload and
 * deciding whether a stale generation may touch those hits stay in
 * `HistoryViewModel`.
 *
 * ### Generations
 * `updateQuery`, `loadMore` and `restart` each bump [HistorySearchStateDto.generation].
 * Kotlin captures the generation of the snapshot it launches a request for and
 * submits the database outcome with [results] / [failed]. The state machine
 * only applies an outcome whose generation is still current; for a stale
 * outcome it returns the **unchanged** current snapshot (not `null`), so Kotlin
 * compares `snapshot.generation` with the captured one and skips its hits
 * commit.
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
 * ### Restore
 * Corrupt or incompatible restore JSON is *not* an error: the controller starts
 * from defaults so a stale saved state never blocks startup.
 */
class HistorySearchController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] has been called; never reused. */
    private var closedFlag = false

    /** Latest immutable snapshot. */
    var state: HistorySearchStateDto by mutableStateOf(restoreHistorySearchState(restoreJson))
        private set

    private val _stateFlow = MutableStateFlow(state)

    /** The same snapshot as [state], for `Flow`/`StateFlow` consumers. */
    val stateFlow: StateFlow<HistorySearchStateDto> = _stateFlow.asStateFlow()

    /** `true` once [close] has released this controller (idempotent). */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Raw search-box value (untrimmed); blank means "no search". */
    val query: String get() = state.query

    /** Current page size (`100`, `200`, ...). */
    val limit: Int get() = state.limit

    /** `true` while a request for the current generation is in flight. */
    val isLoading: Boolean get() = state.isLoading

    /** `true` when the last accepted page had more rows than `limit`. */
    val hasMore: Boolean get() = state.hasMore

    /** `true` when the last attempt failed. */
    val failed: Boolean get() = state.failed

    /** Monotonic token of the current attempt; submit it with `results`/`failed`. */
    val generation: Long get() = state.generation

    private fun publishLocked(next: HistorySearchStateDto): HistorySearchStateDto {
        state = next
        _stateFlow.value = next
        return next
    }

    /**
     * Applies one JSON event (`{"type":"..."}`, see [HistorySearchEvent]) and
     * publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or the
     *   event is rejected (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged. A well-formed but ignored
     *   event (stale generation, `loadMore` without `hasMore`, ...) returns the
     *   unchanged snapshot.
     */
    fun dispatch(eventJson: String): HistorySearchStateDto? = synchronized(lock) {
        if (closedFlag) {
            null
        } else {
            val event = parseHistorySearchEvent(eventJson)
            if (event == null) null else publishLocked(state.apply(event))
        }
    }

    /**
     * Snapshot to persist (for example in `rememberSaveable`). Encodes the
     * current [state]; after [close] it re-encodes the last published [state]
     * so a save during disposal is still valid.
     */
    fun saveJson(): String = synchronized(lock) {
        HistorySearchJson.encodeToString(HistorySearchStateDto.serializer(), state)
    }

    /**
     * Releases this controller. Idempotent; subsequent dispatches return `null`
     * while the last published snapshot stays readable, saveable and on
     * [stateFlow].
     */
    override fun close() {
        synchronized(lock) { closedFlag = true }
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
        dispatchEvent(HistorySearchEvent.UpdateQuery(value))

    /**
     * `{"type":"loadMore"}`: ask for the next page. Ignored unless the query is
     * non-blank, `hasMore` is set and the page is idle; otherwise `limit` grows
     * by 100, `isLoading` becomes `true`, a previous failure is cleared and the
     * generation is bumped. The caller launches the search for the new limit
     * and generation.
     */
    fun loadMore(): HistorySearchStateDto? = dispatchEvent(HistorySearchEvent.LoadMore)

    /**
     * `{"type":"results","generation":N,"received":M}`: the database answered
     * with [received] rows fetched for the `limit + 1` lookahead. Only accepted
     * when [generation] is the current generation and the query is non-blank;
     * then `isLoading = false`, `failed = false` and `hasMore = received > limit`.
     * Stale generations are ignored and come back as the unchanged snapshot.
     * Negative generations/received counts are rejected (`null`), matching the
     * former unsigned wire values.
     */
    fun results(generation: Long, received: Int): HistorySearchStateDto? {
        if (generation < 0L || received < 0) return null
        return dispatchEvent(HistorySearchEvent.Results(generation, received))
    }

    /**
     * `{"type":"failed","generation":N,"keepHits":...}`: the database read for
     * [generation] failed. Only accepted when [generation] is current and the
     * query is non-blank; then `isLoading = false` and `failed = true`.
     * [keepHits] says whether Kotlin is keeping the already-shown hits: `true`
     * (a failed load-more) preserves `hasMore` so the page can be retried;
     * `false` (the default, a plain failed page) clears it. Negative
     * generations are rejected (`null`).
     */
    fun failed(generation: Long, keepHits: Boolean = false): HistorySearchStateDto? {
        if (generation < 0L) return null
        return dispatchEvent(HistorySearchEvent.Failed(generation, keepHits))
    }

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
        dispatchEvent(HistorySearchEvent.Restart(keepHits))

    private fun dispatchEvent(event: HistorySearchEvent): HistorySearchStateDto? = synchronized(lock) {
        if (closedFlag) null else publishLocked(state.apply(event))
    }

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the defaults instead of failing.
         */
        fun restore(savedJson: String?): HistorySearchController = HistorySearchController(savedJson)

        private fun restoreHistorySearchState(savedJson: String?): HistorySearchStateDto =
            if (savedJson == null) {
                HistorySearchStateDto()
            } else {
                decodeHistorySearchState(savedJson) ?: HistorySearchStateDto()
            }
    }
}
