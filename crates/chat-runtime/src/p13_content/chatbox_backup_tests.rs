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

// ---------------------------------------------------------------------------
// P0-4: V2 mapped plan (V3-shaped tree), fallback UUIDs and titles
// ---------------------------------------------------------------------------

fn mapped_plan(session_json: &str, available: &str, now: i64) -> Value {
    serde_json::from_str(
        &plan_session(session_json, available, now).expect("mapped session should parse"),
    )
    .expect("mapped session JSON")
}

#[test]
fn md5_and_name_based_uuid_match_java_vectors() {
    let hex = |bytes: [u8; 16]| -> String {
        bytes.iter().map(|byte| format!("{byte:02x}")).collect()
    };
    assert_eq!(hex(md5(b"")), "d41d8cd98f00b204e9800998ecf8427e");
    assert_eq!(hex(md5(b"abc")), "900150983cd24fb0d6963f7d28e17f72");
    assert_eq!(
        hex(md5(b"message digest")),
        "f96b697d7cb7938d525a2f31aaf161d0"
    );
    assert_eq!(
        hex(md5(b"abcdefghijklmnopqrstuvwxyz")),
        "c3fcd3d76192e4007dfb496cca67e13b"
    );
    assert_eq!(
        hex(md5(
            b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        )),
        "d174ab98d277d9f5a5611c2c9f419d9f"
    );

    // Java `UUID.nameUUIDFromBytes`: MD5 + UUID v3 version/variant bits.
    assert_eq!(uuid_v3_name(b"abc"), "90015098-3cd2-3fb0-9696-3f7d28e17f72");
    assert_eq!(
        uuid_v3_name(b""),
        "d41d8cd9-8f00-3204-a980-0998ecf8427e"
    );
    let raw_messages = r#"[{"role":"user","content":"hi","timestamp":"2024-01-02T03:04:05.678Z"},{"role":"assistant","content":"yo","timestamp":1700000005000}]"#;
    assert_eq!(
        uuid_v3_name(raw_messages.as_bytes()),
        "4b734416-a214-30f2-9d70-f7f00607987d"
    );
    assert_eq!(
        uuid_v3_name(b"4b734416-a214-30f2-9d70-f7f00607987d#0"),
        "8cfacb60-64db-306e-b0ad-37ad5c17da79"
    );
    assert_eq!(
        uuid_v3_name(b"4b734416-a214-30f2-9d70-f7f00607987d#1"),
        "ab25fed8-f0b1-300b-ad57-0dfb3e0a6777"
    );
}

#[test]
fn kotlin_messages_array_reproduces_order_numbers_and_escapes() {
    // Key order, raw number spelling (1.50 / 1e3), escapes and non-ASCII all
    // matter because the old fallback hashed `List<JsonObject>.toString()`.
    let raw = r#"{
      "name": "x",
      "messages": [
        {"role":"user","content":"quote \" slash \\ newline\n tab\t unicode 中文 \u0001","timestamp":"1700000000000","extra":{"b":1,"a":1.50},"n":1e3},
        "ignored-as-non-object",
        42,
        {"role":"assistant","content":"yo","timestamp":1700000005000}
      ]
    }"#;
    let expected = r#"[{"role":"user","content":"quote \" slash \\ newline\n tab\t unicode 中文 \u0001","timestamp":"1700000000000","extra":{"b":1,"a":1.50},"n":1e3}, {"role":"assistant","content":"yo","timestamp":1700000005000}]"#;
    assert_eq!(kotlin_messages_array_string(raw).as_deref(), Some(expected));
    assert_eq!(
        fallback_session_id(raw).as_deref(),
        Some("29f45699-7dc9-3e20-a9a5-7b885b9df493")
    );
    // Missing/non-array messages serialize as [] (Kotlin asObjectList()).
    assert_eq!(kotlin_messages_array_string("{}").as_deref(), Some("[]"));
    assert_eq!(
        kotlin_messages_array_string(r#"{"messages":"bad"}"#).as_deref(),
        Some("[]")
    );
    assert_eq!(
        fallback_session_id("{}").as_deref(),
        Some("d7517139-8898-3e93-b198-0363e24189ce")
    );
}

#[test]
fn mapped_plan_resolves_missing_ids_parent_chain_and_timestamps() {
    // Same fixture as ChatboxBackupRulesTest `missing ids still use Kotlin name UUIDs`.
    let session = r#"{
        "name":"No IDs","messages":[
          {"role":"user","content":"hi","timestamp":"2024-01-02T03:04:05.678Z"},
          {"role":"assistant","content":"yo","timestamp":1700000005000}
        ]
    }"#;
    let plan = mapped_plan(session, "[]", 4242);
    assert_eq!(plan["id"], "013f1ce6-49ce-38bd-851e-ddf533cc874b");
    assert_eq!(plan["name"], "No IDs");
    assert_eq!(plan["title"], "No IDs");
    assert_eq!(plan["provider"], "DEEPSEEK");
    assert_eq!(plan["model"], "");
    assert_eq!(plan["createdAt"], 1_700_000_005_000_i64);
    assert_eq!(plan["updatedAt"], 1_704_164_645_678_i64);
    assert_eq!(plan["missingImageCount"], 0);
    let messages = plan["messages"].as_array().unwrap();
    assert_eq!(messages.len(), 2);
    assert_eq!(messages[0]["id"], "3d15a890-d7e3-3587-9454-002211e127ae");
    assert_eq!(messages[0]["parentId"], "");
    assert_eq!(messages[0]["variantIndex"], 0);
    assert_eq!(messages[0]["active"], true);
    assert_eq!(messages[0]["role"], "user");
    assert_eq!(messages[0]["content"], "hi");
    assert_eq!(messages[0]["createdAt"], 1_704_164_645_678_i64);
    assert_eq!(messages[1]["id"], "d02bf583-17cb-360d-8f7e-cf1c6f2dac62");
    assert_eq!(messages[1]["parentId"], "3d15a890-d7e3-3587-9454-002211e127ae");
    assert_eq!(messages[1]["variantIndex"], 0);
    assert_eq!(messages[1]["active"], true);
    assert_eq!(messages[1]["role"], "assistant");
    assert_eq!(messages[1]["content"], "yo");
    assert_eq!(messages[1]["createdAt"], 1_700_000_005_000_i64);

    // Explicit ids are kept; blank ids fall back per original message index.
    let explicit = r#"{"id":"s1","name":"Explicit","messages":[
        {"id":"u1","role":"user","content":"one","timestamp":10},
        {"id":"  ","role":"assistant","content":"two","timestamp":20},
        {"role":"user","content":"three","timestamp":5}
    ]}"#;
    let plan = mapped_plan(explicit, "[]", 0);
    assert_eq!(plan["id"], "s1");
    let messages = plan["messages"].as_array().unwrap();
    assert_eq!(messages.len(), 3);
    assert_eq!(messages[0]["id"], "u1");
    assert_eq!(messages[1]["id"], uuid_v3_name(b"s1#1"));
    assert_eq!(messages[2]["id"], uuid_v3_name(b"s1#2"));
    assert_eq!(messages[1]["parentId"], "u1");
    assert_eq!(messages[2]["parentId"], messages[1]["id"]);
    assert_eq!(plan["createdAt"], 5);
    assert_eq!(plan["updatedAt"], 20);
}

#[test]
fn mapped_plan_filters_pure_image_messages_by_available_keys_and_counts_missing() {
    let session = r#"{"id":"img","name":"Images","messages":[
        {"id":"m0","role":"user","content":"text","timestamp":10},
        {"id":"m1","role":"assistant","contentParts":[{"type":"image","storageKey":"a"}],"timestamp":20},
        {"id":"m2","role":"user","contentParts":[{"type":"image","storageKey":"missing"},{"type":"image","storageKey":"missing2"}],"timestamp":30},
        {"id":"m3","role":"assistant","contentParts":[{"type":"image","storageKey":"a"},{"type":"image","storageKey":"missing"}],"timestamp":40},
        {"id":"sys","role":"system","content":"sys"},
        {"id":"blank","role":"user","content":"   ","timestamp":50}
    ]}"#;

    // "a" resolves: m1 and m3 stay (m3's missing second key is counted), m2 is
    // dropped and m3's parent re-links to m1; the system/blank rows never enter.
    let plan = mapped_plan(session, r#"["a"]"#, 0);
    let messages = plan["messages"].as_array().unwrap();
    assert_eq!(
        messages
            .iter()
            .map(|message| message["id"].as_str().unwrap())
            .collect::<Vec<_>>(),
        vec!["m0", "m1", "m3"]
    );
    assert_eq!(messages[0]["parentId"], "");
    assert_eq!(messages[1]["parentId"], "m0");
    assert_eq!(messages[2]["parentId"], "m1");
    assert_eq!(messages[2]["imageKeys"], json!(["a", "missing"]));
    assert_eq!(plan["missingImageCount"], 3); // m2: missing+missing2, m3: missing
    assert_eq!(plan["createdAt"], 10);
    assert_eq!(plan["updatedAt"], 40);

    // Nothing resolves: only the text message survives; every candidate image
    // reference (m1: a, m2: missing+missing2, m3: a+missing) is counted.
    let plan = mapped_plan(session, "[]", 0);
    let messages = plan["messages"].as_array().unwrap();
    assert_eq!(messages.len(), 1);
    assert_eq!(messages[0]["id"], "m0");
    assert_eq!(plan["missingImageCount"], 5);
    assert_eq!(plan["createdAt"], 10);
    assert_eq!(plan["updatedAt"], 10);
}

#[test]
fn mapped_plan_title_blank_fallback_and_empty_invalid_sessions() {
    // Blank name -> title null (host uses localized fallback); raw name is kept
    // for EMPTY failure rows, and times aggregate over the kept messages only.
    let blank_name = r#"{"id":"b1","name":"   ","messages":[
        {"id":"m1","role":"user","content":"hi","timestamp":100}
    ]}"#;
    let plan = mapped_plan(blank_name, "[]", 0);
    assert_eq!(plan["name"], "   ");
    assert!(plan["title"].is_null());
    assert_eq!(plan["createdAt"], 100);
    assert_eq!(plan["updatedAt"], 100);

    // An image-only message whose images are missing leaves an empty plan but
    // still reports the missing reference.
    let image_only = r#"{"id":"b2","name":"Only image","messages":[
        {"id":"m1","role":"user","contentParts":[{"type":"image","storageKey":"gone"}],"timestamp":100}
    ]}"#;
    let plan = mapped_plan(image_only, "[]", 0);
    assert_eq!(plan["messages"], json!([]));
    assert_eq!(plan["missingImageCount"], 1);
    assert!(plan["createdAt"].is_null());
    assert!(plan["updatedAt"].is_null());

    // Missing/blank id falls back to the raw messages array; `{}` hashes `[]`.
    let plan = mapped_plan("{}", "[]", 5);
    assert_eq!(plan["id"], "d7517139-8898-3e93-b198-0363e24189ce");
    assert_eq!(plan["messages"], json!([]));
    assert_eq!(plan["missingImageCount"], 0);
    assert!(plan["name"].is_null());
    assert!(plan["title"].is_null());

    // Invalid session or malformed available-keys JSON is None.
    assert!(plan_session("not json", "[]", 1).is_none());
    assert!(plan_session("[]", "[]", 1).is_none());
    assert!(plan_session("{}", "not json", 1).is_none());
    assert!(plan_session("{}", r#"{"a":1}"#, 1).is_none());
    assert!(plan_session("{}", r#"[1,2]"#, 1).is_none());
    // The legacy export keeps its raw/nullable id and index/timestamp shape.
    let legacy: Value = serde_json::from_str(&parse_session(blank_name, 0).unwrap()).unwrap();
    assert_eq!(legacy["id"], "b1");
    assert_eq!(legacy["messages"][0]["index"], 0);
    assert_eq!(legacy["messages"][0]["timestamp"], 100);
    assert_eq!(legacy["messages"][0]["id"], "m1");
}
