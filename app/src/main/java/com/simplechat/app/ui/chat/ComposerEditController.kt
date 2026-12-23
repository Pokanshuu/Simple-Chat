package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * One composer edit session owned by Rust (`chat_ui::composer_edit::EditSession`):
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
 * Immutable composer edit-session snapshot owned and produced by Rust
 * (`chat_ui::composer_edit::ComposerEditState`).
 *
 * - [active] is the edit session for the conversation currently owning the
 *   composer, or `null` when no message is being edited.
 * - [drafts] maps a composer key (conversation id, or `""` for the unsaved new
 *   conversation) to an edit session parked when the user switched away.
 *
 * Field order and defaults match Rust: the default DTO encodes byte-identically
 * to the native default snapshot (`{"active":null,"drafts":{}}`), locked by
 * `ComposerEditControllerTest`. Every read of [ComposerEditStateDto] is
 * read-only; changes go through [ComposerEditController] events and return a
 * fresh Rust snapshot. The target `UiMessage`, composer `TextFieldState`,
 * attachments and `ChatViewModel` draft persistence stay in Compose/Kotlin.
 */
@Serializable
data class ComposerEditStateDto(
    val active: EditSessionDto? = null,
    val drafts: Map<String, EditSessionDto> = emptyMap(),
)

/** JSON dialect shared with Rust: defaults + explicit nulls + forward-compatible reads. */
internal val ComposerEditJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust edit-session state machine
 * (`chat_ui::composer_edit::ComposerEditState`), the 11th independent Rust UI
 * state registry.
 *
 * The controller owns one native handle, turns each semantic method into an
 * explicit `{"type": ...}` JSON event, and publishes the snapshot Rust returns.
 * It keeps no second copy of the state in Kotlin.
 *
 * ### Events (see `chat_ui::composer_edit::ComposerEditEvent`)
 * - [begin] — `{"type":"begin","messageId":...,"text":...,"currentInput":...}`:
 *   old `beginUserEdit`. If no edit is active, `currentInput` becomes
 *   `previousDraft`; retargeting keeps the original pre-edit draft. A blank
 *   message id is ignored by Rust.
 * - [cancel] — `{"type":"cancel"}`: old `cancelEdit`, clears `active` only.
 *   Read [active]`?.previousDraft` before dispatching to restore the composer.
 * - [park] — `{"type":"park","key":...,"text":...}`: save the active edit
 *   (with the current editing text) under a composer key on conversation
 *   switch, or remove a stale saved draft when no edit is active. `""` is the
 *   valid key of the unsaved new conversation.
 * - [resume] — `{"type":"resume","key":...}`: move a saved draft back to
 *   `active` and remove it from [drafts]; without a saved draft `active`
 *   becomes `null`. Read [active]`?.text` afterwards to restore the input.
 * - [reset] — `{"type":"close"}`: clear active edit and saved drafts while
 *   keeping the handle usable.
 *
 * [close] releases the native handle; it is idempotent and resets [state] to
 * the default snapshot. A closed controller rejects dispatches (`null`).
 * Construction requires [NativeCore.enabled]; corrupt restore JSON starts from
 * Rust defaults. [saver] is provided for callers that want `rememberSaveable`
 * restoration (ChatScreen itself keeps the old non-saveable lifetime and
 * closes the controller in `DisposableEffect`).
 */
class ComposerEditController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ComposerEditStateDto by mutableStateOf(ComposerEditStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ComposerEditController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The composer edit-session state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.composerEditNew(restoreJson)
        check(created != 0L) {
            "NativeCore.composerEditNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.composerEditSnapshot(created)
                ?: error("NativeCore.composerEditSnapshot returned null for a fresh handle")
            state = ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.composerEditFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Active edit session, or `null` when no message is being edited. */
    val active: EditSessionDto? get() = state.active

    /** Saved edit sessions keyed by composer key. */
    val drafts: Map<String, EditSessionDto> get() = state.drafts

    /**
     * Applies one JSON event (see `chat_ui::composer_edit::ComposerEditEvent`)
     * and publishes the resulting snapshot. Returns `null` when closed or when
     * Rust rejects the event (malformed JSON / wrong field types); [state] is
     * unchanged on rejection.
     */
    fun dispatch(eventJson: String): ComposerEditStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.composerEditDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ComposerEditJson.decodeFromString(ComposerEditStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.composerEditSnapshot(current) else null
        snapshot ?: ComposerEditJson.encodeToString(ComposerEditStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ComposerEditStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.composerEditFree(current)
        }
    }

    // ── Composer edit-session events ─────────────────────────────────────────

    /** Start/retarget an edit (old `beginUserEdit`); see class docs. */
    fun begin(messageId: String, text: String, currentInput: String): ComposerEditStateDto? =
        dispatch(
            buildJsonObject {
                put("type", "begin")
                put("messageId", messageId)
                put("text", text)
                put("currentInput", currentInput)
            }.toString(),
        )

    /** End the active edit (old `cancelEdit`); read [active]`?.previousDraft` first. */
    fun cancel(): ComposerEditStateDto? = dispatch("""{"type":"cancel"}""")

    /** Save the active edit for [key] on switch, or clear a stale saved draft. */
    fun park(key: String, text: String): ComposerEditStateDto? =
        dispatch(
            buildJsonObject {
                put("type", "park")
                put("key", key)
                put("text", text)
            }.toString(),
        )

    /** Restore the edit saved for [key] as the active edit (removing it from [drafts]). */
    fun resume(key: String): ComposerEditStateDto? =
        dispatch(
            buildJsonObject {
                put("type", "resume")
                put("key", key)
            }.toString(),
        )

    /** Reset active edit and saved drafts while keeping the handle usable. */
    fun reset(): ComposerEditStateDto? = dispatch("""{"type":"close"}""")

    companion object {
        /** Restore from [saveJson]; null/blank/corrupt JSON starts from Rust defaults. */
        fun restore(savedJson: String?): ComposerEditController = ComposerEditController(savedJson)

        /** Optional `rememberSaveable` saver for the Rust snapshot. */
        val saver: Saver<ComposerEditController, String> = Saver(
            save = { it.saveJson() },
            restore = { ComposerEditController.restore(it) },
        )
    }
}
