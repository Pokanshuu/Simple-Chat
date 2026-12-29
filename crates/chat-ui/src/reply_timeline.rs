//! Reply timeline view derivation (Round 206).
//!
//! Rust owns source numbering/metadata backfill, tool-call result pairing,
//! step aggregation/merging, thinking timing and the answer text with citation
//! markers and independent-search link replacement.

use crate::reply_timeline_build::*;
use crate::reply_timeline_text::*;
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::HashSet;

#[derive(Debug, Default, Deserialize)]
#[serde(default)]
struct BuildInput {
    op: String,
    blocks: Vec<Value>,
    streaming: bool,
}

fn total_thinking_millis(blocks: &[Value]) -> Option<i64> {
    let mut total: Option<i64> = None;
    for block in blocks {
        if block["type"].as_str() != Some("thinking") {
            continue;
        }
        let start = block["startedAt"].as_i64()?;
        let end = block["endedAt"].as_i64()?;
        let delta = (end - start).max(0);
        total = Some(total.unwrap_or(0) + delta);
    }
    total
}

fn source_json(source: &SourceRefData) -> Value {
    json!({
        "index": source.index,
        "url": source.url,
        "title": source.title,
        "siteName": source.site_name,
        "snippet": source.snippet,
        "siteIcon": source.site_icon,
        "pageAge": source.page_age,
    })
}

fn step_json(step: &Step) -> Value {
    match step {
        Step::Thinking {
            key,
            text,
            active,
            inherited,
        } => json!({
            "type": "thinking", "key": key, "text": text,
            "active": active, "inherited": inherited
        }),
        Step::Preamble { key, markdown } => json!({
            "type": "preamble", "key": key, "markdown": markdown
        }),
        Step::Search {
            key,
            kind,
            queries,
            sources,
            status,
        } => json!({
            "type": "search", "key": key, "kind": kind, "queries": queries,
            "sources": sources.iter().map(source_json).collect::<Vec<_>>(),
            "status": status.as_str()
        }),
        Step::Open { pages } => json!({"type": "open", "pages": pages}),
        Step::Find { patterns } => json!({"type": "find", "patterns": patterns}),
        Step::ReadLink { links } => json!({"type": "read_link", "links": links}),
    }
}

fn build_view(blocks: &[Value], streaming: bool) -> Value {
    let results = result_map(blocks);
    let mut registry = SourceRegistry::new();
    let mut independent: HashSet<String> = HashSet::new();
    for block in blocks {
        match block["type"].as_str() {
            Some("tool_use") => {
                let name = text_field(block, "name");
                match result_for(block, &results) {
                    Some(ResultData::Search { results, .. }) => {
                        for source in results {
                            let data = parse_web_source(source);
                            registry.add(&data);
                            if name == INDEPENDENT_SEARCH {
                                independent.insert(data.url);
                            }
                        }
                    }
                    Some(ResultData::Fetch {
                        url,
                        title,
                        published_at,
                        failed,
                    }) if !*failed && !url.trim().is_empty() => {
                        let data = WebSourceData {
                            url: url.clone(),
                            title: title.clone(),
                            page_age: published_at.clone(),
                            ..WebSourceData::default()
                        };
                        registry.add(&data);
                        if name == INDEPENDENT_FETCH {
                            independent.insert(url.clone());
                        }
                    }
                    _ => {}
                }
            }
            Some("search_result") => {
                if block["toolUseId"].as_str() == Some("independent-search") {
                    for source in block["results"].as_array().into_iter().flatten() {
                        let data = parse_web_source(source);
                        registry.add(&data);
                        independent.insert(data.url);
                    }
                }
            }
            _ => {}
        }
    }
    let mut builder = Builder::new(registry, independent);
    for block in blocks {
        match block["type"].as_str() {
            Some("text") => {
                builder.flush_thinking();
                builder.pending.push(TextBlock {
                    text: text_field(block, "text"),
                    citations: citation_list(block),
                });
            }
            Some("thinking") => {
                let thinking = text_field(block, "thinking");
                let inherited = block["inherited"].as_bool().unwrap_or(false);
                let active = !inherited && streaming && block["endedAt"].is_null();
                let same_group = matches!(
                    &builder.pending_thinking,
                    Some(Step::Thinking { inherited: current, .. }) if *current == inherited
                );
                if same_group {
                    let current_text = match &builder.pending_thinking {
                        Some(Step::Thinking { text, .. }) => text.clone(),
                        _ => String::new(),
                    };
                    builder
                        .combined_thinking
                        .get_or_insert(current_text)
                        .push_str(&thinking);
                    if let Some(Step::Thinking {
                        active: current, ..
                    }) = builder.pending_thinking.as_mut()
                    {
                        *current = active;
                    }
                } else if !thinking.trim().is_empty() {
                    builder.flush_thinking();
                    builder.flush_preamble();
                    builder.pending_thinking = Some(Step::Thinking {
                        key: format!("thinking-{}", builder.steps.len()),
                        text: thinking,
                        active,
                        inherited,
                    });
                }
            }
            Some("tool_use") => {
                builder.flush_thinking();
                let result = result_for(block, &results);
                let status = status_of(result, streaming);
                let name = text_field(block, "name");
                let kind = text_field(block, "kind");
                let action = text_field(block, "action");
                if name == INDEPENDENT_SEARCH && kind == INDEPENDENT_SEARCH_KIND {
                    builder.flush_preamble();
                    let sources = builder.sources_for(result);
                    builder.steps.push(Step::Search {
                        key: text_field(block, "id"),
                        kind,
                        queries: queries(block),
                        sources,
                        status,
                    });
                } else if name == INDEPENDENT_FETCH && kind == "web_fetch" && action == "open_page"
                {
                    let page = page_json(block, result, status == Status::Failed);
                    if status == Status::Wip {
                        builder.append_read_link(page);
                    } else {
                        builder.flush_preamble();
                        builder.append_open(page);
                    }
                } else {
                    match action.as_str() {
                        "search" => {
                            builder.flush_preamble();
                            let sources = builder.sources_for(result);
                            let deep = is_deep_search(&kind);
                            let key = if deep {
                                text_field(block, "id")
                            } else {
                                kind.clone()
                            };
                            builder.add_search(key, kind, queries(block), sources, status, deep);
                        }
                        "open_page" | "read_link" => {
                            let page = page_json(block, result, status == Status::Failed);
                            if action == "read_link" {
                                if status == Status::Wip {
                                    builder.append_read_link(page);
                                }
                            } else {
                                builder.flush_preamble();
                                builder.append_open(page);
                            }
                        }
                        "find_in_page" => {
                            builder.flush_preamble();
                            let item = json!({
                                "pattern": text_field(block, "pattern"),
                                "failed": status == Status::Failed,
                            });
                            builder.append_find(item);
                        }
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }
    builder.flush_thinking();
    let answer = join_text(
        &builder.pending,
        &mut builder.registry,
        true,
        &builder.independent,
    );
    json!({
        "steps": builder.steps.iter().map(step_json).collect::<Vec<_>>(),
        "answer": answer,
        "sources": builder.registry.list.iter().map(source_json).collect::<Vec<_>>(),
        "thinkingMillis": total_thinking_millis(blocks),
    })
}

pub fn plan(input_json: &str) -> Option<String> {
    let input: BuildInput = serde_json::from_str(input_json).ok()?;
    if input.op != "build" {
        return None;
    }
    serde_json::to_string(&build_view(&input.blocks, input.streaming)).ok()
}

#[cfg(test)]
#[path = "reply_timeline_tests.rs"]
mod tests;
