use super::*;

#[test]
fn readiness_requires_enabled_valid_base_and_usable_key() {
    let official = "https://chat.example";
    assert!(is_configured(true, "", official, true, "sk-key", ""));
    assert!(is_configured(
        true,
        "https://voice.example/v1",
        official,
        true,
        "sk-key",
        ""
    ));
    assert!(!is_configured(false, "", official, true, "sk-key", ""));
    assert!(!is_configured(true, "", "not a url", true, "sk-key", ""));
    assert!(!is_configured(true, "", official, true, "", "encrypted"));
    assert!(!is_configured(true, "", official, true, "sk-\u{4f60}", ""));
    assert!(is_configured(true, "", official, false, "", "encrypted"));
    assert!(!is_configured(true, "", official, false, "sk-key", "   "));
}

#[test]
fn speech_endpoint_strips_known_suffixes_and_uses_adapter_paths() {
    let cases = [
        (
            "https://api.deepseek.com",
            "",
            "https://api.deepseek.com/v1/audio/speech",
        ),
        (
            "https://api.deepseek.com/v1",
            "",
            "https://api.deepseek.com/v1/audio/speech",
        ),
        (
            "https://api.deepseek.com/anthropic/v1",
            "",
            "https://api.deepseek.com/v1/audio/speech",
        ),
        (
            "https://dashscope.example/compatible-mode/v1",
            "",
            "https://dashscope.example/v1/audio/speech",
        ),
        (
            "https://voice.example/api/",
            "",
            "https://voice.example/api/v1/audio/speech",
        ),
        (
            "",
            "https://chat.example/v1",
            "https://chat.example/v1/audio/speech",
        ),
    ];
    for (configured, chat, expected) in cases {
        assert_eq!(
            speech_endpoint("OPENAI_TTS", configured, chat),
            expected,
            "{configured}"
        );
    }
    assert_eq!(
        speech_endpoint(
            "DASHSCOPE_TTS",
            "https://maas.qianwenaiapi.com",
            "https://chat.example"
        ),
        "https://maas.qianwenaiapi.com/api/v1/services/aigc/multimodal-generation/generation"
    );
}

#[test]
fn payloads_escape_text_and_apply_defaults_per_adapter() {
    assert_eq!(
        speech_payload("OPENAI_TTS", "hello \"world\"\nnext", "", ""),
        r#"{"model":"tts-1","input":"hello \"world\"\nnext","voice":"alloy"}"#
    );
    assert_eq!(
        speech_payload("OPENAI_TTS", "a\\b\tc", "nova", "tts-2"),
        r#"{"model":"tts-2","input":"a\\b\tc","voice":"nova"}"#
    );
    assert_eq!(
        speech_payload("DASHSCOPE_TTS", "hello \"world\"\nnext", "", ""),
        r#"{"model":"qwen3-tts-flash","input":{"text":"hello \"world\"\nnext"},"parameters":{"format":"wav"}}"#
    );
    assert_eq!(
        speech_payload("DASHSCOPE_TTS", "x", "Cherry", "qwen3-tts-flash"),
        r#"{"model":"qwen3-tts-flash","input":{"text":"x"},"parameters":{"voice":"Cherry","format":"wav"}}"#
    );
    assert_eq!(
        speech_payload("OPENAI_TTS", "\u{1}\u{1f}😀", "nova", "tts-1"),
        "{\"model\":\"tts-1\",\"input\":\"\\u0001\\u001f😀\",\"voice\":\"nova\"}"
    );
}

#[test]
fn secure_url_only_upgrades_leading_http_scheme() {
    assert_eq!(
        secure_url("http://oss.example/a.wav?sign=1"),
        "https://oss.example/a.wav?sign=1"
    );
    assert_eq!(
        secure_url("https://oss.example/a.wav"),
        "https://oss.example/a.wav"
    );
    assert_eq!(
        secure_url("HTTP://oss.example/a.wav"),
        "HTTP://oss.example/a.wav"
    );
    assert_eq!(secure_url(""), "");
}
