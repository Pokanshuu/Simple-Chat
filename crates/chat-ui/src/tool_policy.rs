//! Tool-runtime policy and live tool-history token accounting (Round 191).
//!
//! Kotlin keeps the request/settings resolution and JSON-to-string extraction,
//! but Rust owns the runtime gate derivation (`runtimeState`) and the token
//! accounting for the current turn's transient tool history.

use chat_core::estimate_tokens;
use serde::Deserialize;
use serde_json::json;

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ChatHistoryMessage {
    role: String,
    content: String,
    tool_calls: Vec<String>,
    tool_call_id: Option<String>,
    reasoning: Option<String>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct AnthropicHistoryMessage {
    role: String,
    content: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ToolPolicyRequest {
    op: String,
    #[serde(rename = "allowClientSession")]
    allow_client_session: bool,
    search_route: String,
    official_flash: bool,
    image_tool_enabled: bool,
    readable_page_urls: Vec<String>,
    has_url: bool,
    automatic_search: bool,
    web_switch_on: bool,
    text_only: bool,
    image_route_available: bool,
    chat: Vec<ChatHistoryMessage>,
    messages: Vec<AnthropicHistoryMessage>,
    responses: Vec<String>,
}

fn runtime_state(request: &ToolPolicyRequest) -> Option<serde_json::Value> {
    let route = request.search_route.as_str();
    let known_route = matches!(
        route,
        "UNAVAILABLE"
            | "INDEPENDENT"
            | "FLASH_NATIVE"
            | "FLASH_BRIDGE"
            | "RESPONSES_NATIVE"
            | "AUTOMATIC"
    );
    if !known_route {
        return None;
    }
    let text_only = request.text_only;
    let web_switch_on = request.web_switch_on;
    let web_session = request.allow_client_session && !text_only && route == "INDEPENDENT";
    let search_through_flash = !text_only && route == "FLASH_BRIDGE";
    let fetch_through_flash = !text_only
        && request.official_flash
        && request.image_tool_enabled
        && !web_session
        && !request.readable_page_urls.is_empty();
    let native_read_available =
        !text_only && request.official_flash && !request.image_tool_enabled && request.has_url;
    let client_search = !text_only && web_switch_on && (web_session || search_through_flash);
    let client_fetch = !text_only && web_switch_on && (web_session || fetch_through_flash);
    let native_search =
        !text_only && web_switch_on && matches!(route, "FLASH_NATIVE" | "RESPONSES_NATIVE");
    let automatic = !text_only && request.automatic_search;
    Some(json!({
        "webConfigured": route != "UNAVAILABLE",
        "webFetchEnabled": client_fetch,
        "imageConfigured": request.image_route_available,
        "imageExposed": request.image_tool_enabled && !text_only,
        "clientSearchEnabled": client_search,
        "webSwitchOn": web_switch_on,
        "nativeSearchEnabled": native_search,
        "nativeFetchEnabled": !text_only && web_switch_on && native_read_available,
        "automaticSearchEnabled": automatic,
    }))
}

fn live_history_tokens(request: &ToolPolicyRequest) -> i64 {
    let mut tokens: i64 = 0;
    for message in &request.chat {
        tokens += estimate_tokens(&message.role) as i64 + 8;
        tokens += estimate_tokens(&message.content) as i64;
        for call in &message.tool_calls {
            tokens += estimate_tokens(call) as i64 + 4;
        }
        if let Some(id) = &message.tool_call_id {
            tokens += estimate_tokens(id) as i64 + 4;
        }
        if let Some(reasoning) = &message.reasoning {
            tokens += estimate_tokens(reasoning) as i64;
        }
    }
    for message in &request.messages {
        tokens += estimate_tokens(&message.role) as i64 + 8;
        tokens += estimate_tokens(&message.content) as i64;
    }
    for item in &request.responses {
        tokens += estimate_tokens(item) as i64 + 6;
    }
    tokens
}

/// Run a tool-policy operation and return compact JSON.
pub fn plan(input_json: &str) -> Option<String> {
    let request: ToolPolicyRequest = serde_json::from_str(input_json).ok()?;
    let value = match request.op.as_str() {
        "runtimeState" => runtime_state(&request)?,
        "liveToolHistoryTokens" => json!({ "tokens": live_history_tokens(&request) }),
        _ => return None,
    };
    serde_json::to_string(&value).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn runtime(fields: serde_json::Value) -> serde_json::Value {
        let mut request = json!({"op": "runtimeState"});
        if let Some(object) = fields.as_object() {
            for (key, value) in object {
                request[key] = value.clone();
            }
        }
        let raw = plan(&request.to_string()).unwrap();
        serde_json::from_str(&raw).unwrap()
    }

    #[test]
    fn runtime_state_derives_independent_and_flash_channels_and_text_only_gates() {
        let normal = runtime(json!({
            "allowClientSession": true, "searchRoute": "INDEPENDENT",
            "webSwitchOn": true, "textOnly": false, "imageRouteAvailable": true
        }));
        assert_eq!(normal["webConfigured"], json!(true));
        assert_eq!(normal["clientSearchEnabled"], json!(true));
        assert_eq!(normal["webFetchEnabled"], json!(true));
        assert_eq!(normal["nativeSearchEnabled"], json!(false));
        assert_eq!(normal["automaticSearchEnabled"], json!(false));

        let text_only = runtime(json!({
            "allowClientSession": true, "searchRoute": "INDEPENDENT",
            "webSwitchOn": true, "textOnly": true, "imageRouteAvailable": true,
            "imageToolEnabled": true
        }));
        assert_eq!(text_only["webConfigured"], json!(true));
        assert_eq!(text_only["clientSearchEnabled"], json!(false));
        assert_eq!(text_only["webFetchEnabled"], json!(false));
        assert_eq!(text_only["imageConfigured"], json!(true));
        assert_eq!(text_only["imageExposed"], json!(false));
    }

    #[test]
    fn runtime_state_handles_flash_bridge_fetch_and_native_flash_read_without_session() {
        let bridge = runtime(json!({
            "allowClientSession": false, "searchRoute": "FLASH_BRIDGE",
            "officialFlash": true, "imageToolEnabled": true,
            "readablePageUrls": ["https://example.com/page"], "hasUrl": true,
            "webSwitchOn": true, "textOnly": false
        }));
        assert_eq!(bridge["clientSearchEnabled"], json!(true));
        assert_eq!(bridge["webFetchEnabled"], json!(true));
        assert_eq!(bridge["nativeFetchEnabled"], json!(false));
        assert_eq!(bridge["nativeSearchEnabled"], json!(false));

        let no_urls = runtime(json!({
            "allowClientSession": false, "searchRoute": "FLASH_BRIDGE",
            "officialFlash": true, "imageToolEnabled": true,
            "readablePageUrls": [], "webSwitchOn": true, "textOnly": false
        }));
        assert_eq!(no_urls["clientSearchEnabled"], json!(true));
        assert_eq!(no_urls["webFetchEnabled"], json!(false));

        let native = runtime(json!({
            "allowClientSession": false, "searchRoute": "FLASH_NATIVE",
            "officialFlash": true, "imageToolEnabled": false, "hasUrl": true,
            "webSwitchOn": true, "textOnly": false
        }));
        assert_eq!(native["clientSearchEnabled"], json!(false));
        assert_eq!(native["nativeSearchEnabled"], json!(true));
        assert_eq!(native["nativeFetchEnabled"], json!(true));
        assert_eq!(native["imageConfigured"], json!(false));
    }

    #[test]
    fn automatic_and_unavailable_routes_follow_switch_and_text_only() {
        let automatic = runtime(json!({
            "searchRoute": "AUTOMATIC", "automaticSearch": true,
            "webSwitchOn": false, "textOnly": false
        }));
        assert_eq!(automatic["webConfigured"], json!(true));
        assert_eq!(automatic["automaticSearchEnabled"], json!(true));
        assert_eq!(automatic["clientSearchEnabled"], json!(false));
        let automatic_text_only = runtime(json!({
            "searchRoute": "AUTOMATIC", "automaticSearch": true, "textOnly": true
        }));
        assert_eq!(automatic_text_only["automaticSearchEnabled"], json!(false));

        let unavailable = runtime(json!({"searchRoute": "UNAVAILABLE"}));
        assert_eq!(unavailable["webConfigured"], json!(false));
        assert!(plan(&json!({"op": "runtimeState", "searchRoute": "BOGUS"}).to_string()).is_none());
    }

    #[test]
    fn live_history_tokens_count_chat_messages_tool_fields_and_responses() {
        let empty = plan(
            &json!({"op": "liveToolHistoryTokens", "chat": [], "messages": [], "responses": []})
                .to_string(),
        )
        .unwrap();
        assert_eq!(
            serde_json::from_str::<serde_json::Value>(&empty).unwrap()["tokens"],
            json!(0)
        );

        let request = json!({
            "op": "liveToolHistoryTokens",
            "chat": [{
                "role": "assistant", "content": "工具结果",
                "toolCalls": ["{\"name\":\"web_search\"}"], "toolCallId": "call_1",
                "reasoning": "先查一下资料"
            }],
            "messages": [{"role": "user", "content": "evidence"}],
            "responses": ["{\"type\":\"function_call_output\"}"]
        });
        let raw = plan(&request.to_string()).unwrap();
        let tokens = serde_json::from_str::<serde_json::Value>(&raw).unwrap()["tokens"]
            .as_i64()
            .unwrap();
        let expected = estimate_tokens("assistant") as i64
            + 8
            + estimate_tokens("工具结果") as i64
            + estimate_tokens("{\"name\":\"web_search\"}") as i64
            + 4
            + estimate_tokens("call_1") as i64
            + 4
            + estimate_tokens("先查一下资料") as i64
            + estimate_tokens("user") as i64
            + 8
            + estimate_tokens("evidence") as i64
            + estimate_tokens("{\"type\":\"function_call_output\"}") as i64
            + 6;
        assert_eq!(tokens, expected);
        assert!(tokens > 0);
    }
}
