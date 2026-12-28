//! Chat text/identity fields owned by Rust (migrated from ChatViewModel).
//!
//! Fifth slice of the ChatViewModel -> Rust migration: the active conversation
//! id/title. Kotlin still applies saved-state and persistence side effects;
//! Rust owns the two values and their transitions. Round 176 removed the three
//! string snapshots that only mirrored `StoredSettings` (`ttsVoiceName`,
//! `thirdPartyChatKey`, `thirdPartyChatBaseUrl`); ChatViewModel now reads them
//! from the Rust-owned stored-settings root.
//!
//! Wire default: both fields are `null`. Blank strings normalize to absent;
//! Kotlin's non-null string getters map absent back to `""`.
//! Events (`type`, camelCase): `setActiveConversationId{value}`,
//! `setCurrentConversationTitle{value}`, `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatTextState {
    pub active_conversation_id: Option<String>,
    pub current_conversation_title: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatTextEvent {
    SetActiveConversationId { value: Option<String> },
    SetCurrentConversationTitle { value: Option<String> },
    Reset,
    Close,
}

fn clean(value: Option<String>) -> Option<String> {
    value.filter(|text| !text.trim().is_empty())
}

impl ChatTextState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.active_conversation_id = clean(state.active_conversation_id);
        state.current_conversation_title = clean(state.current_conversation_title);
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatTextEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatTextEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatTextEvent::SetActiveConversationId { value } => {
                next.active_conversation_id = clean(value.clone())
            }
            ChatTextEvent::SetCurrentConversationTitle { value } => {
                next.current_conversation_title = clean(value.clone())
            }
            ChatTextEvent::Reset | ChatTextEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatTextEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatTextState::default().to_json().unwrap(),
            r#"{"activeConversationId":null,"currentConversationTitle":null}"#
        );
    }

    #[test]
    fn set_null_clears_and_blank_normalizes_to_absent() {
        let state = ChatTextState::default()
            .apply(&event(r#"{"type":"setActiveConversationId","value":"c1"}"#))
            .apply(&event(
                r#"{"type":"setCurrentConversationTitle","value":"标题"}"#,
            ));
        assert_eq!(state.active_conversation_id.as_deref(), Some("c1"));
        assert_eq!(state.current_conversation_title.as_deref(), Some("标题"));
        let cleared = state.apply(&event(r#"{"type":"setActiveConversationId","value":null}"#));
        assert_eq!(cleared.active_conversation_id, None);
        assert_eq!(cleared.current_conversation_title.as_deref(), Some("标题"));
    }

    #[test]
    fn restore_cleans_blanks_ignores_unknown_and_rejects_wrong_types() {
        let state = ChatTextState::restore(
            r#"{"activeConversationId":" c1 ","currentConversationTitle":" ","extra":1}"#,
        )
        .unwrap();
        assert_eq!(state.active_conversation_id.as_deref(), Some(" c1 "));
        assert_eq!(state.current_conversation_title, None);
        assert!(ChatTextState::restore("[]").is_err());
        let reset = state.apply(&event(r#"{"type":"reset"}"#));
        assert_eq!(reset, ChatTextState::default());
    }
}
