//! Context-compaction planning rules (Round 192).
//!
//! Rust owns candidate filtering, cut-index selection under the recent-token
//! budget, and summary size-reduction checks. Kotlin still computes per-message
//! token costs (content + attachment summary) and performs the streaming
//! chunking / request orchestration in `ContextCompaction.kt`.

use chat_core::estimate_tokens;
use serde::Deserialize;
use serde_json::json;

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanRow {
    id: String,
    is_user: bool,
    streaming: bool,
    content_blank: bool,
    has_attachments: bool,
    cost: i64,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct CompactionRef {
    through_message_id: String,
    summary_blank: bool,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanRequest {
    op: String,
    rows: Vec<PlanRow>,
    compaction: Option<CompactionRef>,
    recent_token_budget: i64,
    keep_recent_messages: Option<i64>,
    force_latest_into_summary: bool,
    previous: Option<String>,
    next: Option<String>,
}

fn covered_index(rows: &[PlanRow], compaction: Option<&CompactionRef>) -> i64 {
    compaction
        .filter(|compaction| !compaction.summary_blank)
        .and_then(|compaction| {
            rows.iter()
                .position(|row| row.id == compaction.through_message_id)
        })
        .map(|index| index as i64)
        .unwrap_or(-1)
}

fn candidates(rows: &[PlanRow], compaction: Option<&CompactionRef>) -> Vec<String> {
    let covered = covered_index(rows, compaction);
    rows.iter()
        .enumerate()
        .filter(|(index, row)| {
            (*index as i64) > covered
                && !row.streaming
                && (!row.content_blank || row.has_attachments)
        })
        .map(|(_, row)| row.id.clone())
        .collect()
}

fn cut_index(
    rows: &[PlanRow],
    recent_token_budget: i64,
    keep_recent_messages: i64,
    force_latest_into_summary: bool,
) -> usize {
    let count = rows.len();
    let keep = keep_recent_messages.max(1) as usize;
    let mut cut = count.saturating_sub(keep);
    while cut > 0 && !rows[cut].is_user {
        cut -= 1;
    }
    let costs: Vec<i64> = rows.iter().map(|row| row.cost).collect();
    let mut recent_tokens: i64 = costs[cut..].iter().sum();
    while recent_tokens > recent_token_budget {
        let Some(next) = (cut + 1..count).find(|&index| rows[index].is_user) else {
            break;
        };
        for cost in &costs[cut..next] {
            recent_tokens -= *cost;
        }
        cut = next;
    }
    if force_latest_into_summary && cut == 0 && count > 0 {
        count
    } else {
        cut
    }
}

/// Plan a compaction decision and return compact JSON.
pub fn plan(input_json: &str) -> Option<String> {
    let request: PlanRequest = serde_json::from_str(input_json).ok()?;
    match request.op.as_str() {
        "candidates" => {
            let ids = candidates(&request.rows, request.compaction.as_ref());
            serde_json::to_string(&json!({ "ids": ids })).ok()
        }
        "cutIndex" => {
            let cut = cut_index(
                &request.rows,
                request.recent_token_budget,
                request.keep_recent_messages.unwrap_or(6),
                request.force_latest_into_summary,
            );
            serde_json::to_string(&json!({ "cut": cut })).ok()
        }
        "summaryReduced" => {
            let previous = request.previous.as_deref()?;
            let next = request.next.as_deref()?;
            let reduced = estimate_tokens(next) < estimate_tokens(previous);
            serde_json::to_string(&json!({ "reduced": reduced })).ok()
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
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
            plan_value(json!({"op": "cutIndex", "rows": rows(9, 1), "recentTokenBudget": 1000}))
                ["cut"],
            json!(2)
        );
        assert_eq!(
            plan_value(json!({"op": "cutIndex", "rows": rows(6, 1), "recentTokenBudget": 1000}))
                ["cut"],
            json!(0)
        );
        assert_eq!(
            plan_value(
                json!({"op": "cutIndex", "rows": rows(4, 6000), "recentTokenBudget": 10_000})
            )["cut"],
            json!(2)
        );
        assert_eq!(
            plan_value(
                json!({"op": "cutIndex", "rows": rows(2, 6000), "recentTokenBudget": 10_000})
            )["cut"],
            json!(0)
        );
        assert_eq!(
            plan_value(
                json!({"op": "cutIndex", "rows": rows(3, 6000), "recentTokenBudget": 10_000})
            )["cut"],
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
}
