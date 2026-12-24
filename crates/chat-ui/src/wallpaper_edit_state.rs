//! Wallpaper editor save/remove/crop-reset state owned by Rust (the 37th stateful UI registry).
//!
//! `WallpaperEditDialog` kept three Compose workflow fields alongside image
//! assets (`original` crop source, `picked` bitmap) and layout state:
//! - `removed` — user removed the wallpaper (source becomes null; save commits
//!   removal unless a new image is picked);
//! - `saving` — save/crop/commit coroutine in flight (disables close/save);
//! - `imageAction` — monotonically incremented when a new image is picked or
//!   the wallpaper is removed; used as a Compose `remember(imageAction)` key
//!   and pointer-input key to reset crop zoom/pan/changed state.
//!
//! Rust owns these flags/counter and their workflow transitions; the decoded
//! crop source/bitmap assets, `loadOriginal` asset-load request, crop geometry
//! (zoom/pan/cropChanged/prepareCrop/frame), picker I/O, cropping/saving,
//! commit and rendering stay with Compose / `WallpaperFiles`.
//!
//! Wire default: `{"removed":false,"saving":false,"imageAction":0}`.
//! Events: `pickNewImage` (removed=false, imageAction++), `removeImage`
//! (removed=true, imageAction++), `beginSave` (saving=true), `finishSave`
//! (saving=false), `reset`/`close` (defaults, idempotent). Restore ignores
//! unknown fields, treats blank input as defaults and rejects wrong types /
//! non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct WallpaperEditState {
    pub removed: bool,
    pub saving: bool,
    pub image_action: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum WallpaperEditEvent {
    PickNewImage,
    RemoveImage,
    BeginSave,
    FinishSave,
    Reset,
    Close,
}

impl WallpaperEditState {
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

    pub fn apply(&self, event: &WallpaperEditEvent) -> Self {
        let mut next = self.clone();
        match event {
            WallpaperEditEvent::PickNewImage => {
                next.removed = false;
                next.image_action = next.image_action.saturating_add(1);
            }
            WallpaperEditEvent::RemoveImage => {
                next.removed = true;
                next.image_action = next.image_action.saturating_add(1);
            }
            WallpaperEditEvent::BeginSave => next.saving = true,
            WallpaperEditEvent::FinishSave => next.saving = false,
            WallpaperEditEvent::Reset | WallpaperEditEvent::Close => return Self::default(),
        }
        next
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: WallpaperEditEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    pub fn invariants_hold(&self) -> bool {
        // Pick clears removed; remove sets it; save progress is independent.
        !(self.removed && self.saving && self.image_action == 0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"removed":false,"saving":false,"imageAction":0}"#;

    fn apply(state: &WallpaperEditState, value: serde_json::Value) -> WallpaperEditState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_pick_and_remove_increment_action_and_toggle_removed() {
        let state = WallpaperEditState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let picked = apply(&state, json!({"type":"pickNewImage"}));
        assert_eq!(
            picked.to_json().unwrap(),
            r#"{"removed":false,"saving":false,"imageAction":1}"#
        );
        // Removing clears a picked new image and bumps the crop reset key.
        let removed = apply(&picked, json!({"type":"removeImage"}));
        assert_eq!(
            removed.to_json().unwrap(),
            r#"{"removed":true,"saving":false,"imageAction":2}"#
        );
        // Removing again still bumps the action counter (old onRemove always ++).
        let removed_again = apply(&removed, json!({"type":"removeImage"}));
        assert!(removed_again.removed);
        assert_eq!(removed_again.image_action, 3);
        // Picking a replacement clears removed and bumps again.
        let replaced = apply(&removed_again, json!({"type":"pickNewImage"}));
        assert!(!replaced.removed);
        assert_eq!(replaced.image_action, 4);
    }

    #[test]
    fn save_progress_is_independent_and_idempotent() {
        let state = WallpaperEditState::default();
        let saving = apply(&state, json!({"type":"beginSave"}));
        assert_eq!(
            saving.to_json().unwrap(),
            r#"{"removed":false,"saving":true,"imageAction":0}"#
        );
        assert_eq!(apply(&saving, json!({"type":"beginSave"})), saving);
        // Removing/picking while save is in flight does not clear saving.
        let removed_during_save = apply(&saving, json!({"type":"removeImage"}));
        assert!(removed_during_save.removed && removed_during_save.saving);
        assert_eq!(removed_during_save.image_action, 1);
        let done = apply(&removed_during_save, json!({"type":"finishSave"}));
        assert!(!done.saving);
        assert!(done.removed);
        assert_eq!(done.image_action, 1);
        assert_eq!(apply(&done, json!({"type":"finishSave"})), done);
    }

    #[test]
    fn malformed_events_and_reset_close_are_safe() {
        let dirty = apply(
            &apply(&WallpaperEditState::default(), json!({"type":"removeImage"})),
            json!({"type":"beginSave"}),
        );
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(dirty.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let finished = apply(&dirty, json!({"type":"finishSave","future":1}));
        assert!(!finished.saving);
        assert!(finished.removed);
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, WallpaperEditState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn restore_defaults_blanks_and_rejects_bad_shapes() {
        assert_eq!(WallpaperEditState::restore("  ").unwrap(), WallpaperEditState::default());
        assert_eq!(WallpaperEditState::restore("{}").unwrap(), WallpaperEditState::default());
        assert_eq!(WallpaperEditState::restore(DEFAULT_JSON).unwrap(), WallpaperEditState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"removed":"yes"}"#,
            r#"{"saving":1}"#,
            r#"{"imageAction":-1}"#,
            r#"{"imageAction":"2"}"#,
            r#"{"imageAction":1.5}"#,
        ] {
            assert!(WallpaperEditState::restore(bad).is_err(), "should reject {bad}");
        }
        let restored = WallpaperEditState::restore(
            r#"{"removed":true,"saving":true,"imageAction":7,"future":1}"#,
        )
        .unwrap();
        assert!(restored.removed && restored.saving);
        assert_eq!(restored.image_action, 7);
        assert_eq!(
            restored.to_json().unwrap(),
            r#"{"removed":true,"saving":true,"imageAction":7}"#
        );
        assert!(restored.invariants_hold());
    }
}
