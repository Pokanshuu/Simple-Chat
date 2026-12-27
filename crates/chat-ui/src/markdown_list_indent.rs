//! List-indent normalization business migrated from ui/markdown/ListIndentNormalize.kt.
//!
//! Models often indent list-item body lines deeper than the marker's content
//! column. CommonMark treats the extra spaces as literal text, producing an
//! ugly right shift. Rust owns the line pass that clamps body-line indentation
//! to the current list item's content indent while keeping marker lines and
//! nested lists intact and leaving fenced code blocks untouched.
//!
//! Marker widths: `- ` / `* ` / `+ ` = 2; task `- [ ] ` = 6; ordered `1. ` /
//! `12) ` = digits + 2. Only line-leading markers (already trimStart'ed) count.

use crate::markdown_soft_breaks::fence_marker_of;

fn list_marker_width(trimmed: &str) -> Option<usize> {
    let bytes = trimmed.as_bytes();
    if bytes.len() < 2 {
        return None;
    }
    if matches!(bytes[0], b'-' | b'*' | b'+') && bytes[1] == b' ' {
        // Task list: `- [ ] ` content starts after the task box.
        if bytes.len() >= 6 && bytes[2] == b'[' && bytes[4] == b']' && bytes[5] == b' ' {
            return Some(6);
        }
        return Some(2);
    }
    let mut digits = 0usize;
    while digits < bytes.len() && bytes[digits].is_ascii_digit() {
        digits += 1;
    }
    if digits == 0 {
        return None;
    }
    let dot = *bytes.get(digits)?;
    if dot != b'.' && dot != b')' {
        return None;
    }
    if *bytes.get(digits + 1)? != b' ' {
        return None;
    }
    Some(digits + 2)
}

pub fn normalize_list_indent(markdown: &str) -> String {
    if markdown.is_empty() {
        return String::new();
    }
    let lines: Vec<&str> = markdown.split('\n').collect();
    let mut out: Vec<String> = Vec::with_capacity(lines.len());
    let mut content_indents: Vec<usize> = Vec::new();
    let mut fence: Option<&'static str> = None;

    for line in lines {
        let trimmed = line.trim_start();
        let marker = fence_marker_of(trimmed);
        if let Some(marker) = marker {
            match fence {
                None => fence = Some(marker),
                Some(open) if open == marker => fence = None,
                _ => {}
            }
            out.push(line.to_string());
            continue;
        }
        if fence.is_some() {
            out.push(line.to_string());
            continue;
        }
        if trimmed.is_empty() {
            out.push(line.to_string());
            continue;
        }
        let indent = line.len() - trimmed.len();
        if let Some(marker_width) = list_marker_width(trimmed) {
            while content_indents.last().is_some_and(|last| indent < *last) {
                content_indents.pop();
            }
            let content_indent = indent + marker_width;
            match content_indents.last().copied() {
                None => content_indents.push(content_indent),
                Some(last) if indent >= last => content_indents.push(content_indent),
                Some(_) => {
                    if let Some(last) = content_indents.last_mut() {
                        *last = content_indent;
                    }
                }
            }
            out.push(line.to_string());
            continue;
        }
        if let Some(&content_indent) = content_indents.last() {
            if indent > content_indent {
                out.push(format!("{}{}", " ".repeat(content_indent), trimmed));
                continue;
            }
        }
        out.push(line.to_string());
    }
    out.join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clamps_over_indented_body_but_keeps_aligned_body() {
        assert_eq!(
            normalize_list_indent("1. 标题\n\n      这是正文\n"),
            "1. 标题\n\n   这是正文\n"
        );
        let aligned = "1. 标题\n\n   这是正文\n";
        assert_eq!(normalize_list_indent(aligned), aligned);
    }

    #[test]
    fn nested_markers_keep_indent_and_their_body_clamps_to_child_column() {
        let src = "1. 标题\n\n   - 子项\n   - 子项二\n";
        assert_eq!(normalize_list_indent(src), src);
        assert_eq!(
            normalize_list_indent("1. 标题\n\n   - 子项\n\n        子项续行\n"),
            "1. 标题\n\n   - 子项\n\n     子项续行\n"
        );
    }

    #[test]
    fn paragraphs_after_list_and_plain_text_are_untouched() {
        assert_eq!(
            normalize_list_indent("1. 标题\n\n   正文\n\n普通段落\n"),
            "1. 标题\n\n   正文\n\n普通段落\n"
        );
        assert_eq!(normalize_list_indent("第一段\n\n第二段\n"), "第一段\n\n第二段\n");
        assert_eq!(normalize_list_indent(""), "");
    }

    #[test]
    fn code_fences_are_untouched_and_task_list_content_column_is_six() {
        let src = "1. 标题\n\n   ```\n      代码缩进\n   ```\n";
        assert!(normalize_list_indent(src).contains("      代码缩进"));
        let task = "- [ ] 任务\n\n      续行\n";
        assert_eq!(normalize_list_indent(task), task);
        // Task content indent is 6: 8 spaces clamp down to 6, 7 spaces untouched.
        assert_eq!(
            normalize_list_indent("- [ ] 任务\n\n        续行\n"),
            "- [ ] 任务\n\n      续行\n"
        );
    }

    #[test]
    fn ordered_and_unordered_marker_widths_are_recognised() {
        assert_eq!(list_marker_width("- x"), Some(2));
        assert_eq!(list_marker_width("* x"), Some(2));
        assert_eq!(list_marker_width("+ x"), Some(2));
        assert_eq!(list_marker_width("- [ ] x"), Some(6));
        assert_eq!(list_marker_width("- [x] x"), Some(6));
        assert_eq!(list_marker_width("1. x"), Some(3));
        assert_eq!(list_marker_width("12) x"), Some(4));
        assert_eq!(list_marker_width("123. x"), Some(5));
        assert_eq!(list_marker_width("-x"), None);
        assert_eq!(list_marker_width("1.x"), None);
        assert_eq!(list_marker_width("1."), None);
        assert_eq!(list_marker_width("plain"), None);
        assert_eq!(list_marker_width(""), None);
        // Sibling ordered items replace the same level rather than nesting deeper.
        let mixed = "1. a\n2. b\n\n      正文\n";
        assert_eq!(normalize_list_indent(mixed), "1. a\n2. b\n\n   正文\n");
    }
}
