//! Conversation duplication planning ("Duplicate chat").
//!
//! Rust owns the shared rules for copying an entire conversation into an
//! independent snapshot: filtering trashed/tombstoned rows, promoting their
//! surviving children to the nearest kept ancestor, rewiring fresh ids / parent
//! links / variant order / projected active path / version-group keys, remapping
//! compaction boundaries and computing the unique localized copy title.
//!
//! The host (Kotlin/Swift) owns persistence and platform IO: it reads Room rows,
//! supplies fresh id pools (message ids, compaction ids, group keys) and the
//! localized suffix templates, writes the returned plan and copies the session
//! wallpaper file. Like the other chat-runtime planners this module has no
//! clock, filesystem or random logic.
//!
//! Request JSON (all camelCase):
//!
//! ```json
//! {
//!   "rows": [{"id","parentId","variantIndex","active","versionGroup",
//!             "trashedAt","isDeletedNode","createdAt"}],
//!   "compactions": [{"id","throughMessageId"}],
//!   "title": "原标题",
//!   "takenTitles": ["原标题"],
//!   "copySuffix": "（副本）",
//!   "copySuffixN": "（副本 %1$d）",
//!   "newMessageIds": ["uuid", "..."],   // >= kept row count, consumed in source order
//!   "newCompactionIds": ["uuid", "..."],// >= kept compaction count, consumed in input order
//!   "newGroupKeys": ["uuid", "..."]      // fresh versionGroup keys for unresolved old keys
//! }
//! ```
//!
//! Response JSON: `{title, messages:[{sourceId,id,parentId,variantIndex,active,
//! versionGroup}], compactions:[{sourceId,id,throughMessageId}],
//! droppedMessageIds:[...], droppedCompactionIds:[...]}`.
//!
//! ## Deleted rows
//!
//! Message deletion in this app only sets `trashedAt` / scrubs a tombstone; it
//! never rewrites the parent chain, so a deleted node can still have surviving
//! (visible) descendants behind it. The duplicate excludes the deleted node
//! itself, but keeps those descendants and reattaches them to the **nearest kept
//! ancestor** (or the root) so no copied `parentId` points at a message that is
//! not in the copy. Children under one new parent are sorted by the original
//! tree's deterministic pre-order (siblings by `variantIndex`, `id`; missing
//! parents are treated as roots; unreachable/cyclic rows append by
//! `(createdAt, id)`) and renumbered from 0, which keeps the
//! `(conversationId, parentId, variantIndex)` unique index collision-free.
//!
//! ## `active`
//!
//! The host displays the source through `message_tree::active_path_for_projection`
//! (active+visible → active bridge with a visible descendant → first visible).
//! The kept nodes on that displayed path stay active; when a deleted bridge
//! disappears, its first kept descendant on the path takes over. Off-path
//! branches keep their own selected version using the same projection choice,
//! and a parent with surviving children but no selectable node activates its
//! first kept child (the renderer's visible fallback would show it anyway).
//! Every new parent has at most one active child.
//!
//! ## `versionGroup`
//!
//! A non-empty group key that names a kept message maps to that message's new
//! id; one that names a dropped message maps to its nearest kept ancestor's new
//! id (or a fresh group key when there is none); an unknown old key gets a fresh
//! group key shared by every message that used it. `None` stays `None` and the
//! empty string stays empty (the legacy "group by parentId" convention).
//!
//! ## Compactions
//!
//! A summary whose `throughMessageId` is a kept message is copied with the new
//! boundary; a summary covering an excluded/missing message is dropped (never a
//! dangling reference, and the copy simply falls back to the full context).

use chat_core::message_tree as tree;
use chat_core::{MessageLight, Role};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

const ROOT_PARENT: &str = "";

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct DuplicateRequest {
    rows: Vec<DuplicateRow>,
    #[serde(default)]
    compactions: Vec<CompactionBoundary>,
    title: String,
    taken_titles: Vec<String>,
    copy_suffix: String,
    copy_suffix_n: String,
    new_message_ids: Vec<String>,
    #[serde(default)]
    new_compaction_ids: Vec<String>,
    #[serde(default)]
    new_group_keys: Vec<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct DuplicateRow {
    id: String,
    #[serde(default)]
    parent_id: String,
    #[serde(default)]
    variant_index: i32,
    #[serde(default)]
    active: bool,
    #[serde(default)]
    version_group: Option<String>,
    #[serde(default)]
    trashed_at: Option<i64>,
    #[serde(default)]
    is_deleted_node: bool,
    #[serde(default)]
    created_at: i64,
}

impl DuplicateRow {
    fn visible(&self) -> bool {
        self.trashed_at.is_none() && !self.is_deleted_node
    }
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CompactionBoundary {
    id: String,
    through_message_id: String,
}

#[derive(Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
struct PlannedMessage {
    source_id: String,
    id: String,
    parent_id: String,
    variant_index: i32,
    active: bool,
    version_group: Option<String>,
}

#[derive(Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
struct PlannedCompaction {
    source_id: String,
    id: String,
    through_message_id: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct DuplicatePlanResponse {
    title: String,
    messages: Vec<PlannedMessage>,
    compactions: Vec<PlannedCompaction>,
    dropped_message_ids: Vec<String>,
    dropped_compaction_ids: Vec<String>,
}

fn format_suffix_number(template: &str, number: usize) -> String {
    let number = number.to_string();
    template.replace("%1$d", &number).replace("%d", &number)
}

/// Strict `title + suffix` on the first copy (never the source title itself,
/// never stripping an existing suffix), then `title + suffixN(2)`, `(3)`… for
/// collisions. `taken_titles` is the full title list (including trash).
fn unique_duplicate_title(
    title: &str,
    taken_titles: &[String],
    suffix: &str,
    suffix_n: &str,
) -> Option<String> {
    let taken: HashSet<&str> = taken_titles.iter().map(String::as_str).collect();
    let first = format!("{title}{suffix}");
    if !taken.contains(first.as_str()) {
        return Some(first);
    }
    // With a distinct numbered template there are more candidates than taken
    // titles, so one free slot always exists before the bound is reached.
    for number in 2..=taken.len() + 2 {
        let candidate = format!("{title}{}", format_suffix_number(suffix_n, number));
        if !taken.contains(candidate.as_str()) {
            return Some(candidate);
        }
    }
    None
}

fn nearest_kept_ancestor(
    start: usize,
    rows: &[DuplicateRow],
    by_id: &HashMap<&str, usize>,
    kept: &HashSet<&str>,
) -> Option<usize> {
    let mut current = rows[start].parent_id.as_str();
    let mut seen: HashSet<&str> = HashSet::new();
    while !current.is_empty() && seen.insert(current) {
        if kept.contains(current) {
            return by_id.get(current).copied();
        }
        match by_id.get(current) {
            Some(&parent) => current = rows[parent].parent_id.as_str(),
            None => return None,
        }
    }
    None
}

/// Original tree pre-order position per row index. Siblings are ordered by
/// `(variantIndex, id)`; rows whose parent is missing are treated as root
/// children; unreachable/cyclic rows are appended by `(createdAt, id)`.
fn preorder_positions(rows: &[DuplicateRow], by_id: &HashMap<&str, usize>) -> Vec<usize> {
    let mut children: HashMap<String, Vec<usize>> = HashMap::new();
    for (index, row) in rows.iter().enumerate() {
        let key = if row.parent_id.is_empty() || by_id.contains_key(row.parent_id.as_str()) {
            row.parent_id.clone()
        } else {
            String::new()
        };
        children.entry(key).or_default().push(index);
    }
    for list in children.values_mut() {
        list.sort_by(|&a, &b| {
            (rows[a].variant_index, rows[a].id.as_str())
                .cmp(&(rows[b].variant_index, rows[b].id.as_str()))
        });
    }
    let mut position = vec![usize::MAX; rows.len()];
    let mut visited = vec![false; rows.len()];
    let mut next = 0usize;
    let mut stack: Vec<usize> = Vec::new();
    let mut walk = |roots: &[usize], visited: &mut [bool], position: &mut [usize], next: &mut usize| {
        stack.clear();
        stack.extend(roots.iter().rev().copied());
        while let Some(index) = stack.pop() {
            if visited[index] {
                continue;
            }
            visited[index] = true;
            position[index] = *next;
            *next += 1;
            if let Some(kids) = children.get(rows[index].id.as_str()) {
                for &child in kids.iter().rev() {
                    if !visited[child] {
                        stack.push(child);
                    }
                }
            }
        }
    };
    let roots: Vec<usize> = children.get(ROOT_PARENT).cloned().unwrap_or_default();
    walk(&roots, &mut visited, &mut position, &mut next);
    let mut unreachable: Vec<usize> = rows
        .iter()
        .enumerate()
        .filter(|(index, _)| !visited[*index])
        .map(|(index, _)| index)
        .collect();
    unreachable.sort_by(|&a, &b| {
        (rows[a].created_at, rows[a].id.as_str()).cmp(&(rows[b].created_at, rows[b].id.as_str()))
    });
    walk(&unreachable, &mut visited, &mut position, &mut next);
    position
}

fn has_visible_descendant(
    root_id: &str,
    rows: &[DuplicateRow],
    children: &HashMap<&str, Vec<usize>>,
) -> bool {
    let mut stack: Vec<usize> = children.get(root_id).cloned().unwrap_or_default();
    let mut seen: HashSet<usize> = HashSet::new();
    while let Some(index) = stack.pop() {
        if !seen.insert(index) {
            continue;
        }
        if rows[index].visible() {
            return true;
        }
        if let Some(kids) = children.get(rows[index].id.as_str()) {
            stack.extend(kids.iter().copied());
        }
    }
    false
}

/// The source's projection choice below `parent_id`: active+visible, else an
/// active bridge with a visible descendant, else the first visible child.
/// Follows hidden bridges iteratively (a long hidden chain cannot overflow the
/// stack) and returns the visible row it reaches.
fn pick_visible_choice(
    parent_id: &str,
    rows: &[DuplicateRow],
    children: &HashMap<&str, Vec<usize>>,
) -> Option<usize> {
    let mut seen: HashSet<&str> = HashSet::new();
    let mut current = parent_id;
    loop {
        if !seen.insert(current) {
            return None;
        }
        let kids = children.get(current)?;
        let choice = kids
            .iter()
            .copied()
            .find(|&index| rows[index].active && rows[index].visible())
            .or_else(|| {
                kids.iter().copied().find(|&index| {
                    rows[index].active
                        && has_visible_descendant(rows[index].id.as_str(), rows, children)
                })
            })
            .or_else(|| kids.iter().copied().find(|&index| rows[index].visible()))?;
        if rows[choice].visible() {
            return Some(choice);
        }
        current = rows[choice].id.as_str();
    }
}

/// Remap one `versionGroup` value; `None` means the request pool is malformed.
#[allow(clippy::too_many_arguments)]
fn remap_group_key(
    raw: Option<&str>,
    rows: &[DuplicateRow],
    by_id: &HashMap<&str, usize>,
    kept: &HashSet<&str>,
    new_id_by_source: &HashMap<&str, &str>,
    new_group_keys: &[String],
    cursor: &mut usize,
    used: &mut HashSet<String>,
    cache: &mut HashMap<String, String>,
) -> Option<Option<String>> {
    let Some(raw) = raw else { return Some(None) };
    if raw.is_empty() {
        return Some(Some(String::new()));
    }
    if let Some(&mapped) = new_id_by_source.get(raw) {
        return Some(Some(mapped.to_string()));
    }
    if let Some(mapped) = cache.get(raw) {
        return Some(Some(mapped.clone()));
    }
    // A dropped message id anchors to its surviving ancestor; an unknown opaque
    // key gets a fresh group key. Either way there is no dangling old id.
    let anchored = by_id
        .get(raw)
        .and_then(|&index| nearest_kept_ancestor(index, rows, by_id, kept))
        .and_then(|anchor| new_id_by_source.get(rows[anchor].id.as_str()))
        .map(|value| value.to_string());
    let mapped = match anchored {
        Some(value) => value,
        None => {
            let value = new_group_keys.get(*cursor)?.clone();
            *cursor += 1;
            if value.is_empty()
                || by_id.contains_key(value.as_str())
                || new_id_by_source.values().any(|existing| *existing == value.as_str())
                || !used.insert(value.clone())
            {
                return None;
            }
            value
        }
    };
    cache.insert(raw.to_string(), mapped.clone());
    Some(Some(mapped))
}

/// Plan a conversation duplication. Malformed JSON, invalid/duplicate ids,
/// exhausted id pools or an impossible title request return `None`.
pub fn plan(input_json: &str) -> Option<String> {
    let request: DuplicateRequest = serde_json::from_str(input_json).ok()?;
    let rows = &request.rows;

    let mut by_id: HashMap<&str, usize> = HashMap::with_capacity(rows.len());
    for (index, row) in rows.iter().enumerate() {
        if row.id.is_empty() || by_id.insert(row.id.as_str(), index).is_some() {
            return None;
        }
    }

    let kept_indices: Vec<usize> = rows
        .iter()
        .enumerate()
        .filter(|(_, row)| row.visible())
        .map(|(index, _)| index)
        .collect();
    let kept: HashSet<&str> = kept_indices.iter().map(|&i| rows[i].id.as_str()).collect();

    // Fresh message ids are consumed in source order; reject collisions with any
    // source row (the copy must never overwrite a source / other conversation row).
    if request.new_message_ids.len() < kept_indices.len() {
        return None;
    }
    let mut new_id_by_source: HashMap<&str, &str> = HashMap::with_capacity(kept_indices.len());
    let mut used_new_ids: HashSet<&str> = HashSet::with_capacity(kept_indices.len());
    for (slot, &index) in kept_indices.iter().enumerate() {
        let new_id = request.new_message_ids[slot].as_str();
        if new_id.is_empty()
            || new_id == ROOT_PARENT
            || by_id.contains_key(new_id)
            || !used_new_ids.insert(new_id)
        {
            return None;
        }
        new_id_by_source.insert(rows[index].id.as_str(), new_id);
    }

    // Nearest kept ancestor, then break any cycle in the kept-parent graph
    // deterministically (the first kept row on a cycle is detached to the root).
    let mut parent_source: Vec<Option<usize>> = vec![None; rows.len()];
    for &index in &kept_indices {
        parent_source[index] = nearest_kept_ancestor(index, rows, &by_id, &kept);
    }
    for &index in &kept_indices {
        let mut seen: HashSet<usize> = HashSet::new();
        let mut current = Some(index);
        while let Some(node) = current {
            if !seen.insert(node) {
                parent_source[index] = None;
                break;
            }
            current = parent_source[node];
        }
    }

    let pre_pos = preorder_positions(rows, &by_id);

    // Original children (sorted) for the projection / off-path selection rule.
    let mut original_children: HashMap<&str, Vec<usize>> = HashMap::new();
    for (index, row) in rows.iter().enumerate() {
        original_children
            .entry(row.parent_id.as_str())
            .or_default()
            .push(index);
    }
    for list in original_children.values_mut() {
        list.sort_by(|&a, &b| {
            (rows[a].variant_index, rows[a].id.as_str())
                .cmp(&(rows[b].variant_index, rows[b].id.as_str()))
        });
    }

    // Displayed active path of the source, using the same tree rule the host uses
    // when opening a conversation. Kept nodes on it claim their parent's choice.
    let lights: Vec<MessageLight> = rows
        .iter()
        .map(|row| MessageLight {
            id: row.id.clone(),
            parent_id: row.parent_id.clone(),
            role: Role::User,
            active: row.active,
            visible: row.visible(),
            trashed_at: row.trashed_at,
            variant_index: row.variant_index,
            version_group: row.version_group.clone(),
        })
        .collect();
    let displayed_path = tree::active_path_for_projection(&lights);
    let mut path_choice: HashMap<Option<usize>, usize> = HashMap::new();
    for node in &displayed_path {
        if let Some(&index) = by_id.get(node.id.as_str()) {
            if rows[index].visible() {
                path_choice.insert(parent_source[index], index);
            }
        }
    }

    // Group kept rows by their new parent (None = root), in deterministic order.
    let mut groups: BTreeMap<Option<usize>, Vec<usize>> = BTreeMap::new();
    for &index in &kept_indices {
        groups.entry(parent_source[index]).or_default().push(index);
    }

    let mut remapped_group_keys: HashMap<String, String> = HashMap::new();
    let mut used_group_keys: HashSet<String> = HashSet::new();
    let mut group_key_cursor = 0usize;

    let mut planned: HashMap<usize, PlannedMessage> = HashMap::with_capacity(kept_indices.len());
    for (parent_key, mut members) in groups {
        let from_path = path_choice
            .get(&parent_key)
            .copied()
            .filter(|index| members.contains(index));
        let parent_id = parent_key
            .map(|index| rows[index].id.as_str())
            .unwrap_or(ROOT_PARENT);
        let from_pick = pick_visible_choice(parent_id, rows, &original_children)
            .filter(|index| members.contains(index));
        members.sort_by(|&a, &b| {
            (pre_pos[a], rows[a].variant_index, rows[a].id.as_str()).cmp(&(
                pre_pos[b],
                rows[b].variant_index,
                rows[b].id.as_str(),
            ))
        });
        // No selectable node survives (the original children were all deleted,
        // none an active bridge) but kept children exist: the first kept child
        // takes over — the renderer's visible fallback would show it anyway.
        let chosen = from_path
            .or(from_pick)
            .or_else(|| members.first().copied());
        let new_parent_id = parent_key
            .and_then(|index| new_id_by_source.get(rows[index].id.as_str()).copied())
            .unwrap_or(ROOT_PARENT);
        for (position, &index) in members.iter().enumerate() {
            let row = &rows[index];
            let version_group = remap_group_key(
                row.version_group.as_deref(),
                rows,
                &by_id,
                &kept,
                &new_id_by_source,
                &request.new_group_keys,
                &mut group_key_cursor,
                &mut used_group_keys,
                &mut remapped_group_keys,
            )?;
            let new_id = new_id_by_source.get(row.id.as_str()).copied()?;
            planned.insert(
                index,
                PlannedMessage {
                    source_id: row.id.clone(),
                    id: new_id.to_string(),
                    parent_id: new_parent_id.to_string(),
                    variant_index: position as i32,
                    active: Some(index) == chosen,
                    version_group,
                },
            );
        }
    }
    // Output in source order (the host inserts in batches and tests rely on the
    // stable order).
    let messages: Vec<PlannedMessage> = kept_indices
        .iter()
        .filter_map(|index| planned.remove(index))
        .collect();

    let mut copied_compactions = Vec::new();
    let mut dropped_compaction_ids = Vec::new();
    let mut compaction_cursor = 0usize;
    let mut used_compaction_ids: HashSet<&str> = HashSet::new();
    for compaction in &request.compactions {
        match new_id_by_source.get(compaction.through_message_id.as_str()) {
            Some(&new_through) => {
                let new_id = request.new_compaction_ids.get(compaction_cursor)?.as_str();
                compaction_cursor += 1;
                if new_id.is_empty() || !used_compaction_ids.insert(new_id) {
                    return None;
                }
                copied_compactions.push(PlannedCompaction {
                    source_id: compaction.id.clone(),
                    id: new_id.to_string(),
                    through_message_id: new_through.to_string(),
                });
            }
            None => dropped_compaction_ids.push(compaction.id.clone()),
        }
    }

    let title = unique_duplicate_title(
        &request.title,
        &request.taken_titles,
        &request.copy_suffix,
        &request.copy_suffix_n,
    )?;
    let dropped_message_ids = rows
        .iter()
        .filter(|row| !row.visible())
        .map(|row| row.id.clone())
        .collect();

    serde_json::to_string(&DuplicatePlanResponse {
        title,
        messages,
        compactions: copied_compactions,
        dropped_message_ids,
        dropped_compaction_ids,
    })
    .ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn row(id: &str, parent: &str) -> Value {
        json!({
            "id": id, "parentId": parent, "variantIndex": 0, "active": false,
            "versionGroup": null, "trashedAt": null, "isDeletedNode": false, "createdAt": 0
        })
    }

    fn active(mut value: Value) -> Value {
        value["active"] = json!(true);
        value
    }

    fn variant(mut value: Value, index: i32) -> Value {
        value["variantIndex"] = json!(index);
        value
    }

    fn trashed(mut value: Value) -> Value {
        value["trashedAt"] = json!(111);
        value
    }

    fn tombstone(mut value: Value) -> Value {
        value["isDeletedNode"] = json!(true);
        value
    }

    fn group(mut value: Value, key: &str) -> Value {
        value["versionGroup"] = json!(key);
        value
    }

    fn compaction(id: &str, through: &str) -> Value {
        json!({"id": id, "throughMessageId": through})
    }

    /// Request with default title/suffix pools sized to the inputs.
    fn request(rows: &[Value], compactions: &[Value]) -> Value {
        let message_ids: Vec<String> = (1..=rows.len()).map(|i| format!("n{i}")).collect();
        let compaction_ids: Vec<String> = (1..=compactions.len()).map(|i| format!("c{i}")).collect();
        let group_keys: Vec<String> = (1..=rows.len() + compactions.len() + 1)
            .map(|i| format!("g{i}"))
            .collect();
        json!({
            "rows": rows,
            "compactions": compactions,
            "title": "原标题",
            "takenTitles": ["原标题"],
            "copySuffix": "（副本）",
            "copySuffixN": "（副本 %1$d）",
            "newMessageIds": message_ids,
            "newCompactionIds": compaction_ids,
            "newGroupKeys": group_keys,
        })
    }

    fn plan_of(request: &Value) -> Value {
        let raw = plan(&request.to_string()).expect("valid duplicate plan");
        serde_json::from_str(&raw).expect("plan JSON")
    }

    fn title_of(title: &str, taken: &[&str], suffix: &str, suffix_n: &str) -> Option<String> {
        let mut request = request(&[], &[]);
        request["title"] = json!(title);
        request["takenTitles"] = json!(taken);
        request["copySuffix"] = json!(suffix);
        request["copySuffixN"] = json!(suffix_n);
        plan(&request.to_string()).map(|raw| {
            serde_json::from_str::<Value>(&raw).unwrap()["title"]
                .as_str()
                .unwrap()
                .to_string()
        })
    }

    fn message<'a>(plan: &'a Value, source: &str) -> &'a Value {
        plan["messages"]
            .as_array()
            .unwrap()
            .iter()
            .find(|m| m["sourceId"] == json!(source))
            .unwrap_or_else(|| panic!("missing planned message {source}"))
    }

    fn active_chain(plan: &Value) -> Vec<String> {
        let messages = plan["messages"].as_array().unwrap();
        let mut chain = Vec::new();
        let mut parent = String::new();
        loop {
            let mut children: Vec<&Value> = messages
                .iter()
                .filter(|m| {
                    m["parentId"].as_str() == Some(parent.as_str())
                        && m["active"].as_bool() == Some(true)
                })
                .collect();
            children.sort_by_key(|m| m["variantIndex"].as_i64().unwrap_or(0));
            let Some(next) = children.first() else { break };
            chain.push(next["sourceId"].as_str().unwrap().to_string());
            parent = next["id"].as_str().unwrap().to_string();
        }
        chain
    }

    /// Same structural invariants as the host-side contract test: fresh unique
    /// ids, no dangling/cyclic parents, collision-free contiguous variants and at
    /// most one active child per new parent.
    fn assert_structurally_sound(plan: &Value, rows: &[Value]) {
        let messages = plan["messages"].as_array().unwrap();
        let old_ids: HashSet<&str> = rows.iter().map(|r| r["id"].as_str().unwrap()).collect();
        let visible: HashSet<&str> = rows
            .iter()
            .filter(|r| r["trashedAt"].is_null() && r["isDeletedNode"] == json!(false))
            .map(|r| r["id"].as_str().unwrap())
            .collect();
        let new_ids: Vec<&str> = messages.iter().map(|m| m["id"].as_str().unwrap()).collect();
        let new_id_set: HashSet<&str> = new_ids.iter().copied().collect();
        assert_eq!(new_ids.len(), new_id_set.len(), "new message ids must be unique");
        assert!(new_ids.iter().all(|id| !id.is_empty() && !old_ids.contains(id)));
        assert_eq!(new_ids.len(), visible.len(), "every kept message is planned once");
        let planned_sources: HashSet<&str> = messages
            .iter()
            .map(|m| m["sourceId"].as_str().unwrap())
            .collect();
        assert_eq!(planned_sources, visible);
        let dropped: HashSet<&str> = plan["droppedMessageIds"]
            .as_array()
            .unwrap()
            .iter()
            .map(|id| id.as_str().unwrap())
            .collect();
        let invisible: HashSet<&str> = old_ids.difference(&visible).copied().collect();
        assert_eq!(dropped, invisible);
        for message in messages {
            let parent = message["parentId"].as_str().unwrap();
            assert!(parent.is_empty() || new_id_set.contains(parent), "dangling parent {parent}");
            assert!(!old_ids.contains(parent), "old id leaked into parentId");
        }
        let mut by_parent: HashMap<&str, Vec<&Value>> = HashMap::new();
        for message in messages {
            by_parent
                .entry(message["parentId"].as_str().unwrap())
                .or_default()
                .push(message);
        }
        for (parent, siblings) in &by_parent {
            let mut variants: Vec<i64> = siblings
                .iter()
                .map(|m| m["variantIndex"].as_i64().unwrap())
                .collect();
            variants.sort_unstable();
            assert_eq!(
                variants,
                (0..siblings.len() as i64).collect::<Vec<_>>(),
                "variants must be contiguous under {parent}"
            );
            let active_count = siblings
                .iter()
                .filter(|m| m["active"].as_bool() == Some(true))
                .count();
            assert!(active_count <= 1, "at most one active child under {parent}");
        }
        let by_new_id: HashMap<&str, &Value> = messages
            .iter()
            .map(|m| (m["id"].as_str().unwrap(), m))
            .collect();
        for start in messages {
            let mut seen: HashSet<&str> = HashSet::new();
            let mut current = Some(start["id"].as_str().unwrap());
            while let Some(id) = current {
                assert!(seen.insert(id), "parent cycle reaches {id}");
                let node = by_new_id.get(id).unwrap();
                current = node["parentId"].as_str().unwrap().strip_prefix("").filter(|p| !p.is_empty());
            }
        }
    }

    #[test]
    fn first_copy_is_strictly_title_plus_localized_suffix() {
        // Even when the source title itself is free, the copy appends the suffix.
        assert_eq!(
            title_of("周末计划", &["别的"], "（副本）", "（副本 %1$d）").as_deref(),
            Some("周末计划（副本）")
        );
        assert_eq!(
            title_of("周末计划", &[], "（副本）", "（副本 %1$d）").as_deref(),
            Some("周末计划（副本）")
        );
        assert_eq!(
            title_of("周末计划", &["周末计划", "别的"], "（副本）", "（副本 %1$d）").as_deref(),
            Some("周末计划（副本）")
        );
        assert_eq!(
            title_of("", &[], " (Copy)", " (Copy %1$d)").as_deref(),
            Some(" (Copy)")
        );
    }

    #[test]
    fn title_collisions_number_deterministically() {
        let suffix = "（副本）";
        let suffix_n = "（副本 %1$d）";
        assert_eq!(
            title_of("周末计划", &["周末计划", "周末计划（副本）"], suffix, suffix_n).as_deref(),
            Some("周末计划（副本 2）")
        );
        assert_eq!(
            title_of(
                "周末计划",
                &["周末计划", "周末计划（副本）", "周末计划（副本 2）"],
                suffix,
                suffix_n
            )
            .as_deref(),
            Some("周末计划（副本 3）")
        );
        // Gaps are skipped: the smallest free number wins.
        assert_eq!(
            title_of(
                "周末计划",
                &[
                    "周末计划",
                    "周末计划（副本）",
                    "周末计划（副本 3）",
                    "周末计划（副本 4）"
                ],
                suffix,
                suffix_n
            )
            .as_deref(),
            Some("周末计划（副本 2）")
        );
        // Titles in the trash still occupy the name: the list is all titles.
        assert_eq!(
            title_of(
                "周末计划",
                &["周末计划（副本）", "周末计划（副本 2）", "周末计划（副本 3）"],
                suffix,
                suffix_n
            )
            .as_deref(),
            Some("周末计划（副本 4）")
        );
    }

    #[test]
    fn copying_a_copy_appends_the_suffix_again_instead_of_stripping_it() {
        assert_eq!(
            title_of(
                "周末计划（副本）",
                &["周末计划", "周末计划（副本）"],
                "（副本）",
                "（副本 %1$d）"
            )
            .as_deref(),
            Some("周末计划（副本）（副本）")
        );
        assert_eq!(
            title_of(
                "周末计划（副本）",
                &["周末计划", "周末计划（副本）", "周末计划（副本）（副本）"],
                "（副本）",
                "（副本 %1$d）"
            )
            .as_deref(),
            Some("周末计划（副本）（副本 2）")
        );
    }

    #[test]
    fn english_copy_title_keeps_the_leading_space_and_numbers_copies() {
        assert_eq!(
            title_of("Plan", &["Plan"], " (Copy)", " (Copy %1$d)").as_deref(),
            Some("Plan (Copy)")
        );
        assert_eq!(
            title_of("Plan", &["Plan", "Plan (Copy)"], " (Copy)", " (Copy %1$d)").as_deref(),
            Some("Plan (Copy 2)")
        );
        assert_eq!(
            title_of("Plan (Copy)", &["Plan", "Plan (Copy)"], " (Copy)", " (Copy %1$d)").as_deref(),
            Some("Plan (Copy) (Copy)")
        );
    }

    #[test]
    fn drops_trashed_and_tombstoned_rows_and_promotes_surviving_children() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            active(trashed(row("u2", "a1"))),
            active(row("a2", "u2")),
            variant(tombstone(row("tomb", "a1")), 1),
            row("u3", "tomb"),
            variant(row("a1old", "u1"), 1),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(plan["droppedMessageIds"], json!(["u2", "tomb"]));
        let order: Vec<&str> = plan["messages"]
            .as_array()
            .unwrap()
            .iter()
            .map(|m| m["sourceId"].as_str().unwrap())
            .collect();
        assert_eq!(order, vec!["u1", "a1", "a2", "u3", "a1old"]);

        assert_eq!(message(&plan, "u1")["parentId"], json!(""));
        assert_eq!(message(&plan, "a1")["parentId"], message(&plan, "u1")["id"]);
        assert_eq!(message(&plan, "a2")["parentId"], message(&plan, "a1")["id"]);
        assert_eq!(message(&plan, "u3")["parentId"], message(&plan, "a1")["id"]);
        assert_eq!(message(&plan, "a1old")["parentId"], message(&plan, "u1")["id"]);
        assert_eq!(message(&plan, "a2")["variantIndex"], json!(0));
        assert_eq!(message(&plan, "u3")["variantIndex"], json!(1));
        assert_eq!(message(&plan, "a1")["active"], json!(true));
        assert_eq!(message(&plan, "a1old")["active"], json!(false));
        assert_eq!(message(&plan, "a2")["active"], json!(true));
        assert_eq!(message(&plan, "u3")["active"], json!(false));
        assert_eq!(active_chain(&plan), vec!["u1", "a1", "a2"]);
    }

    #[test]
    fn deleted_active_bridge_falls_back_to_the_first_visible_sibling() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            active(trashed(row("u2", "a1"))),
            variant(row("u2b", "a1"), 1),
            variant(row("a1old", "u1"), 1),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(plan["droppedMessageIds"], json!(["u2"]));
        assert_eq!(message(&plan, "u2b")["parentId"], message(&plan, "a1")["id"]);
        assert_eq!(message(&plan, "u2b")["variantIndex"], json!(0));
        assert_eq!(message(&plan, "u2b")["active"], json!(true));
        assert_eq!(message(&plan, "a1old")["active"], json!(false));
        assert_eq!(active_chain(&plan), vec!["u1", "a1", "u2b"]);
    }

    #[test]
    fn inactive_branches_keep_their_own_selected_versions() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            variant(row("a1b", "u1"), 1),
            active(row("u2", "a1b")),
            active(row("a2", "u2")),
            variant(row("a2old", "u2"), 1),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(message(&plan, "a1")["active"], json!(true));
        assert_eq!(message(&plan, "a1b")["active"], json!(false));
        assert_eq!(message(&plan, "u2")["active"], json!(true));
        assert_eq!(message(&plan, "a2")["active"], json!(true));
        assert_eq!(message(&plan, "a2old")["active"], json!(false));
        assert_eq!(active_chain(&plan), vec!["u1", "a1"]);
        assert_eq!(plan["messages"].as_array().unwrap().len(), 6);
    }

    #[test]
    fn off_path_branch_with_a_deleted_active_bridge_selects_its_first_survivor() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            variant(row("a1b", "u1"), 1),
            active(trashed(row("h1", "a1b"))),
            row("c1", "h1"),
            variant(row("k1", "a1b"), 1),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(plan["droppedMessageIds"], json!(["h1"]));
        assert_eq!(message(&plan, "c1")["parentId"], message(&plan, "a1b")["id"]);
        assert_eq!(message(&plan, "k1")["parentId"], message(&plan, "a1b")["id"]);
        assert_eq!(message(&plan, "c1")["active"], json!(true));
        assert_eq!(message(&plan, "k1")["active"], json!(false));
        assert_eq!(message(&plan, "c1")["variantIndex"], json!(0));
        assert_eq!(message(&plan, "k1")["variantIndex"], json!(1));
    }

    #[test]
    fn children_promoted_from_several_hidden_siblings_get_collision_free_variants() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            trashed(row("h1", "a1")),
            row("c1", "h1"),
            variant(trashed(row("h2", "a1")), 1),
            row("c2", "h2"),
            variant(row("k", "a1"), 2),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(plan["droppedMessageIds"], json!(["h1", "h2"]));
        let a1_id = message(&plan, "a1")["id"].clone();
        let promoted: Vec<&str> = plan["messages"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|m| m["parentId"] == a1_id)
            .map(|m| m["sourceId"].as_str().unwrap())
            .collect();
        assert_eq!(promoted, vec!["c1", "c2", "k"]);
        assert_eq!(message(&plan, "c1")["variantIndex"], json!(0));
        assert_eq!(message(&plan, "c2")["variantIndex"], json!(1));
        assert_eq!(message(&plan, "k")["variantIndex"], json!(2));
        assert_eq!(message(&plan, "k")["active"], json!(true));
        assert_eq!(message(&plan, "c1")["active"], json!(false));
        assert_eq!(message(&plan, "c2")["active"], json!(false));
        assert_eq!(active_chain(&plan), vec!["u1", "a1", "k"]);
    }

    #[test]
    fn tombstone_bridge_orphans_and_cycles_are_rewired_safely() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            variant(row("orphan", "ghost"), 5),
            row("cycleA", "cycleB"),
            row("cycleB", "cycleA"),
            variant(tombstone(row("tomb", "a1")), 1),
            active(row("u2", "tomb")),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(plan["droppedMessageIds"], json!(["tomb"]));
        assert_eq!(message(&plan, "orphan")["parentId"], json!(""));
        // The cycle is broken deterministically: first kept row on it (cycleA)
        // detaches to the root; cycleB stays under cycleA.
        assert_eq!(message(&plan, "cycleA")["parentId"], json!(""));
        assert_eq!(
            message(&plan, "cycleB")["parentId"],
            message(&plan, "cycleA")["id"]
        );
        assert_eq!(message(&plan, "u2")["parentId"], message(&plan, "a1")["id"]);
        // a1's only original child was the unselected tombstone; the promoted u2
        // takes over as active (the renderer's visible fallback would show it).
        assert_eq!(message(&plan, "u2")["active"], json!(true));
        assert_eq!(active_chain(&plan), vec!["u1", "a1", "u2"]);
    }

    #[test]
    fn version_group_keys_are_remapped_to_fresh_ids_without_dangling_references() {
        let rows = vec![
            active(row("u1", "")),
            active(group(row("a1", "u1"), "u1")),
            variant(group(row("a1b", "u1"), ""), 1),
            variant(group(row("a1c", "u1"), "opaque-key"), 2),
            variant(group(row("a1d", "u1"), "opaque-key"), 3),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(
            message(&plan, "a1")["versionGroup"],
            message(&plan, "u1")["id"]
        );
        assert_eq!(message(&plan, "a1b")["versionGroup"], json!(""));
        let fresh = message(&plan, "a1c")["versionGroup"].as_str().unwrap();
        assert!(!fresh.is_empty() && fresh != "opaque-key");
        assert_eq!(message(&plan, "a1d")["versionGroup"], json!(fresh));
        assert_eq!(message(&plan, "a1c")["versionGroup"], message(&plan, "a1d")["versionGroup"]);
    }

    #[test]
    fn version_group_pointing_at_a_dropped_message_uses_its_nearest_kept_ancestor() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            variant(trashed(row("h1", "a1")), 1),
            active(group(row("c1", "h1"), "h1")),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(message(&plan, "c1")["parentId"], message(&plan, "a1")["id"]);
        assert_eq!(
            message(&plan, "c1")["versionGroup"],
            message(&plan, "a1")["id"]
        );
        assert_ne!(message(&plan, "c1")["versionGroup"], json!("h1"));
    }

    #[test]
    fn version_group_pointing_at_a_dropped_root_gets_a_fresh_group_key() {
        let rows = vec![
            active(row("u1", "")),
            variant(trashed(row("h0", "")), 1),
            group(row("c0", "h0"), "h0"),
            variant(group(row("c0b", "h0"), "h0"), 1),
        ];
        let plan = plan_of(&request(&rows, &[]));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(message(&plan, "c0")["parentId"], json!(""));
        assert_eq!(message(&plan, "c0b")["parentId"], json!(""));
        let key = message(&plan, "c0")["versionGroup"].as_str().unwrap();
        assert!(!key.is_empty() && key != "h0");
        assert_eq!(message(&plan, "c0b")["versionGroup"], json!(key));
    }

    fn valid_compaction(plan: &Value, compaction: &Value, through_key: &Value) -> bool {
        let rows: Vec<Value> = active_chain(plan)
            .iter()
            .map(|source| {
                json!({
                    "id": message(plan, source)["id"],
                    "isUser": true, "isAssistant": false, "streaming": false,
                    "contentBlank": false, "hasAttachments": false, "deletedNavigation": false
                })
            })
            .collect();
        let request = json!({
            "op": "validCompaction",
            "rows": rows,
            "compaction": {
                "id": compaction["id"], "throughMessageId": through_key,
                "summaryBlank": false, "updatedAt": 20
            }
        });
        let output = crate::request_ordering::plan(&request.to_string()).expect("ordering plan");
        serde_json::from_str::<Value>(&output).unwrap()["valid"] == json!(true)
    }

    #[test]
    fn compactions_follow_kept_messages_and_drop_excluded_boundaries() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            active(row("u2", "a1")),
            active(row("a2", "u2")),
            variant(trashed(row("aOld", "u2")), 1),
        ];
        let compactions = vec![
            compaction("cmp1", "a2"),
            compaction("cmp2", "u2"),
            compaction("cmp-trash", "aOld"),
            compaction("cmp-missing", "ghost"),
        ];
        let plan = plan_of(&request(&rows, &compactions));
        assert_structurally_sound(&plan, &rows);

        let copied = plan["compactions"].as_array().unwrap();
        assert_eq!(copied.len(), 2);
        assert_eq!(copied[0]["id"], json!("c1"));
        assert_eq!(copied[0]["sourceId"], json!("cmp1"));
        assert_eq!(copied[0]["throughMessageId"], message(&plan, "a2")["id"]);
        assert_eq!(copied[1]["id"], json!("c2"));
        assert_eq!(copied[1]["throughMessageId"], message(&plan, "u2")["id"]);
        assert_eq!(
            plan["droppedCompactionIds"],
            json!(["cmp-trash", "cmp-missing"])
        );

        // No summary points at an old or missing message id.
        let new_ids: HashSet<&str> = plan["messages"]
            .as_array()
            .unwrap()
            .iter()
            .map(|m| m["id"].as_str().unwrap())
            .collect();
        let old_ids: HashSet<&str> = rows.iter().map(|r| r["id"].as_str().unwrap()).collect();
        for entry in copied {
            let through = entry["throughMessageId"].as_str().unwrap();
            assert!(new_ids.contains(through), "dangling throughMessageId {through}");
            assert!(!old_ids.contains(through), "old id leaked into throughMessageId");
        }

        // The real request-assembly rule accepts the remapped boundary and
        // rejects the old one on the copy's active path.
        assert_eq!(active_chain(&plan), vec!["u1", "a1", "u2", "a2"]);
        assert!(valid_compaction(&plan, &copied[0], &copied[0]["throughMessageId"]));
        assert!(valid_compaction(&plan, &copied[1], &copied[1]["throughMessageId"]));
        assert!(!valid_compaction(&plan, &copied[0], &json!("a2")));
        // Excluded summaries do not appear under any form.
        assert!(copied
            .iter()
            .all(|entry| entry["sourceId"] != json!("cmp-trash")
                && entry["sourceId"] != json!("cmp-missing")));
    }

    #[test]
    fn compaction_on_an_inactive_branch_is_copied_but_not_selected() {
        let rows = vec![
            active(row("u1", "")),
            active(row("a1", "u1")),
            variant(row("a1b", "u1"), 1),
        ];
        let compactions = vec![compaction("cmp-branch", "a1b")];
        let plan = plan_of(&request(&rows, &compactions));
        assert_structurally_sound(&plan, &rows);

        let copied = &plan["compactions"][0];
        assert_eq!(copied["throughMessageId"], message(&plan, "a1b")["id"]);
        assert_eq!(message(&plan, "a1b")["active"], json!(false));
        assert!(!valid_compaction(&plan, copied, &copied["throughMessageId"]));
    }

    #[test]
    fn all_trashed_conversation_copies_as_an_empty_conversation() {
        let rows = vec![
            active(trashed(row("u1", ""))),
            trashed(row("a1", "u1")),
            tombstone(row("tomb", "u1")),
        ];
        let compactions = vec![compaction("cmp1", "a1")];
        let plan = plan_of(&request(&rows, &compactions));
        assert_structurally_sound(&plan, &rows);

        assert_eq!(plan["messages"], json!([]));
        assert_eq!(plan["compactions"], json!([]));
        assert_eq!(plan["droppedMessageIds"], json!(["u1", "a1", "tomb"]));
        assert_eq!(plan["droppedCompactionIds"], json!(["cmp1"]));
        assert_eq!(plan["title"], json!("原标题（副本）"));
    }

    #[test]
    fn malformed_requests_and_exhausted_or_colliding_pools_return_none() {
        assert!(plan("not json").is_none());

        let rows = vec![active(row("u1", "")), active(row("a1", "u1"))];
        let mut short = request(&rows, &[]);
        short["newMessageIds"] = json!(["n1"]);
        assert!(plan(&short.to_string()).is_none());

        let mut duplicate_new = request(&rows, &[]);
        duplicate_new["newMessageIds"] = json!(["same", "same"]);
        assert!(plan(&duplicate_new.to_string()).is_none());

        let mut collides_with_source = request(&rows, &[]);
        collides_with_source["newMessageIds"] = json!(["n1", "u1"]);
        assert!(plan(&collides_with_source.to_string()).is_none());

        let mut duplicate_row = request(&[active(row("u1", "")), active(row("u1", "u1"))], &[]);
        duplicate_row["newMessageIds"] = json!(["n1", "n2"]);
        assert!(plan(&duplicate_row.to_string()).is_none());

        let mut empty_row_id = request(&[active(row("", ""))], &[]);
        empty_row_id["newMessageIds"] = json!(["n1"]);
        assert!(plan(&empty_row_id.to_string()).is_none());

        // versionGroup remap needs a fresh group key; an empty pool fails closed.
        let mut no_group_keys = request(
            &[active(row("u1", "")), active(group(row("a1", "u1"), "opaque"))],
            &[],
        );
        no_group_keys["newGroupKeys"] = json!([]);
        assert!(plan(&no_group_keys.to_string()).is_none());
    }
}
