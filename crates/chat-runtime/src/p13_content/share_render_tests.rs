use super::*;

fn plan_value(request: Value) -> Value {
    let raw = plan(&request.to_string()).expect("valid render request");
    serde_json::from_str(&raw).expect("plan json")
}

fn assistant() -> Value {
    json!({"op": "imageText", "content": "Answer", "assistant": true, "hideReasoning": false})
}

fn chunk_request(text: &str, limit: i64, protected: Value) -> Value {
    json!({
        "op": "boundedChunks",
        "text": text,
        "limit": limit,
        "protected": protected,
    })
}

fn chunks(result: &Value) -> Vec<String> {
    result["chunks"]
        .as_array()
        .expect("chunks array")
        .iter()
        .map(|chunk| chunk.as_str().expect("chunk string").to_string())
        .collect()
}

fn chunk_text(text: &str, limit: i64) -> Vec<String> {
    chunks(&plan_value(chunk_request(text, limit, json!([]))))
}

// ── Former Rust share_render_tests.rs (6 tests) ─────────────────────────────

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
    // `assistant`/`hideReasoning`/`content` all default when omitted.
    assert_eq!(
        plan_value(json!({"op": "imageText"}))["items"],
        json!([{"text": "", "reasoning": false}])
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
    let result_chunks = chunks(&result);
    assert_eq!(result_chunks.concat(), source);
    assert!(result_chunks.iter().all(|chunk| {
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

// ── Strict decoding: parity with ChatUiJsonSupport / ShareRenderPlan.kt ─────

#[test]
fn strict_json_decode_rejects_quoted_numbers_booleans_nulls_and_wrong_shapes() {
    let bad_cases = [
        "",
        "null",
        "[]",
        "42",
        "\"imageText\"",
        "{bad",
        r#"{"op":5}"#,
        r#"{"op":true}"#,
        r#"{"op":null}"#,
        r#"{"op":["imageText"]}"#,
        // Quoted/fractional/boolean numbers where i64 is required.
        r#"{"op":"boundedChunks","text":"x","limit":"2"}"#,
        r#"{"op":"boundedChunks","text":"x","limit":true}"#,
        r#"{"op":"boundedChunks","text":"x","limit":2.0}"#,
        r#"{"op":"boundedChunks","text":"x","limit":null}"#,
        r#"{"op":"boundedChunks","text":"x","limit":{}}"#,
        r#"{"op":"boundedChunks","text":"x","limit":[]}"#,
        // Wrong string/bool types for imageText fields.
        r#"{"op":"imageText","content":5}"#,
        r#"{"op":"imageText","content":null}"#,
        r#"{"op":"imageText","content":"a","assistant":"true"}"#,
        r#"{"op":"imageText","content":"a","assistant":1}"#,
        r#"{"op":"imageText","content":"a","hideReasoning":"false"}"#,
        r#"{"op":"imageText","content":"a","hideReasoning":null}"#,
        r#"{"op":"imageText","content":"a","reasoning":5}"#,
        r#"{"op":"imageText","content":"a","timeline":{}}"#,
        r#"{"op":"imageText","content":"a","timeline":null}"#,
        r#"{"op":"imageText","content":"a","timeline":"x"}"#,
        // Protected ranges are Vec<ProtectedRange>: null/wrong element types
        // are errors, but a missing first/last defaults to 0.
        r#"{"op":"boundedChunks","text":"x","limit":2,"protected":null}"#,
        r#"{"op":"boundedChunks","text":"x","limit":2,"protected":"x"}"#,
        r#"{"op":"boundedChunks","text":"x","limit":2,"protected":[1]}"#,
        r#"{"op":"boundedChunks","text":"x","limit":2,"protected":[null]}"#,
        r#"{"op":"boundedChunks","text":"x","limit":2,"protected":[{"first":"0","last":1}]}"#,
        r#"{"op":"boundedChunks","text":"x","limit":2,"protected":[{"first":0,"last":1.5}]}"#,
        r#"{"op":"boundedChunks","text":"x","limit":2,"protected":[{"first":0,"last":true}]}"#,
        // Text is Option<String>: wrong type rejected, null/missing allowed.
        r#"{"op":"boundedChunks","text":5,"limit":2}"#,
        r#"{"op":"boundedChunks","text":true,"limit":2}"#,
        // Root must be an object; positional struct arrays are not accepted.
        r#"["imageText","Answer"]"#,
        r#"["boundedChunks","x",2]"#,
    ];
    for bad in bad_cases {
        assert!(plan(bad).is_none(), "bad render request accepted: {bad}");
    }

    assert!(plan("{}").is_none());
    // Explicit null/missing text behaves like "".
    for request in [
        json!({"op": "boundedChunks", "text": null, "limit": 2}),
        json!({"op": "boundedChunks", "limit": 2}),
    ] {
        assert_eq!(chunks(&plan_value(request)), Vec::<String>::new());
    }
    // Missing op / unknown op fail closed.
    assert!(plan(r#"{"limit":2,"text":"x","protected":[]}"#).is_none());
    // A valid request with unknown extra fields is ignored and still plans.
    assert_eq!(
        plan_value(json!({
            "op": "imageText", "content": "Answer",
            "futureField": {"nested": true}
        }))["items"],
        json!([{"text": "Answer", "reasoning": false}])
    );
    // Non-string fields inside timeline blocks are ignored, not fatal.
    assert_eq!(
        plan_value(json!({
            "op": "imageText", "content": "Answer", "assistant": true, "hideReasoning": false,
            "timeline": [1, "x", null, {"type": 5, "text": "ignored"},
                         {"type": "text", "text": 5}, {"type": "thinking", "thinking": 5}]
        }))["items"],
        json!([{"text": "Answer", "reasoning": false}])
    );
}

#[test]
fn missing_first_last_in_protected_range_defaults_to_zero() {
    assert_eq!(
        chunks(&plan_value(
            json!({"op":"boundedChunks","text":"abcdefghij","limit":4,"protected":[{"last":5}]})
        )),
        vec!["abcdef", "ghij"]
    );
    // Missing last defaults to 0; a range ending at 0 is already past.
    assert_eq!(
        chunks(&plan_value(
            json!({"op":"boundedChunks","text":"abcdefghij","limit":4,"protected":[{"first":4}]})
        )),
        vec!["abcd", "efgh", "ij"]
    );
    assert_eq!(
        chunks(&plan_value(
            json!({"op":"boundedChunks","text":"abcdefghij","limit":4,"protected":[{"first":0}]})
        )),
        vec!["abcd", "efgh", "ij"]
    );
}

// ── Chunker boundaries (ported from ShareRenderBlocksTest.kt) ───────────────

#[test]
fn chunker_boundaries_newlines_protected_ranges_and_empty_text() {
    // Empty/absent text yields no chunks; missing/small limits fail closed.
    assert!(chunk_text("", 10).is_empty());
    assert!(plan(r#"{"op":"boundedChunks"}"#).is_none());
    for limit in [-5_i64, -1, 0, 1] {
        assert!(
            plan(&json!({"op":"boundedChunks","text":"x","limit":limit}).to_string()).is_none(),
            "limit={limit}"
        );
    }

    // A newline exactly at start + limit/2 is not "past the midpoint".
    assert_eq!(chunk_text("abc\ndefghij", 6), vec!["abc\nde", "fghij"]);
    assert_eq!(chunk_text("abcd\nefghij", 6), vec!["abcd\n", "efghij"]);
    // Last newline in the window wins when several are past the midpoint.
    assert_eq!(
        chunk_text("abcde\nf\nghijkl", 10),
        vec!["abcde\nf\n", "ghijkl"]
    );
    // A range already started before the window moves the cut past it.
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abcdefghij",
            4,
            json!([{"first": 0, "last": 5}])
        ))),
        vec!["abcdef", "ghij"]
    );
    // A range fully inside the window moves the cut before it.
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abcdefghij",
            6,
            json!([{"first": 4, "last": 7}])
        ))),
        vec!["abcd", "efghij"]
    );
    // Surrogate pair straddling the window end moves to the next chunk.
    assert_eq!(chunk_text("a😀b", 2), vec!["a", "😀", "b"]);
    // All content preserved for a long mixed string with emoji/CJK.
    let mixed = "line\nabc😀中文\n".repeat(500);
    let mixed_chunks = chunk_text(&mixed, 50);
    assert_eq!(mixed_chunks.concat(), mixed);
    assert!(mixed_chunks.iter().all(|chunk| {
        let units: Vec<u16> = chunk.encode_utf16().collect();
        units.len() <= 50
            && !(0xDC00..=0xDFFF).contains(units.first().unwrap())
            && !(0xD800..=0xDBFF).contains(units.last().unwrap())
    }));
}

#[test]
fn chunker_clamps_ranges_past_text_end_and_handles_negative_edges() {
    // A protected range starting in this window but running past the end is
    // clamped to the text length (Kotlin port safety fix; no out-of-range cut).
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abcdefghijklmnopqrst",
            8,
            json!([{"first": 0, "last": 100}])
        ))),
        vec!["abcdefghijklmnopqrst"]
    );
    // Normal behavior resumes once text remains after that oversized chunk.
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abcdefghijklmnopqrst",
            8,
            json!([{"first": 0, "last": 19}])
        ))),
        vec!["abcdefghijklmnopqrst"]
    );
    // Ranges ending before the current window are skipped while a later range
    // still protects its own window.
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abcdefghijklmnopqrst",
            8,
            json!([{"first": 0, "last": 5}, {"first": 17, "last": 19}])
        )))
        ,
        vec!["abcdefgh", "ijklmnop", "qrst"]
    );
    // Negative `last` is already before the window and has no effect.
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abcdefghij",
            4,
            json!([{"first": 0, "last": -5}])
        ))),
        vec!["abcd", "efgh", "ij"]
    );
    // Range that begins later and is not reached until its window.
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abcdefghij",
            4,
            json!([{"first": 6, "last": 8}])
        ))),
        vec!["abcd", "ef", "ghij"]
    );
}

#[test]
fn chunker_handles_huge_limits_surrogates_and_lossless_default_sized_inputs() {
    // A limit above the text length returns the whole text in one chunk even
    // when protected ranges are present (no arithmetic overflow / range panic).
    assert_eq!(chunk_text("abc😀中文", i64::MAX), vec!["abc😀中文"]);
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abc😀中文",
            i64::MAX,
            json!([{"first": 1, "last": i64::MAX}])
        ))),
        vec!["abc😀中文"]
    );
    // Default wrapper limit (6000) measured in UTF-16 code units.
    let long = "中文😀\n".repeat(5_000);
    let long_chunks = chunk_text(&long, 6_000);
    assert_eq!(long_chunks.concat(), long);
    assert!(long_chunks
        .iter()
        .all(|chunk| chunk.encode_utf16().count() <= 6_000));
    // A low surrogate at a cut boundary is never the first unit of a chunk,
    // and a high surrogate is never the last unit (UTF-16 cursor walk).
    let source = "😀😀😀a😀b😀😀";
    for limit in 2..=9 {
        let parts = chunk_text(source, limit);
        assert_eq!(parts.concat(), source, "limit={limit}");
        for part in &parts {
            let units: Vec<u16> = part.encode_utf16().collect();
            assert!(units.len() <= limit as usize, "limit={limit}");
            assert!(!(0xDC00..=0xDFFF).contains(units.first().unwrap()));
            assert!(!(0xD800..=0xDBFF).contains(units.last().unwrap()));
        }
    }
    // Pathological `protected.last == i64::MAX`: Kotlin's Long overflow makes
    // the range cut fall back to the normal window. Without a surrogate there
    // the chunks match Kotlin exactly; when that window ends inside a pair the
    // Rust fallback moves the cut one unit earlier instead of emitting a lone
    // surrogate (which Kotlin's JSON encoder would corrupt anyway).
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "abc",
            2,
            json!([{"first": 0, "last": i64::MAX}])
        ))),
        vec!["ab", "c"]
    );
    assert_eq!(
        chunks(&plan_value(chunk_request(
            "a😀b",
            2,
            json!([{"first": 0, "last": i64::MAX}])
        ))),
        vec!["a", "😀", "b"]
    );
}

// ── Kotlin/Java whitespace parity + section rule ───────────────────────────

#[test]
fn image_text_blank_checks_follow_kotlin_java_whitespace_semantics() {
    // U+0085 and zero-width/BOM characters are NOT Kotlin whitespace, so they
    // are non-blank. (U+0085 is a known Rust-vs-Kotlin difference.)
    for non_blank in ["\u{0085}", "\u{200B}", "\u{FEFF}"] {
        let request = json!({
            "op": "imageText", "content": "Answer", "assistant": true,
            "hideReasoning": false, "reasoning": non_blank
        });
        assert_eq!(
            plan_value(request)["items"],
            json!([
                {"text": non_blank, "reasoning": true},
                {"text": "Answer", "reasoning": false}
            ]),
            "reasoning={non_blank:?}"
        );
    }
    // Kotlin trims NBSP/U+2007/U+202F (space separators) as well as U+001C..1F
    // (Java whitespace), so these legacy reasonings are blank and omitted.
    for blank in [
        "\u{00A0}",
        "\u{2007}",
        "\u{202F}",
        "\u{001C}",
        "\u{001D}",
        "\u{001E}",
        "\u{001F}",
        " \t\n\r\u{000B}\u{000C}",
    ] {
        let request = json!({
            "op": "imageText", "content": "Answer", "assistant": true,
            "hideReasoning": false, "reasoning": blank
        });
        assert_eq!(
            plan_value(request)["items"],
            json!([{"text": "Answer", "reasoning": false}]),
            "reasoning={blank:?}"
        );
    }
    // NBSP-only timeline thinking is blank in Kotlin, so the legacy fallback is
    // used and the blank block is dropped.
    let nbsp_timeline = plan_value(json!({
        "op": "imageText", "content": "Answer", "assistant": true, "hideReasoning": false,
        "reasoning": "Legacy", "timeline": [{"type": "thinking", "thinking": "\u{00A0}"}]
    }));
    assert_eq!(
        nbsp_timeline["items"],
        json!([
            {"text": "Legacy", "reasoning": true},
            {"text": "Answer", "reasoning": false}
        ])
    );
    // U+0085-only timeline thinking is non-blank in Kotlin: it blocks the legacy
    // fallback and is emitted verbatim.
    let nel_timeline = plan_value(json!({
        "op": "imageText", "content": "Answer", "assistant": true, "hideReasoning": false,
        "reasoning": "Legacy", "timeline": [{"type": "thinking", "thinking": "\u{0085}"}]
    }));
    assert_eq!(
        nel_timeline["items"],
        json!([
            {"text": "\u{0085}", "reasoning": true},
            {"text": "Answer", "reasoning": false}
        ])
    );
    // U+001C-only timeline thinking is blank, so the legacy fallback is used.
    let control_timeline = plan_value(json!({
        "op": "imageText", "content": "Answer", "assistant": true, "hideReasoning": false,
        "reasoning": "Legacy", "timeline": [{"type": "thinking", "thinking": "\u{001C}"}]
    }));
    assert_eq!(
        control_timeline["items"],
        json!([
            {"text": "Legacy", "reasoning": true},
            {"text": "Answer", "reasoning": false}
        ])
    );
}

#[test]
fn section_uses_markdown_truth_table() {
    for user in [false, true] {
        for excerpt in [false, true] {
            for reasoning in [false, true] {
                assert_eq!(
                    section_uses_markdown(user, excerpt, reasoning),
                    !reasoning && (!user || excerpt),
                    "user={user} excerpt={excerpt} reasoning={reasoning}"
                );
            }
        }
    }
    // Explicit semantics checked against MessageShareTest vectors.
    assert!(section_uses_markdown(false, true, false));
    assert!(!section_uses_markdown(true, false, false));
    assert!(!section_uses_markdown(false, true, true));
    assert!(section_uses_markdown(false, false, false));
    assert!(section_uses_markdown(true, true, false));
}
