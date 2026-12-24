//! Shell state machine: navigation, search and dock state owned by Rust.
//!
//! The Compose layer renders [`ShellState`] and forwards intents as
//! [`ShellEvent`] values. This module has no Android or JNI dependency;
//! `android-bridge` exposes the same state through `NativeCore.shell*` and the
//! Kotlin `ShellController` wrapper.
//!
//! Wire format is fixed and covered by tests:
//! - states use camelCase fields (`searchMode`, `selectedSearchResultKey`, ...);
//! - events are internally tagged with `type` and camelCase variant names,
//!   for example `{"type":"openSearch","docked":true}` or
//!   `{"type":"navigate","route":"settings"}`.
//!
//! Invariants (enforced by `normalized`, checked after every event):
//! 1. `settingsEntry` is always derived from `route`.
//! 2. Search state only exists on the chat route: a non-chat route has
//!    `searchMode == false`, no reading flag, no selected key and no docked marker.
//! 3. A selected search result is always being read:
//!    `selectedSearchResultKey.is_some() => readingSearchResult`.
//! 4. Reading a result or a docked search only happens inside search mode:
//!    `(readingSearchResult || searchWasDocked) => searchMode`.
//!
//! [`ShellState::apply`] is pure: it normalizes the input, applies the event and
//! normalizes the result, so even a hand-edited state cannot escape the
//! invariants. Leaving the chat route clears search with the same semantics as
//! [`ShellEvent::ExitSearch`], including restoring the wide sidebar when the
//! finished search had been docked.

use serde::{Deserialize, Serialize};

/// Top-level destination. Wire names are snake_case strings.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum ShellRoute {
    #[default]
    Chat,
    Favorites,
    Settings,
    ImageSettings,
    ApiSettings,
}

/// Destination inside the settings host. Wire names are snake_case strings.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum ShellSettingsEntry {
    #[default]
    Root,
    ImageApi,
    ApiProfiles,
}

impl ShellRoute {
    /// The settings entry this route opens (always `Root` outside settings).
    pub const fn settings_entry(self) -> ShellSettingsEntry {
        match self {
            Self::ImageSettings => ShellSettingsEntry::ImageApi,
            Self::ApiSettings => ShellSettingsEntry::ApiProfiles,
            _ => ShellSettingsEntry::Root,
        }
    }
}

impl ShellSettingsEntry {
    /// The route that hosts this settings entry.
    pub const fn route(self) -> ShellRoute {
        match self {
            Self::Root => ShellRoute::Settings,
            Self::ImageApi => ShellRoute::ImageSettings,
            Self::ApiProfiles => ShellRoute::ApiSettings,
        }
    }
}

/// Everything `RootScreen` used to keep in local `rememberSaveable` state.
///
/// `wideSidebarVisible` and `pinnedGroupExpanded` default to `true`, matching
/// the Compose defaults. Missing JSON fields fall back to [`Default`], so older
/// snapshots keep restoring after new fields are added.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ShellState {
    pub route: ShellRoute,
    /// Always derived from `route`; carried on the wire so Kotlin does not need
    /// a second mapping table when it calls the settings composable.
    pub settings_entry: ShellSettingsEntry,
    pub search_mode: bool,
    pub reading_search_result: bool,
    pub selected_search_result_key: Option<String>,
    pub search_was_docked: bool,
    pub wide_sidebar_visible: bool,
    pub pinned_group_expanded: bool,
    /// A search result click is currently opening its conversation. Guards
    /// double taps in RootScreen while the async open is in flight; only valid
    /// while reading a selected search result.
    pub opening_search_result: bool,
}

impl Default for ShellState {
    fn default() -> Self {
        Self {
            route: ShellRoute::Chat,
            settings_entry: ShellSettingsEntry::Root,
            search_mode: false,
            reading_search_result: false,
            selected_search_result_key: None,
            search_was_docked: false,
            wide_sidebar_visible: true,
            pinned_group_expanded: true,
            opening_search_result: false,
        }
    }
}

/// One shell intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ShellEvent {
    /// Jump to a route. Leaving chat exits search (see module docs).
    Navigate { route: ShellRoute },
    /// Open settings at `entry` (default/`null` = root). `ImageApi` and
    /// `ApiProfiles` select their dedicated routes.
    OpenSettings {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        entry: Option<ShellSettingsEntry>,
    },
    OpenFavorites,
    BackToChat,
    /// Enter search from the drawer. `docked` records whether it was opened
    /// from the wide, docked sidebar; the value is replayed on exit.
    OpenSearch { docked: bool },
    /// Leave search: clear mode/reading/selection and restore the wide sidebar
    /// only when the finished search was docked.
    ExitSearch,
    /// Highlight a result and enter reading mode. Enters search on chat when
    /// called from a non-search state.
    SelectSearchResult { key: String },
    /// Query changed: drop the selection highlight and leave reading mode while
    /// staying in search.
    ClearSelectedSearchResult,
    /// Set the reading flag. `true` enters search on chat; `false` also clears
    /// the selected key so no stale highlight survives.
    SetReadingSearchResult { value: bool },
    /// Set the docked-search marker. `true` implies search mode on chat.
    SetSearchWasDocked { value: bool },
    SetWideSidebarVisible { value: bool },
    ToggleWideSidebar,
    TogglePinnedGroup,
    /// Mark an in-flight search-result open (after selecting the result).
    BeginOpenSearchResult,
    /// Clear the in-flight search-result open guard.
    FinishOpenSearchResult,
}

impl ShellState {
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
        let object: serde_json::Map<String, serde_json::Value> =
            serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    /// Serializes the snapshot in the camelCase wire shape.
    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &ShellEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ShellEvent::Navigate { route } => next.navigate_to(*route),
            ShellEvent::OpenSettings { entry } => {
                next.navigate_to(entry.unwrap_or_default().route())
            }
            ShellEvent::OpenFavorites => next.navigate_to(ShellRoute::Favorites),
            ShellEvent::BackToChat => next.navigate_to(ShellRoute::Chat),
            ShellEvent::OpenSearch { docked } => {
                next.route = ShellRoute::Chat;
                next.settings_entry = ShellSettingsEntry::Root;
                next.search_mode = true;
                next.reading_search_result = false;
                next.selected_search_result_key = None;
                next.search_was_docked = *docked;
            }
            ShellEvent::ExitSearch => next = next.exit_search(),
            ShellEvent::SelectSearchResult { key } => {
                next.route = ShellRoute::Chat;
                next.settings_entry = ShellSettingsEntry::Root;
                next.search_mode = true;
                next.selected_search_result_key = Some(key.clone());
                next.reading_search_result = true;
            }
            ShellEvent::ClearSelectedSearchResult => {
                next.reading_search_result = false;
                next.selected_search_result_key = None;
            }
            ShellEvent::SetReadingSearchResult { value } => {
                if *value {
                    next.route = ShellRoute::Chat;
                    next.settings_entry = ShellSettingsEntry::Root;
                    next.search_mode = true;
                    next.reading_search_result = true;
                } else {
                    next.reading_search_result = false;
                    next.selected_search_result_key = None;
                }
            }
            ShellEvent::SetSearchWasDocked { value } => {
                if *value {
                    next.route = ShellRoute::Chat;
                    next.settings_entry = ShellSettingsEntry::Root;
                    next.search_mode = true;
                }
                next.search_was_docked = *value;
            }
            ShellEvent::SetWideSidebarVisible { value } => next.wide_sidebar_visible = *value,
            ShellEvent::ToggleWideSidebar => {
                next.wide_sidebar_visible = !next.wide_sidebar_visible
            }
            ShellEvent::TogglePinnedGroup => {
                next.pinned_group_expanded = !next.pinned_group_expanded
            }
            ShellEvent::BeginOpenSearchResult => {
                next.opening_search_result = true;
            }
            ShellEvent::FinishOpenSearchResult => {
                next.opening_search_result = false;
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events return `Err` and
    /// leave the caller's state untouched (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ShellEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level.
    pub fn invariants_hold(&self) -> bool {
        let entry_aligned = self.settings_entry == self.route.settings_entry();
        let search_only_on_chat = self.route == ShellRoute::Chat
            || !(self.search_mode
                || self.reading_search_result
                || self.selected_search_result_key.is_some()
                || self.search_was_docked);
        let selected_is_read =
            self.selected_search_result_key.is_none() || self.reading_search_result;
        let search_context =
            (!self.reading_search_result && !self.search_was_docked) || self.search_mode;
        let opening_is_reading = !self.opening_search_result
            || (self.search_mode && self.reading_search_result);
        entry_aligned && search_only_on_chat && selected_is_read && search_context && opening_is_reading
    }

    /// Route change helper. Leaving chat exits search with [`Self::exit_search`]
    /// semantics so no search residue survives on settings/favorites.
    fn navigate_to(&mut self, route: ShellRoute) {
        if route != ShellRoute::Chat {
            *self = self.clone().exit_search();
        }
        self.route = route;
        self.settings_entry = route.settings_entry();
    }

    /// The `ExitSearch` transition, including the docked-sidebar restore.
    fn exit_search(mut self) -> Self {
        self.search_mode = false;
        self.reading_search_result = false;
        self.selected_search_result_key = None;
        self.opening_search_result = false;
        if self.search_was_docked {
            self.wide_sidebar_visible = true;
        }
        self.search_was_docked = false;
        self
    }

    /// Repairs every invariant deterministically:
    /// - `settingsEntry` follows `route`;
    /// - a non-chat route clears search like `ExitSearch`;
    /// - outside search mode the remaining search fields are cleared;
    /// - while searching, a selected key always implies reading mode.
    fn normalized(mut self) -> Self {
        self.settings_entry = self.route.settings_entry();
        if self.route != ShellRoute::Chat {
            return self.exit_search();
        }
        if !self.search_mode {
            self.reading_search_result = false;
            self.selected_search_result_key = None;
            self.search_was_docked = false;
        } else if self.selected_search_result_key.is_some() {
            self.reading_search_result = true;
        }
        if !self.search_mode || !self.reading_search_result {
            self.opening_search_result = false;
        }
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = concat!(
        r#"{"route":"chat","settingsEntry":"root","searchMode":false,"#,
        r#""readingSearchResult":false,"selectedSearchResultKey":null,"#,
        r#""searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"#
    );

    fn state(json: &str) -> ShellState {
        ShellState::restore(json).expect("valid state json")
    }

    fn apply(state: &ShellState, event: &ShellEvent) -> ShellState {
        let next = state.apply(event);
        assert!(
            next.invariants_hold(),
            "invariant broken by {event:?}: {next:?}"
        );
        next
    }

    fn all_events() -> Vec<ShellEvent> {
        vec![
            ShellEvent::Navigate {
                route: ShellRoute::Chat,
            },
            ShellEvent::Navigate {
                route: ShellRoute::Favorites,
            },
            ShellEvent::Navigate {
                route: ShellRoute::Settings,
            },
            ShellEvent::Navigate {
                route: ShellRoute::ImageSettings,
            },
            ShellEvent::Navigate {
                route: ShellRoute::ApiSettings,
            },
            ShellEvent::OpenSettings { entry: None },
            ShellEvent::OpenSettings {
                entry: Some(ShellSettingsEntry::Root),
            },
            ShellEvent::OpenSettings {
                entry: Some(ShellSettingsEntry::ImageApi),
            },
            ShellEvent::OpenSettings {
                entry: Some(ShellSettingsEntry::ApiProfiles),
            },
            ShellEvent::OpenFavorites,
            ShellEvent::BackToChat,
            ShellEvent::OpenSearch { docked: false },
            ShellEvent::OpenSearch { docked: true },
            ShellEvent::ExitSearch,
            ShellEvent::SelectSearchResult { key: "m-1".into() },
            ShellEvent::ClearSelectedSearchResult,
            ShellEvent::SetReadingSearchResult { value: true },
            ShellEvent::SetReadingSearchResult { value: false },
            ShellEvent::SetSearchWasDocked { value: true },
            ShellEvent::SetSearchWasDocked { value: false },
            ShellEvent::SetWideSidebarVisible { value: true },
            ShellEvent::SetWideSidebarVisible { value: false },
            ShellEvent::ToggleWideSidebar,
            ShellEvent::TogglePinnedGroup,
            ShellEvent::BeginOpenSearchResult,
            ShellEvent::FinishOpenSearchResult,
        ]
    }

    // ── Wire shape ────────────────────────────────────────────────────────────

    #[test]
    fn default_state_json_is_locked() {
        let default = ShellState::default();
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(state(DEFAULT_JSON), default);
        assert_eq!(default.route, ShellRoute::Chat);
        assert_eq!(default.settings_entry, ShellSettingsEntry::Root);
        // Compose defaults: the wide sidebar starts visible and pinned group open.
        assert!(default.wide_sidebar_visible);
        assert!(default.pinned_group_expanded);
        assert!(!default.search_mode);
        assert!(!default.reading_search_result);
        assert_eq!(default.selected_search_result_key, None);
        assert!(!default.search_was_docked);
        assert!(default.invariants_hold());
    }

    #[test]
    fn full_state_json_is_camel_case_and_snake_case_enums() {
        // A valid fully-populated search state: search only lives on chat.
        let value = ShellState::default()
            .apply(&ShellEvent::OpenSearch { docked: true })
            .apply(&ShellEvent::SelectSearchResult { key: "m-1".into() })
            .apply(&ShellEvent::SetWideSidebarVisible { value: false })
            .apply(&ShellEvent::TogglePinnedGroup);
        let json = value.to_json().unwrap();
        assert_eq!(
            json,
            concat!(
                r#"{"route":"chat","settingsEntry":"root","searchMode":true,"#,
                r#""readingSearchResult":true,"selectedSearchResultKey":"m-1","#,
                r#""searchWasDocked":true,"wideSidebarVisible":false,"pinnedGroupExpanded":false,"openingSearchResult":false}"#
            )
        );
        assert_eq!(ShellState::restore(&json).unwrap(), value);

        // Non-chat routes serialize snake_case names and their derived entry.
        let settings = ShellState::default().apply(&ShellEvent::OpenSettings {
            entry: Some(ShellSettingsEntry::ImageApi),
        });
        assert_eq!(
            settings.to_json().unwrap(),
            concat!(
                r#"{"route":"image_settings","settingsEntry":"image_api","searchMode":false,"#,
                r#""readingSearchResult":false,"selectedSearchResultKey":null,"#,
                r#""searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"#
            )
        );
        assert_eq!(ShellState::restore(&settings.to_json().unwrap()).unwrap(), settings);
    }

    #[test]
    fn event_json_shapes_are_locked() {
        let cases: &[(ShellEvent, &str)] = &[
            (
                ShellEvent::Navigate {
                    route: ShellRoute::Settings,
                },
                r#"{"type":"navigate","route":"settings"}"#,
            ),
            (
                ShellEvent::Navigate {
                    route: ShellRoute::ImageSettings,
                },
                r#"{"type":"navigate","route":"image_settings"}"#,
            ),
            (
                ShellEvent::Navigate {
                    route: ShellRoute::ApiSettings,
                },
                r#"{"type":"navigate","route":"api_settings"}"#,
            ),
            (
                ShellEvent::Navigate {
                    route: ShellRoute::Favorites,
                },
                r#"{"type":"navigate","route":"favorites"}"#,
            ),
            (
                ShellEvent::Navigate {
                    route: ShellRoute::Chat,
                },
                r#"{"type":"navigate","route":"chat"}"#,
            ),
            (
                ShellEvent::OpenSettings { entry: None },
                r#"{"type":"openSettings"}"#,
            ),
            (
                ShellEvent::OpenSettings {
                    entry: Some(ShellSettingsEntry::Root),
                },
                r#"{"type":"openSettings","entry":"root"}"#,
            ),
            (
                ShellEvent::OpenSettings {
                    entry: Some(ShellSettingsEntry::ImageApi),
                },
                r#"{"type":"openSettings","entry":"image_api"}"#,
            ),
            (
                ShellEvent::OpenSettings {
                    entry: Some(ShellSettingsEntry::ApiProfiles),
                },
                r#"{"type":"openSettings","entry":"api_profiles"}"#,
            ),
            (ShellEvent::OpenFavorites, r#"{"type":"openFavorites"}"#),
            (ShellEvent::BackToChat, r#"{"type":"backToChat"}"#),
            (
                ShellEvent::OpenSearch { docked: true },
                r#"{"type":"openSearch","docked":true}"#,
            ),
            (
                ShellEvent::OpenSearch { docked: false },
                r#"{"type":"openSearch","docked":false}"#,
            ),
            (ShellEvent::ExitSearch, r#"{"type":"exitSearch"}"#),
            (
                ShellEvent::SelectSearchResult { key: "m-1".into() },
                r#"{"type":"selectSearchResult","key":"m-1"}"#,
            ),
            (
                ShellEvent::ClearSelectedSearchResult,
                r#"{"type":"clearSelectedSearchResult"}"#,
            ),
            (
                ShellEvent::SetReadingSearchResult { value: true },
                r#"{"type":"setReadingSearchResult","value":true}"#,
            ),
            (
                ShellEvent::SetReadingSearchResult { value: false },
                r#"{"type":"setReadingSearchResult","value":false}"#,
            ),
            (
                ShellEvent::SetSearchWasDocked { value: true },
                r#"{"type":"setSearchWasDocked","value":true}"#,
            ),
            (
                ShellEvent::SetSearchWasDocked { value: false },
                r#"{"type":"setSearchWasDocked","value":false}"#,
            ),
            (
                ShellEvent::SetWideSidebarVisible { value: true },
                r#"{"type":"setWideSidebarVisible","value":true}"#,
            ),
            (
                ShellEvent::SetWideSidebarVisible { value: false },
                r#"{"type":"setWideSidebarVisible","value":false}"#,
            ),
            (ShellEvent::ToggleWideSidebar, r#"{"type":"toggleWideSidebar"}"#),
            (ShellEvent::TogglePinnedGroup, r#"{"type":"togglePinnedGroup"}"#),
        ];
        for (event, expected) in cases {
            assert_eq!(&serde_json::to_string(event).unwrap(), expected, "encode");
            assert_eq!(
                &serde_json::from_str::<ShellEvent>(expected).unwrap(),
                event,
                "decode"
            );
        }
    }

    #[test]
    fn event_deserialization_is_strict_about_dialect() {
        // `entry` is optional; explicit null means the same as omitting it.
        let omitted: ShellEvent = serde_json::from_str(r#"{"type":"openSettings"}"#).unwrap();
        let null: ShellEvent = serde_json::from_str(r#"{"type":"openSettings","entry":null}"#).unwrap();
        assert_eq!(omitted, ShellEvent::OpenSettings { entry: None });
        assert_eq!(null, omitted);

        // snake_case variant names and camelCase route names are not accepted.
        assert!(serde_json::from_str::<ShellEvent>(r#"{"type":"open_search","docked":true}"#).is_err());
        assert!(serde_json::from_str::<ShellEvent>(r#"{"type":"navigate","route":"imageSettings"}"#).is_err());
        // Unknown variants, missing required fields and wrong types are rejected.
        assert!(serde_json::from_str::<ShellEvent>(r#"{"type":"explode"}"#).is_err());
        assert!(serde_json::from_str::<ShellEvent>(r#"{"type":"openSearch"}"#).is_err());
        assert!(serde_json::from_str::<ShellEvent>(r#"{"type":"navigate","route":"settings","docked":true}"#).is_ok());
        assert!(serde_json::from_str::<ShellEvent>(r#"{"type":"setWideSidebarVisible","value":"yes"}"#).is_err());
        assert!(serde_json::from_str::<ShellEvent>("not json").is_err());
        assert!(serde_json::from_str::<ShellEvent>("").is_err());
    }

    // ── Route events ─────────────────────────────────────────────────────────

    #[test]
    fn navigate_sets_route_and_aligned_settings_entry() {
        let base = ShellState::default();
        let cases = [
            (ShellRoute::Chat, ShellRoute::Chat, ShellSettingsEntry::Root),
            (ShellRoute::Favorites, ShellRoute::Favorites, ShellSettingsEntry::Root),
            (ShellRoute::Settings, ShellRoute::Settings, ShellSettingsEntry::Root),
            (
                ShellRoute::ImageSettings,
                ShellRoute::ImageSettings,
                ShellSettingsEntry::ImageApi,
            ),
            (
                ShellRoute::ApiSettings,
                ShellRoute::ApiSettings,
                ShellSettingsEntry::ApiProfiles,
            ),
        ];
        for (target, route, entry) in cases {
            let next = apply(&base, &ShellEvent::Navigate { route: target });
            assert_eq!(next.route, route);
            assert_eq!(next.settings_entry, entry);
            // Navigation alone never touches sidebar / pinned preferences.
            assert!(next.wide_sidebar_visible);
            assert!(next.pinned_group_expanded);
            assert!(!next.search_mode);
        }
    }

    #[test]
    fn navigate_back_to_chat_preserves_sidebar_and_pinned_state() {
        let base = state(
            r#"{"route":"favorites","wideSidebarVisible":false,"pinnedGroupExpanded":false}"#,
        );
        let next = apply(&base, &ShellEvent::Navigate { route: ShellRoute::Chat });
        assert_eq!(next.route, ShellRoute::Chat);
        assert_eq!(next.settings_entry, ShellSettingsEntry::Root);
        assert!(!next.wide_sidebar_visible);
        assert!(!next.pinned_group_expanded);
    }

    #[test]
    fn leaving_chat_exits_search_and_restores_docked_sidebar() {
        // A docked search with the wide sidebar hidden must not leave the
        // sidebar hidden when the user jumps to settings/favorites.
        let docked = ShellState::default()
            .apply(&ShellEvent::SelectSearchResult { key: "m-9".into() })
            .apply(&ShellEvent::SetSearchWasDocked { value: true })
            .apply(&ShellEvent::SetWideSidebarVisible { value: false });
        assert!(docked.search_mode && docked.reading_search_result && docked.search_was_docked);
        assert!(!docked.wide_sidebar_visible);

        for event in [
            ShellEvent::Navigate { route: ShellRoute::Settings },
            ShellEvent::Navigate { route: ShellRoute::Favorites },
            ShellEvent::OpenFavorites,
            ShellEvent::OpenSettings { entry: Some(ShellSettingsEntry::ImageApi) },
        ] {
            let next = apply(&docked, &event);
            assert_ne!(next.route, ShellRoute::Chat);
            assert!(!next.search_mode, "{event:?}");
            assert!(!next.reading_search_result, "{event:?}");
            assert_eq!(next.selected_search_result_key, None, "{event:?}");
            assert!(!next.search_was_docked, "{event:?}");
            assert!(next.wide_sidebar_visible, "docked sidebar restored by {event:?}");
        }
    }

    #[test]
    fn leaving_chat_exits_non_docked_search_without_restoring_sidebar() {
        // The user explicitly hid the wide sidebar; a non-docked (narrow)
        // search must not bring it back.
        let narrow = ShellState::default()
            .apply(&ShellEvent::OpenSearch { docked: false })
            .apply(&ShellEvent::SetWideSidebarVisible { value: false });
        let next = apply(&narrow, &ShellEvent::OpenSettings { entry: None });
        assert_eq!(next.route, ShellRoute::Settings);
        assert!(!next.search_mode);
        assert!(!next.search_was_docked);
        assert!(!next.wide_sidebar_visible);
    }

    #[test]
    fn open_settings_selects_route_and_entry() {
        let base = ShellState::default();
        let root = apply(&base, &ShellEvent::OpenSettings { entry: None });
        assert_eq!(root.route, ShellRoute::Settings);
        assert_eq!(root.settings_entry, ShellSettingsEntry::Root);

        let root_explicit = apply(&base, &ShellEvent::OpenSettings { entry: Some(ShellSettingsEntry::Root) });
        assert_eq!(root_explicit, root);

        let image = apply(&base, &ShellEvent::OpenSettings { entry: Some(ShellSettingsEntry::ImageApi) });
        assert_eq!(image.route, ShellRoute::ImageSettings);
        assert_eq!(image.settings_entry, ShellSettingsEntry::ImageApi);

        let api = apply(&base, &ShellEvent::OpenSettings { entry: Some(ShellSettingsEntry::ApiProfiles) });
        assert_eq!(api.route, ShellRoute::ApiSettings);
        assert_eq!(api.settings_entry, ShellSettingsEntry::ApiProfiles);
    }

    #[test]
    fn open_favorites_and_back_to_chat() {
        let base = ShellState::default();
        let favorites = apply(&base, &ShellEvent::OpenFavorites);
        assert_eq!(favorites.route, ShellRoute::Favorites);
        assert_eq!(favorites.settings_entry, ShellSettingsEntry::Root);
        // Already there: idempotent, no preference bounce.
        assert_eq!(apply(&favorites, &ShellEvent::OpenFavorites), favorites);

        let chat = apply(&favorites, &ShellEvent::BackToChat);
        assert_eq!(chat.route, ShellRoute::Chat);
        assert_eq!(chat.settings_entry, ShellSettingsEntry::Root);

        // BackToChat also leaves any settings page.
        let settings = apply(&base, &ShellEvent::Navigate { route: ShellRoute::ApiSettings });
        let chat = apply(&settings, &ShellEvent::BackToChat);
        assert_eq!(chat.route, ShellRoute::Chat);
        assert_eq!(chat.settings_entry, ShellSettingsEntry::Root);
        assert!(chat.invariants_hold());
    }

    #[test]
    fn back_to_chat_on_chat_is_a_no_op_even_during_search() {
        let searching = ShellState::default().apply(&ShellEvent::OpenSearch { docked: true });
        let next = apply(&searching, &ShellEvent::BackToChat);
        assert_eq!(next, searching);
        assert!(next.search_mode);
    }

    // ── Search events ────────────────────────────────────────────────────────

    #[test]
    fn open_search_docked_sets_exact_flags() {
        let base = ShellState::default();
        let docked = apply(&base, &ShellEvent::OpenSearch { docked: true });
        assert_eq!(docked.route, ShellRoute::Chat);
        assert!(docked.search_mode);
        assert!(!docked.reading_search_result);
        assert_eq!(docked.selected_search_result_key, None);
        assert!(docked.search_was_docked);
        // Opening search never changes sidebar visibility itself.
        assert!(docked.wide_sidebar_visible);

        let narrow = apply(&base, &ShellEvent::OpenSearch { docked: false });
        assert!(narrow.search_mode);
        assert!(!narrow.reading_search_result);
        assert_eq!(narrow.selected_search_result_key, None);
        assert!(!narrow.search_was_docked);
    }

    #[test]
    fn open_search_resets_previous_reading_and_docked_marker() {
        let reading = state(
            r#"{"searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true}"#,
        );
        let next = apply(&reading, &ShellEvent::OpenSearch { docked: false });
        assert!(next.search_mode);
        assert!(!next.reading_search_result);
        assert_eq!(next.selected_search_result_key, None);
        assert!(!next.search_was_docked);
        assert!(next.wide_sidebar_visible);
    }

    #[test]
    fn open_search_from_another_route_lands_on_chat() {
        let settings = apply(&ShellState::default(), &ShellEvent::OpenSettings { entry: None });
        let next = apply(&settings, &ShellEvent::OpenSearch { docked: false });
        assert_eq!(next.route, ShellRoute::Chat);
        assert_eq!(next.settings_entry, ShellSettingsEntry::Root);
        assert!(next.search_mode);
        assert!(next.invariants_hold());
    }

    #[test]
    fn select_search_result_sets_key_and_reading() {
        let base = ShellState::default();
        let selected = apply(&base, &ShellEvent::SelectSearchResult { key: "m-42".into() });
        assert_eq!(selected.route, ShellRoute::Chat);
        assert!(selected.search_mode);
        assert!(selected.reading_search_result);
        assert_eq!(selected.selected_search_result_key.as_deref(), Some("m-42"));
        assert!(!selected.search_was_docked);

        // Replacing the selection keeps search mode and the docked marker.
        let docked = apply(
            &apply(&base, &ShellEvent::OpenSearch { docked: true }),
            &ShellEvent::SelectSearchResult { key: "m-7".into() },
        );
        assert!(docked.search_was_docked);
        assert!(docked.wide_sidebar_visible);
        let replaced = apply(&docked, &ShellEvent::SelectSearchResult { key: "m-8".into() });
        assert_eq!(replaced.selected_search_result_key.as_deref(), Some("m-8"));
        assert!(replaced.reading_search_result);
        assert!(replaced.search_was_docked);
    }

    #[test]
    fn select_search_result_from_other_route_enters_search_on_chat() {
        let favorites = apply(&ShellState::default(), &ShellEvent::OpenFavorites);
        let next = apply(&favorites, &ShellEvent::SelectSearchResult { key: "m-1".into() });
        assert_eq!(next.route, ShellRoute::Chat);
        assert!(next.search_mode && next.reading_search_result);
        assert_eq!(next.selected_search_result_key.as_deref(), Some("m-1"));
    }

    #[test]
    fn clear_selected_search_result_drops_highlight_and_reading_but_keeps_search() {
        let reading = ShellState::default()
            .apply(&ShellEvent::OpenSearch { docked: true })
            .apply(&ShellEvent::SelectSearchResult { key: "m-1".into() });
        let cleared = apply(&reading, &ShellEvent::ClearSelectedSearchResult);
        assert!(cleared.search_mode);
        assert!(!cleared.reading_search_result);
        assert_eq!(cleared.selected_search_result_key, None);
        // Typing a new query keeps the docked marker: exiting still restores.
        assert!(cleared.search_was_docked);
        // Idempotent.
        assert_eq!(apply(&cleared, &ShellEvent::ClearSelectedSearchResult), cleared);
    }

    #[test]
    fn exit_search_restores_wide_sidebar_only_when_search_was_docked() {
        // Docked search with the sidebar hidden: exit restores it.
        let docked_hidden = ShellState::default()
            .apply(&ShellEvent::OpenSearch { docked: true })
            .apply(&ShellEvent::SetWideSidebarVisible { value: false });
        assert!(!docked_hidden.wide_sidebar_visible);
        let exited = apply(&docked_hidden, &ShellEvent::ExitSearch);
        assert!(!exited.search_mode);
        assert!(!exited.reading_search_result);
        assert_eq!(exited.selected_search_result_key, None);
        assert!(!exited.search_was_docked);
        assert!(exited.wide_sidebar_visible, "docked sidebar must be restored");
        assert_eq!(exited.route, ShellRoute::Chat);

        // Non-docked search: visibility is left exactly as the user set it.
        let narrow_hidden = ShellState::default()
            .apply(&ShellEvent::OpenSearch { docked: false })
            .apply(&ShellEvent::SetWideSidebarVisible { value: false });
        let exited = apply(&narrow_hidden, &ShellEvent::ExitSearch);
        assert!(!exited.wide_sidebar_visible, "non-docked search must not reveal sidebar");
        assert!(!exited.search_mode);
        assert!(!exited.search_was_docked);
    }

    #[test]
    fn exit_search_clears_reading_selection_and_is_idempotent() {
        let reading = ShellState::default()
            .apply(&ShellEvent::OpenSearch { docked: true })
            .apply(&ShellEvent::SelectSearchResult { key: "m-1".into() });
        let once = apply(&reading, &ShellEvent::ExitSearch);
        assert!(!once.search_mode);
        assert!(!once.reading_search_result);
        assert_eq!(once.selected_search_result_key, None);
        assert!(!once.search_was_docked);
        assert!(once.wide_sidebar_visible);
        assert_eq!(apply(&once, &ShellEvent::ExitSearch), once);

        // Exiting search outside search mode changes nothing.
        let base = ShellState::default();
        assert_eq!(apply(&base, &ShellEvent::ExitSearch), base);
    }

    #[test]
    fn set_reading_search_result_true_enters_search_context() {
        let base = ShellState::default().apply(&ShellEvent::SetWideSidebarVisible { value: false });
        let next = apply(&base, &ShellEvent::SetReadingSearchResult { value: true });
        assert_eq!(next.route, ShellRoute::Chat);
        assert!(next.search_mode);
        assert!(next.reading_search_result);
        assert_eq!(next.selected_search_result_key, None);
        assert!(!next.search_was_docked);
        assert!(!next.wide_sidebar_visible);

        // A selected result: true just (re)asserts reading, key survives.
        let selected = ShellState::default().apply(&ShellEvent::SelectSearchResult { key: "m-1".into() });
        let next = apply(&selected, &ShellEvent::SetReadingSearchResult { value: true });
        assert_eq!(next.selected_search_result_key.as_deref(), Some("m-1"));
        assert!(next.reading_search_result);
    }

    #[test]
    fn set_reading_search_result_false_clears_selection_but_keeps_search_mode() {
        let reading = ShellState::default()
            .apply(&ShellEvent::OpenSearch { docked: true })
            .apply(&ShellEvent::SelectSearchResult { key: "m-1".into() });
        let next = apply(&reading, &ShellEvent::SetReadingSearchResult { value: false });
        assert!(next.search_mode);
        assert!(!next.reading_search_result);
        assert_eq!(next.selected_search_result_key, None);
        assert!(next.search_was_docked);

        // Already false: no-op.
        let base = ShellState::default();
        assert_eq!(apply(&base, &ShellEvent::SetReadingSearchResult { value: false }), base);
    }

    #[test]
    fn set_search_was_docked_true_implies_search_mode_on_chat() {
        let base = ShellState::default().apply(&ShellEvent::SetWideSidebarVisible { value: false });
        let next = apply(&base, &ShellEvent::SetSearchWasDocked { value: true });
        assert_eq!(next.route, ShellRoute::Chat);
        assert!(next.search_mode);
        assert!(next.search_was_docked);
        assert!(!next.reading_search_result);
        assert_eq!(next.selected_search_result_key, None);
        assert!(!next.wide_sidebar_visible);
        // The marker is honored by exit: the sidebar is restored.
        let exited = apply(&next, &ShellEvent::ExitSearch);
        assert!(exited.wide_sidebar_visible);
        assert!(!exited.search_was_docked);
    }

    #[test]
    fn set_search_was_docked_false_only_clears_the_marker() {
        let docked = ShellState::default()
            .apply(&ShellEvent::OpenSearch { docked: true })
            .apply(&ShellEvent::SetWideSidebarVisible { value: false });
        let next = apply(&docked, &ShellEvent::SetSearchWasDocked { value: false });
        assert!(next.search_mode);
        assert!(!next.search_was_docked);
        assert!(!next.wide_sidebar_visible);
        // No marker means exit leaves the hidden sidebar hidden.
        let exited = apply(&next, &ShellEvent::ExitSearch);
        assert!(!exited.wide_sidebar_visible);
    }

    #[test]
    fn set_search_was_docked_true_from_another_route_enters_search_on_chat() {
        let settings = apply(&ShellState::default(), &ShellEvent::OpenSettings { entry: None });
        let next = apply(&settings, &ShellEvent::SetSearchWasDocked { value: true });
        assert_eq!(next.route, ShellRoute::Chat);
        assert_eq!(next.settings_entry, ShellSettingsEntry::Root);
        assert!(next.search_mode && next.search_was_docked);
    }

    // ── Preference toggles ───────────────────────────────────────────────────

    #[test]
    fn wide_sidebar_visibility_is_explicit_and_toggleable() {
        let base = ShellState::default();
        assert!(base.wide_sidebar_visible);

        let hidden = apply(&base, &ShellEvent::SetWideSidebarVisible { value: false });
        assert!(!hidden.wide_sidebar_visible);
        assert!(hidden.pinned_group_expanded, "unrelated preference untouched");

        let shown = apply(&hidden, &ShellEvent::SetWideSidebarVisible { value: true });
        assert!(shown.wide_sidebar_visible);

        let toggled = apply(&shown, &ShellEvent::ToggleWideSidebar);
        assert!(!toggled.wide_sidebar_visible);
        let toggled = apply(&toggled, &ShellEvent::ToggleWideSidebar);
        assert!(toggled.wide_sidebar_visible);

        // Toggling is independent from search flags in both directions.
        let searching = apply(&base, &ShellEvent::OpenSearch { docked: true });
        let toggled = apply(&searching, &ShellEvent::ToggleWideSidebar);
        assert_eq!(toggled.search_mode, searching.search_mode);
        assert_eq!(toggled.search_was_docked, searching.search_was_docked);
        assert_eq!(toggled.wide_sidebar_visible, !searching.wide_sidebar_visible);
    }

    #[test]
    fn pinned_group_toggle_flips_only_that_flag() {
        let base = ShellState::default();
        assert!(base.pinned_group_expanded);
        let collapsed = apply(&base, &ShellEvent::TogglePinnedGroup);
        assert!(!collapsed.pinned_group_expanded);
        assert!(collapsed.wide_sidebar_visible);
        let expanded = apply(&collapsed, &ShellEvent::TogglePinnedGroup);
        assert!(expanded.pinned_group_expanded);
        assert_eq!(expanded, base);

        // Search transitions and route changes must not reset the group state.
        let collapsed = apply(&base, &ShellEvent::TogglePinnedGroup);
        let searching = apply(&collapsed, &ShellEvent::OpenSearch { docked: false });
        assert!(!searching.pinned_group_expanded);
        let settings = apply(&searching, &ShellEvent::OpenSettings { entry: None });
        assert!(!settings.pinned_group_expanded);
        let back = apply(&settings, &ShellEvent::BackToChat);
        assert!(!back.pinned_group_expanded);
        assert_eq!(back, collapsed);
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    #[test]
    fn restore_fills_missing_fields_from_default() {
        assert_eq!(ShellState::restore("").unwrap(), ShellState::default());
        assert_eq!(ShellState::restore("  \n\t").unwrap(), ShellState::default());

        // Only `route` is supplied: everything else defaults, entry is derived.
        let settings = state(r#"{"route":"image_settings"}"#);
        assert_eq!(settings.route, ShellRoute::ImageSettings);
        assert_eq!(settings.settings_entry, ShellSettingsEntry::ImageApi);
        assert!(settings.wide_sidebar_visible);
        assert!(settings.pinned_group_expanded);
        assert!(!settings.search_mode);

        // Only `searchMode` is supplied: search on chat, other flags default.
        let search = state(r#"{"searchMode":true}"#);
        assert_eq!(search.route, ShellRoute::Chat);
        assert!(search.search_mode);
        assert!(!search.reading_search_result);
        assert_eq!(search.selected_search_result_key, None);

        let pinned = state(r#"{"wideSidebarVisible":false,"pinnedGroupExpanded":false}"#);
        assert!(!pinned.wide_sidebar_visible);
        assert!(!pinned.pinned_group_expanded);
        assert!(pinned.invariants_hold());
    }

    #[test]
    fn restore_roundtrips_and_ignores_unknown_fields() {
        let state = ShellState::default()
            .apply(&ShellEvent::OpenSettings { entry: Some(ShellSettingsEntry::ApiProfiles) })
            .apply(&ShellEvent::TogglePinnedGroup);
        let json = state.to_json().unwrap();
        assert_eq!(ShellState::restore(&json).unwrap(), state);
        let future = json.replace("{", r#"{"futureField":{"nested":true},"#);
        assert_eq!(ShellState::restore(&future).unwrap(), state);
    }

    #[test]
    fn restore_rejects_malformed_or_unknown_values() {
        assert!(ShellState::restore("not json").is_err());
        assert!(ShellState::restore("{").is_err());
        assert!(ShellState::restore("[]").is_err());
        assert!(ShellState::restore("null").is_err());
        assert!(ShellState::restore(r#"{"route":"nowhere"}"#).is_err());
        assert!(ShellState::restore(r#"{"settingsEntry":"bogus"}"#).is_err());
        assert!(ShellState::restore(r#"{"searchMode":"yes"}"#).is_err());
        assert!(ShellState::restore(r#"{"wideSidebarVisible":1}"#).is_err());
        assert!(ShellState::restore(r#"{"selectedSearchResultKey":7}"#).is_err());
    }

    #[test]
    fn restore_repairs_inconsistent_snapshots() {
        // settingsEntry does not match route: route wins.
        let fixed = state(r#"{"route":"api_settings","settingsEntry":"image_api"}"#);
        assert_eq!(fixed.settings_entry, ShellSettingsEntry::ApiProfiles);
        let fixed = state(r#"{"route":"chat","settingsEntry":"api_profiles"}"#);
        assert_eq!(fixed.settings_entry, ShellSettingsEntry::Root);

        // Search residue on a non-chat route is cleared; a docked search
        // restores the wide sidebar and a non-docked one does not.
        let fixed = state(
            r#"{"route":"settings","searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false}"#,
        );
        assert_eq!(fixed.route, ShellRoute::Settings);
        assert!(!fixed.search_mode && !fixed.reading_search_result);
        assert_eq!(fixed.selected_search_result_key, None);
        assert!(!fixed.search_was_docked);
        assert!(fixed.wide_sidebar_visible);

        let fixed = state(
            r#"{"route":"favorites","searchMode":true,"searchWasDocked":false,"wideSidebarVisible":false}"#,
        );
        assert!(!fixed.search_mode);
        assert!(!fixed.wide_sidebar_visible);

        // A selected key while reading is false is repaired to "reading".
        let fixed = state(r#"{"searchMode":true,"selectedSearchResultKey":"m-1"}"#);
        assert!(fixed.reading_search_result);
        assert_eq!(fixed.selected_search_result_key.as_deref(), Some("m-1"));
        assert!(fixed.invariants_hold());

        // Search fields without searchMode are cleared.
        let fixed = state(
            r#"{"readingSearchResult":true,"selectedSearchResultKey":"m-1","searchWasDocked":true,"wideSidebarVisible":false}"#,
        );
        assert!(!fixed.search_mode && !fixed.reading_search_result);
        assert_eq!(fixed.selected_search_result_key, None);
        assert!(!fixed.search_was_docked);
        assert!(!fixed.wide_sidebar_visible);
    }

    #[test]
    fn normalization_repairs_every_raw_combination() {
        let routes = [
            ShellRoute::Chat,
            ShellRoute::Favorites,
            ShellRoute::Settings,
            ShellRoute::ImageSettings,
            ShellRoute::ApiSettings,
        ];
        let entries = [
            ShellSettingsEntry::Root,
            ShellSettingsEntry::ImageApi,
            ShellSettingsEntry::ApiProfiles,
        ];
        let keys = [None, Some("m-1".to_string()), Some(String::new())];
        let mut checked = 0usize;
        for route in routes {
            for entry in entries {
                for search_mode in [false, true] {
                    for reading in [false, true] {
                        for key in &keys {
                            for docked in [false, true] {
                                for wide in [false, true] {
                                    for pinned in [false, true] {
                                        let raw = ShellState {
                                            route,
                                            settings_entry: entry,
                                            search_mode,
                                            reading_search_result: reading,
                                            selected_search_result_key: key.clone(),
                                            search_was_docked: docked,
                                            wide_sidebar_visible: wide,
                                            pinned_group_expanded: pinned,
                                            opening_search_result: false,
                                        };
                                        let fixed = raw.clone().normalized();
                                        assert!(
                                            fixed.invariants_hold(),
                                            "normalized state breaks invariant: {raw:?} -> {fixed:?}"
                                        );
                                        // Normalization is idempotent and JSON-restorable.
                                        assert_eq!(fixed.clone().normalized(), fixed);
                                        assert_eq!(
                                            ShellState::restore(&fixed.to_json().unwrap()).unwrap(),
                                            fixed
                                        );
                                        // Pinned preference is never touched by repair.
                                        assert_eq!(fixed.pinned_group_expanded, pinned);
                                        checked += 1;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assert_eq!(checked, 5 * 3 * 2 * 2 * 3 * 2 * 2 * 2);
    }

    // ── Error handling and closure ───────────────────────────────────────────

    #[test]
    fn apply_json_rejects_malformed_events_without_side_effects() {
        let base = ShellState::default().apply(&ShellEvent::OpenSearch { docked: true });
        for bad in [
            "",
            "not json",
            "{}",
            r#"{"type":"explode"}"#,
            r#"{"type":"navigate"}"#,
            r#"{"type":"navigate","route":"nowhere"}"#,
            r#"{"type":"openSearch"}"#,
            r#"{"type":"openSearch","docked":"yes"}"#,
            r#"{"type":"selectSearchResult"}"#,
            r#"{"type":"setWideSidebarVisible","value":1}"#,
        ] {
            assert!(base.apply_json(bad).is_err(), "expected rejection for {bad}");
        }
        // The caller's state is untouched by failed parses.
        assert_eq!(base, ShellState::default().apply(&ShellEvent::OpenSearch { docked: true }));
        // Valid round trip through the JSON API.
        let next = base.apply_json(r#"{"type":"exitSearch"}"#).unwrap();
        assert!(!next.search_mode);
    }

    #[test]
    fn reachable_state_space_is_closed_under_every_event() {
        // Exhaustive closure: every state reachable from Default by any sequence
        // of events keeps all invariants, and every event from it is in the set.
        let events = all_events();
        let mut seen = vec![ShellState::default()];
        let mut index = 0;
        while index < seen.len() {
            let current = seen[index].clone();
            assert!(current.invariants_hold(), "unreachable invariant: {current:?}");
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
        // Sanity: the closure explores more than the four obvious toggles.
        assert!(seen.len() >= 40, "state space suspiciously small: {}", seen.len());
        // Every reachable state survives a save/restore round trip unchanged.
        for state in &seen {
            let restored = ShellState::restore(&state.to_json().unwrap()).unwrap();
            assert_eq!(&restored, state);
        }
    }

    #[test]
    fn opening_search_result_guard_lives_only_while_reading_selected_hit() {
        let base = ShellState::default();
        // Not reading a result: begin is ignored by normalization.
        let early = apply(&base, &ShellEvent::BeginOpenSearchResult);
        assert!(!early.opening_search_result);

        let selected = apply(&base, &ShellEvent::SelectSearchResult { key: "m-1".into() });
        let opening = apply(&selected, &ShellEvent::BeginOpenSearchResult);
        assert!(opening.opening_search_result);
        assert!(opening.to_json().unwrap().contains(r#""openingSearchResult":true"#));
        // Idempotent begin, finish clears, finish is idempotent.
        assert_eq!(apply(&opening, &ShellEvent::BeginOpenSearchResult), opening);
        let finished = apply(&opening, &ShellEvent::FinishOpenSearchResult);
        assert!(!finished.opening_search_result);
        assert_eq!(finished, selected);
        assert_eq!(apply(&finished, &ShellEvent::FinishOpenSearchResult), finished);

        // Query change / leaving reading / exit search clear the in-flight guard.
        let reopened = apply(&opening, &ShellEvent::BeginOpenSearchResult);
        assert!(!apply(&reopened, &ShellEvent::ClearSelectedSearchResult).opening_search_result);
        assert!(!apply(&reopened, &ShellEvent::SetReadingSearchResult { value: false }).opening_search_result);
        assert!(!apply(&reopened, &ShellEvent::ExitSearch).opening_search_result);
        assert!(!apply(&reopened, &ShellEvent::Navigate { route: ShellRoute::Favorites }).opening_search_result);

        // Restore clears a stale guard unless still reading the selected hit.
        let raw = r#"{"searchMode":true,"readingSearchResult":false,"openingSearchResult":true}"#;
        assert!(!state(raw).opening_search_result);
        let valid = r#"{"searchMode":true,"readingSearchResult":true,"selectedSearchResultKey":"k","openingSearchResult":true}"#;
        assert!(state(valid).opening_search_result);
        // Unknown/missing fields default cleanly.
        assert!(!state("{}").opening_search_result);
    }
}
