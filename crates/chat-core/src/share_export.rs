//! Share-export derivations: file name, plain text and Markdown.
//!
//! Three pure functions used to live in Kotlin next to the share tools:
//!
//! ```text
//! shareFileName(title)                              -> MessageShareFiles.kt
//! writeSharedMarkdown(document, writer, me, asst, img) -> MessageShare.kt
//! sharedPlainText(document, me, assistant, image)   -> MessageShare.kt
//! ```
//!
//! All three are pure functions of a snapshot plus the caller's localized
//! labels. The rules live here in `chat-core` and are exposed to Android and
//! iOS as three **stateless** free UniFFI functions in `chat-core-ffi` —
//! `share_file_name(title: String) -> String`,
//! `share_plain_text(request_json: String) -> Option<String>` and
//! `share_markdown(request_json: String) -> Option<String>` (generated Kotlin
//! names: `shareFileName`, `sharePlainText`, `shareMarkdown`): no handle, no
//! registry and no retained state, safe from any thread and safe to call
//! concurrently. File I/O (`exportSharedMarkdown`), attachment
//! materialization, localized string lookup, the length guard for copying and
//! the JSON request encoding stay in Kotlin.
//!
//! ## Wire request (camelCase, fixed and covered by tests)
//!
//! `sharePlainText` / `shareMarkdown` take one request JSON
//! ([`ShareExportRequest`]):
//!
//! ```json
//! {
//!   "title": "document title",
//!   "groups": [
//!     {
//!       "messages": [
//!         {
//!           "role": "USER",
//!           "content": "message body",
//!           "attachments": [
//!             {"isImage": false, "name": "notes.txt", "data": "file body"}
//!           ]
//!         }
//!       ]
//!     }
//!   ],
//!   "me": "我",
//!   "assistant": "AI",
//!   "image": "图片附件"
//! }
//! ```
//!
//! Only the fields the exports read cross the bridge:
//! - `title` is `MessageShareDocument.title`;
//! - `groups` is `MessageShareDocument.groups` in order, each with its
//!   `messages` in order — the same nested shape as the document, because
//!   Markdown emits a `---` separator per group while plain text flattens
//!   them;
//! - `role` is `MessageRole.name`; **only the exact `"USER"` is the user** and
//!   every other string (including `"ASSISTANT"`, lower-case `"user"`, empty
//!   or unknown future roles) takes the assistant label, mirroring the old
//!   `if (message.role == MessageRole.USER) me else assistant`;
//! - `content` is the message body verbatim;
//! - `attachments[i].isImage` is `Attachment.isImage` (i.e.
//!   `kind == Attachment.Kind.IMAGE`), `name` is `Attachment.name` and
//!   `data` is `Attachment.data`. `data` is read only for non-image
//!   attachments (the file body and its backtick-run scan); image `data` is
//!   never part of either export, and the Kotlin builder sends `""` for it so
//!   base64 image bytes do not cross the bridge;
//! - `me` / `assistant` / `image` are the already-localized role labels and
//!   image-attachment marker (`R.string.export_role_me`,
//!   `export_role_ai`, `share_image_attachment_note`).
//!
//! Unknown request fields are ignored at every nesting level (forward
//! compatibility); a missing required field or a wrong field type is a
//! deserialization error and [`shared_plain_text_from_json`] /
//! [`shared_markdown_from_json`] answer `None`. The generated Kotlin functions
//! are nullable and return `null`; the Kotlin wrapper treats that as a broken
//! native contract (`IllegalStateException`), never an empty export.
//!
//! Text fields travel through JSON as UTF-8. UniFFI's Kotlin lowering rejects
//! an **unpaired UTF-16 surrogate** in a `String`, so the Kotlin wrapper first
//! applies the old JNI boundary's `String::from_utf16_lossy` rule to the
//! encoded request JSON: an unpaired surrogate inside the title, content,
//! attachment name or label becomes U+FFFD (it cannot exist in a Rust `String`
//! nor in UTF-8 JSON). That is the same boundary as every other JSON-based
//! Rust derivation; only the file-name path below carries lone surrogates,
//! because its algorithm is defined on raw UTF-16 code units. Real
//! titles/contents/file bodies are valid Unicode and unaffected.
//!
//! ## Plain text — byte-for-byte the old `buildString`
//!
//! `shared_plain_text` reproduces the old `buildString` exactly:
//!
//! ```text
//! appendLine(title)
//! for every message in groups.flatMap { it.messages }:
//!     appendLine()                                  // one blank line
//!     appendLine(if (role == USER) me else assistant)
//!     appendLine(content)
//!     for every attachment:
//!         appendLine(if (isImage) "$image: $name"
//!                    else "$name\n$data")
//! ```
//!
//! `appendLine(x)` appends `x` and one `'\n'`, `appendLine()` appends one
//! `'\n'`; nothing is trimmed, normalized or escaped. So an empty document is
//! `"<title>\n"`, group boundaries do not appear at all, attachment names and
//! contents keep any newline they contain, and an image attachment
//! contributes `"<image>: <name>\n"` (never its base64 `data`). The result
//! always ends with `'\n'` when it has a title or a message.
//!
//! ## Markdown — byte-for-byte the old `writeSharedMarkdown`
//!
//! `shared_markdown` reproduces the old writer exactly:
//!
//! ```text
//! "# " + title.replace('\n', ' ').replace('\r', ' ') + "\n\n"
//! for every group index:
//!     if index > 0: "---\n\n"
//!     for every message:
//!         "## " + (if role == USER me else assistant) + "\n\n"
//!         content + "\n\n"
//!         for every attachment:
//!             name = attachment.name.replace('\n', ' ').replace('\r', ' ')
//!             if isImage:
//!                 "> " + image + ": " + name + "\n\n"
//!             else:
//!                 fence = "`" * max(3, longest run of '`' in data + 1)
//!                 "### " + name + "\n\n" + fence + "text\n"
//!                     + data + "\n" + fence + "\n\n"
//! ```
//!
//! Notable exact points:
//! - only the **title** and **attachment names** replace each `'\n'` / `'\r'`
//!   with a single space (so `"\r\n"` becomes two spaces); message bodies are
//!   appended verbatim;
//! - the separator `---\n\n` is emitted for every group with `index > 0`,
//!   even when that group (or the one before it) has no messages;
//! - the closing `'\n'` of the content is unconditional: content that already
//!   ends in a newline gets more blank lines;
//! - the file fence length is `max(3, longest_backtick_run + 1)` — 0, 1 or 2
//!   consecutive backticks give three, a run of 3 gives four, a run of 4 gives
//!   five, and so on — the body is never rewritten and there is always one
//!   `'\n'` between the body and the closing fence, plus the closing
//!   `"\n\n"`;
//! - the info string is exactly `text`; image references are
//!   `"> " + image + ": " + name + "\n\n"` and image `data` is ignored.
//!
//! ## File name — JVM `Regex.replace`, `String.trim()` and UTF-16 `take(70)`
//!
//! The old Kotlin was:
//!
//! ```kotlin
//! title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
//!     .trim().trim('.').take(70).ifBlank { "SimpleChat" }
//! ```
//!
//! [`share_file_name_utf16`] performs exactly those five steps on **UTF-16
//! code units**, in that order:
//!
//! 1. replace `\`, `/`, `:`, `*`, `?`, `"`, `<`, `>`, `|` and `\p{Cntrl}`
//!    with `_`, one `_` per matched unit;
//! 2. `trim()` — Kotlin/JVM `String.trim()` removes leading/trailing units
//!    for which `Char.isWhitespace()` is true, i.e.
//!    `Character.isWhitespace(ch) || Character.isSpaceChar(ch)`: U+0009–U+000D,
//!    U+001C–U+001F, U+0020, U+00A0, U+1680, U+2000–U+200A, U+2028, U+2029,
//!    U+202F, U+205F and U+3000. U+0085 (NEL), U+200B (ZWSP), U+FEFF (BOM),
//!    U+180E and U+2060 are **not** whitespace to Kotlin and are kept;
//! 3. `trim('.')` — remove leading/trailing `.` only (after the whitespace
//!    trim, so trimming dots may expose whitespace that is then **not**
//!    trimmed again, e.g. `" . . "` → `" "` → blank → `"SimpleChat"`, while
//!    `".. . .."` → `" . "` is not blank and is kept);
//! 4. `take(70)` — the first 70 **UTF-16 code units**, not code points or
//!    grapheme clusters: a supplementary character counts as two and a
//!    combining mark as one, so the cut may split a surrogate pair or a
//!    grapheme;
//! 5. `ifBlank { "SimpleChat" }` — if every remaining unit is Kotlin
//!    whitespace (including the empty result), answer `"SimpleChat"`.
//!
//! ### `\p{Cntrl}` is US-ASCII only in the old Kotlin
//!
//! Kotlin's `Regex(pattern)` compiles `java.util.regex.Pattern.compile(pattern)`
//! with no flags (no `UNICODE_CHARACTER_CLASS`). Java's POSIX `\p{Cntrl}`
//! class is then **US-ASCII only**: `[\x00-\x1F\x7F]`. U+0080–U+009F (Unicode
//! category Cc, the C1 controls) do **not** match and are kept unchanged by
//! the old expression. That was verified on the JDK used for the unit tests
//! (OpenJDK 21) and is locked by an exhaustive U+0000–U+FFFF sweep in
//! `ShareExportTest`, which compares the JNI result with the verbatim old Kotlin
//! expression for every BMP code unit. (The task brief guessed `0x7F–0x9F`,
//! which is what `\p{Cntrl}` matches only with `UNICODE_CHARACTER_CLASS`; the
//! actual old Kotlin did not set that flag, so the old behaviour is the ASCII
//! range and that is what this module implements.)
//!
//! ### Lone surrogates at the 70-unit cut
//!
//! Because `take(70)` counts UTF-16 units, `"a".repeat(69) + "😀"` becomes 69
//! `a`s plus the **unpaired high surrogate** `0xD83D`. A Rust `String` cannot
//! hold an unpaired surrogate, so the exact algorithm lives in
//! [`share_file_name_utf16`] (`&[u16] -> Vec<u16>`). [`share_file_name`] is
//! the convenient `&str -> String` wrapper used by the UniFFI entry point: it
//! is exact for every result that is valid UTF-16 and substitutes U+FFFD for a
//! lone surrogate left at the cut. The Android wrapper (`ShareExport.kt`)
//! keeps the old raw-UTF-16 behavior: a UniFFI `String` is UTF-8 on the wire
//! and cannot carry an unpaired surrogate in either direction, so it maps
//! surrogate code units inside the 70-unit window to opaque BMP sentinels
//! before calling `shareFileName` and maps them back afterwards (see
//! `shareExportFileName` there). That preserves both an input that already
//! contains lone surrogates — they are neither replaced, trimmed nor treated
//! as blank, exactly like Kotlin `Char.isWhitespace()` on such a unit — and a
//! cut that lands inside a surrogate pair, which still returns the lone high
//! surrogate the old Kotlin `take(70)` produced.
//!
//! ## Failure policy
//!
//! These functions are total over valid requests: they never panic and never
//! return an error (`String`/`Vec<u16>` always). `share_markdown` and
//! `share_plain_text` answer `None` only for an invalid request JSON
//! (malformed, a missing required field or a wrong field type); the Kotlin
//! wrappers treat a `None`/`null` for a request built by the app as a fatal
//! contract violation with a clear `IllegalStateException` (there is no Kotlin
//! fallback implementation).

use serde::{Deserialize, Serialize};

/// The only role string treated as the user's message; every other string is
/// rendered with the assistant label (old `message.role == MessageRole.USER`).
const USER_ROLE: &str = "USER";

/// `ifBlank { "SimpleChat" }` fallback of the file name derivation.
pub const DEFAULT_SHARE_FILE_NAME: &str = "SimpleChat";

/// `take(70)` counts UTF-16 code units, not code points or graphemes.
pub const MAX_SHARE_FILE_NAME_UNITS: usize = 70;

/// One attachment reduced to the fields both exports read.
///
/// `is_image` mirrors `Attachment.isImage` exactly (`kind == Kind.IMAGE`).
/// `data` is only read for non-image attachments; for images the old exports
/// never looked at it and the Kotlin builder sends an empty string.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareExportAttachment {
    /// `Attachment.isImage` (`kind == Kind.IMAGE`).
    pub is_image: bool,
    /// `Attachment.name`; verbatim in plain text, newline→space in Markdown.
    pub name: String,
    /// `Attachment.data`: file body for text attachments; ignored for images.
    pub data: String,
}

/// One message reduced to the fields both exports read.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareExportMessage {
    /// `MessageRole.name`; only the exact `"USER"` selects the `me` label.
    pub role: String,
    /// `UiMessage.content`, appended verbatim by both exports.
    pub content: String,
    /// `UiMessage.attachments` in order.
    pub attachments: Vec<ShareExportAttachment>,
}

/// One share group (`MessageShareGroup`) reduced to its messages.
///
/// `MessageShareDocument.messages` is `groups.flatMap { it.messages }`; plain
/// text flattens the groups the same way, while Markdown emits `---\n\n`
/// between groups.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareExportGroup {
    /// `MessageShareGroup.messages` in order; may be empty.
    pub messages: Vec<ShareExportMessage>,
}

/// Request of the UniFFI functions `share_plain_text` / `share_markdown`
/// (generated Kotlin names `sharePlainText` / `shareMarkdown`).
///
/// Field order mirrors the Kotlin DTO and the old arguments: the document
/// snapshot (`title`, `groups`) plus the already-localized labels (`me`,
/// `assistant`, `image`). See the module documentation for the exact shape.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareExportRequest {
    /// `MessageShareDocument.title`.
    pub title: String,
    /// `MessageShareDocument.groups` in conversation order.
    pub groups: Vec<ShareExportGroup>,
    /// `R.string.export_role_me` (user role label).
    pub me: String,
    /// `R.string.export_role_ai` (assistant role label; every non-`"USER"` role).
    pub assistant: String,
    /// `R.string.share_image_attachment_note` (image reference marker).
    pub image: String,
}

/// True if the unit is one of the characters the old regex class matched.
///
/// `\`, `/`, `:`, `*`, `?`, `"`, `<`, `>`, `|` and Java's default POSIX
/// `\p{Cntrl}` = `[\x00-\x1F\x7F]` (US-ASCII only; C1 U+0080–U+009F are not
/// matched — see the module documentation).
fn is_forbidden_file_name_unit(unit: u16) -> bool {
    matches!(
        unit,
        0x0000
            ..=0x001F
            | 0x007F
            | 0x0022 // "
            | 0x002A // *
            | 0x002F // /
            | 0x003A // :
            | 0x003C // <
            | 0x003E // >
            | 0x003F // ?
            | 0x005C // backslash
            | 0x007C // |
    )
}

/// True if Kotlin/JVM `Char.isWhitespace()` is true for this UTF-16 unit.
///
/// `Char.isWhitespace()` is `Character.isWhitespace(ch) || Character.isSpaceChar(ch)`;
/// the set below is the complete BMP set for the JDK used by the unit tests
/// (OpenJDK 21) and is locked against the old Kotlin `trim()` by the
/// exhaustive sweep in `ShareExportTest`. U+0085, U+180E, U+200B, U+2060 and
/// U+FEFF are deliberately absent.
fn is_kotlin_whitespace_unit(unit: u16) -> bool {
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

/// Removes leading and trailing units for which `is_trimmed` is true — the
/// exact shape of Kotlin `String.trim(predicate)` / `String.trim(vararg chars)`:
/// trim from both ends, never from the middle.
fn trim_units(units: &[u16], is_trimmed: impl Fn(u16) -> bool) -> &[u16] {
    let start = units
        .iter()
        .position(|&unit| !is_trimmed(unit))
        .unwrap_or(units.len());
    let end = units
        .iter()
        .rposition(|&unit| !is_trimmed(unit))
        .map_or(start, |index| index + 1);
    &units[start..end]
}

/// The exact old `shareFileName(title)` on UTF-16 code units.
///
/// Steps: replace the forbidden units, Kotlin `trim()`, `trim('.')`,
/// `take(70)` UTF-16 units, `ifBlank { "SimpleChat" }` — see the module
/// documentation. Total and panic-free; an empty result becomes `"SimpleChat"`.
/// The returned units may contain one unpaired surrogate when `take(70)` lands
/// inside a supplementary character; that is exactly what the old Kotlin
/// returned, and the JNI boundary writes these units into the Java `String`.
pub fn share_file_name_utf16(title: &[u16]) -> Vec<u16> {
    // 1. replace each forbidden unit with '_' (one '_' per matched unit)
    let replaced: Vec<u16> = title
        .iter()
        .map(|&unit| {
            if is_forbidden_file_name_unit(unit) {
                u16::from(b'_')
            } else {
                unit
            }
        })
        .collect();
    // 2. Kotlin String.trim(): leading/trailing Character.isWhitespace units
    let trimmed = trim_units(&replaced, is_kotlin_whitespace_unit);
    // 3. trim('.'): leading/trailing '.' units, after the whitespace trim
    let cleaned = trim_units(trimmed, |unit| unit == u16::from(b'.'));
    // 4. take(70): first 70 UTF-16 code units (may split a surrogate pair)
    let taken = if cleaned.len() > MAX_SHARE_FILE_NAME_UNITS {
        &cleaned[..MAX_SHARE_FILE_NAME_UNITS]
    } else {
        cleaned
    };
    // 5. ifBlank { "SimpleChat" }: every remaining unit is Kotlin whitespace
    if taken.iter().all(|&unit| is_kotlin_whitespace_unit(unit)) {
        return DEFAULT_SHARE_FILE_NAME.encode_utf16().collect();
    }
    taken.to_vec()
}

/// The old `shareFileName(title)` for a Rust string.
///
/// Exact for every result that is valid UTF-16. Because Rust `String` cannot
/// hold an unpaired surrogate, a `take(70)` cut inside a supplementary
/// character (e.g. 69 ASCII chars followed by an emoji) is represented as
/// U+FFFD here; [`share_file_name_utf16`] keeps the lone high surrogate the
/// old Kotlin produced, and the Android wrapper uses a surrogate-safe encoding
/// to preserve that unit through the UniFFI `String` boundary.
pub fn share_file_name(title: &str) -> String {
    let units: Vec<u16> = title.encode_utf16().collect();
    String::from_utf16_lossy(&share_file_name_utf16(&units))
}

/// The old `sharedPlainText(document, me, assistant, image)`, character for
/// character. See the module documentation for the exact formatting.
pub fn shared_plain_text(request: &ShareExportRequest) -> String {
    let mut out = String::new();
    out.push_str(&request.title);
    out.push('\n');
    for group in &request.groups {
        for message in &group.messages {
            // appendLine() then appendLine(role)
            out.push('\n');
            out.push_str(if message.role == USER_ROLE {
                &request.me
            } else {
                &request.assistant
            });
            out.push('\n');
            // appendLine(content)
            out.push_str(&message.content);
            out.push('\n');
            for attachment in &message.attachments {
                if attachment.is_image {
                    // appendLine("$image: ${attachment.name}") — name verbatim
                    out.push_str(&request.image);
                    out.push_str(": ");
                    out.push_str(&attachment.name);
                } else {
                    // appendLine("${attachment.name}\n${attachment.data}")
                    out.push_str(&attachment.name);
                    out.push('\n');
                    out.push_str(&attachment.data);
                }
                out.push('\n');
            }
        }
    }
    out
}

/// Replaces every `'\n'` and `'\r'` in `value` with a single space.
///
/// The old `value.replace('\n', ' ').replace('\r', ' ')`; used only for the
/// Markdown title and attachment names.
fn spaces_for_line_breaks(value: &str) -> String {
    value
        .chars()
        .map(|ch| if ch == '\n' || ch == '\r' { ' ' } else { ch })
        .collect()
}

/// Length of the Markdown code fence for a file attachment body.
///
/// The old `maxOf(3, Regex("`+").findAll(data).maxOfOrNull { it.value.length + 1 } ?: 3)`:
/// `longest run of '`' + 1`, but never below 3. With no backtick at all,
/// longest=0 → 3.
fn fence_length(data: &str) -> usize {
    let mut longest = 0usize;
    let mut current = 0usize;
    for byte in data.bytes() {
        if byte == b'`' {
            current += 1;
            if current > longest {
                longest = current;
            }
        } else {
            current = 0;
        }
    }
    (longest + 1).max(3)
}

/// The old `writeSharedMarkdown(document, writer, me, assistant, image)` as a
/// pure String-returning function, character for character. The caller appends
/// the returned string to its `Writer`. See the module documentation for the
/// exact formatting and the fence rule.
pub fn shared_markdown(request: &ShareExportRequest) -> String {
    let mut out = String::new();
    // "# " + title.replace('\n', ' ').replace('\r', ' ') + "\n\n"
    out.push_str("# ");
    out.push_str(&spaces_for_line_breaks(&request.title));
    out.push_str("\n\n");
    for (index, group) in request.groups.iter().enumerate() {
        // Separator per group index, even for empty groups.
        if index > 0 {
            out.push_str("---\n\n");
        }
        for message in &group.messages {
            // "## " + label + "\n\n"
            out.push_str("## ");
            out.push_str(if message.role == USER_ROLE {
                &request.me
            } else {
                &request.assistant
            });
            out.push_str("\n\n");
            // content + "\n\n" (verbatim, unconditional)
            out.push_str(&message.content);
            out.push_str("\n\n");
            for attachment in &message.attachments {
                let name = spaces_for_line_breaks(&attachment.name);
                if attachment.is_image {
                    // "> " + image + ": " + name + "\n\n"
                    out.push_str("> ");
                    out.push_str(&request.image);
                    out.push_str(": ");
                    out.push_str(&name);
                    out.push_str("\n\n");
                } else {
                    // "### " + name + "\n\n" + fence + "text\n"
                    //     + data + "\n" + fence + "\n\n"
                    let fence = "`".repeat(fence_length(&attachment.data));
                    out.push_str("### ");
                    out.push_str(&name);
                    out.push_str("\n\n");
                    out.push_str(&fence);
                    out.push_str("text\n");
                    out.push_str(&attachment.data);
                    out.push('\n');
                    out.push_str(&fence);
                    out.push_str("\n\n");
                }
            }
        }
    }
    out
}

/// Parses one `share_plain_text` request JSON and renders the complete plain
/// text (the old `sharedPlainText` output).
///
/// `None` for an invalid request: malformed JSON, a missing required field or
/// a wrong field type. The UniFFI `share_plain_text` entry point maps this to
/// `null` for Kotlin and `nil` for Swift.
pub fn shared_plain_text_from_json(request_json: &str) -> Option<String> {
    let request: ShareExportRequest = serde_json::from_str(request_json).ok()?;
    Some(shared_plain_text(&request))
}

/// Parses one `share_markdown` request JSON and renders the complete Markdown
/// document as a string (the old `writeSharedMarkdown` output).
///
/// `None` for an invalid request: malformed JSON, a missing required field or
/// a wrong field type. The UniFFI `share_markdown` entry point maps this to
/// `null` for Kotlin and `nil` for Swift.
pub fn shared_markdown_from_json(request_json: &str) -> Option<String> {
    let request: ShareExportRequest = serde_json::from_str(request_json).ok()?;
    Some(shared_markdown(&request))
}

#[cfg(test)]
mod tests {
    use super::*;

    // ── builders ──────────────────────────────────────────────────────────────

    fn image(name: &str, data: &str) -> ShareExportAttachment {
        ShareExportAttachment {
            is_image: true,
            name: name.to_string(),
            data: data.to_string(),
        }
    }

    fn file(name: &str, data: &str) -> ShareExportAttachment {
        ShareExportAttachment {
            is_image: false,
            name: name.to_string(),
            data: data.to_string(),
        }
    }

    fn message(
        role: &str,
        content: &str,
        attachments: Vec<ShareExportAttachment>,
    ) -> ShareExportMessage {
        ShareExportMessage {
            role: role.to_string(),
            content: content.to_string(),
            attachments,
        }
    }

    fn group(messages: Vec<ShareExportMessage>) -> ShareExportGroup {
        ShareExportGroup { messages }
    }

    // Deliberately NOT the "自然语言" of the UI: non-ASCII labels catch an
    // accidental label swap or an encoding round trip that loses code points.
    const ME: &str = "我";
    const ASSISTANT: &str = "AI";
    const IMAGE: &str = "图片附件";
    const DEFAULT_FILE_NAME: &str = "SimpleChat";

    fn request(title: &str, groups: Vec<Vec<ShareExportMessage>>) -> ShareExportRequest {
        ShareExportRequest {
            title: title.to_string(),
            groups: groups.into_iter().map(group).collect(),
            me: ME.to_string(),
            assistant: ASSISTANT.to_string(),
            image: IMAGE.to_string(),
        }
    }

    fn request_with_labels(
        title: &str,
        groups: Vec<Vec<ShareExportMessage>>,
        me: &str,
        assistant: &str,
        image: &str,
    ) -> ShareExportRequest {
        ShareExportRequest {
            title: title.to_string(),
            groups: groups.into_iter().map(group).collect(),
            me: me.to_string(),
            assistant: assistant.to_string(),
            image: image.to_string(),
        }
    }

    // ── file name helpers ────────────────────────────────────────────────────

    fn name_units(title: &str) -> Vec<u16> {
        share_file_name_utf16(&title.encode_utf16().collect::<Vec<u16>>())
    }

    /// Exact result as a Rust String; panics if the cut left a lone surrogate
    /// (those cases assert on the raw units instead).
    fn name(title: &str) -> String {
        String::from_utf16(&name_units(title)).expect("file name should be valid UTF-16")
    }

    /// All Kotlin/JVM whitespace code units for OpenJDK 21, from the probe
    /// that also backs the Kotlin sweep. Kept separate from the production
    /// predicate so the test is an independent oracle.
    const JVM_WHITESPACE: &[u16] = &[
        0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x001C, 0x001D, 0x001E, 0x001F, 0x0020, 0x00A0,
        0x1680, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009,
        0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000,
    ];

    const INVALID_FILE_NAME_CHARS: &[u16] = &[
        0x0022, 0x002A, 0x002F, 0x003A, 0x003C, 0x003E, 0x003F, 0x005C, 0x007C,
    ];

    // ── file name: fallback ──────────────────────────────────────────────────

    #[test]
    fn file_name_defaults_to_simple_chat_when_nothing_remains() {
        let long_dots = ".".repeat(80);
        let long_spaces = " ".repeat(200);
        for title in [
            "",
            " ",
            "\u{3000}\u{00A0}",
            ".",
            "...",
            " . . ",
            " \u{3000}.\u{2028}.\u{00A0} ",
            "\u{2028}\u{2029}\u{2007}",
            long_dots.as_str(),
            long_spaces.as_str(),
        ] {
            assert_eq!(name(title), DEFAULT_FILE_NAME, "title={title:?}");
        }
    }

    #[test]
    fn file_name_keeps_the_default_when_the_70_unit_cut_is_all_whitespace() {
        // After trim() the prefix starts with a non-whitespace unit, so a
        // non-blank trimmed result can never become blank through take(70)
        // alone; this locks that the `ifBlank` check runs after take(70) on
        // the final units and not on the untrimmed title.
        let title = format!("{}.{}", "a".repeat(69), " ".repeat(100));
        // trim -> 69 a + "." + spaces; trim('.') leaves the trailing spaces?
        // No: trim() removed the trailing spaces first, so trim('.') removes
        // the dot -> 69 a. Still not blank.
        assert_eq!(name(&title), "a".repeat(69));
        let title = format!(".{}x", " ".repeat(10));
        // trim() -> ".          x"; trim('.') -> "          x" (leading spaces
        // exposed by the dot trim are NOT trimmed again); not blank.
        assert_eq!(name(&title), format!("{}x", " ".repeat(10)));
    }

    // ── file name: replacement ───────────────────────────────────────────────

    #[test]
    fn file_name_replaces_each_forbidden_ascii_character_with_one_underscore() {
        assert_eq!(name("a\\b/c:d*e?f\"g<h>i|j"), "a_b_c_d_e_f_g_h_i_j");
        for &code in INVALID_FILE_NAME_CHARS {
            let title = format!("a{}b", char::from_u32(u32::from(code)).unwrap());
            assert_eq!(name(&title), "a_b", "U+{code:04X}");
            // Only that unit is replaced; a run of them is one '_' each.
            let run = format!(
                "x{}{}y",
                char::from_u32(u32::from(code)).unwrap(),
                char::from_u32(u32::from(code)).unwrap()
            );
            assert_eq!(name(&run), "x__y", "U+{code:04X} x2");
        }
    }

    #[test]
    fn file_name_replaces_all_ascii_control_characters_and_del() {
        // Java \p{Cntrl} without UNICODE_CHARACTER_CLASS: U+0000-U+001F and U+007F.
        for code in 0x0000u32..=0x001F {
            let ch = char::from_u32(code).unwrap();
            assert_eq!(name(&format!("a{ch}b")), "a_b", "control U+{code:04X}");
            assert_eq!(name(&format!("{ch}{ch}")), "__", "control run U+{code:04X}");
        }
        assert_eq!(name("a\u{007F}b"), "a_b");
        assert_eq!(name("\u{007F}\u{007F}"), "__");
    }

    #[test]
    fn file_name_keeps_c1_controls_because_default_java_cntrl_is_ascii_only() {
        // Verified on the test JDK: Kotlin's Regex(pattern) uses Pattern.compile
        // with no flags, so POSIX \p{Cntrl} matches only [\x00-\x1F\x7F].
        // U+0080-U+009F are Unicode Cc but are NOT matched by the old Kotlin
        // and therefore must pass through unchanged here. (With
        // UNICODE_CHARACTER_CLASS they would match; the old code never set it.)
        for code in 0x0080u32..=0x009F {
            let ch = char::from_u32(code).unwrap();
            let title = format!("a{ch}b");
            assert_eq!(name(&title), title, "C1 U+{code:04X} must be kept");
            let only = ch.to_string();
            assert_eq!(name(&only), only, "C1-only U+{code:04X} is not blank");
        }
        // U+0085 (NEL) is C1 and is also not Kotlin whitespace.
        assert_eq!(name("\u{0085}"), "\u{0085}");
        assert_eq!(name("\u{0085}a\u{0085}"), "\u{0085}a\u{0085}");
    }

    // ── file name: whitespace trim ───────────────────────────────────────────

    #[test]
    fn file_name_trims_every_kotlin_whitespace_unit_at_both_ends() {
        // Exclude ASCII controls: they are replaced with '_' before trim, so
        // they can never reach trim() from the title. That interaction is
        // covered by its own test below.
        for &unit in JVM_WHITESPACE {
            let ch = char::from_u32(u32::from(unit)).unwrap();
            if unit <= 0x20 || unit == 0x7F {
                continue;
            }
            let wrapped = format!("{ch}ab{ch}");
            assert_eq!(name(&wrapped), "ab", "trim U+{unit:04X}");
            // Internal whitespace is kept.
            let inner = format!("a{ch}b");
            assert_eq!(name(&inner), inner, "inner U+{unit:04X}");
        }
        // ASCII space (the only non-control ASCII whitespace left after replace).
        assert_eq!(name("  a b  "), "a b");
        assert_eq!(
            name("\u{3000}\u{00A0}\u{2003}a\u{2003}\u{00A0}\u{3000}"),
            "a"
        );
    }

    #[test]
    fn file_name_does_not_trim_non_whitespace_lookalikes() {
        // Not whitespace to Kotlin's Char.isWhitespace(): NEL, Mongolian vowel
        // separator, zero-width space, word joiner and BOM.
        for ch in ['\u{0085}', '\u{180E}', '\u{200B}', '\u{2060}', '\u{FEFF}'] {
            let wrapped = format!("{ch}ab{ch}");
            assert_eq!(
                name(&wrapped),
                wrapped,
                "U+{:04X} must not be trimmed",
                u32::from(ch)
            );
            let only = ch.to_string();
            assert_eq!(name(&only), only, "U+{:04X} is not blank", u32::from(ch));
        }
        assert_eq!(name("\u{FEFF}title\u{200B}"), "\u{FEFF}title\u{200B}");
        assert_eq!(name("\u{00AD}soft\u{00AD}"), "\u{00AD}soft\u{00AD}");
    }

    #[test]
    fn file_name_replaces_controls_before_trimming_so_they_become_underscores() {
        // '\t' and '\n' match \p{Cntrl}, so they are already '_' when trim runs.
        // Whitespace made only of ASCII controls becomes underscores and is
        // therefore no longer blank: the old expression answered "___", not
        // the "SimpleChat" fallback.
        assert_eq!(name("   \t\n\r "), "___");
        assert_eq!(name("\ta\n"), "_a_");
        assert_eq!(name(" a\t"), "a_");
        assert_eq!(name(" a \n "), "a _");
        assert_eq!(name("\r\n"), "__");
        assert_eq!(name(" \u{0000} "), "_");
        assert_eq!(name("\u{001F} \u{001C}"), "_ _");
        // The remaining whitespace (space) still trims around the underscores.
        assert_eq!(name("  \u{0000}a\u{0009}  "), "_a_");
    }

    // ── file name: dot trim ──────────────────────────────────────────────────

    #[test]
    fn file_name_trims_dots_only_after_the_whitespace_trim_and_only_at_the_ends() {
        assert_eq!(name("..title.."), "title");
        assert_eq!(name("...title"), "title");
        assert_eq!(name("title..."), "title");
        assert_eq!(name("..a..b.."), "a..b");
        assert_eq!(name(" .a. "), "a");
        assert_eq!(name(".a"), "a");
        assert_eq!(name("..."), DEFAULT_FILE_NAME);
        assert_eq!(name(" . . "), DEFAULT_FILE_NAME);
        // Dot trim exposes whitespace, but trim() already ran: " . " remains
        // and is not blank because of the dot.
        assert_eq!(name(".. . .."), " . ");
        assert_eq!(name(" . title . "), " title ");
        // ". ".repeat(80) -> trim() drops the final space -> trim('.') drops
        // the first and last dot -> 157 alternating units -> take(70) keeps 70.
        assert_eq!(name(&". ".repeat(80)), " .".repeat(35));
        // A dot trim does not touch other dot-like characters.
        assert_eq!(name("。title。"), "。title。");
        assert_eq!(name("\u{2024}title\u{2024}"), "\u{2024}title\u{2024}");
    }

    // ── file name: UTF-16 take(70) ───────────────────────────────────────────

    #[test]
    fn file_name_takes_exactly_70_utf16_units() {
        let seventy = "a".repeat(70);
        assert_eq!(name(&seventy), seventy);
        assert_eq!(name(&format!("{seventy}b")), seventy);
        assert_eq!(name(&format!("{seventy}bcd")), seventy);
        assert_eq!(name(&format!("{seventy} . ")), seventy);

        // 35 emoji = 70 UTF-16 units: fits exactly; the 36th unit is cut.
        let emoji70 = "😀".repeat(35);
        assert_eq!(emoji70.encode_utf16().count(), 70);
        assert_eq!(name(&emoji70), emoji70);
        assert_eq!(name(&format!("{emoji70}x")), emoji70);

        // 34 emoji + 3 ASCII = 71 units -> 34 emoji + 2 ASCII.
        let mixed = format!("{}abc", "😀".repeat(34));
        assert_eq!(mixed.encode_utf16().count(), 71);
        assert_eq!(name(&mixed), format!("{}ab", "😀".repeat(34)));
    }

    #[test]
    fn file_name_can_cut_through_a_supplementary_character_like_kotlin_take() {
        // 69 ASCII + emoji = 71 units; take(70) keeps the high surrogate only.
        let title = format!("{}😀", "a".repeat(69));
        assert_eq!(title.encode_utf16().count(), 71);
        let units = name_units(&title);
        assert_eq!(units.len(), 70);
        assert!(units[..69].iter().all(|&unit| unit == u16::from(b'a')));
        assert_eq!(units[69], 0xD83D, "kept the high surrogate of U+1F600");
        assert!(
            String::from_utf16(&units).is_err(),
            "result is deliberately not valid UTF-16"
        );
        // The &str wrapper cannot represent the lone surrogate and documents
        // U+FFFD as its lossy stand-in. The raw UTF-16 path uses the units above.
        assert_eq!(
            share_file_name(&title),
            format!("{}\u{FFFD}", "a".repeat(69))
        );

        // Same cut after trimming surrounding whitespace and dots.
        let padded = format!("  {}😀.  ", "a".repeat(69));
        // trim -> 69 a + emoji + '.'; trim('.') -> 69 a + emoji; take(70) -> lone high surrogate.
        assert_eq!(name_units(&padded), units);

        // 68 ASCII + emoji + 'b' = 71 units; take(70) keeps the full emoji.
        let complete = format!("{}😀b", "a".repeat(68));
        assert_eq!(complete.encode_utf16().count(), 71);
        assert_eq!(name(&complete), format!("{}😀", "a".repeat(68)));

        // A trailing low surrogate alone, and a high surrogate followed by
        // more BMP text, are preserved exactly as units (Kotlin trim/take do
        // not interpret them).
        assert_eq!(
            share_file_name_utf16(&[0x0020, 0xD83D, 0x0020]),
            vec![0xD83D],
        );
        assert_eq!(
            share_file_name_utf16(&[0xD83D, 0x0061, 0xDE00]),
            vec![0xD83D, 0x0061, 0xDE00],
        );
        // A lone surrogate is not whitespace: it is not trimmed and not blank.
        assert_eq!(share_file_name_utf16(&[0xDE00]), vec![0xDE00]);
    }

    #[test]
    fn file_name_take_counts_combining_marks_as_their_own_units() {
        // 40 x ("e" + combining acute) = 80 units -> first 70 units = 35 pairs.
        let composed = "e\u{301}".repeat(40);
        assert_eq!(composed.encode_utf16().count(), 80);
        assert_eq!(name(&composed), "e\u{301}".repeat(35));

        // 69 ASCII + 'e' + combining acute = 71 units -> the mark is cut.
        let split = format!("{}e\u{301}", "a".repeat(69));
        assert_eq!(split.encode_utf16().count(), 71);
        assert_eq!(name(&split), format!("{}e", "a".repeat(69)));

        // A fully composed string is never normalized: NFC and NFD differ.
        assert_eq!(name("e\u{301}"), "e\u{301}");
        assert_ne!(name("e\u{301}"), name("\u{00E9}"));
    }

    #[test]
    fn file_name_preserves_emoji_and_other_non_bmp_characters_below_the_limit() {
        let title = "  你好，世界 🌍 e\u{301} 𠀀 𐍈  ";
        assert_eq!(name(title), "你好，世界 🌍 e\u{301} 𠀀 𐍈");
        assert_eq!(name("😀😀😀"), "😀😀😀");
        assert_eq!(name("👨‍👩‍👧‍👦 family"), "👨‍👩‍👧‍👦 family");
    }

    #[test]
    fn file_name_full_legacy_example() {
        // The closing quote and the question mark are two separate matches, so
        // the trailing run is two underscores.
        assert_eq!(name("  我的/聊天: \"记录\"?  "), "我的_聊天_ _记录__");
        assert_eq!(
            name("Report: Q3/Q4*? \"draft\" <v2>|final\\"),
            "Report_ Q3_Q4__ _draft_ _v2__final_"
        );
        assert_eq!(name("  ..季度总结\u{3000}  "), "季度总结");
        assert_eq!(name(" . . "), DEFAULT_FILE_NAME);
        assert_eq!(name(".. . .."), " . ");
    }

    // ── file name: exhaustive BMP oracle ─────────────────────────────────────

    #[test]
    fn file_name_single_unit_behaviour_is_exact_for_every_bmp_code_unit() {
        // Independent oracle for a one-unit title, written from the Kotlin
        // steps rather than reusing the production predicates:
        //   forbidden (by the literal character set + ASCII Cc/DEL) -> "_"
        //   whitespace or '.' -> SimpleChat
        //   everything else (including C1 controls and lone surrogates) -> itself
        let whitespace: Vec<u16> = JVM_WHITESPACE.to_vec();
        for code in 0u32..=0xFFFF {
            let unit = code as u16;
            // Literal ASCII codes, so the surrogate range is covered without
            // trying to build a Rust `char` from an unpaired surrogate.
            let forbidden = matches!(
                code,
                0x5C | 0x2F | 0x3A | 0x2A | 0x3F | 0x22 | 0x3C | 0x3E | 0x7C
            ) || code <= 0x1F
                || code == 0x7F;
            let expected: Vec<u16> = if forbidden {
                vec![u16::from(b'_')]
            } else if code == u32::from(b'.') || whitespace.contains(&unit) {
                DEFAULT_FILE_NAME.encode_utf16().collect()
            } else {
                vec![unit]
            };
            assert_eq!(
                share_file_name_utf16(&[unit]),
                expected,
                "one-unit title U+{code:04X}"
            );
            // And in context: c + "a" + c. Forbidden -> "_a_"; whitespace or
            // '.' at the edges is trimmed -> "a"; otherwise kept verbatim.
            let expected_context: Vec<u16> = if forbidden {
                "_a_".encode_utf16().collect()
            } else if code == u32::from(b'.') || whitespace.contains(&unit) {
                "a".encode_utf16().collect()
            } else {
                vec![unit, u16::from(b'a'), unit]
            };
            assert_eq!(
                share_file_name_utf16(&[unit, u16::from(b'a'), unit]),
                expected_context,
                "wrapped title U+{code:04X}"
            );
        }
    }

    #[test]
    fn file_name_str_wrapper_agrees_with_utf16_for_every_scalar_bmp_title() {
        // Every BMP code point except surrogates (a Rust str cannot contain
        // lone surrogates): the lossy wrapper must equal the UTF-16 result.
        let whitespace: Vec<u16> = JVM_WHITESPACE.to_vec();
        for code in 0u32..=0xFFFF {
            if (0xD800..=0xDFFF).contains(&code) {
                continue;
            }
            let ch = char::from_u32(code).unwrap();
            let title = format!("{ch}a{ch}");
            let from_utf16 = String::from_utf16(&name_units(&title)).unwrap();
            assert_eq!(share_file_name(&title), from_utf16, "U+{code:04X}");
            // And the result never keeps a forbidden unit or an edge
            // whitespace/dot unit for non-fallback titles.
            let result = share_file_name(&title);
            if result != DEFAULT_FILE_NAME {
                let units: Vec<u16> = result.encode_utf16().collect();
                assert!(
                    !whitespace.contains(&units[0]) && units[0] != u16::from(b'.'),
                    "leading unit not trimmed for U+{code:04X}"
                );
                assert!(
                    !whitespace.contains(&units[units.len() - 1])
                        && units[units.len() - 1] != u16::from(b'.'),
                    "trailing unit not trimmed for U+{code:04X}"
                );
            }
        }
    }

    // ── plain text ───────────────────────────────────────────────────────────

    #[test]
    fn plain_text_matches_the_legacy_build_string_character_for_character() {
        let req = request(
            "标题\n第二行",
            vec![
                vec![
                    message(
                        "USER",
                        "问题\n第二行",
                        vec![
                            image("photo.png", "PRIVATE_IMAGE_BASE64"),
                            file("notes.txt", "文件内容\n第二行"),
                        ],
                    ),
                    message("ASSISTANT", "回答😀", vec![file("a.md", "```\ncode\n```")]),
                ],
                vec![message("ASSISTANT", "", vec![])],
            ],
        );
        assert_eq!(
            shared_plain_text(&req),
            concat!(
                "标题\n第二行\n",
                "\n我\n问题\n第二行\n",
                "图片附件: photo.png\n",
                "notes.txt\n文件内容\n第二行\n",
                "\nAI\n回答😀\n",
                "a.md\n```\ncode\n```\n",
                "\nAI\n\n",
            ),
        );
    }

    #[test]
    fn plain_text_empty_document_is_the_title_plus_one_newline() {
        assert_eq!(shared_plain_text(&request("", vec![])), "\n");
        assert_eq!(shared_plain_text(&request("Title", vec![])), "Title\n");
        assert_eq!(
            shared_plain_text(&request("Title", vec![vec![], vec![]])),
            "Title\n"
        );
        assert_eq!(
            shared_plain_text(&request(" ", vec![])),
            " \n",
            "title is verbatim in plain text"
        );
    }

    #[test]
    fn plain_text_ignores_group_boundaries_and_flattens_in_order() {
        let m1 = message("USER", "c1", vec![]);
        let m2 = message("ASSISTANT", "c2", vec![]);
        let flat = request("T", vec![vec![m1.clone(), m2.clone()]]);
        let split = request(
            "T",
            vec![vec![m1.clone()], vec![], vec![m2.clone()], vec![]],
        );
        let expected = "T\n\n我\nc1\n\nAI\nc2\n";
        assert_eq!(shared_plain_text(&flat), expected);
        assert_eq!(shared_plain_text(&split), expected);
        assert_eq!(shared_plain_text(&split), shared_plain_text(&flat));
    }

    #[test]
    fn plain_text_uses_the_user_label_only_for_the_exact_uppercase_user_role() {
        for role in [
            "ASSISTANT",
            "user",
            "User",
            "SYSTEM",
            "",
            " USER",
            "USER ",
            "USER\n",
        ] {
            let req = request("T", vec![vec![message(role, "c", vec![])]]);
            assert_eq!(
                shared_plain_text(&req),
                "T\n\nAI\nc\n",
                "role={role:?} must use the assistant label"
            );
        }
        let req = request("T", vec![vec![message("USER", "c", vec![])]]);
        assert_eq!(shared_plain_text(&req), "T\n\n我\nc\n");
    }

    #[test]
    fn plain_text_image_line_is_label_colon_name_and_never_image_data() {
        let req = request(
            "T",
            vec![vec![message(
                "USER",
                "c",
                vec![image("photo.png", "SECRET_IMAGE_BASE64`````")],
            )]],
        );
        let text = shared_plain_text(&req);
        assert_eq!(text, "T\n\n我\nc\n图片附件: photo.png\n");
        assert!(!text.contains("SECRET"));
        assert!(!text.contains("``"));
    }

    #[test]
    fn plain_text_file_line_is_name_newline_data_and_keeps_embedded_newlines() {
        let req = request(
            "T",
            vec![vec![message(
                "USER",
                "c",
                vec![
                    file("a\nb.txt", "line1\r\nline2"),
                    image("p\nq.png", "ignored"),
                ],
            )]],
        );
        assert_eq!(
            shared_plain_text(&req),
            "T\n\n我\nc\na\nb.txt\nline1\r\nline2\n图片附件: p\nq.png\n",
        );
    }

    #[test]
    fn plain_text_preserves_content_line_endings_and_trailing_newlines() {
        let req = request(
            "a\r\nb",
            vec![vec![
                message("USER", "a\n", vec![]),
                message("ASSISTANT", "\n\n", vec![]),
                message("USER", "no-newline", vec![file("f.txt", "")]),
            ]],
        );
        assert_eq!(
            shared_plain_text(&req),
            "a\r\nb\n\n我\na\n\n\nAI\n\n\n\n\n我\nno-newline\nf.txt\n\n",
        );
    }

    #[test]
    fn plain_text_empty_labels_and_labels_with_newlines_are_emitted_verbatim() {
        let req = request_with_labels(
            "T",
            vec![vec![
                message("USER", "u", vec![image("p.png", "")]),
                message("ASSISTANT", "a", vec![file("f.txt", "d")]),
            ]],
            "",
            "A\nB",
            "图\n片",
        );
        assert_eq!(
            shared_plain_text(&req),
            "T\n\n\nu\n图\n片: p.png\n\nA\nB\na\nf.txt\nd\n",
        );
    }

    #[test]
    fn plain_text_keeps_emoji_nul_and_combining_characters_verbatim() {
        let title = "😀\0e\u{301}";
        let content = "中\0文😀\u{200D}👩\u{200D}👩";
        let name = "😀\0.txt";
        let data = "d\0😀";
        let req = request(
            title,
            vec![vec![message("USER", content, vec![file(name, data)])]],
        );
        assert_eq!(
            shared_plain_text(&req),
            format!("{title}\n\n我\n{content}\n{name}\n{data}\n"),
        );
    }

    #[test]
    fn plain_text_large_body_is_not_truncated() {
        let body = "中文😀\n".repeat(20_000);
        let req = request("large", vec![vec![message("USER", &body, vec![])]]);
        let text = shared_plain_text(&req);
        assert_eq!(text.len(), "large\n\n我\n".len() + body.len() + 1);
        assert_eq!(text, format!("large\n\n我\n{body}\n"));
    }

    // ── Markdown ─────────────────────────────────────────────────────────────

    #[test]
    fn markdown_matches_the_legacy_writer_character_for_character() {
        let req = request(
            "标题\n第二行\r第三",
            vec![
                vec![
                    message(
                        "USER",
                        "问题\r\n**加粗**",
                        vec![
                            image("photo.png", "PRIVATE_IMAGE_BASE64"),
                            file("notes.txt", "````\noriginal"),
                        ],
                    ),
                    message("ASSISTANT", "# 回答\n\n```kt\ncode\n```", vec![]),
                ],
                vec![message("ASSISTANT", "", vec![file("empty.txt", "")])],
            ],
        );
        assert_eq!(
            shared_markdown(&req),
            concat!(
                "# 标题 第二行 第三\n\n",
                "## 我\n\n问题\r\n**加粗**\n\n",
                "> 图片附件: photo.png\n\n",
                "### notes.txt\n\n`````text\n````\noriginal\n`````\n\n",
                "## AI\n\n# 回答\n\n```kt\ncode\n```\n\n",
                "---\n\n",
                "## AI\n\n\n\n",
                "### empty.txt\n\n```text\n\n```\n\n",
            ),
        );
    }

    #[test]
    fn markdown_replaces_each_cr_and_lf_in_the_title_with_one_space() {
        assert_eq!(
            shared_markdown(&request("a\nb\rc\r\nd\n", vec![])),
            "# a b c  d \n\n"
        );
        assert_eq!(shared_markdown(&request("\n", vec![])), "#  \n\n");
        assert_eq!(shared_markdown(&request("", vec![])), "# \n\n");
        // Only CR and LF: tabs, NBSP and emoji stay.
        assert_eq!(
            shared_markdown(&request("\t😀\u{00A0}", vec![])),
            "# \t😀\u{00A0}\n\n",
        );
    }

    #[test]
    fn markdown_empty_document_is_just_the_title_heading() {
        assert_eq!(shared_markdown(&request("Title", vec![])), "# Title\n\n");
        assert_eq!(
            shared_markdown(&request("Title", vec![vec![]])),
            "# Title\n\n",
            "an empty first group adds neither separator nor message",
        );
    }

    #[test]
    fn markdown_emits_the_separator_for_every_group_after_the_first_even_when_empty() {
        let m1 = message("USER", "c1", vec![]);
        let m2 = message("ASSISTANT", "c2", vec![]);
        // Empty middle group: separator before it and before the group after it.
        assert_eq!(
            shared_markdown(&request(
                "T",
                vec![vec![m1.clone()], vec![], vec![m2.clone()]]
            )),
            "# T\n\n## 我\n\nc1\n\n---\n\n---\n\n## AI\n\nc2\n\n",
        );
        // Empty first group still causes the second group to be preceded by ---.
        assert_eq!(
            shared_markdown(&request("T", vec![vec![], vec![m2.clone()]])),
            "# T\n\n---\n\n## AI\n\nc2\n\n",
        );
        // Empty last group still emits its trailing separator (nothing else).
        assert_eq!(
            shared_markdown(&request("T", vec![vec![m1.clone()], vec![]])),
            "# T\n\n## 我\n\nc1\n\n---\n\n",
        );
        // Two empty groups after a message: two separators.
        assert_eq!(
            shared_markdown(&request("T", vec![vec![m1], vec![], vec![]])),
            "# T\n\n## 我\n\nc1\n\n---\n\n---\n\n",
        );
    }

    #[test]
    fn markdown_replaces_newlines_in_attachment_names_in_both_branches_only() {
        let name = "a\nb\rc\r\nd";
        let req = request(
            "T",
            vec![vec![message(
                "USER",
                "x\r\ny\n",
                vec![image(name, "ignored"), file(name, "body\nline")],
            )]],
        );
        assert_eq!(
            shared_markdown(&req),
            concat!(
                "# T\n\n## 我\n\nx\r\ny\n\n\n",
                "> 图片附件: a b c  d\n\n",
                "### a b c  d\n\n```text\nbody\nline\n```\n\n",
            ),
        );
        // Message bodies keep CR/LF; the title test above already covers title.
        assert!(shared_markdown(&req).contains("x\r\ny\n\n"));
    }

    #[test]
    fn markdown_fence_is_max_of_three_and_longest_backtick_run_plus_one() {
        // (body, expected number of backticks in each fence)
        let run20 = "`".repeat(20);
        let cases: &[(&str, usize)] = &[
            ("", 3),
            ("plain body", 3),
            ("`", 3),
            ("``", 3),
            ("```", 4),
            ("````", 5),
            ("`````", 6),
            ("a`b``c```d````e", 5),
            ("```\n````\n```", 5),
            ("````x```", 5),
            (run20.as_str(), 21),
            ("prefix ``````` suffix", 8),
            ("`` no close", 3),
            ("no open ``", 3),
        ];
        for &(body, count) in cases {
            assert_eq!(fence_length(body), count, "fence_length({body:?})");
            let fence = "`".repeat(count);
            let req = request(
                "T",
                vec![vec![message("ASSISTANT", "c", vec![file("f.txt", body)])]],
            );
            assert_eq!(
                shared_markdown(&req),
                format!("# T\n\n## AI\n\nc\n\n### f.txt\n\n{fence}text\n{body}\n{fence}\n\n"),
                "body={body:?}",
            );
        }
        // One helper per attachment: a short run in one body never leaks into
        // the next body's fence.
        let req = request(
            "T",
            vec![vec![message(
                "ASSISTANT",
                "c",
                vec![file("a.txt", "```"), file("b.txt", "plain")],
            )]],
        );
        assert_eq!(
            shared_markdown(&req),
            "# T\n\n## AI\n\nc\n\n### a.txt\n\n````text\n```\n````\n\n### b.txt\n\n```text\nplain\n```\n\n",
        );
    }

    #[test]
    fn markdown_file_attachment_newline_layout_is_unconditional() {
        // Empty body: fence + "text\n" + "" + "\n" + fence + "\n\n".
        assert_eq!(
            shared_markdown(&request(
                "T",
                vec![vec![message("ASSISTANT", "c", vec![file("f.txt", "")])]],
            )),
            "# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\n\n```\n\n",
        );
        // Body ending in '\n' gets one more '\n' before the closing fence.
        assert_eq!(
            shared_markdown(&request(
                "T",
                vec![vec![message(
                    "ASSISTANT",
                    "c",
                    vec![file("f.txt", "abc\n")]
                )]],
            )),
            "# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\nabc\n\n```\n\n",
        );
        // Body made only of newlines: data + the unconditional '\n'.
        assert_eq!(
            shared_markdown(&request(
                "T",
                vec![vec![message("ASSISTANT", "c", vec![file("f.txt", "\n\n")])]],
            )),
            "# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\n\n\n\n```\n\n",
        );
        // Body beginning with a newline, and CRLF kept verbatim in the body.
        assert_eq!(
            shared_markdown(&request(
                "T",
                vec![vec![message(
                    "ASSISTANT",
                    "c",
                    vec![file("f.txt", "\r\nabc")]
                )]],
            )),
            "# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\n\r\nabc\n```\n\n",
        );
    }

    #[test]
    fn markdown_uses_the_user_label_only_for_the_exact_uppercase_user_role() {
        for role in ["ASSISTANT", "user", "User", "SYSTEM", "", " USER", "USER "] {
            let req = request(
                "T",
                vec![vec![message(role, "c", vec![file("f.txt", "d")])]],
            );
            assert_eq!(
                shared_markdown(&req),
                "# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\nd\n```\n\n",
                "role={role:?} must use the assistant label"
            );
        }
        let req = request("T", vec![vec![message("USER", "c", vec![])]]);
        assert_eq!(shared_markdown(&req), "# T\n\n## 我\n\nc\n\n");
    }

    #[test]
    fn markdown_image_reference_uses_the_image_label_and_never_image_data() {
        let req = request_with_labels(
            "T",
            vec![vec![message(
                "USER",
                "c",
                vec![image("photo.png", "SECRET_IMAGE_BASE64```")],
            )]],
            "Me\nX",
            "A\nB",
            "图\n片",
        );
        let markdown = shared_markdown(&req);
        assert_eq!(markdown, "# T\n\n## Me\nX\n\nc\n\n> 图\n片: photo.png\n\n",);
        assert!(!markdown.contains("SECRET"));
        assert!(!markdown.contains("``"));
        // An image attachment's data never influences a fence either.
        let with_backticks = request(
            "T",
            vec![vec![message(
                "USER",
                "c",
                vec![image("photo.png", "``````````")],
            )]],
        );
        assert_eq!(
            shared_markdown(&with_backticks),
            "# T\n\n## 我\n\nc\n\n> 图片附件: photo.png\n\n"
        );
    }

    #[test]
    fn markdown_multiple_attachments_keep_order_and_emit_their_own_sections() {
        let req = request(
            "T",
            vec![vec![message(
                "ASSISTANT",
                "body",
                vec![
                    image("first.png", ""),
                    file("second.txt", "two"),
                    file("third.txt", "```"),
                    image("fourth.png", ""),
                ],
            )]],
        );
        assert_eq!(
            shared_markdown(&req),
            concat!(
                "# T\n\n## AI\n\nbody\n\n",
                "> 图片附件: first.png\n\n",
                "### second.txt\n\n```text\ntwo\n```\n\n",
                "### third.txt\n\n````text\n```\n````\n\n",
                "> 图片附件: fourth.png\n\n",
            ),
        );
    }

    #[test]
    fn markdown_keeps_emoji_nul_and_combining_content_verbatim() {
        let title = "😀\0e\u{301}";
        let content = "中\0文😀\u{200D}👩\u{200D}👩\r\n";
        let name = "😀\0.txt";
        let data = "d\0😀";
        let req = request(
            title,
            vec![vec![message("USER", content, vec![file(name, data)])]],
        );
        assert_eq!(
            shared_markdown(&req),
            format!("# {title}\n\n## 我\n\n{content}\n\n### {name}\n\n```text\n{data}\n```\n\n"),
        );
    }

    #[test]
    fn markdown_large_body_is_not_truncated() {
        let body = "中文😀\n".repeat(20_000);
        let req = request("large", vec![vec![message("USER", &body, vec![])]]);
        let markdown = shared_markdown(&req);
        assert_eq!(markdown, format!("# large\n\n## 我\n\n{body}\n\n"));
    }

    // ── wire DTO ─────────────────────────────────────────────────────────────

    #[test]
    fn request_deserializes_from_the_camel_case_wire_contract_and_ignores_unknown_fields() {
        let json = concat!(
            r#"{"futureTop":1,"title":"Title","groups":[{"futureGroup":true,"messages":["#,
            r#"{"futureMessage":1,"role":"USER","content":"Question","attachments":["#,
            r#"{"isImage":false,"name":"notes.txt","data":"file body","futureAttachment":1},"#,
            r#"{"isImage":true,"name":"photo.png","data":"","futureAttachment":2}"#,
            r#"]}]}],"me":"我","assistant":"AI","image":"图片附件","future":true}"#,
        );
        let req: ShareExportRequest = serde_json::from_str(json).expect("valid request");
        assert_eq!(
            req,
            request(
                "Title",
                vec![vec![message(
                    "USER",
                    "Question",
                    vec![file("notes.txt", "file body"), image("photo.png", "")],
                )]],
            ),
        );
        assert_eq!(
            shared_plain_text(&req),
            "Title\n\n我\nQuestion\nnotes.txt\nfile body\n图片附件: photo.png\n",
        );
        assert_eq!(
            shared_markdown(&req),
            "# Title\n\n## 我\n\nQuestion\n\n### notes.txt\n\n```text\nfile body\n```\n\n> 图片附件: photo.png\n\n",
        );
    }

    #[test]
    fn request_rejects_missing_required_fields_and_wrong_types() {
        for bad in [
            "{}",
            // missing title
            r#"{"groups":[],"me":"M","assistant":"A","image":"I"}"#,
            // missing groups
            r#"{"title":"T","me":"M","assistant":"A","image":"I"}"#,
            // missing me / assistant / image
            r#"{"title":"T","groups":[],"assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[],"me":"M","image":"I"}"#,
            r#"{"title":"T","groups":[],"me":"M","assistant":"A"}"#,
            // wrong types
            r#"{"title":1,"groups":[],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":{},"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[{"messages":{}}],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c"}]}],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":"no","name":"n","data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":false,"name":1,"data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
            // snake_case is not the wire contract
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"is_image":false,"name":"n","data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
        ] {
            assert!(
                serde_json::from_str::<ShareExportRequest>(bad).is_err(),
                "must reject: {bad}"
            );
        }
    }

    #[test]
    fn request_serializes_with_camel_case_and_the_documented_field_order() {
        let req = request(
            "Title",
            vec![vec![message(
                "USER",
                "c",
                vec![image("p.png", ""), file("f.txt", "d")],
            )]],
        );
        let json = serde_json::to_string(&req).unwrap();
        assert_eq!(
            json,
            concat!(
                r#"{"title":"Title","groups":[{"messages":[{"role":"USER","content":"c","attachments":["#,
                r#"{"isImage":true,"name":"p.png","data":""},"#,
                r#"{"isImage":false,"name":"f.txt","data":"d"}"#,
                r#"]}]}],"me":"我","assistant":"AI","image":"图片附件"}"#,
            ),
        );
        let round_trip: ShareExportRequest = serde_json::from_str(&json).unwrap();
        assert_eq!(round_trip, req);
    }
}
