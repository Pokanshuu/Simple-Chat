//! Chat endpoint routing rules moved out of `Provider.kt` (Round 176).
//!
//! The Kotlin helpers `ApiStyle.resolve`, `isOfficialDeepSeekEndpoint`,
//! `isOfficialOpenAiEndpoint` and `effectiveModelId` used OkHttp's URL parser.
//! Their rules live here now; Kotlin keeps only thin JNI wrappers so every
//! caller (ChatViewModel, SettingsStore, request builders, settings UI) shares
//! one owner for protocol/endpoint/model-alias decisions.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ApiStyle {
    Openai,
    OpenaiResponses,
    #[default]
    Anthropic,
}

impl ApiStyle {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Openai => "OPENAI",
            Self::OpenaiResponses => "OPENAI_RESPONSES",
            Self::Anthropic => "ANTHROPIC",
        }
    }

    pub fn from_id(id: &str) -> Option<Self> {
        match id {
            "OPENAI" => Some(Self::Openai),
            "OPENAI_RESPONSES" => Some(Self::OpenaiResponses),
            "ANTHROPIC" => Some(Self::Anthropic),
            _ => None,
        }
    }

    /// Resolve the actual protocol. Explicit values win; `AUTO` and unknown
    /// ids fall back to the endpoint path/host rules used by the old Kotlin.
    pub fn resolve(provider_kind: &str, configured_id: &str, base_url: &str) -> Self {
        if let Some(explicit) = Self::from_id(configured_id) {
            return explicit;
        }
        let endpoint = parse_url(base_url);
        let path = endpoint
            .as_ref()
            .map(|url| url.path.trim_end_matches('/'))
            .unwrap_or("");
        let official = is_official_deepseek_endpoint(base_url);
        if path.ends_with("/responses") {
            Self::OpenaiResponses
        } else if path.ends_with("/chat/completions") {
            Self::Openai
        } else if path.ends_with("/messages")
            || endpoint
                .as_ref()
                .is_some_and(|url| url.host == "api.anthropic.com")
            || (official && path.starts_with("/anthropic"))
        {
            Self::Anthropic
        } else if provider_kind == "DEEPSEEK" && official {
            Self::Anthropic
        } else {
            Self::Openai
        }
    }
}

struct ParsedUrl {
    scheme: String,
    host: String,
    port: Option<u16>,
    path: String,
}

fn split_host_port(authority: &str) -> Option<(&str, Option<&str>)> {
    if let Some(stripped) = authority.strip_prefix('[') {
        let close = stripped.find(']')?;
        let host = &stripped[..close];
        let rest = &stripped[close + 1..];
        if rest.is_empty() {
            Some((host, None))
        } else {
            Some((host, Some(rest.strip_prefix(':')?)))
        }
    } else if let Some((host, port)) = authority.rsplit_once(':') {
        if host.contains(':') {
            None
        } else {
            Some((host, Some(port)))
        }
    } else {
        Some((authority, None))
    }
}

/// Minimal http/https URL parse matching the subset of OkHttp behavior the
/// routing rules depend on: trimmed input, scheme/host case-insensitivity,
/// default ports, userinfo, encoded-path before query/fragment.
fn parse_url(raw: &str) -> Option<ParsedUrl> {
    let trimmed = raw.trim();
    let (scheme, rest) = trimmed.split_once("://")?;
    let scheme = scheme.to_ascii_lowercase();
    if scheme != "http" && scheme != "https" {
        return None;
    }
    let authority_end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let authority = &rest[..authority_end];
    if authority.is_empty() {
        return None;
    }
    let host_port = authority
        .rsplit_once('@')
        .map(|(_, host)| host)
        .unwrap_or(authority);
    let (host_raw, port_raw) = split_host_port(host_port)?;
    if host_raw.is_empty()
        || host_raw
            .chars()
            .any(|c| c.is_whitespace() || c.is_control() || c == '\\')
    {
        return None;
    }
    let port = match port_raw {
        Some(raw_port) => {
            if raw_port.is_empty() {
                return None;
            }
            Some(raw_port.parse::<u16>().ok()?)
        }
        None => None,
    };
    let tail = &rest[authority_end..];
    let path_end = tail.find(['?', '#']).unwrap_or(tail.len());
    let path = if path_end == 0 {
        "/".to_string()
    } else {
        tail[..path_end].to_string()
    };
    Some(ParsedUrl {
        scheme,
        host: host_raw.to_ascii_lowercase(),
        port,
        path,
    })
}

pub fn is_official_deepseek_endpoint(base_url: &str) -> bool {
    parse_url(base_url).is_some_and(|url| {
        url.scheme == "https" && url.host == "api.deepseek.com" && url.port.unwrap_or(443) == 443
    })
}

pub fn is_official_openai_endpoint(base_url: &str) -> bool {
    parse_url(base_url).is_some_and(|url| url.scheme == "https" && url.host == "api.openai.com")
}

/// Old onboarding versions saved a gateway id in official profiles.
pub fn effective_model_id(base_url: &str, model_id: &str) -> String {
    if matches!(model_id, "deepseek-v4-flash" | "deepseek-v4.1-flash")
        && is_official_deepseek_endpoint(base_url)
    {
        "deepseek-flash".to_string()
    } else {
        model_id.to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn official_endpoint_checks_scheme_port_host_and_lookalikes() {
        assert!(is_official_deepseek_endpoint("https://api.deepseek.com"));
        assert!(is_official_deepseek_endpoint(
            "  https://API.DEEPSEEK.COM:443/v1  "
        ));
        assert!(is_official_deepseek_endpoint(
            "https://api.deepseek.com?x=1"
        ));
        assert!(!is_official_deepseek_endpoint("http://api.deepseek.com"));
        assert!(!is_official_deepseek_endpoint(
            "https://api.deepseek.com:8443"
        ));
        assert!(!is_official_deepseek_endpoint(
            "https://gw.example/api.deepseek.com"
        ));
        assert!(!is_official_deepseek_endpoint(
            "https://api.deepseek.com.evil.test"
        ));
        assert!(!is_official_deepseek_endpoint("api.deepseek.com"));
        assert!(!is_official_deepseek_endpoint("not a URL"));

        assert!(is_official_openai_endpoint("https://api.openai.com/v1"));
        assert!(is_official_openai_endpoint("HTTPS://API.OPENAI.COM"));
        assert!(!is_official_openai_endpoint("http://api.openai.com"));
        assert!(!is_official_openai_endpoint(
            "https://api.openai.com.evil.test"
        ));
    }

    #[test]
    fn effective_model_alias_only_rewrites_old_ids_on_official_host() {
        let official = "https://api.deepseek.com/v1/chat/completions";
        assert_eq!(
            effective_model_id(official, "deepseek-v4-flash"),
            "deepseek-flash"
        );
        assert_eq!(
            effective_model_id(official, "deepseek-v4.1-flash"),
            "deepseek-flash"
        );
        assert_eq!(
            effective_model_id(official, "deepseek-v4-pro"),
            "deepseek-v4-pro"
        );
        assert_eq!(
            effective_model_id("https://gw.example/v1", "deepseek-v4-flash"),
            "deepseek-v4-flash"
        );
    }

    #[test]
    fn explicit_style_wins_over_endpoint_and_unknown_falls_back() {
        for (id, expected) in [
            ("OPENAI", ApiStyle::Openai),
            ("OPENAI_RESPONSES", ApiStyle::OpenaiResponses),
            ("ANTHROPIC", ApiStyle::Anthropic),
        ] {
            assert_eq!(
                ApiStyle::resolve(
                    "DEEPSEEK",
                    id,
                    "https://api.deepseek.com/v1/chat/completions"
                ),
                expected
            );
        }
        assert_eq!(
            ApiStyle::resolve("DEEPSEEK", "BOGUS", "https://api.deepseek.com"),
            ApiStyle::Anthropic
        );
    }

    #[test]
    fn auto_style_follows_paths_and_official_hosts() {
        let official = "https://api.deepseek.com";
        assert_eq!(
            ApiStyle::resolve("DEEPSEEK", "AUTO", official),
            ApiStyle::Anthropic
        );
        assert_eq!(
            ApiStyle::resolve(
                "DEEPSEEK",
                "AUTO",
                "https://api.deepseek.com/anthropic/v1/messages"
            ),
            ApiStyle::Anthropic
        );
        assert_eq!(
            ApiStyle::resolve(
                "DEEPSEEK",
                "",
                "https://api.deepseek.com/v1/chat/completions"
            ),
            ApiStyle::Openai
        );
        assert_eq!(
            ApiStyle::resolve("CUSTOM", "AUTO", "https://gateway.example/v1/responses/"),
            ApiStyle::OpenaiResponses
        );
        assert_eq!(
            ApiStyle::resolve(
                "CUSTOM",
                "AUTO",
                "https://gateway.example/v1/chat/completions"
            ),
            ApiStyle::Openai
        );
        assert_eq!(
            ApiStyle::resolve("CUSTOM", "AUTO", "https://gateway.example/v1"),
            ApiStyle::Openai
        );
        assert_eq!(
            ApiStyle::resolve("CUSTOM", "AUTO", "https://api.anthropic.com"),
            ApiStyle::Anthropic
        );
        assert_eq!(
            ApiStyle::resolve("CUSTOM", "AUTO", "https://gateway.example/responses?x=1"),
            ApiStyle::OpenaiResponses
        );
        assert_eq!(
            ApiStyle::resolve("DEEPSEEK", "AUTO", "https://gw.example/api.deepseek.com"),
            ApiStyle::Openai
        );
        assert_eq!(
            ApiStyle::resolve("DEEPSEEK", "AUTO", "not a url"),
            ApiStyle::Openai
        );
    }
}
