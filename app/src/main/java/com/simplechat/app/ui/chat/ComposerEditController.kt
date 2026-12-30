package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * One composer edit session (formerly `chat_ui::composer_edit::EditSession`):
 * the edited message id, the draft that was in the composer before editing
 * began, and the editing text captured at `begin` / `park`.
 */
@Serializable
data class EditSessionDto(
    val messageId: String = "",
    val previousDraft: String = "",
    val text: String = "",
)

/**
 * Immutable composer edit-session snapshot (formerly owned and produced by
 * Rust `chat_ui::composer_edit::ComposerEditState`, now held by the pure-Kotlin
 * [ComposerEditController]).
 *
 * - [active] is the edit session for the conversation currently owning the
 *   composer, or `null` when no message is being edited.
 * - [drafts] maps a composer key (conversation id, or `""` for the unsaved new
 *   conversation) to an edit session parked when the user switched away. Drafts
 *   are ordered by key (matching the former Rust `BTreeMap` wire order).
 *
 * Field order and defaults match the former Rust struct: the default DTO
 * encodes byte-identically (`{"active":null,"drafts":{}}`), locked by
 * `ComposerEditControllerTest`. Every read of [ComposerEditStateDto] is
 * read-only; changes go through [ComposerEditController] events and return a
 * fresh snapshot. The target `UiMessage`, composer `TextFieldState`,
 * attachments and `ChatViewModel` draft persistence stay in Compose/Kotlin.
 */
@Serializable
data class ComposerEditStateDto(
    val active: EditSessionDto? = null,
    val drafts: Map<String, EditSessionDto> = emptyMap(),
)

/** JSON dialect of saved snapshots: defaults + explicit nulls + forward-compatible reads. */
internal val ComposerEditJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the edit-session state (formerly Rust
 * `chat_ui::composer_edit::ComposerEditState`, the 11th independent UI state
 * registry).
 *
 * The controller owns one immutable snapshot and turns each semantic method
 * into an explicit typed [ComposerEditEvent] (or a strictly decoded JSON event
 * through [dispatch]) and publishes the result of the pure Kotlin state
 * machine. It keeps no second copy of the state in Kotlin.
 *
 * ### Events (see [ComposerEditEvent])
 * - [begin] — old `beginUserEdit`. If no edit is active, `currentInput` becomes
 *   `previousDraft`; retargeting keeps the original pre-edit draft. A blank
 *   message id is ignored.
 * - [cancel] — old `cancelEdit`, clears `active` only. Read
 *   [active]`?.previousDraft` before dispatching to restore the composer.
 * - [park] — save the active edit (with the current editing text) under a
 *   composer key on conversation switch, or remove a stale saved draft when no
 *   edit is active. `""` is the valid key of the unsaved new conversation.
 * - [resume] — move a saved draft back to `active` and remove it from [drafts];
 *   without a saved draft `active` becomes `null`. Read [active]`?.text`
 *   afterwards to restore the input.
 * - [reset] — clear active edit and saved drafts while keeping the controller
 *   usable.
 *
 * [close] marks the controller closed and resets [state] to the default
 * snapshot; it is idempotent. A closed controller rejects dispatches (`null`).
 * Corrupt restore JSON starts from defaults. [saver] is provided for callers
 * that want `rememberSaveable` restoration.
 */
class ComposerEditController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest immutable snapshot; corrupt restore JSON starts from defaults. */
    var state: ComposerEditStateDto by mutableStateOf(
        decodeComposerEditState(restoreJson) ?: ComposerEditStateDto(),
    )
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Active edit session, or `null` when no message is being edited. */
    val active: EditSessionDto? get() = state.active

    /** Saved edit sessions keyed by composer key. */
    val drafts: Map<String, EditSessionDto> get() = state.drafts

    /**
     * Applies one JSON event (see [ComposerEditEvent]) and publishes the
     * resulting snapshot. Returns `null` when closed or when the event is
     * rejected (malformed JSON / wrong field types); [state] is unchanged on
     * rejection.
     */
    fun dispatch(eventJson: String): ComposerEditStateDto? {
        val event = parseComposerEditEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ComposerEditEvent): ComposerEditStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = state.apply(event)
        state = next
        next
    }

    /** Snapshot for [saver]; encodes the current state. */
    fun saveJson(): String = synchronized(lock) {
        ComposerEditJson.encodeToString(ComposerEditStateDto.serializer(), state)
    }

    /** Marks the controller closed and resets [state]; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ComposerEditStateDto()
        }
    }

    // ── Composer edit-session events ─────────────────────────────────────────

    /** Start/retarget an edit (old `beginUserEdit`); see class docs. */
    fun begin(messageId: String, text: String, currentInput: String): ComposerEditStateDto? =
        applySafely(ComposerEditEvent.Begin(messageId = messageId, text = text, currentInput = currentInput))

    /** End the active edit (old `cancelEdit`); read [active]`?.previousDraft` first. */
    fun cancel(): ComposerEditStateDto? = applySafely(ComposerEditEvent.Cancel)

    /** Save the active edit for [key] on switch, or clear a stale saved draft. */
    fun park(key: String, text: String): ComposerEditStateDto? =
        applySafely(ComposerEditEvent.Park(key = key, text = text))

    /** Restore the edit saved for [key] as the active edit (removing it from [drafts]). */
    fun resume(key: String): ComposerEditStateDto? =
        applySafely(ComposerEditEvent.Resume(key = key))

    /** Reset active edit and saved drafts while keeping the controller usable. */
    fun reset(): ComposerEditStateDto? = applySafely(ComposerEditEvent.Close)

    companion object {
        /** Restore from [saveJson]; null/blank/corrupt JSON starts from defaults. */
        fun restore(savedJson: String?): ComposerEditController = ComposerEditController(savedJson)

        /** Optional `rememberSaveable` saver for the snapshot. */
        val saver: Saver<ComposerEditController, String> = Saver(
            save = { it.saveJson() },
            restore = { ComposerEditController.restore(it) },
        )
    }
}
