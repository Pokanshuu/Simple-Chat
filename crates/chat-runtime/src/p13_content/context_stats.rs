//! Context-usage accounting and derived metrics (P0-1, migrated from Kotlin).
//!
//! Rust owns the shared rules of the context panel and the auto-compaction
//! trigger inputs:
//! - twelfths-of-a-token weight rounding (`from_weight`; `TokenEstimate.fromWeight`
//!   delegates here through `token_estimate_from_weight`);
//! - bucket assembly/order (`SYSTEM_PROMPT`, `PRESETS`, `COMPACTED_HISTORY`,
//!   `MESSAGES`, `ATTACHMENTS`, `TOOL_DECLARATIONS`, `TOOL_HISTORY`, `MEMORY`,
//!   zero buckets omitted), the per-message +8 overhead, system/runtime fold,
//!   `usedTokens` reconciliation, `totalTokens`, `compactedTokenSaving`;
//! - auto-compaction reserve/threshold/remaining, warning/danger ratios, free
//!   space, the progress segment list (used → memory reserve → auto-compaction
//!   reserve → free) and the per-group (CONFIG / SESSION) sorted breakdown;
//! - cumulative cache-hit ratio and usage field pass-through.
//!
//! The host (Kotlin/Swift) still collects the inputs: it scans messages, caches
//! text weights, runs the existing Rust attachment/tool estimators, aggregates
//! usage/timing numbers and supplies localized prompt templates (recap intro,
//! runtime notes). The system/preset split moved to `prompt_assembly` in P0-5;
//! token estimation of message/attachment text stays on the host side of this
//! boundary; see docs/CONTEXT-STATS.md.
//!
//! Wire contract (camelCase JSON):
//! - `plan(requestJson) -> Option<String>`: raw collected weights/counts in,
//!   complete `ContextStats` JSON out (base fields + derived fields). Malformed
//!   JSON / wrong field types or non-object roots return `None`; missing fields
//!   use zero/false defaults, except `autoCompactThresholdPercent` (100 sentinel)
//!   and the base warning/danger ratios (0.6 / 0.9).
//! - `derive(requestJson) -> Option<String>`: base `ContextStats` fields in,
//!   derived fields out. Used after snapshot restore so a completed snapshot
//!   yields the same numbers without re-running input collection.
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};

use crate::p13_states::chat_context_stats_state::ContextSegmentKind;
use crate::p13_sync::context_compaction_thresholds;

/// Kotlin `DefaultAutoCompactThresholdSentinel` ("keep the default 32k reserve").
const DEFAULT_THRESHOLD_PERCENT: i32 = 100;
/// Kotlin `ContextWarningRatio` / `ContextDangerRatio` fallbacks.
const DEFAULT_WARNING_RATIO: f32 = 0.6;
const DEFAULT_DANGER_RATIO: f32 = 0.9;
/// Kotlin `outgoing.size * 8`: fixed per-message request overhead.
const MESSAGE_OVERHEAD_TOKENS: i64 = 8;

/// Kotlin `TokenEstimate.fromWeight`: round accumulated twelfths-of-a-token
/// weights into whole tokens, never below 1 for a non-zero weight.
pub fn from_weight(weight: i64) -> i32 {
    if weight == 0 {
        return 0;
    }
    (weight as f64 / 12.0).round().max(1.0).min(i32::MAX as f64) as i32
}

fn clamp_i32(value: i64) -> i32 {
    value.clamp(i32::MIN as i64, i32::MAX as i64) as i32
}

/// Parse a JSON object request. Structs can be deserialized from a JSON array
/// (positional fields), so the root shape is checked explicitly: only objects
/// are accepted requests, matching the old `requestJson` contract.
fn parse_request<T: DeserializeOwned>(request_json: &str) -> Option<T> {
    let value: serde_json::Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    serde_json::from_value(value).ok()
}

// ---------------------------------------------------------------------------
// Stats plan
// ---------------------------------------------------------------------------

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct StatsRequest {
    window_tokens: i32,
    /// Persisted slider setting; `None` keeps the 100 sentinel.
    auto_compact_threshold_percent: Option<i32>,
    /// Explicit reserve override; when absent the reserve is derived from the
    /// window and `autoCompactThresholdPercent` with the shared threshold math.
    auto_compact_reserve_tokens: Option<i32>,
    memory_reserve_tokens: i32,

    // Raw twelfths-of-a-token weights collected (and cached) by the host.
    /// Weight of the complete system text: composed prompt + head context +
    /// model-switch context. Presets are subtracted inside the plan.
    system_prompt_weight: i64,
    /// Weight of the joined preset text (`presetPromptText`).
    preset_weight: i64,
    /// Weight of `prompt_recap_intro + summary` (0 without compaction).
    summary_weight: i64,
    /// Sum of the outgoing messages' cached text weights.
    message_weight: i64,
    /// Number of outgoing messages (each adds the fixed 8-token overhead).
    outgoing_message_count: i32,
    /// Sum of the non-blank runtime/time note weights.
    runtime_weight: i64,
    /// Weight of the injected memory plus its trailing `"\n\n"` (0 if not sent).
    memory_weight: i64,

    // Token numbers already produced by the host / other Rust estimators.
    attachment_tokens: i32,
    tool_declaration_tokens: i32,
    tool_history_tokens: i32,

    // Local totals.
    total_content_weight: i64,
    local_attachment_tokens: i32,
    /// Weight of the messages covered by the active summary; `None` when there
    /// is no compaction boundary in the current path (saving stays 0).
    compacted_covered_weight: Option<i64>,
    compacted_covered_attachment_tokens: i32,

    // Pass-through metadata.
    message_count: i32,
    avg_ttft_ms: Option<i64>,
    avg_tps: Option<f32>,
    total_thinking_seconds: Option<i64>,
    has_compaction: bool,
    usage_replies: i32,
    usage_prompt_tokens: i32,
    usage_completion_tokens: i32,
    usage_cache_hit_tokens: i32,
    unknown_attachment_count: i32,

    // Base warning/danger rules (host mirrors the Kotlin constants).
    base_warning_ratio: Option<f32>,
    base_danger_ratio: Option<f32>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct DeriveRequest {
    used_tokens: i32,
    window_tokens: i32,
    usage_prompt_tokens: i32,
    usage_cache_hit_tokens: i32,
    breakdown: Vec<BreakdownItem>,
    memory_reserve_tokens: i32,
    auto_compact_reserve_tokens: i32,
    base_warning_ratio: Option<f32>,
    base_danger_ratio: Option<f32>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct BreakdownItem {
    kind: ContextSegmentKind,
    tokens: i32,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
struct SegmentItem {
    kind: ContextSegmentKind,
    tokens: i32,
    used: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
struct GroupsOutput {
    config: Vec<BreakdownItem>,
    session: Vec<BreakdownItem>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct DerivedOutput {
    ratio: f32,
    percent: i32,
    auto_compact_threshold_tokens: i32,
    auto_compact_remaining_tokens: i32,
    warning_ratio: f32,
    danger_ratio: f32,
    free_tokens: i32,
    segments: Vec<SegmentItem>,
    usage_cache_hit_ratio: Option<f32>,
    groups: GroupsOutput,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PlanOutput {
    used_tokens: i32,
    window_tokens: i32,
    message_count: i32,
    total_tokens: i32,
    compacted_token_saving: i32,
    avg_ttft_ms: Option<i64>,
    avg_tps: Option<f32>,
    total_thinking_seconds: Option<i64>,
    has_compaction: bool,
    usage_replies: i32,
    usage_prompt_tokens: i32,
    usage_completion_tokens: i32,
    usage_cache_hit_tokens: i32,
    breakdown: Vec<BreakdownItem>,
    memory_reserve_tokens: i32,
    auto_compact_reserve_tokens: i32,
    unknown_attachment_count: i32,
    ratio: f32,
    percent: i32,
    auto_compact_threshold_tokens: i32,
    auto_compact_remaining_tokens: i32,
    warning_ratio: f32,
    danger_ratio: f32,
    free_tokens: i32,
    segments: Vec<SegmentItem>,
    usage_cache_hit_ratio: Option<f32>,
    groups: GroupsOutput,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Group {
    Config,
    Session,
}

/// Whether a segment kind is real context usage (vs. reserve/free display
/// space). Mirrors Kotlin `UsedContextSegmentKinds`; the legacy combined
/// `ToolCalls` bucket is neither used nor grouped.
fn is_used(kind: ContextSegmentKind) -> bool {
    matches!(
        kind,
        ContextSegmentKind::SystemPrompt
            | ContextSegmentKind::Presets
            | ContextSegmentKind::CompactedHistory
            | ContextSegmentKind::Messages
            | ContextSegmentKind::Attachments
            | ContextSegmentKind::ToolDeclarations
            | ContextSegmentKind::ToolHistory
            | ContextSegmentKind::Memory
    )
}

fn group_of(kind: ContextSegmentKind) -> Option<Group> {
    match kind {
        ContextSegmentKind::SystemPrompt
        | ContextSegmentKind::Presets
        | ContextSegmentKind::ToolDeclarations => Some(Group::Config),
        ContextSegmentKind::CompactedHistory
        | ContextSegmentKind::Messages
        | ContextSegmentKind::Attachments
        | ContextSegmentKind::ToolHistory
        | ContextSegmentKind::Memory => Some(Group::Session),
        ContextSegmentKind::MemoryReserve
        | ContextSegmentKind::AutoCompactReserve
        | ContextSegmentKind::FreeSpace
        | ContextSegmentKind::ToolCalls => None,
    }
}

/// One display group, sorted by tokens descending; ties keep the request /
/// display order (`breakdown` order).
fn sorted_group(breakdown: &[&BreakdownItem], want: Group) -> Vec<BreakdownItem> {
    let mut items: Vec<(usize, &BreakdownItem)> = breakdown
        .iter()
        .enumerate()
        .filter(|(_, item)| group_of(item.kind) == Some(want))
        .map(|(index, item)| (index, *item))
        .collect();
    items.sort_by(|(left_index, left), (right_index, right)| {
        right
            .tokens
            .cmp(&left.tokens)
            .then(left_index.cmp(right_index))
    });
    items.into_iter().map(|(_, item)| item.clone()).collect()
}

fn derive_from(request: &DeriveRequest) -> DerivedOutput {
    let base_warning = request.base_warning_ratio.unwrap_or(DEFAULT_WARNING_RATIO);
    let base_danger = request.base_danger_ratio.unwrap_or(DEFAULT_DANGER_RATIO);

    let threshold = clamp_i32(
        (request.window_tokens as i64
            - request.auto_compact_reserve_tokens as i64
            - request.memory_reserve_tokens as i64)
            .max(0),
    );
    let remaining = clamp_i32((threshold as i64 - request.used_tokens as i64).max(0));
    let free = clamp_i32(
        (request.window_tokens as i64
            - request.used_tokens as i64
            - request.auto_compact_reserve_tokens as i64
            - request.memory_reserve_tokens as i64)
            .max(0),
    );
    let ratio = if request.window_tokens <= 0 {
        0.0f32
    } else {
        (request.used_tokens as f32 / request.window_tokens as f32).clamp(0.0, 1.0)
    };
    let percent = (ratio * 100.0) as i32;
    let warning = if request.window_tokens <= 0 || request.auto_compact_reserve_tokens <= 0 {
        base_warning
    } else {
        (threshold as f32 / request.window_tokens as f32).clamp(0.05, 0.95)
    };
    let danger = if request.auto_compact_reserve_tokens <= 0 {
        base_danger
    } else {
        (warning + (1.0 - warning) * 0.5).clamp(warning, 0.99)
    };
    let cache_hit_ratio = if request.usage_prompt_tokens > 0 && request.usage_cache_hit_tokens > 0 {
        Some(
            (request.usage_cache_hit_tokens as f32 / request.usage_prompt_tokens as f32)
                .clamp(0.0, 1.0),
        )
    } else {
        None
    };

    let used: Vec<&BreakdownItem> = request
        .breakdown
        .iter()
        .filter(|item| is_used(item.kind) && item.tokens > 0)
        .collect();
    let mut segments: Vec<SegmentItem> = used
        .iter()
        .map(|item| SegmentItem {
            kind: item.kind,
            tokens: item.tokens,
            used: true,
        })
        .collect();
    if request.memory_reserve_tokens > 0 {
        segments.push(SegmentItem {
            kind: ContextSegmentKind::MemoryReserve,
            tokens: request.memory_reserve_tokens,
            used: false,
        });
    }
    if request.auto_compact_reserve_tokens > 0 {
        segments.push(SegmentItem {
            kind: ContextSegmentKind::AutoCompactReserve,
            tokens: request.auto_compact_reserve_tokens,
            used: false,
        });
    }
    if free > 0 {
        segments.push(SegmentItem {
            kind: ContextSegmentKind::FreeSpace,
            tokens: free,
            used: false,
        });
    }

    DerivedOutput {
        ratio,
        percent,
        auto_compact_threshold_tokens: threshold,
        auto_compact_remaining_tokens: remaining,
        warning_ratio: warning,
        danger_ratio: danger,
        free_tokens: free,
        segments,
        usage_cache_hit_ratio: cache_hit_ratio,
        groups: GroupsOutput {
            config: sorted_group(&used, Group::Config),
            session: sorted_group(&used, Group::Session),
        },
    }
}

fn push_bucket(breakdown: &mut Vec<BreakdownItem>, kind: ContextSegmentKind, tokens: i64) {
    if tokens > 0 {
        breakdown.push(BreakdownItem {
            kind,
            tokens: clamp_i32(tokens),
        });
    }
}

/// Complete context stats from the host's collected weights/counts.
///
/// `None` only for malformed JSON, a non-object root or a field of the wrong
/// type; a valid empty request yields the zeroed stats (`usedTokens = 0`,
/// warning/danger fallbacks, empty segments/groups).
pub fn plan(request_json: &str) -> Option<String> {
    let request: StatsRequest = parse_request(request_json)?;

    let auto_compact_reserve_tokens = match request.auto_compact_reserve_tokens {
        Some(reserve) => reserve,
        None => {
            let percent = request
                .auto_compact_threshold_percent
                .unwrap_or(DEFAULT_THRESHOLD_PERCENT);
            context_compaction_thresholds::recent_token_budget(request.window_tokens, None, percent)
        }
    };

    // Rounded bucket token values. The system bucket is everything in the
    // full system weight minus the preset share (never negative), then the
    // per-turn runtime notes fold into SYSTEM_PROMPT.
    let system_prompt_tokens = from_weight(request.system_prompt_weight) as i64;
    let preset_tokens = from_weight(request.preset_weight) as i64;
    let system_only_tokens = (system_prompt_tokens - preset_tokens).max(0);
    let runtime_tokens = from_weight(request.runtime_weight) as i64;
    let compacted_tokens = from_weight(request.summary_weight) as i64;
    let message_tokens =
        from_weight(request.message_weight) as i64 + request.outgoing_message_count as i64 * MESSAGE_OVERHEAD_TOKENS;
    let memory_tokens = from_weight(request.memory_weight) as i64;

    let mut breakdown = Vec::new();
    push_bucket(
        &mut breakdown,
        ContextSegmentKind::SystemPrompt,
        system_only_tokens + runtime_tokens,
    );
    push_bucket(&mut breakdown, ContextSegmentKind::Presets, preset_tokens);
    push_bucket(
        &mut breakdown,
        ContextSegmentKind::CompactedHistory,
        compacted_tokens,
    );
    push_bucket(&mut breakdown, ContextSegmentKind::Messages, message_tokens);
    push_bucket(
        &mut breakdown,
        ContextSegmentKind::Attachments,
        request.attachment_tokens as i64,
    );
    push_bucket(
        &mut breakdown,
        ContextSegmentKind::ToolDeclarations,
        request.tool_declaration_tokens as i64,
    );
    push_bucket(
        &mut breakdown,
        ContextSegmentKind::ToolHistory,
        request.tool_history_tokens as i64,
    );
    push_bucket(&mut breakdown, ContextSegmentKind::Memory, memory_tokens);

    let used_tokens = clamp_i32(breakdown.iter().map(|item| item.tokens as i64).sum());
    let total_tokens = clamp_i32(
        from_weight(request.total_content_weight) as i64
            + request.local_attachment_tokens as i64,
    );
    let compacted_token_saving = match request.compacted_covered_weight {
        Some(covered_weight) => clamp_i32(
            from_weight(covered_weight) as i64
                + request.compacted_covered_attachment_tokens as i64
                - from_weight(request.summary_weight) as i64,
        ),
        None => 0,
    };

    let derive_request = DeriveRequest {
        used_tokens,
        window_tokens: request.window_tokens,
        usage_prompt_tokens: request.usage_prompt_tokens,
        usage_cache_hit_tokens: request.usage_cache_hit_tokens,
        breakdown: breakdown.clone(),
        memory_reserve_tokens: request.memory_reserve_tokens,
        auto_compact_reserve_tokens,
        base_warning_ratio: request.base_warning_ratio,
        base_danger_ratio: request.base_danger_ratio,
    };
    let derived = derive_from(&derive_request);
    let output = PlanOutput {
        used_tokens,
        window_tokens: request.window_tokens,
        message_count: request.message_count,
        total_tokens,
        compacted_token_saving,
        avg_ttft_ms: request.avg_ttft_ms,
        avg_tps: request.avg_tps,
        total_thinking_seconds: request.total_thinking_seconds,
        has_compaction: request.has_compaction,
        usage_replies: request.usage_replies,
        usage_prompt_tokens: request.usage_prompt_tokens,
        usage_completion_tokens: request.usage_completion_tokens,
        usage_cache_hit_tokens: request.usage_cache_hit_tokens,
        breakdown,
        memory_reserve_tokens: request.memory_reserve_tokens,
        auto_compact_reserve_tokens,
        unknown_attachment_count: request.unknown_attachment_count,
        ratio: derived.ratio,
        percent: derived.percent,
        auto_compact_threshold_tokens: derived.auto_compact_threshold_tokens,
        auto_compact_remaining_tokens: derived.auto_compact_remaining_tokens,
        warning_ratio: derived.warning_ratio,
        danger_ratio: derived.danger_ratio,
        free_tokens: derived.free_tokens,
        segments: derived.segments,
        usage_cache_hit_ratio: derived.usage_cache_hit_ratio,
        groups: derived.groups,
    };
    serde_json::to_string(&output).ok()
}

/// Derived fields for a completed (base) stats snapshot.
///
/// Used by the host's `ContextStats` adapter after a snapshot restore (and by
/// tests) so plan and restore share one derivation. `breakdown` entries that
/// are not used kinds or are non-positive are ignored, exactly like the old
/// `segments` / `usedForGroup` getters.
pub fn derive(request_json: &str) -> Option<String> {
    let request: DeriveRequest = parse_request(request_json)?;
    let derived = derive_from(&request);
    serde_json::to_string(&derived).ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn plan_value(request: Value) -> Value {
        let raw = plan(&request.to_string()).expect("plan should succeed");
        serde_json::from_str(&raw).expect("plan JSON")
    }

    fn derive_value(request: Value) -> Value {
        let raw = derive(&request.to_string()).expect("derive should succeed");
        serde_json::from_str(&raw).expect("derive JSON")
    }

    fn kinds(value: &Value, field: &str) -> Vec<String> {
        value[field]
            .as_array()
            .unwrap()
            .iter()
            .map(|item| item["kind"].as_str().unwrap().to_owned())
            .collect()
    }

    fn tokens(value: &Value, field: &str, kind: &str) -> i64 {
        value[field]
            .as_array()
            .unwrap()
            .iter()
            .find(|item| item["kind"] == kind)
            .unwrap_or_else(|| panic!("missing {kind} in {field}"))["tokens"]
            .as_i64()
            .unwrap()
    }

    // --- weight rounding ---------------------------------------------------

    #[test]
    fn from_weight_matches_kotlin_rounding_and_floor() {
        assert_eq!(from_weight(0), 0);
        // Non-zero weights always yield at least 1 token.
        assert_eq!(from_weight(1), 1);
        assert_eq!(from_weight(3), 1);
        assert_eq!(from_weight(6), 1); // 0.5 rounds up (Math.round)
        assert_eq!(from_weight(9), 1);
        assert_eq!(from_weight(12), 1);
        assert_eq!(from_weight(15), 1);
        assert_eq!(from_weight(18), 2);
        assert_eq!(from_weight(24), 2);
        assert_eq!(from_weight(30), 3);
        assert_eq!(from_weight(36), 3);
        // Negative inputs still clamp to 1 for non-zero (old coerceAtLeast(1)).
        assert_eq!(from_weight(-6), 1);
        assert_eq!(from_weight(-60), 1);
    }
    // --- plan: breakdown, order and totals ---------------------------------

    #[test]
    fn used_segments_preserve_request_order_and_skip_empty_categories() {
        let value = plan_value(json!({
            "windowTokens": 1000,
            "autoCompactReserveTokens": 0,
            "systemPromptWeight": 1440, // 120 tokens
            "presetWeight": 0,
            "messageWeight": 10800, // 900
            "outgoingMessageCount": 0,
            "attachmentTokens": 200,
            "toolDeclarationTokens": 40
        }));
        assert_eq!(
            kinds(&value, "breakdown"),
            ["SYSTEM_PROMPT", "MESSAGES", "ATTACHMENTS", "TOOL_DECLARATIONS"]
        );
        assert_eq!(value["usedTokens"], json!(1260));
        assert_eq!(kinds(&value, "segments"), kinds(&value, "breakdown"));
        assert!(value["segments"]
            .as_array()
            .unwrap()
            .iter()
            .all(|item| item["used"] == true));
    }

    #[test]
    fn per_turn_notes_fold_into_system_prompt_and_memory_stays_separate() {
        let value = plan_value(json!({
            "windowTokens": 10000,
            "autoCompactReserveTokens": 0,
            "systemPromptWeight": 120, // 10
            "runtimeWeight": 60, // 5
            "messageWeight": 240, // 20
            "toolDeclarationTokens": 30,
            "memoryWeight": 480 // 40
        }));
        assert_eq!(
            kinds(&value, "breakdown"),
            ["SYSTEM_PROMPT", "MESSAGES", "TOOL_DECLARATIONS", "MEMORY"]
        );
        assert_eq!(tokens(&value, "breakdown", "SYSTEM_PROMPT"), 15);
        assert_eq!(tokens(&value, "breakdown", "MEMORY"), 40);
        assert_eq!(value["usedTokens"], json!(105));
    }

    #[test]
    fn system_presets_tools_and_history_are_separate_buckets_with_one_total() {
        let value = plan_value(json!({
            "windowTokens": 100000,
            "autoCompactReserveTokens": 0,
            "systemPromptWeight": 300, // 25 full; minus 25 preset => 0
            "presetWeight": 300, // 25
            "runtimeWeight": 60, // 5 -> SYSTEM_PROMPT = 5
            "summaryWeight": 60, // 5
            "messageWeight": 240, // 20
            "attachmentTokens": 7,
            "toolDeclarationTokens": 3,
            "toolHistoryTokens": 4,
            "memoryWeight": 24 // 2
        }));
        assert_eq!(
            kinds(&value, "breakdown"),
            [
                "SYSTEM_PROMPT",
                "PRESETS",
                "COMPACTED_HISTORY",
                "MESSAGES",
                "ATTACHMENTS",
                "TOOL_DECLARATIONS",
                "TOOL_HISTORY",
                "MEMORY"
            ]
        );
        assert_eq!(tokens(&value, "breakdown", "SYSTEM_PROMPT"), 5);
        assert_eq!(tokens(&value, "breakdown", "PRESETS"), 25);
        assert_eq!(value["usedTokens"], json!(71));
        let used_segments: Vec<&str> = value["segments"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|item| item["used"] == true)
            .map(|item| item["kind"].as_str().unwrap())
            .collect();
        assert_eq!(used_segments, kinds(&value, "breakdown"));
        // The window is far from full, so free space follows the used buckets.
        assert_eq!(
            value["segments"].as_array().unwrap().last().unwrap()["kind"],
            json!("FREE_SPACE")
        );
    }

    #[test]
    fn preset_split_subtracts_from_full_system_weight_without_underflow() {
        // Full system weight rounds to 20, preset to 15 => system-only 5.
        let value = plan_value(json!({
            "windowTokens": 10000,
            "autoCompactReserveTokens": 0,
            "systemPromptWeight": 240,
            "presetWeight": 180,
            "runtimeWeight": 60
        }));
        assert_eq!(tokens(&value, "breakdown", "SYSTEM_PROMPT"), 10); // 5 + 5 runtime
        assert_eq!(tokens(&value, "breakdown", "PRESETS"), 15);

        // Preset weight larger than the full system weight clamps system-only at 0.
        let value = plan_value(json!({
            "windowTokens": 10000,
            "autoCompactReserveTokens": 0,
            "systemPromptWeight": 60, // 5
            "presetWeight": 180 // 15
        }));
        assert_eq!(kinds(&value, "breakdown"), ["PRESETS"]);
        assert_eq!(tokens(&value, "breakdown", "PRESETS"), 15);
        assert_eq!(value["usedTokens"], json!(15));
    }

    #[test]
    fn message_overhead_and_rounding_are_owned_by_rust() {
        // messageWeight 48 -> 4 tokens; 2 outgoing messages add 2 * 8 = 16.
        let value = plan_value(json!({
            "windowTokens": 10000,
            "autoCompactReserveTokens": 0,
            "messageWeight": 48,
            "outgoingMessageCount": 2
        }));
        assert_eq!(tokens(&value, "breakdown", "MESSAGES"), 20);
        // Zero-weight messages still cost the fixed overhead.
        let value = plan_value(json!({
            "windowTokens": 10000,
            "autoCompactReserveTokens": 0,
            "messageWeight": 0,
            "outgoingMessageCount": 3
        }));
        assert_eq!(tokens(&value, "breakdown", "MESSAGES"), 24);
    }

    #[test]
    fn local_totals_and_compaction_saving() {
        let value = plan_value(json!({
            "windowTokens": 128000,
            "autoCompactReserveTokens": 0,
            "totalContentWeight": 360, // 30
            "localAttachmentTokens": 1024,
            "summaryWeight": 120, // 10
            "compactedCoveredWeight": 240, // 20
            "compactedCoveredAttachmentTokens": 5,
            "hasCompaction": true
        }));
        assert_eq!(value["totalTokens"], json!(30 + 1024));
        assert_eq!(value["compactedTokenSaving"], json!(20 + 5 - 10));
        assert_eq!(value["hasCompaction"], json!(true));

        // No compaction boundary in the current path => saving 0.
        let value = plan_value(json!({
            "windowTokens": 128000,
            "autoCompactReserveTokens": 0,
            "summaryWeight": 120,
            "compactedCoveredWeight": null,
            "hasCompaction": true
        }));
        assert_eq!(value["compactedTokenSaving"], json!(0));
        let value = plan_value(json!({
            "windowTokens": 128000,
            "autoCompactReserveTokens": 0
        }));
        assert_eq!(value["totalTokens"], json!(0));
        assert_eq!(value["compactedTokenSaving"], json!(0));
    }

    // --- derived metrics ---------------------------------------------------

    #[test]
    fn reserve_and_free_space_do_not_affect_used_percentage() {
        let value = plan_value(json!({
            "windowTokens": 100,
            "autoCompactReserveTokens": 20,
            "messageWeight": 720, // 60
            "outgoingMessageCount": 0
        }));
        assert_eq!(value["ratio"], json!(0.6));
        assert_eq!(value["percent"], json!(60));
        assert_eq!(value["freeTokens"], json!(20));
        assert_eq!(value["autoCompactThresholdTokens"], json!(80));
        assert_eq!(value["autoCompactRemainingTokens"], json!(20));
        assert_eq!(value["warningRatio"], json!(0.8));
        assert_eq!(value["dangerRatio"], json!(0.9));
        assert_eq!(
            kinds(&value, "segments"),
            ["MESSAGES", "AUTO_COMPACT_RESERVE", "FREE_SPACE"]
        );
        assert_eq!(
            value["segments"],
            json!([
                {"kind": "MESSAGES", "tokens": 60, "used": true},
                {"kind": "AUTO_COMPACT_RESERVE", "tokens": 20, "used": false},
                {"kind": "FREE_SPACE", "tokens": 20, "used": false}
            ])
        );
        // usedTokens never includes reserves/free.
        assert_eq!(value["usedTokens"], json!(60));
    }

    #[test]
    fn memory_reserve_is_displayed_before_auto_reserve_and_shrinks_threshold() {
        let value = plan_value(json!({
            "windowTokens": 1000,
            "autoCompactReserveTokens": 100,
            "memoryReserveTokens": 50,
            "usedTokens": 0, // ignored by plan; kept for derive tests
            "messageWeight": 840, // 70
            "outgoingMessageCount": 0
        }));
        assert_eq!(value["autoCompactThresholdTokens"], json!(850));
        assert_eq!(value["autoCompactRemainingTokens"], json!(780));
        assert_eq!(value["freeTokens"], json!(780));
        assert_eq!(
            kinds(&value, "segments"),
            [
                "MESSAGES",
                "MEMORY_RESERVE",
                "AUTO_COMPACT_RESERVE",
                "FREE_SPACE"
            ]
        );
        assert_eq!(value["segments"][1]["used"], json!(false));
        assert_eq!(value["segments"][2]["used"], json!(false));
        assert_eq!(value["segments"][3]["used"], json!(false));
        assert_eq!(value["usedTokens"], json!(70));
    }

    #[test]
    fn auto_compact_remaining_clamps_at_zero_and_free_clamps_at_zero() {
        let value = plan_value(json!({
            "windowTokens": 100,
            "autoCompactReserveTokens": 100,
            "messageWeight": 1440, // 120 used
            "outgoingMessageCount": 0
        }));
        assert_eq!(value["autoCompactThresholdTokens"], json!(0));
        assert_eq!(value["autoCompactRemainingTokens"], json!(0));
        assert_eq!(value["freeTokens"], json!(0));
        assert_eq!(value["ratio"], json!(1.0));
        assert_eq!(value["percent"], json!(100));
        // threshold 0 / window 100 -> 0, clamped up to the 0.05 floor.
        assert_eq!(value["warningRatio"], json!(0.05));
        assert_eq!(value["dangerRatio"], json!(0.525));
        // No FREE_SPACE segment when free is 0, but the positive reserve stays.
        assert_eq!(kinds(&value, "segments"), ["MESSAGES", "AUTO_COMPACT_RESERVE"]);
    }

    #[test]
    fn auto_compact_reserve_comes_from_the_shared_threshold_math() {
        let cases = [
            (128_000, 25, 96_000, 32_000),
            (128_000, 50, 64_000, 64_000),
            (128_000, 100, 32_000, 96_000),
            (1_000_000, 100, 32_000, 968_000),
            (16_000, 100, 12_000, 4_000),
        ];
        for (window, percent, reserve, threshold) in cases {
            let value = plan_value(json!({
                "windowTokens": window,
                "autoCompactThresholdPercent": percent
            }));
            assert_eq!(
                value["autoCompactReserveTokens"], json!(reserve),
                "reserve for {window}/{percent}"
            );
            assert_eq!(
                value["autoCompactThresholdTokens"], json!(threshold),
                "threshold for {window}/{percent}"
            );
        }
        // No threshold percent supplied => 100 sentinel (default 32k reserve).
        let value = plan_value(json!({"windowTokens": 128000}));
        assert_eq!(value["autoCompactReserveTokens"], json!(32_000));
        assert_eq!(value["autoCompactThresholdTokens"], json!(96_000));
        // Explicit reserve overrides the percent derivation.
        let value = plan_value(json!({
            "windowTokens": 128000,
            "autoCompactThresholdPercent": 25,
            "autoCompactReserveTokens": 20
        }));
        assert_eq!(value["autoCompactReserveTokens"], json!(20));
        assert_eq!(value["autoCompactThresholdTokens"], json!(127_980));
        // Non-positive windows never reserve anything.
        let value = plan_value(json!({"windowTokens": 0, "autoCompactThresholdPercent": 100}));
        assert_eq!(value["autoCompactReserveTokens"], json!(0));
        assert_eq!(value["autoCompactThresholdTokens"], json!(0));
        assert_eq!(value["warningRatio"], json!(0.6));
        assert_eq!(value["dangerRatio"], json!(0.9));
    }

    #[test]
    fn lower_threshold_moves_warning_and_danger_earlier() {
        let warning_for = |percent: i32| {
            plan_value(json!({
                "windowTokens": 128000,
                "autoCompactThresholdPercent": percent
            }))["warningRatio"]
                .as_f64()
                .unwrap()
        };
        let danger_for = |percent: i32| {
            plan_value(json!({
                "windowTokens": 128000,
                "autoCompactThresholdPercent": percent
            }))["dangerRatio"]
                .as_f64()
                .unwrap()
        };
        // 25% -> reserve 96k -> threshold 32k -> warning 0.25; 50% -> 0.5; 100% -> 0.75.
        assert_eq!(warning_for(25), 0.25);
        assert_eq!(warning_for(50), 0.5);
        assert_eq!(warning_for(100), 0.75);
        assert!(warning_for(25) < warning_for(50));
        assert!(warning_for(50) < warning_for(100));
        assert!(danger_for(25) < danger_for(100));
        assert_eq!(danger_for(100), 0.875);
    }

    #[test]
    fn warning_and_danger_fall_back_to_base_ratios_without_reserve_or_window() {
        // No reserve => fixed fallbacks even with a valid window.
        let value = plan_value(json!({
            "windowTokens": 1000,
            "autoCompactReserveTokens": 0,
            "messageWeight": 7200 // 600 used
        }));
        assert_eq!(value["warningRatio"], json!(0.6));
        assert_eq!(value["dangerRatio"], json!(0.9));
        assert_eq!(value["autoCompactThresholdTokens"], json!(1000));
        assert_eq!(value["autoCompactRemainingTokens"], json!(400));
        assert_eq!(value["freeTokens"], json!(400));

        // Base ratios are host-supplied parameters (mirroring Kotlin constants).
        let value = plan_value(json!({
            "windowTokens": 1000,
            "autoCompactReserveTokens": 0,
            "baseWarningRatio": 0.5,
            "baseDangerRatio": 0.85
        }));
        assert_eq!(value["warningRatio"], json!(0.5));
        assert_eq!(value["dangerRatio"], json!(0.85));

        // Window 0 with a reserve: warning falls back (window <= 0), danger is
        // still derived from the fallback warning; both clamp paths stay finite.
        let value = plan_value(json!({
            "windowTokens": 0,
            "autoCompactReserveTokens": 20
        }));
        assert_eq!(value["ratio"], json!(0.0));
        assert_eq!(value["percent"], json!(0));
        assert_eq!(value["warningRatio"], json!(0.6));
        assert_eq!(value["dangerRatio"], json!(0.8));
        assert_eq!(value["autoCompactThresholdTokens"], json!(0));
        assert_eq!(value["freeTokens"], json!(0));
        // The reserve is still rendered even though the window is 0.
        assert_eq!(kinds(&value, "segments"), ["AUTO_COMPACT_RESERVE"]);
    }

    #[test]
    fn percent_truncates_like_kotlin_to_int() {
        let value = plan_value(json!({
            "windowTokens": 300,
            "autoCompactReserveTokens": 0,
            "messageWeight": 3588 // 299 used
        }));
        assert_eq!(value["usedTokens"], json!(299));
        assert!((value["ratio"].as_f64().unwrap() - (299.0 / 300.0)).abs() < 1e-6);
        // 99.66... truncates to 99, never rounds up to 100.
        assert_eq!(value["percent"], json!(99));
        let value = plan_value(json!({
            "windowTokens": 1000,
            "autoCompactReserveTokens": 0,
            "messageWeight": 12 // 1 token
        }));
        assert_eq!(value["percent"], json!(0));
        assert_eq!(value["ratio"], json!(0.001));
    }

    #[test]
    fn usage_fields_pass_through_and_cache_hit_ratio_is_clamped() {
        let base = json!({
            "windowTokens": 1000,
            "autoCompactReserveTokens": 0,
            "usageReplies": 3,
            "usagePromptTokens": 900,
            "usageCompletionTokens": 300,
            "usageCacheHitTokens": 200,
            "messageCount": 7,
            "avgTtftMs": 420,
            "avgTps": 37.5,
            "totalThinkingSeconds": 12,
            "hasCompaction": true,
            "unknownAttachmentCount": 1
        });
        let value = plan_value(base.clone());
        assert_eq!(value["usageReplies"], json!(3));
        assert_eq!(value["usagePromptTokens"], json!(900));
        assert_eq!(value["usageCompletionTokens"], json!(300));
        assert_eq!(value["usageCacheHitTokens"], json!(200));
        assert_eq!(value["messageCount"], json!(7));
        assert_eq!(value["avgTtftMs"], json!(420));
        assert_eq!(value["avgTps"], json!(37.5));
        assert_eq!(value["totalThinkingSeconds"], json!(12));
        assert_eq!(value["hasCompaction"], json!(true));
        assert_eq!(value["unknownAttachmentCount"], json!(1));
        assert!((value["usageCacheHitRatio"].as_f64().unwrap() - 200.0 / 900.0).abs() < 1e-6);

        // No reported cache hit / prompt => null (never a fake 0%).
        let mut no_hit = base.clone();
        no_hit["usageCacheHitTokens"] = json!(0);
        assert_eq!(plan_value(no_hit)["usageCacheHitRatio"], Value::Null);
        let mut no_prompt = base.clone();
        no_prompt["usagePromptTokens"] = json!(0);
        assert_eq!(plan_value(no_prompt)["usageCacheHitRatio"], Value::Null);
        let mut over = base;
        over["usageCacheHitTokens"] = json!(5000);
        assert_eq!(plan_value(over)["usageCacheHitRatio"], json!(1.0));

        // Null / missing timing values stay null.
        let value = plan_value(json!({"windowTokens": 1000, "autoCompactReserveTokens": 0}));
        assert_eq!(value["avgTtftMs"], Value::Null);
        assert_eq!(value["avgTps"], Value::Null);
        assert_eq!(value["totalThinkingSeconds"], Value::Null);
        assert_eq!(value["usageCacheHitRatio"], Value::Null);
    }

    #[test]
    fn groups_sort_by_tokens_descending_and_tie_break_by_request_order() {
        let value = plan_value(json!({
            "windowTokens": 10000,
            "autoCompactReserveTokens": 0,
            "systemPromptWeight": 360, // 30
            "presetWeight": 240, // 20
            "toolDeclarationTokens": 10, // ties with system-only, display order wins
            "messageWeight": 480, // 40
            "attachmentTokens": 40, // ties with messages, messages first
            "summaryWeight": 60, // 5
            "toolHistoryTokens": 4,
            "memoryWeight": 24 // 2
        }));
        let config: Vec<&str> = value["groups"]["config"]
            .as_array()
            .unwrap()
            .iter()
            .map(|item| item["kind"].as_str().unwrap())
            .collect();
        assert_eq!(config, ["PRESETS", "SYSTEM_PROMPT", "TOOL_DECLARATIONS"]);
        let session: Vec<&str> = value["groups"]["session"]
            .as_array()
            .unwrap()
            .iter()
            .map(|item| item["kind"].as_str().unwrap())
            .collect();
        assert_eq!(
            session,
            ["MESSAGES", "ATTACHMENTS", "COMPACTED_HISTORY", "TOOL_HISTORY", "MEMORY"]
        );
        // Reserves never enter a group.
        assert!(!value["groups"]["config"]
            .as_array()
            .unwrap()
            .iter()
            .any(|item| item["kind"] == "AUTO_COMPACT_RESERVE"));
    }

    // --- derive / snapshot path -------------------------------------------

    #[test]
    fn derive_matches_plan_derived_fields_and_filters_unused_breakdown() {
        let plan_value = plan_value(json!({
            "windowTokens": 128000,
            "autoCompactThresholdPercent": 100,
            "systemPromptWeight": 360,
            "presetWeight": 240,
            "runtimeWeight": 60,
            "summaryWeight": 120,
            "messageWeight": 4800,
            "outgoingMessageCount": 3,
            "attachmentTokens": 1024,
            "toolDeclarationTokens": 40,
            "toolHistoryTokens": 7,
            "memoryWeight": 24,
            "usagePromptTokens": 900,
            "usageCacheHitTokens": 200
        }));
        let request = json!({
            "usedTokens": plan_value["usedTokens"],
            "windowTokens": plan_value["windowTokens"],
            "usagePromptTokens": plan_value["usagePromptTokens"],
            "usageCacheHitTokens": plan_value["usageCacheHitTokens"],
            "breakdown": plan_value["breakdown"],
            "memoryReserveTokens": plan_value["memoryReserveTokens"],
            "autoCompactReserveTokens": plan_value["autoCompactReserveTokens"]
        });
        let derived = derive_value(request);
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
            assert_eq!(derived[field], plan_value[field], "derived mismatch: {field}");
        }

        // Breakdown entries that are not used kinds or are non-positive are
        // ignored, exactly like the old segments getter / usedForGroup filter.
        let derived = derive_value(json!({
            "usedTokens": 50,
            "windowTokens": 100,
            "autoCompactReserveTokens": 20,
            "memoryReserveTokens": 5,
            "breakdown": [
                {"kind": "MESSAGES", "tokens": 50},
                {"kind": "ATTACHMENTS", "tokens": 0},
                {"kind": "FREE_SPACE", "tokens": 30},
                {"kind": "MEMORY", "tokens": 10}
            ]
        }));
        assert_eq!(
            derived["segments"],
            json!([
                {"kind": "MESSAGES", "tokens": 50, "used": true},
                {"kind": "MEMORY", "tokens": 10, "used": true},
                {"kind": "MEMORY_RESERVE", "tokens": 5, "used": false},
                {"kind": "AUTO_COMPACT_RESERVE", "tokens": 20, "used": false},
                {"kind": "FREE_SPACE", "tokens": 25, "used": false}
            ])
        );
        assert_eq!(
            derived["groups"]["session"],
            json!([{"kind": "MESSAGES", "tokens": 50}, {"kind": "MEMORY", "tokens": 10}])
        );
        assert_eq!(derived["groups"]["config"], json!([]));

        // Base warning/danger parameters are honoured by derive too.
        let derived = derive_value(json!({
            "windowTokens": 1000,
            "autoCompactReserveTokens": 0,
            "baseWarningRatio": 0.5,
            "baseDangerRatio": 0.8
        }));
        assert_eq!(derived["warningRatio"], json!(0.5));
        assert_eq!(derived["dangerRatio"], json!(0.8));
    }

    // --- zero / null boundaries -------------------------------------------

    #[test]
    fn zero_boundary_yields_zeroed_stats_with_fallbacks() {
        let value = plan_value(json!({}));
        assert_eq!(value["usedTokens"], json!(0));
        assert_eq!(value["windowTokens"], json!(0));
        assert_eq!(value["messageCount"], json!(0));
        assert_eq!(value["totalTokens"], json!(0));
        assert_eq!(value["compactedTokenSaving"], json!(0));
        assert_eq!(value["hasCompaction"], json!(false));
        assert_eq!(value["usedTokens"], json!(0));
        assert_eq!(value["breakdown"], json!([]));
        assert_eq!(value["segments"], json!([]));
        assert_eq!(value["groups"], json!({"config": [], "session": []}));
        assert_eq!(value["ratio"], json!(0.0));
        assert_eq!(value["percent"], json!(0));
        assert_eq!(value["autoCompactReserveTokens"], json!(0));
        assert_eq!(value["autoCompactThresholdTokens"], json!(0));
        assert_eq!(value["autoCompactRemainingTokens"], json!(0));
        assert_eq!(value["warningRatio"], json!(0.6));
        assert_eq!(value["dangerRatio"], json!(0.9));
        assert_eq!(value["freeTokens"], json!(0));
        assert_eq!(value["usageCacheHitRatio"], Value::Null);
        assert_eq!(value["avgTps"], Value::Null);
    }

    #[test]
    fn malformed_requests_return_none_never_a_partial_plan() {
        assert_eq!(plan("not json"), None);
        assert_eq!(plan("[]"), None);
        assert_eq!(plan("null"), None);
        assert_eq!(plan(r#"{"windowTokens":"128000"}"#), None);
        assert_eq!(plan(r#"{"messageWeight":1.5}"#), None);
        assert_eq!(plan(r#"{"autoCompactThresholdPercent":"x"}"#), None);
        // Unknown fields stay forward-compatible (ignored), like the other plans.
        assert!(plan(r#"{"futureField":1}"#).is_some());
        assert_eq!(derive("not json"), None);
        assert_eq!(derive("[]"), None);
        assert_eq!(derive(r#"{"windowTokens":"x"}"#), None);
        assert_eq!(derive(r#"{"breakdown":[{"kind":"NOT_A_KIND","tokens":1}]}"#), None);
        assert_eq!(derive(r#"{"breakdown":[{"kind":"MESSAGES"}]}"#), None);
    }
}
