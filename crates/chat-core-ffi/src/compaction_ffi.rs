//! Compaction plan + stateful `CompactionBatch` UniFFI exports.
//! Split from `p13_content.rs`; rules live in `chat_runtime::p13_content::{compaction_plan, compaction_batch}`.

use std::sync::{Arc, Mutex, MutexGuard};

use chat_runtime::p13_content::{compaction_batch, compaction_plan};

// ---------------------------------------------------------------------------
// Compaction plan + batch session
// ---------------------------------------------------------------------------

/// The old `compactionPlan(requestJson)`: `candidates`, `cutIndex`,
/// `summaryReduced`, `classify`, `fittingPrefix` or `messageSegments`.
/// Invalid requests / unknown ops return `None`.
#[uniffi::export]
pub fn compaction_plan(request_json: String) -> Option<String> {
    compaction_plan::plan(&request_json)
}

/// Compaction-batch session state. Replaces `compactionBatchNew/Call/Free`;
/// the generated binding owns the Rust object, and [`CompactionBatch::free`]
/// releases the session state on the old `close()` path.
#[derive(uniffi::Object)]
pub struct CompactionBatch {
    inner: Mutex<Option<compaction_batch::Session>>,
}

impl CompactionBatch {
    fn lock(&self) -> MutexGuard<'_, Option<compaction_batch::Session>> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

#[uniffi::export]
impl CompactionBatch {
    /// The old `compactionBatchCall(handle, requestJson)`: apply one JSON op
    /// (`snapshot`, `beginLevel`, `nextRequest`, `accept`, `pushSegment`,
    /// `finishChunks`, `fail`, `finishLevel`). Returns `None` for invalid JSON,
    /// an unknown op or an already-freed session.
    pub fn call(&self, request_json: String) -> Option<String> {
        self.lock().as_mut()?.apply_json(&request_json)
    }

    /// The old `compactionBatchFree(handle)` with its bool result: release the
    /// session state. Returns whether a live session was released; calls after
    /// `free` return `None`.
    pub fn free(&self) -> bool {
        self.lock().take().is_some()
    }
}

/// The old `compactionBatchNew(requestJson)`: create a batch session from the
/// checkpoint/context-window/system/budget JSON. Invalid input (including
/// non-positive windows, missing chunk sizes or a negative offset) returns
/// `None`, which was the old handle `0`.
#[uniffi::export]
pub fn compaction_batch_new(request_json: String) -> Option<Arc<CompactionBatch>> {
    compaction_batch::Session::new(&request_json).map(|session| {
        Arc::new(CompactionBatch {
            inner: Mutex::new(Some(session)),
        })
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

        fn json_value(raw: &str) -> Value {
            serde_json::from_str(raw).expect("valid JSON")
        }
    

    #[test]
    fn compaction_batch_object_runs_ops_and_releases_like_a_handle() {
        assert!(compaction_batch_new("not json".to_string()).is_none());
        assert!(compaction_batch_new(r#"{"contextWindow":0}"#.to_string()).is_none());
        let input = json!({
            "contextWindow": 8192,
            "system": "system",
            "harnessBudget": false,
            "maxChunkChars": 1000,
            "maxSummaryChars": 500,
            "checkpoint": {"chunkChars": 1000, "requestWindow": 8192}
        })
        .to_string();
        let session = compaction_batch_new(input.clone()).expect("batch session");
        let other = compaction_batch_new(input).expect("second batch session");

        // Independent instances own independent state.
        let snapshot = json_value(&session.call(r#"{"op":"snapshot"}"#.to_string()).unwrap());
        assert_eq!(snapshot["chunkChars"], 1000);
        assert_eq!(snapshot["offset"], 0);
        assert_eq!(
            json_value(&other.call(r#"{"op":"snapshot"}"#.to_string()).unwrap())["offset"],
            0
        );

        // Full single-request flow through the object methods.
        assert_eq!(
            json_value(&session.call(r#"{"op":"beginLevel","totalChars":10}"#.to_string()).unwrap())
                ["bufferSize"],
            1000
        );
        let next = json_value(
            &session
                .call(r#"{"op":"nextRequest","pending":"hello"}"#.to_string())
                .unwrap(),
        );
        assert_eq!(next["end"], 5);
        let accepted = json_value(
            &session
                .call(r#"{"op":"accept","summary":"small"}"#.to_string())
                .unwrap(),
        );
        assert_eq!(accepted["action"], "accepted");
        assert_eq!(accepted["checkpoint"]["offset"], 5);
        let finished = json_value(
            &session
                .call(r#"{"op":"finishLevel"}"#.to_string())
                .unwrap(),
        );
        assert_eq!(finished["action"], "return");
        assert_eq!(finished["text"], "small");

        // Invalid offset / unknown ops / malformed JSON are rejected as None.
        assert_eq!(
            json_value(&session.call(r#"{"op":"beginLevel","totalChars":-1}"#.to_string()).unwrap())
                ["error"],
            "invalidOffset"
        );
        assert_eq!(session.call(r#"{"op":"nope"}"#.to_string()), None);
        assert_eq!(session.call("not json".to_string()), None);

        // free() releases the state once; later calls behave like old unknown handles.
        assert!(session.free());
        assert!(!session.free());
        assert_eq!(session.call(r#"{"op":"snapshot"}"#.to_string()), None);
        // The other session is unaffected by the first one's free.
        assert_eq!(
            json_value(&other.call(r#"{"op":"snapshot"}"#.to_string()).unwrap())["chunkChars"],
            1000
        );
    }

}
