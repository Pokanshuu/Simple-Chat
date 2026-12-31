use super::*;
use serde_json::{json, Value};

fn labels() -> Value {
    json!({
        "empty": "（无内容）",
        "attachments": "（附件 {count}）",
        "image": "（图片）",
        "file": "（文件·{name}）"
    })
}

fn no_labels() -> Value {
    json!({"empty": "", "attachments": "", "image": "", "file": ""})
}

fn msg(id: &str, role: &str, content: &str, hidden: bool, attachments: Value) -> Value {
    json!({
        "id": id,
        "role": role,
        "content": content,
        "deletedNavigation": hidden,
        "attachments": attachments
    })
}

fn user(id: &str, content: &str) -> Value {
    msg(id, "USER", content, false, json!([]))
}

fn assistant(id: &str, content: &str) -> Value {
    msg(id, "ASSISTANT", content, false, json!([]))
}

fn image(name: &str) -> Value {
    json!({"isImage": true, "name": name})
}

fn file(name: &str) -> Value {
    json!({"isImage": false, "name": name})
}

fn run_json(messages: Vec<Value>, favorites: &[&str], labels_value: Value) -> Vec<Value> {
    let request = json!({
        "messages": messages,
        "favoriteIds": favorites,
        "labels": labels_value,
    });
    let raw = entries_response(&request.to_string()).expect("entries response");
    let value: Value = serde_json::from_str(&raw).unwrap();
    value["entries"].as_array().cloned().unwrap()
}

fn run(messages: Vec<Value>, favorites: &[&str]) -> Vec<Value> {
    run_json(messages, favorites, labels())
}

fn preview_of(message: Value) -> String {
    let mut message = message;
    message["role"] = json!("USER");
    run(vec![message], &[])[0]["preview"]
        .as_str()
        .unwrap()
        .to_string()
}

fn preview_body_of(body: &str) -> String {
    run_json(
        vec![msg("u", "USER", body, false, json!([]))],
        &[],
        no_labels(),
    )[0]["preview"]
        .as_str()
        .unwrap()
        .to_string()
}

fn entry(id: &str, index: usize, preview: &str, favorited: bool) -> Value {
    json!({"id": id, "index": index, "preview": preview, "favorited": favorited})
}

// ---------------------------------------------------------------------------
// Preview text — old Rust/Kotlin tests 1..12
// ---------------------------------------------------------------------------

#[test]
fn body_text_wins_over_attachments_and_is_trimmed() {
    let message = msg(
        "u",
        "USER",
        "  看这张  ",
        false,
        json!([image("a.png"), file("设定.md")]),
    );
    assert_eq!(preview_of(message), "看这张");
    assert_eq!(
        preview_of(msg("u", "USER", "body", false, json!([image("a.png")]))),
        "body"
    );
}

#[test]
fn a_single_image_uses_the_image_label() {
    assert_eq!(
        preview_of(msg("u", "USER", "", false, json!([image("a.png")]))),
        "（图片）"
    );
    assert_eq!(
        preview_of(msg("u", "USER", "", false, json!([image("photo.jpg")]))),
        "（图片）"
    );
}

#[test]
fn several_attachments_use_the_count_template_for_any_mix() {
    assert_eq!(
        preview_of(msg(
            "u",
            "USER",
            "",
            false,
            json!([image("a.png"), file("a.md")])
        )),
        "（附件 2）"
    );
    assert_eq!(
        preview_of(msg(
            "u",
            "USER",
            "",
            false,
            json!([image("a.png"), file("a.md"), file("b.md")])
        )),
        "（附件 3）"
    );
    assert_eq!(
        preview_of(msg(
            "u",
            "USER",
            "",
            false,
            json!([file("a.md"), file("b.md"), file("c.md"), file("d.md")])
        )),
        "（附件 4）"
    );
}

#[test]
fn a_single_file_uses_the_file_template_with_its_name() {
    assert_eq!(
        preview_of(msg("u", "USER", "", false, json!([file("设定.md")]))),
        "（文件·设定.md）"
    );
    assert_eq!(
        preview_of(msg("u", "USER", "", false, json!([file("")]))),
        "（文件·）"
    );
}

#[test]
fn empty_message_uses_the_empty_label() {
    assert_eq!(preview_of(user("u", "")), "（无内容）");
}

#[test]
fn blank_body_falls_back_to_the_attachments_or_empty_label() {
    let blank = "   \n\t ";
    assert_eq!(preview_of(user("u", blank)), "（无内容）");
    assert_eq!(
        preview_of(msg("u", "USER", blank, false, json!([image("a.png")]))),
        "（图片）"
    );
    assert_eq!(
        preview_of(msg("u", "USER", blank, false, json!([file("设定.md")]))),
        "（文件·设定.md）"
    );
    assert_eq!(
        preview_of(msg(
            "u",
            "USER",
            blank,
            false,
            json!([image("a.png"), file("设定.md")])
        )),
        "（附件 2）"
    );
}

#[test]
fn multiline_body_keeps_inner_lines_and_whitespace() {
    assert_eq!(
        preview_of(user("u", "\n  first line\n\nsecond line  \n")),
        "first line\n\nsecond line"
    );
    assert_eq!(
        preview_of(user("u", "\t a \t b \r\n c \u{3000}")),
        "a \t b \r\n c"
    );
}

#[test]
fn body_is_taken_to_240_utf16_units_before_trimming() {
    assert_eq!(preview_of(user("u", &"a".repeat(300))), "a".repeat(240));
    assert_eq!(preview_of(user("u", &"a".repeat(240))), "a".repeat(240));
    assert_eq!(preview_of(user("u", &"a".repeat(239))), "a".repeat(239));
    let leading = format!("  {}", "a".repeat(300));
    assert_eq!(preview_of(user("u", &leading)), "a".repeat(238));
    let trailing = format!("{} x", "a".repeat(239));
    assert_eq!(preview_of(user("u", &trailing)), "a".repeat(239));
    let blank_window = format!("{}later body", " ".repeat(240));
    assert_eq!(preview_of(user("u", &blank_window)), "（无内容）");
    let wide_blank = format!("{}later", "\u{3000}".repeat(240));
    assert_eq!(preview_of(user("u", &wide_blank)), "（无内容）");
    let survives = format!("{}x{}", " ".repeat(239), " ".repeat(50));
    assert_eq!(preview_of(user("u", &survives)), "x");
}

#[test]
fn supplementary_characters_count_as_two_utf16_units() {
    let emoji = "😀";
    assert_eq!(emoji.encode_utf16().count(), 2);
    let exactly = emoji.repeat(120);
    assert_eq!(exactly.encode_utf16().count(), 240);
    assert_eq!(preview_of(user("u", &exactly)), exactly);
    let with_tail = format!("{exactly}tail");
    assert_eq!(preview_of(user("u", &with_tail)), exactly);
    let mixed = format!("{}😀tail", "a".repeat(238));
    assert_eq!(preview_of(user("u", &mixed)), format!("{}😀", "a".repeat(238)));
    // Cut inside a surrogate pair → U+FFFD (old Rust from_utf16_lossy boundary).
    let cut = format!("{}😀", "a".repeat(239));
    assert_eq!(
        preview_of(user("u", &cut)),
        format!("{}\u{FFFD}", "a".repeat(239))
    );
    assert_eq!(preview_body_of(&cut), format!("{}\u{FFFD}", "a".repeat(239)));
}

fn expected_kotlin_whitespace(code: u32) -> bool {
    matches!(
        code,
        0x0009..=0x000D
            | 0x001C..=0x001F
            | 0x0020
            | 0x00A0
            | 0x1680
            | 0x2000..=0x200A
            | 0x2028
            | 0x2029
            | 0x202F
            | 0x205F
            | 0x3000
    )
}

#[test]
fn trimming_uses_the_exact_kotlin_whitespace_set_for_every_bmp_scalar() {
    let mut checked = 0usize;
    for code in 0u32..=0xFFFF {
        if (0xD800..=0xDFFF).contains(&code) {
            continue;
        }
        let Some(ch) = char::from_u32(code) else {
            continue;
        };
        let body = format!("{ch}x{ch}");
        let expected = if expected_kotlin_whitespace(code) {
            "x".to_string()
        } else {
            body.clone()
        };
        assert_eq!(preview_body(&body), expected, "U+{code:04X}");
        checked += 1;
    }
    assert_eq!(checked, 0x10000 - 0x800);

    // Kotlin does *not* trim these: NEL, Mongolian vowel separator, ZWSP,
    // word joiner, BOM.
    for ch in ['\u{0085}', '\u{180E}', '\u{200B}', '\u{2060}', '\u{FEFF}'] {
        let body = format!("{ch}x{ch}");
        assert_eq!(preview_body(&body), body, "U+{:04X}", ch as u32);
    }
    for ch in [
        '\u{0009}', '\u{000D}', '\u{001C}', '\u{001F}', '\u{0020}', '\u{00A0}', '\u{1680}',
        '\u{2007}', '\u{202F}', '\u{3000}',
    ] {
        assert!(
            preview_body(&ch.to_string().repeat(5)).is_empty(),
            "U+{:04X}",
            ch as u32
        );
    }
}

#[test]
fn localized_templates_replace_every_count_and_name_placeholder() {
    let labels_value = json!({
        "empty": "(no content)",
        "attachments": "({count} attachments, total {count})",
        "image": "(image)",
        "file": "[{name}] / {name}"
    });
    let messages = vec![
        msg("u1", "USER", "", false, json!([image("a.png")])),
        msg(
            "u2",
            "USER",
            "",
            false,
            json!([image("a.png"), file("b.md"), file("c.md")]),
        ),
        msg("u3", "USER", "", false, json!([file("设定.md")])),
        user("u4", "   "),
    ];
    let got = run_json(messages, &[], labels_value);
    let previews: Vec<&str> = got
        .iter()
        .map(|entry| entry["preview"].as_str().unwrap())
        .collect();
    assert_eq!(
        previews,
        vec![
            "(image)",
            "(3 attachments, total 3)",
            "[设定.md] / 设定.md",
            "(no content)"
        ]
    );
}

#[test]
fn label_check_is_exact_for_reserved_placeholders_and_never_recursive() {
    assert_eq!(
        preview_of(msg("u", "USER", "", false, json!([file("{count}")]))),
        "（文件·{count}）"
    );
    assert_eq!(
        preview_of(msg("u", "USER", "", false, json!([file("{name}")]))),
        "（文件·{name}）"
    );
    assert_eq!(
        preview_of(msg("u", "USER", "", false, json!([file("{name}{count}")]))),
        "（文件·{name}{count}）"
    );

    let fixed = json!({
        "empty": "{count} / {name}",
        "attachments": "有附件",
        "image": "{name}",
        "file": "文件"
    });
    let messages = vec![
        user("u1", ""),
        msg("u2", "USER", "", false, json!([image("i")])),
        msg("u3", "USER", "", false, json!([image("i"), file("f")])),
        msg("u4", "USER", "", false, json!([file("n")])),
    ];
    let got = run_json(messages, &[], fixed);
    let previews: Vec<&str> = got
        .iter()
        .map(|entry| entry["preview"].as_str().unwrap())
        .collect();
    assert_eq!(
        previews,
        vec!["{count} / {name}", "{name}", "有附件", "文件"]
    );
}

// ---------------------------------------------------------------------------
// Outline / favouriting tests 13..28
// ---------------------------------------------------------------------------

#[test]
fn only_user_messages_are_listed_with_their_input_index() {
    let got = run(
        vec![
            assistant("a0", "leading reply"),
            user("u1", "一"),
            assistant("a1", "回"),
            user("u2", "二"),
        ],
        &[],
    );
    assert_eq!(
        got,
        vec![entry("u1", 1, "一", false), entry("u2", 3, "二", false)]
    );
}

#[test]
fn deleted_navigation_user_messages_are_not_listed() {
    let got = run(
        vec![
            msg("u1", "USER", "hidden prompt", true, json!([])),
            user("u2", "visible"),
            msg("a2", "ASSISTANT", "hidden reply", true, json!([])),
        ],
        &["u1", "a2"],
    );
    assert_eq!(got, vec![entry("u2", 1, "visible", false)]);
}

#[test]
fn a_favorited_user_message_marks_its_own_chapter() {
    let got = run(
        vec![
            user("u1", "第一问"),
            assistant("a1", "回"),
            user("u2", "第二问"),
        ],
        &["u2"],
    );
    assert_eq!(
        got.iter().map(|e| e["favorited"].clone()).collect::<Vec<_>>(),
        vec![json!(false), json!(true)]
    );
}

#[test]
fn a_favorited_assistant_marks_the_nearest_preceding_user_chapter() {
    let got = run(
        vec![
            user("u1", "第一问"),
            assistant("a1", "第一答"),
            user("u2", "第二问"),
            assistant("a2", "第二答"),
        ],
        &["a2"],
    );
    assert_eq!(
        got,
        vec![
            entry("u1", 0, "第一问", false),
            entry("u2", 2, "第二问", true)
        ]
    );
}

#[test]
fn index_zero_can_be_favorited() {
    let messages = vec![user("u1", "first"), assistant("a1", "reply")];
    assert_eq!(
        run(messages.clone(), &["u1"]),
        vec![entry("u1", 0, "first", true)]
    );
    assert_eq!(
        run(messages, &["a1"]),
        vec![entry("u1", 0, "first", true)]
    );
}

#[test]
fn assistant_before_the_first_user_is_not_attributed() {
    let got = run(
        vec![assistant("a0", "orphan"), user("u1", "first")],
        &["a0"],
    );
    assert_eq!(got, vec![entry("u1", 1, "first", false)]);
}

#[test]
fn consecutive_favorited_assistants_all_mark_the_same_chapter() {
    let got = run(
        vec![
            user("u1", "q1"),
            assistant("a1", "r1"),
            assistant("a2", "r2"),
            assistant("a3", "r3"),
            user("u2", "q2"),
            assistant("a4", "r4"),
        ],
        &["a2", "a3"],
    );
    assert_eq!(
        got,
        vec![entry("u1", 0, "q1", true), entry("u2", 4, "q2", false)]
    );
}

#[test]
fn a_deleted_user_message_breaks_attribution_for_replies_after_it() {
    let got = run(
        vec![
            user("u1", "q1"),
            msg("hidden", "USER", "deleted follow-up", true, json!([])),
            assistant("a1", "reply to deleted prompt"),
            user("u2", "q2"),
        ],
        &["a1", "hidden"],
    );
    assert_eq!(
        got,
        vec![entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)]
    );
}

#[test]
fn a_favorited_hidden_user_neither_lists_nor_marks_the_previous_chapter() {
    let got = run(
        vec![
            user("u1", "q1"),
            assistant("a1", "r1"),
            msg("hidden", "USER", "deleted", true, json!([])),
            user("u2", "q2"),
        ],
        &["hidden"],
    );
    assert_eq!(
        got,
        vec![entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)]
    );
}

#[test]
fn hidden_assistant_messages_do_not_attribute_their_star() {
    let got = run(
        vec![
            user("u1", "q1"),
            msg("a1", "ASSISTANT", "deleted reply", true, json!([])),
            assistant("a2", "visible reply"),
            user("u2", "q2"),
        ],
        &["a1"],
    );
    assert_eq!(
        got,
        vec![entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)]
    );
}

#[test]
fn a_favorite_between_two_user_messages_belongs_to_the_earlier_one() {
    let got = run(
        vec![
            user("u1", "q1"),
            assistant("a1", "r1"),
            user("u2", "q2"),
            user("u3", "q3"),
            assistant("a2", "r2"),
        ],
        &["a1"],
    );
    assert_eq!(
        got,
        vec![
            entry("u1", 0, "q1", true),
            entry("u2", 2, "q2", false),
            entry("u3", 3, "q3", false)
        ]
    );
}

#[test]
fn favorite_ids_that_match_no_message_are_ignored() {
    let got = run(
        vec![user("u1", "q1"), assistant("a1", "r1")],
        &["missing", "u1", "u1"],
    );
    assert_eq!(got, vec![entry("u1", 0, "q1", true)]);
}

#[test]
fn only_the_exact_role_user_is_a_chapter() {
    let lower = msg("lower", "user", "lowercase user", false, json!([]));
    let system = msg("sys", "SYSTEM", "system", false, json!([]));
    let empty_role = msg("empty", "", "empty role", false, json!([]));
    let got = run(
        vec![
            lower,
            user("u1", "real"),
            system,
            assistant("a1", "real reply"),
            empty_role,
        ],
        &["lower", "sys", "empty", "a1"],
    );
    assert_eq!(got, vec![entry("u1", 1, "real", true)]);
}

#[test]
fn empty_and_assistant_only_conversations_yield_no_entries() {
    assert!(run(vec![], &["u1"]).is_empty());
    assert!(run(
        vec![assistant("a1", "r1"), assistant("a2", "r2")],
        &["a1", "a2"]
    )
    .is_empty());
}

#[test]
fn preview_ignores_attachment_order_for_section_derivation() {
    let got = run(
        vec![
            msg("u1", "USER", "q1", false, json!([image("a.png")])),
            msg("a1", "ASSISTANT", "r1", false, json!([file("r.md")])),
            msg(
                "u2",
                "USER",
                "",
                false,
                json!([image("a.png"), file("b.md")]),
            ),
        ],
        &["a1"],
    );
    assert_eq!(
        got,
        vec![entry("u1", 0, "q1", true), entry("u2", 2, "（附件 2）", false)]
    );
}

#[test]
fn duplicate_ids_are_kept_as_separate_entries_and_favorite_is_membership() {
    let messages = vec![
        user("dup", "first"),
        assistant("a1", "reply"),
        user("dup", "second"),
        user("dup", ""),
    ];
    let got = run(messages, &["dup", "dup", "ghost"]);
    assert_eq!(
        got,
        vec![
            entry("dup", 0, "first", true),
            entry("dup", 2, "second", true),
            entry("dup", 3, "（无内容）", true)
        ]
    );
    // Favorites are membership and order-insensitive: the assistant `a1`
    // stars its user chapter whether the set lists it first or last.
    let again = run(
        vec![user("dup", "first"), assistant("a1", "reply"), user("dup", "second")],
        &["ghost", "a1"],
    );
    assert_eq!(
        again,
        vec![entry("dup", 0, "first", true), entry("dup", 2, "second", false)]
    );
    let reversed = run(
        vec![user("dup", "first"), assistant("a1", "reply"), user("dup", "second")],
        &["a1", "ghost"],
    );
    assert_eq!(reversed, again);
}

#[test]
fn empty_request_and_order_of_favorites_do_not_change_entries() {
    let request = json!({"messages": [], "favoriteIds": ["ghost"], "labels": no_labels()});
    assert_eq!(
        entries_response(&request.to_string()).unwrap(),
        r#"{"entries":[]}"#
    );

    let messages = vec![
        user("u1", "一"),
        assistant("a1", "回"),
        user("u2", "二"),
        assistant("a2", "答"),
    ];
    let first = run(messages.clone(), &["u2", "a1"]);
    let second = run(messages, &["a1", "u2", "a1"]);
    assert_eq!(first, second);
}

#[test]
fn exhaustive_four_message_conversations_match_the_legacy_attribution_oracle() {
    fn oracle(rows: &[OutlineRow]) -> Vec<(usize, bool)> {
        let mut expected = Vec::new();
        for (index, row) in rows.iter().enumerate() {
            if !row.heading || row.hidden {
                continue;
            }
            let mut favorited = row.starred;
            for next in rows.iter().skip(index + 1) {
                if next.heading {
                    break;
                }
                if !next.hidden && next.starred {
                    favorited = true;
                }
            }
            expected.push((index, favorited));
        }
        expected
    }

    let mut checked = 0usize;
    for mask in 0u32..(1 << 12) {
        let mut messages = Vec::with_capacity(4);
        let mut rows = Vec::with_capacity(4);
        let mut favorites = Vec::new();
        for index in 0..4u32 {
            let bits = (mask >> (index * 3)) & 0b111;
            let is_user = bits & 1 != 0;
            let hidden = bits & 2 != 0;
            let starred = bits & 4 != 0;
            let id = format!("m{index}");
            messages.push(msg(
                &id,
                if is_user { "USER" } else { "ASSISTANT" },
                &format!("body {index}"),
                hidden,
                json!([]),
            ));
            rows.push(OutlineRow {
                heading: is_user,
                hidden,
                starred,
            });
            if starred {
                favorites.push(id);
            }
        }
        let expected: Vec<Value> = oracle(&rows)
            .into_iter()
            .map(|(index, favorited)| {
                entry(&format!("m{index}"), index, &format!("body {index}"), favorited)
            })
            .collect();
        let favorites_refs: Vec<&str> = favorites.iter().map(String::as_str).collect();
        let got = run(messages, &favorites_refs);
        assert_eq!(got, expected, "mask {mask:012b}");
        checked += 1;
    }
    assert_eq!(checked, 4096);
}

#[test]
fn long_conversation_keeps_exact_original_indices() {
    let mut messages = Vec::with_capacity(20_000);
    for index in 0..20_000 {
        messages.push(if index % 2 == 0 {
            user(&format!("id{index}"), &format!("row{index}"))
        } else {
            assistant(&format!("id{index}"), &format!("row{index}"))
        });
    }
    let got = run(messages, &["id19999"]);
    assert_eq!(got.len(), 10_000);
    assert_eq!(
        got.last().unwrap(),
        &entry("id19998", 19_998, "row19998", true)
    );
}

// ---------------------------------------------------------------------------
// Outline projection
// ---------------------------------------------------------------------------

#[test]
fn outline_trailing_stars_belong_to_nearest_heading() {
    let question = OutlineRow {
        heading: true,
        hidden: false,
        starred: false,
    };
    let answer = OutlineRow {
        heading: false,
        hidden: false,
        starred: true,
    };
    assert_eq!(
        outline_sections(&[answer, question, question, answer, answer, question]),
        vec![
            OutlineSection {
                index: 1,
                starred: false
            },
            OutlineSection {
                index: 2,
                starred: true
            },
            OutlineSection {
                index: 5,
                starred: false
            }
        ]
    );
    assert!(outline_sections(&[answer]).is_empty());
}

#[test]
fn outline_invisible_headings_are_boundaries_not_jump_targets() {
    let question = OutlineRow {
        heading: true,
        hidden: false,
        starred: false,
    };
    let answer = OutlineRow {
        heading: false,
        hidden: false,
        starred: true,
    };
    assert_eq!(
        outline_sections(&[
            question,
            OutlineRow {
                heading: true,
                hidden: true,
                starred: false
            },
            answer,
            OutlineRow {
                heading: true,
                hidden: false,
                starred: true
            },
        ]),
        vec![
            OutlineSection {
                index: 0,
                starred: false
            },
            OutlineSection {
                index: 3,
                starred: true
            }
        ]
    );
}

#[test]
fn outline_wire_contract_and_strict_input() {
    let rows = json!([
        {"heading": false, "hidden": false, "starred": true},
        {"heading": true, "hidden": false, "starred": false},
        {"heading": false, "hidden": false, "starred": true},
        {"heading": true, "hidden": true, "starred": false},
        {"heading": true, "hidden": false, "starred": false},
        {"heading": false, "hidden": false, "starred": true, "extra": 1}
    ]);
    assert_eq!(
        outline_response(&rows.to_string()).unwrap(),
        r#"[{"index":1,"starred":true},{"index":4,"starred":true}]"#
    );
    assert_eq!(outline_response("[]").unwrap(), "[]");
    for bad in [
        "",
        "not json",
        "{}",
        "null",
        "[true]",
        r#"[{"heading":true}]"#,
        r#"[{"heading":true,"hidden":false,"starred":false,"heading":"x"}]"#,
        r#"[{"heading":1,"hidden":false,"starred":false}]"#,
        r#"[{"heading":true,"hidden":"no","starred":false}]"#,
    ] {
        assert!(outline_response(bad).is_none(), "expected None for {bad}");
    }
}

// ---------------------------------------------------------------------------
// Wire strictness / exact bytes
// ---------------------------------------------------------------------------

#[test]
fn response_json_matches_exact_wire_field_order_and_format() {
    let request = json!({
        "messages": [
            {"id": "u1", "role": "USER", "content": "  第一问  ", "deletedNavigation": false, "attachments": []},
            {"id": "a1", "role": "ASSISTANT", "content": "reply", "deletedNavigation": false, "attachments": []},
            {"id": "u2", "role": "USER", "content": "", "deletedNavigation": false, "attachments": [{"isImage": false, "name": "设定.md"}]}
        ],
        "favoriteIds": ["a1"],
        "labels": labels()
    });
    assert_eq!(
        entries_response(&request.to_string()).unwrap(),
        r#"{"entries":[{"id":"u1","index":0,"preview":"第一问","favorited":true},{"id":"u2","index":2,"preview":"（文件·设定.md）","favorited":false}]}"#
    );
}

#[test]
fn malformed_requests_are_rejected_strictly_and_unknown_fields_are_ignored() {
    let labels_json = r#"{"empty":"","attachments":"","image":"","file":""}"#;
    let bad = [
        "".to_string(),
        "   ".into(),
        "not json".into(),
        "{}".into(),
        "[]".into(),
        "null".into(),
        r#"{"messages":[],"favoriteIds":[]}"#.into(),
        r#"{"messages":[],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":""}}"#.into(),
        format!(r#"{{"messages":[{{"id":"u","role":"USER","content":"","deletedNavigation":false}}],"favoriteIds":[],"labels":{labels_json}}}"#),
        format!(r#"{{"messages":[{{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{{"name":"a"}}]}}],"favoriteIds":[],"labels":{labels_json}}}"#),
        format!(r#"{{"messages":"nope","favoriteIds":[],"labels":{labels_json}}}"#),
        format!(r#"{{"messages":[],"favoriteIds":"u1","labels":{labels_json}}}"#),
        r#"{"messages":[],"favoriteIds":[],"labels":{"empty":1,"attachments":"","image":"","file":""}}"#.into(),
        format!(r#"{{"messages":[{{"id":"u","role":"USER","content":5,"deletedNavigation":false,"attachments":[]}}],"favoriteIds":[],"labels":{labels_json}}}"#),
        format!(r#"{{"messages":[{{"id":"u","role":"USER","content":"","deletedNavigation":"false","attachments":[]}}],"favoriteIds":[],"labels":{labels_json}}}"#),
        format!(r#"{{"messages":[{{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{{"isImage":"true","name":"a"}}]}}],"favoriteIds":[],"labels":{labels_json}}}"#),
        format!(r#"{{"messages":[{{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[]}}],"favoriteIds":[1],"labels":{labels_json}}}"#),
        r#"{"messages":[],"favoriteIds":[],"labels":"nope"}"#.into(),
        // Root array (even if positionally shaped) must be rejected.
        format!(r#"[[],[],{labels_json}]"#),
    ];
    for raw in &bad {
        assert!(
            entries_response(raw).is_none(),
            "expected None for {raw}"
        );
    }

    // Empty input is valid; unknown fields at every level are ignored.
    let request = json!({
        "future": true,
        "messages": [{
            "id": "u1", "role": "USER", "content": "hi", "deletedNavigation": false,
            "attachments": [{"isImage": false, "name": "a.txt", "future": 1}],
            "extra": {"x": 1}
        }],
        "favoriteIds": ["u1", "ghost"],
        "labels": {"empty": "E", "attachments": "A {count}", "image": "I", "file": "F {name}", "extra": 1}
    });
    let raw = entries_response(&request.to_string()).unwrap();
    assert_eq!(
        raw,
        r#"{"entries":[{"id":"u1","index":0,"preview":"hi","favorited":true}]}"#
    );

    let empty = json!({"messages": [], "favoriteIds": ["ghost"], "labels": no_labels()});
    assert_eq!(entries_response(&empty.to_string()).unwrap(), r#"{"entries":[]}"#);
}
