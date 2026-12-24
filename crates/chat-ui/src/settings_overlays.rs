//! Settings overlay targets owned by Rust (the 27th stateful UI registry).
//!
//! `SettingsScreen` kept two `rememberSaveable` booleans for whole-page/dialog
//! overlays:
//! - `showThemeEditor` — the custom theme editor page is open;
//! - `showIconRestart` — the "icon changed, restart to apply" confirmation is
//!   open.
//!
//! Rust owns both targets; the actual theme editor UI/editing state, dialog
//! rendering and app-icon restart wiring remain in Compose. The two overlays
//! never overlap in practice: opening one closes the other. Restoring a
//! conflicting snapshot keeps the custom theme editor and clears the restart
//! confirmation. The controller is created through `rememberSaveable` so
//! these targets survive Activity recreation like the old booleans.
//!
//! Wire default: `{"themeEditorOpen":false,"iconRestartOpen":false}`. Events:
//! `openThemeEditor`, `closeThemeEditor`, `openIconRestart`,
//! `closeIconRestart`, `reset`, `close` (`reset`/`close` clear both; `close` is
//! idempotent and keeps the handle usable until freed). Unknown fields are
//! ignored; blank input restores defaults; wrong types / non-object JSON are
//! rejected.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct SettingsOverlaysState {
    pub theme_editor_open: bool,
    pub icon_restart_open: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum SettingsOverlaysEvent {
    OpenThemeEditor,
    CloseThemeEditor,
    OpenIconRestart,
    CloseIconRestart,
    Reset,
    Close,
}

impl SettingsOverlaysState {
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

    pub fn apply(&self, event: &SettingsOverlaysEvent) -> Self {
        let next = match event {
            SettingsOverlaysEvent::OpenThemeEditor => Self {
                theme_editor_open: true,
                icon_restart_open: false,
            },
            SettingsOverlaysEvent::CloseThemeEditor => Self {
                theme_editor_open: false,
                icon_restart_open: self.icon_restart_open,
            },
            SettingsOverlaysEvent::OpenIconRestart => Self {
                theme_editor_open: false,
                icon_restart_open: true,
            },
            SettingsOverlaysEvent::CloseIconRestart => Self {
                theme_editor_open: self.theme_editor_open,
                icon_restart_open: false,
            },
            SettingsOverlaysEvent::Reset | SettingsOverlaysEvent::Close => Self::default(),
        };
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: SettingsOverlaysEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        // Overlays are mutually exclusive; a corrupt conflict keeps the more
        // substantial custom theme editor and drops the restart confirmation.
        if self.theme_editor_open {
            self.icon_restart_open = false;
        }
        self
    }

    pub fn invariants_hold(&self) -> bool {
        !(self.theme_editor_open && self.icon_restart_open)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"themeEditorOpen":false,"iconRestartOpen":false}"#;

    fn apply(state: &SettingsOverlaysState, value: serde_json::Value) -> SettingsOverlaysState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_theme_editor_wire() {
        let state = SettingsOverlaysState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let opened = apply(&state, json!({"type":"openThemeEditor"}));
        assert_eq!(
            opened.to_json().unwrap(),
            r#"{"themeEditorOpen":true,"iconRestartOpen":false}"#
        );
        assert!(opened.theme_editor_open && !opened.icon_restart_open);
        // Repeated open is idempotent; unknown fields on valid events ignored.
        assert_eq!(apply(&opened, json!({"type":"openThemeEditor","future":1})), opened);
        let closed = apply(&opened, json!({"type":"closeThemeEditor"}));
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&closed, json!({"type":"closeThemeEditor"})), closed);
    }

    #[test]
    fn icon_restart_confirmation_wire_and_close() {
        let opened = apply(&SettingsOverlaysState::default(), json!({"type":"openIconRestart"}));
        assert_eq!(
            opened.to_json().unwrap(),
            r#"{"themeEditorOpen":false,"iconRestartOpen":true}"#
        );
        assert!(!opened.theme_editor_open && opened.icon_restart_open);
        let closed = apply(&opened, json!({"type":"closeIconRestart"}));
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&closed, json!({"type":"closeIconRestart"})), closed);
    }

    #[test]
    fn opening_one_overlay_closes_the_other() {
        let editor = apply(&SettingsOverlaysState::default(), json!({"type":"openThemeEditor"}));
        let restart = apply(&editor, json!({"type":"openIconRestart"}));
        assert_eq!(
            restart.to_json().unwrap(),
            r#"{"themeEditorOpen":false,"iconRestartOpen":true}"#
        );
        assert!(!restart.theme_editor_open && restart.icon_restart_open);
        let editor_again = apply(&restart, json!({"type":"openThemeEditor"}));
        assert_eq!(
            editor_again.to_json().unwrap(),
            r#"{"themeEditorOpen":true,"iconRestartOpen":false}"#
        );
        // Closing the editor leaves no stale restart target.
        assert_eq!(apply(&editor_again, json!({"type":"closeThemeEditor"})).to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn reset_and_close_clear_both_overlays_idempotently() {
        let editor = apply(&SettingsOverlaysState::default(), json!({"type":"openThemeEditor"}));
        let restart = apply(&SettingsOverlaysState::default(), json!({"type":"openIconRestart"}));
        for state in [editor, restart] {
            for kind in ["reset", "close"] {
                let cleared = apply(&state, json!({"type": kind}));
                assert_eq!(cleared, SettingsOverlaysState::default());
                assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
                assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
            }
        }
    }

    #[test]
    fn malformed_events_and_restore_are_handled_safely() {
        let state = apply(&SettingsOverlaysState::default(), json!({"type":"openIconRestart"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Valid unit events ignore unknown fields; the event still applies.
        let reopened = apply(&state, json!({"type":"openThemeEditor","value":true}));
        assert!(reopened.theme_editor_open && !reopened.icon_restart_open);
        let restarted = apply(&SettingsOverlaysState::default(), json!({"type":"openIconRestart"}));
        assert_eq!(
            apply(&restarted, json!({"type":"closeIconRestart","value":7})),
            SettingsOverlaysState::default()
        );

        assert_eq!(SettingsOverlaysState::restore("  ").unwrap(), SettingsOverlaysState::default());
        assert_eq!(SettingsOverlaysState::restore("{}").unwrap(), SettingsOverlaysState::default());
        assert_eq!(SettingsOverlaysState::restore(DEFAULT_JSON).unwrap(), SettingsOverlaysState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"themeEditorOpen":"yes"}"#,
            r#"{"iconRestartOpen":1}"#,
        ] {
            assert!(SettingsOverlaysState::restore(bad).is_err(), "should reject {bad}");
        }
        let conflict = SettingsOverlaysState::restore(
            r#"{"themeEditorOpen":true,"iconRestartOpen":true,"future":1}"#,
        )
        .unwrap();
        assert_eq!(
            conflict.to_json().unwrap(),
            r#"{"themeEditorOpen":true,"iconRestartOpen":false}"#
        );
        assert!(conflict.invariants_hold());
        let restart_only = SettingsOverlaysState::restore(
            r#"{"themeEditorOpen":false,"iconRestartOpen":true}"#,
        )
        .unwrap();
        assert!(!restart_only.theme_editor_open && restart_only.icon_restart_open);
    }
}
