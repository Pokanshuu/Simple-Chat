//! Frozen agent-session contract codec (migrated from data/AgentSession.kt).
//!
//! Business owned by Rust: schema version (1), canonical encode, validation of
//! persisted snapshots with three distinct outcomes (`legacy`, `valid`,
//! `invalid` + reason), unknown-key tolerance, and default empty tool set.
//! Kotlin keeps the `AgentSessionSnapshot` value type and maps the parse result
//! to its sealed `AgentSessionRead` interface.

use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

pub const SCHEMA_VERSION: i32 = 1;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AgentSessionSnapshot {
    #[serde(default = "default_schema_version")]
    pub schema_version: i32,
    pub provider_id: String,
    pub model_id: String,
    pub api_style_id: String,
    #[serde(default)]
    pub enabled_tool_ids: BTreeSet<String>,
    #[serde(default)]
    pub created_at: i64,
}

fn default_schema_version() -> i32 {
    SCHEMA_VERSION
}

impl AgentSessionSnapshot {
    pub fn allows(&self, tool_id: &str) -> bool {
        self.enabled_tool_ids.contains(tool_id)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "lowercase")]
pub enum AgentSessionRead {
    Legacy,
    Valid { snapshot: AgentSessionSnapshot },
    Invalid { reason: String },
}

/// Canonical encode always writes schemaVersion=1 and an explicit (possibly
/// empty) enabledToolIds array. Request must deserialize as a snapshot; missing
/// required identity fields fail.
pub fn encode_snapshot_at(request_json: &str, now_millis: i64) -> Option<String> {
    let mut value: serde_json::Value = serde_json::from_str(request_json).ok()?;
    let object = value.as_object_mut()?;
    object
        .entry("createdAt")
        .or_insert_with(|| serde_json::json!(now_millis));
    let mut snapshot: AgentSessionSnapshot = serde_json::from_value(value).ok()?;
    snapshot.schema_version = SCHEMA_VERSION;
    serde_json::to_string(&snapshot).ok()
}

/// Pure compatibility wrapper: missing `createdAt` defaults to 0. Hosts that
/// need the old "current time" default pass their clock to `*_at`.
pub fn encode_snapshot(request_json: &str) -> Option<String> {
    encode_snapshot_at(request_json, 0)
}

/// Parse a persisted contract column. Blank/null → Legacy. Malformed JSON,
/// non-objects, missing schemaVersion, non-integer or non-1 versions, missing
/// identity fields, wrong field types → Invalid(reason). Unknown keys ignored.
pub fn parse_agent_session_at(value: &str, now_millis: i64) -> AgentSessionRead {
    if value.trim().is_empty() {
        return AgentSessionRead::Legacy;
    }
    let Ok(element) = serde_json::from_str::<serde_json::Value>(value) else {
        return AgentSessionRead::Invalid { reason: "malformed_json".into() };
    };
    let Some(object) = element.as_object() else {
        return AgentSessionRead::Invalid { reason: "not_a_json_object".into() };
    };
    let Some(version) = object.get("schemaVersion") else {
        return AgentSessionRead::Invalid { reason: "missing_schema_version".into() };
    };
    let Some(number) = version.as_i64().filter(|_| version.is_number() && !version.is_f64()) else {
        return AgentSessionRead::Invalid { reason: "invalid_schema_version".into() };
    };
    if number != SCHEMA_VERSION as i64 {
        return AgentSessionRead::Invalid {
            reason: format!("unsupported_schema_version:{number}"),
        };
    }
    let mut element = element;
    if let Some(object) = element.as_object_mut() {
        object
            .entry("createdAt")
            .or_insert_with(|| serde_json::json!(now_millis));
    }
    match serde_json::from_value::<AgentSessionSnapshot>(element) {
        Ok(snapshot) => AgentSessionRead::Valid { snapshot },
        Err(_) => AgentSessionRead::Invalid { reason: "invalid_snapshot".into() },
    }
}

/// Pure compatibility wrapper: missing `createdAt` defaults to 0.
pub fn parse_agent_session(value: &str) -> AgentSessionRead {
    parse_agent_session_at(value, 0)
}

pub fn parse_result_json_at(value: &str, now_millis: i64) -> String {
    serde_json::to_string(&parse_agent_session_at(value, now_millis)).unwrap_or_else(|_| {
        r#"{"status":"invalid","reason":"invalid_snapshot"}"#.to_string()
    })
}

/// Pure compatibility wrapper: missing `createdAt` defaults to 0.
pub fn parse_result_json(value: &str) -> String {
    parse_result_json_at(value, 0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn valid() -> AgentSessionSnapshot {
        AgentSessionSnapshot {
            schema_version: 1,
            provider_id: "DEEPSEEK".into(),
            model_id: "deepseek-flash".into(),
            api_style_id: "ANTHROPIC".into(),
            enabled_tool_ids: BTreeSet::from([
                "web_search".to_string(),
                "image_generation".to_string(),
                "cross_chat_memory".to_string(),
            ]),
            created_at: 1_700_000_000_000,
        }
    }

    #[test]
    fn encode_roundtrip_and_defaults() {
        let encoded = encode_snapshot(&serde_json::to_string(&valid()).unwrap()).unwrap();
        assert!(encoded.contains(r#""schemaVersion":1"#));
        let parsed = parse_agent_session(&encoded);
        assert_eq!(parsed, AgentSessionRead::Valid { snapshot: valid() });
        let minimal = r#"{"providerId":"P","modelId":"M","apiStyleId":"OPENAI","createdAt":7}"#;
        let encoded_min = encode_snapshot(minimal).unwrap();
        assert!(encoded_min.contains(r#""schemaVersion":1"#));
        assert!(encoded_min.contains(r#""enabledToolIds":[]"#));
        match parse_agent_session(&encoded_min) {
            AgentSessionRead::Valid { snapshot } => {
                assert!(snapshot.enabled_tool_ids.is_empty());
                assert_eq!(snapshot.created_at, 7);
                assert!(!snapshot.allows("web_search"));
            }
            other => panic!("expected valid, got {other:?}"),
        }
    }

    #[test]
    fn blank_is_legacy_and_malformed_is_invalid() {
        for raw in [None, Some(""), Some(" "), Some("\t\n ")] {
            let value = raw.unwrap_or("");
            assert_eq!(parse_agent_session(value), AgentSessionRead::Legacy);
        }
        for raw in ["{", "{not json}", "not json at all", "null", "[]", "[{}]", "\"text\"", "42", "true"] {
            assert!(matches!(parse_agent_session(raw), AgentSessionRead::Invalid { .. }), "{raw}");
        }
    }

    #[test]
    fn identity_types_and_explicit_schema_one_are_validated() {
        let full = r#"{"schemaVersion":1,"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","enabledToolIds":["web_search","image_generation","cross_chat_memory"],"createdAt":1700000000000}"#;
        for raw in [
            "{}",
            r#"{"schemaVersion":1}"#,
            &full.replace("\"providerId\":\"DEEPSEEK\",", ""),
            &full.replace("\"modelId\":\"deepseek-flash\",", ""),
            &full.replace("\"apiStyleId\":\"ANTHROPIC\",", ""),
            &full.replace("[\"web_search\",\"image_generation\",\"cross_chat_memory\"]", "\"web_search\""),
            &full.replace("[\"web_search\",\"image_generation\",\"cross_chat_memory\"]", "[1]"),
            &full.replace("1700000000000", "\"not-a-timestamp\""),
        ] {
            assert!(matches!(parse_agent_session(raw), AgentSessionRead::Invalid { .. }), "{raw}");
        }
        let unsupported = parse_agent_session(&full.replace("\"schemaVersion\":1", "\"schemaVersion\":2"));
        assert_eq!(
            unsupported,
            AgentSessionRead::Invalid { reason: "unsupported_schema_version:2".into() }
        );
        for bad in ["2", "0", "-1", "99", "\"1\"", "true", "1.5", "null"] {
            assert!(matches!(
                parse_agent_session(&full.replace("\"schemaVersion\":1", &format!("\"schemaVersion\":{bad}"))),
                AgentSessionRead::Invalid { .. }
            ), "{bad}");
        }
        let missing = full.replace("\"schemaVersion\":1,", "");
        assert!(matches!(parse_agent_session(&missing), AgentSessionRead::Invalid { reason } if reason == "missing_schema_version"));
    }

    #[test]
    fn valid_snapshot_parses_fields_tolerates_unknown_keys_and_defaults_tools() {
        let full = r#"{"schemaVersion":1,"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","enabledToolIds":["web_search","image_generation","cross_chat_memory"],"createdAt":1700000000000}"#;
        let with_unknown = full.replace('}', r#","futureField":{"nested":1}}"#);
        match parse_agent_session(&with_unknown) {
            AgentSessionRead::Valid { snapshot } => {
                assert_eq!(snapshot, valid());
                assert!(snapshot.allows("web_search"));
                assert!(!snapshot.allows("web_fetch"));
            }
            other => panic!("expected valid, got {other:?}"),
        }
        let omitted = r#"{"schemaVersion":1,"providerId":"P","modelId":"M","apiStyleId":"OPENAI","createdAt":5}"#;
        assert_eq!(
            parse_agent_session(omitted),
            AgentSessionRead::Valid {
                snapshot: AgentSessionSnapshot {
                    schema_version: 1,
                    provider_id: "P".into(),
                    model_id: "M".into(),
                    api_style_id: "OPENAI".into(),
                    enabled_tool_ids: BTreeSet::new(),
                    created_at: 5,
                }
            }
        );
    }
}
