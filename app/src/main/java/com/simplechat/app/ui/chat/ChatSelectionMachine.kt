package com.simplechat.app.ui.chat

/**
 * One chat-selection intent, ported one-for-one from the former Rust
 * `chat_ui::chat_selection::ChatSelectionEvent` (6 events).
 *
 * Wire JSON (`{"type":"<camelCase variant>", ...}`):
 * - `{"type":"setComposerOwner","id":"conv-1"}` / `{"type":"setComposerOwner"}`
 * - `{"type":"clearComposerOwner"}`
 * - `{"type":"setDeleteSelectionMode","value":true}`
 * - `{"type":"beginTextSelection","messageId":"m1"}`
 * - `{"type":"dismissTextSelection","messageId":"m1"}` / without `messageId`
 * - `{"type":"close"}`
 */
internal sealed interface ChatSelectionEvent {
    /** Set the conversation owning the composer; `null` or a blank id clears it. */
    data class SetComposerOwner(val id: String?) : ChatSelectionEvent

    /** Clear the composer owner (idempotent). */
    data object ClearComposerOwner : ChatSelectionEvent

    /** Enter/leave per-message delete multi-select mode. */
    data class SetDeleteSelectionMode(val value: Boolean) : ChatSelectionEvent

    /** Mark the message owning the active text selection; a blank id clears it. */
    data class BeginTextSelection(val messageId: String) : ChatSelectionEvent

    /** Clear the selection unconditionally (`null`) or only when the id matches. */
    data class DismissTextSelection(val messageId: String?) : ChatSelectionEvent

    /** Reset all three fields to defaults; idempotent; keeps the controller usable. */
    data object Close : ChatSelectionEvent
}

/**
 * Pure Kotlin chat-selection / draft-ownership state machine (formerly Rust
 * `chat_ui::chat_selection`, the 9th independent stateful UI registry).
 *
 * The three fields are completely independent — the old ChatScreen state
 * allowed any combination (a composer owner mid-switch, per-message delete mode
 * and an active text selection), so each event changes only its own field.
 *
 * Invariants (enforced by [normalized] after every event and restore):
 * 1. `composerOwner`, when present, is non-blank.
 * 2. `textSelectionMessageId`, when present, is non-blank.
 *
 * Non-blank ids are stored verbatim (never trimmed); blank ids normalize to
 * `null`. `null` for [ChatSelectionStateDto.composerOwner] means "no
 * conversation owns the composer yet" (initial state / after a clear); the
 * reserved new-conversation token mapping stays at the ChatScreen boundary in
 * [composerOwnerToken] / [composerOwnerKey].
 */
internal object ChatSelectionMachine {
    fun defaultState(): ChatSelectionStateDto = ChatSelectionStateDto()

    private fun clean(value: String?): String? = value?.takeIf { it.trim().isNotEmpty() }

    /** Canonicalizes blank ids to absent without changing any other field. */
    fun normalized(state: ChatSelectionStateDto): ChatSelectionStateDto = state.copy(
        composerOwner = clean(state.composerOwner),
        textSelectionMessageId = clean(state.textSelectionMessageId),
    )

    /** Invariants: every present id is non-blank. There are no cross-field invariants. */
    fun invariantsHold(state: ChatSelectionStateDto): Boolean =
        (state.composerOwner == null || state.composerOwner.trim().isNotEmpty()) &&
            (state.textSelectionMessageId == null || state.textSelectionMessageId.trim().isNotEmpty())

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ChatSelectionStateDto, event: ChatSelectionEvent): ChatSelectionStateDto {
        val base = normalized(current)
        val next = when (event) {
            is ChatSelectionEvent.SetComposerOwner -> base.copy(composerOwner = event.id)
            ChatSelectionEvent.ClearComposerOwner -> base.copy(composerOwner = null)
            is ChatSelectionEvent.SetDeleteSelectionMode ->
                base.copy(deleteSelectionMode = event.value)

            is ChatSelectionEvent.BeginTextSelection ->
                base.copy(textSelectionMessageId = event.messageId)

            is ChatSelectionEvent.DismissTextSelection -> when (val id = event.messageId) {
                // Old `dismiss()`: clear the active selection (if any).
                null -> base.copy(textSelectionMessageId = null)
                // Old `if (this.messageId == messageId) dismiss()`: only the exact
                // same message id clears the selection; a blank id matches nothing
                // because stored ids are never blank.
                else -> if (base.textSelectionMessageId == id) {
                    base.copy(textSelectionMessageId = null)
                } else {
                    base
                }
            }

            ChatSelectionEvent.Close -> return defaultState()
        }
        return normalized(next)
    }

    /**
     * Parses one event JSON. Missing optional `id` / `messageId` clear the
     * field; explicit `null`, unknown `type`, snake_case names, missing
     * required fields and wrong field types (quoted numbers/booleans, numbers
     * for strings, arrays, objects) are rejected. Unknown extra fields are
     * ignored. Returns `null` for a rejected event (caller state is unchanged).
     */
    fun parseEvent(eventJson: String): ChatSelectionEvent? = try {
        val obj = parseChatUiJsonObject(eventJson)
        when (val type = obj.requiredUiString("type")) {
            "setComposerOwner" -> ChatSelectionEvent.SetComposerOwner(
                obj.optionalUiStringOrNull("id"),
            )

            "clearComposerOwner" -> ChatSelectionEvent.ClearComposerOwner
            "setDeleteSelectionMode" -> ChatSelectionEvent.SetDeleteSelectionMode(
                obj.requiredUiBoolean("value"),
            )

            "beginTextSelection" -> ChatSelectionEvent.BeginTextSelection(
                obj.requiredUiString("messageId"),
            )

            "dismissTextSelection" -> ChatSelectionEvent.DismissTextSelection(
                obj.optionalUiStringOrNull("messageId"),
            )

            "close" -> ChatSelectionEvent.Close
            else -> throw ChatUiWireException("unknown chat selection event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Strict snapshot decode matching the former Rust `restore`: `null`/blank
     * input restores defaults; malformed JSON, a non-object root and wrong
     * field types throw; unknown fields are ignored, missing fields take their
     * defaults and blank ids repair to `null` (non-blank ids stay verbatim).
     */
    fun restoreStrict(savedJson: String?): ChatSelectionStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        val obj = parseChatUiJsonObject(savedJson)
        return normalized(
            ChatSelectionStateDto(
                composerOwner = obj.optionalUiStringOrNull("composerOwner"),
                deleteSelectionMode = obj.optionalUiBoolean("deleteSelectionMode"),
                textSelectionMessageId = obj.optionalUiStringOrNull("textSelectionMessageId"),
            ),
        )
    }

    /** Lenient snapshot decode: corrupt/wrong-shape input starts from defaults. */
    fun restore(savedJson: String?): ChatSelectionStateDto = try {
        restoreStrict(savedJson)
    } catch (_: Exception) {
        defaultState()
    }
}
