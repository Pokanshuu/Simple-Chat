package com.simplechat.app.ui.chat

import kotlinx.serialization.json.Json

/**
 * Chat-presentation derivations (P1-4): share groups, multi-select delete
 * expansion and rendered message-list rows.
 *
 * The rules live in Rust `chat_runtime::p13_content::chat_presentation` and are
 * reached through stateless UniFFI exports (`crates/chat-core-ffi/src/chat_presentation.rs`):
 *
 * - `chatShareGroupsResponse(requestJson)` — group the visible branch into a
 *   prompt plus at most the single answer that directly follows it; orphan
 *   answers form their own groups. Wire: `{groups:[{id,messageIds,available}]}`.
 * - `chatDeletionMessageIdsResponse(requestJson)` — expand a multi-select
 *   delete over those groups: a selected prompt deletes its whole exchange, a
 *   selected answer deletes only itself. Wire: `{ids:[...]}`.
 * - `chatMessageListEntriesResponse(requestJson)` — derive the rendered main
 *   rows and branch-footer rows of the chat list. Wire: `{entries:[...]}`.
 * - `chatSingleMessageGroupsResponse(requestJson)` — one selectable group per
 *   visible message for multi-select delete mode, with the same per-message
 *   availability rule. Same wire as share groups with singleton groups.
 * - `chatShareGroupAvailable(requestJson)` — the same group-availability
 *   predicate for direct `MessageShareGroup(id, messages)` constructions
 *   outside the share-group derivation, so Kotlin needs no second copy.
 *
 * Every export is total and stateless: Rust keeps no state between calls and
 * never touches IO/clock/random. Kotlin keeps only its host duties, split by
 * file:
 *
 * - [ChatPresentationParts2] — DTOs and pure request builders that project
 *   `UiMessage` down to the fields each derivation reads. Message bodies and
 *   attachments never cross the bridge; `hasContent` / `hasAttachments` are
 *   `content.isNotBlank()` / `attachments.isNotEmpty()` evaluated in Kotlin.
 * - [ChatPresentationParts1] — thin adapters: build the typed request, encode
 *   it as camelCase JSON with [ChatPresentationJson], call the UniFFI export,
 *   then hand the response to the strict decoder + mapping.
 * - [ChatPresentationParts3] — strict response decoding (serde-compatible
 *   field typing; missing required fields and wrong JSON types are errors, not
 *   silent defaults).
 * - [ChatPresentationParts4] — contract validation and mapping ids / indices
 *   back to the input `UiMessage` instances.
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
 * Presentation logic must never fail silently: an empty group list, an empty
 * delete set or an empty row list would hide messages, skip a delete or blank
 * the chat list. The Rust derivation is total over typed requests; malformed
 * request JSON returns `null` across FFI, and a response that violates the
 * contract throws a clear [IllegalStateException] naming the operation. There
 * is no Kotlin fallback and no second implementation of the derivations.
 */

internal val ChatPresentationJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}
