//! Request-assembly ordering rules (Round 190).
//!
//! Rust owns which active-path messages are actually sent: valid/selected
//! compaction summaries, edit invalidation, model-switch notice source and the
//! ordered outgoing list (drop streaming/blank/deleted rows, honor compaction,
//! never start with an assistant message). Kotlin only maps UI rows to compact
//! flags and applies the returned ids back to its objects.

use serde::Deserialize;
use serde_json::json;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct OrderingRow {
    id: String,
    #[serde(default)]
    is_user: bool,
    #[serde(default)]
    is_assistant: bool,
    #[serde(default)]
    streaming: bool,
    #[serde(default)]
    content_blank: bool,
    #[serde(default)]
    has_attachments: bool,
    #[serde(default)]
    deleted_navigation: bool,
    /// App-generated / non-model rows (e.g. the withheld search-contradiction
    /// notice) stay visible in the transcript but never enter model context.
    #[serde(default)]
    context_excluded: bool,
    #[serde(default)]
    model: Option<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Compaction {
    id: String,
    through_message_id: String,
    #[serde(default)]
    summary_blank: bool,
    #[serde(default)]
    updated_at: i64,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct OrderingRequest {
    op: String,
    rows: Vec<OrderingRow>,
    compaction: Option<Compaction>,
    candidates: Vec<Compaction>,
    message_id: Option<String>,
    selected_model: Option<String>,
}

fn valid_compaction<'a>(
    rows: &[OrderingRow],
    compaction: Option<&'a Compaction>,
) -> Option<&'a Compaction> {
    compaction.filter(|compaction| {
        !compaction.summary_blank
            && rows
                .iter()
                .any(|row| row.id == compaction.through_message_id)
    })
}

fn select_compaction<'a>(
    rows: &[OrderingRow],
    candidates: &'a [Compaction],
) -> Option<&'a Compaction> {
    let mut best: Option<(usize, i64, &Compaction)> = None;
    for candidate in candidates {
        if candidate.summary_blank {
            continue;
        }
        let Some(index) = rows
            .iter()
            .position(|row| row.id == candidate.through_message_id)
        else {
            continue;
        };
        let better = best.as_ref().is_none_or(|(best_index, best_updated, _)| {
            (index, candidate.updated_at) > (*best_index, *best_updated)
        });
        if better {
            best = Some((index, candidate.updated_at, candidate));
        }
    }
    best.map(|(_, _, compaction)| compaction)
}

fn compaction_invalidated_by_edit(
    rows: &[OrderingRow],
    compaction: Option<&Compaction>,
    message_id: &str,
) -> bool {
    let Some(boundary) = compaction.and_then(|compaction| {
        rows.iter()
            .position(|row| row.id == compaction.through_message_id)
    }) else {
        return false;
    };
    let Some(edited) = rows.iter().position(|row| row.id == message_id) else {
        return false;
    };
    edited <= boundary
}

fn model_switched_from(rows: &[OrderingRow], selected_model: &str) -> Option<String> {
    let previous = rows.iter().rev().find(|row| {
        row.is_assistant
            && !row.context_excluded
            && !row.streaming
            && !row.content_blank
            && row
                .model
                .as_deref()
                .is_some_and(|model| !model.trim().is_empty())
    })?;
    previous
        .model
        .as_deref()
        .filter(|model| *model != selected_model)
        .map(str::to_string)
}

fn ordered_outgoing_ids(rows: &[OrderingRow], compaction: Option<&Compaction>) -> Vec<String> {
    let covered = compaction
        .filter(|compaction| !compaction.summary_blank)
        .and_then(|compaction| {
            rows.iter()
                .position(|row| row.id == compaction.through_message_id)
        });
    let filtered: Vec<&OrderingRow> = rows
        .iter()
        .enumerate()
        .filter(|(index, _)| covered.is_none_or(|covered| *index > covered))
        .map(|(_, row)| row)
        .filter(|row| {
            !row.deleted_navigation
                && !row.streaming
                && !row.context_excluded
                && (!row.content_blank || row.has_attachments)
        })
        .collect();
    let Some(first_user) = filtered.iter().position(|row| row.is_user) else {
        return Vec::new();
    };
    filtered[first_user..]
        .iter()
        .map(|row| row.id.clone())
        .collect()
}

/// Plan a request-ordering operation and return compact JSON.
pub fn plan(input_json: &str) -> Option<String> {
    let request: OrderingRequest = serde_json::from_str(input_json).ok()?;
    match request.op.as_str() {
        "validCompaction" => {
            let valid = valid_compaction(&request.rows, request.compaction.as_ref()).is_some();
            serde_json::to_string(&json!({ "valid": valid })).ok()
        }
        "selectCompaction" => {
            let selected = select_compaction(&request.rows, &request.candidates);
            serde_json::to_string(&json!({
                "id": selected.map(|compaction| compaction.id.as_str())
            }))
            .ok()
        }
        "compactionInvalidatedByEdit" => {
            let message_id = request.message_id.as_deref()?;
            let invalidated = compaction_invalidated_by_edit(
                &request.rows,
                request.compaction.as_ref(),
                message_id,
            );
            serde_json::to_string(&json!({ "invalidated": invalidated })).ok()
        }
        "modelSwitchedFrom" => {
            let selected_model = request.selected_model.as_deref()?;
            let model = model_switched_from(&request.rows, selected_model);
            serde_json::to_string(&json!({ "model": model })).ok()
        }
        "orderedOutgoingMessages" => {
            let ids = ordered_outgoing_ids(&request.rows, request.compaction.as_ref());
            serde_json::to_string(&json!({ "ids": ids })).ok()
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn row(id: &str, user: bool, assistant: bool, content_blank: bool) -> Value {
        json!({
            "id": id, "isUser": user, "isAssistant": assistant,
            "contentBlank": content_blank
        })
    }

    fn plan_value(request: Value) -> Value {
        let raw = plan(&request.to_string()).unwrap();
        serde_json::from_str(&raw).unwrap()
    }

    fn compaction(id: &str, through: &str, updated: i64) -> Value {
        json!({
            "id": id, "throughMessageId": through,
            "summaryBlank": false, "updatedAt": updated
        })
    }

    fn path() -> Value {
        json!([
            row("u1", true, false, false),
            row("a1", false, true, false),
            row("u2", true, false, false),
            row("a2", false, true, true),
            row("u3", true, false, false)
        ])
    }

    #[test]
    fn valid_and_selected_compactions_require_a_nonblank_in_path_summary() {
        let rows = path();
        let valid = json!({
            "op": "validCompaction", "rows": rows,
            "compaction": compaction("c1", "a1", 0)
        });
        assert_eq!(plan_value(valid)["valid"], json!(true));
        let blank = json!({
            "op": "validCompaction", "rows": rows,
            "compaction": {
                "id": "c1", "throughMessageId": "a1",
                "summaryBlank": true, "updatedAt": 0
            }
        });
        assert_eq!(plan_value(blank)["valid"], json!(false));
        let other_branch = json!({
            "op": "validCompaction", "rows": rows,
            "compaction": compaction("c1", "missing", 0)
        });
        assert_eq!(plan_value(other_branch)["valid"], json!(false));

        let candidates = json!({
            "op": "selectCompaction", "rows": rows,
            "candidates": [
                compaction("near", "u2", 10),
                compaction("far-old", "a2", 1),
                compaction("far-new", "a2", 2),
                {"id": "blank", "throughMessageId": "a2", "summaryBlank": true, "updatedAt": 99},
                compaction("other", "missing", 100)
            ]
        });
        assert_eq!(plan_value(candidates)["id"], json!("far-new"));
        let none = json!({"op": "selectCompaction", "rows": rows, "candidates": []});
        assert!(plan_value(none)["id"].is_null());
    }

    #[test]
    fn outgoing_sequence_drops_streaming_blank_and_deleted_rows_and_honors_compaction() {
        let rows = json!([
            row("a0", false, true, false),
            row("u1", true, false, false),
            {"id": "stream", "isUser": false, "isAssistant": true, "streaming": true, "contentBlank": false},
            row("u2", true, false, true),
            {"id": "u2-image", "isUser": true, "isAssistant": false, "contentBlank": true, "hasAttachments": true},
            {"id": "deleted", "isUser": true, "isAssistant": false, "deletedNavigation": true},
            row("a1", false, true, false)
        ]);
        let ordered = json!({"op": "orderedOutgoingMessages", "rows": rows});
        assert_eq!(plan_value(ordered)["ids"], json!(["u1", "u2-image", "a1"]));
        let compacted = json!({
            "op": "orderedOutgoingMessages", "rows": rows,
            "compaction": compaction("c1", "u2", 0)
        });
        assert_eq!(plan_value(compacted)["ids"], json!(["u2-image", "a1"]));
        let no_user = json!({
            "op": "orderedOutgoingMessages",
            "rows": [row("a0", false, true, false), row("a1", false, true, false)]
        });
        assert_eq!(plan_value(no_user)["ids"], json!([]));
        let blank_summary = json!({
            "op": "orderedOutgoingMessages", "rows": path(),
            "compaction": {
                "id": "c1", "throughMessageId": "a2",
                "summaryBlank": true, "updatedAt": 0
            }
        });
        assert_eq!(
            plan_value(blank_summary)["ids"],
            json!(["u1", "a1", "u2", "u3"])
        );
    }

    #[test]
    fn context_excluded_rows_never_enter_history_or_model_switch_source() {
        let rows = json!([
            row("u1", true, false, false),
            {"id": "guard", "isAssistant": true, "contextExcluded": true, "model": "deepseek-flash"},
            {"id": "a1", "isAssistant": true, "model": "deepseek-v4-pro"},
            row("u2", true, false, false)
        ]);
        let ordered = json!({"op": "orderedOutgoingMessages", "rows": rows});
        assert_eq!(
            plan_value(ordered)["ids"],
            json!(["u1", "a1", "u2"])
        );
        // The app-generated notice must not be mistaken for the previous model.
        let switched = json!({
            "op": "modelSwitchedFrom", "rows": rows, "selectedModel": "deepseek-flash"
        });
        assert_eq!(plan_value(switched)["model"], json!("deepseek-v4-pro"));
    }

    #[test]
    fn edit_invalidation_and_model_switch_use_the_same_path_rows() {
        let rows = json!([
            row("u1", true, false, false),
            {"id": "a1", "isAssistant": true, "model": "deepseek-flash"},
            {"id": "u2", "isUser": true},
            {"id": "a2-stream", "isAssistant": true, "streaming": true, "model": "deepseek-v4-pro"},
            {"id": "a2-blank", "isAssistant": true, "contentBlank": true, "model": "deepseek-v4-pro"},
            {"id": "a2", "isAssistant": true, "model": "deepseek-v4-pro"}
        ]);
        let switched = json!({
            "op": "modelSwitchedFrom", "rows": rows,
            "selectedModel": "deepseek-flash"
        });
        assert_eq!(plan_value(switched)["model"], json!("deepseek-v4-pro"));
        let same = json!({
            "op": "modelSwitchedFrom", "rows": rows,
            "selectedModel": "deepseek-v4-pro"
        });
        assert!(plan_value(same)["model"].is_null());
        let unknown = json!({"op": "modelSwitchedFrom", "rows": rows});
        assert!(plan(unknown.to_string().as_str()).is_none());

        let invalidated = json!({
            "op": "compactionInvalidatedByEdit", "rows": rows,
            "compaction": compaction("c1", "u2", 0),
            "messageId": "u1"
        });
        assert_eq!(plan_value(invalidated)["invalidated"], json!(true));
        let after = json!({
            "op": "compactionInvalidatedByEdit", "rows": rows,
            "compaction": compaction("c1", "u2", 0),
            "messageId": "a2"
        });
        assert_eq!(plan_value(after)["invalidated"], json!(false));
        let missing_compaction = json!({
            "op": "compactionInvalidatedByEdit", "rows": rows,
            "compaction": compaction("c1", "missing", 0),
            "messageId": "u1"
        });
        assert_eq!(plan_value(missing_compaction)["invalidated"], json!(false));
    }

    #[test]
    fn unknown_ops_and_bad_json_fail_closed() {
        assert!(plan(&json!({"op": "nope", "rows": []}).to_string()).is_none());
        assert!(plan("not json").is_none());
    }
}
