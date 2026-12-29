use super::*;

#[test]
fn openai_normalization_strips_vendor_prefix_and_dated_snapshots() {
    assert_eq!(
        normalized_open_ai_model("openai/gpt-6.2-astra-2026-11-17"),
        "gpt-6.2-astra"
    );
    assert_eq!(
        normalized_open_ai_model("GPT-5-search-api-20251002"),
        "gpt-5-search-api"
    );
    assert_eq!(normalized_open_ai_model("openai/gpt-5.2"), "gpt-5.2");
    assert_eq!(
        normalized_open_ai_model("openai/gpt-5-search-api"),
        "gpt-5-search-api"
    );
    assert_eq!(normalized_open_ai_model("gpt-6.2-sol"), "gpt-6.2-sol");
    assert_eq!(
        normalized_open_ai_model("openai/gpt-6.2-astra-2026-11-17-preview"),
        "gpt-6.2-astra-2026-11-17-preview"
    );
}

#[test]
fn automatic_search_is_only_the_openai_search_model_on_the_openai_style() {
    assert!(uses_automatic_open_ai_search(
        "openai/gpt-5-search-api-2025-10-02",
        "OPENAI"
    ));
    assert!(!uses_automatic_open_ai_search(
        "openai/gpt-5-search-api-2025-10-02",
        "OPENAI_RESPONSES"
    ));
    assert!(!uses_automatic_open_ai_search("gpt-5.2", "OPENAI"));
    assert!(!uses_automatic_open_ai_search(
        "gpt-5-search-api",
        "ANTHROPIC"
    ));
}

#[test]
fn responses_search_tool_requires_official_openai_responses_and_listed_model() {
    let official = "https://api.openai.com/v1";
    assert!(supports_open_ai_search_tool(
        official,
        "gpt-5.2",
        "OPENAI_RESPONSES"
    ));
    assert!(supports_open_ai_search_tool(
        official,
        "openai/gpt-6.2-astra-2026-11-17",
        "OPENAI_RESPONSES"
    ));
    assert!(!supports_open_ai_search_tool(official, "gpt-5.2", "OPENAI"));
    assert!(!supports_open_ai_search_tool(
        official,
        "gpt-5-search-api",
        "OPENAI_RESPONSES"
    ));
    assert!(!supports_open_ai_search_tool(
        "https://proxy.example/v1",
        "gpt-5.2",
        "OPENAI_RESPONSES"
    ));
}

#[test]
fn routes_respect_host_model_protocol_image_and_independent_flags() {
    let deep_seek = "https://api.deepseek.com";
    let open_ai = "https://api.openai.com/v1";
    for style in ["OPENAI", "ANTHROPIC", "OPENAI_RESPONSES"] {
        assert_eq!(
            resolve_search_route(deep_seek, "deepseek-flash", style, false, true),
            SearchRoute::FlashNative
        );
        assert_eq!(
            resolve_search_route(deep_seek, "deepseek-flash", style, true, false),
            SearchRoute::FlashBridge
        );
        assert_eq!(
            resolve_search_route(deep_seek, "deepseek-flash", style, true, true),
            SearchRoute::Independent
        );
        assert_eq!(
            resolve_search_route(deep_seek, "deepseek-v4-pro", style, false, true),
            SearchRoute::Independent
        );
        assert_eq!(
            resolve_search_route(deep_seek, "deepseek-v4-pro", style, false, false),
            SearchRoute::Unavailable
        );
    }
    assert_eq!(
        resolve_search_route(open_ai, "gpt-5.4", "OPENAI_RESPONSES", true, true),
        SearchRoute::ResponsesNative
    );
    assert_eq!(
        resolve_search_route(open_ai, "gpt-5-search-api", "OPENAI", true, true),
        SearchRoute::Automatic
    );
    assert_eq!(
        resolve_search_route(
            "https://example.org",
            "gpt-5-search-api",
            "OPENAI",
            false,
            false
        ),
        SearchRoute::Unavailable
    );
    assert_eq!(
        resolve_search_route(
            "https://gw.example/v1",
            "gpt-5.4",
            "OPENAI_RESPONSES",
            false,
            true
        ),
        SearchRoute::Independent
    );
    for (route, name) in [
        (SearchRoute::Unavailable, "UNAVAILABLE"),
        (SearchRoute::Independent, "INDEPENDENT"),
        (SearchRoute::FlashNative, "FLASH_NATIVE"),
        (SearchRoute::FlashBridge, "FLASH_BRIDGE"),
        (SearchRoute::ResponsesNative, "RESPONSES_NATIVE"),
        (SearchRoute::Automatic, "AUTOMATIC"),
    ] {
        assert_eq!(route.as_str(), name);
    }
}
