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

fn image_function() -> i64 {
    function(
        tool_definitions::GENERATE_IMAGE_NAME,
        tool_definitions::IMAGE_TOOL_DESCRIPTION,
        &tool_definitions::image_tool_parameters_json(),
    )
}

fn web_function(name: &str) -> i64 {
    let (_, description, parameters) = tool_definitions::web_tool_parameters_json()
        .into_iter()
        .find(|(tool_name, _, _)| *tool_name == name)
        .expect("web tool");
    function(name, description, &parameters)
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
        "runtimeInstruction": "RUNTIME"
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
        json!(tokens("RUNTIME") + tokens(tool_definitions::SERVER_SEARCH_INSTRUCTION))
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
        json!(image_function())
    );
    assert_eq!(
        image_off_thinking["instructionTokens"],
        json!(tokens("RUNTIME") + tokens(tool_definitions::IMAGE_TOOL_INSTRUCTION))
    );
    image["thinkingEnabled"] = json!(true);
    let image_on_thinking = plan_value(image);
    assert_eq!(
        image_on_thinking["declarationTokens"],
        json!(server("deepseek_web_search") + image_function())
    );
    assert_eq!(
        image_on_thinking["instructionTokens"],
        json!(
            tokens("RUNTIME")
                + tokens(tool_definitions::SERVER_SEARCH_INSTRUCTION)
                + tokens(tool_definitions::IMAGE_TOOL_INSTRUCTION)
        )
    );

    let mut web = request("ANTHROPIC");
    web["flashExtensions"] = json!(false);
    web["clientSearchEnabled"] = json!(true);
    web["webFetchEnabled"] = json!(true);
    let web = plan_value(web);
    assert_eq!(
        web["declarationTokens"],
        json!(
            web_function(tool_definitions::INDEPENDENT_SEARCH_NAME)
                + web_function(tool_definitions::INDEPENDENT_FETCH_NAME)
        )
    );
    assert_eq!(
        web["instructionTokens"],
        json!(tokens("RUNTIME") + tokens(tool_definitions::WEB_TOOL_INSTRUCTION))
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
        json!(tokens("RUNTIME") + tokens(tool_definitions::SERVER_SEARCH_INSTRUCTION))
    );

    let mut automatic = request("OPENAI");
    automatic["flashExtensions"] = json!(false);
    automatic["automaticSearch"] = json!(true);
    let result = plan_value(automatic);
    assert_eq!(result["declarationTokens"], json!(0));
    assert_eq!(
        result["instructionTokens"],
        json!(tokens("RUNTIME") + tokens(tool_definitions::SERVER_SEARCH_INSTRUCTION))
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
