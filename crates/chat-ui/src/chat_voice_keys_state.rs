//! Official TTS/ASR credential snapshot owned by Rust (migrated from ChatViewModel).
//!
//! Eighth slice of the ChatViewModel -> Rust migration: `officialTts` and
//! `officialAsr` wrappers carried only an API key. Rust owns the two optional
//! keys; Kotlin wraps them back into `DeepSeekTts.Config`/`DeepSeekAsr.Config`.
//! Kotlin still decides when official endpoints are available; blank keys
//! normalize to absent.
//!
//! Wire default: `{"officialTtsApiKey":null,"officialAsrApiKey":null}`.
//! Events (`type`, camelCase): `setOfficialTtsApiKey{value}`,
//! `setOfficialAsrApiKey{value}` (value may be null), `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatVoiceKeysState {
    pub official_tts_api_key: Option<String>,
    pub official_asr_api_key: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatVoiceKeysEvent {
    SetOfficialTtsApiKey { value: Option<String> },
    SetOfficialAsrApiKey { value: Option<String> },
    Reset,
    Close,
}

fn clean(value: Option<String>) -> Option<String> {
    value.filter(|text| !text.trim().is_empty())
}

impl ChatVoiceKeysState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.official_tts_api_key = clean(state.official_tts_api_key);
        state.official_asr_api_key = clean(state.official_asr_api_key);
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatVoiceKeysEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatVoiceKeysEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatVoiceKeysEvent::SetOfficialTtsApiKey { value } => next.official_tts_api_key = clean(value.clone()),
            ChatVoiceKeysEvent::SetOfficialAsrApiKey { value } => next.official_asr_api_key = clean(value.clone()),
            ChatVoiceKeysEvent::Reset | ChatVoiceKeysEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatVoiceKeysEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatVoiceKeysState::default().to_json().unwrap(),
            r#"{"officialTtsApiKey":null,"officialAsrApiKey":null}"#
        );
    }

    #[test]
    fn set_and_clear_each_key_independently() {
        let state = ChatVoiceKeysState::default()
            .apply(&event(r#"{"type":"setOfficialTtsApiKey","value":"tts-key"}"#))
            .apply(&event(r#"{"type":"setOfficialAsrApiKey","value":"asr-key"}"#));
        assert_eq!(state.official_tts_api_key.as_deref(), Some("tts-key"));
        assert_eq!(state.official_asr_api_key.as_deref(), Some("asr-key"));
        let cleared = state
            .apply(&event(r#"{"type":"setOfficialTtsApiKey","value":null}"#))
            .apply(&event(r#"{"type":"setOfficialAsrApiKey","value":"   "}"#));
        assert_eq!(cleared.official_tts_api_key, None);
        assert_eq!(cleared.official_asr_api_key, None);
    }

    #[test]
    fn restore_cleans_blanks_and_rejects_wrong_types() {
        let state = ChatVoiceKeysState::restore(
            r#"{"officialTtsApiKey":" ","officialAsrApiKey":"k","extra":1}"#,
        )
        .unwrap();
        assert_eq!(state.official_tts_api_key, None);
        assert_eq!(state.official_asr_api_key.as_deref(), Some("k"));
        assert!(ChatVoiceKeysState::restore(r#"{"officialTtsApiKey":3}"#).is_err());
        assert_eq!(
            state.apply(&event(r#"{"type":"reset"}"#)),
            ChatVoiceKeysState::default()
        );
    }
}
