//! P1-6 export formats: whole-conversation Markdown manuscripts and the
//! DeepSeek-compatible v3 archive writer rules.
//!
//! Two independent formats live here; the host (Kotlin/Swift) still owns all
//! IO, database reads and localization resources, and passes localized
//! templates / already formatted timestamps in:
//!
//! ## A. Markdown manuscript (`exportConversationMarkdown` / archive `documents`)
//!
//! Old Kotlin `ChatRepositoryExport.writeConversationMarkdown` built:
//!
//! ```text
//! # <title>
//!
//! > <model-or-unknown> · <export_meta(count, exportedAt)>
//! > <scope_note>
//! \n---\n\n**<role>**\n\n<trimmed content, if non-blank>
//! [\n**<attachment label>**\n\n```\n<data.trimEnd()>\n```\n | \n> <image label>\n]*
//! ...
//! \n---\n
//! ```
//!
//! Every line ending is `\n`. The host calls three pure functions while
//! streaming messages one at a time — `markdown_header`, `markdown_message`
//! (once per visible-path message) and `markdown_footer` — so a large
//! conversation is never materialized as one giant string. Templates are
//! passed raw by the host (`%1$s` / `%2$d` / `%@` positional placeholders, or
//! bare `%s` / `%d`; `%%` is a literal percent) and formatted here with the
//! values the format supplies, so the localized wording stays in resources
//! while argument order and the surrounding layout are shared.
//!
//! Kotlin whitespace semantics are reproduced exactly for `isBlank`, `trim`
//! and `trimEnd`: Java's `Character.isWhitespace || Character.isSpaceChar`
//! differs from Rust's `char::is_whitespace` for U+001C..U+001F (Kotlin trims
//! them, Rust does not) and U+0085 (Rust treats it as whitespace, Kotlin does
//! not).
//!
//! ## B. DeepSeek-compatible v3 export (`DeepSeekArchive.writeTo`)
//!
//! The official-looking archive layout is written by the host as a ZIP in this
//! exact entry order:
//!
//! 1. `manifest.json` — `{"export_format_version":3}` (`deepseek_manifest_plan`)
//! 2. one `chat_sessions/<sessionId>.json` per conversation, where
//!    `sessionId = UUID.nameUUIDFromBytes(header.id)` (MD5 name UUID v3) and
//!    the file is `headerPrefix + messagesOpen + msgs.join(",") + entryClose`
//!    (`deepseek_session_plan` gives the prefix/suffix and numbered nodes;
//!    `deepseek_message_plan` gives each message JSON and its image refs)
//! 3. `chat_session_index.json` — `[indexEntry, ...]` (`deepseek_index_plan`)
//! 4. image bytes, grouped by message id in first-seen order
//!
//! The host streams: it reads only the light message tree up front, then reads
//! one message at a time as the numbered nodes are walked (messages with an
//! `original` id), and re-reads a message only when its inline images are
//! copied into the archive. Image file ids, sanitized file names, export
//! paths, byte sizes, ISO instants, status mapping, ordered answer fragments
//! and tool/search/read-link fragments all follow the old Kotlin writer
//! (`DeepSeekArchive.kt`) byte for byte; the golden test below locks the
//! session/index/manifest output of the historical fixture.
//!
//! Branch rules: the tree is walked parent-first (children in input order,
//! stack order preserved) and a compatibility bridge node is inserted whenever
//! a message has the same role as its numbered parent, or when an `assistant`
//! message is a root — so the official viewer always sees alternating roles.
//! `current_message_id` follows `active` children from the virtual root and
//! falls back to the last numbered node (or 0 for an empty tree). Trashed /
//! tombstoned messages stay in the tree; the host reads them as empty
//! structure messages just like `readMessageForExport` already did.

use std::collections::{HashMap, VecDeque};

use chrono::{DateTime, SecondsFormat, Utc};
use icu_normalizer::ComposingNormalizerBorrowed;
use serde::{Deserialize, Serialize};

use crate::p13_content::chatbox_backup::uuid_v3_name;

// ═══════════════════════════════════════════════════════════════════════════
// A. Markdown manuscript
// ═══════════════════════════════════════════════════════════════════════════

/// Localized labels / templates supplied by the host as raw resource strings.
/// All seven are required on both requests (the host has one DTO for both).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MarkdownLabels {
    /// `export_unknown_model` (used when the conversation's model is blank).
    pub unknown_model: String,
    /// `export_meta`: `%1$d` = message count, `%2$s` = formatted export time.
    pub meta_template: String,
    /// `export_scope_note`.
    pub scope_note: String,
    /// `export_role_me` (role `USER`).
    pub role_me: String,
    /// `export_role_ai` (any other role).
    pub role_ai: String,
    /// `export_image_attachment`: `%1$s` name, `%2$d` width, `%3$d` height.
    pub image_template: String,
    /// `export_attachment`: `%1$s` name.
    pub attachment_template: String,
}

/// Header request: host passes the conversation's title/model, the visible-path
/// message count and the already formatted export time (`yyyy-MM-dd HH:mm` in
/// the host's locale/timezone).
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MarkdownHeaderRequest {
    pub title: String,
    pub model: String,
    pub message_count: i64,
    pub exported_at: String,
    pub labels: MarkdownLabels,
}

/// One attachment of the message projected for Markdown rendering. Only the
/// fields the manuscript shows cross the bridge; image payloads are irrelevant
/// (the placeholder never embeds them).
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MarkdownAttachment {
    /// `IMAGE` (placeholder line) or anything else (`TEXT` code block).
    pub kind: String,
    pub name: String,
    pub width: i32,
    pub height: i32,
    pub data: String,
}

/// One message block request: role string (`USER` / `ASSISTANT`), content and
/// attachments, plus the same localized labels.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MarkdownMessageRequest {
    pub role: String,
    pub content: String,
    pub attachments: Vec<MarkdownAttachment>,
    pub labels: MarkdownLabels,
}

#[derive(Debug, Clone, Copy)]
enum TemplateArg<'a> {
    Str(&'a str),
    Int(i64),
}

impl TemplateArg<'_> {
    fn render(self) -> String {
        match self {
            TemplateArg::Str(value) => value.to_string(),
            TemplateArg::Int(value) => value.to_string(),
        }
    }
}

/// Minimal printf-style template expansion matching what the bundled
/// `export_*` resources use (and what Swift/Android format strings typically
/// produce): positional `%N$s` / `%N$d` / `%N$@` (1-based, with optional
/// length modifier `l`/`h`), bare `%s` / `%d` consuming arguments in order,
/// and `%%` for a literal percent. Unknown specifiers stay verbatim; a
/// placeholder whose argument is missing stays verbatim. Substitution is
/// single-pass, so an argument containing `%2$s` is never re-expanded.
fn format_template(template: &str, args: &[TemplateArg<'_>]) -> String {
    let chars: Vec<char> = template.chars().collect();
    let mut out = String::with_capacity(template.len() + 16);
    let mut index = 0usize;
    let mut next_arg = 0usize;
    while index < chars.len() {
        if chars[index] != '%' {
            out.push(chars[index]);
            index += 1;
            continue;
        }
        if index + 1 < chars.len() && chars[index + 1] == '%' {
            out.push('%');
            index += 2;
            continue;
        }
        let digits_start = index + 1;
        let mut cursor = digits_start;
        while cursor < chars.len() && chars[cursor].is_ascii_digit() {
            cursor += 1;
        }
        let (positional, mut conversion) = if cursor > digits_start
            && cursor < chars.len()
            && chars[cursor] == '$'
        {
            let number: usize = chars[digits_start..cursor]
                .iter()
                .collect::<String>()
                .parse()
                .unwrap_or(0);
            (if number >= 1 { Some(number - 1) } else { None }, cursor + 1)
        } else {
            (None, digits_start)
        };
        // Optional printf length modifier (%ld, %li, %lu, %hd, ...).
        if conversion < chars.len() && matches!(chars[conversion], 'l' | 'h') {
            let after = conversion + 1;
            if after < chars.len() && matches!(chars[after], 's' | 'd' | 'i' | 'u' | '@') {
                conversion = after;
            }
        }
        if conversion < chars.len()
            && matches!(chars[conversion], 's' | 'S' | 'd' | 'D' | 'i' | 'u' | '@')
        {
            let arg_index = match positional {
                Some(value) => Some(value),
                None => {
                    let value = next_arg;
                    next_arg += 1;
                    Some(value)
                }
            };
            if let Some(arg) = arg_index.and_then(|value| args.get(value)) {
                out.push_str(&arg.render());
                index = conversion + 1;
                continue;
            }
        }
        // Not a supported/complete placeholder: keep the '%' verbatim.
        out.push('%');
        index += 1;
    }
    out
}

/// Kotlin `Char.isWhitespace()` = Java `Character.isWhitespace || isSpaceChar`.
fn is_kotlin_whitespace(ch: char) -> bool {
    (ch.is_whitespace() && ch != '\u{0085}') || matches!(ch, '\u{001C}'..='\u{001F}')
}

fn kotlin_is_blank(text: &str) -> bool {
    text.chars().all(is_kotlin_whitespace)
}

fn kotlin_trim(text: &str) -> &str {
    text.trim_matches(is_kotlin_whitespace)
}

fn kotlin_trim_end(text: &str) -> &str {
    text.trim_end_matches(is_kotlin_whitespace)
}

/// Header block of a conversation manuscript (title, meta line, scope line).
pub fn markdown_header(request: &MarkdownHeaderRequest) -> String {
    let labels = &request.labels;
    let model = if kotlin_is_blank(&request.model) {
        labels.unknown_model.as_str()
    } else {
        request.model.as_str()
    };
    let meta = format_template(
        &labels.meta_template,
        &[
            TemplateArg::Int(request.message_count),
            TemplateArg::Str(&request.exported_at),
        ],
    );
    format!(
        "# {}\n\n> {} · {}\n> {}\n",
        request.title, model, meta, labels.scope_note
    )
}

/// One message block (`\n---\n\n**role**\n\n...`), including its attachments.
pub fn markdown_message(request: &MarkdownMessageRequest) -> String {
    let labels = &request.labels;
    let role_label = if request.role == "USER" {
        labels.role_me.as_str()
    } else {
        labels.role_ai.as_str()
    };
    let mut out = String::new();
    out.push_str("\n---\n\n**");
    out.push_str(role_label);
    out.push_str("**\n\n");
    if !kotlin_is_blank(&request.content) {
        out.push_str(kotlin_trim(&request.content));
        out.push('\n');
    }
    for attachment in &request.attachments {
        out.push('\n');
        if attachment.kind == "IMAGE" {
            out.push_str("> ");
            out.push_str(&format_template(
                &labels.image_template,
                &[
                    TemplateArg::Str(&attachment.name),
                    TemplateArg::Int(attachment.width as i64),
                    TemplateArg::Int(attachment.height as i64),
                ],
            ));
            out.push('\n');
        } else {
            out.push_str("**");
            out.push_str(&format_template(
                &labels.attachment_template,
                &[TemplateArg::Str(&attachment.name)],
            ));
            out.push_str("**\n\n```\n");
            out.push_str(kotlin_trim_end(&attachment.data));
            out.push_str("\n```\n");
        }
    }
    out
}

/// Closing rule of the manuscript.
pub fn markdown_footer() -> &'static str {
    "\n---\n"
}

/// JSON-facade wrapper for the header plan; malformed requests return `None`.
pub fn markdown_header_json(request_json: &str) -> Option<String> {
    let request: MarkdownHeaderRequest = serde_json::from_str(request_json).ok()?;
    Some(markdown_header(&request))
}

/// JSON-facade wrapper for one message block; malformed requests return `None`.
pub fn markdown_message_json(request_json: &str) -> Option<String> {
    let request: MarkdownMessageRequest = serde_json::from_str(request_json).ok()?;
    Some(markdown_message(&request))
}

// ═══════════════════════════════════════════════════════════════════════════
// B. DeepSeek-compatible v3 export
// ═══════════════════════════════════════════════════════════════════════════

const BROWSER_IMAGE_SEARCH_KINDS: [&str; 2] = ["image_search", "deep_image_search"];

/// Ordered JSON value used to reproduce Kotlin's `buildJsonObject` key order
/// and `writeJsonElement` compact output exactly (`serde_json::Value`'s map
/// sorts keys, which would break the byte-for-byte contract).
#[derive(Debug, Clone, PartialEq)]
enum Json {
    Null,
    Bool(bool),
    Int(i64),
    Float(f64),
    Str(String),
    Arr(Vec<Json>),
    Obj(Vec<(&'static str, Json)>),
}

impl Json {
    fn str(value: &str) -> Self {
        Json::Str(value.to_string())
    }

    fn opt_str(value: Option<&str>) -> Self {
        match value {
            Some(text) => Json::Str(text.to_string()),
            None => Json::Null,
        }
    }

    fn write(&self, out: &mut String) {
        match self {
            Json::Null => out.push_str("null"),
            Json::Bool(value) => out.push_str(if *value { "true" } else { "false" }),
            Json::Int(value) => out.push_str(&value.to_string()),
            Json::Float(value) => {
                if value.is_finite() {
                    // serde_json/ryu shortest form; same as Kotlin's Double
                    // rendering for the realistic `thinkingMs / 1000.0` range.
                    out.push_str(&serde_json::to_string(value).unwrap_or_else(|_| "null".into()));
                } else {
                    out.push_str("null");
                }
            }
            Json::Str(value) => {
                out.push_str(&serde_json::to_string(value).unwrap_or_else(|_| "\"\"".into()));
            }
            Json::Arr(items) => {
                out.push('[');
                for (index, item) in items.iter().enumerate() {
                    if index > 0 {
                        out.push(',');
                    }
                    item.write(out);
                }
                out.push(']');
            }
            Json::Obj(fields) => {
                out.push('{');
                for (index, (key, value)) in fields.iter().enumerate() {
                    if index > 0 {
                        out.push(',');
                    }
                    out.push('"');
                    out.push_str(key);
                    out.push_str("\":");
                    value.write(out);
                }
                out.push('}');
            }
        }
    }

    fn render(&self) -> String {
        let mut out = String::new();
        self.write(&mut out);
        out
    }
}

/// One message of the light tree the host reads up front
/// (`MessageLight` fields used by the numbering walk).
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportTreeMessage {
    pub id: String,
    #[serde(default)]
    pub parent_id: String,
    pub role: String,
    pub active: bool,
    pub created_at: i64,
}

/// Session header + full light tree, in the order the host read them.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepSeekSessionRequest {
    pub id: String,
    pub title: String,
    pub pinned: bool,
    pub created_at: i64,
    pub updated_at: i64,
    #[serde(default)]
    pub tree: Vec<ExportTreeMessage>,
}

/// One numbered node of a session. `original` is the message id to read;
/// bridge nodes carry `bridge_message` (already-rendered JSON) instead.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepSeekSessionNode {
    pub number: usize,
    pub parent: Option<usize>,
    pub original: Option<String>,
    pub bridge_message: Option<String>,
}

/// Session plan returned by `deepseek_session_plan_json`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepSeekSessionPlan {
    pub session_id: String,
    pub entry: String,
    pub header_prefix: String,
    pub messages_open: String,
    pub entry_close: String,
    pub index_entry: String,
    pub current: usize,
    pub message_count: usize,
    pub nodes: Vec<DeepSeekSessionNode>,
}

/// Manifest/index entry plan (`{entry, content}`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportEntryPlan {
    pub entry: String,
    pub content: String,
}

/// Index request: the `indexEntry` strings of every session in write order.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepSeekIndexRequest {
    pub entries: Vec<String>,
}

/// One attachment projected for the DeepSeek writer. Only images produce file
/// entries; `path` decides stored vs inline (`isStored = path not blank`) and
/// `storedSize` is the host's `storedImageSize(attachment)` answer for stored
/// images (`null` when unknown).
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportAttachment {
    #[serde(default)]
    pub kind: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub data: String,
    #[serde(default)]
    pub width: i32,
    #[serde(default)]
    pub height: i32,
    #[serde(default)]
    pub path: Option<String>,
    #[serde(default)]
    pub stored_size: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportCitation {
    #[serde(default)]
    pub url: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportWebSource {
    #[serde(default)]
    pub url: String,
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub site_name: Option<String>,
    #[serde(default)]
    pub site_icon: Option<String>,
    #[serde(default)]
    pub snippet: Option<String>,
    #[serde(default)]
    pub page_age: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReplyText {
    #[serde(default)]
    text: String,
    #[serde(default)]
    #[allow(dead_code)]
    citations: Vec<ExportCitation>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReplyThinking {
    #[serde(default)]
    #[allow(dead_code)]
    thinking: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReplyToolUse {
    #[serde(default)]
    id: String,
    #[serde(default)]
    #[allow(dead_code)]
    name: String,
    #[serde(default)]
    #[allow(dead_code)]
    kind: String,
    #[serde(default)]
    action: String,
    #[serde(default)]
    queries: Vec<String>,
    #[serde(default)]
    url: String,
    #[serde(default)]
    pattern: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReplySearchResult {
    #[serde(default)]
    tool_use_id: String,
    #[serde(default)]
    kind: String,
    #[serde(default)]
    results: Vec<ExportWebSource>,
    #[serde(default)]
    failed: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReplyFetchResult {
    #[serde(default)]
    tool_use_id: String,
    #[serde(default)]
    #[allow(dead_code)]
    kind: String,
    #[serde(default)]
    url: String,
    #[serde(default)]
    title: Option<String>,
    #[serde(default)]
    published_at: Option<String>,
    #[serde(default)]
    signature: Option<String>,
    #[serde(default)]
    failed: bool,
    #[serde(default)]
    snippet: Option<String>,
    #[serde(default)]
    site_name: Option<String>,
}

/// Reply blocks crossing the bridge in the stored polymorphic shape
/// (`type` discriminator, camelCase fields).
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(tag = "type")]
pub enum ReplyBlockDto {
    #[serde(rename = "text")]
    Text(ReplyText),
    #[serde(rename = "thinking")]
    Thinking(ReplyThinking),
    #[serde(rename = "tool_use")]
    ToolUse(ReplyToolUse),
    #[serde(rename = "search_result")]
    SearchResult(ReplySearchResult),
    #[serde(rename = "fetch_result")]
    FetchResult(ReplyFetchResult),
}

fn default_status() -> String {
    "DONE".to_string()
}

/// Message projected for the DeepSeek writer (the subset `message()` reads).
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExportMessage {
    pub id: String,
    pub role: String,
    pub content: String,
    #[serde(default)]
    pub reasoning: Option<String>,
    #[serde(default)]
    pub thinking_ms: Option<i64>,
    #[serde(default = "default_status")]
    pub status: String,
    #[serde(default)]
    pub error_message: Option<String>,
    #[serde(default)]
    pub stop_reason: Option<String>,
    pub created_at: i64,
    #[serde(default)]
    pub timeline: Vec<ReplyBlockDto>,
    #[serde(default)]
    pub attachments: Vec<ExportAttachment>,
}

/// Per-message request: session id (for image paths), numbered position and the
/// message itself.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepSeekMessageRequest {
    pub session_id: String,
    pub number: usize,
    #[serde(default)]
    pub parent: Option<usize>,
    pub message: ExportMessage,
}

/// One image the host must write after the index, in encounter order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepSeekImageRef {
    pub path: String,
    pub message_id: String,
    pub attachment_index: usize,
    /// `true` when the bytes come from the stored attachment file
    /// (`attachmentSource`), `false` for inline base64 on the message.
    pub stored: bool,
}

/// Message plan: the exact JSON text to stream into the session entry plus the
/// image refs to copy after the index.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeepSeekMessagePlan {
    pub message_json: String,
    pub images: Vec<DeepSeekImageRef>,
}

// ── Time helpers ────────────────────────────────────────────────────────────

/// Java `Instant.ofEpochMilli(value).toString()`: UTC, `Z`, 0/3/6/9 fractional
/// digits as needed (`2023-11-14T22:13:20Z`, `...20.100Z`, `...20.200Z`).
fn iso(value: i64) -> String {
    match DateTime::<Utc>::from_timestamp_millis(value) {
        Some(instant) => instant.to_rfc3339_opts(SecondsFormat::AutoSi, true),
        // Java `Instant` covers a wider range than chrono; out-of-range epoch
        // millis cannot come from the database in practice.
        None => String::new(),
    }
}

/// `Instant.parse(text).toString()` for search/read-link dates: valid instants
/// are normalized to UTC (`+08:00` → `Z`), invalid/absent dates become `null`.
fn canonical_instant(value: &str) -> Option<String> {
    let parsed = DateTime::parse_from_rfc3339(value).ok()?;
    Some(
        parsed
            .with_timezone(&Utc)
            .to_rfc3339_opts(SecondsFormat::AutoSi, true),
    )
}

fn date_json(value: Option<&str>) -> Json {
    match value.and_then(canonical_instant) {
        Some(text) => Json::Str(text),
        None => Json::Null,
    }
}

// ── File-name / size helpers ────────────────────────────────────────────────

/// Kotlin `imageName`: take 160 UTF-16 code units, drop a trailing unpaired
/// high surrogate, replace `/ \ : * ? " < > |` and ISO control characters
/// with `_`, trim `.`/` ` from both ends, fall back to `image` when blank, and
/// finally NFC-normalize the result.
fn image_name(name: &str) -> String {
    let units: Vec<u16> = name.encode_utf16().take(160).collect();
    let mut end = units.len();
    while end > 0 && (0xD800..=0xDBFF).contains(&units[end - 1]) {
        end -= 1;
    }
    let mapped: Vec<u16> = units[..end]
        .iter()
        .map(|&unit| {
            let illegal = matches!(
                unit,
                0x00..=0x1F | 0x7F..=0x9F
            ) || matches!(
                unit as u32,
                c if c == '/' as u32
                    || c == '\\' as u32
                    || c == ':' as u32
                    || c == '*' as u32
                    || c == '?' as u32
                    || c == '"' as u32
                    || c == '<' as u32
                    || c == '>' as u32
                    || c == '|' as u32
            );
            if illegal {
                '_' as u16
            } else {
                unit
            }
        })
        .collect();
    let mut start = 0usize;
    let mut stop = mapped.len();
    while start < stop && (mapped[start] == b'.' as u16 || mapped[start] == b' ' as u16) {
        start += 1;
    }
    while stop > start && (mapped[stop - 1] == b'.' as u16 || mapped[stop - 1] == b' ' as u16) {
        stop -= 1;
    }
    let trimmed = String::from_utf16_lossy(&mapped[start..stop]);
    if kotlin_is_blank(&trimmed) {
        "image".to_string()
    } else {
        ComposingNormalizerBorrowed::new_nfc()
            .normalize(&trimmed)
            .into_owned()
    }
}

/// Kotlin `inlineSize`: decoded base64 byte count from the string length and
/// padding (`((len * 3) / 4 - padding).coerceAtLeast(0)`).
fn inline_size(data: &str) -> i64 {
    let len = data.encode_utf16().count() as i64;
    let padding = if data.ends_with("==") {
        2
    } else if data.ends_with('=') {
        1
    } else {
        0
    };
    (len * 3 / 4 - padding).max(0)
}

fn matches_answer(message: &ExportMessage) -> bool {
    if message.content.is_empty() || message.timeline.is_empty() {
        return false;
    }
    let mut concatenated = String::new();
    for block in &message.timeline {
        if let ReplyBlockDto::Text(text) = block {
            concatenated.push_str(&text.text);
        }
    }
    concatenated == message.content
}

fn message_status(message: &ExportMessage) -> &'static str {
    if message.role == "user" {
        return "FINISHED";
    }
    match message.stop_reason.as_deref() {
        Some("refusal") => return "CONTENT_FILTER",
        Some("timeout") => return "TIMEOUT",
        Some("context_length_exceeded") => return "CONTEXT_LENGTH_EXCEEDED",
        _ => {}
    }
    if message.status == "ERROR" {
        return "FAILED";
    }
    if message.status == "STOPPED" || message.stop_reason.as_deref() == Some("max_tokens") {
        return "INCOMPLETE";
    }
    if message.status == "STREAMING" {
        return "WIP";
    }
    "FINISHED"
}

fn text_fragment(kind: &str, content: &str) -> Json {
    Json::Obj(vec![
        ("type", Json::str(kind)),
        ("content", Json::str(content)),
    ])
}

fn message_document(
    number: usize,
    parent: Option<usize>,
    role: &str,
    status: &str,
    thinking_enabled: bool,
    search_enabled: bool,
    created_at: i64,
    fragments: Vec<Json>,
) -> Json {
    Json::Obj(vec![
        ("id", Json::Int(number as i64)),
        (
            "parent_id",
            match parent {
                Some(value) => Json::Int(value as i64),
                None => Json::Null,
            },
        ),
        ("role", Json::str(role)),
        ("status", Json::str(status)),
        ("thinking_enabled", Json::Bool(thinking_enabled)),
        ("search_enabled", Json::Bool(search_enabled)),
        ("accumulated_token_usage", Json::Int(0)),
        ("inserted_at", Json::str(&iso(created_at))),
        ("fragments", Json::Arr(fragments)),
    ])
}

/// Numbered node during the numbering walk (before bridge messages are
/// rendered).
#[derive(Debug, Clone, PartialEq, Eq)]
struct NumberedNode {
    number: usize,
    parent: Option<usize>,
    role: String,
    original: Option<String>,
    created_at: i64,
}

/// Iterative parent-first numbering with compatibility bridges, exactly like
/// the old Kotlin `DeepSeekArchive.number`. Returns `None` for duplicate ids,
/// missing parents (unreachable nodes) or cycles — the old `check(...)`
/// failures.
fn number_tree(tree: &[ExportTreeMessage]) -> Option<(Vec<NumberedNode>, usize)> {
    let mut children: HashMap<&str, Vec<&ExportTreeMessage>> = HashMap::new();
    for message in tree {
        children
            .entry(message.parent_id.as_str())
            .or_default()
            .push(message);
    }
    let mut out: Vec<NumberedNode> = Vec::new();
    // Original id → (number, role) of its numbered node (never the bridge).
    let mut ids: HashMap<&str, (usize, String)> = HashMap::new();
    let mut pending: VecDeque<&ExportTreeMessage> = VecDeque::new();
    if let Some(roots) = children.get("") {
        for root in roots.iter().rev() {
            pending.push_back(*root);
        }
    }
    while let Some(message) = pending.pop_back() {
        if ids.contains_key(message.id.as_str()) {
            return None;
        }
        let parent_node = if message.parent_id.is_empty() {
            None
        } else {
            match ids.get(message.parent_id.as_str()) {
                Some(node) => Some(node.clone()),
                None => return None,
            }
        };
        let mut parent = parent_node.as_ref().map(|(number, _)| *number);
        let parent_role = parent_node.as_ref().map(|(_, role)| role.clone());
        if parent_role.as_deref() == Some(message.role.as_str())
            || (parent.is_none() && message.role == "assistant")
        {
            let bridge_role = if message.role == "user" {
                "assistant"
            } else {
                "user"
            };
            let number = out.len() + 1;
            out.push(NumberedNode {
                number,
                parent,
                role: bridge_role.to_string(),
                original: None,
                created_at: message.created_at,
            });
            parent = Some(number);
        }
        let number = out.len() + 1;
        out.push(NumberedNode {
            number,
            parent,
            role: message.role.clone(),
            original: Some(message.id.clone()),
            created_at: message.created_at,
        });
        ids.insert(message.id.as_str(), (number, message.role.clone()));
        if let Some(following) = children.get(message.id.as_str()) {
            for child in following.iter().rev() {
                pending.push_back(*child);
            }
        }
    }
    if ids.len() != tree.len() {
        return None;
    }
    let mut active_id: &str = "";
    loop {
        let next = children
            .get(active_id)
            .and_then(|list| list.iter().find(|message| message.active))
            .map(|message| message.id.as_str());
        match next {
            Some(id) => active_id = id,
            None => break,
        }
    }
    let current = ids
        .get(active_id)
        .map(|(number, _)| *number)
        .or_else(|| out.last().map(|node| node.number))
        .unwrap_or(0);
    Some((out, current))
}

/// Renders a bridge node's message (the host never reads a bridge): empty
/// content with the flipped role, so the official viewer sees alternating
/// roles. `user` bridges emit `REQUEST ""`, `assistant` bridges `RESPONSE ""`.
fn bridge_message_json(node: &NumberedNode) -> String {
    let is_user = node.role == "user";
    let role = if is_user { "USER" } else { "ASSISTANT" };
    let fragments = if is_user {
        vec![text_fragment("REQUEST", "")]
    } else {
        vec![text_fragment("RESPONSE", "")]
    };
    message_document(
        node.number,
        node.parent,
        role,
        "FINISHED",
        false,
        false,
        node.created_at,
        fragments,
    )
    .render()
}

/// Session plan: numbered nodes, exact session header prefix / entry framing
/// and the index entry. `None` for malformed requests or invalid trees.
pub fn deepseek_session_plan(request: &DeepSeekSessionRequest) -> Option<DeepSeekSessionPlan> {
    let (nodes, current) = number_tree(&request.tree)?;
    let session_id = uuid_v3_name(request.id.as_bytes());
    let entry = format!("chat_sessions/{session_id}.json");
    let title = if kotlin_is_blank(&request.title) {
        Json::Null
    } else {
        Json::Str(request.title.clone())
    };
    let inserted_at = iso(request.created_at);
    let updated_at = iso(request.updated_at);
    let fields = Json::Obj(vec![
        ("id", Json::Str(session_id.clone())),
        ("title", title.clone()),
        ("pinned", Json::Bool(request.pinned)),
        ("current_message_id", Json::Int(current as i64)),
        ("inserted_at", Json::Str(inserted_at.clone())),
        ("updated_at", Json::Str(updated_at.clone())),
    ]);
    let rendered_fields = fields.render();
    let header_prefix = rendered_fields
        .strip_suffix('}')
        .unwrap_or(&rendered_fields)
        .to_string();
    let index_entry = Json::Obj(vec![
        ("id", Json::Str(session_id.clone())),
        ("title", title),
        ("pinned", Json::Bool(request.pinned)),
        ("inserted_at", Json::Str(inserted_at)),
        ("updated_at", Json::Str(updated_at)),
        ("message_count", Json::Int(nodes.len() as i64)),
    ])
    .render();
    let nodes = nodes
        .into_iter()
        .map(|node| {
            let bridge_message = if node.original.is_none() {
                Some(bridge_message_json(&node))
            } else {
                None
            };
            DeepSeekSessionNode {
                number: node.number,
                parent: node.parent,
                original: node.original,
                bridge_message,
            }
        })
        .collect::<Vec<_>>();
    Some(DeepSeekSessionPlan {
        session_id,
        entry,
        header_prefix,
        messages_open: ",\"messages\":[".to_string(),
        entry_close: "]}".to_string(),
        index_entry,
        current,
        message_count: nodes.len(),
        nodes,
    })
}

/// Manifest plan: the entry name and exact manifest content.
pub fn deepseek_manifest_plan() -> ExportEntryPlan {
    ExportEntryPlan {
        entry: "manifest.json".to_string(),
        content: "{\"export_format_version\":3}".to_string(),
    }
}

/// Index plan: `chat_session_index.json` with the index entries joined by `,`
/// inside `[...]` (empty archive → `[]`).
pub fn deepseek_index_plan(request: &DeepSeekIndexRequest) -> ExportEntryPlan {
    let mut content = String::from("[");
    for (index, entry) in request.entries.iter().enumerate() {
        if index > 0 {
            content.push(',');
        }
        content.push_str(entry);
    }
    content.push(']');
    ExportEntryPlan {
        entry: "chat_session_index.json".to_string(),
        content,
    }
}

/// Per-message plan: builds the exact message JSON (files, fragments, status,
/// flags, timestamps) and returns the image refs to copy after the index.
pub fn deepseek_message_plan(request: &DeepSeekMessageRequest) -> DeepSeekMessagePlan {
    let message = &request.message;
    let mut file_entries: Vec<Json> = Vec::new();
    let mut images: Vec<DeepSeekImageRef> = Vec::new();
    for (attachment_index, attachment) in message.attachments.iter().enumerate() {
        if attachment.kind != "IMAGE" {
            continue;
        }
        let file_id = uuid_v3_name(format!("{}:{}", message.id, attachment_index).as_bytes());
        let path = format!(
            "chat_sessions/{}_files/{}_{}",
            request.session_id,
            file_id,
            image_name(&attachment.name)
        );
        let stored = attachment
            .path
            .as_deref()
            .map(|value| !kotlin_is_blank(value))
            .unwrap_or(false);
        let size: Option<i64> = if stored {
            attachment.stored_size
        } else {
            Some(inline_size(&attachment.data))
        };
        let has_original = size != Some(0);
        if has_original {
            images.push(DeepSeekImageRef {
                path: path.clone(),
                message_id: message.id.clone(),
                attachment_index,
                stored,
            });
        }
        file_entries.push(Json::Obj(vec![
            ("id", Json::Str(file_id)),
            ("file_name", Json::Str(attachment.name.clone())),
            ("file_size", Json::Int(size.unwrap_or(0))),
            ("token_usage", Json::Null),
            ("inserted_at", Json::Str(iso(message.created_at))),
            (
                "export_path",
                if has_original {
                    Json::Str(path)
                } else {
                    Json::Null
                },
            ),
            ("is_image", Json::Bool(true)),
            (
                "width",
                if attachment.width > 0 {
                    Json::Int(attachment.width as i64)
                } else {
                    Json::Null
                },
            ),
            (
                "height",
                if attachment.height > 0 {
                    Json::Int(attachment.height as i64)
                } else {
                    Json::Null
                },
            ),
        ]));
    }

    let mut fragments: Vec<Json> = Vec::new();
    if !file_entries.is_empty() {
        fragments.push(Json::Obj(vec![
            ("type", Json::str("FILE")),
            ("files", Json::Arr(file_entries)),
        ]));
    }
    let role_is_user = message.role == "user";
    if role_is_user {
        fragments.push(text_fragment("REQUEST", &message.content));
    } else {
        let ordered_text = matches_answer(message);
        if let Some(reasoning) = message.reasoning.as_deref() {
            if !kotlin_is_blank(reasoning) {
                let elapsed = match message.thinking_ms {
                    Some(millis) => Json::Float(millis as f64 / 1000.0),
                    None => Json::Null,
                };
                fragments.push(Json::Obj(vec![
                    ("type", Json::str("THINK")),
                    ("content", Json::str(reasoning)),
                    ("elapsed_secs", elapsed),
                ]));
            }
        }
        let mut calls: HashMap<&str, &ReplyToolUse> = HashMap::new();
        for block in &message.timeline {
            match block {
                ReplyBlockDto::Text(text) => {
                    if ordered_text && !text.text.is_empty() {
                        fragments.push(text_fragment("RESPONSE", &text.text));
                    }
                }
                ReplyBlockDto::ToolUse(tool) => {
                    calls.insert(tool.id.as_str(), tool);
                }
                ReplyBlockDto::SearchResult(result) => {
                    let call = calls.remove(result.tool_use_id.as_str());
                    let image_search = BROWSER_IMAGE_SEARCH_KINDS.contains(&result.kind.as_str());
                    let mut fields: Vec<(&'static str, Json)> = vec![(
                        "type",
                        Json::str(if image_search {
                            "TOOL_IMAGE_SEARCH"
                        } else {
                            "TOOL_SEARCH"
                        }),
                    )];
                    if !image_search {
                        let queries = call
                            .map(|tool| {
                                tool.queries
                                    .iter()
                                    .map(|query| Json::str(query))
                                    .collect::<Vec<_>>()
                            })
                            .unwrap_or_default();
                        fields.push(("queries", Json::Arr(queries)));
                    }
                    fields.push((
                        "status",
                        Json::str(if result.failed { "FAILED" } else { "FINISHED" }),
                    ));
                    let results = result
                        .results
                        .iter()
                        .map(|source| {
                            let mut source_fields: Vec<(&'static str, Json)> = vec![
                                (
                                    if image_search {
                                        "source_page_url"
                                    } else {
                                        "url"
                                    },
                                    Json::str(&source.url),
                                ),
                                ("title", Json::str(source.title.as_deref().unwrap_or(""))),
                                (
                                    "snippet",
                                    Json::str(source.snippet.as_deref().unwrap_or("")),
                                ),
                                ("published_at", date_json(source.page_age.as_deref())),
                                ("site_name", Json::opt_str(source.site_name.as_deref())),
                            ];
                            if !image_search {
                                if let Some(icon) = source.site_icon.as_deref() {
                                    source_fields.push(("site_icon", Json::str(icon)));
                                }
                            }
                            Json::Obj(source_fields)
                        })
                        .collect::<Vec<_>>();
                    fields.push(("results", Json::Arr(results)));
                    fragments.push(Json::Obj(fields));
                }
                ReplyBlockDto::FetchResult(fetch) => {
                    let call = calls.remove(fetch.tool_use_id.as_str());
                    let signature = fetch
                        .signature
                        .as_deref()
                        .filter(|value| !kotlin_is_blank(value));
                    if let Some(signature) = signature.filter(|_| !fetch.failed) {
                        let mut entry: Vec<(&'static str, Json)> =
                            vec![("signature", Json::str(signature))];
                        if !kotlin_is_blank(&fetch.url) {
                            entry.push(("url", Json::str(&fetch.url)));
                        }
                        if let Some(title) = fetch.title.as_deref() {
                            entry.push(("title", Json::str(title)));
                        }
                        fragments.push(Json::Obj(vec![
                            ("type", Json::str("READ_LINK")),
                            ("results", Json::Arr(vec![Json::Obj(entry)])),
                        ]));
                    } else if call.map(|tool| tool.action.as_str()) == Some("open_page") {
                        let tool = call.expect("action match implies call");
                        let url = if !kotlin_is_blank(&fetch.url) {
                            fetch.url.as_str()
                        } else {
                            tool.url.as_str()
                        };
                        let mut fields: Vec<(&'static str, Json)> = vec![
                            ("type", Json::str("TOOL_OPEN")),
                            (
                                "status",
                                Json::str(if fetch.failed { "FAILED" } else { "FINISHED" }),
                            ),
                            (
                                "url",
                                if !kotlin_is_blank(url) {
                                    Json::str(url)
                                } else {
                                    Json::Null
                                },
                            ),
                            ("title", Json::opt_str(fetch.title.as_deref())),
                            ("published_at", date_json(fetch.published_at.as_deref())),
                        ];
                        if let Some(snippet) = fetch.snippet.as_deref() {
                            fields.push(("snippet", Json::str(snippet)));
                        }
                        if let Some(site_name) = fetch.site_name.as_deref() {
                            fields.push(("site_name", Json::str(site_name)));
                        }
                        fragments.push(Json::Obj(fields));
                    } else if call.map(|tool| tool.action.as_str()) == Some("find_in_page") {
                        let tool = call.expect("action match implies call");
                        let mut fields: Vec<(&'static str, Json)> = vec![
                            ("type", Json::str("TOOL_FIND")),
                            (
                                "status",
                                Json::str(if fetch.failed { "FAILED" } else { "FINISHED" }),
                            ),
                        ];
                        if !tool.pattern.is_empty() {
                            fields.push(("pattern", Json::str(&tool.pattern)));
                        }
                        fragments.push(Json::Obj(fields));
                    }
                }
                ReplyBlockDto::Thinking(_) => {}
            }
        }
        if !ordered_text {
            fragments.push(text_fragment("RESPONSE", &message.content));
        }
        if let Some(error) = message.error_message.as_deref() {
            if !kotlin_is_blank(error) {
                fragments.push(text_fragment("TEMPLATE_RESPONSE", error));
            }
        }
    }

    let thinking_enabled = message
        .reasoning
        .as_deref()
        .map(|value| !kotlin_is_blank(value))
        .unwrap_or(false)
        || message
            .timeline
            .iter()
            .any(|block| matches!(block, ReplyBlockDto::Thinking(_)));
    let search_enabled = message
        .timeline
        .iter()
        .any(|block| matches!(block, ReplyBlockDto::SearchResult(_)));
    let role = if message.role == "user" {
        "USER"
    } else {
        "ASSISTANT"
    };
    let document = message_document(
        request.number,
        request.parent,
        role,
        message_status(message),
        thinking_enabled,
        search_enabled,
        message.created_at,
        fragments,
    );
    DeepSeekMessagePlan {
        message_json: document.render(),
        images,
    }
}

// ── JSON facades ────────────────────────────────────────────────────────────

/// Session plan JSON; `None` for malformed requests or invalid trees.
pub fn deepseek_session_plan_json(request_json: &str) -> Option<String> {
    let request: DeepSeekSessionRequest = serde_json::from_str(request_json).ok()?;
    serde_json::to_string(&deepseek_session_plan(&request)?).ok()
}

/// Index entry plan JSON; `None` for malformed requests.
pub fn deepseek_index_plan_json(request_json: &str) -> Option<String> {
    let request: DeepSeekIndexRequest = serde_json::from_str(request_json).ok()?;
    serde_json::to_string(&deepseek_index_plan(&request)).ok()
}

/// Manifest entry plan JSON (`{entry, content}`) for `deepseekExportManifestPlan`.
pub fn deepseek_manifest_plan_json() -> String {
    serde_json::to_string(&deepseek_manifest_plan()).unwrap_or_default()
}

/// Message plan JSON; `None` for malformed requests.
pub fn deepseek_message_plan_json(request_json: &str) -> Option<String> {
    let request: DeepSeekMessageRequest = serde_json::from_str(request_json).ok()?;
    serde_json::to_string(&deepseek_message_plan(&request)).ok()
}

#[cfg(test)]
#[path = "export_formats_tests.rs"]
mod tests;
