package com.simplechat.app.ui.chat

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
