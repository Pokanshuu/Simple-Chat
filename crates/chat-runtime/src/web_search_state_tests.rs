use super::*;
use serde_json::{json, Value};

fn base() -> Value {
    json!({
        "baseUrl": "https://api.deepseek.com",
        "modelId": "deepseek-flash",
        "apiStyle": "ANTHROPIC",
        "hasConfiguredSearchApi": false,
        "manualSwitch": false,
        "activeProfileId": "p1",
        "routeProfileId": "p1"
    })
}

fn plan_value(input: Value) -> Value {
    let raw = plan(&input.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

#[test]
fn manual_switch_only_counts_on_the_request_profile_for_legacy_sessions() {
    let off = plan_value(base());
    assert_eq!(off["supports"], true);
    assert_eq!(off["automatic"], false);
    assert_eq!(off["liveSwitch"], false);
    assert_eq!(off["effective"], false);
    assert_eq!(off["canToggle"], true);

    let mut on = base();
    on["manualSwitch"] = json!(true);
    let on = plan_value(on);
    assert_eq!(on["liveSwitch"], true);
    assert_eq!(on["effective"], true);
    assert_eq!(on["canToggle"], true);

    let mut other_profile = base();
    other_profile["manualSwitch"] = json!(true);
    other_profile["routeProfileId"] = json!("p2");
    let other = plan_value(other_profile);
    assert_eq!(other["liveSwitch"], false);
    assert_eq!(other["effective"], false);
    assert_eq!(other["canToggle"], true);
}

#[test]
fn automatic_search_is_effective_without_the_manual_switch_and_cannot_toggle() {
    let mut automatic = base();
    automatic["modelId"] = json!("gpt-5-search-api");
    automatic["apiStyle"] = json!("OPENAI");
    automatic["baseUrl"] = json!("https://api.openai.com/v1");
    let automatic = plan_value(automatic);
    assert_eq!(automatic["automatic"], true);
    assert_eq!(automatic["supports"], true);
    assert_eq!(automatic["effective"], true);
    assert_eq!(automatic["canToggle"], false);

    let mut manual_route = base();
    manual_route["modelId"] = json!("gpt-5.4");
    manual_route["apiStyle"] = json!("OPENAI_RESPONSES");
    manual_route["baseUrl"] = json!("https://api.openai.com/v1");
    manual_route["routeProfileId"] = json!("p2");
    let route = plan_value(manual_route);
    assert_eq!(route["automatic"], false);
    assert_eq!(route["supports"], true);
    assert_eq!(route["effective"], false);
    assert_eq!(route["canToggle"], true);
}

#[test]
fn frozen_snapshot_overrides_manual_switch_and_blocks_toggle() {
    let mut denied = base();
    denied["modelId"] = json!("gpt-5-search-api");
    denied["apiStyle"] = json!("OPENAI");
    denied["baseUrl"] = json!("https://api.openai.com/v1");
    denied["manualSwitch"] = json!(true);
    denied["snapshotAllowsWebSearch"] = json!(false);
    let denied = plan_value(denied);
    assert_eq!(denied["automatic"], false);
    assert_eq!(denied["supports"], true);
    assert_eq!(denied["liveSwitch"], false);
    assert_eq!(denied["effective"], false);
    assert_eq!(denied["canToggle"], false);

    let mut allowed = base();
    allowed["manualSwitch"] = json!(false);
    allowed["routeProfileId"] = json!("other");
    allowed["snapshotAllowsWebSearch"] = json!(true);
    let allowed = plan_value(allowed);
    assert_eq!(allowed["liveSwitch"], true);
    assert_eq!(allowed["effective"], true);
    assert_eq!(allowed["canToggle"], false);
}

#[test]
fn independent_search_supports_manual_switch_and_absent_route_disables_toggle() {
    let mut independent = base();
    independent["baseUrl"] = json!("https://gw.example/v1");
    independent["hasConfiguredSearchApi"] = json!(true);
    independent["manualSwitch"] = json!(true);
    let independent = plan_value(independent);
    assert_eq!(independent["supports"], true);
    assert_eq!(independent["automatic"], false);
    assert_eq!(independent["effective"], true);
    assert_eq!(independent["canToggle"], true);

    let mut unavailable = base();
    unavailable["baseUrl"] = json!("https://gw.example/v1");
    unavailable["manualSwitch"] = json!(true);
    let unavailable = plan_value(unavailable);
    assert_eq!(unavailable["supports"], false);
    assert_eq!(unavailable["effective"], false);
    assert_eq!(unavailable["canToggle"], false);
}

#[test]
fn malformed_input_is_rejected() {
    assert!(plan("not json").is_none());
}
