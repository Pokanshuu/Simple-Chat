//! Share-image text planning and bounded chunking (Round 203).
//!
//! Rust owns the reasoning/text grouping used by long screenshots and the
//! lossless UTF-16 chunker that protects math/token ranges and surrogate pairs.

use serde::Deserialize;
use serde_json::{json, Value};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ProtectedRange {
    first: i64,
    last: i64,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct RenderRequest {
    op: String,
    content: String,
    assistant: bool,
    hide_reasoning: bool,
    reasoning: Option<String>,
    timeline: Vec<Value>,
    text: Option<String>,
    limit: Option<i64>,
    protected: Vec<ProtectedRange>,
}

fn append_group(
    items: &mut Vec<Value>,
    pending: &mut String,
    is_reasoning: &mut bool,
    text: &str,
    reasoning: bool,
) {
    if reasoning != *is_reasoning && !pending.is_empty() {
        items.push(json!({"text": std::mem::take(pending), "reasoning": *is_reasoning}));
    }
    *is_reasoning = reasoning;
    pending.push_str(text);
}

fn image_text(request: &RenderRequest) -> Vec<Value> {
    let body = || json!({"text": request.content, "reasoning": false});
    let mut items = Vec::new();
    if request.hide_reasoning || !request.assistant {
        items.push(body());
        return items;
    }
    let has_thinking = request.timeline.iter().any(|block| {
        block["type"].as_str() == Some("thinking")
            && block["thinking"]
                .as_str()
                .is_some_and(|text| !text.trim().is_empty())
    });
    if !has_thinking {
        if let Some(reasoning) = request
            .reasoning
            .as_deref()
            .filter(|text| !text.trim().is_empty())
        {
            items.push(json!({"text": reasoning, "reasoning": true}));
        }
        items.push(body());
        return items;
    }
    let mut pending = String::new();
    let mut is_reasoning = false;
    let mut has_answer = false;
    for block in &request.timeline {
        match block["type"].as_str() {
            Some("text") => {
                let text = block["text"].as_str().unwrap_or("");
                if !text.is_empty() {
                    has_answer = true;
                    append_group(&mut items, &mut pending, &mut is_reasoning, text, false);
                }
            }
            Some("thinking") => {
                let thought = block["thinking"].as_str().unwrap_or("");
                if !thought.trim().is_empty() {
                    append_group(&mut items, &mut pending, &mut is_reasoning, thought, true);
                }
            }
            _ => {}
        }
    }
    if !pending.is_empty() {
        items.push(json!({"text": pending, "reasoning": is_reasoning}));
    }
    if !has_answer {
        items.push(body());
    }
    items
}

fn bounded_chunks(request: &RenderRequest) -> Option<Vec<String>> {
    let limit = request.limit?;
    if limit < 2 {
        return None;
    }
    let units: Vec<u16> = request
        .text
        .as_deref()
        .unwrap_or("")
        .encode_utf16()
        .collect();
    let limit = limit as usize;
    let mut out = Vec::new();
    let mut start = 0usize;
    let mut range_index = 0usize;
    while start < units.len() {
        let mut end = (start + limit).min(units.len());
        if end < units.len() {
            if let Some(offset) = units[start..end].iter().rposition(|unit| *unit == 10) {
                let newline = start + offset;
                if newline > start + limit / 2 {
                    end = newline + 1;
                }
            }
            while range_index < request.protected.len()
                && request.protected[range_index].last < end as i64
            {
                range_index += 1;
            }
            if let Some(range) = request.protected.get(range_index) {
                if end as i64 > range.first {
                    end = if range.first > start as i64 {
                        range.first as usize
                    } else {
                        (range.last + 1).max(0) as usize
                    };
                }
            }
            if end < units.len()
                && end > 0
                && (0xD800..=0xDBFF).contains(&units[end - 1])
                && (0xDC00..=0xDFFF).contains(&units[end])
            {
                end -= 1;
            }
        }
        if end <= start {
            end = (start + limit).min(units.len());
        }
        out.push(String::from_utf16_lossy(&units[start..end]));
        start = end;
    }
    Some(out)
}

pub fn plan(input_json: &str) -> Option<String> {
    let request: RenderRequest = serde_json::from_str(input_json).ok()?;
    match request.op.as_str() {
        "imageText" => serde_json::to_string(&json!({
            "items": image_text(&request)
        }))
        .ok(),
        "boundedChunks" => serde_json::to_string(&json!({
            "chunks": bounded_chunks(&request)?
        }))
        .ok(),
        _ => None,
    }
}

#[cfg(test)]
#[path = "share_render_tests.rs"]
mod tests;
