//! Tokenization, recall-intent and snippet helpers for cross-chat memory (Round 205).

use std::collections::{HashMap, HashSet};

pub(crate) const MAX_MEMORY_CHARS: usize = 2_400;
pub(crate) const USER_SNIPPET_MAX: usize = 220;
pub(crate) const ASSISTANT_SNIPPET_MAX: usize = 360;
pub(crate) const MAX_ROUNDS_PER_SESSION: usize = 2;
pub(crate) const RECENT_FALLBACK_LIMIT: usize = 3;
pub(crate) const MAX_MESSAGES: usize = 80;
pub(crate) const MAX_BODY_CHARS: usize = 1_200;
pub(crate) const MAX_TITLE_CHARS: usize = 120;
pub(crate) const MAX_QUERY_CHARS: usize = 1_024;
pub(crate) const STOP_WORDS: &[&str] = &[
    "the",
    "and",
    "for",
    "with",
    "that",
    "this",
    "from",
    "what",
    "when",
    "where",
    "which",
    "have",
    "has",
    "are",
    "was",
    "were",
    "you",
    "your",
    "about",
    "into",
    "can",
    "how",
    "why",
    "it",
    "is",
    "of",
    "to",
    "in",
    "on",
    "at",
    "by",
    "or",
    "什么",
    "怎么",
    "为什么",
    "可以",
    "请问",
    "一下",
    "我们",
    "你们",
    "他们",
    "这个",
    "那个",
    "这些",
    "那些",
    "刚才",
    "之前",
    "以前",
    "昨天",
    "今天",
    "现在",
    "的",
    "了",
    "吗",
    "呢",
    "吧",
    "啊",
    "我",
    "你",
    "他",
    "她",
    "它",
    "是",
    "在",
    "有",
    "和",
    "就",
    "都",
    "还",
    "要",
    "会",
    "能",
    "说",
    "把",
    "被",
];
pub(crate) const RECALL_INTENTS: &[&str] = &[
    "之前",
    "以前",
    "上次",
    "昨天",
    "前几天",
    "过往",
    "历史",
    "聊过",
    "提过",
    "说过",
    "记得",
    "回忆",
    "remember",
    "last time",
    "previous",
    "earlier",
];
pub(crate) const HEADER: &str = "以下是用户过往其他对话中的记忆记录（仅在确实与当前问题相关时参考；若用户询问过往聊过的内容可直接引用，不相关则忽略）：";

pub(crate) fn utf16_len(text: &str) -> usize {
    text.encode_utf16().count()
}

pub(crate) fn take_units(text: &str, count: usize) -> String {
    String::from_utf16_lossy(&text.encode_utf16().take(count).collect::<Vec<_>>())
}

pub(crate) fn slice_units(text: &str, start: usize, end: usize) -> String {
    let units: Vec<u16> = text.encode_utf16().collect();
    let start = start.min(units.len());
    let end = end.min(units.len()).max(start);
    String::from_utf16_lossy(&units[start..end])
}

pub(crate) fn find_units(haystack: &[u16], needle: &[u16]) -> Option<usize> {
    if needle.is_empty() || needle.len() > haystack.len() {
        return None;
    }
    (0..=haystack.len() - needle.len())
        .find(|index| haystack[*index..*index + needle.len()] == *needle)
}

pub(crate) fn is_stop(token: &str) -> bool {
    STOP_WORDS.contains(&token)
}

pub(crate) fn push_unique(out: &mut Vec<String>, seen: &mut HashSet<String>, token: &str) {
    if seen.insert(token.to_string()) {
        out.push(token.to_string());
    }
}

pub(crate) fn tokenize(text: &str, filter: Option<&HashSet<String>>) -> Vec<String> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    if filter.is_some_and(|set| set.is_empty()) {
        return out;
    }
    let lower = text.to_lowercase();
    let mut word = String::new();
    for ch in lower.chars() {
        if ch.is_ascii_lowercase() || ch.is_ascii_digit() || matches!(ch, '_' | '.' | '-') {
            word.push(ch);
            continue;
        }
        if utf16_len(&word) >= 2
            && match filter {
                Some(set) => set.contains(&word),
                None => !is_stop(&word),
            }
        {
            push_unique(&mut out, &mut seen, &word);
        }
        word.clear();
    }
    if utf16_len(&word) >= 2
        && match filter {
            Some(set) => set.contains(&word),
            None => !is_stop(&word),
        }
    {
        push_unique(&mut out, &mut seen, &word);
    }
    let chars: Vec<char> = lower.chars().collect();
    let mut index = 0usize;
    while index < chars.len() {
        if !('\u{4e00}'..='\u{9fff}').contains(&chars[index]) {
            index += 1;
            continue;
        }
        let start = index;
        while index < chars.len() && ('\u{4e00}'..='\u{9fff}').contains(&chars[index]) {
            index += 1;
        }
        let run = &chars[start..index];
        for position in 0..run.len() {
            if filter.is_none() {
                let single = run[position].to_string();
                if !is_stop(&single) {
                    push_unique(&mut out, &mut seen, &single);
                }
            }
            if position + 1 < run.len() {
                let bigram: String = [run[position], run[position + 1]].iter().collect();
                if filter.map_or_else(|| !is_stop(&bigram), |set| set.contains(&bigram)) {
                    push_unique(&mut out, &mut seen, &bigram);
                }
            }
        }
    }
    out
}

pub(crate) fn has_recall_intent(lower: &str) -> bool {
    RECALL_INTENTS.iter().any(|cue| lower.contains(cue))
}

pub(crate) fn compact(text: &str) -> String {
    text.split_whitespace().collect::<Vec<_>>().join(" ")
}

pub(crate) fn clip(text: &str, max_length: usize, query_tokens: &[String]) -> String {
    if utf16_len(text) <= max_length {
        return text.to_string();
    }
    let lower = text.to_lowercase();
    let lower_units: Vec<u16> = lower.encode_utf16().collect();
    let mut best_position: Option<usize> = None;
    for token in query_tokens {
        if utf16_len(token) < 2 {
            continue;
        }
        let needle: Vec<u16> = token.encode_utf16().collect();
        if let Some(position) = find_units(&lower_units, &needle) {
            if best_position.is_none_or(|best| position < best) {
                best_position = Some(position);
            }
        }
    }
    if best_position.is_none_or(|best| best <= (max_length as f64 * 0.4) as usize) {
        return format!("{}…", take_units(text, max_length.saturating_sub(1)));
    }
    let best = best_position.unwrap_or(0);
    let start = best.saturating_sub((max_length as f64 * 0.35) as usize);
    let end = (start + max_length.saturating_sub(2)).min(utf16_len(text));
    let prefix = if start > 0 { "…" } else { "" };
    let suffix = if end < utf16_len(text) { "…" } else { "" };
    format!("{prefix}{}{suffix}", slice_units(text, start, end))
}

pub(crate) fn score(
    query_tokens: &[String],
    target: &HashSet<String>,
    idf: &HashMap<String, f64>,
) -> f64 {
    let mut total = 0.0;
    for token in query_tokens {
        if target.contains(token) {
            let weight = idf.get(token).copied().unwrap_or(1.0)
                * if utf16_len(token) >= 2 { 1.5 } else { 0.7 };
            total += weight;
        }
    }
    total
}
