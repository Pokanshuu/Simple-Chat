//! Message editing / inherited-thinking business migrated from MessageEditing.kt.
//!
//! Seventeenth ChatViewModel-adjacent state/business slice (ChatScreen editing):
//! - `mark_inherited_thinking`: trimEnd + append source suffix once;
//! - `inherited_thinking_from`: copy Thinking timeline blocks with `inherited`
//!   (only the last gets the suffix), or build one from legacy `reasoning`
//!   (+ optional seconds, no invented timing);
//! - `inherited_thinking_for_edit`: only an edited assistant reply inherits
//!   reasoning (submitted edited reasoning replaces the old timeline/reasoning);
//!   user edits never carry the replaced AI thought along;
//! - `editable_reasoning_of`: reasoning field if non-blank, else non-blank
//!   Thinking blocks joined by blank lines;
//! - `rewrite_timeline_reasoning`: merge all Thinking blocks into the first one
//!   (keeps position/timing, clears signature), remove when cleared, keep other
//!   blocks in order; no-op when the timeline has no Thinking;
//! - `rewrite_timeline_text`: replace all Text blocks with one at the first
//!   text position (or append when absent), keeping citations dropped and other
//!   blocks in order.
//!
//! ReplyBlock is serialized to/from the Kotlin wire JSON across JNI; Kotlin keeps
//! the sealed data model and the trivial `editSaveMode` enum mapping.

use serde::{Deserialize, Serialize};

pub const INHERITED_THINKING_SUFFIX: &str = "（此思维沿用修改前回复）";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct CitationData {
    pub url: String,
    pub title: Option<String>,
    pub cited_text: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct WebSourceData {
    pub url: String,
    pub title: Option<String>,
    pub site_name: Option<String>,
    pub site_icon: Option<String>,
    pub snippet: Option<String>,
    pub page_age: Option<String>,
    pub image_url: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ReplyBlockData {
    #[serde(rename_all = "camelCase")]
    Text {
        text: String,
        #[serde(default)]
        citations: Vec<CitationData>,
    },
    #[serde(rename_all = "camelCase")]
    Thinking {
        thinking: String,
        #[serde(default)]
        signature: Option<String>,
        #[serde(default)]
        started_at: Option<i64>,
        #[serde(default)]
        ended_at: Option<i64>,
        #[serde(default)]
        inherited: bool,
    },
    #[serde(rename_all = "camelCase")]
    ToolUse {
        id: String,
        name: String,
        kind: String,
        action: String,
        #[serde(default)]
        queries: Vec<String>,
        #[serde(default)]
        url: String,
        #[serde(default)]
        pattern: String,
    },
    #[serde(rename_all = "camelCase")]
    SearchResult {
        tool_use_id: String,
        kind: String,
        #[serde(default)]
        results: Vec<WebSourceData>,
        #[serde(default)]
        failed: bool,
    },
    #[serde(rename_all = "camelCase")]
    FetchResult {
        tool_use_id: String,
        kind: String,
        #[serde(default)]
        url: String,
        #[serde(default)]
        title: Option<String>,
        #[serde(default)]
        published_at: Option<String>,
        #[serde(default)]
        signature: Option<String>,
        #[serde(default)]
        failed: bool,
        #[serde(default)]
        snippet: Option<String>,
        #[serde(default)]
        site_name: Option<String>,
    },
}

pub fn mark_inherited_thinking(text: &str) -> String {
    let body = text.trim_end();
    if body.ends_with(INHERITED_THINKING_SUFFIX) {
        body.to_string()
    } else {
        format!("{body}{INHERITED_THINKING_SUFFIX}")
    }
}

/// Decode the persisted reply-blocks JSON dialect used by Kotlin's `ReplyBlock`
/// serializer. Invalid JSON returns `None` so adapters can fail closed.
pub fn decode_timeline_json(timeline_json: &str) -> Option<Vec<ReplyBlockData>> {
    serde_json::from_str(timeline_json).ok()
}

/// Encode reply blocks back into the persisted timeline JSON dialect.
pub fn encode_timeline_json(blocks: &[ReplyBlockData]) -> Option<String> {
    serde_json::to_string(blocks).ok()
}

fn thinking_block(thinking: String, signature: Option<String>, started_at: Option<i64>, ended_at: Option<i64>, inherited: bool) -> ReplyBlockData {
    ReplyBlockData::Thinking { thinking, signature, started_at, ended_at, inherited }
}

fn is_blank(text: &str) -> bool {
    text.trim().is_empty()
}

pub fn editable_reasoning_of(reasoning: Option<&str>, timeline: &[ReplyBlockData]) -> Option<String> {
    if let Some(reasoning) = reasoning.filter(|value| !is_blank(value)) {
        return Some(reasoning.to_string());
    }
    let joined = timeline
        .iter()
        .filter_map(|block| match block {
            ReplyBlockData::Thinking { thinking, .. } if !is_blank(thinking) => Some(thinking.as_str()),
            _ => None,
        })
        .collect::<Vec<_>>()
        .join("\n\n");
    if is_blank(&joined) { None } else { Some(joined) }
}

pub fn rewrite_timeline_reasoning(timeline: &[ReplyBlockData], reasoning: Option<&str>) -> Vec<ReplyBlockData> {
    if !timeline.iter().any(|block| matches!(block, ReplyBlockData::Thinking { .. })) {
        return timeline.to_vec();
    }
    let replacement = reasoning.map(str::trim).filter(|value| !value.is_empty());
    let mut out = Vec::with_capacity(timeline.len());
    let mut inserted = false;
    for block in timeline {
        if let ReplyBlockData::Thinking { thinking, started_at, ended_at, inherited, .. } = block {
            if !inserted {
                if let Some(replacement) = replacement {
                    // Keep the first thinking block's position/timing, clear the old signature.
                    out.push(thinking_block(replacement.to_string(), None, *started_at, *ended_at, *inherited));
                    inserted = true;
                }
            }
            let _ = thinking;
            continue;
        }
        out.push(block.clone());
    }
    out
}

pub fn rewrite_timeline_text(timeline: &[ReplyBlockData], text: &str) -> Vec<ReplyBlockData> {
    if timeline.is_empty() {
        return Vec::new();
    }
    let mut out = Vec::with_capacity(timeline.len() + 1);
    let mut inserted = false;
    for block in timeline {
        if matches!(block, ReplyBlockData::Text { .. }) {
            if !inserted {
                out.push(ReplyBlockData::Text { text: text.to_string(), citations: Vec::new() });
                inserted = true;
            }
            continue;
        }
        out.push(block.clone());
    }
    if !inserted {
        out.push(ReplyBlockData::Text { text: text.to_string(), citations: Vec::new() });
    }
    out
}

pub fn inherited_thinking_from(
    assistant: bool,
    timeline: &[ReplyBlockData],
    reasoning: Option<&str>,
    reasoning_seconds: Option<i64>,
) -> Vec<ReplyBlockData> {
    if !assistant {
        return Vec::new();
    }
    let from_timeline: Vec<&ReplyBlockData> = timeline
        .iter()
        .filter(|block| match block {
            ReplyBlockData::Thinking { thinking, .. } => !is_blank(thinking),
            _ => false,
        })
        .collect();
    if !from_timeline.is_empty() {
        let mut copies: Vec<ReplyBlockData> = from_timeline
            .iter()
            .map(|block| match block {
                ReplyBlockData::Thinking { thinking, signature, started_at, ended_at, .. } => {
                    thinking_block(thinking.clone(), signature.clone(), *started_at, *ended_at, true)
                }
                _ => unreachable!(),
            })
            .collect();
        if let Some(ReplyBlockData::Thinking { thinking, .. }) = copies.last_mut() {
            *thinking = mark_inherited_thinking(thinking);
        }
        return copies;
    }
    let Some(raw) = reasoning.filter(|value| !is_blank(value)) else {
        return Vec::new();
    };
    let millis = reasoning_seconds.filter(|seconds| *seconds > 0).map(|seconds| seconds * 1000);
    vec![thinking_block(
        mark_inherited_thinking(raw),
        None,
        millis.map(|_| 0),
        millis,
        true,
    )]
}

pub fn inherited_thinking_for_edit(
    assistant: bool,
    timeline: &[ReplyBlockData],
    reasoning: Option<&str>,
    reasoning_seconds: Option<i64>,
    edited_reasoning: Option<&str>,
) -> Vec<ReplyBlockData> {
    if !assistant {
        return Vec::new();
    }
    let submitted = edited_reasoning.map(str::trim).filter(|value| !value.is_empty());
    let reasoning_changed = edited_reasoning.is_some_and(|edited| {
        edited.trim()
            != editable_reasoning_of(reasoning, timeline)
                .unwrap_or_default()
                .trim()
    });
    if reasoning_changed {
        let rewritten = rewrite_timeline_reasoning(timeline, submitted);
        inherited_thinking_from(true, &rewritten, submitted, reasoning_seconds)
    } else {
        inherited_thinking_from(true, timeline, reasoning, reasoning_seconds)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn thinking(text: &str, signature: Option<&str>, started: i64, ended: i64) -> ReplyBlockData {
        thinking_block(text.into(), signature.map(str::to_string), Some(started), Some(ended), false)
    }

    fn text(value: &str) -> ReplyBlockData {
        ReplyBlockData::Text { text: value.into(), citations: Vec::new() }
    }

    fn tool(id: &str) -> ReplyBlockData {
        ReplyBlockData::ToolUse {
            id: id.into(),
            name: "web_search".into(),
            kind: "search".into(),
            action: "search".into(),
            queries: vec!["q".into()],
            url: String::new(),
            pattern: String::new(),
        }
    }

    #[test]
    fn mark_suffix_trims_tail_and_never_duplicates() {
        assert_eq!(mark_inherited_thinking("思考  \n"), format!("思考{INHERITED_THINKING_SUFFIX}"));
        let once = mark_inherited_thinking("思考");
        assert_eq!(mark_inherited_thinking(&once), once);
        assert_eq!(mark_inherited_thinking(""), INHERITED_THINKING_SUFFIX);
    }

    #[test]
    fn inherited_copies_thinking_marks_only_last_or_uses_legacy_reasoning() {
        let timeline = vec![
            thinking("段一", Some("sig1"), 10, 20),
            tool("t"),
            thinking("段二", Some("sig2"), 30, 40),
            text("正文"),
        ];
        let copies = inherited_thinking_from(true, &timeline, Some("ignored"), None);
        assert_eq!(copies.len(), 2);
        match &copies[0] {
            ReplyBlockData::Thinking { thinking, signature, inherited, started_at, .. } => {
                assert_eq!(thinking, "段一");
                assert_eq!(signature.as_deref(), Some("sig1"));
                assert!(inherited);
                assert_eq!(*started_at, Some(10));
            }
            _ => panic!(),
        }
        match &copies[1] {
            ReplyBlockData::Thinking { thinking, .. } => {
                assert_eq!(thinking, &format!("段二{INHERITED_THINKING_SUFFIX}"));
            }
            _ => panic!(),
        }
        // Legacy reasoning with seconds: 0..millis timing; without seconds no timing.
        let legacy = inherited_thinking_from(true, &[text("old")], Some("旧思考  "), Some(3));
        match &legacy[0] {
            ReplyBlockData::Thinking { thinking, started_at, ended_at, inherited, signature } => {
                assert_eq!(thinking, &format!("旧思考{INHERITED_THINKING_SUFFIX}"));
                assert_eq!(*started_at, Some(0));
                assert_eq!(*ended_at, Some(3000));
                assert!(*inherited && signature.is_none());
            }
            _ => panic!(),
        }
        let no_seconds = inherited_thinking_from(true, &[], Some("旧思考"), None);
        assert!(matches!(&no_seconds[0], ReplyBlockData::Thinking { started_at: None, ended_at: None, .. }));
        assert!(inherited_thinking_from(false, &timeline, Some("x"), None).is_empty());
        assert!(inherited_thinking_from(true, &[text("正文")], None, None).is_empty());
        assert!(inherited_thinking_from(true, &[thinking("   ", None, 0, 0)], Some(" "), None).is_empty());
    }

    #[test]
    fn edit_inheritance_uses_changed_reasoning_only_for_assistant() {
        let timeline = vec![thinking("旧思维", Some("sig"), 1, 2), text("旧正文")];
        // Assistant, reasoning changed → submitted reasoning replaces old (trimmed), old signature gone.
        let changed = inherited_thinking_for_edit(true, &timeline, Some("旧思维"), None, Some("新思维  "));
        match &changed[0] {
            ReplyBlockData::Thinking { thinking, signature, inherited, .. } => {
                assert_eq!(thinking, &format!("新思维{INHERITED_THINKING_SUFFIX}"));
                assert!(*inherited && signature.is_none());
            }
            _ => panic!(),
        }
        // Cleared reasoning → nothing inherited.
        assert!(inherited_thinking_for_edit(true, &timeline, Some("旧思维"), None, Some("  ")).is_empty());
        // Unchanged reasoning → original timeline thinking copied (signature retained).
        let unchanged = inherited_thinking_for_edit(true, &timeline, Some("旧思维"), None, Some("旧思维 "));
        assert!(matches!(&unchanged[0], ReplyBlockData::Thinking { signature: Some(s), .. } if s == "sig"));
        // User message never inherits.
        assert!(inherited_thinking_for_edit(false, &timeline, Some("旧思维"), None, None).is_empty());
        // Legacy reasoning fallback: editing reasoning to new text while no timeline thinking.
        let legacy = inherited_thinking_for_edit(true, &[text("旧")], Some("旧思维"), Some(2), Some("改过"));
        match &legacy[0] {
            ReplyBlockData::Thinking { thinking, started_at, ended_at, .. } => {
                assert_eq!(thinking, &format!("改过{INHERITED_THINKING_SUFFIX}"));
                assert_eq!((*started_at, *ended_at), (Some(0), Some(2000)));
            }
            _ => panic!(),
        }
    }

    #[test]
    fn editable_reasoning_prefers_reasoning_then_joins_timeline_thinking() {
        assert_eq!(editable_reasoning_of(Some(" 字段 "), &[thinking("块", None, 0, 0)]).as_deref(), Some(" 字段 "));
        assert_eq!(
            editable_reasoning_of(Some("  "), &[thinking("一段", None, 0, 0), tool("t"), thinking("二段", None, 0, 0)])
                .as_deref(),
            Some("一段\n\n二段")
        );
        assert_eq!(editable_reasoning_of(None, &[text("正文")]), None);
        assert_eq!(editable_reasoning_of(Some(""), &[thinking(" ", None, 0, 0)]), None);
    }

    #[test]
    fn rewrite_reasoning_merges_at_first_thinking_and_preserves_other_blocks() {
        let timeline = vec![
            text("前"),
            thinking("一", Some("s1"), 1, 2),
            tool("t"),
            thinking("二", Some("s2"), 3, 4),
            text("后"),
        ];
        let rewritten = rewrite_timeline_reasoning(&timeline, Some("新  "));
        assert_eq!(rewritten.len(), 4);
        assert!(matches!(&rewritten[0], ReplyBlockData::Text { .. }));
        match &rewritten[1] {
            ReplyBlockData::Thinking { thinking, signature, started_at, ended_at, inherited } => {
                assert_eq!(thinking, "新");
                assert!(signature.is_none() && started_at == &Some(1) && ended_at == &Some(2) && !*inherited);
            }
            _ => panic!(),
        }
        assert!(matches!(&rewritten[2], ReplyBlockData::ToolUse { .. }));
        assert!(matches!(&rewritten[3], ReplyBlockData::Text { .. }));
        // Clear removes all thinking; no thinking in timeline is a no-op.
        let cleared = rewrite_timeline_reasoning(&timeline, None);
        assert_eq!(cleared.len(), 3);
        assert!(cleared.iter().all(|block| !matches!(block, ReplyBlockData::Thinking { .. })));
        assert_eq!(rewrite_timeline_reasoning(&[text("x")], Some("t")), vec![text("x")]);
    }

    #[test]
    fn rewrite_text_merges_at_first_text_or_appends_and_keeps_tools() {
        let timeline = vec![
            thinking("想", None, 0, 1),
            text("旧一"),
            tool("t"),
            text("旧二"),
        ];
        let rewritten = rewrite_timeline_text(&timeline, "新正文");
        assert_eq!(rewritten.len(), 3);
        assert!(matches!(&rewritten[0], ReplyBlockData::Thinking { .. }));
        assert_eq!(&rewritten[1], &text("新正文"));
        assert!(matches!(&rewritten[2], ReplyBlockData::ToolUse { .. }));
        // No text block → append at end; empty timeline stays empty.
        assert_eq!(rewrite_timeline_text(&[thinking("想", None, 0, 1)], "补"), vec![thinking("想", None, 0, 1), text("补")]);
        assert!(rewrite_timeline_text(&[], "x").is_empty());
    }
}
