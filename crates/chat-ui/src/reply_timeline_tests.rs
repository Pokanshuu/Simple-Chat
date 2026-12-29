use super::*;

fn plan_value(blocks: Value, streaming: bool) -> Value {
    let raw = plan(&json!({"op": "build", "blocks": blocks, "streaming": streaming}).to_string())
        .unwrap();
    serde_json::from_str(&raw).unwrap()
}

#[test]
fn builds_sources_steps_and_rewrites_known_independent_links_with_citation_marks() {
    let view = plan_value(
        json!([
            {"type": "tool_use", "id": "is1", "name": "simplechat_independent_search",
             "kind": "independent_web_search", "action": "search", "queries": ["query"]},
            {"type": "search_result", "toolUseId": "is1", "kind": "web_search",
             "results": [
                {"url": "https://known.example/p", "title": "Known", "siteName": "Known Site"},
                {"url": "https://other.example/q", "title": "Other"}
             ]},
            {"type": "text",
             "text": "see [1](https://known.example/p) and [2](https://unknown.example/p)",
             "citations": [{"url": "https://known.example/p", "title": "Known"}]}
        ]),
        false,
    );
    let step = &view["steps"][0];
    assert_eq!(step["type"], json!("search"));
    assert_eq!(step["status"], json!("DONE"));
    assert_eq!(step["sources"][0]["index"], json!(1));
    assert_eq!(step["sources"][0]["siteName"], json!("Known Site"));
    assert_eq!(
        view["answer"],
        json!("see \u{2009}[1](#cite-1) and [2](https://unknown.example/p)\u{2009}[1](#cite-1)")
    );
    assert_eq!(view["sources"].as_array().unwrap().len(), 2);
    assert!(view["thinkingMillis"].is_null());
}

#[test]
fn pending_tool_calls_are_wip_while_streaming_and_failed_after_end() {
    let blocks = json!([
        {"type": "tool_use", "id": "t1", "name": "deepseek_web_search",
         "kind": "search", "action": "search", "queries": ["天气"]}
    ]);
    let pending = plan_value(blocks.clone(), true);
    assert_eq!(pending["steps"][0]["status"], json!("WIP"));
    assert_eq!(pending["answer"], json!(""));

    let ended = plan_value(blocks, false);
    assert_eq!(ended["steps"][0]["status"], json!("FAILED"));
    assert_eq!(ended["steps"][0]["queries"], json!(["天气"]));
}
