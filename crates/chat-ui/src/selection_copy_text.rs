//! Selection copy-text formatting migrated from SelectionCopyText.kt.
//!
//! Kotlin still runs `normalizeHtml` first (HTML→Markdown stays Kotlin), then
//! Rust owns the readable-plain-text pass:
//! - fenced code lines trimmed / content preserved verbatim;
//! - bullets (`-+*•`) become `· ` with two spaces per two indent spaces;
//! - ordered items become `N. text` keeping the original digits at the same
//!   indent depth; headings drop up to three leading spaces + 1..6 `#` + space;
//! - HTML tag remnants removed; images → alt, links → text; backtick/strike/
//!   bold/italic markers removed pairwise;
//! - blank lines collapse to a single separator; a list gets one blank line
//!   before it when following non-list text; result trimmed.
//!
//! JNI passes the already-normalized Markdown; `SelectionCopyTextTest` still
//! exercises `selectionCopyText` end-to-end.

fn is_ws(c: char) -> bool {
    c.is_whitespace()
}

fn byte_after_chars(s: &str, count: usize) -> usize {
    s.char_indices().nth(count).map(|(i, _)| i).unwrap_or(s.len())
}

fn split_lines(markdown: &str) -> Vec<&str> {
    markdown.split('\n').map(|line| line.strip_suffix('\r').unwrap_or(line)).collect()
}

fn parse_bullet(line: &str) -> Option<(usize, &str)> {
    let indent = line.chars().take_while(|c| is_ws(*c)).count();
    let rest = &line[byte_after_chars(line, indent)..];
    let mut chars = rest.chars();
    let first = chars.next()?;
    if !matches!(first, '-' | '+' | '*' | '•') {
        return None;
    }
    let after = chars.as_str();
    let ws = after.chars().take_while(|c| is_ws(*c)).count();
    if ws == 0 {
        return None;
    }
    Some((indent, &after[byte_after_chars(after, ws)..]))
}

fn parse_ordered(line: &str) -> Option<(usize, &str, &str)> {
    let indent = line.chars().take_while(|c| is_ws(*c)).count();
    let rest = &line[byte_after_chars(line, indent)..];
    let digits = rest.bytes().take_while(|b| b.is_ascii_digit()).count();
    if digits == 0 {
        return None;
    }
    let after_digits = &rest[digits..];
    let mut chars = after_digits.chars();
    let delimiter = chars.next()?;
    if delimiter != '.' && delimiter != ')' {
        return None;
    }
    let after_delim = chars.as_str();
    let ws = after_delim.chars().take_while(|c| is_ws(*c)).count();
    if ws == 0 {
        return None;
    }
    Some((indent, &rest[..digits], &after_delim[byte_after_chars(after_delim, ws)..]))
}

fn strip_heading(line: &str) -> String {
    let indent = line.chars().take_while(|c| is_ws(*c)).count();
    if indent > 3 {
        return line.to_string();
    }
    let rest = &line[byte_after_chars(line, indent)..];
    let hashes = rest.bytes().take_while(|b| *b == b'#').count();
    if hashes == 0 || hashes > 6 {
        return line.to_string();
    }
    let after_hashes = &rest[hashes..];
    let ws = after_hashes.chars().take_while(|c| is_ws(*c)).count();
    if ws == 0 {
        return line.to_string();
    }
    after_hashes[byte_after_chars(after_hashes, ws)..].to_string()
}

fn strip_html_tags(input: &str) -> String {
    let chars: Vec<char> = input.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '<' {
            if let Some(rel) = chars[i + 1..].iter().position(|c| *c == '>') {
                i = i + 1 + rel + 1;
                continue;
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

fn replace_images(input: &str) -> String {
    let chars: Vec<char> = input.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '!' && chars.get(i + 1) == Some(&'[') {
            let alt_start = i + 2;
            if let Some(alt_rel) = chars[alt_start..].iter().position(|c| *c == ']') {
                let alt_end = alt_start + alt_rel;
                if chars.get(alt_end + 1) == Some(&'(') {
                    if let Some(url_rel) = chars[alt_end + 2..].iter().position(|c| *c == ')') {
                        let end = alt_end + 2 + url_rel + 1;
                        out.extend(&chars[alt_start..alt_end]);
                        i = end;
                        continue;
                    }
                }
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

fn replace_links(input: &str) -> String {
    let chars: Vec<char> = input.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '[' {
            let text_start = i + 1;
            if let Some(text_rel) = chars[text_start..].iter().position(|c| *c == ']') {
                let text_end = text_start + text_rel;
                if text_end > text_start && chars.get(text_end + 1) == Some(&'(') {
                    if let Some(url_rel) = chars[text_end + 2..].iter().position(|c| *c == ')') {
                        let end = text_end + 2 + url_rel + 1;
                        out.extend(&chars[text_start..text_end]);
                        i = end;
                        continue;
                    }
                }
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

fn find_needle(chars: &[char], from: usize, needle: &[char]) -> Option<usize> {
    if needle.is_empty() || from + needle.len() > chars.len() {
        return None;
    }
    (from..=chars.len() - needle.len()).find(|start| chars[*start..*start + needle.len()] == *needle)
}

fn replace_emphasis(input: &str) -> String {
    let chars: Vec<char> = input.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        let opener: Option<Vec<char>> = match c {
            '`' => {
                let run = chars[i..].iter().take_while(|x| **x == '`').count();
                Some(vec!['`'; run.min(3)])
            }
            '*' => {
                let run = chars[i..].iter().take_while(|x| **x == '*').count();
                Some(vec!['*'; run.min(2)])
            }
            '_' => {
                let run = chars[i..].iter().take_while(|x| **x == '_').count();
                Some(vec!['_'; run.min(2)])
            }
            '~' if chars.get(i + 1) == Some(&'~') => Some(vec!['~', '~']),
            _ => None,
        };
        if let Some(opener) = opener {
            let content_start = i + opener.len();
            if let Some(close) = find_needle(&chars, content_start, &opener) {
                out.extend(&chars[content_start..close]);
                i = close + opener.len();
                continue;
            }
        }
        out.push(c);
        i += 1;
    }
    out
}

fn clean_inline(line: &str) -> String {
    let without_tags = strip_html_tags(line);
    let without_images = replace_images(&without_tags);
    let without_links = replace_links(&without_images);
    replace_emphasis(&without_links)
}

pub fn selection_copy_text(normalized_markdown: &str) -> String {
    let mut output: Vec<String> = Vec::new();
    let mut fenced = false;
    let mut previous_was_list = false;
    for raw_line in split_lines(normalized_markdown) {
        let line = raw_line;
        let trimmed_start = line.trim_start();
        if trimmed_start.starts_with("```") || trimmed_start.starts_with("~~~") {
            fenced = !fenced;
            output.push(line.trim().to_string());
            previous_was_list = false;
            continue;
        }
        if fenced {
            output.push(line.to_string());
            continue;
        }
        let bullet = parse_bullet(line);
        let ordered = parse_ordered(line);
        let text = if let Some((indent, content)) = bullet {
            format!("{}· {}", "  ".repeat(indent / 2), content)
        } else if let Some((indent, digits, content)) = ordered {
            format!("{}{}. {}", "  ".repeat(indent / 2), digits, content)
        } else {
            strip_heading(line)
        };
        let text = clean_inline(&text);
        if text.trim().is_empty() {
            if output.last().is_some_and(|last| !last.is_empty()) {
                output.push(String::new());
            }
            previous_was_list = false;
        } else {
            let is_list = bullet.is_some() || ordered.is_some();
            if !previous_was_list && is_list && output.last().is_some_and(|last| !last.is_empty()) {
                output.push(String::new());
            }
            output.push(text);
            previous_was_list = is_list;
        }
    }
    output.join("\n").trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn paragraphs_and_lists_keep_readable_spacing_and_depth() {
        let source = "Intro\n\n- First\n  - Nested\n\n**End**";
        assert_eq!(
            selection_copy_text(source),
            "Intro\n\n· First\n  · Nested\n\nEnd"
        );
    }

    #[test]
    fn html_remnants_links_images_emphasis_and_headings_are_cleaned() {
        assert_eq!(
            selection_copy_text("<p>Hello <b>world</b></p>"),
            "Hello world"
        );
        assert_eq!(
            selection_copy_text("## Title\n\n- [link](https://x)\n- ![alt](img.png) and ~~old~~ `code`"),
            "Title\n\n· link\n· alt and old code"
        );
        assert_eq!(
            selection_copy_text("1. one\n2) two\n\n  1. nested"),
            "1. one\n2. two\n\n  1. nested"
        );
    }

    #[test]
    fn fenced_code_is_preserved_and_bullets_can_follow_paragraphs() {
        let source = "Intro\n```kotlin\nval a = 1  \n\n**keep**\n```\nafter\n- item";
        assert_eq!(
            selection_copy_text(source),
            "Intro\n```kotlin\nval a = 1  \n\n**keep**\n```\nafter\n\n· item"
        );
        assert_eq!(selection_copy_text("   \n\n  "), "");
    }
}
