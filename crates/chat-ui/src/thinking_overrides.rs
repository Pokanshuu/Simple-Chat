//! Per-message thinking-panel manual overrides.
//!
//! `ChatViewModel` used to keep `var thinkingOverrides by mutableStateOf<Map<String,
//! Boolean>>(emptyMap())` plus the eviction/clear logic in Kotlin. The map is
//! pure UI state: `messageId -> expanded` for messages whose thinking panel the
//! user manually toggled, independent of the global `ThinkingDisplaySettings`
//! policy. It only lives for the process (never persisted); scrolling away or
//! switching conversations keeps it, process death resets it.
//!
//! This module owns the map as an insertion-ordered list with the same
//! semantics as the old Kotlin code:
//! - `setExpanded` inserts a new entry at the tail, or updates the value of an
//!   existing entry **in place** (Kotlin `Map + Pair` keeps a LinkedHashMap's
//!   original insertion order);
//! - when a *new* id arrives while the map is at the capacity (`limit`, 1000
//!   in the app), the oldest entries are evicted from the front so the newest
//!   write always fits; updating an existing id never evicts;
//! - `clear` removes one id (missing id is a no-op);
//! - `close` resets the whole map.
//!
//! What stays in Kotlin/Compose: resolving `overrides[message.id]`, the
//! effective expansion policy (`ThinkingDisplaySettings`), panel animation and
//! all render decisions. Rust only stores which ids the user pinned open or
//! closed.
//!
//! Wire shape (camelCase): `{"overrides":[{"messageId":"m1","expanded":true}]}`;
//! default is `{"overrides":[]}`. Events are internally tagged:
//! `{"type":"setExpanded","messageId":"m1","expanded":true}`,
//! `{"type":"clear","messageId":"m1"}` and `{"type":"close"}`.
//! Restore drops entries with blank message ids, merges duplicate ids at the
//! first occurrence (last value wins, order preserved) and keeps only the
//! latest `limit` entries. Malformed JSON / wrong field types return `Err`.
//!
//! The wire never records the eviction limit itself; Rust uses the fixed
//! [`THINKING_OVERRIDE_LIMIT`] (mirrors `ThinkingOverrideLimit = 1000` in the
//! Kotlin data layer). Tests use the same constant.

use serde::{Deserialize, Serialize};

/// Maximum number of manually pinned thinking panels (matches Kotlin `ThinkingOverrideLimit`).
pub const THINKING_OVERRIDE_LIMIT: usize = 1000;

fn default_limit() -> usize {
    THINKING_OVERRIDE_LIMIT
}

/// One `messageId -> expanded` pin.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ThinkingOverride {
    #[serde(rename = "messageId")]
    pub message_id: String,
    pub expanded: bool,
}

impl ThinkingOverride {
    fn valid(&self) -> bool {
        !self.message_id.trim().is_empty()
    }
}

/// Insertion-ordered overrides plus the eviction limit.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ThinkingOverridesState {
    pub overrides: Vec<ThinkingOverride>,
    /// Not serialized: the limit is a fixed contract shared with the app.
    #[serde(skip, default = "default_limit")]
    limit: usize,
}

impl Default for ThinkingOverridesState {
    fn default() -> Self {
        Self {
            overrides: Vec::new(),
            limit: THINKING_OVERRIDE_LIMIT,
        }
    }
}

/// One thinking-overrides intent.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ThinkingOverridesEvent {
    /// Pin a message's thinking panel open/closed (old `setThinkingExpanded`).
    SetExpanded {
        #[serde(rename = "messageId")]
        message_id: String,
        expanded: bool,
    },
    /// Forget one message's manual state (old `clearThinkingOverride`).
    Clear {
        #[serde(rename = "messageId")]
        message_id: String,
    },
    /// Reset every pin (does not release the native handle).
    Close,
}

impl ThinkingOverridesState {
    /// State with a custom capacity; the app always uses the default 1000,
    /// tests use smaller capacities to exercise eviction without huge loops.
    pub fn with_limit(limit: usize) -> Self {
        Self {
            overrides: Vec::new(),
            limit,
        }
    }

    /// Current capacity (never zero for a live state; a zero limit is treated
    /// as one to keep the "newest write fits" invariant).
    pub fn limit(&self) -> usize {
        self.limit.max(1)
    }

    /// Parses a saved snapshot, dropping blank ids, merging duplicates and
    /// trimming to the newest [`Self::limit`] entries. Blank input is default;
    /// a non-object JSON shape is an `Err`.
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    pub fn restore_with_limit(json: &str, limit: usize) -> Result<Self, serde_json::Error> {
        let mut state = Self::restore(json)?;
        state.limit = limit.max(1);
        Ok(state.normalized())
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &ThinkingOverridesEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ThinkingOverridesEvent::SetExpanded {
                message_id,
                expanded,
            } => {
                if message_id.trim().is_empty() {
                    return next;
                }
                if let Some(existing) = next
                    .overrides
                    .iter_mut()
                    .find(|entry| entry.message_id == *message_id)
                {
                    existing.expanded = *expanded;
                } else {
                    let limit = next.limit();
                    while next.overrides.len() >= limit {
                        next.overrides.remove(0);
                    }
                    next.overrides.push(ThinkingOverride {
                        message_id: message_id.clone(),
                        expanded: *expanded,
                    });
                }
            }
            ThinkingOverridesEvent::Clear { message_id } => {
                next.overrides
                    .retain(|entry| entry.message_id != *message_id);
            }
            ThinkingOverridesEvent::Close => return Self::default(),
        }
        next
    }

    /// Parses one event JSON and applies it; malformed events return `Err` and
    /// leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ThinkingOverridesEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        let limit = self.limit();
        let mut merged: Vec<ThinkingOverride> = Vec::with_capacity(self.overrides.len());
        for entry in self.overrides.drain(..) {
            if !entry.valid() {
                continue;
            }
            if let Some(existing) = merged
                .iter_mut()
                .find(|existing| existing.message_id == entry.message_id)
            {
                existing.expanded = entry.expanded;
            } else {
                merged.push(entry);
            }
        }
        while merged.len() > limit {
            merged.remove(0);
        }
        self.overrides = merged;
        self
    }

    /// Every entry has a non-blank message id, ids are unique and the map fits
    /// the capacity. There are no cross-entry invariants.
    pub fn invariants_hold(&self) -> bool {
        self.overrides.len() <= self.limit()
            && self.overrides.iter().all(ThinkingOverride::valid)
            && {
                let mut ids = std::collections::HashSet::new();
                self.overrides.iter().all(|entry| ids.insert(entry.message_id.clone()))
            }
    }

    /// Lookup helper for callers/tests: `true`/`false` override, or `None`.
    pub fn get(&self, message_id: &str) -> Option<bool> {
        self.overrides
            .iter()
            .find(|entry| entry.message_id == message_id)
            .map(|entry| entry.expanded)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"overrides":[]}"#;

    fn event(value: serde_json::Value) -> ThinkingOverridesEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn set(state: &ThinkingOverridesState, id: &str, expanded: bool) -> ThinkingOverridesState {
        state.apply(&event(json!({"type":"setExpanded","messageId":id,"expanded":expanded})))
    }

    fn ids(state: &ThinkingOverridesState) -> Vec<(&str, bool)> {
        state
            .overrides
            .iter()
            .map(|entry| (entry.message_id.as_str(), entry.expanded))
            .collect()
    }

    #[test]
    fn default_wire_shape_and_restore() {
        let state = ThinkingOverridesState::default();
        assert_eq!(state.limit(), 1000);
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());
        assert_eq!(ThinkingOverridesState::restore(DEFAULT_JSON).unwrap(), state);
        assert_eq!(ThinkingOverridesState::restore("  ").unwrap(), state);
        assert_eq!(ThinkingOverridesState::restore("{}").unwrap(), state);
        // The limit is not part of the wire; restore always uses the fixed limit.
        assert!(ThinkingOverridesState::restore(r#"{"overrides":[],"limit":3}"#).unwrap().limit() == 1000);
        assert!(ThinkingOverridesState::restore("[]").is_err());
        assert!(ThinkingOverridesState::restore("null").is_err());
        assert!(ThinkingOverridesState::restore(r#"{"overrides":"x"}"#).is_err());
    }

    #[test]
    fn new_ids_append_and_existing_ids_update_in_place() {
        let state = ThinkingOverridesState::default();
        let state = set(&state, "m1", true);
        let state = set(&state, "m2", false);
        let state = set(&state, "m3", true);
        assert_eq!(ids(&state), vec![("m1", true), ("m2", false), ("m3", true)]);
        // Updating m1 changes its value but keeps its original position (Kotlin LinkedHashMap `+`).
        let updated = set(&state, "m1", false);
        assert_eq!(ids(&updated), vec![("m1", false), ("m2", false), ("m3", true)]);
        assert_eq!(updated.get("m1"), Some(false));
        assert_eq!(updated.get("m2"), Some(false));
        assert_eq!(updated.get("missing"), None);
        assert_eq!(
            state.to_json().unwrap(),
            r#"{"overrides":[{"messageId":"m1","expanded":true},{"messageId":"m2","expanded":false},{"messageId":"m3","expanded":true}]}"#
        );
    }

    #[test]
    fn blank_message_ids_are_ignored() {
        let state = set(&ThinkingOverridesState::default(), "m1", true);
        for blank in ["", "   ", "\t"] {
            assert_eq!(set(&state, blank, false), state);
            let cleared = state.apply(&event(json!({"type":"clear","messageId":blank})));
            assert_eq!(cleared, state);
        }
    }

    #[test]
    fn new_id_at_capacity_evicts_oldest_but_updating_existing_never_evicts() {
        let mut state = ThinkingOverridesState::with_limit(3);
        for id in ["a", "b", "c"] {
            state = set(&state, id, true);
        }
        assert_eq!(ids(&state), vec![("a", true), ("b", true), ("c", true)]);
        // Updating an existing entry while full keeps all entries and positions.
        state = set(&state, "a", false);
        assert_eq!(ids(&state), vec![("a", false), ("b", true), ("c", true)]);
        // A new id evicts the oldest (a), then appends at the tail.
        state = set(&state, "d", true);
        assert_eq!(ids(&state), vec![("b", true), ("c", true), ("d", true)]);
        // Repeated new writes keep sliding the window.
        state = set(&state, "e", false);
        assert_eq!(ids(&state), vec![("c", true), ("d", true), ("e", false)]);
        assert!(state.invariants_hold());
    }

    #[test]
    fn clear_removes_only_the_matching_id_and_is_idempotent() {
        let state = set(&set(&set(&ThinkingOverridesState::default(), "m1", true), "m2", false), "m3", true);
        let cleared = state.apply(&event(json!({"type":"clear","messageId":"m2"})));
        assert_eq!(ids(&cleared), vec![("m1", true), ("m3", true)]);
        assert_eq!(cleared.get("m2"), None);
        assert_eq!(cleared.apply(&event(json!({"type":"clear","messageId":"m2"}))), cleared);
        assert_eq!(cleared.apply(&event(json!({"type":"clear","messageId":"missing"}))), cleared);
    }

    #[test]
    fn close_resets_all_overrides_and_is_idempotent() {
        let state = set(&set(&ThinkingOverridesState::default(), "m1", true), "m2", false);
        let closed = state.apply(&ThinkingOverridesEvent::Close);
        assert_eq!(closed, ThinkingOverridesState::default());
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(closed.apply(&ThinkingOverridesEvent::Close), closed);
    }

    #[test]
    fn restore_normalizes_duplicates_blank_ids_and_over_capacity() {
        let restored = ThinkingOverridesState::restore_with_limit(
            r#"{
                "overrides":[
                    {"messageId":"  ","expanded":true},
                    {"messageId":"m1","expanded":true},
                    {"messageId":"m2","expanded":true},
                    {"messageId":"m1","expanded":false},
                    {"messageId":"m3","expanded":true}
                ],
                "future":1
            }"#,
            2,
        )
        .unwrap();
        // Duplicate m1 merged at its first position with the last value; blank dropped;
        // then trimmed to the newest two entries (m2, m3) since m1 was oldest.
        assert_eq!(ids(&restored), vec![("m2", true), ("m3", true)]);
        assert!(restored.invariants_hold());
        // Missing fields default to blank/false and are dropped.
        let partial = ThinkingOverridesState::restore(r#"{"overrides":[{"expanded":true}]}"#).unwrap();
        assert!(partial.overrides.is_empty());
        // Duplicate-free in-place order kept for m1 before m2.
        let kept = ThinkingOverridesState::restore(
            r#"{"overrides":[{"messageId":"m1","expanded":true},{"messageId":"m2","expanded":true},{"messageId":"m1","expanded":false}]}"#,
        )
        .unwrap();
        assert_eq!(ids(&kept), vec![("m1", false), ("m2", true)]);
    }

    #[test]
    fn malformed_events_are_rejected_and_leave_state_untouched() {
        let state = set(&ThinkingOverridesState::default(), "m1", true);
        for bad in [
            "",
            "not json",
            "{}",
            r#"{"type":"unknown"}"#,
            r#"{"type":"setExpanded","expanded":true}"#,
            r#"{"type":"setExpanded","messageId":"m1"}"#,
            r#"{"type":"setExpanded","messageId":"m1","expanded":1}"#,
            r#"{"type":"clear","messageId":7}"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        let next = state.apply_json(r#"{"type":"setExpanded","messageId":"m2","expanded":false}"#).unwrap();
        assert_eq!(ids(&next), vec![("m1", true), ("m2", false)]);
    }

    #[test]
    fn fixed_app_limit_is_thousand_and_evicts_oldest_new_write() {
        let mut state = ThinkingOverridesState::default();
        for index in 0..THINKING_OVERRIDE_LIMIT {
            state = set(&state, &format!("m{index}"), true);
        }
        assert_eq!(state.overrides.len(), 1000);
        // Existing id at full capacity updates in place without eviction.
        state = set(&state, "m0", false);
        assert_eq!(state.get("m0"), Some(false));
        assert_eq!(state.overrides.len(), 1000);
        // One more new id evicts m0; m1 becomes the oldest kept.
        state = set(&state, "m1000", true);
        assert_eq!(state.overrides.len(), 1000);
        assert_eq!(state.get("m0"), None);
        assert_eq!(state.overrides.first().map(|e| e.message_id.as_str()), Some("m1"));
        assert_eq!(state.overrides.last().map(|e| e.message_id.as_str()), Some("m1000"));
        assert!(state.invariants_hold());
    }
}
