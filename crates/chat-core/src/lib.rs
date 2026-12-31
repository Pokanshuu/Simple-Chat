//! Pure domain model for the Rust Simple Chat application.
//! UI, Android, network and storage layers depend on these types, but this crate
//! has no platform dependency.

use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

pub mod error_rules;
pub mod model_catalog;
pub mod model_registry;
pub mod pricing;
pub mod reply_accumulator;
pub mod request_budget;
pub mod share_export;

/// Sentinel `parent_id` used by root messages. Matches Kotlin's
/// `MessageEntity.ROOT_PARENT` (an empty string, not a non-empty placeholder).
pub const ROOT_PARENT: &str = "";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Role {
    System,
    User,
    Assistant,
    Tool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum MessageStatus {
    #[default]
    Complete,
    Streaming,
    Stopped,
    Error,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Attachment {
    pub id: String,
    pub name: String,
    pub mime_type: String,
    pub local_path: Option<String>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub byte_count: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Message {
    pub id: String,
    pub conversation_id: String,
    pub parent_id: String,
    pub role: Role,
    pub content: String,
    #[serde(default)]
    pub reasoning: String,
    #[serde(default)]
    pub status: MessageStatus,
    #[serde(default = "default_true")]
    pub active: bool,
    #[serde(default = "default_true")]
    pub visible: bool,
    #[serde(default)]
    pub trashed_at: Option<i64>,
    #[serde(default)]
    pub variant_index: i32,
    #[serde(default)]
    pub version_group: Option<String>,
    #[serde(default)]
    pub created_at: i64,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub attachments: Vec<Attachment>,
    #[serde(default)]
    pub citations: Vec<Citation>,
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Citation {
    pub url: String,
    pub title: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Conversation {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub preset_id: Option<String>,
    #[serde(default)]
    pub created_at: i64,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub pinned: bool,
    #[serde(default)]
    pub archived: bool,
    #[serde(default)]
    pub wallpaper: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Preset {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub system_prompt: String,
    #[serde(default)]
    pub model: Option<String>,
    #[serde(default)]
    pub temperature: Option<f32>,
    #[serde(default)]
    pub top_p: Option<f32>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MessageLight {
    pub id: String,
    pub parent_id: String,
    pub role: Role,
    pub active: bool,
    pub visible: bool,
    pub trashed_at: Option<i64>,
    pub variant_index: i32,
    pub version_group: Option<String>,
}

impl From<&Message> for MessageLight {
    fn from(m: &Message) -> Self {
        Self {
            id: m.id.clone(),
            parent_id: m.parent_id.clone(),
            role: m.role,
            active: m.active,
            visible: m.visible,
            trashed_at: m.trashed_at,
            variant_index: m.variant_index,
            version_group: m.version_group.clone(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MessageDeletionScope {
    CurrentKeepBranches,
    AllVersions,
    CurrentAndDescendants,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeletionPlan {
    pub deleted_ids: HashSet<String>,
    pub promoted: Vec<MessageLight>,
    pub activate_existing: HashSet<String>,
    pub clear_active_children: HashSet<String>,
    pub replacement_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ForkLink {
    pub id: String,
    pub parent_id: String,
}

pub mod message_tree {
    use super::*;

    pub fn ancestry(all: &[MessageLight], target_id: &str) -> Vec<MessageLight> {
        let by_id: HashMap<_, _> = all.iter().map(|m| (m.id.as_str(), m)).collect();
        let mut path = Vec::new();
        let mut seen = HashSet::new();
        let mut id = target_id;
        while id != ROOT_PARENT {
            let Some(node) = by_id.get(id) else {
                return Vec::new();
            };
            if !seen.insert(id) {
                return Vec::new();
            }
            path.push((*node).clone());
            id = &node.parent_id;
        }
        path.reverse();
        path
    }

    pub fn active_path(all: &[MessageLight]) -> Vec<MessageLight> {
        let by_parent =
            all.iter()
                .fold(HashMap::<&str, Vec<&MessageLight>>::new(), |mut map, m| {
                    map.entry(m.parent_id.as_str()).or_default().push(m);
                    map
                });
        let mut result = Vec::new();
        let mut seen = HashSet::new();
        let mut parent = ROOT_PARENT;
        loop {
            let Some(next) = by_parent.get(parent).and_then(|xs| {
                xs.iter()
                    .filter(|m| m.active)
                    .min_by_key(|m| (m.variant_index, m.id.as_str()))
            }) else {
                break;
            };
            if !seen.insert(next.id.as_str()) {
                break;
            }
            result.push((*next).clone());
            parent = &next.id;
        }
        result
    }

    fn has_visible_descendant(by_parent: &HashMap<&str, Vec<&MessageLight>>, id: &str) -> bool {
        let mut stack: Vec<&MessageLight> = by_parent.get(id).cloned().unwrap_or_default();
        let mut seen = HashSet::new();
        while let Some(current) = stack.pop() {
            if !seen.insert(current.id.as_str()) {
                continue;
            }
            if current.visible {
                return true;
            }
            if let Some(children) = by_parent.get(current.id.as_str()) {
                stack.extend(children.iter().copied());
            }
        }
        false
    }

    pub fn active_path_for_projection(all: &[MessageLight]) -> Vec<MessageLight> {
        let by_parent =
            all.iter()
                .fold(HashMap::<&str, Vec<&MessageLight>>::new(), |mut map, m| {
                    map.entry(m.parent_id.as_str()).or_default().push(m);
                    map
                });
        let mut result = Vec::new();
        let mut seen = HashSet::new();
        let mut parent = ROOT_PARENT;
        loop {
            let Some(children) = by_parent.get(parent) else {
                break;
            };
            let next = children
                .iter()
                .filter(|m| m.active && m.visible)
                .min_by_key(|m| (m.variant_index, m.id.as_str()))
                .or_else(|| {
                    children
                        .iter()
                        .filter(|m| m.active && has_visible_descendant(&by_parent, m.id.as_str()))
                        .min_by_key(|m| (m.variant_index, m.id.as_str()))
                })
                .or_else(|| {
                    children
                        .iter()
                        .filter(|m| m.visible)
                        .min_by_key(|m| (m.variant_index, m.id.as_str()))
                });
            let Some(next) = next else { break };
            if !seen.insert(next.id.as_str()) {
                break;
            }
            result.push((*next).clone());
            parent = &next.id;
        }
        // Hidden nodes may remain as bridges in the middle of the path, but a
        // deleted tail must not be projected as a run of "deleted message" rows.
        if let Some(last_visible) = result.iter().rposition(|m| m.visible) {
            result.truncate(last_visible + 1);
        } else {
            result.clear();
        }
        result
    }

    pub fn sibling_counts(all: &[MessageLight]) -> HashMap<String, usize> {
        let mut result = HashMap::new();
        for m in all {
            *result.entry(m.parent_id.clone()).or_default() += 1;
        }
        result
    }

    pub fn version_ids(all: &[MessageLight], message: &MessageLight) -> HashSet<String> {
        all.iter()
            .filter(|candidate| {
                candidate.role == message.role
                    && (candidate.parent_id == message.parent_id
                        || (message
                            .version_group
                            .as_ref()
                            .is_some_and(|g| !g.is_empty())
                            && candidate.version_group == message.version_group))
            })
            .map(|m| m.id.clone())
            .collect()
    }

    pub fn descendant_ids(all: &[MessageLight], selected: &HashSet<String>) -> HashSet<String> {
        if selected.is_empty() {
            return HashSet::new();
        }
        let mut by_parent: HashMap<&str, Vec<&MessageLight>> = HashMap::new();
        for message in all {
            by_parent
                .entry(message.parent_id.as_str())
                .or_default()
                .push(message);
        }
        for children in by_parent.values_mut() {
            children.sort_by_key(|m| (m.variant_index, m.id.as_str()));
        }
        let mut out = HashSet::new();
        let mut pending: Vec<&MessageLight> =
            all.iter().filter(|m| selected.contains(&m.id)).collect();
        pending.sort_by_key(|m| (m.variant_index, m.id.as_str()));
        while let Some(node) = pending.pop() {
            if !out.insert(node.id.clone()) {
                continue;
            }
            if let Some(children) = by_parent.get(node.id.as_str()) {
                for child in children.iter().rev() {
                    pending.push(child);
                }
            }
        }
        out
    }

    pub fn deletion_ids(
        all: &[MessageLight],
        selected: &HashSet<String>,
        scope: MessageDeletionScope,
    ) -> HashSet<String> {
        match scope {
            MessageDeletionScope::CurrentKeepBranches => all
                .iter()
                .filter(|m| selected.contains(&m.id))
                .map(|m| m.id.clone())
                .collect(),
            MessageDeletionScope::AllVersions => {
                let mut out = HashSet::new();
                for message in all.iter().filter(|m| selected.contains(&m.id)) {
                    out.extend(version_ids(all, message));
                }
                out
            }
            MessageDeletionScope::CurrentAndDescendants => descendant_ids(all, selected),
        }
    }

    pub fn branch_position(all: &[MessageLight], message: &MessageLight) -> (usize, usize) {
        let mut siblings: Vec<_> = all
            .iter()
            .filter(|m| m.parent_id == message.parent_id && m.role == message.role)
            .collect();
        siblings.sort_by(|a, b| {
            a.variant_index
                .cmp(&b.variant_index)
                .then_with(|| a.id.cmp(&b.id))
        });
        let index = siblings
            .iter()
            .position(|m| m.id == message.id)
            .unwrap_or(0);
        (index + 1, siblings.len().max(1))
    }

    /// Hidden ancestors stay reachable while they lead to a visible message.
    /// `include_trash` also seeds from trashed rows (trash restore/export).
    pub fn reachable_ids(all: &[MessageLight], include_trash: bool) -> HashSet<String> {
        let by_id: HashMap<&str, &MessageLight> =
            all.iter().map(|row| (row.id.as_str(), row)).collect();
        let mut reachable = HashSet::new();
        for row in all {
            if !row.visible && !(include_trash && row.trashed_at.is_some()) {
                continue;
            }
            let mut node = Some(row);
            while let Some(current) = node {
                if !reachable.insert(current.id.clone()) {
                    break;
                }
                node = by_id.get(current.parent_id.as_str()).copied();
            }
        }
        reachable
    }

    pub fn navigable(all: &[MessageLight]) -> Vec<MessageLight> {
        let reachable = reachable_ids(all, false);
        all.iter()
            .filter(|row| reachable.contains(&row.id))
            .cloned()
            .collect()
    }

    pub fn path_to(all: &[MessageLight], message_id: &str) -> Vec<MessageLight> {
        let path = active_path(all);
        let Some(end) = path.iter().position(|row| row.id == message_id) else {
            return Vec::new();
        };
        path[..=end].to_vec()
    }

    /// Same tie-breaking as Kotlin's `maxByOrNull`: the first row with the
    /// largest `variant_index` wins.
    pub fn last_sibling(all: &[MessageLight], parent_id: &str) -> Option<MessageLight> {
        let mut best: Option<&MessageLight> = None;
        for row in all.iter().filter(|row| row.parent_id == parent_id) {
            if best.is_none_or(|current| row.variant_index > current.variant_index) {
                best = Some(row);
            }
        }
        best.cloned()
    }

    /// Forking copies only the selected path: fresh IDs, every parent points at
    /// the previous new ID, variants flatten to one active version.
    pub fn fork_links(path: &[MessageLight], new_ids: &[String]) -> Option<Vec<ForkLink>> {
        if new_ids.len() < path.len() {
            return None;
        }
        let mut links = Vec::with_capacity(path.len());
        let mut parent_id = ROOT_PARENT.to_string();
        for (index, _) in path.iter().enumerate() {
            let id = new_ids[index].clone();
            links.push(ForkLink {
                id: id.clone(),
                parent_id: parent_id.clone(),
            });
            parent_id = id;
        }
        Some(links)
    }

    fn version_group_key(message: &MessageLight) -> String {
        message
            .version_group
            .clone()
            .unwrap_or_else(|| message.parent_id.clone())
    }

    /// Legacy delete-and-splice plan, ported from Kotlin `MessageTree.deletionPlan`
    /// (pinned by `MessageTreeTest`; production delete uses `deletion_ids`).
    pub fn deletion_plan(
        all: &[MessageLight],
        selected: &HashSet<String>,
        all_versions: bool,
    ) -> DeletionPlan {
        let selected_nodes: Vec<&MessageLight> =
            all.iter().filter(|row| selected.contains(&row.id)).collect();
        let deleted_ids: HashSet<String> = if all_versions {
            let groups: HashSet<String> = selected_nodes
                .iter()
                .map(|row| version_group_key(row))
                .collect();
            all.iter()
                .filter(|row| groups.contains(&version_group_key(row)))
                .map(|row| row.id.clone())
                .collect()
        } else {
            selected_nodes.iter().map(|row| row.id.clone()).collect()
        };

        let mut sorted: Vec<&MessageLight> = all.iter().collect();
        sorted.sort_by_key(|row| row.variant_index);
        let mut children_by_parent: HashMap<&str, Vec<&MessageLight>> = HashMap::new();
        for row in sorted {
            children_by_parent
                .entry(row.parent_id.as_str())
                .or_default()
                .push(row);
        }

        let deleted_version = if selected_nodes.len() == 1 && !all_versions && selected_nodes[0].active
        {
            Some(selected_nodes[0])
        } else {
            None
        };
        let replacement = deleted_version.and_then(|target| {
            let children = children_by_parent
                .get(target.parent_id.as_str())
                .map(|rows| rows.as_slice())
                .unwrap_or(&[]);
            let target_group = version_group_key(target);
            let versions: Vec<&MessageLight> = children
                .iter()
                .copied()
                .filter(|row| {
                    !deleted_ids.contains(&row.id) && version_group_key(row) == target_group
                })
                .collect();
            versions
                .iter()
                .rev()
                .find(|row| row.variant_index < target.variant_index)
                .copied()
                .or_else(|| versions.first().copied())
        });

        let mut boundary: Vec<(String, Vec<(MessageLight, bool)>)> = Vec::new();
        let mut active_parents: HashSet<String> = HashSet::new();
        let mut visited: HashSet<String> = HashSet::new();
        let mut roots: Vec<&MessageLight> = all
            .iter()
            .filter(|row| deleted_ids.contains(&row.id) && !deleted_ids.contains(&row.parent_id))
            .collect();
        roots.sort_by_key(|row| row.variant_index);

        for root in roots.iter().copied() {
            if root.active {
                active_parents.insert(root.parent_id.clone());
            }
            let destination = replacement
                .map(|row| row.id.clone())
                .unwrap_or_else(|| root.parent_id.clone());
            let mut pending: Vec<(MessageLight, bool)> = vec![((*root).clone(), root.active)];
            while let Some((node, on_path)) = pending.pop() {
                if !visited.insert(node.id.clone()) {
                    continue;
                }
                if !deleted_ids.contains(&node.id) {
                    if let Some((_, entries)) =
                        boundary.iter_mut().find(|(parent, _)| parent == &destination)
                    {
                        entries.push((node, on_path));
                    } else {
                        boundary.push((destination.clone(), vec![(node, on_path)]));
                    }
                    continue;
                }
                if let Some(children) = children_by_parent.get(node.id.as_str()) {
                    for child in children.iter().rev() {
                        pending.push(((*child).clone(), on_path && child.active));
                    }
                }
            }
        }

        let mut parent_order: Vec<String> = roots
            .iter()
            .map(|row| row.parent_id.clone())
            .chain(boundary.iter().map(|(parent, _)| parent.clone()))
            .collect();
        let mut seen_parents = HashSet::new();
        parent_order.retain(|parent| seen_parents.insert(parent.clone()));

        // `roots` was consumed above; gather the root parents again from `all`.
        let mut promoted = Vec::new();
        let mut activate_existing: HashSet<String> = replacement
            .map(|row| row.id.clone())
            .into_iter()
            .collect();
        let mut clear_active_children = HashSet::new();
        for parent_id in parent_order {
            let candidates: &[(MessageLight, bool)] = boundary
                .iter()
                .find(|(parent, _)| parent == &parent_id)
                .map(|(_, entries)| entries.as_slice())
                .unwrap_or(&[]);
            let children: &[&MessageLight] = children_by_parent
                .get(parent_id.as_str())
                .map(|rows| rows.as_slice())
                .unwrap_or(&[]);
            let surviving_sibling = children
                .iter()
                .rev()
                .find(|row| !deleted_ids.contains(&row.id))
                .copied();
            let first_index = surviving_sibling
                .map(|row| row.variant_index)
                .unwrap_or(-1)
                + 1;
            let mut active_candidate = candidates
                .iter()
                .find(|(_, on_path)| *on_path)
                .map(|(row, _)| row.id.clone());
            if active_parents.contains(&parent_id)
                && active_candidate.is_none()
                && replacement.is_none()
            {
                if let Some(sibling) = surviving_sibling {
                    activate_existing.insert(sibling.id.clone());
                } else {
                    active_candidate = candidates
                        .iter()
                        .find(|(row, _)| row.active)
                        .or_else(|| candidates.first())
                        .map(|(row, _)| row.id.clone());
                }
            }
            if replacement.is_some_and(|row| row.id == parent_id)
                && active_candidate.is_some()
            {
                clear_active_children.insert(parent_id.clone());
            }
            for (index, (message, _)) in candidates.iter().enumerate() {
                let mut promoted_message = message.clone();
                promoted_message.parent_id = parent_id.clone();
                promoted_message.variant_index = first_index + index as i32;
                promoted_message.active =
                    active_candidate.as_deref() == Some(message.id.as_str());
                promoted_message.version_group = message
                    .version_group
                    .clone()
                    .or_else(|| Some(message.parent_id.clone()));
                promoted.push(promoted_message);
            }
        }
        DeletionPlan {
            deleted_ids,
            promoted,
            activate_existing,
            clear_active_children,
            replacement_id: replacement.map(|row| row.id.clone()),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct BackupFile {
    pub format: String,
    pub version: u32,
    pub exported_at: i64,
    #[serde(default)]
    pub conversations: Vec<BackupConversation>,
    #[serde(default)]
    pub presets: Vec<Preset>,
    #[serde(default)]
    pub favorite_folders: Vec<FavoriteFolder>,
    #[serde(default)]
    pub favorites: Vec<Favorite>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct BackupConversation {
    pub conversation: Conversation,
    #[serde(default)]
    pub messages: Vec<Message>,
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FavoriteFolder {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub created_at: i64,
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Favorite {
    pub id: String,
    pub message_id: String,
    #[serde(default)]
    pub folder_id: Option<String>,
    #[serde(default)]
    pub note: String,
    #[serde(default)]
    pub created_at: i64,
}

impl BackupFile {
    pub const FORMAT: &'static str = "simplechat-backup";
    pub const VERSION: u32 = 2;
    pub fn new(exported_at: i64) -> Self {
        Self {
            format: Self::FORMAT.into(),
            version: Self::VERSION,
            exported_at,
            conversations: Vec::new(),
            presets: Vec::new(),
            favorite_folders: Vec::new(),
            favorites: Vec::new(),
        }
    }
}

/// Twelfths-of-a-token weight, matching Kotlin's `TokenEstimate.weight`.
///
/// Kotlin iterates `String` as UTF-16 `Char` code units and indexes by
/// `String.length`, so non-BMP characters contribute two non-CJK units.
pub fn token_weight(text: &str) -> i64 {
    token_weight_utf16(text.encode_utf16())
}

pub fn token_weight_utf16(units: impl IntoIterator<Item = u16>) -> i64 {
    let mut cjk: i64 = 0;
    let mut length: i64 = 0;
    for unit in units {
        length += 1;
        if matches!(unit, 0x3400..=0x4DBF | 0x4E00..=0x9FFF | 0x3040..=0x30FF | 0xAC00..=0xD7AF) {
            cjk += 1;
        }
    }
    8 * cjk + 3 * (length - cjk)
}

/// Matches Kotlin's `TokenEstimate.fromWeight`: `Math.round(weight / 12.0)`
/// coerced to at least one token for any non-empty text.
fn tokens_from_weight(weight: i64) -> usize {
    if weight <= 0 {
        0
    } else {
        ((weight + 6) / 12).max(1) as usize
    }
}

pub fn estimate_tokens(text: &str) -> usize {
    tokens_from_weight(token_weight(text))
}

/// Sums raw weights first and rounds once, matching Kotlin `TokenEstimate.ofAll`.
pub fn estimate_tokens_all<'a>(texts: impl IntoIterator<Item = &'a str>) -> usize {
    tokens_from_weight(texts.into_iter().map(token_weight).sum())
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ContextBudget {
    pub estimated_tokens: usize,
    pub max_tokens: usize,
    pub reserve_output: usize,
}
impl ContextBudget {
    pub fn available(&self) -> usize {
        self.max_tokens
            .saturating_sub(self.reserve_output)
            .saturating_sub(self.estimated_tokens)
    }
    pub fn over_budget(&self) -> bool {
        self.available() == 0 && self.estimated_tokens + self.reserve_output > self.max_tokens
    }
}

#[cfg(test)]
mod tests;
