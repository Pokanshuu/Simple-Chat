//! Chat-screen transient targets/feedback owned by Rust (the 32nd stateful UI registry).
//!
//! Remaining small business-transient state from `ChatScreen`:
//! - `referencePickerOwner` — composer-key owner awaiting a photo picker result
//!   for image-generation reference images (`null` when none);
//! - `exportHint` — result/error text for conversation Markdown/JSON export
//!   shown in the input panel (`null` when none);
//! - `wallpaperEditorOpen` — conversation wallpaper editor dialog visibility.
//!
//! Rust owns these flags/strings and their transitions; the photo picker
//! launcher, reference image list, export file I/O, wallpaper editor UI and
//! all rendering/labels stay with Compose/view-model. `wallpaperEditorOpen` is
//! closed by Compose on conversation change (old `remember(conversationId)`);
//! the other two survive switches like the old fields. The controller is
//! restored through `rememberSaveable` to keep `referencePickerOwner` across
//! Activity recreation.
//!
//! Wire default:
//! `{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":false}`.
//! Events: `beginReferencePick{owner}` (blank clears), `finishReferencePick`,
//! `showExportHint{message}` (blank clears), `clearExportHint`,
//! `openWallpaperEditor`, `closeWallpaperEditor`, `reset`, `close` (`reset`/
//! `close` clear all, idempotent; `close` keeps the handle usable until freed).
//! Restore cleans blank strings to null, ignores unknown fields, treats blank
//! input as defaults and rejects wrong types / non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatTransientsState {
    pub reference_picker_owner: Option<String>,
    pub export_hint: Option<String>,
    pub wallpaper_editor_open: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatTransientEvent {
    BeginReferencePick { owner: String },
    FinishReferencePick,
    ShowExportHint { message: String },
    ClearExportHint,
    OpenWallpaperEditor,
    CloseWallpaperEditor,
    Reset,
    Close,
}

fn clean(value: Option<String>) -> Option<String> {
    value.filter(|text| !text.trim().is_empty())
}

impl ChatTransientsState {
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

    pub fn apply(&self, event: &ChatTransientEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ChatTransientEvent::BeginReferencePick { owner } => {
                next.reference_picker_owner = clean(Some(owner.clone()));
            }
            ChatTransientEvent::FinishReferencePick => next.reference_picker_owner = None,
            ChatTransientEvent::ShowExportHint { message } => {
                next.export_hint = clean(Some(message.clone()));
            }
            ChatTransientEvent::ClearExportHint => next.export_hint = None,
            ChatTransientEvent::OpenWallpaperEditor => next.wallpaper_editor_open = true,
            ChatTransientEvent::CloseWallpaperEditor => next.wallpaper_editor_open = false,
            ChatTransientEvent::Reset | ChatTransientEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatTransientEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.reference_picker_owner = clean(self.reference_picker_owner);
        self.export_hint = clean(self.export_hint);
        self
    }

    pub fn invariants_hold(&self) -> bool {
        self.reference_picker_owner
            .as_ref()
            .is_none_or(|owner| !owner.trim().is_empty())
            && self
                .export_hint
                .as_ref()
                .is_none_or(|hint| !hint.trim().is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str =
        r#"{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":false}"#;

    fn apply(state: &ChatTransientsState, value: serde_json::Value) -> ChatTransientsState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_reference_picker_owner_lifecycle() {
        let state = ChatTransientsState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let picking = apply(&state, json!({"type":"beginReferencePick","owner":"conv-1"}));
        assert_eq!(
            picking.to_json().unwrap(),
            r#"{"referencePickerOwner":"conv-1","exportHint":null,"wallpaperEditorOpen":false}"#
        );
        assert_eq!(picking.reference_picker_owner.as_deref(), Some("conv-1"));
        // Beginning another pick replaces the owner.
        let replaced = apply(&picking, json!({"type":"beginReferencePick","owner":"conv-2"}));
        assert_eq!(replaced.reference_picker_owner.as_deref(), Some("conv-2"));
        let finished = apply(&replaced, json!({"type":"finishReferencePick"}));
        assert_eq!(finished.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&finished, json!({"type":"finishReferencePick"})), finished);
        // Blank owner clears; no stale owner remains.
        let blank = apply(&picking, json!({"type":"beginReferencePick","owner":"   "}));
        assert_eq!(blank.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn export_hint_set_replace_clear_and_blank() {
        let state = ChatTransientsState::default();
        let done = apply(&state, json!({"type":"showExportHint","message":"Export complete"}));
        assert_eq!(
            done.to_json().unwrap(),
            r#"{"referencePickerOwner":null,"exportHint":"Export complete","wallpaperEditorOpen":false}"#
        );
        let replaced = apply(&done, json!({"type":"showExportHint","message":"Export failed: no space"}));
        assert_eq!(replaced.export_hint.as_deref(), Some("Export failed: no space"));
        let cleared = apply(&replaced, json!({"type":"clearExportHint"}));
        assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&cleared, json!({"type":"clearExportHint"})), cleared);
        // Blank message clears instead of storing empty text.
        let blank = apply(&done, json!({"type":"showExportHint","message":"  "}));
        assert_eq!(blank.export_hint, None);
        // Starting another export clears the hint; other fields untouched.
        let picking_done = apply(
            &apply(&state, json!({"type":"beginReferencePick","owner":"c1"})),
            json!({"type":"showExportHint","message":"Export complete"}),
        );
        let restart_export = apply(&picking_done, json!({"type":"clearExportHint"}));
        assert_eq!(restart_export.reference_picker_owner.as_deref(), Some("c1"));
        assert_eq!(restart_export.export_hint, None);
    }

    #[test]
    fn wallpaper_editor_visibility_is_independent_and_idempotent() {
        let opened = apply(&ChatTransientsState::default(), json!({"type":"openWallpaperEditor"}));
        assert_eq!(
            opened.to_json().unwrap(),
            r#"{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":true}"#
        );
        // Other events leave wallpaper visibility alone.
        let with_hint = apply(&opened, json!({"type":"showExportHint","message":"ok"}));
        assert!(with_hint.wallpaper_editor_open);
        let with_pick = apply(&with_hint, json!({"type":"beginReferencePick","owner":"c1"}));
        assert!(with_pick.wallpaper_editor_open);
        let closed = apply(&with_pick, json!({"type":"closeWallpaperEditor"}));
        assert!(!closed.wallpaper_editor_open);
        assert_eq!(closed.reference_picker_owner.as_deref(), Some("c1"));
        assert_eq!(closed.export_hint.as_deref(), Some("ok"));
        assert_eq!(apply(&closed, json!({"type":"closeWallpaperEditor"})), closed);
        assert_eq!(apply(&opened, json!({"type":"openWallpaperEditor"})), opened);
    }

    #[test]
    fn malformed_events_and_reset_close_are_safe() {
        let state = apply(
            &apply(&ChatTransientsState::default(), json!({"type":"openWallpaperEditor"})),
            json!({"type":"beginReferencePick","owner":"c1"}),
        );
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"beginReferencePick"}"#,
            r#"{"type":"beginReferencePick","owner":7}"#,
            r#"{"type":"showExportHint"}"#,
            r#"{"type":"showExportHint","message":false}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let hinted = apply(&state, json!({"type":"showExportHint","message":"done","future":1}));
        assert_eq!(hinted.export_hint.as_deref(), Some("done"));
        let finished = apply(&hinted, json!({"type":"finishReferencePick","future":1}));
        assert_eq!(finished.reference_picker_owner, None);
        assert!(finished.wallpaper_editor_open);

        let dirty = apply(
            &apply(&finished, json!({"type":"beginReferencePick","owner":"c2"})),
            json!({"type":"showExportHint","message":"err"}),
        );
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, ChatTransientsState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn restore_cleans_blanks_and_rejects_bad_shapes() {
        assert_eq!(ChatTransientsState::restore("  ").unwrap(), ChatTransientsState::default());
        assert_eq!(ChatTransientsState::restore("{}").unwrap(), ChatTransientsState::default());
        assert_eq!(ChatTransientsState::restore(DEFAULT_JSON).unwrap(), ChatTransientsState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"referencePickerOwner":7}"#,
            r#"{"exportHint":false}"#,
            r#"{"wallpaperEditorOpen":"yes"}"#,
        ] {
            assert!(ChatTransientsState::restore(bad).is_err(), "should reject {bad}");
        }
        let cleaned = ChatTransientsState::restore(
            r#"{"referencePickerOwner":"  ","exportHint":"  ","wallpaperEditorOpen":true,"future":1}"#,
        )
        .unwrap();
        assert_eq!(
            cleaned.to_json().unwrap(),
            r#"{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":true}"#
        );
        let restored = ChatTransientsState::restore(
            r#"{"referencePickerOwner":"c9","exportHint":"Export complete","wallpaperEditorOpen":false}"#,
        )
        .unwrap();
        assert_eq!(restored.reference_picker_owner.as_deref(), Some("c9"));
        assert_eq!(restored.export_hint.as_deref(), Some("Export complete"));
        assert!(!restored.wallpaper_editor_open);
    }
}
