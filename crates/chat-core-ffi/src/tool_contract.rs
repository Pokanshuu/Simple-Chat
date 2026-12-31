//! UniFFI surface for the shared G8/G12 tool-contract plan.
//!
//! The rules live in `chat_runtime::tool_contract`; the Kotlin/Swift hosts only
//! collect inputs, decode the JSON decision plan and map its enums to local types.

use chat_runtime::tool_contract;

/// Derive memory admission/UI state, injection plan and contract-repair state.
/// `None` only for malformed JSON, non-object roots, wrong field types or an
/// unknown enum value.
#[uniffi::export]
pub fn tool_contract_plan(request_json: String) -> Option<String> {
    tool_contract::plan(&request_json)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tool_contract_plan_returns_shared_plan_and_rejects_malformed_requests() {
        let raw = tool_contract_plan(
            r#"{"contract":"ALLOWED","globalEnabled":true,"conversationEnabled":true,"hasPrefetched":true}"#
                .to_string(),
        )
        .expect("plan");
        let value: serde_json::Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(value["memoryContract"], "ALLOWED");
        assert_eq!(value["memoryAllowed"], true);
        assert_eq!(value["memoryUi"]["checked"], true);
        assert_eq!(value["memoryUi"]["toggleEnabled"], true);
        assert_eq!(value["injectionPlan"], "USE_PREFETCHED");
        assert!(tool_contract_plan("not json".to_string()).is_none());
        assert!(tool_contract_plan("[]".to_string()).is_none());
        assert!(tool_contract_plan(r#"{"contract":"NOPE"}"#.to_string()).is_none());
    }
}
