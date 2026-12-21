//! Product-level UI and agent configuration for the 2.0 application.
//!
//! These types are renderer-agnostic: Compose can consume them during the
//! migration and Simple UI can consume the same contracts later.

use std::fmt;

use serde::{Deserialize, Serialize};

pub use crate::composer_layout::InputStyle;
use crate::{Appearance, StylePreset};

pub const PRODUCT_SCHEMA_VERSION: u16 = 2;
const MAX_AGENT_ID_LENGTH: usize = 64;
const MAX_MODEL_LENGTH: usize = 128;
const MAX_TOOL_COUNT: usize = 128;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ValidationIssue {
    pub path: String,
    pub message: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ValidationErrors {
    pub issues: Vec<ValidationIssue>,
}

impl ValidationErrors {
    fn push(&mut self, path: impl Into<String>, message: impl Into<String>) {
        self.issues.push(ValidationIssue {
            path: path.into(),
            message: message.into(),
        });
    }
    fn extend(&mut self, other: Self) {
        self.issues.extend(other.issues);
    }
}

impl fmt::Display for ValidationErrors {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for (index, issue) in self.issues.iter().enumerate() {
            if index > 0 {
                f.write_str("; ")?;
            }
            write!(f, "{}: {}", issue.path, issue.message)?;
        }
        Ok(())
    }
}
impl std::error::Error for ValidationErrors {}
pub type ValidationResult = Result<(), ValidationErrors>;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AgentConfig {
    pub agent_id: String,
    pub display_name: String,
    pub model: String,
    #[serde(default)]
    pub system_prompt: String,
    #[serde(default = "default_temperature")]
    pub temperature: f32,
    #[serde(default = "default_top_p")]
    pub top_p: f32,
    #[serde(default = "default_max_output_tokens")]
    pub max_output_tokens: u32,
}

impl Default for AgentConfig {
    fn default() -> Self {
        Self {
            agent_id: "default".into(),
            display_name: "Simple Assistant".into(),
            model: "default".into(),
            system_prompt: String::new(),
            temperature: default_temperature(),
            top_p: default_top_p(),
            max_output_tokens: default_max_output_tokens(),
        }
    }
}
impl AgentConfig {
    pub fn validate(&self) -> ValidationResult {
        let mut errors = ValidationErrors { issues: Vec::new() };
        validate_identifier(&mut errors, "agent_id", &self.agent_id, MAX_AGENT_ID_LENGTH);
        validate_text(&mut errors, "display_name", &self.display_name, 1, 80);
        validate_text(&mut errors, "model", &self.model, 1, MAX_MODEL_LENGTH);
        if self.system_prompt.len() > 100_000 {
            errors.push("system_prompt", "must be at most 100000 bytes");
        }
        validate_finite_range(&mut errors, "temperature", self.temperature, 0.0, 2.0);
        validate_finite_range(&mut errors, "top_p", self.top_p, 0.0, 1.0);
        if self.max_output_tokens == 0 || self.max_output_tokens > 1_000_000 {
            errors.push("max_output_tokens", "must be between 1 and 1000000");
        }
        finish(errors)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ToolDefinition {
    pub tool_id: String,
    pub display_name: String,
    #[serde(default)]
    pub description: String,
    pub input_schema: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
}
impl ToolDefinition {
    pub fn validate(&self, path: &str) -> ValidationResult {
        let mut errors = ValidationErrors { issues: Vec::new() };
        validate_identifier(&mut errors, &format!("{path}.tool_id"), &self.tool_id, 96);
        validate_text(
            &mut errors,
            &format!("{path}.display_name"),
            &self.display_name,
            1,
            80,
        );
        if self.description.len() > 4_000 {
            errors.push(format!("{path}.description"), "must be at most 4000 bytes");
        }
        validate_text(
            &mut errors,
            &format!("{path}.input_schema"),
            &self.input_schema,
            2,
            1_000_000,
        );
        finish(errors)
    }
}

/// Mutable tool selection used before a conversation is created.
#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
pub struct ToolSetDraft {
    tools: Vec<ToolDefinition>,
}
impl ToolSetDraft {
    pub fn new(tools: Vec<ToolDefinition>) -> Self {
        Self { tools }
    }
    pub fn empty() -> Self {
        Self::default()
    }
    pub fn tools(&self) -> &[ToolDefinition] {
        &self.tools
    }
    pub fn push(&mut self, tool: ToolDefinition) {
        self.tools.push(tool);
    }
    pub fn remove_by_id(&mut self, tool_id: &str) -> Option<ToolDefinition> {
        let index = self.tools.iter().position(|tool| tool.tool_id == tool_id)?;
        Some(self.tools.remove(index))
    }
    pub fn validate(&self) -> ValidationResult {
        validate_tools(&self.tools)
    }
    pub fn freeze(self) -> Result<FrozenToolSet, ValidationErrors> {
        validate_tools(&self.tools)?;
        Ok(FrozenToolSet { tools: self.tools })
    }
}

/// Immutable tool collection captured at conversation creation time.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(try_from = "ToolSetDraft")]
pub struct FrozenToolSet {
    tools: Vec<ToolDefinition>,
}
impl TryFrom<ToolSetDraft> for FrozenToolSet {
    type Error = ValidationErrors;
    fn try_from(draft: ToolSetDraft) -> Result<Self, Self::Error> {
        draft.freeze()
    }
}

impl FrozenToolSet {
    pub fn tools(&self) -> &[ToolDefinition] {
        &self.tools
    }
    pub fn len(&self) -> usize {
        self.tools.len()
    }
    pub fn is_empty(&self) -> bool {
        self.tools.is_empty()
    }
    pub fn contains(&self, tool_id: &str) -> bool {
        self.tools.iter().any(|tool| tool.tool_id == tool_id)
    }
    pub fn validate(&self) -> ValidationResult {
        validate_tools(&self.tools)
    }
}

#[derive(Deserialize)]
#[serde(rename = "AgentSession")]
struct StoredSession {
    agent: AgentConfig,
    tools: ToolSetDraft,
}

impl TryFrom<StoredSession> for AgentSession {
    type Error = ValidationErrors;
    fn try_from(value: StoredSession) -> Result<Self, Self::Error> {
        Self::create(value.agent, value.tools)
    }
}

/// Conversation-owned agent state. Restoring it checks the same invariants as creation.
///
/// ```compile_fail,E0616
/// use chat_ui::product::{AgentSession, ToolSetDraft};
/// fn replace(session: &mut AgentSession) {
///     session.tools = ToolSetDraft::empty().freeze().unwrap();
/// }
/// ```
/// ```compile_fail,E0594
/// use chat_ui::product::AgentSession;
/// fn toggle(session: &mut AgentSession) {
///     session.tools().tools()[0].enabled = false;
/// }
/// ```
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(try_from = "StoredSession")]
pub struct AgentSession {
    agent: AgentConfig,
    tools: FrozenToolSet,
}
impl AgentSession {
    pub fn agent(&self) -> &AgentConfig {
        &self.agent
    }

    pub fn tools(&self) -> &FrozenToolSet {
        &self.tools
    }

    pub fn create(agent: AgentConfig, tools: ToolSetDraft) -> Result<Self, ValidationErrors> {
        agent.validate()?;
        Ok(Self {
            agent,
            tools: tools.freeze()?,
        })
    }
    pub fn validate(&self) -> ValidationResult {
        let mut errors = ValidationErrors { issues: Vec::new() };
        if let Err(nested) = self.agent.validate() {
            for issue in nested.issues {
                errors.push(format!("agent.{}", issue.path), issue.message);
            }
        }
        if let Err(nested) = self.tools.validate() {
            for issue in nested.issues {
                let separator = if issue.path.starts_with('[') { "" } else { "." };
                errors.push(format!("tools{separator}{}", issue.path), issue.message);
            }
        }
        finish(errors)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Density {
    Comfortable,
    Compact,
    Spacious,
}
impl Default for Density {
    fn default() -> Self {
        Self::Comfortable
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EffectTuning {
    #[serde(default = "default_ripple_strength")]
    pub ripple_strength: f32,
    #[serde(default = "default_ripple_duration_ms")]
    pub ripple_duration_ms: u32,
    #[serde(default = "default_blur_radius_dp")]
    pub blur_radius_dp: f32,
    #[serde(default = "default_surface_opacity")]
    pub surface_opacity: f32,
    #[serde(default = "default_shadow_elevation_dp")]
    pub shadow_elevation_dp: f32,
    #[serde(default = "default_shadow_opacity")]
    pub shadow_opacity: f32,
    #[serde(default = "default_motion_scale")]
    pub motion_scale: f32,
    #[serde(default = "default_press_scale")]
    pub press_scale: f32,
    #[serde(default)]
    pub glow_strength: f32,
    #[serde(default)]
    pub noise_strength: f32,
    #[serde(default)]
    pub reduced_motion: bool,
}
impl Default for EffectTuning {
    fn default() -> Self {
        Self {
            ripple_strength: default_ripple_strength(),
            ripple_duration_ms: default_ripple_duration_ms(),
            blur_radius_dp: default_blur_radius_dp(),
            surface_opacity: default_surface_opacity(),
            shadow_elevation_dp: default_shadow_elevation_dp(),
            shadow_opacity: default_shadow_opacity(),
            motion_scale: default_motion_scale(),
            press_scale: default_press_scale(),
            glow_strength: 0.0,
            noise_strength: 0.0,
            reduced_motion: false,
        }
    }
}
impl EffectTuning {
    pub fn validate(&self) -> ValidationResult {
        let mut errors = ValidationErrors { issues: Vec::new() };
        validate_finite_range(
            &mut errors,
            "ripple_strength",
            self.ripple_strength,
            0.0,
            2.0,
        );
        if !(40..=2_000).contains(&self.ripple_duration_ms) {
            errors.push(
                "ripple_duration_ms",
                "must be between 40 and 2000 milliseconds",
            );
        }
        validate_finite_range(
            &mut errors,
            "blur_radius_dp",
            self.blur_radius_dp,
            0.0,
            80.0,
        );
        validate_finite_range(
            &mut errors,
            "surface_opacity",
            self.surface_opacity,
            0.0,
            1.0,
        );
        validate_finite_range(
            &mut errors,
            "shadow_elevation_dp",
            self.shadow_elevation_dp,
            0.0,
            64.0,
        );
        validate_finite_range(&mut errors, "shadow_opacity", self.shadow_opacity, 0.0, 1.0);
        validate_finite_range(&mut errors, "motion_scale", self.motion_scale, 0.0, 3.0);
        validate_finite_range(&mut errors, "press_scale", self.press_scale, 0.75, 1.0);
        validate_finite_range(&mut errors, "glow_strength", self.glow_strength, 0.0, 1.0);
        validate_finite_range(&mut errors, "noise_strength", self.noise_strength, 0.0, 1.0);
        finish(errors)
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct StyleConfig {
    pub preset: StylePreset,
    #[serde(default)]
    pub appearance: Appearance,
    #[serde(default)]
    pub density: Density,
    #[serde(default)]
    pub dynamic_color: bool,
    #[serde(default)]
    pub effects: EffectTuning,
}
impl Default for StyleConfig {
    fn default() -> Self {
        Self {
            preset: StylePreset::Simple,
            appearance: Appearance::System,
            density: Density::Comfortable,
            dynamic_color: false,
            effects: EffectTuning::default(),
        }
    }
}
impl StyleConfig {
    pub fn for_preset(preset: StylePreset, appearance: Appearance) -> Self {
        let mut config = Self {
            preset,
            appearance,
            ..Self::default()
        };
        match preset {
            StylePreset::Simple => {}
            StylePreset::Liquid => {
                config.effects.blur_radius_dp = 24.0;
                config.effects.surface_opacity = 0.72;
                config.effects.shadow_opacity = 0.18;
                config.effects.glow_strength = 0.12;
                config.effects.motion_scale = 1.2;
            }
            StylePreset::Fluent => {
                config.effects.blur_radius_dp = 10.0;
                config.effects.surface_opacity = 0.92;
                config.effects.shadow_opacity = 0.12;
            }
            StylePreset::Studio => {
                config.effects.blur_radius_dp = 4.0;
                config.effects.surface_opacity = 0.98;
                config.effects.shadow_opacity = 0.24;
                config.effects.glow_strength = 0.08;
                config.effects.motion_scale = 0.85;
            }
        }
        config
    }
    pub fn validate(&self) -> ValidationResult {
        self.effects
            .validate()
            .map_err(|errors| prefix_errors(errors, "effects"))
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SidebarItemKey {
    Chats,
    Search,
    Favorites,
    Agents,
    Files,
    Settings,
    Custom(String),
}
impl SidebarItemKey {
    fn validate(&self, path: &str) -> ValidationResult {
        if let Self::Custom(value) = self {
            let mut errors = ValidationErrors { issues: Vec::new() };
            validate_identifier(&mut errors, path, value, 64);
            finish(errors)
        } else {
            Ok(())
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SidebarItem {
    pub key: SidebarItemKey,
    #[serde(default = "default_true")]
    pub visible: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SidebarLayout {
    pub items: Vec<SidebarItem>,
    #[serde(default)]
    pub collapsed: bool,
    #[serde(default = "default_sidebar_width_dp")]
    pub width_dp: f32,
    #[serde(default = "default_sidebar_collapsed_width_dp")]
    pub collapsed_width_dp: f32,
}
impl Default for SidebarLayout {
    fn default() -> Self {
        Self {
            items: vec![
                SidebarItem {
                    key: SidebarItemKey::Chats,
                    visible: true,
                },
                SidebarItem {
                    key: SidebarItemKey::Search,
                    visible: true,
                },
                SidebarItem {
                    key: SidebarItemKey::Favorites,
                    visible: true,
                },
                SidebarItem {
                    key: SidebarItemKey::Agents,
                    visible: true,
                },
                SidebarItem {
                    key: SidebarItemKey::Settings,
                    visible: true,
                },
            ],
            collapsed: false,
            width_dp: default_sidebar_width_dp(),
            collapsed_width_dp: default_sidebar_collapsed_width_dp(),
        }
    }
}
impl SidebarLayout {
    pub fn validate(&self) -> ValidationResult {
        let mut errors = ValidationErrors { issues: Vec::new() };
        if !self
            .items
            .iter()
            .any(|item| item.visible && item.key == SidebarItemKey::Chats)
        {
            errors.push("items", "must contain a visible Chats item");
        }
        if !self.width_dp.is_finite() || !(160.0..=640.0).contains(&self.width_dp) {
            errors.push("width_dp", "must be finite and between 160 and 640");
        }
        if !self.collapsed_width_dp.is_finite()
            || !(40.0..=128.0).contains(&self.collapsed_width_dp)
        {
            errors.push(
                "collapsed_width_dp",
                "must be finite and between 40 and 128",
            );
        }
        if self.collapsed_width_dp >= self.width_dp {
            errors.push("collapsed_width_dp", "must be smaller than width_dp");
        }
        for (index, item) in self.items.iter().enumerate() {
            let path = format!("items[{index}].key");
            if let Err(nested) = item.key.validate(&path) {
                errors.extend(nested);
            }
            if self.items[..index]
                .iter()
                .any(|prior| prior.key == item.key)
            {
                errors.push(path, "must be unique");
            }
        }
        finish(errors)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HeaderAction {
    Sidebar,
    Model,
    NewChat,
    Search,
    Favorites,
    More,
}

fn default_header_actions() -> Vec<HeaderAction> {
    use HeaderAction::*;
    vec![Sidebar, Model, NewChat, More]
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LayoutConfig {
    /// Ordered header actions. Omitted actions are hidden.
    #[serde(default = "default_header_actions")]
    pub header_actions: Vec<HeaderAction>,
    #[serde(default)]
    pub sidebar: SidebarLayout,
    #[serde(default = "default_true")]
    pub show_message_index: bool,
    #[serde(default)]
    pub content_max_width_dp: Option<f32>,
    #[serde(default)]
    pub dense_mode: bool,
}
impl Default for LayoutConfig {
    fn default() -> Self {
        Self {
            header_actions: default_header_actions(),
            sidebar: SidebarLayout::default(),
            show_message_index: true,
            content_max_width_dp: None,
            dense_mode: false,
        }
    }
}
impl LayoutConfig {
    pub fn validate(&self) -> ValidationResult {
        let mut errors = ValidationErrors { issues: Vec::new() };
        let mut seen = std::collections::HashSet::new();
        for (index, action) in self.header_actions.iter().enumerate() {
            if !seen.insert(action) {
                errors.push(format!("header_actions[{index}]"), "must be unique");
            }
        }
        if let Err(nested) = self.sidebar.validate() {
            for issue in nested.issues {
                errors.push(format!("sidebar.{}", issue.path), issue.message);
            }
        }
        if let Some(width) = self.content_max_width_dp {
            if !width.is_finite() || !(320.0..=2_400.0).contains(&width) {
                errors.push(
                    "content_max_width_dp",
                    "must be finite and between 320 and 2400 when provided",
                );
            }
        }
        finish(errors)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ComposerConfig {
    #[serde(default)]
    pub input_style: InputStyle,
    #[serde(default = "default_min_lines")]
    pub min_lines: u16,
    #[serde(default = "default_max_lines")]
    pub max_lines: u16,
    #[serde(default = "default_max_input_chars")]
    pub max_input_chars: u32,
    #[serde(default = "default_true")]
    pub show_tool_picker: bool,
    #[serde(default = "default_true")]
    pub show_model_picker: bool,
    #[serde(default)]
    pub show_voice_button: bool,
    #[serde(default = "default_attachment_limit")]
    pub attachment_limit: u16,
}
impl Default for ComposerConfig {
    fn default() -> Self {
        Self {
            input_style: InputStyle::default(),
            min_lines: default_min_lines(),
            max_lines: default_max_lines(),
            max_input_chars: default_max_input_chars(),
            show_tool_picker: true,
            show_model_picker: true,
            show_voice_button: false,
            attachment_limit: default_attachment_limit(),
        }
    }
}
impl ComposerConfig {
    pub fn validate(&self) -> ValidationResult {
        let mut errors = ValidationErrors { issues: Vec::new() };
        if self.min_lines == 0 || self.min_lines > 16 {
            errors.push("min_lines", "must be between 1 and 16");
        }
        if self.max_lines < self.min_lines || self.max_lines > 64 {
            errors.push("max_lines", "must be at least min_lines and at most 64");
        }
        if self.max_input_chars == 0 || self.max_input_chars > 1_000_000 {
            errors.push("max_input_chars", "must be between 1 and 1000000");
        }
        if self.attachment_limit > 64 {
            errors.push("attachment_limit", "must be at most 64");
        }
        finish(errors)
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ProductConfig {
    #[serde(default = "default_product_schema_version")]
    pub schema_version: u16,
    #[serde(default)]
    pub style: StyleConfig,
    #[serde(default)]
    pub layout: LayoutConfig,
    #[serde(default)]
    pub composer: ComposerConfig,
    #[serde(default)]
    pub agent_defaults: AgentConfig,
}
impl Default for ProductConfig {
    fn default() -> Self {
        Self {
            schema_version: PRODUCT_SCHEMA_VERSION,
            style: StyleConfig::default(),
            layout: LayoutConfig::default(),
            composer: ComposerConfig::default(),
            agent_defaults: AgentConfig::default(),
        }
    }
}
impl ProductConfig {
    pub fn simple_default() -> Self {
        Self {
            style: StyleConfig::for_preset(StylePreset::Simple, Appearance::System),
            ..Self::default()
        }
    }
    pub fn for_style(preset: StylePreset, appearance: Appearance) -> Self {
        Self {
            style: StyleConfig::for_preset(preset, appearance),
            ..Self::default()
        }
    }
    pub fn validate(&self) -> ValidationResult {
        let mut errors = ValidationErrors { issues: Vec::new() };
        if self.schema_version != PRODUCT_SCHEMA_VERSION {
            errors.push(
                "schema_version",
                format!("must be {}", PRODUCT_SCHEMA_VERSION),
            );
        }
        validate_nested(&mut errors, "style", self.style.validate());
        validate_nested(&mut errors, "layout", self.layout.validate());
        validate_nested(&mut errors, "composer", self.composer.validate());
        validate_nested(
            &mut errors,
            "agent_defaults",
            self.agent_defaults.validate(),
        );
        finish(errors)
    }
}

fn validate_tools(tools: &[ToolDefinition]) -> ValidationResult {
    let mut errors = ValidationErrors { issues: Vec::new() };
    if tools.len() > MAX_TOOL_COUNT {
        errors.push("count", format!("must be at most {MAX_TOOL_COUNT}"));
    }
    for (index, tool) in tools.iter().enumerate() {
        let path = format!("[{index}]");
        if let Err(nested) = tool.validate(&path) {
            errors.extend(nested);
        }
        if tools[..index]
            .iter()
            .any(|prior| prior.tool_id == tool.tool_id)
        {
            errors.push(format!("{path}.tool_id"), "must be unique");
        }
    }
    finish(errors)
}
fn validate_identifier(errors: &mut ValidationErrors, path: &str, value: &str, max: usize) {
    if value.is_empty() || value.len() > max {
        errors.push(path, format!("must contain 1 to {max} bytes"));
        return;
    }
    if value
        .chars()
        .any(|c| !(c.is_ascii_alphanumeric() || c == '_' || c == '-'))
    {
        errors.push(path, "may contain only ASCII letters, digits, '_' or '-'");
    }
}
fn validate_text(errors: &mut ValidationErrors, path: &str, value: &str, min: usize, max: usize) {
    let length = value.trim().len();
    if length < min || value.len() > max {
        errors.push(path, format!("must contain {min} to {max} bytes"));
    }
}
fn validate_finite_range(
    errors: &mut ValidationErrors,
    path: &str,
    value: f32,
    min: f32,
    max: f32,
) {
    if !value.is_finite() || value < min || value > max {
        errors.push(path, format!("must be finite and between {min} and {max}"));
    }
}
fn validate_nested(errors: &mut ValidationErrors, prefix: &str, result: ValidationResult) {
    if let Err(nested) = result {
        for issue in nested.issues {
            errors.push(format!("{prefix}.{}", issue.path), issue.message);
        }
    }
}
fn prefix_errors(errors: ValidationErrors, prefix: &str) -> ValidationErrors {
    ValidationErrors {
        issues: errors
            .issues
            .into_iter()
            .map(|issue| ValidationIssue {
                path: format!("{prefix}.{}", issue.path),
                message: issue.message,
            })
            .collect(),
    }
}
fn finish(errors: ValidationErrors) -> ValidationResult {
    if errors.issues.is_empty() {
        Ok(())
    } else {
        Err(errors)
    }
}

fn default_true() -> bool {
    true
}
fn default_temperature() -> f32 {
    0.7
}
fn default_top_p() -> f32 {
    1.0
}
fn default_max_output_tokens() -> u32 {
    4_096
}
fn default_ripple_strength() -> f32 {
    1.0
}
fn default_ripple_duration_ms() -> u32 {
    220
}
fn default_blur_radius_dp() -> f32 {
    0.0
}
fn default_surface_opacity() -> f32 {
    1.0
}
fn default_shadow_elevation_dp() -> f32 {
    0.0
}
fn default_shadow_opacity() -> f32 {
    0.0
}
fn default_motion_scale() -> f32 {
    1.0
}
fn default_press_scale() -> f32 {
    0.98
}
fn default_sidebar_width_dp() -> f32 {
    288.0
}
fn default_sidebar_collapsed_width_dp() -> f32 {
    72.0
}
fn default_min_lines() -> u16 {
    1
}
fn default_max_lines() -> u16 {
    8
}
fn default_max_input_chars() -> u32 {
    100_000
}
fn default_attachment_limit() -> u16 {
    16
}
fn default_product_schema_version() -> u16 {
    PRODUCT_SCHEMA_VERSION
}

#[cfg(test)]
mod tests {
    use serde::de::DeserializeOwned;

    use super::*;
    fn tool(id: &str) -> ToolDefinition {
        ToolDefinition {
            tool_id: id.into(),
            display_name: id.into(),
            description: String::new(),
            input_schema: "{}".into(),
            enabled: true,
        }
    }

    #[test]
    fn product_defaults_are_valid_and_use_simple_style() {
        let config = ProductConfig::simple_default();
        assert_eq!(config.schema_version, PRODUCT_SCHEMA_VERSION);
        assert_eq!(config.style.preset, StylePreset::Simple);
        assert!(config.validate().is_ok());
    }

    #[test]
    fn all_style_recipes_share_one_valid_configuration_shape() {
        for preset in [
            StylePreset::Simple,
            StylePreset::Liquid,
            StylePreset::Fluent,
            StylePreset::Studio,
        ] {
            let config = ProductConfig::for_style(preset, Appearance::Dark);
            assert_eq!(config.style.preset, preset);
            assert!(config.validate().is_ok(), "{preset:?}");
        }
    }

    #[test]
    fn invalid_values_are_reported_with_stable_paths() {
        let mut config = ProductConfig::default();
        config.composer.max_lines = 0;
        config.layout.sidebar.items.clear();
        config.style.effects.motion_scale = f32::NAN;
        let errors = config
            .validate()
            .expect_err("configuration must be invalid");
        let paths = errors
            .issues
            .iter()
            .map(|issue| issue.path.as_str())
            .collect::<Vec<_>>();
        assert!(paths.contains(&"composer.max_lines"));
        assert!(paths.contains(&"layout.sidebar.items"));
        assert!(paths.contains(&"style.effects.motion_scale"));
    }

    #[test]
    fn duplicate_tools_cannot_be_frozen() {
        let draft = ToolSetDraft::new(vec![tool("search"), tool("search")]);
        let errors = draft.freeze().expect_err("duplicate tool ids must fail");
        assert!(errors
            .issues
            .iter()
            .any(|issue| issue.path == "[1].tool_id"));
    }

    #[test]
    fn session_consumes_draft_and_exposes_only_read_only_tools() {
        let session = AgentSession::create(
            AgentConfig::default(),
            ToolSetDraft::new(vec![tool("search"), tool("calculator")]),
        )
        .expect("valid agent session");
        assert_eq!(session.tools().len(), 2);
        assert!(session.tools().contains("search"));
        assert!(session.validate().is_ok());
    }

    #[test]
    fn sidebar_layout_rejects_duplicate_items_and_missing_chats() {
        let layout = SidebarLayout {
            items: vec![
                SidebarItem {
                    key: SidebarItemKey::Search,
                    visible: true,
                },
                SidebarItem {
                    key: SidebarItemKey::Search,
                    visible: true,
                },
            ],
            ..SidebarLayout::default()
        };
        let errors = layout.validate().expect_err("invalid sidebar must fail");
        assert!(errors
            .issues
            .iter()
            .any(|issue| issue.message.contains("Chats")));
        assert!(errors
            .issues
            .iter()
            .any(|issue| issue.message == "must be unique"));
    }

    #[test]
    fn composer_supports_the_three_product_input_recipes() {
        for input_style in [
            InputStyle::Simple,
            InputStyle::DeepSeek,
            InputStyle::ChatGpt,
            InputStyle::Claude,
        ] {
            assert!(ComposerConfig {
                input_style,
                ..ComposerConfig::default()
            }
            .validate()
            .is_ok());
        }
    }

    #[test]
    fn composer_input_style_is_the_shared_layout_style() {
        fn accepts_layout_style(_: crate::composer_layout::InputStyle) {}

        accepts_layout_style(InputStyle::Simple);
        assert_eq!(ComposerConfig::default().input_style, InputStyle::Simple);
    }

    #[test]
    fn restored_sessions_reject_invalid_snapshots() {
        let invalid_agent = AgentConfig {
            temperature: f32::INFINITY,
            ..Default::default()
        };
        let bad = StoredSession {
            agent: invalid_agent,
            tools: ToolSetDraft::empty(),
        };
        assert!(AgentSession::try_from(bad).is_err());
        let bad = StoredSession {
            agent: AgentConfig::default(),
            tools: ToolSetDraft::new(vec![tool("a"), tool("a")]),
        };
        assert!(AgentSession::try_from(bad).is_err());
    }

    #[test]
    fn later_edits_only_apply_to_new_sessions() {
        let mut draft = ToolSetDraft::new(vec![tool("search")]);
        let first = AgentSession::create(AgentConfig::default(), draft.clone()).unwrap();
        draft.remove_by_id("search").unwrap();
        draft.push(tool("calculator"));
        let next = AgentSession::create(AgentConfig::default(), draft).unwrap();
        assert_eq!(first.tools().tools(), &[tool("search")]);
        assert_eq!(next.tools().tools(), &[tool("calculator")]);
    }

    #[test]
    fn custom_order_is_preserved_and_duplicates_are_rejected() {
        let mut config = ProductConfig::default();
        config.layout.header_actions = vec![HeaderAction::More, HeaderAction::Search];
        config.layout.sidebar.items.reverse();
        config.validate().unwrap();
        assert_eq!(config.layout.sidebar.items[0].key, SidebarItemKey::Settings);
        config.layout.header_actions.push(HeaderAction::More);
        config.layout.sidebar.items.last_mut().unwrap().visible = false;
        let err = config.validate().unwrap_err();
        assert!(err
            .issues
            .iter()
            .any(|e| e.path == "layout.header_actions[2]"));
        assert!(err.issues.iter().any(|e| e.path == "layout.sidebar.items"));
    }

    #[test]
    fn public_models_implement_serde() {
        fn assert_serde<T: Serialize + DeserializeOwned>() {}
        assert_serde::<ProductConfig>();
        assert_serde::<AgentSession>();
        assert_serde::<FrozenToolSet>();
        assert_serde::<ToolSetDraft>();
        assert_serde::<SidebarLayout>();
        assert_serde::<ComposerConfig>();
        assert_serde::<EffectTuning>();
    }
}
