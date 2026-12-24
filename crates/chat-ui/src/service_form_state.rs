//! Service API page workflow state owned by Rust (the 34th stateful UI registry).
//!
//! `ImageGenApiPage` and `ServiceApiForm` kept non-text workflow fields in
//! Compose while drafts/secret/paths stay text inputs:
//! - `testing` — image API "test connection" in flight;
//! - `testStatus` — image API test result (`message` + `failed` flag, reset
//!   when connection inputs change or a new test starts);
//! - `pickingModel` / `editingModel` — model picker dialog / manual model-id
//!   dialog (mutually exclusive; manual input can return to the picker);
//! - `editingKey` — API key text-input dialog;
//! - `error` — validation/save error message;
//! - `errorAttempt` — monotonic failure counter used to re-trigger scroll to
//!   the error note even when the same message repeats;
//! - `backInProgress` — auto-save on Back is running (guards double Back;
//!   cleared on failure/cancellation, kept on success until page finishes).
//!
//! Rust owns these flags/messages/transitions; the actual drafts, text input
//! state, store writes, network calls, formatted error strings and rendering
//! stay with Compose / `SettingsStore` / `ImageGenerationApi`.
//!
//! Wire default:
//! `{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}`;
//! `testStatus` is `{"message":"…","failed":false}` or null. Events:
//! `beginTest`, `finishTest{status?}`, `clearTestStatus`, `openModelPicker`,
//! `closeModelPicker`, `openManualModel`, `closeManualModelToPicker`,
//! `finishManualModel`, `openKeyEditor`, `closeKeyEditor`, `beginBack`,
//! `failBack{message}` (sets error, increments errorAttempt, clears
//! backInProgress), `cancelBack` (clears backInProgress only), `clearError`,
//! `reset`, `close`. Dialog states are mutually exclusive (edit-model >
//! pick-model > edit-key on conflicting restore); blank messages clear;
//! unknown fields are ignored; wrong types / non-object JSON are rejected.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TestStatus {
    pub message: String,
    pub failed: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ServiceFormState {
    pub testing: bool,
    pub test_status: Option<TestStatus>,
    pub picking_model: bool,
    pub editing_model: bool,
    pub editing_key: bool,
    pub error: Option<String>,
    pub error_attempt: u32,
    pub back_in_progress: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ServiceFormEvent {
    BeginTest,
    FinishTest {
        #[serde(default)]
        status: Option<TestStatus>,
    },
    ClearTestStatus,
    OpenModelPicker,
    CloseModelPicker,
    OpenManualModel,
    CloseManualModelToPicker,
    FinishManualModel,
    OpenKeyEditor,
    CloseKeyEditor,
    BeginBack,
    FailBack { message: String },
    CancelBack,
    ClearError,
    Reset,
    Close,
}

fn clean_message(message: Option<String>) -> Option<String> {
    message.filter(|message| !message.trim().is_empty())
}

fn clean_status(status: Option<TestStatus>) -> Option<TestStatus> {
    status.and_then(|status| {
        clean_message(Some(status.message)).map(|message| TestStatus {
            message,
            failed: status.failed,
        })
    })
}

impl ServiceFormState {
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

    pub fn apply(&self, event: &ServiceFormEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ServiceFormEvent::BeginTest => {
                next.testing = true;
                next.test_status = None;
            }
            ServiceFormEvent::FinishTest { status } => {
                next.testing = false;
                if let Some(status) = clean_status(status.clone()) {
                    next.test_status = Some(status);
                }
            }
            ServiceFormEvent::ClearTestStatus => next.test_status = None,
            ServiceFormEvent::OpenModelPicker => {
                next.picking_model = true;
                next.editing_model = false;
                next.editing_key = false;
            }
            ServiceFormEvent::CloseModelPicker => next.picking_model = false,
            ServiceFormEvent::OpenManualModel => {
                next.picking_model = false;
                next.editing_model = true;
                next.editing_key = false;
            }
            ServiceFormEvent::CloseManualModelToPicker => {
                next.editing_model = false;
                next.picking_model = true;
                next.editing_key = false;
            }
            ServiceFormEvent::FinishManualModel => next.editing_model = false,
            ServiceFormEvent::OpenKeyEditor => {
                next.editing_key = true;
                next.picking_model = false;
                next.editing_model = false;
            }
            ServiceFormEvent::CloseKeyEditor => next.editing_key = false,
            ServiceFormEvent::BeginBack => next.back_in_progress = true,
            ServiceFormEvent::FailBack { message } => {
                next.error = clean_message(Some(message.clone()));
                next.error_attempt = next.error_attempt.saturating_add(1);
                next.back_in_progress = false;
            }
            ServiceFormEvent::CancelBack => next.back_in_progress = false,
            ServiceFormEvent::ClearError => next.error = None,
            ServiceFormEvent::Reset | ServiceFormEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ServiceFormEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.error = clean_message(self.error);
        self.test_status = clean_status(self.test_status);
        if self.editing_model {
            self.picking_model = false;
            self.editing_key = false;
        } else if self.picking_model {
            self.editing_key = false;
        }
        if self.testing && self.test_status.is_some() {
            // A finished message cannot coexist with an in-flight test.
            self.testing = false;
        }
        self
    }

    pub fn invariants_hold(&self) -> bool {
        let dialogs_exclusive =
            [self.picking_model, self.editing_model, self.editing_key]
                .iter()
                .filter(|open| **open)
                .count()
                <= 1;
        let messages_clean = self
            .error
            .as_ref()
            .is_none_or(|message| !message.trim().is_empty())
            && self
                .test_status
                .as_ref()
                .is_none_or(|status| !status.message.trim().is_empty())
            && !(self.testing && self.test_status.is_some());
        dialogs_exclusive && messages_clean
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}"#;

    fn apply(state: &ServiceFormState, value: serde_json::Value) -> ServiceFormState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_test_lifecycle() {
        let state = ServiceFormState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let testing = apply(&state, json!({"type":"beginTest"}));
        assert_eq!(
            testing.to_json().unwrap(),
            r#"{"testing":true,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}"#
        );
        let ok = apply(
            &testing,
            json!({"type":"finishTest","status":{"message":"Connected · 3 models","failed":false}}),
        );
        assert_eq!(
            ok.test_status,
            Some(TestStatus { message: "Connected · 3 models".into(), failed: false })
        );
        assert!(!ok.testing);
        let failed = apply(
            &testing,
            json!({"type":"finishTest","status":{"message":"HTTP 401","failed":true}}),
        );
        assert!(failed.test_status.as_ref().unwrap().failed);
        assert!(!failed.testing);
        // Finish without status (cancellation) only clears testing; begin clears stale status.
        let cancelled = apply(&ok, json!({"type":"beginTest"})).clone();
        assert!(cancelled.testing && cancelled.test_status.is_none());
        let finished_plain = apply(&cancelled, json!({"type":"finishTest"}));
        assert!(!finished_plain.testing);
        assert_eq!(finished_plain.test_status, None);
        // Input change clears the old status; blank status message clears it.
        let cleared = apply(&ok, json!({"type":"clearTestStatus"}));
        assert_eq!(cleared.test_status, None);
        let blank = apply(
            &testing,
            json!({"type":"finishTest","status":{"message":"   ","failed":true}}),
        );
        assert_eq!(blank.test_status, None);
    }

    #[test]
    fn model_picker_manual_and_key_dialog_transitions_are_exclusive() {
        let state = ServiceFormState::default();
        let picking = apply(&state, json!({"type":"openModelPicker"}));
        assert!(picking.picking_model && !picking.editing_model && !picking.editing_key);
        let manual = apply(&picking, json!({"type":"openManualModel"}));
        assert!(manual.editing_model && !manual.picking_model && !manual.editing_key);
        assert_eq!(
            manual.to_json().unwrap(),
            r#"{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":true,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}"#
        );
        // Dismiss manual input returns to the picker.
        let back_to_picker = apply(&manual, json!({"type":"closeManualModelToPicker"}));
        assert!(back_to_picker.picking_model && !back_to_picker.editing_model);
        // Closing the picker leaves all dialogs closed.
        let closed = apply(&back_to_picker, json!({"type":"closeModelPicker"}));
        assert!(!closed.picking_model && !closed.editing_model && !closed.editing_key);
        // Confirming manual input closes it without reopening the picker.
        let confirmed = apply(&manual, json!({"type":"finishManualModel"}));
        assert!(!confirmed.editing_model && !confirmed.picking_model);
        // Key editor closes the model dialogs; finishing/close clears it.
        let key = apply(&manual, json!({"type":"openKeyEditor"}));
        assert!(key.editing_key && !key.editing_model && !key.picking_model);
        assert!(!apply(&key, json!({"type":"closeKeyEditor"})).editing_key);
        // Opening model picker while key editor is open closes the key editor.
        let key_then_model = apply(&key, json!({"type":"openModelPicker"}));
        assert!(key_then_model.picking_model && !key_then_model.editing_key);
    }

    #[test]
    fn back_save_progress_error_and_attempt_counter() {
        let state = ServiceFormState::default();
        let backing = apply(&state, json!({"type":"beginBack"}));
        assert!(backing.back_in_progress);
        let failed = apply(&backing, json!({"type":"failBack","message":"No API key"}));
        assert!(!failed.back_in_progress);
        assert_eq!(failed.error.as_deref(), Some("No API key"));
        assert_eq!(failed.error_attempt, 1);
        // A second failure with the same message still advances the attempt counter.
        let backing2 = apply(&failed, json!({"type":"beginBack"}));
        assert!(backing2.error.as_deref() == Some("No API key"));
        let failed2 = apply(&backing2, json!({"type":"failBack","message":"No API key"}));
        assert_eq!(failed2.error_attempt, 2);
        assert!(!failed2.back_in_progress);
        // Cancel only clears the in-progress flag and keeps error/attempt.
        let backing3 = apply(&failed2, json!({"type":"beginBack"}));
        let cancelled = apply(&backing3, json!({"type":"cancelBack"}));
        assert!(!cancelled.back_in_progress);
        assert_eq!(cancelled.error.as_deref(), Some("No API key"));
        assert_eq!(cancelled.error_attempt, 2);
        // clearError clears message but not the attempt counter.
        let cleared = apply(&cancelled, json!({"type":"clearError"}));
        assert_eq!(cleared.error, None);
        assert_eq!(cleared.error_attempt, 2);
        // Blank failure clears the message but still counts the attempt.
        let blank = apply(&backing, json!({"type":"failBack","message":"  "}));
        assert_eq!(blank.error, None);
        assert_eq!(blank.error_attempt, 1);
        // Repeated beginBack is idempotent; unrelated events keep backInProgress.
        assert_eq!(apply(&backing, json!({"type":"beginBack"})), backing);
        let with_status = apply(&backing, json!({"type":"beginTest"}));
        assert!(with_status.back_in_progress && with_status.testing);
    }

    #[test]
    fn reset_and_close_clear_all_workflow_state() {
        let dirty = apply(
            &apply(
                &apply(
                    &apply(
                        &apply(&ServiceFormState::default(), json!({"type":"beginTest"})),
                        json!({"type":"openKeyEditor"})),
                    json!({"type":"beginBack"})),
                json!({"type":"failBack","message":"boom"})),
            json!({"type":"finishTest","status":{"message":"connected","failed":false}}),
        );
        assert_eq!(dirty.error_attempt, 1);
        assert!(dirty.back_in_progress == false && dirty.testing == false);
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, ServiceFormState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&ServiceFormState::default(), json!({"type":"openManualModel"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"finishTest","status":7}"#,
            r#"{"type":"finishTest","status":{"message":7,"failed":false}}"#,
            r#"{"type":"finishTest","status":{"message":"x","failed":"no"}}"#,
            r#"{"type":"failBack"}"#,
            r#"{"type":"failBack","message":7}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let failed = apply(&state, json!({"type":"failBack","message":"bad","future":1}));
        assert_eq!(failed.error.as_deref(), Some("bad"));
        assert_eq!(failed.error_attempt, 1);
        assert!(failed.editing_model);
    }

    #[test]
    fn restore_cleans_conflicts_blanks_and_rejects_bad_shapes() {
        assert_eq!(ServiceFormState::restore("  ").unwrap(), ServiceFormState::default());
        assert_eq!(ServiceFormState::restore("{}").unwrap(), ServiceFormState::default());
        assert_eq!(ServiceFormState::restore(DEFAULT_JSON).unwrap(), ServiceFormState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"testing":"yes"}"#,
            r#"{"pickingModel":1}"#,
            r#"{"editingKey":"yes"}"#,
            r#"{"error":7}"#,
            r#"{"errorAttempt":-1}"#,
            r#"{"errorAttempt":"1"}"#,
            r#"{"backInProgress":"yes"}"#,
            r#"{"testStatus":{"message":"x","failed":"no"}}"#,
        ] {
            assert!(ServiceFormState::restore(bad).is_err(), "should reject {bad}");
        }
        // Conflicting dialogs: editingModel > pickingModel > editingKey.
        let conflict = ServiceFormState::restore(
            r#"{"pickingModel":true,"editingModel":true,"editingKey":true,"errorAttempt":2,"future":1}"#,
        )
        .unwrap();
        assert!(conflict.editing_model && !conflict.picking_model && !conflict.editing_key);
        assert_eq!(conflict.error_attempt, 2);
        let conflict2 = ServiceFormState::restore(
            r#"{"pickingModel":true,"editingModel":false,"editingKey":true}"#,
        )
        .unwrap();
        assert!(conflict2.picking_model && !conflict2.editing_key);
        // Testing + finished status conflict: status kept, testing cleared.
        let conflict3 = ServiceFormState::restore(
            r#"{"testing":true,"testStatus":{"message":"ok","failed":false}}"#,
        )
        .unwrap();
        assert!(!conflict3.testing);
        assert_eq!(conflict3.test_status.as_ref().unwrap().message, "ok");
        // Blanks clean; attempt counter preserved.
        let cleaned = ServiceFormState::restore(
            r#"{"testing":false,"error":"   ","errorAttempt":3,"testStatus":{"message":"  ","failed":true}}"#,
        )
        .unwrap();
        assert_eq!(cleaned.error, None);
        assert_eq!(cleaned.test_status, None);
        assert_eq!(cleaned.error_attempt, 3);
        let status = ServiceFormState::restore(
            r#"{"testing":false,"testStatus":{"message":"Failed","failed":true}}"#,
        )
        .unwrap();
        assert!(status.test_status.unwrap().failed);
    }
}
