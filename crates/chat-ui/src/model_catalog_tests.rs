use super::*;
use serde_json::{json, Value};

fn envelope(raw: &str) -> Value {
    serde_json::from_str(&parse_catalog(raw)).unwrap()
}

fn catalog_value(raw: &str) -> Value {
    let envelope = envelope(raw);
    assert_eq!(envelope["ok"], true);
    envelope["catalog"].clone()
}

fn error(raw: &str) -> String {
    let envelope = envelope(raw);
    assert_eq!(envelope["ok"], false);
    envelope["error"].as_str().unwrap().to_string()
}

fn ids(catalog: &Value) -> Vec<&str> {
    catalog["ids"]
        .as_array()
        .unwrap()
        .iter()
        .map(|value| value.as_str().unwrap())
        .collect()
}

#[test]
fn data_array_merges_capacity_minimum_and_ignores_invalid_numbers() {
    let catalog = catalog_value(
        r#"{"data":[
            {"id":"google/gemini-3.1-pro-preview","context_length":1048576,
             "top_provider":{"context_length":65536}},
            {"id":"gateway-alias","context_window":"1048576"},
            {"id":"gemini-2.5-flash","context_length":{}},
            {"id":"unknown","context_length":-1},
            {"id":"float-limit","context_window":12.5}
        ]}"#,
    );
    assert_eq!(
        ids(&catalog),
        [
            "google/gemini-3.1-pro-preview",
            "gateway-alias",
            "gemini-2.5-flash",
            "unknown",
            "float-limit"
        ]
    );
    assert_eq!(
        catalog["contextWindows"],
        json!({
            "google/gemini-3.1-pro-preview": 65536,
            "gateway-alias": 1048576
        })
    );
    assert_eq!(catalog["metadata"], json!({}));
}

#[test]
fn native_gemini_models_array_reads_name_and_input_token_limit() {
    let catalog =
        catalog_value(r#"{"models":[{"name":"models/gemini-2.5-pro","inputTokenLimit":1048576}]}"#);
    assert_eq!(ids(&catalog), ["models/gemini-2.5-pro"]);
    assert_eq!(
        catalog["contextWindows"],
        json!({"models/gemini-2.5-pro": 1048576})
    );
    assert_eq!(catalog["metadata"], json!({}));
}

#[test]
fn gateway_map_keeps_request_key_order_and_derives_capabilities() {
    let catalog = catalog_value(
        r#"{"models":{
            "deepseek-flash":{"id":"canonical-id","name":"Gateway Flash","contextWindow":1000000,
                "limit":{"context":65536,"output":4096},"top_provider":{"max_completion_tokens":2048},
                "input_modalities":["text"],"supports_thinking":false},
            "alias":{"max_input_tokens":32768,"max_output_tokens":1024,
                "architecture":{"input_modalities":["text","image"]},
                "supported_parameters":["reasoning"]},
            "catalog_version":2
        }}"#,
    );
    assert_eq!(ids(&catalog), ["deepseek-flash", "alias"]);
    assert_eq!(
        catalog["contextWindows"],
        json!({"deepseek-flash": 65536, "alias": 32768})
    );
    assert_eq!(
        catalog["metadata"]["deepseek-flash"],
        json!({
            "name":"Gateway Flash",
            "supportsVision":false,
            "supportsThinking":false,
            "maxOutputTokens":2048
        })
    );
    assert_eq!(
        catalog["metadata"]["alias"],
        json!({
            "supportsVision":true,
            "supportsThinking":true,
            "reasoningWire":"REASONING_OBJECT",
            "maxOutputTokens":1024
        })
    );
}

#[test]
fn data_array_wins_over_models_map_and_skips_non_object_entries() {
    let catalog = catalog_value(
        r#"{"data":[
            null, {"id":42},
            {"id":"deepseek-flash","input_modalities":["text","image"],
             "effort":{"supported_levels":["high","max"]},"context_window":65536,"maxTokens":2048}
        ],"models":{"ignored":{}}}"#,
    );
    assert_eq!(ids(&catalog), ["deepseek-flash"]);
    assert_eq!(catalog["contextWindows"], json!({"deepseek-flash": 65536}));
    assert_eq!(
        catalog["metadata"]["deepseek-flash"],
        json!({
            "supportsVision":true,
            "supportsThinking":true,
            "effortLevels":["high","max"],
            "maxOutputTokens":2048
        })
    );
}

#[test]
fn native_effort_capabilities_preserve_insertion_order_and_vision_override() {
    let catalog = catalog_value(
        r#"{"data":[{
            "id":"claude-haiku-5-5","max_input_tokens":99000,"max_tokens":4096,
            "capabilities":{
                "image_input":{"supported":false},
                "thinking":{"supported":true},
                "effort":{"supported":true,"high":{"supported":true},
                    "low":{"supported":true},"xhigh":{"supported":false}}
            }
        }]}"#,
    );
    assert_eq!(
        catalog["contextWindows"],
        json!({"claude-haiku-5-5": 99000})
    );
    assert_eq!(
        catalog["metadata"]["claude-haiku-5-5"],
        json!({
            "supportsVision":false,
            "supportsThinking":true,
            "effortLevels":["high","low"],
            "maxOutputTokens":4096
        })
    );
}

#[test]
fn aliases_duplicates_name_gates_and_the_500_id_cap_match_contract() {
    let raw = r#"{"models":{
        "  key-1  ":{"name":"Alias Name"},
        "":{"id":"id-fallback"},
        "blank":{},
        "named-array":{}
    }}"#;
    let catalog = catalog_value(raw);
    assert_eq!(
        ids(&catalog),
        ["key-1", "id-fallback", "blank", "named-array"]
    );
    assert_eq!(catalog["metadata"], json!({"key-1":{"name":"Alias Name"}}));

    let duplicate = catalog_value(
        r#"{"data":[
            {"id":"dup","context_window":100,"supports_vision":true},
            {"id":"dup","context_window":50,"supports_vision":false},
            {"name":"only-name"}
        ]}"#,
    );
    assert_eq!(ids(&duplicate), ["dup"]);
    assert_eq!(duplicate["contextWindows"], json!({"dup": 50}));
    assert_eq!(
        duplicate["metadata"],
        json!({"dup":{"supportsVision":true}})
    );

    let items: Vec<Value> = (0..502).map(|i| json!({"id": format!("m{i}")})).collect();
    let capped = catalog_value(&json!({"data": items}).to_string());
    let listed = ids(&capped);
    assert_eq!(listed.len(), 500);
    assert_eq!(listed.first(), Some(&"m0"));
    assert_eq!(listed.last(), Some(&"m499"));
}

#[test]
fn string_flags_are_ignored_and_string_capacities_and_wire_priorities_work() {
    let catalog = catalog_value(
        r#"{"data":[
            {"id":"m","context_window":"123","supports_vision":"false",
             "supported_parameters":["reasoning","thinking"],
             "effort":{"supported_levels":"bad"}},
            {"id":"n","max_tokens":"4096","supports_vision":true,
             "supported_parameters":["reasoning_effort"]}
        ]}"#,
    );
    assert_eq!(catalog["contextWindows"], json!({"m":123}));
    assert_eq!(
        catalog["metadata"]["m"],
        json!({"supportsThinking":true,"reasoningWire":"DEEPSEEK"})
    );
    assert_eq!(
        catalog["metadata"]["n"],
        json!({
            "supportsVision":true,
            "supportsThinking":true,
            "reasoningWire":"EFFORT",
            "maxOutputTokens":4096
        })
    );
}

#[test]
fn malformed_roots_and_missing_collections_return_exact_errors() {
    for raw in ["not json", "[]", "null", "\"text\""] {
        assert_eq!(error(raw), "Invalid model listing");
    }
    for raw in ["{}", r#"{"data":{}}"#, r#"{"data":{},"models":"bad"}"#] {
        assert_eq!(
            error(raw),
            "Model listing has no data array or models collection"
        );
    }
    let empty = catalog_value(r#"{"data":[],"models":{}}"#);
    assert_eq!(empty, json!({"ids":[],"contextWindows":{},"metadata":{}}));
    let fallback = catalog_value(r#"{"data":{},"models":{"m":{"id":"fallback"}}}"#);
    assert_eq!(ids(&fallback), ["m"]);
}
