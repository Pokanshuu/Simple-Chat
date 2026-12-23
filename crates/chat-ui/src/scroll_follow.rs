//! Chat scroll follow-intent state (the 18th stateful UI registry).
//!
//! `ChatScreen` kept one local Compose flag:
//!
//! - `detached: Boolean` — the user deliberately left the bottom (or started a
//!   drag/fold selection); new streamed content must not pull the list back
//!   until the user returns to the bottom. It is an **intent**, not a position:
//!   it stays `false` while auto-following even when layout is mid-scroll, and
//!   only becomes `true` through explicit user actions.
//!
//! The scroll loop, `resumeFollowing()`, drag/fold/selection callbacks and the
//! "back to bottom" affordance all read and wrote this flag. This module owns
//! that small state machine in Rust; Compose still owns the `LazyListState`,
//! performs the actual scrolls (Rust `message_list::follow_action` stays
//! stateless math), decides layout positions and renders the affordance.
//!
//! Events (camelCase, internally tagged `type`):
//! - `detach` — user left the bottom; stop auto-following.
//! - `follow` — user returned to the bottom; resume auto-following.
//! - `reset` — return to defaults (new conversation / list instance).
//! - `close` — return to defaults; idempotent and does not release the handle.
//!
//! Default wire: `{"detached":false}`. Restore ignores unknown fields, treats
//! blank input as defaults and rejects wrong types/non-object JSON.

use serde::{Deserialize, Serialize};

/// Follow intent for the chat message list.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ScrollFollowState {
    /// `true` once the user deliberately left the bottom; `false` while
    /// following the tail.
    pub detached: bool,
}

/// One scroll-follow intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ScrollFollowEvent {
    /// User left the bottom / began drag, fold, selection or jump.
    Detach,
    /// User is back at the bottom; resume following.
    Follow,
    /// Reset to defaults.
    Reset,
    /// Reset to defaults; idempotent, keeps the handle usable.
    Close,
}

impl ScrollFollowState {
    /// Parses a saved snapshot; blank input restores defaults.
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object))
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &ScrollFollowEvent) -> Self {
        match event {
            ScrollFollowEvent::Detach => Self { detached: true },
            ScrollFollowEvent::Follow => Self { detached: false },
            ScrollFollowEvent::Reset | ScrollFollowEvent::Close => Self::default(),
        }
    }

    /// Parses one event JSON and applies it; malformed events return `Err`
    /// and leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ScrollFollowEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Invariants: a stable boolean state is always valid.
    pub fn invariants_hold(&self) -> bool {
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"detached":false}"#;
    const DETACHED_JSON: &str = r#"{"detached":true}"#;

    fn event(value: serde_json::Value) -> ScrollFollowEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn apply(state: &ScrollFollowState, value: serde_json::Value) -> ScrollFollowState {
        state.apply(&event(value))
    }

    #[test]
    fn default_wire_and_detach_follow_round_trip() {
        let state = ScrollFollowState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let detached = apply(&state, json!({"type":"detach"}));
        assert_eq!(detached.to_json().unwrap(), DETACHED_JSON);
        assert!(detached.detached);

        let followed = apply(&detached, json!({"type":"follow"}));
        assert_eq!(followed.to_json().unwrap(), DEFAULT_JSON);
        assert!(!followed.detached);
    }

    #[test]
    fn detach_and_follow_are_idempotent() {
        let state = ScrollFollowState::default();
        let once = apply(&state, json!({"type":"detach"}));
        assert_eq!(apply(&once, json!({"type":"detach"})), once);
        let followed = apply(&once, json!({"type":"follow"}));
        assert_eq!(apply(&followed, json!({"type":"follow"})), followed);
        assert_eq!(followed, state);
    }

    #[test]
    fn reset_and_close_always_return_defaults_idempotently() {
        let detached = apply(&ScrollFollowState::default(), json!({"type":"detach"}));
        for kind in ["reset", "close"] {
            let reset = apply(&detached, json!({"type": kind}));
            assert_eq!(reset, ScrollFollowState::default());
            assert_eq!(reset.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&reset, json!({"type": kind})), reset);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let detached = apply(&ScrollFollowState::default(), json!({"type":"detach"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"[]"#,
            r#"{"type":"set"}"#,
            r#""detach""#,
        ] {
            assert!(detached.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored.
        let followed = detached
            .apply_json(r#"{"type":"follow","detached":true,"future":1}"#)
            .unwrap();
        assert!(!followed.detached);
    }

    #[test]
    fn restore_defaults_unknown_fields_and_rejects_bad_shapes() {
        assert_eq!(ScrollFollowState::restore("  ").unwrap(), ScrollFollowState::default());
        assert_eq!(ScrollFollowState::restore("{}").unwrap(), ScrollFollowState::default());
        assert_eq!(
            ScrollFollowState::restore(r#"{"detached":true,"future":1}"#).unwrap(),
            ScrollFollowState { detached: true }
        );
        assert!(ScrollFollowState::restore("[]").is_err());
        assert!(ScrollFollowState::restore("{bad").is_err());
        assert!(ScrollFollowState::restore(r#"{"detached":1}"#).is_err());
        assert!(ScrollFollowState::restore(r#"{"detached":"true"}"#).is_err());
    }

    #[test]
    fn intent_survives_unrelated_events_and_resets_on_reset() {
        let state = ScrollFollowState::default();
        let mut current = state.clone();
        for _ in 0..3 {
            current = apply(&current, json!({"type":"follow"}));
            assert_eq!(current, state);
            current = apply(&current, json!({"type":"detach"}));
            assert_eq!(current.to_json().unwrap(), DETACHED_JSON);
        }
        current = apply(&current, json!({"type":"reset"}));
        assert_eq!(current.to_json().unwrap(), DEFAULT_JSON);
    }
}
