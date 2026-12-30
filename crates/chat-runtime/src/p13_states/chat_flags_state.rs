//! Chat boolean flags owned by Rust (migrated from ChatViewModel).
//!
//! Fourth slice of the ChatViewModel -> Rust migration: two conversation-memory
//! booleans that were independent Compose `mutableStateOf` fields in
//! ChatViewModel. Round 176 removed the three values that only mirrored
//! `StoredSettings` (`autoReadAloud`, `timeAwareness`, `holdToTalk`); those are
//! now read directly from the Rust-owned stored-settings snapshot.
//!
//! Wire default:
//! `{"pendingMemoryEnabled":true,"openedMemoryEnabled":true}`.
//! Events (`type`, camelCase): `setPendingMemoryEnabled{value}`,
//! `setOpenedMemoryEnabled{value}`, `reset`, `close`.
//! (`agentSessionInvalid` moved into `chat_agent_session_state`.)

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatFlagsState {
    pub pending_memory_enabled: bool,
    pub opened_memory_enabled: bool,
}

impl Default for ChatFlagsState {
    fn default() -> Self {
        Self {
            pending_memory_enabled: true,
            opened_memory_enabled: true,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatFlagsEvent {
    SetPendingMemoryEnabled { value: bool },
    SetOpenedMemoryEnabled { value: bool },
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
            ChatFlagsEvent::SetPendingMemoryEnabled { value } => {
                next.pending_memory_enabled = *value
            }
            ChatFlagsEvent::SetOpenedMemoryEnabled { value } => next.opened_memory_enabled = *value,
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
            r#"{"pendingMemoryEnabled":true,"openedMemoryEnabled":true}"#
        );
    }

    #[test]
    fn all_flag_events_apply_and_reset_restores_defaults() {
        let state = ChatFlagsState::default()
            .apply(&event(
                r#"{"type":"setPendingMemoryEnabled","value":false}"#,
            ))
            .apply(&event(r#"{"type":"setOpenedMemoryEnabled","value":false}"#));
        assert!(!state.pending_memory_enabled);
        assert!(!state.opened_memory_enabled);
        assert_eq!(
            state.apply(&event(r#"{"type":"reset"}"#)),
            ChatFlagsState::default()
        );
    }

    #[test]
    fn restore_ignores_unknown_and_keeps_defaults_for_missing() {
        let state = ChatFlagsState::restore(r#"{"pendingMemoryEnabled":false,"extra":1}"#).unwrap();
        assert!(!state.pending_memory_enabled);
        assert!(state.opened_memory_enabled);
        assert_eq!(
            ChatFlagsState::restore("").unwrap(),
            ChatFlagsState::default()
        );
        assert!(ChatFlagsState::restore("[]").is_err());
    }
}
