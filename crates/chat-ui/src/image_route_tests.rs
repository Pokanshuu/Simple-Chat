use super::*;

#[test]
fn gemini_normalization_strips_vendor_prefixes_and_preview_suffixes() {
    assert_eq!(
        normalized_gemini_model("google/gemini-3-pro-image-preview"),
        "gemini-3-pro-image"
    );
    assert_eq!(
        normalized_gemini_model("models/Gemini-3.1-Flash-Image-Preview-09-2025"),
        "gemini-3.1-flash-image"
    );
    assert_eq!(
        normalized_gemini_model("GEMINI-2.5-FLASH-IMAGE"),
        "gemini-2.5-flash-image"
    );
    assert_eq!(
        normalized_gemini_model("google/gemini-3.8-flash"),
        "gemini-3.8-flash"
    );
    assert_eq!(
        normalized_gemini_model("gemini-preview-free"),
        "gemini-preview-free"
    );
}

#[test]
fn interactions_and_image_model_sets_match_the_legacy_rules() {
    for id in [
        "gemini-nano-banana-2.1",
        "gemini-3-pro-image",
        "gemini-3.1-flash-image",
        "gemini-3.1-flash-lite-image",
    ] {
        assert!(uses_gemini_interactions(id), "{id}");
    }
    assert!(!uses_gemini_interactions("gemini-2.5-flash-image"));
    assert!(!uses_gemini_interactions("google/gemini-3.8-flash"));
    assert!(uses_gemini_interactions(
        "google/gemini-3-pro-image-preview"
    ));
}

#[test]
fn native_adapter_requires_opt_in_and_prefers_gemini_image_models() {
    assert_eq!(
        native_image_adapter(true, false, "gemini-3-pro-image", "OPENAI"),
        Some("GEMINI".to_string())
    );
    assert_eq!(
        native_image_adapter(true, false, "google/gemini-3.8-flash", "OPENAI_RESPONSES"),
        Some("RESPONSES".to_string())
    );
    assert_eq!(
        native_image_adapter(true, false, "google/gemini-3.8-flash", "OPENAI"),
        None
    );
    assert_eq!(
        native_image_adapter(false, false, "gemini-3-pro-image", "OPENAI_RESPONSES"),
        None
    );
    assert_eq!(
        native_image_adapter(true, true, "gemini-3-pro-image", "OPENAI_RESPONSES"),
        None
    );
    assert_eq!(
        native_image_adapter(true, false, "   ", "OPENAI_RESPONSES"),
        None
    );
}

#[test]
fn preview_ratio_handles_adapters_and_invalid_dimensions() {
    let ratio =
        |adapter: &str, size: &str, aspect: &str| preview_aspect_ratio(adapter, size, aspect);
    assert_eq!(ratio("OPENAI_IMAGES", "1536x1024", "16:9"), Some(1.5));
    assert_eq!(ratio("DASHSCOPE", "1024x1024", ""), Some(1.0));
    assert_eq!(ratio("RESPONSES", "1024x1536", ""), Some(1024.0 / 1536.0));
    assert_eq!(ratio("GEMINI", "1024x1024", "16:9"), Some(16.0 / 9.0));
    assert_eq!(ratio("GEMINI", "", "9:16"), Some(9.0 / 16.0));
    assert_eq!(ratio("OPENAI_IMAGES", "0x1024", "1:1"), None);
    assert_eq!(ratio("OPENAI_IMAGES", "bad", "1:1"), None);
    assert_eq!(ratio("OPENAI_IMAGES", "1536x0", "1:1"), None);
    assert_eq!(ratio("BOGUS", "1536x1024", "16:9"), None);
    assert_eq!(ratio("GEMINI", "", "bad"), None);
}

#[test]
fn connection_base_validates_credentials_query_and_same_origin() {
    assert_eq!(
        connection_base("https://chat.example/v1", "", true),
        Ok("https://chat.example/v1".to_string())
    );
    assert_eq!(
        connection_base("https://chat.example", "https://image.example/v1", false),
        Ok("https://image.example/v1".to_string())
    );
    assert_eq!(
        connection_base("https://chat.example:443", "https://chat.example", true),
        Ok("https://chat.example/".to_string())
    );
    assert_eq!(
        connection_base("https://chat.example", "https://chat.example/v1/", true),
        Ok("https://chat.example/v1/".to_string())
    );
    assert_eq!(
        connection_base("https://chat.example", "not a url", false),
        Err(ConnectionError::InvalidUrl)
    );
    assert_eq!(
        connection_base("https://chat.example", "ftp://chat.example", false),
        Err(ConnectionError::InvalidUrl)
    );
    for value in [
        "https://user:pass@chat.example/v1",
        "https://chat.example/v1?x=1",
        "https://chat.example/v1#frag",
    ] {
        assert_eq!(
            connection_base("https://chat.example", value, false),
            Err(ConnectionError::CredentialsOrQuery),
            "{value}"
        );
    }
    assert_eq!(
        connection_base("https://chat.example", "https://other.example/v1", true),
        Err(ConnectionError::KeyHostMismatch)
    );
    assert_eq!(
        connection_base("https://chat.example", "http://chat.example/v1", true),
        Err(ConnectionError::KeyHostMismatch)
    );
    assert_eq!(
        connection_base("https://chat.example", "https://chat.example:8443/v1", true),
        Err(ConnectionError::KeyHostMismatch)
    );
    assert_eq!(
        connection_base("not a url", "https://image.example/v1", true),
        Err(ConnectionError::KeyHostMismatch)
    );
    assert_eq!(ConnectionError::InvalidUrl.code(), "invalid");
    assert_eq!(ConnectionError::CredentialsOrQuery.code(), "credentials");
    assert_eq!(ConnectionError::KeyHostMismatch.code(), "keyHost");
}
