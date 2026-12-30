//! Context-compaction batch state machine (Round 201).
//!
//! Rust owns the per-attempt budget/window math, summary validation, adaptive
//! input-limit shrinking, truncation recovery, checkpoint transitions and
//! level merge decisions. Kotlin still streams segments and performs the
//! suspendable `summarize` call, timeout/cancellation and user callbacks.

use super::compaction_plan::fitting_prefix;
use chat_core::estimate_tokens;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

const HARNESS_WINDOW: i64 = 524_288;
const HARNESS_OUTPUT: i64 = 65_536;
const MAX_OUTPUT: i64 = 8_192;
const BASE_OUTPUT: i64 = 4_096;
const MIN_OUTPUT: i64 = 256;
const BASE_OVERHEAD: i64 = 256;
const REQUEST_REJECTION_LIMIT: i64 = 2;
const COMBINE_CHAR_LIMIT: i64 = 64_000;
const COMBINE_TOKEN_LIMIT: i64 = 4_096;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct BatchCheckpoint {
    pub fingerprint: String,
    pub level: i64,
    pub offset: i64,
    pub sources: Vec<String>,
    pub summaries: Vec<String>,
    pub chunk_chars: i64,
    pub request_window: i64,
    pub tried_harness_budget: bool,
    pub output_exhausted: bool,
    pub more_output: bool,
    pub input_size_rejected: bool,
    pub completed_batches: i64,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct SessionInput {
    checkpoint: BatchCheckpoint,
    context_window: i64,
    system: String,
    harness_budget: bool,
    max_chunk_chars: i64,
    max_summary_chars: i64,
}

pub struct Session {
    checkpoint: BatchCheckpoint,
    harness_budget: bool,
    overhead: i64,
    max_summary_chars: i64,
    total_chars: i64,
    last_end: i64,
    last_output_tokens: i64,
    size_rejections: i64,
    chunk_buffer: Vec<u16>,
    chunk_max: usize,
    skip_remaining: i64,
}

fn checkpoint_json(checkpoint: &BatchCheckpoint) -> Value {
    serde_json::to_value(checkpoint).unwrap_or(Value::Null)
}

fn take_chunk(buffer: &mut Vec<u16>) -> String {
    let units = std::mem::take(buffer);
    match String::from_utf16(&units) {
        Ok(text) => text,
        Err(_) => String::from_utf16_lossy(&units),
    }
}

impl Session {
    pub fn new(input_json: &str) -> Option<Self> {
        let input: SessionInput = serde_json::from_str(input_json).ok()?;
        if input.context_window <= 0 || input.max_chunk_chars < 2 || input.max_summary_chars <= 0 {
            return None;
        }
        let mut checkpoint = input.checkpoint;
        let legacy_size =
            !checkpoint.input_size_rejected && checkpoint.request_window == input.context_window;
        checkpoint.request_window = checkpoint.request_window.min(input.context_window);
        if legacy_size {
            checkpoint.chunk_chars = input.max_chunk_chars;
        }
        if checkpoint.chunk_chars < 2 || checkpoint.request_window <= 0 || checkpoint.offset < 0 {
            return None;
        }
        Some(Self {
            checkpoint,
            harness_budget: input.harness_budget,
            overhead: estimate_tokens(&input.system) as i64 + BASE_OVERHEAD,
            max_summary_chars: input.max_summary_chars,
            total_chars: 0,
            last_end: 0,
            last_output_tokens: 0,
            size_rejections: 0,
            chunk_buffer: Vec::new(),
            chunk_max: 0,
            skip_remaining: 0,
        })
    }

    fn snapshot(&self) -> String {
        checkpoint_json(&self.checkpoint).to_string()
    }

    fn begin_level(&mut self, total_chars: i64) -> String {
        if total_chars < 0 || self.checkpoint.offset > total_chars {
            return json!({"error": "invalidOffset"}).to_string();
        }
        self.total_chars = total_chars;
        self.size_rejections = 0;
        let buffer_size = self
            .checkpoint
            .chunk_chars
            .min((self.checkpoint.request_window.saturating_mul(4)).max(2));
        self.chunk_max = buffer_size as usize;
        self.skip_remaining = self.checkpoint.offset;
        self.chunk_buffer.clear();
        json!({
            "checkpoint": checkpoint_json(&self.checkpoint),
            "bufferSize": buffer_size,
        })
        .to_string()
    }

    fn next_request(&mut self, pending: &str) -> String {
        let window = self.checkpoint.request_window;
        let output_tokens = if self.harness_budget && window >= HARNESS_WINDOW {
            HARNESS_OUTPUT
        } else if self.checkpoint.more_output {
            (window / 8).min(MAX_OUTPUT).max(1)
        } else {
            (window / 8)
                .min(BASE_OUTPUT)
                .min((estimate_tokens(pending) as i64).max(MIN_OUTPUT))
                .max(1)
        };
        let input_budget = window * 95 / 100 - self.overhead - output_tokens;
        let end = fitting_prefix(pending, self.checkpoint.chunk_chars, input_budget) as i64;
        self.last_end = end;
        self.last_output_tokens = output_tokens;
        json!({
            "outputTokens": output_tokens,
            "inputBudget": input_budget,
            "end": end,
        })
        .to_string()
    }

    fn accept(&mut self, summary: &str) -> String {
        if summary.trim().is_empty() {
            return json!({"action": "empty"}).to_string();
        }
        let length = summary.encode_utf16().count() as i64;
        if length > self.max_summary_chars
            || estimate_tokens(summary) as i64 > self.checkpoint.request_window / 3
        {
            return json!({"action": "truncated"}).to_string();
        }
        self.checkpoint.offset += self.last_end;
        self.checkpoint.summaries.push(summary.to_string());
        self.checkpoint.completed_batches += 1;
        self.checkpoint.more_output = false;
        self.checkpoint.output_exhausted = false;
        self.size_rejections = 0;
        json!({
            "action": "accepted",
            "checkpoint": checkpoint_json(&self.checkpoint),
        })
        .to_string()
    }

    fn fail(&mut self, kind: &str, input_limit: i64) -> String {
        let mut changed = false;
        if kind == "INPUT_LIMIT" && self.last_end > 2 {
            self.checkpoint.input_size_rejected = true;
            self.checkpoint.chunk_chars =
                self.checkpoint.chunk_chars.min((self.last_end / 2).max(2));
            if input_limit > 0 {
                self.checkpoint.request_window = self.checkpoint.request_window.min(input_limit);
            }
            changed = true;
        }
        if kind == "TRUNCATED" {
            let can_increase =
                self.last_output_tokens < (self.checkpoint.request_window / 8).min(MAX_OUTPUT);
            self.checkpoint.more_output = can_increase;
            self.checkpoint.output_exhausted = !can_increase;
            self.checkpoint.tried_harness_budget = self.last_output_tokens == HARNESS_OUTPUT;
            changed = true;
        }
        let action = if self.checkpoint.output_exhausted {
            "outputExhausted"
        } else if kind != "INPUT_LIMIT" || self.last_end <= 2 {
            "throwFailure"
        } else {
            self.size_rejections += 1;
            if self.size_rejections > REQUEST_REJECTION_LIMIT {
                "throwFailure"
            } else {
                "retry"
            }
        };
        json!({
            "action": action,
            "changed": changed,
            "checkpoint": checkpoint_json(&self.checkpoint),
        })
        .to_string()
    }

    fn finish_level(&mut self) -> String {
        if self.checkpoint.summaries.is_empty() {
            return json!({"action": "noContent"}).to_string();
        }
        let summary_chars: i64 = self
            .checkpoint
            .summaries
            .iter()
            .map(|summary| summary.encode_utf16().count() as i64 + 2)
            .sum();
        if (self.checkpoint.summaries.len() > 1 || self.total_chars > 1_024)
            && summary_chars >= self.total_chars
        {
            self.checkpoint.offset = 0;
            self.checkpoint.summaries.clear();
            return json!({
                "action": "noProgress",
                "checkpoint": checkpoint_json(&self.checkpoint),
            })
            .to_string();
        }
        if self.checkpoint.summaries.len() == 1 {
            return json!({
                "action": "return",
                "text": self.checkpoint.summaries[0],
            })
            .to_string();
        }
        if summary_chars <= COMBINE_CHAR_LIMIT {
            let combined = self.checkpoint.summaries.join("\n\n");
            let budget = COMBINE_TOKEN_LIMIT.min(self.checkpoint.request_window / 8);
            if estimate_tokens(&combined) as i64 <= budget {
                return json!({"action": "return", "text": combined}).to_string();
            }
        }
        let previous = std::mem::take(&mut self.checkpoint.summaries);
        self.checkpoint.sources = previous;
        self.checkpoint.level += 1;
        self.checkpoint.offset = 0;
        self.total_chars = 0;
        json!({
            "action": "nextLevel",
            "checkpoint": checkpoint_json(&self.checkpoint),
        })
        .to_string()
    }

    fn push_segment(&mut self, segment: &str) -> String {
        let units: Vec<u16> = segment.encode_utf16().collect();
        let mut start = 0usize;
        if self.skip_remaining > 0 {
            let skip = (self.skip_remaining as usize).min(units.len());
            self.skip_remaining -= skip as i64;
            start = skip;
        }
        let max_chars = self.chunk_max.max(2);
        let mut chunks = Vec::new();
        while start < units.len() {
            let room = max_chars.saturating_sub(self.chunk_buffer.len());
            let mut end = start + room.min(units.len() - start);
            if end < units.len()
                && end > start
                && (0xD800..=0xDBFF).contains(&units[end - 1])
                && (0xDC00..=0xDFFF).contains(&units[end])
            {
                end -= 1;
            }
            if end == start {
                chunks.push(take_chunk(&mut self.chunk_buffer));
                continue;
            }
            self.chunk_buffer.extend_from_slice(&units[start..end]);
            start = end;
            if self.chunk_buffer.len() == max_chars {
                chunks.push(take_chunk(&mut self.chunk_buffer));
            }
        }
        json!({"chunks": chunks}).to_string()
    }

    fn finish_chunks(&mut self) -> String {
        let chunks = if self.chunk_buffer.is_empty() {
            Vec::new()
        } else {
            vec![take_chunk(&mut self.chunk_buffer)]
        };
        json!({"chunks": chunks}).to_string()
    }

    pub fn apply_json(&mut self, input_json: &str) -> Option<String> {
        let request: Value = serde_json::from_str(input_json).ok()?;
        match request["op"].as_str()? {
            "snapshot" => Some(self.snapshot()),
            "beginLevel" => Some(self.begin_level(request["totalChars"].as_i64()?)),
            "nextRequest" => Some(self.next_request(request["pending"].as_str()?)),
            "accept" => Some(self.accept(request["summary"].as_str()?)),
            "pushSegment" => Some(self.push_segment(request["segment"].as_str()?)),
            "finishChunks" => Some(self.finish_chunks()),
            "fail" => Some(self.fail(
                request["kind"].as_str()?,
                request["inputLimit"].as_i64().unwrap_or(0),
            )),
            "finishLevel" => Some(self.finish_level()),
            _ => None,
        }
    }
}

#[cfg(test)]
#[path = "compaction_batch_tests.rs"]
mod tests;
