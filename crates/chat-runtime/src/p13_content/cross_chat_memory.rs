//! Cross-chat memory retrieval (Round 205).
//!
//! Rust owns tokenization, recall-intent gating, per-session indexing, IDF /
//! recency ranking, recent-session fallback and bounded snippet formatting.
//! Kotlin still loads bounded messages with coroutine timeout/cancellation and
//! supplies the localized timestamp label.

use super::cross_chat_memory_text::*;
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct MessageInput {
    role: String,
    content: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct AddInput {
    id: String,
    title: String,
    updated_at: i64,
    time_label: String,
    messages: Vec<MessageInput>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct FinishInput {
    candidate_count: i64,
    budget_hit: bool,
    now_millis: i64,
}

#[derive(Debug, Clone)]
struct SessionRef {
    id: String,
    title: String,
    updated_at: i64,
    time_label: String,
}

struct Round {
    user: String,
    assistant: String,
    tokens: HashSet<String>,
}

struct Doc {
    reference: SessionRef,
    title_tokens: HashSet<String>,
    rounds: Vec<Round>,
    all_tokens: HashSet<String>,
}

fn result_json(
    text: &str,
    query_tokens: usize,
    candidates: usize,
    picked: usize,
    fallback: bool,
    reason: &str,
) -> Value {
    json!({
        "text": text,
        "queryTokens": query_tokens,
        "candidates": candidates,
        "picked": picked,
        "fallback": fallback,
        "reason": reason,
    })
}

pub struct Session {
    query: String,
    limit: i64,
    bounded: String,
    query_tokens: Vec<String>,
    query_set: HashSet<String>,
    prepared: bool,
    docs: Vec<Doc>,
}

impl Session {
    pub fn new(input_json: &str) -> Option<Self> {
        let input: Value = serde_json::from_str(input_json).ok()?;
        Some(Self {
            query: input["query"].as_str().unwrap_or("").to_string(),
            limit: input["limit"].as_i64().unwrap_or(0),
            bounded: String::new(),
            query_tokens: Vec::new(),
            query_set: HashSet::new(),
            prepared: false,
            docs: Vec::new(),
        })
    }

    fn plan(&mut self) -> String {
        if self.limit <= 0 {
            return json!({"early": true, "result": result_json("", 0, 0, 0, false, "disabled")})
                .to_string();
        }
        self.bounded = take_units(&self.query, MAX_QUERY_CHARS);
        if self.bounded.trim().is_empty() {
            return json!({"early": true, "result": result_json("", 0, 0, 0, false, "empty-query")})
                .to_string();
        }
        self.query_tokens = tokenize(&self.bounded, None);
        self.query_set = self.query_tokens.iter().cloned().collect();
        let content_tokens = self
            .query_tokens
            .iter()
            .filter(|token| utf16_len(token) >= 2)
            .count();
        if content_tokens < 2 && !has_recall_intent(&self.bounded.to_lowercase()) {
            return json!({
                "early": true,
                "result": result_json("", self.query_tokens.len(), 0, 0, false, "short-query")
            })
            .to_string();
        }
        self.prepared = true;
        json!({"early": false, "queryTokens": self.query_tokens.len()}).to_string()
    }

    fn add(&mut self, input_json: &str) -> Option<String> {
        if !self.prepared {
            return None;
        }
        let input: AddInput = serde_json::from_str(input_json).ok()?;
        let title = take_units(&input.title, MAX_TITLE_CHARS);
        let title_tokens: HashSet<String> = tokenize(&title, Some(&self.query_set))
            .into_iter()
            .collect();
        let mut all_tokens = title_tokens.clone();
        let mut rounds = Vec::new();
        let mut pending_user: Option<String> = None;
        let start = input.messages.len().saturating_sub(MAX_MESSAGES);
        for message in &input.messages[start..] {
            match message.role.as_str() {
                "user" => pending_user = Some(take_units(&message.content, MAX_BODY_CHARS)),
                "assistant" => {
                    let user = pending_user.take().unwrap_or_default();
                    let assistant = take_units(&message.content, MAX_BODY_CHARS);
                    if user.trim().is_empty() && assistant.trim().is_empty() {
                        continue;
                    }
                    let mut tokens: HashSet<String> =
                        tokenize(&user, Some(&self.query_set)).into_iter().collect();
                    tokens.extend(tokenize(&assistant, Some(&self.query_set)));
                    all_tokens.extend(tokens.iter().cloned());
                    rounds.push(Round {
                        user: clip(&compact(&user), USER_SNIPPET_MAX, &self.query_tokens),
                        assistant: clip(
                            &compact(&assistant),
                            ASSISTANT_SNIPPET_MAX,
                            &self.query_tokens,
                        ),
                        tokens,
                    });
                }
                _ => {}
            }
        }
        if !rounds.is_empty() {
            self.docs.push(Doc {
                reference: SessionRef {
                    id: input.id,
                    title,
                    updated_at: input.updated_at,
                    time_label: input.time_label,
                },
                title_tokens,
                rounds,
                all_tokens,
            });
        }
        Some(json!({"ok": true}).to_string())
    }

    fn finish(&self, input_json: &str) -> Option<String> {
        if !self.prepared {
            return None;
        }
        let input: FinishInput = serde_json::from_str(input_json).ok()?;
        let query_count = self.query_tokens.len();
        if self.docs.is_empty() {
            let reason = if input.budget_hit {
                "scan-budget"
            } else {
                "no-history"
            };
            return Some(
                result_json(
                    "",
                    query_count,
                    input.candidate_count.max(0) as usize,
                    0,
                    false,
                    reason,
                )
                .to_string(),
            );
        }
        let mut idf = HashMap::new();
        for token in &self.query_tokens {
            let df = self
                .docs
                .iter()
                .filter(|doc| doc.all_tokens.contains(token))
                .count();
            idf.insert(
                token.clone(),
                ((self.docs.len() + 1) as f64 / (df as f64 + 0.5)).ln() + 0.5,
            );
        }
        let content_tokens: Vec<String> = self
            .query_tokens
            .iter()
            .filter(|token| utf16_len(token) >= 2)
            .cloned()
            .collect();
        let mut ranked: Vec<(&Doc, f64, bool)> = self
            .docs
            .iter()
            .map(|doc| {
                let title_score = score(&content_tokens, &doc.title_tokens, &idf) * 2.0;
                let body_score = score(&content_tokens, &doc.all_tokens, &idf);
                let relevance = title_score + body_score;
                let age_days =
                    (input.now_millis - doc.reference.updated_at).max(0) as f64 / 86_400_000.0;
                let recency = (-age_days / 7.0).exp();
                (
                    doc,
                    relevance + if relevance > 0.0 { recency * 0.5 } else { 0.0 },
                    relevance > 0.0,
                )
            })
            .collect();
        ranked.sort_by(|left, right| {
            right
                .1
                .partial_cmp(&left.1)
                .unwrap_or(std::cmp::Ordering::Equal)
                .then_with(|| {
                    right
                        .0
                        .reference
                        .updated_at
                        .cmp(&left.0.reference.updated_at)
                })
        });
        let limit = self.limit.max(0) as usize;
        let mut selected: Vec<&Doc> = Vec::new();
        let mut seen: HashSet<String> = HashSet::new();
        for (doc, _, content_hit) in &ranked {
            if selected.len() >= limit || !content_hit {
                break;
            }
            selected.push(doc);
            seen.insert(doc.reference.id.clone());
        }
        let allow_fallback = !input.budget_hit && has_recall_intent(&self.bounded.to_lowercase());
        let recent_limit = if allow_fallback {
            limit.min(RECENT_FALLBACK_LIMIT)
        } else {
            0
        };
        let mut fallback_used = false;
        if recent_limit > 0 {
            let before = selected.len();
            let mut recent: Vec<&Doc> = self.docs.iter().collect();
            recent
                .sort_by(|left, right| right.reference.updated_at.cmp(&left.reference.updated_at));
            for doc in recent {
                if selected.len() >= recent_limit {
                    break;
                }
                if seen.insert(doc.reference.id.clone()) {
                    selected.push(doc);
                }
            }
            fallback_used = selected.len() > before;
        }
        if selected.is_empty() {
            let reason = if input.budget_hit {
                "scan-budget"
            } else {
                "no-match"
            };
            return Some(
                result_json(
                    "",
                    query_count,
                    input.candidate_count.max(0) as usize,
                    0,
                    false,
                    reason,
                )
                .to_string(),
            );
        }
        let mut blocks = vec![HEADER.to_string()];
        let mut total_chars = utf16_len(HEADER);
        let mut included = 0usize;
        for (index, doc) in selected.iter().enumerate() {
            let mut scored_rounds: Vec<(&Round, usize, f64)> = doc
                .rounds
                .iter()
                .enumerate()
                .map(|(round_index, round)| {
                    (
                        round,
                        round_index,
                        score(&self.query_tokens, &round.tokens, &idf),
                    )
                })
                .collect();
            scored_rounds.sort_by(|left, right| {
                right
                    .2
                    .partial_cmp(&left.2)
                    .unwrap_or(std::cmp::Ordering::Equal)
                    .then_with(|| left.1.cmp(&right.1))
            });
            scored_rounds.truncate(MAX_ROUNDS_PER_SESSION);
            scored_rounds.sort_by_key(|entry| entry.1);
            let title = if doc.reference.title.trim().is_empty() {
                "未命名对话"
            } else {
                doc.reference.title.as_str()
            };
            let mut lines = vec![format!(
                "[{}] 对话《{}》（{}）",
                index + 1,
                title,
                doc.reference.time_label
            )];
            for (round, _, _) in scored_rounds {
                if !round.user.trim().is_empty() {
                    lines.push(format!("- 用户：{}", round.user));
                }
                if !round.assistant.trim().is_empty() {
                    lines.push(format!("- 助手：{}", round.assistant));
                }
            }
            let block = lines.join("\n");
            let block_chars = utf16_len(&block);
            if total_chars + block_chars + 2 > MAX_MEMORY_CHARS {
                continue;
            }
            included += 1;
            blocks.push(block);
            total_chars += block_chars + 2;
        }
        let text = if blocks.len() > 1 {
            blocks[1..].join("\n\n")
        } else {
            String::new()
        };
        let result_text = if text.is_empty() {
            String::new()
        } else {
            format!("{HEADER}\n\n{text}")
        };
        let reason = if input.budget_hit {
            "scan-budget"
        } else if result_text.is_empty() {
            "truncated"
        } else {
            "ok"
        };
        Some(
            result_json(
                &result_text,
                query_count,
                input.candidate_count.max(0) as usize,
                included,
                fallback_used,
                reason,
            )
            .to_string(),
        )
    }

    pub fn apply_json(&mut self, input_json: &str) -> Option<String> {
        let request: Value = serde_json::from_str(input_json).ok()?;
        match request["op"].as_str()? {
            "plan" => Some(self.plan()),
            "add" => self.add(input_json),
            "finish" => self.finish(input_json),
            _ => None,
        }
    }
}

pub fn plan(input_json: &str) -> Option<String> {
    let request: Value = serde_json::from_str(input_json).ok()?;
    if request["op"].as_str() != Some("tokenize") {
        return None;
    }
    let text = request["text"].as_str()?;
    let filter: HashSet<String> = request["filter"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item.as_str().map(str::to_string))
                .collect()
        })
        .unwrap_or_default();
    let tokens = if request.get("filter").is_some() {
        tokenize(text, Some(&filter))
    } else {
        tokenize(text, None)
    };
    serde_json::to_string(&json!({"tokens": tokens})).ok()
}

#[cfg(test)]
#[path = "cross_chat_memory_tests.rs"]
mod tests;
