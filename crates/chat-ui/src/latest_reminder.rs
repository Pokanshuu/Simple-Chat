//! Time/location reminder business migrated from data/LatestReminder.kt.
//!
//! Kotlin still formats the date and locale-specific weekday from
//! `LocalDateTime` (java.time, Android locale data). Rust owns:
//! - `normalize_region`: commas (ASCII/Chinese/、), newlines and tabs become
//!   spaces; whitespace runs collapse to one space; trim; cap at 20 UTF-16 code
//!   units; trim again. Empty/blank region stays an empty field, never omitted.
//! - `format_latest_reminder`: always five comma-separated fields
//!   `date,weekday,region,platform,language` so the server's positional
//!   parser cannot shift.
//! The platform default "App" and region limit remain exported in Kotlin.

pub const REGION_MAX_CHARS: usize = 20;

fn take_utf16_units(text: &str, max_units: usize) -> String {
    let mut units: Vec<u16> = text.encode_utf16().take(max_units).collect();
    if units.last().is_some_and(|u| (0xD800..=0xDBFF).contains(u)) {
        units.pop();
    }
    String::from_utf16_lossy(&units)
}

pub fn normalize_region(raw: &str) -> String {
    // Step 1: separators (ASCII/Chinese comma, enumeration comma, newline,
    // carriage return, tab) → space.
    let replaced: String = raw
        .chars()
        .map(|c| match c {
            ',' | '，' | '、' | '\n' | '\r' | '\t' => ' ',
            other => other,
        })
        .collect();
    // Step 2: collapse whitespace runs (Kotlin `\s{2,}` then trim) — splitting
    // on any whitespace and joining with single spaces gives the same result
    // for the relevant inputs (other single whitespace is trimmed at the ends).
    let collapsed = replaced.split_whitespace().collect::<Vec<_>>().join(" ");
    let capped = take_utf16_units(collapsed.trim(), REGION_MAX_CHARS);
    capped.trim().to_string()
}

pub fn format_latest_reminder(
    date: &str,
    weekday: &str,
    region: &str,
    platform: &str,
    language_label: &str,
) -> String {
    format!("{date},{weekday},{},{platform},{language_label}", normalize_region(region))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn region_separators_collapse_and_trim() {
        assert_eq!(normalize_region("杭州, 浙江"), "杭州 浙江");
        assert_eq!(normalize_region("杭州，浙江"), "杭州 浙江");
        assert_eq!(normalize_region("杭州、浙江"), "杭州 浙江");
        assert_eq!(normalize_region("杭州\n\t浙江"), "杭州 浙江");
        assert_eq!(normalize_region("杭州  浙江"), "杭州 浙江");
        assert_eq!(normalize_region("  杭州 "), "杭州");
        assert_eq!(normalize_region("   "), "");
        assert_eq!(normalize_region(""), "");
        let long = "杭".repeat(30);
        assert_eq!(normalize_region(&long).chars().count(), REGION_MAX_CHARS);
        // The 20-unit cap cuts at a space; the final trim removes it.
        assert_eq!(
            normalize_region("杭州 浙江 杭州 浙江 杭州 浙江 杭州 浙江"),
            "杭州 浙江 杭州 浙江 杭州 浙江 杭州"
        );
    }

    #[test]
    fn reminder_always_has_five_fields() {
        assert_eq!(
            format_latest_reminder("2026-11-14", "星期六", "杭州", "App", "中文"),
            "2026-11-14,星期六,杭州,App,中文"
        );
        assert_eq!(
            format_latest_reminder("2026-11-14", "Saturday", "Hangzhou", "Web", "English"),
            "2026-11-14,Saturday,Hangzhou,Web,English"
        );
        assert_eq!(
            format_latest_reminder("2026-01-05", "Monday", "", "App", "English"),
            "2026-01-05,Monday,,App,English"
        );
        let with_commas = format_latest_reminder("2026-11-14", "星期六", "杭州, 浙江", "App", "中文");
        assert_eq!(with_commas, "2026-11-14,星期六,杭州 浙江,App,中文");
        assert_eq!(with_commas.split(',').count(), 5);
        let blank = format_latest_reminder("2026-11-14", "星期六", "  ", "App", "中文");
        assert_eq!(blank, "2026-11-14,星期六,,App,中文");
        assert_eq!(blank.split(',').count(), 5);
    }
}
