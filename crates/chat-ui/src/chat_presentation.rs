//! Chat-page pure presentation derivations: share groups, multi-select delete
//! expansion and the rendered message-row list.
//!
//! Three pure derivations used to live in Kotlin next to the chat page:
//!
//! ```text
//! messageShareGroups(messages)             -> MessageShare.kt
//! deletionMessageIds(messages, selected)   -> MessageShare.kt
//! messageListEntries(messages, selecting)  -> MessageListEntry.kt
//! ```
//!
//! None of them is state: each is a total function of the visible chat messages
//! (ids, roles, a handful of flags) plus, for delete, the selected ids. They now
//! live here and are reached through three **stateless** JNI functions —
//! `NativeCore.chatShareGroups(requestJson)`,
//! `NativeCore.chatDeletionMessageIds(requestJson)` and
//! `NativeCore.chatMessageListEntries(requestJson)`: no handle, no registry, no
//! retained state, safe from any thread and safe to call concurrently. The count
//! of stateful JNI registries therefore stays at nine. Kotlin keeps the
//! `UiMessage` payload and only maps the returned ids / indices back to the
//! original message objects for rendering.
//!
//! ## Wire format (camelCase, fixed and covered by tests)
//!
//! ### A. Share groups — `message_share_groups`
//!
//! Request ([`ShareGroupsRequest`]):
//! - `messages`: the visible branch in conversation order. Each entry is
//!   `{id, role, streaming, hasContent, hasAttachments}`. `role` is the Kotlin
//!   `MessageRole.name` (`"USER"` / `"ASSISTANT"`); **only the exact string
//!   `"USER"` is special** — any other role (`"ASSISTANT"`, an unknown future
//!   role) behaves like an assistant message. `streaming` is
//!   `UiMessage.streaming`; `hasContent` is `content.isNotBlank()` and
//!   `hasAttachments` is `attachments.isNotEmpty()`, both evaluated in Kotlin
//!   with Kotlin semantics before crossing the bridge (message bodies and
//!   attachments never cross it).
//!
//! Response ([`ShareGroupsResponse`]): `{groups: [{id, messageIds, available}]}`
//! in input order. `id` is the first message id of the group, `messageIds` the
//! group's message ids in input order and `available` see below.
//!
//! Grouping rules, identical to the old Kotlin loop:
//! - A message opens a new group unless it is a non-user message **and** the
//!   last message of the previous group is a user message. In other words, a
//!   user message always opens a new group, and only the single answer that
//!   directly follows a user message joins it.
//! - An assistant message that is not directly after a user message (at the
//!   head of the list, after another assistant, after an unknown role, or
//!   after a deleted prompt that removed the user message from the visible
//!   list) is an orphan and forms a group of its own.
//! - Consecutive assistant messages therefore always end up in separate groups
//!   — selecting one answer never drags its neighbouring answer along.
//! - `available = messages.none { it.streaming } && messages.any { it.hasContent
//!   || it.hasAttachments }` **over the group's own messages only**: a
//!   streaming message makes just its own group unavailable, not every group on
//!   the page. This mirrors the old computed `MessageShareGroup.available`
//!   property one-to-one (including blank-content / whitespace and
//!   attachment-only exchanges).
//!
//! ### B. Multi-select delete expansion — `deletion_message_ids`
//!
//! Request ([`DeletionMessageIdsRequest`]):
//! - `messages`: the same message DTO as A (grouping is shared, so the same
//!   `{id, role, streaming, hasContent, hasAttachments}` entries are sent).
//! - `selectedIds`: the ids the user ticked, in any order (set semantics).
//!
//! Response ([`DeletionMessageIdsResponse`]): `{ids: [...]}` — the ids that
//! will really be deleted, deduplicated. The order is the group traversal order
//! of A, and inside an expanded group the message order (the old
//! `LinkedHashSet` insertion order).
//!
//! Rules, identical to the old Kotlin function built on the same groups:
//! - No selected id in a group → the group contributes nothing.
//! - If any selected message of the group is a **user** message (exact
//!   `"USER"` role), the whole group is expanded: prompt plus every reply in
//!   that exchange.
//! - Otherwise only the selected messages themselves are deleted (selecting
//!   just an answer keeps its prompt, so the user can regenerate).
//! - Ids that are not in `messages` are ignored. `streaming`, `hasContent` and
//!   `hasAttachments` never influence the expansion (`deletionMessageIds` never
//!   consulted `available` either) — a selected streaming or blank message is
//!   still returned. Duplicate ids (across or inside groups, or repeated in
//!   `selectedIds`) are emitted once, at their first position.
//!
//! ### C. Message-row list — `message_list_entries`
//!
//! Request ([`MessageListEntriesRequest`]):
//! - `messages`: the messages to render, in order. Each entry is
//!   `{id, parentId, streaming, variantCount, deletedNavigation}` (only these
//!   fields are read; content, role, attachments etc. stay in Kotlin).
//! - `selecting`: `true` while share/delete checkboxes are active.
//!
//! Response ([`MessageListEntriesResponse`]): `{entries: [{key, messageId,
//! messageIndex, lastOnPath, footer, separateActions}]}`. `messageIndex` is the
//! index into the request's `messages` (Kotlin maps the row back to the exact
//! input element by index, so duplicate ids cannot map a row to a different
//! message object) and `messageId` echoes that message's id.
//!
//! Rules, identical to the old Kotlin `buildList` loop:
//! - `lastOnPath = index == messages.lastIndex` for every emitted row of a
//!   message at `index`, even when the final input message emits no row at all
//!   (a `deletedNavigation` message without a footer) or only a footer.
//! - `hasFooter = !selecting && !streaming && variantCount > 1` (so
//!   `variantCount` 1, 0 or negative never gets a footer).
//! - A `deletedNavigation` message emits **only** its branch footer when
//!   `hasFooter`, and nothing otherwise (no main row).
//! - Every other message emits its main row `key = id` with
//!   `footer = false`, `separateActions = hasFooter`; then, when `hasFooter`, a
//!   footer row with `key = "branch-footer:${parentId}"`, `footer = true`,
//!   `separateActions = false`. The footer repeats the message's `messageId`,
//!   `messageIndex` and `lastOnPath`.
//! - `key` is `"branch-footer:"` plus the `parentId` verbatim (an empty
//!   `parentId` yields `"branch-footer:"`; no trimming or escaping). Multiple
//!   messages sharing a `parentId` or an id therefore produce repeated keys,
//!   exactly like the old code.
//!
//! Unknown request fields are ignored at every nesting level (forward
//! compatibility). A missing required field, a wrong field type or malformed
//! JSON is a deserialization error; the JNI entry points answer Java `null` for
//! those and never panic.
//!
//! ## Equivalence with the old Kotlin code
//!
//! - **A.** The old loop appended to the previous group only when
//!   `groups.isNotEmpty() && message.role != USER && groups.last().last().role
//!   == USER`; `share_group_indices` is that condition line for line, including
//!   the exact-string role check. `MessageShareGroup.id` was `group.first().id`
//!   — the user id when the group starts with a prompt, the orphan's own id
//!   otherwise. `available` was recomputed from the same three per-message
//!   predicates that are sent as `streaming` / `hasContent` / `hasAttachments`,
//!   so the flag is identical; unlike the old computed property it is now
//!   returned once and stored by Kotlin instead of re-evaluated on each read.
//! - **B.** The old `LinkedHashSet` output is reproduced by iterating groups in
//!   order and, inside each expanded group, the group's message order, skipping
//!   ids already emitted. `selected = group.messages.filter { it.id in
//!   selectedIds }` is a membership filter on the selected set; the order of
//!   `selectedIds` is irrelevant. The empty-selection fast path of the old code
//!   is just a special case of the same loop.
//! - **C.** The two old branches (`deletedNavigation` / not) and the order of
//!   the main row before the footer are preserved. `separateActions` and
//!   `footer` defaults (`false`) are sent explicitly by Rust and decoded as
//!   required fields on the Kotlin side, so a missing flag is an error rather
//!   than a silent default.

use serde::{Deserialize, Serialize};
use std::collections::HashSet;

/// The only role string treated as a user message. Any other role — including
/// `"ASSISTANT"`, a lowercase `"user"` or an unknown future role — behaves like
/// a non-user (assistant) message, exactly like `message.role != MessageRole.USER`
/// in the old Kotlin code.
pub const USER_ROLE: &str = "USER";

/// One chat message reduced to the fields the share / delete derivations read.
///
/// `role` is compared verbatim against [`USER_ROLE`]. `has_content` and
/// `has_attachments` are the Kotlin predicates `content.isNotBlank()` and
/// `attachments.isNotEmpty()` evaluated before crossing the bridge, so Kotlin's
/// own blank/whitespace semantics (`Char.isWhitespace || Char.isSpaceChar`) are
/// preserved without re-implementing them here.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareMessageLite {
    /// `UiMessage.id`; also the share-group id when this message opens a group.
    pub id: String,
    /// `MessageRole.name` (`"USER"` / `"ASSISTANT"`); only `"USER"` is special.
    pub role: String,
    /// `UiMessage.streaming` (`status == MessageStatus.STREAMING`).
    pub streaming: bool,
    /// `UiMessage.content.isNotBlank()` (Kotlin semantics, computed in Kotlin).
    pub has_content: bool,
    /// `UiMessage.attachments.isNotEmpty()`.
    pub has_attachments: bool,
}

/// Request of the share-group derivation (A).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareGroupsRequest {
    /// Visible branch in conversation order; every message belongs to exactly
    /// one returned group.
    pub messages: Vec<ShareMessageLite>,
}

/// One share / delete group: its id (first message id), member ids in order
/// and whether it can be shared or selected for delete right now.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareGroup {
    /// `MessageShareGroup.id`: the first message's id.
    pub id: String,
    /// `MessageShareGroup.messages.map { it.id }`, in input order.
    pub message_ids: Vec<String>,
    /// The old computed `MessageShareGroup.available`, evaluated over this
    /// group's own messages only.
    pub available: bool,
}

/// Response of the share-group derivation (A), groups in input order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareGroupsResponse {
    pub groups: Vec<ShareGroup>,
}

/// Request of the multi-select delete expansion (B).
///
/// The messages use the same [`ShareMessageLite`] DTO as A so both derivations
/// share one grouping implementation; `streaming`, `has_content` and
/// `has_attachments` are ignored here (the old `deletionMessageIds` never
/// consulted availability).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeletionMessageIdsRequest {
    /// Same visible branch as A, in conversation order.
    pub messages: Vec<ShareMessageLite>,
    /// Ids ticked by the user; order is irrelevant (set membership).
    pub selected_ids: Vec<String>,
}

/// Response of the multi-select delete expansion (B): the ids to delete,
/// deduplicated in group order then message order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeletionMessageIdsResponse {
    pub ids: Vec<String>,
}

/// One message reduced to the fields the rendered-row derivation reads.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ListEntryMessageLite {
    /// `UiMessage.id`; the main row's key.
    pub id: String,
    /// `UiMessage.parentId`; used verbatim after `"branch-footer:"`.
    pub parent_id: String,
    /// `UiMessage.streaming`; a streaming message gets no branch footer.
    pub streaming: bool,
    /// `UiMessage.variantCount`; a footer exists only when this is `> 1`.
    pub variant_count: i32,
    /// `UiMessage.deletedNavigation`; such a message has no main row and only
    /// its branch footer (when one exists) is emitted.
    pub deleted_navigation: bool,
}

/// Request of the rendered message-row derivation (C).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageListEntriesRequest {
    /// Messages to render, in order.
    pub messages: Vec<ListEntryMessageLite>,
    /// `true` while share/delete checkboxes are active; suppresses every footer
    /// and every `separateActions` flag.
    pub selecting: bool,
}

/// One rendered chat row: either a message's main row or its branch footer.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageListEntry {
    /// `UiMessage.id` for a main row, `"branch-footer:${parentId}"` for a footer.
    pub key: String,
    /// Id of the message this row belongs to (the message at `message_index`).
    pub message_id: String,
    /// Index of the owning message in the request's `messages` (Kotlin maps the
    /// row's `message` back to `messages[message_index]`).
    pub message_index: usize,
    /// `index == messages.lastIndex` of the owning message, even for omitted or
    /// footer-only final messages.
    pub last_on_path: bool,
    /// `true` for a branch footer row, `false` for a main row.
    pub footer: bool,
    /// `true` on a main row that has a branch footer (renders its own action
    /// row); always `false` on a footer row.
    pub separate_actions: bool,
}

/// Response of the rendered message-row derivation (C), in display order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageListEntriesResponse {
    pub entries: Vec<MessageListEntry>,
}

/// Ordered index groups, one per share / delete group.
///
/// Exact port of the old Kotlin loop: a user message always opens a new group;
/// a non-user message joins the previous group only when that group's last
/// message is a user message, otherwise it opens a group of its own (an orphan
/// answer). `groups` never contains an empty group, so `indices[0]` is always a
/// message index.
fn share_group_indices(messages: &[ShareMessageLite]) -> Vec<Vec<usize>> {
    let mut groups: Vec<Vec<usize>> = Vec::new();
    for (index, message) in messages.iter().enumerate() {
        // Old: val appendToPrevious = groups.isNotEmpty() &&
        //      message.role != MessageRole.USER &&
        //      groups.last().last().role == MessageRole.USER
        let append_to_previous = groups.last().is_some_and(|last| {
            message.role != USER_ROLE
                && last
                    .last()
                    .is_some_and(|&last_index| messages[last_index].role == USER_ROLE)
        });
        if !append_to_previous {
            groups.push(Vec::new());
        }
        if let Some(group) = groups.last_mut() {
            group.push(index);
        }
    }
    groups
}

/// Derives the share groups (A) from `request` without any side effect or
/// retained state. Total over every request value: every message lands in
/// exactly one group and every response field is determined by the request.
pub fn message_share_groups(request: &ShareGroupsRequest) -> ShareGroupsResponse {
    let messages = &request.messages;
    let groups = share_group_indices(messages)
        .into_iter()
        .map(|indices| {
            let members: Vec<&ShareMessageLite> =
                indices.iter().map(|&index| &messages[index]).collect();
            // Old computed `MessageShareGroup.available`, over this group only:
            // messages.none { it.streaming } &&
            //     messages.any { it.content.isNotBlank() || it.attachments.isNotEmpty() }
            let available = members.iter().all(|message| !message.streaming)
                && members
                    .iter()
                    .any(|message| message.has_content || message.has_attachments);
            ShareGroup {
                // The group id is the first message's id: the user id when the
                // group starts with a prompt, the orphan's own id otherwise.
                id: members[0].id.clone(),
                message_ids: members.iter().map(|message| message.id.clone()).collect(),
                available,
            }
        })
        .collect();
    ShareGroupsResponse { groups }
}

/// Derives the ids a multi-select delete really removes (B) from `request`
/// without any side effect or retained state. Total over every request value:
/// unknown selected ids are ignored and the output never contains duplicates.
pub fn deletion_message_ids(request: &DeletionMessageIdsRequest) -> DeletionMessageIdsResponse {
    if request.selected_ids.is_empty() {
        return DeletionMessageIdsResponse { ids: Vec::new() };
    }
    let messages = &request.messages;
    let selected: HashSet<&str> = request.selected_ids.iter().map(String::as_str).collect();
    // Old `val out = LinkedHashSet<String>()`: first-seen order, deduplicated.
    let mut seen: HashSet<&str> = HashSet::new();
    let mut ids: Vec<String> = Vec::new();
    for group in share_group_indices(messages) {
        // Old: val selected = group.messages.filter { it.id in selectedIds }
        let selected_in_group: Vec<usize> = group
            .iter()
            .copied()
            .filter(|&index| selected.contains(messages[index].id.as_str()))
            .collect();
        if selected_in_group.is_empty() {
            continue;
        }
        // Old: val expanded = if (selected.any { it.role == MessageRole.USER })
        //          group.messages else selected
        let expands_to_whole_group = selected_in_group
            .iter()
            .any(|&index| messages[index].role == USER_ROLE);
        let expanded: Vec<usize> = if expands_to_whole_group {
            group
        } else {
            selected_in_group
        };
        for index in expanded {
            let id = messages[index].id.as_str();
            if seen.insert(id) {
                ids.push(id.to_owned());
            }
        }
    }
    DeletionMessageIdsResponse { ids }
}

/// Derives the rendered message rows (C) from `request` without any side effect
/// or retained state. Total over every request value: every row carries a
/// valid input index and the exact old key / footer / last-on-path rules.
pub fn message_list_entries(request: &MessageListEntriesRequest) -> MessageListEntriesResponse {
    let messages = &request.messages;
    let last_index = messages.len().checked_sub(1);
    let mut entries: Vec<MessageListEntry> = Vec::new();
    for (index, message) in messages.iter().enumerate() {
        // Old: val lastOnPath = index == messages.lastIndex
        // (computed from the input index, independent of whether this message
        // emits a main row, a footer row or nothing).
        let last_on_path = Some(index) == last_index;
        // Old: val hasFooter = !selecting && !message.streaming && message.variantCount > 1
        let has_footer = !request.selecting && !message.streaming && message.variant_count > 1;
        // Old: MessageListEntry(messageBranchKey(message), message, index,
        //          lastOnPath, footer = true) with
        //      messageBranchKey(message) = "branch-footer:${message.parentId}"
        let footer_entry = |message: &ListEntryMessageLite| MessageListEntry {
            key: format!("branch-footer:{}", message.parent_id),
            message_id: message.id.clone(),
            message_index: index,
            last_on_path,
            footer: true,
            separate_actions: false,
        };
        if message.deleted_navigation {
            // Deleted-navigation rows never render a main row; a footer is the
            // only thing they can contribute.
            if has_footer {
                entries.push(footer_entry(message));
            }
        } else {
            // Old: MessageListEntry(message.id, message, index, lastOnPath,
            //          separateActions = hasFooter)
            entries.push(MessageListEntry {
                key: message.id.clone(),
                message_id: message.id.clone(),
                message_index: index,
                last_on_path,
                footer: false,
                separate_actions: has_footer,
            });
            if has_footer {
                entries.push(footer_entry(message));
            }
        }
    }
    MessageListEntriesResponse { entries }
}

#[cfg(test)]
mod tests {
    use super::*;

    // ── Builders ─────────────────────────────────────────────────────────────

    fn user(id: &str) -> ShareMessageLite {
        ShareMessageLite {
            id: id.to_owned(),
            role: USER_ROLE.to_owned(),
            streaming: false,
            has_content: true,
            has_attachments: false,
        }
    }

    fn assistant(id: &str) -> ShareMessageLite {
        ShareMessageLite {
            id: id.to_owned(),
            role: "ASSISTANT".to_owned(),
            streaming: false,
            has_content: true,
            has_attachments: false,
        }
    }

    fn role(mut message: ShareMessageLite, role: &str) -> ShareMessageLite {
        message.role = role.to_owned();
        message
    }

    fn streaming(mut message: ShareMessageLite) -> ShareMessageLite {
        message.streaming = true;
        message
    }

    fn blank(mut message: ShareMessageLite) -> ShareMessageLite {
        message.has_content = false;
        message
    }

    fn attached(mut message: ShareMessageLite) -> ShareMessageLite {
        message.has_attachments = true;
        message
    }

    fn list_message(id: &str, parent_id: &str) -> ListEntryMessageLite {
        ListEntryMessageLite {
            id: id.to_owned(),
            parent_id: parent_id.to_owned(),
            streaming: false,
            variant_count: 1,
            deleted_navigation: false,
        }
    }

    fn with_variants(
        mut message: ListEntryMessageLite,
        variant_count: i32,
    ) -> ListEntryMessageLite {
        message.variant_count = variant_count;
        message
    }

    fn streaming_row(mut message: ListEntryMessageLite) -> ListEntryMessageLite {
        message.streaming = true;
        message
    }

    fn deleted_navigation(mut message: ListEntryMessageLite) -> ListEntryMessageLite {
        message.deleted_navigation = true;
        message
    }

    // ── Derivation helpers ───────────────────────────────────────────────────

    fn share_groups(messages: Vec<ShareMessageLite>) -> ShareGroupsResponse {
        message_share_groups(&ShareGroupsRequest { messages })
    }

    /// Group id, member ids and availability of every group, for compact
    /// whole-response assertions.
    fn shape(response: &ShareGroupsResponse) -> Vec<(&str, Vec<&str>, bool)> {
        response
            .groups
            .iter()
            .map(|group| {
                (
                    group.id.as_str(),
                    group.message_ids.iter().map(String::as_str).collect(),
                    group.available,
                )
            })
            .collect()
    }

    fn availability(response: &ShareGroupsResponse) -> Vec<bool> {
        response
            .groups
            .iter()
            .map(|group| group.available)
            .collect()
    }

    fn deleted(messages: Vec<ShareMessageLite>, selected: &[&str]) -> Vec<String> {
        deletion_message_ids(&DeletionMessageIdsRequest {
            messages,
            selected_ids: selected.iter().map(|id| (*id).to_owned()).collect(),
        })
        .ids
    }

    fn entries(messages: Vec<ListEntryMessageLite>, selecting: bool) -> MessageListEntriesResponse {
        message_list_entries(&MessageListEntriesRequest {
            messages,
            selecting,
        })
    }

    /// `(key, messageId, messageIndex, lastOnPath, footer, separateActions)` of
    /// every emitted row, for compact whole-response assertions.
    fn rows(response: &MessageListEntriesResponse) -> Vec<(&str, &str, usize, bool, bool, bool)> {
        response
            .entries
            .iter()
            .map(|entry| {
                (
                    entry.key.as_str(),
                    entry.message_id.as_str(),
                    entry.message_index,
                    entry.last_on_path,
                    entry.footer,
                    entry.separate_actions,
                )
            })
            .collect()
    }

    // ═════════════════════════════════════════════════════════════════════════
    // A. message_share_groups
    // ═════════════════════════════════════════════════════════════════════════

    #[test]
    fn share_groups_wire_shape_is_locked_camel_case() {
        let request = ShareGroupsRequest {
            messages: vec![
                ShareMessageLite {
                    id: "q1".into(),
                    role: USER_ROLE.into(),
                    streaming: false,
                    has_content: true,
                    has_attachments: false,
                },
                ShareMessageLite {
                    id: "a1".into(),
                    role: "ASSISTANT".into(),
                    streaming: false,
                    has_content: false,
                    has_attachments: true,
                },
            ],
        };
        let request_json = serde_json::to_string(&request).unwrap();
        assert_eq!(
            request_json,
            concat!(
                r#"{"messages":[{"id":"q1","role":"USER","streaming":false,"#,
                r#""hasContent":true,"hasAttachments":false},"#,
                r#"{"id":"a1","role":"ASSISTANT","streaming":false,"#,
                r#""hasContent":false,"hasAttachments":true}]}"#,
            )
        );
        assert_eq!(
            serde_json::from_str::<ShareGroupsRequest>(&request_json).unwrap(),
            request
        );

        let response = message_share_groups(&request);
        let response_json = serde_json::to_string(&response).unwrap();
        assert_eq!(
            response_json,
            concat!(r#"{"groups":[{"id":"q1","messageIds":["q1","a1"],"available":true}]}"#,)
        );
        assert_eq!(
            serde_json::from_str::<ShareGroupsResponse>(&response_json).unwrap(),
            response
        );
    }

    #[test]
    fn share_groups_empty_input_yields_no_groups() {
        let response = share_groups(Vec::new());
        assert!(response.groups.is_empty());
        assert_eq!(
            serde_json::to_string(&response).unwrap(),
            r#"{"groups":[]}"#
        );
    }

    #[test]
    fn user_and_the_single_following_assistant_form_a_group_keyed_by_the_user() {
        let response = share_groups(vec![
            user("q1"),
            assistant("a1"),
            user("q2"),
            assistant("a2"),
        ]);
        assert_eq!(
            shape(&response),
            vec![
                ("q1", vec!["q1", "a1"], true),
                ("q2", vec!["q2", "a2"], true),
            ]
        );
    }

    #[test]
    fn an_orphan_assistant_opens_its_own_group() {
        // Assistant at the head of the visible list (its prompt was deleted).
        let response = share_groups(vec![assistant("a0"), user("q1"), assistant("a1")]);
        assert_eq!(
            shape(&response),
            vec![("a0", vec!["a0"], true), ("q1", vec!["q1", "a1"], true),]
        );
    }

    #[test]
    fn consecutive_assistants_never_share_a_group() {
        // The visible-prompt bug: u1 is followed by a1 and, after a deleted
        // prompt, a2. a1 joins u1; a2 is an orphan of its own; a3 too.
        let response = share_groups(vec![
            user("u1"),
            assistant("a1"),
            assistant("a2"),
            assistant("a3"),
        ]);
        assert_eq!(
            shape(&response),
            vec![
                ("u1", vec!["u1", "a1"], true),
                ("a2", vec!["a2"], true),
                ("a3", vec!["a3"], true),
            ]
        );
    }

    #[test]
    fn a_user_message_always_opens_a_new_group() {
        // Two consecutive prompts: neither joins the previous question+answer.
        let response = share_groups(vec![user("u1"), user("u2"), user("u3")]);
        assert_eq!(
            shape(&response),
            vec![
                ("u1", vec!["u1"], true),
                ("u2", vec!["u2"], true),
                ("u3", vec!["u3"], true),
            ]
        );

        // A prompt right after a settled exchange opens the next group.
        let response = share_groups(vec![user("u1"), assistant("a1"), user("u2")]);
        assert_eq!(
            shape(&response),
            vec![("u1", vec!["u1", "a1"], true), ("u2", vec!["u2"], true)]
        );
    }

    #[test]
    fn a_mixed_branch_keeps_group_and_message_order() {
        let response = share_groups(vec![
            user("u1"),
            assistant("a1"),
            assistant("a2"),
            user("u2"),
            assistant("a3"),
            user("u3"),
            user("u4"),
            assistant("a4"),
        ]);
        assert_eq!(
            shape(&response),
            vec![
                ("u1", vec!["u1", "a1"], true),
                ("a2", vec!["a2"], true),
                ("u2", vec!["u2", "a3"], true),
                ("u3", vec!["u3"], true),
                ("u4", vec!["u4", "a4"], true),
            ]
        );
    }

    #[test]
    fn availability_is_group_local_not_global() {
        // A streaming answer makes only its own exchange unavailable; the
        // settled exchanges before and after it stay available. (This is the
        // old computed property, which only ever saw the group's own messages.)
        let response = share_groups(vec![
            user("u1"),
            assistant("a1"),
            user("u2"),
            streaming(assistant("a2")),
            user("u3"),
            assistant("a3"),
        ]);
        assert_eq!(availability(&response), vec![true, false, true]);

        // A streaming orphan at the head does not poison the exchange after it.
        let response = share_groups(vec![
            streaming(assistant("a0")),
            user("u1"),
            assistant("a1"),
        ]);
        assert_eq!(availability(&response), vec![false, true]);

        // A streaming user message makes its own group unavailable.
        let response = share_groups(vec![streaming(user("u2")), assistant("a2")]);
        assert_eq!(availability(&response), vec![false]);
    }

    #[test]
    fn availability_requires_no_streaming_member_and_some_text_or_attachment() {
        // Blank text and no attachment → unavailable, even though it is settled.
        let response = share_groups(vec![blank(user("u1")), blank(assistant("a1"))]);
        assert!(!response.groups[0].available);

        // One attachment anywhere in the group is enough (text may be blank).
        let response = share_groups(vec![blank(user("u2")), attached(blank(assistant("a2")))]);
        assert!(response.groups[0].available);

        // Non-blank text in either member is enough; the other may be blank.
        let response = share_groups(vec![blank(user("u3")), assistant("a3")]);
        assert!(response.groups[0].available);
        let response = share_groups(vec![user("u4"), blank(assistant("a4"))]);
        assert!(response.groups[0].available);

        // Kotlin sends `content.isNotBlank()` as `hasContent`, so whitespace-only
        // content arrives as `hasContent == false` and is unavailable without an
        // attachment. Rust trusts the flag and never inspects text.
        let response = share_groups(vec![blank(user("u5")), blank(assistant("a5"))]);
        assert!(!response.groups[0].available);
        let response = share_groups(vec![blank(user("u6")), attached(blank(assistant("a6")))]);
        assert!(response.groups[0].available);

        // An orphan with content is available; an orphan with neither text nor
        // attachment is not.
        let response = share_groups(vec![assistant("a7"), blank(assistant("a8"))]);
        assert_eq!(availability(&response), vec![true, false]);
    }

    #[test]
    fn only_the_exact_user_role_is_special() {
        // `"user"` (lowercase) and `"SYSTEM"` are non-user roles:
        // - x (role "user") opens a group but does not accept the answer after
        //   it, so y is an orphan;
        // - s (role "SYSTEM") joins the USER group [u] because the previous
        //   message is USER (the old `role != USER` check only looks at the
        //   previous message's role); n after it does not join s.
        let messages = vec![
            role(user("x"), "user"),
            assistant("y"),
            user("u"),
            role(assistant("s"), "SYSTEM"),
            assistant("n"),
        ];
        let response = share_groups(messages);
        assert_eq!(
            shape(&response),
            vec![
                ("x", vec!["x"], true),
                ("y", vec!["y"], true),
                ("u", vec!["u", "s"], true),
                ("n", vec!["n"], true),
            ]
        );
    }

    #[test]
    fn share_groups_ignore_unknown_fields_at_every_level() {
        let parsed: ShareGroupsRequest = serde_json::from_str(concat!(
            r#"{"futureField":{"x":1},"messages":["#,
            r#"{"id":"u1","role":"USER","streaming":false,"hasContent":true,"#,
            r#""hasAttachments":false,"futureMessageField":true},"#,
            r#"{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"#,
            r#""hasAttachments":false,"futureMessageField":[1,2]}"#,
            r#"]}"#,
        ))
        .unwrap();
        assert_eq!(
            shape(&message_share_groups(&parsed)),
            vec![("u1", vec!["u1", "a1"], true)]
        );
    }

    #[test]
    fn share_groups_reject_malformed_requests() {
        for bad in [
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            // messages missing / wrong type.
            r#"{"messages":{}}"#,
            r#"{"messages":"nope"}"#,
            r#"{"messages":[null]}"#,
            // Missing message fields (all five are required).
            r#"{"messages":[{"role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","streaming":false,"hasContent":true,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","hasContent":true,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true}]}"#,
            // Wrong message field types.
            r#"{"messages":[{"id":1,"role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":null,"streaming":false,"hasContent":true,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":"false","hasContent":true,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":0,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":[]}]}"#,
        ] {
            assert!(
                serde_json::from_str::<ShareGroupsRequest>(bad).is_err(),
                "bad request must be rejected: {bad}"
            );
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // B. deletion_message_ids
    // ═════════════════════════════════════════════════════════════════════════

    #[test]
    fn deletion_message_ids_wire_shape_is_locked_camel_case() {
        let request = DeletionMessageIdsRequest {
            messages: vec![user("q1"), assistant("a1"), user("q2")],
            selected_ids: vec!["q1".into()],
        };
        let request_json = serde_json::to_string(&request).unwrap();
        assert_eq!(
            request_json,
            concat!(
                r#"{"messages":[{"id":"q1","role":"USER","streaming":false,"#,
                r#""hasContent":true,"hasAttachments":false},"#,
                r#"{"id":"a1","role":"ASSISTANT","streaming":false,"#,
                r#""hasContent":true,"hasAttachments":false},"#,
                r#"{"id":"q2","role":"USER","streaming":false,"#,
                r#""hasContent":true,"hasAttachments":false}],"#,
                r#""selectedIds":["q1"]}"#,
            )
        );
        assert_eq!(
            serde_json::from_str::<DeletionMessageIdsRequest>(&request_json).unwrap(),
            request
        );

        let response = deletion_message_ids(&request);
        let response_json = serde_json::to_string(&response).unwrap();
        assert_eq!(response_json, r#"{"ids":["q1","a1"]}"#);
        assert_eq!(
            serde_json::from_str::<DeletionMessageIdsResponse>(&response_json).unwrap(),
            response
        );
    }

    #[test]
    fn deletion_with_empty_selection_or_empty_messages_yields_no_ids() {
        let messages = vec![user("u1"), assistant("a1")];
        assert!(deleted(messages.clone(), &[]).is_empty());
        assert!(deleted(Vec::new(), &["u1"]).is_empty());
        assert!(deleted(Vec::new(), &[]).is_empty());
        assert_eq!(
            serde_json::to_string(&DeletionMessageIdsResponse { ids: Vec::new() }).unwrap(),
            r#"{"ids":[]}"#
        );
    }

    #[test]
    fn selecting_a_prompt_expands_to_its_whole_exchange() {
        let messages = vec![user("u1"), assistant("a1"), user("u2"), assistant("a2")];
        assert_eq!(deleted(messages, &["u1"]), ["u1", "a1"]);
    }

    #[test]
    fn selecting_only_a_reply_deletes_only_that_reply() {
        let messages = vec![user("u1"), assistant("a1"), user("u2"), assistant("a2")];
        assert_eq!(deleted(messages.clone(), &["a1"]), ["a1"]);
        assert_eq!(deleted(messages, &["a2"]), ["a2"]);
    }

    #[test]
    fn selecting_prompt_and_reply_deduplicates_and_keeps_each_other_group() {
        let messages = vec![user("u1"), assistant("a1"), user("u2"), assistant("a2")];
        assert_eq!(deleted(messages.clone(), &["u1", "a1"]), ["u1", "a1"]);
        // Selected ids arrive in an arbitrary order; the output stays in group
        // then message order.
        assert_eq!(deleted(messages.clone(), &["a2", "u1"]), ["u1", "a1", "a2"]);
        // Selecting a reply in one group never touches another group.
        assert_eq!(deleted(messages, &["a2", "a1"]), ["a1", "a2"]);
    }

    #[test]
    fn consecutive_assistants_are_independent_exchanges() {
        let messages = vec![
            user("u1"),
            assistant("a1"),
            assistant("a1b"),
            user("u2"),
            assistant("a2"),
        ];
        // Selecting u1 brings only the answer that directly follows it.
        assert_eq!(deleted(messages.clone(), &["u1"]), ["u1", "a1"]);
        // Each orphan answer is its own one-message exchange.
        assert_eq!(deleted(messages.clone(), &["a1b"]), ["a1b"]);
        assert_eq!(deleted(messages.clone(), &["a2"]), ["a2"]);
        assert_eq!(deleted(messages.clone(), &["a1b", "a2"]), ["a1b", "a2"]);
        // Selecting the prompt plus the orphan answer keeps group order.
        assert_eq!(deleted(messages, &["a1b", "u1"]), ["u1", "a1", "a1b"]);
    }

    #[test]
    fn orphan_at_the_head_stands_alone() {
        let messages = vec![assistant("a0"), user("u1"), assistant("a1")];
        assert_eq!(deleted(messages.clone(), &["a0"]), ["a0"]);
        assert_eq!(deleted(messages.clone(), &["u1"]), ["u1", "a1"]);
        assert_eq!(deleted(messages, &["a1"]), ["a1"]);
    }

    #[test]
    fn deletion_ids_follow_group_order_then_message_order_not_selection_order() {
        let messages = vec![
            user("u1"),
            assistant("a1"),
            user("u2"),
            assistant("a2"),
            user("u3"),
            assistant("a3"),
        ];
        assert_eq!(
            deleted(messages.clone(), &["a3", "u2", "u1"]),
            ["u1", "a1", "u2", "a2", "a3"]
        );
        assert_eq!(
            deleted(messages.clone(), &["u3", "u2"]),
            ["u2", "a2", "u3", "a3"]
        );
        assert_eq!(deleted(messages, &["a2", "u1"]), ["u1", "a1", "a2"]);
    }

    #[test]
    fn unknown_selected_ids_are_ignored_and_other_groups_are_untouched() {
        let messages = vec![user("u1"), assistant("a1"), user("u2"), assistant("a2")];
        assert!(deleted(messages.clone(), &["ghost"]).is_empty());
        assert!(deleted(messages.clone(), &["", "u1-missing"]).is_empty());
        assert_eq!(
            deleted(messages.clone(), &["ghost", "a2", "u1"]),
            ["u1", "a1", "a2"]
        );
        assert_eq!(deleted(messages, &["ghost", "a1"]), ["a1"]);
    }

    #[test]
    fn a_selected_non_user_unknown_role_is_deleted_alone() {
        // The group is [u1, s1] with s1 of role SYSTEM; a1 after it is an orphan.
        let messages = vec![user("u1"), role(assistant("s1"), "SYSTEM"), assistant("a1")];
        assert_eq!(deleted(messages.clone(), &["s1"]), ["s1"]);
        // Selecting the prompt expands to the whole group, including s1, but
        // never to the orphan a1.
        assert_eq!(deleted(messages.clone(), &["u1"]), ["u1", "s1"]);
        assert_eq!(deleted(messages, &["a1"]), ["a1"]);
    }

    #[test]
    fn duplicate_message_ids_are_deduplicated_in_first_seen_order() {
        // The same id on two prompts: selecting it expands both groups, and
        // the duplicate id is emitted once while the answers survive.
        let messages = vec![
            user("dup"),
            assistant("dup2"),
            user("dup"),
            assistant("dup3"),
        ];
        assert_eq!(deleted(messages, &["dup"]), ["dup", "dup2", "dup3"]);

        // Duplicate selected ids are set membership, not repetition.
        let messages = vec![user("u1"), assistant("a1")];
        assert_eq!(
            deleted(messages.clone(), &["u1", "u1", "a1", "a1"]),
            ["u1", "a1"]
        );

        // A prompt and its answer sharing one id: both are selected by that
        // id; expansion yields the group and dedup keeps the id once.
        let messages = vec![user("same"), assistant("same")];
        assert_eq!(deleted(messages, &["same"]), ["same"]);
    }

    #[test]
    fn deletion_expansion_ignores_availability_streaming_and_text() {
        let messages = vec![
            streaming(blank(user("u1"))),
            streaming(blank(assistant("a1"))),
            user("u2"),
            assistant("a2"),
        ];
        // The old deletionMessageIds never consulted `available`: streaming and
        // blank messages are expanded / deleted exactly like settled ones.
        assert_eq!(deleted(messages.clone(), &["u1"]), ["u1", "a1"]);
        assert_eq!(deleted(messages.clone(), &["a1"]), ["a1"]);
        assert_eq!(deleted(messages, &["u2"]), ["u2", "a2"]);
    }

    #[test]
    fn deletion_message_ids_ignore_unknown_fields() {
        let parsed: DeletionMessageIdsRequest = serde_json::from_str(concat!(
            r#"{"future":true,"selectedIds":["u1"],"messages":["#,
            r#"{"id":"u1","role":"USER","streaming":false,"hasContent":true,"#,
            r#""hasAttachments":false,"future":1},"#,
            r#"{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"#,
            r#""hasAttachments":false}"#,
            r#"]}"#,
        ))
        .unwrap();
        assert_eq!(deletion_message_ids(&parsed).ids, ["u1", "a1"]);
    }

    #[test]
    fn deletion_message_ids_reject_malformed_requests() {
        for bad in [
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            // selectedIds missing / wrong type.
            r#"{"messages":[]}"#,
            r#"{"messages":[],"selectedIds":"u1"}"#,
            r#"{"messages":[],"selectedIds":[1]}"#,
            r#"{"messages":[],"selectedIds":null}"#,
            // messages missing / wrong type.
            r#"{"selectedIds":["u1"]}"#,
            r#"{"messages":{},"selectedIds":["u1"]}"#,
            // Same strict message DTO as A: all five fields are required.
            r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true}],"selectedIds":["u1"]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","hasContent":true,"hasAttachments":false}],"selectedIds":["u1"]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false,"extra":1}],"selectedIds":"u1"}"#,
            r#"{"messages":[{"id":1,"role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}],"selectedIds":["u1"]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":0,"hasContent":true,"hasAttachments":false}],"selectedIds":["u1"]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}],"selectedIds":[null]}"#,
        ] {
            assert!(
                serde_json::from_str::<DeletionMessageIdsRequest>(bad).is_err(),
                "bad request must be rejected: {bad}"
            );
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // C. message_list_entries
    // ═════════════════════════════════════════════════════════════════════════

    #[test]
    fn message_list_entries_wire_shape_is_locked_camel_case() {
        let request = MessageListEntriesRequest {
            messages: vec![ListEntryMessageLite {
                id: "m1".into(),
                parent_id: "p1".into(),
                streaming: false,
                variant_count: 2,
                deleted_navigation: false,
            }],
            selecting: false,
        };
        let request_json = serde_json::to_string(&request).unwrap();
        assert_eq!(
            request_json,
            concat!(
                r#"{"messages":[{"id":"m1","parentId":"p1","streaming":false,"#,
                r#""variantCount":2,"deletedNavigation":false}],"selecting":false}"#,
            )
        );
        assert_eq!(
            serde_json::from_str::<MessageListEntriesRequest>(&request_json).unwrap(),
            request
        );

        let response = message_list_entries(&request);
        let response_json = serde_json::to_string(&response).unwrap();
        assert_eq!(
            response_json,
            concat!(
                r#"{"entries":["#,
                r#"{"key":"m1","messageId":"m1","messageIndex":0,"lastOnPath":true,"footer":false,"separateActions":true},"#,
                r#"{"key":"branch-footer:p1","messageId":"m1","messageIndex":0,"lastOnPath":true,"footer":true,"separateActions":false}"#,
                r#"]}"#,
            )
        );
        assert_eq!(
            serde_json::from_str::<MessageListEntriesResponse>(&response_json).unwrap(),
            response
        );
    }

    #[test]
    fn message_list_entries_empty_input_yields_no_rows() {
        for selecting in [false, true] {
            let response = entries(Vec::new(), selecting);
            assert!(response.entries.is_empty());
            assert_eq!(
                serde_json::to_string(&response).unwrap(),
                r#"{"entries":[]}"#
            );
        }
    }

    #[test]
    fn a_single_settled_single_variant_message_is_one_main_row() {
        let response = entries(vec![list_message("m0", "")], false);
        assert_eq!(rows(&response), vec![("m0", "m0", 0, true, false, false)]);
    }

    #[test]
    fn variant_count_above_one_appends_a_footer_and_marks_separate_actions() {
        // variantCount 2 → main row with separateActions = true, then the
        // footer keyed by the parent id on the same index / lastOnPath.
        let response = entries(vec![with_variants(list_message("m0", "p0"), 2)], false);
        assert_eq!(
            rows(&response),
            vec![
                ("m0", "m0", 0, true, false, true),
                ("branch-footer:p0", "m0", 0, true, true, false),
            ]
        );

        // The rule is `variantCount > 1`, so 3 also gets exactly one footer.
        let response = entries(vec![with_variants(list_message("m0", "p0"), 3)], false);
        assert_eq!(
            rows(&response),
            vec![
                ("m0", "m0", 0, true, false, true),
                ("branch-footer:p0", "m0", 0, true, true, false),
            ]
        );
    }

    #[test]
    fn variant_count_zero_or_negative_never_adds_a_footer() {
        for count in [0, -1] {
            let response = entries(vec![with_variants(list_message("m0", "p0"), count)], false);
            assert_eq!(
                rows(&response),
                vec![("m0", "m0", 0, true, false, false)],
                "variantCount {count}"
            );
        }
    }

    #[test]
    fn selecting_hides_every_footer_and_separate_actions_but_keeps_main_rows() {
        let messages = vec![
            with_variants(list_message("u0", ""), 2),
            list_message("a0", "u0"),
            with_variants(list_message("u1", ""), 3),
        ];
        let response = entries(messages, true);
        assert_eq!(
            rows(&response),
            vec![
                ("u0", "u0", 0, false, false, false),
                ("a0", "a0", 1, false, false, false),
                ("u1", "u1", 2, true, false, false),
            ]
        );
    }

    #[test]
    fn streaming_hides_only_its_own_footer_and_separate_actions() {
        let messages = vec![
            streaming_row(with_variants(list_message("u0", ""), 2)),
            with_variants(list_message("u1", ""), 2),
        ];
        let response = entries(messages, false);
        assert_eq!(
            rows(&response),
            vec![
                ("u0", "u0", 0, false, false, false),
                ("u1", "u1", 1, true, false, true),
                ("branch-footer:", "u1", 1, true, true, false),
            ]
        );
    }

    #[test]
    fn deleted_navigation_rows_are_replaced_by_their_footer_or_omitted() {
        // variantCount 1 → no footer, so the deleted-navigation row disappears.
        let response = entries(
            vec![deleted_navigation(list_message("hidden", "u0"))],
            false,
        );
        assert!(response.entries.is_empty());

        // variantCount 2, settled → exactly one footer row on the message's
        // index, never a main row.
        let messages = vec![
            with_variants(list_message("u0", ""), 2),
            deleted_navigation(with_variants(list_message("hidden", "u0"), 2)),
        ];
        let response = entries(messages.clone(), false);
        assert_eq!(
            rows(&response),
            vec![
                ("u0", "u0", 0, false, false, true),
                ("branch-footer:", "u0", 0, false, true, false),
                ("branch-footer:u0", "hidden", 1, true, true, false),
            ]
        );

        // Selecting suppresses footers even on deleted-navigation rows, so the
        // row is omitted.
        let response = entries(messages.clone(), true);
        assert_eq!(rows(&response), vec![("u0", "u0", 0, false, false, false)]);

        // Streaming suppresses the footer too, so the row is omitted.
        let response = entries(
            vec![deleted_navigation(streaming_row(with_variants(
                list_message("hidden", "u0"),
                2,
            )))],
            false,
        );
        assert!(response.entries.is_empty());
    }

    #[test]
    fn last_on_path_is_the_final_input_index_even_when_that_row_emits_nothing() {
        // Last input is a deleted-navigation row with variantCount 1: it emits
        // no entry, and the rows before it are still NOT lastOnPath.
        let response = entries(
            vec![
                with_variants(list_message("u0", ""), 2),
                deleted_navigation(list_message("hidden", "u0")),
            ],
            false,
        );
        assert_eq!(
            rows(&response),
            vec![
                ("u0", "u0", 0, false, false, true),
                ("branch-footer:", "u0", 0, false, true, false),
            ]
        );

        // Last input is a deleted-navigation row with a footer: only its footer
        // is emitted, and that footer is the single lastOnPath entry.
        let response = entries(
            vec![
                list_message("u0", ""),
                deleted_navigation(with_variants(list_message("hidden", "u0"), 2)),
            ],
            false,
        );
        assert_eq!(
            rows(&response),
            vec![
                ("u0", "u0", 0, false, false, false),
                ("branch-footer:u0", "hidden", 1, true, true, false),
            ]
        );

        // Same in selecting mode: the last-op input still decides lastOnPath
        // for the rows before it.
        let response = entries(
            vec![
                with_variants(list_message("u0", ""), 2),
                deleted_navigation(with_variants(list_message("hidden", "u0"), 2)),
            ],
            true,
        );
        assert_eq!(rows(&response), vec![("u0", "u0", 0, false, false, false)]);
    }

    #[test]
    fn footer_keys_use_the_parent_id_verbatim_even_when_empty_or_punctuated() {
        let response = entries(
            vec![
                with_variants(list_message("root", ""), 2),
                with_variants(list_message("child", "p:1/中文"), 2),
            ],
            false,
        );
        assert_eq!(
            rows(&response),
            vec![
                ("root", "root", 0, false, false, true),
                ("branch-footer:", "root", 0, false, true, false),
                ("child", "child", 1, true, false, true),
                ("branch-footer:p:1/中文", "child", 1, true, true, false),
            ]
        );
    }

    #[test]
    fn duplicate_message_ids_keep_one_row_per_index_with_the_original_index() {
        // Two distinct inputs share the id "dup": every row still carries the
        // exact input index of its owning message (and rows are never merged).
        let response = entries(
            vec![
                with_variants(list_message("dup", ""), 2),
                list_message("dup", "other"),
            ],
            false,
        );
        assert_eq!(
            rows(&response),
            vec![
                ("dup", "dup", 0, false, false, true),
                ("branch-footer:", "dup", 0, false, true, false),
                ("dup", "dup", 1, true, false, false),
            ]
        );
    }

    #[test]
    fn mixed_matrix_matches_the_old_message_list_entries_rules() {
        // 0: settled variant 2, not deleted → main + footer, lastOnPath false.
        // 1: settled variant 1 → main only.
        // 2: streaming variant 3 → main only, separateActions false.
        // 3: deletedNavigation variant 2, settled → footer only (on index 3).
        // 4: settled variant 2, not deleted → main + footer.
        // 5: last message, settled variant 2 → main + footer both lastOnPath.
        let messages = vec![
            with_variants(list_message("u0", ""), 2),
            list_message("a0", "u0"),
            streaming_row(with_variants(list_message("u1", ""), 3)),
            deleted_navigation(with_variants(list_message("hidden", "u1"), 2)),
            with_variants(list_message("a1", "hidden"), 2),
            with_variants(list_message("u2", ""), 2),
        ];
        let response = entries(messages.clone(), false);
        assert_eq!(
            rows(&response),
            vec![
                ("u0", "u0", 0, false, false, true),
                ("branch-footer:", "u0", 0, false, true, false),
                ("a0", "a0", 1, false, false, false),
                ("u1", "u1", 2, false, false, false),
                ("branch-footer:u1", "hidden", 3, false, true, false),
                ("a1", "a1", 4, false, false, true),
                ("branch-footer:hidden", "a1", 4, false, true, false),
                ("u2", "u2", 5, true, false, true),
                ("branch-footer:", "u2", 5, true, true, false),
            ]
        );

        // The same input while selecting: only main rows of non-deleted
        // messages survive, all footers / separateActions are gone, and
        // lastOnPath is still decided by the final input index (5, u2).
        let response = entries(messages, true);
        assert_eq!(
            rows(&response),
            vec![
                ("u0", "u0", 0, false, false, false),
                ("a0", "a0", 1, false, false, false),
                ("u1", "u1", 2, false, false, false),
                ("a1", "a1", 4, false, false, false),
                ("u2", "u2", 5, true, false, false),
            ]
        );
    }

    #[test]
    fn message_list_entries_ignore_unknown_fields() {
        let parsed: MessageListEntriesRequest = serde_json::from_str(concat!(
            r#"{"future":true,"selecting":true,"messages":["#,
            r#"{"id":"m0","parentId":"p0","streaming":false,"variantCount":2,"#,
            r#""deletedNavigation":false,"futureMessageField":1}"#,
            r#"]}"#,
        ))
        .unwrap();
        // Unknown fields in either nesting level are ignored; selecting applies.
        assert_eq!(
            rows(&message_list_entries(&parsed)),
            vec![("m0", "m0", 0, true, false, false)]
        );
    }

    #[test]
    fn message_list_entries_reject_malformed_requests() {
        for bad in [
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            // messages missing / wrong type.
            r#"{"selecting":false}"#,
            r#"{"messages":{},"selecting":false}"#,
            r#"{"messages":"nope","selecting":false}"#,
            r#"{"messages":[null],"selecting":false}"#,
            // selecting missing / wrong type.
            r#"{"messages":[]}"#,
            r#"{"messages":[],"selecting":"false"}"#,
            r#"{"messages":[],"selecting":null}"#,
            // Missing message fields (all five are required).
            r#"{"messages":[{"parentId":"","streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","parentId":"","variantCount":1,"deletedNavigation":false}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","parentId":"","streaming":false,"deletedNavigation":false}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":1}],"selecting":false}"#,
            // Wrong message field types.
            r#"{"messages":[{"id":1,"parentId":"","streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","parentId":null,"streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","parentId":"","streaming":1,"variantCount":1,"deletedNavigation":false}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":"2","deletedNavigation":false}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":2,"deletedNavigation":"no"}],"selecting":false}"#,
            r#"{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":2.5,"deletedNavigation":false}],"selecting":false}"#,
        ] {
            assert!(
                serde_json::from_str::<MessageListEntriesRequest>(bad).is_err(),
                "bad request must be rejected: {bad}"
            );
        }
    }
}
