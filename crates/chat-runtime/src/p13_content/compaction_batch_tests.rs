use super::*;

fn session(window: i64, chunk_chars: i64, system: &str, harness: bool) -> Session {
    Session::new(
        &json!({
            "contextWindow": window,
            "system": system,
            "harnessBudget": harness,
            "maxChunkChars": 1_500_000,
            "maxSummaryChars": 262_144,
            "checkpoint": {
                "chunkChars": chunk_chars,
                "requestWindow": window
            }
        })
        .to_string(),
    )
    .unwrap()
}

fn call(session: &mut Session, request: Value) -> Value {
    serde_json::from_str(&session.apply_json(&request.to_string()).unwrap()).unwrap()
}

fn begin(session: &mut Session, total_chars: i64) -> Value {
    call(
        session,
        json!({"op": "beginLevel", "totalChars": total_chars}),
    )
}

fn next(session: &mut Session, pending: &str) -> Value {
    call(session, json!({"op": "nextRequest", "pending": pending}))
}

fn accept(session: &mut Session, summary: &str) -> Value {
    call(session, json!({"op": "accept", "summary": summary}))
}

fn fail(session: &mut Session, kind: &str, input_limit: i64) -> Value {
    call(
        session,
        json!({"op": "fail", "kind": kind, "inputLimit": input_limit}),
    )
}

fn finish(session: &mut Session) -> Value {
    call(session, json!({"op": "finishLevel"}))
}

#[test]
fn session_normalizes_legacy_size_and_window_at_start() {
    let normalized = Session::new(
        &json!({
            "contextWindow": 8192,
            "system": "s",
            "maxChunkChars": 1_000,
            "maxSummaryChars": 500,
            "checkpoint": {"chunkChars": 10, "requestWindow": 8192}
        })
        .to_string(),
    )
    .unwrap();
    let snapshot: Value = serde_json::from_str(&normalized.snapshot()).unwrap();
    assert_eq!(snapshot["chunkChars"], json!(1_000));
    assert_eq!(snapshot["requestWindow"], json!(8192));

    let rejected = Session::new(
        &json!({
            "contextWindow": 8192,
            "system": "s",
            "maxChunkChars": 1_000,
            "maxSummaryChars": 500,
            "checkpoint": {
                "chunkChars": 10,
                "requestWindow": 8192,
                "inputSizeRejected": true
            }
        })
        .to_string(),
    )
    .unwrap();
    let snapshot: Value = serde_json::from_str(&rejected.snapshot()).unwrap();
    assert_eq!(snapshot["chunkChars"], json!(10));
    assert!(
        Session::new(r#"{"contextWindow":0,"maxChunkChars":10,"maxSummaryChars":10}"#).is_none()
    );
}

#[test]
fn next_request_derives_output_budget_and_prefix_end() {
    let mut normal = session(1_000_000, 100_000, "system", false);
    begin(&mut normal, 10_000);
    let plan = next(&mut normal, &"中".repeat(1_000));
    let output = 667i64;
    assert_eq!(plan["outputTokens"], json!(output));
    assert_eq!(
        plan["inputBudget"],
        json!(1_000_000 * 95 / 100 - estimate_tokens("system") as i64 - 256 - output)
    );
    assert_eq!(plan["end"], json!(1_000));

    let mut more = session(65_536, 100_000, "s", false);
    let mut checkpoint = serde_json::from_str::<Value>(&more.snapshot()).unwrap();
    checkpoint["moreOutput"] = json!(true);
    // Recreate through the public constructor path with the serialized snapshot.
    let input = json!({
        "contextWindow": 65_536, "system": "s", "harnessBudget": false,
        "maxChunkChars": 100_000, "maxSummaryChars": 1000, "checkpoint": checkpoint
    });
    more = Session::new(&input.to_string()).unwrap();
    begin(&mut more, 10);
    assert_eq!(next(&mut more, "hello")["outputTokens"], json!(8_192));

    let mut harness = Session::new(
        &json!({
            "contextWindow": 524_288, "system": "s", "harnessBudget": true,
            "maxChunkChars": 100_000, "maxSummaryChars": 1000,
            "checkpoint": {"chunkChars": 100_000, "requestWindow": 524_288}
        })
        .to_string(),
    )
    .unwrap();
    begin(&mut harness, 10);
    assert_eq!(next(&mut harness, "hello")["outputTokens"], json!(65_536));
}

#[test]
fn input_limit_shrinks_window_and_chunk_bounded_then_throws() {
    let mut s = session(100_000, 100_000, "s", false);
    begin(&mut s, 100_000);
    let pending = "x".repeat(5_000);
    let first = next(&mut s, &pending);
    assert_eq!(first["end"], json!(5_000));
    let result = fail(&mut s, "INPUT_LIMIT", 32_768);
    assert_eq!(result["action"], json!("retry"));
    assert_eq!(result["changed"], json!(true));
    assert_eq!(result["checkpoint"]["requestWindow"], json!(32_768));
    assert_eq!(result["checkpoint"]["chunkChars"], json!(2_500));
    assert_eq!(result["checkpoint"]["inputSizeRejected"], json!(true));

    next(&mut s, &pending);
    let second = fail(&mut s, "INPUT_LIMIT", 0);
    assert_eq!(second["action"], json!("retry"));
    assert_eq!(second["checkpoint"]["chunkChars"], json!(1_250));
    next(&mut s, &pending);
    let third = fail(&mut s, "INPUT_LIMIT", 0);
    assert_eq!(third["action"], json!("throwFailure"));
    assert_eq!(third["changed"], json!(true));

    let mut tiny = session(8192, 8192, "s", false);
    begin(&mut tiny, 10);
    next(&mut tiny, "x");
    let result = fail(&mut tiny, "INPUT_LIMIT", 4096);
    assert_eq!(result["action"], json!("throwFailure"));
    assert_eq!(result["changed"], json!(false));
    assert_eq!(result["checkpoint"]["requestWindow"], json!(8192));
}

#[test]
fn truncated_failure_increases_output_or_marks_exhausted_without_retry() {
    let mut small = session(100_000, 100_000, "s", false);
    begin(&mut small, 10);
    next(&mut small, "hello");
    let result = fail(&mut small, "TRUNCATED", 0);
    assert_eq!(result["action"], json!("throwFailure"));
    assert_eq!(result["changed"], json!(true));
    assert_eq!(result["checkpoint"]["moreOutput"], json!(true));
    assert_eq!(result["checkpoint"]["outputExhausted"], json!(false));

    let mut tight = session(8192, 8192, "s", false);
    begin(&mut tight, 10);
    next(&mut tight, &"中".repeat(2_000));
    let result = fail(&mut tight, "TRUNCATED", 0);
    assert_eq!(result["action"], json!("outputExhausted"));
    assert_eq!(result["checkpoint"]["outputExhausted"], json!(true));
    assert_eq!(result["checkpoint"]["moreOutput"], json!(false));

    let mut harness = session(524_288, 500_000, "s", true);
    begin(&mut harness, 10);
    next(&mut harness, "hello");
    let result = fail(&mut harness, "TRUNCATED", 0);
    assert_eq!(result["action"], json!("outputExhausted"));
    assert_eq!(result["checkpoint"]["triedHarnessBudget"], json!(true));

    let mut transient = session(8192, 8192, "s", false);
    begin(&mut transient, 10);
    next(&mut transient, "hello");
    let result = fail(&mut transient, "TIMEOUT", 0);
    assert_eq!(result["action"], json!("throwFailure"));
    assert_eq!(result["changed"], json!(false));
    assert_eq!(result["checkpoint"]["summaries"], json!([]));
}

#[test]
fn accept_validates_empty_and_oversized_summaries_then_advances_checkpoint() {
    let mut s = session(1_000_000, 100_000, "s", false);
    begin(&mut s, 100);
    next(&mut s, "hello");
    assert_eq!(accept(&mut s, "")["action"], json!("empty"));
    assert_eq!(accept(&mut s, "   ")["action"], json!("empty"));
    assert_eq!(
        accept(&mut s, &"x".repeat(262_145))["action"],
        json!("truncated")
    );
    assert_eq!(accept(&mut s, "summary")["action"], json!("accepted"));
    let snapshot: Value = serde_json::from_str(&s.snapshot()).unwrap();
    assert_eq!(snapshot["summaries"], json!(["summary"]));
    assert_eq!(snapshot["offset"], json!(5));
    assert_eq!(snapshot["completedBatches"], json!(1));
    assert_eq!(snapshot["moreOutput"], json!(false));
    assert_eq!(snapshot["outputExhausted"], json!(false));

    let mut token_tight = session(8192, 100_000, "s", false);
    begin(&mut token_tight, 100);
    next(&mut token_tight, "hello");
    assert_eq!(
        accept(&mut token_tight, &"中".repeat(5_000))["action"],
        json!("truncated")
    );
}

#[test]
fn finish_level_returns_single_or_combined_summary_and_resets_or_advances() {
    let mut single = session(1_000_000, 100_000, "s", false);
    begin(&mut single, 10);
    next(&mut single, "hello");
    accept(&mut single, "small");
    let result = finish(&mut single);
    assert_eq!(result["action"], json!("return"));
    assert_eq!(result["text"], json!("small"));

    let mut combined = session(1_000_000, 100_000, "s", false);
    begin(&mut combined, 100);
    next(&mut combined, "hello");
    accept(&mut combined, "one");
    next(&mut combined, "hello");
    accept(&mut combined, "two");
    let result = finish(&mut combined);
    assert_eq!(result["action"], json!("return"));
    assert_eq!(result["text"], json!("one\n\ntwo"));

    let mut next_level = session(8192, 100_000, "s", false);
    begin(&mut next_level, 100_000);
    let pending = "中".repeat(2_500);
    next(&mut next_level, &pending);
    accept(&mut next_level, &pending);
    let pending2 = "中".repeat(2_500);
    next(&mut next_level, &pending2);
    accept(&mut next_level, &pending2);
    let result = finish(&mut next_level);
    assert_eq!(result["action"], json!("nextLevel"));
    assert_eq!(result["checkpoint"]["level"], json!(1));
    assert_eq!(result["checkpoint"]["sources"], json!([pending, pending2]));
    assert_eq!(result["checkpoint"]["summaries"], json!([]));
    assert_eq!(result["checkpoint"]["offset"], json!(0));

    let mut no_progress = session(8192, 100_000, "s", false);
    begin(&mut no_progress, 1_100);
    let pending = "x".repeat(2_000);
    next(&mut no_progress, &pending);
    accept(&mut no_progress, &"x".repeat(1_100));
    let result = finish(&mut no_progress);
    assert_eq!(result["action"], json!("noProgress"));
    assert_eq!(result["checkpoint"]["offset"], json!(0));
    assert_eq!(result["checkpoint"]["summaries"], json!([]));

    let mut empty = session(8192, 100_000, "s", false);
    begin(&mut empty, 0);
    assert_eq!(finish(&mut empty)["action"], json!("noContent"));
}

#[test]
fn apply_rejects_invalid_offset_and_unknown_ops() {
    let mut s = session(8192, 100_000, "s", false);
    assert_eq!(begin(&mut s, -1)["error"], json!("invalidOffset"));
    assert!(s.apply_json(r#"{"op":"nope"}"#).is_none());
    assert!(s.apply_json("not json").is_none());
}

fn chunk_session(context_window: i64, chunk_chars: i64, rejected: bool, offset: i64) -> Session {
    Session::new(
        &json!({
            "contextWindow": context_window,
            "system": "s",
            "harnessBudget": false,
            "maxChunkChars": 1_500_000,
            "maxSummaryChars": 262_144,
            "checkpoint": {
                "chunkChars": chunk_chars,
                "requestWindow": context_window,
                "inputSizeRejected": rejected,
                "offset": offset
            }
        })
        .to_string(),
    )
    .unwrap()
}

fn push(session: &mut Session, segment: &str) -> Vec<String> {
    call(session, json!({"op": "pushSegment", "segment": segment}))["chunks"]
        .as_array()
        .unwrap()
        .iter()
        .map(|chunk| chunk.as_str().unwrap().to_string())
        .collect()
}

fn finish_chunks(session: &mut Session) -> Vec<String> {
    call(session, json!({"op": "finishChunks"}))["chunks"]
        .as_array()
        .unwrap()
        .iter()
        .map(|chunk| chunk.as_str().unwrap().to_string())
        .collect()
}

#[test]
fn chunker_streams_lossless_chunks_with_surrogate_guard_and_skip_offset() {
    let source = vec![
        "a".repeat(2_047),
        "😀".repeat(8_000),
        "中\n\u{0}".repeat(10_000),
        "tail".to_string(),
    ];
    let total: i64 = source
        .iter()
        .map(|segment| segment.encode_utf16().count() as i64)
        .sum();
    let mut stream = chunk_session(512, 1_500_000, false, 0);
    begin(&mut stream, total);
    let mut chunks = Vec::new();
    for segment in &source {
        chunks.extend(push(&mut stream, segment));
    }
    chunks.extend(finish_chunks(&mut stream));
    assert_eq!(chunks.concat(), source.concat());
    assert!(chunks.iter().all(|chunk| {
        let units: Vec<u16> = chunk.encode_utf16().collect();
        !units.is_empty()
            && units.len() <= 2_048
            && !(0xD800..=0xDBFF).contains(units.last().unwrap())
    }));

    let mut tiny = chunk_session(8_192, 2, true, 0);
    begin(&mut tiny, 4);
    let mut tiny_chunks = push(&mut tiny, "a😀z");
    tiny_chunks.extend(finish_chunks(&mut tiny));
    assert_eq!(tiny_chunks, vec!["a", "😀", "z"]);

    let mut skipped = chunk_session(8_192, 2, true, 3);
    begin(&mut skipped, 7);
    let mut skipped_chunks = push(&mut skipped, "abcdefg");
    skipped_chunks.extend(finish_chunks(&mut skipped));
    assert_eq!(skipped_chunks, vec!["de", "fg"]);
}
