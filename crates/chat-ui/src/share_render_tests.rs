use super::*;

fn plan_value(request: Value) -> Value {
    let raw = plan(&request.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

fn assistant() -> Value {
    json!({"op": "imageText", "content": "Answer", "assistant": true, "hideReasoning": false})
}

#[test]
fn image_text_hides_reasoning_by_default_and_for_non_assistant() {
    let hidden = plan_value(json!({
        "op": "imageText", "content": "Answer", "assistant": true,
        "hideReasoning": true, "reasoning": "Legacy thought"
    }));
    assert_eq!(
        hidden["items"],
        json!([{"text": "Answer", "reasoning": false}])
    );
    let user = plan_value(json!({
        "op": "imageText", "content": "Answer", "assistant": false,
        "hideReasoning": false, "reasoning": "Legacy thought"
    }));
    assert_eq!(
        user["items"],
        json!([{"text": "Answer", "reasoning": false}])
    );
}

#[test]
fn image_text_falls_back_to_legacy_reasoning_only_when_timeline_thinking_is_missing_or_blank() {
    let mut legacy = assistant();
    legacy["reasoning"] = json!("Legacy thought");
    assert_eq!(
        plan_value(legacy.clone())["items"],
        json!([
            {"text": "Legacy thought", "reasoning": true},
            {"text": "Answer", "reasoning": false}
        ])
    );
    legacy["timeline"] = json!([
        {"type": "thinking", "thinking": " "},
        {"type": "text", "text": "Answer"}
    ]);
    assert_eq!(
        plan_value(legacy.clone())["items"],
        json!([
            {"text": "Legacy thought", "reasoning": true},
            {"text": "Answer", "reasoning": false}
        ])
    );
    legacy["timeline"] = json!([{"type": "thinking", "thinking": "Timeline thought"}]);
    assert_eq!(
        plan_value(legacy)["items"],
        json!([
            {"text": "Timeline thought", "reasoning": true},
            {"text": "Answer", "reasoning": false}
        ])
    );
}

#[test]
fn image_text_groups_adjacent_thinking_and_text_timeline_blocks_in_order() {
    let result = plan_value(json!({
        "op": "imageText", "content": "BeforeAfter", "assistant": true, "hideReasoning": false,
        "reasoning": "Ignored because timeline has thinking",
        "timeline": [
            {"type": "tool_use", "id": "t1"},
            {"type": "text", "text": "Before"},
            {"type": "thinking", "thinking": "First thought", "signature": "PRIVATE"},
            {"type": "thinking", "thinking": "Second thought"},
            {"type": "text", "text": ""},
            {"type": "text", "text": "After"}
        ]
    }));
    assert_eq!(
        result["items"],
        json!([
            {"text": "Before", "reasoning": false},
            {"text": "First thoughtSecond thought", "reasoning": true},
            {"text": "After", "reasoning": false}
        ])
    );
    assert!(!result.to_string().contains("PRIVATE"));
}

#[test]
fn bounded_chunks_are_lossless_bounded_and_keep_surrogate_pairs() {
    let source = "abc😀中文".repeat(3_000);
    let result = plan_value(json!({
        "op": "boundedChunks", "text": source, "limit": 100
    }));
    let chunks: Vec<String> = result["chunks"]
        .as_array()
        .unwrap()
        .iter()
        .map(|chunk| chunk.as_str().unwrap().to_string())
        .collect();
    assert_eq!(chunks.concat(), source);
    assert!(chunks.iter().all(|chunk| {
        let units: Vec<u16> = chunk.encode_utf16().collect();
        units.len() <= 100
            && !(0xDC00..=0xDFFF).contains(units.first().unwrap())
            && !(0xD800..=0xDBFF).contains(units.last().unwrap())
    }));
    assert!(plan(&json!({"op": "boundedChunks", "text": "x", "limit": 1}).to_string()).is_none());
}

#[test]
fn bounded_chunks_prefer_newlines_and_respect_protected_ranges() {
    let newline = plan_value(json!({
        "op": "boundedChunks", "text": "abcd\nefghij", "limit": 6
    }));
    assert_eq!(newline["chunks"], json!(["abcd\n", "efghij"]));

    let protected = plan_value(json!({
        "op": "boundedChunks", "text": "abcdefghij", "limit": 6,
        "protected": [{"first": 4, "last": 7}]
    }));
    assert_eq!(protected["chunks"], json!(["abcd", "efghij"]));
}

#[test]
fn malformed_render_requests_fail_closed() {
    assert!(plan("not json").is_none());
    assert!(plan(&json!({"op": "unknown"}).to_string()).is_none());
    assert!(plan(&json!({"op": "boundedChunks", "text": "x"}).to_string()).is_none());
}
