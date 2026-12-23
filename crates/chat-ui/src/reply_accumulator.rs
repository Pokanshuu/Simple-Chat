//! Streaming reply block accumulator (formerly the Kotlin `ReplyAccumulator`).
//!
//! A streamed Anthropic-compatible reply is a sequence of content blocks
//! (`thinking`, `tool_use`, `search_result`, `fetch_result`, `text`, ...).
//! Block deltas carry an `index` that is scoped to **this response**, not to
//! the final stored timeline, so the accumulator keeps one response-scoped
//! index → entry map while appending to the entry list.
//!
//! The state machine is owned by Rust; Kotlin only serializes blocks/events
//! to JSON and keeps the Compose-facing facade (`ReplyAccumulator`). The
//! block JSON dialect is the existing `ReplyBlocks` serialization: a sealed
//! `ReplyBlock` list with `"type"` discriminator (`"text"`, `"thinking"`,
//! `"tool_use"`, `"search_result"`, `"fetch_result"`), omitted nulls and
//! `inherited` never encoded when false.
//!
//! Behaviour preserved from the Kotlin implementation:
//!
//! * `BlockStart { index, block }` appends a new entry (even when `index`
//!   already maps to an older entry; the newer entry wins the mapping),
//!   records `startedAt = now` for a newly started `Thinking` block whose
//!   `startedAt` was absent, and marks the entry as belonging to the current
//!   response. `BlockStop` removes the mapping **after** closing the block.
//! * `TextDelta` appends to `Text` blocks only; `ThinkingDelta` appends to
//!   `Thinking` blocks only; empty deltas are ignored. Unknown indices and
//!   kind mismatches are ignored (no error).
//! * `SignatureDelta` appends to `Thinking.signature` only (a missing
//!   signature starts from `Some("")`, exactly like the old `StringBuilder`
//!   path, so even an empty delta turns `None` into `Some("")`).
//! * `CitationDelta` adds to `Text.citations` only, de-duplicated by `url`
//!   (first wins; initial citations also participate). Until the first
//!   citation delta arrives the original citation list (including any
//!   duplicate urls) is kept untouched.
//! * `Title` sets the server-generated title; `Stopped` assigns the stop
//!   reason (including clearing it to `None`).
//! * `settle(now)` closes every still-open `Thinking` block that belongs to
//!   the current response (`endedAt = max(now, startedAt)`), leaves seeded
//!   entries and already-closed blocks alone, and clears the index map.
//!   Refusal never deletes content: `stopReason = "refusal"` keeps every
//!   block, text and thinking already received.
//! * `thinkingMillis(now)` sums every `Thinking` block that has a
//!   `startedAt`, using its `endedAt` when closed or `now` while open in the
//!   current response; `None` when no block contributes. Each duration is
//!   clamped at zero.
//! * `answer` / `thinking` concatenate all non-empty `Text.text` /
//!   `Thinking.thinking` values in block order.
//! * `seed(blocks)` replaces the entries with the provided blocks (marked as
//!   coming from a previous response, so `settle` never closes their open
//!   thinking blocks), clears the response-scoped index map and resets the
//!   stop reason. `title` is preserved. A continuation response's block
//!   indices restart at 0 and therefore never overwrite the seeded blocks.
//!
//! Unknown / untouched block kinds (`tool_use`, `search_result`,
//! `fetch_result` and any future shape) are kept as raw JSON values and
//! returned unchanged. `Text` / `Thinking` blocks rebuild their managed
//! fields on top of the original JSON object so extra fields (for example
//! `inherited`) survive.

use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::HashMap;

/// One citation attached to a `Text` block (mirror of Kotlin `Citation`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Citation {
    pub url: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
    #[serde(default)]
    pub cited_text: String,
}

/// One streamed block event. JSON is internally tagged with `type` and
/// camelCase variant/field names, for example
/// `{"type":"blockStart","index":0,"block":{...}}`,
/// `{"type":"textDelta","index":1,"text":"abc"}`,
/// `{"type":"citationDelta","index":1,"citation":{...}}`,
/// `{"type":"title","text":"..."}`, `{"type":"stopped","reason":"end_turn"}`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ReplyAccumulatorEvent {
    BlockStart {
        index: i64,
        block: Value,
    },
    TextDelta {
        index: i64,
        text: String,
    },
    ThinkingDelta {
        index: i64,
        text: String,
    },
    SignatureDelta {
        index: i64,
        signature: String,
    },
    CitationDelta {
        index: i64,
        citation: Citation,
    },
    BlockStop {
        index: i64,
    },
    Title {
        text: String,
    },
    Stopped {
        #[serde(default)]
        reason: Option<String>,
    },
}

/// One materialized accumulator snapshot. `blocks` is the full timeline in
/// block order; `title` / `stopReason` / `answer` / `thinking` are the exact
/// values the public getters return at this moment.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct ReplyAccumulatorSnapshot {
    pub blocks: Vec<Value>,
    pub title: Option<String>,
    pub stop_reason: Option<String>,
    pub answer: String,
    pub thinking: String,
}

#[derive(Debug, Clone, PartialEq)]
enum BlockState {
    Text {
        /// Original JSON object (extra fields are preserved on output).
        base: Map<String, Value>,
        text: String,
        /// Original citations until the first citation delta; de-duplicated
        /// (first url wins) afterwards.
        citations: Vec<Citation>,
        citations_deduped: bool,
    },
    Thinking {
        base: Map<String, Value>,
        thinking: String,
        signature: Option<String>,
        started_at: Option<i64>,
        ended_at: Option<i64>,
    },
    Other(Value),
}

#[derive(Debug, Clone, PartialEq)]
struct Entry {
    state: BlockState,
    from_current_response: bool,
}

/// Rust-owned accumulator state. It stores only response-local data; no
/// handle, Android object or thread is retained here.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct ReplyAccumulatorState {
    entries: Vec<Entry>,
    index_of: HashMap<i64, usize>,
    title: Option<String>,
    stop_reason: Option<String>,
}

impl ReplyAccumulatorState {
    /// A fresh empty accumulator.
    pub fn new() -> Self {
        Self::default()
    }

    /// Restores a snapshot produced by [`Self::snapshot`]. A malformed
    /// snapshot or an unreadable block is an `Err`; callers decide whether to
    /// fall back to [`Self::default`]. Restored entries belong to a previous
    /// response (`from_current_response = false`), mirroring [`Self::seed`].
    pub fn restore(snapshot_json: &str) -> Result<Self, String> {
        let snapshot: ReplyAccumulatorSnapshot = serde_json::from_str(snapshot_json)
            .map_err(|error| format!("bad snapshot: {error}"))?;
        let mut state = Self::default();
        state.entries = snapshot
            .blocks
            .iter()
            .map(|block| {
                parse_block(block).map(|block| Entry {
                    state: block,
                    from_current_response: false,
                })
            })
            .collect::<Result<Vec<_>, _>>()?;
        state.title = snapshot.title;
        state.stop_reason = snapshot.stop_reason;
        Ok(state)
    }

    /// Parses one event JSON and applies it. A malformed / rejected event
    /// returns `Err` and leaves the state completely untouched.
    pub fn apply_json(&mut self, event_json: &str, now: i64) -> Result<(), String> {
        let event: ReplyAccumulatorEvent =
            serde_json::from_str(event_json).map_err(|error| format!("bad event: {error}"))?;
        // Validate a BlockStart payload before touching any state so a
        // malformed block is rejected atomically (like any other bad event).
        if let ReplyAccumulatorEvent::BlockStart { block, .. } = &event {
            parse_block(block)?;
        }
        self.apply(&event, now);
        Ok(())
    }

    /// Applies one already-parsed event.
    pub fn apply(&mut self, event: &ReplyAccumulatorEvent, now: i64) {
        match event {
            ReplyAccumulatorEvent::BlockStart { index, block } => {
                // Parse before mutating so a rejected block never leaves a
                // half-applied entry or a stale index mapping.
                match parse_block(block) {
                    Ok(parsed) => {
                        let parsed = with_start(parsed, now);
                        self.index_of.insert(*index, self.entries.len());
                        self.entries.push(Entry {
                            state: parsed,
                            from_current_response: true,
                        });
                    }
                    Err(_) => {
                        // The Kotlin facade never sends an unparseable block;
                        // ignoring it keeps the old "no throw from consume"
                        // shape if a hand-written event is malformed.
                    }
                }
            }
            ReplyAccumulatorEvent::TextDelta { index, text } => {
                if text.is_empty() {
                    return;
                }
                if let Some(entry) = self.entry_at(*index) {
                    if let BlockState::Text { text: current, .. } = &mut entry.state {
                        current.push_str(text);
                    }
                }
            }
            ReplyAccumulatorEvent::ThinkingDelta { index, text } => {
                if text.is_empty() {
                    return;
                }
                if let Some(entry) = self.entry_at(*index) {
                    if let BlockState::Thinking { thinking, .. } = &mut entry.state {
                        thinking.push_str(text);
                    }
                }
            }
            ReplyAccumulatorEvent::SignatureDelta { index, signature } => {
                if let Some(entry) = self.entry_at(*index) {
                    if let BlockState::Thinking {
                        signature: current, ..
                    } = &mut entry.state
                    {
                        // Old `appendSignature`: a missing signature starts
                        // from `""` and the delta is always appended (even an
                        // empty delta turns `None` into `Some("")`).
                        let mut combined = current.take().unwrap_or_default();
                        combined.push_str(signature);
                        *current = Some(combined);
                    }
                }
            }
            ReplyAccumulatorEvent::CitationDelta { index, citation } => {
                if let Some(entry) = self.entry_at(*index) {
                    if let BlockState::Text {
                        citations,
                        citations_deduped,
                        ..
                    } = &mut entry.state
                    {
                        if !*citations_deduped {
                            // Build the url→citation map lazily from the
                            // original list: first occurrence wins.
                            let mut unique: Vec<Citation> = Vec::with_capacity(citations.len());
                            for existing in citations.iter() {
                                if !unique.iter().any(|kept| kept.url == existing.url) {
                                    unique.push(existing.clone());
                                }
                            }
                            *citations = unique;
                            *citations_deduped = true;
                        }
                        if !citations
                            .iter()
                            .any(|existing| existing.url == citation.url)
                        {
                            citations.push(citation.clone());
                        }
                    }
                }
            }
            ReplyAccumulatorEvent::BlockStop { index } => {
                if let Some(entry) = self.entry_at(*index) {
                    if entry.from_current_response {
                        if let BlockState::Thinking {
                            started_at: Some(started_at),
                            ended_at,
                            ..
                        } = &mut entry.state
                        {
                            if ended_at.is_none() {
                                *ended_at = Some((*started_at).max(now));
                            }
                        }
                    }
                }
                self.index_of.remove(index);
            }
            ReplyAccumulatorEvent::Title { text } => {
                self.title = Some(text.clone());
            }
            ReplyAccumulatorEvent::Stopped { reason } => {
                self.stop_reason = reason.clone();
            }
        }
    }

    /// Starts a continuation from already-received blocks. The blocks are
    /// treated as coming from the previous response: `settle` must not close
    /// their unfinished thinking blocks with the new response's clock. The
    /// response-scoped index map and stop reason are cleared; `title` is
    /// untouched. Returns `Err` (leaving the state untouched) when the JSON is
    /// not a valid list of blocks.
    pub fn seed(&mut self, blocks_json: &str) -> Result<(), String> {
        let blocks: Vec<Value> =
            serde_json::from_str(blocks_json).map_err(|error| format!("bad blocks: {error}"))?;
        let entries = blocks
            .iter()
            .map(|block| {
                parse_block(block).map(|state| Entry {
                    state,
                    from_current_response: false,
                })
            })
            .collect::<Result<Vec<_>, _>>()?;
        self.entries = entries;
        self.index_of.clear();
        self.stop_reason = None;
        Ok(())
    }

    /// Closes every still-open `Thinking` block that belongs to this
    /// response at `now` and forgets the response-scoped index mapping.
    pub fn settle(&mut self, now: i64) {
        for entry in &mut self.entries {
            if entry.from_current_response {
                if let BlockState::Thinking {
                    started_at: Some(started_at),
                    ended_at,
                    ..
                } = &mut entry.state
                {
                    if ended_at.is_none() {
                        *ended_at = Some((*started_at).max(now));
                    }
                }
            }
        }
        self.index_of.clear();
    }

    /// Total thinking time in milliseconds at `now`, or `None` when no block
    /// contributes. Mirrors the old per-block `thinkingMillis` + sum:
    /// an open block of the current response counts up to `now`; seeded /
    /// closed blocks use their own `endedAt`; a block without `startedAt`
    /// contributes nothing; each duration is clamped at zero.
    pub fn thinking_millis(&self, now: i64) -> Option<i64> {
        let mut total: Option<i64> = None;
        for entry in &self.entries {
            if let BlockState::Thinking {
                started_at: Some(started_at),
                ended_at,
                ..
            } = &entry.state
            {
                let Some(end) = ended_at.or(if entry.from_current_response {
                    Some(now)
                } else {
                    None
                }) else {
                    continue;
                };
                let start = *started_at as i128;
                let end = end as i128;
                let duration = (end - start).max(0).min(i64::MAX as i128) as i64;
                total = Some(total.unwrap_or(0).saturating_add(duration));
            }
        }
        total
    }

    /// Concatenation of every non-empty `Text.text` in block order.
    pub fn answer(&self) -> String {
        let mut out = String::new();
        for entry in &self.entries {
            if let BlockState::Text { text, .. } = &entry.state {
                out.push_str(text);
            }
        }
        out
    }

    /// Concatenation of every non-empty `Thinking.thinking` in block order.
    pub fn thinking(&self) -> String {
        let mut out = String::new();
        for entry in &self.entries {
            if let BlockState::Thinking { thinking, .. } = &entry.state {
                out.push_str(thinking);
            }
        }
        out
    }

    /// Server-generated title received via `Title`, if any.
    pub fn title(&self) -> Option<&str> {
        self.title.as_deref()
    }

    /// Stop reason received via `Stopped`, if any.
    pub fn stop_reason(&self) -> Option<&str> {
        self.stop_reason.as_deref()
    }

    /// Materializes the current blocks and derived strings.
    pub fn snapshot(&self) -> ReplyAccumulatorSnapshot {
        ReplyAccumulatorSnapshot {
            blocks: self
                .entries
                .iter()
                .map(|entry| block_to_value(&entry.state))
                .collect(),
            title: self.title.clone(),
            stop_reason: self.stop_reason.clone(),
            answer: self.answer(),
            thinking: self.thinking(),
        }
    }

    /// Serializes [`Self::snapshot`] as JSON.
    pub fn snapshot_json(&self) -> Result<String, String> {
        serde_json::to_string(&self.snapshot()).map_err(|error| format!("bad snapshot: {error}"))
    }

    fn entry_at(&mut self, index: i64) -> Option<&mut Entry> {
        let position = *self.index_of.get(&index)?;
        self.entries.get_mut(position)
    }
}

/// Parses one block JSON object into its managed state. `tool_use`,
/// `search_result`, `fetch_result` and any other shape are kept as raw values.
fn parse_block(value: &Value) -> Result<BlockState, String> {
    let Some(object) = value.as_object() else {
        return Err("block must be a JSON object".to_string());
    };
    match object.get("type").and_then(Value::as_str) {
        Some("text") => {
            let text = match object.get("text") {
                None | Some(Value::Null) => String::new(),
                Some(Value::String(text)) => text.clone(),
                Some(_) => return Err("text block `text` must be a string".to_string()),
            };
            let citations = match object.get("citations") {
                None | Some(Value::Null) => Vec::new(),
                Some(value) => serde_json::from_value::<Vec<Citation>>(value.clone())
                    .map_err(|error| format!("bad text citations: {error}"))?,
            };
            Ok(BlockState::Text {
                base: object.clone(),
                text,
                citations,
                citations_deduped: false,
            })
        }
        Some("thinking") => {
            let thinking = match object.get("thinking") {
                None | Some(Value::Null) => String::new(),
                Some(Value::String(thinking)) => thinking.clone(),
                Some(_) => return Err("thinking block `thinking` must be a string".to_string()),
            };
            let signature = match object.get("signature") {
                None | Some(Value::Null) => None,
                Some(Value::String(signature)) => Some(signature.clone()),
                Some(_) => return Err("thinking block `signature` must be a string".to_string()),
            };
            let started_at = optional_i64(object, "startedAt")?;
            let ended_at = optional_i64(object, "endedAt")?;
            Ok(BlockState::Thinking {
                base: object.clone(),
                thinking,
                signature,
                started_at,
                ended_at,
            })
        }
        _ => Ok(BlockState::Other(value.clone())),
    }
}

fn optional_i64(object: &Map<String, Value>, field: &str) -> Result<Option<i64>, String> {
    match object.get(field) {
        None | Some(Value::Null) => Ok(None),
        Some(value) => value
            .as_i64()
            .map(Some)
            .ok_or_else(|| format!("`{field}` must be an integer")),
    }
}

/// `BlockStart` seeds `startedAt = now` for a `Thinking` block that does not
/// carry one yet (old `withStart`).
fn with_start(state: BlockState, now: i64) -> BlockState {
    match state {
        BlockState::Thinking {
            base,
            thinking,
            signature,
            started_at,
            ended_at,
        } => BlockState::Thinking {
            base,
            thinking,
            signature,
            started_at: started_at.or(Some(now)),
            ended_at,
        },
        other => other,
    }
}

fn block_to_value(state: &BlockState) -> Value {
    match state {
        BlockState::Text {
            base,
            text,
            citations,
            ..
        } => {
            let mut object = base.clone();
            object.insert("type".to_string(), Value::String("text".to_string()));
            object.insert("text".to_string(), Value::String(text.clone()));
            object.insert(
                "citations".to_string(),
                serde_json::to_value(citations).unwrap_or_else(|_| Value::Array(Vec::new())),
            );
            Value::Object(object)
        }
        BlockState::Thinking {
            base,
            thinking,
            signature,
            started_at,
            ended_at,
        } => {
            let mut object = base.clone();
            object.insert("type".to_string(), Value::String("thinking".to_string()));
            object.insert("thinking".to_string(), Value::String(thinking.clone()));
            match signature {
                Some(signature) => {
                    object.insert("signature".to_string(), Value::String(signature.clone()));
                }
                None => {
                    object.remove("signature");
                }
            }
            match started_at {
                Some(started_at) => {
                    object.insert("startedAt".to_string(), json!(started_at));
                }
                None => {
                    object.remove("startedAt");
                }
            }
            match ended_at {
                Some(ended_at) => {
                    object.insert("endedAt".to_string(), json!(ended_at));
                }
                None => {
                    object.remove("endedAt");
                }
            }
            Value::Object(object)
        }
        BlockState::Other(value) => value.clone(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn text(value: &str) -> Value {
        json!({ "type": "text", "text": value, "citations": [] })
    }

    fn thinking(value: &str) -> Value {
        json!({ "type": "thinking", "thinking": value })
    }

    fn block_start(index: i64, block: Value) -> ReplyAccumulatorEvent {
        ReplyAccumulatorEvent::BlockStart { index, block }
    }

    fn text_delta(index: i64, text: &str) -> ReplyAccumulatorEvent {
        ReplyAccumulatorEvent::TextDelta {
            index,
            text: text.to_string(),
        }
    }

    fn thinking_delta(index: i64, text: &str) -> ReplyAccumulatorEvent {
        ReplyAccumulatorEvent::ThinkingDelta {
            index,
            text: text.to_string(),
        }
    }

    fn citation(url: &str, title: Option<&str>, cited: &str) -> Citation {
        Citation {
            url: url.to_string(),
            title: title.map(str::to_string),
            cited_text: cited.to_string(),
        }
    }

    /// Old Kotlin `ReplyAccumulatorTest` scenario 1.
    #[test]
    fn long_stream_snapshots_stay_unchanged_while_more_deltas_arrive() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("")), 1_000);
        acc.apply(&block_start(1, text("")), 1_000);
        for _ in 0..10_000 {
            acc.apply(&thinking_delta(0, "why"), 2_000);
            acc.apply(
                &ReplyAccumulatorEvent::SignatureDelta {
                    index: 0,
                    signature: "s".to_string(),
                },
                2_000,
            );
            acc.apply(&text_delta(1, "answer"), 2_000);
        }
        acc.apply(
            &ReplyAccumulatorEvent::CitationDelta {
                index: 1,
                citation: citation("https://test/one", None, ""),
            },
            2_100,
        );
        let checkpoint = acc.snapshot();
        assert_eq!(acc.snapshot(), checkpoint);
        acc.apply(&thinking_delta(0, " next"), 2_200);
        acc.apply(&text_delta(1, " complete"), 2_200);
        acc.apply(
            &ReplyAccumulatorEvent::CitationDelta {
                index: 1,
                citation: citation("https://test/two", None, ""),
            },
            2_200,
        );
        acc.settle(3_000);

        let (saved_thought, saved_text) = match &checkpoint.blocks[..] {
            [Value::Object(thought), Value::Object(text)] => (thought, text),
            other => panic!("expected two object blocks, got {other:?}"),
        };
        assert_eq!(saved_thought["thinking"], json!("why".repeat(10_000)));
        assert_eq!(saved_thought["signature"], json!("s".repeat(10_000)));
        assert!(saved_thought.get("endedAt").is_none());
        assert_eq!(saved_text["text"], json!("answer".repeat(10_000)));
        assert_eq!(saved_text["citations"].as_array().map(Vec::len), Some(1));
        assert_eq!(checkpoint.answer, "answer".repeat(10_000));
        assert_eq!(checkpoint.thinking, "why".repeat(10_000));
        // The snapshot is an immutable value: later events never mutate it.
        assert_eq!(acc.answer(), "answer".repeat(10_000) + " complete");
        assert_eq!(acc.thinking(), "why".repeat(10_000) + " next");
        assert_eq!(acc.thinking_millis(9_000), Some(2_000));
    }

    #[test]
    fn continuation_never_closes_a_prior_unfinished_block_using_the_new_clock() {
        let old = json!({
            "type": "thinking",
            "thinking": "previous",
            "startedAt": 1_700_000_000_000_i64,
        });
        let mut acc = ReplyAccumulatorState::new();
        acc.seed(&serde_json::to_string(&vec![old.clone()]).unwrap())
            .unwrap();
        acc.apply(&block_start(0, thinking("current")), 1_000);
        acc.settle(2_000);
        let blocks = acc.snapshot().blocks;
        assert_eq!(blocks[0], old);
        // Only the new response's closed thinking block contributes; the
        // seeded open block is never closed or counted with the new clock.
        assert_eq!(acc.thinking_millis(2_000), Some(1_000));
    }

    #[test]
    fn text_deltas_accumulate_by_index() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, text("")), 1_000);
        acc.apply(&text_delta(0, "雨是从"), 1_001);
        acc.apply(&text_delta(0, "傍晚开始下的"), 1_002);
        assert_eq!(acc.answer(), "雨是从傍晚开始下的");
    }

    #[test]
    fn unknown_index_deltas_are_ignored_without_error() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&text_delta(9, "幽灵"), 1_000);
        assert!(acc.snapshot().blocks.is_empty());
        assert_eq!(acc.answer(), "");
        assert_eq!(acc.thinking_millis(1_000), None);
    }

    #[test]
    fn thinking_block_records_start_and_end_times() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("")), 1_000);
        acc.apply(&thinking_delta(0, "先想一下"), 1_100);
        acc.apply(&ReplyAccumulatorEvent::BlockStop { index: 0 }, 3_000);
        let block = &acc.snapshot().blocks[0];
        assert_eq!(block["startedAt"], json!(1_000));
        assert_eq!(block["endedAt"], json!(3_000));
        assert_eq!(acc.thinking_millis(9_999), Some(2_000));
    }

    #[test]
    fn open_thinking_uses_current_time() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("")), 1_000);
        assert_eq!(acc.thinking_millis(5_000), Some(4_000));
        assert_eq!(acc.thinking_millis(500), Some(0));
    }

    #[test]
    fn null_thinking_millis_without_thinking_blocks() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, text("正文")), 1_000);
        assert_eq!(acc.thinking_millis(5_000), None);
    }

    #[test]
    fn signature_deltas_append_to_thinking() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(
            &block_start(0, json!({"type":"thinking","thinking":"想"})),
            1_000,
        );
        acc.apply(
            &ReplyAccumulatorEvent::SignatureDelta {
                index: 0,
                signature: "abc".to_string(),
            },
            1_100,
        );
        acc.apply(
            &ReplyAccumulatorEvent::SignatureDelta {
                index: 0,
                signature: "def".to_string(),
            },
            1_200,
        );
        assert_eq!(acc.snapshot().blocks[0]["signature"], json!("abcdef"));
    }

    #[test]
    fn empty_signature_delta_turns_missing_signature_into_empty_string() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("想")), 1_000);
        assert!(acc.snapshot().blocks[0].get("signature").is_none());
        acc.apply(
            &ReplyAccumulatorEvent::SignatureDelta {
                index: 0,
                signature: String::new(),
            },
            1_000,
        );
        assert_eq!(acc.snapshot().blocks[0]["signature"], json!(""));
    }

    #[test]
    fn signature_seeded_in_initial_thinking_is_kept_and_extended() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(
            &block_start(
                0,
                json!({"type":"thinking","thinking":"想","signature":"pre"}),
            ),
            1_000,
        );
        acc.apply(
            &ReplyAccumulatorEvent::SignatureDelta {
                index: 0,
                signature: "post".to_string(),
            },
            1_100,
        );
        assert_eq!(acc.snapshot().blocks[0]["signature"], json!("prepost"));
    }

    #[test]
    fn citations_are_deduplicated_by_url_within_a_block() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, text("甲")), 1_000);
        acc.apply(
            &ReplyAccumulatorEvent::CitationDelta {
                index: 0,
                citation: citation("https://a/1", Some("标题"), "甲"),
            },
            1_100,
        );
        acc.apply(
            &ReplyAccumulatorEvent::CitationDelta {
                index: 0,
                citation: citation("https://a/1", Some("标题"), "甲更多"),
            },
            1_200,
        );
        let block = &acc.snapshot().blocks[0];
        assert_eq!(block["citations"].as_array().map(Vec::len), Some(1));
        assert_eq!(block["citations"][0]["citedText"], json!("甲"));
    }

    #[test]
    fn initial_citations_participate_in_url_deduplication() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(
            &block_start(
                0,
                json!({
                    "type": "text",
                    "text": "甲",
                    "citations": [
                        {"url": "https://a/1", "title": "旧", "citedText": "甲"},
                        {"url": "https://a/2", "citedText": "甲"},
                    ],
                }),
            ),
            1_000,
        );
        // No citation delta yet: original list stays exactly as received.
        assert_eq!(
            acc.snapshot().blocks[0]["citations"]
                .as_array()
                .map(Vec::len),
            Some(2)
        );
        acc.apply(
            &ReplyAccumulatorEvent::CitationDelta {
                index: 0,
                citation: citation("https://a/1", Some("新"), "更多"),
            },
            1_100,
        );
        acc.apply(
            &ReplyAccumulatorEvent::CitationDelta {
                index: 0,
                citation: citation("https://a/3", None, ""),
            },
            1_200,
        );
        let citations = acc.snapshot().blocks[0]["citations"]
            .as_array()
            .unwrap()
            .clone();
        assert_eq!(citations.len(), 3);
        assert_eq!(citations[0]["title"], json!("旧"));
        assert_eq!(citations[1]["url"], json!("https://a/2"));
        assert_eq!(citations[2]["url"], json!("https://a/3"));
    }

    #[test]
    fn citation_delta_on_non_text_and_wrong_kind_deltas_are_ignored() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("想")), 1_000);
        acc.apply(&text_delta(0, "不"), 1_000);
        acc.apply(
            &ReplyAccumulatorEvent::CitationDelta {
                index: 0,
                citation: citation("https://a/1", None, ""),
            },
            1_000,
        );
        acc.apply(
            &ReplyAccumulatorEvent::SignatureDelta {
                index: 0,
                signature: "sig".to_string(),
            },
            1_100,
        );
        let block = &acc.snapshot().blocks[0];
        assert_eq!(block["thinking"], json!("想"));
        assert_eq!(block["signature"], json!("sig"));
        assert!(acc.answer().is_empty());
    }

    #[test]
    fn multiple_blocks_keep_arrival_order() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("")), 1_000);
        acc.apply(&ReplyAccumulatorEvent::BlockStop { index: 0 }, 2_000);
        acc.apply(
            &block_start(
                1,
                json!({"type":"tool_use","id":"t1","name":"deepseek_web_search","kind":"search","action":"search","queries":["天气"]}),
            ),
            2_100,
        );
        acc.apply(
            &block_start(
                2,
                json!({"type":"search_result","toolUseId":"t1","kind":"search","results":[{"url":"https://a/1","title":"甲"}]}),
            ),
            3_000,
        );
        acc.apply(&block_start(3, text("")), 3_100);
        acc.apply(&text_delta(3, "回答"), 3_200);

        let snapshot = acc.snapshot();
        assert_eq!(snapshot.blocks.len(), 4);
        assert_eq!(snapshot.blocks[1]["type"], json!("tool_use"));
        assert_eq!(snapshot.blocks[2]["type"], json!("search_result"));
        assert_eq!(
            snapshot.blocks[2]["results"][0]["url"],
            json!("https://a/1")
        );
        assert_eq!(snapshot.answer, "回答");
    }

    #[test]
    fn block_indices_can_restart_in_a_new_response() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, text("甲")), 1_000);
        acc.apply(&ReplyAccumulatorEvent::BlockStop { index: 0 }, 1_100);
        acc.apply(&block_start(0, text("乙")), 1_200);
        acc.apply(&text_delta(0, "丙"), 1_300);
        assert_eq!(acc.answer(), "甲乙丙");
    }

    #[test]
    fn block_start_for_an_already_mapped_index_appends_and_remaps() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, text("旧")), 1_000);
        // No block stop: the same response index starts another block. Old
        // `indexOf[index] = entries.size` appended and re-pointed the index.
        acc.apply(&block_start(0, text("新")), 1_100);
        acc.apply(&text_delta(0, "增"), 1_200);
        assert_eq!(acc.answer(), "旧新增");
        // BlockStop now only closes/removes the mapping to the newer block.
        acc.apply(&ReplyAccumulatorEvent::BlockStop { index: 0 }, 1_300);
        acc.apply(&text_delta(0, "弃"), 1_400);
        assert_eq!(acc.answer(), "旧新增");
    }

    #[test]
    fn title_and_stop_reason_are_recorded() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(
            &ReplyAccumulatorEvent::Title {
                text: "新标题".to_string(),
            },
            1_000,
        );
        acc.apply(
            &ReplyAccumulatorEvent::Stopped {
                reason: Some("max_tokens".to_string()),
            },
            1_100,
        );
        assert_eq!(acc.title(), Some("新标题"));
        assert_eq!(acc.stop_reason(), Some("max_tokens"));
        let snapshot = acc.snapshot();
        assert_eq!(snapshot.title.as_deref(), Some("新标题"));
        assert_eq!(snapshot.stop_reason.as_deref(), Some("max_tokens"));
        // `Stopped { reason: None }` clears a previously recorded reason.
        acc.apply(&ReplyAccumulatorEvent::Stopped { reason: None }, 1_200);
        assert_eq!(acc.stop_reason(), None);
    }

    #[test]
    fn refusal_keeps_every_received_text_and_thinking_block() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("")), 1_000);
        acc.apply(&thinking_delta(0, "想过"), 1_100);
        acc.apply(
            &block_start(
                1,
                json!({"type":"tool_use","id":"t","name":"deepseek_web_search","kind":"search","action":"search"}),
            ),
            1_200,
        );
        acc.apply(&block_start(2, text("已经写出来的字")), 1_300);
        acc.apply(
            &ReplyAccumulatorEvent::Stopped {
                reason: Some("refusal".to_string()),
            },
            1_400,
        );
        acc.settle(2_000);

        let snapshot = acc.snapshot();
        assert_eq!(snapshot.blocks.len(), 3);
        assert_eq!(snapshot.answer, "已经写出来的字");
        assert_eq!(snapshot.thinking, "想过");
        assert_eq!(snapshot.stop_reason.as_deref(), Some("refusal"));
    }

    #[test]
    fn normal_settle_closes_only_unfinished_current_thinking() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, text("正文")), 1_000);
        acc.apply(&block_start(1, thinking("")), 1_100);
        acc.apply(&thinking_delta(1, "想了"), 1_200);
        acc.apply(
            &ReplyAccumulatorEvent::Stopped {
                reason: Some("end_turn".to_string()),
            },
            1_300,
        );
        acc.settle(4_000);
        let snapshot = acc.snapshot();
        assert_eq!(snapshot.blocks.len(), 2);
        assert_eq!(snapshot.blocks[1]["endedAt"], json!(4_000));
        assert_eq!(snapshot.answer, "正文");
        assert_eq!(snapshot.thinking, "想了");
        // Settle is idempotent: a later settle keeps the first end time.
        acc.settle(9_000);
        assert_eq!(acc.snapshot().blocks[1]["endedAt"], json!(4_000));
        assert_eq!(acc.thinking_millis(9_000), Some(2_900));
    }

    #[test]
    fn settle_clamps_end_time_to_start_when_clock_moved_backwards() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("")), 5_000);
        acc.settle(1_000);
        assert_eq!(acc.snapshot().blocks[0]["endedAt"], json!(5_000));
        assert_eq!(acc.thinking_millis(9_000), Some(0));
    }

    #[test]
    fn continuation_puts_new_content_after_seeded_blocks() {
        let mut acc = ReplyAccumulatorState::new();
        acc.seed(&serde_json::to_string(&vec![text("前半段")]).unwrap())
            .unwrap();
        acc.apply(&block_start(0, text("")), 2_000);
        acc.apply(&text_delta(0, "后半段"), 2_100);
        acc.apply(
            &ReplyAccumulatorEvent::Stopped {
                reason: Some("end_turn".to_string()),
            },
            2_200,
        );
        acc.settle(2_300);
        let snapshot = acc.snapshot();
        assert_eq!(snapshot.blocks.len(), 2);
        assert_eq!(snapshot.answer, "前半段后半段");
    }

    #[test]
    fn continuation_refusal_keeps_both_halves() {
        let mut acc = ReplyAccumulatorState::new();
        acc.seed(&serde_json::to_string(&vec![text("已经写好的半篇")]).unwrap())
            .unwrap();
        acc.apply(&block_start(0, text("这一轮写出来的")), 2_000);
        acc.apply(
            &ReplyAccumulatorEvent::Stopped {
                reason: Some("refusal".to_string()),
            },
            2_100,
        );
        acc.settle(2_200);
        let snapshot = acc.snapshot();
        assert_eq!(snapshot.blocks.len(), 2);
        assert_eq!(snapshot.answer, "已经写好的半篇这一轮写出来的");
    }

    #[test]
    fn continuation_block_indices_restart_without_overwriting_seeded_blocks() {
        let mut acc = ReplyAccumulatorState::new();
        acc.seed(&serde_json::to_string(&vec![text("甲")]).unwrap())
            .unwrap();
        acc.apply(&block_start(0, text("乙")), 2_000);
        assert_eq!(acc.answer(), "甲乙");
    }

    #[test]
    fn seed_clears_response_mapping_and_stop_reason_but_keeps_title() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(
            &ReplyAccumulatorEvent::Title {
                text: "标题".to_string(),
            },
            1_000,
        );
        acc.apply(&block_start(0, text("旧")), 1_000);
        acc.apply(&text_delta(0, "增"), 1_100);
        acc.apply(
            &ReplyAccumulatorEvent::Stopped {
                reason: Some("max_tokens".to_string()),
            },
            1_200,
        );
        acc.seed("[]").unwrap();
        assert_eq!(acc.answer(), "");
        assert_eq!(acc.title(), Some("标题"));
        assert_eq!(acc.stop_reason(), None);
        // Old response-scoped index 0 no longer maps to anything.
        acc.apply(&text_delta(0, "幽灵"), 1_300);
        assert_eq!(acc.answer(), "");
    }

    #[test]
    fn answer_and_thinking_concatenate_non_empty_blocks_in_order() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("")), 1_000);
        acc.apply(&block_start(1, text("")), 1_000);
        acc.apply(&block_start(2, thinking("又")), 1_000);
        acc.apply(&block_start(3, text("乙")), 1_000);
        acc.apply(&block_start(4, text("")), 1_000);
        acc.apply(&thinking_delta(0, "甲"), 1_100);
        acc.apply(&text_delta(1, "甲"), 1_100);
        assert_eq!(acc.answer(), "甲乙");
        assert_eq!(acc.thinking(), "甲又");
    }

    #[test]
    fn thinking_millis_sums_multiple_current_blocks_and_skips_missing_starts() {
        let mut acc = ReplyAccumulatorState::new();
        // A thinking block without startedAt contributes nothing.
        acc.apply(
            &block_start(
                0,
                json!({"type":"thinking","thinking":"旧","startedAt":900,"endedAt":1_500}),
            ),
            500,
        );
        acc.apply(&block_start(1, thinking("")), 1_000);
        acc.apply(&ReplyAccumulatorEvent::BlockStop { index: 1 }, 2_500);
        acc.apply(&block_start(2, thinking("")), 3_000);
        // 600 (closed seeded response) + 1_500 (closed current) + 2_000 (open at 5_000)
        assert_eq!(acc.thinking_millis(5_000), Some(4_100));
    }

    #[test]
    fn unknown_blocks_and_extra_fields_pass_through_unchanged() {
        let mut acc = ReplyAccumulatorState::new();
        let fetch = json!({
            "type": "fetch_result",
            "toolUseId": "t1",
            "kind": "fetch",
            "url": "https://example.test/a",
            "title": "示例",
            "snippet": "片段",
            "siteName": "Example",
            "failed": false,
            "extra": {"nested": [1, 2, 3]},
        });
        acc.apply(&block_start(0, fetch.clone()), 1_000);
        let inherited = json!({
            "type": "thinking",
            "thinking": "旧思考",
            "inherited": true,
            "startedAt": 100,
            "endedAt": 200,
        });
        acc.apply(&block_start(1, inherited.clone()), 1_000);
        let snapshot = acc.snapshot();
        assert_eq!(snapshot.blocks[0], fetch);
        assert_eq!(snapshot.blocks[1], inherited);
        assert_eq!(snapshot.thinking, "旧思考");
    }

    #[test]
    fn apply_json_wire_contract_round_trips_and_rejects_bad_events() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply_json(
            r#"{"type":"blockStart","index":0,"block":{"type":"thinking","thinking":""}}"#,
            1_000,
        )
        .unwrap();
        acc.apply_json(r#"{"type":"thinkingDelta","index":0,"text":"想"}"#, 1_100)
            .unwrap();
        acc.apply_json(
            r#"{"type":"signatureDelta","index":0,"signature":"sig"}"#,
            1_200,
        )
        .unwrap();
        acc.apply_json(r#"{"type":"blockStop","index":0}"#, 2_000)
            .unwrap();
        acc.apply_json(
            r#"{"type":"blockStart","index":1,"block":{"type":"text","text":""}}"#,
            2_100,
        )
        .unwrap();
        acc.apply_json(r#"{"type":"textDelta","index":1,"text":"答"}"#, 2_200)
            .unwrap();
        acc.apply_json(
            r#"{"type":"citationDelta","index":1,"citation":{"url":"https://a/1","citedText":"答"}}"#,
            2_300,
        )
        .unwrap();
        acc.apply_json(r#"{"type":"title","text":"标题"}"#, 2_400)
            .unwrap();
        acc.apply_json(r#"{"type":"stopped","reason":"end_turn"}"#, 2_500)
            .unwrap();

        let snapshot = acc.snapshot();
        assert_eq!(snapshot.blocks.len(), 2);
        assert_eq!(snapshot.blocks[0]["thinking"], json!("想"));
        assert_eq!(snapshot.blocks[0]["signature"], json!("sig"));
        assert_eq!(snapshot.blocks[0]["startedAt"], json!(1_000));
        assert_eq!(snapshot.blocks[0]["endedAt"], json!(2_000));
        assert_eq!(snapshot.blocks[1]["text"], json!("答"));
        assert_eq!(
            snapshot.blocks[1]["citations"][0]["url"],
            json!("https://a/1")
        );
        assert_eq!(snapshot.title.as_deref(), Some("标题"));
        assert_eq!(snapshot.stop_reason.as_deref(), Some("end_turn"));
        assert_eq!(snapshot.answer, "答");
        assert_eq!(snapshot.thinking, "想");

        // Bad events are rejected without mutating anything.
        let before = acc.clone();
        for bad in [
            "not json",
            r#"{"type":"unknownEvent"}"#,
            r#"{"type":"textDelta","index":1}"#,
            r#"{"type":"textDelta","index":"1","text":"x"}"#,
            r#"{"type":"blockStart","index":0,"block":"not-an-object"}"#,
            r#"{"type":"blockStart","index":0,"block":{"type":"text","text":7}}"#,
            r#"{"type":"citationDelta","index":1,"citation":{"title":"missing url"}}"#,
            r#"{"type":"signatureDelta","index":0,"signature":5}"#,
        ] {
            assert!(
                acc.apply_json(bad, 9_000).is_err(),
                "bad event accepted: {bad}"
            );
            assert_eq!(acc, before, "state changed by bad event: {bad}");
        }
        // Rust `serde` accepts an explicit null reason as None; the Kotlin
        // facade encodes a null reason the same way.
        acc.apply_json(r#"{"type":"stopped","reason":null}"#, 9_000)
            .unwrap();
        assert_eq!(acc.stop_reason(), None);
    }

    #[test]
    fn seed_rejects_malformed_or_incompatible_blocks_atomically() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, text("原有")), 1_000);
        let before = acc.clone();
        for bad in [
            "not json",
            r#"{"blocks":[]}"#,
            r#"[{"type":"text","text":7}]"#,
            r#"[{"type":"thinking","startedAt":"soon"}]"#,
            r#"[{"type":"text","citations":[{"title":"no url"}]}]"#,
        ] {
            assert!(acc.seed(bad).is_err(), "bad seed accepted: {bad}");
            assert_eq!(acc, before, "state changed by bad seed: {bad}");
        }
    }

    #[test]
    fn snapshot_round_trips_through_restore_without_changing_behavior() {
        let mut acc = ReplyAccumulatorState::new();
        acc.apply(&block_start(0, thinking("")), 1_000);
        acc.apply(&thinking_delta(0, "想"), 1_100);
        acc.apply(
            &ReplyAccumulatorEvent::SignatureDelta {
                index: 0,
                signature: "sig".to_string(),
            },
            1_200,
        );
        acc.apply(&ReplyAccumulatorEvent::BlockStop { index: 0 }, 2_000);
        acc.apply(&block_start(1, text("")), 2_100);
        acc.apply(&text_delta(1, "答"), 2_200);
        acc.apply(
            &ReplyAccumulatorEvent::Title {
                text: "标题".to_string(),
            },
            2_300,
        );
        acc.apply(
            &ReplyAccumulatorEvent::Stopped {
                reason: Some("end_turn".to_string()),
            },
            2_400,
        );
        let json = acc.snapshot_json().unwrap();
        let restored = ReplyAccumulatorState::restore(&json).unwrap();
        assert_eq!(restored.snapshot(), acc.snapshot());
        // Restored entries never acquire new end times from settle.
        let mut restored = restored;
        restored.settle(9_000);
        assert_eq!(restored.snapshot(), acc.snapshot());
        assert!(ReplyAccumulatorState::restore("not json").is_err());
        assert!(
            ReplyAccumulatorState::restore(r#"{"blocks":[{"type":"text","text":3}]}"#).is_err()
        );
    }

    #[test]
    fn empty_state_snapshot_and_empty_seed_are_well_defined() {
        let mut acc = ReplyAccumulatorState::new();
        let snapshot = acc.snapshot();
        assert!(snapshot.blocks.is_empty());
        assert_eq!(snapshot.answer, "");
        assert_eq!(snapshot.thinking, "");
        assert_eq!(snapshot.title, None);
        assert_eq!(snapshot.stop_reason, None);
        assert_eq!(acc.thinking_millis(1_000), None);
        acc.seed("[]").unwrap();
        assert_eq!(acc.snapshot(), snapshot);
    }
}
