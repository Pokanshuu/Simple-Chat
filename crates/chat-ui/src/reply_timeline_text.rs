//! Source registry and Markdown link/citation text helpers (Round 206).

use std::collections::{HashMap, HashSet};

pub(crate) fn utf16_len(text: &str) -> usize {
    text.encode_utf16().count()
}

pub(crate) fn slice_units(text: &str, start: usize, end: usize) -> String {
    let units: Vec<u16> = text.encode_utf16().collect();
    let start = start.min(units.len());
    let end = end.min(units.len()).max(start);
    String::from_utf16_lossy(&units[start..end])
}

#[derive(Debug, Clone, Default)]
pub(crate) struct WebSourceData {
    pub(crate) url: String,
    pub(crate) title: Option<String>,
    pub(crate) site_name: Option<String>,
    pub(crate) site_icon: Option<String>,
    pub(crate) snippet: Option<String>,
    pub(crate) page_age: Option<String>,
}

#[derive(Debug, Clone)]
pub(crate) struct SourceRefData {
    pub(crate) index: i64,
    pub(crate) url: String,
    pub(crate) title: String,
    pub(crate) site_name: String,
    pub(crate) snippet: Option<String>,
    pub(crate) site_icon: Option<String>,
    pub(crate) page_age: Option<String>,
}

fn non_empty(value: Option<&str>) -> Option<String> {
    value
        .map(str::trim)
        .filter(|text| !text.is_empty())
        .map(str::to_string)
}

pub(crate) fn site_name_of(url: &str) -> String {
    let Some((_, rest)) = url.split_once("://") else {
        return String::new();
    };
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host = authority
        .rsplit_once('@')
        .map_or(authority, |(_, host)| host);
    let host = if host.starts_with('[') {
        host.split(']').next().map_or(host, |inner| &inner[1..])
    } else {
        host.split(':').next().unwrap_or(host)
    };
    host.strip_prefix("www.").unwrap_or(host).to_string()
}

pub(crate) struct SourceRegistry {
    pub(crate) list: Vec<SourceRefData>,
    index_by_url: HashMap<String, i64>,
}

impl SourceRegistry {
    pub(crate) fn new() -> Self {
        Self {
            list: Vec::new(),
            index_by_url: HashMap::new(),
        }
    }

    pub(crate) fn add(&mut self, source: &WebSourceData) -> i64 {
        if let Some(index) = self.index_by_url.get(&source.url).copied() {
            let existing = &mut self.list[(index - 1) as usize];
            if existing.title == existing.url {
                if let Some(title) = non_empty(source.title.as_deref()) {
                    existing.title = title;
                }
            }
            let fallback = site_name_of(&existing.url);
            if existing.site_name == fallback {
                if let Some(name) = non_empty(source.site_name.as_deref()) {
                    existing.site_name = name;
                }
            }
            if existing.snippet.is_none() {
                existing.snippet = non_empty(source.snippet.as_deref());
            }
            if existing.site_icon.is_none() {
                existing.site_icon = non_empty(source.site_icon.as_deref());
            }
            if existing.page_age.is_none() {
                existing.page_age = source.page_age.clone();
            }
            return index;
        }
        let index = self.list.len() as i64 + 1;
        let title = non_empty(source.title.as_deref()).unwrap_or_else(|| source.url.clone());
        let site_name =
            non_empty(source.site_name.as_deref()).unwrap_or_else(|| site_name_of(&source.url));
        self.list.push(SourceRefData {
            index,
            url: source.url.clone(),
            title,
            site_name,
            snippet: non_empty(source.snippet.as_deref()),
            site_icon: non_empty(source.site_icon.as_deref()),
            page_age: source.page_age.clone(),
        });
        self.index_by_url.insert(source.url.clone(), index);
        index
    }

    pub(crate) fn add_citation(&mut self, url: &str, title: Option<&str>) -> i64 {
        let source = WebSourceData {
            url: url.to_string(),
            title: title.map(str::to_string),
            ..WebSourceData::default()
        };
        self.add(&source)
    }

    pub(crate) fn ref_for(&mut self, source: &WebSourceData) -> SourceRefData {
        let index = self.add(source);
        self.list[(index - 1) as usize].clone()
    }
}

pub(crate) fn citation_mark(index: i64) -> String {
    format!("\u{2009}[{index}](#cite-{index})")
}

fn code_ranges(line: &str) -> Vec<(usize, usize)> {
    let bytes = line.as_bytes();
    let mut ranges = Vec::new();
    let mut cursor = 0usize;
    while cursor < bytes.len() {
        let Some(relative) = line[cursor..].find('`') else {
            break;
        };
        let start = cursor + relative;
        let mut open_end = start;
        while open_end < bytes.len() && bytes[open_end] == b'`' {
            open_end += 1;
        }
        let mut close = open_end;
        while close < bytes.len() && bytes[close] != b'`' {
            close += 1;
        }
        if close >= bytes.len() {
            break;
        }
        let mut end = close;
        while end < bytes.len() && bytes[end] == b'`' {
            end += 1;
        }
        ranges.push((start, end));
        cursor = end;
    }
    ranges
}

fn numeric_link_at(line: &str, from: usize) -> Option<(usize, usize, String)> {
    let bytes = line.as_bytes();
    let mut start = from;
    while start < bytes.len() {
        if bytes[start] == b'[' {
            let mut digits = start + 1;
            while digits < bytes.len() && bytes[digits].is_ascii_digit() {
                digits += 1;
            }
            if digits > start + 1
                && bytes.get(digits) == Some(&b']')
                && bytes.get(digits + 1) == Some(&b'(')
            {
                let url_start = digits + 2;
                let rest = &line[url_start..];
                let scheme_len = if rest.starts_with("https://") {
                    8
                } else if rest.starts_with("http://") {
                    7
                } else {
                    0
                };
                if scheme_len > 0 {
                    let mut end = url_start + scheme_len;
                    while end < bytes.len() {
                        let ch = bytes[end];
                        if ch == b')' || ch.is_ascii_whitespace() {
                            break;
                        }
                        end += 1;
                    }
                    if end > url_start + scheme_len && bytes.get(end) == Some(&b')') {
                        return Some((start, end + 1, line[url_start..end].to_string()));
                    }
                }
            }
        }
        start += 1;
    }
    None
}

pub(crate) fn link_known_sources(
    markdown: &str,
    registry: &SourceRegistry,
    independent_urls: &HashSet<String>,
) -> String {
    if independent_urls.is_empty() {
        return markdown.to_string();
    }
    let known: HashMap<&str, i64> = registry
        .list
        .iter()
        .filter(|source| independent_urls.contains(&source.url))
        .map(|source| (source.url.as_str(), source.index))
        .collect();
    let mut in_fence = false;
    let lines: Vec<String> = markdown
        .split('\n')
        .map(|line| {
            let trimmed = line.trim_start();
            if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
                in_fence = !in_fence;
                return line.to_string();
            }
            if in_fence {
                return line.to_string();
            }
            let ranges = code_ranges(line);
            let mut out = String::with_capacity(line.len());
            let mut cursor = 0usize;
            while let Some((start, end, url)) = numeric_link_at(line, cursor) {
                out.push_str(&line[cursor..start]);
                if ranges
                    .iter()
                    .any(|(range_start, range_end)| start >= *range_start && start < *range_end)
                {
                    out.push_str(&line[start..end]);
                } else if let Some(index) = known.get(url.as_str()) {
                    out.push_str(&citation_mark(*index));
                } else {
                    out.push_str(&line[start..end]);
                }
                cursor = end;
            }
            out.push_str(&line[cursor..]);
            out
        })
        .collect();
    lines.join("\n")
}
