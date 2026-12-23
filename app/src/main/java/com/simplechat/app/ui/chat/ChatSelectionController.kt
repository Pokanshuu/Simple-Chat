package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable chat-selection / draft-ownership snapshot owned and produced by
 * Rust (`chat_ui::chat_selection::ChatSelectionState`).
 *
 * Field order and defaults are aligned with the Rust struct: encoding the
 * default DTO is byte-identical to the native default snapshot (locked by
 * `ChatSelectionControllerTest` and `chat_selection.rs`):
 * `{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":null}`.
 * All fields are read-only; the only way to change them is dispatching an
 * event through [ChatSelectionController], which returns a fresh native
 * snapshot.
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
 * JSON dialect shared with Rust. `encodeDefaults` and `explicitNulls` keep
 * default fields (including `"composerOwner":null` and
 * `"textSelectionMessageId":null`) on the wire so the Kotlin default encodes
 * exactly like the Rust default; `ignoreUnknownKeys` lets an older Kotlin layer
 * read snapshots after Rust adds fields.
 */
internal val ChatSelectionJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Reserved Rust `composerOwner` token for the **unsaved new conversation**.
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
 * Rust's `composerOwner` deliberately stores only non-blank ids (`Some("")` and
 * whitespace-only ids normalize to `None`; `None` means "not assigned yet").
 * To keep the old semantics at every read site without touching the guards,
 * `ChatScreen` stores this reserved non-blank token in Rust for the unsaved new
 * conversation and maps it back to `""` on read. Conversation ids are generated
 * as UUIDs, which can never equal this token.
 */
internal const val NewConversationComposerToken = "@new-conversation"

/** Kotlin draft key (`""` = unsaved new conversation) → Rust `composerOwner` id. */
internal fun composerOwnerToken(key: String): String =
    if (key.isEmpty()) NewConversationComposerToken else key

/**
 * Rust `composerOwner` id → Kotlin draft key. `null` only while the
 * conversation-switch effect has not assigned an owner yet; the reserved token
 * maps back to the new-conversation key `""`.
 */
internal fun composerOwnerKey(owner: String?): String? = when (owner) {
    null -> null
    NewConversationComposerToken -> ""
    else -> owner
}

/**
 * Compose-facing wrapper around the Rust chat-page selection / draft-ownership
 * state (`chat_ui::chat_selection::ChatSelectionState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event, and publishes the
 * snapshot Rust returns. The three fields and their normalization live only in
 * Rust; nothing here keeps a second Kotlin state machine, an Android `Context`,
 * `ViewModel` or `Activity`.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so [composerOwner],
 * [deleteSelectionMode] and [textSelectionMessageId] below are backed by it:
 * reading them inside composition (or inside a `snapshotFlow` block) subscribes
 * to Rust snapshot changes. They change only after a successful [dispatch]; a
 * closed controller or a rejected event leaves them untouched.
 *
 * ### What stays in Kotlin
 * Rust only knows *which* message id owns the text selection and *which*
 * conversation owns the composer. Compose's `SelectionState` (the native
 * selection geometry, anchors, handles) lives in [MessageTextSelection] and is
 * cleared synchronously by its facade; drafts, messages, attachments, the
 * composer edit session (`ComposerEditController`), the share/delete group
 * selection and every `viewModel` side effect stay at the call sites.
 *
 * ### Events (see `chat_ui::chat_selection::ChatSelectionEvent`)
 * - [setComposerOwner] — `{"type":"setComposerOwner","id":"..."}` (or `null` /
 *   blank to clear): old `composerOwner = id` / `composerOwner = null`. A
 *   non-blank id is stored verbatim; `null`, a blank id and a missing `id` all
 *   clear the owner to `None`.
 * - [clearComposerOwner] — `{"type":"clearComposerOwner"}`. Idempotent.
 * - [setDeleteSelectionMode] — `{"type":"setDeleteSelectionMode","value":...}`:
 *   old `deleteSelectionMode = value`.
 * - [beginTextSelection] — `{"type":"beginTextSelection","messageId":"..."}`:
 *   old `MessageTextSelection.begin` message-id part. Non-blank ids are stored
 *   verbatim; a blank id clears the selection.
 * - [dismissTextSelection] — `{"type":"dismissTextSelection","messageId":...}`:
 *   with `null` (the default) it clears unconditionally (old `dismiss()`); with
 *   an id it clears only when the current id equals it (old
 *   `dismiss(messageId)`). The comparison is exact; a blank `Some` id matches
 *   nothing.
 * - raw [dispatch] with `{"type":"close"}` resets all three fields to defaults
 *   while keeping the handle usable. (The lifecycle [close] method below is the
 *   handle release.)
 *
 * The other two fields are never touched by an event: Rust deliberately has no
 * cross-field invariants because the old ChatScreen state allowed any
 * combination (a composer owner mid-switch, per-message delete mode, an active
 * text selection). The call sites still decide *when* to send each event, in
 * the exact original order.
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
 * is normalized by Rust exactly like any other snapshot.
 *
 * [close] is idempotent and safe to call from any thread; it releases the
 * native handle and resets [state] to the default snapshot. A closed controller
 * rejects further dispatches (`null`) and keeps returning the default snapshot
 * / default [saveJson] so a late read or save cannot crash or resurrect state.
 * Closing one controller never affects another chat-selection controller or any
 * other Rust UI registry.
 *
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * construction throws a clear [IllegalStateException] instead of silently
 * keeping a second Kotlin state machine in sync. Corrupt or incompatible
 * restore JSON is *not* an error: Rust starts from `Default` so a stale saved
 * state never blocks startup.
 */
class ChatSelectionController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ChatSelectionStateDto by mutableStateOf(ChatSelectionStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatSelectionController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The chat selection / draft-ownership state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.chatSelectionNew(restoreJson)
        check(created != 0L) {
            "NativeCore.chatSelectionNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.chatSelectionSnapshot(created)
                ?: error("NativeCore.chatSelectionSnapshot returned null for a fresh handle")
            state = ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after chatSelectionNew.
            NativeCore.chatSelectionFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Conversation that currently owns the composer text / image prompt, or `null`. */
    val composerOwner: String? get() = state.composerOwner

    /** `true` while the active share/delete multi-select session is deleting messages. */
    val deleteSelectionMode: Boolean get() = state.deleteSelectionMode

    /** Message whose text selection is active, or `null` when there is none. */
    val textSelectionMessageId: String? get() = state.textSelectionMessageId

    /**
     * Applies one JSON event (`{"type":"..."}`, see
     * `chat_ui::chat_selection::ChatSelectionEvent`) and publishes the resulting
     * snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): ChatSelectionStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.chatSelectionDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /**
     * Snapshot to persist (used by [saver] for `rememberSaveable`). Uses the
     * authoritative Rust snapshot while open; after [close] it re-encodes the
     * last published (default) [state] so a save during disposal is still valid.
     */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.chatSelectionSnapshot(current) else null
        snapshot ?: ChatSelectionJson.encodeToString(ChatSelectionStateDto.serializer(), state)
    }

    /**
     * Releases the native handle and resets [state] to the default snapshot.
     * Idempotent; subsequent dispatches return `null`. To reset the snapshot
     * while keeping the controller usable, dispatch `{"type":"close"}`.
     */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ChatSelectionStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.chatSelectionFree(current)
        }
    }

    // ── Chat-selection / draft-ownership events ──────────────────────────────

    /**
     * `{"type":"setComposerOwner","id":"..."}`: remember the conversation that
     * owns the composer (old `composerOwner = id`). `null` or a blank id sends
     * an explicit `id: null` / blank, which Rust normalizes to `None`; a
     * non-blank id is stored verbatim (never trimmed).
     */
    fun setComposerOwner(id: String?): ChatSelectionStateDto? =
        dispatch(chatSelectionEvent("setComposerOwner") {
            put("id", id?.let(::JsonPrimitive) ?: JsonNull)
        })

    /** `{"type":"clearComposerOwner"}`: clear the composer owner (old `composerOwner = null`). */
    fun clearComposerOwner(): ChatSelectionStateDto? =
        dispatch(chatSelectionEvent("clearComposerOwner"))

    /** `{"type":"setDeleteSelectionMode","value":...}`: old `deleteSelectionMode = value`. */
    fun setDeleteSelectionMode(value: Boolean): ChatSelectionStateDto? =
        dispatch(chatSelectionEvent("setDeleteSelectionMode") { put("value", JsonPrimitive(value)) })

    /**
     * `{"type":"beginTextSelection","messageId":"..."}`: mark [messageId] as
     * the message owning the active text selection (old
     * `MessageTextSelection.begin` message-id part). A non-blank id is stored
     * verbatim; a blank id clears the selection.
     */
    fun beginTextSelection(messageId: String): ChatSelectionStateDto? =
        dispatch(chatSelectionEvent("beginTextSelection") { put("messageId", messageId) })

    /**
     * `{"type":"dismissTextSelection","messageId":...}`: clear the text
     * selection. With the default `null` it clears unconditionally (old
     * `dismiss()`); with an id it clears only when the current id equals it
     * (old `dismiss(messageId)`). The comparison is exact.
     */
    fun dismissTextSelection(messageId: String? = null): ChatSelectionStateDto? =
        dispatch(chatSelectionEvent("dismissTextSelection") {
            put("messageId", messageId?.let(::JsonPrimitive) ?: JsonNull)
        })

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the Rust defaults instead of failing.
         */
        fun restore(savedJson: String?): ChatSelectionController = ChatSelectionController(savedJson)

        /**
         * Optional `rememberSaveable` saver: persists the Rust snapshot and
         * restores a live controller from it. ChatScreen itself keeps the old
         * non-saveable `remember` semantics and does not use this saver.
         */
        val saver: Saver<ChatSelectionController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatSelectionController.restore(it) },
        )
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `ChatSelectionEvent` expects. `buildJsonObject` is used
 * instead of serializing a Kotlin event class so the wire names are visible at
 * each call site and cannot drift through serializer defaults.
 */
private fun chatSelectionEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()
