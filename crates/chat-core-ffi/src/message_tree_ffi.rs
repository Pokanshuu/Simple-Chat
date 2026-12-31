//! Message tree / trash / fork / duplicate plan UniFFI exports.
//! Extracted from the former monolithic `p13_content.rs`; rules live in `chat_runtime::p13_content`.

use chat_runtime::p13_content::{
    conversation_duplicate, conversation_fork, message_tree_query, message_trash, tree_indices,
};

// ---------------------------------------------------------------------------
// Message tree / trash / fork planning
// ---------------------------------------------------------------------------

/// Compact index query behind the old `treeIndices(metadata, op)` JNI.
///
/// `metadata_json` is the compact `[rows, selected]` JSON array of lightweight
/// message rows. Ops: `0` active path, `1` active path for projection,
/// `2..=4` deletion ids for `CURRENT_KEEP_BRANCHES` / `ALL_VERSIONS` /
/// `CURRENT_AND_DESCENDANTS`. Returns indices into `rows`; malformed input or
/// an unknown op returns `None` (the old JNI `null`).
#[uniffi::export]
pub fn tree_indices(metadata_json: String, op: i32) -> Option<Vec<i32>> {
    tree_indices::indices(&metadata_json, op)
}

/// The old `messageTreeQuery(requestJson)`: one JSON message-tree query
/// (`ancestry`, `siblingCounts`, `siblingCountsOf`, `reachable`, `navigable`,
/// `versionIds`, `descendantIds`, `deletionPlan`, `lastSibling`, `pathTo`,
/// `forkLinks`). Invalid requests / unknown ops return `None`.
#[uniffi::export]
pub fn message_tree_query(request_json: String) -> Option<String> {
    message_tree_query::query(&request_json)
}

/// The old `messageTrashPlanChange(requestJson)`: plan a restore or permanent
/// purge. Invalid requests return `None`.
#[uniffi::export]
pub fn message_trash_plan_change(request_json: String) -> Option<String> {
    message_trash::plan_change(&request_json)
}

/// The old `messageTrashPlanDelete(requestJson)`: trash-scope expansion plus
/// compaction invalidation. Invalid requests / scopes return `None`.
#[uniffi::export]
pub fn message_trash_plan_delete(request_json: String) -> Option<String> {
    message_trash::plan_delete(&request_json)
}

/// The old `conversationForkPlan(requestJson)`: title + fresh parent links for
/// a fork. Invalid requests (including a short `newMessageIds` batch) return
/// `None`.
#[uniffi::export]
pub fn conversation_fork_plan(request_json: String) -> Option<String> {
    conversation_fork::plan(&request_json)
}

/// Plan a full-conversation duplicate ("Duplicate chat"): drop trashed /
/// tombstoned messages (promoting their surviving descendants), rewire fresh
/// ids / parent links / variant order / active path / version groups, remap
/// compaction boundaries and compute the unique localized copy title.
/// Malformed JSON, invalid or duplicate ids, exhausted id pools or an
/// impossible title request return `None`.
#[uniffi::export]
pub fn conversation_duplicate_plan(request_json: String) -> Option<String> {
    conversation_duplicate::plan(&request_json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};
    use crate::compaction_ffi::compaction_plan;

        fn json_value(raw: &str) -> Value {
            serde_json::from_str(raw).expect("valid JSON")
        }
    
        fn light_row(id: &str, parent: &str, role: &str, active: bool, variant: i32) -> Value {
            json!({
                "id": id, "parent_id": parent, "role": role, "active": active,
                "visible": true, "trashed_at": null, "variant_index": variant,
                "version_group": null
            })
        }

    #[test]
    fn tree_trash_fork_and_compaction_plans_keep_wire_and_null_semantics() {
        let rows = vec![
            light_row("u1", "", "user", true, 0),
            light_row("a1", "u1", "assistant", true, 0),
            light_row("a1b", "u1", "assistant", false, 1),
            light_row("u2", "a1", "user", true, 0),
        ];
        let metadata = json!([rows, ["a1"]]).to_string();
        assert_eq!(tree_indices(metadata.clone(), 0), Some(vec![0, 1, 3]));
        assert_eq!(tree_indices(metadata.clone(), 1), Some(vec![0, 1, 3]));
        assert_eq!(tree_indices(metadata.clone(), 2), Some(vec![1]));
        assert_eq!(tree_indices(metadata.clone(), 3), Some(vec![1, 2]));
        assert_eq!(tree_indices(metadata.clone(), 4), Some(vec![1, 3]));
        assert_eq!(tree_indices(metadata.clone(), 9), None);
        assert_eq!(tree_indices("not json".to_string(), 0), None);

        // messageTreeQuery: valid ids response, unknown op and bad JSON are None.
        let query = json!({"op": "pathTo", "rows": rows, "messageId": "u2"}).to_string();
        assert_eq!(
            json_value(&message_tree_query(query).expect("tree query"))["ids"],
            json!(["u1", "a1", "u2"])
        );
        assert_eq!(
            message_tree_query(json!({"op": "nope", "rows": rows}).to_string()),
            None
        );
        assert_eq!(message_tree_query("not json".to_string()), None);

        // messageTrashPlanChange: empty operations plan and invalid JSON.
        let empty_change = json!({"rows": [], "operationIds": [], "restore": false}).to_string();
        assert_eq!(
            json_value(&message_trash_plan_change(empty_change).unwrap()),
            json!({"targetIds": [], "deleteIds": [], "activations": []})
        );
        assert_eq!(
            message_trash_plan_change("not json".to_string()),
            None
        );

        // messageTrashPlanDelete: valid scope, unknown scope, invalid JSON.
        // Trash/fork rows use the camelCase `TrashRow` / `ForkRow` wire, unlike
        // the snake_case `MessageLight` rows above.
        let trash_rows = vec![
            json!({"id": "u1", "parentId": "", "role": "user", "active": true, "visible": true, "variantIndex": 0}),
            json!({"id": "a1", "parentId": "u1", "role": "assistant", "active": true, "visible": true, "variantIndex": 0}),
            json!({"id": "a1b", "parentId": "u1", "role": "assistant", "active": false, "visible": true, "variantIndex": 1}),
            json!({"id": "u2", "parentId": "a1", "role": "user", "active": true, "visible": true, "variantIndex": 0}),
        ];
        let delete = json!({
            "rows": trash_rows,
            "selected": ["a1"],
            "scope": "ALL_VERSIONS",
            "compactions": [{"id": "c1", "throughMessageId": "a1"}]
        })
        .to_string();
        assert_eq!(
            json_value(&message_trash_plan_delete(delete).unwrap()),
            json!({"trashIds": ["a1", "a1b"], "compactionIds": ["c1"]})
        );
        assert_eq!(
            message_trash_plan_delete(
                json!({"rows": trash_rows, "selected": ["a1"], "scope": "BOGUS", "compactions": []})
                    .to_string()
            ),
            None
        );
        assert_eq!(message_trash_plan_delete("not json".to_string()), None);

        // conversationForkPlan: valid plan, short id batch and invalid JSON.
        let fork = json!({
            "fromMessageId": "u2",
            "rows": [
                {"id": "u1", "parentId": "", "active": true, "variantIndex": 0},
                {"id": "a1", "parentId": "u1", "active": true, "variantIndex": 0},
                {"id": "u2", "parentId": "a1", "active": true, "variantIndex": 0}
            ],
            "title": "Plan",
            "takenTitles": [],
            "forkSuffix": "（副本）",
            "forkSuffixN": "（副本 %1$d）",
            "newMessageIds": ["n1", "n2", "n3"]
        })
        .to_string();
        assert_eq!(
            json_value(&conversation_fork_plan(fork).unwrap()),
            json!({
                "title": "Plan",
                "links": [
                    {"sourceId": "u1", "id": "n1", "parentId": ""},
                    {"sourceId": "a1", "id": "n2", "parentId": "n1"},
                    {"sourceId": "u2", "id": "n3", "parentId": "n2"}
                ]
            })
        );
        assert_eq!(conversation_fork_plan("not json".to_string()), None);
        assert_eq!(
            conversation_fork_plan(
                json!({"fromMessageId": "u2", "rows": [], "title": "P", "takenTitles": [],
                    "forkSuffix": "x", "forkSuffixN": "y", "newMessageIds": []})
                .to_string()
            ),
            None
        );

        // compactionPlan: cut index, bad op and malformed JSON.
        let cut = json!({
            "op": "cutIndex",
            "rows": [{"id": "m0", "isUser": true, "cost": 1}, {"id": "m1", "cost": 1}],
            "recentTokenBudget": 1000
        })
        .to_string();
        assert_eq!(json_value(&compaction_plan(cut).unwrap())["cut"], json!(0));
        assert_eq!(
            compaction_plan(json!({"op": "nope"}).to_string()),
            None
        );
        assert_eq!(compaction_plan("not json".to_string()), None);
    }


    #[test]
    fn conversation_duplicate_plan_wires_json_and_null_semantics() {
        let request = json!({
            "rows": [
                {"id": "u1", "parentId": "", "variantIndex": 0, "active": true},
                {"id": "a1", "parentId": "u1", "variantIndex": 0, "active": true},
                {"id": "u2", "parentId": "a1", "variantIndex": 0, "active": true},
                {"id": "trash", "parentId": "a1", "variantIndex": 1, "trashedAt": 9},
                {"id": "a2", "parentId": "u2", "variantIndex": 0, "active": true}
            ],
            "compactions": [
                {"id": "cmp1", "throughMessageId": "a2"},
                {"id": "cmp-old", "throughMessageId": "trash"}
            ],
            "title": "周末计划",
            "takenTitles": ["周末计划"],
            "copySuffix": "（副本）",
            "copySuffixN": "（副本 %1$d）",
            "newMessageIds": ["n1", "n2", "n3", "n4", "n5"],
            "newCompactionIds": ["c1", "c2"],
            "newGroupKeys": ["g1", "g2"]
        })
        .to_string();
        let plan = json_value(&conversation_duplicate_plan(request).expect("duplicate plan"));
        assert_eq!(plan["title"], json!("周末计划（副本）"));
        assert_eq!(plan["droppedMessageIds"], json!(["trash"]));
        assert_eq!(plan["droppedCompactionIds"], json!(["cmp-old"]));
        assert_eq!(plan["messages"].as_array().unwrap().len(), 4);
        assert_eq!(plan["messages"][1]["parentId"], json!("n1"));
        assert_eq!(plan["messages"][3]["id"], json!("n4"));
        assert_eq!(plan["messages"][3]["parentId"], json!("n3"));
        assert_eq!(plan["compactions"][0]["id"], json!("c1"));
        assert_eq!(plan["compactions"][0]["throughMessageId"], json!("n4"));

        // Malformed JSON and exhausted id pools are None, never a partial plan.
        assert_eq!(conversation_duplicate_plan("not json".to_string()), None);
        assert_eq!(
            conversation_duplicate_plan(
                json!({
                    "rows": [{"id": "u1"}], "title": "T", "takenTitles": [],
                    "copySuffix": "x", "copySuffixN": "x %1$d", "newMessageIds": []
                })
                .to_string()
            ),
            None
        );
    }

}
