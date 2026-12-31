//! Next-turn tool-context token accounting (Round 204, P0-6).
//!
//! Rust owns the protocol-specific declaration/instruction token sums for the
//! resolved tool policy and runtime state. Since P0-6 the tool names,
//! descriptions, schemas and instruction texts come from
//! [`crate::tool_definitions`] — the same table the real Anthropic request
//! assembly uses — so the context panel can no longer drift from the request.
//! Kotlin only supplies the policy/runtime flags and the per-turn runtime
//! instruction (itself produced by `tool_definitions::runtime_instruction`).

use chat_core::estimate_tokens;
use serde::Deserialize;

use crate::tool_definitions;

const FUNCTION_ENVELOPE_TOKENS: i64 = 20;
const SERVER_ENVELOPE_TOKENS: i64 = 10;

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ToolContextRequest {
    op: String,
    api_style: String,
    flash_extensions: bool,
    search_route: String,
    image_tool_enabled: bool,
    automatic_search: bool,
    thinking_enabled: bool,
    web_switch_on: bool,
    native_fetch_enabled: bool,
    client_search_enabled: bool,
    web_fetch_enabled: bool,
    openai_search_supported: bool,
    runtime_instruction: String,
}

fn function_tool_tokens(name: &str, description: &str, parameters_json: &str) -> i64 {
    estimate_tokens(name) as i64
        + estimate_tokens(description) as i64
        + estimate_tokens(parameters_json) as i64
        + FUNCTION_ENVELOPE_TOKENS
}

fn server_tool_tokens(name: &str) -> i64 {
    estimate_tokens(name) as i64 + SERVER_ENVELOPE_TOKENS
}

fn image_tool_tokens() -> i64 {
    function_tool_tokens(
        tool_definitions::GENERATE_IMAGE_NAME,
        tool_definitions::IMAGE_TOOL_DESCRIPTION,
        &tool_definitions::image_tool_parameters_json(),
    )
}

fn add_web_tools(request: &ToolContextRequest, declarations: &mut i64) {
    for (name, description, parameters_json) in tool_definitions::web_tool_parameters_json() {
        let include = if name == tool_definitions::INDEPENDENT_FETCH_NAME {
            request.web_fetch_enabled
        } else {
            request.client_search_enabled
        };
        if include {
            *declarations += function_tool_tokens(name, description, &parameters_json);
        }
    }
}

fn estimate(request: &ToolContextRequest) -> Option<(i64, i64)> {
    let mut declarations = 0i64;
    let mut instructions = estimate_tokens(&request.runtime_instruction) as i64;
    let offer_web = request.client_search_enabled || request.web_fetch_enabled;
    let flash_search = request.flash_extensions
        && request.search_route == "FLASH_NATIVE"
        && request.web_switch_on
        && (!request.image_tool_enabled || request.thinking_enabled);
    match request.api_style.as_str() {
        "ANTHROPIC" => {
            if flash_search {
                declarations += server_tool_tokens(tool_definitions::DEEPSEEK_WEB_SEARCH);
                instructions += estimate_tokens(tool_definitions::SERVER_SEARCH_INSTRUCTION) as i64;
            }
            if request.flash_extensions
                && request.native_fetch_enabled
                && !request.image_tool_enabled
            {
                declarations += server_tool_tokens(tool_definitions::DEEPSEEK_READ_URL);
            }
            if request.image_tool_enabled {
                declarations += image_tool_tokens();
                instructions += estimate_tokens(tool_definitions::IMAGE_TOOL_INSTRUCTION) as i64;
            }
            if offer_web {
                add_web_tools(request, &mut declarations);
                instructions += estimate_tokens(tool_definitions::WEB_TOOL_INSTRUCTION) as i64;
            }
        }
        "OPENAI" | "OPENAI_RESPONSES" => {
            let openai_search_enabled = request.api_style == "OPENAI_RESPONSES"
                && request.search_route == "RESPONSES_NATIVE"
                && request.web_switch_on
                && request.openai_search_supported;
            if flash_search {
                declarations += server_tool_tokens(tool_definitions::DEEPSEEK_WEB_SEARCH);
            }
            if request.flash_extensions
                && request.native_fetch_enabled
                && !request.image_tool_enabled
            {
                declarations += server_tool_tokens(tool_definitions::DEEPSEEK_READ_URL);
            }
            if request.image_tool_enabled {
                declarations += image_tool_tokens();
                instructions += estimate_tokens(tool_definitions::IMAGE_TOOL_INSTRUCTION) as i64;
            }
            if openai_search_enabled {
                declarations += server_tool_tokens("web_search");
            }
            if offer_web {
                add_web_tools(request, &mut declarations);
                instructions += estimate_tokens(tool_definitions::WEB_TOOL_INSTRUCTION) as i64;
            }
            if flash_search || openai_search_enabled || request.automatic_search {
                instructions += estimate_tokens(tool_definitions::SERVER_SEARCH_INSTRUCTION) as i64;
            }
        }
        _ => return None,
    }
    Some((declarations, instructions))
}

pub fn plan(input_json: &str) -> Option<String> {
    let request: ToolContextRequest = serde_json::from_str(input_json).ok()?;
    if request.op != "estimate" {
        return None;
    }
    let (declaration_tokens, instruction_tokens) = estimate(&request)?;
    serde_json::to_string(&serde_json::json!({
        "declarationTokens": declaration_tokens,
        "instructionTokens": instruction_tokens,
    }))
    .ok()
}

#[cfg(test)]
#[path = "tool_context_tests.rs"]
mod tests;
