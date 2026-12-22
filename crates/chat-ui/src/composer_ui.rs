//! Composer UI state machine: input-panel, expansion and image-mode state owned by Rust.
//!
//! `ChatScreen` used to keep five separate local values: `panel`
//! (`InputPanelState`), `composerExpanded`, `imageMode`, `imageAspectRatio` and
//! `pickedImageModel`. They are now one [`ComposerUiState`] snapshot owned by
//! this module. Compose reads the snapshot and forwards intents as
//! [`ComposerUiEvent`] values; `android-bridge` exposes the same state through
//! `NativeCore.composerUi*` and the Kotlin `ComposerUiController`.
//!
//! What deliberately stays in Kotlin (side effects and data, not UI state):
//! text-field content/selection, focus and keyboard dismissal, draft
//! persistence, pending attachments, editing targets, the reference picker, the
//! image option catalog and `InputPanelState.back` (still used by
//! `InputPanels.kt` for the GPT tool panel's own back row).
//!
//! Wire format is fixed and covered by tests:
//! - states use camelCase fields; `panel` is a snake_case string (`none`,
//!   `thinking`, `stats`, `settings`, `attach`, `image_models`,
//!   `image_ratios`);
//! - events are internally tagged with `type` and camelCase variant names, for
//!   example `{"type":"openPanel","panel":"thinking","gpt":true}` or
//!   `{"type":"switchConversation","key":"conv-1"}`.
//!
//! Invariants (enforced by `normalized`, checked after every event):
//! 1. The expanded composer and an open panel are mutually exclusive:
//!    `composerExpanded => panel == None`. Expanding closes the panel; opening
//!    a panel collapses the expanded composer.
//! 2. The image-only panels (`imageModels`, `imageRatios`) exist only in image
//!    mode. Opening one outside image mode, or leaving image mode while one is
//!    open, settles on `panel == None`.
//! 3. Optional string selections never store the empty string: `Some("")` is
//!    normalized to `None` (the image-ratio dropdown's "default" option is the
//!    empty string in the UI and used to be mapped back to `null` at the call
//!    site).
//!
//! The aspect ratio and picked model survive leaving image mode, matching the
//! old `rememberSaveable(composerKey)` values, and are cleared only when the
//! conversation changes. `OpenPanel` carries the `gpt` tool-panel style for
//! wire parity with the Compose call site, but only [`ComposerUiEvent::BackPanel`]
//! consumes it: the GPT "umbrella" panel routes back from a child tool page to
//! `attach`, every other style routes back to `none`.

use serde::{Deserialize, Serialize};

/// Which input panel is open. Wire names are snake_case strings.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum ComposerPanel {
    #[default]
    None,
    Thinking,
    Stats,
    Settings,
    Attach,
    ImageModels,
    ImageRatios,
}

impl ComposerPanel {
    /// `true` for the panels that only exist inside image mode.
    pub const fn is_image_only(self) -> bool {
        matches!(self, Self::ImageModels | Self::ImageRatios)
    }
}

/// Everything `ChatScreen` used to keep in local `remember`/`rememberSaveable`
/// state for the composer panels and image mode.
///
/// Missing JSON fields fall back to [`Default`], so older snapshots keep
/// restoring after new fields are added. `conversationKey` starts empty: the
/// first `SwitchConversation` event for a real conversation resets everything,
/// while a restored snapshot from the same conversation is kept as-is.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ComposerUiState {
    /// Conversation the snapshot belongs to (`ChatScreen.composerKey`).
    pub conversation_key: String,
    pub panel: ComposerPanel,
    pub composer_expanded: bool,
    pub image_mode: bool,
    /// Selected image aspect ratio (`None` = provider default).
    pub image_aspect_ratio: Option<String>,
    /// Selected image model id (`None` = first model in the catalog).
    pub picked_image_model: Option<String>,
}

impl Default for ComposerUiState {
    fn default() -> Self {
        Self {
            conversation_key: String::new(),
            panel: ComposerPanel::None,
            composer_expanded: false,
            image_mode: false,
            image_aspect_ratio: None,
            picked_image_model: None,
        }
    }
}

/// One composer intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ComposerUiEvent {
    /// The active conversation changed. A different key resets the whole
    /// composer (panel, expansion, image mode, aspect ratio, picked model) like
    /// the old `remember(composerKey)`/`rememberSaveable(composerKey)` values;
    /// the same key is a no-op so re-entering the screen keeps its snapshot.
    SwitchConversation { key: String },
    /// Open `panel`, or close it when it is already open (the Compose
    /// `openPanel` toggle). Always collapses the expanded composer. `gpt`
    /// mirrors the active tool-panel style; only `BackPanel` uses that style to
    /// decide where back goes, so the open result itself is independent of it.
    OpenPanel { panel: ComposerPanel, gpt: bool },
    /// Close whichever panel is open (`panel = None`); other state is untouched.
    ClosePanel,
    /// Back from the open panel. `thinking`/`stats`/`settings` go to `attach`
    /// in GPT tool style and to `none` otherwise; every other panel goes to
    /// `none`. Image mode and its selections are untouched.
    BackPanel { gpt: bool },
    /// Explicitly expand/collapse the composer. Expanding closes any panel.
    SetExpanded { value: bool },
    /// Flip the expanded composer. Like the Compose handler, it closes any
    /// panel first (a normalized state can only be expanded while no panel is
    /// open, so this flips to `true`).
    ToggleExpanded,
    /// Enter/leave image mode. Leaving closes an image-only panel; the chosen
    /// aspect ratio and model are kept for the next time image mode is entered.
    SetImageMode { value: bool },
    /// Select the image aspect ratio (`null` or an omitted `value` = default).
    /// Empty strings are normalized to `null`.
    SetImageAspectRatio { value: Option<String> },
    /// Select the image model id (`null` or an omitted `value` = first model).
    /// Empty strings are normalized to `null`.
    SetPickedImageModel { value: Option<String> },
}

impl ComposerUiState {
    /// Parses a saved snapshot and repairs it to satisfy the invariants.
    ///
    /// A blank string restores [`Default`]; malformed JSON or an unknown enum
    /// value is an `Err` so callers can decide how to recover (the JNI entry
    /// point starts from defaults). Unknown fields are ignored and missing
    /// fields take their default.
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        // A snapshot must be a JSON object. Parsing through `Map` first stops
        // serde's positional struct form from accepting `[]`/`[true, ...]` as a
        // state, which would let a wrong wire shape silently restore defaults.
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    /// Serializes the snapshot in the camelCase wire shape.
    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &ComposerUiEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ComposerUiEvent::SwitchConversation { key } => {
                if next.conversation_key != *key {
                    next = Self {
                        conversation_key: key.clone(),
                        ..Self::default()
                    };
                }
            }
            ComposerUiEvent::OpenPanel { panel, .. } => {
                next.composer_expanded = false;
                next.panel = if next.panel == *panel {
                    ComposerPanel::None
                } else {
                    *panel
                };
            }
            ComposerUiEvent::ClosePanel => next.panel = ComposerPanel::None,
            ComposerUiEvent::BackPanel { gpt } => {
                next.panel = match next.panel {
                    ComposerPanel::Thinking | ComposerPanel::Stats | ComposerPanel::Settings => {
                        if *gpt {
                            ComposerPanel::Attach
                        } else {
                            ComposerPanel::None
                        }
                    }
                    _ => ComposerPanel::None,
                };
            }
            ComposerUiEvent::SetExpanded { value } => {
                next.composer_expanded = *value;
                if *value {
                    next.panel = ComposerPanel::None;
                }
            }
            ComposerUiEvent::ToggleExpanded => {
                next.panel = ComposerPanel::None;
                next.composer_expanded = !next.composer_expanded;
            }
            ComposerUiEvent::SetImageMode { value } => next.image_mode = *value,
            ComposerUiEvent::SetImageAspectRatio { value } => {
                next.image_aspect_ratio = value.clone()
            }
            ComposerUiEvent::SetPickedImageModel { value } => {
                next.picked_image_model = value.clone()
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events return `Err` and
    /// leave the caller's state untouched (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ComposerUiEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level.
    pub fn invariants_hold(&self) -> bool {
        let panel_and_expanded = self.panel == ComposerPanel::None || !self.composer_expanded;
        let image_panel_needs_image_mode = !self.panel.is_image_only() || self.image_mode;
        let selections_are_not_empty = self.image_aspect_ratio.as_deref() != Some("")
            && self.picked_image_model.as_deref() != Some("");
        panel_and_expanded && image_panel_needs_image_mode && selections_are_not_empty
    }

    /// Repairs every invariant deterministically:
    /// - an image-only panel outside image mode is closed;
    /// - an open panel clears the expanded composer;
    /// - empty-string selections become `None`.
    fn normalized(mut self) -> Self {
        if self.panel.is_image_only() && !self.image_mode {
            self.panel = ComposerPanel::None;
        }
        if self.panel != ComposerPanel::None {
            self.composer_expanded = false;
        }
        self.image_aspect_ratio = self.image_aspect_ratio.filter(|value| !value.is_empty());
        self.picked_image_model = self.picked_image_model.filter(|value| !value.is_empty());
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = concat!(
        r#"{"conversationKey":"","panel":"none","composerExpanded":false,"#,
        r#""imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"#
    );

    fn state(json: &str) -> ComposerUiState {
        ComposerUiState::restore(json).expect("valid state json")
    }

    fn apply(state: &ComposerUiState, event: &ComposerUiEvent) -> ComposerUiState {
        let next = state.apply(event);
        assert!(
            next.invariants_hold(),
            "invariant broken by {event:?}: {next:?}"
        );
        next
    }

    fn all_panels() -> Vec<ComposerPanel> {
        vec![
            ComposerPanel::None,
            ComposerPanel::Thinking,
            ComposerPanel::Stats,
            ComposerPanel::Settings,
            ComposerPanel::Attach,
            ComposerPanel::ImageModels,
            ComposerPanel::ImageRatios,
        ]
    }

    fn all_events() -> Vec<ComposerUiEvent> {
        let mut events = vec![
            ComposerUiEvent::SwitchConversation { key: String::new() },
            ComposerUiEvent::SwitchConversation {
                key: "conv-1".into(),
            },
            ComposerUiEvent::SwitchConversation {
                key: "conv-2".into(),
            },
            ComposerUiEvent::ClosePanel,
            ComposerUiEvent::BackPanel { gpt: false },
            ComposerUiEvent::BackPanel { gpt: true },
            ComposerUiEvent::SetExpanded { value: true },
            ComposerUiEvent::SetExpanded { value: false },
            ComposerUiEvent::ToggleExpanded,
            ComposerUiEvent::SetImageMode { value: true },
            ComposerUiEvent::SetImageMode { value: false },
            ComposerUiEvent::SetImageAspectRatio { value: None },
            ComposerUiEvent::SetImageAspectRatio {
                value: Some("16:9".into()),
            },
            ComposerUiEvent::SetImageAspectRatio {
                value: Some(String::new()),
            },
            ComposerUiEvent::SetPickedImageModel { value: None },
            ComposerUiEvent::SetPickedImageModel {
                value: Some("img-1".into()),
            },
            ComposerUiEvent::SetPickedImageModel {
                value: Some(String::new()),
            },
        ];
        for panel in all_panels() {
            for gpt in [false, true] {
                events.push(ComposerUiEvent::OpenPanel { panel, gpt });
            }
        }
        events
    }

    // ── Wire shape ────────────────────────────────────────────────────────────

    #[test]
    fn default_state_json_is_locked() {
        let default = ComposerUiState::default();
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(state(DEFAULT_JSON), default);
        assert_eq!(default.conversation_key, "");
        assert_eq!(default.panel, ComposerPanel::None);
        assert!(!default.composer_expanded);
        assert!(!default.image_mode);
        assert_eq!(default.image_aspect_ratio, None);
        assert_eq!(default.picked_image_model, None);
        assert!(default.invariants_hold());
    }

    #[test]
    fn panel_wire_names_are_snake_case() {
        let cases: &[(ComposerPanel, &str)] = &[
            (ComposerPanel::None, r#""none""#),
            (ComposerPanel::Thinking, r#""thinking""#),
            (ComposerPanel::Stats, r#""stats""#),
            (ComposerPanel::Settings, r#""settings""#),
            (ComposerPanel::Attach, r#""attach""#),
            (ComposerPanel::ImageModels, r#""image_models""#),
            (ComposerPanel::ImageRatios, r#""image_ratios""#),
        ];
        for (panel, expected) in cases {
            assert_eq!(&serde_json::to_string(panel).unwrap(), expected);
            assert_eq!(
                &serde_json::from_str::<ComposerPanel>(expected).unwrap(),
                panel
            );
        }
        assert!(!ComposerPanel::None.is_image_only());
        assert!(!ComposerPanel::Thinking.is_image_only());
        assert!(!ComposerPanel::Stats.is_image_only());
        assert!(!ComposerPanel::Settings.is_image_only());
        assert!(!ComposerPanel::Attach.is_image_only());
        assert!(ComposerPanel::ImageModels.is_image_only());
        assert!(ComposerPanel::ImageRatios.is_image_only());
    }

    #[test]
    fn full_state_json_is_camel_case_and_snake_case_enums() {
        let image = ComposerUiState::default()
            .apply(&ComposerUiEvent::SwitchConversation {
                key: "conv-1".into(),
            })
            .apply(&ComposerUiEvent::SetImageMode { value: true })
            .apply(&ComposerUiEvent::OpenPanel {
                panel: ComposerPanel::ImageModels,
                gpt: false,
            })
            .apply(&ComposerUiEvent::SetImageAspectRatio {
                value: Some("16:9".into()),
            })
            .apply(&ComposerUiEvent::SetPickedImageModel {
                value: Some("gpt-image-1".into()),
            });
        assert_eq!(
            image.to_json().unwrap(),
            concat!(
                r#"{"conversationKey":"conv-1","panel":"image_models","composerExpanded":false,"#,
                r#""imageMode":true,"imageAspectRatio":"16:9","pickedImageModel":"gpt-image-1"}"#
            )
        );
        assert_eq!(
            ComposerUiState::restore(&image.to_json().unwrap()).unwrap(),
            image
        );

        let expanded = ComposerUiState::default()
            .apply(&ComposerUiEvent::SwitchConversation {
                key: "conv-1".into(),
            })
            .apply(&ComposerUiEvent::SetExpanded { value: true });
        assert_eq!(
            expanded.to_json().unwrap(),
            concat!(
                r#"{"conversationKey":"conv-1","panel":"none","composerExpanded":true,"#,
                r#""imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"#
            )
        );
        assert_eq!(
            ComposerUiState::restore(&expanded.to_json().unwrap()).unwrap(),
            expanded
        );
    }

    #[test]
    fn event_json_shapes_are_locked() {
        let cases: &[(ComposerUiEvent, &str)] = &[
            (
                ComposerUiEvent::SwitchConversation {
                    key: "conv-1".into(),
                },
                r#"{"type":"switchConversation","key":"conv-1"}"#,
            ),
            (
                ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::Thinking,
                    gpt: true,
                },
                r#"{"type":"openPanel","panel":"thinking","gpt":true}"#,
            ),
            (
                ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::Stats,
                    gpt: false,
                },
                r#"{"type":"openPanel","panel":"stats","gpt":false}"#,
            ),
            (
                ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::Settings,
                    gpt: false,
                },
                r#"{"type":"openPanel","panel":"settings","gpt":false}"#,
            ),
            (
                ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::Attach,
                    gpt: true,
                },
                r#"{"type":"openPanel","panel":"attach","gpt":true}"#,
            ),
            (
                ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::ImageModels,
                    gpt: false,
                },
                r#"{"type":"openPanel","panel":"image_models","gpt":false}"#,
            ),
            (
                ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::ImageRatios,
                    gpt: false,
                },
                r#"{"type":"openPanel","panel":"image_ratios","gpt":false}"#,
            ),
            (
                ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::None,
                    gpt: false,
                },
                r#"{"type":"openPanel","panel":"none","gpt":false}"#,
            ),
            (ComposerUiEvent::ClosePanel, r#"{"type":"closePanel"}"#),
            (
                ComposerUiEvent::BackPanel { gpt: true },
                r#"{"type":"backPanel","gpt":true}"#,
            ),
            (
                ComposerUiEvent::BackPanel { gpt: false },
                r#"{"type":"backPanel","gpt":false}"#,
            ),
            (
                ComposerUiEvent::SetExpanded { value: true },
                r#"{"type":"setExpanded","value":true}"#,
            ),
            (
                ComposerUiEvent::SetExpanded { value: false },
                r#"{"type":"setExpanded","value":false}"#,
            ),
            (
                ComposerUiEvent::ToggleExpanded,
                r#"{"type":"toggleExpanded"}"#,
            ),
            (
                ComposerUiEvent::SetImageMode { value: true },
                r#"{"type":"setImageMode","value":true}"#,
            ),
            (
                ComposerUiEvent::SetImageMode { value: false },
                r#"{"type":"setImageMode","value":false}"#,
            ),
            (
                ComposerUiEvent::SetImageAspectRatio {
                    value: Some("16:9".into()),
                },
                r#"{"type":"setImageAspectRatio","value":"16:9"}"#,
            ),
            (
                ComposerUiEvent::SetImageAspectRatio { value: None },
                r#"{"type":"setImageAspectRatio","value":null}"#,
            ),
            (
                ComposerUiEvent::SetPickedImageModel {
                    value: Some("gpt-image-1".into()),
                },
                r#"{"type":"setPickedImageModel","value":"gpt-image-1"}"#,
            ),
            (
                ComposerUiEvent::SetPickedImageModel { value: None },
                r#"{"type":"setPickedImageModel","value":null}"#,
            ),
        ];
        for (event, expected) in cases {
            assert_eq!(&serde_json::to_string(event).unwrap(), expected, "encode");
            assert_eq!(
                &serde_json::from_str::<ComposerUiEvent>(expected).unwrap(),
                event,
                "decode"
            );
        }
    }

    #[test]
    fn event_deserialization_is_strict_about_dialect() {
        // Snake_case variant names and camelCase panel names are not accepted.
        assert!(serde_json::from_str::<ComposerUiEvent>(
            r#"{"type":"open_panel","panel":"thinking","gpt":true}"#
        )
        .is_err());
        assert!(serde_json::from_str::<ComposerUiEvent>(
            r#"{"type":"openPanel","panel":"imageModels","gpt":false}"#
        )
        .is_err());
        // Every field on an event is required, including `gpt` and `key`.
        assert!(serde_json::from_str::<ComposerUiEvent>(r#"{"type":"openPanel"}"#).is_err());
        assert!(serde_json::from_str::<ComposerUiEvent>(
            r#"{"type":"openPanel","panel":"thinking"}"#
        )
        .is_err());
        assert!(serde_json::from_str::<ComposerUiEvent>(
            r#"{"type":"openPanel","panel":"thinking","gpt":"yes"}"#
        )
        .is_err());
        assert!(serde_json::from_str::<ComposerUiEvent>(r#"{"type":"backPanel"}"#).is_err());
        assert!(
            serde_json::from_str::<ComposerUiEvent>(r#"{"type":"switchConversation"}"#).is_err()
        );
        assert!(serde_json::from_str::<ComposerUiEvent>(
            r#"{"type":"switchConversation","key":7}"#
        )
        .is_err());
        // `value` is an Option<String>: an omitted or null value both mean
        // "clear the selection". Explicit null is the shape the controller sends.
        let omitted_ratio: ComposerUiEvent =
            serde_json::from_str(r#"{"type":"setImageAspectRatio"}"#).unwrap();
        assert_eq!(
            omitted_ratio,
            ComposerUiEvent::SetImageAspectRatio { value: None }
        );
        let omitted_model: ComposerUiEvent =
            serde_json::from_str(r#"{"type":"setPickedImageModel"}"#).unwrap();
        assert_eq!(
            omitted_model,
            ComposerUiEvent::SetPickedImageModel { value: None }
        );
        // Unknown variants and wrong types are rejected.
        assert!(serde_json::from_str::<ComposerUiEvent>(r#"{"type":"explode"}"#).is_err());
        assert!(
            serde_json::from_str::<ComposerUiEvent>(r#"{"type":"setExpanded","value":1}"#).is_err()
        );
        assert!(serde_json::from_str::<ComposerUiEvent>(
            r#"{"type":"setImageAspectRatio","value":16}"#
        )
        .is_err());
        assert!(serde_json::from_str::<ComposerUiEvent>("not json").is_err());
        assert!(serde_json::from_str::<ComposerUiEvent>("").is_err());
        assert!(serde_json::from_str::<ComposerUiEvent>("{}").is_err());
    }

    // ── SwitchConversation ───────────────────────────────────────────────────

    #[test]
    fn switching_conversation_resets_panel_expansion_image_mode_and_selections() {
        // Dirty state: image mode + image panel + both selections.
        let dirty = ComposerUiState::default()
            .apply(&ComposerUiEvent::SwitchConversation {
                key: "conv-1".into(),
            })
            .apply(&ComposerUiEvent::SetImageMode { value: true })
            .apply(&ComposerUiEvent::SetImageAspectRatio {
                value: Some("16:9".into()),
            })
            .apply(&ComposerUiEvent::SetPickedImageModel {
                value: Some("img-1".into()),
            })
            .apply(&ComposerUiEvent::OpenPanel {
                panel: ComposerPanel::ImageRatios,
                gpt: false,
            });
        assert_eq!(dirty.panel, ComposerPanel::ImageRatios);
        assert!(dirty.image_mode);
        assert_eq!(dirty.image_aspect_ratio.as_deref(), Some("16:9"));
        assert_eq!(dirty.picked_image_model.as_deref(), Some("img-1"));

        let switched = apply(
            &dirty,
            &ComposerUiEvent::SwitchConversation {
                key: "conv-2".into(),
            },
        );
        assert_eq!(
            switched,
            ComposerUiState {
                conversation_key: "conv-2".into(),
                ..ComposerUiState::default()
            }
        );
        assert_eq!(switched.panel, ComposerPanel::None);
        assert!(!switched.composer_expanded);
        assert!(!switched.image_mode);
        assert_eq!(switched.image_aspect_ratio, None);
        assert_eq!(switched.picked_image_model, None);

        // Same key: nothing is cleared, including the open panel.
        assert_eq!(
            apply(
                &dirty,
                &ComposerUiEvent::SwitchConversation {
                    key: "conv-1".into()
                }
            ),
            dirty
        );

        // A different key also clears a raised composer and a plain tool panel.
        let expanded = state(
            r#"{"conversationKey":"conv-1","panel":"none","composerExpanded":true,"imageMode":true,"imageAspectRatio":"1:1","pickedImageModel":"img-2"}"#,
        );
        assert!(expanded.composer_expanded && expanded.image_mode);
        let switched = apply(
            &expanded,
            &ComposerUiEvent::SwitchConversation {
                key: "conv-2".into(),
            },
        );
        assert_eq!(switched.composer_expanded, false);
        assert_eq!(switched.image_mode, false);
        assert_eq!(switched.image_aspect_ratio, None);
        assert_eq!(switched.picked_image_model, None);

        let tool_open = state(
            r#"{"conversationKey":"conv-1","panel":"attach","composerExpanded":false,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"#,
        );
        let switched = apply(
            &tool_open,
            &ComposerUiEvent::SwitchConversation { key: String::new() },
        );
        assert_eq!(switched.conversation_key, "");
        assert_eq!(switched.panel, ComposerPanel::None);
        // Switching to the already-current key (even the empty new-chat key)
        // is a no-op.
        assert_eq!(
            apply(
                &tool_open,
                &ComposerUiEvent::SwitchConversation {
                    key: "conv-1".into()
                }
            ),
            tool_open
        );
    }

    #[test]
    fn switch_conversation_is_idempotent_and_preserves_the_new_key() {
        let switched = apply(
            &ComposerUiState::default(),
            &ComposerUiEvent::SwitchConversation {
                key: "conv-9".into(),
            },
        );
        let again = apply(
            &switched,
            &ComposerUiEvent::SwitchConversation {
                key: "conv-9".into(),
            },
        );
        assert_eq!(again, switched);
        assert_eq!(again.conversation_key, "conv-9");
    }

    // ── OpenPanel / ClosePanel ───────────────────────────────────────────────

    #[test]
    fn open_panel_opens_each_tool_panel_and_toggles_the_same_panel_closed() {
        let base = ComposerUiState::default();
        let tool_panels = [
            ComposerPanel::Thinking,
            ComposerPanel::Stats,
            ComposerPanel::Settings,
            ComposerPanel::Attach,
        ];
        for panel in tool_panels {
            let opened = apply(&base, &ComposerUiEvent::OpenPanel { panel, gpt: false });
            assert_eq!(opened.panel, panel, "open {panel:?}");
            assert!(!opened.composer_expanded);
            assert!(!opened.image_mode);

            // Same panel again: toggle closed.
            let closed = apply(&opened, &ComposerUiEvent::OpenPanel { panel, gpt: false });
            assert_eq!(closed.panel, ComposerPanel::None, "toggle {panel:?}");
            assert_eq!(closed, base);

            // Switching directly to another panel replaces the current one.
            let other = if panel == ComposerPanel::Attach {
                ComposerPanel::Thinking
            } else {
                ComposerPanel::Attach
            };
            let replaced = apply(
                &opened,
                &ComposerUiEvent::OpenPanel {
                    panel: other,
                    gpt: true,
                },
            );
            assert_eq!(replaced.panel, other);
        }
    }

    #[test]
    fn open_panel_result_is_independent_of_gpt_style() {
        for panel in [
            ComposerPanel::Thinking,
            ComposerPanel::Stats,
            ComposerPanel::Settings,
            ComposerPanel::Attach,
        ] {
            let plain = apply(
                &ComposerUiState::default(),
                &ComposerUiEvent::OpenPanel { panel, gpt: false },
            );
            let gpt = apply(
                &ComposerUiState::default(),
                &ComposerUiEvent::OpenPanel { panel, gpt: true },
            );
            assert_eq!(plain, gpt, "open {panel:?} must not depend on gpt style");
            assert_eq!(plain.panel, panel);
            // Toggling closed is equally style-independent.
            assert_eq!(
                apply(&plain, &ComposerUiEvent::OpenPanel { panel, gpt: true }),
                apply(&gpt, &ComposerUiEvent::OpenPanel { panel, gpt: false })
            );
        }
    }

    #[test]
    fn open_panel_always_collapses_the_expanded_composer() {
        let expanded = ComposerUiState::default().apply(&ComposerUiEvent::ToggleExpanded);
        assert!(expanded.composer_expanded);
        let opened = apply(
            &expanded,
            &ComposerUiEvent::OpenPanel {
                panel: ComposerPanel::Thinking,
                gpt: true,
            },
        );
        assert_eq!(opened.panel, ComposerPanel::Thinking);
        assert!(!opened.composer_expanded);

        // Asking for the panel that is already open while the composer was
        // expanded is impossible after normalization, but still ends closed.
        let raw = state(r#"{"panel":"stats","composerExpanded":true,"imageMode":false}"#);
        assert!(
            !raw.composer_expanded,
            "normalize clears expanded when a panel is open"
        );
        let toggled = apply(
            &raw,
            &ComposerUiEvent::OpenPanel {
                panel: ComposerPanel::Stats,
                gpt: false,
            },
        );
        assert_eq!(toggled.panel, ComposerPanel::None);
        assert!(!toggled.composer_expanded);
    }

    #[test]
    fn image_panels_open_only_in_image_mode() {
        let base = ComposerUiState::default();
        for panel in [ComposerPanel::ImageModels, ComposerPanel::ImageRatios] {
            // Outside image mode the request settles back on none.
            let ignored = apply(&base, &ComposerUiEvent::OpenPanel { panel, gpt: false });
            assert_eq!(ignored, base, "image panel {panel:?} requires image mode");

            let image = base.apply(&ComposerUiEvent::SetImageMode { value: true });
            let opened = apply(&image, &ComposerUiEvent::OpenPanel { panel, gpt: false });
            assert_eq!(opened.panel, panel);
            assert!(opened.image_mode);
            assert!(!opened.composer_expanded);

            // Toggling with gpt=true still closes instead of jumping to Attach.
            let toggled = apply(&opened, &ComposerUiEvent::OpenPanel { panel, gpt: true });
            assert_eq!(toggled.panel, ComposerPanel::None);
            assert!(
                toggled.image_mode,
                "closing the panel does not leave image mode"
            );
        }
    }

    #[test]
    fn open_panel_none_closes_any_panel_or_is_a_no_op() {
        let base = ComposerUiState::default();
        assert_eq!(
            apply(
                &base,
                &ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::None,
                    gpt: false
                }
            ),
            base
        );
        let opened = base.apply(&ComposerUiEvent::OpenPanel {
            panel: ComposerPanel::Attach,
            gpt: true,
        });
        assert_eq!(
            apply(
                &opened,
                &ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::None,
                    gpt: true
                }
            ),
            base
        );
    }

    #[test]
    fn close_panel_only_touches_the_panel() {
        let base = ComposerUiState::default()
            .apply(&ComposerUiEvent::SwitchConversation {
                key: "conv-1".into(),
            })
            .apply(&ComposerUiEvent::SetImageMode { value: true })
            .apply(&ComposerUiEvent::SetImageAspectRatio {
                value: Some("1:1".into()),
            })
            .apply(&ComposerUiEvent::SetPickedImageModel {
                value: Some("img-1".into()),
            });
        let with_panel = base.apply(&ComposerUiEvent::OpenPanel {
            panel: ComposerPanel::ImageRatios,
            gpt: false,
        });
        let closed = apply(&with_panel, &ComposerUiEvent::ClosePanel);
        assert_eq!(closed.panel, ComposerPanel::None);
        // Image mode and its selections survive closing the panel.
        assert!(closed.image_mode);
        assert_eq!(closed.image_aspect_ratio.as_deref(), Some("1:1"));
        assert_eq!(closed.picked_image_model.as_deref(), Some("img-1"));
        assert_eq!(closed.conversation_key, "conv-1");

        // Idempotent and harmless when no panel is open.
        assert_eq!(apply(&closed, &ComposerUiEvent::ClosePanel), closed);
        let expanded = base.apply(&ComposerUiEvent::SetExpanded { value: true });
        assert_eq!(
            apply(&expanded, &ComposerUiEvent::ClosePanel),
            expanded,
            "ClosePanel must not collapse the expanded composer"
        );
    }

    // ── BackPanel ────────────────────────────────────────────────────────────

    #[test]
    fn back_panel_routes_child_tool_panels_to_attach_only_in_gpt_style() {
        for panel in [
            ComposerPanel::Thinking,
            ComposerPanel::Stats,
            ComposerPanel::Settings,
        ] {
            let open =
                ComposerUiState::default().apply(&ComposerUiEvent::OpenPanel { panel, gpt: false });
            let gpt_back = apply(&open, &ComposerUiEvent::BackPanel { gpt: true });
            assert_eq!(
                gpt_back.panel,
                ComposerPanel::Attach,
                "gpt back from {panel:?}"
            );
            // Root Attach then goes to None, never back to a child.
            let root_back = apply(&gpt_back, &ComposerUiEvent::BackPanel { gpt: true });
            assert_eq!(root_back.panel, ComposerPanel::None);
            assert_eq!(root_back, ComposerUiState::default());

            let plain_back = apply(&open, &ComposerUiEvent::BackPanel { gpt: false });
            assert_eq!(
                plain_back.panel,
                ComposerPanel::None,
                "plain back from {panel:?}"
            );
            assert_eq!(plain_back, ComposerUiState::default());
        }
    }

    #[test]
    fn back_panel_always_closes_attach_image_and_none_panels() {
        // Attach: both styles go to None (it is the GPT root, not a child).
        let attach = ComposerUiState::default().apply(&ComposerUiEvent::OpenPanel {
            panel: ComposerPanel::Attach,
            gpt: true,
        });
        for gpt in [false, true] {
            let back = apply(&attach, &ComposerUiEvent::BackPanel { gpt });
            assert_eq!(back.panel, ComposerPanel::None);
            assert_eq!(back, ComposerUiState::default());
        }

        // Image panels: even gpt=true (which cannot happen in the UI because
        // image mode disables the GPT tool style) never jumps to Attach.
        for panel in [ComposerPanel::ImageModels, ComposerPanel::ImageRatios] {
            let image = ComposerUiState::default()
                .apply(&ComposerUiEvent::SwitchConversation {
                    key: "conv-1".into(),
                })
                .apply(&ComposerUiEvent::SetImageMode { value: true })
                .apply(&ComposerUiEvent::SetImageAspectRatio {
                    value: Some("3:2".into()),
                })
                .apply(&ComposerUiEvent::SetPickedImageModel {
                    value: Some("img-1".into()),
                });
            let open = image.apply(&ComposerUiEvent::OpenPanel { panel, gpt: false });
            for gpt in [false, true] {
                let back = apply(&open, &ComposerUiEvent::BackPanel { gpt });
                assert_eq!(
                    back.panel,
                    ComposerPanel::None,
                    "back from {panel:?} gpt={gpt}"
                );
                assert!(
                    back.image_mode,
                    "back from an image panel stays in image mode"
                );
                assert_eq!(back.image_aspect_ratio.as_deref(), Some("3:2"));
                assert_eq!(back.picked_image_model.as_deref(), Some("img-1"));
            }
        }

        // None: no-op in both styles.
        let base = ComposerUiState::default();
        assert_eq!(
            apply(&base, &ComposerUiEvent::BackPanel { gpt: true }),
            base
        );
        assert_eq!(
            apply(&base, &ComposerUiEvent::BackPanel { gpt: false }),
            base
        );

        // Back never touches a raised composer (it cannot be raised while a
        // panel is open, so only the none case is reachable).
        let expanded = base.apply(&ComposerUiEvent::SetExpanded { value: true });
        assert_eq!(
            apply(&expanded, &ComposerUiEvent::BackPanel { gpt: true }),
            expanded,
            "BackPanel must not collapse the expanded composer"
        );
    }

    // ── Expanded composer ────────────────────────────────────────────────────

    #[test]
    fn set_expanded_and_toggle_expanded_follow_the_compose_handler() {
        let base = ComposerUiState::default();
        let expanded = apply(&base, &ComposerUiEvent::SetExpanded { value: true });
        assert!(expanded.composer_expanded);
        assert_eq!(expanded.panel, ComposerPanel::None);
        // Idempotent true / explicit false.
        assert_eq!(
            apply(&expanded, &ComposerUiEvent::SetExpanded { value: true }),
            expanded
        );
        let collapsed = apply(&expanded, &ComposerUiEvent::SetExpanded { value: false });
        assert_eq!(collapsed, base);
        assert_eq!(
            apply(&base, &ComposerUiEvent::SetExpanded { value: false }),
            base
        );

        // Toggle: false -> true -> false.
        let toggled = apply(&base, &ComposerUiEvent::ToggleExpanded);
        assert!(toggled.composer_expanded);
        assert_eq!(toggled, expanded);
        assert_eq!(apply(&toggled, &ComposerUiEvent::ToggleExpanded), base);
    }

    #[test]
    fn expanding_closes_an_open_panel() {
        for panel in [
            ComposerPanel::Thinking,
            ComposerPanel::Stats,
            ComposerPanel::Settings,
            ComposerPanel::Attach,
        ] {
            let open =
                ComposerUiState::default().apply(&ComposerUiEvent::OpenPanel { panel, gpt: false });
            let expanded = apply(&open, &ComposerUiEvent::SetExpanded { value: true });
            assert_eq!(
                expanded.panel,
                ComposerPanel::None,
                "SetExpanded closes {panel:?}"
            );
            assert!(expanded.composer_expanded);

            let toggled = apply(&open, &ComposerUiEvent::ToggleExpanded);
            assert_eq!(
                toggled.panel,
                ComposerPanel::None,
                "ToggleExpanded closes {panel:?}"
            );
            assert!(toggled.composer_expanded);
        }

        // An image panel is closed by expanding too, but image mode survives.
        let image = ComposerUiState::default()
            .apply(&ComposerUiEvent::SetImageMode { value: true })
            .apply(&ComposerUiEvent::OpenPanel {
                panel: ComposerPanel::ImageModels,
                gpt: false,
            });
        let expanded = apply(&image, &ComposerUiEvent::ToggleExpanded);
        assert_eq!(expanded.panel, ComposerPanel::None);
        assert!(expanded.composer_expanded);
        assert!(expanded.image_mode);
    }

    // ── Image mode and selections ────────────────────────────────────────────

    #[test]
    fn set_image_mode_enters_and_leaves_without_losing_selections() {
        let base = ComposerUiState::default().apply(&ComposerUiEvent::SwitchConversation {
            key: "conv-1".into(),
        });
        let image = apply(&base, &ComposerUiEvent::SetImageMode { value: true });
        assert!(image.image_mode);
        assert_eq!(image.panel, ComposerPanel::None);
        assert_eq!(image.image_aspect_ratio, None);
        assert_eq!(image.picked_image_model, None);
        assert_eq!(
            apply(&image, &ComposerUiEvent::SetImageMode { value: true }),
            image
        );

        // Pick a model and ratio, then leave image mode: same as the old UI the
        // selections stay remembered for the next entry into image mode.
        let picked = apply(
            &image,
            &ComposerUiEvent::SetImageAspectRatio {
                value: Some("16:9".into()),
            },
        )
        .apply(&ComposerUiEvent::SetPickedImageModel {
            value: Some("img-1".into()),
        });
        let left = apply(&picked, &ComposerUiEvent::SetImageMode { value: false });
        assert!(!left.image_mode);
        assert_eq!(left.image_aspect_ratio.as_deref(), Some("16:9"));
        assert_eq!(left.picked_image_model.as_deref(), Some("img-1"));
        assert_eq!(left.panel, ComposerPanel::None);
        assert_eq!(left.conversation_key, "conv-1");

        // Re-entering keeps them; the conversation switch is what clears them.
        assert_eq!(
            apply(&left, &ComposerUiEvent::SetImageMode { value: true }),
            picked
        );
        assert_eq!(
            apply(&left, &ComposerUiEvent::SetImageMode { value: false }),
            left
        );

        // Leaving image mode closes an image-only panel (the old UI could only
        // exit from a closed panel or the cancel button; this keeps the
        // snapshot consistent when a submit happens with a picker open).
        for panel in [ComposerPanel::ImageModels, ComposerPanel::ImageRatios] {
            let open = picked.apply(&ComposerUiEvent::OpenPanel { panel, gpt: false });
            let closed = apply(&open, &ComposerUiEvent::SetImageMode { value: false });
            assert_eq!(
                closed.panel,
                ComposerPanel::None,
                "leaving image mode closes {panel:?}"
            );
            assert!(!closed.image_mode);
            assert_eq!(closed.image_aspect_ratio.as_deref(), Some("16:9"));
            assert_eq!(closed.picked_image_model.as_deref(), Some("img-1"));
        }
    }

    #[test]
    fn set_image_mode_does_not_disturb_tool_panels_or_expansion() {
        // A tool panel can in principle be open in image mode (the message
        // "choose model" entry is reachable while image mode is on). Entering
        // image mode must not silently drop it; only image-only panels are
        // mode-dependent.
        let thinking = ComposerUiState::default()
            .apply(&ComposerUiEvent::OpenPanel {
                panel: ComposerPanel::Thinking,
                gpt: false,
            })
            .apply(&ComposerUiEvent::SetImageMode { value: true });
        assert_eq!(thinking.panel, ComposerPanel::Thinking);
        assert!(thinking.image_mode);

        // Expanded composer survives entering and leaving image mode.
        let expanded = ComposerUiState::default()
            .apply(&ComposerUiEvent::SetExpanded { value: true })
            .apply(&ComposerUiEvent::SetImageMode { value: true });
        assert!(expanded.composer_expanded && expanded.image_mode);
        let left = apply(&expanded, &ComposerUiEvent::SetImageMode { value: false });
        assert_eq!(
            left,
            expanded.apply(&ComposerUiEvent::SetImageMode { value: false })
        );
        assert!(left.composer_expanded);
    }

    #[test]
    fn aspect_ratio_and_model_are_explicit_independent_selections() {
        let base = ComposerUiState::default().apply(&ComposerUiEvent::SetImageMode { value: true });

        let ratio = apply(
            &base,
            &ComposerUiEvent::SetImageAspectRatio {
                value: Some("9:16".into()),
            },
        );
        assert_eq!(ratio.image_aspect_ratio.as_deref(), Some("9:16"));
        assert_eq!(ratio.picked_image_model, None);
        assert!(ratio.image_mode);
        assert_eq!(ratio.panel, ComposerPanel::None);

        let model = apply(
            &ratio,
            &ComposerUiEvent::SetPickedImageModel {
                value: Some("img-2".into()),
            },
        );
        assert_eq!(model.image_aspect_ratio.as_deref(), Some("9:16"));
        assert_eq!(model.picked_image_model.as_deref(), Some("img-2"));

        // Replacing one selection leaves the other alone.
        let replaced = apply(
            &model,
            &ComposerUiEvent::SetImageAspectRatio {
                value: Some("1:1".into()),
            },
        );
        assert_eq!(replaced.image_aspect_ratio.as_deref(), Some("1:1"));
        assert_eq!(replaced.picked_image_model.as_deref(), Some("img-2"));

        // Clearing one leaves the other alone; repeating is idempotent.
        let cleared_ratio = apply(
            &replaced,
            &ComposerUiEvent::SetImageAspectRatio { value: None },
        );
        assert_eq!(cleared_ratio.image_aspect_ratio, None);
        assert_eq!(cleared_ratio.picked_image_model.as_deref(), Some("img-2"));
        assert_eq!(
            apply(
                &cleared_ratio,
                &ComposerUiEvent::SetImageAspectRatio { value: None }
            ),
            cleared_ratio
        );
        let cleared_model = apply(
            &cleared_ratio,
            &ComposerUiEvent::SetPickedImageModel { value: None },
        );
        assert_eq!(cleared_model.image_aspect_ratio, None);
        assert_eq!(cleared_model.picked_image_model, None);
        assert_eq!(cleared_model, base);
    }

    #[test]
    fn empty_selection_strings_normalize_to_none() {
        let base = ComposerUiState::default().apply(&ComposerUiEvent::SetImageMode { value: true });
        let with_values = base
            .apply(&ComposerUiEvent::SetImageAspectRatio {
                value: Some("16:9".into()),
            })
            .apply(&ComposerUiEvent::SetPickedImageModel {
                value: Some("img-1".into()),
            });

        // An empty ratio means "default" (the empty option in the ratio menu).
        let cleared_ratio = apply(
            &with_values,
            &ComposerUiEvent::SetImageAspectRatio {
                value: Some(String::new()),
            },
        );
        assert_eq!(cleared_ratio.image_aspect_ratio, None);
        assert_eq!(cleared_ratio.picked_image_model.as_deref(), Some("img-1"));
        assert!(cleared_ratio.invariants_hold());

        let cleared_model = apply(
            &with_values,
            &ComposerUiEvent::SetPickedImageModel {
                value: Some(String::new()),
            },
        );
        assert_eq!(cleared_model.picked_image_model, None);
        assert_eq!(cleared_model.image_aspect_ratio.as_deref(), Some("16:9"));
        assert!(cleared_model.invariants_hold());

        // Whitespace is not silently stripped: only the exact empty string is
        // the "default" sentinel.
        let spaced = apply(
            &base,
            &ComposerUiEvent::SetImageAspectRatio {
                value: Some(" ".into()),
            },
        );
        assert_eq!(spaced.image_aspect_ratio.as_deref(), Some(" "));
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    #[test]
    fn restore_fills_missing_fields_from_default() {
        assert_eq!(
            ComposerUiState::restore("").unwrap(),
            ComposerUiState::default()
        );
        assert_eq!(
            ComposerUiState::restore("  \n\t").unwrap(),
            ComposerUiState::default()
        );

        // Only `panel` is supplied: everything else defaults.
        let stats = state(r#"{"panel":"stats"}"#);
        assert_eq!(stats.panel, ComposerPanel::Stats);
        assert_eq!(stats.conversation_key, "");
        assert!(!stats.composer_expanded);
        assert!(!stats.image_mode);
        assert_eq!(stats.image_aspect_ratio, None);
        assert_eq!(stats.picked_image_model, None);

        // A partial image snapshot keeps what is present and defaults the rest.
        let image = state(r#"{"imageMode":true,"panel":"image_ratios","imageAspectRatio":"1:1"}"#);
        assert!(image.image_mode);
        assert_eq!(image.panel, ComposerPanel::ImageRatios);
        assert_eq!(image.image_aspect_ratio.as_deref(), Some("1:1"));
        assert_eq!(image.picked_image_model, None);
        assert!(image.invariants_hold());

        let expanded = state(r#"{"conversationKey":"conv-3","composerExpanded":true}"#);
        assert_eq!(expanded.conversation_key, "conv-3");
        assert!(expanded.composer_expanded);
        assert_eq!(expanded.panel, ComposerPanel::None);
    }

    #[test]
    fn restore_roundtrips_and_ignores_unknown_fields() {
        let state = ComposerUiState::default()
            .apply(&ComposerUiEvent::SwitchConversation {
                key: "conv-1".into(),
            })
            .apply(&ComposerUiEvent::SetImageMode { value: true })
            .apply(&ComposerUiEvent::SetImageAspectRatio {
                value: Some("4:3".into()),
            })
            .apply(&ComposerUiEvent::SetPickedImageModel {
                value: Some("img-1".into()),
            })
            .apply(&ComposerUiEvent::OpenPanel {
                panel: ComposerPanel::ImageRatios,
                gpt: false,
            });
        let json = state.to_json().unwrap();
        assert_eq!(ComposerUiState::restore(&json).unwrap(), state);
        let future = json.replace("{", r#"{"futureField":{"nested":true},"#);
        assert_eq!(ComposerUiState::restore(&future).unwrap(), state);
    }

    #[test]
    fn restore_rejects_malformed_or_unknown_values() {
        assert!(ComposerUiState::restore("not json").is_err());
        assert!(ComposerUiState::restore("{").is_err());
        assert!(ComposerUiState::restore("[]").is_err());
        assert!(ComposerUiState::restore("null").is_err());
        assert!(ComposerUiState::restore("true").is_err());
        assert!(ComposerUiState::restore(r#"{"panel":"nowhere"}"#).is_err());
        assert!(ComposerUiState::restore(r#"{"panel":"imageModels"}"#).is_err());
        assert!(ComposerUiState::restore(r#"{"panel":"THINKING"}"#).is_err());
        assert!(ComposerUiState::restore(r#"{"composerExpanded":"yes"}"#).is_err());
        assert!(ComposerUiState::restore(r#"{"imageMode":1}"#).is_err());
        assert!(ComposerUiState::restore(r#"{"imageAspectRatio":16}"#).is_err());
        assert!(ComposerUiState::restore(r#"{"pickedImageModel":7}"#).is_err());
        assert!(ComposerUiState::restore(r#"{"conversationKey":null}"#).is_err());
    }

    #[test]
    fn restore_repairs_inconsistent_snapshots() {
        // Expanded composer plus an open panel: the panel wins and the composer
        // collapses, matching "opening a panel always collapses expanded".
        let tool_panels = [
            ("thinking", ComposerPanel::Thinking),
            ("stats", ComposerPanel::Stats),
            ("settings", ComposerPanel::Settings),
            ("attach", ComposerPanel::Attach),
        ];
        for (wire, expected) in tool_panels {
            let fixed = state(&format!(
                r#"{{"conversationKey":"conv-1","panel":"{wire}","composerExpanded":true}}"#
            ));
            assert_eq!(fixed.panel, expected);
            assert!(!fixed.composer_expanded, "panel {wire} collapses expanded");
            assert!(fixed.invariants_hold());
        }

        // Image-only panels without image mode are closed. If the composer was
        // expanded as well, that (valid) expansion is preserved.
        let fixed = state(r#"{"panel":"image_models","imageMode":false,"composerExpanded":false}"#);
        assert_eq!(fixed.panel, ComposerPanel::None);
        assert!(!fixed.image_mode);
        assert!(!fixed.composer_expanded);

        let fixed = state(r#"{"panel":"image_ratios","imageMode":false,"composerExpanded":true}"#);
        assert_eq!(fixed.panel, ComposerPanel::None);
        assert!(
            fixed.composer_expanded,
            "valid expansion survives closing an invalid panel"
        );
        assert!(fixed.invariants_hold());

        // ... while the same panel with image mode on is left alone.
        let fixed = state(r#"{"panel":"image_models","imageMode":true}"#);
        assert_eq!(fixed.panel, ComposerPanel::ImageModels);
        assert!(fixed.image_mode);

        // Empty selection strings restore as "no selection".
        let fixed = state(r#"{"imageMode":true,"imageAspectRatio":"","pickedImageModel":""}"#);
        assert_eq!(fixed.image_aspect_ratio, None);
        assert_eq!(fixed.picked_image_model, None);
        assert!(fixed.invariants_hold());
    }

    #[test]
    fn normalization_repairs_every_raw_combination() {
        let keys = ["", "conv-1"];
        let aspects = [None, Some(String::new()), Some("16:9".to_string())];
        let models = [None, Some(String::new()), Some("img-1".to_string())];
        let mut checked = 0usize;
        for key in keys {
            for panel in all_panels() {
                for expanded in [false, true] {
                    for image_mode in [false, true] {
                        for aspect in &aspects {
                            for model in &models {
                                let raw = ComposerUiState {
                                    conversation_key: key.to_string(),
                                    panel,
                                    composer_expanded: expanded,
                                    image_mode,
                                    image_aspect_ratio: aspect.clone(),
                                    picked_image_model: model.clone(),
                                };
                                let fixed = raw.clone().normalized();
                                assert!(
                                    fixed.invariants_hold(),
                                    "normalized state breaks invariant: {raw:?} -> {fixed:?}"
                                );
                                // Normalization is idempotent and JSON-restorable.
                                assert_eq!(fixed.clone().normalized(), fixed);
                                assert_eq!(
                                    ComposerUiState::restore(&fixed.to_json().unwrap()).unwrap(),
                                    fixed
                                );
                                // The conversation key is never rewritten by repair.
                                assert_eq!(fixed.conversation_key, key);
                                // Image mode itself is only normalized when the
                                // panel is image-only.
                                if !panel.is_image_only() {
                                    assert_eq!(fixed.image_mode, image_mode);
                                }
                                // Every non-empty selection is preserved verbatim.
                                assert_eq!(
                                    fixed.image_aspect_ratio.as_deref(),
                                    aspect.as_deref().filter(|v| !v.is_empty())
                                );
                                assert_eq!(
                                    fixed.picked_image_model.as_deref(),
                                    model.as_deref().filter(|v| !v.is_empty())
                                );
                                checked += 1;
                            }
                        }
                    }
                }
            }
        }
        assert_eq!(checked, 2 * 7 * 2 * 2 * 3 * 3);
    }

    // ── Error handling and closure ───────────────────────────────────────────

    #[test]
    fn apply_json_rejects_malformed_events_without_side_effects() {
        let base = ComposerUiState::default()
            .apply(&ComposerUiEvent::SwitchConversation {
                key: "conv-1".into(),
            })
            .apply(&ComposerUiEvent::OpenPanel {
                panel: ComposerPanel::Thinking,
                gpt: true,
            });
        for bad in [
            "",
            "not json",
            "{}",
            "[]",
            r#"{"type":"explode"}"#,
            r#"{"type":"openPanel"}"#,
            r#"{"type":"openPanel","panel":"thinking"}"#,
            r#"{"type":"openPanel","panel":"thinking","gpt":"yes"}"#,
            r#"{"type":"openPanel","panel":"imageModels","gpt":false}"#,
            r#"{"type":"open_panel","panel":"thinking","gpt":true}"#,
            r#"{"type":"switchConversation"}"#,
            r#"{"type":"backPanel"}"#,
            r#"{"type":"setExpanded","value":1}"#,
            r#"{"type":"setImageMode","value":"yes"}"#,
            r#"{"type":"setImageAspectRatio","value":16}"#,
            r#"{"type":"setPickedImageModel","value":7}"#,
        ] {
            assert!(
                base.apply_json(bad).is_err(),
                "expected rejection for {bad}"
            );
        }
        // The caller's state is untouched by failed parses.
        assert_eq!(
            base,
            ComposerUiState::default()
                .apply(&ComposerUiEvent::SwitchConversation {
                    key: "conv-1".into(),
                })
                .apply(&ComposerUiEvent::OpenPanel {
                    panel: ComposerPanel::Thinking,
                    gpt: true,
                })
        );
        // Valid round trip through the JSON API.
        let next = base
            .apply_json(r#"{"type":"backPanel","gpt":true}"#)
            .unwrap();
        assert_eq!(next.panel, ComposerPanel::Attach);
        assert_eq!(next.conversation_key, "conv-1");
    }

    #[test]
    fn reachable_state_space_is_closed_under_every_event() {
        // Exhaustive closure: every state reachable from Default by any sequence
        // of events keeps all invariants, and every event from it is in the set.
        let events = all_events();
        let mut seen = vec![ComposerUiState::default()];
        let mut index = 0;
        while index < seen.len() {
            let current = seen[index].clone();
            assert!(
                current.invariants_hold(),
                "unreachable invariant: {current:?}"
            );
            for event in &events {
                let next = current.apply(event);
                assert!(
                    next.invariants_hold(),
                    "{event:?} broke invariants from {current:?}: {next:?}"
                );
                if !seen.contains(&next) {
                    seen.push(next);
                }
            }
            index += 1;
        }
        // Sanity: the closure explores many combinations (panels, modes,
        // expansion, selections and conversation keys).
        assert!(
            seen.len() >= 40,
            "state space suspiciously small: {}",
            seen.len()
        );
        // Every reachable state survives a save/restore round trip unchanged.
        for state in &seen {
            let restored = ComposerUiState::restore(&state.to_json().unwrap()).unwrap();
            assert_eq!(&restored, state);
            assert!(restored.apply_json("not json").is_err());
        }
    }
}
