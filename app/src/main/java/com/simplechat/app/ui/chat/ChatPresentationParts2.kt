package com.simplechat.app.ui.chat

import kotlinx.serialization.Serializable

/**
 * Wire DTOs and pure request builders for the Rust chat-presentation plan
 * (`chat_runtime::p13_content::chat_presentation`, wire contract documented in
 * `docs/CHAT-PRESENTATION.md`). Property names/order mirror the camelCase JSON
 * contract; see `ChatPresentation.kt` for the overview, `ChatPresentationParts1.kt`
 * for the thin FFI adapters, `ChatPresentationParts3.kt` for strict response
 * decoding and `ChatPresentationParts4.kt` for the response mapping.
 */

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
