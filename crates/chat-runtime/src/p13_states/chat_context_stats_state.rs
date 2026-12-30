//! Context usage snapshot owned by Rust (migrated from ChatViewModel).
//!
//! Fifteenth ChatViewModel state slice: `contextStats: ContextStats`. The
//! expensive token estimation stays in Kotlin (debounced background compute)
//! and sends the completed snapshot here; Rust owns the stored stats, enum
//! validation of segment kinds, and reset on clear.
//!
//! Wire default: root object with camelCase ContextStats fields (breakdown
//! omitted → empty). Events (`type`, camelCase): `set{stats:{...}}`,
//! `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ContextSegmentKind {
    SystemPrompt,
    Presets,
    CompactedHistory,
    Messages,
    Attachments,
    ToolDeclarations,
    ToolHistory,
    /// Legacy combined tool bucket kept so older persisted snapshots still restore.
    ToolCalls,
    Memory,
    MemoryReserve,
    AutoCompactReserve,
    FreeSpace,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContextSegmentData {
    pub kind: ContextSegmentKind,
    pub tokens: i32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ContextStatsData {
    pub used_tokens: i32,
    pub window_tokens: i32,
    pub message_count: i32,
    pub total_tokens: i32,
    pub compacted_token_saving: i32,
    pub avg_ttft_ms: Option<i64>,
    pub avg_tps: Option<f32>,
    pub total_thinking_seconds: Option<i64>,
    pub has_compaction: bool,
    pub usage_replies: i32,
    pub usage_prompt_tokens: i32,
    pub usage_completion_tokens: i32,
    pub usage_cache_hit_tokens: i32,
    pub breakdown: Vec<ContextSegmentData>,
    pub memory_reserve_tokens: i32,
    pub auto_compact_reserve_tokens: i32,
    pub unknown_attachment_count: i32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatContextStatsEvent {
    Set { stats: ContextStatsData },
    Reset,
    Close,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatContextStatsState {
    #[serde(flatten)]
    pub stats: ContextStatsData,
}

impl ChatContextStatsState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object))
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatContextStatsEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatContextStatsEvent) -> Self {
        match event {
            ChatContextStatsEvent::Set { stats } => Self { stats: stats.clone() },
            ChatContextStatsEvent::Reset | ChatContextStatsEvent::Close => Self::default(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatContextStatsEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_is_zeroed_stats() {
        let json = ChatContextStatsState::default().to_json().unwrap();
        assert!(json.contains(r#""usedTokens":0"#));
        assert!(json.contains(r#""windowTokens":0"#));
        assert!(json.contains(r#""breakdown":[]"#));
        assert!(json.contains(r#""avgTps":null"#));
        assert_eq!(ChatContextStatsState::restore(&json).unwrap(), ChatContextStatsState::default());
    }

    #[test]
    fn set_updates_all_fields_and_breakdown_kinds() {
        let state = ChatContextStatsState::default().apply(&event(
            r#"{"type":"set","stats":{"usedTokens":1234,"windowTokens":128000,"messageCount":5,"totalTokens":2000,"compactedTokenSaving":300,"avgTtftMs":420,"avgTps":37.5,"totalThinkingSeconds":12,"hasCompaction":true,"usageReplies":3,"usagePromptTokens":900,"usageCompletionTokens":300,"usageCacheHitTokens":200,"breakdown":[{"kind":"SYSTEM_PROMPT","tokens":100},{"kind":"PRESETS","tokens":30},{"kind":"TOOL_DECLARATIONS","tokens":40},{"kind":"TOOL_HISTORY","tokens":20},{"kind":"AUTO_COMPACT_RESERVE","tokens":500}],"memoryReserveTokens":0,"autoCompactReserveTokens":500,"unknownAttachmentCount":1}}"#,
        ));
        let s = &state.stats;
        assert_eq!(s.used_tokens, 1234);
        assert_eq!(s.window_tokens, 128_000);
        assert_eq!(s.avg_ttft_ms, Some(420));
        assert!((s.avg_tps.unwrap() - 37.5).abs() < 1e-6);
        assert!(s.has_compaction);
        assert_eq!(s.breakdown.len(), 5);
        assert_eq!(s.breakdown[0].kind, ContextSegmentKind::SystemPrompt);
        assert_eq!(s.breakdown[1].kind, ContextSegmentKind::Presets);
        assert_eq!(s.breakdown[2].kind, ContextSegmentKind::ToolDeclarations);
        assert_eq!(s.breakdown[3].kind, ContextSegmentKind::ToolHistory);
        assert_eq!(s.breakdown[4].kind, ContextSegmentKind::AutoCompactReserve);
        assert_eq!(s.auto_compact_reserve_tokens, 500);
        assert_eq!(s.unknown_attachment_count, 1);
        // Round-trip through JSON (Kotlin snapshot decode path).
        let restored = ChatContextStatsState::restore(&state.to_json().unwrap()).unwrap();
        assert_eq!(restored, state);
    }

    #[test]
    fn unknown_segment_kind_is_rejected_and_reset_clears() {
        assert!(ChatContextStatsState::default()
            .apply_json(r#"{"type":"set","stats":{"breakdown":[{"kind":"NOT_A_KIND","tokens":1}]}}"#)
            .is_err());
        let state = ChatContextStatsState { stats: ContextStatsData { used_tokens: 7, ..Default::default() } };
        assert_eq!(state.apply(&event(r#"{"type":"reset"}"#)), ChatContextStatsState::default());
        assert_eq!(
            ChatContextStatsState::restore(r#"{"usedTokens":7,"futureField":true}"#).unwrap().stats.used_tokens,
            7
        );
    }
}
