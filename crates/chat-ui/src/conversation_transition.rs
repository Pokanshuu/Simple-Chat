//! Conversation-switch transition state (the 23rd stateful UI registry).
//!
//! `ChatScreen` kept four Compose fields around the conversation dissolve /
//! spinner flow:
//!
//! - `previousConversationId: String?` — whether a conversation id had been
//!   observed before (drives "from another conversation" spinner eligibility);
//! - `switchingConversation: Boolean` — the switch effect owns the list while
//!   it replaces content; follow loops and the new-message jump must yield;
//! - `loadingConversation: Boolean` — a switch from another conversation is in
//!   progress (spinner candidate);
//! - `showLoading: Boolean` — the spinner actually visible after
//!   `SpinnerDelayMs` (fast switches never flash it).
//!
//! This module owns those flags/previous-id in Rust; Compose still runs the
//! dissolve `Animatable`, measures/scrolls the list, decides the spinner
//! delay and renders the spinner. Follow loops must read [switching] live.
//!
//! Events (camelCase, internally tagged `type`):
//! - `beginConversationChange { conversationId? }` — the effect starts for a
//!   new id: computes `fromAnother = previous.is_some()` **before** storing the
//!   new previous id. For a non-null id: `switching=true`, `loading=fromAnother`
//!   (the spinner hides later through the delay effect / finish). For a null
//!   id: `switching=false`, previous becomes null; loading/show are left as-is
//!   (matching the old early-return path).
//! - `finishConversationChange` — effect finished/cancelled: clear switching,
//!   loading and showLoading.
//! - `showSpinner` / `hideSpinner` — the delayed spinner effect's result.
//! - `reset` / `close` — defaults (all false, previous null); idempotent,
//!   `close` keeps the handle usable.
//!
//! Default wire:
//! `{"switching":false,"loading":false,"showLoading":false,"previousConversationId":null}`.
//! Restore drops a blank previous id, clears impossible combinations
//! (`loading` without `switching`, `showLoading` without `loading`), ignores
//! unknown fields, treats blank input as defaults and rejects wrong types /
//! non-object JSON. Invariants: loading implies switching; showLoading implies
//! loading; previous id (if present) is non-blank.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ConversationTransitionState {
    pub switching: bool,
    pub loading: bool,
    pub show_loading: bool,
    #[serde(rename = "previousConversationId")]
    pub previous_conversation_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ConversationTransitionEvent {
    BeginConversationChange {
        #[serde(default, rename = "conversationId")]
        conversation_id: Option<String>,
    },
    FinishConversationChange,
    ShowSpinner,
    HideSpinner,
    Reset,
    Close,
}

fn clean_id(id: Option<String>) -> Option<String> {
    id.filter(|id| !id.trim().is_empty())
}

impl ConversationTransitionState {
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

    pub fn apply(&self, event: &ConversationTransitionEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ConversationTransitionEvent::BeginConversationChange { conversation_id } => {
                let id = clean_id(conversation_id.clone());
                let from_another = next.previous_conversation_id.is_some();
                next.previous_conversation_id = id.clone();
                if id.is_none() {
                    next.switching = false;
                    next.loading = false;
                    next.show_loading = false;
                    next.normalized()
                } else {
                    next.switching = true;
                    next.loading = from_another;
                    next.show_loading = false;
                    next
                }
            }
            ConversationTransitionEvent::FinishConversationChange => {
                next.switching = false;
                next.loading = false;
                next.show_loading = false;
                next
            }
            ConversationTransitionEvent::ShowSpinner => {
                if next.loading {
                    next.show_loading = true;
                }
                next
            }
            ConversationTransitionEvent::HideSpinner => {
                next.show_loading = false;
                next
            }
            ConversationTransitionEvent::Reset | ConversationTransitionEvent::Close => Self::default(),
        }
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ConversationTransitionEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.previous_conversation_id = clean_id(self.previous_conversation_id);
        if self.loading && !self.switching {
            self.loading = false;
        }
        if self.show_loading && !self.loading {
            self.show_loading = false;
        }
        self
    }

    pub fn invariants_hold(&self) -> bool {
        (!self.loading || self.switching)
            && (!self.show_loading || self.loading)
            && self
                .previous_conversation_id
                .as_ref()
                .is_none_or(|id| !id.trim().is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str =
        r#"{"switching":false,"loading":false,"showLoading":false,"previousConversationId":null}"#;

    fn event(value: serde_json::Value) -> ConversationTransitionEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn apply(state: &ConversationTransitionState, value: serde_json::Value) -> ConversationTransitionState {
        state.apply(&event(value))
    }

    #[test]
    fn default_wire_and_first_switch_has_no_spinner_eligibility() {
        let state = ConversationTransitionState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        // Initial effect with null id: only records previous=null, switching stays false.
        let initial_null = apply(&state, json!({"type":"beginConversationChange"}));
        assert_eq!(initial_null, state);

        // First non-null id (previous was null): switching but not loading.
        let first = apply(&state, json!({"type":"beginConversationChange","conversationId":"c1"}));
        assert!(first.switching && !first.loading && !first.show_loading);
        assert_eq!(first.previous_conversation_id.as_deref(), Some("c1"));
        assert_eq!(
            first.to_json().unwrap(),
            r#"{"switching":true,"loading":false,"showLoading":false,"previousConversationId":"c1"}"#
        );
        assert!(first.invariants_hold());
    }

    #[test]
    fn switch_from_another_conversation_sets_loading_and_delayed_spinner() {
        let state = apply(
            &apply(&ConversationTransitionState::default(), json!({"type":"beginConversationChange","conversationId":"c1"})),
            json!({"type":"finishConversationChange"}),
        );
        assert_eq!(state.previous_conversation_id.as_deref(), Some("c1"));
        assert!(!state.switching && !state.loading);

        let switching = apply(&state, json!({"type":"beginConversationChange","conversationId":"c2"}));
        assert!(switching.switching && switching.loading && !switching.show_loading);
        assert_eq!(switching.previous_conversation_id.as_deref(), Some("c2"));
        let spinner = apply(&switching, json!({"type":"showSpinner"}));
        assert!(spinner.show_loading && spinner.loading && spinner.switching);
        let hidden = apply(&spinner, json!({"type":"hideSpinner"}));
        assert!(!hidden.show_loading && hidden.loading);
        let finished = apply(&spinner, json!({"type":"finishConversationChange"}));
        assert!(!finished.switching && !finished.loading && !finished.show_loading);
        assert_eq!(finished.previous_conversation_id.as_deref(), Some("c2"));
        assert!(finished.invariants_hold());
    }

    #[test]
    fn show_spinner_is_ignored_unless_loading_and_finish_clears_everything() {
        let first = apply(
            &ConversationTransitionState::default(),
            json!({"type":"beginConversationChange","conversationId":"c1"}),
        );
        // First switch from null previous is not loading -> spinner request ignored.
        assert_eq!(apply(&first, json!({"type":"showSpinner"})), first);
        let finished = apply(&first, json!({"type":"finishConversationChange"}));
        assert!(!finished.switching && !finished.loading && !finished.show_loading);
        // Repeated finish is idempotent.
        assert_eq!(apply(&finished, json!({"type":"finishConversationChange"})), finished);
    }

    #[test]
    fn null_conversation_clears_switching_loading_and_previous() {
        let loading = apply(
            &apply(
                &apply(&ConversationTransitionState::default(), json!({"type":"beginConversationChange","conversationId":"c1"})),
                json!({"type":"finishConversationChange"}),
            ),
            json!({"type":"beginConversationChange","conversationId":"c2"}),
        );
        assert!(loading.switching && loading.loading);
        let nulled = apply(&loading, json!({"type":"beginConversationChange","conversationId":null}));
        assert!(!nulled.switching && !nulled.loading && !nulled.show_loading);
        assert_eq!(nulled.previous_conversation_id, None);
        assert!(nulled.invariants_hold());
        // A later non-null id starts from previous=null: no spinner eligibility.
        let later = apply(&nulled, json!({"type":"beginConversationChange","conversationId":"c3"}));
        assert!(later.switching && !later.loading && !later.show_loading);
        assert_eq!(later.previous_conversation_id.as_deref(), Some("c3"));
    }

    #[test]
    fn blank_conversation_id_is_treated_as_null() {
        let state = apply(
            &ConversationTransitionState::default(),
            json!({"type":"beginConversationChange","conversationId":" c1 "}),
        );
        assert_eq!(state.previous_conversation_id.as_deref(), Some(" c1 "));
        let blank = apply(&state, json!({"type":"beginConversationChange","conversationId":"   "}));
        assert_eq!(blank.previous_conversation_id, None);
        assert!(!blank.switching);
    }

    #[test]
    fn reset_and_close_clear_previous_and_all_flags_idempotently() {
        let busy = apply(
            &apply(
                &apply(
                    &apply(&ConversationTransitionState::default(), json!({"type":"beginConversationChange","conversationId":"c1"})),
                    json!({"type":"finishConversationChange"}),
                ),
                json!({"type":"beginConversationChange","conversationId":"c2"}),
            ),
            json!({"type":"showSpinner"}),
        );
        for kind in ["reset", "close"] {
            let cleared = apply(&busy, json!({"type": kind}));
            assert_eq!(cleared, ConversationTransitionState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(
            &ConversationTransitionState::default(),
            json!({"type":"beginConversationChange","conversationId":"c1"}),
        );
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"beginConversationChange","conversationId":7}"#,
            r#"{"type":"showSpinner","value":"yes"}"#,
            r#"[]"#,
        ] {
            let rejected = state.apply_json(bad);
            if bad.contains("showSpinner") {
                // Unit variant with unknown fields is accepted but still ignored while not loading.
                assert_eq!(rejected.unwrap(), state);
            } else {
                assert!(rejected.is_err(), "should reject {bad}");
            }
        }
        // Missing conversationId defaults null; unknown fields on valid events ignored.
        assert_eq!(apply(&state, json!({"type":"finishConversationChange","future":1})).switching, false);
    }

    #[test]
    fn restore_cleans_impossible_combinations_and_rejects_bad_shapes() {
        assert_eq!(ConversationTransitionState::restore("  ").unwrap(), ConversationTransitionState::default());
        assert_eq!(ConversationTransitionState::restore("{}").unwrap(), ConversationTransitionState::default());
        assert!(ConversationTransitionState::restore("[]").is_err());
        assert!(ConversationTransitionState::restore("{bad").is_err());
        assert!(ConversationTransitionState::restore(r#"{"switching":"yes"}"#).is_err());
        assert!(ConversationTransitionState::restore(r#"{"previousConversationId":5}"#).is_err());

        let broken = ConversationTransitionState::restore(
            r#"{"switching":false,"loading":true,"showLoading":true,"previousConversationId":"  "}"#,
        )
        .unwrap();
        assert!(!broken.loading && !broken.show_loading && !broken.switching);
        assert_eq!(broken.previous_conversation_id, None);
        assert!(broken.invariants_hold());

        let loading_without_spinner = ConversationTransitionState::restore(
            r#"{"switching":true,"loading":true,"showLoading":false,"previousConversationId":"c1","future":1}"#,
        )
        .unwrap();
        assert!(loading_without_spinner.switching && loading_without_spinner.loading);
        assert!(!loading_without_spinner.show_loading);
        assert!(loading_without_spinner.invariants_hold());

        let spinner = ConversationTransitionState::restore(
            r#"{"switching":true,"loading":true,"showLoading":true,"previousConversationId":"c2"}"#,
        )
        .unwrap();
        assert!(spinner.show_loading && spinner.invariants_hold());
    }
}
