package com.simplechat.app.ui.chat

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Pure-Kotlin chat-presentation derivations (formerly Rust
 * `chat_ui::chat_presentation`):
 *
 * - `messageShareGroups(messages)` — group the visible branch into a prompt
 *   plus at most the single answer that directly follows it; orphan answers
 *   form their own groups;
 * - `deletionMessageIds(messages, selectedIds)` — expand a multi-select delete
 *   over those groups (a selected prompt deletes its whole exchange, a selected
 *   answer deletes only itself);
 * - `messageListEntries(messages, selecting)` — derive the rendered main rows
 *   and branch-footer rows of the chat list.
 *
 * All three are total pure functions of the visible messages and a couple of
 * flags; they retain no state between calls and need no native library. The
 * original Kotlin logic was moved back from Rust, keeping the request DTOs /
 * wire-shaped builders for tests and the public wrapper signatures in
 * `MessageShare.kt` / `MessageListEntry.kt`.
 *
 * ### Mapping back to `UiMessage`
 *
 * - Share groups return ids only, so each group's `messageIds` are resolved
 *   through the input's id → message map (first occurrence wins; duplicate ids
 *   cannot be represented by id and do not occur for real messages). A group
 *   with no members, a group whose `id` is not its first message id, an id that
 *   is not an input message, or a response that does not cover every input
 *   message exactly once in order is rejected as a broken answer.
 * - Delete expansion returns ids only; every returned id must be an input
 *   message id. The result is a `LinkedHashSet` in the response order, so a
 *   caller that iterates the set sees group/message order.
 * - Message rows are mapped **by `messageIndex`**, not by id, because
 *   duplicate message ids are possible in the input: `entries[i].message` is
 *   always `messages[entry.messageIndex]` (the old row's `message` was that
 *   index's element). An out-of-range index, a `messageId` that does not match
 *   the message at that index, or a key that does not match the stored rule
 *   (`id` for a main row, `messageBranchKey(message)` for a footer) is rejected
 *   rather than mapped to the wrong message.
 *
 * ### Failure policy
 *
 * Pure presentation logic must never fail silently: an empty group list, an
 * empty delete set or an empty row list would hide messages, skip a delete or
 * blank the chat list. The derivation is total over typed inputs; decoding
 * malformed request/response JSON and mapping a response that violates the
 * contract throw a clear [IllegalStateException] (wrapping the cause where
 * there is one). There is no native fallback and no second implementation.
 */

internal val ChatPresentationJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** The only role string treated as a user message (`MessageRole.USER.name`). */
internal const val CHAT_PRESENTATION_USER_ROLE = "USER"

// ── Request DTOs (property order mirrors the former Rust structs) ───────────

/**
 * One message projected into the share-group / delete-expansion request.
 * `role` is `MessageRole.name`; the two booleans are the exact old predicates
 * `content.isNotBlank()` and `attachments.isNotEmpty()`, so Kotlin's blank
 * semantics are applied before deriving.
 */
@Serializable
internal data class ChatShareMessageDto(
    val id: String,
    val role: String,
    val streaming: Boolean,
    val hasContent: Boolean,
    val hasAttachments: Boolean,
)

/** Request of the share-group derivation; field order matches the former wire. */
@Serializable
internal data class ChatShareGroupsRequestDto(
    val messages: List<ChatShareMessageDto>,
)

/** Request of the delete-expansion derivation; field order matches the former wire. */
@Serializable
internal data class ChatDeletionMessageIdsRequestDto(
    val messages: List<ChatShareMessageDto>,
    val selectedIds: List<String>,
)

/**
 * One message projected into the message-row request: only the fields the row
 * derivation reads (`id`, `parentId`, `streaming`, `variantCount`,
 * `deletedNavigation`).
 */
@Serializable
internal data class ChatListEntryMessageDto(
    val id: String,
    val parentId: String,
    val streaming: Boolean,
    val variantCount: Int,
    val deletedNavigation: Boolean,
)

/** Request of the message-row derivation; field order matches the former wire. */
@Serializable
internal data class ChatMessageListEntriesRequestDto(
    val messages: List<ChatListEntryMessageDto>,
    val selecting: Boolean,
)

// ── Response DTOs (all fields required; a missing flag is an error) ──────────

/** One share/delete group; `available` is computed per group. */
@Serializable
internal data class ChatShareGroupDto(
    val id: String,
    val messageIds: List<String>,
    val available: Boolean,
)

/** Response of the share-group derivation; field order matches the former wire. */
@Serializable
internal data class ChatShareGroupsResponseDto(
    val groups: List<ChatShareGroupDto>,
)

/** Response of the delete-expansion derivation; field order matches the former wire. */
@Serializable
internal data class ChatDeletionMessageIdsResponseDto(
    val ids: List<String>,
)

/** One rendered row; `messageIndex` indexes the request's messages. */
@Serializable
internal data class ChatMessageListEntryDto(
    val key: String,
    val messageId: String,
    val messageIndex: Int,
    val lastOnPath: Boolean,
    val footer: Boolean,
    val separateActions: Boolean,
)

/** Response of the message-row derivation; field order matches the former wire. */
@Serializable
internal data class ChatMessageListEntriesResponseDto(
    val entries: List<ChatMessageListEntryDto>,
)

// ── Pure request builders (no I/O) ───────────────────────────────────────────

/** Projects one [UiMessage] into the share-group / delete-expansion DTO. */
internal fun chatShareMessageDto(message: UiMessage): ChatShareMessageDto = ChatShareMessageDto(
    id = message.id,
    role = message.role.name,
    streaming = message.streaming,
    hasContent = message.content.isNotBlank(),
    hasAttachments = message.attachments.isNotEmpty(),
)

/** Builds the share-group request from the visible branch, preserving its order. */
internal fun chatShareGroupsRequest(messages: List<UiMessage>): ChatShareGroupsRequestDto =
    ChatShareGroupsRequestDto(messages = messages.map(::chatShareMessageDto))

/**
 * Builds the delete-expansion request. `selectedIds` is a set; its iteration
 * order is sent as-is and does not affect the result (membership only; output
 * is emitted in group/message order).
 */
internal fun chatDeletionMessageIdsRequest(
    messages: List<UiMessage>,
    selectedIds: Set<String>,
): ChatDeletionMessageIdsRequestDto = ChatDeletionMessageIdsRequestDto(
    messages = messages.map(::chatShareMessageDto),
    selectedIds = selectedIds.toList(),
)

/** Projects one [UiMessage] into the message-row DTO. */
internal fun chatListEntryMessageDto(message: UiMessage): ChatListEntryMessageDto =
    ChatListEntryMessageDto(
        id = message.id,
        parentId = message.parentId,
        streaming = message.streaming,
        variantCount = message.variantCount,
        deletedNavigation = message.deletedNavigation,
    )

/** Builds the message-row request, preserving message order. */
internal fun chatMessageListEntriesRequest(
    messages: List<UiMessage>,
    selecting: Boolean,
): ChatMessageListEntriesRequestDto = ChatMessageListEntriesRequestDto(
    messages = messages.map(::chatListEntryMessageDto),
    selecting = selecting,
)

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

// ── Response mapping (pure; validates the response contract) ─────────────────

/**
 * Decodes a share-groups response and resolves every group back to the input
 * [UiMessage]s by id, preserving group and message order. See the file KDoc
 * for the validated invariants; a `null` response, unreadable JSON or any
 * violated invariant throws [IllegalStateException].
 */
internal fun mapChatShareGroupsResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): List<MessageShareGroup> {
    val operation = "messageShareGroups"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: response JSON returned null; chat presentation derives its response in " +
                "Kotlin, so a null answer is never valid",
        )
    }
    val response = decodeChatShareGroupsResponse(responseJson)
        ?: throw IllegalStateException("$operation: could not decode the response JSON")
    return mapChatShareGroups(response, messages)
}

internal fun mapChatShareGroups(
    response: ChatShareGroupsResponseDto,
    messages: List<UiMessage>,
): List<MessageShareGroup> {
    val operation = "messageShareGroups"
    // First occurrence wins; real message ids are unique (Room primary key).
    val byId = HashMap<String, UiMessage>(messages.size)
    messages.forEach { message -> byId.putIfAbsent(message.id, message) }
    val groups = response.groups.mapIndexed { groupIndex, group ->
        if (group.messageIds.isEmpty()) {
            throw IllegalStateException(
                "$operation: response group #$groupIndex (id=\"${group.id}\") has no messageIds",
            )
        }
        val groupMessages = group.messageIds.map { id ->
            byId[id] ?: throw IllegalStateException(
                "$operation: response group #$groupIndex references unknown message id \"$id\"",
            )
        }
        val firstId = groupMessages.first().id
        if (group.id != firstId) {
            throw IllegalStateException(
                "$operation: response group #$groupIndex id \"${group.id}\" is not its first message id \"$firstId\"",
            )
        }
        MessageShareGroup(id = group.id, messages = groupMessages, available = group.available)
    }
    val flattened = response.groups.flatMap { it.messageIds }
    val expected = messages.map { it.id }
    if (flattened != expected) {
        throw IllegalStateException(
            "$operation: response must cover the input messages exactly once in order " +
                "(${flattened.size} ids returned for ${messages.size} messages)",
        )
    }
    return groups
}

/**
 * Decodes a delete-expansion response into the set of ids to delete, preserving
 * group-then-message order in a `LinkedHashSet`. Every returned id must be an
 * input message id; a `null` response, unreadable JSON or an unknown id throws
 * [IllegalStateException].
 */
internal fun mapChatDeletionMessageIdsResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): Set<String> {
    val operation = "deletionMessageIds"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: response JSON returned null; chat presentation derives its response in " +
                "Kotlin, so a null answer is never valid",
        )
    }
    val response = decodeChatDeletionMessageIdsResponse(responseJson)
        ?: throw IllegalStateException("$operation: could not decode the response JSON")
    return mapChatDeletionMessageIds(response, messages)
}

internal fun mapChatDeletionMessageIds(
    response: ChatDeletionMessageIdsResponseDto,
    messages: List<UiMessage>,
): Set<String> {
    val operation = "deletionMessageIds"
    val knownIds = messages.mapTo(HashSet(messages.size)) { it.id }
    val ids = LinkedHashSet<String>()
    response.ids.forEach { id ->
        if (id !in knownIds) {
            throw IllegalStateException(
                "$operation: response contains message id \"$id\" that is not an input message",
            )
        }
        ids += id
    }
    return ids
}

/**
 * Decodes a message-row response and maps each row back to the exact input
 * message **by `messageIndex`** (never by id). A row is accepted only when its
 * index is in range, its `messageId` matches that message, and its `key`
 * follows the old rule (`id` for a main row, [messageBranchKey] for a footer).
 * A `null` response, unreadable JSON or any violated invariant throws
 * [IllegalStateException].
 */
internal fun mapChatMessageListEntriesResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): List<MessageListEntry> {
    val operation = "messageListEntries"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: response JSON returned null; chat presentation derives its response in " +
                "Kotlin, so a null answer is never valid",
        )
    }
    val response = decodeChatMessageListEntriesResponse(responseJson)
        ?: throw IllegalStateException("$operation: could not decode the response JSON")
    return mapChatMessageListEntries(response, messages)
}

internal fun mapChatMessageListEntries(
    response: ChatMessageListEntriesResponseDto,
    messages: List<UiMessage>,
): List<MessageListEntry> {
    val operation = "messageListEntries"
    return response.entries.map { entry ->
        val message = messages.getOrNull(entry.messageIndex)
            ?: throw IllegalStateException(
                "$operation: response entry \"${entry.key}\" has messageIndex " +
                    "${entry.messageIndex} outside 0 until ${messages.size}",
            )
        if (message.id != entry.messageId) {
            throw IllegalStateException(
                "$operation: response entry \"${entry.key}\" says messageId " +
                    "\"${entry.messageId}\" but messages[${entry.messageIndex}].id is \"${message.id}\"",
            )
        }
        // The old key rule: main rows are keyed by the message id, footers by
        // `messageBranchKey(message)` = "branch-footer:${parentId}".
        val expectedKey = if (entry.footer) messageBranchKey(message) else message.id
        if (entry.key != expectedKey) {
            throw IllegalStateException(
                "$operation: response entry \"${entry.key}\" (messageIndex " +
                    "${entry.messageIndex}, footer=${entry.footer}) does not match the key rule; " +
                    "expected \"$expectedKey\"",
            )
        }
        MessageListEntry(
            key = entry.key,
            message = message,
            messageIndex = entry.messageIndex,
            lastOnPath = entry.lastOnPath,
            footer = entry.footer,
            separateActions = entry.separateActions,
        )
    }
}

// ── Public-to-the-package entry points (pure derivation + validated mapping) ─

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
