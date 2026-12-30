package com.simplechat.app.ui.chat

/**
 * One scroll-follow intent, ported one-for-one from the former Rust
 * `chat_ui::scroll_follow::ScrollFollowEvent` (4 events).
 */
internal sealed interface ScrollFollowEvent {
    /** User left the bottom / began drag, fold, selection or jump. */
    data object Detach : ScrollFollowEvent

    /** User is back at the bottom; resume following. */
    data object Follow : ScrollFollowEvent

    /** Reset to defaults. */
    data object Reset : ScrollFollowEvent

    /** Reset to defaults; idempotent and keeps the controller usable. */
    data object Close : ScrollFollowEvent
}

/**
 * Pure Kotlin scroll follow-intent state machine (formerly
 * `chat_ui::scroll_follow`).
 *
 * `detached` is an **intent**, not a scroll position: it stays `false` while
 * auto-following even when layout is mid-scroll, and only becomes `true`
 * through explicit user actions. Compose still owns the `LazyListState`,
 * performs the actual scrolls, calls the stateless `follow_action` math, decides
 * layout positions and renders the back-to-bottom affordance.
 */
internal object ScrollFollowMachine {
    fun defaultState(): ScrollFollowStateDto = ScrollFollowStateDto()

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ScrollFollowStateDto, event: ScrollFollowEvent): ScrollFollowStateDto = when (event) {
        ScrollFollowEvent.Detach -> ScrollFollowStateDto(detached = true)
        ScrollFollowEvent.Follow -> ScrollFollowStateDto(detached = false)
        ScrollFollowEvent.Reset, ScrollFollowEvent.Close -> defaultState()
    }

    /**
     * Parses one event JSON (`{"type":"..."}`). Only the exact event names are
     * accepted; unknown fields are ignored and non-object/malformed JSON is
     * rejected.
     */
    fun parseEvent(eventJson: String): ScrollFollowEvent? = try {
        val obj = parseChatJsonObject(eventJson)
        when (val type = obj.requiredChatString("type")) {
            "detach" -> ScrollFollowEvent.Detach
            "follow" -> ScrollFollowEvent.Follow
            "reset" -> ScrollFollowEvent.Reset
            "close" -> ScrollFollowEvent.Close
            else -> throw ChatWireException("unknown scroll follow event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses a saved snapshot. Null, blank, malformed/non-object JSON and wrong
     * field types (including `"true"` and `1` for `detached`) fall back to
     * defaults; unknown fields are ignored.
     */
    fun restore(savedJson: String?): ScrollFollowStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseChatJsonObject(savedJson)
            ScrollFollowStateDto(detached = obj.optionalChatBoolean("detached"))
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: a stable boolean state is always valid. */
    fun invariantsHold(status: ScrollFollowStateDto): Boolean = true
}
