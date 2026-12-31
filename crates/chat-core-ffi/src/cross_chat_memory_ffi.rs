//! Stateful cross-chat-memory search session UniFFI exports.
//! Split from `p13_content.rs`; rules live in `chat_runtime::p13_content::cross_chat_memory`.

use std::sync::{Arc, Mutex, MutexGuard};

use chat_runtime::p13_content::cross_chat_memory as cross_chat_memory_rules;

// ---------------------------------------------------------------------------
// Cross-chat memory session + tokenizer plan
// ---------------------------------------------------------------------------

/// Cross-chat-memory session state. Replaces `crossChatMemoryNew/Call/Free`;
/// the generated binding owns the Rust object, and [`CrossChatMemory::free`]
/// releases the session state on the old `close()` path.
#[derive(uniffi::Object)]
pub struct CrossChatMemory {
    inner: Mutex<Option<cross_chat_memory_rules::Session>>,
}

impl CrossChatMemory {
    fn lock(&self) -> MutexGuard<'_, Option<cross_chat_memory_rules::Session>> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

#[uniffi::export]
impl CrossChatMemory {
    /// The old `crossChatMemoryCall(handle, requestJson)`: apply one JSON op
    /// (`plan`, `add`, `finish`). Returns `None` for invalid JSON, an unknown
    /// op, a session that has not passed `plan`, or an already-freed session.
    pub fn call(&self, request_json: String) -> Option<String> {
        self.lock().as_mut()?.apply_json(&request_json)
    }

    /// The old `crossChatMemoryFree(handle)` with its bool result: release the
    /// session state. Returns whether a live session was released; calls after
    /// `free` return `None`.
    pub fn free(&self) -> bool {
        self.lock().take().is_some()
    }
}

/// The old `crossChatMemoryNew(requestJson)`: create a retrieval session from
/// `{"query": ..., "limit": ...}`. Invalid JSON returns `None` (the old
/// handle `0`); missing fields default to an empty query and limit `0`, which
/// the old parser also accepted.
#[uniffi::export]
pub fn cross_chat_memory_new(request_json: String) -> Option<Arc<CrossChatMemory>> {
    cross_chat_memory_rules::Session::new(&request_json).map(|session| {
        Arc::new(CrossChatMemory {
            inner: Mutex::new(Some(session)),
        })
    })
}

/// The old `crossChatMemoryPlan(requestJson)`: the stateless request tokenizer
/// (`{"op":"tokenize","text":...,"filter":[...]}`); returns `{"tokens":[...]}`
/// or `None` for an invalid op / missing `text` / malformed JSON.
#[uniffi::export]
pub fn cross_chat_memory_plan(request_json: String) -> Option<String> {
    cross_chat_memory_rules::plan(&request_json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

        fn json_value(raw: &str) -> Value {
            serde_json::from_str(raw).expect("valid JSON")
        }
    

    #[test]
    fn cross_chat_memory_object_runs_ops_and_releases_like_a_handle() {
        assert!(cross_chat_memory_new("not json".to_string()).is_none());

        // Stateless tokenizer plan.
        let tokens = json_value(
            &cross_chat_memory_plan(
                json!({"op": "tokenize", "text": "我们之前聊过什么 hello world"}).to_string(),
            )
            .unwrap(),
        );
        let tokens: Vec<&str> = tokens["tokens"]
            .as_array()
            .unwrap()
            .iter()
            .map(|token| token.as_str().unwrap())
            .collect();
        assert!(tokens.contains(&"聊过"));
        assert!(tokens.contains(&"hello"));
        assert!(!tokens.contains(&"我们"));
        assert!(!tokens.contains(&"什么"));
        assert_eq!(
            json_value(
                &cross_chat_memory_plan(
                    json!({"op": "tokenize", "text": "hello world", "filter": ["hello"]})
                        .to_string(),
                )
                .unwrap()
            )["tokens"],
            json!(["hello"])
        );
        assert_eq!(cross_chat_memory_plan(r#"{"op":"nope"}"#.to_string()), None);
        assert_eq!(cross_chat_memory_plan("not json".to_string()), None);

        // Short query defers early.
        let short = cross_chat_memory_new(json!({"query": "你好", "limit": 4}).to_string())
            .expect("short session");
        let plan = json_value(&short.call(r#"{"op":"plan"}"#.to_string()).unwrap());
        assert_eq!(plan["early"], true);
        assert_eq!(plan["result"]["reason"], "short-query");
        // add before an accepted plan is rejected (the old session returned 0/null).
        assert_eq!(short.call(r#"{"op":"add","id":"x","messages":[]}"#.to_string()), None);
        assert!(short.free());
        assert_eq!(short.call(r#"{"op":"plan"}"#.to_string()), None);

        // Indexed retrieval flow: plan -> add -> finish.
        let session = cross_chat_memory_new(
            json!({"query": "还记得我们聊过的 hello 吗", "limit": 4}).to_string(),
        )
        .expect("memory session");
        assert_eq!(
            json_value(&session.call(r#"{"op":"plan"}"#.to_string()).unwrap())["early"],
            false
        );
        let added = json_value(
            &session
                .call(
                    json!({
                        "op": "add",
                        "id": "a",
                        "title": "问候回应",
                        "updatedAt": 1_700_000_000_000i64,
                        "timeLabel": "2023/11/15 06:13",
                        "messages": [
                            {"role": "user", "content": "hello"},
                            {"role": "assistant", "content": "你好！有什么可以帮你的吗？"}
                        ]
                    })
                    .to_string(),
                )
                .unwrap(),
        );
        assert_eq!(added["ok"], true);
        let result = json_value(
            &session
                .call(
                    json!({
                        "op": "finish",
                        "candidateCount": 1,
                        "budgetHit": false,
                        "nowMillis": 1_700_000_000_000i64
                    })
                    .to_string(),
                )
                .unwrap(),
        );
        let text = result["text"].as_str().unwrap();
        assert!(text.contains("对话《问候回应》"));
        assert!(text.contains("hello"));
        assert_eq!(result["picked"], 1);
        assert_eq!(result["fallback"], false);
        assert_eq!(result["reason"], "ok");
        // Unknown op / malformed JSON on a live object are None.
        assert_eq!(session.call(r#"{"op":"nope"}"#.to_string()), None);
        assert_eq!(session.call("not json".to_string()), None);
        assert!(session.free());
        assert!(!session.free());
    }

}
