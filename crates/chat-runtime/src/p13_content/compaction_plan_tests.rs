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

#[test]
fn detail_levels_query_exposes_old_three_tier_divisors_and_caps() {
    assert_eq!(
        plan_value(json!({"op": "detailLevels"})),
        json!({
            "levels": [
                {"name": "CONCISE", "targetDivisor": 5, "targetMaxChars": 600},
                {"name": "BALANCED", "targetDivisor": 3, "targetMaxChars": 1200},
                {"name": "DETAILED", "targetDivisor": 2, "targetMaxChars": 2000},
            ]
        })
    );
    assert_eq!(CompactionDetailLevel::ALL.len(), 3);
    assert_eq!(CompactionDetailLevel::parse("concise"), None);
    assert_eq!(CompactionDetailLevel::parse("AUTO"), None);
}

#[test]
fn output_target_matches_old_kotlin_formula_across_three_levels_and_boundaries() {
    // Old Kotlin: `(maxTokens / detail.targetDivisor).coerceIn(32, targetMaxChars)`.
    let levels = [
        ("CONCISE", 5_i64, 600_i64),
        ("BALANCED", 3_i64, 1_200_i64),
        ("DETAILED", 2_i64, 2_000_i64),
    ];
    let samples = [
        i64::MIN,
        -100,
        -1,
        0,
        1,
        31,
        32,
        63,
        64,
        95,
        96,
        100,
        159,
        160,
        161,
        165,
        299,
        300,
        301,
        1_000,
        3_599,
        3_600,
        3_601,
        6_000,
        65_536,
        1_000_000,
        i64::MAX,
    ];
    for (name, divisor, cap) in levels {
        for max_tokens in samples {
            // Rust division truncates toward zero, matching Kotlin Int `/`;
            // `clamp` matches `coerceIn(32, targetMaxChars)`.
            let expected = (max_tokens / divisor).clamp(32, cap);
            let actual = plan_value(json!({
                "op": "outputTarget", "detail": name, "maxTokens": max_tokens
            }))["target"]
                .as_i64()
                .unwrap();
            assert_eq!(actual, expected, "detail={name} maxTokens={max_tokens}");
            assert_eq!(
                compaction_output_target(max_tokens, CompactionDetailLevel::parse(name).unwrap()),
                expected
            );
        }
    }
    // Explicit old-Kotlin vectors called out by the UI/test suite.
    let target = |detail: &str, max_tokens: i64| {
        plan_value(json!({"op": "outputTarget", "detail": detail, "maxTokens": max_tokens}))["target"]
            .as_i64()
            .unwrap()
    };
    assert_eq!(target("CONCISE", 0), 32);
    assert_eq!(target("CONCISE", 160), 32);
    assert_eq!(target("CONCISE", 165), 33);
    assert_eq!(target("CONCISE", 3_000), 600);
    assert_eq!(target("CONCISE", 6_000), 600);
    assert_eq!(target("BALANCED", 96), 32);
    assert_eq!(target("BALANCED", 300), 100);
    assert_eq!(target("BALANCED", 3_600), 1_200);
    assert_eq!(target("BALANCED", 65_536), 1_200);
    assert_eq!(target("DETAILED", 64), 32);
    assert_eq!(target("DETAILED", 100), 50);
    assert_eq!(target("DETAILED", 4_000), 2_000);
    assert_eq!(target("DETAILED", 65_536), 2_000);
    assert_eq!(target("BALANCED", -48), 32);
}

#[test]
fn output_target_rejects_unknown_level_and_missing_fields_without_touching_old_ops() {
    assert!(plan(&json!({"op": "outputTarget", "maxTokens": 100}).to_string()).is_none());
    assert!(plan(&json!({"op": "outputTarget", "detail": "BALANCED"}).to_string()).is_none());
    assert!(plan(&json!({"op": "outputTarget", "detail": "BOGUS", "maxTokens": 100}).to_string()).is_none());
    assert!(plan(&json!({"op": "outputTarget", "detail": "BALANCED", "maxTokens": "x"}).to_string()).is_none());
    // Existing ops still parse unchanged request shapes (extra optional fields ignored).
    assert_eq!(
        plan_value(json!({"op": "cutIndex", "rows": [], "recentTokenBudget": 10}))["cut"],
        json!(0)
    );
    assert_eq!(
        plan_value(json!({
            "op": "summaryReduced", "previous": "abcd".repeat(200), "next": "abcd".repeat(100)
        }))["reduced"],
        json!(true)
    );
}

#[test]
fn candidate_token_costs_add_eight_and_match_explicit_cost_cut_index() {
    // contentTokens + 8 + attachmentTokens, the old Kotlin candidate cost.
    let token_rows = json!([
        {"isUser": true, "contentTokens": 10, "attachmentTokens": 0},
        {"isUser": false, "contentTokens": 0, "attachmentTokens": 12},
        {"isUser": true, "contentTokens": 5, "attachmentTokens": 3},
        {"isUser": false, "contentTokens": 100, "attachmentTokens": 0},
        {"isUser": true, "contentTokens": 20, "attachmentTokens": 2},
    ]);
    let explicit_rows = json!([
        {"isUser": true, "cost": 18},
        {"isUser": false, "cost": 20},
        {"isUser": true, "cost": 16},
        {"isUser": false, "cost": 108},
        {"isUser": true, "cost": 30},
    ]);
    for budget in [0, 10, 30, 50, 100, 130, 200] {
        for keep in [1, 2, 6] {
            for force_latest in [false, true] {
                let expected = plan_value(json!({
                    "op": "cutIndex", "rows": explicit_rows,
                    "recentTokenBudget": budget,
                    "keepRecentMessages": keep,
                    "forceLatestIntoSummary": force_latest,
                }))["cut"]
                    .as_i64()
                    .unwrap();
                let actual = plan_value(json!({
                    "op": "cutIndexWithTokenCosts", "rows": token_rows,
                    "recentTokenBudget": budget,
                    "keepRecentMessages": keep,
                    "forceLatestIntoSummary": force_latest,
                }))["cut"]
                    .as_i64()
                    .unwrap();
                assert_eq!(
                    actual, expected,
                    "budget={budget} keep={keep} force={force_latest}"
                );
            }
        }
    }
}

#[test]
fn candidate_token_total_includes_each_message_overhead_and_handles_empty_rows() {
    // (100 + 8 + 5) + (0 + 8 + 12) + (0 + 8 + 0) = 141
    let total = plan_value(json!({
        "op": "candidateTokenTotal",
        "rows": [
            {"contentTokens": 100, "attachmentTokens": 5},
            {"contentTokens": 0, "attachmentTokens": 12},
            {"contentTokens": 0, "attachmentTokens": 0},
        ]
    }))["total"]
        .as_i64()
        .unwrap();
    assert_eq!(total, 141);
    assert_eq!(
        plan_value(json!({"op": "candidateTokenTotal", "rows": []}))["total"],
        json!(0)
    );
    // Unknown/missing fields default to zero tokens but every row still adds +8.
    assert_eq!(
        plan_value(json!({"op": "candidateTokenTotal", "rows": [{}]}))["total"],
        json!(8)
    );
}
