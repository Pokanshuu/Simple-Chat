//! UniFFI exports for P1-3 package A (the nine state registries).
//!
//! Each `chat_*_restore(restore_json)` replaces the old JNI `*New` + `*Snapshot`
//! pair: `null`, blank and malformed restore JSON all fall back to the default
//! state (the old `restore(...).unwrap_or_default()`), and the returned string
//! is the canonical `to_json()` snapshot. Each
//! `chat_*_dispatch(snapshot_json, event_json)` replaces `*Dispatch` given the
//! host's last snapshot string: an invalid event or corrupt snapshot returns
//! `None` (Kotlin `null` / Swift `nil`) and the host keeps its previous
//! snapshot, matching the old bridge's `null` return without mutating a handle.
//!
//! Wire compatibility: restore and dispatch emit exactly what the old
//! `chat_ui::chat_*_state` modules emitted (`to_json()`), including camelCase
//! field names, field order, defaults and unknown-field tolerance. The state
//! types and their original Rust tests live in `chat_runtime::p13_states`.
//!
//! No function here retains state or reads a clock. `chat_agent_session_*` has
//! no clock of its own: `chat_agent_session_dispatch` receives `now_ms`, which
//! plays the role of the old bridge's current-time read when a fail-closed
//! snapshot omits `createdAt` (hosts pass `System.currentTimeMillis()`).

use chat_runtime::p13_states::{
    chat_agent_session_state::ChatAgentSessionState,
    chat_compaction_state::ChatCompactionState,
    chat_context_stats_state::ChatContextStatsState,
    chat_conversation_settings_state::ChatConversationSettingsState,
    chat_favorites_state::ChatFavoritesState,
    chat_flags_state::ChatFlagsState,
    chat_models_state::ChatModelsState,
    chat_presets_state::ChatPresetsState,
    chat_transient_state::ChatTransientState,
    dispatch_snapshot, restore_snapshot,
};

/// Old `chatFlagsNew` + `chatFlagsSnapshot`: restore the memory-flag state.
///
/// Default wire: `{"pendingMemoryEnabled":true,"openedMemoryEnabled":true}`.
#[uniffi::export]
pub fn chat_flags_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatFlagsState>(restore_json.as_deref())
}

/// Old `chatFlagsDispatch`: apply one flag event to the host's snapshot.
///
/// Events: `setPendingMemoryEnabled{value}`, `setOpenedMemoryEnabled{value}`,
/// `reset`, `close`. Returns `None` for an invalid event or corrupt snapshot.
#[uniffi::export]
pub fn chat_flags_dispatch(snapshot_json: String, event_json: String) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatFlagsState| {
        state.apply_json(&event_json)
    })
}

/// Old `chatTransientNew` + `chatTransientSnapshot`: restore transient
/// usage / optimistic-search state.
#[uniffi::export]
pub fn chat_transient_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatTransientState>(restore_json.as_deref())
}

/// Old `chatTransientDispatch`: apply one transient event.
///
/// Events: `setUsage{promptTokens,completionTokens,cacheHitTokens}`,
/// `clearUsage`, `setPendingSearchSwitch{profileId,enabled,writeId}`,
/// `clearPendingSearchSwitch`, `reset`, `close`. Orphan usage/search-switch
/// combinations are cleaned on restore, exactly as before.
#[uniffi::export]
pub fn chat_transient_dispatch(snapshot_json: String, event_json: String) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatTransientState| {
        state.apply_json(&event_json)
    })
}

/// Old `chatCompactionNew` + `chatCompactionSnapshot`: restore the compaction
/// summary snapshot (`{"compaction":null}` by default).
#[uniffi::export]
pub fn chat_compaction_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatCompactionState>(restore_json.as_deref())
}

/// Old `chatCompactionDispatch`: apply one compaction event.
///
/// Events: `setCompaction{compaction}`, `clearCompaction`, `reset`, `close`.
/// Entries with blank `id` / `conversationId` / `throughMessageId` become
/// `compaction: null` inside the returned (accepted) snapshot.
#[uniffi::export]
pub fn chat_compaction_dispatch(snapshot_json: String, event_json: String) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatCompactionState| {
        state.apply_json(&event_json)
    })
}

/// Old `chatPresetsNew` + `chatPresetsSnapshot`: restore the preset list
/// (`{"presets":[]}` by default; blank ids are filtered).
#[uniffi::export]
pub fn chat_presets_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatPresetsState>(restore_json.as_deref())
}

/// Old `chatPresetsDispatch`: apply one preset-list event.
///
/// Events: `setPresets{presets}`, `reset`, `close`. Entries with blank ids are
/// filtered out of the returned snapshot.
#[uniffi::export]
pub fn chat_presets_dispatch(snapshot_json: String, event_json: String) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatPresetsState| {
        state.apply_json(&event_json)
    })
}

/// Old `chatModelsNew` + `chatModelsSnapshot`: restore the model-catalog
/// snapshot (`{"models":[]}` by default; blank ids filtered, blank display
/// names normalized to the model id).
#[uniffi::export]
pub fn chat_models_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatModelsState>(restore_json.as_deref())
}

/// Old `chatModelsDispatch`: apply one model-catalog event.
///
/// Events: `setModels{models}`, `reset`, `close`. Invalid enum values (for
/// example an unknown `reasoningWire`) reject the event with `None`.
#[uniffi::export]
pub fn chat_models_dispatch(snapshot_json: String, event_json: String) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatModelsState| {
        state.apply_json(&event_json)
    })
}

/// Old `chatConversationSettingsNew` + `chatConversationSettingsSnapshot`:
/// restore the conversation-settings snapshot.
#[uniffi::export]
pub fn chat_conversation_settings_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatConversationSettingsState>(restore_json.as_deref())
}

/// Old `chatConversationSettingsDispatch`: apply one settings event.
///
/// Events: `setSettings{settings}`, `reset`, `close`. Unknown `mode` /
/// `reasoningLevel` / `reasoningWire` values reject the event with `None`.
#[uniffi::export]
pub fn chat_conversation_settings_dispatch(
    snapshot_json: String,
    event_json: String,
) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatConversationSettingsState| {
        state.apply_json(&event_json)
    })
}

/// Old `chatAgentSessionNew` + `chatAgentSessionSnapshot`: restore the frozen
/// agent-session snapshot and its `invalid` / `reason` diagnostics.
///
/// Default wire: `{"snapshot":null,"invalid":false,"reason":null}`.
#[uniffi::export]
pub fn chat_agent_session_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatAgentSessionState>(restore_json.as_deref())
}

/// Old `chatAgentSessionDispatch`: apply one agent-session event.
///
/// Events: `load{raw,providerId,modelId,apiStyleId,createdAt?}`,
/// `failClosed{providerId,modelId,apiStyleId,createdAt?}`, `set{snapshot}`,
/// `clear`, `reset`, `close`.
///
/// `now_ms` is required because the pure core may not read a clock: when a
/// `load` (invalid raw) or `failClosed` event omits `createdAt`, the old bridge
/// filled it with the current time; hosts now pass the equivalent current
/// time (`System.currentTimeMillis()`).
#[uniffi::export]
pub fn chat_agent_session_dispatch(
    snapshot_json: String,
    event_json: String,
    now_ms: i64,
) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatAgentSessionState| {
        state.apply_json(&event_json, now_ms)
    })
}

/// Old `chatContextStatsNew` + `chatContextStatsSnapshot`: restore the context
/// usage snapshot (flattened `ContextStats` fields; zeroed by default).
#[uniffi::export]
pub fn chat_context_stats_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatContextStatsState>(restore_json.as_deref())
}

/// Old `chatContextStatsDispatch`: apply one context-stats event.
///
/// Events: `set{stats}`, `reset`, `close`. Unknown breakdown segment kinds
/// reject the event with `None`.
#[uniffi::export]
pub fn chat_context_stats_dispatch(snapshot_json: String, event_json: String) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatContextStatsState| {
        state.apply_json(&event_json)
    })
}

/// Old `chatFavoritesNew` + `chatFavoritesSnapshot`: restore favorites
/// observation state. Restored snapshots may carry the derived `messageIds` /
/// `idByMessage` fields; they are ignored on restore and recomputed on output.
#[uniffi::export]
pub fn chat_favorites_restore(restore_json: Option<String>) -> String {
    restore_snapshot::<ChatFavoritesState>(restore_json.as_deref())
}

/// Old `chatFavoritesDispatch`: apply one favorites event.
///
/// Events: `setFavorites{favorites}`, `setFolders{folders}`,
/// `setMemberships{memberships}`, `reset`, `close`. The returned snapshot
/// includes the derived `messageIds` and `idByMessage` views. Folder and
/// membership timestamps arrive in the event payload from the host/Room rows.
#[uniffi::export]
pub fn chat_favorites_dispatch(snapshot_json: String, event_json: String) -> Option<String> {
    dispatch_snapshot(&snapshot_json, |state: &ChatFavoritesState| {
        state.apply_json(&event_json)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const FLAGS_DEFAULT: &str =
        r#"{"pendingMemoryEnabled":true,"openedMemoryEnabled":true}"#;
    const TRANSIENT_DEFAULT: &str = r#"{"usagePromptTokens":null,"usageCompletionTokens":null,"usageCacheHitTokens":null,"pendingSearchSwitchProfileId":null,"pendingSearchSwitchEnabled":false,"pendingSearchSwitchWriteId":null}"#;
    const COMPACTION_DEFAULT: &str = r#"{"compaction":null}"#;
    const PRESETS_DEFAULT: &str = r#"{"presets":[]}"#;
    const MODELS_DEFAULT: &str = r#"{"models":[]}"#;
    const SETTINGS_DEFAULT: &str = r#"{"settings":{"mode":"CREATIVE","systemPrompt":"","enabledPresetIds":[],"model":{"id":"deepseek-chat","displayName":"deepseek-chat","supportsVision":false,"supportsThinking":true,"contextWindow":128000,"maxOutputTokens":null,"effortLevels":null,"reasoningWire":"DEEPSEEK","completionTokenField":false},"reasoningLevel":"OFF","temperature":1.0,"topP":1.0,"maxTokens":null,"banEnglishThinking":false}}"#;
    const AGENT_SESSION_DEFAULT: &str = r#"{"snapshot":null,"invalid":false,"reason":null}"#;
    const CONTEXT_STATS_DEFAULT: &str = r#"{"usedTokens":0,"windowTokens":0,"messageCount":0,"totalTokens":0,"compactedTokenSaving":0,"avgTtftMs":null,"avgTps":null,"totalThinkingSeconds":null,"hasCompaction":false,"usageReplies":0,"usagePromptTokens":0,"usageCompletionTokens":0,"usageCacheHitTokens":0,"breakdown":[],"memoryReserveTokens":0,"autoCompactReserveTokens":0,"unknownAttachmentCount":0}"#;
    const FAVORITES_DEFAULT: &str = r#"{"favorites":[],"folders":[],"memberships":[],"messageIds":[],"idByMessage":{}}"#;

    const VALID_SESSION: &str = r#"{"schemaVersion":1,"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","enabledToolIds":["web_search"],"createdAt":1700000000000}"#;

    fn s(value: &str) -> Option<String> {
        Some(value.to_string())
    }

    // ── flags ────────────────────────────────────────────────────────────────

    #[test]
    fn flags_restore_defaults_and_falls_back_on_bad_json() {
        assert_eq!(chat_flags_restore(None), FLAGS_DEFAULT);
        assert_eq!(chat_flags_restore(s("")), FLAGS_DEFAULT);
        assert_eq!(chat_flags_restore(s("   ")), FLAGS_DEFAULT);
        assert_eq!(chat_flags_restore(s("[]")), FLAGS_DEFAULT);
        assert_eq!(chat_flags_restore(s("null")), FLAGS_DEFAULT);
        assert_eq!(chat_flags_restore(s("not json")), FLAGS_DEFAULT);
        assert_eq!(chat_flags_restore(s(r#"{"pendingMemoryEnabled":"no"}"#)), FLAGS_DEFAULT);
        assert_eq!(
            chat_flags_restore(s(r#"{"pendingMemoryEnabled":false,"extra":1}"#)),
            r#"{"pendingMemoryEnabled":false,"openedMemoryEnabled":true}"#
        );
    }

    #[test]
    fn flags_dispatch_covers_events_and_rejects_bad_input() {
        let pending_off = chat_flags_dispatch(
            FLAGS_DEFAULT.into(),
            r#"{"type":"setPendingMemoryEnabled","value":false}"#.into(),
        )
        .expect("pending event");
        assert_eq!(
            pending_off,
            r#"{"pendingMemoryEnabled":false,"openedMemoryEnabled":true}"#
        );
        let both_off = chat_flags_dispatch(
            pending_off,
            r#"{"type":"setOpenedMemoryEnabled","value":false}"#.into(),
        )
        .expect("opened event");
        assert_eq!(
            both_off,
            r#"{"pendingMemoryEnabled":false,"openedMemoryEnabled":false}"#
        );
        // Unknown event fields are ignored, exactly like the old serde enum.
        assert_eq!(
            chat_flags_dispatch(
                both_off.clone(),
                r#"{"type":"setPendingMemoryEnabled","value":true,"future":1}"#.into()
            ),
            Some(r#"{"pendingMemoryEnabled":true,"openedMemoryEnabled":false}"#.to_string())
        );
        assert_eq!(
            chat_flags_dispatch(both_off.clone(), r#"{"type":"reset"}"#.into()),
            Some(FLAGS_DEFAULT.to_string())
        );
        assert_eq!(
            chat_flags_dispatch(both_off.clone(), r#"{"type":"close"}"#.into()),
            Some(FLAGS_DEFAULT.to_string())
        );
        // Unknown event, wrong field type and corrupt/blank snapshots return None.
        assert_eq!(
            chat_flags_dispatch(FLAGS_DEFAULT.into(), r#"{"type":"bogus"}"#.into()),
            None
        );
        assert_eq!(
            chat_flags_dispatch(
                FLAGS_DEFAULT.into(),
                r#"{"type":"setPendingMemoryEnabled","value":"no"}"#.into()
            ),
            None
        );
        assert_eq!(chat_flags_dispatch("not json".into(), r#"{"type":"reset"}"#.into()), None);
        assert_eq!(chat_flags_dispatch("".into(), r#"{"type":"reset"}"#.into()), None);
        assert_eq!(chat_flags_dispatch("[]".into(), r#"{"type":"reset"}"#.into()), None);
    }

    // ── transient ────────────────────────────────────────────────────────────

    #[test]
    fn transient_restore_defaults_cleans_orphans_and_ignores_unknown() {
        assert_eq!(chat_transient_restore(None), TRANSIENT_DEFAULT);
        assert_eq!(chat_transient_restore(s("not json")), TRANSIENT_DEFAULT);
        assert_eq!(chat_transient_restore(s("[]")), TRANSIENT_DEFAULT);
        let cleaned = chat_transient_restore(s(
            r#"{"usagePromptTokens":10,"usageCompletionTokens":null,"usageCacheHitTokens":3,"pendingSearchSwitchProfileId":"  ","pendingSearchSwitchEnabled":true,"extra":1}"#,
        ));
        assert_eq!(
            cleaned,
            r#"{"usagePromptTokens":null,"usageCompletionTokens":null,"usageCacheHitTokens":null,"pendingSearchSwitchProfileId":null,"pendingSearchSwitchEnabled":false,"pendingSearchSwitchWriteId":null}"#
        );
    }

    #[test]
    fn transient_dispatch_usage_and_search_switch_round_trip() {
        let usage = chat_transient_dispatch(
            TRANSIENT_DEFAULT.into(),
            r#"{"type":"setUsage","promptTokens":120,"completionTokens":45,"cacheHitTokens":80}"#.into(),
        )
        .expect("setUsage");
        assert_eq!(
            usage,
            r#"{"usagePromptTokens":120,"usageCompletionTokens":45,"usageCacheHitTokens":80,"pendingSearchSwitchProfileId":null,"pendingSearchSwitchEnabled":false,"pendingSearchSwitchWriteId":null}"#
        );
        let switch = chat_transient_dispatch(
            usage,
            r#"{"type":"setPendingSearchSwitch","profileId":"p1","enabled":true,"writeId":"w1"}"#.into(),
        )
        .expect("setPendingSearchSwitch");
        assert_eq!(
            switch,
            r#"{"usagePromptTokens":120,"usageCompletionTokens":45,"usageCacheHitTokens":80,"pendingSearchSwitchProfileId":"p1","pendingSearchSwitchEnabled":true,"pendingSearchSwitchWriteId":"w1"}"#
        );
        let cleared = chat_transient_dispatch(
            switch.clone(),
            r#"{"type":"clearUsage"}"#.into(),
        )
        .expect("clearUsage");
        assert_eq!(
            cleared,
            r#"{"usagePromptTokens":null,"usageCompletionTokens":null,"usageCacheHitTokens":null,"pendingSearchSwitchProfileId":"p1","pendingSearchSwitchEnabled":true,"pendingSearchSwitchWriteId":"w1"}"#
        );
        let cleared_switch = chat_transient_dispatch(
            cleared,
            r#"{"type":"clearPendingSearchSwitch"}"#.into(),
        )
        .expect("clearPendingSearchSwitch");
        assert_eq!(
            cleared_switch,
            r#"{"usagePromptTokens":null,"usageCompletionTokens":null,"usageCacheHitTokens":null,"pendingSearchSwitchProfileId":null,"pendingSearchSwitchEnabled":false,"pendingSearchSwitchWriteId":null}"#
        );
        assert_eq!(
            chat_transient_dispatch(switch.clone(), r#"{"type":"reset"}"#.into()),
            Some(TRANSIENT_DEFAULT.to_string())
        );
        assert_eq!(
            chat_transient_dispatch(switch.clone(), r#"{"type":"close"}"#.into()),
            Some(TRANSIENT_DEFAULT.to_string())
        );
        // Blank profile/write ids clear the whole pending switch (old `clean` rule).
        let blank_switch = chat_transient_dispatch(
            switch.clone(),
            r#"{"type":"setPendingSearchSwitch","profileId":" ","enabled":true,"writeId":"w1"}"#.into(),
        )
        .expect("blank switch accepted and cleared");
        assert_eq!(
            blank_switch,
            r#"{"usagePromptTokens":120,"usageCompletionTokens":45,"usageCacheHitTokens":80,"pendingSearchSwitchProfileId":null,"pendingSearchSwitchEnabled":false,"pendingSearchSwitchWriteId":null}"#
        );
        assert_eq!(
            chat_transient_dispatch(switch, r#"{"type":"notAnEvent"}"#.into()),
            None
        );
        assert_eq!(chat_transient_dispatch("not json".into(), r#"{"type":"reset"}"#.into()), None);
    }

    // ── compaction ───────────────────────────────────────────────────────────

    #[test]
    fn compaction_restore_defaults_and_cleans_bad_ids() {
        assert_eq!(chat_compaction_restore(None), COMPACTION_DEFAULT);
        assert_eq!(chat_compaction_restore(s("")), COMPACTION_DEFAULT);
        assert_eq!(chat_compaction_restore(s("[]")), COMPACTION_DEFAULT);
        assert_eq!(chat_compaction_restore(s("not json")), COMPACTION_DEFAULT);
        assert_eq!(
            chat_compaction_restore(s(
                r#"{"compaction":{"id":"c1","conversationId":" ","throughMessageId":"m9","summary":"s","createdAt":1,"updatedAt":2}}"#
            )),
            COMPACTION_DEFAULT
        );
        assert_eq!(
            chat_compaction_restore(s(
                r#"{"compaction":{"id":"c1","conversationId":"conv1","throughMessageId":"m9","summary":"summary","createdAt":100,"updatedAt":200,"extra":1},"extra":2}"#
            )),
            r#"{"compaction":{"id":"c1","conversationId":"conv1","throughMessageId":"m9","summary":"summary","createdAt":100,"updatedAt":200}}"#
        );
    }

    #[test]
    fn compaction_dispatch_set_clear_and_error_cases() {
        let set = chat_compaction_dispatch(
            COMPACTION_DEFAULT.into(),
            r#"{"type":"setCompaction","compaction":{"id":"c1","conversationId":"conv1","throughMessageId":"m9","summary":"summary","createdAt":100,"updatedAt":200}}"#.into(),
        )
        .expect("setCompaction");
        assert_eq!(
            set,
            r#"{"compaction":{"id":"c1","conversationId":"conv1","throughMessageId":"m9","summary":"summary","createdAt":100,"updatedAt":200}}"#
        );
        assert_eq!(
            chat_compaction_dispatch(set.clone(), r#"{"type":"clearCompaction"}"#.into()),
            Some(COMPACTION_DEFAULT.to_string())
        );
        assert_eq!(
            chat_compaction_dispatch(set.clone(), r#"{"type":"reset"}"#.into()),
            Some(COMPACTION_DEFAULT.to_string())
        );
        assert_eq!(
            chat_compaction_dispatch(set.clone(), r#"{"type":"close"}"#.into()),
            Some(COMPACTION_DEFAULT.to_string())
        );
        // Blank ids are accepted as an event but clear the stored compaction.
        assert_eq!(
            chat_compaction_dispatch(
                set.clone(),
                r#"{"type":"setCompaction","compaction":{"id":"  ","conversationId":"conv1","throughMessageId":"m9","summary":"s","createdAt":1,"updatedAt":2}}"#.into()
            ),
            Some(COMPACTION_DEFAULT.to_string())
        );
        // Missing required compaction field / unknown event / corrupt snapshot.
        assert_eq!(
            chat_compaction_dispatch(set.clone(), r#"{"type":"setCompaction"}"#.into()),
            None
        );
        assert_eq!(
            chat_compaction_dispatch(set, r#"{"type":"nope"}"#.into()),
            None
        );
        assert_eq!(
            chat_compaction_dispatch("not json".into(), r#"{"type":"reset"}"#.into()),
            None
        );
    }

    // ── presets ──────────────────────────────────────────────────────────────

    #[test]
    fn presets_restore_defaults_filters_blank_ids_and_tolerates_unknown() {
        assert_eq!(chat_presets_restore(None), PRESETS_DEFAULT);
        assert_eq!(chat_presets_restore(s("")), PRESETS_DEFAULT);
        assert_eq!(chat_presets_restore(s("[]")), PRESETS_DEFAULT);
        assert_eq!(chat_presets_restore(s(r#"{"presets":"no"}"#)), PRESETS_DEFAULT);
        assert_eq!(
            chat_presets_restore(s(
                r#"{"presets":[{"id":"p1","name":"n","content":"c"},{"id":" ","name":"bad","content":"x"}],"extra":1}"#
            )),
            r#"{"presets":[{"id":"p1","name":"n","content":"c"}]}"#
        );
    }

    #[test]
    fn presets_dispatch_set_reset_close_and_errors() {
        let set = chat_presets_dispatch(
            PRESETS_DEFAULT.into(),
            r#"{"type":"setPresets","presets":[{"id":"p1","name":"写作","content":"你是作家"},{"id":"  ","name":"bad","content":"x"}]}"#.into(),
        )
        .expect("setPresets");
        assert_eq!(
            set,
            r#"{"presets":[{"id":"p1","name":"写作","content":"你是作家"}]}"#
        );
        assert_eq!(
            chat_presets_dispatch(set.clone(), r#"{"type":"reset"}"#.into()),
            Some(PRESETS_DEFAULT.to_string())
        );
        assert_eq!(
            chat_presets_dispatch(set.clone(), r#"{"type":"close"}"#.into()),
            Some(PRESETS_DEFAULT.to_string())
        );
        assert_eq!(
            chat_presets_dispatch(set.clone(), r#"{"type":"setPresets","presets":"no"}"#.into()),
            None
        );
        assert_eq!(
            chat_presets_dispatch(set, r#"{"type":"bogus"}"#.into()),
            None
        );
        assert_eq!(chat_presets_dispatch("[]".into(), r#"{"type":"reset"}"#.into()), None);
    }

    // ── models ───────────────────────────────────────────────────────────────

    #[test]
    fn models_restore_defaults_normalizes_and_rejects_wrong_types() {
        assert_eq!(chat_models_restore(None), MODELS_DEFAULT);
        assert_eq!(chat_models_restore(s("")), MODELS_DEFAULT);
        assert_eq!(chat_models_restore(s("[]")), MODELS_DEFAULT);
        assert_eq!(chat_models_restore(s(r#"{"models":"no"}"#)), MODELS_DEFAULT);
        assert_eq!(
            chat_models_restore(s(
                r#"{"models":[{"id":"m1","supportsThinking":true,"extra":1},{"id":" ","displayName":"bad"}]}"#
            )),
            r#"{"models":[{"id":"m1","displayName":"m1","supportsVision":false,"supportsThinking":true,"contextWindow":128000,"maxOutputTokens":null,"effortLevels":null,"reasoningWire":"DEEPSEEK","completionTokenField":false}]}"#
        );
    }

    #[test]
    fn models_dispatch_set_reset_and_error_cases() {
        let set = chat_models_dispatch(
            MODELS_DEFAULT.into(),
            r#"{"type":"setModels","models":[{"id":"deepseek-chat","displayName":"DeepSeek Chat","supportsVision":false,"supportsThinking":true,"contextWindow":128000,"maxOutputTokens":8192,"effortLevels":["low","high"],"reasoningWire":"EFFORT","completionTokenField":true},{"id":"  ","displayName":"bad"}]}"#.into(),
        )
        .expect("setModels");
        assert_eq!(
            set,
            r#"{"models":[{"id":"deepseek-chat","displayName":"DeepSeek Chat","supportsVision":false,"supportsThinking":true,"contextWindow":128000,"maxOutputTokens":8192,"effortLevels":["low","high"],"reasoningWire":"EFFORT","completionTokenField":true}]}"#
        );
        assert_eq!(
            chat_models_dispatch(set.clone(), r#"{"type":"reset"}"#.into()),
            Some(MODELS_DEFAULT.to_string())
        );
        assert_eq!(
            chat_models_dispatch(set.clone(), r#"{"type":"close"}"#.into()),
            Some(MODELS_DEFAULT.to_string())
        );
        // Unknown enum value rejects the event; corrupt snapshot rejects too.
        assert_eq!(
            chat_models_dispatch(
                set.clone(),
                r#"{"type":"setModels","models":[{"id":"m","reasoningWire":"UNKNOWN"}]}"#.into()
            ),
            None
        );
        assert_eq!(chat_models_dispatch(set, r#"{"type":"nope"}"#.into()), None);
        assert_eq!(chat_models_dispatch("not json".into(), r#"{"type":"reset"}"#.into()), None);
    }

    // ── conversation settings ────────────────────────────────────────────────

    #[test]
    fn conversation_settings_restore_defaults_and_rejects_unknown_enums() {
        assert_eq!(chat_conversation_settings_restore(None), SETTINGS_DEFAULT);
        assert_eq!(chat_conversation_settings_restore(s("")), SETTINGS_DEFAULT);
        assert_eq!(
            chat_conversation_settings_restore(s(r#"{"settings":{"mode":"BOGUS"}}"#)),
            SETTINGS_DEFAULT
        );
        assert_eq!(
            chat_conversation_settings_restore(s(
                r#"{"settings":{"enabledPresetIds":["p1"," "],"model":{"id":"m1"},"mode":"ROLEPLAY","reasoningLevel":"MAX","extra":1}}"#
            )),
            r#"{"settings":{"mode":"ROLEPLAY","systemPrompt":"","enabledPresetIds":["p1"],"model":{"id":"m1","displayName":"m1","supportsVision":false,"supportsThinking":false,"contextWindow":128000,"maxOutputTokens":null,"effortLevels":null,"reasoningWire":"DEEPSEEK","completionTokenField":false},"reasoningLevel":"MAX","temperature":1.0,"topP":1.0,"maxTokens":null,"banEnglishThinking":false}}"#
        );
    }

    #[test]
    fn conversation_settings_dispatch_updates_all_fields_and_errors() {
        let set = chat_conversation_settings_dispatch(
            SETTINGS_DEFAULT.into(),
            r#"{"type":"setSettings","settings":{"mode":"ROLEPLAY","systemPrompt":"你是作家","enabledPresetIds":["p1","  "],"model":{"id":"m1","displayName":"M1","supportsVision":true,"supportsThinking":true,"contextWindow":64000,"maxOutputTokens":4096,"effortLevels":["low","high"],"reasoningWire":"EFFORT","completionTokenField":true},"reasoningLevel":"HIGH","temperature":0.7,"topP":0.95,"maxTokens":2048,"banEnglishThinking":true}}"#.into(),
        )
        .expect("setSettings");
        assert_eq!(
            set,
            r#"{"settings":{"mode":"ROLEPLAY","systemPrompt":"你是作家","enabledPresetIds":["p1"],"model":{"id":"m1","displayName":"M1","supportsVision":true,"supportsThinking":true,"contextWindow":64000,"maxOutputTokens":4096,"effortLevels":["low","high"],"reasoningWire":"EFFORT","completionTokenField":true},"reasoningLevel":"HIGH","temperature":0.7,"topP":0.95,"maxTokens":2048,"banEnglishThinking":true}}"#
        );
        assert_eq!(
            chat_conversation_settings_dispatch(set.clone(), r#"{"type":"reset"}"#.into()),
            Some(SETTINGS_DEFAULT.to_string())
        );
        assert_eq!(
            chat_conversation_settings_dispatch(set.clone(), r#"{"type":"close"}"#.into()),
            Some(SETTINGS_DEFAULT.to_string())
        );
        assert_eq!(
            chat_conversation_settings_dispatch(
                set.clone(),
                r#"{"type":"setSettings","settings":{"reasoningLevel":"BOGUS"}}"#.into()
            ),
            None
        );
        assert_eq!(
            chat_conversation_settings_dispatch(set, r#"{"type":"nope"}"#.into()),
            None
        );
        assert_eq!(
            chat_conversation_settings_dispatch("not json".into(), r#"{"type":"reset"}"#.into()),
            None
        );
    }

    // ── agent session ────────────────────────────────────────────────────────

    fn quoted(raw: &str) -> String {
        serde_json::to_string(raw).expect("json string literal")
    }

    #[test]
    fn agent_session_restore_defaults_and_bad_restore() {
        assert_eq!(chat_agent_session_restore(None), AGENT_SESSION_DEFAULT);
        assert_eq!(chat_agent_session_restore(s("")), AGENT_SESSION_DEFAULT);
        assert_eq!(chat_agent_session_restore(s("[]")), AGENT_SESSION_DEFAULT);
        assert_eq!(chat_agent_session_restore(s("not json")), AGENT_SESSION_DEFAULT);
        assert_eq!(
            chat_agent_session_restore(s(
                r#"{"snapshot":null,"invalid":true,"reason":"malformed_json"}"#
            )),
            r#"{"snapshot":null,"invalid":true,"reason":"malformed_json"}"#
        );
        assert_eq!(
            chat_agent_session_restore(s(
                r#"{"snapshot":null,"invalid":false,"reason":null,"future":1}"#
            )),
            AGENT_SESSION_DEFAULT
        );
    }

    #[test]
    fn agent_session_dispatch_load_legacy_valid_invalid_with_explicit_time() {
        let legacy = chat_agent_session_dispatch(
            AGENT_SESSION_DEFAULT.into(),
            r#"{"type":"load","raw":"  ","providerId":"DEEPSEEK","modelId":"m","apiStyleId":"OPENAI","createdAt":9}"#.into(),
            1_000,
        )
        .expect("legacy load");
        assert_eq!(legacy, AGENT_SESSION_DEFAULT);

        let valid_event = format!(
            r#"{{"type":"load","raw":{},"providerId":"P","modelId":"M","apiStyleId":"OPENAI","createdAt":9}}"#,
            quoted(VALID_SESSION)
        );
        let valid = chat_agent_session_dispatch(AGENT_SESSION_DEFAULT.into(), valid_event, 1_000)
            .expect("valid load");
        assert_eq!(
            valid,
            r#"{"snapshot":{"schemaVersion":1,"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","enabledToolIds":["web_search"],"createdAt":1700000000000},"invalid":false,"reason":null}"#
        );

        // Invalid raw with explicit createdAt uses it; missing createdAt uses now_ms.
        let invalid_event = format!(
            r#"{{"type":"load","raw":{},"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","createdAt":42}}"#,
            quoted(r#"{"schemaVersion":2}"#)
        );
        let invalid = chat_agent_session_dispatch(AGENT_SESSION_DEFAULT.into(), invalid_event, 1_000)
            .expect("invalid load");
        assert_eq!(
            invalid,
            r#"{"snapshot":{"schemaVersion":1,"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","enabledToolIds":[],"createdAt":42},"invalid":true,"reason":"unsupported_schema_version:2"}"#
        );

        let invalid_no_time_event = format!(
            r#"{{"type":"load","raw":{},"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC"}}"#,
            quoted(r#"{"schemaVersion":2}"#)
        );
        let invalid_no_time = chat_agent_session_dispatch(
            AGENT_SESSION_DEFAULT.into(),
            invalid_no_time_event,
            1_700_000_000_123,
        )
        .expect("invalid load without createdAt");
        assert_eq!(
            invalid_no_time,
            r#"{"snapshot":{"schemaVersion":1,"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","enabledToolIds":[],"createdAt":1700000000123},"invalid":true,"reason":"unsupported_schema_version:2"}"#
        );
    }

    #[test]
    fn agent_session_dispatch_fail_closed_set_clear_and_errors() {
        let frozen = chat_agent_session_dispatch(
            AGENT_SESSION_DEFAULT.into(),
            r#"{"type":"failClosed","providerId":"P","modelId":"M","apiStyleId":"OPENAI"}"#.into(),
            777,
        )
        .expect("failClosed");
        assert_eq!(
            frozen,
            r#"{"snapshot":{"schemaVersion":1,"providerId":"P","modelId":"M","apiStyleId":"OPENAI","enabledToolIds":[],"createdAt":777},"invalid":false,"reason":null}"#
        );
        let frozen_explicit = chat_agent_session_dispatch(
            AGENT_SESSION_DEFAULT.into(),
            r#"{"type":"failClosed","providerId":"P","modelId":"M","apiStyleId":"OPENAI","createdAt":7}"#.into(),
            777,
        )
        .expect("failClosed explicit");
        assert_eq!(
            frozen_explicit,
            r#"{"snapshot":{"schemaVersion":1,"providerId":"P","modelId":"M","apiStyleId":"OPENAI","enabledToolIds":[],"createdAt":7},"invalid":false,"reason":null}"#
        );
        let set = chat_agent_session_dispatch(
            frozen,
            r#"{"type":"set","snapshot":{"schemaVersion":1,"providerId":"P","modelId":"M","apiStyleId":"OPENAI","enabledToolIds":[],"createdAt":8}}"#.into(),
            777,
        )
        .expect("set");
        assert_eq!(
            set,
            r#"{"snapshot":{"schemaVersion":1,"providerId":"P","modelId":"M","apiStyleId":"OPENAI","enabledToolIds":[],"createdAt":8},"invalid":false,"reason":null}"#
        );
        assert_eq!(
            chat_agent_session_dispatch(set.clone(), r#"{"type":"clear"}"#.into(), 777),
            Some(AGENT_SESSION_DEFAULT.to_string())
        );
        assert_eq!(
            chat_agent_session_dispatch(set.clone(), r#"{"type":"reset"}"#.into(), 777),
            Some(AGENT_SESSION_DEFAULT.to_string())
        );
        assert_eq!(
            chat_agent_session_dispatch(set.clone(), r#"{"type":"close"}"#.into(), 777),
            Some(AGENT_SESSION_DEFAULT.to_string())
        );
        assert_eq!(
            chat_agent_session_dispatch(set.clone(), r#"{"type":"bogus"}"#.into(), 777),
            None
        );
        assert_eq!(
            chat_agent_session_dispatch(
                set.clone(),
                r#"{"type":"set","snapshot":{"providerId":"P"}}"#.into(),
                777
            ),
            None
        );
        assert_eq!(
            chat_agent_session_dispatch("not json".into(), r#"{"type":"reset"}"#.into(), 777),
            None
        );
    }

    // ── context stats ────────────────────────────────────────────────────────

    #[test]
    fn context_stats_restore_defaults_and_partial_unknown_fields() {
        assert_eq!(chat_context_stats_restore(None), CONTEXT_STATS_DEFAULT);
        assert_eq!(chat_context_stats_restore(s("")), CONTEXT_STATS_DEFAULT);
        assert_eq!(chat_context_stats_restore(s("not json")), CONTEXT_STATS_DEFAULT);
        assert_eq!(
            chat_context_stats_restore(s(r#"{"usedTokens":7,"futureField":true}"#)),
            r#"{"usedTokens":7,"windowTokens":0,"messageCount":0,"totalTokens":0,"compactedTokenSaving":0,"avgTtftMs":null,"avgTps":null,"totalThinkingSeconds":null,"hasCompaction":false,"usageReplies":0,"usagePromptTokens":0,"usageCompletionTokens":0,"usageCacheHitTokens":0,"breakdown":[],"memoryReserveTokens":0,"autoCompactReserveTokens":0,"unknownAttachmentCount":0}"#
        );
        assert_eq!(
            chat_context_stats_restore(s(
                r#"{"usedTokens":7,"breakdown":[{"kind":"NOT_A_KIND","tokens":1}]}"#
            )),
            CONTEXT_STATS_DEFAULT
        );
    }

    #[test]
    fn context_stats_dispatch_set_reset_and_errors() {
        let set = chat_context_stats_dispatch(
            CONTEXT_STATS_DEFAULT.into(),
            r#"{"type":"set","stats":{"usedTokens":1234,"windowTokens":128000,"messageCount":5,"totalTokens":2000,"compactedTokenSaving":300,"avgTtftMs":420,"avgTps":37.5,"totalThinkingSeconds":12,"hasCompaction":true,"usageReplies":3,"usagePromptTokens":900,"usageCompletionTokens":300,"usageCacheHitTokens":200,"breakdown":[{"kind":"SYSTEM_PROMPT","tokens":100},{"kind":"AUTO_COMPACT_RESERVE","tokens":500}],"memoryReserveTokens":0,"autoCompactReserveTokens":500,"unknownAttachmentCount":1}}"#.into(),
        )
        .expect("set stats");
        assert_eq!(
            set,
            r#"{"usedTokens":1234,"windowTokens":128000,"messageCount":5,"totalTokens":2000,"compactedTokenSaving":300,"avgTtftMs":420,"avgTps":37.5,"totalThinkingSeconds":12,"hasCompaction":true,"usageReplies":3,"usagePromptTokens":900,"usageCompletionTokens":300,"usageCacheHitTokens":200,"breakdown":[{"kind":"SYSTEM_PROMPT","tokens":100},{"kind":"AUTO_COMPACT_RESERVE","tokens":500}],"memoryReserveTokens":0,"autoCompactReserveTokens":500,"unknownAttachmentCount":1}"#
        );
        assert_eq!(
            chat_context_stats_dispatch(set.clone(), r#"{"type":"reset"}"#.into()),
            Some(CONTEXT_STATS_DEFAULT.to_string())
        );
        assert_eq!(
            chat_context_stats_dispatch(set.clone(), r#"{"type":"close"}"#.into()),
            Some(CONTEXT_STATS_DEFAULT.to_string())
        );
        assert_eq!(
            chat_context_stats_dispatch(
                set.clone(),
                r#"{"type":"set","stats":{"breakdown":[{"kind":"NOT_A_KIND","tokens":1}]}}"#.into()
            ),
            None
        );
        assert_eq!(
            chat_context_stats_dispatch(set, r#"{"type":"bogus"}"#.into()),
            None
        );
        assert_eq!(
            chat_context_stats_dispatch("not json".into(), r#"{"type":"reset"}"#.into()),
            None
        );
    }

    // ── favorites ────────────────────────────────────────────────────────────

    #[test]
    fn favorites_restore_defaults_and_ignores_derived_fields() {
        assert_eq!(chat_favorites_restore(None), FAVORITES_DEFAULT);
        assert_eq!(chat_favorites_restore(s("")), FAVORITES_DEFAULT);
        assert_eq!(chat_favorites_restore(s("[]")), FAVORITES_DEFAULT);
        assert_eq!(chat_favorites_restore(s("not json")), FAVORITES_DEFAULT);
        assert_eq!(
            chat_favorites_restore(s(
                r#"{"favorites":[{"id":"x","messageId":"m"}],"messageIds":["ignored"],"idByMessage":{"m":"bogus"}}"#
            )),
            r#"{"favorites":[{"id":"x","messageId":"m"}],"folders":[],"memberships":[],"messageIds":["m"],"idByMessage":{"m":"x"}}"#
        );
    }

    #[test]
    fn favorites_dispatch_derives_views_and_round_trips_timestamps() {
        let favorites = chat_favorites_dispatch(
            FAVORITES_DEFAULT.into(),
            r#"{"type":"setFavorites","favorites":[{"id":"f2","messageId":"m2"},{"id":"f1","messageId":null},{"id":"f3","messageId":"m1"},{"id":"f4","messageId":"m2"}]}"#.into(),
        )
        .expect("setFavorites");
        assert_eq!(
            favorites,
            r#"{"favorites":[{"id":"f2","messageId":"m2"},{"id":"f1","messageId":null},{"id":"f3","messageId":"m1"},{"id":"f4","messageId":"m2"}],"folders":[],"memberships":[],"messageIds":["m1","m2"],"idByMessage":{"m1":"f3","m2":"f4"}}"#
        );
        let with_folders = chat_favorites_dispatch(
            favorites.clone(),
            r#"{"type":"setFolders","folders":[{"id":"default","name":"默认","sortOrder":0,"createdAt":1,"updatedAt":2},{"id":"f","name":"人物","sortOrder":1,"createdAt":3,"updatedAt":4}]}"#.into(),
        )
        .expect("setFolders");
        let with_memberships = chat_favorites_dispatch(
            with_folders.clone(),
            r#"{"type":"setMemberships","memberships":[{"favoriteId":"f1","folderId":"default","addedAt":5},{"favoriteId":"f1","folderId":"f","addedAt":6}]}"#.into(),
        )
        .expect("setMemberships");
        assert_eq!(
            with_memberships,
            r#"{"favorites":[{"id":"f2","messageId":"m2"},{"id":"f1","messageId":null},{"id":"f3","messageId":"m1"},{"id":"f4","messageId":"m2"}],"folders":[{"id":"default","name":"默认","sortOrder":0,"createdAt":1,"updatedAt":2},{"id":"f","name":"人物","sortOrder":1,"createdAt":3,"updatedAt":4}],"memberships":[{"favoriteId":"f1","folderId":"default","addedAt":5},{"favoriteId":"f1","folderId":"f","addedAt":6}],"messageIds":["m1","m2"],"idByMessage":{"m1":"f3","m2":"f4"}}"#
        );
        // The emitted snapshot (with derived fields) restores to the same state.
        assert_eq!(
            chat_favorites_restore(Some(with_memberships.clone())),
            with_memberships
        );
        assert_eq!(
            chat_favorites_dispatch(with_memberships.clone(), r#"{"type":"reset"}"#.into()),
            Some(FAVORITES_DEFAULT.to_string())
        );
        assert_eq!(
            chat_favorites_dispatch(with_memberships.clone(), r#"{"type":"close"}"#.into()),
            Some(FAVORITES_DEFAULT.to_string())
        );
        assert_eq!(
            chat_favorites_dispatch(
                with_memberships.clone(),
                r#"{"type":"setFavorites","favorites":"no"}"#.into()
            ),
            None
        );
        assert_eq!(
            chat_favorites_dispatch(with_memberships, r#"{"type":"bogus"}"#.into()),
            None
        );
        assert_eq!(
            chat_favorites_dispatch("not json".into(), r#"{"type":"reset"}"#.into()),
            None
        );
    }
}
