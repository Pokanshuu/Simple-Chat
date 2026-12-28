//! ChatRepository message deletion/trash transaction planning (Round 182).
//!
//! Room remains the adapter (reads skeleton rows, writes trash/scrub/delete and
//! attachment/favorite side effects). Rust owns the rules that decide which
//! rows enter the trash, which compactions are invalidated, which tombstoned
//! nodes can be removed after restore/purge, and which sibling takes over the
//! active slot after a purge. No message bodies cross this boundary.

use chat_core::message_tree as tree;
use chat_core::{MessageDeletionScope, MessageLight, Role};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct TrashRow {
    id: String,
    parent_id: String,
    role: Role,
    active: bool,
    visible: bool,
    variant_index: i32,
    #[serde(default)]
    version_group: Option<String>,
    #[serde(default)]
    trashed_at: Option<i64>,
    #[serde(default)]
    trash_operation_id: Option<String>,
    #[serde(default)]
    is_deleted_node: bool,
}

impl TrashRow {
    fn light(&self) -> MessageLight {
        MessageLight {
            id: self.id.clone(),
            parent_id: self.parent_id.clone(),
            role: self.role,
            active: self.active,
            visible: self.visible,
            trashed_at: self.trashed_at,
            variant_index: self.variant_index,
            version_group: self.version_group.clone(),
        }
    }
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ChangeRequest {
    rows: Vec<TrashRow>,
    operation_ids: Vec<String>,
    restore: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct Activation {
    id: String,
    parent_id: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ChangeResponse {
    target_ids: Vec<String>,
    delete_ids: Vec<String>,
    activations: Vec<Activation>,
}

fn empty_change() -> String {
    serde_json::to_string(&ChangeResponse {
        target_ids: Vec::new(),
        delete_ids: Vec::new(),
        activations: Vec::new(),
    })
    .unwrap_or_default()
}

/// Plan `changeMessageTrash` (restore or permanent purge) for one conversation.
pub fn plan_change(input_json: &str) -> Option<String> {
    let request: ChangeRequest = serde_json::from_str(input_json).ok()?;
    let operations: HashSet<String> = request.operation_ids.into_iter().collect();
    let mut updated = request.rows.clone();
    let mut target_ids = Vec::new();
    for row in &mut updated {
        let targeted = row.trashed_at.is_some()
            && row
                .trash_operation_id
                .as_ref()
                .is_some_and(|operation| operations.contains(operation));
        if targeted {
            target_ids.push(row.id.clone());
            row.trashed_at = None;
            row.trash_operation_id = None;
            row.is_deleted_node = !request.restore;
            row.visible = request.restore;
        }
    }
    if target_ids.is_empty() {
        return Some(empty_change());
    }

    let lights: Vec<MessageLight> = updated.iter().map(TrashRow::light).collect();
    let keep = tree::reachable_ids(&lights, true);
    let delete_ids: Vec<String> = updated
        .iter()
        .filter(|row| row.is_deleted_node && !keep.contains(&row.id))
        .map(|row| row.id.clone())
        .collect();
    let mut activations = Vec::new();
    if !request.restore {
        let filtered: Vec<&TrashRow> = updated
            .iter()
            .filter(|row| !row.is_deleted_node || keep.contains(&row.id))
            .collect();
        let filtered_lights: Vec<MessageLight> = filtered.iter().map(|row| row.light()).collect();
        let reachable = tree::reachable_ids(&filtered_lights, false);
        let mut groups: Vec<(&str, Vec<&TrashRow>)> = Vec::new();
        for row in &filtered {
            if let Some((_, group)) = groups
                .iter_mut()
                .find(|(parent, _)| *parent == row.parent_id.as_str())
            {
                group.push(row);
            } else {
                groups.push((row.parent_id.as_str(), vec![*row]));
            }
        }
        for (parent, group) in groups {
            let active: Vec<&TrashRow> = group.iter().copied().filter(|row| row.active).collect();
            if active.len() == 1 && active[0].visible && reachable.contains(&active[0].id) {
                continue;
            }
            let mut options: Vec<&TrashRow> = group
                .iter()
                .copied()
                .filter(|row| row.visible && reachable.contains(&row.id))
                .collect();
            options.sort_by_key(|row| row.variant_index);
            if options.is_empty() {
                continue;
            }
            let old_index = active.first().map(|row| row.variant_index);
            let replacement = match old_index {
                None => options[0],
                Some(old) => options
                    .iter()
                    .find(|row| row.variant_index >= old)
                    .copied()
                    .unwrap_or_else(|| *options.last().unwrap_or(&options[0])),
            };
            activations.push(Activation {
                id: replacement.id.clone(),
                parent_id: parent.to_string(),
            });
        }
    }
    serde_json::to_string(&ChangeResponse {
        target_ids,
        delete_ids,
        activations,
    })
    .ok()
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct CompactionInput {
    id: String,
    through_message_id: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct DeleteRequest {
    rows: Vec<TrashRow>,
    selected: Vec<String>,
    scope: String,
    compactions: Vec<CompactionInput>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct DeleteResponse {
    trash_ids: Vec<String>,
    compaction_ids: Vec<String>,
}

/// Plan `deleteMessages`: trash scope expansion plus compaction invalidation.
pub fn plan_delete(input_json: &str) -> Option<String> {
    let request: DeleteRequest = serde_json::from_str(input_json).ok()?;
    let rows = request.rows;
    let lights: Vec<MessageLight> = rows.iter().map(TrashRow::light).collect();
    let selected: HashSet<String> = request.selected.into_iter().collect();
    let scope = match request.scope.as_str() {
        "CURRENT_KEEP_BRANCHES" => MessageDeletionScope::CurrentKeepBranches,
        "ALL_VERSIONS" => MessageDeletionScope::AllVersions,
        "CURRENT_AND_DESCENDANTS" => MessageDeletionScope::CurrentAndDescendants,
        _ => return None,
    };
    let wanted = tree::deletion_ids(&lights, &selected, scope);
    let trash: HashSet<String> = rows
        .iter()
        .filter(|row| row.visible && wanted.contains(&row.id))
        .map(|row| row.id.clone())
        .collect();
    let trash_ids: Vec<String> = rows
        .iter()
        .filter(|row| trash.contains(&row.id))
        .map(|row| row.id.clone())
        .collect();
    let compaction_ids: Vec<String> = request
        .compactions
        .iter()
        .filter(|compaction| {
            tree::ancestry(&lights, &compaction.through_message_id)
                .iter()
                .any(|row| trash.contains(&row.id))
        })
        .map(|compaction| compaction.id.clone())
        .collect();
    serde_json::to_string(&DeleteResponse {
        trash_ids,
        compaction_ids,
    })
    .ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use serde_json::Value;

    fn row(id: &str, parent: &str, role: &str, active: bool, visible: bool) -> Value {
        json!({
            "id": id, "parentId": parent, "role": role, "active": active,
            "visible": visible, "variantIndex": 0
        })
    }

    fn apply_change(rows: &mut Vec<Value>, request: &Value) {
        let raw = plan_change(&request.to_string()).unwrap();
        let plan: Value = serde_json::from_str(&raw).unwrap();
        for target in plan["targetIds"].as_array().unwrap() {
            let id = target.as_str().unwrap();
            for row in rows.iter_mut() {
                if row["id"] == json!(id) {
                    row["trashedAt"] = Value::Null;
                    row["trashOperationId"] = Value::Null;
                    row["isDeletedNode"] = json!(!request["restore"].as_bool().unwrap());
                    row["visible"] = json!(request["restore"].as_bool().unwrap());
                }
            }
        }
    }

    #[test]
    fn delete_scope_expands_versions_and_invalidates_covering_compactions() {
        let rows = vec![
            row("u1", "", "user", true, true),
            json!({"id":"a1","parentId":"u1","role":"assistant","active":true,"visible":true,"variantIndex":0}),
            json!({"id":"a2","parentId":"u1","role":"assistant","active":false,"visible":true,"variantIndex":1}),
            json!({"id":"u2","parentId":"a1","role":"user","active":true,"visible":true,"variantIndex":0}),
        ];
        let request = json!({
            "rows": rows,
            "selected": ["a1"],
            "scope": "ALL_VERSIONS",
            "compactions": [
                {"id": "c-cut-at-a1", "throughMessageId": "a1"},
                {"id": "c-cut-at-u2", "throughMessageId": "u2"}
            ]
        });
        let plan: Value =
            serde_json::from_str(&plan_delete(&request.to_string()).unwrap()).unwrap();
        assert_eq!(plan["trashIds"], json!(["a1", "a2"]));
        assert_eq!(plan["compactionIds"], json!(["c-cut-at-a1", "c-cut-at-u2"]));
    }

    #[test]
    fn purge_hides_deleted_nodes_and_repairs_navigation() {
        let mut rows = vec![
            row("u1", "", "user", true, true),
            json!({"id":"a1","parentId":"u1","role":"assistant","active":true,"visible":false,"variantIndex":0,"trashedAt":10,"trashOperationId":"op1","isDeletedNode":true}),
            json!({"id":"a1b","parentId":"u1","role":"assistant","active":false,"visible":true,"variantIndex":1}),
        ];
        let request = json!({"rows": rows, "operationIds": ["op1"], "restore": false});
        let raw = plan_change(&request.to_string()).unwrap();
        let plan: Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(plan["targetIds"], json!(["a1"]));
        assert_eq!(plan["deleteIds"], json!(["a1"]));
        assert_eq!(plan["activations"], json!([{"id":"a1b","parentId":"u1"}]));
        apply_change(&mut rows, &request);
        assert_eq!(rows[1]["visible"], json!(false));
        assert_eq!(rows[2]["visible"], json!(true));
    }

    #[test]
    fn restore_revives_operation_and_invalid_input_is_rejected() {
        let mut rows = vec![
            row("u1", "", "user", true, true),
            json!({"id":"a1","parentId":"u1","role":"assistant","active":true,"visible":false,"variantIndex":0,"trashedAt":10,"trashOperationId":"op1","isDeletedNode":true}),
        ];
        let request = json!({"rows": rows, "operationIds": ["op1"], "restore": true});
        let plan: Value =
            serde_json::from_str(&plan_change(&request.to_string()).unwrap()).unwrap();
        assert_eq!(plan["targetIds"], json!(["a1"]));
        assert_eq!(plan["activations"], json!([]));
        apply_change(&mut rows, &request);
        assert_eq!(rows[1]["visible"], json!(true));
        assert!(
            plan_delete(&json!({"rows": rows, "selected": [], "scope": "BOGUS"}).to_string())
                .is_none()
        );
        assert!(plan_change("not json").is_none());
    }
}
