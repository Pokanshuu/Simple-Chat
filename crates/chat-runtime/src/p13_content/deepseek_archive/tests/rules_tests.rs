use super::*;
use crate::p13_content::deepseek_archive::archive::archive_plan_json;
use crate::p13_content::deepseek_archive::message::{MessageError, MessageReader};
use crate::p13_content::deepseek_archive::plan::{branch_of_json, plan_session_json};
use crate::p13_content::deepseek_archive::scan::{SessionScanner, ShareScanner};
use crate::p13_content::deepseek_archive::share::{share_id_from_link, ShareError};
use serde_json::{json, Value};

const NOW: i64 = 1_800_000_000_000;

fn feed_session(text: &str, char_chunks: bool) -> Result<String, String> {
    let mut scanner = SessionScanner::new();
    if char_chunks {
        for ch in text.chars() {
            scanner.feed(&ch.to_string())?;
        }
    } else {
        scanner.feed(text)?;
    }
    scanner.finish()
}

fn plan_of(scan: &str, session_id: &str, fallback: &str) -> Option<Value> {
    plan_session_json(scan, session_id, fallback, NOW).map(|raw| serde_json::from_str(&raw).unwrap())
}

fn drafts(
    mode: &str,
    text: &str,
    plan: &Value,
    session_id: &str,
    char_chunks: bool,
) -> Vec<Value> {
    let mut reader = MessageReader::new(mode, &plan.to_string(), session_id).unwrap();
    let mut out = Vec::new();
    let mut collect = |batch: String| {
        let values: Vec<Value> = serde_json::from_str(&batch).unwrap();
        out.extend(values);
    };
    if char_chunks {
        for ch in text.chars() {
            collect(reader.feed(&ch.to_string()).expect("feed chunk"));
        }
    } else {
        collect(reader.feed(text).expect("feed"));
    }
    reader.finish().expect("finish");
    collect(reader.take_batch().expect("take batch"));
    out
}

fn export_session(messages: &str) -> String {
    format!(
        r#"{{"id":"s","title":"Title","current_message_id":1,"inserted_at":"2026-11-11T02:00:00.000Z","messages":[{messages}]}}"#
    )
}

fn export_case(session: &str, session_id: &str) -> (Value, Vec<Value>) {
    let scan = feed_session(session, false).expect("scan");
    let plan = plan_of(&scan, session_id, "Fallback").expect("plan");
    let drafts = drafts("EXPORT", session, &plan, session_id, false);
    (plan, drafts)
}

// ---------------------------------------------------------------------------
// Scan / plan
// ---------------------------------------------------------------------------

#[test]
fn scan_reads_header_skeleton_and_bounded_request_heads() {
    let raw = r#"{
      "id":"s1","title":"周末安排","pinned":true,"current_message_id":3,
      "inserted_at":"2026-11-11T02:00:00.000Z",
      "unknown":{"deep":[1,2,3]},
      "messages":[
        {"id":1,"parent_id":null,"role":"USER",
         "fragments":[{"type":"REQUEST","content":"周末去哪"}]},
        {"id":2,"parent_id":1,"role":"ASSISTANT",
         "fragments":[{"type":"RESPONSE","content":"去公园吧"}]}
      ]}"#;
    let scan: Value = serde_json::from_str(&feed_session(raw, false).unwrap()).unwrap();
    assert_eq!(scan["header"]["title"], "周末安排");
    assert_eq!(scan["messages"].as_array().unwrap().len(), 2);
    assert_eq!(scan["messages"][0]["id"], 1);
    assert_eq!(scan["messages"][0]["parentId"], Value::Null);
    assert_eq!(scan["messages"][0]["role"], "USER");
    assert_eq!(scan["messages"][0]["requestHead"], "周末去哪");
    assert_eq!(scan["messages"][1]["requestHead"], Value::Null);

    // Chunking at arbitrary characters must not change the scan.
    assert_eq!(
        serde_json::from_str::<Value>(&feed_session(raw, true).unwrap()).unwrap(),
        scan
    );

    // JSON-looking text inside content is not mistaken for structure.
    let tricky = "看这段 {\"a\":[1,2],\"b\":\"}\"} 还有 \"引号\" 与逗号, 以及 中";
    let session = json!({
        "id": "s4", "title": "转义", "current_message_id": 2,
        "messages": [
            {"id": 1, "parent_id": null, "role": "USER",
             "fragments": [{"type": "REQUEST", "content": tricky}]},
            {"id": 2, "parent_id": 1, "role": "ASSISTANT",
             "fragments": [{"type": "RESPONSE", "content": "结尾"}]}
        ]
    })
    .to_string();
    let scan: Value = serde_json::from_str(&feed_session(&session, true).unwrap()).unwrap();
    assert_eq!(scan["messages"][0]["requestHead"], tricky);
}

#[test]
fn plan_keeps_the_whole_tree_variants_and_active_branch() {
    let raw = r#"{
      "id":"s9","title":"带分支","current_message_id":4,
      "inserted_at":"2026-11-11T02:00:00.000Z","updated_at":"2026-11-11T02:00:01.000Z",
      "messages":[
        {"id":1,"parent_id":null,"role":"USER","status":"FINISHED","fragments":[{"type":"REQUEST","content":"问题"}]},
        {"id":2,"parent_id":1,"role":"ASSISTANT","status":"FINISHED","fragments":[{"type":"RESPONSE","content":"旧回答"}]},
        {"id":3,"parent_id":1,"role":"ASSISTANT","status":"FINISHED","fragments":[{"type":"RESPONSE","content":"新回答"}]},
        {"id":4,"parent_id":3,"role":"USER","status":"FINISHED","fragments":[{"type":"REQUEST","content":"接着问"}]}
      ]}"#;
    let scan = feed_session(raw, false).unwrap();
    let plan = plan_of(&scan, "s9", "Fallback").unwrap();
    assert_eq!(plan["sessionId"], "s9");
    assert_eq!(plan["header"]["id"], "deepseek-s9");
    assert_eq!(plan["header"]["title"], "带分支");
    assert_eq!(plan["header"]["mode"], "CREATIVE");
    assert_eq!(plan["header"]["provider"], "DEEPSEEK");
    assert_eq!(plan["header"]["pinned"], false);
    assert_eq!(plan["header"]["pinnedAt"], Value::Null);
    assert_eq!(plan["createdAt"], 1_794_362_400_000i64);
    assert_eq!(plan["header"]["updatedAt"], 1_794_362_401_000i64);
    assert_eq!(
        plan["kept"],
        json!([
            {"id": 1, "parentId": null},
            {"id": 2, "parentId": 1},
            {"id": 3, "parentId": 1},
            {"id": 4, "parentId": 3}
        ])
    );
    assert_eq!(
        plan["variantIndex"],
        json!([
            {"id": 1, "variantIndex": 0},
            {"id": 2, "variantIndex": 0},
            {"id": 3, "variantIndex": 1},
            {"id": 4, "variantIndex": 0}
        ])
    );
    assert_eq!(plan["active"], json!([1, 3, 4]));
    assert_eq!(plan["repairs"], 0);
}

#[test]
fn plan_repairs_orphans_and_cycles_preserving_all_ids() {
    let raw = r#"{"id":"s10","title":"断链","current_message_id":1,"messages":[
      {"id":1,"parent_id":null,"role":"USER","fragments":[{"type":"REQUEST","content":"问题"}]},
      {"id":7,"parent_id":999,"role":"ASSISTANT","fragments":[{"type":"RESPONSE","content":"孤儿"}]}
    ]}"#;
    let scan = feed_session(raw, false).unwrap();
    let plan = plan_of(&scan, "s10", "Fallback").unwrap();
    assert_eq!(
        plan["kept"],
        json!([{"id": 1, "parentId": null}, {"id": 7, "parentId": null}])
    );
    assert_eq!(plan["repairs"], 1);

    let old = r#"{"id":"old","title":"Old","inserted_at":"2023-01-01T00:00:00Z","messages":[
      {"id":1,"parent_id":99},{"id":2,"parent_id":3},{"id":3,"parent_id":2}
    ]}"#;
    let plan = plan_of(&feed_session(old, false).unwrap(), "old", "Fallback").unwrap();
    assert_eq!(plan["kept"].as_array().unwrap().len(), 3);
    assert_eq!(plan["repairs"], 2);
    assert_eq!(plan["header"]["createdAt"], 1_672_531_200_000i64);
    // 2→3→2 cycle: starting from id 2 breaks parent[2] (null); 1 is an orphan.
    let mut parent_of = std::collections::HashMap::new();
    for entry in plan["kept"].as_array().unwrap() {
        parent_of.insert(entry["id"].as_i64().unwrap(), entry["parentId"].as_i64());
    }
    for id in parent_of.keys() {
        let mut seen = std::collections::HashSet::new();
        let mut cursor = Some(*id);
        while let Some(current) = cursor {
            assert!(seen.insert(current), "cycle remains at {id}");
            cursor = parent_of.get(&current).copied().flatten();
        }
    }

    let empty = r#"{"messages":[]}"#;
    let plan = plan_of(&feed_session(empty, false).unwrap(), "s", "Fallback").unwrap();
    assert_eq!(plan["kept"], json!([]));
    assert_eq!(plan["header"]["id"], "deepseek-s");
}

#[test]
fn plan_title_fallback_budget_pinned_and_times() {
    let raw = r#"{"id":"s1","title":"周末安排","pinned":true,"current_message_id":3,
      "inserted_at":"2026-11-11T02:33:23.270Z","updated_at":"2026-11-11T02:40:00.000Z",
      "messages":[
        {"id":1,"parent_id":null,"role":"USER","fragments":[{"type":"REQUEST","content":"这条提问会被拿去当标题"}]},
        {"id":2,"parent_id":1,"role":"ASSISTANT","fragments":[{"type":"RESPONSE","content":"旧回答"}]},
        {"id":3,"parent_id":1,"role":"USER","fragments":[{"type":"REQUEST","content":"另一个问题"}]}
      ]}"#;
    let plan = plan_of(&feed_session(raw, false).unwrap(), "s1", "Fallback").unwrap();
    assert_eq!(plan["header"]["title"], "周末安排");
    assert_eq!(plan["header"]["pinned"], true);
    assert_eq!(plan["header"]["pinnedAt"], 1_794_364_800_000i64);
    assert_eq!(plan["header"]["createdAt"], 1_794_364_403_270i64);

    let untitled = r#"{"id":"s2","title":null,"current_message_id":2,"messages":[
      {"id":1,"parent_id":null,"role":"USER","fragments":[{"type":"REQUEST","content":"  这条提问会被拿去当标题  "}]},
      {"id":2,"parent_id":1,"role":"ASSISTANT","fragments":[{"type":"RESPONSE","content":"ok"}]}
    ]}"#;
    let plan = plan_of(&feed_session(untitled, false).unwrap(), "s2", "Fallback").unwrap();
    assert_eq!(plan["header"]["title"], "这条提问会被拿去当标题");
    assert_eq!(plan["header"]["pinnedAt"], Value::Null);

    // Missing inserted_at falls back to the host clock; missing updated_at to inserted_at.
    let now_only = r#"{"id":"n","messages":[]}"#;
    let plan = plan_of(&feed_session(now_only, false).unwrap(), "n", "Fallback").unwrap();
    assert_eq!(plan["header"]["createdAt"], NOW);
    assert_eq!(plan["header"]["updatedAt"], NOW);

    // Numeric seconds (including fractional) parse like Instant fallback.
    let numeric = r#"{"id":"n","inserted_at":1700000000.5,"messages":[]}"#;
    let plan = plan_of(&feed_session(numeric, false).unwrap(), "n", "Fallback").unwrap();
    assert_eq!(plan["header"]["createdAt"], 1_700_000_000_500i64);

    // A non-branch user request is not used for the title fallback.
    let branch = r#"{"id":"b","current_message_id":2,"messages":[
      {"id":1,"parent_id":null,"role":"USER","fragments":[{"type":"REQUEST","content":"旧分支问题"}]},
      {"id":2,"parent_id":null,"role":"USER","fragments":[{"type":"REQUEST","content":"当前分支问题"}]}
    ]}"#;
    let plan = plan_of(&feed_session(branch, false).unwrap(), "b", "Fallback").unwrap();
    assert_eq!(plan["header"]["title"], "当前分支问题");

    // 24 UTF-16 units max, and only the first 32 captured heads participate.
    let long = "长".repeat(30);
    let long_head = json!({"id": "l", "messages": [{
        "id": 1, "parent_id": null, "role": "USER",
        "fragments": [{"type": "REQUEST", "content": long}]
    }]}).to_string();
    let plan = plan_of(&feed_session(&long_head, false).unwrap(), "l", "Fallback").unwrap();
    assert_eq!(plan["header"]["title"].as_str().unwrap().chars().count(), 24);

    let mut many = String::from(r#"{"id":"m","messages":["#);
    for index in 1..=33 {
        if index > 1 {
            many.push(',');
        }
        many.push_str(&format!(
            r#"{{"id":{index},"parent_id":null,"role":"USER","fragments":[{{"type":"REQUEST","content":"问题{index}"}}]}}"#
        ));
    }
    many.push_str("]}");
    let plan = plan_of(&feed_session(&many, false).unwrap(), "m", "Fallback").unwrap();
    // Head #33 is beyond the 32-head scan budget: fallback title is used.
    assert_eq!(plan["header"]["title"], "Fallback");
}

#[test]
fn branch_of_and_duplicate_ids() {
    let request = json!({
        "messages": [
            {"id": 1, "parentId": null}, {"id": 2, "parentId": 1},
            {"id": 3, "parentId": 1}, {"id": 4, "parentId": 3}
        ],
        "currentId": 4
    })
    .to_string();
    assert_eq!(
        branch_of_json(&request).unwrap(),
        "[1,3,4]"
    );
    let request = json!({"messages":[{"id":7,"parentId":null},{"id":9,"parentId":7}]}).to_string();
    assert_eq!(branch_of_json(&request).unwrap(), "[7,9]");
    assert_eq!(branch_of_json(&json!({"messages":[]}).to_string()).unwrap(), "[]");
    assert_eq!(branch_of_json("[]"), None);

    let duplicate = r#"{"messages":[{"id":1},{"id":1}]}"#;
    let scan = feed_session(duplicate, false).unwrap();
    assert_eq!(plan_session_json(&scan, "d", "Fallback", NOW), None);
}

// ---------------------------------------------------------------------------
// Message reader (export)
// ---------------------------------------------------------------------------

#[test]
fn export_message_reader_maps_fragments_thinking_status_and_images() {
    let raw = r#"{"id":"s1","title":"周末安排","pinned":true,"current_message_id":3,
      "inserted_at":"2026-11-11T02:33:23.270Z","updated_at":"2026-11-11T02:40:00.000Z",
      "messages":[
        {"id":1,"parent_id":null,"role":"USER","status":"FINISHED","inserted_at":"2026-11-11T02:33:23.270Z",
         "fragments":[{"type":"REQUEST","content":"周末去哪"},
           {"type":"FILE","files":[{"is_image":true,"export_path":"chat_sessions/s1_files/f1_a.jpg","file_name":"图 10×10"},{"is_image":false,"export_path":null}]}]},
        {"id":2,"parent_id":1,"role":"ASSISTANT","status":"FINISHED","inserted_at":"2026-11-11T02:33:30.000Z",
         "fragments":[{"type":"THINK","content":"先想天气","elapsed_secs":5},
           {"type":"TOOL_SEARCH","queries":["天气"],"results":[]},
           {"type":"RESPONSE","content":"去公园吧"}]},
        {"id":3,"parent_id":2,"role":"USER","status":"FINISHED","inserted_at":"2026-11-11T02:39:00.000Z",
         "fragments":[{"type":"REQUEST","content":"好"}]}
      ]}"#;
    let (plan, iows) = export_case(raw, "s1");
    assert_eq!(plan["header"]["title"], "周末安排");
    assert_eq!(iows.len(), 3);
    let user = &iows[0];
    assert_eq!(user["id"], "deepseek-s1-1");
    assert_eq!(user["role"], "user");
    assert_eq!(user["content"], "周末去哪");
    assert_eq!(user["parentId"], "");
    assert_eq!(user["createdAt"], 1_794_364_403_270i64);
    assert_eq!(user["timeline"], json!([]));
    assert_eq!(user["images"], json!([{"path":"chat_sessions/s1_files/f1_a.jpg","name":"图 10×10"}]));

    let reply = &iows[1];
    assert_eq!(reply["role"], "assistant");
    assert_eq!(reply["content"], "去公园吧");
    assert_eq!(reply["reasoning"], "先想天气");
    assert_eq!(reply["thinkingMs"], 5000);
    assert_eq!(reply["parentId"], "deepseek-s1-1");
    assert_eq!(reply["status"], "DONE");
    assert_eq!(reply["stopReason"], Value::Null);
    assert_eq!(
        reply["timeline"],
        json!([
            {"type":"thinking","thinking":"先想天气","startedAt":0,"endedAt":5000},
            {"type":"tool_use","id":"archive-0","name":"archive","kind":"web_search","action":"search","queries":["天气"],"url":"","pattern":""},
            {"type":"search_result","toolUseId":"archive-0","kind":"web_search","results":[],"failed":false},
            {"type":"text","text":"去公园吧"}
        ])
    );

    // Character-by-character feeding yields identical drafts.
    let scan = feed_session(raw, true).unwrap();
    let plan2 = plan_of(&scan, "s1", "Fallback").unwrap();
    let iows2 = drafts("EXPORT", raw, &plan2, "s1", true);
    assert_eq!(iows, iows2);
}

#[test]
fn export_message_reader_handles_templates_statuses_and_tool_timeline_details() {
    let status_session = |status: &str| {
        export_session(&format!(
            r#"{{"id":1,"parent_id":null,"role":"ASSISTANT","status":"{status}",
                 "fragments":[{{"type":"RESPONSE","content":"x"}}]}}"#
        ))
    };
    for (raw_status, expected) in [
        ("FINISHED", "DONE"),
        ("INCOMPLETE", "STOPPED"),
        ("WIP", "STOPPED"),
        ("FAILED", "ERROR"),
        ("TIMEOUT", "ERROR"),
        ("CONTEXT_LENGTH_EXCEEDED", "ERROR"),
        ("CONTENT_FILTER", "DONE"),
    ] {
        let (_, iows) = export_case(&status_session(raw_status), "s");
        assert_eq!(iows[0]["status"], expected, "status {raw_status}");
    }

    let raw = export_session(
        r#"{"id":1,"parent_id":null,"role":"ASSISTANT","status":"CONTENT_FILTER",
            "fragments":[{"type":"TEMPLATE_RESPONSE","content":"换个话题吧"}]}"#,
    );
    let (_, iows) = export_case(&raw, "s2");
    assert_eq!(iows[0]["content"], "换个话题吧");
    assert_eq!(iows[0]["status"], "DONE");
    assert_eq!(iows[0]["stopReason"], "refusal");
    assert_eq!(iows[0]["timeline"], json!([]));

    // TOOL_OPEN / TOOL_FIND / READ_LINK + multiple thinking fragments + citations.
    let raw = export_session(
        r#"{"id":1,"parent_id":null,"role":"ASSISTANT","status":"FINISHED",
            "fragments":[
              {"type":"THINK","content":"think one","elapsed_secs":1.25},
              {"type":"THINK","content":"think two","elapsed_secs":2.5},
              {"type":"TOOL_SEARCH","queries":["q"],"results":[{"url":"https://example.com","title":"Example","snippet":"Snippet","site_name":"Site","published_at":"2026-01-01T00:00:00Z"}],"references":[{"urls":["https://example.com"]}]},
              {"type":"TOOL_OPEN","url":"https://example.com","title":"Opened","snippet":"Page","site_name":"Example"},
              {"type":"TOOL_FIND","pattern":"needle","status":"NO_RESULT"},
              {"type":"READ_LINK","results":[{"signature":"signed","url":"https://example.com","title":"R1"},{"url":"https://example.com/no-sig"}]},
              {"type":"RESPONSE","content":"Answer [reference:0] [reference:9] done"}
            ]}"#,
    );
    let (_, iows) = export_case(&raw, "s");
    let msg = &iows[0];
    assert_eq!(msg["reasoning"], "think one\nthink two");
    assert_eq!(msg["thinkingMs"], 3750);
    assert_eq!(msg["content"], "Answer [reference:0] [reference:9] done");
    let timeline = msg["timeline"].as_array().unwrap();
    assert_eq!(timeline.len(), 11, "timeline: {timeline:?}");
    // THINK blocks appear only when timeline is initialized by the first tool.
    assert_eq!(timeline[0]["type"], "thinking");
    assert_eq!(timeline[1]["type"], "thinking");
    assert_eq!(timeline[2]["kind"], "web_search");
    let results = &timeline[3]["results"];
    assert_eq!(results[0]["url"], "https://example.com");
    assert_eq!(results[0]["title"], "Example");
    assert_eq!(results[0]["siteName"], "Site");
    assert_eq!(results[0]["snippet"], "Snippet");
    assert_eq!(results[0]["pageAge"], "2026-01-01T00:00:00Z");
    assert_eq!(timeline[4]["action"], "open_page");
    assert_eq!(timeline[5]["title"], "Opened");
    assert_eq!(timeline[5]["snippet"], "Page");
    assert_eq!(timeline[6]["action"], "find_in_page");
    assert_eq!(timeline[6]["pattern"], "needle");
    assert_eq!(timeline[7]["failed"], true);
    assert_eq!(timeline[8]["kind"], "archive_read_link");
    assert_eq!(timeline[8]["action"], "open_page");
    assert_eq!(timeline[9]["signature"], "signed");
    // Response text gets citations from the final references, and markers are stripped.
    assert_eq!(msg["timeline"].as_array().unwrap().len(), 11);
    let text_block = msg["timeline"]
        .as_array()
        .unwrap()
        .iter()
        .find(|block| block["type"] == "text")
        .unwrap();
    assert_eq!(text_block["text"], "Answer   done");
    assert_eq!(text_block["citations"].as_array().unwrap().len(), 1);
    assert_eq!(text_block["citations"][0]["url"], "https://example.com");
    assert_eq!(text_block["citations"][0]["citedText"], "Answer ");
}

#[test]
fn export_message_reader_enforces_plan_membership_and_keeps_orders() {
    // The reader emits only planned messages; an unplanned id is an error.
    let session = export_session(
        r#"{"id":1,"parent_id":null,"role":"USER","fragments":[{"type":"REQUEST","content":"hi"}]}"#,
    );
    let scan = feed_session(&session, false).unwrap();
    let plan = plan_of(&scan, "s", "Fallback").unwrap();
    let foreign = json!({
        "kept": [{"id": 2, "parentId": null}],
        "variantIndex": [{"id": 2, "variantIndex": 0}],
        "active": [2],
        "createdAt": 1
    })
    .to_string();
    let mut reader = MessageReader::new("EXPORT", &foreign, "s").unwrap();
    let error = reader.feed(&session).unwrap_err();
    assert!(matches!(error, MessageError::Parse(_)));
    assert!(session.contains("\"id\":1"));
    assert!(plan["kept"].as_array().unwrap().len() == 1);

    // Malformed JSON / non-object root / invalid ids fail.
    assert!(feed_session("[]", false).is_err());
    assert!(feed_session("", false).is_err());
    assert!(feed_session(r#"{"messages":[{"id":"no"}]}"#, false).is_err());
    assert!(feed_session(r#"{"messages":[{"id":1,"fragments":{}}]}"#, false).is_err());

    // Pieces from two different branches keep source order in output.
    let raw = export_session(
        r#"{"id":2,"parent_id":1,"role":"ASSISTANT","fragments":[{"type":"RESPONSE","content":"b"}]},
           {"id":1,"parent_id":null,"role":"USER","fragments":[{"type":"REQUEST","content":"a"}]}"#,
    );
    let (_, iows) = export_case(&raw, "s");
    assert_eq!(
        iows.iter().map(|m| m["id"].as_str().unwrap()).collect::<Vec<_>>(),
        vec!["deepseek-s-2", "deepseek-s-1"]
    );
}

// ---------------------------------------------------------------------------
// Share link / preview / import
// ---------------------------------------------------------------------------

const SHARE_PAYLOAD: &str = r#"{"code":0,"data":{"biz_code":0,"biz_data":{"title":"A shared branch tree","messages":[
  {"message_id":1,"parent_id":null,"role":"USER","content":"Question","inserted_at":1700000000.5,"fragments":[{"type":"REQUEST","content":"Question"},{"type":"FILE","files":[{"id":"file-1","file_name":"lost.png","is_image":true}]}]},
  {"message_id":2,"parent_id":1,"role":"ASSISTANT","status":"FINISHED","fragments":[
    {"type":"THINK","content":"thinking trace","elapsed_secs":1.25},
    {"type":"TOOL_SEARCH","queries":["topic"],"results":[{"url":"https://example.com","title":"Example","snippet":"Source"}]},
    {"type":"RESPONSE","content":"Answer [reference:0]","references":[{"urls":["https://example.com"]}]}
  ]},
  {"message_id":3,"parent_id":1,"role":"ASSISTANT","status":"FINISHED","fragments":[{"type":"RESPONSE","content":"Alternative"}]},
  {"message_id":4,"parent_id":2,"role":"USER","content":"Follow-up","fragments":[{"type":"REQUEST","content":"Follow-up"}]},
  {"message_id":5,"parent_id":4,"role":"ASSISTANT","status":"FINISHED","fragments":[{"type":"RESPONSE","content":"Last answer"}]}
]}}}"#;

#[test]
fn share_links_accept_only_https_deepseek_share_urls() {
    assert_eq!(
        share_id_from_link(" https://chat.deepseek.com/share/Example_123/?x=1#foo "),
        Some("Example_123".into())
    );
    assert_eq!(
        share_id_from_link("https://chat.deepseek.com/share/%45xample_123"),
        Some("Example_123".into())
    );
    let too_long = format!("https://chat.deepseek.com/share/{}", "a".repeat(129));
    for bad in [
        "http://chat.deepseek.com/share/id".to_string(),
        "https://chat.deepseek.com.example.org/share/id".to_string(),
        "https://chat.deepseek.com:8443/share/id".to_string(),
        "https://user@chat.deepseek.com/share/id".to_string(),
        "https://chat.deepseek.com/share/a%2Fb".to_string(),
        "https://chat.deepseek.com/share/id/extra".to_string(),
        "https://chat.deepseek.com/share/".to_string(),
        "https://chat.deepseek.com/share/a.b".to_string(),
        "https://chat.deepseek.com/other/id".to_string(),
        too_long,
        "not a url".to_string(),
    ] {
        assert_eq!(share_id_from_link(&bad), None, "{bad}");
    }
    assert_eq!(
        share_id_from_link("https://chat.deepseek.com:443/share/id_1-2"),
        Some("id_1-2".into())
    );
}

fn share_preview(payload: &str, char_chunks: bool) -> Result<Value, ShareError> {
    let mut scanner = ShareScanner::new();
    if char_chunks {
        for ch in payload.chars() {
            scanner.feed(&ch.to_string()).map_err(ShareError::Parse)?;
        }
    } else {
        scanner.feed(payload).map_err(ShareError::Parse)?;
    }
    let raw = scanner.finish("example", "Fallback", 1_700_000_000_000)?;
    Ok(serde_json::from_str(&raw).unwrap())
}

#[test]
fn share_preview_and_import_match_the_old_behavior() {
    let preview = share_preview(SHARE_PAYLOAD, false).unwrap();
    assert_eq!(preview["title"], "A shared branch tree");
    assert_eq!(preview["messages"], 5);
    assert_eq!(preview["attachments"], 1);
    assert_eq!(preview["excerpt"], "Question");
    let plan = &preview["plan"];
    assert_eq!(plan["header"]["id"], "deepseek-share-example");
    assert_eq!(
        plan["active"],
        json!([1, 2, 4, 5])
    );
    // variantIndex: messages 2 and 3 are siblings (0/1); message 2 is active.
    let variants = plan["variantIndex"].as_array().unwrap();
    assert_eq!(
        variants
            .iter()
            .find(|entry| entry["id"] == 2)
            .unwrap()["variantIndex"],
        0
    );
    assert_eq!(
        variants
            .iter()
            .find(|entry| entry["id"] == 3)
            .unwrap()["variantIndex"],
        1
    );

    let iows = drafts("SHARE", SHARE_PAYLOAD, plan, "share-example", false);
    assert_eq!(iows.len(), 5);
    assert_eq!(
        iows.iter().map(|m| m["parentId"].as_str().unwrap()).collect::<Vec<_>>(),
        vec![
            "",
            "deepseek-share-example-1",
            "deepseek-share-example-1",
            "deepseek-share-example-2",
            "deepseek-share-example-4"
        ]
    );
    assert_eq!(
        iows.iter().map(|m| m["variantIndex"].as_i64().unwrap()).collect::<Vec<_>>(),
        vec![0, 0, 1, 0, 0]
    );
    assert_eq!(iows[1]["active"], true);
    assert_eq!(iows[2]["active"], false);
    assert_eq!(iows[0]["createdAt"], 1_700_000_000_500i64);
    assert_eq!(iows[1]["reasoning"], "thinking trace");
    assert_eq!(iows[1]["thinkingMs"], 1250);
    assert_eq!(iows[1]["content"], "Answer [reference:0]");
    assert!(iows[1]["timeline"]
        .as_array()
        .unwrap()
        .iter()
        .any(|block| block["type"] == "search_result"));
    let text_block = iows[1]["timeline"]
        .as_array()
        .unwrap()
        .iter()
        .find(|block| block["type"] == "text")
        .unwrap();
    assert_eq!(text_block["text"], "Answer ");
    assert_eq!(text_block["citations"][0]["url"], "https://example.com");

    // Same result when every character arrives as its own chunk.
    let preview_chunked = share_preview(SHARE_PAYLOAD, true).unwrap();
    assert_eq!(preview_chunked, preview);
    let iows_chunked = drafts("SHARE", SHARE_PAYLOAD, &preview_chunked["plan"], "share-example", true);
    assert_eq!(iows_chunked, iows);

    // Share import reader rejects non-zero envelope codes and malformed payloads.
    for payload in [
        SHARE_PAYLOAD.replace("\"code\":0", "\"code\":1"),
        SHARE_PAYLOAD.replace("\"biz_code\":0", "\"biz_code\":-1"),
    ] {
        let mut reader = MessageReader::new("SHARE", &plan.to_string(), "share-example").unwrap();
        let error = reader.feed(&payload).unwrap_err();
        assert!(matches!(error, MessageError::ShareUnavailable), "{error:?}");
    }
}

#[test]
fn share_title_excerpt_and_error_cases() {
    let payload_with = |title: Value, first: &str, second: &str| {
        json!({
            "code": 0,
            "data": {"biz_code": 0, "biz_data": {"title": title, "messages": [
                {"message_id": 1, "role": "USER", "fragments": [{"type": "REQUEST", "content": first}]},
                {"message_id": 2, "role": "ASSISTANT", "fragments": [{"type": "RESPONSE", "content": second}]}
            ]}}
        })
        .to_string()
    };

    // Generic title falls back to the first non-blank line of the first user prompt.
    let preview = share_preview(&payload_with(json!("Shared Conversation"), " First line\nsecond", "ignored"), false).unwrap();
    assert_eq!(preview["title"], "First line");
    assert_eq!(preview["excerpt"], "First line\nsecond");
    let preview = share_preview(&payload_with(json!("shared conversation"), "  x  ", "y"), false).unwrap();
    assert_eq!(preview["title"], "x");

    // Missing / blank title falls back to the user prompt; no usable prompt uses fallbackTitle.
    let payload = json!({"code":0,"data":{"biz_code":0,"biz_data":{"messages":[
        {"message_id":1,"role":"ASSISTANT","content":"assistant first"}
    ]}}})
    .to_string();
    let preview = share_preview(&payload, false).unwrap();
    assert_eq!(preview["title"], "Fallback");
    assert_eq!(preview["excerpt"], "assistant first");

    // Excerpt trims and truncates to 160 UTF-16 units.
    let long = "字".repeat(200);
    let preview = share_preview(&payload_with(json!("T"), &format!("  {long}  "), "x"), false).unwrap();
    assert_eq!(preview["excerpt"].as_str().unwrap().chars().count(), 160);

    // errors: no messages, bad code, malformed JSON
    let no_messages = json!({"code":0,"data":{"biz_code":0,"biz_data":{"title":"T","messages":[]}}}).to_string();
    assert_eq!(share_preview(&no_messages, false), Err(ShareError::NoText));
    let closed = json!({"code":0,"data":{"biz_code":0,"biz_data":{"messages":[
        {"message_id":1,"role":"USER","fragments":[{"type":"REQUEST","content":"hi"}]}
    ]}}}).to_string();
    assert!(share_preview(&closed, true).is_ok());
    let bad_code = closed.replace("\"code\":0", "\"code\":\"nope\"");
    assert_eq!(share_preview(&bad_code, false), Err(ShareError::Unavailable));
    assert!(matches!(share_preview("{not json", false), Err(ShareError::Parse(_))));
    let not_object = "[]";
    assert!(matches!(share_preview(not_object, false), Err(ShareError::Parse(_))));
}

// ---------------------------------------------------------------------------
// Archive routing
// ---------------------------------------------------------------------------

fn archive(manifest: Option<&str>, index: Option<&str>, entries: &[&str]) -> Value {
    let request = json!({
        "manifestRaw": manifest,
        "indexRaw": index,
        "entries": entries,
    })
    .to_string();
    serde_json::from_str(&archive_plan_json(&request).expect("archive plan")).unwrap()
}

#[test]
fn archive_plan_detects_versions_and_routes_manifest_errors() {
    let sessions = ["manifest.json", "chat_sessions/a.json", "chat_sessions/b.json"];
    let ok = archive(Some(r#"{"export_format_version":3}"#), None, &sessions);
    assert_eq!(ok["detected"], true);
    assert_eq!(ok["open"], "ok");
    assert_eq!(ok["version"], 3);
    assert_eq!(ok["expectedVersion"], 3);
    assert_eq!(ok["sessionEntries"], json!(["chat_sessions/a.json", "chat_sessions/b.json"]));

    assert_eq!(archive(Some(r#"{"export_format_version":2}"#), None, &sessions)["open"], "unsupported");
    assert_eq!(archive(Some(r#"{"export_format_version":2}"#), None, &sessions)["version"], 2);
    assert_eq!(archive(Some(r#"{"export_format_version":"x"}"#), None, &sessions)["open"], "unrecognised");
    assert_eq!(archive(Some(r#"{"export_format_version":null}"#), None, &sessions)["open"], "unrecognised");
    assert_eq!(archive(Some(r#"{"export_format_version":3.5}"#), None, &sessions)["open"], "unrecognised");

    // A readable manifest without export_format_version: detect is false (the
    // directory-shape fallback only applies when the manifest is unreadable)
    // and open returns not_deepseek.
    let missing_version = archive(Some(r#"{"format":"other"}"#), None, &sessions);
    assert_eq!(missing_version["detected"], false);
    assert_eq!(missing_version["open"], "not_deepseek");
    assert_eq!(
        archive(Some(r#"{"format":"other"}"#), None, &["resources/1.jpg"])["detected"],
        false
    );

    // Unreadable/missing manifest with chat_sessions entries -> damaged/detected.
    for bad in [None, Some("{ broken"), Some("[]")] {
        let plan = archive(bad, None, &["chat_sessions/a.json"]);
        assert_eq!(plan["detected"], true);
        assert_eq!(plan["open"], "damaged");
    }
    let none = archive(None, None, &["resources/1.jpg"]);
    assert_eq!(none["detected"], false);
    assert_eq!(none["open"], "not_deepseek");

    // Session entry predicate: prefix + .json + no nested slash; directories not passed.
    let odd = archive(
        Some(r#"{"export_format_version":3}"#),
        None,
        &[
            "chat_sessions/a.json",
            "chat_sessions/nested/b.json",
            "chat_sessions/_files/c.json",
            "chat_sessions/d.txt",
            "other/a.json",
        ],
    );
    assert_eq!(odd["sessionEntries"], json!(["chat_sessions/a.json"]));
}

#[test]
fn archive_plan_orders_by_index_and_reconciles_missing_sessions() {
    let entries = [
        "manifest.json",
        "chat_sessions/b.json",
        "chat_sessions/a.json",
        "chat_sessions/c.json",
    ];
    // Real export shape: top-level array.
    let index = r#"[{"id":"a","title":"甲","pinned":false},{"id":"b","title":null},{"id":"missing","title":"乙（缺文件）"}]"#;
    let plan = archive(Some(r#"{"export_format_version":3}"#), Some(index), &entries);
    assert_eq!(
        plan["sessionEntries"],
        json!(["chat_sessions/a.json", "chat_sessions/b.json", "chat_sessions/c.json"])
    );
    assert_eq!(plan["expected"], 4);
    assert_eq!(plan["indexVerified"], true);
    assert_eq!(plan["missing"], json!([{"id":"missing","title":"乙（缺文件）"}]));
    assert_eq!(plan["indexTitles"]["a"], "甲");
    assert_eq!(plan["indexTitles"]["b"], Value::Null);

    // Early sample shape: {"sessions":[...]}.
    let plan = archive(
        Some(r#"{"export_format_version":3}"#),
        Some(r#"{"sessions":[{"id":"b","title":"乙"},{"id":"a","title":"甲"}]}"#),
        &entries,
    );
    assert_eq!(
        plan["sessionEntries"],
        json!(["chat_sessions/b.json", "chat_sessions/a.json", "chat_sessions/c.json"])
    );

    // Malformed / unsupported index: optional file ignored, zip order kept.
    for bad in [Some("{broken"), Some(r#"{"other":[]}"#)] {
        let plan = archive(Some(r#"{"export_format_version":3}"#), bad, &entries);
        assert_eq!(plan["indexVerified"], false, "{bad:?}");
        assert_eq!(
            plan["sessionEntries"],
            json!(["chat_sessions/b.json", "chat_sessions/a.json", "chat_sessions/c.json"])
        );
        assert_eq!(plan["missing"], json!([]));
        assert_eq!(plan["expected"], 3);
    }
    // An empty index array is valid (verified, no entries).
    let empty_index = archive(Some(r#"{"export_format_version":3}"#), Some("[]"), &entries);
    assert_eq!(empty_index["indexVerified"], true);
    assert_eq!(empty_index["expected"], 3);
    // An entry with only a title is structurally valid (no id => no ordering).
    let title_only = archive(
        Some(r#"{"export_format_version":3}"#),
        Some(r#"[{"title":"no id"}]"#),
        &entries,
    );
    assert_eq!(title_only["indexVerified"], true);
    assert_eq!(title_only["expected"], 3);

    // Duplicate ids in the index: first wins for order, last wins for title.
    let plan = archive(
        Some(r#"{"export_format_version":3}"#),
        Some(r#"[{"id":"b","title":"first"},{"id":"a","title":"甲"},{"id":"b","title":"second"}]"#),
        &entries,
    );
    assert_eq!(plan["sessionEntries"], json!(["chat_sessions/b.json", "chat_sessions/a.json", "chat_sessions/c.json"]));
    assert_eq!(plan["indexTitles"]["b"], "second");
}
