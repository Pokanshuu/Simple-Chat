//! Markdown render-range rules behind the old `renderRanges` JNI entry point.
//!
//! These pairs index the original Kotlin string in UTF-16 code units (the
//! host applies its own inline Markdown engine per range). The logic is the
//! same as `chat_markdown::render_ranges`, moved here so the UniFFI surface no
//! longer has to route through the frozen `chat-ui`/`chat-markdown` crates.

#[derive(Clone, Copy, PartialEq, Eq)]
enum Family {
    List,
    Table,
    Other,
}

fn classify(s: &str) -> Family {
    if s.starts_with('|') {
        return Family::Table;
    }
    if ["- ", "+ ", "* "].iter().any(|p| s.starts_with(p)) {
        return Family::List;
    }
    let digits = s.bytes().take_while(u8::is_ascii_digit).count();
    if (1..=9).contains(&digits) && s[digits..].starts_with(['.', ')']) {
        Family::List
    } else {
        Family::Other
    }
}

/// Never normalize the body here: the renderer uses the offsets as stable keys.
///
/// Returns `[start0, end0, start1, end1, ...]` in UTF-16 code-unit offsets;
/// empty/blank input yields an empty vector.
pub fn render_ranges(source: &str) -> Vec<i32> {
    let mut out = Vec::new();
    let mut previous = Family::Other;
    let mut fence = None;
    let mut start = None;
    let mut offset = 0;
    for line in source.split('\n') {
        let trimmed = line.trim_start();
        let marker = if trimmed.starts_with("```") {
            Some('`')
        } else if trimmed.starts_with("~~~") {
            Some('~')
        } else {
            None
        };
        if let Some(m) = marker {
            if fence.is_none() {
                fence = Some(m)
            } else if fence == Some(m) {
                fence = None;
            }
        }
        if fence.is_none() && trimmed.is_empty() {
            if start.take().is_some() {
                out.push(offset - 1);
            }
        } else if start.is_none() {
            let family = classify(trimmed);
            let indent = line[..line.len() - trimmed.len()].chars().count();
            if (previous == Family::List && (family == Family::List || (1..=8).contains(&indent)))
                || (previous == Family::Table && family == Family::Table)
            {
                out.pop(); // Extend the last range, retaining its intervening whitespace.
            } else {
                out.push(offset);
                previous = family;
            }
            start = Some(offset);
        }
        offset += line.encode_utf16().count() as i32 + 1;
    }
    if start.is_some() {
        out.push(offset - 1);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn offsets_and_fences() {
        for text in [
            "",
            "\n \n",
            "🦀\n\n汉",
            "```rust\na\n\nb\n```\n\nx",
            "1. a\n\n   b\n\n2) c",
            "|x|\n\n|y|",
            "~~~\n\n🦀\n",
        ] {
            let ranges = render_ranges(text);
            let units: Vec<_> = text.encode_utf16().collect();
            assert_eq!(ranges.len() % 2, 0);
            for pair in ranges.chunks_exact(2) {
                assert!(
                    !String::from_utf16(&units[pair[0] as usize..pair[1] as usize])
                        .unwrap()
                        .is_empty()
                );
            }
        }
        assert_eq!(render_ranges("🦀\n\n汉"), [0, 2, 4, 5]);
        assert_eq!(render_ranges("1. a\n\n   b\n\n2) c"), [0, 16]);
        assert_eq!(render_ranges("|x|\n\n|y|"), [0, 8]);
        assert_eq!(render_ranges("~~~\n\n🦀\n"), [0, 8]);
    }

    /// Pins the Android device regression (`RustFlowRegression`): emoji and
    /// NUL count as UTF-16 units and the empty line splits the two blocks.
    #[test]
    fn supplementary_nul_and_blank_line_match_device_regression() {
        assert_eq!(render_ranges("🦀中\u{0000}\n\nA"), vec![0, 4, 6, 7]);
    }

    #[test]
    fn empty_and_blank_sources_yield_no_ranges() {
        assert_eq!(render_ranges(""), Vec::<i32>::new());
        assert_eq!(render_ranges("\n\n\n"), Vec::<i32>::new());
        assert_eq!(render_ranges("   \n\t\n"), Vec::<i32>::new());
    }
}
