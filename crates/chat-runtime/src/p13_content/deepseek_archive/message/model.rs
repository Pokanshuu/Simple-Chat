//! Draft/model types and conversions for the DeepSeek streaming message reader.

use std::sync::OnceLock;

use regex::Regex;
use serde::Deserialize;
use serde_json::Value;

use super::super::plan::{KeptMessage, VariantIndexEntry};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub(super) struct ReaderPlan {
    pub(super) kept: Vec<KeptMessage>,
    pub(super) variant_index: Vec<VariantIndexEntry>,
    pub(super) active: Vec<i64>,
    pub(super) created_at: i64,
}

#[derive(Debug, Clone)]
pub(super) struct ArchiveSource {
    pub(super) url: Option<String>,
    pub(super) title: Option<String>,
    pub(super) snippet: Option<String>,
    pub(super) site_name: Option<String>,
    pub(super) site_icon: Option<String>,
    pub(super) published_at: Option<String>,
    pub(super) signature: Option<String>,
}

impl ArchiveSource {
    pub(super) fn empty() -> Self {
        Self {
            url: None,
            title: None,
            snippet: None,
            site_name: None,
            site_icon: None,
            published_at: None,
            signature: None,
        }
    }

    pub(super) fn to_web_source(&self) -> Option<WebSource> {
        self.url.as_ref().map(|url| WebSource {
            url: url.clone(),
            title: self.title.clone(),
            site_name: self.site_name.clone(),
            site_icon: self.site_icon.clone(),
            snippet: self.snippet.clone(),
            page_age: self.published_at.clone(),
        })
    }
}

pub(super) struct WebSource {
    url: String,
    pub(super) title: Option<String>,
    pub(super) site_name: Option<String>,
    site_icon: Option<String>,
    pub(super) snippet: Option<String>,
    page_age: Option<String>,
}

fn web_source_json(source: &WebSource) -> Value {
    let mut object = serde_json::Map::new();
    object.insert("url".into(), Value::String(source.url.clone()));
    if let Some(title) = &source.title {
        object.insert("title".into(), Value::String(title.clone()));
    }
    if let Some(site_name) = &source.site_name {
        object.insert("siteName".into(), Value::String(site_name.clone()));
    }
    if let Some(site_icon) = &source.site_icon {
        object.insert("siteIcon".into(), Value::String(site_icon.clone()));
    }
    if let Some(snippet) = &source.snippet {
        object.insert("snippet".into(), Value::String(snippet.clone()));
    }
    if let Some(page_age) = &source.page_age {
        object.insert("pageAge".into(), Value::String(page_age.clone()));
    }
    Value::Object(object)
}

pub(super) enum Block {
    Text(String),
    Thinking { text: String, millis: i64 },
    ToolUse {
        id: String,
        kind: String,
        action: String,
        queries: Vec<String>,
        url: String,
        pattern: String,
    },
    SearchResult {
        tool_use_id: String,
        kind: String,
        results: Vec<WebSource>,
        failed: bool,
    },
    FetchResult {
        tool_use_id: String,
        kind: String,
        url: String,
        title: Option<String>,
        published_at: Option<String>,
        signature: Option<String>,
        failed: bool,
        snippet: Option<String>,
        site_name: Option<String>,
    },
}

#[derive(Default)]
pub(super) struct TextParts {
    first: Option<String>,
    joined: Option<String>,
}

impl TextParts {
    pub(super) fn add(&mut self, text: &str) {
        if text.is_empty() {
            return;
        }
        if self.first.is_none() {
            self.first = Some(text.to_string());
        } else {
            if self.joined.is_none() {
                self.joined = Some(self.first.clone().unwrap_or_default());
            }
            if let Some(joined) = self.joined.as_mut() {
                joined.push_str(text);
            }
        }
    }

    pub(super) fn value(&self) -> String {
        self.joined
            .clone()
            .or_else(|| self.first.clone())
            .unwrap_or_default()
    }
}

#[derive(Default)]
pub(super) struct FragmentBuilder {
    pub(super) kind: Option<String>,
    pub(super) content: String,
    pub(super) elapsed_raw: Option<String>,
    pub(super) queries: Vec<String>,
    pub(super) results: Vec<ArchiveSource>,
    pub(super) references: Option<Vec<Vec<ArchiveSource>>>,
    pub(super) files: Vec<(String, Option<String>)>,
    pub(super) url: Option<String>,
    pub(super) title: Option<String>,
    pub(super) published_at: Option<String>,
    pub(super) snippet: Option<String>,
    pub(super) site_name: Option<String>,
    pub(super) pattern: String,
    pub(super) status: Option<String>,
}

impl FragmentBuilder {
    pub(super) fn elapsed_millis(&self) -> i64 {
        let Some(raw) = self.elapsed_raw.as_deref() else {
            return 0;
        };
        let Some(seconds) = raw.parse::<f64>().ok() else {
            return 0;
        };
        if !seconds.is_finite() || seconds < 0.0 || seconds > (i64::MAX as f64 / 1000.0) {
            return 0;
        }
        (seconds * 1000.0).round() as i64
    }
}

#[derive(Default)]
pub(super) struct MessageBuilder {
    pub(super) number_raw: Option<String>,
    pub(super) parent_raw: Option<String>,
    pub(super) role: Option<String>,
    pub(super) status: Option<String>,
    pub(super) inserted_at: Option<String>,
    pub(super) top_content: Option<String>,
    pub(super) request: TextParts,
    pub(super) response: TextParts,
    pub(super) template: TextParts,
    pub(super) thinks: Vec<(String, i64)>,
    pub(super) images: Vec<(String, Option<String>)>,
    pub(super) timeline: Option<Vec<Block>>,
    pub(super) share_refs: Vec<Vec<ArchiveSource>>,
    pub(super) tool_index: usize,
}

pub(super) fn archive_web_url(raw: Option<&str>) -> Option<String> {
    let url = raw?;
    let bytes = url.as_bytes();
    let https = bytes.len() >= 8 && bytes[..8].eq_ignore_ascii_case(b"https://");
    let http = bytes.len() >= 7 && bytes[..7].eq_ignore_ascii_case(b"http://");
    (https || http).then(|| url.to_string())
}

/// Kotlin `streamUrl`: only strings starting with http:// or https://.
pub(super) fn stream_url(raw: &str) -> Option<String> {
    archive_web_url(Some(raw))
}

fn reference_regex() -> &'static Regex {
    static REGEX: OnceLock<Regex> = OnceLock::new();
    REGEX.get_or_init(|| Regex::new(r"\[reference:([0-9]+)\]").unwrap())
}

/// Apply share references to one assistant text block: collect citations for
/// each `[reference:N]` (the first source of that entry, only if it has a URL)
/// and strip all reference markers. `citedText` is the original text before
/// the marker (Kotlin `substring(0, match.range.first)`).
fn apply_citations(text: &str, references: &[Vec<ArchiveSource>]) -> (String, Vec<Value>) {
    let regex = reference_regex();
    let mut citations = Vec::new();
    let mut cleaned = String::with_capacity(text.len());
    let mut last = 0usize;
    let mut matched = false;
    for found in regex.find_iter(text) {
        matched = true;
        cleaned.push_str(&text[last..found.start()]);
        let raw = found.as_str();
        let digits = &raw[11..raw.len() - 1];
        if let Ok(index) = digits.parse::<i32>() {
            if index >= 0 {
                if let Some(source) = references
                    .get(index as usize)
                    .and_then(|sources| sources.first())
                {
                    if let Some(url) = &source.url {
                        let mut object = serde_json::Map::new();
                        object.insert("url".into(), Value::String(url.clone()));
                        if let Some(title) = &source.title {
                            object.insert("title".into(), Value::String(title.clone()));
                        }
                        object.insert(
                            "citedText".into(),
                            Value::String(text[..found.start()].to_string()),
                        );
                        citations.push(Value::Object(object));
                    }
                }
            }
        }
        last = found.end();
    }
    if !matched {
        return (text.to_string(), citations);
    }
    cleaned.push_str(&text[last..]);
    (cleaned, citations)
}

pub(super) fn block_json(block: &Block, references: &[Vec<ArchiveSource>]) -> Value {
    match block {
        Block::Text(text) => {
            let (cleaned, citations) = apply_citations(text, references);
            let mut object = serde_json::Map::new();
            object.insert("type".into(), Value::String("text".into()));
            object.insert("text".into(), Value::String(cleaned));
            if !citations.is_empty() {
                object.insert("citations".into(), Value::Array(citations));
            }
            Value::Object(object)
        }
        Block::Thinking { text, millis } => {
            let mut object = serde_json::Map::new();
            object.insert("type".into(), Value::String("thinking".into()));
            object.insert("thinking".into(), Value::String(text.clone()));
            if *millis > 0 {
                object.insert("startedAt".into(), Value::Number(0.into()));
                object.insert("endedAt".into(), Value::Number((*millis).into()));
            }
            Value::Object(object)
        }
        Block::ToolUse {
            id,
            kind,
            action,
            queries,
            url,
            pattern,
        } => {
            let mut object = serde_json::Map::new();
            object.insert("type".into(), Value::String("tool_use".into()));
            object.insert("id".into(), Value::String(id.clone()));
            object.insert("name".into(), Value::String("archive".into()));
            object.insert("kind".into(), Value::String(kind.clone()));
            object.insert("action".into(), Value::String(action.clone()));
            object.insert(
                "queries".into(),
                Value::Array(queries.iter().cloned().map(Value::String).collect()),
            );
            object.insert("url".into(), Value::String(url.clone()));
            object.insert("pattern".into(), Value::String(pattern.clone()));
            Value::Object(object)
        }
        Block::SearchResult {
            tool_use_id,
            kind,
            results,
            failed,
        } => {
            let mut object = serde_json::Map::new();
            object.insert("type".into(), Value::String("search_result".into()));
            object.insert("toolUseId".into(), Value::String(tool_use_id.clone()));
            object.insert("kind".into(), Value::String(kind.clone()));
            object.insert(
                "results".into(),
                Value::Array(results.iter().map(web_source_json).collect()),
            );
            object.insert("failed".into(), Value::Bool(*failed));
            Value::Object(object)
        }
        Block::FetchResult {
            tool_use_id,
            kind,
            url,
            title,
            published_at,
            signature,
            failed,
            snippet,
            site_name,
        } => {
            let mut object = serde_json::Map::new();
            object.insert("type".into(), Value::String("fetch_result".into()));
            object.insert("toolUseId".into(), Value::String(tool_use_id.clone()));
            object.insert("kind".into(), Value::String(kind.clone()));
            object.insert("url".into(), Value::String(url.clone()));
            if let Some(title) = title {
                object.insert("title".into(), Value::String(title.clone()));
            }
            if let Some(published_at) = published_at {
                object.insert(
                    "publishedAt".into(),
                    Value::String(published_at.clone()),
                );
            }
            if let Some(signature) = signature {
                object.insert("signature".into(), Value::String(signature.clone()));
            }
            object.insert("failed".into(), Value::Bool(*failed));
            if let Some(snippet) = snippet {
                object.insert("snippet".into(), Value::String(snippet.clone()));
            }
            if let Some(site_name) = site_name {
                object.insert("siteName".into(), Value::String(site_name.clone()));
            }
            Value::Object(object)
        }
    }
}

