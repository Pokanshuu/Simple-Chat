package com.simplechat.app.ui.chat

/**
 * One conversation-transition intent, ported one-for-one from the former Rust
 * `chat_ui::conversation_transition::ConversationTransitionEvent`.
 */
internal sealed interface ConversationTransitionEvent {
    /** Start the switch effect for [conversationId] (`null` when there is no conversation). */
    data class BeginConversationChange(val conversationId: String?) : ConversationTransitionEvent

    /** Finish/cancel the switch effect: clear switching, loading and showLoading. */
    data object FinishConversationChange : ConversationTransitionEvent

    /** Delayed spinner effect result (ignored unless loading). */
    data object ShowSpinner : ConversationTransitionEvent

    /** Hide the spinner without ending the switch. */
    data object HideSpinner : ConversationTransitionEvent
    data object Reset : ConversationTransitionEvent
    data object Close : ConversationTransitionEvent
}

/**
 * Pure Kotlin conversation-switch transition state machine (formerly
 * `chat_ui::conversation_transition`).
 *
 * - `previousConversationId` records whether a conversation id had been
 *   observed before (drives "from another conversation" spinner eligibility);
 * - `switching` means the switch effect owns the list while it replaces content;
 * - `loading` means a switch from another conversation is in progress;
 * - `showLoading` is the spinner actually visible after `SpinnerDelayMs`.
 *
 * Compose still runs the dissolve `Animatable`, measures/scrolls the list,
 * decides the spinner delay and renders the spinner. Follow loops must read
 * the snapshot live, never as a captured plain value.
 */

private fun cleanConversationId(id: String?): String? = id?.takeIf { it.trim().isNotEmpty() }

/**
 * Normalization: blank previous ids become `null`; `loading` without
 * `switching` and `showLoading` without `loading` are cleared.
 */
internal fun ConversationTransitionStateDto.normalized(): ConversationTransitionStateDto {
    var nextLoading = loading
    var nextShowLoading = showLoading
    if (nextLoading && !switching) nextLoading = false
    if (nextShowLoading && !nextLoading) nextShowLoading = false
    return copy(
        loading = nextLoading,
        showLoading = nextShowLoading,
        previousConversationId = cleanConversationId(previousConversationId),
    )
}

/**
 * Invariants: loading implies switching; showLoading implies loading; a
 * previous id (if present) is non-blank.
 */
internal fun ConversationTransitionStateDto.invariantsHold(): Boolean =
    (!loading || switching) &&
        (!showLoading || loading) &&
        (previousConversationId == null || previousConversationId.trim().isNotEmpty())

/**
 * Pure transition: returns the state after [event] without mutating [this].
 *
 * `beginConversationChange` computes `fromAnother = previous != null` **before**
 * storing the new previous id. For a null/blank id: switching/loading/showLoading
 * are cleared and previous becomes null. For a non-null id: switching=true,
 * loading=fromAnother, showLoading=false. `finishConversationChange` clears all
 * three flags but keeps the previous id. `showSpinner` is accepted only while
 * loading; `hideSpinner` just hides it.
 */
internal fun ConversationTransitionStateDto.apply(event: ConversationTransitionEvent): ConversationTransitionStateDto {
    val base = normalized()
    val next = when (event) {
        is ConversationTransitionEvent.BeginConversationChange -> {
            val id = cleanConversationId(event.conversationId)
            val fromAnother = base.previousConversationId != null
            if (id == null) {
                base.copy(
                    switching = false,
                    loading = false,
                    showLoading = false,
                    previousConversationId = null,
                )
            } else {
                base.copy(
                    switching = true,
                    loading = fromAnother,
                    showLoading = false,
                    previousConversationId = id,
                )
            }
        }

        ConversationTransitionEvent.FinishConversationChange ->
            base.copy(switching = false, loading = false, showLoading = false)

        ConversationTransitionEvent.ShowSpinner ->
            if (base.loading) base.copy(showLoading = true) else base

        ConversationTransitionEvent.HideSpinner -> base.copy(showLoading = false)
        ConversationTransitionEvent.Reset, ConversationTransitionEvent.Close -> return ConversationTransitionStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON. `beginConversationChange` accepts an optional string
 * `conversationId` (missing/`null` -> null; numbers/booleans/arrays rejected);
 * the remaining events are unit variants that ignore unknown fields. Malformed
 * JSON, non-object roots, wrong types and unknown types return `null`.
 */
internal fun parseConversationTransitionEvent(eventJson: String): ConversationTransitionEvent? = try {
    val obj = parseComposerJsonObject(eventJson)
    when (val type = obj.composerString("type")) {
        "beginConversationChange" ->
            ConversationTransitionEvent.BeginConversationChange(obj.composerStringOrNull("conversationId"))

        "finishConversationChange" -> ConversationTransitionEvent.FinishConversationChange
        "showSpinner" -> ConversationTransitionEvent.ShowSpinner
        "hideSpinner" -> ConversationTransitionEvent.HideSpinner
        "reset" -> ConversationTransitionEvent.Reset
        "close" -> ConversationTransitionEvent.Close
        else -> throw ComposerWireException("unknown conversation transition event type '$type'")
    }
} catch (_: Exception) {
    null
}

/**
 * Decodes a saved snapshot. Blank/null input restores defaults; malformed JSON,
 * non-object roots and wrong field types return `null`. Unknown fields are
 * ignored, missing fields default and impossible flag combinations are cleared
 * by [normalized].
 */
internal fun decodeConversationTransitionState(savedJson: String?): ConversationTransitionStateDto? {
    if (savedJson == null || savedJson.trim().isEmpty()) return ConversationTransitionStateDto()
    return try {
        val obj = parseComposerJsonObject(savedJson)
        ConversationTransitionStateDto(
            switching = obj.composerBooleanOrDefault("switching", false),
            loading = obj.composerBooleanOrDefault("loading", false),
            showLoading = obj.composerBooleanOrDefault("showLoading", false),
            previousConversationId = obj.composerStringOrNull("previousConversationId"),
        ).normalized()
    } catch (_: Exception) {
        null
    }
}
