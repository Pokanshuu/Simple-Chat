package com.simplechat.app.ui.chat

/**
 * One notice/banner intent, ported one-for-one from the former Rust
 * `chat_ui::chat_notices::ChatNoticeEvent` (11 events).
 */
internal sealed interface ChatNoticeEvent {
    data class SetBanner(val message: String) : ChatNoticeEvent
    data object ClearBanner : ChatNoticeEvent
    data class SetImageSkipNotice(val message: String) : ChatNoticeEvent
    data object ClearImageSkipNotice : ChatNoticeEvent
    data class SetRetrySkipNotice(val message: String) : ChatNoticeEvent
    data object ClearRetrySkipNotice : ChatNoticeEvent
    data class SetModelHint(val message: String) : ChatNoticeEvent
    data object ClearModelHint : ChatNoticeEvent

    /**
     * Conversation switch / new conversation: clears the banner and image/
     * retry notices but keeps an already-fetched model hint.
     */
    data object ClearTransient : ChatNoticeEvent
    data object Reset : ChatNoticeEvent
    data object Close : ChatNoticeEvent
}

/**
 * Pure Kotlin chat notice/banner state machine (formerly
 * `chat_ui::chat_notices`).
 *
 * Business logic still decides *what* text to show (localized by Compose);
 * this machine only stores the four strings and transitions them. Blank
 * messages normalize to absent while non-blank messages are kept verbatim.
 */
internal object ChatNoticesMachine {
    fun defaultState(): ChatNoticesStateDto = ChatNoticesStateDto()

    private fun clean(value: String?): String? = value?.takeIf { it.trim().isNotEmpty() }

    /** Canonicalizes blank messages to absent without changing other notices. */
    fun normalized(state: ChatNoticesStateDto): ChatNoticesStateDto = state.copy(
        banner = clean(state.banner),
        imageSkipNotice = clean(state.imageSkipNotice),
        retrySkipNotice = clean(state.retrySkipNotice),
        modelHint = clean(state.modelHint),
    )

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ChatNoticesStateDto, event: ChatNoticeEvent): ChatNoticesStateDto {
        val base = normalized(current)
        val next = when (event) {
            is ChatNoticeEvent.SetBanner -> base.copy(banner = clean(event.message))
            ChatNoticeEvent.ClearBanner -> base.copy(banner = null)
            is ChatNoticeEvent.SetImageSkipNotice -> base.copy(imageSkipNotice = clean(event.message))
            ChatNoticeEvent.ClearImageSkipNotice -> base.copy(imageSkipNotice = null)
            is ChatNoticeEvent.SetRetrySkipNotice -> base.copy(retrySkipNotice = clean(event.message))
            ChatNoticeEvent.ClearRetrySkipNotice -> base.copy(retrySkipNotice = null)
            is ChatNoticeEvent.SetModelHint -> base.copy(modelHint = clean(event.message))
            ChatNoticeEvent.ClearModelHint -> base.copy(modelHint = null)
            ChatNoticeEvent.ClearTransient -> base.copy(
                banner = null,
                imageSkipNotice = null,
                retrySkipNotice = null,
            )

            ChatNoticeEvent.Reset, ChatNoticeEvent.Close -> defaultState()
        }
        return normalized(next)
    }

    /**
     * Parses one event JSON (`{"type":"...", ...}`). `Set*` events require a
     * real JSON string `message` (missing/`null`/number/boolean are rejected);
     * other events take no fields. Unknown fields are ignored.
     */
    fun parseEvent(eventJson: String): ChatNoticeEvent? = try {
        val obj = parseChatJsonObject(eventJson)
        when (val type = obj.requiredChatString("type")) {
            "setBanner" -> ChatNoticeEvent.SetBanner(obj.requiredChatString("message"))
            "clearBanner" -> ChatNoticeEvent.ClearBanner
            "setImageSkipNotice" -> ChatNoticeEvent.SetImageSkipNotice(obj.requiredChatString("message"))
            "clearImageSkipNotice" -> ChatNoticeEvent.ClearImageSkipNotice
            "setRetrySkipNotice" -> ChatNoticeEvent.SetRetrySkipNotice(obj.requiredChatString("message"))
            "clearRetrySkipNotice" -> ChatNoticeEvent.ClearRetrySkipNotice
            "setModelHint" -> ChatNoticeEvent.SetModelHint(obj.requiredChatString("message"))
            "clearModelHint" -> ChatNoticeEvent.ClearModelHint
            "clearTransient" -> ChatNoticeEvent.ClearTransient
            "reset" -> ChatNoticeEvent.Reset
            "close" -> ChatNoticeEvent.Close
            else -> throw ChatWireException("unknown chat notice event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses and normalizes a saved snapshot. Null, blank, malformed/non-object
     * JSON and wrong field types fall back to defaults; unknown fields are
     * ignored and blank notices are dropped.
     */
    fun restore(savedJson: String?): ChatNoticesStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseChatJsonObject(savedJson)
            normalized(
                ChatNoticesStateDto(
                    banner = obj.optionalChatStringOrNull("banner"),
                    imageSkipNotice = obj.optionalChatStringOrNull("imageSkipNotice"),
                    retrySkipNotice = obj.optionalChatStringOrNull("retrySkipNotice"),
                    modelHint = obj.optionalChatStringOrNull("modelHint"),
                ),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: every notice is absent or non-blank. */
    fun invariantsHold(state: ChatNoticesStateDto): Boolean = listOf(
        state.banner,
        state.imageSkipNotice,
        state.retrySkipNotice,
        state.modelHint,
    ).all { notice -> notice == null || notice.trim().isNotEmpty() }
}
