//! Frozen agent-session contract planning (Round 213).
//!
//! Rust decides which tools a new conversation records in its contract: effective
//! web search (automatic route or manual switch under a supported route), image
//! generation (independent API or native adapter) and cross-chat memory. Also owns
//! the derived `officialFlash` and configured-search-API checks used by the plan.
//!
//! **Web search is no longer gated by this contract.** The `web_search` entry in
//! `enabledToolIds` is historical provenance only (what the user's settings were at
//! conversation creation); display, toggle eligibility, runtime admission and request
//! assembly are computed live in [`crate::web_search_state`] / `tool_policy` from the
//! current model, protocol, profile and switch. `image_generation` and
//! `cross_chat_memory` remain frozen and are still enforced at request time.

use crate::endpoint_rules::service_api_endpoint;
use crate::image_route::native_image_adapter;
use crate::search_route::{resolve_search_route, SearchRoute};
use crate::settings_routing::{effective_model_id, is_official_deepseek_endpoint};
use serde::Deserialize;
use serde_json::{json, Value};

pub const SCHEMA_VERSION: i32 = 1;
/// Recorded for provenance only; request-time web-search gating is live.
pub const TOOL_WEB_SEARCH: &str = "web_search";
pub const TOOL_IMAGE_GENERATION: &str = "image_generation";
pub const TOOL_CROSS_CHAT_MEMORY: &str = "cross_chat_memory";

/// The stored search API is usable only with an enabled config, a key for the
/// chosen key mode, and a valid endpoint/path for the current chat base.
pub fn search_api_configured(
    enabled: bool,
    reuse_chat_key: bool,
    chat_key_present: bool,
    encrypted_key_present: bool,
    chat_base_url: &str,
    configured_base_url: &str,
    search_path: &str,
) -> bool {
    enabled
        && if reuse_chat_key {
            chat_key_present
        } else {
            encrypted_key_present
        }
        && service_api_endpoint(chat_base_url, configured_base_url, search_path).is_some()
}

pub fn official_flash(base_url: &str, model_id: &str) -> bool {
    is_official_deepseek_endpoint(base_url)
        && effective_model_id(base_url, model_id) == "deepseek-flash"
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanInput {
    provider_id: String,
    base_url: String,
    model_id: String,
    api_style: String,
    web_search: bool,
    has_configured_search_api: bool,
    cross_chat_memory: bool,
    image_gen_enabled: bool,
    native_responses_enabled: bool,
    /// Host-supplied clock (`System.currentTimeMillis()`); the pure runtime
    /// never reads the clock itself.
    now_millis: Option<i64>,
}

pub fn plan(input_json: &str) -> Option<String> {
    let input: PlanInput = serde_json::from_str(input_json).ok()?;
    let wire_model_id = effective_model_id(&input.base_url, &input.model_id);
    let route = resolve_search_route(
        &input.base_url,
        &wire_model_id,
        &input.api_style,
        false,
        input.has_configured_search_api,
    );
    let automatic_search = route == SearchRoute::Automatic;
    let supports_web_search = route != SearchRoute::Unavailable;
    let effective_web_search = automatic_search || (supports_web_search && input.web_search);
    let native_image = native_image_adapter(
        input.native_responses_enabled,
        input.image_gen_enabled,
        &input.model_id,
        &input.api_style,
    )
    .is_some();
    let image_generation = input.image_gen_enabled || native_image;

    let mut tools = Vec::new();
    // Historical record only: do not read this bit to gate live web search.
    if effective_web_search {
        tools.push(TOOL_WEB_SEARCH);
    }
    if image_generation {
        tools.push(TOOL_IMAGE_GENERATION);
    }
    if input.cross_chat_memory {
        tools.push(TOOL_CROSS_CHAT_MEMORY);
    }
    let snapshot: Value = json!({
        "schemaVersion": SCHEMA_VERSION,
        "providerId": input.provider_id,
        "modelId": input.model_id,
        "apiStyleId": input.api_style,
        "enabledToolIds": tools,
        "createdAt": input.now_millis.unwrap_or(0),
    });
    serde_json::to_string(&snapshot).ok()
}

#[cfg(test)]
#[path = "agent_session_plan_tests.rs"]
mod tests;
