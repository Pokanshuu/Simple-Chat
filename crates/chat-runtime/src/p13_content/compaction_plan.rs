//! Context-compaction planning rules (Round 192).
//!
//! Rust owns candidate filtering, cut-index selection under the recent-token
//! budget, and summary size-reduction checks. Kotlin still computes per-message
//! token costs (content + attachment summary) and performs the streaming
//! chunking / request orchestration in `ContextCompaction.kt`.

use chat_core::{estimate_tokens, token_weight_utf16};
use serde::Deserialize;
use serde_json::json;

/// Output-length target for a manual compaction detail level (P2-9).
///
/// The three levels and their divisors/caps used to live on the Kotlin
/// `CompactionDetailLevel` enum; Rust now owns both the table and
/// `(max_tokens / divisor).coerceIn(32, targetMaxChars)`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CompactionDetailLevel {
    Concise,
    Balanced,
    Detailed,
}

impl CompactionDetailLevel {
    pub const ALL: [Self; 3] = [Self::Concise, Self::Balanced, Self::Detailed];

    pub fn parse(name: &str) -> Option<Self> {
        match name {
            "CONCISE" => Some(Self::Concise),
            "BALANCED" => Some(Self::Balanced),
            "DETAILED" => Some(Self::Detailed),
            _ => None,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Concise => "CONCISE",
            Self::Balanced => "BALANCED",
            Self::Detailed => "DETAILED",
        }
    }

    /// CONCISE 5, BALANCED 3, DETAILED 2.
    pub fn target_divisor(self) -> i64 {
        match self {
            Self::Concise => 5,
            Self::Balanced => 3,
            Self::Detailed => 2,
        }
    }

    /// CONCISE 600, BALANCED 1200, DETAILED 2000.
    pub fn target_max_chars(self) -> i64 {
        match self {
            Self::Concise => 600,
            Self::Balanced => 1_200,
            Self::Detailed => 2_000,
        }
    }
}

/// `(maxTokens / detail.targetDivisor).coerceIn(32, detail.targetMaxChars)`.
pub fn compaction_output_target(max_tokens: i64, detail: CompactionDetailLevel) -> i64 {
    (max_tokens / detail.target_divisor()).clamp(32, detail.target_max_chars())
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanRow {
    id: String,
    is_user: bool,
    streaming: bool,
    content_blank: bool,
    has_attachments: bool,
    context_excluded: bool,
    cost: i64,
    content_tokens: i64,
    attachment_tokens: i64,
}

/// Fixed per-message request overhead (`+8`), same value as context stats
/// (`context_stats::MESSAGE_OVERHEAD_TOKENS`). P2-9 moved the compaction-side
/// candidate cost out of Kotlin so both paths keep the single Rust rule.
const CANDIDATE_MESSAGE_OVERHEAD: i64 = 8;

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct CompactionRef {
    through_message_id: String,
    summary_blank: bool,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct SegmentAttachment {
    kind: String,
    name: String,
    data: String,
    file_id: Option<String>,
    remote_image: bool,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct SegmentPrompts {
    user: String,
    assistant: String,
    image: String,
    unreadable_attachment: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanRequest {
    op: String,
    rows: Vec<PlanRow>,
    compaction: Option<CompactionRef>,
    recent_token_budget: i64,
    keep_recent_messages: Option<i64>,
    force_latest_into_summary: bool,
    previous: Option<String>,
    next: Option<String>,
    user_contents: Vec<String>,
    previous_summary: Option<String>,
    text: Option<String>,
    max_chars: Option<i64>,
    token_budget: Option<i64>,
    role: Option<String>,
    content: Option<String>,
    attachments: Vec<SegmentAttachment>,
    prompts: Option<SegmentPrompts>,
    detail: Option<String>,
    max_tokens: Option<i64>,
}

fn covered_index(rows: &[PlanRow], compaction: Option<&CompactionRef>) -> i64 {
    compaction
        .filter(|compaction| !compaction.summary_blank)
        .and_then(|compaction| {
            rows.iter()
                .position(|row| row.id == compaction.through_message_id)
        })
        .map(|index| index as i64)
        .unwrap_or(-1)
}

fn candidates(rows: &[PlanRow], compaction: Option<&CompactionRef>) -> Vec<String> {
    let covered = covered_index(rows, compaction);
    rows.iter()
        .enumerate()
        .filter(|(index, row)| {
            (*index as i64) > covered
                && !row.streaming
                && !row.context_excluded
                && (!row.content_blank || row.has_attachments)
        })
        .map(|(_, row)| row.id.clone())
        .collect()
}

fn cut_index_from_costs(
    rows: &[PlanRow],
    costs: &[i64],
    recent_token_budget: i64,
    keep_recent_messages: i64,
    force_latest_into_summary: bool,
) -> usize {
    let count = rows.len();
    let keep = keep_recent_messages.max(1) as usize;
    let mut cut = count.saturating_sub(keep);
    while cut > 0 && !rows[cut].is_user {
        cut -= 1;
    }
    let mut recent_tokens: i64 = costs[cut..].iter().sum();
    while recent_tokens > recent_token_budget {
        let Some(next) = (cut + 1..count).find(|&index| rows[index].is_user) else {
            break;
        };
        for cost in &costs[cut..next] {
            recent_tokens -= *cost;
        }
        cut = next;
    }
    if force_latest_into_summary && cut == 0 && count > 0 {
        count
    } else {
        cut
    }
}

fn cut_index(
    rows: &[PlanRow],
    recent_token_budget: i64,
    keep_recent_messages: i64,
    force_latest_into_summary: bool,
) -> usize {
    let costs: Vec<i64> = rows.iter().map(|row| row.cost).collect();
    cut_index_from_costs(
        rows,
        &costs,
        recent_token_budget,
        keep_recent_messages,
        force_latest_into_summary,
    )
}

/// Candidate message cost: content tokens + 8 + attachment summary tokens.
fn candidate_token_costs(rows: &[PlanRow]) -> Vec<i64> {
    rows.iter()
        .map(|row| row.content_tokens + CANDIDATE_MESSAGE_OVERHEAD + row.attachment_tokens)
        .collect()
}

const CREATIVE_CUES: &[&str] = &[
    "角色扮演",
    "跑团",
    "小说",
    "故事",
    "剧情",
    "角色",
    "人物",
    "世界观",
    "伏笔",
    "创作",
    "续写角色",
    "roleplay",
    "role-play",
    "fiction",
    "character",
    "worldbuilding",
    "plot thread",
    "write a novel",
    "continue the story",
];

const TECHNICAL_CUES: &[&str] = &[
    "代码",
    "编程",
    "程序",
    "报错",
    "异常",
    "接口",
    "api",
    "bug",
    "debug",
    "stack trace",
    "compile",
    "build",
    "test",
    "repository",
    "commit",
    "pull request",
    "数据库",
    "架构",
    "函数",
    "class ",
    "import ",
    "gradle",
    "kotlin",
    "python",
];

fn strip_fenced_blocks(text: &str) -> String {
    let mut output = String::new();
    let mut rest = text;
    loop {
        let next_backticks = rest.find("```");
        let next_tildes = rest.find("~~~");
        let opening = match (next_backticks, next_tildes) {
            (None, None) => break,
            (Some(index), None) | (None, Some(index)) => (index, "```"),
            (Some(a), Some(b)) if a <= b => (a, "```"),
            (Some(_a), Some(b)) => (b, "~~~"),
        };
        let (index, marker) = opening;
        output.push_str(&rest[..index]);
        let after = &rest[index + 3..];
        if let Some(close) = after.find(marker) {
            output.push(' ');
            rest = &after[close + 3..];
        } else {
            output.push_str(&rest[index..]);
            return output;
        }
    }
    output.push_str(rest);
    output
}

fn strip_blockquote_lines(text: &str) -> String {
    let mut output = String::new();
    for line in text.split_inclusive('\n') {
        if line.starts_with('>') {
            output.push(' ');
            if line.ends_with('\n') {
                output.push('\n');
            }
        } else {
            output.push_str(line);
        }
    }
    output
}

fn classify(user_contents: &[String], previous_summary: Option<&str>) -> &'static str {
    let mut joined = String::new();
    for content in user_contents {
        joined.push_str(content);
        joined.push('\n');
    }
    if let Some(summary) = previous_summary.filter(|summary| !summary.trim().is_empty()) {
        joined.push_str(summary);
        joined.push('\n');
    }
    let source = strip_blockquote_lines(&strip_fenced_blocks(&joined)).to_lowercase();
    let creative = CREATIVE_CUES
        .iter()
        .filter(|cue| source.contains(**cue))
        .count();
    let technical = TECHNICAL_CUES
        .iter()
        .filter(|cue| source.contains(**cue))
        .count();
    if creative >= 2 && creative > technical {
        "CREATIVE"
    } else if technical >= 2 && technical > creative {
        "TECHNICAL"
    } else {
        "GENERAL"
    }
}

fn tokens_from_utf16_units(units: &[u16]) -> i64 {
    let weight = token_weight_utf16(units.iter().copied());
    if weight <= 0 {
        0
    } else {
        ((weight + 6) / 12).max(1)
    }
}

pub(crate) fn fitting_prefix(text: &str, max_chars: i64, token_budget: i64) -> usize {
    let units: Vec<u16> = text.encode_utf16().collect();
    let mut low = 0usize;
    let mut high = units.len().min(max_chars.max(0) as usize);
    if high == units.len() && tokens_from_utf16_units(&units) <= token_budget {
        return high;
    }
    while low < high {
        let middle = low + (high - low + 1) / 2;
        if tokens_from_utf16_units(&units[..middle]) <= token_budget {
            low = middle;
        } else {
            high = middle - 1;
        }
    }
    if low < units.len()
        && low > 0
        && (0xD800..=0xDBFF).contains(&units[low - 1])
        && (0xDC00..=0xDFFF).contains(&units[low])
    {
        low -= 1;
    }
    low
}

fn message_segments(request: &PlanRequest) -> Vec<String> {
    let prompts = request.prompts.clone().unwrap_or_default();
    let mut out = Vec::new();
    out.push(if request.role.as_deref() == Some("user") {
        prompts.user
    } else {
        prompts.assistant
    });
    out.push(request.content.clone().unwrap_or_default());
    let mut skipped_attachment = false;
    for attachment in &request.attachments {
        if attachment.kind == "TEXT" && !attachment.remote_image {
            if attachment.data.trim().is_empty() {
                if let Some(file_id) = &attachment.file_id {
                    out.push(format!(
                        "\n<<<远程附件：{}（file_id:{}）>>>\n",
                        attachment.name, file_id
                    ));
                    continue;
                }
                skipped_attachment = true;
                continue;
            }
            out.push(format!("\n<<<附件开始：{}>>>\n", attachment.name));
            out.push(attachment.data.clone());
            out.push(format!("\n<<<附件结束：{}>>>\n", attachment.name));
        }
    }
    if skipped_attachment {
        out.push(format!("\n{}\n", prompts.unreadable_attachment));
    }
    if request
        .attachments
        .iter()
        .any(|attachment| attachment.kind == "IMAGE" || attachment.remote_image)
    {
        out.push(prompts.image);
    }
    out.push("\n\n".to_string());
    out
}

/// Plan a compaction decision and return compact JSON.
pub fn plan(input_json: &str) -> Option<String> {
    let request: PlanRequest = serde_json::from_str(input_json).ok()?;
    match request.op.as_str() {
        "candidates" => {
            let ids = candidates(&request.rows, request.compaction.as_ref());
            serde_json::to_string(&json!({ "ids": ids })).ok()
        }
        "cutIndex" => {
            let cut = cut_index(
                &request.rows,
                request.recent_token_budget,
                request.keep_recent_messages.unwrap_or(6),
                request.force_latest_into_summary,
            );
            serde_json::to_string(&json!({ "cut": cut })).ok()
        }
        "cutIndexWithTokenCosts" => {
            let costs = candidate_token_costs(&request.rows);
            let cut = cut_index_from_costs(
                &request.rows,
                &costs,
                request.recent_token_budget,
                request.keep_recent_messages.unwrap_or(6),
                request.force_latest_into_summary,
            );
            serde_json::to_string(&json!({ "cut": cut })).ok()
        }
        "candidateTokenTotal" => {
            let total: i64 = candidate_token_costs(&request.rows).iter().sum();
            serde_json::to_string(&json!({ "total": total })).ok()
        }
        "summaryReduced" => {
            let previous = request.previous.as_deref()?;
            let next = request.next.as_deref()?;
            let reduced = estimate_tokens(next) < estimate_tokens(previous);
            serde_json::to_string(&json!({ "reduced": reduced })).ok()
        }
        "classify" => {
            let style = classify(&request.user_contents, request.previous_summary.as_deref());
            serde_json::to_string(&json!({ "style": style })).ok()
        }
        "fittingPrefix" => {
            let text = request.text.as_deref()?;
            let max_chars = request.max_chars?;
            let token_budget = request.token_budget?;
            let end = fitting_prefix(text, max_chars, token_budget);
            serde_json::to_string(&json!({ "end": end })).ok()
        }
        "messageSegments" => {
            let segments = message_segments(&request);
            serde_json::to_string(&json!({ "segments": segments })).ok()
        }
        "outputTarget" => {
            let detail = CompactionDetailLevel::parse(request.detail.as_deref()?)?;
            let max_tokens = request.max_tokens?;
            serde_json::to_string(&json!({
                "target": compaction_output_target(max_tokens, detail)
            }))
            .ok()
        }
        "detailLevels" => {
            let levels: Vec<_> = CompactionDetailLevel::ALL
                .iter()
                .map(|level| {
                    json!({
                        "name": level.as_str(),
                        "targetDivisor": level.target_divisor(),
                        "targetMaxChars": level.target_max_chars(),
                    })
                })
                .collect();
            serde_json::to_string(&json!({ "levels": levels })).ok()
        }
        _ => None,
    }
}

#[cfg(test)]
#[path = "compaction_plan_tests.rs"]
mod tests;
