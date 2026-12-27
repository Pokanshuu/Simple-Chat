//! Chat boolean flags owned by Rust (migrated from ChatViewModel).
//!
//! Fourth slice of the ChatViewModel -> Rust migration: six scalar booleans
//! that were independent Compose `mutableStateOf` fields in ChatViewModel.
//! Surrounding side effects (memory/agent/settings writes) still happen in
//! Kotlin; Rust owns the stored values and transitions.
//!
//! Wire default:
//! `{"pendingMemoryEnabled":true,"openedMemoryEnabled":true,"agentSessionInvalid":false,"autoReadAloud":false,"timeAwareness":true,"holdToTalk":true}`.
//! Events (`type`, camelCase): `setPendingMemoryEnabled{value}`,
//! `setOpenedMemoryEnabled{value}`, `setAgentSessionInvalid{value}`,
//! `setAutoReadAloud{value}`, `setTimeAwareness{value}`, `setHoldToTalk{value}`,
//! `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatFlagsState {
    pub pending_memory_enabled: bool,
    pub opened_memory_enabled: bool,
    pub agent_session_invalid: bool,
    pub auto_read_aloud: bool,
    pub time_awareness: bool,
    pub hold_to_talk: bool,
}

impl Default for ChatFlagsState {
    fn default() -> Self {
        Self {
            pending_memory_enabled: true,
            opened_memory_enabled: true,
            agent_session_invalid: false,
            auto_read_aloud: false,
            time_awareness: true,
            hold_to_talk: true,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatFlagsEvent {
    SetPendingMemoryEnabled { value: bool },
    SetOpenedMemoryEnabled { value: bool },
    SetAgentSessionInvalid { value: bool },
    SetAutoReadAloud { value: bool },
    SetTimeAwareness { value: bool },
    SetHoldToTalk { value: bool },
    Reset,
    Close,
}

impl ChatFlagsState {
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
        let event: ChatFlagsEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatFlagsEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatFlagsEvent::SetPendingMemoryEnabled { value } => next.pending_memory_enabled = *value,
            ChatFlagsEvent::SetOpenedMemoryEnabled { value } => next.opened_memory_enabled = *value,
            ChatFlagsEvent::SetAgentSessionInvalid { value } => next.agent_session_invalid = *value,
            ChatFlagsEvent::SetAutoReadAloud { value } => next.auto_read_aloud = *value,
            ChatFlagsEvent::SetTimeAwareness { value } => next.time_awareness = *value,
            ChatFlagsEvent::SetHoldToTalk { value } => next.hold_to_talk = *value,
            ChatFlagsEvent::Reset | ChatFlagsEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatFlagsEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatFlagsState::default().to_json().unwrap(),
            r#"{"pendingMemoryEnabled":true,"openedMemoryEnabled":true,"agentSessionInvalid":false,"autoReadAloud":false,"timeAwareness":true,"holdToTalk":true}"#
        );
    }

    #[test]
    fn all_flag_events_apply_and_reset_restores_defaults() {
        let state = ChatFlagsState::default()
            .apply(&event(r#"{"type":"setPendingMemoryEnabled","value":false}"#))
            .apply(&event(r#"{"type":"setOpenedMemoryEnabled","value":false}"#))
            .apply(&event(r#"{"type":"setAgentSessionInvalid","value":true}"#))
            .apply(&event(r#"{"type":"setAutoReadAloud","value":true}"#))
            .apply(&event(r#"{"type":"setTimeAwareness","value":false}"#))
            .apply(&event(r#"{"type":"setHoldToTalk","value":false}"#));
        assert!(!state.pending_memory_enabled);
        assert!(!state.opened_memory_enabled);
        assert!(state.agent_session_invalid);
        assert!(state.auto_read_aloud);
        assert!(!state.time_awareness);
        assert!(!state.hold_to_talk);
        assert_eq!(state.apply(&event(r#"{"type":"reset"}"#)), ChatFlagsState::default());
    }

    #[test]
    fn restore_ignores_unknown_and_keeps_defaults_for_missing() {
        let state = ChatFlagsState::restore(
            r#"{"pendingMemoryEnabled":false,"autoReadAloud":true,"extra":1}"#,
        )
        .unwrap();
        assert!(!state.pending_memory_enabled);
        assert!(state.opened_memory_enabled);
        assert!(state.auto_read_aloud);
        assert!(state.time_awareness);
        assert!(state.hold_to_talk);
        assert_eq!(ChatFlagsState::restore("").unwrap(), ChatFlagsState::default());
        assert!(ChatFlagsState::restore("[]").is_err());
    }
}
