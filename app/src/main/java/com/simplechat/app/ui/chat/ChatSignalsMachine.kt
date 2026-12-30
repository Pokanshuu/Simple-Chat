package com.simplechat.app.ui.chat

/**
 * One one-shot chat UI signal intent, ported one-for-one from the former Rust
 * `chat_ui::chat_signals::ChatSignalsEvent` (5 events).
 */
internal sealed interface ChatSignalsEvent {
    /** Trigger one composer nudge animation. */
    data object NudgeComposer : ChatSignalsEvent

    /** Trigger one keyboard/focus dismissal. */
    data object HideKeyboard : ChatSignalsEvent

    /** Advance the search placement reset generation. */
    data object ResetSearchPlacement : ChatSignalsEvent

    /** Zero all counters. */
    data object Reset : ChatSignalsEvent

    /** Zero all counters; idempotent and keeps the controller usable. */
    data object Close : ChatSignalsEvent
}

/**
 * Pure Kotlin chat one-shot signal counter state machine (formerly
 * `chat_ui::chat_signals`).
 *
 * The counters are effect triggers / generations, not content: Compose plays
 * the composer bump animation keyed on `composerNudge`, clears focus/hides the
 * keyboard keyed on `hideKeyboardTick`, and passes `searchPlacementReset` to
 * `MessageList` as a `remember` key. The DTO stores all three as `Long`; the
 * two tick counters saturate at the former `u32::MAX` bound and the placement
 * generation saturates at [Long.MAX_VALUE] (the `u64` upper bound is clamped
 * to the Kotlin `Long` range, documented at decode).
 */
internal object ChatSignalsMachine {
    /** Former `u32::MAX` bound for the two tick counters. */
    internal const val U32_MAX: Long = 0xFFFF_FFFFL

    fun defaultState(): ChatSignalsStateDto = ChatSignalsStateDto()

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ChatSignalsStateDto, event: ChatSignalsEvent): ChatSignalsStateDto = when (event) {
        ChatSignalsEvent.NudgeComposer -> current.copy(
            composerNudge = if (current.composerNudge >= U32_MAX) U32_MAX else current.composerNudge + 1,
        )

        ChatSignalsEvent.HideKeyboard -> current.copy(
            hideKeyboardTick =
                if (current.hideKeyboardTick >= U32_MAX) U32_MAX else current.hideKeyboardTick + 1,
        )

        ChatSignalsEvent.ResetSearchPlacement -> current.copy(
            searchPlacementReset = if (current.searchPlacementReset >= Long.MAX_VALUE) {
                Long.MAX_VALUE
            } else {
                current.searchPlacementReset + 1
            },
        )

        ChatSignalsEvent.Reset, ChatSignalsEvent.Close -> defaultState()
    }

    /**
     * Parses one event JSON (`{"type":"..."}`). Only the exact event names are
     * accepted; unknown fields are ignored and non-object/malformed JSON is
     * rejected.
     */
    fun parseEvent(eventJson: String): ChatSignalsEvent? = try {
        val obj = parseChatJsonObject(eventJson)
        when (val type = obj.requiredChatString("type")) {
            "nudgeComposer" -> ChatSignalsEvent.NudgeComposer
            "hideKeyboard" -> ChatSignalsEvent.HideKeyboard
            "resetSearchPlacement" -> ChatSignalsEvent.ResetSearchPlacement
            "reset" -> ChatSignalsEvent.Reset
            "close" -> ChatSignalsEvent.Close
            else -> throw ChatWireException("unknown chat signal event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses a saved snapshot. Null, blank, malformed/non-object JSON and wrong
     * field types fall back to defaults; unknown fields are ignored. The tick
     * counters strictly accept unsigned JSON integers within `u32`; the
     * placement generation accepts `u64` and clamps to [Long.MAX_VALUE].
     */
    fun restore(savedJson: String?): ChatSignalsStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseChatJsonObject(savedJson)
            ChatSignalsStateDto(
                composerNudge = obj.optionalChatUInt32("composerNudge"),
                hideKeyboardTick = obj.optionalChatUInt32("hideKeyboardTick"),
                searchPlacementReset = obj.optionalChatUInt64Clamped("searchPlacementReset"),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: counters may be any saturated non-negative value. */
    fun invariantsHold(state: ChatSignalsStateDto): Boolean =
        state.composerNudge >= 0 &&
            state.composerNudge <= U32_MAX &&
            state.hideKeyboardTick >= 0 &&
            state.hideKeyboardTick <= U32_MAX &&
            state.searchPlacementReset >= 0
}
