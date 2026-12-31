//! DeepSeek share link recognition and preview text rules (P0-3).

use url::Url;

use super::push_limited_utf16;
use super::SHARE_EXCERPT_CHARS;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ShareError {
    Parse(String),
    Unavailable,
    NoText,
}

/// `DeepSeekShare.idFromLink`: only `https://chat.deepseek.com/share/<id>`
/// (default port 443, no credentials, optional trailing slash, query/fragment
/// ignored; the id must be 1–128 ASCII letters/digits/underscore/hyphen).
///
/// OkHttp's `HttpUrl` returns percent-decoded path segments, so we decode each
/// segment before matching as well (e.g. `%2F` becomes `/` and is rejected,
/// while `%45xample` is accepted as `Example`).
pub fn share_id_from_link(text: &str) -> Option<String> {
    let url = Url::parse(text.trim()).ok()?;
    if url.scheme() != "https" || url.host_str() != Some("chat.deepseek.com") {
        return None;
    }
    if url.port_or_known_default() != Some(443) {
        return None;
    }
    if !url.username().is_empty() || url.password().is_some_and(|value| !value.is_empty()) {
        return None;
    }
    let segments: Vec<String> = url
        .path_segments()?
        .map(|segment| {
            percent_encoding::percent_decode_str(segment)
                .decode_utf8_lossy()
                .into_owned()
        })
        .collect();
    let mut parts = segments.as_slice();
    while matches!(parts.last(), Some(last) if last.is_empty()) {
        parts = &parts[..parts.len() - 1];
    }
    if parts.len() != 2 || parts[0] != "share" {
        return None;
    }
    let id = &parts[1];
    if id.is_empty()
        || id.len() > 128
        || !id
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-')
    {
        return None;
    }
    Some(id.clone())
}

/// Kotlin `lineSequence().firstOrNull()`: split on `\r\n`, `\n` or `\r`.
fn first_line(text: &str) -> Option<&str> {
    if text.is_empty() {
        return None;
    }
    let bytes = text.as_bytes();
    let mut index = 0usize;
    while index < bytes.len() {
        match bytes[index] {
            b'\r' => return Some(&text[..index]),
            b'\n' => return Some(&text[..index]),
            _ => index += 1,
        }
    }
    Some(text)
}

/// Preview title fallback: payload title if non-blank and not the generic
/// "Shared Conversation"; else the first non-blank line of the first user
/// prompt; else the host's localized fallback title.
pub(crate) fn resolve_share_title(
    payload_title: Option<&str>,
    first_prompt: &str,
    fallback_title: &str,
) -> String {
    if let Some(title) = payload_title {
        if !title.trim().is_empty() && !title.eq_ignore_ascii_case("Shared Conversation") {
            return title.to_string();
        }
    }
    if let Some(line) = first_line(first_prompt) {
        if !line.trim().is_empty() {
            return line.to_string();
        }
    }
    fallback_title.to_string()
}

/// First non-blank excerpt: trim then at most 160 UTF-16 code units.
pub(crate) fn excerpt_of(message: Option<&str>) -> String {
    let trimmed = message.unwrap_or("").trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let mut out = String::new();
    push_limited_utf16(&mut out, trimmed, SHARE_EXCERPT_CHARS);
    out
}

/// First non-blank user prompt (used for title fallback): trimmed full head
/// captured by the scanner.
pub(crate) fn first_user_prompt(prompts: &[(Option<String>, Option<String>)]) -> String {
    for (role, head) in prompts {
        if role.as_deref() == Some("USER") {
            let candidate = head.as_deref().unwrap_or("").trim();
            if !candidate.is_empty() {
                return candidate.to_string();
            }
        }
    }
    String::new()
}
