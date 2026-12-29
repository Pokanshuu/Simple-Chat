//! Rust-owned root message list for `ChatViewModel` (Round 178).
//!
//! The conversation's visible path was previously a Compose
//! `SnapshotStateList<UiMessage>` in ChatViewModel. Rust now owns that root
//! list: Kotlin sends intents (`replaceAll` / `append` / `replace` / `clear`)
//! with the complete message wire object; Rust stores the typed message,
//! returns an accepted revision/index, and can reproduce the full snapshot.
//!
//! The Compose list is a read-only observation mirror; every write goes
//! through this handle. Business rules that transform message content
//! (streaming assembly, editing, retry, etc.) still live in the Kotlin
//! orchestration for now; this module owns list membership/ordering and the
//! canonical contents of every visible message.

use chat_runtime::message_editing::ReplyBlockData;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MessageRoleData {
    #[default]
    User,
    Assistant,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MessageStatusData {
    #[default]
    Done,
    Streaming,
    Stopped,
    Error,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum AttachmentKindData {
    #[default]
    Image,
    Text,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct AttachmentData {
    pub kind: AttachmentKindData,
    pub name: String,
    pub mime: String,
    pub data: String,
    pub width: i32,
    pub height: i32,
    pub path: Option<String>,
    pub file_id: Option<String>,
    pub file_endpoint: Option<String>,
    pub file_account: Option<String>,
    pub original_text_chars: i32,
    pub original_bytes: i64,
    pub remote_image: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ImageRequestData {
    pub prompt: String,
    pub model_id: String,
    pub adapter: String,
    pub independent: bool,
    pub size: Option<String>,
    pub aspect_ratio: Option<String>,
    pub gemini_image_size: Option<String>,
    pub uses_references: bool,
    pub reference_message_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct UiMessageData {
    pub id: String,
    pub role: MessageRoleData,
    pub content: String,
    pub attachments: Vec<AttachmentData>,
    pub reasoning: Option<String>,
    pub reasoning_seconds: Option<i64>,
    pub reasoning_done: bool,
    pub status: MessageStatusData,
    pub error_message: Option<String>,
    pub model: Option<String>,
    pub parent_id: String,
    pub variant_index: i32,
    pub variant_count: i32,
    pub deleted_navigation: bool,
    pub ttft_ms: Option<i64>,
    pub tps: Option<f32>,
    pub timeline: Vec<ReplyBlockData>,
    pub stop_reason: Option<String>,
    pub tokens_in: Option<i32>,
    pub tokens_out: Option<i32>,
    pub cache_hit_tokens: Option<i32>,
    pub image_generation: bool,
    pub image_request: Option<ImageRequestData>,
    pub created_at: i64,
}

impl Default for UiMessageData {
    fn default() -> Self {
        Self {
            id: String::new(),
            role: MessageRoleData::User,
            content: String::new(),
            attachments: Vec::new(),
            reasoning: None,
            reasoning_seconds: None,
            reasoning_done: false,
            status: MessageStatusData::Done,
            error_message: None,
            model: None,
            parent_id: String::new(),
            variant_index: 0,
            variant_count: 1,
            deleted_navigation: false,
            ttft_ms: None,
            tps: None,
            timeline: Vec::new(),
            stop_reason: None,
            tokens_in: None,
            tokens_out: None,
            cache_hit_tokens: None,
            image_generation: false,
            image_request: None,
            created_at: 0,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatMessagesState {
    pub messages: Vec<UiMessageData>,
    pub revision: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatMessagesAck {
    pub revision: u64,
    pub index: Option<usize>,
    pub count: usize,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatMessagesEvent {
    ReplaceAll { messages: Vec<UiMessageData> },
    Append { message: UiMessageData },
    Replace { id: String, message: UiMessageData },
    Clear,
    Reset,
    Close,
}

impl ChatMessagesState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value(serde_json::Value::Object(object))
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<(Self, ChatMessagesAck), serde_json::Error> {
        let event: ChatMessagesEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatMessagesEvent) -> (Self, ChatMessagesAck) {
        let mut next = self.clone();
        let mut index = None;
        match event {
            ChatMessagesEvent::ReplaceAll { messages } => {
                next.messages = messages.clone();
                next.revision = next.revision.saturating_add(1);
            }
            ChatMessagesEvent::Append { message } => {
                index = Some(next.messages.len());
                next.messages.push(message.clone());
                next.revision = next.revision.saturating_add(1);
            }
            ChatMessagesEvent::Replace { id, message } => {
                let found = next.messages.iter().rposition(|item| item.id == *id);
                if let Some(position) = found {
                    next.messages[position] = message.clone();
                    next.revision = next.revision.saturating_add(1);
                    index = Some(position);
                }
            }
            ChatMessagesEvent::Clear => {
                next.messages.clear();
                next.revision = next.revision.saturating_add(1);
            }
            ChatMessagesEvent::Reset | ChatMessagesEvent::Close => {
                next = Self::default();
            }
        }
        let ack = ChatMessagesAck {
            revision: next.revision,
            index,
            count: next.messages.len(),
        };
        (next, ack)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn message(id: &str, content: &str) -> UiMessageData {
        UiMessageData {
            id: id.into(),
            content: content.into(),
            ..UiMessageData::default()
        }
    }

    fn event(value: serde_json::Value) -> ChatMessagesEvent {
        serde_json::from_value(value).unwrap()
    }

    #[test]
    fn list_intents_track_revision_index_and_last_duplicate() {
        let (state, ack) = ChatMessagesState::default().apply(&event(json!({
            "type":"replaceAll",
            "messages":[
                {"id":"m1","role":"USER","content":"a"},
                {"id":"m2","role":"ASSISTANT","content":"b"}
            ]
        })));
        assert_eq!(state.revision, 1);
        assert_eq!(ack.count, 2);
        assert_eq!(ack.index, None);

        let (state, ack) = state.apply(&event(json!({
            "type":"append","message":{"id":"m3","role":"ASSISTANT","content":"c"}
        })));
        assert_eq!(ack.index, Some(2));
        assert_eq!(state.messages.len(), 3);
        assert_eq!(state.messages[2].variant_count, 1);

        let (state, ack) = state.apply(&event(json!({
            "type":"replace","id":"m2","message":{"id":"m2","role":"ASSISTANT","content":"b2"}
        })));
        assert_eq!(ack.index, Some(1));
        assert_eq!(state.messages[1].content, "b2");
        assert_eq!(state.revision, 3);

        let (after_missing, ack) = state.apply(&event(json!({
            "type":"replace","id":"missing","message":{"id":"missing","role":"USER","content":"x"}
        })));
        assert_eq!(ack.index, None);
        assert_eq!(after_missing.revision, state.revision);
        assert_eq!(after_missing.messages, state.messages);

        let (cleared, ack) = state.apply(&event(json!({"type":"clear"})));
        assert!(cleared.messages.is_empty());
        assert_eq!(ack.revision, 4);
        assert_eq!(
            cleared.apply(&event(json!({"type":"reset"}))),
            (
                ChatMessagesState::default(),
                ChatMessagesAck {
                    revision: 0,
                    index: None,
                    count: 0
                }
            )
        );
    }

    #[test]
    fn full_message_wire_round_trips_and_snapshot_restores() {
        let (state, _) = ChatMessagesState::default().apply(&event(json!({
            "type":"replaceAll",
            "messages":[{
                "id":"m1","role":"ASSISTANT","content":"你好",
                "attachments":[{"kind":"IMAGE","name":"p.png","mime":"image/png","data":"","path":"p.png","fileId":"f1","fileEndpoint":"https://api.example","fileAccount":"acct","originalTextChars":12,"originalBytes":34,"remoteImage":true,"width":10,"height":20}],
                "reasoning":"想","reasoningSeconds":2,"reasoningDone":true,"status":"STREAMING",
                "errorMessage":null,"model":"deepseek-flash","parentId":"u1","variantIndex":1,
                "variantCount":2,"deletedNavigation":false,"ttftMs":12,"tps":3.5,
                "timeline":[{"type":"text","text":"hi","citations":[{"url":"https://e","title":"E","citedText":"hi"}]}],
                "stopReason":"end_turn","tokensIn":5,"tokensOut":6,"cacheHitTokens":1,
                "imageGeneration":true,
                "imageRequest":{"prompt":"cat","modelId":"img","adapter":"GEMINI","independent":true,"size":"1024x1024","aspectRatio":"1:1","geminiImageSize":"1K","usesReferences":true,"referenceMessageId":"m0"},
                "createdAt":99,"futureField":true
            },{
                "id":"m2","role":"USER","content":"next"
            }]
        })));
        let snapshot = state.to_json().unwrap();
        assert!(snapshot.contains(r#""fileId":"f1""#));
        assert!(snapshot.contains(r#""timeline":[{"type":"text""#));
        let restored = ChatMessagesState::restore(&snapshot).unwrap();
        assert_eq!(restored, state);
        let first = &restored.messages[0];
        assert_eq!(
            first.attachments[0].file_endpoint.as_deref(),
            Some("https://api.example")
        );
        assert_eq!(
            first
                .image_request
                .as_ref()
                .unwrap()
                .reference_message_id
                .as_deref(),
            Some("m0")
        );
        assert_eq!(first.timeline.len(), 1);
        assert_eq!(first.variant_count, 2);
        assert_eq!(restored.messages[1].variant_count, 1);
    }

    #[test]
    fn bad_events_and_empty_restore_are_handled() {
        assert_eq!(
            ChatMessagesState::restore("  ").unwrap(),
            ChatMessagesState::default()
        );
        assert!(ChatMessagesState::restore("[]").is_err());
        assert!(ChatMessagesState::default()
            .apply_json(r#"{"type":"nope"}"#)
            .is_err());
        assert!(ChatMessagesState::default()
            .apply_json(r#"{"type":"append"}"#)
            .is_err());
        let (state, ack) = ChatMessagesState::default()
            .apply_json(r#"{"type":"append","message":{"id":"m1","role":"USER","content":"x"}}"#)
            .unwrap();
        assert_eq!(ack.index, Some(0));
        assert_eq!(state.messages.len(), 1);
    }
}
