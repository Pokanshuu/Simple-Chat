//! JSON facade for the Rust-owned message-tree rules (Round 177).
//!
//! `chat-core::message_tree` owns branch topology, deletion and fork rules;
//! Kotlin `MessageTree` / `NativeTree` only marshal the lightweight skeleton
//! (ids/parent/role/active/visible/variant/versionGroup/trashedAt). Message
//! bodies and attachment payloads never cross this boundary.

use chat_core::message_tree as tree;
use chat_core::MessageLight;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct TreeQuery {
    op: String,
    rows: Vec<MessageLight>,
    target_id: Option<String>,
    message: Option<MessageLight>,
    selected: Vec<String>,
    include_trash: bool,
    all_versions: bool,
    parent_id: Option<String>,
    parent_ids: Vec<String>,
    message_id: Option<String>,
    new_ids: Vec<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct IdsResponse {
    ids: Vec<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CountsResponse {
    counts: BTreeMap<String, usize>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PromotedDto {
    id: String,
    parent_id: String,
    variant_index: i32,
    active: bool,
    version_group: Option<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PlanResponse {
    deleted_ids: Vec<String>,
    promoted: Vec<PromotedDto>,
    activate_existing: Vec<String>,
    clear_active_children: Vec<String>,
    replacement_id: Option<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ForkLinkDto {
    id: String,
    parent_id: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ForkLinksResponse {
    links: Vec<ForkLinkDto>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct LastSiblingResponse {
    id: Option<String>,
}

fn ids_in_row_order(rows: &[MessageLight], set: &HashSet<String>) -> Vec<String> {
    rows.iter()
        .filter(|row| set.contains(&row.id))
        .map(|row| row.id.clone())
        .collect()
}

fn ids_response(rows: &[MessageLight], set: &HashSet<String>) -> Result<String, serde_json::Error> {
    serde_json::to_string(&IdsResponse {
        ids: ids_in_row_order(rows, set),
    })
}

pub fn query(request_json: &str) -> Option<String> {
    let query: TreeQuery = serde_json::from_str(request_json).ok()?;
    match query.op.as_str() {
        "ancestry" => {
            let target = query.target_id.as_deref()?;
            let path = tree::ancestry(&query.rows, target);
            serde_json::to_string(&IdsResponse {
                ids: path.into_iter().map(|row| row.id).collect(),
            })
            .ok()
        }
        "siblingCounts" => serde_json::to_string(&CountsResponse {
            counts: tree::sibling_counts(&query.rows).into_iter().collect(),
        })
        .ok(),
        "siblingCountsOf" => {
            let mut counts = BTreeMap::new();
            for parent in query.parent_ids {
                *counts.entry(parent).or_insert(0) += 1;
            }
            serde_json::to_string(&CountsResponse { counts }).ok()
        }
        "reachable" => ids_response(
            &query.rows,
            &tree::reachable_ids(&query.rows, query.include_trash),
        )
        .ok(),
        "navigable" => ids_response(
            &query.rows,
            &tree::navigable(&query.rows)
                .into_iter()
                .map(|row| row.id)
                .collect(),
        )
        .ok(),
        "versionIds" => {
            let message = query.message.as_ref()?;
            ids_response(&query.rows, &tree::version_ids(&query.rows, message)).ok()
        }
        "descendantIds" => {
            let selected: HashSet<String> = query.selected.into_iter().collect();
            ids_response(&query.rows, &tree::descendant_ids(&query.rows, &selected)).ok()
        }
        "deletionPlan" => {
            let selected: HashSet<String> = query.selected.into_iter().collect();
            let plan = tree::deletion_plan(&query.rows, &selected, query.all_versions);
            let mut deleted: Vec<String> = plan.deleted_ids.into_iter().collect();
            deleted.sort();
            let mut activate: Vec<String> = plan.activate_existing.into_iter().collect();
            activate.sort();
            let mut clear: Vec<String> = plan.clear_active_children.into_iter().collect();
            clear.sort();
            serde_json::to_string(&PlanResponse {
                deleted_ids: deleted,
                promoted: plan
                    .promoted
                    .into_iter()
                    .map(|row| PromotedDto {
                        id: row.id,
                        parent_id: row.parent_id,
                        variant_index: row.variant_index,
                        active: row.active,
                        version_group: row.version_group,
                    })
                    .collect(),
                activate_existing: activate,
                clear_active_children: clear,
                replacement_id: plan.replacement_id,
            })
            .ok()
        }
        "lastSibling" => {
            let parent = query.parent_id.as_deref()?;
            serde_json::to_string(&LastSiblingResponse {
                id: tree::last_sibling(&query.rows, parent).map(|row| row.id),
            })
            .ok()
        }
        "pathTo" => {
            let target = query.message_id.as_deref()?;
            let ids: Vec<String> = tree::path_to(&query.rows, target)
                .into_iter()
                .map(|row| row.id)
                .collect();
            serde_json::to_string(&IdsResponse { ids }).ok()
        }
        "forkLinks" => {
            let links = tree::fork_links(&query.rows, &query.new_ids)?;
            serde_json::to_string(&ForkLinksResponse {
                links: links
                    .into_iter()
                    .map(|link| ForkLinkDto {
                        id: link.id,
                        parent_id: link.parent_id,
                    })
                    .collect(),
            })
            .ok()
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chat_core::{Role, ROOT_PARENT};
    use serde_json::json;

    fn light(id: &str, parent: &str, variant: i32, active: bool) -> MessageLight {
        MessageLight {
            id: id.into(),
            parent_id: parent.into(),
            role: Role::User,
            active,
            visible: true,
            trashed_at: None,
            variant_index: variant,
            version_group: None,
        }
    }

    fn rows() -> Vec<MessageLight> {
        vec![
            light("u1", ROOT_PARENT, 0, true),
            light("a1", "u1", 0, true),
            light("u2", "a1", 0, true),
            light("a1b", "u1", 1, false),
        ]
    }

    fn call(value: serde_json::Value) -> Option<serde_json::Value> {
        query(&value.to_string()).map(|raw| serde_json::from_str(&raw).unwrap())
    }

    #[test]
    fn ids_ops_follow_the_rust_tree_rules() {
        let rows = rows();
        assert_eq!(
            call(json!({"op":"pathTo","rows":rows,"messageId":"u2"})).unwrap()["ids"],
            json!(["u1", "a1", "u2"])
        );
        assert_eq!(
            call(json!({"op":"lastSibling","rows":rows,"parentId":"u1"})).unwrap()["id"],
            json!("a1b")
        );
        let mut hidden = rows.clone();
        hidden[2].visible = false;
        hidden[2].trashed_at = Some(1);
        assert_eq!(
            call(json!({"op":"navigable","rows":hidden})).unwrap()["ids"],
            json!(["u1", "a1", "a1b"])
        );
        assert_eq!(
            call(json!({"op":"reachable","rows":hidden,"includeTrash":true})).unwrap()["ids"],
            json!(["u1", "a1", "u2", "a1b"])
        );
        assert_eq!(
            call(json!({"op":"ancestry","rows":rows,"targetId":"u2"})).unwrap()["ids"],
            json!(["u1", "a1", "u2"])
        );
    }

    #[test]
    fn fork_and_plan_ops_expose_topology_without_message_bodies() {
        let rows = rows();
        let fork =
            call(json!({"op":"forkLinks","rows":rows[..3],"newIds":["n1","n2","n3"]})).unwrap();
        assert_eq!(
            fork["links"],
            json!([
                {"id":"n1","parentId":""},
                {"id":"n2","parentId":"n1"},
                {"id":"n3","parentId":"n2"}
            ])
        );
        assert!(call(json!({"op":"forkLinks","rows":rows,"newIds":["n1"]})).is_none());

        let plan =
            call(json!({"op":"deletionPlan","rows":rows,"selected":["a1"],"allVersions":false}))
                .unwrap();
        assert_eq!(plan["deletedIds"], json!(["a1"]));
        assert_eq!(plan["replacementId"], json!("a1b"));
        assert_eq!(plan["promoted"][0]["id"], json!("u2"));
        assert_eq!(plan["promoted"][0]["parentId"], json!("a1b"));
        assert_eq!(plan["promoted"][0]["versionGroup"], json!("a1"));
    }

    #[test]
    fn sibling_count_ops_and_invalid_requests_are_safe() {
        let rows = rows();
        assert_eq!(
            call(json!({"op":"siblingCounts","rows":rows})).unwrap()["counts"],
            json!({"":1, "u1":2, "a1":1})
        );
        assert_eq!(
            call(json!({"op":"siblingCountsOf","parentIds":["u1","u1","a1"]})).unwrap()["counts"],
            json!({"u1":2, "a1":1})
        );
        assert!(call(json!({"op":"nope","rows":rows})).is_none());
        assert!(query("{bad").is_none());
        assert!(call(json!({"op":"versionIds","rows":rows})).is_none());
    }
}
