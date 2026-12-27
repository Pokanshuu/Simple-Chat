//! ChatRepository draft/title normalization rules (migrated from Kotlin).
//!
//! First ChatRepository business slice moved to Rust:
//! - `draft_for_storage`: empty text deletes the draft row (`None`); otherwise
//!   keep at most `max_chars` UTF-16 code units (matching Kotlin `take`, which
//!   counts UTF-16 units), trimming a split surrogate pair to stay valid UTF-8.
//! - `title_for_storage`: trim and treat whitespace-only/null titles as absent.
//! Kotlin keeps only the Room persistence calls around these rules.

pub fn draft_for_storage(text: &str, max_chars: usize) -> Option<String> {
    if text.is_empty() {
        return None;
    }
    let mut units: Vec<u16> = text.encode_utf16().take(max_chars).collect();
    if units.last().is_some_and(|u| (0xD800..=0xDBFF).contains(u)) {
        units.pop();
    }
    Some(String::from_utf16_lossy(&units))
}

pub fn title_for_storage(title: &str) -> Option<String> {
    let trimmed = title.trim();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed.to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_draft_deletes_and_whitespace_is_content() {
        assert_eq!(draft_for_storage("", 100_000), None);
        assert_eq!(draft_for_storage("写一半的想法", 100_000).as_deref(), Some("写一半的想法"));
        assert_eq!(draft_for_storage("  ", 100_000).as_deref(), Some("  "));
    }

    #[test]
    fn oversized_draft_is_tail_truncated_at_max_chars() {
        let huge = "a".repeat(105_000);
        let stored = draft_for_storage(&huge, 100_000).unwrap();
        assert_eq!(stored.len(), 100_000);
        assert!(stored.starts_with('a'));
        let exact = "b".repeat(100_000);
        assert_eq!(draft_for_storage(&exact, 100_000), Some(exact));
        // Never emit a lone high surrogate when truncation splits a pair.
        let emoji = "😀".repeat(5);
        let cut = draft_for_storage(&emoji, 5).unwrap();
        assert_eq!(cut, "😀😀");
    }

    #[test]
    fn title_blank_or_null_absent_and_trimmed() {
        assert_eq!(title_for_storage(""), None);
        assert_eq!(title_for_storage("   "), None);
        assert_eq!(title_for_storage("\n\t"), None);
        assert_eq!(title_for_storage("  秋夜  ").as_deref(), Some("秋夜"));
    }
}
