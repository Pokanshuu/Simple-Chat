//! Chatbox backup pure parsing rules (Round 220).
//!
//! The ZIP container, image byte storage, localized naming callbacks and
//! JVM-specific UUID fallbacks remain in Kotlin. Rust owns field mapping:
//! resource index, image keys, copilots and session message normalization.

use chrono::DateTime;
use serde::de::{Deserializer, MapAccess, SeqAccess, Visitor};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashSet};
use std::fmt;

fn primitive_string(value: Option<&Value>) -> Option<String> {
    match value? {
        Value::String(text) => Some(text.clone()),
        Value::Number(number) => Some(number.to_string()),
        Value::Bool(flag) => Some(flag.to_string()),
        _ => None,
    }
}

fn is_blank(text: &str) -> bool {
    !text.chars().any(|ch| !ch.is_whitespace())
}

fn objects(value: Option<&Value>) -> Vec<&Map<String, Value>> {
    match value {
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
    let merged = objects(message.get("contentParts"))
        .into_iter()
        .filter(|part| primitive_string(part.get("type")).as_deref() == Some("text"))
        .filter_map(|part| primitive_string(part.get("text")))
        .collect::<Vec<_>>()
        .join("\n\n");
    merged.trim().to_string()
}

fn reasoning_of(message: &Map<String, Value>) -> Option<String> {
    let merged = objects(message.get("contentParts"))
        .into_iter()
        .filter(|part| primitive_string(part.get("type")).as_deref() == Some("reasoning"))
        .filter_map(|part| primitive_string(part.get("text")))
        .collect::<Vec<_>>()
        .join("\n\n")
        .trim()
        .to_string();
    if is_blank(&merged) {
        None
    } else {
        Some(merged)
    }
}

fn message_image_keys(message: &Map<String, Value>) -> Vec<String> {
    objects(message.get("contentParts"))
        .into_iter()
        .filter(|part| primitive_string(part.get("type")).as_deref() == Some("image"))
        .filter_map(|part| primitive_string(part.get("storageKey")))
        .collect()
}

fn timestamp_of(message: &Map<String, Value>, now: i64) -> i64 {
    let Some(value) = message
        .get("timestamp")
        .or_else(|| message.get("createdAt"))
    else {
        return now;
    };
    if let Some(number) = value.as_i64() {
        return number;
    }
    if let Some(number) = value.as_u64() {
        return i64::try_from(number).unwrap_or(now);
    }
    let Some(text) = primitive_string(Some(value)) else {
        return now;
    };
    if let Ok(number) = text.parse::<i64>() {
        return number;
    }
    DateTime::parse_from_rfc3339(&text)
        .map(|date| date.timestamp_millis())
        .unwrap_or(now)
}

/// Build the `storageKey -> {path, mime}` index from a Chatbox manifest.
/// Only `kind == "image"` resources participate; avatars are ignored.
pub fn index_resources(manifest_json: &str) -> String {
    let Ok(Value::Object(manifest)) = serde_json::from_str::<Value>(manifest_json) else {
        return "{}".to_string();
    };
    let mut indexed: BTreeMap<String, (String, String)> = BTreeMap::new();
    for resource in objects(manifest.get("resources")) {
        if primitive_string(resource.get("kind")).as_deref() != Some("image") {
            continue;
        }
        let Some(path) = primitive_string(resource.get("path")) else {
            continue;
        };
        let mime =
            primitive_string(resource.get("mimeType")).unwrap_or_else(|| "image/jpeg".to_string());
        let keys = match resource.get("originalStorageKeys") {
            Some(Value::Array(items)) => items
                .iter()
                .filter_map(|item| primitive_string(Some(item)))
                .collect::<Vec<_>>(),
            _ => Vec::new(),
        };
        for key in keys {
            indexed.insert(key, (path.clone(), mime.clone()));
        }
    }
    let output: Map<String, Value> = indexed
        .into_iter()
        .map(|(key, (path, mime))| (key, json!({ "path": path, "mime": mime })))
        .collect();
    serde_json::to_string(&Value::Object(output)).unwrap_or_else(|_| "{}".to_string())
}

/// Collect unique image storage keys referenced by a session, in first-seen
/// order.
pub fn image_keys(session_json: &str) -> String {
    let Ok(Value::Object(session)) = serde_json::from_str::<Value>(session_json) else {
        return "[]".to_string();
    };
    let mut seen = HashSet::new();
    let mut keys = Vec::new();
    for message in objects(session.get("messages")) {
        for key in message_image_keys(message) {
            if seen.insert(key.clone()) {
                keys.push(key);
            }
        }
    }
    serde_json::to_string(&keys).unwrap_or_else(|_| "[]".to_string())
}

struct OrderedObjects(Vec<Value>);

impl<'de> Deserialize<'de> for OrderedObjects {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        struct ObjectsVisitor;

        impl<'de> Visitor<'de> for ObjectsVisitor {
            type Value = OrderedObjects;

            fn expecting(&self, formatter: &mut fmt::Formatter) -> fmt::Result {
                formatter.write_str("an array or object of copilots")
            }

            fn visit_seq<A>(self, mut sequence: A) -> Result<Self::Value, A::Error>
            where
                A: SeqAccess<'de>,
            {
                let mut items = Vec::new();
                while let Some(value) = sequence.next_element::<Value>()? {
                    if value.is_object() {
                        items.push(value);
                    }
                }
                Ok(OrderedObjects(items))
            }

            fn visit_map<A>(self, mut map: A) -> Result<Self::Value, A::Error>
            where
                A: MapAccess<'de>,
            {
                let mut items = Vec::new();
                while let Some((_key, value)) = map.next_entry::<String, Value>()? {
                    if value.is_object() {
                        items.push(value);
                    }
                }
                Ok(OrderedObjects(items))
            }
        }

        deserializer.deserialize_any(ObjectsVisitor)
    }
}

#[derive(Default, Deserialize)]
struct ManifestData {
    #[serde(default)]
    copilots: Option<OrderedObjects>,
}

#[derive(Default, Deserialize)]
struct ManifestCopilots {
    #[serde(default)]
    data: Option<ManifestData>,
}

/// Map Chatbox copilots to presets. Object-form copilots keep their JSON
/// insertion order (and therefore their `sortOrder` and fallback id index).
pub fn parse_copilots(manifest_json: &str, now: i64) -> String {
    let Ok(manifest) = serde_json::from_str::<ManifestCopilots>(manifest_json) else {
        return "[]".to_string();
    };
    let Some(copilots) = manifest.data.and_then(|data| data.copilots) else {
        return "[]".to_string();
    };
    let mut presets = Vec::new();
    for (index, copilot) in copilots.0.iter().enumerate() {
        let Some(copilot) = copilot.as_object() else {
            continue;
        };
        let Some(name) = primitive_string(copilot.get("name")).filter(|text| !is_blank(text))
        else {
            continue;
        };
        let content = primitive_string(copilot.get("prompt"))
            .filter(|text| !is_blank(text))
            .or_else(|| {
                primitive_string(copilot.get("description")).filter(|text| !is_blank(text))
            });
        let Some(content) = content else {
            continue;
        };
        let raw_id = primitive_string(copilot.get("id"))
            .filter(|text| !is_blank(text))
            .unwrap_or_else(|| format!("cb-copilot-{index}"));
        presets.push(json!({
            "id": format!("chatbox-{raw_id}"),
            "name": name,
            "content": content,
            "sortOrder": index,
            "createdAt": now,
            "updatedAt": now,
        }));
    }
    serde_json::to_string(&presets).unwrap_or_else(|_| "[]".to_string())
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MessagePlan {
    id: Option<String>,
    index: usize,
    role: String,
    content: String,
    reasoning: Option<String>,
    timestamp: i64,
    image_keys: Vec<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct SessionPlan {
    id: Option<String>,
    name: Option<String>,
    provider: String,
    model: String,
    system_prompt: Option<String>,
    messages: Vec<MessagePlan>,
}

/// Normalize a Chatbox session. Invalid JSON (or a non-object root) returns
/// `None`; a valid session with no user/assistant messages yields an empty
/// plan. Fallback UUIDs, image resolution and min/max timestamps stay Kotlin.
pub fn parse_session(session_json: &str, now: i64) -> Option<String> {
    let value: Value = serde_json::from_str(session_json).ok()?;
    let session = value.as_object()?;
    let raw_messages = objects(session.get("messages"));

    let mut prompts = Vec::new();
    for message in &raw_messages {
        if primitive_string(message.get("role")).as_deref() == Some("system") {
            let text = text_of(message);
            if !is_blank(&text) {
                prompts.push(text);
            }
        }
    }
    let system_prompt = if prompts.is_empty() {
        None
    } else {
        let joined = prompts.join("\n\n");
        if is_blank(&joined) {
            None
        } else {
            Some(joined)
        }
    };

    let settings = session.get("settings").and_then(Value::as_object);
    let provider = settings
        .and_then(|value| primitive_string(value.get("provider")))
        .map(|provider| provider.to_uppercase())
        .filter(|provider| !is_blank(provider))
        .unwrap_or_else(|| "DEEPSEEK".to_string());
    let model = settings
        .and_then(|value| primitive_string(value.get("modelId")))
        .unwrap_or_default();

    let mut messages = Vec::new();
    for (index, message) in raw_messages.iter().enumerate() {
        let role = primitive_string(message.get("role")).unwrap_or_default();
        if role != "user" && role != "assistant" {
            continue;
        }
        let content = text_of(message);
        let reasoning = reasoning_of(message);
        let image_keys = message_image_keys(message);
        if is_blank(&content)
            && reasoning.as_deref().map_or(true, is_blank)
            && image_keys.is_empty()
        {
            continue;
        }
        messages.push(MessagePlan {
            id: primitive_string(message.get("id")),
            index,
            role,
            content,
            reasoning,
            timestamp: timestamp_of(message, now),
            image_keys,
        });
    }

    let plan = SessionPlan {
        id: primitive_string(session.get("id")),
        name: primitive_string(session.get("name")),
        provider,
        model,
        system_prompt,
        messages,
    };
    Some(serde_json::to_string(&plan).unwrap_or_else(|_| "{}".to_string()))
}

#[cfg(test)]
#[path = "chatbox_backup_tests.rs"]
mod tests;
