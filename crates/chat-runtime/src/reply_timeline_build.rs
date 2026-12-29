//! Reply-timeline step/source builders (Round 206).

use crate::reply_timeline_text::*;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};

pub(crate) const INDEPENDENT_SEARCH: &str = "simplechat_independent_search";
pub(crate) const INDEPENDENT_FETCH: &str = "simplechat_independent_fetch";
pub(crate) const INDEPENDENT_SEARCH_KIND: &str = "independent_web_search";

pub(crate) struct Citation {
    pub(crate) url: String,
    pub(crate) title: Option<String>,
}

pub(crate) struct TextBlock {
    pub(crate) text: String,
    pub(crate) citations: Vec<Citation>,
}

pub(crate) enum ResultData {
    Search {
        results: Vec<Value>,
        failed: bool,
    },
    Fetch {
        url: String,
        title: Option<String>,
        published_at: Option<String>,
        failed: bool,
    },
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Status {
    Wip,
    Done,
    Failed,
}

impl Status {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::Wip => "WIP",
            Self::Done => "DONE",
            Self::Failed => "FAILED",
        }
    }
}

pub(crate) enum Step {
    Thinking {
        key: String,
        text: String,
        active: bool,
        inherited: bool,
    },
    Preamble {
        key: String,
        markdown: String,
    },
    Search {
        key: String,
        kind: String,
        queries: Vec<String>,
        sources: Vec<SourceRefData>,
        status: Status,
    },
    Open {
        pages: Vec<Value>,
    },
    Find {
        patterns: Vec<Value>,
    },
    ReadLink {
        links: Vec<Value>,
    },
}

pub(crate) fn text_field(block: &Value, key: &str) -> String {
    block[key].as_str().unwrap_or("").to_string()
}

pub(crate) fn queries(block: &Value) -> Vec<String> {
    block["queries"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item.as_str().map(str::to_string))
                .collect()
        })
        .unwrap_or_default()
}

pub(crate) fn parse_web_source(value: &Value) -> WebSourceData {
    WebSourceData {
        url: text_field(value, "url"),
        title: value["title"].as_str().map(str::to_string),
        site_name: value["siteName"].as_str().map(str::to_string),
        site_icon: value["siteIcon"].as_str().map(str::to_string),
        snippet: value["snippet"].as_str().map(str::to_string),
        page_age: value["pageAge"].as_str().map(str::to_string),
    }
}

pub(crate) fn citation_list(block: &Value) -> Vec<Citation> {
    block["citations"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .map(|item| Citation {
                    url: text_field(item, "url"),
                    title: item["title"].as_str().map(str::to_string),
                })
                .collect()
        })
        .unwrap_or_default()
}

pub(crate) fn result_map(blocks: &[Value]) -> HashMap<String, ResultData> {
    let mut results = HashMap::new();
    for block in blocks {
        match block["type"].as_str() {
            Some("search_result") => {
                if let Some(id) = block["toolUseId"].as_str() {
                    results.insert(
                        id.to_string(),
                        ResultData::Search {
                            results: block["results"].as_array().cloned().unwrap_or_default(),
                            failed: block["failed"].as_bool().unwrap_or(false),
                        },
                    );
                }
            }
            Some("fetch_result") => {
                if let Some(id) = block["toolUseId"].as_str() {
                    results.insert(
                        id.to_string(),
                        ResultData::Fetch {
                            url: text_field(block, "url"),
                            title: block["title"].as_str().map(str::to_string),
                            published_at: block["publishedAt"].as_str().map(str::to_string),
                            failed: block["failed"].as_bool().unwrap_or(false),
                        },
                    );
                }
            }
            _ => {}
        }
    }
    results
}

pub(crate) fn result_for<'a>(
    block: &Value,
    results: &'a HashMap<String, ResultData>,
) -> Option<&'a ResultData> {
    if let Some(result) = results.get(&text_field(block, "id")) {
        return Some(result);
    }
    if block["name"].as_str() == Some(INDEPENDENT_SEARCH) {
        results.get("independent-search")
    } else {
        None
    }
}

pub(crate) fn status_of(result: Option<&ResultData>, streaming: bool) -> Status {
    match result {
        None => {
            if streaming {
                Status::Wip
            } else {
                Status::Failed
            }
        }
        Some(ResultData::Search { failed, .. }) | Some(ResultData::Fetch { failed, .. }) => {
            if *failed {
                Status::Failed
            } else {
                Status::Done
            }
        }
    }
}

pub(crate) fn merge_status(left: Status, right: Status) -> Status {
    if left == Status::Wip || right == Status::Wip {
        Status::Wip
    } else if left == Status::Failed && right == Status::Failed {
        Status::Failed
    } else {
        Status::Done
    }
}

pub(crate) fn is_deep_search(kind: &str) -> bool {
    kind == "deep_search" || kind == "deep_image_search"
}

pub(crate) fn page_json(block: &Value, result: Option<&ResultData>, failed: bool) -> Value {
    let (fetched_url, fetched_title) = match result {
        Some(ResultData::Fetch { url, title, .. }) => (url.as_str(), title.as_deref()),
        _ => ("", None),
    };
    let raw_url = text_field(block, "url");
    let url = if raw_url.trim().is_empty() {
        fetched_url.to_string()
    } else {
        raw_url
    };
    let title = fetched_title
        .filter(|title| !title.trim().is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| url.clone());
    json!({"url": url, "title": title, "failed": failed})
}

pub(crate) struct Builder {
    pub(crate) steps: Vec<Step>,
    pub(crate) pending: Vec<TextBlock>,
    pub(crate) pending_thinking: Option<Step>,
    pub(crate) combined_thinking: Option<String>,
    pub(crate) search_index: HashMap<String, usize>,
    pub(crate) registry: SourceRegistry,
    pub(crate) independent: HashSet<String>,
}

impl Builder {
    pub(crate) fn new(registry: SourceRegistry, independent: HashSet<String>) -> Self {
        Self {
            steps: Vec::new(),
            pending: Vec::new(),
            pending_thinking: None,
            combined_thinking: None,
            search_index: HashMap::new(),
            registry,
            independent,
        }
    }

    pub(crate) fn flush_thinking(&mut self) {
        if let Some(Step::Thinking {
            key,
            text,
            active,
            inherited,
        }) = self.pending_thinking.take()
        {
            self.steps.push(Step::Thinking {
                key,
                text: self.combined_thinking.take().unwrap_or(text),
                active,
                inherited,
            });
        }
    }

    pub(crate) fn flush_preamble(&mut self) {
        if self.pending.is_empty() {
            return;
        }
        let markdown = join_text(&self.pending, &mut self.registry, false, &self.independent);
        if !markdown.trim().is_empty() {
            self.steps.push(Step::Preamble {
                key: format!("text-{}", self.steps.len()),
                markdown,
            });
        }
        self.pending.clear();
    }

    pub(crate) fn append_read_link(&mut self, page: Value) {
        if let Some(Step::ReadLink { links }) = self.steps.last_mut() {
            links.push(page);
        } else {
            self.steps.push(Step::ReadLink { links: vec![page] });
        }
    }

    pub(crate) fn append_open(&mut self, page: Value) {
        if let Some(Step::Open { pages }) = self.steps.last_mut() {
            pages.push(page);
        } else {
            self.steps.push(Step::Open { pages: vec![page] });
        }
    }

    pub(crate) fn append_find(&mut self, item: Value) {
        if let Some(Step::Find { patterns }) = self.steps.last_mut() {
            patterns.push(item);
        } else {
            self.steps.push(Step::Find {
                patterns: vec![item],
            });
        }
    }

    pub(crate) fn sources_for(&mut self, result: Option<&ResultData>) -> Vec<SourceRefData> {
        match result {
            Some(ResultData::Search { results, .. }) => results
                .iter()
                .map(|source| {
                    let data = parse_web_source(source);
                    self.registry.ref_for(&data)
                })
                .collect(),
            _ => Vec::new(),
        }
    }

    pub(crate) fn add_search(
        &mut self,
        key: String,
        kind: String,
        queries: Vec<String>,
        sources: Vec<SourceRefData>,
        status: Status,
        deep: bool,
    ) {
        let at = if deep {
            match self.steps.last() {
                Some(Step::Search {
                    kind: last_kind, ..
                }) if *last_kind == kind => Some(self.steps.len() - 1),
                _ => None,
            }
        } else {
            self.search_index.get(&kind).copied()
        };
        if let Some(index) = at {
            if let Some(Step::Search {
                queries: existing_queries,
                sources: existing_sources,
                status: existing_status,
                ..
            }) = self.steps.get_mut(index)
            {
                existing_queries.extend(queries);
                for source in sources {
                    if !existing_sources
                        .iter()
                        .any(|current| current.url == source.url)
                    {
                        existing_sources.push(source);
                    }
                }
                *existing_status = merge_status(*existing_status, status);
            }
        } else {
            self.steps.push(Step::Search {
                key,
                kind: kind.clone(),
                queries,
                sources,
                status,
            });
            if !deep {
                self.search_index.insert(kind, self.steps.len() - 1);
            }
        }
    }
}

pub(crate) fn join_text(
    blocks: &[TextBlock],
    registry: &mut SourceRegistry,
    with_markers: bool,
    independent: &HashSet<String>,
) -> String {
    let mut out = String::new();
    for block in blocks {
        let markdown = if with_markers {
            link_known_sources(&block.text, registry, independent)
        } else {
            block.text.clone()
        };
        let mut indexes = Vec::new();
        for citation in &block.citations {
            let index = registry.add_citation(&citation.url, citation.title.as_deref());
            if !indexes.contains(&index) {
                indexes.push(index);
            }
        }
        if !with_markers || indexes.is_empty() {
            out.push_str(&markdown);
        } else {
            let trimmed = markdown.trim_end();
            let trimmed_len = utf16_len(trimmed);
            out.push_str(trimmed);
            for index in indexes {
                out.push_str(&citation_mark(index));
            }
            out.push_str(&slice_units(&markdown, trimmed_len, utf16_len(&markdown)));
        }
    }
    out
}
