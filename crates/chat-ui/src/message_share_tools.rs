//! Message-share tools workflow state owned by Rust (the 33rd stateful UI registry).
//!
//! `MessageShareTools` kept seven Compose fields around sharing/exporting:
//! - `busy` — copy/share/save/export work in flight (disables actions, shows
//!   progress; excerpt dialog close is blocked while busy);
//! - `hint` — result/error message (`Saved`/`Copied`/failure/…);
//! - `preview` — generated share-image preview dialog is showing;
//! - `generatedWallpaper` — the generated images embedded the wallpaper;
//! - `imageMode` — `long` or `pages` (rememberSaveable);
//! - `hideBranding` — share image hides branding (rememberSaveable);
//! - `personalizedChoice` — explicit user choice for personalized style
//!   (`null` = follow stored setting; rememberSaveable).
//!
//! Rust owns these workflow flags/messages; the actual export/copy/share I/O,
//! temp file assets (`markdownFile`, `images`, `imageDocument`), SAF launchers,
//! style resolution and rendered UI stay with Compose / share helpers.
//!
//! Wire default:
//! `{"busy":false,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}`.
//! Events: `beginExport` (busy=true, hint=null), `finishExport` (busy=false,
//! keeps hint), `setHint{message}` (blank clears), `showPreview{generatedWallpaper}`,
//! `closePreview`, `setImageMode{mode}` (`long`/`pages`), `setHideBranding{value}`,
//! `setPersonalizedChoice{value: Option<bool>}`, `reset`/`close` (defaults,
//! idempotent). Restore cleans blank hints, ignores unknown fields, treats
//! blank input as defaults and rejects wrong types / unknown modes / non-object
//! JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum ShareImageModeWire {
    #[default]
    Long,
    Pages,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct MessageShareToolsState {
    pub busy: bool,
    pub hint: Option<String>,
    pub preview: bool,
    pub generated_wallpaper: bool,
    pub image_mode: ShareImageModeWire,
    pub hide_branding: bool,
    pub personalized_choice: Option<bool>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum MessageShareToolsEvent {
    BeginExport,
    FinishExport,
    SetHint { message: String },
    ShowPreview {
        #[serde(rename = "generatedWallpaper")]
        generated_wallpaper: bool,
    },
    ClosePreview,
    SetImageMode { mode: ShareImageModeWire },
    SetHideBranding { value: bool },
    SetPersonalizedChoice { value: Option<bool> },
    Reset,
    Close,
}

fn clean_hint(hint: Option<String>) -> Option<String> {
    hint.filter(|hint| !hint.trim().is_empty())
}

impl MessageShareToolsState {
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

    pub fn apply(&self, event: &MessageShareToolsEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            MessageShareToolsEvent::BeginExport => {
                next.busy = true;
                next.hint = None;
            }
            MessageShareToolsEvent::FinishExport => next.busy = false,
            MessageShareToolsEvent::SetHint { message } => {
                next.hint = clean_hint(Some(message.clone()));
            }
            MessageShareToolsEvent::ShowPreview { generated_wallpaper } => {
                next.preview = true;
                next.generated_wallpaper = *generated_wallpaper;
            }
            MessageShareToolsEvent::ClosePreview => next.preview = false,
            MessageShareToolsEvent::SetImageMode { mode } => next.image_mode = *mode,
            MessageShareToolsEvent::SetHideBranding { value } => next.hide_branding = *value,
            MessageShareToolsEvent::SetPersonalizedChoice { value } => {
                next.personalized_choice = *value;
            }
            MessageShareToolsEvent::Reset | MessageShareToolsEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: MessageShareToolsEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.hint = clean_hint(self.hint);
        self
    }

    pub fn invariants_hold(&self) -> bool {
        self.hint
            .as_ref()
            .is_none_or(|hint| !hint.trim().is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"busy":false,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}"#;

    fn apply(state: &MessageShareToolsState, value: serde_json::Value) -> MessageShareToolsState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_export_busy_hint_lifecycle() {
        let state = MessageShareToolsState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let busy = apply(&state, json!({"type":"beginExport"}));
        assert_eq!(
            busy.to_json().unwrap(),
            r#"{"busy":true,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}"#
        );
        assert!(busy.busy);
        let saved = apply(&busy, json!({"type":"setHint","message":"Saved"}));
        assert_eq!(saved.hint.as_deref(), Some("Saved"));
        let done = apply(&saved, json!({"type":"finishExport"}));
        assert_eq!(
            done.to_json().unwrap(),
            r#"{"busy":false,"hint":"Saved","preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}"#
        );
        assert_eq!(apply(&done, json!({"type":"finishExport"})), done);

        // Starting another export clears the previous hint.
        let retry = apply(&done, json!({"type":"beginExport"}));
        assert!(retry.busy);
        assert_eq!(retry.hint, None);
        // Failure hint set before finish survives.
        let failed = apply(&apply(&retry, json!({"type":"setHint","message":"Share failed: no space"})), json!({"type":"finishExport"}));
        assert!(!failed.busy);
        assert_eq!(failed.hint.as_deref(), Some("Share failed: no space"));
        // Blank hint clears instead of storing empty text.
        let blank = apply(&failed, json!({"type":"setHint","message":"   "}));
        assert_eq!(blank.hint, None);
    }

    #[test]
    fn preview_and_wallpaper_flag_are_set_atomically_and_close_keeps_other_fields() {
        let with_hint = apply(
            &apply(&MessageShareToolsState::default(), json!({"type":"beginExport"})),
            json!({"type":"setHint","message":"Saved"}),
        );
        let preview = apply(&with_hint, json!({"type":"showPreview","generatedWallpaper":true}));
        assert!(preview.preview && preview.generated_wallpaper);
        assert_eq!(preview.hint.as_deref(), Some("Saved"));
        // Showing a preview without wallpaper clears the previous flag.
        let plain = apply(&preview, json!({"type":"showPreview","generatedWallpaper":false}));
        assert!(plain.preview && !plain.generated_wallpaper);
        // Repeated show is idempotent; close hides preview but keeps hint/flag.
        assert_eq!(apply(&plain, json!({"type":"showPreview","generatedWallpaper":false})), plain);
        let closed = apply(&preview, json!({"type":"closePreview"}));
        assert!(!closed.preview);
        assert!(closed.generated_wallpaper);
        assert_eq!(closed.hint.as_deref(), Some("Saved"));
        assert_eq!(apply(&closed, json!({"type":"closePreview"})), closed);
    }

    #[test]
    fn image_options_toggle_independently() {
        let state = MessageShareToolsState::default();
        let pages = apply(&state, json!({"type":"setImageMode","mode":"pages"}));
        assert_eq!(pages.image_mode, ShareImageModeWire::Pages);
        let branded = apply(&pages, json!({"type":"setHideBranding","value":true}));
        assert!(branded.hide_branding);
        assert_eq!(branded.image_mode, ShareImageModeWire::Pages);
        let personalized = apply(&branded, json!({"type":"setPersonalizedChoice","value":true}));
        assert_eq!(personalized.personalized_choice, Some(true));
        let off = apply(&personalized, json!({"type":"setPersonalizedChoice","value":false}));
        assert_eq!(off.personalized_choice, Some(false));
        let reset_choice = apply(&off, json!({"type":"setPersonalizedChoice","value":null}));
        assert_eq!(reset_choice.personalized_choice, None);
        let long = apply(&reset_choice, json!({"type":"setImageMode","mode":"long"}));
        assert_eq!(long.image_mode, ShareImageModeWire::Long);
        // Unknown fields on valid events are ignored; events still apply.
        let hidden = apply(&long, json!({"type":"setHideBranding","value":false,"future":1}));
        assert!(!hidden.hide_branding);
    }

    #[test]
    fn reset_and_close_clear_everything_idempotently() {
        let dirty = apply(
            &apply(
                &apply(
                    &apply(
                        &apply(&MessageShareToolsState::default(), json!({"type":"beginExport"})),
                        json!({"type":"setHint","message":"Saved"}),
                    ),
                    json!({"type":"showPreview","generatedWallpaper":true}),
                ),
                json!({"type":"setImageMode","mode":"pages"}),
            ),
            json!({"type":"setHideBranding","value":true}),
        );
        let dirty = apply(&dirty, json!({"type":"setPersonalizedChoice","value":false}));
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, MessageShareToolsState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&MessageShareToolsState::default(), json!({"type":"beginExport"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"setHint"}"#,
            r#"{"type":"setHint","message":7}"#,
            r#"{"type":"showPreview"}"#,
            r#"{"type":"showPreview","generatedWallpaper":"yes"}"#,
            r#"{"type":"setImageMode"}"#,
            r#"{"type":"setImageMode","mode":"grid"}"#,
            r#"{"type":"setHideBranding"}"#,
            r#"{"type":"setPersonalizedChoice","value":"yes"}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        let hinted = apply(&state, json!({"type":"setHint","message":"Saved","future":1}));
        assert_eq!(hinted.hint.as_deref(), Some("Saved"));
        assert!(hinted.busy);
    }

    #[test]
    fn restore_cleans_and_rejects_bad_shapes() {
        assert_eq!(MessageShareToolsState::restore("  ").unwrap(), MessageShareToolsState::default());
        assert_eq!(MessageShareToolsState::restore("{}").unwrap(), MessageShareToolsState::default());
        assert_eq!(MessageShareToolsState::restore(DEFAULT_JSON).unwrap(), MessageShareToolsState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"busy":"yes"}"#,
            r#"{"hint":7}"#,
            r#"{"imageMode":"grid"}"#,
            r#"{"personalizedChoice":"yes"}"#,
            r#"{"preview":1}"#,
        ] {
            assert!(MessageShareToolsState::restore(bad).is_err(), "should reject {bad}");
        }
        let cleaned = MessageShareToolsState::restore(
            r#"{"busy":false,"hint":"   ","preview":true,"generatedWallpaper":false,"imageMode":"pages","hideBranding":true,"personalizedChoice":false,"future":1}"#,
        )
        .unwrap();
        assert_eq!(cleaned.hint, None);
        assert_eq!(cleaned.image_mode, ShareImageModeWire::Pages);
        assert_eq!(cleaned.personalized_choice, Some(false));
        assert!(cleaned.hide_branding && cleaned.preview);
        let restored = MessageShareToolsState::restore(
            r#"{"busy":true,"hint":"Saved","preview":false,"generatedWallpaper":true,"imageMode":"long","hideBranding":false,"personalizedChoice":true}"#,
        )
        .unwrap();
        assert!(restored.busy && restored.generated_wallpaper);
        assert_eq!(restored.hint.as_deref(), Some("Saved"));
        assert_eq!(restored.personalized_choice, Some(true));
        assert_eq!(
            restored.to_json().unwrap(),
            r#"{"busy":true,"hint":"Saved","preview":false,"generatedWallpaper":true,"imageMode":"long","hideBranding":false,"personalizedChoice":true}"#
        );
    }
}
