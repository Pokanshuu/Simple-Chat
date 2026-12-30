package com.simplechat.app.ui.chat

/**
 * Public-to-the-package entry points for the pure-Kotlin chat-presentation
 * derivations: run the pure derivation and map the response back to the input
 * `UiMessage`s with contract validation (see `ChatPresentation.kt`).
 *
 * The overview and shared JSON dialect live in `ChatPresentation.kt`; DTOs and
 * request builders in `ChatPresentationParts2.kt`; the pure derivations and
 * strict wire decoding in `ChatPresentationParts3.kt`; the response mapping in
 * `ChatPresentationParts4.kt`.
 */

/**
 * Derives the share groups for the visible branch and maps them back to the
 * input `UiMessage` instances. Never returns an empty list for a non-empty
 * input; an empty input legitimately yields an empty list.
 */
internal fun chatShareGroups(messages: List<UiMessage>): List<MessageShareGroup> {
    val request = chatShareGroupsRequest(messages)
    val response = messageShareGroupsResponse(request)
    return mapChatShareGroups(response, messages)
}

/**
 * Expands a multi-select delete into the ids that are really deleted through
 * the pure-Kotlin [deletionMessageIdsResponse] derivation; this is what the
 * public [deletionMessageIds] delegates to.
 *
 * Even an empty selection goes through the same derivation. Throws
 * [IllegalStateException] if a response violates the contract.
 */
internal fun chatDeletionMessageIds(
    messages: List<UiMessage>,
    selectedIds: Set<String>,
): Set<String> {
    val request = chatDeletionMessageIdsRequest(messages, selectedIds)
    val response = deletionMessageIdsResponse(request)
    return mapChatDeletionMessageIds(response, messages)
}

/**
 * Derives the rendered chat rows through the pure-Kotlin
 * [messageListEntriesResponse] derivation; this is what the public
 * [messageListEntries] delegates to.
 *
 * Throws [IllegalStateException] if a response violates the contract — a silent
 * empty list would blank the chat list.
 */
internal fun chatMessageListEntries(
    messages: List<UiMessage>,
    selecting: Boolean,
): List<MessageListEntry> {
    val request = chatMessageListEntriesRequest(messages, selecting)
    val response = messageListEntriesResponse(request)
    return mapChatMessageListEntries(response, messages)
}
