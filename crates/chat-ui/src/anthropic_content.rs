//! Anthropic request content-block construction (Round 195).
//!
//! Rust owns user-message text/attachment assembly (text prompt blocks, file
//! blocks before images, legal media types, text-only fallback), text blocks,
//! cache-breakpoint injection and the inline-title size guard. Assistant
//! timeline block construction stays in Kotlin for now.

use crate::api_image;
use chat_core::estimate_tokens;
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::HashSet;

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct AttachmentInput {
    kind: String,
    name: String,
    mime: String,
    data: String,
    file_id: Option<String>,
    remote_image: bool,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct ContentRequest {
    pub(crate) op: String,
    pub(crate) include_attachments: bool,
    pub(crate) content: String,
    pub(crate) attachments: Vec<AttachmentInput>,
    pub(crate) text: String,
    pub(crate) system: String,
    pub(crate) contents: Vec<Value>,
    pub(crate) value: Option<Value>,
    pub(crate) keep_thinking: bool,
    pub(crate) deep_seek_blocks: bool,
    pub(crate) timeline: Vec<Value>,
    pub(crate) allowed_model: Option<String>,
    pub(crate) history: Vec<HistoryMessage>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct HistoryMessage {
    model: Option<String>,
    timeline_json: String,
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

pub(crate) fn user_param(request: &ContentRequest) -> Option<Value> {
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

pub(crate) fn with_cache_breakpoint(content: &Value) -> Value {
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

pub(crate) fn title_fits_inline(system: &str, contents: &[Value]) -> bool {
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

fn fetch_content(block: &Value) -> Value {
    let url = block["url"].as_str().unwrap_or("");
    let title = block["title"].clone();
    if block["failed"].as_bool().unwrap_or(false) {
        return json!({
            "type": "web_fetch_tool_result_error",
            "error_code": "unavailable"
        });
    }
    json!({
        "type": "web_fetch_result",
        "url": url,
        "title": title,
        "published_at": block["publishedAt"].clone(),
        "content": {
            "type": "document",
            "title": block["title"].clone(),
            "source": {
                "type": "text",
                "media_type": "text/plain",
                "data": ""
            }
        }
    })
}

fn flush_text(buffer: &mut String, out: &mut Vec<Value>) {
    if !buffer.is_empty() {
        out.push(json!({"type": "text", "text": std::mem::take(buffer)}));
    } else {
        buffer.clear();
    }
}

pub(crate) fn assistant_content(request: &ContentRequest) -> Value {
    if request.timeline.is_empty() || !request.deep_seek_blocks {
        let block = text_block(&request.content);
        return if block.is_null() {
            Value::Array(Vec::new())
        } else {
            Value::Array(vec![block])
        };
    }
    let unsigned: HashSet<String> = request
        .timeline
        .iter()
        .filter(|block| {
            block["type"].as_str() == Some("fetch_result")
                && block["kind"].as_str() == Some("read_link")
                && !block["failed"].as_bool().unwrap_or(false)
                && block["signature"]
                    .as_str()
                    .is_none_or(|signature| signature.trim().is_empty())
        })
        .filter_map(|block| block["toolUseId"].as_str().map(str::to_string))
        .collect();
    let mut out = Vec::new();
    let mut buffer = String::new();
    for block in &request.timeline {
        match block["type"].as_str() {
            Some("text") => {
                if let Some(text) = block["text"].as_str() {
                    buffer.push_str(text);
                }
            }
            Some("thinking") => {
                if block["inherited"].as_bool().unwrap_or(false) || !request.keep_thinking {
                    continue;
                }
                let Some(thinking) = block["thinking"].as_str() else {
                    continue;
                };
                if thinking.trim().is_empty() {
                    continue;
                }
                flush_text(&mut buffer, &mut out);
                out.push(json!({
                    "type": "thinking",
                    "thinking": thinking,
                    "signature": block["signature"].as_str().unwrap_or("")
                }));
            }
            Some("tool_use") => {
                let kind = block["kind"].as_str().unwrap_or("");
                let id = block["id"].as_str().unwrap_or("");
                if kind != "read_link" || unsigned.contains(id) {
                    continue;
                }
                flush_text(&mut buffer, &mut out);
                out.push(json!({
                    "type": "server_tool_use",
                    "id": id,
                    "name": block["name"].as_str().unwrap_or(""),
                    "kind": kind,
                    "input": {
                        "action": block["action"].as_str().unwrap_or(""),
                        "url": block["url"].as_str().unwrap_or("")
                    }
                }));
            }
            Some("fetch_result") => {
                let kind = block["kind"].as_str().unwrap_or("");
                let tool_use_id = block["toolUseId"].as_str().unwrap_or("");
                if kind != "read_link" || unsigned.contains(tool_use_id) {
                    continue;
                }
                flush_text(&mut buffer, &mut out);
                let mut row = json!({
                    "type": "web_fetch_tool_result",
                    "tool_use_id": tool_use_id,
                    "kind": kind,
                    "content": fetch_content(block)
                });
                if let Some(signature) = block["signature"].as_str() {
                    row["signature"] = json!(signature);
                }
                out.push(row);
            }
            _ => {}
        }
    }
    flush_text(&mut buffer, &mut out);
    Value::Array(out)
}

fn outgoing_tool_history_tokens(history: &[HistoryMessage], allowed_model: Option<&str>) -> i64 {
    let mut total = 0i64;
    for message in history {
        if let (Some(allowed), Some(model)) = (allowed_model, message.model.as_deref()) {
            if model != allowed {
                continue;
            }
        }
        let timeline: Vec<Value> = serde_json::from_str(&message.timeline_json).unwrap_or_default();
        let unsigned: HashSet<String> = timeline
            .iter()
            .filter(|block| {
                block["type"].as_str() == Some("fetch_result")
                    && block["kind"].as_str() == Some("read_link")
                    && !block["failed"].as_bool().unwrap_or(false)
                    && block["signature"]
                        .as_str()
                        .is_none_or(|signature| signature.trim().is_empty())
            })
            .filter_map(|block| block["toolUseId"].as_str().map(str::to_string))
            .collect();
        for block in &timeline {
            match block["type"].as_str() {
                Some("tool_use") => {
                    let kind = block["kind"].as_str().unwrap_or("");
                    let id = block["id"].as_str().unwrap_or("");
                    if kind != "read_link" || unsigned.contains(id) {
                        continue;
                    }
                    let material = format!(
                        "{}\n{}\n{}\n{}",
                        block["name"].as_str().unwrap_or(""),
                        kind,
                        block["action"].as_str().unwrap_or(""),
                        block["url"].as_str().unwrap_or("")
                    );
                    total += 16 + estimate_tokens(&material) as i64;
                }
                Some("fetch_result") => {
                    let kind = block["kind"].as_str().unwrap_or("");
                    let tool_use_id = block["toolUseId"].as_str().unwrap_or("");
                    let sent = kind == "read_link"
                        && !unsigned.contains(tool_use_id)
                        && !block["failed"].as_bool().unwrap_or(false)
                        && block["signature"]
                            .as_str()
                            .is_some_and(|signature| !signature.trim().is_empty());
                    if !sent {
                        continue;
                    }
                    let material = format!(
                        "{}\n{}\n{}\n{}\n{}\n{}\n{}",
                        tool_use_id,
                        kind,
                        block["url"].as_str().unwrap_or(""),
                        block["title"].as_str().unwrap_or(""),
                        block["publishedAt"].as_str().unwrap_or(""),
                        block["snippet"].as_str().unwrap_or(""),
                        block["siteName"].as_str().unwrap_or("")
                    );
                    total += 32 + estimate_tokens(&material) as i64;
                }
                _ => {}
            }
        }
    }
    total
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
        "assistantContent" => serde_json::to_string(&assistant_content(&request)).ok(),
        "outgoingToolHistoryTokens" => serde_json::to_string(&json!({
            "tokens": outgoing_tool_history_tokens(&request.history, request.allowed_model.as_deref())
        }))
        .ok(),
        _ => None,
    }
}

#[cfg(test)]
#[path = "anthropic_content_tests.rs"]
mod tests;
