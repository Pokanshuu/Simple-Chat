//! P1-1 turn tool/request policy + public-page URL UniFFI surface.
//!
//! The rules live in `chat_runtime::tool_policy`; this module only widens the
//! JSON request / typed plan into UniFFI records. `TurnToolPolicy` in Kotlin
//! keeps its public fields and call sites, mapping this record 1:1 (plus the
//! mechanical `resolvedRoute = route.copy(baseUrl, modelId)`).

use chat_runtime::tool_policy::{self, TurnPolicyPlan};
use chat_runtime::continue_policy;

/// Every rule-derived field of `TurnToolPolicy`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TurnToolPolicyPlan {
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
    /// At most six canonical public pages, first-occurrence order, deduped.
    pub readable_page_urls: Vec<String>,
    pub allow_client_session: bool,
}

impl From<TurnPolicyPlan> for TurnToolPolicyPlan {
    fn from(value: TurnPolicyPlan) -> Self {
        Self {
            api_style: value.api_style,
            base_url: value.base_url,
            wire_model_id: value.wire_model_id,
            image_intent: value.image_intent,
            native_image_adapter: value.native_image_adapter,
            image_route_available: value.image_route_available,
            native_gemini_turn: value.native_gemini_turn,
            automatic_search: value.automatic_search,
            image_tool_enabled: value.image_tool_enabled,
            search_route: value.search_route,
            official_deepseek: value.official_deepseek,
            official_flash: value.official_flash,
            flash_extensions: value.flash_extensions,
            has_url: value.has_url,
            readable_page_urls: value.readable_page_urls,
            allow_client_session: value.allow_client_session,
        }
    }
}

/// Compose one turn's shared tool/request policy from the host's route
/// snapshot, explicit protocol, question and intent flags. `None` only for a
/// malformed request or an unknown `apiStyle`.
#[uniffi::export]
pub fn turn_tool_policy_plan(request_json: String) -> Option<TurnToolPolicyPlan> {
    tool_policy::turn_tool_policy_plan(&request_json).map(Into::into)
}

/// Canonicalize one public page URL (`SearchAugmentation.publicPage`).
///
/// Exported as `publicUrl` so the Kotlin production source no longer mentions
/// the retired `publicPage` helper (the ownership double-implementation probe
/// keeps the old symbol out of `app/src/main`).
#[uniffi::export]
pub fn public_url(raw: String) -> Option<String> {
    tool_policy::public_page(&raw)
}

/// First six public URLs in free text for `SearchAugmentation.registerLinks`
/// (`explicitWebLink` + trailing `.,。，` trim), deduped in first-seen order.
#[uniffi::export]
pub fn web_candidate_urls(text: String) -> Vec<String> {
    tool_policy::web_candidate_urls(&text)
}

/// P2-4: whether the last reply on the active path can be continued. Inputs are
/// the host's wire enum names (`role`, `status`) and serialized reply-block
/// kinds (e.g. `text`, `thinking`, `tool_use`, `search_result`).
#[uniffi::export]
pub fn continue_policy_can_continue(
    is_last_on_path: bool,
    role: String,
    streaming: bool,
    timeline_kinds: Vec<String>,
    status: String,
    stop_reason: Option<String>,
) -> bool {
    continue_policy::can_continue_reply(
        is_last_on_path,
        &role,
        streaming,
        &timeline_kinds,
        &status,
        stop_reason.as_deref(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn turn_policy_plan_contract_and_url_helpers() {
        let request = r#"{
            "providerId": "DEEPSEEK",
            "baseUrl": "",
            "modelId": "deepseek-v4.1-flash",
            "apiStyle": "ANTHROPIC",
            "apiStyleId": "AUTO",
            "question": "看 https://Example.COM/a). 和 https://localhost/x",
            "imageGenerationAllowed": true
        }"#;
        let plan = turn_tool_policy_plan(request.to_string()).expect("plan");
        assert_eq!(plan.api_style, "ANTHROPIC");
        assert_eq!(plan.base_url, "https://api.deepseek.com");
        assert_eq!(plan.wire_model_id, "deepseek-flash");
        assert_eq!(plan.image_intent, "NONE");
        assert_eq!(plan.native_image_adapter, None);
        assert!(!plan.image_route_available);
        assert!(!plan.native_gemini_turn);
        assert!(!plan.automatic_search);
        assert!(!plan.image_tool_enabled);
        assert_eq!(plan.search_route, "FLASH_NATIVE");
        assert!(plan.official_deepseek);
        assert!(plan.official_flash);
        assert!(plan.flash_extensions);
        assert!(plan.has_url);
        assert_eq!(plan.readable_page_urls, vec!["https://example.com/a"]);
        assert!(plan.allow_client_session);

        assert_eq!(
            public_url("https://example.com/x#frag".to_string()).as_deref(),
            Some("https://example.com/x")
        );
        assert_eq!(public_url("ftp://example.com".to_string()), None);
        assert_eq!(public_url("https://user@example.com".to_string()), None);
        assert_eq!(public_url("https://a.onion/x".to_string()), None);
        assert_eq!(
            web_candidate_urls("https://a.example.com/x） https://b.example.com/y\" https://c.example.com/z)".to_string()),
            vec![
                "https://a.example.com/x",
                "https://b.example.com/y",
                "https://c.example.com/z",
            ]
        );

        assert!(turn_tool_policy_plan("not json".to_string()).is_none());
        assert!(turn_tool_policy_plan(r#"{"apiStyle":"BOGUS"}"#.to_string()).is_none());
    }
}
