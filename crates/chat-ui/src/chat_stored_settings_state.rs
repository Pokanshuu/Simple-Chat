//! Rust-owned `StoredSettings` root snapshot for `ChatViewModel`.
//!
//! Round 175 moves the last non-message ViewModel-owned settings root out of
//! Compose: `settingsStore.flow` no longer writes a ViewModel `mutableStateOf`.
//! Kotlin sends the full serialized `StoredSettings` wire object; Rust keeps
//! that snapshot (including fields outside this crate's routing subset through
//! `extra`) and owns the chat-domain derivations that used to be split across
//! `ChatViewModel` and six private `previous*` fields:
//!
//! - provider kind fallback (`DEEPSEEK` / `OPENCODE_GO` / `CUSTOM`);
//! - `hasKey` (trimmed API key non-empty);
//! - endpoint changes (provider or base URL) and picker-catalog changes
//!   (provider, model ids, windows, metadata or overrides) against the previous
//!   accepted snapshot;
//! - a typed `catalogInput` carrying exactly what the Kotlin `ModelCatalog`
//!   builder needs, so the old `previous*` diff state is deleted.
//!
//! `catalogChanged` is the "rebuild picker models" signal: a base-URL change
//! does not alter the catalog input itself but still rebuilds models in the
//! old ViewModel (`endpointChanged || catalog fields changed`), so it is
//! included here. SettingsStore/DataStore remains the storage adapter; Rust
//! owns the live settings root consumed by the chat screen.

use crate::settings_routing::ApiStyle;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::collections::BTreeMap;

fn default_provider_id() -> String {
    "DEEPSEEK".to_string()
}

fn default_base_url() -> String {
    "https://api.deepseek.com".to_string()
}

fn default_model_id() -> String {
    "deepseek-flash".to_string()
}

fn default_api_style_id() -> String {
    "AUTO".to_string()
}

fn empty_object() -> Value {
    Value::Object(Map::new())
}

fn object_or_empty(value: Value) -> Value {
    if value.is_object() {
        value
    } else {
        empty_object()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum StoredProviderKind {
    #[default]
    Deepseek,
    OpencodeGo,
    Custom,
}

impl StoredProviderKind {
    fn from_provider_id(provider_id: &str) -> Self {
        match provider_id {
            "OPENCODE_GO" => Self::OpencodeGo,
            "CUSTOM" => Self::Custom,
            // Matches the old Kotlin runCatching fallback: unknown ids mean DeepSeek.
            _ => Self::Deepseek,
        }
    }

    fn as_str(self) -> &'static str {
        match self {
            Self::Deepseek => "DEEPSEEK",
            Self::OpencodeGo => "OPENCODE_GO",
            Self::Custom => "CUSTOM",
        }
    }
}

/// Chat-domain subset of the serialized `StoredSettings` object.
///
/// Every field is camelCase on the wire. Unknown fields (appearance, typography,
/// profiles, voice configs, sync, ...) are kept verbatim in `extra` and merged
/// back on serialization, so the Kotlin `@Serializable StoredSettings` DTO
/// round-trips without a second hand-written mapper.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct StoredSettingsData {
    #[serde(default = "default_provider_id")]
    pub provider_id: String,
    #[serde(default = "default_base_url")]
    pub base_url: String,
    #[serde(default = "default_model_id")]
    pub model_id: String,
    pub api_key: String,
    #[serde(default = "default_api_style_id")]
    pub api_style_id: String,
    pub model_ids: Vec<String>,
    pub model_context_windows: BTreeMap<String, i32>,
    #[serde(default = "empty_object")]
    pub model_metadata: Value,
    #[serde(default = "empty_object")]
    pub model_overrides: Value,
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

impl Default for StoredSettingsData {
    fn default() -> Self {
        Self {
            provider_id: default_provider_id(),
            base_url: default_base_url(),
            model_id: default_model_id(),
            api_key: String::new(),
            api_style_id: default_api_style_id(),
            model_ids: Vec::new(),
            model_context_windows: BTreeMap::new(),
            model_metadata: empty_object(),
            model_overrides: empty_object(),
            extra: BTreeMap::new(),
        }
    }
}

impl StoredSettingsData {
    fn normalized(mut self) -> Self {
        self.model_metadata = object_or_empty(self.model_metadata);
        self.model_overrides = object_or_empty(self.model_overrides);
        self
    }
}

/// Exact inputs the Kotlin `ModelCatalog.pickerModels(...)` adapter needs.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct StoredModelCatalogInput {
    pub provider_kind: StoredProviderKind,
    pub model_ids: Vec<String>,
    pub model_context_windows: BTreeMap<String, i32>,
    pub model_metadata: Value,
    pub model_overrides: Value,
}

impl Default for StoredModelCatalogInput {
    fn default() -> Self {
        Self {
            provider_kind: StoredProviderKind::Deepseek,
            model_ids: Vec::new(),
            model_context_windows: BTreeMap::new(),
            model_metadata: empty_object(),
            model_overrides: empty_object(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatStoredSettingsEvent {
    Publish { settings: StoredSettingsData },
    Reset,
    Close,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatStoredSettingsState {
    pub settings: StoredSettingsData,
    pub has_key: bool,
    pub provider_kind: StoredProviderKind,
    pub api_style: ApiStyle,
    /// Base URL or provider changed on the last publish.
    pub endpoint_changed: bool,
    /// Picker models must be rebuilt on the last publish (includes endpoints).
    pub catalog_changed: bool,
    pub catalog_input: StoredModelCatalogInput,
    #[serde(skip)]
    previous_provider_kind: Option<StoredProviderKind>,
    #[serde(skip)]
    previous_base_url: Option<String>,
    #[serde(skip)]
    previous_catalog_input: Option<StoredModelCatalogInput>,
}

impl Default for ChatStoredSettingsState {
    fn default() -> Self {
        let settings = StoredSettingsData::default();
        let provider_kind = StoredProviderKind::Deepseek;
        let catalog_input = Self::catalog_input_of(&settings, provider_kind);
        let api_style = ApiStyle::resolve(
            provider_kind.as_str(),
            &settings.api_style_id,
            &settings.base_url,
        );
        Self {
            settings,
            has_key: false,
            provider_kind,
            api_style,
            endpoint_changed: false,
            catalog_changed: false,
            catalog_input,
            previous_provider_kind: None,
            previous_base_url: None,
            previous_catalog_input: None,
        }
    }
}

impl ChatStoredSettingsState {
    fn catalog_input_of(
        settings: &StoredSettingsData,
        provider_kind: StoredProviderKind,
    ) -> StoredModelCatalogInput {
        StoredModelCatalogInput {
            provider_kind,
            model_ids: settings.model_ids.clone(),
            model_context_windows: settings.model_context_windows.clone(),
            model_metadata: settings.model_metadata.clone(),
            model_overrides: settings.model_overrides.clone(),
        }
    }

    /// Recompute derived fields from the stored settings. A restored snapshot
    /// starts without diff baselines, so the first publish reports a refresh.
    fn rederived(mut self) -> Self {
        self.settings = self.settings.normalized();
        self.provider_kind = StoredProviderKind::from_provider_id(&self.settings.provider_id);
        self.has_key = !self.settings.api_key.trim().is_empty();
        self.api_style = ApiStyle::resolve(
            self.provider_kind.as_str(),
            &self.settings.api_style_id,
            &self.settings.base_url,
        );
        self.catalog_input = Self::catalog_input_of(&self.settings, self.provider_kind);
        self.endpoint_changed = false;
        self.catalog_changed = false;
        self.previous_provider_kind = None;
        self.previous_base_url = None;
        self.previous_catalog_input = None;
        self
    }

    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let parsed: Self = serde_json::from_str(json)?;
        Ok(parsed.rederived())
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatStoredSettingsEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatStoredSettingsEvent) -> Self {
        match event {
            ChatStoredSettingsEvent::Publish { settings } => self.publish(settings.clone()),
            ChatStoredSettingsEvent::Reset | ChatStoredSettingsEvent::Close => Self::default(),
        }
    }

    fn publish(&self, incoming: StoredSettingsData) -> Self {
        let settings = incoming.normalized();
        let provider_kind = StoredProviderKind::from_provider_id(&settings.provider_id);
        let api_style = ApiStyle::resolve(
            provider_kind.as_str(),
            &settings.api_style_id,
            &settings.base_url,
        );
        let endpoint_changed = self.previous_provider_kind != Some(provider_kind)
            || self.previous_base_url.as_deref() != Some(settings.base_url.as_str());
        let catalog_input = Self::catalog_input_of(&settings, provider_kind);
        let catalog_changed =
            endpoint_changed || self.previous_catalog_input.as_ref() != Some(&catalog_input);
        let has_key = !settings.api_key.trim().is_empty();
        let mut next = Self {
            settings,
            has_key,
            provider_kind,
            api_style,
            endpoint_changed,
            catalog_changed,
            catalog_input,
            previous_provider_kind: Some(provider_kind),
            previous_base_url: None,
            previous_catalog_input: None,
        };
        next.previous_base_url = Some(next.settings.base_url.clone());
        next.previous_catalog_input = Some(next.catalog_input.clone());
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn publish_event(settings: Value) -> String {
        json!({ "type": "publish", "settings": settings }).to_string()
    }

    fn settings(provider: &str, base_url: &str, api_key: &str, model_ids: &[&str]) -> Value {
        let mut windows = Map::new();
        windows.insert("m1".into(), json!(32_000));
        json!({
            "providerId": provider,
            "baseUrl": base_url,
            "modelId": "m1",
            "apiKey": api_key,
            "modelIds": model_ids,
            "modelContextWindows": windows,
            "modelMetadata": { "m1": { "supportsVision": true } },
            "modelOverrides": {},
            "themeModeId": "DARK",
            "crossChatMemory": false,
        })
    }

    #[test]
    fn default_snapshot_round_trips_with_derived_defaults() {
        let state = ChatStoredSettingsState::default();
        let json = state.to_json().unwrap();
        assert!(json.contains(r#""providerId":"DEEPSEEK""#));
        assert!(json.contains(r#""providerKind":"DEEPSEEK""#));
        assert!(json.contains(r#""hasKey":false"#));
        assert!(json.contains(r#""apiStyle":"ANTHROPIC""#));
        assert!(json.contains(r#""endpointChanged":false"#));
        assert!(json.contains(r#""catalogChanged":false"#));
        let restored = ChatStoredSettingsState::restore(&json).unwrap();
        assert_eq!(restored, state);
    }

    #[test]
    fn publish_tracks_endpoint_and_catalog_changes_and_keeps_extra_fields() {
        let first = settings("CUSTOM", "https://one.example/v1", "sk-live", &["m1", "m2"]);
        let state = ChatStoredSettingsState::default()
            .apply_json(&publish_event(first.clone()))
            .unwrap();
        assert!(state.has_key);
        assert_eq!(state.provider_kind, StoredProviderKind::Custom);
        assert_eq!(state.api_style, ApiStyle::Openai);
        assert!(state.endpoint_changed);
        assert!(state.catalog_changed);
        assert_eq!(state.catalog_input.model_ids, vec!["m1", "m2"]);
        assert_eq!(
            state.catalog_input.model_context_windows.get("m1"),
            Some(&32_000)
        );
        assert_eq!(
            state.catalog_input.model_metadata["m1"]["supportsVision"],
            json!(true)
        );
        assert_eq!(
            state.settings.extra.get("themeModeId"),
            Some(&json!("DARK"))
        );
        assert_eq!(
            state.settings.extra.get("crossChatMemory"),
            Some(&json!(false))
        );
        let wire = state.to_json().unwrap();
        assert!(wire.contains(r#""themeModeId":"DARK""#));
        assert!(wire.contains(r#""crossChatMemory":false"#));

        // Same settings again: no endpoint/catalog rebuild.
        let again = state.apply_json(&publish_event(first)).unwrap();
        assert!(!again.endpoint_changed);
        assert!(!again.catalog_changed);
        assert_eq!(again.settings, state.settings);

        // Catalog-only change (new model id) still rebuilds the picker.
        let catalog = settings(
            "CUSTOM",
            "https://one.example/v1",
            "sk-live",
            &["m1", "m2", "m3"],
        );
        let next = again.apply_json(&publish_event(catalog)).unwrap();
        assert!(!next.endpoint_changed);
        assert!(next.catalog_changed);
        assert_eq!(next.catalog_input.model_ids, vec!["m1", "m2", "m3"]);

        // Base URL-only change: catalog input is identical, but picker rebuild is
        // still required (the old condition was endpointChanged || catalog fields).
        let moved = settings(
            "CUSTOM",
            "https://two.example/v1",
            "sk-live",
            &["m1", "m2", "m3"],
        );
        let next = next.apply_json(&publish_event(moved)).unwrap();
        assert!(next.endpoint_changed);
        assert!(next.catalog_changed);
        assert_eq!(next.settings.base_url, "https://two.example/v1");
    }

    #[test]
    fn unknown_provider_falls_back_and_blank_key_is_not_a_key() {
        let state = ChatStoredSettingsState::default()
            .apply_json(&publish_event(settings(
                "BOGUS",
                "https://gateway.example/v1",
                " \t\n ",
                &[],
            )))
            .unwrap();
        assert_eq!(state.provider_kind, StoredProviderKind::Deepseek);
        assert!(!state.has_key);
        // The raw provider id is preserved; only the derived kind falls back.
        assert_eq!(state.settings.provider_id, "BOGUS");

        let keyed = ChatStoredSettingsState::default()
            .apply_json(&publish_event(settings(
                "OPENCODE_GO",
                "https://opencode.ai/zen/go/v1",
                " sk-opencode ",
                &[],
            )))
            .unwrap();
        assert_eq!(keyed.provider_kind, StoredProviderKind::OpencodeGo);
        assert!(keyed.has_key);
    }

    #[test]
    fn derives_api_style_from_auto_paths_and_explicit_override() {
        let style = |provider: &str, base_url: &str, explicit: Option<&str>| {
            let mut value = settings(provider, base_url, "sk", &[]);
            if let Some(id) = explicit {
                value["apiStyleId"] = json!(id);
            }
            ChatStoredSettingsState::default()
                .apply_json(&publish_event(value))
                .unwrap()
                .api_style
        };
        assert_eq!(
            style("CUSTOM", "https://gateway.example/v1", None),
            ApiStyle::Openai
        );
        assert_eq!(
            style("CUSTOM", "https://gateway.example/v1/responses/", None),
            ApiStyle::OpenaiResponses
        );
        assert_eq!(
            style("DEEPSEEK", "https://api.deepseek.com", None),
            ApiStyle::Anthropic
        );
        assert_eq!(
            style(
                "DEEPSEEK",
                "https://api.deepseek.com/v1/chat/completions",
                None
            ),
            ApiStyle::Openai
        );
        assert_eq!(
            style(
                "CUSTOM",
                "https://gateway.example/v1/chat/completions",
                Some("ANTHROPIC")
            ),
            ApiStyle::Anthropic
        );
        assert_eq!(
            style("DEEPSEEK", "https://api.deepseek.com", Some("BOGUS")),
            ApiStyle::Anthropic
        );
    }

    #[test]
    fn reset_clears_snapshot_and_restore_recomputes_without_old_baselines() {
        let first = settings("CUSTOM", "https://one.example/v1", "sk-live", &["m1"]);
        let published = ChatStoredSettingsState::default()
            .apply_json(&publish_event(first))
            .unwrap();
        let reset = published.apply_json(r#"{"type":"reset"}"#).unwrap();
        assert_eq!(reset, ChatStoredSettingsState::default());

        // A restored snapshot recomputes derived fields, and the next identical
        // publish reports a refresh because no diff baseline was restored.
        let wire = published.to_json().unwrap();
        let restored = ChatStoredSettingsState::restore(&wire).unwrap();
        assert!(restored.has_key);
        assert_eq!(restored.provider_kind, StoredProviderKind::Custom);
        assert!(!restored.endpoint_changed);
        assert!(!restored.catalog_changed);
        assert_eq!(
            restored.settings.extra.get("themeModeId"),
            Some(&json!("DARK"))
        );
        let next = restored
            .apply_json(&publish_event(settings(
                "CUSTOM",
                "https://one.example/v1",
                "sk-live",
                &["m1"],
            )))
            .unwrap();
        assert!(next.endpoint_changed);
        assert!(next.catalog_changed);
        assert!(ChatStoredSettingsState::restore("{not json").is_err());
        assert_eq!(
            ChatStoredSettingsState::restore("  ").unwrap(),
            ChatStoredSettingsState::default()
        );
    }
}
