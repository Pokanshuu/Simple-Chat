use super::*;
use serde_json::Value;

const FIXTURE_SESSION: &str =
    include_str!("../../../../android-app/src/test/resources/chatbox-v3/minimal/sessions/s1.jsonl");
const FIXTURE_RESOURCES: &str =
    include_str!("../../../../android-app/src/test/resources/chatbox-v3/minimal/resources.jsonl");
const FIXTURE_COPILOTS: &str =
    include_str!("../../../../android-app/src/test/resources/chatbox-v3/minimal/copilots.json");

fn plan_of(session_jsonl: &str, resources: &str, now: i64) -> Value {
    let raw = parse_session(session_jsonl, resources, "", now).expect("session should parse");
    serde_json::from_str(&raw).expect("plan should be JSON")
}

fn ids(plan: &Value) -> Vec<&str> {
    plan["messages"]
        .as_array()
        .expect("messages")
        .iter()
        .map(|message| message["id"].as_str().expect("message id"))
        .collect()
}

#[test]
fn indexes_v3_resources_and_ignores_noise() {
    let index = index_resources(FIXTURE_RESOURCES);
    let parsed: Value = serde_json::from_str(&index).unwrap();
    assert_eq!(parsed["picture:img1"]["path"], "resources/000000.png");
    assert_eq!(parsed["picture:img1"]["mime"], "image/png");
    assert_eq!(index_resources("not json"), "{}");
    assert_eq!(index_resources(""), "{}");

    let noisy = [
        "not json",
        r#"{"type":"warning","resourceId":"ignored","path":"x"}"#,
        r#"{"type":"resource","resourceId":"k","path":"resources/000000.png","mimeType":"image/png"}"#,
        r#"{"type":"resource","resourceId":"k","path":"resources/000001.jpg","mimeType":"image/jpeg"}"#,
        r#"{"type":"resource","resourceId":"missing-path"}"#,
    ]
    .join("\n");
    let parsed: Value = serde_json::from_str(&index_resources(&noisy)).unwrap();
    assert_eq!(parsed["k"]["path"], "resources/000000.png");
    assert_eq!(parsed["k"]["mime"], "image/png");
    assert!(parsed.get("ignored").is_none());
    assert!(parsed.get("missing-path").is_none());
}

#[test]
fn maps_the_v3_fixture_to_session_and_message_plans() {
    let index = index_resources(FIXTURE_RESOURCES);
    let plan = plan_of(FIXTURE_SESSION, &index, 12345);

    assert_eq!(plan["id"], "s1");
    assert_eq!(plan["title"], "灯塔与雾");
    assert_eq!(plan["provider"], "DEEPSEEK");
    assert_eq!(plan["model"], "deepseek-chat");
    assert_eq!(plan["systemPrompt"], "你是冷静的叙述者。");
    assert_eq!(plan["starred"], true);
    assert_eq!(plan["createdAt"], 900);
    assert_eq!(plan["updatedAt"], 9000);

    // Preorder over the merged current/historical threads; system m0 and empty m5
    // are not importable.
    assert_eq!(ids(&plan), vec!["m1", "m2", "m3", "m4", "m2b", "m6", "m7"]);

    let message = |id: &str| {
        plan["messages"]
            .as_array()
            .unwrap()
            .iter()
            .find(|message| message["id"] == id)
            .unwrap_or_else(|| panic!("missing {id}"))
    };

    let m1 = message("m1");
    assert_eq!(m1["parentId"], "");
    assert_eq!(m1["variantIndex"], 0);
    assert_eq!(m1["active"], true);
    assert_eq!(m1["role"], "user");

    let m2 = message("m2");
    assert_eq!(m2["parentId"], "m1");
    assert_eq!(m2["variantIndex"], 0);
    assert_eq!(m2["active"], true);
    assert_eq!(m2["content"], "海雾漫上灯塔。");
    assert_eq!(m2["reasoning"], "先确定意象");
    assert_eq!(m2["model"], "deepseek-chat");
    assert_eq!(m2["imageKeys"], serde_json::json!([]));

    let m2b = message("m2b");
    assert_eq!(m2b["parentId"], "m1");
    assert_eq!(m2b["variantIndex"], 1);
    assert_eq!(m2b["active"], false);
    assert_eq!(m2b["content"], "另一种写法：雾像潮水。");
    assert_eq!(m2b["model"], "deepseek-reasoner");
    assert_eq!(m2b["createdAt"], 2100);

    let m3 = message("m3");
    assert_eq!(m3["parentId"], "m2");
    assert_eq!(m3["active"], true);
    assert_eq!(m3["imageKeys"], serde_json::json!(["picture:img1"]));

    let m4 = message("m4");
    assert_eq!(m4["parentId"], "m3");
    assert_eq!(m4["active"], true);
    assert_eq!(m4["createdAt"], 4000);
    // Missing resources are counted by the host; the key still survives so the
    // attachment lookup can report it.
    assert_eq!(m4["imageKeys"], serde_json::json!(["picture:missing"]));
    assert_eq!(m4["content"], "灯灭了。");

    // Historical thread roots are root-level variants after the active thread.
    let m6 = message("m6");
    assert_eq!(m6["parentId"], "");
    assert_eq!(m6["variantIndex"], 1);
    assert_eq!(m6["active"], true);
    let m7 = message("m7");
    assert_eq!(m7["parentId"], "m6");
    assert_eq!(m7["active"], true);
    assert!(plan["messages"]
        .as_array()
        .unwrap()
        .iter()
        .all(|message| message["id"] != "m0" && message["id"] != "m5"));
}

#[test]
fn maps_image_files_and_falls_back_to_message_provider_and_model() {
    let rows = [
        r#"{"type":"session","session":{"id":"f1","name":"文件图","activeThreadId":"f-t"}}"#,
        r#"{"type":"thread","thread":{"sessionId":"f1","threadId":"f-t","threadOrder":-1,"name":null,"createdAt":1,"rootMessageId":"u1","compactionPoints":[]}}"#,
        r#"{"type":"message","message":{"sessionId":"f1","threadId":"f-t","messageId":"u1","parentMessageId":null,"activeChildId":"a1","siblingOrder":0,"kind":"message","createdAt":10,"updatedAt":10,"branchId":null,"message":{"id":"u1","role":"user","contentParts":[{"type":"text","text":"看图"}],"files":[{"id":"file1","name":"photo.png","fileType":"image/png","storageKey":"file:img"},{"id":"file2","name":"notes.txt","fileType":"text/plain","storageKey":"file:doc"}]}}}"#,
        r#"{"type":"message","message":{"sessionId":"f1","threadId":"f-t","messageId":"a1","parentMessageId":"u1","activeChildId":null,"siblingOrder":0,"kind":"message","createdAt":20,"updatedAt":20,"branchId":null,"message":{"id":"a1","role":"assistant","aiProvider":"openai","modelId":"gpt-x","contentParts":[{"type":"text","text":"看到了"}]}}}"#,
    ]
    .join("\n");
    let resources = index_resources(
        r#"{"type":"resource","resourceId":"file:img","path":"resources/000000.png","mimeType":"image/png","contentType":"binary","size":68}"#,
    );
    let plan = plan_of(&rows, &resources, 99);

    assert_eq!(plan["provider"], "OPENAI");
    assert_eq!(plan["model"], "gpt-x");
    assert_eq!(plan["messages"].as_array().unwrap().len(), 2);
    let user = &plan["messages"][0];
    assert_eq!(user["imageKeys"], serde_json::json!(["file:img"]));
    let assistant = &plan["messages"][1];
    assert_eq!(assistant["model"], "gpt-x");
    assert_eq!(assistant["active"], true);
}

#[test]
fn maps_v3_copilots_with_the_shared_v2_rule_set() {
    let presets: Value = serde_json::from_str(&parse_copilots(FIXTURE_COPILOTS, 42)).unwrap();
    let preset = &presets[0];
    assert_eq!(preset["id"], "chatbox-c1");
    assert_eq!(preset["name"], "冷静叙述");
    assert_eq!(preset["content"], "保持克制，多用短句。");
    assert_eq!(preset["sortOrder"], 0);
    assert_eq!(preset["createdAt"], 42);
    assert_eq!(preset["updatedAt"], 42);

    assert_eq!(parse_copilots("not json", 1), "[]");
    assert_eq!(parse_copilots("[]", 1), "[]");
}

#[test]
fn rejects_invalid_sessions_and_returns_empty_plans_for_empty_conversations() {
    assert!(parse_session("not json", "{}", "", 1).is_none());
    assert!(parse_session("[]", "{}", "", 1).is_none());
    assert!(parse_session("", "{}", "", 1).is_none());
    // A message line that is valid JSON but not an object is malformed input.
    assert!(parse_session(
        "{\"type\":\"session\",\"session\":{\"id\":\"s\"}}\n[]",
        "{}",
        "",
        1
    )
    .is_none());
    // Missing header id falls back to the filename hint (decoded by the host).
    let hinted: Value =
        serde_json::from_str(&parse_session(r#"{"type":"session","session":{"name":"x"}}"#, "{}", "hint-id", 5).unwrap())
            .unwrap();
    assert_eq!(hinted["id"], "hint-id");

    let empty = plan_of(
        r#"{"type":"session","session":{"id":"e","name":"empty"}}"#,
        "{}",
        7,
    );
    assert_eq!(empty["id"], "e");
    assert_eq!(empty["messages"], serde_json::json!([]));
    assert_eq!(empty["provider"], "DEEPSEEK");
    assert_eq!(empty["model"], "");
    assert!(empty["createdAt"].is_null());
    assert_eq!(empty["updatedAt"], 7);
    assert!(empty["systemPrompt"].is_null());
}

#[test]
fn breaks_parent_cycles_and_falls_back_to_the_last_child_when_active_child_is_missing() {
    let rows = [
        r#"{"type":"session","session":{"id":"c1","name":"cycle","activeThreadId":"t"}}"#,
        r#"{"type":"thread","thread":{"sessionId":"c1","threadId":"t","threadOrder":-1,"rootMessageId":"m1"}}"#,
        r#"{"type":"message","message":{"threadId":"t","messageId":"m1","parentMessageId":"m2","activeChildId":"no-such-child","siblingOrder":0,"createdAt":10,"message":{"id":"m1","role":"user","contentParts":[{"type":"text","text":"one"}]}}}"#,
        r#"{"type":"message","message":{"threadId":"t","messageId":"m2","parentMessageId":"m1","activeChildId":null,"siblingOrder":0,"createdAt":20,"message":{"id":"m2","role":"assistant","contentParts":[{"type":"text","text":"two"}]}}}"#,
        r#"{"type":"message","message":{"threadId":"t","messageId":"m3","parentMessageId":"m2","activeChildId":null,"siblingOrder":0,"createdAt":30,"message":{"id":"m3","role":"user","contentParts":[{"type":"text","text":"three"}]}}}"#,
    ]
    .join("\n");
    let plan = plan_of(&rows, "{}", 0);
    assert_eq!(ids(&plan), vec!["m1", "m2", "m3"]);
    let messages = plan["messages"].as_array().unwrap();
    assert_eq!(messages[0]["parentId"], "");
    assert_eq!(messages[1]["parentId"], "m1");
    assert_eq!(messages[2]["parentId"], "m2");
    assert!(messages.iter().all(|message| message["active"] == true));
}

#[test]
fn resolves_created_time_from_messages_title_from_name_and_pins_starred() {
    let rows: [&str; 4] = [
        r#"{"type":"session","session":{"id":"t1","name":"No Meta","starred":true,"activeThreadId":"t"},"meta":{"sortOrder":0}}"#,
        r#"{"type":"thread","thread":{"sessionId":"t1","threadId":"t","threadOrder":-1,"rootMessageId":"u1"}}"#,
        r#"{"type":"message","message":{"threadId":"t","messageId":"u1","parentMessageId":null,"activeChildId":"a1","siblingOrder":0,"createdAt":100,"message":{"id":"u1","role":"user","contentParts":[{"type":"text","text":"q"}]}}}"#,
        r#"{"type":"message","message":{"threadId":"t","messageId":"a1","parentMessageId":"u1","activeChildId":null,"siblingOrder":0,"createdAt":300,"message":{"id":"a1","role":"assistant","contentParts":[{"type":"text","text":"a"}]}}}"#,
    ];
    // No meta.createdAt: createdAt falls back to the earliest kept message,
    // updatedAt to the latest, and starred conversations pin at updatedAt.
    let plan = plan_of(&rows.join("\n"), "{}", 999);
    assert_eq!(plan["title"], "No Meta");
    assert_eq!(plan["starred"], true);
    assert_eq!(plan["createdAt"], 100);
    assert_eq!(plan["updatedAt"], 300);
    assert_eq!(plan["pinnedAt"], 300);

    // Not starred -> pinnedAt is null.
    let not_starred = rows[0].replace("\"starred\":true,", "");
    let not_starred_rows = vec![not_starred.as_str(), rows[1], rows[2], rows[3]].join("\n");
    let plan = plan_of(&not_starred_rows, "{}", 999);
    assert_eq!(plan["starred"], false);
    assert!(plan["pinnedAt"].is_null());
    assert_eq!(plan["createdAt"], 100);

    // Header meta.createdAt wins over message times; updatedAt/pinnedAt take the
    // later of meta and the latest message (old Kotlin max(plan.updatedAt, max)).
    let with_meta = rows[0].replace(
        r#""meta":{"sortOrder":0}"#,
        r#""meta":{"sortOrder":0,"createdAt":500}"#,
    );
    let with_meta_rows = vec![with_meta.as_str(), rows[1], rows[2], rows[3]].join("\n");
    let plan = plan_of(&with_meta_rows, "{}", 999);
    assert_eq!(plan["createdAt"], 500);
    assert_eq!(plan["updatedAt"], 500);
    assert_eq!(plan["pinnedAt"], 500);

    let earlier_meta = rows[0].replace(
        r#""meta":{"sortOrder":0}"#,
        r#""meta":{"sortOrder":0,"createdAt":50}"#,
    );
    let earlier_meta_rows = vec![earlier_meta.as_str(), rows[1], rows[2], rows[3]].join("\n");
    let plan = plan_of(&earlier_meta_rows, "{}", 999);
    assert_eq!(plan["createdAt"], 50);
    assert_eq!(plan["updatedAt"], 300);
    assert_eq!(plan["pinnedAt"], 300);

    // A blank name stays null (`title = None` -> host localized fallback).
    let blank_name = rows[0].replace(r#""name":"No Meta""#, r#""name":"   ""#);
    let blank_name_rows = vec![blank_name.as_str(), rows[1], rows[2], rows[3]].join("\n");
    assert_eq!(plan_of(&blank_name_rows, "{}", 999)["title"], Value::Null);
}
