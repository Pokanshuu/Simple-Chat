//! Page-level open-row context-menu target owned by Rust (the 39th stateful UI registry).
//!
//! Favorites rows, favorite-folder sheet rows and history drawer rows keep one
//! context menu open per list. Rust owns which stable row key is open
//! (`null` = none) instead of one Compose `menuOpen` boolean per row; rows read
//! `isOpen(key)`, long-press/click calls `open(key)`, dismiss/select calls
//! `close()`. A single page-level handle avoids creating a Rust handle per row
//! (which would add JNI allocations while scrolling a list).
//!
//! Menu layout, press position, animation, callbacks and rendering stay
//! Compose. Wire default: `{"openTarget":null}`. Events: `open{target}`
//! (blank target clears), `close`, `reset`/`close` (defaults, idempotent).
//! Restore cleans blank targets, ignores unknown fields, treats blank input as
//! defaults and rejects wrong types / non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct RowMenuState {
    pub open_target: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum RowMenuEvent {
    Open { target: String },
    Close,
    Reset,
}

fn clean(target: Option<String>) -> Option<String> {
    target.filter(|target| !target.trim().is_empty())
}

impl RowMenuState {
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

    pub fn apply(&self, event: &RowMenuEvent) -> Self {
        let next = match event {
            RowMenuEvent::Open { target } => Self {
                open_target: clean(Some(target.clone())),
            },
            RowMenuEvent::Close | RowMenuEvent::Reset => Self::default(),
        };
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: RowMenuEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.open_target = clean(self.open_target);
        self
    }

    pub fn is_open(&self, target: &str) -> bool {
        !target.trim().is_empty() && self.open_target.as_deref() == Some(target)
    }

    pub fn invariants_hold(&self) -> bool {
        self.open_target
            .as_ref()
            .is_none_or(|target| !target.trim().is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"openTarget":null}"#;

    fn apply(state: &RowMenuState, value: serde_json::Value) -> RowMenuState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_open_replace_close_and_is_open() {
        let state = RowMenuState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(!state.is_open("favorite:1"));

        let favorite = apply(&state, json!({"type":"open","target":"favorite:1"}));
        assert_eq!(
            favorite.to_json().unwrap(),
            r#"{"openTarget":"favorite:1"}"#
        );
        assert!(favorite.is_open("favorite:1"));
        assert!(!favorite.is_open("favorite:2"));
        assert!(!favorite.is_open(""));
        assert!(!favorite.is_open("   "));

        // Opening another row replaces the previous target (one menu page-wide).
        let folder = apply(&favorite, json!({"type":"open","target":"folder:f1"}));
        assert_eq!(folder.open_target.as_deref(), Some("folder:f1"));
        assert!(!folder.is_open("favorite:1"));
        assert!(folder.is_open("folder:f1"));
        // Reopening the same target is idempotent.
        assert_eq!(apply(&folder, json!({"type":"open","target":"folder:f1"})), folder);

        let closed = apply(&folder, json!({"type":"close"}));
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&closed, json!({"type":"close"})), closed);
        // Blank target opens nothing.
        for blank in ["", "   ", "\t"] {
            let cleared = apply(&folder, json!({"type":"open","target":blank}));
            assert_eq!(cleared, state);
        }
    }

    #[test]
    fn settings_style_keys_and_whitespace_targets_are_preserved_verbatim() {
        let state = RowMenuState::default();
        let history = apply(&state, json!({"type":"open","target":"history:conv-abc"}));
        assert!(history.is_open("history:conv-abc"));
        // Non-blank targets are stored verbatim (no trimming) so key equality is exact.
        let padded = apply(&state, json!({"type":"open","target":" favorite:1 "}));
        assert_eq!(padded.open_target.as_deref(), Some(" favorite:1 "));
        assert!(!padded.is_open("favorite:1"));
        assert!(padded.is_open(" favorite:1 "));
    }

    #[test]
    fn malformed_events_and_reset_close_are_safe() {
        let dirty = apply(&RowMenuState::default(), json!({"type":"open","target":"favorite:9"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"open"}"#,
            r#"{"type":"open","target":7}"#,
            r#"{"type":"open","target":null}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(dirty.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let opened = apply(&dirty, json!({"type":"open","target":"folder:2","future":1}));
        assert!(opened.is_open("folder:2"));
        let closed = apply(&opened, json!({"type":"close","future":1}));
        assert!(!closed.is_open("folder:2"));
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, RowMenuState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn restore_cleans_blanks_and_rejects_bad_shapes() {
        assert_eq!(RowMenuState::restore("  ").unwrap(), RowMenuState::default());
        assert_eq!(RowMenuState::restore("{}").unwrap(), RowMenuState::default());
        assert_eq!(RowMenuState::restore(DEFAULT_JSON).unwrap(), RowMenuState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"openTarget":7}"#,
            r#"{"openTarget":false}"#,
            r#"{"openTarget":[]}"#,
        ] {
            assert!(RowMenuState::restore(bad).is_err(), "should reject {bad}");
        }
        let cleaned = RowMenuState::restore(r#"{"openTarget":"   ","future":1}"#).unwrap();
        assert_eq!(cleaned.open_target, None);
        assert_eq!(cleaned.to_json().unwrap(), DEFAULT_JSON);
        let restored = RowMenuState::restore(r#"{"openTarget":"folder:abc","future":1}"#).unwrap();
        assert!(restored.is_open("folder:abc"));
        assert_eq!(restored.to_json().unwrap(), r#"{"openTarget":"folder:abc"}"#);
        assert!(restored.invariants_hold());
    }
}
