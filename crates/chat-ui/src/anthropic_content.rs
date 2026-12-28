//! Anthropic request content-block construction (Round 195).
//!
//! Rust owns user-message text/attachment assembly (text prompt blocks, file
//! blocks before images, legal media types, text-only fallback), text blocks,
//! cache-breakpoint injection and the inline-title size guard. Assistant
//! timeline block construction stays in Kotlin for now.

use crate::api_image;
use serde::Deserialize;
use serde_json::{json, Map, Value};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct AttachmentInput {
    kind: String,
    name: String,
    mime: String,
    data: String,
    file_id: Option<String>,
    remote_image: bool,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ContentRequest {
    op: String,
    include_attachments: bool,
    content: String,
    attachments: Vec<AttachmentInput>,
    text: String,
    system: String,
    contents: Vec<Value>,
    value: Option<Value>,
}

fn prompt_block(file: &AttachmentInput) -> String {
    let mut block = format!("<<<附件开始：{}>>>\n", file.name);
    block.push_str(&file.data);
    if !file.data.ends_with('\n') {
        block.push('\n');
    }
    block.push_str(&format!("<<<附件结束：{}>>>\n", file.name));
    block
}

fn body_text(content: &str, attachments: &[AttachmentInput]) -> String {
    let text_files: Vec<&AttachmentInput> = attachments
        .iter()
        .filter(|attachment| attachment.kind == "TEXT" && attachment.file_id.is_none())
        .collect();
    if text_files.is_empty() {
        return content.to_string();
    }
    let mut out = content.to_string();
    for file in text_files {
        if !out.is_empty() {
            out.push('\n');
        }
        out.push('\n');
        out.push_str(&prompt_block(file));
    }
    out.trim().to_string()
}

fn user_param(request: &ContentRequest) -> Option<Value> {
    if !request.include_attachments {
        return Some(json!({
            "role": "user",
            "content": request.content
        }));
    }
    let text = body_text(&request.content, &request.attachments);
    let images: Vec<&AttachmentInput> = request
        .attachments
        .iter()
        .filter(|attachment| attachment.kind == "IMAGE" && !attachment.data.trim().is_empty())
        .collect();
    let files: Vec<&AttachmentInput> = request
        .attachments
        .iter()
        .filter(|attachment| {
            attachment
                .file_id
                .as_deref()
                .is_some_and(|id| !id.trim().is_empty())
        })
        .collect();
    if images.is_empty() && files.is_empty() {
        return Some(json!({
            "role": "user",
            "content": text
        }));
    }
    let mut blocks: Vec<Value> = Vec::new();
    for file in files {
        blocks.push(json!({
            "type": if file.remote_image { "image" } else { "document" },
            "source": {
                "type": "file",
                "file_id": file.file_id.as_deref().unwrap_or("")
            }
        }));
    }
    for image in images {
        blocks.push(json!({
            "type": "image",
            "source": {
                "type": "base64",
                "media_type": api_image::legal_media_type(&image.mime),
                "data": image.data
            }
        }));
    }
    if !text.trim().is_empty() {
        blocks.push(json!({
            "type": "text",
            "text": text
        }));
    }
    Some(json!({
        "role": "user",
        "content": blocks
    }))
}

fn text_block(text: &str) -> Value {
    if text.is_empty() {
        Value::Null
    } else {
        json!({
            "type": "text",
            "text": text
        })
    }
}

fn with_cache_breakpoint(content: &Value) -> Value {
    let cache_control = json!({"type": "ephemeral"});
    match content {
        Value::Array(blocks) => {
            let mut blocks = blocks.clone();
            if let Some(last) = blocks.last_mut() {
                if let Some(object) = last.as_object_mut() {
                    object.insert("cache_control".into(), cache_control);
                }
            }
            Value::Array(blocks)
        }
        Value::String(text) => json!([{
            "type": "text",
            "text": text,
            "cache_control": cache_control
        }]),
        Value::Null => json!([{
            "type": "text",
            "text": "",
            "cache_control": cache_control
        }]),
        Value::Bool(flag) => json!([{
            "type": "text",
            "text": flag.to_string(),
            "cache_control": cache_control
        }]),
        Value::Number(number) => json!([{
            "type": "text",
            "text": number.to_string(),
            "cache_control": cache_control
        }]),
        Value::Object(_) => content.clone(),
    }
}

fn title_fits_inline(system: &str, contents: &[Value]) -> bool {
    let mut remaining = 8_000i64 - system.encode_utf16().count() as i64;
    for content in contents {
        let len = match content {
            Value::String(text) => text.encode_utf16().count() as i64,
            Value::Bool(flag) => flag.to_string().encode_utf16().count() as i64,
            Value::Number(number) => number.to_string().encode_utf16().count() as i64,
            _ => return false,
        };
        remaining -= len + 32;
        if remaining < 0 {
            return false;
        }
    }
    remaining >= 0
}

/// Build an Anthropic content fragment / predicate result as JSON.
pub fn plan(input_json: &str) -> Option<String> {
    let request: ContentRequest = serde_json::from_str(input_json).ok()?;
    match request.op.as_str() {
        "userParam" => serde_json::to_string(&user_param(&request)?).ok(),
        "textBlock" => serde_json::to_string(&text_block(&request.text)).ok(),
        "withCacheBreakpoint" => {
            serde_json::to_string(&with_cache_breakpoint(request.value.as_ref()?)).ok()
        }
        "titleFitsInline" => serde_json::to_string(&json!({
            "fits": title_fits_inline(&request.system, &request.contents)
        }))
        .ok(),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn attachment(role: &str, name: &str, mime: &str, data: &str) -> Value {
        json!({
            "kind": role, "name": name, "mime": mime, "data": data
        })
    }

    fn user_param_value(request: Value) -> Value {
        let raw = plan(&request.to_string()).unwrap();
        serde_json::from_str(&raw).unwrap()
    }

    #[test]
    fn text_attachments_build_prompt_blocks_and_plain_text_fallback() {
        let result = user_param_value(json!({
            "op": "userParam", "includeAttachments": true,
            "content": "  question  ",
            "attachments": [
                attachment("TEXT", "a.txt", "text/plain", "body-a"),
                attachment("TEXT", "b.txt", "text/plain", "body-b\n")
            ]
        }));
        assert_eq!(
            result["content"],
            json!("question  \n\n<<<附件开始：a.txt>>>\nbody-a\n<<<附件结束：a.txt>>>\n\n\n<<<附件开始：b.txt>>>\nbody-b\n<<<附件结束：b.txt>>>")
        );
        assert_eq!(
            user_param_value(json!({
                "op": "userParam", "includeAttachments": false,
                "content": "hi",
                "attachments": [attachment("IMAGE", "x.png", "image/png", "AAAA")]
            }))["content"],
            json!("hi")
        );
        assert_eq!(
            user_param_value(json!({
                "op": "userParam", "includeAttachments": true,
                "content": "hi", "attachments": [
                    {"kind":"IMAGE","name":"r","mime":"image/png","data":""}
                ]
            }))["content"],
            json!("hi")
        );
    }

    #[test]
    fn files_come_before_images_and_remote_images_use_image_type() {
        let result = user_param_value(json!({
            "op": "userParam", "includeAttachments": true,
            "content": "look",
            "attachments": [
                {"kind":"TEXT","name":"local","mime":"text/plain","data":""},
                {"kind":"IMAGE","name":"remote","mime":"image/png","data":"","fileId":"file-1","remoteImage":true},
                attachment("IMAGE", "pic.png", "image/jpg", "QUJD"),
                attachment("IMAGE", "empty.png", "image/png", " ")
            ]
        }));
        assert_eq!(
            result["content"],
            json!([
                {"type":"image","source":{"type":"file","file_id":"file-1"}},
                {"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"QUJD"}},
                {"type":"text","text":"look\n\n<<<附件开始：local>>>\n\n<<<附件结束：local>>>"}
            ])
        );
        // An attachment with both an image and a file id is emitted as a file first.
        let both = user_param_value(json!({
            "op": "userParam", "includeAttachments": true, "content": "",
            "attachments": [
                {"kind":"IMAGE","name":"both","mime":"image/png","data":"AAAA","fileId":"f-2"}
            ]
        }));
        assert_eq!(
            both["content"],
            json!([
                {"type":"document","source":{"type":"file","file_id":"f-2"}},
                {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AAAA"}}
            ])
        );
    }

    #[test]
    fn text_block_and_cache_breakpoint_cover_arrays_primitives_and_objects() {
        let text = user_param_value(json!({"op":"textBlock","text":"hello"}));
        assert_eq!(text, json!({"type":"text","text":"hello"}));
        let empty = plan(&json!({"op":"textBlock","text":""}).to_string()).unwrap();
        assert_eq!(empty, "null");

        let primitive = user_param_value(json!({
            "op":"withCacheBreakpoint","value":"cached"
        }));
        assert_eq!(
            primitive,
            json!([{"type":"text","text":"cached","cache_control":{"type":"ephemeral"}}])
        );
        let array = user_param_value(json!({
            "op":"withCacheBreakpoint",
            "value":[{"type":"text","text":"a"},{"type":"image","source":{}}]
        }));
        assert_eq!(array[0], json!({"type":"text","text":"a"}));
        assert_eq!(
            array[1],
            json!({"type":"image","source":{},"cache_control":{"type":"ephemeral"}})
        );
        let object = user_param_value(json!({
            "op":"withCacheBreakpoint","value":{"type":"text","text":"single"}
        }));
        assert_eq!(object, json!({"type":"text","text":"single"}));
    }

    #[test]
    fn inline_title_guard_counts_utf16_and_rejects_non_primitive_blocks() {
        let fits = user_param_value(json!({
            "op":"titleFitsInline","system":"s","contents":["abc", "def"]
        }));
        assert_eq!(fits["fits"], json!(true));
        let too_long = user_param_value(json!({
            "op":"titleFitsInline","system":"中".repeat(8_001),
            "contents":[]
        }));
        assert_eq!(too_long["fits"], json!(false));
        let blocks = user_param_value(json!({
            "op":"titleFitsInline","system":"s","contents":[[]]
        }));
        assert_eq!(blocks["fits"], json!(false));
        assert!(plan(&json!({"op":"nope"}).to_string()).is_none());
        assert!(plan("not json").is_none());
    }
}
