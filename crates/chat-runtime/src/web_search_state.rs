//! Effective web-search state for UI and request assembly (Round 215, live controls).
//!
//! Rust combines the resolved search route, automatic-search eligibility, profile
//! switch ownership and the manual toggle into one **live** decision: the state is
//! recomputed from the current model / protocol / profile / switch every time, so a
//! toggle takes effect on the very next turn. The frozen agent-session contract no
//! longer participates in web-search gating; `snapshotAllowsWebSearch` is still
//! accepted for wire compatibility and ignored. (`image_generation` /
//! `cross_chat_memory` remain frozen and are gated elsewhere.)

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
    /// Legacy frozen-session flag kept for wire compatibility; ignored on purpose.
    #[allow(dead_code)]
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
    // Web search is a live control: the frozen snapshot neither enables nor blocks it.
    let automatic = route == SearchRoute::Automatic;
    let supports = route != SearchRoute::Unavailable;
    // Keep the profile-ownership rule: a request bound to another profile must not
    // pick up this profile's manual switch mid-stream.
    let live_switch = input.active_profile_id == input.route_profile_id && input.manual_switch;
    let effective = automatic || (supports && live_switch);
    let can_toggle = supports && !automatic;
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
