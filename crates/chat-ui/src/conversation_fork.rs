//! ChatRepository conversation-fork planning (Round 186).
//!
//! Rust selects the active path up to the requested message, drops trashed or
//! tombstoned rows, rewires fresh ids into a new parent chain and computes the
//! non-colliding copy title (including stripping an existing localized copy
//! suffix). Room remains the adapter: it copies entity bodies and writes the
//! new conversation, messages, attachment refs and preset links.

use chat_core::message_tree as tree;
use chat_core::{MessageLight, Role};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ForkRequest {
    from_message_id: String,
    rows: Vec<ForkRow>,
    title: String,
    taken_titles: Vec<String>,
    fork_suffix: String,
    fork_suffix_n: String,
    new_message_ids: Vec<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ForkRow {
    id: String,
    parent_id: String,
    active: bool,
    variant_index: i32,
    #[serde(default)]
    version_group: Option<String>,
    #[serde(default)]
    trashed_at: Option<i64>,
    #[serde(default)]
    is_deleted_node: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ForkLinkRow {
    source_id: String,
    id: String,
    parent_id: String,
}

#[derive(Debug, Serialize)]
struct ForkPlanResponse {
    title: String,
    links: Vec<ForkLinkRow>,
}

/// Strip one trailing localized copy suffix. Mirrors the previous Kotlin
/// regex `(（副本( \d+)?）|\(copy( \d+)?\))$`, which recognized both bundled
/// locales regardless of the current UI language.
fn strip_pattern<'a>(title: &'a str, close: char, plain: &str) -> Option<&'a str> {
    let head = title.strip_suffix(close)?;
    let open = plain.strip_suffix(close)?;
    if let Some(base) = head.strip_suffix(open) {
        return Some(base);
    }
    let space = head.rfind(' ')?;
    let digits = &head[space + 1..];
    if digits.is_empty() || !digits.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    head[..space].strip_suffix(open)
}

fn strip_fork_suffix(title: &str) -> &str {
    strip_pattern(title, '）', "（副本）")
        .or_else(|| strip_pattern(title, ')', "(copy)"))
        .unwrap_or(title)
}

fn format_suffix_number(template: &str, number: usize) -> String {
    let number = number.to_string();
    let rendered = template.replace("%1$d", &number).replace("%d", &number);
    rendered
}

fn unique_fork_title(
    title: &str,
    taken: &[String],
    suffix: &str,
    suffix_n: &str,
) -> Option<String> {
    let stripped = strip_fork_suffix(title);
    let base = if stripped.trim().is_empty() {
        title
    } else {
        stripped
    };
    let mut candidates = Vec::with_capacity(taken.len() + 2);
    candidates.push(base.to_string());
    candidates.push(format!("{base}{suffix}"));
    for number in 2..=taken.len() + 2 {
        candidates.push(format!("{base}{}", format_suffix_number(suffix_n, number)));
    }
    candidates
        .into_iter()
        .find(|candidate| !taken.iter().any(|existing| existing == candidate))
}

/// Plan a fork from a skeleton-row snapshot into title + fresh parent links.
pub fn plan(input_json: &str) -> Option<String> {
    let request: ForkRequest = serde_json::from_str(input_json).ok()?;
    let by_id: HashMap<&str, &ForkRow> = request
        .rows
        .iter()
        .map(|row| (row.id.as_str(), row))
        .collect();
    // Role is irrelevant to active-path traversal and link rewiring; only the
    // structural fields are deserialized from the fork request.
    let lights: Vec<MessageLight> = request
        .rows
        .iter()
        .map(|row| MessageLight {
            id: row.id.clone(),
            parent_id: row.parent_id.clone(),
            role: Role::User,
            active: row.active,
            visible: row.trashed_at.is_none() && !row.is_deleted_node,
            trashed_at: row.trashed_at,
            variant_index: row.variant_index,
            version_group: row.version_group.clone(),
        })
        .collect();
    let path: Vec<MessageLight> = tree::path_to(&lights, &request.from_message_id)
        .into_iter()
        .filter(|row| {
            by_id
                .get(row.id.as_str())
                .is_some_and(|source| source.trashed_at.is_none() && !source.is_deleted_node)
        })
        .collect();
    if path.is_empty() {
        return None;
    }
    let links = tree::fork_links(&path, &request.new_message_ids)?;
    let title = unique_fork_title(
        &request.title,
        &request.taken_titles,
        &request.fork_suffix,
        &request.fork_suffix_n,
    )?;
    serde_json::to_string(&ForkPlanResponse {
        title,
        links: path
            .iter()
            .zip(links)
            .map(|(source, link)| ForkLinkRow {
                source_id: source.id.clone(),
                id: link.id,
                parent_id: link.parent_id,
            })
            .collect(),
    })
    .ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn row(id: &str, parent: &str, active: bool, variant: i32) -> Value {
        json!({
            "id": id, "parentId": parent, "active": active, "variantIndex": variant
        })
    }

    fn plan_value(request: Value) -> Option<Value> {
        let raw = plan(&request.to_string())?;
        Some(serde_json::from_str(&raw).unwrap())
    }

    fn request(rows: Value, new_ids: Value) -> Value {
        json!({
            "fromMessageId": "u2",
            "rows": rows,
            "title": "Plan",
            "takenTitles": [],
            "forkSuffix": "（副本）",
            "forkSuffixN": "（副本 %1$d）",
            "newMessageIds": new_ids
        })
    }

    #[test]
    fn fork_selects_active_prefix_drops_trash_and_rewires_fresh_ids() {
        let rows = json!([
            row("u1", "", true, 0),
            row("a1", "u1", true, 0),
            row("u2", "a1", true, 0),
            row("a2", "u2", true, 0),
            row("old", "a1", false, 0),
            {"id": "u1b", "parentId": "", "active": false, "variantIndex": 1},
            {"id": "trash", "parentId": "u2", "active": false, "variantIndex": 1, "trashedAt": 9},
            {"id": "tomb", "parentId": "u2", "active": false, "variantIndex": 2, "isDeletedNode": true}
        ]);
        let plan = plan_value(request(rows, json!(["n1", "n2", "n3", "n4"]))).unwrap();
        assert_eq!(plan["title"], json!("Plan"));
        assert_eq!(
            plan["links"],
            json!([
                {"sourceId": "u1", "id": "n1", "parentId": ""},
                {"sourceId": "a1", "id": "n2", "parentId": "n1"},
                {"sourceId": "u2", "id": "n3", "parentId": "n2"}
            ])
        );

        let short = plan_value(request(
            json!([
                row("u1", "", true, 0),
                row("a1", "u1", true, 0),
                row("u2", "a1", true, 0)
            ]),
            json!(["n1"]),
        ));
        assert!(short.is_none());

        let off_branch = plan_value(request(
            json!([
                row("u1", "", true, 0),
                row("a1", "u1", true, 0),
                row("u2b", "a1", true, 1),
                {"id": "u2", "parentId": "a1", "active": false, "variantIndex": 0}
            ]),
            json!(["n1", "n2", "n3", "n4"]),
        ));
        assert!(off_branch.is_none());

        let trashed_target = plan_value(request(
            json!([
                row("u1", "", true, 0),
                row("a1", "u1", true, 0),
                {"id": "u2", "parentId": "a1", "active": true, "variantIndex": 0, "trashedAt": 9}
            ]),
            json!(["n1", "n2", "n3"]),
        ))
        .unwrap();
        // The trashed target row is dropped, leaving its clean ancestors as the fork.
        assert_eq!(
            trashed_target["links"],
            json!([
                {"sourceId": "u1", "id": "n1", "parentId": ""},
                {"sourceId": "a1", "id": "n2", "parentId": "n1"}
            ])
        );
    }

    #[test]
    fn fork_title_strips_both_bundled_suffixes_and_numbers_copies() {
        assert_eq!(strip_fork_suffix("周末计划（副本）"), "周末计划");
        assert_eq!(strip_fork_suffix("周末计划（副本 2）"), "周末计划");
        // The old regex removed only "(copy)", leaving a preceding space in
        // place. Keep that exact title semantics.
        assert_eq!(strip_fork_suffix("Weekend (copy)"), "Weekend ");
        assert_eq!(strip_fork_suffix("Weekend (copy 3)"), "Weekend ");
        assert_eq!(strip_fork_suffix("Weekend（副本 3）"), "Weekend");
        assert_eq!(strip_fork_suffix("Weekend (copy x)"), "Weekend (copy x)");

        let taken = ["周末计划".to_string(), "周末计划（副本）".to_string()];
        assert_eq!(
            unique_fork_title("周末计划", &taken, "（副本）", "（副本 %1$d）").as_deref(),
            Some("周末计划（副本 2）")
        );
        let taken3 = [
            "周末计划".to_string(),
            "周末计划（副本）".to_string(),
            "周末计划（副本 2）".to_string(),
        ];
        assert_eq!(
            unique_fork_title("周末计划（副本 2）", &taken3, "（副本）", "（副本 %1$d）")
                .as_deref(),
            Some("周末计划（副本 3）")
        );
        let english_taken = ["Plan ".to_string(), "Plan (copy)".to_string()];
        assert_eq!(
            unique_fork_title("Plan (copy 2)", &english_taken, "(copy)", "(copy %1$d)").as_deref(),
            Some("Plan (copy 2)")
        );
        assert_eq!(
            unique_fork_title(
                "Weekend(copy)",
                &["Weekend".to_string(), "Weekend(copy)".to_string()],
                "(copy)",
                "(copy %1$d)"
            )
            .as_deref(),
            Some("Weekend(copy 2)")
        );
        // Only a suffix: stripping empties the title, so the original is kept.
        assert_eq!(
            unique_fork_title("(copy)", &[], "(copy)", "(copy %1$d)").as_deref(),
            Some("(copy)")
        );
        let all_taken = [
            "Plan ".to_string(),
            "Plan (copy)".to_string(),
            "Plan (copy 2)".to_string(),
            "Plan (copy 3)".to_string(),
            "Plan (copy 4)".to_string(),
        ];
        assert_eq!(
            unique_fork_title("Plan ", &all_taken, "(copy)", "(copy %1$d)").as_deref(),
            Some("Plan (copy 5)")
        );
    }

    #[test]
    fn fork_plan_rejects_malformed_requests() {
        assert!(plan("not json").is_none());
        assert!(plan(&json!({"fromMessageId": "u2"}).to_string()).is_none());
        let missing_rows = json!({
            "fromMessageId": "u2", "rows": [], "title": "Plan",
            "takenTitles": [], "forkSuffix": "（副本）",
            "forkSuffixN": "（副本 2）", "newMessageIds": []
        });
        assert!(plan_value(missing_rows).is_none());
    }
}
