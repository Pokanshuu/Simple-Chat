//! DeepSeek conversation tree planning (P0-3).
//!
//! Faithful port of the old `DeepSeekHistoryPlan.kt` rules:
//! - repair dangling parents and cycles (breaking only the edge that prevents
//!   reaching a root, preserving orphaned/cyclic branches);
//! - keep the whole tree (not only the current branch), BFS parent-before-child
//!   order with siblings sorted by numeric id;
//! - same-parent siblings get `variantIndex` in ascending id order; the active
//!   version is the sibling on the `current_message_id` chain, else the largest
//!   sibling id;
//! - title = header title if non-blank, else first USER request head on the
//!   current branch (trimmed, 24 UTF-16 units, at most 32 captured heads),
//!   else the host's localized fallback title;
//! - `inserted_at` / `updated_at` parse seconds or RFC 3339; `pinnedAt` is
//!   `updatedAt` when pinned, else null.

use std::collections::{BTreeSet, HashMap, HashSet};

use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::{FALLBACK_TITLE_CHARS, ID_PREFIX, TITLE_CANDIDATE_BUDGET};

#[derive(Debug, Clone, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct LightMessage {
    pub id: i64,
    #[serde(default)]
    pub parent_id: Option<i64>,
    #[serde(default)]
    pub role: Option<String>,
    #[serde(default)]
    pub request_head: Option<String>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ScanOutput {
    header: Value,
    messages: Vec<LightMessage>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ConversationHeader {
    pub id: String,
    pub title: String,
    pub mode: String,
    pub provider: String,
    pub model: String,
    pub pinned: bool,
    pub pinned_at: Option<i64>,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct KeptMessage {
    pub id: i64,
    pub parent_id: Option<i64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct VariantIndexEntry {
    pub id: i64,
    pub variant_index: usize,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct PlanOutput {
    pub session_id: String,
    pub header: ConversationHeader,
    pub kept: Vec<KeptMessage>,
    pub variant_index: Vec<VariantIndexEntry>,
    pub active: Vec<i64>,
    pub created_at: i64,
    pub repairs: usize,
}

/// Scalar → string matching Kotlin `JsonPrimitive.contentOrNull`: strings keep
/// their value, numbers keep their textual form, booleans become `true`/`false`
/// and `null`/objects/arrays are `None`.
pub(crate) fn scalar_string(value: &Value) -> Option<String> {
    match value {
        Value::String(text) => Some(text.clone()),
        Value::Number(number) => Some(number.to_string()),
        Value::Bool(flag) => Some(if *flag { "true" } else { "false" }.to_string()),
        _ => None,
    }
}

/// `deepSeekParseIso`: numeric seconds (fractional allowed, positive, up to the
/// year-9999 epoch guard) first, then RFC 3339. Invalid → `None`.
pub(crate) fn parse_iso(text: Option<&str>) -> Option<i64> {
    let raw = text?;
    let trimmed = raw.trim();
    if let Ok(seconds) = trimmed.parse::<f64>() {
        if seconds.is_finite() && seconds > 0.0 && seconds <= 253_402_300_799.0 {
            return Some((seconds * 1000.0) as i64);
        }
    }
    chrono::DateTime::parse_from_rfc3339(trimmed)
        .ok()
        .map(|date| date.timestamp_millis())
}

/// Header field scalar as Kotlin `head.str(key)` would see it.
fn header_string(header: &Value, key: &str) -> Option<String> {
    header.get(key).and_then(scalar_string)
}

/// `deepSeekBranchOf`: walk `current_message_id` up through raw parent edges,
/// falling back to the largest id when current is missing/unknown. Cycles are
/// guarded; the returned chain is root → current.
pub(crate) fn branch_of_messages(
    messages: &[LightMessage],
    current_id: Option<i64>,
) -> Vec<i64> {
    if messages.is_empty() {
        return Vec::new();
    }
    let mut by_number: HashMap<i64, Option<i64>> = HashMap::new();
    for message in messages {
        by_number.insert(message.id, message.parent_id);
    }
    let start = current_id
        .filter(|id| by_number.contains_key(id))
        .or_else(|| by_number.keys().copied().max());
    let mut cursor = start;
    let mut chain = Vec::new();
    let mut guard = HashSet::new();
    while let Some(id) = cursor {
        let Some(parent) = by_number.get(&id) else {
            break;
        };
        if !guard.insert(id) {
            break;
        }
        chain.push(id);
        cursor = *parent;
    }
    chain.reverse();
    chain
}

/// `deepseekBranchOf` wire form for tests / cross-platform use.
/// Request: `{messages:[{id,parentId}], currentId}` → `[ids...]` (JSON array).
pub fn branch_of_json(request_json: &str) -> Option<String> {
    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct Request {
        #[serde(default)]
        messages: Vec<LightMessage>,
        #[serde(default)]
        current_id: Option<i64>,
    }
    let value: Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    let request: Request = serde_json::from_value(value).ok()?;
    serde_json::to_string(&branch_of_messages(&request.messages, request.current_id)).ok()
}

/// Assemble the plan from a scan JSON produced by [`super::scan::SessionScanner`]
/// (or an equivalent handcrafted fixture). Returns `None` for malformed input,
/// duplicate message ids, or an unreachable tree.
pub fn plan_session_json(
    scan_json: &str,
    session_id: &str,
    fallback_title: &str,
    now: i64,
) -> Option<String> {
    let value: Value = serde_json::from_str(scan_json).ok()?;
    if !value.is_object() {
        return None;
    }
    let scan: ScanOutput = serde_json::from_value(value).ok()?;
    let plan = build_plan(&scan, session_id, fallback_title, now)?;
    serde_json::to_string(&plan).ok()
}

fn build_plan(
    scan: &ScanOutput,
    session_id: &str,
    fallback_title: &str,
    now: i64,
) -> Option<PlanOutput> {
    let head = &scan.header;
    let mut by_number: HashMap<i64, LightMessage> = HashMap::new();
    for message in &scan.messages {
        if by_number.insert(message.id, message.clone()).is_some() {
            return None;
        }
    }
    let input_order: Vec<i64> = scan.messages.iter().map(|message| message.id).collect();

    let mut repairs = 0usize;
    let mut parents: HashMap<i64, Option<i64>> = HashMap::new();
    for id in &input_order {
        let message = &by_number[id];
        let parent = message.parent_id.filter(|parent| by_number.contains_key(parent));
        if message.parent_id.is_some() && parent.is_none() {
            repairs += 1;
        }
        parents.insert(*id, parent);
    }

    // Break only the edge that prevents reaching a root. `input_order` mirrors
    // Kotlin LinkedHashMap iteration order.
    let mut resolved: HashSet<i64> = HashSet::new();
    for id in &input_order {
        if resolved.contains(id) {
            continue;
        }
        let mut chain: Vec<i64> = Vec::new();
        let mut chain_set: HashSet<i64> = HashSet::new();
        let mut cursor = Some(*id);
        while let Some(current) = cursor {
            if resolved.contains(&current) {
                break;
            }
            if !chain_set.insert(current) {
                parents.insert(current, None);
                repairs += 1;
                break;
            }
            chain.push(current);
            cursor = parents.get(&current).copied().flatten();
        }
        resolved.extend(chain);
    }

    let mut children_of: HashMap<Option<i64>, Vec<i64>> = HashMap::new();
    for id in &input_order {
        children_of
            .entry(parents[id])
            .or_default()
            .push(*id);
    }
    for siblings in children_of.values_mut() {
        siblings.sort_unstable();
    }

    // Whole-tree BFS; parent before child, siblings ascending.
    let mut ordered: Vec<i64> = Vec::with_capacity(by_number.len());
    let mut visited: HashSet<i64> = HashSet::new();
    let mut queue: std::collections::VecDeque<i64> = std::collections::VecDeque::new();
    if let Some(roots) = children_of.get(&None) {
        queue.extend(roots.iter().copied());
    }
    while let Some(id) = queue.pop_front() {
        if !visited.insert(id) {
            continue;
        }
        ordered.push(id);
        if let Some(children) = children_of.get(&Some(id)) {
            queue.extend(children.iter().copied());
        }
    }
    if ordered.len() != by_number.len() {
        return None;
    }

    let current_id = header_string(head, "current_message_id").and_then(|text| text.parse::<i64>().ok());
    let branch_ids: HashSet<i64> = branch_of_messages(&scan.messages, current_id)
        .into_iter()
        .collect();

    let mut variant_index: HashMap<i64, usize> = HashMap::new();
    let mut selected: BTreeSet<i64> = BTreeSet::new();
    for siblings in children_of.values() {
        for (index, id) in siblings.iter().enumerate() {
            variant_index.insert(*id, index);
        }
        let selected_id = siblings
            .iter()
            .copied()
            .find(|id| branch_ids.contains(id))
            .unwrap_or(*siblings.last()?);
        selected.insert(selected_id);
    }

    let title = header_string(head, "title")
        .filter(|title| !title.trim().is_empty())
        .or_else(|| {
            let mut budget = TITLE_CANDIDATE_BUDGET;
            for message in &scan.messages {
                let Some(head_text) = message.request_head.as_deref() else {
                    continue;
                };
                if head_text.trim().is_empty() {
                    continue;
                }
                if budget == 0 {
                    break;
                }
                budget -= 1;
                if message.role.as_deref() == Some("USER") && branch_ids.contains(&message.id) {
                    let candidate: String = head_text
                        .trim()
                        .chars()
                        .scan(0usize, |used, ch| {
                            let units = ch.len_utf16();
                            if *used + units > FALLBACK_TITLE_CHARS {
                                None
                            } else {
                                *used += units;
                                Some(ch)
                            }
                        })
                        .collect();
                    if !candidate.trim().is_empty() {
                        return Some(candidate);
                    }
                }
            }
            None
        })
        .unwrap_or_else(|| fallback_title.to_string());

    let inserted_at = parse_iso(header_string(head, "inserted_at").as_deref()).unwrap_or(now);
    let updated_at =
        parse_iso(header_string(head, "updated_at").as_deref()).unwrap_or(inserted_at);
    let pinned = header_string(head, "pinned").as_deref() == Some("true");

    let header = ConversationHeader {
        id: format!("{ID_PREFIX}{session_id}"),
        title,
        mode: "CREATIVE".to_string(),
        provider: "DEEPSEEK".to_string(),
        model: String::new(),
        pinned,
        pinned_at: pinned.then_some(updated_at),
        created_at: inserted_at,
        updated_at,
    };

    let kept: Vec<KeptMessage> = ordered
        .iter()
        .map(|id| KeptMessage {
            id: *id,
            parent_id: parents[id],
        })
        .collect();
    let mut variant_entries: Vec<VariantIndexEntry> = variant_index
        .into_iter()
        .map(|(id, variant_index)| VariantIndexEntry { id, variant_index })
        .collect();
    variant_entries.sort_unstable_by_key(|entry| entry.id);

    Some(PlanOutput {
        session_id: session_id.to_string(),
        header,
        kept,
        variant_index: variant_entries,
        active: selected.into_iter().collect(),
        created_at: inserted_at,
        repairs,
    })
}

/// Messages for the synthetic share header. Share preview only needs the light
/// messages; title override is the resolved share title and the timestamp is
/// the host's clock (share payloads carry no session timestamps).
pub(crate) fn plan_from_share(
    messages: &[LightMessage],
    share_id: &str,
    title: &str,
    fallback_title: &str,
    now: i64,
) -> Option<PlanOutput> {
    let scan = ScanOutput {
        header: serde_json::json!({ "title": title }),
        messages: messages.to_vec(),
    };
    build_plan(
        &scan,
        &format!("share-{share_id}"),
        fallback_title,
        now,
    )
}
