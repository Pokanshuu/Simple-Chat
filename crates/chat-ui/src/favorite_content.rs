//! Favorite content normalization business (migrated from data/Favorites.kt).
//!
//! Rust owns:
//! - `preview`: collapse every whitespace run to one space, trim, then keep at
//!   most 280 UTF-16 code units (Kotlin `take` counts UTF-16; do not leave a
//!   lone high surrogate at the cut).
//! - `normalize_name`: trim; reject blank; reject names over 20 UTF-16 units.
//! - `encode_names` / `decode_names`: JSON string-array codec for non-image
//!   attachment names (empty/null → absent; malformed → empty on decode).
//! Image/text attachment filtering stays in Kotlin (it is just a field check).

use serde_json::{json, Value};

pub const PREVIEW_CHARS: usize = 280;
pub const MAX_NAME_CHARS: usize = 20;

fn take_utf16_units(text: &str, max_units: usize) -> String {
    let mut units: Vec<u16> = text.encode_utf16().take(max_units).collect();
    if units.last().is_some_and(|u| (0xD800..=0xDBFF).contains(u)) {
        units.pop();
    }
    String::from_utf16_lossy(&units)
}

pub fn preview(text: &str) -> String {
    let collapsed = text.split_whitespace().collect::<Vec<_>>().join(" ");
    take_utf16_units(&collapsed, PREVIEW_CHARS)
}

pub fn normalize_name(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.encode_utf16().count() > MAX_NAME_CHARS {
        None
    } else {
        Some(trimmed.to_string())
    }
}

/// Input is a JSON array of strings; empty array → None. Returns canonical JSON.
pub fn encode_names(names_json: &str) -> Option<String> {
    let Ok(names) = serde_json::from_str::<Vec<String>>(names_json) else {
        return None;
    };
    if names.is_empty() {
        return None;
    }
    serde_json::to_string(&names).ok()
}

/// Blank/null → empty list; malformed JSON or non-string entries → empty list.
pub fn decode_names(raw: &str) -> Vec<String> {
    if raw.trim().is_empty() {
        return Vec::new();
    }
    match serde_json::from_str::<Value>(raw) {
        Ok(Value::Array(items)) => items
            .into_iter()
            .map(|item| item.as_str().map(str::to_string))
            .collect::<Option<Vec<_>>>()
            .unwrap_or_default(),
        _ => Vec::new(),
    }
}

pub fn decode_names_json(raw: &str) -> String {
    serde_json::to_string(&decode_names(raw)).unwrap_or_else(|_| "[]".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preview_collapses_whitespace_and_truncates_to_utf16_budget() {
        let text = format!("  第一段\n\n第二段\t{}", "x".repeat(400));
        let p = preview(&text);
        assert_eq!(p.encode_utf16().count(), PREVIEW_CHARS);
        assert!(p.starts_with("第一段 第二段"));
        assert!(!p.contains('\n') && !p.contains('\t'));
        assert_eq!(preview("  a\n\t b  "), "a b");
        // Truncation never splits a surrogate pair.
        assert_eq!(preview(&"😀".repeat(200)).encode_utf16().count(), 280);
        assert_eq!(preview(&"😀".repeat(200)).chars().count(), 140);
    }

    #[test]
    fn folder_name_trim_blank_and_length_validation() {
        assert_eq!(normalize_name("  人物设定  ").as_deref(), Some("人物设定"));
        assert_eq!(normalize_name("   "), None);
        assert_eq!(normalize_name(""), None);
        assert_eq!(normalize_name(&"x".repeat(MAX_NAME_CHARS)).as_deref(), Some("x".repeat(20).as_str()));
        assert_eq!(normalize_name(&"x".repeat(MAX_NAME_CHARS + 1)), None);
        // 20 UTF-16 units = 20 ASCII; 11 emoji = 22 units → rejected.
        assert_eq!(normalize_name(&"😀".repeat(10)), Some("😀".repeat(10)));
        assert_eq!(normalize_name(&"😀".repeat(11)), None);
    }

    #[test]
    fn attachment_names_roundtrip_and_degrade_safely() {
        let encoded = encode_names(r#"["设定.md","大纲.txt"]"#).unwrap();
        assert_eq!(decode_names(&encoded), vec!["设定.md", "大纲.txt"]);
        assert_eq!(encode_names("[]"), None);
        assert_eq!(decode_names(""), Vec::<String>::new());
        assert_eq!(decode_names("   "), Vec::<String>::new());
        assert_eq!(decode_names("not json"), Vec::<String>::new());
        assert_eq!(decode_names(r#"[1,"x"]"#), Vec::<String>::new());
        assert_eq!(decode_names_json(r#"["a"]"#), r#"["a"]"#);
        assert_eq!(decode_names_json("garbage"), "[]");
    }
}
