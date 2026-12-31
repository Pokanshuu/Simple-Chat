//! P1-2 network error classification, degrade-retry policy and error text
//! assembly.
//!
//! This module owns the pure rules that used to live in
//! `net/NetworkErrors.kt`; Kotlin keeps only the platform parts:
//!
//! * **exception → kind** and **kind/resource → localized text** stay on the
//!   host (`networkFailureRes`, `httpStatusRes`/`providerHintRes` resource-ID
//!   tables, `httpErrorText`/`serverErrorText` template filling);
//! * HTTP status → category, the server-message keyword table and its
//!   priority, the degrade-retry decision, raw-network-error recognition,
//!   abbreviation, hint merging and the "which error shape to render" plans
//!   live here (and are exposed through `chat-core-ffi::net_policy`).
//!
//! Fidelity notes (kept intentionally identical to the old Kotlin):
//!
//! * trimming uses Kotlin `Char.isWhitespace()` (Unicode whitespace plus
//!   U+001C..U+001F, excluding U+0085); `lowercase()` uses the invariant
//!   Unicode lowercase mapping;
//! * `abbreviate_provider_message` measures and cuts in UTF-16 code units
//!   (Kotlin `String.length`/`take`), backs off one unit when the cut lands on
//!   a high surrogate, applies Kotlin `trimEnd()` and appends `…`;
//! * `can_retry_without_attachments_and_tools` checks only 4xx except
//!   401/403/408/429, rejects credential/quota/context/model-missing phrases,
//!   and accepts optional-feature phrases or `413` + payload-too-large; it
//!   never retries transport, configuration or unknown-model failures;
//! * `http_error_plan` is the old `httpErrorText` decision tree minus the
//!   resource lookups: it returns the render shape (`kind`), the status /
//!   provider hint categories, and the trimmed raw text (plus its abbreviated
//!   form). The host resolves resources, compares raw against the localized
//!   hints to avoid repeating the same sentence, and calls
//!   `compose_provider_error_text` for joining/deduplication;
//! * `server_error_plan` is the old `serverErrorText` decision tree:
//!   missing → network, unknown → raw, invalid-key → unauthorized, otherwise
//!   provider hint + raw.
//! * `compaction_failure` is the P1-2 residual classification for
//!   compaction-summary request errors: it reuses `http_status_category` and
//!   `provider_hint` (no copied code/keyword tables) plus the two legacy
//!   input-limit regexes, and returns `{kind, inputLimit}` for the host's
//!   `CompactionRequestFailure`.
//!
//! The caller owns HTTP/SSE transport, retry scheduling and localized text.

use regex::Regex;
use serde::Serialize;
use std::sync::OnceLock;

/// Server message display limit in UTF-16 code units (old Kotlin
/// `MAX_PROVIDER_MESSAGE_LENGTH`).
pub const MAX_PROVIDER_MESSAGE_LENGTH: usize = 300;

/// Categories for `httpStatusRes(code)` (the old Kotlin returned resource IDs).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HttpStatusCategory {
    BadRequest,
    Timeout,
    UnsupportedFile,
    FileExpired,
    Unauthorized,
    PaymentRequired,
    Forbidden,
    NotFound,
    TooLarge,
    RateLimited,
    ServerBusy,
}

impl HttpStatusCategory {
    /// Stable camelCase wire/JSON code (mapped to resources by the host).
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::BadRequest => "badRequest",
            Self::Timeout => "timeout",
            Self::UnsupportedFile => "unsupportedFile",
            Self::FileExpired => "fileExpired",
            Self::Unauthorized => "unauthorized",
            Self::PaymentRequired => "paymentRequired",
            Self::Forbidden => "forbidden",
            Self::NotFound => "notFound",
            Self::TooLarge => "tooLarge",
            Self::RateLimited => "rateLimited",
            Self::ServerBusy => "serverBusy",
        }
    }
}

/// Categories for `providerHintRes(serverMessage)` in keyword-priority order.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProviderHint {
    ContentRisk,
    DeepseekFlashFeature,
    FileExpired,
    FileFormat,
    BadRequest,
    Unauthorized,
    ProviderAuth,
    NoChannel,
    ModelNotFound,
    Quota,
    RateLimit,
    TooLarge,
    ContextLength,
    EmptyMessages,
}

impl ProviderHint {
    /// Stable camelCase wire/JSON code (mapped to resources by the host).
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::ContentRisk => "contentRisk",
            Self::DeepseekFlashFeature => "deepseekFlashFeature",
            Self::FileExpired => "fileExpired",
            Self::FileFormat => "fileFormat",
            Self::BadRequest => "badRequest",
            Self::Unauthorized => "unauthorized",
            Self::ProviderAuth => "providerAuth",
            Self::NoChannel => "noChannel",
            Self::ModelNotFound => "modelNotFound",
            Self::Quota => "quota",
            Self::RateLimit => "rateLimit",
            Self::TooLarge => "tooLarge",
            Self::ContextLength => "contextLength",
            Self::EmptyMessages => "emptyMessages",
        }
    }
}

const CONTENT_RISK_KEYWORDS: &[&str] = &[
    "content exists risk",
    "content risk detected",
    "content moderation rejected",
];

const DEEPSEEK_FLASH_FEATURE_KEYWORDS: &[&str] = &[
    "deepseek_web_search",
    "deepseek_read_url",
    "title generation",
];

const FILE_MISSING_KEYWORDS: &[&str] = &["not found", "expired", "does not exist"];

const FILE_FORMAT_KEYWORDS: &[&str] = &[
    "unsupported file",
    "password-protected",
    "failed to parse",
    "file format",
];

const OPTIONAL_FEATURE_ERROR_KEYWORDS: &[&str] = &[
    "content exists risk",
    "content risk detected",
    "content moderation rejected",
    "deepseek_web_search",
    "deepseek_read_url",
    "server-side tool calls",
    "tool calls are unavailable",
    "tool is not supported",
    "unsupported tool",
    "file_id",
    "files api",
    "unsupported image",
    "images are not supported",
    "file format",
    "unsupported file",
    "payload too large",
    "request body too large",
    "request_too_large",
];

const INVALID_API_KEY_KEYWORDS: &[&str] = &[
    "invalid api key",
    "invalid_api_key",
    "invalid api-key",
    "incorrect api key",
    "api key is invalid",
    "api key is not valid",
    "api_key_invalid",
    "invalid key",
    "key is invalid",
];

const AUTH_KEYWORDS: &[&str] = &[
    "authentication fails", // OpenCode Zen: `Authentication Fails (governor)`
    "authentication failed",
    "invalid api key",
    "invalid_api_key",
    "invalid api-key",
    "incorrect api key",
    "api key is invalid",
    "unauthorized",
];

const NO_CHANNEL_KEYWORDS: &[&str] = &[
    "no available channel", // OpenCode Zen: `No available channel for model ...`
    "no channel available",
    "no channels available",
    "channel not available",
];

const MODEL_MISSING_KEYWORDS: &[&str] = &[
    "model not found",
    "model_not_found",
    "does not exist",
    "unknown model",
    "no such model",
];

const QUOTA_KEYWORDS: &[&str] = &[
    "insufficient_quota",
    "insufficient quota",
    "quota exceeded",
    "exceeded your quota",
    "exceeded your current quota",
    "quota has been exceeded",
    "余额不足",
    "额度不足",
];

const BALANCE_SHORTFALL_KEYWORDS: &[&str] = &[
    "insufficient",
    "not enough",
    "low balance",
    "balance is low",
    "balance low",
    "depleted",
    "exhausted",
    "negative",
    "不足",
    "欠费",
];

const RATE_LIMIT_KEYWORDS: &[&str] = &["rate limit", "rate_limit", "too many requests"];

const CONTEXT_KEYWORDS: &[&str] = &[
    "context length",
    "context_length",
    "maximum context",
    "context window",
    "too many tokens",
    "prompt is too long",
    "prompt too long",
    "input is too long",
    "input too long",
    "input token limit",
    "max model len",
    "上下文长度",
    "上下文超",
    "输入过长",
];

const PAYLOAD_KEYWORDS: &[&str] = &[
    "request body too large",
    "request entity too large",
    "payload too large",
    "request_too_large",
    "request too large",
    "request size exceeds",
];

const RAW_NETWORK_ERROR_HINTS: &[&str] = &[
    "software caused connection abort",
    "stream was reset",
    "connection reset",
    "connection abort",
    "broken pipe",
    "unexpected end of stream",
    "failed to connect",
    "connection refused",
    "connection timed out",
    "read timed out",
    "connect timed out",
    "timeout",
    "sslhandshake",
    "certificate",
    "unknownhost",
    "unable to resolve host",
    "eofexception",
];

/// True for the characters Kotlin/JVM `Char.isWhitespace()` accepts.
///
/// Same BMP set as `chat-core::share_export` (locked there against the old
/// Kotlin `trim()`): Unicode whitespace plus U+001C..U+001F, without U+0085,
/// U+180E, U+200B, U+2060 or U+FEFF.
fn is_kotlin_whitespace(ch: char) -> bool {
    matches!(
        ch,
        '\u{0009}'..='\u{000D}'
            | '\u{001C}'..='\u{001F}'
            | '\u{0020}'
            | '\u{00A0}'
            | '\u{1680}'
            | '\u{2000}'..='\u{200A}'
            | '\u{2028}'
            | '\u{2029}'
            | '\u{202F}'
            | '\u{205F}'
            | '\u{3000}'
    )
}

/// Kotlin `String.trim()`: strip leading/trailing `Char.isWhitespace()`.
pub fn kotlin_trim(text: &str) -> &str {
    text.trim_matches(is_kotlin_whitespace)
}

/// Kotlin `String.isBlank()` (`all { it.isWhitespace() }`).
fn kotlin_is_blank(text: &str) -> bool {
    text.chars().all(is_kotlin_whitespace)
}

fn contains_any(text: &str, keywords: &[&str]) -> bool {
    keywords.iter().any(|keyword| text.contains(keyword))
}

/// `httpStatusRes(code)` category; `None` for statuses without a specific hint
/// (the host then falls back to the server text or the status fallback).
pub fn http_status_category(code: i32) -> Option<HttpStatusCategory> {
    Some(match code {
        400 | 422 => HttpStatusCategory::BadRequest,
        408 => HttpStatusCategory::Timeout,
        415 => HttpStatusCategory::UnsupportedFile,
        410 => HttpStatusCategory::FileExpired,
        401 => HttpStatusCategory::Unauthorized,
        402 => HttpStatusCategory::PaymentRequired,
        403 => HttpStatusCategory::Forbidden,
        404 => HttpStatusCategory::NotFound,
        413 => HttpStatusCategory::TooLarge,
        429 => HttpStatusCategory::RateLimited,
        500..=599 => HttpStatusCategory::ServerBusy,
        _ => return None,
    })
}

fn looks_like_quota_problem(text: &str) -> bool {
    contains_any(text, QUOTA_KEYWORDS)
        || (text.contains("balance") && contains_any(text, BALANCE_SHORTFALL_KEYWORDS))
}

/// `providerHintRes(serverMessage)` category.
///
/// Trim + lowercase first; then a first-match-wins table:
/// content risk > DeepSeek Pro feature unavailable > file missing > file
/// format > `purpose` > invalid API key > other auth > no channel > model
/// missing > quota (explicit quota words, or `balance` + shortfall wording) >
/// rate limit > payload too large > context length > empty messages >
/// `invalid_request_error` (bad request).
pub fn provider_hint(server_message: Option<&str>) -> Option<ProviderHint> {
    let text = kotlin_trim(server_message?).to_lowercase();
    if text.is_empty() {
        return None;
    }
    if contains_any(&text, CONTENT_RISK_KEYWORDS) {
        return Some(ProviderHint::ContentRisk);
    }
    if text.contains("deepseek-v4-pro")
        && text.contains("unavailable")
        && contains_any(&text, DEEPSEEK_FLASH_FEATURE_KEYWORDS)
    {
        return Some(ProviderHint::DeepseekFlashFeature);
    }
    if text.contains("file") && contains_any(&text, FILE_MISSING_KEYWORDS) {
        return Some(ProviderHint::FileExpired);
    }
    if contains_any(&text, FILE_FORMAT_KEYWORDS) {
        return Some(ProviderHint::FileFormat);
    }
    if text.contains("purpose") {
        return Some(ProviderHint::BadRequest);
    }
    if contains_any(&text, INVALID_API_KEY_KEYWORDS) {
        return Some(ProviderHint::Unauthorized);
    }
    if contains_any(&text, AUTH_KEYWORDS) {
        return Some(ProviderHint::ProviderAuth);
    }
    if contains_any(&text, NO_CHANNEL_KEYWORDS) {
        return Some(ProviderHint::NoChannel);
    }
    if contains_any(&text, MODEL_MISSING_KEYWORDS) {
        return Some(ProviderHint::ModelNotFound);
    }
    if looks_like_quota_problem(&text) {
        return Some(ProviderHint::Quota);
    }
    if contains_any(&text, RATE_LIMIT_KEYWORDS) {
        return Some(ProviderHint::RateLimit);
    }
    if contains_any(&text, PAYLOAD_KEYWORDS) {
        return Some(ProviderHint::TooLarge);
    }
    if contains_any(&text, CONTEXT_KEYWORDS) {
        return Some(ProviderHint::ContextLength);
    }
    if is_empty_messages_rejection(Some(&text)) {
        return Some(ProviderHint::EmptyMessages);
    }
    if text.contains("invalid_request_error") {
        return Some(ProviderHint::BadRequest);
    }
    None
}

/// `isEmptyMessagesRejection(message)`: lowercase substring check (no trim).
pub fn is_empty_messages_rejection(message: Option<&str>) -> bool {
    message.is_some_and(|text| {
        text.to_lowercase()
            .contains("messages: at least one message is required")
    })
}

/// `isCleartextRefusal(message)`: OkHttp's `CLEARTEXT ... not permitted ...`
/// message. Case-insensitive substring pair, no trim; `None` → false.
pub fn is_cleartext_refusal(message: Option<&str>) -> bool {
    message.is_some_and(|text| {
        let lower = text.to_lowercase();
        lower.contains("cleartext") && lower.contains("not permitted")
    })
}

/// `canRetryWithoutAttachmentsAndTools(code, serverMessage)`.
///
/// Only a 4xx status other than 401/403/408/429 can degrade-retry; the
/// message must be non-blank, must not contain credential/quota/context/
/// model-missing wording, and must mention an optional feature (tools,
/// attachments, content risk, payload too large) — or be `413` with a
/// payload-too-large phrase. Transport errors, configuration errors and
/// unknown-model failures never reach the degrade path.
pub fn can_retry_without_attachments_and_tools(
    code: Option<i32>,
    server_message: Option<&str>,
) -> bool {
    let Some(status) = code else {
        return false;
    };
    if !(400..=499).contains(&status) || matches!(status, 401 | 403 | 408 | 429) {
        return false;
    }
    let text = server_message.unwrap_or_default().to_lowercase();
    if kotlin_is_blank(&text) {
        return false;
    }
    if contains_any(&text, AUTH_KEYWORDS)
        || contains_any(&text, INVALID_API_KEY_KEYWORDS)
        || contains_any(&text, QUOTA_KEYWORDS)
        || contains_any(&text, CONTEXT_KEYWORDS)
        || contains_any(&text, MODEL_MISSING_KEYWORDS)
    {
        return false;
    }
    contains_any(&text, OPTIONAL_FEATURE_ERROR_KEYWORDS)
        || (status == 413 && contains_any(&text, PAYLOAD_KEYWORDS))
}

/// `abbreviateProviderMessage(message)`: over 300 UTF-16 code units, cut to
/// at most 300 (never splitting a surrogate pair), Kotlin `trimEnd()`, and
/// append `…`. Shorter messages are returned unchanged.
pub fn abbreviate_provider_message(message: &str) -> String {
    let units: Vec<u16> = message.encode_utf16().collect();
    if units.len() <= MAX_PROVIDER_MESSAGE_LENGTH {
        return message.to_string();
    }
    let mut end = MAX_PROVIDER_MESSAGE_LENGTH;
    // Kotlin: `if (Character.isHighSurrogate(message[end - 1])) end--`.
    if (0xD800..=0xDBFF).contains(&units[end - 1]) {
        end -= 1;
    }
    let prefix = String::from_utf16_lossy(&units[..end]);
    let trimmed = prefix.trim_end_matches(is_kotlin_whitespace);
    format!("{trimmed}…")
}

/// `composeProviderErrorText(statusHint, providerHint, rawDetail, separator)`.
///
/// Non-blank hints are joined with `separator`; equal hints are kept once;
/// `rawDetail` (if any) is appended without a separator. A blank provider hint
/// is dropped (Kotlin `takeIf { isNotBlank() }`).
pub fn compose_provider_error_text(
    status_hint: Option<&str>,
    provider_hint: &str,
    raw_detail: Option<&str>,
    separator: &str,
) -> String {
    let mut hints: Vec<&str> = Vec::with_capacity(2);
    for hint in [status_hint, Some(provider_hint)].into_iter().flatten() {
        if !kotlin_is_blank(hint) && !hints.contains(&hint) {
            hints.push(hint);
        }
    }
    let mut output = hints.join(separator);
    if let Some(detail) = raw_detail {
        output.push_str(detail);
    }
    output
}

/// `isRawNetworkError(text)`: does this look like a raw OkHttp/socket/TLS
/// message persisted by older versions? Trim + lowercase, then substring
/// hints; only definite transport fragments match.
pub fn is_raw_network_error(text: Option<&str>) -> bool {
    let lower = text
        .map(|text| kotlin_trim(text).to_lowercase())
        .unwrap_or_default();
    if lower.is_empty() {
        return false;
    }
    contains_any(&lower, RAW_NETWORK_ERROR_HINTS)
}

/// Render plan shared by `httpErrorPlan` / `serverErrorPlan`.
///
/// `kind` selects the host renderer:
///
/// | kind | meaning (old Kotlin branch) |
/// | --- | --- |
/// | `unauthorized` | `code == 401` or provider hint is invalid key → `error_http_unauthorized` |
/// | `parameterDetail` | no provider hint, `code` 400/422 and non-empty raw → `error_parameter_detail(code, rawAbbreviated) + " " + error_http_bad_request` |
/// | `providerHint` | provider hint found → status/provider resources joined by `compose_provider_error_text`; raw is appended (with `error_provider_raw`) only when it differs from the localized status/provider hints |
/// | `statusOrRaw` | status hint resource if any, else raw, else `error_http_status(code)` |
/// | `largeRequest` | as `statusOrRaw`, wrapped in `error_large_request_interrupted` (500..599 + large request only) |
/// | `network` | `serverErrorText(None/blank)` → `error_network` |
/// | `raw` | `serverErrorText`: no provider hint → return raw unchanged |
///
/// `raw` is the trimmed original server message (when non-empty);
/// `raw_abbreviated` is its display form (`abbreviate_provider_message`).
/// `status` is the HTTP status category (for `providerHint`, `badRequest` is
/// omitted just like the old `takeUnless { it == error_http_bad_request }`);
/// `provider` is the keyword category. `code` is 0 for `serverErrorPlan`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ErrorTextPlan {
    pub kind: &'static str,
    pub code: i32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub provider: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub raw: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub raw_abbreviated: Option<String>,
}

fn plan(
    kind: &'static str,
    code: i32,
    status: Option<HttpStatusCategory>,
    provider: Option<ProviderHint>,
    raw: Option<String>,
) -> ErrorTextPlan {
    let raw_abbreviated = raw.as_deref().map(abbreviate_provider_message);
    ErrorTextPlan {
        kind,
        code,
        status: status.map(HttpStatusCategory::as_str),
        provider: provider.map(ProviderHint::as_str),
        raw,
        raw_abbreviated,
    }
}

fn trimmed_raw(server_message: Option<&str>) -> Option<String> {
    server_message
        .map(kotlin_trim)
        .filter(|text| !text.is_empty())
        .map(str::to_string)
}

/// `httpErrorText(code, serverMessage, largeRequest)` decision tree.
///
/// Order is preserved exactly: (1) 401 or invalid-key hint → unauthorized;
/// (2) no provider hint: 400/422 with raw → parameter detail, otherwise status
/// hint / raw / fallback, wrapped in the large-request hint only for 5xx when
/// `large_request`; (3) provider hint: status hint without `badRequest` +
/// provider hint + conditional raw.
pub fn http_error_plan(code: i32, server_message: Option<&str>, large_request: bool) -> ErrorTextPlan {
    let raw = trimmed_raw(server_message);
    let provider = provider_hint(raw.as_deref());
    if code == 401 || provider == Some(ProviderHint::Unauthorized) {
        return plan("unauthorized", code, None, None, None);
    }
    match provider {
        None => {
            if matches!(code, 400 | 422) {
                if let Some(raw) = raw {
                    return plan("parameterDetail", code, None, None, Some(raw));
                }
            }
            let status = http_status_category(code);
            if large_request && (500..=599).contains(&code) {
                return plan("largeRequest", code, status, None, raw);
            }
            plan("statusOrRaw", code, status, None, raw)
        }
        Some(provider) => {
            let status = http_status_category(code)
                .filter(|status| *status != HttpStatusCategory::BadRequest);
            plan("providerHint", code, status, Some(provider), raw)
        }
    }
}

/// `serverErrorText(serverMessage)` decision tree (no HTTP status available).
///
/// Blank/missing → `network`; unknown raw → `raw` (returned unchanged);
/// invalid-key hint → `unauthorized`; any other provider hint →
/// `providerHint` (provider text + raw in parentheses, no status, no
/// equality check).
pub fn server_error_plan(server_message: Option<&str>) -> ErrorTextPlan {
    let Some(raw) = trimmed_raw(server_message) else {
        return plan("network", 0, None, None, None);
    };
    match provider_hint(Some(&raw)) {
        None => plan("raw", 0, None, None, Some(raw)),
        Some(ProviderHint::Unauthorized) => plan("unauthorized", 0, None, None, Some(raw)),
        Some(provider) => plan("providerHint", 0, None, Some(provider), Some(raw)),
    }
}

/// JSON for [`http_error_plan`] (the FFI `netHttpErrorPlan` string).
pub fn http_error_plan_json(code: i32, server_message: Option<&str>, large_request: bool) -> String {
    serde_json::to_string(&http_error_plan(code, server_message, large_request))
        .expect("error text plan serializes")
}

/// JSON for [`server_error_plan`] (the FFI `netServerErrorPlan` string).
pub fn server_error_plan_json(server_message: Option<&str>) -> String {
    serde_json::to_string(&server_error_plan(server_message))
        .expect("error text plan serializes")
}

// ---------------------------------------------------------------------------
// P1-2 residual: compaction-summary request failure classification
// ---------------------------------------------------------------------------

/// Failure kinds shared with Kotlin `CompactionFailureKind` and the
/// `CompactionBatchSession.fail(kind, inputLimit)` wire vocabulary.
///
/// [`compaction_failure`] produces `INPUT_LIMIT`, `TRANSIENT` or `PERMANENT`;
/// the remaining variants are produced by host stream orchestration
/// (`TIMEOUT`, `TRUNCATED`, `EMPTY`) and are listed here so the vocabulary has
/// one definition.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CompactionFailureKind {
    InputLimit,
    Transient,
    Timeout,
    Truncated,
    Empty,
    Permanent,
}

impl CompactionFailureKind {
    /// Uppercase wire name, identical to the Kotlin enum entry / batch `fail` kind.
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::InputLimit => "INPUT_LIMIT",
            Self::Transient => "TRANSIENT",
            Self::Timeout => "TIMEOUT",
            Self::Truncated => "TRUNCATED",
            Self::Empty => "EMPTY",
            Self::Permanent => "PERMANENT",
        }
    }
}

/// Wire plan for a compaction-summary error event:
/// `{kind: "INPUT_LIMIT"|"TRANSIENT"|"PERMANENT", inputLimit?: <positive i32>}`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CompactionFailurePlan {
    pub kind: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub input_limit: Option<i32>,
}

/// Compaction-summary request failure classification (old Kotlin
/// `compactionFailure` in `ui/chat/CompactionResponse.kt`).
///
/// Reuses the shared HTTP-category and provider-hint tables; no code or
/// keyword list is copied. Order is identical to the old `when`:
///
/// 1. **PERMANENT**: `code` 401/402/403/404 (status categories
///    Unauthorized/PaymentRequired/Forbidden/NotFound), or provider hint
///    auth / quota / model-missing / no-channel;
/// 2. **INPUT_LIMIT**: provider hint context-length / too-large, or `code` 413
///    (status category TooLarge);
/// 3. **TRANSIENT**: `retryable`, `code` 429 or 500–599 (status categories
///    RateLimited/ServerBusy), provider hint rate-limit, or the raw message
///    contains `overloaded` (case-insensitive, untrimmed);
/// 4. otherwise **PERMANENT**.
///
/// Legacy note (kept exactly): the provider hint `unauthorized` (invalid API
/// key wording) is *not* in the permanent-hint list. A non-401/402/403/404
/// status with `retryable = true` therefore still classifies as TRANSIENT
/// (e.g. `400` + `invalid api key` + retryable → TRANSIENT); with
/// `retryable = false` it falls through to PERMANENT. A 401/403/404/402 status
/// or an auth/quota/model/no-channel hint wins over `retryable` and over
/// input-limit wording; a context/too-large hint wins over 429/5xx/retryable.
///
/// The input limit is extracted **only** when the kind is `INPUT_LIMIT`.
pub fn compaction_failure(
    code: Option<i32>,
    raw_message: Option<&str>,
    retryable: bool,
) -> CompactionFailurePlan {
    let hint = provider_hint(raw_message);
    let status = code.and_then(http_status_category);
    let kind = if matches!(
        status,
        Some(
            HttpStatusCategory::Unauthorized
                | HttpStatusCategory::PaymentRequired
                | HttpStatusCategory::Forbidden
                | HttpStatusCategory::NotFound
        )
    ) || matches!(
        hint,
        Some(
            ProviderHint::ProviderAuth
                | ProviderHint::Quota
                | ProviderHint::ModelNotFound
                | ProviderHint::NoChannel
        )
    ) {
        CompactionFailureKind::Permanent
    } else if matches!(
        hint,
        Some(ProviderHint::ContextLength | ProviderHint::TooLarge)
    ) || matches!(status, Some(HttpStatusCategory::TooLarge))
    {
        CompactionFailureKind::InputLimit
    } else if retryable
        || matches!(
            status,
            Some(HttpStatusCategory::RateLimited | HttpStatusCategory::ServerBusy)
        )
        || hint == Some(ProviderHint::RateLimit)
        || raw_message.is_some_and(|raw| raw.to_lowercase().contains("overloaded"))
    {
        CompactionFailureKind::Transient
    } else {
        CompactionFailureKind::Permanent
    };
    let input_limit = if kind == CompactionFailureKind::InputLimit {
        raw_message.and_then(extract_compaction_input_limit)
    } else {
        None
    };
    CompactionFailurePlan {
        kind: kind.as_str(),
        input_limit,
    }
}

/// JSON form of [`compaction_failure`] for the FFI
/// `netCompactionFailurePlan` export.
pub fn compaction_failure_plan_json(
    code: Option<i32>,
    raw_message: Option<&str>,
    retryable: bool,
) -> String {
    serde_json::to_string(&compaction_failure(code, raw_message, retryable))
        .expect("compaction failure plan serializes")
}

/// The two legacy input-limit patterns, in order.
///
/// Kotlin `Regex(..., IGNORE_CASE)` folds Unicode case and its `\s` is Java's
/// ASCII whitespace class; `(?i)` + the explicit `[ \t\n\x0B\f\r]` class keep
/// both behaviors (including `tokenſ` matching `tokens`). Non-ASCII simple
/// case-fold exotica outside the ASCII keywords are the only theoretical
/// difference from the JVM engine.
const COMPACTION_LIMIT_PATTERN_1: &str = r"(?i)(?:max(?:imum)?(?: context)?(?: length)?(?: is)?|limit(?: is)?)[: =]*([0-9][0-9,]*)[ \t\n\x0B\f\r]*tokens";
const COMPACTION_LIMIT_PATTERN_2: &str =
    r"(?i)([0-9][0-9,]*)[ \t\n\x0B\f\r]*(?:token)?[ \t\n\x0B\f\r]*maximum";

fn compaction_limit_patterns() -> &'static (Regex, Regex) {
    static PATTERNS: OnceLock<(Regex, Regex)> = OnceLock::new();
    PATTERNS.get_or_init(|| {
        (
            Regex::new(COMPACTION_LIMIT_PATTERN_1).expect("compaction limit pattern 1 compiles"),
            Regex::new(COMPACTION_LIMIT_PATTERN_2).expect("compaction limit pattern 2 compiles"),
        )
    })
}

fn parse_compaction_limit(group: &str) -> Option<i32> {
    group.replace(',', "").parse::<i32>().ok()
}

/// Old Kotlin limit extraction: from the two regexes in order, take each
/// regex's **first** match only, strip commas, parse as `i32` (`toIntOrNull`
/// → overflow is `None`), and return the first value that is `> 0`.
///
/// A first regex match of `0` or an overflowing number is skipped and the
/// second regex is tried; later matches of the same regex are never consulted
/// (`max 0 tokens; max 4096 tokens` yields no limit, `0 tokens maximum; 4096
/// tokens maximum` likewise). The regexes match the raw message untrimmed and
/// run on the original text, case-insensitively.
fn extract_compaction_input_limit(raw: &str) -> Option<i32> {
    let (first, second) = compaction_limit_patterns();
    let first_value = first
        .captures(raw)
        .and_then(|captures| captures.get(1))
        .and_then(|matched| parse_compaction_limit(matched.as_str()));
    let second_value = second
        .captures(raw)
        .and_then(|captures| captures.get(1))
        .and_then(|matched| parse_compaction_limit(matched.as_str()));
    first_value
        .into_iter()
        .chain(second_value)
        .find(|value| *value > 0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn http_plan(code: i32, message: Option<&str>, large: bool) -> Value {
        serde_json::from_str(&http_error_plan_json(code, message, large)).unwrap()
    }

    fn server_plan(message: Option<&str>) -> Value {
        serde_json::from_str(&server_error_plan_json(message)).unwrap()
    }

    #[test]
    fn http_status_category_table() {
        let cases: &[(i32, Option<&str>)] = &[
            (400, Some("badRequest")),
            (422, Some("badRequest")),
            (401, Some("unauthorized")),
            (402, Some("paymentRequired")),
            (403, Some("forbidden")),
            (404, Some("notFound")),
            (408, Some("timeout")),
            (410, Some("fileExpired")),
            (413, Some("tooLarge")),
            (415, Some("unsupportedFile")),
            (429, Some("rateLimited")),
            (500, Some("serverBusy")),
            (501, Some("serverBusy")),
            (503, Some("serverBusy")),
            (529, Some("serverBusy")),
            (599, Some("serverBusy")),
            (200, None),
            (399, None),
            (418, None),
            (499, None),
            (600, None),
            (0, None),
            (-1, None),
        ];
        for &(code, expected) in cases {
            assert_eq!(
                http_status_category(code).map(HttpStatusCategory::as_str),
                expected,
                "code {code}"
            );
        }
        // Exact enum variants behind the wire codes.
        assert_eq!(http_status_category(400), Some(HttpStatusCategory::BadRequest));
        assert_eq!(http_status_category(408), Some(HttpStatusCategory::Timeout));
        assert_eq!(http_status_category(415), Some(HttpStatusCategory::UnsupportedFile));
        assert_eq!(http_status_category(410), Some(HttpStatusCategory::FileExpired));
        assert_eq!(http_status_category(401), Some(HttpStatusCategory::Unauthorized));
        assert_eq!(http_status_category(402), Some(HttpStatusCategory::PaymentRequired));
        assert_eq!(http_status_category(403), Some(HttpStatusCategory::Forbidden));
        assert_eq!(http_status_category(404), Some(HttpStatusCategory::NotFound));
        assert_eq!(http_status_category(413), Some(HttpStatusCategory::TooLarge));
        assert_eq!(http_status_category(429), Some(HttpStatusCategory::RateLimited));
        assert_eq!(http_status_category(500), Some(HttpStatusCategory::ServerBusy));
    }

    #[test]
    fn provider_hint_table_covers_every_category() {
        let cases: &[(&str, Option<&str>)] = &[
            // Content risk.
            (
                "Content Exists Risk (request_id: example-123)",
                Some("contentRisk"),
            ),
            ("content risk detected", Some("contentRisk")),
            ("content moderation rejected", Some("contentRisk")),
            // DeepSeek Pro feature: model + unavailable + one feature keyword.
            (
                "The server-side tool calls (deepseek_web_search, deepseek_read_url) and the title generation feature are unavailable for model deepseek-v4-pro. Please use deepseek-flash instead.",
                Some("deepseekFlashFeature"),
            ),
            (
                "model deepseek-v4-pro: deepseek_web_search is unavailable",
                Some("deepseekFlashFeature"),
            ),
            (
                "deepseek-v4-pro deepseek_read_url unavailable",
                Some("deepseekFlashFeature"),
            ),
            (
                "deepseek-v4-pro title generation unavailable",
                Some("deepseekFlashFeature"),
            ),
            ("deepseek-v4-pro is unavailable", None),
            ("deepseek_web_search is unavailable", None),
            // File expired / file format.
            ("File does not exist", Some("fileExpired")),
            ("file has expired", Some("fileExpired")),
            ("file not found", Some("fileExpired")),
            ("password-protected document", Some("fileFormat")),
            ("Unsupported file type", Some("fileFormat")),
            ("Failed to parse the upload", Some("fileFormat")),
            ("file format is not supported", Some("fileFormat")),
            // Bad request via purpose / invalid_request_error.
            ("invalid purpose parameter", Some("badRequest")),
            ("invalid_request_error: messages", Some("badRequest")),
            // Invalid API key → unauthorized.
            ("invalid api key", Some("unauthorized")),
            ("invalid_api_key", Some("unauthorized")),
            ("invalid api-key", Some("unauthorized")),
            ("Incorrect API key provided", Some("unauthorized")),
            ("API key is not valid", Some("unauthorized")),
            ("api_key_invalid", Some("unauthorized")),
            ("key is invalid", Some("unauthorized")),
            // Other authentication failures.
            ("Authentication Fails (governor)", Some("providerAuth")),
            ("authentication failed", Some("providerAuth")),
            ("Unauthorized", Some("providerAuth")),
            // No channel.
            ("No available channel for model deepseek-flash", Some("noChannel")),
            ("no channel available", Some("noChannel")),
            ("no channels available", Some("noChannel")),
            ("channel not available", Some("noChannel")),
            // Model missing.
            ("model not found", Some("modelNotFound")),
            ("model_not_found", Some("modelNotFound")),
            ("The model `deepseek-flash` does not exist", Some("modelNotFound")),
            ("unknown model", Some("modelNotFound")),
            ("no such model", Some("modelNotFound")),
            // Quota (explicit words, or balance + shortfall context).
            ("insufficient_quota", Some("quota")),
            ("insufficient quota", Some("quota")),
            ("quota exceeded", Some("quota")),
            ("exceeded your quota", Some("quota")),
            ("exceeded your current quota", Some("quota")),
            ("quota has been exceeded", Some("quota")),
            ("余额不足", Some("quota")),
            ("额度不足", Some("quota")),
            ("Insufficient balance", Some("quota")),
            ("Your balance is not enough", Some("quota")),
            ("your balance is depleted", Some("quota")),
            ("balance is low", Some("quota")),
            // Rate limit.
            ("Rate limit reached for requests", Some("rateLimit")),
            ("rate_limit exceeded", Some("rateLimit")),
            ("Too many requests", Some("rateLimit")),
            // Payload too large.
            ("Request body too large", Some("tooLarge")),
            ("request entity too large", Some("tooLarge")),
            ("request_too_large", Some("tooLarge")),
            ("Payload Too Large", Some("tooLarge")),
            ("request too large", Some("tooLarge")),
            ("request size exceeds limit", Some("tooLarge")),
            // Context length.
            (
                "This model's maximum context length is 65536 tokens",
                Some("contextLength"),
            ),
            ("context length exceeded", Some("contextLength")),
            ("context_length exceeded", Some("contextLength")),
            ("maximum context reached", Some("contextLength")),
            ("context window is full", Some("contextLength")),
            ("too many tokens", Some("contextLength")),
            ("prompt is too long: 150000 tokens", Some("contextLength")),
            ("prompt too long", Some("contextLength")),
            ("input is too long", Some("contextLength")),
            ("input too long", Some("contextLength")),
            ("input token limit exceeded", Some("contextLength")),
            ("max model len is 8192", Some("contextLength")),
            ("上下文长度超过限制", Some("contextLength")),
            ("上下文超限", Some("contextLength")),
            ("输入过长", Some("contextLength")),
            // Empty messages.
            (
                "messages: at least one message is required (request_id: example)",
                Some("emptyMessages"),
            ),
            // Ordinary prose is not misclassified.
            ("HTTP 400: invalid request parameter", None),
            ("Please write a poem about balance", None),
            (
                "Balance the budget in this chapter and keep the model town quiet",
                None,
            ),
            ("The channel is open and the key is in the drawer", None),
            ("Write a novel about a strict governor", None),
            ("Context matters in this chapter", None),
            ("The file is ready to download", None),
            ("content", None),
            ("", None),
            ("   ", None),
            // Trim, lowercase and Kotlin whitespace (NBSP) handling.
            ("  NO AVAILABLE CHANNEL FOR MODEL X  ", Some("noChannel")),
            ("\tInsufficient Quota\n", Some("quota")),
            ("\u{00A0}no channel available\u{00A0}", Some("noChannel")),
        ];
        for &(message, expected) in cases {
            assert_eq!(
                provider_hint(Some(message)).map(ProviderHint::as_str),
                expected,
                "message {message:?}"
            );
        }
        assert_eq!(provider_hint(None), None);
        assert_eq!(provider_hint(Some("")), None);
        assert_eq!(provider_hint(Some(" \t\n")), None);
        // Exact enum variants behind the wire codes.
        assert_eq!(
            provider_hint(Some("Content Exists Risk")),
            Some(ProviderHint::ContentRisk)
        );
        assert_eq!(
            provider_hint(Some("Authentication Fails (governor)")),
            Some(ProviderHint::ProviderAuth)
        );
        assert_eq!(provider_hint(Some("invalid api key")), Some(ProviderHint::Unauthorized));
        assert_eq!(
            provider_hint(Some("No available channel for model x")),
            Some(ProviderHint::NoChannel)
        );
        assert_eq!(provider_hint(Some("model not found")), Some(ProviderHint::ModelNotFound));
        assert_eq!(provider_hint(Some("insufficient quota")), Some(ProviderHint::Quota));
        assert_eq!(
            provider_hint(Some("Too many requests")),
            Some(ProviderHint::RateLimit)
        );
        assert_eq!(
            provider_hint(Some("request body too large")),
            Some(ProviderHint::TooLarge)
        );
        assert_eq!(
            provider_hint(Some("prompt is too long")),
            Some(ProviderHint::ContextLength)
        );
        assert_eq!(
            provider_hint(Some("messages: at least one message is required")),
            Some(ProviderHint::EmptyMessages)
        );
        assert_eq!(
            provider_hint(Some("invalid_request_error: x")),
            Some(ProviderHint::BadRequest)
        );
        assert_eq!(
            provider_hint(Some("password-protected document")),
            Some(ProviderHint::FileFormat)
        );
        assert_eq!(
            provider_hint(Some("File does not exist")),
            Some(ProviderHint::FileExpired)
        );
        assert_eq!(
            provider_hint(Some("deepseek-v4-pro deepseek_read_url unavailable")),
            Some(ProviderHint::DeepseekFlashFeature)
        );
    }

    #[test]
    fn provider_hint_priority_order_is_first_match_wins() {
        let cases: &[(&str, &str)] = &[
            (
                "content risk detected: unauthorized context length exceeded",
                "contentRisk",
            ),
            (
                "deepseek-v4-pro deepseek_web_search unavailable, file not found",
                "deepseekFlashFeature",
            ),
            ("file format problem with purpose", "fileFormat"),
            (
                "Authentication Fails because quota exceeded and model not found",
                "providerAuth",
            ),
            ("No available channel and the model not found", "noChannel"),
            ("unknown model: invalid api key", "unauthorized"),
            ("quota exceeded and too many requests", "quota"),
            ("rate limit reached and payload too large", "rateLimit"),
            ("payload too large and context length exceeded", "tooLarge"),
            (
                "context length exceeded: invalid_request_error",
                "contextLength",
            ),
            (
                "invalid_request_error: messages: at least one message is required",
                "emptyMessages",
            ),
            ("purpose: invalid_request_error", "badRequest"),
            ("invalid api key: unauthorized", "unauthorized"),
        ];
        for &(message, expected) in cases {
            assert_eq!(
                provider_hint(Some(message)).map(ProviderHint::as_str),
                Some(expected),
                "message {message:?}"
            );
        }
    }

    #[test]
    fn retry_without_optional_parts_matrix() {
        let cases: &[(Option<i32>, Option<&str>, bool)] = &[
            // Optional-feature phrases on retryable 4xx statuses.
            (Some(400), Some("Content Exists Risk"), true),
            (Some(422), Some("deepseek_web_search is unavailable"), true),
            (Some(413), Some("request body too large"), true),
            (Some(400), Some("content moderation rejected"), true),
            (Some(400), Some("server-side tool calls are unavailable"), true),
            (Some(400), Some("tool calls are unavailable"), true),
            (Some(400), Some("this tool is not supported"), true),
            (Some(400), Some("unsupported tool"), true),
            (Some(400), Some("file_id is stale"), true),
            (Some(400), Some("files api rejected"), true),
            (Some(400), Some("unsupported image format"), true),
            (Some(400), Some("images are not supported"), true),
            (Some(400), Some("file format problem"), true),
            (Some(400), Some("unsupported file"), true),
            (Some(400), Some("payload too large"), true),
            (Some(400), Some("request body too large"), true),
            (Some(400), Some("request_too_large"), true),
            (Some(413), Some("Content Exists Risk"), true),
            (Some(413), Some("payload too large"), true),
            (Some(413), Some("request entity too large"), true),
            (Some(499), Some("unsupported tool"), true),
            (Some(400), Some("UNSUPPORTED TOOL"), true),
            (Some(400), Some("DeepSeek_Web_Search is unavailable"), true),
            (Some(422), Some("unsupported image"), true),
            // Credentials, configuration, transport and non-4xx never retry.
            (Some(401), Some("invalid api key"), false),
            (Some(401), Some("Content Exists Risk"), false),
            (Some(403), Some("Content Exists Risk"), false),
            (Some(408), Some("Content Exists Risk"), false),
            (Some(429), Some("Content Exists Risk"), false),
            (Some(500), Some("Content Exists Risk"), false),
            (Some(503), Some("upstream unavailable"), false),
            (Some(399), Some("unsupported tool"), false),
            (Some(600), Some("unsupported tool"), false),
            (None, Some("Content Exists Risk"), false),
            // Fatal keywords veto optional-feature keywords.
            (
                Some(400),
                Some("invalid api key while using unsupported tool"),
                false,
            ),
            (
                Some(400),
                Some("Authentication Fails: unsupported image"),
                false,
            ),
            (Some(400), Some("insufficient quota: file format"), false),
            (
                Some(400),
                Some("context length exceeded while using file_id"),
                false,
            ),
            (
                Some(400),
                Some("unknown model with server-side tool calls"),
                false,
            ),
            (Some(400), Some("model_not_found: unsupported tool"), false),
            // 413 needs a payload phrase (or an optional-feature phrase).
            (Some(413), Some("too big for us"), false),
            // Missing / blank message never retries.
            (Some(400), None, false),
            (Some(400), Some(""), false),
            (Some(400), Some("   "), false),
            (Some(400), Some("\t\n"), false),
        ];
        for &(code, message, expected) in cases {
            assert_eq!(
                can_retry_without_attachments_and_tools(code, message),
                expected,
                "code {code:?} message {message:?}"
            );
        }
    }

    #[test]
    fn empty_messages_rejection_is_a_plain_lowercase_substring_check() {
        assert!(is_empty_messages_rejection(Some(
            "messages: at least one message is required"
        )));
        assert!(is_empty_messages_rejection(Some(
            "Messages: At Least One Message Is Required (request_id: x)"
        )));
        assert!(is_empty_messages_rejection(Some(
            "prefix messages: at least one message is required suffix"
        )));
        assert!(is_empty_messages_rejection(Some(
            "  messages: at least one message is required"
        )));
        assert!(!is_empty_messages_rejection(Some(
            "at least one message is required"
        )));
        assert!(!is_empty_messages_rejection(Some("")));
        assert!(!is_empty_messages_rejection(Some("model not found")));
        assert!(!is_empty_messages_rejection(None));
    }

    #[test]
    fn cleartext_refusal_is_a_case_insensitive_substring_pair() {
        assert!(is_cleartext_refusal(Some(
            "CLEARTEXT communication to 127.0.0.1 not permitted by network security policy"
        )));
        assert!(is_cleartext_refusal(Some(
            "cleartext traffic is NOT PERMITTED here"
        )));
        // Order does not matter.
        assert!(is_cleartext_refusal(Some(
            "not permitted: cleartext connection"
        )));
        assert!(!is_cleartext_refusal(Some("cleartext")));
        assert!(!is_cleartext_refusal(Some("not permitted")));
        assert!(!is_cleartext_refusal(Some(
            "stream was reset: INTERNAL_ERROR"
        )));
        assert!(!is_cleartext_refusal(Some("")));
        assert!(!is_cleartext_refusal(None));
    }

    #[test]
    fn raw_network_error_recognises_only_definite_transport_fragments() {
        for message in [
            "Software caused connection abort",
            "stream was reset: INTERNAL_ERROR",
            "Connection reset by peer",
            "unexpected end of stream",
            "Failed to connect to /10.0.2.2:11434",
            "Read timed out",
            "Connect timed out",
            "SSLHandshakeException: Trust anchor for certification path not found",
            "java.net.UnknownHostException: api.deepseek.com",
            "Unable to resolve host \"api.deepseek.com\"",
            "java.io.EOFException: Stream ended before completion",
            "  BROKEN PIPE  ",
            "certificate verify failed",
            "request timeout",
        ] {
            assert!(is_raw_network_error(Some(message)), "message {message:?}");
        }
        for message in [
            "No available channel for model deepseek-flash",
            "Authentication Fails (governor)",
            "Please write a poem about balance",
            "这张图片不支持",
            "",
            "   ",
            "The model returned an error: unknown tool",
        ] {
            assert!(!is_raw_network_error(Some(message)), "message {message:?}");
        }
        assert!(!is_raw_network_error(None));
    }

    #[test]
    fn abbreviate_provider_message_cuts_at_300_utf16_units() {
        let short = "x".repeat(300);
        assert_eq!(abbreviate_provider_message(&short), short);
        assert_eq!(abbreviate_provider_message("model not found"), "model not found");
        assert_eq!(abbreviate_provider_message(""), "");
        assert_eq!(abbreviate_provider_message(&" ".repeat(300)), " ".repeat(300));

        // 301 x's → 300 x's + one ellipsis.
        let one_over = "x".repeat(301);
        let abbreviated = abbreviate_provider_message(&one_over);
        assert_eq!(abbreviated, format!("{}…", "x".repeat(300)));
        assert_eq!(abbreviated.encode_utf16().count(), 301);

        // BMP CJK characters count one unit each.
        assert_eq!(
            abbreviate_provider_message(&"中".repeat(301)),
            format!("{}…", "中".repeat(300))
        );

        // 299 a's + 😀 (two units) would cut inside the pair: back off one unit.
        let emoji = format!("{}😀", "a".repeat(299));
        assert_eq!(emoji.encode_utf16().count(), 301);
        assert_eq!(
            abbreviate_provider_message(&emoji),
            format!("{}…", "a".repeat(299))
        );

        // 298 a's + 😀 + b: the cut at 300 keeps the whole pair.
        let emoji_kept = format!("{}😀b", "a".repeat(298));
        assert_eq!(emoji_kept.encode_utf16().count(), 301);
        assert_eq!(
            abbreviate_provider_message(&emoji_kept),
            format!("{}😀…", "a".repeat(298))
        );

        // Kotlin trimEnd after the cut: ASCII whitespace, NBSP and U+3000 trim.
        let trailing = format!("{}{}", "a".repeat(298), "  ");
        let trailing = format!("{trailing}{}", "b".repeat(10));
        assert_eq!(
            abbreviate_provider_message(&trailing),
            format!("{}…", "a".repeat(298))
        );
        let nbsp = format!("{}\u{00A0}b", "a".repeat(299));
        assert_eq!(
            abbreviate_provider_message(&nbsp),
            format!("{}…", "a".repeat(299))
        );
        let ideographic_space = format!("{}\u{3000}b", "a".repeat(299));
        assert_eq!(
            abbreviate_provider_message(&ideographic_space),
            format!("{}…", "a".repeat(299))
        );
        // U+0085 is NOT Kotlin whitespace: it survives trimEnd.
        let nel = format!("{}\u{0085}b", "a".repeat(299));
        assert_eq!(
            abbreviate_provider_message(&nel),
            format!("{}\u{0085}…", "a".repeat(299))
        );
        // All-whitespace prefix before the cut collapses to just the ellipsis.
        let spaces = format!("{}xyz", " ".repeat(300));
        assert_eq!(abbreviate_provider_message(&spaces), "…");
    }

    #[test]
    fn compose_provider_error_text_matches_old_cases() {
        assert_eq!(
            compose_provider_error_text(
                Some("HTTP 401"),
                "服务商鉴权失败：请检查 Key",
                Some("（服务端原文：Authentication Fails (governor)）"),
                "：",
            ),
            "HTTP 401：服务商鉴权失败：请检查 Key（服务端原文：Authentication Fails (governor)）"
        );
        assert_eq!(
            compose_provider_error_text(
                None,
                "服务商没有这个模型，请换模型",
                Some("（服务端原文：model not found）"),
                "：",
            ),
            "服务商没有这个模型，请换模型（服务端原文：model not found）"
        );
        // Same hint text twice: kept once.
        assert_eq!(
            compose_provider_error_text(
                Some("请求太频繁，请稍后再试"),
                "请求太频繁，请稍后再试",
                None,
                "：",
            ),
            "请求太频繁，请稍后再试"
        );
        assert_eq!(
            compose_provider_error_text(None, "请求太频繁，请稍后再试", None, "："),
            "请求太频繁，请稍后再试"
        );
        // Blank status hint ignored.
        assert_eq!(
            compose_provider_error_text(Some("   "), "服务商没有这个模型", None, "："),
            "服务商没有这个模型"
        );
        // Blank provider hint dropped; status hint + raw survive.
        assert_eq!(
            compose_provider_error_text(Some("状态提示"), "  ", Some("（原文）"), "："),
            "状态提示（原文）"
        );
        // Both hints blank → only raw.
        assert_eq!(
            compose_provider_error_text(None, "\t", Some("（原文）"), "："),
            "（原文）"
        );
        assert_eq!(compose_provider_error_text(None, "", None, "："), "");
        // English separator.
        assert_eq!(
            compose_provider_error_text(
                Some("HTTP 500"),
                "Server busy",
                Some(" (server said: boom)"),
                ": ",
            ),
            "HTTP 500: Server busy (server said: boom)"
        );
        // Non-blank hints that differ are both kept, in status → provider order;
        // rawDetail is appended directly (no separator), exactly like Kotlin.
        assert_eq!(
            compose_provider_error_text(Some("A"), "B", Some("C"), "|"),
            "A|BC"
        );
    }

    #[test]
    fn http_error_plan_unauthorized_short_circuits_before_other_branches() {
        assert_eq!(
            http_plan(401, Some("whatever"), false),
            json!({"kind": "unauthorized", "code": 401})
        );
        assert_eq!(
            http_plan(401, None, true),
            json!({"kind": "unauthorized", "code": 401})
        );
        // Provider says invalid key, any status (even 400 with a raw body).
        assert_eq!(
            http_plan(400, Some("invalid api key"), false),
            json!({"kind": "unauthorized", "code": 400})
        );
        assert_eq!(
            http_plan(403, Some("  Invalid API Key  "), true),
            json!({"kind": "unauthorized", "code": 403})
        );
        assert_eq!(
            http_plan(500, Some("Authentication Fails: invalid_api_key"), true),
            json!({"kind": "unauthorized", "code": 500})
        );
    }

    #[test]
    fn http_error_plan_no_provider_hint_branches() {
        // 400/422 with non-empty raw → parameter detail (raw full + abbreviated).
        assert_eq!(
            http_plan(400, Some("bad request body"), false),
            json!({
                "kind": "parameterDetail",
                "code": 400,
                "raw": "bad request body",
                "rawAbbreviated": "bad request body"
            })
        );
        assert_eq!(
            http_plan(422, Some("bad request body"), true),
            json!({
                "kind": "parameterDetail",
                "code": 422,
                "raw": "bad request body",
                "rawAbbreviated": "bad request body"
            })
        );
        // Long raw: the plan keeps the full text for comparisons and the
        // 300-unit display form.
        let long = "x".repeat(301);
        assert_eq!(
            http_plan(400, Some(&long), false),
            json!({
                "kind": "parameterDetail",
                "code": 400,
                "raw": long,
                "rawAbbreviated": format!("{}…", "x".repeat(300))
            })
        );
        // 400/422 with missing/blank raw → status hint (badRequest).
        for (code, message) in [(400, None), (400, Some("   ")), (422, None), (422, Some(""))] {
            assert_eq!(
                http_plan(code, message, false),
                json!({"kind": "statusOrRaw", "code": code, "status": "badRequest"}),
                "code {code} message {message:?}"
            );
        }
        // No raw and no provider hint: either the status category or the
        // fallback (no status key).
        assert_eq!(
            http_plan(410, None, false),
            json!({"kind": "statusOrRaw", "code": 410, "status": "fileExpired"})
        );
        assert_eq!(
            http_plan(418, None, false),
            json!({"kind": "statusOrRaw", "code": 418})
        );
        assert_eq!(
            http_plan(418, Some("teapot"), false),
            json!({
                "kind": "statusOrRaw",
                "code": 418,
                "raw": "teapot",
                "rawAbbreviated": "teapot"
            })
        );
        // Raw-only (trimmed) when the status has no hint.
        assert_eq!(
            http_plan(418, Some("  teapot  "), false),
            json!({
                "kind": "statusOrRaw",
                "code": 418,
                "raw": "teapot",
                "rawAbbreviated": "teapot"
            })
        );
        assert_eq!(
            http_plan(500, Some("  upstream broken  "), false),
            json!({
                "kind": "statusOrRaw",
                "code": 500,
                "status": "serverBusy",
                "raw": "upstream broken",
                "rawAbbreviated": "upstream broken"
            })
        );
    }

    #[test]
    fn http_error_plan_large_request_wraps_only_5xx_without_provider_hint() {
        assert_eq!(
            http_plan(503, None, true),
            json!({"kind": "largeRequest", "code": 503, "status": "serverBusy"})
        );
        assert_eq!(
            http_plan(500, Some("upstream broken"), true),
            json!({
                "kind": "largeRequest",
                "code": 500,
                "status": "serverBusy",
                "raw": "upstream broken",
                "rawAbbreviated": "upstream broken"
            })
        );
        // The flag does nothing outside 5xx or without a raw-less hint need.
        assert_eq!(
            http_plan(418, Some("teapot"), true),
            json!({
                "kind": "statusOrRaw",
                "code": 418,
                "raw": "teapot",
                "rawAbbreviated": "teapot"
            })
        );
        assert_eq!(
            http_plan(400, Some("bad body"), true),
            json!({
                "kind": "parameterDetail",
                "code": 400,
                "raw": "bad body",
                "rawAbbreviated": "bad body"
            })
        );
        // A provider hint wins over the large-request branch.
        assert_eq!(
            http_plan(500, Some("no available channel"), true),
            json!({
                "kind": "providerHint",
                "code": 500,
                "status": "serverBusy",
                "provider": "noChannel",
                "raw": "no available channel",
                "rawAbbreviated": "no available channel"
            })
        );
    }

    #[test]
    fn http_error_plan_provider_hint_branches() {
        // badRequest status is omitted from the status hint, like the old
        // `takeUnless { it == error_http_bad_request }`.
        assert_eq!(
            http_plan(422, Some("context length exceeded"), false),
            json!({
                "kind": "providerHint",
                "code": 422,
                "provider": "contextLength",
                "raw": "context length exceeded",
                "rawAbbreviated": "context length exceeded"
            })
        );
        assert_eq!(
            http_plan(400, Some("purpose"), false),
            json!({
                "kind": "providerHint",
                "code": 400,
                "provider": "badRequest",
                "raw": "purpose",
                "rawAbbreviated": "purpose"
            })
        );
        assert_eq!(
            http_plan(400, Some("content moderation rejected"), false),
            json!({
                "kind": "providerHint",
                "code": 400,
                "provider": "contentRisk",
                "raw": "content moderation rejected",
                "rawAbbreviated": "content moderation rejected"
            })
        );
        assert_eq!(
            http_plan(400, Some("invalid_request_error: bad"), false),
            json!({
                "kind": "providerHint",
                "code": 400,
                "provider": "badRequest",
                "raw": "invalid_request_error: bad",
                "rawAbbreviated": "invalid_request_error: bad"
            })
        );
        // Other statuses keep their status category alongside the provider hint.
        assert_eq!(
            http_plan(403, Some("No available channel for model deepseek-flash"), false),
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
            http_plan(415, Some("password-protected document"), false),
            json!({
                "kind": "providerHint",
                "code": 415,
                "status": "unsupportedFile",
                "provider": "fileFormat",
                "raw": "password-protected document",
                "rawAbbreviated": "password-protected document"
            })
        );
        assert_eq!(
            http_plan(410, Some("File does not exist"), false),
            json!({
                "kind": "providerHint",
                "code": 410,
                "status": "fileExpired",
                "provider": "fileExpired",
                "raw": "File does not exist",
                "rawAbbreviated": "File does not exist"
            })
        );
        assert_eq!(
            http_plan(500, Some("Authentication Fails (governor)"), false),
            json!({
                "kind": "providerHint",
                "code": 500,
                "status": "serverBusy",
                "provider": "providerAuth",
                "raw": "Authentication Fails (governor)",
                "rawAbbreviated": "Authentication Fails (governor)"
            })
        );
        // Trimmed raw + abbreviated display text for a long message.
        let raw = format!("no channel available {}", "x".repeat(400));
        assert_eq!(
            http_plan(403, Some(&format!("  {raw}  ")), false),
            json!({
                "kind": "providerHint",
                "code": 403,
                "status": "forbidden",
                "provider": "noChannel",
                "raw": raw,
                "rawAbbreviated": format!("no channel available {}…", "x".repeat(279))
            })
        );
    }

    #[test]
    fn server_error_plan_branches() {
        assert_eq!(
            server_plan(None),
            json!({"kind": "network", "code": 0})
        );
        assert_eq!(
            server_plan(Some("")),
            json!({"kind": "network", "code": 0})
        );
        assert_eq!(
            server_plan(Some(" \t\u{00A0}")),
            json!({"kind": "network", "code": 0})
        );
        // Unknown text: returned raw, trimmed, never abbreviated away.
        assert_eq!(
            server_plan(Some("  something odd  ")),
            json!({
                "kind": "raw",
                "code": 0,
                "raw": "something odd",
                "rawAbbreviated": "something odd"
            })
        );
        let long = "x".repeat(301);
        assert_eq!(
            server_plan(Some(&long)),
            json!({
                "kind": "raw",
                "code": 0,
                "raw": long,
                "rawAbbreviated": format!("{}…", "x".repeat(300))
            })
        );
        // Invalid key → unauthorized (host renders the unauthorized resource).
        assert_eq!(
            server_plan(Some(" invalid api key ")),
            json!({
                "kind": "unauthorized",
                "code": 0,
                "raw": "invalid api key",
                "rawAbbreviated": "invalid api key"
            })
        );
        // Other provider hints: no status, provider + raw.
        assert_eq!(
            server_plan(Some("No available channel for model deepseek-flash")),
            json!({
                "kind": "providerHint",
                "code": 0,
                "provider": "noChannel",
                "raw": "No available channel for model deepseek-flash",
                "rawAbbreviated": "No available channel for model deepseek-flash"
            })
        );
        assert_eq!(
            server_plan(Some("  Authentication Fails (governor)  ")),
            json!({
                "kind": "providerHint",
                "code": 0,
                "provider": "providerAuth",
                "raw": "Authentication Fails (governor)",
                "rawAbbreviated": "Authentication Fails (governor)"
            })
        );
        // Long provider message keeps the full raw and the 300-unit form.
        let raw = format!("rate limit reached {}", "y".repeat(400));
        assert_eq!(
            server_plan(Some(&raw)),
            json!({
                "kind": "providerHint",
                "code": 0,
                "provider": "rateLimit",
                "raw": raw,
                "rawAbbreviated": format!("rate limit reached {}…", "y".repeat(281))
            })
        );
    }

    #[test]
    fn plans_serialize_the_documented_wire_shape() {
        // Unauthorized omits every optional field.
        let raw = http_error_plan_json(401, Some("x"), true);
        assert_eq!(raw, r#"{"kind":"unauthorized","code":401}"#);
        let raw = server_error_plan_json(Some("   "));
        assert_eq!(raw, r#"{"kind":"network","code":0}"#);
        // camelCase keys, no null placeholders for absent values.
        let raw = http_error_plan_json(403, Some("No available channel for model x"), false);
        let value: Value = serde_json::from_str(&raw).unwrap();
        let object = value.as_object().unwrap();
        assert_eq!(object.len(), 6);
        assert!(object.contains_key("rawAbbreviated"));
        assert!(!object.contains_key("raw_abbreviated"));
        assert!(!object.contains_key("rawAbbrev"));
    }

    // ── P1-2 residual: compaction-summary request failure classification ─────

    fn compaction_plan(code: Option<i32>, raw: Option<&str>, retryable: bool) -> Value {
        serde_json::from_str(&compaction_failure_plan_json(code, raw, retryable)).unwrap()
    }

    fn assert_compaction(
        code: Option<i32>,
        raw: Option<&str>,
        retryable: bool,
        expected_kind: &str,
        expected_limit: Option<i32>,
    ) {
        let expected = match expected_limit {
            Some(limit) => json!({"kind": expected_kind, "inputLimit": limit}),
            None => json!({"kind": expected_kind}),
        };
        assert_eq!(
            compaction_plan(code, raw, retryable),
            expected,
            "code={code:?} raw={raw:?} retryable={retryable}"
        );
        let plan = compaction_failure(code, raw, retryable);
        assert_eq!(
            plan.kind, expected_kind,
            "kind code={code:?} raw={raw:?} retryable={retryable}"
        );
        assert_eq!(
            plan.input_limit, expected_limit,
            "limit code={code:?} raw={raw:?} retryable={retryable}"
        );
    }

    #[test]
    fn compaction_failure_vocabulary_matches_kotlin_enum() {
        assert_eq!(CompactionFailureKind::InputLimit.as_str(), "INPUT_LIMIT");
        assert_eq!(CompactionFailureKind::Transient.as_str(), "TRANSIENT");
        assert_eq!(CompactionFailureKind::Timeout.as_str(), "TIMEOUT");
        assert_eq!(CompactionFailureKind::Truncated.as_str(), "TRUNCATED");
        assert_eq!(CompactionFailureKind::Empty.as_str(), "EMPTY");
        assert_eq!(CompactionFailureKind::Permanent.as_str(), "PERMANENT");
    }

    #[test]
    fn compaction_failure_status_and_keyword_matrix() {
        // 401/402/403/404 → PERMANENT (codes; wins over other wording).
        assert_compaction(Some(401), Some("unauthorized"), false, "PERMANENT", None);
        assert_compaction(Some(402), Some("payment required"), false, "PERMANENT", None);
        assert_compaction(Some(403), Some("forbidden"), false, "PERMANENT", None);
        assert_compaction(Some(404), Some("not found"), false, "PERMANENT", None);
        assert_compaction(Some(401), Some("context length exceeded"), false, "PERMANENT", None);
        assert_compaction(Some(403), Some("payload too large"), false, "PERMANENT", None);
        assert_compaction(Some(404), Some("overloaded"), true, "PERMANENT", None);

        // 413 → INPUT_LIMIT; wins over 429/5xx-like transient wording, loses to
        // permanent hints and to 401–404.
        assert_compaction(Some(413), Some("payload too large"), false, "INPUT_LIMIT", None);
        assert_compaction(Some(413), Some("random body"), false, "INPUT_LIMIT", None);
        assert_compaction(Some(413), Some("rate limit reached"), false, "INPUT_LIMIT", None);
        assert_compaction(Some(413), Some("insufficient quota"), false, "PERMANENT", None);
        assert_compaction(Some(413), Some("invalid api key"), false, "INPUT_LIMIT", None);

        // 429 / 5xx → TRANSIENT.
        assert_compaction(Some(429), Some("slow down"), false, "TRANSIENT", None);
        assert_compaction(Some(429), Some("invalid api key"), false, "TRANSIENT", None);
        assert_compaction(Some(429), Some("insufficient quota"), false, "PERMANENT", None);
        assert_compaction(Some(500), Some("server error"), false, "TRANSIENT", None);
        assert_compaction(Some(502), Some("bad gateway"), false, "TRANSIENT", None);
        assert_compaction(Some(503), Some("busy"), false, "TRANSIENT", None);
        assert_compaction(Some(529), Some("overloaded"), false, "TRANSIENT", None);
        assert_compaction(Some(599), Some("weird"), false, "TRANSIENT", None);
        assert_compaction(Some(500), Some("invalid api key"), false, "TRANSIENT", None);
        assert_compaction(Some(500), Some("context length exceeded"), false, "INPUT_LIMIT", None);
        assert_compaction(Some(500), Some("prompt is too long"), false, "INPUT_LIMIT", None);
        assert_compaction(
            Some(500),
            Some("Authentication Fails (governor)"),
            false,
            "PERMANENT",
            None,
        );

        // Statuses outside the special sets are not transient by themselves.
        assert_compaction(Some(408), Some("timeout"), false, "PERMANENT", None);
        assert_compaction(Some(408), Some("timeout"), true, "TRANSIENT", None);
        assert_compaction(Some(400), Some("bad request"), false, "PERMANENT", None);
        assert_compaction(Some(400), Some("bad request"), true, "TRANSIENT", None);
        assert_compaction(Some(418), Some("teapot"), false, "PERMANENT", None);
        assert_compaction(Some(600), Some("odd"), false, "PERMANENT", None);
        assert_compaction(Some(0), Some("odd"), false, "PERMANENT", None);
        assert_compaction(Some(-1), Some("odd"), true, "TRANSIENT", None);
        assert_compaction(None, Some("some odd error"), false, "PERMANENT", None);
        assert_compaction(None, Some("some odd error"), true, "TRANSIENT", None);

        // `overloaded` wording (case-insensitive, untrimmed substring).
        assert_compaction(None, Some("overloaded_error"), false, "TRANSIENT", None);
        assert_compaction(None, Some("Overloaded"), false, "TRANSIENT", None);
        assert_compaction(None, Some("OVERLOADED_ERROR"), false, "TRANSIENT", None);
        assert_compaction(None, Some("over loaded"), false, "PERMANENT", None);
        assert_compaction(Some(400), Some("everything is overloaded"), false, "TRANSIENT", None);
        assert_compaction(Some(401), Some("overloaded"), false, "PERMANENT", None);
        assert_compaction(Some(401), Some("overloaded"), true, "PERMANENT", None);

        // Legacy quirk: the provider hint `unauthorized` (invalid-key wording) is
        // not in the permanent-hint list; a retryable non-401..404 status wins.
        assert_compaction(None, Some("invalid api key"), false, "PERMANENT", None);
        assert_compaction(None, Some("invalid api key"), true, "TRANSIENT", None);
        assert_compaction(Some(400), Some("invalid api key"), false, "PERMANENT", None);
        assert_compaction(Some(400), Some("invalid api key"), true, "TRANSIENT", None);

        // Provider hints that are PERMANENT regardless of retryable.
        for raw in [
            "Authentication Fails (governor)",
            "authentication failed",
            "insufficient_quota",
            "余额不足",
            "Insufficient balance",
            "model_not_found",
            "The model `x` does not exist",
            "No available channel for model deepseek-flash",
        ] {
            assert_compaction(None, Some(raw), true, "PERMANENT", None);
            assert_compaction(Some(400), Some(raw), true, "PERMANENT", None);
        }

        // Provider hints that are INPUT_LIMIT (win over retryable/5xx/429).
        for raw in ["context length exceeded", "prompt is too long: 150000 tokens"] {
            assert_compaction(None, Some(raw), true, "INPUT_LIMIT", None);
            assert_compaction(Some(429), Some(raw), false, "INPUT_LIMIT", None);
            assert_compaction(Some(503), Some(raw), false, "INPUT_LIMIT", None);
        }
        // This wording also carries a "maximum context length is N tokens" limit.
        assert_compaction(
            None,
            Some("This model's maximum context length is 65536 tokens"),
            true,
            "INPUT_LIMIT",
            Some(65_536),
        );
        assert_compaction(
            Some(503),
            Some("This model's maximum context length is 65536 tokens"),
            false,
            "INPUT_LIMIT",
            Some(65_536),
        );
        // Non-keyword Chinese wording falls through to PERMANENT.
        assert_compaction(None, Some("请求被拒绝"), false, "PERMANENT", None);
        for raw in [
            "request_too_large",
            "request body too large",
            "request entity too large",
            "payload too large",
            "request size exceeds limit",
        ] {
            assert_compaction(Some(400), Some(raw), false, "INPUT_LIMIT", None);
            assert_compaction(Some(429), Some(raw), false, "INPUT_LIMIT", None);
        }

        // Rate-limit hints are TRANSIENT; content/file/bad-request hints fall
        // through to PERMANENT unless retryable is set.
        for raw in ["rate_limit_error", "Too many requests", "Rate limit reached for requests"] {
            assert_compaction(Some(400), Some(raw), false, "TRANSIENT", None);
            assert_compaction(None, Some(raw), false, "TRANSIENT", None);
        }
        for raw in [
            "content moderation rejected",
            "password-protected document",
            "file has expired",
            "purpose",
            "messages: at least one message is required",
        ] {
            assert_compaction(Some(400), Some(raw), false, "PERMANENT", None);
            assert_compaction(Some(400), Some(raw), true, "TRANSIENT", None);
        }

        // Missing raw message.
        assert_compaction(Some(401), None, false, "PERMANENT", None);
        assert_compaction(Some(413), None, false, "INPUT_LIMIT", None);
        assert_compaction(Some(503), None, false, "TRANSIENT", None);
        assert_compaction(None, None, false, "PERMANENT", None);
        assert_compaction(None, None, true, "TRANSIENT", None);
    }

    #[test]
    fn compaction_failure_limit_extraction_table() {
        // Old CompactionResponseTest / ContextCompactionTest vectors.
        assert_compaction(
            Some(400),
            Some("user input too long, 32942 tokens exceeds max 32768 tokens"),
            false,
            "INPUT_LIMIT",
            Some(32_768),
        );
        assert_compaction(
            None,
            Some("maximum context length is 32,768 tokens"),
            false,
            "INPUT_LIMIT",
            Some(32_768),
        );
        assert_compaction(None, Some("context length exceeded"), false, "INPUT_LIMIT", None);
        assert_compaction(
            Some(400),
            Some("user input too long, 270000 tokens exceeds max 150000 tokens"),
            false,
            "INPUT_LIMIT",
            Some(150_000),
        );
        assert_compaction(
            Some(400),
            Some("prompt is too long: 150000 tokens"),
            false,
            "INPUT_LIMIT",
            None,
        );

        // Code 413 forces INPUT_LIMIT regardless of wording so the tables below
        // exercise limit extraction alone. Both legacy regexes are tried in
        // order; each contributes only its first match.
        let cases: &[(&str, Option<i32>)] = &[
            // First regex: max / maximum / (context) / (length) / (is) | limit (is).
            ("max 4096 tokens", Some(4096)),
            ("maximum 4096 tokens", Some(4096)),
            ("max length 4096 tokens", Some(4096)),
            ("max context 4096 tokens", Some(4096)),
            ("max context length 4096 tokens", Some(4096)),
            ("maximum context length is 4096 tokens", Some(4096)),
            ("maximum context length is 32,768 tokens", Some(32_768)),
            ("max is 4096 tokens", Some(4096)),
            ("limit 4096 tokens", Some(4096)),
            ("limit is 4096 tokens", Some(4096)),
            ("limit: 4096 tokens", Some(4096)),
            ("limit : = 4096 tokens", Some(4096)),
            ("limit=4096tokens", Some(4096)),
            ("max: 2048 tokens", Some(2048)),
            ("max = 2048 tokens", Some(2048)),
            ("MAX 4096 TOKENS", Some(4096)),
            ("Maximum Context Length Is 32,768 Tokens", Some(32_768)),
            // Kotlin regex is Unicode case-insensitive: long s folds to `s`.
            ("max 4096 token\u{017F}", Some(4096)),
            // Java `\s` (ASCII whitespace) applies between the number and "tokens",
            // not between "max" and the digits.
            ("max 4096\ntokens", Some(4096)),
            ("max 4096\ttokens", Some(4096)),
            ("max\n4096 tokens", None),
            ("max\t4096 tokens", None),
            // Kotlin regex `\s` is ASCII whitespace: NBSP is not whitespace.
            ("max 4096\u{00A0}tokens", None),
            ("4096\u{00A0}token maximum", None),
            ("max 1,000,000 tokens", Some(1_000_000)),
            ("max 0032768 tokens", Some(32_768)),
            ("max 2147483647 tokens", Some(i32::MAX)),
            // Legacy mismatches (kept): plural "tokens" is required by pattern 1,
            // so "token" alone / "max tokens 4096" do not extract.
            ("limit is 4096 token", None),
            ("max tokens 4096 tokens", None),
            // Second regex: "<number> (token)? maximum".
            ("8192 maximum", Some(8192)),
            ("8192maximum", Some(8192)),
            ("8192 token maximum", Some(8192)),
            ("8192 TOKEN MAXIMUM", Some(8192)),
            ("32,768 token maximum", Some(32_768)),
            ("32,768 maximum", Some(32_768)),
            // Legacy: pattern 2 does not accept plural "tokens maximum".
            ("8192 tokens maximum", None),
            ("32,768 tokens maximum", None),
            ("8192 TOKENS MAXIMUM", None),
            // First pattern wins when both would match.
            ("max 8192 tokens; 32768 token maximum", Some(8192)),
            // Only the first match of each pattern is considered.
            ("max 0 tokens; max 4096 tokens", None),
            ("max 0 tokens; 4096 token maximum", Some(4096)),
            ("0 token maximum; 4096 token maximum", None),
            ("0 maximum; 4096 maximum", None),
            // Overflow is skipped (toIntOrNull → null), then pattern 2 is tried.
            ("max 99999999999 tokens; 4096 token maximum", Some(4096)),
            ("99999999999 token maximum; 4096 token maximum", None),
            ("max 99999999999 tokens", None),
            ("max 2147483648 tokens", None),
            // Zero / negative / no-number values are not extracted.
            ("max 0 tokens", None),
            ("0 maximum", None),
            ("max -1 tokens", None),
            ("-4096 maximum", Some(4096)),
            ("no numbers here", None),
            ("", None),
        ];
        for &(raw, expected) in cases {
            assert_compaction(
                Some(413),
                Some(raw),
                false,
                "INPUT_LIMIT",
                expected,
            );
        }
    }

    #[test]
    fn compaction_failure_extracts_limits_only_for_input_limit_kind() {
        assert_compaction(
            Some(401),
            Some("maximum context length is 32768 tokens"),
            false,
            "PERMANENT",
            None,
        );
        assert_compaction(Some(403), Some("max 4096 tokens"), false, "PERMANENT", None);
        assert_compaction(Some(503), Some("max 4096 tokens"), false, "TRANSIENT", None);
        assert_compaction(Some(400), Some("max 4096 tokens"), false, "PERMANENT", None);
        assert_compaction(
            None,
            Some("overloaded, max 4096 tokens"),
            false,
            "TRANSIENT",
            None,
        );
        // Input-limit hints still extract when combined with 429/5xx wording.
        assert_compaction(
            Some(429),
            Some("maximum context length is 32768 tokens"),
            false,
            "INPUT_LIMIT",
            Some(32_768),
        );
        assert_compaction(
            Some(503),
            Some("maximum context length is 32768 tokens"),
            false,
            "INPUT_LIMIT",
            Some(32_768),
        );
    }

    #[test]
    fn compaction_failure_plan_json_shape() {
        assert_eq!(
            compaction_failure_plan_json(
                Some(400),
                Some("context length exceeded, max 32768 tokens"),
                false
            ),
            r#"{"kind":"INPUT_LIMIT","inputLimit":32768}"#
        );
        assert_eq!(
            compaction_failure_plan_json(Some(413), Some("payload too large"), false),
            r#"{"kind":"INPUT_LIMIT"}"#
        );
        assert_eq!(
            compaction_failure_plan_json(Some(503), Some("busy"), false),
            r#"{"kind":"TRANSIENT"}"#
        );
        assert_eq!(
            compaction_failure_plan_json(None, Some("some odd error"), false),
            r#"{"kind":"PERMANENT"}"#
        );
        assert_eq!(
            compaction_failure_plan_json(Some(401), None, false),
            r#"{"kind":"PERMANENT"}"#
        );
        // No null placeholders; camelCase key.
        let value = compaction_plan(Some(413), Some("payload too large"), false);
        assert_eq!(value.as_object().unwrap().len(), 1);
        let value = compaction_plan(Some(400), Some("context length exceeded, max 512 tokens"), false);
        assert!(value.as_object().unwrap().contains_key("inputLimit"));
        assert!(!value.as_object().unwrap().contains_key("input_limit"));
    }
}
