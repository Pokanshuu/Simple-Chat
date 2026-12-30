//! Token weight rule behind the old `tokenWeight` JNI entry point.
//!
//! The bridge read the original Java `String` as UTF-16 code units and called
//! `chat_core::token_weight_utf16`; `chat_core::token_weight` does exactly that
//! for a Rust `String` (`encode_utf16`), so a non-BMP character contributes
//! two non-CJK units just like Kotlin `String.length` / `Char` iteration.

/// Twelfths-of-a-token weight for `text`, counting UTF-16 code units.
///
/// Never returns a negative value (the old JNI returned `-1` only for a null
/// Java string, which the Kotlin non-null declaration could not produce).
pub fn weight(text: &str) -> i64 {
    chat_core::token_weight(text)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Pins the Android device regression values (`RustFlowRegression`).
    #[test]
    fn supplementary_and_nul_units_match_kotlin_char_weight() {
        // 🦀 = D83E DD80 (two non-CJK units) + 中 (one CJK unit): 2*3 + 8 = 14.
        assert_eq!(weight("🦀中"), 14);
        // The NUL unit counts as one more non-CJK unit: 14 + 3 = 17.
        assert_eq!(weight("🦀中\u{0000}"), 17);
    }

    #[test]
    fn ascii_cjk_and_empty_text_keep_twelfth_weights() {
        assert_eq!(weight(""), 0);
        assert_eq!(weight("abc"), 9);
        assert_eq!(weight("中中"), 16);
        assert_eq!(weight("中a"), 11);
        // Hiragana, Katakana, Hangul and CJK extension A are CJK.
        assert_eq!(weight("あア한\u{3400}"), 32);
        // Full-width punctuation and emoji are not CJK units.
        assert_eq!(weight("，。😀"), 12);
        assert!(weight("混合 mixed 文本") > 0);
    }
}
