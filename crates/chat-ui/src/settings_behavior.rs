//! SettingsStore behavior/display toggles (Round 185).
//!
//! Rust owns the remaining single-key/coupled behavior writes: thinking display
//! policy plus its legacy `auto_collapse_thinking` mirror, compact/cross-chat
//! clamps, TTS voice clearing, read/search/notice flags and the comma-joined
//! removed-preset list. Kotlin only marshals scalar inputs and applies patches.

use crate::settings_profile_state::{finish, Work};
use crate::thinking_display::{effective_after, ThinkingAfter, ThinkingDuring, ThinkingPolicy};
use serde::Deserialize;
use serde_json::{Map, Value};
use std::collections::HashSet;

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct BehaviorRequest {
    op: String,
    prefs: Map<String, Value>,
    value: Option<Value>,
    name: Option<String>,
    label: Option<String>,
    preset_id: Option<String>,
    word: Option<String>,
    old_word: Option<String>,
    new_word: Option<String>,
}

fn bool_value(request: &BehaviorRequest) -> Option<bool> {
    request.value.as_ref()?.as_bool()
}

fn string_value(request: &BehaviorRequest) -> Option<String> {
    request.value.as_ref()?.as_str().map(str::to_string)
}

fn int_value(request: &BehaviorRequest) -> Option<i64> {
    request.value.as_ref()?.as_i64()
}

fn write_thinking_display(work: &mut Work, policy: &ThinkingPolicy) -> Option<()> {
    let mirror_collapse = effective_after(policy.expand, policy.after) == ThinkingAfter::Collapse;
    work.set_string("thinking_display", serde_json::to_string(policy).ok()?);
    work.set_bool("auto_collapse_thinking", mirror_collapse);
    Some(())
}

fn loading_words(prefs: &Map<String, Value>) -> Vec<String> {
    let parsed: Vec<String> = prefs
        .get("loading_words")
        .and_then(Value::as_str)
        .and_then(|raw| serde_json::from_str(raw).ok())
        .unwrap_or_default();
    let mut seen = HashSet::new();
    parsed
        .into_iter()
        .filter(|word| !word.trim().is_empty())
        .filter(|word| seen.insert(word.clone()))
        .collect()
}

fn persist_loading_words(work: &mut Work, words: &[String]) -> Option<()> {
    if words.is_empty() {
        work.remove("loading_words", "string");
    } else {
        work.set_string("loading_words", serde_json::to_string(words).ok()?);
    }
    Some(())
}

/// Plan a behavior-settings command into typed DataStore patches.
pub fn plan(input_json: &str) -> Option<String> {
    let request: BehaviorRequest = serde_json::from_str(input_json).ok()?;
    let mut work = Work::new(&request.prefs);

    match request.op.as_str() {
        "setThinkingDisplay" => {
            let policy: ThinkingPolicy = serde_json::from_value(request.value.clone()?).ok()?;
            write_thinking_display(&mut work, &policy)?;
        }
        "setAutoCollapseThinking" => {
            let policy = if bool_value(&request)? {
                ThinkingPolicy {
                    expand: false,
                    during: ThinkingDuring::Full,
                    after: ThinkingAfter::Collapse,
                }
            } else {
                ThinkingPolicy {
                    expand: true,
                    during: ThinkingDuring::Partial,
                    after: ThinkingAfter::Expand,
                }
            };
            write_thinking_display(&mut work, &policy)?;
        }
        "setTimeAwareness" => work.set_bool("time_awareness", bool_value(&request)?),
        "setBanEnglishThinking" => work.set_bool("ban_english_thinking", bool_value(&request)?),
        "setAutoCompactThresholdPercent" => {
            work.set_int(
                "auto_compact_threshold_percent",
                int_value(&request)?.clamp(25, 100),
            );
        }
        "setHoldToTalk" => work.set_bool("hold_to_talk", bool_value(&request)?),
        "setCrossChatMemory" => work.set_bool("cross_chat_memory", bool_value(&request)?),
        "setCrossChatMemoryLimit" => {
            work.set_int("cross_chat_memory_limit", int_value(&request)?.clamp(1, 10));
        }
        "setDefaultMode" => work.set_string("default_mode", string_value(&request)?),
        "setLanguage" => work.set_string("language_id", string_value(&request)?),
        "setTtsVoice" => {
            let name = request.name?;
            let label = request.label?;
            if name.trim().is_empty() {
                work.remove("tts_voice_name", "string");
                work.remove("tts_voice_label", "string");
            } else {
                work.set_string("tts_voice_name", name);
                work.set_string("tts_voice_label", label);
            }
        }
        "setShowImageSkipNotice" => work.set_bool("show_image_skip_notice", bool_value(&request)?),
        "setSearchInactiveBranches" => {
            work.set_bool("search_inactive_branches", bool_value(&request)?);
        }
        "setSearchReasoning" => work.set_bool("search_reasoning", bool_value(&request)?),
        "setReadAloudEnabled" => work.set_bool("read_aloud_enabled", bool_value(&request)?),
        "setAutoReadAloud" => work.set_bool("auto_read_aloud", bool_value(&request)?),
        "muteRetrySkipNotice" => work.set_bool("show_retry_skip_notice", false),
        "setLoadingWordsUseThemeColor" => {
            work.set_bool("loading_words_use_theme_color", bool_value(&request)?);
        }
        "markPresetRemoved" => {
            let preset_id = request.preset_id?;
            let current = request
                .prefs
                .get("removed_preset_ids")
                .and_then(Value::as_str)
                .unwrap_or("");
            let mut ids: Vec<String> = current
                .split(',')
                .filter(|id| !id.trim().is_empty())
                .map(str::to_string)
                .collect();
            ids.push(preset_id);
            let mut seen = HashSet::new();
            ids.retain(|id| seen.insert(id.clone()));
            work.set_string("removed_preset_ids", ids.join(","));
        }
        "addLoadingWord" => {
            let word = request.word?;
            let mut words = loading_words(&request.prefs);
            if !word.trim().is_empty() && !words.contains(&word) {
                words.push(word);
            }
            persist_loading_words(&mut work, &words)?;
        }
        "renameLoadingWord" => {
            let old = request.old_word?;
            let new = request.new_word?;
            let mut words = loading_words(&request.prefs);
            if !old.trim().is_empty()
                && !new.trim().is_empty()
                && old != new
                && !words.contains(&new)
            {
                if let Some(position) = words.iter().position(|word| word == &old) {
                    words[position] = new;
                }
            }
            persist_loading_words(&mut work, &words)?;
        }
        "removeLoadingWord" => {
            let word = request.word?;
            let mut words = loading_words(&request.prefs);
            words.retain(|existing| existing != &word);
            persist_loading_words(&mut work, &words)?;
        }
        _ => return None,
    }
    finish(work)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn run(state: &mut Map<String, Value>, op: &str, extra: Value) -> Option<String> {
        let mut request = json!({"op": op, "prefs": state});
        for (key, value) in extra.as_object().unwrap() {
            request[key] = value.clone();
        }
        let raw = plan(&request.to_string())?;
        let patches: Value = serde_json::from_str(&raw).unwrap();
        for patch in patches["patches"].as_array().unwrap() {
            let key = patch["key"].as_str().unwrap();
            if patch["value"].is_null() {
                state.remove(key);
            } else {
                state.insert(key.to_string(), patch["value"].clone());
            }
        }
        Some(raw)
    }

    fn thinking(state: &Map<String, Value>) -> Value {
        serde_json::from_str(state["thinking_display"].as_str().unwrap()).unwrap()
    }

    #[test]
    fn thinking_policy_mirrors_legacy_collapse_and_rejects_unknown_enums() {
        let mut state = Map::new();
        run(
            &mut state,
            "setThinkingDisplay",
            json!({"value": {"expand": true, "during": "PARTIAL", "after": "EXPAND"}}),
        )
        .unwrap();
        assert_eq!(thinking(&state)["during"], json!("PARTIAL"));
        assert_eq!(state["auto_collapse_thinking"], json!(false));

        run(
            &mut state,
            "setThinkingDisplay",
            json!({"value": {"expand": false, "during": "FULL", "after": "EXPAND"}}),
        )
        .unwrap();
        assert_eq!(thinking(&state)["after"], json!("EXPAND"));
        assert_eq!(state["auto_collapse_thinking"], json!(true));

        run(
            &mut state,
            "setAutoCollapseThinking",
            json!({"value": true}),
        )
        .unwrap();
        let legacy = thinking(&state);
        assert_eq!(legacy["expand"], json!(false));
        assert_eq!(legacy["during"], json!("FULL"));
        assert_eq!(legacy["after"], json!("COLLAPSE"));
        assert_eq!(state["auto_collapse_thinking"], json!(true));

        run(
            &mut state,
            "setAutoCollapseThinking",
            json!({"value": false}),
        )
        .unwrap();
        let expanded = thinking(&state);
        assert_eq!(expanded["expand"], json!(true));
        assert_eq!(expanded["during"], json!("PARTIAL"));
        assert_eq!(expanded["after"], json!("EXPAND"));
        assert_eq!(state["auto_collapse_thinking"], json!(false));

        assert!(plan(
            &json!({
                "op": "setThinkingDisplay", "prefs": state,
                "value": {"expand": true, "during": "BOGUS", "after": "EXPAND"}
            })
            .to_string()
        )
        .is_none());
    }

    #[test]
    fn clamps_numeric_thresholds_and_writes_behavior_flags() {
        let mut state = Map::new();
        run(
            &mut state,
            "setAutoCompactThresholdPercent",
            json!({"value": 10}),
        )
        .unwrap();
        assert_eq!(state["auto_compact_threshold_percent"], json!(25));
        run(
            &mut state,
            "setAutoCompactThresholdPercent",
            json!({"value": 250}),
        )
        .unwrap();
        assert_eq!(state["auto_compact_threshold_percent"], json!(100));
        run(
            &mut state,
            "setAutoCompactThresholdPercent",
            json!({"value": 42}),
        )
        .unwrap();
        assert_eq!(state["auto_compact_threshold_percent"], json!(42));

        run(&mut state, "setCrossChatMemoryLimit", json!({"value": 0})).unwrap();
        assert_eq!(state["cross_chat_memory_limit"], json!(1));
        run(&mut state, "setCrossChatMemoryLimit", json!({"value": 99})).unwrap();
        assert_eq!(state["cross_chat_memory_limit"], json!(10));
        run(&mut state, "setCrossChatMemoryLimit", json!({"value": 5})).unwrap();
        assert_eq!(state["cross_chat_memory_limit"], json!(5));

        for (op, key) in [
            ("setTimeAwareness", "time_awareness"),
            ("setBanEnglishThinking", "ban_english_thinking"),
            ("setHoldToTalk", "hold_to_talk"),
            ("setCrossChatMemory", "cross_chat_memory"),
            ("setShowImageSkipNotice", "show_image_skip_notice"),
            ("setSearchInactiveBranches", "search_inactive_branches"),
            ("setSearchReasoning", "search_reasoning"),
            ("setReadAloudEnabled", "read_aloud_enabled"),
            ("setAutoReadAloud", "auto_read_aloud"),
            (
                "setLoadingWordsUseThemeColor",
                "loading_words_use_theme_color",
            ),
        ] {
            run(&mut state, op, json!({"value": true})).unwrap();
            assert_eq!(state[key], json!(true), "{op}");
        }
        run(&mut state, "setDefaultMode", json!({"value": "CREATIVE"})).unwrap();
        assert_eq!(state["default_mode"], json!("CREATIVE"));
        run(&mut state, "setLanguage", json!({"value": "en"})).unwrap();
        assert_eq!(state["language_id"], json!("en"));
    }

    #[test]
    fn tts_blank_clears_both_keys_and_presets_deduplicate() {
        let mut state = Map::new();
        run(
            &mut state,
            "setTtsVoice",
            json!({"name": " Cherry ", "label": "Cherry"}),
        )
        .unwrap();
        assert_eq!(state["tts_voice_name"], json!(" Cherry "));
        assert_eq!(state["tts_voice_label"], json!("Cherry"));
        run(
            &mut state,
            "setTtsVoice",
            json!({"name": "   ", "label": "ignored"}),
        )
        .unwrap();
        assert!(!state.contains_key("tts_voice_name"));
        assert!(!state.contains_key("tts_voice_label"));

        state.insert("removed_preset_ids".into(), json!("p1,p2,,p3"));
        state.insert("show_retry_skip_notice".into(), json!(true));
        run(&mut state, "markPresetRemoved", json!({"presetId": "p2"})).unwrap();
        assert_eq!(state["removed_preset_ids"], json!("p1,p2,p3"));
        run(&mut state, "markPresetRemoved", json!({"presetId": "p4"})).unwrap();
        assert_eq!(state["removed_preset_ids"], json!("p1,p2,p3,p4"));
        run(&mut state, "muteRetrySkipNotice", json!({})).unwrap();
        assert_eq!(state["show_retry_skip_notice"], json!(false));

        assert!(plan(&json!({"op": "nope", "prefs": state}).to_string()).is_none());
        assert!(plan("not json").is_none());
    }

    #[test]
    fn loading_words_add_rename_remove_normalize_and_clear_the_key() {
        let mut state = json!({"loading_words": "[\"a\",\"\",\"b\",\"a\"]"})
            .as_object()
            .unwrap()
            .clone();
        run(&mut state, "addLoadingWord", json!({"word": "c"})).unwrap();
        assert_eq!(state["loading_words"], json!("[\"a\",\"b\",\"c\"]"));

        run(&mut state, "addLoadingWord", json!({"word": "b"})).unwrap();
        assert_eq!(state["loading_words"], json!("[\"a\",\"b\",\"c\"]"));
        run(&mut state, "addLoadingWord", json!({"word": "  "})).unwrap();
        assert_eq!(state["loading_words"], json!("[\"a\",\"b\",\"c\"]"));

        run(
            &mut state,
            "renameLoadingWord",
            json!({"oldWord": "a", "newWord": "alpha"}),
        )
        .unwrap();
        assert_eq!(state["loading_words"], json!("[\"alpha\",\"b\",\"c\"]"));
        run(
            &mut state,
            "renameLoadingWord",
            json!({"oldWord": "alpha", "newWord": "b"}),
        )
        .unwrap();
        assert_eq!(state["loading_words"], json!("[\"alpha\",\"b\",\"c\"]"));
        run(
            &mut state,
            "renameLoadingWord",
            json!({"oldWord": "missing", "newWord": "x"}),
        )
        .unwrap();
        assert_eq!(state["loading_words"], json!("[\"alpha\",\"b\",\"c\"]"));

        run(&mut state, "removeLoadingWord", json!({"word": "b"})).unwrap();
        assert_eq!(state["loading_words"], json!("[\"alpha\",\"c\"]"));
        run(&mut state, "removeLoadingWord", json!({"word": "alpha"})).unwrap();
        run(&mut state, "removeLoadingWord", json!({"word": "c"})).unwrap();
        assert!(!state.contains_key("loading_words"));
    }
}
