//! Built-in voice catalog and voice configuration rules (Round 221).
//!
//! Third-party TTS voices are plain ids on the wire. The catalog supplies the
//! display names/descriptions, the Qwen preset and the "add built-in voices"
//! merge. Network calls and SecretBox key handling remain in Kotlin.

use serde_json::{json, Map, Value};
use std::collections::HashSet;

const DASHSCOPE_ADAPTER: &str = "DASHSCOPE_TTS";

struct Entry {
    id: &'static str,
    name: &'static str,
    desc: &'static str,
}

const DASHSCOPE: &[Entry] = &[
    Entry {
        id: "Cherry",
        name: "Cherry",
        desc: "女声 · 温柔",
    },
    Entry {
        id: "Ethan",
        name: "Ethan",
        desc: "男声 · 沉稳",
    },
    Entry {
        id: "Nofish",
        name: "Nofish",
        desc: "女声 · 活泼",
    },
    Entry {
        id: "Jennifer",
        name: "Jennifer",
        desc: "女声 · 知性",
    },
    Entry {
        id: "Dylan",
        name: "Dylan",
        desc: "男声 · 少年",
    },
];

const OPENAI: &[Entry] = &[
    Entry {
        id: "alloy",
        name: "alloy",
        desc: "中性 · 百搭",
    },
    Entry {
        id: "echo",
        name: "echo",
        desc: "男声 · 清亮",
    },
    Entry {
        id: "fable",
        name: "fable",
        desc: "中性 · 叙事",
    },
    Entry {
        id: "onyx",
        name: "onyx",
        desc: "男声 · 低沉",
    },
    Entry {
        id: "nova",
        name: "nova",
        desc: "女声 · 明快",
    },
    Entry {
        id: "shimmer",
        name: "shimmer",
        desc: "女声 · 柔和",
    },
];

fn entries(adapter: &str) -> &'static [Entry] {
    if adapter == DASHSCOPE_ADAPTER {
        DASHSCOPE
    } else {
        OPENAI
    }
}

fn is_blank(text: &str) -> bool {
    !text.chars().any(|ch| !ch.is_whitespace())
}

fn entry_label(entry: &Entry) -> String {
    if is_blank(entry.desc) {
        entry.name.to_string()
    } else {
        format!("{} · {}", entry.name, entry.desc)
    }
}

fn string_list(raw: &str) -> Vec<String> {
    serde_json::from_str::<Vec<String>>(raw).unwrap_or_default()
}

fn string_map(raw: &str) -> Map<String, Value> {
    serde_json::from_str::<Map<String, Value>>(raw).unwrap_or_default()
}

/// Catalog for an adapter. DashScope gets its five voices; every other
/// adapter (OpenAI compatible and custom OpenAI) uses the six OpenAI voices.
pub fn catalog(adapter: &str) -> String {
    let items: Vec<Value> = entries(adapter)
        .iter()
        .map(|entry| {
            json!({
                "id": entry.id,
                "name": entry.name,
                "desc": entry.desc,
                "label": entry_label(entry),
            })
        })
        .collect();
    serde_json::to_string(&items).unwrap_or_else(|_| "[]".to_string())
}

/// Human-readable protocol name shown in settings.
pub fn adapter_label(adapter: &str) -> String {
    if adapter == DASHSCOPE_ADAPTER {
        "千问 MaaS（DashScope）".to_string()
    } else {
        "OpenAI 兼容（/v1/audio/speech）".to_string()
    }
}

/// Display name precedence: user label if non-blank, then catalog label,
/// then the raw id (cloned/imported voices may not be in the catalog).
pub fn label_of(adapter: &str, id: &str, labels_json: &str) -> String {
    let labels = string_map(labels_json);
    if let Some(Value::String(custom)) = labels.get(id) {
        if !is_blank(custom) {
            return custom.clone();
        }
    }
    entries(adapter)
        .iter()
        .find(|entry| entry.id == id)
        .map(entry_label)
        .unwrap_or_else(|| id.to_string())
}

/// Qwen DashScope quick preset. The key still follows `reuseChatKey` and is
/// never read or decrypted here.
pub fn qwen_preset() -> String {
    let custom_voices: Vec<&str> = DASHSCOPE.iter().map(|entry| entry.id).collect();
    let labels: Map<String, Value> = DASHSCOPE
        .iter()
        .map(|entry| (entry.id.to_string(), Value::String(entry_label(entry))))
        .collect();
    json!({
        "enabled": true,
        "baseUrl": "https://maas.qianwenaiapi.com",
        "reuseChatKey": true,
        "adapter": DASHSCOPE_ADAPTER,
        "model": "qwen3-tts-flash",
        "customVoices": custom_voices,
        "voiceLabels": labels,
    })
    .to_string()
}

/// Add every catalog voice not already present in `voices + customVoices`.
/// Existing custom order is preserved (deduplicated); existing user labels
/// override catalog labels.
pub fn merge_builtins(
    adapter: &str,
    voices_json: &str,
    custom_json: &str,
    labels_json: &str,
) -> String {
    let voices = string_list(voices_json);
    let custom = string_list(custom_json);
    let existing_labels = string_map(labels_json);

    let mut all = HashSet::new();
    for id in voices.iter().chain(custom.iter()) {
        all.insert(id.clone());
    }
    let mut seen_custom = HashSet::new();
    let mut next_custom = Vec::new();
    for id in &custom {
        if seen_custom.insert(id.clone()) {
            next_custom.push(id.clone());
        }
    }

    let mut merged_labels = Map::new();
    for entry in entries(adapter) {
        if all.contains(entry.id) {
            continue;
        }
        if seen_custom.insert(entry.id.to_string()) {
            next_custom.push(entry.id.to_string());
        }
        merged_labels.insert(entry.id.to_string(), Value::String(entry_label(entry)));
    }
    for (key, value) in existing_labels {
        merged_labels.insert(key, value);
    }

    json!({
        "customVoices": next_custom,
        "voiceLabels": Value::Object(merged_labels),
    })
    .to_string()
}

#[cfg(test)]
#[path = "voice_catalog_tests.rs"]
mod tests;
