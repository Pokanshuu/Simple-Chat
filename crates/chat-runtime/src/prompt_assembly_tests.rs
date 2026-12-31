use super::*;
use serde_json::{json, Value};

fn plan_value(request: Value) -> Value {
    serde_json::from_str(&plan(&request.to_string()).expect("prompt plan")).unwrap()
}

fn preset_value(request: Value) -> Value {
    serde_json::from_str(&system_preset_plan(&request.to_string()).expect("system preset plan"))
        .unwrap()
}

fn instructions_value(request: Value) -> Value {
    serde_json::from_str(
        &openai_instructions_plan(&request.to_string()).expect("instructions plan"),
    )
    .unwrap()
}

fn user_message(id: &str, content: &str, sendable: bool) -> Value {
    json!({"id": id, "role": "user", "content": content, "sendable": sendable, "hasAttachments": false})
}

fn assistant_message(id: &str, content: &str, sendable: bool) -> Value {
    json!({"id": id, "role": "assistant", "content": content, "sendable": sendable, "hasAttachments": false})
}

#[test]
fn ban_english_prompt_matches_the_legacy_kotlin_text_byte_for_byte() {
    use sha2::{Digest, Sha256};
    fn sha256(text: &str) -> String {
        let mut hasher = Sha256::new();
        hasher.update(text.as_bytes());
        format!("{:x}", hasher.finalize())
    }
    // Golden hash of the Kotlin constant removed from `ChatModels.kt` at HEAD.
    assert_eq!(
        sha256(BAN_ENGLISH_THINKING_PROMPT),
        "a96027d358ae1da07487015519259a7de76755c662d0768977956523384b65d1"
    );
    assert_eq!(BAN_ENGLISH_THINKING_PROMPT.chars().count(), 134);
    assert!(BAN_ENGLISH_THINKING_PROMPT.starts_with("严禁使用英文"));
    assert!(BAN_ENGLISH_THINKING_PROMPT.ends_with("不得生硬强译。"));
}

#[test]
fn system_preset_plan_composes_in_request_order_and_trims() {
    let value = preset_value(json!({
        "presets": [
            {"id": "p1", "name": "Fiction", "content": "You are a fiction writer."},
            {"id": "p2", "name": "Prose", "content": "You are a prose writer."},
            {"id": "p3", "name": "Blank", "content": "  "},
            {"id": "p4", "name": "Unused", "content": "This one is off."}
        ],
        "enabledPresetIds": ["p2", "p3", "p1", "p2"],
        "systemPrompt": "  Stay in character.  ",
        "banEnglishThinking": true
    }));
    assert_eq!(
        value["presetContents"],
        json!(["You are a fiction writer.", "You are a prose writer."])
    );
    assert_eq!(
        value["presetPromptText"],
        json!("You are a fiction writer.\n\nYou are a prose writer.")
    );
    assert_eq!(
        value["composedSystemPrompt"],
        json!(format!(
            "You are a fiction writer.\n\nYou are a prose writer.\n\nStay in character.\n\n{BAN_ENGLISH_THINKING_PROMPT}"
        ))
    );
    assert_eq!(
        value["banEnglishPrompt"],
        json!(BAN_ENGLISH_THINKING_PROMPT)
    );
}

#[test]
fn system_preset_plan_handles_empty_blank_and_ignores_legacy_ban_text() {
    let value = preset_value(json!({
        "presets": [{"id": "p1", "content": "x"}],
        "enabledPresetIds": [],
        "systemPrompt": "   ",
        "banEnglishThinking": false,
        "banEnglishPrompt": "ignored"
    }));
    assert_eq!(value["presetContents"], json!([]));
    assert_eq!(value["presetPromptText"], json!(""));
    assert_eq!(value["composedSystemPrompt"], json!(""));
    assert_eq!(
        value["banEnglishPrompt"],
        json!(BAN_ENGLISH_THINKING_PROMPT)
    );

    let value = preset_value(json!({"systemPrompt": "  only me  "}));
    assert_eq!(value["composedSystemPrompt"], json!("only me"));

    // The host-supplied legacy ban text is ignored; enabling the ban uses the
    // canonical Rust prompt and never fails for a missing/blank host text.
    let value = preset_value(json!({
        "systemPrompt": "s",
        "banEnglishThinking": true,
        "banEnglishPrompt": "  "
    }));
    assert_eq!(
        value["composedSystemPrompt"],
        json!(format!("s\n\n{BAN_ENGLISH_THINKING_PROMPT}"))
    );

    assert_eq!(system_preset_plan("not json"), None);
    assert_eq!(system_preset_plan("[]"), None);
    assert_eq!(
        system_preset_plan(&json!({"enabledPresetIds": "p1"}).to_string()),
        None
    );
}

#[test]
fn anthropic_system_reproduces_the_legacy_append_line_layout() {
    let request = |head: &str, model_switch: Value, summary: Value| {
        plan_value(json!({
            "protocol": "ANTHROPIC",
            "presets": [{"id": "p1", "content": "Preset"}],
            "enabledPresetIds": ["p1"],
            "systemPrompt": "Sys",
            "banEnglishThinking": false,
            "headContext": head,
            "modelSwitchContext": model_switch,
            "recapIntro": "RECAP:",
            "summary": summary,
            "officialDeepSeek": false,
            "messages": []
        }))
    };

    // Composed only: no trailing newline.
    assert_eq!(
        request("   ", Value::Null, Value::Null)["anthropicSystem"],
        json!("Preset\n\nSys")
    );
    // headContext adds "\n<head>\n" (Kotlin appendLine().appendLine(head)).
    assert_eq!(
        request("HEAD", Value::Null, Value::Null)["anthropicSystem"],
        json!("Preset\n\nSys\nHEAD\n")
    );
    // modelSwitch adds "\n<context>\n" (even for an empty string).
    assert_eq!(
        request("", json!("SWITCH"), Value::Null)["anthropicSystem"],
        json!("Preset\n\nSys\nSWITCH\n")
    );
    assert_eq!(
        request("", json!(""), Value::Null)["anthropicSystem"],
        json!("Preset\n\nSys\n\n")
    );
    // Recap: blank before recap (only when non-empty), intro + summary raw.
    assert_eq!(
        request("   ", Value::Null, json!("  "))["anthropicSystem"],
        json!("Preset\n\nSys")
    );
    assert_eq!(
        request("   ", Value::Null, json!("SUMMARY"))["anthropicSystem"],
        json!("Preset\n\nSys\n\nRECAP:SUMMARY")
    );
    // head + recap: head ends with "\n", recap prepends "\n\n" => three newlines.
    assert_eq!(
        request("HEAD", Value::Null, json!("SUMMARY"))["anthropicSystem"],
        json!("Preset\n\nSys\nHEAD\n\n\nRECAP:SUMMARY")
    );
    // head + modelSwitch: head "\n" + modelSwitch "\n" + "\n" => two newlines.
    assert_eq!(
        request("HEAD", json!("SWITCH"), Value::Null)["anthropicSystem"],
        json!("Preset\n\nSys\nHEAD\n\nSWITCH\n")
    );
    // modelSwitch + recap: switch "\n" + recap "\n\n" => three newlines.
    assert_eq!(
        request("   ", json!("SWITCH"), json!("SUMMARY"))["anthropicSystem"],
        json!("Preset\n\nSys\nSWITCH\n\n\nRECAP:SUMMARY")
    );
    // All blocks together.
    assert_eq!(
        request("HEAD", json!("SWITCH"), json!("SUMMARY"))["anthropicSystem"],
        json!("Preset\n\nSys\nHEAD\n\nSWITCH\n\n\nRECAP:SUMMARY")
    );
    // Empty composed prompt + recap: no leading separator.
    let value = plan_value(json!({
        "protocol": "ANTHROPIC",
        "recapIntro": "RECAP:",
        "summary": "SUMMARY",
        "messages": []
    }));
    assert_eq!(value["anthropicSystem"], json!("RECAP:SUMMARY"));
    // Empty composed prompt + head: head block starts with the newline.
    let value = plan_value(json!({
        "protocol": "ANTHROPIC",
        "headContext": "HEAD",
        "messages": []
    }));
    assert_eq!(value["anthropicSystem"], json!("\nHEAD\n"));
}

#[test]
fn openai_system_blocks_keep_order_and_blank_rules() {
    let value = plan_value(json!({
        "protocol": "OPENAI",
        "presets": [{"id": "p1", "content": "Preset"}],
        "enabledPresetIds": ["p1"],
        "systemPrompt": "Sys",
        "banEnglishThinking": false,
        "research": "  RESEARCH  ",
        "modelSwitchContext": "SWITCH",
        "recapIntro": "RECAP:",
        "summary": "SUMMARY",
        "messages": []
    }));
    assert_eq!(
        value["systemBlocks"],
        json!([
            {"role": "system", "kind": "research", "text": "  RESEARCH  "},
            {"role": "system", "kind": "modelSwitch", "text": "SWITCH"},
            {"role": "system", "kind": "system", "text": "Preset\n\nSys"},
            {"role": "system", "kind": "recap", "text": "RECAP:SUMMARY"}
        ])
    );

    // Blank research, null switch, blank composed and blank summary leave no blocks.
    let value = plan_value(json!({
        "protocol": "OPENAI",
        "research": "   ",
        "modelSwitchContext": null,
        "systemPrompt": "  ",
        "summary": "  ",
        "messages": []
    }));
    assert_eq!(value["systemBlocks"], json!([]));

    // A non-null empty model-switch context is still emitted (Kotlin `?.let`).
    let value = plan_value(json!({
        "protocol": "OPENAI_RESPONSES",
        "modelSwitchContext": "",
        "messages": []
    }));
    assert_eq!(
        value["systemBlocks"],
        json!([{"role": "system", "kind": "modelSwitch", "text": ""}])
    );
}

#[test]
fn messages_filter_unsendable_and_inject_memory_only_into_the_latest_user() {
    let value = plan_value(json!({
        "protocol": "OPENAI",
        "memoryText": "MEMORY",
        "messages": [
            user_message("u1", "first", true),
            assistant_message("a1", "answer", true),
            user_message("u2", "second", true),
            assistant_message("a2", "", false)
        ]
    }));
    assert_eq!(
        value["messages"],
        json!([
            {"id": "u1", "role": "user", "text": "first", "hasAttachments": false},
            {"id": "a1", "role": "assistant", "text": "answer", "hasAttachments": false},
            {"id": "u2", "role": "user", "text": "MEMORY\n\nsecond", "hasAttachments": false}
        ])
    );
    assert_eq!(value["hasUser"], json!(true));
    assert_eq!(value["memoryMessageId"], json!("u2"));
    assert_eq!(value["memoryPrefix"], json!("MEMORY\n\n"));

    // The latest user is unsendable: memory targets it, but it is filtered out,
    // so no earlier user message receives the memory prefix.
    let value = plan_value(json!({
        "protocol": "OPENAI",
        "memoryText": "MEMORY",
        "messages": [
            user_message("u1", "first", true),
            assistant_message("a1", "answer", true),
            user_message("u2", "", false)
        ]
    }));
    assert_eq!(value["memoryMessageId"], json!("u2"));
    assert_eq!(
        value["messages"],
        json!([
            {"id": "u1", "role": "user", "text": "first", "hasAttachments": false},
            {"id": "a1", "role": "assistant", "text": "answer", "hasAttachments": false}
        ])
    );

    // Blank memory text: prefix is empty and nothing is prepended; target is
    // still reported for callers that apply the rule themselves.
    let value = plan_value(json!({
        "protocol": "OPENAI",
        "memoryText": "   ",
        "messages": [user_message("u1", "first", true)]
    }));
    assert_eq!(value["memoryPrefix"], json!(""));
    assert_eq!(value["messages"][0]["text"], json!("first"));
    assert_eq!(value["memoryMessageId"], json!("u1"));

    // No user message: hasUser false (host raises error_no_sendable_messages).
    let value = plan_value(json!({
        "protocol": "OPENAI",
        "messages": [assistant_message("a1", "answer", true)]
    }));
    assert_eq!(value["hasUser"], json!(false));
    assert_eq!(value["memoryMessageId"], Value::Null);
    assert_eq!(value["messages"].as_array().unwrap().len(), 1);

    // Attachments only apply to user messages; memory does not alter hasAttachments.
    let value = plan_value(json!({
        "protocol": "OPENAI",
        "memoryText": "MEMORY",
        "messages": [{
            "id": "u1", "role": "user", "content": "look", "sendable": true, "hasAttachments": true
        }]
    }));
    assert_eq!(
        value["messages"][0],
        json!({"id": "u1", "role": "user", "text": "MEMORY\n\nlook", "hasAttachments": true})
    );
}

#[test]
fn anthropic_path_can_read_memory_target_and_prefix_from_the_same_plan() {
    // Anthropic passes every prepared message with sendable=true; messages are
    // not filtered by the host, but the memory target/prefix follow the same rule.
    let value = plan_value(json!({
        "protocol": "ANTHROPIC",
        "memoryText": "MEMORY",
        "messages": [
            assistant_message("a0", "earlier", true),
            user_message("u1", "first", true),
            assistant_message("a1", "answer", true),
            user_message("u2", "second", true)
        ]
    }));
    assert_eq!(value["memoryMessageId"], json!("u2"));
    assert_eq!(value["memoryPrefix"], json!("MEMORY\n\n"));
    assert_eq!(
        value["messages"][3]["text"],
        json!("MEMORY\n\nsecond")
    );
}

#[test]
fn tail_note_flags_branch_on_anthropic_plus_official_deepseek() {
    let flags = |protocol: &str, official: bool| {
        let value = plan_value(json!({
            "protocol": protocol,
            "officialDeepSeek": official,
            "messages": []
        }));
        value["tailNote"].clone()
    };
    let default = json!({"includeDate": true, "includeWeekday": true, "dateFromReminder": false});
    let official_anthropic =
        json!({"includeDate": false, "includeWeekday": false, "dateFromReminder": true});
    assert_eq!(flags("ANTHROPIC", true), official_anthropic);
    assert_eq!(flags("ANTHROPIC", false), default);
    // OpenAI/Responses always use the default flags, even on the official domain.
    assert_eq!(flags("OPENAI", true), default);
    assert_eq!(flags("OPENAI_RESPONSES", true), default);
}

#[test]
fn plan_rejects_missing_unknown_protocols_and_malformed_requests() {
    assert_eq!(plan("not json"), None);
    assert_eq!(plan("[]"), None);
    assert_eq!(plan("{}"), None);
    assert_eq!(plan(&json!({"protocol": "GEMINI"}).to_string()), None);
    assert_eq!(plan(&json!({"protocol": "openai"}).to_string()), None);
    // Wrong field types are rejected instead of being silently coerced.
    assert_eq!(
        plan(&json!({"protocol": "OPENAI", "messages": "oops"}).to_string()),
        None
    );
    assert_eq!(
        plan(&json!({"protocol": "OPENAI", "messages": [{"role": 1}]}).to_string()),
        None
    );
}

#[test]
fn openai_instructions_follow_the_fixed_turn_order() {
    let all = instructions_value(json!({
        "roles": ["system", "user", "assistant", "user"],
        "independentWeb": true,
        "webToolCompleted": true,
        "imageToolCompleted": true,
        "agentStateInstruction": "STATE",
        "generateImageTool": true,
        "serverSearchEnabled": true,
        "automaticSearch": true,
        "turnContextNote": "NOTE"
    }));
    assert_eq!(
        all["instructions"],
        json!([
            tool_definitions::WEB_TOOL_INSTRUCTION,
            tool_definitions::IMAGE_ANSWER_INSTRUCTION,
            "STATE",
            tool_definitions::IMAGE_TOOL_INSTRUCTION,
            tool_definitions::SERVER_SEARCH_INSTRUCTION,
            "NOTE"
        ])
    );
    assert_eq!(all["insertIndex"], json!(3));

    // independentWeb wins over webToolCompleted; automatic search alone enables
    // the server-search instruction; blank state/note are omitted.
    let partial = instructions_value(json!({
        "roles": ["user", "assistant"],
        "independentWeb": false,
        "webToolCompleted": true,
        "imageToolCompleted": false,
        "agentStateInstruction": "   ",
        "generateImageTool": false,
        "serverSearchEnabled": false,
        "automaticSearch": true,
        "turnContextNote": " "
    }));
    assert_eq!(
        partial["instructions"],
        json!([
            tool_definitions::WEB_ANSWER_INSTRUCTION,
            tool_definitions::SERVER_SEARCH_INSTRUCTION
        ])
    );
    assert_eq!(partial["insertIndex"], json!(0));

    // No user message: insert at the end.
    let no_user = instructions_value(json!({
        "roles": ["assistant"],
        "turnContextNote": "NOTE"
    }));
    assert_eq!(no_user["instructions"], json!(["NOTE"]));
    assert_eq!(no_user["insertIndex"], json!(1));

    // No instructions at all: index still points at the latest user position.
    let empty = instructions_value(json!({"roles": ["user", "assistant", "user"]}));
    assert_eq!(empty["instructions"], json!([]));
    assert_eq!(empty["insertIndex"], json!(2));

    assert_eq!(openai_instructions_plan("not json"), None);
    assert_eq!(openai_instructions_plan("[]"), None);
    assert_eq!(
        openai_instructions_plan(&json!({"roles": "user"}).to_string()),
        None
    );
}

fn g4_request(api_style: &str, thinking: bool, tools: bool, messages: Value) -> Value {
    json!({
        "protocol": "OPENAI",
        "messages": messages,
        "apiStyle": api_style,
        "thinkingEnabled": thinking,
        "toolsWouldBeOffered": tools
    })
}

fn assistant_think(id: &str, content: &str, sendable: bool, reasoning: Value, timeline: Value) -> Value {
    json!({
        "id": id,
        "role": "assistant",
        "content": content,
        "sendable": sendable,
        "hasAttachments": false,
        "reasoning": reasoning,
        "timeline": timeline
    })
}

#[test]
fn g4_plan_replays_own_thinking_or_reasoning_and_flags_missing_history() {
    let own_timeline = json!([
        {"type": "thinking", "thinking": "own "},
        {"type": "text", "text": "answer"},
        {"type": "thinking", "thinking": "chain"}
    ]);
    let inherited_only = json!([
        {"type": "thinking", "thinking": "old chain", "inherited": true},
        {"type": "text", "text": "edited answer"}
    ]);
    let messages = json!([
        user_message("u1", "question", true),
        assistant_think("a1", "answer one", true, json!("legacy"), json!(own_timeline.to_string())),
        assistant_think("a2", "answer two", true, json!("fallback reasoning"), Value::Null),
        assistant_think("a3", "edited answer", true, json!("old chain (inherited)"), json!(inherited_only.to_string())),
        assistant_think("a4", "not sent", false, Value::Null, Value::Null),
        user_message("u2", "next", true)
    ]);

    let value = plan_value(g4_request("OPENAI", true, true, messages));
    assert_eq!(
        value["reasoningByMessageId"],
        json!({"a1": "own chain", "a2": "fallback reasoning"})
    );
    assert_eq!(value["sendableAssistantIds"], json!(["a1", "a2", "a3"]));
    assert_eq!(value["missingReasoningIds"], json!(["a3"]));
    assert_eq!(value["toolsDisabled"], json!(true));
    assert_eq!(value["replayReasoning"], json!(false));

    // All sendable assistant turns have replayable reasoning: replay is allowed
    // and the guard does not disable tools.
    let complete = json!([
        user_message("u1", "question", true),
        assistant_think("a1", "answer", true, json!("r1"), Value::Null),
        user_message("u2", "next", true)
    ]);
    let ok = plan_value(g4_request("OPENAI", true, true, complete));
    assert_eq!(ok["reasoningByMessageId"], json!({"a1": "r1"}));
    assert_eq!(ok["missingReasoningIds"], json!([]));
    assert_eq!(ok["toolsDisabled"], json!(false));
    assert_eq!(ok["replayReasoning"], json!(true));

    // A malformed timeline falls back to the persisted reasoning text.
    let bad_timeline = json!([
        user_message("u1", "q", true),
        assistant_think("a1", "answer", true, json!("r2"), json!("not-json")),
        user_message("u2", "next", true)
    ]);
    let fallback = plan_value(g4_request("OPENAI", true, true, bad_timeline));
    assert_eq!(fallback["reasoningByMessageId"], json!({"a1": "r2"}));
    assert_eq!(fallback["toolsDisabled"], json!(false));
}

#[test]
fn g4_plan_is_inactive_outside_openai_chat_completions_or_without_thinking_tools() {
    let missing = json!([
        user_message("u1", "q", true),
        assistant_think("a1", "answer", true, Value::Null, Value::Null),
        user_message("u2", "next", true)
    ]);
    for style in ["OPENAI_RESPONSES", "ANTHROPIC", ""] {
        let value = plan_value(g4_request(style, true, true, missing.clone()));
        assert_eq!(value["reasoningByMessageId"], json!({}), "style={style}");
        assert_eq!(value["sendableAssistantIds"], json!([]), "style={style}");
        assert_eq!(value["missingReasoningIds"], json!([]), "style={style}");
        assert_eq!(value["toolsDisabled"], json!(false), "style={style}");
        assert_eq!(value["replayReasoning"], json!(false), "style={style}");
    }
    // Thinking off or no tools offered: reasoning is still extracted for OpenAI,
    // but historical reasoning_content is not replayed and tools are not disabled.
    for (thinking, tools) in [(false, true), (true, false)] {
        let value = plan_value(g4_request("OPENAI", thinking, tools, missing.clone()));
        assert_eq!(value["reasoningByMessageId"], json!({}), "thinking={thinking} tools={tools}");
        assert_eq!(value["missingReasoningIds"], json!([]));
        assert_eq!(value["toolsDisabled"], json!(false));
        assert_eq!(value["replayReasoning"], json!(false));
    }
    // A complete history still does not trigger replay when tools are not offered.
    let complete = json!([
        user_message("u1", "q", true),
        assistant_think("a1", "answer", true, json!("r"), Value::Null),
        user_message("u2", "next", true)
    ]);
    let value = plan_value(g4_request("OPENAI", true, false, complete));
    assert_eq!(value["reasoningByMessageId"], json!({"a1": "r"}));
    assert_eq!(value["replayReasoning"], json!(false));
}

#[test]
fn memory_history_replays_saved_prefixes_and_keeps_previous_turns_stable() {
    // Turn 1: the latest user gets the current memory prefix.
    let first = plan_value(json!({
        "protocol": "OPENAI",
        "memoryText": "M1",
        "messages": [user_message("u1", "first", true)]
    }));
    assert_eq!(first["messages"][0]["text"], json!("M1\n\nfirst"));
    assert_eq!(
        first["memoryPrefixes"],
        json!([{"messageId": "u1", "prefix": "M1\n\n"}])
    );

    // Turn 2: u1 replays the M1 it was sent with (not the new M2); u2 gets M2.
    let second = plan_value(json!({
        "protocol": "OPENAI",
        "memoryText": "M2",
        "memoryHistory": [{"messageId": "u1", "text": "M1"}],
        "messages": [
            user_message("u1", "first", true),
            assistant_message("a1", "answer", true),
            user_message("u2", "second", true)
        ]
    }));
    assert_eq!(second["messages"][0]["text"], json!("M1\n\nfirst"));
    assert_eq!(second["messages"][2]["text"], json!("M2\n\nsecond"));
    assert_eq!(
        second["memoryPrefixes"],
        json!([
            {"messageId": "u1", "prefix": "M1\n\n"},
            {"messageId": "u2", "prefix": "M2\n\n"}
        ])
    );
    assert_eq!(second["memoryMessageId"], json!("u2"));
    assert_eq!(second["memoryPrefix"], json!("M2\n\n"));

    // Turn 3: u1/u2 stay byte-identical to turn 2 (cache prefix survives); only
    // the new u3 takes the current M3.
    let third = plan_value(json!({
        "protocol": "OPENAI",
        "memoryText": "M3",
        "memoryHistory": [
            {"messageId": "u1", "text": "M1"},
            {"messageId": "u2", "text": "M2"}
        ],
        "messages": [
            user_message("u1", "first", true),
            assistant_message("a1", "answer", true),
            user_message("u2", "second", true),
            assistant_message("a2", "reply", true),
            user_message("u3", "third", true)
        ]
    }));
    assert_eq!(third["messages"][0]["text"], second["messages"][0]["text"]);
    assert_eq!(third["messages"][2]["text"], second["messages"][2]["text"]);
    assert_eq!(third["messages"][4]["text"], json!("M3\n\nthird"));
    assert_eq!(third["memoryMessageId"], json!("u3"));
    assert_eq!(third["memoryPrefix"], json!("M3\n\n"));

    // Retry / re-send of the same latest user after memory changed: the latest
    // always uses the current memory text (no stale replay on the active turn).
    let retry = plan_value(json!({
        "protocol": "ANTHROPIC",
        "memoryText": "M-new",
        "memoryHistory": [{"messageId": "u2", "text": "M2"}],
        "messages": [
            user_message("u1", "first", true),
            assistant_message("a1", "answer", true),
            user_message("u2", "second", true)
        ]
    }));
    assert_eq!(retry["messages"][2]["text"], json!("M-new\n\nsecond"));
    assert_eq!(retry["memoryMessageId"], json!("u2"));
    assert_eq!(retry["memoryPrefix"], json!("M-new\n\n"));
    assert_eq!(
        retry["memoryPrefixes"],
        json!([{"messageId": "u2", "prefix": "M-new\n\n"}])
    );

    // Blank persisted memory is ignored: older user gets no prefix, latest uses current.
    let blank = plan_value(json!({
        "protocol": "OPENAI",
        "memoryText": "M3",
        "memoryHistory": [{"messageId": "u1", "text": "   "}],
        "messages": [
            user_message("u1", "first", true),
            assistant_message("a1", "answer", true),
            user_message("u2", "second", true)
        ]
    }));
    assert_eq!(blank["messages"][0]["text"], json!("first"));
    assert_eq!(blank["messages"][2]["text"], json!("M3\n\nsecond"));
    assert_eq!(
        blank["memoryPrefixes"],
        json!([{"messageId": "u2", "prefix": "M3\n\n"}])
    );
}
