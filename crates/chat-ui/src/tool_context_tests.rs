use super::*;
use serde_json::{json, Value};

fn tokens(text: &str) -> i64 {
    chat_core::estimate_tokens(text) as i64
}

fn server(name: &str) -> i64 {
    tokens(name) + 10
}

fn function(name: &str, description: &str, parameters: &str) -> i64 {
    tokens(name) + tokens(description) + tokens(parameters) + 20
}

fn request(style: &str) -> Value {
    json!({
        "op": "estimate",
        "apiStyle": style,
        "flashExtensions": true,
        "searchRoute": "FLASH_NATIVE",
        "imageToolEnabled": false,
        "automaticSearch": false,
        "thinkingEnabled": false,
        "webSwitchOn": true,
        "nativeFetchEnabled": false,
        "clientSearchEnabled": false,
        "webFetchEnabled": false,
        "openaiSearchSupported": false,
        "runtimeInstruction": "RUNTIME",
        "imageTool": {
            "name": "generate_image", "description": "Draw", "parametersJson": "{\"type\":\"object\"}"
        },
        "webDefinitions": [
            {"name": "web_search", "description": "Search", "parametersJson": "{\"type\":\"object\"}"},
            {"name": "web_fetch", "description": "Fetch", "parametersJson": "{\"type\":\"object\"}"}
        ],
        "fetchToolName": "web_fetch",
        "imageInstruction": "IMAGE",
        "serverSearchInstruction": "SEARCH",
        "webToolInstruction": "WEB"
    })
}

fn plan_value(request: Value) -> Value {
    let raw = plan(&request.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

#[test]
fn anthropic_flash_search_fetch_image_and_web_tools_follow_policy_flags() {
    let base = plan_value(request("ANTHROPIC"));
    assert_eq!(
        base["declarationTokens"],
        json!(server("deepseek_web_search"))
    );
    assert_eq!(
        base["instructionTokens"],
        json!(tokens("RUNTIME") + tokens("SEARCH"))
    );

    let mut fetch = request("ANTHROPIC");
    fetch["nativeFetchEnabled"] = json!(true);
    let fetched = plan_value(fetch);
    assert_eq!(
        fetched["declarationTokens"],
        json!(server("deepseek_web_search") + server("deepseek_read_url"))
    );

    let mut image = request("ANTHROPIC");
    image["imageToolEnabled"] = json!(true);
    let image_off_thinking = plan_value(image.clone());
    assert_eq!(
        image_off_thinking["declarationTokens"],
        json!(function("generate_image", "Draw", "{\"type\":\"object\"}"))
    );
    assert_eq!(
        image_off_thinking["instructionTokens"],
        json!(tokens("RUNTIME") + tokens("IMAGE"))
    );
    image["thinkingEnabled"] = json!(true);
    let image_on_thinking = plan_value(image);
    assert_eq!(
        image_on_thinking["declarationTokens"],
        json!(
            server("deepseek_web_search")
                + function("generate_image", "Draw", "{\"type\":\"object\"}")
        )
    );
    assert_eq!(
        image_on_thinking["instructionTokens"],
        json!(tokens("RUNTIME") + tokens("SEARCH") + tokens("IMAGE"))
    );

    let mut web = request("ANTHROPIC");
    web["flashExtensions"] = json!(false);
    web["clientSearchEnabled"] = json!(true);
    web["webFetchEnabled"] = json!(true);
    let web = plan_value(web);
    assert_eq!(
        web["declarationTokens"],
        json!(
            function("web_search", "Search", "{\"type\":\"object\"}")
                + function("web_fetch", "Fetch", "{\"type\":\"object\"}")
        )
    );
    assert_eq!(
        web["instructionTokens"],
        json!(tokens("RUNTIME") + tokens("WEB"))
    );
}

#[test]
fn openai_responses_adds_search_tool_and_search_instruction_once() {
    let mut responses = request("OPENAI_RESPONSES");
    responses["flashExtensions"] = json!(false);
    responses["searchRoute"] = json!("RESPONSES_NATIVE");
    responses["openaiSearchSupported"] = json!(true);
    let result = plan_value(responses);
    assert_eq!(result["declarationTokens"], json!(server("web_search")));
    assert_eq!(
        result["instructionTokens"],
        json!(tokens("RUNTIME") + tokens("SEARCH"))
    );

    let mut automatic = request("OPENAI");
    automatic["flashExtensions"] = json!(false);
    automatic["automaticSearch"] = json!(true);
    let result = plan_value(automatic);
    assert_eq!(result["declarationTokens"], json!(0));
    assert_eq!(
        result["instructionTokens"],
        json!(tokens("RUNTIME") + tokens("SEARCH"))
    );

    let mut fetch = request("OPENAI");
    fetch["flashExtensions"] = json!(false);
    fetch["nativeFetchEnabled"] = json!(true);
    let result = plan_value(fetch);
    assert_eq!(result["declarationTokens"], json!(0));
}

#[test]
fn invalid_api_style_or_op_fails_closed() {
    let mut bad = request("OPENAI");
    bad["apiStyle"] = json!("BOGUS");
    assert!(plan(&bad.to_string()).is_none());
    let mut bad_op = request("ANTHROPIC");
    bad_op["op"] = json!("nope");
    assert!(plan(&bad_op.to_string()).is_none());
    assert!(plan("not json").is_none());
}
