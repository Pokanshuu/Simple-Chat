package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json


internal fun chatDeletionMessageIds(
    messages: List<UiMessage>,
    selectedIds: Set<String>,
): Set<String> {
    val operation = "deletionMessageIds"
    requireChatPresentationNative(operation)
    val requestJson = encodeChatPresentationRequest(operation) {
        ChatPresentationJson.encodeToString(
            ChatDeletionMessageIdsRequestDto.serializer(),
            chatDeletionMessageIdsRequest(messages, selectedIds),
        )
    }
    val responseJson = callChatPresentation(operation, "chatDeletionMessageIds") {
        NativeCore.chatDeletionMessageIds(requestJson)
    }
    return mapChatDeletionMessageIdsResponse(responseJson, messages)
}


/**
 * Derives the rendered chat rows through the stateless Rust JNI function
 * `NativeCore.chatMessageListEntries`; this is what the public
 * [messageListEntries] delegates to.
 *
 * Throws [IllegalStateException] on any failure / inconsistent response — a
 * silent empty list would blank the chat list.
 */

internal fun chatMessageListEntries(
    messages: List<UiMessage>,
    selecting: Boolean,
): List<MessageListEntry> {
    val operation = "messageListEntries"
    requireChatPresentationNative(operation)
    val requestJson = encodeChatPresentationRequest(operation) {
        ChatPresentationJson.encodeToString(
            ChatMessageListEntriesRequestDto.serializer(),
            chatMessageListEntriesRequest(messages, selecting),
        )
    }
    val responseJson = callChatPresentation(operation, "chatMessageListEntries") {
        NativeCore.chatMessageListEntries(requestJson)
    }
    return mapChatMessageListEntriesResponse(responseJson, messages)
}
