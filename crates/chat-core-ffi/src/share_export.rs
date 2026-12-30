//! P3-X `share_export` UniFFI surface.
//!
//! These three free functions replace the last three stateless share JNI
//! entry points (`shareFileName`, `sharePlainText`, `shareMarkdown`) that used
//! to live in `android-bridge`. The rules themselves are pure and live in
//! `chat-core::share_export`; this module only widens them into UniFFI types:
//!
//! - `share_file_name(title)` — the sanitized `"<name>.md"` file name. It
//!   takes the title as a plain `String`; see [`chat_core::share_export`] for
//!   the exact UTF-16 rules (replace, Kotlin trim, `trim('.')`, `take(70)`
//!   UTF-16 units, `ifBlank { "SimpleChat" }`). A Rust `String` is valid
//!   Unicode, so a 70-unit cut inside a surrogate pair is U+FFFD here; the
//!   Android wrapper maps surrogate code units around the call to keep the old
//!   raw-UTF-16 result (a lone high surrogate at that cut).
//! - `share_plain_text(request_json)` / `share_markdown(request_json)` — the
//!   old `sharedPlainText` / `writeSharedMarkdown` output for one JSON request.
//!   The camelCase wire contract is unchanged (see `chat-core`); an invalid
//!   request (malformed JSON, missing required field, wrong field type)
//!   returns `None`, which the generated bindings expose as Kotlin `null` /
//!   Swift `nil`.
//!
//! All three are synchronous and pure: the caller decides the thread, and
//! there is no handle, registry or retained state.

use chat_core::share_export as share;

/// The old `shareFileName(title)`: sanitize the title into the exported file
/// name (without the `.md` suffix).
///
/// Replaces `\ / : * ? " < > |` and Java's US-ASCII `\p{Cntrl}` with `_`,
/// applies Kotlin `trim()`, `trim('.')`, `take(70)` UTF-16 code units and
/// `ifBlank { "SimpleChat" }`. Never returns `null`/`nil`.
#[uniffi::export]
pub fn share_file_name(title: String) -> String {
    share::share_file_name(&title)
}

/// The old `sharedPlainText(document, me, assistant, image)`: the clipboard
/// text for one export request JSON.
///
/// The request uses the camelCase wire contract (`title`, `groups[].messages[]`,
/// `me`, `assistant`, `image`; unknown fields are ignored). Returns `None` for
/// an invalid request; never panics.
#[uniffi::export]
pub fn share_plain_text(request_json: String) -> Option<String> {
    share::shared_plain_text_from_json(&request_json)
}

/// The old `writeSharedMarkdown(document, me, assistant, image)`: the complete
/// Markdown document for one export request JSON.
///
/// Same camelCase wire contract as [`share_plain_text`]. Returns `None` for an
/// invalid request; never panics.
#[uniffi::export]
pub fn share_markdown(request_json: String) -> Option<String> {
    share::shared_markdown_from_json(&request_json)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// One request covering title escaping, CR/LF in content, a backtick fence
    /// in a file body, an image attachment, an assistant message, a second
    /// group and an empty body file.
    const EXPORT_REQUEST: &str = concat!(
        r#"{"title":"标题\n第二行","groups":["#,
        r#"{"messages":["#,
        r#"{"role":"USER","content":"问题\r\n**加粗**","attachments":["#,
        r#"{"isImage":true,"name":"photo.png","data":""},"#,
        r#"{"isImage":false,"name":"notes.txt","data":"````\noriginal"}"#,
        r#"]},"#,
        r##"{"role":"ASSISTANT","content":"# 回答","attachments":[]}"##,
        r#"]},"#,
        r#"{"messages":[{"role":"ASSISTANT","content":"","attachments":[{"isImage":false,"name":"empty.txt","data":""}]}]}"#,
        r#"],"me":"我","assistant":"AI","image":"图片附件"}"#,
    );

    #[test]
    fn plain_text_round_trips_through_the_wire_json() {
        assert_eq!(
            share_plain_text(EXPORT_REQUEST.to_string()).as_deref(),
            Some(concat!(
                "标题\n第二行\n",
                "\n我\n问题\r\n**加粗**\n",
                "图片附件: photo.png\n",
                "notes.txt\n````\noriginal\n",
                "\nAI\n# 回答\n",
                "\nAI\n\n",
                "empty.txt\n\n",
            )),
        );
    }

    #[test]
    fn markdown_round_trips_through_the_wire_json() {
        assert_eq!(
            share_markdown(EXPORT_REQUEST.to_string()).as_deref(),
            Some(concat!(
                "# 标题 第二行\n\n",
                "## 我\n\n问题\r\n**加粗**\n\n",
                "> 图片附件: photo.png\n\n",
                "### notes.txt\n\n`````text\n````\noriginal\n`````\n\n",
                "## AI\n\n# 回答\n\n",
                "---\n\n",
                "## AI\n\n\n\n",
                "### empty.txt\n\n```text\n\n```\n\n",
            )),
        );
    }

    #[test]
    fn empty_documents_round_trip() {
        let empty = r#"{"title":"","groups":[],"me":"M","assistant":"A","image":"I"}"#;
        assert_eq!(share_plain_text(empty.to_string()).as_deref(), Some("\n"));
        assert_eq!(share_markdown(empty.to_string()).as_deref(), Some("# \n\n"));
        let titled = r#"{"title":"T","groups":[],"me":"M","assistant":"A","image":"I"}"#;
        assert_eq!(share_plain_text(titled.to_string()).as_deref(), Some("T\n"));
        assert_eq!(share_markdown(titled.to_string()).as_deref(), Some("# T\n\n"));
    }

    #[test]
    fn unknown_fields_are_ignored() {
        let json = concat!(
            r#"{"future":1,"title":"T","groups":[{"futureGroup":true,"messages":["#,
            r#"{"futureMessage":1,"role":"USER","content":"c","attachments":["#,
            r#"{"isImage":false,"name":"f.txt","data":"d","futureAttachment":2}"#,
            r#"]}]}],"me":"M","assistant":"A","image":"I","futureTop":true}"#,
        );
        assert_eq!(
            share_plain_text(json.to_string()).as_deref(),
            Some("T\n\nM\nc\nf.txt\nd\n"),
        );
        assert_eq!(
            share_markdown(json.to_string()).as_deref(),
            Some("# T\n\n## M\n\nc\n\n### f.txt\n\n```text\nd\n```\n\n"),
        );
    }

    #[test]
    fn invalid_requests_return_none_without_panicking() {
        for bad in [
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            // missing required fields (one at a time)
            r#"{"groups":[],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[],"assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[],"me":"M","image":"I"}"#,
            r#"{"title":"T","groups":[],"me":"M","assistant":"A"}"#,
            // missing nested fields
            r#"{"title":"T","groups":[{}],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c"}]}],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":true,"name":"n"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
            // wrong field types
            r#"{"title":1,"groups":[],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":{},"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[],"me":null,"assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":"no","name":"n","data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":false,"name":"n","data":1}]}]}],"me":"M","assistant":"A","image":"I"}"#,
            // snake_case is not the wire contract
            r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"is_image":false,"name":"n","data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
            // an unpaired surrogate escape is not valid JSON text for serde_json
            r#"{"title":"\ud800","groups":[],"me":"M","assistant":"A","image":"I"}"#,
        ] {
            assert_eq!(
                share_plain_text(bad.to_string()),
                None,
                "bad plain-text request: {bad}",
            );
            assert_eq!(
                share_markdown(bad.to_string()),
                None,
                "bad markdown request: {bad}",
            );
        }
    }

    #[test]
    fn supplementary_characters_and_escapes_survive_the_json_round_trip() {
        // Emoji as a JSON surrogate-pair escape and as raw UTF-8; NUL and
        // quotes inside the content; CR/LF in the title and attachment name.
        let json = concat!(
            r#"{"title":"😀\u0000标题\n尾","groups":[{"messages":[{"role":"USER","content":"\ud83d\ude00\"quote\"\u0000end","attachments":[{"isImage":false,"name":"a\r\nb😀.txt","data":"```\n😀\u0000\n```"}]}]}],"me":"我","assistant":"AI","image":"图"}"#,
        );
        assert_eq!(
            share_markdown(json.to_string()).as_deref(),
            Some(concat!(
                "# 😀\u{0000}标题 尾\n\n",
                "## 我\n\n😀\"quote\"\u{0000}end\n\n",
                "### a  b😀.txt\n\n````text\n```\n😀\u{0000}\n```\n````\n\n",
            )),
        );
        assert_eq!(
            share_plain_text(json.to_string()).as_deref(),
            Some(concat!(
                "😀\u{0000}标题\n尾\n\n我\n😀\"quote\"\u{0000}end\n",
                "a\r\nb😀.txt\n```\n😀\u{0000}\n```\n",
            )),
        );
    }

    #[test]
    fn file_name_applies_controls_unicode_trim_and_dot_trim() {
        // C1 controls are not matched by Java's default (US-ASCII) \p{Cntrl}.
        assert_eq!(share_file_name("\u{0085}".to_string()), "\u{0085}");
        assert_eq!(
            share_file_name("a\u{0080}\u{009F}b".to_string()),
            "a\u{0080}\u{009F}b",
        );
        // ASCII controls and path characters become '_', before trim.
        assert_eq!(share_file_name("\ta\n".to_string()), "_a_");
        assert_eq!(
            share_file_name("a\\b/c:d*e?f\"g<h>i|j".to_string()),
            "a_b_c_d_e_f_g_h_i_j",
        );
        // Kotlin whitespace trim (U+3000, U+00A0, U+2028) then trim('.').
        assert_eq!(
            share_file_name("\u{3000}\u{00A0}..Report / 报告..\u{2028}\u{3000}".to_string()),
            "Report _ 报告",
        );
        // Whitespace exposed by trim('.') is not trimmed again.
        assert_eq!(
            share_file_name("\u{3000}..报告\u{2028}..".to_string()),
            "报告\u{2028}",
        );
        assert_eq!(share_file_name(".. . ..".to_string()), " . ");
        assert_eq!(share_file_name(" . . ".to_string()), "SimpleChat");
        assert_eq!(share_file_name(String::new()), "SimpleChat");
    }

    #[test]
    fn file_name_counts_take_seventy_in_utf16_units() {
        let seventy = "a".repeat(70);
        assert_eq!(share_file_name(format!("{seventy}b")), seventy);
        // 35 emoji = exactly 70 UTF-16 units: kept whole; the 36th unit is cut.
        let emoji70 = "😀".repeat(35);
        assert_eq!(emoji70.encode_utf16().count(), 70);
        assert_eq!(share_file_name(format!("{emoji70}x")), emoji70);
        // 34 emoji + 3 ASCII = 71 units -> 34 emoji + 2 ASCII.
        let mixed = format!("{}abc", "😀".repeat(34));
        assert_eq!(share_file_name(mixed), format!("{}ab", "😀".repeat(34)));
        // 68 ASCII + emoji + 'b' = 71 units -> the full emoji fits in 70.
        assert_eq!(
            share_file_name(format!("{}😀b", "a".repeat(68))),
            format!("{}😀", "a".repeat(68)),
        );
    }

    #[test]
    fn file_name_is_lossy_only_where_a_70_unit_cut_splits_a_supplementary_character() {
        // "a" * 69 + U+1F600 = 71 UTF-16 units -> first 70 = 69 'a' + D83D.
        // A UniFFI `String` cannot hold the lone high surrogate, so the Rust
        // wrapper answers U+FFFD. (The Android wrapper preserves the raw unit
        // by mapping surrogate units around the call; see ShareExport.kt.)
        let title = format!("{}😀", "a".repeat(69));
        assert_eq!(title.encode_utf16().count(), 71);
        assert_eq!(share_file_name(title), format!("{}\u{FFFD}", "a".repeat(69)));
        // Surrounding whitespace/dots are trimmed before the same cut.
        assert_eq!(
            share_file_name(format!("  {}😀.  ", "a".repeat(69))),
            format!("{}\u{FFFD}", "a".repeat(69)),
        );
        // A full pair that fits inside 70 units is never lossy.
        assert_eq!(
            share_file_name(format!("{}😀", "a".repeat(68))),
            format!("{}😀", "a".repeat(68)),
        );
    }
}
