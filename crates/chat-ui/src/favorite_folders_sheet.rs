//! Favorites folder-sheet internal UI state (the 21st stateful UI registry).
//!
//! `FavoriteFoldersSheet` kept six Compose fields while the panel is open:
//!
//! - `checked: Set<String>` — provisional folder selection, seeded from the
//!   caller's `selected` list, toggled by rows, applied on confirm;
//! - `creating: Boolean` — inline "new folder" name dialog;
//! - `renameTarget: FavoriteFolderEntity?` — rename dialog target;
//! - `deleteTarget: FavoriteFolderEntity?` — delete-folder confirm target;
//! - `error: Boolean` — last create/rename failure shown inside the panel;
//! - `closing: Boolean` — exit animation/close latch (`closeThen` must run
//!   once; Simple calls its action immediately, Liquid after the fold).
//!
//! Only ids / flags are state: Compose resolves folder entities from the live
//! `folders` list, owns the Liquid fold animation and Dialog window, runs
//! `onCreate`/`onRename`/`onDelete`/`onApply`/`onDismiss`, and keeps the
//! provisional selection as a list for apply. This module owns the small
//! state machine in Rust.
//!
//! Events (camelCase, internally tagged `type`):
//! - `setChecked { ids: [String] }` — replace selection with deduplicated,
//!   non-blank ids in first-seen order (seeding from caller `selected`).
//! - `toggle { id }` — toggle one non-blank id (ignored while `closing`).
//! - `openCreate` / `closeCreate`, `openRename { folderId }` / `closeRename`,
//!   `openDelete { folderId }` / `closeDelete` — open events ignore blank ids
//!   and are ignored while `closing`; close events always clear their target.
//! - `setNameError { value: Boolean }` — record last create/rename result.
//! - `beginClosing` — latch exit (idempotent); guards further opens/toggles.
//! - `reset` / `close` — all fields to defaults (`checked=[]`, flags false,
//!   targets none, closing false); idempotent, `close` keeps handle usable.
//!
//! Default wire:
//! `{"checked":[],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}`.
//! Restore drops blank ids, deduplicates `checked` in order, ignores unknown
//! fields, treats blank input as defaults and rejects wrong types/non-object.
//! Invariants: checked ids are non-blank and unique; target ids are non-blank.

use serde::{Deserialize, Serialize};

/// Favorites folder-sheet local UI state.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct FavoriteFoldersSheetState {
    pub checked: Vec<String>,
    pub creating: bool,
    #[serde(rename = "renameTargetId")]
    pub rename_target_id: Option<String>,
    #[serde(rename = "deleteTargetId")]
    pub delete_target_id: Option<String>,
    pub name_error: bool,
    pub closing: bool,
}

/// One folder-sheet intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum FavoriteFoldersSheetEvent {
    /// Replace the provisional selection; blanks dropped, duplicates removed.
    SetChecked { ids: Vec<String> },
    /// Toggle one folder id in the provisional selection.
    Toggle {
        #[serde(default)]
        id: String,
    },
    OpenCreate,
    CloseCreate,
    OpenRename {
        #[serde(default, rename = "folderId")]
        folder_id: String,
    },
    CloseRename,
    OpenDelete {
        #[serde(default, rename = "folderId")]
        folder_id: String,
    },
    CloseDelete,
    SetNameError { value: bool },
    BeginClosing,
    Reset,
    Close,
}

fn clean_id(id: &str) -> Option<String> {
    if id.trim().is_empty() {
        None
    } else {
        Some(id.to_string())
    }
}

fn clean_ids(ids: Vec<String>) -> Vec<String> {
    let mut unique = Vec::new();
    for id in ids {
        if !id.trim().is_empty() && !unique.contains(&id) {
            unique.push(id);
        }
    }
    unique
}

impl FavoriteFoldersSheetState {
    /// Parses a saved snapshot / seed JSON; blank input restores defaults.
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
    pub fn apply(&self, event: &FavoriteFoldersSheetEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            FavoriteFoldersSheetEvent::SetChecked { ids } => {
                next.checked = clean_ids(ids.clone());
            }
            FavoriteFoldersSheetEvent::Toggle { id } => {
                if !next.closing {
                    if let Some(id) = clean_id(id) {
                        if let Some(position) = next.checked.iter().position(|checked| checked == &id) {
                            next.checked.remove(position);
                        } else {
                            next.checked.push(id);
                        }
                    }
                }
            }
            FavoriteFoldersSheetEvent::OpenCreate => {
                if !next.closing {
                    next.creating = true;
                }
            }
            FavoriteFoldersSheetEvent::CloseCreate => next.creating = false,
            FavoriteFoldersSheetEvent::OpenRename { folder_id } => {
                if !next.closing {
                    if let Some(id) = clean_id(folder_id) {
                        next.rename_target_id = Some(id);
                    }
                }
            }
            FavoriteFoldersSheetEvent::CloseRename => next.rename_target_id = None,
            FavoriteFoldersSheetEvent::OpenDelete { folder_id } => {
                if !next.closing {
                    if let Some(id) = clean_id(folder_id) {
                        next.delete_target_id = Some(id);
                    }
                }
            }
            FavoriteFoldersSheetEvent::CloseDelete => next.delete_target_id = None,
            FavoriteFoldersSheetEvent::SetNameError { value } => next.name_error = *value,
            FavoriteFoldersSheetEvent::BeginClosing => next.closing = true,
            FavoriteFoldersSheetEvent::Reset | FavoriteFoldersSheetEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it; malformed events return `Err`
    /// and leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: FavoriteFoldersSheetEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.checked = clean_ids(self.checked);
        self.rename_target_id = self.rename_target_id.and_then(|id| clean_id(&id));
        self.delete_target_id = self.delete_target_id.and_then(|id| clean_id(&id));
        self
    }

    /// Invariants: checked ids are non-blank and unique; targets non-blank.
    pub fn invariants_hold(&self) -> bool {
        let checked_ok = self.checked.iter().all(|id| !id.trim().is_empty())
            && self.checked.iter().enumerate().all(|(i, id)| !self.checked[..i].contains(id));
        let targets_ok = [&self.rename_target_id, &self.delete_target_id]
            .into_iter()
            .all(|id| id.as_ref().is_none_or(|id| !id.trim().is_empty()));
        checked_ok && targets_ok
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"checked":[],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}"#;

    fn event(value: serde_json::Value) -> FavoriteFoldersSheetEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn apply(state: &FavoriteFoldersSheetState, value: serde_json::Value) -> FavoriteFoldersSheetState {
        state.apply(&event(value))
    }

    #[test]
    fn default_wire_and_seed_json_round_trip() {
        let state = FavoriteFoldersSheetState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let seeded = FavoriteFoldersSheetState::restore(r#"{"checked":["a","b"]}"#).unwrap();
        assert_eq!(seeded.checked, vec!["a", "b"]);
        assert!(!seeded.creating && !seeded.closing && !seeded.name_error);
        assert_eq!(seeded.rename_target_id, None);
        assert!(seeded.invariants_hold());
        assert_eq!(
            seeded.to_json().unwrap(),
            r#"{"checked":["a","b"],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}"#
        );
    }

    #[test]
    fn set_checked_dedups_preserves_order_and_drops_blank_ids() {
        let state = FavoriteFoldersSheetState::default();
        let seeded = apply(
            &state,
            json!({"type":"setChecked","ids":["b","a","b","  ","","c","a"]}),
        );
        assert_eq!(seeded.checked, vec!["b", "a", "c"]);
        assert!(seeded.invariants_hold());
        let cleared = apply(&seeded, json!({"type":"setChecked","ids":[]}));
        assert!(cleared.checked.is_empty());
    }

    #[test]
    fn toggle_adds_removes_and_ignores_blank_ids() {
        let state = apply(&FavoriteFoldersSheetState::default(), json!({"type":"setChecked","ids":["a"]}));
        let added = apply(&state, json!({"type":"toggle","id":"b"}));
        assert_eq!(added.checked, vec!["a", "b"]);
        let removed = apply(&added, json!({"type":"toggle","id":"a"}));
        assert_eq!(removed.checked, vec!["b"]);
        assert_eq!(apply(&removed, json!({"type":"toggle","id":"  "})), removed);
        assert_eq!(apply(&removed, json!({"type":"toggle"})), removed);
        let empty_id = apply(&removed, json!({"type":"toggle","id":""}));
        assert_eq!(empty_id, removed);
    }

    #[test]
    fn create_rename_delete_targets_open_close_and_ignore_blanks() {
        let state = FavoriteFoldersSheetState::default();
        let creating = apply(&state, json!({"type":"openCreate"}));
        assert!(creating.creating);
        assert_eq!(apply(&creating, json!({"type":"openCreate"})), creating);
        assert!(!apply(&creating, json!({"type":"closeCreate"})).creating);

        let renaming = apply(&state, json!({"type":"openRename","folderId":"f1"}));
        assert_eq!(renaming.rename_target_id.as_deref(), Some("f1"));
        let renamed_next = apply(&renaming, json!({"type":"openRename","folderId":"f2"}));
        assert_eq!(renamed_next.rename_target_id.as_deref(), Some("f2"));
        assert_eq!(apply(&renamed_next, json!({"type":"openRename","folderId":"  "})), renamed_next);
        assert_eq!(apply(&renamed_next, json!({"type":"closeRename"})).rename_target_id, None);

        let deleting = apply(&renamed_next, json!({"type":"openDelete","folderId":"f3"}));
        assert_eq!(deleting.delete_target_id.as_deref(), Some("f3"));
        assert_eq!(deleting.rename_target_id.as_deref(), Some("f2"));
        assert_eq!(apply(&deleting, json!({"type":"openDelete","folderId":""})), deleting);
        let closed = apply(&deleting, json!({"type":"closeDelete"}));
        assert_eq!(closed.delete_target_id, None);
        assert_eq!(closed.rename_target_id.as_deref(), Some("f2"));
    }

    #[test]
    fn name_error_is_independent_and_cleared_only_by_explicit_false_or_reset() {
        let state = apply(&FavoriteFoldersSheetState::default(), json!({"type":"openCreate"}));
        let failed = apply(&state, json!({"type":"setNameError","value":true}));
        assert!(failed.name_error && failed.creating);
        let fixed = apply(&failed, json!({"type":"setNameError","value":false}));
        assert!(!fixed.name_error);
        assert!(fixed.creating);
    }

    #[test]
    fn closing_latch_guards_opens_and_toggles_but_clears_and_closes_still_work() {
        let state = apply(&FavoriteFoldersSheetState::default(), json!({"type":"setChecked","ids":["a"]}));
        let closing = apply(&state, json!({"type":"beginClosing"}));
        assert!(closing.closing);
        assert_eq!(apply(&closing, json!({"type":"beginClosing"})), closing);

        // Opens/toggles are ignored once closing started.
        assert_eq!(apply(&closing, json!({"type":"openCreate"})), closing);
        assert_eq!(apply(&closing, json!({"type":"openRename","folderId":"f1"})), closing);
        assert_eq!(apply(&closing, json!({"type":"openDelete","folderId":"f1"})), closing);
        assert_eq!(apply(&closing, json!({"type":"toggle","id":"b"})), closing);
        assert_eq!(apply(&closing, json!({"type":"setChecked","ids":["z"]})).checked, vec!["z"]);

        // Close events still clear an already-open target.
        let open = apply(&state, json!({"type":"openRename","folderId":"f1"}));
        let open_closing = apply(&open, json!({"type":"beginClosing"}));
        assert_eq!(apply(&open_closing, json!({"type":"closeRename"})).rename_target_id, None);
    }

    #[test]
    fn reset_and_close_forget_everything_idempotently() {
        let full = apply(
            &apply(
                &apply(
                    &apply(
                        &apply(&FavoriteFoldersSheetState::default(), json!({"type":"setChecked","ids":["a","b"]})),
                        json!({"type":"openCreate"}),
                    ),
                    json!({"type":"openRename","folderId":"f1"}),
                ),
                json!({"type":"openDelete","folderId":"f2"}),
            ),
            json!({"type":"setNameError","value":true}),
        );
        for kind in ["reset", "close"] {
            let cleared = apply(&full, json!({"type": kind}));
            assert_eq!(cleared, FavoriteFoldersSheetState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&FavoriteFoldersSheetState::default(), json!({"type":"setChecked","ids":["a"]}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"setChecked","ids":"a"}"#,
            r#"{"type":"setChecked","ids":["a",7]}"#,
            r#"{"type":"setNameError","value":"yes"}"#,
            r#"{"type":"openRename","folderId":7}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Missing optional ids are blank no-ops; unknown fields ignored.
        assert_eq!(state.apply_json(r#"{"type":"openRename"}"#).unwrap(), state);
        assert_eq!(state.apply_json(r#"{"type":"openDelete"}"#).unwrap(), state);
        assert_eq!(state.apply_json(r#"{"type":"toggle"}"#).unwrap(), state);
        let next = state.apply_json(r#"{"type":"openCreate","future":1}"#).unwrap();
        assert!(next.creating);
        assert_eq!(next.checked, vec!["a"]);
    }

    #[test]
    fn restore_normalizes_checked_and_targets_and_rejects_bad_shapes() {
        assert_eq!(FavoriteFoldersSheetState::restore("  ").unwrap(), FavoriteFoldersSheetState::default());
        assert!(FavoriteFoldersSheetState::restore("[]").is_err());
        assert!(FavoriteFoldersSheetState::restore("{bad").is_err());
        assert!(FavoriteFoldersSheetState::restore(r#"{"checked":"a"}"#).is_err());
        assert!(FavoriteFoldersSheetState::restore(r#"{"checked":[1]}"#).is_err());
        assert!(FavoriteFoldersSheetState::restore(r#"{"creating":1}"#).is_err());
        assert!(FavoriteFoldersSheetState::restore(r#"{"renameTargetId":5}"#).is_err());

        let restored = FavoriteFoldersSheetState::restore(
            r#"{"checked":["a"," ","a","b"],"creating":true,"renameTargetId":"  ","deleteTargetId":"f2","nameError":true,"closing":true,"future":1}"#,
        )
        .unwrap();
        assert_eq!(restored.checked, vec!["a", "b"]);
        assert!(restored.creating && restored.name_error && restored.closing);
        assert_eq!(restored.rename_target_id, None);
        assert_eq!(restored.delete_target_id.as_deref(), Some("f2"));
        assert!(restored.invariants_hold());
    }
}
