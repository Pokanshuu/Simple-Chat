package com.simplechat.app.ui.chat

/**
 * One composer-status intent, ported one-for-one from the former Rust
 * `chat_ui::chat_status::ChatStatusEvent` (9 events).
 */
internal sealed interface ChatStatusEvent {
    /** Set or clear the attachment error banner (`null`/blank clears). */
    data class SetAttachError(val message: String?) : ChatStatusEvent

    /** Set or clear the speech error banner (`null`/blank clears). */
    data class SetSpeechError(val message: String?) : ChatStatusEvent

    /** Increment the in-flight remote upload count (saturating). */
    data object BeginFileUpload : ChatStatusEvent

    /** Decrement the in-flight remote upload count (saturating at zero). */
    data object EndFileUpload : ChatStatusEvent

    /** Set the voice "slide to cancel" latch. */
    data class SetVoiceCancelling(val value: Boolean) : ChatStatusEvent

    /** Set the voice tap-to-toggle mode latch. */
    data class SetVoiceTapMode(val value: Boolean) : ChatStatusEvent

    /** Clear both voice flags. */
    data object ResetVoice : ChatStatusEvent

    /** Reset every field to defaults. */
    data object Clear : ChatStatusEvent

    /** Reset every field to defaults; idempotent and keeps the controller usable. */
    data object Close : ChatStatusEvent
}

/**
 * Pure Kotlin chat composer transient-status state machine (formerly
 * `chat_ui::chat_status`).
 *
 * Error strings are formatted/localized by Compose and stored verbatim;
 * blank/absent messages normalize to absent. The in-flight upload count is a
 * saturating counter (`0` at the lower end, [Int.MAX_VALUE] at the upper end;
 * the old Kotlin DTO stores it as `Int`). Compose still performs every
 * permission/picker/upload/TTS/voice side effect.
 */
internal object ChatStatusMachine {
    fun defaultState(): ChatStatusStateDto = ChatStatusStateDto()

    private fun cleanMessage(message: String?): String? = message?.takeIf { it.trim().isNotEmpty() }

    /** Canonicalizes blank error strings to absent without changing other fields. */
    fun normalized(state: ChatStatusStateDto): ChatStatusStateDto = state.copy(
        attachError = cleanMessage(state.attachError),
        speechError = cleanMessage(state.speechError),
    )

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ChatStatusStateDto, event: ChatStatusEvent): ChatStatusStateDto {
        val base = normalized(current)
        val next = when (event) {
            is ChatStatusEvent.SetAttachError -> base.copy(attachError = cleanMessage(event.message))
            is ChatStatusEvent.SetSpeechError -> base.copy(speechError = cleanMessage(event.message))
            ChatStatusEvent.BeginFileUpload -> base.copy(
                fileUploads = if (base.fileUploads >= Int.MAX_VALUE) Int.MAX_VALUE else base.fileUploads + 1,
            )

            ChatStatusEvent.EndFileUpload -> base.copy(
                fileUploads = if (base.fileUploads <= 0) 0 else base.fileUploads - 1,
            )

            is ChatStatusEvent.SetVoiceCancelling -> base.copy(voiceCancelling = event.value)
            is ChatStatusEvent.SetVoiceTapMode -> base.copy(voiceTapMode = event.value)
            ChatStatusEvent.ResetVoice -> base.copy(voiceCancelling = false, voiceTapMode = false)
            ChatStatusEvent.Clear, ChatStatusEvent.Close -> defaultState()
        }
        return normalized(next)
    }

    /**
     * Parses one event JSON (`{"type":"...", ...}`). `setAttachError` /
     * `setSpeechError` accept an absent or `null` message (clears); a present
     * message must be a JSON string. `setVoiceCancelling` / `setVoiceTapMode`
     * require a real JSON boolean. Unknown fields are ignored.
     */
    fun parseEvent(eventJson: String): ChatStatusEvent? = try {
        val obj = parseChatJsonObject(eventJson)
        when (val type = obj.requiredChatString("type")) {
            "setAttachError" -> ChatStatusEvent.SetAttachError(obj.optionalChatStringOrNull("message"))
            "setSpeechError" -> ChatStatusEvent.SetSpeechError(obj.optionalChatStringOrNull("message"))
            "beginFileUpload" -> ChatStatusEvent.BeginFileUpload
            "endFileUpload" -> ChatStatusEvent.EndFileUpload
            "setVoiceCancelling" -> ChatStatusEvent.SetVoiceCancelling(obj.requiredChatBoolean("value"))
            "setVoiceTapMode" -> ChatStatusEvent.SetVoiceTapMode(obj.requiredChatBoolean("value"))
            "resetVoice" -> ChatStatusEvent.ResetVoice
            "clear" -> ChatStatusEvent.Clear
            "close" -> ChatStatusEvent.Close
            else -> throw ChatWireException("unknown chat status event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses and normalizes a saved snapshot. Null, blank, malformed/non-object
     * JSON and wrong field types fall back to defaults; unknown fields are
     * ignored. `fileUploads` must be a non-negative JSON integer (`u32` range,
     * clamped to [Int.MAX_VALUE] for the `Int` DTO); booleans must be real JSON
     * booleans.
     */
    fun restore(savedJson: String?): ChatStatusStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseChatJsonObject(savedJson)
            val uploads = obj.optionalChatUInt32("fileUploads")
            normalized(
                ChatStatusStateDto(
                    attachError = obj.optionalChatStringOrNull("attachError"),
                    speechError = obj.optionalChatStringOrNull("speechError"),
                    fileUploads = if (uploads > Int.MAX_VALUE.toLong()) Int.MAX_VALUE else uploads.toInt(),
                    voiceCancelling = obj.optionalChatBoolean("voiceCancelling"),
                    voiceTapMode = obj.optionalChatBoolean("voiceTapMode"),
                ),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: error messages are absent or non-blank; uploads never negative. */
    fun invariantsHold(state: ChatStatusStateDto): Boolean =
        listOf(state.attachError, state.speechError).all { message -> message == null || message.trim().isNotEmpty() } &&
            state.fileUploads >= 0
}
