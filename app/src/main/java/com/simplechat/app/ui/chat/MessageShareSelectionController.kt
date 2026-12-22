package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable chat share / multi-select delete group-selection snapshot owned
 * and produced by Rust (`chat_ui::share_selection::ShareSelectionState`).
 *
 * Field order and defaults are aligned with the Rust struct: encoding the
 * default DTO is byte-identical to the native default snapshot (locked by
 * `ShareSelectionControllerTest` and `share_selection.rs`). All fields are
 * read-only; the only way to change them is dispatching an event through
 * [ShareSelectionController], which returns a fresh native snapshot.
 *
 * - [active] ↔ the old `MessageShareSelection.active` (share or delete
 *   checkboxes and action bar visible)
 * - [selectedIds] ↔ the old `Set<String>` of selected `MessageShareGroup.id`s
 */
@Serializable
data class ShareSelectionStateDto(
    val active: Boolean = false,
    val selectedIds: List<String> = emptyList(),
)

/**
 * JSON dialect shared with Rust. `encodeDefaults` keeps default fields on the
 * wire (so the Kotlin default encodes exactly like the Rust default);
 * `ignoreUnknownKeys` lets an older Kotlin layer read snapshots after Rust adds
 * fields.
 */
internal val ShareSelectionJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust chat share / multi-select delete
 * group-selection state machine (`chat_ui::share_selection::ShareSelectionState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event and publishes the
 * snapshot Rust returns. The business rules (which group a `begin` selects,
 * when `toggle`/`toggleAll`/`reconcile` change the set, dedupe and
 * normalization) live only in Rust; nothing here keeps a second Kotlin state
 * machine. Only `id`, `available` and the contained message ids ever cross the
 * bridge — message bodies and groups stay in Kotlin.
 *
 * ### Reading state
 * `state` is a Compose `mutableStateOf` snapshot, so `active`, `selectedIds` and
 * `count` below are backed by it: reading them inside composition subscribes
 * the composable to Rust snapshot changes. [MessageShareSelection] exposes the
 * same reads under its old API. `state` changes only after a successful
 * [dispatch]; a closed controller or a rejected event leaves it untouched.
 *
 * ### `close()` (release) vs `exit()` (leave selection mode)
 * Rust's `{"type":"close"}` event only resets the snapshot to inactive/empty;
 * the native handle stays alive so the next long-press can `begin` again on the
 * same remembered instance. That event is [exit], and it is what the existing
 * `MessageShareSelection.close()` calls in ChatScreen mean.
 * [close] is the [Closeable] lifecycle method: it releases the native handle
 * and resets [state] to the default snapshot. It is idempotent; after it,
 * dispatch methods return `null` and `closed` is `true`. ChatScreen releases
 * the handle from a `DisposableEffect`.
 *
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * construction throws a clear [IllegalStateException] instead of silently
 * keeping a second Kotlin state machine in sync. Corrupt or incompatible
 * restore JSON is *not* an error: Rust starts from `Default` so a stale saved
 * state never blocks startup.
 */
class ShareSelectionController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ShareSelectionStateDto by mutableStateOf(ShareSelectionStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ShareSelectionController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The share/delete group selection state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.shareSelectionNew(restoreJson)
        check(created != 0L) {
            "NativeCore.shareSelectionNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.shareSelectionSnapshot(created)
                ?: error("NativeCore.shareSelectionSnapshot returned null for a fresh handle")
            state = ShareSelectionJson.decodeFromString(ShareSelectionStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after shareSelectionNew.
            NativeCore.shareSelectionFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** `true` while the chat page shows share/delete checkboxes and its action bar. */
    val active: Boolean get() = state.active

    /** Selected group ids in the order Rust stores them; empty while inactive. */
    val selectedIds: List<String> get() = state.selectedIds

    /** Number of currently selected groups (for the delete bar count label). */
    val count: Int get() = state.selectedIds.size

    /**
     * Applies one JSON event (`{"type":"..."}`, see
     * `chat_ui::share_selection::ShareSelectionEvent`) and publishes the
     * resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): ShareSelectionStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.shareSelectionDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ShareSelectionJson.decodeFromString(ShareSelectionStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /**
     * Snapshot to persist while open. Uses the authoritative Rust snapshot;
     * after [close] it re-encodes the (default) published [state].
     */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.shareSelectionSnapshot(current) else null
        snapshot ?: ShareSelectionJson.encodeToString(ShareSelectionStateDto.serializer(), state)
    }

    /**
     * Releases the native handle and resets [state] to the default inactive
     * snapshot. Idempotent; subsequent dispatches return `null`. This is the
     * lifecycle release used by ChatScreen's `DisposableEffect` — to merely
     * leave selection mode while keeping the instance reusable, call [exit].
     */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ShareSelectionStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.shareSelectionFree(current)
        }
    }

    // ── Share/delete group selection events ──────────────────────────────────

    /**
     * `{"type":"begin","messageId":"...","groups":[{"id":"...","available":true,"messageIds":[...]}]}`:
     * long-press / enter selection on [messageId]. Rust selects exactly the
     * first available group whose messages contain [messageId] and opens the
     * session; when no available group contains it (streaming answer, deleted
     * message, missing id) the state is left unchanged — including an already
     * active selection.
     */
    fun begin(messageId: String, groups: List<MessageShareGroup>): ShareSelectionStateDto? =
        dispatch(shareSelectionEvent("begin") {
            put("messageId", messageId)
            put("groups", buildJsonArray {
                groups.forEach { group ->
                    add(buildJsonObject {
                        put("id", group.id)
                        put("available", JsonPrimitive(group.available))
                        put("messageIds", jsonStrings(group.messages.map { it.id }))
                    })
                }
            })
        })

    /**
     * `{"type":"toggle","groupId":"...","available":...}`: add [group]'s id to
     * the selection or remove it (appending at the end when re-added).
     * Unavailable groups and inactive sessions are ignored.
     */
    fun toggle(group: MessageShareGroup): ShareSelectionStateDto? =
        dispatch(shareSelectionEvent("toggle") {
            put("groupId", group.id)
            put("available", JsonPrimitive(group.available))
        })

    /**
     * `{"type":"toggleAll","availableIds":[...]}`: "select all". If every
     * available group id is already selected the selection is cleared (the
     * session stays active), otherwise it becomes exactly the available ids.
     * No available groups therefore clears the selection.
     */
    fun toggleAll(groups: List<MessageShareGroup>): ShareSelectionStateDto? =
        dispatch(shareSelectionEvent("toggleAll") {
            put("availableIds", jsonStrings(availableGroupIds(groups)))
        })

    /**
     * `{"type":"reconcile","availableIds":[...]}`: keep only still-available
     * group ids (order preserved); never opens or closes the session.
     */
    fun reconcile(groups: List<MessageShareGroup>): ShareSelectionStateDto? =
        dispatch(shareSelectionEvent("reconcile") {
            put("availableIds", jsonStrings(availableGroupIds(groups)))
        })

    /**
     * `{"type":"setSelected","ids":[...]}`: replace the selection with [ids],
     * deduplicated in first-seen order. Ignored while inactive; an empty list
     * keeps an active session open. Not used by `MessageShareSelection` today;
     * kept for bulk callers and tests.
     */
    fun setSelected(ids: Collection<String>): ShareSelectionStateDto? =
        dispatch(shareSelectionEvent("setSelected") { put("ids", jsonStrings(ids)) })

    /**
     * `{"type":"close"}`: leave selection mode (`active = false`,
     * `selectedIds = []`) while keeping the native handle alive for a later
     * [begin]. This is the old `MessageShareSelection.close()` semantics; do
     * not confuse it with the lifecycle [close] method.
     */
    fun exit(): ShareSelectionStateDto? = dispatch(shareSelectionEvent("close"))

    private companion object {
        /** `MessageShareGroup.available` ids in group order; unavailable groups are not selectable. */
        fun availableGroupIds(groups: List<MessageShareGroup>): List<String> =
            groups.filter { it.available }.map { it.id }
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `ShareSelectionEvent` expects. `buildJsonObject` is used
 * instead of serializing a Kotlin event class so the wire names are visible at
 * each call site and cannot drift through serializer defaults.
 */
private fun shareSelectionEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()

/** Encodes strings as a JSON string array for `messageIds` / `availableIds` / `ids`. */
private fun jsonStrings(values: Collection<String>): JsonArray =
    buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
