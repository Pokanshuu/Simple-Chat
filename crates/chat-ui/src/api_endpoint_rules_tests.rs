use super::*;
use serde_json::Value;

fn listing(base: &str, key: &str, style: &str) -> Value {
    model_listing_plan(base, key, style)
}

#[test]
fn claude_version_only_comes_from_the_native_anthropic_host() {
    assert_eq!(
        claude_version_for("https://api.anthropic.com"),
        Some("2026-10-21")
    );
    assert_eq!(
        claude_version_for("https://api.anthropic.com/v1/messages"),
        Some("2026-10-21")
    );
    assert_eq!(
        claude_version_for("http://api.anthropic.com"),
        Some("2026-10-21")
    );
    assert_eq!(claude_version_for("https://api.deepseek.com"), None);
    assert_eq!(claude_version_for("https://gw.example/v1"), None);
    assert_eq!(claude_version_for("not a url"), None);
}

#[test]
fn anthropic_messages_url_matches_official_and_gateway_contracts() {
    let cases = [
        (
            "https://api.deepseek.com",
            "https://api.deepseek.com/anthropic/v1/messages",
        ),
        (
            "https://api.deepseek.com/anthropic",
            "https://api.deepseek.com/anthropic/v1/messages",
        ),
        (
            "https://api.deepseek.com/anthropic/v1",
            "https://api.deepseek.com/anthropic/v1/messages",
        ),
        (
            "https://api.deepseek.com/",
            "https://api.deepseek.com/anthropic/v1/messages",
        ),
        (
            "https://gw.example.com",
            "https://gw.example.com/v1/messages",
        ),
        (
            "https://gw.example.com/v1",
            "https://gw.example.com/v1/messages",
        ),
        (
            "https://gw.example.com/anthropic",
            "https://gw.example.com/anthropic/v1/messages",
        ),
        (
            "https://gw.example.com/v1/messages",
            "https://gw.example.com/v1/messages",
        ),
        (
            "https://api.deepseek.com/v1/chat/completions",
            "https://api.deepseek.com/anthropic/v1/messages",
        ),
        ("", ""),
    ];
    for (base, expected) in cases {
        assert_eq!(anthropic_messages_url(base), expected, "{base}");
    }
}

#[test]
fn responses_url_joins_roots_and_preserves_query() {
    assert_eq!(
        responses_url("https://api.openai.com").as_deref(),
        Some("https://api.openai.com/v1/responses")
    );
    let root = "https://fixture.invalid/gateway/v1";
    assert_eq!(
        responses_url(&format!("{root}/responses/")).as_deref(),
        Some("https://fixture.invalid/gateway/v1/responses")
    );
    assert_eq!(
        responses_url(&format!("{root}/chat/completions")).as_deref(),
        Some("https://fixture.invalid/gateway/v1/responses")
    );
    assert_eq!(
        responses_url("https://api.deepseek.com/anthropic/v1/messages").as_deref(),
        Some("https://api.deepseek.com/responses")
    );
    assert_eq!(
        responses_url("https://gw.example/v1/responses?x=1").as_deref(),
        Some("https://gw.example/v1/responses?x=1")
    );
    assert_eq!(responses_url("not a url"), None);
}

#[test]
fn model_listing_plan_selects_urls_and_auth_headers() {
    let open_ai = listing(
        "https://gw.example/route/v1/chat/completions",
        "test-key",
        "OPENAI",
    );
    assert_eq!(open_ai["url"], "https://gw.example/route/v1/models");
    assert_eq!(open_ai["headers"]["Authorization"], "Bearer test-key");
    assert_eq!(open_ai["headers"]["Accept"], "application/json");
    assert!(open_ai["headers"].get("x-api-key").is_none());

    let anthropic = listing(
        "https://gw.example/route/v1/messages",
        "test-key",
        "ANTHROPIC",
    );
    assert_eq!(anthropic["url"], "https://gw.example/route/v1/models");
    assert_eq!(anthropic["headers"]["x-api-key"], "test-key");
    assert_eq!(anthropic["headers"]["anthropic-version"], "2023-06-01");
    assert!(anthropic["headers"].get("Authorization").is_none());

    let official = listing(
        "https://api.deepseek.com/anthropic/v1",
        "test-key",
        "ANTHROPIC",
    );
    assert_eq!(official["url"], "https://api.deepseek.com/models");
    assert_eq!(official["headers"]["Authorization"], "Bearer test-key");
    assert!(official["headers"].get("x-api-key").is_none());

    let native = listing("https://api.anthropic.com", "k", "ANTHROPIC");
    assert_eq!(native["url"], "https://api.anthropic.com/v1/models");
    assert_eq!(native["headers"]["anthropic-version"], "2026-10-21");
    assert_eq!(native["headers"]["x-api-key"], "k");

    let no_key = listing("https://gw.example/v1", "", "OPENAI");
    assert_eq!(no_key["url"], "https://gw.example/v1/models");
    assert!(no_key["headers"].get("Authorization").is_none());

    let official_openai = listing("https://api.openai.com/", "k", "OPENAI");
    assert_eq!(official_openai["url"], "https://api.openai.com/v1/models");
}
