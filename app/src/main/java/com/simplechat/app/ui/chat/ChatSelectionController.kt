package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable chat-selection / draft-ownership snapshot (formerly owned by Rust
 * `chat_ui::chat_selection::ChatSelectionState`).
 *
 * Field order and defaults are locked by `ChatSelectionControllerTest`:
 * `{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":null}`.
 * All fields are read-only; the only way to change them is dispatching through
 * [ChatSelectionController], which publishes a fresh snapshot.
 *
 * - [composerOwner] ↔ the old `var composerOwner by remember {
 *   mutableStateOf<String?>(null) }` in `ChatScreen`: the conversation that
 *   owns the composer text and image prompt. `null` until the conversation
 *   switch effect assigns it; non-blank ids are kept verbatim (never trimmed).
 * - [deleteSelectionMode] ↔ the old `var deleteSelectionMode by remember(vm)
 *   { mutableStateOf(false) }`: `true` while the active share/delete
 *   multi-select session is in per-message "delete" mode.
 * - [textSelectionMessageId] ↔ the old `MessageTextSelection.messageId`: the
 *   message whose text selection is active, or `null` when there is none.
 */
@Serializable
data class ChatSelectionStateDto(
    val composerOwner: String? = null,
    val deleteSelectionMode: Boolean = false,
    val textSelectionMessageId: String? = null,
)

/**
 * JSON dialect of saved snapshots: explicit defaults/nulls keep the default DTO
 * byte-identical to the former wire shape. Event and snapshot *decoding* goes
 * through [ChatSelectionMachine]'s strict readers (see `ChatUiJsonSupport`).
 */
internal val ChatSelectionJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Reserved `composerOwner` token for the **unsaved new conversation**.
 *
 * `ChatScreen` computes `composerKey = vm.currentConversationId.orEmpty()`, so
 * the "new chat, no database row yet" state is keyed by `""`
 * (`DraftEntity.NewConversation`), not by a non-blank id. The old
 * `var composerOwner by remember { mutableStateOf<String?>(null) }` therefore
 * held `""` after the conversation-switch effect, and every read relied on that
 * non-null empty-string owner: the draft `snapshotFlow` and debounced/lifecycle
 * saves (`vm.saveDraft("", ...)` is the new-conversation draft), image prompt
 * and pending-attachment maps keyed by `""`, `addPending` / `importBatch`
 * ownership checks, and the `composerOwner ?: return` / `composerOwner ==
 * composerKey` guards in submit, edit, image generation, voice and composer
 * expand.
 *
 * The state machine deliberately stores only non-blank ids: `Some("")` and
 * whitespace-only ids normalize to `None` (`None` means "not assigned yet").
 * To keep the old semantics at every read site without touching the guards,
 * `ChatScreen` stores this reserved non-blank token for the unsaved new
 * conversation and maps it back to `""` on read. Conversation ids are generated
 * as UUIDs, which can never equal this token.
 */
internal const val NewConversationComposerToken = "@new-conversation"

/** Kotlin draft key (`""` = unsaved new conversation) → state-machine `composerOwner` id. */
internal fun composerOwnerToken(key: String): String =
    if (key.isEmpty()) NewConversationComposerToken else key

/**
 * State-machine `composerOwner` id → Kotlin draft key. `null` only while the
 * conversation-switch effect has not assigned an owner yet; the reserved token
 * maps back to the new-conversation key `""`.
 */
internal fun composerOwnerKey(owner: String?): String? = when (owner) {
    null -> null
    NewConversationComposerToken -> ""
    else -> owner
}

/**
 * Compose-facing holder for the chat-page selection / draft-ownership state
 * (formerly Rust `chat_ui::chat_selection`).
 *
 * The pure-Kotlin [ChatSelectionMachine] owns the three fields, their
 * normalization and the strict event/snapshot decoding; this controller only
 * publishes the snapshot as Compose state and serializes transitions under a
 * lock. No native library is required.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so [composerOwner],
 * [deleteSelectionMode] and [textSelectionMessageId] below are backed by it:
 * reading them inside composition (or inside a `snapshotFlow` block) subscribes
 * to snapshot changes. They change only after a successful [dispatch]; a closed
 * controller or a rejected event leaves them untouched.
 *
 * ### What stays in Kotlin/Compose
 * Only *which* message id owns the text selection and *which* conversation
 * owns the composer is tracked here. Compose's `SelectionState` (native
 * selection geometry, anchors, handles) lives in [MessageTextSelection] and is
 * cleared synchronously by its facade; drafts, messages, attachments, the
 * composer edit session (`ComposerEditController`), the share/delete group
 * selection and every `viewModel` side effect stay at the call sites.
 *
 * ### Events (see [ChatSelectionEvent])
 * - [setComposerOwner] — old `composerOwner = id` / `composerOwner = null`. A
 *   non-blank id is stored verbatim; `null`, a blank id and a missing `id` all
 *   clear the owner to `null`.
 * - [clearComposerOwner] — idempotent clear of the owner only.
 * - [setDeleteSelectionMode] — old `deleteSelectionMode = value`.
 * - [beginTextSelection] — old `MessageTextSelection.begin` message-id part.
 *   Non-blank ids are stored verbatim; a blank id clears the selection.
 * - [dismissTextSelection] — with `null` (the default) it clears
 *   unconditionally (old `dismiss()`); with an id it clears only when the
 *   current id equals it (old `dismiss(messageId)`). The comparison is exact; a
 *   blank id matches nothing.
 * - raw [dispatch] with `{"type":"close"}` resets all three fields to defaults
 *   while keeping the controller usable. (The lifecycle [close] method below
 *   releases the controller.)
 *
 * The other two fields are never touched by an event because the old ChatScreen
 * state allowed any combination. The call sites still decide *when* to send
 * each event, in the exact original order.
 *
 * ### Lifecycle
 * `ChatScreen` creates one with `remember(vm) { ChatSelectionController() }`,
 * closes it in `DisposableEffect`, and passes the same instance to
 * `MessageTextSelection(chatSelection)`. `MessageTextSelection()` (the no-arg
 * compatibility constructor used by the `MessageList` default parameter and
 * the text-selection regression harness) creates its own controller. The old
 * states were plain `remember` (not `rememberSaveable`), so ChatScreen does not
 * persist the snapshot across Activity recreation: that preserves the old
 * semantics where the conversation-switch effect re-seeds the owner and the
 * text selection / delete mode start clear. [saver], [saveJson] and [restore]
 * are available for callers that do want to restore a snapshot; a restored id
 * is normalized exactly like any other snapshot, and corrupt JSON starts from
 * defaults so a stale saved state never blocks startup.
 *
 * [close] is idempotent and safe to call from any thread; it resets [state] to
 * the default snapshot. A closed controller rejects further dispatches (`null`)
 * and keeps returning the default snapshot / default [saveJson] so a late read
 * or save cannot crash or resurrect state. Closing one controller never
 * affects another chat-selection controller.
 */
class ChatSelectionController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatSelectionStateDto by mutableStateOf(ChatSelectionMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Conversation that currently owns the composer text / image prompt, or `null`. */
    val composerOwner: String? get() = state.composerOwner

    /** `true` while the active share/delete multi-select session is deleting messages. */
    val deleteSelectionMode: Boolean get() = state.deleteSelectionMode

    /** Message whose text selection is active, or `null` when there is none. */
    val textSelectionMessageId: String? get() = state.textSelectionMessageId

    /**
     * Applies one JSON event (`{"type":"..."}`, see [ChatSelectionEvent]) and
     * publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or the
     *   event was rejected (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): ChatSelectionStateDto? {
        val event = ChatSelectionMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatSelectionEvent): ChatSelectionStateDto? =
        synchronized(lock) {
            if (closedFlag) return null
            val next = ChatSelectionMachine.apply(state, event)
            state = next
            next
        }

    /**
     * Snapshot to persist (used by [saver] for `rememberSaveable`). After
     * [close] it encodes the default [state] so a save during disposal is still
     * valid.
     */
    fun saveJson(): String = synchronized(lock) {
        ChatSelectionJson.encodeToString(ChatSelectionStateDto.serializer(), state)
    }

    /**
     * Resets [state] to the default snapshot and rejects further dispatches.
     * Idempotent. To reset the snapshot while keeping the controller usable,
     * dispatch `{"type":"close"}`.
     */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatSelectionStateDto()
        }
    }

    // ── Chat-selection / draft-ownership events ──────────────────────────────

    /**
     * Remember the conversation that owns the composer (old `composerOwner = id`).
     * `null` or a blank id clears it; a non-blank id is stored verbatim.
     */
    fun setComposerOwner(id: String?): ChatSelectionStateDto? =
        applySafely(ChatSelectionEvent.SetComposerOwner(id))

    /** Clear the composer owner (old `composerOwner = null`). Idempotent. */
    fun clearComposerOwner(): ChatSelectionStateDto? =
        applySafely(ChatSelectionEvent.ClearComposerOwner)

    /** Enter/leave per-message delete multi-select mode (old `deleteSelectionMode = value`). */
    fun setDeleteSelectionMode(value: Boolean): ChatSelectionStateDto? =
        applySafely(ChatSelectionEvent.SetDeleteSelectionMode(value))

    /**
     * Mark [messageId] as the message owning the active text selection (old
     * `MessageTextSelection.begin` message-id part). A non-blank id is stored
     * verbatim; a blank id clears the selection.
     */
    fun beginTextSelection(messageId: String): ChatSelectionStateDto? =
        applySafely(ChatSelectionEvent.BeginTextSelection(messageId))

    /**
     * Clear the text selection. With the default `null` it clears
     * unconditionally (old `dismiss()`); with an id it clears only when the
     * current id equals it (old `dismiss(messageId)`). The comparison is exact.
     */
    fun dismissTextSelection(messageId: String? = null): ChatSelectionStateDto? =
        applySafely(ChatSelectionEvent.DismissTextSelection(messageId))

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the defaults instead of failing.
         */
        fun restore(savedJson: String?): ChatSelectionController = ChatSelectionController(savedJson)

        /**
         * Optional `rememberSaveable` saver: persists the snapshot and restores
         * a live controller from it. ChatScreen itself keeps the old
         * non-saveable `remember` semantics and does not use this saver.
         */
        val saver: Saver<ChatSelectionController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatSelectionController.restore(it) },
        )
    }
}
