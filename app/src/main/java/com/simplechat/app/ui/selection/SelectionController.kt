package com.simplechat.app.ui.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable multi-select snapshot produced by the pure Kotlin state machine in
 * [SelectionState.kt] (formerly `chat_ui::selection::SelectionState`).
 *
 * Property order and defaults are aligned with the former Rust struct: encoding
 * the default DTO is byte-identical to the historical default snapshot (locked
 * by `SelectionControllerTest`), so saved state written by older builds still
 * restores. All fields are read-only; the only way to change them is applying a
 * [SelectionEvent] through [SelectionController], which returns a fresh
 * snapshot.
 *
 * Field mapping to the state the drawer and favorites page used to own locally:
 * - [owner] ↔ `selectionMode`'s owning screen (`history` / `favorites`)
 * - [active] ↔ `selectionMode`
 * - [selectedIds] ↔ the old `mutableStateListOf` / `Set<String>` of selected ids
 */
@Serializable
data class SelectionStateDto(
    val owner: String = "",
    val active: Boolean = false,
    val selectedIds: List<String> = emptyList(),
)

/**
 * JSON dialect of saved snapshots. `encodeDefaults` keeps default fields on the
 * wire (so the Kotlin default encodes exactly like the former Rust default);
 * `ignoreUnknownKeys` lets an older Kotlin layer read snapshots written after
 * new fields were added.
 */
internal val SelectionJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the multi-select state machine.
 *
 * This used to be a thin wrapper around the Rust `chat_ui::selection` state
 * machine and a JNI handle. The state machine now lives in Kotlin
 * ([SelectionEvent], [apply], [normalized]); the controller keeps one immutable
 * [SelectionStateDto] snapshot in a Compose `mutableStateOf`, turns each
 * semantic method into a typed event and publishes the resulting snapshot.
 * Nothing here retains an Android `Context`, `ViewModel`, `Activity` or native
 * handle.
 *
 * ### Reading state
 * `state` is a Compose `mutableStateOf` snapshot, so `active`, `owner` and
 * `selectedIds` below are backed by it: reading them inside composition
 * subscribes the composable to snapshot changes. HistoryViewModel exposes
 * `selectionMode` / `selectedIds` getters over these properties so `RootScreen`
 * keeps its existing reads; `FavoritesScreen` derives `selectionActive` and a
 * `Set` from them. It changes only after a successful dispatch; a closed
 * controller or a rejected event leaves it untouched.
 *
 * ### Side effects the state machine cannot perform
 * It owns only the selection snapshot. Pinning/deleting/assigning folders to
 * the selected ids, the derived "visible items" that decide when to prune, and
 * opening dialogs stay at the call sites.
 *
 * ### Lifecycle
 * `HistoryViewModel` creates one and closes it in `onCleared`; the favorites
 * page creates one with `remember { SelectionController() }` and releases it
 * from `DisposableEffect`. Neither screen persists the snapshot today (the old
 * favorites selection was local too). [saveJson] and [restore] are available
 * for callers that want to survive recreation. [close] is idempotent and safe
 * to call from any thread; a closed controller rejects further dispatches
 * (`null`) and keeps returning its last [state] / [saveJson] so a late save
 * cannot crash. Closing one controller never affects the shell, composer or
 * another selection controller.
 *
 * ### Restore
 * Corrupt or incompatible restore JSON is *not* an error: the controller starts
 * from the defaults so a stale saved state never blocks startup.
 */
class SelectionController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] has been called; never reused. */
    private var closedFlag = false

    /** Latest immutable snapshot. */
    var state: SelectionStateDto by mutableStateOf(restoreSelectionState(restoreJson))
        private set

    /** `true` once [close] has released this controller (idempotent). */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Screen that owns the current session, or `""` while inactive. */
    val owner: String get() = state.owner

    /** `true` while the screen shows checkboxes and the selection bar. */
    val active: Boolean get() = state.active

    /** Selected ids in selection order; empty while inactive. */
    val selectedIds: List<String> get() = state.selectedIds

    /** Number of currently selected ids (for the count label and batch bar). */
    val count: Int get() = state.selectedIds.size

    /**
     * Applies one JSON event (`{"type":"..."}`, see [SelectionEvent]) and
     * publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or the
     *   event is rejected (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): SelectionStateDto? = synchronized(lock) {
        if (closedFlag) {
            null
        } else {
            val event = parseSelectionEvent(eventJson)
            if (event == null) null else publishLocked(state.apply(event))
        }
    }

    /**
     * Snapshot to persist (for example in `rememberSaveable`). Encodes the
     * current [state]; after [close] it re-encodes the last published [state]
     * so a save during disposal is still valid.
     */
    fun saveJson(): String = synchronized(lock) {
        SelectionJson.encodeToString(SelectionStateDto.serializer(), state)
    }

    /**
     * Releases this controller. Idempotent; subsequent dispatches return `null`
     * while the last published snapshot stays readable and saveable.
     */
    override fun close() {
        synchronized(lock) { closedFlag = true }
    }

    // ── Selection events ─────────────────────────────────────────────────────

    /**
     * `{"type":"enter","owner":"...","initial":...}`: open (or restart) a
     * session for [owner]. The selected list is always replaced: `[initial]`
     * when an initial id is given, `[]` otherwise. This is what a row long-press
     * ("enter with this id") and "manage selection" ("enter with none") call.
     */
    fun enter(owner: String, initial: String? = null): SelectionStateDto? =
        dispatchEvent(SelectionEvent.Enter(owner, initial))

    /**
     * `{"type":"toggle","id":"..."}`: add [id] to the end of the selection or
     * remove it, keeping the order of the rest. Ignored while inactive.
     */
    fun toggle(id: String): SelectionStateDto? =
        dispatchEvent(SelectionEvent.Toggle(id))

    /** `{"type":"exit"}`: leave selection mode and clear the ids and owner. */
    fun exit(): SelectionStateDto? = dispatchEvent(SelectionEvent.Exit)

    /**
     * `{"type":"setSelected","ids":[...]}`: replace the selection with [ids],
     * deduplicated in first-seen order (used by select-all / bulk callbacks).
     * Ignored while inactive; an empty list keeps an active session open.
     */
    fun setSelected(ids: Collection<String>): SelectionStateDto? =
        dispatchEvent(SelectionEvent.SetSelected(ids.toList()))

    /**
     * `{"type":"prune","validIds":[...]}`: keep only the still-valid ids, in
     * their existing order. An empty valid set clears the ids but keeps the
     * session active; call [exit] when the visible set disappears entirely.
     */
    fun prune(validIds: Collection<String>): SelectionStateDto? =
        dispatchEvent(SelectionEvent.Prune(validIds.toList()))

    private fun dispatchEvent(event: SelectionEvent): SelectionStateDto? = synchronized(lock) {
        if (closedFlag) null else publishLocked(state.apply(event))
    }

    private fun publishLocked(next: SelectionStateDto): SelectionStateDto {
        state = next
        return next
    }

    companion object {
        /** `owner` for the conversation drawer (`HistoryViewModel`). */
        const val OWNER_HISTORY = "history"

        /** `owner` for the favorites page (`FavoritesScreen`). */
        const val OWNER_FAVORITES = "favorites"

        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the defaults instead of failing.
         */
        fun restore(savedJson: String?): SelectionController = SelectionController(savedJson)

        private fun restoreSelectionState(savedJson: String?): SelectionStateDto =
            if (savedJson == null) SelectionStateDto() else decodeSelectionState(savedJson) ?: SelectionStateDto()
    }
}
