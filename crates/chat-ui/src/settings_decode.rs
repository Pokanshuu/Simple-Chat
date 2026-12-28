//! SettingsStore read path: raw DataStore preferences -> `StoredSettings` wire
//! JSON (Round 179).
//!
//! Rust owns the preference-key schema, read defaults, validation/clamping and
//! legacy migrations. Kotlin only reads the Android DataStore map, decrypts
//! the active API key via SecretBox, supplies the localized legacy profile
//! name and the shared UI's minimum panel opacity. Writes still use the
//! DataStore adapter; this module removes the decode schema from `SettingsStore`.
//!
//! Input shape:
//! `{ "prefs": { "<preference key>": <json value> }, "decryptedApiKey": "...",
//!    "legacyProfileName": "...", "minPanelOpacity": 0.36 }`.

use crate::settings_model_ids;
use crate::settings_routing::effective_model_id;
use crate::thinking_display::{
    effective_after, from_legacy_auto_collapse, ThinkingAfter, ThinkingPolicy,
};
use serde::Deserialize;
use serde_json::{json, Map, Value};
use std::collections::HashSet;

fn default_min_panel_opacity() -> f32 {
    0.36
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct DecodeInput {
    prefs: Map<String, Value>,
    decrypted_api_key: String,
    legacy_profile_name: String,
    #[serde(default = "default_min_panel_opacity")]
    min_panel_opacity: f32,
}

pub(crate) struct Prefs<'a>(pub(crate) &'a Map<String, Value>);

impl<'a> Prefs<'a> {
    pub(crate) fn get(&self, key: &str) -> Option<&'a Value> {
        self.0.get(key)
    }
    pub(crate) fn string(&self, key: &str, default: &str) -> String {
        self.get(key)
            .and_then(Value::as_str)
            .unwrap_or(default)
            .to_string()
    }
    pub(crate) fn opt_string(&self, key: &str) -> Option<String> {
        self.get(key).and_then(Value::as_str).map(str::to_string)
    }
    pub(crate) fn bool(&self, key: &str, default: bool) -> bool {
        self.get(key).and_then(Value::as_bool).unwrap_or(default)
    }
    pub(crate) fn bool_opt(&self, key: &str) -> Option<bool> {
        self.get(key).and_then(Value::as_bool)
    }
    fn i64(&self, key: &str, default: i64) -> i64 {
        self.get(key).and_then(Value::as_i64).unwrap_or(default)
    }
    pub(crate) fn i32(&self, key: &str, default: i32) -> i32 {
        self.i64(key, default as i64) as i32
    }
    pub(crate) fn f32(&self, key: &str, default: f32) -> f32 {
        self.get(key)
            .and_then(Value::as_f64)
            .map(|value| value as f32)
            .unwrap_or(default)
    }
    fn strings(&self, key: &str) -> Vec<String> {
        self.get(key)
            .and_then(Value::as_array)
            .map(|items| {
                items
                    .iter()
                    .filter_map(Value::as_str)
                    .map(str::to_string)
                    .collect()
            })
            .unwrap_or_default()
    }
    pub(crate) fn raw_json(&self, key: &str) -> Option<&'a str> {
        self.get(key).and_then(Value::as_str)
    }
}

pub(crate) fn parsed_object(raw: Option<&str>) -> Value {
    raw.and_then(|text| serde_json::from_str::<Value>(text).ok())
        .filter(Value::is_object)
        .unwrap_or_else(|| json!({}))
}

fn parsed_array(raw: Option<&str>) -> Vec<Value> {
    raw.and_then(|text| serde_json::from_str::<Vec<Value>>(text).ok())
        .unwrap_or_default()
}

fn model_ids(prefs: &Prefs) -> Vec<String> {
    settings_model_ids::decode(prefs.raw_json("model_ids").unwrap_or(""))
}

fn decode_profiles(prefs: &Prefs, legacy_profile_name: &str) -> Option<Value> {
    if let Some(raw) = prefs.raw_json("api_profiles_v1") {
        let mut profiles: Vec<Value> = serde_json::from_str(raw).ok()?;
        if profiles.is_empty() {
            return None;
        }
        let mut seen = HashSet::new();
        for profile in &mut profiles {
            let object = profile.as_object_mut()?;
            let id = object.get("id")?.as_str()?.to_string();
            if !seen.insert(id) {
                return None;
            }
            if let (Some(base_url), Some(model_id)) = (
                object.get("baseUrl").and_then(Value::as_str),
                object.get("modelId").and_then(Value::as_str),
            ) {
                object.insert(
                    "modelId".into(),
                    json!(effective_model_id(base_url, model_id)),
                );
            }
        }
        return Some(Value::Array(profiles));
    }

    let provider = prefs.string("provider_id", "DEEPSEEK");
    let base_url = prefs.string("base_url", "https://api.deepseek.com");
    let model_id = effective_model_id(&base_url, &prefs.string("model_id", "deepseek-flash"));
    let name = if legacy_profile_name.trim().is_empty() {
        "DeepSeek".to_string()
    } else {
        legacy_profile_name.to_string()
    };
    Some(json!([{
        "id": "legacy",
        "name": name,
        "providerId": provider,
        "baseUrl": base_url,
        "modelId": model_id,
        "apiKeyEncrypted": prefs.string("api_key_enc", ""),
        "apiStyleId": prefs.string("api_style", "AUTO"),
        "modelIds": model_ids(prefs),
        "modelContextWindows": parsed_object(prefs.raw_json("model_context_windows")),
        "modelMetadata": parsed_object(prefs.raw_json("model_metadata")),
        "modelOverrides": parsed_object(prefs.raw_json("model_overrides")),
        "reasoningLevelId": prefs.string("reasoning_level", "OFF"),
        "temperature": prefs.f32("temperature", 1.0),
        "topP": prefs.f32("top_p", 1.0),
        "maxTokens": prefs.i32("max_tokens", 0),
        "webSearch": prefs.bool("web_search", false),
        "lastUsedAt": 0,
    }]))
}

fn loading_words(prefs: &Prefs) -> Vec<String> {
    let parsed: Vec<String> = prefs
        .raw_json("loading_words")
        .and_then(|raw| serde_json::from_str(raw).ok())
        .unwrap_or_default();
    let mut out = Vec::new();
    for word in parsed {
        if word.trim().is_empty() || out.contains(&word) {
            continue;
        }
        out.push(word);
    }
    out
}

/// Decode raw preferences into the complete `StoredSettings` wire object.
/// Returns `None` only for malformed input or a broken API-profile registry.
pub fn decode(input_json: &str) -> Option<String> {
    let input: DecodeInput = serde_json::from_str(input_json).ok()?;
    let prefs = Prefs(&input.prefs);
    let base_url = prefs.string("base_url", "https://api.deepseek.com");
    let provider_id = prefs.string("provider_id", "DEEPSEEK");
    let model_id = effective_model_id(&base_url, &prefs.string("model_id", "deepseek-flash"));
    let api_profiles = decode_profiles(&prefs, &input.legacy_profile_name)?;

    let thinking: ThinkingPolicy = prefs
        .raw_json("thinking_display")
        .and_then(|raw| serde_json::from_str(raw).ok())
        .unwrap_or_else(|| from_legacy_auto_collapse(prefs.bool_opt("auto_collapse_thinking")));
    let auto_collapse = effective_after(thinking.expand, thinking.after) == ThinkingAfter::Collapse;

    let ui_style = prefs.string("ui_style", "SIMPLE");
    let wallpaper_panel_alpha = if ui_style == "LIQUID" {
        let min = input.min_panel_opacity;
        let candidate = prefs
            .get("liquid_panel_alpha")
            .and_then(Value::as_f64)
            .map(|value| value as f32)
            .or_else(|| {
                prefs
                    .get("wallpaper_panel_alpha")
                    .and_then(Value::as_f64)
                    .map(|value| value as f32)
                    .filter(|value| *value < 1.0)
            })
            .unwrap_or(min);
        candidate.clamp(min, 1.0)
    } else if prefs.bool_opt("wallpaper_glass_panel") == Some(false) {
        1.0
    } else {
        prefs.f32("wallpaper_panel_alpha", 1.0).clamp(0.0, 1.0)
    };

    let removed_presets = prefs
        .string("removed_preset_ids", "")
        .split(',')
        .filter(|part| !part.trim().is_empty())
        .map(str::to_string)
        .collect::<Vec<_>>();
    let onboarding_keys_present = input.prefs.keys().any(|key| {
        !matches!(
            key.as_str(),
            "api_profiles_v1" | "active_api_profile" | "onboarding_complete"
        )
    });

    let output = json!({
        "providerId": provider_id,
        "baseUrl": base_url,
        "modelId": model_id,
        "apiKey": input.decrypted_api_key,
        "apiProfiles": api_profiles,
        "activeApiProfileId": prefs.string("active_api_profile", "legacy"),
        "searchApi": parsed_object(prefs.raw_json("search_api_config")),
        "filesApi": parsed_object(prefs.raw_json("files_api_config")),
        "imageGenApi": parsed_object(prefs.raw_json("image_gen_api_config")),
        "voiceApi": parsed_object(prefs.raw_json("voice_api_config")),
        "autoReadAloud": prefs.bool("auto_read_aloud", false),
        "showImageSkipNotice": prefs.bool("show_image_skip_notice", true),
        "showRetrySkipNotice": prefs.bool("show_retry_skip_notice", true),
        "searchInactiveBranches": prefs.bool("search_inactive_branches", false),
        "searchReasoning": prefs.bool("search_reasoning", false),
        "readAloudEnabled": prefs.bool("read_aloud_enabled", true),
        "reasoningLevelId": prefs.string("reasoning_level", "OFF"),
        "temperature": prefs.f32("temperature", 1.0),
        "topP": prefs.f32("top_p", 1.0),
        "maxTokens": prefs.i32("max_tokens", 0),
        "themeModeId": prefs.string("theme_mode", "SYSTEM"),
        "uiStyleId": ui_style,
        "inputStyleId": prefs.string("input_style", "SIMPLE"),
        "useSimpleCatIcon": prefs.bool("use_simple_cat_icon", true),
        "accentColorId": prefs.string("accent_color", "BLUE"),
        "fontScale": prefs.f32("font_scale", 1.0),
        "followSystemFont": prefs.bool("follow_system_font", true),
        "autoCollapseThinking": auto_collapse,
        "thinkingDisplay": thinking,
        "timeAwareness": prefs.bool("time_awareness", true),
        "banEnglishThinking": prefs.bool("ban_english_thinking", false),
        "autoCompactThresholdPercent": prefs.i32("auto_compact_threshold_percent", 100).clamp(25, 100),
        "syncEnabled": prefs.bool("sync_enabled", false),
        "syncBaseUrl": prefs.string("sync_base_url", ""),
        "syncUsername": prefs.string("sync_username", ""),
        "syncHasPassword": prefs.opt_string("sync_password_enc").is_some_and(|value| !value.trim().is_empty()),
        "syncRootDir": prefs.string("sync_root_dir", "SimpleChat"),
        "syncDeviceId": prefs.string("sync_device_id", ""),
        "syncDeviceName": prefs.string("sync_device_name", ""),
        "syncWifiOnly": prefs.bool("sync_wifi_only", true),
        "syncLastAtMillis": prefs.i64("sync_last_at", 0),
        "holdToTalk": prefs.bool("hold_to_talk", true),
        "crossChatMemory": prefs.bool("cross_chat_memory", true),
        "crossChatMemoryLimit": prefs.i32("cross_chat_memory_limit", 4),
        "defaultModeId": prefs.string("default_mode", "CREATIVE"),
        "languageId": prefs.string("language_id", "SYSTEM"),
        "apiStyleId": prefs.string("api_style", "AUTO"),
        "fonts": parsed_array(prefs.raw_json("fonts")),
        "uiFontId": prefs.opt_string("ui_font"),
        "userFontId": prefs.opt_string("user_font"),
        "assistantFontId": prefs.opt_string("assistant_font"),
        "typography": parsed_object(prefs.raw_json("typography_settings")),
        "shareImage": parsed_object(prefs.raw_json("share_image_settings")),
        "favoritesGroupModeId": prefs.string("favorites_group_mode", "CONVERSATION"),
        "favoritesSortId": prefs.string("favorites_sort", "NEWEST"),
        "removedPresetIds": removed_presets,
        "wallpaperPath": prefs.opt_string("wallpaper"),
        "wallpaperOpacity": prefs.f32("wallpaper_opacity", 0.35),
        "acrylicEnabled": prefs.bool("interface_acrylic_enabled", false),
        "floatingGlass": prefs.f32("floating_glass", 0.0),
        "wallpaperBlur": prefs.f32("wallpaper_blur", 0.0).clamp(0.0, 160.0),
        "wallpaperBrightness": prefs.f32("wallpaper_brightness", 1.0),
        "wallpaperContrast": prefs.f32("wallpaper_contrast", 1.0),
        "wallpaperSaturation": prefs.f32("wallpaper_saturation", 1.0),
        "wallpaperOffsetX": prefs.f32("wallpaper_offset_x", 0.5),
        "wallpaperOffsetY": prefs.f32("wallpaper_offset_y", 0.5),
        "wallpaperScale": prefs.f32("wallpaper_scale", 1.0),
        "wallpaperDim": prefs.f32("wallpaper_dim", 0.0),
        "wallpaperFit": prefs.string("wallpaper_fit", "COVER"),
        "wallpaperFlipH": prefs.bool("wallpaper_flip_h", false),
        "wallpaperCustomCrop": prefs.bool("wallpaper_custom_crop", false),
        "wallpaperPanelRadius": prefs.f32("wallpaper_panel_radius", 18.0),
        "wallpaperPanelAlpha": wallpaper_panel_alpha,
        "controlEffects": {
            "acrylicExcluded": prefs.strings("interface_acrylic_excluded"),
            "accentExcluded": prefs.strings("interface_accent_excluded"),
            "opacityExcluded": prefs.strings("interface_opacity_excluded")
        },
        "panelAccentEnabled": prefs.bool("panel_accent_enabled", false),
        "panelAccentOpacity": prefs.f32("panel_accent_opacity", 0.12),
        "webSearch": prefs.bool("web_search", false),
        "webSearchWriteId": prefs.opt_string("web_search_write_id"),
        "locationRegion": prefs.string("location_region", ""),
        "ttsVoiceName": prefs.string("tts_voice_name", ""),
        "ttsVoiceLabel": prefs.string("tts_voice_label", ""),
        "modelIds": model_ids(&prefs),
        "modelContextWindows": parsed_object(prefs.raw_json("model_context_windows")),
        "modelMetadata": parsed_object(prefs.raw_json("model_metadata")),
        "modelOverrides": parsed_object(prefs.raw_json("model_overrides")),
        "onboardingComplete": prefs.bool("onboarding_complete", false) && onboarding_keys_present,
        "loadingWords": loading_words(&prefs),
        "loadingWordsUseThemeColor": prefs.bool("loading_words_use_theme_color", true)
    });
    serde_json::to_string(&output).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn decode_value(input: Value) -> Option<Value> {
        decode(&input.to_string()).and_then(|raw| serde_json::from_str(&raw).ok())
    }

    #[test]
    fn empty_preferences_yield_the_full_default_wire_and_legacy_profile() {
        let value = decode_value(json!({"prefs":{},"legacyProfileName":"DeepSeek"})).unwrap();
        assert_eq!(value["providerId"], json!("DEEPSEEK"));
        assert_eq!(value["modelId"], json!("deepseek-flash"));
        assert_eq!(value["apiProfiles"][0]["id"], json!("legacy"));
        assert_eq!(value["apiProfiles"][0]["name"], json!("DeepSeek"));
        assert_eq!(value["apiProfiles"][0]["lastUsedAt"], json!(0));
        assert_eq!(
            value["thinkingDisplay"],
            json!({"expand":false,"during":"FULL","after":"EXPAND"})
        );
        assert_eq!(value["autoCollapseThinking"], json!(true));
        assert_eq!(value["searchApi"], json!({}));
        assert_eq!(value["apiStyleId"], json!("AUTO"));
        assert_eq!(value["autoCompactThresholdPercent"], json!(100));
        assert_eq!(value["wallpaperPanelAlpha"], json!(1.0));
        assert_eq!(value["onboardingComplete"], json!(false));
        assert_eq!(value["loadingWords"], json!([]));
    }

    #[test]
    fn raw_keys_migrate_clamp_and_preserve_nested_objects_and_sets() {
        let input = json!({
            "prefs": {
                "provider_id":"DEEPSEEK","base_url":"https://api.deepseek.com/v1/chat/completions",
                "model_id":"deepseek-v4-flash","api_key_enc":"cipher",
                "api_style":"AUTO","auto_compact_threshold_percent":999,
                "wallpaper_blur":999.0,"wallpaper_glass_panel":false,
                "ui_style":"SIMPLE","temperature":0.7,"top_p":0.9,"max_tokens":2048,
                "thinking_display":"{\"expand\":true,\"during\":\"PARTIAL\",\"after\":\"COLLAPSE\"}",
                "removed_preset_ids":"p1, p2,,p3",
                "interface_acrylic_excluded":["input","menu"],
                "model_ids":"m2\nm1\nm2\n",
                "model_context_windows":"{\"m1\":64000}",
                "model_metadata":"{\"m1\":{\"supportsVision\":true}}",
                "search_api_config":"{\"enabled\":true,\"count\":7}",
                "loading_words":"[\"a\",\" \",\"a\",\"b\"]",
                "onboarding_complete":true,
                "sync_password_enc":"secret-cipher","sync_last_at":123456789,
                "wallpaper_panel_alpha":0.4,
                "fonts":"[{\"id\":\"f1\",\"displayName\":\"F\",\"fileName\":\"f1.ttf\"}]"
            },
            "decryptedApiKey":"sk-live",
            "legacyProfileName":"DeepSeek",
            "minPanelOpacity":0.36
        });
        let value = decode_value(input).unwrap();
        assert_eq!(value["apiKey"], json!("sk-live"));
        assert_eq!(value["modelId"], json!("deepseek-flash"));
        assert_eq!(value["autoCompactThresholdPercent"], json!(100));
        assert_eq!(value["wallpaperBlur"], json!(160.0));
        assert_eq!(value["wallpaperPanelAlpha"], json!(1.0));
        assert_eq!(value["syncHasPassword"], json!(true));
        assert_eq!(value["syncLastAtMillis"], json!(123456789));
        assert_eq!(value["autoCollapseThinking"], json!(true));
        assert_eq!(value["thinkingDisplay"]["expand"], json!(true));
        assert_eq!(value["removedPresetIds"], json!(["p1", " p2", "p3"]));
        assert_eq!(
            value["controlEffects"]["acrylicExcluded"],
            json!(["input", "menu"])
        );
        assert_eq!(value["modelIds"], json!(["m2", "m1"]));
        assert_eq!(value["modelContextWindows"]["m1"], json!(64000));
        assert_eq!(value["modelMetadata"]["m1"]["supportsVision"], json!(true));
        assert_eq!(value["searchApi"]["count"], json!(7));
        assert_eq!(value["loadingWords"], json!(["a", "b"]));
        assert_eq!(value["onboardingComplete"], json!(true));
        assert_eq!(value["apiProfiles"][0]["modelId"], json!("deepseek-flash"));
        assert_eq!(value["apiProfiles"][0]["apiKeyEncrypted"], json!("cipher"));
        assert_eq!(value["fonts"][0]["id"], json!("f1"));
    }

    #[test]
    fn profiles_are_normalized_and_corrupt_registries_are_rejected() {
        let value = decode_value(json!({
            "prefs": {
                "api_profiles_v1":"[{\"id\":\"a\",\"name\":\"A\",\"providerId\":\"CUSTOM\",\"baseUrl\":\"https://api.deepseek.com\",\"modelId\":\"deepseek-v4.1-flash\"}]",
                "provider_id":"CUSTOM","base_url":"https://gw.example","model_id":"m"
            },
            "legacyProfileName":"DeepSeek"
        })).unwrap();
        assert_eq!(value["apiProfiles"][0]["modelId"], json!("deepseek-flash"));
        assert!(decode_value(json!({"prefs":{"api_profiles_v1":"[]"}})).is_none());
        assert!(decode_value(
            json!({"prefs":{"api_profiles_v1":"[{\"id\":\"a\"},{\"id\":\"a\"}]"}})
        )
        .is_none());
        assert!(decode_value(json!({"prefs":{"api_profiles_v1":"not json"}})).is_none());
        assert!(decode("not json").is_none());
        assert!(decode_value(json!({"prefs":{"base_url":3}})).is_some());
    }
}
