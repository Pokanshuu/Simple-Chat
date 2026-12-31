//! Search-route resolution and OpenAI search-model rules (Round 212).

use crate::settings_routing::{is_official_deepseek_endpoint, is_official_openai_endpoint};

const DEEPSEEK_FLASH: &str = "deepseek-flash";
const RESPONSES_SEARCH_MODELS: [&str; 19] = [
    "chat-latest",
    "gpt-5.1",
    "gpt-5.2",
    "gpt-5.2-pro",
    "gpt-5.4",
    "gpt-5.4-mini",
    "gpt-5.4-pro",
    "gpt-5.5",
    "gpt-5.5-pro",
    "gpt-5.6-sol",
    "gpt-5.6-terra",
    "gpt-5.6-luna",
    "gpt-6-astra",
    "gpt-6-sol",
    "gpt-6-luna",
    "gpt-6.1-sol",
    "gpt-6.1-terra",
    "gpt-6.2-astra",
    "gpt-6.2-sol",
];

pub use chat_core::model_registry::normalized_open_ai_model;

pub fn uses_automatic_open_ai_search(model_id: &str, style: &str) -> bool {
    style == "OPENAI" && normalized_open_ai_model(model_id) == "gpt-5-search-api"
}

pub fn supports_open_ai_search_tool(base_url: &str, model_id: &str, style: &str) -> bool {
    if style != "OPENAI_RESPONSES" || !is_official_openai_endpoint(base_url) {
        return false;
    }
    let normalized = normalized_open_ai_model(model_id);
    RESPONSES_SEARCH_MODELS.contains(&normalized.as_str())
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchRoute {
    Unavailable,
    Independent,
    FlashNative,
    FlashBridge,
    ResponsesNative,
    Automatic,
}

impl SearchRoute {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Unavailable => "UNAVAILABLE",
            Self::Independent => "INDEPENDENT",
            Self::FlashNative => "FLASH_NATIVE",
            Self::FlashBridge => "FLASH_BRIDGE",
            Self::ResponsesNative => "RESPONSES_NATIVE",
            Self::Automatic => "AUTOMATIC",
        }
    }
}

pub fn resolve_search_route(
    base_url: &str,
    model_id: &str,
    style: &str,
    image_tool: bool,
    independent: bool,
) -> SearchRoute {
    if is_official_openai_endpoint(base_url) && uses_automatic_open_ai_search(model_id, style) {
        return SearchRoute::Automatic;
    }
    if is_official_deepseek_endpoint(base_url) && model_id == DEEPSEEK_FLASH {
        return if !image_tool {
            SearchRoute::FlashNative
        } else if independent {
            SearchRoute::Independent
        } else {
            SearchRoute::FlashBridge
        };
    }
    if supports_open_ai_search_tool(base_url, model_id, style) {
        return SearchRoute::ResponsesNative;
    }
    if independent {
        SearchRoute::Independent
    } else {
        SearchRoute::Unavailable
    }
}

#[cfg(test)]
#[path = "search_route_tests.rs"]
mod tests;
