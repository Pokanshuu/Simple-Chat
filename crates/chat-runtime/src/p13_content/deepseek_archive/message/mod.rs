//! Streaming second pass: parse one message at a time, build the ordered
//! timeline + citations and emit a `BackupMessage`-shaped draft (P0-3).
//!
//! Split by concern so each file stays small:
//! - `model`: draft/model types, timeline blocks, citations and serialization;
//! - `state`: the event-driven schema state machine (frames/captures/scalars);
//! - `sink`: the `json::Sink` string/token callbacks;
//! - `draft`: fragment/message finalization (timeline/citations → draft JSON).

mod draft;
mod model;
mod sink;
mod state;

use super::json::Feed;
use model::ReaderPlan;
use state::MessageSink;

#[derive(Debug)]
pub enum MessageError {
    Parse(String),
    ShareUnavailable,
}

impl std::fmt::Display for MessageError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Parse(message) => formatter.write_str(message),
            Self::ShareUnavailable => formatter.write_str("DeepSeek share is unavailable"),
        }
    }
}

pub struct MessageReader {
    feed: Feed,
    sink: MessageSink,
}

impl MessageReader {
    /// `mode` is `"EXPORT"` or `"SHARE"`. `plan_json` is the plan output from
    /// [`super::plan::plan_session_json`] / the nested `plan` of the share
    /// preview. `session_id` is the raw id (e.g. `"s1"` or `"share-abc"`).
    pub fn new(mode: &str, plan_json: &str, session_id: &str) -> Result<Self, String> {
        let mode_share = match mode {
            "EXPORT" => false,
            "SHARE" => true,
            other => return Err(format!("unknown DeepSeek reader mode: {other}")),
        };
        let plan: ReaderPlan =
            serde_json::from_str(plan_json).map_err(|error| format!("bad plan: {error}"))?;
        Ok(Self {
            feed: Feed::new(),
            sink: MessageSink::new(mode_share, plan, session_id),
        })
    }

    /// Feed one chunk; returns a JSON array of drafts completed by this chunk.
    pub fn feed(&mut self, chunk: &str) -> Result<String, MessageError> {
        if self.sink.unavailable {
            return Err(MessageError::ShareUnavailable);
        }
        if let Err(error) = self.feed.feed(chunk, &mut self.sink) {
            return if self.sink.unavailable {
                Err(MessageError::ShareUnavailable)
            } else {
                Err(MessageError::Parse(error))
            };
        }
        if self.sink.unavailable {
            return Err(MessageError::ShareUnavailable);
        }
        self.sink.take_batch()
    }

    /// Validate the end of the document. Messages are emitted by `feed` as
    /// soon as their closing brace arrives, so this only checks structure.
    pub fn finish(&mut self) -> Result<(), MessageError> {
        if self.sink.unavailable {
            return Err(MessageError::ShareUnavailable);
        }
        if let Err(error) = self.feed.finish(&mut self.sink) {
            return Err(MessageError::Parse(error));
        }
        if !self.sink.root_seen {
            return Err(MessageError::Parse(
                "DeepSeek JSON must be an object".into(),
            ));
        }
        self.sink.finished = true;
        Ok(())
    }

    /// Flush any drafts (normally empty; kept for API symmetry).
    pub fn take_batch(&mut self) -> Result<String, MessageError> {
        self.sink.take_batch()
    }
}
