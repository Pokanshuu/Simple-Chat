//! Anthropic sampling/thinking budget decisions (Round 198).
//!
//! Rust owns the numeric and compatibility rules for max_tokens, thinking
//! mode/budget, temperature, top_p and output_config. Kotlin still resolves
//! the model catalog (`claudeAdaptiveModel`) and constructs the request DTO.

use serde::Deserialize;
use serde_json::{json, Value};

const DEFAULT_MAX_TOKENS: i64 = 8_192;
const MIN_THINKING_BUDGET: i64 = 1_024;
const MAX_THINKING_BUDGET: i64 = 4_096;
const DEEPSEEK_PRO: &str = "deepseek-v4-pro";

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct SamplingRequest {
    model: String,
    thinking_enabled: bool,
    max_tokens: Option<i64>,
    output_limit: Option<i64>,
    deep_seek_extensions: bool,
    server_sampling: bool,
    reasoning_effort: Option<String>,
    temperature: Option<f64>,
    top_p: Option<f64>,
    adaptive_present: bool,
    adaptive_accepts_temperature: bool,
    adaptive_explicit_display: bool,
    adaptive_can_disable_thinking: bool,
}

fn adjustable_top_p(model: &str, thinking_enabled: bool) -> bool {
    if model == DEEPSEEK_PRO {
        !thinking_enabled
    } else {
        thinking_enabled
    }
}

fn max_tokens(request: &SamplingRequest) -> (Option<i64>, bool, i64) {
    let configured = request.max_tokens.filter(|value| *value > 0);
    let mut effective = if request.deep_seek_extensions {
        configured
    } else {
        configured.or(Some(DEFAULT_MAX_TOKENS))
    };
    if let Some(limit) = request.output_limit {
        effective = effective.map(|tokens| tokens.min(limit));
    }
    let claude_adaptive = !request.deep_seek_extensions && request.adaptive_present;
    let vanilla_thinking = !request.deep_seek_extensions
        && !claude_adaptive
        && request.thinking_enabled
        && request
            .output_limit
            .is_none_or(|limit| limit > MIN_THINKING_BUDGET);
    let mut budget = MAX_THINKING_BUDGET;
    if vanilla_thinking {
        budget = budget.min(
            request
                .output_limit
                .map(|limit| limit - 1)
                .unwrap_or(budget),
        );
        let reserve = budget + MIN_THINKING_BUDGET;
        let cap = request.output_limit.unwrap_or(i64::MAX);
        effective = Some(effective.unwrap_or(0).max(reserve.min(cap)));
    }
    (effective, vanilla_thinking, budget)
}

/// Compute the Anthropic sampling fields as compact JSON.
pub fn plan(input_json: &str) -> Option<String> {
    let request: SamplingRequest = serde_json::from_str(input_json).ok()?;
    let (effective_max_tokens, vanilla_thinking, thinking_budget) = max_tokens(&request);
    let claude_adaptive = !request.deep_seek_extensions && request.adaptive_present;
    let thinking = if request.deep_seek_extensions && request.thinking_enabled {
        json!({"type": "enabled"})
    } else if request.deep_seek_extensions {
        json!({"type": "disabled"})
    } else if claude_adaptive
        && (request.thinking_enabled || !request.adaptive_can_disable_thinking)
    {
        let mut value = json!({"type": "adaptive"});
        if request.adaptive_explicit_display {
            value["display"] = json!("summarized");
        }
        value
    } else if claude_adaptive {
        json!({"type": "disabled"})
    } else if vanilla_thinking {
        json!({"type": "enabled", "budget_tokens": thinking_budget})
    } else {
        Value::Null
    };
    let temperature = if request.server_sampling {
        None
    } else if request.deep_seek_extensions {
        if request.thinking_enabled {
            None
        } else {
            request.temperature
        }
    } else if claude_adaptive && (!request.adaptive_accepts_temperature || request.thinking_enabled)
    {
        None
    } else if !vanilla_thinking {
        request.temperature.or(Some(1.0))
    } else {
        None
    };
    let top_p = request.top_p.filter(|_| {
        request.deep_seek_extensions
            && !request.server_sampling
            && adjustable_top_p(&request.model, request.thinking_enabled)
    });
    let output_config =
        if request.thinking_enabled && (request.deep_seek_extensions || claude_adaptive) {
            request
                .reasoning_effort
                .as_ref()
                .map(|effort| json!({"effort": effort}))
        } else {
            None
        };
    serde_json::to_string(&json!({
        "maxTokens": effective_max_tokens,
        "thinking": thinking,
        "temperature": temperature,
        "topP": top_p,
        "outputConfig": output_config,
    }))
    .ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn plan_value(request: Value) -> Value {
        let raw = plan(&request.to_string()).unwrap();
        serde_json::from_str(&raw).unwrap()
    }

    fn base(deep_seek: bool) -> Value {
        json!({
            "op": "sampling", "model": "model", "deepSeekExtensions": deep_seek
        })
    }

    #[test]
    fn deepseek_extensions_enable_disable_thinking_and_ignore_temperature_when_thinking() {
        let mut off = base(true);
        off["model"] = json!(DEEPSEEK_PRO);
        off["thinkingEnabled"] = json!(false);
        off["temperature"] = json!(0.7);
        off["topP"] = json!(0.9);
        off["reasoningEffort"] = json!("high");
        off["maxTokens"] = json!(2048);
        let result = plan_value(off);
        assert_eq!(result["maxTokens"], json!(2048));
        assert_eq!(result["thinking"], json!({"type": "disabled"}));
        assert_eq!(result["temperature"], json!(0.7));
        assert_eq!(result["topP"], json!(0.9));
        assert!(result["outputConfig"].is_null());

        let mut on = base(true);
        on["thinkingEnabled"] = json!(true);
        on["temperature"] = json!(0.7);
        on["topP"] = json!(0.9);
        on["reasoningEffort"] = json!("high");
        let result = plan_value(on);
        assert_eq!(result["thinking"], json!({"type": "enabled"}));
        assert!(result["temperature"].is_null());
        assert_eq!(result["topP"], json!(0.9));
        assert_eq!(result["outputConfig"], json!({"effort": "high"}));
    }

    #[test]
    fn vanilla_anthropic_thinking_gets_budget_and_safe_max_tokens() {
        let mut request = base(false);
        request["thinkingEnabled"] = json!(true);
        request["maxTokens"] = json!(20_000);
        request["outputLimit"] = json!(16_000);
        request["temperature"] = json!(0.5);
        let result = plan_value(request);
        assert_eq!(
            result["thinking"],
            json!({"type": "enabled", "budget_tokens": 4096})
        );
        assert_eq!(result["maxTokens"], json!(16_000));
        assert!(result["temperature"].is_null());

        let mut tight = base(false);
        tight["thinkingEnabled"] = json!(true);
        tight["outputLimit"] = json!(1024);
        tight["maxTokens"] = json!(1000);
        let result = plan_value(tight);
        assert!(result["thinking"].is_null());
        assert_eq!(result["maxTokens"], json!(1000));
        assert_eq!(result["temperature"], json!(1.0));
    }

    #[test]
    fn vanilla_temperature_defaults_to_one_and_server_sampling_suppresses_it() {
        let mut request = base(false);
        request["thinkingEnabled"] = json!(false);
        let result = plan_value(request);
        assert_eq!(result["maxTokens"], json!(8192));
        assert_eq!(result["temperature"], json!(1.0));

        let mut served = base(false);
        served["serverSampling"] = json!(true);
        served["temperature"] = json!(0.2);
        served["topP"] = json!(0.8);
        let result = plan_value(served);
        assert!(result["temperature"].is_null());
        assert!(result["topP"].is_null());
    }

    #[test]
    fn adaptive_claude_uses_adaptive_display_and_temperature_rules() {
        let mut request = base(false);
        request["adaptivePresent"] = json!(true);
        request["adaptiveExplicitDisplay"] = json!(true);
        request["adaptiveCanDisableThinking"] = json!(true);
        request["adaptiveAcceptsTemperature"] = json!(true);
        request["thinkingEnabled"] = json!(true);
        request["temperature"] = json!(0.4);
        let result = plan_value(request);
        assert_eq!(
            result["thinking"],
            json!({"type": "adaptive", "display": "summarized"})
        );
        assert!(result["temperature"].is_null());

        let mut no_display = base(false);
        no_display["adaptivePresent"] = json!(true);
        no_display["adaptiveExplicitDisplay"] = json!(false);
        no_display["adaptiveCanDisableThinking"] = json!(false);
        no_display["adaptiveAcceptsTemperature"] = json!(false);
        no_display["thinkingEnabled"] = json!(false);
        no_display["temperature"] = json!(0.4);
        let result = plan_value(no_display);
        assert_eq!(result["thinking"], json!({"type": "adaptive"}));
        assert!(result["temperature"].is_null());

        let mut disabled = base(false);
        disabled["adaptivePresent"] = json!(true);
        disabled["adaptiveCanDisableThinking"] = json!(true);
        disabled["adaptiveAcceptsTemperature"] = json!(true);
        disabled["thinkingEnabled"] = json!(false);
        disabled["temperature"] = json!(0.4);
        let result = plan_value(disabled);
        assert_eq!(result["thinking"], json!({"type": "disabled"}));
        assert_eq!(result["temperature"], json!(0.4));
    }

    #[test]
    fn output_effort_and_top_p_follow_extension_model_and_thinking_rules() {
        let mut pro = base(true);
        pro["model"] = json!(DEEPSEEK_PRO);
        pro["thinkingEnabled"] = json!(true);
        pro["topP"] = json!(0.9);
        pro["reasoningEffort"] = json!("low");
        let result = plan_value(pro);
        assert!(result["topP"].is_null());
        assert_eq!(result["outputConfig"], json!({"effort": "low"}));

        let mut other = base(true);
        other["model"] = json!("deepseek-flash");
        other["thinkingEnabled"] = json!(true);
        other["topP"] = json!(0.9);
        let result = plan_value(other);
        assert_eq!(result["topP"], json!(0.9));
        assert!(result["outputConfig"].is_null());

        let mut vanilla_effort = base(false);
        vanilla_effort["thinkingEnabled"] = json!(true);
        vanilla_effort["reasoningEffort"] = json!("high");
        let result = plan_value(vanilla_effort);
        assert!(result["outputConfig"].is_null());
        assert!(plan("not json").is_none());
    }
}
