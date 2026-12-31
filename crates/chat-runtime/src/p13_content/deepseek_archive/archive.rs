//! DeepSeek official ZIP archive routing (P0-3).
//!
//! The host enumerates ZIP entry names and reads two small metadata files
//! (`manifest.json` with the existing 64KB bound, `chat_session_index.json`);
//! all matching/ordering/reconciliation rules live here.

use std::collections::{HashMap, HashSet};

use serde::Deserialize;
use serde_json::{json, Map, Value};

use super::plan::scalar_string;

const FORMAT_VERSION: i64 = 3;
const PREFIX: &str = "chat_sessions/";

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ArchiveRequest {
    manifest_raw: Option<String>,
    index_raw: Option<String>,
    entries: Vec<String>,
}

fn is_session_entry(name: &str) -> bool {
    if !name.starts_with(PREFIX) || !name.ends_with(".json") {
        return false;
    }
    let rest = &name[PREFIX.len()..];
    !rest.contains('/')
}

fn session_id_of(name: &str) -> String {
    let rest = name.strip_prefix(PREFIX).unwrap_or(name);
    rest.strip_suffix(".json").unwrap_or(rest).to_string()
}

fn parse_manifest(raw: Option<&str>) -> Option<Map<String, Value>> {
    let text = raw?;
    let value: Value = serde_json::from_str(text).ok()?;
    value.as_object().cloned()
}

struct IndexEntry {
    id: Option<String>,
    title: Option<String>,
}

struct IndexResult {
    entries: Vec<IndexEntry>,
    verified: bool,
}

fn parse_index_entries(items: &[Value]) -> Option<Vec<IndexEntry>> {
    let mut entries = Vec::with_capacity(items.len());
    for item in items {
        let object = item.as_object()?;
        let mut id_raw: Option<&Value> = None;
        let mut title_raw: Option<&Value> = None;
        for (key, value) in object {
            match key.as_str() {
                "id" => id_raw = Some(value),
                "title" => title_raw = Some(value),
                _ => {}
            }
        }
        // Kotlin `deepSeekHeaderOf`: an object without captured id/title
        // fields yields no JsonObject and invalidates the whole index.
        if id_raw.is_none() && title_raw.is_none() {
            return None;
        }
        entries.push(IndexEntry {
            id: id_raw.and_then(scalar_string),
            title: title_raw.and_then(scalar_string),
        });
    }
    Some(entries)
}

fn read_index(raw: Option<&str>) -> IndexResult {
    let Some(text) = raw else {
        return IndexResult {
            entries: Vec::new(),
            verified: false,
        };
    };
    let parsed = (|| {
        let value: Value = serde_json::from_str(text).ok()?;
        match value {
            Value::Array(items) => parse_index_entries(&items),
            Value::Object(object) => {
                let sessions = object.get("sessions")?.as_array()?;
                parse_index_entries(sessions)
            }
            _ => None,
        }
    })();
    match parsed {
        Some(entries) => IndexResult {
            entries,
            verified: true,
        },
        None => IndexResult {
            entries: Vec::new(),
            verified: false,
        },
    }
}

/// Plan archive detection and opening from the host's manifest/index texts and
/// ZIP entry names.
///
/// Request (camelCase): `{manifestRaw?, indexRaw?, entries:[nonDirectoryNames]}`.
/// Response: `{detected, open:"ok"|"not_deepseek"|"damaged"|"unrecognised"|
/// "unsupported", version, expectedVersion, sessionEntries, expected,
/// indexVerified, missing:[{id,title}], indexTitles:{id:title}}`.
pub fn archive_plan_json(request_json: &str) -> Option<String> {
    let value: Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    let request: ArchiveRequest = serde_json::from_value(value).ok()?;
    let manifest = parse_manifest(request.manifest_raw.as_deref());
    let has_sessions = request.entries.iter().any(|name| is_session_entry(name));
    let detected = match &manifest {
        Some(object) => object.contains_key("export_format_version"),
        None => has_sessions,
    };

    let (open, version): (&str, Option<i64>) = match &manifest {
        None => {
            if has_sessions {
                ("damaged", None)
            } else {
                ("not_deepseek", None)
            }
        }
        Some(object) => match object.get("export_format_version") {
            None => ("not_deepseek", None),
            Some(raw) => {
                let parsed = raw
                    .as_i64()
                    .filter(|number| *number >= i32::MIN as i64 && *number <= i32::MAX as i64)
                    .or_else(|| {
                        raw.as_str()
                            .and_then(|text| text.parse::<i64>().ok())
                            .filter(|number| {
                                *number >= i32::MIN as i64 && *number <= i32::MAX as i64
                            })
                    });
                match parsed {
                    Some(number) if number == FORMAT_VERSION => ("ok", Some(number)),
                    Some(number) => ("unsupported", Some(number)),
                    None => ("unrecognised", None),
                }
            }
        },
    };

    let index = if open == "ok" {
        read_index(request.index_raw.as_deref())
    } else {
        IndexResult {
            entries: Vec::new(),
            verified: false,
        }
    };

    let mut index_ids: Vec<String> = Vec::new();
    let mut index_titles: HashMap<String, Option<String>> = HashMap::new();
    for entry in &index.entries {
        if let Some(id) = &entry.id {
            if !index_ids.contains(id) {
                index_ids.push(id.clone());
            }
            index_titles.insert(id.clone(), entry.title.clone());
        }
    }
    let rank: HashMap<&str, usize> = index_ids
        .iter()
        .enumerate()
        .map(|(position, id)| (id.as_str(), position))
        .collect();

    let mut session_entries: Vec<String> = request
        .entries
        .iter()
        .filter(|name| is_session_entry(name))
        .cloned()
        .collect();
    // Stable sort: entries not present in the index keep their ZIP order.
    session_entries.sort_by_key(|name| {
        rank.get(session_id_of(name).as_str())
            .copied()
            .unwrap_or(usize::MAX)
    });

    let present_ids: HashSet<String> = session_entries
        .iter()
        .map(|name| session_id_of(name))
        .collect();
    let missing: Vec<Value> = index_ids
        .iter()
        .filter(|id| !present_ids.contains(*id))
        .map(|id| {
            json!({
                "id": id,
                "title": index_titles.get(id).cloned().flatten(),
            })
        })
        .collect();
    let expected = present_ids.len() + missing.len();

    let mut titles = Map::new();
    for (id, title) in &index_titles {
        titles.insert(
            id.clone(),
            title.clone().map(Value::String).unwrap_or(Value::Null),
        );
    }

    Some(
        json!({
            "detected": detected,
            "open": open,
            "version": version,
            "expectedVersion": FORMAT_VERSION,
            "sessionEntries": session_entries,
            "expected": expected,
            "indexVerified": index.verified,
            "missing": missing,
            "indexTitles": Value::Object(titles),
        })
        .to_string(),
    )
}
