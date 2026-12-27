//! Active conversation compaction summary owned by Rust (migrated from ChatViewModel).
//!
//! Ninth slice of the ChatViewModel -> Rust migration: the structured
//! `compaction: CompactionEntity?` snapshot (id, conversationId,
//! throughMessageId, summary, createdAt, updatedAt). Kotlin still runs
//! compaction jobs/persistence and decides which summary is valid; Rust owns
//! the stored snapshot and transitions.
//!
//! Wire default: `{"compaction":null}`.
//! Events (`type`, camelCase): `setCompaction{compaction:{...}}`, `clearCompaction`,
//! `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CompactionData {
    pub id: String,
    pub conversation_id: String,
    pub through_message_id: String,
    pub summary: String,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatCompactionState {
    pub compaction: Option<CompactionData>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatCompactionEvent {
    SetCompaction { compaction: CompactionData },
    ClearCompaction,
    Reset,
    Close,
}

fn valid(data: &CompactionData) -> bool {
    !data.id.trim().is_empty()
        && !data.conversation_id.trim().is_empty()
        && !data.through_message_id.trim().is_empty()
}

impl ChatCompactionState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        if state.compaction.as_ref().is_some_and(|data| !valid(data)) {
            state.compaction = None;
        }
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatCompactionEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatCompactionEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatCompactionEvent::SetCompaction { compaction } => {
                next.compaction = if valid(compaction) { Some(compaction.clone()) } else { None };
            }
            ChatCompactionEvent::ClearCompaction => next.compaction = None,
            ChatCompactionEvent::Reset | ChatCompactionEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatCompactionEvent {
        serde_json::from_str(json).expect("event json")
    }

    fn sample() -> CompactionData {
        CompactionData {
            id: "c1".into(),
            conversation_id: "conv1".into(),
            through_message_id: "m9".into(),
            summary: "summary".into(),
            created_at: 100,
            updated_at: 200,
        }
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(ChatCompactionState::default().to_json().unwrap(), r#"{"compaction":null}"#);
    }

    #[test]
    fn set_and_clear_round_trip() {
        let state = ChatCompactionState::default().apply(&event(
            r#"{"type":"setCompaction","compaction":{"id":"c1","conversationId":"conv1","throughMessageId":"m9","summary":"summary","createdAt":100,"updatedAt":200}}"#,
        ));
        assert_eq!(state.compaction, Some(sample()));
        let cleared = state.apply(&event(r#"{"type":"clearCompaction"}"#));
        assert_eq!(cleared.compaction, None);
        assert_eq!(state.apply(&event(r#"{"type":"reset"}"#)), ChatCompactionState::default());
    }

    #[test]
    fn invalid_ids_are_rejected_and_restore_cleans_bad_ids() {
        let state = ChatCompactionState::default().apply(&event(
            r#"{"type":"setCompaction","compaction":{"id":"  ","conversationId":"conv1","throughMessageId":"m9","summary":"s","createdAt":1,"updatedAt":2}}"#,
        ));
        assert_eq!(state.compaction, None);
        let restored = ChatCompactionState::restore(
            r#"{"compaction":{"id":"c1","conversationId":" ","throughMessageId":"m9","summary":"s","createdAt":1,"updatedAt":2}}"#,
        )
        .unwrap();
        assert_eq!(restored.compaction, None);
        assert!(ChatCompactionState::restore("[]").is_err());
    }
}
