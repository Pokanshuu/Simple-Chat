//! P1-2 + P2-6 `net_policy` UniFFI surface: error classification / degrade
//! retry policy, request budget, and pricing.
//!
//! All rules live in `chat-core`:
//!
//! * `chat_core::error_rules` — HTTP status → category, provider-message
//!   keyword categories, `canRetryWithoutAttachmentsAndTools`, empty-message
//!   rejection, raw-network-error recognition, cleartext refusal, 300-unit
//!   abbreviation, hint merging, and the `httpErrorText` / `serverErrorText`
//!   decision trees as JSON plans, plus the P1-2 residual compaction-summary
//!   failure classification / input-limit extraction (`{kind, inputLimit}`);
//! * `chat_core::request_budget` — outgoing token estimation (`+8` per
//!   message, tool calls, reasoning, image 1024) and the pre-flight budget
//!   verdict;
//! * `chat_core::pricing` — cache-hit / cache-miss / output rates, clamping
//!   and `cost`.
//!
//! This module only widens them into primitive UniFFI types (`String`,
//! `Option<String>`, `i32`, `i64`, `f64`, `bool`). Every export is
//! synchronous and pure.
//!
//! What stays on the host (see `docs/ERROR-POLICY.md`):
//!
//! * exception → kind mapping (`UnknownHostException` / timeout / SSL /
//!   cleartext / generic `IOException`) and resource-ID/text tables;
//! * rendering the JSON error plans with localized text, including the
//!   "raw differs from localized hints" comparison;
//! * HTTP/SSE transport, retry scheduling, `Pricing.format` and
//!   `AppTextException`.
//!
//! Wire contract summary (Kotlin names in parentheses):
//!
//! | export | Kotlin | returns |
//! | --- | --- | --- |
//! | `net_http_status_category(code)` | `netHttpStatusCategory` | category code or `None` |
//! | `net_provider_hint(server_message)` | `netProviderHint` | category code or `None` |
//! | `net_can_retry_without_attachments_and_tools(code, server_message)` | `netCanRetryWithoutAttachmentsAndTools` | `bool` |
//! | `net_is_empty_messages_rejection(message)` | `netIsEmptyMessagesRejection` | `bool` |
//! | `net_is_raw_network_error(text)` | `netIsRawNetworkError` | `bool` |
//! | `net_is_cleartext_refusal(message)` | `netIsCleartextRefusal` | `bool` |
//! | `net_abbreviate_provider_message(message)` | `netAbbreviateProviderMessage` | display text |
//! | `net_compose_provider_error_text(status_hint, provider_hint, raw_detail, separator)` | `netComposeProviderErrorText` | merged text |
//! | `net_http_error_plan(code, server_message, large_request)` | `netHttpErrorPlan` | JSON plan |
//! | `net_server_error_plan(server_message)` | `netServerErrorPlan` | JSON plan |
//! | `net_compaction_failure_plan(code, server_message, retryable)` | `netCompactionFailurePlan` | JSON `{kind, inputLimit?}` |
//! | `request_budget_estimate(payload_json)` | `requestBudgetEstimate` | token count or `None` |
//! | `request_budget_estimate_anthropic(payload_json)` | `requestBudgetEstimateAnthropic` | token count or `None` |
//! | `request_budget_content_tokens(content_json)` | `requestBudgetContentTokens` | token count or `None` |
//! | `request_budget_verdict(input_tokens, max_tokens, context_window, max_output_tokens)` | `requestBudgetVerdict` | JSON verdict |
//! | `pricing_cost(prompt_tokens, completion_tokens, cache_hit_tokens)` | `pricingCost` | estimated CNY |

use chat_core::error_rules;
use chat_runtime::search_consistency;
use chat_core::pricing;
use chat_core::request_budget;

/// Category for `httpStatusRes(code)`: `"badRequest"` (400/422), `"timeout"`
/// (408), `"unsupportedFile"` (415), `"fileExpired"` (410), `"unauthorized"`
/// (401), `"paymentRequired"` (402), `"forbidden"` (403), `"notFound"` (404),
/// `"tooLarge"` (413), `"rateLimited"` (429) or `"serverBusy"` (500–599).
/// `None` for other statuses (host falls back to server text / status
/// fallback). The host maps each code to its localized resource.
#[uniffi::export]
pub fn net_http_status_category(code: i32) -> Option<String> {
    error_rules::http_status_category(code).map(|category| category.as_str().to_string())
}

/// Category for `providerHintRes(serverMessage)` after trim + lowercase and
/// the first-match-wins keyword table: `"contentRisk"`,
/// `"deepseekFlashFeature"`, `"fileExpired"`, `"fileFormat"`, `"badRequest"`,
/// `"unauthorized"`, `"providerAuth"`, `"noChannel"`, `"modelNotFound"`,
/// `"quota"`, `"rateLimit"`, `"tooLarge"`, `"contextLength"` or
/// `"emptyMessages"`. `None` when nothing matches (or the message is blank).
#[uniffi::export]
pub fn net_provider_hint(server_message: Option<String>) -> Option<String> {
    error_rules::provider_hint(server_message.as_deref()).map(|hint| hint.as_str().to_string())
}

/// Old `canRetryWithoutAttachmentsAndTools`: only 4xx except 401/403/408/429,
/// non-blank message without credential/quota/context/model-missing wording,
/// mentioning an optional feature or (`413`) payload-too-large. When `true`,
/// the stream attempt may drop attachments/tools and retry once.
#[uniffi::export]
pub fn net_can_retry_without_attachments_and_tools(
    code: Option<i32>,
    server_message: Option<String>,
) -> bool {
    error_rules::can_retry_without_attachments_and_tools(code, server_message.as_deref())
}

/// Old `isEmptyMessagesRejection`: case-insensitive substring
/// `"messages: at least one message is required"` (no trim).
#[uniffi::export]
pub fn net_is_empty_messages_rejection(message: Option<String>) -> bool {
    error_rules::is_empty_messages_rejection(message.as_deref())
}

/// Old `isRawNetworkError`: trimmed/lowercased text contains a definite
/// OkHttp/socket/TLS fragment (for translating legacy persisted errors).
#[uniffi::export]
pub fn net_is_raw_network_error(text: Option<String>) -> bool {
    error_rules::is_raw_network_error(text.as_deref())
}

/// Old `isCleartextRefusal(message)`: case-insensitive `"cleartext"` +
/// `"not permitted"` substring pair (OkHttp's blocked plain-HTTP message).
/// The host still decides that an `IOException` carries this kind.
#[uniffi::export]
pub fn net_is_cleartext_refusal(message: Option<String>) -> bool {
    error_rules::is_cleartext_refusal(message.as_deref())
}

/// Old `abbreviateProviderMessage`: over 300 UTF-16 code units, cut without
/// splitting a surrogate pair, Kotlin `trimEnd()`, append `…`.
#[uniffi::export]
pub fn net_abbreviate_provider_message(message: String) -> String {
    error_rules::abbreviate_provider_message(&message)
}

/// Old `composeProviderErrorText`: join non-blank, distinct `statusHint` and
/// `providerHint` with `separator`, then append `rawDetail` verbatim (no
/// separator). Blank hints are ignored; `providerHint` may be blank.
#[uniffi::export]
pub fn net_compose_provider_error_text(
    status_hint: Option<String>,
    provider_hint: String,
    raw_detail: Option<String>,
    separator: String,
) -> String {
    error_rules::compose_provider_error_text(
        status_hint.as_deref(),
        &provider_hint,
        raw_detail.as_deref(),
        &separator,
    )
}

/// Old `httpErrorText(code, serverMessage, largeRequest)` decision tree as a
/// JSON plan: `{kind, code, status?, provider?, raw?, rawAbbreviated?}`.
/// Kinds: `unauthorized`, `parameterDetail`, `providerHint`, `statusOrRaw`,
/// `largeRequest`. `raw` is the trimmed server message; `rawAbbreviated` is
/// its 300-unit display form. The host resolves resources and renders.
#[uniffi::export]
pub fn net_http_error_plan(code: i32, server_message: Option<String>, large_request: bool) -> String {
    error_rules::http_error_plan_json(code, server_message.as_deref(), large_request)
}

/// Old `serverErrorText(serverMessage)` decision tree as the same JSON plan
/// shape (`code` is 0): kinds `network` (blank), `raw` (unknown text returned
/// unchanged), `unauthorized`, `providerHint`.
#[uniffi::export]
pub fn net_server_error_plan(server_message: Option<String>) -> String {
    error_rules::server_error_plan_json(server_message.as_deref())
}

/// P1-2 residual: old `compactionFailure(event)` for compaction-summary
/// requests as a JSON plan `{kind, inputLimit?}`.
///
/// `kind` is `"INPUT_LIMIT"`, `"TRANSIENT"` or `"PERMANENT"` (the Kotlin
/// `CompactionFailureKind` wire names). `inputLimit` is present only for
/// `INPUT_LIMIT` and only when the raw message contains a positive limit under
/// the two legacy patterns (e.g. `max 32768 tokens`, `maximum context length
/// is 32,768 tokens`, `4096 token maximum`).
///
/// Reuses the shared status/provider-hint tables; the host maps `kind` back to
/// its enum, keeps `event`/localized text, and owns the batch retry policy and
/// stream collection. Order: 401/402/403/404 or auth/quota/model/no-channel
/// hints → PERMANENT; context/too-large hints or 413 → INPUT_LIMIT; retryable,
/// 429/5xx, rate-limit hint or `overloaded` wording → TRANSIENT; else
/// PERMANENT. See `docs/ERROR-POLICY.md` §2.7.
#[uniffi::export]
pub fn net_compaction_failure_plan(
    code: Option<i32>,
    server_message: Option<String>,
    retryable: bool,
) -> String {
    error_rules::compaction_failure_plan_json(code, server_message.as_deref(), retryable)
}

/// Old `estimatedInputTokens(messages)`: wire
/// `{"messages":[{"content":<JsonElement>,"toolCalls":[<JsonElement>...]?,
/// "reasoningContent":"..."?}]}` → total tokens. `None` for malformed wire
/// input (the host wrapper raises; there is no Kotlin fallback).
#[uniffi::export]
pub fn request_budget_estimate(payload_json: String) -> Option<i64> {
    request_budget::estimate_input_tokens(&payload_json)
}

/// Old `estimatedInputTokens(AnthropicRequest)`: wire
/// `{"system":"...","messages":[{"content":<JsonElement>}]}` →
/// `TokenEstimate.of(system) + sum(8 + contentTokens(content))`.
#[uniffi::export]
pub fn request_budget_estimate_anthropic(payload_json: String) -> Option<i64> {
    request_budget::estimate_anthropic_input_tokens(&payload_json)
}

/// Old `contentTokens(JsonElement)` for one JSON element: primitive text
/// tokens, array sum, image/image_url object → 1024, other objects → values
/// except `type`/`signature`. `None` for malformed JSON.
#[uniffi::export]
pub fn request_budget_content_tokens(content_json: String) -> Option<i64> {
    request_budget::content_tokens_json(&content_json)
}

/// Old `validateRequestBudget` as a JSON verdict:
/// `{allowed, inputTokens, outputTokens?, contextWindow?}`. With no/zero/
/// negative window the check is skipped (`allowed: true`, both optional fields
/// omitted). Otherwise `outputTokens = maxTokens (if > 0) else
/// min(4096, window / 8, maxOutputTokens ?: Int.MAX_VALUE)` and
/// `allowed = inputTokens + outputTokens <= window`. The host throws
/// `AppTextException(error_context_budget, input, output, window)` when
/// `!allowed`.
#[uniffi::export]
pub fn request_budget_verdict(
    input_tokens: i64,
    max_tokens: Option<i32>,
    context_window: Option<i32>,
    max_output_tokens: Option<i32>,
) -> String {
    request_budget::verdict_json(
        input_tokens,
        max_tokens,
        context_window,
        max_output_tokens,
    )
}

/// Old `Pricing.cost(promptTokens, completionTokens, cacheHitTokens)` in CNY:
/// cache-hit input ¥0.50 / cache-miss input ¥2.00 / output ¥8.00 per million
/// tokens. Negative counts clamp to zero; `cacheHitTokens` clamps to
/// `0..=promptTokens`; `None` counts all prompt tokens as cache-miss. The
/// host keeps `Pricing.format`.
#[uniffi::export]
pub fn pricing_cost(
    prompt_tokens: i32,
    completion_tokens: i32,
    cache_hit_tokens: Option<i32>,
) -> f64 {
    pricing::cost(prompt_tokens, completion_tokens, cache_hit_tokens)
}

/// P2-5: whether the answer claims web search is off/disabled.
#[uniffi::export]
pub fn search_claims_is_off(text: String) -> bool {
    search_consistency::claims_search_is_off(&text)
}

/// P2-5: whether the answer explicitly denies having web-search capability.
#[uniffi::export]
pub fn search_denies_capability(text: String) -> bool {
    search_consistency::denies_search_capability(&text)
}

/// P2-5: at least one non-failed search block with results.
/// `blocks_json` is `[{"type":"search_result","failed":false,"resultCount":1}, ...]`.
#[uniffi::export]
pub fn search_has_successful_web_search(blocks_json: String) -> bool {
    search_consistency::has_successful_web_search(&blocks_json)
}

/// P2-5: locally generated withheld-search notice (marker or legacy prefixes).
#[uniffi::export]
pub fn search_is_withheld_answer(content: String, stop_reason: Option<String>) -> bool {
    search_consistency::is_withheld_search_answer(&content, stop_reason.as_deref())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn parse(raw: &str) -> Value {
        serde_json::from_str(raw).expect("valid JSON")
    }

    #[test]
    fn classification_and_retry_wire_contract() {
        // HTTP status → category.
        assert_eq!(net_http_status_category(400), Some("badRequest".into()));
        assert_eq!(net_http_status_category(422), Some("badRequest".into()));
        assert_eq!(net_http_status_category(408), Some("timeout".into()));
        assert_eq!(net_http_status_category(415), Some("unsupportedFile".into()));
        assert_eq!(net_http_status_category(410), Some("fileExpired".into()));
        assert_eq!(net_http_status_category(401), Some("unauthorized".into()));
        assert_eq!(net_http_status_category(402), Some("paymentRequired".into()));
        assert_eq!(net_http_status_category(403), Some("forbidden".into()));
        assert_eq!(net_http_status_category(404), Some("notFound".into()));
        assert_eq!(net_http_status_category(413), Some("tooLarge".into()));
        assert_eq!(net_http_status_category(429), Some("rateLimited".into()));
        assert_eq!(net_http_status_category(500), Some("serverBusy".into()));
        assert_eq!(net_http_status_category(503), Some("serverBusy".into()));
        assert_eq!(net_http_status_category(599), Some("serverBusy".into()));
        assert_eq!(net_http_status_category(418), None);
        assert_eq!(net_http_status_category(499), None);
        assert_eq!(net_http_status_category(600), None);

        // Provider message → category (old NetworkErrorsTest vectors).
        assert_eq!(
            net_provider_hint(Some("Content Exists Risk".into())),
            Some("contentRisk".into())
        );
        assert_eq!(
            net_provider_hint(Some(
                "The server-side tool calls (deepseek_web_search, deepseek_read_url) and the title generation feature are unavailable for model deepseek-v4-pro. Please use deepseek-flash instead.".into()
            )),
            Some("deepseekFlashFeature".into())
        );
        assert_eq!(
            net_provider_hint(Some("File does not exist".into())),
            Some("fileExpired".into())
        );
        assert_eq!(
            net_provider_hint(Some("password-protected document".into())),
            Some("fileFormat".into())
        );
        assert_eq!(
            net_provider_hint(Some("messages: at least one message is required (request_id: example)".into())),
            Some("emptyMessages".into())
        );
        assert_eq!(
            net_provider_hint(Some("No available channel for model deepseek-flash".into())),
            Some("noChannel".into())
        );
        assert_eq!(
            net_provider_hint(Some("invalid api key".into())),
            Some("unauthorized".into())
        );
        assert_eq!(
            net_provider_hint(Some("Authentication Fails (governor)".into())),
            Some("providerAuth".into())
        );
        assert_eq!(
            net_provider_hint(Some("model not found".into())),
            Some("modelNotFound".into())
        );
        assert_eq!(
            net_provider_hint(Some("Insufficient balance".into())),
            Some("quota".into())
        );
        assert_eq!(
            net_provider_hint(Some("Rate limit reached for requests".into())),
            Some("rateLimit".into())
        );
        assert_eq!(
            net_provider_hint(Some("Request body too large".into())),
            Some("tooLarge".into())
        );
        assert_eq!(
            net_provider_hint(Some("prompt is too long: 150000 tokens".into())),
            Some("contextLength".into())
        );
        assert_eq!(net_provider_hint(Some("Please write a poem about balance".into())), None);
        assert_eq!(net_provider_hint(Some("HTTP 400: invalid request parameter".into())), None);
        assert_eq!(net_provider_hint(Some("   ".into())), None);
        assert_eq!(net_provider_hint(None), None);

        // Degrade-retry matrix (old NetworkErrorsTest + fatal-keyword vetoes).
        assert!(net_can_retry_without_attachments_and_tools(
            Some(400),
            Some("Content Exists Risk".into())
        ));
        assert!(net_can_retry_without_attachments_and_tools(
            Some(422),
            Some("deepseek_web_search is unavailable".into())
        ));
        assert!(net_can_retry_without_attachments_and_tools(
            Some(413),
            Some("request body too large".into())
        ));
        assert!(net_can_retry_without_attachments_and_tools(
            Some(400),
            Some("UNSUPPORTED TOOL".into())
        ));
        assert!(!net_can_retry_without_attachments_and_tools(
            Some(401),
            Some("invalid api key".into())
        ));
        assert!(!net_can_retry_without_attachments_and_tools(
            Some(400),
            Some("unknown model".into())
        ));
        assert!(!net_can_retry_without_attachments_and_tools(
            Some(503),
            Some("upstream unavailable".into())
        ));
        assert!(!net_can_retry_without_attachments_and_tools(
            None,
            Some("socket reset".into())
        ));
        assert!(!net_can_retry_without_attachments_and_tools(
            Some(400),
            Some("context length exceeded, unsupported tool".into())
        ));
        assert!(!net_can_retry_without_attachments_and_tools(
            Some(413),
            Some("too big".into())
        ));
        assert!(!net_can_retry_without_attachments_and_tools(
            Some(400),
            Some("   ".into())
        ));
        assert!(!net_can_retry_without_attachments_and_tools(Some(400), None));

        // Empty-message rejection, raw network error, cleartext refusal.
        assert!(net_is_empty_messages_rejection(Some(
            "Messages: At Least One Message Is Required".into()
        )));
        assert!(!net_is_empty_messages_rejection(Some("model not found".into())));
        assert!(!net_is_empty_messages_rejection(None));

        assert!(net_is_raw_network_error(Some(
            "stream was reset: INTERNAL_ERROR".into()
        )));
        assert!(net_is_raw_network_error(Some("Software caused connection abort".into())));
        assert!(net_is_raw_network_error(Some("SSLHandshakeException: bad cert".into())));
        assert!(!net_is_raw_network_error(Some(
            "No available channel for model deepseek-flash".into()
        )));
        assert!(!net_is_raw_network_error(Some("".into())));
        assert!(!net_is_raw_network_error(None));

        assert!(net_is_cleartext_refusal(Some(
            "CLEARTEXT communication to 127.0.0.1 not permitted by network security policy".into()
        )));
        assert!(!net_is_cleartext_refusal(Some("stream was reset: INTERNAL_ERROR".into())));
        assert!(!net_is_cleartext_refusal(None));

        // Abbreviation and merging.
        assert_eq!(net_abbreviate_provider_message("model not found".into()), "model not found");
        let long = "x".repeat(301);
        assert_eq!(
            net_abbreviate_provider_message(long),
            format!("{}…", "x".repeat(300))
        );
        assert_eq!(
            net_abbreviate_provider_message(format!("{}😀", "a".repeat(299))),
            format!("{}…", "a".repeat(299))
        );
        assert_eq!(
            net_compose_provider_error_text(
                Some("HTTP 401".into()),
                "服务商鉴权失败：请检查 Key".into(),
                Some("（服务端原文：Authentication Fails (governor)）".into()),
                "：".into(),
            ),
            "HTTP 401：服务商鉴权失败：请检查 Key（服务端原文：Authentication Fails (governor)）"
        );
        assert_eq!(
            net_compose_provider_error_text(
                Some("请求太频繁，请稍后再试".into()),
                "请求太频繁，请稍后再试".into(),
                None,
                "：".into(),
            ),
            "请求太频繁，请稍后再试"
        );
        assert_eq!(
            net_compose_provider_error_text(
                Some("   ".into()),
                "服务商没有这个模型".into(),
                None,
                "：".into(),
            ),
            "服务商没有这个模型"
        );
    }

    #[test]
    fn error_text_plans_are_json_contracts() {
        assert_eq!(
            parse(&net_http_error_plan(401, Some("whatever".into()), false)),
            json!({"kind": "unauthorized", "code": 401})
        );
        assert_eq!(
            parse(&net_http_error_plan(400, Some("invalid api key".into()), true)),
            json!({"kind": "unauthorized", "code": 400})
        );
        assert_eq!(
            parse(&net_http_error_plan(400, Some("bad request body".into()), false)),
            json!({
                "kind": "parameterDetail",
                "code": 400,
                "raw": "bad request body",
                "rawAbbreviated": "bad request body"
            })
        );
        assert_eq!(
            parse(&net_http_error_plan(
                422,
                Some("context length exceeded".into()),
                false
            )),
            json!({
                "kind": "providerHint",
                "code": 422,
                "provider": "contextLength",
                "raw": "context length exceeded",
                "rawAbbreviated": "context length exceeded"
            })
        );
        assert_eq!(
            parse(&net_http_error_plan(
                403,
                Some("No available channel for model deepseek-flash".into()),
                false
            )),
            json!({
                "kind": "providerHint",
                "code": 403,
                "status": "forbidden",
                "provider": "noChannel",
                "raw": "No available channel for model deepseek-flash",
                "rawAbbreviated": "No available channel for model deepseek-flash"
            })
        );
        assert_eq!(
            parse(&net_http_error_plan(400, None, false)),
            json!({"kind": "statusOrRaw", "code": 400, "status": "badRequest"})
        );
        assert_eq!(
            parse(&net_http_error_plan(418, Some("  teapot  ".into()), false)),
            json!({
                "kind": "statusOrRaw",
                "code": 418,
                "raw": "teapot",
                "rawAbbreviated": "teapot"
            })
        );
        assert_eq!(
            parse(&net_http_error_plan(503, None, true)),
            json!({"kind": "largeRequest", "code": 503, "status": "serverBusy"})
        );
        assert_eq!(
            parse(&net_http_error_plan(500, Some("no available channel".into()), true)),
            json!({
                "kind": "providerHint",
                "code": 500,
                "status": "serverBusy",
                "provider": "noChannel",
                "raw": "no available channel",
                "rawAbbreviated": "no available channel"
            })
        );

        assert_eq!(
            parse(&net_server_error_plan(None)),
            json!({"kind": "network", "code": 0})
        );
        assert_eq!(
            parse(&net_server_error_plan(Some("   ".into()))),
            json!({"kind": "network", "code": 0})
        );
        assert_eq!(
            parse(&net_server_error_plan(Some("  unknown upstream text  ".into()))),
            json!({
                "kind": "raw",
                "code": 0,
                "raw": "unknown upstream text",
                "rawAbbreviated": "unknown upstream text"
            })
        );
        assert_eq!(
            parse(&net_server_error_plan(Some("invalid api key".into()))),
            json!({
                "kind": "unauthorized",
                "code": 0,
                "raw": "invalid api key",
                "rawAbbreviated": "invalid api key"
            })
        );
        assert_eq!(
            parse(&net_server_error_plan(Some(
                "No available channel for model deepseek-flash".into()
            ))),
            json!({
                "kind": "providerHint",
                "code": 0,
                "provider": "noChannel",
                "raw": "No available channel for model deepseek-flash",
                "rawAbbreviated": "No available channel for model deepseek-flash"
            })
        );
    }

    #[test]
    fn request_budget_ffi_matches_old_vectors_and_boundaries() {
        // Old RequestBudgetTest vector: 4048 tokens.
        let messages = json!({"messages": [
            {"role": "system", "content": "中".repeat(1500)},
            {"role": "system", "content": "a".repeat(4000)},
            {"role": "user", "content": [
                {"type": "text", "text": "b".repeat(4000)},
                {"type": "image_url", "image_url": {
                    "url": format!("data:image/jpeg;base64,{}", "A".repeat(100_000)),
                    "detail": "high"
                }}
            ]}
        ]});
        assert_eq!(
            request_budget_estimate(messages.to_string()),
            Some(4048)
        );

        // Old RequestBudgetTest vector: Anthropic continuation = 1332 tokens.
        let anthropic = json!({
            "system": "a".repeat(400),
            "messages": [{"role": "assistant", "content": [
                {"type": "text", "text": "a".repeat(400)},
                {"type": "thinking", "thinking": "中".repeat(150), "signature": "s".repeat(10_000)},
                {"type": "image", "source": {"data": "A".repeat(10_000)}}
            ]}]
        });
        assert_eq!(
            request_budget_estimate_anthropic(anthropic.to_string()),
            Some(1332)
        );

        // contentTokens: primitive / object / image / array.
        assert_eq!(
            request_budget_content_tokens(json!("a".repeat(400)).to_string()),
            Some(100)
        );
        assert_eq!(
            request_budget_content_tokens(
                json!({"type": "image", "source": {"data": "A".repeat(100_000)}}).to_string()
            ),
            Some(1024)
        );
        assert_eq!(
            request_budget_content_tokens(
                json!({"type": "thinking", "thinking": "中".repeat(150), "signature": "s".repeat(10_000)})
                    .to_string()
            ),
            Some(100)
        );
        assert_eq!(
            request_budget_content_tokens(json!([{"type": "image"}, {"type": "image_url"}]).to_string()),
            Some(2048)
        );
        assert_eq!(request_budget_content_tokens(json!(1.5).to_string()), Some(1));
        assert_eq!(request_budget_content_tokens("".to_string()), None);
        assert_eq!(request_budget_content_tokens("{".to_string()), None);

        // Malformed budget payloads are rejected (host raises).
        assert_eq!(request_budget_estimate("not json".to_string()), None);
        assert_eq!(request_budget_estimate("{}".to_string()), None);
        assert_eq!(request_budget_estimate_anthropic("{}".to_string()), None);

        // Verdicts: boundaries, missing/zero/negative window, huge values.
        assert_eq!(
            parse(&request_budget_verdict(4048, Some(1000), Some(5048), None)),
            json!({
                "allowed": true,
                "inputTokens": 4048,
                "outputTokens": 1000,
                "contextWindow": 5048
            })
        );
        assert_eq!(
            parse(&request_budget_verdict(4048, Some(1001), Some(5048), None)),
            json!({
                "allowed": false,
                "inputTokens": 4048,
                "outputTokens": 1001,
                "contextWindow": 5048
            })
        );
        assert_eq!(
            parse(&request_budget_verdict(200_008, None, Some(128_000), None)),
            json!({
                "allowed": false,
                "inputTokens": 200_008,
                "outputTokens": 4096,
                "contextWindow": 128_000
            })
        );
        assert_eq!(
            parse(&request_budget_verdict(123_904, None, Some(128_000), None)),
            json!({
                "allowed": true,
                "inputTokens": 123_904,
                "outputTokens": 4096,
                "contextWindow": 128_000
            })
        );
        assert_eq!(
            parse(&request_budget_verdict(126_001, None, Some(128_000), Some(2000))),
            json!({
                "allowed": false,
                "inputTokens": 126_001,
                "outputTokens": 2000,
                "contextWindow": 128_000
            })
        );
        assert_eq!(
            parse(&request_budget_verdict(0, None, Some(4096), None)),
            json!({
                "allowed": true,
                "inputTokens": 0,
                "outputTokens": 512,
                "contextWindow": 4096
            })
        );
        assert_eq!(
            parse(&request_budget_verdict(3585, None, Some(4096), None)),
            json!({
                "allowed": false,
                "inputTokens": 3585,
                "outputTokens": 512,
                "contextWindow": 4096
            })
        );
        // maxTokens <= 0 falls back to the default allowance.
        assert_eq!(
            parse(&request_budget_verdict(4048, Some(0), Some(5048), None)),
            json!({
                "allowed": true,
                "inputTokens": 4048,
                "outputTokens": 631,
                "contextWindow": 5048
            })
        );
        // No / zero / negative window: check skipped, optional fields omitted.
        for window in [None, Some(0), Some(-1)] {
            assert_eq!(
                parse(&request_budget_verdict(1_000_000, Some(1), window, Some(1))),
                json!({"allowed": true, "inputTokens": 1_000_000})
            );
        }
        // Huge sums cannot wrap past the check.
        assert_eq!(
            parse(&request_budget_verdict(i64::MAX, None, Some(128_000), None))["allowed"],
            json!(false)
        );
        assert_eq!(
            parse(&request_budget_verdict(
                i32::MAX as i64,
                Some(i32::MAX),
                Some(128_000),
                None
            ))["allowed"],
            json!(false)
        );
    }

    #[test]
    fn pricing_cost_ffi_contract() {
        assert_eq!(pricing_cost(1_000_000, 0, None), 2.0);
        assert_eq!(pricing_cost(1_000_000, 0, Some(1_000_000)), 0.5);
        assert_eq!(pricing_cost(1_000_000, 1_000_000, Some(1_000_000)), 8.5);
        assert_eq!(pricing_cost(1_000_000, 1_000_000, Some(0)), 10.0);
        assert_eq!(pricing_cost(0, 0, None), 0.0);
        // Negatives clamp to zero.
        assert_eq!(pricing_cost(-100, -5, Some(-3)), 0.0);
        assert_eq!(pricing_cost(-100, 1_000_000, Some(999)), 8.0);
        // Cache-hit count clamps to 0..=prompt.
        assert_eq!(pricing_cost(1_000_000, 0, Some(2_500_000)), 0.5);
        assert_eq!(pricing_cost(1_000_000, 0, Some(-5)), 2.0);
        // Tiny amounts stay positive.
        assert!(pricing_cost(1, 0, Some(1)) > 0.0);
        assert!(pricing_cost(1, 0, Some(0)) > 0.0);
        let tiny = pricing_cost(1, 1, Some(1));
        assert!((tiny - 0.0000085).abs() < 1e-12, "tiny cost was {tiny}");
        let max_cost = pricing_cost(i32::MAX, i32::MAX, None);
        let max_expected = i32::MAX as f64 / 1_000_000.0 * 2.0
            + i32::MAX as f64 / 1_000_000.0 * 8.0;
        assert!(max_cost.is_finite());
        assert!((max_cost - max_expected).abs() < 1e-6);
        assert!(pricing_cost(i32::MAX, i32::MAX, Some(i32::MAX)).is_finite());
    }

    #[test]
    fn compaction_failure_plan_wire_contract() {
        // Old CompactionResponseTest / ContextCompactionTest vectors.
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(400),
                Some("user input too long, 32942 tokens exceeds max 32768 tokens".into()),
                false
            )),
            json!({"kind": "INPUT_LIMIT", "inputLimit": 32768})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                None,
                Some("maximum context length is 32,768 tokens".into()),
                false
            )),
            json!({"kind": "INPUT_LIMIT", "inputLimit": 32768})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                None,
                Some("context length exceeded".into()),
                false
            )),
            json!({"kind": "INPUT_LIMIT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(400),
                Some("user input too long, 270000 tokens exceeds max 150000 tokens".into()),
                false
            )),
            json!({"kind": "INPUT_LIMIT", "inputLimit": 150000})
        );

        // 401/402/403/404 → PERMANENT (even with retryable/overloaded wording).
        for code in [401, 402, 403, 404] {
            assert_eq!(
                parse(&net_compaction_failure_plan(
                    Some(code),
                    Some("context length exceeded overloaded".into()),
                    true
                )),
                json!({"kind": "PERMANENT"}),
                "code {code}"
            );
        }
        // 413 → INPUT_LIMIT; 429/5xx → TRANSIENT.
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(413),
                Some("payload too large".into()),
                false
            )),
            json!({"kind": "INPUT_LIMIT"})
        );
        for code in [429, 500, 502, 503, 599] {
            assert_eq!(
                parse(&net_compaction_failure_plan(
                    Some(code),
                    Some("busy".into()),
                    false
                )),
                json!({"kind": "TRANSIENT"}),
                "code {code}"
            );
        }
        // Retryable / rate-limit hint / overloaded wording → TRANSIENT.
        assert_eq!(
            parse(&net_compaction_failure_plan(
                None,
                Some("rate_limit_error".into()),
                false
            )),
            json!({"kind": "TRANSIENT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                None,
                Some("overloaded_error".into()),
                false
            )),
            json!({"kind": "TRANSIENT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                None,
                Some("disconnected".into()),
                true
            )),
            json!({"kind": "TRANSIENT"})
        );
        // Permanent provider hints beat retryable; input hints beat 429/5xx;
        // permanent code/hint beats input hints.
        for raw in [
            "Authentication Fails (governor)",
            "insufficient quota",
            "model not found",
            "No available channel for model x",
        ] {
            assert_eq!(
                parse(&net_compaction_failure_plan(None, Some(raw.into()), true)),
                json!({"kind": "PERMANENT"}),
                "raw {raw}"
            );
        }
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(500),
                Some("context length exceeded".into()),
                false
            )),
            json!({"kind": "INPUT_LIMIT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(401),
                Some("context length exceeded".into()),
                false
            )),
            json!({"kind": "PERMANENT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(429),
                Some("insufficient quota".into()),
                false
            )),
            json!({"kind": "PERMANENT"})
        );
        // Legacy quirk: invalid-key wording is not a permanent hint by itself;
        // a retryable 400 classifies as TRANSIENT, non-retryable as PERMANENT.
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(400),
                Some("invalid api key".into()),
                false
            )),
            json!({"kind": "PERMANENT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(400),
                Some("invalid api key".into()),
                true
            )),
            json!({"kind": "TRANSIENT"})
        );

        // Input-limit extraction through the wire (413 forces INPUT_LIMIT).
        for (message, expected) in [
            ("max 4096 tokens", Some(4096)),
            ("limit is 4096 tokens", Some(4096)),
            ("maximum context length is 32,768 tokens", Some(32768)),
            ("max 1,000,000 tokens", Some(1_000_000)),
            ("8192 token maximum", Some(8192)),
            ("max 0 tokens; 4096 token maximum", Some(4096)),
            ("max 0 tokens; max 4096 tokens", None),
            ("max 99999999999 tokens; 4096 token maximum", Some(4096)),
            ("max 2147483648 tokens", None),
            ("8192 tokens maximum", None),
            ("max 4096\u{00A0}tokens", None),
            ("max 4096 token\u{017F}", Some(4096)),
            ("", None),
        ] {
            let expected = match expected {
                Some(limit) => json!({"kind": "INPUT_LIMIT", "inputLimit": limit}),
                None => json!({"kind": "INPUT_LIMIT"}),
            };
            assert_eq!(
                parse(&net_compaction_failure_plan(
                    Some(413),
                    Some(message.into()),
                    false
                )),
                expected,
                "message {message:?}"
            );
        }
        // Non-input kinds never carry a limit, even if the text contains one.
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(401),
                Some("max 4096 tokens".into()),
                false
            )),
            json!({"kind": "PERMANENT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(
                Some(503),
                Some("max 4096 tokens".into()),
                false
            )),
            json!({"kind": "TRANSIENT"})
        );
        // Missing raw message and retryable fallbacks.
        assert_eq!(
            parse(&net_compaction_failure_plan(None, None, false)),
            json!({"kind": "PERMANENT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(None, None, true)),
            json!({"kind": "TRANSIENT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(Some(401), None, true)),
            json!({"kind": "PERMANENT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(Some(413), None, false)),
            json!({"kind": "INPUT_LIMIT"})
        );
        assert_eq!(
            parse(&net_compaction_failure_plan(Some(503), None, false)),
            json!({"kind": "TRANSIENT"})
        );
    }
}
