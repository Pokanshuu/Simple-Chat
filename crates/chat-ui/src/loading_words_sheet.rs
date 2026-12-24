//! Loading-words sheet targets owned by Rust (the 29th stateful UI registry).
//!
//! `LoadingWordsPage` kept two `rememberSaveable` `String?` fields:
//! - `editing` — the text-input dialog target: `null` closed, `""` add mode,
//!   a non-empty word the original being edited;
//! - `deleting` — the delete-confirmation target word (`null` closed).
//!
//! Rust owns these dialog targets; the actual word list, normalization,
//! persistence callback, text input state, validation messages and dialog
//! rendering stay in Compose / `SettingsStore`. The two dialogs are mutually
//! exclusive: opening one closes the other. Restore of a conflicting snapshot
//! keeps the edit target and drops the delete target; a blank delete target is
//! dropped; a whitespace-only edit target normalizes to `""` (add mode), while
//! an empty edit target is meaningful and preserved.
//!
//! Wire default: `{"editingWord":null,"deletingWord":null}`. Events:
//! `editWord{word}` (empty = add mode), `deleteWord{word}`, `closeEdit`,
//! `closeDelete`, `reset`, `close` (`reset`/`close` clear both; `close` is
//! idempotent and keeps the handle usable until freed). Unknown fields are
//! ignored; blank input restores defaults; wrong types / non-object JSON are
//! rejected.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct LoadingWordsSheetState {
    pub editing_word: Option<String>,
    pub deleting_word: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum LoadingWordsSheetEvent {
    EditWord { word: String },
    DeleteWord { word: String },
    CloseEdit,
    CloseDelete,
    Reset,
    Close,
}

fn clean_delete_word(word: Option<String>) -> Option<String> {
    word.filter(|word| !word.trim().is_empty())
}

fn clean_edit_word(word: Option<String>) -> Option<String> {
    // Empty string is the meaningful "add a new word" target; only
    // whitespace-only corruption is collapsed to it.
    word.map(|word| if word.trim().is_empty() { String::new() } else { word })
}

impl LoadingWordsSheetState {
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

    pub fn apply(&self, event: &LoadingWordsSheetEvent) -> Self {
        let next = match event {
            LoadingWordsSheetEvent::EditWord { word } => Self {
                editing_word: Some(word.clone()),
                deleting_word: None,
            },
            LoadingWordsSheetEvent::DeleteWord { word } => Self {
                editing_word: None,
                deleting_word: Some(word.clone()),
            },
            LoadingWordsSheetEvent::CloseEdit => Self {
                editing_word: None,
                deleting_word: self.deleting_word.clone(),
            },
            LoadingWordsSheetEvent::CloseDelete => Self {
                editing_word: self.editing_word.clone(),
                deleting_word: None,
            },
            LoadingWordsSheetEvent::Reset | LoadingWordsSheetEvent::Close => return Self::default(),
        };
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: LoadingWordsSheetEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.editing_word = clean_edit_word(self.editing_word);
        self.deleting_word = clean_delete_word(self.deleting_word);
        // Dialogs are mutually exclusive; restoring a conflict keeps editing.
        if self.editing_word.is_some() {
            self.deleting_word = None;
        }
        self
    }

    pub fn invariants_hold(&self) -> bool {
        let not_both = self.editing_word.is_none() || self.deleting_word.is_none();
        let edit_valid = self
            .editing_word
            .as_ref()
            .is_none_or(|word| word.is_empty() || !word.trim().is_empty());
        let delete_valid = self
            .deleting_word
            .as_ref()
            .is_none_or(|word| !word.trim().is_empty());
        not_both && edit_valid && delete_valid
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"editingWord":null,"deletingWord":null}"#;

    fn apply(state: &LoadingWordsSheetState, value: serde_json::Value) -> LoadingWordsSheetState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_edit_targets_include_meaningful_empty_add_mode() {
        let state = LoadingWordsSheetState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let add = apply(&state, json!({"type":"editWord","word":""}));
        assert_eq!(add.editing_word.as_deref(), Some(""));
        assert_eq!(add.deleting_word, None);
        assert_eq!(
            add.to_json().unwrap(),
            r#"{"editingWord":"","deletingWord":null}"#
        );
        assert_eq!(LoadingWordsSheetState::restore(&add.to_json().unwrap()).unwrap(), add);

        let edit = apply(&state, json!({"type":"editWord","word":"Loading"}));
        assert_eq!(
            edit.to_json().unwrap(),
            r#"{"editingWord":"Loading","deletingWord":null}"#
        );
        assert_eq!(LoadingWordsSheetState::restore(&edit.to_json().unwrap()).unwrap(), edit);

        // Re-targeting replaces the editor target; closing clears it.
        let retarget = apply(&edit, json!({"type":"editWord","word":""}));
        assert_eq!(retarget.editing_word.as_deref(), Some(""));
        let closed = apply(&retarget, json!({"type":"closeEdit"}));
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&closed, json!({"type":"closeEdit"})), closed);
    }

    #[test]
    fn delete_target_requires_nonblank_word() {
        let state = apply(&LoadingWordsSheetState::default(), json!({"type":"deleteWord","word":"Thinking"}));
        assert_eq!(
            state.to_json().unwrap(),
            r#"{"editingWord":null,"deletingWord":"Thinking"}"#
        );
        assert_eq!(state.editing_word, None);
        assert_eq!(LoadingWordsSheetState::restore(&state.to_json().unwrap()).unwrap(), state);
        let closed = apply(&state, json!({"type":"closeDelete"}));
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&closed, json!({"type":"closeDelete"})), closed);
        // Blank delete targets are dropped by normalization.
        let blank = apply(&state, json!({"type":"deleteWord","word":"   "}));
        assert_eq!(blank.to_json().unwrap(), DEFAULT_JSON);
        // A whitespace-only edit target normalizes to add mode, not a word.
        let blank_edit = apply(&state, json!({"type":"editWord","word":"   "}));
        assert_eq!(
            blank_edit.to_json().unwrap(),
            r#"{"editingWord":"","deletingWord":null}"#
        );
    }

    #[test]
    fn edit_and_delete_dialogs_are_mutually_exclusive() {
        let editing = apply(&LoadingWordsSheetState::default(), json!({"type":"editWord","word":"Loading"}));
        let deleting = apply(&editing, json!({"type":"deleteWord","word":"Loading"}));
        assert_eq!(
            deleting.to_json().unwrap(),
            r#"{"editingWord":null,"deletingWord":"Loading"}"#
        );
        let editing_again = apply(&deleting, json!({"type":"editWord","word":""}));
        assert_eq!(
            editing_again.to_json().unwrap(),
            r#"{"editingWord":"","deletingWord":null}"#
        );
        // Closing the edit target leaves no stale delete target.
        assert_eq!(apply(&editing_again, json!({"type":"closeEdit"})).to_json().unwrap(), DEFAULT_JSON);
        // Closing delete while editing is a no-op.
        assert_eq!(apply(&editing_again, json!({"type":"closeDelete"})), editing_again);
    }

    #[test]
    fn reset_and_close_clear_both_targets_idempotently() {
        for state in [
            apply(&LoadingWordsSheetState::default(), json!({"type":"editWord","word":""})),
            apply(&LoadingWordsSheetState::default(), json!({"type":"deleteWord","word":"Loading"})),
        ] {
            for kind in ["reset", "close"] {
                let cleared = apply(&state, json!({"type": kind}));
                assert_eq!(cleared, LoadingWordsSheetState::default());
                assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
                assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
            }
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&LoadingWordsSheetState::default(), json!({"type":"editWord","word":"Loading"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"editWord"}"#,
            r#"{"type":"editWord","word":7}"#,
            r#"{"type":"deleteWord"}"#,
            r#"{"type":"deleteWord","word":false}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let closed = apply(&state, json!({"type":"closeEdit","future":1}));
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        let reopened = apply(&closed, json!({"type":"deleteWord","word":"Loading","future":1}));
        assert_eq!(reopened.deleting_word.as_deref(), Some("Loading"));
        let retargeted = apply(&state, json!({"type":"editWord","word":"New","future":1}));
        assert_eq!(retargeted.editing_word.as_deref(), Some("New"));
    }

    #[test]
    fn restore_normalizes_conflicts_and_rejects_bad_shapes() {
        assert_eq!(LoadingWordsSheetState::restore("  ").unwrap(), LoadingWordsSheetState::default());
        assert_eq!(LoadingWordsSheetState::restore("{}").unwrap(), LoadingWordsSheetState::default());
        assert_eq!(LoadingWordsSheetState::restore(DEFAULT_JSON).unwrap(), LoadingWordsSheetState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"editingWord":7}"#,
            r#"{"deletingWord":false}"#,
            r#"{"editingWord":[]}"#,
        ] {
            assert!(LoadingWordsSheetState::restore(bad).is_err(), "should reject {bad}");
        }
        // Conflict keeps the edit target; delete target dropped.
        let conflict = LoadingWordsSheetState::restore(
            r#"{"editingWord":"Loading","deletingWord":"Thinking","future":1}"#,
        )
        .unwrap();
        assert_eq!(
            conflict.to_json().unwrap(),
            r#"{"editingWord":"Loading","deletingWord":null}"#
        );
        assert!(conflict.invariants_hold());
        // Add-mode empty string survives restore; whitespace-only normalizes to it.
        for raw in [
            r#"{"editingWord":"","deletingWord":null}"#,
            r#"{"editingWord":"   ","deletingWord":null}"#,
        ] {
            let add = LoadingWordsSheetState::restore(raw).unwrap();
            assert_eq!(add.editing_word.as_deref(), Some(""));
            assert!(add.invariants_hold());
        }
        // Blank delete target drops to closed; nonblank preserved.
        let blank_delete = LoadingWordsSheetState::restore(
            r#"{"editingWord":null,"deletingWord":"  "}"#,
        )
        .unwrap();
        assert_eq!(blank_delete.to_json().unwrap(), DEFAULT_JSON);
        let delete = LoadingWordsSheetState::restore(
            r#"{"editingWord":null,"deletingWord":"Thinking"}"#,
        )
        .unwrap();
        assert_eq!(delete.deleting_word.as_deref(), Some("Thinking"));
    }
}
