//! Onboarding async feedback owned by Rust (the 30th stateful UI registry).
//!
//! `OnboardingScreen` kept two Compose fields alongside the Rust-owned wizard
//! state (`chat_ui::onboarding`):
//! - `busy` — key verification / backup file reading / import is in flight
//!   (disables Back and wizard actions, shows verifying/reading state);
//! - `error` — local key-format validation message, rejected-key message or
//!   import error shown on the wizard.
//!
//! Rust owns these two flags/transitions; the actual network call, file
//! picker/staging, import progress flow, temporary `pendingFile` asset,
//! message strings and rendering stay with Compose / `ChatApi` /
//! `ChatRepository`.
//!
//! Wire default: `{"busy":false,"error":null}`. Events:
//! - `begin` — busy=true, error=null (start a verification/import attempt);
//! - `finish { error? }` — busy=false; a non-blank error sets `error`, an
//!   omitted/null error keeps the existing message (so cancellation/finally
//!   only clears busy, matching the old `finally { busy = false }`);
//! - `failLocal { message }` — set `error` without touching `busy` (key-format
//!   pre-check / synchronous failure; blank clears);
//! - `clearError` — clear the message (typing a key / going back);
//! - `cancel` — busy=false, keep any error (cancelling import-mode dialog);
//! - `reset` / `close` — defaults (idempotent; `close` keeps the handle usable
//!   until freed).
//! Restore ignores unknown fields, cleans blank messages to null, treats blank
//! input as defaults and rejects wrong types / non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct OnboardingFeedbackState {
    pub busy: bool,
    pub error: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum OnboardingFeedbackEvent {
    Begin,
    Finish {
        #[serde(default)]
        error: Option<String>,
    },
    FailLocal {
        message: String,
    },
    ClearError,
    Cancel,
    Reset,
    Close,
}

fn clean_message(message: Option<String>) -> Option<String> {
    message.filter(|message| !message.trim().is_empty())
}

impl OnboardingFeedbackState {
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

    pub fn apply(&self, event: &OnboardingFeedbackEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            OnboardingFeedbackEvent::Begin => {
                next.busy = true;
                next.error = None;
            }
            OnboardingFeedbackEvent::Finish { error } => {
                next.busy = false;
                if let Some(error) = clean_message(error.clone()) {
                    next.error = Some(error);
                }
            }
            OnboardingFeedbackEvent::FailLocal { message } => {
                next.error = clean_message(Some(message.clone()));
            }
            OnboardingFeedbackEvent::ClearError => next.error = None,
            OnboardingFeedbackEvent::Cancel => next.busy = false,
            OnboardingFeedbackEvent::Reset | OnboardingFeedbackEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: OnboardingFeedbackEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.error = clean_message(self.error);
        self
    }

    pub fn invariants_hold(&self) -> bool {
        self.error
            .as_ref()
            .is_none_or(|message| !message.trim().is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"busy":false,"error":null}"#;

    fn apply(state: &OnboardingFeedbackState, value: serde_json::Value) -> OnboardingFeedbackState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_begin_finish_success_wire() {
        let state = OnboardingFeedbackState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let busy = apply(&state, json!({"type":"begin"}));
        assert_eq!(busy.to_json().unwrap(), r#"{"busy":true,"error":null}"#);
        let finished = apply(&busy, json!({"type":"finish","error":null}));
        assert_eq!(finished.to_json().unwrap(), DEFAULT_JSON);
        assert!(!finished.busy);
        assert_eq!(finished.error, None);
        // Finish without any error field keeps the existing null message.
        let finished_again = apply(&busy, json!({"type":"finish"}));
        assert_eq!(finished_again.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn finish_with_error_sets_message_after_busy_clears() {
        let busy = apply(&OnboardingFeedbackState::default(), json!({"type":"begin"}));
        let rejected = apply(&busy, json!({"type":"finish","error":"Key was rejected"}));
        assert_eq!(
            rejected.to_json().unwrap(),
            r#"{"busy":false,"error":"Key was rejected"}"#
        );
        // A later attempt clears the previous message through begin.
        let retry = apply(&rejected, json!({"type":"begin"}));
        assert_eq!(retry.to_json().unwrap(), r#"{"busy":true,"error":null}"#);
        // Finish without an error keeps whatever error was already there.
        let kept = apply(
            &apply(&OnboardingFeedbackState::default(), json!({"type":"failLocal","message":"format"})),
            json!({"type":"finish"}),
        );
        assert_eq!(kept.to_json().unwrap(), r#"{"busy":false,"error":"format"}"#);
        // Blank finish error does not overwrite an existing message.
        let blank = apply(&busy, json!({"type":"finish","error":"   "}));
        assert_eq!(blank.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn fail_local_and_clear_error_leave_busy_untouched() {
        let idle = OnboardingFeedbackState::default();
        let invalid = apply(&idle, json!({"type":"failLocal","message":"invalid key format"}));
        assert_eq!(
            invalid.to_json().unwrap(),
            r#"{"busy":false,"error":"invalid key format"}"#
        );
        assert!(!invalid.busy);
        let cleared = apply(&invalid, json!({"type":"clearError"}));
        assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&cleared, json!({"type":"clearError"})), cleared);

        // failLocal while busy keeps busy=true.
        let busy = apply(&idle, json!({"type":"begin"}));
        let busy_error = apply(&busy, json!({"type":"failLocal","message":"read failed"}));
        assert!(busy_error.busy);
        assert_eq!(busy_error.error.as_deref(), Some("read failed"));
        // Blank failLocal clears the message but leaves busy as-is.
        let blank = apply(&busy_error, json!({"type":"failLocal","message":"  "}));
        assert!(blank.busy);
        assert_eq!(blank.error, None);
    }

    #[test]
    fn cancel_clears_busy_but_keeps_error() {
        let busy_error = apply(
            &apply(&OnboardingFeedbackState::default(), json!({"type":"begin"})),
            json!({"type":"failLocal","message":"import failed"}),
        );
        let cancelled = apply(&busy_error, json!({"type":"cancel"}));
        assert!(!cancelled.busy);
        assert_eq!(cancelled.error.as_deref(), Some("import failed"));
        assert_eq!(
            cancelled.to_json().unwrap(),
            r#"{"busy":false,"error":"import failed"}"#
        );
        let idle_cancel = apply(&OnboardingFeedbackState::default(), json!({"type":"cancel"}));
        assert_eq!(idle_cancel.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn reset_and_close_clear_everything_idempotently() {
        let dirty = apply(
            &apply(&OnboardingFeedbackState::default(), json!({"type":"begin"})),
            json!({"type":"failLocal","message":"boom"}),
        );
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, OnboardingFeedbackState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&OnboardingFeedbackState::default(), json!({"type":"begin"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"finish","error":7}"#,
            r#"{"type":"finish","error":false}"#,
            r#"{"type":"failLocal"}"#,
            r#"{"type":"failLocal","message":7}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let finished = apply(&state, json!({"type":"finish","error":"rejected","future":1}));
        assert!(!finished.busy);
        assert_eq!(finished.error.as_deref(), Some("rejected"));
        let began = apply(&finished, json!({"type":"begin","future":1}));
        assert!(began.busy && began.error.is_none());
    }

    #[test]
    fn restore_cleans_blank_messages_and_rejects_bad_shapes() {
        assert_eq!(OnboardingFeedbackState::restore("  ").unwrap(), OnboardingFeedbackState::default());
        assert_eq!(OnboardingFeedbackState::restore("{}").unwrap(), OnboardingFeedbackState::default());
        assert_eq!(OnboardingFeedbackState::restore(DEFAULT_JSON).unwrap(), OnboardingFeedbackState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"busy":"yes"}"#,
            r#"{"error":7}"#,
            r#"{"error":[]}"#,
        ] {
            assert!(OnboardingFeedbackState::restore(bad).is_err(), "should reject {bad}");
        }
        let cleaned = OnboardingFeedbackState::restore(
            r#"{"busy":true,"error":"   ","future":1}"#,
        )
        .unwrap();
        assert!(cleaned.busy);
        assert_eq!(cleaned.error, None);
        assert!(cleaned.invariants_hold());

        let restored = OnboardingFeedbackState::restore(
            r#"{"busy":false,"error":"Key rejected"}"#,
        )
        .unwrap();
        assert_eq!(restored.to_json().unwrap(), r#"{"busy":false,"error":"Key rejected"}"#);
    }
}
