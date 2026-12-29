//! Pure state owner behind the UniFFI `SettingsCore` object (P1-1).
//!
//! The heavy schema/routing rules live in the sibling modules. This module only
//! adds the state that used to sit in the Kotlin `ChatStoredSettingsStateController`:
//! the last decoded `StoredSettings` snapshot and the chat-domain settings root
//! (`catalogChanged` / `endpointChanged` / `hasKey` / `catalogInput`).
//!
//! Everything here is synchronous and pure. Hosts keep DataStore, SecretBox,
//! OkHttp and the Compose observation mirror; they pass raw preference JSON and
//! their own clock.

use serde_json::Value;

use crate::chat_stored_settings_state::{ChatStoredSettingsEvent, ChatStoredSettingsState};
use crate::settings_decode::decode as decode_settings;
use crate::settings_profiles::{plan as plan_profiles, profile_get};
use crate::{
    settings_appearance, settings_behavior, settings_config, settings_connection,
    settings_theme,
};

/// Domain command accepted by `SettingsCore::plan` (P1-1).
///
/// Each variant carries the same request JSON dialect the old JNI functions
/// accepted. The *envelope* is typed (`SettingsCommand` -> `SettingsPlan` ->
/// `SettingsError`); `request_json`, patch values and the profile/get result are
/// still JSON-compatible while the full typed `StoredSettings` DTO is pending.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SettingsPlanKind {
    Appearance,
    Theme,
    Behavior,
    Config,
    Connection,
    Profiles,
    ProfileGet,
}

/// One DataStore patch planned by the core.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SettingsPatch {
    pub key: String,
    pub kind: String,
    /// JSON-encoded value; `None` removes the preference key.
    pub value_json: Option<String>,
}

/// Typed outcome of a settings write/read command.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SettingsPlanResult {
    pub patches: Vec<SettingsPatch>,
    /// Semantic rejection code (for example `noModel` or `invalid`).
    pub error: Option<String>,
    /// Raw JSON object returned by `profileGet` (an `ApiProfile`).
    pub result_json: Option<String>,
    /// Original plan JSON, kept as an escape hatch for existing adapters/tests.
    pub raw_json: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SettingsCoreError {
    Invalid(String),
    NotFound(String),
    Unsupported(String),
}

pub struct SettingsCoreState {
    /// Last `StoredSettings` wire JSON produced by `decode`.
    snapshot_json: Option<String>,
    /// Chat-domain root used by `ChatViewModel`.
    stored: ChatStoredSettingsState,
}

impl Default for SettingsCoreState {
    fn default() -> Self {
        Self {
            snapshot_json: None,
            stored: ChatStoredSettingsState::default(),
        }
    }
}

impl SettingsCoreState {
    /// Restore the chat-domain root from a previous `stored_snapshot` JSON.
    /// Invalid restore input starts from the default snapshot, never panics:
    /// stale saved UI state must not block a chat screen.
    pub fn new(restore_stored_json: Option<&str>) -> Self {
        let stored = restore_stored_json
            .and_then(|json| ChatStoredSettingsState::restore(json).ok())
            .unwrap_or_default();
        Self {
            snapshot_json: None,
            stored,
        }
    }

    /// Decode raw DataStore preferences into the full `StoredSettings` wire
    /// JSON and remember it as the current read snapshot.
    pub fn decode(&mut self, payload_json: &str) -> Result<String, SettingsCoreError> {
        let decoded = decode_settings(payload_json)
            .ok_or_else(|| SettingsCoreError::Invalid("settings decode rejected the payload".into()))?;
        self.snapshot_json = Some(decoded.clone());
        Ok(decoded)
    }

    /// Last decoded `StoredSettings` JSON, if `decode` has succeeded yet.
    pub fn snapshot(&self) -> Option<String> {
        self.snapshot_json.clone()
    }

    /// Plan one settings command. Malformed input/unknown ops are `Invalid`;
    /// a missing profile is `NotFound`; everything else is a typed plan.
    pub fn plan(
        &mut self,
        kind: SettingsPlanKind,
        request_json: &str,
    ) -> Result<SettingsPlanResult, SettingsCoreError> {
        let request: Value = serde_json::from_str(request_json)
            .map_err(|error| SettingsCoreError::Invalid(format!("invalid request JSON: {error}")))?;
        if !request.is_object() {
            return Err(SettingsCoreError::Invalid(
                "settings request must be a JSON object".into(),
            ));
        }
        let raw = match kind {
            SettingsPlanKind::Appearance => settings_appearance::plan(request_json),
            SettingsPlanKind::Theme => settings_theme::plan(request_json),
            SettingsPlanKind::Behavior => settings_behavior::plan(request_json),
            SettingsPlanKind::Config => settings_config::plan(request_json),
            SettingsPlanKind::Connection => settings_connection::plan(request_json),
            SettingsPlanKind::Profiles => plan_profiles(request_json),
            SettingsPlanKind::ProfileGet => match profile_get(request_json) {
                Some(profile) => {
                    return Ok(SettingsPlanResult {
                        patches: Vec::new(),
                        error: None,
                        result_json: Some(profile.clone()),
                        raw_json: profile,
                    });
                }
                None => return Err(SettingsCoreError::NotFound("api profile".into())),
            },
        }
        .ok_or_else(|| {
            SettingsCoreError::Invalid(format!(
                "settings request was rejected by the {kind:?} planner"
            ))
        })?;
        let parsed: Value = serde_json::from_str(&raw)
            .map_err(|error| SettingsCoreError::Invalid(format!("invalid plan JSON: {error}")))?;
        let mut patches = Vec::new();
        if let Some(items) = parsed.get("patches").and_then(Value::as_array) {
            for item in items {
                let Some(object) = item.as_object() else {
                    return Err(SettingsCoreError::Invalid(
                        "settings patch must be an object".into(),
                    ));
                };
                let key = object
                    .get("key")
                    .and_then(Value::as_str)
                    .ok_or_else(|| SettingsCoreError::Invalid("patch has no key".into()))?
                    .to_string();
                let patch_kind = object
                    .get("kind")
                    .and_then(Value::as_str)
                    .ok_or_else(|| SettingsCoreError::Invalid("patch has no kind".into()))?
                    .to_string();
                let value_json = match object.get("value") {
                    None | Some(Value::Null) => None,
                    Some(value) => Some(value.to_string()),
                };
                patches.push(SettingsPatch {
                    key,
                    kind: patch_kind,
                    value_json,
                });
            }
        }
        let error = parsed
            .get("error")
            .and_then(Value::as_str)
            .map(str::to_string);
        Ok(SettingsPlanResult {
            patches,
            error,
            result_json: None,
            raw_json: raw,
        })
    }

    /// Publish the current `StoredSettings` object (decoded by `SettingsCore`
    /// or serialized by the host) and return the recomputed chat-domain snapshot.
    pub fn publish_stored_settings(
        &mut self,
        settings_json: &str,
    ) -> Result<String, SettingsCoreError> {
        let settings: Value = serde_json::from_str(settings_json)
            .map_err(|error| SettingsCoreError::Invalid(format!("invalid settings JSON: {error}")))?;
        if !settings.is_object() {
            return Err(SettingsCoreError::Invalid(
                "stored settings must be a JSON object".into(),
            ));
        }
        let event = ChatStoredSettingsEvent::Publish {
            settings: serde_json::from_value(settings)
                .map_err(|error| SettingsCoreError::Invalid(format!("invalid settings shape: {error}")))?,
        };
        self.stored = self.stored.apply(&event);
        self.stored
            .to_json()
            .map_err(|error| SettingsCoreError::Invalid(format!("snapshot encode failed: {error}")))
    }

    /// Reset the chat-domain root to the default snapshot.
    pub fn reset_stored_settings(&mut self) -> Result<String, SettingsCoreError> {
        self.stored = self.stored.apply(&ChatStoredSettingsEvent::Reset);
        self.stored
            .to_json()
            .map_err(|error| SettingsCoreError::Invalid(format!("snapshot encode failed: {error}")))
    }

    /// Current chat-domain root snapshot JSON.
    pub fn stored_snapshot(&self) -> Result<String, SettingsCoreError> {
        self.stored
            .to_json()
            .map_err(|error| SettingsCoreError::Invalid(format!("snapshot encode failed: {error}")))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn decode_payload() -> String {
        json!({
            "prefs": {},
            "decryptedApiKey": "",
            "legacyProfileName": "DeepSeek",
            "minPanelOpacity": 0.36
        })
        .to_string()
    }

    #[test]
    fn decode_returns_snapshot_and_remembers_it() {
        let mut core = SettingsCoreState::default();
        assert_eq!(core.snapshot(), None);
        let decoded = core.decode(&decode_payload()).unwrap();
        assert!(decoded.contains(r#""providerId":"DEEPSEEK""#));
        assert_eq!(core.snapshot().as_deref(), Some(decoded.as_str()));
        assert!(matches!(
            core.decode("not json"),
            Err(SettingsCoreError::Invalid(_))
        ));
        // A rejected decode must not replace the last good snapshot.
        assert_eq!(core.snapshot(), Some(decoded));
    }

    #[test]
    fn plan_maps_typed_patches_and_rejections() {
        let mut core = SettingsCoreState::default();
        let request = json!({
            "op": "setThemeMode",
            "prefs": {},
            "value": "DARK"
        });
        let plan = core
            .plan(SettingsPlanKind::Appearance, &request.to_string())
            .unwrap();
        assert!(plan.error.is_none());
        assert_eq!(plan.patches.len(), 1);
        assert_eq!(plan.patches[0].key, "theme_mode");
        assert_eq!(plan.patches[0].kind, "string");
        assert_eq!(plan.patches[0].value_json.as_deref(), Some("\"DARK\""));
        assert!(plan.result_json.is_none());

        assert!(matches!(
            core.plan(SettingsPlanKind::Appearance, &json!({ "op": "unknown", "prefs": {} }).to_string()),
            Err(SettingsCoreError::Invalid(_))
        ));
        assert!(matches!(
            core.plan(SettingsPlanKind::Appearance, "not json"),
            Err(SettingsCoreError::Invalid(_))
        ));
        assert!(matches!(
            core.plan(SettingsPlanKind::ProfileGet, &json!({ "prefs": {}, "id": "missing" }).to_string()),
            Err(SettingsCoreError::NotFound(_))
        ));
    }

    #[test]
    fn profile_get_returns_result_json() {
        let mut core = SettingsCoreState::default();
        let request = json!({
            "prefs": {},
            "legacyProfileName": "DeepSeek",
            "id": "legacy"
        });
        let plan = core
            .plan(SettingsPlanKind::ProfileGet, &request.to_string())
            .unwrap();
        let profile = plan.result_json.expect("legacy profile");
        assert!(profile.contains(r#""id":"legacy""#));
        assert!(plan.patches.is_empty());
    }

    #[test]
    fn config_rejection_is_a_typed_error_not_a_patch() {
        let mut core = SettingsCoreState::default();
        let request = json!({
            "op": "setImageGenApi",
            "prefs": {},
            "value": { "enabled": true, "adapter": "OPENAI_IMAGES", "modelId": "", "size": "1024x1024", "aspectRatio": "1:1" }
        });
        let plan = core
            .plan(SettingsPlanKind::Config, &request.to_string())
            .unwrap();
        assert_eq!(plan.error.as_deref(), Some("noModel"));
        assert!(plan.patches.is_empty());
    }

    #[test]
    fn stored_settings_publish_reset_and_restore() {
        let mut core = SettingsCoreState::new(None);
        let defaults: Value = serde_json::from_str(&core.stored_snapshot().unwrap()).unwrap();
        assert_eq!(defaults["hasKey"], json!(false));
        assert_eq!(defaults["providerKind"], json!("DEEPSEEK"));

        let settings = json!({
            "providerId": "CUSTOM",
            "baseUrl": "https://one.example/v1",
            "modelId": "m1",
            "apiKey": "sk-live",
            "apiStyleId": "AUTO",
            "modelIds": ["m1"],
            "modelContextWindows": { "m1": 32000 },
            "modelMetadata": {},
            "modelOverrides": {},
            "themeModeId": "DARK"
        });
        let snapshot: Value =
            serde_json::from_str(&core.publish_stored_settings(&settings.to_string()).unwrap())
                .unwrap();
        assert_eq!(snapshot["hasKey"], json!(true));
        assert_eq!(snapshot["providerKind"], json!("CUSTOM"));
        assert_eq!(snapshot["apiStyle"], json!("OPENAI"));
        assert_eq!(snapshot["endpointChanged"], json!(true));
        assert_eq!(snapshot["catalogChanged"], json!(true));
        assert_eq!(snapshot["catalogInput"]["modelIds"], json!(["m1"]));
        assert_eq!(snapshot["settings"]["themeModeId"], json!("DARK"));

        let same: Value =
            serde_json::from_str(&core.publish_stored_settings(&settings.to_string()).unwrap())
                .unwrap();
        assert_eq!(same["endpointChanged"], json!(false));
        assert_eq!(same["catalogChanged"], json!(false));

        let restored = SettingsCoreState::new(Some(&core.stored_snapshot().unwrap()));
        let restored_snapshot: Value =
            serde_json::from_str(&restored.stored_snapshot().unwrap()).unwrap();
        assert_eq!(restored_snapshot["settings"], snapshot["settings"]);
        assert_eq!(restored_snapshot["hasKey"], json!(true));

        let reset: Value =
            serde_json::from_str(&core.reset_stored_settings().unwrap()).unwrap();
        assert_eq!(reset["hasKey"], json!(false));
        assert_eq!(reset["settings"]["providerId"], json!("DEEPSEEK"));
        assert!(matches!(
            core.publish_stored_settings("not json"),
            Err(SettingsCoreError::Invalid(_))
        ));
    }
}
