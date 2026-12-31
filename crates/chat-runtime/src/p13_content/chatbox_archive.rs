//! Chatbox backup ZIP layout and resource-path rules (P0-4).
//!
//! The host (Kotlin/Swift) owns ZIP IO: central-directory iteration, entry
//! bytes, image sniffing and persistence. Rust owns the format rules shared by
//! Android and iOS:
//! - manifest matching: V3 means `layout == "rows"` or `formatVersion >= 3`;
//!   the supported V3 shape is `formatVersion == 3` and `layout == "rows"`;
//! - entry classification (`manifest.json`, `settings.json`, `copilots.json`,
//!   `session-settings.json`, `resources.jsonl`, `resources/*`,
//!   `complete.json`, `warnings.jsonl`), V3 session entries
//!   (`sessions/<encoded>.jsonl`, no subdirectory) with URL percent-decoded id
//!   hints, and V2 session entries (`sessions/**/*.json`);
//! - resource entry resolution for `resources.jsonl` / manifest resource
//!   paths: exact name first, then tolerant `file:` URL / percent-decoded /
//!   separator / ASCII-case-insensitive / longest-suffix matching.
//!
//! Wire contracts are camelCase JSON. Malformed JSON, a non-object root, a
//! non-object `manifest` or wrong field types return `None`; unknown fields are
//! ignored. Entry lists are non-directory names in ZIP central-directory order
//! (names ending with `/` are treated as directories and skipped).

use std::collections::BTreeMap;

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::Value;

const MANIFEST_ENTRY: &str = "manifest.json";
const RESOURCES_INDEX_ENTRY: &str = "resources.jsonl";
const COPILOTS_ENTRY: &str = "copilots.json";
const SETTINGS_ENTRY: &str = "settings.json";
const SESSION_SETTINGS_ENTRY: &str = "session-settings.json";
const COMPLETE_ENTRY: &str = "complete.json";
const WARNINGS_ENTRY: &str = "warnings.jsonl";
const SESSIONS_PREFIX: &str = "sessions/";
const RESOURCES_PREFIX: &str = "resources/";
const SESSION_JSONL_SUFFIX: &str = ".jsonl";
const SESSION_JSON_SUFFIX: &str = ".json";
const V3_LAYOUT: &str = "rows";
const V3_FORMAT_VERSION: i32 = 3;

fn parse_request<T: DeserializeOwned>(request_json: &str) -> Option<T> {
    let value: Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    serde_json::from_value(value).ok()
}

fn primitive_string(value: Option<&Value>) -> Option<String> {
    match value? {
        Value::String(text) => Some(text.clone()),
        Value::Number(number) => Some(number.to_string()),
        Value::Bool(flag) => Some(flag.to_string()),
        _ => None,
    }
}

/// Kotlin `intField`: JSON integer or numeric string; floats / booleans -> None.
fn manifest_int(value: Option<&Value>) -> Option<i32> {
    match value? {
        Value::Number(number) => number
            .as_i64()
            .and_then(|value| i32::try_from(value).ok()),
        Value::String(text) => text.parse::<i32>().ok(),
        _ => None,
    }
}

// ---------------------------------------------------------------------------
// Session entry / hint decoding
// ---------------------------------------------------------------------------

fn hex_digit(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

/// Percent-decode a session file name component. Invalid `%` escapes (trailing
/// `%`, missing / non-hex digits) reject the whole hint (`None`), matching the
/// former Kotlin `sessionIdFromEntry`; `+` stays a literal plus.
fn decode_session_hint(entry: &str) -> Option<String> {
    if !is_session_entry_v3(entry) {
        return None;
    }
    let encoded = &entry[SESSIONS_PREFIX.len()..entry.len() - SESSION_JSONL_SUFFIX.len()];
    let bytes = encoded.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut index = 0;
    while index < bytes.len() {
        if bytes[index] == b'%' {
            if index + 2 >= bytes.len() {
                return None;
            }
            let high = hex_digit(bytes[index + 1])?;
            let low = hex_digit(bytes[index + 2])?;
            out.push(high * 16 + low);
            index += 3;
        } else {
            out.push(bytes[index]);
            index += 1;
        }
    }
    let decoded = String::from_utf8_lossy(&out).into_owned();
    (!decoded.is_empty()).then_some(decoded)
}

/// V3 session entry: `sessions/<one segment>.jsonl` — no subdirectories.
fn is_session_entry_v3(name: &str) -> bool {
    if !name.starts_with(SESSIONS_PREFIX) || !name.ends_with(SESSION_JSONL_SUFFIX) {
        return false;
    }
    if name.len() < SESSIONS_PREFIX.len() + SESSION_JSONL_SUFFIX.len() {
        return false;
    }
    let encoded = &name[SESSIONS_PREFIX.len()..name.len() - SESSION_JSONL_SUFFIX.len()];
    !encoded.contains('/')
}

fn is_session_entry_v2(name: &str) -> bool {
    name.starts_with(SESSIONS_PREFIX) && name.ends_with(SESSION_JSON_SUFFIX)
}

// ---------------------------------------------------------------------------
// Archive layout plan
// ---------------------------------------------------------------------------

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ArchiveRequest {
    manifest: Value,
    entries: Vec<String>,
}

#[derive(Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
struct ArchiveEntries {
    manifest: Option<String>,
    resources: Option<String>,
    copilots: Option<String>,
    settings: Option<String>,
    session_settings: Option<String>,
    complete: Option<String>,
    warnings: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
struct SessionEntryPlan {
    entry: String,
    hint_id: Option<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ArchivePlan {
    format: Option<String>,
    mode: &'static str,
    supported: bool,
    format_version: Option<i32>,
    format_version_label: String,
    layout: Option<String>,
    layout_label: String,
    sessions: Vec<SessionEntryPlan>,
    v2_sessions: Vec<String>,
    entries: ArchiveEntries,
    resource_entries: Vec<String>,
    unknown_entries: Vec<String>,
}

/// Classify manifest + ZIP entry names and extract the layout plan.
///
/// Request: `{manifest: {...}, entries: ["manifest.json", ...]}`.
/// Output: `{format, mode: "v3"|"v2", supported, formatVersion,
/// formatVersionLabel, layout, layoutLabel, sessions:[{entry,hintId}],
/// v2Sessions:[...], entries:{manifest,resources,copilots,settings,
/// sessionSettings,complete,warnings}, resourceEntries, unknownEntries}`.
///
/// `mode`/`supported` are computed exactly like the former Kotlin
/// `ChatboxV3.matches` / version+layout gate; the two labels are the strings the
/// host interpolates into `err_chatbox_backup_unsupported` (`"?"` when missing).
pub fn plan_archive(request_json: &str) -> Option<String> {
    let request: ArchiveRequest = parse_request(request_json)?;
    let manifest = request.manifest.as_object()?;
    let format = primitive_string(manifest.get("format"));
    let version = manifest_int(manifest.get("formatVersion"));
    let layout = primitive_string(manifest.get("layout"));
    let is_v3 = layout.as_deref() == Some(V3_LAYOUT)
        || version.map_or(false, |value| value >= V3_FORMAT_VERSION);
    let supported = version == Some(V3_FORMAT_VERSION) && layout.as_deref() == Some(V3_LAYOUT);

    let mut entries = ArchiveEntries::default();
    let mut sessions: Vec<SessionEntryPlan> = Vec::new();
    let mut v2_sessions: Vec<String> = Vec::new();
    let mut resource_entries: Vec<String> = Vec::new();
    let mut unknown_entries: Vec<String> = Vec::new();

    for name in &request.entries {
        // Directory entries are not files and never selected by the host either.
        if name.is_empty() || name.ends_with('/') {
            continue;
        }
        if name == MANIFEST_ENTRY {
            entries.manifest = Some(name.clone());
        } else if name == RESOURCES_INDEX_ENTRY {
            entries.resources = Some(name.clone());
        } else if name == COPILOTS_ENTRY {
            entries.copilots = Some(name.clone());
        } else if name == SETTINGS_ENTRY {
            entries.settings = Some(name.clone());
        } else if name == SESSION_SETTINGS_ENTRY {
            entries.session_settings = Some(name.clone());
        } else if name == COMPLETE_ENTRY {
            entries.complete = Some(name.clone());
        } else if name == WARNINGS_ENTRY {
            entries.warnings = Some(name.clone());
        } else if name.starts_with(RESOURCES_PREFIX) {
            resource_entries.push(name.clone());
        } else if is_session_entry_v3(name) {
            sessions.push(SessionEntryPlan {
                entry: name.clone(),
                hint_id: decode_session_hint(name),
            });
        } else if is_session_entry_v2(name) {
            v2_sessions.push(name.clone());
        } else {
            unknown_entries.push(name.clone());
        }
    }

    let plan = ArchivePlan {
        format,
        mode: if is_v3 { "v3" } else { "v2" },
        supported,
        format_version: version,
        format_version_label: version
            .map(|value| value.to_string())
            .unwrap_or_else(|| "?".to_string()),
        layout: layout.clone(),
        layout_label: layout.unwrap_or_else(|| "?".to_string()),
        sessions,
        v2_sessions,
        entries,
        resource_entries,
        unknown_entries,
    };
    serde_json::to_string(&plan).ok()
}

// ---------------------------------------------------------------------------
// Resource entry resolution
// ---------------------------------------------------------------------------

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ResourceInput {
    id: String,
    path: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ResolveRequest {
    entries: Vec<String>,
    resources: Vec<ResourceInput>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ResourceResolution {
    entry: Option<String>,
    matched_by: Option<&'static str>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ResolveOutput {
    resolved: BTreeMap<String, ResourceResolution>,
}

fn percent_decode_lossy(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut index = 0;
    while index < bytes.len() {
        if bytes[index] == b'%' && index + 2 < bytes.len() {
            if let (Some(high), Some(low)) =
                (hex_digit(bytes[index + 1]), hex_digit(bytes[index + 2]))
            {
                out.push(high * 16 + low);
                index += 3;
                continue;
            }
        }
        out.push(bytes[index]);
        index += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn strip_file_url(mut text: &str) -> &str {
    if text.len() >= 5 && text.as_bytes()[..5].eq_ignore_ascii_case(b"file:") {
        text = &text[5..];
        if let Some(rest) = text.strip_prefix("//") {
            if rest.starts_with('/') {
                // file:///abs/path -> /abs/path
                text = rest;
            } else if let Some(slash) = rest.find('/') {
                let host = &rest[..slash];
                // file://localhost/path -> /path; other "hosts" may just be the
                // first path segment of a relative `file://resources/...` URL,
                // so keep them for exact / suffix matching.
                text = if host.eq_ignore_ascii_case("localhost") {
                    &rest[slash..]
                } else {
                    rest
                };
            } else {
                text = rest;
            }
        }
    }
    text
}

/// Normalize a resource path into a probable ZIP entry name:
/// strip `file:` scheme (case-insensitive), percent-decode (invalid `%xx` kept
/// literally, invalid UTF-8 replaced), map `\` to `/`, collapse repeated `/`,
/// and strip leading `/` / `./`. Query/fragment and `..` are not interpreted;
/// exact matching is always attempted before this normalization.
fn normalize_resource_path(path: &str) -> String {
    let text = strip_file_url(path.trim());
    let decoded = percent_decode_lossy(text);
    let mut collapsed = String::with_capacity(decoded.len());
    let mut previous_slash = false;
    for ch in decoded.chars() {
        let ch = if ch == '\\' { '/' } else { ch };
        if ch == '/' {
            if previous_slash {
                continue;
            }
            previous_slash = true;
        } else {
            previous_slash = false;
        }
        collapsed.push(ch);
    }
    let mut trimmed: &str = collapsed.as_str();
    loop {
        if let Some(rest) = trimmed.strip_prefix("./") {
            trimmed = rest;
        } else if let Some(rest) = trimmed.strip_prefix('/') {
            trimmed = rest;
        } else {
            break;
        }
    }
    trimmed.to_string()
}

/// Longest entry-name suffix of `normalized` at a `/` boundary. A suffix that
/// is not preceded by `/` (e.g. `xresources/...`) never matches.
fn suffix_match(normalized: &str, entries: &[String], case_insensitive: bool) -> Option<String> {
    let needle = if case_insensitive {
        normalized.to_ascii_lowercase()
    } else {
        normalized.to_string()
    };
    let needle_bytes = needle.as_bytes();
    let mut best: Option<(usize, usize)> = None; // (suffix length, entry index)
    for (index, entry) in entries.iter().enumerate() {
        if entry.is_empty() {
            continue;
        }
        let candidate = if case_insensitive {
            entry.to_ascii_lowercase()
        } else {
            entry.clone()
        };
        let candidate_bytes = candidate.as_bytes();
        if needle_bytes.len() <= candidate_bytes.len() || !needle.ends_with(&candidate) {
            continue;
        }
        let boundary = needle_bytes.len() - candidate_bytes.len() - 1;
        if needle_bytes[boundary] != b'/' {
            continue;
        }
        if best.map_or(true, |(length, _)| candidate_bytes.len() > length) {
            best = Some((candidate_bytes.len(), index));
        }
    }
    best.map(|(_, index)| entries[index].clone())
}

fn resolve_one(path: &str, entries: &[String]) -> Option<(String, &'static str)> {
    // 1. Existing behavior: the exact path from the index / manifest.
    if let Some(entry) = entries.iter().find(|entry| entry.as_str() == path) {
        return Some((entry.clone(), "exact"));
    }
    let normalized = normalize_resource_path(path);
    // 2. Tolerant normalized path (file URL, percent escapes, separators, ./).
    if let Some(entry) = entries.iter().find(|entry| entry.as_str() == normalized) {
        return Some((entry.clone(), "normalized"));
    }
    // 3. file URL that embeds an absolute local path: longest entry suffix.
    if let Some(entry) = suffix_match(&normalized, entries, false) {
        return Some((entry, "suffix"));
    }
    // 4. ASCII case-insensitive variants (ZIP names are case-sensitive).
    if let Some(entry) = entries.iter().find(|entry| entry.eq_ignore_ascii_case(path)) {
        return Some((entry.clone(), "caseInsensitive"));
    }
    if let Some(entry) = entries
        .iter()
        .find(|entry| entry.eq_ignore_ascii_case(&normalized))
    {
        return Some((entry.clone(), "normalizedCaseInsensitive"));
    }
    if let Some(entry) = suffix_match(&normalized, entries, true) {
        return Some((entry, "suffixCaseInsensitive"));
    }
    None
}

/// Resolve resource `path` values to actual ZIP entry names.
///
/// Request: `{entries: ["resources/000000.png", ...], resources: [{id, path}]}`.
/// Output: `{resolved: {id: {entry: string|null, matchedBy: string|null}}}`.
/// Duplicate ids keep the last declaration; unresolved paths yield null entry.
/// `matchedBy` is one of `exact`, `normalized`, `suffix`, `caseInsensitive`,
/// `normalizedCaseInsensitive`, `suffixCaseInsensitive` or null.
pub fn resolve_resources(request_json: &str) -> Option<String> {
    let request: ResolveRequest = parse_request(request_json)?;
    let entries: Vec<String> = request
        .entries
        .into_iter()
        .filter(|name| !name.is_empty() && !name.ends_with('/'))
        .collect();
    let mut resolved: BTreeMap<String, ResourceResolution> = BTreeMap::new();
    for resource in request.resources {
        let resolution = match resolve_one(&resource.path, &entries) {
            Some((entry, matched_by)) => ResourceResolution {
                entry: Some(entry),
                matched_by: Some(matched_by),
            },
            None => ResourceResolution {
                entry: None,
                matched_by: None,
            },
        };
        resolved.insert(resource.id, resolution);
    }
    serde_json::to_string(&ResolveOutput { resolved }).ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn plan_value(request: Value) -> Value {
        let raw = plan_archive(&request.to_string()).expect("archive plan");
        serde_json::from_str(&raw).expect("archive plan JSON")
    }

    fn resolve_value(request: Value) -> Value {
        let raw = resolve_resources(&request.to_string()).expect("resource plan");
        serde_json::from_str(&raw).expect("resource plan JSON")
    }

    fn v3_manifest() -> Value {
        json!({
            "format": "chatbox-backup",
            "formatVersion": 3,
            "layout": "rows",
            "archiveId": "fixture"
        })
    }

    #[test]
    fn manifest_matching_versions_and_labels_match_the_old_gate() {
        let v3 = plan_value(json!({"manifest": v3_manifest(), "entries": []}));
        assert_eq!(v3["format"], json!("chatbox-backup"));
        assert_eq!(v3["mode"], json!("v3"));
        assert_eq!(v3["supported"], json!(true));
        assert_eq!(v3["formatVersion"], json!(3));
        assert_eq!(v3["formatVersionLabel"], json!("3"));
        assert_eq!(v3["layout"], json!("rows"));
        assert_eq!(v3["layoutLabel"], json!("rows"));

        // layout == "rows" alone routes to V3, but version must be exactly 3.
        let rows_only = plan_value(json!({"manifest": {"layout": "rows"}, "entries": []}));
        assert_eq!(rows_only["mode"], json!("v3"));
        assert_eq!(rows_only["supported"], json!(false));
        assert_eq!(rows_only["formatVersion"], Value::Null);
        assert_eq!(rows_only["formatVersionLabel"], json!("?"));
        assert_eq!(rows_only["layoutLabel"], json!("rows"));

        // version >= 3 routes to V3; version 4 is unsupported with exact labels.
        let future = plan_value(json!({
            "manifest": {"format": "chatbox-backup", "formatVersion": 4, "layout": "rows"},
            "entries": []
        }));
        assert_eq!(future["mode"], json!("v3"));
        assert_eq!(future["supported"], json!(false));
        assert_eq!(future["formatVersionLabel"], json!("4"));
        assert_eq!(future["layoutLabel"], json!("rows"));

        // version 3 + unknown layout: the old Kotlin `matches` still said V3.
        let flat = plan_value(json!({
            "manifest": {"format": "chatbox-backup", "formatVersion": 3, "layout": "flat"},
            "entries": []
        }));
        assert_eq!(flat["mode"], json!("v3"));
        assert_eq!(flat["supported"], json!(false));
        assert_eq!(flat["formatVersionLabel"], json!("3"));
        assert_eq!(flat["layoutLabel"], json!("flat"));

        // V2 (or no version/layout) stays on the legacy path.
        let v2 = plan_value(json!({
            "manifest": {"format": "chatbox-backup", "formatVersion": 2, "layout": "rows2"},
            "entries": []
        }));
        assert_eq!(v2["mode"], json!("v2"));
        assert_eq!(v2["supported"], json!(false));
        assert_eq!(v2["formatVersionLabel"], json!("2"));
        assert_eq!(v2["layoutLabel"], json!("rows2"));

        let empty = plan_value(json!({"manifest": {}, "entries": []}));
        assert_eq!(empty["format"], Value::Null);
        assert_eq!(empty["mode"], json!("v2"));
        assert_eq!(empty["supported"], json!(false));
        assert_eq!(empty["formatVersionLabel"], json!("?"));
        assert_eq!(empty["layoutLabel"], json!("?"));

        // Numeric string version is accepted like Kotlin intField; 3.0 is not.
        let stringy = plan_value(json!({
            "manifest": {"formatVersion": "3", "layout": "rows"},
            "entries": []
        }));
        assert_eq!(stringy["formatVersion"], json!(3));
        assert_eq!(stringy["mode"], json!("v3"));
        assert_eq!(stringy["supported"], json!(true));
        let floaty = plan_value(json!({
            "manifest": {"formatVersion": 3.0, "layout": "rows"},
            "entries": []
        }));
        assert_eq!(floaty["formatVersion"], Value::Null);
        assert_eq!(floaty["mode"], json!("v3"));
        assert_eq!(floaty["supported"], json!(false));
        assert_eq!(floaty["formatVersionLabel"], json!("?"));
    }

    #[test]
    fn entries_are_classified_and_v3_session_entries_are_decoded() {
        let entries = [
            "manifest.json",
            "settings.json",
            "copilots.json",
            "session-settings.json",
            "resources.jsonl",
            "sessions/s1.jsonl",
            "sessions/%E4%B8%AD%E6%96%87.jsonl",
            "sessions/a%2Fb.jsonl",
            "sessions/%ZZ.jsonl",
            "sessions/%2.jsonl",
            "sessions/.jsonl",
            "sessions/nested/x.jsonl",
            "sessions/legacy.json",
            "sessions/sub/session.json",
            "resources/000000.png",
            "resources/sub/000001.bin",
            "complete.json",
            "warnings.jsonl",
            "readme.txt",
            "sessions/",
        ];
        let plan = plan_value(json!({"manifest": v3_manifest(), "entries": entries}));

        assert_eq!(
            plan["sessions"],
            json!([
                {"entry": "sessions/s1.jsonl", "hintId": "s1"},
                {"entry": "sessions/%E4%B8%AD%E6%96%87.jsonl", "hintId": "中文"},
                {"entry": "sessions/a%2Fb.jsonl", "hintId": "a/b"},
                {"entry": "sessions/%ZZ.jsonl", "hintId": null},
                {"entry": "sessions/%2.jsonl", "hintId": null},
                {"entry": "sessions/.jsonl", "hintId": null}
            ])
        );
        assert_eq!(
            plan["v2Sessions"],
            json!(["sessions/legacy.json", "sessions/sub/session.json"])
        );
        assert_eq!(
            plan["entries"],
            json!({
                "manifest": "manifest.json",
                "resources": "resources.jsonl",
                "copilots": "copilots.json",
                "settings": "settings.json",
                "sessionSettings": "session-settings.json",
                "complete": "complete.json",
                "warnings": "warnings.jsonl"
            })
        );
        assert_eq!(
            plan["resourceEntries"],
            json!(["resources/000000.png", "resources/sub/000001.bin"])
        );
        assert_eq!(
            plan["unknownEntries"],
            json!(["sessions/nested/x.jsonl", "readme.txt"])
        );
    }

    #[test]
    fn session_hint_keeps_plus_literals_and_lossy_utf8_like_kotlin_decode_to_string() {
        // `+` is not a space; lowercase and uppercase hex are both accepted.
        assert_eq!(
            decode_session_hint("sessions/a+b%2fc.jsonl").as_deref(),
            Some("a+b/c")
        );
        // Invalid UTF-8 bytes decode with U+FFFD replacement (Kotlin decodeToString).
        assert_eq!(
            decode_session_hint("sessions/%FF.jsonl").as_deref(),
            Some("\u{FFFD}")
        );
        assert_eq!(decode_session_hint("sessions/s1.json"), None);
        assert_eq!(decode_session_hint("sessions/a/b.jsonl"), None);
        assert_eq!(decode_session_hint("sessions/%E4%B8.jsonl").as_deref(), Some("\u{FFFD}"));
    }

    #[test]
    fn archive_plan_handles_missing_entries_and_rejects_malformed_requests() {
        let plan = plan_value(json!({"manifest": v3_manifest()}));
        assert_eq!(plan["entries"]["manifest"], Value::Null);
        assert_eq!(plan["sessions"], json!([]));
        assert_eq!(plan["v2Sessions"], json!([]));
        assert_eq!(plan["resourceEntries"], json!([]));
        assert_eq!(plan["unknownEntries"], json!([]));

        assert_eq!(plan_archive("not json"), None);
        assert_eq!(plan_archive("[]"), None);
        assert_eq!(plan_archive(r#"{"entries": []}"#), None); // missing manifest
        assert_eq!(
            plan_archive(&json!({"manifest": [], "entries": []}).to_string()),
            None
        );
        assert_eq!(
            plan_archive(&json!({"manifest": {}, "entries": "manifest.json"}).to_string()),
            None
        );
        assert_eq!(
            plan_archive(&json!({"manifest": {}, "entries": [1]}).to_string()),
            None
        );
    }

    #[test]
    fn resource_resolution_prefers_exact_then_normalized_then_suffix_then_case() {
        let entries = [
            "resources/000000.png",
            "resources/000001.jpg",
            "resources/000002.webp",
            "resources/sub/000003.png",
            "resources/100%.png",
            "sessions/s1.jsonl",
            "resources/",
        ];
        let request = json!({
            "entries": entries,
            "resources": [
                {"id": "exact", "path": "resources/000001.jpg"},
                {"id": "fileUrl", "path": "file:///resources/000001.jpg"},
                {"id": "fileUpper", "path": "FILE:///resources/000002.webp"},
                {"id": "fileLocalhost", "path": "file://localhost/resources/000002.webp"},
                {"id": "fileRelative", "path": "file://resources/000001.jpg"},
                {"id": "percentSep", "path": "resources%2F000000.png"},
                {"id": "percentName", "path": "resources/000001%2Ejpg"},
                {"id": "backslash", "path": "resources\\000002.webp"},
                {"id": "dots", "path": "./resources//000000.png"},
                {"id": "percentLiteral", "path": "resources/100%25.png"},
                {"id": "literalPercentExact", "path": "resources/100%.png"},
                {"id": "caseExact", "path": "RESOURCES/000000.PNG"},
                {"id": "caseNormalized", "path": "file:///Resources/000001.JPG"},
                {"id": "suffix", "path": "file:///home/user/export/resources/sub/000003.png"},
                {"id": "suffixCase", "path": "file:///home/Resources/000001.JPG"},
                {"id": "invalidEncoding", "path": "resources/%ZZ/000000.png"},
                {"id": "missing", "path": "resources/999999.png"},
                {"id": "blank", "path": "   "},
                {"id": "noBoundary", "path": "xresources/000000.png"},
                {"id": "dirNotFile", "path": "resources"}
            ]
        });
        let resolved = resolve_value(request)["resolved"].clone();
        let expect = |id: &str, entry: Value, matched_by: Value| {
            assert_eq!(
                resolved[id],
                json!({"entry": entry, "matchedBy": matched_by}),
                "resolution for {id}"
            );
        };
        expect("exact", json!("resources/000001.jpg"), json!("exact"));
        expect("fileUrl", json!("resources/000001.jpg"), json!("normalized"));
        expect("fileUpper", json!("resources/000002.webp"), json!("normalized"));
        expect("fileLocalhost", json!("resources/000002.webp"), json!("normalized"));
        expect("fileRelative", json!("resources/000001.jpg"), json!("normalized"));
        expect("percentSep", json!("resources/000000.png"), json!("normalized"));
        expect("percentName", json!("resources/000001.jpg"), json!("normalized"));
        expect("backslash", json!("resources/000002.webp"), json!("normalized"));
        expect("dots", json!("resources/000000.png"), json!("normalized"));
        expect("percentLiteral", json!("resources/100%.png"), json!("normalized"));
        expect("literalPercentExact", json!("resources/100%.png"), json!("exact"));
        expect("caseExact", json!("resources/000000.png"), json!("caseInsensitive"));
        expect("caseNormalized", json!("resources/000001.jpg"), json!("normalizedCaseInsensitive"));
        expect("suffix", json!("resources/sub/000003.png"), json!("suffix"));
        expect(
            "suffixCase",
            json!("resources/000001.jpg"),
            json!("suffixCaseInsensitive"),
        );
        expect("invalidEncoding", Value::Null, Value::Null);
        expect("missing", Value::Null, Value::Null);
        expect("blank", Value::Null, Value::Null);
        expect("noBoundary", Value::Null, Value::Null);
        expect("dirNotFile", Value::Null, Value::Null);
    }

    #[test]
    fn resource_resolution_picks_the_longest_suffix_and_last_duplicate_id() {
        let entries = [
            "resources/sub/000003.png",
            "sub/000003.png",
            "resources/000003.png",
        ];
        let resolved = resolve_value(json!({
            "entries": entries,
            "resources": [
                {"id": "dup", "path": "file:///abs/resources/000003.png"},
                {"id": "dup", "path": "file:///abs/resources/sub/000003.png"}
            ]
        }))["resolved"]
            .clone();
        // Last duplicate id wins (the longer / more specific entry).
        assert_eq!(
            resolved["dup"],
            json!({"entry": "resources/sub/000003.png", "matchedBy": "suffix"})
        );

        assert_eq!(resolve_resources("not json"), None);
        assert_eq!(resolve_resources("[]"), None);
        assert_eq!(
            resolve_resources(&json!({"entries": [], "resources": "bad"}).to_string()),
            None
        );
        assert_eq!(
            resolve_resources(&json!({"entries": [], "resources": [{"id": "x"}]}).to_string()),
            None
        );
        // Missing lists are valid empty inputs.
        let empty = resolve_value(json!({}));
        assert_eq!(empty, json!({"resolved": {}}));
    }

    #[test]
    fn file_url_authority_and_prefix_are_stripped_but_other_schemes_are_not() {
        assert_eq!(normalize_resource_path("file:///a/b.png"), "a/b.png");
        assert_eq!(normalize_resource_path("file://localhost/a/b.png"), "a/b.png");
        assert_eq!(normalize_resource_path("file://a/b.png"), "a/b.png");
        assert_eq!(normalize_resource_path("file:/a/b.png"), "a/b.png");
        assert_eq!(normalize_resource_path("file:a/b.png"), "a/b.png");
        assert_eq!(normalize_resource_path("FILE:///a//b\\c.png"), "a/b/c.png");
        assert_eq!(normalize_resource_path("resources\\a.png"), "resources/a.png");
        // A bare absolute path normalizes without a leading slash.
        assert_eq!(normalize_resource_path("/resources/a.png"), "resources/a.png");
        assert_eq!(normalize_resource_path("resources/a.png"), "resources/a.png");
    }
}
