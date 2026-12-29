use super::*;

#[test]
fn official_chat_root_strips_known_routes_and_preserves_gateway_paths() {
    assert_eq!(
        official_chat_root("https://api.deepseek.com").as_deref(),
        Some("https://api.deepseek.com")
    );
    assert_eq!(
        official_chat_root("https://api.deepseek.com/anthropic/v1/messages").as_deref(),
        Some("https://api.deepseek.com")
    );
    assert_eq!(
        official_chat_root("https://api.deepseek.com/v1/chat/completions").as_deref(),
        Some("https://api.deepseek.com/v1")
    );
    assert_eq!(
        official_chat_root("  https://api.deepseek.com/beta/  ").as_deref(),
        Some("https://api.deepseek.com/beta")
    );
    assert_eq!(
        official_chat_root("https://api.deepseek.com/v1?key=1"),
        None
    );
    assert_eq!(official_chat_root("https://api.deepseek.com/v1#frag"), None);
    assert_eq!(official_chat_root("https://gw.example/anthropic"), None);
    assert_eq!(official_chat_root("http://api.deepseek.com"), None);
}

#[test]
fn chat_and_models_urls_match_existing_join_contracts() {
    assert_eq!(
        chat_completions_url("https://api.deepseek.com"),
        "https://api.deepseek.com/chat/completions"
    );
    assert_eq!(
        chat_completions_url("  https://api.deepseek.com/  "),
        "https://api.deepseek.com/chat/completions"
    );
    assert_eq!(
        chat_completions_url("https://opencode.ai/zen/go/v1"),
        "https://opencode.ai/zen/go/v1/chat/completions"
    );
    let full = "https://example.com/v1/chat/completions";
    assert_eq!(chat_completions_url(full), full);
    assert_eq!(
        chat_completions_url("https://api.deepseek.com/anthropic/v1/messages"),
        "https://api.deepseek.com/chat/completions"
    );

    assert_eq!(
        models_url("https://api.openai.com/"),
        "https://api.openai.com/v1/models"
    );
    assert_eq!(
        models_url("https://api.openai.com"),
        "https://api.openai.com/v1/models"
    );
    assert_eq!(
        models_url("https://opencode.ai/zen/go/v1"),
        "https://opencode.ai/zen/go/v1/models"
    );
    assert_eq!(
        models_url("https://api.deepseek.com/"),
        "https://api.deepseek.com/models"
    );
    let root = "https://fixture.invalid/gateway/v1";
    assert_eq!(
        models_url(&format!("{root}/responses/")),
        format!("{root}/models")
    );
    assert_eq!(
        models_url(&format!("{root}/chat/completions")),
        format!("{root}/models")
    );
}

#[test]
fn openai_versioned_base_only_rewrites_the_official_root() {
    assert_eq!(
        open_ai_versioned_base("https://api.openai.com/"),
        "https://api.openai.com/v1"
    );
    assert_eq!(
        open_ai_versioned_base("https://api.openai.com/v1"),
        "https://api.openai.com/v1"
    );
    assert_eq!(
        open_ai_versioned_base("https://gw.example/v1/"),
        "https://gw.example/v1"
    );
    assert_eq!(open_ai_versioned_base("not a url"), "not a url");
}

#[test]
fn prompt_caching_is_only_enabled_for_the_native_anthropic_endpoint() {
    assert!(supports_anthropic_prompt_caching(
        "https://api.anthropic.com"
    ));
    assert!(supports_anthropic_prompt_caching(
        "https://api.anthropic.com/v1"
    ));
    assert!(!supports_anthropic_prompt_caching(
        "https://api.deepseek.com"
    ));
    assert!(!supports_anthropic_prompt_caching("https://gw.example/v1"));
    assert!(!supports_anthropic_prompt_caching(
        "http://api.anthropic.com"
    ));
}

#[test]
fn service_endpoint_normalizes_official_paths_and_rejects_unsafe_shapes() {
    let official = "https://api.deepseek.com";
    let search_path = "/v1/tools/search";
    assert_eq!(
        service_api_endpoint(official, "", search_path).as_deref(),
        Some("https://api.deepseek.com/v1/tools/search")
    );
    assert_eq!(
        service_api_endpoint(official, "", "/files").as_deref(),
        Some("https://api.deepseek.com/files")
    );
    assert_eq!(
        service_api_endpoint(
            official,
            "https://api.deepseek.com/anthropic/v1/messages",
            "/files"
        )
        .as_deref(),
        Some("https://api.deepseek.com/files")
    );
    assert_eq!(
        service_api_endpoint(
            "https://unused.invalid",
            "https://proxy.example/api",
            "/files"
        )
        .as_deref(),
        Some("https://proxy.example/api/files")
    );
    assert_eq!(
        service_api_endpoint("https://proxy.example/v1", "", "/v1/tools/search").as_deref(),
        Some("https://proxy.example/v1/tools/search")
    );
    for path in [
        "//evil.invalid/files",
        "/../files",
        "/%2e/files",
        "/files?key=secret",
        "/files#frag",
        "files",
        "/a\\b",
    ] {
        assert_eq!(
            service_api_endpoint(official, "", path),
            None,
            "path {path}"
        );
    }
    for base in [
        "not a url",
        "ftp://api.deepseek.com",
        "https://user:pass@api.deepseek.com",
        "https://api.deepseek.com?x=1",
        "https://api.deepseek.com#f",
    ] {
        assert_eq!(
            service_api_endpoint("https://unused.invalid", base, "/files"),
            None,
            "base {base}"
        );
    }
}
