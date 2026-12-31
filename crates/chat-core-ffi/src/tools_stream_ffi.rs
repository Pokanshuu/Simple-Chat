//! Tool definitions/instructions and Anthropic stream payload decoding UniFFI exports.
//! Split from `p13_content.rs`; rules live in `chat_runtime::{tool_definitions, p13_content::anthropic_stream}`.

use chat_runtime::p13_content::anthropic_stream;
use chat_runtime::tool_definitions;

// ---------------------------------------------------------------------------
// P0-6: shared tool definitions / instructions and Anthropic stream decoding
// ---------------------------------------------------------------------------

/// Shared tool contract table (P0-6): wire names (`simplechat_independent_*`,
/// `generate_image`, `deepseek_*`), all English instruction strings (image
/// tool, server search, web target/tool/answer, image answer, text-only
/// recovery), the image tool definition (name/description/schema in the
/// original key order), both independent web tool definitions and the
/// `clientToolNames` list. Request shape is `{}`; malformed / non-object JSON
/// returns `None`.
#[uniffi::export]
pub fn tool_definitions_plan(request_json: String) -> Option<String> {
    tool_definitions::plan(&request_json)
}

/// Select the independent web tool definitions for the current turn: disabled
/// → `[]`; otherwise search (when `search`) and fetch (when `fetch`), in the
/// original table order.
#[uniffi::export]
pub fn tool_web_tools(enabled: bool, fetch: bool, search: bool) -> String {
    tool_definitions::web_tools(enabled, fetch, search)
}

/// Per-turn runtime tool-state instruction (formerly Kotlin
/// `agentCapabilityInstruction`), from
/// `{webConfigured, webEnabled, webFetchEnabled, imageConfigured, imageExposed,
/// webSwitchOn, webBudgetExhausted}`. All flags default to `false`; malformed /
/// non-object JSON returns `None`.
#[uniffi::export]
pub fn tool_runtime_instruction(request_json: String) -> Option<String> {
    tool_definitions::runtime_instruction(&request_json)
}

/// Anthropic-compatible SSE `data` payload decoder (P0-6). The host keeps SSE
/// framing, the `data:` prefix and HTTP; this returns
/// `{"result":"events","events":[...]}`, `{"result":"done"}` (`message_stop` /
/// `[DONE]`) or `{"result":"ignore"}` (ping / malformed / unknown type).
/// `accept_image_tool` enables `tool_use` / `input_json_delta` forwarding as
/// `tool_call_delta` events. Malformed payloads are isolated, never thrown.
#[uniffi::export]
pub fn anthropic_stream_decode_payload(data: String, accept_image_tool: bool) -> Option<String> {
    Some(anthropic_stream::decode_payload(&data, accept_image_tool))
}

/// Extract a readable message from a non-2xx Anthropic response body: JSON
/// `error.message` when non-blank, else the raw body truncated to 300 UTF-16
/// code units (blank input → `None`).
#[uniffi::export]
pub fn anthropic_stream_error_message(raw: String) -> Option<String> {
    anthropic_stream::error_message(&raw)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

        fn json_value(raw: &str) -> Value {
            serde_json::from_str(raw).expect("valid JSON")
        }
    

    #[test]
    fn tool_definitions_and_anthropic_stream_wire_contracts() {
        // P0-6: shared tool table (names, instructions, definitions, client set).
        let raw = tool_definitions_plan("{}".to_string()).expect("tool definitions");
        let table = json_value(&raw);
        assert_eq!(table["names"]["independentSearch"], json!("simplechat_independent_search"));
        assert_eq!(table["names"]["independentFetch"], json!("simplechat_independent_fetch"));
        assert_eq!(table["names"]["generateImage"], json!("generate_image"));
        assert_eq!(table["names"]["deepseekWebSearch"], json!("deepseek_web_search"));
        assert_eq!(table["names"]["deepseekReadUrl"], json!("deepseek_read_url"));
        assert_eq!(table["names"]["independentSearchKind"], json!("independent_web_search"));
        assert_eq!(
            table["clientToolNames"],
            json!([
                "simplechat_independent_search",
                "simplechat_independent_fetch",
                "generate_image"
            ])
        );
        assert_eq!(table["imageTool"]["name"], json!("generate_image"));
        assert!(table["instructions"]["imageTool"]
            .as_str()
            .unwrap()
            .starts_with("SimpleChat provides generate_image"));
        assert!(table["instructions"]["serverSearch"]
            .as_str()
            .unwrap()
            .contains("server-side web search tool"));
        assert!(table["instructions"]["webTool"]
            .as_str()
            .unwrap()
            .contains("Use the web tools listed"));
        assert_eq!(table["webToolDefinitions"].as_array().unwrap().len(), 2);
        assert_eq!(tool_definitions_plan("not json".to_string()), None);
        assert_eq!(tool_definitions_plan("[]".to_string()), None);

        let names = |raw: &str| -> Vec<String> {
            json_value(raw)
                .as_array()
                .unwrap()
                .iter()
                .map(|tool| tool["name"].as_str().unwrap().to_string())
                .collect()
        };
        assert_eq!(tool_web_tools(false, true, true), "[]");
        assert_eq!(
            names(&tool_web_tools(true, true, true)),
            ["simplechat_independent_search", "simplechat_independent_fetch"]
        );
        assert_eq!(
            names(&tool_web_tools(true, true, false)),
            ["simplechat_independent_fetch"]
        );

        let runtime = tool_runtime_instruction(
            json!({"webConfigured": true, "webEnabled": false, "webFetchEnabled": false,
                   "imageConfigured": false, "imageExposed": false, "webSwitchOn": false})
            .to_string(),
        )
        .expect("runtime instruction");
        assert!(runtime.contains("web_search=configured_but_disabled_by_user"));
        assert!(runtime.contains("image_generation=unavailable"));
        assert!(runtime.contains("The user disabled web search for this turn: do not search."));
        assert_eq!(tool_runtime_instruction("not json".to_string()), None);
        assert_eq!(tool_runtime_instruction("[]".to_string()), None);

        // P0-6: Anthropic SSE payload decode + error extraction.
        let decode = |data: &str, accept: bool| -> Value {
            json_value(
                &anthropic_stream_decode_payload(data.to_string(), accept)
                    .expect("decode result"),
            )
        };
        assert_eq!(decode(r#"{"type":"message_stop"}"#, false)["result"], "done");
        assert_eq!(decode("[DONE]", false)["result"], "done");
        assert_eq!(decode("{oops", false)["result"], "ignore");
        assert_eq!(decode(r#"{"type":"ping"}"#, false)["result"], "ignore");
        let error = decode(r#"{"type":"error","error":{"message":"boom"}}"#, false);
        assert_eq!(
            error["events"],
            json!([{"kind": "error", "value": {"message": "boom"}}])
        );
        let text = decode(
            r#"{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hi"}}"#,
            false,
        );
        assert_eq!(
            text["events"],
            json!([{"kind": "text_delta", "value": {"index": 0, "text": "hi"}}])
        );
        let block = decode(
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"#,
            false,
        );
        assert_eq!(
            block["events"][0]["value"]["block"],
            json!({"type": "text", "text": "", "citations": []})
        );
        let tool = decode(
            r#"{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"generate_image","input":{}}}"#,
            true,
        );
        assert_eq!(
            tool["events"],
            json!([{"kind": "tool_call_delta", "value": {"index": 1, "id": "call1", "name": "generate_image", "arguments": null}}])
        );
        assert_eq!(
            decode(
                r#"{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"generate_image","input":{}}}"#,
                false
            )["events"],
            json!([])
        );
        assert_eq!(
            anthropic_stream_error_message(r#"{"error":{"message":"rate limit"}}"#.to_string())
                .as_deref(),
            Some("rate limit")
        );
        assert_eq!(
            anthropic_stream_error_message("Bad Gateway".to_string()).as_deref(),
            Some("Bad Gateway")
        );
        assert_eq!(anthropic_stream_error_message("   ".to_string()), None);
    }
}
