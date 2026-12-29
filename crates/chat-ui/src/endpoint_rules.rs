//! General endpoint URL assembly and validation rules (Round 210).
//!
//! Rust owns official DeepSeek root normalization, OpenAI v1 base selection,
//! chat/models URL joins, Anthropic prompt-cache host gating and the portable
//! Service API endpoint/path validation. Kotlin keeps only JNI wrappers.

use crate::settings_routing::is_official_deepseek_endpoint;
use url::Url;

pub(crate) fn parse_http_url(raw: &str) -> Option<Url> {
    let url = Url::parse(raw.trim()).ok()?;
    matches!(url.scheme(), "http" | "https").then_some(url)
}

/// Strip known API routes on the official DeepSeek host; preserve /beta and gateway prefixes.
pub fn official_chat_root(base_url: &str) -> Option<String> {
    if !is_official_deepseek_endpoint(base_url) {
        return None;
    }
    let url = parse_http_url(base_url)?;
    if url.query().is_some() || url.fragment().is_some() {
        return None;
    }
    let path = url.path().trim_end_matches('/');
    let root = match path {
        "/anthropic"
        | "/anthropic/v1"
        | "/anthropic/v1/messages"
        | "/responses"
        | "/models"
        | "/chat/completions" => "",
        "/v1/chat/completions" | "/v1/responses" | "/v1/models" => "/v1",
        other => other,
    };
    Some(format!("https://api.deepseek.com{root}"))
}

pub fn open_ai_versioned_base(base_url: &str) -> String {
    let base = base_url.trim().trim_end_matches('/');
    match parse_http_url(base) {
        Some(url) if url.host_str() == Some("api.openai.com") && url.path() == "/" => {
            format!("{base}/v1")
        }
        _ => base.to_string(),
    }
}

pub fn chat_completions_url(base_url: &str) -> String {
    let base = official_chat_root(base_url).unwrap_or_else(|| open_ai_versioned_base(base_url));
    if base.ends_with("/chat/completions") {
        base
    } else {
        format!("{base}/chat/completions")
    }
}

pub fn models_url(base_url: &str) -> String {
    let base = open_ai_versioned_base(base_url);
    if base.ends_with("/models") {
        return base;
    }
    let root = base.strip_suffix("/chat/completions").unwrap_or(&base);
    let root = root.strip_suffix("/responses").unwrap_or(root);
    format!("{root}/models")
}

pub fn supports_anthropic_prompt_caching(base_url: &str) -> bool {
    parse_http_url(base_url)
        .is_some_and(|url| url.scheme() == "https" && url.host_str() == Some("api.anthropic.com"))
}

/// Join a Service API endpoint from the chat base or configured base, validating
/// URL shape and rejecting traversal, encoded paths and query/fragment smuggling.
pub fn service_api_endpoint(
    chat_base_url: &str,
    configured_base_url: &str,
    path: &str,
) -> Option<String> {
    let configured = if configured_base_url.trim().is_empty() {
        chat_base_url
    } else {
        configured_base_url
    };
    // `official_chat_root` canonicalizes the official host and drops userinfo, so
    // reject credentials on the raw base before that normalization can hide them.
    if parse_http_url(configured)
        .is_some_and(|url| !url.username().is_empty() || url.password().is_some())
    {
        return None;
    }
    let base = official_chat_root(configured).unwrap_or_else(|| configured.to_string());
    let base = base.trim().trim_end_matches('/');
    let base = base.strip_suffix("/anthropic/v1").unwrap_or(base);
    let base = base.strip_suffix("/anthropic").unwrap_or(base);
    let url = parse_http_url(base)?;
    if !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return None;
    }
    if !path.starts_with('/')
        || path.starts_with("//")
        || path.contains('?')
        || path.contains('#')
        || path.split('/').any(|segment| {
            segment == ".." || segment == "." || segment.contains('%') || segment.contains('\\')
        })
    {
        return None;
    }
    let root = if base.ends_with("/v1") && path.starts_with("/v1/") {
        &base[..base.len() - 3]
    } else {
        base
    };
    Some(format!("{root}{path}"))
}

#[cfg(test)]
#[path = "endpoint_rules_tests.rs"]
mod tests;
