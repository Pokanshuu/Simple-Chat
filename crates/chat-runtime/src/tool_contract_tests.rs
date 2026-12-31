use super::*;
use serde_json::{json, Value};

fn plan_value(request: Value) -> Value {
    serde_json::from_str(&plan(&request.to_string()).expect("tool contract plan")).unwrap()
}

fn request(global: bool, conversation: bool, contract: &str) -> Value {
    json!({
        "globalEnabled": global,
        "conversationEnabled": conversation,
        "contract": contract
    })
}

#[test]
fn contract_classification_covers_legacy_valid_frozen_and_corrupt() {
    let legacy = plan_value(json!({"snapshotAllowsMemory": null, "invalid": false}));
    assert_eq!(legacy["memoryContract"], json!("LEGACY"));
    assert_eq!(legacy["contractAllowsMemory"], json!(true));

    let allowed = plan_value(json!({"snapshotAllowsMemory": true, "invalid": false}));
    assert_eq!(allowed["memoryContract"], json!("ALLOWED"));
    assert_eq!(allowed["contractAllowsMemory"], json!(true));

    let frozen_off = plan_value(json!({"snapshotAllowsMemory": false, "invalid": false}));
    assert_eq!(frozen_off["memoryContract"], json!("DENIED"));
    assert_eq!(frozen_off["contractAllowsMemory"], json!(false));

    // `invalid` wins even if the in-memory snapshot still looks permissive.
    let corrupt = plan_value(json!({"snapshotAllowsMemory": true, "invalid": true}));
    assert_eq!(corrupt["memoryContract"], json!("INVALID"));
    assert_eq!(corrupt["contractAllowsMemory"], json!(false));

    // Explicit contract overrides derivation (used by the request-side gates).
    let explicit = plan_value(json!({"contract": "DENIED", "snapshotAllowsMemory": true}));
    assert_eq!(explicit["memoryContract"], json!("DENIED"));
}

#[test]
fn memory_ui_checked_equals_real_admission_for_every_combination() {
    let contracts = ["LEGACY", "ALLOWED", "DENIED", "INVALID"];
    for contract in contracts {
        for global in [false, true] {
            for conversation in [false, true] {
                for switching in [false, true] {
                    let value = plan_value(json!({
                        "contract": contract,
                        "globalEnabled": global,
                        "conversationEnabled": conversation,
                        "switching": switching
                    }));
                    let allows = contract == "LEGACY" || contract == "ALLOWED";
                    let expected_allowed = allows && global && conversation;
                    assert_eq!(
                        value["memoryAllowed"], json!(expected_allowed),
                        "contract={contract} global={global} conversation={conversation}"
                    );
                    let ui = &value["memoryUi"];
                    assert_eq!(ui["visible"], json!(true));
                    assert_eq!(
                        ui["checked"],
                        json!(!switching && expected_allowed),
                        "checked contract={contract} global={global} conversation={conversation} switching={switching}"
                    );
                    assert_eq!(
                        ui["toggleEnabled"],
                        json!(!switching && allows && global),
                        "toggle contract={contract} global={global} conversation={conversation} switching={switching}"
                    );
                    let expected_reason = if switching {
                        Value::Null
                    } else if contract == "INVALID" {
                        json!("CONTRACT_INVALID")
                    } else if contract == "DENIED" {
                        json!("CONTRACT_DENIED")
                    } else if !global {
                        json!("GLOBAL_OFF")
                    } else {
                        Value::Null
                    };
                    assert_eq!(
                        ui["reason"], expected_reason,
                        "reason contract={contract} global={global} conversation={conversation} switching={switching}"
                    );
                }
            }
        }
    }
}

#[test]
fn global_off_and_conversation_off_both_read_off_but_only_conversation_off_is_operable() {
    let global_off = plan_value(request(false, true, "ALLOWED"));
    assert_eq!(global_off["memoryUi"]["checked"], json!(false));
    assert_eq!(global_off["memoryUi"]["toggleEnabled"], json!(false));
    assert_eq!(global_off["memoryUi"]["reason"], json!("GLOBAL_OFF"));

    for contract in ["LEGACY", "ALLOWED"] {
        for conversation in [false, true] {
            let ui = plan_value(request(false, conversation, contract));
            assert_eq!(ui["memoryUi"]["checked"], json!(false));
            assert_eq!(ui["memoryUi"]["toggleEnabled"], json!(false));
            assert_eq!(ui["memoryUi"]["reason"], json!("GLOBAL_OFF"));
        }
    }

    let conversation_off = plan_value(request(true, false, "ALLOWED"));
    assert_eq!(conversation_off["memoryUi"]["checked"], json!(false));
    assert_eq!(conversation_off["memoryUi"]["toggleEnabled"], json!(true));
    assert_eq!(conversation_off["memoryUi"]["reason"], Value::Null);

    let on = plan_value(request(true, true, "ALLOWED"));
    assert_eq!(on["memoryUi"]["checked"], json!(true));
    assert_eq!(on["memoryUi"]["toggleEnabled"], json!(true));
    assert_eq!(on["memoryUi"]["reason"], Value::Null);
}

#[test]
fn frozen_off_and_corrupt_contracts_block_every_global_and_conversation_combination() {
    for (contract, reason) in [
        ("DENIED", "CONTRACT_DENIED"),
        ("INVALID", "CONTRACT_INVALID"),
    ] {
        for global in [false, true] {
            for conversation in [false, true] {
                let ui = plan_value(request(global, conversation, contract));
                assert_eq!(ui["memoryUi"]["checked"], json!(false));
                assert_eq!(ui["memoryUi"]["toggleEnabled"], json!(false));
                assert_eq!(ui["memoryUi"]["reason"], json!(reason));
                assert_eq!(ui["memoryUi"]["visible"], json!(true));
            }
        }
    }
}

#[test]
fn switching_disables_the_row_without_showing_a_closed_conclusion() {
    for contract in ["LEGACY", "ALLOWED", "DENIED", "INVALID"] {
        for global in [false, true] {
            for conversation in [false, true] {
                let ui = plan_value(json!({
                    "contract": contract,
                    "globalEnabled": global,
                    "conversationEnabled": conversation,
                    "switching": true
                }));
                assert_eq!(ui["memoryUi"]["visible"], json!(true));
                assert_eq!(ui["memoryUi"]["checked"], json!(false));
                assert_eq!(ui["memoryUi"]["toggleEnabled"], json!(false));
                assert_eq!(ui["memoryUi"]["reason"], Value::Null);
            }
        }
    }
}

#[test]
fn admission_requires_every_gate_and_a_positive_limit() {
    let base = |limit: Value| {
        plan_value(json!({
            "contract": "ALLOWED",
            "globalEnabled": true,
            "conversationEnabled": true,
            "limit": limit
        }))
    };
    assert_eq!(base(json!(null))["memoryAllowed"], json!(true));
    assert_eq!(plan_value(request(true, true, "ALLOWED"))["memoryAllowed"], json!(true));
    assert_eq!(plan_value(request(true, true, "LEGACY"))["memoryAllowed"], json!(true));
    assert_eq!(base(json!(4))["memoryAllowed"], json!(true));
    for limit in [0, -1] {
        assert_eq!(base(json!(limit))["memoryAllowed"], json!(false), "limit={limit}");
    }
    assert_eq!(plan_value(request(false, true, "ALLOWED"))["memoryAllowed"], json!(false));
    assert_eq!(plan_value(request(true, false, "ALLOWED"))["memoryAllowed"], json!(false));
    assert_eq!(plan_value(request(true, true, "DENIED"))["memoryAllowed"], json!(false));
    assert_eq!(plan_value(request(true, true, "INVALID"))["memoryAllowed"], json!(false));
}

#[test]
fn prefetched_memory_is_re_gated_unless_the_host_passes_an_effective_decision() {
    let plan = |allowed: bool, prefetched: bool| {
        plan_value(json!({"allowed": allowed, "hasPrefetched": prefetched}))["injectionPlan"].clone()
    };
    assert_eq!(plan(false, true), json!("SKIP"));
    assert_eq!(plan(false, false), json!("SKIP"));
    assert_eq!(plan(true, true), json!("USE_PREFETCHED"));
    assert_eq!(plan(true, false), json!("RETRIEVE"));

    // Without an explicit host decision the plan uses its own gate: global off
    // rejects a stale prefetch even when the conversation switch is on.
    let stale = plan_value(json!({
        "contract": "ALLOWED",
        "globalEnabled": false,
        "conversationEnabled": true,
        "limit": 4,
        "hasPrefetched": true
    }));
    assert_eq!(stale["memoryAllowed"], json!(false));
    assert_eq!(stale["injectionPlan"], json!("SKIP"));

    let healthy = plan_value(json!({
        "contract": "ALLOWED",
        "globalEnabled": true,
        "conversationEnabled": true,
        "limit": 4,
        "hasPrefetched": true
    }));
    assert_eq!(healthy["memoryAllowed"], json!(true));
    assert_eq!(healthy["injectionPlan"], json!("USE_PREFETCHED"));
}

#[test]
fn repair_ui_shows_only_for_corrupt_contract_and_disables_while_busy_or_switching() {
    let repair = |invalid: bool, switching: bool, rebuilding: bool| {
        plan_value(json!({
            "invalid": invalid,
            "switching": switching,
            "rebuilding": rebuilding
        }))["repair"].clone()
    };
    assert_eq!(repair(true, false, false), json!({"visible": true, "rebuildEnabled": true}));
    assert_eq!(repair(true, false, true), json!({"visible": true, "rebuildEnabled": false}));
    assert_eq!(repair(true, true, false), json!({"visible": false, "rebuildEnabled": false}));
    assert_eq!(repair(false, false, false), json!({"visible": false, "rebuildEnabled": false}));
    assert_eq!(repair(false, false, true), json!({"visible": false, "rebuildEnabled": false}));
}

#[test]
fn rebuilt_contract_installs_only_after_persistence_and_only_for_the_current_conversation() {
    let install = |saved: bool, target: Value, current: Value| {
        plan_value(json!({
            "saved": saved,
            "targetConversationId": target,
            "currentConversationId": current
        }))["installRebuilt"].clone()
    };
    assert_eq!(install(true, json!("c1"), json!("c1")), json!(true));
    assert_eq!(install(true, json!("c1"), json!("c2")), json!(false));
    assert_eq!(install(false, json!("c1"), json!("c1")), json!(false));
    assert_eq!(install(false, json!("c1"), json!("c2")), json!(false));
    // Defensive new-conversation path (no persisted target id yet).
    assert_eq!(install(true, Value::Null, Value::Null), json!(true));
}

#[test]
fn malformed_requests_and_unknown_contracts_are_rejected() {
    for raw in ["not json", "[]", "null", "42", "{}", r#"{"globalEnabled":"yes"}"#, r#"{"contract":"MAYBE"}"#] {
        if raw == "{}" {
            // An empty object is valid and resolves to all defaults.
            let value: Value = serde_json::from_str(&plan(raw).expect("defaults")).unwrap();
            assert_eq!(value["memoryContract"], json!("LEGACY"));
            assert_eq!(value["memoryAllowed"], json!(false));
            assert_eq!(value["memoryUi"]["reason"], json!("GLOBAL_OFF"));
            assert_eq!(value["injectionPlan"], json!("SKIP"));
            assert_eq!(value["repair"]["visible"], json!(false));
            assert_eq!(value["installRebuilt"], json!(false));
        } else {
            assert_eq!(plan(raw), None, "raw={raw}");
        }
    }
}
