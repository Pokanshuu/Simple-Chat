//! Onboarding wizard UI state: the current step, the typed API key, the chosen
//! model and accent colour, the backup-import flags and the Round-8 feature
//! switches (cross-chat memory and thinking display).
//!
//! `OnboardingScreen` used to keep all of this in Compose: `var step by
//! remember { mutableStateOf(OnboardingStep.WELCOME) }`, `apiKey`,
//! `selectedModel`, `selectedTheme`, `imported`, `showImportModes`,
//! `selectedImportMode`, `crossChatMemory`, `thinkingDisplay`, plus local
//! `next()` / `previous()` helpers. The valid steps, the wire ids and every
//! wizard transition now live in [`OnboardingState`]; Compose reads the
//! snapshot and sends intents through the Kotlin `OnboardingController`.
//!
//! What deliberately stays in Kotlin (transient I/O and side effects, not
//! wizard state):
//! - `busy` (verification / import in flight), `error` (localised validation
//!   message) and `pendingFile` (staged temp file): these describe an
//!   in-progress side effect, not a wizard choice, and are not restorable;
//! - `progressFlow` (import percentage) and the file staging / deletion,
//!   `chatApi.fetchModels` and `repository.importExternal` calls;
//! - `verifyKey()`'s `sk-` / length / ASCII check and the `error` text, which
//!   stays localised in resources. Rust stores the raw key verbatim and only
//!   decides whether the key is blank for navigation;
//! - the `SettingsStore` writes in `finish()` (provider, API key, accent
//!   colour, cross-chat memory, thinking display, onboarding complete) and the
//!   resulting switch from onboarding to chat;
//! - the Kotlin enums' rendering metadata (`OnboardingStep` declaration order,
//!   `ProviderKind` / `AccentColor` / `ImportMode` labels and the
//!   `ThinkingDisplayControls` UI). The Kotlin enums mirror the Rust wire ids
//!   and the controller tests walk every entry through the real JNI library
//!   to assert both agree.
//!
//! Wire format is fixed and covered by tests:
//! - state fields are camelCase: `step`, `apiKey`, `selectedModelId`,
//!   `selectedThemeId`, `imported`, `showImportModes`,
//!   `selectedImportModeId`, `crossChatMemory`, `thinkingDisplay`;
//! - `step` is the lowercase step name (`"welcome"`, `"key"`, `"model"`,
//!   `"backup"`, `"theme"`, `"features"`), matching
//!   `OnboardingStep.name.lowercase()` in Kotlin;
//! - `selectedModelId` is one of the two model ids the MODEL page offers:
//!   `"deepseek-flash"` (`ProviderKind.DEEPSEEK.defaultModel`, the default) or
//!   `"deepseek-v4-pro"` (`DEEPSEEK_PRO`);
//! - `selectedThemeId` is a Kotlin `AccentColor.name`: `"BLUE"` (default),
//!   `"GREEN"`, `"RED"`, `"PINK"`, `"PURPLE"`, `"BROWN"`, `"GRAY"`;
//! - `selectedImportModeId` is a Kotlin `ImportMode.name`: `"MERGE"`
//!   (default), `"REPLACE_SAME"`, `"RENAME"`, `"SYNC_APPLY"`. The import-mode
//!   dialog still offers only the first three, exactly like the old
//!   `listOf(MERGE, REPLACE_SAME, RENAME)`; `SYNC_APPLY` is a legal enum value
//!   (and therefore a legal restored/set state) but is never presented;
//! - `thinkingDisplay` has the exact shape of `ThinkingDisplaySettings`
//!   (`apiProfileJson` encodes it with `encodeDefaults = true`):
//!   `{"expand":false,"during":"FULL","after":"EXPAND"}`, where `during` is
//!   `"FULL"`/`"PARTIAL"` and `after` is `"EXPAND"`/`"COLLAPSE"`; the default
//!   is `ThinkingDisplaySettings()` (`expand=false`, `FULL`, `EXPAND`);
//! - events are internally tagged with `type` and camelCase variant/field
//!   names: `{"type":"next"}`, `{"type":"previous"}`, `{"type":"skipKey"}`,
//!   `{"type":"setApiKey","value":"sk-..."}`,
//!   `{"type":"setModel","id":"deepseek-v4-pro"}`,
//!   `{"type":"setTheme","id":"GREEN"}`,
//!   `{"type":"setImported","value":true}`,
//!   `{"type":"setShowImportModes","value":true}`,
//!   `{"type":"setImportMode","id":"RENAME"}`,
//!   `{"type":"setCrossChatMemory","value":true}` and
//!   `{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}`.
//!
//! ## Events
//!
//! - `next` — the old `next()`:
//!   `WELCOME -> KEY`, `KEY -> MODEL` when `apiKey` is non-blank else
//!   `BACKUP`, `MODEL -> BACKUP`, `BACKUP -> THEME`, `THEME -> FEATURES` and
//!   `FEATURES -> FEATURES`. The KEY page's forward button is `verifyKey()`,
//!   not this event; a successful verification calls `next()` and therefore
//!   reaches MODEL. The event itself only applies the old `next()` rule, so
//!   `skipKey` is the explicit way to take the "Later" link.
//! - `previous` — the old `previous()`: `WELCOME/KEY -> WELCOME`,
//!   `MODEL -> KEY`, `BACKUP -> MODEL` when `apiKey` is non-blank else `KEY`,
//!   `THEME -> BACKUP`, `FEATURES -> THEME`. Skipping the key never passes
//!   through MODEL on the way back either. Clearing `error` is a Kotlin
//!   side effect of the screen's wrapper, not state.
//! - `skipKey` — the KEY page's "Later" link, old
//!   `apiKey = ""; error = null; step = BACKUP`: clears the key and enters
//!   BACKUP. The link only exists on KEY, so from any other step the event is
//!   ignored (a true no-op, including the key).
//! - `setApiKey { value }` — the key field changed. The raw value is stored
//!   verbatim (not trimmed); arbitrary partial text is allowed while typing,
//!   `verifyKey()` stays the only format validation. Empty/whitespace-only is
//!   allowed on every step except MODEL (see invariants).
//! - `setModel { id }` — choose one of the two model ids above. Any other id
//!   (including different case or surrounding whitespace) is ignored and the
//!   snapshot is returned unchanged.
//! - `setTheme { id }` — choose an `AccentColor.name`; unknown ids are
//!   ignored.
//! - `setImportMode { id }` — choose an `ImportMode.name`; unknown ids are
//!   ignored. Selecting a mode never changes `imported` or `showImportModes`.
//! - `setImported { value }` — the imported flag written by the import
//!   coroutine (`true` after `repository.importExternal` succeeds). It is
//!   sticky across navigation until a later import fails or a `false` is set;
//!   the old code never cleared it either.
//! - `setShowImportModes { value }` — the import-mode dialog visibility: the
//!   launcher callback sets `true` after staging the picked file, and
//!   confirming/cancelling sets `false`. The dialog belongs to BACKUP, so the
//!   event only sticks on BACKUP; on every other step it normalizes to
//!   `false`.
//! - `setCrossChatMemory { value }` — the Round-8 cross-chat memory switch on
//!   FEATURES (default `false`, the old `mutableStateOf(false)`).
//! - `setThinkingDisplay { value }` — the Round-8 thinking display policy on
//!   FEATURES. The value is a complete `ThinkingDisplaySettings` object; an
//!   unknown `during`/`after` id, a missing field or a wrong type rejects the
//!   event (`Err`, state untouched). Disabling `expand` does not reset
//!   `during`/`after`: the old `ThinkingDisplayControls` did `thinking.copy(...)`
//!   and kept the hidden choices, so they survive toggling the switch off and
//!   on again.
//!
//! Unknown `type` values, missing/mistyped event fields and malformed JSON
//! are rejected by `apply_json`; the caller's state is never mutated, so the
//! JNI dispatcher returns `null` and Kotlin keeps its previous snapshot.
//! Unknown *string ids* inside an otherwise well-formed `setModel` /
//! `setTheme` / `setImportMode` event are ignored (not an error): they cannot
//! be produced by the UI and must not reset a valid selection.
//!
//! ## Invariants (enforced by [`OnboardingState::normalized`] after every
//! event and restore)
//!
//! 1. Every id field is one of the values listed above. The public struct only
//!    exposes typed enums, so an invalid value cannot be represented; restore
//!    maps unknown ids back to their default (`welcome`, `deepseek-flash`,
//!    `BLUE`, `MERGE`, `FULL`, `EXPAND`).
//! 2. `step == model` implies a non-blank `apiKey`: the old wizard only reached
//!    MODEL after verification (a non-blank key), and `next()` from KEY with a
//!    blank key goes straight to BACKUP. A state that violates this (for
//!    example a restored `{"step":"model","apiKey":""}`, or clearing the key
//!    with `setApiKey` while on MODEL) normalizes to `KEY`; the raw key value
//!    is kept as-is. `backup`, `theme` and `features` are reachable without a
//!    key by design (the "Later" link), so a blank key is valid there.
//! 3. `showImportModes` is only true on `backup` (the dialog is opened from
//!    BackupPage and confirming/cancelling closes it). Leaving BACKUP through
//!    `next`, `previous`, `skipKey`, `setShowImportModes` or restore clears the
//!    dialog flag; `imported` is not touched.
//! 4. `apiKey` is stored raw: not trimmed, not masked, not validated by Rust.
//!
//! ## Restore
//!
//! [`OnboardingState::restore`] accepts the snapshot written by `to_json` and
//! repairs inconsistent but well-typed values. A blank string restores
//! [`Default`]; malformed JSON, a non-object shape, `thinkingDisplay` that is
//! not an object, a wrong field type or an unknown event `type` is an `Err`
//! (the JNI factory falls back to `Default`). Missing fields take their
//! default and unknown extra fields are ignored so older snapshots keep
//! restoring when fields are added. Unknown *ids* inside a well-typed snapshot
//! are not an error: each unknown id falls back to that field's default, the
//! remaining fields are kept.

use serde::{Deserialize, Serialize};

/// `true` when the raw key contains at least one non-whitespace character.
///
/// Matches Kotlin's `String.isNotBlank()`, which the old `next()` and
/// `previous()` used. Rust never trims the stored key; this is only the
/// navigation predicate.
fn key_is_present(api_key: &str) -> bool {
    !api_key.trim().is_empty()
}

/// Every step `OnboardingScreen` can show, in the same order as the Kotlin
/// `OnboardingStep` enum.
///
/// Serialized as lowercase (`"welcome"`, `"key"`, ...), which is exactly
/// `OnboardingStep.name.lowercase()` on the Kotlin side. The declaration order
/// drives the old progress indicator (`step.ordinal`) and the slide direction
/// in `AnimatedContent`, so it is part of the contract.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum OnboardingStep {
    /// Welcome page; the only step without a back button.
    #[default]
    Welcome,
    /// API key entry / verification page.
    Key,
    /// Model choice page; only reachable with a non-blank key.
    Model,
    /// Backup import page (can be skipped, and reached without a key).
    Backup,
    /// Accent colour choice page.
    Theme,
    /// Round-8 more-features page (cross-chat memory + thinking display).
    Features,
}

impl OnboardingStep {
    /// All steps in Kotlin declaration order. The table test walks this list so
    /// a new step cannot be added without a wire id.
    pub const ALL: [OnboardingStep; 6] = [
        OnboardingStep::Welcome,
        OnboardingStep::Key,
        OnboardingStep::Model,
        OnboardingStep::Backup,
        OnboardingStep::Theme,
        OnboardingStep::Features,
    ];

    /// Wire id of the step (`"welcome"`, `"key"`, ...), kept in lockstep with
    /// the serde snake_case name by `step_table_matches_kotlin_onboarding_step_order`.
    pub const fn wire(self) -> &'static str {
        match self {
            OnboardingStep::Welcome => "welcome",
            OnboardingStep::Key => "key",
            OnboardingStep::Model => "model",
            OnboardingStep::Backup => "backup",
            OnboardingStep::Theme => "theme",
            OnboardingStep::Features => "features",
        }
    }

    /// Parses a wire id; `None` for anything that is not one of [`Self::ALL`].
    pub fn from_wire(id: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|step| step.wire() == id)
    }
}

/// The models the onboarding MODEL page offers (`ModelPage`'s two rows).
///
/// Wire ids are the actual model ids, not enum names: the default is
/// `ProviderKind.DEEPSEEK.defaultModel` (`DEEPSEEK_FLASH`, `"deepseek-flash"`)
/// and the Pro row is `DEEPSEEK_PRO` (`"deepseek-v4-pro"`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
pub enum OnboardingModel {
    /// `ProviderKind.DEEPSEEK.defaultModel` / `DEEPSEEK_FLASH`.
    #[default]
    #[serde(rename = "deepseek-flash")]
    DeepSeekFlash,
    /// `DEEPSEEK_PRO`.
    #[serde(rename = "deepseek-v4-pro")]
    DeepSeekPro,
}

impl OnboardingModel {
    /// Both model rows, in `ModelPage` order (Pro first, default Flash second);
    /// the default selection stays Flash, as the old `mutableStateOf` had it.
    pub const ALL: [OnboardingModel; 2] =
        [OnboardingModel::DeepSeekFlash, OnboardingModel::DeepSeekPro];

    /// Actual model id sent to the API and stored by `finish()`.
    pub const fn wire(self) -> &'static str {
        match self {
            OnboardingModel::DeepSeekFlash => "deepseek-flash",
            OnboardingModel::DeepSeekPro => "deepseek-v4-pro",
        }
    }

    /// Parses an actual model id; `None` for anything else.
    pub fn from_wire(id: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|model| model.wire() == id)
    }
}

/// Accent colour choices, matching Kotlin `AccentColor.name` and
/// `SettingsStore.setAccentColor(selectedTheme.name)`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "UPPERCASE")]
pub enum OnboardingTheme {
    /// `AccentColor.BLUE`, the old `mutableStateOf(AccentColor.BLUE)` default.
    #[default]
    Blue,
    /// `AccentColor.GREEN`.
    Green,
    /// `AccentColor.RED`.
    Red,
    /// `AccentColor.PINK`.
    Pink,
    /// `AccentColor.PURPLE`.
    Purple,
    /// `AccentColor.BROWN`.
    Brown,
    /// `AccentColor.GRAY`.
    Gray,
}

impl OnboardingTheme {
    /// All themes in Kotlin `AccentColor` declaration order.
    pub const ALL: [OnboardingTheme; 7] = [
        OnboardingTheme::Blue,
        OnboardingTheme::Green,
        OnboardingTheme::Red,
        OnboardingTheme::Pink,
        OnboardingTheme::Purple,
        OnboardingTheme::Brown,
        OnboardingTheme::Gray,
    ];

    /// `AccentColor.name`, written verbatim by `setAccentColor`.
    pub const fn wire(self) -> &'static str {
        match self {
            OnboardingTheme::Blue => "BLUE",
            OnboardingTheme::Green => "GREEN",
            OnboardingTheme::Red => "RED",
            OnboardingTheme::Pink => "PINK",
            OnboardingTheme::Purple => "PURPLE",
            OnboardingTheme::Brown => "BROWN",
            OnboardingTheme::Gray => "GRAY",
        }
    }

    /// Parses an `AccentColor.name`; `None` for anything else.
    pub fn from_wire(id: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|theme| theme.wire() == id)
    }
}

/// Backup import strategies, matching Kotlin `ImportMode.name`.
///
/// `SYNC_APPLY` is a legal `ImportMode` and therefore accepted by the state,
/// but the onboarding dialog (like the old `listOf`) only offers MERGE,
/// REPLACE_SAME and RENAME.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum OnboardingImportMode {
    /// `ImportMode.MERGE`, the old `mutableStateOf(ImportMode.MERGE)` default.
    #[default]
    Merge,
    /// `ImportMode.REPLACE_SAME`.
    ReplaceSame,
    /// `ImportMode.RENAME`.
    Rename,
    /// `ImportMode.SYNC_APPLY` (valid enum value, not offered in the dialog).
    SyncApply,
}

impl OnboardingImportMode {
    /// All import modes in Kotlin `ImportMode` declaration order.
    pub const ALL: [OnboardingImportMode; 4] = [
        OnboardingImportMode::Merge,
        OnboardingImportMode::ReplaceSame,
        OnboardingImportMode::Rename,
        OnboardingImportMode::SyncApply,
    ];

    /// `ImportMode.name`.
    pub const fn wire(self) -> &'static str {
        match self {
            OnboardingImportMode::Merge => "MERGE",
            OnboardingImportMode::ReplaceSame => "REPLACE_SAME",
            OnboardingImportMode::Rename => "RENAME",
            OnboardingImportMode::SyncApply => "SYNC_APPLY",
        }
    }

    /// Parses an `ImportMode.name`; `None` for anything else.
    pub fn from_wire(id: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|mode| mode.wire() == id)
    }
}

/// During-streaming thinking display policy, matching Kotlin `ThinkingDuring`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "UPPERCASE")]
pub enum ThinkingDuring {
    /// `ThinkingDuring.FULL` (the `ThinkingDisplaySettings` default).
    #[default]
    Full,
    /// `ThinkingDuring.PARTIAL`.
    Partial,
}

impl ThinkingDuring {
    /// `ThinkingDuring.name`.
    pub const fn wire(self) -> &'static str {
        match self {
            ThinkingDuring::Full => "FULL",
            ThinkingDuring::Partial => "PARTIAL",
        }
    }

    /// Parses a `ThinkingDuring.name`; `None` for anything else.
    pub fn from_wire(id: &str) -> Option<Self> {
        match id {
            "FULL" => Some(ThinkingDuring::Full),
            "PARTIAL" => Some(ThinkingDuring::Partial),
            _ => None,
        }
    }
}

/// Post-thinking display policy, matching Kotlin `ThinkingAfter`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "UPPERCASE")]
pub enum ThinkingAfter {
    /// `ThinkingAfter.EXPAND` (the `ThinkingDisplaySettings` default).
    #[default]
    Expand,
    /// `ThinkingAfter.COLLAPSE`.
    Collapse,
}

impl ThinkingAfter {
    /// `ThinkingAfter.name`.
    pub const fn wire(self) -> &'static str {
        match self {
            ThinkingAfter::Expand => "EXPAND",
            ThinkingAfter::Collapse => "COLLAPSE",
        }
    }

    /// Parses a `ThinkingAfter.name`; `None` for anything else.
    pub fn from_wire(id: &str) -> Option<Self> {
        match id {
            "EXPAND" => Some(ThinkingAfter::Expand),
            "COLLAPSE" => Some(ThinkingAfter::Collapse),
            _ => None,
        }
    }
}

/// Structured `ThinkingDisplaySettings` snapshot.
///
/// Field order and enum names match Kotlin's `@Serializable` DTO byte for byte:
/// `{"expand":false,"during":"FULL","after":"EXPAND"}`. The old wizard kept
/// this value in `var thinkingDisplay by remember { mutableStateOf(
/// ThinkingDisplaySettings()) }` and `ThinkingDisplayControls` replaced it with
/// `thinking.copy(...)`; `finish()` then called `setThinkingDisplay(thinking)`.
///
/// Unlike the snapshot wire helper, this type has no `#[serde(default)]` on
/// its fields: a `setThinkingDisplay` event must carry all three fields.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct ThinkingDisplayState {
    /// Master switch (`ThinkingDisplaySettings.expand`).
    pub expand: bool,
    /// During-generation policy (`ThinkingDisplaySettings.during`).
    pub during: ThinkingDuring,
    /// After-generation policy (`ThinkingDisplaySettings.after`).
    pub after: ThinkingAfter,
}

impl ThinkingDisplayState {
    /// The Kotlin default `ThinkingDisplaySettings()`.
    pub const DEFAULT: Self = Self {
        expand: false,
        during: ThinkingDuring::Full,
        after: ThinkingAfter::Expand,
    };
}

/// Everything the onboarding wizard used to keep locally for its business UI
/// state. Missing JSON fields fall back to [`Default`], so older snapshots keep
/// restoring after fields are added.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct OnboardingState {
    /// Current wizard step; always one of [`OnboardingStep::ALL`].
    pub step: OnboardingStep,
    /// Raw API key text (never trimmed or validated by Rust).
    pub api_key: String,
    /// Selected model id; one of [`OnboardingModel::ALL`].
    pub selected_model_id: OnboardingModel,
    /// Selected accent colour; one of [`OnboardingTheme::ALL`].
    pub selected_theme_id: OnboardingTheme,
    /// Whether the backup import finished successfully (old `imported`).
    pub imported: bool,
    /// Import-mode dialog visibility (old `showImportModes`); only true on
    /// BACKUP after normalization.
    pub show_import_modes: bool,
    /// Selected import strategy; one of [`OnboardingImportMode::ALL`].
    pub selected_import_mode_id: OnboardingImportMode,
    /// Round-8 cross-chat memory switch (old `crossChatMemory`).
    pub cross_chat_memory: bool,
    /// Round-8 thinking display policy (old `thinkingDisplay`).
    pub thinking_display: ThinkingDisplayState,
}

impl Default for OnboardingState {
    fn default() -> Self {
        Self {
            step: OnboardingStep::Welcome,
            api_key: String::new(),
            selected_model_id: OnboardingModel::DeepSeekFlash,
            selected_theme_id: OnboardingTheme::Blue,
            imported: false,
            show_import_modes: false,
            selected_import_mode_id: OnboardingImportMode::Merge,
            cross_chat_memory: false,
            thinking_display: ThinkingDisplayState::DEFAULT,
        }
    }
}

/// Lenient wire mirror used only by [`OnboardingState::restore`]: every id is
/// read as a string so unknown ids can fall back to their default instead of
/// failing the whole snapshot, while wrong JSON types still fail serde.
#[derive(Debug, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct OnboardingStateWire {
    step: String,
    api_key: String,
    selected_model_id: String,
    selected_theme_id: String,
    imported: bool,
    show_import_modes: bool,
    selected_import_mode_id: String,
    cross_chat_memory: bool,
    thinking_display: ThinkingDisplayWire,
}

impl Default for OnboardingStateWire {
    fn default() -> Self {
        let state = OnboardingState::default();
        Self {
            step: state.step.wire().to_owned(),
            api_key: state.api_key,
            selected_model_id: state.selected_model_id.wire().to_owned(),
            selected_theme_id: state.selected_theme_id.wire().to_owned(),
            imported: state.imported,
            show_import_modes: state.show_import_modes,
            selected_import_mode_id: state.selected_import_mode_id.wire().to_owned(),
            cross_chat_memory: state.cross_chat_memory,
            thinking_display: ThinkingDisplayWire::from(state.thinking_display),
        }
    }
}

/// Lenient mirror of [`ThinkingDisplayState`]: unknown enum names fall back to
/// the `ThinkingDisplaySettings` defaults (`FULL` / `EXPAND`) per field.
#[derive(Debug, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ThinkingDisplayWire {
    expand: bool,
    during: String,
    after: String,
}

impl Default for ThinkingDisplayWire {
    fn default() -> Self {
        Self::from(ThinkingDisplayState::DEFAULT)
    }
}

impl From<ThinkingDisplayState> for ThinkingDisplayWire {
    fn from(value: ThinkingDisplayState) -> Self {
        Self {
            expand: value.expand,
            during: value.during.wire().to_owned(),
            after: value.after.wire().to_owned(),
        }
    }
}

impl From<OnboardingStateWire> for OnboardingState {
    fn from(wire: OnboardingStateWire) -> Self {
        let thinking = wire.thinking_display;
        Self {
            step: OnboardingStep::from_wire(&wire.step).unwrap_or_default(),
            api_key: wire.api_key,
            selected_model_id: OnboardingModel::from_wire(&wire.selected_model_id)
                .unwrap_or_default(),
            selected_theme_id: OnboardingTheme::from_wire(&wire.selected_theme_id)
                .unwrap_or_default(),
            imported: wire.imported,
            show_import_modes: wire.show_import_modes,
            selected_import_mode_id: OnboardingImportMode::from_wire(&wire.selected_import_mode_id)
                .unwrap_or_default(),
            cross_chat_memory: wire.cross_chat_memory,
            thinking_display: ThinkingDisplayState {
                expand: thinking.expand,
                during: ThinkingDuring::from_wire(&thinking.during).unwrap_or_default(),
                after: ThinkingAfter::from_wire(&thinking.after).unwrap_or_default(),
            },
        }
    }
}

/// One onboarding-wizard intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum OnboardingEvent {
    /// The old `next()`: move forward according to the step table.
    Next,
    /// The old `previous()`: move back according to the step table.
    Previous,
    /// The KEY page's "Later" link: clear the key and jump to BACKUP.
    SkipKey,
    /// Key field changed; raw value (not trimmed).
    SetApiKey { value: String },
    /// Choose a model id; unknown ids are ignored.
    SetModel { id: String },
    /// Choose an `AccentColor.name`; unknown ids are ignored.
    SetTheme { id: String },
    /// Backup import finished/failed flag.
    SetImported { value: bool },
    /// Import-mode dialog visibility; only sticks on BACKUP.
    SetShowImportModes { value: bool },
    /// Choose an `ImportMode.name`; unknown ids are ignored.
    SetImportMode { id: String },
    /// FEATURES: cross-chat memory switch.
    SetCrossChatMemory { value: bool },
    /// FEATURES: full thinking display policy.
    SetThinkingDisplay { value: ThinkingDisplayState },
}

impl OnboardingState {
    /// Parses a saved snapshot and repairs it to satisfy the invariants.
    ///
    /// A blank string restores [`Default`]; malformed JSON, a non-object shape,
    /// a `thinkingDisplay` that is not an object or a wrong field type is an
    /// `Err` so callers can decide how to recover (the JNI entry point starts
    /// from defaults). Missing fields take their default, unknown fields are
    /// ignored, and an unknown id inside a well-typed field falls back to that
    /// field's default (see the module docs).
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        // A snapshot must be a JSON object. Parsing through `Map` first stops
        // serde's positional struct form from accepting `[]`/`["welcome", ...]`
        // as a state, which would let a wrong wire shape silently restore
        // defaults.
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        // `thinkingDisplay` is a nested object; guard it explicitly so a
        // sequence cannot be taken as a positional `ThinkingDisplayWire`.
        if let Some(display) = object.get("thinkingDisplay") {
            if !display.is_object() {
                return Err(<serde_json::Error as serde::de::Error>::custom(
                    "thinkingDisplay must be a JSON object",
                ));
            }
        }
        let wire: OnboardingStateWire = serde_json::from_value(serde_json::Value::Object(object))?;
        Ok(Self::from(wire).normalized())
    }

    /// Serializes the snapshot in the camelCase wire shape.
    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &OnboardingEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            OnboardingEvent::Next => {
                // Old `next()`: KEY only passes through MODEL when a key is
                // present; FEATURES is sticky. The KEY page's forward button is
                // verifyKey(), which calls next() only after a successful fetch.
                next.step = match next.step {
                    OnboardingStep::Welcome => OnboardingStep::Key,
                    OnboardingStep::Key => {
                        if key_is_present(&next.api_key) {
                            OnboardingStep::Model
                        } else {
                            OnboardingStep::Backup
                        }
                    }
                    OnboardingStep::Model => OnboardingStep::Backup,
                    OnboardingStep::Backup => OnboardingStep::Theme,
                    OnboardingStep::Theme | OnboardingStep::Features => OnboardingStep::Features,
                };
            }
            OnboardingEvent::Previous => {
                // Old `previous()`: the exact reverse; skipping the key never
                // passes through MODEL on the way back either.
                next.step = match next.step {
                    OnboardingStep::Welcome | OnboardingStep::Key => OnboardingStep::Welcome,
                    OnboardingStep::Model => OnboardingStep::Key,
                    OnboardingStep::Backup => {
                        if key_is_present(&next.api_key) {
                            OnboardingStep::Model
                        } else {
                            OnboardingStep::Key
                        }
                    }
                    OnboardingStep::Theme => OnboardingStep::Backup,
                    OnboardingStep::Features => OnboardingStep::Theme,
                };
            }
            OnboardingEvent::SkipKey => {
                // Old "Later" link: `apiKey = ""; error = null; step = BACKUP`.
                // The link is only rendered on KEY; from another step there is
                // no such action, so do not clear or jump.
                if next.step == OnboardingStep::Key {
                    next.api_key.clear();
                    next.step = OnboardingStep::Backup;
                }
            }
            OnboardingEvent::SetApiKey { value } => {
                // Raw text as typed; `normalized()` sends MODEL without a key
                // back to KEY.
                next.api_key = value.clone();
            }
            OnboardingEvent::SetModel { id } => {
                if let Some(model) = OnboardingModel::from_wire(id) {
                    next.selected_model_id = model;
                }
            }
            OnboardingEvent::SetTheme { id } => {
                if let Some(theme) = OnboardingTheme::from_wire(id) {
                    next.selected_theme_id = theme;
                }
            }
            OnboardingEvent::SetImported { value } => {
                next.imported = *value;
            }
            OnboardingEvent::SetShowImportModes { value } => {
                // `normalized()` only keeps true on BACKUP.
                next.show_import_modes = *value;
            }
            OnboardingEvent::SetImportMode { id } => {
                if let Some(mode) = OnboardingImportMode::from_wire(id) {
                    next.selected_import_mode_id = mode;
                }
            }
            OnboardingEvent::SetCrossChatMemory { value } => {
                next.cross_chat_memory = *value;
            }
            OnboardingEvent::SetThinkingDisplay { value } => {
                // The whole `ThinkingDisplaySettings` value, including the
                // hidden during/after choices when expand is off.
                next.thinking_display = *value;
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events (unknown `type`,
    /// missing/wrong fields, unknown thinking-display id) return `Err` and
    /// leave the caller's state untouched (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: OnboardingEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level.
    ///
    /// The id sets are enforced by the typed fields (only legal enum values can
    /// exist), so the runtime checks are the cross-field ones.
    pub fn invariants_hold(&self) -> bool {
        let model_has_key = self.step != OnboardingStep::Model || key_is_present(&self.api_key);
        let dialog_only_on_backup = !self.show_import_modes || self.step == OnboardingStep::Backup;
        model_has_key && dialog_only_on_backup
    }

    /// Repairs every invariant deterministically:
    /// - MODEL without a non-blank key falls back to KEY (the raw key text is
    ///   kept verbatim, including whitespace);
    /// - a `showImportModes` flag outside BACKUP is cleared (the dialog only
    ///   belongs to the backup page).
    fn normalized(mut self) -> Self {
        if self.step == OnboardingStep::Model && !key_is_present(&self.api_key) {
            self.step = OnboardingStep::Key;
        }
        if self.step != OnboardingStep::Backup {
            self.show_import_modes = false;
        }
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = concat!(
        r#"{"step":"welcome","apiKey":"","selectedModelId":"deepseek-flash","#,
        r#""selectedThemeId":"BLUE","imported":false,"showImportModes":false,"#,
        r#""selectedImportModeId":"MERGE","crossChatMemory":false,"#,
        r#""thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
    );

    fn state(json: &str) -> OnboardingState {
        OnboardingState::restore(json).unwrap_or_else(|error| panic!("bad state {json}: {error}"))
    }

    fn event(json: &str) -> OnboardingEvent {
        serde_json::from_str(json).unwrap_or_else(|error| panic!("bad event {json}: {error}"))
    }

    /// Applies one event, asserting the result still satisfies the invariants.
    fn apply(base: &OnboardingState, event: &OnboardingEvent) -> OnboardingState {
        let next = base.apply(event);
        assert!(
            next.invariants_hold(),
            "invariant broken by {event:?}: {next:?}"
        );
        next
    }

    /// Applies one wire-shape event to `state` through the pure transition.
    fn on(base: &OnboardingState, json: &str) -> OnboardingState {
        apply(base, &event(json))
    }

    // ── Wire shape ───────────────────────────────────────────────────────────

    #[test]
    fn default_state_is_welcome_with_legacy_defaults() {
        let default = OnboardingState::default();
        assert_eq!(default.step, OnboardingStep::Welcome);
        assert_eq!(default.api_key, "");
        assert_eq!(default.selected_model_id, OnboardingModel::DeepSeekFlash);
        assert_eq!(default.selected_model_id.wire(), "deepseek-flash");
        assert_eq!(default.selected_theme_id, OnboardingTheme::Blue);
        assert!(!default.imported);
        assert!(!default.show_import_modes);
        assert_eq!(default.selected_import_mode_id, OnboardingImportMode::Merge);
        assert!(!default.cross_chat_memory);
        assert_eq!(default.thinking_display, ThinkingDisplayState::DEFAULT);
        assert_eq!(
            default.thinking_display,
            ThinkingDisplayState {
                expand: false,
                during: ThinkingDuring::Full,
                after: ThinkingAfter::Expand,
            }
        );
        assert!(default.invariants_hold());
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(state(DEFAULT_JSON), default);
    }

    #[test]
    fn state_json_is_locked_and_camel_case() {
        let full = OnboardingState {
            step: OnboardingStep::Features,
            api_key: "sk-test".into(),
            selected_model_id: OnboardingModel::DeepSeekPro,
            selected_theme_id: OnboardingTheme::Green,
            imported: true,
            show_import_modes: false,
            selected_import_mode_id: OnboardingImportMode::Rename,
            cross_chat_memory: true,
            thinking_display: ThinkingDisplayState {
                expand: true,
                during: ThinkingDuring::Partial,
                after: ThinkingAfter::Collapse,
            },
        };
        assert_eq!(
            full.to_json().unwrap(),
            concat!(
                r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","#,
                r#""selectedThemeId":"GREEN","imported":true,"showImportModes":false,"#,
                r#""selectedImportModeId":"RENAME","crossChatMemory":true,"#,
                r#""thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
            )
        );
        assert_eq!(state(&full.to_json().unwrap()), full);

        // Every step serializes to its documented lowercase wire id, and a
        // default state with just that step round-trips (MODEL needs a key).
        for step in OnboardingStep::ALL {
            let mut sample = OnboardingState::default();
            sample.step = step;
            if step == OnboardingStep::Model {
                sample.api_key = "sk-test".into();
            }
            let json = sample.to_json().unwrap();
            assert!(
                json.starts_with(&format!(r#"{{"step":"{}""#, step.wire())),
                "step prefix of {step:?}: {json}"
            );
            assert_eq!(state(&json), sample);
        }
    }

    #[test]
    fn step_table_matches_kotlin_onboarding_step_order() {
        // Rust sole source of truth: ALL order, wire id and serde name agree.
        let table: [(&str, OnboardingStep); 6] = [
            ("welcome", OnboardingStep::Welcome),
            ("key", OnboardingStep::Key),
            ("model", OnboardingStep::Model),
            ("backup", OnboardingStep::Backup),
            ("theme", OnboardingStep::Theme),
            ("features", OnboardingStep::Features),
        ];
        assert_eq!(OnboardingStep::ALL.len(), 6);
        for (index, (wire, step)) in table.iter().enumerate() {
            assert_eq!(OnboardingStep::ALL[index], *step, "ALL order at {index}");
            assert_eq!(step.wire(), *wire, "wire() of {step:?}");
            assert_eq!(
                serde_json::to_value(step).unwrap(),
                serde_json::Value::String((*wire).to_owned()),
                "serde name of {step:?}"
            );
            assert_eq!(OnboardingStep::from_wire(wire), Some(*step));
        }
        for bad in ["", "Welcome", "WELCOME", "welcome ", "intro", "models"] {
            assert_eq!(OnboardingStep::from_wire(bad), None, "from_wire({bad:?})");
        }
        // Declaration order drives the progress indicator and slide direction.
        assert_eq!(
            OnboardingStep::ALL.map(|step| step.wire()),
            ["welcome", "key", "model", "backup", "theme", "features"]
        );
    }

    #[test]
    fn model_table_matches_kotlin_model_options() {
        let table: [(&str, OnboardingModel); 2] = [
            ("deepseek-flash", OnboardingModel::DeepSeekFlash),
            ("deepseek-v4-pro", OnboardingModel::DeepSeekPro),
        ];
        assert_eq!(OnboardingModel::ALL.len(), 2);
        for (index, (wire, model)) in table.iter().enumerate() {
            assert_eq!(OnboardingModel::ALL[index], *model);
            assert_eq!(model.wire(), *wire);
            assert_eq!(
                serde_json::to_value(model).unwrap(),
                serde_json::Value::String((*wire).to_owned())
            );
            assert_eq!(OnboardingModel::from_wire(wire), Some(*model));
        }
        // The default is `ProviderKind.DEEPSEEK.defaultModel` / DEEPSEEK_FLASH.
        assert_eq!(
            OnboardingModel::default().wire(),
            "deepseek-flash",
            "default model must stay ProviderKind.DEEPSEEK.defaultModel"
        );
        for bad in [
            "",
            " ",
            "deepseek",
            "deepseek-v4-flash",
            "deepseek-v4-pro ",
            "DEEPSEEK-FLASH",
            "gpt-4",
        ] {
            assert_eq!(OnboardingModel::from_wire(bad), None, "from_wire({bad:?})");
        }
    }

    #[test]
    fn theme_ids_are_the_kotlin_accent_color_names() {
        // AccentColor.entries on the Kotlin side, in declaration order.
        let expected = ["BLUE", "GREEN", "RED", "PINK", "PURPLE", "BROWN", "GRAY"];
        assert_eq!(OnboardingTheme::ALL.len(), 7);
        assert_eq!(OnboardingTheme::ALL.map(|theme| theme.wire()), expected);
        for (wire, theme) in expected.iter().zip(OnboardingTheme::ALL) {
            assert_eq!(
                serde_json::to_value(theme).unwrap(),
                serde_json::Value::String((*wire).to_owned())
            );
            assert_eq!(OnboardingTheme::from_wire(wire), Some(theme));
        }
        // The old `mutableStateOf(AccentColor.BLUE)` default.
        assert_eq!(OnboardingTheme::default().wire(), "BLUE");
        for bad in ["", "blue", "Blue", "BLUE ", "ORANGE", "DEFAULT"] {
            assert_eq!(OnboardingTheme::from_wire(bad), None, "from_wire({bad:?})");
        }
    }

    #[test]
    fn import_mode_ids_are_the_kotlin_import_mode_names() {
        // ImportMode.entries on the Kotlin side, in declaration order.
        let expected = ["MERGE", "REPLACE_SAME", "RENAME", "SYNC_APPLY"];
        assert_eq!(OnboardingImportMode::ALL.len(), 4);
        assert_eq!(OnboardingImportMode::ALL.map(|mode| mode.wire()), expected);
        for (wire, mode) in expected.iter().zip(OnboardingImportMode::ALL) {
            assert_eq!(
                serde_json::to_value(mode).unwrap(),
                serde_json::Value::String((*wire).to_owned())
            );
            assert_eq!(OnboardingImportMode::from_wire(wire), Some(mode));
        }
        // The old `mutableStateOf(ImportMode.MERGE)` default.
        assert_eq!(OnboardingImportMode::default().wire(), "MERGE");
        for bad in [
            "",
            "merge",
            "Merge",
            "MERGE ",
            "REPLACE",
            "replace_same",
            "OVERWRITE",
        ] {
            assert_eq!(
                OnboardingImportMode::from_wire(bad),
                None,
                "from_wire({bad:?})"
            );
        }
    }

    #[test]
    fn thinking_display_ids_match_kotlin_serialization() {
        // Kotlin: `apiProfileJson.encodeToString(ThinkingDisplaySettings())`
        // (encodeDefaults = true) is exactly this JSON.
        assert_eq!(
            serde_json::to_string(&ThinkingDisplayState::default()).unwrap(),
            r#"{"expand":false,"during":"FULL","after":"EXPAND"}"#
        );
        assert_eq!(
            serde_json::to_string(&ThinkingDisplayState {
                expand: true,
                during: ThinkingDuring::Partial,
                after: ThinkingAfter::Collapse,
            })
            .unwrap(),
            r#"{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}"#
        );
        // Enum names equal Kotlin ThinkingDuring.name / ThinkingAfter.name.
        assert_eq!(
            [ThinkingDuring::Full, ThinkingDuring::Partial].map(|value| value.wire()),
            ["FULL", "PARTIAL"]
        );
        assert_eq!(
            [ThinkingAfter::Expand, ThinkingAfter::Collapse].map(|value| value.wire()),
            ["EXPAND", "COLLAPSE"]
        );
        for during in [ThinkingDuring::Full, ThinkingDuring::Partial] {
            for after in [ThinkingAfter::Expand, ThinkingAfter::Collapse] {
                let value = ThinkingDisplayState {
                    expand: true,
                    during,
                    after,
                };
                assert_eq!(
                    serde_json::to_value(value).unwrap(),
                    serde_json::json!({
                        "expand": true,
                        "during": during.wire(),
                        "after": after.wire(),
                    })
                );
                assert_eq!(
                    serde_json::from_value::<ThinkingDisplayState>(
                        serde_json::to_value(value).unwrap()
                    )
                    .unwrap(),
                    value
                );
            }
        }
        // The default is `ThinkingDisplaySettings()` (expand off, FULL, EXPAND),
        // not the legacy `autoCollapseThinking = true` migration.
        assert_eq!(ThinkingDisplayState::DEFAULT.expand, false);
        assert_eq!(ThinkingDisplayState::DEFAULT.during, ThinkingDuring::Full);
        assert_eq!(ThinkingDisplayState::DEFAULT.after, ThinkingAfter::Expand);
    }

    #[test]
    fn event_json_shapes_are_locked() {
        let cases: &[(OnboardingEvent, &str)] = &[
            (OnboardingEvent::Next, r#"{"type":"next"}"#),
            (OnboardingEvent::Previous, r#"{"type":"previous"}"#),
            (OnboardingEvent::SkipKey, r#"{"type":"skipKey"}"#),
            (
                OnboardingEvent::SetApiKey {
                    value: "sk- test ".into(),
                },
                r#"{"type":"setApiKey","value":"sk- test "}"#,
            ),
            (
                OnboardingEvent::SetModel {
                    id: "deepseek-v4-pro".into(),
                },
                r#"{"type":"setModel","id":"deepseek-v4-pro"}"#,
            ),
            (
                OnboardingEvent::SetTheme { id: "GREEN".into() },
                r#"{"type":"setTheme","id":"GREEN"}"#,
            ),
            (
                OnboardingEvent::SetImported { value: true },
                r#"{"type":"setImported","value":true}"#,
            ),
            (
                OnboardingEvent::SetShowImportModes { value: true },
                r#"{"type":"setShowImportModes","value":true}"#,
            ),
            (
                OnboardingEvent::SetImportMode {
                    id: "RENAME".into(),
                },
                r#"{"type":"setImportMode","id":"RENAME"}"#,
            ),
            (
                OnboardingEvent::SetCrossChatMemory { value: true },
                r#"{"type":"setCrossChatMemory","value":true}"#,
            ),
            (
                OnboardingEvent::SetThinkingDisplay {
                    value: ThinkingDisplayState {
                        expand: true,
                        during: ThinkingDuring::Partial,
                        after: ThinkingAfter::Collapse,
                    },
                },
                r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
            ),
        ];
        for (expected_event, json) in cases {
            assert_eq!(serde_json::to_string(expected_event).unwrap(), *json);
            assert_eq!(event(json), *expected_event);
        }
        // Unknown extra event fields are ignored by serde, like the other
        // chat-ui wire events; they never change the transition.
        assert_eq!(
            event(r#"{"type":"next","future":true}"#),
            OnboardingEvent::Next
        );
        assert_eq!(
            event(r#"{"type":"setModel","id":"deepseek-v4-pro","future":1}"#),
            OnboardingEvent::SetModel {
                id: "deepseek-v4-pro".into()
            }
        );
        assert_eq!(
            event(
                r#"{"type":"setThinkingDisplay","value":{"expand":false,"during":"PARTIAL","after":"EXPAND"},"future":[1,2]}"#
            ),
            OnboardingEvent::SetThinkingDisplay {
                value: ThinkingDisplayState {
                    expand: false,
                    during: ThinkingDuring::Partial,
                    after: ThinkingAfter::Expand,
                },
            }
        );
    }

    #[test]
    fn event_json_rejects_unknown_types_and_wrong_shapes() {
        let base = state(
            r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"PURPLE","imported":true,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
        );
        let expected = base.clone();
        for bad in [
            "",
            "not json",
            "{",
            "[]",
            "null",
            "0",
            r#""next""#,
            "{}",
            r#"{"type":"jump"}"#,
            r#"{"type":"NEXT"}"#,
            r#"{"type":"next","value":1} trailing"#,
            r#"{"type":"next_step"}"#,
            r#"{"type":"setApiKey"}"#,
            r#"{"type":"setApiKey","value":null}"#,
            r#"{"type":"setApiKey","value":1}"#,
            r#"{"type":"setModel"}"#,
            r#"{"type":"setModel","id":null}"#,
            r#"{"type":"setModel","id":1}"#,
            r#"{"type":"setTheme"}"#,
            r#"{"type":"setTheme","id":null}"#,
            r#"{"type":"setTheme","id":[]}"#,
            r#"{"type":"setImported"}"#,
            r#"{"type":"setImported","value":null}"#,
            r#"{"type":"setImported","value":1}"#,
            r#"{"type":"setImported","value":"true"}"#,
            r#"{"type":"setShowImportModes"}"#,
            r#"{"type":"setShowImportModes","value":1}"#,
            r#"{"type":"setImportMode"}"#,
            r#"{"type":"setImportMode","id":null}"#,
            r#"{"type":"setCrossChatMemory"}"#,
            r#"{"type":"setCrossChatMemory","value":null}"#,
            r#"{"type":"setCrossChatMemory","value":"true"}"#,
            r#"{"type":"setThinkingDisplay"}"#,
            r#"{"type":"setThinkingDisplay","value":null}"#,
            r#"{"type":"setThinkingDisplay","value":[]}"#,
            r#"{"type":"setThinkingDisplay","value":"FULL"}"#,
            r#"{"type":"setThinkingDisplay","value":{}}"#,
            r#"{"type":"setThinkingDisplay","value":{"expand":true}}"#,
            r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"FULL"}}"#,
            r#"{"type":"setThinkingDisplay","value":{"during":"FULL","after":"EXPAND"}}"#,
            r#"{"type":"setThinkingDisplay","value":{"expand":"true","during":"FULL","after":"EXPAND"}}"#,
            r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"BOGUS","after":"EXPAND"}}"#,
            r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"FULL","after":"HIDDEN"}}"#,
            r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"full","after":"EXPAND"}}"#,
            r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"FULL","after":"EXPAND"},"extra":1,"value2":2} trailing"#,
        ] {
            assert!(
                base.apply_json(bad).is_err(),
                "bad event must be rejected: {bad}"
            );
            assert_eq!(base, expected, "rejected event mutated state: {bad}");
        }
    }

    // ── Navigation ───────────────────────────────────────────────────────────

    #[test]
    fn next_walks_the_happy_path_with_a_key() {
        let mut cursor = OnboardingState::default();
        cursor = on(&cursor, r#"{"type":"next"}"#);
        assert_eq!(cursor.step, OnboardingStep::Key);
        cursor = on(&cursor, r#"{"type":"setApiKey","value":"sk-test"}"#);
        cursor = on(&cursor, r#"{"type":"next"}"#);
        assert_eq!(cursor.step, OnboardingStep::Model);
        cursor = on(&cursor, r#"{"type":"next"}"#);
        assert_eq!(cursor.step, OnboardingStep::Backup);
        cursor = on(&cursor, r#"{"type":"next"}"#);
        assert_eq!(cursor.step, OnboardingStep::Theme);
        cursor = on(&cursor, r#"{"type":"next"}"#);
        assert_eq!(cursor.step, OnboardingStep::Features);
    }

    #[test]
    fn next_from_key_without_a_key_skips_model_to_backup() {
        for blank in ["", " ", "   ", "\t\n"] {
            let key = state(&serde_json::json!({"step": "key", "apiKey": blank}).to_string());
            let next = apply(&key, &event(r#"{"type":"next"}"#));
            assert_eq!(next.step, OnboardingStep::Backup, "blank key {blank:?}");
            assert_eq!(next.api_key, blank);
        }
        // Even one visible character counts, matching Kotlin's isNotBlank().
        let keyed = state(r#"{"step":"key","apiKey":" x "}"#);
        assert_eq!(on(&keyed, r#"{"type":"next"}"#).step, OnboardingStep::Model);
    }

    #[test]
    fn next_stays_on_features() {
        let features = state(
            r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"GREEN","imported":true,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
        );
        let next = apply(&features, &event(r#"{"type":"next"}"#));
        assert_eq!(next, features);
        assert_eq!(next.apply(&event(r#"{"type":"next"}"#)), features);
        assert_eq!(next.step, OnboardingStep::Features);
    }

    #[test]
    fn previous_reverses_the_happy_path() {
        let keyed = state(
            r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"GREEN","imported":true,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
        );
        let mut cursor = keyed.clone();
        for expected in [
            OnboardingStep::Theme,
            OnboardingStep::Backup,
            OnboardingStep::Model,
            OnboardingStep::Key,
            OnboardingStep::Welcome,
            OnboardingStep::Welcome,
        ] {
            cursor = apply(&cursor, &event(r#"{"type":"previous"}"#));
            assert_eq!(cursor.step, expected, "previous walk");
            // previous() only changed the step; nothing was cleared or reset.
            assert_eq!(cursor.api_key, "sk-test");
            assert_eq!(cursor.selected_model_id, OnboardingModel::DeepSeekPro);
            assert_eq!(cursor.selected_theme_id, OnboardingTheme::Green);
            assert!(cursor.imported);
            assert_eq!(cursor.selected_import_mode_id, OnboardingImportMode::Rename);
            assert!(cursor.cross_chat_memory);
            assert_eq!(cursor.thinking_display.expand, true);
        }
        // The last back press left the whole state at its original values
        // except for the step.
        let mut expected = keyed;
        expected.step = OnboardingStep::Welcome;
        assert_eq!(cursor, expected);
    }

    #[test]
    fn previous_from_backup_depends_on_whether_a_key_is_present() {
        let keyed = state(r#"{"step":"backup","apiKey":"sk-test"}"#);
        assert_eq!(
            apply(&keyed, &event(r#"{"type":"previous"}"#)).step,
            OnboardingStep::Model
        );
        for blank in ["", " ", "   ", "\t\n"] {
            let key = state(&serde_json::json!({"step": "backup", "apiKey": blank}).to_string());
            let previous = apply(&key, &event(r#"{"type":"previous"}"#));
            assert_eq!(previous.step, OnboardingStep::Key, "blank key {blank:?}");
            assert_eq!(previous.api_key, blank);
            // BACKUP without a key is a legal skip-key state.
            assert!(key.invariants_hold());
        }
        // And next from BACKUP always goes to THEME, key or not.
        assert_eq!(
            apply(&keyed, &event(r#"{"type":"next"}"#)).step,
            OnboardingStep::Theme
        );
        assert_eq!(
            apply(
                &state(r#"{"step":"backup","apiKey":""}"#),
                &event(r#"{"type":"next"}"#)
            )
            .step,
            OnboardingStep::Theme
        );
    }

    #[test]
    fn skip_key_clears_key_and_enters_backup_only_from_key() {
        let typed = state(
            r#"{"step":"key","apiKey":"sk-remove","selectedThemeId":"GREEN","crossChatMemory":true}"#,
        );
        let skipped = apply(&typed, &event(r#"{"type":"skipKey"}"#));
        assert_eq!(
            skipped,
            state(
                r#"{"step":"backup","apiKey":"","selectedThemeId":"GREEN","crossChatMemory":true}"#
            )
        );
        assert_eq!(skipped.step, OnboardingStep::Backup);
        assert_eq!(skipped.api_key, "");
        assert!(skipped.invariants_hold());
        // Back from the skipped key page lands on KEY with the key still empty.
        let back = apply(&skipped, &event(r#"{"type":"previous"}"#));
        assert_eq!(back.step, OnboardingStep::Key);
        assert_eq!(back.api_key, "");

        // With no key typed the link is still a plain KEY -> BACKUP jump.
        let empty = state(r#"{"step":"key","apiKey":"  "}"#);
        let skipped = apply(&empty, &event(r#"{"type":"skipKey"}"#));
        assert_eq!(skipped, state(r#"{"step":"backup","apiKey":""}"#));

        // The "Later" link only exists on KEY. From elsewhere the event is a
        // true no-op: neither the step nor the key changes.
        for base in [
            state(r#"{"step":"welcome","apiKey":"sk-keep"}"#),
            state(r#"{"step":"model","apiKey":"sk-keep"}"#),
            state(r#"{"step":"backup","apiKey":"sk-keep"}"#),
            state(r#"{"step":"theme","apiKey":"sk-keep"}"#),
            state(r#"{"step":"features","apiKey":"sk-keep"}"#),
        ] {
            let next = apply(&base, &event(r#"{"type":"skipKey"}"#));
            assert_eq!(next, base, "skipKey must be ignored from {:?}", base.step);
            assert_eq!(next.api_key, "sk-keep");
        }
    }

    #[test]
    fn navigation_does_not_mutate_the_receiver() {
        let base = state(r#"{"step":"key","apiKey":"sk-test","selectedThemeId":"RED"}"#);
        let snapshot = base.clone();
        for json in [
            r#"{"type":"next"}"#,
            r#"{"type":"previous"}"#,
            r#"{"type":"skipKey"}"#,
        ] {
            let _ = on(&base, json);
            assert_eq!(base, snapshot);
        }
        let _ = on(&base, r#"{"type":"setTheme","id":"GRAY"}"#);
        assert_eq!(base.selected_theme_id, OnboardingTheme::Red);
    }

    // ── Setters ──────────────────────────────────────────────────────────────

    #[test]
    fn set_api_key_is_stored_verbatim() {
        let mut cursor = OnboardingState::default();
        cursor = apply(
            &cursor,
            &OnboardingEvent::SetApiKey {
                value: "  sk-partial  ".into(),
            },
        );
        assert_eq!(cursor.api_key, "  sk-partial  ");
        assert_eq!(cursor.step, OnboardingStep::Welcome);
        cursor = on(&cursor, r#"{"type":"next"}"#);
        assert_eq!(cursor.step, OnboardingStep::Key);
        // A non-blank key (even with surrounding whitespace) advances to MODEL;
        // Rust never trims or rewrites it, and verifyKey() keeps validating the
        // format on the Kotlin side.
        cursor = on(&cursor, r#"{"type":"next"}"#);
        assert_eq!(cursor.step, OnboardingStep::Model);
        assert_eq!(cursor.api_key, "  sk-partial  ");

        // Arbitrary partial input is accepted while typing, e.g. "not-a-key".
        let raw = apply(
            &OnboardingState::default(),
            &OnboardingEvent::SetApiKey {
                value: "not-a-key".into(),
            },
        );
        assert_eq!(raw.api_key, "not-a-key");
        assert!(raw.invariants_hold());
    }

    #[test]
    fn set_api_key_clearing_on_model_falls_back_to_key() {
        let model = state(r#"{"step":"model","apiKey":"sk-test","selectedThemeId":"GREEN"}"#);
        for blank in ["", " ", "   ", "\t\n"] {
            let next = apply(
                &model,
                &OnboardingEvent::SetApiKey {
                    value: blank.into(),
                },
            );
            assert_eq!(next.step, OnboardingStep::Key, "blank {blank:?}");
            // The raw text is still kept exactly; only the step is repaired.
            assert_eq!(next.api_key, blank);
            assert_eq!(next.selected_theme_id, OnboardingTheme::Green);
            assert!(next.invariants_hold());
            // From KEY the wizard now follows the skip-key branch.
            let previous = apply(&next, &event(r#"{"type":"previous"}"#));
            assert_eq!(previous.step, OnboardingStep::Welcome);
            let forward = apply(&next, &event(r#"{"type":"next"}"#));
            assert_eq!(forward.step, OnboardingStep::Backup);
        }
        // A non-blank replacement keeps MODEL.
        let replaced = apply(
            &model,
            &OnboardingEvent::SetApiKey {
                value: "sk-again".into(),
            },
        );
        assert_eq!(replaced.step, OnboardingStep::Model);
        assert_eq!(replaced.api_key, "sk-again");
        assert!(replaced.invariants_hold());
    }

    #[test]
    fn set_model_accepts_both_wizard_models_and_ignores_unknown() {
        let base =
            state(r#"{"step":"model","apiKey":"sk-test","selectedModelId":"deepseek-flash"}"#);
        assert_eq!(base.selected_model_id, OnboardingModel::DeepSeekFlash);
        let pro = apply(
            &base,
            &OnboardingEvent::SetModel {
                id: "deepseek-v4-pro".into(),
            },
        );
        assert_eq!(pro.selected_model_id, OnboardingModel::DeepSeekPro);
        assert!(pro
            .to_json()
            .unwrap()
            .contains(r#""selectedModelId":"deepseek-v4-pro""#));
        // Same through the wire event and back to Flash.
        let pro_wire = on(&base, r#"{"type":"setModel","id":"deepseek-v4-pro"}"#);
        assert_eq!(pro_wire, pro);
        let flash = on(&pro, r#"{"type":"setModel","id":"deepseek-flash"}"#);
        assert_eq!(flash.selected_model_id, OnboardingModel::DeepSeekFlash);
        // Unknown ids are ignored; the previous selection (and everything else)
        // is returned unchanged.
        for bad in [
            "",
            " ",
            "gpt-4",
            "deepseek",
            "deepseek-v4-flash",
            "deepseek-v4-pro ",
            " deepseek-v4-pro",
            "DEEPSEEK-V4-PRO",
            "DeepSeekPro",
        ] {
            let next = apply(&pro, &OnboardingEvent::SetModel { id: bad.into() });
            assert_eq!(next, pro, "invalid model id {bad:?}");
        }
        // The receiver was never mutated.
        assert_eq!(base.selected_model_id, OnboardingModel::DeepSeekFlash);
    }

    #[test]
    fn set_theme_accepts_every_accent_color_and_ignores_unknown() {
        let base = state(
            r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"BLUE","selectedImportModeId":"RENAME"}"#,
        );
        for theme in OnboardingTheme::ALL {
            let next = apply(
                &base,
                &OnboardingEvent::SetTheme {
                    id: theme.wire().into(),
                },
            );
            assert_eq!(next.selected_theme_id, theme);
            assert_eq!(
                next.selected_theme_id.wire(),
                theme.wire(),
                "theme {:?}",
                theme
            );
            assert_eq!(
                state(&next.to_json().unwrap()).selected_theme_id,
                theme,
                "round trip of {:?}",
                theme
            );
            // Choosing a theme touches nothing else.
            assert_eq!(next.step, OnboardingStep::Features);
            assert_eq!(next.selected_model_id, OnboardingModel::DeepSeekPro);
            assert_eq!(next.selected_import_mode_id, OnboardingImportMode::Rename);
        }
        let base_again = base.clone();
        for bad in ["", "blue", "Blue", "BLUE ", " ORANGE", "ORANGE", "DEFAULT"] {
            let next = apply(&base, &OnboardingEvent::SetTheme { id: bad.into() });
            assert_eq!(next, base, "invalid theme id {bad:?}");
        }
        assert_eq!(base, base_again);
    }

    #[test]
    fn set_import_mode_accepts_every_import_mode_and_ignores_unknown() {
        let base = state(
            r#"{"step":"backup","apiKey":"sk-test","imported":true,"showImportModes":true,"selectedImportModeId":"MERGE"}"#,
        );
        for mode in OnboardingImportMode::ALL {
            let next = apply(
                &base,
                &OnboardingEvent::SetImportMode {
                    id: mode.wire().into(),
                },
            );
            assert_eq!(next.selected_import_mode_id, mode);
            assert_eq!(
                state(&next.to_json().unwrap()).selected_import_mode_id,
                mode
            );
            // Picking a mode never closes the dialog or resets `imported`.
            assert!(next.show_import_modes);
            assert!(next.imported);
            assert_eq!(next.step, OnboardingStep::Backup);
        }
        let base_again = base.clone();
        for bad in [
            "",
            "merge",
            "Merge",
            "MERGE ",
            "REPLACE",
            "replace_same",
            "SYNC",
            "SYNC_APPLY ",
            "OVERWRITE",
        ] {
            let next = apply(&base, &OnboardingEvent::SetImportMode { id: bad.into() });
            assert_eq!(next, base, "invalid import mode id {bad:?}");
        }
        assert_eq!(base, base_again);
    }

    #[test]
    fn set_imported_and_show_import_modes_track_the_backup_flow() {
        // BackupPage: staging a picked file opens the mode dialog; confirming
        // closes it and starts the import; success sets `imported = true`.
        let mut cursor = state(r#"{"step":"backup","apiKey":"sk-test"}"#);
        cursor = on(&cursor, r#"{"type":"setShowImportModes","value":true}"#);
        assert!(cursor.show_import_modes);
        cursor = on(&cursor, r#"{"type":"setImportMode","id":"RENAME"}"#);
        cursor = on(&cursor, r#"{"type":"setImported","value":true}"#);
        assert!(cursor.imported);
        assert!(cursor.show_import_modes);
        assert_eq!(cursor.selected_import_mode_id, OnboardingImportMode::Rename);

        // Leaving BACKUP (even through next/previous) closes the dialog and
        // keeps `imported`.
        let theme = on(&cursor, r#"{"type":"next"}"#);
        assert_eq!(theme.step, OnboardingStep::Theme);
        assert!(!theme.show_import_modes);
        assert!(theme.imported);
        let backup = on(&theme, r#"{"type":"previous"}"#);
        assert_eq!(backup.step, OnboardingStep::Backup);
        assert!(!backup.show_import_modes);
        assert!(backup.imported);

        // Cancelling the dialog only closes it: `imported` stays true and the
        // last chosen mode is remembered for the next attempt.
        let reopened = on(&backup, r#"{"type":"setShowImportModes","value":true}"#);
        assert!(reopened.show_import_modes);
        let cancelled = on(&reopened, r#"{"type":"setShowImportModes","value":false}"#);
        assert!(!cancelled.show_import_modes);
        assert!(cancelled.imported);
        assert_eq!(
            cancelled.selected_import_mode_id,
            OnboardingImportMode::Rename
        );
        // `setImported(false)` is allowed (the old `imported` var was a plain
        // bool; a failed re-import never sets it, but a test/reset may).
        assert!(!on(&cancelled, r#"{"type":"setImported","value":false}"#).imported);
        assert!(cancelled.imported);
    }

    #[test]
    fn show_import_modes_only_sticks_on_backup() {
        for step in OnboardingStep::ALL {
            let mut base = OnboardingState::default();
            base.step = step;
            if step == OnboardingStep::Model {
                base.api_key = "sk-test".into();
            }
            assert!(base.invariants_hold(), "base for {step:?}");
            let next = apply(
                &base,
                &event(r#"{"type":"setShowImportModes","value":true}"#),
            );
            assert_eq!(next.step, step, "step must not change from {step:?}");
            assert_eq!(
                next.show_import_modes,
                step == OnboardingStep::Backup,
                "dialog visibility from {step:?}"
            );
            assert!(next.invariants_hold());
        }
        // On BACKUP it is a normal boolean both ways.
        let backup = state(r#"{"step":"backup","apiKey":"sk-test"}"#);
        let opened = apply(
            &backup,
            &event(r#"{"type":"setShowImportModes","value":true}"#),
        );
        assert!(opened.show_import_modes);
        let closed = apply(
            &opened,
            &event(r#"{"type":"setShowImportModes","value":false}"#),
        );
        assert!(!closed.show_import_modes);
    }

    #[test]
    fn set_cross_chat_memory_round_trips() {
        let base = state(r#"{"step":"features","apiKey":"sk-test"}"#);
        assert!(!base.cross_chat_memory);
        let enabled = on(&base, r#"{"type":"setCrossChatMemory","value":true}"#);
        assert!(enabled.cross_chat_memory);
        assert_eq!(
            enabled
                .to_json()
                .unwrap()
                .contains(r#""crossChatMemory":true"#),
            true
        );
        assert_eq!(state(&enabled.to_json().unwrap()), enabled);
        // Sticky across navigation; only toggling it off clears it.
        let theme = on(&enabled, r#"{"type":"previous"}"#);
        assert_eq!(theme.step, OnboardingStep::Theme);
        assert!(theme.cross_chat_memory);
        let features = on(&theme, r#"{"type":"next"}"#);
        assert!(features.cross_chat_memory);
        let disabled = on(&features, r#"{"type":"setCrossChatMemory","value":false}"#);
        assert!(!disabled.cross_chat_memory);
        assert_eq!(disabled, base);
    }

    #[test]
    fn set_thinking_display_round_trips_every_policy() {
        let base = state(r#"{"step":"features","apiKey":"sk-test"}"#);
        assert_eq!(base.thinking_display, ThinkingDisplayState::DEFAULT);
        for expand in [false, true] {
            for during in [ThinkingDuring::Full, ThinkingDuring::Partial] {
                for after in [ThinkingAfter::Expand, ThinkingAfter::Collapse] {
                    let value = ThinkingDisplayState {
                        expand,
                        during,
                        after,
                    };
                    let event = OnboardingEvent::SetThinkingDisplay { value };
                    let next = apply(&base, &event);
                    assert_eq!(next.thinking_display, value, "set {value:?}");
                    assert_eq!(
                        state(&next.to_json().unwrap()).thinking_display,
                        value,
                        "round trip {value:?}"
                    );
                    // Setting the same policy again is a no-op.
                    assert_eq!(apply(&next, &event), next);
                    // Only the policy changed.
                    assert_eq!(next.step, OnboardingStep::Features);
                    assert_eq!(next.api_key, "sk-test");
                    // The wire enum names are Kotlin's enum names.
                    let json = next.to_json().unwrap();
                    assert!(json.contains(&format!(
                        r#""thinkingDisplay":{{"expand":{expand},"during":"{}","after":"{}"}}"#,
                        during.wire(),
                        after.wire()
                    )));
                }
            }
        }
        // Raw wire event matches the typed event.
        let via_json = on(
            &base,
            r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
        );
        assert_eq!(
            via_json.thinking_display,
            ThinkingDisplayState {
                expand: true,
                during: ThinkingDuring::Partial,
                after: ThinkingAfter::Collapse,
            }
        );
    }

    #[test]
    fn turning_expand_off_keeps_hidden_thinking_choices() {
        // ThinkingDisplayControls does `thinking.copy(expand = false)` and
        // `copy(expand = true)`: the hidden during/after choices must survive a
        // full off/on cycle, because finish() writes the whole value.
        let custom = state(
            r#"{"step":"features","apiKey":"sk-test","thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
        );
        let off = on(
            &custom,
            r#"{"type":"setThinkingDisplay","value":{"expand":false,"during":"PARTIAL","after":"COLLAPSE"}}"#,
        );
        assert!(!off.thinking_display.expand);
        assert_eq!(off.thinking_display.during, ThinkingDuring::Partial);
        assert_eq!(off.thinking_display.after, ThinkingAfter::Collapse);
        let on_again = on(
            &off,
            r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
        );
        assert_eq!(on_again, custom);
    }

    #[test]
    fn invalid_set_ids_are_ignored_but_accepted() {
        // Unknown string ids in otherwise well-formed set events are a no-op,
        // not a rejected event: the JNI dispatcher returns the unchanged
        // snapshot instead of null.
        let base = state(
            r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"PURPLE","selectedImportModeId":"RENAME","crossChatMemory":true}"#,
        );
        for bad in [
            r#"{"type":"setModel","id":"gpt-4"}"#,
            r#"{"type":"setModel","id":""}"#,
            r#"{"type":"setTheme","id":"ORANGE"}"#,
            r#"{"type":"setTheme","id":"blue"}"#,
            r#"{"type":"setImportMode","id":"OVERWRITE"}"#,
            r#"{"type":"setImportMode","id":"rename"}"#,
        ] {
            let next = base
                .apply_json(bad)
                .unwrap_or_else(|error| panic!("no-op event must be accepted: {bad}: {error}"));
            assert_eq!(next, base, "no-op event {bad}");
        }
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    #[test]
    fn restore_round_trips_saved_snapshots() {
        let samples = [
            OnboardingState::default(),
            state(r#"{"step":"key","apiKey":"sk-test"}"#),
            state(
                r#"{"step":"model","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"PURPLE","imported":true,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
            ),
            state(
                r#"{"step":"backup","apiKey":"sk-test","imported":true,"showImportModes":true,"selectedImportModeId":"REPLACE_SAME"}"#,
            ),
            state(
                r#"{"step":"backup","apiKey":"","imported":false,"showImportModes":true,"selectedImportModeId":"SYNC_APPLY"}"#,
            ),
            state(
                r#"{"step":"theme","apiKey":"sk-test","selectedThemeId":"GRAY","crossChatMemory":true,"thinkingDisplay":{"expand":false,"during":"PARTIAL","after":"COLLAPSE"}}"#,
            ),
            state(
                r#"{"step":"features","apiKey":" sk-test ","selectedModelId":"deepseek-v4-pro","selectedThemeId":"GREEN","imported":true,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"FULL","after":"EXPAND"}}"#,
            ),
        ];
        for sample in samples {
            let json = sample.to_json().unwrap();
            let restored = state(&json);
            assert_eq!(restored, sample, "round trip of {json}");
            assert!(restored.invariants_hold());
            assert_eq!(restored.to_json().unwrap(), json);
        }
        assert_eq!(state(DEFAULT_JSON), OnboardingState::default());
    }

    #[test]
    fn restore_treats_blank_strings_as_default() {
        for blank in ["", "   ", "\n\t  \r\n"] {
            assert_eq!(
                OnboardingState::restore(blank).unwrap(),
                OnboardingState::default(),
                "blank restore {blank:?}"
            );
        }
    }

    #[test]
    fn restore_rejects_malformed_or_wrong_shaped_json() {
        for bad in [
            "not json",
            "{",
            "null",
            "[]",
            r#"["welcome","", "deepseek-flash", "BLUE", false, false, "MERGE", false, {"expand":false,"during":"FULL","after":"EXPAND"}]"#,
            r#""welcome""#,
            "0",
            "true",
            r#"{"step":"welcome"} trailing"#,
            r#"{"step":null}"#,
            r#"{"step":1}"#,
            r#"{"step":["welcome"]}"#,
            r#"{"step":{}}"#,
            r#"{"apiKey":null}"#,
            r#"{"apiKey":1}"#,
            r#"{"apiKey":[]}"#,
            r#"{"selectedModelId":null}"#,
            r#"{"selectedModelId":1}"#,
            r#"{"selectedModelId":true}"#,
            r#"{"selectedThemeId":null}"#,
            r#"{"selectedThemeId":1}"#,
            r#"{"selectedThemeId":{}}"#,
            r#"{"imported":null}"#,
            r#"{"imported":"true"}"#,
            r#"{"imported":1}"#,
            r#"{"showImportModes":null}"#,
            r#"{"showImportModes":"true"}"#,
            r#"{"showImportModes":1}"#,
            r#"{"selectedImportModeId":null}"#,
            r#"{"selectedImportModeId":false}"#,
            r#"{"crossChatMemory":null}"#,
            r#"{"crossChatMemory":"false"}"#,
            r#"{"crossChatMemory":0}"#,
            r#"{"thinkingDisplay":null}"#,
            r#"{"thinkingDisplay":[]}"#,
            r#"{"thinkingDisplay":"FULL"}"#,
            r#"{"thinkingDisplay":1}"#,
            r#"{"thinkingDisplay":true}"#,
            r#"{"thinkingDisplay":{"expand":"no"}}"#,
            r#"{"thinkingDisplay":{"expand":1}}"#,
            r#"{"thinkingDisplay":{"during":true}}"#,
            r#"{"thinkingDisplay":{"after":[]}}"#,
            r#"{"thinkingDisplay":{"during":null}}"#,
        ] {
            assert!(
                OnboardingState::restore(bad).is_err(),
                "restore must reject {bad}"
            );
        }
    }

    #[test]
    fn restore_defaults_missing_fields_and_ignores_unknown_fields() {
        assert_eq!(state("{}"), OnboardingState::default());
        assert_eq!(
            state(r#"{"step":"theme"}"#),
            OnboardingState {
                step: OnboardingStep::Theme,
                ..OnboardingState::default()
            }
        );
        assert_eq!(
            state(r#"{"apiKey":"sk-x","futureField":{"nested":true},"later":[1,2]}"#),
            OnboardingState {
                api_key: "sk-x".into(),
                ..OnboardingState::default()
            }
        );
        let partial = state(
            r#"{"step":"backup","imported":true,"selectedModelId":"deepseek-v4-pro","selectedImportModeId":"SYNC_APPLY","crossChatMemory":true,"future":null}"#,
        );
        assert_eq!(partial.step, OnboardingStep::Backup);
        assert!(partial.imported);
        assert_eq!(partial.selected_model_id, OnboardingModel::DeepSeekPro);
        assert_eq!(
            partial.selected_import_mode_id,
            OnboardingImportMode::SyncApply
        );
        assert!(partial.cross_chat_memory);
        // Missing fields keep the legacy defaults.
        assert_eq!(partial.api_key, "");
        assert_eq!(partial.selected_theme_id, OnboardingTheme::Blue);
        assert!(!partial.show_import_modes);
        assert_eq!(partial.thinking_display, ThinkingDisplayState::DEFAULT);
        assert!(partial.invariants_hold());

        // Missing thinking-display subfields default individually; unknown
        // subfields inside the object are ignored too.
        assert_eq!(
            state(r#"{"thinkingDisplay":{"expand":true}}"#).thinking_display,
            ThinkingDisplayState {
                expand: true,
                during: ThinkingDuring::Full,
                after: ThinkingAfter::Expand,
            }
        );
        assert_eq!(
            state(r#"{"thinkingDisplay":{"during":"PARTIAL","future":1}}"#).thinking_display,
            ThinkingDisplayState {
                expand: false,
                during: ThinkingDuring::Partial,
                after: ThinkingAfter::Expand,
            }
        );
        assert_eq!(
            state(r#"{"thinkingDisplay":{}}"#).thinking_display,
            ThinkingDisplayState::DEFAULT
        );
    }

    #[test]
    fn restore_falls_back_to_defaults_for_unknown_ids() {
        // Each unknown id falls back to that field's own default; the other
        // (valid) fields are kept, including the raw key and switches.
        let restored = state(
            r#"{"step":"bogus","apiKey":" sk-test ","selectedModelId":"gpt-4","selectedThemeId":"ORANGE","imported":true,"showImportModes":false,"selectedImportModeId":"OVERWRITE","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"BOGUS","after":"SO_BOGUS"}}"#,
        );
        assert_eq!(restored.step, OnboardingStep::Welcome);
        assert_eq!(restored.api_key, " sk-test ");
        assert_eq!(restored.selected_model_id, OnboardingModel::DeepSeekFlash);
        assert_eq!(restored.selected_theme_id, OnboardingTheme::Blue);
        assert!(restored.imported);
        assert!(!restored.show_import_modes);
        assert_eq!(
            restored.selected_import_mode_id,
            OnboardingImportMode::Merge
        );
        assert!(restored.cross_chat_memory);
        // `expand` is a valid bool and stays; only the bad enum ids default.
        assert_eq!(
            restored.thinking_display,
            ThinkingDisplayState {
                expand: true,
                during: ThinkingDuring::Full,
                after: ThinkingAfter::Expand,
            }
        );
        assert!(restored.invariants_hold());
        // The repaired snapshot is stable on the next round trip.
        assert_eq!(state(&restored.to_json().unwrap()), restored);

        // Case/whitespace variants are unknown ids too and fall back to the
        // default for that field.
        assert_eq!(
            state(r#"{"selectedThemeId":"blue"}"#).selected_theme_id,
            OnboardingTheme::Blue
        );
        assert_eq!(
            state(r#"{"selectedThemeId":"GREEN "}"#).selected_theme_id,
            OnboardingTheme::Blue
        );
        assert_eq!(
            state(r#"{"selectedModelId":"DEEPSEEK-V4-PRO"}"#).selected_model_id,
            OnboardingModel::DeepSeekFlash
        );
        assert_eq!(
            state(r#"{"selectedImportModeId":"rename"}"#).selected_import_mode_id,
            OnboardingImportMode::Merge
        );

        // An unknown step that is not the default would still normalize to
        // WELCOME; a "model" step with no key is repaired to KEY (see below).
        assert_eq!(state(r#"{"step":"WELCOME"}"#).step, OnboardingStep::Welcome);
        assert_eq!(
            state(r#"{"step":"review","apiKey":"sk-test"}"#).step,
            OnboardingStep::Welcome
        );
    }

    #[test]
    fn restore_repairs_model_without_key_to_key() {
        for blank in ["", " ", "   ", "\t\n"] {
            let json = serde_json::json!({"step": "model", "apiKey": blank}).to_string();
            let restored = state(&json);
            assert_eq!(restored.step, OnboardingStep::Key, "blank {blank:?}");
            // The raw key text is kept exactly; only the step is repaired.
            assert_eq!(restored.api_key, blank);
            assert!(restored.invariants_hold());
            assert_eq!(state(&restored.to_json().unwrap()), restored);
        }
        // MODEL with a non-blank key (even surrounded by spaces) is valid and
        // keeps the key verbatim.
        let keyed = state(r#"{"step":"model","apiKey":" sk-test "}"#);
        assert_eq!(keyed.step, OnboardingStep::Model);
        assert_eq!(keyed.api_key, " sk-test ");
        assert!(keyed.invariants_hold());
        // `{"step":"model"}` with no apiKey field at all uses the default ""
        // and is therefore repaired to KEY.
        assert_eq!(state(r#"{"step":"model"}"#).step, OnboardingStep::Key);
    }

    #[test]
    fn restore_repairs_import_dialog_off_non_backup_steps() {
        for step in OnboardingStep::ALL {
            let mut sample = OnboardingState::default();
            sample.step = step;
            if step == OnboardingStep::Model {
                sample.api_key = "sk-test".into();
            }
            let json = serde_json::json!({
                "step": step.wire(),
                "apiKey": sample.api_key,
                "imported": true,
                "showImportModes": true,
            })
            .to_string();
            let restored = state(&json);
            assert_eq!(restored.step, step, "step {step:?}");
            assert_eq!(
                restored.show_import_modes,
                step == OnboardingStep::Backup,
                "dialog repair for {step:?}"
            );
            // `imported` is never touched by the dialog repair.
            assert!(restored.imported);
            assert!(restored.invariants_hold());
            assert_eq!(state(&restored.to_json().unwrap()), restored);
        }
    }

    #[test]
    fn restore_keeps_backup_theme_and_features_without_a_key() {
        // The "Later" link skips the key; BACKUP, THEME and FEATURES are legal
        // with an empty or whitespace-only key and must not be repaired.
        for step in [
            OnboardingStep::Backup,
            OnboardingStep::Theme,
            OnboardingStep::Features,
        ] {
            for blank in ["", "   "] {
                let sample = OnboardingState {
                    step,
                    api_key: blank.into(),
                    imported: true,
                    show_import_modes: step == OnboardingStep::Backup,
                    ..OnboardingState::default()
                };
                assert!(sample.invariants_hold());
                let restored = state(&sample.to_json().unwrap());
                assert_eq!(restored, sample, "{step:?} without key");
            }
        }
        // A key typed before going back to WELCOME is kept there too.
        let welcome = state(r#"{"step":"welcome","apiKey":"sk-kept"}"#);
        assert_eq!(welcome.step, OnboardingStep::Welcome);
        assert_eq!(welcome.api_key, "sk-kept");
        assert!(welcome.invariants_hold());
    }

    // ── Event sequences through apply_json ───────────────────────────────────

    #[test]
    fn apply_json_accepts_the_documented_wire_events() {
        let mut expected = OnboardingState::default();
        let steps: &[(&str, OnboardingEvent)] = &[
            (r#"{"type":"next"}"#, OnboardingEvent::Next),
            (
                r#"{"type":"setApiKey","value":"sk-test"}"#,
                OnboardingEvent::SetApiKey {
                    value: "sk-test".into(),
                },
            ),
            (r#"{"type":"next"}"#, OnboardingEvent::Next),
            (
                r#"{"type":"setModel","id":"deepseek-v4-pro"}"#,
                OnboardingEvent::SetModel {
                    id: "deepseek-v4-pro".into(),
                },
            ),
            (r#"{"type":"next"}"#, OnboardingEvent::Next),
            (
                r#"{"type":"setShowImportModes","value":true}"#,
                OnboardingEvent::SetShowImportModes { value: true },
            ),
            (
                r#"{"type":"setImportMode","id":"RENAME"}"#,
                OnboardingEvent::SetImportMode {
                    id: "RENAME".into(),
                },
            ),
            (
                r#"{"type":"setImported","value":true}"#,
                OnboardingEvent::SetImported { value: true },
            ),
            (r#"{"type":"next"}"#, OnboardingEvent::Next),
            (
                r#"{"type":"setTheme","id":"GREEN"}"#,
                OnboardingEvent::SetTheme { id: "GREEN".into() },
            ),
            (r#"{"type":"next"}"#, OnboardingEvent::Next),
            (
                r#"{"type":"setCrossChatMemory","value":true}"#,
                OnboardingEvent::SetCrossChatMemory { value: true },
            ),
            (
                r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
                OnboardingEvent::SetThinkingDisplay {
                    value: ThinkingDisplayState {
                        expand: true,
                        during: ThinkingDuring::Partial,
                        after: ThinkingAfter::Collapse,
                    },
                },
            ),
            (r#"{"type":"next"}"#, OnboardingEvent::Next),
            (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
            (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
            (
                r#"{"type":"setShowImportModes","value":false}"#,
                OnboardingEvent::SetShowImportModes { value: false },
            ),
            (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
            (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
            (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
            (r#"{"type":"skipKey"}"#, OnboardingEvent::SkipKey),
            (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
            (
                r#"{"type":"setApiKey","value":"sk-again"}"#,
                OnboardingEvent::SetApiKey {
                    value: "sk-again".into(),
                },
            ),
            (r#"{"type":"next"}"#, OnboardingEvent::Next),
            (r#"{"type":"next"}"#, OnboardingEvent::Next),
            (
                r#"{"type":"setTheme","id":"BLUE"}"#,
                OnboardingEvent::SetTheme { id: "BLUE".into() },
            ),
            (
                r#"{"type":"setCrossChatMemory","value":false}"#,
                OnboardingEvent::SetCrossChatMemory { value: false },
            ),
            (
                r#"{"type":"setThinkingDisplay","value":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
                OnboardingEvent::SetThinkingDisplay {
                    value: ThinkingDisplayState::DEFAULT,
                },
            ),
        ];
        for (json, event) in steps {
            let actual = expected
                .apply_json(json)
                .unwrap_or_else(|error| panic!("event {json}: {error}"));
            expected = expected.apply(event);
            assert!(expected.invariants_hold(), "after event {json}");
            assert_eq!(actual, expected, "event {json}");
        }
        // Final state after the sequence: back on MODEL with the new key,
        // default theme/features, and the Pro model and back-up choices kept.
        assert_eq!(expected.step, OnboardingStep::Model);
        assert_eq!(expected.api_key, "sk-again");
        assert_eq!(expected.selected_model_id, OnboardingModel::DeepSeekPro);
        assert_eq!(expected.selected_theme_id, OnboardingTheme::Blue);
        assert!(expected.imported);
        assert!(!expected.show_import_modes);
        assert_eq!(
            expected.selected_import_mode_id,
            OnboardingImportMode::Rename
        );
        assert!(!expected.cross_chat_memory);
        assert_eq!(expected.thinking_display, ThinkingDisplayState::DEFAULT);
    }
}
