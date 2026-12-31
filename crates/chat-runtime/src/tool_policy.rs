//! Tool-runtime policy and live tool-history token accounting (Round 191).
//!
//! Rust owns the runtime gate derivation (`runtimeState`), the token accounting
//! for the current turn's transient tool history, the whole-turn tool/request
//! route composition (P1-1 `resolve_turn_tool_policy` / `turn_tool_policy_plan`)
//! and the public-page URL rules (`public_page`, `readable_page_urls`,
//! `web_candidate_urls`). Kotlin keeps only JSON-to-string extraction and the
//! `TurnToolPolicy` DTO mapping.

use chat_core::estimate_tokens;
use chat_core::model_registry::{provider_default_base_url, ProviderKind, DEEPSEEK_FLASH};
use regex::Regex;
use serde::Deserialize;
use serde_json::json;
use std::sync::OnceLock;
use url::Url;

use crate::agent_session_plan::{official_flash, search_api_configured};
use crate::image_intent::{image_generation_intent, Intent};
use crate::image_route::native_image_adapter;
use crate::search_route::{resolve_search_route, uses_automatic_open_ai_search};
use crate::settings_routing::{
    effective_model_id, is_official_deepseek_endpoint, is_official_openai_endpoint, ApiStyle,
};

// ---------------------------------------------------------------------------
// Public-page URL rules (P1-1)
// ---------------------------------------------------------------------------

/// `HttpLink` from `TurnToolPolicy.kt` / `AnthropicRequestBuilderParts1.kt`:
/// `Regex("https?://[^\\s<>]+", IGNORE_CASE)`. Kotlin's `IGNORE_CASE` only
/// folds ASCII and Java's default `\s` is ASCII-only, so the scheme is matched
/// with explicit ASCII classes and whitespace is spelled out (`\s` in Rust
/// would also split on Unicode whitespace such as NBSP).
fn http_link() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        Regex::new(r"[hH][tT][tT][pP][sS]?://[^ \t\n\x0B\f\r<>]+")
            .expect("valid http link regex")
    })
}

/// `explicitWebLink` from `SearchAugmentation.kt`: it additionally excludes
/// `"` and full-width `）` from a candidate token.
fn explicit_web_link() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        Regex::new(r#"[hH][tT][tT][pP][sS]?://[^ \t\n\x0B\f\r<>"）)]+"#)
            .expect("valid explicit web link regex")
    })
}

const READABLE_URL_TRAILING: [char; 6] = ['.', ',', '。', '，', ')', '）'];
const WEB_CANDIDATE_TRAILING: [char; 4] = ['.', ',', '。', '，'];

/// `SearchAugmentation.publicPage`: only http/https, no credentials, a dotted
/// host whose final label contains an ASCII lowercase letter, never a
/// `.localhost` / `.local` / `.internal` / `.onion` host, at most 2048 UTF-16
/// code units, and the fragment removed. The rest of the URL is normalized
/// like OkHttp's `HttpUrl` (scheme/host case, IDN punycode, default ports,
/// path/query percent-encoding and dot-segment removal).
pub fn public_page(raw: &str) -> Option<String> {
    // Kotlin `String.length` counts UTF-16 code units, not scalar values.
    if raw.encode_utf16().count() > 2048 {
        return None;
    }
    // OkHttp trims only these ASCII whitespace characters at the two ends; the
    // `url` crate would also trim every C0 control, turning e.g. a leading
    // vertical tab or NUL into an accepted URL where OkHttp returns null.
    let trimmed = raw.trim_matches(|c| matches!(c, ' ' | '\t' | '\n' | '\r' | '\x0C'));
    if let Some(first) = trimmed.chars().next() {
        if first.is_control() || first.is_whitespace() {
            return None;
        }
    }
    // OkHttp removes tab/LF/CR/FF inside the path and query, but rejects them
    // in the scheme/authority. The `url` crate strips tab/LF/CR everywhere (so
    // an invalid authority would be silently accepted) and encodes FF.
    let authority_end = okhttp_authority_end(trimmed);
    if trimmed[..authority_end]
        .chars()
        .any(|c| matches!(c, '\t' | '\n' | '\r' | '\x0C'))
    {
        return None;
    }
    let mut prepared: String = trimmed.chars().filter(|c| *c != '\x0C').collect();
    // The `url` crate strips trailing C0 controls, whereas OkHttp percent-
    // encodes trailing control characters that are part of the path. Protect
    // them by encoding only the trailing ones before parsing.
    let mut trailing_controls: Vec<char> = Vec::new();
    while let Some(last) = prepared.chars().last() {
        if (last as u32) < 0x20 {
            prepared.pop();
            trailing_controls.push(last);
        } else {
            break;
        }
    }
    for control in trailing_controls.iter().rev() {
        prepared.push_str(&format!("%{:02X}", *control as u32));
    }
    let mut url = Url::parse(&prepared).ok()?;
    if !matches!(url.scheme(), "http" | "https") {
        return None;
    }
    // OkHttp rejects port 0 (valid range is 1..=65535); the `url` crate parses
    // it, so keep the same acceptance boundary.
    if url.port() == Some(0) {
        return None;
    }
    let raw_host = url.host_str()?;
    // OkHttp rejects empty labels before any single trailing root dot
    // (`example.com..`, `a..b`); the `url` crate accepts trailing double dots.
    if raw_host.starts_with('.') || raw_host.contains("..") {
        return None;
    }
    let host = raw_host.trim_end_matches('.');
    if !url.username().is_empty()
        || url.password().is_some_and(|password| !password.is_empty())
        || !host.contains('.')
        || host.contains(':')
    {
        return None;
    }
    let last_label = host.rsplit_once('.')?.1;
    if !last_label.bytes().any(|byte| byte.is_ascii_lowercase()) {
        return None;
    }
    if host.ends_with(".localhost")
        || host.ends_with(".local")
        || host.ends_with(".internal")
        || host.ends_with(".onion")
    {
        return None;
    }
    url.set_fragment(None);
    let rendered = url.to_string();
    Some(encode_path_pipes(&rendered))
}

/// Byte index just past the scheme + authority prefix (for control validation).
fn okhttp_authority_end(input: &str) -> usize {
    let bytes = input.as_bytes();
    let mut index = input.find(':').map(|colon| colon + 1).unwrap_or(0);
    while index < bytes.len() && matches!(bytes[index], b'/' | b'\\') {
        index += 1;
    }
    while index < bytes.len() && !matches!(bytes[index], b'/' | b'\\' | b'?' | b'#') {
        index += 1;
    }
    index
}

/// OkHttp percent-encodes `|` in the path (`%7C`) while leaving it literal in
/// the query; the `url` crate leaves it literal in both.
fn encode_path_pipes(rendered: &str) -> String {
    let Some(scheme_sep) = rendered.find("://") else {
        return rendered.to_string();
    };
    let authority_start = scheme_sep + 3;
    let path_end = rendered[authority_start..]
        .find(['?', '#'])
        .map(|offset| authority_start + offset)
        .unwrap_or(rendered.len());
    let Some(path_start) = rendered[authority_start..path_end]
        .find('/')
        .map(|offset| authority_start + offset)
    else {
        return rendered.to_string();
    };
    let path = &rendered[path_start..path_end];
    if !path.contains('|') {
        return rendered.to_string();
    }
    format!(
        "{}{}{}",
        &rendered[..path_start],
        path.replace('|', "%7C"),
        &rendered[path_end..]
    )
}

/// `TurnToolPolicy.kt` `readablePageUrls`: only the first six regex matches are
/// considered (before validity filtering), each trailing punctuation character
/// is trimmed, then `public_page` decides; first occurrence order is kept.
pub fn readable_page_urls(question: &str) -> Vec<String> {
    collect_public_pages(http_link().find_iter(question).take(6), &READABLE_URL_TRAILING)
}

/// `SearchAugmentation.registerLinks`: first six `explicitWebLink` matches
/// (again before filtering), trailing `.,。，` trimmed and `public_page` applied.
pub fn web_candidate_urls(text: &str) -> Vec<String> {
    collect_public_pages(
        explicit_web_link().find_iter(text).take(6),
        &WEB_CANDIDATE_TRAILING,
    )
}

fn collect_public_pages<'a>(
    matches: impl Iterator<Item = regex::Match<'a>>,
    trailing: &[char],
) -> Vec<String> {
    let mut urls: Vec<String> = Vec::new();
    for found in matches {
        let raw = found.as_str().trim_end_matches(trailing);
        if let Some(url) = public_page(raw) {
            if !urls.contains(&url) {
                urls.push(url);
            }
        }
    }
    urls
}

// ---------------------------------------------------------------------------
// Whole-turn tool/request route composition (P1-1)
// ---------------------------------------------------------------------------

fn default_true() -> bool {
    true
}

/// Image-generation settings subset used by `resolveTurnToolPolicy`.
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ImageGenApiInput {
    pub enabled: bool,
    pub model_id: String,
    pub native_responses_enabled: bool,
}

/// Search-API settings subset (credentials are reduced to presence booleans by
/// the host, so encrypted keys never cross the FFI boundary).
#[derive(Debug, Clone, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct SearchApiInput {
    pub enabled: bool,
    pub reuse_chat_key: bool,
    pub base_url: String,
    pub search_path: String,
}

impl Default for SearchApiInput {
    fn default() -> Self {
        Self {
            enabled: false,
            reuse_chat_key: true,
            base_url: String::new(),
            search_path: "/v1/tools/search".to_string(),
        }
    }
}

/// Host-supplied inputs for one turn's shared tool/request policy.
///
/// `model_id` is `ConversationSettings.model.id` (pre-alias); the route's
/// stored model id is not read, matching the old Kotlin composition.
#[derive(Debug, Clone, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct TurnPolicyInput {
    pub provider_id: String,
    pub base_url: String,
    pub model_id: String,
    pub api_style: String,
    pub api_style_id: String,
    pub image_gen_api: ImageGenApiInput,
    pub search_api: SearchApiInput,
    pub chat_key_present: bool,
    pub encrypted_key_present: bool,
    pub question: String,
    pub has_attached_images: bool,
    pub has_previous_generated_image: bool,
    #[serde(default = "default_true")]
    pub allow_client_tools: bool,
    #[serde(default = "default_true")]
    pub image_generation_allowed: bool,
}

impl Default for TurnPolicyInput {
    fn default() -> Self {
        Self {
            provider_id: String::new(),
            base_url: String::new(),
            model_id: String::new(),
            api_style: String::new(),
            api_style_id: "AUTO".to_string(),
            image_gen_api: ImageGenApiInput::default(),
            search_api: SearchApiInput::default(),
            chat_key_present: false,
            encrypted_key_present: false,
            question: String::new(),
            has_attached_images: false,
            has_previous_generated_image: false,
            allow_client_tools: true,
            image_generation_allowed: true,
        }
    }
}

/// Every rule-derived field of the old Kotlin `TurnToolPolicy`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TurnPolicyPlan {
    pub api_style: String,
    pub base_url: String,
    pub wire_model_id: String,
    pub image_intent: String,
    pub native_image_adapter: Option<String>,
    pub image_route_available: bool,
    pub native_gemini_turn: bool,
    pub automatic_search: bool,
    pub image_tool_enabled: bool,
    pub search_route: String,
    pub official_deepseek: bool,
    pub official_flash: bool,
    pub flash_extensions: bool,
    pub has_url: bool,
    pub readable_page_urls: Vec<String>,
    pub allow_client_session: bool,
}

/// Compose one turn's tool/request policy. Returns `None` only for an invalid
/// explicit `apiStyle`; every other input has the old Kotlin defaults.
pub fn resolve_turn_tool_policy(input: &TurnPolicyInput) -> Option<TurnPolicyPlan> {
    let api_style = ApiStyle::from_id(&input.api_style)?;
    // Kotlin: `runCatching { ProviderKind.valueOf(providerId) }.getOrDefault(DEEPSEEK)`.
    let provider = match input.provider_id.as_str() {
        "DEEPSEEK" => ProviderKind::Deepseek,
        "OPENCODE_GO" => ProviderKind::OpenCodeGo,
        "CUSTOM" => ProviderKind::Custom,
        _ => ProviderKind::Deepseek,
    };
    let base_url = if input.base_url.trim().is_empty() {
        provider_default_base_url(provider).to_string()
    } else {
        input.base_url.clone()
    };
    let wire_model_id = effective_model_id(&base_url, &input.model_id);
    // `resolvedRoute.nativeImageAdapter(wireModelId)` re-resolves the protocol
    // from the route's stored `apiStyleId` (not the explicit `apiStyle` arg).
    let resolved_api_style = ApiStyle::resolve(provider.as_str(), &input.api_style_id, &base_url);
    let native_adapter = native_image_adapter(
        input.image_gen_api.native_responses_enabled,
        input.image_gen_api.enabled,
        &wire_model_id,
        resolved_api_style.as_str(),
    );
    let image_route_available = if input.image_gen_api.enabled {
        !input.image_gen_api.model_id.trim().is_empty()
    } else {
        native_adapter.is_some()
    };
    let allow_client_tools = input.allow_client_tools;
    let intent = if allow_client_tools {
        image_generation_intent(
            &input.question,
            input.has_attached_images || input.has_previous_generated_image,
        )
    } else {
        Intent::None
    };
    let wants_image = matches!(intent, Intent::Create | Intent::Edit);
    // G11: the frozen image_generation contract gates the native Gemini direct
    // path too. When denied, no direct image request is issued and the turn
    // falls through to the normal text flow (image_tool_enabled is also false).
    let native_gemini_turn = wants_image
        && input.image_generation_allowed
        && !input.image_gen_api.enabled
        && native_adapter.as_deref() == Some("GEMINI");
    let automatic_search = is_official_openai_endpoint(&base_url)
        && uses_automatic_open_ai_search(&wire_model_id, api_style.as_str());
    let image_tool_enabled = image_route_available
        && !native_gemini_turn
        && !automatic_search
        && allow_client_tools
        && input.image_generation_allowed;
    let has_configured_search_api = search_api_configured(
        input.search_api.enabled,
        input.search_api.reuse_chat_key,
        input.chat_key_present,
        input.encrypted_key_present,
        &base_url,
        &input.search_api.base_url,
        &input.search_api.search_path,
    );
    let search_route = resolve_search_route(
        &base_url,
        &wire_model_id,
        api_style.as_str(),
        image_tool_enabled,
        has_configured_search_api,
    );
    let official_deepseek = is_official_deepseek_endpoint(&base_url);
    let official_flash = official_flash(&base_url, &wire_model_id);
    let flash_extensions = official_deepseek && wire_model_id == DEEPSEEK_FLASH;
    let has_url = http_link().is_match(&input.question);
    let readable_page_urls = readable_page_urls(&input.question);
    Some(TurnPolicyPlan {
        api_style: api_style.as_str().to_string(),
        base_url,
        wire_model_id,
        image_intent: intent.as_str().to_string(),
        native_image_adapter: native_adapter,
        image_route_available,
        native_gemini_turn,
        automatic_search,
        image_tool_enabled,
        search_route: search_route.as_str().to_string(),
        official_deepseek,
        official_flash,
        flash_extensions,
        has_url,
        readable_page_urls,
        allow_client_session: allow_client_tools,
    })
}

/// JSON entry point: decode a host request and compose the whole-turn policy.
pub fn turn_tool_policy_plan(request_json: &str) -> Option<TurnPolicyPlan> {
    let input: TurnPolicyInput = serde_json::from_str(request_json).ok()?;
    resolve_turn_tool_policy(&input)
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ChatHistoryMessage {
    role: String,
    content: String,
    tool_calls: Vec<String>,
    tool_call_id: Option<String>,
    reasoning: Option<String>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct AnthropicHistoryMessage {
    role: String,
    content: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ToolPolicyRequest {
    op: String,
    #[serde(rename = "allowClientSession")]
    allow_client_session: bool,
    search_route: String,
    official_flash: bool,
    image_tool_enabled: bool,
    readable_page_urls: Vec<String>,
    has_url: bool,
    automatic_search: bool,
    web_switch_on: bool,
    text_only: bool,
    image_route_available: bool,
    chat: Vec<ChatHistoryMessage>,
    messages: Vec<AnthropicHistoryMessage>,
    responses: Vec<String>,
    /// G14: context window and host-side estimates for the in-turn tool budget.
    /// `windowTokens <= 0` means the host does not know the window; tools stay
    /// allowed (same as before this rule existed).
    window_tokens: i64,
    used_tokens: i64,
    live_tool_history_tokens: i64,
}

fn runtime_state(request: &ToolPolicyRequest) -> Option<serde_json::Value> {
    let route = request.search_route.as_str();
    let known_route = matches!(
        route,
        "UNAVAILABLE"
            | "INDEPENDENT"
            | "FLASH_NATIVE"
            | "FLASH_BRIDGE"
            | "RESPONSES_NATIVE"
            | "AUTOMATIC"
    );
    if !known_route {
        return None;
    }
    let text_only = request.text_only;
    let web_switch_on = request.web_switch_on;
    let web_session = request.allow_client_session && !text_only && route == "INDEPENDENT";
    let search_through_flash = !text_only && route == "FLASH_BRIDGE";
    let fetch_through_flash = !text_only
        && request.official_flash
        && request.image_tool_enabled
        && !web_session
        && !request.readable_page_urls.is_empty();
    let native_read_available =
        !text_only && request.official_flash && !request.image_tool_enabled && request.has_url;
    let client_search = !text_only && web_switch_on && (web_session || search_through_flash);
    let client_fetch = !text_only && web_switch_on && (web_session || fetch_through_flash);
    let native_search =
        !text_only && web_switch_on && matches!(route, "FLASH_NATIVE" | "RESPONSES_NATIVE");
    let automatic = !text_only && request.automatic_search;
    Some(json!({
        "webConfigured": route != "UNAVAILABLE",
        "webFetchEnabled": client_fetch,
        "imageConfigured": request.image_route_available,
        "imageExposed": request.image_tool_enabled && !text_only,
        "clientSearchEnabled": client_search,
        "webSwitchOn": web_switch_on,
        "nativeSearchEnabled": native_search,
        "nativeFetchEnabled": !text_only && web_switch_on && native_read_available,
        "automaticSearchEnabled": automatic,
    }))
}

fn live_history_tokens(request: &ToolPolicyRequest) -> i64 {
    let mut tokens: i64 = 0;
    for message in &request.chat {
        tokens += estimate_tokens(&message.role) as i64 + 8;
        tokens += estimate_tokens(&message.content) as i64;
        for call in &message.tool_calls {
            tokens += estimate_tokens(call) as i64 + 4;
        }
        if let Some(id) = &message.tool_call_id {
            tokens += estimate_tokens(id) as i64 + 4;
        }
        if let Some(reasoning) = &message.reasoning {
            tokens += estimate_tokens(reasoning) as i64;
        }
    }
    for message in &request.messages {
        tokens += estimate_tokens(&message.role) as i64 + 8;
        tokens += estimate_tokens(&message.content) as i64;
    }
    for item in &request.responses {
        tokens += estimate_tokens(item) as i64 + 6;
    }
    tokens
}

/// G14: decide whether the next agent round may still offer tools. The safety
/// reserve is 10% of the window (at least 1024 tokens); once `window - used -
/// liveToolHistory` is at or below that reserve, tools are withdrawn and the
/// model must answer with what it already has. Unknown/non-positive windows
/// keep the historical "allow" behaviour.
///
/// G14 also outputs `resultCharBudget` — the per-tool-result character cap the
/// host should apply to the next result. It is derived from the slack left
/// after the reserve (`3 chars/token`, clamped to 2000..12000) so a single
/// long page cannot consume the remaining window; unknown windows keep the
/// legacy 12000-character cap. This is a host-facing limit only (the host owns
/// the actual page/tool payload), shared so Kotlin and Swift trim identically.
///
/// `maxToolCallsThisRound` further bounds how many tool calls the host may
/// execute in the next round: 0 when tools are withheld, then 1/2/3/4 as the
/// result budget grows past 2k/4k/8k chars. This keeps a tight window from
/// spending four results in one round; unknown windows keep the policy default 4.
///
/// `turnResultCharBudget` is the cumulative evidence cap for the whole turn
/// (`clamp(slack × 3, 4000, 24000)`); the host subtracts each executed result
/// and stops further tool calls once it is exhausted. Unknown windows return
/// `null` (no cumulative cap, preserving the legacy behaviour).
///
/// `compactToolHistory` asks the host to deterministically shorten older tool
/// results (keeping the most recent `keepRecentToolResults` intact, truncating
/// older ones to `oldToolResultCharLimit` chars + a marker) before the next
/// request. It triggers once live tool history exceeds
/// `max(remaining / 2, 2048)` tokens; unknown windows keep it off.
fn tool_turn_budget(request: &ToolPolicyRequest) -> serde_json::Value {
    let used = request.used_tokens.max(0);
    let live = request.live_tool_history_tokens.max(0);
    let total = used.saturating_add(live);
    if request.window_tokens <= 0 {
        return json!({
            "knownWindow": false,
            "allowTools": true,
            "remainingTokens": 0,
            "reserveTokens": 0,
            "usedTokens": total,
            "safetyTriggered": false,
            "resultCharBudget": 12_000,
            "maxToolCallsThisRound": 4,
            "turnResultCharBudget": serde_json::Value::Null,
            "compactToolHistory": false,
            "keepRecentToolResults": 2,
            "oldToolResultCharLimit": 600,
        });
    }
    let window = request.window_tokens;
    let reserve = (window / 10).max(1024);
    let remaining = (window - total).max(0);
    let allow = remaining > reserve;
    // Slack tokens left after keeping the safety reserve; 3 chars/token is a
    // conservative mixed CJK/ASCII estimate for tool evidence text.
    let result_char_budget = remaining
        .saturating_sub(reserve)
        .saturating_mul(3)
        .clamp(2_000, 12_000);
    // Twice the per-result cap: enough for a normal multi-call round, but
    // bounded so the turn cannot keep accumulating pages (4k..24k chars).
    let turn_result_char_budget = result_char_budget.saturating_mul(2).clamp(4_000, 24_000);
    let history_threshold = (remaining / 2).max(2048);
    let compact_tool_history = live > history_threshold;
    let keep_recent_tool_results = 2;
    let old_tool_result_char_limit = (result_char_budget / 4).clamp(300, 1_200);
    let max_tool_calls_this_round = if !allow {
        0
    } else {
        match result_char_budget {
            0..=2_000 => 1,
            2_001..=4_000 => 2,
            4_001..=8_000 => 3,
            _ => 4,
        }
    };
    json!({
        "knownWindow": true,
        "allowTools": allow,
        "remainingTokens": remaining,
        "reserveTokens": reserve,
        "usedTokens": total,
        "safetyTriggered": !allow,
        "resultCharBudget": result_char_budget,
        "maxToolCallsThisRound": max_tool_calls_this_round,
        "turnResultCharBudget": turn_result_char_budget,
        "compactToolHistory": compact_tool_history,
        "keepRecentToolResults": keep_recent_tool_results,
        "oldToolResultCharLimit": old_tool_result_char_limit,
    })
}

/// G11: one admission decision shared by every app-initiated image path:
/// - `allowExplicit`: explicit image mode / retry (`contract && route available`);
/// - `allowAutoTool`: the automatic model tool (same as `resolve_turn_tool_policy`);
/// - `allowNativeDirect`: direct native Gemini generation on an image turn
///   (`contract && native Gemini route && no separate image API`).
/// Returns `None` only for an invalid explicit `apiStyle` (same as the turn plan).
fn image_admission(input: &TurnPolicyInput) -> Option<serde_json::Value> {
    let plan = resolve_turn_tool_policy(input)?;
    let contract_allowed = input.image_generation_allowed;
    let route_available = plan.image_route_available;
    let native_direct_available = route_available
        && !input.image_gen_api.enabled
        && plan.native_image_adapter.as_deref() == Some("GEMINI");
    let reason = if !contract_allowed {
        "contract_denied"
    } else if !route_available {
        "route_unavailable"
    } else {
        "ok"
    };
    Some(json!({
        "contractAllowed": contract_allowed,
        "routeAvailable": route_available,
        "nativeAdapter": plan.native_image_adapter,
        "allowExplicit": contract_allowed && route_available,
        "allowAutoTool": plan.image_tool_enabled,
        "allowNativeDirect": contract_allowed && native_direct_available,
        "reason": reason,
    }))
}

/// Run a tool-policy operation and return compact JSON.
pub fn plan(input_json: &str) -> Option<String> {
    let probe: serde_json::Value = serde_json::from_str(input_json).ok()?;
    if probe.get("op").and_then(|op| op.as_str()) == Some("imageAdmission") {
        let input: TurnPolicyInput = serde_json::from_str(input_json).ok()?;
        let value = image_admission(&input)?;
        return serde_json::to_string(&value).ok();
    }
    let request: ToolPolicyRequest = serde_json::from_str(input_json).ok()?;
    let value = match request.op.as_str() {
        "runtimeState" => runtime_state(&request)?,
        "liveToolHistoryTokens" => json!({ "tokens": live_history_tokens(&request) }),
        "toolTurnBudget" => tool_turn_budget(&request),
        _ => return None,
    };
    serde_json::to_string(&value).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn runtime(fields: serde_json::Value) -> serde_json::Value {
        let mut request = json!({"op": "runtimeState"});
        if let Some(object) = fields.as_object() {
            for (key, value) in object {
                request[key] = value.clone();
            }
        }
        let raw = plan(&request.to_string()).unwrap();
        serde_json::from_str(&raw).unwrap()
    }

    #[test]
    fn runtime_state_derives_independent_and_flash_channels_and_text_only_gates() {
        let normal = runtime(json!({
            "allowClientSession": true, "searchRoute": "INDEPENDENT",
            "webSwitchOn": true, "textOnly": false, "imageRouteAvailable": true
        }));
        assert_eq!(normal["webConfigured"], json!(true));
        assert_eq!(normal["clientSearchEnabled"], json!(true));
        assert_eq!(normal["webFetchEnabled"], json!(true));
        assert_eq!(normal["nativeSearchEnabled"], json!(false));
        assert_eq!(normal["automaticSearchEnabled"], json!(false));

        let text_only = runtime(json!({
            "allowClientSession": true, "searchRoute": "INDEPENDENT",
            "webSwitchOn": true, "textOnly": true, "imageRouteAvailable": true,
            "imageToolEnabled": true
        }));
        assert_eq!(text_only["webConfigured"], json!(true));
        assert_eq!(text_only["clientSearchEnabled"], json!(false));
        assert_eq!(text_only["webFetchEnabled"], json!(false));
        assert_eq!(text_only["imageConfigured"], json!(true));
        assert_eq!(text_only["imageExposed"], json!(false));
    }

    #[test]
    fn runtime_state_handles_flash_bridge_fetch_and_native_flash_read_without_session() {
        let bridge = runtime(json!({
            "allowClientSession": false, "searchRoute": "FLASH_BRIDGE",
            "officialFlash": true, "imageToolEnabled": true,
            "readablePageUrls": ["https://example.com/page"], "hasUrl": true,
            "webSwitchOn": true, "textOnly": false
        }));
        assert_eq!(bridge["clientSearchEnabled"], json!(true));
        assert_eq!(bridge["webFetchEnabled"], json!(true));
        assert_eq!(bridge["nativeFetchEnabled"], json!(false));
        assert_eq!(bridge["nativeSearchEnabled"], json!(false));

        let no_urls = runtime(json!({
            "allowClientSession": false, "searchRoute": "FLASH_BRIDGE",
            "officialFlash": true, "imageToolEnabled": true,
            "readablePageUrls": [], "webSwitchOn": true, "textOnly": false
        }));
        assert_eq!(no_urls["clientSearchEnabled"], json!(true));
        assert_eq!(no_urls["webFetchEnabled"], json!(false));

        let native = runtime(json!({
            "allowClientSession": false, "searchRoute": "FLASH_NATIVE",
            "officialFlash": true, "imageToolEnabled": false, "hasUrl": true,
            "webSwitchOn": true, "textOnly": false
        }));
        assert_eq!(native["clientSearchEnabled"], json!(false));
        assert_eq!(native["nativeSearchEnabled"], json!(true));
        assert_eq!(native["nativeFetchEnabled"], json!(true));
        assert_eq!(native["imageConfigured"], json!(false));
    }

    #[test]
    fn automatic_and_unavailable_routes_follow_switch_and_text_only() {
        let automatic = runtime(json!({
            "searchRoute": "AUTOMATIC", "automaticSearch": true,
            "webSwitchOn": false, "textOnly": false
        }));
        assert_eq!(automatic["webConfigured"], json!(true));
        assert_eq!(automatic["automaticSearchEnabled"], json!(true));
        assert_eq!(automatic["clientSearchEnabled"], json!(false));
        let automatic_text_only = runtime(json!({
            "searchRoute": "AUTOMATIC", "automaticSearch": true, "textOnly": true
        }));
        assert_eq!(automatic_text_only["automaticSearchEnabled"], json!(false));

        let unavailable = runtime(json!({"searchRoute": "UNAVAILABLE"}));
        assert_eq!(unavailable["webConfigured"], json!(false));
        assert!(plan(&json!({"op": "runtimeState", "searchRoute": "BOGUS"}).to_string()).is_none());
    }

    #[test]
    fn live_history_tokens_count_chat_messages_tool_fields_and_responses() {
        let empty = plan(
            &json!({"op": "liveToolHistoryTokens", "chat": [], "messages": [], "responses": []})
                .to_string(),
        )
        .unwrap();
        assert_eq!(
            serde_json::from_str::<serde_json::Value>(&empty).unwrap()["tokens"],
            json!(0)
        );

        let request = json!({
            "op": "liveToolHistoryTokens",
            "chat": [{
                "role": "assistant", "content": "工具结果",
                "toolCalls": ["{\"name\":\"web_search\"}"], "toolCallId": "call_1",
                "reasoning": "先查一下资料"
            }],
            "messages": [{"role": "user", "content": "evidence"}],
            "responses": ["{\"type\":\"function_call_output\"}"]
        });
        let raw = plan(&request.to_string()).unwrap();
        let tokens = serde_json::from_str::<serde_json::Value>(&raw).unwrap()["tokens"]
            .as_i64()
            .unwrap();
        let expected = estimate_tokens("assistant") as i64
            + 8
            + estimate_tokens("工具结果") as i64
            + estimate_tokens("{\"name\":\"web_search\"}") as i64
            + 4
            + estimate_tokens("call_1") as i64
            + 4
            + estimate_tokens("先查一下资料") as i64
            + estimate_tokens("user") as i64
            + 8
            + estimate_tokens("evidence") as i64
            + estimate_tokens("{\"type\":\"function_call_output\"}") as i64
            + 6;
        assert_eq!(tokens, expected);
        assert!(tokens > 0);
    }

    fn budget(fields: serde_json::Value) -> serde_json::Value {
        let mut request = json!({"op": "toolTurnBudget"});
        if let Some(object) = fields.as_object() {
            for (key, value) in object {
                request[key] = value.clone();
            }
        }
        serde_json::from_str(&plan(&request.to_string()).unwrap()).unwrap()
    }

    #[test]
    fn tool_turn_budget_allows_tools_until_the_safety_reserve_is_reached() {
        // Unknown window: preserve the historical behaviour (tools allowed).
        let unknown = budget(json!({"windowTokens": 0, "usedTokens": 900, "liveToolHistoryTokens": 50}));
        assert_eq!(unknown["knownWindow"], json!(false));
        assert_eq!(unknown["allowTools"], json!(true));
        assert_eq!(unknown["safetyTriggered"], json!(false));
        assert_eq!(unknown["resultCharBudget"], json!(12_000));
        assert_eq!(unknown["maxToolCallsThisRound"], json!(4));
        assert_eq!(unknown["turnResultCharBudget"], serde_json::Value::Null);
        assert_eq!(unknown["compactToolHistory"], json!(false));
        assert_eq!(unknown["keepRecentToolResults"], json!(2));
        assert_eq!(unknown["oldToolResultCharLimit"], json!(600));
        let negative = budget(json!({"windowTokens": -1}));
        assert_eq!(negative["allowTools"], json!(true));
        assert_eq!(negative["resultCharBudget"], json!(12_000));
        assert_eq!(negative["maxToolCallsThisRound"], json!(4));
        assert_eq!(negative["turnResultCharBudget"], serde_json::Value::Null);

        // 10% reserve: 100k window -> 10k reserve.
        let healthy = budget(json!({
            "windowTokens": 100_000, "usedTokens": 50_000, "liveToolHistoryTokens": 20_000
        }));
        assert_eq!(healthy["knownWindow"], json!(true));
        assert_eq!(healthy["reserveTokens"], json!(10_000));
        assert_eq!(healthy["usedTokens"], json!(70_000));
        assert_eq!(healthy["remainingTokens"], json!(30_000));
        assert_eq!(healthy["allowTools"], json!(true));
        assert_eq!(healthy["safetyTriggered"], json!(false));
        // Plenty of slack -> legacy 12k cap.
        assert_eq!(healthy["resultCharBudget"], json!(12_000));
        assert_eq!(healthy["maxToolCallsThisRound"], json!(4));
        assert_eq!(healthy["turnResultCharBudget"], json!(24_000));
        // Live 20k > remaining/2 (15k): compact older results; keep the newest 2
        // and trim older ones to 1200 chars (12k/4 clamped).
        assert_eq!(healthy["compactToolHistory"], json!(true));
        assert_eq!(healthy["keepRecentToolResults"], json!(2));
        assert_eq!(healthy["oldToolResultCharLimit"], json!(1_200));

        // Exactly at the reserve -> tools withheld.
        let boundary = budget(json!({
            "windowTokens": 100_000, "usedTokens": 85_000, "liveToolHistoryTokens": 5_000
        }));
        assert_eq!(boundary["remainingTokens"], json!(10_000));
        assert_eq!(boundary["allowTools"], json!(false));
        assert_eq!(boundary["safetyTriggered"], json!(true));
        // No slack above the reserve -> the 2k floor.
        assert_eq!(boundary["resultCharBudget"], json!(2_000));
        // Tools withheld -> no tool calls may be executed this round.
        assert_eq!(boundary["maxToolCallsThisRound"], json!(0));
        assert_eq!(boundary["turnResultCharBudget"], json!(4_000));
        // Live 5k == remaining/2 (5k, not greater): no compaction; 2k/4 -> 500 chars.
        assert_eq!(boundary["compactToolHistory"], json!(false));
        assert_eq!(boundary["oldToolResultCharLimit"], json!(500));

        // Just above it -> still allowed.
        let above = budget(json!({
            "windowTokens": 100_000, "usedTokens": 84_999, "liveToolHistoryTokens": 5_000
        }));
        assert_eq!(above["remainingTokens"], json!(10_001));
        assert_eq!(above["allowTools"], json!(true));
        assert_eq!(above["resultCharBudget"], json!(2_000));
        assert_eq!(above["maxToolCallsThisRound"], json!(1));
        assert_eq!(above["turnResultCharBudget"], json!(4_000));

        // Partial slack shrinks the per-result cap proportionally (2k tokens of
        // slack -> 6k chars) before it reaches the 12k ceiling.
        let mid = budget(json!({
            "windowTokens": 100_000, "usedTokens": 85_000, "liveToolHistoryTokens": 3_000
        }));
        assert_eq!(mid["remainingTokens"], json!(12_000));
        assert_eq!(mid["resultCharBudget"], json!(6_000));
        // 6k chars of slack -> at most 3 tool calls in the next round.
        assert_eq!(mid["maxToolCallsThisRound"], json!(3));
        assert_eq!(mid["turnResultCharBudget"], json!(12_000));
        assert_eq!(mid["compactToolHistory"], json!(false));
        assert_eq!(mid["oldToolResultCharLimit"], json!(1_200));

        // Over the window clamps remaining at 0 and never underflows.
        let over = budget(json!({
            "windowTokens": 100_000, "usedTokens": 120_000, "liveToolHistoryTokens": 5_000
        }));
        assert_eq!(over["remainingTokens"], json!(0));
        assert_eq!(over["allowTools"], json!(false));
        assert_eq!(over["resultCharBudget"], json!(2_000));
        assert_eq!(over["maxToolCallsThisRound"], json!(0));
        assert_eq!(over["turnResultCharBudget"], json!(4_000));
        // Even when tools are withheld, oversized live history still compacts so
        // the model can answer from the remaining evidence window.
        assert_eq!(over["compactToolHistory"], json!(true));
        assert_eq!(over["oldToolResultCharLimit"], json!(500));

        // Small windows use the 1024-token floor for the reserve.
        let small = budget(json!({
            "windowTokens": 8_000, "usedTokens": 6_000, "liveToolHistoryTokens": 1_000
        }));
        assert_eq!(small["reserveTokens"], json!(1_024));
        assert_eq!(small["remainingTokens"], json!(1_000));
        assert_eq!(small["allowTools"], json!(false));
        assert_eq!(small["resultCharBudget"], json!(2_000));
        assert_eq!(small["maxToolCallsThisRound"], json!(0));
        assert_eq!(small["turnResultCharBudget"], json!(4_000));
        assert_eq!(small["compactToolHistory"], json!(false));
        let small_ok = budget(json!({
            "windowTokens": 8_000, "usedTokens": 6_000, "liveToolHistoryTokens": 500
        }));
        assert_eq!(small_ok["remainingTokens"], json!(1_500));
        assert_eq!(small_ok["allowTools"], json!(true));
        assert_eq!(small_ok["maxToolCallsThisRound"], json!(1));
        assert_eq!(small_ok["turnResultCharBudget"], json!(4_000));
        assert_eq!(small_ok["compactToolHistory"], json!(false));
    }

    #[test]
    fn image_admission_gates_explicit_auto_and_native_direct_paths() {
        let admission = |question: &str, model_id: &str, allowed: bool, image_api: bool, native: bool| {
            let request = json!({
                "op": "imageAdmission",
                "providerId": "CUSTOM",
                "baseUrl": "https://gateway.example/v1",
                "modelId": model_id,
                "apiStyle": "ANTHROPIC",
                "imageGenApi": {
                    "enabled": image_api,
                    "modelId": if image_api { "image-model" } else { "" },
                    "nativeResponsesEnabled": native
                },
                "imageGenerationAllowed": allowed,
                "question": question
            });
            serde_json::from_str::<serde_json::Value>(&plan(&request.to_string()).unwrap()).unwrap()
        };

        // Gemini native route, contract allows: explicit mode + native direct image
        // turn are allowed; the turn is a direct image turn, so no client tool is
        // exposed for that question.
        let allowed = admission("帮我生成一张图片", "gemini-2.5-flash-image", true, false, true);
        assert_eq!(allowed["contractAllowed"], json!(true));
        assert_eq!(allowed["routeAvailable"], json!(true));
        assert_eq!(allowed["allowExplicit"], json!(true));
        assert_eq!(allowed["allowNativeDirect"], json!(true));
        assert_eq!(allowed["allowAutoTool"], json!(false));
        assert_eq!(allowed["reason"], json!("ok"));

        // Same route with the frozen contract denying image_generation: every path
        // is denied, including the native Gemini direct path (old G11 bypass).
        let denied = admission("帮我生成一张图片", "gemini-2.5-flash-image", false, false, true);
        assert_eq!(denied["contractAllowed"], json!(false));
        assert_eq!(denied["allowExplicit"], json!(false));
        assert_eq!(denied["allowNativeDirect"], json!(false));
        assert_eq!(denied["allowAutoTool"], json!(false));
        assert_eq!(denied["reason"], json!("contract_denied"));

        // Explicit dedicated image API: explicit mode allowed, native direct not
        // applicable, and the text-turn automatic tool is exposed when contract allows.
        let explicit = admission("你好", "gemini-2.5-flash-image", true, true, false);
        assert_eq!(explicit["allowExplicit"], json!(true));
        assert_eq!(explicit["allowNativeDirect"], json!(false));
        assert_eq!(explicit["allowAutoTool"], json!(true));

        // No image route at all: contract allows but admission is route_unavailable.
        let no_route = admission("你好", "deepseek-chat", true, false, false);
        assert_eq!(no_route["contractAllowed"], json!(true));
        assert_eq!(no_route["routeAvailable"], json!(false));
        assert_eq!(no_route["allowExplicit"], json!(false));
        assert_eq!(no_route["allowNativeDirect"], json!(false));
        assert_eq!(no_route["reason"], json!("route_unavailable"));
    }
}

#[cfg(test)]
#[path = "turn_policy_tests.rs"]
mod turn_policy_tests;
