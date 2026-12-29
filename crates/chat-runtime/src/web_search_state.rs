//! Effective web-search state for UI and request assembly (Round 215).
//!
//! Rust combines the resolved search route, automatic-search eligibility,
//! frozen-session contract, profile switch ownership and manual toggle into one
//! snapshot-aware decision.

use crate::search_route::{resolve_search_route, SearchRoute};
use crate::settings_routing::effective_model_id;
use serde::{Deserialize, Serialize};
use serde_json::json;

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlannerInput {
    base_url: String,
    model_id: String,
    api_style: String,
    has_configured_search_api: bool,
    manual_switch: bool,
    active_profile_id: String,
    route_profile_id: String,
    snapshot_allows_web_search: Option<bool>,
}

/// Typed effective web-search state; the wire JSON keeps the old camelCase keys.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WebSearchState {
    pub automatic: bool,
    pub supports: bool,
    pub live_switch: bool,
    pub effective: bool,
    pub can_toggle: bool,
}

pub fn plan_state(input_json: &str) -> Option<WebSearchState> {
    let input: PlannerInput = serde_json::from_str(input_json).ok()?;
    let wire_model_id = effective_model_id(&input.base_url, &input.model_id);
    let route = resolve_search_route(
        &input.base_url,
        &wire_model_id,
        &input.api_style,
        false,
        input.has_configured_search_api,
    );
    let tools_frozen = input.snapshot_allows_web_search.is_some();
    let automatic =
        input.snapshot_allows_web_search != Some(false) && route == SearchRoute::Automatic;
    let supports = route != SearchRoute::Unavailable;
    let live_switch = input
        .snapshot_allows_web_search
        .unwrap_or(input.active_profile_id == input.route_profile_id && input.manual_switch);
    let effective = automatic || (supports && live_switch);
    let can_toggle = supports && !automatic && !tools_frozen;
    Some(WebSearchState {
        automatic,
        supports,
        live_switch,
        effective,
        can_toggle,
    })
}

pub fn plan(input_json: &str) -> Option<String> {
    let state = plan_state(input_json)?;
    serde_json::to_string(&json!({
        "automatic": state.automatic,
        "supports": state.supports,
        "liveSwitch": state.live_switch,
        "effective": state.effective,
        "canToggle": state.can_toggle,
    }))
    .ok()
}

#[cfg(test)]
#[path = "web_search_state_tests.rs"]
mod tests;
