//! Application UI contracts. Components consume semantic tokens; a style changes
//! recipes rather than duplicating page code.
//!
//! FROZEN (2.0.0-r, W2): legacy UI, state, layout and motion modules.
//! 冻结：不再新增 UI/状态/排版/动效模块，不再新增手写 JNI。
//! 存量保持现状、不删不改、不迁移调用点；新的跨端共享业务核心由
//! `crates/chat-core-ffi` 通过 UniFFI 提供。

#![recursion_limit = "512"]

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum StylePreset {
    #[default]
    Simple,
    Liquid,
    Fluent,
    Studio,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Appearance {
    #[default]
    Light,
    Dark,
    System,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Color(pub u32);
impl Color {
    pub const fn argb(value: u32) -> Self {
        Self(value)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct SemanticPalette {
    pub canvas: Color,
    pub surface: Color,
    pub surface_alt: Color,
    pub ink: Color,
    pub ink_muted: Color,
    pub line: Color,
    pub accent: Color,
    pub accent_soft: Color,
    pub user_message: Color,
    pub assistant_message: Color,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct ShapeTokens {
    pub window_radius: f32,
    pub surface_radius: f32,
    pub control_radius: f32,
    pub pill_radius: f32,
}
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MaterialLayer {
    /// The scene sampled behind a surface: wallpaper, messages, and neighboring controls.
    Backdrop,
    /// The material body: fill, opacity, and optional theme tint.
    Body,
    /// Optical treatment at the boundary: bevel, rim, refraction, and dispersion.
    OpticalEdge,
    /// Pointer and state response: ripple, press light, deformation, and focus.
    Interaction,
    /// Text and icons rendered above the material.
    Content,
}

/// Shared material contract. Renderers must apply these layers in order:
/// backdrop -> body -> optical edge -> interaction -> content.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct MaterialTokens {
    pub backdrop: f32,
    pub body: f32,
    pub optical_edge: f32,
    pub interaction: f32,
    pub content: f32,
}

impl MaterialTokens {
    pub const SIMPLE: Self = Self {
        backdrop: 0.0,
        body: 1.0,
        optical_edge: 0.0,
        interaction: 1.0,
        content: 1.0,
    };

    pub const LIQUID: Self = Self {
        backdrop: 1.0,
        body: 1.0,
        optical_edge: 1.0,
        interaction: 1.0,
        content: 1.0,
    };

    pub const FLUENT: Self = Self {
        backdrop: 1.0,
        body: 0.92,
        optical_edge: 0.12,
        interaction: 0.82,
        content: 1.0,
    };

    pub const STUDIO: Self = Self {
        backdrop: 0.0,
        body: 1.0,
        optical_edge: 0.35,
        interaction: 1.0,
        content: 1.0,
    };

    pub fn clamped(self) -> Self {
        Self {
            backdrop: self.backdrop.clamp(0.0, 1.0),
            body: self.body.clamp(0.0, 1.0),
            optical_edge: self.optical_edge.clamp(0.0, 1.0),
            interaction: self.interaction.clamp(0.0, 1.0),
            content: self.content.clamp(0.0, 1.0),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct MotionTokens {
    pub press_ms: u32,
    pub surface_ms: u32,
}
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct StyleTokens {
    pub preset: StylePreset,
    pub appearance: Appearance,
    pub palette: SemanticPalette,
    pub shape: ShapeTokens,
    pub motion: MotionTokens,
    pub material: MaterialTokens,
    pub ripple: RippleSpec,
}

impl StyleTokens {
    pub fn simple(appearance: Appearance) -> Self {
        let dark = matches!(appearance, Appearance::Dark);
        Self {
            preset: StylePreset::Simple,
            appearance,
            palette: if dark {
                SemanticPalette {
                    canvas: Color(0xFF151619),
                    surface: Color(0xFF1F2024),
                    surface_alt: Color(0xFF292A30),
                    ink: Color(0xFFF7F7F8),
                    ink_muted: Color(0xFF9B9DA6),
                    line: Color(0xFF3A3B42),
                    accent: Color(0xFF6C83FF),
                    accent_soft: Color(0xFF252F5E),
                    user_message: Color(0xFF27335F),
                    assistant_message: Color(0xFF202126),
                }
            } else {
                SemanticPalette {
                    canvas: Color(0xFFFEFEFE),
                    surface: Color(0xFFFFFFFF),
                    surface_alt: Color(0xFFF7F7F8),
                    ink: Color(0xFF17181B),
                    ink_muted: Color(0xFF8E929B),
                    line: Color(0xFFECECEF),
                    accent: Color(0xFF4E6BFF),
                    accent_soft: Color(0xFFE7ECFF),
                    user_message: Color(0xFFE7ECFF),
                    assistant_message: Color(0xFFF7F7F8),
                }
            },
            shape: ShapeTokens {
                window_radius: 0.0,
                surface_radius: 28.0,
                control_radius: 18.0,
                pill_radius: 999.0,
            },
            motion: MotionTokens {
                press_ms: 120,
                surface_ms: 180,
            },
            material: MaterialTokens::SIMPLE,
            ripple: RippleSpec::SIMPLE,
        }
    }

    pub fn resolve(preset: StylePreset, appearance: Appearance) -> Self {
        let mut tokens = Self::simple(appearance);
        tokens.preset = preset;
        match preset {
            StylePreset::Simple => tokens,
            StylePreset::Liquid => {
                tokens.shape.surface_radius = 24.0;
                tokens.material = MaterialTokens::LIQUID;
                // Liquid owns press optics; Simple ripple is not part of this recipe.
                tokens.ripple.alpha = 0.0;
                tokens.motion.surface_ms = 320;
                tokens
            }
            StylePreset::Fluent => {
                tokens.shape.surface_radius = 8.0;
                tokens.shape.control_radius = 6.0;
                tokens.material = MaterialTokens::FLUENT;
                tokens.ripple.alpha = 0.12;
                tokens
            }
            StylePreset::Studio => {
                tokens.shape.surface_radius = 10.0;
                tokens.shape.control_radius = 6.0;
                tokens.material = MaterialTokens::STUDIO;
                tokens.ripple.alpha = 0.20;
                tokens.motion.press_ms = 90;
                tokens
            }
        }
    }
}

pub mod chat_overlays;
pub mod chat_notices;
pub mod chat_runtime_state;
pub mod chat_loading_state;
pub mod chat_flags_state;
pub mod chat_text_state;
pub mod chat_transient_state;
pub mod chat_compaction_state;
pub mod chat_presets_state;
pub mod chat_models_state;
pub mod chat_messages_state;
pub mod chat_stored_settings_state;
pub mod settings_routing;
pub mod endpoint_rules;
pub mod search_route;
pub mod agent_session_plan;
pub mod api_endpoint_rules;
pub mod sync_plan;
pub mod webdav_rules;
pub mod chatbox_backup;
pub mod voice_catalog;
pub mod speech_voices;
pub mod image_response;
pub mod image_request;
pub mod image_listing;
pub mod model_catalog;
pub mod voice_rules;
pub mod web_search_state;
pub mod speech_drain;
pub mod speech_text;
pub mod repository_text_rules;
pub mod chat_conversation_settings_state;
pub mod preset_reconcile;
pub mod agent_session;
pub mod chat_agent_session_state;
pub mod chat_context_stats_state;
pub mod favorite_content;
pub mod image_intent;
pub mod image_route;
pub mod pcm_business;
pub mod settings_model_ids;
pub mod settings_decode;
pub mod settings_appearance;
pub mod settings_theme;
pub mod settings_behavior;
pub mod settings_config;
pub mod settings_connection;
pub mod settings_profile_state;
pub mod settings_profiles;
pub mod thinking_display;
pub mod context_compaction_thresholds;
pub mod chat_favorites_state;
pub mod markdown_soft_breaks;
pub mod markdown_list_indent;
pub mod typography_settings;
pub mod selection_copy_text;
pub mod message_editing;
pub mod attachment_tokens;
pub mod user_content;
pub mod generated_image_reference;
pub mod conversation_title;
pub mod conversation_title_plan;
pub mod latest_reminder;
pub mod time_context;
pub mod api_key;
pub mod api_image;
pub mod compaction_checkpoint;
pub mod backup_import;
pub mod chat_presentation;
pub mod chat_search;
pub mod chat_selection;
pub mod chat_signals;
pub mod chat_status;
pub mod chat_transients;
pub mod chat_viewer;
pub mod composer;
pub mod composer_edit;
pub mod composer_layout;
pub mod composer_ui;
pub mod conversation_transition;
pub mod controls;
pub mod favorite_folders_sheet;
pub mod favorites_overlays;
pub mod favorites_ui;
pub mod favorites_view;
pub mod history_groups;
pub mod history_overlays;
pub mod history_search;
pub mod input_panel_ui_state;
pub mod liquid;
pub mod loading_words_sheet;
pub mod message_index;
pub mod message_tree_query;
pub mod message_trash;
pub mod conversation_fork;
pub mod cross_chat_memory;
pub(crate) mod cross_chat_memory_text;
pub mod request_ordering;
pub mod tool_policy;
pub mod tool_context;
pub mod compaction_plan;
pub mod compaction_batch;
pub mod anthropic_turns;
pub mod anthropic_content;
pub mod anthropic_sampling;
pub mod anthropic_request;
pub mod message_list;
pub mod message_share_tools;
pub mod motion;
pub mod onboarding;
pub mod onboarding_feedback;
pub mod outline;
pub mod page_layers;
pub mod path_scroll;
pub mod scroll_follow;
pub mod product;
pub mod reply_accumulator;
pub mod reply_timeline;
pub(crate) mod reply_timeline_build;
pub(crate) mod reply_timeline_text;
pub mod text_layout;
pub mod ripple;
pub mod row_menu_state;
pub mod selection;
pub mod service_form_state;
pub mod settings_dialogs;
pub mod settings_api_state;
pub mod settings_backup_state;
pub mod settings_feedback_state;
pub mod settings_nav;
pub mod settings_overlays;
pub mod share_export;
pub mod share_render;
pub mod share_selection;
pub mod shell;
pub mod sync_settings;
pub mod theme_editor_state;
pub mod thinking_overrides;
pub mod wallpaper_edit_state;
pub use chat_presentation::{
    deletion_message_ids, message_list_entries, message_share_groups, DeletionMessageIdsRequest,
    DeletionMessageIdsResponse, ListEntryMessageLite, MessageListEntriesRequest,
    MessageListEntriesResponse, MessageListEntry, ShareGroup, ShareGroupsRequest,
    ShareGroupsResponse, ShareMessageLite, USER_ROLE,
};
pub use chat_overlays::{ChatOverlayEvent, ChatOverlayState};
pub use chat_selection::{ChatSelectionEvent, ChatSelectionState};
pub use chat_signals::{ChatSignalsEvent, ChatSignalsState};
pub use chat_status::{ChatStatusEvent, ChatStatusState};
pub use chat_notices::{ChatNoticeEvent, ChatNoticesState};
pub use chat_runtime_state::{ChatRuntimeEvent, ChatRuntimeState};
pub use chat_loading_state::{ChatLoadingEvent, ChatLoadingState};
pub use chat_flags_state::{ChatFlagsEvent, ChatFlagsState};
pub use chat_text_state::{ChatTextEvent, ChatTextState};
pub use chat_transient_state::{ChatTransientEvent as ChatUsageEvent, ChatTransientState as ChatUsageState};
pub use chat_compaction_state::{ChatCompactionEvent, ChatCompactionState};
pub use chat_presets_state::{ChatPresetsEvent, ChatPresetsState};
pub use chat_models_state::{ChatModelsEvent, ChatModelsState};
pub use chat_messages_state::{
    AttachmentData, AttachmentKindData, ChatMessagesAck, ChatMessagesEvent, ChatMessagesState,
    ImageRequestData, MessageRoleData, MessageStatusData, UiMessageData,
};
pub use chat_stored_settings_state::{
    ChatStoredSettingsEvent, ChatStoredSettingsState, StoredModelCatalogInput,
    StoredProviderKind, StoredSettingsData,
};
pub use settings_routing::ApiStyle;
pub use chat_conversation_settings_state::{
    ChatConversationSettingsEvent, ChatConversationSettingsState, ConversationMode, ReasoningLevel,
};
pub use chat_agent_session_state::{ChatAgentSessionEvent, ChatAgentSessionState};
pub use chat_context_stats_state::{ChatContextStatsEvent, ChatContextStatsState, ContextSegmentData, ContextSegmentKind};
pub use chat_favorites_state::{
    ChatFavoritesEvent, ChatFavoritesSnapshot, ChatFavoritesState, FavoriteFolderData, FavoriteItemData,
    FavoriteMembershipData,
};
pub use chat_transients::{ChatTransientEvent, ChatTransientsState};
pub use chat_viewer::{ChatViewerEvent, ChatViewerState, ViewerSource, ViewerTarget};
pub use chat_search::{ChatSearchEvent, ChatSearchState, SearchTargetState};
pub use composer_layout::InputStyle;
pub use composer_edit::{ComposerEditEvent, ComposerEditState, EditSession};
pub use conversation_transition::{
    ConversationTransitionEvent, ConversationTransitionState,
};
pub use composer_ui::{ComposerPanel, ComposerUiEvent, ComposerUiState};
pub use favorite_folders_sheet::{
    FavoriteFoldersSheetEvent, FavoriteFoldersSheetState,
};
pub use favorites_overlays::{
    FavoriteOverlayEvent, FavoriteOverlaysState, FavoriteSheet, FavoriteSheetKind,
};
pub use favorites_ui::{FavoritesUiEvent, FavoritesUiState};
pub use favorites_view::{
    favorites_view, FavoriteLite, FavoriteViewGroup, FavoritesViewRequest, FavoritesViewResponse,
    FolderLite, MembershipLite, UNFILED_GROUP_KEY,
};
pub use history_search::{HistorySearchEvent, HistorySearchState};
pub use history_overlays::{HistoryOverlay, HistoryOverlayEvent, HistoryOverlayState};
pub use input_panel_ui_state::{InputPanelUiEvent, InputPanelUiState};
pub use controls::{
    ButtonActivation, ButtonFrame, ButtonShape, ButtonSpec, ButtonState, ButtonVisualState,
    MenuConfig, MenuLayout, MenuMove, MenuState, Point, PopupAlign, PopupConfig, PopupLayout,
    PopupPlacement, PopupSide, Rect, Size, SliderConfig, SliderState, SliderTrack, SliderUpdate,
    SwitchConfig, SwitchDragUpdate, SwitchFrame, SwitchRelease, SwitchState,
};
pub use loading_words_sheet::{LoadingWordsSheetEvent, LoadingWordsSheetState};
pub use message_index::{
    message_index_entries, IndexAttachment, IndexLabels, IndexMessage, MessageIndexEntriesRequest,
    MessageIndexEntriesResponse, MessageIndexEntry, COUNT_PLACEHOLDER, NAME_PLACEHOLDER,
    PREVIEW_SOURCE_UNITS,
};
pub use message_list::{
    follow_action, preview_target, FollowAction, FollowState, ScrollPreview, VirtualWindow,
};
pub use message_share_tools::{
    MessageShareToolsEvent, MessageShareToolsState, ShareImageModeWire,
};
pub use onboarding::{
    OnboardingEvent, OnboardingImportMode, OnboardingModel, OnboardingState, OnboardingStep,
    OnboardingTheme, ThinkingAfter, ThinkingDisplayState, ThinkingDuring,
};
pub use onboarding_feedback::{OnboardingFeedbackEvent, OnboardingFeedbackState};
pub use page_layers::{PageLayersEvent, PageLayersState};
pub use path_scroll::{PathRowAnchor, PathScrollEvent, PathScrollRequest, PathScrollState};
pub use scroll_follow::{ScrollFollowEvent, ScrollFollowState};
pub use ripple::{RippleFrame, RippleSpec};
pub use row_menu_state::{RowMenuEvent, RowMenuState};
pub use reply_accumulator::{
    Citation, ReplyAccumulatorEvent, ReplyAccumulatorSnapshot, ReplyAccumulatorState,
};
pub use selection::{SelectionEvent, SelectionState};
pub use service_form_state::{ServiceFormEvent, ServiceFormState, TestStatus};
pub use settings_dialogs::{
    SettingsDialogTarget, SettingsDialogsEvent, SettingsDialogsState,
};
pub use settings_api_state::{SettingsApiEvent, SettingsApiState};
pub use settings_backup_state::{SettingsBackupEvent, SettingsBackupState};
pub use settings_feedback_state::{
    DeepLinkKeyWire, SettingsFeedbackEvent, SettingsFeedbackState,
};
pub use settings_nav::{SettingsNavEvent, SettingsNavState, SettingsPage};
pub use settings_overlays::{SettingsOverlaysEvent, SettingsOverlaysState};
pub use theme_editor_state::{
    FontSlotWire, ThemeEditTabWire, ThemeEditorEvent, ThemeEditorState, ThemeTextPaneWire,
};
pub use thinking_overrides::{
    ThinkingOverride, ThinkingOverridesEvent, ThinkingOverridesState, THINKING_OVERRIDE_LIMIT,
};
pub use wallpaper_edit_state::{WallpaperEditEvent, WallpaperEditState};
pub use share_export::{
    share_file_name, share_file_name_utf16, shared_markdown, shared_plain_text,
    ShareExportAttachment, ShareExportGroup, ShareExportMessage, ShareExportRequest,
    DEFAULT_SHARE_FILE_NAME, MAX_SHARE_FILE_NAME_UNITS,
};
pub use share_selection::{ShareSelectionEvent, ShareSelectionGroup, ShareSelectionState};
pub use shell::{ShellEvent, ShellRoute, ShellSettingsEntry, ShellState};
pub use sync_settings::{SyncField, SyncSettingsEvent, SyncSettingsState};
