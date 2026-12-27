//! Chat text/identity fields owned by Rust (migrated from ChatViewModel).
//!
//! Fifth slice of the ChatViewModel -> Rust migration: the active conversation
//! id/title and the three string snapshots used by TTS/third-party voice
//! configuration. Kotlin still applies saved-state and persistence side
//! effects; Rust owns the stored values and transitions.
//!
//! Wire default: all five fields are `null`. Blank strings normalize to absent;
//! Kotlin's non-null string getters map absent back to `""`.
//! Events (`type`, camelCase): `setActiveConversationId{value}`,
//! `setCurrentConversationTitle{value}`, `setTtsVoiceName{value}`,
//! `setThirdPartyChatKey{value}`, `setThirdPartyChatBaseUrl{value}`,
//! `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatTextState {
    pub active_conversation_id: Option<String>,
    pub current_conversation_title: Option<String>,
    pub tts_voice_name: Option<String>,
    pub third_party_chat_key: Option<String>,
    pub third_party_chat_base_url: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatTextEvent {
    SetActiveConversationId { value: Option<String> },
    SetCurrentConversationTitle { value: Option<String> },
    SetTtsVoiceName { value: Option<String> },
    SetThirdPartyChatKey { value: Option<String> },
    SetThirdPartyChatBaseUrl { value: Option<String> },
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
        state.tts_voice_name = clean(state.tts_voice_name);
        state.third_party_chat_key = clean(state.third_party_chat_key);
        state.third_party_chat_base_url = clean(state.third_party_chat_base_url);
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
            ChatTextEvent::SetActiveConversationId { value } => next.active_conversation_id = clean(value.clone()),
            ChatTextEvent::SetCurrentConversationTitle { value } => {
                next.current_conversation_title = clean(value.clone())
            }
            ChatTextEvent::SetTtsVoiceName { value } => next.tts_voice_name = clean(value.clone()),
            ChatTextEvent::SetThirdPartyChatKey { value } => next.third_party_chat_key = clean(value.clone()),
            ChatTextEvent::SetThirdPartyChatBaseUrl { value } => {
                next.third_party_chat_base_url = clean(value.clone())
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
            r#"{"activeConversationId":null,"currentConversationTitle":null,"ttsVoiceName":null,"thirdPartyChatKey":null,"thirdPartyChatBaseUrl":null}"#
        );
    }

    #[test]
    fn set_null_clears_and_blank_normalizes_to_absent() {
        let state = ChatTextState::default()
            .apply(&event(r#"{"type":"setActiveConversationId","value":"c1"}"#))
            .apply(&event(r#"{"type":"setCurrentConversationTitle","value":"标题"}"#))
            .apply(&event(r#"{"type":"setTtsVoiceName","value":"Stella"}"#));
        assert_eq!(state.active_conversation_id.as_deref(), Some("c1"));
        assert_eq!(state.current_conversation_title.as_deref(), Some("标题"));
        assert_eq!(state.tts_voice_name.as_deref(), Some("Stella"));
        let cleared = state
            .apply(&event(r#"{"type":"setActiveConversationId","value":null}"#))
            .apply(&event(r#"{"type":"setThirdPartyChatKey","value":"  "}"#));
        assert_eq!(cleared.active_conversation_id, None);
        assert_eq!(cleared.third_party_chat_key, None);
        assert_eq!(cleared.current_conversation_title.as_deref(), Some("标题"));
    }

    #[test]
    fn restore_cleans_blanks_ignores_unknown_and_rejects_wrong_types() {
        let state = ChatTextState::restore(
            r#"{"activeConversationId":" c1 ","currentConversationTitle":" ","ttsVoiceName":null,"thirdPartyChatKey":"k","extra":1}"#,
        )
        .unwrap();
        assert_eq!(state.active_conversation_id.as_deref(), Some(" c1 "));
        assert_eq!(state.current_conversation_title, None);
        assert_eq!(state.third_party_chat_key.as_deref(), Some("k"));
        assert!(ChatTextState::restore("[]").is_err());
        let reset = state.apply(&event(r#"{"type":"reset"}"#));
        assert_eq!(reset, ChatTextState::default());
    }
}
