//! Chat loading-word indicator state owned by Rust (migrated from ChatViewModel).
//!
//! Third slice of the ChatViewModel -> Rust migration: the two-part
//! `loadingLabel` pair (`messageId` + phrase, used only while that message is
//! streaming) and the `loadingWordsUseThemeColor` preference snapshot.
//! Kotlin still chooses the phrase (localized) and paints the indicator; Rust
//! owns the stored values and their transitions.
//!
//! Wire default:
//! `{"loadingMessageId":null,"loadingPhrase":null,"loadingWordsUseThemeColor":true}`.
//! Events (`type`, camelCase): `showLoading{messageId, phrase}` (blank id/phrase
//! clears both), `clearLoading`, `setLoadingWordsUseThemeColor{value}`, `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatLoadingState {
    pub loading_message_id: Option<String>,
    pub loading_phrase: Option<String>,
    pub loading_words_use_theme_color: bool,
}

impl Default for ChatLoadingState {
    fn default() -> Self {
        Self {
            loading_message_id: None,
            loading_phrase: None,
            loading_words_use_theme_color: true,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatLoadingEvent {
    ShowLoading {
        #[serde(rename = "messageId")]
        message_id: String,
        phrase: String,
    },
    ClearLoading,
    SetLoadingWordsUseThemeColor { value: bool },
    Reset,
    Close,
}

fn clean(value: String) -> Option<String> {
    if value.trim().is_empty() { None } else { Some(value) }
}

impl ChatLoadingState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.loading_message_id = state.loading_message_id.and_then(clean);
        state.loading_phrase = state.loading_phrase.and_then(clean);
        if state.loading_message_id.is_none() || state.loading_phrase.is_none() {
            state.loading_message_id = None;
            state.loading_phrase = None;
        }
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatLoadingEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatLoadingEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatLoadingEvent::ShowLoading { message_id, phrase } => {
                match (clean(message_id.clone()), clean(phrase.clone())) {
                    (Some(id), Some(text)) => {
                        next.loading_message_id = Some(id);
                        next.loading_phrase = Some(text);
                    }
                    _ => {
                        next.loading_message_id = None;
                        next.loading_phrase = None;
                    }
                }
            }
            ChatLoadingEvent::ClearLoading => {
                next.loading_message_id = None;
                next.loading_phrase = None;
            }
            ChatLoadingEvent::SetLoadingWordsUseThemeColor { value } => {
                next.loading_words_use_theme_color = *value;
            }
            ChatLoadingEvent::Reset | ChatLoadingEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatLoadingEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatLoadingState::default().to_json().unwrap(),
            r#"{"loadingMessageId":null,"loadingPhrase":null,"loadingWordsUseThemeColor":true}"#
        );
    }

    #[test]
    fn show_and_clear_pair_and_blank_clears_both() {
        let shown = ChatLoadingState::default()
            .apply(&event(r#"{"type":"showLoading","messageId":"m1","phrase":"思考中"}"#));
        assert_eq!(shown.loading_message_id.as_deref(), Some("m1"));
        assert_eq!(shown.loading_phrase.as_deref(), Some("思考中"));
        let blank = shown.apply(&event(r#"{"type":"showLoading","messageId":"m1","phrase":"  "}"#));
        assert_eq!(blank.loading_message_id, None);
        assert_eq!(blank.loading_phrase, None);
        let cleared = shown.apply(&event(r#"{"type":"clearLoading"}"#));
        assert_eq!(cleared.loading_message_id, None);
        assert_eq!(cleared.loading_phrase, None);
    }

    #[test]
    fn theme_flag_persists_across_clear_and_restore_cleans_orphans() {
        let state = ChatLoadingState::default()
            .apply(&event(r#"{"type":"setLoadingWordsUseThemeColor","value":false}"#))
            .apply(&event(r#"{"type":"showLoading","messageId":"m1","phrase":"x"}"#))
            .apply(&event(r#"{"type":"clearLoading"}"#));
        assert!(!state.loading_words_use_theme_color);
        let restored = ChatLoadingState::restore(
            r#"{"loadingMessageId":"m1","loadingPhrase":" ","loadingWordsUseThemeColor":false,"extra":1}"#,
        )
        .unwrap();
        assert_eq!(restored.loading_message_id, None);
        assert_eq!(restored.loading_phrase, None);
        assert!(!restored.loading_words_use_theme_color);
        assert!(ChatLoadingState::restore("[]").is_err());
    }
}
