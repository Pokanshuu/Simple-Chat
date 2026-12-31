//! Built-in model capability catalog and derivation rules (P0-7).
//!
//! This module is the single source of truth for:
//! - the per-provider built-in tables (DeepSeek, OpenCode Go) and their ids;
//! - merging manual overrides, remote listing metadata and baseline rules
//!   (`find` / `resolve_model_info`);
//! - picker ordering (`picker_models`) and the provider-listing merge;
//! - model-id baselines: Gemini, modern Claude (adaptive + legacy), modern GPT,
//!   and legacy OpenAI-compatible ids;
//! - effort selection (`resolve_reasoning_effort`, `minimum_required_effort`,
//!   `disabled_reasoning_effort`), output clamping and `ClaudeAdaptiveModel`.
//!
//! The rules were migrated verbatim from the former Kotlin
//! `net/Provider.kt` + `net/ModernModelCatalog.kt`. A golden fixture produced
//! by compiling the pre-migration Kotlin rules (`model_registry_golden.json`)
//! is asserted by the tests below. Everything here is pure: no IO, clock,
//! random or platform state. The FFI surface lives in
//! `chat-core-ffi::model_registry`.

use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;

pub const DEFAULT_CONTEXT_WINDOW: i32 = 128_000;
pub const DEEPSEEK_FLASH: &str = "deepseek-flash";
pub const DEEPSEEK_PRO: &str = "deepseek-v4-pro";

/// Which wire parameter carries reasoning/thinking for a model.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ReasoningWire {
    #[default]
    Deepseek,
    Effort,
    ReasoningObject,
    EnableThinking,
}

impl ReasoningWire {
    /// Levels that explicitly disable reasoning. Kept in sync with the old
    /// Kotlin `ReasoningWire.offLevels`.
    pub const OFF_LEVELS: [&'static str; 3] = ["none", "off", "disabled"];

    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Deepseek => "DEEPSEEK",
            Self::Effort => "EFFORT",
            Self::ReasoningObject => "REASONING_OBJECT",
            Self::EnableThinking => "ENABLE_THINKING",
        }
    }

    pub fn parse(raw: &str) -> Option<Self> {
        match raw {
            "DEEPSEEK" => Some(Self::Deepseek),
            "EFFORT" => Some(Self::Effort),
            "REASONING_OBJECT" => Some(Self::ReasoningObject),
            "ENABLE_THINKING" => Some(Self::EnableThinking),
            _ => None,
        }
    }

    pub fn is_off_level(level: &str) -> bool {
        Self::OFF_LEVELS.contains(&level)
    }
}

/// Provider kinds that own a built-in table. Unknown wire values map to
/// `Custom`, which has no built-in table.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ProviderKind {
    Deepseek,
    OpenCodeGo,
    Custom,
}

impl ProviderKind {
    pub fn parse(raw: &str) -> Self {
        match raw {
            "DEEPSEEK" => Self::Deepseek,
            "OPENCODE_GO" => Self::OpenCodeGo,
            _ => Self::Custom,
        }
    }

    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Deepseek => "DEEPSEEK",
            Self::OpenCodeGo => "OPENCODE_GO",
            Self::Custom => "CUSTOM",
        }
    }
}

/// Default base URL for a provider preset (`ProviderKind.defaultBaseUrl`).
pub const fn provider_default_base_url(kind: ProviderKind) -> &'static str {
    match kind {
        ProviderKind::Deepseek => "https://api.deepseek.com",
        ProviderKind::OpenCodeGo => "https://opencode.ai/zen/go/v1",
        ProviderKind::Custom => "",
    }
}

/// Default model id for a provider preset (`ProviderKind.defaultModel`).
pub const fn provider_default_model(kind: ProviderKind) -> &'static str {
    match kind {
        ProviderKind::Deepseek => DEEPSEEK_FLASH,
        ProviderKind::OpenCodeGo => "deepseek-v4-flash",
        ProviderKind::Custom => "",
    }
}

/// Whether the provider's `/models` endpoint requires auth
/// (`ProviderKind.modelListNeedsAuth`); OpenCode Go does not.
pub const fn provider_model_list_needs_auth(kind: ProviderKind) -> bool {
    match kind {
        ProviderKind::Deepseek => true,
        ProviderKind::OpenCodeGo => false,
        ProviderKind::Custom => true,
    }
}

/// Resolved model capabilities, matching Kotlin `ModelInfo` field for field.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ModelInfo {
    pub id: String,
    #[serde(default)]
    pub display_name: String,
    #[serde(default)]
    pub supports_vision: bool,
    #[serde(default)]
    pub supports_thinking: bool,
    #[serde(default = "default_context_window")]
    pub context_window: i32,
    #[serde(default)]
    pub max_output_tokens: Option<i32>,
    #[serde(default)]
    pub effort_levels: Option<Vec<String>>,
    #[serde(default)]
    pub reasoning_wire: ReasoningWire,
    #[serde(default)]
    pub completion_token_field: bool,
}

fn default_context_window() -> i32 {
    DEFAULT_CONTEXT_WINDOW
}

fn default_true() -> bool {
    true
}

impl ModelInfo {
    /// Conservative defaults for an unknown model: no vision/thinking,
    /// 128K window, DEEPSEEK wire (the Kotlin data-class defaults).
    pub fn new(id: &str) -> Self {
        Self {
            id: id.to_string(),
            display_name: id.to_string(),
            supports_vision: false,
            supports_thinking: false,
            context_window: DEFAULT_CONTEXT_WINDOW,
            max_output_tokens: None,
            effort_levels: None,
            reasoning_wire: ReasoningWire::Deepseek,
            completion_token_field: false,
        }
    }

    /// `ModelInfo.clampOutputTokens(requested)`.
    pub fn clamp_output_tokens(&self, requested: Option<i32>) -> Option<i32> {
        let requested = requested.filter(|value| *value > 0)?;
        Some(match self.max_output_tokens {
            Some(max) => requested.min(max),
            None => requested,
        })
    }

    /// `ModelInfo.resolveReasoningEffort(requested)`.
    pub fn resolve_reasoning_effort(&self, requested: Option<&str>) -> Option<String> {
        resolve_reasoning_effort(requested, self.effort_levels.as_deref())
    }

    /// `ModelInfo.minimumRequiredEffort()`.
    pub fn minimum_required_effort(&self) -> Option<String> {
        minimum_required_effort(
            &self.id,
            self.supports_thinking,
            self.reasoning_wire,
            self.effort_levels.as_deref(),
        )
    }

    /// `ModelInfo.disabledReasoningEffort()`.
    pub fn disabled_reasoning_effort(&self) -> Option<String> {
        if let Some(level) = self
            .effort_levels
            .as_ref()
            .and_then(|levels| levels.iter().find(|level| ReasoningWire::is_off_level(level)))
        {
            return Some(level.clone());
        }
        self.minimum_required_effort()
    }
}

/// Metadata advertised by a gateway `/models` listing for one model id.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteModelMetadata {
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub supports_vision: Option<bool>,
    #[serde(default)]
    pub supports_thinking: Option<bool>,
    #[serde(default)]
    pub effort_levels: Option<Vec<String>>,
    #[serde(default)]
    pub reasoning_wire: Option<ReasoningWire>,
    #[serde(default)]
    pub max_output_tokens: Option<i32>,
}

/// User's manual capability override for one model id.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ModelCapabilityOverride {
    #[serde(default)]
    pub vision: Option<bool>,
    #[serde(default)]
    pub thinking: Option<bool>,
    #[serde(default)]
    pub context_window: Option<i32>,
    #[serde(default)]
    pub reasoning_wire: Option<ReasoningWire>,
}

/// Claude adaptive-thinking metadata derived from the model id.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ClaudeAdaptiveModel {
    pub context_window: i32,
    pub output_tokens: i32,
    pub efforts: Vec<String>,
    #[serde(default)]
    pub accepts_temperature: bool,
    #[serde(default = "default_true")]
    pub explicit_display: bool,
    #[serde(default = "default_true")]
    pub can_disable_thinking: bool,
}

// ---------------------------------------------------------------------------
// Model-id normalization (shared with image_route / search_route)
// ---------------------------------------------------------------------------

fn preview_suffix() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        Regex::new(r"-preview(?:-\d{2}-\d{2,4})?$").expect("valid Gemini preview suffix regex")
    })
}

/// Lowercase, strip `google/` / `models/` prefixes and preview suffixes.
pub fn normalized_gemini_model(id: &str) -> String {
    let lower = id.to_lowercase();
    let stripped = lower.strip_prefix("google/").unwrap_or(&lower);
    let stripped = stripped.strip_prefix("models/").unwrap_or(stripped);
    preview_suffix().replace_all(stripped, "").into_owned()
}

fn dated_snapshot() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        Regex::new(r"-\d{4}-?\d{2}-?\d{2}$").expect("valid snapshot suffix regex")
    })
}

/// Lowercase, strip `openai/` prefix and dated snapshot suffixes.
pub fn normalized_open_ai_model(id: &str) -> String {
    let lower = id.to_lowercase();
    let stripped = lower.strip_prefix("openai/").unwrap_or(&lower);
    dated_snapshot().replace(stripped, "").into_owned()
}

// ---------------------------------------------------------------------------
// Built-in tables
// ---------------------------------------------------------------------------

fn builtin(
    id: &str,
    display_name: &str,
    supports_vision: bool,
    supports_thinking: bool,
    context_window: i32,
) -> ModelInfo {
    ModelInfo {
        id: id.to_string(),
        display_name: display_name.to_string(),
        supports_vision,
        supports_thinking,
        context_window,
        max_output_tokens: None,
        effort_levels: None,
        reasoning_wire: ReasoningWire::Deepseek,
        completion_token_field: false,
    }
}

fn deepseek_table() -> &'static [ModelInfo] {
    static CELL: OnceLock<Vec<ModelInfo>> = OnceLock::new();
    CELL.get_or_init(|| {
        vec![
            builtin(DEEPSEEK_FLASH, "DeepSeek V4.1 Flash", true, true, 1_000_000),
            builtin(DEEPSEEK_PRO, "DeepSeek V4 Pro", false, true, 1_000_000),
        ]
    })
    .as_slice()
}

fn opencode_table() -> &'static [ModelInfo] {
    static CELL: OnceLock<Vec<ModelInfo>> = OnceLock::new();
    CELL.get_or_init(|| {
        vec![
            builtin("deepseek-v4-flash", "DeepSeek V4 Flash", false, true, 1_000_000),
            builtin("deepseek-flash", "DeepSeek Flash", false, true, 1_000_000),
            builtin("deepseek-v4.1-flash", "DeepSeek V4.1 Flash", false, true, 1_000_000),
            builtin("deepseek-v4-pro", "DeepSeek V4 Pro", false, true, 1_000_000),
            builtin("deepseek-v4-flash-vision-exp", "DeepSeek V4 Flash Vision (exp)", true, true, 1_000_000),
            builtin("kimi-k3", "Kimi K3", true, false, 262_144),
            builtin("kimi-k2.7-code", "Kimi K2.7 Code", true, false, 262_144),
            builtin("kimi-k2.6", "Kimi K2.6", true, false, 262_144),
            builtin("kimi-k2.5", "Kimi K2.5", true, false, 262_144),
            builtin("glm-5.3", "GLM-5.3", false, false, 202_752),
            builtin("glm-5.3-flash", "GLM-5.3 Flash", false, false, 202_752),
            builtin("glm-5.2", "GLM-5.2", false, false, 1_000_000),
            builtin("glm-5.1", "GLM-5.1", false, false, 202_752),
            builtin("glm-5", "GLM-5", false, false, 202_752),
            builtin("mimo-v2.5", "MiMo V2.5", true, false, 1_000_000),
            builtin("mimo-v2.5-pro", "MiMo V2.5 Pro", false, false, 1_048_576),
            builtin("mimo-v2-pro", "MiMo V2 Pro", true, false, 1_000_000),
            builtin("mimo-v2-omni", "MiMo V2 Omni", true, false, 1_000_000),
            builtin("qwen3.8-max", "Qwen3.8 Max", false, false, 1_000_000),
            builtin("qwen3.7-max", "Qwen3.7 Max", false, false, 1_000_000),
            builtin("qwen3.7-plus", "Qwen3.7 Plus", true, false, 1_000_000),
            builtin("qwen3.6-plus", "Qwen3.6 Plus", true, false, 262_144),
            builtin("qwen3.5-plus", "Qwen3.5 Plus", true, false, 262_144),
            builtin("grok-4.6", "Grok 4.6", true, false, 256_000),
            builtin("grok-4.5", "Grok 4.5", true, false, 256_000),
            builtin("minimax-m3", "MiniMax M3", false, false, 204_800),
            builtin("minimax-m2.7", "MiniMax M2.7", false, false, 204_800),
            builtin("minimax-m2.5", "MiniMax M2.5", false, false, 204_800),
            builtin("hy4-preview", "HY4 Preview", false, false, 262_144),
            builtin("hy3", "HY3", false, false, 262_144),
            builtin("hy3-preview", "HY3 Preview", false, false, 262_144),
            builtin("longcat-2.0", "LongCat 2.0", false, false, 262_144),
        ]
    })
    .as_slice()
}

/// Built-in capability rows for one provider. `CUSTOM` has no built-in table.
pub fn known_models(kind: ProviderKind) -> Vec<ModelInfo> {
    match kind {
        ProviderKind::Deepseek => deepseek_table().to_vec(),
        ProviderKind::OpenCodeGo => opencode_table().to_vec(),
        ProviderKind::Custom => Vec::new(),
    }
}

/// All built-in rows by id: DeepSeek first, then OpenCode Go, first one wins.
fn all_known(id: &str) -> Option<ModelInfo> {
    deepseek_table()
        .iter()
        .chain(opencode_table().iter())
        .find(|model| model.id == id)
        .cloned()
}

// ---------------------------------------------------------------------------
// Modern baselines
// ---------------------------------------------------------------------------

fn standard_effort() -> Vec<String> {
    ["low", "medium", "high"]
        .iter()
        .map(|level| level.to_string())
        .collect()
}

fn extended_gpt_effort() -> Vec<String> {
    let mut levels = standard_effort();
    levels.push("xhigh".to_string());
    levels
}

fn max_gpt_effort() -> Vec<String> {
    let mut levels = extended_gpt_effort();
    levels.push("max".to_string());
    levels
}

fn claude_extended_effort() -> Vec<String> {
    let mut levels = standard_effort();
    levels.push("max".to_string());
    levels
}

fn claude_latest_effort() -> Vec<String> {
    let mut levels = standard_effort();
    levels.push("xhigh".to_string());
    levels.push("max".to_string());
    levels
}

fn adaptive(
    context_window: i32,
    output_tokens: i32,
    efforts: Vec<String>,
    accepts_temperature: bool,
    explicit_display: bool,
    can_disable_thinking: bool,
) -> ClaudeAdaptiveModel {
    ClaudeAdaptiveModel {
        context_window,
        output_tokens,
        efforts,
        accepts_temperature,
        explicit_display,
        can_disable_thinking,
    }
}

fn strip_snapshot_at(id: &str) -> String {
    dated_snapshot().replace(id, "").into_owned()
}

/// `claudeAdaptiveModel(id)`: adaptive-thinking IDs and their limits.
pub fn claude_adaptive_model(id: &str) -> Option<ClaudeAdaptiveModel> {
    let lower = id.to_lowercase();
    let stripped = lower.strip_prefix("anthropic/").unwrap_or(&lower);
    let canonical = strip_snapshot_at(stripped).replace('.', "-");
    match canonical.as_str() {
        "claude-opus-5-5" | "claude-sonnet-5-5" | "claude-fable-5-2" | "claude-mythos-5-2"
        | "claude-fable-5-1" | "claude-mythos-5-1" | "claude-fable-5" | "claude-mythos-5" => Some(
            adaptive(1_000_000, 128_000, claude_latest_effort(), false, true, false),
        ),
        "claude-opus-5" | "claude-sonnet-5" | "claude-haiku-5-5" | "claude-opus-4-7"
        | "claude-opus-4-8" => Some(adaptive(
            1_000_000,
            128_000,
            claude_latest_effort(),
            false,
            true,
            true,
        )),
        "claude-mythos-preview" => Some(adaptive(
            1_000_000,
            128_000,
            claude_extended_effort(),
            false,
            true,
            false,
        )),
        "claude-sonnet-4-6" => Some(adaptive(
            1_000_000,
            64_000,
            claude_extended_effort(),
            true,
            false,
            true,
        )),
        "claude-opus-4-6" => Some(adaptive(
            1_000_000,
            128_000,
            claude_extended_effort(),
            true,
            false,
            true,
        )),
        _ => None,
    }
}

/// `modernClaudeBaseline(id)`: adaptive specs plus the 4.5/4/3.7 family.
pub fn modern_claude_baseline(id: &str) -> Option<ModelInfo> {
    if let Some(spec) = claude_adaptive_model(id) {
        return Some(ModelInfo {
            id: id.to_string(),
            display_name: id.to_string(),
            supports_vision: true,
            supports_thinking: true,
            context_window: spec.context_window,
            max_output_tokens: Some(spec.output_tokens),
            effort_levels: Some(spec.efforts),
            reasoning_wire: ReasoningWire::Effort,
            completion_token_field: false,
        });
    }
    let stripped = id.strip_prefix("anthropic/").unwrap_or(id);
    let canonical = strip_snapshot_at(stripped).replace('.', "-");
    let output_tokens = match canonical.as_str() {
        "claude-opus-4-5" | "claude-sonnet-4-5" | "claude-haiku-4-5" | "claude-opus-4-1"
        | "claude-opus-4" | "claude-sonnet-4" | "claude-3-7-sonnet" => {
            if matches!(
                canonical.as_str(),
                "claude-haiku-4-5" | "claude-opus-4-1" | "claude-opus-4"
            ) {
                32_000
            } else {
                64_000
            }
        }
        _ => return None,
    };
    Some(ModelInfo {
        id: id.to_string(),
        display_name: id.to_string(),
        supports_vision: true,
        supports_thinking: true,
        context_window: 200_000,
        max_output_tokens: Some(output_tokens),
        effort_levels: None,
        reasoning_wire: ReasoningWire::Effort,
        completion_token_field: false,
    })
}

fn gpt_baseline(id: &str, window: i32, output: i32, efforts: Vec<String>) -> ModelInfo {
    ModelInfo {
        id: id.to_string(),
        display_name: id.to_string(),
        supports_vision: true,
        supports_thinking: true,
        context_window: window,
        max_output_tokens: Some(output),
        effort_levels: Some(efforts),
        reasoning_wire: ReasoningWire::Effort,
        completion_token_field: true,
    }
}

/// `modernGptBaseline(id)`: modern GPT limits/efforts and the search-only id.
pub fn modern_gpt_baseline(id: &str) -> Option<ModelInfo> {
    let canonical = normalized_open_ai_model(id);
    let baseline = match canonical.as_str() {
        "gpt-6.2-sol" | "gpt-6.2-astra" | "gpt-6.1-sol" | "gpt-6-astra" => {
            gpt_baseline(id, 1_050_000, 128_000, max_gpt_effort())
        }
        "gpt-6.1-terra" | "gpt-6-sol" | "gpt-6-luna" | "gpt-5.6" | "gpt-5.6-sol"
        | "gpt-5.6-terra" | "gpt-5.6-luna" => {
            let mut levels = vec!["none".to_string()];
            levels.extend(max_gpt_effort());
            gpt_baseline(id, 1_050_000, 128_000, levels)
        }
        "chat-latest" => ModelInfo {
            id: id.to_string(),
            display_name: id.to_string(),
            supports_vision: true,
            supports_thinking: false,
            context_window: 400_000,
            max_output_tokens: Some(128_000),
            effort_levels: None,
            reasoning_wire: ReasoningWire::Effort,
            completion_token_field: true,
        },
        "gpt-5.5" => {
            let mut levels = vec!["none".to_string()];
            levels.extend(extended_gpt_effort());
            gpt_baseline(id, 1_050_000, 128_000, levels)
        }
        "gpt-5.5-pro" | "gpt-5.4-pro" => gpt_baseline(
            id,
            1_050_000,
            128_000,
            ["medium", "high", "xhigh"]
                .iter()
                .map(|level| level.to_string())
                .collect(),
        ),
        "gpt-5.4" => {
            let mut levels = vec!["none".to_string()];
            levels.extend(extended_gpt_effort());
            gpt_baseline(id, 1_050_000, 128_000, levels)
        }
        "gpt-5.4-mini" | "gpt-5.4-nano" => {
            let mut levels = vec!["none".to_string()];
            levels.extend(extended_gpt_effort());
            gpt_baseline(id, 400_000, 128_000, levels)
        }
        "gpt-5.2" => {
            let mut levels = vec!["none".to_string()];
            levels.extend(extended_gpt_effort());
            gpt_baseline(id, 400_000, 128_000, levels)
        }
        "gpt-5.2-pro" => gpt_baseline(
            id,
            400_000,
            128_000,
            ["medium", "high", "xhigh"]
                .iter()
                .map(|level| level.to_string())
                .collect(),
        ),
        "gpt-5.1" => {
            let mut levels = vec!["none".to_string()];
            levels.extend(standard_effort());
            gpt_baseline(id, 400_000, 128_000, levels)
        }
        "gpt-5" | "gpt-5-mini" | "gpt-5-nano" => {
            let mut levels = vec!["minimal".to_string()];
            levels.extend(standard_effort());
            gpt_baseline(id, 400_000, 128_000, levels)
        }
        "gpt-5-pro" => gpt_baseline(id, 400_000, 272_000, vec!["high".to_string()]),
        "gpt-5-search-api" => ModelInfo {
            context_window: 200_000,
            ..ModelInfo::new(id)
        },
        _ => return None,
    };
    Some(baseline)
}

const GEMINI_MILLION_TOKEN_MODELS: [&str; 7] = [
    "gemini-2.5-pro",
    "gemini-2.5-flash",
    "gemini-2.5-flash-lite",
    "gemini-3-pro",
    "gemini-3-flash",
    "gemini-3.1-pro",
    "gemini-3.1-flash-lite",
];

fn gemini_efforts(gemini: &str) -> Option<Vec<String>> {
    let standard = || standard_effort();
    match gemini {
        "gemini-3.8-flash" | "gemini-4-argon" | "gemini-4-carbon" => Some(standard()),
        "gemini-3.5-flash" | "gemini-3.5-flash-lite" | "gemini-3.6-flash" | "gemini-3-flash"
        | "gemini-3.1-flash-lite" => {
            let mut levels = vec!["minimal".to_string()];
            levels.extend(standard());
            Some(levels)
        }
        "gemini-3.7-flash" | "gemini-3.1-pro" | "gemini-2.5-pro" => Some(standard()),
        "gemini-3-pro" => Some(vec!["low".to_string(), "high".to_string()]),
        "gemini-2.5-flash" | "gemini-2.5-flash-lite" => {
            let mut levels = vec!["none".to_string()];
            levels.extend(standard());
            Some(levels)
        }
        "gemini-3.8-flash-high" => Some(vec!["high".to_string()]),
        "gemini-4-hydrogen" => {
            let mut levels = standard();
            levels.push("xhigh".to_string());
            Some(levels)
        }
        _ => None,
    }
}

/// `compatibleBaseline(id)`: capability baseline inferred from the model id.
pub fn compatible_baseline(id: &str) -> Option<ModelInfo> {
    let gemini = normalized_gemini_model(id);
    let efforts = gemini_efforts(&gemini);
    if efforts.is_some() || GEMINI_MILLION_TOKEN_MODELS.contains(&gemini.as_str()) {
        return Some(ModelInfo {
            id: id.to_string(),
            display_name: id.to_string(),
            supports_vision: true,
            supports_thinking: true,
            context_window: 1_048_576,
            max_output_tokens: Some(65_536),
            effort_levels: efforts,
            reasoning_wire: ReasoningWire::Effort,
            completion_token_field: false,
        });
    }
    if let Some(model) = modern_claude_baseline(id) {
        return Some(model);
    }
    if let Some(model) = modern_gpt_baseline(id) {
        return Some(model);
    }
    let open_ai = id.strip_prefix("openai/").unwrap_or(id);
    let open_ai = legacy_dated_snapshot().replace(open_ai, "");
    match open_ai.as_ref() {
        "deepseek-chat" => Some(ModelInfo {
            context_window: 128_000,
            ..ModelInfo::new(id)
        }),
        "deepseek-reasoner" | "deepseek-r1" => Some(ModelInfo {
            supports_thinking: true,
            context_window: 128_000,
            ..ModelInfo::new(id)
        }),
        "deepseek-v4.1-flash" => deepseek_table().first().cloned(),
        "gpt-4o" | "gpt-4o-mini" => Some(ModelInfo {
            supports_vision: true,
            context_window: 128_000,
            ..ModelInfo::new(id)
        }),
        "gpt-4.1" | "gpt-4.1-mini" | "gpt-4.1-nano" => Some(ModelInfo {
            supports_vision: true,
            context_window: 1_047_576,
            ..ModelInfo::new(id)
        }),
        "o3" | "o4-mini" => Some(ModelInfo {
            supports_vision: true,
            supports_thinking: true,
            context_window: 200_000,
            reasoning_wire: ReasoningWire::Effort,
            completion_token_field: true,
            ..ModelInfo::new(id)
        }),
        _ => None,
    }
}

fn legacy_dated_snapshot() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        Regex::new(r"-\d{4}-\d{2}-\d{2}$").expect("valid legacy dated snapshot regex")
    })
}

// ---------------------------------------------------------------------------
// Effort rules
// ---------------------------------------------------------------------------

const EFFORT_ORDER: [&str; 7] = ["minimal", "low", "medium", "high", "xhigh", "max", "ultra"];

/// `ModelInfo.resolveReasoningEffort(requested)`: preserve an advertised enabled
/// effort, otherwise pick the nearest enabled effort (ties keep the first in
/// the advertised list), otherwise the first enabled effort.
pub fn resolve_reasoning_effort(
    requested: Option<&str>,
    effort_levels: Option<&[String]>,
) -> Option<String> {
    let wanted = requested?;
    let Some(levels) = effort_levels else {
        return Some(wanted.to_string());
    };
    let enabled: Vec<&String> = levels
        .iter()
        .filter(|level| !ReasoningWire::is_off_level(level))
        .collect();
    if enabled.iter().any(|level| level.as_str() == wanted) {
        return Some(wanted.to_string());
    }
    let wanted_index = EFFORT_ORDER
        .iter()
        .position(|level| *level == wanted)
        .map(|index| index as isize)
        .unwrap_or(-1);
    let mut best: Option<(isize, &String)> = None;
    for level in &enabled {
        if let Some(index) = EFFORT_ORDER.iter().position(|item| item == level) {
            let distance = (index as isize - wanted_index).abs();
            match best {
                Some((best_distance, _)) if best_distance <= distance => {}
                _ => best = Some((distance, level)),
            }
        }
    }
    if let Some((_, level)) = best {
        return Some(level.to_string());
    }
    enabled.first().map(|level| (*level).clone())
}

/// `ModelInfo.minimumRequiredEffort()`: mandatory effort for thinking models
/// whose wire is EFFORT (Gemini 3/4 + 2.5 Pro and modern GPT baselines).
pub fn minimum_required_effort(
    model_id: &str,
    supports_thinking: bool,
    reasoning_wire: ReasoningWire,
    effort_levels: Option<&[String]>,
) -> Option<String> {
    if !supports_thinking || reasoning_wire != ReasoningWire::Effort {
        return None;
    }
    let gemini = normalized_gemini_model(model_id);
    let mandatory_gemini = gemini.starts_with("gemini-3")
        || gemini.starts_with("gemini-4-")
        || gemini == "gemini-2.5-pro";
    let gpt_efforts = modern_gpt_baseline(model_id).and_then(|model| model.effort_levels);
    let levels: Option<Vec<String>> = effort_levels
        .map(|levels| levels.to_vec())
        .or_else(|| gpt_efforts.clone());
    if levels
        .as_ref()
        .is_some_and(|levels| levels.iter().any(|level| ReasoningWire::is_off_level(level)))
    {
        return None;
    }
    if !mandatory_gemini && gpt_efforts.is_none() {
        return None;
    }
    if levels.is_none() {
        Some("low".to_string())
    } else {
        // Intentionally resolves against the model's own effortLevels: when
        // the levels came only from the GPT baseline (effortLevels == null),
        // resolveReasoningEffort returns "minimal", matching the old Kotlin.
        resolve_reasoning_effort(Some("minimal"), effort_levels)
    }
}

/// `ModelInfo.disabledReasoningEffort()`: first explicit off level, otherwise
/// the minimum required effort.
pub fn disabled_reasoning_effort(
    model_id: &str,
    supports_thinking: bool,
    reasoning_wire: ReasoningWire,
    effort_levels: Option<&[String]>,
) -> Option<String> {
    if let Some(level) = effort_levels
        .and_then(|levels| levels.iter().find(|level| ReasoningWire::is_off_level(level)))
    {
        return Some(level.clone());
    }
    minimum_required_effort(model_id, supports_thinking, reasoning_wire, effort_levels)
}

// ---------------------------------------------------------------------------
// Resolution / merge / picker
// ---------------------------------------------------------------------------

/// Resolve one model's capabilities.
///
/// Precedence: manual override > remote listing metadata > baseline rules >
/// conservative defaults. The window additionally prefers a positive
/// per-endpoint value before the baseline; `max_output_tokens` prefers remote
/// metadata over the baseline (manual overrides have no output field).
pub fn resolve_model_info(
    kind: ProviderKind,
    model_id: &str,
    context_windows: &HashMap<String, i32>,
    metadata: &HashMap<String, RemoteModelMetadata>,
    overrides: &HashMap<String, ModelCapabilityOverride>,
) -> ModelInfo {
    let normalized = model_id.to_lowercase();
    let canonical = normalized.strip_prefix("deepseek/").unwrap_or(&normalized);
    let baseline = known_models(kind)
        .into_iter()
        .find(|model| model.id.as_str() == canonical)
        .or_else(|| all_known(canonical))
        .or_else(|| compatible_baseline(&normalized));
    let remote = metadata.get(model_id);
    let manual = overrides.get(model_id);
    let wire = manual
        .and_then(|item| item.reasoning_wire)
        .or_else(|| remote.and_then(|item| item.reasoning_wire))
        .or_else(|| baseline.as_ref().map(|item| item.reasoning_wire))
        .unwrap_or(ReasoningWire::Effort);
    let remote_levels = remote.and_then(|item| item.effort_levels.clone());
    let suppress_remote_levels = manual.and_then(|item| item.thinking) == Some(true)
        && remote.and_then(|item| item.supports_thinking) == Some(false);
    let effort_levels = if suppress_remote_levels {
        None
    } else {
        remote_levels
    }
    .or_else(|| baseline.as_ref().and_then(|item| item.effort_levels.clone()));
    let context_window = manual
        .and_then(|item| item.context_window)
        .filter(|window| *window > 0)
        .or_else(|| context_windows.get(model_id).copied().filter(|window| *window > 0))
        .or_else(|| baseline.as_ref().map(|item| item.context_window))
        .unwrap_or(DEFAULT_CONTEXT_WINDOW);
    ModelInfo {
        id: model_id.to_string(),
        display_name: remote
            .and_then(|item| item.name.clone())
            .or_else(|| baseline.as_ref().map(|item| item.display_name.clone()))
            .unwrap_or_else(|| model_id.to_string()),
        supports_vision: manual
            .and_then(|item| item.vision)
            .or_else(|| remote.and_then(|item| item.supports_vision))
            .or_else(|| baseline.as_ref().map(|item| item.supports_vision))
            .unwrap_or(false),
        supports_thinking: manual
            .and_then(|item| item.thinking)
            .or_else(|| remote.and_then(|item| item.supports_thinking))
            .or_else(|| baseline.as_ref().map(|item| item.supports_thinking))
            .unwrap_or(false),
        context_window,
        max_output_tokens: remote
            .and_then(|item| item.max_output_tokens)
            .or_else(|| baseline.as_ref().and_then(|item| item.max_output_tokens)),
        effort_levels,
        reasoning_wire: wire,
        completion_token_field: baseline
            .as_ref()
            .is_some_and(|item| item.completion_token_field)
            && wire == ReasoningWire::Effort,
    }
}

/// `ModelCatalog.merge(kind, remoteIds)`: map each remote id through `find`
/// (no trimming), or return the built-in catalog when the listing is empty.
pub fn merge_models(kind: ProviderKind, remote_ids: &[String]) -> Vec<ModelInfo> {
    if remote_ids.is_empty() {
        return known_models(kind);
    }
    let context_windows = HashMap::new();
    let metadata = HashMap::new();
    let overrides = HashMap::new();
    remote_ids
        .iter()
        .map(|id| resolve_model_info(kind, id, &context_windows, &metadata, &overrides))
        .collect()
}

/// `ModelCatalog.pickerModels(...)`: trimmed non-empty remote ids first (server
/// order, de-duplicated), then built-in ids not already listed.
pub fn picker_models(
    kind: ProviderKind,
    remote_ids: &[String],
    context_windows: &HashMap<String, i32>,
    metadata: &HashMap<String, RemoteModelMetadata>,
    overrides: &HashMap<String, ModelCapabilityOverride>,
) -> Vec<ModelInfo> {
    let mut ids: Vec<String> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for id in remote_ids {
        let trimmed = id.trim();
        if !trimmed.is_empty() && seen.insert(trimmed.to_string()) {
            ids.push(trimmed.to_string());
        }
    }
    for model in known_models(kind) {
        if seen.insert(model.id.clone()) {
            ids.push(model.id);
        }
    }
    ids.iter()
        .map(|id| resolve_model_info(kind, id, context_windows, metadata, overrides))
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    const GOLDEN: &str = include_str!("model_registry_golden.json");

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct Golden {
        #[serde(rename = "knownModels")]
        known_models: HashMap<String, Vec<ModelInfo>>,
        find: Vec<FindCase>,
        picker: Vec<PickerCase>,
        merge: Vec<MergeCase>,
        compatible_baseline: Vec<CompatibleCase>,
        claude_adaptive: Vec<AdaptiveCase>,
        clamp: Vec<ClampCase>,
        resolve_effort: Vec<ResolveCase>,
        minimum_effort: Vec<EffortCase>,
        disabled_effort: Vec<EffortCase>,
    }

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct FindCase {
        kind: String,
        model_id: String,
        #[serde(default)]
        context_windows: HashMap<String, i32>,
        #[serde(default)]
        metadata: HashMap<String, RemoteModelMetadata>,
        #[serde(default)]
        overrides: HashMap<String, ModelCapabilityOverride>,
        expected: ModelInfo,
    }

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct PickerCase {
        kind: String,
        remote_ids: Vec<String>,
        #[serde(default)]
        context_windows: HashMap<String, i32>,
        #[serde(default)]
        metadata: HashMap<String, RemoteModelMetadata>,
        #[serde(default)]
        overrides: HashMap<String, ModelCapabilityOverride>,
        expected: Vec<ModelInfo>,
    }

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct MergeCase {
        kind: String,
        remote_ids: Vec<String>,
        expected: Vec<ModelInfo>,
    }

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct CompatibleCase {
        model_id: String,
        expected: Option<ModelInfo>,
    }

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct AdaptiveCase {
        id: String,
        expected: Option<ClaudeAdaptiveModel>,
    }

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct ClampCase {
        input: ModelInfo,
        requested: Option<i32>,
        expected: Option<i32>,
    }

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct ResolveCase {
        input: ModelInfo,
        requested: Option<String>,
        expected: Option<String>,
    }

    #[derive(Debug, Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct EffortCase {
        input: ModelInfo,
        expected: Option<String>,
    }

    fn golden() -> Golden {
        serde_json::from_str(GOLDEN).expect("model registry golden fixture must be valid JSON")
    }

    #[test]
    fn golden_builtin_tables_match_pre_migration_kotlin() {
        let golden = golden();
        let mut total_rows = 0;
        for (kind_name, kind) in [
            ("DEEPSEEK", ProviderKind::Deepseek),
            ("OPENCODE_GO", ProviderKind::OpenCodeGo),
            ("CUSTOM", ProviderKind::Custom),
        ] {
            let expected = golden
                .known_models
                .get(kind_name)
                .unwrap_or_else(|| panic!("missing knownModels.{kind_name}"));
            let actual = known_models(kind);
            assert_eq!(&actual, expected, "knownModels.{kind_name}");
            total_rows += actual.len();
        }
        assert_eq!(total_rows, 34, "2 DeepSeek + 32 OpenCode Go rows");
        assert_eq!(known_models(ProviderKind::Deepseek).len(), 2);
        assert_eq!(known_models(ProviderKind::OpenCodeGo).len(), 32);
        assert!(known_models(ProviderKind::Custom).is_empty());
        // DeepSeek-first allKnown table, mirroring `buildMap { putIfAbsent }`.
        let flash = all_known("deepseek-flash").expect("global table entry");
        assert_eq!(flash.display_name, "DeepSeek V4.1 Flash");
        assert!(flash.supports_vision);
    }

    #[test]
    fn golden_find_resolution_matches_pre_migration_kotlin() {
        let golden = golden();
        assert_eq!(golden.find.len(), 252);
        for case in &golden.find {
            let actual = resolve_model_info(
                ProviderKind::parse(&case.kind),
                &case.model_id,
                &case.context_windows,
                &case.metadata,
                &case.overrides,
            );
            assert_eq!(
                actual, case.expected,
                "find({}, {:?}, cw={:?}, metadata={:?}, overrides={:?})",
                case.kind, case.model_id, case.context_windows, case.metadata, case.overrides
            );
        }
    }

    #[test]
    fn golden_picker_and_merge_match_pre_migration_kotlin() {
        let golden = golden();
        assert_eq!(golden.picker.len(), 16);
        for case in &golden.picker {
            let actual = picker_models(
                ProviderKind::parse(&case.kind),
                &case.remote_ids,
                &case.context_windows,
                &case.metadata,
                &case.overrides,
            );
            assert_eq!(
                actual, case.expected,
                "picker({}, {:?}, metadata={:?}, overrides={:?})",
                case.kind, case.remote_ids, case.metadata, case.overrides
            );
        }
        assert_eq!(golden.merge.len(), 9);
        for case in &golden.merge {
            let actual = merge_models(ProviderKind::parse(&case.kind), &case.remote_ids);
            assert_eq!(
                actual, case.expected,
                "merge({}, {:?})",
                case.kind, case.remote_ids
            );
        }
    }

    #[test]
    fn golden_baselines_match_pre_migration_kotlin() {
        let golden = golden();
        assert_eq!(golden.compatible_baseline.len(), 123);
        for case in &golden.compatible_baseline {
            let actual = compatible_baseline(&case.model_id);
            assert_eq!(
                actual, case.expected,
                "compatibleBaseline({:?})",
                case.model_id
            );
        }
        assert_eq!(golden.claude_adaptive.len(), 28);
        for case in &golden.claude_adaptive {
            let actual = claude_adaptive_model(&case.id);
            assert_eq!(
                actual, case.expected,
                "claudeAdaptiveModel({:?})",
                case.id
            );
        }
    }

    #[test]
    fn golden_effort_and_clamp_rules_match_pre_migration_kotlin() {
        let golden = golden();
        assert_eq!(golden.clamp.len(), 60);
        for case in &golden.clamp {
            let actual = case.input.clamp_output_tokens(case.requested);
            assert_eq!(
                actual, case.expected,
                "clampOutputTokens({:?}, {:?})",
                case.input, case.requested
            );
        }
        assert_eq!(golden.resolve_effort.len(), 894);
        for case in &golden.resolve_effort {
            let actual = case.input.resolve_reasoning_effort(case.requested.as_deref());
            assert_eq!(
                actual, case.expected,
                "resolveReasoningEffort({:?}, {:?})",
                case.input, case.requested
            );
        }
        assert_eq!(golden.minimum_effort.len(), 634);
        for case in &golden.minimum_effort {
            let actual = case.input.minimum_required_effort();
            assert_eq!(
                actual, case.expected,
                "minimumRequiredEffort({:?})",
                case.input
            );
        }
        assert_eq!(golden.disabled_effort.len(), 634);
        for case in &golden.disabled_effort {
            let actual = case.input.disabled_reasoning_effort();
            assert_eq!(
                actual, case.expected,
                "disabledReasoningEffort({:?})",
                case.input
            );
        }
    }

    #[test]
    fn unknown_models_keep_conservative_defaults_and_manual_beats_remote() {
        let empty_cw = HashMap::new();
        let empty_meta = HashMap::new();
        let empty_ov = HashMap::new();
        let unknown = resolve_model_info(
            ProviderKind::Custom,
            "totally-unknown-model",
            &empty_cw,
            &empty_meta,
            &empty_ov,
        );
        assert_eq!(unknown.context_window, DEFAULT_CONTEXT_WINDOW);
        assert!(!unknown.supports_vision);
        assert!(!unknown.supports_thinking);
        assert_eq!(unknown.reasoning_wire, ReasoningWire::Effort);
        assert_eq!(unknown.max_output_tokens, None);
        assert_eq!(unknown.effort_levels, None);
        assert!(!unknown.completion_token_field);

        let mut metadata = HashMap::new();
        metadata.insert(
            "deepseek-flash".to_string(),
            RemoteModelMetadata {
                name: Some("Remote".to_string()),
                supports_vision: Some(false),
                supports_thinking: Some(true),
                effort_levels: Some(vec!["high".to_string()]),
                reasoning_wire: Some(ReasoningWire::Effort),
                max_output_tokens: Some(2048),
            },
        );
        let mut overrides = HashMap::new();
        overrides.insert(
            "deepseek-flash".to_string(),
            ModelCapabilityOverride {
                vision: Some(true),
                thinking: Some(false),
                context_window: Some(32_768),
                reasoning_wire: Some(ReasoningWire::Deepseek),
            },
        );
        let info = resolve_model_info(
            ProviderKind::Custom,
            "deepseek-flash",
            &empty_cw,
            &metadata,
            &overrides,
        );
        assert!(info.supports_vision);
        assert!(!info.supports_thinking);
        assert_eq!(info.context_window, 32_768);
        assert_eq!(info.reasoning_wire, ReasoningWire::Deepseek);
        assert_eq!(info.display_name, "Remote");
        assert_eq!(info.max_output_tokens, Some(2048));
        // Manual thinking=false keeps the remote advertised levels.
        assert_eq!(info.effort_levels.as_deref(), Some(&["high".to_string()][..]));
    }

    #[test]
    fn provider_table_beats_global_table_and_effort_helpers_follow_contract() {
        assert!(resolve_model_info(
            ProviderKind::Deepseek,
            "deepseek-flash",
            &HashMap::new(),
            &HashMap::new(),
            &HashMap::new(),
        )
        .supports_vision);
        assert!(!resolve_model_info(
            ProviderKind::OpenCodeGo,
            "deepseek-flash",
            &HashMap::new(),
            &HashMap::new(),
            &HashMap::new(),
        )
        .supports_vision);
        // Unknown model keeps the requested effort verbatim.
        assert_eq!(
            resolve_reasoning_effort(Some("custom"), None),
            Some("custom".to_string())
        );
        // Nearest enabled level; off levels never win.
        assert_eq!(
            resolve_reasoning_effort(
                Some("max"),
                Some(&["none".to_string(), "low".to_string(), "high".to_string()])
            ),
            Some("high".to_string())
        );
        // Mandatory Gemini without explicit levels reports the low fallback.
        assert_eq!(
            minimum_required_effort(
                "google/gemini-3.8-flash",
                true,
                ReasoningWire::Effort,
                None
            ),
            Some("low".to_string())
        );
        // Explicit "none" disables minimum effort.
        assert_eq!(
            minimum_required_effort(
                "gemini-2.5-flash",
                true,
                ReasoningWire::Effort,
                Some(&["none".to_string(), "low".to_string()])
            ),
            None
        );
        // clamp: non-positive requests are dropped, positive ones clamp to max.
        let model = ModelInfo {
            max_output_tokens: Some(512),
            ..ModelInfo::new("clamp-probe")
        };
        assert_eq!(model.clamp_output_tokens(None), None);
        assert_eq!(model.clamp_output_tokens(Some(0)), None);
        assert_eq!(model.clamp_output_tokens(Some(-1)), None);
        assert_eq!(model.clamp_output_tokens(Some(16)), Some(16));
        assert_eq!(model.clamp_output_tokens(Some(1024)), Some(512));
    }
}
