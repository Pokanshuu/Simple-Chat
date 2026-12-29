use super::*;

fn message(role: &str, content: &str) -> Value {
    json!({"role": role, "content": content})
}

fn assistant(content: &str, timeline: Value) -> Value {
    json!({
        "role": "assistant",
        "content": content,
        "model": "deepseek-flash",
        "timeline": timeline
    })
}

fn input(deepseek: bool) -> Value {
    json!({
        "model": "deepseek-flash",
        "systemPrompt": "",
        "path": [message("user", "Hello")],
        "searchEnabled": false,
        "thinkingEnabled": false,
        "requestTitle": false,
        "deepSeekExtensions": deepseek,
        "allowServerTools": true,
        "includeAttachments": true,
        "defaultSystemPrompt": "DEFAULT",
        "serverSearchInstruction": "SEARCH",
        "imageToolInstruction": "IMAGE",
        "imageToolName": "generate_image",
        "imageToolDescription": "Draw",
        "imageToolSchema": {"type": "object"}
    })
}

fn plan_value(request: Value) -> Value {
    let raw = plan(&request.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

fn wire_request() -> Value {
    json!({
        "model": "deepseek-flash",
        "system": "BASE\n\nSEARCH",
        "messages": [{"role": "user", "content": "history"}],
        "thinking": {"type": "enabled"},
        "tools": [
            {"type": "deepseek_web_search", "name": "deepseek_web_search"},
            {"type": "deepseek_read_url", "name": "deepseek_read_url"},
            {"name": "generate_image", "description": "Draw", "input_schema": {"type": "object"}},
            {"name": "custom", "description": "Custom", "input_schema": {"type": "object"}}
        ],
        "title": {"enabled": true},
        "max_tokens": null,
        "temperature": 0.7,
        "top_p": null,
        "output_config": null
    })
}

fn follow_up_input(request: Value, messages: Value) -> Value {
    json!({
        "op": "followUp",
        "request": request,
        "messages": messages,
        "offer": false,
        "fetch": true,
        "search": true,
        "textOnlyAnswer": false,
        "webUsed": false,
        "imageOffered": true,
        "imageHandled": false,
        "runtimeInstruction": "",
        "nativeSearchEnabled": true,
        "nativeFetchEnabled": true,
        "webDefinitions": [
            {"name": "web_search", "description": "Search", "parameters": {"type": "object"}},
            {"name": "web_fetch", "description": "Fetch", "parameters": {"type": "object"}}
        ],
        "fetchToolName": "web_fetch",
        "webToolInstruction": "WEB",
        "webAnswerInstruction": "ANSWER",
        "imageAnswerInstruction": "IMG",
        "serverSearchInstruction": "SEARCH",
        "imageToolName": "generate_image"
    })
}

#[test]
fn flash_tools_reminder_role_and_sampling_follow_extension_rules() {
    let mut request = input(true);
    request["path"] = json!([
        message("user", "first"),
        assistant("ok", json!([])),
        message("user", "See https://example.com/a")
    ]);
    request["searchEnabled"] = json!(true);
    request["thinkingEnabled"] = json!(true);
    request["latestReminder"] = json!("2026-12-29,Mon");
    request["reasoningEffort"] = json!("low");
    request["temperature"] = json!(0.7);
    request["topP"] = json!(0.9);
    let result = plan_value(request);

    assert_eq!(
        result["tools"],
        json!([
            {"type": "deepseek_read_url", "name": "deepseek_read_url"},
            {"type": "deepseek_web_search", "name": "deepseek_web_search"}
        ])
    );
    assert_eq!(result["system"], json!("DEFAULT\n\nSEARCH"));
    let roles: Vec<&str> = result["messages"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|item| item["role"].as_str())
        .collect();
    assert_eq!(roles, vec!["user", "assistant", "latest_reminder", "user"]);
    assert_eq!(result["messages"][2]["content"], json!("2026-12-29,Mon"));
    assert!(!result["system"].as_str().unwrap().contains("2026-12-29"));
    assert_eq!(result["thinking"], json!({"type": "enabled"}));
    assert_eq!(result["output_config"], json!({"effort": "low"}));
    assert!(result["temperature"].is_null());
    assert!(result["top_p"].is_null());
    assert!(result["max_tokens"].is_null());
    assert!(result["title"].is_null());
}

#[test]
fn title_is_sent_only_for_flash_single_primitive_turn_and_suppresses_temperature() {
    let mut request = input(true);
    request["requestTitle"] = json!(true);
    request["temperature"] = json!(0.7);
    let result = plan_value(request);
    assert_eq!(result["title"], json!({"enabled": true}));
    assert_eq!(result["system"], json!("DEFAULT"));
    assert!(result["temperature"].is_null());

    let mut with_link = input(true);
    with_link["path"] = json!([message("user", "https://example.com")]);
    let linked = plan_value(with_link);
    assert_eq!(
        linked["tools"],
        json!([{"type": "deepseek_read_url", "name": "deepseek_read_url"}])
    );
}

#[test]
fn non_flash_deepseek_merges_turns_and_appends_reminder_and_time_note_to_last_user() {
    let mut request = input(true);
    request["model"] = json!("deepseek-v4-pro");
    request["path"] = json!([message("user", "first"), message("user", "second")]);
    request["latestReminder"] = json!("2026-12-29,Mon");
    request["turnContextNote"] = json!("TIME");
    request["temperature"] = json!(0.7);
    request["topP"] = json!(0.9);
    let result = plan_value(request);

    assert!(result["tools"].as_array().unwrap().is_empty());
    assert_eq!(
        result["messages"],
        json!([{
            "role": "user",
            "content": "first\n\nsecond\n\nCurrent chat metadata (date, weekday, location, platform, language): 2026-12-29,Mon\n\nTIME"
        }])
    );
    assert_eq!(result["thinking"], json!({"type": "disabled"}));
    assert_eq!(result["temperature"], json!(0.7));
    assert_eq!(result["top_p"], json!(0.9));
}

#[test]
fn vanilla_adaptive_uses_summarized_display_sanitizes_turns_and_clamps_max_tokens() {
    let mut request = input(false);
    request["model"] = json!("claude-sonnet-5-5");
    request["path"] = json!([
        message("assistant", "orphan"),
        message("user", "first"),
        message("user", "second")
    ]);
    request["adaptivePresent"] = json!(true);
    request["adaptiveAcceptsTemperature"] = json!(true);
    request["adaptiveExplicitDisplay"] = json!(true);
    request["adaptiveCanDisableThinking"] = json!(false);
    request["temperature"] = json!(0.4);
    request["maxTokens"] = json!(20_000);
    request["outputLimit"] = json!(16_000);
    let result = plan_value(request);

    assert_eq!(
        result["messages"],
        json!([{"role": "user", "content": "first\n\nsecond"}])
    );
    assert_eq!(
        result["thinking"],
        json!({"type": "adaptive", "display": "summarized"})
    );
    assert_eq!(result["max_tokens"], json!(16_000));
    assert_eq!(result["temperature"], json!(0.4));
    assert!(result["tools"].as_array().unwrap().is_empty());
}

#[test]
fn cache_breakpoint_stays_before_tail_note_and_prefix_keeps_thinking_signature() {
    let mut vanilla = input(false);
    vanilla["model"] = json!("claude-sonnet");
    vanilla["thinkingEnabled"] = json!(true);
    vanilla["temperature"] = json!(0.5);
    vanilla["promptCaching"] = json!(true);
    vanilla["turnContextNote"] = json!("TIME");
    let result = plan_value(vanilla);
    let blocks = result["messages"][0]["content"].as_array().unwrap();
    assert_eq!(blocks.len(), 2);
    assert_eq!(blocks[0]["cache_control"], json!({"type": "ephemeral"}));
    assert_eq!(blocks[0]["text"], json!("Hello"));
    assert!(blocks[1].get("cache_control").is_none());
    assert_eq!(blocks[1]["text"], json!("TIME"));
    assert_eq!(
        result["thinking"],
        json!({"type": "enabled", "budget_tokens": 4096})
    );

    let mut prefix = input(true);
    prefix["thinkingEnabled"] = json!(true);
    prefix["prefix"] = json!({
        "role": "assistant",
        "content": "partial",
        "model": "deepseek-flash",
        "timeline": [
            {"type": "thinking", "thinking": "why", "signature": "sig"},
            {"type": "text", "text": "partial"}
        ]
    });
    let result = plan_value(prefix);
    let last = result["messages"].as_array().unwrap().last().unwrap();
    assert_eq!(last["role"], json!("assistant"));
    assert_eq!(
        last["content"],
        json!([
            {"type": "thinking", "thinking": "why", "signature": "sig"},
            {"type": "text", "text": "partial"}
        ])
    );
}

#[test]
fn follow_up_filters_tools_repairs_search_system_and_appends_round_notes() {
    let mut input = follow_up_input(
        wire_request(),
        json!([{"role": "assistant", "content": "prefill"}]),
    );
    input["offer"] = json!(true);
    input["search"] = json!(false);
    input["webUsed"] = json!(true);
    input["nativeSearchEnabled"] = json!(false);
    input["imageHandled"] = json!(true);
    input["runtimeInstruction"] = json!("RUNTIME");
    let result = plan_value(input);

    assert_eq!(result["system"], json!("BASE"));
    assert_eq!(
        result["tools"],
        json!([
            {"type": "deepseek_read_url", "name": "deepseek_read_url"},
            {"name": "generate_image", "description": "Draw", "input_schema": {"type": "object"}},
            {"name": "custom", "description": "Custom", "input_schema": {"type": "object"}},
            {"name": "web_fetch", "description": "Fetch", "input_schema": {"type": "object"}}
        ])
    );
    let messages = result["messages"].as_array().unwrap();
    assert_eq!(messages.len(), 2);
    assert_eq!(
        messages[0]["content"],
        json!("history\n\nWEB\n\nIMG\n\nRUNTIME")
    );
    assert_eq!(messages[1]["role"], json!("assistant"));
    assert_eq!(messages[1]["content"], json!("prefill"));
    assert!(result["title"].is_null());
    assert_eq!(result["thinking"], json!({"type": "enabled"}));
    assert_eq!(result["temperature"], json!(0.7));
}

#[test]
fn follow_up_final_answer_clears_tools_and_title_and_keeps_title_before_first_message() {
    let mut final_input = follow_up_input(wire_request(), json!([]));
    final_input["textOnlyAnswer"] = json!(true);
    final_input["webUsed"] = json!(true);
    let final_result = plan_value(final_input);
    assert_eq!(final_result["tools"], json!([]));
    assert!(final_result["title"].is_null());
    assert_eq!(final_result["system"], json!("BASE\n\nSEARCH"));
    assert_eq!(
        final_result["messages"][0]["content"],
        json!("history\n\nANSWER")
    );

    let mut early = follow_up_input(wire_request(), json!([]));
    early["offer"] = json!(true);
    let early_result = plan_value(early);
    assert_eq!(early_result["title"], json!({"enabled": true}));
    let names: Vec<&str> = early_result["tools"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|tool| tool["name"].as_str())
        .collect();
    assert_eq!(
        names,
        vec![
            "deepseek_web_search",
            "deepseek_read_url",
            "generate_image",
            "custom",
            "web_search",
            "web_fetch"
        ]
    );
}
