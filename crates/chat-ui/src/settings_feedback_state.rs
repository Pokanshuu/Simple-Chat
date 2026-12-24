//! Settings-screen small feedback/navigation state owned by Rust (the 36th stateful UI registry).
//!
//! Remaining small business transients in `SettingsScreen`:
//! - `loadingWordsError` — last load/save error shown on the loading-words page
//!   (`null` none; cleared on successful save);
//! - `speechError` — TTS engine/synthesis error shown on the voice page
//!   (`null` none; cleared when playback starts, read-aloud turns off, the
//!   voice page loads, or the user selects/previews/stops a voice);
//! - `deepLinkKey` — last handled deep-link marker (`root` / `image_api` /
//!   `api_profiles`; rememberSaveable). It is initialized to the entry
//!   deep-link key so the first composition never resets a restored page; the
//!   effect only navigates when a *later* deep-link key differs.
//!
//! Rust owns these error messages and the deep-link marker; TTS engine/player
//! work (`rememberSpeechOutput`), voice lists, loading-words list/save I/O,
//! settings store, navigation stack and rendered pages stay Compose.
//!
//! Wire default:
//! `{"loadingWordsError":null,"speechError":null,"deepLinkKey":"root"}`.
//! Events: `failLoadingWords{message}` (blank clears), `clearLoadingWordsError`,
//! `showSpeechError{message}` (blank clears), `clearSpeechError`,
//! `rememberDeepLink{key: root|image_api|api_profiles}`, `reset`/`close`
//! (defaults, idempotent). Restore cleans blank strings, ignores unknown
//! fields, treats blank input as defaults and rejects wrong types / unknown
//! deep-link keys / non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum DeepLinkKeyWire {
    #[default]
    Root,
    ImageApi,
    ApiProfiles,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct SettingsFeedbackState {
    pub loading_words_error: Option<String>,
    pub speech_error: Option<String>,
    pub deep_link_key: DeepLinkKeyWire,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum SettingsFeedbackEvent {
    FailLoadingWords { message: String },
    ClearLoadingWordsError,
    ShowSpeechError { message: String },
    ClearSpeechError,
    RememberDeepLink { key: DeepLinkKeyWire },
    Reset,
    Close,
}

fn clean(message: Option<String>) -> Option<String> {
    message.filter(|message| !message.trim().is_empty())
}

impl SettingsFeedbackState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply(&self, event: &SettingsFeedbackEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            SettingsFeedbackEvent::FailLoadingWords { message } => {
                next.loading_words_error = clean(Some(message.clone()));
            }
            SettingsFeedbackEvent::ClearLoadingWordsError => next.loading_words_error = None,
            SettingsFeedbackEvent::ShowSpeechError { message } => {
                next.speech_error = clean(Some(message.clone()));
            }
            SettingsFeedbackEvent::ClearSpeechError => next.speech_error = None,
            SettingsFeedbackEvent::RememberDeepLink { key } => next.deep_link_key = *key,
            SettingsFeedbackEvent::Reset | SettingsFeedbackEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: SettingsFeedbackEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.loading_words_error = clean(self.loading_words_error);
        self.speech_error = clean(self.speech_error);
        self
    }

    pub fn invariants_hold(&self) -> bool {
        self.loading_words_error
            .as_ref()
            .is_none_or(|error| !error.trim().is_empty())
            && self
                .speech_error
                .as_ref()
                .is_none_or(|error| !error.trim().is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str =
        r#"{"loadingWordsError":null,"speechError":null,"deepLinkKey":"root"}"#;

    fn apply(state: &SettingsFeedbackState, value: serde_json::Value) -> SettingsFeedbackState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_loading_words_error_lifecycle() {
        let state = SettingsFeedbackState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(state.deep_link_key, DeepLinkKeyWire::Root);
        assert!(state.invariants_hold());

        let failed = apply(&state, json!({"type":"failLoadingWords","message":"Disk full"}));
        assert_eq!(
            failed.to_json().unwrap(),
            r#"{"loadingWordsError":"Disk full","speechError":null,"deepLinkKey":"root"}"#
        );
        let replaced = apply(&failed, json!({"type":"failLoadingWords","message":"Read failed"}));
        assert_eq!(replaced.loading_words_error.as_deref(), Some("Read failed"));
        let cleared = apply(&replaced, json!({"type":"clearLoadingWordsError"}));
        assert_eq!(cleared, state);
        assert_eq!(apply(&cleared, json!({"type":"clearLoadingWordsError"})), cleared);
        // Blank failure message clears instead of storing empty text.
        let blank = apply(&failed, json!({"type":"failLoadingWords","message":"   "}));
        assert_eq!(blank.loading_words_error, None);
        // Repeated success-clear is harmless and does not touch other fields.
        let with_speech = apply(
            &failed,
            json!({"type":"showSpeechError","message":"TTS unavailable"}),
        );
        let cleared_words = apply(&with_speech, json!({"type":"clearLoadingWordsError"}));
        assert_eq!(cleared_words.loading_words_error, None);
        assert_eq!(cleared_words.speech_error.as_deref(), Some("TTS unavailable"));
    }

    #[test]
    fn speech_error_set_clear_blank_and_independent() {
        let state = SettingsFeedbackState::default();
        let failed = apply(&state, json!({"type":"showSpeechError","message":"No TTS engine"}));
        assert_eq!(
            failed.to_json().unwrap(),
            r#"{"loadingWordsError":null,"speechError":"No TTS engine","deepLinkKey":"root"}"#
        );
        // Playback/selection/preview/stop/disable all send clearSpeechError.
        let playing = apply(&failed, json!({"type":"clearSpeechError"}));
        assert_eq!(playing, state);
        assert_eq!(apply(&playing, json!({"type":"clearSpeechError"})), playing);
        // A later error replaces the previous text; blank clears.
        let second = apply(&failed, json!({"type":"showSpeechError","message":"Synthesis failed"}));
        assert_eq!(second.speech_error.as_deref(), Some("Synthesis failed"));
        let blank = apply(&failed, json!({"type":"showSpeechError","message":"  "}));
        assert_eq!(blank.speech_error, None);
        // Loading-words error and deep-link marker are untouched by speech events.
        let with_words = apply(
            &apply(&state, json!({"type":"failLoadingWords","message":"Load failed"})),
            json!({"type":"rememberDeepLink","key":"image_api"}),
        );
        let speech = apply(&with_words, json!({"type":"showSpeechError","message":"TTS unavailable"}));
        assert_eq!(speech.loading_words_error.as_deref(), Some("Load failed"));
        assert_eq!(speech.deep_link_key, DeepLinkKeyWire::ImageApi);
        let cleared = apply(&speech, json!({"type":"clearSpeechError"}));
        assert_eq!(cleared.loading_words_error.as_deref(), Some("Load failed"));
        assert_eq!(cleared.deep_link_key, DeepLinkKeyWire::ImageApi);
    }

    #[test]
    fn deep_link_marker_transitions_and_is_independent() {
        let state = SettingsFeedbackState::default();
        for (wire, expected) in [
            ("image_api", DeepLinkKeyWire::ImageApi),
            ("api_profiles", DeepLinkKeyWire::ApiProfiles),
            ("root", DeepLinkKeyWire::Root),
            ("image_api", DeepLinkKeyWire::ImageApi),
        ] {
            let next = apply(&state, json!({"type":"rememberDeepLink","key":wire}));
            assert_eq!(next.deep_link_key, expected);
            assert_eq!(next.speech_error, None);
            assert_eq!(next.loading_words_error, None);
        }
        let image = apply(&state, json!({"type":"rememberDeepLink","key":"image_api"}));
        let profiles = apply(&image, json!({"type":"rememberDeepLink","key":"api_profiles"}));
        assert_eq!(profiles.deep_link_key, DeepLinkKeyWire::ApiProfiles);
        // Re-remembering the same key is idempotent.
        assert_eq!(
            apply(&profiles, json!({"type":"rememberDeepLink","key":"api_profiles"})),
            profiles
        );
        // Other feedback events leave the marker alone.
        let error = apply(&profiles, json!({"type":"failLoadingWords","message":"boom"}));
        assert_eq!(error.deep_link_key, DeepLinkKeyWire::ApiProfiles);
    }

    #[test]
    fn malformed_events_and_reset_close_are_safe() {
        let dirty = apply(
            &apply(
                &apply(&SettingsFeedbackState::default(), json!({"type":"failLoadingWords","message":"boom"})),
                json!({"type":"showSpeechError","message":"tts"})),
            json!({"type":"rememberDeepLink","key":"api_profiles"}),
        );
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"failLoadingWords"}"#,
            r#"{"type":"failLoadingWords","message":7}"#,
            r#"{"type":"showSpeechError"}"#,
            r#"{"type":"showSpeechError","message":false}"#,
            r#"{"type":"rememberDeepLink"}"#,
            r#"{"type":"rememberDeepLink","key":"settings"}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(dirty.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let shown = apply(&dirty, json!({"type":"showSpeechError","message":"new","future":1}));
        assert_eq!(shown.speech_error.as_deref(), Some("new"));
        assert_eq!(shown.deep_link_key, DeepLinkKeyWire::ApiProfiles);
        let remembered = apply(&shown, json!({"type":"rememberDeepLink","key":"root","future":1}));
        assert_eq!(remembered.deep_link_key, DeepLinkKeyWire::Root);
        assert_eq!(remembered.loading_words_error.as_deref(), Some("boom"));
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, SettingsFeedbackState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn restore_cleans_blanks_and_rejects_bad_shapes() {
        assert_eq!(SettingsFeedbackState::restore("  ").unwrap(), SettingsFeedbackState::default());
        assert_eq!(SettingsFeedbackState::restore("{}").unwrap(), SettingsFeedbackState::default());
        assert_eq!(SettingsFeedbackState::restore(DEFAULT_JSON).unwrap(), SettingsFeedbackState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"loadingWordsError":7}"#,
            r#"{"speechError":false}"#,
            r#"{"deepLinkKey":"settings"}"#,
            r#"{"deepLinkKey":true}"#,
        ] {
            assert!(SettingsFeedbackState::restore(bad).is_err(), "should reject {bad}");
        }
        let cleaned = SettingsFeedbackState::restore(
            r#"{"loadingWordsError":"  ","speechError":"   ","deepLinkKey":"image_api","future":1}"#,
        )
        .unwrap();
        assert_eq!(cleaned.loading_words_error, None);
        assert_eq!(cleaned.speech_error, None);
        assert_eq!(cleaned.deep_link_key, DeepLinkKeyWire::ImageApi);
        let restored = SettingsFeedbackState::restore(
            r#"{"loadingWordsError":"Load failed","speechError":"TTS unavailable","deepLinkKey":"api_profiles"}"#,
        )
        .unwrap();
        assert_eq!(
            restored.to_json().unwrap(),
            r#"{"loadingWordsError":"Load failed","speechError":"TTS unavailable","deepLinkKey":"api_profiles"}"#
        );
        assert!(restored.invariants_hold());
    }
}
