//! ChatViewModel transient usage/optimistic-search state owned by Rust.
//!
//! Seventh slice of the ChatViewModel -> Rust migration:
//! - `lastUsage`: most recent real request usage (`promptTokens`,
//!   `completionTokens`, optional `cacheHitTokens`); Kotlin keeps the merge
//!   heuristic and only publishes the resulting numbers.
//! - `pendingSearchSwitch`: optimistic web-search switch intent
//!   (`profileId`, `enabled`, `writeId`) held until DataStore acknowledges it.
//!
//! Wire default:
//! `{"usagePromptTokens":null,"usageCompletionTokens":null,"usageCacheHitTokens":null,"pendingSearchSwitchProfileId":null,"pendingSearchSwitchEnabled":false,"pendingSearchSwitchWriteId":null}`.
//! Events (`type`, camelCase): `setUsage{promptTokens,completionTokens,cacheHitTokens}`,
//! `clearUsage`, `setPendingSearchSwitch{profileId,enabled,writeId}`,
//! `clearPendingSearchSwitch`, `reset`, `close`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatTransientState {
    pub usage_prompt_tokens: Option<u32>,
    pub usage_completion_tokens: Option<u32>,
    pub usage_cache_hit_tokens: Option<u32>,
    pub pending_search_switch_profile_id: Option<String>,
    pub pending_search_switch_enabled: bool,
    pub pending_search_switch_write_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatTransientEvent {
    SetUsage {
        #[serde(rename = "promptTokens")]
        prompt_tokens: u32,
        #[serde(rename = "completionTokens")]
        completion_tokens: u32,
        #[serde(rename = "cacheHitTokens")]
        cache_hit_tokens: Option<u32>,
    },
    ClearUsage,
    SetPendingSearchSwitch {
        #[serde(rename = "profileId")]
        profile_id: String,
        enabled: bool,
        #[serde(rename = "writeId")]
        write_id: String,
    },
    ClearPendingSearchSwitch,
    Reset,
    Close,
}

fn clean(value: Option<String>) -> Option<String> {
    value.filter(|text| !text.trim().is_empty())
}

impl ChatTransientState {
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        let mut state = serde_json::from_value::<Self>(serde_json::Value::Object(object))?;
        if state.usage_prompt_tokens.is_none() || state.usage_completion_tokens.is_none() {
            state.usage_prompt_tokens = None;
            state.usage_completion_tokens = None;
            state.usage_cache_hit_tokens = None;
        }
        state.pending_search_switch_profile_id = clean(state.pending_search_switch_profile_id);
        state.pending_search_switch_write_id = clean(state.pending_search_switch_write_id);
        if state.pending_search_switch_profile_id.is_none() {
            state.pending_search_switch_enabled = false;
            state.pending_search_switch_write_id = None;
        }
        Ok(state)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply_json(&self, json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatTransientEvent = serde_json::from_str(json)?;
        Ok(self.apply(&event))
    }

    pub fn apply(&self, event: &ChatTransientEvent) -> Self {
        let mut next = self.clone();
        match event {
            ChatTransientEvent::SetUsage { prompt_tokens, completion_tokens, cache_hit_tokens } => {
                next.usage_prompt_tokens = Some(*prompt_tokens);
                next.usage_completion_tokens = Some(*completion_tokens);
                next.usage_cache_hit_tokens = *cache_hit_tokens;
            }
            ChatTransientEvent::ClearUsage => {
                next.usage_prompt_tokens = None;
                next.usage_completion_tokens = None;
                next.usage_cache_hit_tokens = None;
            }
            ChatTransientEvent::SetPendingSearchSwitch { profile_id, enabled, write_id } => {
                match (clean(Some(profile_id.clone())), clean(Some(write_id.clone()))) {
                    (Some(profile), Some(write)) => {
                        next.pending_search_switch_profile_id = Some(profile);
                        next.pending_search_switch_enabled = *enabled;
                        next.pending_search_switch_write_id = Some(write);
                    }
                    _ => {
                        next.pending_search_switch_profile_id = None;
                        next.pending_search_switch_enabled = false;
                        next.pending_search_switch_write_id = None;
                    }
                }
            }
            ChatTransientEvent::ClearPendingSearchSwitch => {
                next.pending_search_switch_profile_id = None;
                next.pending_search_switch_enabled = false;
                next.pending_search_switch_write_id = None;
            }
            ChatTransientEvent::Reset | ChatTransientEvent::Close => next = Self::default(),
        }
        next
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(json: &str) -> ChatTransientEvent {
        serde_json::from_str(json).expect("event json")
    }

    #[test]
    fn default_wire_shape_is_stable() {
        assert_eq!(
            ChatTransientState::default().to_json().unwrap(),
            r#"{"usagePromptTokens":null,"usageCompletionTokens":null,"usageCacheHitTokens":null,"pendingSearchSwitchProfileId":null,"pendingSearchSwitchEnabled":false,"pendingSearchSwitchWriteId":null}"#
        );
    }

    #[test]
    fn usage_and_search_switch_events_round_trip() {
        let state = ChatTransientState::default()
            .apply(&event(
                r#"{"type":"setUsage","promptTokens":120,"completionTokens":45,"cacheHitTokens":80}"#,
            ))
            .apply(&event(
                r#"{"type":"setPendingSearchSwitch","profileId":"p1","enabled":true,"writeId":"w1"}"#,
            ));
        assert_eq!(state.usage_prompt_tokens, Some(120));
        assert_eq!(state.usage_completion_tokens, Some(45));
        assert_eq!(state.usage_cache_hit_tokens, Some(80));
        assert_eq!(state.pending_search_switch_profile_id.as_deref(), Some("p1"));
        assert!(state.pending_search_switch_enabled);
        assert_eq!(state.pending_search_switch_write_id.as_deref(), Some("w1"));
        let cleared = state
            .apply(&event(r#"{"type":"clearUsage"}"#))
            .apply(&event(r#"{"type":"clearPendingSearchSwitch"}"#));
        assert_eq!(cleared.usage_prompt_tokens, None);
        assert_eq!(cleared.pending_search_switch_profile_id, None);
        assert!(!cleared.pending_search_switch_enabled);
    }

    #[test]
    fn restore_cleans_orphans_and_ignores_unknown_fields() {
        let state = ChatTransientState::restore(
            r#"{"usagePromptTokens":10,"usageCompletionTokens":null,"usageCacheHitTokens":3,"pendingSearchSwitchProfileId":"  ","pendingSearchSwitchEnabled":true,"extra":1}"#,
        )
        .unwrap();
        assert_eq!(state.usage_prompt_tokens, None);
        assert_eq!(state.pending_search_switch_profile_id, None);
        assert!(!state.pending_search_switch_enabled);
        assert!(ChatTransientState::restore("[]").is_err());
        let reset = state.apply(&event(r#"{"type":"reset"}"#));
        assert_eq!(reset, ChatTransientState::default());
    }
}
