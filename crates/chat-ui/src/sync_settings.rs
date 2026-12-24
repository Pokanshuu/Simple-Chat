//! WebDAV sync settings page sheet targets owned by Rust (the 26th stateful UI registry).
//!
//! `SyncSettingsPage` had two local Compose fields:
//! - `editing: SyncField?` — which account field's text-input dialog is open
//!   (server URL / username / password / root directory);
//! - `confirmClear: Boolean` — the logout ("clear sync account") confirmation
//!   dialog is open.
//!
//! Rust owns both targets; the actual field values, password handling,
//! coordinator status, field text input and dialogs stay with Compose /
//! `SyncCoordinator` / `SettingsStore`. The two dialogs never overlap: opening
//! one closes the other, and restore of a conflicting snapshot keeps only the
//! clear-confirmation target.
//!
//! Wire default: `{"editing":null,"confirmClear":false}`; editing wire values:
//! `server`, `username`, `password`, `root`. Events:
//! `editField{field}`, `closeField`, `requestClear`, `dismissClear`, `reset`,
//! `close` (`reset`/`close` clear both; `close` is idempotent and keeps the
//! handle usable until freed). Unknown fields are ignored; blank input restores
//! defaults; wrong types / unknown fields / non-object JSON are rejected.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum SyncField {
    Server,
    Username,
    Password,
    Root,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct SyncSettingsState {
    pub editing: Option<SyncField>,
    pub confirm_clear: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum SyncSettingsEvent {
    EditField { field: SyncField },
    CloseField,
    RequestClear,
    DismissClear,
    Reset,
    Close,
}

impl SyncSettingsState {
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

    pub fn apply(&self, event: &SyncSettingsEvent) -> Self {
        let next = match event {
            SyncSettingsEvent::EditField { field } => Self {
                editing: Some(*field),
                confirm_clear: false,
            },
            SyncSettingsEvent::CloseField => Self {
                editing: None,
                confirm_clear: self.confirm_clear,
            },
            SyncSettingsEvent::RequestClear => Self {
                editing: None,
                confirm_clear: true,
            },
            SyncSettingsEvent::DismissClear => Self {
                editing: self.editing,
                confirm_clear: false,
            },
            SyncSettingsEvent::Reset | SyncSettingsEvent::Close => Self::default(),
        };
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: SyncSettingsEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        // The field editor and clear-confirmation are mutually exclusive.
        if self.confirm_clear {
            self.editing = None;
        }
        self
    }

    pub fn invariants_hold(&self) -> bool {
        self.editing.is_none() || !self.confirm_clear
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"editing":null,"confirmClear":false}"#;

    fn apply(state: &SyncSettingsState, value: serde_json::Value) -> SyncSettingsState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_each_editing_field_wire() {
        let state = SyncSettingsState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        for (field, json, wire) in [
            (SyncField::Server, r#"{"editing":"server","confirmClear":false}"#, json!({"type":"editField","field":"server"})),
            (SyncField::Username, r#"{"editing":"username","confirmClear":false}"#, json!({"type":"editField","field":"username"})),
            (SyncField::Password, r#"{"editing":"password","confirmClear":false}"#, json!({"type":"editField","field":"password"})),
            (SyncField::Root, r#"{"editing":"root","confirmClear":false}"#, json!({"type":"editField","field":"root"})),
        ] {
            let opened = apply(&state, wire);
            assert_eq!(opened.to_json().unwrap(), json);
            assert_eq!(opened.editing, Some(field));
            assert_eq!(SyncSettingsState::restore(json).unwrap(), opened);
            let closed = apply(&opened, json!({"type":"closeField"}));
            assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        }
    }

    #[test]
    fn editing_fields_replace_each_other_and_clear_confirmation() {
        let server = apply(&SyncSettingsState::default(), json!({"type":"editField","field":"server"}));
        let password = apply(&server, json!({"type":"editField","field":"password"}));
        assert_eq!(password.editing, Some(SyncField::Password));
        assert!(!password.confirm_clear);
        let cleared = apply(&password, json!({"type":"closeField"}));
        assert_eq!(cleared.editing, None);
        // Repeated close is a no-op.
        assert_eq!(apply(&cleared, json!({"type":"closeField"})), cleared);
    }

    #[test]
    fn clear_confirmation_is_exclusive_with_field_editing() {
        let editing = apply(&SyncSettingsState::default(), json!({"type":"editField","field":"username"}));
        let confirm = apply(&editing, json!({"type":"requestClear"}));
        assert_eq!(confirm.to_json().unwrap(), r#"{"editing":null,"confirmClear":true}"#);
        assert!(confirm.confirm_clear);
        // Requesting clear again is idempotent; dismiss clears it.
        assert_eq!(apply(&confirm, json!({"type":"requestClear"})), confirm);
        let dismissed = apply(&confirm, json!({"type":"dismissClear"}));
        assert_eq!(dismissed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&dismissed, json!({"type":"dismissClear"})), dismissed);

        // Editing while confirmation is open closes the confirmation.
        let edit_while_confirm = apply(&confirm, json!({"type":"editField","field":"root"}));
        assert_eq!(edit_while_confirm.to_json().unwrap(), r#"{"editing":"root","confirmClear":false}"#);
        // Closing the field leaves confirmClear false.
        assert_eq!(apply(&edit_while_confirm, json!({"type":"closeField"})), SyncSettingsState::default());
    }

    #[test]
    fn reset_and_close_clear_both_targets_idempotently() {
        let confirm = apply(&SyncSettingsState::default(), json!({"type":"requestClear"}));
        for kind in ["reset", "close"] {
            let cleared = apply(&confirm, json!({"type": kind}));
            assert_eq!(cleared, SyncSettingsState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
        let editing = apply(&SyncSettingsState::default(), json!({"type":"editField","field":"password"}));
        for kind in ["reset", "close"] {
            assert_eq!(apply(&editing, json!({"type": kind})).to_json().unwrap(), DEFAULT_JSON);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&SyncSettingsState::default(), json!({"type":"editField","field":"server"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"editField"}"#,
            r#"{"type":"editField","field":"token"}"#,
            r#"{"type":"editField","field":7}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored.
        // (Unit events still ignore extra fields; closeField applies its normal effect.)
        assert_eq!(
            state.apply_json(r#"{"type":"closeField","field":true}"#).unwrap().to_json().unwrap(),
            DEFAULT_JSON
        );
        let closed = apply(&state, json!({"type":"closeField","future":1}));
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        let reopened = apply(&closed, json!({"type":"editField","field":"password","future":1}));
        assert_eq!(reopened.editing, Some(SyncField::Password));
    }

    #[test]
    fn restore_normalizes_conflicts_and_rejects_bad_shapes() {
        assert_eq!(SyncSettingsState::restore("  ").unwrap(), SyncSettingsState::default());
        assert_eq!(SyncSettingsState::restore("{}").unwrap(), SyncSettingsState::default());
        assert_eq!(SyncSettingsState::restore(DEFAULT_JSON).unwrap(), SyncSettingsState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"editing":"token"}"#,
            r#"{"editing":7}"#,
            r#"{"confirmClear":"yes"}"#,
        ] {
            assert!(SyncSettingsState::restore(bad).is_err(), "should reject {bad}");
        }
        // Conflicting snapshot: clear-confirmation wins, field editor dropped.
        let conflict = SyncSettingsState::restore(
            r#"{"editing":"password","confirmClear":true,"future":1}"#,
        )
        .unwrap();
        assert_eq!(
            conflict.to_json().unwrap(),
            r#"{"editing":null,"confirmClear":true}"#
        );
        assert!(conflict.invariants_hold());
        let editing = SyncSettingsState::restore(r#"{"editing":"root","confirmClear":false}"#).unwrap();
        assert_eq!(editing.editing, Some(SyncField::Root));
        assert!(!editing.confirm_clear);
    }
}
