package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Kotlin boundary of the three stateless chat-presentation derivations owned
 * by Rust (`chat_ui::chat_presentation`).
 *
 * `MessageShare.kt` and `MessageListEntry.kt` used to compute these inline in
 * Kotlin, `messageListEntries` on every recomposition of `ChatScreen`:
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
 * All three are pure functions of the visible messages and a couple of flags,
 * so they now live in Rust and are reached through three **stateless** JNI
 * functions — `NativeCore.chatShareGroups(requestJson)`,
 * `NativeCore.chatDeletionMessageIds(requestJson)` and
 * `NativeCore.chatMessageListEntries(requestJson)`: no handle, no registry and
 * no retained state (the nine stateful UI registries stay nine), one request
 * JSON in and one response JSON out. Kotlin still owns the `UiMessage` payload,
 * builds the requests and maps the returned ids / indices back to the original
 * message objects for rendering.
 *
 * ### Wire contract (camelCase, locked on both sides by tests)
 *
 * - **Share groups.** Request `{messages: [{id, role, streaming, hasContent,
 *   hasAttachments}]}`; response `{groups: [{id, messageIds, available}]}`.
 *   `role` is `MessageRole.name` (only the exact `"USER"` is special);
 *   `hasContent` is `content.isNotBlank()` and `hasAttachments` is
 *   `attachments.isNotEmpty()`, both evaluated here with Kotlin semantics.
 *   `available` is per group — no streaming member and at least one member with
 *   text or an attachment — and is stored on the returned [MessageShareGroup].
 * - **Delete expansion.** Request `{messages: [...same DTO...], selectedIds:
 *   [...]}`; response `{ids: [...]}`. `selectedIds` order is irrelevant (set
 *   membership); `ids` is deduplicated in group order then message order.
 * - **Message rows.** Request `{messages: [{id, parentId, streaming,
 *   variantCount, deletedNavigation}], selecting}`; response `{entries: [{key,
 *   messageId, messageIndex, lastOnPath, footer, separateActions}]}`.
 *
 * `crates/chat-ui/src/chat_presentation.rs` is the single source of truth for
 * the exact rules (orphan / consecutive-assistant grouping, per-group
 * availability, whole-exchange delete expansion, footer / separateActions /
 * deletedNavigation / selecting / lastOnPath / key rules); the old comments in
 * `MessageShareTest`, `MessageDeletionTest` and `OutlineInteractionTest` still
 * describe the behaviour those tests lock.
 *
 * ### Mapping back to `UiMessage`
 *
 * - Share groups return ids only, so each group's `messageIds` are resolved
 *   through the input's id → message map (first occurrence wins; duplicate ids
 *   cannot be represented by id and do not occur for real messages). A group
 *   with no members, a group whose `id` is not its first message id, an id that
 *   is not an input message, or a response that does not cover every input
 *   message exactly once in order is rejected as a broken native answer.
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
 * blank the chat list. There is no Kotlin fallback implementation. If
 * [NativeCore.enabled] is `false`, the request cannot be encoded, the JNI call
 * throws, Rust answers `null` (invalid request / panic / JNI failure) or the
 * response is unreadable or violates the contract, these helpers throw a clear
 * [IllegalStateException] (wrapping the cause where there is one). Request
 * builders are pure and never call JNI; the single native round trip per
 * derivation is in [chatShareGroups], [chatDeletionMessageIds] and
 * [chatMessageListEntries].
 */
internal val ChatPresentationJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

// ── Request DTOs (property order mirrors the Rust structs) ───────────────────

/**
 * One message projected into the share-group / delete-expansion request.
 * `role` is `MessageRole.name`; the two booleans are the exact old predicates
 * `content.isNotBlank()` and `attachments.isNotEmpty()`, so Kotlin's blank
 * semantics are applied before crossing the bridge.
 */
@Serializable
internal data class ChatShareMessageDto(
    val id: String,
    val role: String,
    val streaming: Boolean,
    val hasContent: Boolean,
    val hasAttachments: Boolean,
)

/** Request of `NativeCore.chatShareGroups`; field order matches Rust. */
@Serializable
internal data class ChatShareGroupsRequestDto(
    val messages: List<ChatShareMessageDto>,
)

/** Request of `NativeCore.chatDeletionMessageIds`; field order matches Rust. */
@Serializable
internal data class ChatDeletionMessageIdsRequestDto(
    val messages: List<ChatShareMessageDto>,
    val selectedIds: List<String>,
)

/**
 * One message projected into the message-row request: only the fields the row
 * derivation reads (`id`, `parentId`, `streaming`, `variantCount`,
 * `deletedNavigation`). Field order matches Rust.
 */
@Serializable
internal data class ChatListEntryMessageDto(
    val id: String,
    val parentId: String,
    val streaming: Boolean,
    val variantCount: Int,
    val deletedNavigation: Boolean,
)

/** Request of `NativeCore.chatMessageListEntries`; field order matches Rust. */
@Serializable
internal data class ChatMessageListEntriesRequestDto(
    val messages: List<ChatListEntryMessageDto>,
    val selecting: Boolean,
)

// ── Response DTOs (all fields required; a missing flag is an error) ───────────

/** One share/delete group returned by Rust; `available` is computed per group. */
@Serializable
internal data class ChatShareGroupDto(
    val id: String,
    val messageIds: List<String>,
    val available: Boolean,
)

/** Response of `NativeCore.chatShareGroups`; field order matches Rust. */
@Serializable
internal data class ChatShareGroupsResponseDto(
    val groups: List<ChatShareGroupDto>,
)

/** Response of `NativeCore.chatDeletionMessageIds`; field order matches Rust. */
@Serializable
internal data class ChatDeletionMessageIdsResponseDto(
    val ids: List<String>,
)

/** One rendered row returned by Rust; `messageIndex` indexes the request's messages. */
@Serializable
internal data class ChatMessageListEntryDto(
    val key: String,
    val messageId: String,
    val messageIndex: Int,
    val lastOnPath: Boolean,
    val footer: Boolean,
    val separateActions: Boolean,
)

/** Response of `NativeCore.chatMessageListEntries`; field order matches Rust. */
@Serializable
internal data class ChatMessageListEntriesResponseDto(
    val entries: List<ChatMessageListEntryDto>,
)

// ── Pure request builders (no JNI) ───────────────────────────────────────────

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
 * order is sent as-is and does not affect the result (Rust uses set membership
 * and emits in group/message order).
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

// ── Native availability + error helpers ─────────────────────────────────────

/**
 * Fails loudly when the native library is unavailable. There is no Kotlin
 * fallback derivation: silently returning empty groups / ids / rows would hide
 * messages from sharing, skip a delete or blank the chat list.
 *
 * [enabled] exists only as a test seam; production callers always use the
 * default [NativeCore.enabled].
 */
internal fun requireChatPresentationNative(operation: String, enabled: Boolean = NativeCore.enabled) {
    check(enabled) {
        "$operation requires the Rust android_bridge library, but NativeCore.enabled is false " +
            "(RUST_ENABLED=false). Chat presentation derivations live in Rust only and are not " +
            "duplicated in Kotlin."
    }
}

private inline fun encodeChatPresentationRequest(operation: String, encode: () -> String): String =
    try {
        encode()
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: could not encode the request JSON", failure)
    }

private inline fun callChatPresentation(operation: String, jniName: String, call: () -> String?): String? =
    try {
        call()
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: NativeCore.$jniName threw", failure)
    }

// ── Response mapping (pure; also the validation seam for native answers) ─────

/**
 * Decodes a `chatShareGroups` response and resolves every group back to the
 * input [UiMessage]s by id, preserving group and message order.
 *
 * For every group Rust returns the id of its first message, so `group.id` must
 * equal the first resolved message's id. The flattened `messageIds` must equal
 * the input id sequence exactly — every input message belongs to exactly one
 * group, in order — so a truncated or reordered native answer throws instead of
 * silently dropping messages from sharing.
 *
 * `available` is taken verbatim from Rust and stored on [MessageShareGroup];
 * it is never recomputed here. A group with no members, an unknown message id,
 * a mismatched group id, a `null` response or unreadable JSON throws
 * [IllegalStateException].
 */
internal fun mapChatShareGroupsResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): List<MessageShareGroup> {
    val operation = "messageShareGroups"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: NativeCore.chatShareGroups returned null for a well-formed request; " +
                "the Rust share-group derivation is the only implementation",
        )
    }
    val response = try {
        ChatPresentationJson.decodeFromString(ChatShareGroupsResponseDto.serializer(), responseJson)
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: could not decode the native response JSON", failure)
    }
    // First occurrence wins; real message ids are unique (Room primary key).
    val byId = HashMap<String, UiMessage>(messages.size)
    messages.forEach { message -> byId.putIfAbsent(message.id, message) }
    val groups = response.groups.mapIndexed { groupIndex, group ->
        if (group.messageIds.isEmpty()) {
            throw IllegalStateException(
                "$operation: native response group #$groupIndex (id=\"${group.id}\") has no messageIds",
            )
        }
        val groupMessages = group.messageIds.map { id ->
            byId[id] ?: throw IllegalStateException(
                "$operation: native response group #$groupIndex references unknown message id \"$id\"",
            )
        }
        val firstId = groupMessages.first().id
        if (group.id != firstId) {
            throw IllegalStateException(
                "$operation: native response group #$groupIndex id \"${group.id}\" is not its first message id \"$firstId\"",
            )
        }
        MessageShareGroup(id = group.id, messages = groupMessages, available = group.available)
    }
    val flattened = response.groups.flatMap { it.messageIds }
    val expected = messages.map { it.id }
    if (flattened != expected) {
        throw IllegalStateException(
            "$operation: native response must cover the input messages exactly once in order " +
                "(${flattened.size} ids returned for ${messages.size} messages)",
        )
    }
    return groups
}

/**
 * Decodes a `chatDeletionMessageIds` response into the set of ids to delete,
 * preserving Rust's group-then-message order in a `LinkedHashSet`.
 *
 * Every returned id must be an input message id; a `null` response, unreadable
 * JSON or an unknown id throws [IllegalStateException].
 */
internal fun mapChatDeletionMessageIdsResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): Set<String> {
    val operation = "deletionMessageIds"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: NativeCore.chatDeletionMessageIds returned null for a well-formed request; " +
                "the Rust delete-expansion derivation is the only implementation",
        )
    }
    val response = try {
        ChatPresentationJson.decodeFromString(ChatDeletionMessageIdsResponseDto.serializer(), responseJson)
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: could not decode the native response JSON", failure)
    }
    val knownIds = messages.mapTo(HashSet(messages.size)) { it.id }
    val ids = LinkedHashSet<String>()
    response.ids.forEach { id ->
        if (id !in knownIds) {
            throw IllegalStateException(
                "$operation: native response contains message id \"$id\" that is not an input message",
            )
        }
        ids += id
    }
    return ids
}

/**
 * Decodes a `chatMessageListEntries` response and maps each row back to the
 * exact input message **by `messageIndex`** (never by id, so duplicate ids
 * cannot attach a row to the wrong message object).
 *
 * A row is accepted only when its index is in range, its `messageId` equals the
 * id of the message at that index, and its `key` follows the old rule — the
 * message id for a main row, [messageBranchKey] for a footer — so a broken
 * native answer can never scroll or target the wrong row. `footer`,
 * `separateActions` and `lastOnPath` are taken verbatim from Rust. A `null`
 * response, unreadable JSON or any violated invariant throws
 * [IllegalStateException].
 */
internal fun mapChatMessageListEntriesResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): List<MessageListEntry> {
    val operation = "messageListEntries"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: NativeCore.chatMessageListEntries returned null for a well-formed request; " +
                "the Rust message-row derivation is the only implementation",
        )
    }
    val response = try {
        ChatPresentationJson.decodeFromString(ChatMessageListEntriesResponseDto.serializer(), responseJson)
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: could not decode the native response JSON", failure)
    }
    return response.entries.map { entry ->
        val message = messages.getOrNull(entry.messageIndex)
            ?: throw IllegalStateException(
                "$operation: native response entry \"${entry.key}\" has messageIndex " +
                    "${entry.messageIndex} outside 0 until ${messages.size}",
            )
        if (message.id != entry.messageId) {
            throw IllegalStateException(
                "$operation: native response entry \"${entry.key}\" says messageId " +
                    "\"${entry.messageId}\" but messages[${entry.messageIndex}].id is \"${message.id}\"",
            )
        }
        // The old key rule: main rows are keyed by the message id, footers by
        // `messageBranchKey(message)` = "branch-footer:${parentId}".
        val expectedKey = if (entry.footer) messageBranchKey(message) else message.id
        if (entry.key != expectedKey) {
            throw IllegalStateException(
                "$operation: native response entry \"${entry.key}\" (messageIndex " +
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

// ── Stateless JNI round trips (one request JSON in, one response JSON out) ──

/**
 * Derives the share groups for the visible branch through the stateless Rust
 * JNI function `NativeCore.chatShareGroups`; this is what the public
 * [messageShareGroups] delegates to.
 *
 * Throws [IllegalStateException] when native is disabled, the call fails or the
 * response is `null` / unreadable / inconsistent — never returns an empty list
 * as a silent failure (an empty input legitimately yields an empty list from
 * Rust).
 */
internal fun chatShareGroups(messages: List<UiMessage>): List<MessageShareGroup> {
    val operation = "messageShareGroups"
    requireChatPresentationNative(operation)
    val requestJson = encodeChatPresentationRequest(operation) {
        ChatPresentationJson.encodeToString(
            ChatShareGroupsRequestDto.serializer(),
            chatShareGroupsRequest(messages),
        )
    }
    val responseJson = callChatPresentation(operation, "chatShareGroups") {
        NativeCore.chatShareGroups(requestJson)
    }
    return mapChatShareGroupsResponse(responseJson, messages)
}

/**
 * Expands a multi-select delete into the ids that are really deleted through
 * the stateless Rust JNI function `NativeCore.chatDeletionMessageIds`; this is
 * what the public [deletionMessageIds] delegates to.
 *
 * Even an empty selection goes through Rust (there is no Kotlin fast path that
 * could silently return empty while native is unavailable). Throws
 * [IllegalStateException] on any failure / inconsistent response.
 */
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
