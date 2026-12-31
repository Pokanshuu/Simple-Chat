//! Anthropic-compatible SSE payload decoding (P0-6).
//!
//! The host (Kotlin/Swift) keeps HTTP, SSE line splitting/framing and the
//! `data:` prefix check. Rust owns the payload semantics formerly implemented
//! by `AnthropicStreamParser`: `message_start` / `message_delta` usage, block
//! start/delta/stop, atomic server tool calls, search/fetch results, citations,
//! image-tool `tool_use` fragments, title, stop reason, stream error frames and
//! the non-2xx error-message extraction.
//!
//! Wire contracts:
//! - [`decode_payload`]: `{"result":"events","events":[...]}`,
//!   `{"result":"done"}` (message_stop / `[DONE]`) or `{"result":"ignore"}`
//!   (empty / ping / malformed JSON / unknown event type). Event kinds are
//!   `block_start`, `text_delta`, `thinking_delta`, `signature_delta`,
//!   `citation_delta`, `block_stop`, `tool_call_delta`, `title`, `stopped`,
//!   `usage`, `error`. `block_start.value.block` is the `ReplyBlock` JSON
//!   (camelCase fields, `type` discriminator) the host decodes with its
//!   existing serializers.
//! - [`error_message`]: non-2xx body → extracted `error.message`, else the
//!   raw body truncated to 300 UTF-16 code units (Kotlin `String.take(300)`).
//!
//! One deliberate asymmetry with the old Kotlin parser: nothing here throws;
//! malformed frames are isolated and later frames survive.

use serde_json::{json, Map, Value};

const MAX_RAW_ERROR_LENGTH: usize = 300;

fn string(value: Option<&Value>) -> Option<String> {
    match value? {
        Value::String(text) => Some(text.clone()),
        _ => None,
    }
}

fn int(value: Option<&Value>) -> Option<i32> {
    match value? {
        Value::Number(number) => number
            .as_i64()
            .and_then(|value| i32::try_from(value).ok()),
        // kotlinx `JsonPrimitive.intOrNull` parses the content of string
        // primitives too (`"2"` -> 2); JSON strings are accepted here as well.
        Value::String(text) => text.parse::<i32>().ok(),
        _ => None,
    }
}

fn object<'a>(value: Option<&'a Value>) -> Option<&'a Map<String, Value>> {
    value?.as_object()
}

fn field_string(value: &Map<String, Value>, key: &str) -> Option<String> {
    string(value.get(key))
}

fn field_int(value: &Map<String, Value>, key: &str) -> Option<i32> {
    int(value.get(key))
}

fn field_object<'a>(value: &'a Map<String, Value>, key: &str) -> Option<&'a Map<String, Value>> {
    object(value.get(key))
}

fn primitive_string(value: &Value) -> Option<String> {
    match value {
        Value::String(text) => Some(text.clone()),
        Value::Number(number) => Some(number.to_string()),
        Value::Bool(flag) => Some(flag.to_string()),
        _ => None,
    }
}

// ---------------------------------------------------------------------------
// ReplyBlock wire (matches the Kotlin `@Serializable sealed interface ReplyBlock`)
// ---------------------------------------------------------------------------

fn citation_json(url: &str, title: Option<&str>, cited_text: &str) -> Value {
    json!({"url": url, "title": title, "citedText": cited_text})
}

#[derive(Debug, Default, PartialEq, Eq)]
struct Citation {
    url: String,
    title: Option<String>,
    cited_text: String,
}

fn read_citation(obj: &Map<String, Value>) -> Option<Citation> {
    if field_string(obj, "type").as_deref() != Some("web_search_result_location") {
        return None;
    }
    let url = field_string(obj, "url")?;
    Some(Citation {
        url,
        title: field_string(obj, "title"),
        cited_text: field_string(obj, "cited_text").unwrap_or_default(),
    })
}

fn citations_json(citations: &[Citation]) -> Value {
    Value::Array(
        citations
            .iter()
            .map(|citation| citation_json(&citation.url, citation.title.as_deref(), &citation.cited_text))
            .collect(),
    )
}

fn read_tool_use(block: &Map<String, Value>) -> Option<Value> {
    let id = field_string(block, "id")?;
    let name = field_string(block, "name")?;
    let kind = field_string(block, "kind")?;
    let input = field_object(block, "input")?;
    let action = field_string(input, "action")?;
    match action.as_str() {
        "search" => {
            let queries: Vec<String> = input
                .get("queries")
                .and_then(Value::as_array)
                .map(|items| items.iter().filter_map(primitive_string).collect())
                .unwrap_or_default();
            Some(json!({
                "type": "tool_use",
                "id": id,
                "name": name,
                "kind": kind,
                "action": action,
                "queries": queries,
                "url": "",
                "pattern": "",
            }))
        }
        "open_page" | "read_link" => Some(json!({
            "type": "tool_use",
            "id": id,
            "name": name,
            "kind": kind,
            "action": action,
            "url": field_string(input, "url").unwrap_or_default(),
            "queries": [],
            "pattern": "",
        })),
        "find_in_page" => Some(json!({
            "type": "tool_use",
            "id": id,
            "name": name,
            "kind": kind,
            "action": action,
            "url": field_string(input, "url").unwrap_or_default(),
            "queries": [],
            "pattern": field_string(input, "pattern").unwrap_or_default(),
        })),
        _ => None,
    }
}

fn read_search_result(block: &Map<String, Value>) -> Option<Value> {
    let tool_use_id = field_string(block, "tool_use_id")?;
    let kind = field_string(block, "kind")?;
    let content = block.get("content")?.as_array()?;
    let mut failed = false;
    let mut results = Vec::new();
    for item in content {
        let Some(obj) = item.as_object() else {
            continue;
        };
        match field_string(obj, "type").as_deref() {
            Some("web_search_tool_result_error") => failed = true,
            Some("web_search_result") => {
                let Some(url) = field_string(obj, "url") else {
                    continue;
                };
                results.push(json!({
                    "url": url,
                    "title": field_string(obj, "title"),
                    "siteName": field_string(obj, "site_name"),
                    "siteIcon": field_string(obj, "site_icon"),
                    "snippet": field_string(obj, "snippet"),
                    "pageAge": field_string(obj, "page_age"),
                    "imageUrl": field_string(obj, "image_url"),
                }));
            }
            _ => {}
        }
    }
    Some(json!({
        "type": "search_result",
        "toolUseId": tool_use_id,
        "kind": kind,
        "results": results,
        "failed": failed,
    }))
}

fn read_fetch_result(block: &Map<String, Value>) -> Option<Value> {
    let tool_use_id = field_string(block, "tool_use_id")?;
    let kind = field_string(block, "kind")?;
    let content = field_object(block, "content")?;
    let signature = field_string(block, "signature").filter(|text| !text.trim().is_empty());
    match field_string(content, "type").as_deref() {
        Some("web_fetch_result") => Some(json!({
            "type": "fetch_result",
            "toolUseId": tool_use_id,
            "kind": kind,
            "url": field_string(content, "url").unwrap_or_default(),
            "title": field_object(content, "content").and_then(|inner| field_string(inner, "title")),
            "publishedAt": field_string(content, "published_at"),
            "signature": signature,
            "failed": false,
        })),
        Some("web_fetch_tool_result_error") => Some(json!({
            "type": "fetch_result",
            "toolUseId": tool_use_id,
            "kind": kind,
            "url": "",
            "title": null,
            "publishedAt": null,
            "signature": signature,
            "failed": true,
        })),
        // Unknown result payload: no readable link and no re-sendable signature.
        _ => None,
    }
}

fn read_block(block: &Map<String, Value>) -> Option<Value> {
    match field_string(block, "type").as_deref() {
        Some("text") => {
            let text = field_string(block, "text")?;
            let citations: Vec<Citation> = block
                .get("citations")
                .and_then(Value::as_array)
                .map(|items| {
                    items
                        .iter()
                        .filter_map(|item| item.as_object().and_then(read_citation))
                        .collect()
                })
                .unwrap_or_default();
            Some(json!({"type": "text", "text": text, "citations": citations_json(&citations)}))
        }
        Some("thinking") => {
            let thinking = field_string(block, "thinking")?;
            Some(json!({
                "type": "thinking",
                "thinking": thinking,
                "signature": field_string(block, "signature"),
            }))
        }
        Some("server_tool_use") => read_tool_use(block),
        Some("web_search_tool_result") => read_search_result(block),
        Some("web_fetch_tool_result") => read_fetch_result(block),
        // Client `tool_use` blocks are not executed or stored unless the image
        // tool is accepted (handled before read_block).
        _ => None,
    }
}

// ---------------------------------------------------------------------------
// Events
// ---------------------------------------------------------------------------

fn usage_event(obj: &Map<String, Value>) -> Option<Value> {
    let input = field_int(obj, "input_tokens");
    let output = field_int(obj, "output_tokens");
    if input.is_none() && output.is_none() {
        return None;
    }
    let cache_read = field_int(obj, "cache_read_input_tokens");
    let prompt_tokens = input.unwrap_or(0)
        + field_int(obj, "cache_creation_input_tokens").unwrap_or(0)
        + cache_read.unwrap_or(0);
    Some(json!({
        "kind": "usage",
        "value": {
            "promptTokens": prompt_tokens,
            "completionTokens": output.unwrap_or(0),
            "cacheHitTokens": cache_read,
        }
    }))
}

fn error_event(message: &str) -> Value {
    json!({"kind": "error", "value": {"message": message}})
}

fn block_start_events(obj: &Map<String, Value>, accept_image_tool: bool) -> Vec<Value> {
    let Some(index) = field_int(obj, "index") else {
        return Vec::new();
    };
    let Some(block) = field_object(obj, "content_block") else {
        return Vec::new();
    };
    if accept_image_tool && field_string(block, "type").as_deref() == Some("tool_use") {
        let input = field_object(block, "input")
            .filter(|input| !input.is_empty())
            .map(|input| Value::Object(input.clone()).to_string());
        return vec![json!({
            "kind": "tool_call_delta",
            "value": {
                "index": index,
                "id": field_string(block, "id"),
                "name": field_string(block, "name"),
                "arguments": input,
            }
        })];
    }
    let Some(parsed) = read_block(block) else {
        return Vec::new();
    };
    vec![json!({
        "kind": "block_start",
        "value": {"index": index, "block": parsed}
    })]
}

fn block_delta_events(obj: &Map<String, Value>, accept_image_tool: bool) -> Vec<Value> {
    let Some(index) = field_int(obj, "index") else {
        return Vec::new();
    };
    let Some(delta) = field_object(obj, "delta") else {
        return Vec::new();
    };
    let event = match field_string(delta, "type").as_deref() {
        Some("text_delta") => field_string(delta, "text").map(|text| {
            json!({"kind": "text_delta", "value": {"index": index, "text": text}})
        }),
        Some("thinking_delta") => field_string(delta, "thinking").map(|text| {
            json!({"kind": "thinking_delta", "value": {"index": index, "text": text}})
        }),
        Some("signature_delta") => field_string(delta, "signature").map(|signature| {
            json!({"kind": "signature_delta", "value": {"index": index, "signature": signature}})
        }),
        Some("citations_delta") => field_object(delta, "citation")
            .and_then(read_citation)
            .map(|citation| {
                json!({
                    "kind": "citation_delta",
                    "value": {
                        "index": index,
                        "citation": citation_json(
                            &citation.url,
                            citation.title.as_deref(),
                            &citation.cited_text,
                        ),
                    }
                })
            }),
        Some("input_json_delta") if accept_image_tool => {
            field_string(delta, "partial_json").map(|partial| {
                json!({
                    "kind": "tool_call_delta",
                    "value": {"index": index, "id": null, "name": null, "arguments": partial}
                })
            })
        }
        _ => None,
    };
    event.into_iter().collect()
}

fn message_start_events(obj: &Map<String, Value>) -> Vec<Value> {
    let usage = field_object(obj, "message")
        .and_then(|message| field_object(message, "usage"))
        .or_else(|| field_object(obj, "usage"));
    usage.and_then(usage_event).into_iter().collect()
}

fn message_delta_events(obj: &Map<String, Value>) -> Vec<Value> {
    let mut events = Vec::new();
    if let Some(delta) = field_object(obj, "delta") {
        if let Some(title) = field_string(delta, "title") {
            let trimmed = title.trim();
            if !trimmed.is_empty() {
                events.push(json!({"kind": "title", "value": trimmed}));
            }
        }
        if let Some(reason) = field_string(delta, "stop_reason") {
            events.push(json!({"kind": "stopped", "value": reason}));
        }
    }
    if let Some(usage) = field_object(obj, "usage").and_then(usage_event) {
        events.push(usage);
    }
    events
}

fn object_error_message(obj: &Map<String, Value>) -> Option<String> {
    field_object(obj, "error")
        .and_then(|error| field_string(error, "message"))
        .filter(|message| !message.trim().is_empty())
}

/// Decode one SSE `data` payload (already stripped of the `data:` prefix).
pub fn decode_payload(data: &str, accept_image_tool: bool) -> String {
    let data = data.trim();
    if data.is_empty() {
        return json!({"result": "ignore"}).to_string();
    }
    if data == "[DONE]" {
        return json!({"result": "done"}).to_string();
    }
    let Ok(Value::Object(obj)) = serde_json::from_str::<Value>(data) else {
        return json!({"result": "ignore"}).to_string();
    };
    if let Some(message) = object_error_message(&obj) {
        return json!({"result": "events", "events": [error_event(&message)]}).to_string();
    }
    let events: Vec<Value> = match field_string(&obj, "type").as_deref() {
        Some("message_stop") => return json!({"result": "done"}).to_string(),
        Some("message_start") => message_start_events(&obj),
        Some("content_block_start") => block_start_events(&obj, accept_image_tool),
        Some("content_block_delta") => block_delta_events(&obj, accept_image_tool),
        Some("content_block_stop") => field_int(&obj, "index")
            .map(|index| vec![json!({"kind": "block_stop", "value": {"index": index}})])
            .unwrap_or_default(),
        Some("message_delta") => message_delta_events(&obj),
        // ping and protocol additions: ignore, never break the rest of the stream.
        _ => return json!({"result": "ignore"}).to_string(),
    };
    json!({"result": "events", "events": events}).to_string()
}

/// Truncate to `limit` UTF-16 code units, matching Kotlin `String.take(limit)`.
fn take_utf16(text: &str, limit: usize) -> String {
    if text.encode_utf16().count() <= limit {
        return text.to_string();
    }
    let mut units = 0usize;
    let mut out = String::new();
    for ch in text.chars() {
        let width = ch.len_utf16();
        if units + width > limit {
            break;
        }
        units += width;
        out.push(ch);
    }
    out
}

/// Extract a readable error message from a non-2xx response body.
///
/// Mirrors the former Kotlin `parseErrorMessage`: blank → `None`; a JSON object
/// with a non-blank `error.message` → that message; anything else → the raw
/// body truncated to 300 UTF-16 code units.
pub fn error_message(raw: &str) -> Option<String> {
    if raw.trim().is_empty() {
        return None;
    }
    if let Ok(Value::Object(obj)) = serde_json::from_str::<Value>(raw) {
        if let Some(message) = object_error_message(&obj) {
            return Some(message);
        }
    }
    Some(take_utf16(raw, MAX_RAW_ERROR_LENGTH))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    fn decode(data: &str, accept_image_tool: bool) -> Value {
        serde_json::from_str(&decode_payload(data, accept_image_tool)).unwrap()
    }

    fn events(data: &str) -> Vec<Value> {
        let value = decode(data, false);
        assert_eq!(value["result"], "events", "expected events for {data}");
        value["events"].as_array().unwrap().clone()
    }

    fn events_for(data: &str, accept_image_tool: bool) -> Vec<Value> {
        let value = decode(data, accept_image_tool);
        assert_eq!(value["result"], "events", "expected events for {data}");
        value["events"].as_array().unwrap().clone()
    }

    #[test]
    fn message_stop_done_and_ignored_frames() {
        assert_eq!(decode(r#"{"type":"message_stop"}"#, false)["result"], "done");
        assert_eq!(decode("[DONE]", false)["result"], "done");
        assert_eq!(decode("event: content_block_delta", false)["result"], "ignore");
        assert_eq!(decode("", false)["result"], "ignore");
        assert_eq!(decode(r#"{"type":"ping"}"#, false)["result"], "ignore");
        assert_eq!(decode("{oops", false)["result"], "ignore");
        assert_eq!(decode("[]", false)["result"], "ignore");
        assert_eq!(decode("null", false)["result"], "ignore");
    }

    #[test]
    fn stream_error_frame_is_reported_under_any_type() {
        assert_eq!(
            events(r#"{"type":"error","error":{"type":"overloaded_error","message":"等待生成超时"}}"#),
            vec![json!({"kind": "error", "value": {"message": "等待生成超时"}})]
        );
        // Error object without a type still wins; blank messages fall through.
        assert_eq!(
            events(r#"{"error":{"message":"boom"}}"#),
            vec![json!({"kind": "error", "value": {"message": "boom"}})]
        );
        assert_eq!(
            decode(r#"{"type":"ping","error":{"message":"   "}}"#, false)["result"],
            "ignore"
        );
    }

    #[test]
    fn text_block_start_and_delta() {
        assert_eq!(
            events(r#"{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"#),
            vec![json!({
                "kind": "block_start",
                "value": {"index": 0, "block": {"type": "text", "text": "", "citations": []}}
            })]
        );
        assert_eq!(
            events(r#"{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"雨是从傍晚"}}"#),
            vec![json!({"kind": "text_delta", "value": {"index": 0, "text": "雨是从傍晚"}})]
        );
    }

    #[test]
    fn thinking_signature_and_block_stop() {
        assert_eq!(
            events(r#"{"type":"content_block_start","index":1,"content_block":{"type":"thinking","thinking":""}}"#),
            vec![json!({
                "kind": "block_start",
                "value": {"index": 1, "block": {"type": "thinking", "thinking": "", "signature": null}}
            })]
        );
        assert_eq!(
            events(r#"{"type":"content_block_delta","index":1,"delta":{"type":"thinking_delta","thinking":"先想一下"}}"#),
            vec![json!({"kind": "thinking_delta", "value": {"index": 1, "text": "先想一下"}})]
        );
        assert_eq!(
            events(r#"{"type":"content_block_delta","index":1,"delta":{"type":"signature_delta","signature":"msg_123"}}"#),
            vec![json!({"kind": "signature_delta", "value": {"index": 1, "signature": "msg_123"}})]
        );
        assert_eq!(
            events(r#"{"type":"content_block_stop","index":2}"#),
            vec![json!({"kind": "block_stop", "value": {"index": 2}})]
        );
        // Missing index: known event type, empty event list (not Ignore).
        assert_eq!(events(r#"{"type":"content_block_stop"}"#), Vec::<Value>::new());
    }

    #[test]
    fn citation_delta_and_text_block_citations() {
        assert_eq!(
            events(r#"{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":{"type":"web_search_result_location","url":"https://a.example/1","title":"标题","cited_text":"正文"}}}"#),
            vec![json!({
                "kind": "citation_delta",
                "value": {"index": 0, "citation": {"url": "https://a.example/1", "title": "标题", "citedText": "正文"}}
            })]
        );
        let started = events(
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"甲","citations":[{"type":"web_search_result_location","url":"https://a/1","title":null}]}}"#,
        );
        assert_eq!(
            started[0]["value"]["block"]["citations"],
            json!([{"url": "https://a/1", "title": null, "citedText": ""}])
        );
        // Non-matching citation type is dropped.
        assert!(events(
            r#"{"type":"content_block_delta","index":0,"delta":{"type":"citations_delta","citation":{"type":"other","url":"https://x"}}}"#
        )
        .is_empty());
    }

    #[test]
    fn atomic_search_tool_call_and_unknown_or_client_blocks() {
        let result = events(
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"server_tool_use","id":"srvtoolu_s_1_ab","name":"deepseek_web_search","kind":"search","input":{"action":"search","queries":["天气","气温"]},"caller":{"type":"direct"}}}"#,
        );
        assert_eq!(
            result,
            vec![json!({
                "kind": "block_start",
                "value": {"index": 0, "block": {
                    "type": "tool_use",
                    "id": "srvtoolu_s_1_ab",
                    "name": "deepseek_web_search",
                    "kind": "search",
                    "action": "search",
                    "queries": ["天气", "气温"],
                    "url": "",
                    "pattern": ""
                }}
            })]
        );
        let read = events(
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"server_tool_use","id":"srvtoolu_rl_1","name":"deepseek_read_url","kind":"read_link","input":{"action":"read_link","url":"https://example.com"}}}"#,
        );
        assert_eq!(read[0]["value"]["block"]["url"], "https://example.com");
        let find = events(
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"server_tool_use","id":"x","name":"deepseek_web_search","kind":"deep_search","input":{"action":"find_in_page","url":"https://e.com","pattern":"结局"}}}"#,
        );
        assert_eq!(find[0]["value"]["block"]["pattern"], "结局");
        assert!(events(
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"server_tool_use","id":"x","name":"deepseek_web_search","kind":"search","input":{"action":"teleport"}}}"#
        )
        .is_empty());
        assert!(events(
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"t","name":"read_file","input":{}}}"#
        )
        .is_empty());
    }

    #[test]
    fn image_tool_blocks_are_forwarded_only_when_accepted() {
        // With acceptImageTool = true, a `tool_use` block becomes a ToolCallDelta.
        assert_eq!(
            events_for(
                r#"{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"generate_image","input":{}}}"#,
                true
            ),
            vec![json!({
                "kind": "tool_call_delta",
                "value": {"index": 1, "id": "call1", "name": "generate_image", "arguments": null}
            })]
        );
        assert_eq!(
            events_for(
                r#"{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"operation\":\"edit\",\"prompt\":\"a fox\"}"}}"#,
                true
            ),
            vec![json!({
                "kind": "tool_call_delta",
                "value": {"index": 1, "id": null, "name": null, "arguments": "{\"operation\":\"edit\",\"prompt\":\"a fox\"}"}
            })]
        );
        // Non-empty start input is forwarded as compact JSON text.
        let started = events_for(
            r#"{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"generate_image","input":{"prompt":"fox"}}}"#,
            true,
        );
        assert_eq!(started[0]["value"]["arguments"], "{\"prompt\":\"fox\"}");
        // Without acceptImageTool the same frames produce no events.
        assert!(events_for(
            r#"{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"generate_image","input":{}}}"#,
            false
        )
        .is_empty());
        assert!(events_for(
            r#"{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{}"}}"#,
            false
        )
        .is_empty());
    }

    #[test]
    fn search_result_blocks_succeed_fail_and_can_be_empty() {
        let ok = events(
            r#"{"type":"content_block_start","index":1,"content_block":{"type":"web_search_tool_result","tool_use_id":"srvtoolu_s_1","kind":"search","content":[{"type":"web_search_result","url":"https://a/1","title":"甲","snippet":"摘要","site_name":"甲站","site_icon":"https://a/i.png","page_age":"2026-11-01T00:00:00Z","encrypted_content":"xxx"},{"type":"web_search_result","url":"https://b/2","title":"乙","snippet":null,"site_name":null,"site_icon":null,"page_age":null,"encrypted_content":"yyy"}]}}"#,
        );
        let block = &ok[0]["value"]["block"];
        assert_eq!(block["type"], "search_result");
        assert_eq!(block["toolUseId"], "srvtoolu_s_1");
        assert_eq!(block["failed"], false);
        assert_eq!(block["results"].as_array().unwrap().len(), 2);
        assert_eq!(
            block["results"][0],
            json!({"url": "https://a/1", "title": "甲", "siteName": "甲站", "siteIcon": "https://a/i.png", "snippet": "摘要", "pageAge": "2026-11-01T00:00:00Z", "imageUrl": null})
        );
        assert_eq!(block["results"][1]["snippet"], Value::Null);
        let failed = events(
            r#"{"type":"content_block_start","index":1,"content_block":{"type":"web_search_tool_result","tool_use_id":"t","kind":"search","content":[{"type":"web_search_tool_result_error","error_code":"unavailable"}]}}"#,
        );
        assert_eq!(failed[0]["value"]["block"]["failed"], true);
        assert_eq!(failed[0]["value"]["block"]["results"], json!([]));
        let empty = events(
            r#"{"type":"content_block_start","index":1,"content_block":{"type":"web_search_tool_result","tool_use_id":"t","kind":"search","content":[]}}"#,
        );
        assert_eq!(empty[0]["value"]["block"]["failed"], false);
        assert_eq!(empty[0]["value"]["block"]["results"], json!([]));
    }

    #[test]
    fn fetch_result_keeps_signature_and_title_or_marks_failure() {
        let ok = events(
            r#"{"type":"content_block_start","index":2,"content_block":{"type":"web_fetch_tool_result","tool_use_id":"srvtoolu_rl_1","kind":"read_link","signature":"sig-abc","content":{"type":"web_fetch_result","url":"https://e.com","content":{"type":"document","title":"页面","source":{"type":"text","media_type":"text/plain","data":""}},"published_at":"2026-10-30"}}}"#,
        );
        assert_eq!(
            ok[0]["value"]["block"],
            json!({
                "type": "fetch_result",
                "toolUseId": "srvtoolu_rl_1",
                "kind": "read_link",
                "url": "https://e.com",
                "title": "页面",
                "publishedAt": "2026-10-30",
                "signature": "sig-abc",
                "failed": false
            })
        );
        let failed = events(
            r#"{"type":"content_block_start","index":2,"content_block":{"type":"web_fetch_tool_result","tool_use_id":"t","kind":"read_link","content":{"type":"web_fetch_tool_result_error","error_code":"url_not_allowed"}}}"#,
        );
        assert_eq!(failed[0]["value"]["block"]["failed"], true);
        assert_eq!(failed[0]["value"]["block"]["signature"], Value::Null);
        // Blank signature is dropped, unknown result payload yields no block.
        let blank_sig = events(
            r#"{"type":"content_block_start","index":2,"content_block":{"type":"web_fetch_tool_result","tool_use_id":"t","kind":"read_link","signature":"   ","content":{"type":"web_fetch_result","url":"https://e.com"}}}"#,
        );
        assert_eq!(blank_sig[0]["value"]["block"]["signature"], Value::Null);
        assert!(events(
            r#"{"type":"content_block_start","index":2,"content_block":{"type":"web_fetch_tool_result","tool_use_id":"t","kind":"read_link","content":{"type":"mystery"}}}"#
        )
        .is_empty());
    }

    #[test]
    fn message_delta_emits_title_stop_and_usage_and_message_start_usage_counts_cache() {
        let result = events(
            r#"{"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null,"title":"新对话标题"},"usage":{"output_tokens":42}}"#,
        );
        assert_eq!(
            result,
            vec![
                json!({"kind": "title", "value": "新对话标题"}),
                json!({"kind": "stopped", "value": "end_turn"}),
                json!({"kind": "usage", "value": {"promptTokens": 0, "completionTokens": 42, "cacheHitTokens": null}}),
            ]
        );
        assert_eq!(
            events(r#"{"type":"message_delta","delta":{"stop_reason":"max_tokens"}}"#),
            vec![json!({"kind": "stopped", "value": "max_tokens"})]
        );
        assert_eq!(
            events(
                r#"{"type":"message_start","message":{"id":"abc","model":"deepseek-flash","usage":{"input_tokens":10,"cache_creation_input_tokens":5,"cache_read_input_tokens":7,"output_tokens":0}}}"#
            ),
            vec![json!({"kind": "usage", "value": {"promptTokens": 22, "completionTokens": 0, "cacheHitTokens": 7}})]
        );
        // No usage fields: known event, empty event list.
        assert_eq!(
            events(r#"{"type":"message_start","message":{"id":"abc"}}"#),
            Vec::<Value>::new()
        );
        // String integers are accepted like kotlinx `intOrNull`.
        assert_eq!(
            events(r#"{"type":"message_delta","usage":{"output_tokens":"5"}}"#)[0]["value"]["completionTokens"],
            json!(5)
        );
    }

    #[test]
    fn error_message_extraction_matches_the_kotlin_rules() {
        assert_eq!(
            error_message(r#"{"error":{"message":"rate limit","type":"rate_limit_error"}}"#).as_deref(),
            Some("rate limit")
        );
        assert_eq!(error_message("Bad Gateway").as_deref(), Some("Bad Gateway"));
        assert_eq!(error_message("   "), None);
        assert_eq!(error_message(""), None);
        assert_eq!(error_message(r#"{"error":{"message":"  "}}"#).as_deref(), Some(r#"{"error":{"message":"  "}}"#));
        // Truncation is by UTF-16 code units (Kotlin String.take(300)).
        let long = "🦀".repeat(200);
        let truncated = error_message(&long).unwrap();
        assert_eq!(truncated.encode_utf16().count(), 300);
        assert_eq!(truncated.chars().count(), 150);
        let ascii = "x".repeat(400);
        assert_eq!(error_message(&ascii).unwrap().chars().count(), 300);
    }
}
