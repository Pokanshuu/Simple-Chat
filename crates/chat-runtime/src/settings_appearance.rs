//! SettingsStore appearance/display write commands (Round 183).
//!
//! Rust owns the preference key mapping and validation for theme/UI/accent,
//! font registry add/remove/slot cleanup, share-image serialization, wallpaper
//! offset clamping and the remaining display flags. Kotlin applies the typed
//! DataStore patches produced by `plan`; font bytes still live on disk.

use crate::settings_decode::Prefs;
use crate::settings_profile_state::{finish, Work};
use serde::Deserialize;
use serde_json::{Map, Value};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct AppearanceRequest {
    op: String,
    prefs: Map<String, Value>,
    value: Option<Value>,
    x: Option<f64>,
    y: Option<f64>,
    slot: Option<String>,
    font_id: Option<String>,
    id: Option<String>,
}

fn fonts_from(prefs: &Prefs) -> Vec<Value> {
    prefs
        .raw_json("fonts")
        .and_then(|raw| serde_json::from_str::<Vec<Value>>(raw).ok())
        .unwrap_or_default()
}

fn font_id(font: &Value) -> Option<&str> {
    font.get("id").and_then(Value::as_str)
}

fn distinct_fonts(fonts: Vec<Value>) -> Vec<Value> {
    let mut seen = std::collections::HashSet::new();
    fonts
        .into_iter()
        .filter(|font| seen.insert(font_id(font).map(str::to_string)))
        .collect()
}

fn string_value(request: &AppearanceRequest) -> Option<String> {
    request.value.as_ref()?.as_str().map(str::to_string)
}

fn bool_value(request: &AppearanceRequest) -> Option<bool> {
    request.value.as_ref()?.as_bool()
}

/// Plan an appearance-settings command into DataStore patches.
pub fn plan(input_json: &str) -> Option<String> {
    let request: AppearanceRequest = serde_json::from_str(input_json).ok()?;
    let prefs = Prefs(&request.prefs);
    let mut work = Work::new(&request.prefs);

    match request.op.as_str() {
        "setThemeMode" => work.set_string("theme_mode", string_value(&request)?),
        "setUiStyle" => work.set_string("ui_style", string_value(&request)?),
        "setInputStyle" => work.set_string("input_style", string_value(&request)?),
        "setAccentColor" => work.set_string("accent_color", string_value(&request)?),
        "setFavoritesGroupMode" => work.set_string("favorites_group_mode", string_value(&request)?),
        "setFavoritesSort" => work.set_string("favorites_sort", string_value(&request)?),
        "setUseSimpleCatIcon" => work.set_bool("use_simple_cat_icon", bool_value(&request)?),
        "setOnboardingComplete" => work.set_bool("onboarding_complete", true),
        "setFontScale" => {
            work.set_float("font_scale", request.value.as_ref()?.as_f64()? as f32);
        }
        "setFollowSystemFont" => work.set_bool("follow_system_font", bool_value(&request)?),
        "setShareImageSettings" => {
            let value = request.value.as_ref()?.clone();
            if !value.is_object() {
                return None;
            }
            work.set_string("share_image_settings", serde_json::to_string(&value).ok()?);
        }
        "setFonts" => {
            let fonts = request.value.as_ref()?.as_array()?.clone();
            work.set_string("fonts", serde_json::to_string(&distinct_fonts(fonts)).ok()?);
        }
        "addImportedFont" => {
            let font = request.value.as_ref()?.clone();
            let id = font_id(&font)?.to_string();
            let mut fonts: Vec<Value> = fonts_from(&prefs)
                .into_iter()
                .filter(|existing| font_id(existing) != Some(id.as_str()))
                .collect();
            fonts.push(font);
            work.set_string("fonts", serde_json::to_string(&fonts).ok()?);
        }
        "removeImportedFont" => {
            let id = request.id.clone()?;
            if id.trim().is_empty() {
                return finish(work);
            }
            let fonts: Vec<Value> = fonts_from(&prefs)
                .into_iter()
                .filter(|font| font_id(font) != Some(id.as_str()))
                .collect();
            work.set_string("fonts", serde_json::to_string(&fonts).ok()?);
            for key in ["ui_font", "user_font", "assistant_font"] {
                if prefs.get(key).and_then(Value::as_str) == Some(id.as_str()) {
                    work.remove(key, "string");
                }
            }
        }
        "setFontSlot" => {
            let key = match request.slot.as_deref()? {
                "UI" => "ui_font",
                "USER" => "user_font",
                "ASSISTANT" => "assistant_font",
                _ => return None,
            };
            match request.font_id.as_deref() {
                None => work.remove(key, "string"),
                Some(id) => work.set_string(key, id),
            }
        }
        "setWallpaperCustomCrop" => work.set_bool("wallpaper_custom_crop", bool_value(&request)?),
        "setWallpaperOffset" => {
            let x = (request.x? as f32).clamp(0.0, 1.0);
            let y = (request.y? as f32).clamp(0.0, 1.0);
            work.set_float("wallpaper_offset_x", x);
            work.set_float("wallpaper_offset_y", y);
        }
        _ => return None,
    }
    finish(work)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn run(state: &mut Map<String, Value>, op: &str, extra: Value) -> String {
        let mut request = json!({"op": op, "prefs": state});
        for (key, value) in extra.as_object().unwrap() {
            request[key] = value.clone();
        }
        let raw = plan(&request.to_string()).unwrap();
        let patches: Value = serde_json::from_str(&raw).unwrap();
        for patch in patches["patches"].as_array().unwrap() {
            let key = patch["key"].as_str().unwrap();
            if patch["value"].is_null() {
                state.remove(key);
            } else {
                state.insert(key.to_string(), patch["value"].clone());
            }
        }
        raw
    }

    #[test]
    fn display_theme_and_share_image_use_the_expected_wire_keys() {
        let mut state = Map::new();
        run(&mut state, "setThemeMode", json!({"value":"DARK"}));
        run(&mut state, "setUiStyle", json!({"value":"LIQUID"}));
        run(&mut state, "setInputStyle", json!({"value":"CHATGPT"}));
        run(&mut state, "setAccentColor", json!({"value":"GREEN"}));
        run(&mut state, "setUseSimpleCatIcon", json!({"value":false}));
        run(&mut state, "setFontScale", json!({"value":1.25}));
        run(&mut state, "setFollowSystemFont", json!({"value":false}));
        run(
            &mut state,
            "setFavoritesGroupMode",
            json!({"value":"FOLDER"}),
        );
        run(&mut state, "setFavoritesSort", json!({"value":"OLDEST"}));
        run(
            &mut state,
            "setShareImageSettings",
            json!({"value":{"usePersonalizedStyle":false}}),
        );
        assert_eq!(state["theme_mode"], json!("DARK"));
        assert_eq!(state["ui_style"], json!("LIQUID"));
        assert_eq!(state["input_style"], json!("CHATGPT"));
        assert_eq!(state["accent_color"], json!("GREEN"));
        assert_eq!(state["use_simple_cat_icon"], json!(false));
        assert_eq!(state["font_scale"], json!(1.25));
        assert_eq!(
            state["share_image_settings"],
            json!("{\"usePersonalizedStyle\":false}")
        );
        assert_eq!(state["favorites_group_mode"], json!("FOLDER"));
        assert_eq!(state["favorites_sort"], json!("OLDEST"));
    }

    #[test]
    fn font_registry_deduplicates_appends_removes_and_clears_slots() {
        let mut state = Map::new();
        run(
            &mut state,
            "setFonts",
            json!({"value":[
                {"id":"f1","displayName":"F1","fileName":"f1.ttf"},
                {"id":"f1","displayName":"dup","fileName":"dup.ttf"},
                {"id":"f2","displayName":"F2","fileName":"f2.ttf"}
            ]}),
        );
        assert_eq!(
            state["fonts"],
            json!("[{\"displayName\":\"F1\",\"fileName\":\"f1.ttf\",\"id\":\"f1\"},{\"displayName\":\"F2\",\"fileName\":\"f2.ttf\",\"id\":\"f2\"}]")
        );
        run(
            &mut state,
            "addImportedFont",
            json!({"value":{"id":"f1","displayName":"NEW","fileName":"new.ttf"}}),
        );
        let fonts: Value = serde_json::from_str(state["fonts"].as_str().unwrap()).unwrap();
        assert_eq!(fonts[1]["displayName"], json!("NEW"));
        assert_eq!(fonts[0]["displayName"], json!("F2"));
        assert_eq!(fonts.as_array().unwrap().len(), 2);

        run(
            &mut state,
            "setFontSlot",
            json!({"slot":"USER","fontId":"f1"}),
        );
        run(
            &mut state,
            "setFontSlot",
            json!({"slot":"UI","fontId":"f2"}),
        );
        run(
            &mut state,
            "setFontSlot",
            json!({"slot":"ASSISTANT","fontId":"f2"}),
        );
        run(&mut state, "removeImportedFont", json!({"id":"f1"}));
        assert!(!state.contains_key("user_font"));
        assert_eq!(state["ui_font"], json!("f2"));
        assert_eq!(state["assistant_font"], json!("f2"));
        run(&mut state, "setFontSlot", json!({"slot":"UI"}));
        assert!(!state.contains_key("ui_font"));
    }

    #[test]
    fn wallpaper_offsets_clamp_and_unknown_ops_are_rejected() {
        let mut state = Map::new();
        run(&mut state, "setWallpaperOffset", json!({"x":-2.0,"y":3.5}));
        assert_eq!(state["wallpaper_offset_x"], json!(0.0));
        assert_eq!(state["wallpaper_offset_y"], json!(1.0));
        let bad = json!({"op":"nope","prefs":state});
        assert!(plan(&bad.to_string()).is_none());
        assert!(plan("not json").is_none());
    }
}
