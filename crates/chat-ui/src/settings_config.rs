//! SettingsStore sync/location/image/voice configuration writes (Round 187).
//!
//! Rust owns sync normalization and logout key removal, location-region
//! normalization and ImageGen/Voice adapter validation + JSON encoding.
//! Service API URL validation stays with the network layer for now; SecretBox
//! password encryption and sync device UUID generation remain Kotlin/Android.

use crate::latest_reminder;
use crate::settings_profile_state::{finish, Work};
use serde::Deserialize;
use serde_json::{json, Map, Value};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ConfigRequest {
    op: String,
    prefs: Map<String, Value>,
    value: Option<Value>,
    files: Option<bool>,
}

fn string_value(request: &ConfigRequest) -> Option<String> {
    request.value.as_ref()?.as_str().map(str::to_string)
}

fn bool_value(request: &ConfigRequest) -> Option<bool> {
    request.value.as_ref()?.as_bool()
}

fn int_value(request: &ConfigRequest) -> Option<i64> {
    request.value.as_ref()?.as_i64()
}

fn module_error(code: &'static str) -> Option<String> {
    serde_json::to_string(&json!({ "error": code })).ok()
}

fn valid_image_size(size: &str) -> bool {
    let Some((width, height)) = size.split_once('x') else {
        return false;
    };
    let digits = |part: &str| {
        (2..=5).contains(&part.len()) && part.bytes().all(|byte| byte.is_ascii_digit())
    };
    digits(width) && digits(height)
}

fn validate_image(config: &Value) -> Result<(), &'static str> {
    let Some(object) = config.as_object() else {
        return Err("invalid");
    };
    let Some(adapter) = object.get("adapter").and_then(Value::as_str) else {
        return Err("invalid");
    };
    if !matches!(adapter, "OPENAI_IMAGES" | "GEMINI" | "DASHSCOPE") {
        return Err("invalid");
    }
    let Some(enabled) = object.get("enabled").and_then(Value::as_bool) else {
        return Err("invalid");
    };
    let Some(model_id) = object.get("modelId").and_then(Value::as_str) else {
        return Err("invalid");
    };
    if enabled && model_id.trim().is_empty() {
        return Err("noModel");
    }
    let Some(size) = object.get("size").and_then(Value::as_str) else {
        return Err("invalid");
    };
    if !valid_image_size(size) {
        return Err("invalid");
    }
    let Some(aspect) = object.get("aspectRatio").and_then(Value::as_str) else {
        return Err("invalid");
    };
    if !matches!(
        aspect,
        "1:1" | "3:2" | "2:3" | "4:3" | "3:4" | "16:9" | "9:16" | "21:9"
    ) {
        return Err("invalid");
    }
    let Some(gemini_size) = object.get("geminiImageSize").and_then(Value::as_str) else {
        return Err("invalid");
    };
    if !matches!(gemini_size, "1K" | "2K" | "4K") {
        return Err("invalid");
    }
    Ok(())
}

fn validate_voice(config: &Value) -> bool {
    matches!(
        config.get("adapter").and_then(Value::as_str),
        Some("OPENAI_TTS" | "CUSTOM_OPENAI" | "DASHSCOPE_TTS")
    )
}

fn validate_service(config: &Value) -> bool {
    let Some(object) = config.as_object() else {
        return false;
    };
    let count_ok = object
        .get("count")
        .and_then(Value::as_i64)
        .is_some_and(|count| (1..=50).contains(&count));
    let chars_ok = object
        .get("longTextChars")
        .and_then(Value::as_i64)
        .is_some_and(|chars| (4_000..=1_000_000).contains(&chars));
    let purpose_ok = matches!(
        object.get("purpose").and_then(Value::as_str),
        Some("user_data" | "text_recognition" | "rich_layout_recognition")
    );
    count_ok && chars_ok && purpose_ok
}

/// Plan a sync/location/image/voice settings write into DataStore patches.
pub fn plan(input_json: &str) -> Option<String> {
    let request: ConfigRequest = serde_json::from_str(input_json).ok()?;
    let mut work = Work::new(&request.prefs);

    match request.op.as_str() {
        "setSyncBaseUrl" => {
            let value = string_value(&request)?;
            work.set_string("sync_base_url", value.trim().trim_end_matches('/'));
        }
        "setSyncUsername" => {
            work.set_string("sync_username", string_value(&request)?.trim());
        }
        "setSyncRootDir" => {
            let value = string_value(&request)?;
            let trimmed = value.trim().trim_matches('/');
            let normalized = if trimmed.is_empty() {
                "SimpleChat"
            } else {
                trimmed
            };
            work.set_string("sync_root_dir", normalized);
        }
        "setSyncWifiOnly" => work.set_bool("sync_wifi_only", bool_value(&request)?),
        "setSyncEnabled" => work.set_bool("sync_enabled", bool_value(&request)?),
        "setSyncLastAt" => work.set_long("sync_last_at", int_value(&request)?),
        "setSyncDeviceName" => {
            work.set_string("sync_device_name", string_value(&request)?.trim());
        }
        "clearSyncConfig" => {
            work.remove("sync_base_url", "string");
            work.remove("sync_username", "string");
            work.remove("sync_password_enc", "string");
            work.remove("sync_last_at", "long");
            work.set_bool("sync_enabled", false);
        }
        "setLocationRegion" => {
            work.set_string(
                "location_region",
                latest_reminder::normalize_region(&string_value(&request)?),
            );
        }
        "setImageGenApi" => {
            let value = request.value.clone()?;
            if let Err(code) = validate_image(&value) {
                return module_error(code);
            }
            work.set_string("image_gen_api_config", serde_json::to_string(&value).ok()?);
        }
        "setVoiceApi" => {
            let value = request.value.clone()?;
            if !validate_voice(&value) {
                return module_error("invalid");
            }
            work.set_string("voice_api_config", serde_json::to_string(&value).ok()?);
        }
        "setServiceApi" => {
            let files = request.files?;
            let value = request.value.clone()?;
            if !validate_service(&value) {
                return module_error("invalid");
            }
            let key = if files {
                "files_api_config"
            } else {
                "search_api_config"
            };
            work.set_string(key, serde_json::to_string(&value).ok()?);
        }
        _ => return None,
    }
    finish(work)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn call(
        state: &mut Map<String, Value>,
        op: &str,
        value: Option<Value>,
    ) -> Result<String, String> {
        let mut request = json!({"op": op, "prefs": state});
        if let Some(value) = value {
            request["value"] = value;
        }
        let raw = plan(&request.to_string()).expect("plan should be produced");
        let response: Value = serde_json::from_str(&raw).unwrap();
        if let Some(error) = response.get("error").and_then(Value::as_str) {
            return Err(error.to_string());
        }
        for patch in response["patches"].as_array().unwrap() {
            let key = patch["key"].as_str().unwrap();
            if patch["value"].is_null() {
                state.remove(key);
            } else {
                state.insert(key.to_string(), patch["value"].clone());
            }
        }
        Ok(raw)
    }

    fn image(adapter: &str, enabled: bool, model: &str) -> Value {
        json!({
            "enabled": enabled, "adapter": adapter, "modelId": model,
            "reuseChatKey": true, "size": "1024x1024", "aspectRatio": "16:9",
            "geminiImageSize": "2K", "modelIds": ["m1"]
        })
    }

    #[test]
    fn image_and_voice_configs_validate_and_preserve_their_fields() {
        let mut state = Map::new();
        let config = image("GEMINI", true, "gemini-2.5-flash-image");
        call(&mut state, "setImageGenApi", Some(config.clone())).unwrap();
        let stored: Value =
            serde_json::from_str(state["image_gen_api_config"].as_str().unwrap()).unwrap();
        assert_eq!(stored["adapter"], json!("GEMINI"));
        assert_eq!(stored["modelIds"], json!(["m1"]));
        assert_eq!(stored["aspectRatio"], json!("16:9"));

        assert_eq!(
            call(
                &mut state,
                "setImageGenApi",
                Some(image("GEMINI", true, "  "))
            ),
            Err("noModel".to_string())
        );
        call(
            &mut state,
            "setImageGenApi",
            Some(image("OPENAI_IMAGES", false, "")),
        )
        .unwrap();
        for bad in [
            image("BOGUS", false, ""),
            json!({"adapter": "GEMINI"}),
            {
                let mut value = image("GEMINI", false, "");
                value["size"] = json!("1x1");
                value
            },
            {
                let mut value = image("GEMINI", false, "");
                value["size"] = json!("1024x1024 ");
                value
            },
            {
                let mut value = image("GEMINI", false, "");
                value["aspectRatio"] = json!("5:4");
                value
            },
            {
                let mut value = image("GEMINI", false, "");
                value["geminiImageSize"] = json!("8K");
                value
            },
        ] {
            assert_eq!(
                call(&mut state, "setImageGenApi", Some(bad)),
                Err("invalid".to_string())
            );
        }

        let voice = json!({
            "enabled": true, "adapter": "DASHSCOPE_TTS", "baseUrl": "",
            "reuseChatKey": false, "voices": ["Cherry"], "customVoices": []
        });
        call(&mut state, "setVoiceApi", Some(voice.clone())).unwrap();
        let stored: Value =
            serde_json::from_str(state["voice_api_config"].as_str().unwrap()).unwrap();
        assert_eq!(stored["adapter"], json!("DASHSCOPE_TTS"));
        assert_eq!(stored["voices"], json!(["Cherry"]));
        let mut invalid_voice = voice;
        invalid_voice["adapter"] = json!("BOGUS");
        assert_eq!(
            call(&mut state, "setVoiceApi", Some(invalid_voice)),
            Err("invalid".to_string())
        );
    }

    #[test]
    fn sync_normalization_long_patch_and_logout_cleanup() {
        let mut state = json!({
            "sync_device_id": "dev-1", "sync_password_enc": "cipher"
        })
        .as_object()
        .unwrap()
        .clone();
        call(
            &mut state,
            "setSyncBaseUrl",
            Some(json!("  https://example.com///  ")),
        )
        .unwrap();
        assert_eq!(state["sync_base_url"], json!("https://example.com"));
        call(&mut state, "setSyncUsername", Some(json!("  alice  "))).unwrap();
        assert_eq!(state["sync_username"], json!("alice"));
        call(&mut state, "setSyncRootDir", Some(json!(" /// "))).unwrap();
        assert_eq!(state["sync_root_dir"], json!("SimpleChat"));
        call(&mut state, "setSyncRootDir", Some(json!(" /chat/sync/ "))).unwrap();
        assert_eq!(state["sync_root_dir"], json!("chat/sync"));
        call(&mut state, "setSyncWifiOnly", Some(json!(true))).unwrap();
        assert_eq!(state["sync_wifi_only"], json!(true));
        call(&mut state, "setSyncEnabled", Some(json!(true))).unwrap();
        assert_eq!(state["sync_enabled"], json!(true));
        let raw = call(
            &mut state,
            "setSyncLastAt",
            Some(json!(1_234_567_890_123_i64)),
        )
        .unwrap();
        assert!(raw.contains("\"kind\":\"long\""));
        assert_eq!(state["sync_last_at"], json!(1_234_567_890_123_i64));
        call(&mut state, "setSyncDeviceName", Some(json!("  My Pad  "))).unwrap();
        assert_eq!(state["sync_device_name"], json!("My Pad"));
        assert_eq!(state["sync_device_id"], json!("dev-1"));

        call(&mut state, "clearSyncConfig", None).unwrap();
        for key in [
            "sync_base_url",
            "sync_username",
            "sync_password_enc",
            "sync_last_at",
        ] {
            assert!(!state.contains_key(key), "{key}");
        }
        assert_eq!(state["sync_enabled"], json!(false));
        assert_eq!(state["sync_device_id"], json!("dev-1"));
        assert_eq!(state["sync_device_name"], json!("My Pad"));
    }

    #[test]
    fn location_region_is_normalized_and_bad_requests_are_rejected() {
        let mut state = Map::new();
        call(&mut state, "setLocationRegion", Some(json!("杭州, 浙江\t"))).unwrap();
        assert_eq!(state["location_region"], json!("杭州 浙江"));
        assert!(plan(&json!({"op": "nope", "prefs": {}}).to_string()).is_none());
        assert!(plan(&json!({"op": "setSyncBaseUrl", "prefs": {}}).to_string()).is_none());
        assert!(plan("not json").is_none());
    }

    #[test]
    fn service_api_validates_count_purpose_and_picks_search_or_files_key() {
        let mut state = Map::new();
        let service = json!({
            "enabled": true, "baseUrl": "", "reuseChatKey": true,
            "searchPath": "/v1/tools/search", "fetchPath": "/v1/tools/fetch",
            "filesPath": "/files", "count": 7, "purpose": "user_data",
            "longTextChars": 16000
        });
        let request = |prefs: &Map<String, Value>, files: bool, value: Value| {
            let mut request =
                json!({"op": "setServiceApi", "prefs": {}, "files": files, "value": value});
            request["prefs"] = Value::Object(prefs.clone());
            request
        };
        let raw = plan(&request(&state, true, service.clone()).to_string()).unwrap();
        let response: Value = serde_json::from_str(&raw).unwrap();
        for patch in response["patches"].as_array().unwrap() {
            let key = patch["key"].as_str().unwrap();
            if patch["value"].is_null() {
                state.remove(key);
            } else {
                state.insert(key.to_string(), patch["value"].clone());
            }
        }
        let stored: Value =
            serde_json::from_str(state["files_api_config"].as_str().unwrap()).unwrap();
        assert_eq!(stored["count"], json!(7));
        assert_eq!(stored["purpose"], json!("user_data"));
        assert!(!state.contains_key("search_api_config"));

        let raw = plan(&request(&state, false, service.clone()).to_string()).unwrap();
        let response: Value = serde_json::from_str(&raw).unwrap();
        for patch in response["patches"].as_array().unwrap() {
            let key = patch["key"].as_str().unwrap();
            state.insert(key.to_string(), patch["value"].clone());
        }
        assert!(state.contains_key("search_api_config"));

        for bad in [
            {
                let mut value = service.clone();
                value["count"] = json!(0);
                value
            },
            {
                let mut value = service.clone();
                value["count"] = json!(51);
                value
            },
            {
                let mut value = service.clone();
                value["longTextChars"] = json!(3999);
                value
            },
            {
                let mut value = service.clone();
                value["longTextChars"] = json!(1_000_001);
                value
            },
            {
                let mut value = service.clone();
                value["purpose"] = json!("bogus");
                value
            },
        ] {
            let raw = plan(&request(&state, true, bad).to_string()).unwrap();
            let response: Value = serde_json::from_str(&raw).unwrap();
            assert_eq!(response["error"], json!("invalid"));
        }
        assert!(
            plan(&json!({"op": "setServiceApi", "prefs": {}, "value": service}).to_string())
                .is_none()
        );
    }
}
