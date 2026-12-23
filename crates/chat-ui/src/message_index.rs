//! Message-index entries (`§34`): the whole derivation of one index snapshot in
//! a single stateless pure function.
//!
//! Before this module the snapshot was assembled by three pieces:
//!
//! ```text
//! MessageIndexModel.buildMessageIndexEntries  → per-row bit flags, then mapped
//!                                               the returned indices back to
//!                                               `UiMessage`s
//! chat-ui::outline::sections via indexSections → USER filter, deletedNavigation
//!                                               exclusion, favourite attribution
//!                                               and the negative/starred encoding
//! MessageIndexModel.messageIndexPreview        → body trim / 240-unit cut /
//!                                               attachment placeholders
//! ```
//!
//! They are now one pure derivation — [`message_index_entries`] — reached from
//! Kotlin through the stateless JNI function
//! `NativeCore.messageIndexEntries(requestJson)`: no handle, no registry, no
//! retained state, safe from any thread and safe to call concurrently. The
//! nine stateful JNI registries stay nine. Kotlin keeps the `UiMessage` payload
//! and only maps the returned entries back to `MessageIndexEntry`s.
//!
//! Section selection and favourite attribution are still delegated to
//! [`crate::outline::sections`], so the old `outline::sections` /
//! `indexSections` path stays a thin, unchanged view of the same rules.
//!
//! # Wire format (camelCase, fixed and covered by tests)
//!
//! Request ([`MessageIndexEntriesRequest`]):
//!
//! ```json
//! {
//!   "messages": [
//!     {
//!       "id": "u1",
//!       "role": "USER",
//!       "content": " 第一问 ",
//!       "deletedNavigation": false,
//!       "attachments": [{"isImage": true, "name": "a.png"}]
//!     }
//!   ],
//!   "favoriteIds": ["a2"],
//!   "labels": {
//!     "empty": "（无内容）",
//!     "attachments": "（附件 {count}）",
//!     "image": "（图片）",
//!     "file": "（文件·{name}）"
//!   }
//! }
//! ```
//!
//! - `messages` is the visible branch in conversation order. `role` is the
//!   Kotlin `MessageRole.name` (`"USER"` / `"ASSISTANT"`); **only the exact
//!   string `"USER"`** opens a chapter — `"ASSISTANT"`, a lowercase `"user"`
//!   or any unknown future role behaves as an assistant message. `content` is
//!   `UiMessage.content` verbatim; `deletedNavigation` is
//!   `UiMessage.deletedNavigation`. `attachments` carries **only** the two
//!   fields the preview reads: `isImage` (`Attachment.isImage`) and `name`
//!   (`Attachment.name`). Attachment bytes / text bodies never cross the
//!   bridge.
//! - `favoriteIds` is the set of favourited message ids, in any order
//!   (membership only; duplicates and ids not present in `messages` are
//!   ignored).
//! - `labels` carries the already-localized strings resolved in Kotlin from
//!   [`IndexLabels`]. Rust never touches Android Resources. `empty` and `image`
//!   are **final strings**; `attachments` and `file` are **templates** in which
//!   Rust substitutes the reserved placeholders `{count}` and `{name}`
//!   (see below).
//!
//! Response ([`MessageIndexEntriesResponse`]):
//!
//! ```json
//! {"entries":[{"id":"u1","index":0,"preview":"第一问","favorited":true}]}
//! ```
//!
//! One entry per visible user message, in input order: `id` echoes that
//! message's id, `index` is its index in the request's `messages` (Kotlin maps
//! back to the original `UiMessage` by index, so duplicate ids can never attach
//! an entry to the wrong object), `preview` is the final preview text and
//! `favorited` says whether the chapter carries a favourite badge.
//!
//! Unknown request fields are ignored at every nesting level (forward
//! compatibility). A missing required field, a wrong field type or malformed
//! JSON is a deserialization error; the JNI entry point answers Java `null` for
//! those and never panics.
//!
//! # Section and favourite rules (identical to the old `outline::sections`)
//!
//! - Only a visible (not `deletedNavigation`) exact-`"USER"` message becomes a
//!   chapter. Assistant messages, unknown roles and hidden prompts are never
//!   listed.
//! - A favourited user message marks its own chapter.
//! - A favourited assistant message marks the nearest preceding visible user
//!   chapter (the chapter whose section it sits in). A favourite on an
//!   assistant before the first chapter, after a deleted prompt, or on a
//!   `deletedNavigation` assistant is ignored.
//! - A `deletedNavigation` user message is a section boundary but not a jump
//!   target: it ends the preceding section (replies after it are not attributed
//!   to the earlier question), it does not mark the preceding chapter even when
//!   it is itself favourited, and it is not listed. This mirrors
//!   `outline::sections`' `active = !row.hidden` line for line.
//! - `index` is the input index, so at most one entry can exist per message and
//!   the indices strictly increase; index `0` can be favourited (the old
//!   `!index` encoding made that `-1`, which Kotlin inverted back to `0`).
//!
//! # Preview rules (identical to the old Kotlin `messageIndexPreview`)
//!
//! ```text
//! text = content.take(240).trim()          // Kotlin take on UTF-16 units
//! if text is not empty: text              // body always wins over attachments
//! else if attachments is empty: labels.empty
//! else if attachments.size > 1: labels.attachments with {count} = size
//! else if attachments[0].isImage: labels.image
//! else: labels.file with {name} = attachments[0].name
//! ```
//!
//! Exact points:
//!
//! - **`take(240)` counts UTF-16 code units and happens before `trim()`**:
//!   a supplementary character costs two units; whitespace inside the first
//!   240 units is trimmed from both ends; a body whose first 240 units are all
//!   whitespace counts as no body (so later text is never seen and the
//!   attachment / empty placeholder wins); trimming never truncates below the
//!   240-unit window (the final preview may be up to 240 units).
//! - **Whitespace is Kotlin/JVM `String.trim()`**: `Char.isWhitespace()` =
//!   `Character.isWhitespace(ch) || Character.isSpaceChar(ch)`, i.e. U+0009–U+000D,
//!   U+001C–U+001F, U+0020, U+00A0, U+1680, U+2000–U+200A, U+2028, U+2029,
//!   U+202F, U+205F and U+3000. U+0085 (NEL), U+180E, U+200B (ZWSP),
//!   U+2060 (word joiner) and U+FEFF (BOM) are **not** whitespace to Kotlin and
//!   are kept. The set is the same one `share_export` uses and is locked by an
//!   exhaustive U+0000–U+FFFF sweep in the tests below.
//! - Multiline bodies keep their internal newlines and runs of whitespace;
//!   only the ends are trimmed. The UI still renders one line (`maxLines = 1`).
//! - A body wins over any attachment, even when it is a single image or file.
//! - `attachments.size > 1` uses the count template for any mix of images and
//!   files (2, 3, …); exactly one image uses the image label; exactly one file
//!   uses the file template with its `name`; no attachments and no body uses
//!   the empty label.
//! - A body that is empty after trim and has no attachments uses `labels.empty`.
//!
//! ## Label templates
//!
//! `labels.attachments` and `labels.file` are templates resolved by Kotlin:
//! every literal `{count}` in `attachments` becomes the decimal attachment count
//! and every literal `{name}` in `file` becomes the attachment name. The
//! substitution is a plain, non-recursive replacement of the placeholder in
//! the template only: an attachment name that itself contains `{count}` or
//! `{name}` is inserted verbatim, a `{name}` inside the count template is not
//! expanded, and a template that does not contain its placeholder is emitted
//! verbatim (which matches the old fixed-string label lambdas). `{count}` and
//! `{name}` are therefore reserved placeholders in those two templates;
//! `empty` and `image` are final strings and are never rewritten.
//!
//! Kotlin keeps `MessageIndexLabels`' lambda API and derives the two templates
//! by probing the lambdas with sentinel arguments (`attachments(Int.MIN_VALUE)`
//! and `file("{name}")`), so the default localized `Res.get` strings and every
//! literal interpolation lambda in the tests produce the exact templates. The
//! boundary of that contract is documented in `MessageIndexModel.kt`.
//!
//! # Boundaries
//!
//! - Truncation happens on UTF-16 code units. If the 240-unit cut lands inside
//!   a supplementary character the old Kotlin kept an unpaired high surrogate,
//!   which cannot exist in a Rust `String` or UTF-8 JSON. This JSON path —
//!   like every other JSON-based Rust derivation — substitutes U+FFFD for that
//!   lone surrogate (`String::from_utf16_lossy`). Input that itself carries
//!   unpaired surrogates is likewise normalized to U+FFFD by the bridge; real
//!   text is valid Unicode and unaffected.
//! - Attachment `data` (base64 image bytes / text file bodies) is never read
//!   or transferred; only `isImage` and `name` matter for the placeholder.

use crate::chat_presentation::USER_ROLE;
use crate::outline::{sections, Row};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;

/// Maximum number of **UTF-16 code units** of `content` inspected for a
/// preview, before trimming — the old Kotlin `PreviewSourceChars = 240`.
pub const PREVIEW_SOURCE_UNITS: usize = 240;

/// Placeholder in `labels.attachments` replaced by the decimal attachment count.
pub const COUNT_PLACEHOLDER: &str = "{count}";

/// Placeholder in `labels.file` replaced by the single attachment's name.
pub const NAME_PLACEHOLDER: &str = "{name}";

/// One attachment reduced to the fields the preview reads. `data` never crosses
/// the bridge.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IndexAttachment {
    /// `Attachment.isImage` (`kind == Attachment.Kind.IMAGE`).
    pub is_image: bool,
    /// `Attachment.name`; used verbatim as `{name}` for a single file.
    pub name: String,
}

/// One chat message reduced to the fields the message-index derivation reads.
///
/// `role` is compared verbatim against the exact `"USER"` string; every other
/// value behaves like an assistant message. `content` is the full body: the
/// 240-unit cut and the trim happen here, in Rust.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IndexMessage {
    /// `UiMessage.id`; echoed on the entry.
    pub id: String,
    /// `MessageRole.name`; only the exact `"USER"` opens a chapter.
    pub role: String,
    /// `UiMessage.content` verbatim.
    pub content: String,
    /// `UiMessage.deletedNavigation`; hidden rows are never chapters and end
    /// the preceding section.
    pub deleted_navigation: bool,
    /// `UiMessage.attachments`, projected to `isImage` + `name` only.
    pub attachments: Vec<IndexAttachment>,
}

/// Localized preview labels resolved by Kotlin before the call.
///
/// `empty` and `image` are final strings. `attachments` and `file` are
/// templates whose reserved `{count}` / `{name}` placeholders Rust substitutes.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IndexLabels {
    /// Final label for a message with no body and no attachments.
    pub empty: String,
    /// Count template: every `{count}` becomes the decimal attachment count.
    pub attachments: String,
    /// Final label for a single image attachment.
    pub image: String,
    /// File template: every `{name}` becomes the single attachment's name.
    pub file: String,
}

/// Request of [`message_index_entries`]; field order is the wire order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageIndexEntriesRequest {
    /// Visible branch in conversation order.
    pub messages: Vec<IndexMessage>,
    /// Favourited message ids; membership only, order and duplicates irrelevant.
    pub favorite_ids: Vec<String>,
    /// Kotlin-resolved localized labels / templates.
    pub labels: IndexLabels,
}

/// One message-index entry: a visible user message in input order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageIndexEntry {
    /// `UiMessage.id` of the chapter; equals `messages[index].id`.
    pub id: String,
    /// Index of the chapter in the request's `messages`.
    pub index: usize,
    /// Final preview text (body, or the matching attachment / empty label).
    pub preview: String,
    /// `true` when this chapter carries a favourite badge — either the user
    /// message itself is favourited or a non-hidden reply in its section is.
    pub favorited: bool,
}

/// Response of [`message_index_entries`], entries in input order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageIndexEntriesResponse {
    pub entries: Vec<MessageIndexEntry>,
}

/// Derives the complete message-index snapshot for one request.
///
/// Pure and total: same request, same response; no state, no I/O. Only the
/// exact `"USER"` role opens a chapter, `deletedNavigation` rows are excluded
/// and break the preceding section, and favourite badges are attributed by
/// [`crate::outline::sections`]. Preview text follows the old Kotlin rules
/// documented at module level.
pub fn message_index_entries(request: &MessageIndexEntriesRequest) -> MessageIndexEntriesResponse {
    let favorites: HashSet<&str> = request.favorite_ids.iter().map(String::as_str).collect();
    let rows = request.messages.iter().map(|message| Row {
        heading: message.role == USER_ROLE,
        hidden: message.deleted_navigation,
        starred: favorites.contains(message.id.as_str()),
    });
    let entries = sections(rows)
        .into_iter()
        .map(|section| {
            // `outline::sections` only ever yields in-range indices of rows
            // that were passed in, so this lookup cannot panic.
            let message = &request.messages[section.index];
            MessageIndexEntry {
                id: message.id.clone(),
                index: section.index,
                preview: preview(message, &request.labels),
                favorited: section.starred,
            }
        })
        .collect();
    MessageIndexEntriesResponse { entries }
}

/// The old `messageIndexPreview` exactly: body first, then the attachment /
/// empty placeholder. See the module documentation for the rules.
fn preview(message: &IndexMessage, labels: &IndexLabels) -> String {
    let body = preview_body(&message.content);
    if !body.is_empty() {
        return body;
    }
    match message.attachments.as_slice() {
        [] => labels.empty.clone(),
        [only] if only.is_image => labels.image.clone(),
        [only] => fill(&labels.file, NAME_PLACEHOLDER, &only.name),
        many => fill(
            &labels.attachments,
            COUNT_PLACEHOLDER,
            &many.len().to_string(),
        ),
    }
}

/// `content.take(240).trim()` on UTF-16 code units, then lossy UTF-8.
///
/// `take` counts UTF-16 units exactly like Kotlin, so a supplementary
/// character costs two and a cut may land inside a surrogate pair; the lone
/// surrogate that the old Kotlin kept cannot be represented in a Rust `String`,
/// so it becomes U+FFFD here (documented boundary).
fn preview_body(content: &str) -> String {
    let units: Vec<u16> = content.encode_utf16().take(PREVIEW_SOURCE_UNITS).collect();
    let trimmed = trim_kotlin_whitespace(&units);
    String::from_utf16_lossy(trimmed)
}

/// Plain, non-recursive placeholder substitution. `value` is inserted verbatim;
/// anything placeholder-like inside it is never re-scanned.
fn fill(template: &str, placeholder: &str, value: &str) -> String {
    template.replace(placeholder, value)
}

/// Removes leading and trailing UTF-16 units for which
/// [`is_kotlin_whitespace_unit`] is true — the exact shape of Kotlin
/// `String.trim(predicate)`: both ends, never the middle.
fn trim_kotlin_whitespace(units: &[u16]) -> &[u16] {
    let start = units
        .iter()
        .position(|&unit| !is_kotlin_whitespace_unit(unit))
        .unwrap_or(units.len());
    let end = units
        .iter()
        .rposition(|&unit| !is_kotlin_whitespace_unit(unit))
        .map_or(start, |index| index + 1);
    &units[start..end]
}

/// True if Kotlin/JVM `Char.isWhitespace()` is true for this UTF-16 unit.
///
/// `Char.isWhitespace()` is `Character.isWhitespace(ch) || Character.isSpaceChar(ch)`.
/// This is the same complete BMP set as `share_export::is_kotlin_whitespace_unit`
/// (private there); the exhaustive U+0000–U+FFFF sweep in the tests below locks
/// it against the old Kotlin `trim()`. U+0085, U+180E, U+200B, U+2060 and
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

#[cfg(test)]
mod tests {
    use super::*;

    fn zh_labels() -> IndexLabels {
        IndexLabels {
            empty: "（无内容）".into(),
            attachments: "（附件 {count}）".into(),
            image: "（图片）".into(),
            file: "（文件·{name}）".into(),
        }
    }

    fn user(id: &str, content: &str) -> IndexMessage {
        IndexMessage {
            id: id.into(),
            role: "USER".into(),
            content: content.into(),
            deleted_navigation: false,
            attachments: Vec::new(),
        }
    }

    fn assistant(id: &str, content: &str) -> IndexMessage {
        IndexMessage {
            id: id.into(),
            role: "ASSISTANT".into(),
            content: content.into(),
            deleted_navigation: false,
            attachments: Vec::new(),
        }
    }

    fn hidden(mut message: IndexMessage) -> IndexMessage {
        message.deleted_navigation = true;
        message
    }

    fn with(mut message: IndexMessage, attachments: Vec<IndexAttachment>) -> IndexMessage {
        message.attachments = attachments;
        message
    }

    fn image(name: &str) -> IndexAttachment {
        IndexAttachment {
            is_image: true,
            name: name.into(),
        }
    }

    fn file(name: &str) -> IndexAttachment {
        IndexAttachment {
            is_image: false,
            name: name.into(),
        }
    }

    fn run(
        messages: Vec<IndexMessage>,
        favorite_ids: &[&str],
        labels: &IndexLabels,
    ) -> Vec<MessageIndexEntry> {
        message_index_entries(&MessageIndexEntriesRequest {
            messages,
            favorite_ids: favorite_ids.iter().map(|id| (*id).to_string()).collect(),
            labels: labels.clone(),
        })
        .entries
    }

    fn entries(messages: Vec<IndexMessage>, favorite_ids: &[&str]) -> Vec<MessageIndexEntry> {
        run(messages, favorite_ids, &zh_labels())
    }

    fn preview_of(message: &IndexMessage) -> String {
        preview(message, &zh_labels())
    }

    fn entry(id: &str, index: usize, preview: &str, favorited: bool) -> MessageIndexEntry {
        MessageIndexEntry {
            id: id.into(),
            index,
            preview: preview.into(),
            favorited,
        }
    }

    // ── preview text ────────────────────────────────────────────────────────

    #[test]
    fn body_text_wins_over_attachments_and_is_trimmed() {
        let message = with(
            user("u", "  看这张  "),
            vec![image("a.png"), file("设定.md")],
        );
        assert_eq!(preview_of(&message), "看这张");
        let message = with(user("u", "body"), vec![image("a.png")]);
        assert_eq!(preview_of(&message), "body");
    }

    #[test]
    fn a_single_image_uses_the_image_label() {
        assert_eq!(
            preview_of(&with(user("u", ""), vec![image("a.png")])),
            "（图片）"
        );
        assert_eq!(
            preview_of(&with(user("u", ""), vec![image("photo.jpg")])),
            "（图片）"
        );
    }

    #[test]
    fn several_attachments_use_the_count_template_for_any_mix() {
        assert_eq!(
            preview_of(&with(user("u", ""), vec![image("a.png"), file("a.md")])),
            "（附件 2）"
        );
        assert_eq!(
            preview_of(&with(
                user("u", ""),
                vec![image("a.png"), file("a.md"), file("b.md")]
            )),
            "（附件 3）"
        );
        assert_eq!(
            preview_of(&with(
                user("u", ""),
                vec![file("a.md"), file("b.md"), file("c.md"), file("d.md")]
            )),
            "（附件 4）"
        );
    }

    #[test]
    fn a_single_file_uses_the_file_template_with_its_name() {
        assert_eq!(
            preview_of(&with(user("u", ""), vec![file("设定.md")])),
            "（文件·设定.md）"
        );
        assert_eq!(
            preview_of(&with(user("u", ""), vec![file("")])),
            "（文件·）"
        );
    }

    #[test]
    fn empty_message_uses_the_empty_label() {
        assert_eq!(preview_of(&user("u", "")), "（无内容）");
    }

    #[test]
    fn blank_body_falls_back_to_the_attachments_or_empty_label() {
        assert_eq!(preview_of(&user("u", "   \n\t ")), "（无内容）");
        assert_eq!(
            preview_of(&with(user("u", "   \n\t "), vec![image("a.png")])),
            "（图片）"
        );
        assert_eq!(
            preview_of(&with(user("u", "   \n\t "), vec![file("设定.md")])),
            "（文件·设定.md）"
        );
        assert_eq!(
            preview_of(&with(
                user("u", "   \n\t "),
                vec![image("a.png"), file("设定.md")]
            )),
            "（附件 2）"
        );
    }

    #[test]
    fn multiline_body_keeps_inner_lines_and_whitespace() {
        assert_eq!(
            preview_of(&user("u", "\n  first line\n\nsecond line  \n")),
            "first line\n\nsecond line"
        );
        assert_eq!(
            preview_of(&user("u", "\t a \t b \r\n c \u{3000}")),
            "a \t b \r\n c"
        );
    }

    #[test]
    fn body_is_taken_to_240_utf16_units_before_trimming() {
        assert_eq!(preview_of(&user("u", &"a".repeat(300))), "a".repeat(240));
        assert_eq!(preview_of(&user("u", &"a".repeat(240))), "a".repeat(240));
        assert_eq!(preview_of(&user("u", &"a".repeat(239))), "a".repeat(239));
        // Two leading spaces consume two of the 240 units, then trimming
        // removes them: 238 `a`s remain.
        assert_eq!(
            preview_of(&user("u", &format!("  {}", "a".repeat(300)))),
            "a".repeat(238)
        );
        // The 240th unit is a trailing space: trimming drops it.
        assert_eq!(
            preview_of(&user("u", &format!("{} x", "a".repeat(239)))),
            "a".repeat(239)
        );
        // A body whose first 240 units are all whitespace is "empty": later
        // text beyond the window is never seen, so the placeholder wins.
        assert_eq!(
            preview_of(&user("u", &format!("{}{}", " ".repeat(240), "later body"))),
            "（无内容）"
        );
        assert_eq!(
            preview_of(&user(
                "u",
                &format!("{}{}", "\u{3000}".repeat(240), "later")
            )),
            "（无内容）"
        );
        // 239 whitespace + text + later whitespace: the body survives.
        assert_eq!(
            preview_of(&user(
                "u",
                &format!("{}x{}", " ".repeat(239), " ".repeat(50))
            )),
            "x"
        );
    }

    #[test]
    fn supplementary_characters_count_as_two_utf16_units() {
        let emoji = "😀";
        assert_eq!(emoji.encode_utf16().count(), 2);
        // 120 emoji = exactly 240 units: kept whole.
        let exactly = emoji.repeat(120);
        assert_eq!(exactly.encode_utf16().count(), 240);
        assert_eq!(preview_of(&user("u", &exactly)), exactly);
        // The 121st emoji lies beyond the window.
        let too_long = format!("{}tail", emoji.repeat(120));
        assert_eq!(preview_of(&user("u", &too_long)), emoji.repeat(120));
        // 238 `a` + one emoji = 240 units: the emoji fits, its tail is cut.
        let fits = format!("{}😀tail", "a".repeat(238));
        assert_eq!(
            preview_of(&user("u", &fits)),
            format!("{}😀", "a".repeat(238))
        );
        // Documented boundary: the cut lands inside a surrogate pair. Old
        // Kotlin kept an unpaired high surrogate; a Rust `String` / UTF-8 JSON
        // answer cannot carry it, so it becomes U+FFFD.
        let split = format!("{}😀", "a".repeat(239));
        assert_eq!(
            preview_of(&user("u", &split)),
            format!("{}\u{FFFD}", "a".repeat(239))
        );
    }

    #[test]
    fn trimming_uses_the_exact_kotlin_whitespace_set() {
        // Java `Character.isWhitespace(ch) || Character.isSpaceChar(ch)` on the
        // JDK used to lock the old Kotlin `String.trim()`.
        fn expected_whitespace(unit: u16) -> bool {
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
        let mut checked = 0usize;
        for code in 0u32..=0xFFFF {
            let Some(ch) = char::from_u32(code) else {
                continue; // surrogates are not scalar values
            };
            let body = format!("{ch}x{ch}");
            let expected = if expected_whitespace(code as u16) {
                "x".to_string()
            } else {
                body.clone()
            };
            assert_eq!(preview_body(&body), expected, "U+{code:04X}");
            checked += 1;
        }
        assert_eq!(checked, 0x10000 - 0x800);
        // Explicitly *not* whitespace to Kotlin: NEL, Mongolian vowel separator,
        // zero-width space, word joiner and BOM are kept.
        for ch in ['\u{0085}', '\u{180E}', '\u{200B}', '\u{2060}', '\u{FEFF}'] {
            let body = format!("{ch}x{ch}");
            assert_eq!(preview_body(&body), body, "U+{:04X}", ch as u32);
        }
        // Every whitespace kind, repeated, trims to nothing.
        for ch in [
            '\u{0009}', '\u{000D}', '\u{001C}', '\u{001F}', '\u{0020}', '\u{00A0}', '\u{1680}',
            '\u{2007}', '\u{202F}', '\u{3000}',
        ] {
            assert!(
                preview_body(&ch.to_string().repeat(5)).is_empty(),
                "U+{:04X}",
                ch as u32
            );
        }
    }

    // ── label templates ─────────────────────────────────────────────────────

    #[test]
    fn localized_templates_replace_every_count_and_name_placeholder() {
        let labels = IndexLabels {
            empty: "(no content)".into(),
            attachments: "({count} attachments, total {count})".into(),
            image: "(image)".into(),
            file: "[{name}] / {name}".into(),
        };
        let messages = vec![
            with(user("u1", ""), vec![image("a.png")]),
            with(
                user("u2", ""),
                vec![image("a.png"), file("b.md"), file("c.md")],
            ),
            with(user("u3", ""), vec![file("设定.md")]),
            user("u4", "   "),
        ];
        let previews: Vec<String> = run(messages, &[], &labels)
            .into_iter()
            .map(|entry| entry.preview)
            .collect();
        assert_eq!(
            previews,
            vec![
                "(image)".to_string(),
                "(3 attachments, total 3)".to_string(),
                "[设定.md] / 设定.md".to_string(),
                "(no content)".to_string(),
            ]
        );
    }

    #[test]
    fn rust_only_substitutes_reserved_placeholders_and_never_rescans_values() {
        // A file name that looks like the *other* placeholder is inserted
        // verbatim; the file template only substitutes {name}.
        assert_eq!(
            preview_of(&with(user("u", ""), vec![file("{count}")])),
            "（文件·{count}）"
        );
        // A file name containing {name} is not expanded recursively.
        assert_eq!(
            preview_of(&with(user("u", ""), vec![file("{name}")])),
            "（文件·{name}）"
        );
        assert_eq!(
            preview_of(&with(user("u", ""), vec![file("{name}{count}")])),
            "（文件·{name}{count}）"
        );
        // Labels without a placeholder are emitted verbatim, exactly like the
        // old fixed-string lambda (`{ "有附件" }`, `{ "文件" }`).
        let fixed = IndexLabels {
            empty: "{count} / {name}".into(),
            attachments: "有附件".into(),
            image: "{name}".into(),
            file: "文件".into(),
        };
        let messages = vec![
            user("u1", ""),
            with(user("u2", ""), vec![image("i")]),
            with(user("u3", ""), vec![image("i"), file("f")]),
            with(user("u4", ""), vec![file("n")]),
        ];
        let previews: Vec<String> = run(messages, &[], &fixed)
            .into_iter()
            .map(|entry| entry.preview)
            .collect();
        assert_eq!(
            previews,
            vec!["{count} / {name}", "{name}", "有附件", "文件"]
        );
    }

    // ── section and favourite attribution ───────────────────────────────────

    #[test]
    fn only_user_messages_are_listed_with_their_input_index() {
        let got = entries(
            vec![
                assistant("a0", "leading reply"),
                user("u1", "一"),
                assistant("a1", "回"),
                user("u2", "二"),
            ],
            &[],
        );
        assert_eq!(
            got,
            vec![entry("u1", 1, "一", false), entry("u2", 3, "二", false)]
        );
    }

    #[test]
    fn deleted_navigation_user_messages_are_not_listed() {
        let got = entries(
            vec![
                hidden(user("u1", "hidden prompt")),
                user("u2", "visible"),
                hidden(assistant("a2", "hidden reply")),
            ],
            &["u1", "a2"],
        );
        assert_eq!(got, vec![entry("u2", 1, "visible", false)]);
    }

    #[test]
    fn a_favorited_user_message_marks_its_own_chapter() {
        let got = entries(
            vec![
                user("u1", "第一问"),
                assistant("a1", "回"),
                user("u2", "第二问"),
            ],
            &["u2"],
        );
        assert_eq!(
            got.iter().map(|entry| entry.favorited).collect::<Vec<_>>(),
            vec![false, true]
        );
    }

    #[test]
    fn a_favorited_assistant_marks_the_nearest_preceding_user_chapter() {
        let got = entries(
            vec![
                user("u1", "第一问"),
                assistant("a1", "第一答"),
                user("u2", "第二问"),
                assistant("a2", "第二答"),
            ],
            &["a2"],
        );
        assert_eq!(
            got,
            vec![
                entry("u1", 0, "第一问", false),
                entry("u2", 2, "第二问", true)
            ]
        );
    }

    #[test]
    fn index_zero_can_be_favorited() {
        // The old `!index` encoding made a starred index 0 equal to -1; the
        // entry must still be index 0 with favorited=true.
        let got = entries(vec![user("u1", "first"), assistant("a1", "reply")], &["u1"]);
        assert_eq!(got, vec![entry("u1", 0, "first", true)]);
        let got = entries(vec![user("u1", "first"), assistant("a1", "reply")], &["a1"]);
        assert_eq!(got, vec![entry("u1", 0, "first", true)]);
    }

    #[test]
    fn assistant_before_the_first_user_is_not_attributed() {
        let got = entries(
            vec![assistant("a0", "orphan"), user("u1", "first")],
            &["a0"],
        );
        assert_eq!(got, vec![entry("u1", 1, "first", false)]);
    }

    #[test]
    fn consecutive_favorited_assistants_all_mark_the_same_chapter() {
        let got = entries(
            vec![
                user("u1", "q1"),
                assistant("a1", "r1"),
                assistant("a2", "r2"),
                assistant("a3", "r3"),
                user("u2", "q2"),
                assistant("a4", "r4"),
            ],
            &["a2", "a3"],
        );
        assert_eq!(
            got,
            vec![entry("u1", 0, "q1", true), entry("u2", 4, "q2", false)]
        );
    }

    #[test]
    fn a_deleted_user_message_breaks_attribution_for_replies_after_it() {
        let got = entries(
            vec![
                user("u1", "q1"),
                hidden(user("hidden", "deleted follow-up")),
                assistant("a1", "reply to deleted prompt"),
                user("u2", "q2"),
            ],
            &["a1", "hidden"],
        );
        assert_eq!(
            got,
            vec![entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)]
        );
    }

    #[test]
    fn a_favorited_hidden_user_neither_lists_nor_marks_the_previous_chapter() {
        let got = entries(
            vec![
                user("u1", "q1"),
                assistant("a1", "r1"),
                hidden(user("hidden", "deleted")),
                user("u2", "q2"),
            ],
            &["hidden"],
        );
        assert_eq!(
            got,
            vec![entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)]
        );
    }

    #[test]
    fn hidden_assistant_messages_do_not_attribute_their_star() {
        let got = entries(
            vec![
                user("u1", "q1"),
                hidden(assistant("a1", "deleted reply")),
                assistant("a2", "visible reply"),
                user("u2", "q2"),
            ],
            &["a1"],
        );
        assert_eq!(
            got,
            vec![entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)]
        );
    }

    #[test]
    fn a_favorite_between_two_user_messages_belongs_to_the_earlier_one() {
        let got = entries(
            vec![
                user("u1", "q1"),
                assistant("a1", "r1"),
                user("u2", "q2"),
                user("u3", "q3"),
                assistant("a2", "r2"),
            ],
            &["a1"],
        );
        assert_eq!(
            got,
            vec![
                entry("u1", 0, "q1", true),
                entry("u2", 2, "q2", false),
                entry("u3", 3, "q3", false)
            ]
        );
    }

    #[test]
    fn favorite_ids_that_match_no_message_are_ignored() {
        let got = entries(
            vec![user("u1", "q1"), assistant("a1", "r1")],
            &["missing", "u1", "u1"],
        );
        assert_eq!(got, vec![entry("u1", 0, "q1", true)]);
    }

    #[test]
    fn only_the_exact_role_user_is_a_chapter() {
        let mut lower = assistant("lower", "lowercase user");
        lower.role = "user".into();
        let mut system = assistant("sys", "system");
        system.role = "SYSTEM".into();
        let mut empty_role = assistant("empty", "empty role");
        empty_role.role = String::new();
        let got = entries(
            vec![
                lower,
                user("u1", "real"),
                system,
                assistant("a1", "real reply"),
                empty_role,
            ],
            &["lower", "sys", "empty", "a1"],
        );
        // `lower` is before the first real chapter, so its star is ignored;
        // `sys` and `empty` sit in u1's section and attribute their stars to it.
        assert_eq!(got, vec![entry("u1", 1, "real", true)]);
    }

    #[test]
    fn empty_and_assistant_only_conversations_yield_no_entries() {
        assert!(entries(vec![], &["u1"]).is_empty());
        assert!(entries(
            vec![assistant("a1", "r1"), assistant("a2", "r2")],
            &["a1", "a2"]
        )
        .is_empty());
    }

    #[test]
    fn preview_ignores_attachment_order_for_section_derivation() {
        let got = entries(
            vec![
                with(user("u1", "q1"), vec![image("a.png")]),
                with(assistant("a1", "r1"), vec![file("r.md")]),
                with(user("u2", ""), vec![image("a.png"), file("b.md")]),
            ],
            &["a1"],
        );
        assert_eq!(
            got,
            vec![
                entry("u1", 0, "q1", true),
                entry("u2", 2, "（附件 2）", false)
            ]
        );
    }

    /// The old `outline::sections` rules expressed declaratively: every visible
    /// user message is a chapter; it is starred when it or any non-hidden
    /// non-user message up to the next user message (visible or hidden) is
    /// starred. A hidden user message is a boundary but not a chapter.
    fn legacy_oracle(rows: &[(bool, bool, bool)]) -> Vec<(usize, bool)> {
        let mut expected = Vec::new();
        for (index, &(heading, hidden, starred)) in rows.iter().enumerate() {
            if !heading || hidden {
                continue;
            }
            let mut favorited = starred;
            for &(next_heading, next_hidden, next_starred) in &rows[index + 1..] {
                if next_heading {
                    break;
                }
                if !next_hidden && next_starred {
                    favorited = true;
                }
            }
            expected.push((index, favorited));
        }
        expected
    }

    #[test]
    fn exhaustive_four_message_conversations_match_the_legacy_attribution_oracle() {
        // Every combination of (role: USER/non-USER, deletedNavigation, favourite)
        // for each of four messages: 8^4 = 4096 conversations.
        let mut checked = 0usize;
        for mask in 0u32..(1 << 12) {
            let mut rows: Vec<(bool, bool, bool)> = Vec::with_capacity(4);
            let mut messages = Vec::with_capacity(4);
            let mut favorites: Vec<String> = Vec::new();
            for i in 0..4 {
                let bits = (mask >> (i * 3)) & 0b111;
                let is_user = bits & 1 != 0;
                let hidden_flag = bits & 2 != 0;
                let starred = bits & 4 != 0;
                let id = format!("m{i}");
                messages.push(IndexMessage {
                    id: id.clone(),
                    role: if is_user { "USER" } else { "ASSISTANT" }.into(),
                    content: format!("body {i}"),
                    deleted_navigation: hidden_flag,
                    attachments: Vec::new(),
                });
                rows.push((is_user, hidden_flag, starred));
                if starred {
                    favorites.push(id);
                }
            }
            let expected: Vec<MessageIndexEntry> = legacy_oracle(&rows)
                .into_iter()
                .map(|(index, favorited)| MessageIndexEntry {
                    id: format!("m{index}"),
                    index,
                    preview: format!("body {index}"),
                    favorited,
                })
                .collect();
            let favorite_refs: Vec<&str> = favorites.iter().map(String::as_str).collect();
            let got = entries(messages, &favorite_refs);
            assert_eq!(got, expected, "mask {mask:012b} rows {rows:?}");
            checked += 1;
        }
        assert_eq!(checked, 4096);
    }
}
