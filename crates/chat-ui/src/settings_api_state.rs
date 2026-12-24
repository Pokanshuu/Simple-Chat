//! Settings API profile connection-test / service-save feedback state owned by
//! Rust (the 28th stateful UI registry).
//!
//! `SettingsScreen` kept four Compose fields around API profile testing and
//! service-page saving:
//! - `testing` — an API "test connection" request is in flight;
//! - `testResult` — the last test message (only when the profile/endpoint still
//!   matches at completion);
//! - `profileError` — a profile mutation or test exception message;
//! - `savingService` — a service page (Search/Files/Image API) is auto-saving,
//!   which blocks Back/navigation while in flight.
//!
//! Rust owns these indicators and their transitions; the actual network call,
//! store mutation, profile-staleness checks, coroutine lifecycle, result string
//! formatting and all rendering stay with Compose / `ChatApi` / `SettingsStore`.
//!
//! Wire default:
//! `{"testing":false,"testResult":null,"profileError":null,"savingService":false}`.
//! Events (camelCase, internally tagged `type`):
//! - `beginTest` — `testing=true`, `testResult=null` (`profileError` kept, like
//!   the old handler);
//! - `finishTest { result?, error? }` — `testing=false`; a non-blank `result`
//!   sets `testResult`, a non-blank `error` sets `profileError`; omitted/null
//!   leaves the respective message as-is (so cancellation only clears the
//!   in-flight flag). Success and failure results are mutually independent,
//!   mirroring old `testResult = ...` / `profileError = ...` before `finally`;
//! - `failProfile { message }` — set `profileError` (blank clears it);
//! - `clearProfileError` / `clearTestResult` / `clearFeedback` (clears both
//!   messages, used by Back navigation and opening a profile);
//! - `setSaving { value }` — service auto-save indicator from `onSavingChange`;
//! - `reset` / `close` — defaults (idempotent; `close` keeps the handle usable
//!   until freed).
//! Restore ignores unknown fields, cleans blank messages to `null`, treats
//! blank input as defaults and rejects wrong types / non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct SettingsApiState {
    pub testing: bool,
    pub test_result: Option<String>,
    pub profile_error: Option<String>,
    pub saving_service: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum SettingsApiEvent {
    BeginTest,
    FinishTest {
        #[serde(default)]
        result: Option<String>,
        #[serde(default)]
        error: Option<String>,
    },
    FailProfile {
        message: String,
    },
    ClearProfileError,
    ClearTestResult,
    ClearFeedback,
    SetSaving {
        value: bool,
    },
    Reset,
    Close,
}

fn clean_message(message: Option<String>) -> Option<String> {
    message.filter(|message| !message.trim().is_empty())
}

impl SettingsApiState {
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

    pub fn apply(&self, event: &SettingsApiEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            SettingsApiEvent::BeginTest => {
                next.testing = true;
                next.test_result = None;
            }
            SettingsApiEvent::FinishTest { result, error } => {
                next.testing = false;
                if let Some(result) = clean_message(result.clone()) {
                    next.test_result = Some(result);
                }
                if let Some(error) = clean_message(error.clone()) {
                    next.profile_error = Some(error);
                }
            }
            SettingsApiEvent::FailProfile { message } => {
                next.profile_error = clean_message(Some(message.clone()));
            }
            SettingsApiEvent::ClearProfileError => next.profile_error = None,
            SettingsApiEvent::ClearTestResult => next.test_result = None,
            SettingsApiEvent::ClearFeedback => {
                next.test_result = None;
                next.profile_error = None;
            }
            SettingsApiEvent::SetSaving { value } => next.saving_service = *value,
            SettingsApiEvent::Reset | SettingsApiEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: SettingsApiEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.test_result = clean_message(self.test_result);
        self.profile_error = clean_message(self.profile_error);
        self
    }

    /// All combinations are legal; kept for parity with other registries.
    pub fn invariants_hold(&self) -> bool {
        self.test_result
            .as_ref()
            .is_none_or(|message| !message.trim().is_empty())
            && self
                .profile_error
                .as_ref()
                .is_none_or(|message| !message.trim().is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"testing":false,"testResult":null,"profileError":null,"savingService":false}"#;

    fn apply(state: &SettingsApiState, value: serde_json::Value) -> SettingsApiState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_begin_test_wire() {
        let state = SettingsApiState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let testing = apply(&state, json!({"type":"beginTest"}));
        assert_eq!(
            testing.to_json().unwrap(),
            r#"{"testing":true,"testResult":null,"profileError":null,"savingService":false}"#
        );
        assert!(testing.testing);
        // Repeated begin keeps the in-flight flag and drops any stale test result,
        // but keeps a pre-existing profile error like the old handler.
        let with_error = apply(&state, json!({"type":"failProfile","message":"bad key"}));
        let restarted = apply(&with_error, json!({"type":"beginTest"}));
        assert!(restarted.testing);
        assert_eq!(restarted.test_result, None);
        assert_eq!(restarted.profile_error.as_deref(), Some("bad key"));
    }

    #[test]
    fn finish_test_success_sets_result_and_clears_testing() {
        let testing = apply(&SettingsApiState::default(), json!({"type":"beginTest"}));
        let finished = apply(
            &testing,
            json!({"type":"finishTest","result":"Connected · 12 models","error":null}),
        );
        assert_eq!(
            finished.to_json().unwrap(),
            r#"{"testing":false,"testResult":"Connected · 12 models","profileError":null,"savingService":false}"#
        );
        // A second finish without result keeps the previous result (old finally
        // only cleared `testing`).
        let noop = apply(&finished, json!({"type":"finishTest"}));
        assert_eq!(noop, finished);
        // A later begin clears the stale result again.
        let again = apply(&finished, json!({"type":"beginTest"}));
        assert!(again.testing && again.test_result.is_none());
    }

    #[test]
    fn finish_test_failure_sets_profile_error_without_result() {
        let testing = apply(&SettingsApiState::default(), json!({"type":"beginTest"}));
        let failed = apply(
            &testing,
            json!({"type":"finishTest","error":"HTTP 401"}),
        );
        assert_eq!(
            failed.to_json().unwrap(),
            r#"{"testing":false,"testResult":null,"profileError":"HTTP 401","savingService":false}"#
        );
        assert!(!failed.testing);
        assert_eq!(failed.test_result, None);
        assert_eq!(failed.profile_error.as_deref(), Some("HTTP 401"));
        // Error and result can both arrive (independent assignments before finally).
        let both = apply(
            &testing,
            json!({"type":"finishTest","result":"ok","error":"note"}),
        );
        assert_eq!(both.test_result.as_deref(), Some("ok"));
        assert_eq!(both.profile_error.as_deref(), Some("note"));
        assert!(!both.testing);
    }

    #[test]
    fn fail_profile_and_clear_events_behave_like_old_assignments() {
        let state = apply(&SettingsApiState::default(), json!({"type":"failProfile","message":"save failed"}));
        assert_eq!(
            state.to_json().unwrap(),
            r#"{"testing":false,"testResult":null,"profileError":"save failed","savingService":false}"#
        );
        // beginTest keeps profileError; clearing only the test result leaves it.
        let testing = apply(&state, json!({"type":"beginTest"}));
        let finished = apply(&testing, json!({"type":"finishTest","result":"ok"}));
        assert_eq!(finished.profile_error.as_deref(), Some("save failed"));
        assert_eq!(finished.test_result.as_deref(), Some("ok"));

        let only_result_cleared = apply(&finished, json!({"type":"clearTestResult"}));
        assert_eq!(only_result_cleared.test_result, None);
        assert_eq!(only_result_cleared.profile_error.as_deref(), Some("save failed"));
        let only_error_cleared = apply(&finished, json!({"type":"clearProfileError"}));
        assert_eq!(only_error_cleared.profile_error, None);
        assert_eq!(only_error_cleared.test_result.as_deref(), Some("ok"));

        let cleared = apply(&finished, json!({"type":"clearFeedback"}));
        assert_eq!(cleared.test_result, None);
        assert_eq!(cleared.profile_error, None);
        assert!(!cleared.testing && !cleared.saving_service);
        // Blank failProfile clears the message instead of storing empty text.
        let blank = apply(&state, json!({"type":"failProfile","message":"   "}));
        assert_eq!(blank.profile_error, None);
    }

    #[test]
    fn saving_service_flag_is_independent_and_reset_clears_everything() {
        let saving = apply(&SettingsApiState::default(), json!({"type":"setSaving","value":true}));
        assert!(saving.saving_service);
        assert!(!saving.testing);
        let with_feedback = apply(
            &apply(&saving, json!({"type":"beginTest"})),
            json!({"type":"finishTest","result":"ok"}),
        );
        assert!(with_feedback.saving_service && !with_feedback.testing);
        assert_eq!(with_feedback.test_result.as_deref(), Some("ok"));

        let stopped = apply(&with_feedback, json!({"type":"setSaving","value":false}));
        assert!(!stopped.saving_service);
        assert_eq!(stopped.test_result.as_deref(), Some("ok"));

        for kind in ["reset", "close"] {
            let cleared = apply(&with_feedback, json!({"type": kind}));
            assert_eq!(cleared, SettingsApiState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(
            &apply(&SettingsApiState::default(), json!({"type":"setSaving","value":true})),
            json!({"type":"beginTest"}),
        );
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"finishTest","result":7}"#,
            r#"{"type":"finishTest","error":false}"#,
            r#"{"type":"failProfile"}"#,
            r#"{"type":"failProfile","message":7}"#,
            r#"{"type":"setSaving"}"#,
            r#"{"type":"setSaving","value":"yes"}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; finishTest still clears testing.
        let finished = apply(&state, json!({"type":"finishTest","result":"ok","future":1}));
        assert!(!finished.testing && finished.saving_service);
        assert_eq!(finished.test_result.as_deref(), Some("ok"));
        let still_saving = apply(&finished, json!({"type":"setSaving","value":false,"future":1}));
        assert!(!still_saving.saving_service);
    }

    #[test]
    fn restore_cleans_blank_messages_and_rejects_bad_shapes() {
        assert_eq!(SettingsApiState::restore("  ").unwrap(), SettingsApiState::default());
        assert_eq!(SettingsApiState::restore("{}").unwrap(), SettingsApiState::default());
        assert_eq!(SettingsApiState::restore(DEFAULT_JSON).unwrap(), SettingsApiState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"testing":"yes"}"#,
            r#"{"testResult":7}"#,
            r#"{"profileError":[]}"#,
            r#"{"savingService":1}"#,
        ] {
            assert!(SettingsApiState::restore(bad).is_err(), "should reject {bad}");
        }
        let normalized = SettingsApiState::restore(
            r#"{"testing":true,"testResult":"   ","profileError":"  oops  ","savingService":true,"future":1}"#,
        )
        .unwrap();
        assert!(normalized.testing && normalized.saving_service);
        assert_eq!(normalized.test_result, None);
        assert_eq!(normalized.profile_error.as_deref(), Some("  oops  "));
        assert!(normalized.invariants_hold());

        let restored = SettingsApiState::restore(
            r#"{"testing":false,"testResult":"ok","profileError":"warn","savingService":false}"#,
        )
        .unwrap();
        assert_eq!(restored.test_result.as_deref(), Some("ok"));
        assert_eq!(restored.profile_error.as_deref(), Some("warn"));
    }
}
