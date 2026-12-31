package com.simplechat.app.ui.chat

import com.simplechat.core.chatDeletionMessageIdsResponse
import com.simplechat.core.chatMessageListEntriesResponse
import com.simplechat.core.chatShareGroupAvailable
import com.simplechat.core.chatShareGroupsResponse
import com.simplechat.core.chatSingleMessageGroupsResponse

/**
 * Thin UniFFI adapters for the Rust chat-presentation plan
 * (`chat_runtime::p13_content::chat_presentation`).
 *
 * Each adapter only: builds the typed request from the host's `UiMessage`s
 * ([ChatPresentationParts2]), encodes it with [ChatPresentationJson], calls the
 * stateless Rust export, and hands the response JSON to the strict decoder +
 * mapping ([mapChatShareGroupsResponse] / [mapChatDeletionMessageIdsResponse] /
 * [mapChatMessageListEntriesResponse] / [mapChatSingleMessageGroupsResponse]
 * in [ChatPresentationParts4]).
 *
 * A `null` FFI answer (only possible for malformed request JSON) or a response
 * that violates the contract throws [IllegalStateException]. There is no
 * Kotlin fallback and no second derivation.
 */

/**
 * Derives the share groups for the visible branch and maps them back to the
 * input `UiMessage` instances (Rust `chatShareGroupsResponse`). Never returns
 * an empty list for a non-empty input; an empty input legitimately yields an
 * empty list.
 */
internal fun chatPresentationShareGroups(messages: List<UiMessage>): List<MessageShareGroup> {
    val request = ChatPresentationJson.encodeToString(
        ChatShareGroupsRequestDto.serializer(),
        chatShareGroupsRequest(messages),
    )
    return mapChatShareGroupsResponse(chatShareGroupsResponse(request), messages)
}

/**
 * Expands a multi-select delete into the ids that are really deleted through
 * the Rust deletion plan (`chatDeletionMessageIdsResponse`); this is what the
 * public [deletionMessageIds] delegates to.
 *
 * Even an empty selection goes through the same derivation. Throws
 * [IllegalStateException] if a response violates the contract.
 */
internal fun chatPresentationDeletionMessageIds(
    messages: List<UiMessage>,
    selectedIds: Set<String>,
): Set<String> {
    val request = ChatPresentationJson.encodeToString(
        ChatDeletionMessageIdsRequestDto.serializer(),
        chatDeletionMessageIdsRequest(messages, selectedIds),
    )
    return mapChatDeletionMessageIdsResponse(chatDeletionMessageIdsResponse(request), messages)
}

/**
 * Derives the rendered chat rows through the Rust list plan
 * (`chatMessageListEntriesResponse`); this is what the public
 * [messageListEntries] delegates to.
 *
 * Throws [IllegalStateException] if a response violates the contract — a silent
 * empty list would blank the chat list.
 */
internal fun chatPresentationListEntries(
    messages: List<UiMessage>,
    selecting: Boolean,
): List<MessageListEntry> {
    val request = ChatPresentationJson.encodeToString(
        ChatMessageListEntriesRequestDto.serializer(),
        chatMessageListEntriesRequest(messages, selecting),
    )
    return mapChatMessageListEntriesResponse(chatMessageListEntriesResponse(request), messages)
}

/**
 * Availability for a direct (non-derived) [MessageShareGroup] construction:
 * the exact same predicate as the plan's per-group `available` flag, evaluated
 * by Rust over the given members (`chatShareGroupAvailable`). Keeps the old
 * default for per-message delete groups and excerpt quotes without a second
 * Kotlin copy of the rule.
 */
internal fun chatPresentationGroupAvailable(messages: List<UiMessage>): Boolean {
    val request = ChatPresentationJson.encodeToString(
        ChatShareGroupsRequestDto.serializer(),
        ChatShareGroupsRequestDto(messages = messages.map(::chatShareMessageDto)),
    )
    return chatShareGroupAvailable(request) ?: error("chatShareGroupAvailable returned null")
}

/**
 * One selectable group per visible message for multi-select delete mode (Rust
 * `chatSingleMessageGroupsResponse`): each message is its own group and its
 * `available` flag follows the same Rust rule as share groups. This is the
 * batched replacement for mapping `MessageShareGroup(it.id, listOf(it))` over
 * every visible message (one plan call per list instead of one availability
 * call per message).
 */
internal fun chatPresentationSingleMessageGroups(messages: List<UiMessage>): List<MessageShareGroup> {
    val request = ChatPresentationJson.encodeToString(
        ChatShareGroupsRequestDto.serializer(),
        chatShareGroupsRequest(messages),
    )
    return mapChatSingleMessageGroupsResponse(chatSingleMessageGroupsResponse(request), messages)
}
