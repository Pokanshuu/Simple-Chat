package com.simplechat.app.ui.chat

/**
 * Response mapping for the Rust chat-presentation plan: strictly decodes the
 * response JSON, validates the response contract and maps ids / rows back to
 * the input `UiMessage`s. The derivations themselves live in Rust
 * (`chat_runtime::p13_content::chat_presentation`); see the overview KDoc in
 * `ChatPresentation.kt` for the validated invariants and the failure policy.
 */

// ── Response mapping (pure; validates the response contract) ─────────────────

/**
 * Decodes a share-groups response and resolves every group back to the input
 * [UiMessage]s by id, preserving group and message order. See the overview
 * KDoc in `ChatPresentation.kt` for the validated invariants; a `null`
 * response, unreadable JSON or any violated invariant throws
 * [IllegalStateException].
 */
internal fun mapChatShareGroupsResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): List<MessageShareGroup> {
    val operation = "messageShareGroups"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: response JSON returned null; the Rust chat-presentation plan must " +
                "always produce a response",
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
            "$operation: response JSON returned null; the Rust chat-presentation plan must " +
                "always produce a response",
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
            "$operation: response JSON returned null; the Rust chat-presentation plan must " +
                "always produce a response",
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

/**
 * Decodes a single-message-groups response (delete mode) and maps each group
 * back to the exact input message **by index**, never by id: there must be
 * exactly one group per input message, in order, with `id` and `messageIds`
 * equal to that message's id and `available` taken from the plan. Duplicate
 * message ids therefore keep their own message instances. A `null` response,
 * unreadable JSON or any violated invariant throws [IllegalStateException].
 */
internal fun mapChatSingleMessageGroupsResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): List<MessageShareGroup> {
    val operation = "singleMessageGroups"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: response JSON returned null; the Rust chat-presentation plan must " +
                "always produce a response",
        )
    }
    val response = decodeChatShareGroupsResponse(responseJson)
        ?: throw IllegalStateException("$operation: could not decode the response JSON")
    if (response.groups.size != messages.size) {
        throw IllegalStateException(
            "$operation: response must contain exactly one group per input message " +
                "(${response.groups.size} groups for ${messages.size} messages)",
        )
    }
    return messages.mapIndexed { index, message ->
        val group = response.groups[index]
        if (group.id != message.id || group.messageIds != listOf(message.id)) {
            throw IllegalStateException(
                "$operation: response group #$index (id=\"${group.id}\", " +
                    "messageIds=${group.messageIds}) does not match input message \"${message.id}\"",
            )
        }
        MessageShareGroup(id = group.id, messages = listOf(message), available = group.available)
    }
}
