//! Message-index / outline derivation (P2-2, moved from Kotlin).
//!
//! Pure, total rules shared by Android and iOS:
//! - only the exact role `"USER"` opens a chapter;
//! - `deletedNavigation` rows are hidden: a hidden user row ends the preceding
//!   chapter (so later stars/replies never attach to an unrelated question) but
//!   is not a jump target itself; hidden non-headings never attribute stars;
//! - a favorite on a non-heading row marks the nearest active (visible) chapter;
//! - preview: body window = first 240 UTF-16 code units of `content`, trimmed
//!   with Kotlin's exact whitespace set, then lossy UTF-16 conversion (a cut
//!   inside a surrogate pair becomes U+FFFD); empty body falls back to the
//!   attachment placeholder — single image, single file name, or count — using
//!   literal, non-recursive substitution of the host-localized templates;
//! - every output entry keeps the input message index; duplicate ids are kept
//!   as separate entries and favorite ids are membership only.
//!
//! Host-localized labels are inputs; this module never formats localized text.

use std::collections::HashSet;

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::Value;

/// Maximum number of UTF-16 code units of `content` inspected for a preview.
pub const PREVIEW_SOURCE_UNITS: usize = 240;
/// Reserved placeholder in the localized `attachments` label template.
pub const COUNT_PLACEHOLDER: &str = "{count}";
/// Reserved placeholder in the localized `file` label template.
pub const NAME_PLACEHOLDER: &str = "{name}";

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct AttachmentInput {
    is_image: bool,
    name: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct MessageInput {
    id: String,
    role: String,
    content: String,
    deleted_navigation: bool,
    attachments: Vec<AttachmentInput>,
}

#[derive(Debug, Deserialize)]
struct LabelsInput {
    empty: String,
    attachments: String,
    image: String,
    file: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct EntriesRequest {
    messages: Vec<MessageInput>,
    favorite_ids: Vec<String>,
    labels: LabelsInput,
}

#[derive(Debug, Serialize)]
struct Entry {
    id: String,
    index: usize,
    preview: String,
    favorited: bool,
}

#[derive(Debug, Serialize)]
struct EntriesResponse {
    entries: Vec<Entry>,
}

/// One outline row: `heading` = exact `"USER"` role, `hidden` =
/// `deletedNavigation`, `starred` = id present in `favoriteIds`.
#[derive(Debug, Clone, Copy, Deserialize)]
pub struct OutlineRow {
    pub heading: bool,
    pub hidden: bool,
    pub starred: bool,
}

/// One visible jump target. `index` is the row's index in the input messages.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct OutlineSection {
    pub index: usize,
    pub starred: bool,
}

fn parse_object_request<T: DeserializeOwned>(request_json: &str) -> Option<T> {
    let value: Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    serde_json::from_value(value).ok()
}

/// Kotlin `String.trim()` whitespace set (`Char.isWhitespace` on JVM):
/// U+0009..000D, U+001C..001F, U+0020, U+00A0, U+1680, U+2000..200A,
/// U+2028, U+2029, U+202F, U+205F, U+3000. Deliberately excludes U+0085
/// (NEL), U+180E, U+200B, U+2060 and U+FEFF, which Kotlin does not trim.
fn is_kotlin_whitespace(unit: u16) -> bool {
    matches!(
        unit,
        0x0009..=0x000D
            | 0x001C..=0x001F
            | 0x0020
            | 0x00A0
            | 0x1680
            | 0x2000..=0x200A
            | 0x2028
            | 0x2029
            | 0x202F
            | 0x205F
            | 0x3000
    )
}

/// Lossy UTF-16 → UTF-8: valid surrogate pairs become one scalar; lone
/// surrogates become U+FFFD. Mirrors the old Rust `String::from_utf16_lossy`
/// bridge boundary.
fn lossy_utf16(units: &[u16]) -> String {
    let mut out = String::with_capacity(units.len());
    let mut index = 0usize;
    while index < units.len() {
        let unit = units[index];
        if (0xD800..=0xDBFF).contains(&unit) {
            if index + 1 < units.len() && (0xDC00..=0xDFFF).contains(&units[index + 1]) {
                let code = 0x1_0000
                    + (((unit as u32 - 0xD800) << 10) | (units[index + 1] as u32 - 0xDC00));
                out.push(char::from_u32(code).unwrap_or('\u{FFFD}'));
                index += 2;
                continue;
            }
            out.push('\u{FFFD}');
        } else if (0xDC00..=0xDFFF).contains(&unit) {
            out.push('\u{FFFD}');
        } else {
            out.push(char::from_u32(unit as u32).unwrap_or('\u{FFFD}'));
        }
        index += 1;
    }
    out
}

/// `content.take(240)` in UTF-16 units → Kotlin `trim()` → lossy UTF-16.
pub fn preview_body(content: &str) -> String {
    let units: Vec<u16> = content.encode_utf16().take(PREVIEW_SOURCE_UNITS).collect();
    let mut start = 0usize;
    let mut end = units.len();
    while start < end && is_kotlin_whitespace(units[start]) {
        start += 1;
    }
    while end > start && is_kotlin_whitespace(units[end - 1]) {
        end -= 1;
    }
    lossy_utf16(&units[start..end])
}

fn placeholder_fill(template: &str, placeholder: &str, value: &str) -> String {
    template.replace(placeholder, value)
}

fn preview(message: &MessageInput, labels: &LabelsInput) -> String {
    let body = preview_body(&message.content);
    if !body.is_empty() {
        return body;
    }
    match message.attachments.as_slice() {
        [] => labels.empty.clone(),
        [attachment] if attachment.is_image => labels.image.clone(),
        [attachment] => placeholder_fill(&labels.file, NAME_PLACEHOLDER, &attachment.name),
        attachments => placeholder_fill(
            &labels.attachments,
            COUNT_PLACEHOLDER,
            &attachments.len().to_string(),
        ),
    }
}

/// Project outline rows into visible jump targets: a visible heading starts a
/// section; a non-hidden starred non-heading row marks the current section
/// starred; a hidden heading ends the current section without becoming a
/// target.
pub fn outline_sections(rows: &[OutlineRow]) -> Vec<OutlineSection> {
    let mut result = Vec::new();
    let mut active = false;
    for (index, row) in rows.iter().enumerate() {
        if row.heading {
            active = !row.hidden;
            if active {
                result.push(OutlineSection {
                    index,
                    starred: row.starred,
                });
            }
        } else if active && row.starred && !row.hidden {
            if let Some(last) = result.last_mut() {
                if !last.starred {
                    last.starred = true;
                }
            }
        }
    }
    result
}

/// Derive the message-index entries for one request JSON.
///
/// Request (camelCase): `{messages:[{id, role, content, deletedNavigation,
/// attachments:[{isImage,name}]}], favoriteIds:[...], labels:{empty,
/// attachments, image, file}}`.
/// Response: `{entries:[{id,index,preview,favorited}]}`.
///
/// Unknown fields are ignored; missing required fields, wrong JSON types
/// (including quoted numbers/booleans) and non-object roots return `None`.
pub fn entries_response(request_json: &str) -> Option<String> {
    let request: EntriesRequest = parse_object_request(request_json)?;
    let favorites: HashSet<&str> = request.favorite_ids.iter().map(String::as_str).collect();
    let rows: Vec<OutlineRow> = request
        .messages
        .iter()
        .map(|message| OutlineRow {
            heading: message.role == "USER",
            hidden: message.deleted_navigation,
            starred: favorites.contains(message.id.as_str()),
        })
        .collect();
    let entries = outline_sections(&rows)
        .into_iter()
        .map(|section| {
            let message = &request.messages[section.index];
            Entry {
                id: message.id.clone(),
                index: section.index,
                preview: preview(message, &request.labels),
                favorited: section.starred,
            }
        })
        .collect();
    serde_json::to_string(&EntriesResponse { entries }).ok()
}

/// Project outline rows (JSON array `[{heading, hidden, starred}]`) into
/// `[{index, starred}]`. Invalid JSON / wrong shapes return `None`.
pub fn outline_response(rows_json: &str) -> Option<String> {
    let value: Value = serde_json::from_str(rows_json).ok()?;
    if !value.is_array() {
        return None;
    }
    let rows: Vec<OutlineRow> = serde_json::from_value(value).ok()?;
    serde_json::to_string(&outline_sections(&rows)).ok()
}

#[cfg(test)]
#[path = "message_index_tests.rs"]
mod tests;
