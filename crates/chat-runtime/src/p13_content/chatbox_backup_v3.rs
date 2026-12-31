//! Chatbox V3 backup pure parsing rules.
//!
//! V3 (`formatVersion: 3`, `layout: "rows"`) stores one conversation per JSONL
//! file: session header, thread rows and message rows. The host (Kotlin/Swift)
//! owns the ZIP/file IO, JSONL line reading, image bytes, localized fallback
//! names and persistence; Rust owns the record → import-plan mapping so Android
//! and iOS share one implementation.
//!
//! Output contracts:
//! - [`index_resources`]: `resourceId -> { path, mime }` JSON object.
//! - [`parse_session`]: a plan JSON understood by the host's backup model
//!   (`id`, `title`, `provider`, `model`, `systemPrompt`, `starred`, `createdAt`,
//!   `updatedAt`, `messages` with `parentId`/`variantIndex`/`active`/`imageKeys`).
//! - [`parse_copilots`]: the same preset JSON rows as V2's `parse_copilots`.

use serde::Serialize;
use serde_json::{json, Map, Value};
use std::collections::{HashMap, HashSet};

use super::chatbox_backup;

const IMAGE_EXTENSIONS: &[&str] = &[
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".heic", ".heif", ".avif", ".svg",
];

fn primitive_string(value: Option<&Value>) -> Option<String> {
    match value? {
        Value::String(text) => Some(text.clone()),
        Value::Number(number) => Some(number.to_string()),
        Value::Bool(flag) => Some(flag.to_string()),
        _ => None,
    }
}

fn clean_string(value: Option<&Value>) -> Option<String> {
    primitive_string(value)
        .map(|text| text.trim().to_string())
        .filter(|text| !text.is_empty())
}

fn is_blank(text: &str) -> bool {
    !text.chars().any(|ch| !ch.is_whitespace())
}

fn long_of(value: Option<&Value>) -> Option<i64> {
    match value? {
        Value::Number(number) => number
            .as_i64()
            .or_else(|| number.as_u64().and_then(|value| i64::try_from(value).ok())),
        Value::String(text) => text.trim().parse::<i64>().ok(),
        _ => None,
    }
}

fn int_of(value: Option<&Value>) -> Option<i32> {
    match value? {
        Value::Number(number) => number
            .as_i64()
            .and_then(|value| i32::try_from(value).ok()),
        Value::String(text) => text.trim().parse::<i32>().ok(),
        _ => None,
    }
}

fn content_parts<'a>(message: &'a Map<String, Value>) -> Vec<&'a Map<String, Value>> {
    match message.get("contentParts") {
        Some(Value::Array(items)) => items.iter().filter_map(Value::as_object).collect(),
        _ => Vec::new(),
    }
}

fn text_of(message: &Map<String, Value>) -> String {
    if let Some(content) = primitive_string(message.get("content")) {
        if !is_blank(&content) {
            return content;
        }
    }
    content_parts(message)
        .into_iter()
        .filter(|part| primitive_string(part.get("type")).as_deref() == Some("text"))
        .filter_map(|part| primitive_string(part.get("text")))
        .collect::<Vec<_>>()
        .join("\n\n")
        .trim()
        .to_string()
}

fn reasoning_of(message: &Map<String, Value>) -> Option<String> {
    let merged = content_parts(message)
        .into_iter()
        .filter(|part| primitive_string(part.get("type")).as_deref() == Some("reasoning"))
        .filter_map(|part| primitive_string(part.get("text")))
        .collect::<Vec<_>>()
        .join("\n\n")
        .trim()
        .to_string();
    if !merged.is_empty() {
        return Some(merged);
    }
    clean_string(message.get("reasoningContent"))
}

fn is_image_file(file: &Map<String, Value>, resource_mime: Option<&str>) -> bool {
    let mut declared: Vec<String> = [file.get("fileType"), file.get("parserType")]
        .into_iter()
        .filter_map(|value| primitive_string(value))
        .map(|text| text.trim().to_lowercase())
        .collect();
    if let Some(mime) = resource_mime {
        declared.push(mime.trim().to_lowercase());
    }
    if declared
        .iter()
        .any(|kind| kind == "image" || kind.starts_with("image/"))
    {
        return true;
    }
    let name = clean_string(file.get("name"))
        .unwrap_or_default()
        .to_lowercase();
    IMAGE_EXTENSIONS
        .iter()
        .any(|extension| name.ends_with(extension))
}

fn image_keys_of(
    message: &Map<String, Value>,
    resource_mimes: &HashMap<String, String>,
) -> Vec<String> {
    let mut keys: Vec<String> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for part in content_parts(message) {
        if primitive_string(part.get("type")).as_deref() != Some("image") {
            continue;
        }
        if let Some(key) = clean_string(part.get("storageKey")) {
            if seen.insert(key.clone()) {
                keys.push(key);
            }
        }
    }
    let files = match message.get("files") {
        Some(Value::Array(items)) => items.iter().filter_map(Value::as_object).collect::<Vec<_>>(),
        _ => Vec::new(),
    };
    for file in files {
        let Some(key) = clean_string(file.get("storageKey")) else {
            continue;
        };
        let mime = resource_mimes.get(&key).map(String::as_str);
        if is_image_file(file, mime) && seen.insert(key.clone()) {
            keys.push(key);
        }
    }
    keys
}

/// Build the `resourceId -> { path, mime }` index from `resources.jsonl`.
/// Malformed lines and non-resource rows are skipped; duplicate keys keep the
/// first declaration. Invalid/empty input yields `{}`.
pub fn index_resources(resources_jsonl: &str) -> String {
    let mut index = Map::new();
    for line in resources_jsonl.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let Ok(Value::Object(record)) = serde_json::from_str::<Value>(trimmed) else {
            continue;
        };
        if primitive_string(record.get("type")).as_deref() != Some("resource") {
            continue;
        }
        let Some(id) = clean_string(record.get("resourceId")) else {
            continue;
        };
        let Some(path) = clean_string(record.get("path")) else {
            continue;
        };
        let mime = clean_string(record.get("mimeType")).unwrap_or_default();
        if !index.contains_key(&id) {
            index.insert(id, json!({ "path": path, "mime": mime }));
        }
    }
    serde_json::to_string(&Value::Object(index)).unwrap_or_else(|_| "{}".to_string())
}

fn resource_mimes(resource_index_json: &str) -> HashMap<String, String> {
    let Ok(Value::Object(index)) = serde_json::from_str::<Value>(resource_index_json) else {
        return HashMap::new();
    };
    index
        .into_iter()
        .filter_map(|(key, value)| {
            let object = value.as_object()?;
            Some((
                key,
                primitive_string(object.get("mime")).unwrap_or_default(),
            ))
        })
        .collect()
}

/// Map `copilots.json` (an array, or the legacy object form) to preset JSON rows.
/// The V2 rule set stays the single implementation; V3 only moved the array out
/// of `manifest.data.copilots`.
pub fn parse_copilots(copilots_json: &str, now: i64) -> String {
    let Ok(value) = serde_json::from_str::<Value>(copilots_json) else {
        return "[]".to_string();
    };
    let wrapper = json!({ "data": { "copilots": value } });
    chatbox_backup::parse_copilots(&wrapper.to_string(), now)
}

#[derive(Debug, Clone)]
struct ThreadSeed {
    id: String,
    order: i64,
    root_id: Option<String>,
    created_at: Option<i64>,
    index: usize,
}

#[derive(Debug, Clone)]
struct RawMessage {
    id: String,
    parent_id: Option<String>,
    active_child_id: Option<String>,
    sibling_order: i32,
    role: String,
    content: String,
    reasoning: Option<String>,
    image_keys: Vec<String>,
    model: Option<String>,
    ai_provider: Option<String>,
    created_at: i64,
    file_index: usize,
}

struct ThreadTree {
    messages: Vec<RawMessage>,
    parent: HashMap<String, Option<String>>,
    selected: HashSet<String>,
    preorder: Vec<usize>,
}

fn visit_preorder(
    index: usize,
    messages: &[RawMessage],
    children: &HashMap<Option<String>, Vec<usize>>,
    visited: &mut HashSet<usize>,
    preorder: &mut Vec<usize>,
) {
    if !visited.insert(index) {
        return;
    }
    preorder.push(index);
    let key = Some(messages[index].id.clone());
    if let Some(kids) = children.get(&key) {
        for &kid in kids {
            visit_preorder(kid, messages, children, visited, preorder);
        }
    }
}

fn build_thread_tree(seed: ThreadSeed, mut messages: Vec<RawMessage>) -> ThreadTree {
    messages.sort_by_key(|message| message.file_index);
    let mut by_id: HashMap<String, usize> = HashMap::new();
    for (index, message) in messages.iter().enumerate() {
        by_id.entry(message.id.clone()).or_insert(index);
    }

    let mut parent: HashMap<String, Option<String>> = HashMap::new();
    for message in &messages {
        let resolved = message
            .parent_id
            .clone()
            .filter(|candidate| candidate != &message.id && by_id.contains_key(candidate));
        parent.insert(message.id.clone(), resolved);
    }
    // Break cycles by rooting the node that closes each loop.
    for message in &messages {
        let mut cursor = Some(message.id.clone());
        let mut seen: HashSet<String> = HashSet::new();
        while let Some(current) = cursor.clone() {
            if !seen.insert(current.clone()) {
                parent.insert(current, None);
                break;
            }
            cursor = parent.get(&current).cloned().flatten();
        }
    }

    let mut grouped: HashMap<Option<String>, Vec<usize>> = HashMap::new();
    for (index, message) in messages.iter().enumerate() {
        let parent_id = parent.get(&message.id).cloned().flatten();
        grouped.entry(parent_id).or_default().push(index);
    }
    for list in grouped.values_mut() {
        list.sort_by_key(|&index| (messages[index].sibling_order, messages[index].file_index));
    }
    let known_roots = grouped.get(&None).cloned().unwrap_or_default();

    // Current thread: start at rootMessageId (or its resolved root), following
    // activeChildId. Missing/invalid children fall back to the last sibling.
    let declared_root = seed.root_id.clone().filter(|root| by_id.contains_key(root));
    let primary_id: Option<String> = if let Some(declared) = declared_root {
        let mut cursor = declared;
        let mut seen: HashSet<String> = HashSet::new();
        loop {
            let Some(next) = parent.get(&cursor).cloned().flatten() else {
                break;
            };
            if !seen.insert(cursor.clone()) {
                break;
            }
            cursor = next;
        }
        Some(cursor)
    } else {
        known_roots.first().map(|&index| messages[index].id.clone())
    };

    let mut roots: Vec<usize> = Vec::new();
    if let Some(primary) = &primary_id {
        if let Some(&index) = by_id.get(primary) {
            roots.push(index);
        }
    }
    for &index in &known_roots {
        if Some(messages[index].id.as_str()) != primary_id.as_deref() {
            roots.push(index);
        }
    }

    let mut selected: HashSet<String> = HashSet::new();
    let mut cursor = primary_id.clone();
    while let Some(current) = cursor.clone() {
        if !selected.insert(current.clone()) {
            break;
        }
        let Some(&index) = by_id.get(&current) else {
            break;
        };
        let kids = grouped.get(&Some(current.clone())).cloned().unwrap_or_default();
        let Some(&last) = kids.last() else {
            break;
        };
        let next = kids
            .iter()
            .copied()
            .find(|&kid| {
                Some(messages[kid].id.as_str()) == messages[index].active_child_id.as_deref()
            })
            .unwrap_or(last);
        cursor = Some(messages[next].id.clone());
    }

    let mut preorder: Vec<usize> = Vec::with_capacity(messages.len());
    let mut visited: HashSet<usize> = HashSet::new();
    for &root in &roots {
        visit_preorder(root, &messages, &grouped, &mut visited, &mut preorder);
    }
    for index in 0..messages.len() {
        if !visited.contains(&index) {
            visit_preorder(index, &messages, &grouped, &mut visited, &mut preorder);
        }
    }

    ThreadTree {
        messages,
        parent,
        selected,
        preorder,
    }
}

fn is_kept(message: &RawMessage) -> bool {
    (message.role == "user" || message.role == "assistant")
        && (!is_blank(&message.content)
            || message
                .reasoning
                .as_deref()
                .map_or(false, |reasoning| !is_blank(reasoning))
            || !message.image_keys.is_empty())
}

fn kept_parent(tree: &ThreadTree, message_id: &str, kept_ids: &HashSet<String>) -> String {
    let mut cursor = tree.parent.get(message_id).cloned().flatten();
    let mut guard: HashSet<String> = HashSet::new();
    while let Some(current) = cursor {
        if !guard.insert(current.clone()) {
            break;
        }
        if kept_ids.contains(&current) {
            return current;
        }
        cursor = tree.parent.get(&current).cloned().flatten();
    }
    String::new()
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MessagePlan {
    id: String,
    parent_id: String,
    variant_index: usize,
    active: bool,
    role: String,
    content: String,
    reasoning: Option<String>,
    image_keys: Vec<String>,
    model: Option<String>,
    created_at: i64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct SessionPlan {
    id: String,
    title: Option<String>,
    provider: String,
    model: String,
    system_prompt: Option<String>,
    starred: bool,
    /// Resolved creation time: header `meta.createdAt`, else the earliest kept
    /// message time for non-empty conversations (`None` for an empty plan with
    /// no meta, matching the old wire).
    created_at: Option<i64>,
    updated_at: i64,
    /// `updatedAt` when `starred`, else `None` (old Kotlin `pinnedAt` rule).
    pinned_at: Option<i64>,
    messages: Vec<MessagePlan>,
}

/// Parse one `sessions/<id>.jsonl` file into the import plan JSON.
///
/// `resource_index_json` is the output of [`index_resources`] and is used only
/// to recognize image entries in `message.files` by MIME type. Invalid JSONL,
/// a non-object line, or a missing session header returns `None`. A valid
/// session with no usable messages returns a plan with an empty message list.
pub fn parse_session(
    session_jsonl: &str,
    resource_index_json: &str,
    hint_id: &str,
    now: i64,
) -> Option<String> {
    let mut records: Vec<Map<String, Value>> = Vec::new();
    for line in session_jsonl.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let Value::Object(record) = serde_json::from_str::<Value>(trimmed).ok()? else {
            return None;
        };
        records.push(record);
    }

    let header_record = records
        .iter()
        .find(|record| primitive_string(record.get("type")).as_deref() == Some("session"))?;
    let header = header_record.get("session")?.as_object()?;
    let id = clean_string(header.get("id"))
        .or_else(|| {
            let hint = hint_id.trim();
            (!hint.is_empty()).then(|| hint.to_string())
        })?;
    let title = clean_string(header.get("name"));
    let settings = header.get("settings").and_then(Value::as_object);
    let session_provider = settings
        .and_then(|value| clean_string(value.get("provider")))
        .map(|provider| provider.to_uppercase());
    let session_model = settings.and_then(|value| clean_string(value.get("modelId")));
    let active_thread_id = clean_string(header.get("activeThreadId"));
    let starred = header
        .get("starred")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let meta_created_at = header_record
        .get("meta")
        .and_then(Value::as_object)
        .and_then(|meta| long_of(meta.get("createdAt")))
        .filter(|value| *value > 0);

    let mut threads: Vec<ThreadSeed> = Vec::new();
    let mut thread_ids: HashSet<String> = HashSet::new();
    for record in &records {
        if primitive_string(record.get("type")).as_deref() != Some("thread") {
            continue;
        }
        let Some(thread) = record.get("thread").and_then(Value::as_object) else {
            continue;
        };
        let Some(thread_id) = clean_string(thread.get("threadId")) else {
            continue;
        };
        if !thread_ids.insert(thread_id.clone()) {
            continue;
        }
        threads.push(ThreadSeed {
            id: thread_id,
            order: long_of(thread.get("threadOrder")).unwrap_or(0),
            root_id: clean_string(thread.get("rootMessageId")),
            created_at: long_of(thread.get("createdAt")),
            index: threads.len(),
        });
    }

    let resource_mimes = resource_mimes(resource_index_json);
    let mut messages_by_thread: HashMap<String, Vec<RawMessage>> = HashMap::new();
    let mut thread_message_order: Vec<String> = Vec::new();
    let mut seen_ids: HashSet<String> = HashSet::new();
    let mut message_order = 0usize;
    for record in &records {
        if primitive_string(record.get("type")).as_deref() != Some("message") {
            continue;
        }
        let Some(row) = record.get("message").and_then(Value::as_object) else {
            continue;
        };
        let Some(message) = row.get("message").and_then(Value::as_object) else {
            continue;
        };
        let message_id = clean_string(row.get("messageId"))
            .or_else(|| clean_string(message.get("id")));
        let Some(message_id) = message_id else {
            continue;
        };
        // Upstream deduplicates message ids globally; keep the first record.
        if !seen_ids.insert(message_id.clone()) {
            continue;
        }
        let thread_id = clean_string(row.get("threadId"))
            .or_else(|| active_thread_id.clone())
            .unwrap_or_else(|| "default".to_string());
        let role = clean_string(message.get("role"))
            .map(|value| value.to_lowercase())
            .unwrap_or_default();
        let created_at = long_of(row.get("createdAt"))
            .filter(|value| *value > 0)
            .or_else(|| {
                long_of(message.get("timestamp")).filter(|value| *value > 0)
            })
            .unwrap_or(now);
        let model = if role == "assistant" {
            clean_string(message.get("modelId")).or_else(|| clean_string(message.get("model")))
        } else {
            None
        };
        let raw = RawMessage {
            id: message_id,
            parent_id: clean_string(row.get("parentMessageId")),
            active_child_id: clean_string(row.get("activeChildId")),
            sibling_order: int_of(row.get("siblingOrder")).unwrap_or(0),
            role,
            content: text_of(message),
            reasoning: reasoning_of(message),
            image_keys: image_keys_of(message, &resource_mimes),
            model,
            ai_provider: clean_string(message.get("aiProvider")),
            created_at,
            file_index: message_order,
        };
        message_order += 1;
        if !messages_by_thread.contains_key(&thread_id) {
            thread_message_order.push(thread_id.clone());
        }
        messages_by_thread
            .entry(thread_id)
            .or_default()
            .push(raw);
    }

    // Conversations edited by hand may lack thread rows; synthesize them from
    // the message threadIds.
    for thread_id in &thread_message_order {
        if thread_ids.contains(thread_id) {
            continue;
        }
        let created_at = messages_by_thread
            .get(thread_id)
            .and_then(|list| list.iter().map(|message| message.created_at).min());
        threads.push(ThreadSeed {
            id: thread_id.clone(),
            order: 0,
            root_id: None,
            created_at,
            index: threads.len(),
        });
        thread_ids.insert(thread_id.clone());
    }

    let non_empty: Vec<String> = threads
        .iter()
        .filter(|thread| {
            messages_by_thread
                .get(&thread.id)
                .map_or(false, |messages| !messages.is_empty())
        })
        .map(|thread| thread.id.clone())
        .collect();
    if non_empty.is_empty() {
        let updated_at = meta_created_at.unwrap_or(now);
        return serde_json::to_string(&SessionPlan {
            id,
            title,
            provider: session_provider.unwrap_or_else(|| "DEEPSEEK".to_string()),
            model: session_model.unwrap_or_default(),
            system_prompt: None,
            starred,
            created_at: meta_created_at,
            updated_at,
            pinned_at: if starred { Some(updated_at) } else { None },
            messages: Vec::new(),
        })
        .ok();
    }

    let active = active_thread_id
        .clone()
        .filter(|thread_id| non_empty.contains(thread_id))
        .or_else(|| {
            non_empty.iter().find_map(|thread_id| {
                threads
                    .iter()
                    .find(|thread| &thread.id == thread_id && thread.order == -1)
                    .map(|thread| thread.id.clone())
            })
        })
        .or_else(|| non_empty.first().cloned());

    let mut ordered: Vec<ThreadSeed> = Vec::new();
    if let Some(active_id) = &active {
        if let Some(seed) = threads.iter().find(|thread| &thread.id == active_id) {
            ordered.push(seed.clone());
        }
    }
    let mut others: Vec<&ThreadSeed> = threads
        .iter()
        .filter(|thread| non_empty.contains(&thread.id) && Some(&thread.id) != active.as_ref())
        .collect();
    others.sort_by_key(|thread| {
        (
            thread.order,
            thread.created_at.unwrap_or(i64::MAX),
            thread.index,
        )
    });
    ordered.extend(others.into_iter().cloned());

    let trees: Vec<ThreadTree> = ordered
        .into_iter()
        .map(|seed| {
            let messages = messages_by_thread.remove(&seed.id).unwrap_or_default();
            build_thread_tree(seed, messages)
        })
        .collect();

    // system-role messages become the conversation prompt, in global tree order.
    let mut prompts: Vec<String> = Vec::new();
    for tree in &trees {
        for &index in &tree.preorder {
            let message = &tree.messages[index];
            if message.role != "system" {
                continue;
            }
            let text = if !is_blank(&message.content) {
                message.content.clone()
            } else {
                message.reasoning.clone().unwrap_or_default()
            };
            if !is_blank(&text) {
                prompts.push(text);
            }
        }
    }
    let system_prompt = if prompts.is_empty() {
        None
    } else {
        let joined = prompts.join("\n\n").trim().to_string();
        (!joined.is_empty()).then_some(joined)
    };

    let mut kept: Vec<(usize, usize)> = Vec::new();
    let mut kept_ids: HashSet<String> = HashSet::new();
    for (tree_index, tree) in trees.iter().enumerate() {
        for &message_index in &tree.preorder {
            if is_kept(&tree.messages[message_index]) {
                kept.push((tree_index, message_index));
                kept_ids.insert(tree.messages[message_index].id.clone());
            }
        }
    }

    let mut parent_counts: HashMap<String, usize> = HashMap::new();
    let mut output: Vec<MessagePlan> = Vec::with_capacity(kept.len());
    for &(tree_index, message_index) in &kept {
        let tree = &trees[tree_index];
        let message = &tree.messages[message_index];
        let parent_id = kept_parent(tree, &message.id, &kept_ids);
        let variant_index = *parent_counts.get(&parent_id).unwrap_or(&0);
        parent_counts.insert(parent_id.clone(), variant_index + 1);
        output.push(MessagePlan {
            id: message.id.clone(),
            parent_id,
            variant_index,
            active: tree.selected.contains(&message.id),
            role: message.role.clone(),
            content: message.content.clone(),
            reasoning: message.reasoning.clone(),
            image_keys: message.image_keys.clone(),
            model: message.model.clone(),
            created_at: message.created_at,
        });
    }

    let mut fallback_provider: Option<String> = None;
    let mut fallback_model: Option<String> = None;
    for &(tree_index, message_index) in &kept {
        let message = &trees[tree_index].messages[message_index];
        if fallback_provider.is_none() {
            if let Some(provider) = &message.ai_provider {
                if !is_blank(provider) {
                    fallback_provider = Some(provider.to_uppercase());
                }
            }
        }
        if fallback_model.is_none() && message.role == "assistant" {
            fallback_model = message.model.clone();
        }
    }

    let created_at = meta_created_at.or_else(|| output.iter().map(|message| message.created_at).min());
    let created_base = created_at.unwrap_or(now);
    let updated_at = output
        .iter()
        .map(|message| message.created_at)
        .max()
        .unwrap_or(created_base)
        .max(created_base);

    serde_json::to_string(&SessionPlan {
        id,
        title,
        provider: session_provider
            .or(fallback_provider)
            .unwrap_or_else(|| "DEEPSEEK".to_string()),
        model: session_model.or(fallback_model).unwrap_or_default(),
        system_prompt,
        starred,
        created_at,
        updated_at,
        pinned_at: if starred { Some(updated_at) } else { None },
        messages: output,
    })
    .ok()
}

#[cfg(test)]
#[path = "chatbox_backup_v3_tests.rs"]
mod tests;
