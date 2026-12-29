//! Anthropic message-sequence sanitization (Round 194).
//!
//! Rust owns the request-only turn repair: dropping blank content, merging
//! consecutive same-role messages, keeping `latest_reminder` only when a user
//! message follows, and dropping leading assistant turns. Local messages are
//! never modified by this module.

use serde::Deserialize;
use serde_json::{json, Map, Value};

const ROLE_USER: &str = "user";
const ROLE_ASSISTANT: &str = "assistant";
const ROLE_REMINDER: &str = "latest_reminder";

#[derive(Debug, Deserialize)]
pub(crate) struct TurnMessage {
    pub(crate) role: String,
    pub(crate) content: Value,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default)]
struct TurnsRequest {
    op: String,
    messages: Vec<TurnMessage>,
}

fn is_blank_text(value: Option<&Value>) -> bool {
    match value {
        None | Some(Value::Null) => true,
        Some(Value::String(text)) => text.trim().is_empty(),
        Some(Value::Bool(_)) | Some(Value::Number(_)) => false,
        Some(_) => true,
    }
}

fn is_blank_content(content: &Value) -> bool {
    match content {
        Value::Array(blocks) => {
            blocks.is_empty()
                || blocks.iter().all(|block| {
                    let Some(object) = block.as_object() else {
                        return false;
                    };
                    let block_type = object.get("type").and_then(Value::as_str);
                    block_type == Some("text") && is_blank_text(object.get("text"))
                })
        }
        Value::String(text) => text.trim().is_empty(),
        Value::Null | Value::Bool(_) | Value::Number(_) => true,
        Value::Object(_) => true,
    }
}

fn primitive_content(value: &Value) -> String {
    match value {
        Value::String(text) => text.clone(),
        Value::Null => String::new(),
        Value::Bool(flag) => flag.to_string(),
        Value::Number(number) => number.to_string(),
        Value::Array(_) | Value::Object(_) => String::new(),
    }
}

fn as_blocks(value: &Value) -> Vec<Value> {
    match value {
        Value::Array(blocks) => blocks.clone(),
        other => vec![json!({
            "type": "text",
            "text": primitive_content(other)
        })],
    }
}

fn merge_content(first: &Value, second: &Value) -> Value {
    if let (Value::String(left), Value::String(right)) = (first, second) {
        let joined: Vec<&str> = [left.as_str(), right.as_str()]
            .into_iter()
            .filter(|text| !text.trim().is_empty())
            .collect();
        return Value::String(joined.join("\n\n"));
    }
    let mut blocks = as_blocks(first);
    blocks.extend(as_blocks(second));
    Value::Array(blocks)
}

pub(crate) fn sanitize_turns(messages: Vec<TurnMessage>) -> Vec<TurnMessage> {
    let mut out: Vec<TurnMessage> = Vec::with_capacity(messages.len());
    for message in messages {
        if message.role == ROLE_REMINDER {
            out.push(message);
            continue;
        }
        if is_blank_content(&message.content) {
            continue;
        }
        let merge = out
            .last()
            .is_some_and(|last| last.role == message.role && last.role != ROLE_REMINDER);
        if merge {
            let last = out.last_mut().expect("checked above");
            last.content = merge_content(&last.content, &message.content);
        } else {
            out.push(message);
        }
    }
    let kept: Vec<TurnMessage> = out
        .iter()
        .enumerate()
        .filter(|(index, message)| {
            message.role != ROLE_REMINDER
                || out
                    .get(index + 1)
                    .is_some_and(|next| next.role == ROLE_USER)
        })
        .map(|(_, message)| TurnMessage {
            role: message.role.clone(),
            content: message.content.clone(),
        })
        .collect();
    kept.into_iter()
        .skip_while(|message| message.role == ROLE_ASSISTANT)
        .collect()
}

/// Sanitize Anthropic messages and return a JSON array.
pub fn plan(input_json: &str) -> Option<String> {
    let request: TurnsRequest = serde_json::from_str(input_json).ok()?;
    if request.op != "sanitizeTurns" {
        return None;
    }
    let messages: Vec<Map<String, Value>> = sanitize_turns(request.messages)
        .into_iter()
        .map(|message| {
            let mut object = Map::new();
            object.insert("role".into(), Value::String(message.role));
            object.insert("content".into(), message.content);
            object
        })
        .collect();
    serde_json::to_string(&messages).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn turn(role: &str, content: Value) -> Value {
        json!({"role": role, "content": content})
    }

    fn sanitize(messages: Value) -> Value {
        let raw = plan(&json!({"op": "sanitizeTurns", "messages": messages}).to_string()).unwrap();
        serde_json::from_str(&raw).unwrap()
    }

    #[test]
    fn blank_content_is_dropped_and_leading_assistants_are_removed() {
        let result = sanitize(json!([
            turn("assistant", json!("orphan")),
            turn("user", json!("   ")),
            turn("user", json!([{"type":"text","text":" "}])),
            turn("user", json!([])),
            turn("user", json!("hello")),
            turn("assistant", json!([{"type":"text","text":"answer"}])),
            turn("assistant", json!(""))
        ]));
        assert_eq!(
            result,
            json!([
                turn("user", json!("hello")),
                turn("assistant", json!([{"type":"text","text":"answer"}]))
            ])
        );
        // Non-text blocks are never blank even when a text block is empty.
        let tool =
            json!([{"type":"text","text":" "},{"type":"tool_use","id":"t1","name":"web_search"}]);
        let kept = sanitize(json!([
            turn("user", json!("q")),
            turn("assistant", tool.clone())
        ]));
        assert_eq!(kept[1]["content"], tool);
    }

    #[test]
    fn consecutive_same_role_messages_merge_text_with_blank_line_and_blocks_by_append() {
        let result = sanitize(json!([
            turn("user", json!("first")),
            turn("user", json!(" ")),
            turn("user", json!("second")),
            turn("assistant", json!("a")),
            turn("assistant", json!([{"type":"text","text":"b"}])),
            turn("user", json!("c")),
            turn("user", json!([{"type":"image","source":{}}]))
        ]));
        assert_eq!(result[0]["content"], json!("first\n\nsecond"));
        assert_eq!(
            result[1]["content"],
            json!([
                {"type":"text","text":"a"},
                {"type":"text","text":"b"}
            ])
        );
        assert_eq!(
            result[2]["content"],
            json!([
                {"type":"text","text":"c"},
                {"type":"image","source":{}}
            ])
        );
    }

    #[test]
    fn reminder_survives_only_when_followed_by_user_and_empty_inputs_work() {
        let result = sanitize(json!([
            turn("latest_reminder", json!("meta")),
            turn("assistant", json!("orphan")),
            turn("user", json!("q")),
            turn("latest_reminder", json!("dropped")),
            turn("assistant", json!("a")),
            turn("user", json!("q2")),
            turn("latest_reminder", json!("dropped-at-end"))
        ]));
        assert_eq!(
            result,
            json!([
                turn("user", json!("q")),
                turn("assistant", json!("a")),
                turn("user", json!("q2"))
            ])
        );
        assert_eq!(sanitize(json!([])), json!([]));
        assert_eq!(
            sanitize(json!([
                turn("user", json!("q")),
                turn("latest_reminder", json!("meta")),
                turn("user", json!("q2"))
            ])),
            json!([
                turn("user", json!("q")),
                turn("latest_reminder", json!("meta")),
                turn("user", json!("q2"))
            ])
        );
        let raw = plan(&json!({"op": "nope", "messages": []}).to_string());
        assert!(raw.is_none());
        assert!(plan("not json").is_none());
    }
}
