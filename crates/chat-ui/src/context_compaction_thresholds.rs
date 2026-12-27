//! Auto-compaction threshold math migrated from ui/chat/ContextCompaction.kt.
//!
//! Rust owns the persisted-setting semantics:
//! - 25 / 50 are literal percentages; 100 is the "keep default 32k reserve"
//!   sentinel converted to `(window - min(32k, window)) / window`;
//! - custom values clamp to [25, defaultPercent] so they never trigger later
//!   than the default;
//! - token thresholds round to nearest (>= 1); reserve is the complement;
//! - recent-turn budget uses the smaller of model window and request window.
//! Message-list cut/candidate selection stays in Kotlin for now.

pub const MIN_THRESHOLD_PERCENT: i32 = 25;
pub const DEFAULT_SENTINEL: i32 = 100;
pub const MAX_RESERVE_TOKENS: i32 = 32_000;

pub fn default_threshold_percent(model_window: i32) -> f32 {
    if model_window <= 0 {
        return MIN_THRESHOLD_PERCENT as f32;
    }
    let max_reserve = MAX_RESERVE_TOKENS.min(model_window);
    ((model_window - max_reserve) as f32 * 100.0 / model_window as f32).clamp(MIN_THRESHOLD_PERCENT as f32, 99.0)
}

pub fn threshold_percent(model_window: i32, setting_percent: i32) -> f32 {
    let default_percent = default_threshold_percent(model_window);
    if setting_percent >= DEFAULT_SENTINEL {
        return default_percent;
    }
    (setting_percent as f32).clamp(MIN_THRESHOLD_PERCENT as f32, default_percent)
}

pub fn threshold_tokens_for_percent(model_window: i32, threshold_percent: f32) -> i32 {
    if model_window <= 0 {
        return 0;
    }
    let percent = if threshold_percent.is_finite() { threshold_percent.clamp(0.0, 100.0) } else { 0.0 };
    ((model_window as f32 * percent / 100.0).round() as i32).max(1)
}

pub fn threshold_tokens_for_setting(model_window: i32, setting_percent: i32) -> i32 {
    threshold_tokens_for_percent(model_window, threshold_percent(model_window, setting_percent))
}

pub fn reserve_tokens(model_window: i32, setting_percent: i32) -> i32 {
    if model_window <= 0 {
        return 0;
    }
    (model_window - threshold_tokens_for_setting(model_window, setting_percent)).max(1)
}

pub fn recent_token_budget(model_window: i32, request_window: Option<i32>, setting_percent: i32) -> i32 {
    if model_window <= 0 {
        return 0;
    }
    let effective_window = model_window.min(request_window.unwrap_or(model_window));
    reserve_tokens(effective_window, setting_percent)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slider_percentages_are_literal_and_default_reserves_32k() {
        assert_eq!(threshold_tokens_for_setting(128_000, 25), 32_000);
        assert_eq!(threshold_tokens_for_setting(128_000, 50), 64_000);
        assert_eq!(threshold_tokens_for_setting(128_000, 100), 96_000);
        assert_eq!(threshold_tokens_for_setting(1_000_000, 100), 968_000);
        assert_eq!(reserve_tokens(128_000, 25), 96_000);
        assert_eq!(reserve_tokens(128_000, 50), 64_000);
        assert_eq!(reserve_tokens(128_000, 100), 32_000);
    }

    #[test]
    fn small_windows_never_reserve_more_than_window() {
        assert_eq!(default_threshold_percent(16_000), 25.0);
        assert_eq!(threshold_percent(16_000, 100), 25.0);
        assert_eq!(threshold_tokens_for_setting(16_000, 100), 4_000);
        assert_eq!(reserve_tokens(16_000, 100), 12_000);
        assert_eq!(default_threshold_percent(0), 25.0);
        assert_eq!(threshold_tokens_for_setting(0, 100), 0);
        assert_eq!(threshold_tokens_for_percent(-5, 50.0), 0);
        assert_eq!(reserve_tokens(0, 100), 0);
    }

    #[test]
    fn custom_percent_clamps_between_min_and_default_never_later() {
        // default for 128k is 75%; 90 must clamp down to 75, 10 up to 25.
        assert_eq!(threshold_percent(128_000, 10), 25.0);
        assert_eq!(threshold_percent(128_000, 90), 75.0);
        assert_eq!(threshold_percent(128_000, 60), 60.0);
        assert_eq!(threshold_percent(128_000, 100), 75.0);
        assert_eq!(threshold_percent(128_000, 999), 75.0);
        // 16k default is 25% (max reserve = window); anything below sentinel clamps to 25.
        assert_eq!(threshold_percent(16_000, 50), 25.0);
    }

    #[test]
    fn token_rounding_and_recent_budget_window_selection() {
        assert_eq!(threshold_tokens_for_percent(1_000, 33.333), 333);
        assert_eq!(threshold_tokens_for_percent(3, 50.0), 2);
        assert_eq!(threshold_tokens_for_percent(100, 0.0), 1);
        assert_eq!(threshold_tokens_for_percent(100, 150.0), 100);
        assert_eq!(recent_token_budget(128_000, None, 100), 32_000);
        assert_eq!(recent_token_budget(128_000, Some(32_000), 100), 24_000);
        assert_eq!(recent_token_budget(32_000, Some(128_000), 100), 24_000);
        assert_eq!(recent_token_budget(0, Some(32_000), 100), 0);
    }
}
