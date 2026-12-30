package com.simplechat.app.ui.chat

/**
 * One loading-indicator intent, ported one-for-one from the former Rust
 * `chat_ui::chat_loading_state::ChatLoadingEvent` (4 events).
 */
internal sealed interface ChatLoadingEvent {
    /**
     * Show the loading phrase for [messageId]. A blank id or phrase clears
     * both halves of the pair.
     */
    data class ShowLoading(val messageId: String, val phrase: String) : ChatLoadingEvent
    data object ClearLoading : ChatLoadingEvent
    data object Reset : ChatLoadingEvent
    data object Close : ChatLoadingEvent
}

/**
 * Pure Kotlin chat loading-word indicator state machine (formerly
 * `chat_ui::chat_loading_state`).
 *
 * The pair (`loadingMessageId` + `loadingPhrase`) is only shown while that
 * message is streaming. Kotlin still chooses the localized phrase and paints
 * the indicator; this machine owns the stored values and transitions.
 */
internal object ChatLoadingMachine {
    fun defaultState(): ChatLoadingStateDto = ChatLoadingStateDto()

    private fun clean(value: String?): String? = value?.takeIf { it.trim().isNotEmpty() }

    /** Cleans blanks and drops an orphan id/phrase pair. */
    fun normalized(state: ChatLoadingStateDto): ChatLoadingStateDto {
        val id = clean(state.loadingMessageId)
        val phrase = clean(state.loadingPhrase)
        return if (id == null || phrase == null) {
            defaultState()
        } else {
            ChatLoadingStateDto(loadingMessageId = id, loadingPhrase = phrase)
        }
    }

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ChatLoadingStateDto, event: ChatLoadingEvent): ChatLoadingStateDto {
        val base = normalized(current)
        return when (event) {
            is ChatLoadingEvent.ShowLoading -> {
                val id = clean(event.messageId)
                val phrase = clean(event.phrase)
                if (id != null && phrase != null) {
                    ChatLoadingStateDto(loadingMessageId = id, loadingPhrase = phrase)
                } else {
                    defaultState()
                }
            }

            ChatLoadingEvent.ClearLoading -> defaultState()
            ChatLoadingEvent.Reset, ChatLoadingEvent.Close -> defaultState()
        }
    }

    /**
     * Parses one event JSON (`{"type":"...", ...}`). `showLoading` requires
     * real JSON string `messageId` and `phrase` fields; missing, `null`,
     * numbers and booleans are rejected. Unknown fields are ignored.
     */
    fun parseEvent(eventJson: String): ChatLoadingEvent? = try {
        val obj = parseChatJsonObject(eventJson)
        when (val type = obj.requiredChatString("type")) {
            "showLoading" -> ChatLoadingEvent.ShowLoading(
                messageId = obj.requiredChatString("messageId"),
                phrase = obj.requiredChatString("phrase"),
            )

            "clearLoading" -> ChatLoadingEvent.ClearLoading
            "reset" -> ChatLoadingEvent.Reset
            "close" -> ChatLoadingEvent.Close
            else -> throw ChatWireException("unknown chat loading event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses and normalizes a saved snapshot. Null, blank, malformed/non-object
     * JSON and wrong field types fall back to defaults; unknown fields are
     * ignored and an orphan id/phrase pair is dropped together.
     */
    fun restore(savedJson: String?): ChatLoadingStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseChatJsonObject(savedJson)
            normalized(
                ChatLoadingStateDto(
                    loadingMessageId = obj.optionalChatStringOrNull("loadingMessageId"),
                    loadingPhrase = obj.optionalChatStringOrNull("loadingPhrase"),
                ),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: both halves are absent or both are non-blank. */
    fun invariantsHold(state: ChatLoadingStateDto): Boolean {
        val id = state.loadingMessageId
        val phrase = state.loadingPhrase
        if (id == null || phrase == null) return id == null && phrase == null
        return id.trim().isNotEmpty() && phrase.trim().isNotEmpty()
    }
}
