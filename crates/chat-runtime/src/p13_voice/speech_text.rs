//! Markdown -> speakable plain text cleanup (migrated from SpeechOutput.kt).
//!
//! Moved out of Kotlin: `prepareForSpeech` strips fenced code blocks, table
//! rows, horizontal rules, headings/quotes/list markers, images, link syntax
//! (keeping link text), inline-code backticks and emphasis markers, then
//! collapses 3+ newlines to a paragraph break and trims.
//! Kotlin keeps only the JNI wrapper and audio playback.
//!
//! The original Kotlin regexes are reimplemented with small hand-written
//! scanners so this module needs no regex dependency; behavior is covered by
//! the existing `SpeechTextTest` cases through UniFFI (`speechPrepareForSpeech`).

fn is_blank(text: &str) -> bool {
    text.chars().all(|c| c.is_whitespace())
}

fn strip_prefix_limited(line: &str, max_spaces: usize) -> (&str, usize) {
    let mut removed = 0;
    let mut chars = line.char_indices();
    let mut seen = 0;
    for (idx, c) in chars.by_ref() {
        if c == ' ' && seen < max_spaces {
            seen += 1;
        } else {
            removed = idx;
            break;
        }
    }
    if removed == 0 && line.chars().take(max_spaces).all(|c| c == ' ') {
        removed = line.len();
    }
    (&line[removed..], removed)
}

fn strip_heading(text: &str) -> String {
    let (rest, _) = strip_prefix_limited(text, 3);
    let hashes = rest.chars().take_while(|c| *c == '#').count();
    if (1..=6).contains(&hashes) {
        return rest[hashes..].trim_start_matches([' ', '\t']).to_string();
    }
    text.to_string()
}

fn strip_quote(text: &str) -> String {
    let (rest, _) = strip_prefix_limited(text, 3);
    if let Some(after) = rest.strip_prefix('>') {
        return after.strip_prefix(' ').unwrap_or(after).to_string();
    }
    text.to_string()
}

fn strip_list(text: &str) -> String {
    let (rest, _) = strip_prefix_limited(text, 3);
    let mut chars = rest.chars().peekable();
    match chars.peek().copied() {
        Some('-') | Some('*') | Some('+') => {
            let after = &rest[1..];
            let spaces = after.chars().take_while(|c| c.is_whitespace()).count();
            if spaces > 0 {
                return after[spaces..].to_string();
            }
        }
        Some(c) if c.is_ascii_digit() => {
            let digits = rest.chars().take_while(|c| c.is_ascii_digit()).count();
            let after = &rest[digits..];
            if after.starts_with('.') || after.starts_with(')') {
                let tail = &after[1..];
                let spaces = tail.chars().take_while(|c| c.is_whitespace()).count();
                if spaces > 0 {
                    return tail[spaces..].to_string();
                }
            }
        }
        _ => {}
    }
    text.to_string()
}

fn remove_images(text: &str) -> String {
    let mut out = String::new();
    let mut rest = text;
    while let Some(pos) = rest.find("![") {
        out.push_str(&rest[..pos]);
        let after = &rest[pos + 2..];
        if let Some(close) = after.find(']') {
            let tail = &after[close + 1..];
            if let Some(paren) = tail.strip_prefix('(') {
                if let Some(end) = paren.find(')') {
                    rest = &paren[end + 1..];
                    continue;
                }
            }
        }
        out.push_str("![");
        rest = after;
    }
    out.push_str(rest);
    out
}

fn unwrap_links(text: &str) -> String {
    let mut out = String::new();
    let mut rest = text;
    while let Some(pos) = rest.find('[') {
        out.push_str(&rest[..pos]);
        let after = &rest[pos + 1..];
        if let Some(close) = after.find(']') {
            let tail = &after[close + 1..];
            if let Some(paren) = tail.strip_prefix('(') {
                if let Some(end) = paren.find(')') {
                    out.push_str(&after[..close]);
                    rest = &paren[end + 1..];
                    continue;
                }
            }
        }
        out.push('[');
        rest = after;
    }
    out.push_str(rest);
    out
}

fn unwrap_inline_code(text: &str) -> String {
    let mut out = String::new();
    let mut rest = text;
    loop {
        let Some(pos) = rest.find('`') else {
            out.push_str(rest);
            break;
        };
        out.push_str(&rest[..pos]);
        let after_ticks = rest[pos..].trim_start_matches('`');
        let run = rest.len() - pos - after_ticks.len();
        let _ = run;
        if let Some(close) = after_ticks.find('`') {
            out.push_str(&after_ticks[..close]);
            rest = after_ticks[close..].trim_start_matches('`');
        } else {
            out.push_str(&rest[pos..]);
            break;
        }
    }
    out
}

fn unwrap_delimited(text: &str, delim: char, max_run: usize) -> String {
    let mut out = String::new();
    let mut rest = text;
    while !rest.is_empty() {
        let Some(pos) = rest.find(delim) else {
            out.push_str(rest);
            break;
        };
        out.push_str(&rest[..pos]);
        let after = &rest[pos..];
        let run = after.chars().take_while(|c| *c == delim).count();
        if run > max_run {
            out.push_str(&after[..run]);
            rest = &after[run..];
            continue;
        }
        let inner_start = &after[run..];
        let mut close_found = None;
        for (idx, c) in inner_start.char_indices() {
            if c == delim {
                let close_run = inner_start[idx..].chars().take_while(|x| *x == delim).count();
                if close_run <= max_run && idx > 0 {
                    close_found = Some((idx, close_run));
                    break;
                }
            }
        }
        match close_found {
            Some((idx, close_run)) => {
                out.push_str(&inner_start[..idx]);
                rest = &inner_start[idx + close_run..];
            }
            None => {
                out.push_str(&after[..run]);
                rest = inner_start;
            }
        }
    }
    out
}

pub fn prepare_for_speech(markdown: &str) -> String {
    if is_blank(markdown) {
        return String::new();
    }
    let mut out = String::new();
    let mut in_fence = false;
    for line in markdown.lines() {
        let trimmed = line.trim_start();
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            in_fence = !in_fence;
            continue;
        }
        if in_fence {
            continue;
        }
        if trimmed.starts_with('|') {
            continue;
        }
        let rule = trimmed.trim_end();
        let is_rule = {
            let chars: Vec<char> = rule.chars().collect();
            if chars.len() >= 3 && matches!(chars[0], '-' | '*' | '_') && chars[0..].iter().all(|c| *c == chars[0] || c.is_whitespace()) {
                let marks = chars.iter().filter(|c| **c == chars[0]).count();
                marks >= 3 && chars[0..].iter().all(|c| *c == chars[0] || c.is_whitespace())
            } else {
                false
            }
        };
        if is_rule {
            continue;
        }
        let mut text = strip_heading(line);
        text = strip_quote(&text);
        text = strip_list(&text);
        text = remove_images(&text);
        text = unwrap_links(&text);
        text = unwrap_inline_code(&text);
        text = unwrap_delimited(&text, '*', 3);
        text = unwrap_delimited(&text, '_', 3);
        text = unwrap_delimited(&text, '~', 2);
        out.push_str(text.trim_end());
        out.push('\n');
    }
    let mut collapsed = String::with_capacity(out.len());
    let mut newlines = 0usize;
    for c in out.chars() {
        if c == '\n' {
            newlines += 1;
            if newlines <= 2 {
                collapsed.push(c);
            }
        } else {
            newlines = 0;
            collapsed.push(c);
        }
    }
    collapsed.trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fenced_code_and_inline_code() {
        let text = prepare_for_speech("先看：\n\n```kotlin\nfun main() {}\n```\n\n就是这样。");
        assert!(!text.contains("fun main"));
        assert!(!text.contains("```"));
        assert!(text.contains("就是这样"));
        assert_eq!(prepare_for_speech("用 `remember` 就够了"), "用 remember 就够了");
    }

    #[test]
    fn links_images_and_markers() {
        assert_eq!(prepare_for_speech("见 [官方文档](https://example.com) 第二节"), "见 官方文档 第二节");
        assert_eq!(prepare_for_speech("看图 ![截图](https://example.com/a.png)"), "看图");
        assert_eq!(prepare_for_speech("## 第一章\n- 第一条\n- 第二条"), "第一章\n第一条\n第二条");
        assert_eq!(prepare_for_speech("> 引用的话\n1. 第一点"), "引用的话\n第一点");
        assert_eq!(prepare_for_speech("**很重要**的一点"), "很重要的一点");
        assert_eq!(prepare_for_speech("*斜体文字*"), "斜体文字");
        assert_eq!(prepare_for_speech("~~划掉~~"), "划掉");
    }

    #[test]
    fn tables_rules_blank_collapse_and_plain() {
        let text = prepare_for_speech("对照如下：\n\n| 项 | 值 |\n|---|---|\n| 甲 | 1 |\n\n完毕。");
        assert!(!text.contains('|'));
        assert!(text.contains("对照如下"));
        assert!(text.contains("完毕"));
        assert_eq!(prepare_for_speech("上\n\n---\n\n下"), "上\n\n下");
        assert_eq!(prepare_for_speech("雨是从傍晚开始下的。"), "雨是从傍晚开始下的。");
        assert_eq!(prepare_for_speech(""), "");
        assert_eq!(prepare_for_speech("   \n\n  "), "");
        assert_eq!(prepare_for_speech("甲\n\n\n\n\n乙"), "甲\n\n乙");
    }
}
