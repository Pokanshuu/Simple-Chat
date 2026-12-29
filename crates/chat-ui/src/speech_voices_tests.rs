use super::*;
use serde_json::Value;

fn run(request: &str) -> Vec<Value> {
    let raw = describe_voices(request);
    serde_json::from_str::<Value>(&raw)
        .unwrap()
        .as_array()
        .unwrap()
        .clone()
}

fn names(voices: &[Value]) -> Vec<&str> {
    voices
        .iter()
        .map(|voice| voice["name"].as_str().unwrap())
        .collect()
}

#[test]
fn filters_interface_language_then_sorts_offline_before_network() {
    let voices = run(r#"{
          "wantedLanguage":"zh",
          "onlineLabel":"需联网",
          "voices":[
            {"name":"z-net","language":"zh","place":"中文（中国）","network":true},
            {"name":"b-local","language":"zh","place":"中文（中国）","network":false},
            {"name":"a-local","language":"zh","place":"中文（中国）","network":false},
            {"name":"en","language":"en","place":"English","network":false}
          ]
        }"#);
    assert_eq!(names(&voices), ["a-local", "b-local", "z-net"]);
    assert_eq!(voices[0]["label"], "中文（中国）（a-local）");
    assert_eq!(voices[1]["label"], "中文（中国）（b-local）");
    assert_eq!(voices[2]["label"], "中文（中国） · 需联网");
    assert_eq!(voices[0]["needsNetwork"], false);
    assert_eq!(voices[1]["needsNetwork"], false);
    assert_eq!(voices[2]["needsNetwork"], true);
}

#[test]
fn falls_back_to_all_voices_when_engine_has_no_interface_language() {
    let voices = run(r#"{
          "wantedLanguage":"ja",
          "onlineLabel":"网络",
          "voices":[
            {"name":"zh-A","language":"zh","place":"中文","network":true},
            {"name":"en-A","language":"en","place":"English","network":false}
          ]
        }"#);
    assert_eq!(names(&voices), ["en-A", "zh-A"]);
    assert_eq!(voices[0]["label"], "English");
    assert_eq!(voices[1]["label"], "中文 · 网络");
    assert_eq!(voices[0]["needsNetwork"], false);
    assert_eq!(voices[1]["needsNetwork"], true);
}

#[test]
fn duplicate_labels_get_machine_name_suffix_after_label_then_name_order() {
    let voices = run(r#"{
          "wantedLanguage":"en",
          "onlineLabel":"网络",
          "voices":[
            {"name":"net-b","language":"en","place":"English","network":true},
            {"name":"net-a","language":"en","place":"English","network":true},
            {"name":"solo","language":"en","place":"English","network":false}
          ]
        }"#);
    assert_eq!(names(&voices), ["solo", "net-a", "net-b"]);
    assert_eq!(voices[0]["label"], "English");
    assert_eq!(voices[1]["label"], "English · 网络（net-a）");
    assert_eq!(voices[2]["label"], "English · 网络（net-b）");
}

#[test]
fn ordering_matches_kotlin_utf16_comparison_not_unicode_scalar_order() {
    let voices = run(r#"{
          "wantedLanguage":"zh",
          "onlineLabel":"网络",
          "voices":[
            {"name":"bmp","language":"zh","place":"\uE000","network":false},
            {"name":"emoji","language":"zh","place":"😀","network":false}
          ]
        }"#);
    // UTF-16: 😀 starts with D83D, below U+E000. Code-point / UTF-8 order
    // would put U+E000 first.
    assert_eq!(names(&voices), ["emoji", "bmp"]);
    assert_eq!(voices[0]["label"], "😀");
    assert_eq!(voices[1]["label"], "\u{E000}");
}

#[test]
fn malformed_or_empty_requests_return_an_empty_list() {
    assert!(run("not json").is_empty());
    assert!(run("{}").is_empty());
    assert!(run(r#"{"wantedLanguage":"zh","onlineLabel":"网络","voices":[]}"#).is_empty());
}
