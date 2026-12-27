//! Third-party voice API configuration snapshot owned by Rust (migrated from ChatViewModel).
//!
//! Eleventh slice of the ChatViewModel -> Rust migration: the structured
//! `thirdPartyVoiceApi: VoiceApiConfig?` (endpoint/key/capabilities/voices).
//! Kotlin still persists the encrypted config and calls speech endpoints; Rust
//! owns the snapshot, defaults and basic normalization (blank adapter/model).
//!
//! Wire default: `{"thirdPartyVoiceApi":null}`.
//! Events (`type`, camelCase): `setThirdPartyVoiceApi{config:{...}}`,
//! `clearThirdPartyVoiceApi`, `reset`, `close`.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct VoiceApiConfigData {
    pub enabled: bool,
    pub base_url: String,
    pub reuse_chat_key: bool,
    pub api_key_encrypted: String,
    pub adapter: String,
    pub voices: Vec<String>,
    pub custom_voices: Vec<String>,
    pub voice_labels: BTreeMap<String, String>,
    pub model: String,
}

impl Default for VoiceApiConfigData {
    fn default() -> Self {
        Self {
            enabled: false,
            base_url: String::new(),
            reuse_chat_key: true,
            api_key_encrypted: String::new(),
            adapter: "OPENAI_TTS".into(),
            voices: Vec::new(),
            custom_voices: Vec::new(),
            voice_labels: BTreeMap::new(),
            model: "tts-1".into(),
        }
    }
}

impl VoiceApiConfigData {
    fn normalized(mut self) -> Self {
        if self.adapter.trim().is_empty() {
            self.adapter = "OPENAI_TTS".into();
        }
        if self.model.trim().is_empty() {
            self.model = "tts-1".into();
        }
        self.voices.retain(|v| !v.trim().is_empty());
        self.custom_voices.retain(|v| !v.trim().is_empty());
        self
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatThirdPartyVoiceState {
    pub third_party_voice_api: Option<VoiceApiConfigData>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatThirdPartyVoiceEvent {
    SetThirdPartyVoiceApi { config: VoiceApiConfigData },
    ClearThirdPartyVoiceApi,
    Reset,
    Close,
}

impl ChatThirdPartyVoiceState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.third_party_voice_api = state.third_party_voice_api.map(VoiceApiConfigData::normalized);
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatThirdPartyVoiceEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatThirdPartyVoiceEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatThirdPartyVoiceEvent::SetThirdPartyVoiceApi { config } => {
                next.third_party_voice_api = Some(config.clone().normalized());
            }
            ChatThirdPartyVoiceEvent::ClearThirdPartyVoiceApi => next.third_party_voice_api = None,
            ChatThirdPartyVoiceEvent::Reset | ChatThirdPartyVoiceEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatThirdPartyVoiceEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatThirdPartyVoiceState::default().to_json().unwrap(),
            r#"{"thirdPartyVoiceApi":null}"#
        );
    }

    #[test]
    fn set_round_trip_with_voices_and_labels_and_clear() {
        let state = ChatThirdPartyVoiceState::default().apply(&event(
            r#"{"type":"setThirdPartyVoiceApi","config":{"enabled":true,"baseUrl":"https://x","adapter":"DASHSCOPE_TTS","voices":["Cherry","  "],"customVoices":["my"],"voiceLabels":{"Cherry":"樱桃"},"model":"qwen3-tts-flash"}}"#,
        ));
        let cfg = state.third_party_voice_api.as_ref().unwrap();
        assert!(cfg.enabled);
        assert_eq!(cfg.base_url, "https://x");
        assert_eq!(cfg.adapter, "DASHSCOPE_TTS");
        assert_eq!(cfg.voices, vec!["Cherry"]);
        assert_eq!(cfg.custom_voices, vec!["my"]);
        assert_eq!(cfg.voice_labels.get("Cherry").map(String::as_str), Some("樱桃"));
        let cleared = state.apply(&event(r#"{"type":"clearThirdPartyVoiceApi"}"#));
        assert_eq!(cleared.third_party_voice_api, None);
    }

    #[test]
    fn defaults_and_normalization_apply_on_restore() {
        let restored = ChatThirdPartyVoiceState::restore(
            r#"{"thirdPartyVoiceApi":{"enabled":true,"adapter":" ","model":" ","voices":["a"," "],"extra":1}}"#,
        )
        .unwrap();
        let cfg = restored.third_party_voice_api.as_ref().unwrap();
        assert!(cfg.enabled);
        assert_eq!(cfg.adapter, "OPENAI_TTS");
        assert_eq!(cfg.model, "tts-1");
        assert!(cfg.reuse_chat_key);
        assert_eq!(cfg.voices, vec!["a"]);
        assert!(ChatThirdPartyVoiceState::restore("[]").is_err());
    }
}
