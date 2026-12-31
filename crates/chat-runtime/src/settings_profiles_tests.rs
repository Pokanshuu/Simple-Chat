use super::*;

fn apply(prefs: &mut Map<String, Value>, plan_json: &str) {
    let value: Value = serde_json::from_str(plan_json).unwrap();
    for patch in value["patches"].as_array().unwrap() {
        let key = patch["key"].as_str().unwrap();
        match patch["value"].as_object().is_some() || patch["value"].is_array() {
            _ if patch["value"].is_null() => {
                prefs.remove(key);
            }
            _ => {
                prefs.insert(key.to_string(), patch["value"].clone());
            }
        }
    }
}

fn plan_for(op: &str, prefs: &Map<String, Value>, extra: Value) -> Option<String> {
    let mut request = json!({
        "op": op,
        "prefs": prefs,
        "legacyProfileName": "DeepSeek",
        "encryptedLegacyKey": "enc-legacy",
        "nowMillis": 1000
    });
    if let (Some(target), Some(source)) = (request.as_object_mut(), extra.as_object()) {
        for (key, value) in source {
            target.insert(key.clone(), value.clone());
        }
    }
    plan(&request.to_string())
}

fn prefs(json: Value) -> Map<String, Value> {
    json.as_object().cloned().unwrap_or_default()
}

#[test]
fn ensure_migrates_legacy_key_and_synthesizes_profile() {
    let mut state = prefs(
        json!({"provider_id":"CUSTOM","base_url":"https://gw.example","model_id":"m","api_key":"plain"}),
    );
    let plan_json = plan_for("ensure", &state, json!({})).unwrap();
    apply(&mut state, &plan_json);
    assert_eq!(state["api_key_enc"], json!("enc-legacy"));
    assert!(!state.contains_key("api_key"));
    assert_eq!(state["active_api_profile"], json!("legacy"));
    assert_eq!(
        state["api_profiles_v1"]
            .as_str()
            .unwrap()
            .contains("enc-legacy"),
        true
    );
    let profile = profile_get(
        &json!({"prefs":state,"legacyProfileName":"DeepSeek","id":"legacy"}).to_string(),
    )
    .unwrap();
    assert_eq!(
        serde_json::from_str::<Value>(&profile).unwrap()["providerId"],
        json!("CUSTOM")
    );
}

#[test]
fn select_create_copy_rename_provider_and_delete_update_registry() {
    let mut state = prefs(
        json!({"base_url":"https://api.deepseek.com","api_key_enc":"ds","model_id":"deepseek-flash"}),
    );
    let ensure = plan_for("ensure", &state, json!({})).unwrap();
    apply(&mut state, &ensure);
    let created = plan_for(
        "create",
        &state,
        json!({"name":" Work ","newProfileId":"p2","copyCurrent":true}),
    )
    .unwrap();
    apply(&mut state, &created);
    assert_eq!(state["active_api_profile"], json!("p2"));
    let p2 = serde_json::from_str::<Value>(state["api_profiles_v1"].as_str().unwrap()).unwrap();
    assert_eq!(p2.as_array().unwrap()[1]["name"], json!("Work"));
    assert_eq!(p2.as_array().unwrap()[1]["apiKeyEncrypted"], json!("ds"));

    let renamed = plan_for("rename", &state, json!({"id":"p2","name":"Renamed"})).unwrap();
    apply(&mut state, &renamed);
    let provider = plan_for("selectProvider", &state, json!({"providerId":"OPENCODE_GO","providerName":"OpenCode","providerBaseUrl":"https://opencode.ai/zen/go/v1","providerDefaultModel":"deepseek-v4-flash","newProfileId":"p3"})).unwrap();
    apply(&mut state, &provider);
    assert_eq!(state["active_api_profile"], json!("p3"));
    assert_eq!(state["provider_id"], json!("OPENCODE_GO"));

    let mut updated = serde_json::from_str::<Value>(
        &profile_get(&json!({"prefs":state,"legacyProfileName":"DeepSeek","id":"p3"}).to_string())
            .unwrap(),
    )
    .unwrap();
    updated["name"] = json!("Edited");
    updated["temperature"] = json!(0.3);
    let plan_update = plan_for(
        "update",
        &state,
        json!({"id":"p3","updatedProfile":updated}),
    )
    .unwrap();
    apply(&mut state, &plan_update);
    assert!((state["temperature"].as_f64().unwrap() - 0.3).abs() < 1e-5);

    let selected = plan_for("select", &state, json!({"id":"legacy"})).unwrap();
    apply(&mut state, &selected);
    assert_eq!(state["active_api_profile"], json!("legacy"));
    let deleted = plan_for("delete", &state, json!({"id":"legacy"})).unwrap();
    apply(&mut state, &deleted);
    assert_ne!(state["active_api_profile"], json!("legacy"));
}

#[test]
fn invalid_ops_fail_closed() {
    let state = prefs(json!({"api_profiles_v1":"[]"}));
    assert!(plan_for("ensure", &state, json!({})).is_none());
    let one = prefs(
        json!({"api_profiles_v1":"[{\"id\":\"a\",\"name\":\"A\",\"providerId\":\"CUSTOM\",\"baseUrl\":\"\",\"modelId\":\"\"}]","active_api_profile":"a"}),
    );
    assert!(plan_for("delete", &one, json!({"id":"a"})).is_none());
    assert!(plan_for("create", &one, json!({"name":"  ","newProfileId":"x"})).is_none());
    assert!(plan_for(
        "update",
        &one,
        json!({"id":"a","updatedProfile":{"id":"b"}})
    )
    .is_none());
    assert!(plan_for("bogus", &one, json!({})).is_none());
}

#[test]
fn legacy_seed_migration_only_keeps_onboarding_for_installs_with_settings() {
    let mut seed_only = Map::new();
    let seed_plan = plan_for("migrateLegacySeed", &seed_only, json!({})).unwrap();
    apply(&mut seed_only, &seed_plan);
    assert_eq!(seed_only["onboarding_complete"], json!(false));
    assert_eq!(seed_only["active_api_profile"], json!("legacy"));

    let mut existing = prefs(json!({"theme_mode":"DARK","onboarding_complete":true}));
    let existing_plan = plan_for("migrateLegacySeed", &existing, json!({})).unwrap();
    apply(&mut existing, &existing_plan);
    assert_eq!(existing["onboarding_complete"], json!(true));
    assert_eq!(existing["active_api_profile"], json!("legacy"));

    let mut declined = prefs(json!({"theme_mode":"DARK","onboarding_complete":false}));
    let declined_plan = plan_for("migrateLegacySeed", &declined, json!({})).unwrap();
    apply(&mut declined, &declined_plan);
    assert_eq!(declined["onboarding_complete"], json!(false));
    assert_eq!(declined["active_api_profile"], json!("legacy"));
}

#[test]
fn unique_profile_name_reuses_the_first_free_numbered_suffix() {
    let names = |values: &[&str]| values.iter().map(|value| value.to_string()).collect::<Vec<_>>();
    assert_eq!(
        unique_profile_name("新配置", &names(&["DeepSeek 官方", "Fixture tool profile"])),
        "新配置"
    );
    assert_eq!(unique_profile_name("New profile", &[]), "New profile");
    assert_eq!(
        unique_profile_name("新配置", &names(&["新配置", "DeepSeek 官方"])),
        "新配置 2"
    );
    // Only the first gap is reused: base 2 is free even though base 3 exists.
    assert_eq!(
        unique_profile_name("新配置", &names(&["新配置", "新配置 3"])),
        "新配置 2"
    );
    assert_eq!(
        unique_profile_name("新配置", &names(&["新配置", "新配置 2"])),
        "新配置 3"
    );
    assert_eq!(
        unique_profile_name("New profile", &names(&["New profile", "New profile 2", "New profile 3"])),
        "New profile 4"
    );
    // Surrounding whitespace hides neither side of a collision; a free base is trimmed.
    assert_eq!(unique_profile_name("新配置", &names(&["  新配置  "])), "新配置 2");
    assert_eq!(unique_profile_name("  新配置  ", &names(&["DeepSeek 官方"])), "新配置");
    // Whitespace-only base stays verbatim when that exact stem is untaken.
    assert_eq!(unique_profile_name("   ", &names(&["新配置"])), "   ");
    // A user-renamed suffix is an ordinary taken name.
    assert_eq!(
        unique_profile_name("新配置", &names(&["新配置", "新配置 2", "新配置 3"])),
        "新配置 4"
    );
}
