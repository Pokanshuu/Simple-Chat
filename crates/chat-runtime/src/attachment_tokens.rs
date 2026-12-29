//! Attachment token estimation + outgoing-message eligibility migrated from
//! RequestContent.kt (ChatScreen request assembly).
//!
//! Rust owns the single estimate entry point:
//! - image / remote-image → 1024-token upper bound
//! - non-blank local data → token weight estimate (`chat-core`)
//! - remote original character count → chars/4 (round up, >=1)
//! - plain-text-like remote original bytes → bytes/4 (round up, >=1)
//! - otherwise, a non-null fileId means unknown (not guessed): unknownCount += 1
//! - no data/no file → 0
//! and `isSendableOutgoing`: non-blank content, or a non-blank fileId, or
//! TEXT/IMAGE attachment with non-blank inline data.
//! `userContent` JSON block assembly (Android JsonElement) stays in Kotlin.

use chat_core::token_weight_utf16;
use serde::{Deserialize, Serialize};

pub const IMAGE_TOKEN_UPPER_BOUND: i32 = 1024;

const PLAIN_TEXT_MIMES: &[&str] = &[
    "application/json",
    "application/xml",
    "application/yaml",
    "application/x-yaml",
    "application/javascript",
    "application/x-javascript",
    "application/sql",
];

const PLAIN_TEXT_EXTENSIONS: &[&str] = &[
    "txt", "text", "md", "markdown", "json", "jsonl", "ndjson", "csv", "tsv", "log", "xml",
    "yaml", "yml", "toml", "ini", "properties", "conf", "kt", "kts", "java", "py", "js", "mjs",
    "cjs", "ts", "tsx", "jsx", "html", "htm", "css", "scss", "less", "sh", "bash", "zsh", "ps1",
    "sql", "c", "cc", "cpp", "h", "hpp", "rs", "go", "rb", "php", "swift", "r", "lua", "tex",
    "ipynb",
];

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct AttachmentTokenInput {
    pub kind: String,
    pub name: String,
    pub mime: String,
    pub data: String,
    pub file_id: Option<String>,
    pub file_endpoint: Option<String>,
    pub file_account: Option<String>,
    pub remote_image: bool,
    pub original_text_chars: i32,
    pub original_bytes: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AttachmentTokenSummaryData {
    pub tokens: i32,
    pub unknown_count: i32,
}

fn is_blank(value: &str) -> bool {
    value.trim().is_empty()
}

fn is_image(attachment: &AttachmentTokenInput) -> bool {
    attachment.kind == "IMAGE"
}

fn is_plain_text_like(attachment: &AttachmentTokenInput) -> bool {
    let normalized_mime = attachment
        .mime
        .split(';')
        .next()
        .unwrap_or("")
        .trim()
        .to_lowercase();
    if normalized_mime.starts_with("text/") || PLAIN_TEXT_MIMES.contains(&normalized_mime.as_str()) {
        return true;
    }
    let extension = match attachment.name.rsplit_once('.') {
        Some((_, ext)) => ext.to_lowercase(),
        None => String::new(),
    };
    PLAIN_TEXT_EXTENSIONS.contains(&extension.as_str())
}

fn token_estimate_of_text(data: &str) -> i64 {
    let weight = token_weight_utf16(data.encode_utf16());
    if weight == 0 {
        0
    } else {
        ((weight as f64 / 12.0).round() as i64).max(1)
    }
}

fn estimate_text_chars(chars: i32) -> i64 {
    ((chars as i64 + 3) / 4).max(1)
}

fn estimate_text_bytes(bytes: i64) -> i64 {
    ((bytes + 3) / 4).max(1)
}

pub fn attachment_token_summary(attachments: &[AttachmentTokenInput]) -> AttachmentTokenSummaryData {
    let mut tokens = 0i64;
    let mut unknown = 0i32;
    for attachment in attachments {
        let estimate: Option<i64> = if is_image(attachment) || attachment.remote_image {
            Some(IMAGE_TOKEN_UPPER_BOUND as i64)
        } else if !is_blank(&attachment.data) {
            Some(token_estimate_of_text(&attachment.data))
        } else if attachment.original_text_chars > 0 {
            Some(estimate_text_chars(attachment.original_text_chars))
        } else if attachment.original_bytes > 0 && is_plain_text_like(attachment) {
            Some(estimate_text_bytes(attachment.original_bytes))
        } else if attachment.file_id.is_some() {
            None
        } else {
            Some(0)
        };
        match estimate {
            Some(value) => tokens += value,
            None => unknown += 1,
        }
    }
    AttachmentTokenSummaryData {
        tokens: tokens.min(i32::MAX as i64) as i32,
        unknown_count: unknown,
    }
}

pub fn is_sendable_outgoing(content: &str, attachments: &[AttachmentTokenInput]) -> bool {
    if !is_blank(content) {
        return true;
    }
    attachments.iter().any(|attachment| {
        if attachment.file_id.as_deref().is_some_and(|id| !id.trim().is_empty()) {
            return true;
        }
        if attachment.kind == "TEXT" {
            return !is_blank(&attachment.data);
        }
        if is_image(attachment) {
            return !is_blank(&attachment.data);
        }
        false
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn text_attachment(name: &str, data: &str) -> AttachmentTokenInput {
        AttachmentTokenInput {
            kind: "TEXT".into(),
            name: name.into(),
            data: data.into(),
            ..Default::default()
        }
    }

    fn image(name: &str) -> AttachmentTokenInput {
        AttachmentTokenInput {
            kind: "IMAGE".into(),
            name: name.into(),
            mime: "image/jpeg".into(),
            data: "AAAA".into(),
            ..Default::default()
        }
    }

    #[test]
    fn image_upper_bound_and_text_rules() {
        assert_eq!(attachment_token_summary(&[image("shot.png")]).tokens, 1024);
        let remote_image = AttachmentTokenInput {
            kind: "TEXT".into(),
            name: "scan.png".into(),
            mime: "image/png".into(),
            file_id: Some("file-image".into()),
            remote_image: true,
            ..Default::default()
        };
        assert_eq!(attachment_token_summary(&[remote_image]).tokens, 1024);
        assert_eq!(attachment_token_summary(&[]).tokens, 0);
        // Text follows the same TokenEstimate rule as body text: `data` is estimated.
        let tied = text_attachment("notes.md", "正文内容");
        let expected = {
            let weight = token_weight_utf16("正文内容".encode_utf16());
            ((weight as f64 / 12.0).round() as i64).max(1) as i32
        };
        assert_eq!(attachment_token_summary(&[tied]).tokens, expected);
    }

    #[test]
    fn remote_documents_use_chars_then_plain_text_bytes_then_unknown() {
        let chars_doc = AttachmentTokenInput {
            kind: "TEXT".into(),
            name: "report.pdf".into(),
            mime: "application/pdf".into(),
            file_id: Some("file-report".into()),
            original_text_chars: 1_000,
            original_bytes: 80_000,
            ..Default::default()
        };
        assert_eq!(attachment_token_summary(&[chars_doc]).tokens, 250);

        let json_doc = AttachmentTokenInput {
            kind: "TEXT".into(),
            name: "data.json".into(),
            mime: "application/json".into(),
            file_id: Some("file-json".into()),
            original_bytes: 3_180_000,
            ..Default::default()
        };
        assert_eq!(attachment_token_summary(&[json_doc]).tokens, 795_000);

        let binary_doc = AttachmentTokenInput {
            kind: "TEXT".into(),
            name: "report.pdf".into(),
            mime: "application/pdf".into(),
            file_id: Some("file-pdf".into()),
            original_bytes: 3_180_000,
            ..Default::default()
        };
        let summary = attachment_token_summary(&[binary_doc]);
        assert_eq!((summary.tokens, summary.unknown_count), (0, 1));
        // A binary doc without fileId is just empty, not unknown.
        let no_file = AttachmentTokenInput {
            kind: "TEXT".into(),
            name: "report.pdf".into(),
            mime: "application/pdf".into(),
            original_bytes: 3_180_000,
            ..Default::default()
        };
        let summary = attachment_token_summary(&[no_file]);
        assert_eq!((summary.tokens, summary.unknown_count), (0, 0));
    }

    #[test]
    fn sendable_outgoing_handles_content_files_and_inline_data() {
        assert!(!is_sendable_outgoing("", &[]));
        assert!(!is_sendable_outgoing("  \n", &[]));
        assert!(is_sendable_outgoing("hi", &[]));
        let empty = AttachmentTokenInput { kind: "TEXT".into(), name: "x.txt".into(), ..Default::default() };
        assert!(!is_sendable_outgoing("", &[empty.clone()]));
        assert!(is_sendable_outgoing("", &[text_attachment("x.txt", "body")]));
        let remote_file = AttachmentTokenInput { file_id: Some("file-1".into()), ..empty.clone() };
        assert!(is_sendable_outgoing("", &[remote_file]));
        let blank_file = AttachmentTokenInput { file_id: Some("  ".into()), ..empty.clone() };
        assert!(!is_sendable_outgoing("", &[blank_file]));
        assert!(is_sendable_outgoing("", &[image("a.png")]));
        let empty_image = AttachmentTokenInput { kind: "IMAGE".into(), name: "a.png".into(), ..Default::default() };
        assert!(!is_sendable_outgoing("", &[empty_image]));
    }
}
