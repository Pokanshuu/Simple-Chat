use super::*;

fn base() -> Value {
    json!({
        "providerId": "DEEPSEEK",
        "baseUrl": "https://api.deepseek.com",
        "modelId": "deepseek-flash",
        "apiStyle": "ANTHROPIC",
        "webSearch": false,
        "hasConfiguredSearchApi": false,
        "crossChatMemory": true,
        "imageGenEnabled": false,
        "nativeResponsesEnabled": false,
        "nowMillis": 1_700_000_000_000i64
    })
}

fn plan_value(mut input: Value) -> Value {
    let raw = plan(&input.to_string()).unwrap();
    input = serde_json::from_str(&raw).unwrap();
    input
}

#[test]
fn official_flash_and_search_api_configuration_match_legacy_derivations() {
    assert!(official_flash("https://api.deepseek.com", "deepseek-flash"));
    assert!(official_flash(
        "https://api.deepseek.com/anthropic",
        "deepseek-v4-flash"
    ));
    assert!(official_flash(
        "https://api.deepseek.com",
        "deepseek-v4.1-flash"
    ));
    assert!(!official_flash(
        "https://api.deepseek.com",
        "deepseek-v4-pro"
    ));
    assert!(!official_flash(
        "https://gw.example/api.deepseek.com",
        "deepseek-flash"
    ));

    let official = "https://api.deepseek.com";
    let reuse = |enabled, chat_key, encrypted, base, path| {
        search_api_configured(enabled, true, chat_key, encrypted, official, base, path)
    };
    assert!(reuse(true, true, false, "", "/v1/tools/search"));
    assert!(!reuse(true, false, true, "", "/v1/tools/search"));
    assert!(!reuse(false, true, false, "", "/v1/tools/search"));
    assert!(!reuse(true, true, false, "not a url", "/v1/tools/search"));
    assert!(!reuse(true, true, false, "", "/../tools"));
    assert!(search_api_configured(
        true,
        false,
        false,
        true,
        official,
        "",
        "/v1/tools/search"
    ));
    assert!(!search_api_configured(
        true,
        false,
        true,
        false,
        official,
        "",
        "/v1/tools/search"
    ));
}

#[test]
fn snapshot_freezes_web_search_by_route_and_manual_switch() {
    let manual_off = plan_value(base());
    assert_eq!(manual_off["enabledToolIds"], json!(["cross_chat_memory"]));
    assert_eq!(manual_off["schemaVersion"], 1);
    assert_eq!(manual_off["providerId"], "DEEPSEEK");
    assert_eq!(manual_off["modelId"], "deepseek-flash");
    assert_eq!(manual_off["apiStyleId"], "ANTHROPIC");
    assert_eq!(manual_off["createdAt"], json!(1_700_000_000_000i64));

    let mut manual_on = base();
    manual_on["webSearch"] = json!(true);
    assert_eq!(
        plan_value(manual_on)["enabledToolIds"],
        json!(["web_search", "cross_chat_memory"])
    );

    let mut automatic = base();
    automatic["providerId"] = json!("CUSTOM");
    automatic["baseUrl"] = json!("https://api.openai.com/v1");
    automatic["modelId"] = json!("gpt-5-search-api");
    automatic["apiStyle"] = json!("OPENAI");
    automatic["webSearch"] = json!(false);
    assert_eq!(
        plan_value(automatic)["enabledToolIds"],
        json!(["web_search", "cross_chat_memory"])
    );

    let mut responses_manual_off = base();
    responses_manual_off["providerId"] = json!("CUSTOM");
    responses_manual_off["baseUrl"] = json!("https://api.openai.com/v1");
    responses_manual_off["modelId"] = json!("gpt-5.4");
    responses_manual_off["apiStyle"] = json!("OPENAI_RESPONSES");
    assert_eq!(
        plan_value(responses_manual_off.clone())["enabledToolIds"],
        json!(["cross_chat_memory"])
    );
    responses_manual_off["webSearch"] = json!(true);
    assert_eq!(
        plan_value(responses_manual_off)["enabledToolIds"],
        json!(["web_search", "cross_chat_memory"])
    );

    let mut independent = base();
    independent["providerId"] = json!("CUSTOM");
    independent["baseUrl"] = json!("https://gw.example/v1");
    independent["hasConfiguredSearchApi"] = json!(true);
    independent["webSearch"] = json!(true);
    assert_eq!(
        plan_value(independent)["enabledToolIds"],
        json!(["web_search", "cross_chat_memory"])
    );
}

#[test]
fn snapshot_freezes_image_generation_for_independent_and_native_routes() {
    let mut independent = base();
    independent["imageGenEnabled"] = json!(true);
    assert_eq!(
        plan_value(independent)["enabledToolIds"],
        json!(["image_generation", "cross_chat_memory"])
    );

    let mut gemini = base();
    gemini["providerId"] = json!("CUSTOM");
    gemini["baseUrl"] = json!("https://gw.example/v1beta/openai/");
    gemini["modelId"] = json!("google/gemini-3-pro-image-preview");
    gemini["apiStyle"] = json!("OPENAI");
    gemini["nativeResponsesEnabled"] = json!(true);
    assert_eq!(
        plan_value(gemini)["enabledToolIds"],
        json!(["image_generation", "cross_chat_memory"])
    );

    let mut responses = base();
    responses["providerId"] = json!("CUSTOM");
    responses["baseUrl"] = json!("https://api.openai.com/v1/responses");
    responses["modelId"] = json!("gpt-5.4");
    responses["apiStyle"] = json!("OPENAI_RESPONSES");
    responses["nativeResponsesEnabled"] = json!(true);
    assert_eq!(
        plan_value(responses)["enabledToolIds"],
        json!(["image_generation", "cross_chat_memory"])
    );

    let mut opt_in_missing = base();
    opt_in_missing["nativeResponsesEnabled"] = json!(true);
    opt_in_missing["modelId"] = json!("deepseek-flash");
    assert_eq!(
        plan_value(opt_in_missing)["enabledToolIds"],
        json!(["cross_chat_memory"])
    );

    let mut memory_off = base();
    memory_off["crossChatMemory"] = json!(false);
    assert!(plan_value(memory_off)["enabledToolIds"]
        .as_array()
        .unwrap()
        .is_empty());
}

#[test]
fn plan_rejects_malformed_json() {
    assert!(plan("not json").is_none());
}
