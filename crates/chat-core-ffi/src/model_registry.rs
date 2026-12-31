//! UniFFI surface for the built-in model capability catalog (P0-7).
//!
//! All rules live in `chat_core::model_registry`; Kotlin/Swift adapters map
//! their own UI/platform models to these records and call these functions.
//! Full-table golden parity with the pre-migration Kotlin rules is asserted in
//! `chat_core::model_registry::tests`.

use std::collections::HashMap;

use chat_core::model_registry as registry;

/// Resolved model capabilities.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ModelInfo {
    pub id: String,
    pub display_name: String,
    pub supports_vision: bool,
    pub supports_thinking: bool,
    pub context_window: i32,
    pub max_output_tokens: Option<i32>,
    pub effort_levels: Option<Vec<String>>,
    /// `DEEPSEEK`, `EFFORT`, `REASONING_OBJECT` or `ENABLE_THINKING`.
    pub reasoning_wire: String,
    pub completion_token_field: bool,
}

/// Metadata advertised by a gateway `/models` listing for one model id.
#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct RemoteModelMetadata {
    pub name: Option<String>,
    pub supports_vision: Option<bool>,
    pub supports_thinking: Option<bool>,
    pub effort_levels: Option<Vec<String>>,
    pub reasoning_wire: Option<String>,
    pub max_output_tokens: Option<i32>,
}

/// User's manual capability override for one model id.
#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct ModelCapabilityOverride {
    pub vision: Option<bool>,
    pub thinking: Option<bool>,
    pub context_window: Option<i32>,
    pub reasoning_wire: Option<String>,
}

/// Adaptive-thinking metadata for a Claude model id.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ClaudeAdaptiveModel {
    pub context_window: i32,
    pub output_tokens: i32,
    pub efforts: Vec<String>,
    pub accepts_temperature: bool,
    pub explicit_display: bool,
    pub can_disable_thinking: bool,
}

impl From<registry::ModelInfo> for ModelInfo {
    fn from(value: registry::ModelInfo) -> Self {
        Self {
            id: value.id,
            display_name: value.display_name,
            supports_vision: value.supports_vision,
            supports_thinking: value.supports_thinking,
            context_window: value.context_window,
            max_output_tokens: value.max_output_tokens,
            effort_levels: value.effort_levels,
            reasoning_wire: value.reasoning_wire.as_str().to_string(),
            completion_token_field: value.completion_token_field,
        }
    }
}

impl From<registry::ClaudeAdaptiveModel> for ClaudeAdaptiveModel {
    fn from(value: registry::ClaudeAdaptiveModel) -> Self {
        Self {
            context_window: value.context_window,
            output_tokens: value.output_tokens,
            efforts: value.efforts,
            accepts_temperature: value.accepts_temperature,
            explicit_display: value.explicit_display,
            can_disable_thinking: value.can_disable_thinking,
        }
    }
}

impl From<RemoteModelMetadata> for registry::RemoteModelMetadata {
    fn from(value: RemoteModelMetadata) -> Self {
        Self {
            name: value.name,
            supports_vision: value.supports_vision,
            supports_thinking: value.supports_thinking,
            effort_levels: value.effort_levels,
            reasoning_wire: value
                .reasoning_wire
                .as_deref()
                .and_then(registry::ReasoningWire::parse),
            max_output_tokens: value.max_output_tokens,
        }
    }
}

impl From<ModelCapabilityOverride> for registry::ModelCapabilityOverride {
    fn from(value: ModelCapabilityOverride) -> Self {
        Self {
            vision: value.vision,
            thinking: value.thinking,
            context_window: value.context_window,
            reasoning_wire: value
                .reasoning_wire
                .as_deref()
                .and_then(registry::ReasoningWire::parse),
        }
    }
}

fn metadata_map(
    input: HashMap<String, RemoteModelMetadata>,
) -> HashMap<String, registry::RemoteModelMetadata> {
    input
        .into_iter()
        .map(|(model_id, metadata)| (model_id, metadata.into()))
        .collect()
}

fn override_map(
    input: HashMap<String, ModelCapabilityOverride>,
) -> HashMap<String, registry::ModelCapabilityOverride> {
    input
        .into_iter()
        .map(|(model_id, overrides)| (model_id, overrides.into()))
        .collect()
}

fn parse_provider(raw: &str) -> registry::ProviderKind {
    registry::ProviderKind::parse(raw)
}

/// Conservative context window for unknown models (`ModelInfo.DEFAULT_CONTEXT_WINDOW`).
#[uniffi::export]
pub fn default_context_window() -> i32 {
    registry::DEFAULT_CONTEXT_WINDOW
}

/// Default base URL for a provider preset.
#[uniffi::export]
pub fn provider_default_base_url(provider_kind: String) -> String {
    registry::provider_default_base_url(parse_provider(&provider_kind)).to_string()
}

/// Default model id for a provider preset.
#[uniffi::export]
pub fn provider_default_model(provider_kind: String) -> String {
    registry::provider_default_model(parse_provider(&provider_kind)).to_string()
}

/// Whether the provider's `/models` endpoint requires auth.
#[uniffi::export]
pub fn provider_model_list_needs_auth(provider_kind: String) -> bool {
    registry::provider_model_list_needs_auth(parse_provider(&provider_kind))
}

/// Built-in capability rows for a provider kind (`DEEPSEEK`, `OPENCODE_GO`,
/// `CUSTOM`). The DeepSeek table has 2 rows and OpenCode Go 32; custom is empty.
#[uniffi::export]
pub fn known_models(provider_kind: String) -> Vec<ModelInfo> {
    registry::known_models(parse_provider(&provider_kind))
        .into_iter()
        .map(Into::into)
        .collect()
}

/// Resolve one model's capabilities.
///
/// Precedence: manual override > remote metadata > built-in/baseline rules >
/// conservative defaults; context window also accepts a positive per-endpoint
/// value before the baseline. `metadata`/`overrides` are keyed by the exact
/// model id (case-sensitive), matching the Kotlin `Map` lookups.
#[uniffi::export]
pub fn resolve_model_info(
    provider_kind: String,
    model_id: String,
    context_windows: HashMap<String, i32>,
    metadata: HashMap<String, RemoteModelMetadata>,
    overrides: HashMap<String, ModelCapabilityOverride>,
) -> ModelInfo {
    registry::resolve_model_info(
        parse_provider(&provider_kind),
        &model_id,
        &context_windows,
        &metadata_map(metadata),
        &override_map(overrides),
    )
    .into()
}

/// Merge runtime-listed model ids with the built-in catalog.
///
/// An empty listing returns the provider's built-in table; otherwise each
/// listed id is resolved through `resolve_model_info`.
#[uniffi::export]
pub fn merge_models(provider_kind: String, remote_ids: Vec<String>) -> Vec<ModelInfo> {
    registry::merge_models(parse_provider(&provider_kind), &remote_ids)
        .into_iter()
        .map(Into::into)
        .collect()
}

/// Model-picker list: trimmed non-empty remote ids first (server order,
/// de-duplicated), then built-in ids not already listed.
#[uniffi::export]
pub fn picker_models(
    provider_kind: String,
    remote_ids: Vec<String>,
    context_windows: HashMap<String, i32>,
    metadata: HashMap<String, RemoteModelMetadata>,
    overrides: HashMap<String, ModelCapabilityOverride>,
) -> Vec<ModelInfo> {
    registry::picker_models(
        parse_provider(&provider_kind),
        &remote_ids,
        &context_windows,
        &metadata_map(metadata),
        &override_map(overrides),
    )
    .into_iter()
    .map(Into::into)
    .collect()
}

/// Clamp a requested output-token budget to a model's advertised maximum.
/// Non-positive requests yield `None`; a positive request without a known
/// maximum passes through unchanged.
#[uniffi::export]
pub fn clamp_output_tokens(requested: Option<i32>, max_output_tokens: Option<i32>) -> Option<i32> {
    let model = registry::ModelInfo {
        max_output_tokens,
        ..registry::ModelInfo::new("clamp-probe")
    };
    model.clamp_output_tokens(requested)
}

/// Match the nearest advertised enabled effort; unknown models pass the
/// request through, and explicitly disabled/off levels never win.
#[uniffi::export]
pub fn resolve_reasoning_effort(
    requested: Option<String>,
    effort_levels: Option<Vec<String>>,
) -> Option<String> {
    registry::resolve_reasoning_effort(requested.as_deref(), effort_levels.as_deref())
}

/// Effort that must remain active for thinking models whose wire is `EFFORT`
/// (mandatory Gemini 3/4 + 2.5 Pro and modern GPT baselines).
#[uniffi::export]
pub fn minimum_required_effort(
    model_id: String,
    supports_thinking: bool,
    reasoning_wire: String,
    effort_levels: Option<Vec<String>>,
) -> Option<String> {
    let wire = registry::ReasoningWire::parse(&reasoning_wire).unwrap_or_default();
    registry::minimum_required_effort(
        &model_id,
        supports_thinking,
        wire,
        effort_levels.as_deref(),
    )
}

/// Effort to send when thinking is disabled: the first explicit off level
/// (`none`/`off`/`disabled`), otherwise the minimum required effort.
#[uniffi::export]
pub fn disabled_reasoning_effort(
    model_id: String,
    supports_thinking: bool,
    reasoning_wire: String,
    effort_levels: Option<Vec<String>>,
) -> Option<String> {
    let wire = registry::ReasoningWire::parse(&reasoning_wire).unwrap_or_default();
    registry::disabled_reasoning_effort(
        &model_id,
        supports_thinking,
        wire,
        effort_levels.as_deref(),
    )
}

/// Baseline capabilities inferred from a model id alone (Gemini, modern
/// Claude/GPT, legacy OpenAI-compatible ids). `None` for unknown ids.
#[uniffi::export]
pub fn compatible_baseline(model_id: String) -> Option<ModelInfo> {
    registry::compatible_baseline(&model_id).map(Into::into)
}

/// Modern Claude baseline (adaptive specs plus the 4.5/4/3.7 family).
#[uniffi::export]
pub fn modern_claude_baseline(model_id: String) -> Option<ModelInfo> {
    registry::modern_claude_baseline(&model_id).map(Into::into)
}

/// Modern GPT baseline (limits, effort levels, completion-token field).
#[uniffi::export]
pub fn modern_gpt_baseline(model_id: String) -> Option<ModelInfo> {
    registry::modern_gpt_baseline(&model_id).map(Into::into)
}

/// Claude adaptive-thinking metadata derived from a model id.
#[uniffi::export]
pub fn claude_adaptive_model(model_id: String) -> Option<ClaudeAdaptiveModel> {
    registry::claude_adaptive_model(&model_id).map(Into::into)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn metadata(
        name: &str,
        vision: Option<bool>,
        thinking: Option<bool>,
        efforts: Option<&[&str]>,
        max_output: Option<i32>,
    ) -> RemoteModelMetadata {
        RemoteModelMetadata {
            name: Some(name.to_string()),
            supports_vision: vision,
            supports_thinking: thinking,
            effort_levels: efforts.map(|levels| {
                levels.iter().map(|level| level.to_string()).collect()
            }),
            reasoning_wire: None,
            max_output_tokens: max_output,
        }
    }

    #[test]
    fn known_models_expose_builtin_tables() {
        let deepseek = known_models("DEEPSEEK".to_string());
        assert_eq!(
            deepseek.iter().map(|model| model.id.as_str()).collect::<Vec<_>>(),
            ["deepseek-flash", "deepseek-v4-pro"]
        );
        assert!(deepseek[0].supports_vision);
        assert!(!deepseek[1].supports_vision);
        assert_eq!(known_models("OPENCODE_GO".to_string()).len(), 32);
        assert!(known_models("CUSTOM".to_string()).is_empty());
        assert_eq!(default_context_window(), 128_000);
        assert_eq!(
            provider_default_base_url("DEEPSEEK".to_string()),
            "https://api.deepseek.com"
        );
        assert_eq!(
            provider_default_base_url("OPENCODE_GO".to_string()),
            "https://opencode.ai/zen/go/v1"
        );
        assert_eq!(provider_default_base_url("CUSTOM".to_string()), "");
        assert_eq!(
            provider_default_model("DEEPSEEK".to_string()),
            "deepseek-flash"
        );
        assert_eq!(
            provider_default_model("OPENCODE_GO".to_string()),
            "deepseek-v4-flash"
        );
        assert_eq!(provider_default_model("CUSTOM".to_string()), "");
        assert!(provider_model_list_needs_auth("DEEPSEEK".to_string()));
        assert!(!provider_model_list_needs_auth("OPENCODE_GO".to_string()));
        assert!(provider_model_list_needs_auth("CUSTOM".to_string()));
    }

    #[test]
    fn resolve_model_info_applies_override_remote_baseline_precedence() {
        let mut context_windows = HashMap::new();
        context_windows.insert("deepseek-flash".to_string(), 65_536);
        let mut metadata_map = HashMap::new();
        metadata_map.insert(
            "deepseek-flash".to_string(),
            metadata("Gateway Flash", Some(true), Some(false), Some(&["high", "max"]), Some(2048)),
        );
        let mut override_map = HashMap::new();
        override_map.insert(
            "deepseek-flash".to_string(),
            ModelCapabilityOverride {
                vision: Some(false),
                thinking: Some(true),
                context_window: Some(32_768),
                reasoning_wire: Some("EFFORT".to_string()),
            },
        );
        let model = resolve_model_info(
            "CUSTOM".to_string(),
            "deepseek-flash".to_string(),
            context_windows,
            metadata_map,
            override_map,
        );
        assert_eq!(model.id, "deepseek-flash");
        assert_eq!(model.display_name, "Gateway Flash");
        assert!(!model.supports_vision);
        assert!(model.supports_thinking);
        assert_eq!(model.context_window, 32_768);
        assert_eq!(model.max_output_tokens, Some(2048));
        assert_eq!(model.reasoning_wire, "EFFORT");
        // Manual thinking=true with remote supportsThinking=false drops the
        // remote levels; deepseek-flash baseline has none.
        assert_eq!(model.effort_levels, None);
        assert!(!model.completion_token_field);

        let unknown = resolve_model_info(
            "CUSTOM".to_string(),
            "some-unknown-model".to_string(),
            HashMap::new(),
            HashMap::new(),
            HashMap::new(),
        );
        assert_eq!(unknown.context_window, 128_000);
        assert!(!unknown.supports_vision);
        assert!(!unknown.supports_thinking);
        assert_eq!(unknown.reasoning_wire, "EFFORT");

        // Provider tables differ for the same id: OpenCode flash has no vision.
        let opencode_flash = resolve_model_info(
            "OPENCODE_GO".to_string(),
            "deepseek-flash".to_string(),
            HashMap::new(),
            HashMap::new(),
            HashMap::new(),
        );
        assert!(!opencode_flash.supports_vision);
        assert_eq!(opencode_flash.display_name, "DeepSeek Flash");
    }

    #[test]
    fn picker_and_merge_cover_empty_and_remote_listing_cases() {
        let picker = picker_models(
            "DEEPSEEK".to_string(),
            vec![" deepseek-v4-pro ".to_string(), "  ".to_string(), "deepseek-v4-pro".to_string()],
            HashMap::new(),
            HashMap::new(),
            HashMap::new(),
        );
        assert_eq!(
            picker.iter().map(|model| model.id.as_str()).collect::<Vec<_>>(),
            ["deepseek-v4-pro", "deepseek-flash"]
        );
        assert!(picker_models(
            "CUSTOM".to_string(),
            Vec::new(),
            HashMap::new(),
            HashMap::new(),
            HashMap::new(),
        )
        .is_empty());
        assert_eq!(merge_models("DEEPSEEK".to_string(), Vec::new()).len(), 2);
        assert_eq!(
            merge_models("OPENCODE_GO".to_string(), vec!["brand-new-model".to_string()])[0].id,
            "brand-new-model"
        );
        assert_eq!(
            merge_models("OPENCODE_GO".to_string(), vec!["brand-new-model".to_string()])[0]
                .context_window,
            128_000
        );
    }

    #[test]
    fn effort_baseline_and_clamp_helpers_match_contract() {
        assert_eq!(clamp_output_tokens(Some(4096), Some(1024)), Some(1024));
        assert_eq!(clamp_output_tokens(Some(512), Some(1024)), Some(512));
        assert_eq!(clamp_output_tokens(Some(0), Some(1024)), None);
        assert_eq!(clamp_output_tokens(Some(4096), None), Some(4096));
        assert_eq!(clamp_output_tokens(None, Some(1024)), None);

        assert_eq!(
            resolve_reasoning_effort(
                Some("max".to_string()),
                Some(vec!["low".to_string(), "high".to_string()]),
            ),
            Some("high".to_string())
        );
        assert_eq!(
            resolve_reasoning_effort(Some("custom".to_string()), None),
            Some("custom".to_string())
        );
        assert_eq!(
            minimum_required_effort(
                "gpt-5.2".to_string(),
                true,
                "EFFORT".to_string(),
                None,
            ),
            None
        );
        assert_eq!(
            minimum_required_effort(
                "google/gemini-3.8-flash".to_string(),
                true,
                "EFFORT".to_string(),
                None,
            ),
            Some("low".to_string())
        );
        assert_eq!(
            disabled_reasoning_effort(
                "gpt-5.2".to_string(),
                true,
                "EFFORT".to_string(),
                None,
            ),
            None
        );
        // Without advertised levels the baseline "none" is only reachable via
        // minimumRequiredEffort's explicit-off short circuit, which yields None.
        assert_eq!(
            disabled_reasoning_effort(
                "gemini-2.5-flash".to_string(),
                true,
                "EFFORT".to_string(),
                None,
            ),
            None
        );
        // With the advertised levels (what resolveModelInfo returns) the
        // explicit off level wins.
        assert_eq!(
            disabled_reasoning_effort(
                "gemini-2.5-flash".to_string(),
                true,
                "EFFORT".to_string(),
                Some(vec![
                    "none".to_string(),
                    "low".to_string(),
                    "medium".to_string(),
                    "high".to_string(),
                ]),
            ),
            Some("none".to_string())
        );

        let baseline = compatible_baseline("openai/gpt-6.2-astra-2026-11-17".to_string())
            .expect("GPT baseline");
        assert_eq!(baseline.context_window, 1_050_000);
        assert_eq!(baseline.max_output_tokens, Some(128_000));
        assert_eq!(baseline.reasoning_wire, "EFFORT");
        assert!(baseline.completion_token_field);
        assert!(compatible_baseline("totally-unknown-model".to_string()).is_none());

        let adaptive = claude_adaptive_model("anthropic/claude-opus-5.5".to_string())
            .expect("adaptive Claude");
        assert_eq!(adaptive.context_window, 1_000_000);
        assert_eq!(adaptive.output_tokens, 128_000);
        assert!(!adaptive.can_disable_thinking);
        assert!(claude_adaptive_model("claude-opus-4-5".to_string()).is_none());
        assert_eq!(
            modern_claude_baseline("claude-opus-4-5".to_string())
                .expect("legacy Claude")
                .max_output_tokens,
            Some(64_000)
        );
        assert_eq!(
            modern_gpt_baseline("gpt-5-pro".to_string())
                .expect("GPT baseline")
                .max_output_tokens,
            Some(272_000)
        );
    }
}
