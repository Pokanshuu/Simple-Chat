//! P1-1 `SettingsCore` UniFFI surface.
//!
//! `SettingsCore` owns the settings read snapshot and the chat-domain stored
//! settings root; the stateless routing/rules below used to be hand-written
//! JNI entry points. Every function here is synchronous and pure
//! (clock values are passed in by the host). Payload/response JSON is kept for
//! the large `StoredSettings` DTO and existing preference-request dialects;
//! the command/plan/error envelope is typed.

use std::sync::Mutex;

use chat_runtime::settings_core::{
    SettingsCoreError, SettingsCoreState, SettingsPlanKind, SettingsPlanResult,
};
use chat_runtime::{
    agent_session, agent_session_plan, api_endpoint_rules, api_key, endpoint_rules, image_route,
    search_route, settings_model_ids, settings_profiles, settings_routing, thinking_display,
    web_search_state,
};

/// Actionable settings failures (input / missing entity / conflict / unsupported).
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum SettingsError {
    #[error("invalid settings request: {0}")]
    Invalid(String),
    #[error("settings entity not found: {0}")]
    NotFound(String),
    #[error("settings conflict: {0}")]
    Conflict(String),
    #[error("unsupported settings request: {0}")]
    Unsupported(String),
}

impl From<SettingsCoreError> for SettingsError {
    fn from(value: SettingsCoreError) -> Self {
        match value {
            SettingsCoreError::Invalid(message) => Self::Invalid(message),
            SettingsCoreError::NotFound(message) => Self::NotFound(message),
            SettingsCoreError::Unsupported(message) => Self::Unsupported(message),
        }
    }
}

/// One settings domain command. The request payload keeps the existing JSON
/// dialect; the variant itself is the typed command.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum SettingsCommand {
    Appearance { request_json: String },
    Theme { request_json: String },
    Behavior { request_json: String },
    Config { request_json: String },
    Connection { request_json: String },
    Profiles { request_json: String },
    ProfileGet { request_json: String },
}

impl SettingsCommand {
    fn into_parts(self) -> (SettingsPlanKind, String) {
        match self {
            Self::Appearance { request_json } => (SettingsPlanKind::Appearance, request_json),
            Self::Theme { request_json } => (SettingsPlanKind::Theme, request_json),
            Self::Behavior { request_json } => (SettingsPlanKind::Behavior, request_json),
            Self::Config { request_json } => (SettingsPlanKind::Config, request_json),
            Self::Connection { request_json } => (SettingsPlanKind::Connection, request_json),
            Self::Profiles { request_json } => (SettingsPlanKind::Profiles, request_json),
            Self::ProfileGet { request_json } => (SettingsPlanKind::ProfileGet, request_json),
        }
    }
}

/// One DataStore patch produced by a settings plan.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SettingsPatch {
    pub key: String,
    /// `string` / `bool` / `int` / `float` / `long` / `stringSet`.
    pub kind: String,
    /// JSON-encoded value; `None` removes the preference key.
    pub value_json: Option<String>,
}

/// Typed outcome of a settings plan.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum SettingsOutcome {
    Accepted,
    Rejected { reason: String },
    ReloadRequired,
}

/// A planned settings write/read. `result_json` is only set for `ProfileGet`;
/// `raw_json` mirrors the planner output for adapters that still parse JSON.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SettingsPlan {
    pub patches: Vec<SettingsPatch>,
    pub outcome: SettingsOutcome,
    pub result_json: Option<String>,
    pub raw_json: String,
}

impl From<SettingsPlanResult> for SettingsPlan {
    fn from(value: SettingsPlanResult) -> Self {
        let outcome = match &value.error {
            Some(reason) => SettingsOutcome::Rejected {
                reason: reason.clone(),
            },
            None => SettingsOutcome::Accepted,
        };
        Self {
            patches: value
                .patches
                .into_iter()
                .map(|patch| SettingsPatch {
                    key: patch.key,
                    kind: patch.kind,
                    value_json: patch.value_json,
                })
                .collect(),
            outcome,
            result_json: value.result_json,
            raw_json: value.raw_json,
        }
    }
}

/// Settings state + chat-domain stored-settings root (P1-1).
///
/// One `Mutex` guards the decoded snapshot and the chat-domain derived state.
/// Hosts keep DataStore, SecretBox, OkHttp and the Compose mirror.
#[derive(uniffi::Object)]
pub struct SettingsCore {
    inner: Mutex<SettingsCoreState>,
}

#[uniffi::export]
impl SettingsCore {
    /// `restore_stored_json` is a previous `stored_snapshot()` result; invalid
    /// input starts from the default snapshot.
    #[uniffi::constructor]
    pub fn new(restore_stored_json: Option<String>) -> Self {
        Self {
            inner: Mutex::new(SettingsCoreState::new(restore_stored_json.as_deref())),
        }
    }

    /// Decode raw DataStore preferences into the full `StoredSettings` JSON and
    /// remember it as the current read snapshot.
    pub fn decode(&self, payload_json: String) -> Result<String, SettingsError> {
        let mut state = self.lock();
        state.decode(&payload_json).map_err(Into::into)
    }

    /// Plan one settings command and return typed patches + outcome.
    pub fn plan(&self, command: SettingsCommand) -> Result<SettingsPlan, SettingsError> {
        let (kind, request_json) = command.into_parts();
        let mut state = self.lock();
        state
            .plan(kind, &request_json)
            .map(Into::into)
            .map_err(Into::into)
    }

    /// Last decoded `StoredSettings` JSON, if `decode` has succeeded.
    pub fn snapshot(&self) -> Option<String> {
        self.lock().snapshot()
    }

    /// Publish a `StoredSettings` object (for example the value decoded by
    /// `decode`) into the chat-domain root and return the recomputed snapshot.
    pub fn publish_stored_settings(&self, settings_json: String) -> Result<String, SettingsError> {
        let mut state = self.lock();
        state
            .publish_stored_settings(&settings_json)
            .map_err(Into::into)
    }

    /// Reset the chat-domain root to the default snapshot.
    pub fn reset_stored_settings(&self) -> Result<String, SettingsError> {
        let mut state = self.lock();
        state.reset_stored_settings().map_err(Into::into)
    }

    /// Current chat-domain root snapshot JSON.
    pub fn stored_snapshot(&self) -> Result<String, SettingsError> {
        self.lock().stored_snapshot().map_err(Into::into)
    }
}

impl SettingsCore {
    fn lock(&self) -> std::sync::MutexGuard<'_, SettingsCoreState> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

// ---------------------------------------------------------------------------
// Settings / model-id helpers
// ---------------------------------------------------------------------------

/// Newline-separated model ids, deduped and capped at 500.
#[uniffi::export]
pub fn settings_model_ids_encode(ids: Vec<String>) -> String {
    settings_model_ids::encode(&ids)
}

#[uniffi::export]
pub fn settings_model_ids_decode(raw: String) -> Vec<String> {
    settings_model_ids::decode(&raw)
}

/// P1-5: default name for a newly created API profile (`base`, `base 2`, ...;
/// first free suffix, collisions compared after trimming).
#[uniffi::export]
pub fn settings_unique_profile_name(base: String, existing: Vec<String>) -> String {
    settings_profiles::unique_profile_name(&base, &existing)
}

// ---------------------------------------------------------------------------
// Provider / endpoint routing
// ---------------------------------------------------------------------------

/// Resolve the wire protocol (`ANTHROPIC` / `OPENAI` / `OPENAI_RESPONSES`).
#[uniffi::export]
pub fn api_style_resolve(provider_kind: String, configured_id: String, base_url: String) -> String {
    settings_routing::ApiStyle::resolve(&provider_kind, &configured_id, &base_url)
        .as_str()
        .to_string()
}

#[uniffi::export]
pub fn is_official_deepseek_endpoint(base_url: String) -> bool {
    settings_routing::is_official_deepseek_endpoint(&base_url)
}

#[uniffi::export]
pub fn is_official_openai_endpoint(base_url: String) -> bool {
    settings_routing::is_official_openai_endpoint(&base_url)
}

#[uniffi::export]
pub fn effective_model_id(base_url: String, model_id: String) -> String {
    settings_routing::effective_model_id(&base_url, &model_id)
}

#[uniffi::export]
pub fn official_chat_root(base_url: String) -> Option<String> {
    endpoint_rules::official_chat_root(&base_url)
}

#[uniffi::export]
pub fn open_ai_versioned_base(base_url: String) -> String {
    endpoint_rules::open_ai_versioned_base(&base_url)
}

#[uniffi::export]
pub fn chat_completions_url(base_url: String) -> String {
    endpoint_rules::chat_completions_url(&base_url)
}

#[uniffi::export]
pub fn models_url(base_url: String) -> String {
    endpoint_rules::models_url(&base_url)
}

#[uniffi::export]
pub fn supports_anthropic_prompt_caching(base_url: String) -> bool {
    endpoint_rules::supports_anthropic_prompt_caching(&base_url)
}

#[uniffi::export]
pub fn service_api_endpoint(
    chat_base_url: String,
    configured_base_url: String,
    path: String,
) -> Option<String> {
    endpoint_rules::service_api_endpoint(&chat_base_url, &configured_base_url, &path)
}

#[uniffi::export]
pub fn claude_version_for(base_url: String) -> Option<String> {
    api_endpoint_rules::claude_version_for(&base_url).map(str::to_string)
}

#[uniffi::export]
pub fn anthropic_messages_url(base_url: String) -> String {
    api_endpoint_rules::anthropic_messages_url(&base_url)
}

#[uniffi::export]
pub fn responses_url(base_url: String) -> Option<String> {
    api_endpoint_rules::responses_url(&base_url)
}

/// JSON request plan for the provider model-listing call (`url`, `headers`, ...).
#[uniffi::export]
pub fn model_listing_plan(base_url: String, api_key: String, api_style: String) -> String {
    api_endpoint_rules::model_listing_plan(&base_url, &api_key, &api_style).to_string()
}

// ---------------------------------------------------------------------------
// API key cleanup / header safety
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn api_key_normalize(raw: String) -> String {
    api_key::normalize(&raw)
}

#[uniffi::export]
pub fn api_key_is_header_safe(key: String) -> bool {
    api_key::is_header_safe(&key)
}

/// First code point that cannot go in an HTTP header; `None` when clean.
#[uniffi::export]
pub fn api_key_first_illegal_code(key: String) -> Option<i32> {
    api_key::first_illegal_code(&key)
}

// ---------------------------------------------------------------------------
// Search routing and tool gating
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn agent_search_route_resolve(
    base_url: String,
    model_id: String,
    style: String,
    image_tool: bool,
    independent: bool,
) -> String {
    search_route::resolve_search_route(&base_url, &model_id, &style, image_tool, independent)
        .as_str()
        .to_string()
}

#[uniffi::export]
pub fn normalized_open_ai_model(model: String) -> String {
    search_route::normalized_open_ai_model(&model)
}

#[uniffi::export]
pub fn uses_automatic_open_ai_search(model: String, style: String) -> bool {
    search_route::uses_automatic_open_ai_search(&model, &style)
}

#[uniffi::export]
pub fn supports_open_ai_search_tool(base_url: String, model_id: String, style: String) -> bool {
    search_route::supports_open_ai_search_tool(&base_url, &model_id, &style)
}

/// Typed effective web-search state (`automatic` / `supports` / `liveSwitch` /
/// `effective` / `canToggle`).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WebSearchStatePlan {
    pub automatic: bool,
    pub supports: bool,
    pub live_switch: bool,
    pub effective: bool,
    pub can_toggle: bool,
}

#[uniffi::export]
pub fn web_search_state_plan(request_json: String) -> Result<WebSearchStatePlan, SettingsError> {
    let state = web_search_state::plan_state(&request_json)
        .ok_or_else(|| SettingsError::Invalid("web search state request was rejected".into()))?;
    Ok(WebSearchStatePlan {
        automatic: state.automatic,
        supports: state.supports,
        live_switch: state.live_switch,
        effective: state.effective,
        can_toggle: state.can_toggle,
    })
}

// ---------------------------------------------------------------------------
// Image generation routing
// ---------------------------------------------------------------------------

/// Result of validating the image API connection base.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ImageConnectionResult {
    pub ok: bool,
    pub url: Option<String>,
    pub error: Option<String>,
}

#[uniffi::export]
pub fn image_connection_base(
    chat_base_url: String,
    configured_base_url: String,
    reuse_chat_key: bool,
) -> ImageConnectionResult {
    match image_route::connection_base(&chat_base_url, &configured_base_url, reuse_chat_key) {
        Ok(url) => ImageConnectionResult {
            ok: true,
            url: Some(url),
            error: None,
        },
        Err(error) => ImageConnectionResult {
            ok: false,
            url: None,
            error: Some(error.code().to_string()),
        },
    }
}

/// Preview aspect ratio, or `None` when adapter/size cannot produce one.
#[uniffi::export]
pub fn image_preview_aspect_ratio(
    adapter: String,
    size: String,
    aspect_ratio: String,
) -> Option<f32> {
    image_route::preview_aspect_ratio(&adapter, &size, &aspect_ratio)
}

#[uniffi::export]
pub fn native_image_adapter(
    native_responses_enabled: bool,
    image_generation_enabled: bool,
    model: String,
    resolved_api_style: String,
) -> Option<String> {
    image_route::native_image_adapter(
        native_responses_enabled,
        image_generation_enabled,
        &model,
        &resolved_api_style,
    )
}

#[uniffi::export]
pub fn normalized_gemini_model(model: String) -> String {
    image_route::normalized_gemini_model(&model)
}

#[uniffi::export]
pub fn uses_gemini_interactions(model: String) -> bool {
    image_route::uses_gemini_interactions(&model)
}

// ---------------------------------------------------------------------------
// Thinking display policy
// ---------------------------------------------------------------------------

/// Typed thinking display policy (legacy migration result).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ThinkingPolicy {
    pub expand: bool,
    pub during: String,
    pub after: String,
}

fn during_name(value: thinking_display::ThinkingDuring) -> String {
    match value {
        thinking_display::ThinkingDuring::Full => "FULL",
        thinking_display::ThinkingDuring::Partial => "PARTIAL",
    }
    .to_string()
}

fn after_name(value: thinking_display::ThinkingAfter) -> String {
    match value {
        thinking_display::ThinkingAfter::Expand => "EXPAND",
        thinking_display::ThinkingAfter::Collapse => "COLLAPSE",
    }
    .to_string()
}

fn during_value(name: &str) -> thinking_display::ThinkingDuring {
    match name {
        "PARTIAL" => thinking_display::ThinkingDuring::Partial,
        _ => thinking_display::ThinkingDuring::Full,
    }
}

fn after_value(name: &str) -> thinking_display::ThinkingAfter {
    match name {
        "COLLAPSE" => thinking_display::ThinkingAfter::Collapse,
        _ => thinking_display::ThinkingAfter::Expand,
    }
}

#[uniffi::export]
pub fn thinking_from_legacy_auto_collapse(auto_collapse: Option<bool>) -> ThinkingPolicy {
    let policy = thinking_display::from_legacy_auto_collapse(auto_collapse);
    ThinkingPolicy {
        expand: policy.expand,
        during: during_name(policy.during),
        after: after_name(policy.after),
    }
}

#[uniffi::export]
pub fn thinking_effective_during(expand: bool, during: String) -> String {
    during_name(thinking_display::effective_during(
        expand,
        during_value(&during),
    ))
}

#[uniffi::export]
pub fn thinking_effective_after(expand: bool, after: String) -> String {
    after_name(thinking_display::effective_after(
        expand,
        after_value(&after),
    ))
}

#[uniffi::export]
pub fn thinking_expanded_by_default(
    reasoning_streaming: bool,
    expand: bool,
    during: String,
    after: String,
) -> bool {
    thinking_display::thinking_expanded_by_default(
        reasoning_streaming,
        expand,
        during_value(&during),
        after_value(&after),
    )
}

#[uniffi::export]
pub fn resolve_thinking_expanded(
    override_value: Option<bool>,
    reasoning_streaming: bool,
    expand: bool,
    during: String,
    after: String,
) -> bool {
    thinking_display::resolve_thinking_expanded(
        override_value,
        reasoning_streaming,
        expand,
        during_value(&during),
        after_value(&after),
    )
}

#[uniffi::export]
pub fn should_animate_thinking_expand(
    char_count: i32,
    content_height_px: i32,
    viewport_height_px: i32,
) -> bool {
    thinking_display::should_animate_thinking_expand(
        char_count,
        content_height_px,
        viewport_height_px,
    )
}

// ---------------------------------------------------------------------------
// Agent session (tool freeze contract)
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn official_flash(base_url: String, model_id: String) -> bool {
    agent_session_plan::official_flash(&base_url, &model_id)
}

#[uniffi::export]
pub fn search_api_configured(
    enabled: bool,
    reuse_chat_key: bool,
    chat_key_present: bool,
    encrypted_key_present: bool,
    chat_base_url: String,
    configured_base_url: String,
    search_path: String,
) -> bool {
    agent_session_plan::search_api_configured(
        enabled,
        reuse_chat_key,
        chat_key_present,
        encrypted_key_present,
        &chat_base_url,
        &configured_base_url,
        &search_path,
    )
}

/// Plan the frozen tool contract JSON; the request carries `nowMillis`.
#[uniffi::export]
pub fn agent_session_plan(request_json: String) -> Result<String, SettingsError> {
    agent_session_plan::plan(&request_json)
        .ok_or_else(|| SettingsError::Invalid("agent session plan request was rejected".into()))
}

/// Canonical encode with schemaVersion=1; `now_millis` fills a missing
/// `createdAt`.
#[uniffi::export]
pub fn agent_session_encode(
    snapshot_json: String,
    now_millis: i64,
) -> Result<String, SettingsError> {
    agent_session::encode_snapshot_at(&snapshot_json, now_millis)
        .ok_or_else(|| SettingsError::Invalid("agent session snapshot was rejected".into()))
}

/// Parse a persisted contract; `now_millis` fills a missing `createdAt`.
#[uniffi::export]
pub fn agent_session_parse(raw: String, now_millis: i64) -> String {
    agent_session::parse_result_json_at(&raw, now_millis)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn settings_core_decodes_plans_publishes_and_restores() {
        let core = SettingsCore::new(None);
        let payload = r#"{"prefs":{},"decryptedApiKey":"","legacyProfileName":"DeepSeek","minPanelOpacity":0.36}"#;
        let decoded = core.decode(payload.to_string()).unwrap();
        assert!(decoded.contains(r#""providerId":"DEEPSEEK""#));
        assert_eq!(core.snapshot().as_deref(), Some(decoded.as_str()));

        let request = r#"{"op":"setThemeMode","prefs":{},"value":"DARK"}"#.to_string();
        let plan = core
            .plan(SettingsCommand::Appearance { request_json: request })
            .unwrap();
        assert_eq!(plan.outcome, SettingsOutcome::Accepted);
        assert_eq!(plan.patches.len(), 1);
        assert_eq!(plan.patches[0].key, "theme_mode");
        assert_eq!(plan.patches[0].value_json.as_deref(), Some("\"DARK\""));

        let rejected = core
            .plan(SettingsCommand::Appearance {
                request_json: r#"{"op":"bogus","prefs":{}}"#.to_string(),
            })
            .unwrap_err();
        assert!(matches!(rejected, SettingsError::Invalid(_)));

        let settings = r#"{"providerId":"CUSTOM","baseUrl":"https://one.example/v1","modelId":"m1","apiKey":"sk-live","modelIds":["m1"],"modelContextWindows":{"m1":32000}}"#;
        let snapshot = core.publish_stored_settings(settings.to_string()).unwrap();
        assert!(snapshot.contains(r#""hasKey":true"#));
        assert!(snapshot.contains(r#""providerKind":"CUSTOM""#));
        assert!(snapshot.contains(r#""apiStyle":"OPENAI""#));
        assert!(snapshot.contains(r#""endpointChanged":true"#));

        let restored = SettingsCore::new(Some(snapshot.clone()));
        let restored_snapshot = restored.stored_snapshot().unwrap();
        assert!(restored_snapshot.contains(r#""hasKey":true"#));
        assert!(restored_snapshot.contains(r#""providerKind":"CUSTOM""#));
        // Restore drops diff baselines, exactly like the old JNI state machine.
        assert!(restored_snapshot.contains(r#""endpointChanged":false"#));
        let reset = core.reset_stored_settings().unwrap();
        assert!(reset.contains(r#""hasKey":false"#));
    }

    #[test]
    fn routing_helpers_are_exposed_over_uniffi() {
        assert_eq!(
            api_style_resolve(
                "DEEPSEEK".into(),
                "AUTO".into(),
                "https://api.deepseek.com".into(),
            ),
            "ANTHROPIC"
        );
        assert_eq!(api_key_normalize(" sk-a b ".into()), "sk-ab");
        assert!(api_key_is_header_safe("sk-abc".into()));
        assert_eq!(api_key_first_illegal_code("sk-你".into()), Some(0x4f60));
        assert!(official_flash(
            "https://api.deepseek.com".into(),
            "deepseek-flash".into(),
        ));
        assert_eq!(
            thinking_from_legacy_auto_collapse(Some(false)),
            ThinkingPolicy {
                expand: true,
                during: "PARTIAL".into(),
                after: "EXPAND".into()
            }
        );
        let state = web_search_state_plan(
            r#"{"baseUrl":"https://api.deepseek.com","modelId":"deepseek-flash","apiStyle":"ANTHROPIC","manualSwitch":true,"activeProfileId":"a","routeProfileId":"a"}"#.to_string(),
        )
        .unwrap();
        assert!(state.effective);
        assert!(state.can_toggle);
    }

    #[test]
    fn agent_session_uses_host_supplied_clock() {
        let request = r#"{"providerId":"DEEPSEEK","baseUrl":"https://api.deepseek.com","modelId":"deepseek-flash","apiStyle":"ANTHROPIC","webSearch":false,"hasConfiguredSearchApi":false,"crossChatMemory":true,"imageGenEnabled":false,"nativeResponsesEnabled":false,"nowMillis":42}"#;
        let raw = agent_session_plan(request.to_string()).unwrap();
        assert!(raw.contains(r#""createdAt":42"#));
        let parsed = agent_session_parse(raw, 99);
        assert!(parsed.contains(r#""status":"valid""#));
        let encoded = agent_session_encode(
            r#"{"providerId":"P","modelId":"M","apiStyleId":"OPENAI"}"#.to_string(),
            123,
        )
        .unwrap();
        assert!(encoded.contains(r#""createdAt":123"#));
    }
}
