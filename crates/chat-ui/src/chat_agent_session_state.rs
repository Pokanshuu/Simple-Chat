//! Active conversation's frozen agent-session snapshot owned by Rust.
//!
//! Fourteenth ChatViewModel state slice: the nullable `agentSession` plus its
//! `agentSessionInvalid` diagnostic flag (previously in chat_flags_state) move
//! here together. Rust owns load/fail-closed/clear/set transitions; Kotlin only
//! asks the repository for the persisted column and logs the invalid reason.
//!
//! Wire default: `{"snapshot":null,"invalid":false,"reason":null}`.
//! Events (`type`, camelCase):
//! - `load{raw, providerId, modelId, apiStyleId, createdAt?}` — parse persisted
//!   column: legacy → snapshot=null/invalid=false; valid → snapshot=parsed;
//!   invalid → fail-closed empty-tool snapshot + invalid=true + reason.
//! - `failClosed{providerId, modelId, apiStyleId, createdAt?}` — temporary /
//!   load-failure freeze (invalid=false).
//! - `set{snapshot}` — install a freshly built snapshot.
//! - `clear` / `reset` / `close`.

use chat_runtime::agent_session::{
    parse_agent_session, AgentSessionRead, AgentSessionSnapshot, SCHEMA_VERSION,
};
use serde::{Deserialize, Serialize};
use std::time::{SystemTime, UNIX_EPOCH};

fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn fail_closed(provider_id: String, model_id: String, api_style_id: String, created_at: Option<i64>) -> AgentSessionSnapshot {
    AgentSessionSnapshot {
        schema_version: SCHEMA_VERSION,
        provider_id,
        model_id,
        api_style_id,
        enabled_tool_ids: Default::default(),
        created_at: created_at.unwrap_or_else(now_millis),
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatAgentSessionState {
    pub snapshot: Option<AgentSessionSnapshot>,
    pub invalid: bool,
    pub reason: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatAgentSessionEvent {
    #[serde(rename_all = "camelCase")]
    Load {
        raw: String,
        provider_id: String,
        model_id: String,
        api_style_id: String,
        #[serde(default)]
        created_at: Option<i64>,
    },
    #[serde(rename_all = "camelCase")]
    FailClosed {
        provider_id: String,
        model_id: String,
        api_style_id: String,
        #[serde(default)]
        created_at: Option<i64>,
    },
    Set { snapshot: AgentSessionSnapshot },
    Clear,
    Reset,
    Close,
}

impl ChatAgentSessionState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object))
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatAgentSessionEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatAgentSessionEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatAgentSessionEvent::Load { raw, provider_id, model_id, api_style_id, created_at } => {
                match parse_agent_session(raw) {
                    AgentSessionRead::Legacy => next = Self::default(),
                    AgentSessionRead::Valid { snapshot } => {
                        next = Self {
                            snapshot: Some(snapshot),
                            invalid: false,
                            reason: None,
                        };
                    }
                    AgentSessionRead::Invalid { reason } => {
                        next = Self {
                            snapshot: Some(fail_closed(
                                provider_id.clone(),
                                model_id.clone(),
                                api_style_id.clone(),
                                *created_at,
                            )),
                            invalid: true,
                            reason: Some(reason),
                        };
                    }
                }
            }
            ChatAgentSessionEvent::FailClosed { provider_id, model_id, api_style_id, created_at } => {
                next = Self {
                    snapshot: Some(fail_closed(
                        provider_id.clone(),
                        model_id.clone(),
                        api_style_id.clone(),
                        *created_at,
                    )),
                    invalid: false,
                    reason: None,
                };
            }
            ChatAgentSessionEvent::Set { snapshot } => {
                next = Self {
                    snapshot: Some(snapshot.clone()),
                    invalid: false,
                    reason: None,
                };
            }
            ChatAgentSessionEvent::Clear | ChatAgentSessionEvent::Reset | ChatAgentSessionEvent::Close => {
                next = Self::default();
            }
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeSet;

    fn event(json: &str) -> ChatAgentSessionEvent {
        serde_json::from_str(json).expect("event json")
    }

    const VALID: &str = r#"{"schemaVersion":1,"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","enabledToolIds":["web_search"],"createdAt":1700000000000}"#;

    #[test]
    fn default_wire_is_null_snapshot_not_invalid() {
        let state = ChatAgentSessionState::default();
        assert_eq!(state.to_json().unwrap(), r#"{"snapshot":null,"invalid":false,"reason":null}"#);
        assert!(state.snapshot.is_none());
        assert!(!state.invalid);
    }

    #[test]
    fn load_routes_legacy_valid_and_invalid_with_fail_closed() {
        let base = ChatAgentSessionState::default();
        let legacy = base.apply(&event(
            r#"{"type":"load","raw":"  ","providerId":"DEEPSEEK","modelId":"m","apiStyleId":"OPENAI","createdAt":9}"#,
        ));
        assert_eq!(legacy, ChatAgentSessionState::default());

        let valid = base.apply(&event(&format!(
            r#"{{"type":"load","raw":{VALID_JSON},"providerId":"P","modelId":"M","apiStyleId":"OPENAI","createdAt":9}}"#,
            VALID_JSON = serde_json::to_string(VALID).unwrap()
        )));
        assert!(!valid.invalid);
        assert_eq!(valid.snapshot.as_ref().unwrap().enabled_tool_ids, BTreeSet::from(["web_search".to_string()]));
        assert_eq!(valid.snapshot.as_ref().unwrap().created_at, 1_700_000_000_000);

        let invalid = base.apply(&event(&format!(
            r#"{{"type":"load","raw":{BAD_JSON},"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","createdAt":42}}"#,
            BAD_JSON = serde_json::to_string(r#"{"schemaVersion":2}"#).unwrap()
        )));
        assert!(invalid.invalid);
        assert_eq!(invalid.reason.as_deref(), Some("unsupported_schema_version:2"));
        let snap = invalid.snapshot.as_ref().unwrap();
        assert!(snap.enabled_tool_ids.is_empty());
        assert_eq!(snap.provider_id, "DEEPSEEK");
        assert_eq!(snap.model_id, "deepseek-flash");
        assert_eq!(snap.api_style_id, "ANTHROPIC");
        assert_eq!(snap.created_at, 42);
    }

    #[test]
    fn fail_closed_set_and_clear_transitions() {
        let base = ChatAgentSessionState::default();
        let frozen = base.apply(&event(
            r#"{"type":"failClosed","providerId":"DEEPSEEK","modelId":"m","apiStyleId":"OPENAI","createdAt":7}"#,
        ));
        assert!(!frozen.invalid);
        assert!(frozen.snapshot.as_ref().unwrap().enabled_tool_ids.is_empty());
        assert_eq!(frozen.snapshot.as_ref().unwrap().created_at, 7);

        let set = base.apply(&event(
            r#"{"type":"set","snapshot":{"schemaVersion":1,"providerId":"P","modelId":"M","apiStyleId":"OPENAI","enabledToolIds":[],"createdAt":8}}"#,
        ));
        assert!(set.snapshot.is_some());
        assert!(!set.invalid);
        assert_eq!(set.apply(&event(r#"{"type":"clear"}"#)), ChatAgentSessionState::default());
        assert_eq!(
            ChatAgentSessionState::restore(r#"{"snapshot":null,"invalid":true,"reason":"malformed_json"}"#)
                .unwrap()
                .reason
                .as_deref(),
            Some("malformed_json")
        );
    }
}
