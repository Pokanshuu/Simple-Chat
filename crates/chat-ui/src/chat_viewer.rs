//! Chat image viewer / pending-attachment crop target state (the 22nd stateful UI registry).
//!
//! `ChatScreen` kept three Compose fields for the image viewer and crop flow:
//!
//! - `viewingImage: Triple<List<Attachment>, Attachment, Int>?` — dialog's
//!   image list, selected image and start index;
//! - `viewingPending: Boolean` — viewer opened from the composer's pending
//!   attachments, enabling crop;
//! - `cropping: Pair<Attachment, Bitmap>?` — pending attachment being cropped
//!   plus its decoded bitmap.
//!
//! The image list / selected image / bitmap are assets owned by Compose. Rust
//! owns only the target:
//! - `viewer = Message { messageId, imageOrdinal }` — which image of which
//!   message (ordinal among that message's image attachments; Compose derives
//!   the full image list across `vm.messages` from live content);
//! - `viewer = Pending { imageIndex, allowCrop }` — which image of the
//!   composer's current pending/reference attachment list; `allowCrop` is true
//!   when opened from regular pending attachments (false in image-reference
//!   mode);
//! - `cropIndex` — index into the pending image list whose bitmap is being
//!   decoded/cropped (viewer is cleared when crop begins).
//!
//! Events (camelCase, internally tagged `type`):
//! - `openMessage { messageId, imageOrdinal }` — blank id ignored; replaces
//!   the viewer and clears any crop target.
//! - `openPending { imageIndex, allowCrop? }` — replaces the viewer, clears
//!   crop target (`allowCrop` defaults false).
//! - `dismissViewer` — clear the viewer.
//! - `beginCrop` — only when the current viewer is a croppable Pending target:
//!   move its index to `cropIndex` and clear the viewer; otherwise unchanged.
//! - `finishCrop` — clear `cropIndex` (confirm/dismiss/decode failure).
//! - `reset` / `close` — clear viewer and crop target; idempotent, `close`
//!   keeps the handle usable.
//!
//! Default wire: `{"viewer":null,"cropIndex":null}`. A target always carries
//! all fields:
//! `{"source":"message","messageId":"m1","imageOrdinal":0,"imageIndex":null,"allowCrop":false}`
//! or `{"source":"pending","messageId":null,"imageOrdinal":null,"imageIndex":1,"allowCrop":true}`.
//! Restore drops invalid targets (blank message id / missing ordinal or index,
//! unknown source), clears irrelevant fields, resolves viewer-vs-crop conflicts
//! in favour of the viewer, ignores unknown fields, treats blank input as
//! defaults and rejects wrong types/non-object JSON.
//! Invariants: Message target has non-blank id + ordinal + no index/allowCrop;
//! Pending target has index + no message id/ordinal; crop target implies no
//! active viewer.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum ViewerSource {
    Message,
    Pending,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ViewerTarget {
    pub source: ViewerSource,
    #[serde(default, rename = "messageId")]
    pub message_id: Option<String>,
    #[serde(default, rename = "imageOrdinal")]
    pub image_ordinal: Option<u32>,
    #[serde(default, rename = "imageIndex")]
    pub image_index: Option<u32>,
    #[serde(default, rename = "allowCrop")]
    pub allow_crop: bool,
}

impl ViewerTarget {
    fn normalized(self) -> Option<Self> {
        match self.source {
            ViewerSource::Message => {
                let id = self.message_id.filter(|id| !id.trim().is_empty())?;
                let ordinal = self.image_ordinal?;
                Some(Self {
                    source: ViewerSource::Message,
                    message_id: Some(id),
                    image_ordinal: Some(ordinal),
                    image_index: None,
                    allow_crop: false,
                })
            }
            ViewerSource::Pending => {
                let index = self.image_index?;
                Some(Self {
                    source: ViewerSource::Pending,
                    message_id: None,
                    image_ordinal: None,
                    image_index: Some(index),
                    allow_crop: self.allow_crop,
                })
            }
        }
    }

    fn valid(&self) -> bool {
        match self.source {
            ViewerSource::Message => {
                self.message_id.as_ref().is_some_and(|id| !id.trim().is_empty())
                    && self.image_ordinal.is_some()
                    && self.image_index.is_none()
                    && !self.allow_crop
            }
            ViewerSource::Pending => {
                self.image_index.is_some() && self.message_id.is_none() && self.image_ordinal.is_none()
            }
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatViewerState {
    pub viewer: Option<ViewerTarget>,
    #[serde(rename = "cropIndex")]
    pub crop_index: Option<u32>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatViewerEvent {
    OpenMessage {
        #[serde(default, rename = "messageId")]
        message_id: String,
        #[serde(rename = "imageOrdinal")]
        image_ordinal: u32,
    },
    OpenPending {
        #[serde(rename = "imageIndex")]
        image_index: u32,
        #[serde(default, rename = "allowCrop")]
        allow_crop: bool,
    },
    DismissViewer,
    BeginCrop,
    FinishCrop,
    Reset,
    Close,
}

impl ChatViewerState {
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

    pub fn apply(&self, event: &ChatViewerEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ChatViewerEvent::OpenMessage { message_id, image_ordinal } => {
                if !message_id.trim().is_empty() {
                    next.viewer = Some(ViewerTarget {
                        source: ViewerSource::Message,
                        message_id: Some(message_id.clone()),
                        image_ordinal: Some(*image_ordinal),
                        image_index: None,
                        allow_crop: false,
                    });
                    next.crop_index = None;
                }
            }
            ChatViewerEvent::OpenPending { image_index, allow_crop } => {
                next.viewer = Some(ViewerTarget {
                    source: ViewerSource::Pending,
                    message_id: None,
                    image_ordinal: None,
                    image_index: Some(*image_index),
                    allow_crop: *allow_crop,
                });
                next.crop_index = None;
            }
            ChatViewerEvent::DismissViewer => next.viewer = None,
            ChatViewerEvent::BeginCrop => {
                if let Some(target) = next.viewer.clone() {
                    if target.source == ViewerSource::Pending && target.allow_crop {
                        if let Some(index) = target.image_index {
                            next.crop_index = Some(index);
                            next.viewer = None;
                        }
                    }
                }
            }
            ChatViewerEvent::FinishCrop => next.crop_index = None,
            ChatViewerEvent::Reset | ChatViewerEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatViewerEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.viewer = self.viewer.and_then(ViewerTarget::normalized);
        // Viewer takes precedence over a stale crop index.
        if self.viewer.is_some() {
            self.crop_index = None;
        }
        self
    }

    pub fn invariants_hold(&self) -> bool {
        self.viewer.as_ref().is_none_or(ViewerTarget::valid)
            && (self.crop_index.is_none() || self.viewer.is_none())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"viewer":null,"cropIndex":null}"#;
    const MESSAGE_JSON: &str = r#"{"viewer":{"source":"message","messageId":"m1","imageOrdinal":2,"imageIndex":null,"allowCrop":false},"cropIndex":null}"#;
    const PENDING_JSON: &str = r#"{"viewer":{"source":"pending","messageId":null,"imageOrdinal":null,"imageIndex":1,"allowCrop":true},"cropIndex":null}"#;

    fn event(value: serde_json::Value) -> ChatViewerEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn apply(state: &ChatViewerState, value: serde_json::Value) -> ChatViewerState {
        state.apply(&event(value))
    }

    #[test]
    fn default_and_target_wire_shapes_round_trip() {
        let state = ChatViewerState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let message = apply(&state, json!({"type":"openMessage","messageId":"m1","imageOrdinal":2}));
        assert_eq!(message.to_json().unwrap(), MESSAGE_JSON);
        let pending = apply(&state, json!({"type":"openPending","imageIndex":1,"allowCrop":true}));
        assert_eq!(pending.to_json().unwrap(), PENDING_JSON);
        // allowCrop defaults false when omitted.
        let no_crop = apply(&state, json!({"type":"openPending","imageIndex":3}));
        assert!(!no_crop.viewer.as_ref().unwrap().allow_crop);
        assert_eq!(no_crop.viewer.as_ref().unwrap().image_index, Some(3));
    }

    #[test]
    fn open_replaces_viewer_and_blank_message_id_is_ignored() {
        let state = ChatViewerState::default();
        let message = apply(&state, json!({"type":"openMessage","messageId":"m1","imageOrdinal":0}));
        assert_eq!(apply(&message, json!({"type":"openMessage","messageId":"  ","imageOrdinal":1})), message);
        let pending = apply(&message, json!({"type":"openPending","imageIndex":2,"allowCrop":true}));
        assert_eq!(pending.viewer.as_ref().unwrap().source, ViewerSource::Pending);
        assert_eq!(pending.viewer.as_ref().unwrap().image_index, Some(2));
        let back = apply(&pending, json!({"type":"openMessage","messageId":"m9","imageOrdinal":1}));
        assert_eq!(back.viewer.as_ref().unwrap().message_id.as_deref(), Some("m9"));
        assert_eq!(back.viewer.as_ref().unwrap().image_ordinal, Some(1));
    }

    #[test]
    fn dismiss_clears_only_viewer_and_close_events_are_idempotent() {
        let pending = apply(&ChatViewerState::default(), json!({"type":"openPending","imageIndex":1,"allowCrop":true}));
        let dismissed = apply(&pending, json!({"type":"dismissViewer"}));
        assert_eq!(dismissed, ChatViewerState::default());
        assert_eq!(apply(&dismissed, json!({"type":"dismissViewer"})), dismissed);
        for kind in ["reset", "close"] {
            assert_eq!(apply(&pending, json!({"type": kind})), ChatViewerState::default());
        }
    }

    #[test]
    fn begin_crop_moves_only_croppable_pending_targets() {
        let state = ChatViewerState::default();
        // Message viewer cannot crop.
        let message = apply(&state, json!({"type":"openMessage","messageId":"m1","imageOrdinal":0}));
        assert_eq!(apply(&message, json!({"type":"beginCrop"})), message);
        // Pending references (allowCrop=false) cannot crop.
        let references = apply(&state, json!({"type":"openPending","imageIndex":2}));
        assert_eq!(apply(&references, json!({"type":"beginCrop"})), references);
        // Plain pending target moves to cropIndex and clears viewer.
        let pending = apply(&state, json!({"type":"openPending","imageIndex":4,"allowCrop":true}));
        let cropping = apply(&pending, json!({"type":"beginCrop"}));
        assert_eq!(cropping.viewer, None);
        assert_eq!(cropping.crop_index, Some(4));
        assert_eq!(cropping.to_json().unwrap(), r#"{"viewer":null,"cropIndex":4}"#);
        // Idempotent beginCrop and finishCrop clearing.
        assert_eq!(apply(&cropping, json!({"type":"beginCrop"})), cropping);
        let finished = apply(&cropping, json!({"type":"finishCrop"}));
        assert_eq!(finished, ChatViewerState::default());
        assert_eq!(apply(&finished, json!({"type":"finishCrop"})), finished);
    }

    #[test]
    fn opening_a_viewer_clears_stale_crop_target() {
        let cropping = apply(
            &apply(&ChatViewerState::default(), json!({"type":"openPending","imageIndex":1,"allowCrop":true})),
            json!({"type":"beginCrop"}),
        );
        let reopened = apply(&cropping, json!({"type":"openPending","imageIndex":2,"allowCrop":false}));
        assert_eq!(reopened.crop_index, None);
        assert_eq!(reopened.viewer.as_ref().unwrap().image_index, Some(2));
        let from_crop = apply(&cropping, json!({"type":"openMessage","messageId":"m2","imageOrdinal":0}));
        assert_eq!(from_crop.crop_index, None);
        assert_eq!(from_crop.viewer.as_ref().unwrap().message_id.as_deref(), Some("m2"));
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&ChatViewerState::default(), json!({"type":"openPending","imageIndex":1,"allowCrop":true}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"openMessage","messageId":"m1"}"#,
            r#"{"type":"openPending","imageIndex":"1"}"#,
            r#"{"type":"openPending","imageIndex":1,"allowCrop":"yes"}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored.
        // Missing messageId defaults to blank, which is a safe no-op.
        assert_eq!(state.apply_json(r#"{"type":"openMessage","imageOrdinal":1}"#).unwrap(), state);
        let next = state.apply_json(r#"{"type":"openMessage","messageId":"m1","imageOrdinal":0,"future":1}"#).unwrap();
        assert_eq!(next.viewer.as_ref().unwrap().message_id.as_deref(), Some("m1"));
        assert_eq!(next.crop_index, None);
    }

    #[test]
    fn restore_normalizes_targets_and_conflicts_and_rejects_bad_shapes() {
        assert_eq!(ChatViewerState::restore("  ").unwrap(), ChatViewerState::default());
        assert_eq!(ChatViewerState::restore("{}").unwrap(), ChatViewerState::default());
        assert!(ChatViewerState::restore("[]").is_err());
        assert!(ChatViewerState::restore("{bad").is_err());
        assert!(ChatViewerState::restore(r#"{"cropIndex":"1"}"#).is_err());
        assert!(ChatViewerState::restore(r#"{"viewer":{"source":"nope"}}"#).is_err());
        assert!(ChatViewerState::restore(r#"{"viewer":{"source":"message","messageId":"m","imageOrdinal":-1}}"#).is_err());

        // Blank message id / missing ordinal -> target dropped.
        assert_eq!(ChatViewerState::restore(MESSAGE_JSON).unwrap().viewer.as_ref().unwrap().message_id.as_deref(), Some("m1"));
        let blank = ChatViewerState::restore(r#"{"viewer":{"source":"message","messageId":"  ","imageOrdinal":0}}"#).unwrap();
        assert_eq!(blank.viewer, None);
        let no_ordinal = ChatViewerState::restore(r#"{"viewer":{"source":"message","messageId":"m1"}}"#).unwrap();
        assert_eq!(no_ordinal.viewer, None);
        let no_index = ChatViewerState::restore(r#"{"viewer":{"source":"pending","allowCrop":true}}"#).unwrap();
        assert_eq!(no_index.viewer, None);
        let no_index_ok = ChatViewerState::restore(r#"{"cropIndex":3}"#).unwrap();
        assert_eq!(no_index_ok.crop_index, Some(3));

        // Irrelevant fields are normalized away; viewer wins over crop.
        let message = ChatViewerState::restore(
            r#"{"viewer":{"source":"message","messageId":"m1","imageOrdinal":1,"imageIndex":9,"allowCrop":true},"cropIndex":4}"#,
        )
        .unwrap();
        assert_eq!(message.viewer.as_ref().unwrap().image_index, None);
        assert!(!message.viewer.as_ref().unwrap().allow_crop);
        assert_eq!(message.crop_index, None);
        assert!(message.invariants_hold());

        let pending = ChatViewerState::restore(
            r#"{"viewer":{"source":"pending","messageId":"x","imageOrdinal":2,"imageIndex":1,"allowCrop":true}}"#,
        )
        .unwrap();
        let p = pending.viewer.as_ref().unwrap();
        assert_eq!(p.message_id, None);
        assert_eq!(p.image_ordinal, None);
        assert_eq!(p.image_index, Some(1));
        assert!(p.allow_crop);
        assert!(pending.invariants_hold());
    }
}
