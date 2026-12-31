//! Prompt and request assembly rules shared by Kotlin/Swift (P0-5).
//!
//! The host owns localized templates, time formatting and IO (attachments,
//! memory/database reads). Rust owns **how those pieces are ordered, joined,
//! trimmed, blank-checked and where per-turn instructions are inserted**:
//!
//! - `system_preset_plan`: enabled preset contents (preset-list order, blanks
//!   removed), their `"\n\n"` join, the composed system prompt (presets →
//!   trimmed conversation prompt → ban-English prohibition) and the canonical
//!   ban-English prompt itself. Kotlin/Swift no longer carry a text copy.
//! - `plan`: system blocks for OpenAI/Responses (`research`, model-switch,
//!   composed system, recap), the single-string Anthropic system (including
//!   the legacy `StringBuilder.appendLine` newline layout), outgoing messages
//!   (sendable filter + cross-chat memory injected into user messages), memory
//!   prefix list for replay/cache stability, legacy memory target/prefix, and the tail-note
//!   flag branch (official DeepSeek Anthropic strips date/weekday because
//!   `latest_reminder` supplies them).
//! - `openai_instructions_plan`: per-turn app-instruction order and the
//!   insertion index before the latest user message (so changing runtime
//!   state / search / image / time instructions only invalidates the tail of
//!   the prompt-cache prefix).
//!
//! Wire contracts are camelCase JSON. Malformed JSON, non-object roots, wrong
//! field types and unknown protocols return `None`.

use std::collections::{HashMap, HashSet};

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};

use crate::tool_definitions;

/// The ban-English internal-thinking prohibition (P0-5: moved verbatim from
/// Kotlin `ChatModels.BAN_ENGLISH_THINKING_PROMPT`; length 134 chars).
pub const BAN_ENGLISH_THINKING_PROMPT: &str =
    "严禁使用英文进行任何内部思考（思维链/Reasoning）。禁止用英文列举提纲、推导公式、拆解代码路径或复核推理；若思考中出现英文推理句，必须立即改用简体中文继续，思考全程不得夹带英文推理。仅代码标识符、报错原文、命令名、专有协议名与数学符号可保留原文，不得生硬强译。";

fn parse_request<T: DeserializeOwned>(request_json: &str) -> Option<T> {
    let value: serde_json::Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    serde_json::from_value(value).ok()
}

// ---------------------------------------------------------------------------
// System / preset split + banned-English prompt
// ---------------------------------------------------------------------------

#[derive(Debug, Default, Clone, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PresetInput {
    id: String,
    content: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct SystemPresetRequest {
    presets: Vec<PresetInput>,
    enabled_preset_ids: Vec<String>,
    system_prompt: String,
    ban_english_thinking: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct SystemPresetOutput {
    preset_contents: Vec<String>,
    preset_prompt_text: String,
    composed_system_prompt: String,
    ban_english_prompt: &'static str,
}

fn preset_plan(
    presets: &[PresetInput],
    enabled_preset_ids: &[String],
    system_prompt: &str,
    ban_english_thinking: bool,
) -> SystemPresetOutput {
    let enabled: HashSet<&str> = enabled_preset_ids.iter().map(String::as_str).collect();
    let preset_contents: Vec<String> = presets
        .iter()
        .filter(|preset| enabled.contains(preset.id.as_str()))
        .map(|preset| preset.content.trim())
        .filter(|content| !content.is_empty())
        .map(str::to_owned)
        .collect();
    let preset_prompt_text = preset_contents.join("\n\n");
    let mut parts: Vec<&str> = preset_contents.iter().map(String::as_str).collect();
    let system_prompt = system_prompt.trim();
    if !system_prompt.is_empty() {
        parts.push(system_prompt);
    }
    if ban_english_thinking {
        parts.push(BAN_ENGLISH_THINKING_PROMPT);
    }
    let composed_system_prompt = parts.join("\n\n");
    SystemPresetOutput {
        preset_contents,
        preset_prompt_text,
        composed_system_prompt,
        ban_english_prompt: BAN_ENGLISH_THINKING_PROMPT,
    }
}

/// Enabled preset contents, their `"\n\n"` join, the composed system prompt
/// and the canonical ban-English prompt.
///
/// This is the single implementation behind
/// `ConversationSettings.enabledPresetContents` / `composedSystemPrompt`, so
/// the real request, prompt preview and context breakdown can never disagree
/// about which text is a preset. A legacy `banEnglishPrompt` field in the
/// request is ignored: the Rust constant is authoritative.
pub fn system_preset_plan(request_json: &str) -> Option<String> {
    let request: SystemPresetRequest = parse_request(request_json)?;
    let output = preset_plan(
        &request.presets,
        &request.enabled_preset_ids,
        &request.system_prompt,
        request.ban_english_thinking,
    );
    serde_json::to_string(&output).ok()
}

// ---------------------------------------------------------------------------
// Prompt plan: system blocks, messages, memory and tail note
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Protocol {
    Anthropic,
    OpenAi,
    OpenAiResponses,
}

impl Protocol {
    fn parse(value: &str) -> Option<Self> {
        match value {
            "ANTHROPIC" => Some(Self::Anthropic),
            "OPENAI" => Some(Self::OpenAi),
            "OPENAI_RESPONSES" => Some(Self::OpenAiResponses),
            _ => None,
        }
    }

    fn as_str(self) -> &'static str {
        match self {
            Self::Anthropic => "ANTHROPIC",
            Self::OpenAi => "OPENAI",
            Self::OpenAiResponses => "OPENAI_RESPONSES",
        }
    }
}

#[derive(Debug, Default, Clone, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PromptMessageInput {
    id: String,
    role: String,
    content: String,
    sendable: bool,
    has_attachments: bool,
    /// Persisted reasoning text (OpenAI/legacy path). Used only for G4 replay.
    reasoning: Option<String>,
    /// ReplyBlock timeline serialized as JSON (camelCase); used to extract the
    /// assistant's own non-inherited thinking blocks for G4 replay.
    timeline: Option<String>,
}

#[derive(Debug, Default, Clone, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct MemoryHistoryInput {
    /// Id of the user message that received this memory text when it was sent.
    message_id: String,
    /// Memory text persisted for that message (G10 replay); blank entries are ignored.
    text: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PromptRequest {
    protocol: String,
    presets: Vec<PresetInput>,
    enabled_preset_ids: Vec<String>,
    system_prompt: String,
    ban_english_thinking: bool,
    head_context: String,
    model_switch_context: Option<String>,
    recap_intro: String,
    summary: Option<String>,
    research: String,
    official_deep_seek: bool,
    memory_text: String,
    /// G10: per-message memory texts persisted from earlier turns. Replaying the
    /// same prefix keeps historical user messages byte-identical across turns
    /// (the last turn's memory no longer disappears when the next turn is built).
    memory_history: Vec<MemoryHistoryInput>,
    messages: Vec<PromptMessageInput>,
    /// G4: OpenAI Chat Completions needs historical `reasoning_content` when the
    /// current turn combines thinking with tools. Other protocols ignore these.
    api_style: String,
    thinking_enabled: bool,
    tools_would_be_offered: bool,
}

#[derive(Debug, Serialize)]
struct SystemBlock {
    role: &'static str,
    kind: &'static str,
    text: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PromptMessageOutput {
    id: String,
    role: String,
    text: String,
    has_attachments: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MemoryPrefixOutput {
    message_id: String,
    prefix: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct TailNote {
    include_date: bool,
    include_weekday: bool,
    date_from_reminder: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PromptOutput {
    protocol: &'static str,
    preset_contents: Vec<String>,
    preset_prompt_text: String,
    composed_system_prompt: String,
    ban_english_prompt: &'static str,
    system_blocks: Vec<SystemBlock>,
    anthropic_system: String,
    messages: Vec<PromptMessageOutput>,
    has_user: bool,
    /// Legacy latest-user target/prefix (compatibility for hosts that still use it).
    memory_message_id: Option<String>,
    memory_prefix: String,
    /// G10: every user message that received a memory prefix this request (latest
    /// fallback plus replayed history). Historical entries are byte-stable across
    /// turns so the prompt prefix up to the previous exchange stays cacheable.
    memory_prefixes: Vec<MemoryPrefixOutput>,
    tail_note: TailNote,
    /// G4 plan: assistant id → replayable reasoning text (own thinking blocks
    /// first, persisted `reasoning` fallback; edited-only inherited chains are
    /// never replayable). Empty outside OpenAI Chat Completions.
    reasoning_by_message_id: std::collections::BTreeMap<String, String>,
    /// Assistant ids that survived the sendable filter and will be sent.
    sendable_assistant_ids: Vec<String>,
    /// Assistant ids that would be sent but lack replayable reasoning while
    /// thinking + tools are active (empty when G4 does not apply).
    missing_reasoning_ids: Vec<String>,
    /// True when the host must disable all tools for this turn (G4 fallback).
    tools_disabled: bool,
    /// True when historical reasoning_content may be attached to the request.
    replay_reasoning: bool,
}

/// Legacy Anthropic system layout (`ChatViewModelPartsRequest.buildString`):
/// `append(composed)`, then `appendLine().appendLine(headContext)` for a
/// non-blank head, the same for a non-null model-switch context, and finally
/// `appendLine().appendLine()` before `recapIntro + summary` when the string is
/// non-empty. `appendLine()` emits one `\n` and `appendLine(x)` emits `x + "\n"`,
/// so head/model-switch blocks carry a trailing newline and the recap gap is
/// three newlines when a prior block already ended with one. Do not "tidy"
/// this: request bytes and prompt-cache prefixes depend on it.
fn anthropic_system(
    composed: &str,
    head_context: &str,
    model_switch_context: Option<&str>,
    recap_intro: &str,
    summary: Option<&str>,
) -> String {
    let mut out = String::from(composed);
    if !head_context.trim().is_empty() {
        out.push('\n');
        out.push_str(head_context);
        out.push('\n');
    }
    if let Some(model_switch) = model_switch_context {
        out.push('\n');
        out.push_str(model_switch);
        out.push('\n');
    }
    if let Some(summary) = summary.filter(|value| !value.trim().is_empty()) {
        if !out.is_empty() {
            out.push_str("\n\n");
        }
        out.push_str(recap_intro);
        out.push_str(summary);
    }
    out
}

fn openai_system_blocks(
    research: &str,
    model_switch_context: Option<&str>,
    composed: &str,
    recap_intro: &str,
    summary: Option<&str>,
) -> Vec<SystemBlock> {
    let mut blocks = Vec::new();
    if !research.trim().is_empty() {
        blocks.push(SystemBlock {
            role: "system",
            kind: "research",
            text: research.to_string(),
        });
    }
    if let Some(context) = model_switch_context {
        blocks.push(SystemBlock {
            role: "system",
            kind: "modelSwitch",
            text: context.to_string(),
        });
    }
    if !composed.trim().is_empty() {
        blocks.push(SystemBlock {
            role: "system",
            kind: "system",
            text: composed.to_string(),
        });
    }
    if let Some(summary) = summary.filter(|value| !value.trim().is_empty()) {
        blocks.push(SystemBlock {
            role: "system",
            kind: "recap",
            text: format!("{recap_intro}{summary}"),
        });
    }
    blocks
}

fn message_role(role: &str) -> &'static str {
    if role == "user" {
        "user"
    } else {
        "assistant"
    }
}

/// G4: extract the reasoning the model actually produced for one historical
/// assistant message. Own (non-inherited) thinking blocks win; persisted
/// `reasoning` is the fallback for OpenAI/legacy data. An edited reply whose
/// timeline only carries `inherited` (display-only) thinking is **not**
/// replayable — its signature belongs to an earlier answer.
fn assistant_own_reasoning(message: &PromptMessageInput) -> Option<String> {
    let mut own = String::new();
    let mut has_inherited = false;
    if let Some(timeline) = message.timeline.as_deref() {
        if let Ok(serde_json::Value::Array(blocks)) =
            serde_json::from_str::<serde_json::Value>(timeline)
        {
            for block in blocks {
                if block.get("type").and_then(serde_json::Value::as_str) != Some("thinking") {
                    continue;
                }
                if block
                    .get("inherited")
                    .and_then(serde_json::Value::as_bool)
                    .unwrap_or(false)
                {
                    has_inherited = true;
                    continue;
                }
                if let Some(thinking) = block.get("thinking").and_then(serde_json::Value::as_str) {
                    own.push_str(thinking);
                }
            }
        }
    }
    if !own.trim().is_empty() {
        return Some(own);
    }
    if has_inherited {
        return None;
    }
    message
        .reasoning
        .as_deref()
        .filter(|text| !text.trim().is_empty())
        .map(str::to_string)
}

/// G4 plan returned alongside the prompt plan. Only OpenAI Chat Completions
/// (`apiStyle == "OPENAI"`) with thinking + tools can require historical
/// `reasoning_content`; Responses/Anthropic never enter this branch.
fn g4_reasoning_plan(
    request: &PromptRequest,
    messages: &[PromptMessageOutput],
) -> (
    std::collections::BTreeMap<String, String>,
    Vec<String>,
    Vec<String>,
    bool,
    bool,
) {
    if request.api_style != "OPENAI" {
        return (Default::default(), Vec::new(), Vec::new(), false, false);
    }
    let mut reasoning_by_id = std::collections::BTreeMap::new();
    let mut sendable_assistant_ids = Vec::new();
    for message in messages.iter().filter(|m| m.role == "assistant") {
        sendable_assistant_ids.push(message.id.clone());
        if let Some(input) = request
            .messages
            .iter()
            .find(|input| input.id == message.id)
        {
            if let Some(reasoning) = assistant_own_reasoning(input) {
                reasoning_by_id.insert(message.id.clone(), reasoning);
            }
        }
    }
    let needs_replay = request.thinking_enabled && request.tools_would_be_offered;
    let missing_reasoning_ids: Vec<String> = if needs_replay {
        sendable_assistant_ids
            .iter()
            .filter(|id| !reasoning_by_id.contains_key(*id))
            .cloned()
            .collect()
    } else {
        Vec::new()
    };
    let tools_disabled = !missing_reasoning_ids.is_empty();
    let replay_reasoning = needs_replay && !tools_disabled;
    (
        reasoning_by_id,
        sendable_assistant_ids,
        missing_reasoning_ids,
        tools_disabled,
        replay_reasoning,
    )
}

/// Assemble the prompt/request plan (camelCase JSON).
///
/// Request: `{protocol, presets, enabledPresetIds, systemPrompt,
/// banEnglishThinking, headContext, modelSwitchContext?, recapIntro, summary?,
/// research, officialDeepSeek, memoryText, messages:[{id, role, content,
/// sendable, hasAttachments}]}`.
///
/// Response: `{protocol, presetContents, presetPromptText,
/// composedSystemPrompt, banEnglishPrompt, systemBlocks:[{role, kind, text}],
/// anthropicSystem, messages:[{id, role, text, hasAttachments}], hasUser,
/// memoryMessageId, memoryPrefix, tailNote:{includeDate, includeWeekday,
/// dateFromReminder}}`.
pub fn plan(request_json: &str) -> Option<String> {
    let request: PromptRequest = parse_request(request_json)?;
    let protocol = Protocol::parse(&request.protocol)?;
    let preset = preset_plan(
        &request.presets,
        &request.enabled_preset_ids,
        &request.system_prompt,
        request.ban_english_thinking,
    );
    let composed = preset.composed_system_prompt.as_str();
    let summary = request.summary.as_deref();
    let anthropic_system = anthropic_system(
        composed,
        &request.head_context,
        request.model_switch_context.as_deref(),
        &request.recap_intro,
        summary,
    );
    let system_blocks = openai_system_blocks(
        &request.research,
        request.model_switch_context.as_deref(),
        composed,
        &request.recap_intro,
        summary,
    );

    // G10 memory placement:
    // - earlier user messages replay the memory text persisted for exactly that
    //   message id (byte-stable across turns, so the previous exchange stays in
    //   the prompt-cache prefix);
    // - the latest user message always uses the current memory text supplied by
    //   the host (a retry after disabling/changing memory must not inject stale
    //   text; the previous latest becomes "earlier" on the next turn and then
    //   replays its saved text);
    // - blank texts are ignored; no earlier user message ever receives the
    //   latest turn's memory.
    let history: HashMap<&str, &str> = request
        .memory_history
        .iter()
        .filter(|item| !item.message_id.is_empty() && !item.text.trim().is_empty())
        .map(|item| (item.message_id.as_str(), item.text.as_str()))
        .collect();
    let history_prefix = |text: &str| format!("{text}\n\n");
    let memory_message_id = request
        .messages
        .iter()
        .rev()
        .find(|message| message.role == "user")
        .map(|message| message.id.clone());
    let latest_memory_prefix = if request.memory_text.trim().is_empty() {
        String::new()
    } else {
        history_prefix(&request.memory_text)
    };
    let mut memory_prefixes: Vec<MemoryPrefixOutput> = Vec::new();
    let mut latest_applied_prefix = String::new();
    let mut messages = Vec::new();
    for message in &request.messages {
        if !message.sendable {
            continue;
        }
        let role = message_role(&message.role);
        let is_latest_user = role == "user" && memory_message_id.as_deref() == Some(message.id.as_str());
        let prefix = if role == "user" {
            if is_latest_user {
                latest_memory_prefix.clone()
            } else if let Some(saved) = history.get(message.id.as_str()) {
                history_prefix(saved)
            } else {
                String::new()
            }
        } else {
            String::new()
        };
        if !prefix.is_empty() {
            if is_latest_user {
                latest_applied_prefix = prefix.clone();
            }
            memory_prefixes.push(MemoryPrefixOutput {
                message_id: message.id.clone(),
                prefix: prefix.clone(),
            });
        }
        let text = if prefix.is_empty() {
            message.content.clone()
        } else {
            format!("{prefix}{}", message.content)
        };
        messages.push(PromptMessageOutput {
            id: message.id.clone(),
            role: role.to_string(),
            text,
            has_attachments: role == "user" && message.has_attachments,
        });
    }
    // Legacy single-target fields: keep the latest user as the target; its
    // prefix reflects what was actually applied (replayed history wins).
    let memory_prefix = if latest_applied_prefix.is_empty() {
        latest_memory_prefix
    } else {
        latest_applied_prefix
    };
    let has_user = messages.iter().any(|message| message.role == "user");
    let (
        reasoning_by_message_id,
        sendable_assistant_ids,
        missing_reasoning_ids,
        tools_disabled,
        replay_reasoning,
    ) = g4_reasoning_plan(&request, &messages);

    let official_anthropic = protocol == Protocol::Anthropic && request.official_deep_seek;
    let tail_note = TailNote {
        include_date: !official_anthropic,
        include_weekday: !official_anthropic,
        date_from_reminder: official_anthropic,
    };

    let output = PromptOutput {
        protocol: protocol.as_str(),
        preset_contents: preset.preset_contents,
        preset_prompt_text: preset.preset_prompt_text,
        composed_system_prompt: preset.composed_system_prompt,
        ban_english_prompt: preset.ban_english_prompt,
        system_blocks,
        anthropic_system,
        messages,
        has_user,
        memory_message_id,
        memory_prefix,
        memory_prefixes,
        tail_note,
        reasoning_by_message_id,
        sendable_assistant_ids,
        missing_reasoning_ids,
        tools_disabled,
        replay_reasoning,
    };
    serde_json::to_string(&output).ok()
}

// ---------------------------------------------------------------------------
// OpenAI/Responses per-turn app instructions
// ---------------------------------------------------------------------------

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct InstructionsRequest {
    roles: Vec<String>,
    independent_web: bool,
    web_tool_completed: bool,
    image_tool_completed: bool,
    agent_state_instruction: String,
    generate_image_tool: bool,
    server_search_enabled: bool,
    automatic_search: bool,
    turn_context_note: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct InstructionsOutput {
    instructions: Vec<String>,
    insert_index: usize,
}

/// Per-turn app instruction list and insertion index before the latest user
/// message (camelCase JSON).
///
/// Request: `{roles:[...], independentWeb, webToolCompleted,
/// imageToolCompleted, agentStateInstruction, generateImageTool,
/// serverSearchEnabled, automaticSearch, turnContextNote}`.
/// Response: `{instructions:[...], insertIndex}`.
///
/// Order is fixed: web tool/answer stage → image answer → agent runtime state
/// → image tool → server/automatic search → turn context note. Blank runtime
/// state / turn notes are omitted; the note is last so a changing clock or
/// runtime state only invalidates the prompt-cache tail.
pub fn openai_instructions_plan(request_json: &str) -> Option<String> {
    let request: InstructionsRequest = parse_request(request_json)?;
    let mut instructions = Vec::new();
    if request.independent_web {
        instructions.push(tool_definitions::WEB_TOOL_INSTRUCTION.to_string());
    } else if request.web_tool_completed {
        instructions.push(tool_definitions::WEB_ANSWER_INSTRUCTION.to_string());
    }
    if request.image_tool_completed {
        instructions.push(tool_definitions::IMAGE_ANSWER_INSTRUCTION.to_string());
    }
    if !request.agent_state_instruction.trim().is_empty() {
        instructions.push(request.agent_state_instruction.clone());
    }
    if request.generate_image_tool {
        instructions.push(tool_definitions::IMAGE_TOOL_INSTRUCTION.to_string());
    }
    if request.server_search_enabled || request.automatic_search {
        instructions.push(tool_definitions::SERVER_SEARCH_INSTRUCTION.to_string());
    }
    if !request.turn_context_note.trim().is_empty() {
        instructions.push(request.turn_context_note.clone());
    }
    let insert_index = request
        .roles
        .iter()
        .rposition(|role| role == "user")
        .unwrap_or(request.roles.len());
    let output = InstructionsOutput {
        instructions,
        insert_index,
    };
    serde_json::to_string(&output).ok()
}

#[cfg(test)]
#[path = "prompt_assembly_tests.rs"]
mod tests;
