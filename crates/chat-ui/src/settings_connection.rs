//! Connection/model/web-search SettingsStore write commands (Round 181).
//!
//! Rust plans the business rules that used to live in `editApi` blocks:
//! endpoint-change detection + model-catalog invalidation, API-key
//! normalization (with SecretBox ciphertext supplied by Kotlin), expected
//! profile guards, web-search optimistic write ids and active-profile sync.
//! Output is the same typed DataStore patch contract as `settings_profiles`.

use crate::api_key;
use crate::settings_profile_state::{finish, Work};
use serde::Deserialize;
use serde_json::{Map, Value};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ConnectionRequest {
    op: String,
    prefs: Map<String, Value>,
    legacy_profile_name: String,
    encrypted_legacy_key: Option<String>,
    expected_profile_id: Option<String>,
    provider_id: Option<String>,
    base_url: Option<String>,
    model_id: Option<String>,
    api_key: Option<String>,
    encrypted_api_key: Option<String>,
    level_id: Option<String>,
    value_float: Option<f64>,
    value_int: Option<i64>,
    enabled: Option<bool>,
    profile_id: Option<String>,
    write_id: Option<String>,
    style_id: Option<String>,
}

fn clear_catalog(work: &mut Work) {
    work.remove("model_ids", "string");
    work.remove("model_context_windows", "string");
    work.remove("model_metadata", "string");
}

fn clear_catalog_and_overrides(work: &mut Work) {
    clear_catalog(work);
    work.remove("model_overrides", "string");
}

/// Plan a connection-settings command into DataStore patches.
pub fn plan(input_json: &str) -> Option<String> {
    let request: ConnectionRequest = serde_json::from_str(input_json).ok()?;
    let legacy_name = if request.legacy_profile_name.trim().is_empty() {
        "DeepSeek"
    } else {
        request.legacy_profile_name.as_str()
    };
    let mut work = Work::new(&request.prefs);
    work.ensure(legacy_name, request.encrypted_legacy_key.clone())?;
    if let Some(expected) = request
        .expected_profile_id
        .as_deref()
        .or(request.profile_id.as_deref())
    {
        if work.prefs().string("active_api_profile", "legacy") != expected {
            return finish(work);
        }
    }

    match request.op.as_str() {
        "ensure" => {}
        "setProvider" => {
            let provider_id = request.provider_id.clone()?;
            let base_url = request.base_url.as_deref()?.trim().to_string();
            let model_id = request.model_id.clone()?;
            let changed = work.prefs().get("provider_id").and_then(Value::as_str)
                != Some(provider_id.as_str())
                || work.prefs().get("base_url").and_then(Value::as_str) != Some(base_url.as_str());
            if changed {
                clear_catalog_and_overrides(&mut work);
            }
            work.set_string("provider_id", provider_id);
            work.set_string("base_url", base_url);
            work.set_string("model_id", model_id);
            work.sync_active()?;
        }
        "setBaseUrl" => {
            let base_url = request.base_url.as_deref()?.trim().to_string();
            let current = work
                .prefs()
                .get("base_url")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .to_string();
            if current != base_url {
                clear_catalog_and_overrides(&mut work);
            }
            work.set_string("base_url", base_url);
            work.sync_active()?;
        }
        "setModel" => {
            work.set_string("model_id", request.model_id.clone()?);
            work.sync_active()?;
        }
        "setApiKey" => {
            let normalized = api_key::normalize(request.api_key.as_deref()?);
            clear_catalog(&mut work);
            work.remove("api_key", "string");
            if normalized.is_empty() {
                work.remove("api_key_enc", "string");
            } else {
                work.set_string("api_key_enc", request.encrypted_api_key.clone()?);
            }
            work.sync_active()?;
        }
        "setReasoningLevel" => {
            work.set_string("reasoning_level", request.level_id.clone()?);
            work.sync_active()?;
        }
        "setTemperature" => {
            work.set_float("temperature", request.value_float? as f32);
            work.sync_active()?;
        }
        "setTopP" => {
            work.set_float("top_p", request.value_float? as f32);
            work.sync_active()?;
        }
        "setMaxTokens" => {
            work.set_int("max_tokens", request.value_int?);
            work.sync_active()?;
        }
        "setWebSearch" => {
            work.set_bool("web_search", request.enabled?);
            work.set_string("web_search_write_id", request.write_id.clone()?);
            work.sync_active()?;
        }
        "setApiStyle" => {
            let style_id = request.style_id.clone()?;
            if work.prefs().get("api_style").and_then(Value::as_str) != Some(style_id.as_str()) {
                clear_catalog(&mut work);
            }
            work.set_string("api_style", style_id);
            work.sync_active()?;
        }
        _ => return None,
    }
    finish(work)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn state() -> Map<String, Value> {
        json!({
            "provider_id": "DEEPSEEK",
            "base_url": "https://api.deepseek.com",
            "model_id": "deepseek-flash",
            "model_ids": "a\nb",
            "model_context_windows": "{\"a\":1}",
            "model_metadata": "{\"a\":{}}",
            "model_overrides": "{\"a\":{}}",
            "api_key_enc": "old-enc"
        })
        .as_object()
        .cloned()
        .unwrap()
    }

    fn apply(state: &mut Map<String, Value>, raw: &str) {
        let value: Value = serde_json::from_str(raw).unwrap();
        for patch in value["patches"].as_array().unwrap() {
            let key = patch["key"].as_str().unwrap();
            if patch["value"].is_null() {
                state.remove(key);
            } else {
                state.insert(key.to_string(), patch["value"].clone());
            }
        }
    }

    fn run(state: &mut Map<String, Value>, op: &str, extra: Value) {
        let mut request = json!({
            "op": op,
            "prefs": state,
            "legacyProfileName": "DeepSeek"
        });
        for (key, value) in extra.as_object().unwrap() {
            request[key] = value.clone();
        }
        let raw = plan(&request.to_string()).unwrap_or_else(|| panic!("plan failed for {op}"));
        apply(state, &raw);
    }

    #[test]
    fn endpoint_and_style_changes_invalidate_the_right_catalog_parts() {
        let mut state = state();
        run(
            &mut state,
            "setBaseUrl",
            json!({"baseUrl":"  https://api.deepseek.com  "}),
        );
        assert!(state.contains_key("model_ids"));
        assert!(state.contains_key("model_overrides"));
        run(
            &mut state,
            "setBaseUrl",
            json!({"baseUrl":"https://gw.example/v1"}),
        );
        assert!(!state.contains_key("model_ids"));
        assert!(!state.contains_key("model_context_windows"));
        assert!(!state.contains_key("model_metadata"));
        assert!(!state.contains_key("model_overrides"));
        assert_eq!(state["base_url"], json!("https://gw.example/v1"));

        state.insert("model_ids".into(), json!("keep"));
        state.insert("model_overrides".into(), json!("{\"m\":{}}"));
        run(&mut state, "setApiStyle", json!({"styleId":"OPENAI"}));
        assert!(!state.contains_key("model_ids"));
        assert!(state.contains_key("model_overrides"));
        assert_eq!(state["api_style"], json!("OPENAI"));
    }

    #[test]
    fn api_key_normalizes_clears_catalog_and_updates_active_profile() {
        let mut state = state();
        run(
            &mut state,
            "setApiKey",
            json!({"apiKey":" sk-\nnew ","encryptedApiKey":"new-enc"}),
        );
        assert_eq!(state["api_key_enc"], json!("new-enc"));
        assert!(!state.contains_key("api_key"));
        assert!(!state.contains_key("model_ids"));
        let profiles: Value =
            serde_json::from_str(state["api_profiles_v1"].as_str().unwrap()).unwrap();
        assert_eq!(profiles[0]["apiKeyEncrypted"], json!("new-enc"));
        run(&mut state, "setApiKey", json!({"apiKey":"   "}));
        assert!(!state.contains_key("api_key_enc"));
        assert!(state.contains_key("provider_id"));
    }

    #[test]
    fn expected_profile_guard_and_web_search_write_id_are_preserved() {
        let mut state = state();
        run(&mut state, "ensure", json!({}));
        let before = state.clone();
        run(
            &mut state,
            "setModel",
            json!({"modelId":"other","expectedProfileId":"stale"}),
        );
        assert_eq!(state["model_id"], before["model_id"]);
        run(
            &mut state,
            "setWebSearch",
            json!({"enabled":true,"expectedProfileId":"legacy","writeId":"w1"}),
        );
        assert_eq!(state["web_search"], json!(true));
        assert_eq!(state["web_search_write_id"], json!("w1"));
        assert_eq!(state["model_id"], before["model_id"]);
        let profiles: Value =
            serde_json::from_str(state["api_profiles_v1"].as_str().unwrap()).unwrap();
        assert_eq!(profiles[0]["webSearch"], json!(true));
    }
}
