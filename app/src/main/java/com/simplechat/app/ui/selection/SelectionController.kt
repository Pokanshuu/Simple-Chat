package com.simplechat.app.ui.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable multi-select snapshot owned and produced by Rust
 * (`chat_ui::selection::SelectionState`).
 *
 * Property order and defaults are aligned with the Rust struct: encoding the
 * default DTO is byte-identical to the native default snapshot (locked by
 * `SelectionControllerTest` and `selection.rs`). All fields are read-only; the
 * only way to change them is dispatching an event through [SelectionController],
 * which returns a fresh native snapshot.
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
 * JSON dialect shared with Rust. `encodeDefaults` keeps default fields on the
 * wire (so the Kotlin default encodes exactly like the Rust default);
 * `ignoreUnknownKeys` lets an older Kotlin layer read snapshots after Rust adds
 * fields.
 */
internal val SelectionJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust multi-select state machine
 * (`chat_ui::selection::SelectionState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event, and publishes the
 * snapshot Rust returns. Defaults, transitions and invariants live only in
 * Rust; nothing here retains an Android `Context`, `ViewModel` or `Activity`.
 *
 * ### Reading state
 * `state` is a Compose `mutableStateOf` snapshot, so `active`, `owner` and
 * `selectedIds` below are backed by it: reading them inside composition
 * subscribes the composable to Rust snapshot changes. HistoryViewModel exposes
 * `selectionMode` / `selectedIds` getters over these properties so `RootScreen`
 * keeps its existing reads; `FavoritesScreen` derives `selectionActive` and a
 * `Set` from them. It changes only after a successful [dispatch]; a closed
 * controller or a rejected event leaves it untouched.
 *
 * ### Side effects Rust cannot perform
 * Rust owns only the selection snapshot. Pinning/deleting/assigning folders to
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
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * construction throws a clear [IllegalStateException] instead of silently
 * keeping a second Kotlin state machine in sync. Corrupt or incompatible restore
 * JSON is *not* an error: Rust starts from `Default` so a stale saved state
 * never blocks startup.
 */
class SelectionController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: SelectionStateDto by mutableStateOf(SelectionStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "SelectionController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The selection state machine lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.selectionNew(restoreJson)
        check(created != 0L) {
            "NativeCore.selectionNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.selectionSnapshot(created)
                ?: error("NativeCore.selectionSnapshot returned null for a fresh handle")
            state = SelectionJson.decodeFromString(SelectionStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after selectionNew.
            NativeCore.selectionFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Screen that owns the current session, or `""` while inactive. */
    val owner: String get() = state.owner

    /** `true` while the screen shows checkboxes and the selection bar. */
    val active: Boolean get() = state.active

    /** Selected ids in selection order; empty while inactive. */
    val selectedIds: List<String> get() = state.selectedIds

    /** Number of currently selected ids (for the count label and batch bar). */
    val count: Int get() = state.selectedIds.size

    /**
     * Applies one JSON event (`{"type":"..."}`, see `chat_ui::selection::SelectionEvent`)
     * and publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): SelectionStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.selectionDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = SelectionJson.decodeFromString(SelectionStateDto.serializer(), snapshot)
                state = next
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
        val snapshot = if (current != 0L) NativeCore.selectionSnapshot(current) else null
        snapshot ?: SelectionJson.encodeToString(SelectionStateDto.serializer(), state)
    }

    /** Releases the native handle. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            previous
        }
        if (current != 0L) {
            NativeCore.selectionFree(current)
        }
    }

    // ── Selection events ─────────────────────────────────────────────────────

    /**
     * `{"type":"enter","owner":"...","initial":...}`: open (or restart) a
     * session for [owner]. The selected list is always replaced: `[initial]`
     * when an initial id is given, `[]` otherwise. This is what a row long-press
     * ("enter with this id") and "manage selection" ("enter with none") call.
     */
    fun enter(owner: String, initial: String? = null): SelectionStateDto? =
        dispatch(selectionEvent("enter") {
            put("owner", owner)
            put("initial", initial?.let(::JsonPrimitive) ?: JsonNull)
        })

    /**
     * `{"type":"toggle","id":"..."}`: add [id] to the end of the selection or
     * remove it, keeping the order of the rest. Ignored while inactive.
     */
    fun toggle(id: String): SelectionStateDto? =
        dispatch(selectionEvent("toggle") { put("id", id) })

    /** `{"type":"exit"}`: leave selection mode and clear the ids and owner. */
    fun exit(): SelectionStateDto? = dispatch(selectionEvent("exit"))

    /**
     * `{"type":"setSelected","ids":[...]}`: replace the selection with [ids],
     * deduplicated in first-seen order (used by select-all / bulk callbacks).
     * Ignored while inactive; an empty list keeps an active session open.
     */
    fun setSelected(ids: Collection<String>): SelectionStateDto? =
        dispatch(selectionEvent("setSelected") { put("ids", jsonStrings(ids)) })

    /**
     * `{"type":"prune","validIds":[...]}`: keep only the still-valid ids, in
     * their existing order. An empty valid set clears the ids but keeps the
     * session active; call [exit] when the visible set disappears entirely.
     */
    fun prune(validIds: Collection<String>): SelectionStateDto? =
        dispatch(selectionEvent("prune") { put("validIds", jsonStrings(validIds)) })

    companion object {
        /** `owner` for the conversation drawer (`HistoryViewModel`). */
        const val OWNER_HISTORY = "history"

        /** `owner` for the favorites page (`FavoritesScreen`). */
        const val OWNER_FAVORITES = "favorites"

        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the Rust defaults instead of failing.
         */
        fun restore(savedJson: String?): SelectionController = SelectionController(savedJson)
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `SelectionEvent` expects. `buildJsonObject` is used instead
 * of serializing a Kotlin event class so the wire names are visible at each call
 * site and cannot drift through serializer defaults.
 */
private fun selectionEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()

/** Encodes a list of ids as a JSON string array for `ids` / `validIds`. */
private fun jsonStrings(values: Collection<String>): JsonArray =
    buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
