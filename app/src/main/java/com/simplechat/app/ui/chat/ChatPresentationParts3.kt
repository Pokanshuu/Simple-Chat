package com.simplechat.app.ui.chat

import kotlinx.serialization.json.JsonObject

/**
 * Pure derivations (request DTO → response DTO) and strict wire decoding
 * (serde-compatible field typing) for the chat-presentation DTOs. DTOs and
 * request builders live in `ChatPresentationParts2.kt`; response mapping lives
 * in `ChatPresentationParts4.kt`.
 */

// ── Pure derivations: request DTO → response DTO ─────────────────────────────

/**
 * Ordered index groups, one per share / delete group: a user message always
 * opens a new group; a non-user message joins the previous group only when that
 * group's last message is a user message, otherwise it opens a group of its own
 * (an orphan answer). Groups are never empty, so `groups[0]` is always a
 * message index.
 */
internal fun chatShareGroupIndices(messages: List<ChatShareMessageDto>): List<List<Int>> {
    val groups = ArrayList<MutableList<Int>>()
    for ((index, message) in messages.withIndex()) {
        val lastGroup = groups.lastOrNull()
        val lastIndex = lastGroup?.lastOrNull()
        val appendToPrevious = lastIndex != null &&
            message.role != CHAT_PRESENTATION_USER_ROLE &&
            messages[lastIndex].role == CHAT_PRESENTATION_USER_ROLE
        if (!appendToPrevious) groups.add(ArrayList())
        groups.last().add(index)
    }
    return groups
}

/**
 * Derives the share groups from [request] without side effects or retained
 * state. `available = no streaming member && some member with content or an
 * attachment`, evaluated over the group's own members only.
 */
internal fun messageShareGroupsResponse(request: ChatShareGroupsRequestDto): ChatShareGroupsResponseDto {
    val messages = request.messages
    val groups = chatShareGroupIndices(messages).map { indices ->
        val members = indices.map { messages[it] }
        val available = members.none { it.streaming } &&
            members.any { it.hasContent || it.hasAttachments }
        ChatShareGroupDto(
            id = members.first().id,
            messageIds = members.map { it.id },
            available = available,
        )
    }
    return ChatShareGroupsResponseDto(groups = groups)
}

/**
 * Derives the ids a multi-select delete really removes from [request] without
 * side effects or retained state: a selected id not in `messages` is ignored;
 * selecting any user message in a group expands to the whole group; otherwise
 * only selected messages are emitted; ids are deduplicated in group then
 * message order.
 */
internal fun deletionMessageIdsResponse(
    request: ChatDeletionMessageIdsRequestDto,
): ChatDeletionMessageIdsResponseDto {
    if (request.selectedIds.isEmpty()) return ChatDeletionMessageIdsResponseDto(emptyList())
    val messages = request.messages
    val selected: Set<String> = request.selectedIds.toHashSet()
    val seen = LinkedHashSet<String>()
    for (group in chatShareGroupIndices(messages)) {
        val selectedInGroup = group.filter { messages[it].id in selected }
        if (selectedInGroup.isEmpty()) continue
        val expandsToWholeGroup = selectedInGroup.any { messages[it].role == CHAT_PRESENTATION_USER_ROLE }
        val expanded = if (expandsToWholeGroup) group else selectedInGroup
        for (index in expanded) seen.add(messages[index].id)
    }
    return ChatDeletionMessageIdsResponseDto(ids = seen.toList())
}

/**
 * Derives the rendered message rows from [request] without side effects or
 * retained state: every non-deleted message emits its main row (and, when
 * `!selecting && !streaming && variantCount > 1`, a branch footer); a
 * `deletedNavigation` message emits only its footer when one exists and is
 * otherwise omitted; `lastOnPath` is decided by the final input index.
 */
internal fun messageListEntriesResponse(
    request: ChatMessageListEntriesRequestDto,
): ChatMessageListEntriesResponseDto {
    val messages = request.messages
    val lastIndex = messages.lastIndex
    val entries = ArrayList<ChatMessageListEntryDto>()
    for ((index, message) in messages.withIndex()) {
        val lastOnPath = index == lastIndex
        val hasFooter = !request.selecting && !message.streaming && message.variantCount > 1
        fun footerEntry(): ChatMessageListEntryDto = ChatMessageListEntryDto(
            key = "branch-footer:${message.parentId}",
            messageId = message.id,
            messageIndex = index,
            lastOnPath = lastOnPath,
            footer = true,
            separateActions = false,
        )
        if (message.deletedNavigation) {
            if (hasFooter) entries.add(footerEntry())
        } else {
            entries.add(
                ChatMessageListEntryDto(
                    key = message.id,
                    messageId = message.id,
                    messageIndex = index,
                    lastOnPath = lastOnPath,
                    footer = false,
                    separateActions = hasFooter,
                ),
            )
            if (hasFooter) entries.add(footerEntry())
        }
    }
    return ChatMessageListEntriesResponseDto(entries = entries)
}

// ── Strict wire decoding (serde-compatible field typing) ─────────────────────

private fun decodeShareMessage(obj: JsonObject): ChatShareMessageDto = ChatShareMessageDto(
    id = obj.requiredChatString("id"),
    role = obj.requiredChatString("role"),
    streaming = obj.requiredChatBoolean("streaming"),
    hasContent = obj.requiredChatBoolean("hasContent"),
    hasAttachments = obj.requiredChatBoolean("hasAttachments"),
)

/**
 * Decodes and strictly validates one share-group request
 * (`{messages: [{id, role, streaming, hasContent, hasAttachments}]}`). Unknown
 * fields are ignored at every level; missing required fields and wrong JSON
 * types (quoted numbers/booleans included) return `null`.
 */
internal fun decodeChatShareGroupsRequest(json: String): ChatShareGroupsRequestDto? = try {
    val obj = parseChatJsonObject(json)
    ChatShareGroupsRequestDto(
        messages = obj.requiredChatObjectArray("messages").map(::decodeShareMessage),
    )
} catch (_: Exception) {
    null
}

/** Decodes `{groups: [{id, messageIds, available}]}` strictly; malformed input returns `null`. */
internal fun decodeChatShareGroupsResponse(json: String): ChatShareGroupsResponseDto? = try {
    val obj = parseChatJsonObject(json)
    ChatShareGroupsResponseDto(
        groups = obj.requiredChatObjectArray("groups").map { group ->
            ChatShareGroupDto(
                id = group.requiredChatString("id"),
                messageIds = group.requiredChatStringArray("messageIds"),
                available = group.requiredChatBoolean("available"),
            )
        },
    )
} catch (_: Exception) {
    null
}

/**
 * Decodes and strictly validates one delete-expansion request
 * (`{messages: [...same DTO...], selectedIds: [...]}`). All fields are required.
 */
internal fun decodeChatDeletionMessageIdsRequest(json: String): ChatDeletionMessageIdsRequestDto? = try {
    val obj = parseChatJsonObject(json)
    ChatDeletionMessageIdsRequestDto(
        messages = obj.requiredChatObjectArray("messages").map(::decodeShareMessage),
        selectedIds = obj.requiredChatStringArray("selectedIds"),
    )
} catch (_: Exception) {
    null
}

/** Decodes `{ids: [...]}` strictly; malformed input returns `null`. */
internal fun decodeChatDeletionMessageIdsResponse(json: String): ChatDeletionMessageIdsResponseDto? = try {
    val obj = parseChatJsonObject(json)
    ChatDeletionMessageIdsResponseDto(ids = obj.requiredChatStringArray("ids"))
} catch (_: Exception) {
    null
}

/**
 * Decodes and strictly validates one message-row request
 * (`{messages: [{id, parentId, streaming, variantCount, deletedNavigation}],
 * selecting}`). `variantCount` is a signed 32-bit JSON integer; `selecting` is
 * required. Unknown fields are ignored; missing/wrong types return `null`.
 */
internal fun decodeChatMessageListEntriesRequest(json: String): ChatMessageListEntriesRequestDto? = try {
    val obj = parseChatJsonObject(json)
    ChatMessageListEntriesRequestDto(
        messages = obj.requiredChatObjectArray("messages").map { message ->
            ChatListEntryMessageDto(
                id = message.requiredChatString("id"),
                parentId = message.requiredChatString("parentId"),
                streaming = message.requiredChatBoolean("streaming"),
                variantCount = message.requiredChatInt("variantCount"),
                deletedNavigation = message.requiredChatBoolean("deletedNavigation"),
            )
        },
        selecting = obj.requiredChatBoolean("selecting"),
    )
} catch (_: Exception) {
    null
}

/** Decodes `{entries: [{key, messageId, messageIndex, lastOnPath, footer, separateActions}]}` strictly. */
internal fun decodeChatMessageListEntriesResponse(json: String): ChatMessageListEntriesResponseDto? = try {
    val obj = parseChatJsonObject(json)
    ChatMessageListEntriesResponseDto(
        entries = obj.requiredChatObjectArray("entries").map { entry ->
            ChatMessageListEntryDto(
                key = entry.requiredChatString("key"),
                messageId = entry.requiredChatString("messageId"),
                messageIndex = entry.requiredChatUnsignedInt("messageIndex"),
                lastOnPath = entry.requiredChatBoolean("lastOnPath"),
                footer = entry.requiredChatBoolean("footer"),
                separateActions = entry.requiredChatBoolean("separateActions"),
            )
        },
    )
} catch (_: Exception) {
    null
}
