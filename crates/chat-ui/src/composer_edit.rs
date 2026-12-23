//! Chat composer edit-session state (the 11th stateful UI registry).
//!
//! `ChatScreen` used to keep three pieces of Compose state for editing sent
//! messages and switching conversations mid-edit:
//! - `var editingMessage by remember { mutableStateOf<UiMessage?>(null) }`;
//! - `var inputBeforeEdit by remember { mutableStateOf("") }`;
//! - `val editingByConversation = remember { mutableStateMapOf<String,
//!   ComposerEditDraft>() }` (`target: UiMessage`, `text`, `previousDraft`).
//!
//! This module owns the edit-session identity and text snapshots in Rust:
//! - `active` is the edit session for the conversation currently owning the
//!   composer: which message is being edited, the editing text last parked /
//!   started, and the draft that was in the composer before editing began;
//! - `drafts` maps a composer key (a conversation id, or the empty key `""`
//!   used by the unsaved new conversation) to the edit session saved when the
//!   user switched away.
//!
//! What stays in Kotlin/Compose (rendering data and side effects, not UI state):
//! - the target `UiMessage` object itself; Rust stores only its message id.
//!   `ChatScreen` resolves the live target from `vm.messages` by id (the edit
//!   text, attachments and role remain Kotlin view data);
//! - the composer's `TextFieldState` buffer, attachments list, focus/IME and
//!   `vm.saveDraft` / `vm.loadDraft` calls. Rust records the edit text only at
//!   the explicit boundaries (`begin` / `park`); every keystroke stays in the
//!   Compose text field until the next begin/park;
//! - AI "edit and continue" dialog target (`aiEditTarget`), the composer nudge
//!   animation and all keyboard/toolbar side effects.
//!
//! Events (wire JSON is internally tagged with `type`, camelCase fields):
//! - `{"type":"begin","messageId":"m1","text":"edited body","currentInput":"draft"}`
//!   — old `beginUserEdit`: if no edit is active, remember `currentInput` as
//!   `previousDraft`; if an edit is already active keep its `previousDraft`
//!   (switching targets without cancelling does not replace the pre-edit
//!   draft). Set `active = {messageId, previousDraft, text}`. A blank
//!   `messageId` is ignored (state unchanged). `currentInput`/`text` default
//!   to empty when omitted.
//! - `{"type":"cancel"}` — old `cancelEdit`: clear `active` only. Saved
//!   per-conversation drafts are untouched; the caller reads the previous
//!   draft before dispatching and restores the composer text. Idempotent.
//! - `{"type":"park","key":"conv-a","text":"edited body as left"}` — old save
//!   of the previous conversation in the switch effect: if an edit is active,
//!   store it under `key` with the supplied current editing `text` and clear
//!   `active`; with no active edit, remove any stale draft stored for `key`.
//!   `key` may be empty (`""` = unsaved new conversation).
//! - `{"type":"resume","key":"conv-b"}` — old load of the next conversation:
//!   remove the draft stored for `key` and make it the active edit (or clear
//!   `active` when none exists). The caller reads `active.text` after the
//!   event to restore the composer buffer.
//! - `{"type":"close"}` — reset active edit and every saved draft; idempotent;
//!   does not release the native handle.
//!
//! Restore normalization: a missing/malformed snapshot starts from default at
//! the JNI boundary; `restore` accepts missing fields as defaults and drops
//! any session whose `messageId` is blank (draft entries with a blank message
//! id are removed; the map key itself may be empty). Non-blank ids and text
//! are kept verbatim, never trimmed. JSON field names: `active` (`messageId`,
//! `previousDraft`, `text`) and `drafts` (map of key → session); default wire
//! shape is `{"active":null,"drafts":{}}`.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// One edit session: target message id + pre-edit draft + editing text.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct EditSession {
    #[serde(rename = "messageId")]
    pub message_id: String,
    #[serde(rename = "previousDraft")]
    pub previous_draft: String,
    pub text: String,
}

impl EditSession {
    fn valid(&self) -> bool {
        !self.message_id.trim().is_empty()
    }
}

/// Everything `ChatScreen` keeps for editing sent messages, per composer key.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ComposerEditState {
    /// Session for the conversation that currently owns the composer, or
    /// `None` when no message is being edited.
    pub active: Option<EditSession>,
    /// Sessions parked when switching away from a conversation, keyed by
    /// composer key (`""` is the unsaved new conversation). Values always
    /// have a non-blank `messageId`; keys are kept verbatim.
    pub drafts: BTreeMap<String, EditSession>,
}

/// One composer-edit intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ComposerEditEvent {
    /// Start/retarget the active edit (old `beginUserEdit`).
    Begin {
        #[serde(rename = "messageId")]
        message_id: String,
        #[serde(default)]
        text: String,
        #[serde(default, rename = "currentInput")]
        current_input: String,
    },
    /// End the active edit (old `cancelEdit`): clear `active` only.
    Cancel,
    /// Save the active edit under a composer key when switching away (or
    /// remove a stale saved draft when no edit is active).
    Park {
        #[serde(default)]
        key: String,
        #[serde(default)]
        text: String,
    },
    /// Restore the draft saved under a composer key as the active edit.
    Resume {
        #[serde(default)]
        key: String,
    },
    /// Reset all state to defaults (does not release the handle).
    Close,
}

impl ComposerEditState {
    /// Parses a snapshot and repairs invariants (drops blank-message sessions).
    /// Blank input starts from defaults; a non-object JSON shape is an `Err`.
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
    pub fn apply(&self, event: &ComposerEditEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ComposerEditEvent::Begin {
                message_id,
                text,
                current_input,
            } => {
                if message_id.trim().is_empty() {
                    return next;
                }
                let previous_draft = next
                    .active
                    .as_ref()
                    .map(|active| active.previous_draft.clone())
                    .unwrap_or_else(|| current_input.clone());
                next.active = Some(EditSession {
                    message_id: message_id.clone(),
                    previous_draft,
                    text: text.clone(),
                });
            }
            ComposerEditEvent::Cancel => {
                next.active = None;
            }
            ComposerEditEvent::Park { key, text } => {
                if let Some(mut active) = next.active.take() {
                    active.text = text.clone();
                    next.drafts.insert(key.clone(), active);
                } else {
                    next.drafts.remove(key);
                }
            }
            ComposerEditEvent::Resume { key } => {
                next.active = next.drafts.remove(key);
            }
            ComposerEditEvent::Close => {
                return Self::default();
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it; malformed JSON is an `Err` and
    /// leaves the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ComposerEditEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        if self.active.as_ref().is_some_and(|session| !session.valid()) {
            self.active = None;
        }
        self.drafts.retain(|_, session| session.valid());
        self
    }

    /// Checks the only invariant: every present session has a non-blank
    /// message id. Keys may be empty; no cross-field invariants exist.
    pub fn invariants_hold(&self) -> bool {
        self.active.as_ref().map_or(true, EditSession::valid)
            && self.drafts.values().all(EditSession::valid)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"active":null,"drafts":{}}"#;

    fn event(value: serde_json::Value) -> ComposerEditEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn session(id: &str, previous: &str, text: &str) -> EditSession {
        EditSession {
            message_id: id.into(),
            previous_draft: previous.into(),
            text: text.into(),
        }
    }

    #[test]
    fn default_wire_shape_and_restore() {
        let state = ComposerEditState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());
        assert_eq!(ComposerEditState::restore(DEFAULT_JSON).unwrap(), state);
        assert_eq!(ComposerEditState::restore("  ").unwrap(), state);
        assert_eq!(ComposerEditState::restore("{}").unwrap(), state);
        // Wrong JSON shape is rejected instead of silently pretending default.
        assert!(ComposerEditState::restore("[]").is_err());
        assert!(ComposerEditState::restore("null").is_err());
        assert!(ComposerEditState::restore(r#"{"active":"x"}"#).is_err());
    }

    #[test]
    fn begin_remembers_current_input_only_when_no_edit_is_active() {
        let idle = ComposerEditState::default();
        let started = idle
            .apply(&event(json!({"type":"begin","messageId":"m1","text":"edited","currentInput":"my draft"})))
            ;
        assert_eq!(started.active, Some(session("m1", "my draft", "edited")));
        assert!(started.drafts.is_empty());
        assert_eq!(
            started.to_json().unwrap(),
            r#"{"active":{"messageId":"m1","previousDraft":"my draft","text":"edited"},"drafts":{}}"#
        );

        // Retargeting without cancelling keeps the original pre-edit draft
        // (old code only assigned inputBeforeEdit when editingMessage == null).
        let retargeted = started
            .apply(&event(json!({"type":"begin","messageId":"m2","text":"other","currentInput":"ignored"})));
        assert_eq!(retargeted.active, Some(session("m2", "my draft", "other")));
    }

    #[test]
    fn begin_with_blank_message_id_is_ignored() {
        let started = ComposerEditState::default()
            .apply(&event(json!({"type":"begin","messageId":"m1","text":"edited","currentInput":"draft"})));
        for blank in ["", "   ", "\t"] {
            let next = started.apply(&event(json!({"type":"begin","messageId":blank,"text":"x","currentInput":"y"})));
            assert_eq!(next, started);
        }
    }

    #[test]
    fn begin_defaults_missing_text_fields_and_keeps_ids_verbatim() {
        let started = ComposerEditState::default()
            .apply(&event(json!({"type":"begin","messageId":"  m 1  "})));
        assert_eq!(started.active, Some(session("  m 1  ", "", "")));
    }

    #[test]
    fn cancel_clears_only_the_active_edit() {
        let parked = ComposerEditState {
            active: Some(session("m1", "before", "edit text")),
            drafts: BTreeMap::from([("conv-b".to_string(), session("m2", "old", "saved"))]),
        };
        let cancelled = parked.apply(&ComposerEditEvent::Cancel);
        assert_eq!(cancelled.active, None);
        assert_eq!(cancelled.drafts, parked.drafts);
        assert_eq!(cancelled.apply(&ComposerEditEvent::Cancel), cancelled);
    }

    #[test]
    fn park_saves_active_text_and_clears_active() {
        let editing = ComposerEditState {
            active: Some(session("m1", "before", "stale")),
            drafts: BTreeMap::new(),
        };
        let parked = editing.apply(&event(json!({"type":"park","key":"conv-a","text":"typed while editing"})));
        assert_eq!(parked.active, None);
        assert_eq!(parked.drafts.get("conv-a"), Some(&session("m1", "before", "typed while editing")));

        // Parking again while no edit is active removes any stale draft.
        let cleared = parked.apply(&event(json!({"type":"park","key":"conv-a","text":"ignored"})));
        assert_eq!(cleared.active, None);
        assert!(cleared.drafts.is_empty());
    }

    #[test]
    fn park_empty_key_supports_unsaved_new_conversation() {
        let editing = ComposerEditState {
            active: Some(session("m1", "before", "text")),
            drafts: BTreeMap::new(),
        };
        let parked = editing.apply(&event(json!({"type":"park","key":"","text":"new text"})));
        assert_eq!(parked.drafts.get(""), Some(&session("m1", "before", "new text")));
        assert_eq!(
            parked.to_json().unwrap(),
            r#"{"active":null,"drafts":{"":{"messageId":"m1","previousDraft":"before","text":"new text"}}}"#
        );
    }

    #[test]
    fn resume_moves_saved_draft_back_to_active_and_is_removed_from_drafts() {
        let parked = ComposerEditState {
            active: None,
            drafts: BTreeMap::from([
                ("conv-a".to_string(), session("m1", "before-a", "edit-a")),
                ("conv-b".to_string(), session("m2", "before-b", "edit-b")),
            ]),
        };
        let resumed = parked.apply(&event(json!({"type":"resume","key":"conv-a"})));
        assert_eq!(resumed.active, Some(session("m1", "before-a", "edit-a")));
        assert_eq!(resumed.drafts.len(), 1);
        assert_eq!(resumed.drafts.get("conv-b"), Some(&session("m2", "before-b", "edit-b")));

        // Resuming a key without a saved draft clears the active edit.
        let none = resumed.apply(&event(json!({"type":"resume","key":"conv-c"})));
        assert_eq!(none.active, None);
        assert_eq!(none.drafts, resumed.drafts);
    }

    #[test]
    fn switch_round_trip_keeps_each_conversations_editing_text_and_previous_draft() {
        // Edit A, switch to B (no edit), switch back to A, then cancel A.
        let state = ComposerEditState::default()
            .apply(&event(json!({"type":"begin","messageId":"mA","text":"A edited","currentInput":"A draft"})))
            .apply(&event(json!({"type":"park","key":"conv-a","text":"A edited more"})))
            .apply(&event(json!({"type":"resume","key":"conv-b"})));
        assert_eq!(state.active, None);
        let state = state
            .apply(&event(json!({"type":"park","key":"conv-b","text":"B draft"})));
        assert_eq!(state.drafts.get("conv-a"), Some(&session("mA", "A draft", "A edited more")));
        assert!(!state.drafts.contains_key("conv-b"));
        let state = state.apply(&event(json!({"type":"resume","key":"conv-a"})));
        let active = state.active.clone().unwrap();
        assert_eq!(active.text, "A edited more");
        assert_eq!(active.previous_draft, "A draft");
        let cancelled = state.apply(&ComposerEditEvent::Cancel);
        assert_eq!(cancelled.active, None);
    }

    #[test]
    fn close_resets_everything_and_is_idempotent() {
        let state = ComposerEditState {
            active: Some(session("m1", "before", "text")),
            drafts: BTreeMap::from([("conv".to_string(), session("m2", "p", "t"))]),
        };
        let closed = state.apply(&ComposerEditEvent::Close);
        assert_eq!(closed, ComposerEditState::default());
        assert_eq!(closed.apply(&ComposerEditEvent::Close), closed);
    }

    #[test]
    fn restore_normalizes_blank_message_ids_but_keeps_text_and_keys_verbatim() {
        let restored = ComposerEditState::restore(
            r#"{
                "active":{"messageId":"  ","previousDraft":"p","text":"t"},
                "drafts":{
                    "conv-a":{"messageId":"m1","previousDraft":"  keep  ","text":"  typed  "},
                    "conv-b":{"messageId":"   ","previousDraft":"x","text":"y"}
                },
                "futureField":123
            }"#,
        )
        .unwrap();
        assert_eq!(restored.active, None);
        assert_eq!(restored.drafts.len(), 1);
        assert_eq!(restored.drafts.get("conv-a"), Some(&session("m1", "  keep  ", "  typed  ")));
        assert!(restored.invariants_hold());
        // Missing fields inside a draft default to empty and drop the blank session.
        let partial = ComposerEditState::restore(r#"{"drafts":{"conv":{"messageId":"m1"}}}"#).unwrap();
        assert_eq!(partial.drafts.get("conv"), Some(&session("m1", "", "")));
    }

    #[test]
    fn malformed_events_are_rejected_and_leave_state_untouched() {
        let state = ComposerEditState {
            active: Some(session("m1", "before", "text")),
            drafts: BTreeMap::from([("conv".to_string(), session("m2", "p", "t"))]),
        };
        for bad in [
            "",
            "not json",
            "{}",
            r#"{"type":"unknown"}"#,
            r#"{"type":"begin","text":"missing id"}"#,
            r#"{"type":"park","key":123}"#,
            r#"{"type":"resume","key":null}"#,
            r#"{"type":"begin","messageId":"m1","text":7}"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // A valid event parses from the same snapshot.
        let next = state
            .apply_json(r#"{"type":"cancel"}"#)
            .expect("valid cancel event");
        assert_eq!(next.active, None);
        assert_eq!(next.drafts, state.drafts);
    }
}
