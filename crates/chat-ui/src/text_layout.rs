//! Long-text layout rules (Round 207).
//!
//! Rust owns the UTF-16 chunk boundaries used by long reasoning/message text,
//! the incremental "sealed chunk" cache used while streaming, the bounded
//! message page windows (keeping a search hit intact), and TTS chunking.

use serde::Deserialize;
use serde_json::{json, Value};

const MESSAGE_PAGE_CHARS: usize = 8_000;

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanInput {
    op: String,
    text: String,
    max_chars: Option<i64>,
    requested: Option<i64>,
    match_start: Option<i64>,
    match_end: Option<i64>,
}

fn is_high(unit: u16) -> bool {
    (0xD800..=0xDBFF).contains(&unit)
}

fn is_low(unit: u16) -> bool {
    (0xDC00..=0xDFFF).contains(&unit)
}

fn units_of(text: &str) -> Vec<u16> {
    text.encode_utf16().collect()
}

fn slice_units(units: &[u16], start: usize, end: usize) -> String {
    let start = start.min(units.len());
    let end = end.min(units.len()).max(start);
    String::from_utf16_lossy(&units[start..end])
}

/// One chunk from `start`: prefer the last newline in the window, else hard cut.
/// A trailing newline run belongs to the boundary (the next `Text` provides it);
/// only the first newline is consumed so blank lines stay at the next head.
/// A hard cut never tears a surrogate pair, so every returned string is valid UTF-16.
fn next_chunk_units(units: &[u16], start: usize, max_chars: usize) -> (String, usize) {
    let len = units.len();
    if start >= len {
        return (String::new(), len);
    }
    let limit = (start + max_chars).min(len);
    if limit >= len {
        return (slice_units(units, start, len), len);
    }
    let mut newline = None;
    for index in (start..limit).rev() {
        if units[index] == u16::from(b'\n') {
            newline = Some(index);
            break;
        }
    }
    if let Some(newline) = newline {
        if newline > start {
            let mut run_start = newline;
            while run_start > start && units[run_start - 1] == u16::from(b'\n') {
                run_start -= 1;
            }
            return (slice_units(units, start, run_start), run_start + 1);
        }
    }
    let mut end = limit;
    if end > start + 1 && is_low(units[end]) && is_high(units[end - 1]) {
        end -= 1;
    }
    (slice_units(units, start, end), end)
}

/// Splits long text into pieces that stack as separate `Text` nodes.
pub fn text_chunks(text: &str, max_chars: usize) -> Option<Vec<String>> {
    if max_chars < 2 {
        return None;
    }
    let units = units_of(text);
    let mut chunks = Vec::new();
    let mut start = 0usize;
    while start < units.len() {
        let (chunk, next) = next_chunk_units(&units, start, max_chars);
        if !chunk.is_empty() {
            chunks.push(chunk);
        }
        if next >= units.len() || next <= start {
            break;
        }
        start = next;
    }
    Some(chunks)
}

/// Speech utterances keep every character (and surrogate pair) under the TTS limit.
pub fn speech_chunks(text: &str, max_chars: usize) -> Option<Vec<String>> {
    if max_chars < 2 {
        return None;
    }
    let units = units_of(text);
    let mut chunks = Vec::new();
    let mut start = 0usize;
    while start < units.len() {
        let mut end = (start + max_chars).min(units.len());
        if end < units.len() && is_low(units[end]) && is_high(units[end - 1]) {
            end -= 1;
        }
        chunks.push(slice_units(&units, start, end));
        start = end;
    }
    Some(chunks)
}

/// A bounded page window for very large messages.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MessagePage {
    pub start: usize,
    pub end: usize,
    pub index: usize,
    pub count: usize,
}

pub fn message_page(text: &str, requested: i64, match_start: i64, match_end: i64) -> MessagePage {
    let units = units_of(text);
    let len = units.len();
    let count = ((len + MESSAGE_PAGE_CHARS - 1) / MESSAGE_PAGE_CHARS).max(1);
    let index = requested.clamp(0, count as i64 - 1) as usize;
    let boundary = |offset: usize| -> usize {
        if offset == 0 || offset >= len {
            return offset;
        }
        let safe = if is_low(units[offset]) && is_high(units[offset - 1]) {
            offset - 1
        } else {
            offset
        };
        let offset = offset as i64;
        if match_start >= offset - MESSAGE_PAGE_CHARS as i64
            && match_start < offset
            && match_end > safe as i64
            && match_end < offset + MESSAGE_PAGE_CHARS as i64
        {
            match_end.clamp(0, len as i64) as usize
        } else {
            safe
        }
    };
    let start = boundary(index * MESSAGE_PAGE_CHARS);
    let end = boundary(((index + 1) * MESSAGE_PAGE_CHARS).min(len));
    MessagePage {
        start,
        end,
        index,
        count,
    }
}

/// Incremental chunk cache for streaming text: sealed chunks never change;
/// only the tail is re-cut while the text grows. A non-prefix replacement resets.
pub struct ChunksSession {
    max_chars: usize,
    source: String,
    sealed: Vec<String>,
    sealed_start: usize,
    reported: usize,
}

impl ChunksSession {
    pub fn new(max_chars: usize) -> Option<Self> {
        if max_chars < 2 {
            return None;
        }
        Some(Self {
            max_chars,
            source: String::new(),
            sealed: Vec::new(),
            sealed_start: 0,
            reported: 0,
        })
    }

    /// Returns `{reset, sealed, tail}`: only newly sealed chunks since the previous
    /// call plus the still-growing tail (≤ maxChars).
    pub fn advance_json(&mut self, text: &str) -> String {
        let reset = !text.starts_with(&self.source);
        if reset {
            self.sealed.clear();
            self.sealed_start = 0;
            self.reported = 0;
        }
        self.source.clear();
        self.source.push_str(text);
        let units = units_of(text);
        while self.sealed_start + self.max_chars < units.len() {
            let (chunk, next) = next_chunk_units(&units, self.sealed_start, self.max_chars);
            if !chunk.is_empty() {
                self.sealed.push(chunk);
            }
            if next <= self.sealed_start {
                break;
            }
            self.sealed_start = next;
        }
        let newly_sealed = self.sealed[self.reported..].to_vec();
        self.reported = self.sealed.len();
        let tail = if self.sealed_start >= units.len() {
            String::new()
        } else {
            slice_units(&units, self.sealed_start, units.len())
        };
        json!({"reset": reset, "sealed": newly_sealed, "tail": tail}).to_string()
    }
}

/// Stateless layout operations (`textChunks`, `messagePage`, `speechChunks`).
pub fn plan(input_json: &str) -> Option<String> {
    let input: PlanInput = serde_json::from_str(input_json).ok()?;
    let max_chars = input.max_chars.unwrap_or(2_000);
    if max_chars < 2 {
        return None;
    }
    let max_chars = usize::try_from(max_chars).ok()?;
    let result: Value = match input.op.as_str() {
        "textChunks" => json!(text_chunks(&input.text, max_chars)?),
        "speechChunks" => json!(speech_chunks(&input.text, max_chars)?),
        "messagePage" => {
            let page = message_page(
                &input.text,
                input.requested.unwrap_or(-1),
                input.match_start.unwrap_or(-1),
                input.match_end.unwrap_or(-1),
            );
            json!({
                "start": page.start,
                "end": page.end,
                "index": page.index,
                "count": page.count,
            })
        }
        _ => return None,
    };
    serde_json::to_string(&result).ok()
}

#[cfg(test)]
#[path = "text_layout_tests.rs"]
mod tests;
