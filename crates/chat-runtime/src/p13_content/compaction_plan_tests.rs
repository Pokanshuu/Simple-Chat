use super::*;
use serde_json::{json, Value};

fn row(id: &str, user: bool, cost: i64) -> Value {
    json!({"id": id, "isUser": user, "cost": cost})
}

fn plan_value(request: Value) -> Value {
    let raw = plan(&request.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

#[test]
fn candidates_drop_streaming_blank_and_covered_rows() {
    let rows = json!([
        {"id": "u1", "isUser": true},
        {"id": "a1", "contentBlank": false},
        {"id": "stream", "streaming": true},
        {"id": "empty", "contentBlank": true},
        {"id": "file", "contentBlank": true, "hasAttachments": true},
        {"id": "guard", "contentBlank": false, "contextExcluded": true},
        {"id": "u2", "isUser": true}
    ]);
    let all = plan_value(json!({"op": "candidates", "rows": rows}));
    assert_eq!(all["ids"], json!(["u1", "a1", "file", "u2"]));
    let after_a1 = plan_value(json!({
        "op": "candidates", "rows": rows,
        "compaction": {"throughMessageId": "a1", "summaryBlank": false}
    }));
    assert_eq!(after_a1["ids"], json!(["file", "u2"]));
    let blank_summary = plan_value(json!({
        "op": "candidates", "rows": rows,
        "compaction": {"throughMessageId": "a1", "summaryBlank": true}
    }));
    assert_eq!(blank_summary["ids"], json!(["u1", "a1", "file", "u2"]));
    let stale = plan_value(json!({
        "op": "candidates", "rows": rows,
        "compaction": {"throughMessageId": "missing", "summaryBlank": false}
    }));
    assert_eq!(stale["ids"], json!(["u1", "a1", "file", "u2"]));
}

#[test]
fn cut_index_keeps_six_rows_and_lands_on_a_user_boundary() {
    let rows = |count: usize, cost: i64| -> Value {
        Value::Array(
            (0..count)
                .map(|index| row(&format!("m{index}"), index % 2 == 0, cost))
                .collect(),
        )
    };
    assert_eq!(
        plan_value(json!({"op": "cutIndex", "rows": rows(10, 1), "recentTokenBudget": 1000}))
            ["cut"],
        json!(4)
    );
    assert_eq!(
        plan_value(json!({"op": "cutIndex", "rows": rows(9, 1), "recentTokenBudget": 1000}))["cut"],
        json!(2)
    );
    assert_eq!(
        plan_value(json!({"op": "cutIndex", "rows": rows(6, 1), "recentTokenBudget": 1000}))["cut"],
        json!(0)
    );
    assert_eq!(
        plan_value(json!({"op": "cutIndex", "rows": rows(4, 6000), "recentTokenBudget": 10_000}))
            ["cut"],
        json!(2)
    );
    assert_eq!(
        plan_value(json!({"op": "cutIndex", "rows": rows(2, 6000), "recentTokenBudget": 10_000}))
            ["cut"],
        json!(0)
    );
    assert_eq!(
        plan_value(json!({"op": "cutIndex", "rows": rows(3, 6000), "recentTokenBudget": 10_000}))
            ["cut"],
        json!(2)
    );
}

#[test]
fn cut_index_supports_keep_override_force_latest_and_empty_history() {
    let rows = |count: usize, cost: i64| -> Value {
        Value::Array(
            (0..count)
                .map(|index| row(&format!("m{index}"), index % 2 == 0, cost))
                .collect(),
        )
    };
    assert_eq!(
        plan_value(json!({
            "op": "cutIndex", "rows": rows(6, 1), "recentTokenBudget": 100_000
        }))["cut"],
        json!(0)
    );
    assert_eq!(
        plan_value(json!({
            "op": "cutIndex", "rows": rows(6, 1),
            "recentTokenBudget": 100_000, "keepRecentMessages": 2
        }))["cut"],
        json!(4)
    );
    assert_eq!(
        plan_value(json!({
            "op": "cutIndex", "rows": rows(2, 1),
            "recentTokenBudget": 100_000, "keepRecentMessages": 2
        }))["cut"],
        json!(0)
    );
    assert_eq!(
        plan_value(json!({
            "op": "cutIndex", "rows": rows(4, 1), "recentTokenBudget": 10_000,
            "forceLatestIntoSummary": true
        }))["cut"],
        json!(4)
    );
    assert_eq!(
        plan_value(json!({
            "op": "cutIndex", "rows": [], "recentTokenBudget": 10_000,
            "forceLatestIntoSummary": true
        }))["cut"],
        json!(0)
    );
}

#[test]
fn summary_reduction_compares_token_estimates_and_bad_ops_fail() {
    let previous = "既有摘要".repeat(5_000);
    let next = "既有摘要".repeat(3_000);
    assert_eq!(
        plan_value(json!({
            "op": "summaryReduced", "previous": previous, "next": previous
        }))["reduced"],
        json!(false)
    );
    assert_eq!(
        plan_value(json!({
            "op": "summaryReduced", "previous": previous, "next": next
        }))["reduced"],
        json!(true)
    );
    assert!(plan(&json!({"op": "nope"}).to_string()).is_none());
    assert!(plan(&json!({"op": "summaryReduced", "previous": "x"}).to_string()).is_none());
    assert!(plan("not json").is_none());
}

#[test]
fn classification_ignores_fenced_and_quoted_cues_and_counts_previous_summary() {
    let creative = plan_value(json!({
        "op": "classify",
        "userContents": [
            "我们写一段小说，描写林澈和沈遥从猜疑到相互信任。",
            "保留雨夜的约定和那封没有寄出的信，作为后文伏笔。"
        ]
    }));
    assert_eq!(creative["style"], json!("CREATIVE"));
    let technical = plan_value(json!({
        "op": "classify",
        "userContents": [
            "帮我修复 Kotlin API 请求报错，先复现 bug。",
            "提交前运行 test 和 build，记录当前环境与下一步。"
        ]
    }));
    assert_eq!(technical["style"], json!("TECHNICAL"));
    assert_eq!(
        plan_value(json!({"op": "classify", "userContents": ["今天天气不错。"]}))["style"],
        json!("GENERAL")
    );
    let fenced = plan_value(json!({
        "op": "classify",
        "userContents": [
            "代码示例：\n```\nval prompt = \"角色扮演小说\"\n```\n> 帮我写故事和人物"
        ]
    }));
    assert_eq!(fenced["style"], json!("GENERAL"));
    let unclosed_fence = plan_value(json!({
        "op": "classify",
        "userContents": ["```\n小说 剧情 角色扮演 故事"]
    }));
    assert_eq!(unclosed_fence["style"], json!("CREATIVE"));
    let from_summary = plan_value(json!({
        "op": "classify",
        "userContents": [],
        "previousSummary": "角色扮演 小说 剧情 伏笔"
    }));
    assert_eq!(from_summary["style"], json!("CREATIVE"));
    let tie = plan_value(json!({
        "op": "classify",
        "userContents": ["小说 剧情 代码 接口"]
    }));
    assert_eq!(tie["style"], json!("GENERAL"));
}

#[test]
fn fitting_prefix_uses_utf16_budget_and_never_splits_a_surrogate_pair() {
    assert_eq!(
        plan_value(json!({
            "op": "fittingPrefix", "text": "abcdef", "maxChars": 6, "tokenBudget": 1000
        }))["end"],
        json!(6)
    );
    assert_eq!(
        plan_value(json!({
            "op": "fittingPrefix", "text": "abcdef", "maxChars": 3, "tokenBudget": 1000
        }))["end"],
        json!(3)
    );
    assert_eq!(
        plan_value(json!({
            "op": "fittingPrefix", "text": "a😀z", "maxChars": 2, "tokenBudget": 1000
        }))["end"],
        json!(1)
    );
    assert_eq!(
        plan_value(json!({
            "op": "fittingPrefix", "text": "中中中", "maxChars": 3, "tokenBudget": 1
        }))["end"],
        json!(2)
    );
    assert_eq!(
        plan_value(json!({
            "op": "fittingPrefix", "text": "中中中", "maxChars": 3, "tokenBudget": 2
        }))["end"],
        json!(3)
    );
    assert_eq!(
        plan_value(json!({
            "op": "fittingPrefix", "text": "abc", "maxChars": 3, "tokenBudget": 0
        }))["end"],
        json!(0)
    );
    assert!(plan(&json!({"op": "fittingPrefix", "text": "x"}).to_string()).is_none());
}

fn segment_prompts() -> Value {
    json!({
        "user": "USER:",
        "assistant": "ASSISTANT:",
        "image": "IMG",
        "unreadableAttachment": "UNREADABLE"
    })
}

#[test]
fn message_segments_emit_role_content_local_remote_and_image_markers_in_order() {
    let result = plan_value(json!({
        "op": "messageSegments",
        "role": "user",
        "content": "hello",
        "attachments": [
            {"kind": "TEXT", "name": "a.txt", "data": "body"},
            {"kind": "TEXT", "name": "empty.txt", "data": "  "},
            {"kind": "TEXT", "name": "remote.pdf", "data": "", "fileId": "f-1"},
            {"kind": "IMAGE", "name": "p.png", "data": "AAA"},
            {"kind": "TEXT", "name": "remote.png", "data": "", "fileId": "f-2", "remoteImage": true}
        ],
        "prompts": segment_prompts()
    }));
    assert_eq!(
        result["segments"],
        json!([
            "USER:",
            "hello",
            "\n<<<附件开始：a.txt>>>\n",
            "body",
            "\n<<<附件结束：a.txt>>>\n",
            "\n<<<远程附件：remote.pdf（file_id:f-1）>>>\n",
            "\nUNREADABLE\n",
            "IMG",
            "\n\n"
        ])
    );
}

#[test]
fn message_segments_use_assistant_prompt_for_plain_assistant_turn() {
    let result = plan_value(json!({
        "op": "messageSegments",
        "role": "assistant",
        "content": "answer",
        "attachments": [],
        "prompts": segment_prompts()
    }));
    assert_eq!(result["segments"], json!(["ASSISTANT:", "answer", "\n\n"]));

    let remote_only = plan_value(json!({
        "op": "messageSegments",
        "role": "user",
        "content": "",
        "attachments": [{"kind": "TEXT", "name": "remote.txt", "data": "", "remoteImage": true}],
        "prompts": segment_prompts()
    }));
    assert_eq!(remote_only["segments"], json!(["USER:", "", "IMG", "\n\n"]));
}
