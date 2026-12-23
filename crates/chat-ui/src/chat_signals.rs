//! Chat one-shot UI signals (the 19th stateful UI registry).
//!
//! `ChatScreen` kept three small counters as Compose state:
//!
//! - `composerNudge: Int` — bumped when the user taps "edit" on the message
//!   already open in the composer; `LaunchedEffect(composerNudge)` plays one
//!   6dp "bump" animation on the input bar.
//! - `hideKeyboardTick: Int` — bumped when cancelling an edit; a
//!   `LaunchedEffect(hideKeyboardTick)` clears focus and hides the keyboard.
//! - `searchPlacementReset: Long` — generation passed to `MessageList` as a
//!   `remember` key so escaping search / resuming follow repositions the
//!   search-reserved spacing; reset per conversation.
//!
//! These are UI effect triggers / generations, not content. This module owns
//! them in Rust; Compose still performs the animation, focus/keyboard and list
//! placement side effects, keyed on the returned snapshot values.
//!
//! Events (camelCase, internally tagged `type`):
//! - `nudgeComposer` — increment `composerNudge` (saturating `u32`).
//! - `hideKeyboard` — increment `hideKeyboardTick` (saturating `u32`).
//! - `resetSearchPlacement` — increment `searchPlacementReset` (saturating `u64`).
//! - `reset` / `close` — all counters back to zero; idempotent, `close` keeps
//!   the handle usable/releasable.
//!
//! Default wire: `{"composerNudge":0,"hideKeyboardTick":0,"searchPlacementReset":0}`.
//! Restore ignores unknown fields, treats blank input as defaults and rejects
//! wrong types / non-object JSON.

use serde::{Deserialize, Serialize};

/// One-shot chat UI signal counters.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatSignalsState {
    pub composer_nudge: u32,
    pub hide_keyboard_tick: u32,
    pub search_placement_reset: u64,
}

/// One chat signal intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatSignalsEvent {
    /// Trigger one composer nudge animation.
    NudgeComposer,
    /// Trigger one keyboard/focus dismissal.
    HideKeyboard,
    /// Advance the search placement reset generation.
    ResetSearchPlacement,
    /// Zero all counters.
    Reset,
    /// Zero all counters; idempotent, keeps the handle usable.
    Close,
}

impl ChatSignalsState {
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
    pub fn apply(&self, event: &ChatSignalsEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatSignalsEvent::NudgeComposer => {
                next.composer_nudge = next.composer_nudge.saturating_add(1);
            }
            ChatSignalsEvent::HideKeyboard => {
                next.hide_keyboard_tick = next.hide_keyboard_tick.saturating_add(1);
            }
            ChatSignalsEvent::ResetSearchPlacement => {
                next.search_placement_reset = next.search_placement_reset.saturating_add(1);
            }
            ChatSignalsEvent::Reset | ChatSignalsEvent::Close => return Self::default(),
        }
        next
    }

    /// Parses one event JSON and applies it; malformed events return `Err`
    /// and leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatSignalsEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Invariants: counters may be any saturated integer value.
    pub fn invariants_hold(&self) -> bool {
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"composerNudge":0,"hideKeyboardTick":0,"searchPlacementReset":0}"#;

    fn event(value: serde_json::Value) -> ChatSignalsEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn apply(state: &ChatSignalsState, value: serde_json::Value) -> ChatSignalsState {
        state.apply(&event(value))
    }

    #[test]
    fn default_wire_and_each_increment_round_trip() {
        let state = ChatSignalsState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let nudged = apply(&state, json!({"type":"nudgeComposer"}));
        assert_eq!(
            nudged.to_json().unwrap(),
            r#"{"composerNudge":1,"hideKeyboardTick":0,"searchPlacementReset":0}"#
        );
        let hid = apply(&nudged, json!({"type":"hideKeyboard"}));
        assert_eq!(
            hid.to_json().unwrap(),
            r#"{"composerNudge":1,"hideKeyboardTick":1,"searchPlacementReset":0}"#
        );
        let reset = apply(&hid, json!({"type":"resetSearchPlacement"}));
        assert_eq!(
            reset.to_json().unwrap(),
            r#"{"composerNudge":1,"hideKeyboardTick":1,"searchPlacementReset":1}"#
        );
    }

    #[test]
    fn counters_increment_independently_and_bound() {
        let state = ChatSignalsState::default();
        let mut current = state.clone();
        for _ in 0..3 {
            current = apply(&current, json!({"type":"nudgeComposer"}));
        }
        assert_eq!(current.composer_nudge, 3);
        assert_eq!(current.hide_keyboard_tick, 0);
        assert_eq!(current.search_placement_reset, 0);
        current = apply(&current, json!({"type":"hideKeyboard"}));
        assert_eq!(current.composer_nudge, 3);
        assert_eq!(current.hide_keyboard_tick, 1);
    }

    #[test]
    fn saturation_never_wraps() {
        let max = ChatSignalsState {
            composer_nudge: u32::MAX,
            hide_keyboard_tick: u32::MAX,
            search_placement_reset: u64::MAX,
        };
        let next = apply(&max, json!({"type":"nudgeComposer"}));
        assert_eq!(next.composer_nudge, u32::MAX);
        let next = apply(&next, json!({"type":"hideKeyboard"}));
        assert_eq!(next.hide_keyboard_tick, u32::MAX);
        let next = apply(&next, json!({"type":"resetSearchPlacement"}));
        assert_eq!(next.search_placement_reset, u64::MAX);
        assert_eq!(next, max);
    }

    #[test]
    fn reset_and_close_zero_all_counters_and_are_idempotent() {
        let busy = apply(
            &apply(
                &apply(&ChatSignalsState::default(), json!({"type":"nudgeComposer"})),
                json!({"type":"hideKeyboard"}),
            ),
            json!({"type":"resetSearchPlacement"}),
        );
        for kind in ["reset", "close"] {
            let cleared = apply(&busy, json!({"type": kind}));
            assert_eq!(cleared, ChatSignalsState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&ChatSignalsState::default(), json!({"type":"nudgeComposer"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"set"}"#,
            r#"[]"#,
            r#""nudgeComposer""#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored.
        let next = state.apply_json(r#"{"type":"hideKeyboard","future":1}"#).unwrap();
        assert_eq!(next.composer_nudge, 1);
        assert_eq!(next.hide_keyboard_tick, 1);
    }

    #[test]
    fn restore_handles_missing_unknown_and_rejects_bad_types() {
        assert_eq!(ChatSignalsState::restore("  ").unwrap(), ChatSignalsState::default());
        assert_eq!(ChatSignalsState::restore("{}").unwrap(), ChatSignalsState::default());
        assert_eq!(
            ChatSignalsState::restore(r#"{"composerNudge":2,"future":true}"#).unwrap(),
            ChatSignalsState { composer_nudge: 2, ..Default::default() }
        );
        assert!(ChatSignalsState::restore("[]").is_err());
        assert!(ChatSignalsState::restore("{bad").is_err());
        assert!(ChatSignalsState::restore(r#"{"composerNudge":-1}"#).is_err());
        assert!(ChatSignalsState::restore(r#"{"hideKeyboardTick":"1"}"#).is_err());
        assert!(ChatSignalsState::restore(r#"{"searchPlacementReset":1.5}"#).is_err());
    }

    #[test]
    fn search_placement_generation_survives_other_signals() {
        let state = ChatSignalsState::default();
        let reset = apply(&state, json!({"type":"resetSearchPlacement"}));
        let after = apply(&apply(&reset, json!({"type":"nudgeComposer"})), json!({"type":"hideKeyboard"}));
        assert_eq!(after.search_placement_reset, 1);
        assert_eq!(after.composer_nudge, 1);
        assert_eq!(after.hide_keyboard_tick, 1);
    }
}
