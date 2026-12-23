//! Chat composer transient status (the 17th stateful UI registry).
//!
//! `ChatScreen` used to keep five small Compose fields for ephemeral status:
//!
//! - `attachError: String?` — attachment read/pick failure banner;
//! - `speechError: String?` — TTS/voice error banner;
//! - `fileUploads: Int` — in-flight remote file upload count;
//! - `voiceCancelling: Boolean` — user slid up to cancel the current hold;
//! - `voiceTapMode: Boolean` — current voice interaction uses tap-to-toggle.
//!
//! Each was reset or updated from many unrelated callbacks/effects (permission
//! results, TTS error/speaking effects, file pickers, upload `finally`, voice
//! start/finish/cancel). This module owns those transient status fields in
//! Rust so callbacks only dispatch intent events and Compose reads the
//! snapshot. Error strings are formatted/localized by Compose and passed
//! through verbatim; Rust does not generate UI copy.
//!
//! Events (camelCase, internally tagged `type`):
//! - `setAttachError { message }` — `null`/missing/blank clears, otherwise sets.
//! - `setSpeechError { message }` — same rules.
//! - `beginFileUpload` / `endFileUpload` — saturating counter (`u32`, never
//!   underflows; a stray `end` at zero is a no-op).
//! - `setVoiceCancelling { value }` / `setVoiceTapMode { value }`.
//! - `resetVoice` — set both voice flags false (tap cancel / voice finish).
//! - `clear` / `close` — reset every field to defaults; idempotent, never
//!   releases the handle.
//!
//! Wire shape (all fields always present):
//! `{"attachError":null,"speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}`.
//! Restore drops blank error strings, ignores unknown fields, accepts blank
//! input as defaults and rejects non-object JSON or wrong field types.
//! Invariants: error fields are either `None` or non-blank; `fileUploads`
//! never exceeds `u32::MAX` (saturating).
//!
//! What stays in Compose: formatting/localizing error text, `BannerBar`/
//! upload-indicator rendering, starting/stopping voice input and all side
//! effects.

use serde::{Deserialize, Serialize};

/// Transient composer status fields.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatStatusState {
    #[serde(rename = "attachError")]
    pub attach_error: Option<String>,
    #[serde(rename = "speechError")]
    pub speech_error: Option<String>,
    pub file_uploads: u32,
    pub voice_cancelling: bool,
    pub voice_tap_mode: bool,
}

/// One composer-status intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatStatusEvent {
    /// Set or clear the attachment error banner (`null`/blank clears).
    SetAttachError {
        #[serde(default)]
        message: Option<String>,
    },
    /// Set or clear the speech error banner (`null`/blank clears).
    SetSpeechError {
        #[serde(default)]
        message: Option<String>,
    },
    /// Increment the in-flight remote upload count (saturating).
    BeginFileUpload,
    /// Decrement the in-flight remote upload count (saturating at zero).
    EndFileUpload,
    /// Set the voice "slide to cancel" latch.
    SetVoiceCancelling { value: bool },
    /// Set the voice tap-to-toggle mode latch.
    SetVoiceTapMode { value: bool },
    /// Clear both voice flags.
    ResetVoice,
    /// Reset every field to defaults.
    Clear,
    /// Reset every field to defaults; idempotent and keeps the handle usable.
    Close,
}

impl ChatStatusState {
    /// Parses a saved snapshot; blank input restores defaults.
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

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &ChatStatusEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ChatStatusEvent::SetAttachError { message } => {
                next.attach_error = clean_message(message.as_deref());
            }
            ChatStatusEvent::SetSpeechError { message } => {
                next.speech_error = clean_message(message.as_deref());
            }
            ChatStatusEvent::BeginFileUpload => {
                next.file_uploads = next.file_uploads.saturating_add(1);
            }
            ChatStatusEvent::EndFileUpload => {
                next.file_uploads = next.file_uploads.saturating_sub(1);
            }
            ChatStatusEvent::SetVoiceCancelling { value } => next.voice_cancelling = *value,
            ChatStatusEvent::SetVoiceTapMode { value } => next.voice_tap_mode = *value,
            ChatStatusEvent::ResetVoice => {
                next.voice_cancelling = false;
                next.voice_tap_mode = false;
            }
            ChatStatusEvent::Clear | ChatStatusEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it; malformed events return `Err`
    /// and leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatStatusEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.attach_error = clean_message(self.attach_error.as_deref());
        self.speech_error = clean_message(self.speech_error.as_deref());
        self
    }

    /// Invariants: error messages are absent or non-blank.
    pub fn invariants_hold(&self) -> bool {
        [&self.attach_error, &self.speech_error]
            .into_iter()
            .all(|message| message.as_ref().is_none_or(|text| !text.trim().is_empty()))
    }
}

fn clean_message(message: Option<&str>) -> Option<String> {
    message
        .filter(|text| !text.trim().is_empty())
        .map(str::to_string)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"attachError":null,"speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}"#;

    fn event(value: serde_json::Value) -> ChatStatusEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn apply(state: &ChatStatusState, value: serde_json::Value) -> ChatStatusState {
        state.apply(&event(value))
    }

    #[test]
    fn default_wire_shape_and_error_banners_round_trip() {
        let state = ChatStatusState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let attach = apply(&state, json!({"type":"setAttachError","message":"read failed"}));
        assert_eq!(
            attach.to_json().unwrap(),
            r#"{"attachError":"read failed","speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}"#
        );
        let both = apply(&attach, json!({"type":"setSpeechError","message":"tts failed"}));
        assert_eq!(both.attach_error.as_deref(), Some("read failed"));
        assert_eq!(both.speech_error.as_deref(), Some("tts failed"));
        // Clearing one leaves the other untouched.
        let speech_cleared = apply(&both, json!({"type":"setSpeechError","message":null}));
        assert_eq!(speech_cleared.attach_error.as_deref(), Some("read failed"));
        assert_eq!(speech_cleared.speech_error, None);
    }

    #[test]
    fn blank_or_missing_messages_clear_errors_and_strings_are_verbatim() {
        let with_errors = apply(
            &apply(&ChatStatusState::default(), json!({"type":"setAttachError","message":"a"})),
            json!({"type":"setSpeechError","message":"b"}),
        );
        assert_eq!(
            apply(&with_errors, json!({"type":"setAttachError","message":"   "})).attach_error,
            None
        );
        assert_eq!(
            apply(&with_errors, json!({"type":"setAttachError"})).attach_error,
            None
        );
        assert_eq!(
            apply(&with_errors, json!({"type":"setSpeechError","message":""})).speech_error,
            None
        );
        let verbatim = apply(&with_errors, json!({"type":"setAttachError","message":"  keep me  "}));
        assert_eq!(verbatim.attach_error.as_deref(), Some("  keep me  "));
        assert!(verbatim.invariants_hold());
    }

    #[test]
    fn upload_counter_saturates_at_both_ends() {
        let state = ChatStatusState::default();
        let one = apply(&state, json!({"type":"beginFileUpload"}));
        assert_eq!(one.file_uploads, 1);
        let three = apply(
            &apply(&one, json!({"type":"beginFileUpload"})),
            json!({"type":"beginFileUpload"}),
        );
        assert_eq!(three.file_uploads, 3);
        let two = apply(&three, json!({"type":"endFileUpload"}));
        assert_eq!(two.file_uploads, 2);
        // Stray end at zero does not underflow.
        let zero = apply(&state, json!({"type":"endFileUpload"}));
        assert_eq!(zero.file_uploads, 0);
        assert_eq!(zero, state);
        // Saturation at u32::MAX.
        let max = ChatStatusState { file_uploads: u32::MAX, ..Default::default() };
        let still_max = apply(&max, json!({"type":"beginFileUpload"}));
        assert_eq!(still_max.file_uploads, u32::MAX);
        let one_below = apply(&still_max, json!({"type":"endFileUpload"}));
        assert_eq!(one_below.file_uploads, u32::MAX - 1);
    }

    #[test]
    fn voice_flags_toggle_independently_and_reset_together() {
        let state = ChatStatusState::default();
        let cancelling = apply(&state, json!({"type":"setVoiceCancelling","value":true}));
        assert!(cancelling.voice_cancelling);
        assert!(!cancelling.voice_tap_mode);
        let both = apply(&cancelling, json!({"type":"setVoiceTapMode","value":true}));
        assert!(both.voice_cancelling && both.voice_tap_mode);
        let only_tap = apply(&both, json!({"type":"setVoiceCancelling","value":false}));
        assert!(!only_tap.voice_cancelling && only_tap.voice_tap_mode);
        let reset = apply(&both, json!({"type":"resetVoice"}));
        assert!(!reset.voice_cancelling && !reset.voice_tap_mode);
        // Reset voice leaves errors and uploads alone.
        let busy = apply(
            &apply(&both, json!({"type":"setAttachError","message":"e"})),
            json!({"type":"beginFileUpload"}),
        );
        let cleared_voice = apply(&busy, json!({"type":"resetVoice"}));
        assert_eq!(cleared_voice.attach_error.as_deref(), Some("e"));
        assert_eq!(cleared_voice.file_uploads, 1);
    }

    #[test]
    fn clear_and_close_reset_everything_and_are_idempotent() {
        let full = apply(
            &apply(
                &apply(
                    &apply(
                        &apply(&ChatStatusState::default(), json!({"type":"setAttachError","message":"a"})),
                        json!({"type":"setSpeechError","message":"b"}),
                    ),
                    json!({"type":"beginFileUpload"}),
                ),
                json!({"type":"setVoiceCancelling","value":true}),
            ),
            json!({"type":"setVoiceTapMode","value":true}),
        );
        for kind in ["clear", "close"] {
            let reset = apply(&full, json!({"type": kind}));
            assert_eq!(reset, ChatStatusState::default());
            assert_eq!(reset.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&reset, json!({"type": kind})), reset);
            assert!(reset.invariants_hold());
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&ChatStatusState::default(), json!({"type":"setAttachError","message":"a"}));
        for bad in [
            r#"{"type":"setAttachError","message":7}"#,
            r#"{"type":"setSpeechError","message":["x"]}"#,
            r#"{"type":"setVoiceCancelling","value":"yes"}"#,
            r#"{"type":"setVoiceTapMode","value":1}"#,
            r#"{"type":"unknown"}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Missing optional fields are safe: message absent clears; bool missing errors.
        assert_eq!(state.apply_json(r#"{"type":"setAttachError"}"#).unwrap().attach_error, None);
        assert!(state.apply_json(r#"{"type":"setVoiceCancelling"}"#).is_err());
        // Unknown fields on valid events are ignored.
        let next = state.apply_json(r#"{"type":"beginFileUpload","future":1}"#).unwrap();
        assert_eq!(next.attach_error.as_deref(), Some("a"));
        assert_eq!(next.file_uploads, 1);
    }

    #[test]
    fn restore_normalizes_blank_errors_and_defaults_modal_fields() {
        assert_eq!(ChatStatusState::restore("  ").unwrap(), ChatStatusState::default());
        assert!(ChatStatusState::restore("[]").is_err());
        assert!(ChatStatusState::restore("{bad").is_err());
        assert!(ChatStatusState::restore(r#"{"fileUploads":-1}"#).is_err());
        assert!(ChatStatusState::restore(r#"{"attachError":5}"#).is_err());
        assert!(ChatStatusState::restore(r#"{"voiceTapMode":"true"}"#).is_err());

        let restored = ChatStatusState::restore(
            r#"{"attachError":"  ","speechError":"tts","fileUploads":2,"voiceCancelling":true,"voiceTapMode":true,"future":1}"#,
        )
        .unwrap();
        assert_eq!(restored.attach_error, None);
        assert_eq!(restored.speech_error.as_deref(), Some("tts"));
        assert_eq!(restored.file_uploads, 2);
        assert!(restored.voice_cancelling && restored.voice_tap_mode);
        assert!(restored.invariants_hold());

        let partial = ChatStatusState::restore(r#"{"fileUploads":3}"#).unwrap();
        assert_eq!(partial.file_uploads, 3);
        assert_eq!(partial.attach_error, None);
        assert!(!partial.voice_cancelling && !partial.voice_tap_mode);
    }
}
