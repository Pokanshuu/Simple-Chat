//! Input-panel menu/expansion visibility owned by Rust (the 38th stateful UI registry).
//!
//! Four small expansion/dropdown targets in `InputPanels.kt`:
//! - `legendExpanded` — context-usage legend row expanded (`ContextMeter`);
//! - `compactionMenuOpen` — smart-compaction detail-level dropdown open
//!   (`CompactionChoiceButton`; selecting an entry closes before invoking);
//! - `promptPreviewExpanded` — composed system-prompt preview expanded
//!   (`ConversationSettingsPanelContent`);
//! - `exportMenuOpen` — conversation export Markdown/JSON dropdown open
//!   (`ConversationSettingsPanelContent`; selecting closes before export).
//!
//! Rust owns these visibility flags and their open/close/toggle transitions;
//! menu positioning, animations, text/draft state, list data and all rendering
//! stay Compose. Each panel composable owns its own controller handle; the
//! flags are independent.
//!
//! Wire default:
//! `{"legendExpanded":false,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":false}`.
//! Events: `toggleLegend`, `setLegendExpanded{value}`, `setCompactionMenuOpen{value}`,
//! `togglePromptPreview`, `setPromptPreviewExpanded{value}`, `setExportMenuOpen{value}`,
//! `reset`/`close` (defaults, idempotent). Restore ignores unknown fields, treats
//! blank input as defaults and rejects wrong types / non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct InputPanelUiState {
    pub legend_expanded: bool,
    pub compaction_menu_open: bool,
    pub prompt_preview_expanded: bool,
    pub export_menu_open: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum InputPanelUiEvent {
    ToggleLegend,
    SetLegendExpanded { value: bool },
    SetCompactionMenuOpen { value: bool },
    TogglePromptPreview,
    SetPromptPreviewExpanded { value: bool },
    SetExportMenuOpen { value: bool },
    Reset,
    Close,
}

impl InputPanelUiState {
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

    pub fn apply(&self, event: &InputPanelUiEvent) -> Self {
        let mut next = self.clone();
        match event {
            InputPanelUiEvent::ToggleLegend => next.legend_expanded = !next.legend_expanded,
            InputPanelUiEvent::SetLegendExpanded { value } => next.legend_expanded = *value,
            InputPanelUiEvent::SetCompactionMenuOpen { value } => {
                next.compaction_menu_open = *value
            }
            InputPanelUiEvent::TogglePromptPreview => {
                next.prompt_preview_expanded = !next.prompt_preview_expanded
            }
            InputPanelUiEvent::SetPromptPreviewExpanded { value } => {
                next.prompt_preview_expanded = *value
            }
            InputPanelUiEvent::SetExportMenuOpen { value } => next.export_menu_open = *value,
            InputPanelUiEvent::Reset | InputPanelUiEvent::Close => return Self::default(),
        }
        next
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: InputPanelUiEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"legendExpanded":false,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":false}"#;

    fn apply(state: &InputPanelUiState, value: serde_json::Value) -> InputPanelUiState {
        state.apply_json(&value.to_string()).expect("valid event")
    }

    #[test]
    fn default_and_toggle_expansions_are_independent() {
        let state = InputPanelUiState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);

        let legend = apply(&state, json!({"type":"toggleLegend"}));
        assert_eq!(
            legend.to_json().unwrap(),
            r#"{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":false}"#
        );
        assert!(legend.legend_expanded && !legend.prompt_preview_expanded);
        let preview = apply(&legend, json!({"type":"togglePromptPreview"}));
        assert!(preview.legend_expanded && preview.prompt_preview_expanded);
        let collapsed = apply(&preview, json!({"type":"toggleLegend"}));
        assert!(!collapsed.legend_expanded);
        assert!(collapsed.prompt_preview_expanded);
        let both_closed = apply(&collapsed, json!({"type":"togglePromptPreview"}));
        assert_eq!(both_closed, state);
        // Explicit setters are idempotent and do not disturb sibling flags.
        let set = apply(&preview, json!({"type":"setLegendExpanded","value":true}));
        assert_eq!(set, preview);
        assert_eq!(apply(&preview, json!({"type":"setLegendExpanded","value":true})), preview);
        let explicit_closed = apply(&set, json!({"type":"setPromptPreviewExpanded","value":false}));
        assert_eq!(explicit_closed, legend);
    }

    #[test]
    fn compaction_and_export_dropdowns_open_dismiss_select() {
        let state = InputPanelUiState::default();
        let compaction_open = apply(&state, json!({"type":"setCompactionMenuOpen","value":true}));
        assert!(compaction_open.compaction_menu_open);
        // Dismissing only closes the menu.
        let dismissed = apply(&compaction_open, json!({"type":"setCompactionMenuOpen","value":false}));
        assert_eq!(dismissed, state);
        // Selecting an item closes the menu (rule holds for each entry); state idempotent.
        let selected = apply(&compaction_open, json!({"type":"setCompactionMenuOpen","value":false}));
        assert_eq!(selected.compaction_menu_open, false);
        assert_eq!(apply(&compaction_open, json!({"type":"setCompactionMenuOpen","value":true})), compaction_open);

        let export_open = apply(&state, json!({"type":"setExportMenuOpen","value":true}));
        assert!(export_open.export_menu_open);
        assert!(!export_open.compaction_menu_open);
        let export_dismissed = apply(&export_open, json!({"type":"setExportMenuOpen","value":false}));
        assert_eq!(export_dismissed, state);
        // Opening both independently.
        let both = apply(&compaction_open, json!({"type":"setExportMenuOpen","value":true}));
        assert!(both.compaction_menu_open && both.export_menu_open);
        let compaction_closed = apply(&both, json!({"type":"setCompactionMenuOpen","value":false}));
        assert!(!compaction_closed.compaction_menu_open && compaction_closed.export_menu_open);
    }

    #[test]
    fn malformed_events_and_reset_close_are_safe() {
        let dirty = apply(
            &apply(&InputPanelUiState::default(), json!({"type":"toggleLegend"})),
            json!({"type":"setExportMenuOpen","value":true}),
        );
        let dirty = apply(&dirty, json!({"type":"togglePromptPreview"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"setLegendExpanded"}"#,
            r#"{"type":"setLegendExpanded","value":1}"#,
            r#"{"type":"setCompactionMenuOpen","value":"yes"}"#,
            r#"{"type":"setPromptPreviewExpanded"}"#,
            r#"{"type":"setExportMenuOpen","value":null}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(dirty.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let closed = apply(&dirty, json!({"type":"setCompactionMenuOpen","value":true,"future":1}));
        assert!(closed.compaction_menu_open);
        assert!(closed.legend_expanded && closed.prompt_preview_expanded && closed.export_menu_open);
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, InputPanelUiState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn restore_defaults_blanks_and_rejects_bad_shapes() {
        assert_eq!(InputPanelUiState::restore("  ").unwrap(), InputPanelUiState::default());
        assert_eq!(InputPanelUiState::restore("{}").unwrap(), InputPanelUiState::default());
        assert_eq!(InputPanelUiState::restore(DEFAULT_JSON).unwrap(), InputPanelUiState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"legendExpanded":"yes"}"#,
            r#"{"compactionMenuOpen":1}"#,
            r#"{"promptPreviewExpanded":null}"#,
            r#"{"exportMenuOpen":0}"#,
        ] {
            assert!(InputPanelUiState::restore(bad).is_err(), "should reject {bad}");
        }
        let restored = InputPanelUiState::restore(
            r#"{"legendExpanded":true,"compactionMenuOpen":false,"exportMenuOpen":true,"future":1}"#,
        )
        .unwrap();
        assert!(restored.legend_expanded && restored.export_menu_open);
        assert!(!restored.compaction_menu_open && !restored.prompt_preview_expanded);
        assert_eq!(
            restored.to_json().unwrap(),
            r#"{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":true}"#
        );
    }
}
