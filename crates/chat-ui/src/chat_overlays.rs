//! Chat-screen transient dialog targets (the 16th stateful UI registry).
//!
//! `ChatScreen` used to keep four Compose fields pointing at messages or a
//! selection snapshot:
//!
//! - `deleteTarget: UiMessage?` — single-message delete confirmation;
//! - `aiEditTarget: AiEditRequest?` — AI reply edit/continue dialog;
//! - `favoriteSheetMessage: UiMessage?` — favorite-folder sheet for a message;
//! - `pendingDeleteGroups: List<MessageShareGroup>?` — batch-delete confirm.
//!
//! These are transient modal targets, not message content: each can be opened
//! and closed independently, every conversation switch and every
//! `canDeleteMessages == false` transition must clear the relevant ones, and
//! the old code had to remember all those manual resets. This module owns the
//! target ids/boolean in Rust:
//!
//! - `delete_message_id`: message whose delete confirmation is open;
//! - `ai_edit_message_id`: message whose AI edit dialog is open;
//! - `favorite_sheet_message_id`: message whose favorite-folder sheet is open;
//! - `pending_delete_groups`: whether the batch-delete confirmation is open
//!   (the selected groups themselves are derived from the live share selection).
//!
//! Events (camelCase, internally tagged `type`):
//! - `showDelete { messageId }` / `hideDelete`
//! - `showAiEdit { messageId }` / `hideAiEdit`
//! - `showFavoriteSheet { messageId }` / `hideFavoriteSheet`
//! - `showPendingDeleteGroups` / `hidePendingDeleteGroups`
//! - `clear` — forget every target/flag (conversation change, delete lock);
//! - `close` — reset to defaults; idempotent, does not release the handle.
//!
//! A blank message id on a `show*` event is ignored and leaves the state
//! unchanged. Wire shape (all fields always present):
//! `{"deleteMessageId":null,"aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":false}`.
//! Restore drops blank ids, ignores unknown fields and rejects non-object JSON
//! or wrong field types. Invariants: non-null ids are always non-blank.
//!
//! What stays in Compose: resolving each id against `vm.messages` to get the
//! current `UiMessage`, rendering the dialogs/sheets, and performing the edit,
//! delete, favorite and selection side effects.

use serde::{Deserialize, Serialize};

/// Transient chat dialog targets.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatOverlayState {
    #[serde(rename = "deleteMessageId")]
    pub delete_message_id: Option<String>,
    #[serde(rename = "aiEditMessageId")]
    pub ai_edit_message_id: Option<String>,
    #[serde(rename = "favoriteSheetMessageId")]
    pub favorite_sheet_message_id: Option<String>,
    pub pending_delete_groups: bool,
}

/// One chat-overlay intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatOverlayEvent {
    /// Open the delete confirmation for `messageId` (blank id ignored).
    ShowDelete {
        #[serde(default, rename = "messageId")]
        message_id: String,
    },
    /// Close the delete confirmation.
    HideDelete,
    /// Open the AI reply edit dialog for `messageId` (blank id ignored).
    ShowAiEdit {
        #[serde(default, rename = "messageId")]
        message_id: String,
    },
    /// Close the AI reply edit dialog.
    HideAiEdit,
    /// Open the favorite-folder sheet for `messageId` (blank id ignored).
    ShowFavoriteSheet {
        #[serde(default, rename = "messageId")]
        message_id: String,
    },
    /// Close the favorite-folder sheet.
    HideFavoriteSheet,
    /// Open the batch-delete confirmation.
    ShowPendingDeleteGroups,
    /// Close the batch-delete confirmation.
    HidePendingDeleteGroups,
    /// Forget every target and flag.
    Clear,
    /// Reset to defaults (does not release the handle).
    Close,
}

impl ChatOverlayState {
    /// Parses a saved snapshot; blank input restores defaults.
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &ChatOverlayEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ChatOverlayEvent::ShowDelete { message_id } => {
                if !message_id.trim().is_empty() {
                    next.delete_message_id = Some(message_id.clone());
                }
            }
            ChatOverlayEvent::HideDelete => next.delete_message_id = None,
            ChatOverlayEvent::ShowAiEdit { message_id } => {
                if !message_id.trim().is_empty() {
                    next.ai_edit_message_id = Some(message_id.clone());
                }
            }
            ChatOverlayEvent::HideAiEdit => next.ai_edit_message_id = None,
            ChatOverlayEvent::ShowFavoriteSheet { message_id } => {
                if !message_id.trim().is_empty() {
                    next.favorite_sheet_message_id = Some(message_id.clone());
                }
            }
            ChatOverlayEvent::HideFavoriteSheet => next.favorite_sheet_message_id = None,
            ChatOverlayEvent::ShowPendingDeleteGroups => next.pending_delete_groups = true,
            ChatOverlayEvent::HidePendingDeleteGroups => next.pending_delete_groups = false,
            ChatOverlayEvent::Clear => return Self::default(),
            ChatOverlayEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it; malformed events return `Err`
    /// and leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatOverlayEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        fn clean(id: Option<String>) -> Option<String> {
            id.filter(|id| !id.trim().is_empty())
        }
        self.delete_message_id = clean(self.delete_message_id);
        self.ai_edit_message_id = clean(self.ai_edit_message_id);
        self.favorite_sheet_message_id = clean(self.favorite_sheet_message_id);
        self
    }

    /// Invariants: every present target id is non-blank.
    pub fn invariants_hold(&self) -> bool {
        [
            &self.delete_message_id,
            &self.ai_edit_message_id,
            &self.favorite_sheet_message_id,
        ]
        .into_iter()
        .all(|id| id.as_ref().is_none_or(|id| !id.trim().is_empty()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"deleteMessageId":null,"aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":false}"#;

    fn event(value: serde_json::Value) -> ChatOverlayEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn apply(state: &ChatOverlayState, value: serde_json::Value) -> ChatOverlayState {
        state.apply(&event(value))
    }

    #[test]
    fn default_wire_shape_and_each_target_round_trip() {
        let state = ChatOverlayState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let deleting = apply(&state, json!({"type":"showDelete","messageId":"m1"}));
        assert_eq!(
            deleting.to_json().unwrap(),
            r#"{"deleteMessageId":"m1","aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":false}"#
        );
        let editing = apply(&state, json!({"type":"showAiEdit","messageId":"m2"}));
        assert_eq!(editing.ai_edit_message_id.as_deref(), Some("m2"));
        let favoriting = apply(&state, json!({"type":"showFavoriteSheet","messageId":"m3"}));
        assert_eq!(favoriting.favorite_sheet_message_id.as_deref(), Some("m3"));
        let batch = apply(&state, json!({"type":"showPendingDeleteGroups"}));
        assert!(batch.pending_delete_groups);
        assert_eq!(
            batch.to_json().unwrap(),
            r#"{"deleteMessageId":null,"aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":true}"#
        );
    }

    #[test]
    fn hide_events_clear_only_their_own_target() {
        let state = apply(
            &apply(
                &apply(&ChatOverlayState::default(), json!({"type":"showDelete","messageId":"m1"})),
                json!({"type":"showAiEdit","messageId":"m2"}),
            ),
            json!({"type":"showFavoriteSheet","messageId":"m3"}),
        );
        let state = apply(&state, json!({"type":"showPendingDeleteGroups"}));
        let no_delete = apply(&state, json!({"type":"hideDelete"}));
        assert_eq!(no_delete.delete_message_id, None);
        assert_eq!(no_delete.ai_edit_message_id.as_deref(), Some("m2"));
        assert_eq!(no_delete.favorite_sheet_message_id.as_deref(), Some("m3"));
        assert!(no_delete.pending_delete_groups);

        let no_edit = apply(&no_delete, json!({"type":"hideAiEdit"}));
        assert_eq!(no_edit.ai_edit_message_id, None);
        assert_eq!(no_edit.favorite_sheet_message_id.as_deref(), Some("m3"));
        let no_favorite = apply(&no_edit, json!({"type":"hideFavoriteSheet"}));
        assert_eq!(no_favorite.favorite_sheet_message_id, None);
        assert!(no_favorite.pending_delete_groups);
        let no_batch = apply(&no_favorite, json!({"type":"hidePendingDeleteGroups"}));
        assert_eq!(no_batch, ChatOverlayState::default());
        // Hiding an already-absent target is idempotent.
        assert_eq!(apply(&no_batch, json!({"type":"hideDelete"})), no_batch);
    }

    #[test]
    fn blank_ids_are_ignored_and_do_not_replace_existing_targets() {
        let state = apply(&ChatOverlayState::default(), json!({"type":"showDelete","messageId":"m1"}));
        assert_eq!(apply(&state, json!({"type":"showDelete","messageId":"   "})), state);
        assert_eq!(apply(&state, json!({"type":"showAiEdit","messageId":""})).ai_edit_message_id, None);
        assert_eq!(apply(&state, json!({"type":"showFavoriteSheet","messageId":"\t"})).favorite_sheet_message_id, None);
        // Missing id fields are valid blank no-ops.
        assert_eq!(apply(&state, json!({"type":"showDelete"})), state);
        assert_eq!(apply(&state, json!({"type":"showAiEdit"})).ai_edit_message_id, None);
        // Non-blank ids are kept verbatim (not trimmed).
        let verbatim = apply(&state, json!({"type":"showFavoriteSheet","messageId":" m3 "}));
        assert_eq!(verbatim.favorite_sheet_message_id.as_deref(), Some(" m3 "));
    }

    #[test]
    fn clear_and_close_forget_every_target_and_are_idempotent() {
        let full = apply(
            &apply(
                &apply(
                    &apply(&ChatOverlayState::default(), json!({"type":"showDelete","messageId":"m1"})),
                    json!({"type":"showAiEdit","messageId":"m2"}),
                ),
                json!({"type":"showFavoriteSheet","messageId":"m3"}),
            ),
            json!({"type":"showPendingDeleteGroups"}),
        );
        let cleared = apply(&full, json!({"type":"clear"}));
        assert_eq!(cleared, ChatOverlayState::default());
        assert_eq!(apply(&cleared, json!({"type":"clear"})), cleared);
        let closed = apply(&full, json!({"type":"close"}));
        assert_eq!(closed, ChatOverlayState::default());
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert!(closed.invariants_hold());
    }

    #[test]
    fn re_show_replaces_same_target_id_and_other_fields_stay_untouched() {
        let state = apply(&ChatOverlayState::default(), json!({"type":"showPendingDeleteGroups"}));
        let first = apply(&state, json!({"type":"showDelete","messageId":"m1"}));
        let second = apply(&first, json!({"type":"showDelete","messageId":"m2"}));
        assert_eq!(second.delete_message_id.as_deref(), Some("m2"));
        assert!(second.pending_delete_groups);
        let third = apply(&second, json!({"type":"showAiEdit","messageId":"m3"}));
        assert_eq!(third.delete_message_id.as_deref(), Some("m2"));
        assert_eq!(third.ai_edit_message_id.as_deref(), Some("m3"));
    }

    #[test]
    fn malformed_events_are_rejected_without_memory_or_side_effects() {
        let state = apply(&ChatOverlayState::default(), json!({"type":"showDelete","messageId":"m1"}));
        for bad in [
            r#"{"type":"showDelete","messageId":7}"#,
            r#"{"type":"showAiEdit","messageId":["m2"]}"#,
            r#"{"type":"showFavoriteSheet","messageId":true}"#,
            r#"{"type":"unknown"}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored.
        let next = state
            .apply_json(r#"{"type":"showPendingDeleteGroups","future":1}"#)
            .unwrap();
        assert_eq!(next.delete_message_id.as_deref(), Some("m1"));
        assert!(next.pending_delete_groups);
    }

    #[test]
    fn restore_normalizes_blank_ids_and_keeps_valid_fields() {
        assert_eq!(ChatOverlayState::restore("  ").unwrap(), ChatOverlayState::default());
        assert!(ChatOverlayState::restore("[]").is_err());
        assert!(ChatOverlayState::restore("{bad").is_err());
        assert!(ChatOverlayState::restore(r#"{"pendingDeleteGroups":"yes"}"#).is_err());
        assert!(ChatOverlayState::restore(r#"{"deleteMessageId":5}"#).is_err());

        let restored = ChatOverlayState::restore(
            r#"{"deleteMessageId":"  ","aiEditMessageId":"m2","favoriteSheetMessageId":"m3","pendingDeleteGroups":true,"future":true}"#,
        )
        .unwrap();
        assert_eq!(restored.delete_message_id, None);
        assert_eq!(restored.ai_edit_message_id.as_deref(), Some("m2"));
        assert_eq!(restored.favorite_sheet_message_id.as_deref(), Some("m3"));
        assert!(restored.pending_delete_groups);
        assert!(restored.invariants_hold());
        let empty_pending = ChatOverlayState::restore(r#"{"pendingDeleteGroups":false}"#).unwrap();
        assert_eq!(empty_pending, ChatOverlayState::default());
    }
}
