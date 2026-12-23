//! History-drawer modal target state (the 15th stateful UI registry).
//!
//! `RootScreen` used to keep three independent Compose fields for the
//! history drawer's dialogs:
//!
//! - `var renameTarget by remember { mutableStateOf<ConversationEntity?>(null) }`
//! - `var deleteTarget by remember { mutableStateOf<ConversationEntity?>(null) }`
//! - `var confirmBatchDelete by remember { mutableStateOf(false) }`
//!
//! Those flags encoded one mutually exclusive modal intent (rename one
//! conversation, move one to trash, or confirm a batch delete) but could be
//! set independently and had to be cleared by hand on every dismiss path.
//! This module owns that small state machine in Rust:
//!
//! - `active`: `None` or exactly one [`HistoryOverlay`]:
//!   - `Rename { conversationId }` — rename dialog for a conversation id;
//!   - `Delete { conversationId }` — single-conversation trash confirmation;
//!   - `ConfirmBatchDelete` — batch trash confirmation for the selection.
//! - Events:
//!   - `rename { conversationId }` / `delete { conversationId }`: open that
//!     dialog, replacing any currently active dialog. A blank id is ignored
//!     and leaves the state unchanged.
//!   - `confirmBatchDelete`: open the batch confirmation, replacing any
//!     currently active dialog.
//!   - `dismiss`: close whichever dialog is active (`active = None`).
//!   - `close`: reset to defaults; idempotent, does not free the handle.
//!
//! Wire shape (camelCase): default `{"active":null}`; rename/delete
//! `{"active":{"kind":"rename","conversationId":"c1"}}`; batch
//! `{"active":{"kind":"confirmBatchDelete"}}`. Restore normalizes a blank id
//! away (the dialog cannot resolve to a row), ignores unknown fields, accepts
//! blank input as defaults, and rejects non-object JSON or wrong types.
//! Invariants: at most one active overlay, and rename/delete always carry a
//! non-blank conversation id.
//!
//! What stays in Compose: resolving the conversation id against the current
//! conversation list, rendering the dialog, and performing the rename/delete
//! side effects and selection cleanup.

use serde::{Deserialize, Serialize};

/// The single active history-drawer dialog.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum HistoryOverlay {
    /// Rename one conversation (`conversationId` must be non-blank).
    Rename {
        #[serde(rename = "conversationId")]
        conversation_id: String,
    },
    /// Move one conversation to trash.
    Delete {
        #[serde(rename = "conversationId")]
        conversation_id: String,
    },
    /// Batch-trash confirmation for the current selection.
    ConfirmBatchDelete,
}

impl HistoryOverlay {
    fn valid(&self) -> bool {
        match self {
            HistoryOverlay::Rename { conversation_id }
            | HistoryOverlay::Delete { conversation_id } => {
                !conversation_id.trim().is_empty()
            }
            HistoryOverlay::ConfirmBatchDelete => true,
        }
    }
}

/// At most one active history-drawer dialog.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct HistoryOverlayState {
    pub active: Option<HistoryOverlay>,
}

/// One history-overlay intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum HistoryOverlayEvent {
    /// Open rename for `conversationId` (blank id ignored).
    Rename {
        #[serde(default, rename = "conversationId")]
        conversation_id: String,
    },
    /// Open single delete confirmation for `conversationId` (blank id ignored).
    Delete {
        #[serde(default, rename = "conversationId")]
        conversation_id: String,
    },
    /// Open the batch-delete confirmation.
    ConfirmBatchDelete,
    /// Close the active dialog.
    Dismiss,
    /// Reset to defaults (does not release the handle).
    Close,
}

impl HistoryOverlayState {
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
    pub fn apply(&self, event: &HistoryOverlayEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            HistoryOverlayEvent::Rename { conversation_id } => {
                if !conversation_id.trim().is_empty() {
                    next.active = Some(HistoryOverlay::Rename {
                        conversation_id: conversation_id.clone(),
                    });
                }
            }
            HistoryOverlayEvent::Delete { conversation_id } => {
                if !conversation_id.trim().is_empty() {
                    next.active = Some(HistoryOverlay::Delete {
                        conversation_id: conversation_id.clone(),
                    });
                }
            }
            HistoryOverlayEvent::ConfirmBatchDelete => {
                next.active = Some(HistoryOverlay::ConfirmBatchDelete);
            }
            HistoryOverlayEvent::Dismiss => next.active = None,
            HistoryOverlayEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it; malformed events return `Err`
    /// and leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: HistoryOverlayEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        if self.active.as_ref().is_some_and(|active| !active.valid()) {
            self.active = None;
        }
        self
    }

    /// Invariants: a single active overlay, with non-blank ids for
    /// rename/delete.
    pub fn invariants_hold(&self) -> bool {
        self.active.as_ref().is_none_or(HistoryOverlay::valid)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"active":null}"#;

    fn event(value: serde_json::Value) -> HistoryOverlayEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn rename(state: &HistoryOverlayState, id: &str) -> HistoryOverlayState {
        state.apply(&event(json!({ "type": "rename", "conversationId": id })))
    }

    fn delete(state: &HistoryOverlayState, id: &str) -> HistoryOverlayState {
        state.apply(&event(json!({ "type": "delete", "conversationId": id })))
    }

    fn confirm(state: &HistoryOverlayState) -> HistoryOverlayState {
        state.apply(&event(json!({ "type": "confirmBatchDelete" })))
    }

    fn dismiss(state: &HistoryOverlayState) -> HistoryOverlayState {
        state.apply(&event(json!({ "type": "dismiss" })))
    }

    #[test]
    fn default_wire_shape_and_open_rename_shape() {
        let state = HistoryOverlayState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());
        let opened = rename(&state, "c1");
        assert_eq!(
            opened.to_json().unwrap(),
            r#"{"active":{"kind":"rename","conversationId":"c1"}}"#
        );
        assert_eq!(
            opened.active,
            Some(HistoryOverlay::Rename { conversation_id: "c1".into() })
        );
    }

    #[test]
    fn open_delete_and_batch_confirmation_wire_shapes() {
        let state = HistoryOverlayState::default();
        let deleting = delete(&state, "c2");
        assert_eq!(
            deleting.to_json().unwrap(),
            r#"{"active":{"kind":"delete","conversationId":"c2"}}"#
        );
        let batch = confirm(&deleting);
        assert_eq!(
            batch.to_json().unwrap(),
            r#"{"active":{"kind":"confirmBatchDelete"}}"#
        );
        assert_eq!(batch.active, Some(HistoryOverlay::ConfirmBatchDelete));
        assert!(batch.invariants_hold());
    }

    #[test]
    fn only_one_overlay_is_active_and_opening_replaces_previous() {
        let state = HistoryOverlayState::default();
        let a = rename(&state, "c1");
        let b = delete(&a, "c2");
        assert_eq!(
            b.active,
            Some(HistoryOverlay::Delete { conversation_id: "c2".into() })
        );
        let c = confirm(&b);
        assert_eq!(c.active, Some(HistoryOverlay::ConfirmBatchDelete));
        let d = rename(&c, "c3");
        assert_eq!(
            d.active,
            Some(HistoryOverlay::Rename { conversation_id: "c3".into() })
        );
        assert!(d.invariants_hold());
    }

    #[test]
    fn opening_same_kind_with_another_id_replaces_target() {
        let first = rename(&HistoryOverlayState::default(), "c1");
        let second = rename(&first, "c2");
        assert_eq!(
            second.active,
            Some(HistoryOverlay::Rename { conversation_id: "c2".into() })
        );
        let del1 = delete(&second, "c9");
        let del2 = delete(&del1, "c10");
        assert_eq!(
            del2.active,
            Some(HistoryOverlay::Delete { conversation_id: "c10".into() })
        );
    }

    #[test]
    fn blank_ids_are_ignored_without_changing_state() {
        let state = HistoryOverlayState::default();
        assert_eq!(rename(&state, ""), state);
        assert_eq!(rename(&state, "   "), state);
        assert_eq!(delete(&state, "\t\n"), state);
        // Blank id does not dismiss or replace an already-open dialog.
        let open = delete(&state, "c1");
        assert_eq!(rename(&open, "  "), open);
        assert_eq!(delete(&open, ""), open);
        // Non-blank ids are kept verbatim (not trimmed).
        let verbatim = rename(&state, " c1 ");
        assert_eq!(
            verbatim.active,
            Some(HistoryOverlay::Rename { conversation_id: " c1 ".into() })
        );
    }

    #[test]
    fn dismiss_clears_any_active_overlay_and_is_idempotent() {
        let state = HistoryOverlayState::default();
        for opened in [rename(&state, "c1"), delete(&state, "c2"), confirm(&state)] {
            assert_eq!(dismiss(&opened), state);
            assert_eq!(dismiss(&dismiss(&opened)), state);
        }
        assert_eq!(dismiss(&state), state);
        // Dismiss only closes; a next open works normally.
        let reopened = confirm(&dismiss(&rename(&state, "c1")));
        assert_eq!(reopened.active, Some(HistoryOverlay::ConfirmBatchDelete));
    }

    #[test]
    fn close_resets_regardless_of_active_overlay_and_is_idempotent() {
        let state = rename(&confirm(&delete(&HistoryOverlayState::default(), "c1")), "c2");
        let closed = state.apply(&event(json!({ "type": "close" })));
        assert_eq!(closed, HistoryOverlayState::default());
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(closed.apply(&event(json!({ "type": "close" }))), closed);
        assert!(closed.invariants_hold());
    }

    #[test]
    fn malformed_events_and_missing_ids_behave_safely() {
        let state = delete(&HistoryOverlayState::default(), "c1");
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"rename","conversationId":7}"#,
            r#"{"type":"delete","conversationId":["c1"]}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Missing optional id on rename/delete is a valid blank-id no-op.
        assert_eq!(state.apply_json(r#"{"type":"rename"}"#).unwrap(), state);
        assert_eq!(state.apply_json(r#"{"type":"delete"}"#).unwrap(), state);
        // Unknown fields on a valid event are ignored.
        let reopened = state.apply_json(r#"{"type":"confirmBatchDelete","future":1}"#).unwrap();
        assert_eq!(reopened.active, Some(HistoryOverlay::ConfirmBatchDelete));
    }

    #[test]
    fn restore_normalizes_blank_ids_and_rejects_bad_shapes() {
        assert_eq!(HistoryOverlayState::restore("   ").unwrap(), HistoryOverlayState::default());
        assert!(HistoryOverlayState::restore("[]").is_err());
        assert!(HistoryOverlayState::restore("{bad").is_err());
        assert!(HistoryOverlayState::restore(r#"{"active":{"kind":"rename","conversationId":5}}"#).is_err());
        assert!(HistoryOverlayState::restore(r#"{"active":{"kind":"unknown"}}"#).is_err());

        let blank = HistoryOverlayState::restore(
            r#"{"active":{"kind":"delete","conversationId":"  "}}"#,
        )
        .unwrap();
        assert_eq!(blank, HistoryOverlayState::default());
        assert!(blank.invariants_hold());

        let rename_state = HistoryOverlayState::restore(
            r#"{"active":{"kind":"rename","conversationId":"c7"},"future":true}"#,
        )
        .unwrap();
        assert_eq!(
            rename_state.active,
            Some(HistoryOverlay::Rename { conversation_id: "c7".into() })
        );
        let batch = HistoryOverlayState::restore(
            r#"{"active":{"kind":"confirmBatchDelete"}}"#,
        )
        .unwrap();
        assert_eq!(batch.active, Some(HistoryOverlay::ConfirmBatchDelete));
        assert!(batch.invariants_hold());
    }
}
