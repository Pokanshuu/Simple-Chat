use super::*;

fn message(role: &str, content: &str) -> Value {
    json!({"role": role, "content": content})
}

fn base(messages: Vec<Value>) -> Value {
    json!({
        "conversationId": "c1",
        "generatedFor": null,
        "streaming": false,
        "officialDeepSeekEndpoint": false,
        "apiStyle": "OPENAI",
        "messages": messages,
        "currentTitle": "新对话",
        "fallbackDefault": "新对话",
        "roleUserLabel": "用户",
        "roleAssistantLabel": "助手"
    })
}

fn generate(mut value: Value) -> Value {
    value["op"] = json!("generate");
    let raw = plan(&value.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

fn request(mut value: Value) -> bool {
    value["op"] = json!("request");
    plan(&value.to_string()).unwrap() == "true"
}

#[test]
fn request_gate_requires_one_unmodified_first_turn_and_one_attempt() {
    let base = base(vec![message("USER", "帮我写一段开头")]);
    assert!(request(base.clone()));

    let mut no_id = base.clone();
    no_id["conversationId"] = Value::Null;
    assert!(!request(no_id));

    let mut already = base.clone();
    already["generatedFor"] = json!("c1");
    assert!(!request(already));

    let mut two_users = base.clone();
    two_users["messages"] = json!([message("USER", "one"), message("USER", "two")]);
    assert!(!request(two_users));

    for current in [
        Value::Null,
        json!(""),
        json!("   "),
        json!("新对话"),
        json!("New chat"),
    ] {
        let mut value = base.clone();
        value["currentTitle"] = current;
        assert!(request(value));
    }

    let mut derived = base.clone();
    derived["currentTitle"] = json!("帮我写一段开头");
    assert!(request(derived));

    let mut custom = base.clone();
    custom["currentTitle"] = json!("灯塔与守夜人");
    assert!(!request(custom));

    let mut no_title = base;
    no_title["currentTitle"] = Value::Null;
    assert!(request(no_title));
}

#[test]
fn generation_is_available_on_every_route_and_skips_ineligible_turns_and_attempts() {
    let base = base(vec![
        message("USER", "帮我写一段开头"),
        message("ASSISTANT", "好的，这是开头。"),
    ]);
    assert_eq!(generate(base.clone())["action"], "generate");

    // 路由不再参与判定：官方端点与 Anthropic 协议（含两者叠加）都允许本地生成。
    // 旧 Kotlin 适配器仍会把这两个键发过来，serde 忽略它们（不设 deny_unknown_fields）。
    for (key, value) in [
        ("officialDeepSeekEndpoint", json!(true)),
        ("apiStyle", json!("ANTHROPIC")),
    ] {
        let mut input = base.clone();
        input[key] = value;
        assert_eq!(generate(input)["action"], "generate", "{key}");
    }
    let mut official_anthropic = base.clone();
    official_anthropic["officialDeepSeekEndpoint"] = json!(true);
    official_anthropic["apiStyle"] = json!("ANTHROPIC");
    assert_eq!(generate(official_anthropic)["action"], "generate");

    for (key, value) in [
        ("streaming", json!(true)),
        ("generatedFor", json!("c1")),
    ] {
        let mut input = base.clone();
        input[key] = value;
        assert_eq!(generate(input)["action"], "skip", "{key}");
    }

    let mut no_assistant = base.clone();
    no_assistant["messages"] = json!([message("USER", "帮我写一段开头")]);
    assert_eq!(generate(no_assistant)["action"], "skip");

    let mut blank_assistant = base.clone();
    blank_assistant["messages"] = json!([
        message("USER", "帮我写一段开头"),
        message("ASSISTANT", "   ")
    ]);
    assert_eq!(generate(blank_assistant)["action"], "skip");

    let mut two_users = base.clone();
    two_users["messages"] = json!([
        message("USER", "one"),
        message("USER", "two"),
        message("ASSISTANT", "reply")
    ]);
    assert_eq!(generate(two_users)["action"], "skip");

    let mut blank_user = base.clone();
    blank_user["messages"] = json!([message("USER", "   "), message("ASSISTANT", "reply")]);
    let plan = generate(blank_user);
    assert_eq!(plan["action"], "generate");
    assert_eq!(plan["fallback"], "新对话");
}

#[test]
fn customized_title_marks_attempt_without_generating() {
    let mut input = base(vec![
        message("USER", "帮我写一段开头"),
        message("ASSISTANT", "好的，这是开头。"),
    ]);
    input["currentTitle"] = json!("灯塔与守夜人");
    let plan = generate(input);
    assert_eq!(plan["action"], "mark");
    assert_eq!(plan["fallback"], "帮我写一段开头");
    assert_eq!(plan["material"], "");
}

#[test]
fn auto_or_derived_title_generates_with_bounded_material() {
    let mut input = base(vec![
        message("USER", &"用".repeat(700)),
        message("ASSISTANT", &"答".repeat(700)),
    ]);
    input["currentTitle"] = json!("New chat");
    let plan = generate(input);
    assert_eq!(plan["action"], "generate");
    let material = plan["material"].as_str().unwrap();
    let expected = format!("用户\n{}\n\n助手\n{}", "用".repeat(600), "答".repeat(600));
    assert_eq!(material, expected);
    assert_eq!(plan["fallback"], "用".repeat(20));
}

#[test]
fn material_uses_first_nonblank_assistant_and_first_line_fallback() {
    let mut input = base(vec![
        message("USER", "第一行标题\n第二行"),
        message("ASSISTANT", "  "),
        message("ASSISTANT", "第一条\n回复"),
        message("ASSISTANT", "第二条回复"),
    ]);
    input["currentTitle"] = json!("第一行标题");
    let plan = generate(input);
    assert_eq!(plan["action"], "generate");
    assert_eq!(plan["fallback"], "第一行标题");
    assert_eq!(
        plan["material"],
        "用户\n第一行标题\n第二行\n\n助手\n第一条\n回复"
    );
}

#[test]
fn material_never_splits_a_surrogate_pair_at_the_limit() {
    let mut text = "a".repeat(599);
    text.push('😀');
    let mut input = base(vec![message("USER", &text), message("ASSISTANT", "reply")]);
    input["currentTitle"] = json!("新对话");
    let plan = generate(input);
    let material = plan["material"].as_str().unwrap();
    assert!(material.starts_with(&format!("用户\n{}\n\n助手\nreply", "a".repeat(599))));
    assert!(!material.contains('\u{FFFD}'));
}

#[test]
fn plan_dispatches_ops_and_rejects_unknown_ops() {
    let mut base = base(vec![
        message("USER", "帮我写一段开头"),
        message("ASSISTANT", "reply"),
    ]);
    base["op"] = json!("request");
    assert_eq!(plan(&base.to_string()).unwrap(), "true");
    base["op"] = json!("other");
    assert!(plan(&base.to_string()).is_none());
    assert!(should_request_title("{}").is_some());
    assert!(plan("not json").is_none());
}

#[test]
fn blank_checks_follow_kotlin_whitespace_edges() {
    let mut nel = base(vec![
        message("USER", "帮我写一段开头"),
        message("ASSISTANT", "reply"),
    ]);
    nel["currentTitle"] = json!("\u{0085}");
    assert_eq!(generate(nel)["action"], "mark");

    let mut fs = base(vec![
        message("USER", "帮我写一段开头"),
        message("ASSISTANT", "\u{001C}"),
    ]);
    fs["currentTitle"] = json!("新对话");
    assert_eq!(generate(fs)["action"], "skip");
}
