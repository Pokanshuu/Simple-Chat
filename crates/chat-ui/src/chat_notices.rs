//! Chat notice/banner state owned by Rust (migrated from ChatViewModel).
//!
//! First slice of the ChatViewModel -> Rust migration: the four ephemeral
//! notice strings (`banner`, `imageSkipNotice`, `retrySkipNotice`, `modelHint`).
//! Business logic still decides *what* text to show (localized by Compose);
//! Rust owns the stored value and its transitions so no second Kotlin state
//! machine is needed once wired. Blank messages normalize to absent.
//!
//! Events (internally tagged `type`, camelCase):
//! `setBanner{message}`, `clearBanner`, `setImageSkipNotice{message}`,
//! `clearImageSkipNotice`, `setRetrySkipNotice{message}`, `clearRetrySkipNotice`,
//! `setModelHint{message}`, `clearModelHint`, `clearTransient` (banner +
//! image/retry notices; used when switching conversations), `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatNoticesState {
    pub banner: Option<String>,
    pub image_skip_notice: Option<String>,
    pub retry_skip_notice: Option<String>,
    pub model_hint: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatNoticeEvent {
    SetBanner { message: String },
    ClearBanner,
    SetImageSkipNotice { message: String },
    ClearImageSkipNotice,
    SetRetrySkipNotice { message: String },
    ClearRetrySkipNotice,
    SetModelHint { message: String },
    ClearModelHint,
    ClearTransient,
    Reset,
    Close,
}

fn clean(value: String) -> Option<String> {
    let trimmed = value.trim();
    if trimmed.is_empty() { None } else { Some(value) }
}

impl ChatNoticesState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        state.banner = state.banner.and_then(clean);
        state.image_skip_notice = state.image_skip_notice.and_then(clean);
        state.retry_skip_notice = state.retry_skip_notice.and_then(clean);
        state.model_hint = state.model_hint.and_then(clean);
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatNoticeEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatNoticeEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatNoticeEvent::SetBanner { message } => next.banner = clean(message.clone()),
            ChatNoticeEvent::ClearBanner => next.banner = None,
            ChatNoticeEvent::SetImageSkipNotice { message } => {
                next.image_skip_notice = clean(message.clone())
            }
            ChatNoticeEvent::ClearImageSkipNotice => next.image_skip_notice = None,
            ChatNoticeEvent::SetRetrySkipNotice { message } => {
                next.retry_skip_notice = clean(message.clone())
            }
            ChatNoticeEvent::ClearRetrySkipNotice => next.retry_skip_notice = None,
            ChatNoticeEvent::SetModelHint { message } => next.model_hint = clean(message.clone()),
            ChatNoticeEvent::ClearModelHint => next.model_hint = None,
            // Conversation switch/new conversation clears the transient notices
            // but keeps an already-fetched model hint.
            ChatNoticeEvent::ClearTransient => {
                next.banner = None;
                next.image_skip_notice = None;
                next.retry_skip_notice = None;
            }
            ChatNoticeEvent::Reset | ChatNoticeEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatNoticeEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatNoticesState::default().to_json().unwrap(),
            r#"{"banner":null,"imageSkipNotice":null,"retrySkipNotice":null,"modelHint":null}"#
        );
    }

    #[test]
    fn blank_messages_clear_and_set_is_trimmed_only_for_blank_check() {
        let state = ChatNoticesState::default();
        let set = state.apply(&event(r#"{"type":"setBanner","message":"  网络失败  "}"#));
        assert_eq!(set.banner.as_deref(), Some("  网络失败  "));
        let cleared = set.apply(&event(r#"{"type":"setBanner","message":"   "}"#));
        assert_eq!(cleared.banner, None);
    }

    #[test]
    fn transient_clear_keeps_model_hint_and_clears_notices() {
        let mut state = ChatNoticesState::default();
        state.banner = Some("banner".into());
        state.image_skip_notice = Some("image".into());
        state.retry_skip_notice = Some("retry".into());
        state.model_hint = Some("hint".into());
        let next = state.apply(&event(r#"{"type":"clearTransient"}"#));
        assert_eq!(next.banner, None);
        assert_eq!(next.image_skip_notice, None);
        assert_eq!(next.retry_skip_notice, None);
        assert_eq!(next.model_hint.as_deref(), Some("hint"));
    }

    #[test]
    fn restore_cleans_blanks_and_ignores_unknown_fields() {
        let restored = ChatNoticesState::restore(
            r#"{"banner":"  ","imageSkipNotice":"x","retrySkipNotice":null,"modelHint":" ","extra":1}"#,
        )
        .unwrap();
        assert_eq!(restored.banner, None);
        assert_eq!(restored.image_skip_notice.as_deref(), Some("x"));
        assert_eq!(restored.model_hint, None);
        assert_eq!(ChatNoticesState::restore("").unwrap(), ChatNoticesState::default());
        assert!(ChatNoticesState::restore("[]").is_err());
    }
}
