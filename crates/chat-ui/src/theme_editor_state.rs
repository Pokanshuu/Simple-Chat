//! Custom theme editor navigation/preview state owned by Rust (the 35th stateful UI registry).
//!
//! `CustomThemeEditor` kept five Compose fields around the typography draft
//! (the draft itself, fonts, wallpaper file and preview rendering stay with
//! Compose):
//! - `dark` — preview light/dark toggle (synced from current theme on entry /
//!   when the system theme changes, matching the old `remember(currentDark)`);
//! - `mainTab` — active edit tab (`adjust`/`crop`/`text`/`effects`;
//!   rememberSaveable);
//! - `textPane` — typography sub-pane (`size`/`user`/`assistant`/`ui`;
//!   rememberSaveable);
//! - `importSlot` — font slot awaiting the system document picker (`null` none;
//!   old non-saveable, restored through saver here so a picker result after
//!   recreation still targets the right slot);
//! - `managing` — font library dialog visibility.
//!
//! Wire default:
//! `{"dark":false,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}`.
//! Events: `setDark{value}`, `selectTab{tab}`, `selectTextPane{pane}`,
//! `beginFontImport{slot}`, `finishFontImport` (clears importSlot only),
//! `openFontManager`, `closeFontManager`, `reset`/`close` (defaults,
//! idempotent). Restore ignores unknown fields, treats blank input as defaults
//! and rejects wrong types / unknown enum values / non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum ThemeEditTabWire {
    Crop,
    #[default]
    Adjust,
    Text,
    Effects,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum ThemeTextPaneWire {
    Size,
    User,
    #[default]
    Assistant,
    Ui,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum FontSlotWire {
    Ui,
    User,
    Assistant,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ThemeEditorState {
    pub dark: bool,
    pub main_tab: ThemeEditTabWire,
    pub text_pane: ThemeTextPaneWire,
    pub import_slot: Option<FontSlotWire>,
    pub managing: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ThemeEditorEvent {
    SetDark { value: bool },
    SelectTab { tab: ThemeEditTabWire },
    SelectTextPane { pane: ThemeTextPaneWire },
    BeginFontImport { slot: FontSlotWire },
    FinishFontImport,
    OpenFontManager,
    CloseFontManager,
    Reset,
    Close,
}

impl ThemeEditorState {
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

    pub fn apply(&self, event: &ThemeEditorEvent) -> Self {
        let mut next = self.clone();
        match event {
            ThemeEditorEvent::SetDark { value } => next.dark = *value,
            ThemeEditorEvent::SelectTab { tab } => next.main_tab = *tab,
            ThemeEditorEvent::SelectTextPane { pane } => next.text_pane = *pane,
            ThemeEditorEvent::BeginFontImport { slot } => next.import_slot = Some(*slot),
            ThemeEditorEvent::FinishFontImport => next.import_slot = None,
            ThemeEditorEvent::OpenFontManager => next.managing = true,
            ThemeEditorEvent::CloseFontManager => next.managing = false,
            ThemeEditorEvent::Reset | ThemeEditorEvent::Close => return Self::default(),
        }
        next
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ThemeEditorEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    pub fn invariants_hold(&self) -> bool {
        // All fields are closed enums/bools/option; the only cross-field rule is
        // that finishing a picker clears the slot and toggling modes is free.
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"dark":false,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}"#;

    fn apply(state: &ThemeEditorState, value: serde_json::Value) -> ThemeEditorState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold());
        next
    }

    #[test]
    fn default_and_dark_preview_sync() {
        let state = ThemeEditorState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(state.main_tab, ThemeEditTabWire::Adjust);
        assert_eq!(state.text_pane, ThemeTextPaneWire::Assistant);

        let dark = apply(&state, json!({"type":"setDark","value":true}));
        assert_eq!(
            dark.to_json().unwrap(),
            r#"{"dark":true,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}"#
        );
        // Re-syncing to the system theme overrides the preview toggle.
        let synced = apply(&dark, json!({"type":"setDark","value":false}));
        assert_eq!(synced, state);
        // Repeated sync is idempotent; other fields are untouched.
        let with_tab = apply(&dark, json!({"type":"selectTab","tab":"text"}));
        let synced_tab = apply(&with_tab, json!({"type":"setDark","value":false}));
        assert_eq!(synced_tab.main_tab, ThemeEditTabWire::Text);
        assert!(!synced_tab.dark);
    }

    #[test]
    fn tabs_and_text_panes_select_independently() {
        let state = ThemeEditorState::default();
        for (wire, expected) in [
            ("adjust", ThemeEditTabWire::Adjust),
            ("crop", ThemeEditTabWire::Crop),
            ("text", ThemeEditTabWire::Text),
            ("effects", ThemeEditTabWire::Effects),
            ("text", ThemeEditTabWire::Text),
        ] {
            let next = apply(&state, json!({"type":"selectTab","tab":wire}));
            assert_eq!(next.main_tab, expected);
            assert_eq!(next.text_pane, ThemeTextPaneWire::Assistant);
        }
        let text_tab = apply(&state, json!({"type":"selectTab","tab":"text"}));
        for (wire, expected) in [
            ("size", ThemeTextPaneWire::Size),
            ("user", ThemeTextPaneWire::User),
            ("assistant", ThemeTextPaneWire::Assistant),
            ("ui", ThemeTextPaneWire::Ui),
            ("assistant", ThemeTextPaneWire::Assistant),
        ] {
            let next = apply(&text_tab, json!({"type":"selectTextPane","pane":wire}));
            assert_eq!(next.text_pane, expected);
            assertEquals_tab(&next);
        }
    }

    fn assertEquals_tab(state: &ThemeEditorState) {
        assert_eq!(state.main_tab, ThemeEditTabWire::Text);
    }

    #[test]
    fn font_import_slot_and_manager_lifecycle() {
        let state = ThemeEditorState::default();
        for (wire, expected) in [
            ("ui", FontSlotWire::Ui),
            ("user", FontSlotWire::User),
            ("assistant", FontSlotWire::Assistant),
        ] {
            let picked = apply(&state, json!({"type":"beginFontImport","slot":wire}));
            assert_eq!(picked.import_slot, Some(expected));
            let finished = apply(&picked, json!({"type":"finishFontImport"}));
            assert_eq!(finished.import_slot, None);
            assert_eq!(finished.main_tab, ThemeEditTabWire::Adjust);
            assert_eq!(apply(&finished, json!({"type":"finishFontImport"})), finished);
        }
        // A new import replaces the previous target; manager toggles independently.
        let first = apply(&state, json!({"type":"beginFontImport","slot":"ui"}));
        let second = apply(&first, json!({"type":"beginFontImport","slot":"assistant"}));
        assert_eq!(second.import_slot, Some(FontSlotWire::Assistant));
        let managing = apply(&second, json!({"type":"openFontManager"}));
        assert!(managing.managing);
        assert_eq!(managing.import_slot, Some(FontSlotWire::Assistant));
        assert_eq!(apply(&managing, json!({"type":"openFontManager"})), managing);
        let closed = apply(&managing, json!({"type":"closeFontManager"}));
        assert!(!closed.managing);
        assert_eq!(closed.import_slot, Some(FontSlotWire::Assistant));
        assert_eq!(apply(&closed, json!({"type":"closeFontManager"})), closed);
    }

    #[test]
    fn malformed_events_and_reset_close_are_safe() {
        let dirty = apply(
            &apply(
                &apply(&ThemeEditorState::default(), json!({"type":"setDark","value":true})),
                json!({"type":"selectTab","tab":"effects"}),
            ),
            json!({"type":"beginFontImport","slot":"user"}),
        );
        let dirty = apply(&dirty, json!({"type":"openFontManager"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"setDark"}"#,
            r#"{"type":"setDark","value":1}"#,
            r#"{"type":"selectTab"}"#,
            r#"{"type":"selectTab","tab":"grid"}"#,
            r#"{"type":"selectTextPane","pane":"all"}"#,
            r#"{"type":"beginFontImport"}"#,
            r#"{"type":"beginFontImport","slot":"chat"}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(dirty.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let tab = apply(&dirty, json!({"type":"selectTab","tab":"text","future":1}));
        assert_eq!(tab.main_tab, ThemeEditTabWire::Text);
        assert!(tab.dark && tab.managing);
        let finished = apply(&tab, json!({"type":"finishFontImport","future":1}));
        assert_eq!(finished.import_slot, None);
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, ThemeEditorState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn restore_defaults_blanks_and_rejects_bad_shapes() {
        assert_eq!(ThemeEditorState::restore("  ").unwrap(), ThemeEditorState::default());
        assert_eq!(ThemeEditorState::restore("{}").unwrap(), ThemeEditorState::default());
        assert_eq!(ThemeEditorState::restore(DEFAULT_JSON).unwrap(), ThemeEditorState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"dark":"yes"}"#,
            r#"{"mainTab":"grid"}"#,
            r#"{"textPane":"all"}"#,
            r#"{"importSlot":"chat"}"#,
            r#"{"importSlot":true}"#,
            r#"{"managing":"yes"}"#,
        ] {
            assert!(ThemeEditorState::restore(bad).is_err(), "should reject {bad}");
        }
        let restored = ThemeEditorState::restore(
            r#"{"dark":true,"mainTab":"text","textPane":"ui","importSlot":"assistant","managing":true,"future":1}"#,
        )
        .unwrap();
        assert!(restored.dark && restored.managing);
        assert_eq!(restored.main_tab, ThemeEditTabWire::Text);
        assert_eq!(restored.text_pane, ThemeTextPaneWire::Ui);
        assert_eq!(restored.import_slot, Some(FontSlotWire::Assistant));
        assert_eq!(
            restored.to_json().unwrap(),
            r#"{"dark":true,"mainTab":"text","textPane":"ui","importSlot":"assistant","managing":true}"#
        );
    }
}
