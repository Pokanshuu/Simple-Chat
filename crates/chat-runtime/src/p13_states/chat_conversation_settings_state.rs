//! Conversation settings snapshot owned by Rust (migrated from ChatViewModel).
//!
//! Thirteenth slice of the ChatViewModel -> Rust migration: `settings:
//! ConversationSettings` (mode, systemPrompt, enabledPresetIds, model,
//! reasoningLevel, temperature, topP, maxTokens, banEnglishThinking).
//! Kotlin still persists/applies settings and builds requests; Rust owns the
//! snapshot and validates enum values via serde.
//!
//! Wire shape: root object with camelCase fields matching ConversationSettings.
//! Events (`type`, camelCase): `setSettings{settings:{...}}`, `reset`, `close`.

use super::chat_models_state::ModelInfoData;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ConversationMode {
    #[default]
    Creative,
    Roleplay,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ReasoningLevel {
    #[default]
    Off,
    Minimal,
    Low,
    Medium,
    High,
    Xhigh,
    Max,
    Ultra,
}

fn default_model() -> ModelInfoData {
    ModelInfoData {
        id: "deepseek-chat".into(),
        display_name: "deepseek-chat".into(),
        supports_vision: false,
        supports_thinking: true,
        context_window: 128_000,
        max_output_tokens: None,
        effort_levels: None,
        reasoning_wire: super::chat_models_state::ReasoningWire::Deepseek,
        completion_token_field: false,
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ConversationSettingsData {
    pub mode: ConversationMode,
    pub system_prompt: String,
    pub enabled_preset_ids: Vec<String>,
    pub model: ModelInfoData,
    pub reasoning_level: ReasoningLevel,
    pub temperature: f32,
    pub top_p: f32,
    pub max_tokens: Option<i32>,
    pub ban_english_thinking: bool,
}

impl Default for ConversationSettingsData {
    fn default() -> Self {
        Self {
            mode: ConversationMode::Creative,
            system_prompt: String::new(),
            enabled_preset_ids: Vec::new(),
            model: default_model(),
            reasoning_level: ReasoningLevel::Off,
            temperature: 1.0,
            top_p: 1.0,
            max_tokens: None,
            ban_english_thinking: false,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatConversationSettingsEvent {
    SetSettings { settings: ConversationSettingsData },
    Reset,
    Close,
}

impl ConversationSettingsData {
    fn normalized(mut self) -> Self {
        self.enabled_preset_ids.retain(|id| !id.trim().is_empty());
        if self.model.display_name.trim().is_empty() {
            self.model.display_name = self.model.id.clone();
        }
        self
    }
}

impl Default for ChatConversationSettingsState {
    fn default() -> Self {
        Self { settings: ConversationSettingsData::default() }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatConversationSettingsState {
    pub settings: ConversationSettingsData,
}

impl ChatConversationSettingsState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.settings = state.settings.normalized();
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatConversationSettingsEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatConversationSettingsEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatConversationSettingsEvent::SetSettings { settings } => {
                next.settings = settings.clone().normalized();
            }
            ChatConversationSettingsEvent::Reset | ChatConversationSettingsEvent::Close => {
                next = Self::default();
            }
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatConversationSettingsEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_contains_full_settings_and_round_trips() {
        let json = ChatConversationSettingsState::default().to_json().unwrap();
        assert!(json.contains(r#""mode":"CREATIVE""#));
        assert!(json.contains(r#""reasoningLevel":"OFF""#));
        assert!(json.contains(r#""contextWindow":128000"#));
        let parsed = ChatConversationSettingsState::restore(&json).unwrap();
        assert_eq!(parsed, ChatConversationSettingsState::default());
    }

    #[test]
    fn set_settings_updates_all_fields_and_filters_blank_presets() {
        let state = ChatConversationSettingsState::default().apply(&event(
            r#"{"type":"setSettings","settings":{"mode":"ROLEPLAY","systemPrompt":"你是作家","enabledPresetIds":["p1","  "],"model":{"id":"m1","displayName":"M1","supportsVision":true,"supportsThinking":true,"contextWindow":64000,"maxOutputTokens":4096,"effortLevels":["low","high"],"reasoningWire":"EFFORT","completionTokenField":true},"reasoningLevel":"HIGH","temperature":0.7,"topP":0.95,"maxTokens":2048,"banEnglishThinking":true}}"#,
        ));
        let s = &state.settings;
        assert_eq!(s.mode, ConversationMode::Roleplay);
        assert_eq!(s.system_prompt, "你是作家");
        assert_eq!(s.enabled_preset_ids, vec!["p1"]);
        assert_eq!(s.model.id, "m1");
        assert_eq!(s.model.context_window, 64_000);
        assert_eq!(s.reasoning_level, ReasoningLevel::High);
        assert!((s.temperature - 0.7).abs() < 1e-6);
        assert!((s.top_p - 0.95).abs() < 1e-6);
        assert_eq!(s.max_tokens, Some(2048));
        assert!(s.ban_english_thinking);
    }

    #[test]
    fn restore_rejects_unknown_enum_and_cleans_blank_presets() {
        let state = ChatConversationSettingsState::restore(
            r#"{"settings":{"enabledPresetIds":["p1"," "],"model":{"id":"m1"},"mode":"ROLEPLAY","reasoningLevel":"MAX","extra":1}}"#,
        )
        .unwrap();
        assert_eq!(state.settings.mode, ConversationMode::Roleplay);
        assert_eq!(state.settings.reasoning_level, ReasoningLevel::Max);
        assert_eq!(state.settings.enabled_preset_ids, vec!["p1"]);
        assert_eq!(state.settings.model.display_name, "m1");
        assert!(ChatConversationSettingsState::restore(r#"{"settings":{"mode":"BOGUS"}}"#).is_err());
    }
}
