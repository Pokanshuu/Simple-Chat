//! Image model normalization, native adapter selection and image API URL rules
//! (Round 211).

use regex::Regex;
use std::sync::OnceLock;
use url::Url;

const GEMINI_INTERACTIONS: [&str; 4] = [
    "gemini-nano-banana-2.1",
    "gemini-3-pro-image",
    "gemini-3.1-flash-image",
    "gemini-3.1-flash-lite-image",
];
const GEMINI_IMAGE_EXTRA: &str = "gemini-2.5-flash-image";

fn preview_suffix() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        Regex::new(r"-preview(?:-\d{2}-\d{2,4})?$").expect("valid Gemini preview suffix regex")
    })
}

pub fn normalized_gemini_model(id: &str) -> String {
    let lower = id.to_lowercase();
    let stripped = lower.strip_prefix("google/").unwrap_or(&lower);
    let stripped = stripped.strip_prefix("models/").unwrap_or(stripped);
    preview_suffix().replace_all(stripped, "").into_owned()
}

pub fn uses_gemini_interactions(model: &str) -> bool {
    let normalized = normalized_gemini_model(model);
    GEMINI_INTERACTIONS.contains(&normalized.as_str())
}

fn is_gemini_image_model(normalized: &str) -> bool {
    GEMINI_INTERACTIONS.contains(&normalized) || normalized == GEMINI_IMAGE_EXTRA
}

/// Native route for a configured model: Gemini image models win; otherwise only
/// an explicitly Responses-style route can use native image generation.
pub fn native_image_adapter(
    native_responses_enabled: bool,
    image_generation_enabled: bool,
    model: &str,
    resolved_api_style: &str,
) -> Option<String> {
    if !native_responses_enabled || image_generation_enabled || model.trim().is_empty() {
        return None;
    }
    let normalized = normalized_gemini_model(model);
    if is_gemini_image_model(&normalized) {
        return Some("GEMINI".to_string());
    }
    if resolved_api_style != "OPENAI_RESPONSES" {
        return None;
    }
    Some("RESPONSES".to_string())
}

pub fn preview_aspect_ratio(adapter: &str, size: &str, aspect_ratio: &str) -> Option<f32> {
    let dimensions: Vec<&str> = match adapter {
        "GEMINI" => aspect_ratio.split(':').collect(),
        "OPENAI_IMAGES" | "DASHSCOPE" | "RESPONSES" => size.split('x').collect(),
        _ => return None,
    };
    let width = dimensions.first()?.parse::<f32>().ok()?;
    let height = dimensions.get(1)?.parse::<f32>().ok()?;
    let ratio = width / height;
    (ratio.is_finite() && ratio > 0.0).then_some(ratio)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConnectionError {
    InvalidUrl,
    CredentialsOrQuery,
    KeyHostMismatch,
}

impl ConnectionError {
    pub fn code(self) -> &'static str {
        match self {
            Self::InvalidUrl => "invalid",
            Self::CredentialsOrQuery => "credentials",
            Self::KeyHostMismatch => "keyHost",
        }
    }
}

fn parse_http_url(raw: &str) -> Option<Url> {
    let url = Url::parse(raw.trim()).ok()?;
    matches!(url.scheme(), "http" | "https").then_some(url)
}

/// Validate and canonicalize the image API connection URL. A blank configured
/// base falls back to the chat base; reuse requires the same scheme/host/port.
pub fn connection_base(
    chat_base_url: &str,
    configured_base_url: &str,
    reuse_chat_key: bool,
) -> Result<String, ConnectionError> {
    let target_raw = if configured_base_url.trim().is_empty() {
        chat_base_url
    } else {
        configured_base_url
    };
    let target = parse_http_url(target_raw).ok_or(ConnectionError::InvalidUrl)?;
    if !target.username().is_empty()
        || target
            .password()
            .is_some_and(|password| !password.is_empty())
        || target.query().is_some()
        || target.fragment().is_some()
    {
        return Err(ConnectionError::CredentialsOrQuery);
    }
    if reuse_chat_key {
        let chat = parse_http_url(chat_base_url).ok_or(ConnectionError::KeyHostMismatch)?;
        if target.scheme() != chat.scheme()
            || target.host_str() != chat.host_str()
            || target.port_or_known_default() != chat.port_or_known_default()
        {
            return Err(ConnectionError::KeyHostMismatch);
        }
    }
    Ok(target.to_string())
}

#[cfg(test)]
#[path = "image_route_tests.rs"]
mod tests;
