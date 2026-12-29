//! Conversation-title generation planning (Round 209).
//!
//! Rust decides whether a local title may be generated (first turn, only one user
//! message, eligible route, not streaming, title not customized, one attempt per
//! conversation), whether the server may request an inline title, and builds the
//! bounded user/assistant material. Network launch, resources and the concrete
//! fallback flash model stay Kotlin.

use crate::conversation_title::{derived_title, is_auto_title, take_utf16_units};
use serde::Deserialize;
use serde_json::{json, Value};

pub const TITLE_MATERIAL_CHARS: usize = 600;

#[derive(Debug, Default, Deserialize)]
#[serde(default)]
struct PlanMessage {
    role: String,
    content: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanInput {
    op: String,
    conversation_id: Option<String>,
    generated_for: Option<String>,
    streaming: bool,
    #[serde(rename = "officialDeepSeekEndpoint")]
    official_deepseek_endpoint: bool,
    api_style: String,
    messages: Vec<PlanMessage>,
    current_title: Option<String>,
    fallback_default: String,
    role_user_label: String,
    role_assistant_label: String,
}

fn user_messages(input: &PlanInput) -> Vec<&PlanMessage> {
    input
        .messages
        .iter()
        .filter(|message| message.role == "USER")
        .collect()
}

/// Kotlin `isBlank`: Unicode whitespace plus U+001C..U+001F, but not U+0085.
fn is_blank(text: &str) -> bool {
    text.chars()
        .all(|ch| (ch.is_whitespace() && ch != '\u{0085}') || matches!(ch, '\u{001C}'..='\u{001F}'))
}

/// Server-side inline title request gate; same three guardrails as local generation.
pub fn should_request_title(input_json: &str) -> Option<bool> {
    let input: PlanInput = serde_json::from_str(input_json).ok()?;
    Some(should_request(&input))
}

fn should_request(input: &PlanInput) -> bool {
    let Some(id) = input.conversation_id.as_deref() else {
        return false;
    };
    if input.generated_for.as_deref() == Some(id) {
        return false;
    }
    let users = user_messages(input);
    if users.len() != 1 {
        return false;
    }
    let Some(current) = input.current_title.as_deref() else {
        return true;
    };
    if is_blank(current) || is_auto_title(current) {
        return true;
    }
    current == derived_title(&users[0].content, &input.fallback_default)
}

fn skip_plan() -> Value {
    json!({"action": "skip", "fallback": "", "material": ""})
}

fn generation_plan(input: &PlanInput) -> Value {
    if input.official_deepseek_endpoint || input.api_style == "ANTHROPIC" {
        return skip_plan();
    }
    if input
        .conversation_id
        .as_deref()
        .is_some_and(|id| input.generated_for.as_deref() == Some(id))
    {
        return skip_plan();
    }
    if input.streaming {
        return skip_plan();
    }
    let users = user_messages(input);
    if users.len() != 1 {
        return skip_plan();
    }
    let Some(reply) = input
        .messages
        .iter()
        .find(|message| message.role == "ASSISTANT" && !is_blank(&message.content))
    else {
        return skip_plan();
    };
    let first_user = users[0];
    let fallback = derived_title(&first_user.content, &input.fallback_default);
    if let Some(current) = input.current_title.as_deref() {
        if current != fallback && !is_auto_title(current) {
            return json!({"action": "mark", "fallback": fallback, "material": ""});
        }
    }
    let material = format!(
        "{}\n{}\n\n{}\n{}",
        input.role_user_label,
        take_utf16_units(&first_user.content, TITLE_MATERIAL_CHARS),
        input.role_assistant_label,
        take_utf16_units(&reply.content, TITLE_MATERIAL_CHARS),
    );
    json!({"action": "generate", "fallback": fallback, "material": material})
}

pub fn plan(input_json: &str) -> Option<String> {
    let input: PlanInput = serde_json::from_str(input_json).ok()?;
    let result: Value = match input.op.as_str() {
        "request" => json!(should_request(&input)),
        "generate" => generation_plan(&input),
        _ => return None,
    };
    serde_json::to_string(&result).ok()
}

#[cfg(test)]
#[path = "conversation_title_plan_tests.rs"]
mod tests;
