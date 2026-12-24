//! Settings dialog targets owned by Rust (the 24th stateful UI registry).
//!
//! `SettingsScreen` kept `var dialog by remember { mutableStateOf<SettingsDialog?>(null) }`
//! with 18 variants. Six of them carried live Kotlin assets as part of the
//! dialog value (an `ApiProfile` instance, a `Preset` instance, or the staged
//! DeepSeek share `File` + parsed `Preview` whose `ShareStream` holds an import
//! plan). The state machine now lives here:
//!
//! - Rust stores **only** which dialog is open and its stable identifiers /
//!   simple fields: profile id / preset id, `copyCurrent`, capability field
//!   name, share staged file path.
//! - Compose resolves those ids against its current `stored` profiles /
//!   `presets` list and keeps the parsed share asset (`File` + `Preview`) in a
//!   local remembered slot, like bitmaps/attachments in other migrations.
//!   When a referenced profile/preset disappears the projection hides the
//!   dialog instead of showing a stale object; a blank delete id drops the
//!   target.
//!
//! Wire default: `{"dialog":null}`. Open targets are internally tagged
//! (`kind`, camelCase), e.g. `{"kind":"provider"}`,
//! `{"kind":"apiProfileName","profileId":null,"copyCurrent":false}`,
//! `{"kind":"modelCapability","field":"VISION"}`,
//! `{"kind":"deleteApiProfile","profileId":"p1"}`,
//! `{"kind":"deepSeekSharePreview","filePath":"/tmp/x.json"}`,
//! `{"kind":"presetEditor","presetId":null}`,
//! `{"kind":"deletePreset","presetId":"p1"}`.
//!
//! Events: `open { dialog }`, `dismiss`, `reset`, `close` (`reset`/`close`
//! clear the open target; `close` is idempotent and keeps the handle usable
//! until freed). Restore ignores unknown fields, treats blank input as
//! defaults, clears blank optional ids, drops targets whose required id /
//! field / file path is blank, and rejects wrong types or non-object JSON.
//! Dialog state is a pure serializable selection; the request/response
//! tokens and the actual save/delete/import work remain with their owning
//! business controllers.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct SettingsDialogsState {
    pub dialog: Option<SettingsDialogTarget>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum SettingsDialogTarget {
    Provider,
    BaseUrl,
    Model,
    ModelManual,
    ModelCapabilities,
    ModelCapability {
        field: String,
    },
    ApiKey,
    ApiProfileName {
        #[serde(default, rename = "profileId")]
        profile_id: Option<String>,
        #[serde(default, rename = "copyCurrent")]
        copy_current: bool,
    },
    DeleteApiProfile {
        #[serde(rename = "profileId")]
        profile_id: String,
    },
    DeleteAll,
    DeepSeekShareLink,
    DeepSeekSharePreview {
        #[serde(rename = "filePath")]
        file_path: String,
    },
    ImportMode,
    ApiStyle,
    Location,
    PresetEditor {
        #[serde(default, rename = "presetId")]
        preset_id: Option<String>,
    },
    DeletePreset {
        #[serde(rename = "presetId")]
        preset_id: String,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum SettingsDialogsEvent {
    Open { dialog: SettingsDialogTarget },
    Dismiss,
    Reset,
    Close,
}

fn clean_id(id: Option<String>) -> Option<String> {
    id.filter(|id| !id.trim().is_empty())
}

fn normalize_target(target: Option<SettingsDialogTarget>) -> Option<SettingsDialogTarget> {
    match target? {
        SettingsDialogTarget::ModelCapability { field } => {
            let field = field.trim().to_string();
            if field.is_empty() {
                None
            } else {
                Some(SettingsDialogTarget::ModelCapability { field })
            }
        }
        SettingsDialogTarget::ApiProfileName {
            profile_id,
            copy_current,
        } => Some(SettingsDialogTarget::ApiProfileName {
            profile_id: clean_id(profile_id),
            copy_current,
        }),
        SettingsDialogTarget::DeleteApiProfile { profile_id } => {
            clean_id(Some(profile_id)).map(|profile_id| SettingsDialogTarget::DeleteApiProfile { profile_id })
        }
        SettingsDialogTarget::DeepSeekSharePreview { file_path } => {
            if file_path.trim().is_empty() {
                None
            } else {
                Some(SettingsDialogTarget::DeepSeekSharePreview { file_path })
            }
        }
        SettingsDialogTarget::PresetEditor { preset_id } => Some(SettingsDialogTarget::PresetEditor {
            preset_id: clean_id(preset_id),
        }),
        SettingsDialogTarget::DeletePreset { preset_id } => {
            clean_id(Some(preset_id)).map(|preset_id| SettingsDialogTarget::DeletePreset { preset_id })
        }
        other => Some(other),
    }
}

impl SettingsDialogsState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        // Require a JSON object so serde cannot read an array as a positional
        // struct; target enum validation stays with the derived Deserialize.
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply(&self, event: &SettingsDialogsEvent) -> Self {
        match event {
            SettingsDialogsEvent::Open { dialog } => Self {
                dialog: normalize_target(Some(dialog.clone())),
            },
            SettingsDialogsEvent::Dismiss
            | SettingsDialogsEvent::Reset
            | SettingsDialogsEvent::Close => Self::default(),
        }
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: SettingsDialogsEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(self) -> Self {
        Self {
            dialog: normalize_target(self.dialog),
        }
    }

    pub fn invariants_hold(&self) -> bool {
        match &self.dialog {
            None => true,
            Some(target) => match target {
                SettingsDialogTarget::ModelCapability { field } => !field.trim().is_empty(),
                SettingsDialogTarget::ApiProfileName { profile_id, .. } => {
                    profile_id.as_ref().is_none_or(|id| !id.trim().is_empty())
                }
                SettingsDialogTarget::DeleteApiProfile { profile_id } => !profile_id.trim().is_empty(),
                SettingsDialogTarget::DeepSeekSharePreview { file_path } => !file_path.trim().is_empty(),
                SettingsDialogTarget::PresetEditor { preset_id } => {
                    preset_id.as_ref().is_none_or(|id| !id.trim().is_empty())
                }
                SettingsDialogTarget::DeletePreset { preset_id } => !preset_id.trim().is_empty(),
                _ => true,
            },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"dialog":null}"#;

    fn open(value: serde_json::Value) -> SettingsDialogsState {
        let event = json!({"type": "open", "dialog": value});
        SettingsDialogsState::default()
            .apply_json(&event.to_string())
            .expect("valid open")
    }

    #[test]
    fn default_and_simple_targets_use_internally_tagged_camel_case_wire() {
        let state = SettingsDialogsState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        for (kind, json) in [
            ("provider", r#"{"dialog":{"kind":"provider"}}"#),
            ("baseUrl", r#"{"dialog":{"kind":"baseUrl"}}"#),
            ("model", r#"{"dialog":{"kind":"model"}}"#),
            ("modelManual", r#"{"dialog":{"kind":"modelManual"}}"#),
            ("modelCapabilities", r#"{"dialog":{"kind":"modelCapabilities"}}"#),
            ("apiKey", r#"{"dialog":{"kind":"apiKey"}}"#),
            ("deleteAll", r#"{"dialog":{"kind":"deleteAll"}}"#),
            ("deepSeekShareLink", r#"{"dialog":{"kind":"deepSeekShareLink"}}"#),
            ("importMode", r#"{"dialog":{"kind":"importMode"}}"#),
            ("apiStyle", r#"{"dialog":{"kind":"apiStyle"}}"#),
            ("location", r#"{"dialog":{"kind":"location"}}"#),
        ] {
            let open = open(json!({"kind": kind}));
            assert_eq!(open.to_json().unwrap(), json, "{kind}");
            assert!(open.invariants_hold());
            assert_eq!(SettingsDialogsState::restore(json).unwrap(), open);
        }
    }

    #[test]
    fn profile_and_capability_targets_keep_ids_and_switches() {
        let name = open(json!({"kind":"apiProfileName","profileId":"p1","copyCurrent":true}));
        assert_eq!(
            name.to_json().unwrap(),
            r#"{"dialog":{"kind":"apiProfileName","profileId":"p1","copyCurrent":true}}"#
        );
        let new_name = open(json!({"kind":"apiProfileName"}));
        assert_eq!(
            new_name.to_json().unwrap(),
            r#"{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":false}}"#
        );
        let copy_from_current = open(json!({"kind":"apiProfileName","copyCurrent":true}));
        assert_eq!(
            copy_from_current.to_json().unwrap(),
            r#"{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}"#
        );
        let blank = open(json!({"kind":"apiProfileName","profileId":"   ","copyCurrent":true}));
        assert_eq!(
            blank.to_json().unwrap(),
            r#"{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}"#
        );

        let cap = open(json!({"kind":"modelCapability","field":" VISION "}));
        assert_eq!(cap.to_json().unwrap(), r#"{"dialog":{"kind":"modelCapability","field":"VISION"}}"#);
        assert!(cap.invariants_hold());
        let blank_cap = open(json!({"kind":"modelCapability","field":"  "}));
        assert_eq!(blank_cap.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn delete_targets_require_ids_and_blank_ids_drop_the_dialog() {
        let delete_profile = open(json!({"kind":"deleteApiProfile","profileId":"p9"}));
        assert_eq!(
            delete_profile.to_json().unwrap(),
            r#"{"dialog":{"kind":"deleteApiProfile","profileId":"p9"}}"#
        );
        assert_eq!(
            open(json!({"kind":"deleteApiProfile","profileId":"  "})).to_json().unwrap(),
            DEFAULT_JSON
        );
        let delete_preset = open(json!({"kind":"deletePreset","presetId":"pr1"}));
        assert_eq!(
            delete_preset.to_json().unwrap(),
            r#"{"dialog":{"kind":"deletePreset","presetId":"pr1"}}"#
        );
        assert_eq!(
            open(json!({"kind":"deletePreset","presetId":""})).to_json().unwrap(),
            DEFAULT_JSON
        );

        let edit = open(json!({"kind":"presetEditor","presetId":"pr2"}));
        assert_eq!(
            edit.to_json().unwrap(),
            r#"{"dialog":{"kind":"presetEditor","presetId":"pr2"}}"#
        );
        let new_edit = open(json!({"kind":"presetEditor"}));
        assert_eq!(
            new_edit.to_json().unwrap(),
            r#"{"dialog":{"kind":"presetEditor","presetId":null}}"#
        );
        let blank_edit = open(json!({"kind":"presetEditor","presetId":"  "}));
        assert_eq!(blank_edit.to_json().unwrap(), r#"{"dialog":{"kind":"presetEditor","presetId":null}}"#);
    }

    #[test]
    fn share_preview_keeps_staged_path_and_rejects_blank_path() {
        let preview = open(json!({"kind":"deepSeekSharePreview","filePath":"/tmp/deepseek-share-1.json"}));
        assert_eq!(
            preview.to_json().unwrap(),
            r#"{"dialog":{"kind":"deepSeekSharePreview","filePath":"/tmp/deepseek-share-1.json"}}"#
        );
        assert!(preview.invariants_hold());
        assert_eq!(
            open(json!({"kind":"deepSeekSharePreview","filePath":"   "})).to_json().unwrap(),
            DEFAULT_JSON
        );
        // Paths with spaces are preserved verbatim (only the blank check trims).
        let spaced = open(json!({"kind":"deepSeekSharePreview","filePath":" C:\\temp\\share file.json "}));
        assert_eq!(
            spaced.to_json().unwrap(),
            r#"{"dialog":{"kind":"deepSeekSharePreview","filePath":" C:\\temp\\share file.json "}}"#
        );
    }

    #[test]
    fn dismiss_reset_and_close_clear_the_target_idempotently() {
        let open = open(json!({"kind":"deleteAll"}));
        for kind in ["dismiss", "reset", "close"] {
            let cleared = open
                .apply_json(&json!({"type": kind}).to_string())
                .unwrap();
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert!(cleared.invariants_hold());
            assert_eq!(
                cleared.apply_json(&json!({"type": kind}).to_string()).unwrap(),
                cleared
            );
        }
        // Opening replaces the previous target; a later invalid open clears it.
        let replaced = open
            .apply_json(r#"{"type":"open","dialog":{"kind":"apiKey"}}"#)
            .unwrap();
        assert_eq!(replaced.to_json().unwrap(), r#"{"dialog":{"kind":"apiKey"}}"#);
        let dropped = replaced
            .apply_json(r#"{"type":"open","dialog":{"kind":"deletePreset","presetId":" "}}"#)
            .unwrap();
        assert_eq!(dropped.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn malformed_events_and_unknown_kinds_are_rejected_without_mutation() {
        let state = open(json!({"kind":"provider"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"open"}"#,
            r#"{"type":"open","dialog":7}"#,
            r#"{"type":"open","dialog":{"kind":"nowhere"}}"#,
            r#"{"type":"open","dialog":{"kind":"deleteApiProfile"}}"#,
            r#"{"type":"open","dialog":{"kind":"presetEditor","presetId":5}}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events/targets are ignored.
        let next = state
            .apply_json(r#"{"type":"open","dialog":{"kind":"provider","future":1},"future":2}"#)
            .unwrap();
        assert_eq!(next, state);
        let dismissed = state
            .apply_json(r#"{"type":"dismiss","future":1}"#)
            .unwrap();
        assert_eq!(dismissed.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn restore_normalizes_stale_targets_and_rejects_bad_shapes() {
        assert_eq!(SettingsDialogsState::restore("  ").unwrap(), SettingsDialogsState::default());
        assert_eq!(SettingsDialogsState::restore("{}").unwrap(), SettingsDialogsState::default());
        assert_eq!(SettingsDialogsState::restore(DEFAULT_JSON).unwrap(), SettingsDialogsState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"dialog":"provider"}"#,
            r#"{"dialog":{"kind":"nowhere"}}"#,
            r#"{"dialog":{"kind":"apiProfileName","copyCurrent":"yes"}}"#,
        ] {
            assert!(SettingsDialogsState::restore(bad).is_err(), "should reject {bad}");
        }
        let normalized = SettingsDialogsState::restore(
            r#"{"dialog":{"kind":"apiProfileName","profileId":"  ","copyCurrent":false},"future":1}"#,
        )
        .unwrap();
        assert_eq!(
            normalized.to_json().unwrap(),
            r#"{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":false}}"#
        );
        let dropped = SettingsDialogsState::restore(
            r#"{"dialog":{"kind":"deleteApiProfile","profileId":"   "}}"#,
        )
        .unwrap();
        assert_eq!(dropped.to_json().unwrap(), DEFAULT_JSON);
        let missing_required = SettingsDialogsState::restore(
            r#"{"dialog":{"kind":"deepSeekSharePreview"}}"#,
        );
        assert!(missing_required.is_err());
    }
}
