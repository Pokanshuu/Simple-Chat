//! Token weight, SSE payload decoding, render ranges, context stats and prompt assembly UniFFI exports.
//! Split from `p13_content.rs`; rules live in `chat_runtime::{p13_content, prompt_assembly}`.

use chat_runtime::p13_content::{
    context_stats, decode_payload as decode_payload_rules, render_ranges as render_ranges_rules,
    token_weight,
};
use chat_runtime::prompt_assembly;

// ---------------------------------------------------------------------------
// Token weight, SSE payload decoding and markdown render ranges
// ---------------------------------------------------------------------------

/// The old `tokenWeight(text)`: twelfths-of-a-token weight over UTF-16 code
/// units (Kotlin `String.length` semantics; non-BMP characters count as two
/// non-CJK units). Never negative.
#[uniffi::export]
pub fn token_weight(text: String) -> i64 {
    token_weight::weight(&text)
}

/// `TokenEstimate.fromWeight(weight)`: round accumulated twelfths-of-a-token
/// weights into whole tokens (`0` stays `0`, a non-zero weight is at least `1`,
/// halfway values round up exactly like Kotlin `roundToInt`).
#[uniffi::export]
pub fn token_estimate_from_weight(weight: i64) -> i32 {
    context_stats::from_weight(weight)
}

// ---------------------------------------------------------------------------
// Context statistics (P0-1)
// ---------------------------------------------------------------------------

/// Plan the complete context-usage statistics from the weights/counts the host
/// collected (message/tool/attachment/runtime/memory inputs, usage aggregates
/// and the cached message weights). Rust owns the system/preset split
/// subtraction, twelfths rounding, the per-message 8-token overhead, bucket
/// order, `usedTokens` reconciliation, auto-compaction reserve/threshold/
/// remaining, warning/danger ratios, free space, segment list, grouped
/// breakdown and cumulative cache-hit ratio.
///
/// The result is the flat camelCase `ContextStats` JSON expected by the host
/// snapshot plus the derived fields (`ratio`, `percent`,
/// `autoCompactThresholdTokens`, `autoCompactRemainingTokens`,
/// `warningRatio`, `dangerRatio`, `freeTokens`, `segments` with `used`,
/// `usageCacheHitRatio`, `groups`). Malformed JSON, a non-object root or a
/// wrong field type returns `None`; missing fields default to zero/false
/// (except the 100 threshold sentinel and the 0.6 / 0.9 base ratios).
#[uniffi::export]
pub fn context_stats_plan(request_json: String) -> Option<String> {
    context_stats::plan(&request_json)
}

/// Recompute the derived context-stats fields from a completed base snapshot
/// (`usedTokens`, `windowTokens`, `usagePromptTokens`, `usageCacheHitTokens`,
/// `breakdown`, `memoryReserveTokens`, `autoCompactReserveTokens`, optional
/// `baseWarningRatio` / `baseDangerRatio`). Used once after snapshot restore
/// and by the host `ContextStats` adapter for directly constructed models.
/// Malformed JSON / unknown segment kinds return `None`.
#[uniffi::export]
pub fn context_stats_derive(request_json: String) -> Option<String> {
    context_stats::derive(&request_json)
}

/// Enabled preset contents, their `"\n\n"` join and the composed system prompt
/// (presets → trimmed conversation prompt → ban-English prohibition). This is
/// the single system/preset split rule shared by request assembly, the prompt
/// preview and the context breakdown.
///
/// Request shape: `{presets:[{id,content}], enabledPresetIds:[...],
/// systemPrompt, banEnglishThinking}`. A legacy `banEnglishPrompt` field is
/// ignored: the canonical ban-English prompt lives in Rust
/// (`prompt_assembly::BAN_ENGLISH_THINKING_PROMPT`, P0-5). The result is
/// `{presetContents, presetPromptText, composedSystemPrompt, banEnglishPrompt}`.
#[uniffi::export]
pub fn context_system_preset_plan(request_json: String) -> Option<String> {
    prompt_assembly::system_preset_plan(&request_json)
}

/// Prompt and request assembly rules (P0-5): system blocks for OpenAI/Responses,
/// the single Anthropic system string (legacy newline layout preserved),
/// outgoing message filtering + cross-chat memory injection, the memory
/// target/prefix for the Anthropic path, and the tail-note flag branch.
///
/// Request shape (camelCase): `{protocol:"ANTHROPIC"|"OPENAI"|
/// "OPENAI_RESPONSES", presets, enabledPresetIds, systemPrompt,
/// banEnglishThinking, headContext, modelSwitchContext?, recapIntro, summary?,
/// research, officialDeepSeek, memoryText, messages:[{id, role, content,
/// sendable, hasAttachments}]}`.
/// Result: `{protocol, presetContents, presetPromptText,
/// composedSystemPrompt, banEnglishPrompt, systemBlocks:[{role, kind, text}],
/// anthropicSystem, messages:[{id, role, text, hasAttachments}], hasUser,
/// memoryMessageId, memoryPrefix, tailNote:{includeDate, includeWeekday,
/// dateFromReminder}}`. Malformed JSON, non-object roots, wrong field types
/// and unknown protocols return `None`.
#[uniffi::export]
pub fn prompt_plan(request_json: String) -> Option<String> {
    prompt_assembly::plan(&request_json)
}

/// Per-turn OpenAI/Responses app instructions and insertion index (P0-5).
///
/// Request shape (camelCase): `{roles:[...], independentWeb,
/// webToolCompleted, imageToolCompleted, agentStateInstruction,
/// generateImageTool, serverSearchEnabled, automaticSearch, turnContextNote}`.
/// Result: `{instructions:[...], insertIndex}`. Instructions are returned in
/// the fixed prompt order and inserted before the latest user message (end
/// when there is none). The instruction texts come from `tool_definitions`.
#[uniffi::export]
pub fn prompt_instructions_plan(request_json: String) -> Option<String> {
    prompt_assembly::openai_instructions_plan(&request_json)
}

/// The old `decodePayload(data)`: decode one OpenAI-compatible SSE `data`
/// payload into the compact JSON array of tagged events. Malformed frames
/// yield `Some("[]")`; `[DONE]` yields the `finished` event.
#[uniffi::export]
pub fn decode_payload(data: String) -> Option<String> {
    decode_payload_rules::decode_payload_json(&data)
}

/// The old `renderRanges(source)`: Markdown block boundaries as UTF-16
/// code-unit `[start, end, ...]` pairs for the host's inline Markdown engine.
/// Empty/blank input yields an empty list.
#[uniffi::export]
pub fn render_ranges(source: String) -> Vec<i32> {
    render_ranges_rules::render_ranges(&source)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};
    use chat_runtime::tool_definitions;

        fn json_value(raw: &str) -> Value {
            serde_json::from_str(raw).expect("valid JSON")
        }
    

    #[test]
    fn token_payload_and_render_rules_match_the_device_regression() {
        // Android RustFlowRegression values.
        assert_eq!(token_weight("🦀中".to_string()), 14);
        assert_eq!(token_weight("🦀中\u{0000}".to_string()), 17);
        assert_eq!(token_weight(String::new()), 0);

        assert_eq!(
            decode_payload(r#"{"choices":[{"delta":{"content":"hi"}}]}"#.to_string()).as_deref(),
            Some(r#"[{"kind":"text_delta","value":"hi"}]"#)
        );
        assert_eq!(decode_payload("not json".to_string()).as_deref(), Some("[]"));
        assert_eq!(
            decode_payload("[DONE]".to_string()).as_deref(),
            Some(r#"[{"kind":"finished"}]"#)
        );

        assert_eq!(
            render_ranges("🦀中\u{0000}\n\nA".to_string()),
            vec![0, 4, 6, 7]
        );
        assert_eq!(render_ranges(String::new()), Vec::<i32>::new());
    }


    #[test]
    fn context_stats_plan_derive_and_preset_split_wire_json_and_null_semantics() {
        assert_eq!(token_estimate_from_weight(0), 0);
        assert_eq!(token_estimate_from_weight(6), 1);
        assert_eq!(token_estimate_from_weight(18), 2);
        assert_eq!(token_estimate_from_weight(-6), 1);

        let request = json!({
            "windowTokens": 128000,
            "autoCompactThresholdPercent": 100,
            "systemPromptWeight": 360, // 30 total, 20 preset => system-only 10
            "presetWeight": 240, // 20
            "runtimeWeight": 60, // 5 -> SYSTEM_PROMPT 15
            "messageWeight": 480, // 40
            "outgoingMessageCount": 2, // + 16
            "attachmentTokens": 1024,
            "toolDeclarationTokens": 40,
            "toolHistoryTokens": 7,
            "memoryWeight": 24, // 2
            "usageReplies": 1,
            "usagePromptTokens": 900,
            "usageCacheHitTokens": 200,
            "totalContentWeight": 600, // 50
            "localAttachmentTokens": 1024
        })
        .to_string();
        let plan = json_value(&context_stats_plan(request).expect("context stats plan"));
        assert_eq!(plan["windowTokens"], json!(128000));
        assert_eq!(plan["usedTokens"], json!(1164));
        assert_eq!(plan["totalTokens"], json!(1074));
        assert_eq!(plan["autoCompactReserveTokens"], json!(32000));
        assert_eq!(plan["autoCompactThresholdTokens"], json!(96000));
        assert_eq!(plan["autoCompactRemainingTokens"], json!(94836));
        assert_eq!(plan["freeTokens"], json!(94836));
        assert_eq!(plan["ratio"], json!(1164.0 / 128000.0));
        assert_eq!(plan["percent"], json!(0));
        assert_eq!(plan["warningRatio"], json!(0.75));
        assert_eq!(plan["dangerRatio"], json!(0.875));
        assert_eq!(plan["usagePromptTokens"], json!(900));
        assert_eq!(plan["usageCacheHitTokens"], json!(200));
        assert!((plan["usageCacheHitRatio"].as_f64().unwrap() - 200.0 / 900.0).abs() < 1e-6);
        assert_eq!(
            plan["breakdown"],
            json!([
                {"kind": "SYSTEM_PROMPT", "tokens": 15},
                {"kind": "PRESETS", "tokens": 20},
                {"kind": "MESSAGES", "tokens": 56},
                {"kind": "ATTACHMENTS", "tokens": 1024},
                {"kind": "TOOL_DECLARATIONS", "tokens": 40},
                {"kind": "TOOL_HISTORY", "tokens": 7},
                {"kind": "MEMORY", "tokens": 2}
            ])
        );
        assert_eq!(
            plan["segments"].as_array().unwrap().last().unwrap(),
            &json!({"kind": "FREE_SPACE", "tokens": 94836, "used": false})
        );
        assert_eq!(
            plan["groups"]["config"],
            json!([
                {"kind": "TOOL_DECLARATIONS", "tokens": 40},
                {"kind": "PRESETS", "tokens": 20},
                {"kind": "SYSTEM_PROMPT", "tokens": 15}
            ])
        );
        assert_eq!(
            plan["groups"]["session"],
            json!([
                {"kind": "ATTACHMENTS", "tokens": 1024},
                {"kind": "MESSAGES", "tokens": 56},
                {"kind": "TOOL_HISTORY", "tokens": 7},
                {"kind": "MEMORY", "tokens": 2}
            ])
        );

        // Snapshot restore path: derive from the base fields only.
        let derive_request = json!({
            "usedTokens": plan["usedTokens"],
            "windowTokens": plan["windowTokens"],
            "usagePromptTokens": plan["usagePromptTokens"],
            "usageCacheHitTokens": plan["usageCacheHitTokens"],
            "breakdown": plan["breakdown"],
            "memoryReserveTokens": plan["memoryReserveTokens"],
            "autoCompactReserveTokens": plan["autoCompactReserveTokens"]
        })
        .to_string();
        let derived = json_value(&context_stats_derive(derive_request).expect("derive"));
        for field in [
            "ratio",
            "percent",
            "autoCompactThresholdTokens",
            "autoCompactRemainingTokens",
            "warningRatio",
            "dangerRatio",
            "freeTokens",
            "segments",
            "usageCacheHitRatio",
            "groups",
        ] {
            assert_eq!(derived[field], plan[field], "derive mismatch: {field}");
        }

        // System/preset split shared by request assembly and stats.
        let split = json_value(
            &context_system_preset_plan(
                json!({
                    "presets": [
                        {"id": "p1", "name": "One", "content": "A"},
                        {"id": "p2", "content": "B"},
                        {"id": "p3", "content": "   "},
                        {"id": "p4", "content": "off"}
                    ],
                    "enabledPresetIds": ["p3", "p2", "p1"],
                    "systemPrompt": "  Sys  ",
                    "banEnglishThinking": true
                })
                .to_string(),
            )
            .expect("system/preset plan"),
        );
        assert_eq!(split["presetContents"], json!(["A", "B"]));
        assert_eq!(split["presetPromptText"], json!("A\n\nB"));
        assert_eq!(
            split["composedSystemPrompt"],
            json!(format!(
                "A\n\nB\n\nSys\n\n{}",
                prompt_assembly::BAN_ENGLISH_THINKING_PROMPT
            ))
        );
        assert_eq!(
            split["banEnglishPrompt"],
            json!(prompt_assembly::BAN_ENGLISH_THINKING_PROMPT)
        );

        // Null semantics: malformed/non-object JSON, wrong types, missing ban text,
        // unknown segment kinds.
        assert_eq!(context_stats_plan("not json".to_string()), None);
        assert_eq!(context_stats_plan("[]".to_string()), None);
        assert_eq!(
            context_stats_plan(r#"{"windowTokens":"128000"}"#.to_string()),
            None
        );
        assert_eq!(context_stats_derive("not json".to_string()), None);
        assert_eq!(
            context_stats_derive(
                r#"{"breakdown":[{"kind":"NOT_A_KIND","tokens":1}]}"#.to_string()
            ),
            None
        );
        // Legacy host-supplied ban text is ignored; enabling the ban uses the
        // canonical Rust prompt even when the legacy field is blank.
        assert!(context_system_preset_plan(
            json!({"banEnglishThinking": true, "banEnglishPrompt": " "}).to_string()
        )
        .is_some());
        assert_eq!(context_system_preset_plan("[]".to_string()), None);

        // P0-5 prompt plan: Anthropic system + tail flags + memory target and
        // OpenAI system blocks/messages from one FFI entry point.
        let prompt = json_value(
            &prompt_plan(
                json!({
                    "protocol": "ANTHROPIC",
                    "presets": [{"id": "p1", "content": "Preset"}],
                    "enabledPresetIds": ["p1"],
                    "systemPrompt": "Sys",
                    "banEnglishThinking": true,
                    "headContext": "HEAD",
                    "modelSwitchContext": "SWITCH",
                    "recapIntro": "RECAP:",
                    "summary": "SUMMARY",
                    "officialDeepSeek": true,
                    "memoryText": "MEMORY",
                    "messages": [
                        {"id": "u1", "role": "user", "content": "first", "sendable": true, "hasAttachments": false},
                        {"id": "u2", "role": "user", "content": "second", "sendable": true, "hasAttachments": false}
                    ]
                })
                .to_string(),
            )
            .expect("prompt plan"),
        );
        assert_eq!(
            prompt["anthropicSystem"],
            json!(format!(
                "Preset\n\nSys\n\n{}\nHEAD\n\nSWITCH\n\n\nRECAP:SUMMARY",
                prompt_assembly::BAN_ENGLISH_THINKING_PROMPT
            ))
        );
        assert_eq!(
            prompt["tailNote"],
            json!({"includeDate": false, "includeWeekday": false, "dateFromReminder": true})
        );
        assert_eq!(prompt["memoryMessageId"], json!("u2"));
        assert_eq!(prompt["memoryPrefix"], json!("MEMORY\n\n"));
        assert_eq!(prompt["messages"][1]["text"], json!("MEMORY\n\nsecond"));
        assert_eq!(prompt["hasUser"], json!(true));
        assert_eq!(prompt_plan("not json".to_string()), None);
        assert_eq!(prompt_plan("[]".to_string()), None);
        assert_eq!(
            prompt_plan(json!({"protocol": "GEMINI"}).to_string()),
            None
        );

        let instructions = json_value(
            &prompt_instructions_plan(
                json!({
                    "roles": ["system", "user", "assistant"],
                    "webToolCompleted": true,
                    "turnContextNote": "NOTE"
                })
                .to_string(),
            )
            .expect("instructions plan"),
        );
        assert_eq!(
            instructions["instructions"],
            json!([tool_definitions::WEB_ANSWER_INSTRUCTION, "NOTE"])
        );
        assert_eq!(instructions["insertIndex"], json!(1));
        assert_eq!(
            prompt_instructions_plan("not json".to_string()),
            None
        );
        // A valid empty plan still yields zeroed stats (never None for `{}`).
        assert_eq!(
            json_value(&context_stats_plan("{}".to_string()).unwrap())["usedTokens"],
            json!(0)
        );
    }

}
