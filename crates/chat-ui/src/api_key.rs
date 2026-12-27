//! API-key input cleanup / header-safety rules (migrated from data/ApiKey.kt).
//!
//! HTTP header values accept visible ASCII only (0x21..=0x7E). Keys are often
//! pasted with whitespace, CJK placeholders or full-width punctuation; Rust
//! owns the three pure rules:
//! - `normalize`: remove every whitespace char (newlines, spaces, full-width
//!   space), never silently drop other characters;
//! - `is_header_safe`: all UTF-16 units are 0x21..=0x7E (empty key is safe —
//!   "missing key" is reported by a different path);
//! - `first_illegal_code`: first UTF-16 unit outside 0x21..=0x7E (as i32, -1
//!   when none) so the UI can name the offending character.

pub fn normalize(raw: &str) -> String {
    raw.chars().filter(|c| !c.is_whitespace()).collect()
}

pub fn is_header_safe(key: &str) -> bool {
    key.encode_utf16().all(|unit| (0x21..=0x7E).contains(&unit))
}

pub fn first_illegal_code(key: &str) -> Option<i32> {
    key.encode_utf16()
        .find(|unit| !(0x21..=0x7E).contains(unit))
        .map(i32::from)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_removes_ascii_and_fullwidth_whitespace_but_not_other_chars() {
        assert_eq!(normalize("  sk-abc123\n"), "sk-abc123");
        assert_eq!(normalize("sk-\nab\r\nc123"), "sk-abc123");
        assert_eq!(normalize("sk-\u{3000}abc"), "sk-abc");
        assert_eq!(normalize("sk-你的密钥"), "sk-你的密钥");
        assert_eq!(normalize(""), "");
    }

    #[test]
    fn header_safe_accepts_visible_ascii_only() {
        assert!(is_header_safe("sk-abc_DEF.123~+/="));
        assert!(is_header_safe(""));
        assert!(!is_header_safe("sk-你的密钥"));
        assert!(!is_header_safe("sk-abc。"));
        assert!(!is_header_safe("sk-abc\ndef"));
        assert!(!is_header_safe("sk abc"));
        assert!(!is_header_safe("sk-\u{7f}"));
        assert!(!is_header_safe("sk-\u{1f}"));
    }

    #[test]
    fn first_illegal_code_points_at_the_first_offender() {
        assert_eq!(first_illegal_code("sk-abc_DEF.123~+/="), None);
        assert_eq!(first_illegal_code(""), None);
        assert_eq!(first_illegal_code("sk-你的密钥"), Some('你' as i32));
        assert_eq!(first_illegal_code("sk-abc。"), Some('。' as i32));
        assert_eq!(first_illegal_code("sk-abc\ndef"), Some('\n' as i32));
        assert_eq!(first_illegal_code("abc  def"), Some(' ' as i32));
    }
}
