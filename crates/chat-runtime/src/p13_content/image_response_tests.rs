use super::*;

fn bytes(outcome: ImageOutcome) -> (Vec<u8>, String) {
    match outcome {
        ImageOutcome::Bytes { bytes, mime } => (bytes, mime),
        other => panic!("expected bytes, got {other:?}"),
    }
}

fn error(outcome: ImageOutcome) -> String {
    match outcome {
        ImageOutcome::Error(message) => message,
        other => panic!("expected error, got {other:?}"),
    }
}

fn url(outcome: ImageOutcome) -> String {
    match outcome {
        ImageOutcome::Url(url) => url,
        other => panic!("expected url, got {other:?}"),
    }
}

#[test]
fn openai_b64_normalizes_mime_and_strips_data_prefix() {
    let outcome = respond(
        "OPENAI_IMAGES",
        r#"{"data":[{"b64_json":"AQID","mime_type":"image/jpeg"}]}"#,
    );
    assert_eq!(bytes(outcome), (vec![1, 2, 3], "image/jpeg".to_string()));

    let outcome = respond(
        "OPENAI_IMAGES",
        r#"{"data":[{"b64_json":"data:image/webp;base64,AQID","mime_type":"image/gif"}]}"#,
    );
    assert_eq!(bytes(outcome), (vec![1, 2, 3], "image/png".to_string()));

    // Java's basic decoder accepts unpadded input; the Rust engine is configured
    // with DecodePaddingMode::Indifferent for the same contract.
    let outcome = respond("OPENAI_IMAGES", r#"{"data":[{"b64_json":"AQI"}]}"#);
    assert_eq!(bytes(outcome), (vec![1, 2], "image/png".to_string()));
}

#[test]
fn openai_accepts_url_and_reports_protocol_errors() {
    assert_eq!(
        url(respond(
            "OPENAI_IMAGES",
            r#"{"data":[{"url":"https://img.example/a.png"}]}"#
        )),
        "https://img.example/a.png"
    );
    assert_eq!(
        error(respond(
            "OPENAI_IMAGES",
            r#"{"error":{"message":"quota exhausted"}}"#
        )),
        "quota exhausted"
    );
    assert_eq!(
        error(respond("OPENAI_IMAGES", r#"{"message":"top level"}"#)),
        "top level"
    );
    assert_eq!(
        error(respond("OPENAI_IMAGES", r#"{"data":[]}"#)),
        "Image API returned no image"
    );
    assert_eq!(
        error(respond("OPENAI_IMAGES", r#"{"data":[{}]}"#)),
        "Image API returned no image data"
    );
    assert_eq!(
        error(respond("OPENAI_IMAGES", r#"{"data":[{"b64_json":"!!!"}]}"#)),
        "Invalid base64 image"
    );
    assert_eq!(
        error(respond("OPENAI_IMAGES", r#"{"data":[{"b64_json":""}]}"#)),
        "Generated image is empty or too large"
    );
}

#[test]
fn dashscope_finds_first_image_in_content_and_handles_data_uri_or_url() {
    let outcome = respond(
        "DASHSCOPE",
        r#"{"output":{"choices":[{"message":{"content":[
          {"text":"caption"},
          {"image":"data:image/png;base64,AQID"}
        ]}}]}}"#,
    );
    assert_eq!(bytes(outcome), (vec![1, 2, 3], "image/png".to_string()));

    assert_eq!(
        url(respond(
            "DASHSCOPE",
            r#"{"output":{"choices":[{"message":{"content":[{"image":"http://oss.example/a.png"}]}}]}}"#
        )),
        "http://oss.example/a.png"
    );
    assert_eq!(
        error(respond("DASHSCOPE", r#"{"error":{"message":"bad input"}}"#)),
        "bad input"
    );
    assert_eq!(
        error(respond(
            "DASHSCOPE",
            r#"{"output":{"choices":[{"message":{"content":[{"text":"only text"}]}}]}}"#
        )),
        "DashScope returned no image"
    );
    assert_eq!(
        error(respond(
            "DASHSCOPE",
            r#"{"output":{"choices":[{"message":{"content":[{"image":"data:image/png;base64,!!!"}]}}]}}"#
        )),
        "Invalid base64 image"
    );
}

#[test]
fn gemini_skips_thought_parts_and_reads_both_inline_shapes() {
    let outcome = respond(
        "GEMINI",
        r#"{"candidates":[{"content":{"parts":[
          {"thought":true,"inlineData":{"mimeType":"image/png","data":"AQID"}},
          {"text":"caption"},
          {"inline_data":{"mime_type":"image/jpeg","data":"AQID"}}
        ]}}]}"#,
    );
    assert_eq!(bytes(outcome), (vec![1, 2, 3], "image/jpeg".to_string()));

    let outcome = respond(
        "GEMINI",
        r#"{"candidates":[{"content":{"parts":[
          {"inlineData":{"mimeType":"image/webp","data":"AQID"}}
        ]}}]}"#,
    );
    assert_eq!(bytes(outcome), (vec![1, 2, 3], "image/webp".to_string()));

    assert_eq!(
        error(respond(
            "GEMINI",
            r#"{"candidates":[{"content":{"parts":[
              {"thought":true,"text":"caption"},
              {"inlineData":{"mimeType":"image/png"}}
            ]}}]}"#
        )),
        "caption"
    );
    assert_eq!(
        error(respond("GEMINI", r#"{"error":{"message":"safety block"}}"#)),
        "safety block"
    );
    assert_eq!(
        error(respond("GEMINI", r#"{"candidates":[]}"#)),
        "Gemini returned no image"
    );
    assert_eq!(
        error(respond(
            "GEMINI",
            r#"{"candidates":[{"content":{"parts":[
              {"inlineData":{"mimeType":"image/png","data":"!!!"}}
            ]}}]}"#
        )),
        "Invalid base64 image"
    );
}

#[test]
fn gemini_interaction_selects_nonblank_image_from_model_output() {
    let outcome = respond(
        "GEMINI_INTERACTION",
        r#"{"steps":[
          {"type":"other","content":[{"type":"image","data":"AQID"}]},
          {"type":"model_output","content":[
            {"type":"text","text":"caption"},
            {"type":"image","mime_type":"image/png","data":"  "},
            {"type":"image","mime_type":"image/webp","data":"AQID"}
          ]}
        ]}"#,
    );
    assert_eq!(bytes(outcome), (vec![1, 2, 3], "image/webp".to_string()));

    assert_eq!(
        error(respond(
            "GEMINI_INTERACTION",
            r#"{"error":{"message":"rejected"}}"#
        )),
        "rejected"
    );
    assert_eq!(
        error(respond("GEMINI_INTERACTION", r#"{"steps":[]}"#)),
        "Gemini returned no image"
    );
}

#[test]
fn responses_selects_image_generation_call_and_keeps_missing_result_distinct() {
    let outcome = respond(
        "RESPONSES",
        r#"{"output":[
          {"type":"message","content":[]},
          {"type":"image_generation_call","result":"AQID"}
        ]}"#,
    );
    assert_eq!(bytes(outcome), (vec![1, 2, 3], "image/png".to_string()));

    assert_eq!(
        error(respond(
            "RESPONSES",
            r#"{"error":{"message":"model unavailable"}}"#
        )),
        "model unavailable"
    );
    assert_eq!(
        error(respond("RESPONSES", r#"{"output":[]}"#)),
        "Model returned no generated image"
    );
    assert_eq!(
        error(respond(
            "RESPONSES",
            r#"{"output":[{"type":"image_generation_call"}]}"#
        )),
        "Generated image result is empty"
    );
}

#[test]
fn invalid_payloads_and_http_error_messages_are_shared() {
    for body in ["not json", "[]", "null"] {
        assert_eq!(
            error(respond("OPENAI_IMAGES", body)),
            "Invalid image response"
        );
    }
    assert_eq!(
        error(respond("UNKNOWN", r#"{"data":[]}"#)),
        "Invalid image response"
    );
    assert_eq!(
        http_error_message(r#"{"error":{"message":"quota"}}"#),
        Some("quota".to_string())
    );
    assert_eq!(
        http_error_message(r#"{"message":"top"}"#),
        Some("top".to_string())
    );
    assert_eq!(
        http_error_message(r#"{"error":{"message":""}}"#),
        Some(String::new())
    );
    assert_eq!(http_error_message(r#"{"error":"text"}"#), None);
    assert_eq!(http_error_message(r#"{"error":{}}"#), None);
    assert_eq!(http_error_message("[]"), None);
    assert_eq!(http_error_message("not json"), None);
}
