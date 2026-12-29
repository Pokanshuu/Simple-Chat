//! P1-2 `ConversationRuntime` UniFFI surface.
//!
//! The state machine lives in `chat_runtime::conversation_runtime` (pure, no
//! IO/clock/threads); this module adds the typed UniFFI enums/records and the
//! `Send + Sync` `Mutex` boundary that Kotlin/Swift hosts call.
//!
//! Hosts own: HTTP/SSE parsing and socket cancellation, Room/DataStore
//! persistence, the clock (`now_millis`), the Compose/SwiftUI display buffer and
//! the frame loop that calls `poll_events`. The runtime owns: active
//! conversation, canonical messages, in-flight turn, event log and checkpoint.

use std::sync::{Arc, Mutex, MutexGuard};

use chat_runtime::conversation_runtime as rt;
use chat_runtime::conversation_runtime::ConversationRuntimeState;

/// State slices that can be marked dirty or resynchronised.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum StateSlice {
    Conversations,
    ActiveConversation,
    Messages,
    Turn,
}

impl From<StateSlice> for rt::StateSlice {
    fn from(value: StateSlice) -> Self {
        match value {
            StateSlice::Conversations => rt::StateSlice::Conversations,
            StateSlice::ActiveConversation => rt::StateSlice::ActiveConversation,
            StateSlice::Messages => rt::StateSlice::Messages,
            StateSlice::Turn => rt::StateSlice::Turn,
        }
    }
}

impl From<rt::StateSlice> for StateSlice {
    fn from(value: rt::StateSlice) -> Self {
        match value {
            rt::StateSlice::Conversations => StateSlice::Conversations,
            rt::StateSlice::ActiveConversation => StateSlice::ActiveConversation,
            rt::StateSlice::Messages => StateSlice::Messages,
            rt::StateSlice::Turn => StateSlice::Turn,
        }
    }
}

/// Message author role.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MessageRole {
    User,
    Assistant,
}

impl From<MessageRole> for rt::MessageRole {
    fn from(value: MessageRole) -> Self {
        match value {
            MessageRole::User => rt::MessageRole::User,
            MessageRole::Assistant => rt::MessageRole::Assistant,
        }
    }
}

impl From<rt::MessageRole> for MessageRole {
    fn from(value: rt::MessageRole) -> Self {
        match value {
            rt::MessageRole::User => MessageRole::User,
            rt::MessageRole::Assistant => MessageRole::Assistant,
        }
    }
}

/// Persisted message status.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MessageStatus {
    Done,
    Streaming,
    Error,
    Stopped,
}

impl From<MessageStatus> for rt::MessageStatus {
    fn from(value: MessageStatus) -> Self {
        match value {
            MessageStatus::Done => rt::MessageStatus::Done,
            MessageStatus::Streaming => rt::MessageStatus::Streaming,
            MessageStatus::Error => rt::MessageStatus::Error,
            MessageStatus::Stopped => rt::MessageStatus::Stopped,
        }
    }
}

impl From<rt::MessageStatus> for MessageStatus {
    fn from(value: rt::MessageStatus) -> Self {
        match value {
            rt::MessageStatus::Done => MessageStatus::Done,
            rt::MessageStatus::Streaming => MessageStatus::Streaming,
            rt::MessageStatus::Error => MessageStatus::Error,
            rt::MessageStatus::Stopped => MessageStatus::Stopped,
        }
    }
}

/// Turn phase.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TurnPhase {
    Streaming,
    Cancelling,
    Finished,
}

impl From<rt::TurnPhase> for TurnPhase {
    fn from(value: rt::TurnPhase) -> Self {
        match value {
            rt::TurnPhase::Streaming => TurnPhase::Streaming,
            rt::TurnPhase::Cancelling => TurnPhase::Cancelling,
            rt::TurnPhase::Finished => TurnPhase::Finished,
        }
    }
}

impl From<TurnPhase> for rt::TurnPhase {
    fn from(value: TurnPhase) -> Self {
        match value {
            TurnPhase::Streaming => rt::TurnPhase::Streaming,
            TurnPhase::Cancelling => rt::TurnPhase::Cancelling,
            TurnPhase::Finished => rt::TurnPhase::Finished,
        }
    }
}

/// How the host ended a turn.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum TurnOutcome {
    Completed,
    Cancelled,
    Failed { message: String },
}

impl From<TurnOutcome> for rt::TurnOutcome {
    fn from(value: TurnOutcome) -> Self {
        match value {
            TurnOutcome::Completed => rt::TurnOutcome::Completed,
            TurnOutcome::Cancelled => rt::TurnOutcome::Cancelled,
            TurnOutcome::Failed { message } => rt::TurnOutcome::Failed { message },
        }
    }
}

/// Token usage accumulated for a turn.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct TurnUsage {
    pub prompt_tokens: i64,
    pub completion_tokens: i64,
    pub cache_hit_tokens: Option<i64>,
}

impl From<rt::TurnUsage> for TurnUsage {
    fn from(value: rt::TurnUsage) -> Self {
        Self {
            prompt_tokens: value.prompt_tokens,
            completion_tokens: value.completion_tokens,
            cache_hit_tokens: value.cache_hit_tokens,
        }
    }
}

impl From<TurnUsage> for rt::TurnUsage {
    fn from(value: TurnUsage) -> Self {
        Self {
            prompt_tokens: value.prompt_tokens,
            completion_tokens: value.completion_tokens,
            cache_hit_tokens: value.cache_hit_tokens,
        }
    }
}

/// Full canonical message snapshot (also the payload of `MessageCommitted`).
/// `timeline_json` is the persisted reply-blocks blob and is `None` for plain
/// text streams.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct MessageSnapshot {
    pub id: String,
    pub role: MessageRole,
    pub content: String,
    pub reasoning: String,
    pub status: MessageStatus,
    pub revision: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub title: Option<String>,
    pub stop_reason: Option<String>,
    pub error_message: Option<String>,
    pub usage: Option<TurnUsage>,
    pub timeline_json: Option<String>,
}

impl From<rt::RuntimeMessage> for MessageSnapshot {
    fn from(value: rt::RuntimeMessage) -> Self {
        Self {
            id: value.id,
            role: value.role.into(),
            content: value.content,
            reasoning: value.reasoning,
            status: value.status.into(),
            revision: value.revision as i64,
            created_at: value.created_at,
            updated_at: value.updated_at,
            title: value.title,
            stop_reason: value.stop_reason,
            error_message: value.error_message,
            usage: value.usage.map(Into::into),
            timeline_json: value.timeline_json,
        }
    }
}

impl From<MessageSnapshot> for rt::RuntimeMessage {
    fn from(value: MessageSnapshot) -> Self {
        Self {
            id: value.id,
            role: value.role.into(),
            content: value.content,
            reasoning: value.reasoning,
            status: value.status.into(),
            revision: value.revision.max(0) as u64,
            created_at: value.created_at,
            updated_at: value.updated_at,
            title: value.title,
            stop_reason: value.stop_reason,
            error_message: value.error_message,
            usage: value.usage.map(Into::into),
            timeline_json: value.timeline_json,
        }
    }
}

/// Public turn descriptor.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TurnInfo {
    pub turn_id: String,
    pub message_id: String,
    pub phase: TurnPhase,
    pub next_seq: i64,
    pub started_at: i64,
}

impl From<rt::TurnInfo> for TurnInfo {
    fn from(value: rt::TurnInfo) -> Self {
        Self {
            turn_id: value.turn_id,
            message_id: value.message_id,
            phase: value.phase.into(),
            next_seq: value.next_seq as i64,
            started_at: value.started_at,
        }
    }
}

impl From<TurnInfo> for rt::TurnInfo {
    fn from(value: TurnInfo) -> Self {
        Self {
            turn_id: value.turn_id,
            message_id: value.message_id,
            phase: value.phase.into(),
            next_seq: value.next_seq.max(0) as u64,
            started_at: value.started_at,
        }
    }
}

/// Public conversation descriptor.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ConversationInfo {
    pub id: String,
    pub title: String,
    pub message_count: i32,
    pub revision: i64,
    pub active: bool,
}

impl From<rt::ConversationInfo> for ConversationInfo {
    fn from(value: rt::ConversationInfo) -> Self {
        Self {
            id: value.id,
            title: value.title,
            message_count: value.message_count as i32,
            revision: value.revision as i64,
            active: value.active,
        }
    }
}

/// A message appended by `begin_turn`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NewMessage {
    pub id: String,
    pub content: String,
    pub reasoning: String,
}

impl From<NewMessage> for rt::NewMessage {
    fn from(value: NewMessage) -> Self {
        Self {
            id: value.id,
            content: value.content,
            reasoning: value.reasoning,
        }
    }
}

/// Existing assistant state a seeded (continuation) turn starts from.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TurnSeed {
    pub content: String,
    pub reasoning: String,
    /// Persisted `ReplyBlocks` JSON array; non-empty means block deltas are
    /// accumulated on top of these blocks.
    pub timeline_json: Option<String>,
}

impl From<TurnSeed> for rt::TurnSeed {
    fn from(value: TurnSeed) -> Self {
        Self {
            content: value.content,
            reasoning: value.reasoning,
            timeline_json: value.timeline_json,
        }
    }
}

/// Request for `begin_turn`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TurnRequest {
    pub turn_id: String,
    pub conversation_id: String,
    /// Assistant placeholder message id.
    pub message_id: String,
    /// Optional user message appended and committed before the placeholder.
    pub user_message: Option<NewMessage>,
    /// Continuation seed: reuse the existing assistant message (`message_id`)
    /// instead of adding a placeholder. Mutually exclusive with `user_message`.
    pub seed: Option<TurnSeed>,
    pub now_millis: i64,
}

impl From<TurnRequest> for rt::TurnRequest {
    fn from(value: TurnRequest) -> Self {
        Self {
            turn_id: value.turn_id,
            conversation_id: value.conversation_id,
            message_id: value.message_id,
            user_message: value.user_message.map(Into::into),
            seed: value.seed.map(Into::into),
            now_millis: value.now_millis,
        }
    }
}

/// Result of `begin_turn`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TurnStarted {
    pub turn: TurnInfo,
    pub message: MessageSnapshot,
    pub revision: i64,
}

impl From<rt::TurnStarted> for TurnStarted {
    fn from(value: rt::TurnStarted) -> Self {
        Self {
            turn: value.turn.into(),
            message: value.message.into(),
            revision: value.revision as i64,
        }
    }
}

/// Typed incremental stream input for `push_stream`.
///
/// `BlockStart` carries the block's existing reply-blocks wire JSON (one
/// `ReplyBlock` object); `Text` / `Reasoning` are the OpenAI-compatible plain
/// deltas. Title/Stopped/Usage carry metadata; the rest are Anthropic block
/// deltas.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum StreamDelta {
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
    Stopped { reason: Option<String> },
    Usage {
        prompt_tokens: i64,
        completion_tokens: i64,
        cache_hit_tokens: Option<i64>,
    },
}

impl From<StreamDelta> for rt::StreamDelta {
    fn from(value: StreamDelta) -> Self {
        match value {
            StreamDelta::Text { text } => rt::StreamDelta::Text { text },
            StreamDelta::Reasoning { text } => rt::StreamDelta::Reasoning { text },
            StreamDelta::BlockStart { index, block_json } => {
                rt::StreamDelta::BlockStart { index, block_json }
            }
            StreamDelta::BlockText { index, text } => rt::StreamDelta::BlockText { index, text },
            StreamDelta::BlockThinking { index, text } => {
                rt::StreamDelta::BlockThinking { index, text }
            }
            StreamDelta::Signature { index, signature } => {
                rt::StreamDelta::Signature { index, signature }
            }
            StreamDelta::Citation {
                index,
                url,
                title,
                cited_text,
            } => rt::StreamDelta::Citation {
                index,
                url,
                title,
                cited_text,
            },
            StreamDelta::BlockStop { index } => rt::StreamDelta::BlockStop { index },
            StreamDelta::ToolCallDelta {
                index,
                id,
                name,
                arguments,
            } => rt::StreamDelta::ToolCallDelta {
                index,
                id,
                name,
                arguments,
            },
            StreamDelta::Title { text } => rt::StreamDelta::Title { text },
            StreamDelta::Stopped { reason } => rt::StreamDelta::Stopped { reason },
            StreamDelta::Usage {
                prompt_tokens,
                completion_tokens,
                cache_hit_tokens,
            } => rt::StreamDelta::Usage {
                prompt_tokens,
                completion_tokens,
                cache_hit_tokens,
            },
        }
    }
}

/// Typed incremental payload inside `MessageDelta`. Never carries the whole
/// accumulated message.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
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

impl From<rt::MessageDelta> for MessageDelta {
    fn from(value: rt::MessageDelta) -> Self {
        match value {
            rt::MessageDelta::Text { text } => MessageDelta::Text { text },
            rt::MessageDelta::Reasoning { text } => MessageDelta::Reasoning { text },
            rt::MessageDelta::BlockStart { index, block_json } => {
                MessageDelta::BlockStart { index, block_json }
            }
            rt::MessageDelta::BlockText { index, text } => MessageDelta::BlockText { index, text },
            rt::MessageDelta::BlockThinking { index, text } => {
                MessageDelta::BlockThinking { index, text }
            }
            rt::MessageDelta::Signature { index, signature } => {
                MessageDelta::Signature { index, signature }
            }
            rt::MessageDelta::Citation {
                index,
                url,
                title,
                cited_text,
            } => MessageDelta::Citation {
                index,
                url,
                title,
                cited_text,
            },
            rt::MessageDelta::BlockStop { index } => MessageDelta::BlockStop { index },
            rt::MessageDelta::ToolCallDelta {
                index,
                id,
                name,
                arguments,
            } => MessageDelta::ToolCallDelta {
                index,
                id,
                name,
                arguments,
            },
            rt::MessageDelta::Title { text } => MessageDelta::Title { text },
        }
    }
}

/// Host-visible runtime event.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum RuntimeEvent {
    /// One incremental delta; `seq` is the per-delta sequence inside the turn.
    MessageDelta {
        message_id: String,
        turn_id: String,
        seq: i64,
        delta: MessageDelta,
    },
    /// Full canonical snapshot (placeholder at begin, commit at finish, or an
    /// appended message).
    MessageCommitted {
        message_id: String,
        revision: i64,
        snapshot: Option<MessageSnapshot>,
    },
    /// Active turn appeared, changed phase, or ended (`None`).
    TurnChanged { turn: Option<TurnInfo> },
    /// Slice is dirty; fetch `messages()` / `checkpoint()` on demand.
    SliceChanged { slice: StateSlice, revision: i64 },
    /// Cursor fell behind the retained window (or belonged to another runtime);
    /// resynchronise this slice with `messages()` / `checkpoint()`.
    Resync { slice: StateSlice, revision: i64 },
}

impl From<rt::RuntimeEvent> for RuntimeEvent {
    fn from(value: rt::RuntimeEvent) -> Self {
        match value {
            rt::RuntimeEvent::MessageDelta {
                message_id,
                turn_id,
                seq,
                delta,
            } => RuntimeEvent::MessageDelta {
                message_id,
                turn_id,
                seq: seq as i64,
                delta: delta.into(),
            },
            rt::RuntimeEvent::MessageCommitted {
                message_id,
                revision,
                snapshot,
            } => RuntimeEvent::MessageCommitted {
                message_id,
                revision: revision as i64,
                snapshot: snapshot.map(Into::into),
            },
            rt::RuntimeEvent::TurnChanged { turn } => RuntimeEvent::TurnChanged {
                turn: turn.map(Into::into),
            },
            rt::RuntimeEvent::SliceChanged { slice, revision } => RuntimeEvent::SliceChanged {
                slice: slice.into(),
                revision: revision as i64,
            },
            rt::RuntimeEvent::Resync { slice, revision } => RuntimeEvent::Resync {
                slice: slice.into(),
                revision: revision as i64,
            },
        }
    }
}

/// One batch returned by `poll_events`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EventBatch {
    pub events: Vec<RuntimeEvent>,
    /// Cursor to pass to the next `poll_events` call.
    pub next_cursor: i64,
}

impl From<rt::EventBatch> for EventBatch {
    fn from(value: rt::EventBatch) -> Self {
        Self {
            events: value.events.into_iter().map(Into::into).collect(),
            next_cursor: value.next_cursor as i64,
        }
    }
}

/// Acknowledgement of one `push_stream` batch.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PushAck {
    /// Number of deltas consumed (0 when ignored or empty).
    pub accepted: i32,
    /// `true` when the turn is cancelling/finished and the batch was dropped.
    pub ignored: bool,
    /// Next expected batch `seq`.
    pub next_seq: i64,
    pub message_id: String,
    /// Current committed message revision (unchanged by deltas).
    pub revision: i64,
}

impl From<rt::PushAck> for PushAck {
    fn from(value: rt::PushAck) -> Self {
        Self {
            accepted: value.accepted as i32,
            ignored: value.ignored,
            next_seq: value.next_seq as i64,
            message_id: value.message_id,
            revision: value.revision as i64,
        }
    }
}

/// Result of `finish_turn` (idempotent for the same turn).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TurnSummary {
    pub turn_id: String,
    pub message_id: String,
    pub status: MessageStatus,
    pub revision: i64,
    pub snapshot: MessageSnapshot,
}

impl From<rt::TurnSummary> for TurnSummary {
    fn from(value: rt::TurnSummary) -> Self {
        Self {
            turn_id: value.turn_id,
            message_id: value.message_id,
            status: value.status.into(),
            revision: value.revision as i64,
            snapshot: value.snapshot.into(),
        }
    }
}

/// A window of canonical messages.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct MessageWindow {
    pub messages: Vec<MessageSnapshot>,
    pub total: i32,
    pub revision: i64,
}

impl From<rt::MessageWindow> for MessageWindow {
    fn from(value: rt::MessageWindow) -> Self {
        Self {
            messages: value.messages.into_iter().map(Into::into).collect(),
            total: value.total as i32,
            revision: value.revision as i64,
        }
    }
}

/// In-flight turn checkpoint.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TurnCheckpoint {
    pub turn_id: String,
    pub message_id: String,
    pub phase: TurnPhase,
    pub next_seq: i64,
    pub started_at: i64,
    pub plain_answer: String,
    pub plain_reasoning: String,
    /// Full `ReplyAccumulatorSnapshot` JSON; the host treats it as an opaque
    /// persisted blob and passes it back to `load`.
    pub accumulator_snapshot_json: Option<String>,
    pub pending_title: Option<String>,
    pub stop_reason: Option<String>,
    pub usage: Option<TurnUsage>,
}

impl From<rt::TurnCheckpoint> for TurnCheckpoint {
    fn from(value: rt::TurnCheckpoint) -> Self {
        Self {
            turn_id: value.turn_id,
            message_id: value.message_id,
            phase: value.phase.into(),
            next_seq: value.next_seq as i64,
            started_at: value.started_at,
            plain_answer: value.plain_answer,
            plain_reasoning: value.plain_reasoning,
            accumulator_snapshot_json: value.accumulator_snapshot_json,
            pending_title: value.pending_title,
            stop_reason: value.stop_reason,
            usage: value.usage.map(Into::into),
        }
    }
}

impl From<TurnCheckpoint> for rt::TurnCheckpoint {
    fn from(value: TurnCheckpoint) -> Self {
        Self {
            turn_id: value.turn_id,
            message_id: value.message_id,
            phase: value.phase.into(),
            next_seq: value.next_seq.max(0) as u64,
            started_at: value.started_at,
            plain_answer: value.plain_answer,
            plain_reasoning: value.plain_reasoning,
            accumulator_snapshot_json: value.accumulator_snapshot_json,
            pending_title: value.pending_title,
            stop_reason: value.stop_reason,
            usage: value.usage.map(Into::into),
        }
    }
}

/// Conversation checkpoint returned by `checkpoint` and restored by `load`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ConversationCheckpoint {
    pub conversation_id: String,
    pub title: String,
    pub messages: Vec<MessageSnapshot>,
    pub revision: i64,
    /// Last event cursor at checkpoint time; `load` resumes after it.
    pub cursor: i64,
    pub turn: Option<TurnCheckpoint>,
}

impl From<rt::ConversationCheckpoint> for ConversationCheckpoint {
    fn from(value: rt::ConversationCheckpoint) -> Self {
        Self {
            conversation_id: value.conversation_id,
            title: value.title,
            messages: value.messages.into_iter().map(Into::into).collect(),
            revision: value.revision as i64,
            cursor: value.cursor as i64,
            turn: value.turn.map(Into::into),
        }
    }
}

impl From<ConversationCheckpoint> for rt::ConversationCheckpoint {
    fn from(value: ConversationCheckpoint) -> Self {
        Self {
            conversation_id: value.conversation_id,
            title: value.title,
            messages: value.messages.into_iter().map(Into::into).collect(),
            revision: value.revision.max(0) as u64,
            cursor: value.cursor.max(0) as u64,
            turn: value.turn.map(Into::into),
        }
    }
}

/// Actionable runtime failures.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum RuntimeException {
    #[error("invalid state: {0}")]
    InvalidState(String),
    #[error("not found: {entity} {id}")]
    NotFound { entity: String, id: String },
    #[error("stale sequence: expected {expected}, got {actual}")]
    StaleSequence { expected: i64, actual: i64 },
    #[error("sequence gap: expected {expected}, got {actual}")]
    SequenceGap { expected: i64, actual: i64 },
    #[error("invalid input: {0}")]
    InvalidInput(String),
    #[error("invalid checkpoint: {0}")]
    Checkpoint(String),
    #[error("runtime state is unavailable")]
    Unavailable,
}

impl From<rt::RuntimeError> for RuntimeException {
    fn from(value: rt::RuntimeError) -> Self {
        match value {
            rt::RuntimeError::InvalidState(message) => Self::InvalidState(message),
            rt::RuntimeError::NotFound { entity, id } => Self::NotFound { entity, id },
            rt::RuntimeError::StaleSequence { expected, actual } => Self::StaleSequence {
                expected: expected as i64,
                actual: actual as i64,
            },
            rt::RuntimeError::SequenceGap { expected, actual } => Self::SequenceGap {
                expected: expected as i64,
                actual: actual as i64,
            },
            rt::RuntimeError::InvalidInput(message) => Self::InvalidInput(message),
            rt::RuntimeError::Checkpoint(message) => Self::Checkpoint(message),
        }
    }
}

/// Host-driven conversation / message / turn runtime (P1-2).
///
/// One `Mutex` guards the whole state; every method performs only short
/// in-memory work. `cancel_turn` never waits for the network. The host drives
/// the clock (`now_millis`), HTTP/SSE, persistence and UI.
#[derive(uniffi::Object)]
pub struct ConversationRuntime {
    inner: Mutex<ConversationRuntimeState>,
}

#[uniffi::export]
impl ConversationRuntime {
    /// Empty runtime with the default event queue bounds (2,000 events / 1 MB).
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(ConversationRuntimeState::new()),
        })
    }

    /// Empty runtime with explicit event queue bounds (tests / tuning).
    #[uniffi::constructor]
    pub fn with_limits(max_events: i32, max_bytes: i64) -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(ConversationRuntimeState::with_limits(
                max_events.max(0) as usize,
                max_bytes.max(0) as usize,
            )),
        })
    }

    /// Create a conversation; it becomes active when none is active yet.
    pub fn create_conversation(
        &self,
        id: String,
        title: String,
        now_millis: i64,
    ) -> Result<ConversationInfo, RuntimeException> {
        self.lock()?
            .create_conversation(&id, &title, now_millis)
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Switch the active conversation (refused while another has an active turn).
    pub fn open_conversation(&self, id: String) -> Result<ConversationInfo, RuntimeException> {
        self.lock()?
            .open_conversation(&id)
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Current active conversation descriptor, if any.
    pub fn active_conversation(&self) -> Option<ConversationInfo> {
        self.lock()
            .ok()
            .and_then(|runtime| runtime.active_conversation().map(Into::into))
    }

    /// Append a committed message outside of a turn.
    pub fn append_message(
        &self,
        conversation_id: String,
        message_id: String,
        role: MessageRole,
        content: String,
        reasoning: String,
        now_millis: i64,
    ) -> Result<MessageSnapshot, RuntimeException> {
        self.lock()?
            .append_message(
                &conversation_id,
                &message_id,
                role.into(),
                &content,
                &reasoning,
                now_millis,
            )
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Canonical message window for first paint / `Resync`.
    pub fn messages(
        &self,
        conversation_id: String,
        offset: i32,
        limit: i32,
    ) -> Result<MessageWindow, RuntimeException> {
        self.lock()?
            .messages(&conversation_id, offset.max(0) as u32, limit.max(0) as u32)
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Start an assistant turn (optionally appending the user message first).
    pub fn begin_turn(&self, request: TurnRequest) -> Result<TurnStarted, RuntimeException> {
        self.lock()?
            .begin_turn(request.into())
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Rewind the active streaming turn to its `begin_turn` baseline and reset
    /// `next_seq` to 1. Used when an attempt is discarded before any visible
    /// content (search-switch flip, stale-search-answer retry, optional-field
    /// rejection). Emits `MessageCommitted` + `TurnChanged(Streaming)`.
    pub fn reset_turn(
        &self,
        turn_id: String,
        now_millis: i64,
    ) -> Result<TurnStarted, RuntimeException> {
        self.lock()?
            .reset_turn(&turn_id, now_millis)
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Merge synthesized blocks (independent web-research evidence gathered
    /// between agent rounds) into the active turn's timeline. Late calls for a
    /// cancelling / finished / unknown turn are ignored.
    pub fn append_turn_blocks(
        &self,
        turn_id: String,
        blocks_json: String,
        now_millis: i64,
    ) -> Result<(), RuntimeException> {
        self.lock()?
            .append_turn_blocks(&turn_id, &blocks_json, now_millis)
            .map_err(Into::into)
    }

    /// Feed one batch of typed deltas. `seq` is the batch sequence starting at
    /// 1; the batch consumes `deltas.len()` sequence numbers. `now_millis` is
    /// host time for thinking-block timings.
    pub fn push_stream(
        &self,
        turn_id: String,
        seq: i64,
        now_millis: i64,
        deltas: Vec<StreamDelta>,
    ) -> Result<PushAck, RuntimeException> {
        if seq < 0 {
            return Err(RuntimeException::InvalidInput(
                "seq must be non-negative".into(),
            ));
        }
        self.lock()?
            .push_stream(
                &turn_id,
                seq as u64,
                now_millis,
                deltas.into_iter().map(Into::into).collect(),
            )
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Non-blocking cancel: flip the turn to `Cancelling`, emit `TurnChanged`,
    /// and return. Late `push_stream` batches are ignored; finish the turn with
    /// `finish_turn(Cancelled)` to commit the partial reply.
    pub fn cancel_turn(&self, turn_id: String) -> Result<(), RuntimeException> {
        self.lock()?.cancel_turn(&turn_id).map_err(Into::into)
    }

    /// Commit the turn. Idempotent for the same turn.
    pub fn finish_turn(
        &self,
        turn_id: String,
        outcome: TurnOutcome,
        now_millis: i64,
    ) -> Result<TurnSummary, RuntimeException> {
        self.lock()?
            .finish_turn(&turn_id, outcome.into(), now_millis)
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Pull queued events after `after_cursor` (exclusive), at most `max`.
    /// Idempotent for the same cursor while the window is retained; a stale or
    /// foreign cursor yields `Resync` first.
    pub fn poll_events(&self, after_cursor: i64, max: i32) -> EventBatch {
        let after_cursor = after_cursor.max(0) as u64;
        match self.lock() {
            Ok(mut runtime) => runtime.poll_events(after_cursor, max.max(0) as u32).into(),
            Err(_) => EventBatch {
                events: vec![RuntimeEvent::Resync {
                    slice: StateSlice::Messages,
                    revision: 0,
                }],
                next_cursor: after_cursor as i64,
            },
        }
    }

    /// Snapshot conversation + messages + cursor + in-flight turn.
    pub fn checkpoint(&self, conversation_id: String) -> Result<ConversationCheckpoint, RuntimeException> {
        self.lock()?
            .checkpoint(&conversation_id)
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Restore a checkpoint (see `checkpoint`). An in-flight turn is restored as
    /// `Cancelling`; call `finish_turn(Cancelled)` to commit its partial reply.
    pub fn load(&self, checkpoint: ConversationCheckpoint) -> Result<(), RuntimeException> {
        self.lock()?.load(checkpoint.into()).map_err(Into::into)
    }

    /// Number of events currently retained in the bounded queue.
    pub fn pending_event_count(&self) -> i32 {
        self.lock()
            .map_or(0, |runtime| runtime.pending_event_count() as i32)
    }

    /// Latest assigned event cursor (0 when nothing has been emitted).
    pub fn latest_cursor(&self) -> i64 {
        self.lock()
            .map_or(0, |runtime| runtime.latest_event_cursor() as i64)
    }
}

impl ConversationRuntime {
    fn lock(&self) -> Result<MutexGuard<'_, ConversationRuntimeState>, RuntimeException> {
        self.inner.lock().map_err(|_| RuntimeException::Unavailable)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn text(value: &str) -> StreamDelta {
        StreamDelta::Text {
            text: value.to_string(),
        }
    }

    fn drain(runtime: &ConversationRuntime, cursor: &mut i64) -> Vec<RuntimeEvent> {
        let mut events = Vec::new();
        loop {
            let batch = runtime.poll_events(*cursor, 500);
            *cursor = batch.next_cursor;
            if batch.events.is_empty() {
                break;
            }
            events.extend(batch.events);
        }
        events
    }

    #[test]
    fn typed_ffi_flow_begin_push_finish_checkpoint_load() {
        let runtime = ConversationRuntime::new();
        let mut cursor = 0i64;
        let conversation = runtime
            .create_conversation("c1".into(), "Chat".into(), 1_000)
            .expect("create");
        assert!(conversation.active);

        let started = runtime
            .begin_turn(TurnRequest {
                turn_id: "t1".into(),
                conversation_id: "c1".into(),
                message_id: "a1".into(),
                user_message: Some(NewMessage {
                    id: "u1".into(),
                    content: "hello".into(),
                    reasoning: String::new(),
                }),
                seed: None,
                now_millis: 1_000,
            })
            .expect("begin");
        assert_eq!(started.turn.phase, TurnPhase::Streaming);
        assert_eq!(started.turn.next_seq, 1);
        drain(&runtime, &mut cursor);

        let ack = runtime
            .push_stream(
                "t1".into(),
                1,
                1_010,
                vec![
                    StreamDelta::Text {
                        text: "Hel".into(),
                    },
                    StreamDelta::Reasoning {
                        text: "think".into(),
                    },
                    StreamDelta::Text {
                        text: "lo".into(),
                    },
                ],
            )
            .expect("push");
        assert_eq!(ack.accepted, 3);
        assert_eq!(ack.next_seq, 4);
        assert!(!ack.ignored);

        let events = drain(&runtime, &mut cursor);
        // No full snapshot while streaming; only incremental deltas.
        assert!(!events
            .iter()
            .any(|event| matches!(event, RuntimeEvent::MessageCommitted { .. })));
        let deltas: Vec<(i64, MessageDelta)> = events
            .iter()
            .filter_map(|event| match event {
                RuntimeEvent::MessageDelta { seq, delta, .. } => Some((*seq, delta.clone())),
                _ => None,
            })
            .collect();
        assert_eq!(deltas.len(), 3);
        assert_eq!(
            deltas[1].1,
            MessageDelta::Reasoning {
                text: "think".into()
            }
        );

        // Checkpoint mid-stream, then restore in a fresh object.
        let checkpoint = runtime.checkpoint("c1".into()).expect("checkpoint");
        assert_eq!(checkpoint.messages.len(), 2);
        assert_eq!(checkpoint.messages[1].content, "Hello");
        assert_eq!(checkpoint.turn.as_ref().expect("turn").phase, TurnPhase::Streaming);
        let checkpoint_cursor = checkpoint.cursor;
        let restored = ConversationRuntime::new();
        restored.load(checkpoint).expect("load");
        assert_eq!(restored.active_conversation().expect("active").id, "c1");
        assert_eq!(
            restored.push_stream("t1".into(), 4, 1_020, vec![text("late")]).expect("ignored").ignored,
            true
        );
        let summary = restored
            .finish_turn("t1".into(), TurnOutcome::Cancelled, 2_000)
            .expect("finish restored");
        assert_eq!(summary.status, MessageStatus::Stopped);
        assert_eq!(summary.snapshot.content, "Hello");
        // Idempotent.
        assert_eq!(
            restored
                .finish_turn("t1".into(), TurnOutcome::Cancelled, 3_000)
                .expect("finish again"),
            summary
        );

        // Finish the original runtime normally.
        let summary = runtime
            .finish_turn("t1".into(), TurnOutcome::Completed, 2_000)
            .expect("finish");
        assert_eq!(summary.status, MessageStatus::Done);
        assert_eq!(summary.snapshot.content, "Hello");
        assert_eq!(summary.snapshot.reasoning, "think");
        assert_eq!(summary.revision, 2);
        let events = drain(&runtime, &mut cursor);
        assert_eq!(
            events
                .iter()
                .filter(|event| matches!(event, RuntimeEvent::MessageCommitted { .. }))
                .count(),
            1
        );
        // The cursor saved in the checkpoint is unrelated to the original
        // runtime's later events; poll with the current cursor works.
        let batch = runtime.poll_events(0, 100);
        assert!(!batch.events.is_empty());
        assert!(batch.next_cursor >= checkpoint_cursor);
    }

    #[test]
    fn typed_error_variants_are_actionable() {
        let runtime = ConversationRuntime::new();
        let mut cursor = 0i64;
        runtime
            .create_conversation("c1".into(), "Chat".into(), 1)
            .expect("create");
        runtime
            .begin_turn(TurnRequest {
                turn_id: "t1".into(),
                conversation_id: "c1".into(),
                message_id: "a1".into(),
                user_message: None,
                seed: None,
                now_millis: 1_000,
            })
            .expect("begin");
        drain(&runtime, &mut cursor);

        assert!(matches!(
            runtime.push_stream("t1".into(), 2, 1_100, vec![text("x")]),
            Err(RuntimeException::SequenceGap {
                expected: 1,
                actual: 2
            })
        ));
        assert!(matches!(
            runtime.push_stream("t1".into(), 0, 1_100, vec![text("x")]),
            Err(RuntimeException::StaleSequence {
                expected: 1,
                actual: 0
            })
        ));
        assert!(matches!(
            runtime.push_stream("missing".into(), 1, 1_100, vec![text("x")]),
            Err(RuntimeException::NotFound { .. })
        ));
        assert!(matches!(
            runtime.begin_turn(TurnRequest {
                turn_id: "t2".into(),
                conversation_id: "c1".into(),
                message_id: "a2".into(),
                user_message: None,
                seed: None,
                now_millis: 1_100,
            }),
            Err(RuntimeException::InvalidState(_))
        ));
        // A gap queued Resync.
        let events = drain(&runtime, &mut cursor);
        assert!(events.iter().any(|event| matches!(
            event,
            RuntimeEvent::Resync {
                slice: StateSlice::Messages,
                ..
            }
        )));

        runtime.cancel_turn("t1".into()).expect("cancel");
        let ack = runtime
            .push_stream("t1".into(), 1, 1_200, vec![text("ignored")])
            .expect("ignored");
        assert!(ack.ignored);
        assert!(matches!(
            runtime.open_conversation("missing".into()),
            Err(RuntimeException::NotFound { .. })
        ));
        assert!(matches!(
            runtime.checkpoint("missing".into()),
            Err(RuntimeException::NotFound { .. })
        ));
        assert_eq!(runtime.latest_cursor() >= 1, true);
        assert!(runtime.pending_event_count() <= 2_000);
    }

    #[test]
    fn queue_overflow_through_ffi_yields_resync_first() {
        let runtime = ConversationRuntime::with_limits(4, 1_000_000);
        runtime
            .create_conversation("c1".into(), "Chat".into(), 1)
            .expect("create");
        runtime
            .begin_turn(TurnRequest {
                turn_id: "t1".into(),
                conversation_id: "c1".into(),
                message_id: "a1".into(),
                user_message: None,
                seed: None,
                now_millis: 1_000,
            })
            .expect("begin");
        for seq in 1..=20i64 {
            runtime
                .push_stream("t1".into(), seq, 1_500, vec![text(&seq.to_string())])
                .expect("push");
        }
        assert!(runtime.pending_event_count() <= 4);
        let batch = runtime.poll_events(0, 4);
        assert!(matches!(
            batch.events.first(),
            Some(RuntimeEvent::Resync {
                slice: StateSlice::Messages,
                ..
            })
        ));
        assert!(batch.events.len() <= 4);
        let summary = runtime
            .finish_turn("t1".into(), TurnOutcome::Completed, 2_000)
            .expect("finish");
        assert_eq!(summary.snapshot.content, "1234567891011121314151617181920");
    }

    #[test]
    fn typed_continuation_reset_and_evidence_blocks() {
        let runtime = ConversationRuntime::new();
        runtime
            .create_conversation("c1".into(), "Chat".into(), 1)
            .expect("create");
        let mut cursor = 0i64;
        runtime
            .begin_turn(TurnRequest {
                turn_id: "t1".into(),
                conversation_id: "c1".into(),
                message_id: "a1".into(),
                user_message: None,
                seed: None,
                now_millis: 1_000,
            })
            .expect("begin");
        drain(&runtime, &mut cursor);
        runtime
            .push_stream(
                "t1".into(),
                1,
                1_000,
                vec![
                    StreamDelta::BlockStart {
                        index: 0,
                        block_json: r#"{"type":"text","text":"","citations":[]}"#.into(),
                    },
                    StreamDelta::BlockText {
                        index: 0,
                        text: "base".into(),
                    },
                    StreamDelta::BlockStop { index: 0 },
                ],
            )
            .expect("push block");
        let evidence = r#"[{"type":"tool_use","id":"s1","name":"simplechat_independent_search","kind":"independent_web_search","action":"search","queries":["q"]},{"type":"search_result","toolUseId":"s1","kind":"independent_web_search","results":[]}]"#;
        runtime
            .append_turn_blocks("t1".into(), evidence.into(), 1_100)
            .expect("append evidence");
        let first = runtime
            .finish_turn("t1".into(), TurnOutcome::Completed, 2_000)
            .expect("finish first");
        assert_eq!(first.snapshot.content, "base");
        assert!(first.snapshot.timeline_json.is_some());
        drain(&runtime, &mut cursor);

        let seeded = runtime
            .begin_turn(TurnRequest {
                turn_id: "t2".into(),
                conversation_id: "c1".into(),
                message_id: "a1".into(),
                user_message: None,
                seed: Some(TurnSeed {
                    content: first.snapshot.content.clone(),
                    reasoning: first.snapshot.reasoning.clone(),
                    timeline_json: first.snapshot.timeline_json.clone(),
                }),
                now_millis: 3_000,
            })
            .expect("seeded begin");
        assert_eq!(seeded.message.content, "base");
        assert_eq!(seeded.turn.next_seq, 1);
        assert_eq!(
            runtime
                .messages("c1".into(), 0, 10)
                .expect("messages")
                .messages
                .len(),
            1,
            "continuation reuses the existing assistant row"
        );
        drain(&runtime, &mut cursor);
        runtime
            .push_stream(
                "t2".into(),
                1,
                3_100,
                vec![
                    StreamDelta::BlockStart {
                        index: 5,
                        block_json: r#"{"type":"text","text":"","citations":[]}"#.into(),
                    },
                    StreamDelta::BlockText {
                        index: 5,
                        text: " more".into(),
                    },
                    StreamDelta::BlockStop { index: 5 },
                ],
            )
            .expect("push continuation");
        assert_eq!(
            runtime
                .messages("c1".into(), 0, 10)
                .expect("messages")
                .messages[0]
                .content,
            "base more"
        );
        let reset = runtime.reset_turn("t2".into(), 4_000).expect("reset");
        assert_eq!(reset.turn.next_seq, 1);
        assert_eq!(reset.message.content, "base");
        drain(&runtime, &mut cursor);
        runtime
            .push_stream(
                "t2".into(),
                1,
                4_100,
                vec![
                    StreamDelta::BlockStart {
                        index: 9,
                        block_json: r#"{"type":"text","text":"","citations":[]}"#.into(),
                    },
                    StreamDelta::BlockText {
                        index: 9,
                        text: "!".into(),
                    },
                    StreamDelta::BlockStop { index: 9 },
                ],
            )
            .expect("push after reset");
        let summary = runtime
            .finish_turn("t2".into(), TurnOutcome::Completed, 5_000)
            .expect("finish continuation");
        assert_eq!(summary.snapshot.content, "base!");
        let timeline = summary
            .snapshot
            .timeline_json
            .as_deref()
            .expect("timeline persisted");
        assert!(timeline.contains("\"tool_use\""));
        assert!(timeline.contains("\"search_result\""));
    }
}
