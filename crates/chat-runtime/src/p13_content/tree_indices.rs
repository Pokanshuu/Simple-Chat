//! Compact index queries behind the old `treeIndices` JNI entry point.
//!
//! The bridge parsed `[rows, selected]` JSON (lightweight skeleton rows only)
//! and mapped an integer op to the `chat-core::message_tree` rules:
//!
//! - `0`: active path (display-independent),
//! - `1`: active path for projection (skips hidden tails),
//! - `2`: `CURRENT_KEEP_BRANCHES` deletion ids,
//! - `3`: `ALL_VERSIONS` deletion ids,
//! - `4`: `CURRENT_AND_DESCENDANTS` deletion ids,
//! - anything else / malformed JSON: `None` (the old JNI returned `null`).
//!
//! The result is indices into `rows` in the order the rule produces them, so
//! message bodies and attachment payloads never cross the bridge.

use chat_core::{message_tree as tree, MessageDeletionScope as Scope, MessageLight};
use std::collections::{HashMap, HashSet};

pub fn indices(metadata_json: &str, op: i32) -> Option<Vec<i32>> {
    let (rows, selected) =
        serde_json::from_str::<(Vec<MessageLight>, HashSet<String>)>(metadata_json).ok()?;
    let indices: Vec<i32> = match op {
        0 | 1 => {
            let path = if op == 0 {
                tree::active_path(&rows)
            } else {
                tree::active_path_for_projection(&rows)
            };
            let positions: HashMap<_, _> = rows
                .iter()
                .enumerate()
                .map(|(index, row)| (row.id.as_str(), index as i32))
                .collect();
            path.iter()
                .filter_map(|row| positions.get(row.id.as_str()).copied())
                .collect()
        }
        2..=4 => {
            let scope = match op {
                2 => Scope::CurrentKeepBranches,
                3 => Scope::AllVersions,
                _ => Scope::CurrentAndDescendants,
            };
            let deleted = tree::deletion_ids(&rows, &selected, scope);
            rows.iter()
                .enumerate()
                .filter(|(_, row)| deleted.contains(&row.id))
                .map(|(index, _)| index as i32)
                .collect()
        }
        _ => return None,
    };
    Some(indices)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn row(id: &str, parent: &str, role: &str, active: bool, visible: bool, variant: i32) -> serde_json::Value {
        json!({
            "id": id, "parent_id": parent, "role": role, "active": active,
            "visible": visible, "trashed_at": null, "variant_index": variant,
            "version_group": null
        })
    }

    fn rows() -> Vec<serde_json::Value> {
        vec![
            row("u1", "", "user", true, true, 0),
            row("a1", "u1", "assistant", true, true, 0),
            row("a1b", "u1", "assistant", false, true, 1),
            row("u2", "a1", "user", true, true, 0),
        ]
    }

    fn payload(rows: &[serde_json::Value], selected: &[&str]) -> String {
        json!([rows, selected]).to_string()
    }

    #[test]
    fn active_and_projection_ops_return_row_indices_in_path_order() {
        let rows = rows();
        assert_eq!(indices(&payload(&rows, &[]), 0), Some(vec![0, 1, 3]));
        assert_eq!(indices(&payload(&rows, &[]), 1), Some(vec![0, 1, 3]));

        // A hidden active leaf is on the display-independent active path but is
        // dropped from the projection.
        let hidden = vec![
            row("u1", "", "user", true, true, 0),
            row("a1", "u1", "assistant", true, false, 0),
        ];
        assert_eq!(indices(&payload(&hidden, &[]), 0), Some(vec![0, 1]));
        assert_eq!(indices(&payload(&hidden, &[]), 1), Some(vec![0]));

        // A row order different from the path order still maps to row indices.
        let reordered = vec![
            row("a1", "u1", "assistant", true, true, 0),
            row("u1", "", "user", true, true, 0),
        ];
        assert_eq!(indices(&payload(&reordered, &[]), 0), Some(vec![1, 0]));
        assert_eq!(indices(&payload(&[], &[]), 0), Some(Vec::new()));
    }

    #[test]
    fn deletion_ops_follow_scope_rules() {
        let rows = rows();
        // CURRENT_KEEP_BRANCHES deletes only the selected row.
        assert_eq!(indices(&payload(&rows, &["a1"]), 2), Some(vec![1]));
        // ALL_VERSIONS expands to sibling versions of the same role/parent.
        assert_eq!(indices(&payload(&rows, &["a1"]), 3), Some(vec![1, 2]));
        // CURRENT_AND_DESCENDANTS includes children.
        assert_eq!(indices(&payload(&rows, &["a1"]), 4), Some(vec![1, 3]));
        // Empty selection yields an empty index list, not None.
        assert_eq!(indices(&payload(&rows, &[]), 2), Some(Vec::new()));
    }

    #[test]
    fn invalid_json_missing_fields_and_unknown_ops_return_none() {
        assert_eq!(indices("not json", 0), None);
        assert_eq!(indices("{}", 0), None);
        assert_eq!(indices(r#"[[]]"#, 0), None);
        assert_eq!(indices(r#"[[{"id":"u1"}],[]]"#, 0), None);
        assert_eq!(indices(&payload(&rows(), &[]), -1), None);
        assert_eq!(indices(&payload(&rows(), &[]), 5), None);
        assert_eq!(indices(&payload(&rows(), &[]), i32::MAX), None);
    }
}
