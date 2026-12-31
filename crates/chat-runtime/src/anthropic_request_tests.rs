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
        "defaultSystemPrompt": "DEFAULT"
    })
}

fn plan_value(request: Value) -> Value {
    let raw = plan(&request.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

fn wire_request() -> Value {
    json!({
        "model": "deepseek-flash",
        "system": format!("BASE\n\n{}", tool_definitions::SERVER_SEARCH_INSTRUCTION),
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
        "nativeFetchEnabled": true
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
    assert_eq!(
        result["system"],
        json!("DEFAULT")
    );
    // G2: tool guidance moves from system to the trailing turn note, so changing the
    // tool set no longer rewrites the cached system prefix.
    assert_eq!(
        result["messages"][3]["content"],
        json!(format!(
            "See https://example.com/a\n\n{}",
            tool_definitions::SERVER_SEARCH_INSTRUCTION
        ))
    );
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
fn history_projection_sends_only_final_text_without_thinking_or_tool_blocks() {
    let timeline = json!([
        {"type": "thinking", "thinking": "previous reasoning", "signature": "sig-think"},
        {"type": "search_result", "toolUseId": "search-1", "kind": "web_search", "results": [{"url": "https://old.example"}]},
        {"type": "tool_use", "id": "read-1", "name": "deepseek_read_url", "kind": "read_link", "action": "read_link", "url": "https://old.example"},
        {"type": "fetch_result", "toolUseId": "read-1", "kind": "read_link", "url": "https://old.example",
         "title": "Old page", "signature": "sig-read"},
        {"type": "text", "text": "old answer"}
    ]);
    for (deepseek, model) in [(true, "deepseek-flash"), (false, "claude-sonnet")] {
        let mut request = input(deepseek);
        request["model"] = json!(model);
        request["thinkingEnabled"] = json!(true);
        request["searchEnabled"] = json!(true);
        request["path"] = json!([
            message("user", "first question"),
            assistant("old answer", timeline.clone()),
            message("user", "second question")
        ]);
        let result = plan_value(request);
        let history = &result["messages"][1];
        assert_eq!(history["role"], json!("assistant"));
        assert_eq!(history["content"], json!([{"type": "text", "text": "old answer"}]));
        let serialized = result.to_string();
        assert!(!serialized.contains("previous reasoning"));
        assert!(!serialized.contains("sig-think"));
        assert!(!serialized.contains("sig-read"));
        assert!(!serialized.contains("server_tool_use"));
        assert!(!serialized.contains("web_fetch_tool_result"));
        assert!(!serialized.contains("old.example"));
    }
}

#[test]
fn prefix_keeps_current_turn_thinking_and_signed_read_link_blocks() {
    let mut request = input(true);
    request["thinkingEnabled"] = json!(true);
    request["searchEnabled"] = json!(true);
    request["prefix"] = json!({
        "role": "assistant",
        "content": "partial",
        "model": "deepseek-flash",
        "timeline": [
            {"type": "thinking", "thinking": "why", "signature": "sig-think"},
            {"type": "tool_use", "id": "read-1", "name": "deepseek_read_url", "kind": "read_link",
             "action": "read_link", "url": "https://live.example"},
            {"type": "fetch_result", "toolUseId": "read-1", "kind": "read_link", "url": "https://live.example",
             "title": "Live page", "signature": "sig-read"},
            {"type": "text", "text": "partial"}
        ]
    });
    let result = plan_value(request);
    let last = result["messages"].as_array().unwrap().last().unwrap();
    assert_eq!(last["role"], json!("assistant"));
    let blocks = last["content"].as_array().unwrap();
    let kinds: Vec<&str> = blocks
        .iter()
        .filter_map(|block| block["type"].as_str())
        .collect();
    assert_eq!(
        kinds,
        vec!["thinking", "server_tool_use", "web_fetch_tool_result", "text"]
    );
    assert_eq!(blocks[0]["signature"], json!("sig-think"));
    assert_eq!(blocks[2]["signature"], json!("sig-read"));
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
    let mut expected_tools = vec![
        json!({"type": "deepseek_read_url", "name": "deepseek_read_url"}),
        json!({"name": "generate_image", "description": "Draw", "input_schema": {"type": "object"}}),
        json!({"name": "custom", "description": "Custom", "input_schema": {"type": "object"}}),
    ];
    let web_fetch = tool_definitions::web_tool_definitions()
        .into_iter()
        .find(|tool| tool["name"] == tool_definitions::INDEPENDENT_FETCH_NAME)
        .expect("fetch definition");
    expected_tools.push(json!({
        "name": web_fetch["name"],
        "description": web_fetch["description"],
        "input_schema": web_fetch["parameters"],
    }));
    assert_eq!(
        result["tools"],
        Value::Array(expected_tools)
    );
    let messages = result["messages"].as_array().unwrap();
    assert_eq!(messages.len(), 2);
    assert_eq!(
        messages[0]["content"],
        json!(format!(
            "history\n\n{}\n\n{}\n\nRUNTIME\n\n{}",
            tool_definitions::WEB_TOOL_INSTRUCTION,
            tool_definitions::IMAGE_ANSWER_INSTRUCTION,
            tool_definitions::IMAGE_TOOL_INSTRUCTION
        ))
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
    assert_eq!(
        final_result["system"],
        json!(format!("BASE\n\n{}", tool_definitions::SERVER_SEARCH_INSTRUCTION))
    );
    assert_eq!(
        final_result["messages"][0]["content"],
        json!(format!("history\n\n{}", tool_definitions::WEB_ANSWER_INSTRUCTION))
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
            "simplechat_independent_search",
            "simplechat_independent_fetch"
        ]
    );
}

#[test]
fn g2_tool_instructions_move_to_tail_while_system_stays_byte_stable() {
    // No tools: plain default system.
    let plain = plan_value(input(true));
    assert_eq!(plain["system"], json!("DEFAULT"));
    assert_eq!(plain["messages"][0]["content"], json!("Hello"));

    // Search + image tools: system is unchanged; both instructions travel in the tail.
    let mut with_tools = input(true);
    with_tools["searchEnabled"] = json!(true);
    with_tools["thinkingEnabled"] = json!(true);
    with_tools["generateImageTool"] = json!(true);
    let tools_result = plan_value(with_tools);
    assert_eq!(tools_result["system"], json!("DEFAULT"));
    let tail = tools_result["messages"]
        .as_array()
        .unwrap()
        .last()
        .unwrap()["content"]
        .as_str()
        .unwrap();
    assert!(tail.ends_with(&format!(
        "{}\n\n{}",
        tool_definitions::SERVER_SEARCH_INSTRUCTION,
        tool_definitions::IMAGE_TOOL_INSTRUCTION
    )));

    // Follow-up drops the image tool: system is still unchanged, and its instruction
    // disappears from the tail (this is the stale-instruction bug G2 called out).
    let mut base_request = tools_result;
    // In production `followUp` receives the raw base request (without the tail note
    // that the first plan appended); rebuild that shape here.
    base_request["messages"] = json!([{"role": "user", "content": "Hello"}]);
    let mut follow = follow_up_input(base_request, json!([]));
    follow["offer"] = json!(true);
    follow["search"] = json!(true);
    follow["imageOffered"] = json!(false);
    follow["nativeSearchEnabled"] = json!(true);
    let followed = plan_value(follow);
    assert_eq!(followed["system"], json!("DEFAULT"));
    let follow_tail = followed["messages"]
        .as_array()
        .unwrap()
        .last()
        .unwrap()["content"]
        .as_str()
        .unwrap();
    assert!(follow_tail.ends_with(tool_definitions::SERVER_SEARCH_INSTRUCTION));
    assert!(!follow_tail.contains("SimpleChat provides generate_image"));
    assert!(!follow_tail.contains("The app provides image generation"));
}
