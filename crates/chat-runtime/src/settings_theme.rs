//! SettingsStore custom-theme and typography drafts (Round 184).
//!
//! Kotlin only marshals the editor's typed draft. Rust owns the multi-key
//! atomic write, wallpaper/panel clamps, Liquid-vs-classic panel alpha branch,
//! placement reset, control-effect sets and typography validation/encoding.

use crate::settings_profile_state::{finish, Work};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

/// Mirrors `dev.simpleui.android.LiquidSettings.MinPanelOpacity`; the shared
/// UI's `CoreLiquidDefaults.fillPercent` is 36%.
const MIN_PANEL_OPACITY: f32 = 0.36;
const MAX_WALLPAPER_BLUR: f32 = 160.0;
const MAX_PANEL_ACCENT_OPACITY: f32 = 1.0;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ThemeRequest {
    op: String,
    prefs: Map<String, Value>,
    #[serde(default)]
    wallpaper_path: Option<String>,
    wallpaper: Option<WallpaperInput>,
    panels: Option<PanelInput>,
    #[serde(default)]
    reset_wallpaper_placement: bool,
    #[serde(default)]
    typography_draft: Option<TypographyDraft>,
    #[serde(default)]
    draft: Option<TypographyDraft>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WallpaperInput {
    opacity: f64,
    blur: f64,
    brightness: f64,
    contrast: f64,
    saturation: f64,
    dim: f64,
    flip_h: bool,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PanelInput {
    floating_glass: f64,
    acrylic_enabled: bool,
    opacity: f64,
    accent_enabled: bool,
    accent_opacity: f64,
    control_effects: ControlEffectsInput,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ControlEffectsInput {
    acrylic_excluded: Vec<String>,
    accent_excluded: Vec<String>,
    opacity_excluded: Vec<String>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct CategoryTypography {
    #[serde(default)]
    font_scale: Option<f64>,
    #[serde(default)]
    override_font_size_enabled: bool,
    #[serde(default)]
    custom_color_enabled: bool,
    #[serde(default)]
    light_text_color_argb: Option<i32>,
    #[serde(default)]
    dark_text_color_argb: Option<i32>,
    #[serde(default)]
    use_theme_color: bool,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct TypographySettings {
    #[serde(default)]
    user: CategoryTypography,
    #[serde(default)]
    assistant: CategoryTypography,
    #[serde(default)]
    ui: CategoryTypography,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct TypographyDraft {
    font_scale: f64,
    follow_system_font: bool,
    #[serde(default)]
    ui_font_id: Option<String>,
    #[serde(default)]
    user_font_id: Option<String>,
    #[serde(default)]
    assistant_font_id: Option<String>,
    typography: TypographySettings,
}

fn clamped(value: f64, min: f32, max: f32) -> f32 {
    (value as f32).clamp(min, max)
}

fn valid_scale(value: f64) -> bool {
    let scale = value as f32;
    value.is_finite() && scale.is_finite() && scale > 0.0
}

fn validate_typography(draft: &TypographyDraft) -> bool {
    if !valid_scale(draft.font_scale) {
        return false;
    }
    [
        &draft.typography.user,
        &draft.typography.assistant,
        &draft.typography.ui,
    ]
    .into_iter()
    .all(|category| category.font_scale.is_none_or(valid_scale))
}

fn write_font_id(work: &mut Work, key: &str, font_id: &Option<String>) {
    match font_id {
        Some(id) => work.set_string(key, id),
        None => work.remove(key, "string"),
    }
}

fn write_typography(work: &mut Work, draft: &TypographyDraft) -> Option<()> {
    if !validate_typography(draft) {
        return None;
    }
    work.set_float("font_scale", draft.font_scale as f32);
    work.set_bool("follow_system_font", draft.follow_system_font);
    write_font_id(work, "ui_font", &draft.ui_font_id);
    write_font_id(work, "user_font", &draft.user_font_id);
    write_font_id(work, "assistant_font", &draft.assistant_font_id);
    work.set_string(
        "typography_settings",
        serde_json::to_string(&draft.typography).ok()?,
    );
    Some(())
}

fn write_theme(
    work: &mut Work,
    wallpaper_path: Option<&str>,
    wallpaper: &WallpaperInput,
    panels: &PanelInput,
    reset_placement: bool,
) {
    match wallpaper_path {
        Some(path) => work.set_string("wallpaper", path),
        None => work.remove("wallpaper", "string"),
    }
    work.set_float("wallpaper_opacity", clamped(wallpaper.opacity, 0.0, 1.0));
    work.set_float(
        "wallpaper_blur",
        clamped(wallpaper.blur, 0.0, MAX_WALLPAPER_BLUR),
    );
    work.set_float(
        "wallpaper_brightness",
        clamped(wallpaper.brightness, 0.2, 2.0),
    );
    work.set_float("wallpaper_contrast", clamped(wallpaper.contrast, 0.2, 2.0));
    work.set_float(
        "wallpaper_saturation",
        clamped(wallpaper.saturation, 0.0, 2.0),
    );
    work.set_float("wallpaper_dim", clamped(wallpaper.dim, 0.0, 1.0));
    work.set_bool("wallpaper_flip_h", wallpaper.flip_h);
    if reset_placement {
        work.set_float("wallpaper_offset_x", 0.5);
        work.set_float("wallpaper_offset_y", 0.5);
        work.set_float("wallpaper_scale", 1.0);
        work.set_string("wallpaper_fit", "COVER");
    }
    work.set_bool("interface_acrylic_enabled", panels.acrylic_enabled);
    work.set_float("floating_glass", clamped(panels.floating_glass, 0.0, 1.0));
    if work.prefs().string("ui_style", "") == "LIQUID" {
        work.set_float(
            "liquid_panel_alpha",
            clamped(panels.opacity, MIN_PANEL_OPACITY, 1.0),
        );
    } else {
        work.remove("wallpaper_glass_panel", "bool");
        work.set_float("wallpaper_panel_alpha", clamped(panels.opacity, 0.0, 1.0));
    }
    work.set_string_set(
        "interface_acrylic_excluded",
        panels.control_effects.acrylic_excluded.clone(),
    );
    work.set_string_set(
        "interface_accent_excluded",
        panels.control_effects.accent_excluded.clone(),
    );
    work.set_string_set(
        "interface_opacity_excluded",
        panels.control_effects.opacity_excluded.clone(),
    );
    work.set_bool("panel_accent_enabled", panels.accent_enabled);
    work.set_float(
        "panel_accent_opacity",
        clamped(panels.accent_opacity, 0.0, MAX_PANEL_ACCENT_OPACITY),
    );
}

/// Plan a custom-theme or typography draft into typed DataStore patches.
pub fn plan(input_json: &str) -> Option<String> {
    let request: ThemeRequest = serde_json::from_str(input_json).ok()?;
    let mut work = Work::new(&request.prefs);
    match request.op.as_str() {
        "saveCustomTheme" => {
            write_theme(
                &mut work,
                request.wallpaper_path.as_deref(),
                request.wallpaper.as_ref()?,
                request.panels.as_ref()?,
                request.reset_wallpaper_placement,
            );
            if let Some(draft) = request.typography_draft.as_ref() {
                write_typography(&mut work, draft)?;
            }
        }
        "saveTypographySettings" => write_typography(&mut work, request.draft.as_ref()?)?,
        _ => return None,
    }
    finish(work)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn apply(state: &mut Map<String, Value>, request: &Value) -> Option<String> {
        let mut request = request.clone();
        request["prefs"] = Value::Object(state.clone());
        let raw = plan(&request.to_string())?;
        let patches: Value = serde_json::from_str(&raw).unwrap();
        for patch in patches["patches"].as_array().unwrap() {
            let key = patch["key"].as_str().unwrap();
            if patch["value"].is_null() {
                state.remove(key);
            } else {
                state.insert(key.to_string(), patch["value"].clone());
            }
        }
        Some(raw)
    }

    fn wallpaper() -> Value {
        json!({
            "opacity": 1.5, "blur": 999.0, "brightness": 0.0, "contrast": 5.0,
            "saturation": -1.0, "dim": 9.0, "flipH": true
        })
    }

    fn panels(opacity: f64) -> Value {
        json!({
            "floatingGlass": 2.0, "acrylicEnabled": true, "opacity": opacity,
            "accentEnabled": true, "accentOpacity": 2.0,
            "controlEffects": {
                "acrylicExcluded": ["input", "menu", "input"],
                "accentExcluded": ["composer"],
                "opacityExcluded": []
            }
        })
    }

    fn typography_draft() -> Value {
        json!({
            "fontScale": 1.25, "followSystemFont": false,
            "uiFontId": "f1", "userFontId": null, "assistantFontId": "f2",
            "typography": {
                "user": {"fontScale": 0.8, "overrideFontSizeEnabled": true},
                "assistant": {"fontScale": null, "customColorEnabled": true, "darkTextColorArgb": -1},
                "ui": {"fontScale": 1.1, "useThemeColor": true}
            }
        })
    }

    fn assert_float(value: &Value, expected: f32) {
        let actual = value.as_f64().unwrap() as f32;
        assert!(
            (actual - expected).abs() < 1e-6,
            "expected {expected}, got {actual}"
        );
    }

    #[test]
    fn custom_theme_clamps_fields_resets_placement_and_clears_classic_alpha() {
        let mut state = json!({
            "ui_style": "SIMPLE", "wallpaper_glass_panel": true,
            "liquid_panel_alpha": 0.8, "wallpaper_panel_alpha": 0.4
        })
        .as_object()
        .unwrap()
        .clone();
        let raw = apply(
            &mut state,
            &json!({
                "op": "saveCustomTheme",
                "wallpaperPath": "/files/wall.png",
                "wallpaper": wallpaper(),
                "panels": panels(-1.0),
                "resetWallpaperPlacement": true
            }),
        )
        .unwrap();
        assert!(raw.contains("\"kind\":\"stringSet\""));
        assert_eq!(state["wallpaper"], json!("/files/wall.png"));
        assert_eq!(state["wallpaper_opacity"], json!(1.0));
        assert_eq!(state["wallpaper_blur"], json!(160.0));
        assert_float(&state["wallpaper_brightness"], 0.2);
        assert_eq!(state["wallpaper_contrast"], json!(2.0));
        assert_eq!(state["wallpaper_saturation"], json!(0.0));
        assert_eq!(state["wallpaper_dim"], json!(1.0));
        assert_eq!(state["wallpaper_flip_h"], json!(true));
        assert_eq!(state["wallpaper_offset_x"], json!(0.5));
        assert_eq!(state["wallpaper_offset_y"], json!(0.5));
        assert_eq!(state["wallpaper_scale"], json!(1.0));
        assert_eq!(state["wallpaper_fit"], json!("COVER"));
        assert_eq!(state["interface_acrylic_enabled"], json!(true));
        assert_eq!(state["floating_glass"], json!(1.0));
        assert_eq!(state["wallpaper_panel_alpha"], json!(0.0));
        assert!(!state.contains_key("wallpaper_glass_panel"));
        assert_eq!(state["liquid_panel_alpha"], json!(0.8));
        assert_eq!(
            state["interface_acrylic_excluded"],
            json!(["input", "menu"])
        );
        assert_eq!(state["interface_accent_excluded"], json!(["composer"]));
        assert_eq!(state["interface_opacity_excluded"], json!([]));
        assert_eq!(state["panel_accent_enabled"], json!(true));
        assert_eq!(state["panel_accent_opacity"], json!(1.0));

        apply(
            &mut state,
            &json!({
                "op": "saveCustomTheme",
                "wallpaperPath": null,
                "wallpaper": wallpaper(),
                "panels": panels(0.4),
                "resetWallpaperPlacement": false
            }),
        )
        .unwrap();
        assert!(!state.contains_key("wallpaper"));
        assert_eq!(state["wallpaper_offset_x"], json!(0.5));
    }

    #[test]
    fn liquid_theme_clamps_panel_alpha_at_shared_ui_minimum() {
        let mut state = json!({
            "ui_style": "LIQUID", "wallpaper_glass_panel": true,
            "wallpaper_panel_alpha": 0.4
        })
        .as_object()
        .unwrap()
        .clone();
        apply(
            &mut state,
            &json!({
                "op": "saveCustomTheme", "wallpaperPath": null,
                "wallpaper": wallpaper(), "panels": panels(0.1),
                "resetWallpaperPlacement": false
            }),
        )
        .unwrap();
        assert_float(&state["liquid_panel_alpha"], 0.36);
        assert_eq!(state["wallpaper_panel_alpha"], json!(0.4));
        assert_eq!(state["wallpaper_glass_panel"], json!(true));

        apply(
            &mut state,
            &json!({
                "op": "saveCustomTheme", "wallpaperPath": null,
                "wallpaper": wallpaper(), "panels": panels(1.5),
                "resetWallpaperPlacement": false
            }),
        )
        .unwrap();
        assert_eq!(state["liquid_panel_alpha"], json!(1.0));
    }

    #[test]
    fn custom_theme_writes_typography_atomically_and_rejects_invalid_draft() {
        let mut state = json!({"ui_style": "SIMPLE"}).as_object().unwrap().clone();
        apply(
            &mut state,
            &json!({
                "op": "saveCustomTheme", "wallpaperPath": "/wall.png",
                "wallpaper": wallpaper(), "panels": panels(0.5),
                "resetWallpaperPlacement": false,
                "typographyDraft": typography_draft()
            }),
        )
        .unwrap();
        assert_eq!(state["font_scale"], json!(1.25));
        assert_eq!(state["follow_system_font"], json!(false));
        assert_eq!(state["ui_font"], json!("f1"));
        assert!(!state.contains_key("user_font"));
        assert_eq!(state["assistant_font"], json!("f2"));
        let typography: Value =
            serde_json::from_str(state["typography_settings"].as_str().unwrap()).unwrap();
        assert_eq!(typography["user"]["fontScale"], json!(0.8));
        assert_eq!(typography["assistant"]["darkTextColorArgb"], json!(-1));
        assert_eq!(typography["assistant"]["fontScale"], Value::Null);
        assert_eq!(typography["ui"]["useThemeColor"], json!(true));

        let mut invalid = typography_draft();
        invalid["typography"]["user"]["fontScale"] = json!(0.0);
        let before = state.clone();
        assert!(apply(
            &mut state,
            &json!({
                "op": "saveCustomTheme", "wallpaperPath": "/other.png",
                "wallpaper": wallpaper(), "panels": panels(0.5),
                "resetWallpaperPlacement": true,
                "typographyDraft": invalid
            }),
        )
        .is_none());
        assert_eq!(state, before);
    }

    #[test]
    fn typography_draft_clears_font_slots_and_rejects_bad_scales() {
        let mut state = json!({"ui_font": "old", "user_font": "old", "assistant_font": "keep"})
            .as_object()
            .unwrap()
            .clone();
        apply(
            &mut state,
            &json!({
                "op": "saveTypographySettings",
                "draft": {
                    "fontScale": 1.5, "followSystemFont": true,
                    "uiFontId": null, "userFontId": "f9", "assistantFontId": null,
                    "typography": {"user": {}, "assistant": {}, "ui": {}}
                }
            }),
        )
        .unwrap();
        assert!(!state.contains_key("ui_font"));
        assert_eq!(state["user_font"], json!("f9"));
        assert!(!state.contains_key("assistant_font"));
        assert_eq!(state["font_scale"], json!(1.5));
        assert_eq!(state["follow_system_font"], json!(true));
        for bad in [0.0, -1.0, 1e40] {
            assert!(apply(
                &mut state,
                &json!({
                    "op": "saveTypographySettings",
                    "draft": {
                        "fontScale": bad, "followSystemFont": true,
                        "typography": {"user": {}, "assistant": {}, "ui": {}}
                    }
                }),
            )
            .is_none());
        }
        assert!(plan(&json!({"op": "saveTypographySettings", "prefs": {}}).to_string()).is_none());
        assert!(plan(&json!({"op": "nope", "prefs": {}}).to_string()).is_none());
        assert!(plan("not json").is_none());
    }
}
