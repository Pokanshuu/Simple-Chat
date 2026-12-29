use super::*;

#[test]
fn resources_index_only_images_and_expand_storage_keys() {
    let manifest = r#"{
      "resources": [
        {"kind":"image","path":"resources/a.png","mimeType":"image/png",
         "originalStorageKeys":["k1","k2"]},
        {"kind":"avatar","path":"resources/avatar.png","mimeType":"image/png",
         "originalStorageKeys":["avatar"]},
        {"kind":"image","path":"resources/b.bin","originalStorageKeys":["k3",7,null]},
        {"kind":"image","originalStorageKeys":["no-path"]},
        "not-an-object"
      ]
    }"#;
    let parsed: Value = serde_json::from_str(&index_resources(manifest)).unwrap();
    assert_eq!(
        parsed["k1"],
        json!({"path":"resources/a.png","mime":"image/png"})
    );
    assert_eq!(
        parsed["k2"],
        json!({"path":"resources/a.png","mime":"image/png"})
    );
    assert_eq!(
        parsed["k3"],
        json!({"path":"resources/b.bin","mime":"image/jpeg"})
    );
    assert_eq!(parsed["7"]["path"], "resources/b.bin");
    assert!(parsed.get("avatar").is_none());
    assert!(parsed.get("no-path").is_none());
    assert_eq!(index_resources("not json"), "{}");
    assert_eq!(index_resources(r#"{"resources":"bad"}"#), "{}");
}

#[test]
fn resource_duplicates_keep_last_entry_and_blank_mime_is_preserved() {
    let manifest = r#"{
      "resources": [
        {"kind":"image","path":"first.png","mimeType":"image/png","originalStorageKeys":["same"]},
        {"kind":"image","path":"second.jpg","mimeType":"","originalStorageKeys":["same"]}
      ]
    }"#;
    let parsed: Value = serde_json::from_str(&index_resources(manifest)).unwrap();
    assert_eq!(parsed["same"], json!({"path":"second.jpg","mime":""}));
}

#[test]
fn session_image_keys_are_unique_and_in_first_seen_order() {
    let session = r#"{
      "messages": [
        {"contentParts":[
          {"type":"image","storageKey":"k2"},
          {"type":"text","text":"hello"},
          {"type":"image","storageKey":"k1"}
        ]},
        {"contentParts":[
          {"type":"image","storageKey":"k2"},
          {"type":"image","storageKey":""},
          {"type":"image","storageKey":9}
        ]},
        "skip",
        {"contentParts":"bad"}
      ]
    }"#;
    let parsed: Value = serde_json::from_str(&image_keys(session)).unwrap();
    assert_eq!(parsed, json!(["k2", "k1", "", "9"]));
    assert_eq!(image_keys("not json"), "[]");
    assert_eq!(image_keys("[]"), "[]");
}

#[test]
fn copilots_keep_object_order_and_skip_incomplete_items() {
    let manifest = r#"{
      "data": {"copilots": {
        "z": {"name":"First","prompt":"P1"},
        "skip-name": {"prompt":"ignored"},
        "a": {"id":"a-id","name":"Second","description":"D2"},
        "b": {"id":"  ","name":"Third","description":"D3"},
        "c": {"id":"c","name":"No content","prompt":"   "}
      }}
    }"#;
    let parsed: Value = serde_json::from_str(&parse_copilots(manifest, 1_700_000_000_000)).unwrap();
    let items = parsed.as_array().unwrap();
    assert_eq!(items.len(), 3);
    assert_eq!(items[0]["id"], "chatbox-cb-copilot-0");
    assert_eq!(items[0]["name"], "First");
    assert_eq!(items[0]["content"], "P1");
    assert_eq!(items[0]["sortOrder"], 0);
    assert_eq!(items[1]["id"], "chatbox-a-id");
    assert_eq!(items[1]["name"], "Second");
    assert_eq!(items[1]["content"], "D2");
    assert_eq!(items[1]["sortOrder"], 2);
    assert_eq!(items[2]["id"], "chatbox-cb-copilot-3");
    assert_eq!(items[2]["content"], "D3");
    assert_eq!(items[2]["sortOrder"], 3);
    assert_eq!(items[2]["createdAt"], 1_700_000_000_000_i64);
    assert_eq!(items[2]["updatedAt"], 1_700_000_000_000_i64);
}

#[test]
fn copilots_accept_arrays_and_missing_or_malformed_data() {
    let manifest = r#"{"data":{"copilots":[
      "ignored",
      {"name":"Array one","prompt":"P1"},
      {"id":"two","name":"Array two","prompt":"","description":"D2"}
    ]}}"#;
    let parsed: Value = serde_json::from_str(&parse_copilots(manifest, 7)).unwrap();
    let items = parsed.as_array().unwrap();
    assert_eq!(items.len(), 2);
    assert_eq!(items[0]["sortOrder"], 0);
    assert_eq!(items[1]["sortOrder"], 1);
    assert_eq!(items[1]["id"], "chatbox-two");
    assert_eq!(items[1]["content"], "D2");
    assert_eq!(parse_copilots(r#"{"data":{}}"#, 1), "[]");
    assert_eq!(parse_copilots(r#"{"data":{"copilots":"bad"}}"#, 1), "[]");
    assert_eq!(parse_copilots(r#"{"data":[]}"#, 1), "[]");
    assert_eq!(parse_copilots("not json", 1), "[]");
}

#[test]
fn session_maps_messages_system_prompt_and_metadata() {
    let session = r#"{
      "id":"s1",
      "name":"灯塔",
      "settings":{"provider":"openai","modelId":"gpt-5"},
      "messages":[
        {"role":"system","content":"人设一","timestamp":1},
        {"role":"system","contentParts":[{"type":"text","text":"人设二"}],"timestamp":2},
        {"id":"m1","role":"user","content":"  保留两边空白  ","timestamp":1700000000000},
        {"role":"tool","content":"skip","timestamp":3},
        {"id":"m2","role":"assistant","contentParts":[
          {"type":"text","text":" 第一段 "},
          {"type":"text","text":"第二段"},
          {"type":"reasoning","text":" 推理 "},
          {"type":"image","storageKey":"k1"},
          {"type":"image","storageKey":"k1"}
        ],"timestamp":"1700000005000"},
        {"id":"m3","role":"assistant","contentParts":[{"type":"tool-call","result":"x"}]},
        {"id":"m4","role":"assistant","contentParts":[{"type":"image","storageKey":"k2"}]}
      ]
    }"#;
    let plan: Value = serde_json::from_str(&parse_session(session, 999).unwrap()).unwrap();
    assert_eq!(plan["id"], "s1");
    assert_eq!(plan["name"], "灯塔");
    assert_eq!(plan["provider"], "OPENAI");
    assert_eq!(plan["model"], "gpt-5");
    assert_eq!(plan["systemPrompt"], "人设一\n\n人设二");
    let messages = plan["messages"].as_array().unwrap();
    assert_eq!(messages.len(), 3);
    assert_eq!(messages[0]["index"], 2);
    assert_eq!(messages[0]["content"], "  保留两边空白  ");
    assert_eq!(messages[0]["timestamp"], 1_700_000_000_000_i64);
    assert_eq!(messages[1]["index"], 4);
    assert_eq!(messages[1]["content"], "第一段 \n\n第二段");
    assert_eq!(messages[1]["reasoning"], "推理");
    assert_eq!(messages[1]["imageKeys"], json!(["k1", "k1"]));
    assert_eq!(messages[1]["timestamp"], 1_700_000_005_000_i64);
    assert_eq!(messages[2]["index"], 6);
    assert_eq!(messages[2]["content"], "");
    assert_eq!(messages[2]["imageKeys"], json!(["k2"]));
    assert!(messages[2]["reasoning"].is_null());
}

#[test]
fn session_timestamps_prefer_numeric_strings_and_respect_key_presence() {
    let session = r#"{
      "messages":[
        {"role":"user","content":"iso","createdAt":"2024-01-02T03:04:05.678Z"},
        {"role":"user","content":"offset","timestamp":"2024-01-02T11:04:05+08:00"},
        {"role":"user","content":"numeric string","timestamp":"1700000000123"},
        {"role":"user","content":"created fallback","createdAt":1700000000999},
        {"role":"user","content":"null timestamp","timestamp":null,"createdAt":1700000000888},
        {"role":"user","content":"bad timestamp","timestamp":"garbage","createdAt":1700000000777},
        {"role":"user","content":"fraction ignored","timestamp":12.5,"createdAt":1700000000666}
      ]
    }"#;
    let plan: Value = serde_json::from_str(&parse_session(session, 4242).unwrap()).unwrap();
    let times: Vec<i64> = plan["messages"]
        .as_array()
        .unwrap()
        .iter()
        .map(|message| message["timestamp"].as_i64().unwrap())
        .collect();
    assert_eq!(
        times,
        vec![
            1_704_164_645_678,
            1_704_164_645_000,
            1_700_000_000_123,
            1_700_000_000_999,
            4242,
            4242,
            4242
        ]
    );
}

#[test]
fn session_defaults_and_missing_optional_fields() {
    let session = r#"{
      "id":"  ",
      "settings":null,
      "messages":[
        {"role":"user","content":"hi"},
        {"role":"assistant","reasoning":"   "},
        {"role":"user","contentParts":[{"type":"text","text":"   "},{"type":"image","storageKey":""}]},
        {"role":"system","content":"   "}
      ]
    }"#;
    let plan: Value = serde_json::from_str(&parse_session(session, 55).unwrap()).unwrap();
    assert_eq!(plan["id"], "  ");
    assert!(plan["name"].is_null());
    assert_eq!(plan["provider"], "DEEPSEEK");
    assert_eq!(plan["model"], "");
    assert!(plan["systemPrompt"].is_null());
    let messages = plan["messages"].as_array().unwrap();
    assert_eq!(messages.len(), 2);
    assert_eq!(messages[0]["timestamp"], 55);
    assert!(messages[0]["id"].is_null());
    assert_eq!(messages[1]["imageKeys"], json!([""]));
    assert_eq!(messages[1]["content"], "");
}

#[test]
fn invalid_or_non_object_sessions_are_distinct_from_empty_sessions() {
    assert!(parse_session("not json", 1).is_none());
    assert!(parse_session("[]", 1).is_none());
    assert!(parse_session("null", 1).is_none());
    let plan: Value = serde_json::from_str(&parse_session("{}", 1).unwrap()).unwrap();
    assert_eq!(plan["messages"], json!([]));
    assert_eq!(plan["provider"], "DEEPSEEK");
    let plan: Value =
        serde_json::from_str(&parse_session(r#"{"messages":"bad"}"#, 1).unwrap()).unwrap();
    assert_eq!(plan["messages"], json!([]));
}
