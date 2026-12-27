//! Soft-break normalization business migrated from ui/markdown/SoftBreaks.kt.
//!
//! Chinese creative writing often uses a bare single newline as a paragraph
//! break, while Markdown merges it into a space. Rust owns the rule engine:
//! insert a blank line between eligible adjacent lines while leaving alone:
//! fenced code, tables, existing blank lines, hard breaks (two trailing spaces
//! or trailing backslash), indented continuation lines, sentence-continuation
//! punctuation (unless the next line starts a block), consecutive quote lines.
//! Kotlin only calls `markdownNormalizeSoftBreaks` / `markdownNeedsSoftBreak` /
//! `markdownFenceMarkerOf`; streaming uses the same Rust rules.

pub fn fence_marker_of(trimmed: &str) -> Option<&'static str> {
    if trimmed.starts_with("```") {
        Some("```")
    } else if trimmed.starts_with("~~~") {
        Some("~~~")
    } else {
        None
    }
}

const CONTINUATION_PUNCTUATION: &str = "，、；：,;:（(「『“‘《〈【〔";

fn ends_with_hard_break(line: &str) -> bool {
    line.ends_with("  ") || line.ends_with('\\')
}

fn ends_with_continuation(line: &str) -> bool {
    match line.chars().rev().find(|c| !c.is_whitespace()) {
        Some(last) => CONTINUATION_PUNCTUATION.contains(last),
        None => false,
    }
}

fn is_list_marker_start(t: &str) -> bool {
    let mut chars = t.chars().peekable();
    match chars.next() {
        Some('-') | Some('*') | Some('+') => {}
        Some(c) if c.is_ascii_digit() => {
            while let Some(next) = chars.peek() {
                if next.is_ascii_digit() {
                    chars.next();
                } else {
                    break;
                }
            }
            match chars.next() {
                Some('.') | Some(')') => {}
                _ => return false,
            }
        }
        _ => return false,
    }
    chars.next().is_some_and(char::is_whitespace)
}

fn starts_new_block(line: &str) -> bool {
    let t = line.trim_start();
    t.starts_with("```")
        || t.starts_with("~~~")
        || t.starts_with('|')
        || t.starts_with('#')
        || t.starts_with('>')
        || t.starts_with("---")
        || t.starts_with("***")
        || is_list_marker_start(t)
}

fn is_table_row(line: &str) -> bool {
    line.trim_start().starts_with('|')
}

fn is_quote_line(line: &str) -> bool {
    line.trim_start().starts_with('>')
}

pub fn needs_soft_break(line: &str, next: &str) -> bool {
    let line_blank = line.trim().is_empty();
    let next_blank = next.trim().is_empty();
    let line_indented = line.chars().next().is_some_and(char::is_whitespace);
    let next_indented = next.chars().next().is_some_and(char::is_whitespace);
    !(line_blank
        || next_blank
        || ends_with_hard_break(line)
        || (ends_with_continuation(line) && !starts_new_block(next))
        || is_table_row(line)
        || (is_quote_line(line) && is_quote_line(next))
        || line_indented
        || next_indented)
}

/// Kotlin `String.lines()` semantics: split LF/CRLF (a lone CR is also a line
/// separator there; handle it too), preserving a trailing empty line.
fn split_lines(markdown: &str) -> Vec<String> {
    let mut lines = Vec::new();
    let mut current = String::new();
    let mut chars = markdown.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '\r' => {
                if chars.peek() == Some(&'\n') {
                    chars.next();
                }
                lines.push(std::mem::take(&mut current));
            }
            '\n' => lines.push(std::mem::take(&mut current)),
            other => current.push(other),
        }
    }
    lines.push(current);
    lines
}

pub fn normalize_soft_breaks(markdown: &str) -> String {
    let lines = split_lines(markdown);
    let mut out: Vec<String> = Vec::with_capacity(lines.len() * 2);
    let mut fence_marker: Option<&'static str> = None;
    for (index, line) in lines.iter().enumerate() {
        let marker = fence_marker_of(line.trim_start());
        if let Some(marker) = marker {
            match fence_marker {
                None => fence_marker = Some(marker),
                Some(open) if open == marker => fence_marker = None,
                _ => {}
            }
        }
        out.push(line.clone());
        if fence_marker.is_some() {
            continue;
        }
        let Some(next) = lines.get(index + 1) else {
            continue;
        };
        if needs_soft_break(line, next) {
            out.push(String::new());
        }
    }
    out.join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bare_single_newlines_become_paragraph_breaks_and_idempotent() {
        assert_eq!(normalize_soft_breaks("第一段\n第二段"), "第一段\n\n第二段");
        assert_eq!(normalize_soft_breaks("第一段\n\n第二段"), "第一段\n\n第二段");
        assert_eq!(normalize_soft_breaks("a\r\nb"), "a\n\nb");
        assert_eq!(normalize_soft_breaks(""), "");
        assert_eq!(normalize_soft_breaks("单行"), "单行");
        let once = normalize_soft_breaks("一段\n二段\n三段");
        assert_eq!(normalize_soft_breaks(&once), once);
    }

    #[test]
    fn hard_breaks_and_continuation_punctuation_are_preserved() {
        assert_eq!(normalize_soft_breaks("句子 A。  \n句子 B。"), "句子 A。  \n句子 B。");
        assert_eq!(normalize_soft_breaks("句子 A。\\\n句子 B。"), "句子 A。\\\n句子 B。");
        assert_eq!(normalize_soft_breaks("长句，\n续行"), "长句，\n续行");
        assert_eq!(normalize_soft_breaks("开头（\n续行"), "开头（\n续行");
        assert_eq!(normalize_soft_breaks("长句，\n# 新块"), "长句，\n\n# 新块");
        assert_eq!(normalize_soft_breaks("句子。\n下一段"), "句子。\n\n下一段");
        // Continuation rule is per line: the second line ends with a period → break before third.
        assert_eq!(normalize_soft_breaks("a，\nb。\nc"), "a，\nb。\n\nc");
    }

    #[test]
    fn code_fences_tables_quotes_and_indented_lines_are_untouched() {
        let code = "前文\n```\nlet x = 1\nlet y = 2\n```\n后文";
        assert_eq!(normalize_soft_breaks(code), "前文\n\n```\nlet x = 1\nlet y = 2\n```\n\n后文");
        let tilde = "~~~\nfoo\n~~~\nbar";
        assert_eq!(normalize_soft_breaks(tilde), "~~~\nfoo\n~~~\n\nbar");
        assert_eq!(normalize_soft_breaks("| a | b |\n| - | - |\n| 1 | 2 |"), "| a | b |\n| - | - |\n| 1 | 2 |");
        assert_eq!(normalize_soft_breaks("表如下：\n| a |\n| - |"), "表如下：\n\n| a |\n| - |");
        assert_eq!(normalize_soft_breaks("> [!NOTE]\n> 正文"), "> [!NOTE]\n> 正文");
        assert_eq!(normalize_soft_breaks("> 一段\n\n> 二段"), "> 一段\n\n> 二段");
        assert_eq!(normalize_soft_breaks("  indented\ncontinued"), "  indented\ncontinued");
        assert_eq!(normalize_soft_breaks("first\n  indented"), "first\n  indented");
        assert_eq!(normalize_soft_breaks("看代码：\n```\nx\n```"), "看代码：\n\n```\nx\n```");
    }

    #[test]
    fn fence_marker_and_list_block_detection() {
        assert_eq!(fence_marker_of("```rust"), Some("```"));
        assert_eq!(fence_marker_of("~~~"), Some("~~~"));
        assert_eq!(fence_marker_of("`x`"), None);
        assert_eq!(fence_marker_of("  ```"), None);
        // A continuation before a list/heading still starts a new block.
        assert_eq!(normalize_soft_breaks("说明：\n- 第一项"), "说明：\n\n- 第一项");
        assert_eq!(normalize_soft_breaks("说明：\n1. 第一项"), "说明：\n\n1. 第一项");
        assert_eq!(normalize_soft_breaks("说明：\n2) 第一项"), "说明：\n\n2) 第一项");
        // `-` without a following whitespace is prose, not a list marker.
        assert_eq!(normalize_soft_breaks("说明：\n-x"), "说明：\n-x");
    }
}
