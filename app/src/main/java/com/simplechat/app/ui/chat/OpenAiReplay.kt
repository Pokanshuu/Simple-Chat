package com.simplechat.app.ui.chat

import com.simplechat.app.net.AgentRuntimeState
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.OutMessageDto
import com.simplechat.app.net.ReplyBlock

/**
 * G4: DeepSeek's OpenAI-compatible Chat Completions endpoint requires
 * `reasoning_content` on **every** historical assistant message when the current
 * request combines thinking mode with tools. Without it the API can answer 400.
 *
 * These helpers are pure so the rule is testable and can be ported verbatim to
 * Swift if iOS keeps its own request adapter:
 *
 * - [replayableAssistantReasoning] extracts only reasoning the model actually
 *   produced. Edited-reply `inherited` thinking is display-only and must never be
 *   replayed as model reasoning.
 * - [openAiToolReplayGuard] decides whether the turn can safely send tools. If any
 *   message that will be sent lacks replayable reasoning, tools are disabled for
 *   the turn and the host shows one explanatory banner instead of risking a 400.
 * - The caller strips `reasoningContent` whenever tools are not being sent (or the
 *   guard failed), so non-tool / non-thinking requests keep their old bytes.
 */
internal fun replayableAssistantReasoning(message: UiMessage): String? {
    if (message.role != MessageRole.ASSISTANT) return null
    val thinkingBlocks = message.timeline.filterIsInstance<ReplyBlock.Thinking>()
    val ownThinking = thinkingBlocks
        .filterNot { it.inherited }
        .joinToString("") { it.thinking }
    if (ownThinking.isNotBlank()) return ownThinking
    // An edited reply may only carry the previous answer's display-only chain.
    // Its `reasoning` field mirrors that inherited text, which is not valid
    // model reasoning for replay (no signature / belongs to an earlier answer).
    if (thinkingBlocks.any { it.inherited }) return null
    return message.reasoning?.takeIf { it.isNotBlank() }
}

/** Assistant id → replayable reasoning text for one outgoing history snapshot. */
internal fun outgoingReasoningByMessageId(messages: List<UiMessage>): Map<String, String> =
    messages.mapNotNull { message ->
        replayableAssistantReasoning(message)?.let { message.id to it }
    }.toMap()

/** Result of projecting history into Chat Completions request messages. */
internal data class OutgoingRequest(
    val messages: List<OutMessageDto>,
    /** Replayable reasoning for every outgoing assistant that has it. */
    val reasoningByMessageId: Map<String, String>,
    /** Assistant message ids that survived prompt filtering (will actually be sent). */
    val sendableAssistantIds: List<String>,
)

/** Outcome of the G4 guard; `toolsDisabled` means history cannot satisfy the rule. */
internal data class OpenAiToolReplayGuard(
    val missingReasoningIds: List<String>,
) {
    val toolsDisabled: Boolean get() = missingReasoningIds.isNotEmpty()
}

/**
 * Only Chat Completions + thinking + tools is affected:
 * - Responses API uses its own encrypted reasoning items and never needed this;
 * - Anthropic sends thinking blocks, not `reasoning_content`;
 * - without thinking or without tools the field is optional/irrelevant.
 */
internal fun openAiToolReplayGuard(
    apiStyle: ApiStyle,
    thinkingEnabled: Boolean,
    toolsWouldBeOffered: Boolean,
    sendableAssistantIds: List<String>,
    reasoningByMessageId: Map<String, String>,
): OpenAiToolReplayGuard {
    if (apiStyle != ApiStyle.OPENAI || !thinkingEnabled || !toolsWouldBeOffered) {
        return OpenAiToolReplayGuard(emptyList())
    }
    return OpenAiToolReplayGuard(
        sendableAssistantIds.filter { id -> reasoningByMessageId[id].isNullOrBlank() },
    )
}

/**
 * Conservative "could this first agent round send any tool?" test, from the same
 * runtime capabilities the harness consumes. If true and the guard fails we
 * disable all of them, so no route-specific tool can leak through later.
 */
internal fun AgentRuntimeState.mayOfferTools(): Boolean =
    webEnabled || webFetchEnabled || imageExposed || nativeFetchEnabled || nativeSearchEnabled
