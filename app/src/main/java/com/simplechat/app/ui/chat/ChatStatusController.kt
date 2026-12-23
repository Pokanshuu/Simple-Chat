package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable chat transient-status snapshot owned by Rust
 * (`chat_ui::chat_status::ChatStatusState`). Default wire:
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

/** JSON dialect shared with Rust (explicit nulls + defaults + forward-compatible reads). */
internal val ChatStatusJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust chat transient status
 * (`chat_ui::chat_status`), the 17th independent Rust UI state registry.
 *
 * `ChatScreen` used to keep five independent Compose fields
 * (`attachError`, `speechError`, `fileUploads`, `voiceCancelling`,
 * `voiceTapMode`) mutated from many callbacks and effects. The state machine
 * now lives in Rust: this controller owns one native handle, forwards intents
 * as JSON events and publishes the returned snapshot. It keeps no second
 * Kotlin state machine.
 *
 * Error strings are formatted/localized by Compose and passed verbatim; Rust
 * only stores/clears/compares them and normalizes blank messages to absent.
 * Voice flags reset together through [resetVoice]; upload count saturates at
 * both ends in Rust. Callbacks still perform every permission/voice/upload side
 * effect.
 */
class ChatStatusController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ChatStatusStateDto by mutableStateOf(ChatStatusStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatStatusController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Chat status lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.chatStatusNew(restoreJson)
        check(created != 0L) {
            "NativeCore.chatStatusNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.chatStatusSnapshot(created)
                ?: error("NativeCore.chatStatusSnapshot returned null for a fresh handle")
            state = ChatStatusJson.decodeFromString(ChatStatusStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatStatusFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val attachError: String? get() = state.attachError
    val speechError: String? get() = state.speechError
    val fileUploads: Int get() = state.fileUploads
    val voiceCancelling: Boolean get() = state.voiceCancelling
    val voiceTapMode: Boolean get() = state.voiceTapMode

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatStatusStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.chatStatusDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ChatStatusJson.decodeFromString(ChatStatusStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.chatStatusSnapshot(current) else null
        snapshot ?: ChatStatusJson.encodeToString(ChatStatusStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ChatStatusStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.chatStatusFree(current)
        }
    }

    /** Set an attachment error banner; `null`/blank clears it. */
    fun setAttachError(message: String?): ChatStatusStateDto? = dispatchError("setAttachError", message)

    /** Set a speech error banner; `null`/blank clears it. */
    fun setSpeechError(message: String?): ChatStatusStateDto? = dispatchError("setSpeechError", message)

    private fun dispatchError(type: String, message: String?): ChatStatusStateDto? = dispatch(
        buildJsonObject {
            put("type", type)
            put("message", if (message == null) JsonNull else kotlinx.serialization.json.JsonPrimitive(message))
        }.toString(),
    )

    /** Increment the in-flight remote upload count (saturating). */
    fun beginFileUpload(): ChatStatusStateDto? = dispatch("""{"type":"beginFileUpload"}""")

    /** Decrement the in-flight remote upload count (saturating at zero). */
    fun endFileUpload(): ChatStatusStateDto? = dispatch("""{"type":"endFileUpload"}""")

    fun setVoiceCancelling(value: Boolean): ChatStatusStateDto? =
        dispatch("""{"type":"setVoiceCancelling","value":$value}""")

    fun setVoiceTapMode(value: Boolean): ChatStatusStateDto? =
        dispatch("""{"type":"setVoiceTapMode","value":$value}""")

    /** Clear both voice flags (tap cancel / voice finish). */
    fun resetVoice(): ChatStatusStateDto? = dispatch("""{"type":"resetVoice"}""")

    /** Reset every status field to defaults while keeping the handle usable. */
    fun reset(): ChatStatusStateDto? = dispatch("""{"type":"close"}""")

    companion object {
        fun restore(savedJson: String?): ChatStatusController = ChatStatusController(savedJson)

        val saver: Saver<ChatStatusController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatStatusController.restore(it) },
        )
    }
}
