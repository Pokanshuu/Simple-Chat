use super::*;
use crate::p13_content::image_listing::model_listing_plan;

fn reference(mime: &str, is_image: bool, remote_image: bool, has_data: bool) -> Value {
    json!({
        "mime": mime,
        "isImage": is_image,
        "remoteImage": remote_image,
        "hasData": has_data,
    })
}

#[allow(clippy::too_many_arguments)]
fn request(
    kind: &str,
    base: &str,
    prompt: &str,
    model: &str,
    size: Option<&str>,
    aspect_ratio: &str,
    gemini_image_size: &str,
    references: Vec<Value>,
) -> String {
    json!({
        "kind": kind,
        "base": base,
        "prompt": prompt,
        "modelId": model,
        "size": size,
        "aspectRatio": aspect_ratio,
        "geminiImageSize": gemini_image_size,
        "references": references,
    })
    .to_string()
}

fn run(request_json: &str) -> Value {
    serde_json::from_str(&plan(request_json).expect("plan")).unwrap()
}

fn parse_body(plan: &Value) -> Value {
    serde_json::from_str(plan["bodyTemplate"].as_str().unwrap()).unwrap()
}

#[test]
fn openai_generations_and_edits_keep_auth_body_and_file_indices() {
    let plan = run(&request(
        "openai",
        "https://fixture.example/v1/chat/completions",
        "a fox",
        "fixture",
        Some("1536x1024"),
        "1:1",
        "1K",
        vec![],
    ));
    assert_eq!(
        plan["endpoint"],
        "https://fixture.example/v1/images/generations"
    );
    assert_eq!(plan["authHeader"], "Authorization");
    assert_eq!(plan["authPrefix"], "Bearer ");
    assert_eq!(plan["bodyKind"], "json");
    assert_eq!(plan["responseAdapter"], "OPENAI_IMAGES");
    assert_eq!(
        parse_body(&plan),
        json!({"model":"fixture","prompt":"a fox","size":"1536x1024","n":1})
    );
    assert!(plan["replacements"].as_array().unwrap().is_empty());

    let plan = run(&request(
        "openai",
        "https://fixture.example/v1/chat/completions",
        "a fox",
        "fixture",
        Some("1024x1024"),
        "1:1",
        "1K",
        vec![
            reference("image/png", true, false, true),
            reference("image/jpeg", true, false, true),
        ],
    ));
    assert_eq!(plan["endpoint"], "https://fixture.example/v1/images/edits");
    assert_eq!(plan["bodyKind"], "multipart");
    assert_eq!(plan["bodyTemplate"], "");
    assert_eq!(
        plan["multipartFields"],
        json!([
            {"name":"model","value":"fixture"},
            {"name":"prompt","value":"a fox"},
            {"name":"size","value":"1024x1024"}
        ])
    );
    assert_eq!(
        plan["multipartFiles"],
        json!([
            {"field":"image[]","refIndex":0},
            {"field":"image[]","refIndex":1}
        ])
    );
}

#[test]
fn dashscope_replaces_size_separator_and_emits_data_url_tokens() {
    let plan = run(&request(
        "dashscope",
        "https://fixture.example/api/v1/",
        "draw",
        "qwen-image",
        Some("1024x768"),
        "1:1",
        "1K",
        vec![
            reference("image/png", true, false, true),
            reference("image/webp", true, false, true),
        ],
    ));
    assert_eq!(
        plan["endpoint"],
        "https://fixture.example/api/v1/services/aigc/multimodal-generation/generation"
    );
    assert_eq!(plan["responseAdapter"], "DASHSCOPE");
    assert_eq!(plan["authHeader"], "Authorization");
    let body = parse_body(&plan);
    assert_eq!(body["parameters"]["size"], "1024*768");
    let content = body["input"]["messages"][0]["content"].as_array().unwrap();
    assert_eq!(content[0], json!({"image":"@@IMG_URL_0@@"}));
    assert_eq!(content[1], json!({"image":"@@IMG_URL_1@@"}));
    assert_eq!(content[2], json!({"text":"draw"}));
    assert_eq!(
        plan["replacements"],
        json!([
            {"token":"@@IMG_URL_0@@","refIndex":0,"kind":"dataUrl"},
            {"token":"@@IMG_URL_1@@","refIndex":1,"kind":"dataUrl"}
        ])
    );

    let full = run(&request(
        "dashscope",
        "https://fixture.example/api/v1/services/aigc/multimodal-generation/generation",
        "draw",
        "qwen-image",
        None,
        "",
        "",
        vec![],
    ));
    assert_eq!(full["endpoint"], plan["endpoint"]);
}

#[test]
fn gemini_native_keeps_only_local_image_references_and_uses_original_indices() {
    let refs = vec![
        reference("image/jpeg", true, false, true),
        reference("image/png", false, false, true),
        reference("image/png", true, true, true),
        reference("image/png", true, false, false),
        reference("image/webp", true, false, true),
    ];
    let plan = run(&request(
        "gemini",
        "https://fixture.example/v1beta/openai/",
        "a fox",
        "google/gemini-3-pro-image-preview",
        Some("1024x1024"),
        "16:9",
        "2K",
        refs.clone(),
    ));
    assert_eq!(
        plan["endpoint"],
        "https://fixture.example/v1beta/models/gemini-3-pro-image-preview:generateContent"
    );
    assert_eq!(plan["authHeader"], "x-goog-api-key");
    assert_eq!(plan["responseAdapter"], "GEMINI");
    let body = parse_body(&plan);
    let parts = body["contents"][0]["parts"].as_array().unwrap();
    assert_eq!(parts.len(), 3);
    assert_eq!(parts[0], json!({"text":"a fox"}));
    assert_eq!(
        parts[1],
        json!({"inlineData":{"mimeType":"image/jpeg","data":"@@IMG_DATA_0@@"}})
    );
    assert_eq!(
        parts[2],
        json!({"inlineData":{"mimeType":"image/webp","data":"@@IMG_DATA_4@@"}})
    );
    assert_eq!(
        body["generationConfig"]["imageConfig"],
        json!({"aspectRatio":"16:9","imageSize":"2K"})
    );
    assert_eq!(
        plan["replacements"],
        json!([
            {"token":"@@IMG_DATA_0@@","refIndex":0,"kind":"data"},
            {"token":"@@IMG_DATA_4@@","refIndex":4,"kind":"data"}
        ])
    );

    // Interaction models on non-Google hosts stay on the native route.
    let custom = run(&request(
        "gemini",
        "https://gateway.example/v1",
        "a fox",
        "gemini-nano-banana-2.1",
        None,
        "1:1",
        "1K",
        vec![],
    ));
    assert_eq!(
        custom["endpoint"],
        "https://gateway.example/v1/models/gemini-nano-banana-2.1:generateContent"
    );
    assert_eq!(
        parse_body(&custom)["generationConfig"]["imageConfig"],
        json!({"aspectRatio":"1:1"})
    );

    // Non-interaction Gemini image models stay native even on the official host.
    let official = run(&request(
        "gemini",
        "https://generativelanguage.googleapis.com/v1beta/openai/",
        "a fox",
        "gemini-2.5-flash-image",
        None,
        "1:1",
        "1K",
        vec![],
    ));
    assert_eq!(
        official["endpoint"],
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent"
    );
    assert_eq!(official["responseAdapter"], "GEMINI");
}

#[test]
fn gemini_interactions_choose_google_route_or_explicit_interactions_base() {
    let plan = run(&request(
        "gemini",
        "https://generativelanguage.googleapis.com/v1beta/openai/",
        "a fox",
        "gemini-nano-banana-2.1",
        None,
        "16:9",
        "2K",
        vec![reference("image/png", true, false, true)],
    ));
    assert_eq!(
        plan["endpoint"],
        "https://generativelanguage.googleapis.com/v1beta/interactions"
    );
    assert_eq!(plan["responseAdapter"], "GEMINI_INTERACTION");
    assert_eq!(plan["authHeader"], "x-goog-api-key");
    assert_eq!(
        plan["headers"],
        json!([{"name":"Api-Revision","value":"2026-05-20"}])
    );
    let body = parse_body(&plan);
    assert_eq!(
        body["input"],
        json!([
            {"type":"text","text":"a fox"},
            {"type":"image","mime_type":"image/png","data":"@@IMG_DATA_0@@"}
        ])
    );
    assert_eq!(
        body["response_format"],
        json!({"type":"image","aspect_ratio":"16:9","image_size":"2K"})
    );
    assert_eq!(
        plan["replacements"],
        json!([{"token":"@@IMG_DATA_0@@","refIndex":0,"kind":"data"}])
    );

    let no_refs = run(&request(
        "gemini",
        "https://gateway.example/v1/interactions",
        "a fox",
        "any-model",
        None,
        "1:1",
        "1K",
        vec![],
    ));
    assert_eq!(
        no_refs["endpoint"],
        "https://gateway.example/v1/interactions"
    );
    assert_eq!(no_refs["responseAdapter"], "GEMINI_INTERACTION");
    assert_eq!(parse_body(&no_refs)["input"], "a fox");
    assert_eq!(
        parse_body(&no_refs)["response_format"],
        json!({"type":"image","aspect_ratio":"1:1"})
    );

    let explicit_native = run(&request(
        "gemini",
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-nano-banana-2.1:generateContent",
        "a fox",
        "gemini-nano-banana-2.1",
        None,
        "1:1",
        "1K",
        vec![],
    ));
    assert_eq!(explicit_native["responseAdapter"], "GEMINI");
    assert_eq!(
        explicit_native["endpoint"],
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-nano-banana-2.1:generateContent"
    );
}

#[test]
fn responses_uses_default_tool_model_only_on_the_official_https_host() {
    let official = run(&request(
        "responses",
        "https://api.openai.com/v1",
        "a fox",
        "gpt-6.2-astra",
        Some("1024x1024"),
        "",
        "",
        vec![reference("image/png", true, false, true)],
    ));
    assert_eq!(official["endpoint"], "https://api.openai.com/v1/responses");
    assert_eq!(official["authHeader"], "Authorization");
    assert_eq!(official["responseAdapter"], "RESPONSES");
    let body = parse_body(&official);
    assert_eq!(
        body["tools"],
        json!([{"type":"image_generation","size":"1024x1024","model":"gpt-image-2.6-sunburst"}])
    );
    assert_eq!(
        body["input"],
        json!([{"role":"user","content":[
            {"type":"input_text","text":"a fox"},
            {"type":"input_image","image_url":"@@IMG_URL_0@@"}
        ]}])
    );
    assert_eq!(
        official["replacements"],
        json!([{"token":"@@IMG_URL_0@@","refIndex":0,"kind":"dataUrl"}])
    );

    let gateway = run(&request(
        "responses",
        "https://gateway.example/v1/chat/completions",
        "a fox",
        "custom-model",
        None,
        "",
        "",
        vec![],
    ));
    assert_eq!(gateway["endpoint"], "https://gateway.example/v1/responses");
    let body = parse_body(&gateway);
    assert_eq!(body["input"], "a fox");
    assert_eq!(body["tools"], json!([{"type":"image_generation"}]));
    assert!(plan("not json").is_none());
    assert!(plan(&request(
        "responses",
        "not a url",
        "a fox",
        "m",
        None,
        "",
        "",
        vec![],
    ))
    .is_none());
}

#[test]
fn model_listing_plan_covers_each_adapter_and_auth_header() {
    let gemini: Value = serde_json::from_str(
        &model_listing_plan(
            "GEMINI",
            "https://generativelanguage.googleapis.com/v1beta/openai/",
        )
        .unwrap(),
    )
    .unwrap();
    assert_eq!(
        gemini["endpoint"],
        "https://generativelanguage.googleapis.com/v1beta/models?pageSize=500"
    );
    assert_eq!(gemini["authHeader"], "x-goog-api-key");
    assert_eq!(gemini["authPrefix"], "");

    let fixture: Value =
        serde_json::from_str(&model_listing_plan("GEMINI", "https://fixture.example").unwrap())
            .unwrap();
    assert_eq!(fixture["endpoint"], "https://fixture.example/v1beta/models");
    let existing: Value = serde_json::from_str(
        &model_listing_plan("GEMINI", "https://fixture.example/v1beta/models").unwrap(),
    )
    .unwrap();
    assert_eq!(
        existing["endpoint"],
        "https://fixture.example/v1beta/models"
    );

    let openai: Value = serde_json::from_str(
        &model_listing_plan(
            "OPENAI_IMAGES",
            "https://fixture.example/v1/images/generations",
        )
        .unwrap(),
    )
    .unwrap();
    assert_eq!(openai["endpoint"], "https://fixture.example/v1/models");
    assert_eq!(openai["authHeader"], "Authorization");
    assert_eq!(openai["authPrefix"], "Bearer ");

    let dashscope: Value = serde_json::from_str(
        &model_listing_plan("DASHSCOPE", "https://fixture.example/api/v1").unwrap(),
    )
    .unwrap();
    assert_eq!(
        dashscope["endpoint"],
        "https://fixture.example/compatible-mode/v1/models"
    );
    assert!(model_listing_plan("GEMINI", "not a url").is_none());
}
