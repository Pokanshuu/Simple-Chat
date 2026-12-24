//! Root page-layer mount lifecycle owned by Rust (the 25th stateful UI registry).
//!
//! `RootScreen` keeps the chat page composed permanently and mounts the
//! Settings/Favorites overlay layers lazily, warming them while chat is idle
//! so the first open is not a cold composition. Those flags were four Compose
//! fields:
//!
//! - `overlayShowing` — an overlay route is currently presented;
//! - `overlayIsFavorites` — which overlay is presented (last presented when
//!   hidden, since the old close path only cleared `overlayShowing`);
//! - `settingsMounted` — the Settings layer has been composed at least once;
//! - `favoritesMounted` — the Favorites layer has been composed at least once.
//!
//! Rust owns the flags; Compose still runs the `overlayProgress` `Animatable`,
//! z-order/translation layers, `SaveableStateHolder` page states and the
//! delayed warm-up effect (350 ms after first chat frame, +120 ms for
//! favorites), calling the semantic events below.
//!
//! Wire default:
//! `{"overlayShowing":false,"overlayIsFavorites":false,"settingsMounted":false,"favoritesMounted":false}`.
//! Events: `initialize{route}` (initial flags for a restored/startup route),
//! `openOverlay{route}` (non-chat route: presents that overlay and marks its
//! layer mounted; `chat` is ignored), `closeOverlay` (hide; keeps the last
//! overlay kind and mount flags, like the old effect), `warmSettings` (mount
//! Settings only while no overlay is showing), `warmFavorites` (mount
//! Favorites), `reset`/`close` (defaults). Restore applies the same mount
//! guarantees, ignores unknown fields, treats blank input as defaults and
//! rejects wrong types / unknown routes / non-object JSON.

use crate::shell::ShellRoute;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct PageLayersState {
    pub overlay_showing: bool,
    pub overlay_is_favorites: bool,
    pub settings_mounted: bool,
    pub favorites_mounted: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum PageLayersEvent {
    Initialize {
        route: ShellRoute,
    },
    OpenOverlay {
        route: ShellRoute,
    },
    CloseOverlay,
    WarmSettings,
    WarmFavorites,
    Reset,
    Close,
}

impl PageLayersState {
    fn for_route(route: ShellRoute) -> Self {
        match route {
            ShellRoute::Chat => Self::default(),
            ShellRoute::Favorites => Self {
                overlay_showing: true,
                overlay_is_favorites: true,
                settings_mounted: false,
                favorites_mounted: true,
            },
            ShellRoute::Settings | ShellRoute::ImageSettings | ShellRoute::ApiSettings => Self {
                overlay_showing: true,
                overlay_is_favorites: false,
                settings_mounted: true,
                favorites_mounted: false,
            },
        }
    }

    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn apply(&self, event: &PageLayersEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            PageLayersEvent::Initialize { route } => return Self::for_route(*route),
            PageLayersEvent::OpenOverlay { route } => match route {
                ShellRoute::Chat => {}
                ShellRoute::Favorites => {
                    next.overlay_showing = true;
                    next.overlay_is_favorites = true;
                    next.favorites_mounted = true;
                }
                ShellRoute::Settings | ShellRoute::ImageSettings | ShellRoute::ApiSettings => {
                    next.overlay_showing = true;
                    next.overlay_is_favorites = false;
                    next.settings_mounted = true;
                }
            },
            PageLayersEvent::CloseOverlay => {
                next.overlay_showing = false;
            }
            PageLayersEvent::WarmSettings => {
                if !next.overlay_showing {
                    next.settings_mounted = true;
                }
            }
            PageLayersEvent::WarmFavorites => {
                next.favorites_mounted = true;
            }
            PageLayersEvent::Reset | PageLayersEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: PageLayersEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        if self.overlay_showing {
            if self.overlay_is_favorites {
                self.favorites_mounted = true;
            } else {
                self.settings_mounted = true;
            }
        }
        self
    }

    pub fn invariants_hold(&self) -> bool {
        !self.overlay_showing
            || (self.overlay_is_favorites && self.favorites_mounted)
            || (!self.overlay_is_favorites && self.settings_mounted)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str =
        r#"{"overlayShowing":false,"overlayIsFavorites":false,"settingsMounted":false,"favoritesMounted":false}"#;

    fn apply(state: &PageLayersState, value: serde_json::Value) -> PageLayersState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_initial_routes_match_legacy_startup_flags() {
        let default = PageLayersState::default();
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert!(default.invariants_hold());

        let chat = apply(&default, json!({"type":"initialize","route":"chat"}));
        assert_eq!(chat, default);
        let settings = apply(&default, json!({"type":"initialize","route":"settings"}));
        assert_eq!(
            settings.to_json().unwrap(),
            r#"{"overlayShowing":true,"overlayIsFavorites":false,"settingsMounted":true,"favoritesMounted":false}"#
        );
        for route in ["image_settings", "api_settings"] {
            let state = apply(&default, json!({"type":"initialize","route":route}));
            assert!(state.overlay_showing && !state.overlay_is_favorites && state.settings_mounted);
            assert!(!state.favorites_mounted);
        }
        let favorites = apply(&default, json!({"type":"initialize","route":"favorites"}));
        assert_eq!(
            favorites.to_json().unwrap(),
            r#"{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":true}"#
        );
    }

    #[test]
    fn opening_overlays_marks_their_layer_mounted_and_switches_kind() {
        let state = apply(&PageLayersState::default(), json!({"type":"openOverlay","route":"settings"}));
        assert!(state.overlay_showing && !state.overlay_is_favorites);
        assert!(state.settings_mounted && !state.favorites_mounted);

        let favorites = apply(&state, json!({"type":"openOverlay","route":"favorites"}));
        assert!(favorites.overlay_showing && favorites.overlay_is_favorites);
        assert!(favorites.settings_mounted && favorites.favorites_mounted);

        let back_to_settings = apply(&favorites, json!({"type":"openOverlay","route":"image_settings"}));
        assert!(back_to_settings.overlay_showing && !back_to_settings.overlay_is_favorites);
        assert!(back_to_settings.settings_mounted && back_to_settings.favorites_mounted);

        // Chat is not an overlay: opening it leaves state untouched.
        assert_eq!(apply(&back_to_settings, json!({"type":"openOverlay","route":"chat"})), back_to_settings);
    }

    #[test]
    fn closing_overlay_hides_but_keeps_last_kind_and_mount_flags() {
        let open = apply(
            &apply(&PageLayersState::default(), json!({"type":"openOverlay","route":"favorites"})),
            json!({"type":"closeOverlay"}),
        );
        assert!(!open.overlay_showing);
        // Old effect only cleared overlayShowing; last overlay kind stays Favorites.
        assert!(open.overlay_is_favorites && open.favorites_mounted);
        assert!(!open.settings_mounted);
        assert_eq!(
            open.to_json().unwrap(),
            r#"{"overlayShowing":false,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":true}"#
        );
        // Closing again is a no-op; reopening settings updates kind + mount.
        assert_eq!(apply(&open, json!({"type":"closeOverlay"})), open);
        let reopened = apply(&open, json!({"type":"openOverlay","route":"api_settings"}));
        assert!(reopened.overlay_showing && !reopened.overlay_is_favorites);
        assert!(reopened.settings_mounted && reopened.favorites_mounted);
    }

    #[test]
    fn warm_up_mounts_layers_with_showing_guard_and_reset_clears() {
        let base = PageLayersState::default();
        // While an overlay is showing, warmSettings is ignored.
        let open = apply(&base, json!({"type":"openOverlay","route":"settings"}));
        let hidden = apply(&open, json!({"type":"closeOverlay"}));
        // settings already mounted from open; reset then warm from chat state.
        let fresh = apply(&hidden, json!({"type":"reset"}));
        assert_eq!(fresh, base);
        let warmed = apply(&fresh, json!({"type":"warmSettings"}));
        assert!(warmed.settings_mounted && !warmed.favorites_mounted);
        let both = apply(&warmed, json!({"type":"warmFavorites"}));
        assert!(both.settings_mounted && both.favorites_mounted);
        // warmSettings during showing is ignored even if not yet mounted.
        let fav_open = apply(&base, json!({"type":"openOverlay","route":"favorites"}));
        let guarded = apply(&fav_open, json!({"type":"warmSettings"}));
        assert!(!guarded.settings_mounted);
        // Reset/close clear all four flags idempotently.
        for kind in ["reset", "close"] {
            let cleared = apply(&both, json!({"type": kind}));
            assert_eq!(cleared, PageLayersState::default());
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&PageLayersState::default(), json!({"type":"openOverlay","route":"favorites"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"initialize"}"#,
            r#"{"type":"openOverlay"}"#,
            r#"{"type":"openOverlay","route":"nowhere"}"#,
            r#"{"type":"initialize","route":7}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; closeOverlay keeps state.
        let next = apply(&state, json!({"type":"closeOverlay","future":1}));
        assert!(!next.overlay_showing && next.overlay_is_favorites);
        let unknown = state.apply_json(r#"{"type":"warmFavorites","future":1}"#).unwrap();
        assert_eq!(unknown, state);
    }

    #[test]
    fn restore_normalizes_mount_guarantees_and_rejects_bad_shapes() {
        assert_eq!(PageLayersState::restore("  ").unwrap(), PageLayersState::default());
        assert_eq!(PageLayersState::restore("{}").unwrap(), PageLayersState::default());
        assert_eq!(PageLayersState::restore(DEFAULT_JSON).unwrap(), PageLayersState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"overlayShowing":"yes"}"#,
            r#"{"favoritesMounted":1}"#,
        ] {
            assert!(PageLayersState::restore(bad).is_err(), "should reject {bad}");
        }
        // Showing overlay but missing its mount flag: restored state guarantees it.
        let favorites = PageLayersState::restore(
            r#"{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":false,"future":1}"#,
        )
        .unwrap();
        assert!(favorites.overlay_showing && favorites.favorites_mounted);
        assert!(!favorites.settings_mounted);
        let settings = PageLayersState::restore(
            r#"{"overlayShowing":true,"overlayIsFavorites":false,"settingsMounted":false,"favoritesMounted":true}"#,
        )
        .unwrap();
        assert!(settings.settings_mounted && settings.favorites_mounted);
        assert!(!settings.overlay_is_favorites);

        // Hidden state preserves the last overlay kind and mounts as-is.
        let hidden = PageLayersState::restore(
            r#"{"overlayShowing":false,"overlayIsFavorites":true,"settingsMounted":true,"favoritesMounted":false}"#,
        )
        .unwrap();
        assert!(!hidden.overlay_showing && hidden.overlay_is_favorites);
        assert!(hidden.settings_mounted && !hidden.favorites_mounted);
        assert!(hidden.invariants_hold());
    }
}
