//! Working state and profile-snapshot rules for SettingsStore's API-profile
//! registry (Round 180). Pure Rust: no Android types, no SecretBox crypto.

use crate::settings_decode::{parsed_object, Prefs};
use crate::settings_model_ids;
use crate::settings_routing::effective_model_id;
use serde::Serialize;
use serde_json::{json, Map, Value};
use std::collections::HashSet;

pub(crate) const PROFILES: &str = "api_profiles_v1";

#[derive(Debug, Serialize)]
struct Patch {
    key: String,
    kind: &'static str,
    value: Option<Value>,
}

#[derive(Serialize)]
struct PlanResponse {
    patches: Vec<Patch>,
}

pub(crate) struct Work {
    current: Map<String, Value>,
    patches: Vec<Patch>,
}

impl Work {
    pub(crate) fn new(prefs: &Map<String, Value>) -> Self {
        Self {
            current: prefs.clone(),
            patches: Vec::new(),
        }
    }

    pub(crate) fn prefs(&self) -> Prefs<'_> {
        Prefs(&self.current)
    }

    pub(crate) fn set_string(&mut self, key: &str, value: impl Into<String>) {
        let value = Value::String(value.into());
        self.current.insert(key.to_string(), value.clone());
        self.patches.push(Patch {
            key: key.to_string(),
            kind: "string",
            value: Some(value),
        });
    }

    pub(crate) fn set_bool(&mut self, key: &str, value: bool) {
        self.current.insert(key.to_string(), json!(value));
        self.patches.push(Patch {
            key: key.to_string(),
            kind: "bool",
            value: Some(json!(value)),
        });
    }

    pub(crate) fn set_int(&mut self, key: &str, value: i64) {
        self.current.insert(key.to_string(), json!(value));
        self.patches.push(Patch {
            key: key.to_string(),
            kind: "int",
            value: Some(json!(value)),
        });
    }

    pub(crate) fn set_long(&mut self, key: &str, value: i64) {
        self.current.insert(key.to_string(), json!(value));
        self.patches.push(Patch {
            key: key.to_string(),
            kind: "long",
            value: Some(json!(value)),
        });
    }

    pub(crate) fn set_float(&mut self, key: &str, value: f32) {
        self.current.insert(key.to_string(), json!(value));
        self.patches.push(Patch {
            key: key.to_string(),
            kind: "float",
            value: Some(json!(value)),
        });
    }

    pub(crate) fn set_string_set(&mut self, key: &str, values: Vec<String>) {
        let mut seen = HashSet::new();
        let values: Vec<Value> = values
            .into_iter()
            .filter(|value| seen.insert(value.clone()))
            .map(Value::String)
            .collect();
        let value = Value::Array(values);
        self.current.insert(key.to_string(), value.clone());
        self.patches.push(Patch {
            key: key.to_string(),
            kind: "stringSet",
            value: Some(value),
        });
    }

    pub(crate) fn remove(&mut self, key: &str, kind: &'static str) {
        self.current.remove(key);
        self.patches.push(Patch {
            key: key.to_string(),
            kind,
            value: None,
        });
    }
}

pub(crate) fn profile_id(profile: &Value) -> &str {
    profile.get("id").and_then(Value::as_str).unwrap_or("")
}

pub(crate) fn parse_profiles(raw: &str) -> Option<Vec<Value>> {
    let profiles: Vec<Value> = serde_json::from_str(raw).ok()?;
    if profiles.is_empty() {
        return None;
    }
    let mut seen = HashSet::new();
    for profile in &profiles {
        let object = profile.as_object()?;
        let id = object.get("id")?.as_str()?;
        for field in ["name", "providerId", "baseUrl", "modelId"] {
            object.get(field)?.as_str()?;
        }
        if !seen.insert(id.to_string()) {
            return None;
        }
    }
    Some(profiles)
}

pub(crate) fn snapshot_profile(prefs: &Prefs, id: &str, name: &str, last_used_at: i64) -> Value {
    let base_url = prefs.string("base_url", "https://api.deepseek.com");
    json!({
        "id": id,
        "name": name,
        "providerId": prefs.string("provider_id", "DEEPSEEK"),
        "baseUrl": base_url,
        "modelId": effective_model_id(&base_url, &prefs.string("model_id", "deepseek-flash")),
        "apiKeyEncrypted": prefs.string("api_key_enc", ""),
        "apiStyleId": prefs.string("api_style", "AUTO"),
        "modelIds": settings_model_ids::decode(prefs.raw_json("model_ids").unwrap_or("")),
        "modelContextWindows": parsed_object(prefs.raw_json("model_context_windows")),
        "modelMetadata": parsed_object(prefs.raw_json("model_metadata")),
        "modelOverrides": parsed_object(prefs.raw_json("model_overrides")),
        "reasoningLevelId": prefs.string("reasoning_level", "OFF"),
        "temperature": prefs.f32("temperature", 1.0),
        "topP": prefs.f32("top_p", 1.0),
        "maxTokens": prefs.i32("max_tokens", 0),
        "webSearch": prefs.bool("web_search", false),
        "lastUsedAt": last_used_at
    })
}

pub(crate) fn new_profile(
    id: &str,
    name: &str,
    provider_id: &str,
    base_url: &str,
    model_id: &str,
    last_used_at: i64,
) -> Value {
    json!({
        "id": id,
        "name": name,
        "providerId": provider_id,
        "baseUrl": base_url,
        "modelId": model_id,
        "apiKeyEncrypted": "",
        "apiStyleId": "AUTO",
        "modelIds": [],
        "modelContextWindows": {},
        "modelMetadata": {},
        "modelOverrides": {},
        "reasoningLevelId": "OFF",
        "temperature": 1.0,
        "topP": 1.0,
        "maxTokens": 0,
        "webSearch": false,
        "lastUsedAt": last_used_at
    })
}

pub(crate) fn clip_title(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let units: Vec<u16> = trimmed.encode_utf16().take(80).collect();
    Some(String::from_utf16_lossy(&units))
}

pub(crate) fn latest_for_provider(profiles: &[Value], provider_id: &str) -> Option<Value> {
    let mut best: Option<&Value> = None;
    let mut best_at = i64::MIN;
    for profile in profiles {
        if profile.get("providerId").and_then(Value::as_str) == Some(provider_id) {
            let at = profile
                .get("lastUsedAt")
                .and_then(Value::as_i64)
                .unwrap_or(0);
            if best.is_none() || at > best_at {
                best = Some(profile);
                best_at = at;
            }
        }
    }
    best.cloned()
}

pub(crate) fn latest_overall(profiles: &[Value]) -> Option<&Value> {
    let mut best: Option<&Value> = None;
    let mut best_at = i64::MIN;
    for profile in profiles {
        let at = profile
            .get("lastUsedAt")
            .and_then(Value::as_i64)
            .unwrap_or(0);
        if best.is_none() || at > best_at {
            best = Some(profile);
            best_at = at;
        }
    }
    best
}

impl Work {
    pub(crate) fn ensure(
        &mut self,
        legacy_name: &str,
        encrypted_key: Option<String>,
    ) -> Option<Vec<Value>> {
        if let Some(raw) = self.prefs().raw_json(PROFILES) {
            return parse_profiles(raw);
        }
        let legacy = self.prefs().string("api_key", "");
        if !legacy.trim().is_empty() && self.prefs().opt_string("api_key_enc").is_none() {
            self.set_string("api_key_enc", encrypted_key?);
        }
        self.remove("api_key", "string");
        let profile = snapshot_profile(&self.prefs(), "legacy", legacy_name, 0);
        let encoded = serde_json::to_string(&vec![profile.clone()]).ok()?;
        self.set_string(PROFILES, encoded);
        self.set_string("active_api_profile", "legacy");
        Some(vec![profile])
    }

    pub(crate) fn sync_active(&mut self) -> Option<()> {
        let profiles = self.ensure("DeepSeek", None)?;
        let active = self.prefs().string("active_api_profile", "legacy");
        let current = profiles.iter().find(|p| profile_id(p) == active)?;
        let snapshot = snapshot_profile(
            &self.prefs(),
            &active,
            current.get("name").and_then(Value::as_str).unwrap_or(""),
            current
                .get("lastUsedAt")
                .and_then(Value::as_i64)
                .unwrap_or(0),
        );
        let next: Vec<Value> = profiles
            .into_iter()
            .map(|p| {
                if profile_id(&p) == active {
                    snapshot.clone()
                } else {
                    p
                }
            })
            .collect();
        self.set_string(PROFILES, serde_json::to_string(&next).ok()?);
        Some(())
    }

    pub(crate) fn activate(&mut self, profile: &Value) {
        let text = |key: &str, default: &str| {
            profile
                .get(key)
                .and_then(Value::as_str)
                .unwrap_or(default)
                .to_string()
        };
        let id = text("id", "");
        self.set_string("active_api_profile", id);
        self.set_string("provider_id", text("providerId", "DEEPSEEK"));
        self.set_string("base_url", text("baseUrl", ""));
        self.set_string("model_id", text("modelId", ""));
        let key = text("apiKeyEncrypted", "");
        if key.is_empty() {
            self.remove("api_key_enc", "string");
        } else {
            self.set_string("api_key_enc", key);
        }
        self.remove("api_key", "string");
        self.set_string("api_style", text("apiStyleId", "AUTO"));
        let model_ids: Vec<String> = profile
            .get("modelIds")
            .and_then(Value::as_array)
            .map(|items| {
                items
                    .iter()
                    .filter_map(Value::as_str)
                    .map(str::to_string)
                    .collect()
            })
            .unwrap_or_default();
        self.set_string("model_ids", settings_model_ids::encode(&model_ids));
        for (field, key) in [
            ("modelContextWindows", "model_context_windows"),
            ("modelMetadata", "model_metadata"),
            ("modelOverrides", "model_overrides"),
        ] {
            let value = profile.get(field).cloned().unwrap_or_else(|| json!({}));
            if value.as_object().is_some_and(|obj| obj.is_empty()) {
                self.remove(key, "string");
            } else {
                self.set_string(key, serde_json::to_string(&value).unwrap_or_default());
            }
        }
        self.set_string("reasoning_level", text("reasoningLevelId", "OFF"));
        self.set_float(
            "temperature",
            profile
                .get("temperature")
                .and_then(Value::as_f64)
                .unwrap_or(1.0) as f32,
        );
        self.set_float(
            "top_p",
            profile.get("topP").and_then(Value::as_f64).unwrap_or(1.0) as f32,
        );
        self.set_int(
            "max_tokens",
            profile
                .get("maxTokens")
                .and_then(Value::as_i64)
                .unwrap_or(0),
        );
        self.set_bool(
            "web_search",
            profile
                .get("webSearch")
                .and_then(Value::as_bool)
                .unwrap_or(false),
        );
    }
}

pub(crate) fn finish(work: Work) -> Option<String> {
    serde_json::to_string(&PlanResponse {
        patches: work.patches,
    })
    .ok()
}
