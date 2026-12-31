//! P2-5: web-search consistency guards (formerly `net/SearchConsistency.kt`).
//!
//! These predicates decide whether an answer contradicts the actual web-search
//! state:
//! - `claims_search_is_off`: the model claims web search was off/disabled;
//! - `denies_search_capability`: the model explicitly denies having search
//!   capability (not merely "no results found");
//! - `has_successful_web_search`: at least one non-failed search block with at
//!   least one result;
//! - `is_withheld_search_answer`: a locally generated notice (marker or legacy
//!   localized prefix) that must never be sent back as assistant history.

use std::sync::LazyLock;

use regex::{Regex, RegexBuilder};
use serde_json::Value;

const STALE_SEARCH_OFF_CLAIM_PATTERN: &str = concat!(
    r"(?:联网|联网搜索|网络搜索|智能搜索|搜索)(?:功能|开关)?[^\n。！？]{0,16}(?:已关闭|被关闭|是关闭|仍关闭|处于关闭|没有打开|未开启)|",
    r"(?:关闭了|关掉了|未开启|没有打开)[^\n。！？]{0,10}(?:联网搜索|智能搜索|网络搜索|搜索功能)|",
    r"\b(?:web search|search|browsing)(?: feature)? (?:is|remains|has been) (?:still )?(?:off|disabled|turned off)\b",
);

const SEARCH_CAPABILITY_DENIAL_PATTERN: &str = concat!(
    r"(?:没有|無|未提供|未接入|不具备|不具備).{0,16}(?:搜索|搜尋|联网|網絡|網路|上网|网页).{0,10}(?:工具|能力|功能)|",
    r"(?:不能|无法|無法|沒法|没法|搜不了|不能够|不能夠).{0,10}(?:搜索|搜尋|联网|網絡|網路|上网|浏览网页)|",
    r"\b(?:I (?:do not|don't|cannot|can't) (?:have|access)|I (?:cannot|can't))\b.{0,40}\b(?:web|internet|online|search)\b|",
    r"\b(?:no|without) (?:web|internet|online|search) (?:search )?(?:tool|access|capability)\b",
);

static STALE_SEARCH_OFF_CLAIM: LazyLock<Regex> = LazyLock::new(|| {
    RegexBuilder::new(STALE_SEARCH_OFF_CLAIM_PATTERN)
        .case_insensitive(true)
        .build()
        .expect("stale search-off regex")
});

static SEARCH_CAPABILITY_DENIAL: LazyLock<Regex> = LazyLock::new(|| {
    RegexBuilder::new(SEARCH_CAPABILITY_DENIAL_PATTERN)
        .case_insensitive(true)
        .build()
        .expect("search capability denial regex")
});

pub fn claims_search_is_off(text: &str) -> bool {
    STALE_SEARCH_OFF_CLAIM.is_match(text)
}

pub fn denies_search_capability(text: &str) -> bool {
    SEARCH_CAPABILITY_DENIAL.is_match(text)
}

/// Host-supplied compact timeline projection:
/// `[{"type":"search_result","failed":false,"resultCount":1}, ...]`.
/// Only non-failed search blocks with at least one result prove search ran.
pub fn has_successful_web_search(blocks_json: &str) -> bool {
    let Ok(Value::Array(blocks)) = serde_json::from_str::<Value>(blocks_json) else {
        return false;
    };
    blocks.iter().any(|block| {
        block.get("type").and_then(Value::as_str) == Some("search_result")
            && !block.get("failed").and_then(Value::as_bool).unwrap_or(false)
            && block
                .get("resultCount")
                .and_then(Value::as_u64)
                .is_some_and(|count| count > 0)
    })
}

pub fn is_withheld_search_answer(content: &str, stop_reason: Option<&str>) -> bool {
    if stop_reason == Some("search_contradiction") {
        return true;
    }
    let text = content.trim();
    text.starts_with("本轮已成功联网搜索，结果和来源显示在上方，但模型给出了")
        || text.starts_with(
            "Web search succeeded this turn; results and sources are shown above, but the model incorrectly claimed",
        )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn claims_search_is_off_matches_chinese_and_english() {
        for text in [
            "联网搜索功能已关闭。",
            "当前搜索处于关闭状态",
            "我已经关闭了联网搜索",
            "Web search is disabled in this chat.",
            "search has been turned off",
            "Browsing remains off",
        ] {
            assert!(claims_search_is_off(text), "should match: {text}");
        }
        for text in [
            "联网搜索功能正常。",
            "搜索到 3 条结果。",
            "Search results are shown above.",
            "The web search found two sources.",
        ] {
            assert!(!claims_search_is_off(text), "should not match: {text}");
        }
    }

    #[test]
    fn denies_capability_matches_explicit_denials_only() {
        for text in [
            "我在这个对话里没有搜索或联网工具，所以搜不了。",
            "当前模型不能联网搜索。",
            "I don't have access to web search in this chat.",
            "There is no web search tool available.",
        ] {
            assert!(denies_search_capability(text), "should match: {text}");
        }
        for text in [
            "这次没有搜索到相关结果。",
            "搜索结果没有提供下周天气的准确数据。",
            "我无法确认这个预测是否准确。",
            "联网搜索结果如下。",
        ] {
            assert!(!denies_search_capability(text), "should not match: {text}");
        }
    }

    #[test]
    fn successful_search_requires_results_and_no_failure() {
        assert!(has_successful_web_search(
            r#"[{"type":"search_result","failed":false,"resultCount":1}]"#
        ));
        assert!(!has_successful_web_search(
            r#"[{"type":"search_result","failed":false,"resultCount":0}]"#
        ));
        assert!(!has_successful_web_search(
            r#"[{"type":"search_result","failed":true,"resultCount":2}]"#
        ));
        assert!(!has_successful_web_search(
            r#"[{"type":"text"},{"type":"search_result","resultCount":0}]"#
        ));
        assert!(!has_successful_web_search("not json"));
        assert!(!has_successful_web_search(r#"{"type":"search_result"}"#));
    }

    #[test]
    fn withheld_notice_uses_marker_or_legacy_prefixes() {
        let zh = "本轮已成功联网搜索，结果和来源显示在上方，但模型给出了“无法搜索”的矛盾说明。";
        let en = "Web search succeeded this turn; results and sources are shown above, but the model incorrectly claimed it could not search.";
        assert!(is_withheld_search_answer(zh, None));
        assert!(is_withheld_search_answer(&format!("  {zh}"), None));
        assert!(is_withheld_search_answer(en, None));
        assert!(is_withheld_search_answer("anything", Some("search_contradiction")));
        assert!(!is_withheld_search_answer("正常回答", None));
        assert!(!is_withheld_search_answer("正常回答", Some("end_turn")));
        assert!(!is_withheld_search_answer("本轮已成功联网搜索的成果如下。", None));
    }
}
