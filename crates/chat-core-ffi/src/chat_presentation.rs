//! UniFFI exports for the P1-4 chat-presentation pure derivations.
//!
//! All rules live in `chat_runtime::p13_content::chat_presentation`; these
//! exports only widen them into camelCase JSON (or a plain boolean for the
//! availability helper). Every function is stateless, total and synchronous:
//! the host (Kotlin/Swift) owns `UiMessage`, projects the few fields each
//! derivation reads, encodes the request JSON and maps the returned ids /
//! indices back to its own message objects. Malformed JSON, a missing required
//! field or a wrong field type returns `None`; valid input — including empty
//! message lists — always produces a response.
//!
//! | export | request | response |
//! | --- | --- | --- |
//! | `chatShareGroupsResponse` | `{messages:[{id,role,streaming,hasContent,hasAttachments}]}` | `{groups:[{id,messageIds,available}]}` |
//! | `chatDeletionMessageIdsResponse` | `{messages:[...same...], selectedIds:[ids]}` | `{ids:[ids]}` |
//! | `chatMessageListEntriesResponse` | `{messages:[{id,parentId,streaming,variantCount,deletedNavigation}], selecting}` | `{entries:[{key,messageId,messageIndex,lastOnPath,footer,separateActions}]}` |
//! | `chatSingleMessageGroupsResponse` | `{messages:[...same as share groups...]}` | `{groups:[{id,messageIds,available}]}` — one group per message (delete mode) |
//! | `chatShareGroupAvailable` | `{messages:[...same as share groups...]}` | `bool` (availability of the whole member list) |

use chat_runtime::p13_content::chat_presentation as rules;

/// Share groups for the visible branch (`share_groups` / A).
///
/// A user message always opens a new group; only the single non-user message
/// directly after a user message joins it, everything else is an orphan group
/// of its own. `available` is evaluated over each group's own members: no
/// streaming member and at least one member with content or an attachment.
/// Returns `None` for malformed/mistyped requests.
#[uniffi::export]
pub fn chat_share_groups_response(request_json: String) -> Option<String> {
    rules::share_groups_response_json(&request_json)
}

/// Multi-select delete expansion (`deletion_message_ids` / B).
///
/// Selecting any user message in a group expands to the whole group; otherwise
/// only the selected messages are returned. Unknown selected ids are ignored;
/// ids are deduplicated in group-then-message order. Returns `None` for
/// malformed/mistyped requests.
#[uniffi::export]
pub fn chat_deletion_message_ids_response(request_json: String) -> Option<String> {
    rules::deletion_message_ids_response_json(&request_json)
}

/// Rendered message rows (`message_list_entries` / C).
///
/// Every non-deleted message emits its main row (`key = id`), plus a branch
/// footer (`key = "branch-footer:<parentId>"`) when
/// `!selecting && !streaming && variantCount > 1`; a `deletedNavigation`
/// message emits only that footer when it exists. `messageIndex` is the input
/// index (duplicate ids stay distinct rows); `lastOnPath` is decided by the
/// final input index. Returns `None` for malformed/mistyped requests.
#[uniffi::export]
pub fn chat_message_list_entries_response(request_json: String) -> Option<String> {
    rules::message_list_entries_response_json(&request_json)
}

/// Per-message selectable groups for multi-select delete mode: one group per
/// input message (`id` / `messageIds` = that message's id) with `available`
/// from the same rule as share groups (`!streaming && (content || attachment)`
/// over that one message). Same request/response wire as
/// `chatShareGroupsResponse`; the host uses this batch answer instead of
/// constructing one direct group per message (and one availability call per
/// message). Returns `None` for malformed/mistyped requests.
#[uniffi::export]
pub fn chat_single_message_groups_response(request_json: String) -> Option<String> {
    rules::single_message_groups_response_json(&request_json)
}

/// Availability of a direct (non-derived) group: the same predicate as the
/// share-group `available` flag evaluated over the whole given member list
/// (`no streaming member && some member with content or an attachment`).
/// Used by the host's `MessageShareGroup(id, messages)` default so the rule is
/// not duplicated in Kotlin. Request: `{messages:[...share-group DTO...]}`;
/// `None` for malformed/mistyped requests.
#[uniffi::export]
pub fn chat_share_group_available(request_json: String) -> Option<bool> {
    rules::share_group_available_from_json(&request_json)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Share-group message array used by several requests below:
    /// q1 (blank prompt) + a1 (attachment-only answer) form one group; a2 is
    /// an orphan answer; q2 is a prompt-only group.
    const SHARE_ARRAY: &str = concat!(
        r#"[{"id":"q1","role":"USER","streaming":false,"hasContent":false,"hasAttachments":false},"#,
        r#"{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":false,"hasAttachments":true},"#,
        r#"{"id":"a2","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false},"#,
        r#"{"id":"q2","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}]"#,
    );

    fn share_messages() -> String {
        format!(r#"{{"messages":{SHARE_ARRAY}}}"#)
    }

    fn deletion(selected: &str) -> String {
        format!(r#"{{"messages":{SHARE_ARRAY},"selectedIds":{selected}}}"#)
    }

    #[test]
    fn ffi_surface_locks_wire_shapes_and_availability() {
        // q1 + a1 form a group (attachment makes it available); a2 is an orphan
        // group; q2 is a prompt-only group.
        assert_eq!(
            chat_share_groups_response(share_messages()).as_deref(),
            Some(concat!(
                r#"{"groups":[{"id":"q1","messageIds":["q1","a1"],"available":true},"#,
                r#"{"id":"a2","messageIds":["a2"],"available":true},"#,
                r#"{"id":"q2","messageIds":["q2"],"available":true}]}"#,
            ))
        );
        // Empty input is valid and yields empty output on every derivation.
        assert_eq!(
            chat_share_groups_response(r#"{"messages":[]}"#.to_string()).as_deref(),
            Some(r#"{"groups":[]}"#)
        );
        assert_eq!(
            chat_deletion_message_ids_response(
                r#"{"messages":[],"selectedIds":["u1"]}"#.to_string()
            )
            .as_deref(),
            Some(r#"{"ids":[]}"#)
        );
        assert_eq!(
            chat_message_list_entries_response(
                r#"{"messages":[],"selecting":false}"#.to_string()
            )
            .as_deref(),
            Some(r#"{"entries":[]}"#)
        );
        // Delete mode: every message is its own group with single-message
        // availability (q1 blank+settled → unavailable; a1 attachment → available).
        assert_eq!(
            chat_single_message_groups_response(share_messages()).as_deref(),
            Some(concat!(
                r#"{"groups":[{"id":"q1","messageIds":["q1"],"available":false},"#,
                r#"{"id":"a1","messageIds":["a1"],"available":true},"#,
                r#"{"id":"a2","messageIds":["a2"],"available":true},"#,
                r#"{"id":"q2","messageIds":["q2"],"available":true}]}"#,
            ))
        );
        assert_eq!(
            chat_single_message_groups_response(r#"{"messages":[]}"#.to_string()).as_deref(),
            Some(r#"{"groups":[]}"#)
        );

        // Delete expansion: selecting the prompt q1 expands to [q1, a1]; the
        // orphan a2 is independent; an unknown id contributes nothing.
        assert_eq!(
            chat_deletion_message_ids_response(deletion(r#"["q1"]"#)).as_deref(),
            Some(r#"{"ids":["q1","a1"]}"#)
        );
        assert_eq!(
            chat_deletion_message_ids_response(deletion(r#"["a2","q1"]"#)).as_deref(),
            Some(r#"{"ids":["q1","a1","a2"]}"#)
        );
        assert_eq!(
            chat_deletion_message_ids_response(deletion(r#"["ghost"]"#)).as_deref(),
            Some(r#"{"ids":[]}"#)
        );

        // Rows: a prompt with variants gets main + footer; a deletedNavigation
        // variant row emits only its footer; selecting hides every footer.
        let rows = concat!(
            r#"{"messages":["#,
            r#"{"id":"u1","parentId":"","streaming":false,"variantCount":2,"deletedNavigation":false},"#,
            r#"{"id":"old","parentId":"u1","streaming":false,"variantCount":2,"deletedNavigation":true},"#,
            r#"{"id":"a1","parentId":"u1","streaming":false,"variantCount":1,"deletedNavigation":false}"#,
            r#"],"selecting":false}"#,
        );
        assert_eq!(
            chat_message_list_entries_response(rows.to_string()).as_deref(),
            Some(concat!(
                r#"{"entries":["#,
                r#"{"key":"u1","messageId":"u1","messageIndex":0,"lastOnPath":false,"footer":false,"separateActions":true},"#,
                r#"{"key":"branch-footer:","messageId":"u1","messageIndex":0,"lastOnPath":false,"footer":true,"separateActions":false},"#,
                r#"{"key":"branch-footer:u1","messageId":"old","messageIndex":1,"lastOnPath":false,"footer":true,"separateActions":false},"#,
                r#"{"key":"a1","messageId":"a1","messageIndex":2,"lastOnPath":true,"footer":false,"separateActions":false}]}"#,
            ))
        );
        assert_eq!(
            chat_message_list_entries_response(
                rows.replace(r#""selecting":false"#, r#""selecting":true"#)
            )
            .as_deref(),
            Some(concat!(
                r#"{"entries":["#,
                r#"{"key":"u1","messageId":"u1","messageIndex":0,"lastOnPath":false,"footer":false,"separateActions":false},"#,
                r#"{"key":"a1","messageId":"a1","messageIndex":2,"lastOnPath":true,"footer":false,"separateActions":false}]}"#,
            ))
        );

        // Availability helper: evaluated over the whole given member list.
        assert_eq!(chat_share_group_available(share_messages()), Some(true));
        assert_eq!(
            chat_share_group_available(
                r#"{"messages":[{"id":"u","role":"USER","streaming":true,"hasContent":true,"hasAttachments":false}]}"#
                    .to_string()
            ),
            Some(false)
        );
        assert_eq!(
            chat_share_group_available(
                r#"{"messages":[{"id":"u","role":"USER","streaming":false,"hasContent":false,"hasAttachments":false}]}"#
                    .to_string()
            ),
            Some(false)
        );
    }

    #[test]
    fn ffi_surface_returns_none_for_malformed_requests() {
        for bad in ["", "   ", "not json", "null", "[]", "{}"] {
            assert_eq!(chat_share_groups_response(bad.to_string()), None, "{bad}");
            assert_eq!(
                chat_deletion_message_ids_response(bad.to_string()),
                None,
                "{bad}"
            );
            assert_eq!(
                chat_message_list_entries_response(bad.to_string()),
                None,
                "{bad}"
            );
            assert_eq!(
                chat_single_message_groups_response(bad.to_string()),
                None,
                "{bad}"
            );
            assert_eq!(chat_share_group_available(bad.to_string()), None, "{bad}");
        }
        // Wrong types / missing required fields are rejected, not coerced.
        let bad_messages = [
            r#"{"messages":[{"id":1,"role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":"false","hasContent":true,"hasAttachments":false}]}"#,
            r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true}]}"#,
        ];
        for bad in bad_messages {
            assert_eq!(chat_share_groups_response(bad.to_string()), None, "{bad}");
            assert_eq!(
                chat_single_message_groups_response(bad.to_string()),
                None,
                "{bad}"
            );
            assert_eq!(chat_share_group_available(bad.to_string()), None, "{bad}");
        }
        assert_eq!(
            chat_deletion_message_ids_response(
                r#"{"messages":[],"selectedIds":[1]}"#.to_string()
            ),
            None
        );
        assert_eq!(
            chat_message_list_entries_response(
                r#"{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":2.5,"deletedNavigation":false}],"selecting":false}"#.to_string()
            ),
            None
        );
    }
}
