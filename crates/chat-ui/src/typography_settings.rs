//! Typography effective-value rules migrated from data/TypographySettings.kt.
//!
//! Rust owns per-category effective font scale and text colour semantics:
//! - size override applies only when enabled; a missing custom scale falls back
//!   to the global scale (the disabled custom value is retained in the DTO but
//!   ignored);
//! - custom colour (when enabled) wins with light/dark ARGB and falls back to
//!   the default ARGB when that side is absent;
//! - otherwise USER may use the theme colour when enabled and provided;
//! - everything else uses the default ARGB.
//! Kotlin keeps the `@Serializable` data classes, slot switching and copy.

pub fn effective_font_scale(override_enabled: bool, custom_scale: Option<f32>, global_scale: f32) -> f32 {
    if override_enabled {
        custom_scale.unwrap_or(global_scale)
    } else {
        global_scale
    }
}

pub fn effective_text_color(
    custom_color_enabled: bool,
    slot_is_user: bool,
    use_theme_color: bool,
    is_dark: bool,
    light_argb: Option<i32>,
    dark_argb: Option<i32>,
    default_argb: i32,
    theme_argb: Option<i32>,
) -> i32 {
    if custom_color_enabled {
        return if is_dark { dark_argb } else { light_argb }.unwrap_or(default_argb);
    }
    if slot_is_user && use_theme_color {
        if let Some(theme) = theme_argb {
            return theme;
        }
    }
    default_argb
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT: i32 = 0xFF1A1A1A_u32 as i32;
    const LIGHT: i32 = 0xFF118844_u32 as i32;
    const DARK: i32 = 0xFFEEEEEE_u32 as i32;
    const THEME: i32 = 0xFF4D6BFE_u32 as i32;

    #[test]
    fn font_size_override_only_applies_when_enabled_and_retains_custom() {
        // Disabled custom value is ignored for effective scale.
        assert_eq!(effective_font_scale(false, Some(1.2), 0.9), 0.9);
        assert_eq!(effective_font_scale(true, Some(1.2), 0.9), 1.2);
        // Enabled but missing custom value falls back to global.
        assert_eq!(effective_font_scale(true, None, 0.9), 0.9);
        assert_eq!(effective_font_scale(false, None, 0.85), 0.85);
    }

    #[test]
    fn custom_colour_defaults_off_and_is_ignored_when_disabled() {
        assert_eq!(
            effective_text_color(false, false, false, false, Some(LIGHT), None, DEFAULT, None),
            DEFAULT
        );
        assert_eq!(
            effective_text_color(true, false, false, false, Some(LIGHT), None, DEFAULT, None),
            LIGHT
        );
        // Enabled but light side missing → default; dark side independent.
        assert_eq!(
            effective_text_color(true, false, false, false, None, Some(DARK), DEFAULT, None),
            DEFAULT
        );
        assert_eq!(
            effective_text_color(true, false, false, true, Some(LIGHT), Some(DARK), DEFAULT, None),
            DARK
        );
    }

    #[test]
    fn theme_colour_only_for_user_slot_and_only_when_custom_is_off() {
        // Custom colour wins over theme even for USER.
        assert_eq!(
            effective_text_color(true, true, true, false, Some(LIGHT), None, DEFAULT, Some(THEME)),
            LIGHT
        );
        // Custom off → USER + useTheme → theme.
        assert_eq!(
            effective_text_color(false, true, true, false, Some(LIGHT), None, DEFAULT, Some(THEME)),
            THEME
        );
        // Assistant never gets theme colour; missing theme falls back to default.
        assert_eq!(
            effective_text_color(false, false, true, false, None, None, DEFAULT, Some(THEME)),
            DEFAULT
        );
        assert_eq!(
            effective_text_color(false, true, true, false, None, None, DEFAULT, None),
            DEFAULT
        );
        assert_eq!(
            effective_text_color(false, true, false, false, None, None, DEFAULT, Some(THEME)),
            DEFAULT
        );
    }
}
