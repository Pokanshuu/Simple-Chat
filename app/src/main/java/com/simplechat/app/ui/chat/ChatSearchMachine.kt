package com.simplechat.app.ui.chat

/**
 * One chat-search intent, ported one-for-one from the former Rust
 * `chat_ui::chat_search::ChatSearchEvent` (4 events).
 *
 * Wire JSON (`{"type":"<camelCase variant>", ...}`):
 * - `{"type":"request","messageId":"m1","query":"needle","reasoningMatch":false}`
 * - `{"type":"markReady","request":1}`
 * - `{"type":"dismiss"}`
 * - `{"type":"close"}`
 */
internal sealed interface ChatSearchEvent {
    /** Start a jump to `messageId`; null/blank clears the target but keeps the counter. */
    data class Request(
        val messageId: String?,
        val query: String,
        val reasoningMatch: Boolean,
    ) : ChatSearchEvent

    /** Mark the current target ready only when its request token matches. */
    data class MarkReady(val request: Long) : ChatSearchEvent

    /** Clear the active target, keeping the request counter (old `dismissSearch()`). */
    data object Dismiss : ChatSearchEvent

    /** Reset target and counter to defaults; keeps the controller usable. */
    data object Close : ChatSearchEvent
}

/**
 * Pure Kotlin in-conversation search navigation state machine (formerly Rust
 * `chat_ui::chat_search`, the 13th independent stateful UI registry).
 *
 * - `target` is the active search target (message id, query, request token,
 *   `ready` flag and `reasoningMatch` flag), or `null` when no search jump is
 *   active;
 * - `counter` is the monotonically increasing request sequence used to give
 *   every jump a fresh token. It never rolls back when a target is dismissed
 *   or a reveal fails; it saturates at `Long.MAX_VALUE` (the former `u64`
 *   range clamped to the Kotlin `Long` DTO) and only `close` resets it.
 *
 * Rules:
 * - a non-blank `messageId` increments `counter` and installs a new target with
 *   `request = counter` and `ready = false`, replacing any previous target;
 *   `messageId: null`, missing or blank clears `target` and leaves `counter`
 *   untouched (old `targetMessageId == null` case). `query` defaults to `""`
 *   and `reasoningMatch` to `false`;
 * - `markReady` sets `ready = true` only when the current target's `request`
 *   equals the given token; a stale token is a no-op; `ready` never flips back
 *   except by a new `request`;
 * - `dismiss` clears `target`, keeps `counter`;
 * - `close` resets both to defaults, idempotently.
 *
 * Invariants: a present target has a non-blank message id and the counter is
 * never smaller than the target's request token.
 */
internal object ChatSearchMachine {
    fun defaultState(): ChatSearchStateDto = ChatSearchStateDto()

    fun normalized(state: ChatSearchStateDto): ChatSearchStateDto {
        var target = state.target
        var counter = state.counter
        if (target != null && target.messageId.trim().isEmpty()) target = null
        if (target != null && counter < target.request) counter = target.request
        return state.copy(target = target, counter = counter)
    }

    fun invariantsHold(state: ChatSearchStateDto): Boolean {
        val target = state.target ?: return true
        return target.messageId.trim().isNotEmpty() && state.counter >= target.request
    }

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ChatSearchStateDto, event: ChatSearchEvent): ChatSearchStateDto {
        val base = normalized(current)
        return when (event) {
            is ChatSearchEvent.Request -> {
                val messageId = event.messageId?.takeIf { it.trim().isNotEmpty() }
                if (messageId == null) {
                    // Old `targetMessageId == null` case: clear the target, keep
                    // the counter untouched.
                    normalized(base.copy(target = null))
                } else {
                    // `u64::saturating_add(1)`, clamped to the Kotlin Long DTO.
                    val counter = if (base.counter >= Long.MAX_VALUE) Long.MAX_VALUE else base.counter + 1
                    normalized(
                        base.copy(
                            target = SearchTargetDto(
                                messageId = messageId,
                                query = event.query,
                                request = counter,
                                ready = false,
                                reasoningMatch = event.reasoningMatch,
                            ),
                            counter = counter,
                        ),
                    )
                }
            }

            is ChatSearchEvent.MarkReady -> {
                val target = base.target
                if (target != null && target.request == event.request) {
                    base.copy(target = target.copy(ready = true))
                } else {
                    base
                }
            }

            ChatSearchEvent.Dismiss -> base.copy(target = null)
            ChatSearchEvent.Close -> return defaultState()
        }
    }

    /**
     * Parses one event JSON. `request` defaults optional `messageId` to
     * `null`, `query` to `""` and `reasoningMatch` to `false`; `markReady`
     * requires a plain non-negative JSON integer `request` (quoted numbers,
     * negatives, booleans and floats are rejected); unknown `type` and
     * snake_case names are rejected; unknown extra fields are ignored.
     */
    fun parseEvent(eventJson: String): ChatSearchEvent? = try {
        val obj = parseChatUiJsonObject(eventJson)
        when (val type = obj.requiredUiString("type")) {
            "request" -> ChatSearchEvent.Request(
                messageId = obj.optionalUiStringOrNull("messageId"),
                query = obj.optionalUiStringDefaultEmpty("query"),
                reasoningMatch = obj.optionalUiBoolean("reasoningMatch"),
            )

            "markReady" -> ChatSearchEvent.MarkReady(obj.requiredUiUInt64Clamped("request"))
            "dismiss" -> ChatSearchEvent.Dismiss
            "close" -> ChatSearchEvent.Close
            else -> throw ChatUiWireException("unknown chat search event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Strict snapshot decode matching the former Rust `restore`: `null`/blank
     * input restores defaults; malformed JSON, a non-object root and wrong
     * field types throw; unknown fields are ignored, missing fields default,
     * a blank target message id drops the target and `counter` is clamped to at
     * least the target's request token.
     */
    fun restoreStrict(savedJson: String?): ChatSearchStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        val obj = parseChatUiJsonObject(savedJson)
        val target = obj.optionalUiObjectOrNull("target")?.let { raw ->
            SearchTargetDto(
                messageId = raw.optionalUiStringDefaultEmpty("messageId"),
                query = raw.optionalUiStringDefaultEmpty("query"),
                request = raw.optionalUiUInt64Clamped("request"),
                ready = raw.optionalUiBoolean("ready"),
                reasoningMatch = raw.optionalUiBoolean("reasoningMatch"),
            )
        }
        return normalized(
            ChatSearchStateDto(
                target = target,
                counter = obj.optionalUiUInt64Clamped("counter"),
            ),
        )
    }

    /** Lenient snapshot decode: corrupt/wrong-shape input starts from defaults. */
    fun restore(savedJson: String?): ChatSearchStateDto = try {
        restoreStrict(savedJson)
    } catch (_: Exception) {
        defaultState()
    }
}
