//! Anthropic request assembly (Round 199).
//!
//! Rust owns the request-only rules: message/content construction through
//! `anthropic_content`, turn sanitization, latest_reminder placement, inline
//! title gating, tool selection, cache breakpoint placement, trailing turn
//! notes, and the final sampling fields. Kotlin only maps `UiMessage` inputs
//! and decodes the resulting `AnthropicRequest` DTO.

use crate::anthropic_content::{
    assistant_content, title_fits_inline, user_param, with_cache_breakpoint, AttachmentInput,
    ContentRequest,
};
use crate::anthropic_sampling;
use crate::anthropic_turns::{sanitize_turns, TurnMessage};
use crate::tool_definitions;
use serde::Deserialize;
use serde_json::{json, Map, Value};

const DEEPSEEK_FLASH: &str = "deepseek-flash";
const ROLE_USER: &str = "user";
const ROLE_ASSISTANT: &str = "assistant";
const ROLE_REMINDER: &str = "latest_reminder";
const OP_FOLLOW_UP: &str = "followUp";

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct MessageInput {
    role: String,
    content: String,
    model: Option<String>,
    attachments: Vec<AttachmentInput>,
    timeline: Vec<Value>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct RequestInput {
    model: String,
    system_prompt: String,
    path: Vec<MessageInput>,
    search_enabled: bool,
    thinking_enabled: bool,
    request_title: bool,
    latest_reminder: Option<String>,
    max_tokens: Option<i64>,
    prefix: Option<MessageInput>,
    deep_seek_extensions: bool,
    allow_server_tools: bool,
    include_attachments: bool,
    temperature: Option<f64>,
    top_p: Option<f64>,
    reasoning_effort: Option<String>,
    output_limit: Option<i64>,
    generate_image_tool: bool,
    prompt_caching: bool,
    turn_context_note: String,
    adaptive_present: bool,
    adaptive_accepts_temperature: bool,
    adaptive_explicit_display: bool,
    adaptive_can_disable_thinking: bool,
    default_system_prompt: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct FollowUpInput {
    request: Value,
    messages: Vec<TurnMessage>,
    offer: bool,
    fetch: bool,
    search: bool,
    text_only_answer: bool,
    web_used: bool,
    image_offered: bool,
    image_handled: bool,
    runtime_instruction: String,
    native_search_enabled: bool,
    native_fetch_enabled: bool,
}

fn has_http_link(text: &str) -> bool {
    let bytes = text.as_bytes();
    for start in 0..bytes.len() {
        let rest = &bytes[start..];
        let prefix_len = if rest.len() >= 8 && rest[..8].eq_ignore_ascii_case(b"https://") {
            8
        } else if rest.len() >= 7 && rest[..7].eq_ignore_ascii_case(b"http://") {
            7
        } else {
            continue;
        };
        if let Some(first) = rest.get(prefix_len) {
            if !first.is_ascii_whitespace() && *first != b'<' && *first != b'>' {
                return true;
            }
        }
    }
    false
}

fn user_message(message: &MessageInput, include_attachments: bool) -> Value {
    let request = ContentRequest {
        include_attachments,
        content: message.content.clone(),
        attachments: message.attachments.clone(),
        ..ContentRequest::default()
    };
    user_param(&request).unwrap_or(Value::Null)
}

fn assistant_message(message: &MessageInput, keep_thinking: bool, deep_seek_blocks: bool) -> Value {
    let request = ContentRequest {
        content: message.content.clone(),
        timeline: message.timeline.clone(),
        keep_thinking,
        deep_seek_blocks,
        ..ContentRequest::default()
    };
    assistant_content(&request)
}

fn message_content(value: &Value) -> Value {
    value.get("content").cloned().unwrap_or(Value::Null)
}

fn append_text_block(content: &Value, text: &str) -> Value {
    match content {
        Value::String(existing) => Value::String(format!("{existing}\n\n{text}")),
        Value::Array(blocks) => {
            let mut blocks = blocks.clone();
            blocks.push(json!({"type": "text", "text": text}));
            Value::Array(blocks)
        }
        _ => Value::String(text.to_string()),
    }
}

fn with_trailing_turn_note(mut messages: Vec<TurnMessage>, note: &str) -> Vec<TurnMessage> {
    if note.trim().is_empty() {
        return messages;
    }
    if let Some(index) = messages
        .iter()
        .rposition(|message| message.role == ROLE_USER)
    {
        messages[index].content = append_text_block(&messages[index].content, note);
    } else {
        messages.insert(
            0,
            TurnMessage {
                role: ROLE_USER.to_string(),
                content: Value::String(note.to_string()),
            },
        );
    }
    messages
}

fn build_tools(request: &RequestInput, flash_extensions: bool) -> Vec<Value> {
    let mut tools = Vec::new();
    if flash_extensions {
        let latest_user = request
            .path
            .iter()
            .rev()
            .find(|message| message.role == ROLE_USER);
        if !request.generate_image_tool
            && latest_user.is_some_and(|message| has_http_link(&message.content))
        {
            tools.push(json!({
                "type": tool_definitions::DEEPSEEK_READ_URL,
                "name": tool_definitions::DEEPSEEK_READ_URL,
            }));
        }
        if request.search_enabled && (!request.generate_image_tool || request.thinking_enabled) {
            tools.push(json!({
                "type": tool_definitions::DEEPSEEK_WEB_SEARCH,
                "name": tool_definitions::DEEPSEEK_WEB_SEARCH,
            }));
        }
    }
    if request.generate_image_tool {
        let definition = tool_definitions::image_tool_definition();
        tools.push(json!({
            "name": definition["name"],
            "description": definition["description"],
            "input_schema": definition["parameters"],
        }));
    }
    tools
}

fn effective_system(request: &RequestInput) -> &str {
    let configured = request.system_prompt.trim();
    if request.deep_seek_extensions && configured.is_empty() {
        request.default_system_prompt.as_str()
    } else {
        configured
    }
}

/**
 * Per-turn tool guidance formerly appended to `system` (G2). It now travels in the
 * trailing turn note so the system prefix stays byte-stable when the tool set (or
 * image/search intent) changes between turns. Derivation comes from the actual tools
 * being sent, not from request flags, so follow-up rounds that drop a tool also drop
 * its instruction.
 */
fn tool_instructions(tools: &[Value]) -> String {
    let mut instructions = Vec::new();
    if tools.iter().any(|tool| {
        tool["name"].as_str() == Some(tool_definitions::DEEPSEEK_WEB_SEARCH)
            || tool["type"].as_str() == Some(tool_definitions::DEEPSEEK_WEB_SEARCH)
    }) {
        instructions.push(tool_definitions::SERVER_SEARCH_INSTRUCTION);
    }
    if tools
        .iter()
        .any(|tool| tool["name"].as_str() == Some(tool_definitions::GENERATE_IMAGE_NAME))
    {
        instructions.push(tool_definitions::IMAGE_TOOL_INSTRUCTION);
    }
    instructions
        .into_iter()
        .filter(|text| !text.trim().is_empty())
        .collect::<Vec<_>>()
        .join("\n\n")
}

fn sampling_plan(request: &RequestInput, server_sampling: bool) -> Option<Value> {
    let input = json!({
        "model": request.model,
        "thinkingEnabled": request.thinking_enabled,
        "maxTokens": request.max_tokens,
        "outputLimit": request.output_limit,
        "deepSeekExtensions": request.deep_seek_extensions,
        "serverSampling": server_sampling,
        "reasoningEffort": request.reasoning_effort,
        "temperature": request.temperature,
        "topP": request.top_p,
        "adaptivePresent": request.adaptive_present,
        "adaptiveAcceptsTemperature": request.adaptive_accepts_temperature,
        "adaptiveExplicitDisplay": request.adaptive_explicit_display,
        "adaptiveCanDisableThinking": request.adaptive_can_disable_thinking,
    });
    let raw = anthropic_sampling::plan(&input.to_string())?;
    serde_json::from_str(&raw).ok()
}

fn follow_up(input: FollowUpInput) -> Option<String> {
    let mut request = input.request;
    if !request.is_object() {
        return None;
    }
    let existing_tools = request["tools"].as_array().cloned().unwrap_or_default();
    let had_web_search = existing_tools
        .iter()
        .any(|tool| tool["name"].as_str() == Some(tool_definitions::DEEPSEEK_WEB_SEARCH));
    let mut system = request["system"].as_str().unwrap_or("").to_string();
    if !input.native_search_enabled && had_web_search {
        let suffix = format!("\n\n{}", tool_definitions::SERVER_SEARCH_INSTRUCTION);
        if let Some(index) = system.rfind(&suffix) {
            system.replace_range(index..index + suffix.len(), "");
        }
    }
    request["system"] = Value::String(system);

    let mut tools = Vec::new();
    for tool in existing_tools {
        if input.text_only_answer {
            continue;
        }
        let name = tool["name"].as_str().unwrap_or("");
        let keep = match name {
            name if name == tool_definitions::DEEPSEEK_WEB_SEARCH => input.native_search_enabled,
            name if name == tool_definitions::DEEPSEEK_READ_URL => input.native_fetch_enabled,
            _ if name == tool_definitions::GENERATE_IMAGE_NAME => input.image_offered,
            _ => true,
        };
        if keep {
            tools.push(tool);
        }
    }
    if input.offer {
        for definition in tool_definitions::web_tool_definitions() {
            let name = definition["name"].as_str().unwrap_or("");
            let include = if name == tool_definitions::INDEPENDENT_FETCH_NAME {
                input.fetch
            } else {
                input.search
            };
            if include {
                tools.push(json!({
                    "name": name,
                    "description": definition["description"],
                    "input_schema": definition["parameters"],
                }));
            }
        }
    }
    let tool_note = tool_instructions(&tools);
    request["tools"] = Value::Array(tools);

    let has_follow_up_messages = !input.messages.is_empty();
    let mut outgoing: Vec<TurnMessage> = request["messages"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|item| serde_json::from_value(item.clone()).ok())
                .collect()
        })
        .unwrap_or_default();
    outgoing.extend(input.messages);
    let mut notes = Vec::new();
    if input.offer {
        notes.push(tool_definitions::WEB_TOOL_INSTRUCTION);
    } else if input.web_used {
        notes.push(tool_definitions::WEB_ANSWER_INSTRUCTION);
    }
    if input.image_handled {
        notes.push(tool_definitions::IMAGE_ANSWER_INSTRUCTION);
    }
    if !input.runtime_instruction.trim().is_empty() {
        notes.push(input.runtime_instruction.as_str());
    }
    // G2: tool guidance follows the tools actually kept in this follow-up turn and
    // rides in the trailing user note; `system` is no longer rewritten for it.
    if !tool_note.is_empty() {
        notes.push(tool_note.as_str());
    }
    let note = notes.join("\n\n");
    let messages = with_trailing_turn_note(outgoing, &note);
    request["messages"] = Value::Array(
        messages
            .into_iter()
            .map(|message| json!({"role": message.role, "content": message.content}))
            .collect(),
    );
    if has_follow_up_messages || input.text_only_answer {
        request["title"] = Value::Null;
    }
    serde_json::to_string(&request).ok()
}

/// Assemble a complete Anthropic request body as JSON.
pub fn plan(input_json: &str) -> Option<String> {
    let value: Value = serde_json::from_str(input_json).ok()?;
    if value.get("op").and_then(Value::as_str) == Some(OP_FOLLOW_UP) {
        let input: FollowUpInput = serde_json::from_value(value).ok()?;
        return follow_up(input);
    }
    let request: RequestInput = serde_json::from_value(value).ok()?;
    let flash_extensions = request.deep_seek_extensions
        && request.allow_server_tools
        && request.model == DEEPSEEK_FLASH;
    let keep_thinking = request.deep_seek_extensions && request.thinking_enabled;

    let mut turns = Vec::new();
    for message in &request.path {
        if message.role == ROLE_USER {
            turns.push(TurnMessage {
                role: ROLE_USER.to_string(),
                content: message_content(&user_message(message, request.include_attachments)),
            });
        } else {
            /*
             * 历史投影只发送最终回答正文。
             *
             * 不再回放旧轮的 thinking、search/open 过程、工具调用/结果，也不再回放
             * 带签名的 read_link 块：
             * - 官方 Web Tools「Multi-turn」把历史里只保留回答文本作为默认行为（旧搜索/
             *   思考不进入后续上下文）；chat-demo 额外回放 signed read_link 是为了跨轮恢复
             *   已抓取网页正文。我们不保留该块，避免旧工具轨迹污染模型、模型/协议切换后
             *   残留工具块或前缀随历史变化；旧网页结论已写在当轮回答里。
             * - 工具块一旦省略就必须整对省略（Anthropic 的 tool_use/tool_result、OpenAI 的
             *   tool_calls/tool 都只在保留时要求配对），只留 text 块是合法历史。
             * - 当前轮内的工具循环不经这里：它走 `follow_up` 与末尾的 `prefix`（续写），
             *   仍按协议保留 thinking 与工具块。
             */
            let content = assistant_message(message, false, false);
            if content.as_array().is_some_and(|blocks| !blocks.is_empty()) {
                turns.push(TurnMessage {
                    role: ROLE_ASSISTANT.to_string(),
                    content,
                });
            }
        }
    }
    if let Some(prefix) = &request.prefix {
        let deep_seek_blocks = flash_extensions
            && prefix
                .model
                .as_deref()
                .is_none_or(|model| model == request.model);
        let content = assistant_message(prefix, keep_thinking, deep_seek_blocks);
        if content.as_array().is_some_and(|blocks| !blocks.is_empty()) {
            turns.push(TurnMessage {
                role: ROLE_ASSISTANT.to_string(),
                content,
            });
        }
    }

    let mut outgoing = sanitize_turns(turns);
    let reminder = request
        .latest_reminder
        .as_deref()
        .filter(|text| request.deep_seek_extensions && !text.trim().is_empty());
    let reminder_anchor = reminder.and_then(|_| {
        outgoing
            .iter()
            .rposition(|message| message.role == ROLE_USER)
    });
    let reminder_as_message =
        flash_extensions && reminder.is_some() && reminder_anchor.is_some_and(|index| index > 0);
    if reminder_as_message {
        let index = reminder_anchor.expect("reminder anchor checked above");
        outgoing.insert(
            index,
            TurnMessage {
                role: ROLE_REMINDER.to_string(),
                content: Value::String(reminder.expect("reminder checked above").to_string()),
            },
        );
    }
    let reminder_note = reminder.filter(|_| !reminder_as_message).map(|text| {
        format!("Current chat metadata (date, weekday, location, platform, language): {text}")
    });

    let base_system = effective_system(&request);
    let tools = build_tools(&request, flash_extensions);
    let contents: Vec<Value> = outgoing
        .iter()
        .map(|message| message.content.clone())
        .collect();
    let title =
        if flash_extensions && request.request_title && title_fits_inline(base_system, &contents) {
            Some(json!({"enabled": true}))
        } else {
            None
        };
    let server_sampling = tools
        .iter()
        .any(|tool| tool.get("type").and_then(Value::as_str).is_some())
        || title.is_some();
    // G2: system is now purely the configured/base prompt. Tool instructions move to
    // the trailing turn note, so changing search/image tool availability no longer
    // rewrites the system prefix (cache-friendly) and a dropped tool cannot leave a
    // stale instruction in system.
    let system = base_system.to_string();

    if request.prompt_caching {
        if let Some(last) = outgoing.last_mut() {
            last.content = with_cache_breakpoint(&last.content);
        }
    }
    let mut notes = Vec::new();
    if let Some(note) = reminder_note.as_deref() {
        notes.push(note);
    }
    let tool_note = tool_instructions(&tools);
    if !tool_note.is_empty() {
        notes.push(tool_note.as_str());
    }
    if !request.turn_context_note.trim().is_empty() {
        notes.push(request.turn_context_note.as_str());
    }
    let tail_note = notes.join("\n\n");
    let messages = with_trailing_turn_note(outgoing, &tail_note);
    let sampling = sampling_plan(&request, server_sampling)?;

    let mut out = Map::new();
    out.insert("model".into(), json!(request.model));
    out.insert("system".into(), json!(system));
    out.insert(
        "messages".into(),
        Value::Array(
            messages
                .into_iter()
                .map(|message| json!({"role": message.role, "content": message.content}))
                .collect(),
        ),
    );
    out.insert(
        "thinking".into(),
        sampling.get("thinking").cloned().unwrap_or(Value::Null),
    );
    out.insert("tools".into(), Value::Array(tools));
    out.insert("title".into(), title.unwrap_or(Value::Null));
    out.insert(
        "max_tokens".into(),
        sampling.get("maxTokens").cloned().unwrap_or(Value::Null),
    );
    out.insert(
        "temperature".into(),
        sampling.get("temperature").cloned().unwrap_or(Value::Null),
    );
    out.insert(
        "top_p".into(),
        sampling.get("topP").cloned().unwrap_or(Value::Null),
    );
    out.insert(
        "output_config".into(),
        sampling.get("outputConfig").cloned().unwrap_or(Value::Null),
    );
    serde_json::to_string(&Value::Object(out)).ok()
}

#[cfg(test)]
#[path = "anthropic_request_tests.rs"]
mod tests;
