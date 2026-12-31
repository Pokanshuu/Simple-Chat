//! P1-2 request budget rules: outgoing token estimate and pre-flight check.
//!
//! Kotlin used to estimate the outgoing payload itself (`net/RequestBudget.kt`)
//! before opening a connection. Those rules now live here so Android and iOS
//! reject the same oversized requests at the same point:
//!
//! * `estimatedInputTokens(messages)`: every message costs `8` plus its content
//!   tokens, every `tool_calls` entry is weighed as content, and
//!   `reasoning_content` is weighed like text (`TokenEstimate.of`);
//! * `estimatedInputTokens(AnthropicRequest)`: `TokenEstimate.of(system)` plus
//!   `8 + content` per message (Anthropic messages do not carry tool calls or
//!   reasoning fields in the budget);
//! * content tokens (`contentTokens`): a primitive is weighed as its Kotlin
//!   `JsonPrimitive.content` text, an array is the sum of its items, an object
//!   whose `type` is `"image"` or `"image_url"` costs a flat `1024` (base64 is
//!   transport data, not text tokens), and any other object sums every value
//!   except the `type` and `signature` entries (recursively);
//! * `validateRequestBudget(input, maxTokens, contextWindow, maxOutputTokens)`:
//!   no window (or a non-positive one) skips the check; otherwise the output
//!   allowance is `maxTokens` when positive, else
//!   `min(4096, contextWindow / 8, maxOutputTokens ?: Int.MAX_VALUE)`; the
//!   request is rejected when `input + output > contextWindow`.
//!
//! Rounding uses `chat_core::estimate_tokens`, the same rule as Kotlin
//! `TokenEstimate.of` (twelfths-of-a-token weights, `round(weight / 12)`, at
//! least one token for a positive weight). Each message / tool-call /
//! reasoning field is rounded separately, exactly like the old Kotlin `sumOf`.
//!
//! The FFI surface is in `chat-core-ffi::net_policy` (`requestBudgetEstimate`,
//! `requestBudgetEstimateAnthropic`, `requestBudgetContentTokens`,
//! `requestBudgetVerdict`). Kotlin `net/RequestBudget.kt` only collects the
//! host DTOs into the wire JSON below, maps the verdict to `AppTextException`
//! (resource text stays on the host), and throws. `AppTextException` args are
//! the same numbers (`inputTokens`, `outputTokens`, `contextWindow`).
//!
//! Wire inputs:
//!
//! * `estimate_input_tokens`: `{"messages":[{"content":<JsonElement>,
//!   "toolCalls":[<JsonElement>,...]?,"reasoningContent":"..."?}]}` (the
//!   Kotlin adapter builds only these fields; roles and ids are irrelevant).
//! * `estimate_anthropic_input_tokens`: `{"system":"...",
//!   "messages":[{"content":<JsonElement>}]}`.
//! * `content_tokens_json`: one JSON element.
//!
//! Malformed wire input returns `None`; the Kotlin wrapper turns that into an
//! error (there is no Kotlin fallback). Sums saturate at `i64::MAX` instead of
//! panicking; the verdict compares with 128-bit integers so a huge input can
//! never wrap past the window check.

use crate::estimate_tokens;
use serde::Deserialize;
use serde_json::Value;

/// Flat token cost of an image content block (`image` / `image_url`).
pub const IMAGE_TOKENS: i64 = 1024;

/// Fixed per-message framing cost.
pub const MESSAGE_OVERHEAD_TOKENS: i64 = 8;

/// Default output allowance when the request does not set a positive one.
pub const DEFAULT_OUTPUT_TOKENS: i32 = 4096;

/// `TokenEstimate.of(text)` as `i64`.
fn text_tokens(text: &str) -> i64 {
    estimate_tokens(text) as i64
}

/// Content tokens for one Kotlin `JsonElement` (wire-decoded JSON value).
///
/// Mirrors the old Kotlin `contentTokens(JsonElement)` branch by branch:
/// * `JsonPrimitive`: `TokenEstimate.of(content.content)` — for JSON strings
///   the decoded text, for numbers/booleans the literal text, for `null`
///   Kotlin's `JsonNull.content == "null"`;
/// * `JsonArray`: sum of element tokens;
/// * `JsonObject`: `type == "image" | "image_url"` → `1024`; otherwise sum of
///   all entry values except keys `"type"` and `"signature"`.
///
/// Numeric primitives are tokenised from their canonical `serde_json` text;
/// Kotlin's `JsonPrimitive.content` keeps the original literal (e.g. `1e3`).
/// The difference only affects exotic non-string primitive content, never text
/// or image blocks.
pub fn content_tokens(content: &Value) -> i64 {
    match content {
        Value::Array(items) => items.iter().fold(0i64, |total, item| {
            total.saturating_add(content_tokens(item))
        }),
        Value::Object(map) => {
            let image = matches!(
                map.get("type"),
                Some(Value::String(kind)) if kind == "image" || kind == "image_url"
            );
            if image {
                IMAGE_TOKENS
            } else {
                map.iter()
                    .filter(|(key, _)| key.as_str() != "type" && key.as_str() != "signature")
                    .fold(0i64, |total, (_, value)| {
                        total.saturating_add(content_tokens(value))
                    })
            }
        }
        Value::String(text) => text_tokens(text),
        Value::Number(number) => text_tokens(&number.to_string()),
        Value::Bool(value) => text_tokens(if *value { "true" } else { "false" }),
        Value::Null => text_tokens("null"),
    }
}

/// `contentTokens(JsonElement)` for a single JSON element text.
pub fn content_tokens_json(content_json: &str) -> Option<i64> {
    let content: Value = serde_json::from_str(content_json).ok()?;
    Some(content_tokens(&content))
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct OpenAiBudgetMessage {
    content: Value,
    #[serde(default)]
    tool_calls: Option<Vec<Value>>,
    #[serde(default)]
    reasoning_content: Option<String>,
}

#[derive(Debug, Deserialize)]
struct OpenAiBudgetPayload {
    messages: Vec<OpenAiBudgetMessage>,
}

/// `estimatedInputTokens(messages)` / `estimatedInputTokens(ChatRequestDto)`.
///
/// Each message contributes `8 + contentTokens(content) +
/// sum(contentTokens(toolCall)) + TokenEstimate.of(reasoningContent)`, with
/// every term rounded separately. Returns `None` for malformed wire JSON.
pub fn estimate_input_tokens(payload_json: &str) -> Option<i64> {
    let payload: OpenAiBudgetPayload = serde_json::from_str(payload_json).ok()?;
    Some(payload.messages.iter().fold(0i64, |total, message| {
        let tool_tokens = message
            .tool_calls
            .as_deref()
            .unwrap_or(&[])
            .iter()
            .fold(0i64, |sum, call| sum.saturating_add(content_tokens(call)));
        let reasoning_tokens = message
            .reasoning_content
            .as_deref()
            .map(text_tokens)
            .unwrap_or(0);
        total
            .saturating_add(MESSAGE_OVERHEAD_TOKENS)
            .saturating_add(content_tokens(&message.content))
            .saturating_add(tool_tokens)
            .saturating_add(reasoning_tokens)
    }))
}

#[derive(Debug, Deserialize)]
struct AnthropicBudgetMessage {
    content: Value,
}

#[derive(Debug, Deserialize)]
struct AnthropicBudgetPayload {
    system: String,
    messages: Vec<AnthropicBudgetMessage>,
}

/// `estimatedInputTokens(AnthropicRequest)`:
/// `TokenEstimate.of(system) + sum(8 + contentTokens(content))`.
pub fn estimate_anthropic_input_tokens(payload_json: &str) -> Option<i64> {
    let payload: AnthropicBudgetPayload = serde_json::from_str(payload_json).ok()?;
    let system_tokens = text_tokens(&payload.system);
    Some(payload.messages.iter().fold(system_tokens, |total, message| {
        total
            .saturating_add(MESSAGE_OVERHEAD_TOKENS)
            .saturating_add(content_tokens(&message.content))
    }))
}

/// Typed result of the pre-flight budget check.
///
/// `output_tokens` is `None` only when the check was skipped because
/// `context_window` is absent or non-positive; in that case `allowed` is
/// always `true`. `context_window` is echoed only for a positive window.
#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BudgetVerdict {
    pub allowed: bool,
    pub input_tokens: i64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub output_tokens: Option<i32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub context_window: Option<i32>,
}

/// `validateRequestBudget(...)` as a typed verdict (no exception / resource
/// text in the core).
///
/// Kotlin: `if (contextWindow == null || contextWindow <= 0) return`;
/// `output = maxTokens?.takeIf { it > 0 } ?: minOf(4096, contextWindow / 8,
/// maxOutputTokens ?: Int.MAX_VALUE)`; reject when
/// `inputTokens + output > contextWindow`.
pub fn verdict(
    input_tokens: i64,
    max_tokens: Option<i32>,
    context_window: Option<i32>,
    max_output_tokens: Option<i32>,
) -> BudgetVerdict {
    let Some(window) = context_window.filter(|window| *window > 0) else {
        return BudgetVerdict {
            allowed: true,
            input_tokens,
            output_tokens: None,
            context_window: None,
        };
    };
    let default_output = DEFAULT_OUTPUT_TOKENS
        .min(window / 8)
        .min(max_output_tokens.unwrap_or(i32::MAX));
    let output = max_tokens.filter(|tokens| *tokens > 0).unwrap_or(default_output);
    let allowed = input_tokens as i128 + output as i128 <= window as i128;
    BudgetVerdict {
        allowed,
        input_tokens,
        output_tokens: Some(output),
        context_window: Some(window),
    }
}

/// JSON form of [`verdict`] for the FFI boundary: `{allowed, inputTokens,
/// outputTokens?, contextWindow?}`. The structure only contains integers and
/// booleans, so serialization cannot fail.
pub fn verdict_json(
    input_tokens: i64,
    max_tokens: Option<i32>,
    context_window: Option<i32>,
    max_output_tokens: Option<i32>,
) -> String {
    serde_json::to_string(&verdict(
        input_tokens,
        max_tokens,
        context_window,
        max_output_tokens,
    ))
    .expect("request budget verdict serializes")
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn verdict_json_value(
        input: i64,
        max: Option<i32>,
        window: Option<i32>,
        max_output: Option<i32>,
    ) -> Value {
        serde_json::from_str(&verdict_json(input, max, window, max_output)).unwrap()
    }

    #[test]
    fn content_tokens_primitives_match_token_estimate_of() {
        assert_eq!(content_tokens(&json!("abc")), 1);
        assert_eq!(content_tokens(&json!("abc")), text_tokens("abc"));
        assert_eq!(content_tokens(&json!("")), 0);
        assert_eq!(content_tokens(&json!("中")), 1);
        assert_eq!(content_tokens(&json!("中中")), 1);
        assert_eq!(content_tokens(&json!("中中中")), 2);
        assert_eq!(content_tokens(&json!("a".repeat(400))), 100);
        assert_eq!(content_tokens(&json!("x".repeat(300_000))), 75_000);
        // Non-string primitives use Kotlin JsonPrimitive.content text.
        assert_eq!(content_tokens(&json!(123)), 1);
        assert_eq!(content_tokens(&json!(true)), 1);
        assert_eq!(content_tokens(&json!(false)), 1);
        assert_eq!(content_tokens(&json!(null)), text_tokens("null"));
        assert_eq!(content_tokens(&json!(1.5)), 1);
    }

    #[test]
    fn content_tokens_images_are_flat_1024_including_nested_and_image_url() {
        let image = json!({"type": "image", "source": {"type": "base64", "data": "A".repeat(100_000)}});
        assert_eq!(content_tokens(&image), 1024);

        let image_url = json!({
            "type": "image_url",
            "image_url": {"url": format!("data:image/jpeg;base64,{}", "A".repeat(100_000)), "detail": "high"}
        });
        assert_eq!(content_tokens(&image_url), 1024);

        // The flat cost applies wherever the image object sits.
        assert_eq!(content_tokens(&json!([{"type": "image"}, {"type": "image_url"}])), 2048);
        assert_eq!(
            content_tokens(&json!({"wrapper": {"nested": [{"type": "image", "data": "A".repeat(50_000)}]}})),
            1024
        );
        // No image bytes are counted in the enclosing object.
        assert_eq!(
            content_tokens(&json!({"type": "text", "text": "a".repeat(400), "source": {"data": "A".repeat(50_000)}})),
            100 + text_tokens(&"A".repeat(50_000))
        );
    }

    #[test]
    fn content_tokens_objects_skip_type_and_signature_at_every_level() {
        // Anthropic thinking block: signature is not counted; only thinking text.
        assert_eq!(
            content_tokens(&json!({
                "type": "thinking",
                "thinking": "中".repeat(150),
                "signature": "s".repeat(10_000)
            })),
            100
        );
        // Text block: only the text value.
        assert_eq!(
            content_tokens(&json!({"type": "text", "text": "a".repeat(400), "signature": "s".repeat(10_000)})),
            100
        );
        // Tool-call object: top-level type skipped; function object sums name + arguments.
        assert_eq!(
            content_tokens(&json!({
                "id": "call_1",
                "type": "function",
                "function": {"name": "lookup", "arguments": "a".repeat(400)}
            })),
            2 + 2 + 100
        );
        // A numeric or array "type" is not the image marker; it is skipped as a key anyway.
        assert_eq!(
            content_tokens(&json!({"type": 3, "text": "a".repeat(400)})),
            100
        );
        assert_eq!(
            content_tokens(&json!({"type": ["image"], "text": "a".repeat(400)})),
            100
        );
        // Empty containers cost nothing.
        assert_eq!(content_tokens(&json!({})), 0);
        assert_eq!(content_tokens(&json!([])), 0);
        assert_eq!(content_tokens(&json!({"type": "text"})), 0);
        assert_eq!(content_tokens(&json!({"type": "text", "text": ""})), 0);
    }

    #[test]
    fn content_tokens_json_rejects_malformed_input() {
        assert_eq!(content_tokens_json("\"abc\""), Some(1));
        assert_eq!(content_tokens_json("null"), Some(1));
        assert_eq!(content_tokens_json(""), None);
        assert_eq!(content_tokens_json("{"), None);
        assert_eq!(content_tokens_json("undefined"), None);
    }

    #[test]
    fn estimate_input_tokens_matches_old_kotlin_vectors() {
        // Old RequestBudgetTest: two system texts + a user text with an image.
        let payload = json!({
            "messages": [
                {"role": "system", "content": "中".repeat(1500)},
                {"role": "system", "content": "a".repeat(4000)},
                {"role": "user", "content": [
                    {"type": "text", "text": "b".repeat(4000)},
                    {"type": "image_url", "image_url": {
                        "url": format!("data:image/jpeg;base64,{}", "A".repeat(100_000)),
                        "detail": "high"
                    }}
                ]}
            ]
        });
        assert_eq!(estimate_input_tokens(&payload.to_string()), Some(4048));

        // Old Anthropic vector: system + assistant [text, thinking+signature, image].
        let anthropic = json!({
            "system": "a".repeat(400),
            "messages": [{"role": "assistant", "content": [
                {"type": "text", "text": "a".repeat(400)},
                {"type": "thinking", "thinking": "中".repeat(150), "signature": "s".repeat(10_000)},
                {"type": "image", "source": {"data": "A".repeat(10_000)}}
            ]}]
        });
        assert_eq!(estimate_anthropic_input_tokens(&anthropic.to_string()), Some(1332));

        // The 300k-Chinese user text used by the oversized-request test.
        let huge = json!({"messages": [{"role": "user", "content": "中".repeat(300_000)}]});
        assert_eq!(estimate_input_tokens(&huge.to_string()), Some(200_008));
    }

    #[test]
    fn estimate_input_tokens_weighs_tool_calls_and_reasoning_separately() {
        let arg = "a".repeat(400);
        let payload = json!({
            "messages": [{
                "role": "assistant",
                "content": "hello",
                "toolCalls": [{
                    "id": "call_1",
                    "type": "function",
                    "function": {"name": "lookup", "arguments": arg}
                }],
                "reasoningContent": "a".repeat(400)
            }]
        });
        // 8 + content(hello)=1 + toolCall(id 2 + name 2 + arguments 100) + reasoning 100.
        assert_eq!(estimate_input_tokens(&payload.to_string()), Some(213));

        // Each tool call is rounded separately: "aa" weighs 6 → 1 token each,
        // whereas both concatenated (weight 12) would also round to 1.
        let calls = json!({"messages": [{"content": "", "toolCalls": ["aa", "aa"]}]});
        assert_eq!(estimate_input_tokens(&calls.to_string()), Some(8 + 2));
        let as_array = json!({"messages": [{"content": ["aa", "aa"]}]});
        assert_eq!(estimate_input_tokens(&as_array.to_string()), Some(8 + 2));
        // While one longer tool call still counts.
        let one = json!({"messages": [{"content": "", "toolCalls": ["a".repeat(400)]}]});
        assert_eq!(estimate_input_tokens(&one.to_string()), Some(108));

        // reasoningContent uses TokenEstimate.of independently of the content.
        let reasoning = json!({"messages": [{"content": "abc", "reasoningContent": "a".repeat(400)}]});
        assert_eq!(estimate_input_tokens(&reasoning.to_string()), Some(8 + 1 + 100));
        let empty_reasoning = json!({"messages": [{"content": "abc", "reasoningContent": ""}]});
        assert_eq!(estimate_input_tokens(&empty_reasoning.to_string()), Some(9));
    }

    #[test]
    fn estimate_input_tokens_null_or_missing_optional_fields() {
        let plain = json!({"messages": [{"content": "a".repeat(400)}]});
        assert_eq!(estimate_input_tokens(&plain.to_string()), Some(108));
        let nulls = json!({"messages": [{
            "content": "a".repeat(400),
            "toolCalls": null,
            "reasoningContent": null
        }]});
        assert_eq!(estimate_input_tokens(&nulls.to_string()), Some(108));
        let empty_calls = json!({"messages": [{"content": "a".repeat(400), "toolCalls": []}]});
        assert_eq!(estimate_input_tokens(&empty_calls.to_string()), Some(108));
        assert_eq!(estimate_input_tokens(r#"{"messages":[]}"#), Some(0));
        // JsonNull content still weighs as Kotlin's JsonNull.content ("null").
        let null_content = json!({"messages": [{"content": null}]});
        assert_eq!(estimate_input_tokens(&null_content.to_string()), Some(8 + 1));
    }

    #[test]
    fn estimate_input_tokens_rejects_malformed_payloads() {
        assert_eq!(estimate_input_tokens(""), None);
        assert_eq!(estimate_input_tokens("not json"), None);
        assert_eq!(estimate_input_tokens("{}"), None);
        assert_eq!(estimate_input_tokens("[]"), None);
        assert_eq!(estimate_input_tokens(r#"{"messages":{}}"#), None);
        assert_eq!(estimate_input_tokens(r#"{"messages":[{"toolCalls":[]}]}"#), None);
        assert_eq!(
            estimate_input_tokens(r#"{"messages":[{"content":"x","reasoningContent":5}]}"#),
            None
        );
        assert_eq!(
            estimate_input_tokens(r#"{"messages":[{"content":"x","toolCalls":"x"}]}"#),
            None
        );
    }

    #[test]
    fn estimate_anthropic_input_tokens_rules_and_malformed_input() {
        let empty = json!({"system": "", "messages": []});
        assert_eq!(estimate_anthropic_input_tokens(&empty.to_string()), Some(0));

        let simple = json!({
            "system": "中".repeat(1500),
            "messages": [
                {"role": "user", "content": "a".repeat(400)},
                {"role": "assistant", "content": [{"type": "text", "text": "b".repeat(4000)}]}
            ]
        });
        // system 1000 + (8 + 100) + (8 + 1000).
        assert_eq!(estimate_anthropic_input_tokens(&simple.to_string()), Some(2116));

        // Messages only need content; roles and unknown fields are ignored.
        let content_only = json!({"system": "abc", "messages": [{"content": "abc"}]});
        assert_eq!(estimate_anthropic_input_tokens(&content_only.to_string()), Some(1 + 8 + 1));

        assert_eq!(estimate_anthropic_input_tokens("{}"), None);
        assert_eq!(estimate_anthropic_input_tokens(r#"{"messages":[]}"#), None);
        assert_eq!(estimate_anthropic_input_tokens(r#"{"system":""}"#), None);
        assert_eq!(estimate_anthropic_input_tokens(r#"{"system":5,"messages":[]}"#), None);
        assert_eq!(estimate_anthropic_input_tokens(r#"{"system":"","messages":[{}]}"#), None);
        assert_eq!(estimate_anthropic_input_tokens("[]"), None);
    }

    #[test]
    fn verdict_skips_check_without_positive_context_window() {
        for window in [None, Some(0), Some(-1), Some(i32::MIN)] {
            let result = verdict(i64::MAX, Some(1), window, Some(1));
            assert_eq!(
                result,
                BudgetVerdict {
                    allowed: true,
                    input_tokens: i64::MAX,
                    output_tokens: None,
                    context_window: None,
                },
                "window {window:?}"
            );
            let raw = verdict_json(1_000_000, Some(1), window, Some(1));
            assert_eq!(
                serde_json::from_str::<Value>(&raw).unwrap(),
                json!({"allowed": true, "inputTokens": 1_000_000}),
                "window {window:?}"
            );
        }
    }

    #[test]
    fn verdict_boundaries_match_old_validate_request_budget() {
        // (input, maxTokens, window, maxOutput, allowed, output)
        let cases: &[(i64, Option<i32>, Option<i32>, Option<i32>, bool, i32)] = &[
            // Explicit maxTokens: input + output <= window.
            (4048, Some(1000), Some(5048), None, true, 1000),
            (4048, Some(1001), Some(5048), None, false, 1001),
            (0, Some(1_000_000), Some(1000), None, false, 1_000_000),
            // Default output = min(4096, window / 8, maxOutput ?: Int.MAX_VALUE).
            (0, None, Some(4096), None, true, 512),
            (3584, None, Some(4096), None, true, 512),
            (3585, None, Some(4096), None, false, 512),
            (123_904, None, Some(128_000), None, true, 4096),
            (123_905, None, Some(128_000), None, false, 4096),
            (126_000, None, Some(128_000), Some(2000), true, 2000),
            (126_001, None, Some(128_000), Some(2000), false, 2000),
            (7168, None, Some(8192), None, true, 1024),
            (7169, None, Some(8192), None, false, 1024),
            (88, None, Some(100), None, true, 12),
            (89, None, Some(100), None, false, 12),
            // Tiny windows: window / 8 truncates to 0.
            (7, None, Some(7), None, true, 0),
            (8, None, Some(7), None, false, 0),
            (4, Some(3), Some(7), None, true, 3),
            (5, Some(3), Some(7), None, false, 3),
            (0, None, Some(1), None, true, 0),
            (2, None, Some(1), None, false, 0),
            (0, None, Some(2), None, true, 0),
            (3, None, Some(2), None, false, 0),
            // Non-positive maxTokens falls back to the default allowance.
            (4048, Some(0), Some(5048), None, true, 631),
            (4048, Some(-7), Some(5048), None, true, 631),
            (4417, Some(0), Some(5048), None, true, 631),
            (4418, Some(0), Some(5048), None, false, 631),
            // A negative maxOutputTokens is honoured by min() (old Kotlin behaviour).
            (1005, None, Some(1000), Some(-5), true, -5),
            (1006, None, Some(1000), Some(-5), false, -5),
            (0, None, Some(7), Some(0), true, 0),
            (7, None, Some(7), Some(0), true, 0),
            (8, None, Some(7), Some(0), false, 0),
            // Huge maxOutputTokens is capped by 4096 / window / 8.
            (0, None, Some(128_000), Some(i32::MAX), true, 4096),
            (123_905, None, Some(128_000), Some(i32::MAX), false, 4096),
            // Huge / negative input never wraps around the comparison.
            (i64::MAX, None, Some(128_000), None, false, 4096),
            (i32::MAX as i64, Some(i32::MAX), Some(128_000), None, false, i32::MAX),
            (-100, None, Some(100), None, true, 12),
            (i64::MIN, None, Some(128_000), None, true, 4096),
        ];
        for &(input, max, window, max_output, allowed, output) in cases {
            let result = verdict(input, max, window, max_output);
            assert_eq!(result.allowed, allowed, "input={input} max={max:?} window={window:?} maxOutput={max_output:?}");
            assert_eq!(result.output_tokens, Some(output), "input={input} max={max:?} window={window:?} maxOutput={max_output:?}");
            assert_eq!(result.context_window, window, "input={input}");
            assert_eq!(result.input_tokens, input, "input={input}");
        }
    }

    #[test]
    fn verdict_json_shape_reports_numbers_for_the_host_exception() {
        let raw = verdict_json(4048, Some(1001), Some(5048), None);
        assert_eq!(
            serde_json::from_str::<Value>(&raw).unwrap(),
            json!({
                "allowed": false,
                "inputTokens": 4048,
                "outputTokens": 1001,
                "contextWindow": 5048
            })
        );
        let ok = verdict_json(4048, Some(1000), Some(5048), None);
        assert_eq!(
            serde_json::from_str::<Value>(&ok).unwrap(),
            json!({
                "allowed": true,
                "inputTokens": 4048,
                "outputTokens": 1000,
                "contextWindow": 5048
            })
        );
        // The oversized-request boundary from the old RequestBudgetTest.
        assert_eq!(verdict_json_value(4048, Some(1001), Some(5048), None)["allowed"], json!(false));
        assert_eq!(verdict_json_value(200_008, None, Some(128_000), None)["allowed"], json!(false));
        assert_eq!(verdict_json_value(200_008, None, Some(128_000), None)["outputTokens"], json!(4096));
    }
}
