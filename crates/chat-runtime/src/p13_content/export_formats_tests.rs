use super::*;
use serde_json::{json, Value};

// ── Shared fixtures ──────────────────────────────────────────────────────────

fn zh_labels() -> MarkdownLabels {
    MarkdownLabels {
        unknown_model: "未知模型".into(),
        meta_template: "共 %1$d 条 · 导出于 %2$s".into(),
        scope_note: "仅含当前分支、当前选中版本的正文，不含思考内容".into(),
        role_me: "我".into(),
        role_ai: "AI".into(),
        image_template: "🖼 图片附件：%1$s（%2$d×%3$d，正文导出版不含图片数据）".into(),
        attachment_template: "附件：%1$s".into(),
    }
}

fn en_labels() -> MarkdownLabels {
    MarkdownLabels {
        unknown_model: "Unknown model".into(),
        meta_template: "%1$d messages · exported %2$s".into(),
        scope_note: "Current branch and active versions only; thinking content excluded".into(),
        role_me: "Me".into(),
        role_ai: "AI".into(),
        image_template: "🖼 Image attachment: %1$s (%2$d×%3$d, image data not included in the text export)".into(),
        attachment_template: "Attachment: %1$s".into(),
    }
}

const GOLDEN_MANIFEST: &str = r#"{"export_format_version":3}"#;
const GOLDEN_INDEX: &str = r#"[{"id":"2cef75be-a622-3aed-b6ac-ba228005ce6b","title":"兼容导出","pinned":false,"inserted_at":"2023-11-14T22:13:20Z","updated_at":"2023-11-14T22:13:20.200Z","message_count":3}]"#;
const GOLDEN_SESSION: &str = r#"{"id":"2cef75be-a622-3aed-b6ac-ba228005ce6b","title":"兼容导出","pinned":false,"current_message_id":3,"inserted_at":"2023-11-14T22:13:20Z","updated_at":"2023-11-14T22:13:20.200Z","messages":[{"id":1,"parent_id":null,"role":"USER","status":"FINISHED","thinking_enabled":false,"search_enabled":false,"accumulated_token_usage":0,"inserted_at":"2023-11-14T22:13:20Z","fragments":[{"type":"FILE","files":[{"id":"3f1bcc0d-a2ee-3a30-8126-e876706a8271","file_name":"测试.png","file_size":68,"token_usage":null,"inserted_at":"2023-11-14T22:13:20Z","export_path":"chat_sessions/2cef75be-a622-3aed-b6ac-ba228005ce6b_files/3f1bcc0d-a2ee-3a30-8126-e876706a8271_测试.png","is_image":true,"width":null,"height":null}]},{"type":"REQUEST","content":"Question with complete text"}]},{"id":2,"parent_id":1,"role":"ASSISTANT","status":"INCOMPLETE","thinking_enabled":false,"search_enabled":false,"accumulated_token_usage":0,"inserted_at":"2023-11-14T22:13:20.200Z","fragments":[{"type":"RESPONSE","content":"Other answer"}]},{"id":3,"parent_id":1,"role":"ASSISTANT","status":"FINISHED","thinking_enabled":true,"search_enabled":true,"accumulated_token_usage":0,"inserted_at":"2023-11-14T22:13:20.100Z","fragments":[{"type":"THINK","content":"Reason","elapsed_secs":2.5},{"type":"TOOL_SEARCH","queries":["query"],"status":"FINISHED","results":[{"url":"https://example.com","title":"Source","snippet":"","published_at":null,"site_name":null}]},{"type":"TOOL_OPEN","status":"FINISHED","url":"https://example.com","title":"Opened","published_at":null,"snippet":"Page excerpt","site_name":"Example"},{"type":"TOOL_FIND","status":"FINISHED","pattern":"needle"},{"type":"READ_LINK","results":[{"signature":"sealed","url":"https://example.com","title":"Source"}]},{"type":"RESPONSE","content":"Answer"}]}]}"#;
const GOLDEN_IMAGE: &str = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMB/6X+QX0AAAAASUVORK5CYII=";

fn message_plan(request: Value) -> DeepSeekMessagePlan {
    let raw = deepseek_message_plan_json(&request.to_string())
        .unwrap_or_else(|| panic!("message plan returned None for {request}"));
    serde_json::from_str(&raw).unwrap()
}

fn message_json(message: Value) -> Value {
    let plan = message_plan(json!({
        "sessionId": "s",
        "number": 1,
        "parent": null,
        "message": message,
    }));
    serde_json::from_str(&plan.message_json).unwrap()
}

fn fragments(message: Value) -> Vec<Value> {
    message_json(message)["fragments"].as_array().unwrap().clone()
}

fn session_plan(request: Value) -> DeepSeekSessionPlan {
    let raw = deepseek_session_plan_json(&request.to_string())
        .unwrap_or_else(|| panic!("session plan returned None for {request}"));
    serde_json::from_str(&raw).unwrap()
}

// ═══════════════════════════════════════════════════════════════════════════
// A. Markdown manuscript
// ═══════════════════════════════════════════════════════════════════════════

#[test]
fn template_formatter_matches_localized_resource_templates() {
    let zh = zh_labels();
    assert_eq!(
        format_template(&zh.meta_template, &[TemplateArg::Int(3), TemplateArg::Str("2026-12-31 18:00")]),
        "共 3 条 · 导出于 2026-12-31 18:00"
    );
    assert_eq!(
        format_template(
            &zh.image_template,
            &[TemplateArg::Str("图 1.png"), TemplateArg::Int(640), TemplateArg::Int(480)]
        ),
        "🖼 图片附件：图 1.png（640×480，正文导出版不含图片数据）"
    );
    assert_eq!(
        format_template(&zh.attachment_template, &[TemplateArg::Str("a.txt")]),
        "附件：a.txt"
    );
    // Reordered positional placeholders, Swift-style %@, long modifier, bare
    // placeholders, literal percent and unknown/out-of-range specifiers.
    assert_eq!(
        format_template("%2$s | %1$d | %1$s | %2$@ | %1$ld", &[TemplateArg::Int(7), TemplateArg::Str("x")]),
        "x | 7 | 7 | x | 7"
    );
    assert_eq!(
        format_template("100%% %s and %d", &[TemplateArg::Str("a"), TemplateArg::Int(2)]),
        "100% a and 2"
    );
    assert_eq!(format_template("%9$s %% %q", &[TemplateArg::Str("a")]), "%9$s % %q");
    // Single pass: placeholder-looking text inside an argument is not expanded.
    assert_eq!(
        format_template("%1$s|%2$s", &[TemplateArg::Str("%2$s"), TemplateArg::Str("B")]),
        "%2$s|B"
    );
}

#[test]
fn markdown_header_formats_title_meta_and_scope() {
    let zh = zh_labels();
    let header = markdown_header(&MarkdownHeaderRequest {
        title: "雨夜".into(),
        model: "deepseek-chat".into(),
        message_count: 2,
        exported_at: "2026-12-31 18:00".into(),
        labels: zh.clone(),
    });
    assert_eq!(
        header,
        "# 雨夜\n\n> deepseek-chat · 共 2 条 · 导出于 2026-12-31 18:00\n> 仅含当前分支、当前选中版本的正文，不含思考内容\n"
    );

    // Blank model -> localized unknown model; a non-blank model is kept verbatim.
    for model in ["", "   ", "\t\n"] {
        let header = markdown_header(&MarkdownHeaderRequest {
            title: "T".into(),
            model: model.into(),
            message_count: 1,
            exported_at: "now".into(),
            labels: zh.clone(),
        });
        assert_eq!(
            header,
            "# T\n\n> 未知模型 · 共 1 条 · 导出于 now\n> 仅含当前分支、当前选中版本的正文，不含思考内容\n"
        );
    }
    let spaced = markdown_header(&MarkdownHeaderRequest {
        title: "T".into(),
        model: " gpt ".into(),
        message_count: 0,
        exported_at: "now".into(),
        labels: en_labels(),
    });
    assert_eq!(
        spaced,
        "# T\n\n>  gpt  · 0 messages · exported now\n> Current branch and active versions only; thinking content excluded\n"
    );
}

#[test]
fn markdown_conversation_layout_is_byte_exact() {
    let labels = zh_labels();
    let header = markdown_header(&MarkdownHeaderRequest {
        title: "雨夜".into(),
        model: "deepseek-chat".into(),
        message_count: 2,
        exported_at: "2026-12-31 18:00".into(),
        labels: labels.clone(),
    });
    let first = markdown_message(&MarkdownMessageRequest {
        role: "USER".into(),
        content: "  你好  \n".into(),
        attachments: vec![MarkdownAttachment {
            kind: "TEXT".into(),
            name: "notes.txt".into(),
            width: 0,
            height: 0,
            data: "第一行\n第二行  \n\n".into(),
        }],
        labels: labels.clone(),
    });
    let second = markdown_message(&MarkdownMessageRequest {
        role: "ASSISTANT".into(),
        content: "  \n ".into(),
        attachments: vec![MarkdownAttachment {
            kind: "IMAGE".into(),
            name: "图 1.png".into(),
            width: 640,
            height: 480,
            data: String::new(),
        }],
        labels,
    });
    let document = format!("{header}{first}{second}{}", markdown_footer());
    let expected = concat!(
        "# 雨夜\n\n",
        "> deepseek-chat · 共 2 条 · 导出于 2026-12-31 18:00\n",
        "> 仅含当前分支、当前选中版本的正文，不含思考内容\n",
        "\n---\n\n**我**\n\n你好\n",
        "\n**附件：notes.txt**\n\n```\n第一行\n第二行\n```\n",
        "\n---\n\n**AI**\n\n",
        "\n> 🖼 图片附件：图 1.png（640×480，正文导出版不含图片数据）\n",
        "\n---\n",
    );
    assert_eq!(document, expected);
}

#[test]
fn markdown_blank_messages_still_emit_role_and_rules() {
    let labels = en_labels();
    // Blank content and no attachments: role line + blank line, then the next
    // block's leading newline (or the footer's) yields the old triple newline.
    let block = markdown_message(&MarkdownMessageRequest {
        role: "ASSISTANT".into(),
        content: " \n\t".into(),
        attachments: Vec::new(),
        labels: labels.clone(),
    });
    assert_eq!(block, "\n---\n\n**AI**\n\n");
    assert_eq!(format!("{block}{}", markdown_footer()), "\n---\n\n**AI**\n\n\n---\n");

    // A non-USER role gets the AI label; only exact "USER" gets role_me.
    for role in ["ASSISTANT", "SYSTEM", "user", ""] {
        let block = markdown_message(&MarkdownMessageRequest {
            role: role.into(),
            content: "x".into(),
            attachments: Vec::new(),
            labels: labels.clone(),
        });
        assert_eq!(block, "\n---\n\n**AI**\n\nx\n");
    }
    // An empty text attachment still gets its fence with an empty body;
    // image width/height are passed through verbatim (including 0).
    let block = markdown_message(&MarkdownMessageRequest {
        role: "USER".into(),
        content: String::new(),
        attachments: vec![
            MarkdownAttachment { kind: "TEXT".into(), name: "empty.txt".into(), width: 0, height: 0, data: "  \n".into() },
            MarkdownAttachment { kind: "IMAGE".into(), name: "zero.png".into(), width: 0, height: 0, data: "QUJD".into() },
        ],
        labels: labels.clone(),
    });
    assert_eq!(
        block,
        "\n---\n\n**Me**\n\n\n**Attachment: empty.txt**\n\n```\n\n```\n\n> 🖼 Image attachment: zero.png (0×0, image data not included in the text export)\n"
    );
}

#[test]
fn markdown_whitespace_rules_match_kotlin() {
    let labels = zh_labels();
    let with_content = |content: &str| {
        markdown_message(&MarkdownMessageRequest {
            role: "ASSISTANT".into(),
            content: content.into(),
            attachments: Vec::new(),
            labels: labels.clone(),
        })
    };
    // Kotlin trims U+001C..U+001F and NBSP (isWhitespace || isSpaceChar)...
    assert_eq!(with_content("\u{001C}hi\u{001F}"), "\n---\n\n**AI**\n\nhi\n");
    assert_eq!(with_content("\u{00A0}x\u{00A0}"), "\n---\n\n**AI**\n\nx\n");
    // ...but U+0085 is NOT whitespace in Kotlin: it is neither trimmed nor
    // ignored by blank detection (a lone U+0085 is non-blank content).
    assert_eq!(with_content("\u{0085}"), "\n---\n\n**AI**\n\n\u{0085}\n");
    assert_eq!(with_content("\u{0085}x\u{0085}"), "\n---\n\n**AI**\n\n\u{0085}x\u{0085}\n");
    assert_eq!(with_content("\u{0085}\u{001C}"), "\n---\n\n**AI**\n\n\u{0085}\n");
    // Text attachment data trims trailing Kotlin whitespace only.
    let with_data = |data: &str| {
        markdown_message(&MarkdownMessageRequest {
            role: "USER".into(),
            content: "q".into(),
            attachments: vec![MarkdownAttachment {
                kind: "TEXT".into(),
                name: "f.txt".into(),
                width: 0,
                height: 0,
                data: data.into(),
            }],
            labels: labels.clone(),
        })
    };
    assert_eq!(
        with_data("body\r\n  "),
        "\n---\n\n**我**\n\nq\n\n**附件：f.txt**\n\n```\nbody\n```\n"
    );
    assert_eq!(
        with_data("body\u{0085}"),
        "\n---\n\n**我**\n\nq\n\n**附件：f.txt**\n\n```\nbody\u{0085}\n```\n"
    );
}

#[test]
fn markdown_json_facades_validate_requests() {
    let header = json!({
        "title": "T", "model": "m", "messageCount": 1, "exportedAt": "now",
        "labels": {
            "unknownModel": "U", "metaTemplate": "%1$d / %2$s", "scopeNote": "S",
            "roleMe": "Me", "roleAi": "AI", "imageTemplate": "%1$s %2$d %3$d", "attachmentTemplate": "%1$s"
        }
    });
    assert_eq!(
        markdown_header_json(&header.to_string()),
        Some("# T\n\n> m · 1 / now\n> S\n".to_string())
    );
    let message = json!({
        "role": "USER", "content": " hi ", "attachments": [
            {"kind": "IMAGE", "name": "p.png", "width": 2, "height": 3, "data": ""}
        ],
        "labels": header["labels"].clone()
    });
    assert_eq!(
        markdown_message_json(&message.to_string()),
        Some("\n---\n\n**Me**\n\nhi\n\n> p.png 2 3\n".to_string())
    );

    assert_eq!(markdown_header_json("not json"), None);
    assert_eq!(markdown_header_json("{}"), None);
    let mut bad = header.clone();
    bad["messageCount"] = json!("1");
    assert_eq!(markdown_header_json(&bad.to_string()), None);
    let mut bad = header.clone();
    bad["labels"].as_object_mut().unwrap().remove("imageTemplate");
    assert_eq!(markdown_header_json(&bad.to_string()), None);
    assert_eq!(markdown_message_json("{}"), None);
    let mut bad = message.clone();
    bad["attachments"][0]["width"] = json!(2.5);
    assert_eq!(markdown_message_json(&bad.to_string()), None);
    let mut bad = message;
    bad["attachments"][0].as_object_mut().unwrap().remove("data");
    assert_eq!(markdown_message_json(&bad.to_string()), None);
}

// ═══════════════════════════════════════════════════════════════════════════
// B. DeepSeek-compatible v3 export
// ═══════════════════════════════════════════════════════════════════════════

#[test]
fn golden_v3_archive_matches_the_old_kotlin_writer() {
    let session = json!({
        "id": "id/with/path",
        "title": "兼容导出",
        "pinned": false,
        "createdAt": 1_700_000_000_000i64,
        "updatedAt": 1_700_000_000_200i64,
        "tree": [
            {"id": "b", "parentId": "u", "role": "assistant", "active": false, "createdAt": 1_700_000_000_200i64},
            {"id": "a", "parentId": "u", "role": "assistant", "active": true, "createdAt": 1_700_000_000_100i64},
            {"id": "u", "parentId": "", "role": "user", "active": true, "createdAt": 1_700_000_000_000i64},
        ],
    });
    let plan = session_plan(session);
    assert_eq!(plan.session_id, "2cef75be-a622-3aed-b6ac-ba228005ce6b");
    assert_eq!(plan.entry, "chat_sessions/2cef75be-a622-3aed-b6ac-ba228005ce6b.json");
    assert_eq!(plan.current, 3);
    assert_eq!(plan.message_count, 3);
    assert_eq!(plan.messages_open, ",\"messages\":[");
    assert_eq!(plan.entry_close, "]}");
    let nodes: Vec<_> = plan
        .nodes
        .iter()
        .map(|node| (node.number, node.parent, node.original.clone(), node.bridge_message.clone()))
        .collect();
    assert_eq!(
        nodes,
        vec![
            (1, None, Some("u".to_string()), None),
            (2, Some(1), Some("b".to_string()), None),
            (3, Some(1), Some("a".to_string()), None),
        ]
    );

    let message_u = message_plan(json!({
        "sessionId": plan.session_id, "number": 1, "parent": null,
        "message": {
            "id": "u", "role": "user", "content": "Question with complete text",
            "createdAt": 1_700_000_000_000i64, "status": "DONE",
            "attachments": [
                {"kind": "IMAGE", "name": "测试.png", "data": GOLDEN_IMAGE, "width": 0, "height": 0, "path": null, "storedSize": null},
                {"kind": "TEXT", "name": "local.txt", "data": "附件全文", "width": 0, "height": 0, "path": null, "storedSize": null},
            ],
        },
    }));
    assert_eq!(message_u.images.len(), 1);
    assert_eq!(
        message_u.images[0].path,
        "chat_sessions/2cef75be-a622-3aed-b6ac-ba228005ce6b_files/3f1bcc0d-a2ee-3a30-8126-e876706a8271_测试.png"
    );
    assert_eq!(message_u.images[0].message_id, "u");
    assert_eq!(message_u.images[0].attachment_index, 0);
    assert!(!message_u.images[0].stored);

    let message_b = message_plan(json!({
        "sessionId": plan.session_id, "number": 2, "parent": 1,
        "message": {"id": "b", "role": "assistant", "content": "Other answer",
                    "status": "STOPPED", "createdAt": 1_700_000_000_200i64},
    }));
    let message_a = message_plan(json!({
        "sessionId": plan.session_id, "number": 3, "parent": 1,
        "message": {
            "id": "a", "role": "assistant", "content": "Answer", "reasoning": "Reason",
            "thinkingMs": 2500, "status": "DONE", "createdAt": 1_700_000_000_100i64,
            "timeline": [
                {"type": "tool_use", "id": "search", "name": "deepseek", "kind": "web_search", "action": "search", "queries": ["query"], "url": "", "pattern": ""},
                {"type": "search_result", "toolUseId": "search", "kind": "web_search", "results": [{"url": "https://example.com", "title": "Source"}], "failed": false},
                {"type": "tool_use", "id": "open", "name": "deepseek", "kind": "deep_search", "action": "open_page", "queries": [], "url": "https://example.com", "pattern": ""},
                {"type": "fetch_result", "toolUseId": "open", "kind": "deep_search", "url": "https://example.com", "title": "Opened", "failed": false, "snippet": "Page excerpt", "siteName": "Example"},
                {"type": "tool_use", "id": "find", "name": "deepseek", "kind": "deep_search", "action": "find_in_page", "queries": [], "url": "", "pattern": "needle"},
                {"type": "fetch_result", "toolUseId": "find", "kind": "deep_search", "url": "", "failed": false},
                {"type": "tool_use", "id": "fetch", "name": "deepseek", "kind": "read_link", "action": "open_page", "queries": [], "url": "https://example.com", "pattern": ""},
                {"type": "fetch_result", "toolUseId": "fetch", "kind": "read_link", "url": "https://example.com", "title": "Source", "signature": "sealed", "failed": false},
                {"type": "text", "text": "Answer", "citations": [{"url": "https://example.com", "title": "Source", "citedText": ""}]},
            ],
        },
    }));
    let messages = [message_u.message_json.clone(), message_b.message_json.clone(), message_a.message_json.clone()];
    let entry = format!("{}{}{}{}", plan.header_prefix, plan.messages_open, messages.join(","), plan.entry_close);
    assert_eq!(entry, GOLDEN_SESSION);

    let index = serde_json::from_str::<ExportEntryPlan>(
        &deepseek_index_plan_json(&json!({"entries": [plan.index_entry]}).to_string()).unwrap(),
    )
    .unwrap();
    assert_eq!(index.entry, "chat_session_index.json");
    assert_eq!(index.content, GOLDEN_INDEX);

    let manifest = deepseek_manifest_plan();
    assert_eq!(manifest.entry, "manifest.json");
    assert_eq!(manifest.content, GOLDEN_MANIFEST);

    // The old writer only invoked readMessage for original nodes, in order.
    let originals: Vec<_> = plan.nodes.iter().filter_map(|node| node.original.clone()).collect();
    assert_eq!(originals, vec!["u", "b", "a"]);
}

#[test]
fn same_role_and_assistant_roots_get_compatibility_bridges() {
    let session = json!({
        "id": "s", "title": "t", "pinned": false, "createdAt": 1, "updatedAt": 2,
        "tree": [
            {"id": "a", "parentId": "", "role": "assistant", "active": true, "createdAt": 1},
            {"id": "b", "parentId": "a", "role": "assistant", "active": true, "createdAt": 2},
        ],
    });
    let plan = session_plan(session);
    assert_eq!(plan.current, 4);
    assert_eq!(plan.message_count, 4);
    let nodes: Vec<_> = plan.nodes.iter().map(|node| (node.number, node.parent, node.original.clone())).collect();
    assert_eq!(
        nodes,
        vec![
            (1, None, None),
            (2, Some(1), Some("a".into())),
            (3, Some(2), None),
            (4, Some(3), Some("b".into())),
        ]
    );
    assert_eq!(
        plan.nodes[0].bridge_message.as_deref(),
        Some(concat!(
            r#"{"id":1,"parent_id":null,"role":"USER","status":"FINISHED","thinking_enabled":false,"#,
            r#""search_enabled":false,"accumulated_token_usage":0,"inserted_at":"1970-01-01T00:00:00.001Z","#,
            r#""fragments":[{"type":"REQUEST","content":""}]}"#,
        ))
    );
    assert_eq!(
        plan.nodes[2].bridge_message.as_deref(),
        Some(concat!(
            r#"{"id":3,"parent_id":2,"role":"USER","status":"FINISHED","thinking_enabled":false,"#,
            r#""search_enabled":false,"accumulated_token_usage":0,"inserted_at":"1970-01-01T00:00:00.002Z","#,
            r#""fragments":[{"type":"REQUEST","content":""}]}"#,
        ))
    );

    // A user message after an assistant parent needs no bridge; an assistant
    // bridge (flipped from a user message following a user parent) emits
    // RESPONSE "", and `current` falls back to the last node when no active
    // chain exists.
    let session = json!({
        "id": "s", "title": "t", "pinned": false, "createdAt": 1, "updatedAt": 2,
        "tree": [
            {"id": "u1", "parentId": "", "role": "user", "active": false, "createdAt": 10},
            {"id": "u2", "parentId": "u1", "role": "user", "active": true, "createdAt": 20},
            {"id": "a1", "parentId": "u2", "role": "assistant", "active": true, "createdAt": 30},
        ],
    });
    let plan = session_plan(session);
    let nodes: Vec<_> = plan.nodes.iter().map(|node| (node.number, node.parent, node.original.clone())).collect();
    assert_eq!(
        nodes,
        vec![
            (1, None, Some("u1".into())),
            (2, Some(1), None),
            (3, Some(2), Some("u2".into())),
            (4, Some(3), Some("a1".into())),
        ]
    );
    let bridge = plan.nodes[1].bridge_message.as_deref().unwrap();
    assert!(bridge.contains(r#""id":2,"parent_id":1,"role":"ASSISTANT""#), "{bridge}");
    assert!(bridge.contains(r#""fragments":[{"type":"RESPONSE","content":""}]"#), "{bridge}");
    // Active chain: u1 (inactive) -> none from root; fallback = last node (4).
    assert_eq!(plan.current, 4);

    // No active children at all and empty tree -> current 0 / last node.
    let empty = session_plan(json!({
        "id": "s", "title": "t", "pinned": false, "createdAt": 0, "updatedAt": 0, "tree": [],
    }));
    assert_eq!(empty.current, 0);
    assert_eq!(empty.message_count, 0);
    assert!(empty.nodes.is_empty());
    assert!(empty
        .header_prefix
        .ends_with(r#""current_message_id":0,"inserted_at":"1970-01-01T00:00:00Z","updated_at":"1970-01-01T00:00:00Z""#));
    assert!(empty.index_entry.ends_with(r#""message_count":0}"#));
}

#[test]
fn session_plan_blank_title_and_invalid_trees() {
    // Blank (Kotlin whitespace) title -> null in header and index; non-blank is
    // kept verbatim (not trimmed); U+0085 is not Kotlin whitespace.
    let blank = session_plan(json!({
        "id": "s", "title": " \u{3000}\u{001C}", "pinned": true, "createdAt": 0, "updatedAt": 0,
    }));
    assert!(blank.header_prefix.contains(r#""title":null,"pinned":true"#), "{}", blank.header_prefix);
    assert!(blank.index_entry.contains(r#""title":null,"pinned":true"#), "{}", blank.index_entry);
    let special = session_plan(json!({
        "id": "s", "title": " \u{0085} ", "pinned": false, "createdAt": 0, "updatedAt": 0,
    }));
    assert!(
        special.header_prefix.contains(&format!("\"title\":\" \u{0085} \"")),
        "{}",
        special.header_prefix
    );

    // Duplicate id, unreachable/missing parent, cycle, and trailing orphan.
    let invalid = [
        json!({"id":"s","title":"t","pinned":false,"createdAt":0,"updatedAt":0,"tree":[
            {"id":"x","parentId":"","role":"user","active":true,"createdAt":1},
            {"id":"x","parentId":"","role":"assistant","active":true,"createdAt":2},
        ]}),
        json!({"id":"s","title":"t","pinned":false,"createdAt":0,"updatedAt":0,"tree":[
            {"id":"a","parentId":"ghost","role":"user","active":true,"createdAt":1},
        ]}),
        json!({"id":"s","title":"t","pinned":false,"createdAt":0,"updatedAt":0,"tree":[
            {"id":"a","parentId":"b","role":"user","active":true,"createdAt":1},
            {"id":"b","parentId":"a","role":"assistant","active":true,"createdAt":2},
        ]}),
    ];
    for request in invalid {
        assert_eq!(deepseek_session_plan_json(&request.to_string()), None, "{request}");
    }
    // Malformed requests.
    assert_eq!(deepseek_session_plan_json("not json"), None);
    assert_eq!(deepseek_session_plan_json("{}"), None);
    assert_eq!(deepseek_session_plan_json(r#"{"id":"s","title":"t","pinned":"no","createdAt":0,"updatedAt":0}"#), None);
    assert_eq!(deepseek_session_plan_json(r#"{"id":"s","title":"t","pinned":false,"createdAt":0,"updatedAt":0,"tree":{}}"#), None);
}

#[test]
fn message_status_mapping_covers_every_branch() {
    let status = |message: Value| message_json(message)["status"].as_str().unwrap().to_string();
    let base = |role: &str| json!({"id": "m", "role": role, "content": "c", "createdAt": 0});
    // User messages are always FINISHED regardless of stop reason/status.
    for (key, value) in [("stopReason", "refusal"), ("status", "STOPPED"), ("status", "ERROR")] {
        let mut message = base("user");
        message[key] = json!(value);
        assert_eq!(status(message), "FINISHED");
    }
    let mut message = base("assistant");
    message["stopReason"] = json!("refusal");
    assert_eq!(status(message), "CONTENT_FILTER");
    let mut message = base("assistant");
    message["stopReason"] = json!("timeout");
    message["status"] = json!("ERROR");
    assert_eq!(status(message), "TIMEOUT");
    let mut message = base("assistant");
    message["stopReason"] = json!("context_length_exceeded");
    assert_eq!(status(message), "CONTEXT_LENGTH_EXCEEDED");
    let mut message = base("assistant");
    message["status"] = json!("ERROR");
    assert_eq!(status(message), "FAILED");
    let mut message = base("assistant");
    message["status"] = json!("STOPPED");
    assert_eq!(status(message), "INCOMPLETE");
    let mut message = base("assistant");
    message["stopReason"] = json!("max_tokens");
    assert_eq!(status(message), "INCOMPLETE");
    let mut message = base("assistant");
    message["status"] = json!("STREAMING");
    assert_eq!(status(message), "WIP");
    let mut message = base("assistant");
    message["status"] = json!("STOPPED");
    message["stopReason"] = json!("end_turn");
    assert_eq!(status(message), "INCOMPLETE");
    assert_eq!(status(base("assistant")), "FINISHED");
    let mut message = base("assistant");
    message["status"] = json!("DONE");
    message["stopReason"] = json!("end_turn");
    assert_eq!(status(message), "FINISHED");
    // Unknown roles behave like assistants (old `role == "user"` check).
    let mut message = base("USER");
    message["stopReason"] = json!("refusal");
    assert_eq!(status(message), "REFUSED".replace("REFUSED", "CONTENT_FILTER"));
}

#[test]
fn answer_text_fragments_follow_matches_answer() {
    // Ordered text matches the saved answer: one RESPONSE per non-empty text
    // block, timeline order preserved; reasoning comes first as THINK.
    let ordered = fragments(json!({
        "id": "m", "role": "assistant", "content": "AB", "reasoning": "R", "thinkingMs": 2500, "createdAt": 0,
        "timeline": [
            {"type": "text", "text": "A"},
            {"type": "thinking", "thinking": "ignored for content"},
            {"type": "text", "text": ""},
            {"type": "text", "text": "B"},
        ],
    }));
    assert_eq!(
        ordered,
        vec![
            json!({"type": "THINK", "content": "R", "elapsed_secs": 2.5}),
            json!({"type": "RESPONSE", "content": "A"}),
            json!({"type": "RESPONSE", "content": "B"}),
        ]
    );
    let rendered = message_json(json!({
        "id": "m", "role": "assistant", "content": "AB", "reasoning": "R", "createdAt": 0,
        "timeline": [{"type": "text", "text": "A"}, {"type": "text", "text": "B"}],
    }));
    assert_eq!(rendered["thinking_enabled"], json!(true));
    assert_eq!(rendered["search_enabled"], json!(false));
    // A timeline-only Thinking block enables thinking_enabled but emits no THINK.
    let timeline_only_thinking = fragments(json!({
        "id": "m", "role": "assistant", "content": "", "createdAt": 0,
        "timeline": [{"type": "thinking", "thinking": "x"}],
    }));
    assert_eq!(timeline_only_thinking, vec![json!({"type": "RESPONSE", "content": ""})]);
    assert_eq!(
        message_json(json!({
            "id": "m", "role": "assistant", "content": "", "createdAt": 0,
            "timeline": [{"type": "thinking", "thinking": "x"}],
        }))["thinking_enabled"],
        json!(true)
    );

    // Text blocks do not match the saved answer -> one RESPONSE with the full
    // content (text blocks are suppressed).
    assert_eq!(
        fragments(json!({
            "id": "m", "role": "assistant", "content": "AB", "createdAt": 0,
            "timeline": [{"type": "text", "text": "A"}],
        })),
        vec![json!({"type": "RESPONSE", "content": "AB"})]
    );
    // Empty content never matches, even with an empty text block.
    assert_eq!(
        fragments(json!({"id": "m", "role": "assistant", "content": "", "createdAt": 0,
                         "timeline": [{"type": "text", "text": ""}]})),
        vec![json!({"type": "RESPONSE", "content": ""})]
    );
    // No timeline -> fallback RESPONSE with content.
    assert_eq!(
        fragments(json!({"id": "m", "role": "assistant", "content": "X", "createdAt": 0})),
        vec![json!({"type": "RESPONSE", "content": "X"})]
    );
    // Empty text block still participates in the concatenation ("A" == "A").
    assert_eq!(
        fragments(json!({
            "id": "m", "role": "assistant", "content": "A", "createdAt": 0,
            "timeline": [{"type": "text", "text": ""}, {"type": "text", "text": "A"}],
        })),
        vec![json!({"type": "RESPONSE", "content": "A"})]
    );
    // Error message appended last as TEMPLATE_RESPONSE only when non-blank.
    assert_eq!(
        fragments(json!({"id": "m", "role": "assistant", "content": "X", "errorMessage": "boom", "createdAt": 0})),
        vec![
            json!({"type": "RESPONSE", "content": "X"}),
            json!({"type": "TEMPLATE_RESPONSE", "content": "boom"}),
        ]
    );
    assert_eq!(
        fragments(json!({"id": "m", "role": "assistant", "content": "X", "errorMessage": "  ", "createdAt": 0})),
        vec![json!({"type": "RESPONSE", "content": "X"})]
    );
    // User messages ignore timeline/reasoning/error and always emit REQUEST.
    assert_eq!(
        fragments(json!({
            "id": "m", "role": "user", "content": "Q", "reasoning": "R", "errorMessage": "E", "createdAt": 0,
            "timeline": [{"type": "text", "text": "Q"}],
        })),
        vec![json!({"type": "REQUEST", "content": "Q"})]
    );
    // Elapsed secs formatting for common thinking durations.
    for (ms, expected) in [(Some(0i64), "0.0"), (Some(1000), "1.0"), (Some(100), "0.1"), (Some(2345), "2.345"), (None, "null")] {
        let value = message_json(json!({
            "id": "m", "role": "assistant", "content": "X", "reasoning": "R", "thinkingMs": ms, "createdAt": 0,
        }))["fragments"][0]["elapsed_secs"].clone();
        assert_eq!(value.to_string(), expected, "thinkingMs {ms:?}");
    }
}

#[test]
fn tool_timeline_maps_to_official_fragments() {
    let blocks = fragments(json!({
        "id": "m", "role": "assistant", "content": "done", "createdAt": 0,
        "timeline": [
            {"type": "tool_use", "id": "s1", "kind": "web_search", "action": "search", "queries": ["a", "b"]},
            {"type": "search_result", "toolUseId": "s1", "kind": "web_search", "failed": true, "results": [
                {"url": "https://one.example", "title": "One", "siteName": "OneSite", "siteIcon": "icon", "snippet": "snip", "pageAge": "2024-01-01T08:00:00+08:00"}
            ]},
            {"type": "tool_use", "id": "s2", "kind": "web_search", "action": "search"},
            {"type": "search_result", "toolUseId": "s2", "kind": "web_search", "results": [
                {"url": "https://two.example"}
            ]},
            {"type": "search_result", "toolUseId": "missing", "kind": "web_search"},
            {"type": "tool_use", "id": "i1", "kind": "image_search", "action": "search", "queries": ["q"]},
            {"type": "search_result", "toolUseId": "i1", "kind": "deep_image_search", "results": [
                {"url": "https://img.example", "title": "Img", "siteIcon": "drop-me", "pageAge": "not-a-date"}
            ]},
            {"type": "tool_use", "id": "o1", "kind": "deep_search", "action": "open_page", "url": "https://call.example"},
            {"type": "fetch_result", "toolUseId": "o1", "url": "", "title": "T", "publishedAt": "2024-01-01T00:00:00.500Z", "failed": true, "snippet": "", "siteName": "S"},
            {"type": "tool_use", "id": "o2", "kind": "deep_search", "action": "open_page", "url": " "},
            {"type": "fetch_result", "toolUseId": "o2"},
            {"type": "tool_use", "id": "f1", "kind": "deep_search", "action": "find_in_page", "pattern": "needle"},
            {"type": "fetch_result", "toolUseId": "f1"},
            {"type": "tool_use", "id": "f2", "kind": "deep_search", "action": "find_in_page", "pattern": ""},
            {"type": "fetch_result", "toolUseId": "f2", "failed": true},
            {"type": "tool_use", "id": "r1", "kind": "read_link", "action": "open_page", "url": "https://read.example"},
            {"type": "fetch_result", "toolUseId": "r1", "signature": "sig", "url": "https://read.example", "title": "", "failed": false},
            {"type": "fetch_result", "toolUseId": "r1", "signature": "   ", "failed": false},
            {"type": "fetch_result", "toolUseId": "nobody", "signature": "sig-failed", "failed": true},
        ],
    }));
    let expected = vec![
        json!({"type": "TOOL_SEARCH", "queries": ["a", "b"], "status": "FAILED", "results": [
            {"url": "https://one.example", "title": "One", "snippet": "snip", "published_at": "2024-01-01T00:00:00Z", "site_name": "OneSite", "site_icon": "icon"}
        ]}),
        json!({"type": "TOOL_SEARCH", "queries": [], "status": "FINISHED", "results": [
            {"url": "https://two.example", "title": "", "snippet": "", "published_at": null, "site_name": null}
        ]}),
        json!({"type": "TOOL_SEARCH", "queries": [], "status": "FINISHED", "results": []}),
        json!({"type": "TOOL_IMAGE_SEARCH", "status": "FINISHED", "results": [
            {"source_page_url": "https://img.example", "title": "Img", "snippet": "", "published_at": null, "site_name": null}
        ]}),
        json!({"type": "TOOL_OPEN", "status": "FAILED", "url": "https://call.example", "title": "T", "published_at": "2024-01-01T00:00:00.500Z", "snippet": "", "site_name": "S"}),
        json!({"type": "TOOL_OPEN", "status": "FINISHED", "url": null, "title": null, "published_at": null}),
        json!({"type": "TOOL_FIND", "status": "FINISHED", "pattern": "needle"}),
        json!({"type": "TOOL_FIND", "status": "FAILED"}),
        json!({"type": "READ_LINK", "results": [{"signature": "sig", "url": "https://read.example", "title": ""}]}),
        json!({"type": "RESPONSE", "content": "done"}),
    ];
    assert_eq!(blocks, expected);
    // search_enabled is set even when the only result fragments are failed/empty.
    let rendered = message_json(json!({
        "id": "m", "role": "assistant", "content": "", "createdAt": 0,
        "timeline": [{"type": "search_result", "toolUseId": "x", "kind": "web_search"}],
    }));
    assert_eq!(rendered["search_enabled"], json!(true));
}

#[test]
fn image_name_sanitizes_truncates_falls_back_and_applies_nfc() {
    assert_eq!(image_name("photo.png"), "photo.png");
    assert_eq!(image_name("测试.png"), "测试.png");
    assert_eq!(image_name("a/b\\c:d*e?f\"g<h>i|j"), "a_b_c_d_e_f_g_h_i_j");
    assert_eq!(image_name("\u{0001}x\u{007F}y\u{0085}z"), "_x_y_z");
    assert_eq!(image_name("  ..name..  "), "name");
    for blank in ["", "...", "   ", "\u{3000}", "\u{00A0}\u{00A0}"] {
        assert_eq!(image_name(blank), "image", "{blank:?}");
    }
    // NFC: decomposed Latin / Hangul become composed code points.
    assert_eq!(image_name("e\u{0301}.png"), "é.png");
    assert_eq!(image_name("A\u{030A}.png"), "Å.png");
    assert_eq!(image_name("\u{1112}\u{1161}\u{11AB}.png"), "한.png");
    // 160 UTF-16 units, then a trailing unpaired high surrogate is dropped.
    assert_eq!(image_name(&"a".repeat(200)), "a".repeat(160));
    let emoji_after_159 = format!("{}😀.png", "a".repeat(159));
    assert_eq!(image_name(&emoji_after_159), "a".repeat(159));
    let emoji_after_158 = format!("{}😀.png", "a".repeat(158));
    assert_eq!(image_name(&emoji_after_158), format!("{}😀", "a".repeat(158)));
    // A high surrogate is only trimmed at the end; illegal chars near the cut
    // still map to '_'.
    assert_eq!(image_name(&format!("{}?x", "b".repeat(158))), format!("{}_x", "b".repeat(158)));
}

#[test]
fn image_entries_handle_inline_stored_and_empty_sizes() {
    let request = |message: Value| {
        message_plan(json!({"sessionId": "sid", "number": 1, "parent": null, "message": message}))
    };
    let file_entries = |message: Value| -> Vec<Value> {
        let plan = request(message);
        let rendered: Value = serde_json::from_str(&plan.message_json).unwrap();
        rendered["fragments"][0]["files"].as_array().unwrap().clone()
    };

    // Inline base64: 68 decoded bytes; file id is UUID-v3("m:index"); width and
    // height are included only when positive.
    let image_att = |index: usize, extra: Value| {
        let mut value = json!({"kind": "IMAGE", "name": format!("p{index}.png"), "data": GOLDEN_IMAGE, "width": 640, "height": 480, "path": null, "storedSize": null});
        for (key, item) in extra.as_object().unwrap() {
            value[key] = item.clone();
        }
        value
    };
    let plan = request(json!({
        "id": "m", "role": "user", "content": "q", "createdAt": 0,
        "attachments": [
            {"kind": "TEXT", "name": "t.txt", "data": "text", "width": 0, "height": 0, "path": null, "storedSize": null},
            image_att(1, json!({})),
            image_att(2, json!({"data": "", "width": 0, "height": 0})),
            image_att(3, json!({"path": "stored.png", "data": "", "storedSize": 1234, "width": -1, "height": 0})),
            image_att(4, json!({"path": "unknown.png", "data": "", "storedSize": null})),
            image_att(5, json!({"path": "zero.png", "data": "", "storedSize": 0})),
            image_att(6, json!({"path": "   ", "data": GOLDEN_IMAGE, "storedSize": 999})),
        ],
    }));
    let file_id = |index: usize| uuid_v3_name(format!("m:{index}").as_bytes());
    let export_path = |index: usize| {
        format!("chat_sessions/sid_files/{}_{}", file_id(index), format!("p{index}.png"))
    };
    assert_eq!(
        plan.images
            .iter()
            .map(|image| (image.attachment_index, image.stored, image.message_id.clone(), image.path.clone()))
            .collect::<Vec<_>>(),
        vec![
            (1, false, "m".to_string(), export_path(1)),
            (3, true, "m".to_string(), export_path(3)),
            (4, true, "m".to_string(), export_path(4)),
            (6, false, "m".to_string(), export_path(6)),
        ]
    );
    let files = file_entries(json!({
        "id": "m", "role": "user", "content": "q", "createdAt": 0,
        "attachments": [
            {"kind": "TEXT", "name": "t.txt", "data": "text", "width": 0, "height": 0, "path": null, "storedSize": null},
            image_att(1, json!({})),
            image_att(2, json!({"data": "", "width": 0, "height": 0})),
            image_att(3, json!({"path": "stored.png", "data": "", "storedSize": 1234, "width": -1, "height": 0})),
            image_att(4, json!({"path": "unknown.png", "data": "", "storedSize": null})),
            image_att(5, json!({"path": "zero.png", "data": "", "storedSize": 0})),
            image_att(6, json!({"path": "   ", "data": GOLDEN_IMAGE, "storedSize": 999})),
        ],
    }));
    assert_eq!(files.len(), 6);
    assert_eq!(
        files[0],
        json!({"id": file_id(1), "file_name": "p1.png", "file_size": 68, "token_usage": null,
               "inserted_at": "1970-01-01T00:00:00Z", "export_path": export_path(1), "is_image": true,
               "width": 640, "height": 480})
    );
    assert_eq!(files[1]["file_size"], json!(0));
    assert_eq!(files[1]["export_path"], Value::Null);
    assert_eq!(files[2]["file_size"], json!(1234));
    assert_eq!(files[2]["export_path"], json!(export_path(3)));
    assert_eq!(files[2]["width"], Value::Null);
    assert_eq!(files[2]["height"], Value::Null);
    // Stored with unknown size: export_path present, size 0, still an image ref.
    assert_eq!(files[3]["file_size"], json!(0));
    assert_eq!(files[3]["export_path"], json!(export_path(4)));
    // Stored with zero size: treated as missing -> no path / no ref.
    assert_eq!(files[4]["file_size"], json!(0));
    assert_eq!(files[4]["export_path"], Value::Null);
    // Blank stored path counts as inline (data length, here 68 bytes), not stored.
    assert_eq!(files[5]["file_size"], json!(68));
    assert_eq!(files[5]["export_path"], json!(export_path(6)));
    // The FILE fragment comes first, before REQUEST.
    let rendered: Value = serde_json::from_str(&plan.message_json).unwrap();
    assert_eq!(rendered["fragments"][0]["type"], json!("FILE"));
    assert_eq!(rendered["fragments"][1]["type"], json!("REQUEST"));
}

#[test]
fn deepseek_json_facades_validate_requests() {
    assert_eq!(deepseek_session_plan_json("not json"), None);
    assert_eq!(deepseek_session_plan_json("{}"), None);
    assert_eq!(
        deepseek_session_plan_json(
            r#"{"id":"s","title":"t","pinned":false,"createdAt":0,"updatedAt":0,"tree":[{"id":"a","parentId":"","role":"user","active":true}]}"#
        ),
        None
    );
    assert_eq!(deepseek_index_plan_json("{}"), None);
    assert_eq!(deepseek_index_plan_json(r#"{"entries":"x"}"#), None);
    assert_eq!(
        deepseek_index_plan_json(r#"{"entries":[]}"#).as_deref(),
        Some(r#"{"entry":"chat_session_index.json","content":"[]"}"#)
    );
    assert_eq!(
        deepseek_index_plan_json(r#"{"entries":["{\"a\":1}","{\"b\":2}"]}"#).as_deref(),
        Some(r#"{"entry":"chat_session_index.json","content":"[{\"a\":1},{\"b\":2}]"}"#)
    );
    assert_eq!(deepseek_message_plan_json("{}"), None);
    assert_eq!(
        deepseek_message_plan_json(r#"{"sessionId":"s","number":1,"message":{"id":"m","role":"user","content":"x","createdAt":0}}"#)
            .is_some(),
        true
    );
    // Unknown timeline type / wrong field types are rejected, not coerced.
    assert_eq!(
        deepseek_message_plan_json(
            r#"{"sessionId":"s","number":1,"message":{"id":"m","role":"assistant","content":"x","createdAt":0,"timeline":[{"type":"bogus"}]}}"#
        ),
        None
    );
    assert_eq!(
        deepseek_message_plan_json(
            r#"{"sessionId":"s","number":1,"message":{"id":"m","role":"assistant","content":"x","createdAt":"0"}}"#
        ),
        None
    );
    // Unknown fields at every level are ignored.
    assert!(deepseek_message_plan_json(
        r#"{"sessionId":"s","number":1,"future":1,"message":{"id":"m","role":"user","content":"x","createdAt":0,"model":"m","ttftMs":5,"future":{"a":1},"timeline":[{"type":"text","text":"x","future":true}]}}"#
    )
    .is_some());
}

#[test]
fn instant_formatting_matches_java_instant_to_string() {
    assert_eq!(iso(0), "1970-01-01T00:00:00Z");
    assert_eq!(iso(1), "1970-01-01T00:00:00.001Z");
    assert_eq!(iso(-1), "1969-12-31T23:59:59.999Z");
    assert_eq!(iso(1_700_000_000_000), "2023-11-14T22:13:20Z");
    assert_eq!(iso(1_700_000_000_100), "2023-11-14T22:13:20.100Z");
    assert_eq!(iso(1_700_000_000_010), "2023-11-14T22:13:20.010Z");
    assert_eq!(canonical_instant("2024-01-01T08:00:00+08:00").as_deref(), Some("2024-01-01T00:00:00Z"));
    assert_eq!(canonical_instant("2024-01-01T00:00:00.120Z").as_deref(), Some("2024-01-01T00:00:00.120Z"));
    assert_eq!(
        canonical_instant("2024-01-01T00:00:00.123456789Z").as_deref(),
        Some("2024-01-01T00:00:00.123456789Z")
    );
    assert_eq!(canonical_instant("2024-01-01"), None);
    assert_eq!(canonical_instant("not a date"), None);
    assert_eq!(canonical_instant(""), None);
    assert_eq!(date_json(Some("2024-01-01T08:00:00+08:00")), Json::Str("2024-01-01T00:00:00Z".into()));
    assert_eq!(date_json(None), Json::Null);
    assert_eq!(date_json(Some("bad")), Json::Null);
}

#[test]
fn inline_size_matches_kotlin_base64_length_heuristic() {
    assert_eq!(inline_size(""), 0);
    assert_eq!(inline_size("QQ=="), 1);
    assert_eq!(inline_size("QUI="), 2);
    assert_eq!(inline_size("QUJD"), 3);
    assert_eq!(inline_size(GOLDEN_IMAGE), 68);
    // Never negative, even for malformed padding-only input.
    assert_eq!(inline_size("="), 0);
    assert_eq!(inline_size("=="), 0);
}

#[test]
fn json_value_escaping_matches_kotlin_write_json_element() {
    // Control characters use the same short escapes / \u00xx lowercase forms
    // Kotlin's `writeJsonElement` emits; non-ASCII stays raw UTF-8.
    let doc = message_document(
        1,
        None,
        "USER",
        "FINISHED",
        false,
        false,
        0,
        vec![text_fragment("REQUEST", "a\"b\\c\nd\te\rf\u{0008}g\u{000C}h\u{0001}i\u{007F}中文😀")],
    );
    assert_eq!(
        doc.render(),
        concat!(
            r#"{"id":1,"parent_id":null,"role":"USER","status":"FINISHED","thinking_enabled":false,"#,
            r#""search_enabled":false,"accumulated_token_usage":0,"inserted_at":"1970-01-01T00:00:00Z","#,
            r#""fragments":[{"type":"REQUEST","content":"a\"b\\c\nd\te\rf\bg\fh\u0001i"#,
            "\u{007F}中文😀\"}]}",
        )
    );
}
