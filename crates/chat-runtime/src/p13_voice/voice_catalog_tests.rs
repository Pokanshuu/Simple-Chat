use super::*;

#[test]
fn catalogs_keep_adapter_order_and_labels() {
    let dashscope: Value = serde_json::from_str(&catalog(DASHSCOPE_ADAPTER)).unwrap();
    let ids: Vec<&str> = dashscope
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| entry["id"].as_str().unwrap())
        .collect();
    assert_eq!(ids, ["Cherry", "Ethan", "Nofish", "Jennifer", "Dylan"]);
    assert_eq!(dashscope[0]["label"], "Cherry · 女声 · 温柔");
    assert_eq!(dashscope[0]["desc"], "女声 · 温柔");

    let openai: Value = serde_json::from_str(&catalog("CUSTOM_OPENAI")).unwrap();
    let ids: Vec<&str> = openai
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| entry["id"].as_str().unwrap())
        .collect();
    assert_eq!(ids, ["alloy", "echo", "fable", "onyx", "nova", "shimmer"]);
    assert_eq!(openai[5]["label"], "shimmer · 女声 · 柔和");
    assert_eq!(adapter_label(DASHSCOPE_ADAPTER), "千问 MaaS（DashScope）");
    assert_eq!(
        adapter_label("OPENAI_TTS"),
        "OpenAI 兼容（/v1/audio/speech）"
    );
}

#[test]
fn labels_prefer_non_blank_user_value_then_adapter_catalog_then_id() {
    let labels = r#"{"Cherry":"  我的主音","Ethan":"   ","alloy":"我的合金","orphan":"保留"}"#;
    assert_eq!(label_of(DASHSCOPE_ADAPTER, "Cherry", labels), "  我的主音");
    // Blank user label falls back to the DashScope catalog.
    assert_eq!(
        label_of(DASHSCOPE_ADAPTER, "Ethan", labels),
        "Ethan · 男声 · 沉稳"
    );
    // A user label wins even for an id from the other adapter's catalog;
    // ids without a label or DashScope catalog entry fall back to the raw id.
    assert_eq!(label_of(DASHSCOPE_ADAPTER, "alloy", labels), "我的合金");
    assert_eq!(label_of(DASHSCOPE_ADAPTER, "echo", labels), "echo");
    assert_eq!(label_of("OPENAI_TTS", "alloy", labels), "我的合金");
    assert_eq!(label_of("CUSTOM_OPENAI", "echo", ""), "echo · 男声 · 清亮");
    assert_eq!(
        label_of(DASHSCOPE_ADAPTER, "cloned-voice", labels),
        "cloned-voice"
    );
    assert_eq!(
        label_of(DASHSCOPE_ADAPTER, "Cherry", "not json"),
        "Cherry · 女声 · 温柔"
    );
}

#[test]
fn qwen_preset_contains_endpoint_model_and_catalog_labels() {
    let preset: Value = serde_json::from_str(&qwen_preset()).unwrap();
    assert_eq!(preset["enabled"], true);
    assert_eq!(preset["baseUrl"], "https://maas.qianwenaiapi.com");
    assert_eq!(preset["reuseChatKey"], true);
    assert_eq!(preset["adapter"], DASHSCOPE_ADAPTER);
    assert_eq!(preset["model"], "qwen3-tts-flash");
    assert_eq!(
        preset["customVoices"],
        json!(["Cherry", "Ethan", "Nofish", "Jennifer", "Dylan"])
    );
    assert_eq!(preset["voiceLabels"]["Cherry"], "Cherry · 女声 · 温柔");
    assert_eq!(preset["voiceLabels"]["Dylan"], "Dylan · 男声 · 少年");
}

#[test]
fn merge_appends_missing_catalog_entries_and_keeps_user_labels() {
    let voices = r#"["Ethan","Cherry"]"#;
    let custom = r#"["mine","Ethan","mine"]"#;
    let labels = r#"{"mine":"我的","Cherry":"我的 Cherry","Dylan":"已有 Dylan","orphan":"保留"}"#;
    let merged: Value =
        serde_json::from_str(&merge_builtins(DASHSCOPE_ADAPTER, voices, custom, labels)).unwrap();
    assert_eq!(
        merged["customVoices"],
        json!(["mine", "Ethan", "Nofish", "Jennifer", "Dylan"])
    );
    assert_eq!(merged["voiceLabels"]["mine"], "我的");
    // Existing user labels override catalog labels, even for missing entries.
    assert_eq!(merged["voiceLabels"]["Cherry"], "我的 Cherry");
    assert_eq!(merged["voiceLabels"]["Dylan"], "已有 Dylan");
    assert_eq!(merged["voiceLabels"]["Nofish"], "Nofish · 女声 · 活泼");
    assert_eq!(merged["voiceLabels"]["orphan"], "保留");
    assert!(merged["voiceLabels"].get("Ethan").is_none());
}

#[test]
fn merge_uses_openai_catalog_for_non_dashscope_adapters_and_empty_inputs() {
    let merged: Value =
        serde_json::from_str(&merge_builtins("CUSTOM_OPENAI", "[]", "[]", "{}")).unwrap();
    assert_eq!(
        merged["customVoices"],
        json!(["alloy", "echo", "fable", "onyx", "nova", "shimmer"])
    );
    assert_eq!(merged["voiceLabels"]["shimmer"], "shimmer · 女声 · 柔和");

    // Invalid JSON degrades to empty inputs instead of failing the save.
    let merged: Value =
        serde_json::from_str(&merge_builtins(DASHSCOPE_ADAPTER, "bad", "bad", "bad")).unwrap();
    assert_eq!(merged["customVoices"].as_array().unwrap().len(), 5);
    assert_eq!(merged["voiceLabels"]["Cherry"], "Cherry · 女声 · 温柔");
}
