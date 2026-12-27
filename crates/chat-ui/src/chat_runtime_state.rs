//! Scalar chat runtime flags owned by Rust (migrated from ChatViewModel).
//!
//! Second slice of the ChatViewModel -> Rust migration: the six scalar fields
//! that drive path reload, conversation switching, compaction progress,
//! streaming and model refresh. Callers still decide when to flip them; Rust
//! owns the stored values and transitions; no second Kotlin state machine.
//!
//! Wire default:
//! `{"pathRevision":0,"switching":false,"compacting":false,"compactionStatus":null,"isStreaming":false,"refreshingModels":false}`.
//! Events (`type`, camelCase): `setPathRevision{value}`, `setSwitching{value}`,
//! `setCompacting{value}`, `setCompactionStatus{message}` (blank clears),
//! `setStreaming{value}`, `setRefreshingModels{value}`, `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatRuntimeState {
    pub path_revision: u32,
    pub switching: bool,
    pub compacting: bool,
    pub compaction_status: Option<String>,
    pub is_streaming: bool,
    pub refreshing_models: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatRuntimeEvent {
    SetPathRevision { value: u32 },
    SetSwitching { value: bool },
    SetCompacting { value: bool },
    SetCompactionStatus { message: String },
    SetStreaming { value: bool },
    SetRefreshingModels { value: bool },
    Reset,
    Close,
}

fn clean(value: String) -> Option<String> {
    if value.trim().is_empty() { None } else { Some(value) }
}

impl ChatRuntimeState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.compaction_status = state.compaction_status.and_then(clean);
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatRuntimeEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatRuntimeEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatRuntimeEvent::SetPathRevision { value } => next.path_revision = *value,
            ChatRuntimeEvent::SetSwitching { value } => next.switching = *value,
            ChatRuntimeEvent::SetCompacting { value } => next.compacting = *value,
            ChatRuntimeEvent::SetCompactionStatus { message } => {
                next.compaction_status = clean(message.clone())
            }
            ChatRuntimeEvent::SetStreaming { value } => next.is_streaming = *value,
            ChatRuntimeEvent::SetRefreshingModels { value } => next.refreshing_models = *value,
            ChatRuntimeEvent::Reset | ChatRuntimeEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatRuntimeEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatRuntimeState::default().to_json().unwrap(),
            r#"{"pathRevision":0,"switching":false,"compacting":false,"compactionStatus":null,"isStreaming":false,"refreshingModels":false}"#
        );
    }

    #[test]
    fn all_scalar_events_round_trip() {
        let state = ChatRuntimeState::default()
            .apply(&event(r#"{"type":"setPathRevision","value":7}"#))
            .apply(&event(r#"{"type":"setSwitching","value":true}"#))
            .apply(&event(r#"{"type":"setCompacting","value":true}"#))
            .apply(&event(r#"{"type":"setCompactionStatus","message":"压缩中"}"#))
            .apply(&event(r#"{"type":"setStreaming","value":true}"#))
            .apply(&event(r#"{"type":"setRefreshingModels","value":true}"#));
        assert_eq!(state.path_revision, 7);
        assert!(state.switching);
        assert!(state.compacting);
        assert_eq!(state.compaction_status.as_deref(), Some("压缩中"));
        assert!(state.is_streaming);
        assert!(state.refreshing_models);
        let reset = state.apply(&event(r#"{"type":"reset"}"#));
        assert_eq!(reset, ChatRuntimeState::default());
    }

    #[test]
    fn blank_compaction_status_clears_and_restore_cleans_it() {
        let state = ChatRuntimeState::default()
            .apply(&event(r#"{"type":"setCompactionStatus","message":"  "}"#));
        assert_eq!(state.compaction_status, None);
        let restored = ChatRuntimeState::restore(
            r#"{"pathRevision":3,"switching":true,"compacting":false,"compactionStatus":" ","isStreaming":true,"refreshingModels":false,"extra":"ignored"}"#,
        )
        .unwrap();
        assert_eq!(restored.path_revision, 3);
        assert!(restored.switching);
        assert_eq!(restored.compaction_status, None);
        assert!(restored.is_streaming);
        assert!(!restored.refreshing_models);
        assert!(ChatRuntimeState::restore("nope").is_err());
    }
}
