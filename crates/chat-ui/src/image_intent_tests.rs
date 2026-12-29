use super::*;

fn intent_of(text: &str) -> Intent {
    image_generation_intent(text, false)
}

#[test]
fn creation_does_not_require_the_word_image() {
    for text in [
        "生成一个穿着24号球衣的黑人运动员，球衣是黄紫配色。",
        "生成一张科比布莱恩特的证件照。",
        "生成一张小猫的照片。",
        "Draw a picture of a cat",
        "Could you draw a rainy Hong Kong street?",
        "可以帮我画一幅雨夜街景吗？",
    ] {
        assert_eq!(intent_of(text), Intent::Create, "{text}");
    }
}

#[test]
fn contextual_edits_require_an_actual_reference() {
    for text in [
        "把它转化成。印象派。风格。",
        "把这张图的背景改成蓝色",
        "人物画错了，应该是科比",
        "再来一张",
        "Make this image brighter",
        "Turn it into an impressionist painting",
    ] {
        assert_eq!(image_generation_intent(text, true), Intent::Edit, "{text}");
        assert_eq!(intent_of(text), Intent::None, "{text}");
    }
}

#[test]
fn a_new_subject_after_regenerate_does_not_require_or_reuse_an_old_image() {
    for text in [
        "重新生成一张印象派风格的科比。",
        "重新生成一张印象派风格的篮球运动员",
    ] {
        assert_eq!(intent_of(text), Intent::Create, "{text}");
        assert_eq!(
            image_generation_intent(text, true),
            Intent::Create,
            "{text}"
        );
        assert!(is_explicit_image_request(text, Intent::Create), "{text}");
    }
    assert_eq!(
        image_generation_intent("重新生成这张照片", true),
        Intent::Edit
    );
    assert_eq!(image_generation_intent("重新生成一张", true), Intent::Edit);
}

#[test]
fn explicit_routing_does_not_treat_broad_candidates_or_capability_questions_as_commands() {
    let direct = |text: &str, has_reference: bool| {
        is_explicit_image_request(text, image_generation_intent(text, has_reference))
    };
    let edit = "可以把那张照片变成印象派风格的吗？";
    assert!(direct(edit, true));
    assert!(!direct(edit, false));
    assert!(!direct("你可以生成图片吗？", true));
    assert!(!direct("生成一个穿着24号球衣的运动员", true));
    assert!(!direct("重新生成一张表格", true));
    assert!(!direct("把它改成蓝色", true));
}

#[test]
fn capability_questions_do_not_generate_even_with_an_earlier_image() {
    for text in [
        "你可以生成图片吗？",
        "你怎么不能生成图片了？",
        "请问你能画图吗？",
        "Can you generate an image?",
    ] {
        assert_eq!(
            image_generation_intent(text, true),
            Intent::Capability,
            "{text}"
        );
    }
}

#[test]
fn unrelated_turns_never_expose_the_image_tool() {
    assert!(!should_offer_image_tool(true, Intent::None));
    assert!(!should_offer_image_tool(true, Intent::Capability));
    assert!(should_offer_image_tool(true, Intent::Create));
    assert!(should_offer_image_tool(true, Intent::Edit));
    assert!(!should_offer_image_tool(false, Intent::Create));
}

#[test]
fn discussion_and_non_image_outputs_stay_in_chat() {
    for text in [
        "具体劳动反映人与自然的关系，抽象劳动反映商品生产者的社会关系",
        "请解释刚才图片里的构图",
        "Explain the image we generated earlier",
        "Who asked you to generate an image?",
        "不要生成图片，解释这个概念就好",
        "生成一个 Python 程序，用来处理图片",
        "生成一个处理图片的函数",
        "生成一个图片提示词",
        "画一张图，不用生成图片，只给提示词",
        "Create an image prompt",
        "Could you explain how to generate an image?",
    ] {
        assert_eq!(image_generation_intent(text, true), Intent::None, "{text}");
    }
}

#[test]
fn only_an_unambiguous_visual_deliverable_can_require_a_tool() {
    assert!(is_definite_image_creation("生成一张科比布莱恩特的证件照。"));
    assert!(!is_definite_image_creation("生成一个穿着24号球衣的运动员"));
    assert!(!is_definite_image_creation("你可以生成图片吗？"));
    assert!(!is_definite_image_creation("制作一个可生成图片的程序"));
}

#[test]
fn visual_questions_are_distinct_from_generation_and_unrelated_talk() {
    let follow_up = "请解释刚才生成的图片里的构图";
    assert!(mentions_recent_generated_image(follow_up));
    assert_eq!(image_generation_intent(follow_up, true), Intent::None);
    assert!(!mentions_recent_generated_image("解释一下抽象劳动"));
}

#[test]
fn guardrails_and_plan_ops_are_accessible_through_json() {
    assert!(blocks_execution("   "));
    assert!(blocks_execution("不要生成图片，解释这个概念就好"));
    assert!(!blocks_execution("帮我生成一张图片"));
    assert!(requests_contextual_image_edit("把这张图的背景改成蓝色"));

    let raw = plan(r#"{"op":"analyze","text":"帮我生成一张图片"}"#).unwrap();
    let value: Value = serde_json::from_str(&raw).unwrap();
    assert_eq!(value["intent"], "CREATE");
    assert_eq!(value["blocksExecution"], false);
    assert_eq!(value["definiteCreation"], true);
    assert_eq!(value["recentImage"], false);

    let raw = plan(r#"{"op":"explicit","text":"重新生成这张照片","intent":"EDIT"}"#).unwrap();
    assert_eq!(raw, "true");
    let raw = plan(r#"{"op":"shouldOffer","imageRouteAvailable":true,"intent":"CREATE"}"#).unwrap();
    assert_eq!(raw, "true");
    let raw =
        plan(r#"{"op":"shouldOffer","imageRouteAvailable":false,"intent":"CREATE"}"#).unwrap();
    assert_eq!(raw, "false");
    assert!(plan(r#"{"op":"explicit","text":"x","intent":"BOGUS"}"#).is_none());
    assert!(plan(r#"{"op":"analyze","text":"x","intent":"BOGUS"}"#).is_some());
    assert!(plan(r#"{"op":"other","text":"x"}"#).is_none());
}

#[test]
fn java_compatible_word_and_space_boundaries_are_preserved() {
    // Kotlin's `\b`/`\s` were ASCII-only: adjacent Chinese characters still form a
    // boundary around English commands, while U+3000 is not whitespace.
    assert_eq!(intent_of("请generate a prompt"), Intent::None);
    assert!(mentions_recent_generated_image("把this image改成蓝色"));
    assert_eq!(intent_of("生成\u{3000}一张画"), Intent::None);
    assert_eq!(intent_of("生成 一张画"), Intent::Create);
}
