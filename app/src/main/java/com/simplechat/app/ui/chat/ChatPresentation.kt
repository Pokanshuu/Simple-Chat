package com.simplechat.app.ui.chat

import kotlinx.serialization.json.Json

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
