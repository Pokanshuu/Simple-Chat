//! P1-2 `ConversationRuntime`: host-driven conversation / message / turn state
//! machine.
//!
//! The runtime is the single writable owner of the active conversation's
//! canonical messages and the in-flight assistant turn. It is pure: it never
//! touches the network, filesystem, clock, threads or random state. The host
//! (Kotlin/Swift through `chat-core-ffi`) owns HTTP/SSE, Room persistence, the
//! clock (`now_millis`) and the UI frame loop.
//!
//! Contract highlights (audit §4.3 / §4.4):
//! - **Deltas, not snapshots**: `push_stream` accepts a batch of typed
//!   `StreamDelta`s and emits one `MessageDelta` event per incremental delta.
//!   Full `MessageCommitted` snapshots happen only at `begin_turn` (the empty
//!   placeholder), at `finish_turn`, and after `Resync` via `messages()` /
//!   `checkpoint()`.
//! - **Coarse commands, short critical section**: every method is synchronous
//!   and only mutates memory. `cancel_turn` flips the turn phase and returns;
//!   the host closes its socket and calls `finish_turn(Cancelled)` to commit
//!   whatever arrived. Late `push_stream` calls are ignored (acknowledged as
//!   `ignored`) rather than blocking or erroring.
//! - **Ordering**: each batch carries a host-generated `seq`. The batch consumes
//!   `deltas.len()` sequence numbers starting at `seq`; duplicates / replays
//!   return `StaleSequence`, gaps queue a `Resync` and return `SequenceGap`.
//! - **Backpressure**: the outbound event queue is bounded by count and bytes.
//!   Overflow evicts the oldest events (newest commit survives); a caller whose
//!   cursor fell behind the retained window receives a `Resync` event first.
//! - **Pull events**: `poll_events(after_cursor, max)` is idempotent for the
//!   same cursor and returns at most `max` events (plus a `Resync` when the
//!   cursor is broken). Cursors start at 1.
//! - **Checkpoint / load**: `checkpoint` captures the conversation, committed
//!   and live messages, cursor, and the in-flight turn (including the reply
//!   accumulator snapshot). `load` restores them; an in-flight turn is restored
//!   as `Cancelling` so the host resolves a dangling stream with
//!   `finish_turn(Cancelled)` and commits the partial reply.

use std::collections::{BTreeMap, VecDeque};

use chat_core::reply_accumulator::{
    Citation as AccumulatorCitation, ReplyAccumulatorEvent, ReplyAccumulatorState,
};
use serde::{Deserialize, Serialize};
use serde_json::Value;

/// Default maximum number of queued runtime events.
pub const DEFAULT_EVENT_QUEUE_LIMIT: usize = 2_000;
/// Default maximum approximate payload bytes kept in the event queue.
pub const DEFAULT_EVENT_QUEUE_BYTES: usize = 1_000_000;

/// State slices that can be marked dirty / resynchronised.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
pub enum StateSlice {
    Conversations,
    ActiveConversation,
    Messages,
    Turn,
}

/// Message author role.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MessageRole {
    User,
    Assistant,
}

/// Persisted message status (same vocabulary as the old `UiMessage`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MessageStatus {
    Done,
    Streaming,
    Error,
    Stopped,
}

/// Turn phase. `Cancelling` means the host asked to stop; the turn still needs
/// `finish_turn(Cancelled)` to commit the partial reply.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum TurnPhase {
    Streaming,
    Cancelling,
    Finished,
}

/// How the host ended a turn.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TurnOutcome {
    Completed,
    Cancelled,
    Failed { message: String },
}

/// Token usage accumulated for a turn.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TurnUsage {
    pub prompt_tokens: i64,
    pub completion_tokens: i64,
    pub cache_hit_tokens: Option<i64>,
}

/// Canonical message snapshot (also the payload of `MessageCommitted`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimeMessage {
    pub id: String,
    pub role: MessageRole,
    pub content: String,
    pub reasoning: String,
    pub status: MessageStatus,
    /// Bumped only when a full `MessageCommitted` snapshot is produced.
    pub revision: u64,
    pub created_at: i64,
    pub updated_at: i64,
    pub title: Option<String>,
    pub stop_reason: Option<String>,
    pub error_message: Option<String>,
    pub usage: Option<TurnUsage>,
    /// Persisted reply-blocks JSON dialect (`ReplyBlocks`) for block-channel
    /// replies; `None` for plain text streams. A persisted blob, not a hot path.
    pub timeline_json: Option<String>,
}

/// Public turn descriptor.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TurnInfo {
    pub turn_id: String,
    pub message_id: String,
    pub phase: TurnPhase,
    /// Next expected batch `seq` (starts at 1).
    pub next_seq: u64,
    pub started_at: i64,
}

/// Public conversation descriptor.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConversationInfo {
    pub id: String,
    pub title: String,
    pub message_count: u32,
    pub revision: u64,
    pub active: bool,
}

/// Request for `begin_turn`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TurnRequest {
    pub turn_id: String,
    pub conversation_id: String,
    /// Assistant placeholder message id.
    pub message_id: String,
    /// Optional user message appended and committed before the placeholder.
    pub user_message: Option<NewMessage>,
    /// Continuation / seeded turn: reuse the existing assistant message
    /// (`message_id`) and start from its content / timeline instead of adding
    /// an empty placeholder. Mutually exclusive with `user_message`.
    pub seed: Option<TurnSeed>,
    pub now_millis: i64,
}

/// Existing assistant state a seeded turn starts from (continuation).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TurnSeed {
    pub content: String,
    pub reasoning: String,
    /// Persisted `ReplyBlocks` JSON array; when non-empty the turn accumulates
    /// block deltas on top of these blocks (and derives content/reasoning from
    /// the block texts).
    pub timeline_json: Option<String>,
}

/// A message appended by `begin_turn` / `append_message`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NewMessage {
    pub id: String,
    pub content: String,
    pub reasoning: String,
}

/// Result of `begin_turn`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TurnStarted {
    pub turn: TurnInfo,
    pub message: RuntimeMessage,
    pub revision: u64,
}

/// Typed incremental stream input. `BlockStart` carries the block's existing
/// reply-blocks wire JSON (a persisted blob); every other delta is scalar.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StreamDelta {
    /// OpenAI-compatible content delta (no block index).
    Text { text: String },
    /// OpenAI-compatible reasoning delta.
    Reasoning { text: String },
    /// Anthropic block start; `block_json` is one `ReplyBlock` JSON object.
    BlockStart { index: u32, block_json: String },
    /// Anthropic text block delta.
    BlockText { index: u32, text: String },
    /// Anthropic thinking block delta.
    BlockThinking { index: u32, text: String },
    /// Anthropic thinking signature delta.
    Signature { index: u32, signature: String },
    /// Anthropic citation attached to a text block.
    Citation {
        index: u32,
        url: String,
        title: Option<String>,
        cited_text: String,
    },
    /// Anthropic block stop.
    BlockStop { index: u32 },
    /// OpenAI-compatible function-call argument delta (forwarded, not merged).
    ToolCallDelta {
        index: u32,
        id: Option<String>,
        name: Option<String>,
        arguments: Option<String>,
    },
    /// Server-generated conversation title.
    Title { text: String },
    /// Provider stop reason (`end_turn`, `max_tokens`, `refusal`, ...).
    Stopped { reason: Option<String> },
    /// Token usage, usually at the end of the stream.
    Usage {
        prompt_tokens: i64,
        completion_tokens: i64,
        cache_hit_tokens: Option<i64>,
    },
}

/// Typed incremental message payload delivered through `MessageDelta` events.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MessageDelta {
    Text { text: String },
    Reasoning { text: String },
    BlockStart { index: u32, block_json: String },
    BlockText { index: u32, text: String },
    BlockThinking { index: u32, text: String },
    Signature { index: u32, signature: String },
    Citation {
        index: u32,
        url: String,
        title: Option<String>,
        cited_text: String,
    },
    BlockStop { index: u32 },
    ToolCallDelta {
        index: u32,
        id: Option<String>,
        name: Option<String>,
        arguments: Option<String>,
    },
    Title { text: String },
}

/// Host-visible runtime event. Events are queued with a monotonic cursor.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RuntimeEvent {
    /// One incremental delta. Payload contains only this delta (never the whole
    /// message). `seq` is the per-delta sequence number inside the turn.
    MessageDelta {
        message_id: String,
        turn_id: String,
        seq: u64,
        delta: MessageDelta,
    },
    /// Full canonical message snapshot: placeholder at begin, commit at finish,
    /// or the appended user message.
    MessageCommitted {
        message_id: String,
        revision: u64,
        snapshot: Option<RuntimeMessage>,
    },
    /// Active turn appeared, changed phase, or ended (`None`).
    TurnChanged { turn: Option<TurnInfo> },
    /// Slice is dirty; host may fetch `messages()` / `checkpoint()` on demand.
    SliceChanged { slice: StateSlice, revision: u64 },
    /// Cursor fell behind the retained event window (or the host used a cursor
    /// from another runtime); host must resynchronise that slice.
    Resync { slice: StateSlice, revision: u64 },
}

impl RuntimeEvent {
    fn approx_bytes(&self) -> usize {
        match self {
            RuntimeEvent::MessageDelta {
                message_id,
                turn_id,
                delta,
                ..
            } => {
                let payload = match delta {
                    MessageDelta::Text { text }
                    | MessageDelta::Reasoning { text }
                    | MessageDelta::BlockText { text, .. }
                    | MessageDelta::BlockThinking { text, .. }
                    | MessageDelta::Title { text } => text.len(),
                    MessageDelta::BlockStart { block_json, .. } => block_json.len(),
                    MessageDelta::Signature { signature, .. } => signature.len(),
                    MessageDelta::Citation { url, title, cited_text, .. } => {
                        url.len() + title.as_ref().map_or(0, String::len) + cited_text.len()
                    }
                    MessageDelta::BlockStop { .. } => 0,
                    MessageDelta::ToolCallDelta { id, name, arguments, .. } => {
                        id.as_ref().map_or(0, String::len)
                            + name.as_ref().map_or(0, String::len)
                            + arguments.as_ref().map_or(0, String::len)
                    }
                };
                payload + message_id.len() + turn_id.len() + 96
            }
            RuntimeEvent::MessageCommitted {
                message_id,
                snapshot,
                ..
            } => {
                message_id.len()
                    + snapshot.as_ref().map_or(0, |snapshot| {
                        snapshot.content.len()
                            + snapshot.reasoning.len()
                            + snapshot.timeline_json.as_ref().map_or(0, String::len)
                            + snapshot.title.as_ref().map_or(0, String::len)
                            + 160
                    })
                    + 64
            }
            RuntimeEvent::TurnChanged { turn } => {
                96 + turn.as_ref().map_or(0, |turn| turn.turn_id.len() + turn.message_id.len())
            }
            RuntimeEvent::SliceChanged { .. } | RuntimeEvent::Resync { .. } => 48,
        }
    }
}

/// One event batch returned by `poll_events`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EventBatch {
    pub events: Vec<RuntimeEvent>,
    /// Cursor to pass to the next `poll_events` call.
    pub next_cursor: u64,
}

/// Acknowledgement of one `push_stream` batch.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PushAck {
    /// Number of `StreamDelta`s consumed (or 0 when ignored).
    pub accepted: u32,
    /// `true` when the turn is cancelling/finished and the batch was dropped.
    pub ignored: bool,
    /// Next expected batch `seq`.
    pub next_seq: u64,
    pub message_id: String,
    /// Current committed message revision (unchanged by deltas).
    pub revision: u64,
}

/// Result of `finish_turn` (idempotent for the same turn).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TurnSummary {
    pub turn_id: String,
    pub message_id: String,
    pub status: MessageStatus,
    pub revision: u64,
    pub snapshot: RuntimeMessage,
}

/// A window of canonical messages.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MessageWindow {
    pub messages: Vec<RuntimeMessage>,
    pub total: u32,
    pub revision: u64,
}

/// In-flight turn checkpoint: everything needed to resume a dangling stream on
/// reload and commit the partial reply.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TurnCheckpoint {
    pub turn_id: String,
    pub message_id: String,
    pub phase: TurnPhase,
    pub next_seq: u64,
    pub started_at: i64,
    pub plain_answer: String,
    pub plain_reasoning: String,
    /// Full `ReplyAccumulatorSnapshot` JSON (`blocks/title/stopReason/answer/thinking`).
    pub accumulator_snapshot_json: Option<String>,
    pub pending_title: Option<String>,
    pub stop_reason: Option<String>,
    pub usage: Option<TurnUsage>,
}

/// Conversation checkpoint returned by `checkpoint` and restored by `load`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConversationCheckpoint {
    pub conversation_id: String,
    pub title: String,
    pub messages: Vec<RuntimeMessage>,
    pub revision: u64,
    /// Last event cursor at the time of the checkpoint; `load` resumes after it.
    pub cursor: u64,
    pub turn: Option<TurnCheckpoint>,
}

/// Actionable runtime failures.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RuntimeError {
    InvalidState(String),
    NotFound { entity: String, id: String },
    /// Duplicate or replayed batch sequence (strictly increasing required).
    StaleSequence { expected: u64, actual: u64 },
    /// A sequence number was skipped; a `Resync` event was queued.
    SequenceGap { expected: u64, actual: u64 },
    InvalidInput(String),
    Checkpoint(String),
}

impl std::fmt::Display for RuntimeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            RuntimeError::InvalidState(message) => write!(f, "invalid state: {message}"),
            RuntimeError::NotFound { entity, id } => write!(f, "not found: {entity} {id}"),
            RuntimeError::StaleSequence { expected, actual } => {
                write!(f, "stale sequence: expected {expected}, got {actual}")
            }
            RuntimeError::SequenceGap { expected, actual } => {
                write!(f, "sequence gap: expected {expected}, got {actual}")
            }
            RuntimeError::InvalidInput(message) => write!(f, "invalid input: {message}"),
            RuntimeError::Checkpoint(message) => write!(f, "invalid checkpoint: {message}"),
        }
    }
}

impl std::error::Error for RuntimeError {}

#[derive(Debug, Clone, Copy, Default)]
struct Revisions {
    conversations: u64,
    active: u64,
    messages: u64,
    turn: u64,
}

impl Revisions {
    fn get(&self, slice: StateSlice) -> u64 {
        match slice {
            StateSlice::Conversations => self.conversations,
            StateSlice::ActiveConversation => self.active,
            StateSlice::Messages => self.messages,
            StateSlice::Turn => self.turn,
        }
    }

    fn bump(&mut self, slice: StateSlice) -> u64 {
        match slice {
            StateSlice::Conversations => self.conversations += 1,
            StateSlice::ActiveConversation => self.active += 1,
            StateSlice::Messages => self.messages += 1,
            StateSlice::Turn => self.turn += 1,
        }
        self.get(slice)
    }
}

#[derive(Debug, Clone)]
struct ConversationState {
    id: String,
    title: String,
    messages: Vec<RuntimeMessage>,
    revision: u64,
}

struct ActiveTurn {
    info: TurnInfo,
    conversation_id: String,
    message_id: String,
    accumulator: ReplyAccumulatorState,
    plain_answer: String,
    plain_reasoning: String,
    has_blocks: bool,
    /// Baseline captured at `begin_turn`; `reset_turn` restores it (search-switch
    /// retry / optional-field rejection / stale-search-answer retry).
    seed_blocks_json: Option<String>,
    seed_plain_answer: String,
    seed_plain_reasoning: String,
    pending_title: Option<String>,
    stop_reason: Option<String>,
    usage: Option<TurnUsage>,
}

impl ActiveTurn {
    fn compose_content(&self, message: &mut RuntimeMessage) {
        if self.has_blocks {
            message.content.clear();
            message.content.push_str(&self.plain_answer);
            message.content.push_str(&self.accumulator.answer());
        }
    }

    fn compose_reasoning(&self, message: &mut RuntimeMessage) {
        if self.has_blocks {
            message.reasoning.clear();
            message.reasoning.push_str(&self.plain_reasoning);
            message.reasoning.push_str(&self.accumulator.thinking());
        }
    }
}

/// Pure conversation / message / turn runtime. All methods take `&mut self`;
/// the FFI wrapper adds the single `Mutex` used by hosts.
pub struct ConversationRuntimeState {
    conversations: BTreeMap<String, ConversationState>,
    active: Option<String>,
    turn: Option<ActiveTurn>,
    finished_turn: Option<(String, TurnSummary)>,
    events: VecDeque<(u64, RuntimeEvent, usize)>,
    next_cursor: u64,
    queue_bytes: usize,
    queue_limit: usize,
    queue_byte_limit: usize,
    revisions: Revisions,
}

impl Default for ConversationRuntimeState {
    fn default() -> Self {
        Self::new()
    }
}

impl ConversationRuntimeState {
    pub fn new() -> Self {
        Self::with_limits(DEFAULT_EVENT_QUEUE_LIMIT, DEFAULT_EVENT_QUEUE_BYTES)
    }

    /// Create a runtime with explicit event-queue bounds (tests / tuning).
    pub fn with_limits(queue_limit: usize, queue_byte_limit: usize) -> Self {
        Self {
            conversations: BTreeMap::new(),
            active: None,
            turn: None,
            finished_turn: None,
            events: VecDeque::new(),
            next_cursor: 1,
            queue_bytes: 0,
            queue_limit: queue_limit.max(1),
            queue_byte_limit: queue_byte_limit.max(1),
            revisions: Revisions::default(),
        }
    }

    // ------------------------------------------------------------------
    // Event queue
    // ------------------------------------------------------------------

    fn enqueue(&mut self, event: RuntimeEvent) {
        let bytes = event.approx_bytes();
        while !self.events.is_empty()
            && (self.events.len() >= self.queue_limit
                || self.queue_bytes.saturating_add(bytes) > self.queue_byte_limit)
        {
            if let Some((_, _, evicted_bytes)) = self.events.pop_front() {
                self.queue_bytes = self.queue_bytes.saturating_sub(evicted_bytes);
            }
        }
        let cursor = self.next_cursor;
        self.next_cursor += 1;
        self.queue_bytes = self.queue_bytes.saturating_add(bytes);
        self.events.push_back((cursor, event, bytes));
    }

    fn emit_slice_changed(&mut self, slice: StateSlice) {
        let revision = self.revisions.bump(slice);
        self.enqueue(RuntimeEvent::SliceChanged { slice, revision });
    }

    fn latest_cursor(&self) -> u64 {
        self.next_cursor.saturating_sub(1)
    }

    fn first_cursor(&self) -> u64 {
        self.events.front().map_or(self.next_cursor, |(cursor, _, _)| *cursor)
    }

    /// Number of events currently retained in the queue.
    pub fn pending_event_count(&self) -> usize {
        self.events.len()
    }

    /// Latest assigned event cursor (0 when no event has ever been emitted).
    pub fn latest_event_cursor(&self) -> u64 {
        self.latest_cursor()
    }

    /// Poll queued events after `after_cursor` (exclusive), at most `max`.
    ///
    /// Idempotent: polling the same cursor twice returns the same batch while
    /// the window is retained. If the cursor fell behind the retained window
    /// (queue overflow), the batch starts with `Resync` and `next_cursor`
    /// advances to the first retained event (or to `first_cursor - 1` when the
    /// batch was too small to carry any retained event). A cursor from another
    /// runtime (ahead of this runtime's latest cursor) also yields `Resync`.
    pub fn poll_events(&mut self, after_cursor: u64, max: u32) -> EventBatch {
        if max == 0 {
            return EventBatch {
                events: Vec::new(),
                next_cursor: after_cursor,
            };
        }
        let max = max as usize;
        let messages_revision = self.revisions.messages;
        let latest = self.latest_cursor();
        if after_cursor > latest {
            return EventBatch {
                events: vec![RuntimeEvent::Resync {
                    slice: StateSlice::Messages,
                    revision: messages_revision,
                }],
                next_cursor: latest,
            };
        }
        let first = self.first_cursor();
        let gap = after_cursor.saturating_add(1) < first;
        let mut events = Vec::new();
        let mut next_cursor = if gap { first - 1 } else { after_cursor };
        if gap {
            events.push(RuntimeEvent::Resync {
                slice: StateSlice::Messages,
                revision: messages_revision,
            });
        }
        for (cursor, event, _) in &self.events {
            if events.len() >= max {
                break;
            }
            if *cursor > after_cursor {
                events.push(event.clone());
                next_cursor = *cursor;
            }
        }
        EventBatch {
            events,
            next_cursor,
        }
    }

    // ------------------------------------------------------------------
    // Conversations
    // ------------------------------------------------------------------

    /// Create a conversation and make it active when none is active yet.
    pub fn create_conversation(
        &mut self,
        id: &str,
        title: &str,
        now_millis: i64,
    ) -> Result<ConversationInfo, RuntimeError> {
        if id.trim().is_empty() {
            return Err(RuntimeError::InvalidInput("conversation id is empty".into()));
        }
        if self.conversations.contains_key(id) {
            return Err(RuntimeError::InvalidState(format!(
                "conversation already exists: {id}"
            )));
        }
        self.conversations.insert(
            id.to_string(),
            ConversationState {
                id: id.to_string(),
                title: title.to_string(),
                messages: Vec::new(),
                revision: 0,
            },
        );
        self.emit_slice_changed(StateSlice::Conversations);
        if self.active.is_none() {
            self.active = Some(id.to_string());
            self.emit_slice_changed(StateSlice::ActiveConversation);
        }
        let _ = now_millis;
        Ok(self.conversation_info(id).expect("conversation was inserted"))
    }

    /// Switch the active conversation. Refused while another conversation has
    /// an active turn.
    pub fn open_conversation(&mut self, id: &str) -> Result<ConversationInfo, RuntimeError> {
        if !self.conversations.contains_key(id) {
            return Err(RuntimeError::NotFound {
                entity: "conversation".into(),
                id: id.to_string(),
            });
        }
        if let Some(turn) = &self.turn {
            if turn.conversation_id != id {
                return Err(RuntimeError::InvalidState(
                    "cannot switch conversation during an active turn".into(),
                ));
            }
        }
        if self.active.as_deref() != Some(id) {
            self.active = Some(id.to_string());
            self.emit_slice_changed(StateSlice::ActiveConversation);
        }
        Ok(self.conversation_info(id).expect("conversation exists"))
    }

    /// Current active conversation descriptor, if any.
    pub fn active_conversation(&self) -> Option<ConversationInfo> {
        self.active.as_deref().and_then(|id| self.conversation_info(id))
    }

    fn conversation_info(&self, id: &str) -> Option<ConversationInfo> {
        let conversation = self.conversations.get(id)?;
        Some(ConversationInfo {
            id: conversation.id.clone(),
            title: conversation.title.clone(),
            message_count: conversation.messages.len() as u32,
            revision: conversation.revision,
            active: self.active.as_deref() == Some(id),
        })
    }

    /// Append a committed message outside of a turn (user message, import,
    /// replay of a persisted path, ...).
    pub fn append_message(
        &mut self,
        conversation_id: &str,
        message_id: &str,
        role: MessageRole,
        content: &str,
        reasoning: &str,
        now_millis: i64,
    ) -> Result<RuntimeMessage, RuntimeError> {
        if let Some(turn) = &self.turn {
            if turn.conversation_id == conversation_id {
                return Err(RuntimeError::InvalidState(
                    "cannot append a message during an active turn".into(),
                ));
            }
        }
        self.append_message_internal(
            conversation_id,
            message_id,
            role,
            content,
            reasoning,
            now_millis,
        )
    }

    fn append_message_internal(
        &mut self,
        conversation_id: &str,
        message_id: &str,
        role: MessageRole,
        content: &str,
        reasoning: &str,
        now_millis: i64,
    ) -> Result<RuntimeMessage, RuntimeError> {
        if conversation_id.trim().is_empty() {
            return Err(RuntimeError::InvalidInput("conversation id is empty".into()));
        }
        if message_id.trim().is_empty() {
            return Err(RuntimeError::InvalidInput("message id is empty".into()));
        }
        let conversation = self
            .conversations
            .get_mut(conversation_id)
            .ok_or_else(|| RuntimeError::NotFound {
                entity: "conversation".into(),
                id: conversation_id.to_string(),
            })?;
        if conversation.messages.iter().any(|message| message.id == message_id) {
            return Err(RuntimeError::InvalidInput(format!(
                "duplicate message id: {message_id}"
            )));
        }
        let message = RuntimeMessage {
            id: message_id.to_string(),
            role,
            content: content.to_string(),
            reasoning: reasoning.to_string(),
            status: MessageStatus::Done,
            revision: 1,
            created_at: now_millis,
            updated_at: now_millis,
            title: None,
            stop_reason: None,
            error_message: None,
            usage: None,
            timeline_json: None,
        };
        conversation.messages.push(message.clone());
        conversation.revision += 1;
        self.emit_slice_changed(StateSlice::Messages);
        self.enqueue(RuntimeEvent::MessageCommitted {
            message_id: message.id.clone(),
            revision: message.revision,
            snapshot: Some(message.clone()),
        });
        Ok(message)
    }

    /// Message window for resynchronisation / first paint. `offset` and `limit`
    /// are in messages; `limit == 0` returns no messages.
    pub fn messages(
        &self,
        conversation_id: &str,
        offset: u32,
        limit: u32,
    ) -> Result<MessageWindow, RuntimeError> {
        let conversation = self.conversations.get(conversation_id).ok_or_else(|| {
            RuntimeError::NotFound {
                entity: "conversation".into(),
                id: conversation_id.to_string(),
            }
        })?;
        let total = conversation.messages.len();
        let start = (offset as usize).min(total);
        let end = start.saturating_add(limit as usize).min(total);
        Ok(MessageWindow {
            messages: conversation.messages[start..end].to_vec(),
            total: total as u32,
            revision: self.revisions.messages,
        })
    }

    // ------------------------------------------------------------------
    // Turn lifecycle
    // ------------------------------------------------------------------

    /// Start an assistant turn.
    ///
    /// Without `seed`: optionally append the user message, add the empty
    /// streaming assistant placeholder (`message_id` must be new), and emit the
    /// turn's initial events.
    ///
    /// With `seed` (continuation): reuse the existing assistant message
    /// (`message_id` must already exist) and resume from its content / reply
    /// blocks; no placeholder is added and `user_message` is not allowed.
    pub fn begin_turn(&mut self, request: TurnRequest) -> Result<TurnStarted, RuntimeError> {
        if self.turn.is_some() {
            return Err(RuntimeError::InvalidState(
                "a turn is already active".into(),
            ));
        }
        if request.turn_id.trim().is_empty() {
            return Err(RuntimeError::InvalidInput("turn id is empty".into()));
        }
        if request.message_id.trim().is_empty() {
            return Err(RuntimeError::InvalidInput("message id is empty".into()));
        }
        if self
            .finished_turn
            .as_ref()
            .is_some_and(|(turn_id, _)| turn_id == &request.turn_id)
        {
            return Err(RuntimeError::InvalidInput(format!(
                "turn id was already used: {}",
                request.turn_id
            )));
        }
        if request.seed.is_some() && request.user_message.is_some() {
            return Err(RuntimeError::InvalidInput(
                "seed and user_message are mutually exclusive".into(),
            ));
        }
        if !self.conversations.contains_key(&request.conversation_id) {
            return Err(RuntimeError::NotFound {
                entity: "conversation".into(),
                id: request.conversation_id.clone(),
            });
        }
        // Validate every id and the seed baseline up front so a rejected
        // `begin_turn` mutates nothing.
        let seeded = {
            let conversation = self
                .conversations
                .get(&request.conversation_id)
                .expect("conversation checked above");
            let existing = conversation
                .messages
                .iter()
                .position(|message| message.id == request.message_id);
            if request.seed.is_some() {
                let Some(index) = existing else {
                    return Err(RuntimeError::NotFound {
                        entity: "message".into(),
                        id: request.message_id.clone(),
                    });
                };
                if conversation.messages[index].role != MessageRole::Assistant {
                    return Err(RuntimeError::InvalidInput(
                        "seeded turn message must be an assistant message".into(),
                    ));
                }
            } else if existing.is_some() {
                return Err(RuntimeError::InvalidInput(format!(
                    "duplicate message id: {}",
                    request.message_id
                )));
            }
            if let Some(user) = &request.user_message {
                if user.id == request.message_id {
                    return Err(RuntimeError::InvalidInput(
                        "user message id collides with the assistant placeholder".into(),
                    ));
                }
                if conversation.messages.iter().any(|message| message.id == user.id) {
                    return Err(RuntimeError::InvalidInput(format!(
                        "duplicate message id: {}",
                        user.id
                    )));
                }
            }
            request.seed.is_some()
        };
        if let Some(user) = &request.user_message {
            self.append_message_internal(
                &request.conversation_id,
                &user.id,
                MessageRole::User,
                &user.content,
                &user.reasoning,
                request.now_millis,
            )?;
        }
        if self.active.as_deref() != Some(request.conversation_id.as_str()) {
            self.active = Some(request.conversation_id.clone());
            self.emit_slice_changed(StateSlice::ActiveConversation);
        }
        let now = request.now_millis;
        let mut accumulator = ReplyAccumulatorState::new();
        let mut has_blocks = false;
        let mut plain_answer = String::new();
        let mut plain_reasoning = String::new();
        let mut seed_blocks_json: Option<String> = None;
        let mut seed_plain_answer = String::new();
        let mut seed_plain_reasoning = String::new();
        let message: RuntimeMessage;
        if seeded {
            let seed = request.seed.clone().expect("seeded flag checked above");
            if let Some(raw) = seed.timeline_json.as_deref() {
                let parsed: Value = serde_json::from_str(raw).map_err(|_| {
                    RuntimeError::InvalidInput("seed timeline_json must be a JSON array".into())
                })?;
                let Value::Array(items) = parsed else {
                    return Err(RuntimeError::InvalidInput(
                        "seed timeline_json must be a JSON array".into(),
                    ));
                };
                if !items.is_empty() {
                    let blocks_json = serde_json::to_string(&Value::Array(items)).map_err(|_| {
                        RuntimeError::InvalidInput("seed timeline_json cannot be encoded".into())
                    })?;
                    accumulator.seed(&blocks_json).map_err(|_| {
                        RuntimeError::InvalidInput(
                            "seed timeline_json is not a valid ReplyBlocks array".into(),
                        )
                    })?;
                    has_blocks = true;
                    seed_blocks_json = Some(blocks_json);
                }
            }
            if !has_blocks {
                plain_answer = seed.content.clone();
                plain_reasoning = seed.reasoning.clone();
                seed_plain_answer = plain_answer.clone();
                seed_plain_reasoning = plain_reasoning.clone();
            }
            let (stored, revision) = {
                let conversation = self
                    .conversations
                    .get_mut(&request.conversation_id)
                    .expect("conversation checked above");
                let stored = conversation
                    .messages
                    .iter_mut()
                    .find(|message| message.id == request.message_id)
                    .expect("seeded message checked above");
                stored.status = MessageStatus::Streaming;
                stored.title = None;
                stored.stop_reason = None;
                stored.error_message = None;
                stored.updated_at = now;
                // Expose the seeded baseline timeline so the display buffer can
                // replace its timeline on the begin/reset commit; the full
                // timeline is written again on finish.
                stored.timeline_json = seed_blocks_json.clone();
                stored.content = if has_blocks {
                    format!("{}{}", plain_answer, accumulator.answer())
                } else {
                    plain_answer.clone()
                };
                stored.reasoning = if has_blocks {
                    format!("{}{}", plain_reasoning, accumulator.thinking())
                } else {
                    plain_reasoning.clone()
                };
                conversation.revision += 1;
                (stored.clone(), conversation.revision)
            };
            let _ = revision;
            message = stored;
        } else {
            let placeholder = RuntimeMessage {
                id: request.message_id.clone(),
                role: MessageRole::Assistant,
                content: String::new(),
                reasoning: String::new(),
                status: MessageStatus::Streaming,
                revision: 1,
                created_at: now,
                updated_at: now,
                title: None,
                stop_reason: None,
                error_message: None,
                usage: None,
                timeline_json: None,
            };
            {
                let conversation = self
                    .conversations
                    .get_mut(&request.conversation_id)
                    .expect("conversation checked above");
                conversation.messages.push(placeholder.clone());
                conversation.revision += 1;
            }
            message = placeholder;
        }
        let turn = TurnInfo {
            turn_id: request.turn_id.clone(),
            message_id: message.id.clone(),
            phase: TurnPhase::Streaming,
            next_seq: 1,
            started_at: now,
        };
        self.turn = Some(ActiveTurn {
            info: turn.clone(),
            conversation_id: request.conversation_id.clone(),
            message_id: message.id.clone(),
            accumulator,
            plain_answer,
            plain_reasoning,
            has_blocks,
            seed_blocks_json,
            seed_plain_answer,
            seed_plain_reasoning,
            pending_title: None,
            stop_reason: None,
            usage: None,
        });
        self.emit_slice_changed(StateSlice::Messages);
        self.enqueue(RuntimeEvent::MessageCommitted {
            message_id: message.id.clone(),
            revision: message.revision,
            snapshot: Some(message.clone()),
        });
        self.emit_slice_changed(StateSlice::Turn);
        self.enqueue(RuntimeEvent::TurnChanged {
            turn: Some(turn.clone()),
        });
        let revision = self.revisions.messages;
        Ok(TurnStarted {
            turn,
            message,
            revision,
        })
    }

    /// Rewind the active streaming turn to the baseline captured at
    /// `begin_turn` (continuation seed or empty), reset `next_seq` to 1 and
    /// emit `MessageCommitted` + `TurnChanged(Streaming)`. Used when a request
    /// attempt is discarded before any visible content (search-switch flip,
    /// stale-search-answer retry, optional-field rejection).
    pub fn reset_turn(&mut self, turn_id: &str, now_millis: i64) -> Result<TurnStarted, RuntimeError> {
        let Some(turn) = self.turn.as_ref() else {
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        };
        if turn.info.turn_id != turn_id {
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        }
        if turn.info.phase != TurnPhase::Streaming {
            return Err(RuntimeError::InvalidState(
                "cannot reset a cancelling turn".into(),
            ));
        }
        let conversation_id = turn.conversation_id.clone();
        let message_id = turn.message_id.clone();
        let seed_blocks_json = turn.seed_blocks_json.clone();
        let seed_plain_answer = turn.seed_plain_answer.clone();
        let seed_plain_reasoning = turn.seed_plain_reasoning.clone();
        let mut accumulator = ReplyAccumulatorState::new();
        let mut has_blocks = false;
        if let Some(json) = seed_blocks_json.as_deref() {
            if accumulator.seed(json).is_ok() {
                has_blocks = true;
            }
        }
        let plain_answer = if has_blocks {
            String::new()
        } else {
            seed_plain_answer
        };
        let plain_reasoning = if has_blocks {
            String::new()
        } else {
            seed_plain_reasoning
        };
        let content = if has_blocks {
            format!("{}{}", plain_answer, accumulator.answer())
        } else {
            plain_answer.clone()
        };
        let reasoning = if has_blocks {
            format!("{}{}", plain_reasoning, accumulator.thinking())
        } else {
            plain_reasoning.clone()
        };
        let snapshot = {
            let conversation = self
                .conversations
                .get_mut(&conversation_id)
                .ok_or_else(|| RuntimeError::NotFound {
                    entity: "conversation".into(),
                    id: conversation_id.clone(),
                })?;
            let message = conversation
                .messages
                .iter_mut()
                .find(|message| message.id == message_id)
                .ok_or_else(|| RuntimeError::NotFound {
                    entity: "message".into(),
                    id: message_id.clone(),
                })?;
            message.content = content;
            message.reasoning = reasoning;
            message.status = MessageStatus::Streaming;
            message.title = None;
            message.stop_reason = None;
            message.error_message = None;
            message.timeline_json = seed_blocks_json.clone();
            message.updated_at = now_millis;
            message.clone()
        };
        let turn = self.turn.as_mut().expect("turn checked above");
        turn.info.phase = TurnPhase::Streaming;
        turn.info.next_seq = 1;
        turn.info.started_at = now_millis;
        turn.accumulator = accumulator;
        turn.plain_answer = plain_answer;
        turn.plain_reasoning = plain_reasoning;
        turn.has_blocks = has_blocks;
        turn.pending_title = None;
        turn.stop_reason = None;
        turn.usage = None;
        let info = turn.info.clone();
        self.emit_slice_changed(StateSlice::Messages);
        self.enqueue(RuntimeEvent::MessageCommitted {
            message_id: message_id.clone(),
            revision: snapshot.revision,
            snapshot: Some(snapshot.clone()),
        });
        self.emit_slice_changed(StateSlice::Turn);
        self.enqueue(RuntimeEvent::TurnChanged {
            turn: Some(info.clone()),
        });
        let revision = self.revisions.messages;
        Ok(TurnStarted {
            turn: info,
            message: snapshot,
            revision,
        })
    }

    /// Append synthesized blocks (for example independent web-research
    /// evidence gathered between agent rounds) to the active turn's timeline.
    ///
    /// The blocks are merged after the current accumulator blocks and re-seeded
    /// so later deltas, `finish_turn` and `checkpoint` all see them. No
    /// `MessageCommitted` event is emitted (the host already owns these blocks
    /// for display); a `SliceChanged(Messages)` marks the slice dirty. Late
    /// calls for a cancelling/finished/unknown turn are ignored.
    pub fn append_turn_blocks(
        &mut self,
        turn_id: &str,
        blocks_json: &str,
        now_millis: i64,
    ) -> Result<(), RuntimeError> {
        let parsed: Value = serde_json::from_str(blocks_json).map_err(|_| {
            RuntimeError::InvalidInput("blocks_json must be a JSON array".into())
        })?;
        let Value::Array(items) = parsed else {
            return Err(RuntimeError::InvalidInput(
                "blocks_json must be a JSON array".into(),
            ));
        };
        let Some(turn) = self.turn.as_ref() else {
            if self
                .finished_turn
                .as_ref()
                .is_some_and(|(finished_id, _)| finished_id == turn_id)
            {
                return Ok(());
            }
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        };
        if turn.info.turn_id != turn_id {
            if self
                .finished_turn
                .as_ref()
                .is_some_and(|(finished_id, _)| finished_id == turn_id)
            {
                return Ok(());
            }
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        }
        if turn.info.phase != TurnPhase::Streaming || items.is_empty() {
            return Ok(());
        }
        let mut combined = turn.accumulator.snapshot().blocks;
        combined.extend(items);
        let combined_json = serde_json::to_string(&Value::Array(combined))
            .map_err(|_| RuntimeError::InvalidInput("blocks could not be encoded".into()))?;
        let conversation_id = turn.conversation_id.clone();
        let message_id = turn.message_id.clone();
        let turn = self.turn.as_mut().expect("turn checked above");
        turn.accumulator.seed(&combined_json).map_err(|error| {
            RuntimeError::InvalidInput(format!("blocks_json is not a valid ReplyBlocks array: {error}"))
        })?;
        turn.has_blocks = true;
        let conversation = self
            .conversations
            .get_mut(&conversation_id)
            .ok_or_else(|| RuntimeError::NotFound {
                entity: "conversation".into(),
                id: conversation_id.clone(),
            })?;
        let message = conversation
            .messages
            .iter_mut()
            .find(|message| message.id == message_id)
            .ok_or_else(|| RuntimeError::NotFound {
                entity: "message".into(),
                id: message_id.clone(),
            })?;
        turn.compose_content(message);
        turn.compose_reasoning(message);
        message.updated_at = now_millis;
        self.emit_slice_changed(StateSlice::Messages);
        Ok(())
    }

    /// Accept a batch of typed deltas for the active turn.
    ///
    /// `seq` is the host-generated batch sequence; the batch consumes
    /// `deltas.len()` sequence numbers. `now_millis` is supplied by the host so
    /// thinking-block timings stay pure.
    ///
    /// - Stale/duplicate `seq` → `StaleSequence` (nothing applied).
    /// - `seq` ahead of the expected value → a `Resync` event is queued and
    ///   `SequenceGap` is returned (nothing applied).
    /// - Cancelling / finished turn → `Ok(PushAck { accepted: 0, ignored: true })`.
    /// - Unknown `turn_id` → `NotFound`.
    pub fn push_stream(
        &mut self,
        turn_id: &str,
        seq: u64,
        now_millis: i64,
        deltas: Vec<StreamDelta>,
    ) -> Result<PushAck, RuntimeError> {
        let active_turn_id = self.turn.as_ref().map(|turn| turn.info.turn_id.clone());
        let Some(active_turn_id) = active_turn_id else {
            if let Some((finished_id, summary)) = &self.finished_turn {
                if finished_id == turn_id {
                    return Ok(PushAck {
                        accepted: 0,
                        ignored: true,
                        next_seq: 0,
                        message_id: summary.message_id.clone(),
                        revision: summary.revision,
                    });
                }
            }
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        };
        if active_turn_id != turn_id {
            if let Some((finished_id, summary)) = &self.finished_turn {
                if finished_id == turn_id {
                    return Ok(PushAck {
                        accepted: 0,
                        ignored: true,
                        next_seq: 0,
                        message_id: summary.message_id.clone(),
                        revision: summary.revision,
                    });
                }
            }
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        }
        let phase = self.turn.as_ref().expect("turn checked above").info.phase;
        if phase != TurnPhase::Streaming {
            let turn = self.turn.as_ref().expect("turn checked above");
            return Ok(PushAck {
                accepted: 0,
                ignored: true,
                next_seq: turn.info.next_seq,
                message_id: turn.message_id.clone(),
                revision: self
                    .conversation_message(&turn.conversation_id, &turn.message_id)
                    .map_or(1, |message| message.revision),
            });
        }
        let expected = self.turn.as_ref().expect("turn checked above").info.next_seq;
        if seq < expected {
            return Err(RuntimeError::StaleSequence {
                expected,
                actual: seq,
            });
        }
        if seq > expected {
            let revision = self.revisions.messages;
            self.enqueue(RuntimeEvent::Resync {
                slice: StateSlice::Messages,
                revision,
            });
            return Err(RuntimeError::SequenceGap {
                expected,
                actual: seq,
            });
        }
        if deltas.is_empty() {
            return Ok(PushAck {
                accepted: 0,
                ignored: false,
                next_seq: expected,
                message_id: self.turn.as_ref().expect("turn checked").message_id.clone(),
                revision: self
                    .turn
                    .as_ref()
                    .and_then(|turn| self.conversation_message(&turn.conversation_id, &turn.message_id))
                    .map_or(1, |message| message.revision),
            });
        }
        // Validate the whole batch before mutating so a rejected batch leaves
        // no half-applied state.
        for delta in &deltas {
            if let StreamDelta::BlockStart { block_json, .. } = delta {
                match serde_json::from_str::<Value>(block_json) {
                    Ok(Value::Object(_)) => {}
                    _ => {
                        return Err(RuntimeError::InvalidInput(
                            "blockStart block_json must be a JSON object".into(),
                        ))
                    }
                }
            }
        }
        let conversation_id = self.turn.as_ref().expect("turn checked").conversation_id.clone();
        let message_id = self.turn.as_ref().expect("turn checked").message_id.clone();
        let mut applied = 0u32;
        let mut changed = false;
        for (position, delta) in deltas.into_iter().enumerate() {
            let delta_seq = seq + position as u64;
            let (message_delta, content_changed) = {
                let turn = self.turn.as_mut().expect("turn checked above");
                let message = self
                    .conversations
                    .get_mut(&conversation_id)
                    .and_then(|conversation| {
                        conversation
                            .messages
                            .iter_mut()
                            .find(|message| message.id == message_id)
                    })
                    .ok_or_else(|| RuntimeError::InvalidState("turn message is missing".into()))?;
                let outcome = apply_delta(turn, message, delta, now_millis)?;
                turn.info.next_seq = delta_seq + 1;
                outcome
            };
            applied += 1;
            if let Some(delta) = message_delta {
                changed = true;
                self.enqueue(RuntimeEvent::MessageDelta {
                    message_id: message_id.clone(),
                    turn_id: turn_id.to_string(),
                    seq: delta_seq,
                    delta,
                });
            }
            changed |= content_changed;
        }
        if changed {
            self.emit_slice_changed(StateSlice::Messages);
        }
        let next_seq = self.turn.as_ref().expect("turn checked").info.next_seq;
        let revision = self
            .conversation_message(&conversation_id, &message_id)
            .map_or(1, |message| message.revision);
        Ok(PushAck {
            accepted: applied,
            ignored: false,
            next_seq,
            message_id,
            revision,
        })
    }

    fn conversation_message(&self, conversation_id: &str, message_id: &str) -> Option<&RuntimeMessage> {
        self.conversations
            .get(conversation_id)?
            .messages
            .iter()
            .find(|message| message.id == message_id)
    }

    /// Non-blocking cancel: mark the turn `Cancelling`, emit `TurnChanged`, and
    /// return immediately. Late deltas are ignored; the host closes its socket
    /// and calls `finish_turn(Cancelled)` to commit the partial reply.
    pub fn cancel_turn(&mut self, turn_id: &str) -> Result<(), RuntimeError> {
        let Some(turn) = self.turn.as_mut() else {
            if self
                .finished_turn
                .as_ref()
                .is_some_and(|(finished_id, _)| finished_id == turn_id)
            {
                return Ok(());
            }
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        };
        if turn.info.turn_id != turn_id {
            if self
                .finished_turn
                .as_ref()
                .is_some_and(|(finished_id, _)| finished_id == turn_id)
            {
                return Ok(());
            }
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        }
        if turn.info.phase != TurnPhase::Streaming {
            return Ok(());
        }
        turn.info.phase = TurnPhase::Cancelling;
        let info = turn.info.clone();
        self.emit_slice_changed(StateSlice::Turn);
        self.enqueue(RuntimeEvent::TurnChanged { turn: Some(info) });
        Ok(())
    }

    /// End the active turn and commit the full canonical message snapshot.
    ///
    /// Idempotent: calling it again for the same (most recently finished) turn
    /// returns the same `TurnSummary` without emitting events. A turn that was
    /// cancelled and then finished as `Completed` still commits as `Stopped`.
    pub fn finish_turn(
        &mut self,
        turn_id: &str,
        outcome: TurnOutcome,
        now_millis: i64,
    ) -> Result<TurnSummary, RuntimeError> {
        if let Some((finished_id, summary)) = &self.finished_turn {
            if finished_id == turn_id {
                return Ok(summary.clone());
            }
        }
        let Some(turn) = self.turn.as_ref() else {
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        };
        if turn.info.turn_id != turn_id {
            return Err(RuntimeError::NotFound {
                entity: "turn".into(),
                id: turn_id.to_string(),
            });
        }
        let conversation_id = turn.conversation_id.clone();
        let message_id = turn.message_id.clone();
        let was_cancelling = turn.info.phase == TurnPhase::Cancelling;
        let (status, stop_reason, error_message) = match outcome {
            TurnOutcome::Cancelled => (MessageStatus::Stopped, turn.stop_reason.clone(), None),
            TurnOutcome::Failed { message } => {
                (MessageStatus::Error, turn.stop_reason.clone(), Some(message))
            }
            TurnOutcome::Completed => {
                if was_cancelling {
                    (MessageStatus::Stopped, turn.stop_reason.clone(), None)
                } else {
                    (MessageStatus::Done, turn.stop_reason.clone(), None)
                }
            }
        };
        let mut accumulator = std::mem::take(
            &mut self.turn.as_mut().expect("turn checked above").accumulator,
        );
        accumulator.settle(now_millis);
        let turn = self.turn.as_ref().expect("turn checked above");
        let content = if turn.has_blocks {
            format!("{}{}", turn.plain_answer, accumulator.answer())
        } else {
            turn.plain_answer.clone()
        };
        let reasoning = if turn.has_blocks {
            format!("{}{}", turn.plain_reasoning, accumulator.thinking())
        } else {
            turn.plain_reasoning.clone()
        };
        let timeline_json = if turn.has_blocks {
            accumulator
                .snapshot_json()
                .ok()
                .and_then(|snapshot| {
                    serde_json::from_str::<Value>(&snapshot)
                        .ok()
                        .and_then(|value| value.get("blocks").cloned())
                        .and_then(|blocks| serde_json::to_string(&blocks).ok())
                })
        } else {
            None
        };
        let usage = turn.usage;
        let title = turn.pending_title.clone();
        let snapshot = {
            let message = self
                .conversations
                .get_mut(&conversation_id)
                .and_then(|conversation| {
                    conversation
                        .messages
                        .iter_mut()
                        .find(|message| message.id == message_id)
                })
                .ok_or_else(|| RuntimeError::InvalidState("turn message is missing".into()))?;
            message.content = content;
            message.reasoning = reasoning;
            message.status = status;
            message.revision += 1;
            message.updated_at = now_millis;
            message.title = title;
            message.stop_reason = stop_reason;
            message.error_message = error_message;
            message.usage = usage;
            message.timeline_json = timeline_json;
            message.clone()
        };
        if let Some(conversation) = self.conversations.get_mut(&conversation_id) {
            conversation.revision += 1;
        }
        let summary = TurnSummary {
            turn_id: turn_id.to_string(),
            message_id: message_id.clone(),
            status,
            revision: snapshot.revision,
            snapshot: snapshot.clone(),
        };
        self.turn = None;
        self.finished_turn = Some((turn_id.to_string(), summary.clone()));
        self.emit_slice_changed(StateSlice::Messages);
        self.enqueue(RuntimeEvent::MessageCommitted {
            message_id,
            revision: snapshot.revision,
            snapshot: Some(snapshot),
        });
        self.emit_slice_changed(StateSlice::Turn);
        self.enqueue(RuntimeEvent::TurnChanged { turn: None });
        Ok(summary)
    }

    // ------------------------------------------------------------------
    // Checkpoint / load
    // ------------------------------------------------------------------

    /// Snapshot the conversation, its messages, the event cursor and any
    /// in-flight turn. Pure read: no events are emitted.
    pub fn checkpoint(&self, conversation_id: &str) -> Result<ConversationCheckpoint, RuntimeError> {
        let conversation = self.conversations.get(conversation_id).ok_or_else(|| {
            RuntimeError::NotFound {
                entity: "conversation".into(),
                id: conversation_id.to_string(),
            }
        })?;
        let turn = self.turn.as_ref().filter(|turn| {
            turn.conversation_id == conversation_id && self.active.as_deref() == Some(conversation_id)
        });
        let turn = match turn {
            Some(turn) => Some(TurnCheckpoint {
                turn_id: turn.info.turn_id.clone(),
                message_id: turn.message_id.clone(),
                phase: turn.info.phase,
                next_seq: turn.info.next_seq,
                started_at: turn.info.started_at,
                plain_answer: turn.plain_answer.clone(),
                plain_reasoning: turn.plain_reasoning.clone(),
                accumulator_snapshot_json: turn.accumulator.snapshot_json().ok(),
                pending_title: turn.pending_title.clone(),
                stop_reason: turn.stop_reason.clone(),
                usage: turn.usage,
            }),
            None => None,
        };
        Ok(ConversationCheckpoint {
            conversation_id: conversation.id.clone(),
            title: conversation.title.clone(),
            messages: conversation.messages.clone(),
            revision: self.revisions.messages,
            cursor: self.latest_cursor(),
            turn,
        })
    }

    /// Restore a checkpoint produced by `checkpoint`.
    ///
    /// Events are cleared and the cursor resumes after `checkpoint.cursor`.
    /// An in-flight turn is restored as `Cancelling` (no live network after a
    /// reload): the host calls `finish_turn(Cancelled)` to commit the partial
    /// reply. Streaming messages without a restored turn become `Stopped`.
    pub fn load(&mut self, checkpoint: ConversationCheckpoint) -> Result<(), RuntimeError> {
        if checkpoint.conversation_id.trim().is_empty() {
            return Err(RuntimeError::Checkpoint("conversation id is empty".into()));
        }
        let mut seen = std::collections::BTreeSet::new();
        for message in &checkpoint.messages {
            if message.id.trim().is_empty() {
                return Err(RuntimeError::Checkpoint("message id is empty".into()));
            }
            if !seen.insert(message.id.as_str()) {
                return Err(RuntimeError::Checkpoint(format!(
                    "duplicate message id: {}",
                    message.id
                )));
            }
        }
        let mut messages = checkpoint.messages;
        let turn_checkpoint = checkpoint.turn;
        if let Some(turn) = &turn_checkpoint {
            let Some(message) = messages.iter_mut().find(|m| m.id == turn.message_id) else {
                return Err(RuntimeError::Checkpoint(format!(
                    "turn message is missing: {}",
                    turn.message_id
                )));
            };
            if message.role != MessageRole::Assistant {
                return Err(RuntimeError::Checkpoint(
                    "turn message must be an assistant message".into(),
                ));
            }
            if message.status != MessageStatus::Streaming {
                return Err(RuntimeError::Checkpoint(format!(
                    "turn message is not streaming: {}",
                    turn.message_id
                )));
            }
        } else {
            for message in &mut messages {
                if message.status == MessageStatus::Streaming {
                    message.status = MessageStatus::Stopped;
                }
            }
        }
        let conversation = ConversationState {
            id: checkpoint.conversation_id.clone(),
            title: checkpoint.title,
            messages,
            revision: checkpoint.revision,
        };
        self.conversations.clear();
        self.conversations.insert(conversation.id.clone(), conversation);
        self.active = Some(checkpoint.conversation_id.clone());
        self.finished_turn = None;
        self.events.clear();
        self.queue_bytes = 0;
        self.next_cursor = checkpoint.cursor.saturating_add(1);
        self.revisions = Revisions {
            conversations: checkpoint.revision,
            active: checkpoint.revision,
            messages: checkpoint.revision,
            turn: checkpoint.revision,
        };
        self.turn = match turn_checkpoint {
            Some(turn) => {
                let accumulator = turn
                    .accumulator_snapshot_json
                    .as_deref()
                    .and_then(|json| ReplyAccumulatorState::restore(json).ok())
                    .unwrap_or_default();
                let has_blocks = !accumulator.snapshot().blocks.is_empty();
                let restored_blocks = accumulator.snapshot().blocks;
                let seed_blocks_json = if restored_blocks.is_empty() {
                    None
                } else {
                    serde_json::to_string(&Value::Array(restored_blocks)).ok()
                };
                let seed_plain_answer = if has_blocks {
                    String::new()
                } else {
                    turn.plain_answer.clone()
                };
                let seed_plain_reasoning = if has_blocks {
                    String::new()
                } else {
                    turn.plain_reasoning.clone()
                };
                Some(ActiveTurn {
                    info: TurnInfo {
                        turn_id: turn.turn_id.clone(),
                        message_id: turn.message_id.clone(),
                        phase: TurnPhase::Cancelling,
                        next_seq: turn.next_seq,
                        started_at: turn.started_at,
                    },
                    conversation_id: checkpoint.conversation_id.clone(),
                    message_id: turn.message_id,
                    accumulator,
                    plain_answer: turn.plain_answer,
                    plain_reasoning: turn.plain_reasoning,
                    has_blocks,
                    seed_blocks_json,
                    seed_plain_answer,
                    seed_plain_reasoning,
                    pending_title: turn.pending_title,
                    stop_reason: turn.stop_reason,
                    usage: turn.usage,
                })
            }
            None => None,
        };
        Ok(())
    }
}

/// Apply one typed delta to the active turn and its placeholder message.
/// Returns the forwardable `MessageDelta` (none for usage/stop metadata) and
/// whether canonical content changed.
fn apply_delta(
    turn: &mut ActiveTurn,
    message: &mut RuntimeMessage,
    delta: StreamDelta,
    now_millis: i64,
) -> Result<(Option<MessageDelta>, bool), RuntimeError> {
    match delta {
        StreamDelta::Text { text } => {
            if text.is_empty() {
                return Ok((None, false));
            }
            turn.plain_answer.push_str(&text);
            message.content.push_str(&text);
            Ok((Some(MessageDelta::Text { text }), true))
        }
        StreamDelta::Reasoning { text } => {
            if text.is_empty() {
                return Ok((None, false));
            }
            turn.plain_reasoning.push_str(&text);
            message.reasoning.push_str(&text);
            Ok((Some(MessageDelta::Reasoning { text }), true))
        }
        StreamDelta::BlockStart { index, block_json } => {
            let block: Value = serde_json::from_str(&block_json)
                .map_err(|_| RuntimeError::InvalidInput("invalid blockStart JSON".into()))?;
            turn.has_blocks = true;
            turn.accumulator.apply(
                &ReplyAccumulatorEvent::BlockStart {
                    index: i64::from(index),
                    block,
                },
                now_millis,
            );
            turn.compose_content(message);
            turn.compose_reasoning(message);
            Ok((
                Some(MessageDelta::BlockStart { index, block_json }),
                true,
            ))
        }
        StreamDelta::BlockText { index, text } => {
            if text.is_empty() {
                return Ok((None, false));
            }
            turn.has_blocks = true;
            turn.accumulator.apply(
                &ReplyAccumulatorEvent::TextDelta {
                    index: i64::from(index),
                    text: text.clone(),
                },
                now_millis,
            );
            turn.compose_content(message);
            Ok((Some(MessageDelta::BlockText { index, text }), true))
        }
        StreamDelta::BlockThinking { index, text } => {
            if text.is_empty() {
                return Ok((None, false));
            }
            turn.has_blocks = true;
            turn.accumulator.apply(
                &ReplyAccumulatorEvent::ThinkingDelta {
                    index: i64::from(index),
                    text: text.clone(),
                },
                now_millis,
            );
            turn.compose_reasoning(message);
            Ok((Some(MessageDelta::BlockThinking { index, text }), true))
        }
        StreamDelta::Signature { index, signature } => {
            turn.has_blocks = true;
            turn.accumulator.apply(
                &ReplyAccumulatorEvent::SignatureDelta {
                    index: i64::from(index),
                    signature: signature.clone(),
                },
                now_millis,
            );
            Ok((Some(MessageDelta::Signature { index, signature }), true))
        }
        StreamDelta::Citation {
            index,
            url,
            title,
            cited_text,
        } => {
            turn.has_blocks = true;
            turn.accumulator.apply(
                &ReplyAccumulatorEvent::CitationDelta {
                    index: i64::from(index),
                    citation: AccumulatorCitation {
                        url: url.clone(),
                        title: title.clone(),
                        cited_text: cited_text.clone(),
                    },
                },
                now_millis,
            );
            Ok((
                Some(MessageDelta::Citation {
                    index,
                    url,
                    title,
                    cited_text,
                }),
                true,
            ))
        }
        StreamDelta::BlockStop { index } => {
            turn.has_blocks = true;
            turn.accumulator.apply(
                &ReplyAccumulatorEvent::BlockStop {
                    index: i64::from(index),
                },
                now_millis,
            );
            Ok((Some(MessageDelta::BlockStop { index }), true))
        }
        StreamDelta::ToolCallDelta {
            index,
            id,
            name,
            arguments,
        } => Ok((
            Some(MessageDelta::ToolCallDelta {
                index,
                id,
                name,
                arguments,
            }),
            false,
        )),
        StreamDelta::Title { text } => {
            turn.pending_title = Some(text.clone());
            message.title = Some(text.clone());
            Ok((Some(MessageDelta::Title { text }), true))
        }
        StreamDelta::Stopped { reason } => {
            turn.stop_reason = reason.clone();
            message.stop_reason = reason;
            Ok((None, false))
        }
        StreamDelta::Usage {
            prompt_tokens,
            completion_tokens,
            cache_hit_tokens,
        } => {
            let usage = TurnUsage {
                prompt_tokens,
                completion_tokens,
                cache_hit_tokens,
            };
            turn.usage = Some(usage);
            message.usage = Some(usage);
            Ok((None, false))
        }
    }
}

#[cfg(test)]
#[path = "conversation_runtime_tests.rs"]
mod tests;
