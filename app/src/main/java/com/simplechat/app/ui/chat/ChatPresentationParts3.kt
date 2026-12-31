package com.simplechat.app.ui.chat

/**
 * Strict wire decoding (serde-compatible field typing) for the **responses**
 * of the Rust chat-presentation plan (`chat_runtime::p13_content::chat_presentation`).
 *
 * The derivations, request parsing and wire output live in Rust; request DTOs
 * and builders live in `ChatPresentationParts2.kt`, the thin FFI adapters in
 * `ChatPresentationParts1.kt` and response mapping in
 * `ChatPresentationParts4.kt`.
 *
 * These decoders keep the old response contract: every response field is
 * required, unknown fields are ignored at every level, and a missing field or
 * wrong JSON type (quoted numbers/booleans included) returns `null` instead of
 * silently defaulting.
 */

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

/** Decodes `{ids: [...]}` strictly; malformed input returns `null`. */
internal fun decodeChatDeletionMessageIdsResponse(json: String): ChatDeletionMessageIdsResponseDto? = try {
    val obj = parseChatJsonObject(json)
    ChatDeletionMessageIdsResponseDto(ids = obj.requiredChatStringArray("ids"))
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
