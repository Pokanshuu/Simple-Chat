//! Backup/import pure rules migrated from Backup.kt (`ImportModeTest`):
//! - `unique_copy_title`: pick the first non-taken candidate. Kotlin supplies
//!   the localized candidate list in rule order: original title, title+suffix,
//!   then `suffixN(n)` for n = 2, 3, … (enough candidates for every taken
//!   title). Rust owns collision selection so the copy/fork numbering rule is
//!   one implementation shared by import RENAME and conversation fork.
//! - `fresh_message_refs` / `fresh_compaction_refs`: remap ids as
//!   `<newId>#<oldId>`; blank old ids (root parent) stay blank; `versionGroup`
//!   stays null when absent (blank present maps to ""); compactions remap both
//!   their own id and `throughMessageId` so summaries keep pointing at imported
//!   messages. Kotlin copies all other fields unchanged (title/content/times/
//!   attachments/timeline etc. never cross JNI).

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FreshMessageRef {
    pub id: String,
    pub parent_id: String,
    pub version_group: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FreshCompactionRef {
    pub id: String,
    pub through_message_id: String,
}

fn remap(new_id: &str, old: &str) -> String {
    if old.trim().is_empty() {
        String::new()
    } else {
        format!("{new_id}#{old}")
    }
}

/// Candidates are in display order. `taken` is an exact-match set.
pub fn unique_copy_title(candidates: &[String], taken: &[String]) -> Option<String> {
    candidates
        .iter()
        .find(|candidate| !taken.iter().any(|t| t == *candidate))
        .cloned()
}

pub fn fresh_message_refs(new_id: &str, refs: &[FreshMessageRef]) -> Vec<FreshMessageRef> {
    refs.iter()
        .map(|r| FreshMessageRef {
            id: remap(new_id, &r.id),
            parent_id: remap(new_id, &r.parent_id),
            version_group: r.version_group.as_deref().map(|old| remap(new_id, old)),
        })
        .collect()
}

pub fn fresh_compaction_refs(
    new_id: &str,
    refs: &[FreshCompactionRef],
) -> Vec<FreshCompactionRef> {
    refs.iter()
        .map(|r| FreshCompactionRef {
            id: remap(new_id, &r.id),
            through_message_id: remap(new_id, &r.through_message_id),
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn candidates(title: &str, suffix: &str) -> Vec<String> {
        let mut v = vec![title.to_string(), format!("{title}{suffix}")];
        for n in 2..=6 {
            v.push(format!("{title}（副本 {n}）"));
        }
        v
    }

    fn taken(values: &[&str]) -> Vec<String> {
        values.iter().map(|v| v.to_string()).collect()
    }

    #[test]
    fn copy_title_picks_first_free_candidate_in_localized_order() {
        let c = candidates("周末计划", "（副本）");
        assert_eq!(unique_copy_title(&c, &taken(&["别的"])).as_deref(), Some("周末计划"));
        assert_eq!(unique_copy_title(&c, &taken(&["周末计划"])).as_deref(), Some("周末计划（副本）"));
        assert_eq!(
            unique_copy_title(&c, &taken(&["周末计划", "周末计划（副本）"])).as_deref(),
            Some("周末计划（副本 2）")
        );
        assert_eq!(
            unique_copy_title(
                &c,
                &taken(&["周末计划", "周末计划（副本）", "周末计划（副本 2）", "周末计划（副本 3）"])
            )
            .as_deref(),
            Some("周末计划（副本 4）")
        );
        // Nothing free → None (caller can extend candidates).
        let all: Vec<String> = c.clone();
        assert_eq!(unique_copy_title(&c, &all), None);
    }

    #[test]
    fn fresh_ids_remap_messages_parent_and_version_group() {
        let refs = vec![
            FreshMessageRef { id: "old-u1".into(), parent_id: "".into(), version_group: None },
            FreshMessageRef { id: "old-a1".into(), parent_id: "old-u1".into(), version_group: Some("old-g".into()) },
            FreshMessageRef { id: "old-a2".into(), parent_id: "  ".into(), version_group: Some(" ".into()) },
        ];
        let fresh = fresh_message_refs("new", &refs);
        assert_eq!(
            fresh,
            vec![
                FreshMessageRef { id: "new#old-u1".into(), parent_id: "".into(), version_group: None },
                FreshMessageRef { id: "new#old-a1".into(), parent_id: "new#old-u1".into(), version_group: Some("new#old-g".into()) },
                FreshMessageRef { id: "new#old-a2".into(), parent_id: "".into(), version_group: Some("".into()) },
            ]
        );
        // Old and fresh ids never collide even when newId starts with oldId.
        let same = fresh_message_refs("same~1720000000000", &refs);
        assert!(same.iter().all(|r| r.id.starts_with("same~1720000000000#")));
        assert!(same.iter().all(|r| !refs.iter().any(|o| o.id == r.id)));
    }

    #[test]
    fn fresh_ids_remap_compaction_id_and_boundary() {
        let refs = vec![FreshCompactionRef { id: "old-cmp".into(), through_message_id: "old-a1".into() }];
        let fresh = fresh_compaction_refs("new", &refs);
        assert_eq!(
            fresh,
            vec![FreshCompactionRef { id: "new#old-cmp".into(), through_message_id: "new#old-a1".into() }]
        );
        let msgs = fresh_message_refs(
            "new",
            &[FreshMessageRef { id: "old-a1".into(), parent_id: "".into(), version_group: None }],
        );
        assert!(msgs.iter().any(|m| m.id == fresh[0].through_message_id));
    }
}
