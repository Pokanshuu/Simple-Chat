//! Conversation title fallback / model-output cleanup (migrated from
//! data/ConversationTitle.kt).
//!
//! Rust owns the pure title rules that must stay identical between writing the
//! fallback title and deciding whether an AI title may overwrite it:
//! - `derived_title`: first line, trim, take 20 UTF-16 code units, blank → fallback;
//! - `clean_generated_title`: first line; strip one 标题：/标题:/Title:/title:
//!   prefix; trim paired quotes/book-title/bracket marks; trim trailing
//!   sentence punctuation; blank → None; hard-truncate to 20 units;
//! - `is_auto_title`: recognizes both localized fallbacks ("新对话", "New chat").
//! `titleSystemPrompt()` stays Kotlin (Android string resource).

pub const TITLE_MAX_CHARS: usize = 20;

pub(crate) fn take_utf16_units(text: &str, max_units: usize) -> String {
    let mut units: Vec<u16> = text.encode_utf16().take(max_units).collect();
    if units.last().is_some_and(|u| (0xD800..=0xDBFF).contains(u)) {
        units.pop();
    }
    String::from_utf16_lossy(&units)
}

fn first_line(raw: &str) -> &str {
    let mut end = raw.len();
    for (index, ch) in raw.char_indices() {
        if ch == '\n' || ch == '\r' {
            end = index;
            break;
        }
    }
    &raw[..end]
}

fn is_blank(text: &str) -> bool {
    text.trim().is_empty()
}

pub fn derived_title(first_user_message: &str, fallback: &str) -> String {
    let trimmed = first_line(first_user_message).trim();
    let taken = take_utf16_units(trimmed, TITLE_MAX_CHARS);
    if is_blank(&taken) { fallback.to_string() } else { taken }
}

const QUOTE_MARKS: &str = "\"'“”‘’《》〈〉「」『』【】()（）";
const TRAILING_PUNCTUATION: &str = "。.！!？?，,、；;：:~～";

pub fn clean_generated_title(raw: &str) -> Option<String> {
    let first = first_line(raw);
    let mut stripped = first.to_string();
    for prefix in ["标题：", "标题:", "Title:", "title:"] {
        if let Some(rest) = stripped.strip_prefix(prefix) {
            stripped = rest.to_string();
        }
    }
    let stripped = stripped
        .trim()
        .trim_matches(|c: char| QUOTE_MARKS.contains(c))
        .trim()
        .trim_end_matches(|c: char| TRAILING_PUNCTUATION.contains(c))
        .trim();
    if stripped.is_empty() {
        return None;
    }
    let taken = take_utf16_units(stripped, TITLE_MAX_CHARS);
    if is_blank(&taken) { None } else { Some(taken) }
}

pub fn is_auto_title(title: &str) -> bool {
    title == "新对话" || title == "New chat"
}

/// P2-10: normalize the user-editable fields persisted when creating a chat.
///
/// `title` is trimmed and falls back to the host-localized `default_title` when
/// blank; `system_prompt` is trimmed and blank becomes `None`. The default
/// title itself is stored verbatim (the host already localized it).
pub fn create_plan(
    title: &str,
    default_title: &str,
    system_prompt: Option<&str>,
) -> (String, Option<String>) {
    let trimmed_title = title.trim();
    let title = if trimmed_title.is_empty() {
        default_title.to_string()
    } else {
        trimmed_title.to_string()
    };
    let system_prompt = system_prompt
        .map(str::trim)
        .filter(|prompt| !prompt.is_empty())
        .map(ToOwned::to_owned);
    (title, system_prompt)
}

/// JSON wire form for `create_plan`: `{"title": "...", "systemPrompt": "..."|null}`.
pub fn create_plan_json(
    title: &str,
    default_title: &str,
    system_prompt: Option<&str>,
) -> String {
    let (title, system_prompt) = create_plan(title, default_title, system_prompt);
    serde_json::json!({"title": title, "systemPrompt": system_prompt}).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn derived_uses_first_line_trims_and_falls_back() {
        assert_eq!(derived_title("  帮我写一段开头  \n第二行不该出现", "新对话"), "帮我写一段开头");
        assert_eq!(derived_title("写一个关于灯塔的故事\n分五段", "新对话"), "写一个关于灯塔的故事");
        assert_eq!(derived_title("", "新对话"), "新对话");
        assert_eq!(derived_title("   \n  ", "新对话"), "新对话");
        assert_eq!(derived_title("a\r\nb", "新对话"), "a");
        let long = "一".repeat(50);
        assert_eq!(derived_title(&long, "新对话").chars().count(), TITLE_MAX_CHARS);
        let text = "写一个关于灯塔的故事\n分五段";
        assert_eq!(derived_title(text, "新对话"), derived_title(text, "新对话"));
    }

    #[test]
    fn clean_strips_prefix_quotes_and_punctuation() {
        assert_eq!(clean_generated_title("标题：灯塔与守夜人").as_deref(), Some("灯塔与守夜人"));
        assert_eq!(clean_generated_title("Title: The Lighthouse.").as_deref(), Some("The Lighthouse"));
        assert_eq!(clean_generated_title("《灯塔与守夜人》").as_deref(), Some("灯塔与守夜人"));
        assert_eq!(clean_generated_title("\"灯塔与守夜人\"").as_deref(), Some("灯塔与守夜人"));
        // Same as Kotlin: quote trim happens before trailing-punctuation trim, so a
        // trailing quote followed by a full stop is not removed by the quote pass.
        assert_eq!(clean_generated_title("\"灯塔与守夜人\"。").as_deref(), Some("灯塔与守夜人\""));
        assert_eq!(clean_generated_title("「灯塔与守夜人」").as_deref(), Some("灯塔与守夜人"));
        assert_eq!(clean_generated_title("灯塔与守夜人！").as_deref(), Some("灯塔与守夜人"));
        assert_eq!(clean_generated_title("  （灯塔与守夜人）  ").as_deref(), Some("灯塔与守夜人"));
        // Only the first line; nothing usable → None.
        assert_eq!(clean_generated_title("灯塔\n第二行").as_deref(), Some("灯塔"));
        assert_eq!(clean_generated_title("《》"), None);
        assert_eq!(clean_generated_title("   "), None);
        assert_eq!(clean_generated_title("“。”"), None);
    }

    #[test]
    fn clean_truncates_overlong_model_output_and_auto_titles_are_cross_language() {
        let long = format!("标题：{}", "灯".repeat(40));
        let cleaned = clean_generated_title(&long).unwrap();
        assert_eq!(cleaned.chars().count(), TITLE_MAX_CHARS);
        assert!(is_auto_title("新对话"));
        assert!(is_auto_title("New chat"));
        assert!(!is_auto_title("灯塔与守夜人"));
        assert!(!is_auto_title("new chat"));
    }

    #[test]
    fn create_plan_trims_title_and_system_prompt_and_uses_localized_default() {
        assert_eq!(
            create_plan("  新会话  ", "新对话", Some("  你是助手  ")),
            ("新会话".to_string(), Some("你是助手".to_string()))
        );
        assert_eq!(
            create_plan("   ", "New chat", Some("   ")),
            ("New chat".to_string(), None)
        );
        assert_eq!(
            create_plan("", "新对话", None),
            ("新对话".to_string(), None)
        );
        // The host-localized default is stored as supplied (not trimmed again).
        assert_eq!(
            create_plan("\t", "  Default title  ", Some("\n")),
            ("  Default title  ".to_string(), None)
        );
        assert_eq!(
            create_plan("\n标题\n", "新对话", Some("  line1\nline2  ")),
            ("标题".to_string(), Some("line1\nline2".to_string()))
        );
    }
}
