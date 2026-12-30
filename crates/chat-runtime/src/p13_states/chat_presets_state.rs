//! Preset prompt list owned by Rust (migrated from ChatViewModel).
//!
//! Tenth slice of the ChatViewModel -> Rust migration: `presets: List<Preset>`
//! (id, name, content). Room remains the persistence source of truth; Kotlin
//! observes it and publishes the list, Rust owns the snapshot and filters
//! entries with blank ids.
//!
//! Wire default: `{"presets":[]}`.
//! Events (`type`, camelCase): `setPresets{presets:[{id,name,content}]}`,
//! `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PresetData {
    pub id: String,
    pub name: String,
    pub content: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatPresetsState {
    pub presets: Vec<PresetData>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatPresetsEvent {
    SetPresets { presets: Vec<PresetData> },
    Reset,
    Close,
}

fn sanitize(mut list: Vec<PresetData>) -> Vec<PresetData> {
    list.retain(|p| !p.id.trim().is_empty());
    list
}

impl ChatPresetsState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.presets = sanitize(state.presets);
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatPresetsEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatPresetsEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatPresetsEvent::SetPresets { presets } => next.presets = sanitize(presets.clone()),
            ChatPresetsEvent::Reset | ChatPresetsEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatPresetsEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(ChatPresetsState::default().to_json().unwrap(), r#"{"presets":[]}"#);
    }

    #[test]
    fn set_presets_round_trip_and_filters_blank_ids() {
        let state = ChatPresetsState::default().apply(&event(
            r#"{"type":"setPresets","presets":[{"id":"p1","name":"写作","content":"你是作家"},{"id":"  ","name":"bad","content":"x"}]}"#,
        ));
        assert_eq!(state.presets.len(), 1);
        assert_eq!(state.presets[0].name, "写作");
        assert_eq!(state.presets[0].content, "你是作家");
        assert_eq!(state.apply(&event(r#"{"type":"reset"}"#)), ChatPresetsState::default());
    }

    #[test]
    fn restore_filters_blank_ids_and_rejects_wrong_types() {
        let state = ChatPresetsState::restore(
            r#"{"presets":[{"id":"p1","name":"n","content":"c"},{"id":" ","name":"bad","content":"x"}],"extra":1}"#,
        )
        .unwrap();
        assert_eq!(state.presets.len(), 1);
        assert_eq!(state.presets[0].id, "p1");
        assert!(ChatPresetsState::restore(r#"{"presets":"no"}"#).is_err());
        assert!(ChatPresetsState::restore("[]").is_err());
    }
}
