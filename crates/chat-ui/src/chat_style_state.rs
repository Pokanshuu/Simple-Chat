//! Chat display/api-style state owned by Rust (migrated from ChatViewModel).
//!
//! Sixth slice of the ChatViewModel -> Rust migration: the structured
//! `thinkingDisplay` setting (expand + during/after enum) and the `apiStyle`
//! enum snapshot. Kotlin still persists settings and applies them; Rust owns
//! the stored values and validates enum transitions.
//!
//! Wire default:
//! `{"thinkingExpand":false,"thinkingDuring":"FULL","thinkingAfter":"EXPAND","apiStyle":"ANTHROPIC"}`.
//! Events (`type`, camelCase): `setThinkingDisplay{expand,during,after}`,
//! `setApiStyle{value}`, `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ThinkingDuring {
    #[default]
    Full,
    Partial,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ThinkingAfter {
    #[default]
    Expand,
    Collapse,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ApiStyle {
    Openai,
    OpenaiResponses,
    #[default]
    Anthropic,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatStyleState {
    pub thinking_expand: bool,
    pub thinking_during: ThinkingDuring,
    pub thinking_after: ThinkingAfter,
    pub api_style: ApiStyle,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatStyleEvent {
    SetThinkingDisplay {
        expand: bool,
        during: ThinkingDuring,
        after: ThinkingAfter,
    },
    SetApiStyle {
        value: ApiStyle,
    },
    Reset,
    Close,
}

impl ChatStyleState {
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
        let event: ChatStyleEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatStyleEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatStyleEvent::SetThinkingDisplay { expand, during, after } => {
                next.thinking_expand = *expand;
                next.thinking_during = *during;
                next.thinking_after = *after;
            }
            ChatStyleEvent::SetApiStyle { value } => next.api_style = *value,
            ChatStyleEvent::Reset | ChatStyleEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatStyleEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatStyleState::default().to_json().unwrap(),
            r#"{"thinkingExpand":false,"thinkingDuring":"FULL","thinkingAfter":"EXPAND","apiStyle":"ANTHROPIC"}"#
        );
    }

    #[test]
    fn structured_thinking_and_api_style_events_round_trip() {
        let state = ChatStyleState::default()
            .apply(&event(
                r#"{"type":"setThinkingDisplay","expand":true,"during":"PARTIAL","after":"COLLAPSE"}"#,
            ))
            .apply(&event(r#"{"type":"setApiStyle","value":"OPENAI_RESPONSES"}"#));
        assert!(state.thinking_expand);
        assert_eq!(state.thinking_during, ThinkingDuring::Partial);
        assert_eq!(state.thinking_after, ThinkingAfter::Collapse);
        assert_eq!(state.api_style, ApiStyle::OpenaiResponses);
        let reset = state.apply(&event(r#"{"type":"reset"}"#));
        assert_eq!(reset, ChatStyleState::default());
    }

    #[test]
    fn restore_rejects_unknown_enum_and_ignores_unknown_fields() {
        let state = ChatStyleState::restore(
            r#"{"thinkingExpand":true,"thinkingDuring":"PARTIAL","thinkingAfter":"EXPAND","apiStyle":"OPENAI","extra":1}"#,
        )
        .unwrap();
        assert!(state.thinking_expand);
        assert_eq!(state.thinking_during, ThinkingDuring::Partial);
        assert_eq!(state.api_style, ApiStyle::Openai);
        assert!(ChatStyleState::restore(r#"{"apiStyle":"BOGUS"}"#).is_err());
        assert!(ChatStyleState::restore("[]").is_err());
    }
}
