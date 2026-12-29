use super::*;

fn attachment(role: &str, name: &str, mime: &str, data: &str) -> Value {
    json!({
        "kind": role, "name": name, "mime": mime, "data": data
    })
}

fn user_param_value(request: Value) -> Value {
    let raw = plan(&request.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

#[test]
fn text_attachments_build_prompt_blocks_and_plain_text_fallback() {
    let result = user_param_value(json!({
        "op": "userParam", "includeAttachments": true,
        "content": "  question  ",
        "attachments": [
            attachment("TEXT", "a.txt", "text/plain", "body-a"),
            attachment("TEXT", "b.txt", "text/plain", "body-b\n")
        ]
    }));
    assert_eq!(
        result["content"],
        json!("question  \n\n<<<附件开始：a.txt>>>\nbody-a\n<<<附件结束：a.txt>>>\n\n\n<<<附件开始：b.txt>>>\nbody-b\n<<<附件结束：b.txt>>>")
    );
    assert_eq!(
        user_param_value(json!({
            "op": "userParam", "includeAttachments": false,
            "content": "hi",
            "attachments": [attachment("IMAGE", "x.png", "image/png", "AAAA")]
        }))["content"],
        json!("hi")
    );
    assert_eq!(
        user_param_value(json!({
            "op": "userParam", "includeAttachments": true,
            "content": "hi", "attachments": [
                {"kind":"IMAGE","name":"r","mime":"image/png","data":""}
            ]
        }))["content"],
        json!("hi")
    );
}

#[test]
fn files_come_before_images_and_remote_images_use_image_type() {
    let result = user_param_value(json!({
        "op": "userParam", "includeAttachments": true,
        "content": "look",
        "attachments": [
            {"kind":"TEXT","name":"local","mime":"text/plain","data":""},
            {"kind":"IMAGE","name":"remote","mime":"image/png","data":"","fileId":"file-1","remoteImage":true},
            attachment("IMAGE", "pic.png", "image/jpg", "QUJD"),
            attachment("IMAGE", "empty.png", "image/png", " ")
        ]
    }));
    assert_eq!(
        result["content"],
        json!([
            {"type":"image","source":{"type":"file","file_id":"file-1"}},
            {"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"QUJD"}},
            {"type":"text","text":"look\n\n<<<附件开始：local>>>\n\n<<<附件结束：local>>>"}
        ])
    );
    // An attachment with both an image and a file id is emitted as a file first.
    let both = user_param_value(json!({
        "op": "userParam", "includeAttachments": true, "content": "",
        "attachments": [
            {"kind":"IMAGE","name":"both","mime":"image/png","data":"AAAA","fileId":"f-2"}
        ]
    }));
    assert_eq!(
        both["content"],
        json!([
            {"type":"document","source":{"type":"file","file_id":"f-2"}},
            {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AAAA"}}
        ])
    );
}

#[test]
fn text_block_and_cache_breakpoint_cover_arrays_primitives_and_objects() {
    let text = user_param_value(json!({"op":"textBlock","text":"hello"}));
    assert_eq!(text, json!({"type":"text","text":"hello"}));
    let empty = plan(&json!({"op":"textBlock","text":""}).to_string()).unwrap();
    assert_eq!(empty, "null");

    let primitive = user_param_value(json!({
        "op":"withCacheBreakpoint","value":"cached"
    }));
    assert_eq!(
        primitive,
        json!([{"type":"text","text":"cached","cache_control":{"type":"ephemeral"}}])
    );
    let array = user_param_value(json!({
        "op":"withCacheBreakpoint",
        "value":[{"type":"text","text":"a"},{"type":"image","source":{}}]
    }));
    assert_eq!(array[0], json!({"type":"text","text":"a"}));
    assert_eq!(
        array[1],
        json!({"type":"image","source":{},"cache_control":{"type":"ephemeral"}})
    );
    let object = user_param_value(json!({
        "op":"withCacheBreakpoint","value":{"type":"text","text":"single"}
    }));
    assert_eq!(object, json!({"type":"text","text":"single"}));
}

#[test]
fn inline_title_guard_counts_utf16_and_rejects_non_primitive_blocks() {
    let fits = user_param_value(json!({
        "op":"titleFitsInline","system":"s","contents":["abc", "def"]
    }));
    assert_eq!(fits["fits"], json!(true));
    let too_long = user_param_value(json!({
        "op":"titleFitsInline","system":"中".repeat(8_001),
        "contents":[]
    }));
    assert_eq!(too_long["fits"], json!(false));
    let blocks = user_param_value(json!({
        "op":"titleFitsInline","system":"s","contents":[[]]
    }));
    assert_eq!(blocks["fits"], json!(false));
    assert!(plan(&json!({"op":"nope"}).to_string()).is_none());
    assert!(plan("not json").is_none());
}

fn assistant_value(request: Value) -> Value {
    let raw = plan(&request.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

fn timeline_fixture() -> Value {
    json!([
        {"type":"text","text":"before "},
        {"type":"thinking","thinking":"reason","signature":"sig-1"},
        {"type":"search_result","toolUseId":"search-1","kind":"web_search","results":[{"url":"https://search"}]},
        {"type":"tool_use","id":"read-1","name":"open_page","kind":"read_link","action":"open","url":"https://example.com"},
        {"type":"fetch_result","toolUseId":"read-1","kind":"read_link","url":"https://example.com",
         "title":"Example","publishedAt":"2025-01-01","signature":"sig-2","failed":false},
        {"type":"text","text":" after"}
    ])
}

#[test]
fn assistant_content_keeps_only_text_for_empty_timeline_or_non_deepseek_targets() {
    let empty = assistant_value(json!({
        "op":"assistantContent","content":"plain","timeline":[]
    }));
    assert_eq!(empty, json!([{"type":"text","text":"plain"}]));
    let vanilla = assistant_value(json!({
        "op":"assistantContent","content":"plain",
        "timeline":timeline_fixture(),"deepSeekBlocks":false
    }));
    assert_eq!(vanilla, json!([{"type":"text","text":"plain"}]));
    let empty_content = assistant_value(json!({
        "op":"assistantContent","content":"","timeline":[]
    }));
    assert_eq!(empty_content, json!([]));
}

#[test]
fn assistant_content_filters_thinking_search_and_unsigned_read_links() {
    let without_thinking = assistant_value(json!({
        "op":"assistantContent","content":"ignored",
        "timeline":timeline_fixture(),"keepThinking":false,"deepSeekBlocks":true
    }));
    assert_eq!(
        without_thinking,
        json!([
            {"type":"text","text":"before "},
            {"type":"server_tool_use","id":"read-1","name":"open_page","kind":"read_link",
             "input":{"action":"open","url":"https://example.com"}},
            {"type":"web_fetch_tool_result","tool_use_id":"read-1","kind":"read_link",
             "content":{
                "type":"web_fetch_result","url":"https://example.com","title":"Example",
                "published_at":"2025-01-01",
                "content":{"type":"document","title":"Example",
                   "source":{"type":"text","media_type":"text/plain","data":""}}
             },"signature":"sig-2"},
            {"type":"text","text":" after"}
        ])
    );
    let with_thinking = assistant_value(json!({
        "op":"assistantContent","content":"ignored",
        "timeline":timeline_fixture(),"keepThinking":true,"deepSeekBlocks":true
    }));
    assert_eq!(
        with_thinking[1],
        json!({"type":"thinking","thinking":"reason","signature":"sig-1"})
    );
    let unsigned = assistant_value(json!({
        "op":"assistantContent","content":"ignored",
        "timeline":[
            {"type":"text","text":"kept"},
            {"type":"tool_use","id":"read-2","name":"open_page","kind":"read_link","action":"open","url":"https://u"},
            {"type":"fetch_result","toolUseId":"read-2","kind":"read_link","url":"https://u","signature":"  ","failed":false}
        ],
        "keepThinking":true,"deepSeekBlocks":true
    }));
    assert_eq!(unsigned, json!([{"type":"text","text":"kept"}]));
}

#[test]
fn signed_failed_fetch_result_emits_unavailable_error_content() {
    let failed = assistant_value(json!({
        "op":"assistantContent","content":"ignored",
        "timeline":[
            {"type":"tool_use","id":"read-3","name":"open_page","kind":"read_link","action":"open","url":"https://u"},
            {"type":"fetch_result","toolUseId":"read-3","kind":"read_link","url":"https://u",
             "signature":"sig-3","failed":true}
        ],
        "deepSeekBlocks":true
    }));
    assert_eq!(
        failed[1]["content"],
        json!({
            "type":"web_fetch_tool_result_error",
            "error_code":"unavailable"
        })
    );
    assert_eq!(failed[1]["signature"], json!("sig-3"));
}

#[test]
fn outgoing_tool_history_tokens_count_only_signed_read_links_for_allowed_model() {
    let timeline = json!([
        {"type":"search_result","toolUseId":"search","kind":"web_search","results":[]},
        {"type":"tool_use","id":"unsigned","name":"fetch","kind":"read_link","action":"read_link","url":"https://unsigned.example"},
        {"type":"fetch_result","toolUseId":"unsigned","kind":"read_link","url":"https://unsigned.example"},
        {"type":"tool_use","id":"signed","name":"fetch","kind":"read_link","action":"read_link","url":"https://signed.example"},
        {"type":"fetch_result","toolUseId":"signed","kind":"read_link","url":"https://signed.example",
         "title":"Signed page","signature":"signature"}
    ]);
    let request = json!({
        "op":"outgoingToolHistoryTokens","allowedModel":"deepseek-flash",
        "history":[{"model":"deepseek-flash","timelineJson":timeline.to_string()}]
    });
    let result = assistant_value(request);
    let tool_material = "fetch\nread_link\nread_link\nhttps://signed.example";
    let fetch_material = "signed\nread_link\nhttps://signed.example\nSigned page\n\n\n";
    let expected = 16
        + chat_core::estimate_tokens(tool_material) as i64
        + 32
        + chat_core::estimate_tokens(fetch_material) as i64;
    assert_eq!(result["tokens"], json!(expected));

    let other = assistant_value(json!({
        "op":"outgoingToolHistoryTokens","allowedModel":"other-model",
        "history":[{"model":"deepseek-flash","timelineJson":timeline.to_string()}]
    }));
    assert_eq!(other["tokens"], json!(0));
    let unrestricted = assistant_value(json!({
        "op":"outgoingToolHistoryTokens",
        "history":[
            {"model":"deepseek-flash","timelineJson":timeline.to_string()},
            {"timelineJson":"[]"}
        ]
    }));
    assert_eq!(unrestricted["tokens"], json!(expected));
}
