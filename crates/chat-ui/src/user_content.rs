//! User-message content assembly migrated from RequestContent.kt (`userContent`).
//!
//! Rust builds the JSON shape returned to the API layer:
//! - no attachments → JSON string (unchanged text);
//! - text-only local files (`TEXT` and no fileId) → one JSON string with each
//!   file wrapped in `<<<附件开始：name>>>` … `<<<附件结束：name>>>` blocks,
//!   separated from the user text and each other by blank lines, whole body
//!   trimmed (no leading blank line when text is empty);
//! - remote file references (`fileId` non-blank) → content block array:
//!   optional non-blank text block, then `{"type":"file","file_id":...}` blocks,
//!   then image blocks;
//! - inline images (`IMAGE` with non-blank data) → content block array with
//!   `image_url` blocks (`data:<legal media type>;base64,<data>`, detail `high`);
//!   empty text is omitted from the array.
//! Kotlin parses the returned JSON into `JsonElement`; its old buildString /
//! MessageContent / ImageInput assembly is deleted.

use crate::attachment_tokens::AttachmentTokenInput;
use serde_json::{json, Value};

const DECLARED_IMAGE_MIMES: &[&str] = &["image/jpeg", "image/png", "image/gif", "image/webp"];

fn is_blank(value: &str) -> bool {
    value.trim().is_empty()
}

fn legal_media_type(mime: &str) -> &'static str {
    let normalized = mime.trim().to_lowercase();
    match DECLARED_IMAGE_MIMES.iter().find(|candidate| **candidate == normalized) {
        Some(found) => found,
        None => "image/jpeg",
    }
}

fn to_data_url(attachment: &AttachmentTokenInput) -> String {
    format!("data:{};base64,{}", legal_media_type(&attachment.mime), attachment.data)
}

fn prompt_block(file: &AttachmentTokenInput) -> String {
    let mut out = format!("<<<附件开始：{}>>>\n", file.name);
    out.push_str(&file.data);
    if !file.data.ends_with('\n') {
        out.push('\n');
    }
    out.push_str(&format!("<<<附件结束：{}>>>\n", file.name));
    out
}

fn image_block(image: &AttachmentTokenInput) -> Value {
    json!({
        "type": "image_url",
        "image_url": { "url": to_data_url(image), "detail": "high" }
    })
}

pub fn user_content_json(text: &str, attachments: &[AttachmentTokenInput]) -> String {
    if attachments.is_empty() {
        return serde_json::to_string(text).unwrap_or_else(|_| "\"\"".to_string());
    }
    let text_files: Vec<&AttachmentTokenInput> = attachments
        .iter()
        .filter(|a| a.kind == "TEXT" && a.file_id.is_none())
        .collect();
    let files: Vec<&AttachmentTokenInput> = attachments
        .iter()
        .filter(|a| a.file_id.as_deref().is_some_and(|id| !id.trim().is_empty()))
        .collect();
    let images: Vec<&AttachmentTokenInput> = attachments
        .iter()
        .filter(|a| a.kind == "IMAGE" && !is_blank(&a.data))
        .collect();

    let mut body = text.to_string();
    for file in &text_files {
        if !body.is_empty() {
            body.push('\n');
        }
        body.push('\n');
        body.push_str(&prompt_block(file));
    }
    let body = body.trim().to_string();

    if !files.is_empty() {
        let mut blocks: Vec<Value> = Vec::new();
        if !is_blank(&body) {
            blocks.push(json!({ "type": "text", "text": body }));
        }
        for file in &files {
            blocks.push(json!({ "type": "file", "file_id": file.file_id }));
        }
        for image in &images {
            blocks.push(image_block(image));
        }
        return serde_json::to_string(&Value::Array(blocks)).unwrap_or_else(|_| "[]".to_string());
    }
    if images.is_empty() {
        return serde_json::to_string(&body).unwrap_or_else(|_| "\"\"".to_string());
    }
    let mut blocks: Vec<Value> = Vec::new();
    if !is_blank(&body) {
        blocks.push(json!({ "type": "text", "text": body }));
    }
    for image in &images {
        blocks.push(image_block(image));
    }
    serde_json::to_string(&Value::Array(blocks)).unwrap_or_else(|_| "[]".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn text_file(name: &str, data: &str) -> AttachmentTokenInput {
        AttachmentTokenInput {
            kind: "TEXT".into(),
            name: name.into(),
            data: data.into(),
            ..Default::default()
        }
    }

    fn image(name: &str, mime: &str, data: &str) -> AttachmentTokenInput {
        AttachmentTokenInput {
            kind: "IMAGE".into(),
            name: name.into(),
            mime: mime.into(),
            data: data.into(),
            ..Default::default()
        }
    }

    #[test]
    fn no_attachments_is_plain_json_string() {
        assert_eq!(user_content_json("你好", &[]), "\"你好\"");
        assert_eq!(user_content_json("", &[]), "\"\"");
    }

    #[test]
    fn text_files_become_delimited_blocks_in_a_string_body() {
        let body = user_content_json("看看这个", &[text_file("notes.md", "# 标题\n正文")]);
        let value: Value = serde_json::from_str(&body).unwrap();
        let text = value.as_str().unwrap();
        assert!(text.starts_with("看看这个\n\n<<<附件开始：notes.md>>>\n"));
        assert!(text.contains("# 标题\n正文\n<<<附件结束：notes.md>>>"));
        assert!(!text.ends_with('\n'));
        // Empty user text must not leave a leading blank line.
        let empty = user_content_json("", &[text_file("a.txt", "内容")]);
        let value: Value = serde_json::from_str(&empty).unwrap();
        assert!(value.as_str().unwrap().starts_with("<<<附件开始：a.txt>>>"));
        // Data already ending in newline doesn't get a doubled one before the end marker.
        let newline = user_content_json("", &[text_file("a.txt", "内容\n")]);
        let value: Value = serde_json::from_str(&newline).unwrap();
        assert!(value.as_str().unwrap().contains("内容\n<<<附件结束：a.txt>>>"));
        // Multiple files: the previous block ends with \n, then Kotlin adds two
        // appendLine calls before the next block → three newlines total.
        let two = user_content_json("x", &[text_file("a.txt", "A"), text_file("b.txt", "B")]);
        let value: Value = serde_json::from_str(&two).unwrap();
        assert!(value.as_str().unwrap().contains("<<<附件结束：a.txt>>>\n\n\n<<<附件开始：b.txt>>>"));
    }

    #[test]
    fn images_and_files_become_content_block_arrays() {
        let image_only = user_content_json("", &[image("shot.png", "image/png", "AAAA")]);
        let value: Value = serde_json::from_str(&image_only).unwrap();
        let blocks = value.as_array().unwrap();
        assert_eq!(blocks.len(), 1);
        assert_eq!(blocks[0]["type"], "image_url");
        assert_eq!(blocks[0]["image_url"]["url"], "data:image/png;base64,AAAA");
        assert_eq!(blocks[0]["image_url"]["detail"], "high");

        let mixed = user_content_json("都看看", &[text_file("notes.md", "文件内容"), image("shot.png", "image/jpg", "AAAA")]);
        let value: Value = serde_json::from_str(&mixed).unwrap();
        let blocks = value.as_array().unwrap();
        assert_eq!(blocks.len(), 2);
        assert_eq!(blocks[0]["type"], "text");
        assert!(blocks[0]["text"].as_str().unwrap().contains("都看看"));
        assert!(blocks[0]["text"].as_str().unwrap().contains("文件内容"));
        assert_eq!(blocks[1]["type"], "image_url");
        // Illegal media type falls back to image/jpeg.
        assert_eq!(blocks[1]["image_url"]["url"], "data:image/jpeg;base64,AAAA");

        let remote = AttachmentTokenInput {
            kind: "TEXT".into(),
            name: "report.pdf".into(),
            file_id: Some("file-report".into()),
            ..Default::default()
        };
        let with_file = user_content_json("看文件", &[remote, image("a.png", "image/png", "QUJD")]);
        let value: Value = serde_json::from_str(&with_file).unwrap();
        let blocks = value.as_array().unwrap();
        assert_eq!(blocks.len(), 3);
        assert_eq!(blocks[0]["type"], "text");
        assert_eq!(blocks[1], json!({"type": "file", "file_id": "file-report"}));
        assert_eq!(blocks[2]["type"], "image_url");
        // Blank text with only a remote file omits the text block.
        let only_file = user_content_json("  ", &[AttachmentTokenInput {
            kind: "TEXT".into(),
            name: "r.pdf".into(),
            file_id: Some("f".into()),
            ..Default::default()
        }]);
        let value: Value = serde_json::from_str(&only_file).unwrap();
        assert_eq!(value.as_array().unwrap().len(), 1);
        assert_eq!(value.as_array().unwrap()[0]["type"], "file");
    }
}
