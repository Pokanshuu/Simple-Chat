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
fn manual_switch_only_counts_on_the_request_profile_and_ignores_frozen_snapshots() {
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

    // A frozen snapshot saying "no" must not block a manual toggle or disable the control.
    let mut snapshot_denied = base();
    snapshot_denied["manualSwitch"] = json!(true);
    snapshot_denied["snapshotAllowsWebSearch"] = json!(false);
    let denied = plan_value(snapshot_denied);
    assert_eq!(denied["liveSwitch"], true);
    assert_eq!(denied["effective"], true);
    assert_eq!(denied["canToggle"], true);

    // A frozen snapshot saying "yes" must not turn the switch on by itself.
    let mut snapshot_allowed = base();
    snapshot_allowed["routeProfileId"] = json!("other");
    snapshot_allowed["snapshotAllowsWebSearch"] = json!(true);
    let allowed = plan_value(snapshot_allowed);
    assert_eq!(allowed["liveSwitch"], false);
    assert_eq!(allowed["effective"], false);
    assert_eq!(allowed["canToggle"], true);
}

#[test]
fn automatic_search_is_live_and_cannot_be_suppressed_or_toggled_by_a_snapshot() {
    let mut automatic = base();
    automatic["modelId"] = json!("gpt-5-search-api");
    automatic["apiStyle"] = json!("OPENAI");
    automatic["baseUrl"] = json!("https://api.openai.com/v1");
    let automatic = plan_value(automatic);
    assert_eq!(automatic["automatic"], true);
    assert_eq!(automatic["supports"], true);
    assert_eq!(automatic["effective"], true);
    assert_eq!(automatic["canToggle"], false);

    // Frozen "web_search off" cannot turn the automatic route off or unlock the switch.
    let mut automatic_denied = base();
    automatic_denied["modelId"] = json!("gpt-5-search-api");
    automatic_denied["apiStyle"] = json!("OPENAI");
    automatic_denied["baseUrl"] = json!("https://api.openai.com/v1");
    automatic_denied["manualSwitch"] = json!(true);
    automatic_denied["snapshotAllowsWebSearch"] = json!(false);
    let denied = plan_value(automatic_denied);
    assert_eq!(denied["automatic"], true);
    assert_eq!(denied["supports"], true);
    assert_eq!(denied["liveSwitch"], true);
    assert_eq!(denied["effective"], true);
    assert_eq!(denied["canToggle"], false);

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
fn route_is_recomputed_when_the_model_or_protocol_changes() {
    // Official Flash over Anthropic: manual native search.
    let flash = plan_value(base());
    assert_eq!(flash["supports"], true);
    assert_eq!(flash["automatic"], false);
    assert_eq!(flash["canToggle"], true);

    // Switching to an automatic-search model enables search and locks the toggle.
    let mut automatic_model = base();
    automatic_model["baseUrl"] = json!("https://api.openai.com/v1");
    automatic_model["modelId"] = json!("gpt-5-search-api");
    automatic_model["apiStyle"] = json!("OPENAI");
    let automatic = plan_value(automatic_model);
    assert_eq!(automatic["automatic"], true);
    assert_eq!(automatic["supports"], true);
    assert_eq!(automatic["effective"], true);
    assert_eq!(automatic["canToggle"], false);

    // ... and switching to a Responses model turns automatic off but keeps search usable.
    let mut responses_model = base();
    responses_model["baseUrl"] = json!("https://api.openai.com/v1");
    responses_model["modelId"] = json!("gpt-5.4");
    responses_model["apiStyle"] = json!("OPENAI_RESPONSES");
    let responses = plan_value(responses_model.clone());
    assert_eq!(responses["automatic"], false);
    assert_eq!(responses["supports"], true);
    assert_eq!(responses["canToggle"], true);

    // The same model over plain Chat Completions has no search route at all.
    responses_model["apiStyle"] = json!("OPENAI");
    responses_model["manualSwitch"] = json!(true);
    let openai = plan_value(responses_model);
    assert_eq!(openai["automatic"], false);
    assert_eq!(openai["supports"], false);
    assert_eq!(openai["liveSwitch"], true);
    assert_eq!(openai["effective"], false);
    assert_eq!(openai["canToggle"], false);

    // A non-Flash official DeepSeek model has no server-side search route.
    let mut pro = base();
    pro["modelId"] = json!("deepseek-v4-pro");
    pro["manualSwitch"] = json!(true);
    let pro = plan_value(pro);
    assert_eq!(pro["automatic"], false);
    assert_eq!(pro["supports"], false);
    assert_eq!(pro["effective"], false);
    assert_eq!(pro["canToggle"], false);

    // Switching protocols for gpt-5-search-api also recomputes the route.
    let mut search_model_responses = base();
    search_model_responses["baseUrl"] = json!("https://api.openai.com/v1");
    search_model_responses["modelId"] = json!("gpt-5-search-api");
    search_model_responses["apiStyle"] = json!("OPENAI_RESPONSES");
    let recomputed = plan_value(search_model_responses);
    assert_eq!(recomputed["automatic"], false);
    assert_eq!(recomputed["supports"], false);
    assert_eq!(recomputed["canToggle"], false);
}

#[test]
fn independent_search_supports_manual_switch_and_absent_route_disables_toggle() {
    let mut independent = base();
    independent["baseUrl"] = json!("https://gw.example/v1");
    independent["hasConfiguredSearchApi"] = json!(true);
    independent["manualSwitch"] = json!(true);
    independent["snapshotAllowsWebSearch"] = json!(false);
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
