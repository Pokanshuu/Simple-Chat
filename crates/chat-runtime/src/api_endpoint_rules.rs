//! Anthropic/Responses URL builders and model-discovery request planning (Round 216).

use crate::endpoint_rules::{
    models_url, official_chat_root, open_ai_versioned_base, parse_http_url,
};
use crate::settings_routing::is_official_deepseek_endpoint;
use serde_json::{json, Value};

pub fn claude_version_for(base_url: &str) -> Option<&'static str> {
    parse_http_url(base_url)
        .filter(|url| url.host_str() == Some("api.anthropic.com"))
        .map(|_| "2026-10-21")
}

pub fn anthropic_messages_url(base_url: &str) -> String {
    let base = base_url.trim().trim_end_matches('/');
    if base.is_empty() {
        return String::new();
    }
    if base.ends_with("/messages") {
        return base.to_string();
    }
    if base.ends_with("/anthropic/v1") {
        return format!("{base}/messages");
    }
    if base.ends_with("/anthropic") {
        return format!("{base}/v1/messages");
    }
    if is_official_deepseek_endpoint(base) {
        let root = official_chat_root(base).unwrap_or_else(|| base.to_string());
        let root = root.strip_suffix("/v1").unwrap_or(&root);
        return format!("{root}/anthropic/v1/messages");
    }
    if base.ends_with("/v1") {
        format!("{base}/messages")
    } else {
        format!("{base}/v1/messages")
    }
}

pub fn responses_url(base_url: &str) -> Option<String> {
    let base = official_chat_root(base_url).unwrap_or_else(|| open_ai_versioned_base(base_url));
    let mut url = parse_http_url(&base)?;
    let path = url.path().trim_end_matches('/');
    let root = path.strip_suffix("/responses").unwrap_or(path);
    let root = root.strip_suffix("/chat/completions").unwrap_or(root);
    url.set_path(&format!("{root}/responses"));
    Some(url.to_string())
}

/// Model-discovery URL and auth headers for official, native Anthropic and
/// generic OpenAI-compatible routes.
pub fn model_listing_plan(base_url: &str, api_key: &str, api_style: &str) -> Value {
    let official = is_official_deepseek_endpoint(base_url);
    let native_anthropic = api_style == "ANTHROPIC" && !official;
    let url = if native_anthropic {
        let messages = anthropic_messages_url(base_url);
        format!(
            "{}/models",
            messages.strip_suffix("/messages").unwrap_or(&messages)
        )
    } else if official {
        models_url(&official_chat_root(base_url).unwrap_or_else(|| base_url.to_string()))
    } else {
        models_url(base_url)
    };
    let mut headers = serde_json::Map::new();
    headers.insert("Accept".into(), json!("application/json"));
    if native_anthropic {
        headers.insert(
            "anthropic-version".into(),
            json!(claude_version_for(base_url).unwrap_or("2023-06-01")),
        );
        if !api_key.trim().is_empty() {
            headers.insert("x-api-key".into(), json!(api_key));
        }
    } else if !api_key.trim().is_empty() {
        headers.insert("Authorization".into(), json!(format!("Bearer {api_key}")));
    }
    json!({"url": url, "headers": headers})
}

#[cfg(test)]
#[path = "api_endpoint_rules_tests.rs"]
mod tests;
