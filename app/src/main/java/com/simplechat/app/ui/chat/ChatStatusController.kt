package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable chat transient-status snapshot (formerly owned by Rust
 * `chat_ui::chat_status::ChatStatusState`). Default wire:
 * `{"attachError":null,"speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}`.
 */
@Serializable
data class ChatStatusStateDto(
    val attachError: String? = null,
    val speechError: String? = null,
    val fileUploads: Int = 0,
    val voiceCancelling: Boolean = false,
    val voiceTapMode: Boolean = false,
)

/** JSON dialect of saved snapshots (explicit nulls/defaults + forward-compatible reads). */
internal val ChatStatusJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the chat transient status (formerly Rust
 * `chat_ui::chat_status`, the 17th stateful UI registry).
 *
 * `ChatScreen` used to keep five independent Compose fields (`attachError`,
 * `speechError`, `fileUploads`, `voiceCancelling`, `voiceTapMode`) mutated from
 * many callbacks and effects. The state machine now lives in pure Kotlin
 * ([ChatStatusMachine]) behind this controller; it keeps no native handle and
 * no second state copy.
 *
 * Error strings are formatted/localized by Compose and passed verbatim; the
 * machine only stores/clears/compares them and normalizes blank messages to
 * absent. Voice flags reset together through [resetVoice]; the upload count
 * saturates at both ends. Callbacks still perform every permission/voice/upload
 * side effect.
 */
class ChatStatusController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest immutable snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatStatusStateDto by mutableStateOf(ChatStatusMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val attachError: String? get() = state.attachError
    val speechError: String? get() = state.speechError
    val fileUploads: Int get() = state.fileUploads
    val voiceCancelling: Boolean get() = state.voiceCancelling
    val voiceTapMode: Boolean get() = state.voiceTapMode

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatStatusStateDto? {
        val event = ChatStatusMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatStatusEvent): ChatStatusStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = ChatStatusMachine.apply(state, event)
        state = next
        next
    }

    /** Snapshot for [saver]; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        ChatStatusJson.encodeToString(ChatStatusStateDto.serializer(), state)
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatStatusStateDto()
        }
    }

    /** Set an attachment error banner; `null`/blank clears it. */
    fun setAttachError(message: String?): ChatStatusStateDto? =
        applySafely(ChatStatusEvent.SetAttachError(message))

    /** Set a speech error banner; `null`/blank clears it. */
    fun setSpeechError(message: String?): ChatStatusStateDto? =
        applySafely(ChatStatusEvent.SetSpeechError(message))

    /** Increment the in-flight remote upload count (saturating). */
    fun beginFileUpload(): ChatStatusStateDto? = applySafely(ChatStatusEvent.BeginFileUpload)

    /** Decrement the in-flight remote upload count (saturating at zero). */
    fun endFileUpload(): ChatStatusStateDto? = applySafely(ChatStatusEvent.EndFileUpload)

    fun setVoiceCancelling(value: Boolean): ChatStatusStateDto? =
        applySafely(ChatStatusEvent.SetVoiceCancelling(value))

    fun setVoiceTapMode(value: Boolean): ChatStatusStateDto? =
        applySafely(ChatStatusEvent.SetVoiceTapMode(value))

    /** Clear both voice flags (tap cancel / voice finish). */
    fun resetVoice(): ChatStatusStateDto? = applySafely(ChatStatusEvent.ResetVoice)

    /** Reset every status field to defaults while keeping the controller usable. */
    fun reset(): ChatStatusStateDto? = applySafely(ChatStatusEvent.Close)

    companion object {
        fun restore(savedJson: String?): ChatStatusController = ChatStatusController(savedJson)

        val saver: Saver<ChatStatusController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatStatusController.restore(it) },
        )
    }
}
