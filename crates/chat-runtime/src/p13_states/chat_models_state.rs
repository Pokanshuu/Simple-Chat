//! Available model catalog snapshot owned by Rust (migrated from ChatViewModel).
//!
//! Twelfth slice of the ChatViewModel -> Rust migration: `models: List<ModelInfo>`
//! (picker model descriptors including capability/window/effort/wire fields).
//! Kotlin still builds catalogs from settings and runs model selection; Rust
//! owns the snapshot and normalizes display names/blank ids.
//!
//! Wire default: `{"models":[]}`.
//! Events (`type`, camelCase): `setModels{models:[{...}]}`, `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ReasoningWire {
    #[default]
    Deepseek,
    Effort,
    ReasoningObject,
    EnableThinking,
}

fn default_window() -> u32 {
    128_000
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ModelInfoData {
    pub id: String,
    pub display_name: String,
    pub supports_vision: bool,
    pub supports_thinking: bool,
    #[serde(default = "default_window")]
    pub context_window: u32,
    pub max_output_tokens: Option<i64>,
    pub effort_levels: Option<Vec<String>>,
    pub reasoning_wire: ReasoningWire,
    pub completion_token_field: bool,
}

impl Default for ModelInfoData {
    fn default() -> Self {
        Self {
            id: String::new(),
            display_name: String::new(),
            supports_vision: false,
            supports_thinking: false,
            context_window: default_window(),
            max_output_tokens: None,
            effort_levels: None,
            reasoning_wire: ReasoningWire::Deepseek,
            completion_token_field: false,
        }
    }
}

impl ModelInfoData {
    fn normalized(mut self) -> Self {
        if self.display_name.trim().is_empty() {
            self.display_name = self.id.clone();
        }
        self
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatModelsState {
    pub models: Vec<ModelInfoData>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatModelsEvent {
    SetModels { models: Vec<ModelInfoData> },
    Reset,
    Close,
}

fn sanitize(list: Vec<ModelInfoData>) -> Vec<ModelInfoData> {
    list.into_iter()
        .filter(|m| !m.id.trim().is_empty())
        .map(ModelInfoData::normalized)
        .collect()
}

impl ChatModelsState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.models = sanitize(state.models);
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatModelsEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatModelsEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatModelsEvent::SetModels { models } => next.models = sanitize(models.clone()),
            ChatModelsEvent::Reset | ChatModelsEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatModelsEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(ChatModelsState::default().to_json().unwrap(), r#"{"models":[]}"#);
    }

    #[test]
    fn set_models_round_trip_and_filters_blank_ids() {
        let state = ChatModelsState::default().apply(&event(
            r#"{"type":"setModels","models":[{"id":"deepseek-chat","displayName":"DeepSeek Chat","supportsVision":false,"supportsThinking":true,"contextWindow":128000,"maxOutputTokens":8192,"effortLevels":["low","high"],"reasoningWire":"EFFORT","completionTokenField":true},{"id":"  ","displayName":"bad"}]}"#,
        ));
        assert_eq!(state.models.len(), 1);
        let model = &state.models[0];
        assert_eq!(model.id, "deepseek-chat");
        assert_eq!(model.display_name, "DeepSeek Chat");
        assert_eq!(model.context_window, 128_000);
        assert_eq!(model.max_output_tokens, Some(8192));
        assert_eq!(model.reasoning_wire, ReasoningWire::Effort);
        assert!(model.completion_token_field);
        assert_eq!(state.apply(&event(r#"{"type":"reset"}"#)), ChatModelsState::default());
    }

    #[test]
    fn restore_normalizes_missing_display_name_and_defaults() {
        let state = ChatModelsState::restore(
            r#"{"models":[{"id":"m1","supportsThinking":true,"extra":1}]}"#,
        )
        .unwrap();
        let model = &state.models[0];
        assert_eq!(model.display_name, "m1");
        assert!(model.supports_thinking);
        assert_eq!(model.context_window, 128_000);
        assert_eq!(model.reasoning_wire, ReasoningWire::Deepseek);
        assert!(ChatModelsState::restore(r#"{"models":"no"}"#).is_err());
        assert!(ChatModelsState::restore("[]").is_err());
    }
}
