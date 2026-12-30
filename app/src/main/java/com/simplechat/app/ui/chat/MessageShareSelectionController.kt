package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable chat share / multi-select delete group-selection snapshot
 * (formerly owned by Rust `chat_ui::share_selection::ShareSelectionState`).
 *
 * Field order and defaults are locked by `ShareSelectionControllerTest`:
 * `{"active":false,"selectedIds":[]}`. All fields are read-only; the only way
 * to change them is dispatching through [ShareSelectionController], which
 * publishes a fresh snapshot.
 *
 * - [active] ↔ the old `MessageShareSelection.active` (share or delete
 *   checkboxes and action bar visible). Kept as an independent flag (R
 *   semantics): `toggleAll` clearing everything or deselecting the last group
 *   keeps an active session with `selectedIds` empty.
 * - [selectedIds] ↔ the old `Set<String>` of selected `MessageShareGroup.id`s,
 *   stored in insertion order.
 */
@Serializable
data class ShareSelectionStateDto(
    val active: Boolean = false,
    val selectedIds: List<String> = emptyList(),
)

/**
 * JSON dialect of saved snapshots: explicit defaults keep the default DTO
 * byte-identical to the former wire shape. Event and snapshot *decoding* goes
 * through [ShareSelectionMachine]'s strict readers (see `ChatUiJsonSupport`).
 */
internal val ShareSelectionJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the chat share / multi-select delete group
 * selection state (formerly Rust `chat_ui::share_selection`).
 *
 * The pure-Kotlin [ShareSelectionMachine] owns the rules (which group a `begin`
 * selects, when `toggle`/`toggleAll`/`reconcile` change the set, dedupe and
 * normalization); this controller publishes the snapshot as Compose state and
 * forwards intents. Only `id`, `available` and the contained message ids ever
 * enter the machine — message bodies and groups stay in Kotlin, and the
 * `available` flag is still derived from message data ([messageShareGroups])
 * by the caller.
 *
 * ### Reading state
 * `state` is a Compose `mutableStateOf` snapshot, so `active`, `selectedIds` and
 * `count` below are backed by it: reading them inside composition subscribes
 * the composable to snapshot changes. [MessageShareSelection] exposes the same
 * reads under its old API. `state` changes only after a successful [dispatch];
 * a closed controller or a rejected event leaves it untouched.
 *
 * ### `close()` (release) vs `exit()` (leave selection mode)
 * The machine's `Close` event only resets the snapshot to inactive/empty while
 * the controller stays alive for the next long-press `begin`; that event is
 * [exit], and it is what the existing `MessageShareSelection.close()` calls in
 * ChatScreen mean. [close] is the [Closeable] lifecycle method: it resets
 * [state] to the default snapshot and (idempotently) rejects further
 * dispatches, so chat selection is independent per controller.
 *
 * ### Native availability
 * None: the state machine is pure Kotlin. Corrupt or incompatible restore JSON
 * is not an error: the controller starts from defaults so a stale saved state
 * never blocks startup.
 */
class ShareSelectionController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ShareSelectionStateDto by mutableStateOf(ShareSelectionMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** `true` while the chat page shows share/delete checkboxes and its action bar. */
    val active: Boolean get() = state.active

    /** Selected group ids in insertion order; empty while inactive. */
    val selectedIds: List<String> get() = state.selectedIds

    /** Number of currently selected groups (for the delete bar count label). */
    val count: Int get() = state.selectedIds.size

    /**
     * Applies one JSON event (`{"type":"..."}`, see [ShareSelectionEvent]) and
     * publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or the
     *   event was rejected (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): ShareSelectionStateDto? {
        val event = ShareSelectionMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ShareSelectionEvent): ShareSelectionStateDto? =
        synchronized(lock) {
            if (closedFlag) return null
            val next = ShareSelectionMachine.apply(state, event)
            state = next
            next
        }

    /** Snapshot to persist (used by [saver]); after [close] encodes the default [state]. */
    fun saveJson(): String = synchronized(lock) {
        ShareSelectionJson.encodeToString(ShareSelectionStateDto.serializer(), state)
    }

    /**
     * Resets [state] to the default inactive snapshot and rejects further
     * dispatches. Idempotent. This is the lifecycle release used by ChatScreen's
     * `DisposableEffect` — to merely leave selection mode while keeping the
     * instance reusable, call [exit].
     */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ShareSelectionStateDto()
        }
    }

    // ── Share/delete group selection events ──────────────────────────────────

    /**
     * Long-press / enter selection on [messageId]. Selects exactly the first
     * available group whose messages contain [messageId] and opens the session;
     * when no available group contains it (streaming answer, deleted message,
     * missing id) the state is left unchanged — including an already active
     * selection.
     */
    fun begin(messageId: String, groups: List<MessageShareGroup>): ShareSelectionStateDto? =
        applySafely(
            ShareSelectionEvent.Begin(
                messageId = messageId,
                groups = groups.map { group ->
                    ShareSelectionGroup(
                        id = group.id,
                        available = group.available,
                        messageIds = group.messages.map { it.id },
                    )
                },
            ),
        )

    /**
     * Add [group]'s id to the selection or remove it (appending at the end when
     * re-added). Unavailable groups and inactive sessions are ignored.
     */
    fun toggle(group: MessageShareGroup): ShareSelectionStateDto? =
        applySafely(ShareSelectionEvent.Toggle(groupId = group.id, available = group.available))

    /**
     * "Select all". If every available group id is already selected the
     * selection is cleared (the session stays active), otherwise it becomes
     * exactly the available ids. No available groups therefore clears the
     * selection.
     */
    fun toggleAll(groups: List<MessageShareGroup>): ShareSelectionStateDto? =
        applySafely(ShareSelectionEvent.ToggleAll(availableGroupIds(groups)))

    /**
     * Keep only still-available group ids (order preserved); never opens or
     * closes the session.
     */
    fun reconcile(groups: List<MessageShareGroup>): ShareSelectionStateDto? =
        applySafely(ShareSelectionEvent.Reconcile(availableGroupIds(groups)))

    /**
     * Replace the selection with [ids], deduplicated in first-seen order.
     * Ignored while inactive; an empty list keeps an active session open. Not
     * used by `MessageShareSelection` today; kept for bulk callers and tests.
     */
    fun setSelected(ids: Collection<String>): ShareSelectionStateDto? =
        applySafely(ShareSelectionEvent.SetSelected(ids.toList()))

    /**
     * Leave selection mode (`active = false`, `selectedIds = []`) while keeping
     * the controller alive for a later [begin]. This is the old
     * `MessageShareSelection.close()` semantics; do not confuse it with the
     * lifecycle [close] method.
     */
    fun exit(): ShareSelectionStateDto? = applySafely(ShareSelectionEvent.Close)

    private companion object {
        /** `MessageShareGroup.available` ids in group order; unavailable groups are not selectable. */
        fun availableGroupIds(groups: List<MessageShareGroup>): List<String> =
            groups.filter { it.available }.map { it.id }
    }
}
