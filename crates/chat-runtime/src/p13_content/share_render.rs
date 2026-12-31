//! Share-image text planning and bounded chunking (P2-1).
//!
//! This module restores the former `chat_ui::share_render` rules to Rust after a
//! temporary pure-Kotlin port. It owns:
//!
//! - `imageText`: reasoning/text grouping for long screenshots (hide reasoning by
//!   default and for non-assistant messages; legacy `reasoning` fallback only
//!   when the timeline has no non-blank thinking block; adjacent thinking/text
//!   blocks merged in order; tool/unknown blocks dropped with their metadata);
//! - `boundedChunks`: lossless UTF-16 chunking that prefers a newline in the
//!   second half of the window, never splits a protected math/token range or a
//!   surrogate pair, and preserves every code unit;
//! - `sectionUsesMarkdown`: the small share-section markdown switch.
//!
//! The JSON wire contract is unchanged from the former JNI `shareRenderPlan`
//! and the temporary Kotlin port (strict serde decoding, `None` on invalid
//! requests). Kotlin keeps only the wrapper/DTO mapping and Canvas/CoreGraphics
//! rendering; it no longer carries a fallback implementation.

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

/// Kotlin `Char.isWhitespace` as used by `String.trim()`: Java
/// `Character.isWhitespace || Character.isSpaceChar` — every Unicode
/// space/line/paragraph separator (including NBSP U+00A0, U+2007 and U+202F),
/// tab/LF/VT/FF/CR and U+001C..U+001F, but **not** U+0085 (which Rust's
/// `char::is_whitespace` includes). The set is spelled out to keep the current
/// Kotlin blank checks for reasoning/thinking exactly.
fn kotlin_is_whitespace(ch: char) -> bool {
    matches!(
        ch,
        '\u{0009}'..='\u{000D}'
            | '\u{001C}'..='\u{001F}'
            | '\u{0020}'
            | '\u{00A0}'
            | '\u{1680}'
            | '\u{2000}'..='\u{2006}'
            | '\u{2007}'
            | '\u{2008}'..='\u{200A}'
            | '\u{2028}'
            | '\u{2029}'
            | '\u{202F}'
            | '\u{205F}'
            | '\u{3000}'
    )
}

fn kotlin_trim(text: &str) -> &str {
    text.trim_matches(kotlin_is_whitespace)
}

fn is_blank(text: &str) -> bool {
    kotlin_trim(text).is_empty()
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
                .is_some_and(|text| !is_blank(text))
    });
    if !has_thinking {
        if let Some(reasoning) = request
            .reasoning
            .as_deref()
            .filter(|text| !is_blank(text))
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
                if !is_blank(thought) {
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
    let limit_long = request.limit?;
    if limit_long < 2 {
        return None;
    }
    let units: Vec<u16> = request
        .text
        .as_deref()
        .unwrap_or("")
        .encode_utf16()
        .collect();
    let length = units.len();
    // `limit` is an i64 on the wire. On 64-bit hosts this is exact; on a
    // 32-bit host a limit above `usize::MAX` still means "whole text".
    let limit = usize::try_from(limit_long).unwrap_or(usize::MAX);
    let mut out = Vec::new();
    let mut start = 0usize;
    let mut range_index = 0usize;
    while start < length {
        let mut end = start.saturating_add(limit).min(length);
        if end < length {
            // Prefer the last newline in the window, but only when it lies past
            // the midpoint (the old `newline > start + limit / 2` rule).
            if let Some(offset) = units[start..end].iter().rposition(|unit| *unit == 10) {
                let newline = start + offset;
                if (newline as i64) > (start as i64) + limit_long / 2 {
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
                        // `range.first` is strictly inside `(start, end)`, so
                        // it is in bounds for the chunk source.
                        range.first as usize
                    } else {
                        // A protected range that already started before this
                        // window moves the cut past it; clamp to the text length
                        // (Kotlin port safety fix; a range running past the end
                        // must not address outside the source). `wrapping_add`
                        // keeps Kotlin's Long-overflow behavior for
                        // `last == i64::MAX`; the surrogate-safe fallback below
                        // is the only intentional hardening.
                        range
                            .last
                            .wrapping_add(1)
                            .max(0)
                            .min(length as i64) as usize
                    };
                }
            }
            if end < length
                && end > 0
                && (0xD800..=0xDBFF).contains(&units[end - 1])
                && (0xDC00..=0xDFFF).contains(&units[end])
            {
                end -= 1;
            }
        }
        if end <= start {
            end = start.saturating_add(limit).min(length);
            // Defense in depth: the normal paths already avoid splitting a
            // surrogate pair, but never let a fallback cut one either.
            if end < length
                && end > start
                && (0xD800..=0xDBFF).contains(&units[end - 1])
                && (0xDC00..=0xDFFF).contains(&units[end])
            {
                end -= 1;
            }
        }
        out.push(String::from_utf16_lossy(&units[start..end]));
        start = end;
    }
    Some(out)
}

/// `shareSectionUsesMarkdown(user, excerpt, reasoning)`: reasoning never uses
/// markdown; assistant answers always do; user text is markdown only in excerpts.
pub fn section_uses_markdown(user: bool, excerpt: bool, reasoning: bool) -> bool {
    !reasoning && (!user || excerpt)
}

/// Plan one share-render request and return response JSON, or `None` on any
/// invalid request (malformed JSON, non-object root, wrong field types, unknown
/// op, `limit < 2`/missing limit for chunking, non-UTF-16-safe limits).
pub fn plan(input_json: &str) -> Option<String> {
    let root: Value = serde_json::from_str(input_json).ok()?;
    // The former serde derive would also accept positional struct sequences
    // (`["imageText", ...]`); the Kotlin strict reader and the wire contract
    // require a JSON object root.
    if !root.is_object() {
        return None;
    }
    let request: RenderRequest = serde_json::from_value(root).ok()?;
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
